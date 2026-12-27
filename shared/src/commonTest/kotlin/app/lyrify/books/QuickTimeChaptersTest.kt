package app.lyrify.books

import app.lyrify.lyrics.LyricsTagFixtures.UTF16
import app.lyrify.lyrics.LyricsTagFixtures.UTF16BE
import app.lyrify.lyrics.LyricsTagFixtures.string
import app.lyrify.tags.PayloadFile
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.ByteString.Companion.decodeHex
import okio.FileSystem
import okio.Path.Companion.toPath
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * KJB's reader of MP4 QuickTime chapter tracks ([quickTimeChapters]), which Media3's MetadataRetriever leaves out: the
 * device fixtures as ffmpeg made them, and books built here box by box in the shape real m4b books have (moov first, one
 * chapter a chunk, the text track's own timescale, an encd atom after each title), then in every other shape the boxes
 * allow, and broken. Made-up names only.
 */
class QuickTimeChaptersTest {
    private fun read(bytes: ByteArray): List<Chapter> = quickTimeChapters(Bytes(bytes)).chapters

    /** Each chapter as (start ms, end ms, title). */
    private fun marks(chapters: List<Chapter>): List<Triple<Long, Long, String?>> = chapters.map { Triple(it.startMs, it.endMs, it.title) }

    /** What the iPhone's reader gives for [bytes] as a file, read off the test's thread as in the app. */
    private suspend fun readAsFile(bytes: ByteArray, durationMs: Long): ReadChapters? {
        val file = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-chapters-${Random.nextLong().toULong()}"
        try {
            FileSystem.SYSTEM.write(file) { write(bytes) }
            return FileChapters({ it.toPath() }).read(file.toString(), durationMs)
        } finally {
            FileSystem.SYSTEM.delete(file)
        }
    }

    private fun fixture(name: String): ByteArray = FileSystem.SYSTEM.read(bookFixtures() / name) { readByteArray() }

    private val three = listOf(Chapter(0, 4_000, "Chapter One"), Chapter(4_000, 8_000, "Chapter Two"), Chapter(8_000, 12_000, "Chapter Three"))

    // The device fixtures (tools/make_book_fixtures.py)

    @Test
    fun `an m4b with QuickTime chapters only has them as the phone must read them`() {
        assertEquals(three, chaptersInOrder(read(fixture("lantern-qt-only.m4b")), 12_000))
    }

    @Test
    fun `an m4b with both kinds has its QuickTime chapters once`() {
        assertEquals(three, chaptersInOrder(read(fixture("lantern-both.m4b")), 12_000))
    }

    @Test
    fun `a text track nothing names is no chapter track and files without one or that are no MP4 have none`() {
        // lantern-chpl-only.m4b is lantern-both.m4b with its chap box renamed free: Media3 reads its chpl.
        for (name in listOf("lantern-chpl-only.m4b", "lantern-no-chapters.m4b", "lantern-chap.mp3", "lantern-chapters.opus", "lantern-chapters.ogg", "plain-book.mp3")) {
            assertEquals(emptyList(), read(fixture(name)), name)
        }
    }

    // Books built box by box

    @Test
    fun `a book shaped like real m4b books moov first and a chunk per chapter reads in its own timescale`() {
        // 22.05 kHz ticks: 668.5 s, 1022 s, 600 s; the movie and the audio count in other units.
        val bytes = book(listOf(sample("Lantern One"), sample("Lantern Two"), sample("Lantern Three")), ticks = listOf(14_740_425, 22_535_100, 13_230_000))
        assertEquals(
            listOf(Chapter(0, 668_500, "Lantern One"), Chapter(668_500, 1_690_500, "Lantern Two"), Chapter(1_690_500, 2_290_500, "Lantern Three")),
            chaptersInOrder(read(bytes), 2_290_500),
        )
    }

    @Test
    fun `moov after the audio 64-bit offsets and sizes several chapters a chunk version 1 headers`() {
        val titles = listOf("Part A", "Part B", "Part C", "Part D", "Part E", "Part F")
        val bytes = book(titles.map(::sample), ticks = List(6) { 1_200L }, timescale = 600, chunks = listOf(2, 1, 3), moovLast = true, wide = true, version = 1)
        assertEquals(titles.mapIndexed { at, title -> Triple(at * 2_000L, at * 2_000L + 2_000, title) }, marks(read(bytes)))
    }

    @Test
    fun `sample sizes from a fixed stsz and from stz2 of 16 8 and 4 bits`() {
        val same = listOf(sample("Act 1", encd = false), sample("Act 2", encd = false), sample("Act 3", encd = false))
        val want = listOf("Act 1", "Act 2", "Act 3")
        for (sizes in listOf(::fixedStsz, stz2(16), stz2(8), stz2(4))) {
            assertEquals(want, read(book(same, sizes = sizes)).map { it.title })
        }
        // Sizes that differ, in stz2 of 8 bits.
        val mixed = listOf(sample("Act 1"), sample("Second act"), sample("Act 3, the end"))
        assertEquals(listOf("Act 1", "Second act", "Act 3, the end"), read(book(mixed, sizes = stz2(8))).map { it.title })
    }

    @Test
    fun `titles in UTF-8 or UTF-16 by their byte order mark without NULs or blanks an empty one none`() {
        val samples = listOf(
            text("Café Lantern".encodeToByteArray()),
            text(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + string("灯台 Keeper", UTF16BE, terminated = false)),
            text(string("Little Endian", UTF16, terminated = false)),
            text(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Marked Eight".encodeToByteArray()),
            text("  Ends in a NUL\u0000".encodeToByteArray()),
            text(ByteArray(0)),
            text("   ".encodeToByteArray()),
        )
        assertEquals(
            listOf("Café Lantern", "灯台 Keeper", "Little Endian", "Marked Eight", "Ends in a NUL", null, null),
            read(book(samples)).map { it.title },
        )
    }

    @Test
    fun `a title longer than its sample keeps what the sample holds and a long title is read only so far`() {
        val clipped = u16(200) + "Short".encodeToByteArray()
        val titles = listOf(1_024, 1_025, 16_000).map { text("a".repeat(it).encodeToByteArray()) }
        val whole = "a".repeat(1_024)
        assertEquals(listOf("Short", whole, whole, whole), read(book(listOf(clipped) + titles)).map { it.title })
    }

    @Test
    fun `when an m4b has both and they disagree its QuickTime chapters are the ones`() {
        val nero = chpl(0L to "Nero One", 1_000L to "Nero Two")
        val bytes = book(listOf(sample("Track One"), sample("Track Two")), chpl = nero)
        assertEquals(listOf(Triple(0L, 4_000L, "Track One"), Triple(4_000L, 8_000L, "Track Two")), marks(read(bytes)))
    }

    @Test
    fun `only a text track named by chap is read the first of its references that has chapters`() {
        val titles = listOf(sample("Lantern One"), sample("Lantern Two"))
        // A video track (chapter pictures) named first, the text track second.
        assertEquals(listOf("Lantern One", "Lantern Two"), read(book(titles, references = listOf(3, 2), extraVideo = true)).map { it.title })
        // The audio track naming itself, a track that is not there, or a chapter track that is no text.
        assertEquals(emptyList(), read(book(titles, references = listOf(1))))
        assertEquals(emptyList(), read(book(titles, references = listOf(7))))
        assertEquals(emptyList(), read(book(titles, handler = "vide")))
        assertEquals(listOf("Lantern One", "Lantern Two"), read(book(titles, handler = "sbtl")).map { it.title })
    }

    @Test
    fun `the audio track's chap names the chapters ahead of a chap box on a track before it`() {
        val titles = listOf(sample("Lantern One"), sample("Lantern Two"))
        // A subtitle track ahead of the audio, naming itself: its one long line is no chapter list.
        assertEquals(listOf("Lantern One", "Lantern Two"), read(book(titles, subtitle = listOf(4))).map { it.title })
        // Named only from another track, the chapter track is still read.
        assertEquals(listOf("Lantern One", "Lantern Two"), read(book(titles, references = emptyList(), subtitle = listOf(2))).map { it.title })
    }

    @Test
    fun `at most the chapters a book may keep are read`() {
        val many = List(BookState.MAX_CHAPTERS + 50) { sample("Part $it", encd = false) }
        val read = read(book(many, ticks = List(many.size) { TIMESCALE }))
        assertEquals(BookState.MAX_CHAPTERS, read.size)
        assertEquals("Part ${BookState.MAX_CHAPTERS - 1}", read.last().title)
    }

    @Test
    fun `a chapter track past the cap says how many chapters it holds`() {
        val many = List(BookState.MAX_CHAPTERS + 50) { sample("Part $it", encd = false) }
        val read = quickTimeChapters(Bytes(book(many, ticks = List(many.size) { TIMESCALE })))
        assertEquals(BookState.MAX_CHAPTERS, read.chapters.size)
        assertEquals(BookState.MAX_CHAPTERS + 50L, read.count)
        assertEquals(3, quickTimeChapters(Bytes(book(List(3) { sample("Act 1", encd = false) }, sizes = stz2(4)))).count)
    }

    @Test
    fun `the iPhone's reader says how many chapters of a file it left out`() = runTest {
        val many = List(BookState.MAX_CHAPTERS + 50) { sample("Part $it", encd = false) }
        val read = readAsFile(book(many, ticks = List(many.size) { TIMESCALE }), many.size * 1_000L)
        assertEquals(BookState.MAX_CHAPTERS to 50, read?.let { it.chapters.size to it.leftOut })
    }

    @Test
    fun `the movie's length is read from its mvhd and is none when it says none`() {
        fun lengthMs(bytes: ByteArray) = quickTimeChapters(Bytes(bytes)).durationMs
        val bytes = book(listOf(sample("Lantern One")))
        assertNull(lengthMs(bytes))
        patch(bytes, "mvhd", 12, 1_000)
        patch(bytes, "mvhd", 16, 7_200_000)
        assertEquals(7_200_000L, lengthMs(bytes))
        patch(bytes, "mvhd", 16, 0xFFFF_FFFFL)
        assertNull(lengthMs(bytes))
        fun wide(ticks: Long) = box("moov", full("mvhd", 1, u64(0), u64(0), u32(600), u64(ticks), ByteArray(80)))
        assertEquals(40 * 3_600_000L, lengthMs(wide(600L * 40 * 3_600)))
        assertNull(lengthMs(wide(-1)))
        assertNull(lengthMs(wide(Long.MAX_VALUE)))
    }

    // Titles without a byte order mark

    /** On Android a pattern that repeats a group passes this too: only the iPhone's regex can tell the two apart. */
    @Test
    fun `a title in an older Windows code page reads as Arabic when it holds an Arabic word and else as Western`() {
        val titles = listOf(
            "Señor" to "5365f16f72", "Größe" to "4772f6df65", "São Paulo" to "53e36f205061756c6f", "niño" to "6e69f16f",
            "À la carte" to "c0206c61206361727465", "Café" to "436166e9", "Café à minuit" to "436166e920e0206d696e756974",
            "Síðasti kafli" to "53edf061737469206b61666c69", "Ráð" to "52e1f0", "Gæði" to "47e6f069", "Báðir" to "42e1f06972", "INTRODUÇÃO" to "494e54524f4455c7c34f",
            "Två" to "5476e5", "É" to "c9", "ß" to "df", "“Intro” – part 1" to "93496e74726f94209620706172742031",
            "الفصل الأول" to "c7e1ddd5e120c7e1c3e6e1", "مقدمة الكتاب" to "e3decfe3c920c7e1dfcac7c8",
            "Chapter 1 مقدمة" to "43686170746572203120e3decfe3c9", "كتاب" to "dfcac7c8", "باب" to "c8c7c8",
            "Chapter 1 كتاب" to "43686170746572203120dfcac7c8", "بابا" to "c8c7c8c7", "مُقَدِّمَة" to "e3f5def3cff6f8e3f3c9",
        )
        assertEquals(titles.map { it.first }, read(book(titles.map { (_, bytes) -> text(bytes.decodeHex().toByteArray()) })).map { it.title })
    }

    @Test
    fun `a title of Arabic letters alone is read however long it is`() = runTest {
        assertEquals("م".repeat(1_024), readAsFile(book(listOf(text(ByteArray(1_024) { 0xE3.toByte() }))), 4_000)?.chapters?.single()?.title)
    }

    // This records a known limit, not the wanted result: accented capitals are Arabic letters in windows-1256, so three in a row read as Arabic.
    @Test
    fun `records a known limit and not the goal of three accented capitals in a row reading as Arabic`() {
        val samples = listOf("43414e4349d34e20c1c9cd", "dec1cdd0").map { text(it.decodeHex().toByteArray()) }
        assertEquals(listOf("CANCIسN ءةح", "قءحذ"), read(book(samples)).map { it.title })
    }

    @Test
    fun `ASCII and well-formed UTF-8 titles read as they are up to a NUL`() {
        val titles = listOf("Chapter 1", "Señor Größe São Paulo", "الفصل الأول", "Chapter\u0000junk")
        assertEquals(titles.map { it.substringBefore('\u0000') }, read(book(titles.map { text(it.encodeToByteArray()) })).map { it.title })
    }

    @Test
    fun `UTF-8 cut at the read limit is still UTF-8`() {
        // The cut falls inside a letter of two, three and four bytes, after each of its bytes but the last.
        val long = listOf("a", "aa", "aaa").flatMap { start -> listOf("ب", "灯", "𝄞").map { start + it.repeat(600) } }
        read(book(long.map { text(it.encodeToByteArray()) })).zip(long).forEach { (chapter, title) -> assertEquals(title.take(200), chapter.title?.take(200)) }
    }

    @Test
    fun `a UTF-16 title without a byte order mark reads as its text in either byte order`() {
        val titles = listOf(
            "Chapter One", "مقدمة", "1. مقدمة", "Предисловие", "Größe", "Capítulo 1", "Café à minuit", "II", "III", "XX",
            // These are no UTF-8 either.
            "Über", "Été", "Ángel", "کتاب", "گل", "Ελλάδα", "שלום", "مُقَدِّمَة",
        )
        val samples = titles.flatMap { listOf(text(utf16(it, littleEndian = false)), text(utf16(it, littleEndian = true))) }
        assertEquals(titles.flatMap { listOf(it, it) }, read(book(samples)).map { it.title })
    }

    @Test
    fun `common titles ending in a line break or in a NUL and junk read as they are`() {
        val titles = (1..60).map { "Chapter $it" } + (1..20).map { "Part $it" } + (1..40).map { it.toString().padStart(2, '0') } + (1..40).map { "$it" } + listOf(
            "Prologue", "Epilogue", "Introduction", "Preface", "Foreword", "Afterword", "Credits", "Opening Credits", "End Credits", "Acknowledgments",
            "Dedication", "Interlude", "Appendix", "Contents", "Title", "Intro", "Outro", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight",
            "Nine", "Ten", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X",
            "Chapter One", "Chapter Two", "Chapter Three", "The Lantern Room", "The Low Tide", "Kapitel 1", "Capítulo 1", "الفصل 1", "فصل ١",
        )
        for (tail in listOf("\r", "\n", "\r\n", "\u000B", "\u0000junk", "\u0000\u0000\u0012\u0034")) {
            assertEquals(titles, read(book(titles.map { text((it + tail).encodeToByteArray()) })).map { it.title }, "tail ${tail.map { it.code }}")
        }
    }

    @Test
    fun `a line break inside a title is a space and a short title with one stays text`() {
        // The last one's bytes after its NUL repeat it, as UTF-16 of one letter would.
        val samples = listOf("Part\n", "AB\nC", "é\n", "AB\r\nC", "AA\u0000\u0000AA").map { text(it.encodeToByteArray()) }
        assertEquals(listOf("Part", "AB C", "é", "AB C", "AA"), read(book(samples)).map { it.title })
    }

    // Broken files

    @Test
    fun `counts far beyond the box are read only as far as the box goes`() {
        val titles = listOf(sample("Lantern One"), sample("Lantern Two"))
        val want = listOf("Lantern One", "Lantern Two")
        for ((type, at) in listOf("stts" to 4, "stsz" to 8, "stsc" to 4, "stco" to 4)) {
            val bytes = book(titles, chunks = listOf(2)).also { patch(it, type, at, 0xFFFF_FFFFL) }
            val read = read(bytes).map { it.title }
            assertTrue(read.size <= 2 && want.containsAll(read), "$type: $read")
        }
        // A chunk of four billion samples holds the two there are.
        assertEquals(want, read(book(titles, chunks = listOf(2)).also { patch(it, "stsc", 12, 0xFFFF_FFFFL) }).map { it.title })
    }

    @Test
    fun `a sample outside the file or too big for it is left out and the others kept`() {
        val titles = listOf(sample("Lantern One"), sample("Lantern Two"), sample("Lantern Three"))
        // The second chunk's offset past the end of the file.
        val far = book(titles).also { patch(it, "stco", 12, 0x7FFF_0000L) }
        assertEquals(listOf("Lantern One", "Lantern Three"), read(far).map { it.title })
        // The first sample four gigabytes long.
        val huge = book(titles).also { patch(it, "stsz", 12, 0xFFFF_FFFFL) }
        assertEquals(listOf("Lantern Two", "Lantern Three"), read(huge).map { it.title })
    }

    @Test
    fun `no timescale or no table is no chapters`() {
        val titles = listOf(sample("Lantern One"))
        assertEquals(emptyList(), read(book(titles).also { patch(it, "mdhd", 12, 0, last = true) }))
        for (type in listOf("stts", "stsz", "stsc", "stco")) {
            assertEquals(emptyList(), read(book(titles).also { rename(it, type, "free") }), type)
        }
    }

    @Test
    fun `a file cut short anywhere reads only chapters that are whole and never fails`() {
        val bytes = book(listOf(sample("Lantern One"), sample("Lantern Two"), sample("Lantern Three")))
        for (cut in 0..bytes.size) {
            val read = read(bytes.copyOf(cut)).map { it.title }
            assertEquals(listOf("Lantern One", "Lantern Two", "Lantern Three").take(read.size), read, "cut at $cut")
        }
        // Box sizes of 0 (to the end), 1 with no room for the 64-bit size, and below a header.
        for (size in listOf(0L, 1L, 4L, 7L)) {
            read(book(listOf(sample("Lantern One"))).also { patch(it, "trak", -8, size) })
        }
    }

    @Test
    fun `a read that gives no bytes ends the read at once and one that gives a byte at a time reads the whole book`() {
        val book = book(listOf(sample("Lantern One"), sample("Lantern Two")))
        // A file may give 0 bytes a read; one that never gives more is not asked again and again.
        val stalled = Bytes(book, most = 0)
        assertEquals(emptyList(), quickTimeChapters(stalled).chapters)
        assertEquals(1, stalled.reads)
        assertEquals(listOf("Lantern One", "Lantern Two"), quickTimeChapters(Bytes(book, most = 1)).chapters.map { it.title })
    }

    @Test
    fun `any byte of a book changed at random never fails the read nor reads more than there is`() {
        val random = Random(20261115)
        val shapes = listOf(
            fixture("lantern-qt-only.m4b"),
            book(listOf(sample("Lantern One"), sample("Lantern Two"), sample("Lantern Three"))),
            book(List(6) { sample("Part $it") }, chunks = listOf(2, 1, 3), moovLast = true, wide = true, version = 1, sizes = stz2(8)),
        )
        repeat(3_000) { round ->
            val bytes = shapes[round % shapes.size].copyOf()
            repeat(1 + random.nextInt(4)) { bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
            assertTrue(read(bytes).size <= 6)
        }
    }
}

/**
 * [bytes] as an open file that gives at most [most] bytes a read (none at all for 0), and after [GIVE_UP] reads its end, so
 * a reader that asks forever fails a test instead of hanging it.
 */
internal class Bytes(private val bytes: ByteArray, private val most: Int = Int.MAX_VALUE) : PayloadFile {
    var reads = 0
        private set

    override fun size(): Long = bytes.size.toLong()

    override fun read(at: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (++reads >= GIVE_UP || at >= bytes.size) return -1
        val count = minOf(length, most, bytes.size - at.toInt())
        bytes.copyInto(into, offset, at.toInt(), at.toInt() + count)
        return count
    }

    override fun close() = Unit

    private companion object {
        const val GIVE_UP: Int = 100_000
    }
}

// Boxes, by hand

private const val TIMESCALE = 22_050L

private fun u8(value: Int) = byteArrayOf(value.toByte())
private fun u16(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())
private fun u32(value: Long): ByteArray = Buffer().writeInt(value.toInt()).readByteArray()
private fun u64(value: Long): ByteArray = Buffer().writeLong(value).readByteArray()
private fun cat(parts: List<ByteArray>): ByteArray = parts.fold(ByteArray(0)) { all, part -> all + part }
private fun fourcc(type: String) = type.encodeToByteArray()

private fun box(type: String, vararg body: ByteArray): ByteArray = cat(body.toList()).let { cat(listOf(u32(8L + it.size), fourcc(type), it)) }

/** A full box: its version, no flags, then [body]. */
private fun full(type: String, version: Int, vararg body: ByteArray): ByteArray = box(type, u32(version.toLong() shl 24), *body)

/** A chapter sample: the text's 16-bit length and [bytes]. */
private fun text(bytes: ByteArray): ByteArray = u16(bytes.size) + bytes

/** [title] in UTF-16 of one byte order, without its mark. */
private fun utf16(title: String, littleEndian: Boolean): ByteArray =
    Buffer().apply { title.forEach { if (littleEndian) writeShortLe(it.code) else writeShort(it.code) } }.readByteArray()

/** A chapter sample as Apple's and ffmpeg's are: [title] in UTF-8, then (with [encd]) the encd atom saying so. */
private fun sample(title: String, encd: Boolean = true): ByteArray = text(title.encodeToByteArray()) + if (encd) box("encd", u32(0x100)) else ByteArray(0)

private fun stsz(sizes: List<Int>): ByteArray = full("stsz", 0, u32(0), u32(sizes.size.toLong()), *sizes.map { u32(it.toLong()) }.toTypedArray())

/** Every sample the same size, said once. */
private fun fixedStsz(sizes: List<Int>): ByteArray = full("stsz", 0, u32(sizes.first().toLong()), u32(sizes.size.toLong())).also { require(sizes.toSet().size == 1) }

/** stz2: each size in [bits], 4-bit ones two to a byte, the first in the high half. */
private fun stz2(bits: Int): (List<Int>) -> ByteArray = { sizes ->
    val packed = when (bits) {
        16 -> cat(sizes.map(::u16))
        8 -> cat(sizes.map(::u8))
        else -> cat(sizes.chunked(2).map { u8(it[0] shl 4 or (it.getOrNull(1) ?: 0)) })
    }
    full("stz2", 0, byteArrayOf(0, 0, 0, bits.toByte()), u32(sizes.size.toLong()), packed)
}

/** Nero chapters (moov/udta/chpl) as ffmpeg writes them: starts in 100 ns units, titles of a byte's length. */
private fun chpl(vararg marks: Pair<Long, String>): ByteArray =
    full("chpl", 1, u32(0), u8(marks.size), *marks.map { (ms, title) -> u64(ms * 10_000) + u8(title.length) + title.encodeToByteArray() }.toTypedArray())

private fun tkhd(version: Int, id: Int): ByteArray =
    if (version == 1) full("tkhd", 1, u64(0), u64(0), u32(id.toLong()), ByteArray(72)) else full("tkhd", 0, u32(0), u32(0), u32(id.toLong()), ByteArray(68))

private fun mdhd(version: Int, timescale: Long, duration: Long): ByteArray =
    if (version == 1) full("mdhd", 1, u64(0), u64(0), u32(timescale), u64(duration), u32(0)) else full("mdhd", 0, u32(0), u32(0), u32(timescale), u32(duration), u32(0))

private fun hdlr(handler: String): ByteArray = full("hdlr", 0, u32(0), fourcc(handler), ByteArray(12), byteArrayOf(0))

/** stts in runs of equal durations, as ffmpeg writes it (a LibriVox file has a run per chapter, as most differ). */
private fun stts(ticks: List<Long>): ByteArray {
    val runs = ticks.fold(listOf<Pair<Long, Long>>()) { runs, tick -> if (runs.lastOrNull()?.second == tick) runs.dropLast(1) + (runs.last().first + 1 to tick) else runs + (1L to tick) }
    return full("stts", 0, u32(runs.size.toLong()), *runs.map { (count, tick) -> u32(count) + u32(tick) }.toTypedArray())
}

/** stsc: a run for each change in [chunks] (samples in each chunk), as a muxer writes it. */
private fun stsc(chunks: List<Int>): ByteArray {
    val runs = chunks.withIndex().filter { (at, count) -> at == 0 || chunks[at - 1] != count }
    return full("stsc", 0, u32(runs.size.toLong()), *runs.map { (at, count) -> u32(at + 1L) + u32(count.toLong()) + u32(1) }.toTypedArray())
}

/**
 * A silent book with a QuickTime chapter track, as the real files have it: ftyp, moov (track 1 the audio, whose tref/chap
 * names [references], track 2 the chapters' text track, with the [handler] given), then mdat; or mdat first ([moovLast],
 * as ffmpeg writes). The text track's [samples] last [ticks] each in its [timescale], stored after the audio [chunks]
 * of them at a time. [wide]: a 64-bit mdat size and co64 offsets. [version]: tkhd and mdhd of version 1. [extraVideo]: a
 * track 3 with a video handler, as chapter pictures have. [subtitle]: a subtitle track 4 ahead of the audio, its one
 * sample the first one lasting the whole book, its chap box naming these.
 */
private fun book(
    samples: List<ByteArray>,
    ticks: List<Long> = samples.map { 4 * TIMESCALE },
    timescale: Long = TIMESCALE,
    chunks: List<Int> = samples.map { 1 },
    moovLast: Boolean = false,
    wide: Boolean = false,
    version: Int = 0,
    sizes: (List<Int>) -> ByteArray = ::stsz,
    handler: String = "text",
    references: List<Int> = listOf(2),
    extraVideo: Boolean = false,
    chpl: ByteArray? = null,
    subtitle: List<Int>? = null,
): ByteArray {
    require(chunks.sum() == samples.size)
    val ftyp = box("ftyp", fourcc("M4B "), u32(0x200), fourcc("M4B "), fourcc("mp42"), fourcc("isom"))
    val audio = ByteArray(64)
    val mdat = cat(listOf(audio) + samples)
    val mdatHeader = if (wide) 16 else 8
    fun moov(mdatAt: Long): ByteArray {
        val firsts = chunks.runningFold(0) { at, count -> at + count }.dropLast(1)
        val offsets = firsts.map { first -> mdatAt + mdatHeader + audio.size + samples.take(first).sumOf { it.size } }
        val chunkOffsets = if (wide) full("co64", 0, u32(offsets.size.toLong()), *offsets.map(::u64).toTypedArray()) else full("stco", 0, u32(offsets.size.toLong()), *offsets.map(::u32).toTypedArray())
        val stbl = box("stbl", full("stsd", 0, u32(1), box("text", ByteArray(51))), stts(ticks), sizes(samples.map { it.size }), stsc(chunks), chunkOffsets)
        val audioTrack = box(
            "trak",
            tkhd(version, 1),
            box("tref", box("chap", *references.map { u32(it.toLong()) }.toTypedArray())),
            box("mdia", mdhd(version, 44_100, 0), hdlr("soun"), box("minf", box("smhd", ByteArray(8)))),
        )
        val textTrack = box("trak", tkhd(version, 2), box("mdia", mdhd(version, timescale, ticks.sum()), hdlr(handler), box("minf", box("gmhd", ByteArray(8)), stbl)))
        val videoTrack = if (extraVideo) box("trak", tkhd(version, 3), box("mdia", mdhd(version, 600, 0), hdlr("vide"), box("minf", box("stbl", stts(listOf(600)), stsz(listOf(4)), stsc(listOf(1)), full("stco", 0, u32(1), u32(mdatAt + mdatHeader)))))) else ByteArray(0)
        val subtitleTrack = subtitle?.let { names ->
            val table = box("stbl", full("stsd", 0, u32(1), box("text", ByteArray(51))), stts(listOf(ticks.sum())), stsz(listOf(samples.first().size)), stsc(listOf(1)), full("stco", 0, u32(1), u32(offsets.first())))
            box("trak", tkhd(version, 4), box("tref", box("chap", *names.map { u32(it.toLong()) }.toTypedArray())), box("mdia", mdhd(version, timescale, ticks.sum()), hdlr("sbtl"), box("minf", box("gmhd", ByteArray(8)), table)))
        } ?: ByteArray(0)
        return box("moov", full("mvhd", 0, ByteArray(96)), subtitleTrack, audioTrack, textTrack, videoTrack, chpl?.let { box("udta", it) } ?: ByteArray(0))
    }
    val mdatBox = if (wide) cat(listOf(u32(1), fourcc("mdat"), u64(16L + mdat.size), mdat)) else box("mdat", mdat)
    if (moovLast) return cat(listOf(ftyp, mdatBox, moov(ftyp.size.toLong())))
    val size = moov(0).size.toLong()
    return cat(listOf(ftyp, moov(ftyp.size + size), mdatBox))
}

/** Writes [value] as 32 bits [at] bytes into the body of the first (or [last]) box of [type] in [bytes]. */
internal fun patch(bytes: ByteArray, type: String, at: Int, value: Long, last: Boolean = false) {
    val found = find(bytes, type, last)
    u32(value).copyInto(bytes, found + 4 + at)
}

/** Renames the first box of [type] in [bytes] to [to], its size kept. */
private fun rename(bytes: ByteArray, type: String, to: String) {
    fourcc(to).copyInto(bytes, find(bytes, type, last = false))
}

/** Where the type of the first (or [last]) box of [type] is in [bytes]; the titles here never hold a box's name. */
private fun find(bytes: ByteArray, type: String, last: Boolean): Int {
    val name = fourcc(type)
    val all = (0..bytes.size - 4).filter { at -> name.indices.all { bytes[at + it] == name[it] } }
    return checkNotNull(if (last) all.lastOrNull() else all.firstOrNull()) { "no $type box" }
}
