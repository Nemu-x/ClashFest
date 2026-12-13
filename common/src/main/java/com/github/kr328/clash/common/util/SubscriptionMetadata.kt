package com.github.kr328.clash.common.util

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Operator-side metadata advertised through subscription HTTP response headers.
 * Inspired by pasarguard/panel — see https://github.com/pasarguard/panel docs.
 *
 * All fields are best-effort; missing headers map to null. Header keys are
 * matched case-insensitively. We probe the most common spellings used across
 * V2Ray / Clash compatible panels.
 */
data class SubscriptionMetadata(
    val supportUrl: String? = null,
    val profileWebPageUrl: String? = null,
    /** Recommended client-side update interval, in hours. */
    val profileUpdateIntervalHours: Int? = null,
    val announcement: String? = null,
    val announcementUrl: String? = null,
    /** Raw `subscription-userinfo: upload=…; download=…; total=…; expire=…` line. */
    val subscriptionUserinfo: String? = null,
    /**
     * When true, operator asks the client to disable sharing subscription links and lock sensitive edits.
     * Parsed from `share-links` / `share_links` style headers.
     */
    val shareLinksDisable: Boolean? = null,
    val hwidActive: Boolean? = null,
    val hwidNotSupported: Boolean? = null,
    val hwidMaxDevicesReached: Boolean? = null,
    val hwidLimit: Boolean? = null,
    /**
     * Operator-forced TUN network stack, parsed from `X-Network-Stack`. One of
     * `system` / `gvisor` / `mixed` locks the client to that stack (operator policy, wins over the
     * user's manual setting — see TunStackResolver); `auto` means "use the stack the subscription's
     * config declares", deferring to the user / the system default when it declares none.
     * null = header absent. An unrecognised value maps to null.
     */
    val networkStack: String? = null,
    /**
     * Operator-recommended bypass preset id from `X-Bypass-Preset` (e.g. `ru`, `ir`, `cn` —
     * must match a preset bundled in `assets/bypass_presets/`). `none` clears a previously
     * stored recommendation. Never auto-applied: the client only *offers* it once per
     * (profile, value) with an explicit confirm — per-app bypass moves traffic outside the
     * tunnel, which must stay a user decision. null = header absent.
     */
    val bypassPreset: String? = null,
    /**
     * Operator policy for desync on top of the subscription, from `X-Desync`: `allow` (the user
     * may turn it on), `on` (on unless the user turns it off) or `deny` (never, the setting is
     * hidden). null = header absent, which behaves as `allow`. An unrecognised value maps to null.
     */
    val desyncPolicy: String? = null,
    /**
     * `X-Update-On-Connect: always` — refetch the subscription on every connect. Without it a
     * connect refetches only when the timer missed an update. null = header absent.
     */
    val updateOnConnect: Boolean? = null,
    /**
     * Operator default for auto-connect from `X-Auto-Connect`: a comma list of `boot` (connect
     * when the device starts) and `open` (connect when the app opens), normalised to
     * `boot,open` / `boot` / `open`, or `none`. Only a default: the user's own switch wins.
     * null = header absent or unrecognised.
     */
    val autoConnect: String? = null,
) {
    fun isEmpty(): Boolean =
        supportUrl == null &&
            profileWebPageUrl == null &&
            profileUpdateIntervalHours == null &&
            announcement == null &&
            announcementUrl == null &&
            subscriptionUserinfo == null &&
            shareLinksDisable == null &&
            hwidActive == null &&
            hwidNotSupported == null &&
            hwidMaxDevicesReached == null &&
            hwidLimit == null &&
            networkStack == null &&
            bypassPreset == null &&
            desyncPolicy == null &&
            updateOnConnect == null &&
            autoConnect == null
}

object SubscriptionMetadataFetcher {

