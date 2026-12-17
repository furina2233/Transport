package com.lff.transport.core.server

import android.content.Context
import android.net.wifi.WifiManager
import com.lff.transport.core.hotspot.HotspotInfo
import com.lff.transport.core.log.AppLogger
import com.lff.transport.core.root.RootShellHelper
import com.lff.transport.core.vfs.VirtualFileSystem
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.RootTransportProtocol
import com.lff.transport.data.model.VirtualNode
import com.lff.transport.data.model.VirtualNodeType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

/**
 * 统一文件映射服务引擎接口
 */
interface ShareEngine {
    val mappingAddress: String
    val activePort: Int
    suspend fun start(): Result<Unit>
    suspend fun stop()
    /** 服务运行中配置或目录树变更时的热更新回调 */
    suspend fun onConfigChanged(settings: AppSettings, nodes: List<VirtualNode>) {}
}

/**
 * 常规模式：FTP 映射引擎
 */
class NormalFtpEngine(
    private val context: Context,
    private val hotspot: HotspotInfo,
    private val settingsProvider: () -> AppSettings,
    private val nodesProvider: () -> List<VirtualNode>,
    private val onClientCountChanged: (Int) -> Unit,
    private val onActivity: () -> Unit
) : ShareEngine {

    private var server: FtpShareServer? = null
    private val initialSettings = settingsProvider()

    override val activePort: Int = initialSettings.ftpPort
    override val mappingAddress: String = "ftp://${hotspot.ipAddress}:${initialSettings.ftpPort}"

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val vfs = VirtualFileSystem(
                context = context,
                nodesProvider = nodesProvider,
                settingsProvider = settingsProvider,
                allowRootRead = false
            )
            val ftp = FtpShareServer(
                bindIp = hotspot.ipAddress,
                port = initialSettings.ftpPort,
                settingsProvider = settingsProvider,
                vfs = vfs,
                onClientCountChanged = onClientCountChanged,
                onActivity = onActivity
            )
            ftp.start()
            server = ftp
        }
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        server?.stop()
        server = null
    }
}

/**
 * ROOT 模式：mDNS（.local）映射引擎，支持 SMB（直接打开文件）或 FTP
 */
