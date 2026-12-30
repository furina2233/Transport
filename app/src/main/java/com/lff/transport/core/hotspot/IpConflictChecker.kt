package com.lff.transport.core.hotspot

import com.lff.transport.core.log.AppLogger
import com.lff.transport.core.root.RootShellHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * 固定 IP 冲突检测工具：检测目标 IPv4 地址是否已被局域网内其他设备占用
 */
object IpConflictChecker {
    private const val TAG = "IpConflict"

    /**
     * 检测指定 IPv4 地址是否已被热点局域网内其他设备使用
     * 本机自身网卡已持有的地址（如热点网关 IP）不视为被其他设备占用
     */
    suspend fun isIpInUseByOtherDevice(rawIp: String): Boolean = withContext(Dispatchers.IO) {
        val ip = rawIp.trim()
        if (!isValidIpv4(ip)) return@withContext false
        if (isLocalDeviceIp(ip)) return@withContext false

        // 先排除本机 local 路由（含热点网关与历史残留），再刷新该 IP 的 ARP 缓存并用 ping + ip neigh 实时探测
        val rootProbe = runCatching {
            val res = RootShellHelper.exec("network/ip_conflict_probe.sh", ip)
            when {
                res.out.any { it.trim() == "SELF" } -> false
                res.out.any { it.trim() == "IN_USE" } -> true
                else -> false
            }
        }.getOrNull()

        if (rootProbe != null) {
            if (rootProbe) {
                AppLogger.warn(TAG, "检测到固定 IP $ip 已被局域网内其他设备占用")
            }
            return@withContext rootProbe
        }

        // 无 ROOT 时的轻量 ping 兜底
        val pingHit = runCatching {
            val process = RootShellHelper.startProcess("network/ping_once.sh", ip)
            process.waitFor() == 0
        }.getOrDefault(false)
        if (pingHit) {
            AppLogger.warn(TAG, "检测到固定 IP $ip 已被其他设备响应")
        }
        pingHit
    }

    enum class Probe { OCCUPIED, CLEAR, UNKNOWN }

    /** 限定 Wi-Fi 接口，避免蜂窝、VPN 或热点的邻居记录干扰判断。 */
    suspend fun probeWifi(link: WifiLink, ip: String): Probe = withContext(Dispatchers.IO) {
        if (link.validateFixedIp(ip) != null) return@withContext Probe.UNKNOWN
        if (ip == link.info.ipAddress) return@withContext Probe.CLEAR
        if (isLocalDeviceIp(ip)) return@withContext Probe.OCCUPIED
        runCatching {
            val result = RootShellHelper.exec("network/wifi_ip_probe.sh", ip, link.info.interfaceName)
            when {
                !result.isSuccess -> Probe.UNKNOWN
                result.out.any { it == "REPLY" || "lladdr" in it } -> Probe.OCCUPIED
                result.out.any { "FAILED" in it } -> Probe.CLEAR
                else -> Probe.UNKNOWN
            }
        }.getOrDefault(Probe.UNKNOWN)
    }

    private fun isValidIpv4(ip: String): Boolean {
        val parts = ip.split(".")
        return parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
    }

    private fun isLocalDeviceIp(targetIp: String): Boolean = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return false
        while (interfaces.hasMoreElements()) {
            val nif = interfaces.nextElement()
            if (!nif.isUp) continue
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && addr.hostAddress == targetIp) {
                    return true
                }
            }
        }
        false
    }.getOrDefault(false)
}
