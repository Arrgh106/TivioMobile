package com.nuvio.app.features.collection

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** SF1 (unpushed state survives a restart), SF2 (edits during a pull are not lost), push backoff. */
class CollectionSyncPersistenceTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val tivio =
        """{"id":"tivio-9d3c0000-0000-4000-8000-000000000001","title":"Weihnachten",""" +
            """"folders":[{"id":"tivio-0b6f0000-0000-4000-8000-000000000002","title":"Weihnachtsfilme",""" +
            """"sources":[{"provider":"addon","addonId":"org.tivio.sources","type":"movie",""" +
            """"catalogId":"tivio-coll-0b6f0000-0000-4000-8000-000000000002"}]}]}"""

    private fun user(id: String, title: String): String =
        """{"id":"$id","title":"$title","folders":[]}"""

    private fun array(vararg entries: String): JsonArray =
        json.parseToJsonElement("[${entries.joinToString(",")}]").jsonArray

    /** Simulates an app restart: payload and meta go through their stored text form. */
    private fun restart(state: CollectionSyncState): CollectionSyncState {
        val storedPayload = state.export().toString()
        val storedMeta = state.syncMeta().encode()
        return CollectionSyncState(json).apply {
            load(json.parseToJsonElement(storedPayload), CollectionSyncMeta.decode(json, storedMeta))
        }
    }

    // --- SF1 -------------------------------------------------------------------------------

    @Test
    fun unpushedEditSurvivesRestartAndIsMergedNotOverwritten() {
        val state = CollectionSyncState(json).apply { load(array(tivio, user("user-1", "A"))) }
        state.onPushSucceeded(state.snapshotForPush())
        state.update(state.collections.first { it.id == "user-1" }.copy(title = "Offline edit"))

        val restarted = restart(state)
        assertTrue(restarted.hasUnpushedLocalChanges)

        // The server still has the old list: before the fix this was "Applied" and the edit was lost.
        val result = restarted.applyRemote(array(tivio, user("user-1", "A")))

        assertEquals(CollectionRemoteApplyResult.MergedNeedsPush, result)
        assertEquals("Offline edit", restarted.collections.first { it.id == "user-1" }.title)
        assertTrue(restarted.hasUnpushedLocalChanges)
    }

    @Test
    fun restartKeepsMergeBaseSoRemoteEditsOfUntouchedEntriesStillWin() {
        val state = CollectionSyncState(json).apply { load(array(user("user-1", "A"), user("user-2", "B"))) }
        state.onPushSucceeded(state.snapshotForPush())
        state.update(state.collections.first { it.id == "user-1" }.copy(title = "Local"))

        val restarted = restart(state)
        restarted.applyRemote(array(user("user-1", "A"), user("user-2", "Remote")))
        val byId = restarted.collections.associateBy { it.id }

        assertEquals("Local", byId.getValue("user-1").title)
        assertEquals("Remote", byId.getValue("user-2").title)
    }

    @Test
    fun cleanStateStaysCleanAcrossRestart() {
        val state = CollectionSyncState(json).apply { load(array(user("user-1", "A"))) }
        state.onPushSucceeded(state.snapshotForPush())

        val restarted = restart(state)

        assertFalse(restarted.hasUnpushedLocalChanges)
        assertEquals(
            CollectionRemoteApplyResult.Applied,
            restarted.applyRemote(array(user("user-1", "Server")))
        )
        assertEquals("Server", restarted.collections.single().title)
    }

    @Test
    fun successfulPushAfterRestartClearsTheStoredFlag() {
        val state = CollectionSyncState(json).apply { load(array(user("user-1", "A"))) }
        state.add(Collection(id = "user-2", title = "B"))
        val restarted = restart(state)

        restarted.onPushSucceeded(restarted.snapshotForPush())

        assertFalse(restarted.hasUnpushedLocalChanges)
        assertFalse(restarted.syncMeta().unpushed)
        assertEquals(restarted.export(), restarted.syncMeta().syncBase)
    }

    @Test
    fun syncMetaRoundTripsAndToleratesGarbage() {
        val base = array(user("user-1", "A"))
        val meta = CollectionSyncMeta(unpushed = true, syncBase = base)

        assertEquals(meta, CollectionSyncMeta.decode(json, meta.encode()))
        assertEquals(
            CollectionSyncMeta(unpushed = false, syncBase = null),
            CollectionSyncMeta.decode(json, CollectionSyncMeta(false, null).encode()),
        )
        assertNull(CollectionSyncMeta.decode(json, null))
        assertNull(CollectionSyncMeta.decode(json, ""))
        assertNull(CollectionSyncMeta.decode(json, "not json"))
        assertNull(CollectionSyncMeta.decode(json, """{"syncBase":[]}"""))
    }

    @Test
    fun userEditsMarkThemselvesAsUnpushed() {
        val state = CollectionSyncState(json).apply { load(array(tivio, user("user-1", "A"), user("user-2", "B"))) }
        fun pushed() = state.onPushSucceeded(state.snapshotForPush())

        pushed(); assertTrue(state.add(Collection(id = "user-3", title = "C"))); assertTrue(state.hasUnpushedLocalChanges)
        pushed(); state.update(state.collections.first { it.id == "user-1" }.copy(title = "X")); assertTrue(state.hasUnpushedLocalChanges)
        pushed(); assertTrue(state.move(2, 1)); assertTrue(state.hasUnpushedLocalChanges)
        pushed(); assertTrue(state.remove("user-3")); assertTrue(state.hasUnpushedLocalChanges)
        pushed(); state.replaceUserCollections(listOf(Collection(id = "user-9", title = "Z"))); assertTrue(state.hasUnpushedLocalChanges)
        pushed(); assertFalse(state.hasUnpushedLocalChanges)
        // Rejected edits (Tivio entries) do not mark anything.
        assertFalse(state.remove("tivio-9d3c0000-0000-4000-8000-000000000001"))
        assertFalse(state.hasUnpushedLocalChanges)
    }

    // --- SF2 -------------------------------------------------------------------------------

    @Test
    fun editRightBeforeAPullIsMergedNotDropped() {
        val state = CollectionSyncState(json).apply { load(array(tivio, user("user-1", "A"))) }
        state.onPushSucceeded(state.snapshotForPush())

        // No separate markLocalChange(): the edit itself must count as unpushed, so a pull
        // that runs right after it (other thread) merges instead of overwriting.
        state.add(Collection(id = "user-2", title = "New"))
        val result = state.applyRemote(array(tivio, user("user-1", "A")))

        assertEquals(CollectionRemoteApplyResult.MergedNeedsPush, result)
        assertEquals(listOf("user-1", "user-2"), state.collections.filterNot { it.isTivioManaged }.map { it.id })
    }

    @Test
    fun concurrentEditsDuringPullsAreNeverLost() = runBlocking {
        val state = CollectionSyncState(json).apply { load(array(tivio, user("user-0", "Base"))) }
        state.onPushSucceeded(state.snapshotForPush())
        val serverLists = listOf(
            array(tivio, user("user-0", "Base")),
            array(user("user-0", "Base")),
            array(tivio, user("user-0", "Base"), user("remote-1", "R")),
        )
        val editCount = 200

        val pulls = launch(Dispatchers.Default) {
            repeat(400) { i -> state.applyRemote(serverLists[i % serverLists.size]) }
        }
        (0 until editCount).map { i ->
            async(Dispatchers.Default) {
                state.add(Collection(id = "edit-$i", title = "E$i"))
                state.export()
            }
        }.awaitAll()
        pulls.join()

        val ids = state.collections.map { it.id }.toSet()
        (0 until editCount).forEach { i -> assertTrue("edit-$i" in ids, "edit-$i was lost") }
        assertTrue(state.hasUnpushedLocalChanges)
        val exportedIds = state.export()
            .mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.content }
            .toSet()
        (0 until editCount).forEach { i -> assertTrue("edit-$i" in exportedIds, "edit-$i missing in export") }
    }

    // --- Push retry ------------------------------------------------------------------------

    @Test
    fun pushRetryBackoffDoublesAndIsCapped() {
        assertEquals(5_000L, pushRetryDelayMs(1))
        assertEquals(10_000L, pushRetryDelayMs(2))
        assertEquals(20_000L, pushRetryDelayMs(3))
        assertEquals(160_000L, pushRetryDelayMs(6))
        assertEquals(300_000L, pushRetryDelayMs(7))
        assertEquals(300_000L, pushRetryDelayMs(50))
        assertEquals(5_000L, pushRetryDelayMs(0))
    }
}
