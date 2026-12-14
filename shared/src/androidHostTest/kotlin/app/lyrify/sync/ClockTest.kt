package app.lyrify.sync

import app.lyrify.huddle.ClockSample
import app.lyrify.reading.DAY_MS
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The clock sync stamps by (draft 7, plan 5.1, 5.3): the server's time plus the monotonic clock, provisional stamps
 * after an offline reboot re-stamped from their own write's wall clock, and samples more than a day off refused.
 */
class ClockTest {
    private val server = FakeSyncServer()
    private val phone: FakeDevice
    private val tablet: FakeDevice

    init {
        wrens(server, 2).let { (phone, tablet) ->
            this.phone = phone
            this.tablet = tablet
        }
    }

    @Test
    fun `an edit an hour after an offline reboot, pushed the next day, keeps its write time and loses to the other phone's evening edit`() = runTest {
        // Wren's phone runs 12 hours slow; its sample says so.
        phone.wallSkew = -12 * HOUR_MS
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(SyncResult.SYNCED, tablet.sync())
        // Offline, its clock set right, it restarts; an hour later it edits, before any sample.
        phone.online = false
        phone.wallSkew = 0
        phone.reboot()
        server.now += HOUR_MS
        phone.edit(bucket(1), "theme", "dark")
        assertNotNull(phone.provisional.values.singleOrNull())
        // That evening the tablet edits the same setting.
        server.now = T0 + 11 * HOUR_MS
        tablet.edit(bucket(1), "theme", "light")
        assertEquals(SyncResult.SYNCED, tablet.sync())
        // The next day the phone is back.
        server.now = T0 + DAY_MS
        phone.online = true
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals("light", phone.value(bucket(1), "theme"))
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals("light", tablet.value(bucket(1), "theme"))
    }

    @Test
    fun `a re-stamped edit keeps its own write time when nothing newer exists`() = runTest {
        assertEquals(SyncResult.SYNCED, phone.sync())
        phone.online = false
        phone.reboot()
        server.now += HOUR_MS
        phone.edit(bucket(1), "theme", "dark")
        server.now += DAY_MS
        phone.online = true
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(T0 + HOUR_MS, FakeDevice.stampOf(phone.library.values.single().getValue("theme")).at)
        assertTrue(phone.provisional.isEmpty())
    }

    @Test
    fun `a first sample a year off is refused, and pushes wait until the clock is right`() = runTest {
        phone.wallSkew = -365 * DAY_MS
        phone.edit(bucket(1), "theme", "dark")
        assertEquals(SyncResult.CLOCK_OFF, phone.sync())
        assertTrue(phone.clock.off)
        assertEquals(1, server.pulls().size)
        assertEquals(0, server.pushes().size)
        phone.wallSkew = 0
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertFalse(phone.clock.off)
        assertEquals(1, server.pushes().size)
    }

    @Test
    fun `a sample a day off the last good one in the same boot is refused, and taken after a reboot`() = runTest {
        phone.wallSkew = -20 * HOUR_MS
        assertEquals(SyncResult.SYNCED, phone.sync())
        phone.wallSkew = 10 * HOUR_MS
        phone.edit(bucket(1), "theme", "dark")
        assertEquals(SyncResult.CLOCK_OFF, phone.sync())
        assertEquals(20 * HOUR_MS, phone.clock.state!!.offsetMs)
        phone.reboot()
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(-10 * HOUR_MS, phone.clock.state!!.offsetMs)
    }

    @Test
    fun `once sampled, a wall clock set by hand changes nothing, and after a reboot the last offset carries on`() = runTest {
        phone.wallSkew = 3 * HOUR_MS
        assertEquals(SyncResult.SYNCED, phone.sync())
        server.now += HOUR_MS
        phone.wallSkew = 9 * HOUR_MS
        assertEquals(server.now, phone.clock.now())
        phone.online = false
        phone.reboot()
        assertEquals(server.now + 6 * HOUR_MS, phone.clock.now())
        assertNotNull(phone.clock.provisional())
    }

    @Test
    fun `a sample whose round trip is over a second, or negative, is not taken`() = runTest {
        phone.edit(bucket(1), "theme", "dark")
        listOf(2_000_000_000L, -1L).forEach { trip ->
            phone.sample = { ClockSample(phone.ticks(), server.now.toDouble(), phone.ticks() + trip) }
            assertEquals(SyncResult.NO_ANSWER, phone.sync())
            assertNull(phone.clock.state)
        }
        assertEquals(0, server.pushes().size)
    }

    @Test
    fun `a stamp whose floor came from a sample a day ahead, re-stamped after one a day behind, is never past now`() = runTest {
        phone.sample = { ClockSample(phone.ticks(), (server.now + DAY_MS).toDouble(), phone.ticks()) }
        assertEquals(SyncResult.SYNCED, phone.sync())
        phone.online = false
        phone.reboot()
        server.now += HOUR_MS
        phone.edit(bucket(1), "theme", "dark")
        phone.edit(bucket(2), "font", "serif")
        phone.online = true
        phone.sample = { ClockSample(phone.ticks(), (server.now - DAY_MS).toDouble(), phone.ticks()) }
        assertEquals(SyncResult.SYNCED, phone.sync())
        val stamps = phone.sent.map { it.elements.values.single().jsonObject.getValue("stamp").jsonPrimitive.content.substringBefore(':').toLong() }
        assertEquals(2, stamps.size)
        assertTrue(stamps.all { it <= phone.clock.now() })
        assertEquals(1, phone.log.count { "past now" in it })
    }
}
