package app.lyrify.reading

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.SecureRandom
import app.lyrify.books.BookState
import app.lyrify.books.BooksGraph
import app.lyrify.dupes.AudioFile
import app.lyrify.dupes.ContentHasher
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.player.PlayerExtras
import app.lyrify.player.SongState
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.StatsGraph
import app.lyrify.tags.lookup.AndroidImageCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

// S1's mirror (lyrify-bench handoff/readalong/reader-design-r12a.md 9.2, before A10): at each Ready library read it
// copies `books.json`'s places and finished, `song-state.json`'s book-part bookmarks and the book log's plays onto the
// records, as this device's writes. Those files stay the player's own until S7 moves them.

/**
 * What one pass reads: the [library], `books.json` and `song-state.json` once read (null until then, or when unreadable:
 * their part waits), each part path's content key as keyed so far ([keys]), each stored part's last known [paths], what
 * is [onDisk], this device's Conflict [picks], the book log's [plays] (null when unreadable), when S1 first ran here
 * ([since]: plays before it become one session a day per part file) and the phone's [zone].
 */
data class MirrorInput(
    val library: LibraryState,
    val books: BookState?,
    val songs: SongState?,
    val keys: Map<String, String>,
    val paths: Map<Pair<ShelfId, String>, List<String>>,
    val onDisk: (String) -> Boolean,
    val picks: Map<Pair<String, ShelfId>, Boolean>,
    val plays: List<LoggedPlay>?,
    val since: Long,
    val zone: ZoneId,
)

/** A pass: the library read with the shelf as the pass left it, and the survivors of the groups with a file here (3.1 Presence). */
data class Mirrored(val read: LibraryRead, val here: Set<ShelfId>)

/**
 * One mirror pass; null for a library that is not `Ready`, which changes nothing (3.1). A bookmark gone from
 * `song-state.json` while its part's file is here was removed by the person and is deleted on the record too; one dropped
 * with its file stays. Every row it makes from a thing of this device's has an id made from it, so a later pass finds it.
 */
