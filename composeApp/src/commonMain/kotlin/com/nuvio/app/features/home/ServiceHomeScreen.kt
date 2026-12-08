package com.nuvio.app.features.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DisintegrationRequest
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.NuvioBackButton
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioHorizontalScrollBleed
import com.nuvio.app.core.ui.rememberHeroStretchState
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.core.ui.withDuplicateSafeLazyKeys
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.collection.ServiceHomeFolderRepository
import com.nuvio.app.features.collection.resolveServiceHomeFolder
import com.nuvio.app.features.collection.selectServiceHomeHeroItems
import com.nuvio.app.features.collection.serviceHomeSections
import com.nuvio.app.features.home.components.HomeCatalogRowSection
import com.nuvio.app.features.home.components.HomeCollectionRowSection
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import com.nuvio.app.features.home.components.HomeHeroRevealMemory
import com.nuvio.app.features.home.components.HomeHeroSection
import com.nuvio.app.features.home.components.HomeSkeletonHero
import com.nuvio.app.features.home.components.HomeSkeletonRow
import com.nuvio.app.features.home.components.HomeHeroViewportMemory
import com.nuvio.app.features.home.components.homeHeroSizing
import com.nuvio.app.features.home.components.serviceHomeHeroViewport
import com.nuvio.app.features.home.components.homeSectionHorizontalPaddingForWidth
import com.nuvio.app.features.home.components.rememberContinueWatchingLayout
import com.nuvio.app.features.home.components.rememberHomeHeroRevealMemory
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.collections_folder_empty_items
import nuvio.composeapp.generated.resources.collections_folder_not_found
import org.jetbrains.compose.resources.stringResource

/**
 * The service home page of a folder of a `viewMode: "HOME"` collection, laid out like Home:
 * a hero from the first titles of the folder's rows, the same Continue Watching rows as Home, the
 * collection's tile row (tapping another folder switches this page in place), then one row per
 * folder source with its title.
 */
