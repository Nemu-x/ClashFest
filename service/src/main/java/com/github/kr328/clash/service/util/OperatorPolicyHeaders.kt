package com.github.kr328.clash.service.util

import android.content.Context
import com.github.kr328.clash.common.util.SubscriptionMetadataFetcher
import com.github.kr328.clash.service.store.ServiceStore
import java.util.UUID

/**
 * Operator policy headers that travel per subscription: `X-Network-Stack` (TUN stack lock),
 * `share-links` (share-link lock), `X-Bypass-Preset` (bypass preset recommendation) and
 * `X-Desync` (desync on top of the subscription, see [DesyncOverlayPolicy]) and
 * `X-Update-On-Connect` (refetch on every connect, see [ProfileReceiver.updateOnConnect]) and
 * `X-Auto-Connect` (auto-connect default, see [AutoConnectPolicy]) and
 * `X-Subscription-Fallback-Url` (spare address, see [SubscriptionUrlMigration]).
 *
 * They used to be stored only by the UI's metadata sync, which is throttled to once per ~6 hours
 * and only ever *set* a value: a changed header took hours to land, and a header the operator
 * stopped sending kept its old lock forever. They are now applied from the `fetch-headers.json`
 * snapshot on every successful import/update. The snapshot only exists for a fetch that
 * completed, so a header missing from it really means the operator withdrew it, and the stored
 * value is cleared.
 */
object OperatorPolicyHeaders {
    data class Policy(
        val networkStack: String?,
        val shareLinksLocked: Boolean,
        val bypassPreset: String?,
        val desync: String?,
        val updateOnConnect: Boolean,
        val autoConnect: String?,
        val fallbackUrl: String?,
    )

    fun policyOf(headers: FetchHeadersFile): Policy {
        val meta = SubscriptionMetadataFetcher.parseHeaders { key -> headers.get(key) }
        return Policy(
            networkStack = meta.networkStack,
            shareLinksLocked = meta.shareLinksDisable == true,
            bypassPreset = meta.bypassPreset?.takeUnless { it == "none" },
            desync = meta.desyncPolicy,
            updateOnConnect = meta.updateOnConnect == true,
            autoConnect = meta.autoConnect,
            fallbackUrl = SubscriptionUrlMigration.parse(headers.get(SubscriptionUrlMigration.HEADER_FALLBACK)),
        )
    }

    fun applyFromSnapshot(context: Context, uuid: UUID, headers: FetchHeadersFile) {
        val policy = policyOf(headers)
        val store = ServiceStore(context)
        store.setSubscriptionNetworkStackFor(uuid, policy.networkStack)
        store.setSubscriptionShareLinksLockedFor(uuid, policy.shareLinksLocked)
        store.setSubscriptionBypassPresetFor(uuid, policy.bypassPreset)
        store.setSubscriptionDesyncPolicyFor(uuid, policy.desync)
        store.setSubscriptionUpdateOnConnectFor(uuid, policy.updateOnConnect)
        store.setSubscriptionAutoConnectFor(uuid, policy.autoConnect)
        store.setSubscriptionFallbackUrlFor(uuid, policy.fallbackUrl)
    }
}
