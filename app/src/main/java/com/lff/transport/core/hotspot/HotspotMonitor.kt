package com.lff.transport.core.hotspot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Build
import com.lff.transport.core.log.AppLogger
import com.lff.transport.core.root.RootShellHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * 当前热点状态与网卡信息
 */
data class HotspotInfo(
    val isEnabled: Boolean,
    val interfaceName: String = "",
    val ipAddress: String = ""
)

/**
 * 手机热点状态检测与热点网卡 IPv4 获取工具
 */
object HotspotMonitor {
    private const val TAG = "HotspotMonitor"
    const val ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
    const val WIFI_AP_STATE_DISABLED = 11
    const val WIFI_AP_STATE_ENABLED = 13

    /**
     * 综合检测热点是否开启，并尝试获取热点接口名与 IPv4 地址
     */
    fun getHotspotInfo(context: Context): HotspotInfo {
        val apEnabledByReflection = isWifiApEnabledByReflection(context)
        val clients = WifiLink.interfaces(context)
        val candidate = findHotspotInterface(clients)

        if (candidate != null) {
            return HotspotInfo(
                isEnabled = true,
                interfaceName = candidate.first,
                ipAddress = candidate.second
            )
        }

        if (apEnabledByReflection == true) {
            // 热点刚开启时网卡 IP 可能尚未分配完毕，尝试兜底扫描 192.168.*.1 接口
            val fallback = findFallbackGatewayInterface(clients)
            if (fallback != null) {
                return HotspotInfo(
                    isEnabled = true,
                    interfaceName = fallback.first,
                    ipAddress = fallback.second
                )
            }
            return HotspotInfo(isEnabled = true, interfaceName = "", ipAddress = "")
        }

        return HotspotInfo(isEnabled = false)
    }

    /**
     * 通过 ROOT 权限检测当前连接至手机热点的设备数量
     * 优先通过 iw station dump 获取二层实时关联数，不可用时回退至 dumpsys wifi 的 WifiClient 统计；
     * 若无法检测（如无 ROOT 权限），返回 -1
     */
    suspend fun getHotspotConnectedClientCount(interfaceName: String): Int = withContext(Dispatchers.IO) {
        val iface = interfaceName.trim()
        val escIface = RootShellHelper.escapeSingleQuotes(iface)
        val iwBlock = if (iface.isNotBlank()) {
            """
            IW_BIN=""
            if command -v iw >/dev/null 2>&1; then
              IW_BIN="iw"
            elif [ -x /vendor/bin/iw ]; then
              IW_BIN="/vendor/bin/iw"
            elif [ -x /system/bin/iw ]; then
              IW_BIN="/system/bin/iw"
            fi
            if [ -n "${'$'}IW_BIN" ]; then
              OUT=${'$'}("${'$'}IW_BIN" dev '$escIface' station dump 2>/dev/null)
              if [ "${'$'}?" = "0" ]; then
                printf '%s\n' "${'$'}OUT" | grep -c '^Station '
                exit 0
              fi
            fi
            """.trimIndent()
        } else {
            ""
        }
        val script = """
            $iwBlock
            WIFI_DUMP=${'$'}(dumpsys wifi 2>/dev/null)
            if [ -n "${'$'}WIFI_DUMP" ]; then
              printf '%s\n' "${'$'}WIFI_DUMP" | grep -c 'WifiClient{'
              exit 0
            fi
            echo "-1"
        """.trimIndent()
        val res = RootShellHelper.exec(script)
        res.out.lastOrNull()?.trim()?.toIntOrNull() ?: -1
    }

    /**
     * 动态注册热点状态变更广播监听
     */
    fun registerHotspotReceiver(
        context: Context,
        onStateChanged: (enabled: Boolean) -> Unit
    ): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != ACTION_WIFI_AP_STATE_CHANGED) return
                var state = intent.getIntExtra("wifi_state", -1)
                if (state == -1) {
                    state = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1)
                }
                when (state) {
                    WIFI_AP_STATE_ENABLED -> {
                        AppLogger.info(TAG, "检测到手机热点已开启")
                        onStateChanged(true)
                    }

                    WIFI_AP_STATE_DISABLED, 10 -> {
                        AppLogger.info(TAG, "检测到手机热点已关闭")
                        onStateChanged(false)
                    }
                }
            }
        }
        val filter = IntentFilter(ACTION_WIFI_AP_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        return receiver
    }

    private fun isWifiApEnabledByReflection(context: Context): Boolean? {
        return runCatching {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
            method.isAccessible = true
            method.invoke(wifiManager) as? Boolean
        }.getOrNull()
    }

    /**
     * 按常见厂商热点网卡命名优先级提取 IPv4 地址
     */
    private fun findHotspotInterface(clients: Set<String>): Pair<String, String>? {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }
            .getOrNull() ?: return null

        val ranked = mutableListOf<Triple<Int, String, String>>()
        for (iface in interfaces) {
            val isUp = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!isUp || iface.name in clients) continue
            val name = iface.name.lowercase()
            val priority = when {
                name.startsWith("swlan") -> 1
                name.startsWith("ap") && !name.startsWith("ap_br") -> 2
                name.startsWith("softap") -> 3
                name.startsWith("ap_br") -> 4
                name == "wlan1" || name == "wlan2" -> 5
                name.startsWith("tether") -> 6
                else -> continue
            }
            val ipv4 = extractSiteLocalIpv4(iface) ?: continue
            ranked += Triple(priority, iface.name, ipv4)
        }
        return ranked.minByOrNull { it.first }?.let { it.second to it.third }
    }

    /**
     * 兜底查找热点常用网关地址（如部分单并发机型使用 wlan0 作为热点接口，地址多为 192.168.x.1）
     */
    private fun findFallbackGatewayInterface(clients: Set<String>): Pair<String, String>? {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }
            .getOrNull() ?: return null
        for (iface in interfaces) {
            val isUp = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!isUp || iface.name in clients) continue
            val name = iface.name.lowercase()
            if (!name.startsWith("wlan") && !name.startsWith("ap") && !name.startsWith("swlan")) continue
            val ipv4 = extractSiteLocalIpv4(iface) ?: continue
            if (ipv4.startsWith("192.168.") || ipv4.startsWith("10.") || ipv4.startsWith("172.")) {
                return iface.name to ipv4
            }
        }
        return null
    }

    private fun extractSiteLocalIpv4(iface: NetworkInterface): String? {
        val addresses = runCatching { iface.inetAddresses.toList() }.getOrNull() ?: return null
        return addresses
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress
    }
}
