package app.lyrify.player

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.session.MediaLibraryService
import app.lyrify.Lyrify
import app.lyrify.books.BooksGraph
import app.lyrify.books.bookSpeeds
import app.lyrify.books.playsAsBook
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.logFailures
import app.lyrify.settings.RememberPlace
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.abs

// Speed and pitch with a speed of a song's own, Repeat a part (A-B), bookmarks and Remember my place (milestone P2): the
// rules as pure functions over [SongState] (:shared's player/PlaybackExtras.kt; kept in `song-state.json`,
// SongStateStore.kt), [PlayerExtras] (what the screens and the service share), and [ExtrasDriver], which applies them to
// the player in the service.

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

    /** The song playing started before its place could be read, and takes it once it is ([goBack]). */
    private var waits = false
    private val path = MutableStateFlow<String?>(null)
    private val playing = MutableStateFlow(false)

    /** A Camp is live ([campSpeed]): read as it is now, as a Camp's song can start inside the change that set it. */
    private val inCamp: Boolean get() = campSpeed.value != null

    /** Runs until cancelled. */
    suspend fun run() = coroutineScope {
        launch { extras.state.collect { goBack() } }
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
        waits = false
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
            if (left.uid != uid || lap) keep(left, if (natural) left.durationMs else lastMs, lap)
        }
        extras.followNow()
        val song = songOf(uid)
        current = song
        lastMs = port.positionMs
        path.value = song?.path
        if (song == null) return
        extras.loaded = song.path
        if (extras.state.value.part?.let { it.path != song.path } == true) extras.change { it.copy(part = null) }
        val jump = extras.jumpingTo == song.path
        extras.jumpingTo = null
        // A book's part starts where its book's place says (books/BookPlayback.kt), a Camp's song at the Camp's place,
        // never at a place of its own.
        if (song.inBook || inCamp) return
        // At a place already: a bookmark's jump, a song held by its part, or the queue's own place, as a restart brings it.
        val placed = jump || extras.state.value.part?.path == song.path || !natural && lastMs >= FROM_THE_START_MS
        if (placed) extras.chose(song.song) else extras.heard(song.song)
        // Not a new play: a lap, or a park at the start.
        if (placed || lap || parked) return
        waits = !extras.readable
        resume(song, lastMs, natural)
    }

    /** [song], started at [startMs], goes on from its kept place, when it has one to take. */
    private fun resume(song: Playing, startMs: Long, natural: Boolean) {
        val kept = extras.state.value.places[song.path] ?: return
        // Come in at its place already (crossfade loads the next song there): nothing to move, only the toast.
        if (natural && startedAtPlace(mode(), song.durationMs, kept, startMs)) return extras.say(ExtrasSaid.Resumed(song.path, kept))
        val at = resumeAt(mode(), song.durationMs, kept, startMs) ?: return
        // Before the seek, which is no choice of the person's ([seeked]).
        lastMs = at
        port.seek(port.index, at)
        extras.say(ExtrasSaid.Resumed(song.path, at))
    }

    /** The song playing goes to its kept place, when that was read only after it started ([PlayerExtras.goesBack]). */
    private fun goBack() {
        if (!waits || !extras.readable) return
        waits = false
        val was = current?.takeIf { !inCamp && extras.goesBack(it.path) && port.loaded.getOrNull(port.index) == it.uid } ?: return
        extras.chose(was.song)
        // Named again: its length and its new path may be known only since the library was read, and a later pause keeps its place by that path.
        val song = songOf(was.uid) ?: was
        current = song
        extras.chose(song.song)
        if (extras.state.value.part?.path != song.path) resume(song, startMs = 0, natural = false)
    }

    fun playingChanged(playing: Boolean) {
        this.playing.value = playing
        if (playing) {
            extras.parked = null
            extras.played = true
        }
        lastMs = port.positionMs
        if (!playing) current?.let { keep(it, lastMs) }
    }

    /** A seek inside the song playing: past B of its part, it goes back to A at once (before A, it plays on into the part); not in a Camp. */
    fun seeked(toMs: Long) {
        if (!inCamp && abs(toMs - lastMs) > OWN_SEEK_MS) current?.let { extras.chose(it.song) }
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

    /**
     * The place of [song] left at [positionMs], or none, when that changes anything; never for a book's part. Heard to its
     * end, a place read only later goes too, but not at a [lap] of Repeat one: the song goes on, nobody has left it.
     */
    private fun keep(song: Playing, positionMs: Long, lap: Boolean = false) {
        if (song.inBook || inCamp) return
        if (!lap && song.durationMs > 0 && positionMs >= song.durationMs - PLACE_BEFORE_END_MS) extras.finished(song.path)
        val place = placeToKeep(mode(), song.durationMs, positionMs)
        if (extras.state.value.places[song.path] != place) extras.keepPlace(song.song, place) else extras.placeSaid()
    }

    private companion object {
        /** How often the position is noted while playing. */
        const val LOOK_EVERY_MS: Long = 1_000

        /** A seek this near is the driver's own, to where [lastMs] stands already, or changes nothing. */
        const val OWN_SEEK_MS: Long = 3_000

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
        val made = ExtrasDriver(EngineExtras(engine), PlayerGraph.extras(service), { uid -> playingOf(uid, core, library, engine) }, books, CampPart.speed) { settings.value.playback.rememberPlace }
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
