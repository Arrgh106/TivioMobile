package com.nuvio.app.features.collection

import com.nuvio.app.collectionFolderRoute
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.navigation.FolderDetailRoute
import com.nuvio.app.navigation.ServiceHomeRoute
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServiceHomeTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    // Backend example "Streamingdienste" (trimmed to one folder).
    private val streamingServices =
        """[{"id":"tivio-6f1c2a8e-0000-4000-8000-000000000001","title":"Streamingdienste",""" +
            """"focusGlowEnabled":false,"pinToTop":false,"viewMode":"HOME","showAllTab":true,""" +
            """"folders":[{"id":"tivio-6f1c2a8e-0000-4000-8000-0000000000a1","title":"Netflix",""" +
            """"coverImageUrl":"https://image.example/netflix-logo.png","tileShape":"LANDSCAPE",""" +
            """"hideTitle":false,"focusGifEnabled":false,"sources":[""" +
            """{"provider":"addon","addonId":"org.tivio.sources","type":"movie",""" +
            """"catalogId":"tivio-collrow-6f1c2a8e-0000-4000-8000-0000000001a1","title":"Filme"},""" +
            """{"provider":"addon","addonId":"org.tivio.sources","type":"series",""" +
            """"catalogId":"tivio-collrow-6f1c2a8e-0000-4000-8000-0000000001a2","title":"Serien"}],""" +
            """"catalogSources":[{"addonId":"org.tivio.sources","type":"movie",""" +
            """"catalogId":"tivio-collrow-6f1c2a8e-0000-4000-8000-0000000001a1"},""" +
            """{"addonId":"org.tivio.sources","type":"series",""" +
            """"catalogId":"tivio-collrow-6f1c2a8e-0000-4000-8000-0000000001a2"}]}]}]"""

    private fun item(id: String) = MetaPreview(id = id, type = "movie", name = id)

    private fun tivioSource(catalogId: String, title: String? = null, type: String = "movie") =
        CollectionSource(
            provider = "addon",
            addonId = "org.tivio.sources",
            type = type,
            catalogId = catalogId,
            title = title,
        )

    private fun tab(source: CollectionSource, items: List<MetaPreview>, label: String = "Label") =
        FolderTab(
            label = label,
            typeLabel = "Movies",
            source = source,
            sourceKey = source.catalogRouteKey(),
            manifestUrl = "https://tivio.example/manifest.json",
            type = source.type.orEmpty(),
            catalogId = source.catalogId.orEmpty(),
            supportsPagination = true,
            items = items,
            isLoading = false,
        )

    private val folder = CollectionFolder(id = "tivio-folder-1", title = "Netflix")

    @Test
    fun decodesTheBackendExampleWithHomeViewModeTileShapeAndRowTitles() {
        val decoded = assertNotNull(decodeCollections(json, json.parseToJsonElement(streamingServices)))
        val collection = decoded.list.single()
        assertTrue(collection.opensFoldersAsServiceHome)
        val netflix = collection.folders.single()
        assertEquals(PosterShape.Landscape, netflix.posterShape)
        assertEquals("https://image.example/netflix-logo.png", netflix.coverImageUrl)
        assertEquals(listOf("Filme", "Serien"), netflix.resolvedSources.map { it.title })
    }

    @Test
    fun homeViewModeIsDetectedCaseInsensitively() {
        assertTrue(Collection(id = "c", title = "t", viewMode = "HOME").opensFoldersAsServiceHome)
        assertTrue(Collection(id = "c", title = "t", viewMode = "home").opensFoldersAsServiceHome)
        assertTrue(Collection(id = "c", title = "t", viewMode = " Home ").opensFoldersAsServiceHome)
        assertFalse(Collection(id = "c", title = "t", viewMode = "TABBED_GRID").opensFoldersAsServiceHome)
        assertFalse(Collection(id = "c", title = "t", viewMode = "ROWS").opensFoldersAsServiceHome)
        assertFalse(Collection(id = "c", title = "t").opensFoldersAsServiceHome)
        // Other values keep the folder screen with its old fallback.
        assertEquals(FolderViewMode.TABBED_GRID, Collection(id = "c", title = "t", viewMode = "HOME").folderViewMode)
    }

    @Test
    fun tapOpensServiceHomeOnlyForHomeCollections() {
        val home = Collection(id = "tivio-c", title = "Services", viewMode = "HOME", folders = listOf(folder))
        val grid = home.copy(viewMode = "TABBED_GRID")

        assertEquals(
            ServiceHomeRoute(collectionId = "tivio-c", folderId = folder.id),
            collectionFolderRoute(home, "tivio-c", folder.id, fallbackTitle = "Collections"),
        )
        assertEquals(
            FolderDetailRoute(collectionId = "tivio-c", folderId = folder.id, title = "Netflix"),
            collectionFolderRoute(grid, "tivio-c", folder.id, fallbackTitle = "Collections"),
        )
        assertEquals(
            FolderDetailRoute(collectionId = "gone", folderId = "x", title = "Collections"),
            collectionFolderRoute(null, "gone", "x", fallbackTitle = "Collections"),
        )
    }

    @Test
    fun olderBackendsWithoutTileShapeOrWithNullTileShapeUsePoster() {
        val withoutShape = json.decodeFromString(CollectionFolder.serializer(), """{"id":"tivio-f","title":"A"}""")
        val nullShape = json.decodeFromString(
            CollectionFolder.serializer(),
            """{"id":"tivio-f","title":"A","tileShape":null}""",
        )
        assertEquals(PosterShape.Poster, withoutShape.posterShape)
        assertEquals(PosterShape.Poster, nullShape.posterShape)
        assertEquals(PosterShape.Poster, CollectionFolder(id = "f", title = "A", tileShape = "POSTER").posterShape)
        assertEquals(PosterShape.Landscape, CollectionFolder(id = "f", title = "A", tileShape = "LANDSCAPE").posterShape)
    }

    @Test
    fun oneRowPerSourceWithItsTitleInRootOrder() {
        val sections = serviceHomeSections(
            tabs = listOf(
                tab(tivioSource("tivio-collrow-a", "Filme"), listOf(item("1"))),
                tab(tivioSource("tivio-collrow-b", "Serien", type = "series"), listOf(item("2"))),
            ),
            folder = folder,
            collectionId = "tivio-c",
        )
        assertEquals(listOf("Filme", "Serien"), sections.map { it.title })
        val target = sections[1].target as CatalogTarget.Addon
        assertEquals("tivio-collrow-b", target.catalogId)
        assertEquals("series", target.contentType)
    }

    @Test
    fun sourceWithoutTitleFallsBackToTheFolderTitle() {
        // Older backends: the single `tivio-coll-<folder>` catalog without a row title.
        val sections = serviceHomeSections(
            tabs = listOf(tab(tivioSource("tivio-coll-folder"), listOf(item("1")), label = "tivio-coll-folder")),
            folder = folder,
            collectionId = "tivio-c",
        )
        assertEquals(listOf("Netflix"), sections.map { it.title })
    }

    @Test
    fun blankTitleAlsoFallsBackAndForeignSourcesKeepTheirLabel() {
        val foreign = CollectionSource(provider = "addon", addonId = "other", type = "movie", catalogId = "top")
        val sections = serviceHomeSections(
            tabs = listOf(
                tab(tivioSource("tivio-collrow-a", "  "), listOf(item("1"))),
                tab(foreign, listOf(item("2")), label = "Top - Movies"),
            ),
            folder = CollectionFolder(id = "user-folder", title = "Mine"),
            collectionId = "user-c",
        )
        assertEquals(listOf("Mine", "Top - Movies"), sections.map { it.title })
    }

    @Test
    fun emptyLoadingAndAllTabsAreNoRows() {
        val sections = serviceHomeSections(
            tabs = listOf(
                FolderTab(label = "All", isAllTab = true, items = listOf(item("1")), isLoading = false),
                tab(tivioSource("tivio-collrow-a", "Leer"), emptyList()),
                tab(tivioSource("tivio-collrow-b", "Voll"), listOf(item("1"))),
            ),
            folder = folder,
            collectionId = "tivio-c",
        )
        assertEquals(listOf("Voll"), sections.map { it.title })
    }

    @Test
    fun rowKeysStayUniqueForRepeatedCatalogs() {
        val sections = serviceHomeSections(
            tabs = listOf(
                tab(tivioSource("tivio-collrow-a", "A"), listOf(item("1"))),
                tab(tivioSource("tivio-collrow-a", "A"), listOf(item("1"))),
            ),
            folder = folder,
            collectionId = "tivio-c",
        )
        assertEquals(2, sections.map { it.key }.toSet().size)
    }

    @Test
    fun heroInterleavesTheFirstTitlesOfEachRow() {
        val rows = listOf(
            listOf(item("a1"), item("a2"), item("a3"), item("a4")),
            listOf(item("b1"), item("b2"), item("b3")),
        )
        assertEquals(
            listOf("a1", "b1", "a2", "b2", "a3", "b3"),
            selectServiceHomeHeroItems(rows).map { it.id },
        )
    }

    @Test
    fun heroSkipsDuplicatesAndStopsAtTheLimit() {
        val rows = listOf(
            listOf(item("x"), item("a2"), item("a3")),
            listOf(item("x"), item("b2"), item("b3")),
            listOf(item("c1"), item("c2"), item("c3")),
            listOf(item("d1"), item("d2"), item("d3")),
        )
        val hero = selectServiceHomeHeroItems(rows)
        assertEquals(SERVICE_HOME_HERO_MAX_ITEMS, hero.size)
        assertEquals(listOf("x", "c1", "d1", "a2", "b2", "c2", "d2", "a3"), hero.map { it.id })
    }

    @Test
    fun heroOfNoRowsIsEmpty() {
        assertTrue(selectServiceHomeHeroItems(emptyList()).isEmpty())
        assertTrue(selectServiceHomeHeroItems(listOf(emptyList(), emptyList())).isEmpty())
    }

    @Test
    fun removedFolderFallsBackToTheFirstFolder() {
        val second = CollectionFolder(id = "tivio-folder-2", title = "Prime Video")
        val collection = Collection(id = "tivio-c", title = "Services", viewMode = "HOME", folders = listOf(folder, second))
        assertEquals(second, resolveServiceHomeFolder(collection, second.id))
        assertEquals(folder, resolveServiceHomeFolder(collection, "gone"))
        assertNull(resolveServiceHomeFolder(collection.copy(folders = emptyList()), "gone"))
    }

    @Test
    fun tivioSourceRowTitleIsUsedForFolderTabs() {
        val source = tivioSource("tivio-collrow-a", " Filme ")
        val catalogSource = assertNotNull(source.addonCatalogSource())
        assertEquals("Filme", tivioSourceRowTitle(source, catalogSource, folder))
        val untitled = tivioSource("tivio-collrow-a")
        assertNull(tivioSourceRowTitle(untitled, assertNotNull(untitled.addonCatalogSource()), folder))
    }
}
