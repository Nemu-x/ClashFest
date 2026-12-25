package com.github.kr328.clash.service

import android.content.Context
import android.net.Uri
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.SubscriptionUsage
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.FingerprintPolicy
import com.github.kr328.clash.service.data.Imported
import com.github.kr328.clash.service.data.ImportedDao
import com.github.kr328.clash.service.data.Pending
import com.github.kr328.clash.service.data.PendingDao
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.remote.IFetchObserver
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.FetchHeadersFile
import com.github.kr328.clash.service.util.SubscriptionUrlMigration
import com.github.kr328.clash.service.util.GeoUrlSanitizer
import com.github.kr328.clash.service.util.MihomoConfigDocument
import com.github.kr328.clash.service.util.RuleApplyService
import com.github.kr328.clash.service.util.RuleMapper
import com.github.kr328.clash.service.util.FetchErrorClassifier
import com.github.kr328.clash.service.util.MergeEngineVerdict
import com.github.kr328.clash.service.util.OperatorPolicyHeaders
import com.github.kr328.clash.service.util.ConfigComposer
import com.github.kr328.clash.service.util.ConfigScriptException
import com.github.kr328.clash.service.util.ConfigScriptPolicy
import com.github.kr328.clash.service.util.DesyncOverlayPolicy
import com.github.kr328.clash.service.util.DesyncProfileConfig
import com.github.kr328.clash.service.util.GeoDataSources
import com.github.kr328.clash.service.util.ProfileComposer
import com.github.kr328.clash.service.util.RawConfigEdit
import com.github.kr328.clash.service.util.ProfileMigration
import com.github.kr328.clash.service.util.UserLayerStore
import com.github.kr328.clash.service.util.YamlHardener
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.service.util.pendingDir
import com.github.kr328.clash.service.util.processingDir
import com.github.kr328.clash.common.util.ShareImportSupport
import com.github.kr328.clash.common.util.SubscriptionOverrides
import com.github.kr328.clash.common.util.SubscriptionRequestHeaders
import com.github.kr328.clash.service.util.sendProfileChanged
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.*
import java.util.concurrent.TimeUnit


object ProfileProcessor {
    private val profileLock = Mutex()
    private val processLock = Mutex()

