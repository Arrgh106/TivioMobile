package com.nuvio.app.core.storage

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RemovedMediaServerItemsTest {
    @Test
    fun recognisesIdsOfTheRemovedMediaServers() {
        assertTrue(RemovedMediaServerItems.isServerId("srv1:abc123:item42"))
        assertTrue(RemovedMediaServerItems.isServerId("srv1:abc123:a%3Ab"))
    }

    @Test
    fun keepsOtherIds() {
        listOf(null, "", "tt0133093", "tt0903747:1:2", "tt1:tvdb:102", "tmdb:603", "kitsu:7442", "server:abc", "srv2:x:y")
            .forEach { assertFalse(RemovedMediaServerItems.isServerId(it), it.toString()) }
    }
}
