package app.lyrify.player

import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import okio.FileSystem
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The iPhone's player end to end: the queue's book on storage, the bridge, the engine and [AvNodeGraph], rendered by hand. On CI only. */
class PlayerGraphIosTest {
    private var folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-player-graph-${Random.nextLong().toULong()}"
    private var songs = listOf("first-48-mono.wav", "second-44-stereo.wav").map { song("Music/$it") }
    private var output = OfflineOutput()
    private var following = false

    /** Whether the graph's dones reach the engine. */
    private var dones = true
    private var player: IosPlayerGraph? = null

    /** Each start asked of the graph. */
    private val plays = mutableListOf<Pair<Int, Long?>>()

    private fun file(path: String) = path.substringAfterLast('/').let { if (it.startsWith("long")) longSong(folder / "songs", it) else fixture(it) }

    private fun player(): IosPlayerGraph {
        return IosPlayerGraph(
            MutableStateFlow(Library.of(songs, Settings())),
            { file(it.path) },
            folder,
            {
                output = OfflineOutput()
                val graph = AvNodeGraph(::file, output.engine, output::render1)
                object : NodeGraph by graph {
                    override fun play(slot: Int, atNodeFrame: Long?): Long = graph.play(slot, atNodeFrame).also { plays += slot to atNodeFrame }

                    override fun schedule(slot: Int, path: String, fromFrame: Long, done: () -> Unit) = graph.schedule(slot, path, fromFrame) { if (dones) done() }
                }
            },
            { following },
        ).also { player = it }
    }

    /** Rendered and the main queue run till [done]. */
    private fun until(what: String, done: () -> Boolean) = assertTrue(mainUntil(each = { output.render() }, done = done), "not $what: loaded ${player?.engine?.loaded}, on ${player?.engine?.index}")

    private fun closed() {
        val work = player?.close() ?: return
        player = null
        assertTrue(mainUntil { work.isCompleted }, "not closed")
        output.engine.stop()
    }

    private fun IosPlayerGraph.playAll() {
        core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { engine.loaded.size == songs.size }
        setPlayWhenReady(true)
    }

    /** The place `playback.json` holds; null before there is one. */
    private fun storedMs(): Long? = (folder / "playback.json").takeIf(FileSystem.SYSTEM::exists)?.let { PlaybackJson.decode(FileSystem.SYSTEM.read(it) { readUtf8() })?.positionMs }

    @AfterTest
    fun close() {
        closed()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    @Test
    fun `the queue's end parks at the first song but for a Camp's follower`() {
        val alone = player()
        alone.playAll()
        until("parked") { !alone.engine.playWhenReady }
        assertEquals(0 to 0L, alone.engine.index to alone.engine.positionMs)
        assertEquals(0, alone.core.book.value.current?.index)
        until("told it stopped") { !alone.playing.value }
        closed()
        FileSystem.SYSTEM.deleteRecursively(folder)

        following = true
        val member = player()
        member.playAll()
        until("at the last song") { member.engine.index == 1 && member.playing.value }
        until("ended") { !member.playing.value }
        assertEquals(true to 1, member.engine.playWhenReady to member.engine.index)
    }

    @Test
    fun `Repeat all goes round to the first song and Repeat off ends the queue after it`() {
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.core.setRepeat(Repeat.ALL)
        player.playAll()
        until("in the second song") { player.engine.index == 1 }
        until("round at the first") { player.engine.index == 0 }
        assertTrue(player.engine.playWhenReady)
        player.core.setRepeat(Repeat.OFF)
        until("parked") { !player.engine.playWhenReady }
        assertEquals(0 to 0L, player.engine.index to player.engine.positionMs)
    }

    @Test
    fun `the player's own ticks schedule each next song ahead of its start`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav", "long-48000-2.wav").map { song("Music/$it") }
        val player = player()
        player.playAll()
        until("parked") { !player.engine.playWhenReady }
        output.render(12)
        assertEquals(listOf(0 to null, 1 to 388_800L, 0 to 357_210L), plays)
        val heard = output.span
        assertTrue(heard.count() in 3 * 388_800 - 60..3 * 388_800 + 60, output.heard())
        output.assertOneTone(heard.first + 200..heard.last - 200, joins = listOf(1, 2).map { heard.first + it * 388_800 }, offAt = 0.1)
    }

