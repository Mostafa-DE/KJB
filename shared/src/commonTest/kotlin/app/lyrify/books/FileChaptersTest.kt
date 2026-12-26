package app.lyrify.books

import app.lyrify.lyrics.EmbeddedLyrics
import app.lyrify.lyrics.LyricsTagFixtures
import app.lyrify.lyrics.LyricsTagFixtures.UTF16
import app.lyrify.lyrics.LyricsTagFixtures.UTF8
import app.lyrify.lyrics.LyricsTagFixtures.frame
import app.lyrify.lyrics.LyricsTagFixtures.string
import app.lyrify.lyrics.LyricsTagFixtures.unsynced
import app.lyrify.tags.PayloadHash
import app.lyrify.tags.TagFixtures
import app.lyrify.tags.TagFixtures.box
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.Deflater
import okio.DeflaterSink
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.use
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's chapter reader ([FileChapters]) on the books BookChaptersDeviceTest reads on Android, then on Nero lists and
 * ID3 tags built here. Made-up names only.
 */
class FileChaptersTest {
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-chapters-${Random.nextLong().toULong()}").also { FileSystem.SYSTEM.createDirectories(it) }

    @AfterTest
    fun deleteFolder() = FileSystem.SYSTEM.deleteRecursively(folder)

    private val three = listOf(Chapter(0, 4_000, "Chapter One"), Chapter(4_000, 8_000, "Chapter Two"), Chapter(8_000, 12_000, "Chapter Three"))

    private fun fixture(name: String): ByteArray = FileSystem.SYSTEM.read(bookFixtures() / name) { readByteArray() }

    private suspend fun readAll(bytes: ByteArray): ReadChapters? {
        val file = folder / "book"
        FileSystem.SYSTEM.write(file) { write(bytes) }
        return FileChapters({ it.toPath() }).read(file.toString(), 12_000)
    }

    private suspend fun read(bytes: ByteArray): List<Chapter>? = readAll(bytes)?.chapters

    // The device fixtures (tools/make_book_fixtures.py)

    @Test
    fun `an m4b's chapters are read with their start times`() = runTest {
        for (name in listOf("lantern-qt-only.m4b", "lantern-chpl-only.m4b", "lantern-both.m4b")) assertEquals(ReadChapters(three, leftOut = 0), readAll(fixture(name)), name)
    }

    @Test
    fun `an MP3's chapters are read with their start times`() = runTest {
        assertEquals(three, read(fixture("lantern-chap.mp3")))
    }

    @Test
    fun `a book without chapters has none and a file that is not there is not read`() = runTest {
        for (name in listOf("lantern-no-chapters.m4b", "plain-book.mp3")) assertEquals(emptyList(), read(fixture(name)), name)
        val logged = mutableListOf<String>()
        assertNull(FileChapters({ it.toPath() }, logged::add).read((folder / "missing.m4b").toString(), 12_000))
        assertEquals(1, logged.size)
    }

    @Test
    fun `a song's stored path is read from the file it names now and one that names none is not read`() = runTest {
        val file = folder / "moved"
        FileSystem.SYSTEM.write(file) { write(fixture("lantern-qt-only.m4b")) }
        val chapters = FileChapters({ path -> file.takeIf { path == "kjb-docs:/Lantern Tale.m4b" } })
        assertEquals(three, chapters.read("kjb-docs:/Lantern Tale.m4b", 12_000)?.chapters, "the file the stored path names")
        assertNull(chapters.read("kjb-docs:/gone.m4b", 12_000), "a stored path that names no file")
    }

    @Test
    fun `an m4b whose two kinds disagree has its QuickTime chapters`() = runTest {
        // The first letter of the chpl's first title: after its type, 9 bytes, a start and a length.
        fun changed(name: String): ByteArray = fixture(name).also { bytes ->
            val chpl = (0..bytes.size - 4).single { bytes.decodeToString(it, it + 4) == "chpl" }
            bytes[chpl + 4 + 9 + 9] = 'X'.code.toByte()
        }
        assertEquals("Xhapter One", read(changed("lantern-chpl-only.m4b"))?.first()?.title)
        assertEquals(three, read(changed("lantern-both.m4b")))
    }

    /** [bytes] with [value] in 32 bits [at] bytes into its mvhd's body. */
    private fun withMvhd(bytes: ByteArray, at: Int, value: Int): ByteArray = bytes.copyOf().also { copy ->
        val mvhd = (0..bytes.size - 4).single { bytes.decodeToString(it, it + 4) == "mvhd" }
        Buffer().writeInt(value).readByteArray().copyInto(copy, mvhd + 4 + at)
    }