    /**
     * @param allowHttpMetadata When false (default), skips metadata probe for `http://` subscription URLs unless user opted in.
     */
    suspend fun fetch(
        context: Context,
        urlString: String,
        userAgentOverride: String? = null,
        allowHttpMetadata: Boolean = false,
    ): SubscriptionMetadata =
        withContext(Dispatchers.IO) {
            val request = urlString.substringBefore('#')
            if (request.startsWith("http://", ignoreCase = true) && !allowHttpMetadata) {
                return@withContext SubscriptionMetadata()
            }
            try {
                val url = URL(request)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 15_000
                    instanceFollowRedirects = true
                    SubscriptionHttpHeaders.applyTo(this, context, userAgentOverride)
                }
                try {
                    conn.connect()
                    if (conn.responseCode !in 200..299) return@withContext SubscriptionMetadata()
                    parse(conn)
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                SubscriptionMetadata()
            }
        }

    /**
     * Single GET that yields the metadata AND the operator brand manifest from
     * the same response. The screen-on metadata sync used to issue two
     * identical requests back-to-back (one per parser) — panels count fetches
     * against quota, so every avoidable GET matters.
     */
    suspend fun fetchWithBrand(
        context: Context,
        urlString: String,
        userAgentOverride: String? = null,
        allowHttpMetadata: Boolean = false,
    ): Pair<SubscriptionMetadata, com.github.kr328.clash.common.branding.BrandManifest> =
        withContext(Dispatchers.IO) {
            val empty = SubscriptionMetadata() to com.github.kr328.clash.common.branding.BrandManifest()
            val request = urlString.substringBefore('#')
            if (request.startsWith("http://", ignoreCase = true) && !allowHttpMetadata) {
                return@withContext empty
            }
            try {
                val url = URL(request)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 15_000
                    instanceFollowRedirects = true
                    SubscriptionHttpHeaders.applyTo(this, context, userAgentOverride)
                }
                try {
                    conn.connect()
                    if (conn.responseCode !in 200..299) return@withContext empty
                    parse(conn) to
                        com.github.kr328.clash.common.branding.BrandManifestParser.parseFromConnection(conn)
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                empty
            }
        }

    private fun parse(conn: HttpURLConnection): SubscriptionMetadata =
        parseHeaders { key -> conn.getHeaderField(key) }

