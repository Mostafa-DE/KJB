package app.lyrify.sync

import app.lyrify.reading.DAY_MS
import app.lyrify.reading.ShelfId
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
        assertEquals(elements, phone.sent.last().elements)
        assertNull(phone.value(bucket(1), "ahead"))
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals("Kit's mix", tablet.value(bucket(1), "mine"))
        assertEquals(setOf("ahead"), tablet.held.values.single().elements.keys)
        server.now += DAY_MS
        assertEquals(SyncResult.SYNCED, tablet.sync())
        assertEquals("from a fast clock", tablet.value(bucket(1), "ahead"))
    }

    @Test
    fun `stamps at an element's own stamp fields are held when far ahead, however written, and stamps elsewhere are not`() = runTest {
        val year = T0 + 365 * DAY_MS
        val wren = "0".repeat(31) + "1"
        assertEquals(SyncResult.SYNCED, rook.sync())
        mapOf(
            "digits19" to """{"value":"a","stamp":"1000000000000000000:$wren"}""",
            "upper" to """{"value":"b","stamp":"$year:${"A".repeat(32)}"}""",
            "short" to """{"value":"c","stamp":"$year:${"a".repeat(31)}"}""",
            "unreadable" to """{"value":"d","stamp":"soon:$wren"}""",
            // A set kind never nests a stamp in a sub-object: a place is its own songState element (plan.md:537, :541).
            "nested" to """{"value":"e","stamp":"0:$wren","place":{"ms":5,"stamp":"$year:$wren"}}""",
            // `stamps` is a map of field stamps (ShelfStore.kt:458), never a list.
            "bookmarks" to """{"value":"f","stamps":["0:$wren","$year:$wren"]}""",
            // `saved_at` is ShelfStore's column; JSON keys are the model's names, mapped to columns (ShelfStore.kt:76-84).
            "saved" to """{"value":"g","stamp":"0:$wren","saved_at":"$year:$wren"}""",
            // A user may name an element `emptied` (a favourite folder); `emptied` is only an emptied chunk's payload (3.5).
            "emptied" to """{"value":"h","emptied":"$year:$wren"}""",
            "place" to """{"value":"i","stamp":"0:$wren","savedAt":"$year:$wren"}""",
            "ink" to """{"value":"j","deletedStamp":"$year:$wren"}""",
            // A place that never moved has no `savedAt` (Shelf.kt:121).
            "unmoved" to """{"value":"k","stamp":"0:$wren","savedAt":null}""",
        ).forEach { (key, element) -> rook.library.getOrPut(bucket(1).toByteString()) { LinkedHashMap() }[key] = Json.parseToJsonElement(element).jsonObject }
        rook.edit(bucket(1), "today", "Paper Lantern")
        assertEquals(SyncResult.SYNCED, rook.sync())
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals("Paper Lantern", phone.value(bucket(1), "today"))
        assertEquals(setOf("digits19", "upper", "short", "unreadable", "place", "ink"), phone.held.values.flatMap { it.elements.keys }.toSet())
        assertEquals(listOf("e", "f", "g", "h", "k"), listOf("nested", "bookmarks", "saved", "emptied", "unmoved").map { phone.value(bucket(1), it) })
    }

    @Test
    fun `user content named like a stamp field syncs and is never held`() = runTest {
        // Every caller names its whole-payload kinds; with none, every item is held per element.
        val kit = FakeDevice(server, ShelfId("%032x".format(9)), wholeKinds = emptySet())
        val collections = SyncCodec.info(0x23, ByteArray(16), ByteArray(5))
        val settings = SyncCodec.info(0x20, ByteArray(16), byteArrayOf(2))
        val names = listOf("stamp", "stamps", "saved_at", "savedAt", "deletedStamp", "emptied")
        names.forEach { rook.edit(bucket(1), it, "Kit's $it") }
        listOf("stamp", "emptied").forEach { rook.edit(collections, it, "FOLDER") }
        rook.edit(settings, "stamp", "dark")
        assertEquals(SyncResult.SYNCED, rook.sync())
        assertEquals(SyncResult.SYNCED, kit.sync())
        assertTrue(kit.held.isEmpty())
        assertEquals(names.map { "Kit's $it" }, names.map { kit.value(bucket(1), it) })
        assertEquals(listOf("FOLDER", "FOLDER"), listOf("stamp", "emptied").map { kit.value(collections, it) })
        assertEquals("dark", kit.value(settings, "stamp"))
    }

    @Test
    fun `songState keeps each place and bookmark in its own element, so their stamps are held and a note is not`() = runTest {
        val year = T0 + 365 * DAY_MS
        val wren = "0".repeat(31) + "1"
        val songState = SyncCodec.info(0x24, ByteArray(16), byteArrayOf(8, 1, 0, 0, 0))
        val song = "harbour glass|kjb test band|tide charts|54"
        mapOf(
            song to """{"ms":5000,"stamp":"$year:$wren"}""",
            "$song b1" to """{"id":"b1","ms":1000,"note":"chorus","addedAt":$T0,"deleted":false,"stamps":{"note":"$year:$wren","deleted":"0:$wren"}}""",
            "$song b2" to """{"id":"b2","ms":2000,"note":"stamp","addedAt":$T0,"deleted":false,"stamps":{"note":"0:$wren","deleted":"0:$wren"}}""",
        ).forEach { (key, element) -> rook.library.getOrPut(songState.toByteString()) { LinkedHashMap() }[key] = Json.parseToJsonElement(element).jsonObject }
        rook.dirty += songState.toByteString()
        assertEquals(SyncResult.SYNCED, rook.sync())
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(setOf(song, "$song b1"), phone.held.values.flatMap { it.elements.keys }.toSet())
        assertEquals(setOf("$song b2"), phone.library.getValue(songState.toByteString()).keys)
    }

    @Test
    fun `a settings group with one setting a year ahead is held whole`() = runTest {
        val display = SyncCodec.info(0x20, ByteArray(16), byteArrayOf(6))
        val wren = "0".repeat(31) + "1"
        server.stored(display, SyncCodec.plaintext(display, """{"theme":{"value":"dark","stamp":"${T0 + 365 * DAY_MS}:$wren"},"pureBlack":{"value":"true","stamp":"0:$wren"}}""".encodeToByteArray()))
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(setOf("theme", "pureBlack"), phone.held.values.flatMap { it.elements.keys }.toSet())
        assertTrue(phone.library[display.toByteString()].isNullOrEmpty())
    }

    @Test
    fun `a settings group whose stamps are all fine is applied, a stamp deeper than its settings never read`() = runTest {
        val display = SyncCodec.info(0x20, ByteArray(16), byteArrayOf(6))
        val wren = "0".repeat(31) + "1"
        // Stamps sit at the root or one level down in a whole kind (plan 3.5, "Where stamps sit").
        server.stored(display, SyncCodec.plaintext(display, """{"theme":{"value":{"stamp":"${T0 + 365 * DAY_MS}:$wren"},"stamp":"0:$wren"},"pureBlack":{"value":"true","stamp":"0:$wren"}}""".encodeToByteArray()))
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertTrue(phone.held.isEmpty())
        assertEquals("true", phone.value(display, "pureBlack"))
        assertEquals(setOf("theme", "pureBlack"), phone.library.getValue(display.toByteString()).keys)
    }

    @Test
    fun `an emptied playlist chunk stamped a year ahead is held whole`() = runTest {
        val chunk = SyncCodec.info(0x21, ByteArray(16), byteArrayOf(1, 0, 0, 0, 0))
        server.stored(chunk, SyncCodec.plaintext(chunk, """{"emptied":"${T0 + 365 * DAY_MS}:${"0".repeat(31)}1"}""".encodeToByteArray()))
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(setOf("emptied"), phone.held.values.flatMap { it.elements.keys }.toSet())
        assertTrue(phone.library[chunk.toByteString()].isNullOrEmpty())
    }

    @Test
    fun `a playlist manifest with its stamps map a year ahead is held whole, its fields with it`() = runTest {
        val record = SyncCodec.info(0x21, ByteArray(16), byteArrayOf(0, 0, 0, 0, 0))
        server.stored(record, SyncCodec.plaintext(record, """{"name":"Harbour Glass","stamps":{"name":"${T0 + 365 * DAY_MS}:${"0".repeat(31)}1"}}""".encodeToByteArray()))
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(setOf("name", "stamps"), phone.held.values.flatMap { it.elements.keys }.toSet())
        assertTrue(phone.library[record.toByteString()].isNullOrEmpty())
    }

    @Test
    fun `a playlist manifest stamped a year ahead is held whole`() = runTest {
        val manifest = SyncCodec.info(0x21, ByteArray(16), byteArrayOf(0, 0, 0, 0, 0))
        server.stored(manifest, SyncCodec.plaintext(manifest, """{"name":"Rook's road trip","stamp":"${T0 + 365 * DAY_MS}:${"0".repeat(31)}1"}""".encodeToByteArray()))
        assertEquals(SyncResult.SYNCED, phone.sync())
        assertEquals(setOf("name", "stamp"), phone.held.values.flatMap { it.elements.keys }.toSet())
        assertTrue(phone.library[manifest.toByteString()].isNullOrEmpty())
    }

    @Test
    fun `after a reboot with no sample the hold counts from the last good server time, not a wall clock a year ahead`() = runTest {
        assertEquals(SyncResult.SYNCED, phone.sync())
        phone.reboot()
        phone.wallSkew = 365 * DAY_MS
        phone.sample = { null }
        pushedAhead()
        phone.sync()
        assertNull(phone.value(bucket(1), "ahead"))
        assertEquals(setOf("ahead"), phone.held.values.single().elements.keys)
    }

    @Test
    fun `a device that never had a good sample holds every stamped element`() = runTest {
        phone.wallSkew = 365 * DAY_MS
        phone.sample = { null }
        assertEquals(SyncResult.SYNCED, rook.sync())
        rook.edit(bucket(1), "today", "Paper Lantern")
        assertEquals(SyncResult.SYNCED, rook.sync())
        phone.sync()
        assertNull(phone.value(bucket(1), "today"))
        assertEquals(setOf("today"), phone.held.values.single().elements.keys)
    }
}
