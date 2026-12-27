package com.github.kr328.clash.service.clash.module

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsResetGateTest {
    private val gate = DnsResetGate<String>()

    @Test
    fun anotherNetworkWithTheSameServersResets() {
        assertTrue(gate.update("wifi", listOf("8.8.8.8:53")))
        assertTrue(gate.update("cellular", listOf("8.8.8.8:53")))
        assertTrue(gate.update("wifi", listOf("8.8.8.8:53")))
    }

    @Test
    fun repeatedCallbacksOfOneNetworkDoNot() {
        assertTrue(gate.update("wifi", listOf("192.168.1.1:53")))
        repeat(3) { assertFalse(gate.update("wifi", listOf("192.168.1.1:53"))) }
    }

    @Test
    fun otherServersOnTheSameNetworkReset() {
        assertTrue(gate.update("wifi", listOf("192.168.1.1:53")))
        assertTrue(gate.update("wifi", listOf("1.1.1.1:53")))
    }

    @Test
    fun lossOfTheNetworkAndItsReturnReset() {
        assertFalse(gate.update(null, emptyList()))
        assertTrue(gate.update("wifi", listOf("192.168.1.1:53")))
        assertTrue(gate.update(null, emptyList()))
        assertTrue(gate.update("wifi", listOf("192.168.1.1:53")))
    }
}