    @Test
    fun `a queue of one song stores its start once it ended and a new player plays it from there`() {
        // Long enough for a tick to tell it playing: its stop then stores a place.
        songs = listOf(song("Music/long-48000-0.wav"))
        val first = player()
        until("the queues read") { first.core.ready.value }
        first.playAll()
        until("parked") { !first.engine.playWhenReady }
        assertEquals(0 to 0L, first.engine.index to first.engine.positionMs)
        until("told it stopped") { !first.playing.value }
        // What was asked of the storage by then is written.
        mainUntil(within = 1.seconds, turns = 0) { false }
        assertEquals(0L, storedMs(), "the place stored")

        // The process ended here: a close would store the place once more.
        val stored = folder / "after"
        FileSystem.SYSTEM.createDirectories(stored)
        for (name in listOf("queues.json", "playback.json")) FileSystem.SYSTEM.copy(folder / name, stored / name)
        closed()
        val all = folder
        folder = stored
        val second = player()
        until("loaded again") { second.engine.loaded.size == 1 }
        second.setPlayWhenReady(true)
        until("heard") { output.span.first >= 0 }
        until("parked again") { !second.engine.playWhenReady }
        output.render(12)
        assertTrue(output.span.count() in 388_740..388_860, output.heard())
        closed()
        folder = all
    }

    @Test
    fun `a queue none of whose dones comes was heard whole and parks at its start`() {
        dones = false
        songs = listOf("long-48000-0.wav", "long-44100-1.wav", "long-48000-2.wav").map { song("Music/$it") }
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("in the second song") { player.engine.index == 1 }
        until("in the third song") { player.engine.index == 2 }
        until("parked") { !player.engine.playWhenReady }
        assertEquals(0 to 0L, player.engine.index to player.engine.positionMs)
        assertEquals(0, player.core.book.value.current?.index)
        assertEquals(false to false, player.engine.isPlaying to player.playing.value)
        // What was asked of the storage by then is written.
        mainUntil(within = 1.seconds, turns = 0) { false }
        assertEquals(0L, storedMs(), "the place stored")
        output.render(12)
        assertTrue(output.span.count() in 3 * 388_800 - 60..3 * 388_800 + 60, output.heard())
    }

    /** One song of 8 s playing, heard past [ms]. */
    private fun playingPast(ms: Long): IosPlayerGraph {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("past $ms ms") { player.playing.value && player.engine.positionMs > ms }
        return player
    }

    @Test
    fun `the place heard last is stored when the phone stops the engine and a Play goes on from there`() {
        val player = playingPast(2_000)
        output.engine.stop()
        until("told it stopped") { !player.playing.value }
        val at = player.engine.positionMs
        assertTrue(at in 2_001..4_000, "at $at")
        until("the place stored") { storedMs() == at }
        assertTrue(player.engine.playWhenReady)

        output.left.clear()
        output.right.clear()
        player.setPlayWhenReady(true)
        until("parked") { !player.engine.playWhenReady }
        output.render(12)
        val heard = output.assertWholeAfterOldSound(((8_100 - at) * 48).toInt(), "from $at ms")
        output.assertOneTone(heard.first + 200..heard.last - 200)
    }

    @Test
    fun `a place not rendered from yet is stored when the phone stops the engine`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { player.engine.loaded.size == 1 }
        player.engine.seek(0, 3_000)
        player.setPlayWhenReady(true)
        output.engine.stop()
        player.setPlayWhenReady(false)
        assertEquals(3_000L, player.engine.positionMs)
        until("the place stored") { storedMs() == 3_000L }

