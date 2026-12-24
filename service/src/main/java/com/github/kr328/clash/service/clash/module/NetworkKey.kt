package com.github.kr328.clash.service.clash.module

import android.net.LinkProperties
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.security.MessageDigest

/**
 * A name for the network the device is on, the same each time it returns there: the kind of network,
 * its DNS servers and, except on cellular (where every session gets another one), its IPv4 subnet.
 * The Wi-Fi name would need the location permission. Only a hash leaves this object.
 */
object NetworkKey {
    fun of(capabilities: NetworkCapabilities?, link: LinkProperties?): String {
        val cellular = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val kind = when {
            cellular -> "cellular"
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "ethernet"
            else -> "other"
        }
        return of(
            kind = kind,
            dns = link?.dnsServers.orEmpty().mapNotNull { it.hostAddress },
            subnets = if (cellular) {
                emptyList()
            } else {
                link?.linkAddresses.orEmpty()
                    .filter { it.address is Inet4Address }
                    .map { subnet(it.address.address, it.prefixLength) }
            },
        )
    }

    fun of(kind: String, dns: List<String>, subnets: List<String>): String {
        val text = listOf(kind, dns.sorted().joinToString(","), subnets.sorted().joinToString(",")).joinToString("|")
        val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return hash.take(8).joinToString("") { "%02x".format(it) }
    }

    fun subnet(address: ByteArray, prefixLength: Int): String {
        val masked = address.mapIndexed { i, b ->
            val bits = (prefixLength - i * 8).coerceIn(0, 8)
            b.toInt() and 0xff and (0xff shl (8 - bits))
        }
        return masked.joinToString(".") + "/" + prefixLength
    }
}
