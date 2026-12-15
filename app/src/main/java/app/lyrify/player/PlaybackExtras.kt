package app.lyrify.player

import android.content.Context
import android.util.Log
import androidx.datastore.dataStoreFile
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.session.MediaLibraryService
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.books.Book
import app.lyrify.books.BookState
import app.lyrify.books.BooksGraph
import app.lyrify.books.audiobooksRoot
import app.lyrify.books.bookSpeeds
import app.lyrify.books.discNumber
import app.lyrify.books.playsAsBook
import app.lyrify.library.FindBy
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.SongClue
import app.lyrify.library.SongRef
import app.lyrify.library.SongResolver
import app.lyrify.logFailures
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.RememberPlace
import app.lyrify.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Speed and pitch with a speed of a song's own, Repeat a part (A-B), bookmarks and Remember my place (milestone P2): the
// rules as pure functions over [SongState] (:shared's player/PlaybackExtras.kt; kept in `song-state.json`,
// SongStateStore.kt), [PlayerExtras] (what the screens and the service share), and [ExtrasDriver], which applies them to
// the player in the service.

/**
 * The bookmarks of the song at [path], or of every part of [book] (the book it is a part of), in the book's order. A
 * book's also shows those kept on a file gone from [library] (J40): on the part found by that file's id (MK6), else at
 * the start of the next file that exists after where it sits ([BookState.sitsAt]: by the stored list of [books]' piece
 * holding it), or the end of the book's last file (rule BM, MK4). [library] is null only with no [book].
 */
fun SongState.marksOf(path: String, book: Book?, library: Library?, books: BookState): List<SongMark> {
    val own = (book?.parts?.map { it.ref } ?: listOf(SongRef(path, ids[path]))).flatMap { song -> bookmarksOf(song.path).map { SongMark(song, it) } }
    val parts = book?.parts ?: return own
    val order = parts.withIndex().associate { (i, part) -> part.path to i }
    val shown = bookmarks.keys.filter { it !in order && library?.resolver?.find(SongClue(it), setOf(FindBy.PATH)) == null }.flatMap { kept ->
        val found = ids[kept]?.let { id -> parts.firstOrNull { it.ref.mediaStoreId == id } }
        val at = library?.let { books.sitsAt(book, kept, it) }
        bookmarksOf(kept).mapNotNull { mark ->
            val (song, ms) = when {
                found != null -> found to mark.positionMs
                at == null -> return@mapNotNull null
                at == floor(at) -> parts[at.toInt()] to mark.positionMs
                else -> parts.getOrNull(ceil(at).toInt())?.let { it to 0L } ?: (parts.last() to parts.last().durationMs.coerceAtLeast(0))
            }
            SongMark(song.ref, mark.copy(positionMs = ms), SongMark(SongRef(kept, ids[kept]), mark))
        }
    }
    return (own + shown).sortedWith(compareBy({ order.getValue(it.song.path) }, { it.mark.positionMs }))
}

/**
 * The state after a library read ([LibraryState]): songs found again ([SongState.refresh]). Not before the library is
 * read, and never on an empty or unreadable library, which would drop every song's state. A book's bookmark stays on
 * its file as kept (J40): one found in a book, or one gone that [books] keeps or marks as a book, that sat in a shown
 * book's folder (any of its discs), or whose volume is not mounted (an SD card out is no delete, MK4).
 */
fun SongState.followLibrary(library: LibraryState, books: BookState = BookState()): SongState {
    val read = (library as? LibraryState.Ready)?.library?.takeIf { it.all.isNotEmpty() } ?: return this
    val kept = books.books.values.flatMapTo(HashSet()) { it.parts }
    // A book's folder: a disc folder's parent, as its discs are one book (MK4).
    fun bookDir(path: String) = path.substringBeforeLast('/').let { dir -> dir.substringBeforeLast('/').takeIf { discNumber(dir.substringAfterLast('/')) != null && !audiobooksRoot(it) } ?: dir }
    val dirs = read.books.flatMapTo(HashSet()) { book -> book.parts.map { bookDir(it.path) } }
    val mounted = read.all.mapTo(HashSet()) { SongResolver.volumeOf(it.path) }
    return refresh({ path ->
        read.resolver.find(SongRef(path, ids[path]))?.let { read.bookOf(it.path) != null } ?: (path in kept || path in books.marks.songs || bookDir(path) in dirs || SongResolver.volumeOf(path) !in mounted)
    }) {
        read.resolver.find(it)?.ref
    }
}

