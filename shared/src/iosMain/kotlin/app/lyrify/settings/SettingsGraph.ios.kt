@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.settings

import app.lyrify.huddle.IosHuddleGraph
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
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock

/**
 * The iPhone's settings, one store per process ([store]), as Android's SettingsFile: `datastore/settings.json` in
 * Application Support's KJB folder, copies of an unreadable one in that folder.
 */
@HiddenFromObjC
object IosSettings {
    private val lock = SynchronizedObject()
    private var made: Pair<SettingsStore, CoroutineScope>? = null

    /** The process's store; [folder] is read only when it is made. */
    fun store(folder: () -> Path = { IosHuddleGraph.kjbFolder() }): SettingsStore = synchronized(lock) {
        val (store, _) = made ?: folder().let { kjb ->
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            // Left in iCloud backups on purpose: the settings hold no key, and people expect them back on a new iPhone.
            OkioSettingsFiles(FileSystem.SYSTEM, kjb / "datastore" / "settings.json", kjb, scope, { Clock.System.now().toEpochMilliseconds() }, ::syncFile, phoneLog) to scope
        }.also { made = it }
        store
    }

    /** The store let go, so the next [store] reads the file again: for tests, as the process's lives as long as KJB. */
    suspend fun close() {
        synchronized(lock) { made.also { made = null } }?.second?.coroutineContext?.job?.cancelAndJoin()
    }
}

internal val songsFolder = "/Documents"
