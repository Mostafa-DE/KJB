package app.lyrify.reading

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 13.3's removal and 13.7's merge rules (lyrify-bench handoff/readalong/reader-design-r12a.md 13.8), on Wren's and Auk's phones and tablets. */
class MergeTest {
    private var now = T0
    private val phoneClock = ShelfClock(PHONE, T0, { now })
    private val tabletClock = ShelfClock(TABLET, T0, { now })

    /** Both orders and once more: one result, and merging it again changes nothing. */
    private fun merged(a: Shelf, b: Shelf): Shelf {
        val ab = a.mergedWith(b)
        assertEquals(ab, b.mergedWith(a))
        assertEquals(ab, ab.mergedWith(a).mergedWith(b))
        return ab
    }

    @Test
    fun `Wren removes a book on the phone and puts it back on the tablet, it is on both shelves in either order, and removing it again works`() {
        val start = shelfOf(BOOK)
        val removed = start.edited(listOf(BOOK), "removed", JsonPrimitive(true), phoneClock)
        now += 60_000
        val tablet = merged(start, removed)
        assertTrue(tablet.shownRemoved(BOOK))
        val putBack = tablet.edited(listOf(BOOK), "removed", JsonPrimitive(false), tabletClock)

        assertFalse(merged(removed, putBack).shownRemoved(BOOK))
        now += 60_000
        val again = merged(removed, putBack).edited(listOf(BOOK), "removed", JsonPrimitive(true), phoneClock)
        assertTrue(merged(again, putBack).shownRemoved(BOOK))
    }

    @Test
    fun `Auk's tablet back after 7 months does not bring back a highlight deleted in month 1`() {
        val highlight = Annotation(NOTE, BOOK, JsonObject(mapOf("kind" to JsonPrimitive("HIGHLIGHT"), "note" to JsonPrimitive("the harbour at dusk"), "deleted" to JsonPrimitive(false))), mapOf("note" to Stamp(T0, PHONE), "deleted" to Stamp(T0, PHONE)))
        val both = shelfOf(BOOK).copy(annotations = mapOf(NOTE to highlight))
        now = T0 + 30 * DAY_MS
        val deleted = both.copy(annotations = mapOf(NOTE to highlight.edited("deleted", JsonPrimitive(true), phoneClock.past(phoneClock.next(), highlight.stamps["deleted"]))))
        now = T0 + 210 * DAY_MS

        assertEquals(listOf(NOTE), both.annotationsOf(listOf(BOOK)).map { it.id })
        val back = merged(deleted, both)
        assertEquals(emptyList<Annotation>(), back.annotationsOf(listOf(BOOK)))
        assertTrue(back.annotations.getValue(NOTE).deleted)
    }

    @Test
    fun `one erase undone on both devices shows one stroke`() {
        val stroke = InkStroke(STROKE, BOOK, 3, T0, "AQID", deleted = false, deletedStamp = Stamp(T0, PHONE))
        val drawn = shelfOf(BOOK).copy(ink = mapOf(STROKE to stroke))
        now += 1_000
        val erased = drawn.copy(ink = mapOf(STROKE to stroke.copy(deleted = true, deletedStamp = phoneClock.past(phoneClock.next(), stroke.deletedStamp))))
        val onTablet = merged(drawn, erased)
        now += 1_000
        val undoneOnPhone = erased.copy(ink = mapOf(STROKE to stroke.copy(deleted = false, deletedStamp = phoneClock.past(phoneClock.next(), erased.ink.getValue(STROKE).deletedStamp))))
        val undoneOnTablet = onTablet.copy(ink = mapOf(STROKE to stroke.copy(deleted = false, deletedStamp = tabletClock.past(tabletClock.next(), onTablet.ink.getValue(STROKE).deletedStamp))))

        assertEquals(listOf(STROKE), merged(undoneOnPhone, undoneOnTablet).strokesOf(listOf(BOOK)).map { it.id })
    }

