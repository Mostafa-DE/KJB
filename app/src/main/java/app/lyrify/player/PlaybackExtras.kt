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
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

// Speed and pitch with a speed of a song's own, Repeat a part (A-B), bookmarks and Remember my place (milestone P2): the
// rules as pure functions over [SongState] (kept in `song-state.json`, SongStateStore.kt), [PlayerExtras] (what the
// screens and the service share), and [ExtrasDriver], which applies them to the player, are :shared's
// player/PlaybackExtras.kt. Here the service hands it the engine.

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
