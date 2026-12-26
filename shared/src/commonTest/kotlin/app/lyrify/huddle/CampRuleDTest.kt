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
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Design.md 13, row A11 (A11b): the Camp simulation through a freeze (T-A11-21), a phone's hold back from a suspension
 * (T-A11-22), and Rule D at a host's cap (state table 2c, T-A11-17, the T-A9-2 cases), on the JVM and on the iOS simulator.
 * T-A11-18 walks state table 2c, one case a cell, over each run's ticks.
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
    fun `T-A9-2 a host's Camp paused for everyone on its own queue is silent for everyone though its state still has a place`() = runTest {
        val sim = camped()
        val wren = sim["wren"].camp
        // No host is on its own queue on a Timeline (18.14), so none pauses for everyone there.
        wren.putView(wren.view.value.copy(ownQueue = true))
        assertFalse(wren.silentForAll(), "it plays")
        wren.pauseForEveryone()
        assertNotNull(campPlace(wren.view.value.state!!, wren.serverNow()!!))
        assertTrue(wren.silentForAll())
    }

    @Test
    fun `T-A9-2 a host that does not know the server's time is not silent for everyone`() = runTest {
        val sim = camped()
        val rook = Net(this, listOf("rook"))["rook"].camp
        rook.putView(sim["wren"].view)
        assertNull(rook.serverNow(), "no clock sample")
        assertFalse(rook.silentForAll())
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
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, and only then ends.
        wait(10_000 + 2 * Camp.HEARTBEAT_MS)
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
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, and only then ends.
        wait(4_000 + 2 * Camp.HEARTBEAT_MS)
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
    fun `Rule D at a host's cap reads a member's resume that came in the last ms before it with no send between and keeps its Camp`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        listOf("wren", "kit").forEach {
            sim.follows.getValue(it).pause()
            sim.stirred.getValue(it).value++
        }
        wait(2_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        val wren = sim.drivers.getValue("wren")
        val turns = sim.follows.getValue("wren").applied
        // Its turns fall on its Camp's ticks, 500 ms apart: held from a turn of its own between two, no tick (so no send)
        // comes between the member's signal in the cap's last ms and the cap's turn.
        val before = turns.size
        repeat(1_000) { if (turns.size == before) wait(1) }
        wait(250)
        wren.front(false)
        sim.stirred.getValue("wren").value++
        runCurrent()
        wait(CampDriver.HOLD_CAP_MS - 1)
        assertTrue(wren.held)
        assertEquals(emptyList(), sim["wren"].camp.listeningNow())
        val sends = sim.net.sent.count { it.from == "wren" }
        val state = sim["wren"].view.state
        sim["kit"].camp.rejoin()
        runCurrent()
        assertEquals(1, sim.net.signals(CampSignalType.REJOIN, "wren").size)
        advanceTimeBy(1)
        assertTrue(wren.held, "no turn since")
        assertEquals(sends, sim.net.sent.count { it.from == "wren" }, "no send since")
        assertTrue(state === sim["wren"].view.state)
        sim.stirred.getValue("wren").value++
        runCurrent()
        assertFalse(wren.held, "the cap")
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase, "kept, and handed to kit at once (state table 2c, step 2)")
        assertEquals(listOf(CampSignalType.HAND_OVER), sim.net.sent.filter { it.from == "wren" }.drop(sends).map { (it.message as? Message.CampSignal)?.type }, "nor any state before the cap's turn")
        assertTrue(state === sim["wren"].view.state)
        // Kept, it is handed to kit, which hosts on (state table 2c, step 2).
        wait(10_000)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
    }

    @Test
    fun `Rule D at a host's cap reads a member's pause that came in the last ms before it with no send between and ends its Camp`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        val wren = sim.drivers.getValue("wren")
        val turns = sim.follows.getValue("wren").applied
        // Its turns fall on its Camp's ticks, 500 ms apart: held from a turn of its own between two, no tick (so no send)
        // comes between the member's signal in the cap's last ms and the cap's turn.
        val before = turns.size
        repeat(1_000) { if (turns.size == before) wait(1) }
        wait(250)
        wren.front(false)
        sim.stirred.getValue("wren").value++
        runCurrent()
        wait(CampDriver.HOLD_CAP_MS - 1)
        assertTrue(wren.held)
        assertEquals(listOf("f-kit"), sim["wren"].camp.listeningNow())
        val sends = sim.net.sent.count { it.from == "wren" }
        val state = sim["wren"].view.state
        sim.follows.getValue("kit").pause()
        sim.stirred.getValue("kit").value++
        runCurrent()
        assertEquals(1, sim.net.signals(CampSignalType.STEP_OUT, "wren").size)
        advanceTimeBy(1)
        assertTrue(wren.held, "no turn since")
        assertEquals(sends, sim.net.sent.count { it.from == "wren" }, "no send since")
        assertTrue(state === sim["wren"].view.state)
        sim.stirred.getValue("wren").value++
        runCurrent()
        assertFalse(wren.held, "the cap")
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, and only then ends.
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "read idle at the cap")
        wait(2 * Camp.HEARTBEAT_MS)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        wait(10_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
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
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, and only then ends.
        wait(4_000 + 2 * Camp.HEARTBEAT_MS)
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
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, and only then ends.
        wait(4_000 + 2 * Camp.HEARTBEAT_MS)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        val sent = sim.net.sent.size
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        wait(60_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "kit" }, "nothing from kit once back")
    }

    /** Wren held in the background from a turn of its own between two of its Camp's ticks, so none falls on its cap's turn. */
    private suspend fun TestScope.hold(sim: CampSim) {
        val turns = sim.follows.getValue("wren").applied
        val before = turns.size
        repeat(1_000) { if (turns.size == before) wait(1) }
        wait(250)
        sim.drivers.getValue("wren").front(false)
        turn(sim)
    }

    /** Wren's next turn, now. */
    private fun TestScope.turn(sim: CampSim) {
        sim.stirred.getValue("wren").value++
        runCurrent()
    }

    @Test
    fun `T-A11-17 case 4 a member back in the Camp after a host's cap and before its end is stamped keeps the Camp`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        listOf("wren", "kit").forEach {
            sim.follows.getValue(it).pause()
            sim.stirred.getValue(it).value++
        }
        wait(2_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        val wren = sim.drivers.getValue("wren")
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        assertTrue(wren.held)
        advanceTimeBy(1)
        val sends = sim.net.sent.count { it.from == "wren" }
        turn(sim)
        assertFalse(wren.held, "the cap")
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, so the read its end makes is that one.
        reRead(sim)
        sim["wren"].link.atHuddle = {
            sim["kit"].camp.rejoin()
            yield()
            assertEquals(1, sim.net.signals(CampSignalType.REJOIN, "wren").size)
        }
        repeat(1_000) { if (sim["wren"].link.atHuddle != null) wait(1) }
        assertNull(sim["wren"].link.atHuddle)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase, "kept, and handed to kit at once (state table 2c, step 2)")
        wait(10_000)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertTrue(sim.net.sent.filter { it.from == "wren" }.drop(sends).none { (it.message as? Message.CampState)?.ended == true || (it.message as? Message.CampSignal)?.type == CampSignalType.END }, "no end sent")
    }

    @Test
    fun `T-A11-17 case 4 a HERE from a member just past the quiet line after a host's cap and before its end is stamped keeps the Camp`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])), heres = setOf("kit"))
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        val wren = sim.drivers.getValue("wren")
        // Held from just after a HERE, so one comes just over the quiet time before the cap: its last.
        val heres = sim.net.signals(CampSignalType.HERE).size
        repeat(60_000) { if (sim.net.signals(CampSignalType.HERE).size == heres) wait(1) }
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 90_000)
        sim.net.freeze("kit")
        wait(80_000)
        assertEquals(listOf("f-kit"), sim["wren"].camp.listeningNow())
        wait(10_000 - 1)
        assertTrue(wren.held)
        advanceTimeBy(1)
        assertEquals(emptyList(), sim["wren"].camp.listeningNow(), "just quiet")
        val sends = sim.net.sent.count { it.from == "wren" }
        turn(sim)
        assertFalse(wren.held, "the cap")
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, so the read its end makes is that one.
        reRead(sim)
        sim["wren"].link.atHuddle = {
            sim["wren"].camp.received(sim["wren"].state.friends.single(), Message.CampSignal("m-here", 0, sim["wren"].view.campId, CampSignalType.HERE))
        }
        repeat(1_000) { if (sim["wren"].link.atHuddle != null) wait(1) }
        assertNull(sim["wren"].link.atHuddle)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(sim.net.sent.filter { it.from == "wren" }.drop(sends).none { (it.message as? Message.CampState)?.ended == true || (it.message as? Message.CampSignal)?.type == CampSignalType.END }, "no end at the cap")
        sim.net.thaw("kit", awakeMs = 0)
        wait(10_000)
        // Kept, it is handed to kit, its HERE the newest; kit, back from 90 s frozen, does not answer within ACK_WAIT_MS, so
        // the Camp ends by its state at S + 1000 (state table 2c, steps 1 and 4).
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER, "kit").size)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `T-A11-17 case 7 a host's last song that runs out just after its cap's read is handed on as the Camp was live then`() = runTest {
        // Its end falls between two ticks, as the cap's turn 1 ms before it does.
        val long = lantern.copy(durationMs = 20 * 60_000L + 250)
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(song = long, next = emptyList(), queue = listOf(long to refs[0])))
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        val wren = sim.drivers.getValue("wren")
        val place = campPlace(sim["wren"].view.state!!, sim["wren"].camp.serverNow()!!)!!
        wait(long.durationMs - place.positionMs - CampDriver.HOLD_CAP_MS - 1)
        wren.front(false)
        turn(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        assertTrue(wren.held)
        advanceTimeBy(1)
        assertFalse(sim["wren"].camp.silentForAll(), "1 ms of it left")
        assertEquals(listOf("f-kit"), sim["wren"].camp.listeningNow())
        turn(sim)
        assertFalse(wren.held, "the cap")
        // TEST CHANGED (state table 2c, b3 council r1 Opus nit 2): "An idle read during step 0 goes back to this re-read";
        // step 0 no longer stamps an end first, so live at the cap's read, the Camp goes to kit.
        wait(10_000)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
    }

    @Test
    fun `T-A11-17 case 4 a member's REJOIN is taken in one step so a host's cap never ends the Camp halfway through it`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])), heres = setOf("kit"))
        listOf("wren", "kit").forEach {
            sim.follows.getValue(it).pause()
            sim.stirred.getValue(it).value++
        }
        wait(60_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        val wren = sim.drivers.getValue("wren")
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        assertTrue(wren.held)
        advanceTimeBy(1)
        turn(sim)
        assertFalse(wren.held, "the cap")
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, so the read its end makes is that one.
        reRead(sim)
        // The end waits at its read of the huddle, then for the lock the REJOIN's first write is made under.
        val stamp = CompletableDeferred<Unit>()
        sim["wren"].link.atHuddle = { stamp.await() }
        repeat(1_000) { if (sim["wren"].link.atHuddle != null) wait(1) }
        assertNull(sim["wren"].link.atHuddle)
        sim.net.atTicks["wren"] = {
            stamp.complete(Unit)
            runCurrent()
        }
        sim["kit"].camp.rejoin()
        runCurrent()
        assertTrue(stamp.isCompleted)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase, "kept, and handed to kit at once (state table 2c, step 2)")
        wait(10_000)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
    }

    @Test
    fun `T-A11-17 case 4 an iPhone host whose members all went quiet ends its Camp at its cap`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val members = listOf("kit", "auk")
        val sim = camped(members, iphones = setOf("wren", "kit", "auk"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])), heres = members.toSet())
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        sim.drivers.getValue("wren").front(false)
        wait(CampDriver.HOLD_CAP_MS - 2 * 60_000)
        assertEquals(setOf("f-kit", "f-auk"), sim["wren"].camp.listeningNow().toSet())
        members.forEach(sim.net::freeze)
        wait(2 * 60_000 - 2_000)
        assertFalse(sim["wren"].camp.silentForAll(), "its song plays on for the Camp")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.STEP_OUT).none { it.from in members } && sim.net.signals(CampSignalType.LEAVE).isEmpty(), "quiet, never out")
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, and only then ends.
        wait(4_000 + 2 * Camp.HEARTBEAT_MS)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        members.forEach {
            sim.net.thaw(it, awakeMs = 0)
            sim[it].camp.resumed()
        }
        wait(60_000)
        members.forEach { assertEquals(CampPhase.ENDED, sim[it].view.phase) }
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
    }

    /** Wren held to its cap, its Camp idle: at Rule D's re-read its end stamped with auk told, kit's ended state 5 s on its way. */
    private suspend fun TestScope.ending(sim: CampSim) {
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        assertTrue(sim.drivers.getValue("wren").held)
        advanceTimeBy(1)
        turn(sim)
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, and stamps its end then.
        reRead(sim)
        sim["wren"].link.slowTo["f-kit"] = 5_000
        repeat(1_000) { if (sim["wren"].view.state?.ended != true) wait(1) }
        assertEquals(true, sim["wren"].view.state?.ended, "stamped")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        assertTrue(sim["kit"].view.phase in Camp.LIVE, "not told yet")
    }

    /**
     * Wren past its cap with its Camp idle: to Rule D's re-read (state table, the cap row), HEARTBEAT_MS after its first state
     * post since the cap, that ms's heartbeat sent; the re-read comes before its next tick.
     */
    private fun TestScope.reRead(sim: CampSim) {
        val states = { sim.net.sent.count { it.from == "wren" && it.message is Message.CampState } }
        val before = states()
        repeat(Camp.HEARTBEAT_MS.toInt()) { if (states() == before) wait(1) }
        val first = states()
        assertTrue(first > before, "a state since the cap")
        wait(Camp.HEARTBEAT_MS - 1)
        repeat(1_000) { if (states() == first) wait(1) }
        assertTrue(states() > first, "its heartbeat")
    }

    /** The end [ending] stamped stood: Wren's Camp still as stamped, then ENDED on every phone, each member sent its END. */
    private fun TestScope.ended(sim: CampSim) {
        assertEquals(true, sim["wren"].view.state?.ended, "nothing folds once the ended state is stamped")
        wait(15_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(listOf("auk", "kit"), sim.net.signals(CampSignalType.END).map { it.to }.sorted())
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.states("kit").last().ended, "no state after the ended one")
    }

    @Test
    fun `T-A11-17 a member's tap while a host's ended state is on its way to it never keeps the Camp`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), now = playing.copy(next = emptyList(), queue = playing.queue.take(1)))
        sim["wren"].camp.changeRules(CampSettings(control = CampControl.EVERYONE))
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.ranOutAt())
        ending(sim)
        sim["kit"].camp.control(CampAction.SEEK, 30_000)
        wait(1_000)
        assertEquals(1, sim.net.signals(CampSignalType.CONTROL, "wren").size)
        ended(sim)
    }

    @Test
    fun `T-A11-17 a member's add while a host's ended state is on its way to it never keeps the Camp nor says it was added`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), now = playing.copy(next = emptyList(), queue = playing.queue.take(1)))
        sim["wren"].camp.changeRules(CampSettings(membersAdd = true))
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.ranOutAt())
        sim["kit"].player.songs = mapOf(refs[1].path to CampSong(bell, "h-bell"))
        ending(sim)
        assertTrue(sim["kit"].camp.add(listOf(refs[1])))
        wait(1_000)
        assertEquals(1, sim.net.signals(CampSignalType.ADD, "wren").size)
        ended(sim)
        assertTrue(sim["wren"].said.none { it is CampSaid.Added }, "${sim["wren"].said}")
    }

    @Test
    fun `T-A11-17 a member back in the Camp while a host's ended state is on its way to it never keeps the Camp`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        sim["wren"].camp.changeRules(CampSettings(control = CampControl.EVERYONE))
        listOf("wren", "kit", "auk").forEach {
            sim.follows.getValue(it).pause()
            sim.stirred.getValue(it).value++
        }
        wait(2_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        ending(sim)
        sim["kit"].camp.rejoin()
        wait(500)
        assertEquals(listOf("f-kit"), sim["wren"].camp.listeningNow())
        sim["kit"].camp.control(CampAction.SEEK, 30_000)
        wait(500)
        ended(sim)
    }

    @Test
    fun `T-A11-17 a song read while a host's ended state is on its way never keeps the Camp`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), now = playing.copy(next = emptyList()), songMs = mapOf(refs[1].path to 60 * 60_000L))
        // With no player its next song is never read: the Camp waits at the end of the first.
        sim["wren"].camp.attach(null)
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.silentForAll())
        assertFalse(sim["wren"].camp.ranOutAt(), "a song is still to come")
        ending(sim)
        sim["wren"].player.songMs = mapOf(refs[1].path to 1_000)
        sim["wren"].player.songs = mapOf(refs[1].path to CampSong(bell, "h-bell"))
        sim["wren"].camp.attach(sim["wren"].player)
        wait(2_000)
        assertTrue("h-bell" in sim["wren"].view.copies, "read")
        ended(sim)
    }

    @Test
    fun `T-A11-17 a Camp kept as its ended state was to be stamped and idle just after it ends with ENDs alone`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        listOf("wren", "kit").forEach {
            sim.follows.getValue(it).pause()
            sim.stirred.getValue(it).value++
        }
        wait(2_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        assertTrue(sim.drivers.getValue("wren").held)
        advanceTimeBy(1)
        turn(sim)
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, so the read its end makes is that one.
        reRead(sim)
        sim["wren"].link.atHuddle = {
            sim["kit"].camp.rejoin()
            yield()
            assertEquals(listOf("f-kit"), sim["wren"].camp.listeningNow())
            // Out again as the stamp is weighed, under the lock: heard right after it, before the end's second look.
            sim.net.atTicks["wren"] = {
                backgroundScope.launch { sim["kit"].camp.stepOut(StepOut.PAUSED) }
                runCurrent()
            }
        }
        repeat(1_000) { if (sim["wren"].link.atHuddle != null) wait(1) }
        assertTrue(sim.net.atTicks.isEmpty())
        wait(1_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim.net.states("kit").none { it.ended }, "declined at the stamp")
        assertEquals(1, sim.net.signals(CampSignalType.END, "kit").size)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    /** Wren's own End of a Camp playing to kit and auk, anyone controlling, kit's ended state 5 s on its way. */
    private suspend fun TestScope.userEnds(): Pair<CampSim, Job> {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].camp.changeRules(CampSettings(control = CampControl.EVERYONE))
        wait(1_000)
        sim["wren"].link.slowTo["f-kit"] = 5_000
        val end = backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        assertEquals(true, sim["wren"].view.state?.ended, "stamped")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        return sim to end
    }

    @Test
    fun `a tap while the host's own End is on its way moves nothing on the host`() = runTest {
        val (sim) = userEnds()
        val stamped = sim["wren"].view.state
        val on = sim.follows.getValue("wren").queue?.source
        sim["kit"].camp.control(CampAction.NEXT)
        wait(500)
        assertEquals(stamped, sim["wren"].view.state, "a member's")
        sim["wren"].camp.control(CampAction.NEXT)
        sim["wren"].player.songs = mapOf(refs[0].path to CampSong(lantern, "h-lantern"))
        assertFalse(sim["wren"].camp.add(listOf(refs[0])), "not added")
        wait(2_000)
        assertEquals(stamped, sim["wren"].view.state, "its own")
        assertEquals(on, sim.follows.getValue("wren").queue?.source)
        ended(sim)
        assertEquals(refs.take(2), sim["wren"].player.nexts.last(), "it plays on from the song it ended on")
    }

    @Test
    fun `a Camp whose End is on its way is handed to no one`() = runTest {
        val (sim) = userEnds()
        assertFalse(sim["wren"].camp.leave("f-kit"))
        ended(sim)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
    }

    @Test
    fun `the host's End goes through though the screen it was tapped on is gone before its posts are`() = runTest {
        val (sim, end) = userEnds()
        end.cancel()
        wait(1_000)
        ended(sim)
    }

    @Test
    fun `T-A11-17 a host's cap while its own End is on its way leaves the Camp to that End and its closing line`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        capInEnd(sim)
    }

    /** Wren held, its own End with a closing line tapped 1 ms before its cap, kit's ended state 5 s on its way: that End ends the Camp. */
    private suspend fun TestScope.capInEnd(sim: CampSim) {
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        sim["wren"].link.slowTo["f-kit"] = 5_000
        val closing = Messages.CAMP_CLOSERS.first()
        backgroundScope.launch { sim["wren"].camp.end(closing) }
        runCurrent()
        assertTrue(sim.drivers.getValue("wren").held)
        advanceTimeBy(1)
        turn(sim)
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "its own End's to end")
        wait(15_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(listOf<String?>(closing), sim.net.signals(CampSignalType.END, "kit").map { (it.message as Message.CampSignal).closing })
        assertEquals(1, sim["wren"].moments.count { it is CampMoment.Closed })
    }

    @Test
    fun `T-A11-17 a host's cap with nobody listening while its own End is on its way leaves the Camp to that End and its closing line`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        listOf("wren", "kit").forEach {
            sim.follows.getValue(it).pause()
            sim.stirred.getValue(it).value++
        }
        wait(2_000)
        assertEquals(emptyList(), sim["wren"].camp.listeningNow())
        capInEnd(sim)
    }

    @Test
    fun `T-A11-17 a host's cap with the Camp silent while its own End is on its way leaves the Camp to that End and its closing line`() = runTest {
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(next = emptyList(), queue = playing.queue.take(1)))
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.silentForAll())
        capInEnd(sim)
    }

    @Test
    fun `an End on its way through a freeze ends the Camp on the host once it is back`() = runTest {
        val sim = camped(listOf("kit"), iphones = setOf("wren"))
        sim["wren"].link.slowTo["f-kit"] = 5_000
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        assertEquals(true, sim["wren"].view.state?.ended, "stamped")
        sim.net.freeze("wren")
        wait(10 * 60_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(1_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.END).isEmpty(), "its gate keeps them in")
        // The ended state on its way went once the host was back; kit, host since it took the Camp over, is past its seq.
        assertTrue(sim.net.states("kit").last().ended)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
    }

    @Test
    fun `an End on its way through a short freeze ends the Camp on every phone once the host is back`() = runTest {
        val sim = camped(listOf("kit"), iphones = setOf("wren"))
        sim["wren"].link.slowTo["f-kit"] = 5_000
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        sim.net.freeze("wren")
        wait(30_000)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(1_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim.net.states("kit").last().ended)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `an iPhone host's End whose ended state reaches a member after it took over ends that member all the same`() = runTest {
        // Grok's b2 r7 case (state table 2c, the NEED row's residual): kit takes over while the ended state is on its way.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"))
        wait(5_000)
        sim["wren"].link.slowTo["f-kit"] = 70_000
        launch { sim["wren"].camp.end() }
        wait(65_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over, wren's ended state still on its way")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        wait(10_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase, "the ended state ends the taker too")
    }

    @Test
    fun `an Android host's End whose ended state reaches a member after it took over ends that member all the same`() = runTest {
        // The same race on an Android host (build-plan 4.5, state table 2c): its taker obeys the ended state in the window too.
        val sim = camped(listOf("kit", "auk"))
        wait(5_000)
        sim["wren"].link.slowTo["f-kit"] = 70_000
        launch { sim["wren"].camp.end() }
        wait(65_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over, wren's ended state still on its way")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        wait(10_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase, "the ended state ends the taker too")
    }

    @Test
    fun `a taker hosts on when its old host's ended state comes past the window from its take-over`() = runTest {
        // G5's shape on an Android host, with no gate: the ended state lands 9 minutes after kit took over (state table :177).
        val sim = camped(listOf("kit"))
        sim["wren"].link.slowTo["f-kit"] = 5_000
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        sim.net.freeze("wren")
        wait(10 * 60_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over")
        sim.net.thaw("wren", awakeMs = 0)
        wait(1_000)
        assertTrue(sim.net.states("kit").last().ended)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "past the window, kit hosts on")
    }

    @Test
    fun `a taker drops an ended state of its Camp from a member other than its old host in the window`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim.net.freeze("wren")
        wait(Camp.HAND_OVER_MS + 10_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over")
        val ended = sim.net.states("kit").last().copy(ended = true)
        sim["kit"].camp.received(sim["kit"].state.friends.first { it.id == "f-auk" }, ended)
        runCurrent()
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "only its old host's ended state ends it")
    }

    @Test
    fun `an iPhone host's End slower to every member than a take-over ends the taker as a host so the member following it ends too`() = runTest {
        // Grok's b3 r1 case (state table 2c): kit takes over and auk follows it while wren's ended state is on its way to both.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"))
        wait(5_000)
        listOf("f-kit", "f-auk").forEach { sim["wren"].link.slowTo[it] = 70_000 }
        launch { sim["wren"].camp.end() }
        wait(67_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over, wren's ended state still on its way")
        assertEquals("f-kit", sim["auk"].view.hostId, "auk follows kit")
        wait(10_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase, "kit's own end reaches auk")
        wait(3 * 60_000)
        assertTrue(listOf("wren", "kit", "auk").none { sim[it].view.phase == CampPhase.HOSTING }, "nobody hosts on")
    }

    @Test
    fun `an Android host's End slower to every member than a take-over ends the taker as a host so the member following it ends too`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        wait(5_000)
        listOf("f-kit", "f-auk").forEach { sim["wren"].link.slowTo[it] = 70_000 }
        launch { sim["wren"].camp.end() }
        wait(67_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over, wren's ended state still on its way")
        assertEquals("f-kit", sim["auk"].view.hostId, "auk follows kit")
        wait(10_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase, "kit's own end reaches auk")
        wait(3 * 60_000)
        assertTrue(listOf("wren", "kit", "auk").none { sim[it].view.phase == CampPhase.HOSTING }, "nobody hosts on")
    }

    @Test
    fun `an iPhone host frozen in its End's posts past a take-over ends the taker as a host so the member following it ends too`() = runTest {
        // Opus's b3 r1 case: wren's ended state goes once it thaws at 95 s, its gate keeping its ENDs in; kit took over at 65 s.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"))
        wait(5_000)
        listOf("f-kit", "f-auk").forEach { sim["wren"].link.slowTo[it] = 5_000 }
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        sim.net.freeze("wren")
        wait(90_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over")
        assertEquals("f-kit", sim["auk"].view.hostId, "auk follows kit")
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(5_000)
        assertTrue(sim.net.signals(CampSignalType.END).none { it.from == "wren" }, "its gate keeps its ENDs in")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase, "kit's own end reaches auk")
        wait(3 * 60_000)
        assertTrue(listOf("wren", "kit", "auk").none { sim[it].view.phase == CampPhase.HOSTING }, "nobody hosts on")
    }

    @Test
    fun `T-A11-17 a hand-over's exit frozen in its ended state's posts sends no END to a friend invited once its gate holds`() = runTest {
        // Opus b3 r1 nit 4: kit never answers the HAND_OVER; wren freezes for 60 s in the state at S + 1000; auk was invited.
        val sim = held(listOf("kit"), heres = setOf("kit"), idle = listOf("auk"))
        assertTrue(sim["wren"].camp.invite("f-auk"))
        runCurrent()
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        sim.net.freeze("kit")
        handing(sim)
        sim["wren"].link.slowTo["f-kit"] = 5_000
        wait(Camp.ACK_WAIT_MS + 1_000)
        sim.net.freeze("wren")
        wait(60_000)
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(10_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.END).none { it.from == "wren" }, "its gate keeps its ENDs in")
    }

    @Test
    fun `T-A11-17 a hand-over's exit frozen in its ENDs sends no more of them once back`() = runTest {
        // Opus b3 r1 nit 4, as end() does: kit never answers the HAND_OVER; wren freezes for 60 s in its END to auk.
        val sim = held(listOf("kit"), heres = setOf("kit"), idle = listOf("auk", "rook"))
        listOf("f-auk", "f-rook").forEach { assertTrue(sim["wren"].camp.invite(it)) }
        runCurrent()
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        sim.net.freeze("kit")
        handing(sim)
        sim["wren"].link.slowTo["f-auk"] = 5_000
        wait(Camp.ACK_WAIT_MS + 1_000)
        sim.net.freeze("wren")
        wait(60_000)
        sim.net.thaw("wren", awakeMs = 0)
        wait(10_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.END, to = "rook").isEmpty(), "no END after the freeze")
    }

    @Test
    fun `an iPhone taker frozen 50 s past its take-over in its old host's End race ends as a host so the member following it ends too`() = runTest {
        // Grok's b3 r2 case: kit's gate holds as it thaws, its last send under HAND_OVER_MS old; wren's ended state is in its sync.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren", "kit"))
        wait(5_000)
        listOf("f-kit", "f-auk").forEach { sim["wren"].link.slowTo[it] = 5_000 }
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        sim.net.freeze("wren")
        repeat(1_200) { if (sim["kit"].view.phase != CampPhase.HOSTING || sim["auk"].view.hostId != "f-kit") wait(100) }
        assertEquals("f-kit", sim["auk"].view.hostId, "kit took over, auk follows it")
        sim.net.freeze("kit")
        wait(5_000)
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(45_000)
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        wait(5_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.sent.any { it.from == "kit" && it.to == "auk" && (it.message as? Message.CampState)?.ended == true }, "kit's ended state went to auk")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase, "kit's own end reaches auk")
        wait(3 * 60_000)
        assertTrue(listOf("wren", "kit", "auk").none { sim[it].view.phase == CampPhase.HOSTING }, "nobody hosts on")
    }

    @Test
    fun `an iPhone taker frozen 65 s past its take-over in its old host's End race ends there alone and the member that took over from it hosts on`() = runTest {
        // The residual (state table 2c): its last send HAND_OVER_MS old as it thaws, auk may host already, so nothing goes.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren", "kit"))
        wait(5_000)
        listOf("f-kit", "f-auk").forEach { sim["wren"].link.slowTo[it] = 5_000 }
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        sim.net.freeze("wren")
        repeat(1_200) { if (sim["kit"].view.phase != CampPhase.HOSTING || sim["auk"].view.hostId != "f-kit") wait(100) }
        assertEquals("f-kit", sim["auk"].view.hostId, "kit took over, auk follows it")
        sim.net.freeze("kit")
        // Auk's INVITE to kit lost, so only the window keeps kit's end in.
        sim["auk"].link.nullAnswers["f-kit"] = 100
        wait(5_000)
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(60_000)
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase, "auk took over from kit")
        val sent = sim.net.sent.size
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        wait(5_000)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "kit" && (it.message is Message.CampState || (it.message as? Message.CampSignal)?.type == CampSignalType.END) }, "kit sends no end")
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
    }

    /**
     * Kit, an iPhone that took over from wren, frozen 13 s past a state and back 48 s past it, its gate held and its next
     * heartbeat due 2 s on; wren's ended state comes then, and kit's End race hangs in its state read till the deferred
     * completes.
     */
    private suspend fun TestScope.raceRead(): Pair<CampSim, CompletableDeferred<Unit>> {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("kit"))
        sim.net.freeze("wren")
        repeat(1_200) { if (sim["kit"].view.phase != CampPhase.HOSTING || sim["auk"].view.hostId != "f-kit") wait(100) }
        assertEquals("f-kit", sim["auk"].view.hostId, "kit took over, auk follows it")
        val ended = sim.net.states("kit").last().copy(ended = true)
        val n = sim.net.states("auk").size
        repeat(200) { if (sim.net.states("auk").size == n) wait(100) }
        wait(Camp.HEARTBEAT_MS - 2_000)
        sim.net.freeze("kit")
        wait(35_000)
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        runCurrent()
        val read = CompletableDeferred<Unit>()
        // heard()'s own read first, then the race's.
        sim["kit"].link.atHuddle = { sim["kit"].link.atHuddle = { read.await() } }
        sim["kit"].camp.received(sim["kit"].state.friends.first { it.id == "f-wren" }, ended)
        runCurrent()
        assertNull(sim["kit"].link.atHuddle)
        assertTrue(sim["kit"].view.phase == CampPhase.HOSTING && sim["kit"].view.state?.ended != true, "its ended state not made yet")
        return sim to read
    }

    @Test
    fun `an iPhone taker's End race lets only its own ended state and ENDs past its held gate`() = runTest {
        // Grok b3 r3 nit 1: while the race's ended state is being made, a tick's heartbeat finds the gate holding.
        val (sim, read) = raceRead()
        val sent = sim.net.sent.size
        wait(5_000)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "kit" }, "no heartbeat while its gate holds")
        read.complete(Unit)
        wait(5_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.sent.any { it.from == "kit" && it.to == "auk" && (it.message as? Message.CampState)?.ended == true }, "kit's ended state went to auk")
        assertEquals(1, sim.net.signals(CampSignalType.END, to = "auk").count { it.from == "kit" }, "kit's END went to auk")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
    }

    @Test
    fun `an iPhone taker's hand-over asked for while its End race's ended state is being made finds its gate held`() = runTest {
        // Opus b3 r3 nit 3: the race keeps the gate, so no HAND_OVER goes out of that gap.
        val (sim, read) = raceRead()
        backgroundScope.launch { sim["kit"].camp.handOver() }
        wait(1_000)
        assertFalse(sim["kit"].view.handing, "no hand-over")
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).none { it.from == "kit" }, "no HAND_OVER")
        read.complete(Unit)
        wait(5_000)
        // b3 council r4 carry 2, open for I5 (build-plan 4.5): the hand-over ends kit here alone, so the race's ended state never goes.
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.sent.none { it.from == "kit" && ((it.message as? Message.CampState)?.ended == true || (it.message as? Message.CampSignal)?.type == CampSignalType.END) }, "no ended state, no END")
    }

    /** Wren froze, kit took its Camp over with auk and rook following it, and kit's posts to rook take 20 s. */
    private suspend fun TestScope.tookOverSlow(): CampSim {
        val sim = camped(listOf("kit", "auk", "rook"))
        sim.net.freeze("wren")
        repeat(1_200) { if (sim["kit"].view.phase != CampPhase.HOSTING || listOf("auk", "rook").any { sim[it].view.hostId != "f-kit" }) wait(100) }
        assertTrue(listOf("auk", "rook").all { sim[it].view.hostId == "f-kit" }, "kit took over, auk and rook follow it")
        sim["kit"].link.slowTo["f-rook"] = 20_000
        return sim
    }

    /** Wren's [state] comes to kit. */
    private suspend fun CampSim.fromWren(state: Message.CampState) = this["kit"].camp.received(this["kit"].state.friends.first { it.id == "f-wren" }, state)

    /** Kit ended once: its ended state went to rook, and one END each to auk and rook, all after that state. */
    private fun CampSim.endedOnce() {
        assertEquals(CampPhase.ENDED, this["kit"].view.phase)
        val state = net.sent.indexOfFirst { it.from == "kit" && it.to == "rook" && (it.message as? Message.CampState)?.ended == true }
        assertTrue(state >= 0, "kit's ended state went to rook")
        val ends = net.sent.withIndex().filter { (_, it) -> it.from == "kit" && (it.message as? Message.CampSignal)?.type == CampSignalType.END }
        val to = ends.map { it.value.to }
        assertTrue(to.containsAll(listOf("auk", "rook")))
        assertEquals(to.distinct(), to, "one END each")
        assertTrue(ends.all { it.index > state }, "one end: its ENDs after its ended state")
    }

    @Test
    fun `a taker's old host's ended state that comes twice in the window ends it once with its ENDs after its ended state`() = runTest {
        // Opus b3 r3 nit 2: the live socket and the thaw sync both carry it.
        val sim = tookOverSlow()
        val ended = sim.net.states("kit").last().copy(ended = true)
        sim.fromWren(ended)
        wait(1_000)
        sim.fromWren(ended)
        wait(60_000)
        sim.endedOnce()
    }

    @Test
    fun `a taker's old host's ended state that comes again above its own ended state ends it once`() = runTest {
        // b3 council r4 carry 1: the second copy's seq is above kit's stamp, so it must not take kit back to listening.
        val sim = tookOverSlow()
        val ended = sim.net.states("kit").last().copy(ended = true)
        sim.fromWren(ended)
        wait(1_000)
        assertTrue(sim.net.states("auk").last().ended, "kit's ended state made")
        sim.fromWren(ended.copy(seq = sim.seq("kit") + 1))
        wait(60_000)
        sim.endedOnce()
    }

    @Test
    fun `a taker's old host's ended state that comes twice before its own ended state is made ends it once`() = runTest {
        // b3 council r4 carry 1: the first race waits in its state read when the second copy comes.
        val sim = tookOverSlow()
        val read = CompletableDeferred<Unit>()
        // heard()'s own read first, then the race's.
        sim["kit"].link.atHuddle = { sim["kit"].link.atHuddle = { read.await() } }
        val ended = sim.net.states("kit").last().copy(ended = true)
        sim.fromWren(ended)
        runCurrent()
        assertNull(sim["kit"].link.atHuddle)
        assertTrue(sim["kit"].view.state?.ended != true, "its ended state not made yet")
        sim.fromWren(ended)
        wait(1_000)
        read.complete(Unit)
        wait(60_000)
        sim.endedOnce()
    }

    @Test
    fun `a taker's old host's ended state that comes again just past the window while the race's posts are out ends it once`() = runTest {
        // b4 council r1 nit 1: kit's ended state takes 120 s to rook, so its end still runs when a copy above its stamp comes.
        val sim = tookOverSlow()
        sim["kit"].link.slowTo["f-rook"] = 120_000
        val ended = sim.net.states("kit").last().copy(ended = true)
        sim.fromWren(ended)
        wait(Camp.HAND_OVER_MS + HuddleClient.TIMEOUT_MS + 5_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "its end still posting")
        sim.fromWren(ended.copy(seq = sim.seq("kit") + 1))
        wait(300_000)
        sim.endedOnce()
    }

    @Test
    fun `a taker's own End then its old host's ended state twice with the second above its stamp past the window ends it once`() = runTest {
        // b4 council r2 nit 1: the first copy finds kit's own End stamped, starts nothing, and still marks the race.
        val sim = tookOverSlow()
        sim["kit"].link.slowTo["f-rook"] = 120_000
        val ended = sim.net.states("kit").last().copy(ended = true)
        launch { sim["kit"].camp.end() }
        runCurrent()
        assertTrue(sim["kit"].view.state?.ended == true, "kit's own End stamped")
        sim.fromWren(ended)
        wait(Camp.HAND_OVER_MS + HuddleClient.TIMEOUT_MS + 5_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "its end still posting")
        sim.fromWren(ended.copy(seq = sim.seq("kit") + 1))
        wait(300_000)
        sim.endedOnce()
    }

    @Test
    fun `a taker whose old host's ended state ended its Camp ends by it again after a later take-over`() = runTest {
        // b3 council r4 carry 1: the race's once-flag belongs to one take-over.
        val sim = tookOverSlow()
        sim.fromWren(sim.net.states("kit").last().copy(ended = true))
        wait(60_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        // Wren's End, the one that came late to kit, ends its own phone too.
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.end()
        wait(5_000)
        assertTrue(sim["wren"].camp.start(listOf("f-kit", "f-auk", "f-rook"), CampSettings()))
        runCurrent()
        listOf("kit", "auk", "rook").forEach { member ->
            assertTrue(sim[member].camp.join(sim["wren"].view.campId!!))
            wait(2_000)
        }
        sim.net.freeze("wren")
        repeat(1_200) { if (sim["kit"].view.phase != CampPhase.HOSTING) wait(100) }
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took the second Camp over")
        sim.fromWren(sim.net.states("kit").last().copy(ended = true))
        wait(60_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `T-A11-17 a hand-over's exit with slow posts sends its END to every friend invited`() = runTest {
        // Opus b3 r2 nit 1: kit never answers; the state at S + 1000 to kit takes 25 s and the END to auk 50 s, then rook's goes.
        val sim = held(listOf("kit"), heres = setOf("kit"), idle = listOf("auk", "rook"))
        listOf("f-auk", "f-rook").forEach { assertTrue(sim["wren"].camp.invite(it)) }
        runCurrent()
        wait(CampDriver.HOLD_CAP_MS - 2_000)
        sim.net.freeze("kit")
        handing(sim)
        sim["wren"].link.slowTo["f-kit"] = 25_000
        sim["wren"].link.slowTo["f-auk"] = 50_000
        wait(Camp.ACK_WAIT_MS + 90_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(1, sim.net.signals(CampSignalType.END, to = "rook").size, "slow posts are no freeze")
    }

    @Test
    fun `T-A11-17 an End whose state read comes as a hand-over starts leaves the Camp to that hand-over's exit`() = runTest {
        // Opus b3 r2 nit 2: the hand-over starts in End's huddle read, after End's own look at it; auk never answers.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), heres = setOf("auk"))
        sim.net.freeze("auk")
        sim["wren"].link.atHuddle = {
            backgroundScope.launch { sim["wren"].camp.handOver() }
            delay(1)
        }
        backgroundScope.launch { sim["wren"].camp.end() }
        wait(1_000)
        assertTrue(sim["wren"].view.handing, "its hand-over under way")
        assertTrue(sim.net.signals(CampSignalType.END).none { it.from == "wren" }, "no END while it runs")
    }

    @Test
    fun `T-A11-17 a heartbeat whose state read comes as a hand-over starts never goes`() = runTest {
        // Opus b3 r2 nit 2: the hand-over starts in the next state's huddle read; auk never answers.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), heres = setOf("auk"))
        sim.net.freeze("auk")
        val n = sim.net.states("kit").size
        repeat(200) { if (sim.net.states("kit").size == n) wait(100) }
        wait(Camp.HEARTBEAT_MS - 1_000)
        var s = -1L
        // The tick's own read first, then its heartbeat's.
        sim["wren"].link.atHuddle = {
            sim["wren"].link.atHuddle = {
                s = sim["wren"].view.state!!.seq
                backgroundScope.launch { sim["wren"].camp.handOver() }
                delay(1)
            }
        }
        wait(3_000)
        assertTrue(s >= 0, "a heartbeat's read")
        assertTrue(sim["wren"].view.handing, "its hand-over under way")
        assertTrue(sim.net.states("kit").none { it.seq in (s + 1)..(s + 999) }, "no state after S but its exit's")
    }

    @Test
    fun `a taker whose old host's ended state comes in its own hand-over's wait ends the Camp for its member once that wait is out`() = runTest {
        // Grok b3 r2 nit 2: kit, an iPhone that took over, hands the Camp to auk, which does not answer; wren then ends it.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren", "kit"))
        sim["wren"].link.online = false
        wait(Camp.HAND_OVER_MS + 5_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over")
        sim.net.freeze("auk")
        backgroundScope.launch { sim["kit"].camp.handOver() }
        runCurrent()
        assertTrue(sim["kit"].view.handing)
        sim["wren"].link.online = true
        sim["wren"].link.stateAnswersLost["f-kit"] = 1
        backgroundScope.launch { sim["wren"].camp.end() }
        wait(Camp.ACK_WAIT_MS + 5_000)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.states("auk").any { it.ended && it.seq > 1_000 }, "kit's ended state went to auk")
    }

    @Test
    fun `a taker whose old host's newer state comes in its own hand-over's wait listens to it and that wait's timer never ends it`() = runTest {
        // Opus b3 r1 nit 5: kit, an iPhone that took over, hands the Camp to auk, which does not answer; wren plays on.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren", "kit"))
        sim["wren"].link.online = false
        wait(Camp.HAND_OVER_MS + 10_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over")
        sim.net.freeze("auk")
        val handOver = backgroundScope.launch { sim["kit"].camp.handOver() }
        runCurrent()
        assertTrue(sim["kit"].view.handing)
        sim["wren"].link.online = true
        sim["wren"].camp.changed(player = false)
        wait(Camp.COALESCE_MS + 100)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase, "back to wren")
        assertTrue(handOver.isCompleted, "its hand-over let go")
        wait(Camp.ACK_WAIT_MS)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
    }

    @Test
    fun `an End goes through to every friend after one whose KJB went back and whose post throws`() = runTest {
        val sim = camped(listOf("kit", "auk", "rook"))
        sim.net.relevel("auk", Messages.LYRICS_LEVEL)
        sim["wren"].link.throwsTo += "f-auk"
        var thrown: Throwable? = null
        backgroundScope.launch { thrown = runCatching { sim["wren"].camp.end() }.exceptionOrNull() }
        wait(1_000)
        assertNull(thrown)
        listOf("wren", "kit", "rook").forEach { assertEquals(CampPhase.ENDED, sim[it].view.phase, it) }
        assertEquals(listOf("kit", "rook"), sim.net.signals(CampSignalType.END).map { it.to }.sorted())
        // Auk, told nothing, is in no member's last state: none of them waits on it.
        listOf("kit", "rook").forEach { assertTrue(sim.net.states(it).last().members.none { m -> m.name == "auk" }, it) }
    }

    @Test
    fun `End tapped again while the first is on its way ends the Camp at once with the first one's closing line`() = runTest {
        val sim = camped(listOf("kit"))
        sim["wren"].link.slowTo["f-kit"] = 5_000
        val closing = Messages.CAMP_CLOSERS.first()
        backgroundScope.launch { sim["wren"].camp.end(closing) }
        runCurrent()
        backgroundScope.launch { sim["wren"].camp.end(Messages.CAMP_CLOSERS.last()) }
        runCurrent()
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        wait(15_000)
        assertEquals(listOf<String?>(closing), sim.net.signals(CampSignalType.END, "kit").map { (it.message as Message.CampSignal).closing })
        assertEquals(listOf(closing), sim["wren"].moments.filterIsInstance<CampMoment.Closed>().map { it.code })
    }

    @Test
    fun `a Camp started while the end of the one before is still on its way is not ended by it`() = runTest {
        val (sim) = userEnds()
        val first = sim["wren"].view.campId
        // Auk took the first over and invites this phone back to it.
        sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-auk" }, Message.CampSignal("m-invite", 0, first, CampSignalType.INVITE, song = lantern, startedAt = 1))
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertTrue(sim["wren"].camp.start(listOf("f-auk"), CampSettings()))
        val second = sim["wren"].view.campId
        assertTrue(second != first)
        wait(15_000)
        assertEquals(second, sim["wren"].view.campId)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertEquals(false, sim["wren"].view.state?.ended)
    }

    @Test
    fun `an End whose Camp was taken over before its ended state is made leaves the Camp started since`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        val first = sim["wren"].view.campId
        sim["wren"].link.atHuddle = {
            sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-auk" }, Message.CampSignal("m-invite", 0, first, CampSignalType.INVITE, song = lantern, startedAt = 1))
            assertTrue(sim["wren"].camp.start(listOf("f-auk"), CampSettings()))
        }
        sim["wren"].camp.end()
        wait(15_000)
        assertTrue(sim["wren"].view.campId != first)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertEquals(false, sim["wren"].view.state?.ended)
    }

    @Test
    fun `a host's timers keep their pace while its End's post is slow past a heartbeat`() = runTest {
        val sim = camped(listOf("kit"))
        sim["wren"].link.slowTo["f-kit"] = 40_000
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        val reads = sim["wren"].link.huddleReads
        wait(39_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(sim["wren"].link.huddleReads - reads in 30..199, "read ${sim["wren"].link.huddleReads - reads} times in 39 s")
    }

    @Test
    fun `a member's add while the host's End is on its way asks it for no file`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].camp.changeRules(CampSettings(membersAdd = true))
        wait(1_000)
        sim["kit"].player.songs = mapOf(refs[2].path to CampSong(bell, "h-copper"))
        sim["wren"].link.slowTo["f-kit"] = 5_000
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        assertTrue(sim["kit"].camp.add(listOf(refs[2])))
        wait(1_000)
        assertEquals(1, sim.net.signals(CampSignalType.ADD, "wren").size)
        ended(sim)
        assertTrue(sim.net.signals(CampSignalType.NEED).isEmpty())
    }

    @Test
    fun `a member's songs being asked for as the host's End comes are asked for no further`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].camp.changeRules(CampSettings(membersAdd = true))
        wait(1_000)
        sim["kit"].player.songs = mapOf(refs[2].path to CampSong(bell, "h-copper"), refs[3].path to CampSong(bell, "h-tin"))
        sim["wren"].link.slowTo["f-kit"] = 5_000
        assertTrue(sim["kit"].camp.add(listOf(refs[2], refs[3])))
        wait(1_000)
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        ended(sim)
        assertEquals(listOf<String?>("h-copper"), sim.net.signals(CampSignalType.NEED).map { (it.message as Message.CampSignal).hash })
    }

    @Test
    fun `a member asking for a song while the host's End is on its way is sent no file`() = runTest {
        val (sim) = userEnds()
        sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell"))
        ended(sim)
        assertTrue(sim["wren"].files.sent.isEmpty())
    }

    @Test
    fun `a member whose state post throws is out of the Camp as one gone so no other member waits on it`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].link.throwsTo += "f-kit"
        wait(31_000)
        assertTrue(sim.net.states("auk").last().members.none { it.name == "kit" })
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
    }

    @Test
    fun `a member whose state's resend throws is out of the Camp before the next state goes`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].link.failStates["f-kit"] = 1
        sim["wren"].camp.control(CampAction.NEXT)
        wait(Camp.COALESCE_MS + 100)
        assertEquals(1, sim["wren"].link.failed.size, "kit's state got no answer")
        sim["wren"].link.throwsTo += "f-kit"
        wait(1_000)
        sim["wren"].camp.control(CampAction.NEXT)
        wait(Camp.COALESCE_MS + 100)
        assertTrue(sim.net.states("auk").last().members.none { it.name == "kit" })
    }

    @Test
    fun `a member whose KJB went back and whose END post throws stops no state to the others`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim.net.relevel("auk", Messages.LYRICS_LEVEL)
        sim["wren"].link.throwsTo += "f-auk"
        wait(16_000)
        val heard = sim.net.states("kit").size
        wait(45_000)
        assertTrue(sim.net.states("kit").size >= heard + 3, "${sim.net.states("kit").size - heard} states in 45 s")
        assertTrue(sim.net.states("kit").last().members.none { it.name == "auk" })
    }

    @Test
    fun `a phone in no Camp hands nothing over`() = runTest {
        val sim = CampSim(this, listOf("wren", "kit"))
        assertFalse(sim["wren"].camp.leave("f-kit"))
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
    }

    @Test
    fun `a song asked of a member as the host's End is stamped is asked before that member's ended state`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].camp.changeRules(CampSettings(membersAdd = true))
        wait(1_000)
        sim["kit"].player.songs = mapOf(refs[2].path to CampSong(bell, "h-copper"))
        // The NEED takes 5 s to kit, the End's state none: the End is stamped while the NEED is on its way.
        sim["wren"].link.slowTo["f-kit"] = 5_000
        assertTrue(sim["kit"].camp.add(listOf(refs[2])))
        runCurrent()
        sim["wren"].link.slowTo["f-kit"] = 0
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        assertEquals(true, sim["wren"].view.state?.ended, "stamped")
        wait(15_000)
        val toKit = sim.net.sent.filter { it.to == "kit" }.map { it.message }
        val need = toKit.indexOfFirst { (it as? Message.CampSignal)?.type == CampSignalType.NEED }
        assertTrue(need >= 0, "asked")
        assertTrue(need < toKit.indexOfFirst { it is Message.CampState && it.ended }, "the NEED went after kit's ended state")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `a file a member asked for not started yet as the host's End is stamped never goes`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell")) }
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        assertEquals(true, sim["wren"].view.state?.ended, "stamped")
        wait(15_000)
        assertTrue(sim["wren"].files.booked.isEmpty(), "a file went after the End's stamp")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `a file a member asked for not started yet as the host's End is stamped never goes while the ended states take their time`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].link.slowMs = 2_000
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell")) }
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        assertEquals(true, sim["wren"].view.state?.ended, "stamped")
        wait(15_000)
        assertTrue(sim["wren"].files.booked.isEmpty(), "a file went after the End's stamp")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `a file whose copy was still being read as the host's End was stamped never goes`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        // Wren looks its copy up (none known yet), and that read goes on past a cancel.
        sim["wren"].camp.putView(sim["wren"].view.copy(copies = sim["wren"].view.copies - "h-bell"))
        sim["wren"].player.holdsCopy = true
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell")) }
        runCurrent()
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        assertEquals(true, sim["wren"].view.state?.ended, "stamped")
        sim["wren"].player.copyHeld!!.resume(Unit)
        wait(15_000)
        assertTrue(sim["wren"].files.booked.isEmpty(), "a file not started at the End's stamp went")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `a file a member asked for not started yet as the host hands the Camp over never goes`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell")) }
        backgroundScope.launch { assertTrue(sim["wren"].camp.leave("f-auk")) }
        runCurrent()
        wait(15_000)
        assertTrue(sim["wren"].files.booked.isEmpty(), "a file went from a host that handed the Camp over")
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
    }

    @Test
    fun `a file send past its book write as the host's End is stamped runs on to its upload`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        // Its card takes 5 s: the End is stamped once the file is in the book, before its upload is queued.
        sim["wren"].files.postMs = 5_000
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell")) }
        runCurrent()
        assertEquals(1, sim["wren"].files.booked.size)
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        assertEquals(true, sim["wren"].view.state?.ended, "stamped")
        wait(20_000)
        assertEquals(sim["wren"].files.booked, sim["wren"].files.sent.map { it.first }, "a file left in the book with nothing uploading it")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `a file send under way as the host hands the Camp over runs on to its upload`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].files.postMs = 5_000
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell")) }
        runCurrent()
        assertEquals(1, sim["wren"].files.booked.size)
        assertTrue(sim["wren"].camp.leave("f-auk"))
        wait(15_000)
        assertEquals(sim["wren"].files.booked, sim["wren"].files.sent.map { it.first }, "a file left in the book with nothing uploading it")
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
    }

    @Test
    fun `a member's ended state goes at once while that member's file send is under way and End returns once it is done`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].files.sendMs = 5_000
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell")) }
        runCurrent()
        val ending = backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        assertEquals(true, sim["wren"].view.state?.ended, "stamped")
        assertTrue(sim.net.states("kit").any { it.ended }, "kit's ended state waited for its file's send")
        wait(4_900)
        assertTrue(ending.isActive, "End returned before kit's file send was done")
        wait(1_000)
        assertTrue(ending.isCompleted, "End still waits with kit's file send done")
        assertEquals(listOf(listOf("f-kit")), sim["wren"].files.sent.map { it.second })
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `a member drops the card of a file that comes after its ended state`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim.net.cards("wren")
        sim["wren"].files.sendMs = 5_000
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell")) }
        runCurrent()
        backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        wait(15_000)
        val toKit = sim.net.sent.filter { it.to == "kit" }.map { it.message }
        val ended = toKit.indexOfFirst { it is Message.CampState && it.ended }
        assertTrue(ended >= 0, "kit's ended state")
        assertTrue(toKit.indexOfFirst { it is Message.Share } > ended, "the card, held as Huddle.send holds it, came after kit's ended state")
        assertTrue(sim["kit"].files.fetched.isEmpty(), "kit fetched a file for a Camp that ended")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `an End returns no later than its cap with a member's file send under way and no ended state waits for it`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].files.sendMs = 60_000
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell")) }
        runCurrent()
        val ending = backgroundScope.launch { sim["wren"].camp.end() }
        runCurrent()
        assertTrue(sim.net.states("kit").any { it.ended }, "kit's ended state waited for its file's send")
        assertTrue(sim.net.states("auk").any { it.ended }, "auk's ended state waited for kit's file")
        wait(14_900)
        assertTrue(ending.isActive, "End returned before its cap with kit's file send under way")
        wait(1_000)
        assertTrue(ending.isCompleted, "End waited past its cap")
        assertTrue(sim["wren"].files.sent.isEmpty(), "the file is still on its way")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
    }

    @Test
    fun `an iPhone host's cap whose End is frozen in its posts till its gate holds still waits for a member's file send under way`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), now = playing.copy(next = emptyList(), queue = playing.queue.take(1)))
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.ranOutAt())
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        assertTrue(sim.drivers.getValue("wren").held)
        advanceTimeBy(1)
        turn(sim)
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, and stamps its end then.
        reRead(sim)
        sim["wren"].files.sendMs = 60_000
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-lantern")) }
        runCurrent()
        sim["wren"].link.slowTo["f-kit"] = 5_000
        repeat(1_000) { if (sim["wren"].view.state?.ended != true) wait(1) }
        assertEquals(true, sim["wren"].view.state?.ended, "stamped")
        sim.net.freeze("wren")
        wait(Camp.WAITING_MS + 5_000)
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(1_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.END).isEmpty(), "its gate keeps them in")
        assertTrue(sim.follows.getValue("wren").ends.isEmpty(), "End returned before kit's file send was done")
        wait(10_000)
        assertEquals(listOf(listOf("f-kit")), sim["wren"].files.sent.map { it.second })
        assertEquals(1, sim.follows.getValue("wren").ends.size, "End returned once kit's file send was done")
    }

    @Test
    fun `a state to a member goes while that member's file is still on its way`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim["wren"].files.sendMs = 5_000
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-bell")) }
        runCurrent()
        val before = sim.net.states("kit").size
        sim["wren"].camp.control(CampAction.NEXT)
        wait(Camp.COALESCE_MS + 100)
        assertTrue(sim["wren"].files.sent.isEmpty(), "the file is still on its way")
        assertTrue(sim.net.states("kit").size > before, "kit's state waited for kit's file")
        wait(5_000)
        assertEquals(listOf(listOf("f-kit")), sim["wren"].files.sent.map { it.second })
    }

    @Test
    fun `a hand-over asked for once the Camp has ended hands nothing and says so`() = runTest {
        val (sim) = userEnds()
        ended(sim)
        assertFalse(sim["wren"].camp.leave("f-kit"))
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
    }

    @Test
    fun `End tapped with a line while an End with none is on its way ends the Camp at once with no line as its stamped state`() = runTest {
        val (sim) = userEnds()
        backgroundScope.launch { sim["wren"].camp.end(Messages.CAMP_CLOSERS.first()) }
        runCurrent()
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        wait(15_000)
        assertEquals(listOf<String?>(null, null), sim.net.signals(CampSignalType.END).map { (it.message as Message.CampSignal).closing })
        assertTrue(sim["wren"].moments.none { it is CampMoment.Closed })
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
    fun `T-A9-2 a hand-over is not back before its Camp is over here whichever way it ends`() = runTest {
        val before = "its LEAVE before it is asked"
        for (way in listOf("the target's answer", "its LEAVE", before, "no answer")) {
            val sim = held(listOf("kit", "auk"))
            wait(60_000)
            val wren = sim["wren"]
            // Its ended state takes its time to go.
            wren.link.slowTo["f-auk"] = 100
            val leave = Message.CampSignal("m-kit", 0, wren.view.campId, CampSignalType.LEAVE)
            suspend fun leaves() = wren.camp.received(wren.state.friends.first { it.id == "f-kit" }, leave)
            if (way != "the target's answer") sim.net.freeze("kit")
            var after: CampPhase? = null
            var early = false
            wren.files.atEnd = { early = after != null }
            // On at once, as on the app's Main.immediate, also inside the Camp's own call.
            val atOnce = UnconfinedTestDispatcher(testScheduler)
            if (way == before) launch(atOnce) {
                wren.camp.view.first { it.handing }
                leaves()
            }
            launch(if (way == before) EmptyCoroutineContext else atOnce) {
                wren.camp.handOver("f-kit")
                after = wren.view.phase
            }
            wait(1_000)
            if (way == "its LEAVE") leaves()
            wait(Camp.ACK_WAIT_MS)
            assertEquals(if (way == before) 0 else 1, sim.net.signals(CampSignalType.HAND_OVER).size, way)
            assertEquals(1, wren.files.ended, way)
            assertFalse(early, "$way: back while its end was under way")
            assertFalse(assertNotNull(after, way) in Camp.LIVE, "$way: read $after")
        }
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
    fun `T-A11-17 case 11 a member's LEAVE is taken in one step so a host's cap never hands its Camp to that member as it leaves`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])), heres = setOf("kit", "auk"))
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        val wren = sim.drivers.getValue("wren")
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        assertTrue(wren.held)
        advanceTimeBy(1)
        assertEquals(listOf("f-auk", "f-kit"), sim["wren"].camp.listeningNow(), "auk heard last")
        // The cap's turn comes as the host reads its huddle for kit's LEAVE.
        sim["wren"].link.atHuddle = {
            sim.stirred.getValue("wren").value++
            repeat(1_000) { if (!sim["wren"].view.handing) yield() }
        }
        assertTrue(sim["kit"].camp.leave())
        runCurrent()
        assertNull(sim["wren"].link.atHuddle)
        assertFalse(wren.held, "the cap")
        wait(10_000)
        assertEquals(emptyList(), sim.net.signals(CampSignalType.HAND_OVER, "kit"), "never to the member leaving")
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size)
        assertEquals(CampPhase.HOSTING, sim["auk"].view.phase)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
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
    fun `T-A11-17 case 10 a late answer finds the old host ended by its state at S plus 1000 which ended the taker as a host and every member`() = runTest {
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
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase, "kit ends as a host on wren's ended state")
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
        assertTrue(sim["wren"].camp.has("f-auk"), "not for Auk's going")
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
        // TEST CHANGED (state table 2c, :178, b3 council r1 P1): kit, which took over, "ends its Camp for its own members as a
        // host does"; auk, online throughout, gets S + 1000 as wren's last state and ends by it or by kit's end.
        assertEquals(s + 1_000, sim.net.sent.filter { it.from == "wren" && it.to == "auk" }.mapNotNull { it.message as? Message.CampState }.last().seq)
        assertTrue(sim.net.states("auk").none { it.seq in (s + 1)..(s + 999) }, "no state while it waited")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase, "kit ends as a host on wren's ended state")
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
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase, "kit ends as a host on wren's ended state")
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

    @Test
    fun `T-A11-17 M1 a host offline before its cap ends nothing on that read and hands its Camp on once its state reached the taker and brought it back`() = runTest {
        val sim = held(listOf("kit", "auk"), heres = setOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 100_000)
        sim["wren"].link.online = false
        wait(101_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "no end on a read made offline")
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        assertTrue(sim["wren"].camp.listeningNow().isEmpty(), "its members read as quiet, as it heard nothing")
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over")
        sim["wren"].link.online = true
        wait(45_000)
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals(1, listOf("kit", "auk").count { sim[it].view.phase == CampPhase.HOSTING }, "one host")
    }

    @Test
    fun `T-A11-17 M2 members on time for the quiet line of four read quiet on the line of two at a host's cap and are heard again before it ends anything`() = runTest {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit", "auk", "rook", "moss"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        val wren = sim.drivers.getValue("wren")
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 100_000)
        listOf("kit", "auk").forEach { name ->
            sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-$name" }, Message.CampSignal("m-here-$name", 0, sim["wren"].view.campId, CampSignalType.HERE))
        }
        wait(100_000 - 1)
        assertTrue(wren.held)
        advanceTimeBy(1)
        assertEquals(4, sim["wren"].camp.listeningNow().size, "100 s is on time for four")
        listOf("rook", "moss").forEach { assertTrue(sim[it].camp.leave()) }
        runCurrent()
        assertTrue(sim["wren"].camp.listeningNow().isEmpty(), "quiet on the line of two")
        turn(sim)
        assertFalse(wren.held, "the cap")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "no end on that read")
        wait(45_000)
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
    }

    /**
     * M2's Camp (state table, the cap row): Wren held to its cap, Kit and Auk heard 100 s before it, Rook and Moss gone at it;
     * [before] runs [lead] ms before the cap.
     */
    private suspend fun TestScope.shrunk(lead: Long, before: (CampSim) -> Unit): CampSim {
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit", "auk", "rook", "moss"), iphones = setOf("wren"), now = playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])))
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 100_000)
        listOf("kit", "auk").forEach { name ->
            sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-$name" }, Message.CampSignal("m-here-$name", 0, sim["wren"].view.campId, CampSignalType.HERE))
        }
        wait(100_000 - lead - 1)
        before(sim)
        wait(lead)
        assertTrue(sim.drivers.getValue("wren").held)
        advanceTimeBy(1)
        listOf("rook", "moss").forEach { assertTrue(sim[it].camp.leave()) }
        runCurrent()
        assertTrue(sim["wren"].camp.listeningNow().isEmpty(), "quiet on the line of two")
        turn(sim)
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        return sim
    }

    @Test
    fun `T-A11-17 M2 a state post sent before a host's cap and answered after it does not start the re-read's wait`() = runTest {
        // Wren's posts take 20 s, so one is on its way at the cap and the first sent after it waits behind it.
        val sim = shrunk(30_000) { sim -> listOf("f-kit", "f-auk").forEach { sim["wren"].link.slowTo[it] = 20_000 } }
        wait(60_000)
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size, "kept: kit and auk back in before the re-read")
    }

    @Test
    fun `T-A11-17 M2 a state no member answered POSTED after a host's cap starts the re-read's wait again`() = runTest {
        // TEST CHANGED (state table, the cap row, b3 council r1): a state no member answered POSTED starts the wait again, one
        // member's NO_ANSWER does not. Kit's and Auk's REJOINs take 20 s; the state 5 s after the cap reaches neither.
        val sim = shrunk(0) { sim -> listOf("kit", "auk").forEach { sim[it].link.slowTo["f-wren"] = 20_000 } }
        wait(5_000)
        listOf("f-kit", "f-auk").forEach { sim["wren"].link.failStates[it] = 4 }
        assertTrue(sim["wren"].camp.changeRules(CampSettings(membersAdd = true)))
        wait(55_000)
        assertEquals(setOf("f-kit", "f-auk"), sim["wren"].link.failed.map { it.first }.toSet(), "the state 5 s on got no answer")
        assertEquals(1, sim.net.signals(CampSignalType.HAND_OVER).size, "kept: kit and auk back in before the re-read")
    }

    @Test
    fun `T-A11-17 a resend answered POSTED after a state no member answered starts the re-read's wait from then`() = runTest {
        // Its Camp run out, so idle at the cap; the change 1 s on gets no answer, its first resend 500 ms later does.
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(next = emptyList(), queue = playing.queue.take(1)))
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.ranOutAt())
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        advanceTimeBy(1)
        turn(sim)
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        wait(1_000)
        sim["wren"].link.failStates["f-kit"] = 1
        assertTrue(sim["wren"].camp.changeRules(CampSettings(membersAdd = true)))
        wait(15_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "the wait counts from the resend's POSTED")
        wait(4_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase, "read again, idle, ended")
    }

    @Test
    fun `T-A11-17 M2 one member's state post with no answer leaves the re-read's wait to the member that answered`() = runTest {
        // Grok's b3 r1 case: auk's phone is off, each post to it answered NO_ANSWER 14 s on; kit answers each one.
        val sim = shrunk(0) { sim ->
            sim["wren"].link.slowTo["f-auk"] = 14_000
            sim["wren"].link.failStates["f-auk"] = 1_000
        }
        wait(60_000)
        assertTrue(sim["wren"].link.failed.any { it.first == "f-auk" }, "auk's states got no answer")
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to }, "kit back in before the re-read")
    }

    @Test
    fun `T-A11-17 an iPhone host whose state posts reach its members with every answer lost ends its Camp here alone at GONE_MS from its cap and a member hosts on`() = runTest {
        // Opus b3 r1 nit 3: they hear its states, so none takes over before its end.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), now = playing.copy(next = emptyList(), queue = playing.queue.take(1)))
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.ranOutAt())
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        listOf("f-kit", "f-auk").forEach { sim["wren"].link.stateAnswersLost[it] = 1_000 }
        advanceTimeBy(1)
        turn(sim)
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        wait(Camp.GONE_MS - 2_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        listOf("kit", "auk").forEach { assertEquals(CampPhase.LISTENING, sim[it].view.phase, it) }
        wait(5_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase, "GONE_MS from the cap with no post answered")
        // TEST CHANGED (state table, the cap row, b3 council r2 Q1, r3 Opus nit 5): "No post answered GONE_MS (180 s) from the
        // start of that read (the cap, or the last read that kept the Camp, the later and safer start; ...): it ends its Camp
        // here alone, nothing posted (`end(local = true)`)" and "Members that heard it all along (its posts arriving with their
        // answers lost) take over by F-12 once it is quiet".
        assertTrue(sim["wren"].view.state?.ended != true, "no ended state made to post")
        wait(Camp.HAND_OVER_MS + 30_000)
        assertEquals(1, listOf("kit", "auk").count { sim[it].view.phase == CampPhase.HOSTING }, "a member hosts on")
        val host = listOf("kit", "auk").single { sim[it].view.phase == CampPhase.HOSTING }
        val other = if (host == "kit") "auk" else "kit"
        assertEquals(CampPhase.LISTENING, sim[other].view.phase, "$other listens on")
        assertEquals("f-$host", sim[other].view.hostId, "$other listens to $host, no split")
    }

    @Test
    fun `T-A11-17 a boundary wait that opens in step 0 gets the re-read before anything ends as one open at the cap does`() = runTest {
        // Opus b3 r1 nit 2: auk's leave 5 s before the cap makes step 0 wait; wren's song ends 4 s into it, the next unread.
        val long = lantern.copy(durationMs = 20 * 60_000L)
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), now = playing.copy(song = long, next = emptyList(), queue = listOf(long to refs[0], bell to refs[1])), songMs = mapOf(refs[1].path to 60 * 60_000L))
        sim["wren"].camp.attach(null)
        sim["wren"].player.songMs = emptyMap()
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        val place = campPlace(sim["wren"].view.state!!, sim["wren"].camp.serverNow()!!)!!
        wait(long.durationMs - place.positionMs - CampDriver.HOLD_CAP_MS - 4_000)
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        assertTrue(sim["auk"].camp.leave())
        wait(5_000 - 1)
        assertFalse(sim["wren"].camp.silentForAll(), "its song plays at the cap")
        advanceTimeBy(1)
        turn(sim)
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        wait(6_000)
        assertTrue(sim["wren"].camp.silentForAll(), "in the boundary wait for a song not read")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "no end on that read")
        sim["wren"].player.songs = mapOf(refs[1].path to CampSong(bell, "h-bell"))
        sim["wren"].camp.attach(sim["wren"].player)
        wait(5_000)
        assertFalse(sim["wren"].camp.silentForAll(), "the song read, it plays")
        wait(40_000)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
    }

    @Test
    fun `T-A11-17 a hand-over that finds nobody listening and a Camp live again as it would end says so and the Camp plays on`() = runTest {
        // Grok's b3 r1 case through E19's call (I3): kit quiet, wren's song playing on, kit's HERE in the end's read of the huddle.
        val sim = held(listOf("kit"), heres = setOf("kit"))
        sim.drivers.getValue("wren").front(true)
        sim.net.freeze("kit")
        wait(100_000)
        assertTrue(sim["wren"].camp.listeningNow().isEmpty(), "kit quiet")
        assertFalse(sim["wren"].camp.silentForAll())
        sim["wren"].link.atHuddle = {
            sim["wren"].camp.received(sim["wren"].state.friends.single(), Message.CampSignal("m-here", 0, sim["wren"].view.campId, CampSignalType.HERE))
        }
        assertFalse(sim["wren"].camp.handOver(), "nothing ended, nobody handed it")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertEquals(listOf("f-kit"), sim["wren"].camp.listeningNow())
    }

    @Test
    fun `T-A11-17 a HAND_OVER post that throws at a host's cap fails only itself and the Camp ends by its state at S + 1000`() = runTest {
        // Opus b3 r1 nit 1: a throw in Rule D would end its driver's run.
        val unknown = lantern.copy(durationMs = 0)
        val sim = camped(listOf("kit", "auk"), setOf("wren"), emptyMap(), playing.copy(song = unknown, next = emptyList(), queue = listOf(unknown to refs[0])), setOf("kit"))
        sim.follows.getValue("wren").pause()
        val driver = sim.drivers.getValue("wren")
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        sim["wren"].link.throwsTo += "f-kit"
        advanceTimeBy(1)
        turn(sim)
        assertFalse(driver.held, "the cap")
        assertTrue(sim["wren"].view.handing && sim.net.signals(CampSignalType.HAND_OVER).isEmpty(), "its HAND_OVER to kit threw")
        wait(Camp.ACK_WAIT_MS + 1_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase, "ended by its state at S + 1000")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
    }

    @Test
    fun `T-A11-17 M4 a member's add still waiting for its file keeps a Camp paused for everyone from ending at its host's cap`() = runTest {
        val sim = camped(listOf("kit"), iphones = setOf("wren"))
        val wren = sim["wren"].camp
        assertTrue(wren.changeRules(CampSettings(membersAdd = true)))
        wren.putView(wren.view.value.copy(ownQueue = true))
        wren.pauseForEveryone()
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        assertTrue(wren.silentForAll(), "paused for everyone")
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        val gale = SongRef("/storage/emulated/0/Music/Gale.mp3")
        sim["kit"].player.songs = mapOf(gale.path to CampSong(bell, "h-gale"))
        assertTrue(sim["kit"].camp.add(listOf(gale)))
        runCurrent()
        assertEquals(listOf("h-gale"), sim.net.signals(CampSignalType.NEED, to = "kit").map { (it.message as Message.CampSignal).hash })
        advanceTimeBy(1)
        turn(sim)
        assertTrue(sim["wren"].view.phase != CampPhase.ENDED, "no end at the cap")
        wait(45_000)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
    }

    @Test
    fun `T-A11-17 M3 a boundary wait open at a host's cap that clears into a song hands the Camp on`() = runTest {
        // Its player gone, so the song after this one waits unread (case 9) from just before the cap; back after it, it is read.
        val long = lantern.copy(durationMs = CampDriver.HOLD_CAP_MS + 60_000)
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(song = long, next = emptyList(), queue = listOf(long to refs[0], bell to refs[1])), songMs = mapOf(refs[1].path to 60 * 60_000L))
        sim["wren"].camp.attach(null)
        sim["wren"].player.songMs = emptyMap()
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        assertTrue(sim.drivers.getValue("wren").held)
        assertTrue(sim["wren"].camp.silentForAll(), "in the boundary wait for a song not read")
        assertFalse(sim["wren"].camp.ranOutAt())
        advanceTimeBy(1)
        turn(sim)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "no end on that read")
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        sim["wren"].player.songs = mapOf(refs[1].path to CampSong(bell, "h-bell"))
        sim["wren"].camp.attach(sim["wren"].player)
        wait(5_000)
        assertFalse(sim["wren"].camp.silentForAll(), "the song read, it plays")
        wait(40_000)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
    }

    @Test
    fun `T-A11-17 M4 a member's add still waiting for its file keeps a run-out Camp from ending at its host's cap`() = runTest {
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(next = emptyList(), queue = playing.queue.take(1)))
        assertTrue(sim["wren"].camp.changeRules(CampSettings(membersAdd = true)))
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.ranOutAt())
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        val gale = SongRef("/storage/emulated/0/Music/Gale.mp3")
        sim["kit"].player.songs = mapOf(gale.path to CampSong(bell, "h-gale"))
        assertTrue(sim["kit"].camp.add(listOf(gale)))
        runCurrent()
        assertEquals(listOf("h-gale"), sim.net.signals(CampSignalType.NEED, to = "kit").map { (it.message as Message.CampSignal).hash })
        advanceTimeBy(1)
        turn(sim)
        assertTrue(sim["wren"].view.phase != CampPhase.ENDED, "no end at the cap")
        wait(45_000)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
    }

    @Test
    fun `T-A11-17 M4 a member's add whose file never comes keeps a run-out Camp from silent for ADD_ORDER_MS only so its host's cap ends it`() = runTest {
        // Grok b3 r3 nit 2: placeAdds keeps an add with no copy past ADD_ORDER_MS, so only its age lets the Camp be silent.
        val sim = camped(listOf("kit"), iphones = setOf("wren"), now = playing.copy(next = emptyList(), queue = playing.queue.take(1)))
        assertTrue(sim["wren"].camp.changeRules(CampSettings(membersAdd = true)))
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.ranOutAt())
        hold(sim)
        val gale = SongRef("/storage/emulated/0/Music/Gale.mp3")
        sim["kit"].player.songs = mapOf(gale.path to CampSong(bell, "h-gale"))
        assertTrue(sim["kit"].camp.add(listOf(gale)))
        runCurrent()
        assertEquals(listOf("h-gale"), sim.net.signals(CampSignalType.NEED, to = "kit").map { (it.message as Message.CampSignal).hash })
        wait(Camp.ADD_ORDER_MS - 1_000)
        assertFalse(sim["wren"].camp.silentForAll(), "its add still waits")
        wait(2_000)
        assertTrue(sim["wren"].camp.silentForAll(), "its file never came, the add's wait is over")
        wait(CampDriver.HOLD_CAP_MS - Camp.ADD_ORDER_MS - 1_001)
        assertTrue(sim.drivers.getValue("wren").held)
        advanceTimeBy(1)
        turn(sim)
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        wait(10_000 + 2 * Camp.HEARTBEAT_MS)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
    }

    @Test
    fun `T-A11-17 a host back online just before GONE_MS ends there alone and the Camp kit took over plays on with its seq above kit's`() = runTest {
        // Opus b3 r2 B1: wren offline from 100 s before its cap; kit takes over and auk follows it.
        val sim = held(listOf("kit", "auk"), heres = setOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 100_000)
        sim["wren"].link.online = false
        wait(100_000 + Camp.GONE_MS - 500)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over")
        assertEquals("f-kit", sim["auk"].view.hostId)
        assertTrue(sim["wren"].view.state!!.seq > sim["kit"].view.state!!.seq, "wren's seq above kit's")
        val sent = sim.net.sent.size
        sim["wren"].link.online = true
        wait(30_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase, "GONE_MS with no post answered")
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" && (it.message is Message.CampState || (it.message as? Message.CampSignal)?.type == CampSignalType.END) }, "nothing from a host that may have been replaced")
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals("f-kit", sim["auk"].view.hostId)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
    }

    @Test
    fun `T-A11-17 a host back online just before GONE_MS ends there alone and the Camp kit took over plays on with its seq below kit's`() = runTest {
        // Opus b3 r2 B1, kit's changes taking its seq past wren's.
        val sim = held(listOf("kit", "auk"), heres = setOf("kit", "auk"))
        wait(CampDriver.HOLD_CAP_MS - 100_000)
        sim["wren"].link.online = false
        wait(70_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "kit took over")
        repeat(30) {
            assertTrue(sim["kit"].camp.changeRules(CampSettings(membersAdd = it % 2 == 0)))
            wait(Camp.COALESCE_MS + 100)
        }
        wait(30_000 + Camp.GONE_MS - 500 - 30 * (Camp.COALESCE_MS + 100))
        assertEquals("f-kit", sim["auk"].view.hostId)
        assertTrue(sim["wren"].view.state!!.seq < sim["kit"].view.state!!.seq, "wren's seq below kit's")
        val sent = sim.net.sent.size
        sim["wren"].link.online = true
        wait(30_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase, "GONE_MS with no post answered")
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" && (it.message is Message.CampState || (it.message as? Message.CampSignal)?.type == CampSignalType.END) }, "nothing from a host that may have been replaced")
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals("f-kit", sim["auk"].view.hostId)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
    }

    @Test
    fun `T-A11-17 an iPhone host offline from its cap to GONE_MS on ends there alone with nothing posted once its member's file send is done`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"), now = playing.copy(next = emptyList(), queue = playing.queue.take(1)))
        wait(3 * 60_000)
        assertTrue(sim["wren"].camp.ranOutAt())
        hold(sim)
        wait(CampDriver.HOLD_CAP_MS - 1)
        sim["wren"].files.sendMs = Camp.GONE_MS + 10_000
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-lantern")) }
        runCurrent()
        sim["wren"].link.online = false
        val sent = sim.net.sent.size
        advanceTimeBy(1)
        turn(sim)
        assertFalse(sim.drivers.getValue("wren").held, "the cap")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase, "no end on a read made offline")
        wait(Camp.GONE_MS - 2_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        wait(3_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase, "GONE_MS from the cap with no post answered")
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" }, "nothing posted")
        assertTrue(sim["wren"].view.state?.ended != true, "no ended state made to post")
        assertTrue(sim.follows.getValue("wren").ends.isEmpty(), "End returned before kit's file send was done")
        wait(10_000)
        assertEquals(listOf(listOf("f-kit")), sim["wren"].files.sent.map { it.second })
        assertEquals(1, sim.follows.getValue("wren").ends.size, "End returned once kit's file send was done")
        sim["wren"].link.online = true
        wait(60_000)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" }, "nothing posted once back online")
    }

    @Test
    fun `T-A11-17 a host whose gate holds as it hands the Camp over ends there alone with nothing posted once its member's file send is done`() = runTest {
        // A resume starts the hold again (L1), so no cap comes while the gate holds: E19's call (I3) can, as here.
        val sim = held(listOf("kit", "auk"))
        sim["wren"].files.sendMs = 62_000
        backgroundScope.launch { sim["wren"].camp.received(sim["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-need", 0, sim["wren"].view.campId, CampSignalType.NEED, hash = "h-lantern")) }
        runCurrent()
        // Its members hear no server, so none takes over meanwhile.
        listOf("kit", "auk").forEach { sim[it].link.online = false }
        sim.net.freeze("wren")
        wait(50_000)
        repeat(200) { sim["wren"].link.syncAnswers += false }
        val sent = sim.net.sent.size
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wait(2_000)
        val handOver = backgroundScope.launch { sim["wren"].camp.handOver() }
        runCurrent()
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" }, "nothing posted")
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
        assertTrue(handOver.isActive, "it waits for kit's file send")
        wait(11_000)
        assertEquals(listOf(listOf("f-kit")), sim["wren"].files.sent.map { it.second })
        assertFalse(handOver.isActive, "back once kit's file send was done")
    }

    /** Wren stops without a word 2 s after a state of its that kit heard; when kit heard it. */
    private fun TestScope.wrenStopsAfterState(sim: CampSim): Long {
        val n = sim.net.states("kit").size
        repeat(200) { if (sim.net.states("kit").size == n) wait(100) }
        assertTrue(sim.net.states("kit").size > n, "a new state of wren's")
        val heard = currentTime
        wait(2_000)
        sim.net.freeze("wren")
        return heard
    }

    /** Long enough for Wren's Timeline to run dry, so a locked phone is held. */
    private val dryMs = 6 * 60_000L

    /**
     * T-A11-18, over a run's ticks. Two phones hosting at once have not both sent a state since the later of them began
     * to host; two that both send and split again inside one tick are not seen (heartbeats are 15 s apart). Nobody hosting
     * while a member is listening lasts at most [Camp.HAND_OVER_MS]: measured from the first tick that ends with nobody
     * hosting to the first that ends with a host, up to one tick short of the gap, so the span must stay under it.
     */
    private fun holds(steps: List<CampTick>) {
        val since = HashMap<String, Long>()
        val sent = HashMap<String, Long>()
        steps.forEach { step ->
            since.keys.retainAll(step.hosting)
            step.hosting.forEach { since.getOrPut(it) { step.at } }
            step.stated.forEach { sent[it] = step.at }
            val both = step.hosting.filter { (sent[it] ?: Long.MIN_VALUE) >= step.hosting.maxOf { host -> since.getValue(host) } }
            assertTrue(both.size < 2, "two hosts sent at ${step.at}: $both")
        }
        var from: Long? = null
        var who = emptySet<String>()
        fun close(at: Long) {
            val start = from ?: return
            val span = at - start
            assertTrue(span < Camp.HAND_OVER_MS, "nobody hosting for $span ms from $start while $who listens")
            from = null
        }
        steps.forEach { step ->
            val bare = step.hosting.isEmpty() && step.listening.isNotEmpty()
            if (bare) {
                if (from == null) from = step.at
                who = step.listening
            } else {
                close(step.at)
            }
        }
        if (from != null && steps.isNotEmpty()) close(steps.last().at)
    }

    @Test
    fun `T-A11-18 Wren in front holds the Camp`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"))
        val steps = sim.moments(45_000)
        holds(steps)
        assertTrue(sim.follows.getValue("wren").playing)
        assertFalse(sim.drivers.getValue("wren").held, "in front")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        assertTrue(steps.any { "wren" in it.stated }, "Wren's heartbeats")
    }

    @Test
    fun `T-A11-18 Auk in front listens while Wren holds the Camp`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("auk"))
        val steps = sim.moments(45_000)
        holds(steps)
        assertFalse(sim.drivers.getValue("auk").held, "in front")
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(steps.none { "auk" in it.hosting })
    }

    @Test
    fun `T-A11-18 Kit in front takes the Camp over once Wren stops without a word`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("kit"))
        assertFalse(sim.drivers.getValue("kit").held, "in front")
        val heard = wrenStopsAfterState(sim)
        val steps = sim.moments(Camp.HAND_OVER_MS + 15_000)
        holds(steps)
        assertTrue(steps.first { "kit" in it.hosting }.at > heard + Camp.HAND_OVER_MS - 1_000, "no take-over before HAND_OVER_MS of quiet")
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
    }

    @Test
    fun `T-A11-18 Wren playing in the background keeps hosting`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"))
        sim.drivers.getValue("wren").front(false)
        assertTrue(sim.follows.getValue("wren").playing)
        assertFalse(sim.drivers.getValue("wren").held, "playing, so not held")
        val steps = sim.moments(45_000)
        holds(steps)
        assertTrue(sim.follows.getValue("wren").playing)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(steps.any { "wren" in it.stated }, "heartbeats while the audio keeps Wren running")
    }

    @Test
    fun `T-A11-18 Auk playing in the background stays listening`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("auk"))
        val auk = sim.drivers.getValue("auk")
        auk.front(false)
        assertTrue(sim.follows.getValue("auk").playing)
        assertFalse(auk.held)
        val steps = sim.moments(45_000)
        holds(steps)
        assertTrue(sim.follows.getValue("auk").playing)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
    }

    @Test
    fun `T-A11-18 Kit playing in the background takes the Camp over once Wren stops without a word`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("kit"))
        val kit = sim.drivers.getValue("kit")
        kit.front(false)
        assertTrue(sim.follows.getValue("kit").playing)
        assertFalse(kit.held)
        val heard = wrenStopsAfterState(sim)
        val steps = sim.moments(Camp.HAND_OVER_MS + 15_000)
        holds(steps)
        assertTrue(steps.first { "kit" in it.hosting }.at > heard + Camp.HAND_OVER_MS - 1_000, "no take-over before HAND_OVER_MS of quiet")
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
    }

    @Test
    fun `T-A11-18 Wren held in the background keeps hosting up to the cap`() = runTest {
        val sim = held(listOf("kit", "auk"))
        assertTrue(sim.drivers.getValue("wren").held)
        val steps = sim.moments(2 * 60_000)
        holds(steps)
        assertTrue(sim.drivers.getValue("wren").held, "short of the cap")
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(steps.any { "wren" in it.stated }, "heartbeats while held")
    }

    @Test
    fun `T-A11-18 Auk held in the background leaves Wren hosting`() = runTest(timeout = 180.seconds) {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("auk"))
        wait(dryMs)
        sim.drivers.getValue("auk").front(false)
        assertTrue(sim.drivers.getValue("auk").held, "the song run dry, locked")
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        val steps = sim.moments(60_000)
        holds(steps)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(sim.drivers.getValue("auk").held, "short of the cap")
    }

    @Test
    fun `T-A11-18 Kit held in the background takes the Camp over once Wren stops without a word`() = runTest(timeout = 180.seconds) {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("kit"))
        wait(dryMs)
        val kit = sim.drivers.getValue("kit")
        kit.front(false)
        assertTrue(kit.held)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        val held = sim.moments(60_000)
        assertTrue(kit.held)
        sim.net.freeze("wren")
        val over = sim.moments(Camp.HAND_OVER_MS + 15_000)
        holds(held + over)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertTrue(kit.held)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
    }

    @Test
    fun `T-A11-18 Wren at the cap hands the Camp to Kit who is listening`() = runTest(timeout = 240.seconds) {
        val sim = held(listOf("kit", "auk"))
        val steps = sim.moments(CampDriver.HOLD_CAP_MS + 30_000)
        holds(steps)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        assertTrue(sim.follows.getValue("kit").playing, "the Camp's song plays on")
    }

    @Test
    fun `T-A11-18 Auk at the cap leaves and Wren keeps hosting`() = runTest(timeout = 240.seconds) {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("auk"))
        wait(dryMs)
        sim.drivers.getValue("auk").front(false)
        assertTrue(sim.drivers.getValue("auk").held)
        val steps = sim.moments(CampDriver.HOLD_CAP_MS + 5_000)
        holds(steps)
        assertEquals(CampPhase.LEFT, sim["auk"].view.phase)
        assertEquals(listOf("auk"), sim.net.signals(CampSignalType.LEAVE).map { it.from })
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        assertEquals(listOf("kit"), sim.net.states("kit").last().members.map { it.name }, "auk gone from wren's list")
    }

    @Test
    fun `T-A11-18 Kit at the cap leaves and the next member is first while Wren keeps hosting`() = runTest(timeout = 240.seconds) {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("kit"))
        wait(dryMs)
        sim.drivers.getValue("kit").front(false)
        assertTrue(sim.drivers.getValue("kit").held)
        val steps = sim.moments(CampDriver.HOLD_CAP_MS + 5_000)
        holds(steps)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.LEAVE).map { it.from })
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        assertEquals(listOf("auk"), sim.net.states("auk").last().members.map { it.name }, "auk first now")
    }

    @Test
    fun `T-A11-18 Wren suspended without a word is hosting again for no one until Kit's invite`() = runTest(timeout = 180.seconds) {
        // Back past GONE_MS it ends locally instead: CampTest's T-A11-14 and the T-A11-17 host-back tests pin that branch.
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"))
        sim.net.freeze("wren")
        val steps = sim.moments(Camp.HAND_OVER_MS + 15_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        val sent = sim.net.sent.size
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        val back = sim.moments(10_000)
        holds(steps + back)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase, "Kit's invite, after Wren's own sync")
        assertTrue(sim.net.sent.drop(sent).none { it.from == "wren" && it.message is Message.CampState }, "nothing as host before that")
    }

    @Test
    fun `T-A11-18 Auk suspended without a word follows Wren again and back past GONE_MS ends on the stale state it finds`() = runTest(timeout = 240.seconds) {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("auk"))
        sim.net.freeze("auk")
        val held = sim.moments(30_000)
        holds(held)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        sim.net.thaw("auk", awakeMs = 0)
        sim["auk"].camp.resumed()
        val followed = sim.moments(10_000)
        holds(followed)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        // The host's last state waits in Auk's mailbox, then the host is out of reach and kit's states never reach Auk: F-26
        // dates that state by the server's clock, GONE_MS old, where a plain read would take it as news and listen on.
        sim.net.freeze("auk")
        sim["wren"].camp.changed(player = false)
        val last = sim.moments(2_000)
        sim["kit"].link.failStates["f-auk"] = 1_000
        sim["wren"].link.online = false
        val aged = sim.moments(Camp.GONE_MS + 15_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase, "Kit, first and running, takes the Camp over")
        val sent = sim.net.sent.size
        sim.net.thaw("auk", awakeMs = 0)
        sim["auk"].camp.resumed()
        val back = sim.moments(10_000)
        holds(held + followed + last + aged + back)
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase, "past GONE_MS, here alone")
        assertTrue(sim.net.sent.drop(sent).none { it.from == "auk" && it.message is Message.CampState }, "no take-over")
    }

    @Test
    fun `T-A11-18 Kit suspended without a word and Wren stopped too leaves Auk with nobody hosting until GONE_MS and R20 as on Android`() = runTest(timeout = 240.seconds) {
        // State table 2c, suspended row, first member: "The host while it runs. If the host stops too: R20."
        val sim = camped(listOf("kit", "auk"), iphones = setOf("kit"))
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        // The quiet clock starts at this state, as T-A11-9 does, so the end is GONE_MS from it.
        sim["wren"].camp.changed(player = false)
        wait(1_000)
        sim.net.freeze("wren")
        sim.net.freeze("kit")
        val until = sim.moments(Camp.GONE_MS - 2_000)
        assertTrue(until.all { it.hosting.isEmpty() }, "nobody hosting")
        assertTrue(until.all { "auk" in it.listening }, "Auk listening until GONE_MS")
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        assertTrue(sim["kit"].view.phase != CampPhase.HOSTING, "Kit frozen, so not hosting")
        val over = sim.moments(4_000)
        assertTrue(over.all { it.hosting.isEmpty() }, "nobody hosting")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase, "then Auk ended")
        assertTrue(sim["kit"].link.frozen.value)
        assertTrue(sim["kit"].view.phase != CampPhase.HOSTING, "Kit never hosting while frozen")
        // Back, F-26 never revives the Camp.
        val sent = sim.net.sent.size
        sim.net.thaw("kit", awakeMs = 0)
        sim["kit"].camp.resumed()
        val back = sim.moments(10_000)
        assertTrue(back.none { "kit" in it.hosting }, "kit never hosts back")
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase)
        assertTrue(sim.net.sent.drop(sent).none { it.from == "kit" && it.message is Message.CampState }, "kit posts no state")
    }

    @Test
    fun `T-A11-18 callee half Wren's long hold on a live Camp hands it over through handOver while the phone runs`() = runTest {
        val sim = held(listOf("kit", "auk"))
        // H-d's caller (I3) runs Rule D at the long hold's start, with no step 0, before F-20 (state table 2b E26); this pins
        // only what handOver does then (build-plan 4.5, I3).
        val hand = launch { assertTrue(sim["wren"].camp.handOver()) }
        val steps = sim.moments(20_000)
        holds(steps)
        assertTrue(hand.isCompleted, "Rule D finished before any suspension")
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
    }

    @Test
    fun `T-A11-18 callee half Wren's long hold on a silent Camp ends it through end whenIdle and hands nothing`() = runTest(timeout = 180.seconds) {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"))
        val dry = sim.moments(dryMs)
        // The caller's read (I3): silent for everyone, so end(whenIdle = true) and no handOver (state table 2c, Rule D).
        assertTrue(sim["wren"].camp.silentForAll())
        sim["wren"].camp.end(whenIdle = true)
        val steps = sim.moments(10_000)
        holds(dry + steps)
        listOf("wren", "kit", "auk").forEach { assertEquals(CampPhase.ENDED, sim[it].view.phase, it) }
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty(), "nothing handed")
    }

    @Test
    fun `T-A11-18 callee half E19 in S8 Wren hands the Camp over through handOver`() = runTest {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("wren"))
        sim.drivers.getValue("wren").front(false)
        assertTrue(sim.follows.getValue("wren").playing, "the call caught the Camp playing")
        // E19's caller (I3, I5) makes the call, the same hand-over H-d uses, with no step 0 (state table 2c); this pins the callee.
        val hand = launch { assertTrue(sim["wren"].camp.handOver()) }
        val steps = sim.moments(20_000)
        holds(steps)
        assertTrue(hand.isCompleted)
        assertEquals(listOf("kit"), sim.net.signals(CampSignalType.HAND_OVER).map { it.to })
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals(CampPhase.INVITED, sim["wren"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
    }

    @Test
    fun `T-A11-18 Kit took the Camp over while held and runs Rule D 15 minutes after that and not at once`() = runTest(timeout = 240.seconds) {
        val sim = camped(listOf("kit", "auk"), iphones = setOf("kit"))
        val dry = sim.moments(dryMs)
        val kit = sim.drivers.getValue("kit")
        kit.front(false)
        assertTrue(kit.held, "held, the song run dry")
        // Five seconds of the old hold are left once the take-over's minute has passed.
        val almost = sim.moments(CampDriver.HOLD_CAP_MS - Camp.HAND_OVER_MS - 5_000)
        assertTrue(kit.held)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        sim.net.freeze("wren")
        val over = sim.moments(Camp.HAND_OVER_MS + 10_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertTrue(kit.held, "not at once: a take-over starts a new hold")
        val took = over.first { "kit" in it.hosting }.at
        val rest = sim.moments(took + CampDriver.HOLD_CAP_MS - 1_000 - currentTime)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        assertTrue(kit.held)
        assertTrue(sim.net.sent.none { it.from == "kit" && ((it.message as? Message.CampState)?.ended == true || (it.message as? Message.CampSignal)?.type == CampSignalType.END) }, "no Rule D before the new hold's cap")
        // At its cap the dry Camp is silent for everyone: Rule D reads again once a state post since the cap was answered,
        // then ends it (state table 2c, cap row); a held taker is silent only in such a Camp, so this is its hand-over-free arm.
        val cap = sim.moments(60_000)
        holds(dry + almost + over + rest + cap)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase, "Rule D at the cap, 15 minutes after the take-over")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
        assertTrue(sim.net.sent.any { it.from == "kit" && it.to == "auk" && (it.message as? Message.CampState)?.ended == true }, "by kit's ended state")
        assertTrue(sim.net.signals(CampSignalType.HAND_OVER).isEmpty())
    }
}
