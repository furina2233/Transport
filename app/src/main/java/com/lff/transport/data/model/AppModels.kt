package com.lff.transport.data.model

import kotlinx.serialization.Serializable

/**
 * 应用运行模式
 */
enum class RunMode {
    NORMAL,
    ROOT
}

/**
 * 服务使用的局域网网络模式
 */
enum class NetworkMode {
    HOTSPOT,
    WIFI
}

/**
 * ROOT 模式下的映射方式
 */
enum class RootMappingMode {
    MDNS,
    FIXED_IP
}

/**
 * ROOT 模式（mDNS / 固定 IP）底层传输协议
 */
enum class RootTransportProtocol(val label: String) {
    SMB("SMB（支持直接打开）"),
    FTP("FTP")
}

/**
 * 远程文件夹挂载方式
 */
enum class RemoteMountMode(val label: String) {
    SAF("SAF"),
    FUSE("FUSE")
}

/**
 * 文件名编码兼容选项
 */
enum class FilenameEncoding(val charsetName: String, val label: String) {
    UTF_8("UTF-8", "UTF-8"),
    GBK("GBK", "GBK")
}

/**
 * 主题外观模式
 */
enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色")
}

/**
 * 空闲自动停止时长选项（分钟）
 */
enum class IdleTimeoutOption(val minutes: Int, val label: String) {
    OFF(0, "关闭"),
    MIN_15(15, "15 分钟"),
    MIN_30(30, "30 分钟"),
    MIN_60(60, "60 分钟");

    companion object {
        fun fromMinutes(minutes: Int): IdleTimeoutOption =
            entries.firstOrNull { it.minutes == minutes } ?: OFF
    }
}

/**
 * 应用全局设置状态
 */
data class AppSettings(
    val runMode: RunMode = RunMode.NORMAL,
    val networkMode: NetworkMode = NetworkMode.HOTSPOT,
    val rootMappingMode: RootMappingMode = RootMappingMode.FIXED_IP,
    // 常规模式自定义 FTP 端口
    val ftpPort: Int = 2121,
    // 传输与安全设置
    val readOnly: Boolean = true,
    val allowAnonymous: Boolean = true,
    val username: String = "transport",
    val password: String = "",
    val filenameEncoding: FilenameEncoding = FilenameEncoding.UTF_8,
    // 连接与保活设置
    val keepAliveOnScreenOff: Boolean = true,
    val autoPauseWhenNoHotspotClients: Boolean = true,
    val idleTimeoutMinutes: Int = 0,
    // 外观与通知设置
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val showNotificationActions: Boolean = true,
    // 运行日志保存路径
    val logSaveTreeUri: String = "",
    val logSaveDisplayPath: String = "",
    // 是否使用系统文件夹选择器（关闭时使用应用内置多选目录选择器）
    val useSystemPicker: Boolean = false,
    // 允许所有分区（仅 ROOT 模式可用）
    val allowAllPartitions: Boolean = false,
    // ROOT - SMB 设置
    val smbShareName: String = "Transport",
    val smbForwardPort445: Boolean = true,
    // 自定义 SMB 可执行文件
    val useCustomSmb: Boolean = false,
    val customSmbHash: String = "",
    // ROOT - mDNS 设置
    val mdnsHostName: String = "transport",
    val mdnsPort: Int = 2121,
    val mdnsProtocol: RootTransportProtocol = RootTransportProtocol.SMB,
    // ROOT - 固定 IP 设置
    val fixedIpAddress: String = "192.168.43.1",
    val wifiFixedIpAddress: String = "",
    val fixedIpPort: Int = 2121,
    val fixedIpForwardPort21: Boolean = false,
    val fixedIpProtocol: RootTransportProtocol = RootTransportProtocol.SMB,
    // 远程连接挂载方式（SAF / FUSE）
    val remoteMountMode: RemoteMountMode = RemoteMountMode.SAF
) {
    val activeFixedIpAddress: String
        get() = if (networkMode == NetworkMode.WIFI) wifiFixedIpAddress else fixedIpAddress

    val usesSmb: Boolean
        get() = runMode == RunMode.ROOT && when (rootMappingMode) {
            RootMappingMode.MDNS -> mdnsProtocol == RootTransportProtocol.SMB
            RootMappingMode.FIXED_IP -> fixedIpProtocol == RootTransportProtocol.SMB
        }
}

/**
 * 虚拟目录节点类型
 */
@Serializable
enum class VirtualNodeType {
    /** 应用内创建的普通虚拟文件夹，可点击进入 */
    VIRTUAL_DIR,
    /** 映射的手机真实文件夹，不可点击进入 */
    MAPPED_DIR,
    /** 快速访问文件夹（固定指向 /storage/emulated/0/Transport），不可点击进入 */
    QUICK_ACCESS_DIR
}

