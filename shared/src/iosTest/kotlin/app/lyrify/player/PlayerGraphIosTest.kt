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

/** The iPhone's player end to end: the queue's book on storage, the bridge, the engine and [AvNodeGraph], rendered by hand. On CI only. */
class PlayerGraphIosTest {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-player-graph-${Random.nextLong().toULong()}"
    private val songs = listOf("first-48-mono.wav", "second-44-stereo.wav").map { song("Music/$it") }
    private var output = OfflineOutput()
    private var following = false
    private var player: IosPlayerGraph? = null

    private fun player(): IosPlayerGraph {
        output = OfflineOutput()
        return IosPlayerGraph(
            MutableStateFlow(Library.of(songs, Settings())),
            { fixture(it.path.substringAfterLast('/')) },
            folder,
            AvNodeGraph({ fixture(it.substringAfterLast('/')) }, output.engine),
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

    private fun IosPlayerGraph.playBoth() {
        core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { engine.loaded.size == 2 }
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
        alone.playBoth()
        until("parked") { !alone.engine.playWhenReady }
        assertEquals(0 to 0L, alone.engine.index to alone.engine.positionMs)
        assertEquals(0, alone.core.book.value.current?.index)
        until("told it stopped") { !alone.playing.value }
        closed()
        FileSystem.SYSTEM.deleteRecursively(folder)

        following = true
        val member = player()
        member.playBoth()
        until("at the last song") { member.engine.index == 1 && member.playing.value }
        until("ended") { !member.playing.value }
        assertEquals(true to 1, member.engine.playWhenReady to member.engine.index)
    }

    @Test
    fun `Repeat all goes round to the first song and Repeat off ends the queue after it`() {
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.core.setRepeat(Repeat.ALL)
        player.playBoth()
        until("in the second song") { player.engine.index == 1 }
        until("round at the first") { player.engine.index == 0 }
        assertTrue(player.engine.playWhenReady)
        player.core.setRepeat(Repeat.OFF)
        until("parked") { !player.engine.playWhenReady }
        assertEquals(0 to 0L, player.engine.index to player.engine.positionMs)
    }

    @Test
    fun `a pause before the first tick stores its place too`() {
        val player = player()
        player.playBoth()
        output.render(20)
        player.setPlayWhenReady(false)
        val at = player.engine.positionMs
        assertTrue(at > 50, "paused at $at ms")
        until("the place stored") { storedMs() == at }
    }

    @Test
    fun `a new player goes on from the song and place the one before it paused at`() {
        val first = player()
        first.playBoth()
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
