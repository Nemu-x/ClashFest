package com.github.kr328.clash.service.store

import android.content.Context
import com.github.kr328.clash.core.model.FingerprintPolicy
import com.github.kr328.clash.core.model.RealityMlkemPolicy
import com.github.kr328.clash.common.store.Store
import com.github.kr328.clash.common.store.asStoreProvider
import android.os.Build
import com.github.kr328.clash.service.PreferenceProvider
import com.github.kr328.clash.service.model.AccessControlMode
import com.github.kr328.clash.service.model.GeoDataSourcePreset
import com.github.kr328.clash.service.model.ProxyHardeningMode
import java.util.*

class ServiceStore(context: Context) {
    private val store = Store(
        PreferenceProvider
            .createSharedPreferencesFromContext(context)
            .asStoreProvider()
    )

    var activeProfile: UUID? by store.typedString(
        key = "active_profile",
        from = { if (it.isBlank()) null else UUID.fromString(it) },
        to = { it?.toString() ?: "" }
    )

    var bypassPrivateNetwork: Boolean by store.boolean(
        key = "bypass_private_network",
        defaultValue = true
    )

    var accessControlMode: AccessControlMode by store.enum(
        key = "access_control_mode",
        defaultValue = AccessControlMode.AcceptAll,
        values = AccessControlMode.values()
    )

    var accessControlPackages by store.stringSet(
        key = "access_control_packages",
        defaultValue = emptySet()
    )

    /**
     * `true` after [accessControlPackages] has been seeded from a regional
     * bypass preset (or edited manually). Prevents repeatedly clobbering the
     * user's edits with preset prompts. Key kept from the RU-only era for
     * migration.
     */
    var bypassPresetSeeded by store.boolean(
        key = "russian_bypass_seeded",
        defaultValue = false
    )

    var dnsHijacking by store.boolean(
        key = "dns_hijacking",
        defaultValue = true
    )

    var systemProxy by store.boolean(
        key = "system_proxy",
        defaultValue = false
    )

    /** When true, [android.net.VpnService.Builder.allowBypass] is used (apps may exit the VPN). Default off; UI hidden — prefer profile rules. */
    var allowBypass by store.boolean(
        key = "allow_bypass",
        defaultValue = false
    )

    var allowIpv6 by store.boolean(
        key = "allow_ipv6",
        defaultValue = false
    )

    /**
     * User opted into a reachable local SOCKS/HTTP listener on loopback (Settings -> Network ->
     * Local proxy). Off by default: [proxyHardeningMode] Strict disables every local listener so
     * other apps cannot bypass the per-app routing rules via `127.0.0.1`. Turning this on is an
     * explicit trade — the listener comes back, gated by [localProxyCredential].
     */
    var localProxyEnabled by store.boolean(
        key = "local_proxy_enabled",
        defaultValue = false
    )

    /**
     * Port ClashFest pins the local listener to when [localProxyEnabled]. Pinned by us rather than
     * inherited from the subscription so the value shown in Settings is always the real one —
     * users need a stable `127.0.0.1:port` to paste into a container or another app.
     */
    var localProxyPort by store.int(
        key = "local_proxy_port",
        defaultValue = 7890
    )

    /**
     * Stable `user:pass` for the local listener, minted on first use and kept across reconnects.
     * The session credential RuntimeSocksAuth rotates per service start is right for the hardening
     * default, but useless for a container config that must survive a reconnect. Lives in the app's
     * sandboxed prefs; the UI gates *displaying* it behind a device-credential prompt.
     */
    var localProxyCredential by store.string(
        key = "local_proxy_credential",
        defaultValue = ""
    )

    var tunStackMode by store.string(
        key = "tun_stack_mode",
        // Default "system" (matches upstream CMFA). "auto" follows the subscription's tun.stack;
        // explicit values (system/gvisor/mixed/mips) are the user's manual pick; an operator
        // `X-Network-Stack` header can lock the stack over any of them. See TunStackResolver.
        defaultValue = "system"
    )

