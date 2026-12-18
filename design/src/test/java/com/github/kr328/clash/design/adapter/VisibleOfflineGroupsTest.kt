package com.github.kr328.clash.design.adapter

import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.service.model.ProxyGroupPreviewRow
import kotlin.test.Test
import kotlin.test.assertEquals

class VisibleOfflineGroupsTest {
    /** Remnawave-style template: the visible root only names a hidden url-test group. */
    private val preview = linkedMapOf(
        "Proxy" to ProxyGroupPreviewRow(Proxy.Type.Selector, listOf("Auto", "node-a")),
        "Auto" to ProxyGroupPreviewRow(Proxy.Type.URLTest, listOf("node-a"), hidden = true),
        "Fastest" to ProxyGroupPreviewRow(Proxy.Type.URLTest, listOf("node-a")),
        "Backup" to ProxyGroupPreviewRow(Proxy.Type.Fallback, listOf("node-a")),
    )

    @Test
    fun hiddenGroupIsNeverListed() {
        assertEquals(listOf("Proxy", "Fastest", "Backup"), visibleOfflineGroups(preview, false))
    }

    @Test
    fun hiddenGroupStaysHiddenWhenItIsTheOnlyMember() {
        val shell = linkedMapOf(
            "Proxy" to ProxyGroupPreviewRow(Proxy.Type.Selector, listOf("Auto")),
            "Auto" to preview.getValue("Auto"),
        )
        assertEquals(listOf("Proxy"), visibleOfflineGroups(shell, false))
    }

    @Test
    fun excludeNotSelectableKeepsSelectorAndFallback() {
        assertEquals(listOf("Proxy", "Backup"), visibleOfflineGroups(preview, true))
    }
}
