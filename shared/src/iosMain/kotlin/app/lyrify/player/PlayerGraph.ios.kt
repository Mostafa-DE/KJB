package app.lyrify.player

import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.Library
import app.lyrify.library.SongRef
import app.lyrify.sinceBootNanos
import app.lyrify.syncFile
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import okio.FileSystem
import okio.Path
import platform.Foundation.NSLog
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import kotlin.time.Clock

/**
 * The iPhone's player, built as Android's PlaybackService builds its own (app/player/PlaybackService.kt), one per process:
 * the queues in [folder] ([OkioQueueFiles]), the [bridge][QueueBridge] that hands the queue playing to the [engine] over
 * [newNodes], and the engine's songs and places back into the queues. The play counter, books' speed, the library's moved songs
 * and the screens' side come with the items that bring them (I3-D6, I3-D7). Main thread only.
 */
internal class IosPlayerGraph(
    library: StateFlow<Library?>,
    /** Today's file of a song (FolderSource.fileOf). */
    fileOf: (SongRef) -> Path?,
    folder: Path = IosHuddleGraph.kjbFolder(),
    private val newNodes: () -> NodeGraph = { AvNodeGraph({ fileOf(SongRef(it)) }) },
    /** A live Camp's follower drives the player (CampPart.following on Android). */
    private val following: () -> Boolean = { false },
    /** The queue of the Camp live now, by the Camp's id (CampPart.liveCamp on Android). */
    liveCamp: StateFlow<String?> = MutableStateFlow(null),
    /** The phone, told what to call when iOS ends the background task early. */
    newPhone: (() -> Unit) -> Phone = ::IosPhone,
    /** KJB is in front as the player is made; false also at a launch the person made, if iOS tells the front only after it. */
    front: Boolean = true,
) {
    private val log: (String) -> Unit = { NSLog("KJB: ${it.replace("%", "%%")}") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> log("player work failed: ${e::class.simpleName}") })

    val core = PlayerCore(OkioQueueFiles(FileSystem.SYSTEM, folder / "queues.json", folder / "playback.json", folder, scope + Dispatchers.IO, Dispatchers.IO, ::now, ::syncFile, log), scope, ::now, log = log)

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    val engine = SlotEngine(newNodes(), Follower(), log, following)

    private val bridge = QueueBridge(engine, repeat = { repeatPlayed(core.book.value.current, core.repeat.value, liveCamp.value) }) { states.pause() }

    /** What calls, outputs and the background do to the player ([phoneNotices] tells it). */
    val states: PhoneStates = PhoneStates(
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

    private val notices = phoneNotices(states, log)

    private var ticks: Job? = null

    init {
        core.follow { engine.loaded.getOrNull(engine.index)?.let { PlayerAt(it, engine.positionMs) } }
        scope.launch {
            combine(core.ready.filter { it }, core.book, library) { _, book, songs -> book to songs }
                .distinctUntilChanged { (was, wasSongs), (now, songs) -> songs === wasSongs && movedOnly(was, now) }
                .collect { (book, songs) ->
                    if (songs != null) bridge.sync(book, songs.resolver::find)
                    // Still asked to play, the next queue would start by itself.
                    if (engine.loaded.isEmpty() && engine.playWhenReady && !following()) states.pause()
                }
        }
        scope.launch {
            combine(core.book.map { it.current }.distinctUntilChanged { old, new -> old?.source == new?.source }, core.repeat, liveCamp, ::repeatPlayed).collect(engine::setRepeat)
        }
        scope.launch { savePlaces(playing, save = ::savePlace) }
    }

    /** The person's Play or Pause. */
    fun setPlayWhenReady(play: Boolean) = if (play) states.play() else states.pause()

    /** Play or pause; while it plays, the engine is ticked, and once its last sound is out it rests. */
    private fun drive(play: Boolean) {
        engine.setPlayWhenReady(play)
        // A pause before the first tick is no change of [playing].
        if (!play) return savePlace()
        ticks?.cancel()
        ticks = scope.launch {
            while (engine.playWhenReady) {
                engine.tick()
                delay(TICK_MS)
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
            if (core.book.value.current?.items?.none { it.uid == uid } != false) return
            if (!lap) core.change { it.at(uid, core.now()) }
            savePlace()
        }

        override fun onPlayingChanged(playing: Boolean) {
            _playing.value = playing
            if (!playing && !engine.playWhenReady) core.flush()
        }

        /** Android's parkAtEnd: KJB waits at its first song, paused; a live Camp's follower goes on from there. */
        override fun onEnded() {
            if (engine.loaded.isEmpty() || following()) return
            states.pause()
            engine.seek(0, 0)
            // The pause stored the end, and a queue of one song starts no other.
            savePlace()
        }

        override fun onError(error: SlotError, next: Int) {
            // No song of the queue could be read: the engine stopped by itself.
            if (!engine.playWhenReady) states.pause()
        }
    }

    companion object {
        /** SlotEngine asks for a tick at least every second. */
        private const val TICK_MS: Long = 250

        /** The process's player, over no library until the iPhone's is handed in (U3h). */
        val graph: IosPlayerGraph by lazy {
            IosPlayerGraph(MutableStateFlow(null), { null }, front = UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground)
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
