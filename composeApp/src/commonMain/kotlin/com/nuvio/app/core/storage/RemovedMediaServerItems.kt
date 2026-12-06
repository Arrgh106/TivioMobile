package com.nuvio.app.core.storage

/**
 * Titles of the removed media-server integration (Jellyfin, Emby, Plex, Silo) were stored with ids
 * of the form `srv1:<connection>:<item>`. They were local only and can no longer be opened or
 * played, so saved titles and progress with such ids are hidden and never synced.
 */
internal object RemovedMediaServerItems {
    private const val ID_PREFIX = "srv1:"

    fun isServerId(id: String?): Boolean = id?.startsWith(ID_PREFIX) == true
}