/** Where the progress bar shows the bookmarks of a song [durationMs] long: shares of its length, once each. */
fun bookmarkTicks(bookmarks: List<Bookmark>, durationMs: Long): List<Float> =
    if (durationMs <= 0) emptyList() else bookmarks.map { (it.positionMs.toFloat() / durationMs).coerceIn(0f, 1f) }.distinct()

// Repeat a part (A-B)

/** The shortest part, and how close B may come to the end. */
const val PART_MIN_MS: Long = 2_000
const val PART_END_GAP_MS: Long = 1_000
const val PART_FIRST_MS: Long = 10_000

/**
 * "Repeat a part" at [positionMs] in a song [durationMs] long: A at the second playing, B 10 s later; near the end, the
 * last 10 s before the final second. Null when the song is too short or its length unknown.
 */
fun abPart(path: String, positionMs: Long, durationMs: Long): AbPart? {
    val last = wholeSeconds(durationMs - PART_END_GAP_MS)
    if (last < PART_MIN_MS) return null
    val start = wholeSeconds(positionMs.coerceAtLeast(0))
    if (start + PART_FIRST_MS <= last) return AbPart(path, start, start + PART_FIRST_MS)
    return AbPart(path, (last - PART_FIRST_MS).coerceAtLeast(0), last)
}

/** A dragged to [ms]: within the start and 2 s before B, to the second. */
fun AbPart.withStart(ms: Long): AbPart = copy(startMs = wholeSeconds(ms.coerceAtLeast(0)).coerceAtMost(endMs - PART_MIN_MS))

/** B dragged to [ms]: within 2 s after A and the song's final second, to the second. */
fun AbPart.withEnd(ms: Long, durationMs: Long): AbPart =
    copy(endMs = wholeSeconds(ms).coerceAtMost(wholeSeconds(durationMs - PART_END_GAP_MS)).coerceAtLeast(startMs + PART_MIN_MS))

/** Where the player goes from [positionMs] in [part]'s song: back to A once B is reached; null to play on. */
fun loopTo(part: AbPart, positionMs: Long): Long? = part.startMs.takeIf { positionMs >= part.endMs }

/** Where the player goes when [part] changed: to A when it plays outside the part; null when it is inside. */
fun intoPart(part: AbPart, positionMs: Long): Long? = part.startMs.takeIf { positionMs < part.startMs || positionMs > part.endMs }

// Remember my place

/** Long songs, for "Remember my place": 10 minutes or longer. */
const val LONG_SONG_MS: Long = 600_000
const val PLACE_FROM_MS: Long = 5_000
const val PLACE_BEFORE_END_MS: Long = 10_000

/** Whether a song [durationMs] long resumes where it was left, in [mode]. */
fun remembers(mode: RememberPlace, durationMs: Long): Boolean = when (mode) {
    RememberPlace.LONG_SONGS -> durationMs >= LONG_SONG_MS
    RememberPlace.ALL_SONGS -> durationMs > 0
    RememberPlace.OFF -> false
}

/** The place to keep for a song left at [positionMs]: null (forget it) unless it remembers, past 5 s and over 10 s from the end. */
fun placeToKeep(mode: RememberPlace, durationMs: Long, positionMs: Long): Long? =
    positionMs.takeIf { remembers(mode, durationMs) && it > PLACE_FROM_MS && it < durationMs - PLACE_BEFORE_END_MS }

/** Where a song starting at [startMs] resumes: its [kept] place, when it starts from the beginning and remembers places. */
fun resumeAt(mode: RememberPlace, durationMs: Long, kept: Long?, startMs: Long): Long? {
    if (kept == null || startMs >= FROM_THE_START_MS) return null
    return placeToKeep(mode, durationMs, kept)
}

/** Whether a song that started at [startMs] stands at its [kept] place already (crossfade loads the next song there). */
fun startedAtPlace(mode: RememberPlace, durationMs: Long, kept: Long, startMs: Long): Boolean =
    placeToKeep(mode, durationMs, kept) != null && abs(startMs - kept) < FROM_THE_START_MS

/** A song that starts this close to its beginning starts from it. */
private const val FROM_THE_START_MS: Long = 1_000

// Jumps and the seek buttons

