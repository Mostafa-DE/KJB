package app.lyrify.player

import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The iPhone engine's rules over a fake graph: gapless on one slot and across a format change on the other, the heard
 * position, seeks, queue edits, the queue's end, errors, memory warnings, and the queue bridge driving it. Made-up names only.
 */
class SlotEngineTest {
    /**
     * Two slots as AVAudioPlayerNode holds them: what is scheduled ([calls], each song by its track number), the gains, the
     * last renders, and the segments' completions, run by [finish]. A stopped slot keeps its last render, as a stale
     * render time would read.
     */
    private class FakeNodeGraph : NodeGraph {
        val formats = mutableMapOf<String, SongFormat>()
        val calls = mutableListOf<String>()
        val gains = mutableMapOf<Int, Float>()
        var kept: Set<String> = emptySet()
        private val renders = mutableMapOf<Int, Render>()
        private val done = mutableListOf<Pair<Int, () -> Unit>>()
        override var pathDelayUs: Long = 0
        override var nowNs: Long = 0

        private fun name(path: String) = path.substringAfterLast('/').take(2)

        override fun open(path: String): SongFormat? = formats[path]

        override fun schedule(slot: Int, path: String, fromFrame: Long, atFrame: Long, done: () -> Unit) {
            calls += "schedule $slot ${name(path)} from $fromFrame at $atFrame"
            this.done += slot to done
        }

        override fun play(slot: Int, atHostNs: Long?) {
            calls += "play $slot ${atHostNs?.let { "at $it" } ?: "now"}"
        }

        override fun stop(slot: Int) {
            calls += "stop $slot"
            done.removeAll { it.first == slot }
        }

        override fun setGain(slot: Int, gain: Float) {
            gains[slot] = gain
        }

        override fun setRate(rate: Float, pitch: Float, keepPitch: Boolean) {
            calls += "rate $rate $pitch $keepPitch"
        }

        override fun lastRender(slot: Int): Render? = renders[slot]

        override fun keepBuffers(paths: Set<String>) {
            kept = paths
        }

        /** [slot] rendered its player time's [frame] at host time [atNs], the clock now. */
        fun render(slot: Int, frame: Long, atNs: Long) {
            nowNs = atNs
            renders[slot] = Render(frame, atNs)
        }

        /** The first segment still scheduled on [slot] played to its end. */
        fun finish(slot: Int) {
            val at = done.indexOfFirst { it.first == slot }
            assertTrue(at >= 0, "nothing scheduled on slot $slot")
            done.removeAt(at).second()
        }
    }

    private val songs: List<Song> = (1..4).map { song("Music/Harbour Glass/0$it Paper Lantern $it.flac", album = "Harbour Glass", track = it, durationMs = 180_000) }
    private val items = songs.mapIndexed { at, song -> Projected(at + 1L, song) }
    private val graph = FakeNodeGraph().apply { songs.forEach { formats[it.path] = SongFormat(48_000, 2, frames(180)) } }
    private val heard = mutableListOf<String>()
    private var following = false
    private val engine = SlotEngine(
        graph,
        object : SlotListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                heard += "started $uid lap $lap natural $natural"
            }

            override fun onSeeked(fromMs: Long, toMs: Long) {
                heard += "seeked $fromMs $toMs"
            }

            override fun onPlayingChanged(playing: Boolean) {
                heard += "playing $playing"
            }

            override fun onEnded() {
                heard += "ended"
            }

