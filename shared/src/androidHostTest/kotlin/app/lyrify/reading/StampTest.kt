package app.lyrify.reading

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/** 13.2's clock and order, on Wren's phone and tablet (lyrify-bench handoff/readalong/reader-design-r12a.md 13.8). */
class StampTest {
    private val phone = ShelfId("0a".repeat(16))
    private val tablet = ShelfId("0b".repeat(16))
    private val book = ShelfId("b0".repeat(16))
    private var phoneNow = T0
    private var tabletNow = T0

    private fun record(device: ShelfId, at: Long) = ShelfRecord(book, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"), "title" to JsonPrimitive("Paper Lantern"), "removed" to JsonPrimitive(false))), mapOf("title" to Stamp(at, device), "removed" to Stamp(at, device)))

    private fun shelfOf(vararg records: ShelfRecord) = Shelf(records = records.associateBy { it.id })

    @Test
    fun `an edit after seeing a newer stamp wins`() {
        val phoneClock = ShelfClock(phone, T0, { phoneNow })
        // The tablet's clock runs five seconds ahead.
        val onTablet = shelfOf(record(tablet, T0 + 5_000).edited("title", JsonPrimitive("Tablet title"), Stamp(T0 + 5_000, tablet)))
        val onPhone = shelfOf(record(phone, T0)).mergedWith(onTablet).also { merged -> merged.stamps().forEach { phoneClock.saw(it.at) } }
        val edited = onPhone.edited(listOf(book), "title", JsonPrimitive("Phone title"), phoneClock)

        assertTrue(edited.records.getValue(book).stamps.getValue("title").at > T0 + 5_000)
        assertEquals("Phone title", edited.mergedWith(onTablet).records.getValue(book).title)
        assertEquals("Phone title", onTablet.mergedWith(edited).records.getValue(book).title)
    }

    @Test
    fun `a clock set back by hand loses nothing`() {
        val clock = ShelfClock(phone, T0, { phoneNow })
        val first = shelfOf(record(phone, T0)).edited(listOf(book), "title", JsonPrimitive("First"), clock)
            .moved(listOf(book), book, Place.Audio("audio:1", 60_000), clock)
        phoneNow = T0 - 2 * DAY_MS
        val second = first.edited(listOf(book), "title", JsonPrimitive("Second"), clock).moved(listOf(book), book, Place.Audio("audio:1", 90_000), clock)

        assertTrue(second.records.getValue(book).stamps.getValue("title") > first.records.getValue(book).stamps.getValue("title"))
        val place = second.places.getValue(book to phone)
        assertTrue(place.stamp > first.places.getValue(book to phone).stamp)
        assertTrue(place.savedAt!! > first.places.getValue(book to phone).savedAt!!)
        listOf(first.mergedWith(second), second.mergedWith(first)).forEach { merged ->
            assertEquals("Second", merged.records.getValue(book).title)
            assertEquals(Place.Audio("audio:1", 90_000), merged.groupPlace(listOf(book))?.place)
        }
    }

    @Test
    fun `a place of a kind this KJB does not know still counts for the next move's savedAt, never for the group's place`() {
        val clock = ShelfClock(phone, T0, { phoneNow })
        val far = Stamp(T0 + 60_000, tablet)
        val shelf = shelfOf(record(phone, T0))
            .added(DevicePlace(book, phone, Place.Audio("audio:1", 1_000), Stamp(T0 - 1_000, phone), true, T0, Stamp(T0 - 1_000, phone)))
            .added(DevicePlace(book, tablet, Place.Unknown(JsonObject(mapOf("type" to JsonPrimitive("spoken")))), far, true, far.at, far))
        assertEquals(Place.Audio("audio:1", 1_000), shelf.groupPlace(listOf(book))?.place)

        val turned = shelf.moved(listOf(book), book, Place.Audio("audio:1", 2_000), clock)
        assertTrue(turned.places.getValue(book to phone).savedAt!! > far)
        assertEquals(Place.Audio("audio:1", 2_000), turned.groupPlace(listOf(book))?.place)
    }

    @Test
    fun `a received stamp more than a day ahead does not raise this device's clock`() {
        val clock = ShelfClock(phone, T0 - 1, { phoneNow })
        clock.saw(T0 + YEAR_MS)

        assertEquals(T0 + DAY_MS, clock.highest)
        assertEquals(T0 + DAY_MS + 1, clock.next())
        // A stamp within the day is taken as it is.
        val near = ShelfClock(phone, T0 - 1, { phoneNow }).apply { saw(T0 + 5_000) }
        assertEquals(T0 + 5_001, near.next())
    }

    @Test
    fun `after receiving a removal stamped a year ahead, Undo on Wren's tablet wins on both devices and the clock is not raised, not even by the Undo's own stamp`() {
        val tabletClock = ShelfClock(tablet, T0, { tabletNow })
        // The phone's clock was a year ahead when Wren removed the book there.
        val onPhone = shelfOf(record(phone, T0).edited("removed", JsonPrimitive(true), Stamp(T0 + YEAR_MS, phone)))
        val received = shelfOf(record(tablet, T0)).mergedWith(onPhone).also { merged -> merged.stamps().forEach { tabletClock.saw(it.at) } }
        assertTrue(received.records.getValue(book).removed)

        val undone = received.edited(listOf(book), "removed", JsonPrimitive(false), tabletClock)

        assertFalse(undone.mergedWith(onPhone).records.getValue(book).removed)
        assertFalse(onPhone.mergedWith(undone).records.getValue(book).removed)
        assertEquals(T0 + YEAR_MS + 1, undone.records.getValue(book).stamps.getValue("removed").at)
        assertEquals(T0 + DAY_MS, tabletClock.highest)
    }

    @Test
    fun `two device ids that order differently as signed longs and as unsigned bytes, both devices pick the same winner`() {
        // As signed longs 0x80... is below 0x7f...; as unsigned bytes it is above, so 0x7f... is the lower id and wins a tie.
        val low = ShelfId("7f" + "ff".repeat(15))
        val high = ShelfId("80" + "00".repeat(15))
        assertTrue(java.lang.Long.parseUnsignedLong(high.hex.take(16), 16) < java.lang.Long.parseUnsignedLong(low.hex.take(16), 16))
        assertTrue(low < high)

        val fromLow = shelfOf(record(low, T0).edited("title", JsonPrimitive("Low"), Stamp(T0 + 1, low)))
        val fromHigh = shelfOf(record(high, T0).edited("title", JsonPrimitive("High"), Stamp(T0 + 1, high)))

        assertTrue(Stamp(T0 + 1, low) > Stamp(T0 + 1, high))
        assertEquals("Low", fromLow.mergedWith(fromHigh).records.getValue(book).title)
        assertEquals("Low", fromHigh.mergedWith(fromLow).records.getValue(book).title)
    }

    @Test
    fun `a device's row is born with its id`() {
        val random = SecureRandom()
        val row = ShelfDevice.born(random, "Wren's phone", "PHONE", T0)

        assertTrue(row.device.hex, Regex("[0-9a-f]{32}").matches(row.device.hex))
        assertEquals(Stamp(T0, row.device), row.stamp)
        assertEquals("Wren's phone", row.name)
        assertNotEquals(row.device, ShelfDevice.born(random, "Auk's tablet", "TABLET", T0).device)
    }

    @Test
    fun `Wren's phone and tablet each made a record for the same audiobook before sync, the tablet's place is stamped a day ahead, the phone's next turn, an Undo of the continue jump and a later turn each win on both devices, and the clock is not raised`() {
        listOf(ShelfId("01".repeat(16)) to ShelfId("02".repeat(16)), ShelfId("02".repeat(16)) to ShelfId("01".repeat(16))).forEach { (onPhone, onTablet) ->
            val clock = ShelfClock(phone, T0, { phoneNow })
            val keys = listOf("audio:1", "audio:2")
            val phoneShelf = audiobook(onPhone, keys).added(DevicePlace(onPhone, phone, Place.Audio("audio:1", 60_000), Stamp(T0 - 1_000, phone), true, T0 - 1_000, Stamp(T0 - 1_000, phone)))
            val far = T0 + DAY_MS + 60 * 60 * 1000L
            val tabletShelf = audiobook(onTablet, keys).added(DevicePlace(onTablet, tablet, Place.Audio("audio:2", 30_000), Stamp(far, tablet), true, far, Stamp(far, tablet)))
                .copy(devices = mapOf(tablet to ShelfDevice(tablet, "Wren's tablet", "TABLET", Stamp(T0, tablet))))
            val merged = phoneShelf.mergedWith(tabletShelf).autoWritten(emptySet(), clock).also { shelf -> shelf.stamps().forEach { clock.saw(it.at) } }
            val members = merged.identity().groupOf(onPhone)
            assertEquals(listOf(onPhone, onTablet).sorted(), members)
            val path = merged.placePath(members, setOf("audio:1"))
            val opened = merged.opened(members, phone, true)
            assertEquals("Wren's tablet", opened.from)
            assertEquals(Place.Audio("audio:1", 60_000), opened.undo)

            val turn = merged.moved(members, path, Place.Audio("audio:2", 31_000), clock)
            val undo = merged.moved(members, path, opened.undo!!, clock)
            val later = turn.moved(members, path, Place.Audio("audio:2", 90_000), clock)
            listOf(turn to Place.Audio("audio:2", 31_000), undo to Place.Audio("audio:1", 60_000), later to Place.Audio("audio:2", 90_000)).forEach { (shelf, place) ->
                assertEquals(place, shelf.mergedWith(tabletShelf).groupPlace(members)?.place)
                assertEquals(place, tabletShelf.mergedWith(shelf).groupPlace(members)?.place)
            }
            assertEquals(T0 + DAY_MS, clock.highest)
        }
    }

    private fun audiobook(id: ShelfId, keys: List<String>) = Shelf(
        records = mapOf(id to ShelfRecord(id, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"))), emptyMap())),
        parts = keys.withIndex().associate { (index, key) -> (id to key) to RecordPart(id, key, JsonObject(mapOf("index" to JsonPrimitive(index), "length" to JsonPrimitive(600_000))), emptyMap()) },
    )

    private companion object {
        const val T0 = 1_800_000_000_000L
        const val YEAR_MS = 365 * DAY_MS
    }
}
