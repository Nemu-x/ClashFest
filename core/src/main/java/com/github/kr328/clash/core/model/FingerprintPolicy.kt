package com.github.kr328.clash.core.model

/**
 * What the generic `client-fingerprint` names (`chrome`, `firefox`) mean (core patch 0045).
 * Versioned names mean the same under both. The integer is the value the bridge passes to the core.
 */
enum class FingerprintPolicy(val native: Int) {
    /** The newest browser hello the core was checked with. */
    Modern(1),

    /** mihomo's own, older meaning. */
    Compatibility(0),
}
