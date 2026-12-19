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

        // 先尝试通过 ROOT 执行 ping + ip neigh 联合探测（即便对端防火墙禁 ping，ARP 也会写入 REACHABLE/DELAY）
        val rootProbe = runCatching {
            val res = RootShellHelper.exec(
                """
                if ping -c 1 -W 1 $ip >/dev/null 2>&1; then
                  echo "IN_USE"
                elif ip neigh show $ip 2>/dev/null | grep -Eq 'lladdr [0-9a-fA-F:]{17}.*(REACHABLE|DELAY|PERMANENT)'; then
                  echo "IN_USE"
                fi
                """.trimIndent()
            )
            res.out.any { it.trim() == "IN_USE" }
        }.getOrNull()

        if (rootProbe != null) {
            if (rootProbe) {
                AppLogger.warn(TAG, "检测到固定 IP $ip 已被局域网内其他设备占用")
            }
            return@withContext rootProbe
        }

        // 无 ROOT 时的轻量 ping 兜底
        val pingHit = runCatching {
            val process = ProcessBuilder("ping", "-c", "1", "-W", "1", ip).start()
            process.waitFor() == 0
        }.getOrDefault(false)
        if (pingHit) {
            AppLogger.warn(TAG, "检测到固定 IP $ip 已被其他设备响应")
        }
        pingHit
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