    suspend fun apply(context: Context, uuid: UUID, callback: IFetchObserver? = null) {
        withContext(Dispatchers.IO) {
            processLock.withLock {
                val snapshot = profileLock.withLock {
                    val pending = PendingDao().queryByUUID(uuid)
                        ?: throw IllegalArgumentException("profile $uuid not found")

                    pending.enforceFieldValid()

                    context.processingDir.deleteRecursively()
                    context.processingDir.mkdirs()

                    context.pendingDir.resolve(pending.uuid.toString())
                        .copyRecursively(context.processingDir, overwrite = true)

                    pending
                }

                // A hand-edited config.yaml (Browse files → external editor) on a File profile:
                // decided on raw bytes, before the sanitizers below rewrite the processing copy.
                val desyncOnly = snapshot.desyncSettings != null
                // Desync only: config.yaml is generated from the stored settings (never fetched, never
                // hand-edited), before the engine check below validates it like any File profile.
                if (desyncOnly) {
                    DesyncProfileConfig.writeTo(context.processingDir, snapshot.desyncSettings)
                }

                val rawEdited = !desyncOnly && snapshot.type == Profile.Type.File && RawConfigEdit.isEdited(
                    imported = File(context.importedDir, "${snapshot.uuid}/config.yaml"),
                    candidate = File(context.processingDir, "config.yaml"),
                )

                val force = snapshot.type != Profile.Type.File
                var cb = callback

                val userAgentOverride = SubscriptionOverrides.getUserAgent(context, snapshot.uuid)
                val strictUserAgent = SubscriptionOverrides.isStrictUserAgent(context, snapshot.uuid)
                // age: install this profile's identity before the fetch — the Go side
                // decrypts the downloaded body in place (decryptConfigInPlace) so the
                // rest of the (text-based) pipeline sees plain YAML.
                Clash.setAgeSecretKey(snapshot.ageSecretKey?.takeIf { it.isNotBlank() })
                try {
                    Clash.fetchAndValid(
                        context.processingDir,
                        snapshot.source,
                        force,
                        ServiceStore(context).subscriptionUpdateViaProxy(snapshot.uuid),
                        subscriptionFetchHeaders(context, userAgentOverride),
                    ) {
                        try {
                            cb?.updateStatus(it)
                        } catch (e: Exception) {
                            cb = null

                            Log.w("Report fetch status callback failed", e)
                        }
                    }.await()
                } catch (e: Exception) {
                    if (userAgentOverride.isNullOrBlank() || strictUserAgent) {
                        throw FetchErrorClassifier.clarify(context.processingDir, e)
                    }

                    Log.w("Subscription fetch failed with custom User-Agent, retrying default core User-Agent", e)
                    Clash.fetchAndValid(
                        context.processingDir,
                        snapshot.source,
                        force,
                        ServiceStore(context).subscriptionUpdateViaProxy(snapshot.uuid),
                        subscriptionFetchHeaders(context, null),
                    ) {
                        try {
                            cb?.updateStatus(it)
                        } catch (e2: Exception) {
                            cb = null
                            Log.w("Report fetch status callback failed", e2)
                        }
                    }.await()
                }

                GeoUrlSanitizer.sanitizeProfile(context.processingDir)
                YamlHardener.hardenProfile(
                    context.processingDir,
                    ServiceStore(context).proxyHardeningMode,
                )
                // Overlay (config-overlay-architecture): record the imported config as the
                // subscription base so future updates / VPN starts can compose the user layer on top.
                runCatching {
                    val cfg = File(context.processingDir, "config.yaml")
                    if (cfg.isFile) {
                        File(context.processingDir, ProfileComposer.SUBSCRIPTION_FILE).writeText(cfg.readText())
                    }
                }
                if (rawEdited) {
                    // The edited text is the new base and already carries the layer's content;
                    // replaying the layer at VPN start would revert the user's changes.
                    val layer = UserLayerStore.loadAt(context.processingDir)
                    if (RawConfigEdit.hasContentEdits(layer)) {
                        UserLayerStore.saveAt(context.processingDir, RawConfigEdit.layerAfterRawEdit(layer))
                        Log.i("Hand-edited config for ${snapshot.uuid}: in-app layer content folded into the base")
                    }
                }

                withContext(NonCancellable) {
                    profileLock.withLock {
                        if (PendingDao().queryByUUID(snapshot.uuid) != snapshot) return@withLock
                        context.importedDir.resolve(snapshot.uuid.toString())
                            .deleteRecursively()
                        context.processingDir
                            .copyRecursively(context.importedDir.resolve(snapshot.uuid.toString()))

                        val old = ImportedDao().queryByUUID(snapshot.uuid)
                        var upload: Long = 0
                        var download: Long = 0
                        var total: Long = 0
                        var expire: Long = 0
                        if (snapshot?.type == Profile.Type.Url) {
                            // Quota comes from the header snapshot the Go fetch persisted
                            // alongside config.yaml — the import above IS the request, so
                            // no second GET (which doubled traffic on fetch-counting
                            // panels and could race the primary download) is needed.
                            FetchHeadersFile.readFrom(context.processingDir)?.let { headers ->
                                val usage = SubscriptionUsage.parse(headers.get("subscription-userinfo"))
                                upload = usage?.upload ?: 0L
                                download = usage?.download ?: 0L
                                total = usage?.total ?: 0L
                                expire = usage?.expireAt?.times(1000L) ?: 0L
                                // Same https-only rule as the update path (ProfileManager.updateFlow).
                                if (snapshot.source.startsWith("https://", true)) {
                                    OperatorPolicyHeaders.applyFromSnapshot(context, snapshot.uuid, headers)
                                }
                            }
                            val new = Imported(
                                snapshot.uuid,
                                snapshot.name,
                                snapshot.type,
                                snapshot.source,
                                snapshot.interval,
                                upload,
                                download,
                                total,
                                expire,
                                old?.createdAt ?: System.currentTimeMillis(),
                                old?.profileOrder ?: snapshot.profileOrder,
                                ageSecretKey = snapshot.ageSecretKey,
                                desyncSettings = snapshot.desyncSettings,
                            )
                            if (old != null) {
                                ImportedDao().update(new)
                            } else {
                                ImportedDao().insert(new)
                            }

                            PendingDao().remove(snapshot.uuid)

                            context.pendingDir.resolve(snapshot.uuid.toString())
                                .deleteRecursively()

                            context.sendProfileChanged(snapshot.uuid)
                        } else if (snapshot?.type == Profile.Type.File) {
                            val new = Imported(
                                snapshot.uuid,
                                snapshot.name,
                                snapshot.type,
                                snapshot.source,
                                snapshot.interval,
                                upload,
                                download,
                                total,
                                expire,
                                old?.createdAt ?: System.currentTimeMillis(),
                                old?.profileOrder ?: snapshot.profileOrder,
                                ageSecretKey = snapshot.ageSecretKey,
                                desyncSettings = snapshot.desyncSettings,
                            )
                            if (old != null) {
                                ImportedDao().update(new)
                            } else {
                                ImportedDao().insert(new)
                            }

                            PendingDao().remove(snapshot.uuid)

                            context.pendingDir.resolve(snapshot.uuid.toString())
                                .deleteRecursively()

                            context.sendProfileChanged(snapshot.uuid)
                        }
                    }
                }
            }
        }
    }

