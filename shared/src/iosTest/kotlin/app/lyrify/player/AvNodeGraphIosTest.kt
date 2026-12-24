package app.lyrify.player

import app.lyrify.library.VOLUME
import app.lyrify.library.song
import okio.FileSystem
import okio.Path
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.outputLatency
import platform.Foundation.NSThread
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * AVAudioEngine's graph as [SlotEngine] drives it, rendered by hand and measured sample by sample (I3-D8). Each fixture
 * is 0.3 s of one tone, a second going on where its first ends. On CI only, on the simulator; what a real output adds is I6's.
 */
class AvNodeGraphIosTest {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-player-${Random.nextLong().toULong()}"
    private val output = OfflineOutput()

    /** A song's path names its fixture; "broken" ones are in [folder]. */
    private val fileOf: (String) -> Path? = { path -> path.substringAfterLast('/').let { if (it.startsWith("broken")) folder / it else fixture(it) } }
    private val graph = AvNodeGraph(fileOf, output.engine)

    /** Each start asked of the graph: its slot and the other's node sample. */
    private val plays = mutableListOf<Pair<Int, Long?>>()
    private val told = mutableListOf<String>()
    private val engine = SlotEngine(
        object : NodeGraph by graph {
            override fun play(slot: Int, atNodeFrame: Long?): Long = graph.play(slot, atNodeFrame).also { plays += slot to atNodeFrame }
        },
        object : SlotListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                told += "started $uid"
            }

            override fun onEnded() {
                told += "ended"
            }

