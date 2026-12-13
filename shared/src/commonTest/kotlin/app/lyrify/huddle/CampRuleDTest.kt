package app.lyrify.huddle

import app.lyrify.huddle.CampSim.Companion.camped
import app.lyrify.huddle.CampSim.Companion.wait
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Design.md 13, row A11 (A11b): the Camp simulation through a freeze (T-A11-21),
 * on the JVM and on the iOS simulator.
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
}
