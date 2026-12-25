@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.books

import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.IosLibraryGraph
import app.lyrify.phoneLog
import app.lyrify.syncFile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.plus
import okio.FileSystem
import okio.Path
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock

/**
 * The iPhone's books, one store per process ([store]), as Android's BooksGraph: `datastore/books.json` in Application
 * Support's KJB folder, copies of an unreadable one in that folder.
 */
@HiddenFromObjC
object IosBooks {
    private val lock = SynchronizedObject()
    private var made: Pair<BookStore, CoroutineScope>? = null
    private var chapters: BookChapters? = null

    /** The process's store; [folder] is read only when it is made. */
    fun store(folder: () -> Path = { IosHuddleGraph.launchFolder() }): BookStore = synchronized(lock) { made(folder).first }

    /** The single files' chapters, read by KJB and kept in `books.json`, as Android's BooksGraph.chapters. */
    fun chapters(): BookChapters = synchronized(lock) {
        chapters ?: made { IosHuddleGraph.launchFolder() }.let { (store, scope) -> BookChapters(store, FileChapters(phoneLog) { IosLibraryGraph.graph().source.fileOf(it) }, scope, phoneLog) }.also { chapters = it }
    }

    private fun made(folder: () -> Path): Pair<BookStore, CoroutineScope> =
        made ?: folder().let { kjb ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> phoneLog("books work failed: ${e::class.simpleName}") })
            val files = OkioBookFiles(FileSystem.SYSTEM, kjb / "datastore" / "books.json", kjb, scope + Dispatchers.IO, { Clock.System.now().toEpochMilliseconds() }, ::syncFile, phoneLog)
            BookStore(files, scope, phoneLog) to scope
        }.also { made = it }

    /**
     * The store let go, so the next [store] reads the file again, the job over once its work is, on the main queue: for tests,
     * as the process's lives as long as KJB.
     */
    fun close(): Job? = synchronized(lock) {
        chapters = null
        made.also { made = null }
    }?.second?.coroutineContext?.job?.also { it.cancel() }
}
