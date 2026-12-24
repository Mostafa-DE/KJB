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
import app.lyrify.library.Song
import app.lyrify.logFailures
import app.lyrify.player.Speed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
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
 * The stored form of [BookState]: a schema version, the books, and the marks. Read leniently, as `song-state.json` is:
 * unknown keys are ignored, and each book and each chapter is read on its own, so one this version cannot read is left
 * out and counted. Only text that is not a JSON object at all is not books.
 */
object BooksJson {
    const val SCHEMA_VERSION: Int = 1

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(state: BookState): String = json.encodeToString(
        JsonObject.serializer(),
        JsonObject(
            mapOf(
                SCHEMA_VERSION_KEY to JsonPrimitive(SCHEMA_VERSION),
                BOOKS_KEY to JsonArray(state.books.values.map(::entry)),
                MARKS_KEY to JsonObject(
                    mapOf(
                        SONGS_KEY to strings(state.marks.songs),
                        FOLDERS_KEY to strings(state.marks.folders),
                        NOT_SONGS_KEY to strings(state.marks.notSongs),
                        NOT_FOLDERS_KEY to strings(state.marks.notFolders),
                    ),
                ),
            ),
        ),
    )

    /**
     * The state in [text]; null when it is not a JSON object, or is from a newer schema ([fromNewer]). [onDropped] hears
     * how many entries were left out; each list of marks is capped at [BookState.MAX_MARKS].
     */
    fun decode(text: String, onDropped: (Int) -> Unit = {}): BookState? {
        val root = root(text) ?: return null
        if (newer(root)) return null
        var dropped = 0
        val books = linkedMapOf<String, BookEntry>()
        (root[BOOKS_KEY] as? JsonArray).orEmpty().forEach { element ->
            val entry = entry(element) { dropped++ }
            if (entry == null || entry.id in books) dropped++ else books[entry.id] = entry
        }
        val marks = root[MARKS_KEY] as? JsonObject
        fun set(key: String): Set<String> {
            val read = (marks?.get(key) as? JsonArray).orEmpty().mapNotNullTo(LinkedHashSet()) { it.text()?.takeIf(String::isNotEmpty) ?: null.also { dropped++ } }
            dropped += (read.size - BookState.MAX_MARKS).coerceAtLeast(0)
            return read.take(BookState.MAX_MARKS).toCollection(LinkedHashSet())
        }
        val state = BookState(BookState.keepNewest(books), BookMarks(set(SONGS_KEY), set(FOLDERS_KEY), set(NOT_SONGS_KEY), set(NOT_FOLDERS_KEY)))
        if (dropped > 0) onDropped(dropped)
        return state
    }

    /** Whether [text] holds books of a schema newer than this KJB reads: a newer KJB's, never read or written over. */
    fun fromNewer(text: String): Boolean = root(text)?.let(::newer) == true

    private fun root(text: String): JsonObject? = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

    private fun newer(root: JsonObject): Boolean = (root[SCHEMA_VERSION_KEY]?.number()?.intOrNull ?: SCHEMA_VERSION) > SCHEMA_VERSION

    /** One book in its stored form: as backup/ writes it too. */
    fun entry(entry: BookEntry): JsonObject = JsonObject(
        buildMap {
            put(ID_KEY, JsonPrimitive(entry.id))
            put(TITLE_KEY, JsonPrimitive(entry.title))
            entry.author?.let { put(AUTHOR_KEY, JsonPrimitive(it)) }
            put(PARTS_KEY, strings(entry.parts))
            put(PART_INDEX_KEY, JsonPrimitive(entry.place.partIndex))
            put(POSITION_KEY, JsonPrimitive(entry.place.positionMs))
            entry.partPath?.let { put(PART_PATH_KEY, JsonPrimitive(it)) }
            entry.speed?.let { put(SPEED_KEY, JsonObject(mapOf(SPEED_KEY to JsonPrimitive(it.speed), KEEP_PITCH_KEY to JsonPrimitive(it.keepPitch), SEMITONES_KEY to JsonPrimitive(it.semitones)))) }
            entry.lastPlayedAt?.let { put(LAST_PLAYED_KEY, JsonPrimitive(it)) }
            put(FINISHED_KEY, JsonPrimitive(entry.finished))
            entry.chapters?.let { chapters -> put(CHAPTERS_KEY, JsonArray(chapters.map(::chapter))) }
            entry.chaptersStamp?.let { put(CHAPTERS_STAMP_KEY, JsonPrimitive(it)) }
        },
    )

