package com.nuvio.app.features.collection

import com.nuvio.app.features.home.PosterShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Sync round trips with the production JSON configuration ([CollectionsJson]). */
class CollectionNullFieldsSyncTest {
    private val json = CollectionsJson

    private val tivioWithNulls =
        """{"id":"tivio-6f1c2a8e-0000-4000-8000-000000000001","title":"Streamingdienste",""" +
            """"pinToTop":false,"viewMode":"HOME","showAllTab":true,""" +
            """"folders":[{"id":"tivio-6f1c2a8e-0000-4000-8000-0000000000a1","title":"Netflix",""" +
            """"tileShape":null,"tileColor":"#E50914","hideTitle":null,"focusGifEnabled":false,""" +
            """"sources":[{"provider":"addon","addonId":"org.tivio.sources","type":"movie",""" +
            """"catalogId":"tivio-collrow-6f1c2a8e-0000-4000-8000-0000000001a1","title":"Filme"}]}]}"""

    private val userWithNulls =
        """{"id":"user-1","title":"Mine","pinToTop":null,"folders":[{"id":"user-1-folder",""" +
            """"title":"Folder","tileShape":null,"sources":[{"provider":"addon",""" +
            """"addonId":"org.tivio.sources","type":"movie","catalogId":"tivio-popular"}]}]}"""

    private fun array(vararg entries: String): JsonArray =
        json.parseToJsonElement("[${entries.joinToString(",")}]").jsonArray

    @Test
    fun tivioEntryWithNullsIsShownAndComesBackByteIdentical() {
        val state = CollectionSyncState(json).apply { load(array(tivioWithNulls)) }

        val tivio = state.collections.single()
        assertTrue(tivio.opensFoldersAsServiceHome)
        val folder = tivio.folders.single()
        assertEquals(PosterShape.Poster, folder.posterShape)
        assertEquals("#E50914", folder.tileColor)
        assertFalse(folder.hideTitle)

        assertEquals("[$tivioWithNulls]", state.export().toString())
        assertEquals("[$tivioWithNulls]", state.snapshotForPush().json.toString())
    }

    @Test
    fun userEntryWithNullsConvergesAfterOnePush() {
        val state = CollectionSyncState(json).apply { load(array(tivioWithNulls, userWithNulls)) }

        val pushed = state.snapshotForPush()
        // The user entry is normalised (defaults written), the Tivio entry stays verbatim.
        assertEquals(json.parseToJsonElement(tivioWithNulls), pushed.json[0])
        val userFolder = pushed.json[1].jsonObject["folders"]!!.jsonArray.single().jsonObject
        assertEquals("poster", userFolder["tileShape"]!!.jsonPrimitive.content)
        assertFalse(userFolder.containsKey("tileColor"))
        assertEquals("false", pushed.json[1].jsonObject["pinToTop"]!!.jsonPrimitive.content)

        state.onPushSucceeded(pushed)
        // The server now holds the normalised list: pulling it back changes nothing, and the next
        // export is identical (no endless push loop).
        assertEquals(CollectionRemoteApplyResult.Unchanged, state.applyRemote(pushed.json))
        assertEquals(pushed.json, state.export())
        assertEquals(pushed.json, state.snapshotForPush().json)
    }
}
