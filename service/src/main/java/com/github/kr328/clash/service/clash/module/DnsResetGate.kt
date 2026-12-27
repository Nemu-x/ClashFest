package com.github.kr328.clash.service.clash.module

/**
 * Decides when the core has to take over the system DNS servers and drop its DNS connections.
 *
 * The list alone is not enough: Wi-Fi and mobile data can hand out the same servers (two home
 * routers at 192.168.1.1, a public resolver set on both), while the connections opened on the
 * old network are dead all the same.
 */
internal class DnsResetGate<T : Any> {
    private var network: T? = null
    private var servers = emptyList<String>()

    fun update(network: T?, servers: List<String>): Boolean {
        if (network == this.network && servers == this.servers) return false
        this.network = network
        this.servers = servers
        return true
    }
}
