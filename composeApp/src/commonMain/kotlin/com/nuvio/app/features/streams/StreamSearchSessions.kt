package com.nuvio.app.features.streams

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.fetchAddonResponseText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One source search: the same title, episode and source setup for the same profile. */
internal data class StreamSearchKey(
    val profileId: Int,
    val type: String,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
    val sourceConfiguration: String,
)

/** The addons one search queries. */
internal class StreamSearchTargets(
    val type: String,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
    val streamAddons: List<InstalledStreamAddonTarget>,
) {
    /** Changes whenever the queried sources change, so a search for an older setup is not reused. */
    val sourceConfiguration: String
        get() = streamAddons.joinToString("|") { "addon:${it.addonId}" }
}

/**
 * Keeps source searches alive independently of the screens that show them, so the stream screen,
 * the player's sources panel and the next-episode search share one search per title and episode.
 * A search in progress is joined, and a finished one is reused for a short time. Results are
 * memory-only because addon links may expire.
 */
internal object StreamSearchSessions {
    private const val COMPLETED_TTL_MS = 15 * 60 * 1_000L
    private const val MAX_SESSIONS = 12

    private val log = Logger.withTag("StreamSearchSessions")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val sessions = LinkedHashMap<StreamSearchKey, Session>()

    private data class Progress(
        val completions: List<AddonStreamGroup> = emptyList(),
        val isComplete: Boolean = false,
    )

    private class Session {
        val progress = MutableStateFlow(Progress())
        var job: Job? = null
        var completedAtMs: Long? = null
        var invalidated = false
    }

    /**
     * Emits every result of the search for [targets], first the ones that already arrived and
     * then new ones, and completes when the search ends. A new search starts only when none is
     * held for the same request or [forceRefresh] is set.
     */
    fun search(
        profileId: Int,
        targets: StreamSearchTargets,
        forceRefresh: Boolean,
    ): Flow<AddonStreamGroup> = flow {
        val key = StreamSearchKey(
            profileId = profileId,
            type = targets.type,
            videoId = targets.videoId,
            season = targets.season,
            episode = targets.episode,
            sourceConfiguration = targets.sourceConfiguration,
        )
        val session = acquire(key, targets, forceRefresh)
        var emitted = 0
        emitAll(
            session.progress.transformWhile { progress ->
                while (emitted < progress.completions.size) {
                    emit(progress.completions[emitted])
                    emitted++
                }
                !progress.isComplete
            },
        )
    }

    /** Drops every held search, for example after the source setup or the profile changed. */
    suspend fun clear() = mutex.withLock {
        sessions.values.forEach { it.cancel() }
        sessions.clear()
    }

    private suspend fun acquire(key: StreamSearchKey, targets: StreamSearchTargets, forceRefresh: Boolean): Session {
        var created: Session? = null
        val selected = mutex.withLock {
            removeExpiredLocked()
            removeObsoleteLocked(key)
            if (forceRefresh) {
                sessions.remove(key)?.cancel()
            } else {
                sessions[key]?.let { existing ->
                    log.d { "Joining source search for ${key.type} ${key.videoId}" }
                    return@withLock existing
                }
            }
            Session().also { session ->
                session.job = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        coroutineScope {
                            launchStreamSearchTasks(targets, forceRefresh) { completion ->
                                session.progress.update { it.copy(completions = it.completions + completion) }
                            }
                        }
                    } finally {
                        complete(key, session)
                    }
                }
                sessions[key] = session
                trimLocked()
                created = session
            }
        }
        withContext(NonCancellable) { created?.job?.start() }
        return selected
    }

    private suspend fun complete(key: StreamSearchKey, session: Session) {
        session.progress.update { it.copy(isComplete = true) }
        if (session.invalidated) return
        mutex.withLock {
            if (sessions[key] !== session) return@withLock
            val hasResults = session.progress.value.completions.any { group -> group.streams.isNotEmpty() }
            if (hasResults) session.completedAtMs = epochMs() else sessions.remove(key)
        }
    }

    private fun removeExpiredLocked() {
        val now = epochMs()
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val session = iterator.next().value
            val completedAt = session.completedAtMs ?: continue
            if (now - completedAt >= COMPLETED_TTL_MS) {
                iterator.remove()
                session.cancel()
            }
        }
    }

    /** Another profile's searches, and searches for the same episode with an older source setup, are dropped. */
    private fun removeObsoleteLocked(requested: StreamSearchKey) {
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val (existing, session) = iterator.next()
            val otherProfile = existing.profileId != requested.profileId
            val sameEpisode = existing.type == requested.type &&
                existing.videoId == requested.videoId &&
                existing.season == requested.season &&
                existing.episode == requested.episode
            if (otherProfile || (sameEpisode && existing.sourceConfiguration != requested.sourceConfiguration)) {
                iterator.remove()
                session.cancel()
            }
        }
    }

    private fun trimLocked() {
        while (sessions.size > MAX_SESSIONS) {
            val oldest = sessions.entries.iterator()
            if (!oldest.hasNext()) return
            val session = oldest.next().value
            oldest.remove()
            session.cancel()
        }
    }

    private fun Session.cancel() {
        invalidated = true
        progress.update { it.copy(isComplete = true) }
        job?.cancel()
    }
}

