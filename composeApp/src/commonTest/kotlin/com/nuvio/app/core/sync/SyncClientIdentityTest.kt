package com.nuvio.app.core.sync

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncClientIdentityTest {
    @Test
    fun generatesTivioPrefixedValidIds() {
        val id = SyncClientIdentity.generateClientId()
        assertTrue(id.startsWith("tivio-mobile-"), id)
        assertTrue(isValidSyncClientId(id), id)
    }

    @Test
    fun keepsAcceptingStoredLegacyNuvioIds() {
        assertTrue(isValidSyncClientId("nuvio-mobile-abcdefghijklmnopqrstuvwxyz012345"))
        assertTrue(isValidSyncClientId("tivio-session-ABC_123-xyz"))
    }

    @Test
    fun rejectsIdsOutsideServerRule() {
        assertFalse(isValidSyncClientId("short-id"))
        assertFalse(isValidSyncClientId("a".repeat(97)))
        assertFalse(isValidSyncClientId("nuvio-mobile-with space-123"))
        assertFalse(isValidSyncClientId("nuvio-mobile-ümlaut-1234567"))
    }
}
