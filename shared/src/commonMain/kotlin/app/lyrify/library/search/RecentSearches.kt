package app.lyrify.library.search

import app.lyrify.data.STARTED_OVER_SUFFIX
import app.lyrify.data.writeSynced
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okio.FileSystem
import okio.IOException
import okio.Path
import kotlin.concurrent.Volatile

/** How many recent searches Search keeps. */
const val MAX_RECENT_SEARCHES: Int = 8

/**
 * [recent] after a search for [query]: it first, as typed but trimmed, without an earlier one of the same words (case
 * and accents aside), at most [MAX_RECENT_SEARCHES]. Blank words change nothing.
 */
fun withSearch(recent: List<String>, query: String): List<String> {
    val words = query.trim().takeIf(String::isNotEmpty) ?: return recent
    val same = fold(words)
    return (listOf(words) + recent.filterNot { fold(it) == same }).take(MAX_RECENT_SEARCHES)
}

/** [recent] without [query]: its "×". */
fun withoutSearch(recent: List<String>, query: String): List<String> = recent.filterNot { it == query }

/**
 * The stored form of the recent searches: JSON with a version, read leniently. Keys this version does not know are
 * ignored, an entry that is not text, or is blank, or repeats an earlier one is left out, and only the newest
 * [MAX_RECENT_SEARCHES] are kept. Only text that is not a JSON object at all is unreadable.
 */
object RecentSearchesJson {
    const val VERSION: Int = 1

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(searches: List<String>): String = json.encodeToString(
        JsonObject.serializer(),
        JsonObject(mapOf(VERSION_KEY to JsonPrimitive(VERSION), SEARCHES_KEY to JsonArray(searches.map(::JsonPrimitive)))),
    )

    /** The searches in [text], the newest first; null when it is not a JSON object. */
    fun decode(text: String): List<String>? {
        val root = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        val stored = (root[SEARCHES_KEY] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }
        return stored.asReversed().fold(emptyList<String>(), ::withSearch)
    }

    private const val VERSION_KEY: String = "version"
    private const val SEARCHES_KEY: String = "searches"
}

/** The file the recent searches are in, written whole or not at all. Blocking. */
interface RecentSearchesFile {
    /**
     * Whether the file was read, or there is none: false while the one there cannot be, until a save writes over it, so
     * a backup leaves the searches out rather than keep none.
     */
    val readable: Boolean

    /** The searches stored, the newest first; none when there is no file, or it cannot be read. */
    fun load(): List<String>

    /** False when they could not be written; the file before stays then. */
    fun save(searches: List<String>): Boolean

    companion object {
        /** The file's started-over note, beside it: a backup leaves the searches out while it is there. */
        const val NOTE: String = "search-history"
    }
}

/**
 * The iPhone's [RecentSearchesFile], over Okio: what Android's RecentSearchesStore does. [at] is asked where the file is
 * on the first read or write, on its thread: [RecentSearches] reads and writes off the main thread.
 */
internal class OkioRecentSearches(private val fileSystem: FileSystem, at: () -> Path, private val log: (String) -> Unit) : RecentSearchesFile {
    private val file: Path by lazy(at)

    @Volatile
    override var readable: Boolean = false
        private set

    override fun load(): List<String> {
        val text = try {
            readable = !fileSystem.exists(file)
            if (readable) return emptyList()
            fileSystem.read(file) { readUtf8() }
        } catch (e: IOException) {
            log("recent searches: not readable (${e::class.simpleName}), starting over")
            return emptyList()
        }
        val searches = RecentSearchesJson.decode(text) ?: return emptyList<String>().also {
            try {
                writeSynced(fileSystem, checkNotNull(file.parent) / "${RecentSearchesFile.NOTE}$STARTED_OVER_SUFFIX", ByteArray(0))
                log("recent searches: stored file unreadable (${text.length} chars), starting over")
                save(emptyList())
            } catch (e: IOException) {
                log("recent searches: stored file unreadable (${text.length} chars), starting over, no note made (${e::class.simpleName})")
            }
        }
        readable = true
        return searches
    }

    override fun save(searches: List<String>): Boolean {
        val aside = checkNotNull(file.parent) / "${file.name}.tmp"
        return try {
            fileSystem.createDirectories(checkNotNull(file.parent))
            writeSynced(fileSystem, aside, RecentSearchesJson.encode(searches).encodeToByteArray())
            fileSystem.atomicMove(aside, file)
            readable = true
            true
        } catch (e: IOException) {
            try {
                fileSystem.delete(aside, mustExist = false)
            } catch (_: IOException) {
                // safe: the write already failed and is logged below; a leftover is written over next time
            }
            log("recent searches: not written (${e::class.simpleName})")
            false
        }
    }
}

/**
 * Search's recent searches, read once from [store] on [io], then changed in the order asked and written after each
 * change. Built once per process: SearchGraph on Android, IosSearch on the iPhone.
 */
class RecentSearches(private val store: RecentSearchesFile, scope: CoroutineScope, private val io: CoroutineDispatcher = Dispatchers.IO) {
    private val _state = MutableStateFlow<List<String>?>(null)

    /** The newest first; null until the stored ones are read. */
    val state: StateFlow<List<String>?> = _state.asStateFlow()

    /** Whether the stored ones were read ([RecentSearchesFile.readable]), for a backup. */
    val readable: Boolean get() = store.readable

    /** A change, and for one that counts only once stored (a restore's), where to say whether it was. */
    private class Change(val apply: (List<String>) -> List<String>, val stored: CompletableDeferred<Boolean>? = null)

    private val changes = Channel<Change>(Channel.UNLIMITED)

    init {
        scope.launch {
            var searches = withContext(io) { store.load() }
            _state.value = searches
            for (change in changes) {
                val changed = change.apply(searches)
                // A restore's writes even when the list is the same: a search whose write failed left the file behind it.
                if (changed == searches && change.stored == null) continue
                if (change.stored == null) {
                    searches = changed
                    _state.value = changed
                    withContext(io) { store.save(changed) }
                } else {
                    val saved = withContext(io) { store.save(changed) }
                    if (saved) {
                        searches = changed
                        _state.value = changed
                    }
                    change.stored.complete(saved)
                }
            }
        }
    }

    /** The search for [query] goes first: the keyboard's search key, or a result tapped. */
    fun add(query: String) {
        changes.trySend(Change({ withSearch(it, query) }))
    }

    fun remove(query: String) {
        changes.trySend(Change({ withoutSearch(it, query) }))
    }

    /**
     * A backup's [searches] (the newest first) added to the recent ones not there yet, in one write: they count only
     * once stored, and false leaves the recent searches as they were.
     */
    suspend fun addAll(searches: List<String>): Boolean {
        val stored = CompletableDeferred<Boolean>()
        changes.trySend(Change({ now -> searches.filterNot { it in now }.asReversed().fold(now, ::withSearch) }, stored))
        return stored.await()
    }
}
