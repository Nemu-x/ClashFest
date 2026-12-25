package com.github.kr328.clash.design.icon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GroupIconTest {
    @Test
    fun `http and https addresses are remote images`() {
        assertEquals(GroupIcon.Remote("https://a.example/i.png"), GroupIcon.parse(" https://a.example/i.png "))
        assertEquals(GroupIcon.Remote("HTTP://a.example/i.png"), GroupIcon.parse("HTTP://a.example/i.png"))
        assertNull(GroupIcon.parse("https://a.example/" + "x".repeat(5000)))
    }

    @Test
    fun `data images`() {
        assertEquals(GroupIcon.Inline(true, "QUJD"), GroupIcon.parse("data:image/png;base64,QUJD"))
        assertEquals(GroupIcon.Inline(false, "%3Csvg/%3E"), GroupIcon.parse("data:image/svg+xml;charset=utf-8,%3Csvg/%3E"))
        assertNull(GroupIcon.parse("data:text/html,<b>x</b>"))
        assertNull(GroupIcon.parse("data:image/png;base64"))
    }

    @Test
    fun `emoji and short text`() {
        assertEquals(GroupIcon.Text("🚀"), GroupIcon.parse("🚀"))
        assertEquals(GroupIcon.Text("👨‍👩‍👧‍👦"), GroupIcon.parse("👨‍👩‍👧‍👦"))
        assertEquals(GroupIcon.Text("DE"), GroupIcon.parse("DE"))
    }

    @Test
    fun `everything else shows nothing`() {
        listOf(null, "", "   ", "file:///data/x.png", "content://x/y", "javascript:alert(1)", "a much too long label", "a\nb")
            .forEach { assertNull(GroupIcon.parse(it), "$it") }
    }

    @Test
    fun `percent decoding keeps the plus sign and broken escapes`() {
        assertEquals("a+b <é>%zz%4", String(percentDecode("a+b%20%3C%C3%A9%3E%zz%4")))
    }
}
