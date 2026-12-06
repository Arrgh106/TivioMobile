package com.nuvio.app.features.collection

internal expect object CollectionStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)

    /** Sync bookkeeping stored next to the payload (see [CollectionSyncMeta]); null if none. */
    fun loadSyncMeta(): String?
    fun saveSyncMeta(meta: String)
}
