package com.github.kr328.clash.service.clash.module

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoUpdatePlanTest {
    private val hour = 60 * 60_000L

    @Test
    fun `a metered network needs the setting`() {
        val wifi = UnderlyingNetwork(metered = false, roaming = false)
        val mobile = UnderlyingNetwork(metered = true, roaming = false)
        val abroad = UnderlyingNetwork(metered = true, roaming = true)

        for (setting in listOf(false, true)) {
            assertTrue(wifi.permitsGeoUpdate(setting))
            assertEquals(setting, mobile.permitsGeoUpdate(setting))
            assertFalse(abroad.permitsGeoUpdate(setting))
            assertFalse(null.permitsGeoUpdate(setting))
        }
    }

    @Test
    fun `nothing is planned without a permission or a wish of the profile`() {
        val plan = GeoUpdatePlan()
        assertNull(plan.waitFor(due = null, permitted = true, now = 0))
        assertNull(plan.waitFor(due = 0, permitted = false, now = 0))
    }

    @Test
    fun `a due update waits for the network to settle`() {
        val plan = GeoUpdatePlan()
        assertEquals(GeoUpdatePlan.SETTLE_MS, plan.waitFor(0, true, now = 1_000))
        assertEquals(1L, plan.waitFor(0, true, now = 1_000 + GeoUpdatePlan.SETTLE_MS - 1))
        assertEquals(0L, plan.waitFor(0, true, now = 1_000 + GeoUpdatePlan.SETTLE_MS))

        assertNull(plan.waitFor(0, false, now = 50_000))
        assertEquals(GeoUpdatePlan.SETTLE_MS, plan.waitFor(0, true, now = 60_000))
    }

    @Test
    fun `a long wait is taken in parts`() {
        val plan = GeoUpdatePlan()
        assertEquals(GeoUpdatePlan.MAX_WAIT_MS, plan.waitFor(24 * hour, true, now = 0))
        assertEquals(hour / 2, plan.waitFor(hour / 2, true, now = 23 * hour))
    }

    @Test
    fun `failures are repeated later and later`() {
        val plan = GeoUpdatePlan()
        var now = 0L
        plan.waitFor(0, true, now)
        now = GeoUpdatePlan.SETTLE_MS
        for (expected in listOf(1, 2, 4, 8, 16, 32, 32)) {
            assertEquals(0L, plan.waitFor(0, true, now))
            plan.failed(now)
            val pause = expected * GeoUpdatePlan.RETRY_MS
            assertEquals(minOf(pause, GeoUpdatePlan.MAX_WAIT_MS), plan.waitFor(0, true, now))
            assertEquals(1L, plan.waitFor(0, true, now + pause - 1))
            now += pause
        }
        plan.succeeded(now)
        assertEquals("a success that left something due does not spin", GeoUpdatePlan.RETRY_MS, plan.waitFor(0, true, now))
        now += GeoUpdatePlan.RETRY_MS
        plan.failed(now)
        assertEquals(GeoUpdatePlan.RETRY_MS, plan.waitFor(0, true, now))
    }
}
