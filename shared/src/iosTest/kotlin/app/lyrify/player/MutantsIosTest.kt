package app.lyrify.player

import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/** Probe: which tests each mutant fails. */
class MutantsIosTest {
    private fun failed(run: () -> Unit, close: () -> Unit): Boolean {
        val bad = try { run(); false } catch (e: Throwable) { println("PROBE why ${e.message?.take(420)}"); true }
        try { close() } catch (e: Throwable) { println("PROBE close ${e.message}") }
        return bad
    }

    @Test
    fun `each mutant`() {
        val names = listOf("none", "next start one sample late", "boundary not mapped to the shared rate", "next starts at once", "no generation on stop", "done without the place check", "never reconnected at the song rate", "reconnected under a playing slot", "only one node reconnected", "rate constant", "varispeed not set", "render before the play counted", "no look-ahead in the delay", "MP3 not trimmed", "start from the connect, not the last render", "from frame ignored", "gain ignored", "frames in the shared rate, not the song", "mono connected as is", "done not on the main thread", "parks under a Camp follower", "never parks", "parked where it ended", "no ticks", "Repeat not handed on", "song start not in the book", "place not saved")
        for (n in List(12) { 0 }) {
            mutant = n
            println("PROBE start $n ${names[n]}")
            val killed = mutableListOf<String>()
            AvNodeGraphIosTest().let { t -> if (failed(t::`the engine renders two songs back to back with no silent frame between them`, t::close)) killed += "the engine renders two songs back to back with no silent frame between them" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`two 44100 songs join on a frame of their own`, t::close)) killed += "two 44100 songs join on a frame of their own" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`AAC and MP3 songs join without what their encoders added`, t::close)) killed += "AAC and MP3 songs join without what their encoders added" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`a 44100 Hz song after a 48000 Hz one plays on the other node with no gap`, t::close)) killed += "a 44100 Hz song after a 48000 Hz one plays on the other node with no gap" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`a 48000 Hz song after a 44100 Hz one plays on the other node with no gap`, t::close)) killed += "a 48000 Hz song after a 44100 Hz one plays on the other node with no gap" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`the song after one that was converted starts on the boundary sample too`, t::close)) killed += "the song after one that was converted starts on the boundary sample too" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`rate 1_04 renders 1_04 times as fast with the pitch kept`, t::close)) killed += "rate 1_04 renders 1_04 times as fast with the pitch kept" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`rate 1_04 with the pitch not kept is 1_04 times as high too`, t::close)) killed += "rate 1_04 with the pitch not kept is 1_04 times as high too" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`a start scheduled before a rate change still lands on the boundary sample`, t::close)) killed += "a start scheduled before a rate change still lands on the boundary sample" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`two songs at 1_04 back to back render no silent and no doubled frame`, t::close)) killed += "two songs at 1_04 back to back render no silent and no doubled frame" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`the completion handler runs on the main thread`, t::close)) killed += "the completion handler runs on the main thread" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`a stopped slot's segment never reaches done nor one the engine stopped`, t::close)) killed += "a stopped slot's segment never reaches done nor one the engine stopped" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`a file AVAudioFile cannot read is told as an error and the next song plays`, t::close)) killed += "a file AVAudioFile cannot read is told as an error and the next song plays" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`a read right after a stop and a play sees no render`, t::close)) killed += "a read right after a stop and a play sees no render" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`a song played after a long wait starts at once and whole`, t::close)) killed += "a song played after a long wait starts at once and whole" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`a song of another rate starts at once and whole after the engine stopped`, t::close)) killed += "a song of another rate starts at once and whole after the engine stopped" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`a seek starts on its own frame of the song`, t::close)) killed += "a seek starts on its own frame of the song" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`the path's delay counts what the speed unit reads ahead`, t::close)) killed += "the path's delay counts what the speed unit reads ahead" }
            AvNodeGraphIosTest().let { t -> if (failed(t::`a slot's gain scales its song`, t::close)) killed += "a slot's gain scales its song" }
            PlayerGraphIosTest().let { t -> if (failed(t::`the queue's end parks at the first song but for a Camp's follower`, t::close)) killed += "the queue's end parks at the first song but for a Camp's follower" }
            PlayerGraphIosTest().let { t -> if (failed(t::`Repeat all goes round to the first song and Repeat off ends the queue after it`, t::close)) killed += "Repeat all goes round to the first song and Repeat off ends the queue after it" }
            PlayerGraphIosTest().let { t -> if (failed(t::`a new player goes on from the song and place the one before it paused at`, t::close)) killed += "a new player goes on from the song and place the one before it paused at" }
            println("PROBE mutant $n ${names[n]}: ${if (killed.isEmpty()) "ALIVE" else "killed by ${killed.size}: " + killed.joinToString(" | ")}")
        }
        mutant = 0
    }

    @Test
    fun `third song`() {
        mutant = 0
        for (names in listOf(listOf("first-48-mono.wav", "second-44-stereo.wav", "first-48-mono.wav"), listOf("first-48-mono.wav", "second-48-mono.wav", "first-48-mono.wav"), listOf("first-44-stereo.flac", "second-44-stereo.flac", "first-44-stereo.flac"))) {
            val output = OfflineOutput()
            val graph = AvNodeGraph({ fixture(it.substringAfterLast('/')) }, output.engine)
            val told = mutableListOf<String>()
            val engine = SlotEngine(object : NodeGraph by graph {
                override fun play(slot: Int, atNodeFrame: Long?): Long = graph.play(slot, atNodeFrame).also { println("PROBE third play $slot $atNodeFrame at ${output.left.size}: ${graph.where()}") }
                override fun stop(slot: Int) { println("PROBE third stop $slot at ${output.left.size}: ${graph.where()}"); graph.stop(slot); println("PROBE third stopped: ${graph.where()}") }
            }, object : SlotListener {
                override fun onEnded() { told += "ended" }
            })
            engine.load(names.mapIndexed { at, name -> Projected(at + 1L, app.lyrify.library.song("Music/$name")) }, 0, 0)
            engine.setPlayWhenReady(true)
            println("PROBE third ended ${mainUntil(each = { output.render(); engine.tick() }) { told.isNotEmpty() }}")
            output.render(12)
            val heard = output.span
            println("PROBE third $names span $heard ${heard.last - heard.first + 1} silent ${output.silence(heard)} tones " + (0 until 8).joinToString { val at = heard.first + 1_000 + it * 5_000; if (at + 1_100 < output.left.size) "$at ${output.tone(at)}" else "-" })
            var runs = 0
            var from = -1
            for (i in heard) if (kotlin.math.abs(output.left[i]) < 1e-3f) { if (from < 0) from = i } else { if (from >= 0 && i - from > 4 && runs++ < 10) println("PROBE third silent $from until $i"); from = -1 }
            output.engine.stop()
        }
    }

    @Test
    fun `a device engine that may not start`() {
        val graph = AvNodeGraph({ fixture(it) })
        println("PROBE device open ${graph.open("first-44-stereo.flac")}")
        graph.schedule(0, "first-44-stereo.flac", 0) { println("PROBE device done") }
        println("PROBE device play ${graph.play(0, null)} ${graph.lastRender(0)} delay ${graph.pathDelayUs}")
        println("PROBE device ran on: ${mainUntil(within = 1.seconds) { graph.lastRender(0) != null }} ${graph.lastRender(0)}")
        graph.stop(0)
    }
}
