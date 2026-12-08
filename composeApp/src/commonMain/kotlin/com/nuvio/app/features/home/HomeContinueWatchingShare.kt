package com.nuvio.app.features.home

import com.nuvio.app.features.tracking.WatchProgressSource
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.WatchProgressClock
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The Continue Watching rows [HomeContinueWatchingEngine] built last, for [profileId]. */
internal data class HomeContinueWatchingRows(
    val profileId: Int? = null,
    val dataSourceKey: WatchProgressSource? = null,
    val continueWatchingItems: List<ContinueWatchingItem> = emptyList(),
    val upcomingItems: List<ContinueWatchingItem> = emptyList(),
) {
    /** The rows for [activeProfileId]; none while they still belong to another profile. */
    fun itemsFor(activeProfileId: Int): Pair<List<ContinueWatchingItem>, List<ContinueWatchingItem>> =
        if (profileId == activeProfileId) {
            continueWatchingItems to upcomingItems
        } else {
            Pair(emptyList(), emptyList())
        }
}

/**
 * One shared source of the Continue Watching rows for Home and the service home page.
 *
 * Every host that can show the rows composes a [HomeContinueWatchingEngine] and reports it here with
 * its visibility ([reportEngine], [unregisterEngine]). Exactly one of them, the [engineOwner]
 * picked by [selectContinueWatchingEngineOwner], composes the calculation and publishes [rows], so
 * next-up is never resolved twice in parallel.
 *
 * [shuffleVisits]: the "visit" of each profile for shuffled episodes. A new visit (other shuffled
 * episodes) starts only when the Home screen is shown again after a real hide
 * ([reportHomeVisibility], [nextHomeVisibility]), never because another engine took over the rows
 * and never for a mere pause/resume.
 */
internal object HomeContinueWatchingShare {
    private val _rows = MutableStateFlow(HomeContinueWatchingRows())
    val rows: StateFlow<HomeContinueWatchingRows> = _rows.asStateFlow()

    private val nextEngineId = atomic(0)
    private val _engineOwner = MutableStateFlow<Int?>(null)
    val engineOwner: StateFlow<Int?> = _engineOwner.asStateFlow()

    /** Registered engines, least recently visible first, with their current visibility. */
    private val engines = mutableListOf<Pair<Int, Boolean>>()

    /** Visit of a profile without one yet: when the app process started showing rows. */
    private val baseVisit = WatchProgressClock.nowEpochMs()
    private val _shuffleVisits = MutableStateFlow<Map<Int, Long>>(emptyMap())
    val shuffleVisits: StateFlow<Map<Int, Long>> = _shuffleVisits.asStateFlow()

    /** Per engine: whether its Home screen was shown and hidden since (see [nextHomeVisibility]). */
    private val homeVisibility = mutableMapOf<Int, HomeVisibilityState>()

    fun publish(rows: HomeContinueWatchingRows) {
        _rows.value = rows
    }

    /** Forgets the rows (sign-out, account wipe, app content reload): no cross-account flash. */
    fun clearLocalState() {
        _rows.value = HomeContinueWatchingRows()
        _shuffleVisits.value = emptyMap()
    }

    fun newEngineId(): Int = nextEngineId.incrementAndGet()

    /** Registers [engineId] or updates its visibility, then re-selects the owner. Main thread. */
    fun reportEngine(engineId: Int, visible: Boolean) {
        val updated = updateEngineVisibility(engines, engineId, visible) ?: return
        engines.clear()
        engines += updated
        reselect()
    }

    /** [engineId] is gone (its host was disposed). Main thread. */
    fun unregisterEngine(engineId: Int) {
        homeVisibility -= engineId
        if (engines.removeAll { it.first == engineId }) reselect()
    }

    /** The shuffle visit of [profileId] (see [shuffleVisits]). */
    fun shuffleVisit(visits: Map<Int, Long>, profileId: Int): Long = visits[profileId] ?: baseVisit

