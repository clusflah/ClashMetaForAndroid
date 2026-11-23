package com.github.kr328.clash.util

import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

object NetworkIpUtils {
    private val ignoredInterfacePrefixes = listOf(
        "tun", "ppp", "wg", "clash", "meta", "utun", "tap",
        "dummy", "rmnet", "ccmni", "pdp", "lo", "sit", "ip6tnl"
    )

    fun listLanIpv4Addresses(): List<String> {
        val ranked = mutableListOf<Pair<Int, String>>()
        val interfaces = try {
            Collections.list(NetworkInterface.getNetworkInterfaces())
        } catch (_: Exception) {
            emptyList()
        }

        for (ni in interfaces) {
            val rawName = ni.name?.lowercase() ?: continue
            val up = runCatching { ni.isUp && !ni.isLoopback && !ni.isVirtual }.getOrDefault(false)
            if (!up) continue
            if (ignoredInterfacePrefixes.any { rawName.startsWith(it) }) continue

            val addrs = runCatching { Collections.list(ni.inetAddresses) }.getOrDefault(emptyList())
            for (addr in addrs) {
                if (addr !is Inet4Address) continue
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) continue
                val ip = addr.hostAddress ?: continue
                // Skip Clash Fake-IP / benchmark range 198.18.0.0/15
                if (ip.startsWith("198.18.") || ip.startsWith("198.19.")) continue

                val isPrivate = isRfc1918(ip)
                val priority = when {
                    rawName.startsWith("eth") && isPrivate -> 1
                    (rawName.startsWith("wlan") || rawName.startsWith("ap") || rawName.startsWith("swlan")) && isPrivate -> 2
                    rawName.startsWith("br") && isPrivate -> 3
                    isPrivate -> 4
                    else -> 5
                }
                ranked.add(priority to ip)
            }
        }

        return ranked
            .sortedBy { it.first }
            .map { it.second }
            .distinct()
    }

    private fun isRfc1918(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }
}
