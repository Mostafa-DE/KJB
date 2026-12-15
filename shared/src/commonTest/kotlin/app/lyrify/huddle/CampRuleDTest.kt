package app.lyrify.huddle

import app.lyrify.huddle.CampSim.Companion.bell
import app.lyrify.huddle.CampSim.Companion.camped
import app.lyrify.huddle.CampSim.Companion.lantern
import app.lyrify.huddle.CampSim.Companion.playing
import app.lyrify.huddle.CampSim.Companion.refs
import app.lyrify.huddle.CampSim.Companion.wait
import app.lyrify.library.SongRef
import app.lyrify.player.CampDriver
import app.lyrify.settings.CampSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Design.md 13, row A11 (A11b): the Camp simulation through a freeze (T-A11-21), a phone's hold back from a suspension
 * (T-A11-22), and Rule D at a host's cap (state table 2c, T-A11-17, the T-A9-2 cases), on the JVM and on the iOS simulator.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CampRuleDTest {
    @Test
    fun `a frozen phone's player stands on its own clock through the freeze`() = runTest {
        val sim = camped(iphones = setOf("kit"))
        val kit = sim.follows.getValue("kit")
        assertTrue(kit.playing)
        val at = kit.positionMs
        val before = sim.net.sent.size
        sim.net.freeze("kit")
        wait(60_000)
        assertEquals(at, kit.positionMs, "its player stood while its process was frozen")
        assertTrue(sim.net.sent.drop(before).none { it.from == "kit" }, "its turns in the freeze sent nothing")
    }

    @Test
    fun `a held phone's cap counts none of a freeze while it is frozen`() = runTest {
        val sim = camped(iphones = setOf("kit"))
        val kit = sim.drivers.getValue("kit")
        sim.follows.getValue("kit").pause()
        sim.stirred.getValue("kit").value++
        wait(2_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        kit.front(false)
        wait(8 * 60_000)
        assertTrue(kit.held)
        sim.net.freeze("kit")
        wait(10 * 60_000)
        assertTrue(kit.held, "8 minutes held, and none of the 10 frozen ones counted while frozen")
    }

    @Test
    fun `a phone back from a suspension starts its hold over once resumed and caps a full cap later`() = runTest {
        val sim = camped(iphones = setOf("kit"))
        val kit = sim.drivers.getValue("kit")
        sim.follows.getValue("kit").pause()
        sim.stirred.getValue("kit").value++
        wait(2_000)
        kit.front(false)
        wait(8 * 60_000)
        sim.net.freeze("kit")
        wait(10 * 60_000)
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        kit.resumed()
        wait(60_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        assertTrue(kit.held, "time suspended is not time held")
        wait(CampDriver.HOLD_CAP_MS - 2 * 60_000)
        assertTrue(kit.held)
        wait(2 * 60_000)
        assertFalse(kit.held, "the cap, a full one from the resume")
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
    }

    @Test
    fun `a phone back from a suspension whose first turn back comes before it is told it resumed starts its hold over all the same`() = runTest {
        val sim = camped(iphones = setOf("kit"))
        val kit = sim.drivers.getValue("kit")
        sim.follows.getValue("kit").pause()
        sim.stirred.getValue("kit").value++
        wait(2_000)
        kit.front(false)
        wait(8 * 60_000)
        sim.net.freeze("kit")
        wait(10 * 60_000)
        sim.net.thaw("kit", awakeMs = 0)
        wait(5_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase, "its turn saw the resume itself")
        assertTrue(kit.held)
        sim["kit"].camp.resumed()
        kit.resumed()
        wait(CampDriver.HOLD_CAP_MS - 2 * 60_000)
        assertTrue(kit.held)
        wait(3 * 60_000)
        assertFalse(kit.held, "the cap, a full one from the resume")
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
    }

    @Test
    fun `a phone told it resumed starts its hold over even from a suspension too short for its own check`() = runTest {
        val sim = camped(iphones = setOf("kit"))
        val kit = sim.drivers.getValue("kit")
        sim.follows.getValue("kit").pause()
        sim.stirred.getValue("kit").value++
        wait(2_000)
        kit.front(false)
        wait(14 * 60_000 + 58_000)
        sim.net.freeze("kit")
        wait(3_000)
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        kit.resumed()
        wait(10_000)
        assertTrue(kit.held, "its hold started over at the resume")
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
    }

    @Test
    fun `a host past its cap stays let go after a suspension it is back from`() = runTest {
        // A song of no known length plays on and kit listens: the cap hands the Camp to kit (Rule D).
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        val wren = sim.drivers.getValue("wren")
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        wren.front(false)
        wait(CampDriver.HOLD_CAP_MS + 60_000)
        assertFalse(wren.held)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        sim.net.freeze("wren")
        wait(20_000)
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wren.resumed()
        wait(60_000)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertFalse(wren.held, "only the front or a play holds again")
    }

    @Test
    fun `a host back from a suspension starts its hold over once resumed and caps a full cap later`() = runTest {
        val sim = camped(iphones = setOf("wren"))
        val wren = sim.drivers.getValue("wren")
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        wren.front(false)
        wait(14 * 60_000 + 50_000)
        assertTrue(wren.held)
        sim.net.freeze("wren")
        wait(20_000)
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wren.resumed()
        wait(60_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(wren.held, "time suspended is not time held")
        wait(CampDriver.HOLD_CAP_MS - 2 * 60_000)
        assertTrue(wren.held)
        wait(2 * 60_000)
        assertFalse(wren.held, "the cap, a full one from the resume")
    }

    @Test
    fun `T-A9-2 a host the cap leaves HOSTING is not held again till it is in front or plays`() = runTest {
        // A song of no known length plays on and kit listens: the cap leaves this Android host HOSTING (Rule D's hand-over is the iPhone's).
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        val wren = sim.drivers.getValue("wren")
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        wren.front(false)
        wait(CampDriver.HOLD_CAP_MS + 1_000)
        assertFalse(wren.held, "the cap")
        assertTrue(wren.holds)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        wren.front(false)
        wait(60_000)
        assertFalse(wren.held, "the latch")
        wren.front(true)
        wren.front(false)
        assertTrue(wren.held, "back from the front")
        wait(CampDriver.HOLD_CAP_MS + 1_000)
        assertFalse(wren.held)
        val player = sim.follows.getValue("wren")
        sim["wren"].camp.rejoin()
        runCurrent()
        // Paused in the very turn after the one that put it on: the latch is let go by the moves that played it.
        repeat(300) { if (!player.playing) wait(10) }
        assertTrue(player.playing)
        assertFalse(wren.holds, "back in its Camp, it plays")
        player.pause()
        sim.stirred.getValue("wren").value++
        runCurrent()
        assertTrue(wren.held, "a new hold once it played")
    }

    @Test
    fun `T-A9-2 a host's Camp is silent for everyone once its Timeline ran out though its states still say playing`() = runTest {
        val sim = camped()
        assertFalse(sim["wren"].camp.silentForAll(), "it plays")
        wait(6 * 60_000)
        assertTrue(sim["wren"].camp.ranOutAt())
        assertTrue(sim["wren"].view.state!!.playing, "a run-out Timeline's state says playing")
        assertTrue(sim["wren"].camp.silentForAll())
    }

    @Test
    fun `T-A9-2 a host's Camp is silent for everyone in a boundary wait for a song not read yet`() = runTest {
        // Its player gone (its service stopped) while it read the song after this one: that song waits unread.
        val sim = camped(now = playing.copy(next = emptyList()), songMs = mapOf(refs[1].path to 60 * 60_000L))
        sim["wren"].camp.attach(null)
        assertFalse(sim["wren"].camp.silentForAll(), "it plays")
        wait(4 * 60_000)
        assertFalse(sim["wren"].camp.ranOutAt(), "a song is still to come")
        assertTrue(sim["wren"].camp.silentForAll())
    }

    @Test
    fun `T-A9-2 a host's Camp is silent for everyone once it removed the song playing its last`() = runTest {
        val sim = camped()
        wait(3 * 60_000)
        assertEquals(bell, sim["wren"].view.state!!.song)
        assertFalse(sim["wren"].camp.silentForAll(), "its last song plays")
        assertTrue(sim["wren"].camp.remove(2, now = true))
        assertTrue(sim["wren"].camp.silentForAll())
    }

    @Test
    fun `T-A9-2 a host paused by itself on its last song is silent for everyone once that song is past its end`() = runTest {
        val sim = camped()
        wait(3 * 60_000)
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        assertEquals(StepOut.PAUSED, sim["wren"].view.away)
        assertFalse(sim["wren"].camp.silentForAll(), "its last song plays on for the Camp")
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.silentForAll())
    }

    @Test
    fun `T-A9-2 a host paused by itself mid-song with a song next is not silent for everyone`() = runTest {
        val sim = camped()
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(30_000)
        assertEquals(StepOut.PAUSED, sim["wren"].view.away)
        assertFalse(sim["wren"].camp.silentForAll())
    }

    @Test
    fun `T-A9-2 a host's Camp with a start waiting is not silent for everyone`() = runTest {
        val sim = camped()
        sim["wren"].camp.control(CampAction.NEXT)
        val state = sim["wren"].view.state!!
        assertEquals(bell, state.song)
        assertTrue(assertNotNull(state.startMs) > sim["wren"].camp.serverNow()!!, "its start still to come")
        assertFalse(sim["wren"].camp.silentForAll())
    }

    @Test
    fun `T-A9-2 a host's Camp on a song of unknown length is not silent for everyone however long it plays`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        wait(20 * 60_000)
        assertFalse(sim["wren"].camp.silentForAll())
    }

    @Test
    fun `T-A9-2 a host's members listening now are the newest HERE first and those with none yet last`() = runTest {
        val sim = camped(listOf("kit", "auk", "rook"), heres = setOf("kit", "auk"))
        wait(60_000)
        sim.net.freeze("auk")
        wait(40_000)
        assertEquals(listOf("f-kit", "f-auk", "f-rook"), sim["wren"].camp.listeningNow())
    }

    @Test
    fun `T-A9-2 a host's members listening now leave out one stepped out and one quiet`() = runTest {
        val sim = camped(listOf("kit", "auk", "rook"), heres = setOf("kit", "auk", "rook"))
        wait(60_000)
        assertEquals(setOf("f-kit", "f-auk", "f-rook"), sim["wren"].camp.listeningNow().toSet())
        sim.follows.getValue("kit").pause()
        sim.stirred.getValue("kit").value++
        sim.net.freeze("auk")
        wait(100_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        assertEquals(listOf("f-rook"), sim["wren"].camp.listeningNow())
    }

    @Test
    fun `T-A11-17 case 1 an iPhone host whose Timeline ran out ends its Camp at its cap as its iPhone member leaves at its own`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren", "kit"))
        wait(6 * 60_000)
        val wren = sim.drivers.getValue("wren")
        val kit = sim.drivers.getValue("kit")
        val invites = sim.net.signals(CampSignalType.INVITE).size
        // Its END is on its way to kit as kit's LEAVE is to it, and kit is suspended once it left.
        sim["wren"].link.slowTo["f-kit"] = 5_000
        wren.front(false)
        kit.front(false)
        assertTrue(wren.held)
        assertTrue(kit.held)
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        wait(4_000)
        sim.net.freeze("kit")
        wait(10_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        assertTrue(sim["kit"].link.mailbox.isNotEmpty(), "the end lies in its mailbox")
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        wait(60_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
        assertEquals(invites, sim.net.signals(CampSignalType.INVITE).size, "nobody took over")
    }

    @Test
    fun `T-A11-17 case 2 an iPhone host whose Timeline ran out ends its Camp at its cap for every phone a suspended iPhone member too`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren", "kit"))
        wait(6 * 60_000)
        val invites = sim.net.signals(CampSignalType.INVITE).size
        sim.net.freeze("kit")
        sim.drivers.getValue("wren").front(false)
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(sim.net.states("auk").last().playing, "its sends still say playing")
        wait(4_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        wait(60_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
        assertEquals(invites, sim.net.signals(CampSignalType.INVITE).size, "kit invited nobody once back")
    }

    @Test
    fun `T-A11-17 case 4 an iPhone host and its iPhone member both paused by themselves the host ends its Camp at its cap with nobody listening`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit"), iphones = setOf("wren", "kit"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        listOf("wren", "kit").forEach {
            sim.follows.getValue(it).pause()
            sim.stirred.getValue(it).value++
        }
        wait(2_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        sim.drivers.getValue("kit").front(false)
        wait(1_000)
        sim.drivers.getValue("wren").front(false)
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        assertFalse(sim["wren"].camp.silentForAll(), "its song plays on for the Camp")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        wait(4_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.LEAVE).map { it.from })
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
    }

    @Test
    fun `T-A11-17 case 7 an iPhone host paused by itself on its last song ends its Camp at its cap once that song is past its end`() = runTest {
        val sim = camped(listOf("kit"), iphones = setOf("wren"))
        wait(3 * 60_000)
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        sim.drivers.getValue("wren").front(false)
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        assertEquals(listOf("f-kit"), sim["wren"].camp.listeningNow())
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        wait(4_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
    }

    @Test
    fun `T-A11-17 case 9 an iPhone host in a boundary wait as long as its cap ends its Camp then and its suspended iPhone member posts nothing once back`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren", "kit"), now = playing.copy(next = emptyList()), songMs = mapOf(refs[1].path to 60 * 60_000L))
        sim["wren"].camp.attach(null)
        wait(3 * 60_000)
        sim.net.freeze("kit")
        sim.drivers.getValue("wren").front(false)
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        assertFalse(sim["wren"].camp.ranOutAt(), "a song is still to come")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        wait(4_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        val sent = sim.net.sent.size
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        wait(60_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "kit" }, "nothing from kit once back")
    }

    /**
     * Wren, an iPhone, hosts a song of no known length (never silent for everyone) to [members], pauses by itself and is
     * held in the background from now: its cap comes [CampDriver.HOLD_CAP_MS] on, within a second.
     */
    private suspend fun TestScope.held(members: List<String>, iphones: Set<String> = emptySet(), heres: Set<String> = emptySet(), lengthsOn: Map<String, Map<SongRef, Long>> = emptyMap(), idle: List<String> = emptyList()): CampSim {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(members, iphones + "wren", lengthsOn, playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])), heres, idle = idle)
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        sim.drivers.getValue("wren").front(false)
        return sim
    }

    /** Waits, a half second at a time, till Wren's hand-over is under way. */
    private fun TestScope.handing(sim: CampSim) {
        repeat(60) { if (!sim["wren"].view.handing) wait(500) }
        assertTrue(sim["wren"].view.handing, "a hand-over under way")
    }

    /** The highest seq of the states [name] sent. */
    private fun CampSim.seq(name: String): Long = net.sent.filter { it.from == name }.mapNotNull { it.message as? Message.CampState }.maxOf { it.seq }

    /** An INVITE to [campId] with [seq], as from [from] to Wren. */
    private suspend fun CampSim.invite(from: String, campId: String, seq: Long) =
        this["wren"].camp.received(this["wren"].state.friends.first { it.id == "f-$from" }, Message.CampSignal("m-$from", 0, campId, CampSignalType.INVITE, song = lantern, startedAt = 1, seq = seq))

    @Test
    fun `T-A9-2 a host at its cap hands its Camp by name to the member listening now and lets go on its answer above its last seq`() = runTest {
        val sim = held(listOf("kit", "auk"), heres = setOf("auk"))
        wait(CampDriver.HOLD_CAP_MS - 1_000)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
        wait(3_000)
        assertEquals(listOf("auk"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to }, "auk, whose HERE is the newest")
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        val answer = sim.net.signals(CampSignalType.INVITE, to = "wren").single().message as Message.CampSignal
        assertTrue(assertNotNull(answer.seq) > sim.seq("wren"), "above its last state's seq")
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals("f-auk", sim["wren"].view.invites.single().hostId)
        assertFalse(sim["wren"].view.handing)
        wait(10_000)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        assertEquals("f-auk", sim["kit"].view.hostId)
    }

    @Test
    fun `T-A9-2 a host whose hand-over gets no answer ends its Camp ACK_WAIT_MS on by a state at S plus 1000 after exactly one HAND_OVER`() = runTest {
        val sim = held(listOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        // Kit, listed first, is frozen: the HAND_OVER waits in its mailbox.
        sim.net.freeze("kit")
        wait(5_000)
        handing(sim)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        val s = sim.seq("wren")
        wait(Camp.ACK_WAIT_MS - 1_500)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "still waiting")
        assertEquals(s, sim.seq("wren"), "no state while it waits")
        wait(2_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        val ended = sim.net.states("auk").last()
        assertTrue(ended.ended)
        assertEquals(s + 1_000, ended.seq)
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size)
        assertTrue(sim.net.signals(CampSignalType.END).isEmpty(), "its members have the ended state, no END")
        assertFalse(sim["wren"].view.handing)
    }

    @Test
    fun `T-A9-2 a host whose target's own LEAVE lands in the wait ends its Camp by a state at S plus 1000 in that turn`() = runTest {
        val sim = held(listOf("kit", "auk"))
        wait(60_000)
        // The HAND_OVER reaches kit only after it left.
        sim["wren"].link.slowTo["f-kit"] = 3_000
        launch { sim["wren"].camp.handOver("f-kit") }
        runCurrent()
        assertTrue(sim["wren"].view.handing)
        val s = sim.seq("wren")
        assertTrue(sim["kit"].camp.leave())
        wait(1_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase, "in that turn, not ACK_WAIT_MS on")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        assertEquals(s + 1_000, sim.net.states("auk").last().seq)
        wait(10_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size)
    }

    @Test
    fun `T-A11-17 case 11 an Android member's own Leave in the wait ends nothing and stays listed on the new host`() = runTest {
        val sim = held(listOf("kit", "auk", "rook"))
        wait(60_000)
        sim["wren"].link.slowTo["f-kit"] = 3_000
        launch { sim["wren"].camp.handOver("f-kit") }
        runCurrent()
        assertTrue(sim["auk"].camp.leave())
        wait(1_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "still waiting for kit")
        assertTrue(sim["wren"].view.handing)
        wait(3_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["rook"].view.phase)
        assertEquals("f-kit", sim["rook"].view.hostId)
        assertEquals(CampPhase.LEFT, sim["auk"].view.phase)
        wait(30_000)
        assertTrue(assertNotNull(sim["kit"].view.state).members.any { it.self == "s-auk" }, "Android's residue after every take-over (Q15)")
    }

    @Test
    fun `T-A11-17 case 3 a host paused by itself hands its Camp at its cap to the Android member listening and its stepped-out iPhone member leaves at its own later`() = runTest {
        val sim = held(listOf("kit", "auk"), iphones = setOf("kit"))
        sim.follows.getValue("kit").pause()
        sim.stirred.getValue("kit").value++
        wait(2_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        sim.drivers.getValue("kit").front(false)
        wait(CampDriver.HOLD_CAP_MS)
        assertEquals(listOf("auk"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to }, "by name, the one listening")
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals("f-auk", sim["wren"].view.invites.single().hostId, "the new host's invite, its answer")
        wait(5_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        wait(Camp.HAND_OVER_MS)
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        assertTrue(sim.follows.getValue("auk").playing, "the Camp's song plays on")
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size)
    }

    @Test
    fun `T-A11-17 case 3 a host paused by itself whose stepped-out iPhone member left at its cap first hands its Camp to the Android member listening`() = runTest {
        val sim = held(listOf("kit", "auk"), iphones = setOf("kit"))
        sim.follows.getValue("kit").pause()
        sim.stirred.getValue("kit").value++
        wait(2_000)
        sim.drivers.getValue("kit").front(false)
        wait(30_000)
        // Wren back in front a moment and locked again: its hold starts over, so kit's cap comes first.
        sim.drivers.getValue("wren").front(true)
        sim.drivers.getValue("wren").front(false)
        wait(CampDriver.HOLD_CAP_MS - 28_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
        wait(30_000)
        assertEquals(listOf("auk"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals("f-auk", sim["wren"].view.invites.single().hostId)
        wait(Camp.HAND_OVER_MS)
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        assertTrue(sim.follows.getValue("auk").playing)
    }

    @Test
    fun `T-A11-17 case 5 a hand-over to a member who left a moment before goes to the next member listening now`() = runTest {
        val sim = held(listOf("kit", "auk"))
        wait(60_000)
        assertTrue(sim["kit"].camp.leave())
        runCurrent()
        val handOver = launch { assertTrue(sim["wren"].camp.handOver("f-kit")) }
        wait(1_000)
        assertEquals(listOf("auk"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertTrue(handOver.isCompleted, "it returns once its exit is done")
    }

    @Test
    fun `T-A11-17 case 5 a hand-over whose only member left a moment before ends the Camp`() = runTest {
        val sim = held(listOf("kit"))
        wait(60_000)
        assertTrue(sim["kit"].camp.leave())
        runCurrent()
        launch { sim["wren"].camp.handOver("f-kit") }
        wait(1_000)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
    }

    @Test
    fun `T-A11-17 case 6 an END arriving as an iPhone member leaves at its cap changes nothing and its jobs run once`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("kit"))
        sim.follows.getValue("kit").pause()
        sim.stirred.getValue("kit").value++
        wait(2_000)
        sim.drivers.getValue("kit").front(false)
        sim["kit"].link.slowTo["f-wren"] = 3_000
        wait(CampDriver.HOLD_CAP_MS + 1_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        // Wren's End crosses kit's LEAVE.
        sim["wren"].camp.end()
        wait(10_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        assertEquals(1, sim.net.signals(CampSignalType.LEAVE).count { it.from == "kit" })
        assertEquals(1, sim.follows.getValue("kit").ends.size, "its loop let its player go once")
    }

    @Test
    fun `T-A11-17 case 8 the cap hands to the Android member with the newest HERE over the iPhone member held in a call and it hosts at HAND_OVER_MS and GONE_MS`() = runTest {
        val sim = held(listOf("kit", "auk"), iphones = setOf("kit"), heres = setOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 40_000)
        // Kit is held past E19 of a call: no HERE from it in its last 40 s and more.
        sim.net.freeze("kit")
        wait(42_000)
        assertEquals(listOf("auk"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertTrue(assertNotNull((sim.net.signals(CampSignalType.INVITE, to = "wren").single().message as Message.CampSignal).seq) > sim.seq("wren"))
        wait(Camp.HAND_OVER_MS)
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        assertTrue(sim.follows.getValue("auk").playing)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        wait(Camp.GONE_MS - Camp.HAND_OVER_MS)
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        assertTrue(sim.follows.getValue("auk").playing)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
    }

    @Test
    fun `T-A11-17 case 8 a target suspended right after its newest HERE gets no answer in and is ended back 10 minutes later by the state at S plus 1000 before the held HAND_OVER`() = runTest {
        val sim = held(listOf("kit", "auk"), iphones = setOf("kit"), heres = setOf("kit"))
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        sim.net.freeze("kit")
        wait(5_000)
        handing(sim)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        val s = sim.seq("wren")
        wait(Camp.ACK_WAIT_MS + 1_000)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase, "by the ended state, long before GONE_MS")
        assertEquals(s + 1_000, sim.net.states("auk").last().seq)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        wait(10 * 60_000)
        val sent = sim.net.sent.size
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        wait(60_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "kit" }, "no INVITE, no state: it never hosts")
    }

    @Test
    fun `T-A11-17 case 10 a late answer finds the old host ended by its state at S plus 1000 which ended the taker through back and every member`() = runTest {
        val sim = held(listOf("kit", "auk"))
        val campId = sim["wren"].view.campId!!
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        // Kit takes over at once, its INVITE late.
        sim["kit"].link.slowTo["f-wren"] = 20_000
        wait(5_000)
        handing(sim)
        val s = sim.seq("wren")
        wait(1_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals("f-kit", sim["auk"].view.hostId)
        wait(Camp.ACK_WAIT_MS)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase, "through back")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        assertEquals(s + 1_000, sim.net.states("kit").last().seq)
        wait(20_000)
        assertEquals(1, sim.net.signals(CampSignalType.INVITE, to = "wren").size, "the late INVITE came")
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim["wren"].view.invites.none { it.campId == campId }, "dropped: no card")
        assertTrue(listOf("wren", "kit", "auk").none { sim[it].view.phase == CampPhase.HOSTING })
    }

    @Test
    fun `T-A11-17 case 10 an INVITE above S that lands while the ended state goes out is set aside and dropped and every member gets that state`() = runTest {
        val sim = held(listOf("kit", "auk"))
        val campId = sim["wren"].view.campId!!
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        // Kit's INVITE comes a second after the decision to end, while the ended state's post to auk takes 3 s.
        sim["kit"].link.slowTo["f-wren"] = Camp.ACK_WAIT_MS + 1_000
        sim["wren"].link.slowTo["f-auk"] = 3_000
        wait(5_000)
        handing(sim)
        val s = sim.seq("wren")
        wait(Camp.ACK_WAIT_MS + 5_000)
        assertEquals(1, sim.net.signals(CampSignalType.INVITE, to = "wren").size)
        assertEquals(s + 1_000, sim.net.states("auk").last().seq, "no post cut")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim["wren"].view.invites.none { it.campId == campId })
    }

    @Test
    fun `T-A11-17 case 10 a taker tapping Next 100 times in the wait stays below S plus 1000 and that state ends it and every member`() = runTest {
        val sim = held(listOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        sim["kit"].link.slowTo["f-wren"] = 30_000
        wait(5_000)
        handing(sim)
        val s = sim.seq("wren")
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        // Each tap done before the next, with no change pending, and a reaction each second.
        repeat(100) { n ->
            sim["kit"].camp.control(CampAction.NEXT)
            if (n % 20 == 0) sim["kit"].camp.react(Messages.CAMP_REACTIONS.first())
            wait(50)
        }
        val taker = sim.seq("kit")
        assertTrue(taker > s + 201, "past S + 201: $taker")
        assertTrue(taker < s + 1_000)
        wait(Camp.ACK_WAIT_MS)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
    }

    @Test
    fun `T-A11-17 case 11 the cap hitting both iPhones whose member is the target and leaves in the wait ends the Camp by state with no second HAND_OVER`() = runTest {
        // Kit's own file ran out: it holds listening, first in join order (no HERE, which would tell its file's length). Its
        // cap comes a moment before wren's, its LEAVE in the wait.
        val sim = held(listOf("kit", "auk", "rook"), iphones = setOf("kit"), lengthsOn = mapOf("kit" to mapOf(refs[0] to 1_000L)))
        sim["kit"].link.slowTo["f-wren"] = 2_000
        sim.drivers.getValue("kit").front(false)
        wait(1_000)
        sim.drivers.getValue("wren").front(true)
        sim.drivers.getValue("wren").front(false)
        wait(CampDriver.HOLD_CAP_MS + 5_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase, "on kit's LEAVE, not ACK_WAIT_MS on")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        assertEquals(CampPhase.ENDED, sim["rook"].view.phase)
        assertTrue(sim.net.states("auk").last().ended)
        wait(Camp.ACK_WAIT_MS)
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size)
    }

    @Test
    fun `T-A11-17 case 11 an iPhone member that left at its cap in the wait is listed by the new host till its state gets one LEAVE back and a rejoin is not answered away`() = runTest {
        val sim = held(listOf("kit", "auk", "rook"), iphones = setOf("kit"), heres = setOf("auk"), lengthsOn = mapOf("kit" to mapOf(refs[0] to 1_000L)))
        val campId = sim["wren"].view.campId!!
        // Auk is the target and its HAND_OVER comes 3 s on; kit's LEAVE lands in the wait.
        sim["wren"].link.slowTo["f-auk"] = 3_000
        sim["kit"].link.slowTo["f-wren"] = 2_000
        sim.drivers.getValue("kit").front(false)
        wait(1_000)
        sim.drivers.getValue("wren").front(true)
        sim.drivers.getValue("wren").front(false)
        wait(CampDriver.HOLD_CAP_MS + 1_500)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        wait(5_000)
        assertEquals(listOf("auk"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        assertEquals("f-auk", sim["rook"].view.hostId)
        // Auk's first state still lists kit: kit, running, answers it once.
        sim["kit"].link.slowTo.clear()
        wait(20_000)
        assertEquals(1, sim.net.signals(CampSignalType.LEAVE, to = "auk").count { it.from == "kit" })
        assertTrue(sim.net.states("rook").last().members.none { it.self == "s-kit" }, "auk no longer lists kit")
        // Back in from auk's invite, its states are not answered away.
        assertTrue(sim["auk"].camp.invite("f-kit"))
        runCurrent()
        assertTrue(sim["kit"].camp.join(campId))
        wait(30_000)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        assertEquals(1, sim.net.signals(CampSignalType.LEAVE, to = "auk").count { it.from == "kit" })
        // Its cap a second time, its LEAVE slow: auk's state listing it meanwhile is answered again.
        sim["kit"].link.slowTo["f-auk"] = 20_000
        sim.drivers.getValue("kit").front(false)
        wait(CampDriver.HOLD_CAP_MS + 1_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        wait(40_000)
        assertEquals(3, sim.net.signals(CampSignalType.LEAVE, to = "auk").count { it.from == "kit" }, "its own and one answer again")
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
    }

    @Test
    fun `T-A11-17 case 12 a host frozen in the wait takes the target's INVITE above S from the gate's sync once resumed and posts nothing`() = runTest {
        val sim = held(listOf("kit", "auk"))
        sim["kit"].link.slowTo["f-wren"] = 2_000
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        handing(sim)
        wait(1_000)
        sim.net.freeze("wren")
        wait(70_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        val sent = sim.net.sent.size
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(5_000)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals("f-kit", sim["wren"].view.invites.single().hostId)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" })
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertFalse(sim["wren"].view.handing)
    }

    @Test
    fun `T-A11-17 case 12 a host frozen in the wait with no answer ends here alone once its tick sees the freeze posts nothing and keeps no ended id`() = runTest {
        val sim = held(listOf("kit", "auk"))
        val campId = sim["wren"].view.campId!!
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        sim.net.freeze("kit")
        wait(5_000)
        handing(sim)
        wait(1_000)
        sim.net.freeze("wren")
        wait(70_000)
        val sent = sim.net.sent.size
        // Not told it resumed: its own tick and timer see the freeze.
        sim.net.thaw("wren", awakeMs = 0)
        wait(5_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertFalse(sim["wren"].view.handing)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" }, "nothing posted after a freeze")
        sim.invite("auk", campId, seq = 5_000)
        assertTrue(sim["wren"].view.invites.any { it.campId == campId }, "no ended id: an INVITE of it is a card")
    }

    @Test
    fun `T-A11-17 case 12 a host frozen 6 s from 1 s into its wait waits ACK_WAIT_MS on its boot clock and takes the INVITE at 7 s`() = runTest {
        val sim = held(listOf("kit", "auk"))
        sim["kit"].link.slowTo["f-wren"] = 7_000
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        handing(sim)
        val at = (sim.net.signals(CampSignalType.HAND_OVER).single().message.at) - SERVER_START_MS
        wait(at + 1_000 - currentTime)
        val s = sim.seq("wren")
        sim.net.freeze("wren")
        wait(5_900)
        sim.net.thaw("wren")
        wait(3_000)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals(s, sim.seq("wren"), "no ended state")
    }

    @Test
    fun `T-A11-17 case 12 an INVITE at S that comes before any tick after a freeze is set aside and the freeze exit leaves its card and posts nothing`() = runTest {
        val sim = held(listOf("kit", "auk"))
        val campId = sim["wren"].view.campId!!
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        sim.net.freeze("kit")
        wait(5_000)
        handing(sim)
        val s = sim.seq("wren")
        wait(1_000)
        // Too short a freeze for its gate to hold its sends: only the exit's own check keeps the ended state in.
        sim.net.freeze("wren")
        wait(10_000)
        val sent = sim.net.sent.size
        sim.net.thaw("wren", awakeMs = 0)
        // Auk took over at S on its own: its INVITE is the first thing wren runs.
        sim.invite("auk", campId, seq = s)
        wait(5_000)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" }, "nothing posted")
        assertEquals("f-auk", sim["wren"].view.invites.single { it.campId == campId }.hostId, "the card of the phone that hosts on")
        assertFalse(sim["wren"].view.handing)
        assertTrue(sim["wren"].view.phase != CampPhase.HOSTING)
    }

    @Test
    fun `T-A11-17 case 12 a host frozen in the wait whose gate's sync answers 2 s after its timer ends here on that answer`() = runTest {
        val sim = held(listOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        sim.net.freeze("kit")
        wait(5_000)
        handing(sim)
        wait(1_000)
        sim.net.freeze("wren")
        wait(70_000)
        sim["wren"].link.syncMs = 2_000
        val sent = sim.net.sent.size
        sim.net.thaw("wren", awakeMs = 0)
        wait(1_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "no answer yet")
        wait(2_500)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        wait(3_000)
        assertFalse(sim["wren"].view.handing)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" })
    }

    @Test
    fun `T-A11-17 case 12 a host thawed in the wait whose sync never answers ends here at once on End with nothing posted and Hand the Camp to still off`() = runTest {
        val sim = held(listOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        sim.net.freeze("kit")
        wait(5_000)
        handing(sim)
        wait(1_000)
        sim.net.freeze("wren")
        wait(70_000)
        repeat(200) { sim["wren"].link.syncAnswers += false }
        val sent = sim.net.sent.size
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(5_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertFalse(sim["wren"].camp.leave(handTo = "f-auk"), "Hand the Camp to stays off")
        sim["wren"].camp.end()
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertFalse(sim["wren"].view.handing)
        wait(5_000)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" })
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size)
    }

    @Test
    fun `T-A11-17 case 12 a host thawed in the wait whose sync never answers ends here at once on Leave with nothing posted`() = runTest {
        val sim = held(listOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        sim.net.freeze("kit")
        wait(5_000)
        handing(sim)
        wait(1_000)
        sim.net.freeze("wren")
        wait(70_000)
        repeat(200) { sim["wren"].link.syncAnswers += false }
        val sent = sim.net.sent.size
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(5_000)
        assertTrue(sim["wren"].camp.leave())
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        wait(5_000)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" })
    }

    @Test
    fun `T-A11-17 case 12 a host thawed in the wait whose sync never answers ends here once its last send is GONE_MS old`() = runTest {
        val sim = held(listOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        sim.net.freeze("kit")
        wait(5_000)
        handing(sim)
        val at = (sim.net.signals(CampSignalType.HAND_OVER).single().message.at) - SERVER_START_MS
        wait(1_000)
        sim.net.freeze("wren")
        wait(70_000)
        repeat(200) { sim["wren"].link.syncAnswers += false }
        val sent = sim.net.sent.size
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(Camp.WAITING_MS + 1_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "still waiting at resumed() plus WAITING_MS")
        assertTrue(sim["wren"].view.handing)
        wait(at + Camp.GONE_MS + 2_000 - currentTime)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertFalse(sim["wren"].view.handing)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" })
    }

    @Test
    fun `T-A11-17 case 12 a host frozen in the wait whose target took over and lost its INVITE posts nothing and leaves it hosting`() = runTest {
        val sim = held(listOf("kit", "auk"))
        val campId = sim["wren"].view.campId!!
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        // Kit's INVITE to wren never gets there.
        sim["kit"].link.nullAnswers["f-wren"] = 1
        wait(5_000)
        handing(sim)
        sim.net.freeze("wren")
        wait(2 * 60_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        val sent = sim.net.sent.size
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(10_000)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" })
        assertTrue(sim["wren"].view.phase != CampPhase.HOSTING)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals("f-kit", sim["auk"].view.hostId)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        assertTrue(sim["kit"].camp.invite("f-wren"))
        runCurrent()
        assertEquals("f-kit", sim["wren"].view.invites.single { it.campId == campId }.hostId, "its late invite is a card")
    }

    @Test
    fun `T-A11-17 case 13 a target four states behind answers below S and the host ends its Camp by state at once without letting go`() = runTest {
        val sim = held(listOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 61_000)
        // No state reaches kit for 61 s, and no seq gap: its answer comes from its own base.
        sim["kit"].link.online = false
        sim["wren"].link.slowTo["f-kit"] = 2_000
        wait(60_000)
        repeat(40) { if (!sim["wren"].view.handing) wait(100) }
        assertTrue(sim["wren"].view.handing)
        sim["kit"].link.online = true
        val s = sim.seq("wren")
        wait(Camp.ACK_WAIT_MS - 3_000)
        val answer = sim.net.signals(CampSignalType.INVITE, to = "wren").single().message as Message.CampSignal
        assertTrue(assertNotNull(answer.seq) <= s, "below S: ${answer.seq} and $s")
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase, "ended at once, never INVITED")
        assertEquals(s + 1_000, sim.net.states("auk").last().seq)
        assertTrue(sim.net.states("auk").none { it.seq in (s + 1)..(s + 999) }, "no state while it waited")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase, "through back")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
    }

    @Test
    fun `T-A11-17 case 14 a host back in front in the wait refuses End Leave Hand the Camp to and its rules and the wait runs to its end`() = runTest {
        val sim = held(listOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        sim.net.freeze("kit")
        wait(5_000)
        handing(sim)
        sim.drivers.getValue("wren").front(true)
        val sent = sim.net.sent.size
        sim["wren"].camp.end()
        assertFalse(sim["wren"].camp.leave())
        assertFalse(sim["wren"].camp.leave(handTo = "f-auk"))
        assertFalse(sim["wren"].camp.changeRules(CampSettings(membersAdd = true)))
        runCurrent()
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(sim["wren"].view.handing, "S-19 shows")
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" }, "nothing posted")
        wait(Camp.ACK_WAIT_MS)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase, "the timer fired all the same")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        assertFalse(sim["wren"].view.handing)
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size)
        assertTrue(sim.net.signals(CampSignalType.END).isEmpty())
    }

    @Test
    fun `T-A11-17 case 15 an iPhone host's Rule D in a call's background task hands its Camp to its Android member which hosts when the wait ends`() = runTest {
        val sim = camped(listOf("kit"), iphones = setOf("wren"), heres = setOf("kit"))
        wait(60_000)
        val camp = sim["wren"].camp
        launch { camp.handOver(camp.listeningNow().first()) }
        wait(Camp.ACK_WAIT_MS)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.END).isEmpty())
        assertFalse(sim.net.states("kit").last().ended, "never an end")
    }

    @Test
    fun `T-A11-17 case 16 an Android target that reads the HAND_OVER late takes over at S plus 101 and is ended by S plus 1000 and its INVITE leaves no card`() = runTest {
        val sim = held(listOf("kit", "auk"))
        val campId = sim["wren"].view.campId!!
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        // Kit's network drops: what comes waits for its next sync.
        sim.net.freeze("kit")
        wait(5_000)
        handing(sim)
        val s = sim.seq("wren")
        wait(20_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        sim["kit"].link.slowTo["f-wren"] = 30_000
        sim.net.thaw("kit")
        launch { sim["kit"].link.sync() }
        wait(1_000)
        assertEquals(s + 101, sim.seq("kit"), "it took over")
        // Wren starts another Camp before kit's INVITE comes.
        assertTrue(sim["wren"].camp.start(listOf("f-auk"), CampSettings()))
        wait(31_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase, "through back")
        assertEquals(1, sim.net.signals(CampSignalType.INVITE, to = "wren").count { it.from == "kit" })
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(sim["wren"].view.invites.none { it.campId == campId }, "dropped: no card")
        sim["kit"].player.now = playing
        assertTrue(sim["kit"].camp.start(listOf("f-wren"), CampSettings()))
        runCurrent()
        assertTrue(sim["wren"].view.invites.any { it.campId == sim["kit"].view.campId }, "another Camp's invite is a card")
    }

    @Test
    fun `T-A11-17 case 17 a member who joined just before the cap is in the target's list as the HAND_OVER waits for a member set unchanged HEARTBEAT_MS`() = runTest {
        val sim = held(listOf("kit"), idle = listOf("rook"))
        val campId = sim["wren"].view.campId!!
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        assertTrue(sim["wren"].camp.invite("f-rook"))
        runCurrent()
        // The state that lists rook reaches kit only on its third resend, 3.5 s on.
        sim["wren"].link.failStates["f-kit"] = 3
        assertTrue(sim["rook"].camp.join(campId))
        wait(5_000)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty(), "step 0: its member set changed a moment ago")
        wait(12_000)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertTrue(assertNotNull(sim["kit"].view.state).members.any { it.self == "s-rook" }, "rook in the target's list")
        wait(5_000)
        assertEquals(CampPhase.LISTENING, sim["rook"].view.phase)
        assertEquals("f-kit", sim["rook"].view.hostId)
    }

    @Test
    fun `T-A11-17 case 17 joins every 5 s from the cap put the HAND_OVER HEARTBEAT_MS after the cap and no later`() = runTest {
        val sim = held(listOf("kit"), idle = listOf("auk", "rook"))
        val campId = sim["wren"].view.campId!!
        wait(CampDriver.HOLD_CAP_MS - 1_000)
        listOf("auk", "rook").forEach { friend ->
            assertTrue(sim["wren"].camp.invite("f-$friend"))
            runCurrent()
            assertTrue(sim[friend].camp.join(campId))
            wait(5_000)
        }
        wait(5_000)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty(), "14 s from the cap")
        wait(3_000)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to }, "at most HEARTBEAT_MS from the cap")
    }

    @Test
    fun `T-A11-17 case 17 E12 during step 0 stops Rule D and starts the cap over`() = runTest {
        val sim = held(listOf("kit"), idle = listOf("rook"))
        val campId = sim["wren"].view.campId!!
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        assertTrue(sim["wren"].camp.invite("f-rook"))
        runCurrent()
        assertTrue(sim["rook"].camp.join(campId))
        wait(7_000)
        val wren = sim.drivers.getValue("wren")
        wren.front(true)
        wait(30_000)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty(), "no HAND_OVER")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        wren.front(false)
        assertTrue(wren.held, "a hold of its own again")
        wait(CampDriver.HOLD_CAP_MS - 1_000)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty(), "a whole cap from the lock")
        wait(3_000)
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size)
    }

    @Test
    fun `T-A11-17 case 17 a Camp nobody listens to any more during step 0 is ended`() = runTest {
        val sim = held(listOf("kit"), idle = listOf("rook"))
        val campId = sim["wren"].view.campId!!
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        assertTrue(sim["wren"].camp.invite("f-rook"))
        runCurrent()
        assertTrue(sim["rook"].camp.join(campId))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(sim["kit"].camp.leave())
        assertTrue(sim["rook"].camp.leave())
        runCurrent()
        assertTrue(sim["wren"].camp.listeningNow().isEmpty())
        wait(3_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
    }

    @Test
    fun `T-A11-17 case 18 an iPhone member held in a call and swiped away stays listed LISTENING on the new host at HAND_OVER_MS and GONE_MS`() = runTest {
        val sim = held(listOf("kit", "auk", "rook"), iphones = setOf("kit"), heres = setOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 40_000)
        sim.net.freeze("kit")
        wait(42_000)
        assertEquals(listOf("auk"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        wait(Camp.HAND_OVER_MS)
        assertEquals(CampMemberState.LISTENING, assertNotNull(sim["auk"].view.state).members.single { it.self == "s-kit" }.state, "Android's own residue (Q15)")
        assertEquals("f-auk", sim["rook"].view.hostId)
        wait(Camp.GONE_MS - Camp.HAND_OVER_MS)
        assertEquals(CampMemberState.LISTENING, assertNotNull(sim["auk"].view.state).members.single { it.self == "s-kit" }.state)
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
    }
}