            override fun onError(error: SlotError, next: Int) {
                heard += "error $error next $next"
            }
        },
    ) { following }

    /** [seconds] of a song at 48 kHz, in frames. */
    private fun frames(seconds: Long): Long = seconds * 48_000

    private fun playing(from: List<Projected> = items, index: Int = 0) {
        engine.load(from, index, 0)
        engine.setPlayWhenReady(true)
    }

    @Test
    fun `T-I3-1 the next song is scheduled on the same slot with no gap and starts on the boundary frame`() {
        playing()
        graph.render(0, frames(170), atNs = 1_000)
        engine.tick()
        // 10 s from its end the next song waits: till then a queue edit costs the graph nothing.
        assertEquals(listOf("schedule 0 01 from 0 at 0", "play 0 now"), graph.calls)
        graph.render(0, frames(176), atNs = 2_000)
        engine.tick()
        assertEquals("schedule 0 02 from 0 at ${frames(180)}", graph.calls.last())
        graph.finish(0)
        assertEquals(1, engine.index)
        assertEquals("started 2 lap false natural true", heard.last())
        // Nothing stopped or played again: the slot went on into the next song.
        assertEquals(3, graph.calls.size)
    }

    @Test
    fun `T-I3-2 a different sample rate sends the next song to the other slot started at the boundary`() {
        graph.formats[songs[1].path] = SongFormat(44_100, 2, 180L * 44_100)
        graph.formats[songs[2].path] = SongFormat(44_100, 2, 180L * 44_100)
        playing()
        graph.render(0, frames(178), atNs = 50_000_000_000)
        engine.tick()
        // 2 s of the first song left at its last render: the second starts 2 s of host time on, from its first frame.
        assertEquals(listOf("schedule 1 02 from 0 at 0", "play 1 at 52000000000"), graph.calls.drop(2))
        graph.finish(0)
        assertEquals("stop 0", graph.calls.last())
        assertEquals(1, engine.index)
        assertEquals("started 2 lap false natural true", heard.last())
        // The song after it, at the same rate, follows it on that slot.
        graph.render(1, 176L * 44_100, atNs = 228_000_000_000)
        engine.tick()
        assertEquals("schedule 1 03 from 0 at ${180L * 44_100}", graph.calls.last())
    }

    @Test
    fun `a speed change or a queue change takes back the next song waiting on the other slot and the song playing goes on`() {
        // Mono after stereo: another format too.
        graph.formats[songs[1].path] = SongFormat(48_000, 1, frames(180))
        playing()
        engine.volume = 0.5f
        graph.render(0, frames(178), atNs = 50_000_000_000)
        engine.tick()
        assertEquals(listOf("schedule 1 02 from 0 at 0", "play 1 at 52000000000"), graph.calls.drop(2))
        assertEquals(mapOf(0 to 0.5f, 1 to 0.5f), graph.gains)
        graph.calls.clear()
        engine.setSpeed(2f, 1f, keepPitch = false)
        assertEquals(listOf("rate 2.0 1.0 false", "stop 1"), graph.calls)
        // At twice the speed the same 2 s of song are 1 s of host time.
        engine.tick()
        assertEquals(listOf("schedule 1 02 from 0 at 0", "play 1 at 51000000000"), graph.calls.drop(2))
        graph.calls.clear()
        engine.apply(Edit.Move(1, 3))
        assertEquals(listOf("stop 1"), graph.calls)
        assertEquals(0, engine.index)
    }

    @Test
    fun `a queue change that changes the song scheduled next takes it back and the song playing goes on from where it is heard`() {
        playing()
        graph.render(0, frames(176), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        heard.clear()
        graph.nowNs = 1_100
        engine.apply(Edit.Move(1, 3))
        // AVAudioPlayerNode cannot take back one segment: the slot starts again where the song is.
        assertEquals(listOf("stop 0", "schedule 0 01 from ${frames(176)} at 0", "play 0 now"), graph.calls)
        graph.render(0, frames(1), atNs = 1_200)
        engine.tick()
        assertEquals("schedule 0 03 from 0 at ${frames(4)}", graph.calls.last())
        assertEquals(emptyList(), heard)
        assertEquals(listOf(1L, 3L, 4L, 2L), engine.loaded)
    }

    @Test
    fun `the song playing taken out goes on with the next song that stayed from its start`() {
        playing(index = 1)
        graph.render(0, frames(30), atNs = 1_000)
        engine.tick()
        graph.calls.clear()
        heard.clear()
        engine.apply(Edit.Remove(1, 2))
        assertEquals(listOf("stop 0", "schedule 0 04 from 0 at 0", "play 0 now"), graph.calls)
        assertEquals(listOf("started 4 lap false natural false"), heard)
        assertEquals(1, engine.index)
    }

    @Test
    fun `the heard position is the last render minus the path delay times the rate`() {
        graph.pathDelayUs = 40_000
        engine.setSpeed(1.25f, 1f, keepPitch = true)
        playing()
        graph.render(0, frames(10), atNs = 1_000)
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
        assertEquals(listOf("stop 0", "schedule 0 01 from ${frames(60)} at 0", "play 0 now"), graph.calls)
        assertEquals(listOf("seeked 10000 60000"), heard)
        // The render from before the seek is not the new place's.
        assertFalse(engine.isPlaying)
        assertEquals(60_000L, engine.positionMs)
        graph.render(0, 0, atNs = 1_600)
        assertTrue(engine.isPlaying)
        assertEquals(60_000L, engine.positionMs)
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
        // Waits at its first song, paused, nothing scheduled.
        assertEquals(listOf("started 2 lap false natural false", "playing true", "playing false", "ended", "started 1 lap false natural false"), heard)
        assertEquals(listOf("schedule 0 02 from 0 at 0", "play 0 now", "stop 0"), graph.calls)
        assertEquals(0, engine.index)
        assertEquals(0L, engine.positionMs)
        assertFalse(engine.playWhenReady)

        engine.seek(1, 0)
        engine.setRepeat(Repeat.ALL)
        engine.setPlayWhenReady(true)
        graph.render(0, frames(178), atNs = 2_000)
        engine.tick()
        assertEquals("schedule 0 01 from 0 at ${frames(180)}", graph.calls.last())
        graph.finish(0)
        assertEquals(0, engine.index)
        assertEquals("started 1 lap false natural true", heard.last())

        engine.setRepeat(Repeat.ONE)
        graph.render(0, frames(358), atNs = 3_000)
        engine.tick()
        assertEquals("schedule 0 01 from 0 at ${frames(360)}", graph.calls.last())
        graph.finish(0)
        assertEquals("started 1 lap true natural true", heard.last())
        assertEquals(1, heard.count { it == "ended" })
    }

    @Test
    fun `a live Camp's follower is never paused at the queue's end`() {
        following = true
        playing(items.take(2), index = 1)
        graph.render(0, frames(179), atNs = 1_000)
        engine.tick()
        graph.finish(0)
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
        assertEquals(listOf("started 2 lap false natural true", "error UNREADABLE next 2", "started 3 lap false natural false"), heard.takeLast(3))
        assertEquals(2, engine.index)
        assertEquals(listOf("schedule 0 03 from 0 at 0", "play 0 now"), graph.calls.takeLast(2))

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
        assertEquals(listOf("schedule 0 ${next.song.path.substringAfterLast('/').take(2)} from 0 at ${frames(180)}"), graph.calls)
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

        book = book.jump(book.currentId!!, 2, now = 2).book
        bridge.sync(book, find)
        assertEquals(listOf("stop 0", "schedule 0 03 from 0 at 0", "play 0 now"), graph.calls)
        assertEquals(listOf("started 3 lap false natural false"), heard)
        assertEquals(2, engine.index)

        graph.calls.clear()
        val queue = book.currentId!!
        repeat(4) { book = book.remove(queue, book.current!!.items[0].uid)!!.book }
        bridge.sync(book, find)
        assertEquals(emptyList(), engine.loaded)
        assertEquals(-1, engine.index)
        assertFalse(engine.isPlaying)
        assertEquals(listOf("stop 0"), graph.calls)
    }
}
