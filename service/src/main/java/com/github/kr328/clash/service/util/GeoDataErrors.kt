package com.github.kr328.clash.service.util

/**
 * Failures to get a geodata database (GeoIP, GeoSite, ASN) that the rules of a profile need.
 *
 * They say nothing about the profile itself: it is valid, and loads once the database can be
 * downloaded or is imported. So they must not be handled like a broken config, where the user's
 * own rules are dropped or a previous config is restored in its place.
 */
object GeoDataErrors {
    /** Starts the message of every such failure: `Prefix` in cfa/native/geofetch. */
    private const val MARKER = "geodata unavailable"
    private const val CANCELLED = "geodata download cancelled"

    fun isUnavailable(message: String?): Boolean = message?.contains(MARKER) == true

    fun isCancelled(message: String?): Boolean = message?.contains(CANCELLED) == true

    /** An update asked for while no database is in use or on the device: `ErrNoDatabase` of core patch 0066. */
    fun isNothingToUpdate(message: String?): Boolean =
        message?.contains("no geodata database is in use") == true

    /** What the engine says after the marker: the database and the reason. */
    fun detail(message: String): String =
        message.substringAfter(MARKER).trimStart(':', ' ')
}