    @Test
    fun `chapters are read within the library's length unless the file's own is over ten seconds longer and not broken`() = runTest {
        for (name in listOf("lantern-qt-only.m4b", "lantern-chpl-only.m4b")) {
            // The movie in ms: 12 s long, then other lengths.
            val file = folder / "book"
            suspend fun starts(movieMs: Int, libraryMs: Long): List<Long>? {
                FileSystem.SYSTEM.write(file) { write(withMvhd(withMvhd(fixture(name), 12, 1_000), 16, movieMs)) }
                return FileChapters({ it.toPath() }).read(file.toString(), libraryMs)?.chapters?.map { it.startMs }
            }
            assertEquals(listOf(0L, 4_000L), starts(12_000, 7_000), "$name, an end marker a second past the audio")
            assertEquals(listOf(0L, 4_000L, 8_000L), starts(12_000, 1_500), "$name, the library's length short")
            assertEquals(listOf(0L, 4_000L, 8_000L), starts(12_001, 2_000), "$name, just over ten seconds longer")
            assertEquals(listOf(0L), starts(12_000, 2_000), "$name, ten seconds longer")
            assertEquals(listOf(0L, 4_000L, 8_000L), starts(1_000, 12_000), "$name, the file's own short")
            assertEquals(listOf(0L, 4_000L, 8_000L), starts(60_000, 6_000), "$name, ten times the library's")
            assertEquals(listOf(0L, 4_000L), starts(60_001, 6_000), "$name, broken")
            assertEquals(listOf(0L, 4_000L), starts(6_000, 0), "$name, a length the library does not know")
        }
    }

    // Nero lists

    /** A chpl's body: it says it has [count] chapters and holds [marks], each a start in ms and a title. */
    private fun chpl(vararg marks: Pair<Long, String>, count: Int = marks.size): ByteArray {
        val list = Buffer().writeInt(1 shl 24).writeByte(0).writeInt(count)
        marks.forEach { (ms, title) -> list.writeLong(ms * 10_000).writeByte(title.encodeToByteArray().size).writeUtf8(title) }
        return list.readByteArray()
    }

    /** An MP4 whose chpl is [list]. */
    private fun nero(list: ByteArray): ByteArray =
        box("ftyp", "M4B ".encodeToByteArray(), ByteArray(4)) + box("moov", box("mvhd", ByteArray(100)), box("udta", box("chpl", list)))

    private fun nero(vararg marks: Pair<Long, String>, count: Int = marks.size): ByteArray = nero(chpl(*marks, count = count))

    @Test
    fun `a Nero list's titles are UTF-8 and its chapters come in time order each ending where the next starts`() = runTest {
        assertEquals(
            listOf(Chapter(0, 5_000, "Café Lantern"), Chapter(5_000, 9_500, null), Chapter(9_500, 12_000, "灯台 Keeper")),
            read(nero(9_500L to "灯台 Keeper", -1L to "Café Lantern", 5_000L to " ")),
        )
    }

    @Test
    fun `a Nero list cut short is no chapters and a long one is read only so far`() = runTest {
        assertEquals(1, read(nero(0L to "Lantern One"))?.size)
        assertEquals(emptyList(), read(nero(0L to "Lantern One", count = 2)))
        assertEquals(emptyList(), read(nero(0L to "Lantern One", count = Int.MIN_VALUE)))
        assertEquals(emptyList(), read(nero(count = 0)))
        // Its title says it is longer than the list, 12 bytes from the end; then the longest title there is.
        assertEquals(emptyList(), read(nero(0L to "Lantern One").also { it[it.size - 12] = 12 }))
        assertEquals(255, read(nero(0L to "a".repeat(255)))?.single()?.title?.length)
        val many = Array(BookState.MAX_CHAPTERS + 50) { it.toLong() to "Part $it" }
        assertEquals(BookState.MAX_CHAPTERS, read(nero(*many))?.size)
    }

    @Test
    fun `a Nero list cut at any byte is no chapters`() {
        val list = chpl(0L to "Lantern One", 5_000L to "灯台 Keeper")
        for (cut in list.indices) assertEquals(emptyList(), neroChapters(Bytes(nero(list.copyOf(cut)))), "cut at $cut")
    }

    // ID3 tags

    /** A CHAP frame's body: its [id], its times in ms, no byte offsets, then the frames [inside] it. */
    private fun chap(id: String, startMs: Int, endMs: Int, vararg inside: ByteArray): ByteArray =
        inside.fold(Buffer().writeUtf8(id).writeByte(0).writeInt(startMs).writeInt(endMs).writeInt(-1).writeInt(-1)) { out, frame -> out.write(frame) }.readByteArray()