/**
 * A bookmark's jump: [song] plays at [positionMs] inside the queue playing; a song not in it goes there with Play next
 * first ([picked]); without a queue, a new one holds it.
 */
fun QueueBook.toSpot(song: SongRef, positionMs: Long, picked: QueueSource, now: Long): Switched {
    val holds = current?.items?.any { it.song.path == song.path } == true
    val book = if (holds) this else playNext(listOf(song), picked, now)?.book ?: this
    val queue = book.current ?: return Switched(this, toRecent = false)
    val index = queue.items.indexOfFirst { it.song.path == song.path }
    if (index < 0) return Switched(this, toRecent = false)
    val jumped = book.jump(queue.id, index, now)
    return jumped.copy(book = jumped.book.place(index, positionMs))
}

/** The uid of the song at [position] in queue [queueId]: the song sheet's "Remove from queue". */
fun QueueBook.uidAt(queueId: String, position: Int): Long? = queue(queueId)?.items?.getOrNull(position)?.uid

/** The session's seek back and forward (Bluetooth, the lock screen): the player's own buttons ("Skip amounts"). */
fun skipAmounts(playback: PlaybackSettings): SkipAmounts = SkipAmounts(playback.skipBackSeconds * 1_000L, playback.skipForwardSeconds * 1_000L)

// The player, for the service's drivers

/**
 * What the sleep timer and the extras need from the player, beyond its songs and place ([PlayerPort]): whether it plays,
 * the song's length, its speed and volume. The service's engine in the app, a fake in tests. Main thread.
 */
interface ExtrasPort : PlayerPort {
    val playing: Boolean

    /** The current song's length as decoded; 0 or less while unknown. */
    val durationMs: Long

    val speed: Float

    fun setPlayWhenReady(play: Boolean)

    fun setSpeed(speed: Float, pitch: Float)

    /** 0 to 1: the sleep timer's fade. */
    var volume: Float
}

// What the screens and the service share

/** What the service tells the screens, as toasts while they show. */
sealed interface ExtrasSaid {
    /** Remember my place: the song at [path] picked up at [positionMs] ("Resumed at 23:10", with Start over). */
    data class Resumed(val path: String, val positionMs: Long) : ExtrasSaid

    /** The sleep timer paused the music. */
    data object SleepEnded : ExtrasSaid
}

/**
 * The extras of the whole app, one per process ([of]): the [state] kept in `song-state.json` (speeds, places,
 * bookmarks, the part repeating), the [sleep] timer, and what the service [said]. The player's sheets change them; the
 * service's drivers apply them to the player. Read from storage once ([ready]); every change is stored, none after a
 * read that failed. Main thread.
 */
class PlayerExtras(private val storage: SongStateStorage, private val scope: CoroutineScope, private val log: (String) -> Unit = {}) {
    private val _state = MutableStateFlow(SongState())
    val state: StateFlow<SongState> = _state.asStateFlow()

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    /**
     * Whether `song-state.json` was read: false when it could not be, and then nothing is written over it, so a backup
     * leaves the song state out and a restore of it fails.
     */
    var readable: Boolean = false
        private set

    /** The sleep timer: set from the player, run and ended by the service ([SleepDriver]). */
    val sleep: MutableStateFlow<SleepTimer?> = MutableStateFlow(null)

    private val _said = MutableSharedFlow<ExtrasSaid>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val said: SharedFlow<ExtrasSaid> = _said.asSharedFlow()

    /** A song about to start at a bookmark: it does not also resume at its kept place. */
    var jumpingTo: String? = null

    /**
     * The song the player was just parked at, paused at its start (the queue played to its end, the sleep timer after
     * its last song), by uid: it does not resume at a kept place either.
     */
    var parked: Long? = null

    /** One write at a time, each of the state as it is then: an older one never lands after a newer one. */
    private val writing = Mutex()

    init {
        scope.launch {
            val read = try {
                storage.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Read as nothing kept, so the player still plays; the file is left as it is, nothing written over it.
                log("song state not read: ${e.javaClass.simpleName}")
                null
            }
            read?.let { _state.value = it }
            readable = read != null
            // Listening before the changes that waited for the read come in.
            if (read != null) launch(start = CoroutineStart.UNDISPATCHED) { _state.drop(1).collect { writing.withLock { storage.save(_state.value) } } }
            _ready.value = true
        }
    }

