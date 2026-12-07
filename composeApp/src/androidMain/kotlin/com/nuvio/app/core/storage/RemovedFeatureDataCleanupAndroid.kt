package com.nuvio.app.core.storage

import android.content.Context
import java.io.File
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Deletes, once, the Android storage of removed features: debrid, cloud library and Usenet (v1),
 * the direct media-server integration (v2), the JavaScript plugins (v3) and the crash reporting
 * setting (v4). Runs on a background
 * thread so it never delays startup.
 */
internal object RemovedFeatureDataCleanupAndroid {
    private const val FLAG_PREFERENCES = "nuvio_removed_features_cleanup"

    /** SharedPreferences files only the removed Usenet feature used; deleted whole. */
    private val usenetPreferenceFiles = listOf(
        "usenet_sources",
        "usenet_performance",
        "usenet_startup_diagnostics",
        "usenet_indexer_state",
        "usenet_unplayable_releases",
        "usenet_source_stats",
    )

    /**
     * Kept as a file: StreamBadgeSettingsStorage still reads the legacy badge rules from it, so only
     * the debrid keys are removed (see [RemovedFeatureDataCleanup.isObsoleteDebridKey]).
     */
    private const val DEBRID_PREFERENCES = "nuvio_debrid_settings"

    /** Android Keystore key that encrypted the Usenet sources. */
    private const val USENET_KEYSTORE_ALIAS = "nuvio_usenet_sources_v1"

    /** NZB cache of the Usenet engine, under cacheDir. */
    private const val USENET_NZB_CACHE_DIR = "usenet-nzb"

    /**
     * SharedPreferences file of the removed media servers: server accounts, encrypted tokens, sync
     * state and pending Plex/Silo sign-ins. Deleted whole.
     */
    private const val MEDIA_SERVER_PREFERENCES = "nuvio_servers"

    /** Android Keystore key that encrypted the media server tokens. */
    private const val MEDIA_SERVER_KEYSTORE_ALIAS = "com.nuvio.media.servers.credentials.v1"

    /**
     * SharedPreferences file only the removed plugins used: plugin state per profile and the
     * per-scraper settings. Deleted whole.
     */
    private const val PLUGIN_PREFERENCES = "nuvio_plugins"

    /** Downloaded scraper code of the removed plugins, under filesDir. */
    private const val PLUGIN_SCRAPER_CODE_DIR = "nuvio_plugin_scrapers"

    /**
     * Kept as a file: the player settings still live there, so only the auto-play plugin selection
     * is removed (see [RemovedFeatureDataCleanup.isObsoletePluginSelectionKey]).
     */
    private const val PLAYER_SETTINGS_PREFERENCES = "nuvio_player_settings"

    /** SharedPreferences file of the removed crash reporting (Sentry) toggle. Deleted whole. */
    private const val CRASH_REPORTING_PREFERENCES = "nuvio_sentry_settings"

    private val started = AtomicBoolean(false)

    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        try {
            thread(name = "removed-feature-cleanup", isDaemon = true) { run(appContext) }
        } catch (_: Throwable) {
            started.set(false)
        }
    }

    private fun run(context: Context) {
        val flags = lazy { context.getSharedPreferences(FLAG_PREFERENCES, Context.MODE_PRIVATE) }
        RemovedFeatureDataCleanup.runOnce(
            isDone = { flags.value.getBoolean(RemovedFeatureDataCleanup.DONE_FLAG_KEY, false) },
            markDone = {
                check(flags.value.edit().putBoolean(RemovedFeatureDataCleanup.DONE_FLAG_KEY, true).commit())
            },
            steps = listOf(
                RemovedFeatureDataCleanup.Step("usenet preferences") {
                    usenetPreferenceFiles.forEach { name -> check(context.deleteSharedPreferences(name)) }
                },
                RemovedFeatureDataCleanup.Step("debrid preferences") {
                    val preferences = context.getSharedPreferences(DEBRID_PREFERENCES, Context.MODE_PRIVATE)
                    val obsolete = preferences.all.keys.filter(RemovedFeatureDataCleanup::isObsoleteDebridKey)
                    if (obsolete.isNotEmpty()) {
                        val editor = preferences.edit()
                        obsolete.forEach { key -> editor.remove(key) }
                        check(editor.commit())
                    }
                },
                RemovedFeatureDataCleanup.Step("usenet keystore") {
                    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    if (store.containsAlias(USENET_KEYSTORE_ALIAS)) store.deleteEntry(USENET_KEYSTORE_ALIAS)
                },
                RemovedFeatureDataCleanup.Step("usenet nzb cache") {
                    val dir = File(context.cacheDir, USENET_NZB_CACHE_DIR)
                    if (dir.exists()) check(dir.deleteRecursively())
                },
            ),
        )
        RemovedFeatureDataCleanup.runOnce(
            isDone = { flags.value.getBoolean(RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY, false) },
            markDone = {
                check(
                    flags.value.edit()
                        .putBoolean(RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY, true)
                        .commit(),
                )
            },
            steps = listOf(
                RemovedFeatureDataCleanup.Step("media server preferences") {
                    check(context.deleteSharedPreferences(MEDIA_SERVER_PREFERENCES))
                },
                RemovedFeatureDataCleanup.Step("media server keystore") {
                    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    if (store.containsAlias(MEDIA_SERVER_KEYSTORE_ALIAS)) store.deleteEntry(MEDIA_SERVER_KEYSTORE_ALIAS)
                },
            ),
        )
        RemovedFeatureDataCleanup.runOnce(
            isDone = { flags.value.getBoolean(RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY, false) },
            markDone = {
                check(
                    flags.value.edit()
                        .putBoolean(RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY, true)
                        .commit(),
                )
            },
            steps = listOf(
                RemovedFeatureDataCleanup.Step("plugin preferences") {
                    check(context.deleteSharedPreferences(PLUGIN_PREFERENCES))
                },
                RemovedFeatureDataCleanup.Step("plugin scraper code") {
                    val dir = File(context.filesDir, PLUGIN_SCRAPER_CODE_DIR)
                    if (dir.exists()) check(dir.deleteRecursively())
                },
                RemovedFeatureDataCleanup.Step("plugin auto-play selection") {
                    val preferences = context.getSharedPreferences(PLAYER_SETTINGS_PREFERENCES, Context.MODE_PRIVATE)
                    val obsolete = preferences.all.keys.filter(RemovedFeatureDataCleanup::isObsoletePluginSelectionKey)
                    if (obsolete.isNotEmpty()) {
                        val editor = preferences.edit()
                        obsolete.forEach { key -> editor.remove(key) }
                        check(editor.commit())
                    }
                },
            ),
        )
        RemovedFeatureDataCleanup.runOnce(
            isDone = { flags.value.getBoolean(RemovedFeatureDataCleanup.CRASH_REPORTING_DONE_FLAG_KEY, false) },
            markDone = {
                check(
                    flags.value.edit()
                        .putBoolean(RemovedFeatureDataCleanup.CRASH_REPORTING_DONE_FLAG_KEY, true)
                        .commit(),
                )
            },
            steps = listOf(
                RemovedFeatureDataCleanup.Step("crash reporting preferences") {
                    check(context.deleteSharedPreferences(CRASH_REPORTING_PREFERENCES))
                },
            ),
        )
    }
}