    /** A CTOC frame's body listing [ids]; [root] when it is the tag's top table. */
    private fun ctoc(vararg ids: String, root: Boolean = true): ByteArray =
        ids.fold(Buffer().writeUtf8("toc").writeByte(0).writeByte(if (root) 3 else 1).writeByte(ids.size)) { out, id -> out.writeUtf8(id).writeByte(0) }.readByteArray()

    private fun title(text: String, encoding: Int = UTF8, version: Int = 4): ByteArray =
        frame("TIT2", byteArrayOf(encoding.toByte()) + string(text, encoding, terminated = false), version)

    @Test
    fun `ID3 chapters of either version come in time order titled by their first TIT2`() = runTest {
        for (version in listOf(3, 4)) {
            val tag = LyricsTagFixtures.mp3(
                frame("TIT2", byteArrayOf(0) + "Lantern Keeper".encodeToByteArray(), version),
                frame("CHAP", chap("c", 8_000, 12_000), version),
                frame("CHAP", chap("a", 0, 4_000, title("Café Lantern", UTF16, version), title("Later", UTF16, version)), version),
                frame("CHAP", chap("b", 4_000, 7_000, frame("WXXX", ByteArray(300), version), title("Lantern Two", UTF16, version)), version),
                version = version,
            )
            assertEquals(listOf(Chapter(0, 4_000, "Café Lantern"), Chapter(4_000, 7_000, "Lantern Two"), Chapter(8_000, 12_000, null)), read(tag), "2.$version")
        }
    }

    @Test
    fun `ID3 chapters that start together come as the root table lists them`() = runTest {
        val frames = arrayOf(
            frame("CTOC", ctoc("a", "b", "c", root = false)),
            frame("CHAP", chap("a", 0, 4_000, title("Lantern One"))),
            frame("CHAP", chap("b", 0, 6_000, title("Lantern Two"))),
            frame("CHAP", chap("c", 0, 8_000, title("Lantern Three"))),
        )
        assertEquals(listOf("Lantern One", "Lantern Two", "Lantern Three"), read(LyricsTagFixtures.mp3(*frames))?.map { it.title })
        assertEquals(listOf("Lantern Three", "Lantern One", "Lantern Two"), read(LyricsTagFixtures.mp3(*frames, frame("CTOC", ctoc("c", "a"))))?.map { it.title })
    }

    @Test
    fun `ID3 chapters with huge ids still come as the root table lists them`() = runTest {
        suspend fun titles(one: String, two: String) = read(LyricsTagFixtures.mp3(frame("CHAP", chap(one, 0, 4_000, title("Lantern One"))), frame("CHAP", chap(two, 0, 6_000, title("Lantern Two"))), frame("CTOC", ctoc(two, one))))?.map { it.title }

        assertEquals(listOf("Lantern Two", "Lantern One"), titles("a".repeat(2_000), "b".repeat(2_000)))
        // Only 1,024 characters of an id are kept, so two alike that far are one and stay as the file has them.
        assertEquals(listOf("Lantern One", "Lantern Two"), titles("c".repeat(1_024) + "a", "c".repeat(1_024) + "b"))
    }

    @Test
    fun `an ID3 chapter cut short or that ends before it starts is left out and the others kept`() = runTest {
        val tag = LyricsTagFixtures.mp3(
            frame("CHAP", chap("a", 4_000, 3_000, title("Backwards"))),
            frame("CHAP", chap("b", 0, 4_000).copyOf(17)),
            frame("CHAP", "no end".encodeToByteArray()),
            frame("CHAP", ByteArray(0)),
            frame("CTOC", ctoc("a", "b").copyOf(5)),
            frame("CHAP", chap("c", 1_000, 5_000, title("Lantern One"))),
        )
        assertEquals(listOf(Chapter(1_000, 5_000, "Lantern One")), read(tag))
    }

    @Test
    fun `an ID3 chapter or root table cut at any byte loses only what is not whole`() {
        fun read(vararg frames: ByteArray) = EmbeddedLyrics.id3Chapters(Bytes(LyricsTagFixtures.mp3(*frames)))

        val chapter = chap("a", 0, 4_000, title("Lantern One"))
        // Its id and four numbers come to 18 bytes, then its title's frame.
        for (cut in chapter.indices) assertEquals(if (cut < 18) emptyList() else listOf(Chapter(0, 4_000, null)), read(frame("CHAP", chapter.copyOf(cut))), "chapter cut at $cut")

        val chapters = arrayOf(frame("CHAP", chap("a", 0, 4_000)), frame("CHAP", chap("b", 0, 6_000)))
        val table = ctoc("b", "a")
        assertEquals(listOf(6_000L, 4_000L), read(*chapters, frame("CTOC", table)).map { it.endMs })
        // Its last byte only ends the last id.
        for (cut in 0 until table.size - 1) assertEquals(listOf(4_000L, 6_000L), read(*chapters, frame("CTOC", table.copyOf(cut))).map { it.endMs }, "table cut at $cut")
    }

