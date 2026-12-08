package com.nuvio.app

import androidx.compose.runtime.Composable
import com.nuvio.app.core.ui.DisintegrationRequest
import com.nuvio.app.features.collection.Collection
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.ServiceHomeScreen
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.navigation.AppRoute
import com.nuvio.app.navigation.FolderDetailRoute
import com.nuvio.app.navigation.NuvioNavigator
import com.nuvio.app.navigation.ServiceHomeRoute

@Composable
internal fun ServiceHomeDestination(
    route: ServiceHomeRoute,
    navController: NuvioNavigator,
    onCatalogClick: (HomeCatalogSection) -> Unit,
    onPosterLongClick: (PosterActionTarget) -> Unit,
    onContinueWatchingClick: (ContinueWatchingItem) -> Unit,
    onContinueWatchingLongPress: (ContinueWatchingItem) -> Unit,
    continueWatchingDisintegrationRequest: DisintegrationRequest<String>?,
) {
    val onBack = rememberGuardedPopBackStack(navController, route)
    ServiceHomeScreen(
        collectionId = route.collectionId,
        initialFolderId = route.folderId,
        onBack = onBack,
        onCatalogClick = onCatalogClick,
        onPosterClick = rememberOpenMeta(navController),
        onPosterLongClick = { meta: MetaPreview -> onPosterLongClick(PosterActionTarget(preview = meta)) },
        onContinueWatchingClick = onContinueWatchingClick,
        onContinueWatchingLongPress = onContinueWatchingLongPress,
        continueWatchingDisintegrationRequest = continueWatchingDisintegrationRequest,
    )
}

/**
 * The route a tap on a collection folder opens: the service home page for collections with
 * `viewMode: "HOME"`, the folder screen otherwise (also when the collection is unknown).
 */
internal fun collectionFolderRoute(
    collection: Collection?,
    collectionId: String,
    folderId: String,
    fallbackTitle: String,
): AppRoute {
    if (collection?.opensFoldersAsServiceHome == true) {
        return ServiceHomeRoute(collectionId = collectionId, folderId = folderId)
    }
    val folderTitle = collection?.folders?.firstOrNull { it.id == folderId }?.title.orEmpty()
    return FolderDetailRoute(
        collectionId = collectionId,
        folderId = folderId,
        title = folderTitle.ifBlank { fallbackTitle },
    )
}
