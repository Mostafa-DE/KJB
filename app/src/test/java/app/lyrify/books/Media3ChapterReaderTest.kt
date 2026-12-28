package app.lyrify.books

import app.lyrify.tags.TagFixtures.box
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer

/** The app's chapter reader ([Media3Chapters]) on the device fixtures (tools/make_book_fixtures.py), 12 s long. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Media3ChapterReaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private suspend fun readAll(file: File, durationMs: Long) = Media3Chapters(RuntimeEnvironment.getApplication()).read(file.absolutePath, durationMs)

    private suspend fun read(file: File, durationMs: Long) = readAll(file, durationMs)?.chapters

    /** The QuickTime fixture with an mvhd that says [seconds]. */
    private fun lasting(seconds: Int): File {
        val bytes = File("src/androidTest/assets/books/lantern-qt-only.m4b").readBytes()
        val mvhd = String(bytes, Charsets.ISO_8859_1).indexOf("mvhd") + 4
        ByteBuffer.wrap(bytes).putInt(mvhd + 16, ByteBuffer.wrap(bytes).getInt(mvhd + 12) * seconds)
        return folder.newFile().apply { writeBytes(bytes) }
    }

    @Test
    fun `a chapter past a short MediaStore length is kept when the file states its own length`() = runTest {
        val read = read(File("src/androidTest/assets/books/lantern-qt-only.m4b"), 1_500)
        assertEquals(listOf(0L, 4_000L, 8_000L), read?.map { it.startMs })
        assertEquals(listOf(4_000L, 8_000L), read?.dropLast(1)?.map { it.endMs })
    }

    @Test
    fun `a chapter Media3 reads past a short MediaStore length is kept within the length it reads`() = runTest {
        assertEquals(listOf(0L, 4_000L, 8_000L), read(File("src/androidTest/assets/books/lantern-chpl-only.m4b"), 1_500)?.map { it.startMs })
    }

    @Test
    fun `a length Media3 reads that is over ten times MediaStore's is not the book's length`() = runTest {
        for (name in listOf("lantern-chpl-only.m4b", "lantern-chap.mp3", "lantern-chapters.ogg", "lantern-chapters.opus")) {
            val file = File("src/androidTest/assets/books/$name")
            assertEquals(name, listOf(listOf(0L, 4_000L, 8_000L), listOf(0L)), listOf(1_500L, 1_100L).map { length -> read(file, length)?.map { it.startMs } })
        }
    }

    @Test
    fun `an end marker a second past MediaStore's length is left out`() = runTest {
        for (name in listOf("lantern-qt-only.m4b", "lantern-chpl-only.m4b")) {
            assertEquals(name, listOf(0L to 4_000L, 4_000L to 7_000L), read(File("src/androidTest/assets/books/$name"), 7_000)?.map { it.startMs to it.endMs })
        }
    }

    @Test
    fun `the reader says how many chapters of a file it left out`() = runTest {
        fun ints(vararg values: Int): ByteArray = ByteBuffer.allocate(4 * values.size).apply { values.forEach(::putInt) }.array()
        val count = BookState.MAX_CHAPTERS + 50
        // A sample's text after its 16-bit length; the first is past the ftyp's 16 bytes and the mdat's 8.
        val title = byteArrayOf(0, 4) + "Part".toByteArray()
        fun media(handler: String, vararg inside: ByteArray) = box("mdia", box("mdhd", ints(0, 0, 0, 1_000, count * 1_000, 0)), box("hdlr", ints(0, 0), handler.toByteArray(), ByteArray(13)), *inside)
        val table = box("stbl", box("stts", ints(0, 1, count, 1_000)), box("stsz", ints(0, title.size, count)), box("stsc", ints(0, 1, 1, count, 1)), box("stco", ints(0, 1, 24)))
        val moov = box(
            "moov",
            box("trak", box("tkhd", ints(0, 0, 0, 1), ByteArray(68)), box("tref", box("chap", ints(2))), media("soun")),
            box("trak", box("tkhd", ints(0, 0, 0, 2), ByteArray(68)), media("text", box("minf", table))),
        )
        val file = folder.newFile().apply { writeBytes(box("ftyp", "M4B ".toByteArray(), ByteArray(4)) + box("mdat", *Array(count) { title }) + moov) }
        assertEquals(BookState.MAX_CHAPTERS to 50, readAll(file, count * 1_000L)?.let { it.chapters.size to it.leftOut })
    }

    @Test
    fun `a chapter past a short mvhd is kept within MediaStore's length`() = runTest {
        assertEquals(listOf(0L, 4_000L, 8_000L), read(lasting(1), 12_000)?.map { it.startMs })
    }

    @Test
    fun `an mvhd over ten times MediaStore's length is not the book's length`() = runTest {
        assertEquals(listOf(0L, 4_000L), read(lasting(1_000), 6_000)?.map { it.startMs })
        assertEquals(listOf(0L, 4_000L, 8_000L), read(lasting(50), 6_000)?.map { it.startMs })
    }
}
