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
        sim.net.freeze("kit")
        wait(60_000)
        assertEquals(at, kit.positionMs, "its player stood while its process was frozen")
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
    fun `a phone back from a suspension that is not told it resumed counts the freeze toward its cap`() = runTest {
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
        assertFalse(kit.held, "18 minutes on its boot clock since its hold began")
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
    }
}
