package com.ab.remoteshield

import java.net.NetworkInterface

object Net {
    /** Phone's local IPv4 (Wi-Fi / USB tethering / hotspot), or "?" if none. */
    fun localIp(): String = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it.address.size == 4 && it.isSiteLocalAddress }
            ?.hostAddress ?: "?"
    } catch (e: Exception) { "?" }
}
