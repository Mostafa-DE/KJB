@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.library.search

import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.phoneLog
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import okio.FileSystem
import okio.Path
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** The iPhone's recent searches, one per process ([recent]), as Android's SearchGraph: `search-history.json` in KJB's folder. */
@HiddenFromObjC
object IosSearch {
    private val lock = SynchronizedObject()
    private var made: Pair<RecentSearches, CoroutineScope>? = null

    /** The process's recent searches; [folder] is asked off the main thread, as they are read. */
    fun recent(folder: () -> Path = { IosHuddleGraph.kjbFolder() }): RecentSearches = synchronized(lock) {
        val (recent, _) = made ?: CoroutineScope(Dispatchers.Default + SupervisorJob() + CoroutineExceptionHandler { _, e -> phoneLog("recent searches failed: ${e::class.simpleName}") }).let { scope ->
            // Left in iCloud backups on purpose: KJB's own backup on Android carries the searches too.
            RecentSearches(OkioRecentSearches(FileSystem.SYSTEM, { folder() / "search-history.json" }, phoneLog), scope) to scope
        }.also { made = it }
        recent
    }

    /** The recent searches let go, so the next [recent] reads the file again: for tests, as the process's live as long as KJB. */
    suspend fun close() {
        synchronized(lock) { made.also { made = null } }?.second?.coroutineContext?.job?.cancelAndJoin()
    }
}