    /**
     * Parses metadata from any header source — a live HttpURLConnection or the
     * per-profile `fetch-headers.json` snapshot the Go fetch persists (values
     * there are already correct UTF-8; this parser applies no transport
     * charset recovery, only trimming and the base64 convention panels use
     * for non-ASCII announce/title values).
     */
    fun parseHeaders(headerLookup: (String) -> String?): SubscriptionMetadata {
        fun header(vararg keys: String): String? {
            for (k in keys) {
                val v = headerLookup(k)?.trim()?.trim('"', '\'')
                if (!v.isNullOrBlank()) return v
            }
            return null
        }

        val supportRaw = header(
            "support-url", "Support-URL", "X-Support-URL",
            "support_url", "x-support-url",
            "profile-support-url", "Profile-Support-URL",
            "subscription-support-url", "Subscription-Support-URL",
            "support", "Support",
        )
        // The subscription title family (profile-title / Subscription-Title / Display-Name / ...) is
        // NOT parsed here: SubscriptionNameGuesser.titleFromHeaders owns it and feeds the profile
        // name directly. A second, unread copy used to live on this class.
        val pageUrl = header(
            "profile-web-page-url", "Profile-Web-Page-URL",
            "Subscription-Web-Page", "X-Subscription-Web-Page",
        )
        val intervalRaw = header(
            "profile-update-interval", "Profile-Update-Interval",
            "Update-Interval", "X-Profile-Update-Interval",
        )
        // Panels ship one-line header values; a literal backslash-n (two characters) is their only
        // way to ask for a line break, so honour it here rather than rendering it verbatim.
        val announce = header(
            "announce", "Announce", "Announcement",
            "X-Announce", "X-Announcement",
        )?.let { decodeMaybeBase64(it).replace("\\n", "\n") }
        val announceUrl = header(
            "announce-url", "Announce-URL", "Announcement-URL",
            "X-Announce-URL", "X-Announcement-URL",
        )
        val userinfo = header("Subscription-Userinfo", "subscription-userinfo")

        val shareLinksRaw = header(
            "share-links",
            "Share-Links",
            "share_links",
            "Share_Links",
            "X-Share-Links",
            "X-Share-Links-Policy",
        )
        val shareLinksDisable = parseShareLinksPolicy(shareLinksRaw)
        val networkStack = parseNetworkStack(
            header(
                "X-Network-Stack", "x-network-stack", "Network-Stack",
                "X-NetworkStack", "X-NetworkStack-enabled", "x-networkstack-enabled",
            ),
        )
        val bypassPreset = parseBypassPreset(
            header(
                "bypass-preset", "Bypass-Preset",
                "X-Bypass-Preset", "x-bypass-preset",
                "bypass_preset",
            ),
        )
        val desyncPolicy = parseDesyncPolicy(header("X-Desync", "x-desync"))
        val updateOnConnect = header("X-Update-On-Connect", "x-update-on-connect")
            ?.trim()?.lowercase()?.let { it == "always" || parseBooleanHeader(it) == true }
        val autoConnect = parseAutoConnect(header("X-Auto-Connect", "x-auto-connect"))
        val hwidActive = parseBooleanHeader(header("x-hwid-active", "X-HWID-ACTIVE"))
        val hwidNotSupported = parseBooleanHeader(header("x-hwid-not-supported", "X-HWID-NOT-SUPPORTED"))
        val hwidMaxDevicesReached = parseBooleanHeader(
            header("x-hwid-max-devices-reached", "X-HWID-MAX-DEVICES-REACHED"),
        )
        val hwidLimit = parseBooleanHeader(header("x-hwid-limit", "X-HWID-LIMIT"))

        return SubscriptionMetadata(
            supportUrl = supportRaw?.let(::normalizeUrl)?.takeIf { looksLikeUrl(it) },
            profileWebPageUrl = pageUrl?.takeIf { looksLikeUrl(it) },
            profileUpdateIntervalHours = intervalRaw?.toIntOrNull()?.takeIf { it in 1..720 },
            announcement = announce?.takeIf { it.isNotBlank() },
            announcementUrl = announceUrl?.takeIf { looksLikeUrl(it) },
            subscriptionUserinfo = userinfo,
            shareLinksDisable = shareLinksDisable,
            hwidActive = hwidActive,
            hwidNotSupported = hwidNotSupported,
            hwidMaxDevicesReached = hwidMaxDevicesReached,
            hwidLimit = hwidLimit,
            networkStack = networkStack,
            bypassPreset = bypassPreset,
            desyncPolicy = desyncPolicy,
            updateOnConnect = updateOnConnect,
            autoConnect = autoConnect,
        )
    }

