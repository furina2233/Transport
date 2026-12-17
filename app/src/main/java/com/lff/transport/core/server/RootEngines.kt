package com.lff.transport.core.server

import android.content.Context
import android.net.wifi.WifiManager
import com.lff.transport.core.hotspot.HotspotInfo
import com.lff.transport.core.log.AppLogger
import com.lff.transport.core.root.RootShellHelper
import com.lff.transport.core.vfs.VirtualFileSystem
import com.lff.transport.data.model.AppSettings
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
}

/**
 * 常规模式：FTP 映射引擎
 */
class NormalFtpEngine(
    private val context: Context,
    private val hotspot: HotspotInfo,
    private val settings: AppSettings,
    private val nodesProvider: () -> List<VirtualNode>,
    private val onClientCountChanged: (Int) -> Unit,
    private val onActivity: () -> Unit
) : ShareEngine {

    private var server: FtpShareServer? = null

    override val activePort: Int = settings.ftpPort
    override val mappingAddress: String = "ftp://${hotspot.ipAddress}:${settings.ftpPort}"

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val vfs = VirtualFileSystem(
                context = context,
                nodesProvider = nodesProvider,
                readOnly = settings.readOnly,
                allowRootRead = false
            )
            val ftp = FtpShareServer(
                bindIp = hotspot.ipAddress,
                port = settings.ftpPort,
                settings = settings,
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
 * ROOT 模式：mDNS（.local）映射引擎
 */
class MdnsRootEngine(
    private val context: Context,
    private val hotspot: HotspotInfo,
    private val settings: AppSettings,
    private val nodesProvider: () -> List<VirtualNode>,
    private val onClientCountChanged: (Int) -> Unit,
    private val onActivity: () -> Unit
) : ShareEngine {
    companion object {
        private const val TAG = "MdnsEngine"
    }

    private var ftpServer: FtpShareServer? = null
    private var jmdns: JmDNS? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var multicastRouteAdded = false

    private val cleanHost = settings.mdnsHostName
        .trim()
        .removeSuffix(".local")
        .ifBlank { "transport" }

    override val activePort: Int = settings.mdnsPort
    override val mappingAddress: String = "ftp://$cleanHost.local:${settings.mdnsPort}"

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

            val vfs = VirtualFileSystem(
                context = context,
                nodesProvider = nodesProvider,
                readOnly = settings.readOnly,
                allowRootRead = settings.allowAllPartitions
            )
            val ftp = FtpShareServer(
                bindIp = hotspot.ipAddress,
                port = settings.mdnsPort,
                settings = settings,
                vfs = vfs,
                onClientCountChanged = onClientCountChanged,
                onActivity = onActivity
            )
            ftp.start()
            ftpServer = ftp

            val addr = InetAddress.getByName(hotspot.ipAddress)
            val mdns = JmDNS.create(addr, cleanHost)
            val serviceInfo = ServiceInfo.create(
                "_ftp._tcp.local.",
                cleanHost,
                settings.mdnsPort,
                "path=/"
            )
            mdns.registerService(serviceInfo)
            jmdns = mdns
            AppLogger.info(TAG, "mDNS 广播已启动: $cleanHost.local -> ${hotspot.ipAddress}:${settings.mdnsPort}")
        }.onFailure {
            stop()
        }
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        runCatching {
            jmdns?.unregisterAllServices()
            jmdns?.close()
        }
        jmdns = null
        ftpServer?.stop()
        ftpServer = null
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
 * ROOT 模式：固定 IP 地址映射引擎
 */
class FixedIpRootEngine(
    private val context: Context,
    private val hotspot: HotspotInfo,
    private val settings: AppSettings,
    private val nodesProvider: () -> List<VirtualNode>,
    private val onClientCountChanged: (Int) -> Unit,
    private val onActivity: () -> Unit
) : ShareEngine {
    companion object {
        private const val TAG = "FixedIpEngine"
    }

    private var ftpServer: FtpShareServer? = null
    private var port21Forwarded = false
    private var fixedIpAdded = false

    private val targetIp = settings.fixedIpAddress.trim().ifBlank { "192.168.43.1" }
    override val activePort: Int = settings.fixedIpPort
    override val mappingAddress: String
        get() = if (settings.fixedIpForwardPort21) {
            "ftp://$targetIp"
        } else {
            "ftp://$targetIp:${settings.fixedIpPort}"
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

            val vfs = VirtualFileSystem(
                context = context,
                nodesProvider = nodesProvider,
                readOnly = settings.readOnly,
                allowRootRead = settings.allowAllPartitions
            )
            val ftp = FtpShareServer(
                bindIp = targetIp,
                port = settings.fixedIpPort,
                settings = settings,
                vfs = vfs,
                onClientCountChanged = onClientCountChanged,
                onActivity = onActivity
            )
            ftp.start()
            ftpServer = ftp

            if (settings.fixedIpForwardPort21 && settings.fixedIpPort != 21) {
                val fwd = RootShellHelper.exec(
                    "iptables -t nat -A PREROUTING -i '$escIface' -d $targetIp -p tcp --dport 21 -j REDIRECT --to-ports ${settings.fixedIpPort}"
                )
                port21Forwarded = fwd.isSuccess
                if (port21Forwarded) {
                    AppLogger.info(TAG, "已启用 21 -> ${settings.fixedIpPort} 端口转发")
                }
            }
        }.onFailure {
            stop()
        }
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        ftpServer?.stop()
        ftpServer = null
        if (hotspot.interfaceName.isNotBlank()) {
            val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
            if (port21Forwarded) {
                RootShellHelper.exec(
                    "iptables -t nat -D PREROUTING -i '$escIface' -d $targetIp -p tcp --dport 21 -j REDIRECT --to-ports ${settings.fixedIpPort} 2>/dev/null"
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
 * ROOT 模式：SMB2/3 映射引擎（通过 mount --bind 还原虚拟目录树，结合 smbd 与 iptables 445 端口转发）
 */
class SmbRootEngine(
    private val context: Context,
    private val hotspot: HotspotInfo,
    private val settings: AppSettings,
    private val nodes: List<VirtualNode>
) : ShareEngine {
    companion object {
        private const val TAG = "SmbEngine"
        private const val MOUNT_ROOT = "/data/local/tmp/transport_mnt"
        private const val SMB_CONF_PATH = "/data/local/tmp/transport_smb.conf"
        private const val SMB_PID_PATH = "/data/local/tmp/transport_smbd.pid"
        private const val INTERNAL_SMB_PORT = 4450
    }

    private val mountedTargets = mutableListOf<String>()
    private var port445Forwarded = false
    private val shareName = settings.smbShareName.trim().ifBlank { "Transport" }

    override val activePort: Int = if (settings.smbForwardPort445) 445 else INTERNAL_SMB_PORT
    override val mappingAddress: String = "\\\\${hotspot.ipAddress}\\$shareName"

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!RootShellHelper.requestRootAccess()) {
                error("未获取到 ROOT 权限，无法启动 SMB 映射")
            }

            // 1. 通过 mount --bind 还原配置页的虚拟文件夹树
            buildBindMountTree()

            // 2. 定位可用的 SMB2/3 原生二进制（支持应用内置 jniLibs 或系统/Termux 安装的 smbd）
            val smbdBin = findSmbdBinary()
                ?: error("未找到 SMB2/3 服务端二进制（libtransport_smb.so 或 smbd），请集成原生 smbd 二进制后再启动 SMB 映射")

            val readOnlyFlag = if (settings.readOnly) "yes" else "no"
            val guestFlag = if (settings.allowAnonymous) "yes" else "no"
            val confContent = """
                [global]
                  workgroup = WORKGROUP
                  server string = Transport
                  server min protocol = SMB2
                  security = user
                  map to guest = Bad User
                  smb ports = $INTERNAL_SMB_PORT
                  interfaces = ${hotspot.ipAddress}
                  bind interfaces only = yes
                  pid directory = /data/local/tmp
                  lock directory = /data/local/tmp
                  state directory = /data/local/tmp
                  cache directory = /data/local/tmp
                  private dir = /data/local/tmp
                  log file = /data/local/tmp/transport_smbd.log

                [$shareName]
                  path = $MOUNT_ROOT
                  browseable = yes
                  read only = $readOnlyFlag
                  guest ok = $guestFlag
            """.trimIndent()

            val escConf = RootShellHelper.escapeSingleQuotes(confContent)
            val startRes = RootShellHelper.exec(
                "printf '%s\n' '$escConf' > '$SMB_CONF_PATH'",
                "'$smbdBin' -s '$SMB_CONF_PATH' -D"
            )
            if (!startRes.isSuccess) {
                error("启动 SMB 守护进程失败，请查看运行日志")
            }

            if (settings.smbForwardPort445 && hotspot.interfaceName.isNotBlank()) {
                val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
                val fwd = RootShellHelper.exec(
                    "iptables -t nat -A PREROUTING -i '$escIface' -p tcp --dport 445 -j REDIRECT --to-ports $INTERNAL_SMB_PORT"
                )
                port445Forwarded = fwd.isSuccess
            }
            AppLogger.info(TAG, "SMB 服务已启动: $mappingAddress")
        }.onFailure {
            stop()
        }
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        RootShellHelper.exec(
            "pkill -f '$SMB_CONF_PATH' 2>/dev/null || true",
            "rm -f '$SMB_CONF_PATH' '$SMB_PID_PATH'"
        )
        if (port445Forwarded && hotspot.interfaceName.isNotBlank()) {
            val escIface = RootShellHelper.escapeSingleQuotes(hotspot.interfaceName)
            RootShellHelper.exec(
                "iptables -t nat -D PREROUTING -i '$escIface' -p tcp --dport 445 -j REDIRECT --to-ports $INTERNAL_SMB_PORT 2>/dev/null"
            )
            port445Forwarded = false
        }
        // 按逆序卸载全部 mount --bind 挂载点
        for (target in mountedTargets.asReversed()) {
            val esc = RootShellHelper.escapeSingleQuotes(target)
            RootShellHelper.exec("umount -l '$esc' 2>/dev/null || true")
        }
        mountedTargets.clear()
        RootShellHelper.exec("rm -rf '$MOUNT_ROOT'")
        AppLogger.info(TAG, "SMB 映射与目录挂载已清理")
    }

    private suspend fun buildBindMountTree() {
        RootShellHelper.exec("mkdir -p '$MOUNT_ROOT'")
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

        for (node in nodes) {
            val rel = buildVirtualRelativePath(node)
            val mountPoint = "$MOUNT_ROOT/$rel"
            val escTarget = RootShellHelper.escapeSingleQuotes(mountPoint)
            RootShellHelper.exec("mkdir -p '$escTarget'")

            if (node.type == VirtualNodeType.MAPPED_DIR) {
                val realPath = node.realPath ?: continue
                val escSrc = RootShellHelper.escapeSingleQuotes(realPath)
                val res = RootShellHelper.exec("mount --bind '$escSrc' '$escTarget'")
                if (res.isSuccess) {
                    mountedTargets += mountPoint
                } else {
                    AppLogger.warn(TAG, "mount --bind 失败: $realPath -> $mountPoint")
                }
            }
        }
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
}
