@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.player

import app.lyrify.library.VOLUME
import app.lyrify.library.song
import kotlinx.cinterop.ExperimentalForeignApi
import okio.FileSystem
import okio.Path
import platform.AVFAudio.AVAudioFile
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioMixerNode
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioUnitTimePitch
import platform.AVFAudio.outputLatency
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * AVAudioEngine's graph as [SlotEngine] drives it, rendered by hand and measured sample by sample (I3-D8). Each fixture
 * is 0.3 s of one tone, a second going on where its first ends. On CI only, on the simulator; what a real output adds is I6's.
 */
class AvNodeGraphIosTest {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-player-${Random.nextLong().toULong()}"
    private var output = OfflineOutput()

    /** A song's path names its fixture; "broken" and "short" ones are in [folder], "long" ones are made there. */
    private val fileOf: (String) -> Path? = { path ->
        path.substringAfterLast('/').let { if (it.startsWith("long")) longSong(folder, it) else if (it.startsWith("broken") || it.startsWith("short")) folder / it else fixture(it) }
    }
    private var graph = AvNodeGraph(fileOf, output.engine, output::render1)

    /** Each start asked of the graph: its slot and the other's node sample. */
    private val plays = mutableListOf<Pair<Int, Long?>>()
    private val told = mutableListOf<String>()
    private var engine = slotEngine()

