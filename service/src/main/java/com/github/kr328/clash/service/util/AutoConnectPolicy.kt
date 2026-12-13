package com.github.kr328.clash.service.util

import com.github.kr328.clash.service.store.ServiceStore
import java.util.UUID

/**
 * Auto-connect: when the device starts ([BOOT]) and when the app opens ([OPEN]).
 *
 * The user's switch wins once touched. Until then the active subscription's `X-Auto-Connect`
 * header sets the default, so an operator can turn it on for a TV install without walking every
 * user through Settings. Neither: off.
 */
object AutoConnectPolicy {
    const val BOOT = "boot"
    const val OPEN = "open"

    fun onBoot(store: ServiceStore): Boolean = effective(store.autoConnectOnBootChoice, BOOT, store)

    /**
     * [profile] is the subscription Connect would start: the active one, or the only one when
     * none was picked yet (Connect activates it then), so a fresh install connects too.
     */
    fun onOpen(store: ServiceStore, profile: UUID? = store.activeProfile): Boolean =
        effective(store.autoConnectOnOpenChoice, OPEN, store, profile)

    /** Whether [profile]'s operator asks for [mode] ([BOOT] or [OPEN]). */
    fun operatorDefault(store: ServiceStore, mode: String, profile: UUID? = store.activeProfile): Boolean {
        val value = profile?.let { store.subscriptionAutoConnectFor(it) } ?: return false
        return value.split(',').any { it.trim() == mode }
    }

    internal fun effective(
        choice: String,
        mode: String,
        store: ServiceStore,
        profile: UUID? = store.activeProfile,
    ): Boolean = when (choice) {
        "true" -> true
        "false" -> false
        else -> operatorDefault(store, mode, profile)
    }
}