fun Shelf.mirrored(input: MirrorInput, random: SecureRandom, clock: ShelfClock): Mirrored? {
    val library = (input.library as? LibraryState.Ready)?.library ?: return null
    val books = library.books.associateBy { it.id }
    val read = libraryRead(library.books.map { book -> LiveBook(book.id, book.title, book.parts.map { LivePart(it.path, input.keys[it.path], it.durationMs.coerceAtLeast(0)) }) }, input.picks, random, clock)
    val before = read.shelf.identity()
    val keyless = read.attached.filterKeys { id -> books.getValue(id).parts.any { it.path !in input.keys } }.values.flatMap(before::groupOf).toSet()
    var shelf = read.shelf.autoWritten(keyless, clock)
    val identity = shelf.identity()
    val onDisk = (read.paths.filterKeys(input.onDisk).values.map { shelf.resolved(it.second) } + input.paths.filterValues { it.any(input.onDisk) }.keys.map { shelf.resolved(it.second) }).toSet()
    val here = shelf.records.keys.map(identity::groupOf).distinct().mapNotNull { members ->
        val pathMember = shelf.placePath(members, onDisk)
        shelf = shelf.reported(members, pathMember, clock)
        members.first().takeIf { pathMember != null }
    }.toSet()
    read.attached.forEach { (id, survivor) ->
        val book = books.getValue(id)
        val members = identity.groupOf(survivor)
        if (shelf.groupField(members, "author") == null) book.author?.let { shelf = shelf.edited(members, "author", JsonPrimitive(it.take(BookState.MAX_TITLE)), clock) }
        val state = input.books ?: return@forEach
        val entry = state.entryOf(book) ?: return@forEach
        if (entry.lastPlayedAt != null) {
            val at = state.placeOf(book)
            input.keys[book.parts[at.partIndex].path]?.let { key ->
                val place = Place.Audio(key, at.positionMs)
                val mine = shelf.rowsOf(members).filter { it.device == clock.device && it.savedAt != null }.maxByOrNull { it.savedAt!! }?.place
                if (mine != place) shelf = shelf.moved(members, shelf.placePath(members, onDisk), place, clock)
            }
        }
        val finishedAt = (shelf.groupField(members, "finishedAt") as? JsonPrimitive)?.longOrNull
        if (entry.finished && finishedAt == null) shelf = shelf.edited(members, "finishedAt", JsonPrimitive(entry.lastPlayedAt ?: clock.now()), clock)
        if (!entry.finished && finishedAt != null) shelf = shelf.edited(members, "finishedAt", JsonNull, clock)
    }
    input.songs?.let { songs -> shelf = shelf.bookmarked(songs, read, books.mapValues { it.value.parts.map { part -> part.path } }, identity, input.keys, onDisk, clock) }
    input.plays?.let { plays ->
        val owners = mutableMapOf<String, ShelfId>()
        input.paths.forEach { (owner, list) -> list.forEach { owners[it] = owner.first } }
        read.attached.forEach { (id, survivor) ->
            val book = books.getValue(id)
            input.books?.entryOf(book)?.parts?.forEach { owners.putIfAbsent(it, survivor) }
            book.parts.forEach { owners[it.path] = read.paths[it.path]?.first ?: survivor }
        }
        val heard = plays.filter { !it.isShort && !it.imported && it.song.path in owners }
        // A day's id is its path's, never its owner's, which a merge can change: a day is written once (S1b r1 P3-1). The day is
        // by the zone each play was logged in, else the phone's.
        heard.filter { it.startedAt < input.since }.groupBy { play ->
            play.song.path to Instant.ofEpochMilli(play.startedAt).atZone(play.zoneOffsetMinutes?.let { ZoneOffset.ofTotalSeconds(it * 60) } ?: input.zone).toLocalDate().toString()
        }.forEach { (at, day) ->
            val id = mirrorId("day", clock.device.hex, at.first, at.second)
            if (id !in shelf.sessions) shelf = shelf.ran(id, owners.getValue(at.first), day.minOf { it.startedAt }, day.maxOf { it.startedAt + it.heardMs }, day.sumOf { it.heardMs }, null, null, clock)
        }
        heard.filter { it.startedAt >= input.since }.forEach { play ->
            val id = mirrorId("play", clock.device.hex, play.song.path, play.startedAt.toString())
            val end = play.startedAt + play.heardMs
            if (shelf.sessions[id]?.end != end) shelf = shelf.ran(id, owners.getValue(play.song.path), play.startedAt, end, play.heardMs, null, play.end?.atMs, clock)
        }
    }
    return Mirrored(read.copy(shelf = shelf), here)
}

/**
 * `song-state.json`'s bookmarks on the parts of each attached book ([parts], by book id) as BOOKMARK annotations, a
 * changed note edited. One of this device's gone from `song-state.json` while its part's key is [onDisk] is deleted (9.2);
 * one still there is live whatever this pass attached or keyed, and comes back if this device had deleted it.
 */
