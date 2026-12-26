package app.lyrify.books

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import app.lyrify.data.SyncedMoves
import app.lyrify.data.keepAside
import app.lyrify.data.writeWithRetries
import app.lyrify.player.Speed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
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
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path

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
            entry.chaptersLeftOut.takeIf { it > 0 }?.let { put(CHAPTERS_LEFT_OUT_KEY, JsonPrimitive(it)) }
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
            chaptersLeftOut = BookState.cappedLeftOut(stored[CHAPTERS_LEFT_OUT_KEY]?.number()?.intOrNull ?: 0),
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
    private const val CHAPTERS_LEFT_OUT_KEY: String = "chaptersLeftOut"
    private const val START_KEY: String = "startMs"
    private const val END_KEY: String = "endMs"
}

/**
 * [BookStorage] over Okio, Android's BookFiles on the iPhone: `books.json` at [file] in a DataStore holding the JSON Android writes; one
 * that is not books at all first copied to [backupDir] ([keepAside]), then started over; a failed write tried again a few
 * times, then false. One per file and process. `syncFile` syncs by path, so [fileSystem]'s paths are FileSystem.SYSTEM's.
 */
internal class OkioBookFiles(
    private val fileSystem: FileSystem,
    file: Path,
    private val backupDir: Path,
    scope: CoroutineScope,
    private val clock: () -> Long,
    sync: (Path) -> Unit,
    private val log: (String) -> Unit,
) : BookStorage {
    private val store = DataStoreFactory.create(
        storage = OkioStorage(SyncedMoves(fileSystem, sync), JsonFile()) { file },
        corruptionHandler = ReplaceFileCorruptionHandler { BookState() },
        scope = scope,
    )

    /** Throws when `books.json` cannot be read: its owner then writes nothing over it. */
    override suspend fun load(): BookState = store.data.first()

    override suspend fun save(state: BookState): Boolean =
        writeWithRetries(onFailure = { log("books not written: ${it::class.simpleName}") }) { store.updateData { state } }

    /** The JSON in the file, as BookStateSerializer reads and writes it on Android. */
    private inner class JsonFile : OkioSerializer<BookState> {
        override val defaultValue: BookState = BookState()

        override suspend fun readFrom(source: BufferedSource): BookState {
            val bytes = source.readByteArray()
            val text = bytes.decodeToString()
            // Not corrupt: left as it is for the newer KJB, never started over (an IOException, not a CorruptionException).
            if (BooksJson.fromNewer(text)) throw IOException("books from a newer schema")
            return BooksJson.decode(text) { log("books: $it entries this version cannot read left out") }
                ?: throw CorruptionException("Unreadable books, kept as ${keepAside(fileSystem, backupDir, "books", bytes, clock, log)}")
        }

        override suspend fun writeTo(t: BookState, sink: BufferedSink) {
            sink.write(BooksJson.encode(t).encodeToByteArray())
        }
    }
}
