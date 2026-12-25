@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.books

import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.SongRef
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
 * The iPhone's books, one store per process ([store]) and one reader of their chapters ([chapters]), as Android's BooksGraph:
 * `datastore/books.json` in this launch's folder ([IosHuddleGraph.launchFolder]), copies of an unreadable one in that folder.
 */
@HiddenFromObjC
object IosBooks {
    private val lock = SynchronizedObject()
    private var made: Made? = null

    private class Made(val store: BookStore, val chapters: BookChapters, val scope: CoroutineScope)

    /** Reads the chapters in a file of KJB's own songs. */
    val reader: ChapterReader = FileChapters({ IosLibraryGraph.graph().source.fileOf(SongRef(it)) }, phoneLog)

    /** The process's store. */
    fun store(): BookStore = made().store

    /** The process's store; [folder] is read only when it is made. */
    fun store(folder: () -> Path): BookStore = made(folder).store

    /** The single files' chapters, read by [reader] and kept in `books.json`. */
    fun chapters(): BookChapters = made().chapters

    private fun made(folder: () -> Path = { IosHuddleGraph.launchFolder() }): Made = synchronized(lock) {
        made ?: folder().let { kjb ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> phoneLog("books work failed: ${e::class.simpleName}") })
            val files = OkioBookFiles(FileSystem.SYSTEM, kjb / "datastore" / "books.json", kjb, scope + Dispatchers.IO, { Clock.System.now().toEpochMilliseconds() }, ::syncFile, phoneLog)
            val store = BookStore(files, scope, phoneLog)
            Made(store, BookChapters(store, reader, scope, phoneLog), scope)
        }.also { made = it }
    }

    /**
     * The store and the reader of its chapters let go, so the next [store] or [chapters] makes both and reads the file again,
     * the job over once their work is, on the main queue: for tests, as KJB keeps both as long as it runs.
     */
    fun close(): Job? = synchronized(lock) { made.also { made = null } }?.scope?.coroutineContext?.job?.also { it.cancel() }
}
