package app.lyrify.books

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

    private suspend fun read(file: File, durationMs: Long) = Media3Chapters(RuntimeEnvironment.getApplication()).read(file.absolutePath, durationMs)?.chapters

    /** The QuickTime fixture with an mvhd that says [seconds]. */
    private fun lasting(seconds: Int): File {
        val bytes = File("src/androidTest/assets/books/lantern-qt-only.m4b").readBytes()
        val mvhd = String(bytes, Charsets.ISO_8859_1).indexOf("mvhd") + 4
        ByteBuffer.wrap(bytes).putInt(mvhd + 16, ByteBuffer.wrap(bytes).getInt(mvhd + 12) * seconds)
        return folder.newFile().apply { writeBytes(bytes) }
    }

    @Test
    fun `a chapter past a short MediaStore length is kept when the file states its own length`() = runTest {
        val read = read(File("src/androidTest/assets/books/lantern-qt-only.m4b"), 6_000)
        assertEquals(listOf(0L, 4_000L, 8_000L), read?.map { it.startMs })
        assertEquals(listOf(4_000L, 8_000L), read?.dropLast(1)?.map { it.endMs })
    }

    @Test
    fun `a chapter Media3 reads past a short MediaStore length is kept within the length it reads`() = runTest {
        assertEquals(listOf(0L, 4_000L, 8_000L), read(File("src/androidTest/assets/books/lantern-chpl-only.m4b"), 6_000)?.map { it.startMs })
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