    // TCP congestion control of the mips stack: "auto" follows the subscription's
    // tun.congestion-controller, or cubic/reno/bbr/bbr3 by hand. See TunCongestionResolver.
    var tunCongestionControl by store.string(
        key = "tun_congestion_control",
        defaultValue = "auto"
    )

    // Stack the running tunnel was opened with (written by TunService at TUN open). The UI compares
    // it with what TunStackResolver resolves now, to tell the user a changed operator header only
    // takes effect after a reconnect.
    var appliedTunStack by store.string(
        key = "applied_tun_stack",
        defaultValue = ""
    )

    var dynamicNotification by store.boolean(
        key = "dynamic_notification",
        defaultValue = true
    )

    /**
     * When true, externally-originated control intents (START/STOP/TOGGLE_CLASH
     * via the exported ExternalControlActivity) are honored. Default false so
     * external apps cannot drive the VPN unless the user explicitly opts in.
     * An external stop is always surfaced via a notification regardless of this
     * flag (see SEC-3 / external-control-policy).
     */
    var allowExternalControl by store.boolean(
        key = "allow_external_control",
        // Secure-by-default (H-01): external apps can't drive the VPN unless the user opts in.
        defaultValue = false
    )

    /**
     * Hardening level applied at runtime against SOCKS5/HTTP/Mixed listener
     * leaks and direct access to the TUN interface from other apps. See
     * [ProxyHardeningMode]. Default is [ProxyHardeningMode.Strict] on Android
     * 10+ and [ProxyHardeningMode.Compat] otherwise.
     */
    var proxyHardeningMode: ProxyHardeningMode by store.enum(
        key = "proxy_hardening_mode",
        defaultValue = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ProxyHardeningMode.Strict
        else
            ProxyHardeningMode.Compat,
        values = ProxyHardeningMode.values()
    )

    /**
     * When true, ClashFest seeds default mirrors for `geox-url` if the
     * imported profile does not specify them. Prevents the
     * `cant download geoip.dat` failure on subscriptions that rely on
     * GEOIP/GEOSITE rules without bundling a download URL.
     */
    var seedDefaultGeoMirrors by store.boolean(
        key = "seed_default_geo_mirrors",
        defaultValue = true
    )

    /**
     * When true, manual proxy selector switches keep active connections on the
     * previous proxy (useful for long-running downloads/streams). Default false
     * preserves historical behavior: connections are closed so new traffic
     * uses the freshly selected proxy.
     */
    var keepConnectionsOnOldProxy by store.boolean(
        key = "keep_connections_on_old_proxy",
        defaultValue = false
    )

    /**
     * When true (default), a default-network switch (Wi-Fi <-> cellular, Wi-Fi roaming,
     * airplane-mode recovery) closes stale connections and force-runs group health checks so
     * fallback/url-test groups converge immediately instead of waiting out their test interval.
     * See NetworkObserveModule. Off = legacy behavior (DNS refresh only).
     */
    var networkSwitchReaction by store.boolean(
        key = "network_switch_reaction",
        defaultValue = true
    )

    /**
     * Opt-in: rewrite REALITY nodes to advertise X25519MLKEM768 and use the chrome fingerprint
     * (see RealityCompat). Xray-core 26.9.8+ requires it, but older servers silently drop such a
     * ClientHello (1.2.0 shipped it on by default and broke whole subscriptions), so it is OFF
     * unless the user turns it on. Applied at compose time only, never baked into the base.
     */
    var realityMlkemCompat by store.boolean(
        key = "reality_mlkem_compat",
        defaultValue = false
    )

    /**
     * REALITY X25519MLKEM768 key-share policy, applied inside the core (patch 0002,
     * docs/core-patches.md). Auto learns per server and is the default; On also keeps
     * the compose-time rewrite (chrome fingerprint + support-x25519mlkem768) that the
     * old boolean used to drive.
     */
    var realityMlkemPolicy: RealityMlkemPolicy by store.enum(
        key = "reality_mlkem_policy",
        defaultValue = RealityMlkemPolicy.Auto,
        values = RealityMlkemPolicy.values()
    )

