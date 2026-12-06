package com.nuvio.app.features.collection

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

actual object CollectionStorage {
    private const val payloadKey = "collections_payload"
    private const val syncMetaKey = "collections_sync_meta"

    actual fun loadPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey))

    actual fun savePayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(payloadKey))
    }

    actual fun loadSyncMeta(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(syncMetaKey))

    actual fun saveSyncMeta(meta: String) {
        NSUserDefaults.standardUserDefaults.setObject(meta, forKey = ProfileScopedKey.of(syncMetaKey))
    }
}
