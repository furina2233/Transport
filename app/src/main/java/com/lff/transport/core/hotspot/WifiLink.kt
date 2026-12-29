package com.lff.transport.core.hotspot

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.InetAddresses
import java.net.Inet4Address
import java.nio.ByteBuffer

/** 使用系统网络标识区分切网和同一连接的地址更新。 */
data class WifiLink(
    val network: Network,
    val info: HotspotInfo,
    val prefixLength: Int,
    val gateways: Set<String>
) {
    fun validateFixedIp(ip: String): String? {
        if (ip.isBlank()) return "请在设置中填写固定 Wi-Fi IP 地址"
        if (!InetAddresses.isNumericAddress(ip)) return "固定 IP 地址格式无效"
        val address = InetAddresses.parseNumericAddress(ip) as? Inet4Address
            ?: return "请输入 IPv4 地址"
        if (address.hostAddress != ip || address.isLoopbackAddress || address.isMulticastAddress ||
            address.isAnyLocalAddress || address.isLinkLocalAddress) return "请输入有效的单播 IPv4 地址"
        if (ip in gateways) return "固定 IP 不能使用路由器网关地址"
        if (ip == info.ipAddress) return null
        val local = ByteBuffer.wrap(InetAddresses.parseNumericAddress(info.ipAddress).address).int
        val target = ByteBuffer.wrap(address.address).int
        val mask = if (prefixLength == 0) 0 else -1 shl (32 - prefixLength)
        if ((local and mask) != (target and mask)) return "固定 IP 需与当前 Wi-Fi 地址 ${info.ipAddress}/$prefixLength 同网段"
        if (prefixLength < 31 && ((target and mask.inv()) == 0 || (target or mask) == -1)) {
            return "固定 IP 不能使用网络地址或广播地址"
        }
        return null
    }

    companion object {
        val request: NetworkRequest = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        // 启动时枚举非默认 Wi-Fi，运行期间由网络回调跟踪选定连接。
        private fun ConnectivityManager.wifiNetworks() = allNetworks.filter {
            val caps = getNetworkCapabilities(it)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }

        fun interfaces(context: Context): Set<String> {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            return cm.wifiNetworks().mapNotNull { cm.getLinkProperties(it)?.interfaceName }.toSet()
        }

        fun current(context: Context, expected: Network? = null): WifiLink? {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val networks = cm.wifiNetworks()
            val network = if (expected != null) networks.find { it == expected }
                else cm.activeNetwork?.takeIf { it in networks } ?: networks.singleOrNull()
            network ?: return null
            return from(network, cm.getLinkProperties(network) ?: return null)
        }

        fun from(network: Network, props: LinkProperties): WifiLink? {
            val iface = props.interfaceName?.takeIf { it.isNotBlank() } ?: return null
            val link = props.linkAddresses.filter {
                it.address is Inet4Address && !it.address.isLinkLocalAddress && !it.address.isLoopbackAddress
            }.minByOrNull { it.prefixLength } ?: return null
            val ip = link.address.hostAddress ?: return null
            val gateways = props.routes.mapNotNull { it.gateway?.hostAddress }.toSet()
            return WifiLink(network, HotspotInfo(true, iface, ip), link.prefixLength, gateways)
        }
    }
}
