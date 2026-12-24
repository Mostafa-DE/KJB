package app.lyrify.player

import kotlin.test.Test
import kotlin.time.TimeSource

/** Probe: which of its tests each mutant fails, and what a reset of the speed units does. */
class MutantsIosTest {
    private fun failed(run: () -> Unit, close: () -> Unit): String? {
        val bad = try { run(); null } catch (e: Throwable) { "${e::class.simpleName} ${e.message?.take(300)}".replace("\n", " ") }
        try { close() } catch (e: Throwable) { println("PROBE close ${e.message}") }
        return bad
    }

    @Test
    fun `each mutant`() {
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
            "after the output's rate changed a song goes on whole with no new connections" to { AvNodeGraphIosTest().let { t -> failed(t::`after the output's rate changed a song goes on whole with no new connections`, t::close) } },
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
            "the place heard last is stored when the phone stops the engine and a Play goes on from there" to { PlayerGraphIosTest().let { t -> failed(t::`the place heard last is stored when the phone stops the engine and a Play goes on from there`, t::close) } },
            "a place not rendered from yet is stored when the phone stops the engine" to { PlayerGraphIosTest().let { t -> failed(t::`a place not rendered from yet is stored when the phone stops the engine`, t::close) } },
            "a pause rests the engine once its sound is out and a Play before that keeps it going" to { PlayerGraphIosTest().let { t -> failed(t::`a pause rests the engine once its sound is out and a Play before that keeps it going`, t::close) } },
            "a rebuilt player is paused at its place till a Play and a closed one leaves no engine running" to { PlayerGraphIosTest().let { t -> failed(t::`a rebuilt player is paused at its place till a Play and a closed one leaves no engine running`, t::close) } },
            "a pause before the first tick stores its place too" to { PlayerGraphIosTest().let { t -> failed(t::`a pause before the first tick stores its place too`, t::close) } },
            "a new player goes on from the song and place the one before it paused at" to { PlayerGraphIosTest().let { t -> failed(t::`a new player goes on from the song and place the one before it paused at`, t::close) } },
        )
        val rounds = listOf<Pair<String, List<Int>>>(
            "none" to listOf(31, 32, 45, 47),
            "a song ends 480 frames early" to listOf(31, 45, 47),
            "a slot is not stopped" to listOf(31, 45),
            "connected anew at the output rate at a start" to listOf(31),
            "a Play goes on from the start" to listOf(45),
            "never rests" to listOf(47),
            "rests at once" to listOf(47),
            "a stop resets the time pitch" to listOf(32),
            "look-ahead told 1000 short" to listOf(32),
            "RESET speed units at a start" to listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42, 43, 44, 45, 46, 47, 48, 49, 50),
            "RESET the whole chain at a start" to listOf(31, 45),
        )
        rounds.forEachIndexed { n, (name, tests) ->
            for (at in tests) {
                mutant = n
                val from = TimeSource.Monotonic.markNow()
                val why = every[at].second()
                println("PROBE result $n $name | ${every[at].first} | ${why ?: "passes"} (${from.elapsedNow().inWholeSeconds} s)")
            }
        }
        mutant = 0
        println("PROBE done")
    }
}