    /**
     * Xray-style client version the REALITY ClientHello carries (patch 0001). Servers
     * with `minClientVer` / `maxClientVer` compare against it; blank = core default.
     */
    var realityClientVersion by store.string(
        key = "reality_client_version",
        defaultValue = ""
    )

    /**
     * What `client-fingerprint: chrome` / `firefox` mean in the core (patch 0045,
     * docs/core-patches.md). Modern sends the newest browser hello the core was checked with.
     */
    var fingerprintPolicy: FingerprintPolicy by store.enum(
        key = "tls_fingerprint_policy",
        defaultValue = FingerprintPolicy.Modern,
        values = FingerprintPolicy.values()
    )

    /** Slow down the core's periodic checks while the screen is off or the device dozes (patch 0044). */
    var powerSave by store.boolean(
        key = "power_save",
        defaultValue = true
    )

    private var realityPolicyMigrated by store.boolean(
        key = "reality_mlkem_policy_migrated",
        defaultValue = false
    )

    /** The old opt-in boolean becomes the explicit On policy exactly once. */
    fun migrateRealityPolicy() {
        if (realityPolicyMigrated) return
        if (realityMlkemCompat) realityMlkemPolicy = RealityMlkemPolicy.On
        realityPolicyMigrated = true
    }

    /** Compose-time REALITY rewrite is now a consequence of the explicit On policy. */
    val realityComposeRewrite: Boolean
        get() = realityMlkemPolicy == RealityMlkemPolicy.On

    var geoDataSourcePreset: GeoDataSourcePreset by store.enum(
        key = "geo_data_source_preset",
        defaultValue = GeoDataSourcePreset.Global,
        values = GeoDataSourcePreset.values()
    )

    /** Background updates of the geodata databases also over a metered network, mobile above all. */
    var geoUpdateOverMetered: Boolean by store.boolean(
        key = "geo_update_over_metered",
        defaultValue = false
    )

    var geoDataCustomGeoIp: String by store.string(
        key = "geo_data_custom_geoip",
        defaultValue = ""
    )

    var geoDataCustomGeoSite: String by store.string(
        key = "geo_data_custom_geosite",
        defaultValue = ""
    )

    var geoDataCustomMmdb: String by store.string(
        key = "geo_data_custom_mmdb",
        defaultValue = ""
    )

    var geoDataCustomAsn: String by store.string(
        key = "geo_data_custom_asn",
        defaultValue = ""
    )

    /**
     * When true (operator policy via `share-links` headers), subscription URL/source
     * edits from UI are rejected and share/copy actions are disabled.
     */
    private val rawPrefs = PreferenceProvider.createSharedPreferencesFromContext(context)

    /**
     * Per-profile share-links lock. The operator policy travels per
     * subscription (different profiles can have different `share-links`
     * policies), so this can't be a single global flag.
     */
    fun subscriptionShareLinksLockedFor(uuid: UUID): Boolean =
        rawPrefs.getBoolean("subscription_share_links_locked_$uuid", false)

    fun setSubscriptionShareLinksLockedFor(uuid: UUID, value: Boolean) {
        rawPrefs.edit().also { e ->
            if (value) e.putBoolean("subscription_share_links_locked_$uuid", true)
            else e.remove("subscription_share_links_locked_$uuid")
        }.apply()
    }

    /**
     * Per-profile operator-forced TUN stack from the `X-Network-Stack` subscription header
     * (system/gvisor/mixed = lock; `auto` = don't lock). Travels per subscription like the
     * share-links policy. null when the operator didn't send it. See [TunStackResolver].
     */
    fun subscriptionNetworkStackFor(uuid: UUID): String? =
        rawPrefs.getString("subscription_network_stack_$uuid", null)

    fun setSubscriptionNetworkStackFor(uuid: UUID, value: String?) {
        rawPrefs.edit().also { e ->
            if (value.isNullOrBlank()) e.remove("subscription_network_stack_$uuid")
            else e.putString("subscription_network_stack_$uuid", value)
        }.apply()
    }

