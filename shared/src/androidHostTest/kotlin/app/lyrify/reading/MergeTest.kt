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
        val stroke = InkStroke(STROKE, BOOK, 3, T0, byteArrayOf(1, 2, 3), deleted = false, deletedStamp = Stamp(T0, PHONE))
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
    fun `a tombstone on either side of a re-key hides the record whose part row has the other key`() {
        val alias = mapOf("audio:old" to KeyAlias("audio:old", "audio:new", Stamp(T0, PHONE)))
        listOf("audio:old" to "audio:new", "audio:new" to "audio:old").forEach { (held, removed) ->
            val shelf = book(A, held).copy(aliases = alias, tombstones = mapOf(removed to RecordTombstone(removed, true, Stamp(T0, PHONE))))
            assertTrue(held, shelf.shownRemoved(A))
        }
    }

    @Test
    fun `Wren's phone and tablet edit offline, then merge the same way in either order, for every row`() {
        val start = shelfOf(BOOK, "audio:1").copy(
            annotations = mapOf(NOTE to Annotation(NOTE, BOOK, JsonObject(mapOf("kind" to JsonPrimitive("NOTE"), "note" to JsonPrimitive("first"), "colour" to JsonPrimitive("amber"), "deleted" to JsonPrimitive(false))), mapOf("note" to Stamp(T0, PHONE), "colour" to Stamp(T0, PHONE), "deleted" to Stamp(T0, PHONE)))),
            ink = mapOf(STROKE to InkStroke(STROKE, BOOK, 1, T0, byteArrayOf(1, 2, 3), false, Stamp(T0, PHONE))),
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
        ).moved(listOf(BOOK), BOOK, Place.Audio("audio:1", 20), phoneClock)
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
    fun `a part with no length on either copy stays without one, and merging it with itself changes nothing`() {
        val lengthless = Shelf(parts = mapOf((A to "pdf:1") to RecordPart(A, "pdf:1", JsonObject(mapOf("index" to JsonPrimitive(0))), mapOf("index" to Stamp(T0, PHONE)))))
        assertEquals(lengthless, merged(lengthless, lengthless))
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

    @Test
    fun `Auk's two books sharing an intro part stay two records, in either order`() {
        val phone = book(A, "intro", "a1", "a2", "a3", "a4", "a5").autoWritten(emptySet(), phoneClock)
        val tablet = book(B, "intro", "b1", "b2", "b3", "b4", "b5").autoWritten(emptySet(), tabletClock)
        val both = merged(phone, tablet)

        assertEquals(both, both.autoWritten(emptySet(), phoneClock))
        assertEquals(listOf(A), both.identity().groupOf(A))
        assertEquals(listOf(B), both.identity().groupOf(B))
    }

    @Test
    fun `the phone auto-merges X with Y and the tablet, offline, X with Z (Y and Z different books), no merge and the book page asks, in either order`() {
        val x = book(A, "k1", "k2", "k3")
        val phone = x.mergedWith(book(B, "k1", "k2", "k3", "y1", "y2", "y3", "y4")).autoWritten(emptySet(), phoneClock)
        val tablet = x.mergedWith(book(C, "k1", "k2", "k3", "z1", "z2", "z3", "z4")).autoWritten(emptySet(), tabletClock)
        assertEquals(listOf(A, B), phone.identity().groupOf(A))
        val both = merged(phone, tablet)

        listOf(A, B, C).forEach { assertEquals(listOf(it), both.identity().groupOf(it)) }
        assertEquals(setOf(A, B, C), both.identity().asking)
    }

    @Test
    fun `Wren answers A same as B, B same as C, A not the same as C, nothing merges and the book page asks, in either order`() {
        val books = book(A, "a1").mergedWith(book(B, "b1")).mergedWith(book(C, "c1"))
        val phone = books.answered(A, B, true, phoneClock).answered(B, C, true, phoneClock)
        val tablet = books.answered(C, A, false, tabletClock)
        val both = merged(phone, tablet)

        listOf(A, B, C).forEach { assertEquals(listOf(it), both.identity().groupOf(it)) }
        assertEquals(setOf(A, B, C), both.identity().asking)
    }

    @Test
    fun `an offline auto-merge on the tablet plus Not the same book on the phone ends not the same, in either order, whatever the stamps`() {
        val books = book(A, "k1", "k2").mergedWith(book(B, "k1", "k2", "k3"))
        val phone = books.answered(A, B, false, phoneClock)
        now = T0 + 365 * DAY_MS
        val tablet = books.autoWritten(emptySet(), tabletClock)
        assertTrue(tablet.pairs.getValue(A to B).stamps.getValue("auto") > phone.pairs.getValue(A to B).stamps.getValue("answer"))
        val both = merged(phone, tablet)

        assertEquals(listOf(A), both.identity().groupOf(A))
        assertEquals(false, both.pairs.getValue(A to B).answer)
        assertTrue(both.pairs.getValue(A to B).auto)
    }

    @Test
    fun `two answers from the person, the newer stamp wins`() {
        val books = book(A, "a1").mergedWith(book(B, "b1"))
        val same = books.answered(A, B, true, phoneClock)
        now += 1_000
        val different = books.answered(B, A, false, tabletClock)
        assertEquals(listOf(A), merged(same, different).identity().groupOf(A))
        now += 1_000
        val sameAgain = merged(same, different).answered(A, B, true, phoneClock)
        assertEquals(listOf(A, B), merged(sameAgain, different).identity().groupOf(B))
    }

    @Test
    fun `a removal under a re-keyed part's old key and a later Undo under its new key show the book in either order, and the reverse stamps stay removed`() {
        val held = book(A, "audio:old").copy(aliases = mapOf("audio:old" to KeyAlias("audio:old", "audio:new", Stamp(T0, PHONE))))
        fun tombstone(key: String, removed: Boolean, at: Long) = held.copy(tombstones = mapOf(key to RecordTombstone(key, removed, Stamp(at, PHONE))))

        assertFalse(merged(tombstone("audio:old", true, T0), tombstone("audio:new", false, T0 + 1)).shownRemoved(A))
        assertTrue(merged(tombstone("audio:new", false, T0), tombstone("audio:old", true, T0 + 1)).shownRemoved(A))
    }

    @Test
    fun `a pair that arrives with its ids reversed merges with the stored one`() {
        val stored = Shelf(pairs = mapOf((A to B) to RecordPair(A, B, JsonObject(mapOf("answer" to JsonPrimitive(true))), mapOf("answer" to Stamp(T0, PHONE)))))
        val reversed = Shelf(pairs = mapOf((B to A) to RecordPair(B, A, JsonObject(mapOf("auto" to JsonPrimitive(true))), mapOf("auto" to Stamp(T0 + 1, TABLET)))))

        val both = merged(stored, reversed)
        assertEquals(listOf(A to B), both.pairs.keys.toList())
        assertEquals(A to B, both.pairs.getValue(A to B).let { it.a to it.b })
        assertEquals(true to true, both.pairs.getValue(A to B).let { it.answer to it.auto })
    }

    @Test
    fun `both devices making the same merge give one RecordPair`() {
        val books = book(A, "k1", "k2").mergedWith(book(B, "k1", "k2", "k3"))
        val both = merged(books.autoWritten(emptySet(), phoneClock), books.autoWritten(emptySet(), tabletClock))

        assertEquals(listOf(A to B), both.pairs.keys.toList())
        assertTrue(both.pairs.getValue(A to B).auto)
        assertEquals(listOf(A, B), both.identity().groupOf(B))
    }

    @Test
    fun `Wren's phone and tablet each made a record for the same 12-part audiobook before sync, one book with 12 parts, each part's longest length summed`() {
        val keys = (1..12).map { "audio:$it" }
        val phone = book(A, *keys.toTypedArray(), lengths = mapOf("audio:3" to 600_900))
        val tablet = book(B, *keys.toTypedArray(), lengths = mapOf("audio:8" to 600_700))
        val onPhone = phone.mergedWith(tablet).autoWritten(emptySet(), phoneClock)
        val onTablet = tablet.mergedWith(phone).autoWritten(emptySet(), tabletClock)
        val both = merged(onPhone, onTablet)

        val group = both.identity().groupOf(B)
        assertEquals(listOf(A, B), group)
        assertEquals(keys, both.groupParts(group).map { it.key })
        assertEquals(12 * 600_000L + 900 + 700, both.groupLength(group))
        assertTrue(both.groupLength(group) > both.groupLength(listOf(A)) && both.groupLength(group) > both.groupLength(listOf(B)))
    }

    @Test
    fun `a part whose length differs by 300 ms between the two devices shows the longer on both`() {
        val phone = book(A, "audio:1", lengths = mapOf("audio:1" to 600_300))
        val tablet = book(B, "audio:1").autoWritten(emptySet(), tabletClock)
        val both = merged(phone.mergedWith(book(B, "audio:1")).autoWritten(emptySet(), phoneClock), tablet.mergedWith(phone))

        assertEquals(listOf(600_300L), both.groupParts(both.identity().groupOf(A)).map { it.length })
    }

    @Test
    fun `a manual link with the not-here record's id lower, then higher, shows its bookmark and opens at its chapter 12, and These are different books splits it back exactly`() {
        listOf(A to B, B to A).forEach { (notHere, live) ->
            val bookmark = Annotation(NOTE, notHere, JsonObject(mapOf("kind" to JsonPrimitive("BOOKMARK"), "deleted" to JsonPrimitive(false))), mapOf("deleted" to Stamp(T0, PHONE)))
            val old = book(notHere, *(1..12).map { "old:$it" }.toTypedArray()).copy(annotations = mapOf(NOTE to bookmark))
                .added(DevicePlace(notHere, PHONE, Place.Audio("old:12", 30_000, 12), Stamp(T0, PHONE), false, T0, Stamp(T0, PHONE)))
            val shelf = old.mergedWith(book(live, *(1..12).map { "new:$it" }.toTypedArray()))
            val linked = shelf.answered(notHere, live, true, phoneClock)
            val group = linked.identity().groupOf(live)

            assertEquals(listOf(notHere, live).sorted(), group)
            assertEquals(listOf(NOTE), linked.annotationsOf(group).map { it.id })
            assertEquals(Place.Audio("old:12", 30_000, 12), linked.groupPlace(group)?.place)
            assertEquals(24, linked.groupParts(group).size)

            val split = linked.answered(live, notHere, false, phoneClock)
            assertEquals(listOf(notHere), split.identity().groupOf(notHere))
            assertEquals((1..12).map { "old:$it" }, split.groupParts(listOf(notHere)).map { it.key })
            assertEquals((1..12).map { "new:$it" }, split.groupParts(listOf(live)).map { it.key })
            assertEquals(listOf(NOTE), split.annotationsOf(listOf(notHere)).map { it.id })
            assertEquals(emptyList<Annotation>(), split.annotationsOf(listOf(live)))
        }
    }

    @Test
    fun `a title edited on a group shows the same after a split in both id orders`() {
        listOf(A to B, B to A).forEach { (x, y) ->
            val linked = book(x, "k1").mergedWith(book(y, "k2")).answered(x, y, true, phoneClock)
            val renamed = linked.edited(linked.identity().groupOf(x), "title", JsonPrimitive("Harbour Glass"), phoneClock)
            val split = renamed.answered(x, y, false, phoneClock)

            assertEquals(listOf("Harbour Glass", "Harbour Glass"), listOf(x, y).map { split.records.getValue(it).title })
        }
    }

    @Test
    fun `a group whose one member's title is stamped a year ahead, Wren renames the group, both members show the new title after a split, in both id orders, and the clock is not raised`() {
        listOf(A to B, B to A).forEach { (x, y) ->
            val clock = ShelfClock(PHONE, T0, { now })
            val far = book(y, "k2").let { it.copy(records = it.records.mapValues { (_, r) -> r.edited("title", JsonPrimitive("Far"), Stamp(T0 + 365 * DAY_MS, TABLET)) }) }
            val linked = book(x, "k1").mergedWith(far).answered(x, y, true, clock).also { shelf -> shelf.stamps().forEach { clock.saw(it.at) } }
            val renamed = linked.edited(linked.identity().groupOf(x), "title", JsonPrimitive("Harbour Glass"), clock)
            val split = merged(renamed, far).answered(x, y, false, clock)

            assertEquals(listOf("Harbour Glass", "Harbour Glass"), listOf(x, y).map { split.records.getValue(it).title })
            assertEquals(T0 + DAY_MS, clock.highest)
        }
    }

    @Test
    fun `the survivor has the default cover and the other member the real art with a newer coverSha, both devices show the art`() {
        val survivor = book(A, "k1", "k2").let { it.copy(records = it.records.mapValues { (_, r) -> r.edited("coverSha", JsonPrimitive("default"), Stamp(T0, PHONE)) }) }
        val other = book(B, "k1", "k2", "k3").let { it.copy(records = it.records.mapValues { (_, r) -> r.edited("coverSha", JsonPrimitive("art"), Stamp(T0 + 5_000, TABLET)) }) }
        val both = merged(survivor.mergedWith(other).autoWritten(emptySet(), phoneClock), other.mergedWith(survivor).autoWritten(emptySet(), tabletClock))

        assertEquals(JsonPrimitive("art"), both.groupField(both.identity().groupOf(A), "coverSha"))
    }

    @Test
    fun `Wren sets new art on one member while the other's coverSha is stamped a year ahead, both devices show the new art, also after a split`() {
        val near = book(A, "k1", "k2").let { it.copy(records = it.records.mapValues { (_, r) -> r.edited("coverSha", JsonPrimitive("default"), Stamp(T0, PHONE)) }) }
        val far = book(B, "k1", "k2", "k3").let { it.copy(records = it.records.mapValues { (_, r) -> r.edited("coverSha", JsonPrimitive("far"), Stamp(T0 + 365 * DAY_MS, TABLET)) }) }
        val grouped = near.mergedWith(far).autoWritten(emptySet(), phoneClock)
        val withArt = grouped.edited(grouped.identity().groupOf(A), "coverSha", JsonPrimitive("new art"), phoneClock)
        val both = merged(withArt, far)

        assertEquals(JsonPrimitive("new art"), both.groupField(both.identity().groupOf(B), "coverSha"))
        val split = both.answered(A, B, false, phoneClock)
        listOf(A, B).forEach { assertEquals(JsonPrimitive("new art"), split.groupField(listOf(it), "coverSha")) }
    }

    @Test
    fun `a part title edited on a group whose one row is stamped far ahead shows on both rows after a split`() {
        val near = book(A, "k1", "k2")
        val far = book(B, "k1", "k2", "k3").let { it.copy(parts = it.parts.mapValues { (key, part) -> if (key.second == "k1") part.edited("title", JsonPrimitive("Far"), Stamp(T0 + 365 * DAY_MS, TABLET)) else part }) }
        val grouped = near.mergedWith(far).autoWritten(emptySet(), phoneClock)
        val titled = grouped.partEdited(grouped.identity().groupOf(A), "k1", "title", JsonPrimitive("Prologue"), phoneClock)
        val split = merged(titled, far).answered(A, B, false, phoneClock)

        listOf(A, B).forEach { assertEquals("Prologue", split.groupParts(listOf(it)).first { part -> part.key == "k1" }.title) }
    }

    @Test
    fun `Wren's 30 different image-only scans, before OCR, stay 30 books on both devices in either order`() {
        val scans = (0 until 30).map { ShelfId("%032x".format(0x500 + it)) }
        val phone = scans.take(20).map { scan(it, "sha:$it", hash = "empty", letters = 0) }.reduce(Shelf::mergedWith).autoWritten(emptySet(), phoneClock)
        val tablet = scans.drop(10).map { scan(it, "sha:$it", hash = "empty", letters = 0) }.reduce(Shelf::mergedWith).autoWritten(emptySet(), tabletClock)
        val both = merged(phone, tablet).autoWritten(emptySet(), phoneClock)

        scans.forEach { assertEquals(listOf(it), both.identity().groupOf(it)) }
        assertEquals(emptyMap<Pair<ShelfId, ShelfId>, RecordPair>(), both.pairs)
    }

    @Test
    fun `two scans with only a watermark text layer of 19 letters a page and equal page counts stay two books`() {
        val both = merged(scan(A, "sha:1", hash = "camscanner", letters = 19 * 100), scan(B, "sha:2", hash = "camscanner", letters = 19 * 100)).autoWritten(emptySet(), phoneClock)

        assertEquals(listOf(A), both.identity().groupOf(A))
    }

    @Test
    fun `Wren says Not the same on two image-only scans, then OCR writes a shared hash above the floor, two books on both devices, in either order`() {
        val answered = merged(scan(A, "sha:1"), scan(B, "sha:2")).answered(A, B, false, phoneClock)
        val ocr = Shelf(textHashes = setOf(TextHash("sha:1", OCR, "same", 40_000), TextHash("sha:2", OCR, "same", 40_000)))
        val onTablet = merged(answered, ocr).autoWritten(emptySet(), tabletClock)
        assertTrue(onTablet.pairs.getValue(A to B).auto)
        val both = merged(answered, onTablet)

        assertEquals(listOf(A), both.identity().groupOf(A))
        assertEquals(listOf(B), both.identity().groupOf(B))
    }

    @Test
    fun `a Mixed No, then a later majority, still two books`() {
        val mixed = book(A, "k1", "k2", "k3", "k4", "k5", "k6").mergedWith(book(B, "k1", "k2", "y3", "y4")).answered(A, B, false, phoneClock)
        assertFalse(mixed.autoHolds(A, B))
        val later = mixed.copy(parts = mixed.parts + book(B, "k3", "k4").parts).autoWritten(emptySet(), phoneClock)
        assertTrue(later.autoHolds(A, B))

        assertEquals(listOf(A), merged(mixed, later).identity().groupOf(A))
    }

    @Test
    fun `one scan merges with its re-save only after OCR has read every page`() {
        val before = merged(scan(A, "sha:scan"), scan(B, "sha:resave")).autoWritten(emptySet(), phoneClock)
        assertEquals(listOf(A), before.identity().groupOf(A))

        val after = merged(before, Shelf(textHashes = setOf(TextHash("sha:scan", OCR, "h", 40_000), TextHash("sha:resave", OCR, "h", 40_000)))).autoWritten(emptySet(), phoneClock)
        assertEquals(listOf(A, B), after.identity().groupOf(A))
    }

    @Test
    fun `the tablet holds Wren's scan and its re-save, the phone only the scan (and its own record of it, made before sync), one book on both, in either order`() {
        val layer = setOf(TextHash("sha:scan", OCR, "h", 40_000), TextHash("sha:resave", OCR, "h", 40_000))
        val tablet = merged(scan(A, "sha:scan"), scan(B, "sha:resave")).copy(textHashes = layer).autoWritten(emptySet(), tabletClock)
        val phone = scan(C, "sha:scan").copy(textHashes = layer.take(1).toSet()).autoWritten(emptySet(), phoneClock)
        val onPhone = phone.mergedWith(tablet).autoWritten(emptySet(), phoneClock)
        val onTablet = tablet.mergedWith(phone).autoWritten(emptySet(), tabletClock)
        val both = merged(onPhone, onTablet)

        assertEquals(listOf(A, B, C), both.identity().groupOf(C))
    }

    @Test
    fun `a key held by two members gets its path on the lower id, and a new bookmark joins it`() {
        listOf(A to B, B to A).forEach { (x, y) ->
            val grouped = book(x, "k1", "k2").mergedWith(book(y, "k1", "k2", "k3")).autoWritten(emptySet(), phoneClock)
            val group = grouped.identity().groupOf(y)
            val member = grouped.pathMember(group, "k1")!!
            assertEquals(A, member)
            assertEquals(y, grouped.pathMember(group, "k3"))
            val bookmark = Annotation(NOTE, member, JsonObject(mapOf("kind" to JsonPrimitive("BOOKMARK"))), emptyMap())

            assertEquals(listOf(NOTE), grouped.copy(annotations = mapOf(NOTE to bookmark)).annotationsOf(group).map { it.id })
        }
    }

    @Test
    fun `a record with a keyless part writes no auto`() {
        val books = book(A, "k1", "k2").mergedWith(book(B, "k1", "k2", "k3"))

        assertEquals(emptyMap<Pair<ShelfId, ShelfId>, RecordPair>(), books.autoWritten(setOf(B), phoneClock).pairs)
        assertTrue(books.autoWritten(emptySet(), phoneClock).pairs.getValue(A to B).auto)
    }

    private fun shelfOf(id: ShelfId, vararg keys: String) = Shelf(
        records = mapOf(id to ShelfRecord(id, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"), "title" to JsonPrimitive("Paper Lantern"), "removed" to JsonPrimitive(false))), mapOf("title" to Stamp(T0, PHONE), "removed" to Stamp(T0, PHONE)))),
        parts = keys.withIndex().associate { (index, key) -> part(id, key, index.toLong(), 600_000) },
    )

    private fun part(id: ShelfId, key: String, index: Long, length: Long) =
        (id to key) to RecordPart(id, key, JsonObject(mapOf("index" to JsonPrimitive(index), "length" to JsonPrimitive(length), "size" to JsonPrimitive(1_000_000))), mapOf("index" to Stamp(T0, PHONE)))

    private fun book(id: ShelfId, vararg keys: String, lengths: Map<String, Long> = emptyMap()) = Shelf(
        records = mapOf(id to ShelfRecord(id, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"), "title" to JsonPrimitive("Paper Lantern"))), mapOf("title" to Stamp(T0, PHONE)))),
        parts = keys.withIndex().associate { (index, key) -> part(id, key, index.toLong(), lengths[key] ?: 600_000) },
    )

    /** A 100-page PDF scan with one part, and a text layer when [hash] is given. */
    private fun scan(id: ShelfId, key: String, hash: String? = null, letters: Long = 0) = Shelf(
        records = mapOf(id to ShelfRecord(id, JsonObject(mapOf("kind" to JsonPrimitive("PDF"))), emptyMap())),
        parts = mapOf((id to key) to RecordPart(id, key, JsonObject(mapOf("index" to JsonPrimitive(0), "pages" to JsonPrimitive(100), "length" to JsonPrimitive(100))), emptyMap())),
        textHashes = hash?.let { setOf(TextHash(key, "text:pdfbox-2.0.27.0:f1", it, letters)) } ?: emptySet(),
    )

    private companion object {
        const val T0 = 1_800_000_000_000L
        val PHONE = ShelfId("a1".repeat(16))
        val TABLET = ShelfId("a3".repeat(16))
        val BOOK = ShelfId("b0".repeat(16))
        val NOTE = ShelfId("c0".repeat(16))
        val STROKE = ShelfId("d0".repeat(16))
        val SESSION = ShelfId("e0".repeat(16))
        val A = ShelfId("01".repeat(16))
        val B = ShelfId("02".repeat(16))
        val C = ShelfId("03".repeat(16))
        const val OCR = "ocr:pp5:pdfbox-2.0.27.0:r1:f1"
    }
}