    @Test
    fun `any byte of a Nero list or an ID3 tag changed at random never fails the read`() {
        val random = Random(20261225)
        val m4b = fixture("lantern-chpl-only.m4b")
        val mp3 = fixture("lantern-chap.mp3")
        // The MP3's tag is its first 303 bytes.
        fun changed(bytes: ByteArray, until: Int) = Bytes(bytes.copyOf().also { copy -> repeat(1 + random.nextInt(4)) { copy[random.nextInt(until)] = random.nextInt(256).toByte() } })
        repeat(3_000) {
            assertTrue(neroChapters(changed(m4b, m4b.size)).size <= 6)
            assertTrue(EmbeddedLyrics.id3Chapters(changed(mp3, 303)).size <= 6)
        }
    }

    @Test
    fun `an unsynchronised ID3 chapter with a large picture is read in either version`() = runTest {
        for (version in listOf(3, 4)) {
            val chapter = chap("a", 0, 4_000, frame("APIC", Random(4).nextBytes(600_000), version), title("Lantern One", UTF16, version))
            // 2.3 unsynchronises the whole tag, 2.4 a frame.
            val tag = if (version == 3) {
                TagFixtures.id3v2(unsynced(frame("CHAP", chapter, version)), version).also { it[5] = 0x80.toByte() }
            } else {
                TagFixtures.id3v2(frame("CHAP", unsynced(chapter), flags = 0x02), version)
            }
            assertEquals(listOf(Chapter(0, 4_000, "Lantern One")), read(TagFixtures.mp3(tag)), "2.$version")
        }
    }

    @Test
    fun `an ID3 chapter with a large picture is read and a compressed one left out as Media3 skips it`() = runTest {
        // Compressed as ID3v2.3 has it: its size, then zlib.
        val chapter = chap("b", 4_000, 8_000, title("Lantern Two", UTF16, version = 3))
        val packed = Buffer().writeInt(chapter.size).also { out -> DeflaterSink(out, Deflater()).use { it.write(Buffer().write(chapter), chapter.size.toLong()) } }.readByteArray()
        val picture = frame("APIC", Random(4).nextBytes(3_000_000), version = 3)
        val tag = LyricsTagFixtures.mp3(
            frame("CHAP", chap("a", 0, 4_000, picture, title("Lantern One", UTF16, version = 3)), version = 3),
            frame("CHAP", packed, version = 3, flags = 0x80),
            frame("CHAP", chap("c", 8_000, 12_000, frame("TIT2", packed, version = 3, flags = 0x80), title("Lantern Three", UTF16, version = 3)), version = 3),
            version = 3,
        )
        assertEquals(listOf(Chapter(0, 4_000, "Lantern One"), Chapter(8_000, 12_000, "Lantern Three")), read(tag))
    }

    @Test
    fun `only so many ID3 chapters are read`() {
        val file = folder / "book.mp3"
        FileSystem.SYSTEM.write(file) { write(LyricsTagFixtures.mp3(*Array(BookState.MAX_CHAPTERS + 5) { frame("CHAP", chap("a", it, it)) })) }
        assertEquals(BookState.MAX_CHAPTERS, PayloadHash.handle(file).use { EmbeddedLyrics.id3Chapters(it) }.size)
    }

    @Test
    fun `a huge ID3 chapter title is not kept whole`() = runTest {
        assertEquals("a".repeat(1_024), read(LyricsTagFixtures.mp3(frame("CHAP", chap("a", 0, 4_000, title(" " + "a".repeat(300_000))))))?.single()?.title)
    }

    @Test
    fun `a FLAC's chapters are read from its comments`() = runTest {
        val book = LyricsTagFixtures.flac("TITLE" to "Lantern Keeper", "CHAPTER002" to "00:00:04.000", "chapter002name" to "Lantern Two", "CHAPTER001" to "00:00:00.000", "CHAPTER001NAME" to "Lantern One")

        assertEquals(listOf(Chapter(0, 4_000, "Lantern One"), Chapter(4_000, 12_000, "Lantern Two")), read(book))
    }
}
