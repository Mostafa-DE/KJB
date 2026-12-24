package app.lyrify.player

import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The iPhone's player end to end: the queue's book on storage, the bridge, the engine and [AvNodeGraph], rendered by hand. On CI only. */
class PlayerGraphIosTest {
    private var folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-player-graph-${Random.nextLong().toULong()}"
    private var songs = listOf("first-48-mono.wav", "second-44-stereo.wav").map { song("Music/$it") }
    private var output = OfflineOutput()
    private var following = false

    /** The phone as before its first unlock: no file of the queues can be read. */
    private var locked = false

    /** Whether the graph's dones reach the engine. */
    private var dones = true
    private var player: IosPlayerGraph? = null

    /** Each start asked of the graph. */
    private val plays = mutableListOf<Pair<Int, Long?>>()

    private fun file(path: String) = path.substringAfterLast('/').let { if (it.startsWith("long")) longSong(folder / "songs", it) else fixture(it) }

    private fun player(): IosPlayerGraph {
        output = OfflineOutput()
        return IosPlayerGraph(
            MutableStateFlow(Library.of(songs, Settings())),
            { file(it.path) },
            folder,
            object : ForwardingFileSystem(FileSystem.SYSTEM) {
                override fun source(file: Path): Source = if (locked) throw IOException("not permitted") else super.source(file)
            },
            AvNodeGraph(::file, output.engine, output::render1).let { graph ->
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

    /** A queue of the two songs, its second paused at some place, kept by a run before; its place. */
    private fun keptBefore(): Long {
        val first = player()
        first.playAll()
        until("in the second song") { first.engine.index == 1 && first.engine.positionMs > 50 }
        first.setPlayWhenReady(false)
        val at = first.engine.positionMs
        until("the queue and the place stored") { FileSystem.SYSTEM.exists(folder / "queues.json") && storedMs() == at }
        closed()
        plays.clear()
        return at
    }

    @Test
    fun `the queue kept is loaded by itself after the first unlock and paused at its place`() {
        val at = keptBefore()
        locked = true
        val woken = player()
        until("shown empty") { woken.core.ready.value }
        assertEquals(emptyList(), woken.engine.loaded)

        locked = false
        until("loaded") { woken.engine.loaded.size == 2 }
        assertEquals(1 to at, woken.engine.index to woken.engine.positionMs)
        assertEquals(false, woken.engine.playWhenReady)
    }

    @Test
    fun `a song playing at the first unlock is heard whole and the queue kept is with it for the next run`() {
        val at = keptBefore()
        val before = songs
        songs = listOf(song("Music/long-48000-0.wav"), song("Music/long-44100-1.wav"), song("Music/long-48000-2.wav"))
        locked = true
        val woken = player()
        until("shown empty") { woken.core.ready.value }
        woken.playAll()
        until("playing") { woken.playing.value }
        val loaded = woken.engine.loaded

        locked = false
        until("the queue kept is there") { woken.core.book.value.queues.size == 2 }
        assertEquals(loaded, woken.engine.loaded)
        until("parked") { !woken.engine.playWhenReady }
        output.render(12)
        assertEquals(3, plays.size, "the starts asked: $plays")
        assertTrue(output.span.count() in 3 * 388_800 - 60..3 * 388_800 + 60, output.heard())
        until("told it stopped") { !woken.playing.value }
        // What was asked of the storage by then is written.
        mainUntil(within = 1.seconds, turns = 0) { false }
        closed()

        songs = before + songs
        val next = player()
        until("loaded again") { next.engine.loaded.size == 3 }
        val kept = next.core.book.value.others.single()
        assertEquals(before.map { it.ref.path } to at, kept.items.map { it.song.path } to kept.positionMs)
    }
}
