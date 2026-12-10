package app.lyrify.reading

import androidx.test.core.app.ApplicationProvider
import app.lyrify.SecureRandom
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

/** Library reads against groups and the covers beside `shelf.db` (reader-design-r12a.md 2.5, 3.1, 13.1, 13.4). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShelfTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val db = ShelfDb(context, null)
    private val store = ShelfStore(db)
    private val covers = db.covers
    private var now = T0
    private val clock = ShelfClock(PHONE, T0, { now })

    @After
    fun close() = db.close()

    @Test
    fun `an id survives a rename, a re-attach and a merge`() {
        val first = Shelf().libraryRead(listOf(book("/Audiobooks/Salt Lattice", 1..3)), emptyMap(), SecureRandom(), clock)
        val id = first.attached.getValue("/Audiobooks/Salt Lattice")

        val renamed = first.shelf.edited(listOf(id), "title", JsonPrimitive("Salt Lattice, unabridged"), clock)
            .libraryRead(listOf(book("/Audiobooks/Salt Lattice (2024)", 1..3, "renamed")), emptyMap(), SecureRandom(), clock)
        assertEquals(mapOf("/Audiobooks/Salt Lattice (2024)" to id), renamed.attached)

        val gone = renamed.shelf.libraryRead(emptyList(), emptyMap(), SecureRandom(), clock)
        val back = gone.shelf.libraryRead(listOf(book("/Audiobooks/Salt Lattice", 1..3)), emptyMap(), SecureRandom(), clock)
        assertEquals(mapOf("/Audiobooks/Salt Lattice" to id), back.attached)

        val tablet = ShelfId("02".repeat(16))
        val merged = back.shelf.mergedWith(record(tablet, 1..3)).autoWritten(emptySet(), clock)
        val group = merged.identity().groupOf(tablet)
        assertEquals(listOf(id, tablet).sorted(), group)
        assertEquals(mapOf("/Audiobooks/Salt Lattice" to group.first()), merged.libraryRead(listOf(book("/Audiobooks/Salt Lattice", 1..3)), emptyMap(), SecureRandom(), clock).attached)
    }

    @Test
    fun `a place by part key holds through renamed files`() {
        val first = Shelf().libraryRead(listOf(book("/Audiobooks/Salt Lattice", 1..5)), emptyMap(), SecureRandom(), clock)
        val id = first.attached.values.single()
        val placed = first.shelf.moved(listOf(id), id, Place.Audio("audio:3", 42_000), clock)

        val read = placed.libraryRead(listOf(book("/Audiobooks/Tides", 1..5, "renamed")), emptyMap(), SecureRandom(), clock)
        val place = read.shelf.groupPlace(listOf(id))?.place as Place.Audio
        assertEquals(Place.Audio("audio:3", 42_000), place)
        assertEquals("/Audiobooks/Tides/renamed 3.m4a", read.paths.entries.single { it.value == (id to place.partKey) }.key)
    }

    @Test
    fun `Full, Grown and Majority attach against a group, new parts joining the member holding most of the live book's keys in either id order`() {
        val low = ShelfId("01".repeat(16))
        val high = ShelfId("02".repeat(16))
        listOf(low to high, high to low).forEach { (few, most) ->
            val group = record(few, 1..6).mergedWith(record(most, 4..12)).answered(low, high, true, clock)

            val full = group.libraryRead(listOf(book("/b", 1..12)), emptyMap(), SecureRandom(), clock)
            assertEquals(Triple(mapOf("/b" to low), emptyList<Ask>(), group), Triple(full.attached, full.asks, full.shelf))

            val grown = group.libraryRead(listOf(book("/b", 1..14)), emptyMap(), SecureRandom(), clock)
            assertEquals(mapOf("/b" to low), grown.attached)
            assertEquals(listOf(12L, 13L), listOf("audio:13", "audio:14").map { grown.shelf.parts.getValue(most to it).index })
            assertEquals(listOf(most to "audio:13", most to "audio:14"), listOf(13, 14).map { grown.paths.getValue("/b/part $it.m4a") })
            assertEquals((1..14).map { "audio:$it" }, grown.shelf.groupParts(listOf(low, high)).map { it.key })

            val majority = group.libraryRead(listOf(book("/b", (1..8) + (20..21))), emptyMap(), SecureRandom(), clock)
            assertEquals(mapOf("/b" to low), majority.attached)
            assertEquals(mapOf(low to (9..12).map { "audio:$it" }.toSet()), majority.missing)
            assertEquals(group.records, majority.shelf.records)
        }

        val tied = record(high, 1..6).mergedWith(record(low, 7..12)).answered(low, high, true, clock).libraryRead(listOf(book("/b", 1..14)), emptyMap(), SecureRandom(), clock)
        assertEquals(setOf(low), listOf("audio:13", "audio:14").map { key -> tied.shelf.parts.keys.single { it.second == key }.first }.toSet())
    }

    @Test
    fun `Wren's phone and tablet each made a record for the same 12-part audiobook, and after the merge the phone's next library read attaches without asking`() {
        val phone = ShelfId("01".repeat(16))
        val tablet = ShelfId("02".repeat(16))
        val merged = record(tablet, 1..12).mergedWith(record(phone, 1..12)).autoWritten(emptySet(), clock)

        val read = merged.libraryRead(listOf(book("/b", 1..12)), emptyMap(), SecureRandom(), clock)
        assertEquals(mapOf("/b" to phone) to emptyList<Ask>(), read.attached to read.asks)
        assertEquals(merged, read.shelf)
    }

    @Test
    fun `Mixed asks and its answer is a pair answer`() {
        val intro = ShelfId("01".repeat(16))
        val auks = record(intro, 0..5) { if (it == 0) "audio:intro" else "audio:a$it" }
        val live = LiveBook("/Auk/Second", "Second", (listOf("audio:intro") + (1..5).map { "audio:b$it" }).map { LivePart("/Auk/Second/$it", it, 600_000) })

        val first = auks.libraryRead(listOf(live), emptyMap(), SecureRandom(), clock)
        val made = first.attached.getValue("/Auk/Second")
        assertEquals(listOf(Ask.Mixed(made, intro)), first.asks)

        val same = first.shelf.answered(made, intro, true, clock)
        assertEquals(true, same.pairs.values.single().answer)
        val after = same.libraryRead(listOf(live), emptyMap(), SecureRandom(), clock)
        assertEquals(emptyList<Ask>() to listOf(intro, made).sorted(), after.asks to same.identity().groupOf(made))

        val apart = first.shelf.answered(made, intro, false, clock)
        val read = apart.libraryRead(listOf(live), emptyMap(), SecureRandom(), clock)
        assertEquals(mapOf("/Auk/Second" to made) to emptyList<Ask>(), read.attached to read.asks)
    }

    @Test
    fun `two live copies match one group, Wren picks one, and the second library read is silent for both`() {
        val id = ShelfId("01".repeat(16))
        val shelf = record(id, 1..4)
        val copies = listOf(book("/Music/Salt Lattice", 1..4), book("/Download/Salt Lattice", 1..4))

        val first = shelf.libraryRead(copies, emptyMap(), SecureRandom(), clock)
        assertEquals(listOf(Ask.Conflict("/Music/Salt Lattice", listOf(id)), Ask.Conflict("/Download/Salt Lattice", listOf(id))), first.asks)
        assertEquals(shelf, first.shelf)

        val picks = mapOf(("/Music/Salt Lattice" to id) to true, ("/Download/Salt Lattice" to id) to false)
        val second = first.shelf.libraryRead(copies, picks, SecureRandom(), clock)
        assertEquals(mapOf("/Music/Salt Lattice" to id) to emptyList<Ask>(), second.attached to second.asks)
        assertEquals(shelf, second.shelf)
    }

    @Test
    fun `two live copies match one group, Not the same on one leaves the other's question and attaches nothing`() {
        val id = ShelfId("01".repeat(16))
        val copies = listOf(book("/Music/Salt Lattice", 1..4), book("/Download/Salt Lattice", 1..4))

        val read = record(id, 1..4).libraryRead(copies, mapOf(("/Download/Salt Lattice" to id) to false), SecureRandom(), clock)
        assertEquals(emptyMap<String, ShelfId>() to listOf(Ask.Conflict("/Music/Salt Lattice", listOf(id))), read.attached to read.asks)
    }

    @Test
    fun `two live copies match one group, Same on one leaves the other alone while the chosen one is here, and once it goes the other attaches`() {
        val id = ShelfId("01".repeat(16))
        val shelf = record(id, 1..4)
        val copies = listOf(book("/Music/Salt Lattice", 1..4), book("/Download/Salt Lattice", 1..4))
        val picks = mapOf(("/Music/Salt Lattice" to id) to true)

        val both = shelf.libraryRead(copies, picks, SecureRandom(), clock)
        assertEquals(mapOf("/Music/Salt Lattice" to id) to emptyList<Ask>(), both.attached to both.asks)
        assertEquals(shelf, both.shelf)

        val left = shelf.libraryRead(copies.drop(1), picks, SecureRandom(), clock)
        assertEquals(mapOf("/Download/Salt Lattice" to id) to emptyList<Ask>(), left.attached to left.asks)
    }

    @Test
    fun `Wren's picks still answer after a manual link makes another record the group's survivor`() {
        val older = ShelfId("01".repeat(16))
        val id = ShelfId("02".repeat(16))
        val shelf = record(id, 1..4).mergedWith(record(older, 20..21))
        val copies = listOf(book("/Music/Salt Lattice", 1..4), book("/Download/Salt Lattice", 1..4))
        val picks = mapOf(("/Music/Salt Lattice" to id) to true, ("/Download/Salt Lattice" to id) to false)

        val before = shelf.libraryRead(copies, picks, SecureRandom(), clock)
        assertEquals(mapOf("/Music/Salt Lattice" to id) to emptyList<Ask>(), before.attached to before.asks)

        val after = shelf.answered(older, id, true, clock).libraryRead(copies, picks, SecureRandom(), clock)
        assertEquals(mapOf("/Music/Salt Lattice" to older) to emptyList<Ask>(), after.attached to after.asks)
    }

    @Test
    fun `one file matches two groups, Wren picks one, and the second library read is silent`() {
        val a = ShelfId("01".repeat(16))
        val b = ShelfId("02".repeat(16))
        val shelf = record(a, 1..1).mergedWith(record(b, 1..1))
        val file = listOf(book("/Music/Intro", 1..1))

        val first = shelf.libraryRead(file, emptyMap(), SecureRandom(), clock)
        assertEquals(listOf(Ask.Conflict("/Music/Intro", listOf(a, b))), first.asks)

        val second = shelf.libraryRead(file, mapOf(("/Music/Intro" to b) to true, ("/Music/Intro" to a) to false), SecureRandom(), clock)
        assertEquals(mapOf("/Music/Intro" to b) to emptyList<Ask>(), second.attached to second.asks)
    }

    @Test
    fun `one file matches two groups, Not the same on Wren's leaves Auk's question and attaches nothing`() {
        val wren = ShelfId("01".repeat(16))
        val auk = ShelfId("02".repeat(16))
        val shelf = record(wren, 1..1).mergedWith(record(auk, 1..1))
        val file = listOf(book("/Music/Intro", 1..1))

        val read = shelf.libraryRead(file, mapOf(("/Music/Intro" to wren) to false), SecureRandom(), clock)
        assertEquals(emptyMap<String, ShelfId>() to listOf(Ask.Conflict("/Music/Intro", listOf(auk))), read.attached to read.asks)
    }

    @Test
    fun `a library read of 1,000 audiobooks of 20 parts, every file on disk, attaches each in under two seconds`() {
        val ids = (1..1000).associateWith { ShelfId("%032x".format(it)) }
        val stored = Shelf(
            records = ids.values.associateWith { ShelfRecord(it, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"))), emptyMap()) },
            parts = ids.flatMap { (n, id) -> (0 until 20).map { i -> (id to "audio:$n-$i") to RecordPart(id, "audio:$n-$i", JsonObject(mapOf("index" to JsonPrimitive(i), "length" to JsonPrimitive(600_000))), emptyMap()) } }.toMap(),
        )
        val books = ids.keys.map { n -> LiveBook("/Audiobooks/$n", "Book $n", (0 until 20).map { i -> LivePart("/Audiobooks/$n/$i.m4a", "audio:$n-$i", 600_000) }) }

        val started = System.nanoTime()
        val read = stored.libraryRead(books, emptyMap(), SecureRandom(), clock)
        val ms = (System.nanoTime() - started) / 1_000_000

        assertEquals(Triple(1000, 20_000, emptyList<Ask>()), Triple(read.attached.size, read.paths.size, read.asks))
        assertTrue("$ms ms", ms < 2_000)
    }

    @Test
    fun `a tombstoned book is not made again`() {
        val shelf = Shelf(tombstones = (1..3).associate { "audio:$it" to RecordTombstone("audio:$it", true, Stamp(T0, PHONE)) })

        val read = shelf.libraryRead(listOf(book("/Audiobooks/Removed", 1..3)), emptyMap(), SecureRandom(), clock)
        assertEquals(shelf to emptyMap<String, ShelfId>(), read.shelf to read.attached)
    }

    @Test
    fun `a book tombstoned on either side of a re-key is not made again`() {
        val alias = mapOf("audio:1" to KeyAlias("audio:1", "m4b:1", Stamp(T0, PHONE)))
        listOf("audio:1" to "m4b:1", "m4b:1" to "audio:1").forEach { (live, removed) ->
            val shelf = Shelf(aliases = alias, tombstones = mapOf(removed to RecordTombstone(removed, true, Stamp(T0, PHONE))))
            val read = shelf.libraryRead(listOf(LiveBook("/Audiobooks/Removed", "Removed", listOf(LivePart("/Audiobooks/Removed/1.m4b", live, 600_000)))), emptyMap(), SecureRandom(), clock)
            assertEquals(live, shelf to emptyMap<String, ShelfId>(), read.shelf to read.attached)
        }
    }

    @Test
    fun `Auk's m4b removed under its bytes key and put back by an Undo under its audio key after the re-key is made again, an older Undo is not`() {
        val alias = mapOf("bytes:1" to KeyAlias("bytes:1", "audio:1", Stamp(T0, PHONE)))
        val removed = Shelf(aliases = alias, tombstones = mapOf("bytes:1" to RecordTombstone("bytes:1", true, Stamp(T0 + 1_000, PHONE))))
        val live = listOf(LiveBook("/Audiobooks/Auk", "Auk", listOf(LivePart("/Audiobooks/Auk/1.m4b", "audio:1", 600_000))))
        assertEquals(emptyMap<String, ShelfId>(), removed.libraryRead(live, emptyMap(), SecureRandom(), clock).attached)

        val undo = { at: Long -> removed.copy(tombstones = removed.tombstones + ("audio:1" to RecordTombstone("audio:1", false, Stamp(at, TABLET)))) }
        assertEquals(listOf("/Audiobooks/Auk"), undo(T0 + 2_000).libraryRead(live, emptyMap(), SecureRandom(), clock).attached.keys.toList())
        assertEquals(emptyMap<String, ShelfId>(), undo(T0).libraryRead(live, emptyMap(), SecureRandom(), clock).attached)
    }

    @Test
    fun `a diacritized Arabic highlight reads back unchanged with no file`() {
        val id = ShelfId("01".repeat(16))
        val quote = "قَالَ: «اقْرَأْ بِاسْمِ رَبِّكَ»"
        val note = ShelfId("10".repeat(16))
        val anchor = JsonObject(mapOf("quote" to JsonObject(mapOf("exact" to JsonPrimitive(quote)))))
        val highlight = Annotation(note, id, JsonObject(mapOf("kind" to JsonPrimitive("HIGHLIGHT"), "anchor" to anchor)), mapOf("anchor" to Stamp(T0, PHONE)))
        assertTrue(store.save(Shelf(annotations = mapOf(note to highlight)), clock))

        val read = store.load()!!.libraryRead(emptyList(), emptyMap(), SecureRandom(), clock).shelf
        assertEquals(listOf(quote), read.annotationsOf(listOf(id)).map { it.fields.getValue("anchor").jsonObject.getValue("quote").jsonObject.getValue("exact").jsonPrimitive.content })
    }

    @Test
    fun `a cover made here writes its cover_files row`() {
        val sha = store.storeCover(ART, null, T0)

        assertEquals(sha256(ART), sha)
        assertEquals(sha256(ART) to T0, store.coverFile(sha!!))
        assertArrayEquals(ART, store.coverOf(sha)?.readBytes())
    }

    @Test
    fun `a received cover stored under its own bytes' sha survives the next library read and still shows`() {
        val id = ShelfId("01".repeat(16))
        val received = "c0".repeat(32)
        val shelf = record(id, 1..2).let { it.copy(records = mapOf(id to it.records.getValue(id).edited("coverSha", JsonPrimitive(received), Stamp(T0, TABLET)))) }
        assertEquals(received, store.storeCover(ART, received, T0))
        assertTrue(store.save(shelf, clock))

        now = T0 + 2 * DAY_MS
        assertTrue(store.save(store.load()!!.libraryRead(listOf(book("/b", 1..2)), emptyMap(), SecureRandom(), clock).shelf, clock))
        assertEquals(true, store.cleanCovers(now, pulling = false))

        assertEquals(File(covers, "${sha256(ART)}.jpg"), store.coverOf(received))
        assertArrayEquals(ART, store.coverOf(received)?.readBytes())
    }

    @Test
    fun `an opaque row's cover survives clean-up`() {
        val sha = "ab".repeat(32)
        val row = OpaqueRow("record", "1f".repeat(16), 2, """{"type":"record","format":2,"coverSha":"$sha"}""")
        assertTrue(store.save(Shelf(opaque = mapOf((row.type to row.id) to row)), clock))
        store.storeCover(ART, sha, T0)

        assertEquals(true, store.cleanCovers(T0 + 2 * DAY_MS, pulling = false))
        assertNotNull(store.coverOf(sha))
    }

    @Test
    fun `an unnamed cover_files row less than a day old survives clean-up, one over a day old is dropped, and no clean-up runs while a pull has pages left`() {
        val young = store.storeCover(ART, "01".repeat(32), T0 + DAY_MS)!!
        val old = store.storeCover(OTHER_ART, "02".repeat(32), T0)!!
        val later = T0 + DAY_MS + 1

        assertNull(store.cleanCovers(later, pulling = true))
        assertNotNull(store.coverOf(old))

        assertEquals(true, store.cleanCovers(later, pulling = false))
        assertNotNull(store.coverOf(young))
        assertNull(store.coverFile(old))
        assertEquals(listOf("${sha256(ART)}.jpg"), covers.list()?.toList())
    }

    @Test
    fun `a cover file a crash left half-written is cleaned up beside the kept cover`() {
        store.storeCover(ART, null, T0)
        File(covers, "${sha256(ART)}.jpg.new").writeBytes(ART)
        assertEquals(true, store.cleanCovers(T0 + 1, pulling = false))
        assertEquals(listOf("${sha256(ART)}.jpg"), covers.list()?.toList())
    }

    private fun book(path: String, parts: Iterable<Int>, name: String = "part") =
        LiveBook(path, path.substringAfterLast('/'), parts.map { LivePart("$path/$name $it.m4a", "audio:$it", 600_000) })

    /** A record holding part [parts] of a book, each at its place in the book. */
    private fun record(id: ShelfId, parts: Iterable<Int>, key: (Int) -> String = { "audio:$it" }) = Shelf(
        records = mapOf(id to ShelfRecord(id, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"), "title" to JsonPrimitive("Salt Lattice"))), mapOf("title" to Stamp(T0, PHONE)))),
        parts = parts.associate { n -> (id to key(n)) to RecordPart(id, key(n), JsonObject(mapOf("index" to JsonPrimitive(n - 1), "length" to JsonPrimitive(600_000))), emptyMap()) },
    )

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        val PHONE = ShelfId("a1".repeat(16))
        val TABLET = ShelfId("a3".repeat(16))
        val ART = byteArrayOf(-1, -40, -1, 1, 2, 3)
        val OTHER_ART = byteArrayOf(-1, -40, -1, 4, 5, 6)
    }
}
