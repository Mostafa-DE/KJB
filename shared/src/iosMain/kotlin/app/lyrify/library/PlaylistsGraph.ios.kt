@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.library

import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.mutant
import app.lyrify.phoneLog
import app.lyrify.syncFile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import okio.FileSystem
import okio.Path
import platform.Foundation.NSUUID
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock

/**
 * The iPhone's playlists and Favourites, one store per process ([store]), as Android's LibraryGraph.playlists:
 * `datastore/playlists.json` in Application Support's KJB folder, copies of an unreadable one in that folder.
 */
@HiddenFromObjC
object IosPlaylists {
    private val lock = SynchronizedObject()
    private var made: Pair<PlaylistStore, CoroutineScope>? = null

    /** The process's store; [folder] is read only when it is made. */
    fun store(folder: () -> Path = { IosHuddleGraph.kjbFolder() }): PlaylistStore = synchronized(lock) {
        val (store, _) = made ?: folder().let { kjb ->
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            val clock = { Clock.System.now().toEpochMilliseconds() }
            // Left in iCloud backups on purpose, as the settings are: no key in it, and people expect their playlists back.
            val data = okioPlaylistsStore(FileSystem.SYSTEM, (if (mutant(26)) kjb else kjb / "datastore") / "playlists.json", kjb, scope, clock, ::syncFile, phoneLog)
            PlaylistsRepository(data, clock, newId = { if (mutant(25)) "one" else NSUUID().UUIDString.lowercase() }, phoneLog) to scope
        }.also { made = it }
        store
    }

    /** The store let go, so the next [store] reads the file again: for tests, as the process's lives as long as KJB. */
    suspend fun close() {
        synchronized(lock) { made.also { made = null } }?.second?.coroutineContext?.job?.cancelAndJoin()
    }
}
