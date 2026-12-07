package com.nuvio.app.core.storage

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ptr
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUserDefaults
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword

/**
 * Deletes, once, the iOS storage of removed features.
 *
 * - v1: the removed debrid feature's profile-scoped NSUserDefaults keys (API keys included).
 *   Usenet and the cloud library stored nothing on iOS. The legacy debrid stream-badge rules stay
 *   for StreamBadgeSettingsRepository's migration.
 * - v2: the keychain items of the removed media-server integration (server accounts, tokens and
 *   pending Plex/Silo sign-ins), all stored under one keychain service. It stored nothing in
 *   NSUserDefaults.
 * - v3: the removed JavaScript plugins: plugin state and per-scraper settings in NSUserDefaults,
 *   the auto-play plugin selection of the player settings and the downloaded scraper code under
 *   Application Support.
 * - v4: the removed crash reporting (Sentry) toggle in NSUserDefaults.
 */
internal object RemovedFeatureDataCleanupIos {
    /** Keychain service (kSecAttrService) every media server item was stored under. */
    private const val MEDIA_SERVER_KEYCHAIN_SERVICE = "com.nuvio.media.servers"

    /** Directory of the downloaded scraper code, under Library/Application Support. */
    private const val PLUGIN_SCRAPER_CODE_DIR = "nuvio_plugin_scrapers"

    /** NSUserDefaults key of the removed crash reporting (Sentry) toggle. */
    private const val CRASH_REPORTING_ENABLED_KEY = "sentry_enabled"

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
        RemovedFeatureDataCleanup.runOnce(
            isDone = { defaults.boolForKey(RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY) },
            markDone = { defaults.setBool(true, forKey = RemovedFeatureDataCleanup.MEDIA_SERVERS_DONE_FLAG_KEY) },
            steps = listOf(
                RemovedFeatureDataCleanup.Step("media server keychain") { deleteMediaServerKeychainItems() },
            ),
        )
        RemovedFeatureDataCleanup.runOnce(
            isDone = { defaults.boolForKey(RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY) },
            markDone = { defaults.setBool(true, forKey = RemovedFeatureDataCleanup.PLUGINS_DONE_FLAG_KEY) },
            steps = listOf(
                RemovedFeatureDataCleanup.Step("plugin defaults") {
                    defaults.dictionaryRepresentation().keys
                        .mapNotNull { it as? String }
                        .filter { key ->
                            RemovedFeatureDataCleanup.isObsoletePluginKey(key) ||
                                RemovedFeatureDataCleanup.isObsoletePluginSelectionKey(key)
                        }
                        .forEach(defaults::removeObjectForKey)
                },
                RemovedFeatureDataCleanup.Step("plugin scraper code") { deletePluginScraperCode() },
            ),
        )
        RemovedFeatureDataCleanup.runOnce(
            isDone = { defaults.boolForKey(RemovedFeatureDataCleanup.CRASH_REPORTING_DONE_FLAG_KEY) },
            markDone = { defaults.setBool(true, forKey = RemovedFeatureDataCleanup.CRASH_REPORTING_DONE_FLAG_KEY) },
            steps = listOf(
                RemovedFeatureDataCleanup.Step("crash reporting defaults") {
                    defaults.removeObjectForKey(CRASH_REPORTING_ENABLED_KEY)
                },
            ),
        )
    }

    /** Deletes the downloaded scraper code; a missing directory counts as done. */
    @OptIn(ExperimentalForeignApi::class)
    private fun deletePluginScraperCode() {
        val manager = NSFileManager.defaultManager
        val path = "${NSHomeDirectory()}/Library/Application Support/$PLUGIN_SCRAPER_CODE_DIR"
        if (!manager.fileExistsAtPath(path)) return
        check(manager.removeItemAtPath(path, null)) { "Unable to delete scraper code" }
    }

    /** Deletes every generic-password item of the media server service; none left counts as done. */
    @OptIn(ExperimentalForeignApi::class)
    private fun deleteMediaServerKeychainItems() {
        val service = CFStringCreateWithCString(null, MEDIA_SERVER_KEYCHAIN_SERVICE, kCFStringEncodingUTF8)
            ?: error("Unable to encode keychain service")
        val query = CFDictionaryCreateMutable(
            null,
            0L,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        if (query == null) {
            CFRelease(service)
            error("Unable to create keychain query")
        }
        try {
            CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(query, kSecAttrService, service)
            val status = SecItemDelete(query)
            check(status == errSecSuccess || status == errSecItemNotFound) { "Keychain delete failed (OSStatus $status)" }
        } finally {
            CFRelease(query)
            CFRelease(service)
        }
    }
}
