package com.github.kr328.clash.common.util

import android.content.Context
import org.json.JSONObject
import java.util.UUID

object SubscriptionOverrides {
    private const val PREFS = "subscription_overrides"
    private const val PREFIX_UA = "ua_"
    private const val PREFIX_UA_STRICT = "ua_strict_"

    /**
     * Written by the UI process (PropertiesActivity) and read by the `:background`
     * service process (ProfileProcessor) on the very next fetch. A plain
     * MODE_PRIVATE handle is cached per process after its first load, so the
     * service kept seeing the value from before the user picked a preset.
     * MODE_MULTI_PROCESS is deprecated but still makes getSharedPreferences()
     * re-read the file when another process changed it, and the writers below
     * use commit() so the file is on disk before the IPC that triggers the fetch.
     */
    @Suppress("DEPRECATION")
    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE or Context.MODE_MULTI_PROCESS)

    fun getUserAgent(context: Context, uuid: UUID): String? {
        val value = prefs(context)
            .getString(PREFIX_UA + uuid.toString(), "")
            ?.trim()
            .orEmpty()
        return value.takeIf { it.isNotBlank() }
    }

    fun setUserAgent(context: Context, uuid: UUID, userAgent: String?) {
        val key = PREFIX_UA + uuid.toString()
        val value = userAgent?.trim().orEmpty()
        prefs(context).edit().apply {
            if (value.isBlank()) remove(key) else putString(key, value)
        }.commit()
    }

    fun isStrictUserAgent(context: Context, uuid: UUID): Boolean {
        return prefs(context)
            .getBoolean(PREFIX_UA_STRICT + uuid.toString(), false)
    }

    fun setStrictUserAgent(context: Context, uuid: UUID, strict: Boolean) {
        prefs(context)
            .edit()
            .putBoolean(PREFIX_UA_STRICT + uuid.toString(), strict)
            .commit()
    }
}

object SubscriptionRequestHeaders {
    /**
     * Tells the subscription server that `chrome` / `firefox` mean the current browsers here
     * (docs/operator-api/headers.md). Sent only under the Modern policy.
     */
    const val HEADER_FINGERPRINT_POLICY = "X-Client-Fingerprint-Policy"

    /**
     * The mihomo release tag the core was built from ("v1.19.32"), installed by the
     * Application from `core.BuildConfig.CORE_TAG`; common cannot depend on :core.
     * Null/blank means unknown and the UA then carries `clash.meta/mihomo`.
     */
    @Volatile
    var coreTag: String? = null

    /**
     * The Citrus release the core covers ("v1.0.0-beta.4"), installed by the Application from
     * `core.BuildConfig.CITRUS_COMPAT`. Empty leaves the token out.
     */
    @Volatile
    var citrusCompat: String = ""

    private val releaseTag = Regex("""^v?(\d+\.\d+\.\d+)$""")
    private val semverPrefix = Regex("""^v?(\d+\.\d+\.\d+)""")

    /**
     * Same string the native subscription fetch sends (`native/useragent` in Go):
     * `clash.meta/v<core> mihomo/v<core> citrus/<release> ClashFest/<semver>`. `clash.meta/` leads because
     * Marzban / Remnawave pick the clash-meta output format from the first token and would
     * route a `ClashFest/…`-first UA into their legacy clash branch.
     */
    fun defaultUserAgent(context: Context): String {
        val ver = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
        } catch (_: Exception) {
            "0"
        }
        return buildDefaultUserAgent(ver, coreTag, citrusCompat)
    }

    fun buildDefaultUserAgent(
        versionName: String,
        coreTag: String?,
        citrusCompat: String = "",
    ): String {
        val core = coreTag?.trim()?.let { releaseTag.find(it)?.groupValues?.get(1) }
        val app = semverPrefix.find(versionName)?.groupValues?.get(1) ?: versionName
        return buildString {
            append("clash.meta/")
            if (core.isNullOrEmpty()) append("mihomo") else append('v').append(core).append(" mihomo/v").append(core)
            if (citrusCompat.isNotEmpty()) append(" citrus/").append(citrusCompat)
            append(" ClashFest/").append(app)
        }
    }

    fun build(context: Context, userAgentOverride: String? = null): Map<String, String> {
        val ua = userAgentOverride?.trim().takeUnless { it.isNullOrBlank() } ?: defaultUserAgent(context)
        return LinkedHashMap<String, String>().apply {
            put("User-Agent", ua)
            putAll(SubscriptionDeviceHeaders.headerMap(context))
        }
    }

    fun toJson(context: Context, userAgentOverride: String? = null): String =
        JSONObject(build(context, userAgentOverride)).toString()

    /**
     * Native fetch already sets its own stable User-Agent in Go layer.
     * Inject UA only when user explicitly overrides it for a subscription.
     */
    fun toNativeFetchJson(
        context: Context,
        userAgentOverride: String? = null,
        modernFingerprints: Boolean = false,
    ): String {
        val map = LinkedHashMap<String, String>().apply {
            putAll(SubscriptionDeviceHeaders.headerMap(context))
            userAgentOverride?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let { put("User-Agent", it) }
            // Subscription server only: native fetch keeps it from other hosts, redirects included.
            if (modernFingerprints) put(HEADER_FINGERPRINT_POLICY, "modern")
        }
        return JSONObject(map as Map<*, *>).toString()
    }
}
