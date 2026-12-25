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
import kotlinx.coroutines.flow.Flow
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
    private var made: Pair<OkioSettingsFiles, CoroutineScope>? = null

    /** The process's store, in this launch's folder ([IosHuddleGraph.launchFolder]); [folder] is read only when it is made. */
    fun store(folder: () -> Path = { IosHuddleGraph.launchFolder() }): SettingsStore = files(folder)

    /** The process's store's settings once its file could be read ([OkioSettingsFiles.read]): what setup waits on (U1g). */
    fun read(): Flow<Settings> = files { IosHuddleGraph.launchFolder() }.read

    /** The process's settings as their file has them at once ([OkioSettingsFiles.now]), so KJB opens in the look they say. */
    fun now(): Settings? = files { IosHuddleGraph.launchFolder() }.now()

    private fun files(folder: () -> Path): OkioSettingsFiles = synchronized(lock) {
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
