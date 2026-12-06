package com.nuvio.app.core.storage

import co.touchlab.kermit.Logger

/**
 * One-time removal of what the removed debrid, cloud library and Usenet features left on the
 * device (API keys, Usenet credentials, caches). The platforms supply the storage operations;
 * this object holds the shared guard and key rules.
 */
internal object RemovedFeatureDataCleanup {
    /** Set once every step succeeded; a failed run is retried on the next start. */
    const val DONE_FLAG_KEY = "removed_features_cleanup_v1_done"

    /**
     * Still read by the stream-badge migration (StreamBadgeSettingsStorage
     * .loadLegacyDebridStreamBadgeRules), which only runs for the active profile: never deleted here.
     */
    private const val LEGACY_BADGE_RULES_KEY = "debrid_stream_badge_rules"

    /** Debrid settings were always profile scoped: `debrid_<name>_<profileId>`. */
    private val debridKeyPattern = Regex("^debrid_[a-z0-9_]+_-?\\d+$")

    private val log = Logger.withTag("RemovedFeatureCleanup")

    class Step(val label: String, val action: () -> Unit)

    fun isLegacyBadgeRulesKey(key: String): Boolean =
        key == LEGACY_BADGE_RULES_KEY || key.startsWith("${LEGACY_BADGE_RULES_KEY}_")

    /** True for a key the removed debrid settings stored, except the legacy stream-badge rules. */
    fun isObsoleteDebridKey(key: String): Boolean =
        debridKeyPattern.matches(key) && !isLegacyBadgeRulesKey(key)

    /**
     * Runs every step unless [isDone] says the cleanup already finished. Each step runs even when an
     * earlier one failed; [markDone] is called only when all succeeded. Never throws: failures are
     * logged by step label and exception type only (messages may hold paths or values).
     *
     * @return true when the cleanup is (now) complete.
     */
    fun runOnce(isDone: () -> Boolean, markDone: () -> Unit, steps: List<Step>): Boolean {
        val done = try {
            isDone()
        } catch (error: Throwable) {
            logFailure("read flag", error)
            return false
        }
        if (done) return true

        var allSucceeded = true
        steps.forEach { step ->
            try {
                step.action()
            } catch (error: Throwable) {
                allSucceeded = false
                logFailure(step.label, error)
            }
        }
        if (!allSucceeded) return false

        return try {
            markDone()
            true
        } catch (error: Throwable) {
            logFailure("write flag", error)
            false
        }
    }

    private fun logFailure(label: String, error: Throwable) {
        try {
            log.w { "Cleanup step '$label' failed: ${error::class.simpleName ?: "Throwable"}" }
        } catch (_: Throwable) {
            // Logging must never break startup.
        }
    }
}