    private fun slotEngine() = SlotEngine(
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

    /** A new graph over an output of [block] frames a render. */
    private fun renderedBy(block: Int) {
        output.engine.stop()
        output = OfflineOutput(block)
        graph = AvNodeGraph(fileOf, output.engine, output::render1)
        engine = slotEngine()
        plays.clear()
        told.clear()
    }

    @AfterTest
    fun close() {
        output.engine.stop()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    private fun load(vararg names: String) = engine.load(names.mapIndexed { at, name -> Projected(at + 1L, song("Music/$name")) }, 0, 0)

    /** Plays till [SlotEngine] says the queue ended, ticked every [blocks] renders, then what the speed unit still holds. */
    private fun playToEnd(blocks: Int = 1) {
        engine.setPlayWhenReady(true)
        val ended = mainUntil(each = { output.render(blocks); engine.tick() }) { "ended" in told }
        assertTrue(output.span.first >= 0, "nothing heard: $told, last render ${graph.lastRender(0)} ${graph.lastRender(1)}")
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
        output.assertOneTone(heard.first + 200..heard.last - 200, joins = listOf(heard.first + 14_400), offAt = 0.1)
        assertEquals(listOf(0 to null, 1 to 14_400L), plays)
        assertEquals(output.left, output.right)
    }

    @Test
    fun `a 48000 Hz song after a 44100 Hz one plays on the other node with no gap`() {
        load("first-44-stereo.wav", "second-48-mono.wav")
        playToEnd()
        val heard = output.span
        assertEquals(28_800, heard.count(), 60)
        output.assertOneTone(heard.first + 200..heard.last - 200, joins = listOf(heard.first + 14_400), offAt = 0.1)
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
            output.assertOneTone(heard.first + 200..heard.first + 28_600, joins = listOf(heard.first + 14_400), offAt = 0.1)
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

    /** [play] till a segment's done came: AVAudioPlayerNode was seen to leave one out, so it is played again, 5 times at most. */
    private fun playedUntilDone(done: () -> Boolean, play: () -> Unit) {
        repeat(5) {
            graph.stop(0)
            play()
            if (mainUntil(within = 3.seconds, turns = 300, done = done)) return
            println("no done in try ${it + 1}")
        }
        fail("never done")
    }

    @Test
    fun `the completion handler runs on the main thread`() {
        val onMain = mutableListOf<Boolean>()
        playedUntilDone(onMain::isNotEmpty) {
            assertNotNull(graph.open(path("first-48-mono.wav")), "not opened")
            graph.schedule(0, path("first-48-mono.wav"), 0) { onMain += NSThread.isMainThread }
            graph.play(0, null)
            output.render(40)
            assertEquals(emptyList(), onMain, "run before the main queue was")
        }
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
        playedUntilDone(done::isNotEmpty) { start("played", 40) }
        graph.stop(0)
        start("the engine stopped", 10)
        output.engine.stop()
        // Running again before the main queue hears of the stop.
        graph.schedule(1, path("first-48-mono.wav"), 0) {}
        graph.play(1, null)
        output.render(2)
        assertNotNull(graph.lastRender(1), "the engine does not run again")
        assertNull(graph.lastRender(0), "a play from before the engine stopped")
        mainUntil(within = 500.milliseconds, turns = 0) { done.size > 1 }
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
        load("first-48-mono.wav")
        engine.setPlayWhenReady(true)
        assertNull(graph.lastRender(0), "the render before the first play")
        engine.setPlayWhenReady(false)

        load("first-48-mono.wav", "second-48-mono.wav")
        engine.setPlayWhenReady(true)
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
            output.render(5)
            // It reads in pieces of its own: the mean over some renders. At another speed it blurs a song's first sample by its
            // window, so where the song is first heard is some 5 ms early there (measured: 1, 111 and 263 samples off).
            val ahead = List(16) {
                output.render()
                assertNotNull(graph.lastRender(0)).frame / rate - output.left.size
            }.map { it + output.span.first }
            val delay = graph.pathDelayUs - graph.ioBufferUs - AVAudioSession.sharedInstance().outputLatency * 1_000_000
            assertEquals(ahead.average(), delay * OfflineOutput.RATE / 1_000_000, if (rate == 1f) 10.0 else 300.0, "at $rate")
            graph.stop(0)
            output.render(20)
        }
    }

    @Test
    fun `a slot's gain scales its song and one the node is connected anew for`() {
        engine.volume = 0.5f
        for ((name, level) in listOf("first-48-mono.wav" to 0.25, "first-44-stereo.flac" to 0.25, "second-48-centre.flac" to 0.25 * 0.707)) {
            output.left.clear()
            told.clear()
            load(name)
            playToEnd()
            assertEquals(level, output.tone(output.span.first + 4_000).first, 0.015, name)
            engine.setPlayWhenReady(false)
        }
    }

    /** Three songs of real length: each next one is scheduled 5 s ahead by a tick, the third on the slot the first left 3 s before. */
    private fun playLong(rates: List<Int>) {
        load(*rates.mapIndexed { at, rate -> "long-$rate-$at.wav" }.toTypedArray())
        engine.setPlayWhenReady(true)
        output.render(40)
        assertEquals(listOf<Pair<Int, Long?>>(0 to null), plays, "the next song is scheduled too early")
        playToEnd(blocks = 20)
        assertEquals(listOf("started 1", "started 2", "started 3", "ended"), told)
        assertEquals(listOf(0 to null, 1 to (LONG_SECONDS * rates[0]).roundToLong(), 0 to (LONG_SECONDS * rates[1]).roundToLong()), plays)
    }

    @Test
    fun `three songs of real length join on the exact sample`() {
        for (rates in listOf(listOf(48_000, 48_000, 48_000), listOf(44_100, 48_000, 44_100))) {
            output.left.clear()
            told.clear()
            plays.clear()
            playLong(rates)
            val heard = output.span
            assertEquals(3 * LONG_FRAMES, heard.count(), 60)
            output.assertOneTone(heard.first + 200..heard.last - 200, joins = listOf(1, 2).map { heard.first + it * LONG_FRAMES }, offAt = 0.1)
            engine.setPlayWhenReady(false)
        }
    }

    @Test
    fun `three songs of real length at 1_04 join with no silent and no doubled frame`() {
        engine.setSpeed(1.04f, 1f, keepPitch = true)
        playLong(listOf(48_000, 48_000, 48_000))
        val heard = output.span
        // Apple's unit runs 0.11 % slower than 1.04 (measured: 1.0389); the joins are looked at below.
        assertEquals(3 * LONG_FRAMES / 1.04, heard.count().toDouble(), 1_700.0, output.heard())
        for (song in 1..2) {
            val join = heard.first + (song * LONG_FRAMES / 1.04).toInt()
            output.assertOneTone(join - 6_000..join + 6_000)
        }
    }

    @Test
    fun `a play after the engine stopped starts at once whether its time goes on or begins again`() {
        for (again in listOf(false, true)) for (rate in listOf(44, 48)) {
            renderedBy(512)
            val other = if (rate == 44) "first-48-mono.wav" else "first-44-stereo.wav"
            val names = if (rate == 44) arrayOf("first-44-stereo.flac", "second-44-stereo.flac") else arrayOf("first-48-mono.wav", "second-48-mono.wav")
            load(other)
            playToEnd()
            output.render(1_000)
            // Connected at another rate while the engine runs.
            load(*names)
            engine.setPlayWhenReady(true)
            output.render(10)
            engine.setPlayWhenReady(false)
            // What the speed unit still holds would be heard at the next start.
            output.render(12)
            output.engine.stop()
            if (again) output.engine.reset()
            output.left.clear()
            told.clear()
            load(*names)
            playToEnd()
            val heard = output.span
            val what = "at $rate, begun again $again: ${output.heard()}"
            assertTrue(heard.first in 0 until 6_000, "first heard late $what")
            assertEquals(28_800, heard.count(), 60)
            output.assertOneTone(heard.first + 200..heard.last - 200)
        }
    }

    @Test
    fun `an engine stopped just before a segment's end never reaches done`() {
        for (from in listOf(0L, 14_400L - 4_320)) for (restarted in listOf(false, true)) {
            renderedBy(512)
            var done = 0
            val count = 14_400 - from
            graph.schedule(0, path("first-48-mono.wav"), from) { done++ }
            graph.play(0, null)
            output.render()
            while (assertNotNull(graph.lastRender(0)).frame < count - 2_400) output.render()
            assertTrue(assertNotNull(graph.lastRender(0)).frame < count, "rendered to its end")
            output.engine.stop()
            if (restarted) {
                graph.schedule(1, path("first-48-mono.wav"), 0) {}
                graph.play(1, null)
                output.render(2)
                assertNotNull(graph.lastRender(1), "the engine does not run again")
            }
            mainUntil(within = 500.milliseconds, turns = 0) { done > 0 }
            assertEquals(0, done, "from $from, restarted $restarted")
        }
    }

    @Test
    fun `songs join whatever the frames of a render`() {
        for (block in listOf(128, 256, 1_024)) {
            renderedBy(block)
            engine.setSpeed(1.04f, 1f, keepPitch = true)
            load("first-48-mono.wav", "second-48-mono.wav")
            playToEnd()
            output.render(64)
            val faster = output.span
            assertEquals(28_800 / 1.04, faster.count().toDouble(), 300.0, "$block at 1.04: ${output.heard()}")
            output.assertOneTone(faster.first + 3_000..faster.last - 3_000)

            renderedBy(block)
            load("first-48-mono.wav", "second-44-stereo.wav")
            playToEnd()
            output.render(64)
            val heard = output.span
            assertEquals(28_800, heard.count(), 60)
            output.assertOneTone(heard.first + 200..heard.last - 200, joins = listOf(heard.first + 14_400), offAt = 0.1)
        }
    }

    @Test
    fun `a seek near the end joins the next song and one inside the last buffer goes on to it`() {
        for ((ms, left) in listOf(250L to 2_400, 295L to 0)) {
            output.left.clear()
            told.clear()
            load("first-48-mono.wav", "second-48-mono.wav")
            engine.seek(0, ms)
            playToEnd()
            assertEquals(listOf("started 1", "started 2", "ended"), told.takeLast(3), "from $ms")
            val heard = output.span
            if (left > 0) assertEquals(14_400 + left, heard.count(), 60)
            output.assertOneTone(heard.last - 14_000..heard.last - 200)
            engine.setPlayWhenReady(false)
            told.clear()
            load()
        }
    }

    @Test
    fun `a slot's render goes on counting its song's frames after its segment's end`() {
        val format = assertNotNull(graph.open(path("second-44-stereo.wav")))
        graph.schedule(0, path("second-44-stereo.wav"), 0) {}
        graph.play(0, null)
        output.render((format.frames * 48_000 / 44_100 / 512).toInt() + 12)
        val past = assertNotNull(graph.lastRender(0)).frame
        assertTrue(past > format.frames, "at $past of ${format.frames}")
        // One second on, the end of any path is behind it.
        repeat(94) {
            output.render()
            mainUntil(within = 0.milliseconds, turns = 0) { false }
        }
        val on = assertNotNull(graph.lastRender(0)).frame - past
        assertTrue(abs(on - 94 * 512 * 44_100L / 48_000) <= 512, "$on frames on")
    }

    /**
     * What came out of first-48-mono.wav from its first sample on, played at [rate] and at [last] from 2,048 frames before its
     * end, then [after] its last frame was rendered; [followed] when that plays another song.
     */
    private fun heardPastItsEnd(rate: Float, last: Float, keepPitch: Boolean, followed: Boolean = false, after: () -> Unit = {}): List<Float> {
        renderedBy(512)
        graph.setRate(rate, 1f, keepPitch)
        val frames = assertNotNull(graph.open(path("first-48-mono.wav"))).frames
        graph.schedule(0, path("first-48-mono.wav"), 0) {}
        graph.play(0, null)
        output.render()
        fun past(): Long = assertNotNull(graph.lastRender(0)).frame - frames
        fun renderTo(left: Long) = assertTrue((0..100).any { (past() >= -left).also { there -> if (!there) output.render() } }, "never $left from its end")
        renderTo(2_048)
        graph.setRate(last, 1f, keepPitch)
        renderTo(0)
        // The path without the output's part, less what was rendered past the end.
        val held = (graph.pathDelayUs - graph.ioBufferUs - AVAudioSession.sharedInstance().outputLatency * 1e6) * 48_000 / 1e6 - past() / last
        val end = output.span.last
        after()
        output.render(64)
        val heard = output.left.drop(output.span.first)
        // After a change of speed what the unit pulled before it may still come out.
        assertTrue(output.span.last - end > held - 600 && (followed || rate != last || output.span.last - end < held + 600), "at $rate then $last, pitch kept $keepPitch: ${output.span.last - end} samples in the path, told $held")
        return heard
    }

    @Test
    fun `a slot stopped right after its song's last frame is heard to its end all the same`() {
        for (keepPitch in listOf(true, false)) for ((rate, last) in listOf(1f to 1f, 1.04f to 1.04f, 2f to 1f)) {
            val whole = heardPastItsEnd(rate, last, keepPitch)
            val stopped = heardPastItsEnd(rate, last, keepPitch) { graph.stop(0) }
            assertEquals(whole.size, stopped.size, "at $rate then $last, pitch kept $keepPitch")
            assertEquals(-1, whole.zip(stopped).indexOfFirst { (a, b) -> abs(a - b) > 1e-3f }, "at $rate then $last, pitch kept $keepPitch")
        }
    }

    @Test
    fun `after the output's rate changed a song goes on whole with no new connections`() {
        for ((rate, name) in listOf(44_100.0 to "first-48-mono.wav", 48_000.0 to "first-44-stereo.wav", 24_000.0 to "first-48-mono.wav")) {
            told.clear()
            load(name)
            engine.setPlayWhenReady(true)
            output.render(10)
            engine.tick()
            output.outputAt(rate)
            engine.seek(0, 0)
            playToEnd()
            val heard = output.assertWholeAfterOldSound((14_400 * rate / 48_000).toInt(), "$name at $rate")
            assertEquals(0.5, output.tone(heard.first + 1_000, OfflineOutput.TONE * OfflineOutput.RATE / rate).first, 0.02, "$name at $rate")
            engine.setPlayWhenReady(false)
        }
    }

    @Test
    fun `a song of another rate started right after a stop leaves the end of the one before whole`() {
        val whole = heardPastItsEnd(1f, 1f, keepPitch = true).dropLastWhile { abs(it) <= OfflineOutput.HEARD }
        val both = heardPastItsEnd(1f, 1f, keepPitch = true, followed = true) {
            graph.stop(0)
            assertNotNull(graph.open(path("first-44-stereo.wav")))
            graph.schedule(0, path("first-44-stereo.wav"), 0) {}
            graph.play(0, null)
        }
        assertEquals(-1, whole.zip(both).indexOfFirst { (a, b) -> abs(a - b) > 1e-3f }, "of ${whole.size} samples")
        assertTrue(both.drop(whole.size).count { abs(it) > OfflineOutput.HEARD } > 10_000, "the next song was not heard")
    }

    @Test
    fun `a song shorter than a render plays and the next one after it`() {
        FileSystem.SYSTEM.createDirectories(folder)
        wav(folder / "short.wav", 48_000, List(200) { 0.5 })
        load("short.wav", "first-48-mono.wav")
        playToEnd()
        assertEquals(listOf("started 1", "started 2", "ended"), told)
        assertTrue(output.left.count { it > 0.4f } >= 190, "the short song is not heard: ${output.heard()}")
        output.assertOneTone(output.span.last - 14_000..output.span.last - 200)
    }

    @Test
    fun `a slot's mixer tells its node's time whatever stops or starts`() {
        val nodes = List(2) { AVAudioPlayerNode() }
        val mixers = List(2) { AVAudioMixerNode() }
        val songs = AVAudioMixerNode()
        val pitch = AVAudioUnitTimePitch()
        fun stereo(rate: Double) = AVAudioFormat(standardFormatWithSampleRate = rate, channels = 2u)
        (nodes + mixers + songs + pitch).forEach(output.engine::attachNode)
        output.engine.connect(songs, pitch, stereo(48_000.0))
        output.engine.connect(pitch, output.engine.mainMixerNode, stereo(48_000.0))
        fun connect(rate: Double) = mixers.forEachIndexed { bus, mixer ->
            output.engine.connect(mixer, songs, 0u, bus.toULong(), stereo(rate))
            output.engine.connect(nodes[bus], mixer, stereo(rate))
        }
        fun start() = assertTrue(output.engine.startAndReturnError(null), "not started")
        fun samples() = (nodes + mixers).map { it.lastRenderTime?.sampleTime }
        fun told(what: String): Long {
            repeat(3) {
                output.render(7)
                assertEquals(1, samples().distinct().size, "$what: ${samples()}")
            }
            return assertNotNull(samples().first(), what)
        }
        connect(48_000.0)
        start()
        told("started")
        val file = AVAudioFile(forReading = NSURL.fileURLWithPath(fixture("first-48-mono.wav").toString()), error = null)
        nodes[0].scheduleSegment(file, 0, 14_400u, null, null)
        nodes[0].playAtTime(null)
        val playing = told("one plays")
        nodes[0].stop()
        assertEquals(playing + 21 * 512, told("it stopped"))
        connect(44_100.0)
        val before = told("connected at another rate")
        output.engine.stop()
        start()
        assertEquals(before, samples().first(), "the old time till a render")
        assertTrue(told("started again") > before, "the time does not go on")
        output.engine.stop()
        output.engine.reset()
        start()
        assertTrue(assertNotNull(samples().first()) > before, "the old time till a render")
        assertTrue(told("started after a reset") < before, "the time does not begin again")
    }

    @Test
    fun `an engine that renders nothing plays nothing and the next play sounds`() {
        var renders = false
        graph = AvNodeGraph(fileOf, output.engine) { if (renders) output.render() }
        engine = slotEngine()
        load("first-48-mono.wav")
        engine.setPlayWhenReady(true)
        assertEquals(false, output.engine.running, "left running")
        assertNull(graph.lastRender(0))
        assertEquals(false, engine.isPlaying)
        renders = true
        engine.setPlayWhenReady(false)
        playToEnd()
        assertEquals(14_400, output.span.count(), 40)
    }

    @Test
    fun `a start held in silence is heard whole once let go and waits for no render`() {
        // From a graph that never ran, then a song at another rate put on in the hold.
        for ((before, name) in listOf(null to "first-44-stereo.wav", "first-44-stereo.wav" to "first-48-mono.wav")) {
            load(before ?: name)
            engine.campHold(true)
            if (before != null) load(name)
            assertTrue(graph.running, name)
            output.render(40)
            assertEquals(-1, output.span.first, "$name ${output.heard()}")
            assertEquals(emptyList(), plays, name)
            val rendered = output.left.size
            engine.campHold(false)
            assertEquals(rendered, output.left.size, "$name waited for a render")
            assertEquals(listOf<Pair<Int, Long?>>(0 to null), plays, name)
            output.render(80)
            val heard = output.span
            assertTrue(heard.first - rendered in 1 until 6_000, "$name ${output.heard()}, asked at $rendered")
            assertEquals(14_400, heard.count(), 80)
            engine.setPlayWhenReady(false)
            output.render(20)
            output.left.clear()
            plays.clear()
        }
    }

    @Test
    fun `a graph that renders nothing as it is started is not running and a later play sounds`() {
        var renders = false
        graph = AvNodeGraph(fileOf, output.engine) { if (renders) output.render() }
        engine = slotEngine()
        assertEquals(false, graph.start())
        assertEquals(false, graph.running)
        renders = true
        load("first-48-mono.wav")
        playToEnd()
        assertEquals(14_400, output.span.count(), 40)
    }

    @Test
    fun `a next song whose song before never started waits and a pause then Play starts that one at its place`() {
        var pauses = 0
        // The first wait runs out, a second one would not.
        graph = AvNodeGraph(fileOf, output.engine) { if (++pauses > 500) output.render() }
        engine = slotEngine()
        load("first-48-mono.wav", "second-48-mono.wav")
        engine.seek(0, 100)
        engine.setPlayWhenReady(true)
        repeat(20) {
            output.render()
            engine.tick()
        }
        assertEquals(listOf("started 1"), told)
        assertEquals(listOf<Any>(0, 100L, true, false), listOf(engine.index, engine.positionMs, engine.playWhenReady, engine.isPlaying))
        assertEquals(-1, output.span.first, output.heard())
        engine.setPlayWhenReady(false)
        output.left.clear()
        playToEnd()
        val heard = output.span
        assertEquals(24_000, heard.count(), 60)
        output.assertOneTone(heard.first + 200..heard.last - 200)
        assertEquals(listOf("started 1", "started 2", "ended"), told)
    }

    @Test
    fun `an engine that stops while its first render is waited for ends the wait and plays nothing`() {
        var pauses = 0
        graph = AvNodeGraph(fileOf, output.engine) {
            pauses++
            output.engine.stop()
        }
        engine = slotEngine()
        load("first-48-mono.wav")
        engine.setPlayWhenReady(true)
        assertEquals(1, pauses)
        assertEquals(false, output.engine.running)
        assertEquals(false, engine.isPlaying)
    }

    @Test
    fun `a clock that tells nothing and then the old time after a start tells no new time yet`() {
        fun pausesTill(before: List<Long?>, vararg told: List<Long?>): Int? {
            var at = 0
            return if (tellNewTime(before, { told[at.coerceAtMost(told.lastIndex)] }, { true }, { at++ })) at else null
        }
        val none = listOf<Long?>(null, null)
        val old = listOf<Long?>(900, 900)
        assertEquals(3, pausesTill(none, none, old, old, listOf(1_412, 1_412)))
        assertEquals(3, pausesTill(none, none, old, listOf(null, 1_412), listOf(512, 512)), "begun again")
        assertEquals(2, pausesTill(old, old, listOf(1_412, 900), listOf(1_412, 1_412)), "one of the two still old")
        assertEquals(0, pausesTill(old, listOf(1_412, 1_412)))
        assertNull(pausesTill(none, none, old), "no render at all")
    }

    @Test
    fun `two clocks are as far apart as a read with no render inside it tells`() {
        /** The clocks as each read finds them, the last one from then on; a pause goes to the next render. */
        fun apart(other: Long, held: List<Long>): Long {
            var reads = 0
            var renders = 0
            return clocksApart(
                { held.getOrElse(reads++) { held.last() } + renders * 512 },
                { other + renders * 512 },
                { renders++ },
            ).also { assertTrue(reads <= 10, "$reads reads") }
        }
        assertEquals(0, apart(5_120, listOf(5_120)))
        assertEquals(512, apart(5_120, listOf(5_632)))
        assertEquals(-512, apart(5_120, listOf(4_608)))
        assertEquals(0, apart(5_120, listOf(4_608, 5_120)), "a render inside the first read")
        assertEquals(0, apart(5_120, listOf(4_608, 5_120, 4_608, 5_120)), "a render inside the first two reads")
        // The other slot has rendered its part, this one has not yet.
        var renders = 0
        assertEquals(0, clocksApart({ 5_120L + renders * 512 }, { 5_120L + maxOf(renders, 1) * 512 }, { renders++ }), "read inside a render")
        renders = 0
        assertEquals(512, clocksApart({ 5_632L + renders * 512 }, { 5_120L + maxOf(renders, 1) * 512 }, { renders++ }), "0 only inside a render")
        // A render between the two clocks in each of the first two reads: they agree, and count for nothing.
        renders = 0
        var inside = 2
        assertEquals(0, clocksApart({ 5_120L + renders * 512 }, { if (inside-- > 0) renders++; 5_120L + renders * 512 }, { renders++ }), "a render inside two reads that agree")
        // Each read of the one slot finds one more render: the last one is taken as it is.
        var held = 4_608L
        assertEquals(512, clocksApart({ held.also { held += 512 } }, { held - 1_024 }, {}), "a render inside every read")
    }

    private fun assertEquals(expected: Int, actual: Int, within: Int) = assertTrue(abs(expected - actual) <= within, "expected $expected within $within, was $actual, ${output.heard()}")

    private companion object {
        /** A long song's frames as rendered, at 48 kHz. */
        const val LONG_FRAMES = 388_800
    }

    @Test
    fun `a song whose file is gone since it began goes on after a pause and a seek and one never opened is unreadable`() {
        FileSystem.SYSTEM.createDirectories(folder)
        FileSystem.SYSTEM.copy(longSong(folder, "long-48000-0.wav"), folder / "short-kept.wav")
        load("short-kept.wav", "short-gone.wav")
        fun heard(what: String) = assertTrue(mainUntil(each = { output.render() }) { engine.isPlaying }, "not heard $what: $told")
        engine.setPlayWhenReady(true)
        heard("at first")
        FileSystem.SYSTEM.delete(folder / "short-kept.wav")
        engine.setPlayWhenReady(false)
        engine.setPlayWhenReady(true)
        heard("after a pause")
        engine.seek(0, 4_000)
        heard("after a seek")
        assertTrue(engine.positionMs >= 4_000, "at ${engine.positionMs}")
        assertEquals(listOf("started 1"), told)
        engine.toNext()
        assertEquals(listOf("started 1", "started 2", "error next -1"), told.take(3))
    }

    @Test
    fun `a song moved between the answer and the open is asked for once more`() {
        FileSystem.SYSTEM.createDirectories(folder)
        val (was, saved) = listOf(folder / "short-arrived.wav", folder / "short-saved.wav")
        FileSystem.SYSTEM.copy(fixture("first-48-mono.wav"), was)
        // Save moves it as soon as its place is told.
        val moving = AvNodeGraph({ if (FileSystem.SYSTEM.exists(was)) was.also { FileSystem.SYSTEM.atomicMove(was, saved) } else saved }, OfflineOutput().engine)
        assertEquals(SongFormat(48_000, 14_400), moving.open("kjbfile://f1"))
        assertFalse(FileSystem.SYSTEM.exists(was))
    }

    @Test
    fun `a song opened in a call and on no slot yet opens again once its file is gone`() {
        FileSystem.SYSTEM.createDirectories(folder)
        val at = folder / "short-taken.wav"
        FileSystem.SYSTEM.copy(fixture("first-48-mono.wav"), at)
        val held = AvNodeGraph({ at.takeIf(FileSystem.SYSTEM::exists) }, OfflineOutput().engine)
        assertEquals(SongFormat(48_000, 14_400), held.open("kjbfile://f1"))
        FileSystem.SYSTEM.delete(at)
        assertEquals(SongFormat(48_000, 14_400), held.open("kjbfile://f1"))
        assertNull(held.open("kjbfile://f2"))
    }
}