@Composable
internal fun ServiceHomeScreen(
    collectionId: String,
    initialFolderId: String,
    onBack: () -> Unit,
    onCatalogClick: (HomeCatalogSection) -> Unit,
    onPosterClick: (MetaPreview) -> Unit,
    modifier: Modifier = Modifier,
    onPosterLongClick: ((MetaPreview) -> Unit)? = null,
    onContinueWatchingClick: ((ContinueWatchingItem) -> Unit)? = null,
    onContinueWatchingLongPress: ((ContinueWatchingItem) -> Unit)? = null,
    continueWatchingDisintegrationRequest: DisintegrationRequest<String>? = null,
) {
    // Before the first frame: after a process-death restore the collections must be loaded
    // before the folder is looked up, or the page would flash "folder not found".
    remember { CollectionRepository.initialize() }
    LaunchedEffect(Unit) {
        ContinueWatchingPreferencesRepository.ensureLoaded()
        WatchedRepository.ensureLoaded()
        WatchProgressRepository.ensureLoaded()
    }

    var folderId by rememberSaveable(collectionId) { mutableStateOf(initialFolderId) }
    val collections by CollectionRepository.collections.collectAsStateWithLifecycle()
    val collection = remember(collections, collectionId) { collections.firstOrNull { it.id == collectionId } }
    val folder = remember(collection, folderId) { collection?.let { resolveServiceHomeFolder(it, folderId) } }

    LaunchedEffect(collectionId, folder?.id) {
        val id = folder?.id ?: return@LaunchedEffect
        ServiceHomeFolderRepository.initialize(collectionId, id)
    }

    val folderState by ServiceHomeFolderRepository.uiState.collectAsStateWithLifecycle()
    // The repository may still hold the previous folder for a frame after a switch.
    val loadedState = folderState.takeIf { folder != null && it.folder?.id == folder.id }
    val rowsLoading = loadedState?.isLoading ?: true
    val sections = remember(loadedState, folder, collectionId) {
        if (loadedState == null || folder == null) {
            emptyList()
        } else {
            serviceHomeSections(loadedState.tabs, folder, collectionId)
        }
    }

    // The hero is chosen once per folder, when every row has loaded (or after a short wait with at
    // least one row), so its pages never reshuffle while later rows arrive.
    // Kept outside composition per folder: returning from a details page keeps the chosen pages
    // and their reveal state (no second fade-in).
    val heroHolder = remember(folder?.id) { folder?.let { ServiceHomeHeroStates.forFolder(it.id) } }
    LaunchedEffect(heroHolder) {
        val holder = heroHolder ?: return@LaunchedEffect
        if (holder.waitExpired) return@LaunchedEffect
        delay(SERVICE_HOME_HERO_WAIT_MS)
        holder.waitExpired = true
    }
    LaunchedEffect(heroHolder, sections, rowsLoading, heroHolder?.waitExpired) {
        val holder = heroHolder ?: return@LaunchedEffect
        if (holder.items != null || loadedState == null) return@LaunchedEffect
        val candidates = selectServiceHomeHeroItems(sections.map { it.items })
        if (!rowsLoading || (holder.waitExpired && candidates.isNotEmpty())) {
            holder.items = candidates
        }
    }
    val frozenHeroItems = heroHolder?.items
    val heroItems = frozenHeroItems.orEmpty()
    HomeHeroMetaLoadEffect(heroItems, ServiceHomeHeroMetaRepository)

    val continueWatchingPreferences by ContinueWatchingPreferencesRepository.uiState.collectAsStateWithLifecycle()
    val watchProgressUiState by WatchProgressRepository.uiState.collectAsStateWithLifecycle()
    val watchedUiState by WatchedRepository.uiState.collectAsStateWithLifecycle()
    val fullyWatchedSeriesKeys by WatchedRepository.fullyWatchedSeriesKeys.collectAsStateWithLifecycle()
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    val activeProfileId = profileState.activeProfile?.profileIndex ?: 1
    // Live rows from the shared engine (it runs while this page is current), the same as Home's.
    val sharedRows by HomeContinueWatchingShare.rows.collectAsStateWithLifecycle()
    val (continueWatchingItems, upcomingItems) = remember(sharedRows, activeProfileId) {
        sharedRows.itemsFor(activeProfileId)
    }
    val hasContinueWatchingRows = continueWatchingItems.isNotEmpty() || upcomingItems.isNotEmpty()

    val listState = rememberLazyListState()
    val continueWatchingListState = rememberLazyListState()
    val upcomingListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val fallbackRevealMemory = rememberHomeHeroRevealMemory()
    val heroRevealMemory = heroHolder?.revealMemory ?: fallbackRevealMemory

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        if (collection == null || folder == null) {
            Box(modifier = Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
                HomeEmptyStateCard(
                    modifier = Modifier.align(Alignment.Center),
                    title = stringResource(Res.string.collections_folder_not_found),
                    message = stringResource(Res.string.collections_folder_empty_items),
                )
            }
            ServiceHomeBackButton(onBack)
            return@BoxWithConstraints
        }

        val sectionPadding = homeSectionHorizontalPaddingForWidth(maxWidth.value)
        val posterCardStyle = rememberPosterCardStyleUiState()
        val continueWatchingLayout = rememberContinueWatchingLayout(maxWidth.value, posterCardStyle)
        // Exactly Home's hero size: the same sizing function, in Home's viewport (this pushed
        // page has no bottom navigation and is taller than Home's tab content).
        val heroSizing = homeHeroSizing(
            viewport = serviceHomeHeroViewport(
                homeViewport = HomeHeroViewportMemory.last,
                ownWidth = maxWidth,
                ownHeight = maxHeight,
            ),
            continueWatchingVisible = continueWatchingPreferences.isVisible,
            hasContinueWatchingRows = hasContinueWatchingRows,
            continueWatchingStyle = continueWatchingPreferences.style,
            continueWatchingLayout = continueWatchingLayout,
            basePosterWidthDp = posterCardStyle.widthDp,
        )
        val heroBelowSectionHint = heroSizing.mobileBelowSectionHeightHint
        val showHeroSlot = frozenHeroItems == null || heroItems.isNotEmpty()
        val heroStretchState = rememberHeroStretchState(listState)
        val heroStretchModifier = if (showHeroSlot) {
            Modifier.nestedScroll(heroStretchState.nestedScrollConnection)
        } else {
            Modifier
        }

        NuvioScreen(
            modifier = Modifier.fillMaxSize().then(heroStretchModifier),
            horizontalPadding = 0.dp,
            topPadding = if (showHeroSlot) 0.dp else null,
            listState = listState,
        ) {
            if (showHeroSlot) {
                item(key = "service_home_hero", contentType = "hero") {
                    // A new folder starts its hero at the first page.
                    key(folder.id) {
                        val heroState = rememberHomeHeroState(heroItems, ServiceHomeHeroMetaRepository)
                        Crossfade(
                            targetState = frozenHeroItems == null,
                            modifier = Modifier.nuvioHorizontalScrollBleed(LocalVerticalBarPadding.current),
                            animationSpec = tween(320),
                            label = "ServiceHomeHeroLoading",
                        ) { isLoading ->
                            if (isLoading) {
                                HomeSkeletonHero(
                                    viewportHeight = heroSizing.viewportHeight,
                                    mobileBelowSectionHeightHint = heroBelowSectionHint,
                                )
                            } else {
                                HomeHeroSection(
                                    items = heroState.items,
                                    viewportHeight = heroSizing.viewportHeight,
                                    mobileBelowSectionHeightHint = heroBelowSectionHint,
                                    listState = listState,
                                    stretchPx = { heroStretchState.stretchPx },
                                    showImdbRating = heroState.showImdbRating,
                                    showMdbListRatings = heroState.showMdbListRatings,
                                    pendingItemKeys = heroState.pendingKeys,
                                    revealMemory = heroRevealMemory,
                                    onItemClick = onPosterClick,
                                )
                            }
                        }
                    }
                }
            }

            homeContinueWatchingSections(
                preferences = continueWatchingPreferences,
                continueWatchingItems = continueWatchingItems,
                upcomingItems = upcomingItems,
                dataSourceKey = sharedRows.dataSourceKey ?: watchProgressUiState.source,
                sectionPadding = sectionPadding,
                layout = continueWatchingLayout,
                continueWatchingListState = continueWatchingListState,
                upcomingListState = upcomingListState,
                onItemClick = onContinueWatchingClick,
                onItemLongPress = onContinueWatchingLongPress,
                disintegrationRequest = continueWatchingDisintegrationRequest,
            )

            item(key = "service_home_collection", contentType = "collection") {
                HomeCollectionRowSection(
                    collection = collection,
                    modifier = Modifier.padding(bottom = 12.dp),
                    sectionPadding = sectionPadding,
                    selectedFolderId = folder.id,
                    onFolderClick = { _, clickedFolderId ->
                        if (clickedFolderId != folder.id) {
                            folderId = clickedFolderId
                            scope.launch { listState.scrollToItem(0) }
                        }
                    },
                )
            }

            when {
                sections.isNotEmpty() -> {
                    val keyedSections = sections.withDuplicateSafeLazyKeys(HomeCatalogSection::key)
                    keyedSections.forEach { keyedSection ->
                        val section = keyedSection.value
                        item(key = keyedSection.lazyKey, contentType = "catalog") {
                            HomeCatalogRowSection(
                                section = section,
                                entries = section.items.take(SERVICE_HOME_ROW_PREVIEW_LIMIT),
                                modifier = Modifier.padding(bottom = 12.dp),
                                sectionPadding = sectionPadding,
                                onViewAllClick = if (section.canOpenCatalog(SERVICE_HOME_ROW_PREVIEW_LIMIT)) {
                                    { onCatalogClick(section) }
                                } else {
                                    null
                                },
                                watchedKeys = watchedUiState.watchedKeys,
                                fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                                onPosterClick = onPosterClick,
                                onPosterLongClick = onPosterLongClick,
                            )
                        }
                    }
                    if (rowsLoading) {
                        item(key = "service_home_more_loading", contentType = "skeleton") {
                            HomeSkeletonRow(horizontalPadding = sectionPadding)
                        }
                    }
                }

                rowsLoading -> {
                    items(
                        count = 2,
                        key = { "service_home_skeleton_$it" },
                        contentType = { "skeleton" },
                    ) {
                        HomeSkeletonRow(horizontalPadding = sectionPadding)
                    }
                }

                else -> {
                    item(key = "service_home_empty", contentType = "empty") {
                        HomeEmptyStateCard(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            title = folder.title,
                            message = stringResource(Res.string.collections_folder_empty_items),
                        )
                    }
                }
            }
        }

        ServiceHomeBackButton(onBack)
    }
}