    /**
     * Reports the Home screen of [engineId]'s host: [homeCurrent] (Home is the current screen there)
     * and the host lifecycle. Home shown again after a real hide starts a new shuffle visit for
     * [profileId] (see [nextHomeVisibility]). Main thread.
     */
    fun reportHomeVisibility(
        engineId: Int,
        homeCurrent: Boolean,
        started: Boolean,
        resumed: Boolean,
        profileId: Int,
    ) {
        val (state, newVisit) = nextHomeVisibility(
            state = homeVisibility[engineId] ?: HomeVisibilityState(),
            homeCurrent = homeCurrent,
            started = started,
            resumed = resumed,
        )
        homeVisibility[engineId] = state
        _shuffleVisits.value = nextShuffleVisits(_shuffleVisits.value, profileId, baseVisit, newVisit)
    }

    private fun reselect() {
        _engineOwner.value = selectContinueWatchingEngineOwner(_engineOwner.value, engines.toList())
    }
}

/**
 * [engines] (least recently visible first) with [engineId]'s visibility set to [visible], or null
 * when nothing changes. An engine that becomes visible moves to the end (most recent); a new engine
 * that is not visible goes to the front, so it never beats an engine that was visible more recently.
 */
internal fun updateEngineVisibility(
    engines: List<Pair<Int, Boolean>>,
    engineId: Int,
    visible: Boolean,
): List<Pair<Int, Boolean>>? {
    val index = engines.indexOfFirst { it.first == engineId }
    val previous = engines.getOrNull(index)
    if (previous != null && previous.second == visible) return null
    val result = engines.toMutableList()
    if (index >= 0) result.removeAt(index)
    when {
        visible -> result += engineId to true
        previous == null -> result.add(0, engineId to false)
        else -> result.add(index, engineId to false)
    }
    return result
}

/**
 * Which engine computes the rows. [engines] are (id, visible), least recently visible first.
 * - The current owner stays while it is visible (two hosts are visible only during a transition,
 *   e.g. an iOS swipe-back: no hand-over then, and none back if the gesture is cancelled).
 * - Otherwise the most recently visible engine takes over.
 * - With none visible the current owner stays (it keeps its state while the app is hidden);
 *   if it is gone, the most recently visible registered engine.
 */
internal fun selectContinueWatchingEngineOwner(current: Int?, engines: List<Pair<Int, Boolean>>): Int? {
    val currentEntry = engines.firstOrNull { it.first == current }
    if (currentEntry != null && currentEntry.second) return current
    engines.lastOrNull { it.second }?.let { return it.first }
    if (currentEntry != null) return current
    return engines.lastOrNull()?.first
}

/**
 * [everShown]: Home was shown in this host since the engine started. [hiddenSinceShown]: Home was
 * really hidden since (another screen became current, or the host stopped).
 */
internal data class HomeVisibilityState(
    val everShown: Boolean = false,
    val hiddenSinceShown: Boolean = false,
)

/**
 * The Home visibility state machine of one host; returns the new state and whether a new shuffle
 * visit starts. As at HEAD (STARTED-gated), only a real hide counts:
 * - Hidden: Home is not current, or the host is below STARTED (ON_STOP).
 * - Shown: Home is current and the host is RESUMED. A new visit only if it was hidden before and
 *   had been shown once (the first show after start is the current visit).
 * - Anything else (STARTED but not RESUMED: ON_PAUSE, an overlay such as Control Center or a share
 *   sheet, or an iOS swipe-back still in progress) changes nothing, so a pause/resume without a
 *   stop never reshuffles, and a swipe-back only counts once it completes.
 */
internal fun nextHomeVisibility(
    state: HomeVisibilityState,
    homeCurrent: Boolean,
    started: Boolean,
    resumed: Boolean,
): Pair<HomeVisibilityState, Boolean> = when {
    !homeCurrent || !started -> state.copy(hiddenSinceShown = state.everShown) to false
    resumed -> HomeVisibilityState(everShown = true, hiddenSinceShown = false) to
        (state.everShown && state.hiddenSinceShown)
    else -> state to false
}

/** The shuffle visits after a Home report: [newVisit] starts a new visit for [profileId] only. */
internal fun nextShuffleVisits(
    visits: Map<Int, Long>,
    profileId: Int,
    baseVisit: Long,
    newVisit: Boolean,
): Map<Int, Long> {
    if (!newVisit) return visits
    return visits + (profileId to (visits[profileId] ?: baseVisit) + 1)
}
