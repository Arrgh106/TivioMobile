package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutomaticUpdateCheckGateTest {
    @Test
    fun runsOnlyWhenEverythingAllowsIt() {
        assertTrue(gate())
    }

    @Test
    fun userSettingOffBlocksAutomaticCheck() {
        assertFalse(gate(autoCheckEnabled = false))
    }

    @Test
    fun buildsWithoutUpdaterNeverCheckAutomatically() {
        assertFalse(gate(updaterEnabled = false))
        assertFalse(gate(platformSupported = false))
    }

    @Test
    fun debugBuildsNeverCheckAutomatically() {
        assertFalse(gate(debugBuild = true))
    }

    private fun gate(
        updaterEnabled: Boolean = true,
        platformSupported: Boolean = true,
        debugBuild: Boolean = false,
        autoCheckEnabled: Boolean = true,
    ) = shouldRunAutomaticUpdateCheck(
        updaterEnabled = updaterEnabled,
        platformSupported = platformSupported,
        debugBuild = debugBuild,
        autoCheckEnabled = autoCheckEnabled,
    )
}
