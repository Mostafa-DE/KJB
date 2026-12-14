package app.lyrify.huddle

import app.lyrify.huddle.CampSim.Companion.camped
import app.lyrify.huddle.CampSim.Companion.wait
import app.lyrify.player.CampDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Design.md 13, row A11 (A11b): the Camp simulation through a freeze (T-A11-21) and a phone's hold back from a suspension
 * (T-A11-22), on the JVM and on the iOS simulator.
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
        val sim = camped(iphones = setOf("wren"))
        val wren = sim.drivers.getValue("wren")
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(2_000)
        wren.front(false)
        wait(CampDriver.HOLD_CAP_MS + 60_000)
        assertFalse(wren.held)
        sim.net.freeze("wren")
        wait(20_000)
        sim.net.thaw("wren", awakeMs = 0)
        sim["wren"].camp.resumed()
        wren.resumed()
        wait(60_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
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
}
