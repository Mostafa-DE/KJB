package app.lyrify.player

import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Probe: which tests each mutant fails. */
class MutantsIosTest {
    private fun failed(run: () -> Unit, close: () -> Unit): String? {
        val bad = try { run(); null } catch (e: Throwable) { "${e.message?.take(160)}".replace("\n", " ") }
        try { close() } catch (e: Throwable) { println("PROBE close ${e.message}") }
        return bad
    }

    @Test
    fun `each mutant`() {
        val names = listOf("none", "next start one sample late", "boundary not mapped to the shared rate", "next starts at once", "apart off by one buffer", "a stopped slot's clock stands still", "no generation on stop", "done with no render told", "starts kept across an engine start", "no wait for the clocks", "waits only for a clock at all", "an empty clock counted as a new one", "the old time after none counted as new", "a clock that told none never taken", "waits on when the engine stopped", "a join with nothing before it starts at once", "apart always 0", "apart with its sign turned", "apart read over a render", "apart taken from one read", "left running with no render", "never reconnected at the song rate", "reconnected under a playing slot", "only one node reconnected", "surround connected as stereo", "mono connected as is", "rate constant", "varispeed not set", "render before the play counted", "no look-ahead in the delay", "look-ahead the same at any speed", "MP3 not trimmed", "from frame ignored", "gain ignored", "frames in the shared rate not the song", "done not on the main thread", "parks under a Camp follower", "never parks", "parked where it ended", "the park not stored", "no ticks", "Repeat not handed on", "song start not in the book", "place not saved", "pause not stored", "no tick end", "tick end with no path delay", "0 apart taken at once")
        val every = listOf<Pair<String, () -> String?>>(
            "the engine renders two songs back to back with no silent frame between them" to { AvNodeGraphIosTest().let { t -> failed(t::`the engine renders two songs back to back with no silent frame between them`, t::close) } },
            "two 44100 songs join on a frame of their own" to { AvNodeGraphIosTest().let { t -> failed(t::`two 44100 songs join on a frame of their own`, t::close) } },
            "AAC and MP3 songs join without what their encoders added" to { AvNodeGraphIosTest().let { t -> failed(t::`AAC and MP3 songs join without what their encoders added`, t::close) } },
            "a 44100 Hz song after a 48000 Hz one plays on the other node with no gap" to { AvNodeGraphIosTest().let { t -> failed(t::`a 44100 Hz song after a 48000 Hz one plays on the other node with no gap`, t::close) } },
            "a 48000 Hz song after a 44100 Hz one plays on the other node with no gap" to { AvNodeGraphIosTest().let { t -> failed(t::`a 48000 Hz song after a 44100 Hz one plays on the other node with no gap`, t::close) } },
            "songs of alternating rates start on the boundary sample at both joins" to { AvNodeGraphIosTest().let { t -> failed(t::`songs of alternating rates start on the boundary sample at both joins`, t::close) } },
            "after a stop the graph takes the new song's rate" to { AvNodeGraphIosTest().let { t -> failed(t::`after a stop the graph takes the new song's rate`, t::close) } },
            "the centre of a surround song is heard on both sides from the boundary sample on" to { AvNodeGraphIosTest().let { t -> failed(t::`the centre of a surround song is heard on both sides from the boundary sample on`, t::close) } },
            "a surround song starts at once and whole after a long wait and a stereo one after it as before" to { AvNodeGraphIosTest().let { t -> failed(t::`a surround song starts at once and whole after a long wait and a stereo one after it as before`, t::close) } },
            "a converted song's time counts its own frames" to { AvNodeGraphIosTest().let { t -> failed(t::`a converted song's time counts its own frames`, t::close) } },
            "rate 1_04 renders 1_04 times as fast with the pitch kept" to { AvNodeGraphIosTest().let { t -> failed(t::`rate 1_04 renders 1_04 times as fast with the pitch kept`, t::close) } },
            "rate 1_04 with the pitch not kept is 1_04 times as high too" to { AvNodeGraphIosTest().let { t -> failed(t::`rate 1_04 with the pitch not kept is 1_04 times as high too`, t::close) } },
            "a start scheduled before a rate change still lands on the boundary sample" to { AvNodeGraphIosTest().let { t -> failed(t::`a start scheduled before a rate change still lands on the boundary sample`, t::close) } },
            "two songs at 1_04 back to back render no silent and no doubled frame" to { AvNodeGraphIosTest().let { t -> failed(t::`two songs at 1_04 back to back render no silent and no doubled frame`, t::close) } },
            "the completion handler runs on the main thread" to { AvNodeGraphIosTest().let { t -> failed(t::`the completion handler runs on the main thread`, t::close) } },
            "a stopped slot's segment never reaches done nor one the engine stopped" to { AvNodeGraphIosTest().let { t -> failed(t::`a stopped slot's segment never reaches done nor one the engine stopped`, t::close) } },
            "a file AVAudioFile cannot read is told as an error and the next song plays" to { AvNodeGraphIosTest().let { t -> failed(t::`a file AVAudioFile cannot read is told as an error and the next song plays`, t::close) } },
            "a read right after a stop and a play sees no render" to { AvNodeGraphIosTest().let { t -> failed(t::`a read right after a stop and a play sees no render`, t::close) } },
            "a song played after a long wait starts at once and whole" to { AvNodeGraphIosTest().let { t -> failed(t::`a song played after a long wait starts at once and whole`, t::close) } },
            "a song of another rate starts at once and whole after the engine stopped" to { AvNodeGraphIosTest().let { t -> failed(t::`a song of another rate starts at once and whole after the engine stopped`, t::close) } },
            "a seek starts on its own frame of the song" to { AvNodeGraphIosTest().let { t -> failed(t::`a seek starts on its own frame of the song`, t::close) } },
            "the path's delay counts what the speed unit reads ahead" to { AvNodeGraphIosTest().let { t -> failed(t::`the path's delay counts what the speed unit reads ahead`, t::close) } },
            "a slot's gain scales its song and one the node is connected anew for" to { AvNodeGraphIosTest().let { t -> failed(t::`a slot's gain scales its song and one the node is connected anew for`, t::close) } },
            "three songs of real length join on the exact sample" to { AvNodeGraphIosTest().let { t -> failed(t::`three songs of real length join on the exact sample`, t::close) } },
            "three songs of real length at 1_04 join with no silent and no doubled frame" to { AvNodeGraphIosTest().let { t -> failed(t::`three songs of real length at 1_04 join with no silent and no doubled frame`, t::close) } },
            "a play after the engine stopped starts at once whether its time goes on or begins again" to { AvNodeGraphIosTest().let { t -> failed(t::`a play after the engine stopped starts at once whether its time goes on or begins again`, t::close) } },
            "an engine stopped just before a segment's end never reaches done" to { AvNodeGraphIosTest().let { t -> failed(t::`an engine stopped just before a segment's end never reaches done`, t::close) } },
            "songs join whatever the frames of a render" to { AvNodeGraphIosTest().let { t -> failed(t::`songs join whatever the frames of a render`, t::close) } },
            "a seek near the end joins the next song and one inside the last buffer goes on to it" to { AvNodeGraphIosTest().let { t -> failed(t::`a seek near the end joins the next song and one inside the last buffer goes on to it`, t::close) } },
            "a slot's render goes on counting its song's frames after its segment's end" to { AvNodeGraphIosTest().let { t -> failed(t::`a slot's render goes on counting its song's frames after its segment's end`, t::close) } },
            "a slot stopped right after its song's last frame is heard to its end all the same" to { AvNodeGraphIosTest().let { t -> failed(t::`a slot stopped right after its song's last frame is heard to its end all the same`, t::close) } },
            "a song of another rate started right after a stop leaves the end of the one before whole" to { AvNodeGraphIosTest().let { t -> failed(t::`a song of another rate started right after a stop leaves the end of the one before whole`, t::close) } },
            "a song shorter than a render plays and the next one after it" to { AvNodeGraphIosTest().let { t -> failed(t::`a song shorter than a render plays and the next one after it`, t::close) } },
            "a slot's mixer tells its node's time whatever stops or starts" to { AvNodeGraphIosTest().let { t -> failed(t::`a slot's mixer tells its node's time whatever stops or starts`, t::close) } },
            "an engine that renders nothing plays nothing and the next play sounds" to { AvNodeGraphIosTest().let { t -> failed(t::`an engine that renders nothing plays nothing and the next play sounds`, t::close) } },
            "a next song whose song before never started waits and a pause then Play starts that one at its place" to { AvNodeGraphIosTest().let { t -> failed(t::`a next song whose song before never started waits and a pause then Play starts that one at its place`, t::close) } },
            "an engine that stops while its first render is waited for ends the wait and plays nothing" to { AvNodeGraphIosTest().let { t -> failed(t::`an engine that stops while its first render is waited for ends the wait and plays nothing`, t::close) } },
            "a clock that tells nothing and then the old time after a start tells no new time yet" to { AvNodeGraphIosTest().let { t -> failed(t::`a clock that tells nothing and then the old time after a start tells no new time yet`, t::close) } },
            "two clocks are as far apart as a read with no render inside it tells" to { AvNodeGraphIosTest().let { t -> failed(t::`two clocks are as far apart as a read with no render inside it tells`, t::close) } },
            "the queue's end parks at the first song but for a Camp's follower" to { PlayerGraphIosTest().let { t -> failed(t::`the queue's end parks at the first song but for a Camp's follower`, t::close) } },
            "Repeat all goes round to the first song and Repeat off ends the queue after it" to { PlayerGraphIosTest().let { t -> failed(t::`Repeat all goes round to the first song and Repeat off ends the queue after it`, t::close) } },
            "the player's own ticks schedule each next song ahead of its start" to { PlayerGraphIosTest().let { t -> failed(t::`the player's own ticks schedule each next song ahead of its start`, t::close) } },
            "a queue of one song stores its start once it ended and a new player plays it from there" to { PlayerGraphIosTest().let { t -> failed(t::`a queue of one song stores its start once it ended and a new player plays it from there`, t::close) } },
            "a queue none of whose dones comes was heard whole and parks at its start" to { PlayerGraphIosTest().let { t -> failed(t::`a queue none of whose dones comes was heard whole and parks at its start`, t::close) } },
            "a pause before the first tick stores its place too" to { PlayerGraphIosTest().let { t -> failed(t::`a pause before the first tick stores its place too`, t::close) } },
            "a new player goes on from the song and place the one before it paused at" to { PlayerGraphIosTest().let { t -> failed(t::`a new player goes on from the song and place the one before it paused at`, t::close) } },
        )
        val all = TimeSource.Monotonic.markNow()
        for (n in listOf(0, 9, 10, 11, 13)) {
            if (all.elapsedNow() > 85.minutes) { println("PROBE not run $n ${names[n]}"); continue }
            mutant = n
            TURNS = 3_000
            println("PROBE start $n ${names[n]}")
            val killed = mutableListOf<String>()
            val round = TimeSource.Monotonic.markNow()
            var sure = false
            var cut = 0
            val first = when (n) {
                9 -> listOf("a clock that tells nothing and then the old time after a start tells no new time yet" to { AvNodeGraphIosTest().let { t -> failed(t::`a clock that tells nothing and then the old time after a start tells no new time yet`, t::close) } }, "an engine that stops while its first render is waited for ends the wait and plays nothing" to { AvNodeGraphIosTest().let { t -> failed(t::`an engine that stops while its first render is waited for ends the wait and plays nothing`, t::close) } }, "a play after the engine stopped starts at once whether its time goes on or begins again" to { AvNodeGraphIosTest().let { t -> failed(t::`a play after the engine stopped starts at once whether its time goes on or begins again`, t::close) } }, "a read right after a stop and a play sees no render" to { AvNodeGraphIosTest().let { t -> failed(t::`a read right after a stop and a play sees no render`, t::close) } }, "a slot's mixer tells its node's time whatever stops or starts" to { AvNodeGraphIosTest().let { t -> failed(t::`a slot's mixer tells its node's time whatever stops or starts`, t::close) } }, "a song played after a long wait starts at once and whole" to { AvNodeGraphIosTest().let { t -> failed(t::`a song played after a long wait starts at once and whole`, t::close) } })
                10 -> listOf("a clock that tells nothing and then the old time after a start tells no new time yet" to { AvNodeGraphIosTest().let { t -> failed(t::`a clock that tells nothing and then the old time after a start tells no new time yet`, t::close) } }, "an engine that stops while its first render is waited for ends the wait and plays nothing" to { AvNodeGraphIosTest().let { t -> failed(t::`an engine that stops while its first render is waited for ends the wait and plays nothing`, t::close) } }, "a play after the engine stopped starts at once whether its time goes on or begins again" to { AvNodeGraphIosTest().let { t -> failed(t::`a play after the engine stopped starts at once whether its time goes on or begins again`, t::close) } }, "a read right after a stop and a play sees no render" to { AvNodeGraphIosTest().let { t -> failed(t::`a read right after a stop and a play sees no render`, t::close) } }, "a slot's mixer tells its node's time whatever stops or starts" to { AvNodeGraphIosTest().let { t -> failed(t::`a slot's mixer tells its node's time whatever stops or starts`, t::close) } }, "a song played after a long wait starts at once and whole" to { AvNodeGraphIosTest().let { t -> failed(t::`a song played after a long wait starts at once and whole`, t::close) } })
                11 -> listOf("a clock that tells nothing and then the old time after a start tells no new time yet" to { AvNodeGraphIosTest().let { t -> failed(t::`a clock that tells nothing and then the old time after a start tells no new time yet`, t::close) } }, "an engine that stops while its first render is waited for ends the wait and plays nothing" to { AvNodeGraphIosTest().let { t -> failed(t::`an engine that stops while its first render is waited for ends the wait and plays nothing`, t::close) } }, "a play after the engine stopped starts at once whether its time goes on or begins again" to { AvNodeGraphIosTest().let { t -> failed(t::`a play after the engine stopped starts at once whether its time goes on or begins again`, t::close) } }, "a read right after a stop and a play sees no render" to { AvNodeGraphIosTest().let { t -> failed(t::`a read right after a stop and a play sees no render`, t::close) } }, "a slot's mixer tells its node's time whatever stops or starts" to { AvNodeGraphIosTest().let { t -> failed(t::`a slot's mixer tells its node's time whatever stops or starts`, t::close) } }, "a song played after a long wait starts at once and whole" to { AvNodeGraphIosTest().let { t -> failed(t::`a song played after a long wait starts at once and whole`, t::close) } })
                13 -> listOf("a clock that tells nothing and then the old time after a start tells no new time yet" to { AvNodeGraphIosTest().let { t -> failed(t::`a clock that tells nothing and then the old time after a start tells no new time yet`, t::close) } }, "an engine that stops while its first render is waited for ends the wait and plays nothing" to { AvNodeGraphIosTest().let { t -> failed(t::`an engine that stops while its first render is waited for ends the wait and plays nothing`, t::close) } }, "a play after the engine stopped starts at once whether its time goes on or begins again" to { AvNodeGraphIosTest().let { t -> failed(t::`a play after the engine stopped starts at once whether its time goes on or begins again`, t::close) } }, "a read right after a stop and a play sees no render" to { AvNodeGraphIosTest().let { t -> failed(t::`a read right after a stop and a play sees no render`, t::close) } }, "a slot's mixer tells its node's time whatever stops or starts" to { AvNodeGraphIosTest().let { t -> failed(t::`a slot's mixer tells its node's time whatever stops or starts`, t::close) } }, "a song played after a long wait starts at once and whole" to { AvNodeGraphIosTest().let { t -> failed(t::`a song played after a long wait starts at once and whole`, t::close) } })
                else -> emptyList()
            }
            for ((name, run) in first) {
                if (sure) break
                run()?.let { killed += "$name [$it]"; sure = true }
            }
            val asked = first.map { it.first }.toSet()
            for ((name, run) in every) {
                if (name in asked) continue
                if (n != 0 && (sure || killed.size > 1)) break
                if (n != 0 && round.elapsedNow() > 900.seconds) { cut++; continue }
                run()?.let { killed += "$name [$it]" }
            }
            val verdict = when {
                killed.isNotEmpty() -> "killed by ${killed.size}${if (sure) ", its own test" else ""}: " + killed.joinToString(" | ")
                cut > 0 -> "UNKNOWN"
                else -> "ALIVE"
            }
            println("PROBE mutant $n ${names[n]} (${round.elapsedNow().inWholeSeconds} s, $cut not run): $verdict")
            if (n == 0 && true) {
                TURNS = 3_000
                probeHold = true
                var bad = 0
                var runs = 0
                val from = TimeSource.Monotonic.markNow()
                while (runs < 300 && from.elapsedNow() < 15.minutes) {
                    runs++
                    AvNodeGraphIosTest().let { t -> failed(t::`two songs at 1_04 back to back render no silent and no doubled frame`, t::close)?.let { why -> bad++; println("PROBE 1.04 round $runs: $why") } }
                }
                probeHold = false
                println("PROBE 1.04 failed $bad of $runs in ${from.elapsedNow()}, handlers run $handled of $scheduled")
            }
        }
        mutant = 35
        AvNodeGraphIosTest().let { t -> println("PROBE mutant $mutant ${names[mutant]}: ${failed(t::`the completion handler runs on the main thread`, t::close) ?: "ALIVE"}") }
        mutant = 0
        TURNS = 3_000
        println("PROBE done")
    }
}