    @Test
    fun `a tombstoned key filters at read time and the merge output has no write from it`() {
        val shelf = shelfOf(BOOK, "audio:1", "audio:2")
        val tomb = Shelf(tombstones = listOf("audio:1", "audio:2").associateWith { RecordTombstone(it, true, Stamp(T0 + 5, TABLET)) })
        val both = merged(shelf, tomb)

        assertTrue(both.shownRemoved(BOOK))
        assertEquals(shelf.records, both.records)
        assertEquals(shelf.parts, both.parts)
        // Undo on the phone: the tombstone says not removed with a newer stamp, and the record shows again.
        val undone = Shelf(tombstones = listOf("audio:1", "audio:2").associateWith { RecordTombstone(it, false, Stamp(T0 + 6, PHONE)) })
        assertFalse(merged(both, undone).shownRemoved(BOOK))
        // One key still live keeps the record.
        assertFalse(merged(shelf, Shelf(tombstones = mapOf("audio:1" to RecordTombstone("audio:1", true, Stamp(T0 + 5, TABLET))))).shownRemoved(BOOK))
    }

    @Test
    fun `Wren's phone and tablet edit offline, then merge the same way in either order, for every row`() {
        val start = shelfOf(BOOK, "audio:1").copy(
            annotations = mapOf(NOTE to Annotation(NOTE, BOOK, JsonObject(mapOf("kind" to JsonPrimitive("NOTE"), "note" to JsonPrimitive("first"), "colour" to JsonPrimitive("amber"), "deleted" to JsonPrimitive(false))), mapOf("note" to Stamp(T0, PHONE), "colour" to Stamp(T0, PHONE), "deleted" to Stamp(T0, PHONE)))),
            ink = mapOf(STROKE to InkStroke(STROKE, BOOK, 1, T0, "AQID", false, Stamp(T0, PHONE))),
            sessions = mapOf(SESSION to ReadSession(SESSION, BOOK, PHONE, T0, T0 + 60_000, 60_000, fromMs = 0, toMs = 60_000, stamp = Stamp(T0, PHONE))),
            tombstones = mapOf("audio:9" to RecordTombstone("audio:9", true, Stamp(T0, PHONE))),
            aliases = mapOf("bytes:1" to KeyAlias("bytes:1", "audio:1", Stamp(T0, PHONE))),
            devices = mapOf(PHONE to ShelfDevice(PHONE, "Wren's phone", "PHONE", Stamp(T0, PHONE)), TABLET to ShelfDevice(TABLET, "Wren's tablet", "TABLET", Stamp(T0, TABLET))),
            places = mapOf((BOOK to PHONE) to DevicePlace(BOOK, PHONE, Place.Audio("audio:1", 10), Stamp(T0, PHONE), true, T0, Stamp(T0, PHONE))),
        )
        now += 1_000
        val phone = start.edited(listOf(BOOK), "title", JsonPrimitive("Phone title"), phoneClock).copy(
            annotations = start.annotations.mapValues { it.value.edited("colour", JsonPrimitive("rose"), Stamp(T0 + 1_000, PHONE)) },
            sessions = start.sessions.mapValues { it.value.copy(end = T0 + 120_000, activeMs = 120_000, toMs = 120_000, stamp = Stamp(T0 + 1_000, PHONE)) },
            devices = start.devices + (PHONE to start.devices.getValue(PHONE).copy(name = "Wren's red phone", stamp = Stamp(T0 + 1_000, PHONE))),
        ).moved(listOf(BOOK), PHONE, BOOK, Place.Audio("audio:1", 20), phoneClock)
        now += 1_000
        val tablet = start.edited(listOf(BOOK), "author", JsonPrimitive("Kit Calloway"), tabletClock).copy(
            annotations = start.annotations.mapValues { it.value.edited("note", JsonPrimitive("second"), Stamp(T0 + 2_000, TABLET)) },
            ink = start.ink.mapValues { it.value.copy(deleted = true, deletedStamp = Stamp(T0 + 2_000, TABLET)) },
            tombstones = start.tombstones.mapValues { it.value.copy(removed = false, stamp = Stamp(T0 + 2_000, TABLET)) },
            aliases = start.aliases.mapValues { it.value.copy(stamp = Stamp(T0 + 2_000, TABLET)) },
            parts = start.parts.mapValues { it.value.edited("title", JsonPrimitive("Chapter One"), Stamp(T0 + 2_000, TABLET)) },
        )

        val both = merged(phone, tablet)
        val record = both.records.getValue(BOOK)
        assertEquals("Phone title", record.title)
        assertEquals("Kit Calloway", record.fields.getValue("author").let { (it as JsonPrimitive).content })
        val note = both.annotations.getValue(NOTE)
        assertEquals("second", note.note)
        assertEquals("rose", note.colour)
        assertTrue(both.ink.getValue(STROKE).deleted)
        assertEquals(T0 + 120_000, both.sessions.getValue(SESSION).end)
        assertFalse(both.tombstones.getValue("audio:9").removed)
        assertEquals(Stamp(T0 + 2_000, TABLET), both.aliases.getValue("bytes:1").stamp)
        assertEquals("Wren's red phone", both.devices.getValue(PHONE).name)
        assertEquals("Chapter One", both.parts.getValue(BOOK to "audio:1").title)
        assertEquals(Place.Audio("audio:1", 20), both.groupPlace(listOf(BOOK))?.place)
    }

