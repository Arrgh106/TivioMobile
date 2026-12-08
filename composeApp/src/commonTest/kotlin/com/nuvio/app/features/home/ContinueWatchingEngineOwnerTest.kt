package com.nuvio.app.features.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ContinueWatchingEngineOwnerTest {
    private val home = 1
    private val service = 2

    @Test
    fun firstRegisteredEngineOwnsEvenWhileHidden() {
        assertEquals(home, selectContinueWatchingEngineOwner(null, listOf(home to false)))
        assertEquals(home, selectContinueWatchingEngineOwner(null, listOf(home to true)))
        assertNull(selectContinueWatchingEngineOwner(null, emptyList()))
    }

    @Test
    fun ownerKeepsItsStateWhileTheAppIsHidden() {
        // Android: one engine, hidden during playback or in the background.
        assertEquals(home, selectContinueWatchingEngineOwner(home, listOf(home to false)))
    }

    @Test
    fun visibleServiceHomeTakesOverFromHiddenHome() {
        assertEquals(service, selectContinueWatchingEngineOwner(home, listOf(home to false, service to true)))
    }

    @Test
    fun noHandOverWhileBothAreVisibleDuringATransition() {
        // iOS swipe-back in progress: both hosts visible, the current owner stays.
        assertEquals(service, selectContinueWatchingEngineOwner(service, listOf(service to true, home to true)))
        // Cancelled gesture: Home hidden again, still the service page.
        assertEquals(service, selectContinueWatchingEngineOwner(service, listOf(service to true, home to false)))
    }

    @Test
    fun completedPopHandsBackToHome() {
        // The service host was disposed (unregistered).
        assertEquals(home, selectContinueWatchingEngineOwner(service, listOf(home to true)))
        assertEquals(home, selectContinueWatchingEngineOwner(service, listOf(home to false)))
    }

    @Test
    fun selectionIsStableSoNoPingPong() {
        val engines = listOf(home to true, service to true)
        val first = selectContinueWatchingEngineOwner(null, engines)
        assertEquals(first, selectContinueWatchingEngineOwner(first, engines))
    }

    @Test
    fun newHiddenEngineGoesFrontAndNeverBeatsARecentlyVisibleOne() {
        val engines = listOf(home to false)
        val withNewcomer = updateEngineVisibility(engines, service, visible = false)
        assertEquals(listOf(service to false, home to false), withNewcomer)
        // The owner is gone: the engine that was visible more recently wins, not the newcomer.
        assertEquals(home, selectContinueWatchingEngineOwner(3, withNewcomer!!))
    }

    @Test
    fun becomingVisibleMovesToTheEndAndUnchangedReportsAreNoOps() {
        val engines = listOf(home to true, service to false)
        assertEquals(listOf(home to true, service to true), updateEngineVisibility(engines, service, visible = true))
        assertEquals(listOf(home to false, service to false), updateEngineVisibility(engines, home, visible = false))
        assertNull(updateEngineVisibility(engines, home, visible = true))
    }

    @Test
    fun shuffleVisitAdvancesOnlyForThatProfile() {
        val base = 1_000L
        assertEquals(mapOf(1 to 1_001L), nextShuffleVisits(mapOf(1 to 1_001L), 1, base, newVisit = false))
        assertEquals(mapOf(1 to 1_001L), nextShuffleVisits(emptyMap(), 1, base, newVisit = true))
        assertEquals(
            mapOf(1 to 1_002L, 2 to 5L),
            nextShuffleVisits(mapOf(1 to 1_001L, 2 to 5L), 1, base, newVisit = true),
        )
    }

    /** Feeds lifecycle/current reports through [nextHomeVisibility]; returns the new-visit flags. */
    private fun feed(vararg steps: Triple<Boolean, Boolean, Boolean>): List<Boolean> {
        var state = HomeVisibilityState()
        return steps.map { (homeCurrent, started, resumed) ->
            val (next, newVisit) = nextHomeVisibility(state, homeCurrent, started, resumed)
            state = next
            newVisit
        }
    }

    private val resumed = Triple(true, true, true)
    private val paused = Triple(true, true, false)
    private val stopped = Triple(true, false, false)
    private val otherScreen = Triple(false, true, true)

    @Test
    fun firstShowIsTheCurrentVisit() {
        assertEquals(listOf(false), feed(resumed))
        // Started on another tab, then Home for the first time: still the first visit.
        assertEquals(listOf(false, false), feed(otherScreen, resumed))
    }

    @Test
    fun pauseAndResumeWithoutStopNeverReshuffles() {
        // Control Center, notification shade, share sheet, permission alert.
        assertEquals(listOf(false, false, false, false, false), feed(resumed, paused, resumed, paused, resumed))
    }

    @Test
    fun realHideThenShowStartsANewVisit() {
        // App to background (stop) and back.
        assertEquals(listOf(false, false, false, true), feed(resumed, paused, stopped, resumed))
        // Another screen (details, player, another tab, service home) and back.
        assertEquals(listOf(false, false, true), feed(resumed, otherScreen, resumed))
    }

    @Test
    fun swipeBackCountsOnlyOnceCompleted() {
        // Home covered (stopped), swipe starts (started only), cancelled (stopped again): no visit.
        assertEquals(listOf(false, false, false, false), feed(resumed, stopped, paused, stopped))
        // Completed: resumed, one new visit.
        assertEquals(listOf(false, false, false, true, false), feed(resumed, stopped, paused, resumed, resumed))
    }
}