    /** `X-Auto-Connect` → `boot,open` / `boot` / `open` / `none`, null when absent or unrecognised. */
    private fun parseAutoConnect(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val tokens = raw.lowercase().split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.any { it == "none" || it == "off" || it == "false" || it == "0" || it == "no" }) return "none"
        val all = tokens.any { it == "always" || it == "both" || it == "true" || it == "1" || it == "yes" || it == "on" }
        val boot = all || "boot" in tokens
        val open = all || "open" in tokens
        return when {
            boot && open -> "boot,open"
            boot -> "boot"
            open -> "open"
            else -> null
        }
    }

    /** `X-Desync` value → `allow` / `on` / `deny`, null when absent or unrecognised. */
    private fun parseDesyncPolicy(raw: String?): String? =
        raw?.trim()?.lowercase()?.takeIf { it == "allow" || it == "on" || it == "deny" }

    /**
     * `X-Bypass-Preset` value → lowercase preset id token (or the `none` sentinel), null when
     * absent/garbage. Existence of the preset is checked by the consumer against the bundled
     * assets — the parser only guards the shape.
     */
    private fun parseBypassPreset(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val v = raw.trim().lowercase()
        return v.takeIf { it.length in 1..32 && it.all { c -> c.isLetterOrDigit() || c == '_' || c == '-' } }
    }

    /** `X-Network-Stack` value → canonical stack, or null when absent/unrecognised. */
    private fun parseNetworkStack(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return when (raw.trim().lowercase()) {
            "auto", "system", "gvisor", "mixed", "mips" -> raw.trim().lowercase()
            else -> null
        }
    }

    private fun parseShareLinksPolicy(raw: String?): Boolean? {
        if (raw.isNullOrBlank()) return null
        return when (raw.trim().lowercase()) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> null
        }
    }

    private fun parseBooleanHeader(raw: String?): Boolean? {
        if (raw.isNullOrBlank()) return null
        return when (raw.trim().lowercase()) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> null
        }
    }

    private fun looksLikeUrl(value: String): Boolean {
        val v = value.trim()
        return v.startsWith("http://", true) ||
            v.startsWith("https://", true) ||
            v.startsWith("tg://", true) ||
            v.startsWith("mailto:", true) ||
            v.startsWith("t.me/", true)
    }

    private fun normalizeUrl(value: String): String {
        val v = value.trim()
        return if (v.startsWith("t.me/", true)) "https://$v" else v
    }

    private fun decodeMaybeBase64(raw: String): String = MaybeBase64.decode(raw)
}

/** Public helper so UI layers can lazily decode legacy announcement strings stored before fix. */
object MaybeBase64 {
    fun decode(raw: String): String {
        var s = raw.trim()
        val prefixed = s.startsWith("base64:", ignoreCase = true)
        if (prefixed) s = s.removePrefix("base64:").removePrefix("BASE64:").trim()
        if (s.length < 8) return if (prefixed) s else raw.trim()
        if (!s.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' || it == '_' || it == '-' }) {
            return if (prefixed) s else raw.trim()
        }
        return try {
            val normalized = s.replace('-', '+').replace('_', '/')
            val decoded = String(
                android.util.Base64.decode(normalized, android.util.Base64.DEFAULT),
                Charsets.UTF_8,
            ).trim()
            if (decoded.isBlank() || decoded.any { it.code in 0..8 || it.code in 14..31 }) {
                if (prefixed) s else raw.trim()
            } else {
                decoded
            }
        } catch (_: Exception) {
            if (prefixed) s else raw.trim()
        }
    }
}

/**
 * Parses `upload=N; download=N; total=N; expire=UNIX` from the `subscription-userinfo`
 * header. All fields optional.
 */
data class SubscriptionUsage(
    val upload: Long?,
    val download: Long?,
    val total: Long?,
    /** Unix epoch seconds, 0/null = never expires. */
    val expireAt: Long?,
) {
    val used: Long? get() = if (upload != null || download != null) (upload ?: 0L) + (download ?: 0L) else null

    companion object {
        fun parse(header: String?): SubscriptionUsage? {
            if (header.isNullOrBlank()) return null
            val map = HashMap<String, String>()
            for (part in header.split(';')) {
                val p = part.trim()
                val eq = p.indexOf('=')
                if (eq <= 0) continue
                map[p.substring(0, eq).trim().lowercase()] = p.substring(eq + 1).trim()
            }
            if (map.isEmpty()) return null
            return SubscriptionUsage(
                upload = map["upload"]?.toLongOrNull(),
                download = map["download"]?.toLongOrNull(),
                total = map["total"]?.toLongOrNull(),
                expireAt = map["expire"]?.toLongOrNull()?.takeIf { it > 0 },
            )
        }
    }
}