private fun Shelf.bookmarked(songs: SongState, read: LibraryRead, parts: Map<String, List<String>>, identity: Identity, keys: Map<String, String>, onDisk: Set<String>, clock: ShelfClock): Shelf {
    var shelf = this
    read.attached.forEach { (id, survivor) ->
        val members = identity.groupOf(survivor)
        parts.getValue(id).forEach { path ->
            val key = keys[path] ?: return@forEach
            songs.bookmarksOf(path).forEach { mark ->
                val note = mirrorId("bookmark", clock.device.hex, mark.id.toString())
                val row = shelf.annotations[note]
                val written = when {
                    row == null -> Stamp(clock.next(), clock.device).let { stamp ->
                        // A bookmark's spot has the shape of an audio place (2.2's Spot.Audio).
                        val fields = mapOf(
                            "kind" to JsonPrimitive("BOOKMARK"), "note" to JsonPrimitive(mark.note), "anchor" to JsonObject(mapOf("spot" to Place.Audio(key, mark.positionMs).toJson())),
                            "createdAt" to JsonPrimitive(mark.addedAt), "deleted" to JsonPrimitive(false), "bookmarkId" to JsonPrimitive(mark.id),
                        )
                        Annotation(note, shelf.pathMember(members, key) ?: survivor, JsonObject(fields), mapOf("note" to stamp, "anchor" to stamp, "deleted" to stamp))
                    }
                    row.note != mark.note -> row.edited("note", JsonPrimitive(mark.note), clock.past(clock.next(), row.stamps["note"]))
                    else -> null
                }
                written?.let { shelf = shelf.copy(annotations = shelf.annotations + (note to it)) }
            }
        }
    }
    val live = songs.bookmarks.values.flatten().mapTo(HashSet()) { mirrorId("bookmark", clock.device.hex, it.id.toString()) }
    val changed = shelf.annotations.values.mapNotNull { row ->
        val mark = (row.fields["bookmarkId"] as? JsonPrimitive)?.longOrNull
        val spot = ((row.fields["anchor"] as? JsonObject)?.get("spot")?.jsonObject?.let(Place::of) as? Place.Audio)?.partKey
        val deleted = when {
            mark == null || mirrorId("bookmark", clock.device.hex, mark.toString()) != row.id -> null
            row.deleted && row.id in live && row.stamps["deleted"]?.device == clock.device -> false
            !row.deleted && row.id !in live && spot != null && shelf.resolved(spot) in onDisk -> true
            else -> null
        }
        deleted?.let { row.edited("deleted", JsonPrimitive(it), clock.past(clock.next(), row.stamps["deleted"])) }
    }
    return shelf.copy(annotations = shelf.annotations + changed.associateBy { it.id })
}

/** An id made from [words], so the mirror makes the same row from the same bookmark, day or play every pass. */
private fun mirrorId(vararg words: String): ShelfId =
    ShelfId(MessageDigest.getInstance("SHA-256").digest(words.joinToString("\u0000").encodeToByteArray()).take(16).joinToString("") { "%02x".format(it) })

/** The shelf as the last pass left it, for the screens: each live book's group by the book's id ([attached]), the groups with a file [here], and the questions. */
data class ShelfView(val shelf: Shelf, val device: ShelfId, val attached: Map<String, ShelfId>, val here: Set<ShelfId>, val asks: List<Ask>) {
    val identity: Identity by lazy { shelf.identity() }

    /** The group whose page the live book [book] (its id) opens: its own, else the one a Conflict asks it about. */
    fun pageOf(book: String): ShelfId? = attached[book] ?: asks.firstNotNullOfOrNull { ask -> (ask as? Ask.Conflict)?.takeIf { it.book == book }?.groups?.first() }

    /** A group's text field ([key]: title, author, coverSha) as 13.4 reads it, by any member's id. */
    fun text(id: ShelfId, key: String): String? = (shelf.groupField(identity.groupOf(id), key) as? JsonPrimitive)?.contentOrNull
}

/**
 * The shelf's objects, built by hand, one of each per process, as BooksGraph: the store, this process's one clock (every
 * writer here shares it, so none writes below another's `hlc` after the wall clock went back; S1a r2 P3-2), the mirror
 * ([start], from `LyrifyApplication.onCreate` in the main process only) and its [view].
 */
object ShelfGraph {
    private val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
    private var store: ShelfStore? = null
    @Volatile private var clock: ShelfClock? = null

    /** A pass and a person's change, one at a time, so the view never goes back to an older shelf. */
    private val writing = Mutex()