class MdnsRootEngine(
    private val context: Context,
    private val hotspot: HotspotInfo,
    private val settingsProvider: () -> AppSettings,
    private val nodesProvider: () -> List<VirtualNode>,
    private val onClientCountChanged: (Int) -> Unit,
    private val onActivity: () -> Unit
) : ShareEngine {
    companion object {
        private const val TAG = "MdnsEngine"
    }

    private val initialSettings = settingsProvider()
    private var ftpServer: FtpShareServer? = null
    private var smbEngine: SmbRootEngine? = null
    private var jmdns: JmDNS? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var multicastRouteAdded = false

    private val cleanHost = initialSettings.mdnsHostName
        .trim()
        .removeSuffix(".local")
        .ifBlank { "transport" }
    private val useSmb = initialSettings.mdnsProtocol == RootTransportProtocol.SMB
    private val shareName = initialSettings.smbShareName.trim().ifBlank { "Transport" }

    override val activePort: Int = if (useSmb) 445 else initialSettings.mdnsPort
    override val mappingAddress: String = if (useSmb) {
        "\\\\$cleanHost.local\\$shareName"
    } else {
        "ftp://$cleanHost.local:${initialSettings.mdnsPort}"
    }

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!RootShellHelper.requestRootAccess()) {
                error("未获取到 ROOT 权限，无法启动 mDNS 映射")
            }

            // 获取系统组播锁并在热点网卡配置组播路由与 UDP 5353 放行
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifiManager.createMulticastLock("TransportMdnsLock").apply {
                setReferenceCounted(false)
                acquire()
            }

            if (hotspot.interfaceName.isNotBlank()) {
                val iface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
                val routeRes = RootShellHelper.exec(
                    "ip route replace 224.0.0.0/4 dev '$iface'",
                    "iptables -C INPUT -i '$iface' -p udp --dport 5353 -j ACCEPT 2>/dev/null || iptables -I INPUT -i '$iface' -p udp --dport 5353 -j ACCEPT"
                )
                multicastRouteAdded = routeRes.isSuccess
            }

            if (useSmb) {
                val smb = SmbRootEngine(
                    context = context,
                    hotspot = hotspot,
                    settingsProvider = settingsProvider,
                    nodesProvider = nodesProvider
                )
                smb.start().getOrThrow()
                smbEngine = smb
            } else {
                val vfs = VirtualFileSystem(
                    context = context,
                    nodesProvider = nodesProvider,
                    settingsProvider = settingsProvider,
                    allowRootRead = initialSettings.allowAllPartitions
                )
                val ftp = FtpShareServer(
                    bindIp = hotspot.ipAddress,
                    port = initialSettings.mdnsPort,
                    settingsProvider = settingsProvider,
                    vfs = vfs,
                    onClientCountChanged = onClientCountChanged,
                    onActivity = onActivity
                )
                ftp.start()
                ftpServer = ftp
            }

            val addr = InetAddress.getByName(hotspot.ipAddress)
            val mdns = JmDNS.create(addr, cleanHost)
            val serviceType = if (useSmb) "_smb._tcp.local." else "_ftp._tcp.local."
            val servicePort = if (useSmb) 445 else initialSettings.mdnsPort
            val serviceInfo = ServiceInfo.create(
                serviceType,
                cleanHost,
                servicePort,
                "path=/"
            )
            mdns.registerService(serviceInfo)
            jmdns = mdns
            AppLogger.info(TAG, "mDNS 广播已启动: $mappingAddress -> ${hotspot.ipAddress}:$servicePort")
        }.onFailure {
            stop()
        }
    }

    override suspend fun onConfigChanged(settings: AppSettings, nodes: List<VirtualNode>) {
        smbEngine?.onConfigChanged(settings, nodes)
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        runCatching {
            jmdns?.unregisterAllServices()
            jmdns?.close()
        }
        jmdns = null
        ftpServer?.stop()
        ftpServer = null
        smbEngine?.stop()
        smbEngine = null
        if (multicastRouteAdded && hotspot.interfaceName.isNotBlank()) {
            val iface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
            RootShellHelper.exec(
                "ip route del 224.0.0.0/4 dev '$iface' 2>/dev/null",
                "iptables -D INPUT -i '$iface' -p udp --dport 5353 -j ACCEPT 2>/dev/null"
            )
            multicastRouteAdded = false
        }
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
        AppLogger.info(TAG, "mDNS 映射已停止")
    }
}

/**
 * ROOT 模式：固定 IP 地址映射引擎，支持 SMB（直接打开文件）或 FTP
 */