/**
 * 配置页虚拟目录树节点
 */
@Serializable
data class VirtualNode(
    val id: String,
    val parentId: String? = null,
    val name: String,
    val type: VirtualNodeType,
    /** SAF 树 URI（通过系统选择器添加时非空） */
    val treeUri: String? = null,
    /** 解析后的手机完整路径（用于界面展示、原生直读与 ROOT 挂载） */
    val realPath: String? = null
) {
    /** 是否映射到手机真实目录 */
    val isRealMapping: Boolean
        get() = type == VirtualNodeType.MAPPED_DIR || type == VirtualNodeType.QUICK_ACCESS_DIR
}

/**
 * 前台共享服务实时运行状态
 */
data class ServiceRuntimeState(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val isTransitioning: Boolean = false,
    val mappingAddress: String = "",
    val activePort: Int = 0,
    val activeClientCount: Int = 0,
    val statusMessage: String = "",
    val fallbackAddress: String = ""
)

/**
 * 远程网络连接的传输协议类型
 */
@Serializable
enum class RemoteProtocol(val label: String, val defaultPort: Int) {
    SMB("SMB", 445),
    FTP("FTP", 2121)
}

/**
 * 用户在“连接”页保存的远程网络连接配置
 */
@Serializable
data class RemoteConnection(
    val id: String,
    val name: String,
    val protocol: RemoteProtocol = RemoteProtocol.SMB,
    val host: String,
    val port: Int = 445,
    val shareName: String = "",
    val anonymous: Boolean = true,
    val username: String = "",
    val password: String = "",
    val encoding: FilenameEncoding = FilenameEncoding.UTF_8,
    val manuallyClosed: Boolean = false
) {
    /**
     * 规范化主机地址与共享名：
     * 自动去除用户粘贴的前缀（如 \\、smb://、ftp://），若地址内已包含共享名或端口则自动拆分，避免重复拼接反斜杠或共享名
     */
    fun normalized(): RemoteConnection {
        var raw = host.trim()
        raw = raw.removePrefix("smb://")
            .removePrefix("SMB://")
            .removePrefix("ftp://")
            .removePrefix("FTP://")
            .trimStart('\\', '/')
            .trimEnd('\\', '/')

        val parts = raw.replace('\\', '/').split('/').filter { it.isNotBlank() }
        val hostAndPort = parts.firstOrNull().orEmpty()
        val extractedShare = parts.getOrNull(1).orEmpty()

        val colonIdx = hostAndPort.lastIndexOf(':')
        val parsedHost: String
        val parsedPort: Int
        if (colonIdx > 0 && colonIdx < hostAndPort.lastIndex) {
            val maybePort = hostAndPort.substring(colonIdx + 1).toIntOrNull()
            if (maybePort != null && maybePort in 1..65535) {
                parsedHost = hostAndPort.substring(0, colonIdx)
                parsedPort = maybePort
            } else {
                parsedHost = hostAndPort
                parsedPort = port
            }
        } else {
            parsedHost = hostAndPort
            parsedPort = port
        }

        val cleanShare = shareName.trim().trim('/', '\\').let { current ->
            if (extractedShare.isNotEmpty() && (current.isEmpty() || current.equals(extractedShare, ignoreCase = true))) {
                extractedShare
            } else {
                current
            }
        }

        return copy(
            name = name.trim().ifBlank { parsedHost },
            host = parsedHost,
            port = parsedPort,
            shareName = cleanShare
        )
    }

    fun displayAddress(): String {
        val norm = normalized()
        val cleanHost = norm.host.trimStart('\\', '/')
        return when (norm.protocol) {
            RemoteProtocol.SMB -> {
                val cleanShare = norm.shareName.trim().trim('/', '\\')
                val portPart = if (norm.port == 445) "" else ":${norm.port}"
                val base = "\\\\$cleanHost$portPart"
                if (cleanShare.isNotEmpty()) "$base\\$cleanShare" else base
            }

            RemoteProtocol.FTP -> {
                val portPart = if (norm.port == 21) "" else ":${norm.port}"
                "ftp://$cleanHost$portPart"
            }
        }
    }
}

/**
 * 远程目录树中的单个文件或文件夹条目
 */
data class RemoteEntry(
    val name: String,
    val fullPath: String,
    val isDirectory: Boolean,
    val size: Long = 0L,
    val lastModified: Long = 0L
)

/**
 * 已挂载的远端文件夹记录（供 SAF DocumentsProvider 与 FUSE 管理共用）
 */
@Serializable
data class RemoteMountRecord(
    val id: String,
    val connectionId: String,
    val remotePath: String,
    val displayName: String,
    val localTargetDir: String,
    val mode: RemoteMountMode
)
