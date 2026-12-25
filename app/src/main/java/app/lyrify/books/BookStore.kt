package app.lyrify.books

import android.content.Context
import android.util.Log
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import app.lyrify.LOG_TAG
import app.lyrify.data.StartedOver
import app.lyrify.data.writeWithRetries
import app.lyrify.logFailures
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption

// `books.json`: what KJB keeps per book (its place, its speed, finished, when it last played, a single file's chapters as
// read) and the user's "Mark as book" and "Not a book", apart from `song-state.json`, so a book never loses its place to
// Remember my place's settings or caps. Research: handoff/audiobook-research.md, section 6.

/**
 * [BookStorage] on its DataStore, written on change. A read that fails (the disk, or books from a newer KJB) throws, so
 * [BookStore] keeps nothing it read and writes nothing over the file; a file that is not books at all is kept aside
 * first and starts over ([BookStateSerializer]).
 */
class BookFiles internal constructor(
    private val store: DataStore<BookState>,
    private val io: CoroutineDispatcher,
    private val log: (String) -> Unit,
) : BookStorage {
    override suspend fun load(): BookState = withContext(io) { store.data.first() }

    override suspend fun save(state: BookState): Boolean =
        writeWithRetries(onFailure = { log("books not written: ${it.javaClass.simpleName}") }) { store.updateData { state } }
}

internal class BookStateSerializer(private val backupDir: File, private val clock: () -> Long, private val log: (String) -> Unit) : Serializer<BookState> {
    override val defaultValue: BookState = BookState()

    override suspend fun readFrom(input: InputStream): BookState {
        val bytes = input.readBytes()
        val text = bytes.decodeToString()
        // Not corrupt: left as it is for the newer KJB, never started over (an IOException, not a CorruptionException).
        if (BooksJson.fromNewer(text)) throw IOException("books from a newer schema")
        return BooksJson.decode(text) { log("books: $it entries this version cannot read left out") }
            ?: throw CorruptionException("Unreadable books, kept as ${keep(bytes)}")
    }

    override suspend fun writeTo(t: BookState, output: OutputStream) {
        output.write(BooksJson.encode(t).encodeToByteArray())
    }

    /** The newest unreadable file only, kept in [backupDir] before the store starts over. */
    private fun keep(bytes: ByteArray): String {
        StartedOver(backupDir, NOTE).mark()
        val copies = backupDir.listFiles().orEmpty().filter { it.name.startsWith(BACKUP_PREFIX) && it.name.endsWith(BACKUP_SUFFIX) }
        copies.firstOrNull { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }?.let { return it.name }
        val copy = File(backupDir, "$BACKUP_PREFIX${clock()}$BACKUP_SUFFIX")
        Files.write(copy.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
        log("books unreadable: kept as ${copy.name} (${bytes.size} bytes), starting over")
        copies.forEach { old ->
            try {
                Files.deleteIfExists(old.toPath())
            } catch (e: IOException) {
                log("books: old copy ${old.name} not removed: ${e.javaClass.simpleName}")
            }
        }
        return copy.name
    }

    companion object {
        /** Its [StartedOver] note's name. */
        const val NOTE: String = "books"
        private const val BACKUP_PREFIX: String = "books-corrupt-"
        private const val BACKUP_SUFFIX: String = ".json"
    }
}

/** The books' DataStore at [file]: one per file and process. */
internal fun booksStore(file: File, backupDir: File, scope: CoroutineScope, clock: () -> Long, log: (String) -> Unit): DataStore<BookState> =
    DataStoreFactory.create(
        serializer = BookStateSerializer(backupDir, clock, log),
        corruptionHandler = ReplaceFileCorruptionHandler { BookState() },
        scope = scope,
        produceFile = { file },
    )

/** The books' objects, built by hand, one of each per process. */
object BooksGraph {
    private var store: BookStore? = null
    private var chapters: BookChapters? = null

    /** `books.json` in app-private `files/datastore/`, a copy of an unreadable one in `files`. */
    @Synchronized
    fun store(context: Context): BookStore = store ?: run {
        val app = context.applicationContext
        val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
        val files = booksStore(app.dataStoreFile("books.json"), app.filesDir, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis, log)
        BookStore(BookFiles(files, Dispatchers.IO, log), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures), log)
    }.also { store = it }

    /** The single files' chapters, read by Media3 and kept in `books.json`. */
    @Synchronized
    fun chapters(context: Context): BookChapters = chapters ?: run {
        val app = context.applicationContext
        val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
        BookChapters(store(app), Media3Chapters(app, log), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures), log)
    }.also { chapters = it }
}