/**
 * Queries every addon of [targets] in parallel and reports each result. A 503 (Tivio: lookup cut
 * off, try again after `Retry-After`) is waited out and asked once more inside that addon's task
 * ([fetchStreamsRetryingOnceWhenUnavailable]), so its group stays loading meanwhile and the other
 * addons are not held up. [fetchText] and [pause] are replaceable for tests.
 */
internal fun CoroutineScope.launchStreamSearchTasks(
    targets: StreamSearchTargets,
    forceRefresh: Boolean,
    fetchText: suspend (url: String, forceRefresh: Boolean) -> String = { url, refresh ->
        fetchAddonResponseText(url = url, forceRefresh = refresh)
    },
    pause: suspend (Long) -> Unit = { delay(it) },
    onCompletion: (AddonStreamGroup) -> Unit,
) {
    val log = Logger.withTag("StreamSearch")
    targets.streamAddons.forEach { addon ->
        launch {
            val url = buildAddonResourceUrl(
                manifestUrl = addon.manifest.transportUrl,
                resource = "stream",
                type = targets.type,
                id = targets.videoId,
            )
            log.d { "Fetching streams from: ${url.redactedForLogs()}" }
            val group = runCatchingUnlessCancelled {
                fetchStreamsRetryingOnceWhenUnavailable(
                    pause = pause,
                    onRetry = { waitMillis ->
                        log.i { "${addon.addonName} answered 503 for streams; asking once more in ${waitMillis} ms" }
                    },
                    onStillUnavailable = {
                        log.i { "${addon.addonName} answered 503 again after retry; showing no streams" }
                    },
                ) {
                    val payload = fetchText(url, forceRefresh)
                    StreamParser.parse(
                        payload = payload,
                        addonName = addon.addonName,
                        addonId = addon.addonId,
                        addonLogo = addon.manifest.logoUrl,
                    )
                }
            }.fold(
                onSuccess = { streams ->
                    log.d { "Got ${streams.size} streams from ${addon.addonName}" }
                    AddonStreamGroup(addon.addonName, addon.addonId, streams, isLoading = false)
                },
                onFailure = { error ->
                    log.w(error) { "Failed to fetch streams from ${addon.addonName}" }
                    AddonStreamGroup(addon.addonName, addon.addonId, emptyList(), isLoading = false, error = error.message)
                },
            )
            onCompletion(group)
        }
    }
}

/** Ends the loading state of sources a dropped search never reported. */
internal fun StreamsUiState.withoutPendingGroups(): StreamsUiState {
    if (groups.none { it.isLoading } && !isAnyLoading) return this
    val settled = groups.map { group -> if (group.isLoading) group.copy(isLoading = false) else group }
    return copy(
        groups = settled,
        isAnyLoading = false,
        emptyStateReason = settled.toEmptyStateReason(anyLoading = false),
    )
}