    /** One stored book, read leniently; null without an id and a title. [onDropped] hears each chapter left out. */
    fun entry(element: JsonElement, onDropped: () -> Unit = {}): BookEntry? {
        val stored = element as? JsonObject ?: return null
        val id = stored[ID_KEY]?.text()?.takeIf(String::isNotEmpty) ?: return null
        val title = stored[TITLE_KEY]?.text() ?: return null
        val chapters = (stored[CHAPTERS_KEY] as? JsonArray)?.mapNotNull { chapter(it) ?: null.also { onDropped() } }
        return BookEntry(
            id = id,
            title = title.take(BookState.MAX_TITLE),
            author = stored[AUTHOR_KEY]?.text()?.take(BookState.MAX_TITLE),
            parts = (stored[PARTS_KEY] as? JsonArray).orEmpty().mapNotNull { it.text()?.takeIf(String::isNotEmpty) }.take(BookState.MAX_PARTS),
            place = BookPlace(stored[PART_INDEX_KEY]?.number()?.intOrNull?.coerceAtLeast(0) ?: 0, stored[POSITION_KEY]?.number()?.longOrNull?.coerceAtLeast(0) ?: 0),
            partPath = stored[PART_PATH_KEY]?.text()?.takeIf(String::isNotEmpty),
            speed = (stored[SPEED_KEY] as? JsonObject)?.let(::speed),
            lastPlayedAt = stored[LAST_PLAYED_KEY]?.number()?.longOrNull?.takeIf { it > 0 },
            finished = stored[FINISHED_KEY]?.number()?.booleanOrNull ?: false,
            chapters = chapters?.let(BookState::capped),
            chaptersStamp = stored[CHAPTERS_STAMP_KEY]?.text(),
        )
    }

    private fun chapter(chapter: Chapter): JsonObject = JsonObject(
        buildMap {
            put(START_KEY, JsonPrimitive(chapter.startMs))
            put(END_KEY, JsonPrimitive(chapter.endMs))
            chapter.title?.let { put(TITLE_KEY, JsonPrimitive(it)) }
        },
    )

    private fun chapter(element: JsonElement): Chapter? {
        val stored = element as? JsonObject ?: return null
        val start = stored[START_KEY]?.number()?.longOrNull?.takeIf { it >= 0 } ?: return null
        val end = stored[END_KEY]?.number()?.longOrNull?.takeIf { it >= start } ?: return null
        return Chapter(start, end, stored[TITLE_KEY]?.text())
    }

    /** A speed, each field its default when it cannot be used. */
    private fun speed(stored: JsonObject): Speed {
        val d = Speed()
        return Speed(
            speed = stored[SPEED_KEY]?.number()?.floatOrNull?.takeIf { it.isFinite() } ?: d.speed,
            keepPitch = stored[KEEP_PITCH_KEY]?.number()?.booleanOrNull ?: d.keepPitch,
            semitones = stored[SEMITONES_KEY]?.number()?.intOrNull ?: d.semitones,
        ).normalised()
    }

    private fun strings(values: Collection<String>): JsonArray = JsonArray(values.map(::JsonPrimitive))

    private fun JsonElement.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** A primitive that is not a string: a number or a boolean as written. */
    private fun JsonElement.number(): JsonPrimitive? = (this as? JsonPrimitive)?.takeUnless { it.isString }

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

    private const val SCHEMA_VERSION_KEY: String = "schemaVersion"
    private const val BOOKS_KEY: String = "books"
    private const val MARKS_KEY: String = "marks"
    private const val SONGS_KEY: String = "songs"
    private const val FOLDERS_KEY: String = "folders"
    private const val NOT_SONGS_KEY: String = "notSongs"
    private const val NOT_FOLDERS_KEY: String = "notFolders"
    private const val ID_KEY: String = "id"
    private const val TITLE_KEY: String = "title"
    private const val AUTHOR_KEY: String = "author"
    private const val PARTS_KEY: String = "parts"
    private const val PART_INDEX_KEY: String = "partIndex"
    private const val POSITION_KEY: String = "positionMs"
    private const val PART_PATH_KEY: String = "partPath"
    private const val SPEED_KEY: String = "speed"
    private const val KEEP_PITCH_KEY: String = "keepPitch"
    private const val SEMITONES_KEY: String = "semitones"
    private const val LAST_PLAYED_KEY: String = "lastPlayedAt"
    private const val FINISHED_KEY: String = "finished"
    private const val CHAPTERS_KEY: String = "chapters"
    private const val CHAPTERS_STAMP_KEY: String = "chaptersStamp"
    private const val START_KEY: String = "startMs"
    private const val END_KEY: String = "endMs"
}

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
