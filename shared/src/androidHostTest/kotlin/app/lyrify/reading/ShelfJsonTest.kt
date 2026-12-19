package app.lyrify.reading

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Shelf rows to JSON and back (S7 U1, reader-design-r12a.md 9.1 and 13.6). */
class ShelfJsonTest {
    @Test
    fun `one row of every shelf field round-trips equal, including a part title, a not-the-same pair, letters, extra, ink bytes and session pages`() {
        val shelf = full()
        val back = ShelfJson.decode(ShelfJson.parts(shelf, emptyList(), Int.MAX_VALUE).single()())

        assertEquals(shelf, back?.shelf)
        val ink = back?.shelf?.ink?.getValue(STROKE)
        assertArrayEquals(POINTS, ink?.points)
        assertEquals("Part one", back?.shelf?.parts?.getValue(BOOK to "audio:1")?.title)
        assertEquals(false, back?.shelf?.pairs?.getValue(BOOK to OTHER)?.answer)
        assertEquals(1_200L, back?.shelf?.textHashes?.single()?.letters)
        assertEquals(JsonPrimitive("kept"), back?.shelf?.records?.getValue(BOOK)?.fields?.get("spine"))
        assertEquals(listOf(2, 3, 5), back?.shelf?.sessions?.getValue(RUN)?.pages)
    }

    @Test
    fun `a guard counts Shelf fields so a new row type fails until the codec covers it`() {
        val expected = setOf("records", "places", "devices", "parts", "annotations", "ink", "sessions", "tombstones", "aliases", "textHashes", "pairs", "opaque")
        val declared = Shelf::class.java.declaredFields.map { it.name }.filter { '$' !in it }.toSet()
        val encoded = Json.parseToJsonElement(ShelfJson.parts(full(), emptyList(), Int.MAX_VALUE).single()()).jsonObject.keys

        assertEquals(expected, declared)
        assertEquals(expected, encoded)
    }

    @Test
    fun `an unknown field in extra is kept, and a top-level key the decoder does not know goes into extra`() {
        val stamped = """{"records":[{"id":"${BOOK.hex}","format":1,"fields":{"title":"Salt"},"stamps":{"title":"$T0:${PHONE.hex}"},"extra":{"spine":"kept"}}]}"""
        val top = """{"records":[{"id":"${BOOK.hex}","format":1,"fields":{"title":"Salt"},"stamps":{"title":"$T0:${PHONE.hex}"},"spine":"kept"}]}"""
        val device = """{"devices":[{"device":"${TABLET.hex}","name":"Auk's tablet","kind":"TABLET","stamp":"$T0:${TABLET.hex}","format":1,"extra":{"band":"kept"}}]}"""

        assertEquals(JsonPrimitive("kept"), ShelfJson.decode(stamped)?.shelf?.records?.get(BOOK)?.fields?.get("spine"))
        assertEquals(JsonPrimitive("kept"), ShelfJson.decode(top)?.shelf?.records?.get(BOOK)?.fields?.get("spine"))
        assertEquals(JsonPrimitive("kept"), ShelfJson.decode(device)?.shelf?.devices?.get(TABLET)?.extra?.get("band"))
    }

    @Test
    fun `a newer-format row decodes to an opaque row and an opaque row is written back unchanged`() {
        val json = """{"records":[{"id":"${BOOK.hex}","format":2,"fields":{"title":"Later","glyph":1},"stamps":{}}]}"""
        val decoded = ShelfJson.decode(json)
        val opaque = decoded?.shelf?.opaque?.values?.singleOrNull()
        val raw = """{"type":"annotation","format":2,"spot":{"type":"glyph","n":4}}"""
        val kept = OpaqueRow("annotation", "5".repeat(32), 2, raw)
        val round = ShelfJson.decode(ShelfJson.parts(Shelf(opaque = mapOf((kept.type to kept.id) to kept)), emptyList(), Int.MAX_VALUE).single()())

        assertTrue(decoded?.shelf?.records?.isEmpty() == true)
        assertEquals(2, opaque?.format)
        assertEquals("record", opaque?.type)
        assertEquals(BOOK.hex, opaque?.id)
        assertEquals(JsonPrimitive("Later"), (Json.parseToJsonElement(opaque?.json.orEmpty()).jsonObject["fields"] as? JsonObject)?.get("title"))
        assertEquals(kept, round?.shelf?.opaque?.get(kept.type to kept.id))
    }

