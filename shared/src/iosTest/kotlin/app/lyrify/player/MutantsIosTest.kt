package app.lyrify.player

import kotlin.test.Test

/** Probe: which tests each mutant fails. */
class MutantsIosTest {
    private fun failed(run: () -> Unit, close: () -> Unit): String? {
        val bad = try { run(); null } catch (e: Throwable) { "${e.message?.take(160)}".replace("\n", " ") }
        try { close() } catch (e: Throwable) { println("PROBE close ${e.message}") }
        return bad
    }

    @Test
    fun `each mutant`() {
        val names = listOf("none", "next start one sample late", "boundary not mapped to the shared rate", "next starts at once", "apart off by one buffer", "a stopped slot's clock stands still", "no generation on stop", "done with no render told", "starts kept across an engine start", "no wait for the clocks", "waits only for a clock at all", "an empty clock counted as a new one", "left running with no render", "never reconnected at the song rate", "reconnected under a playing slot", "only one node reconnected", "surround connected as stereo", "mono connected as is", "rate constant", "varispeed not set", "render before the play counted", "no look-ahead in the delay", "look-ahead the same at any speed", "MP3 not trimmed", "from frame ignored", "gain ignored", "frames in the shared rate not the song", "done not on the main thread", "parks under a Camp follower", "never parks", "parked where it ended", "the park not stored", "no ticks", "Repeat not handed on", "song start not in the book", "place not saved", "pause not stored")
        val long = listOf(0, 1, 2, 3, 4, 5, 14, 32)
        for (n in listOf(0, 0, 0) + names.indices.filter { it != 0 && it != 27 } + 0) {
            mutant = n
            TURNS = if (n in long) 3_000 else 900
            println("PROBE start $n ${names[n]}")
            val killed = mutableListOf<String>()
            AvNodeGraphIosTest().let { t -> failed(t::`the engine renders two songs back to back with no silent frame between them`, t::close)?.let { killed += "the engine renders two songs back to back with no silent frame between them [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`two 44100 songs join on a frame of their own`, t::close)?.let { killed += "two 44100 songs join on a frame of their own [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`AAC and MP3 songs join without what their encoders added`, t::close)?.let { killed += "AAC and MP3 songs join without what their encoders added [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a 44100 Hz song after a 48000 Hz one plays on the other node with no gap`, t::close)?.let { killed += "a 44100 Hz song after a 48000 Hz one plays on the other node with no gap [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a 48000 Hz song after a 44100 Hz one plays on the other node with no gap`, t::close)?.let { killed += "a 48000 Hz song after a 44100 Hz one plays on the other node with no gap [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`songs of alternating rates start on the boundary sample at both joins`, t::close)?.let { killed += "songs of alternating rates start on the boundary sample at both joins [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`after a stop the graph takes the new song's rate`, t::close)?.let { killed += "after a stop the graph takes the new song's rate [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`the centre of a surround song is heard on both sides from the boundary sample on`, t::close)?.let { killed += "the centre of a surround song is heard on both sides from the boundary sample on [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a surround song starts at once and whole after a long wait and a stereo one after it as before`, t::close)?.let { killed += "a surround song starts at once and whole after a long wait and a stereo one after it as before [$it]" } }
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
            AvNodeGraphIosTest().let { t -> failed(t::`a slot's gain scales its song and one the node is connected anew for`, t::close)?.let { killed += "a slot's gain scales its song and one the node is connected anew for [$it]" } }
            if (n in long) AvNodeGraphIosTest().let { t -> failed(t::`three songs of real length join on the exact sample`, t::close)?.let { killed += "three songs of real length join on the exact sample [$it]" } }
            if (n in long) AvNodeGraphIosTest().let { t -> failed(t::`three songs of real length at 1_04 join with no silent and no doubled frame`, t::close)?.let { killed += "three songs of real length at 1_04 join with no silent and no doubled frame [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a play after the engine stopped starts at once whether its time goes on or begins again`, t::close)?.let { killed += "a play after the engine stopped starts at once whether its time goes on or begins again [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`an engine stopped just before a segment's end never reaches done`, t::close)?.let { killed += "an engine stopped just before a segment's end never reaches done [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`songs join whatever the frames of a render`, t::close)?.let { killed += "songs join whatever the frames of a render [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a seek near the end joins the next song and one inside the last buffer goes on to it`, t::close)?.let { killed += "a seek near the end joins the next song and one inside the last buffer goes on to it [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a song shorter than a render plays and the next one after it`, t::close)?.let { killed += "a song shorter than a render plays and the next one after it [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`a slot's mixer tells its node's time whatever stops or starts`, t::close)?.let { killed += "a slot's mixer tells its node's time whatever stops or starts [$it]" } }
            AvNodeGraphIosTest().let { t -> failed(t::`an engine that renders nothing plays nothing and the next play sounds`, t::close)?.let { killed += "an engine that renders nothing plays nothing and the next play sounds [$it]" } }
            PlayerGraphIosTest().let { t -> failed(t::`the queue's end parks at the first song but for a Camp's follower`, t::close)?.let { killed += "the queue's end parks at the first song but for a Camp's follower [$it]" } }
            PlayerGraphIosTest().let { t -> failed(t::`Repeat all goes round to the first song and Repeat off ends the queue after it`, t::close)?.let { killed += "Repeat all goes round to the first song and Repeat off ends the queue after it [$it]" } }
            if (n in long) PlayerGraphIosTest().let { t -> failed(t::`the player's own ticks schedule each next song ahead of its start`, t::close)?.let { killed += "the player's own ticks schedule each next song ahead of its start [$it]" } }
            PlayerGraphIosTest().let { t -> failed(t::`a queue of one song stores its start once it ended and a new player plays it from there`, t::close)?.let { killed += "a queue of one song stores its start once it ended and a new player plays it from there [$it]" } }
            PlayerGraphIosTest().let { t -> failed(t::`a pause before the first tick stores its place too`, t::close)?.let { killed += "a pause before the first tick stores its place too [$it]" } }
            PlayerGraphIosTest().let { t -> failed(t::`a new player goes on from the song and place the one before it paused at`, t::close)?.let { killed += "a new player goes on from the song and place the one before it paused at [$it]" } }
            println("PROBE mutant $n ${names[n]}: ${if (killed.isEmpty()) "ALIVE" else "killed by ${killed.size}: " + killed.joinToString(" | ")}")
        }
        mutant = 0
        var bad = 0
        repeat(300) { AvNodeGraphIosTest().let { t -> failed(t::`two songs at 1_04 back to back render no silent and no doubled frame`, t::close)?.let { why -> bad++; println("PROBE 1.04 round $it: $why") } } }
        println("PROBE 1.04 failed $bad of 300")
        mutant = 27
        AvNodeGraphIosTest().let { t -> println("PROBE mutant $mutant ${names[mutant]}: ${failed(t::`the completion handler runs on the main thread`, t::close) ?: "ALIVE"}") }
        mutant = 0
        TURNS = 3_000
        println("PROBE done, now a crash for its report")
        platform.posix.sleep(2u)
        platform.posix.abort()
    }
}
