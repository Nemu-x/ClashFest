package com.github.kr328.clash.service.util

import java.net.URI

/**
 * Operator-driven move of a subscription to another address, so a domain change does not need a
 * new link sent to every user:
 *
 *  - `X-Subscription-Url`: the subscription now lives here. The client fetches it once to check,
 *    and only then rewrites the profile's URL.
 *  - `X-Subscription-Fallback-Url`: a spare address remembered from the last good fetch. When the
 *    main address stops answering, the client fetches the spare one; if that works, it becomes
 *    the profile's URL.
 *
 * https only. Both are read from the fetch-headers snapshot of a completed fetch.
 */
object SubscriptionUrlMigration {
    const val HEADER_MOVE = "x-subscription-url"
    const val HEADER_FALLBACK = "x-subscription-fallback-url"

    /** Failures where the address itself is fine and another one would not help. */
    private val NOT_ADDRESS_FAILURES = setOf(
        "E-30", // encrypted, key missing
        "E-40", // device limit
        "E-41", // expired
    )

    /** A usable https URL from a header value, or null. */
    fun parse(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 2048 } ?: return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.host.isNullOrBlank()) return null
        return value
    }

    fun sameUrl(a: String, b: String): Boolean = a.trim() == b.trim()

    /** Whether a failed fetch of the main address should try the fallback address. */
    fun fallbackWorthy(error: Throwable): Boolean {
        val code = (error as? SubscriptionFetchException)?.code
            ?: SubscriptionFetchException.codeOf(error.message)
        return code !in NOT_ADDRESS_FAILURES
    }

    fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull() ?: url
}
