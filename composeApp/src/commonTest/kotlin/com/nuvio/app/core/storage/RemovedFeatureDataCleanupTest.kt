package com.nuvio.app.core.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RemovedFeatureDataCleanupTest {
    private class FakeFlag(var done: Boolean = false, val failRead: Boolean = false, val failWrite: Boolean = false) {
        fun read(): Boolean = if (failRead) error("read") else done
        fun write() {
            if (failWrite) error("write")
            done = true
        }
    }

    @Test
    fun runsStepsAndMarksDoneOnce() {
        val flag = FakeFlag()
        var runs = 0
        val steps = listOf(RemovedFeatureDataCleanup.Step("a") { runs++ })

        assertTrue(RemovedFeatureDataCleanup.runOnce(flag::read, flag::write, steps))
        assertTrue(RemovedFeatureDataCleanup.runOnce(flag::read, flag::write, steps))

        assertEquals(1, runs)
        assertTrue(flag.done)
    }

    @Test
    fun failedStepDoesNotStopOthersAndLeavesFlagUnset() {
        val flag = FakeFlag()
        val ran = mutableListOf<String>()
        val steps = listOf(
            RemovedFeatureDataCleanup.Step("a") { ran += "a"; throw IllegalStateException("secret path") },
            RemovedFeatureDataCleanup.Step("b") { ran += "b" },
        )

        assertFalse(RemovedFeatureDataCleanup.runOnce(flag::read, flag::write, steps))
        assertEquals(listOf("a", "b"), ran)
        assertFalse(flag.done)

        // Retried on the next start.
        assertFalse(RemovedFeatureDataCleanup.runOnce(flag::read, flag::write, steps))
        assertEquals(listOf("a", "b", "a", "b"), ran)
    }

    @Test
    fun flagFailuresNeverThrow() {
        var runs = 0
        val steps = listOf(RemovedFeatureDataCleanup.Step("a") { runs++ })

        val unreadable = FakeFlag(failRead = true)
        assertFalse(RemovedFeatureDataCleanup.runOnce(unreadable::read, unreadable::write, steps))
        assertEquals(0, runs)

        val unwritable = FakeFlag(failWrite = true)
        assertFalse(RemovedFeatureDataCleanup.runOnce(unwritable::read, unwritable::write, steps))
        assertEquals(1, runs)
    }

    @Test
    fun mediaServerCleanupRunsOnDevicesThatFinishedV1() {
        assertNotEquals(RemovedFeatureDataCleanup.DONE_FLAG_KEY, RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY)
        val flags = mutableMapOf(RemovedFeatureDataCleanup.DONE_FLAG_KEY to true)
        var v1Runs = 0
        var v2Runs = 0

        fun runBoth() {
            RemovedFeatureDataCleanup.runOnce(
                isDone = { flags[RemovedFeatureDataCleanup.DONE_FLAG_KEY] == true },
                markDone = { flags[RemovedFeatureDataCleanup.DONE_FLAG_KEY] = true },
                steps = listOf(RemovedFeatureDataCleanup.Step("v1") { v1Runs++ }),
            )
            RemovedFeatureDataCleanup.runOnce(
                isDone = { flags[RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY] == true },
                markDone = { flags[RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY] = true },
                steps = listOf(RemovedFeatureDataCleanup.Step("v2") { v2Runs++ }),
            )
        }

        runBoth()
        runBoth()

        assertEquals(0, v1Runs)
        assertEquals(1, v2Runs)
        assertTrue(flags[RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY] == true)
    }

    @Test
    fun matchesProfileScopedDebridKeys() {
        listOf(
            "debrid_enabled_1",
            "debrid_cloud_library_enabled_2",
            "debrid_torbox_api_key_1",
            "debrid_real_debrid_api_key_3",
            "debrid_premiumize_api_key_4",
            "debrid_pending_device_authorization_real_debrid_1",
            "debrid_stream_name_template_1",
        ).forEach { assertTrue(RemovedFeatureDataCleanup.isObsoleteDebridKey(it), it) }
    }

    @Test
    fun keepsLegacyBadgeRulesAndUnrelatedKeys() {
        listOf(
            "debrid_stream_badge_rules",
            "debrid_stream_badge_rules_1",
            "debrid_stream_badge_rules_12",
            "stream_badge_rules_1",
            "debrid_enabled",
            "mdblist_api_key_1",
            RemovedFeatureDataCleanup.DONE_FLAG_KEY,
            RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY,
        ).forEach { assertFalse(RemovedFeatureDataCleanup.isObsoleteDebridKey(it), it) }
    }

    @Test
    fun pluginCleanupHasItsOwnFlagAndRunsAfterEarlierCleanups() {
        val flagKeys = setOf(
            RemovedFeatureDataCleanup.DONE_FLAG_KEY,
            RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY,
            RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY,
        )
        assertEquals(3, flagKeys.size)
        assertEquals("removed_features_cleanup_v3_done", RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY)

        val flags = mutableMapOf(
            RemovedFeatureDataCleanup.DONE_FLAG_KEY to true,
            RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY to true,
        )
        var v3Runs = 0
        repeat(2) {
            RemovedFeatureDataCleanup.runOnce(
                isDone = { flags[RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY] == true },
                markDone = { flags[RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY] = true },
                steps = listOf(RemovedFeatureDataCleanup.Step("v3") { v3Runs++ }),
            )
        }

        assertEquals(1, v3Runs)
        assertTrue(flags[RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY] == true)
    }

    @Test
    fun crashReportingCleanupHasItsOwnFlagAndRunsAfterEarlierCleanups() {
        val flagKeys = setOf(
            RemovedFeatureDataCleanup.DONE_FLAG_KEY,
            RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY,
            RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY,
            RemovedFeatureDataCleanup.CRASH_REPORTING_DONE_FLAG_KEY,
        )
        assertEquals(4, flagKeys.size)
        assertEquals("removed_features_cleanup_v4_done", RemovedFeatureDataCleanup.CRASH_REPORTING_DONE_FLAG_KEY)

        val flags = mutableMapOf(
            RemovedFeatureDataCleanup.DONE_FLAG_KEY to true,
            RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY to true,
            RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY to true,
        )
        var v4Runs = 0
        repeat(2) {
            RemovedFeatureDataCleanup.runOnce(
                isDone = { flags[RemovedFeatureDataCleanup.CRASH_REPORTING_DONE_FLAG_KEY] == true },
                markDone = { flags[RemovedFeatureDataCleanup.CRASH_REPORTING_DONE_FLAG_KEY] = true },
                steps = listOf(RemovedFeatureDataCleanup.Step("v4") { v4Runs++ }),
            )
        }

        assertEquals(1, v4Runs)
        assertTrue(flags[RemovedFeatureDataCleanup.CRASH_REPORTING_DONE_FLAG_KEY] == true)
    }

    @Test
    fun matchesStoredPluginKeys() {
        listOf(
            "plugins_state_1",
            "plugins_state_8",
            "settings_https://example.com/manifest.json:provider",
            "settings_http://192.168.1.5:3000/manifest.json:local",
        ).forEach { assertTrue(RemovedFeatureDataCleanup.isObsoletePluginKey(it), it) }
        listOf(
            "stream_auto_play_selected_plugins_1",
            "stream_auto_play_selected_plugins_12",
        ).forEach { assertTrue(RemovedFeatureDataCleanup.isObsoletePluginSelectionKey(it), it) }
    }

    @Test
    fun keepsKeysOfRemainingFeatures() {
        listOf(
            "plugins_state",
            "plugins_state_1_backup",
            "settings_json",
            "catalog_settings_payload_1",
            "trakt_settings_payload_1",
            "installed_manifest_urls_1",
            "stream_auto_play_selected_addons_1",
            "stream_auto_play_source_1",
            RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY,
        ).forEach { key ->
            assertFalse(RemovedFeatureDataCleanup.isObsoletePluginKey(key), key)
            assertFalse(RemovedFeatureDataCleanup.isObsoletePluginSelectionKey(key), key)
        }
    }
}