    /** Bumped when a pass should run again: a file keyed, a person's change or Conflict answer, so its question leaves on that pass, [PASS_DELAY_MS] later. */
    private val again = MutableStateFlow(0)
    private var keying: Job? = null
    private val unkeyable: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val coverTried = HashSet<ShelfId>()

    private val _view = MutableStateFlow<ShelfView?>(null)
    val view: StateFlow<ShelfView?> = _view.asStateFlow()

    /** `files/shelf/shelf.db`. */
    @Synchronized
    fun store(context: Context): ShelfStore = store ?: ShelfStore(ShelfDb(context.applicationContext, log = log), log).also { store = it }

    private val started = AtomicBoolean(false)

    /**
     * The mirror, once a process: a pass [PASS_DELAY_MS] after the library, `books.json`, `song-state.json` or a key last
     * changed. It follows the library once the app reads it, and never starts a read itself. S7 stops it before the first
     * library read after S7's change lands, so before the m4b re-key and M5: a pass would read M5's moved bookmarks as
     * removed and write new places on the re-keyed parts (S1b r1, Opus P2-4, Grok P2).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(app: Context) {
        if (!started.compareAndSet(false, true)) return
        Lyrify.background.launch {
            val store = store(app)
            val now = System.currentTimeMillis()
            val kind = if (app.resources.configuration.smallestScreenWidthDp >= TABLET_DP) "TABLET" else "PHONE"
            val device = store.device(SecureRandom(), Build.MODEL, kind, now) ?: return@launch
            val clock = store.clock(device, System::currentTimeMillis)?.also { clock = it } ?: return@launch
            val since = store.since(now) ?: return@launch
            LibraryGraph.current.first { it != null }
            val books = BooksGraph.store(app)
            val extras = PlayerExtras.of(app)
            merge(LibraryGraph.current.filterNotNull().flatMapLatest { it.state }, books.ready, books.state, extras.ready, extras.state, again).collectLatest {
                delay(PASS_DELAY_MS)
                pass(app, store, clock, since)
            }
        }
    }

    /** A person's change ([change] of the stored shelf with this process's clock), written and shown. False when not written or before the mirror started. */
    suspend fun change(context: Context, change: (Shelf, ShelfClock) -> Shelf): Boolean = withContext(Dispatchers.IO) {
        val clock = clock ?: return@withContext false
        writing.withLock {
            val shelf = store(context).update(clock) { change(it, clock) } ?: return@withLock false
            _view.update { it?.copy(shelf = shelf) }
            again.update { it + 1 }
            true
        }
    }

    /** Wren's answer to a Conflict: the copy at each path is the group's book (by its id), or not; written whole, one answer at a time, and read by the next pass. */
    suspend fun pick(context: Context, answers: Map<Pair<String, ShelfId>, Boolean>): Boolean = withContext(Dispatchers.IO) {
        writing.withLock { store(context).pick(answers) }.also { again.update { n -> n + 1 } }
    }