    /**
     * Per-profile operator-recommended bypass preset id from the `X-Bypass-Preset`
     * subscription header. Only a *recommendation*: the client offers it once with an
     * explicit confirm and never auto-applies (per-app bypass = traffic outside the
     * tunnel, a user decision). null when the operator didn't send it.
     */
    fun subscriptionBypassPresetFor(uuid: UUID): String? =
        rawPrefs.getString("subscription_bypass_preset_$uuid", null)

    fun setSubscriptionBypassPresetFor(uuid: UUID, value: String?) {
        rawPrefs.edit().also { e ->
            if (value.isNullOrBlank()) e.remove("subscription_bypass_preset_$uuid")
            else e.putString("subscription_bypass_preset_$uuid", value)
        }.apply()
    }

    /**
     * The preset id whose operator recommendation was already offered (and answered)
     * for this profile — the offer shows once per (profile, preset id); a changed
     * header value re-offers once.
     */
    fun subscriptionBypassPresetOfferedFor(uuid: UUID): String? =
        rawPrefs.getString("subscription_bypass_preset_offered_$uuid", null)

    fun setSubscriptionBypassPresetOfferedFor(uuid: UUID, value: String?) {
        rawPrefs.edit().also { e ->
            if (value.isNullOrBlank()) e.remove("subscription_bypass_preset_offered_$uuid")
            else e.putString("subscription_bypass_preset_offered_$uuid", value)
        }.apply()
    }

    /**
     * Per-profile operator policy for desync on top of the subscription from the `X-Desync`
     * header (`allow` / `on` / `deny`); null when the operator didn't send it. See
     * [com.github.kr328.clash.service.util.DesyncOverlayPolicy].
     */
    fun subscriptionDesyncPolicyFor(uuid: UUID): String? =
        rawPrefs.getString("subscription_desync_policy_$uuid", null)

    fun setSubscriptionDesyncPolicyFor(uuid: UUID, value: String?) {
        rawPrefs.edit().also { e ->
            if (value.isNullOrBlank()) e.remove("subscription_desync_policy_$uuid")
            else e.putString("subscription_desync_policy_$uuid", value)
        }.apply()
    }

    /** Per-profile `X-Update-On-Connect: always`: refetch the subscription on every connect. */
    fun subscriptionUpdateOnConnectFor(uuid: UUID): Boolean =
        rawPrefs.getBoolean("subscription_update_on_connect_$uuid", false)

    fun setSubscriptionUpdateOnConnectFor(uuid: UUID, value: Boolean) {
        rawPrefs.edit().also { e ->
            if (value) e.putBoolean("subscription_update_on_connect_$uuid", true)
            else e.remove("subscription_update_on_connect_$uuid")
        }.apply()
    }

    /** Per-profile `X-Auto-Connect` default (`boot,open` / `boot` / `open` / `none`), see [com.github.kr328.clash.service.util.AutoConnectPolicy]. */
    fun subscriptionAutoConnectFor(uuid: UUID): String? =
        rawPrefs.getString("subscription_auto_connect_$uuid", null)

    fun setSubscriptionAutoConnectFor(uuid: UUID, value: String?) {
        rawPrefs.edit().also { e ->
            if (value.isNullOrBlank()) e.remove("subscription_auto_connect_$uuid")
            else e.putString("subscription_auto_connect_$uuid", value)
        }.apply()
    }

    /**
     * The user's own auto-connect switches: "" = never touched (the operator's `X-Auto-Connect`
     * default applies), "true" / "false" = the user's choice, which always wins.
     */
    var autoConnectOnBootChoice by store.string(
        key = "auto_connect_on_boot",
        defaultValue = ""
    )

    var autoConnectOnOpenChoice by store.string(
        key = "auto_connect_on_open",
        defaultValue = ""
    )

    /** Per-profile spare subscription address from `X-Subscription-Fallback-Url`, see [com.github.kr328.clash.service.util.SubscriptionUrlMigration]. */
    fun subscriptionFallbackUrlFor(uuid: UUID): String? =
        rawPrefs.getString("subscription_fallback_url_$uuid", null)

