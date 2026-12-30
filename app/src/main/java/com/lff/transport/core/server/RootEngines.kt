package com.lff.transport.core.server

import android.content.Context
import android.net.wifi.WifiManager
import com.lff.transport.core.hotspot.HotspotInfo
import com.lff.transport.core.log.AppLogger
import com.lff.transport.core.root.RootShellHelper
import com.lff.transport.core.vfs.VirtualFileSystem
import com.lff.transport.data.model.AppSettings
import com.lff.transport.data.model.NetworkMode
import com.lff.transport.data.model.RootTransportProtocol
import com.lff.transport.data.model.VirtualNode
import com.lff.transport.data.model.VirtualNodeType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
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
    private var multicastRuleAdded = false

    private val cleanHost = initialSettings.mdnsHostName
        .trim()
        .removeSuffix(".local")
        .ifBlank { "transport" }
    private val useSmb = initialSettings.mdnsProtocol == RootTransportProtocol.SMB
    private val shareName = initialSettings.smbShareName.trim().ifBlank { "Transport" }

    private val smbPort = if (initialSettings.smbForwardPort445) 445 else 4450
    override val activePort: Int = if (useSmb) smbPort else initialSettings.mdnsPort
    private fun addressFor(host: String) = if (useSmb) {
        "\\\\$host\\$shareName"
    } else {
        "ftp://$host:${initialSettings.mdnsPort}"
    }

    override val mappingAddress: String
        get() = addressFor(jmdns?.hostName?.trimEnd('.')?.takeIf { it.isNotBlank() } ?: "$cleanHost.local")
    val fallbackAddress: String = addressFor(hotspot.ipAddress)

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!RootShellHelper.requestRootAccess()) {
                error("未获取到 ROOT 权限，无法启动 mDNS 映射")
            }

            // 获取系统组播锁并仅添加本引擎需要的组播规则
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifiManager.createMulticastLock("TransportMdnsLock").apply {
                setReferenceCounted(false)
                acquire()
            }

            if (hotspot.interfaceName.isNotBlank()) {
                val iface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
                if (initialSettings.networkMode != NetworkMode.WIFI) {
                    val routeRes = RootShellHelper.exec(
                        "if ip route show 224.0.0.0/4 dev '$iface' 2>/dev/null | grep -q .; then echo ROUTE_EXISTS; elif ip route add 224.0.0.0/4 dev '$iface'; then echo ROUTE_ADDED; else echo ROUTE_FAILED; fi"
                    )
                    multicastRouteAdded = routeRes.out.any { it.trim() == "ROUTE_ADDED" }
                    if (!routeRes.isSuccess || routeRes.out.any { it.trim() == "ROUTE_FAILED" }) error("无法配置热点组播路由")
                }
                val ruleRes = RootShellHelper.exec(
                    "if iptables -C INPUT -i '$iface' -p udp --dport 5353 -j ACCEPT 2>/dev/null; then echo RULE_EXISTS; elif iptables -I INPUT -i '$iface' -p udp --dport 5353 -j ACCEPT; then echo RULE_ADDED; else echo RULE_FAILED; fi"
                )
                multicastRuleAdded = ruleRes.out.any { it.trim() == "RULE_ADDED" }
                if (!ruleRes.isSuccess || ruleRes.out.any { it.trim() == "RULE_FAILED" }) error("无法开放 mDNS 组播端口")
            }

            if (useSmb) {
                val extraCleanup = buildList {
                    if (multicastRouteAdded && hotspot.interfaceName.isNotBlank()) {
                        val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
                        add("ip route del 224.0.0.0/4 dev '$escIface' 2>/dev/null || true")
                    }
                    if (multicastRuleAdded && hotspot.interfaceName.isNotBlank()) {
                        val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
                        add("iptables -D INPUT -i '$escIface' -p udp --dport 5353 -j ACCEPT 2>/dev/null || true")
                    }
                }
                val smb = SmbRootEngine(
                    context = context,
                    hotspot = hotspot,
                    settingsProvider = settingsProvider,
                    nodesProvider = nodesProvider,
                    onClientCountChanged = onClientCountChanged,
                    onActivity = onActivity,
                    extraCleanupCommands = extraCleanup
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
            jmdns = mdns
            val serviceType = if (useSmb) "_smb._tcp.local." else "_ftp._tcp.local."
            val servicePort = if (useSmb) smbPort else initialSettings.mdnsPort
            val serviceInfo = ServiceInfo.create(
                serviceType,
                cleanHost,
                servicePort,
                "path=/"
            )
            mdns.registerService(serviceInfo)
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
        if (hotspot.interfaceName.isNotBlank()) {
            val iface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
            if (multicastRouteAdded) {
                RootShellHelper.exec("ip route del 224.0.0.0/4 dev '$iface' 2>/dev/null || true")
                multicastRouteAdded = false
            }
            if (multicastRuleAdded) {
                RootShellHelper.exec("iptables -D INPUT -i '$iface' -p udp --dport 5353 -j ACCEPT 2>/dev/null || true")
                multicastRuleAdded = false
            }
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
    private var fixedAddressAdded = false
    private var fixedRouteAdded = false
    private var fixedInputRuleAdded = false

    private val targetIp = initialSettings.activeFixedIpAddress.trim().ifBlank {
        if (initialSettings.networkMode == NetworkMode.WIFI) "" else "192.168.43.1"
    }
    private val useSmb = initialSettings.fixedIpProtocol == RootTransportProtocol.SMB
    private val shareName = initialSettings.smbShareName.trim().ifBlank { "Transport" }

    private val smbPort = if (initialSettings.smbForwardPort445) 445 else 4450
    override val activePort: Int = if (useSmb) smbPort else initialSettings.fixedIpPort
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
            if (targetIp.isBlank()) {
                error("请先在设置中填写 Wi-Fi 固定 IP 地址")
            }
            val addressParts = targetIp.split('.')
            if (addressParts.size != 4 || addressParts.any { part -> part.toIntOrNull()?.let { it in 0..255 } != true }) {
                error("固定 IP 地址格式无效: $targetIp")
            }
            val iface = hotspot.interfaceName.ifBlank { error("未识别到共享网卡，无法配置固定 IP") }
            validateAddressNotOnAnotherInterface(targetIp, iface)
            val escIface = RootShellHelper.escapeSingleQuotes(iface)

            // 保留网卡现有地址和默认路由，仅添加尚未配置的固定地址与防火墙规则
            val setupScript = """
                if ip -4 addr show dev '$escIface' | grep -Fq 'inet $targetIp/'; then
                  echo ADDRESS_EXISTS
                elif ip addr add $targetIp/32 dev '$escIface'; then
                  echo ADDRESS_ADDED
                else
                  echo ADDRESS_FAILED
                fi
                if ip route show table local $targetIp/32 dev '$escIface' 2>/dev/null | grep -q .; then
                  echo ROUTE_EXISTS
                elif ip route add local $targetIp/32 dev '$escIface' table local; then
                  echo ROUTE_ADDED
                else
                  echo ROUTE_FAILED
                fi
                if [ '$useSmb' = 'false' ]; then
                  if iptables -C INPUT -i '$escIface' -d $targetIp -p tcp --dport ${initialSettings.fixedIpPort} -j ACCEPT 2>/dev/null; then
                    echo RULE_EXISTS
                  elif iptables -I INPUT -i '$escIface' -d $targetIp -p tcp --dport ${initialSettings.fixedIpPort} -j ACCEPT; then
                    echo RULE_ADDED
                  else
                    echo RULE_FAILED
                  fi
                fi
            """.trimIndent()

            val res = RootShellHelper.exec(setupScript)
            fixedAddressAdded = res.out.any { it.trim() == "ADDRESS_ADDED" }
            fixedRouteAdded = res.out.any { it.trim() == "ROUTE_ADDED" }
            fixedInputRuleAdded = res.out.any { it.trim() == "RULE_ADDED" }
            if (!res.isSuccess || res.out.any { it.trim().endsWith("_FAILED") }) {
                error("配置固定 IP 失败，请检查运行日志")
            }
            AppLogger.info(TAG, "已在 $iface 配置固定 IP $targetIp")

            if (useSmb) {
                val extraCleanup = buildList {
                    if (fixedInputRuleAdded) add("iptables -D INPUT -i '$escIface' -d $targetIp -p tcp --dport ${initialSettings.fixedIpPort} -j ACCEPT 2>/dev/null || true")
                    if (fixedRouteAdded) add("ip route del local $targetIp/32 dev '$escIface' table local 2>/dev/null || true")
                    if (fixedAddressAdded) add("ip addr del $targetIp/32 dev '$escIface' 2>/dev/null || true")
                }
                val smb = SmbRootEngine(
                    context = context,
                    hotspot = hotspot,
                    settingsProvider = settingsProvider,
                    nodesProvider = nodesProvider,
                    overrideBindIp = targetIp,
                    onClientCountChanged = onClientCountChanged,
                    onActivity = onActivity,
                    extraCleanupCommands = extraCleanup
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
                    val natRule = "PREROUTING -i '$escIface' -d $targetIp -p tcp --dport 21 -j DNAT --to-destination $targetIp:${initialSettings.fixedIpPort}"
                    val fwd = RootShellHelper.exec(
                        "if iptables -t nat -C $natRule 2>/dev/null; then echo RULE_EXISTS; elif iptables -t nat -A $natRule; then echo RULE_ADDED; else echo RULE_FAILED; fi"
                    )
                    port21Forwarded = fwd.out.any { it.trim() == "RULE_ADDED" }
                    if (!fwd.isSuccess || fwd.out.any { it.trim() == "RULE_FAILED" }) error("无法配置 FTP 21 端口转发")
                    if (port21Forwarded) {
                        AppLogger.info(TAG, "已启用 21 -> $targetIp:${initialSettings.fixedIpPort} 端口转发")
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
                    "iptables -t nat -D PREROUTING -i '$escIface' -d $targetIp -p tcp --dport 21 -j DNAT --to-destination $targetIp:${initialSettings.fixedIpPort} 2>/dev/null"
                )
                port21Forwarded = false
            }
            if (fixedAddressAdded || fixedRouteAdded || fixedInputRuleAdded) {
                val cleanupCmds = buildList {
                    if (fixedInputRuleAdded) add("iptables -D INPUT -i '$escIface' -d $targetIp -p tcp --dport ${initialSettings.fixedIpPort} -j ACCEPT 2>/dev/null || true")
                    if (fixedRouteAdded) add("ip route del local $targetIp/32 dev '$escIface' table local 2>/dev/null || true")
                    if (fixedAddressAdded) add("ip addr del $targetIp/32 dev '$escIface' 2>/dev/null || true")
                }
                if (cleanupCmds.isNotEmpty()) RootShellHelper.exec(*cleanupCmds.toTypedArray())
                fixedAddressAdded = false
                fixedRouteAdded = false
                fixedInputRuleAdded = false
            }
        }
        AppLogger.info(TAG, "固定 IP 映射已停止")
    }

    private fun validateAddressNotOnAnotherInterface(target: String, interfaceName: String) {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return
        while (interfaces.hasMoreElements()) {
            val existingInterface = interfaces.nextElement()
            if (existingInterface.name == interfaceName) continue
            if (existingInterface.interfaceAddresses.any { it.address.hostAddress == target }) {
                error("固定 IP 已配置在其他网卡上")
            }
        }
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
    private val overrideBindIp: String? = null,
    private val onClientCountChanged: ((Int) -> Unit)? = null,
    private val onActivity: (() -> Unit)? = null,
    private val extraCleanupCommands: List<String> = emptyList()
) : ShareEngine {
    companion object {
        private const val TAG = "SmbEngine"
        private const val RUNTIME_DIR = "/data/local/tmp/transport_smb"
        private const val SMB_CONF_PATH = "/data/local/tmp/transport_smb/smb.conf"
        private const val SMB_PASSWD_PATH = "/data/local/tmp/transport_smb/smbpasswd"
        private const val SMB_LOG_PATH = "/data/local/tmp/transport_smb/smbd.log"
        private const val WATCHDOG_PID_PATH = "/data/local/tmp/transport_smb/watchdog.pid"
        private const val CLEANUP_SCRIPT_PATH = "/data/local/tmp/transport_smb/cleanup_on_exit.sh"
        private const val INTERNAL_SMB_PORT = 4450

        /**
         * 生成精准终止所有内嵌 smbd（含已建立连接派生的子工作进程）的高效脚本，仅匹配 libtransport_smb.so
         */
        private fun buildStopAllSmbdScript(): String = """
            FOUND=0
            for pf in '$RUNTIME_DIR'/*.pid; do
              [ -f "${'$'}pf" ] || continue
              [ "${'$'}pf" = "$WATCHDOG_PID_PATH" ] && continue
              PID=${'$'}(cat "${'$'}pf" 2>/dev/null)
              if [ -n "${'$'}PID" ] && [ "${'$'}PID" -gt 1 ] 2>/dev/null; then
                kill -TERM "${'$'}PID" 2>/dev/null || true
                FOUND=1
              fi
              rm -f "${'$'}pf"
            done
            for PID in ${'$'}(ps -A -o PID,ARGS 2>/dev/null | awk '/libtransport_smb\.so/ && !/awk/ {print ${'$'}1}'); do
              if [ "${'$'}PID" -gt 1 ] 2>/dev/null; then
                kill -TERM "${'$'}PID" 2>/dev/null || true
                FOUND=1
              fi
            done
            if [ "${'$'}FOUND" = "1" ]; then
              sleep 0.2 2>/dev/null || sleep 1
              for PID in ${'$'}(ps -A -o PID,ARGS 2>/dev/null | awk '/libtransport_smb\.so/ && !/awk/ {print ${'$'}1}'); do
                [ "${'$'}PID" -gt 1 ] 2>/dev/null && kill -KILL "${'$'}PID" 2>/dev/null || true
              done
            fi
        """.trimIndent()

        /**
         * 冷启动兜底：若应用曾被系统强杀导致 smbd（含子进程）或看门狗残留，精准终止并清理符号链接
         */
        suspend fun cleanupOrphanIfNeeded(context: Context) = withContext(Dispatchers.IO) {
            val check = RootShellHelper.exec(
                """
                if [ -f '$CLEANUP_SCRIPT_PATH' ] || ls '$RUNTIME_DIR'/*.pid >/dev/null 2>&1; then
                  echo "found"
                elif ps -A -o ARGS 2>/dev/null | grep -q 'libtransport_smb\.so'; then
                  echo "found"
                fi
                """.trimIndent()
            )
            if (check.out.none { it.trim() == "found" }) return@withContext
            val shareRoot = RootShellHelper.escapeSingleQuotes(
                com.lff.transport.core.vfs.AppStorageHelper.getStorageRootDir(context).absolutePath
            )
            RootShellHelper.exec(
                """
                if [ -f '$WATCHDOG_PID_PATH' ]; then
                  WPID=${'$'}(cat '$WATCHDOG_PID_PATH' 2>/dev/null)
                  [ -n "${'$'}WPID" ] && [ "${'$'}WPID" -gt 1 ] 2>/dev/null && kill -TERM "${'$'}WPID" 2>/dev/null || true
                  rm -f '$WATCHDOG_PID_PATH'
                fi
                if [ -f '$CLEANUP_SCRIPT_PATH' ]; then
                  sh '$CLEANUP_SCRIPT_PATH' 2>/dev/null || true
                  rm -f '$CLEANUP_SCRIPT_PATH'
                fi
                """.trimIndent(),
                buildStopAllSmbdScript(),
                "find '$shareRoot' -type l -delete 2>/dev/null || true",
                "rm -f '$SMB_CONF_PATH' '$SMB_PASSWD_PATH'"
            )
            AppLogger.info(TAG, "已清理残留的 SMB 孤儿进程与临时映射")
        }
    }

    // 直接复用应用私有持久化数据目录作为 SMB 共享根，保留电脑新增的文件与空文件夹
    private val persistentShareRoot: String
        get() = com.lff.transport.core.vfs.AppStorageHelper.getStorageRootDir(context).absolutePath

    private val engineMutex = Mutex()
    private var portRuleAdded = false
    private var activeListenPort: Int = INTERNAL_SMB_PORT
    private var monitorScope: CoroutineScope? = null
    private var monitorJob: Job? = null
    private val bindIp: String = overrideBindIp?.takeIf { it.isNotBlank() } ?: hotspot.ipAddress
    private val shareName: String
        get() = sanitizeConfigToken(settingsProvider().smbShareName, "Transport")

    override val activePort: Int
        get() = if (settingsProvider().smbForwardPort445) 445 else INTERNAL_SMB_PORT
    override val mappingAddress: String
        get() = "\\\\$bindIp\\$shareName"

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            runCatching {
                if (!RootShellHelper.requestRootAccess()) {
                    error("未获取到 ROOT 权限，无法启动 SMB 映射")
                }

                val settings = settingsProvider()
                val nodes = nodesProvider()

                // 1. 清理残留进程并准备隔离运行目录与持久化共享根（不删除已有存储文件与空文件夹）
                stopAppExitWatchdog()
                stopExistingSmbd()
                val escShareRoot = RootShellHelper.escapeSingleQuotes(persistentShareRoot)
                RootShellHelper.exec(
                    "mkdir -p '$RUNTIME_DIR/lock' '$RUNTIME_DIR/state' '$RUNTIME_DIR/cache' '$RUNTIME_DIR/private' '$RUNTIME_DIR/ncalrpc' '$escShareRoot'",
                    "chmod 755 '$RUNTIME_DIR' '$RUNTIME_DIR/ncalrpc' '$escShareRoot'"
                )
                clearMappingSymlinks()
                buildSymlinkTree(nodes)

                // 2. 定位内嵌静态 smbd 二进制
                val smbdBin = findSmbdBinary()
                    ?: error("未找到内嵌 SMB2/3 服务端二进制（libtransport_smb.so）")

                val listenPort = writeSmbConfig(settings)
                activeListenPort = listenPort

                // 必须使用标准 -D 守护进程模式让 smbd 独立 setsid() 建新进程组，禁止传 --no-process-group
                val startRes = RootShellHelper.exec("'$smbdBin' -s '$SMB_CONF_PATH' -D")
                var alive = false
                for (attempt in 0 until 6) {
                    delay(80L)
                    if (isSmbdAlive()) {
                        alive = true
                        break
                    }
                }
                if (!startRes.isSuccess || !alive) {
                    val logTail = RootShellHelper.exec("tail -n 20 '$SMB_LOG_PATH' 2>/dev/null").out.joinToString("\n")
                    AppLogger.error(TAG, "smbd 未能正常驻留 (code=${startRes.code}): $logTail")
                    error("SMB 服务启动失败：${logTail.lines().lastOrNull().orEmpty().ifBlank { "请查看运行日志" }}")
                }

                if (hotspot.interfaceName.isNotBlank()) {
                    val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
                    val fwd = RootShellHelper.exec(
                        "if iptables -C INPUT -i '$escIface' -d $bindIp -p tcp --dport $listenPort -j ACCEPT 2>/dev/null; then echo RULE_EXISTS; elif iptables -I INPUT -i '$escIface' -d $bindIp -p tcp --dport $listenPort -j ACCEPT; then echo RULE_ADDED; else echo RULE_FAILED; fi"
                    )
                    portRuleAdded = fwd.out.any { it.trim() == "RULE_ADDED" }
                    if (!fwd.isSuccess || fwd.out.any { it.trim() == "RULE_FAILED" }) {
                        error("无法开放 SMB 端口")
                    }
                }
                startAppExitWatchdog(listenPort)
                startClientMonitor(listenPort)
                AppLogger.info(TAG, "SMB 服务已启动: $mappingAddress (port=$listenPort, bin=$smbdBin)")
            }.onFailure {
                stopLocked()
            }
        }
    }

    override suspend fun onConfigChanged(settings: AppSettings, nodes: List<VirtualNode>) = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            if (!isSmbdAlive()) return@withLock
            clearMappingSymlinks()
            buildSymlinkTree(nodes)
            writeSmbConfig(settings)
            reloadSmbd()
            AppLogger.info(TAG, "SMB 配置与目录树已热重载（只读=${settings.readOnly}）")
        }
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            stopLocked()
        }
    }

    private suspend fun stopLocked() {
        stopAppExitWatchdog()
        stopClientMonitor()
        stopExistingSmbd()
        if (portRuleAdded && hotspot.interfaceName.isNotBlank()) {
            val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
            RootShellHelper.exec(
                "iptables -D INPUT -i '$escIface' -d $bindIp -p tcp --dport $activeListenPort -j ACCEPT 2>/dev/null || true"
            )
            portRuleAdded = false
        }
        // 仅清理映射符号链接与临时配置文件，保留应用数据目录中电脑新增的文件与空文件夹
        clearMappingSymlinks()
        RootShellHelper.exec("rm -f '$SMB_CONF_PATH' '$SMB_PASSWD_PATH' '$CLEANUP_SCRIPT_PATH'")
        onClientCountChanged?.invoke(0)
        AppLogger.info(TAG, "SMB 服务已停止并保留应用存储数据")
    }

    /**
     * 启动独立进程看门狗：每 5 秒监听一次本应用进程 PID，一旦应用在最近任务被划掉或遭系统 SIGKILL，
     * 5 秒内自动终止全部 smbd 进程（含活跃连接子进程）并清理防火墙规则与临时符号链接
     */
    private suspend fun startAppExitWatchdog(listenPort: Int) {
        stopAppExitWatchdog()
        val appPid = android.os.Process.myPid()
        val escShareRoot = RootShellHelper.escapeSingleQuotes(persistentShareRoot)
        val cleanupLines = mutableListOf<String>()
        cleanupLines += "#!/system/bin/sh"
        cleanupLines += buildStopAllSmbdScript()
        if (hotspot.interfaceName.isNotBlank()) {
            val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
            if (portRuleAdded) {
                cleanupLines += "iptables -D INPUT -i '$escIface' -d $bindIp -p tcp --dport $listenPort -j ACCEPT 2>/dev/null || true"
            }
        }
        cleanupLines += extraCleanupCommands
        cleanupLines += "find '$escShareRoot' -type l -delete 2>/dev/null || true"
        cleanupLines += "rm -f '$SMB_CONF_PATH' '$SMB_PASSWD_PATH'"

        val escScript = RootShellHelper.escapeSingleQuotes(cleanupLines.joinToString("\n"))
        RootShellHelper.exec(
            "printf '%s\\n' '$escScript' > '$CLEANUP_SCRIPT_PATH'",
            "chmod 700 '$CLEANUP_SCRIPT_PATH'",
            "nohup sh -c 'echo \$\$ > \"$WATCHDOG_PID_PATH\"; while [ -d \"/proc/$appPid\" ]; do sleep 5; done; sh \"$CLEANUP_SCRIPT_PATH\"; rm -f \"$WATCHDOG_PID_PATH\" \"$CLEANUP_SCRIPT_PATH\"' </dev/null >/dev/null 2>&1 &"
        )
    }

    private suspend fun stopAppExitWatchdog() {
        RootShellHelper.exec(
            """
            if [ -f '$WATCHDOG_PID_PATH' ]; then
              WPID=${'$'}(cat '$WATCHDOG_PID_PATH' 2>/dev/null)
              if [ -n "${'$'}WPID" ] && [ "${'$'}WPID" -gt 1 ] 2>/dev/null; then
                kill -TERM "${'$'}WPID" 2>/dev/null || true
              fi
              rm -f '$WATCHDOG_PID_PATH'
            fi
            rm -f '$CLEANUP_SCRIPT_PATH'
            """.trimIndent()
        )
    }

    /**
     * 周期性统计监听端口上的已建立 TCP 会话数并上报活跃时间，避免 SMB 传输被空闲超时误停
     */
    private fun startClientMonitor(listenPort: Int) {
        stopClientMonitor()
        if (onClientCountChanged == null && onActivity == null) return
        val hexPort = listenPort.toString(16).uppercase().padStart(4, '0')
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        monitorScope = scope
        monitorJob = scope.launch {
            var lastCount = -1
            while (isActive) {
                val res = RootShellHelper.exec(
                    "awk '\$2 ~ /:$hexPort$/ && \$4 == \"01\" { c++ } END { print c+0 }' /proc/net/tcp /proc/net/tcp6 2>/dev/null"
                )
                val count = res.out.firstOrNull()?.trim()?.toIntOrNull() ?: 0
                if (count > 0) {
                    onActivity?.invoke()
                }
                if (count != lastCount) {
                    lastCount = count
                    onClientCountChanged?.invoke(count)
                }
                delay(10_000L)
            }
        }
    }

    private fun stopClientMonitor() {
        monitorJob?.cancel()
        monitorJob = null
        monitorScope?.cancel()
        monitorScope = null
    }

    private fun sanitizeConfigToken(raw: String, fallback: String): String {
        val cleaned = raw.trim().replace(Regex("[\\r\\n\\[\\]:\\\\/]"), "")
        return cleaned.ifBlank { fallback }
    }

    private suspend fun writeSmbConfig(settings: AppSettings): Int {
        val readOnlyFlag = if (settings.readOnly) "yes" else "no"
        val guestFlag = if (settings.allowAnonymous) "yes" else "no"
        val mapToGuest = if (settings.allowAnonymous) "Bad User" else "Never"

        val authUser = sanitizeConfigToken(settings.username, "transport")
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
              path = $persistentShareRoot
              browseable = yes
              read only = $readOnlyFlag
              guest ok = $guestFlag
              follow symlinks = yes
              wide links = yes
              force user = root
              create mask = 0666
              force create mode = 0666
              directory mask = 0777
              force directory mode = 0777
            $shareAuthLine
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
        RootShellHelper.exec(buildStopAllSmbdScript())
    }

    private suspend fun isSmbdAlive(): Boolean {
        val res = RootShellHelper.exec(
            """
            for pf in '$RUNTIME_DIR'/*.pid; do
              [ -f "${'$'}pf" ] || continue
              [ "${'$'}pf" = "$WATCHDOG_PID_PATH" ] && continue
              PID=${'$'}(cat "${'$'}pf" 2>/dev/null)
              if [ -n "${'$'}PID" ] && kill -0 "${'$'}PID" 2>/dev/null; then
                echo "${'$'}PID"
              fi
            done
            """.trimIndent()
        )
        return res.out.any { it.isNotBlank() }
    }

    private suspend fun clearMappingSymlinks() {
        val escShareRoot = RootShellHelper.escapeSingleQuotes(persistentShareRoot)
        RootShellHelper.exec("find '$escShareRoot' -type l -delete 2>/dev/null || true")
    }

    /**
     * 在应用持久化存储根目录下构建映射符号链接树，并将 /storage/emulated/0 映射为底层 /data/media/0 以绕过 FUSE
     */
    private suspend fun buildSymlinkTree(nodes: List<VirtualNode>) {
        val shareRoot = persistentShareRoot
        val nodeById = nodes.associateBy { it.id }

        fun buildVirtualRelativePath(node: VirtualNode): String {
            val chain = mutableListOf<String>()
            val visited = hashSetOf<String>()
            var cur: VirtualNode? = node
            while (cur != null && visited.add(cur.id)) {
                chain += cur.name
                cur = cur.parentId?.let { nodeById[it] }
            }
            return chain.asReversed().joinToString("/")
        }

        val cmds = mutableListOf<String>()
        for (node in nodes.filter { it.type == VirtualNodeType.VIRTUAL_DIR }) {
            val rel = buildVirtualRelativePath(node)
            val dirPath = "$shareRoot/$rel"
            val escDir = RootShellHelper.escapeSingleQuotes(dirPath)
            cmds += "mkdir -p '$escDir'"
            cmds += "chmod 777 '$escDir'"
        }

        for (node in nodes.filter { it.isRealMapping }) {
            val rawReal = node.realPath ?: continue
            val backingPath = toRootBackingPath(rawReal)
            val rel = buildVirtualRelativePath(node)
            val linkPath = "$shareRoot/$rel"
            val parentDir = linkPath.substringBeforeLast('/')
            val escParent = RootShellHelper.escapeSingleQuotes(parentDir)
            val escSrc = RootShellHelper.escapeSingleQuotes(backingPath)
            val escLink = RootShellHelper.escapeSingleQuotes(linkPath)
            cmds += "mkdir -p '$escParent'"
            cmds += "chmod 777 '$escParent'"
            cmds += "ln -sfn '$escSrc' '$escLink'"
        }
        if (cmds.isNotEmpty()) {
            RootShellHelper.exec(*cmds.toTypedArray())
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