    @Test
    fun `a text hash drops a future field, and a part drops paths and sketch`() {
        val hash = """{"textHashes":[{"partKey":"audio:1","layer":"text:pdfbox:f1","hash":"ab","letters":12,"future":9}]}"""
        val part = """{"parts":[{"recordId":"${BOOK.hex}","key":"audio:1","format":1,"fields":{"index":0,"length":1},"stamps":{},"paths":["/secret.m4b"],"sketch":"s1"}]}"""
        val row = ShelfJson.decode(part)?.shelf?.parts?.get(BOOK to "audio:1")

        assertEquals(setOf(TextHash("audio:1", "text:pdfbox:f1", "ab", 12)), ShelfJson.decode(hash)?.shelf?.textHashes)
        assertNull(row?.fields?.get("paths"))
        assertNull(row?.fields?.get("sketch"))
        assertEquals(0L, row?.index)
    }

    @Test
    fun `a cover row round-trips its sha and its bytes`() {
        val bytes = byteArrayOf(1, 2, 3, -4)
        val cover = ShelfJson.Cover("ab".repeat(32), bytes.size.toLong()) { bytes }
        val back = ShelfJson.decode(ShelfJson.parts(Shelf(), listOf(cover), Int.MAX_VALUE).single()())

        assertEquals(1, back?.covers?.size)
        assertEquals(cover.coverSha, back?.covers?.singleOrNull()?.coverSha)
        assertArrayEquals(bytes, back?.covers?.singleOrNull()?.bytes?.invoke())
    }

    @Test
    fun `a cover whose bytes are not the size it was packed at fails its part's build`() {
        val part = ShelfJson.parts(Shelf(), listOf(ShelfJson.Cover("ab".repeat(32), 3) { ByteArray(5) }), Int.MAX_VALUE).single()

        assertThrows(IOException::class.java) { part() }
    }

    @Test
    fun `parts stay within the byte limit and a shelf over it splits and comes back whole`() {
        val shelf = Shelf(
            records = (1..20).associate { n ->
                val id = ShelfId("%032x".format(n))
                id to ShelfRecord(id, JsonObject(mapOf("title" to JsonPrimitive("x".repeat(80)))), mapOf("title" to Stamp(T0, PHONE)))
            },
        )
        val limit = 500
        val parts = ShelfJson.parts(shelf, emptyList(), limit).map { it() }
        val back = parts.mapNotNull { ShelfJson.decode(it)?.shelf }

        assertTrue(parts.size > 1)
        parts.forEach { assertTrue("${it.encodeToByteArray().size}", it.encodeToByteArray().size <= limit) }
        assertEquals(parts.size, back.size)
        assertEquals(shelf, back.reduce(Shelf::mergedWith))
    }

    @Test
    fun `a stamped field wins over an extra key of the same name`() {
        val json = """{"records":[{"id":"${BOOK.hex}","format":1,"fields":{"title":"Stamped"},"stamps":{"title":"$T0:${PHONE.hex}"},"extra":{"title":"Extra"},"title":"Top"}]}"""

        assertEquals("Stamped", ShelfJson.decode(json)?.shelf?.records?.get(BOOK)?.title)
    }

    @Test
    fun `a table this KJB does not know and an opaque row that is not an object are left out, each counted apart`() {
        val json = """{"glyphs":[{"n":1},{"n":2}],"opaque":[{"type":"record","id":"${OTHER.hex}","format":2,"json":"[]"},{"type":"record","id":"${BOOK.hex}","format":2,"json":"{}"}]}"""
        val part = ShelfJson.decode(json)

        assertEquals(mapOf("glyphs" to 2), part?.skipped)
        assertEquals(1, part?.damaged)
        assertEquals(setOf("record" to BOOK.hex), part?.shelf?.opaque?.keys)
    }

    @Test
    fun `no cover is read before its part is built, and each part reads only its own covers once`() {
        val reads = mutableListOf<String>()
        val covers = (1..6).map { n -> "%064x".format(n).let { sha -> ShelfJson.Cover(sha, 3_000) { reads += sha; ByteArray(3_000) } } }
        val parts = ShelfJson.parts(Shelf(), covers, 10_000)

        assertTrue(reads.isEmpty())
        assertTrue(parts.size > 1)
        val first = ShelfJson.decode(parts.first()())?.covers.orEmpty().map { it.coverSha }
        assertEquals(first, reads)
        parts.drop(1).forEach { it() }
        assertEquals(covers.map { it.coverSha }, reads)
    }

