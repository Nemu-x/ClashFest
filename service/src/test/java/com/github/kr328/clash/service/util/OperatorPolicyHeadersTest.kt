package com.github.kr328.clash.service.util

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OperatorPolicyHeadersTest {
    private fun snapshot(json: String): FetchHeadersFile {
        val dir = Files.createTempDirectory("oph").toFile()
        File(dir, FetchHeadersFile.FILE_NAME).writeText(json)
        return FetchHeadersFile.readFrom(dir)!!
    }

    @Test
    fun reads_all_three_policies() {
        val p = OperatorPolicyHeaders.policyOf(
            snapshot("""{"x-network-stack":"gVisor","share-links":"true","x-bypass-preset":"ru"}"""),
        )
        assertEquals("gvisor", p.networkStack)
        assertTrue(p.shareLinksLocked)
        assertEquals("ru", p.bypassPreset)
    }

    @Test
    fun withdrawn_headers_clear_the_policy() {
        // A completed fetch without the headers: the operator withdrew them, so nothing stays locked.
        val p = OperatorPolicyHeaders.policyOf(snapshot("""{"subscription-userinfo":"upload=1; download=2; total=3"}"""))
        assertNull(p.networkStack)
        assertFalse(p.shareLinksLocked)
        assertNull(p.bypassPreset)
    }

    @Test
    fun reads_the_desync_policy() {
        assertEquals("deny", OperatorPolicyHeaders.policyOf(snapshot("""{"x-desync":"Deny"}""")).desync)
        assertEquals("on", OperatorPolicyHeaders.policyOf(snapshot("""{"x-desync":"on"}""")).desync)
        assertNull(OperatorPolicyHeaders.policyOf(snapshot("""{"x-desync":"maybe"}""")).desync)
        assertNull(OperatorPolicyHeaders.policyOf(snapshot("""{}""")).desync)
    }

    @Test
    fun reads_update_on_connect() {
        assertTrue(OperatorPolicyHeaders.policyOf(snapshot("""{"x-update-on-connect":"Always"}""")).updateOnConnect)
        assertTrue(OperatorPolicyHeaders.policyOf(snapshot("""{"x-update-on-connect":"true"}""")).updateOnConnect)
        assertFalse(OperatorPolicyHeaders.policyOf(snapshot("""{"x-update-on-connect":"overdue"}""")).updateOnConnect)
        assertFalse(OperatorPolicyHeaders.policyOf(snapshot("""{}""")).updateOnConnect)
    }

    @Test
    fun reads_auto_connect() {
        fun of(v: String) = OperatorPolicyHeaders.policyOf(snapshot("""{"x-auto-connect":"$v"}""")).autoConnect
        assertEquals("boot,open", of("open, boot"))
        assertEquals("boot,open", of("always"))
        assertEquals("boot", of("Boot"))
        assertEquals("open", of("open"))
        assertEquals("none", of("none"))
        assertNull(of("sometimes"))
        assertNull(OperatorPolicyHeaders.policyOf(snapshot("""{}""")).autoConnect)
    }

    @Test
    fun reads_the_fallback_url() {
        fun of(v: String) = OperatorPolicyHeaders.policyOf(snapshot("""{"x-subscription-fallback-url":"$v"}""")).fallbackUrl
        assertEquals("https://spare.example.net/sub/1", of("https://spare.example.net/sub/1"))
        assertNull(of("http://spare.example.net/sub/1"))
        assertNull(OperatorPolicyHeaders.policyOf(snapshot("""{}""")).fallbackUrl)
    }

    @Test
    fun auto_stack_is_kept_as_explicit_unlock() {
        assertEquals("auto", OperatorPolicyHeaders.policyOf(snapshot("""{"x-network-stack":"auto"}""")).networkStack)
    }

    @Test
    fun unknown_stack_and_none_preset_read_as_absent() {
        val p = OperatorPolicyHeaders.policyOf(snapshot("""{"x-network-stack":"lwip2","x-bypass-preset":"none"}"""))
        assertNull(p.networkStack)
        assertNull(p.bypassPreset)
    }
}
