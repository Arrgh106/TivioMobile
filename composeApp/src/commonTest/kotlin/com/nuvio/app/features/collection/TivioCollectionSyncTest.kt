package com.nuvio.app.features.collection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TivioCollectionSyncTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // Contract example ("Sammlungen"), minified exactly the way kotlinx prints a JsonElement.
    private val tivioChristmas =
        """{"id":"tivio-9d3c0000-0000-4000-8000-000000000001","title":"Weihnachten",""" +
            """"backdropImageUrl":"https://img.example/xmas.jpg",""" +
            """"focusGlowEnabled":false,"pinToTop":false,"viewMode":"TABBED_GRID","showAllTab":true,""" +
            """"folders":[{"id":"tivio-0b6f0000-0000-4000-8000-000000000002","title":"Weihnachtsfilme",""" +
            """"tileShape":"POSTER","hideTitle":false,"focusGifEnabled":false,""" +
            """"sources":[{"provider":"addon","addonId":"org.tivio.sources","type":"movie",""" +
            """"catalogId":"tivio-coll-0b6f0000-0000-4000-8000-000000000002"}],""" +
            """"catalogSources":[{"addonId":"org.tivio.sources","type":"movie",""" +
            """"catalogId":"tivio-coll-0b6f0000-0000-4000-8000-000000000002"}]}]}"""

    private val tivioEaster =
        """{"id":"tivio-eeee0000-0000-4000-8000-000000000003","title":"Ostern",""" +
            """"focusGlowEnabled":false,"pinToTop":false,"viewMode":"TABBED_GRID","showAllTab":true,""" +
            """"folders":[{"id":"tivio-ffff0000-0000-4000-8000-000000000004","title":"Osterfilme",""" +
            """"tileShape":"POSTER","hideTitle":false,"focusGifEnabled":false,""" +
            """"sources":[{"provider":"addon","addonId":"org.tivio.sources","type":"movie",""" +
            """"catalogId":"tivio-coll-ffff0000-0000-4000-8000-000000000004"}],""" +
            """"catalogSources":[{"addonId":"org.tivio.sources","type":"movie",""" +
            """"catalogId":"tivio-coll-ffff0000-0000-4000-8000-000000000004"}]}]}"""

    private fun userCollectionJson(id: String, title: String): String =
        """{"id":"$id","title":"$title","folders":[{"id":"$id-folder","title":"Folder",""" +
            """"sources":[{"provider":"addon","addonId":"org.tivio.sources","type":"movie","catalogId":"tivio-popular"}]}]}"""

    private fun array(vararg entries: String): JsonArray =
        json.parseToJsonElement("[${entries.joinToString(",")}]").jsonArray

    private fun stateWith(vararg entries: String): CollectionSyncState =
        CollectionSyncState(json).apply { load(array(*entries)) }

    private fun JsonElement.id(): String = jsonObject["id"]!!.jsonPrimitive.content

    // --- Round trip -------------------------------------------------------------------------

    @Test
    fun tivioCollectionRoundTripsByteExact() {
        val state = stateWith(tivioChristmas)

        val exported = state.export()

        assertEquals(json.parseToJsonElement(tivioChristmas), exported.single())
        assertEquals("[$tivioChristmas]", exported.toString())
    }

    @Test
    fun tivioEntryStaysVerbatimWhenUserEntriesChange() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "Mine"))

        assertTrue(state.add(Collection(id = "user-2", title = "New")))
        assertTrue(state.update(state.collections.first { it.id == "user-1" }.copy(title = "Renamed")))
        val exported = state.export()

        assertEquals(json.parseToJsonElement(tivioChristmas), exported[0])
        assertTrue(exported.toString().startsWith("[$tivioChristmas,"))
        assertEquals(listOf("user-1", "user-2"), exported.drop(1).map { it.id() })
        // Exporting again changes nothing.
        assertEquals(exported, state.export())
    }

    @Test
    fun userEntriesKeepTodaysNormalization() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "Mine"))

        val user = state.export()[1].jsonObject

        // Typed defaults are written for user entries, as before.
        assertEquals(JsonPrimitive(true), user["showAllTab"])
        assertTrue(user.containsKey("pinToTop"))
        val folder = user["folders"]!!.jsonArray.single().jsonObject
        assertTrue(folder.containsKey("catalogSources"))
        // ...but never for the Tivio entry.
        val tivio = state.export()[0].jsonObject
        val tivioFolder = tivio["folders"]!!.jsonArray.single().jsonObject
        assertFalse(tivioFolder.containsKey("coverImageUrl"))
        assertFalse(tivioFolder.containsKey("heroBackdropUrl"))
        assertEquals("POSTER", tivioFolder["tileShape"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(false), tivio["focusGlowEnabled"])
    }

    @Test
    fun tivioBlockIsPinnedFirstInTheTypedList() {
        val state = stateWith(userCollectionJson("user-1", "Mine"), tivioChristmas, tivioEaster)

        assertEquals(
            listOf(
                "tivio-9d3c0000-0000-4000-8000-000000000001",
                "tivio-eeee0000-0000-4000-8000-000000000003",
                "user-1",
            ),
            state.collections.map { it.id },
        )
        assertEquals(2, state.tivioCount)
    }

    @Test
    fun undecodableTivioEntryIsHiddenButStillExportedVerbatim() {
        val odd = """{"id":"tivio-odd","folders":"not-a-list","extra":1}"""
        val state = stateWith(odd, userCollectionJson("user-1", "Mine"))

        assertEquals(listOf("user-1"), state.collections.map { it.id })
        assertEquals(json.parseToJsonElement(odd), state.export()[0])
    }

    // --- Read-only guards --------------------------------------------------------------------

    @Test
    fun tivioCollectionsCannotBeAddedEditedDeletedOrMoved() {
        val state = stateWith(tivioChristmas, tivioEaster, userCollectionJson("user-1", "A"), userCollectionJson("user-2", "B"))
        val tivio = state.collections.first()
        val before = state.export()

        assertFalse(state.add(Collection(id = "tivio-new", title = "Fake")))
        assertFalse(state.update(tivio.copy(title = "Changed")))
        assertFalse(state.remove(tivio.id))
        assertFalse(state.move(0, 1)) // inside the Tivio block
        assertFalse(state.move(0, 3)) // Tivio entry out of the block
        assertFalse(state.move(2, 0)) // user entry into the block
        assertFalse(state.move(3, 1))

        assertEquals(before, state.export())
    }

    @Test
    fun userCollectionsMoveBelowTheTivioBlock() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"), userCollectionJson("user-2", "B"))

        assertTrue(state.move(2, 1))

        assertEquals(
            listOf("tivio-9d3c0000-0000-4000-8000-000000000001", "user-2", "user-1"),
            state.collections.map { it.id },
        )
        assertTrue(state.remove("user-1"))
    }

    @Test
    fun setCollectionsKeepsTheTivioBlock() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"))

        state.replaceUserCollections(listOf(Collection(id = "user-9", title = "Z"), Collection(id = "tivio-x", title = "X")))

        assertEquals(listOf("tivio-9d3c0000-0000-4000-8000-000000000001", "user-9"), state.collections.map { it.id })
        assertEquals(json.parseToJsonElement(tivioChristmas), state.export()[0])
    }

    @Test
    fun importDropsTivioEntriesAndKeepsTheCurrentBlock() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"))
        val importedRaw = array(tivioEaster, userCollectionJson("user-5", "Imported"))
        val imported = decodeCollections(json, importedRaw)!!.list

        state.importUserCollections(importedRaw, imported)
        val exported = state.export()

        assertEquals(json.parseToJsonElement(tivioChristmas), exported[0])
        assertEquals(listOf("user-5"), exported.drop(1).map { it.id() })
    }

    // --- Pull / push ---------------------------------------------------------------------------

    @Test
    fun pullWithoutLocalChangesTakesServerTivioBlockAndDoesNotNeedAPush() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"))
        state.onPushSucceeded(state.snapshotForPush())
        val remote = array(tivioEaster, userCollectionJson("user-1", "A"))

        val result = state.applyRemote(remote)

        assertEquals(CollectionRemoteApplyResult.Applied, result)
        assertFalse(state.hasUnpushedLocalChanges)
        val exported = state.export()
        assertEquals(json.parseToJsonElement(tivioEaster), exported[0])
        assertEquals(listOf("user-1"), exported.drop(1).map { it.id() })
        // The same server list again is a no-op.
        assertEquals(CollectionRemoteApplyResult.Unchanged, state.applyRemote(remote))
    }

    @Test
    fun pullThatOnlyRemovesTheTivioBlockDoesNotNeedAPush() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"))
        val snapshot = state.snapshotForPush()
        state.onPushSucceeded(snapshot)

        val result = state.applyRemote(JsonArray(snapshot.json.userEntries()))

        assertEquals(CollectionRemoteApplyResult.Applied, result)
        assertFalse(state.hasUnpushedLocalChanges)
        assertEquals(listOf("user-1"), state.collections.map { it.id })
    }

    @Test
    fun pullKeepsUnpushedUserEditsAndReplacesTheTivioBlock() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"), userCollectionJson("user-2", "B"))
        state.onPushSucceeded(state.snapshotForPush())
        // Local edit that was not pushed yet.
        state.update(state.collections.first { it.id == "user-1" }.copy(title = "Edited locally"))
        state.markLocalChange()
        val remote = array(tivioEaster, userCollectionJson("user-1", "A"), userCollectionJson("user-2", "B"))

        val result = state.applyRemote(remote)

        assertEquals(CollectionRemoteApplyResult.MergedNeedsPush, result)
        assertTrue(state.hasUnpushedLocalChanges)
        val exported = state.export()
        assertEquals(json.parseToJsonElement(tivioEaster), exported[0])
        assertEquals(listOf("user-1", "user-2"), exported.drop(1).map { it.id() })
        assertEquals("Edited locally", exported[1].jsonObject["title"]!!.jsonPrimitive.content)
        assertTrue(exported.none { it.id() == "tivio-9d3c0000-0000-4000-8000-000000000001" })
    }

    @Test
    fun pullWithLocalChangesFollowsServerForUntouchedEntries() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"), userCollectionJson("user-2", "B"))
        state.onPushSucceeded(state.snapshotForPush())
        state.update(state.collections.first { it.id == "user-1" }.copy(title = "Local"))
        state.markLocalChange()
        // Another device renamed user-2 and added user-3.
        val remote = array(
            tivioChristmas,
            userCollectionJson("user-1", "A"),
            userCollectionJson("user-2", "Remote"),
            userCollectionJson("user-3", "Added remotely"),
        )

        state.applyRemote(remote)
        val byId = state.collections.associateBy { it.id }

        assertEquals("Local", byId.getValue("user-1").title)
        assertEquals("Remote", byId.getValue("user-2").title)
        assertEquals("Added remotely", byId.getValue("user-3").title)
    }

    @Test
    fun locallyDeletedEntryStaysDeletedOnMerge() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"), userCollectionJson("user-2", "B"))
        state.onPushSucceeded(state.snapshotForPush())
        state.remove("user-2")
        state.markLocalChange()

        state.applyRemote(array(tivioEaster, userCollectionJson("user-1", "A"), userCollectionJson("user-2", "B")))

        assertEquals(
            listOf("tivio-eeee0000-0000-4000-8000-000000000003", "user-1"),
            state.collections.map { it.id },
        )
    }

    @Test
    fun mergeThatEndsEqualToServerUserEntriesNeedsNoPush() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"))
        state.onPushSucceeded(state.snapshotForPush())
        // Change and change back: still "dirty", but nothing differs from the server.
        state.update(state.collections.first { it.id == "user-1" }.copy(title = "Tmp"))
        state.markLocalChange()
        state.update(state.collections.first { it.id == "user-1" }.copy(title = "A"))
        state.markLocalChange()

        val result = state.applyRemote(array(tivioEaster, userCollectionJson("user-1", "A")))

        assertEquals(CollectionRemoteApplyResult.MergedInSync, result)
        assertFalse(state.hasUnpushedLocalChanges)
    }

    @Test
    fun pushSnapshotEqualToServerIsSkipped() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"))
        val first = state.snapshotForPush()
        state.onPushSucceeded(first)
        state.markLocalChange()

        val second = state.snapshotForPush()

        assertTrue(state.isAlreadyOnServer(second))
        state.onPushSucceeded(second)
        assertFalse(state.hasUnpushedLocalChanges)
    }

    @Test
    fun changeDuringPushKeepsStateDirty() {
        val state = stateWith(tivioChristmas, userCollectionJson("user-1", "A"))
        state.markLocalChange()
        val inFlight = state.snapshotForPush()
        state.add(Collection(id = "user-2", title = "B"))
        state.markLocalChange()

        state.onPushSucceeded(inFlight)

        assertTrue(state.hasUnpushedLocalChanges)
    }

    @Test
    fun replaceTivioBlockUsesPositionOfFirstOldEntryOrFront() {
        val user1 = json.parseToJsonElement(userCollectionJson("user-1", "A"))
        val user2 = json.parseToJsonElement(userCollectionJson("user-2", "B"))
        val oldTivio = json.parseToJsonElement(tivioChristmas)
        val newTivio = json.parseToJsonElement(tivioEaster)

        val inMiddle = CollectionSyncMerge.replaceTivioBlock(JsonArray(listOf(user1, oldTivio, user2)), listOf(newTivio))
        val noneBefore = CollectionSyncMerge.replaceTivioBlock(JsonArray(listOf(user1, user2)), listOf(newTivio))

        assertEquals(JsonArray(listOf(user1, newTivio, user2)), inMiddle)
        assertEquals(JsonArray(listOf(newTivio, user1, user2)), noneBefore)
    }

    // --- Helpers ---------------------------------------------------------------------------

    @Test
    fun tivioIdsAndSourcesAreRecognized() {
        assertTrue(isTivioManagedId("tivio-123"))
        assertFalse(isTivioManagedId("my-tivio-123"))
        assertFalse(isTivioManagedId(null))
        assertTrue(
            isTivioCollectionSource(
                CollectionCatalogSource(addonId = "other", type = "movie", catalogId = "tivio-coll-1"),
            ),
        )
        assertTrue(
            isTivioCollectionSource(
                CollectionCatalogSource(addonId = "org.tivio.sources", type = "movie", catalogId = "x"),
            ),
        )
        assertFalse(
            isTivioCollectionSource(
                CollectionCatalogSource(addonId = "other", type = "movie", catalogId = "top"),
            ),
        )
    }

    @Test
    fun nonTivioUndecodableEntryRejectsTheList() {
        assertNull(decodeCollections(json, array("""{"id":"user-1","folders":"bad"}""")))
    }
}