    @Test
    fun `a part added on the phone and another on the tablet both survive`() {
        val start = shelfOf(BOOK, "audio:1")
        val phone = start.copy(parts = start.parts + part(BOOK, "audio:2", 1, 600_000))
        val tablet = start.copy(parts = start.parts + part(BOOK, "audio:3", 2, 700_000))

        assertEquals(setOf("audio:1", "audio:2", "audio:3"), merged(phone, tablet).parts.values.map { it.key }.toSet())
    }

    @Test
    fun `two offline title edits of one part, the newer wins on both`() {
        val start = shelfOf(BOOK, "audio:1")
        now += 1_000
        val phone = start.copy(parts = start.parts.mapValues { it.value.edited("title", JsonPrimitive("Prologue"), phoneClock.past(phoneClock.next(), it.value.stamps["title"])) })
        now += 1_000
        val tablet = start.copy(parts = start.parts.mapValues { it.value.edited("title", JsonPrimitive("Opening"), tabletClock.past(tabletClock.next(), it.value.stamps["title"])) })

        assertEquals("Opening", merged(phone, tablet).parts.getValue(BOOK to "audio:1").title)
    }

    @Test
    fun `a device on newer models adds a layer and the older one keeps both`() {
        val older = Shelf(textHashes = setOf(TextHash("sha:1", "text:pdfbox-2.0.27.0:f1", "h1", 4_000)))
        val newer = older.copy(textHashes = older.textHashes + TextHash("sha:1", "ocr:pp5:pdfbox-2.0.27.0:r1:f1", "h2", 4_100))

        assertEquals(newer.textHashes, merged(older, newer).textHashes)
    }

    private fun shelfOf(id: ShelfId, vararg keys: String) = Shelf(
        records = mapOf(id to ShelfRecord(id, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"), "title" to JsonPrimitive("Paper Lantern"), "removed" to JsonPrimitive(false))), mapOf("title" to Stamp(T0, PHONE), "removed" to Stamp(T0, PHONE)))),
        parts = keys.withIndex().associate { (index, key) -> part(id, key, index.toLong(), 600_000) },
    )

    private fun part(id: ShelfId, key: String, index: Long, length: Long) =
        (id to key) to RecordPart(id, key, JsonObject(mapOf("index" to JsonPrimitive(index), "length" to JsonPrimitive(length), "size" to JsonPrimitive(1_000_000))), mapOf("index" to Stamp(T0, PHONE)))

    private companion object {
        const val T0 = 1_800_000_000_000L
        val PHONE = ShelfId("a1".repeat(16))
        val TABLET = ShelfId("a3".repeat(16))
        val BOOK = ShelfId("b0".repeat(16))
        val NOTE = ShelfId("c0".repeat(16))
        val STROKE = ShelfId("d0".repeat(16))
        val SESSION = ShelfId("e0".repeat(16))
    }
}
