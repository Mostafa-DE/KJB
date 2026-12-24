package app.lyrify.player

import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.Library
import app.lyrify.library.SongRef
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
) {
    private val log: (String) -> Unit = { NSLog("KJB: ${it.replace("%", "%%")}") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> log("player work failed: ${e::class.simpleName}") })

    val core = PlayerCore(OkioQueueFiles(FileSystem.SYSTEM, folder / "queues.json", folder / "playback.json", folder, scope + Dispatchers.IO, Dispatchers.IO, ::now, log), scope, ::now, log = log)

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    val engine = SlotEngine(newNodes(), Follower(), log, following)

    private val bridge = QueueBridge(engine, repeat = { repeatPlayed(core.book.value.current, core.repeat.value, liveCamp.value) }) { engine.setPlayWhenReady(false) }

    private var ticks: Job? = null

    init {
        core.follow { engine.loaded.getOrNull(engine.index)?.let { PlayerAt(it, engine.positionMs) } }
        scope.launch {
            combine(core.ready.filter { it }, core.book, library) { _, book, songs -> book to songs }
                .distinctUntilChanged { (was, wasSongs), (now, songs) -> songs === wasSongs && movedOnly(was, now) }
                .collect { (book, songs) -> if (songs != null) bridge.sync(book, songs.resolver::find) }
        }
        scope.launch {
            combine(core.book.map { it.current }.distinctUntilChanged { old, new -> old?.source == new?.source }, core.repeat, liveCamp, ::repeatPlayed).collect { if (!(mutant == 41)) engine.setRepeat(it) }
        }
        scope.launch { savePlaces(playing, save = ::savePlace) }
    }

    /** Play or pause; while it plays, the engine is ticked, and once its last sound is out it rests. */
    fun setPlayWhenReady(play: Boolean) {
        engine.setPlayWhenReady(play)
        // A pause before the first tick is no change of [playing].
        if (!play) return savePlace()
        ticks?.cancel()
        ticks = scope.launch {
            while (engine.playWhenReady) {
                if (!(mutant == 40)) engine.tick()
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
        setPlayWhenReady(false)
        engine.release()
        return scope.coroutineContext.job.also { it.cancel() }
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()

    /** Where the queue playing is (its song and position), into `playback.json`. */
    private fun savePlace() {
        val uid = engine.loaded.getOrNull(engine.index) ?: return
        if (!(mutant == 43)) core.savePlace(uid, engine.positionMs)
    }

    private inner class Follower : SlotListener {
        override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
            if (core.book.value.current?.items?.none { it.uid == uid } != false) return
            if (!lap && !(mutant == 42)) core.change { it.at(uid, core.now()) }
            savePlace()
        }

        override fun onPlayingChanged(playing: Boolean) {
            _playing.value = playing
            if (!playing && !engine.playWhenReady) core.flush()
        }

        /** Android's parkAtEnd: KJB waits at its first song, paused; a live Camp's follower goes on from there. */
        override fun onEnded() {
            if ((mutant == 37) || engine.loaded.isEmpty() || (!(mutant == 36) && following())) return
            engine.setPlayWhenReady(false)
            if (!(mutant == 38)) engine.seek(0, 0)
            // The pause stored the end, and a queue of one song starts no other.
            if (!(mutant == 39)) savePlace()
        }
    }

    private companion object {
        /** SlotEngine asks for a tick at least every second. */
        const val TICK_MS: Long = 250
    }
}
