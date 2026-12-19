package com.github.kr328.clash.common.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Mirrors native/useragent/useragent_test.go: the Kotlin probes must send the same UA as the Go fetch. */
class SubscriptionRequestHeadersTest {
    private val marzbanClashMeta = Regex("^([Cc]lash-verge|[Cc]lash[-.]?[Mm]eta|[Ff][Ll][Cc]lash|[Mm]ihomo)")
    private val mikanCore = Regex("(?:mihomo|clash[.-]?meta)/v?(\\d+\\.\\d+\\.\\d+)")
    private val citrus = "v1.0.0-beta.4"

    private fun ua(version: String, coreTag: String?, citrus: String = "") =
        SubscriptionRequestHeaders.buildDefaultUserAgent(version, coreTag, citrus)

    @Test
    fun coreCitrusAndAppTokens() {
        assertEquals("clash.meta/v1.19.35 mihomo/v1.19.35 citrus/v1.0.0-beta.4 ClashFest/1.5.1", ua("1.5.1.Alpha", "v1.19.35", citrus))
        assertEquals("clash.meta/v1.19.35 mihomo/v1.19.35 ClashFest/1.5.1", ua("1.5.1", "1.19.35"))
        assertEquals("clash.meta/v1.19.35 mihomo/v1.19.35 ClashFest/unknown", ua("unknown", "1.19.35"))
    }

    @Test
    fun withoutReleaseTagNoCoreVersionIsMadeUp() {
        for (tag in listOf(null, "", "Alpha", "v1.19.35-3-gabc")) {
            assertEquals("clash.meta/mihomo citrus/v1.0.0-beta.4 ClashFest/1.5.1", ua("1.5.1.Alpha.debug", tag, citrus))
        }
    }

    @Test
    fun matchesPanelFormatPickers() {
        for (tag in listOf("v1.19.35", null)) {
            assertTrue(marzbanClashMeta.containsMatchIn(ua("1.5.1", tag, citrus)))
        }
        assertEquals("1.19.35", mikanCore.find(ua("1.5.1", "v1.19.35", citrus))?.groupValues?.get(1))
    }
}
