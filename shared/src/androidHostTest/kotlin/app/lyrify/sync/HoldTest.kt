package app.lyrify.sync

import app.lyrify.reading.DAY_MS
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The hold (plan 5.3, R1, O2-N6): an element stamped more than a day ahead waits on every device, unmerged and never
 * dropped, until the clock reaches it, and a rebuilt item carries it unchanged.
 */
class HoldTest {
    private val server = FakeSyncServer()
    private val rook: FakeDevice
    private val phone: FakeDevice
    private val tablet: FakeDevice
    private val ahead = T0 + 2 * DAY_MS

    init {
        wrens(server, 3).let { (rook, phone, tablet) ->
            this.rook = rook
            this.phone = phone
            this.tablet = tablet
        }
    }

    /** Rook's old phone, its clock 2 days fast, pushes one element stamped 2 days ahead and one stamped now. */
    private suspend fun pushedAhead() {
        // Sampled first, so its stamps are not provisional and keep the time they were given.
        assertEquals(SyncResult.SYNCED, rook.sync())
        rook.edit(bucket(1), "ahead", "from a fast clock", at = ahead)
        rook.edit(bucket(1), "today", "Paper Lantern")
        assertEquals(SyncResult.SYNCED, rook.sync())
    }

    @Test
    fun `a stamp 2 days ahead is held, then applied when the clock reaches it, on both devices`() = runTest {
        pushedAhead()
        listOf(phone, tablet).forEach { device ->
            assertEquals(SyncResult.SYNCED, device.sync())
            assertEquals("Paper Lantern", device.value(bucket(1), "today"))
            assertNull(device.value(bucket(1), "ahead"))
            assertEquals(setOf("ahead"), device.held.values.single().elements.keys)
        }
        server.now += 23 * HOUR_MS
        listOf(phone, tablet).forEach { device ->
            assertEquals(SyncResult.SYNCED, device.sync())
            assertNull(device.value(bucket(1), "ahead"))
        }
        server.now += HOUR_MS
        listOf(phone, tablet).forEach { device ->
            assertEquals(SyncResult.SYNCED, device.sync())
            assertEquals("from a fast clock", device.value(bucket(1), "ahead"))
            assertTrue(device.held.isEmpty())
        }
    }

    @Test
    fun `a stamp less than a day ahead is applied at once`() = runTest {
        assertEquals(SyncResult.SYNCED, rook.sync())
        rook.edit(bucket(1), "soon", "Harbour Glass", at = T0 + DAY_MS - 1)
        assertEquals(SyncResult.SYNCED, rook.sync())
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals("Harbour Glass", phone.value(bucket(1), "soon"))
        assertTrue(phone.held.isEmpty())
    }

    @Test
    fun `a local edit in the same bucket pushes the held element unchanged, so a later device gets it too`() = runTest {
        pushedAhead()
        val sent = rook.library.getValue(bucket(1).toByteString()).getValue("ahead")
        assertEquals(SyncResult.SYNCED, phone.sync())
        phone.edit(bucket(1), "mine", "Kit's mix")
        assertEquals(SyncResult.SYNCED, phone.sync())
        val row = server.rows.values.single()
        val payload = SyncCodec.open(CODE_KEYS, SyncItem(row.id, row.kind, row.keyVersion, row.blob))!!.payload.decodeToString()
        val elements = Json.parseToJsonElement(payload).jsonObject
        assertEquals(sent, elements["ahead"])
        assertEquals(setOf("ahead", "today", "mine"), elements.keys)
        assertNull(phone.value(bucket(1), "ahead"))
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals("Kit's mix", tablet.value(bucket(1), "mine"))
        assertEquals(setOf("ahead"), tablet.held.values.single().elements.keys)
        server.now += DAY_MS
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals("from a fast clock", tablet.value(bucket(1), "ahead"))
    }
}