    fun setSubscriptionFallbackUrlFor(uuid: UUID, value: String?) {
        rawPrefs.edit().also { e ->
            if (value.isNullOrBlank()) e.remove("subscription_fallback_url_$uuid")
            else e.putString("subscription_fallback_url_$uuid", value)
        }.apply()
    }

    /** One-shot: the host the subscription moved to on the last update, for a toast. */
    fun setSubscriptionMovedTo(uuid: UUID, host: String) {
        rawPrefs.edit().putString("subscription_moved_to_$uuid", host).apply()
    }

    fun consumeSubscriptionMovedTo(uuid: UUID): String? {
        val host = rawPrefs.getString("subscription_moved_to_$uuid", null)
        if (host != null) rawPrefs.edit().remove("subscription_moved_to_$uuid").apply()
        return host
    }

    /** Drops every per-profile operator policy on profile delete. */
    fun clearSubscriptionPoliciesFor(uuid: UUID) {
        rawPrefs.edit()
            .remove("subscription_share_links_locked_$uuid")
            .remove("subscription_network_stack_$uuid")
            .remove("subscription_bypass_preset_$uuid")
            .remove("subscription_bypass_preset_offered_$uuid")
            .remove("subscription_desync_policy_$uuid")
            .remove("subscription_update_on_connect_$uuid")
            .remove("subscription_auto_connect_$uuid")
            .remove("subscription_fallback_url_$uuid")
            .remove("subscription_moved_to_$uuid")
            .apply()
    }

    /**
     * Per-profile: route this subscription's download through the tunnel (rule matching), which is
     * the engine default. Some subscriptions are only reachable off-tunnel, so the user can turn it
     * off to force a direct dial (issue #178). Stored per subscription, like the share-links policy.
     */
    fun subscriptionUpdateViaProxy(uuid: UUID): Boolean =
        rawPrefs.getBoolean("subscription_update_via_proxy_$uuid", true)

    fun setSubscriptionUpdateViaProxy(uuid: UUID, value: Boolean) {
        rawPrefs.edit().putBoolean("subscription_update_via_proxy_$uuid", value).apply()
    }

    /**
     * Per-profile DNS & Hosts master-toggle state. When true the profile's
     * `dns:`/`hosts:` are user-owned: editable in the DNS & Hosts screen and
     * preserved across subscription refreshes. Cleared by the master-toggle
     * teardown.
     */
    fun isDnsHostsManaged(uuid: UUID): Boolean =
        rawPrefs.getBoolean("dns_hosts_managed_$uuid", false)

    fun setDnsHostsManaged(uuid: UUID, managed: Boolean) {
        rawPrefs.edit().putBoolean("dns_hosts_managed_$uuid", managed).apply()
    }

    /** Per-profile: the user manages this profile's `tunnels:` via the editor. */
    fun isTunnelsManaged(uuid: UUID): Boolean =
        rawPrefs.getBoolean("tunnels_managed_$uuid", false)

    fun setTunnelsManaged(uuid: UUID, managed: Boolean) {
        rawPrefs.edit().putBoolean("tunnels_managed_$uuid", managed).apply()
    }

    /**
     * Per-profile one-shot marker: the last subscription update produced a config
     * the engine rejected even though the fetched subscription was valid (i.e. our
     * merge introduced the break). Set by ProfileProcessor, consumed by the UI to
     * show a single warning toast.
     */
    fun setUpdateEngineWarning(uuid: UUID, warned: Boolean) {
        rawPrefs.edit().putBoolean("update_engine_warning_$uuid", warned).apply()
    }

    /** Reads and clears the marker (one-shot). */
    fun consumeUpdateEngineWarning(uuid: UUID): Boolean {
        val warned = rawPrefs.getBoolean("update_engine_warning_$uuid", false)
        if (warned) rawPrefs.edit().remove("update_engine_warning_$uuid").apply()
        return warned
    }