    private fun full(): Shelf {
        val stamp = Stamp(T0, PHONE)
        return Shelf(
            records = mapOf(BOOK to ShelfRecord(BOOK, JsonObject(mapOf(
                "kind" to JsonPrimitive("AUDIOBOOK"), "title" to JsonPrimitive("Salt Lattice"), "author" to JsonPrimitive("Wren"),
                "language" to JsonPrimitive("en"), "pageOrder" to JsonPrimitive("LTR"), "coverSha" to JsonPrimitive("c0".repeat(32)),
                "addedAt" to JsonPrimitive(T0), "finishedAt" to JsonNull, "removed" to JsonPrimitive(false),
                "chapters" to JsonArray(listOf(JsonObject(mapOf("title" to JsonPrimitive("One"), "ms" to JsonPrimitive(0))))),
                "spine" to JsonPrimitive("kept"),
            )), mapOf("title" to stamp, "finishedAt" to stamp, "spine" to stamp))),
            places = mapOf(
                (BOOK to TABLET) to DevicePlace(BOOK, TABLET, Place.Audio("audio:1", 9_000, 3), stamp, false, T0, stamp, extra = JsonObject(mapOf("via" to JsonPrimitive("sync")))),
                (BOOK to PHONE) to DevicePlace(BOOK, PHONE, Place.Unknown(JsonObject(mapOf("type" to JsonPrimitive("glyph"), "n" to JsonPrimitive(4)))), stamp, true, T0, stamp),
            ),
            devices = mapOf(TABLET to ShelfDevice(TABLET, "Auk's tablet", "TABLET", Stamp(T0, TABLET), extra = JsonObject(mapOf("band" to JsonPrimitive("kept"))))),
            parts = mapOf((BOOK to "audio:1") to RecordPart(BOOK, "audio:1", JsonObject(mapOf(
                "index" to JsonPrimitive(0), "title" to JsonPrimitive("Part one"), "length" to JsonPrimitive(600_000),
                "slice" to JsonPrimitive("s"), "size" to JsonPrimitive(12), "pages" to JsonPrimitive(3), "note" to JsonPrimitive("kept"),
            )), mapOf("title" to stamp, "note" to stamp))),
            annotations = mapOf(NOTE to Annotation(NOTE, BOOK, JsonObject(mapOf(
                "kind" to JsonPrimitive("BOOKMARK"), "note" to JsonPrimitive("here"), "colour" to JsonPrimitive("yellow"),
                "anchor" to JsonObject(mapOf("type" to JsonPrimitive("words"), "startPage" to JsonPrimitive(1), "startWord" to JsonPrimitive(0), "endPage" to JsonPrimitive(1), "endWord" to JsonPrimitive(2))),
                "createdAt" to JsonPrimitive(T0), "deleted" to JsonPrimitive(false), "bookmarkId" to JsonPrimitive(7),
            )), mapOf("note" to stamp, "deleted" to stamp, "bookmarkId" to stamp))),
            ink = mapOf(STROKE to InkStroke(STROKE, BOOK, 1, T0, POINTS, false, stamp, extra = JsonObject(mapOf("tool" to JsonPrimitive("pen"))))),
            sessions = mapOf(RUN to ReadSession(RUN, BOOK, PHONE, T0, T0 + 60_000, 60_000, null, null, stamp, extra = JsonObject(mapOf("src" to JsonPrimitive("reader"))), pages = listOf(2, 3, 5))),
            tombstones = mapOf("audio:1" to RecordTombstone("audio:1", true, stamp, extra = JsonObject(mapOf("by" to JsonPrimitive("phone"))))),
            aliases = mapOf("bytes:1:ab" to KeyAlias("bytes:1:ab", "audio:1", stamp, extra = JsonObject(mapOf("why" to JsonPrimitive("rekey"))))),
            textHashes = setOf(TextHash("audio:1", "text:pdfbox:f1", "abc", 1_200)),
            pairs = mapOf((BOOK to OTHER) to RecordPair(BOOK, OTHER, JsonObject(mapOf("answer" to JsonPrimitive(false), "why" to JsonPrimitive("kept"))), mapOf("answer" to stamp, "why" to stamp))),
            opaque = mapOf(("annotation" to "5".repeat(32)) to OpaqueRow("annotation", "5".repeat(32), 2, """{"type":"annotation","format":2,"spot":{"type":"glyph","n":4}}""")),
        )
    }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        val PHONE = ShelfId("a1".repeat(16))
        val TABLET = ShelfId("a3".repeat(16))
        val BOOK = ShelfId("01".repeat(16))
        val OTHER = ShelfId("02".repeat(16))
        val NOTE = ShelfId("4".repeat(32))
        val STROKE = ShelfId("2".repeat(32))
        val RUN = ShelfId("3".repeat(32))
        val POINTS = byteArrayOf(-1, 0, -128, 0x7f, -62)
    }
}
