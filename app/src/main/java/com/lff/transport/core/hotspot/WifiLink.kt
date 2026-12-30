package com.lff.transport.core.hotspot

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
        val subnet = local and mask
        if (subnet != (target and mask)) {
            if (prefixLength >= 31) return "当前 Wi-Fi 网段无法添加额外的固定 IP"
            fun ipv4(value: Int) = ByteBuffer.allocate(4).putInt(value).array()
                .joinToString(".") { (it.toInt() and 255).toString() }
            val first = ipv4(subnet + 1)
            val last = ipv4((subnet or mask.inv()) - 1)
            return "固定 IP 不在当前 Wi-Fi 网段内，请在 $first 至 $last 之间选择空闲地址，并避开网关。"
        }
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