    /**
     * Per-profile one-shot list of rules the last update dropped because their
     * policy (proxy/group) no longer existed in the new subscription. Set by
     * ProfileProcessor, consumed by the UI to warn the user.
     */
    fun setOrphanedRulesDropped(uuid: UUID, rules: List<String>) {
        if (rules.isEmpty()) {
            rawPrefs.edit().remove("orphaned_rules_$uuid").apply()
        } else {
            rawPrefs.edit().putString("orphaned_rules_$uuid", rules.joinToString("\n")).apply()
        }
    }

    /** Reads and clears the dropped-rules marker (one-shot). */
    fun consumeOrphanedRulesDropped(uuid: UUID): List<String> {
        val s = rawPrefs.getString("orphaned_rules_$uuid", null) ?: return emptyList()
        rawPrefs.edit().remove("orphaned_rules_$uuid").apply()
        return s.split("\n").filter { it.isNotBlank() }
    }

    /**
     * How many dangling proxy-group member references were pruned during the last load recovery
     * (ConfigurationModule → ProxyGroupsYamlEdit.pruneDanglingProxyGroupReferences). Set on the
     * load path, consumed by the UI to warn the user that the profile loaded but was repaired.
     */
    fun setProxyGroupsRepaired(uuid: UUID, removedRefs: Int) {
        if (removedRefs <= 0) {
            rawPrefs.edit().remove("proxy_groups_repaired_$uuid").apply()
        } else {
            rawPrefs.edit().putInt("proxy_groups_repaired_$uuid", removedRefs).apply()
        }
    }

    /** Reads and clears the proxy-group repair marker (one-shot). Returns 0 when nothing pending. */
    fun consumeProxyGroupsRepaired(uuid: UUID): Int {
        val n = rawPrefs.getInt("proxy_groups_repaired_$uuid", 0)
        if (n > 0) rawPrefs.edit().remove("proxy_groups_repaired_$uuid").apply()
        return n
    }

    companion object {
        private const val KEY_ALLOW_BYPASS = "allow_bypass"
        private const val KEY_ALLOW_EXTERNAL_CONTROL = "allow_external_control"
        private const val KEY_ACTIVE_PROFILE = "active_profile"
        private const val MIGRATION_ALLOW_BYPASS_OFF_V1 = "migration_allow_bypass_off_v1"
        private const val MIGRATION_REALITY_COMPAT_REFETCH_V1 = "migration_reality_compat_refetch_v1"

        /**
         * 1.2.0 baked the REALITY rewrite into every imported subscription base. One re-fetch per
         * URL profile restores the operator's config; true exactly once after the upgrade.
         */
        fun consumeRealityCompatRefetch(context: Context): Boolean {
            val prefs = PreferenceProvider.createSharedPreferencesFromContext(context)
            if (prefs.getBoolean(MIGRATION_REALITY_COMPAT_REFETCH_V1, false)) return false
            prefs.edit().putBoolean(MIGRATION_REALITY_COMPAT_REFETCH_V1, true).apply()
            return true
        }
        private const val MIGRATION_EXTERNAL_CONTROL_DEFAULT_V1 = "migration_external_control_default_v1"

        /** One-time upgrade migrations. Each is idempotent and guarded by its own flag. */
        fun runMigrations(context: Context) {
            val prefs = PreferenceProvider.createSharedPreferencesFromContext(context)

            // Force allow-bypass off for upgrades (previously default true); keep the key for a
            // future dev/advanced toggle.
            if (!prefs.getBoolean(MIGRATION_ALLOW_BYPASS_OFF_V1, false)) {
                prefs.edit()
                    .putBoolean(KEY_ALLOW_BYPASS, false)
                    .putBoolean(MIGRATION_ALLOW_BYPASS_OFF_V1, true)
                    .apply()
            }

            // H-01: external control defaults OFF (secure-by-default). Do not silently
            // enable it during migration: users must explicitly opt in before other apps
            // can start, stop, or toggle the VPN.
            if (!prefs.getBoolean(MIGRATION_EXTERNAL_CONTROL_DEFAULT_V1, false)) {
                prefs.edit()
                    .putBoolean(MIGRATION_EXTERNAL_CONTROL_DEFAULT_V1, true)
                    .apply()
            }
        }
    }
}
