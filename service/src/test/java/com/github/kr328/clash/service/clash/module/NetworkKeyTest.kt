package com.github.kr328.clash.service.clash.module

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NetworkKeyTest {
    private val home = NetworkKey.of("wifi", listOf("192.168.1.1", "8.8.8.8"), listOf("192.168.1.0/24"))

    @Test
    fun theSameNetworkHasTheSameKey() {
        assertEquals(home, NetworkKey.of("wifi", listOf("8.8.8.8", "192.168.1.1"), listOf("192.168.1.0/24")))
    }

    @Test
    fun anotherNetworkHasAnother() {
        assertNotEquals(home, NetworkKey.of("cellular", listOf("192.168.1.1", "8.8.8.8"), listOf("192.168.1.0/24")))
        assertNotEquals(home, NetworkKey.of("wifi", listOf("192.168.1.1"), listOf("192.168.1.0/24")))
        assertNotEquals(home, NetworkKey.of("wifi", listOf("192.168.1.1", "8.8.8.8"), listOf("192.168.50.0/24")))
    }

    @Test
    fun theSubnetDropsTheHostPart() {
        val address = byteArrayOf(192.toByte(), 168.toByte(), 51, 77)
        assertEquals("192.168.51.0/24", NetworkKey.subnet(address, 24))
        assertEquals("192.168.48.0/20", NetworkKey.subnet(address, 20))
        assertEquals("0.0.0.0/0", NetworkKey.subnet(address, 0))
        assertEquals("192.168.51.77/32", NetworkKey.subnet(address, 32))
    }
}