class FixedIpRootEngine(
    private val context: Context,
    private val hotspot: HotspotInfo,
    private val settingsProvider: () -> AppSettings,
    private val nodesProvider: () -> List<VirtualNode>,
    private val onClientCountChanged: (Int) -> Unit,
    private val onActivity: () -> Unit
) : ShareEngine {
    companion object {
        private const val TAG = "FixedIpEngine"
    }

    private val initialSettings = settingsProvider()
    private var ftpServer: FtpShareServer? = null
    private var smbEngine: SmbRootEngine? = null
    private var port21Forwarded = false
    private var fixedIpAdded = false

    private val targetIp = initialSettings.fixedIpAddress.trim().ifBlank { "192.168.43.1" }
    private val useSmb = initialSettings.fixedIpProtocol == RootTransportProtocol.SMB
    private val shareName = initialSettings.smbShareName.trim().ifBlank { "Transport" }

    override val activePort: Int = if (useSmb) 445 else initialSettings.fixedIpPort
    override val mappingAddress: String
        get() = when {
            useSmb -> "\\\\$targetIp\\$shareName"
            initialSettings.fixedIpForwardPort21 -> "ftp://$targetIp"
            else -> "ftp://$targetIp:${initialSettings.fixedIpPort}"
        }

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!RootShellHelper.requestRootAccess()) {
                error("未获取到 ROOT 权限，无法应用固定 IP")
            }
            val iface = hotspot.interfaceName.ifBlank { error("未识别到热点网卡，无法配置固定 IP") }
            val parts = targetIp.split(".")
            if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 }) {
                error("固定 IP 地址格式无效: $targetIp")
            }
            val escIface = RootShellHelper.escapeSingleQuotes(iface)

            // 保留热点原网关地址避免已连设备断网，在热点接口无损叠加 /32 固定 IP 并放行访问
            val setupScript = """
                ip addr replace $targetIp/32 dev '$escIface'
                ip route replace local $targetIp/32 dev '$escIface' table local 2>/dev/null || true
                iptables -C INPUT -i '$escIface' -d $targetIp -j ACCEPT 2>/dev/null || iptables -I INPUT -i '$escIface' -d $targetIp -j ACCEPT
            """.trimIndent()

            val res = RootShellHelper.exec(setupScript)
            if (!res.isSuccess) {
                error("配置固定 IP 失败，请检查运行日志")
            }
            fixedIpAdded = true
            AppLogger.info(TAG, "已无损绑定固定热点 IP ($iface += $targetIp/32)")

            if (useSmb) {
                val smb = SmbRootEngine(
                    context = context,
                    hotspot = hotspot,
                    settingsProvider = settingsProvider,
                    nodesProvider = nodesProvider,
                    overrideBindIp = targetIp
                )
                smb.start().getOrThrow()
                smbEngine = smb
            } else {
                val vfs = VirtualFileSystem(
                    context = context,
                    nodesProvider = nodesProvider,
                    settingsProvider = settingsProvider,
                    allowRootRead = initialSettings.allowAllPartitions
                )
                val ftp = FtpShareServer(
                    bindIp = targetIp,
                    port = initialSettings.fixedIpPort,
                    settingsProvider = settingsProvider,
                    vfs = vfs,
                    onClientCountChanged = onClientCountChanged,
                    onActivity = onActivity
                )
                ftp.start()
                ftpServer = ftp

                if (initialSettings.fixedIpForwardPort21 && initialSettings.fixedIpPort != 21) {
                    val fwd = RootShellHelper.exec(
                        "iptables -t nat -A PREROUTING -i '$escIface' -d $targetIp -p tcp --dport 21 -j REDIRECT --to-ports ${initialSettings.fixedIpPort}"
                    )
                    port21Forwarded = fwd.isSuccess
                    if (port21Forwarded) {
                        AppLogger.info(TAG, "已启用 21 -> ${initialSettings.fixedIpPort} 端口转发")
                    }
                }
            }
        }.onFailure {
            stop()
        }
    }

    override suspend fun onConfigChanged(settings: AppSettings, nodes: List<VirtualNode>) {
        smbEngine?.onConfigChanged(settings, nodes)
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        ftpServer?.stop()
        ftpServer = null
        smbEngine?.stop()
        smbEngine = null
        if (hotspot.interfaceName.isNotBlank()) {
            val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
            if (port21Forwarded) {
                RootShellHelper.exec(
                    "iptables -t nat -D PREROUTING -i '$escIface' -d $targetIp -p tcp --dport 21 -j REDIRECT --to-ports ${initialSettings.fixedIpPort} 2>/dev/null"
                )
                port21Forwarded = false
            }
            if (fixedIpAdded && targetIp != hotspot.ipAddress) {
                RootShellHelper.exec(
                    "iptables -D INPUT -i '$escIface' -d $targetIp -j ACCEPT 2>/dev/null || true",
                    "ip addr del $targetIp/32 dev '$escIface' 2>/dev/null || true"
                )
                fixedIpAdded = false
            }
        }
        AppLogger.info(TAG, "固定 IP 映射已停止")
    }
}

