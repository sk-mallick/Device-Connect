package com.deviceconnect.shared.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

data class LocalNetworkInfo(
    val isWifiAvailable: Boolean,
    val transportLabel: String,
    val localIpv4: String?
)

object NetworkUtils {

    fun getLocalNetworkInfo(context: Context): LocalNetworkInfo {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val active = cm?.activeNetwork
        val caps = active?.let { cm.getNetworkCapabilities(it) }

        val transportLabel = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
            else -> "Connected"
        }

        val ip = detectLocalIpv4Address()
        val isLocalReady = ip != null && (transportLabel == "Wi-Fi" || transportLabel == "Ethernet" || isHotspotLikely(ip))

        return LocalNetworkInfo(
            isWifiAvailable = isLocalReady,
            transportLabel = if (isLocalReady && transportLabel == "Offline") "Hotspot / LAN" else transportLabel,
            localIpv4 = ip
        )
    }

    fun detectLocalIpv4Address(): String? {
        val candidates = mutableListOf<Pair<Int, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.lowercase()
                if (name.contains("tun") || name.contains("rmnet") || name.contains("ccmni") || name.contains("dummy")) continue

                val priority = when {
                    name.startsWith("wlan") -> 0
                    name.startsWith("ap") || name.startsWith("swlan") -> 1
                    name.startsWith("eth") -> 2
                    else -> 3
                }

                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        candidates.add(priority to ip)
                    }
                }
            }
        } catch (_: Exception) {
            return null
        }
        return candidates.minByOrNull { it.first }?.second
    }

    private fun isHotspotLikely(ip: String): Boolean {
        return ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")
    }
}