/** The back button over the hero; hidden where the native navigation bar provides one. */
@Composable
private fun ServiceHomeBackButton(onBack: () -> Unit) {
    NuvioBackButton(
        onClick = onBack,
        modifier = Modifier
            .statusBarsPadding()
            .padding(start = 12.dp, top = 8.dp),
        containerColor = MaterialTheme.nuvio.colors.background.copy(alpha = 0.6f),
    )
}

private const val SERVICE_HOME_ROW_PREVIEW_LIMIT = 18

/** How long the hero waits for all rows before it is built from the rows loaded so far. */
private const val SERVICE_HOME_HERO_WAIT_MS = 4_000L

/**
 * Hero state of one service home folder that must outlive the screen's composition (e.g. while a
 * details page is on top): the chosen pages, whether the wait for all rows is over, and the
 * reveal/preload memory, so coming back never fades the hero in again.
 */
@Stable
internal class ServiceHomeHeroState {
    /** The hero pages, chosen once; null while not chosen yet. */
    var items: List<MetaPreview>? by mutableStateOf(null)
    var waitExpired: Boolean by mutableStateOf(false)
    val revealMemory = HomeHeroRevealMemory()
}

/** [ServiceHomeHeroState] per folder id; cleared when the service home route is disposed. */
internal object ServiceHomeHeroStates {
    private val states = mutableMapOf<String, ServiceHomeHeroState>()

    fun forFolder(folderId: String): ServiceHomeHeroState = states.getOrPut(folderId) { ServiceHomeHeroState() }

    fun clear() {
        states.clear()
    }
}
