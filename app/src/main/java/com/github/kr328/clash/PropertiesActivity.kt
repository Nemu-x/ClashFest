package com.github.kr328.clash

import android.os.Bundle
import androidx.activity.addCallback
import com.github.kr328.clash.common.util.ShareImportSupport
import com.github.kr328.clash.common.util.SubscriptionOverrides
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.common.util.setUUID
import com.github.kr328.clash.common.util.uuid
import com.github.kr328.clash.design.PropertiesDesign
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.design.util.showExceptionToast
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import com.github.kr328.clash.design.R
import java.util.concurrent.TimeUnit

class PropertiesActivity : BaseActivity<PropertiesDesign>() {
    private var canceled: Boolean = false
    private lateinit var original: Profile
    private var originalUserAgentOverride: String? = null
    private var userAgentOverride: String? = null
    private var originalStrictUserAgent: Boolean = false
    private var strictUserAgent: Boolean = false

    override suspend fun main() {
        setResult(RESULT_CANCELED)

        val uuid = intent.uuid ?: return finish()
        val design = PropertiesDesign(this)

        original = withProfile { queryByUUID(uuid) } ?: return finish()
        originalUserAgentOverride = SubscriptionOverrides.getUserAgent(this, uuid)
        originalStrictUserAgent = SubscriptionOverrides.isStrictUserAgent(this, uuid)
        userAgentOverride = originalUserAgentOverride
        strictUserAgent = originalStrictUserAgent

        design.profile = original
        design.userAgentOverride = originalUserAgentOverride.orEmpty()
        design.setOnUserAgentChanged { userAgentOverride = it.takeIf(String::isNotBlank) }
        design.strictUserAgent = originalStrictUserAgent
        design.setOnStrictUserAgentChanged { strictUserAgent = it }
        design.subscriptionSourceLocked = ServiceStore(this).subscriptionShareLinksLockedFor(original.uuid)
        // Persisted immediately rather than on save: it only affects the next download, and losing
        // it because the user backed out of an unrelated edit would be surprising.
        design.updateViaProxy = ServiceStore(this).subscriptionUpdateViaProxy(original.uuid)
        design.setOnUpdateViaProxyChanged {
            ServiceStore(this).setSubscriptionUpdateViaProxy(original.uuid, it)
        }

        setContentDesign(design)

        design.focusSubscriptionUrlIfEmpty()

        defer {
            canceled = true

            withProfile { release(uuid) }
        }

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ActivityStop -> {
                            val profile = design.profile

                            if (!canceled && profile != original) {
                                withProfile {
                                    patch(profile.uuid, profile.name, profile.source, profile.interval, profile.ageSecretKey)
                                }
                            }
                            if (!canceled && userAgentOverride != originalUserAgentOverride) {
                                SubscriptionOverrides.setUserAgent(
                                    this@PropertiesActivity,
                                    profile.uuid,
                                    userAgentOverride,
                                )
                                originalUserAgentOverride = userAgentOverride
                            }
                            if (!canceled && strictUserAgent != originalStrictUserAgent) {
                                SubscriptionOverrides.setStrictUserAgent(
                                    this@PropertiesActivity,
                                    profile.uuid,
                                    strictUserAgent,
                                )
                                originalStrictUserAgent = strictUserAgent
                            }
                        }
                        Event.ServiceRecreated -> {
                            finish()
                        }
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    when (it) {
                        PropertiesDesign.Request.BrowseFiles -> {
                            startActivity(FilesActivity::class.intent.setUUID(uuid))
                        }
                        PropertiesDesign.Request.BrowseProxyProviders -> {
                            if (original.imported) {
                                startActivity(ProxyProvidersEditorActivity::class.intent.setUUID(uuid))
                            }
                        }
                        PropertiesDesign.Request.Commit -> {
                            design.verifyAndCommit()
                        }
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A callback, not an onBackPressed() override: with targetSdk 36 (predictive back) the
        // system no longer calls onBackPressed(), and the "exit without saving?" prompt would be
        // skipped — unsaved edits silently lost.
        onBackPressedDispatcher.addCallback(this) {
            design?.apply {
                launch {
                    if (!progressing) {
                        // A config.yaml edited through Browse files lives in the pending copy, which
                        // release() deletes: it must get the same "exit without save?" prompt as
                        // changed metadata.
                        val configEdited = runCatching {
                            withProfile { hasPendingConfigEdits(original.uuid) }
                        }.getOrDefault(false)
                        if ((original == profile && !configEdited) || requestExitWithoutSaving())
                            finish()
                    }
                }
            } ?: finish()
        }
    }

    private suspend fun PropertiesDesign.verifyAndCommit() {
        if (ServiceStore(this@PropertiesActivity).subscriptionShareLinksLockedFor(original.uuid) &&
            profile.source.trim() != original.source.trim()
        ) {
            showToast(R.string.subscription_source_locked, ToastDuration.Long)
            profile = original
            return
        }
        if (profile.name.isBlank()) {
            showToast(R.string.empty_name, ToastDuration.Long)
            return
        }
        if (profile.type != Profile.Type.File && profile.source.isBlank()) {
            showToast(R.string.invalid_url, ToastDuration.Long)
            return
        }
        if (profile.type == Profile.Type.Url) {
            val s = profile.source.trim()
            if (!ShareImportSupport.isAllowedUrlProfileSource(s)) {
                showToast(R.string.accept_http_content, ToastDuration.Long)
                return
            }
        }
        val minutes = TimeUnit.MILLISECONDS.toMinutes(profile.interval)
        if (profile.type != Profile.Type.File && minutes in 1..14) {
            showToast(R.string.at_least_15_minutes, ToastDuration.Long)
            return
        }
        try {
            withProcessing(cancelGeoDownload = { launch { withClash { cancelGeoDownload() } } }) { updateStatus ->
                withProfile {
                    patch(profile.uuid, profile.name, profile.source, profile.interval, profile.ageSecretKey)
                    SubscriptionOverrides.setUserAgent(
                        this@PropertiesActivity,
                        profile.uuid,
                        userAgentOverride,
                    )
                    SubscriptionOverrides.setStrictUserAgent(
                        this@PropertiesActivity,
                        profile.uuid,
                        strictUserAgent,
                    )
                    originalUserAgentOverride = userAgentOverride
                    originalStrictUserAgent = strictUserAgent

                    coroutineScope {
                        commit(profile.uuid) {
                            launch {
                                updateStatus(it)
                            }
                        }
                    }
                }
            }

            setResult(RESULT_OK)

            finish()
        } catch (e: Exception) {
            showExceptionToast(e)
        }
    }
}