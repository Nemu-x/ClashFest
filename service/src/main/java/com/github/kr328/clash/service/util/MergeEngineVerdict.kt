package com.github.kr328.clash.service.util

/**
 * Classifies the engine's verdict on a merged subscription config, so we can tell
 * "our merge broke a valid subscription" apart from "the fetched subscription was
 * already broken". Pure + unit-testable; the native validation happens in
 * ProfileProcessor.
 */
enum class MergeEngineVerdict {
    /** Merged config is engine-valid, or only lacks a geodata database that could not be downloaded. */
    Ok,

    /** Fetched config was valid, but the merge produced an invalid config — our bug. */
    MergeIntroduced,

    /** Fetched config was already invalid; the merge is not at fault. */
    PreexistingBroken;

    /**
     * The runtime engine gate (§config-engine-gate): whether the merged/composed config may be
     * handed to the engine. We NEVER apply a config the engine rejects — when our overlay broke an
     * otherwise-valid subscription ([MergeIntroduced]) the caller falls back to the clean fetched
     * subscription so the update still succeeds. [PreexistingBroken] is likewise not applied as
     * "merged" (the fetched body is used as-is; the breakage is the subscription's own).
     */
    fun appliesMergedConfig(): Boolean = this == Ok

    companion object {
        /**
         * @param fetchedError engine error for the freshly fetched config, or null if valid
         * @param mergedError  engine error for the merged config, or null if valid
         */
        fun classify(fetchedError: String?, mergedError: String?): MergeEngineVerdict = when {
            mergedError == null -> Ok
            fetchedError == null -> MergeIntroduced
            else -> PreexistingBroken
        }

        /**
         * Runs the gate: validates [composed] (and [fetched] only when that fails) with
         * [validate], an engine call returning the error or null, and picks the config to write.
         */
        fun gate(fetched: String, composed: String, validate: (String) -> String?): Gate {
            val composedError = validate(composed)
            // Without a database for its rules the config is still fine. Dropping the user's layer over
            // that would change the routing silently; the load reports it instead.
            val verdict = when {
                composedError == null || GeoDataErrors.isUnavailable(composedError) -> Ok
                else -> classify(validate(fetched), composedError)
            }
            return Gate(verdict, if (verdict.appliesMergedConfig()) composed else fetched, composedError)
        }
    }

    /** Outcome of [gate]: the config to write, and the engine's error for the composed one. */
    data class Gate(val verdict: MergeEngineVerdict, val config: String, val composedError: String?)
}
