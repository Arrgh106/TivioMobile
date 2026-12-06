package com.nuvio.app.core.storage

import platform.Foundation.NSUserDefaults

/**
 * Deletes, once, the iOS storage of the removed debrid feature: its profile-scoped
 * NSUserDefaults keys (API keys included). Usenet and the cloud library stored nothing on iOS.
 * The legacy debrid stream-badge rules stay for StreamBadgeSettingsRepository's migration.
 */
internal object RemovedFeatureDataCleanupIos {
    private var started = false

    /** Call on the main thread. */
    fun start() {
        if (started) return
        started = true
        val defaults = NSUserDefaults.standardUserDefaults
        RemovedFeatureDataCleanup.runOnce(
            isDone = { defaults.boolForKey(RemovedFeatureDataCleanup.DONE_FLAG_KEY) },
            markDone = { defaults.setBool(true, forKey = RemovedFeatureDataCleanup.DONE_FLAG_KEY) },
            steps = listOf(
                RemovedFeatureDataCleanup.Step("debrid defaults") {
                    defaults.dictionaryRepresentation().keys
                        .mapNotNull { it as? String }
                        .filter(RemovedFeatureDataCleanup::isObsoleteDebridKey)
                        .forEach(defaults::removeObjectForKey)
                },
            ),
        )
    }
}