    suspend fun update(context: Context, uuid: UUID, callback: IFetchObserver?) {
        withContext(Dispatchers.IO) {
            processLock.withLock {
                val snapshot = profileLock.withLock {
                    val imported = ImportedDao().queryByUUID(uuid)
                        ?: throw IllegalArgumentException("profile $uuid not found")

                    context.processingDir.deleteRecursively()
                    context.processingDir.mkdirs()

                    context.importedDir.resolve(imported.uuid.toString())
                        .copyRecursively(context.processingDir, overwrite = true)

                    imported
                }

                val configFile = File(context.processingDir, "config.yaml")
                val serviceStore = ServiceStore(context)
                val dnsHostsManaged = serviceStore.isDnsHostsManaged(snapshot.uuid)
                val tunnelsManaged = serviceStore.isTunnelsManaged(snapshot.uuid)
                // Overlay (config-overlay-architecture): the user's edit layer is composed onto the
                // freshly fetched subscription below. Stage C — the user_layer store is the single
                // source of truth once the overlay is active, so we no longer re-extract it from the
                // (composed) config.yaml on every update: that string-extraction was the last
                // reconciling path, exactly the divergence class this epic removes.
                val capturedLayer = if (ProfileMigration.isMigrated(context.processingDir)) {
                    // Overlay active: carry the store as-is. Every editor writes it directly, so it
                    // already holds the authoritative intent; re-deriving from config.yaml could only
                    // diverge.
                    UserLayerStore.loadAt(context.processingDir)
                } else if (configFile.isFile) {
                    // Legacy install updating before its first post-upgrade VPN-start migration: one
                    // time, extract the edits baked into the current config.yaml so nothing is lost.
                    ProfileMigration.buildLayerFromConfig(
                        profileDir = context.processingDir,
                        rulesStateJson = File(context.processingDir, "rules_state.json").takeIf { it.isFile }
                            ?.let { runCatching { it.readText() }.getOrNull() },
                        dnsHostsManaged = dnsHostsManaged,
                        tunnelsManaged = tunnelsManaged,
                        parseSnapshot = { d -> runCatching { Clash.parseProfileSnapshot(d) }.getOrNull() },
                        base = UserLayerStore.loadAt(context.processingDir),
                    )
                } else {
                    UserLayerStore.loadAt(context.processingDir)
                }

                var cb = callback
                var movedTo: String? = null

                val userAgentOverride = SubscriptionOverrides.getUserAgent(context, snapshot.uuid)
                val strictUserAgent = SubscriptionOverrides.isStrictUserAgent(context, snapshot.uuid)
                var effectiveUserAgentOverride = userAgentOverride
                // age: same as apply() — key first, the Go fetch decrypts on disk.
                Clash.setAgeSecretKey(snapshot.ageSecretKey?.takeIf { it.isNotBlank() })
                if (snapshot.desyncSettings != null) {
                    // Desync only: "update" regenerates the base from the stored settings; the
                    // overlay below composes the user layer onto it like onto a fetched body.
                    DesyncProfileConfig.writeTo(context.processingDir, snapshot.desyncSettings)
                    Clash.fetchAndValid(context.processingDir, "", false, false, "{}") {
                        try {
                            cb?.updateStatus(it)
                        } catch (e: Exception) {
                            cb = null
                            Log.w("Report fetch status callback failed", e)
                        }
                    }.await()
                } else {
                    // One fetch of [url] into [dir], with the default-User-Agent retry.
                    suspend fun fetchFrom(dir: File, url: String) {
                        try {
                            Clash.fetchAndValid(
                                dir,
                                url,
                                true,
                                ServiceStore(context).subscriptionUpdateViaProxy(snapshot.uuid),
                                subscriptionFetchHeaders(context, userAgentOverride),
                            ) {
                                try {
                                    cb?.updateStatus(it)
                                } catch (e: Exception) {
                                    cb = null

                                    Log.w("Report fetch status callback failed", e)
                                }
                            }.await()
                        } catch (e: Exception) {
                            if (userAgentOverride.isNullOrBlank() || strictUserAgent) {
                                throw FetchErrorClassifier.clarify(dir, e)
                            }

                            Log.w("Subscription update failed with custom User-Agent, retrying default core User-Agent", e)
                            Clash.fetchAndValid(
                                dir,
                                url,
                                true,
                                ServiceStore(context).subscriptionUpdateViaProxy(snapshot.uuid),
                                subscriptionFetchHeaders(context, null),
                            ) {
                                try {
                                    cb?.updateStatus(it)
                                } catch (e2: Exception) {
                                    cb = null
                                    Log.w("Report fetch status callback failed", e2)
                                }
                            }.await()
                            effectiveUserAgentOverride = null
                        }
                    }

                    // Operator-driven address change (SubscriptionUrlMigration): a spare address
                    // when the main one stops answering, and a verified move to a new one.
                    try {
                        fetchFrom(context.processingDir, snapshot.source)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        val fallback = serviceStore.subscriptionFallbackUrlFor(snapshot.uuid)
                            ?.takeIf { !SubscriptionUrlMigration.sameUrl(it, snapshot.source) }
                        if (fallback == null || !SubscriptionUrlMigration.fallbackWorthy(e)) throw e
                        Log.w("Subscription ${snapshot.uuid} unreachable, trying the operator's fallback address: ${e.message}")
                        try {
                            fetchFrom(context.processingDir, fallback)
                        } catch (e2: Exception) {
                            if (e2 is CancellationException) throw e2
                            Log.w("Fallback address failed too: ${e2.message}")
                            throw e
                        }
                        movedTo = fallback
                    }

                    val moveTo = SubscriptionUrlMigration.parse(
                        FetchHeadersFile.readFrom(context.processingDir)?.get(SubscriptionUrlMigration.HEADER_MOVE)
                    )?.takeIf { !SubscriptionUrlMigration.sameUrl(it, movedTo ?: snapshot.source) }
                    if (moveTo != null) {
                        // Check the new address with a real fetch before switching; on failure keep
                        // this update's result and try again on the next one.
                        val probe = File(context.processingDir.parentFile, "${context.processingDir.name}-move")
                        probe.deleteRecursively()
                        context.processingDir.copyRecursively(probe, overwrite = true)
                        try {
                            fetchFrom(probe, moveTo)
                            context.processingDir.deleteRecursively()
                            probe.copyRecursively(context.processingDir, overwrite = true)
                            movedTo = moveTo
                            Log.i("Subscription ${snapshot.uuid} moved by the operator to ${SubscriptionUrlMigration.hostOf(moveTo)}")
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Log.w("Operator's new subscription address does not work yet, keeping the current one: ${e.message}")
                        } finally {
                            probe.deleteRecursively()
                        }
                    }
                }

                // Clear any stale warnings from a previous update; set below only
                // if THIS merge breaks a config / drops an orphaned rule.
                ServiceStore(context).setUpdateEngineWarning(snapshot.uuid, false)
                ServiceStore(context).setOrphanedRulesDropped(snapshot.uuid, emptyList())
                if (configFile.isFile) {
                    val fetchedText = configFile.readText()
                    // The freshly fetched subscription is the new canonical base; persist it and
                    // compose the captured user layer on top (overlay model).
                    File(context.processingDir, ProfileComposer.SUBSCRIPTION_FILE).writeText(fetchedText)
                    UserLayerStore.saveAt(context.processingDir, capturedLayer)
                    val geoUrls = GeoDataSources.resolve(
                        preset = serviceStore.geoDataSourcePreset,
                        customGeoIp = serviceStore.geoDataCustomGeoIp,
                        customGeoSite = serviceStore.geoDataCustomGeoSite,
                        customMmdb = serviceStore.geoDataCustomMmdb,
                        customAsn = serviceStore.geoDataCustomAsn,
                    )
                    // A user script that stopped working must not stop the subscription from
                    // updating — a scheduled refresh has nobody watching it. Drop the script for
                    // this pass and keep everything else; the code is logged for the editor.
                    val composed = try {
                        ConfigComposer.compose(
                            fetchedText, capturedLayer, geoUrls, serviceStore.proxyHardeningMode,
                            realityCompat = serviceStore.realityComposeRewrite,
                            scriptRunner = ConfigScriptPolicy.runnerFor(context, snapshot.uuid, snapshot.name),
                            desyncRunner = DesyncOverlayPolicy.runnerFor(context, snapshot.uuid),
                        )
                    } catch (e: ConfigScriptException) {
                        Log.w("User script failed (${e.error.code}) for ${snapshot.uuid}; updating without it: ${e.message}")
                        serviceStore.setUpdateEngineWarning(snapshot.uuid, true)
                        ConfigComposer.compose(
                            fetchedText, capturedLayer.copy(script = null), geoUrls,
                            serviceStore.proxyHardeningMode,
                            realityCompat = serviceStore.realityComposeRewrite,
                            desyncRunner = DesyncOverlayPolicy.runnerFor(context, snapshot.uuid),
                        )
                    }
                    // Runtime engine gate (§config-engine-gate): NEVER apply a config the engine
                    // rejects. If our overlay broke an otherwise-valid subscription, fall back to the
                    // clean fetched subscription so the update still works, and surface that the local
                    // edits could not be applied. PreexistingBroken uses the fetched body as-is.
                    val gate = MergeEngineVerdict.gate(fetchedText, composed) { Clash.validateProfileBytes(it) }
                    val verdict = gate.verdict
                    val composedError = gate.composedError
                    when (verdict) {
                        MergeEngineVerdict.MergeIntroduced -> {
                            Log.w("Overlay broke a valid subscription for ${snapshot.uuid}; applying clean fetched instead. $composedError")
                            serviceStore.setUpdateEngineWarning(snapshot.uuid, true)
                        }
                        MergeEngineVerdict.PreexistingBroken ->
                            Log.w("Composed config invalid for ${snapshot.uuid}, but fetched was already invalid (using fetched): $composedError")
                        MergeEngineVerdict.Ok -> Unit
                    }
                    configFile.writeText(gate.config)
                    Log.d("Subscription overlay composed: user layer re-applied onto fresh subscription for ${snapshot.uuid}")

                    // Subscription providers are already on disk from the fetch above; this pass only
                    // downloads local-only providers reintroduced by the layer (force=false).
                    Clash.fetchProvidersAndValid(
                        context.processingDir,
                        false,
                        "{}",
                    ) {
                        try {
                            cb?.updateStatus(it)
                        } catch (e: Exception) {
                            cb = null
                            Log.w("Report provider refresh status callback failed", e)
                        }
                    }.await()
                }

                // Tier-2 rule reconciliation is no longer needed: rules now come from the user layer
                // (RuleMapper.composeUserRulesOnto prepends them onto the fresh subscription), so
                // there is no string-merge classification to repair.

                GeoUrlSanitizer.sanitizeProfile(context.processingDir)
                // Hardening also runs inside ConfigComposer.compose above; this is a defensive
                // second pass over the whole processing dir (provider files included) and is
                // idempotent.
                YamlHardener.hardenProfile(
                    context.processingDir,
                    serviceStore.proxyHardeningMode,
                )

                withContext(NonCancellable) {
                    profileLock.withLock {
                        if (ImportedDao().exists(snapshot.uuid)) {
                            context.importedDir.resolve(snapshot.uuid.toString()).deleteRecursively()
                            context.processingDir
                                .copyRecursively(context.importedDir.resolve(snapshot.uuid.toString()))

                            movedTo?.let { url ->
                                ImportedDao().queryByUUID(snapshot.uuid)?.let {
                                    ImportedDao().update(it.copy(source = url))
                                }
                                PendingDao().queryByUUID(snapshot.uuid)?.let {
                                    PendingDao().update(it.copy(source = url))
                                }
                                ServiceStore(context).setSubscriptionMovedTo(
                                    snapshot.uuid, SubscriptionUrlMigration.hostOf(url),
                                )
                            }

                            context.sendProfileChanged(snapshot.uuid)
                        }
                    }
                }
            }
        }
    }

