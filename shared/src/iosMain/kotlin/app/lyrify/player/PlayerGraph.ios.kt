@file:OptIn(ExperimentalObjCRefinement::class, ExperimentalForeignApi::class)

package app.lyrify.player

import app.lyrify.audio.OutputKey
import app.lyrify.books.BookChapters
import app.lyrify.books.BookPlayFilter
import app.lyrify.books.BookStore
import app.lyrify.books.IosBooks
import app.lyrify.books.playIsBook
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampView
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.IosPlaylists
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongPicture
import app.lyrify.library.SongRef
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import app.lyrify.sinceBootNanos
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvents
import app.lyrify.syncFile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import okio.FileSystem
import okio.Path
import platform.Foundation.NSLog
import platform.Foundation.NSNotificationCenter
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandHandlerStatus
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue
import platform.posix.CLOCK_UPTIME_RAW
import platform.posix.QOS_CLASS_UTILITY
import platform.posix.clock_gettime_nsec_np
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock

/**
 * The iPhone's player, built as Android's PlaybackService builds its own (app/player/PlaybackService.kt), one per process:
 * the queues in [folder] ([OkioQueueFiles]), the [bridge][QueueBridge] that hands the queue playing to the [engine] over
 * [newNodes], the engine's songs and places back into the queues, and the sleep timer, the extras and book mode ([SlotParts]).
 * Huddle's graph, with the Camp and the songs friends send, comes to it once made ([attach]); till then it is the phone's own.
 * Friends sharing hears its plays ([shareablePlays]); the play counter comes with I3-D6. Public for :shared-ui's
 * IosPlayerPort, never in Swift's header. Main thread only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiddenFromObjC
class IosPlayerGraph(
    private val library: StateFlow<LibraryState>,
    /** Today's file of a library's song (FolderSource.fileOf). */
    private val fileOf: (SongRef) -> Path?,
    books: BookStore,
    chapters: BookChapters,
    settings: Flow<Settings>,
    folder: Path = IosHuddleGraph.launchFolder(),
    files: FileSystem = FileSystem.SYSTEM,
    /** The nodes, reading each song from the file it is told. */
    private val newNodes: ((String) -> Path?) -> NodeGraph = { AvNodeGraph(it) },
    /** The phone, told what to call when iOS ends the background task early. */
    newPhone: (() -> Unit) -> Phone = ::IosPhone,
    /** KJB is in front as the player is made; false also at a launch the person made, if iOS tells the front only after it. */
    front: Boolean = true,
    /** Friends sharing's plays (IosHuddleGraph.played): each play but a book's, on the main thread. */
    shareablePlays: PlayEvents = PlayEvents { IosHuddleGraph.played.trySend(it) },
    /** Told whether sound keeps KJB running ([SlotEngine.rendering]), on the main thread before its next turn: Huddle's song files go on behind KJB while it does (IosHuddleGraph.sounding). */
    tellPlaying: (Boolean) -> Unit = { IosHuddleGraph.sounding.value = it },
    /** Has a button of the lock screen, a car or headphones heard, till what comes back is called ([NowPlaying]); a fake in tests, where nothing presses one. */
    listen: (MPRemoteCommand, (Double?) -> MPRemoteCommandHandlerStatus) -> () -> Unit = ::listenTo,
) {
    private val log: (String) -> Unit = { NSLog("KJB: ${it.replace("%", "%%")}") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> log("player work failed: ${e::class.simpleName}") })

    private val huddle = MutableStateFlow<IosHuddleGraph?>(null)
    private val camp = MutableStateFlow<PlayerCamp?>(null)

    /** This phone's Camp now. */
    val campView: CampView get() = camp.value?.view?.value ?: CampView()

    /** The queue of the Camp live now, by the Camp's id (CampPart.liveCamp on Android). */
    val liveCamp: StateFlow<String?> = camp.flatMapLatest { it?.liveCamp ?: flowOf(null) }.stateIn(scope, SharingStarted.Eagerly, null)

    /** A live Camp's speed, null outside one (CampPart.speed on Android). */
    internal val campSpeed = MutableStateFlow<Speed?>(null)

    /**
     * The song playing, when a Camp or a friend brought it and the library has not read it: it plays on from the file it opened
     * ([AvNodeGraph]) once the Camp ended, which takes back its file and its tags; not after a media services reset, whose new
     * graph has opened none.
     */
    private val received = MutableStateFlow<Song?>(null)

    /** The tags of songs the library lacks, by path (PlayerConnection's `opened` on Android). */
    val arriving: Flow<Map<String, Song>> = combine(huddle.flatMapLatest { it?.files?.arriving ?: flowOf(emptyMap()) }, received) { here, playing -> listOfNotNull(playing).associateBy { it.path } + here }

    /** Every queue's name by its id, as the screens show it: theirs to give, for a Camp's queue made this phone's own ([campSplit]). */
    var names: (QueueBook) -> Map<String, String> = { emptyMap() }

    val core: PlayerCore = PlayerCore(
        OkioQueueFiles(files, folder / "queues.json", folder / "playback.json", folder, scope + Dispatchers.IO, Dispatchers.IO, ::now, ::syncFile, log), scope, ::now, log = log,
        copy = { campCopy(campView, it, playing = it.id == core.book.value.currentId) },
        split = { campSplit(campView, it, playing = it.id == core.book.value.currentId) { names(core.book.value)[it.id] ?: it.source.name } },
    )

    /** Per-song places, speeds and bookmarks, as Android's PlayerGraph.extras: `datastore/song-state.json` in [folder]. */
    val extras = PlayerExtras(OkioSongStateFiles(files, folder / "datastore" / "song-state.json", folder, scope + Dispatchers.IO, ::now, ::syncFile, log), scope, log)

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    private val _transport = MutableStateFlow(Transport())

    /** What the player says, for the screens: read as it changes, never as it only plays on. */
    val transport: StateFlow<Transport> = _transport.asStateFlow()

    internal val engine = SlotEngine(newNodes(::fileAt), Follower(), log, ::following)

    private val bridge = QueueBridge(engine, repeat = { repeatPlayed(core.book.value.current, core.repeat.value, liveCamp.value) }) { putOn ->
        // A live Camp's follower puts its next song on: a pause here would be the person's own, and this phone away from the Camp.
        if (!putOn || !following()) {
            states.pause()
            parts.queueStopped()
        }
    }

    /** Without a book's plays, as Android's service. */
    private val tracker = PlayTracker(BookPlayFilter(shareablePlays) { path -> playIsBook(path, core.book.value.current, (library.value as? LibraryState.Ready)?.library) }::onEvent, ::now)

    /** The queues last given to [bridge]. */
    private var synced = QueueBook()

    private val settings = settings.stateIn(scope, SharingStarted.Eagerly, Settings())

    private val parts: SlotParts = SlotParts(
        engine, core, library, extras, books, chapters, campSpeed,
        mode = { this.settings.value.playback.rememberPlace },
        play = ::setPlayWhenReady,
        speedChanged = ::say,
        ticks = { sinceBootNanos() / 1_000_000 },
    )

    private val phone = newPhone { states.taskExpired() }

    /** What calls, outputs and the background do to the player ([phoneNotices] tells it). */
    internal val states: PhoneStates = PhoneStates(
        engine,
        phone,
        scope,
        player = ::drive,
        rebuild = ::rebuild,
        // IosPhone logs iOS's code just before.
        refused = { inCall ->
            log("a Play refused: ${if (inCall) "a call holds the sound" else "iOS gave no sound"}")
            nowPlaying.refused()
            if (states.tappedInFront) extras.say(ExtrasSaid.Refused)
        },
        nowMs = { sinceBootNanos() / 1_000_000 },
        log = log,
        front = front,
    )

    /** The output KJB plays on. */
    val output: StateFlow<OutputKey> get() = states.route

    /** The place last told, till the sound of it is out: the screens count on from what they are told. */
    private var ahead: Long? = null

    private val notices = phoneNotices(states, core::flush, log)

    private var ticks: Job? = null

    init {
        core.follow { engine.loaded.getOrNull(engine.index)?.let { PlayerAt(it, engine.positionMs) } }
        scope.launch {
            // Huddle too, whose songs the library lacks.
            combine(core.ready.filter { it }, core.book, library, huddle) { _, book, state, huddle -> Triple(book, (state as? LibraryState.Ready)?.library, huddle) }
                .distinctUntilChanged { (was, wasSongs, had), (now, songs, huddle) -> songs === wasSongs && huddle === had && movedOnly(was, now) }
                .collect { (book, songs) ->
                    // Read first, as the engine pauses itself once emptied.
                    val asked = engine.playWhenReady
                    if (songs != null) sync(book, songs)
                    say()
                    // As the person's own pause: a call's hold ends, and in the background the session goes back.
                    if (engine.loaded.isEmpty() && asked && !following()) states.pause()
                }
        }
        scope.launch {
            combine(core.book.map { it.current }.distinctUntilChanged { old, new -> old?.source == new?.source }, core.repeat, liveCamp, ::repeatPlayed).collect(engine::setRepeat)
        }
        scope.launch { savePlaces(playing, save = ::savePlace) }
        scope.launch { repeatWhilePlaying(playing, POSITION_EVERY_MS, ::heardSoFar) }
        scope.launch { engine.rendering.collect { tellPlaying(it) } }
        scope.launch { core.followLibrary(library) }
        scope.launch { parts.run() }
        scope.launch { extras.followLibrary(library) }
    }

    private val nowPlaying: NowPlaying = NowPlaying(this, library, this.settings, campSpeed, { path -> SongPicture.of(path, fileOf(SongRef(path)), huddle.value?.fileOf(path)) }, scope, listen)

    /**
     * Huddle's graph once it is made, off the main thread, which never waits for it: its Camp drives this player from now on, and
     * its song files play here. Called once, as KJB launches ([startPlayer]).
     */
    fun attach(huddle: IosHuddleGraph, favourites: Flow<List<SongRef>>) {
        this.huddle.value = huddle
        val slot = SlotCamp(
            huddle.camp,
            engine,
            core,
            { states },
            library.map { (it as? LibraryState.Ready)?.library }.stateIn(scope, SharingStarted.Eagerly, null),
            favourites,
            huddle::hashOf,
            preferred = { song -> huddle.files.incoming.value.values.any { it.saved == song.path } },
            lateMs = { settings.value.camp.lateMs[output.value.id]?.toLong() ?: 0 },
            scope,
            // The Camp's own two clocks (IosHuddleGraph.camp).
            bootMs = { sinceBootNanos() / 1_000_000 },
            awakeNs = { clock_gettime_nsec_np(CLOCK_UPTIME_RAW.toUInt()).toLong() },
            campSpeed,
        )
        attach(slot)
        slot.connect()
    }

    internal fun attach(camp: PlayerCamp) {
        this.camp.value = camp
        states.attach(camp)
    }

    private fun following(): Boolean = camp.value?.following == true

    private fun campTap(action: CampAction, toMs: Long?): Boolean = camp.value?.tap(action, toMs) == true

    private fun fileAt(path: String): Path? = fileOf(SongRef(path)) ?: huddle.value?.fileOf(path)

    /** The song [ref] names: the library's, one received, or the one playing whose file and tags the Camp's end took back. */
    private fun find(songs: Library, ref: SongRef): Song? = songs.resolver.find(ref) ?: huddle.value?.received(ref.path) ?: received.value?.takeIf { it.path == ref.path }

    /** The person's Play or Pause, [tapped] in KJB or pressed on the lock screen or headphones. */
    fun setPlayWhenReady(play: Boolean, tapped: Boolean = false) {
        if (play) {
            // A queue just chosen is loaded before the sound starts, so none of the one before is heard.
            val songs = (library.value as? LibraryState.Ready)?.library
            if (songs != null) sync(core.book.value, songs)
            states.play(tapped)
        } else {
            states.pause()
        }
    }

    /** The person's Next. */
    fun next() {
        heardSoFar()
        personMove(CampAction.NEXT, null, core, engine, ::campTap)
    }

    /** The person's Previous. */
    fun previous() {
        heardSoFar()
        personMove(CampAction.PREVIOUS, null, core, engine, ::campTap)
    }

    fun seekTo(positionMs: Long) {
        if (personMove(CampAction.SEEK, positionMs.coerceAtLeast(0), core, engine, ::campTap)) savePlace()
    }

    /** A live Camp's start is held, which is no stop; one a call takes is. */
    private val holding: Boolean get() = engine.campHolding && !engine.suppressed

    /** [book] into the engine. Another queue or a jump moves the player: the tracker hears where the song playing was. */
    private fun sync(book: QueueBook, songs: Library) {
        if (book.currentId != synced.currentId || book.jumps != synced.jumps) heardSoFar()
        synced = book
        bridge.sync(book) { find(songs, it) }
    }

    private fun heardSoFar() = tracker.position(engine.positionMs, playing.value)

    /** A play of the song [uid] begins, where the player is; the one before [ended]. */
    private fun track(uid: Long, ended: PlayEnd) {
        val song = core.book.value.current?.items?.firstOrNull { it.uid == uid }?.song ?: return
        val durationMs = (library.value as? LibraryState.Ready)?.library?.let { find(it, song) }?.durationMs ?: 0
        // Not engine.isPlaying, false till the song's first render: friends would see a pause till the next position.
        tracker.start(song, durationMs, engine.positionMs, playing.value, ended)
    }

    private fun say() {
        // Not engine.isPlaying: that is false from a Play, a seek or a song's start till the first render, which is no stop. Nor is
        // a held start ([holding]).
        _transport.value = Transport(connected = true, playing = playing.value || holding, uid = engine.loaded.getOrNull(engine.index), positionMs = engine.positionMs, at = sinceBootNanos() / 1_000_000, speed = engine.speed, durationMs = engine.durationMs)
    }

    /** [say] now; [drive] tells it once more when the sound has passed the place told. */
    private fun sayAhead() {
        say()
        ahead = _transport.value.positionMs
    }

    /** Play or pause; while it plays, the engine is ticked, and once its last sound is out it rests. */
    private fun drive(play: Boolean) {
        val stopped = !engine.running
        val told = _transport.value.playing
        engine.setPlayWhenReady(play)
        // A pause before the first tick, or in a live Camp's hold, is no change of [playing].
        if (!play) {
            if (_transport.value.playing) {
                say()
                camp.value?.stir()
            } else if (!told) {
                nowPlaying.anew()
            }
            return savePlace()
        }
        // It goes on from the place last heard, which the screens have counted past, and no tick may have told the stop.
        if (stopped) sayAhead()
        ticks?.cancel()
        ticks = scope.launch {
            engine.keepTicking {
                val out = engine.isPlaying && ahead?.let { engine.positionMs > it } == true
                if (out) ahead = null
                val told = _transport.value.playing
                if (out || holding && !told || engine.suppressed && told && !playing.value) say()
            }
        }
    }

    /** After a media services reset: a new graph, paused at its place till a Play, as Apple asks. */
    fun rebuild() {
        engine.replace(newNodes(::fileAt))
        savePlace()
        // A held start stops with no change of [playing].
        say()
        nowPlaying.again()
    }

    /** Its work stopped, the job over once all of it is: for tests, as the process's graph lives as long as KJB. */
    fun close(): Job {
        notices.forEach(NSNotificationCenter.defaultCenter::removeObserver)
        drive(false)
        parts.stopped()
        engine.release()
        nowPlaying.close()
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
            val path = core.book.value.current?.items?.firstOrNull { it.uid == uid }?.song?.path
            if (received.value?.path != path) received.value = path?.let { huddle.value?.received(it) }
            parts.songStarted(uid, lap, natural)
            sayAhead()
            camp.value?.stir()
        }

        override fun onSeeked(fromMs: Long, toMs: Long) {
            // The engine names no new song when the same one goes on again after its end (a live Camp's follower, the queue parked): a play of its own.
            if (tracker.idle) engine.loaded.getOrNull(engine.index)?.let { track(it, PlayEnd.UNKNOWN) } else tracker.seeked(fromMs, toMs)
            parts.seeked(toMs)
            sayAhead()
        }

        override fun onPlayingChanged(playing: Boolean) {
            tracker.position(engine.positionMs, playing)
            _playing.value = playing
            if (!playing && !engine.playWhenReady) core.flush()
            parts.playingChanged(playing)
            sayAhead()
            camp.value?.stir()
        }

        /** Android's parkAtEnd: KJB waits at its first song, paused; a live Camp's follower goes on from there. */
        override fun onEnded() {
            whyTold += "THE QUEUE ENDED"
            // An emptied player also ends: that play stopped where it was.
            tracker.end(if (engine.loaded.isEmpty()) PlayEnd.STOPPED else PlayEnd.FINISHED)
            if (engine.loaded.isNotEmpty() && !following()) {
                states.pause()
                engine.pauseAtQueueEnd()
                engine.seek(0, 0)
                // The pause stored the end, and a queue of one song starts no other.
                savePlace()
            } else if (!following()) {
                states.emptied()
            }
            parts.ended()
            camp.value?.stir()
        }

        override fun onError(error: SlotError, next: Int) {
            // No song of the queue could be read: the engine stopped by itself.
            if (!engine.playWhenReady) states.pause()
            camp.value?.stir()
        }
    }

    companion object {
        /** The process's player, over the iPhone's library. */
        val graph: IosPlayerGraph by lazy {
            val songs = IosLibraryGraph.graph()
            IosPlayerGraph(songs.repository.state, songs.source::fileOf, IosBooks.store(), IosBooks.chapters(), IosSettings.store().settings, front = UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground)
        }
    }
}

/**
 * The player made as KJB launches (KJBApp.swift), on the main thread: what a call, an output or the background does reaches
 * it from the start, and a launch in the background has it too. Huddle's graph comes to it once made.
 */
fun startPlayer() {
    val player = IosPlayerGraph.graph
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)) {
        val huddle = IosHuddleGraph.graph()
        val favourites = IosPlaylists.store().songs
        dispatch_async(dispatch_get_main_queue()) { player.attach(huddle, favourites) }
    }
}
