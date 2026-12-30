package com.nuvio.app.features.details

/** What [MetaDetailsRepository.load] does for an item. */
internal enum class MetaReloadDecision {
    /** The item's meta is shown and settled: nothing to fetch. */
    KEEP,

    /** A load of the item is running already. */
    IN_FLIGHT,

    /** Fetch the item. */
    LOAD,

    /** Fetch the item again (its shown meta is temporary) and keep showing that meta meanwhile. */
    LOAD_KEEPING_META,
}

/**
 * The decision of [MetaDetailsRepository.load]. [showsItemMeta]: the state shows this item's
 * meta. [temporary]: that meta came from other sources because Tivio failed or stayed
 * unavailable, and was not cached. Such a result is kept unless [refreshTemporary] (a new visit),
 * so reload effects that fire whenever loading ends cannot refetch it in a loop.
 */
internal fun metaReloadDecision(
    showsItemMeta: Boolean,
    isLoading: Boolean,
    loadInFlightForItem: Boolean,
    temporary: Boolean,
    refreshTemporary: Boolean,
): MetaReloadDecision = when {
    showsItemMeta && !isLoading && (!temporary || !refreshTemporary) -> MetaReloadDecision.KEEP
    loadInFlightForItem -> MetaReloadDecision.IN_FLIGHT
    showsItemMeta && temporary -> MetaReloadDecision.LOAD_KEEPING_META
    else -> MetaReloadDecision.LOAD
}

/** What the details screen's one load per visit does. */
internal enum class MetaAutoLoadAction {
    /** Not now: the visit's load was decided already, or another title's load still runs. */
    NONE,

    /** Load (asking Tivio again for a temporary result). */
    LOAD,

    /** No load needed for this visit: one for the item is running, or settled meta is shown. */
    COVERED,
}

/**
 * The details screen's load for one visit of an item, decided once. A load of the item already in
 * flight (e.g. started on navigation) covers the visit, so when it ends without details the screen
 * does not load a second time. A temporary result (Tivio failed before) is asked again once per
 * visit; settled meta is not.
 */
internal fun metaAutoLoadAction(
    decidedForVisit: Boolean,
    hasDisplayedMeta: Boolean,
    isLoading: Boolean,
    loadInFlightForItem: Boolean,
    showsTemporaryResult: Boolean,
): MetaAutoLoadAction = when {
    decidedForVisit -> MetaAutoLoadAction.NONE
    loadInFlightForItem -> MetaAutoLoadAction.COVERED
    isLoading -> MetaAutoLoadAction.NONE
    !hasDisplayedMeta || showsTemporaryResult -> MetaAutoLoadAction.LOAD
    else -> MetaAutoLoadAction.COVERED
}