    suspend fun delete(context: Context, uuid: UUID) {
        withContext(NonCancellable) {
            profileLock.withLock {
                ImportedDao().remove(uuid)
                PendingDao().remove(uuid)

                val pending = context.pendingDir.resolve(uuid.toString())
                val imported = context.importedDir.resolve(uuid.toString())

                pending.deleteRecursively()
                imported.deleteRecursively()

                // Deleting the active profile left activeProfile pointing at a uuid that no
                // longer exists: the engine had "No profile selected" and Home showed no
                // profile. Hand the active slot to the first remaining profile instead, before
                // telling anyone: a screen refreshing in between would find no active profile.
                val store = ServiceStore(context)
                var next: UUID? = null
                if (store.activeProfile == uuid) {
                    next = ImportedDao().queryAllOrderedUUIDs()
                        .map { it.uuid }
                        .firstOrNull { it != uuid && ImportedDao().exists(it) }
                    store.activeProfile = next
                }

                context.sendProfileChanged(uuid)
                next?.let { context.sendProfileChanged(it) }
            }
        }
    }

    suspend fun release(context: Context, uuid: UUID): Boolean {
        return withContext(NonCancellable) {
            profileLock.withLock {
                PendingDao().remove(uuid)

                context.pendingDir.resolve(uuid.toString()).deleteRecursively()
            }
        }
    }