        player.setPlayWhenReady(true)
        until("playing") { player.playing.value }
        player.engine.seek(0, 5_000)
        output.engine.stop()
        until("told it stopped") { !player.playing.value }
        assertEquals(5_000L, player.engine.positionMs)
        until("the place of the seek stored") { storedMs() == 5_000L }
    }

    @Test
    fun `a pause rests the engine once its sound is out and a Play before that keeps it going`() {
        val player = playingPast(1_000)
        val engine = output.engine
        player.setPlayWhenReady(false)
        val paused = output.span.last
        player.setPlayWhenReady(true)
        // A tick tells it, each 250 ms: to just before the second one after, past the first pause's rest. The pause's own wait
        // is timed below, not the rest of a tick's.
        until("on again") { player.playing.value || !engine.running }
        val tick = TimeSource.Monotonic.markNow()
        until("past the first pause's rest") { !engine.running || tick.elapsedNow() > 450.milliseconds }
        assertTrue(engine.running && player.engine.isPlaying, "rested under a song playing")

        val restIn = player.engine.restInMs
        player.setPlayWhenReady(false)
        val pausedAt = TimeSource.Monotonic.markNow()
        val again = output.span.last
        assertTrue(again > paused)
        until("at rest") { !engine.running }
        // A timer may be a millisecond off.
        assertTrue(pausedAt.elapsedNow().inWholeMilliseconds >= restIn - 5, "at rest after ${pausedAt.elapsedNow()}, not $restIn ms")
        assertTrue(output.span.last - again > 1_000, "only ${output.span.last - again} samples after the pause")

        val at = player.engine.positionMs
        output.left.clear()
        output.right.clear()
        player.setPlayWhenReady(true)
        until("parked") { !player.engine.playWhenReady }
        output.render(12)
        val heard = output.span
        assertTrue(heard.count() in ((8_100 - at) * 48).toInt().let { it - 200..it + 200 }, "from $at ms ${output.heard()}")
        output.assertOneTone(heard.first + 200..heard.last - 200)
        until("at rest after the queue's end") { !engine.running }
    }

    @Test
    fun `a rebuilt player is paused at its place till a Play and a closed one leaves no engine running`() {
        val player = playingPast(2_000)
        val old = output
        player.rebuild()
        assertTrue(output !== old)
        assertEquals(false, old.engine.running, "the old engine runs")
        val at = player.engine.positionMs
        assertTrue(at in 2_001..4_000, "at $at")
        until("the place stored") { storedMs() == at }
        mainUntil(within = 1.seconds, turns = 0, each = { output.render() }) { false }
        assertEquals(Triple(false, false, at), Triple(player.engine.playWhenReady, player.playing.value, player.engine.positionMs))
        assertEquals(-1, output.span.first, "sound with no Play")
        player.setPlayWhenReady(true)
        until("on") { player.playing.value && player.engine.positionMs > at + 500 }
        val work = player.close()
        assertTrue(mainUntil { work.isCompleted }, "not closed")
        assertEquals(false, output.engine.running, "the engine runs on")
    }

    @Test
    fun `a pause before the first tick stores its place too`() {
        val player = player()
        player.playAll()
        output.render(20)
        player.setPlayWhenReady(false)
        val at = player.engine.positionMs
        assertTrue(at > 50, "paused at $at ms")
        until("the place stored") { storedMs() == at }
    }

    @Test
    fun `a new player goes on from the song and place the one before it paused at`() {
        val first = player()
        first.playAll()
        until("in the second song") { first.engine.index == 1 && first.engine.positionMs > 50 }
        assertEquals(1, first.core.book.value.current?.index, "the book is not on the song playing")
        first.setPlayWhenReady(false)
        val at = first.engine.positionMs
        until("the queue and the place stored") { FileSystem.SYSTEM.exists(folder / "queues.json") && storedMs() == at }
        closed()

        val second = player()
        until("loaded again") { second.engine.loaded.size == 2 }
        assertEquals(1 to at, second.engine.index to second.engine.positionMs)
        assertEquals(false, second.engine.playWhenReady)
    }
}
