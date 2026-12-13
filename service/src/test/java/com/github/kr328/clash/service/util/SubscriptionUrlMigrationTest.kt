package com.github.kr328.clash.service.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubscriptionUrlMigrationTest {
    @Test
    fun parse_accepts_https_only() {
        assertEquals("https://new.example.com/sub/abc", SubscriptionUrlMigration.parse("  https://new.example.com/sub/abc "))
        assertNull(SubscriptionUrlMigration.parse("http://new.example.com/sub/abc"))
        assertNull(SubscriptionUrlMigration.parse("clash://install-config?url=x"))
        assertNull(SubscriptionUrlMigration.parse("https:///nohost"))
        assertNull(SubscriptionUrlMigration.parse("not a url"))
        assertNull(SubscriptionUrlMigration.parse(""))
        assertNull(SubscriptionUrlMigration.parse(null))
        assertNull(SubscriptionUrlMigration.parse("https://a.example/" + "x".repeat(2100)))
    }

    @Test
    fun fallback_skips_account_and_key_failures() {
        fun err(code: String?) = SubscriptionFetchException("failed", null, code)
        assertTrue(SubscriptionUrlMigration.fallbackWorthy(err("E-20")))
        assertTrue(SubscriptionUrlMigration.fallbackWorthy(err("E-21")))
        assertTrue(SubscriptionUrlMigration.fallbackWorthy(err("E-11")))
        assertTrue(SubscriptionUrlMigration.fallbackWorthy(IllegalStateException("dial tcp: i/o timeout")))
        assertFalse(SubscriptionUrlMigration.fallbackWorthy(err("E-40")))
        assertFalse(SubscriptionUrlMigration.fallbackWorthy(err("E-41")))
        assertFalse(SubscriptionUrlMigration.fallbackWorthy(IllegalStateException("encrypted [E-30]")))
    }

    @Test
    fun host_of_url() {
        assertEquals("new.example.com", SubscriptionUrlMigration.hostOf("https://new.example.com/sub/abc"))
    }
}
