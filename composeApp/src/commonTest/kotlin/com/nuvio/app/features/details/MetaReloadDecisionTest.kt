package com.nuvio.app.features.details

import kotlin.test.Test
import kotlin.test.assertEquals

class MetaReloadDecisionTest {
    private fun reload(
        showsItemMeta: Boolean = false,
        isLoading: Boolean = false,
        loadInFlightForItem: Boolean = false,
        temporary: Boolean = false,
        refreshTemporary: Boolean = false,
    ) = metaReloadDecision(showsItemMeta, isLoading, loadInFlightForItem, temporary, refreshTemporary)

    private fun autoLoad(
        decidedForVisit: Boolean = false,
        hasDisplayedMeta: Boolean = false,
        isLoading: Boolean = false,
        loadInFlightForItem: Boolean = false,
        showsTemporaryResult: Boolean = false,
    ) = metaAutoLoadAction(decidedForVisit, hasDisplayedMeta, isLoading, loadInFlightForItem, showsTemporaryResult)

    @Test
    fun `a temporary fallback is not refetched by plain reloads`() {
        // After 503, 503 and a Cinemeta fallback (not cached) the screen effect calls load() each
        // time loading ends: that must not start another fetch, or it loops every ~10 s.
        repeat(5) {
            assertEquals(MetaReloadDecision.KEEP, reload(showsItemMeta = true, temporary = true))
        }
    }

    @Test
    fun `a new visit asks Tivio again and keeps the fallback visible`() {
        assertEquals(
            MetaReloadDecision.LOAD_KEEPING_META,
            reload(showsItemMeta = true, temporary = true, refreshTemporary = true),
        )
    }

    @Test
    fun `settled meta is kept even on a new visit`() {
        assertEquals(MetaReloadDecision.KEEP, reload(showsItemMeta = true, refreshTemporary = true))
        assertEquals(MetaReloadDecision.KEEP, reload(showsItemMeta = true))
    }

    @Test
    fun `a running load of the item is not started twice`() {
        assertEquals(MetaReloadDecision.IN_FLIGHT, reload(isLoading = true, loadInFlightForItem = true))
        assertEquals(
            MetaReloadDecision.IN_FLIGHT,
            reload(showsItemMeta = true, isLoading = true, loadInFlightForItem = true, temporary = true, refreshTemporary = true),
        )
    }

    @Test
    fun `nothing shown loads`() {
        assertEquals(MetaReloadDecision.LOAD, reload())
        assertEquals(MetaReloadDecision.LOAD, reload(temporary = true, refreshTemporary = true))
        assertEquals(MetaReloadDecision.LOAD, reload(isLoading = true))
    }

    @Test
    fun `a load started on navigation covers the visit, so no details does not load twice`() {
        // The navigation load is running when the screen first composes.
        assertEquals(MetaAutoLoadAction.COVERED, autoLoad(isLoading = true, loadInFlightForItem = true))
        // It ended in "no details": the visit was decided, the screen does not load again.
        assertEquals(MetaAutoLoadAction.NONE, autoLoad(decidedForVisit = true))
    }

    @Test
    fun `the screen loads once when nothing runs and nothing is shown`() {
        assertEquals(MetaAutoLoadAction.LOAD, autoLoad())
        assertEquals(MetaAutoLoadAction.NONE, autoLoad(decidedForVisit = true))
    }

    @Test
    fun `a temporary result is asked again once per visit, settled meta is not`() {
        assertEquals(MetaAutoLoadAction.LOAD, autoLoad(hasDisplayedMeta = true, showsTemporaryResult = true))
        assertEquals(MetaAutoLoadAction.COVERED, autoLoad(hasDisplayedMeta = true))
    }

    @Test
    fun `the screen waits while another title still loads`() {
        assertEquals(MetaAutoLoadAction.NONE, autoLoad(isLoading = true))
    }
}
