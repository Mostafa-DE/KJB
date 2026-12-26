package app.lyrify.player

import app.lyrify.huddle.CampFollower
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The iPhone engine's rules over a fake graph: gapless from one slot to the other, a format change among them, the heard
 * position, seeks, queue edits that never touch the song playing, the queue's end, errors, memory warnings, and the queue
 * bridge driving it. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SlotEngineTest {
    /**
     * Two slots as AVAudioPlayerNode holds them: what is called ([calls], each song by its track number), the files opened
     * ([opened]), what each slot still holds ([scheduled]), the gains, the last renders, each on the node time of the slot's
     * last start, and the segments' completions. A segment played to its end ([finish]) posts its completion for [deliver]
     * to run on the main thread; a stop drops a slot's segments and posts none, as NodeGraph.schedule promises. A stopped
     * slot keeps its last render, as a stale render time would read.
     */
    internal class FakeNodeGraph : NodeGraph {
        val formats = mutableMapOf<String, SongFormat>()
        val calls = mutableListOf<String>()
        val opened = mutableListOf<String>()
        val gains = mutableMapOf<Int, Float>()
        var kept: Set<String> = emptySet()
        private val renders = mutableMapOf<Int, Render>()
        private val held = mutableListOf<Triple<Int, String, () -> Unit>>()
        private val posted = mutableListOf<() -> Unit>()
        private val starts = mutableMapOf<Int, Long>()
        override var pathDelayUs: Long = 0
            get() = field.also { delayAsks++ }

        /** How often [pathDelayUs] was asked. */
        var delayAsks = 0
        override var ioBufferUs: Long = 0
        override var nowNs: Long = 0

        /** The phone starts nothing. */
        var refuses = false

        /** What goes on while it starts. */
        var starting = {}

        /** The phone stops it right after the next schedule. */
        var stopsScheduled = false

        /** The node sample a slot played now starts on. */
        var nodeNow = 0L

        /** How far past its last render a slot played now starts, as AvNodeGraph's two IO buffers. */
        var startFrames = 0L

        /** How far ahead of a render's run [advance] stamps it, as iOS may: an IO buffer, or not at all. */
        var stampAheadMs = 0L

        /** How long after its schedule a slot can sound: played sooner, it starts that late. */
        var prepareMs = 0L
        private var rate = 1f
        private val on = mutableSetOf<Int>()

        /** The slots whose segments [stopItself] took: no play or start till each is stopped or scheduled anew. */
        private val lost = mutableSetOf<Int>()

        /** Per slot, where its last segment starts in its file, its frames, and when it was scheduled. */
        private val froms = mutableMapOf<Int, Long>()
        private val lengths = mutableMapOf<Int, Long>()
        private val scheduledNs = mutableMapOf<Int, Long>()

        private fun name(path: String) = path.substringAfterLast('/').take(2)

        override fun open(path: String): SongFormat? {
            opened += name(path)
            return formats[path]
        }

        override fun schedule(slot: Int, path: String, fromFrame: Long, done: () -> Unit) {
            val call = "schedule $slot ${name(path)} from $fromFrame"
            calls += call
            lost -= slot
            held += Triple(slot, call, done)
            froms[slot] = fromFrame
            lengths[slot] = (formats[path]?.frames ?: 0) - fromFrame
            scheduledNs[slot] = nowNs
            if (stopsScheduled) stopItself()
            stopsScheduled = false
        }

        override fun play(slot: Int, atNodeFrame: Long?): Long {
            calls += "play $slot ${atNodeFrame?.let { "at node $it" } ?: "now"}"
            if (!running && (atNodeFrame != null || slot in lost)) return 0
            running = !refuses
            // As AvNodeGraph.lastRender: none till the next one runs. The one before, stamped ahead, would read as this play's.
            if (stampAheadMs > 0) renders -= slot
            on += slot
            return (atNodeFrame ?: (nodeNow + startFrames)).also { starts[slot] = it }
        }

        override fun stop(slot: Int) {
            calls += "stop $slot"
            on -= slot
            lost -= slot
            held.removeAll { it.first == slot }
        }

        override fun setGain(slot: Int, gain: Float) {
            gains[slot] = gain
        }

        override fun setRate(rate: Float, pitch: Float, keepPitch: Boolean) {
            calls += "rate $rate $pitch $keepPitch"
            this.rate = rate
        }

        override fun lastRender(slot: Int): Render? = renders[slot]

        override var running = false

        override fun start(): Boolean {
            calls += "start"
            if (!running && lost.isNotEmpty()) return false
            starting()
            running = !refuses
            if (refuses) held.clear()
            return running
        }

        override fun rest() {
            calls += "rest"
            running = false
        }

        override fun release() {
            calls += "release"
            running = false
        }

        /** The phone stops it (a call, a new output): what was scheduled is gone, and it tells no render till the next play. */
        fun stopItself() {
            running = false
            renders.clear()
            lost += held.map { it.first }
            held.clear()
            on.clear()
        }

        override fun keepBuffers(paths: Set<String>) {
            kept = paths
        }

        /** The segments [slot] still holds, as they were scheduled. */
        fun scheduled(slot: Int): List<String> = held.filter { it.first == slot }.map { it.second }

        /** [slot] rendered its player time's [frame], at host time [atNs], the clock now. */
        fun render(slot: Int, frame: Long, atNs: Long) {
            nowNs = atNs
            renders[slot] = Render(frame, (starts[slot] ?: 0) + frame, atNs)
        }

        /** The first segment still scheduled on [slot] played to its end: its completion is posted. */
        fun finish(slot: Int) {
            val at = held.indexOfFirst { it.first == slot }
            assertTrue(at >= 0, "nothing scheduled on slot $slot")
            posted += held.removeAt(at).third
        }

        /** Where the song playing is at the speaker now by the node's own clock, whatever its renders are stamped with; null for none. */
        fun earMs(): Long? = on.firstOrNull { nodeNow >= starts.getValue(it) }?.let { ((froms.getValue(it) + nodeNow - starts.getValue(it)) / 48.0 + (unrenderedMs - pathDelayUs / 1_000.0) * rate).toLong() }

        /** Of the time [advance] went on, what no render took yet: less than [ioBufferUs]. */
        var unrenderedMs = 0L

        /**
         * [ms] on, at 48 kHz and the rate set: each slot playing rendered them, [ioBufferUs] at a time when that is longer, and
         * a segment then at its end is told.
         */
        fun advance(ms: Long) {
            nowNs += ms * 1_000_000
            if (!running) return
            unrenderedMs += ms
            val renderedMs = maxOf(ioBufferUs / 1_000, ms)
            if (unrenderedMs < renderedMs) return
            unrenderedMs -= renderedMs
            nodeNow += (renderedMs * 48 * rate).toLong()
            on.forEach { slot ->
                if (nowNs < scheduledNs.getValue(slot) + prepareMs * 1_000_000) {
                    starts[slot] = maxOf(starts.getValue(slot), nodeNow)
                    return@forEach
                }
                val frame = nodeNow - starts.getValue(slot)
                renders[slot] = Render(frame, nodeNow, nowNs + (stampAheadMs - unrenderedMs) * 1_000_000)
                if (frame >= lengths.getValue(slot) && scheduled(slot).isNotEmpty()) finish(slot)
            }
            deliver()
        }

        /** The completions posted run on the main thread. */
        fun deliver() {
            val due = posted.toList()
            posted.clear()
            due.forEach { it() }
        }
    }

    private val songs: List<Song> = (1..4).map { song("Music/Harbour Glass/0$it Paper Lantern $it.flac", album = "Harbour Glass", track = it, durationMs = 180_000) }
    private val items = songs.mapIndexed { at, song -> Projected(at + 1L, song) }
    private val graph = FakeNodeGraph().apply { songs.forEach { formats[it.path] = SongFormat(48_000, frames(180)) } }
    private val heard = mutableListOf<String>()
    private val logged = mutableListOf<String>()
    private var following = false

    /** The owner at the queue's end ([SlotListener.onEnded]): it parks at the first song, paused, as Android's parkAtEnd; none with no song left. */
    private var atEnd: () -> Unit = {
        if (!following && engine.loaded.isNotEmpty()) {
            engine.setPlayWhenReady(false)
            engine.seek(0, 0)
        }
    }

    /** The owner hearing a song start: nothing, or Remember my place's seek (PlaybackExtras.songStarted on Android). */
    private var atStart: (Long) -> Unit = {}
    private val engine = SlotEngine(
        graph,
        object : SlotListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                heard += "started $uid lap $lap natural $natural"
                atStart(uid)
            }

            override fun onSeeked(fromMs: Long, toMs: Long) {
                heard += "seeked $fromMs $toMs"
            }

            override fun onPlayingChanged(playing: Boolean) {
                heard += "playing $playing"
            }

            override fun onEnded() {
                heard += "ended"
                atEnd()
            }

            override fun onError(error: SlotError, next: Int) {
                heard += "error $error next $next"
            }
        },
        log = { logged += it },
    ) { following }

    /** [seconds] of a song at 48 kHz, in frames. */
    private fun frames(seconds: Long): Long = seconds * 48_000

    private fun playing(from: List<Projected> = items, index: Int = 0) {
        engine.load(from, index, 0)
        engine.setPlayWhenReady(true)
    }

    /** Song 1 rendered to its last frame and song 2 [frame] into slot 1, song 1's done still on its way; calls and heard cleared. */
    private fun nextStarted(frame: Long = 4_800) {
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.render(0, frames(180), atNs = 2_000)
        graph.render(1, frame, atNs = 2_000)
        graph.calls.clear()
        heard.clear()
    }

    /**
     * Song 3 250 ms in after the player went on by itself from song 2, song 2's done still on its way, through a bridge
     * that synced [first] of the album played from song 1. The book follows the player to song 2 as the owner does, a
     * change of place only, so it never reaches sync. Calls and heard cleared.
     */
    private fun wentOnByItself(first: (QueueBook) -> QueueBook = { it }): Triple<QueueBridge, QueueBook, List<Long>> {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }
        val book = first(QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass"), now = 1).book)
        bridge.sync(book, find)
        engine.setPlayWhenReady(true)
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.finish(0)
        graph.deliver()
        val uids = engine.loaded
        val atSong2 = book.at(uids[1], now = 2)
        assertTrue(movedOnly(book, atSong2))
        graph.pathDelayUs = 150_000
        graph.render(1, frames(176), atNs = 2_000)
        engine.tick()
        graph.render(1, frames(180), atNs = 3_000)
        graph.render(0, 19_200, atNs = 3_000)
        graph.calls.clear()
        heard.clear()
        return Triple(bridge, atSong2, uids)
    }

    @Test
    fun `T-I3-1 the next song is scheduled on the other slot and starts on the sample after the boundary`() {
        graph.nodeNow = 9_000_000
        playing()
        graph.render(0, frames(170), atNs = 1_000)
        engine.tick()
        // 10 s from its end the next song waits: till then a queue edit costs the graph nothing.
        assertEquals(listOf("schedule 0 01 from 0", "play 0 now"), graph.calls)
        graph.render(0, frames(176), atNs = 2_000)
        engine.tick()
        // 4 s of the first song left at its last render: the second starts on the node sample right after them.
        assertEquals(listOf("schedule 1 02 from 0", "play 1 at node ${9_000_000 + frames(180)}"), graph.calls.drop(2))
        graph.finish(0)
        graph.deliver()
        assertEquals("stop 0", graph.calls.last())
        assertEquals(1, engine.index)
        assertEquals("started 2 lap false natural true", heard.last())
        // The song after it goes back to the first slot, timed on the second's clock.
        graph.render(1, frames(176), atNs = 3_000)
        engine.tick()
        assertEquals(listOf("schedule 0 03 from 0", "play 0 at node ${9_000_000 + frames(360)}"), graph.calls.takeLast(2))
    }

    @Test
    fun `a song is heard once its start is past the speaker's delay and at once where it runs on from the one before`() {
        graph.pathDelayUs = 40_000
        playing()
        graph.render(0, 1_920, atNs = 1_000)
        assertTrue(engine.isPlaying)
        assertFalse(engine.isHeard, "still on its way to the speaker")
        graph.render(0, 1_968, atNs = 2_000)
        assertTrue(engine.isHeard)
        graph.render(0, frames(176), atNs = 3_000)
        engine.tick()
        graph.render(0, frames(180), atNs = 4_000)
        graph.render(1, 480, atNs = 4_000)
        assertEquals(1, engine.index)
        assertTrue(engine.isHeard, "run on")
        engine.seek(1, 60_000)
        graph.render(0, 480, atNs = 5_000)
        assertFalse(engine.isHeard, "after a seek")
        graph.render(0, 1_968, atNs = 6_000)
        assertTrue(engine.isHeard)
        engine.setPlayWhenReady(false)
        assertFalse(engine.isHeard)
    }

    @Test
    fun `a song's length is its file's once opened to play and stays through a pause`() {
        graph.formats[songs[0].path] = SongFormat(44_100, 170L * 44_100)
        engine.load(items, 0, 0)
        assertEquals(0L, engine.durationMs)
        engine.setPlayWhenReady(true)
        assertEquals(170_000L, engine.durationMs)
        engine.setPlayWhenReady(false)
        assertEquals(170_000L, engine.durationMs)
        engine.seek(1, 0)
        assertEquals(0L, engine.durationMs, "the next song, not opened yet")
    }

    @Test
    fun `T-I3-2 a different sample rate sends the next song to the other slot started at the boundary`() {
        graph.formats[songs[1].path] = SongFormat(44_100, 180L * 44_100)
        graph.formats[songs[2].path] = SongFormat(44_100, 180L * 44_100)
        graph.nodeNow = 1_000_000
        playing()
        graph.render(0, frames(178), atNs = 50_000_000_000)
        engine.tick()
        // 2 s of the first song left, counted at its own 48 kHz.
        assertEquals(listOf("schedule 1 02 from 0", "play 1 at node ${1_000_000 + frames(180)}"), graph.calls.drop(2))
        graph.finish(0)
        graph.deliver()
        assertEquals("stop 0", graph.calls.last())
        assertEquals(1, engine.index)
        assertEquals("started 2 lap false natural true", heard.last())
        // The song after it, at the same 44.1 kHz, is counted at that rate.
        graph.render(1, 176L * 44_100, atNs = 228_000_000_000)
        engine.tick()
        assertEquals(listOf("schedule 0 03 from 0", "play 0 at node ${1_000_000 + frames(180) + 180L * 44_100}"), graph.calls.takeLast(2))
    }

    @Test
    fun `a speed change leaves the next song's start on its sample and a queue change takes it back from the other slot alone`() {
        playing()
        engine.volume = 0.5f
        graph.render(0, frames(178), atNs = 50_000_000_000)
        engine.tick()
        assertEquals(listOf("schedule 1 02 from 0", "play 1 at node ${frames(180)}"), graph.calls.drop(2))
        assertEquals(mapOf(0 to 0.5f, 1 to 0.5f), graph.gains)
        graph.calls.clear()
        // The node time counts song frames before the speed unit, so the boundary's sample stays the boundary's.
        engine.setSpeed(2f, 1f, keepPitch = false)
        engine.tick()
        assertEquals(listOf("rate 2.0 1.0 false"), graph.calls)
        engine.apply(Edit.Move(1, 3))
        assertEquals(listOf("rate 2.0 1.0 false", "stop 1", "schedule 1 03 from 0", "play 1 at node ${frames(180)}"), graph.calls)
        assertEquals(0, engine.index)
    }

    @Test
    fun `a queue change inside the look-ahead schedules the other slot again and leaves the song playing untouched`() {
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        heard.clear()
        graph.nowNs = 1_100
        engine.apply(Edit.Move(1, 3))
        assertEquals(listOf("stop 1", "schedule 1 03 from 0", "play 1 at node ${frames(180)}"), graph.calls)
        assertEquals(listOf("schedule 0 01 from 0"), graph.scheduled(0))
        assertTrue(engine.isPlaying)
        assertEquals(176_000L, engine.positionMs)
        engine.tick()
        assertEquals(listOf("stop 1", "schedule 1 03 from 0", "play 1 at node ${frames(180)}"), graph.calls)
        assertEquals(listOf("schedule 0 01 from 0"), graph.scheduled(0))
        graph.finish(0)
        graph.deliver()
        assertEquals(listOf("started 3 lap false natural true"), heard)
        assertEquals(listOf(1L, 3L, 4L, 2L), engine.loaded)
    }

    @Test
    fun `the song playing whose file moved plays on from the file its slot opened and keeps that file's buffers`() {
        playing(index = 1)
        graph.render(0, frames(30), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        val moved = song("Music/Harbour Glass/Disc 1/02 Paper Lantern 2.flac", album = "Harbour Glass", track = 2, durationMs = 180_000)
        graph.formats[moved.path] = SongFormat(48_000, frames(180))
        engine.apply(Edit.Replace(1, Projected(2, moved)))
        assertEquals(emptyList(), graph.calls)
        assertEquals(listOf("schedule 0 02 from 0"), graph.scheduled(0))
        assertTrue(engine.isPlaying)
        assertEquals(30_000L, engine.positionMs)
        engine.memoryWarning()
        assertEquals(setOf(songs[1].path, songs[2].path), graph.kept)
    }

    @Test
    fun `the song playing taken out goes on with the next song that stayed from its start`() {
        playing(index = 1)
        graph.render(0, frames(30), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        heard.clear()
        engine.apply(Edit.Remove(1, 2))
        assertEquals(listOf("stop 0", "schedule 0 04 from 0", "play 0 now"), graph.calls)
        assertEquals(listOf("started 4 lap false natural false"), heard)
        assertEquals(1, engine.index)
    }

    @Test
    fun `the heard position right at a render is the render minus the path delay times the rate`() {
        graph.pathDelayUs = 40_000
        engine.setSpeed(1.25f, 1f, keepPitch = true)
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        assertEquals(40L, engine.pathDelayMs)
        assertEquals(1.25f, engine.speed)
        // 40 ms of the speaker's path are 50 ms of the song at 1.25.
        assertEquals(9_950L, engine.positionMs)
        engine.seek(0, 60_000)
        graph.render(0, frames(1), atNs = 2_000)
        assertEquals(60_950L, engine.positionMs)
        assertEquals("rate 1.25 1.0 true", graph.calls.first())
    }

    @Test
    fun `a seek reschedules from the new frame and reads as not playing till the next render`() {
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        engine.tick()
        assertTrue(engine.isPlaying)
        graph.calls.clear()
        heard.clear()
        graph.nowNs = 1_500
        engine.seek(0, 60_000)
        assertEquals(listOf("stop 0", "schedule 0 01 from ${frames(60)}", "play 0 now"), graph.calls)
        assertEquals(listOf("seeked 10000 60000"), heard)
        // The render from before the seek is not the new place's.
        assertFalse(engine.isPlaying)
        assertEquals(60_000L, engine.positionMs)
        graph.render(0, 0, atNs = 1_600)
        assertTrue(engine.isPlaying)
        assertEquals(60_000L, engine.positionMs)
    }

    @Test
    fun `a tick between a seek and its first render tells no stop but one with no render for a second does`() {
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        engine.tick()
        heard.clear()
        engine.seek(0, 60_000)
        engine.tick()
        graph.render(0, 480, atNs = 80_000_000)
        engine.tick()
        assertEquals(listOf("seeked 10000 60000"), heard)
        engine.seek(0, 90_000)
        graph.nowNs += 1_000_000_000
        engine.tick()
        assertEquals("playing false", heard.last())
    }

    @Test
    fun `a pause and a call and a graph that stopped between a seek and its first render are told as a stop`() {
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        engine.tick()
        engine.seek(0, 60_000)
        engine.tick()
        engine.setPlayWhenReady(false)
        assertEquals("playing false", heard.last())
        engine.setPlayWhenReady(true)
        graph.render(0, 480, atNs = 2_000)
        engine.tick()
        assertEquals("playing true", heard.last())
        engine.suppressed = true
        engine.seek(0, 90_000)
        engine.tick()
        assertEquals("playing false", heard.last())
        engine.suppressed = false
        engine.playAgain()
        graph.render(0, 480, atNs = 3_000)
        engine.tick()
        assertEquals("playing true", heard.last())
        engine.seek(0, 120_000)
        graph.stopItself()
        engine.tick()
        assertEquals("playing false", heard.last())
    }

    @Test
    fun `a graph the phone stopped just as a song was scheduled starts for nothing but that song scheduled again`() {
        engine.load(items, 0, 0)
        engine.setPlayWhenReady(true)
        graph.stopsScheduled = true
        engine.seek(0, 90_000)
        assertFalse(graph.start(), "started with nothing scheduled")
        graph.play(1, 48_000)
        assertFalse(engine.running, "started for a next song")
        engine.playAgain()
        assertTrue(engine.running)
        assertEquals(1, graph.scheduled(0).size)
    }

    @Test
    fun `F-14 a memory warning keeps only the current and next song`() {
        playing(index = 1)
        engine.memoryWarning()
        assertEquals(setOf(songs[1].path, songs[2].path), graph.kept)
        engine.setRepeat(Repeat.ONE)
        engine.memoryWarning()
        assertEquals(setOf(songs[1].path), graph.kept)
    }

    @Test
    fun `F-21 the queue's end stops the engine with Repeat off and laps with Repeat all`() {
        playing(items.take(2), index = 1)
        graph.render(0, frames(178), atNs = 1_000)
        engine.tick()
        graph.finish(0)
        graph.deliver()
        // Waits at its first song, paused, nothing scheduled.
        assertEquals(listOf("started 2 lap false natural false", "playing true", "playing false", "ended", "started 1 lap false natural false"), heard)
        assertEquals(listOf("schedule 0 02 from 0", "play 0 now", "stop 0"), graph.calls)
        assertEquals(0, engine.index)
        assertEquals(0L, engine.positionMs)
        assertFalse(engine.playWhenReady)

        engine.seek(1, 0)
        engine.setRepeat(Repeat.ALL)
        engine.setPlayWhenReady(true)
        graph.render(0, frames(178), atNs = 2_000)
        engine.tick()
        assertEquals(listOf("schedule 1 01 from 0", "play 1 at node ${frames(180)}"), graph.calls.takeLast(2))
        graph.finish(0)
        graph.deliver()
        assertEquals(0, engine.index)
        assertEquals("started 1 lap false natural true", heard.last())

        engine.setRepeat(Repeat.ONE)
        graph.render(1, frames(178), atNs = 3_000)
        engine.tick()
        assertEquals(listOf("schedule 0 01 from 0", "play 0 at node ${frames(360)}"), graph.calls.takeLast(2))
        graph.finish(1)
        graph.deliver()
        assertEquals("started 1 lap true natural true", heard.last())
        assertEquals(1, heard.count { it == "ended" })
    }

    /** The last song of two playing at twice the speed over a path of 75 ms, rendered [past] frames past its end; a tick. */
    private fun lastSongPast(past: Long) {
        graph.pathDelayUs = 75_000
        engine.setSpeed(2f, 1f, keepPitch = true)
        playing(items.take(2), index = 1)
        graph.render(0, frames(179), atNs = graph.nowNs + 1)
        engine.tick()
        graph.render(0, frames(180) + past, atNs = graph.nowNs + 1)
        engine.tick()
    }

    @Test
    fun `a last song whose done never comes ends at the tick after its end was heard`() {
        // 75 ms of path and 100 ms of margin are 350 ms of the song at twice the speed.
        lastSongPast(16_800)
        assertTrue(engine.isPlaying)
        assertEquals(1, engine.index)
        graph.render(0, frames(180) + 16_801, atNs = graph.nowNs + 1)
        engine.tick()
        assertEquals(listOf("started 2 lap false natural false", "playing true", "playing false", "ended", "started 1 lap false natural false"), heard)
        assertEquals("stop 0", graph.calls.last())
        assertEquals(0 to 0L, engine.index to engine.positionMs)
        assertFalse(engine.playWhenReady)
        assertFalse(engine.isPlaying)
    }

    @Test
    fun `the tick ends a song by the speed now and from a seek and at its own sample rate`() {
        graph.pathDelayUs = 75_000
        following = true
        // 175 ms of the song, in its own frames.
        fun endsPast(end: Long, past: Long) {
            graph.render(0, end + past, atNs = graph.nowNs + 1)
            engine.tick()
            assertTrue(engine.isPlaying, "ended early")
            graph.render(0, end + past + 1, atNs = graph.nowNs + 1)
            engine.tick()
            assertFalse(engine.isPlaying, "not ended")
            engine.setPlayWhenReady(false)
        }
        engine.setSpeed(2f, 1f, keepPitch = true)
        playing(items.take(1))
        graph.render(0, frames(179), atNs = graph.nowNs + 1)
        engine.tick()
        engine.setSpeed(1f, 1f, keepPitch = true)
        endsPast(frames(180), past = 8_400)

        playing(items.take(1))
        engine.seek(0, 179_900)
        endsPast(4_800, past = 8_400)

        graph.formats[songs[0].path] = SongFormat(44_100, 180L * 44_100)
        playing(items.take(1))
        endsPast(180L * 44_100, past = 7_717)
    }

    @Test
    fun `three songs none of whose dones comes all play and the queue parks`() {
        playing(items.take(3))
        for ((at, slot) in listOf(0, 1, 0).withIndex()) {
            graph.render(slot, frames(176), atNs = graph.nowNs + 1)
            engine.tick()
            assertEquals(at, engine.index)
            graph.render(slot, frames(180) + 4_801, atNs = graph.nowNs + 1)
            // The next song started on the sample after this one's last.
            if (at < 2) graph.render(1 - slot, 4_801, atNs = graph.nowNs)
            engine.tick()
        }
        assertEquals(listOf("started 2 lap false natural true", "started 3 lap false natural true", "playing false", "ended", "started 1 lap false natural false"), heard.drop(2))
        assertEquals(listOf("no done for song 3, ended by the tick"), logged)
        assertEquals(0 to 0L, engine.index to engine.positionMs)
        assertFalse(engine.playWhenReady)
        assertFalse(engine.isPlaying)
    }

    @Test
    fun `a last song ends once whichever of its done and the tick comes first`() {
        following = true
        lastSongPast(16_800)
        graph.finish(0)
        graph.render(0, frames(180) + 16_801, atNs = graph.nowNs + 1)
        engine.tick()
        graph.deliver()
        engine.tick()
        assertEquals(listOf("playing false", "ended"), heard.takeLast(2))
        assertEquals(1, heard.count { it == "ended" })
        assertEquals(180_000L, engine.positionMs)
        assertEquals(listOf("no done for song 2, ended by the tick"), logged)

        engine.setPlayWhenReady(false)
        heard.clear()
        logged.clear()
        lastSongPast(16_800)
        graph.finish(0)
        graph.deliver()
        graph.render(0, frames(180) + 16_801, atNs = graph.nowNs + 1)
        engine.tick()
        assertEquals(1, heard.count { it == "ended" })
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a done after the tick ended its song leaves a Play or a seek or another song since alone`() {
        val since = listOf(
            { engine.setPlayWhenReady(true) },
            { engine.seek(0, 60_000); engine.setPlayWhenReady(true) },
            { engine.load(items.drop(2), 0, 0); engine.setPlayWhenReady(true) },
        )
        for ((at, again) in since.withIndex()) {
            lastSongPast(16_800)
            graph.finish(0)
            graph.render(0, frames(180) + 16_801, atNs = graph.nowNs + 1)
            engine.tick()
            assertFalse(engine.playWhenReady, "$at")
            again()
            heard.clear()
            graph.calls.clear()
            graph.deliver()
            engine.tick()
            assertEquals(emptyList(), heard, "$at")
            assertEquals(emptyList(), graph.calls, "$at")
            assertTrue(engine.playWhenReady)
            engine.setPlayWhenReady(false)
        }
    }

    @Test
    fun `a next song left to the end plays at the tick after the end was heard when no done comes`() {
        fun past(end: Long, atNs: Long) {
            graph.render(0, end + 4_801, atNs)
            engine.tick()
        }
        // One that cannot be read is told, and the one after it plays.
        val gone = graph.formats.remove(songs[1].path)!!
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        past(frames(180), atNs = 2_000)
        assertEquals(listOf("started 2 lap false natural true", "error UNREADABLE next 2", "started 3 lap false natural false"), heard.takeLast(3))
        graph.formats[songs[1].path] = gone

        // One with no time left for a start on the sample, the song itself for Repeat one.
        graph.ioBufferUs = 20_000
        engine.setRepeat(Repeat.ONE)
        engine.seek(0, 179_990)
        past(480, atNs = 3_000)
        assertEquals("started 1 lap true natural true", heard.last())
        assertEquals(listOf("stop 0", "schedule 0 01 from 0", "play 0 now"), graph.calls.takeLast(3))

        // One put after the last song once that song's end was rendered.
        engine.setRepeat(Repeat.OFF)
        engine.load(items.take(1), 0, 0)
        graph.render(0, frames(180) + 100, atNs = 4_000)
        engine.tick()
        engine.apply(Edit.Insert(1, items.subList(1, 2)))
        past(frames(180), atNs = 5_000)
        assertEquals("started 2 lap false natural true", heard.last())
        assertEquals(1, engine.index)
    }

    /** Song 1 heard to [ms], then the phone stopped the graph; calls and heard cleared. */
    private fun stoppedAt(ms: Long) {
        playing()
        graph.render(0, ms * 48, atNs = graph.nowNs + 1)
        engine.tick()
        graph.stopItself()
        graph.calls.clear()
        heard.clear()
    }

    @Test
    fun `the place stays the last heard one when the phone stops the graph`() {
        graph.pathDelayUs = 40_000
        stoppedAt(100_000)
        assertEquals(99_960L, engine.positionMs)
        engine.tick()
        assertEquals(listOf("playing false"), heard)
        assertEquals(99_960L, engine.positionMs)
        assertTrue(engine.playWhenReady)
        engine.setPlayWhenReady(false)
        assertEquals(99_960L, engine.positionMs)
        engine.setPlayWhenReady(true)
        assertEquals("schedule 0 01 from ${99_960L * 48}", graph.calls[graph.calls.size - 2])
    }

    @Test
    fun `a book's part the phone stops at another speed goes on from the place last heard`() {
        graph.pathDelayUs = 200_000
        engine.setSpeed(1.5f, 1f, keepPitch = true)
        playing(index = 1)
        graph.render(0, frames(100), atNs = 1_000)
        engine.tick()
        graph.stopItself()
        // The path's 200 ms are 300 ms of the part.
        assertEquals(99_700L, engine.positionMs)
        engine.playAgain()
        assertEquals("schedule 0 02 from ${99_700L * 48}", graph.calls[graph.calls.size - 2])
        graph.render(0, frames(10), atNs = 2_000)
        assertEquals(109_400L, engine.positionMs)
    }

    @Test
    fun `a place read after the last tick is kept too and a seek's before its first render`() {
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        engine.tick()
        graph.render(0, frames(11), atNs = 2_000)
        assertEquals(11_000L, engine.positionMs)
        graph.stopItself()
        assertEquals(11_000L, engine.positionMs)
        engine.seek(0, 60_000)
        graph.stopItself()
        engine.tick()
        assertEquals(60_000L, engine.positionMs)
    }

    @Test
    fun `playing again goes on from the last heard place and so does a Play while asked to play`() {
        val again = listOf("stop 0", "schedule 0 01 from ${frames(100)}", "play 0 now")
        stoppedAt(100_000)
        engine.playAgain()
        assertEquals(again, graph.calls)
        assertEquals(100_000L, engine.positionMs)
        assertEquals(emptyList(), heard)

        stoppedAt(100_000)
        engine.setPlayWhenReady(true)
        assertEquals(again, graph.calls)
        // Started, not heard yet: another Play leaves it alone.
        engine.setPlayWhenReady(true)
        assertEquals(again, graph.calls)
    }

    @Test
    fun `playing again leaves a paused player paused and a Play leaves a queue a Camp's follower ended alone`() {
        stoppedAt(100_000)
        engine.setPlayWhenReady(false)
        graph.calls.clear()
        engine.playAgain()
        assertEquals(emptyList(), graph.calls)
        assertFalse(engine.playWhenReady)

        following = true
        playing(items.take(1))
        graph.finish(0)
        graph.deliver()
        graph.stopItself()
        graph.calls.clear()
        heard.clear()
        engine.setPlayWhenReady(true)
        engine.playAgain()
        assertEquals(emptyList(), graph.calls)
        assertEquals(emptyList(), heard)
    }

    @Test
    fun `a song the phone stopped at its end plays its last moment again or ends and the next one plays`() {
        // 100 ms before its end, the next song scheduled.
        stoppedAt(179_900)
        engine.playAgain()
        assertEquals(listOf("stop 0", "stop 1", "schedule 0 01 from ${frames(180) - 4_800}", "play 0 now", "schedule 1 02 from 0", "play 1 at node 4800"), graph.calls)
        assertEquals(emptyList(), heard)

        // At its end, its done not told.
        stoppedAt(180_000)
        engine.playAgain()
        assertEquals(listOf("started 2 lap false natural true"), heard)
        assertEquals(listOf("schedule 0 02 from 0", "play 0 now"), graph.calls.takeLast(2))

        // The queue's last song at its end: once.
        playing(items.take(1))
        graph.render(0, frames(180), atNs = graph.nowNs + 1)
        engine.tick()
        graph.stopItself()
        heard.clear()
        engine.playAgain()
        assertEquals(1, heard.count { it == "ended" })
        assertEquals(0 to 0L, engine.index to engine.positionMs)
        assertFalse(engine.playWhenReady)
    }

    @Test
    fun `the graph rests only while nothing plays`() {
        graph.pathDelayUs = 75_000
        assertEquals(175L, engine.restInMs)
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        engine.rest()
        assertEquals(emptyList(), graph.calls)
        engine.setPlayWhenReady(false)
        engine.rest()
        assertEquals("rest", graph.calls.last())
        engine.setPlayWhenReady(true)
        assertEquals(listOf("rest", "schedule 0 01 from ${175_925L * 48}", "play 0 now"), graph.calls.dropLast(2).takeLast(3))

        // Stopped by the phone: nothing to rest.
        engine.setPlayWhenReady(false)
        graph.stopItself()
        engine.rest()
        assertEquals(1, graph.calls.count { it == "rest" })
    }

    @Test
    fun `a new graph waits paused at the place and speed till a Play and the old one's dones and renders do nothing`() {
        engine.setSpeed(1.25f, 1.5f, keepPitch = true)
        engine.volume = 0.5f
        playing()
        graph.render(0, frames(100), atNs = 1_000)
        engine.tick()
        graph.finish(0)
        graph.calls.clear()
        heard.clear()
        val new = FakeNodeGraph().apply { formats += graph.formats }
        engine.replace(new)
        assertEquals(listOf("stop 0", "release"), graph.calls)
        assertEquals(listOf("rate 1.25 1.5 true"), new.calls)
        assertEquals(listOf("playing false"), heard)
        assertFalse(engine.playWhenReady)
        graph.deliver()
        graph.render(0, frames(170), atNs = 2_000)
        engine.tick()
        assertEquals(100_000L, engine.positionMs)
        assertEquals(listOf("playing false"), heard)
        engine.setPlayWhenReady(true)
        assertEquals(listOf("rate 1.25 1.5 true", "schedule 0 01 from ${frames(100)}", "play 0 now"), new.calls)
        assertEquals(mapOf(0 to 0.5f), new.gains)
        new.render(0, frames(5), atNs = 3_000)
        assertEquals(105_000L, engine.positionMs)
        assertEquals(listOf("stop 0", "release"), graph.calls)

        // Paused before, it stays so.
        engine.setPlayWhenReady(false)
        val third = FakeNodeGraph().apply { formats += graph.formats }
        engine.replace(third)
        assertEquals(listOf("rate 1.25 1.5 true"), third.calls)
        assertEquals(105_000L, engine.positionMs)
        engine.release()
        assertEquals("release", third.calls.last())
    }

    @Test
    fun `a live Camp's follower is never paused at the queue's end`() {
        following = true
        playing(items.take(2), index = 1)
        graph.render(0, frames(179), atNs = 1_000)
        engine.tick()
        graph.finish(0)
        graph.deliver()
        assertTrue(engine.playWhenReady)
        assertEquals(1, engine.index)
        assertEquals(listOf("started 2 lap false natural false", "playing true", "playing false", "ended"), heard)
    }

    @Test
    fun `a song that cannot be read is told and skipped and every song failing in a row stops the engine`() {
        graph.formats.remove(songs[1].path)
        playing()
        graph.render(0, frames(178), atNs = 1_000)
        engine.tick()
        graph.finish(0)
        graph.deliver()
        assertEquals(listOf("started 2 lap false natural true", "error UNREADABLE next 2", "started 3 lap false natural false"), heard.takeLast(3))
        assertEquals(2, engine.index)
        assertEquals(listOf("schedule 0 03 from 0", "play 0 now"), graph.calls.takeLast(2))

        // Song 3 sounds: the failures in a row start again. Then every song is unreadable, and after each failed once the
        // engine stops instead of going round.
        graph.render(0, frames(1), atNs = 2_000)
        engine.tick()
        songs.forEach { graph.formats.remove(it.path) }
        engine.setRepeat(Repeat.ALL)
        heard.clear()
        engine.seek(0, 0)
        assertEquals(
            listOf(
                "started 1 lap false natural false", "error UNREADABLE next 1",
                "started 2 lap false natural false", "error UNREADABLE next 2",
                "started 3 lap false natural false", "error UNREADABLE next 3",
                "started 4 lap false natural false", "error UNREADABLE next 0",
                "playing false",
            ),
            heard,
        )
        assertFalse(engine.playWhenReady)

        // A live Camp's follower waits instead: the Camp puts its song on again.
        following = true
        heard.clear()
        engine.setPlayWhenReady(true)
        assertEquals(listOf("error UNREADABLE next 0"), heard)
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `QueueBridge drives SlotEngine through a queue change without stopping the song playing`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }
        var book = QueueBook().play(songs.map { it.ref }, 1, QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass"), now = 1).book
        bridge.sync(book, find)
        engine.setPlayWhenReady(true)
        graph.render(0, frames(30), atNs = 1_000)
        engine.tick()
        val playing = assertNotNull(engine.loaded.getOrNull(engine.index))
        graph.calls.clear()

        book = book.toggleShuffle(Random(3))
        bridge.sync(book, find)
        val projected = projection(book.current, find)
        assertEquals(emptyList(), graph.calls)
        assertEquals(projected.map { it.uid }, engine.loaded)
        assertEquals(playing, engine.loaded.getOrNull(engine.index))
        assertEquals(30_000L, engine.positionMs)

        // Near its end, the song after it in the new order is the one scheduled next.
        val next = assertNotNull(projected.getOrNull(engine.index + 1))
        graph.render(0, frames(176), atNs = 2_000)
        engine.tick()
        assertEquals(listOf("schedule 1 ${next.song.path.substringAfterLast('/').take(2)} from 0", "play 1 at node ${frames(180)}"), graph.calls)
    }

    @Test
    fun `a queue none of whose songs was found at first is loaded at its kept place once they are and plays from there`() {
        val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }
        val book = QueueBook().play(songs.map { it.ref }, 1, QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass"), now = 1).book.place(1, 30_000)
        val kept = book.current!!.current!!.song.path.substringAfterLast('/').take(2)
        bridge.sync(book) { null }
        engine.setPlayWhenReady(true)
        bridge.sync(book) { null }
        assertTrue(engine.playWhenReady, "still asked to play")
        bridge.sync(book) { ref -> songs.firstOrNull { it.path == ref.path } }
        assertEquals(1 to 30_000L, engine.index to engine.positionMs)
        assertEquals(listOf("schedule 0 $kept from ${frames(30)}", "play 0 now"), graph.calls)
    }

    @Test
    fun `QueueBridge's tap inside the queue reaches SlotEngine as a seek and no queue left empties it`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }
        var book = QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass"), now = 1).book
        bridge.sync(book, find)
        engine.setPlayWhenReady(true)
        graph.render(0, frames(30), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        heard.clear()

        val queue = assertNotNull(book.currentId)
        book = book.jump(queue, 2, now = 2).book
        bridge.sync(book, find)
        assertEquals(listOf("stop 0", "schedule 0 03 from 0", "play 0 now"), graph.calls)
        assertEquals(listOf("started 3 lap false natural false"), heard)
        assertEquals(2, engine.index)

        graph.calls.clear()
        repeat(4) { book = assertNotNull(book.remove(queue, assertNotNull(book.current).items[0].uid)).book }
        bridge.sync(book, find)
        assertEquals(emptyList(), engine.loaded)
        assertEquals(-1, engine.index)
        assertFalse(engine.isPlaying)
        assertEquals(listOf("stop 0"), graph.calls)
        assertFalse(engine.playWhenReady)
        assertTrue(engine.pausedAtEnd)
        assertTrue(engine.rest())
        assertFalse(engine.running)
    }

    @Test
    fun `the length stays known over a pause and is no other song's`() {
        graph.formats[songs[1].path] = SongFormat(48_000, frames(200))
        playing()
        engine.setPlayWhenReady(false)
        assertEquals(180_000L, engine.durationMs)
        engine.apply(Edit.Replace(0, Projected(1, song("Music/Harbour Glass/Disc 1/01 Paper Lantern 1.flac", album = "Harbour Glass", track = 1, durationMs = 180_000))))
        assertEquals(180_000L, engine.durationMs, "paused, its file moved")
        engine.seek(1, 0)
        assertEquals(0L, engine.durationMs)
        engine.setPlayWhenReady(true)
        engine.setPlayWhenReady(false)
        assertEquals(200_000L, engine.durationMs, "paused after a Play of the song sought")
        engine.setPlayWhenReady(true)
        graph.render(0, frames(196), atNs = 1_000)
        engine.tick()
        graph.finish(0)
        graph.deliver()
        engine.setPlayWhenReady(false)
        assertEquals(2 to 180_000L, engine.index to engine.durationMs, "paused in the song that followed")
        engine.load(emptyList(), -1, 0)
        assertEquals(0L, engine.durationMs)
        // As a restore into an empty app brings queues with uids of their own.
        engine.load(listOf(Projected(3, songs[3])), 0, 0)
        assertEquals(0L, engine.durationMs, "another song by the same uid")
        graph.formats[songs[3].path] = SongFormat(48_000, frames(210))
        engine.setPlayWhenReady(true)
        engine.setPlayWhenReady(false)
        assertEquals(210_000L, engine.durationMs, "that song paused after its Play")
    }

    @Test
    fun `a done posted before a pause or a seek or a next song taken back never moves the engine on`() {
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        // The song's end is on its way to the main thread as the pause lands.
        graph.finish(0)
        engine.setPlayWhenReady(false)
        graph.calls.clear()
        heard.clear()
        graph.deliver()
        assertEquals(0, engine.index)
        assertEquals(emptyList(), heard)
        assertEquals(emptyList(), graph.calls)

        engine.setPlayWhenReady(true)
        graph.finish(0)
        engine.seek(0, 60_000)
        graph.calls.clear()
        heard.clear()
        graph.deliver()
        assertEquals(0, engine.index)
        assertEquals(emptyList(), heard)
        assertEquals(emptyList(), graph.calls)

        graph.render(0, frames(116), atNs = 2_000)
        engine.tick()
        graph.finish(1)
        engine.apply(Edit.Move(1, 3))
        graph.calls.clear()
        heard.clear()
        graph.deliver()
        assertEquals(0, engine.index)
        assertEquals(emptyList(), heard)
        assertEquals(emptyList(), graph.calls)
    }

    @Test
    fun `the song playing taken out after the next one started on the other slot leaves that song sounding`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }
        var book = QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass"), now = 1).book
        bridge.sync(book, find)
        engine.setPlayWhenReady(true)
        graph.pathDelayUs = 150_000
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        val uids = engine.loaded
        // The first song's last frame is rendered and the second has rendered 150 ms on the other slot; the first's done
        // is still on its way.
        graph.render(0, frames(180), atNs = 2_000)
        graph.render(1, 7_200, atNs = 2_000)
        graph.calls.clear()
        heard.clear()

        val queue = assertNotNull(book.currentId)
        book = assertNotNull(book.remove(queue, uids[0])).book
        bridge.sync(book, find)
        assertEquals(listOf("stop 0"), graph.calls)
        assertEquals(listOf("started ${uids[1]} lap false natural true"), heard)
        assertEquals(uids.drop(1), engine.loaded)
        assertEquals(0, engine.index)
        assertEquals(0L, engine.positionMs)
        graph.deliver()
        assertEquals(listOf("stop 0"), graph.calls)
        assertEquals(listOf("started ${uids[1]} lap false natural true"), heard)
    }

    @Test
    fun `Play next after the next song started on the other slot leaves that song sounding`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }
        val source = QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass")
        var book = QueueBook().play(songs.take(3).map { it.ref }, 0, source, now = 1).book
        bridge.sync(book, find)
        engine.setPlayWhenReady(true)
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        val uids = engine.loaded
        graph.render(0, frames(180), atNs = 2_000)
        graph.render(1, 4_800, atNs = 2_000)
        graph.calls.clear()
        heard.clear()

        book = assertNotNull(book.playNext(listOf(songs[3].ref), source, now = 2)).book
        bridge.sync(book, find)
        assertEquals(listOf("stop 0"), graph.calls)
        assertEquals(listOf("started ${uids[1]} lap false natural true"), heard)
        assertEquals(uids[1], engine.loaded[engine.index])
        assertEquals(listOf("schedule 1 02 from 0"), graph.scheduled(1))
    }

    @Test
    fun `a song back on a slot that played an older one reads no place and no render till it renders itself`() {
        graph.formats[songs[0].path] = SongFormat(48_000, frames(300))
        engine.load(items, 0, 100_000)
        engine.setPlayWhenReady(true)
        graph.render(0, frames(196), atNs = 1_000)
        engine.tick()
        graph.finish(0)
        graph.deliver()
        graph.render(1, frames(176), atNs = 3_000)
        engine.tick()
        graph.finish(1)
        graph.deliver()
        // Song 3 on slot 0, whose last render is song 1's 296 s.
        graph.calls.clear()
        assertEquals(2, engine.index)
        assertEquals(0L, engine.positionMs)
        assertFalse(engine.isPlaying)
        engine.tick()
        assertEquals(emptyList(), graph.calls)
    }

    @Test
    fun `a seek into the look-ahead schedules the next song at once`() {
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        graph.nodeNow = 5_000_000
        engine.seek(0, 179_400)
        assertEquals(listOf("stop 0", "schedule 0 01 from ${frames(179) + 19_200}", "play 0 now", "schedule 1 02 from 0", "play 1 at node ${5_000_000 + 28_800}"), graph.calls)
    }

    @Test
    fun `a song shorter than one tick gets its next song as it starts`() {
        graph.formats[songs[1].path] = SongFormat(48_000, 24_000)
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.render(1, 0, atNs = 2_000)
        graph.finish(0)
        graph.deliver()
        assertEquals(listOf("stop 0", "schedule 0 03 from 0", "play 0 at node ${frames(180) + 24_000}"), graph.calls.takeLast(3))
    }

    @Test
    fun `a next song taken back with half a second left is replaced at once`() {
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.render(0, frames(179) + 24_000, atNs = 2_000)
        graph.calls.clear()
        engine.apply(Edit.Move(1, 3))
        assertEquals(listOf("stop 1", "schedule 1 03 from 0", "play 1 at node ${frames(180)}"), graph.calls)
    }

    @Test
    fun `the place heard goes on between two renders whether iOS stamps one with when it ran or with when its buffer is out`() {
        graph.pathDelayUs = 293_000
        graph.ioBufferUs = 93_000
        playing()
        for (aheadMs in listOf(0L, 93L)) {
            // Each render a buffer after the one before; the next one comes a little late.
            for (n in 0L..2L) {
                val ranAt = (aheadMs * 100 + n * 93 + 1_000) * 1_000_000
                graph.render(0, frames(10) + n * 93 * 48, atNs = ranAt + aheadMs * 1_000_000)
                for (sinceMs in listOf(0L, 50L, 92L, 93L, 95L)) {
                    graph.nowNs = ranAt + sinceMs * 1_000_000
                    assertEquals(10_000 - 293 + n * 93 + minOf(sinceMs, 93), engine.positionMs, "$sinceMs ms after render $n stamped $aheadMs ms ahead")
                }
            }
        }
    }

    /**
     * On a locked iPhone, its first render at 1 s and each a buffer after the one before: the place read [sinceMs] after
     * render [n] ran, stamped [aheadMs] ahead of that, less what it is right at the render.
     */
    private fun goneOnMs(n: Long, aheadMs: Long, sinceMs: Long, on: FakeNodeGraph = graph): Long {
        val ranAt = (1_000 + n * 93) * 1_000_000
        on.render(0, frames(10) + n * 93 * 48, atNs = ranAt + aheadMs * 1_000_000)
        on.nowNs = ranAt + sinceMs * 1_000_000
        return engine.positionMs - (10_000 - 293 + n * 93)
    }

    private fun locked(on: FakeNodeGraph = graph) {
        on.pathDelayUs = 293_000
        on.ioBufferUs = 93_000
        playing()
    }

    @Test
    fun `one render stamped a hair ahead of now moves no place`() {
        locked()
        assertEquals(0, goneOnMs(0, aheadMs = 1, sinceMs = 0))
        assertEquals(listOf(0L, 30L, 46L, 60L, 92L), listOf(0L, 30L, 46L, 60L, 92L).map { goneOnMs(1, aheadMs = 0, sinceMs = it) })
    }

    @Test
    fun `a phone whose stamps change from when a buffer is out to when it ran is read right from the third such render and back again from the first`() {
        locked()
        assertEquals(20, goneOnMs(0, aheadMs = 93, sinceMs = 20))
        // Still read as ahead, so a buffer on at most.
        assertEquals(93, goneOnMs(1, aheadMs = 0, sinceMs = 60))
        // One that tells nothing leaves the count, and a render read again is no second one.
        assertEquals(93, goneOnMs(2, aheadMs = 0, sinceMs = 10))
        assertEquals(listOf(93L, 93L, 93L), listOf(60L, 70L, 80L).map { goneOnMs(3, aheadMs = 0, sinceMs = it) })
        assertEquals(60, goneOnMs(4, aheadMs = 0, sinceMs = 60))
        assertEquals(10, goneOnMs(5, aheadMs = 0, sinceMs = 10))
        assertEquals(20, goneOnMs(6, aheadMs = 93, sinceMs = 20))
        assertEquals(80, goneOnMs(7, aheadMs = 93, sinceMs = 80))
    }

    @Test
    fun `renders read late in a stall never add up to another way of stamping while others between them are read ahead`() {
        locked()
        for (n in 0L..5L) {
            assertEquals(20, goneOnMs(2 * n, aheadMs = 93, sinceMs = 20))
            assertEquals(93, goneOnMs(2 * n + 1, aheadMs = 93, sinceMs = 160), "stall $n")
        }
    }

    @Test
    fun `a stall read once moves no place at the engine's own looks each 250 ms`() {
        // Of 160 ms and of 1.8 buffers, as the looks creep through the buffer.
        for (stallMs in listOf(160L, 167L)) for (from in 0L..92L) {
            val new = FakeNodeGraph().apply { formats += graph.formats }
            engine.replace(new)
            locked(new)
            // The tenth render comes late, and all after it by as much.
            val ranAt = (0L..40L).map { 1_000 + it * 93 + if (it < 10) 0L else stallMs - 93 }
            for (at in 1_000 + from..ranAt.last() step 250L) {
                val n = ranAt.indexOfLast { it <= at }
                new.render(0, frames(10) + n * 93 * 48, atNs = (ranAt[n] + 93) * 1_000_000)
                new.nowNs = at * 1_000_000
                // Till a look sees a stamp more than half a buffer ahead, one tells nothing.
                if (at < 1_600 && at - ranAt[n] >= 46) continue
                assertEquals(10_000 - 293 + n * 93L + minOf(at - ranAt[n], 93), engine.positionMs, "stall of $stallMs ms, first look at $from, look at $at")
            }
        }
    }

    @Test
    fun `a song begins to be heard between two renders`() {
        locked()
        graph.render(0, 250 * 48, atNs = 1_000_000_000)
        assertFalse(engine.isHeard, "43 ms still on their way")
        graph.nowNs += 40_000_000
        assertFalse(engine.isHeard)
        graph.nowNs += 10_000_000
        assertTrue(engine.isHeard)
    }

    @Test
    fun `a render stamped further ahead than its buffer is placed as at the render and never past what is heard`() {
        locked()
        for (n in 0L..1L) for (sinceMs in listOf(0L, 50L, 92L)) assertEquals(0, goneOnMs(n, aheadMs = 293, sinceMs))
        // Three that say when they ran are believed.
        for (n in 2L..3L) goneOnMs(n, aheadMs = 0, sinceMs = 60)
        assertEquals(60, goneOnMs(4, aheadMs = 0, sinceMs = 60))
        assertEquals(10, goneOnMs(5, aheadMs = 0, sinceMs = 10))
    }

    @Test
    fun `a stall and a graph at rest say nothing of how iOS stamps`() {
        locked()
        assertEquals(20, goneOnMs(0, aheadMs = 93, sinceMs = 20))
        // Each out 200 ms ago and none since: no more than the buffer.
        for (n in 1L..3L) assertEquals(93, goneOnMs(n, aheadMs = 93, sinceMs = 293))
        assertEquals(80, goneOnMs(4, aheadMs = 93, sinceMs = 80))
        graph.running = false
        for (n in 5L..7L) goneOnMs(n, aheadMs = 93, sinceMs = 153)
        graph.running = true
        assertEquals(80, goneOnMs(8, aheadMs = 93, sinceMs = 80))
    }

    @Test
    fun `a new graph is asked anew how it stamps`() {
        locked()
        assertEquals(20, goneOnMs(0, aheadMs = 93, sinceMs = 20))
        val new = FakeNodeGraph().apply { formats += graph.formats }
        engine.replace(new)
        locked(new)
        assertEquals(30, goneOnMs(0, aheadMs = 0, sinceMs = 30, on = new))
    }

    @Test
    fun `the time since a render counts at the song's speed`() {
        graph.pathDelayUs = 300_000
        graph.ioBufferUs = 93_000
        engine.setSpeed(1.25f, 1f, keepPitch = true)
        playing()
        graph.render(0, frames(10), atNs = 1_000_000_000)
        graph.nowNs += 60_000_000
        assertEquals(10_000L - 300, engine.positionMs, "240 ms behind the render at 1.25")
    }

    @Test
    fun `a start inside the IO buffer is left to the end and the next song then plays from its start`() {
        graph.ioBufferUs = 20_000
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        engine.seek(0, 179_990)
        assertEquals(listOf("stop 0", "schedule 0 01 from ${frames(179) + 47_520}", "play 0 now"), graph.calls)
        graph.finish(0)
        graph.deliver()
        assertEquals(listOf("stop 0", "schedule 0 02 from 0", "play 0 now"), graph.calls.takeLast(3))
    }

    @Test
    fun `the next song scheduled whose file moved is scheduled again from its new file`() {
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        val moved = song("Music/Harbour Glass/Disc 1/02 Paper Lantern 2.flac", album = "Harbour Glass", track = 2, durationMs = 180_000)
        graph.formats[moved.path] = SongFormat(48_000, frames(180))
        engine.apply(Edit.Replace(1, Projected(2, moved)))
        assertEquals(listOf("stop 1", "schedule 1 02 from 0", "play 1 at node ${frames(180)}"), graph.calls)
        engine.memoryWarning()
        assertEquals(setOf(songs[0].path, moved.path), graph.kept)
    }

    @Test
    fun `the song playing taken out with no song after it tells the song it ends at`() {
        playing(items.take(2), index = 1)
        graph.render(0, frames(30), atNs = 1_000)
        engine.tick()
        heard.clear()
        engine.apply(Edit.Remove(1, 1))
        assertEquals(listOf("started 1 lap false natural false", "playing false", "ended"), heard.take(3))
        assertEquals(0, engine.index)
    }

    @Test
    fun `the queue's end leaves the parking to the owner so a song put on there plays`() {
        atEnd = { engine.seek(0, 90_000) }
        playing(items.take(2), index = 1)
        graph.render(0, frames(178), atNs = 1_000)
        engine.tick()
        graph.finish(0)
        graph.deliver()
        assertTrue(engine.playWhenReady)
        assertEquals(0, engine.index)
        assertEquals(listOf("schedule 0 01 from ${frames(90)}", "play 0 now"), graph.calls.takeLast(2))
    }

    @Test
    fun `the song playing taken out after the next one sounded 400 ms leaves that song sounding where it is`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }
        var book = QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass"), now = 1).book
        bridge.sync(book, find)
        engine.setPlayWhenReady(true)
        graph.pathDelayUs = 150_000
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        val uids = engine.loaded
        graph.render(0, frames(180), atNs = 2_000)
        graph.render(1, 19_200, atNs = 2_000)
        graph.calls.clear()
        heard.clear()

        book = assertNotNull(book.remove(assertNotNull(book.currentId), uids[0])).book
        bridge.sync(book, find)
        assertEquals(listOf("stop 0"), graph.calls)
        assertEquals(listOf("schedule 1 02 from 0"), graph.scheduled(1))
        assertEquals(listOf("started ${uids[1]} lap false natural true"), heard)
        assertEquals(250L, engine.positionMs)
    }

    @Test
    fun `a tap on the next song sounding 400 ms restarts it through QueueBridge whatever the path delay`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }
        var book = QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass"), now = 1).book
        bridge.sync(book, find)
        engine.setPlayWhenReady(true)
        graph.pathDelayUs = 500_000
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.render(0, frames(180), atNs = 2_000)
        graph.render(1, 19_200, atNs = 2_000)
        graph.calls.clear()

        book = book.jump(assertNotNull(book.currentId), 1, now = 2).book
        bridge.sync(book, find)
        assertEquals(listOf("stop 0", "stop 1", "schedule 0 02 from 0", "play 0 now"), graph.calls)
    }

    @Test
    fun `a seek to the start of the next song sounding 400 ms restarts it whatever the path delay`() {
        graph.pathDelayUs = 500_000
        nextStarted(frame = 19_200)
        engine.seek(1, 0)
        assertEquals(listOf("stop 0", "stop 1", "schedule 0 02 from 0", "play 0 now"), graph.calls)
        assertEquals(listOf("started 2 lap false natural true", "seeked 0 0"), heard)
    }

    @Test
    fun `a seek a second ahead on a two second path reschedules and is told`() {
        graph.pathDelayUs = 2_000_000
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        graph.calls.clear()
        engine.seek(0, 9_000)
        assertEquals(listOf("stop 0", "schedule 0 01 from ${frames(9)}", "play 0 now"), graph.calls)
        assertEquals("seeked 8000 9000", heard.last())
    }

    @Test
    fun `a live Camp's catch-up of 450 ms on a 500 ms path moves the song`() {
        following = true
        graph.pathDelayUs = 500_000
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        graph.calls.clear()
        engine.seek(engine.index, 9_950)
        assertEquals(listOf("stop 0", "schedule 0 01 from 477600", "play 0 now"), graph.calls)
        assertEquals("seeked 9500 9950", heard.last())
    }

    @Test
    fun `a jump an edit made to the next song sounding leaves it sounding and one to another song seeks there`() {
        nextStarted()
        engine.jumpAfterEdit(1)
        assertEquals(listOf("stop 0"), graph.calls)
        assertEquals(listOf("started 2 lap false natural true"), heard)
        engine.jumpAfterEdit(2)
        assertEquals(listOf("stop 0", "stop 1", "schedule 0 03 from 0", "play 0 now"), graph.calls)
        assertEquals("started 3 lap false natural false", heard.last())
    }

    @Test
    fun `Remember my place seeking as a tapped song starts leaves one segment from that place`() {
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        engine.tick()
        atStart = { uid -> if (uid == 2L) engine.seek(engine.index, 90_000) }
        engine.seek(1, 0)
        assertEquals(listOf("schedule 0 02 from ${frames(90)}"), graph.scheduled(0))
        assertEquals(90_000L, engine.positionMs)
    }

    @Test
    fun `Remember my place seeking as a song starts at the end of the one before leaves one segment from that place`() {
        graph.ioBufferUs = 20_000
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        engine.tick()
        engine.seek(0, 179_990)
        atStart = { uid -> if (uid == 2L) engine.seek(engine.index, 90_000) }
        graph.finish(0)
        graph.deliver()
        assertEquals(1, engine.index)
        assertEquals(listOf("schedule 0 02 from ${frames(90)}"), graph.scheduled(0))
        assertEquals(90_000L, engine.positionMs)
    }

    @Test
    fun `Remember my place seeking as a start is read through QueueBridge leaves one segment from that place`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }
        var book = QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass"), now = 1).book
        bridge.sync(book, find)
        engine.setPlayWhenReady(true)
        graph.pathDelayUs = 150_000
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        val uids = engine.loaded
        graph.render(0, frames(180), atNs = 2_000)
        graph.render(1, 19_200, atNs = 2_000)
        atStart = { uid -> if (uid == uids[1]) engine.seek(engine.index, 90_000) }

        book = assertNotNull(book.remove(assertNotNull(book.currentId), uids[0])).book
        bridge.sync(book, find)
        assertEquals(listOf("schedule 0 02 from ${frames(90)}"), graph.scheduled(0))
        assertEquals(emptyList(), graph.scheduled(1))
        assertEquals(90_000L, engine.positionMs)
    }

    @Test
    fun `a load after the next song started tells that song started after the one before played to its end`() {
        nextStarted()
        engine.load(items, 2, 0)
        assertEquals(listOf("started 2 lap false natural true", "started 3 lap false natural false"), heard)
    }

    @Test
    fun `Repeat all or a song added with the last song half a second from its end schedules the next song at once`() {
        playing(items.take(2), index = 1)
        graph.render(0, frames(179) + 24_000, atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        engine.setRepeat(Repeat.ALL)
        assertEquals(listOf("schedule 1 01 from 0", "play 1 at node ${frames(180)}"), graph.calls)
        engine.setRepeat(Repeat.OFF)
        engine.apply(Edit.Insert(2, listOf(items[2])))
        assertEquals(listOf("stop 1", "schedule 1 03 from 0", "play 1 at node ${frames(180)}"), graph.calls.drop(2))
    }

    @Test
    fun `a seek or a load at the song's end ends it as if it played there`() {
        playing()
        graph.render(0, frames(10), atNs = 1_000)
        engine.tick()
        heard.clear()
        engine.seek(0, 180_000)
        assertEquals(listOf("seeked 10000 180000", "started 2 lap false natural true"), heard)
        assertEquals(listOf("schedule 0 02 from 0"), graph.scheduled(0))
        assertEquals(1, engine.index)
        heard.clear()
        // The last song from past its end ends the queue, and the owner parks.
        engine.load(items, 3, 200_000)
        assertEquals(listOf("started 4 lap false natural false", "playing false", "ended", "started 1 lap false natural false"), heard)
        assertEquals(emptyList(), graph.scheduled(0))
        assertFalse(engine.playWhenReady)
    }

    @Test
    fun `the next song taken on at the done before its first frame reads as not playing till it renders past its start`() {
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.render(1, -2_400, atNs = 2_000)
        graph.finish(0)
        graph.deliver()
        assertEquals(1, engine.index)
        assertFalse(engine.isPlaying)
        assertEquals(0L, engine.positionMs)
        graph.render(1, 2_400, atNs = 3_000)
        assertTrue(engine.isPlaying)
        assertEquals(50L, engine.positionMs)
    }

    @Test
    fun `a next song that cannot be read is opened once till the queue changes`() {
        graph.formats.remove(songs[1].path)
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.render(0, frames(177), atNs = 2_000)
        engine.tick()
        assertEquals(listOf("01", "02"), graph.opened)
        val moved = song("Music/Harbour Glass/Disc 1/02 Paper Lantern 2.flac", album = "Harbour Glass", track = 2, durationMs = 180_000)
        graph.formats[moved.path] = SongFormat(48_000, frames(180))
        engine.apply(Edit.Replace(1, Projected(2, moved)))
        assertEquals(listOf("01", "02", "02"), graph.opened)
        assertEquals(listOf("schedule 1 02 from 0", "play 1 at node ${frames(180)}"), graph.calls.takeLast(2))
    }

    @Test
    fun `a read of the song's place after the next song started reads that song`() {
        nextStarted()
        assertEquals(1, engine.index)
        assertEquals(100L, engine.positionMs)
        assertEquals(listOf("stop 0"), graph.calls)
        assertEquals(listOf("started 2 lap false natural true"), heard)
    }

    @Test
    fun `a tick after the next song started tells that song started`() {
        nextStarted()
        engine.tick()
        assertEquals(listOf("stop 0"), graph.calls)
        assertEquals(listOf("started 2 lap false natural true"), heard)
    }

    @Test
    fun `a seek inside the next song started is told after that song started after the one before played to its end`() {
        nextStarted()
        engine.seek(1, 30_000)
        assertEquals(listOf("started 2 lap false natural true", "seeked 100 30000"), heard)
    }

    @Test
    fun `Repeat one after the next song started repeats that song and never cuts it`() {
        nextStarted()
        engine.setRepeat(Repeat.ONE)
        assertEquals(listOf("stop 0"), graph.calls)
        assertEquals(listOf("started 2 lap false natural true"), heard)
    }

    @Test
    fun `a speed change after the next song started tells that song started first`() {
        nextStarted()
        engine.setSpeed(2f, 1f, keepPitch = false)
        assertEquals(listOf("stop 0", "rate 2.0 1.0 false"), graph.calls)
        assertEquals(listOf("started 2 lap false natural true"), heard)
    }

    @Test
    fun `a queue edit after the next song started moves that song and never cuts it`() {
        nextStarted()
        engine.apply(Edit.Move(1, 3))
        assertEquals(listOf("stop 0"), graph.calls)
        assertEquals(listOf("started 2 lap false natural true"), heard)
        assertEquals(3, engine.index)
    }

    @Test
    fun `the queue's song taken out after the player went on by itself leaves the next song sounding where it is`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        var (bridge, book, uids) = wentOnByItself()
        book = assertNotNull(book.remove(assertNotNull(book.currentId), uids[1])).book
        bridge.sync(book, find)
        assertEquals(listOf("stop 1"), graph.calls)
        assertEquals(listOf("schedule 0 03 from 0"), graph.scheduled(0))
        assertEquals(listOf("started ${uids[2]} lap false natural true"), heard)
        assertEquals(250L, engine.positionMs)
    }

    @Test
    fun `Remember my place seeking as the next song starts after the player went on by itself keeps that place through the edit`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        var (bridge, book, uids) = wentOnByItself()
        atStart = { uid -> if (uid == uids[2]) engine.seek(engine.index, 90_000) }

        book = assertNotNull(book.remove(assertNotNull(book.currentId), uids[1])).book
        bridge.sync(book, find)
        assertEquals(listOf("schedule 0 03 from ${frames(90)}"), graph.scheduled(0))
        assertEquals(90_000L, engine.positionMs)
    }

    @Test
    fun `the first read of the place after Remember my place seeks as the next song starts reads that place`() {
        nextStarted()
        atStart = { uid -> if (uid == 2L) engine.seek(engine.index, 90_000) }
        assertEquals(90_000L, engine.positionMs)
    }

    @Test
    fun `the first read of playing after Remember my place seeks as the next song starts reads not playing till it renders`() {
        nextStarted()
        atStart = { uid -> if (uid == 2L) engine.seek(engine.index, 90_000) }
        assertFalse(engine.isPlaying)
    }

    @Test
    fun `a Play while playing after the next song started tells that song started`() {
        nextStarted()
        engine.setPlayWhenReady(true)
        assertEquals(listOf("started 2 lap false natural true"), heard)
    }

    @Test
    fun `a seek out of the queue after the next song started tells that song started`() {
        nextStarted()
        engine.seek(99, 0)
        assertEquals(listOf("started 2 lap false natural true"), heard)
    }

    @Test
    fun `an owner failing as it hears a song start leaves no call behind for the next read`() {
        graph.formats.remove(songs[1].path)
        playing()
        graph.render(0, frames(178), atNs = 1_000)
        engine.tick()
        graph.finish(0)
        atStart = { uid -> check(uid != 2L) { "the owner failed" } }
        assertFailsWith<IllegalStateException> { graph.deliver() }
        atStart = {}
        heard.clear()
        assertEquals(2, engine.index)
        assertEquals(emptyList(), heard)
    }

    @Test
    fun `the queue's song moved to the trash after the player went on by itself leaves the next song sounding where it is`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        var (bridge, book, _) = wentOnByItself()
        book = book.forget(setOf(songs[1].path))
        bridge.sync(book, find)
        assertEquals(listOf("stop 1"), graph.calls)
        assertEquals(listOf("schedule 0 03 from 0"), graph.scheduled(0))
        assertEquals(250L, engine.positionMs)
    }

    @Test
    fun `the queue's song taken out after the player went on by itself in a queue loaded after an edit leaves the next song sounding`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        // Taken out before the player loads the queue: an edit's jump already in the book.
        var (bridge, book, uids) = wentOnByItself { assertNotNull(it.remove(assertNotNull(it.currentId), assertNotNull(it.current?.current).uid)).book }
        book = assertNotNull(book.remove(assertNotNull(book.currentId), uids[1])).book
        bridge.sync(book, find)
        assertEquals(listOf("stop 1"), graph.calls)
        assertEquals(listOf("schedule 0 04 from 0"), graph.scheduled(0))
        assertEquals(250L, engine.positionMs)
    }

    @Test
    fun `a memory warning after the next song started keeps that song and the one after it`() {
        nextStarted()
        engine.memoryWarning()
        assertEquals(listOf("started 2 lap false natural true"), heard)
        assertEquals(setOf(songs[1].path, songs[2].path), graph.kept)
    }

    @Test
    fun `a tap on the song playing after an edit's jump restarts it`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        var (bridge, book, uids) = wentOnByItself()
        book = assertNotNull(book.remove(assertNotNull(book.currentId), uids[1])).book
        bridge.sync(book, find)
        heard.clear()

        book = book.jump(assertNotNull(book.currentId), 1, now = 3).book
        bridge.sync(book, find)
        assertEquals(listOf("seeked 250 0"), heard)
    }

    @Test
    fun `a tap in the same sync as an edit's jump after the player went on by itself restarts the song`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        var (bridge, book, uids) = wentOnByItself()
        book = assertNotNull(book.remove(assertNotNull(book.currentId), uids[1])).book
        book = book.jump(assertNotNull(book.currentId), 1, now = 3).book
        bridge.sync(book, find)
        assertEquals(listOf("started ${uids[2]} lap false natural true", "seeked 250 0"), heard)
        assertEquals(listOf("schedule 0 03 from 0"), graph.scheduled(0))
    }

    @Test
    fun `the queue's song taken out while paused after the player went on by itself waits at the next song's start`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        var (bridge, book, uids) = wentOnByItself()
        engine.setPlayWhenReady(false)
        heard.clear()
        book = assertNotNull(book.remove(assertNotNull(book.currentId), uids[1])).book
        bridge.sync(book, find)
        assertEquals(listOf("seeked 250 0"), heard)
        assertEquals(0L, engine.positionMs)
    }

    @Test
    fun `the queue's song taken out in a held start after the player went on by itself holds the next song's start`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        var (bridge, book, uids) = wentOnByItself()
        engine.setPauseAtEndOfItems(true)
        engine.campHold(true)
        heard.clear()
        book = assertNotNull(book.remove(assertNotNull(book.currentId), uids[1])).book
        bridge.sync(book, find)
        assertEquals(listOf("seeked 250 0"), heard)
        assertEquals(listOf("schedule 0 03 from 0"), graph.scheduled(0))
        assertEquals(emptyList(), plays)
        assertTrue(engine.campHolding)
        assertEquals(0L, engine.positionMs)
        graph.calls.clear()
        engine.campHold(false)
        assertEquals(listOf("play 0 now"), graph.calls)
    }

    @Test
    fun `the queue's song taken out in a held start during a call plays the next song from its start once the call is over`() {
        val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path } }
        var (bridge, book, uids) = wentOnByItself()
        engine.setPauseAtEndOfItems(true)
        engine.campHold(true)
        engine.suppressed = true
        graph.stopItself()
        graph.calls.clear()
        book = assertNotNull(book.remove(assertNotNull(book.currentId), uids[1])).book
        bridge.sync(book, find)
        engine.campHold(false)
        assertEquals(emptyList(), graph.scheduled(0))
        assertEquals(emptyList(), plays)
        assertFalse(engine.running)
        assertEquals(0L, engine.positionMs)
        engine.suppressed = false
        engine.playAgain()
        assertEquals(listOf("schedule 0 03 from 0"), graph.scheduled(0))
        assertEquals(listOf("play 0 now"), plays)
        assertEquals(0L, engine.positionMs)
    }

    /** Song 1 played to its end in a live Camp, which paused the player there; calls and heard cleared. */
    private fun atSongEnd() {
        engine.setPauseAtEndOfItems(true)
        playing()
        graph.render(0, frames(180), atNs = 1_000)
        graph.finish(0)
        graph.deliver()
        graph.calls.clear()
        heard.clear()
    }

    @Test
    fun `in a live Camp each song pauses at its end and the next one is never scheduled`() {
        engine.setPauseAtEndOfItems(true)
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        assertEquals(emptyList(), graph.scheduled(1))
        heard.clear()
        graph.finish(0)
        graph.deliver()
        assertEquals(listOf("playing false"), heard)
        assertEquals(0, engine.index)
        assertEquals(180_000L, engine.positionMs)
        assertFalse(engine.playWhenReady)
        assertTrue(engine.atItemEnd)
        assertTrue(engine.pausedAtEnd)
        assertEquals(emptyList(), graph.scheduled(0) + graph.scheduled(1))
    }

    @Test
    fun `a song paused at its end by the tick stays there when its done comes late`() {
        engine.setPauseAtEndOfItems(true)
        playing()
        graph.render(0, frames(181), atNs = 1_000)
        engine.tick()
        assertTrue(engine.atItemEnd)
        graph.deliver()
        engine.tick()
        assertEquals(0, engine.index)
        assertEquals(180_000L, engine.positionMs)
    }

    @Test
    fun `the last song pauses at its end in a live Camp and the queue's end is told once`() {
        following = true
        engine.setPauseAtEndOfItems(true)
        playing(index = 3)
        graph.render(0, frames(180), atNs = 1_000)
        engine.tick()
        heard.clear()
        graph.finish(0)
        graph.deliver()
        assertEquals(listOf("playing false", "ended"), heard)
        assertTrue(engine.atItemEnd)
        assertFalse(engine.playWhenReady)
        assertEquals(3, engine.index)
        assertEquals(180_000L, engine.positionMs)
    }

    @Test
    fun `asked to pause at the song's end the player takes the next song back and asked no more schedules it again`() {
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        engine.setPauseAtEndOfItems(true)
        assertEquals(listOf("stop 1"), graph.calls)
        engine.setPauseAtEndOfItems(true)
        engine.apply(Edit.Move(1, 3))
        assertEquals(listOf("stop 1"), graph.calls)
        engine.setPauseAtEndOfItems(false)
        assertEquals(listOf("stop 1", "schedule 1 03 from 0", "play 1 at node ${frames(180)}"), graph.calls)
        assertEquals(1, graph.scheduled(0).size)
    }

    @Test
    fun `asked to pause at the song's end after the next one sounded leaves that song sounding`() {
        nextStarted()
        engine.setPauseAtEndOfItems(true)
        assertEquals(listOf("started 2 lap false natural true"), heard)
        assertEquals(listOf("stop 0"), graph.calls)
        assertTrue(engine.isPlaying)
        // It pauses at its own end.
        graph.finish(1)
        graph.deliver()
        assertTrue(engine.atItemEnd)
        assertEquals(1, engine.index)
    }

    @Test
    fun `a song shorter than the look-ahead pauses at its end too with no next song scheduled`() {
        graph.formats[songs[1].path] = SongFormat(48_000, frames(3))
        engine.setPauseAtEndOfItems(true)
        playing(index = 1)
        graph.render(0, frames(1), atNs = 1_000)
        engine.tick()
        assertEquals(emptyList(), graph.scheduled(1))
        graph.finish(0)
        graph.deliver()
        assertTrue(engine.atItemEnd)
        assertEquals(1, engine.index)
        assertEquals(3_000L, engine.positionMs)
    }

    @Test
    fun `a late done of the next song taken back changes nothing`() {
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.finish(1)
        engine.setPauseAtEndOfItems(true)
        heard.clear()
        graph.deliver()
        assertEquals(emptyList(), heard)
        assertEquals(0, engine.index)
        assertTrue(engine.isPlaying)
        assertFalse(engine.atItemEnd)
    }

    @Test
    fun `a Play at the end of a song goes on to the next one and at the queue's end tells the end`() {
        atSongEnd()
        engine.setPlayWhenReady(true)
        assertEquals(listOf("started 2 lap false natural true"), heard)
        assertEquals(listOf("schedule 0 02 from 0", "play 0 now"), graph.calls)
        assertFalse(engine.atItemEnd)
        assertFalse(engine.pausedAtEnd)

        following = true
        engine.seek(3, 0)
        graph.render(0, frames(180), atNs = 2_000)
        graph.finish(0)
        graph.deliver()
        assertTrue(engine.atItemEnd)
        graph.calls.clear()
        heard.clear()
        engine.setPlayWhenReady(true)
        assertEquals(listOf("ended"), heard)
        assertEquals(emptyList(), graph.calls)
        assertEquals(3, engine.index)
        assertFalse(engine.atItemEnd)
        // As Media3's ended player: asked to play, not playing, at the end.
        assertTrue(engine.playWhenReady)
        assertFalse(engine.isPlaying)
        assertEquals(180_000L, engine.positionMs)
    }

    @Test
    fun `a song put on after the pause at an end is no end though the pause stays the player's own till a Play or a Pause`() {
        atSongEnd()
        engine.seek(2, 1_000)
        assertFalse(engine.atItemEnd)
        assertTrue(engine.pausedAtEnd)
        engine.setPlayWhenReady(false)
        assertFalse(engine.pausedAtEnd)

        engine.setPlayWhenReady(true)
        graph.render(0, frames(179), atNs = 2_000)
        graph.finish(0)
        graph.deliver()
        assertTrue(engine.pausedAtEnd)
        engine.load(items, 0, 0)
        assertFalse(engine.atItemEnd)
        assertEquals(0L, engine.positionMs)
        engine.setPlayWhenReady(true)
        assertFalse(engine.pausedAtEnd)
        assertEquals(1L, engine.loaded[engine.index])
    }

    @Test
    fun `a queue change leaves a song at its end there and the song taken out puts the next one on paused`() {
        atSongEnd()
        engine.apply(Edit.Move(3, 1))
        assertTrue(engine.atItemEnd)
        assertEquals(180_000L, engine.positionMs)
        engine.apply(Edit.Remove(0, 1))
        assertFalse(engine.atItemEnd)
        assertEquals(4L, engine.loaded[engine.index])
        assertEquals(0L, engine.positionMs)
        assertEquals(emptyList(), graph.calls)
    }

    @Test
    fun `an empty queue put on at a song's end is at no song's end`() {
        atSongEnd()
        engine.campWaits = true
        assertTrue(engine.atItemEnd)
        assertFalse(engine.rest())
        engine.load(emptyList(), -1, 0)
        assertFalse(engine.atItemEnd)
        assertFalse(engine.playWhenReady)
        assertTrue(engine.pausedAtEnd, "no one's Pause")
        assertTrue(engine.rest())
        assertFalse(engine.running)
    }

    @Test
    fun `an empty queue put on ends a held start`() {
        playing()
        engine.campHold(true)
        engine.load(emptyList(), -1, 0)
        assertFalse(engine.campHolding)
        assertEquals(emptyList(), graph.scheduled(0))
        assertFalse(engine.playWhenReady)
        assertTrue(engine.pausedAtEnd, "no one's Pause")
        assertTrue(engine.rest())
        assertFalse(engine.running)
        graph.calls.clear()
        engine.load(items, 1, 0)
        assertEquals(emptyList(), graph.calls)
        engine.setPlayWhenReady(true)
        assertEquals("play 0 now", graph.calls.last())
        // Paused by the person already: still theirs.
        engine.setPlayWhenReady(false)
        engine.load(emptyList(), -1, 0)
        assertFalse(engine.pausedAtEnd)
    }

    @Test
    fun `the queue's end parked is a pause of the player's own`() {
        atEnd = {
            engine.pauseAtQueueEnd()
            engine.seek(0, 0)
        }
        playing(index = 3)
        graph.finish(0)
        graph.deliver()
        assertFalse(engine.playWhenReady)
        assertTrue(engine.pausedAtEnd)
        assertFalse(engine.atItemEnd)
        assertEquals(0, engine.index)
    }

    /** The slots asked to play since the calls were cleared. */
    private val plays: List<String> get() = graph.calls.filter { it.startsWith("play") }

    @Test
    fun `a live Camp's held start is silent yet reads as playing and plays from its place when let go`() {
        playing()
        graph.render(0, frames(30), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        heard.clear()
        engine.campHold(true)
        assertEquals(listOf("stop 0", "schedule 0 01 from ${frames(30)}", "start"), graph.calls)
        assertEquals(listOf("playing false"), heard)
        assertTrue(engine.playWhenReady)
        assertTrue(engine.campHolding)
        assertFalse(engine.isPlaying)
        assertEquals(30_000L, engine.positionMs)
        // Its move made meanwhile, and a Play: nothing sounds yet.
        engine.seek(1, 5_000)
        engine.setPlayWhenReady(true)
        engine.tick()
        assertEquals(1, engine.index)
        assertEquals(5_000L, engine.positionMs)
        assertEquals(emptyList(), plays)
        assertEquals(listOf("schedule 0 02 from ${frames(5)}"), graph.scheduled(0))
        graph.calls.clear()
        graph.opened.clear()
        engine.campHold(false)
        assertEquals(listOf("play 0 now"), graph.calls)
        assertEquals(emptyList(), graph.opened)
        assertTrue(engine.playWhenReady)
        assertFalse(engine.campHolding)
        assertFalse(engine.isPlaying)
        graph.render(0, 480, atNs = 2_000)
        assertTrue(engine.isPlaying)
        assertEquals(5_010L, engine.positionMs)
    }

    @Test
    fun `a Pause ends a held start and letting it go then plays nothing`() {
        playing()
        graph.render(0, frames(30), atNs = 1_000)
        engine.campHold(true)
        assertTrue(engine.campHolding)
        graph.calls.clear()
        engine.setPlayWhenReady(false)
        assertFalse(engine.playWhenReady)
        assertFalse(engine.campHolding)
        assertFalse(engine.pausedAtEnd)
        engine.campHold(false)
        assertEquals(30_000L, engine.positionMs)
        assertEquals(emptyList(), graph.calls.filter { it != "stop 0" })
        assertEquals(emptyList(), graph.scheduled(0))
        assertFalse(engine.playWhenReady)
    }

    @Test
    fun `a start held from a pause plays when let go`() {
        engine.load(items, 1, 7_000)
        graph.running = false
        engine.campHold(true)
        assertTrue(engine.playWhenReady)
        assertEquals(listOf("schedule 0 02 from ${frames(7)}", "start"), graph.calls)
        assertTrue(engine.running)
        graph.calls.clear()
        engine.campHold(false)
        assertEquals(listOf("play 0 now"), graph.calls)
    }

    @Test
    fun `a start held at a song's end plays the next song when let go`() {
        atSongEnd()
        engine.rest()
        graph.calls.clear()
        engine.campHold(true)
        assertEquals(listOf("start"), graph.calls)
        assertTrue(engine.running)
        assertEquals(0, engine.index)
        graph.calls.clear()
        engine.campHold(false)
        assertEquals(1, engine.index)
        assertEquals(listOf("schedule 0 02 from 0", "play 0 now"), graph.calls)
    }

    @Test
    fun `a hold with no song to schedule keeps the graph running but for a call`() {
        following = true
        fun assertRunsHeld(why: String) {
            graph.running = false
            engine.campHold(true)
            assertTrue(engine.running, why)
            graph.stopItself()
            engine.setPlayWhenReady(true)
            assertTrue(engine.running, why)
            assertTrue(engine.campHolding, why)
            assertEquals(emptyList(), plays, why)
            assertEquals(emptyList(), graph.scheduled(0), why)
            engine.setPlayWhenReady(false)
            graph.running = false
            engine.suppressed = true
            engine.campHold(true)
            assertFalse(engine.running, why)
            engine.setPlayWhenReady(false)
            engine.suppressed = false
        }
        assertRunsHeld("nothing loaded")
        engine.load(items, 0, 180_000)
        assertRunsHeld("at the last frame")
        graph.formats -= songs[1].path
        engine.load(items, 1, 0)
        assertRunsHeld("cannot be read")
    }

    @Test
    fun `a held start on a graph the phone stopped is ready again at a Play and else starts when let go`() {
        playing()
        graph.render(0, frames(30), atNs = 1_000)
        engine.campHold(true)
        graph.stopItself()
        engine.setPlayWhenReady(true)
        assertTrue(engine.running)
        assertEquals(listOf("schedule 0 01 from ${frames(30)}"), graph.scheduled(0))
        graph.calls.clear()
        engine.campHold(false)
        assertEquals(listOf("play 0 now"), graph.calls)

        engine.campHold(true)
        graph.stopItself()
        graph.calls.clear()
        engine.campHold(false)
        assertEquals(listOf("schedule 0 01 from ${frames(30)}", "play 0 now"), graph.calls.filter { it != "stop 0" })
    }

    @Test
    fun `a held start the phone refuses to get ready is tried again when let go`() {
        engine.load(items, 0, 0)
        graph.running = false
        graph.refuses = true
        engine.campHold(true)
        assertTrue(engine.campHolding)
        graph.refuses = false
        graph.calls.clear()
        engine.campHold(false)
        assertEquals(listOf("schedule 0 01 from 0"), graph.scheduled(0))
        assertEquals("play 0 now", graph.calls.last())
        assertTrue(engine.running)
    }

    @Test
    fun `nothing the phone or the queue does while a start is held makes a sound`() {
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.campHold(true)
        graph.calls.clear()
        graph.stopItself()
        engine.setPlayWhenReady(true)
        engine.playAgain()
        engine.seek(1, 178_000)
        engine.playAgain()
        engine.setRepeat(Repeat.ALL)
        engine.apply(Edit.Move(3, 0))
        engine.load(items, 2, 179_000)
        engine.seek(2, 180_000)
        engine.tick()
        assertEquals(2, engine.index)
        assertEquals(180_000L, engine.positionMs)
        assertEquals(emptyList(), plays)
        assertEquals(emptyList(), graph.scheduled(0))
        assertTrue(engine.campHolding)
        assertTrue(engine.running)
    }

    @Test
    fun `a held start let go during a call waits for the call too`() {
        playing()
        graph.render(0, frames(30), atNs = 1_000)
        engine.campHold(true)
        engine.suppressed = true
        graph.calls.clear()
        engine.campHold(false)
        assertEquals(emptyList(), graph.calls.filter { it != "stop 0" })
        engine.suppressed = false
        engine.playAgain()
        assertEquals("play 0 now", graph.calls.last())
        assertEquals(listOf("schedule 0 01 from ${frames(30)}"), graph.scheduled(0))
    }

    @Test
    fun `a held start whose song cannot be read goes on to the next one still held`() {
        engine.load(items, 0, 0)
        engine.campHold(true)
        graph.formats -= songs[1].path
        engine.seek(1, 0)
        assertTrue("error UNREADABLE next 2" in heard)
        assertEquals(2, engine.index)
        assertTrue(engine.campHolding)
        assertEquals(listOf("schedule 0 03 from 0"), graph.scheduled(0))
        assertEquals(emptyList(), plays)
    }

    @Test
    fun `at a song's end in a live Camp's wait a Play plays nothing and a Pause is told once`() {
        atSongEnd()
        engine.campWaits = true
        engine.setPlayWhenReady(true)
        assertFalse(engine.playWhenReady)
        assertEquals(emptyList(), graph.calls)
        assertFalse(engine.takeWaitPause())
        engine.setPlayWhenReady(false)
        assertTrue(engine.pausedAtEnd)
        assertTrue(engine.takeWaitPause())
        assertFalse(engine.takeWaitPause())
        // Moved meanwhile, a song of the person's own: Play plays.
        engine.seek(2, 0)
        engine.setPlayWhenReady(true)
        assertEquals(listOf("schedule 0 03 from 0", "play 0 now"), graph.calls)
    }

    @Test
    fun `the graph rests neither while a start is held nor while a live Camp waits at a song's end`() {
        atSongEnd()
        engine.campWaits = true
        assertFalse(engine.rest())
        assertTrue(engine.running)
        engine.campHold(true)
        assertFalse(engine.pausedAtEnd)
        assertFalse(engine.rest())
        assertTrue(engine.running)
        engine.campWaits = false
        engine.setPlayWhenReady(false)
        assertTrue(engine.rest())
        assertFalse(engine.running)
        assertTrue(engine.rest())
        assertEquals(1, graph.calls.count { it == "rest" })
    }

    @Test
    fun `at a song's end in a live Camp the graph rests a follower's turn later than after any other pause`() {
        playing()
        engine.setPlayWhenReady(false)
        val paused = engine.restInMs
        atSongEnd()
        assertEquals(paused + CampFollower.STEP_MS, engine.restInMs)
        engine.setPauseAtEndOfItems(false)
        assertEquals(paused, engine.restInMs)
    }

    @Test
    fun `once a live Camp's queue ran out the graph rests and a start held then has it running before it is let go`() = runTest {
        following = true
        engine.setPauseAtEndOfItems(true)
        playing(index = 3)
        graph.finish(0)
        graph.deliver()
        assertTrue(engine.atItemEnd)
        val ticks = backgroundScope.launch { engine.keepTicking() }
        advanceTimeBy(CampFollower.STEP_MS)
        runCurrent()
        assertTrue(engine.running)
        advanceTimeBy(engine.restInMs)
        runCurrent()
        assertFalse(engine.running)
        assertTrue(ticks.isCompleted)
        graph.calls.clear()
        engine.campHold(true)
        engine.load(items, 1, 0)
        assertTrue(engine.running)
        assertEquals(emptyList(), plays)
        graph.calls.clear()
        engine.campHold(false)
        assertEquals(listOf("play 0 now"), graph.calls)
    }

    @Test
    fun `a start is ticked fast till it sounds or a second is over and the owner hears after each tick`() = runTest {
        suspend fun ticksOf(ms: Long, soundsAtMs: Long?): List<Long> {
            val from = testScheduler.currentTime
            val at = mutableListOf<Long>()
            engine.load(items, 0, 0)
            engine.setPlayWhenReady(true)
            val ticks = backgroundScope.launch { engine.keepTicking { at += testScheduler.currentTime - from } }
            if (soundsAtMs != null) {
                delay(soundsAtMs)
                graph.render(0, 480, atNs = 1_000)
            }
            delay(ms - (soundsAtMs ?: 0))
            ticks.cancel()
            engine.setPlayWhenReady(false)
            return at
        }
        assertEquals((0L..1_000 step 50) + listOf(1_250L, 1_500L), ticksOf(1_600, soundsAtMs = null))
        assertEquals(listOf(0L, 50, 100, 350, 600), ticksOf(700, soundsAtMs = 75))
    }

    @Test
    fun `a live Camp's wait at a song's end keeps the graph up and once it is over with no Play the graph rests`() = runTest {
        atSongEnd()
        engine.campWaits = true
        val ticks = backgroundScope.launch { engine.keepTicking() }
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(engine.running)
        engine.campWaits = false
        advanceTimeBy(engine.restInMs)
        runCurrent()
        assertFalse(engine.running)
        assertTrue(ticks.isCompleted)
    }

    @Test
    fun `a graph kept awake runs with nothing to sound and rests only once let go`() {
        assertTrue(engine.stayAwake(true))
        assertTrue(engine.running)
        assertFalse(engine.rest())
        assertTrue(engine.running)
        assertFalse(engine.stayAwake(false))
        assertTrue(engine.rest())
        assertFalse(engine.running)
        graph.refuses = true
        assertFalse(engine.stayAwake(true))
        assertTrue(engine.rest())
    }

    @Test
    fun `a graph kept awake is left alone for as long as it is and rests once the last sound had its time after`() = runTest {
        playing()
        val ticks = backgroundScope.launch { engine.keepTicking() }
        advanceTimeBy(1_000)
        engine.setPlayWhenReady(false)
        assertTrue(engine.stayAwake(true))
        advanceTimeBy(1_000)
        val asks = graph.delayAsks
        advanceTimeBy(60_000)
        assertEquals(asks, graph.delayAsks, "looked at")
        assertTrue(engine.running && engine.ticking)
        engine.stayAwake(false)
        runCurrent()
        advanceTimeBy(engine.restInMs)
        assertTrue(engine.running)
        runCurrent()
        assertFalse(engine.running || engine.ticking)
        assertTrue(ticks.isCompleted)
    }

    @Test
    fun `a live Camp's wait at a song's end keeps the graph up but not once the session goes`() {
        atSongEnd()
        engine.campWaits = true
        assertFalse(engine.rest())
        assertTrue(engine.running)
        assertTrue(engine.rest(anyway = true))
        assertFalse(engine.running)
    }

    @Test
    fun `a song that plays after a live Camp's wait at a song's end is ticked again`() = runTest {
        atSongEnd()
        engine.campWaits = true
        backgroundScope.launch { engine.keepTicking() }
        advanceTimeBy(60_000)
        runCurrent()
        engine.campHold(true)
        engine.campHold(false)
        graph.render(0, 480, atNs = 2_000)
        advanceTimeBy(engine.restInMs + 1_000)
        runCurrent()
        assertTrue("playing true" in heard)
    }

    @Test
    fun `a live Camp's gain stays apart from the volume on both slots and on each song after`() {
        playing()
        engine.volume = 0.5f
        engine.campGain = 0.5f
        assertEquals(0.25f, graph.gains[0])
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        assertEquals(mapOf(0 to 0.25f, 1 to 0.25f), graph.gains)
        engine.campGain = 0f
        assertEquals(mapOf(0 to 0f, 1 to 0f), graph.gains)
        engine.volume = 1f
        assertEquals(mapOf(0 to 0f, 1 to 0f), graph.gains)
        assertEquals(1f, engine.volume)
        engine.seek(2, 0)
        assertEquals(0f, graph.gains[0])
        engine.campGain = 1f
        assertEquals(1f, graph.gains[0])
    }

    @Test
    fun `after a media services reset a held start is over and a wait at a song's end goes on as no one's Pause`() {
        playing()
        graph.render(0, frames(30), atNs = 1_000)
        engine.campHold(true)
        val second = FakeNodeGraph().apply { songs.forEach { formats[it.path] = SongFormat(48_000, frames(180)) } }
        engine.replace(second)
        assertFalse(engine.playWhenReady)
        assertFalse(engine.campHolding)
        assertEquals(30_000L, engine.positionMs)
        engine.campHold(false)
        assertEquals(emptyList(), second.scheduled(0))

        engine.setPauseAtEndOfItems(true)
        engine.setPlayWhenReady(true)
        second.finish(0)
        second.deliver()
        engine.campWaits = true
        val third = FakeNodeGraph().apply { formats += second.formats }
        engine.replace(third)
        assertFalse(engine.takeWaitPause())
        assertTrue(engine.atItemEnd)
        assertEquals(180_000L, engine.positionMs)
        // A Play waits as before the reset, and plays once the wait is over.
        engine.setPlayWhenReady(true)
        assertEquals(emptyList(), third.scheduled(0))
        engine.campWaits = false
        engine.setPlayWhenReady(true)
        assertEquals(listOf("schedule 0 02 from 0"), third.scheduled(0))
    }
}
