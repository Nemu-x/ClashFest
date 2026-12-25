package com.github.kr328.clash.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ProxyGroupIconTest {
    @Test
    fun `icon of a running group is read from the engine's answer`() {
        val json = """{"type":"Selector","now":"a","icon":"https://example.com/a.png","proxies":[]}"""
        assertEquals("https://example.com/a.png", Json.decodeFromString(ProxyGroup.serializer(), json).icon)
    }

    @Test
    fun `a group without an icon still decodes`() {
        val json = """{"type":"Selector","now":"a","proxies":[]}"""
        assertEquals("", Json.decodeFromString(ProxyGroup.serializer(), json).icon)
        assertEquals("", Json.decodeFromString(ResolvedProxyGroup.serializer(), """{"name":"g"}""").icon)
    }

    @Test
    fun `an icon too large for the binder is dropped`() {
        assertEquals("x", GroupIconLimits.clip(" x "))
        assertEquals("", GroupIconLimits.clip("x".repeat(GroupIconLimits.MAX_CHARS + 1)))
    }
}