    /** [change] applied to the state; before it is read, once it is. */
    fun change(change: (SongState) -> SongState) {
        if (_ready.value) {
            _state.value = change(_state.value)
        } else {
            scope.launch {
                _ready.first { it }
                _state.value = change(_state.value)
            }
        }
    }

    /**
     * The state written now, not after the change as usual: a restore waits for it, and only once it is in the file does
     * the store's started-over note go (backup/). False when it was not written.
     */
    suspend fun writeNow(): Boolean = writing.withLock { storage.save(_state.value) }

    /**
     * [change] for a restore, worked out on [work] (off the main thread: a merge of up to a thousand bookmarks copies the
     * maps over and over) from the state as it is, and put in unless the state changed meanwhile, when it is worked out
     * again; after [tries] such changes, here. Written at once ([writeNow]). False when `song-state.json` could not be read
     * (nothing is written over it), or when it was not written: then it is taken back, so a later write never stores what
     * the restore reported not restored.
     */
    suspend fun changeNow(tries: Int, work: CoroutineDispatcher = Dispatchers.Default, change: (SongState) -> SongState): Boolean {
        _ready.first { it }
        if (!readable) return false
        var attempt = 0
        while (true) {
            val before = _state.value
            val after = if (++attempt > tries) change(before) else withContext(work) { change(before) }
            if (_state.value !== before) continue
            _state.value = after
            if (writeNow()) return true
            if (_state.value === after) _state.value = before
            return false
        }
    }

    /** [change] applied now, for a result the caller shows; null and nothing changed before the state is read, or when [change] says null. */
    fun <T> edit(change: (SongState) -> Pair<SongState, T>?): T? {
        if (!_ready.value) return null
        val (state, result) = change(_state.value) ?: return null
        _state.value = state
        return result
    }

    fun say(said: ExtrasSaid) {
        _said.tryEmit(said)
    }

    companion object {
        private var made: PlayerExtras? = null

        /** The app's extras: app-private `files/datastore/song-state.json`, a copy of an unreadable file in `files`. */
        @Synchronized
        fun of(context: Context): PlayerExtras = made ?: run {
            val app = context.applicationContext
            val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
            val store = songStateStore(app.dataStoreFile("song-state.json"), app.filesDir, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis, log)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures)
            PlayerExtras(SongStateFiles(store, Dispatchers.IO, log), scope, log).also { created ->
                // Each library read: a moved song's state follows it, and songs gone leave (never on an empty read).
                scope.launch {
                    created.ready.first { it }
                    val books = BooksGraph.store(app)
                    books.ready.first { it }
                    LibraryGraph.repository(app).state.collect { library -> created.change { it.followLibrary(library, books.state.value) } }
                }
            }
        }.also { made = it }
    }
}

/**
 * A song the player holds: its queue item's [uid], the song as the library has it now, and its length (0 when unknown).
 * [inBook] while it plays in a book's queue: `books.json` keeps its place and speed (books/BookPlayback.kt).
 */
data class Playing(val uid: Long, val song: SongRef, val durationMs: Long, val inBook: Boolean = false) {
    val path: String get() = song.path
}

/**
 * The extras on the player ([port]), in the service: each song plays at its speed, the part repeating loops between A
 * and B, and Remember my place keeps a song's place when it is left or paused and picks it up when the song starts from
 * its beginning ([PlayerExtras.say] tells the screens). [songOf] names the songs the player holds; [mode] is Remember my
 * place. Main thread.
 */
