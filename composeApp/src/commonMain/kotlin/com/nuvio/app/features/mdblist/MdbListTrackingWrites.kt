package com.nuvio.app.features.mdblist

import com.nuvio.app.features.tracking.TrackingHistoryItem
import com.nuvio.app.features.tracking.TrackingHistoryWriter
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.tracking.TrackingScrobbler
import com.nuvio.app.features.tracking.TrackingSeekScrobblePolicy
import kotlinx.coroutines.CancellationException

class MdbListTrackingWrites(
    private val sync: MdbListSyncRepository,
    private val history: MdbListHistoryService,
    private val scrobble: MdbListScrobbleService,
    private val episodeMappings: MdbListEpisodeMappingService,
) : TrackingHistoryWriter, TrackingScrobbler {
    override val providerId = TrackingProviderId.MDBLIST
    override val seekScrobblePolicy = TrackingSeekScrobblePolicy.STOP_AND_RESTART

    // MDBList reads episode numbers in TMDB's numbering, which can differ from the addon's.
    // Tivio episodes without aired numbers are left out (null numbering).
    override suspend fun addToHistory(profileId: Int, items: Collection<TrackingHistoryItem>) =
        scope(profileId).let { scope ->
            history.add(scope, items.mapNotNull { item -> item.media.inMdbListNumbering()?.let { item.copy(media = it) } })
        }

    override suspend fun removeFromHistory(profileId: Int, items: Collection<TrackingMediaReference>) =
        scope(profileId).let { scope -> history.remove(scope, items.mapNotNull { it.inMdbListNumbering() }) }

    override suspend fun scrobble(profileId: Int, action: TrackingScrobbleAction, event: TrackingScrobbleEvent) {
        val scope = scope(profileId)
        val media = event.media.inMdbListNumbering() ?: return
        scrobble.scrobble(scope, action, event.copy(media = media))
    }

    private suspend fun TrackingMediaReference.inMdbListNumbering() =
        episodeMappings.toMdbListNumbering(this, sync.currentProjection())

    private fun scope(profileId: Int): MdbListAuthScope = sync.currentScope().also {
        if (it.profileId != profileId) throw CancellationException("MDBList profile changed")
    }
}