    suspend fun active(context: Context, uuid: UUID) {
        withContext(NonCancellable) {
            profileLock.withLock {
                if (ImportedDao().exists(uuid)) {
                    val store = ServiceStore(context)

                    store.activeProfile = uuid

                    context.sendProfileChanged(uuid)
                }
            }
        }
    }

    private fun Pending.enforceFieldValid() {
        when {
            name.isBlank() ->
                throw IllegalArgumentException("Empty name")

            source.isEmpty() && type != Profile.Type.File ->
                throw IllegalArgumentException("Invalid url")

            source.isNotEmpty() && type == Profile.Type.Url &&
                !ShareImportSupport.isAllowedUrlProfileSource(source) ->
                throw IllegalArgumentException("Unsupported url $source")

            source.isNotEmpty() && type == Profile.Type.External -> {
                val scheme = Uri.parse(source).scheme?.lowercase(Locale.getDefault())
                if (scheme != "https" && scheme != "http" && scheme != "content") {
                    throw IllegalArgumentException("Unsupported url $source")
                }
            }

            interval != 0L && TimeUnit.MILLISECONDS.toMinutes(interval) < 15 ->
                throw IllegalArgumentException("Invalid interval")
        }
    }

    private fun subscriptionFetchHeaders(context: Context, userAgentOverride: String?): String =
        SubscriptionRequestHeaders.toNativeFetchJson(
            context,
            userAgentOverride,
            modernFingerprints = ServiceStore(context).fingerprintPolicy == FingerprintPolicy.Modern,
        )
}
