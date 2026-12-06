package com.nuvio.app.features.catalog

import com.nuvio.app.features.home.MetaPreview

data class CatalogUiState(
    val items: List<MetaPreview> = emptyList(),
    val isLoading: Boolean = false,
    val nextSkip: Int? = null,
    val consecutiveDuplicatePages: Int = 0,
    val errorMessage: String? = null,
    /** True when [errorMessage] is the calm "Tivio is busy" text after the 429 retries ran out. */
    val isRateLimited: Boolean = false,
) {
    val canLoadMore: Boolean
        get() = nextSkip != null
}

data class CatalogScrollPosition(
    val firstVisibleItemIndex: Int = 0,
    val firstVisibleItemScrollOffset: Int = 0,
)
