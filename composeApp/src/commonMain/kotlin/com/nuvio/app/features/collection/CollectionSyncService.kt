package com.nuvio.app.features.collection

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object CollectionSyncService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("CollectionSyncService")
    private const val PUSH_DEBOUNCE_MS = 1500L

    @Volatile
    var isSyncingFromRemote: Boolean = false

    private var pushJob: Job? = null
    private var observeJob: Job? = null

    /** One push at a time (debounced edits, explicit triggers and retries share the server). */
    private val pushMutex = Mutex()
    private val retryLock = SynchronizedObject()
    private var retryJob: Job? = null
    private var retryAttempt = 0

    fun startObserving() {
        if (observeJob?.isActive == true) return
        observeLocalChangesAndPush()
    }

    suspend fun pullFromServer(profileId: Int) {
        if (ProfileRepository.activeProfileId != profileId) return
        runCatching {
            val params = buildJsonObject {
                put("p_profile_id", profileId)
            }
            val result = SupabaseProvider.client.postgrest.rpc("sync_pull_collections", params)
            if (ProfileRepository.activeProfileId != profileId) return@runCatching
            val blobs = result.decodeList<SupabaseCollectionBlob>()
            val blob = blobs.firstOrNull()

            if (blob == null) {
                log.i { "pullFromServer — no remote collections found" }
                // Changes stored before a restart still have to reach the server.
                if (CollectionRepository.hasUnpushedLocalChanges) triggerPush()
                return
            }

            val remoteCollectionsJson = when (val remote = blob.collectionsJson) {
                JsonNull -> JsonArray(emptyList())
                is JsonArray -> remote
                else -> {
                    log.w { "pullFromServer — remote collections JSON is not an array" }
                    return
                }
            }
            if (ProfileRepository.activeProfileId != profileId) return@runCatching

            // Compares JSON values (not re-serialized text) and keeps the server's Tivio block
            // verbatim. Unpushed local user changes are merged, never discarded.
            isSyncingFromRemote = true
            val applyResult = try {
                CollectionRepository.applyRemoteSnapshot(remoteCollectionsJson)
            } finally {
                isSyncingFromRemote = false
            }
            when (applyResult) {
                CollectionRemoteApplyResult.Unchanged ->
                    log.d { "pullFromServer — remote matches local, no update needed" }
                CollectionRemoteApplyResult.Applied ->
                    log.i { "pullFromServer — applied ${remoteCollectionsJson.size} collections from remote" }
                CollectionRemoteApplyResult.MergedNeedsPush ->
                    log.i { "pullFromServer — merged remote with unpushed local changes; push pending" }
                CollectionRemoteApplyResult.MergedInSync ->
                    log.i { "pullFromServer — merged remote with local changes; already in sync" }
                CollectionRemoteApplyResult.Rejected ->
                    log.w { "pullFromServer — failed to parse remote collections JSON" }
            }
        }.onFailure { e ->
            isSyncingFromRemote = false
            if (e is CancellationException) throw e
            log.e(e) { "pullFromServer — FAILED" }
        }
    }

    fun triggerPush() {
        pushJob?.cancel()
        pushJob = scope.launch {
            val profileId = ProfileRepository.activeProfileId
            delay(500)
            if (ProfileRepository.activeProfileId != profileId) return@launch
            if (isSyncingFromRemote) {
                schedulePushRetry(profileId, afterFailure = false)
                return@launch
            }
            if (!canPush()) return@launch
            pushAndRetryOnFailure(profileId)
        }
    }

    private fun canPush(): Boolean {
        val authState = AuthRepository.state.value
        return authState is AuthState.Authenticated && !authState.isAnonymous
    }

    private suspend fun pushAndRetryOnFailure(profileId: Int) {
        if (pushToRemote(profileId)) {
            val self = currentCoroutineContext()[Job]
            synchronized(retryLock) {
                retryAttempt = 0
                // Never cancel the coroutine we are running in (a retry that just succeeded).
                if (retryJob !== self) retryJob?.cancel()
                retryJob = null
            }
        } else {
            schedulePushRetry(profileId, afterFailure = true)
        }
    }

    /**
     * Retries a push that failed (or had to wait for a running pull) with exponential backoff:
     * 5 s, 10 s, 20 s, … capped at 5 min, at most [PUSH_RETRY_MAX_ATTEMPTS] times in a row. The
     * unpushed state is stored, so anything still pending after that goes out with the next
     * edit, pull or app start.
     */
    private fun schedulePushRetry(profileId: Int, afterFailure: Boolean): Unit = synchronized(retryLock) {
        if (afterFailure) {
            if (retryAttempt >= PUSH_RETRY_MAX_ATTEMPTS) {
                log.w { "pushToRemote — giving up after $retryAttempt retries; kept as unpushed" }
                retryAttempt = 0
                return@synchronized
            }
            retryAttempt++
        }
        val delayMs = if (afterFailure) pushRetryDelayMs(retryAttempt) else PUSH_DEBOUNCE_MS
        // A newer schedule replaces a pending one. The caller may be the pending retry itself;
        // it is at its very end, so cancelling it is harmless.
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(delayMs)
            if (ProfileRepository.activeProfileId != profileId) return@launch
            if (!CollectionRepository.hasUnpushedLocalChanges) {
                synchronized(retryLock) { retryAttempt = 0 }
                return@launch
            }
            if (isSyncingFromRemote) {
                schedulePushRetry(profileId, afterFailure = false)
                return@launch
            }
            if (!canPush()) return@launch
            pushAndRetryOnFailure(profileId)
        }
    }

    /** Returns false when the push failed and should be retried. */
    private suspend fun pushToRemote(profileId: Int): Boolean = pushMutex.withLock {
        pushToRemoteLocked(profileId)
    }

    private suspend fun pushToRemoteLocked(profileId: Int): Boolean {
        return runCatching {
            if (ProfileRepository.activeProfileId != profileId) return@runCatching
            val snapshot = CollectionRepository.snapshotForPush()
            if (ProfileRepository.activeProfileId != profileId) return@runCatching
            if (CollectionRepository.isAlreadyOnServer(snapshot)) {
                // Nothing the server does not already have (e.g. a change that was undone).
                CollectionRepository.onPushSucceeded(snapshot)
                log.d { "pushToRemote — skipped, server already up to date" }
                return@runCatching
            }

            val params = buildJsonObject {
                put("p_profile_id", profileId)
                // Tivio entries inside the snapshot are the exact JSON objects received.
                put("p_collections_json", snapshot.json)
                putSyncOriginClientId()
            }
            SupabaseProvider.client.postgrest.rpc("sync_push_collections", params)
            if (ProfileRepository.activeProfileId == profileId) {
                CollectionRepository.onPushSucceeded(snapshot)
            }
            log.d { "pushToRemote — success" }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            log.e(e) { "pushToRemote — FAILED" }
        }.isSuccess
    }

    @OptIn(FlowPreview::class)
    private fun observeLocalChangesAndPush() {
        observeJob = scope.launch {
            CollectionRepository.localChangeEvents
                .debounce(PUSH_DEBOUNCE_MS)
                .collect {
                    val profileId = ProfileRepository.activeProfileId
                    if (isSyncingFromRemote) {
                        // Do not drop the edit: try again once the pull is done.
                        schedulePushRetry(profileId, afterFailure = false)
                        return@collect
                    }
                    if (!canPush()) return@collect
                    pushAndRetryOnFailure(profileId)
                }
        }
    }
}

private const val PUSH_RETRY_MAX_ATTEMPTS = 8
private const val PUSH_RETRY_BASE_MS = 5_000L
private const val PUSH_RETRY_MAX_MS = 5 * 60_000L

/** Backoff before push retry number [attempt] (1-based): 5 s doubling, capped at 5 min. */
internal fun pushRetryDelayMs(attempt: Int): Long {
    val exponent = (attempt - 1).coerceIn(0, 16)
    return (PUSH_RETRY_BASE_MS shl exponent).coerceAtMost(PUSH_RETRY_MAX_MS)
}
