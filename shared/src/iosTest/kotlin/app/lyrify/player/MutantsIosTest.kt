package app.lyrify.player

import kotlin.test.Test

/** Probe: which tests each mutant fails. */
class MutantsIosTest {
    private fun failed(run: () -> Unit, close: () -> Unit): String? {
        val bad = try { run(); null } catch (e: Throwable) { "${e.message?.take(400)}".replace("\n", " ") }
        try { close() } catch (e: Throwable) { println("PROBE close ${e.message}") }
        return bad
    }

    @Test
    fun `each mutant`() {
        val names = listOf("none", "next start one sample late", "boundary not mapped to the shared rate", "next starts at once", "no generation on stop", "done without the place check", "never reconnected at the song rate", "reconnected under a playing slot", "only one node reconnected", "rate constant", "varispeed not set", "render before the play counted", "no look-ahead in the delay", "MP3 not trimmed", "start from the connect, not the last render", "from frame ignored", "gain ignored", "frames in the shared rate, not the song", "mono connected as is", "done not on the main thread", "parks under a Camp follower", "never parks", "parked where it ended", "no ticks", "Repeat not handed on", "song start not in the book", "place not saved", "pause not stored")
        for (n in List(5) { 0 } + listOf(20, 21, 22, 24, 25, 25, 25, 26)) {
            mutant = n
            val killed = mutableListOf<String>()
            AvNodeGraphIosTest().let { t -> failed(t::`the engine renders two songs back to back with no silent frame between them`, t::close)?.let { killed += "the engine renders two songs back to back with no silent frame between them [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`two 44100 songs join on a frame of their own`, t::close)?.let { killed += "two 44100 songs join on a frame of their own [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`AAC and MP3 songs join without what their encoders added`, t::close)?.let { killed += "AAC and MP3 songs join without what their encoders added [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a 44100 Hz song after a 48000 Hz one plays on the other node with no gap`, t::close)?.let { killed += "a 44100 Hz song after a 48000 Hz one plays on the other node with no gap [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a 48000 Hz song after a 44100 Hz one plays on the other node with no gap`, t::close)?.let { killed += "a 48000 Hz song after a 44100 Hz one plays on the other node with no gap [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`the song after one that was converted starts on the boundary sample too`, t::close)?.let { killed += "the song after one that was converted starts on the boundary sample too [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a converted song's time counts its own frames`, t::close)?.let { killed += "a converted song's time counts its own frames [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`rate 1_04 renders 1_04 times as fast with the pitch kept`, t::close)?.let { killed += "rate 1_04 renders 1_04 times as fast with the pitch kept [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`rate 1_04 with the pitch not kept is 1_04 times as high too`, t::close)?.let { killed += "rate 1_04 with the pitch not kept is 1_04 times as high too [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a start scheduled before a rate change still lands on the boundary sample`, t::close)?.let { killed += "a start scheduled before a rate change still lands on the boundary sample [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`two songs at 1_04 back to back render no silent and no doubled frame`, t::close)?.let { killed += "two songs at 1_04 back to back render no silent and no doubled frame [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`the completion handler runs on the main thread`, t::close)?.let { killed += "the completion handler runs on the main thread [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a stopped slot's segment never reaches done nor one the engine stopped`, t::close)?.let { killed += "a stopped slot's segment never reaches done nor one the engine stopped [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a file AVAudioFile cannot read is told as an error and the next song plays`, t::close)?.let { killed += "a file AVAudioFile cannot read is told as an error and the next song plays [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a read right after a stop and a play sees no render`, t::close)?.let { killed += "a read right after a stop and a play sees no render [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a song played after a long wait starts at once and whole`, t::close)?.let { killed += "a song played after a long wait starts at once and whole [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a song of another rate starts at once and whole after the engine stopped`, t::close)?.let { killed += "a song of another rate starts at once and whole after the engine stopped [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a seek starts on its own frame of the song`, t::close)?.let { killed += "a seek starts on its own frame of the song [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`the path's delay counts what the speed unit reads ahead`, t::close)?.let { killed += "the path's delay counts what the speed unit reads ahead [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a slot's gain scales its song`, t::close)?.let { killed += "a slot's gain scales its song [$it]" } }
            PlayerGraphIosTest().let { t -> failed(t::`the queue's end parks at the first song but for a Camp's follower`, t::close)?.let { killed += "the queue's end parks at the first song but for a Camp's follower [$it]" } }
            PlayerGraphIosTest().let { t -> failed(t::`Repeat all goes round to the first song and Repeat off ends the queue after it`, t::close)?.let { killed += "Repeat all goes round to the first song and Repeat off ends the queue after it [$it]" } }
            PlayerGraphIosTest().let { t -> failed(t::`a pause before the first tick stores its place too`, t::close)?.let { killed += "a pause before the first tick stores its place too [$it]" } }
            PlayerGraphIosTest().let { t -> failed(t::`a new player goes on from the song and place the one before it paused at`, t::close)?.let { killed += "a new player goes on from the song and place the one before it paused at [$it]" } }
            println("PROBE mutant $n ${names[n]}: ${if (killed.isEmpty()) "ALIVE" else "killed by ${killed.size}: " + killed.joinToString(" | ")}")
        }
        mutant = 19
        AvNodeGraphIosTest().let { t -> println("PROBE mutant 19 ${names[19]}: ${failed(t::`the completion handler runs on the main thread`, t::close) ?: "ALIVE"}") }
        mutant = 0
        var bad = 0
        repeat(0) { AvNodeGraphIosTest().let { t -> failed(t::`two songs at 1_04 back to back render no silent and no doubled frame`, t::close)?.let { why -> bad++; println("PROBE 1.04 round $it: $why") } } }
        println("PROBE 1.04 failed $bad of 300")
    }
}