    private suspend fun pass(app: Context, store: ShelfStore, clock: ShelfClock, since: Long) {
        val state = LibraryGraph.current.value?.state?.value
        val library = (state as? LibraryState.Ready)?.library ?: return
        val parts = library.books.flatMap { it.parts }
        val keys = store.keys(parts.associate { it.path to (it.sizeBytes to (it.modifiedAt ?: 0L)) }) ?: return
        val paths = store.paths() ?: return
        val picks = store.picks() ?: return
        val onDisk = (paths.values.flatten() + parts.map { it.path }).filterTo(HashSet()) { File(it).isFile }
        val books = BooksGraph.store(app).takeIf { it.ready.value && it.readable }?.state?.value
        val extras = PlayerExtras.of(app).takeIf { it.ready.value && it.readable }?.state?.value
        val input = MirrorInput(state, books, extras, keys, paths, onDisk::contains, picks, StatsGraph.bookLog(app).all(), since, ZoneId.systemDefault())
        val view = writing.withLock {
            var mirrored: Mirrored? = null
            val shelf = store.update(clock) { shelf -> shelf.mirrored(input, SecureRandom(), clock)?.also { mirrored = it }?.read?.shelf ?: shelf } ?: return
            val done = mirrored ?: return
            store.notePaths(done.read.paths)
            ShelfView(shelf, clock.device, done.read.attached, done.here, done.read.asks).also { _view.value = it }
        }
        val byId = library.books.associateBy { it.id }
        // A cover copy for each group here (4.1), tried once a process; one whose file went is made again.
        view.attached.forEach { (id, survivor) ->
            val members = view.identity.groupOf(survivor)
            val sha = view.text(survivor, "coverSha")
            if (members.first() !in view.here || !coverTried.add(members.first()) || sha != null && store.coverOf(sha) != null) return@forEach
            val made = coverCopy(store, byId.getValue(id).parts.first().path) ?: return@forEach
            change(app) { shelf, clock -> shelf.edited(members, "coverSha", JsonPrimitive(made), clock) }
        }
        store.cleanCovers(System.currentTimeMillis(), pulling = false)
        val missing = parts.filter { it.path !in keys && it.path !in unkeyable }
        if (missing.isNotEmpty() && keying?.isActive != true) {
            keying = Lyrify.background.launch {
                val hasher = ContentHasher()
                missing.forEach { song ->
                    val key = keyOf(app, hasher, song)
                    if (key == null || !store.putKey(song.path, song.sizeBytes, song.modifiedAt ?: 0L, key, System.currentTimeMillis())) unkeyable += song.path
                    again.update { it + 1 }
                }
            }
        }
    }

    /**
     * 3.1's `key` of [song]: its audio payload's, else its bytes'. An `.m4b` is an MP4 like `.m4a`, and PayloadHash reads by
     * the name's extension (tags/PayloadHash.kt, frozen until S7), so it is read through a link named `.m4a`; when the link
     * can't be made or read through, its bytes key (3.1; S1b's device test says which a phone gives).
     */
    internal suspend fun keyOf(app: Context, hasher: ContentHasher, song: Song): String? {
        val file = AudioFile(song.ref.mediaStoreId ?: 0, song.path, displayName = song.fileName, title = song.title, durationMs = song.durationMs, size = song.sizeBytes)
        if (!song.path.endsWith(".m4b", ignoreCase = true)) return hasher.full(file)
        val link = File(app.cacheDir, "shelf-links/0.m4a")
        return try {
            link.parentFile?.mkdirs()
            link.delete()
            Os.symlink(song.path, link.path)
            hasher.full(file.copy(path = link.path)) ?: hasher.full(file)
        } catch (e: ErrnoException) {
            log("shelf: m4b link not made (${e.javaClass.simpleName})")
            hasher.full(file)
        } finally {
            link.delete()
        }
    }

    /** The art embedded in the file at [path], scaled as CoverPipeline does and kept in [store]; its sha, or null with none. */
    internal fun coverCopy(store: ShelfStore, path: String): String? {
        val art = try {
            MediaMetadataRetriever().use { it.setDataSource(path); it.embeddedPicture }
        } catch (e: RuntimeException) {
            log("shelf: cover not read (${e.javaClass.simpleName})")
            null
        } ?: return null
        return AndroidImageCodec.jpeg(art, COVER_PX, COVER_QUALITY)?.let { store.storeCover(it, null, System.currentTimeMillis()) }
    }

    /** How long the mirror waits after a change for the next, so a burst of them is one pass. */
    private const val PASS_DELAY_MS: Long = 2_000

    /** A device is a TABLET from this smallest width (2.2). */
    private const val TABLET_DP: Int = 600

    /** As `AndroidImageCodec.jpeg(image, 512, 80)` in 4.1. */
    private const val COVER_PX: Int = 512
    private const val COVER_QUALITY: Int = 80
}
