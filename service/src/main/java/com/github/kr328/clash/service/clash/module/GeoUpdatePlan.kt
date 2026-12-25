package com.github.kr328.clash.service.clash.module

/** What a background download has to know about the network under the VPN. */
data class UnderlyingNetwork(val metered: Boolean, val roaming: Boolean)

/** Without [allowMetered] only over an unmetered network; never in roaming, nor over an unknown one. */
fun UnderlyingNetwork?.permitsGeoUpdate(allowMetered: Boolean): Boolean =
    this != null && (!metered || (allowMetered && !roaming))

/**
 * When the next background update of the geodata databases starts.
 *
 * How old they are comes from the engine; this adds what the network calls for: a new one gets a
 * moment to settle, and a failed attempt is repeated later and later. Times are in milliseconds of
 * a clock that also runs in deep sleep.
 */
class GeoUpdatePlan {
    private var permittedSince: Long? = null
    private var notBefore = Long.MIN_VALUE
    private var failures = 0

    /**
     * How long to wait before asking again; 0 is "start now", null "until something changes".
     *
     * @param due time until a database is due, null when the profile wants no updates
     */
    fun waitFor(due: Long?, permitted: Boolean, now: Long): Long? {
        if (!permitted) permittedSince = null
        if (due == null || !permitted) return null

        val since = permittedSince ?: now.also { permittedSince = it }
        val start = maxOf(now + due, since + SETTLE_MS, notBefore)
        return (start - now).coerceIn(0, MAX_WAIT_MS)
    }

    fun succeeded(now: Long) {
        failures = 0
        notBefore = now + RETRY_MS
    }

    fun failed(now: Long) {
        notBefore = now + (RETRY_MS shl failures.coerceAtMost(MAX_DOUBLINGS))
        failures++
    }

    companion object {
        const val SETTLE_MS = 30_000L
        const val RETRY_MS = 15 * 60_000L

        /** 15 minutes doubled this often is 8 hours. */
        const val MAX_DOUBLINGS = 5

        /** A coroutine delay stands still in deep sleep, so a long one is taken in parts. */
        const val MAX_WAIT_MS = 60 * 60_000L
    }
}