            override fun onError(error: SlotError, next: Int) {
                told += "error next $next"
            }
        },
    )

    @AfterTest
    fun close() {
        output.engine.stop()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    private fun load(vararg names: String) = engine.load(names.mapIndexed { at, name -> Projected(at + 1L, song("Music/$name")) }, 0, 0)

    /** Plays till [SlotEngine] says the queue ended, then what the speed unit still holds. */
    private fun playToEnd() {
        engine.setPlayWhenReady(true)
        val ended = mainUntil(each = { output.render(); engine.tick() }) { "ended" in told }
        assertTrue(ended, "not ended: $told, last render ${graph.lastRender(0)} ${graph.lastRender(1)}, ${output.heard()}")
        output.render(12)
    }

    private fun path(name: String) = VOLUME + "Music/" + name

    @Test
    fun `the engine renders two songs back to back with no silent frame between them`() {
        load("first-48-mono.wav", "second-48-mono.wav")
        playToEnd()
        val heard = output.span
        assertEquals(28_800, heard.count(), 40)
        output.assertOneTone(heard.first + 200..heard.last - 200)
        assertEquals(listOf(0 to null, 1 to 14_400L), plays)
        assertEquals(listOf("started 1", "started 2", "ended"), told)
    }

    @Test
    fun `two 44100 songs join on a frame of their own`() {
        load("first-44-stereo.flac", "second-44-stereo.flac")
        playToEnd()
        val heard = output.span
        assertEquals(28_800, heard.count(), 60)
        output.assertOneTone(heard.first + 200..heard.last - 200)
        assertEquals(listOf(0 to null, 1 to 13_230L), plays)
    }

    @Test
    fun `AAC and MP3 songs join without what their encoders added`() {
        for (type in listOf("44-mono.m4a", "44-mono.mp3")) {
            assertEquals(SongFormat(44_100, 13_230), graph.open(path("first-$type")), type)
            output.left.clear()
            told.clear()
            load("first-$type", "second-$type")
            playToEnd()
            val heard = output.span
            assertEquals(28_800, heard.count(), 80)
            assertTrue(output.silence(heard) < 8, "$type: ${output.silence(heard)} silent samples in a row")
            val phases = listOf(4_000, 9_000, 18_000, 24_000).map { output.tone(heard.first + it).second }
            assertTrue(phases.all { abs(it - phases.first()) < 0.5 }, "$type: phases $phases")
            engine.setPlayWhenReady(false)
        }
    }

    @Test
    fun `a 44100 Hz song after a 48000 Hz one plays on the other node with no gap`() {
        load("first-48-mono.wav", "second-44-stereo.wav")
        playToEnd()
        val heard = output.span
        assertEquals(28_800, heard.count(), 60)
        // The player's own rate converter rings for a few samples where its song starts.
        output.assertOneTone(heard.first + 200..heard.last - 200, join = heard.first + 14_400, offAt = 0.1)
        assertEquals(listOf(0 to null, 1 to 14_400L), plays)
        assertEquals(output.left, output.right)
    }

    @Test
    fun `a 48000 Hz song after a 44100 Hz one plays on the other node with no gap`() {
        load("first-44-stereo.wav", "second-48-mono.wav")
        playToEnd()
        val heard = output.span
        assertEquals(28_800, heard.count(), 60)
        output.assertOneTone(heard.first + 200..heard.last - 200, join = heard.first + 14_400, offAt = 0.1)
        assertEquals(listOf(0 to null, 1 to 13_230L), plays)
    }

    @Test
    fun `songs of alternating rates start on the boundary sample at both joins`() {
        for ((names, starts) in listOf(
            listOf("first-48-mono.wav", "second-44-stereo.wav", "first-48-mono.wav") to listOf(14_400L, 13_230L),
            listOf("first-44-stereo.wav", "second-48-mono.wav", "first-44-stereo.wav") to listOf(13_230L, 14_400L),
        )) {
            output.left.clear()
            told.clear()
            plays.clear()
            load(*names.toTypedArray())
            playToEnd()
            val heard = output.span
            assertEquals(43_200, heard.count(), 60)
            assertEquals(listOf(0 to null, 1 to starts[0], 0 to starts[1]), plays)
            output.assertOneTone(heard.first + 200..heard.first + 28_600, join = heard.first + 14_400, offAt = 0.1)
            val wave = OfflineOutput.RATE / OfflineOutput.TONE
            val off = (output.tone(heard.first + 2_000).second - output.tone(heard.first + 30_800).second - 28_800).mod(wave)
            assertTrue(minOf(off, wave - off) < 0.2, "$names: the third song is $off samples off")
            engine.setPlayWhenReady(false)
        }
    }

    @Test
    fun `after a stop the graph takes the new song's rate`() {
        for (names in listOf(listOf("first-48-mono.wav"), listOf("first-44-stereo.flac", "second-44-stereo.flac"), listOf("first-48-mono.wav", "second-48-mono.wav"))) {
            output.left.clear()
            load(*names.toTypedArray())
            engine.setPlayWhenReady(true)
            if (names.size == 1) {
                output.render(10)
                engine.setPlayWhenReady(false)
                output.render(12)
                continue
            }
            playToEnd()
            val heard = output.span
            assertEquals(28_800, heard.count(), 60)
            // At the other rate their join would ring (0.05).
            output.assertOneTone(heard.first + 200..heard.last - 200)
            engine.setPlayWhenReady(false)
            told.clear()
        }
    }

    @Test
    fun `the centre of a surround song is heard on both sides from the boundary sample on`() {
        for ((names, start) in listOf(listOf("first-48-mono.wav", "second-48-centre.flac") to 14_400L, listOf("first-44-stereo.wav", "second-44-centre.m4a") to 13_230L)) {
            output.left.clear()
            output.right.clear()
            told.clear()
            plays.clear()
            load(*names.toTypedArray())
            playToEnd()
            val first = output.span.first
            assertEquals(listOf(0 to null, 1 to start), plays)
            val (level, phase) = output.tone(first + 20_000)
            // A centre goes to each side at 3 dB less.
            assertEquals(OfflineOutput.LEVEL * 0.707, level, 0.03, "$names: the centre's level")
            assertEquals(output.tone(first + 4_000).second, phase, 0.5, "$names: the phase over the boundary")
            assertTrue(output.left.indices.all { abs(output.left[it] - output.right[it]) < 0.001f }, "$names: not the same on both sides")
            engine.setPlayWhenReady(false)
        }
    }

    @Test
    fun `a surround song starts at once and whole after a long wait and a stereo one after it as before`() {
        load("first-48-mono.wav")
        playToEnd()
        engine.setPlayWhenReady(false)
        output.render(1_000)
        for (name in listOf("second-48-centre.flac", "second-48-mono.wav")) {
            output.left.clear()
            told.clear()
            load(name)
            playToEnd()
            assertTrue(output.span.first in 1 until 6_000, "$name first heard at ${output.span.first}")
            assertEquals(14_400, output.span.count(), 60)
            engine.setPlayWhenReady(false)
        }
        assertEquals(OfflineOutput.LEVEL, output.tone(output.span.first + 4_000).first, 0.01)
    }

    @Test
    fun `a converted song's time counts its own frames`() {
        load("first-48-mono.wav", "second-44-stereo.wav")
        engine.setPlayWhenReady(true)
        output.render(40)
        val past = assertNotNull(graph.lastRender(0), "nothing rendered").frame - 14_400
        assertTrue(past > 4_000, "the second song is not on yet: $past")
        assertEquals(past * 44_100 / 48_000, graph.lastRender(1)?.frame)
    }

    @Test
    fun `rate 1_04 renders 1_04 times as fast with the pitch kept`() {
        engine.setSpeed(1.04f, 1f, keepPitch = true)
        load("first-48-mono.wav")
        playToEnd()
        val heard = output.span
        assertEquals(14_400 / 1.04, heard.count().toDouble(), 300.0, output.heard())
        output.assertOneTone(heard.first + 3_000..heard.last - 3_000)
    }

    @Test
    fun `rate 1_04 with the pitch not kept is 1_04 times as high too`() {
        engine.setSpeed(1.04f, 1f, keepPitch = false)
        load("first-48-mono.wav")
        playToEnd()
        val heard = output.span
        assertEquals(14_400 / 1.04, heard.count().toDouble(), 100.0, output.heard())
        assertEquals(0.5, output.tone(heard.first + 3_000, 441 * 1.04).first, 0.01)
    }

    @Test
    fun `a start scheduled before a rate change still lands on the boundary sample`() {
        for (rate in listOf(1.04f, 0.96f)) {
            output.left.clear()
            told.clear()
            plays.clear()
            engine.setSpeed(1f, 1f, keepPitch = true)
            load("first-48-mono.wav", "second-48-mono.wav")
            engine.setPlayWhenReady(true)
            output.render(10)
            assertEquals(listOf(0 to null, 1 to 14_400L), plays)
            val frame = assertNotNull(graph.lastRender(0), "nothing rendered").frame
            assertTrue(frame in 1 until 14_400, "the boundary is not ahead at $frame")
            engine.setSpeed(rate, 1f, keepPitch = true)
            playToEnd()
            val heard = output.span
            // Past the change's own few thousand samples; the boundary is some 14,000 in.
            output.assertOneTone(heard.first + 9_000..heard.last - 3_000)
            assertEquals(2, plays.size)
            engine.setPlayWhenReady(false)
        }
    }

    @Test
    fun `two songs at 1_04 back to back render no silent and no doubled frame`() {
        engine.setSpeed(1.04f, 1f, keepPitch = true)
        load("first-48-mono.wav", "second-48-mono.wav")
        playToEnd()
        val heard = output.span
        assertEquals(28_800 / 1.04, heard.count().toDouble(), 300.0, output.heard())
        output.assertOneTone(heard.first + 3_000..heard.last - 3_000)
    }

    @Test
    fun `the completion handler runs on the main thread`() {
        val onMain = mutableListOf<Boolean>()
        assertNotNull(graph.open(path("first-48-mono.wav")), "not opened")
        graph.schedule(0, path("first-48-mono.wav"), 0) { onMain += NSThread.isMainThread }
        graph.play(0, null)
        output.render(40)
        assertEquals(emptyList(), onMain, "run before the main queue was")
        assertTrue(mainUntil { onMain.isNotEmpty() }, "never done")
        assertEquals(listOf(true), onMain)
    }

    @Test
    fun `a stopped slot's segment never reaches done nor one the engine stopped`() {
        val done = mutableListOf<String>()
        fun start(name: String, rendered: Int) {
            graph.schedule(0, path("first-48-mono.wav"), 0) { done += name }
            graph.play(0, null)
            output.render(rendered)
        }
        start("stopped", 10)
        graph.stop(0)
        start("stopped at its end", 40)
        graph.stop(0)
        start("played", 40)
        assertTrue(mainUntil { done.isNotEmpty() }, "never done")
        graph.stop(0)
        start("the engine stopped", 10)
        output.engine.stop()
        // Running again before the main queue hears of the stop.
        graph.schedule(1, path("first-48-mono.wav"), 0) {}
        graph.play(1, null)
        output.render(2)
        assertNotNull(graph.lastRender(0), "the engine does not run again")
        mainUntil(within = 500.milliseconds) { done.size > 1 }
        assertEquals(listOf("played"), done)
    }

    @Test
    fun `a file AVAudioFile cannot read is told as an error and the next song plays`() {
        FileSystem.SYSTEM.createDirectories(folder)
        FileSystem.SYSTEM.write(folder / "broken.mp3") { writeUtf8("not a song ".repeat(500)) }
        FileSystem.SYSTEM.write(folder / "broken-empty.wav") { }
        load("broken.mp3", "broken-gone.flac", "broken-empty.wav", "first-48-mono.wav")
        playToEnd()
        assertEquals(listOf("started 1", "error next 1", "started 2", "error next 2", "started 3", "error next 3", "started 4", "ended"), told)
        output.assertOneTone(output.span.first + 200..output.span.last - 200)
    }

    @Test
    fun `a read right after a stop and a play sees no render`() {
        load("first-48-mono.wav", "second-48-mono.wav")
        engine.setPlayWhenReady(true)
        assertNull(graph.lastRender(0))
        output.render(3)
        val first = assertNotNull(graph.lastRender(0), "nothing rendered")
        assertTrue(first.frame > 0, "$first")
        assertEquals(first.frame - 14_400, graph.lastRender(1)?.frame, "a start still ahead")
        assertTrue(first.hostNs <= graph.nowNs)

        graph.stop(0)
        assertNull(graph.lastRender(0), "a stopped slot")
        graph.schedule(0, path("first-48-mono.wav"), 0) {}
        graph.play(0, null)
        assertNull(graph.lastRender(0), "the render before the play")
        output.render()
        assertTrue(assertNotNull(graph.lastRender(0)).frame < first.frame, "counted from the play before")
    }

    @Test
    fun `a song played after a long wait starts at once and whole`() {
        for (name in listOf("first-44-stereo.flac", "first-48-mono.wav", "first-44-stereo.wav")) {
            load(name)
            playToEnd()
            engine.setPlayWhenReady(false)
            told.clear()
            output.render(1_000)
            output.left.clear()
            load(name)
            playToEnd()
            val heard = output.span
            // What the speed unit had read ahead, and the margin of a start.
            assertTrue(heard.first in 1 until 6_000, "$name first heard at ${heard.first}")
            assertEquals(14_400, heard.count(), 40)
            output.assertOneTone(heard.first + 200..heard.last - 200)
            engine.setPlayWhenReady(false)
            told.clear()
            output.left.clear()
        }
    }

    @Test
    fun `a song of another rate starts at once and whole after the engine stopped`() {
        load("first-48-mono.wav")
        playToEnd()
        engine.setPlayWhenReady(false)
        output.engine.stop()
        output.left.clear()
        told.clear()
        load("first-44-stereo.flac")
        playToEnd()
        val heard = output.span
        assertTrue(heard.first in 0 until 6_000, "first heard at ${heard.first}")
        assertEquals(14_400, heard.count(), 40)
        output.assertOneTone(heard.first + 200..heard.last - 200)
    }

    @Test
    fun `a seek starts on its own frame of the song`() {
        load("first-44-mono.mp3")
        engine.seek(0, 150)
        playToEnd()
        assertEquals(7_200, output.span.count(), 60)
        // 7,200 samples in, the tone is 66 waves and 16 samples along, at 0.4: half of that is past the rate converter's ringing.
        val start = output.left.indexOfFirst { abs(it) > 0.2f }
        val along = (output.tone(start + 200).second + start).mod(OfflineOutput.RATE / OfflineOutput.TONE)
        assertEquals(16.3, along, 2.0)
    }

    @Test
    fun `the path's delay counts what the speed unit reads ahead`() {
        for (rate in listOf(1f, 1.04f, 2f)) {
            output.left.clear()
            graph.setRate(rate, 1f, keepPitch = true)
            assertNotNull(graph.open(path("first-48-mono.wav")), "not opened")
            graph.schedule(0, path("first-48-mono.wav"), 0) {}
            graph.play(0, null)
            output.render(60)
            val read = assertNotNull(graph.lastRender(0)).frame / rate
            val heard = output.left.size - output.span.first
            val delay = graph.pathDelayUs - graph.ioBufferUs - AVAudioSession.sharedInstance().outputLatency * 1_000_000
            assertEquals((read - heard).toDouble(), delay * OfflineOutput.RATE / 1_000_000, 700.0, "at $rate")
            graph.stop(0)
            output.render(20)
        }
    }

    @Test
    fun `a slot's gain scales its song`() {
        engine.volume = 0.5f
        load("first-48-mono.wav")
        playToEnd()
        assertEquals(0.25, output.tone(output.span.first + 4_000).first, 0.005)
    }

    private fun assertEquals(expected: Int, actual: Int, within: Int) = assertTrue(abs(expected - actual) <= within, "expected $expected within $within, was $actual, ${output.heard()}")
}