/**
 * ROOT 模式：SMB2/3 映射引擎（通过符号链接还原虚拟目录树，结合内嵌静态 smbd 提供服务并支持热重载）
 */
class SmbRootEngine(
    private val context: Context,
    private val hotspot: HotspotInfo,
    private val settingsProvider: () -> AppSettings,
    private val nodesProvider: () -> List<VirtualNode>,
    private val overrideBindIp: String? = null
) : ShareEngine {
    companion object {
        private const val TAG = "SmbEngine"
        private const val RUNTIME_DIR = "/data/local/tmp/transport_smb"
        private const val MOUNT_ROOT = "/data/local/tmp/transport_smb/mnt"
        private const val SMB_CONF_PATH = "/data/local/tmp/transport_smb/smb.conf"
        private const val SMB_PASSWD_PATH = "/data/local/tmp/transport_smb/smbpasswd"
        private const val SMB_LOG_PATH = "/data/local/tmp/transport_smb/smbd.log"
        private const val QUICK_ACCESS_HIDDEN_SHARE = "__transport_qa__"
        private const val INTERNAL_SMB_PORT = 4450
    }

    private var portRuleAdded = false
    private val bindIp: String = overrideBindIp?.takeIf { it.isNotBlank() } ?: hotspot.ipAddress
    private val shareName: String
        get() = settingsProvider().smbShareName.trim().ifBlank { "Transport" }

    override val activePort: Int
        get() = if (settingsProvider().smbForwardPort445) 445 else INTERNAL_SMB_PORT
    override val mappingAddress: String
        get() = "\\\\$bindIp\\$shareName"

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!RootShellHelper.requestRootAccess()) {
                error("未获取到 ROOT 权限，无法启动 SMB 映射")
            }

            val settings = settingsProvider()
            val nodes = nodesProvider()
            val useMsdfsQuickAccess = shouldUseMsdfsQuickAccess(settings, nodes)

            // 1. 清理残留进程并准备隔离运行目录与符号链接虚拟目录树
            stopExistingSmbd()
            RootShellHelper.exec(
                "rm -rf '$MOUNT_ROOT'",
                "mkdir -p '$RUNTIME_DIR/lock' '$RUNTIME_DIR/state' '$RUNTIME_DIR/cache' '$RUNTIME_DIR/private' '$RUNTIME_DIR/ncalrpc' '$MOUNT_ROOT'",
                "chmod 755 '$RUNTIME_DIR' '$RUNTIME_DIR/ncalrpc' '$MOUNT_ROOT'"
            )
            buildSymlinkTree(nodes, useMsdfsQuickAccess)

            // 2. 定位内嵌静态 smbd 二进制
            val smbdBin = findSmbdBinary()
                ?: error("未找到内嵌 SMB2/3 服务端二进制（libtransport_smb.so）")

            val listenPort = writeSmbConfig(settings, nodes, useMsdfsQuickAccess)

            // 必须使用标准 -D 守护进程模式让 smbd 独立 setsid() 建新进程组，禁止传 --no-process-group
            val startRes = RootShellHelper.exec("'$smbdBin' -s '$SMB_CONF_PATH' -D")
            kotlinx.coroutines.delay(500L)
            val alive = isSmbdAlive()
            if (!startRes.isSuccess || !alive) {
                val logTail = RootShellHelper.exec("tail -n 20 '$SMB_LOG_PATH' 2>/dev/null").out.joinToString("\n")
                AppLogger.error(TAG, "smbd 未能正常驻留 (code=${startRes.code}): $logTail")
                error("SMB 服务启动失败：${logTail.lines().lastOrNull().orEmpty().ifBlank { "请查看运行日志" }}")
            }

            if (hotspot.interfaceName.isNotBlank()) {
                val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
                val fwd = RootShellHelper.exec(
                    "iptables -C INPUT -i '$escIface' -p tcp --dport $listenPort -j ACCEPT 2>/dev/null || iptables -I INPUT -i '$escIface' -p tcp --dport $listenPort -j ACCEPT"
                )
                portRuleAdded = fwd.isSuccess
            }
            AppLogger.info(TAG, "SMB 服务已启动: $mappingAddress (port=$listenPort, bin=$smbdBin)")
        }.onFailure {
            stop()
        }
    }

    override suspend fun onConfigChanged(settings: AppSettings, nodes: List<VirtualNode>) = withContext(Dispatchers.IO) {
        if (!isSmbdAlive()) return@withContext
        val useMsdfsQuickAccess = shouldUseMsdfsQuickAccess(settings, nodes)
        RootShellHelper.exec("rm -rf '$MOUNT_ROOT'", "mkdir -p '$MOUNT_ROOT'", "chmod 755 '$MOUNT_ROOT'")
        buildSymlinkTree(nodes, useMsdfsQuickAccess)
        writeSmbConfig(settings, nodes, useMsdfsQuickAccess)
        reloadSmbd()
        AppLogger.info(TAG, "SMB 配置与目录树已热重载（只读=${settings.readOnly}, 快速访问可写=${settings.quickAccessAlwaysWritable}）")
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        stopExistingSmbd()
        if (portRuleAdded && hotspot.interfaceName.isNotBlank()) {
            val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
            val listenPort = if (settingsProvider().smbForwardPort445) 445 else INTERNAL_SMB_PORT
            RootShellHelper.exec(
                "iptables -D INPUT -i '$escIface' -p tcp --dport $listenPort -j ACCEPT 2>/dev/null || true"
            )
            portRuleAdded = false
        }
        // 仅清理符号链接树与临时运行文件，不会触及任何目标真实目录
        RootShellHelper.exec("rm -rf '$MOUNT_ROOT' '$SMB_CONF_PATH' '$SMB_PASSWD_PATH'")
        AppLogger.info(TAG, "SMB 服务已停止并清理临时目录")
    }

    private fun isQuickAccessNode(node: VirtualNode): Boolean =
        node.type == VirtualNodeType.QUICK_ACCESS_DIR ||
            node.realPath == com.lff.transport.core.vfs.QuickAccessHelper.QUICK_ACCESS_PATH

    private fun shouldUseMsdfsQuickAccess(settings: AppSettings, nodes: List<VirtualNode>): Boolean {
        if (!settings.readOnly || !settings.quickAccessAlwaysWritable) return false
        val hasQuickAccess = nodes.any { isQuickAccessNode(it) }
        val hasOtherMapped = nodes.any { it.isRealMapping && !isQuickAccessNode(it) }
        return hasQuickAccess && hasOtherMapped
    }

    private suspend fun writeSmbConfig(
        settings: AppSettings,
        nodes: List<VirtualNode>,
        useMsdfsQuickAccess: Boolean
    ): Int {
        val hasQuickAccess = nodes.any { isQuickAccessNode(it) }
        val hasOtherMapped = nodes.any { it.isRealMapping && !isQuickAccessNode(it) }
        val onlyQuickAccess = hasQuickAccess && !hasOtherMapped
        val effectiveMainReadOnly = settings.readOnly && !(settings.quickAccessAlwaysWritable && onlyQuickAccess)
        val readOnlyFlag = if (effectiveMainReadOnly) "yes" else "no"
        val guestFlag = if (settings.allowAnonymous) "yes" else "no"
        val mapToGuest = if (settings.allowAnonymous) "Bad User" else "Never"

        val authUser = settings.username.trim().ifBlank { "transport" }
        if (!settings.allowAnonymous) {
            val ntHash = computeNtHashHex(settings.password)
            val passwdLine = "$authUser:0:XXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX:$ntHash:[U          ]:LCT-00000001:"
            val escPasswd = RootShellHelper.escapeSingleQuotes(passwdLine)
            RootShellHelper.exec(
                "printf '%s\\n' '$escPasswd' > '$SMB_PASSWD_PATH'",
                "chmod 600 '$SMB_PASSWD_PATH'"
            )
        } else {
            RootShellHelper.exec(": > '$SMB_PASSWD_PATH'", "chmod 600 '$SMB_PASSWD_PATH'")
        }

        val listenPort = if (settings.smbForwardPort445) 445 else INTERNAL_SMB_PORT
        val shareAuthLine = if (!settings.allowAnonymous) "  valid users = $authUser" else ""
        val msdfsRootLine = if (useMsdfsQuickAccess) "  msdfs root = yes" else ""

        // 当同时存在普通只读映射目录与可写快速访问目录时，通过 MSDFS 透明重定向快速访问目录到隐藏可写共享
        val hiddenQuickShare = if (useMsdfsQuickAccess) {
            val quickNode = nodes.firstOrNull { isQuickAccessNode(it) }
            val quickBacking = quickNode?.realPath?.let { toRootBackingPath(it) } ?: "/data/media/0/Transport"
            val escBacking = RootShellHelper.escapeSingleQuotes(quickBacking)
            RootShellHelper.exec("mkdir -p '$escBacking'")
            """

            [$QUICK_ACCESS_HIDDEN_SHARE]
              path = $quickBacking
              browseable = no
              read only = no
              guest ok = $guestFlag
              force user = root
              create mask = 0664
              directory mask = 0775
            $shareAuthLine
            """.trimIndent()
        } else {
            ""
        }

        val confContent = """
            [global]
              workgroup = WORKGROUP
              netbios name = TRANSPORT
              server string = Transport SMB
              server role = standalone server
              server min protocol = SMB2
              server max protocol = SMB3
              security = user
              ntlm auth = ntlmv2-only
              map to guest = $mapToGuest
              guest account = root
              passdb backend = smbpasswd:$SMB_PASSWD_PATH
              host msdfs = yes
              allow insecure wide links = yes
              unix extensions = no
              smb ports = $listenPort
              interfaces = $bindIp 127.0.0.1
              bind interfaces only = yes
              load printers = no
              printing = bsd
              printcap name = /dev/null
              disable spoolss = yes
              pid directory = $RUNTIME_DIR
              lock directory = $RUNTIME_DIR/lock
              state directory = $RUNTIME_DIR/state
              cache directory = $RUNTIME_DIR/cache
              private dir = $RUNTIME_DIR/private
              ncalrpc dir = $RUNTIME_DIR/ncalrpc
              log file = $SMB_LOG_PATH
              max log size = 256
              log level = 1

            [$shareName]
              path = $MOUNT_ROOT
              browseable = yes
              read only = $readOnlyFlag
              guest ok = $guestFlag
              follow symlinks = yes
              wide links = yes
              force user = root
              create mask = 0664
              directory mask = 0775
            $msdfsRootLine
            $shareAuthLine
            $hiddenQuickShare
        """.trimIndent()

        val escConf = RootShellHelper.escapeSingleQuotes(confContent)
        RootShellHelper.exec("printf '%s\\n' '$escConf' > '$SMB_CONF_PATH'")
        return listenPort
    }

    private suspend fun reloadSmbd() {
        RootShellHelper.exec(
            """
            for pf in '$RUNTIME_DIR'/*.pid; do
              if [ -f "${'$'}pf" ]; then
                PID=${'$'}(cat "${'$'}pf" 2>/dev/null)
                if [ -n "${'$'}PID" ] && [ "${'$'}PID" -gt 1 ] 2>/dev/null; then
                  kill -HUP "${'$'}PID" 2>/dev/null || true
                fi
              fi
            done
            """.trimIndent()
        )
    }

    private suspend fun stopExistingSmbd() {
        RootShellHelper.exec(
            """
            for pf in '$RUNTIME_DIR'/*.pid; do
              if [ -f "${'$'}pf" ]; then
                PID=${'$'}(cat "${'$'}pf" 2>/dev/null)
                if [ -n "${'$'}PID" ] && [ "${'$'}PID" -gt 1 ] 2>/dev/null; then
                  kill -TERM "${'$'}PID" 2>/dev/null || true
                fi
                rm -f "${'$'}pf"
              fi
            done
            """.trimIndent()
        )
    }

    private suspend fun isSmbdAlive(): Boolean {
        val res = RootShellHelper.exec(
            """
            for pf in '$RUNTIME_DIR'/*.pid; do
              if [ -f "${'$'}pf" ]; then
                PID=${'$'}(cat "${'$'}pf" 2>/dev/null)
                if [ -n "${'$'}PID" ] && kill -0 "${'$'}PID" 2>/dev/null; then
                  echo "${'$'}PID"
                fi
              fi
            done
            """.trimIndent()
        )
        return res.out.any { it.isNotBlank() }
    }

    /**
     * 使用符号链接构建虚拟目录树，并将 /storage/emulated/0 映射为底层 /data/media/0 以绕过 FUSE；
     * 在只读+快速访问可写混合模式下，将快速访问节点指向 MSDFS 可写共享目标
     */
    private suspend fun buildSymlinkTree(nodes: List<VirtualNode>, useMsdfsQuickAccess: Boolean) {
        val nodeById = nodes.associateBy { it.id }

        fun buildVirtualRelativePath(node: VirtualNode): String {
            val chain = mutableListOf<String>()
            var cur: VirtualNode? = node
            while (cur != null) {
                chain += cur.name
                cur = cur.parentId?.let { nodeById[it] }
            }
            return chain.asReversed().joinToString("/")
        }

        for (node in nodes.filter { it.type == VirtualNodeType.VIRTUAL_DIR }) {
            val rel = buildVirtualRelativePath(node)
            val dirPath = "$MOUNT_ROOT/$rel"
            val escDir = RootShellHelper.escapeSingleQuotes(dirPath)
            RootShellHelper.exec("mkdir -p '$escDir'")
        }

        for (node in nodes.filter { it.isRealMapping }) {
            val rawReal = node.realPath ?: continue
            val rel = buildVirtualRelativePath(node)
            val linkPath = "$MOUNT_ROOT/$rel"
            val parentDir = linkPath.substringBeforeLast('/')
            val escParent = RootShellHelper.escapeSingleQuotes(parentDir)
            val escLink = RootShellHelper.escapeSingleQuotes(linkPath)
            val linkTarget = if (useMsdfsQuickAccess && isQuickAccessNode(node)) {
                "msdfs:$bindIp\\$QUICK_ACCESS_HIDDEN_SHARE"
            } else {
                toRootBackingPath(rawReal)
            }
            val escTarget = RootShellHelper.escapeSingleQuotes(linkTarget)
            RootShellHelper.exec(
                "mkdir -p '$escParent'",
                "ln -sfn '$escTarget' '$escLink'"
            )
        }
    }

    private fun toRootBackingPath(path: String): String = when {
        path == "/storage/emulated/0" -> "/data/media/0"
        path.startsWith("/storage/emulated/0/") -> "/data/media/0/" + path.removePrefix("/storage/emulated/0/")
        path == "/sdcard" -> "/data/media/0"
        path.startsWith("/sdcard/") -> "/data/media/0/" + path.removePrefix("/sdcard/")
        else -> path
    }

    private fun findSmbdBinary(): String? {
        val candidates = listOf(
            "${context.applicationInfo.nativeLibraryDir}/libtransport_smb.so",
            "/data/local/tmp/smbd",
            "/data/data/com.termux/files/usr/bin/smbd",
            "/system/bin/smbd"
        )
        return candidates.firstOrNull { File(it).exists() }
    }

    /**
     * 纯 Kotlin 实现 MD4(UTF-16LE(password)) 计算 Samba 所需 32 位大写 NT Hash
     */
    private fun computeNtHashHex(password: String): String {
        val msg = password.toByteArray(Charsets.UTF_16LE)
        val bitLen = msg.size.toLong() * 8L
        val padLen = ((56 - (msg.size + 1) % 64) + 64) % 64
        val padded = ByteArray(msg.size + 1 + padLen + 8)
        System.arraycopy(msg, 0, padded, 0, msg.size)
        padded[msg.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[padded.size - 8 + i] = ((bitLen ushr (8 * i)) and 0xFFL).toByte()
        }

        var a = 0x67452301
        var b = 0xefcdab89.toInt()
        var c = 0x98badcfe.toInt()
        var d = 0x10325476

        fun rotl(v: Int, s: Int): Int = (v shl s) or (v ushr (32 - s))
        fun f(x: Int, y: Int, z: Int): Int = (x and y) or (x.inv() and z)
        fun g(x: Int, y: Int, z: Int): Int = (x and y) or (x and z) or (y and z)
        fun h(x: Int, y: Int, z: Int): Int = x xor y xor z

        val x = IntArray(16)
        var offset = 0
        while (offset < padded.size) {
            for (i in 0 until 16) {
                val j = offset + i * 4
                x[i] = (padded[j].toInt() and 0xFF) or
                    ((padded[j + 1].toInt() and 0xFF) shl 8) or
                    ((padded[j + 2].toInt() and 0xFF) shl 16) or
                    ((padded[j + 3].toInt() and 0xFF) shl 24)
            }
            val aa = a; val bb = b; val cc = c; val dd = d

            val r1 = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15)
            val s1 = intArrayOf(3, 7, 11, 19)
            for (i in 0 until 16 step 4) {
                a = rotl(a + f(b, c, d) + x[r1[i]], s1[0])
                d = rotl(d + f(a, b, c) + x[r1[i + 1]], s1[1])
                c = rotl(c + f(d, a, b) + x[r1[i + 2]], s1[2])
                b = rotl(b + f(c, d, a) + x[r1[i + 3]], s1[3])
            }

            val r2 = intArrayOf(0, 4, 8, 12, 1, 5, 9, 13, 2, 6, 10, 14, 3, 7, 11, 15)
            val s2 = intArrayOf(3, 5, 9, 13)
            for (i in 0 until 16 step 4) {
                a = rotl(a + g(b, c, d) + x[r2[i]] + 0x5a827999, s2[0])
                d = rotl(d + g(a, b, c) + x[r2[i + 1]] + 0x5a827999, s2[1])
                c = rotl(c + g(d, a, b) + x[r2[i + 2]] + 0x5a827999, s2[2])
                b = rotl(b + g(c, d, a) + x[r2[i + 3]] + 0x5a827999, s2[3])
            }

            val r3 = intArrayOf(0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15)
            val s3 = intArrayOf(3, 9, 11, 15)
            for (i in 0 until 16 step 4) {
                a = rotl(a + h(b, c, d) + x[r3[i]] + 0x6ed9eba1, s3[0])
                d = rotl(d + h(a, b, c) + x[r3[i + 1]] + 0x6ed9eba1, s3[1])
                c = rotl(c + h(d, a, b) + x[r3[i + 2]] + 0x6ed9eba1, s3[2])
                b = rotl(b + h(c, d, a) + x[r3[i + 3]] + 0x6ed9eba1, s3[3])
            }

            a += aa; b += bb; c += cc; d += dd
            offset += 64
        }

        val out = ByteArray(16)
        val words = intArrayOf(a, b, c, d)
        for (i in 0 until 4) {
            out[i * 4] = (words[i] and 0xFF).toByte()
            out[i * 4 + 1] = ((words[i] ushr 8) and 0xFF).toByte()
            out[i * 4 + 2] = ((words[i] ushr 16) and 0xFF).toByte()
            out[i * 4 + 3] = ((words[i] ushr 24) and 0xFF).toByte()
        }
        return out.joinToString("") { "%02X".format(it) }
    }
}
