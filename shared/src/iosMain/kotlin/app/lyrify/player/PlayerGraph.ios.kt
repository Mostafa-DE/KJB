@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.player

import app.lyrify.books.BookPlayFilter
import app.lyrify.books.BookStore
import app.lyrify.books.IosBooks
import app.lyrify.books.inBook
import app.lyrify.books.playIsBook
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import app.lyrify.sinceBootNanos
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvents
import app.lyrify.syncFile
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import okio.FileSystem
import okio.Path
import platform.Foundation.NSLog
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock

/**
 * The iPhone's player, built as Android's PlaybackService builds its own (app/player/PlaybackService.kt), one per process:
 * the queues in [folder] ([OkioQueueFiles]), the [bridge][QueueBridge] that hands the queue playing to the [engine] over
 * [newNodes], the engine's songs and places back into the queues, and the sleep timer, the extras and book mode ([SlotParts]).
 * Friends sharing hears its plays ([shareablePlays]); the play counter comes with I3-D6. Public for :shared-ui's
 * IosPlayerPort, never in Swift's header. Main thread only.
 */
@HiddenFromObjC
class IosPlayerGraph internal constructor(
    private val library: StateFlow<LibraryState>,
    /** Today's file of a song (FolderSource.fileOf). */
    fileOf: (SongRef) -> Path?,
    books: BookStore,
    settings: Flow<Settings>,
    folder: Path = IosHuddleGraph.launchFolder(),
    files: FileSystem = FileSystem.SYSTEM,
    private val newNodes: () -> NodeGraph = { AvNodeGraph({ fileOf(SongRef(it)) }) },
    /** A live Camp's follower drives the player (CampPart.following on Android). */
    private val following: () -> Boolean = { false },
    /** The queue of the Camp live now, by the Camp's id (CampPart.liveCamp on Android). */
    val liveCamp: StateFlow<String?> = MutableStateFlow(null),
    /** A live Camp's speed, null outside one (CampPart.speed on Android). */
    campSpeed: StateFlow<Speed?> = MutableStateFlow(null),
    /** The phone, told what to call when iOS ends the background task early. */
    newPhone: (() -> Unit) -> Phone = ::IosPhone,
    /** KJB is in front as the player is made; false also at a launch the person made, if iOS tells the front only after it. */
    front: Boolean = true,
    /** Friends sharing's plays (IosHuddleGraph.played): each play but a book's, on the main thread. */
    shareablePlays: PlayEvents,
    /** Told whether it plays, on the main thread before its next turn: Huddle's song files go on behind KJB while it does (IosHuddleGraph.sounding). */
    tellPlaying: (Boolean) -> Unit,
) {
    private val log: (String) -> Unit = { NSLog("KJB: ${it.replace("%", "%%")}") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> log("player work failed: ${e::class.simpleName}") })

    val core = PlayerCore(OkioQueueFiles(files, folder / "queues.json", folder / "playback.json", folder, scope + Dispatchers.IO, Dispatchers.IO, ::now, ::syncFile, log), scope, ::now, log = log)

    /** Per-song places, speeds and bookmarks, as Android's PlayerGraph.extras: `datastore/song-state.json` in [folder]. */
    val extras = PlayerExtras(OkioSongStateFiles(files, folder / "datastore" / "song-state.json", folder, scope + Dispatchers.IO, ::now, ::syncFile, log), scope, log)

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    private val _transport = MutableStateFlow(Transport())

    /** What the player says, for the screens: read as it changes, never as it only plays on. */
    val transport: StateFlow<Transport> = _transport.asStateFlow()

    internal val engine = SlotEngine(newNodes(), Follower(), log, following)

    private val bridge = QueueBridge(engine, repeat = { repeatPlayed(core.book.value.current, core.repeat.value, liveCamp.value) }) {
        states.pause()
        parts.queueStopped()
    }

    /** Without a book's plays, as Android's service. */
    private val tracker = PlayTracker(BookPlayFilter(shareablePlays) { path -> playIsBook(path, core.book.value.current, (library.value as? LibraryState.Ready)?.library) }::onEvent, ::now)

    /** The queues last given to [bridge]. */
    private var synced = QueueBook()

    private val settings = settings.stateIn(scope, SharingStarted.Eagerly, Settings())

    private val parts: SlotParts = SlotParts(
        engine, core, library, extras, books, campSpeed,
        mode = { this.settings.value.playback.rememberPlace },
        play = ::setPlayWhenReady,
        speedChanged = ::say,
        ticks = { sinceBootNanos() / 1_000_000 },
    )

    /** What calls, outputs and the background do to the player ([phoneNotices] tells it). */
    internal val states: PhoneStates = PhoneStates(
        engine,
        newPhone { states.taskExpired() },
        scope,
        player = ::drive,
        rebuild = ::rebuild,
        // IosPhone logs iOS's code just before.
        refused = { inCall -> log("a Play refused: ${if (inCall) "a call holds the sound" else "iOS gave no sound"}") },
        nowMs = { sinceBootNanos() / 1_000_000 },
        log = log,
        front = front,
    )

    /** The place last told, till the sound of it is out: the screens count on from what they are told. */
    private var ahead: Long? = null

    private val notices = phoneNotices(states, log)

    private var ticks: Job? = null

    init {
        core.follow { engine.loaded.getOrNull(engine.index)?.let { PlayerAt(it, engine.positionMs) } }
        scope.launch {
            combine(core.ready.filter { it }, core.book, library) { _, book, state -> book to (state as? LibraryState.Ready)?.library }
                .distinctUntilChanged { (was, wasSongs), (now, songs) -> songs === wasSongs && movedOnly(was, now) }
                .collect { (book, songs) ->
                    if (songs != null) sync(book, songs)
                    say()
                    // Still asked to play, the next queue would start by itself.
                    if (engine.loaded.isEmpty() && engine.playWhenReady && !following()) states.pause()
                }
        }
        scope.launch {
            combine(core.book.map { it.current }.distinctUntilChanged { old, new -> old?.source == new?.source }, core.repeat, liveCamp, ::repeatPlayed).collect(engine::setRepeat)
        }
        scope.launch { savePlaces(playing, save = ::savePlace) }
        scope.launch { repeatWhilePlaying(playing, POSITION_EVERY_MS, ::heardSoFar) }
        scope.launch { playing.collect { tellPlaying(it) } }
        scope.launch { core.followLibrary(library) }
        scope.launch { parts.run() }
        scope.launch { extras.followLibrary(library) }
    }

    /** The person's Play or Pause. */
    fun setPlayWhenReady(play: Boolean) {
        if (play) {
            // A queue just chosen is loaded before the sound starts, so none of the one before is heard.
            val songs = (library.value as? LibraryState.Ready)?.library
            if (songs != null) sync(core.book.value, songs)
            states.play()
        } else {
            states.pause()
        }
    }

    /** The person's Next. */
    fun next() = skip { engine.toNext() }

    /** The person's Previous. */
    fun previous() = skip { engine.toPrevious(core.repeat.value) }

    fun seekTo(positionMs: Long) {
        engine.seek(engine.index, positionMs.coerceAtLeast(0))
        savePlace()
    }

    /**
     * Not in a book, as Android's session (sessionCommands). In a live Camp's queue they move this player alone: Android
     * hands them to the Camp first (campTap), which the iPhone's Camp has yet to take.
     */
    private fun skip(to: () -> Unit) {
        if (inBook(core.book.value.current)) return
        heardSoFar()
        to()
    }

    /** [book] into the engine. Another queue or a jump moves the player: the tracker hears where the song playing was. */
    private fun sync(book: QueueBook, songs: Library) {
        if (book.currentId != synced.currentId || book.jumps != synced.jumps) heardSoFar()
        synced = book
        bridge.sync(book, songs.resolver::find)
    }

    private fun heardSoFar() = tracker.position(engine.positionMs, playing.value)

    /** A play of the song [uid] begins, where the player is; the one before [ended]. */
    private fun track(uid: Long, ended: PlayEnd) {
        val song = core.book.value.current?.items?.firstOrNull { it.uid == uid }?.song ?: return
        val durationMs = (library.value as? LibraryState.Ready)?.library?.resolver?.find(song)?.durationMs ?: 0
        // Not engine.isPlaying, false till the song's first render: friends would see a pause till the next position.
        tracker.start(song, durationMs, engine.positionMs, playing.value, ended)
    }

    private fun say() {
        // Not engine.isPlaying: that is false from a Play, a seek or a song's start till the first render, which is no stop.
        _transport.value = Transport(connected = true, playing = playing.value, uid = engine.loaded.getOrNull(engine.index), positionMs = engine.positionMs, at = sinceBootNanos() / 1_000_000, speed = engine.speed, durationMs = engine.durationMs)
    }

    /** [say] now; [drive] tells it once more when the sound has passed the place told. */
    private fun sayAhead() {
        say()
        ahead = _transport.value.positionMs
    }

    /** Play or pause; while it plays, the engine is ticked, and once its last sound is out it rests. */
    private fun drive(play: Boolean) {
        val stopped = !engine.running
        engine.setPlayWhenReady(play)
        // A pause before the first tick is no change of [playing].
        if (!play) return savePlace()
        // It goes on from the place last heard, which the screens have counted past, and no tick may have told the stop.
        if (stopped) sayAhead()
        ticks?.cancel()
        ticks = scope.launch {
            var ticked = 0L
            while (engine.playWhenReady) {
                engine.tick()
                if (engine.isPlaying && ahead?.let { engine.positionMs > it } == true) {
                    ahead = null
                    say()
                }
                val wait = if (playing.value || ticked >= FIRST_TICKS_FOR_MS) TICK_MS else FIRST_TICK_MS
                delay(wait)
                ticked += wait
            }
            delay(engine.restInMs)
            engine.rest()
        }
    }

    /** After a media services reset: a new graph, paused at its place till a Play, as Apple asks. */
    fun rebuild() {
        engine.replace(newNodes())
        savePlace()
    }

    /** Its work stopped, the job over once all of it is: for tests, as the process's graph lives as long as KJB. */
    fun close(): Job {
        notices.forEach(NSNotificationCenter.defaultCenter::removeObserver)
        drive(false)
        parts.stopped()
        engine.release()
        return scope.coroutineContext.job.also { it.cancel() }
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()

    /** Where the queue playing is (its song and position), into `playback.json`. */
    private fun savePlace() {
        val uid = engine.loaded.getOrNull(engine.index) ?: return
        core.savePlace(uid, engine.positionMs)
    }

    private inner class Follower : SlotListener {
        override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
            if (core.book.value.current?.items?.any { it.uid == uid } == true) {
                if (!lap) core.change { it.at(uid, core.now()) }
                savePlace()
                track(uid, if (natural) PlayEnd.FINISHED else PlayEnd.UNKNOWN)
            }
            parts.songStarted(uid, lap, natural)
            sayAhead()
        }

        override fun onSeeked(fromMs: Long, toMs: Long) {
            tracker.seeked(fromMs, toMs)
            parts.seeked(toMs)
            sayAhead()
        }

        override fun onPlayingChanged(playing: Boolean) {
            tracker.position(engine.positionMs, playing)
            _playing.value = playing
            if (!playing && !engine.playWhenReady) core.flush()
            parts.playingChanged(playing)
            sayAhead()
        }

        /** Android's parkAtEnd: KJB waits at its first song, paused; a live Camp's follower goes on from there. */
        override fun onEnded() {
            // An emptied player also ends: that play stopped where it was.
            tracker.end(if (engine.loaded.isEmpty()) PlayEnd.STOPPED else PlayEnd.FINISHED)
            if (engine.loaded.isNotEmpty() && !following()) {
                states.pause()
                engine.seek(0, 0)
                // The pause stored the end, and a queue of one song starts no other.
                savePlace()
                // Nor is its next play told as a song started.
                if (engine.loaded.size == 1) track(engine.loaded.single(), PlayEnd.UNKNOWN)
            }
            parts.ended()
        }

        override fun onError(error: SlotError, next: Int) {
            // No song of the queue could be read: the engine stopped by itself.
            if (!engine.playWhenReady) states.pause()
        }
    }

    companion object {
        /** SlotEngine asks for a tick at least every second. */
        private const val TICK_MS: Long = 250

        /** Until the song sounds, so Play turns to Pause as it starts; not for as long as a call or a Camp keeps it silent. */
        private const val FIRST_TICK_MS: Long = 50
        private const val FIRST_TICKS_FOR_MS: Long = 1_000

        /** The process's player, over the iPhone's library. */
        val graph: IosPlayerGraph by lazy {
            val songs = IosLibraryGraph.graph()
            IosPlayerGraph(songs.repository.state, songs.source::fileOf, IosBooks.store(), IosSettings.store().settings, front = UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground, shareablePlays = { IosHuddleGraph.played.trySend(it) }, tellPlaying = { IosHuddleGraph.sounding.value = it })
        }
    }
}

/**
 * The player made as KJB launches (KJBApp.swift), on the main thread: what a call, an output or the background does reaches
 * it from the start, and a launch in the background has it too.
 */
fun startPlayer() {
    IosPlayerGraph.graph
}