class ExtrasDriver(
    private val port: ExtrasPort,
    private val extras: PlayerExtras,
    private val songOf: (Long) -> Playing?,
    /** The speed of the book playing, null while music plays: a book plays at its own speed (books/BookPlayback.kt). */
    private val bookSpeed: Flow<Speed?> = flowOf(null),
    /**
     * A live Camp's speed, the drift loop's (player/CampPart.kt), null outside one: the Camp's songs play at it, never
     * loop a part, and neither keep nor resume a place of their own (spec 2.7).
     */
    private val campSpeed: StateFlow<Speed?> = MutableStateFlow(null),
    private val mode: () -> RememberPlace,
) {
    private var current: Playing? = null

    /** Where the song playing was last seen: at a song change the player is in the next one already. */
    private var lastMs: Long = 0
    private val path = MutableStateFlow<String?>(null)
    private val playing = MutableStateFlow(false)

    /** A Camp is live ([campSpeed]): read as it is now, as a Camp's song can start inside the change that set it. */
    private val inCamp: Boolean get() = campSpeed.value != null

    /** Runs until cancelled. */
    suspend fun run() = coroutineScope {
        launch { combine(path, extras.state, bookSpeed, campSpeed) { song, state, book, camp -> camp ?: book ?: state.speedOf(song) }.distinctUntilChanged().collect { port.setSpeed(it.speed, it.pitch) } }
        // A part set or moved while its song plays takes the player into it; the loop runs while the song plays. In a Camp
        // neither moves the player: the Camp does (cs1 item 10).
        val part = combine(path, extras.state.map { it.part }.distinctUntilChanged()) { song, part -> part?.takeIf { it.path == song } }
        launch {
            extras.state.map { it.part }.distinctUntilChanged().collect { moved ->
                if (moved != null && moved.path == path.value && !inCamp) intoPart(moved, port.positionMs)?.let { port.seek(port.index, it) }
            }
        }
        launch {
            combine(part, playing, campSpeed) { on, playing, camp -> on.takeIf { playing && camp == null } }.collectLatest { looping ->
                if (looping == null) return@collectLatest
                while (true) {
                    loopTo(looping, port.positionMs)?.let { port.seek(port.index, it) }
                    delay(((looping.endMs - port.positionMs) / port.speed.coerceAtLeast(MIN_LOOP_SPEED)).toLong().coerceIn(LOOP_MIN_WAIT_MS, LOOP_MAX_WAIT_MS))
                }
            }
        }
        launch {
            playing.collectLatest { on ->
                while (on) {
                    lastMs = port.positionMs
                    delay(LOOK_EVERY_MS)
                }
            }
        }
    }

    /** The song [uid] started ([EngineListener.onSongStarted]). */
    fun songStarted(uid: Long, lap: Boolean, natural: Boolean) {
        val looping = extras.state.value.part
        val parked = extras.parked == uid
        extras.parked = null
        // A part repeating keeps its song: one that played to its end (past the loop) goes back to A, not on; in a Camp the
        // Camp moves the player (cs1 item 10).
        current?.takeIf { natural && !inCamp && looping?.path == it.path }?.let { left ->
            val at = port.loaded.indexOf(left.uid)
            if (at >= 0) {
                port.seek(at, looping!!.startMs)
                lastMs = looping.startMs
                return
            }
        }
        current?.let { left ->
            // Played to its end (or round again for Repeat one): its place goes.
            if (left.uid != uid || lap) keep(left, if (natural) left.durationMs else lastMs)
        }
        val song = songOf(uid)
        current = song
        lastMs = port.positionMs
        path.value = song?.path
        if (song == null) return
        if (extras.state.value.part?.let { it.path != song.path } == true) extras.change { it.copy(part = null) }
        val jump = extras.jumpingTo == song.path
        extras.jumpingTo = null
        // Not a new play: a lap, a bookmark's jump, a park at the start, or a song held by its part. A book's part
        // starts where its book's place says (books/BookPlayback.kt), a Camp's song at the Camp's place, never at a place
        // of its own.
        if (lap || jump || parked || song.inBook || inCamp || extras.state.value.part?.path == song.path) return
        val kept = extras.state.value.places[song.path] ?: return
        // Come in at its place already (crossfade loads the next song there): nothing to move, only the toast.
        if (natural && startedAtPlace(mode(), song.durationMs, kept, port.positionMs)) return extras.say(ExtrasSaid.Resumed(song.path, kept))
        val at = resumeAt(mode(), song.durationMs, kept, port.positionMs) ?: return
        port.seek(port.index, at)
        lastMs = at
        extras.say(ExtrasSaid.Resumed(song.path, at))
    }

    fun playingChanged(playing: Boolean) {
        this.playing.value = playing
        if (playing) extras.parked = null
        lastMs = port.positionMs
        if (!playing) current?.let { keep(it, lastMs) }
    }

    /** A seek inside the song playing: past B of its part, it goes back to A at once (before A, it plays on into the part); not in a Camp. */
    fun seeked(toMs: Long) {
        lastMs = toMs
        val part = extras.state.value.part?.takeIf { it.path == current?.path && !inCamp } ?: return
        loopTo(part, toMs)?.let {
            port.seek(port.index, it)
            lastMs = it
        }
    }

    /** The queue played to its end with Repeat off: the player waits at its first song, which is parked there. */
    fun ended() {
        extras.parked = port.loaded.getOrNull(port.index)
    }

    /** The service stops: the place of the song playing is kept. */
    fun stopped() {
        current?.let { keep(it, port.positionMs) }
    }

    /** The place of [song] left at [positionMs], or none, when that changes anything; never for a book's part. */
    private fun keep(song: Playing, positionMs: Long) {
        if (song.inBook || inCamp) return
        val place = placeToKeep(mode(), song.durationMs, positionMs)
        if (extras.state.value.places[song.path] != place) extras.change { it.withPlace(song.song, place) }
    }

    private companion object {
        /** How often the position is noted while playing. */
        const val LOOK_EVERY_MS: Long = 1_000

        /** The loop looks again at most this often near B, and at least this often. */
        const val LOOP_MIN_WAIT_MS: Long = 20
        const val LOOP_MAX_WAIT_MS: Long = 500
        const val MIN_LOOP_SPEED: Float = 0.1f
    }
}

