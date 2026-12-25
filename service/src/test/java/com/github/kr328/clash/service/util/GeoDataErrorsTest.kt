package com.github.kr328.clash.service.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GeoDataErrorsTest {
    // As the engine wraps it (config.ParseRawConfig around cfa/native/geofetch).
    private val missing = "rules[3] [GEOSITE,youtube,PROXY] error: can't download GeoSite.dat: " +
        "geodata unavailable: GeoSite: HTTP 503 Service Unavailable"

    @Test
    fun recognisesAMissingDatabase() {
        assertTrue(GeoDataErrors.isUnavailable(missing))
        assertEquals("GeoSite: HTTP 503 Service Unavailable", GeoDataErrors.detail(missing))
        assertFalse(GeoDataErrors.isCancelled(missing))
        assertFalse(GeoDataErrors.isUnavailable("rules[3]: proxy [X] not found"))
        assertFalse(GeoDataErrors.isUnavailable(null))
    }

    @Test
    fun recognisesACancelledDownload() {
        assertTrue(GeoDataErrors.isCancelled("geodata unavailable: GeoIP: geodata download cancelled"))
    }

    @Test
    fun aMissingDatabaseNeverDropsTheUsersLayer() {
        // The composed config has the user's GEOSITE rule, the fetched one does not need the database.
        val gate = MergeEngineVerdict.gate("fetched", "composed") { if (it == "composed") missing else null }
        assertEquals(MergeEngineVerdict.Ok, gate.verdict)
        assertEquals("composed", gate.config)
    }
}