// In the service

/** The player's engine as the drivers see it. */
class EngineExtras(private val engine: PlaybackEngine) : ExtrasPort, PlayerPort by engine {
    override val playing: Boolean get() = engine.isPlaying
    override val durationMs: Long get() = engine.durationMs.takeIf { it != C.TIME_UNSET } ?: 0
    override val speed: Float get() = engine.playbackParameters.speed

    override fun setPlayWhenReady(play: Boolean) = engine.setPlayWhenReady(play)

    override fun setSpeed(speed: Float, pitch: Float) {
        val parameters = PlaybackParameters(speed, pitch)
        if (engine.playbackParameters != parameters) engine.setPlaybackParameters(parameters)
    }

    override var volume: Float
        get() = engine.volume
        set(value) {
            engine.volume = value.coerceIn(0f, 1f)
        }
}

/** A part's own scope on the main thread, cancelled when the service stops. */
internal fun partScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures)

/** The song [uid] of the queue playing, as the library has it now (a moved file's new path, its length). */
internal fun playingOf(uid: Long, core: PlayerCore, library: StateFlow<LibraryState>, engine: PlaybackEngine): Playing? {
    val queue = core.book.value.current
    val ref = queue?.items?.firstOrNull { it.uid == uid }?.song ?: return null
    val read = (library.value as? LibraryState.Ready)?.library
    val song = read?.resolver?.find(ref)
    val decoded = engine.durationMs.takeIf { it != C.TIME_UNSET && engine.loaded.getOrNull(engine.index) == uid } ?: 0
    // A book's queue is a book from its source, before the library is read too ([playsAsBook]).
    return Playing(uid, song?.ref ?: ref, song?.durationMs?.takeIf { it > 0 } ?: decoded, inBook = playsAsBook(queue, read, uid))
}

/** Speeds, the part repeating and Remember my place in the service ([ExtrasDriver] on the engine). */
class ExtrasPart : ServicePart {
    private var scope: CoroutineScope? = null
    private var driver: ExtrasDriver? = null

    override fun start(service: PlaybackService, session: MediaLibraryService.MediaLibrarySession) {
        val scope = partScope().also { scope = it }
        val engine = service.playbackEngine
        val core = PlayerGraph.core(service)
        val library = LibraryGraph.repository(service).state
        val settings = Lyrify.settings(service).settings.stateIn(scope, SharingStarted.Eagerly, Settings())
        val books = bookSpeeds(core, library, BooksGraph.store(service))
        val made = ExtrasDriver(EngineExtras(engine), PlayerExtras.of(service), { uid -> playingOf(uid, core, library, engine) }, books, CampPart.speed) { settings.value.playback.rememberPlace }
        driver = made
        engine.addListener(object : EngineListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) = made.songStarted(uid, lap, natural)

            override fun onPlayingChanged(playing: Boolean) = made.playingChanged(playing)

            override fun onSeeked(fromMs: Long, toMs: Long) = made.seeked(toMs)

            // The service parks the queue at its first song (PlaybackService's Follower, which hears this first).
            override fun onEnded() = made.ended()
        })
        // The queue may have been loaded before the parts started.
        engine.loaded.getOrNull(engine.index)?.let { made.songStarted(it, lap = false, natural = false) }
        made.playingChanged(engine.isPlaying)
        scope.launch { made.run() }
    }

    override fun stop() {
        driver?.stopped()
        driver = null
        scope?.cancel()
        scope = null
    }
}
