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

/** The app's chapter reader ([Media3Chapters]) on the device fixtures (tools/make_book_fixtures.py). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Media3ChaptersTest {
    @get:Rule
    val folder = TemporaryFolder()

    // Books audit B14: MediaStore's length can be short; a chapter that starts before the file's own end is kept.
    @Test
    fun `a chapter past a short MediaStore length is kept when the file states its own length`() = runTest {
        val file = File("src/androidTest/assets/books/lantern-qt-only.m4b")
        val read = Media3Chapters(RuntimeEnvironment.getApplication()).read(file.absolutePath, 6_000)
        assertEquals(listOf(0L, 4_000L, 8_000L), read?.chapters?.map { it.startMs })
        assertEquals(listOf(4_000L, 8_000L), read?.chapters?.dropLast(1)?.map { it.endMs })
    }

    // Books audit round 2: a short mvhd never drops chapters that MediaStore's length keeps.
    @Test
    fun `a chapter past a short mvhd is kept within MediaStore's length`() = runTest {
        val bytes = File("src/androidTest/assets/books/lantern-qt-only.m4b").readBytes()
        val mvhd = String(bytes, Charsets.ISO_8859_1).indexOf("mvhd") + 4
        val scale = ByteBuffer.wrap(bytes).getInt(mvhd + 12)
        ByteBuffer.wrap(bytes).putInt(mvhd + 16, scale)
        val file = folder.newFile("short.m4b").apply { writeBytes(bytes) }
        val read = Media3Chapters(RuntimeEnvironment.getApplication()).read(file.absolutePath, 12_000)
        assertEquals(listOf(0L, 4_000L, 8_000L), read?.chapters?.map { it.startMs })
    }

    // Books audit round 3: an mvhd over ten times MediaStore's length is broken, and keeps no chapter past MediaStore's.
    @Test
    fun `an mvhd over ten times MediaStore's length is not the book's length`() = runTest {
        suspend fun starts(mvhdSeconds: Int): List<Long>? {
            val bytes = File("src/androidTest/assets/books/lantern-qt-only.m4b").readBytes()
            val mvhd = String(bytes, Charsets.ISO_8859_1).indexOf("mvhd") + 4
            ByteBuffer.wrap(bytes).putInt(mvhd + 16, ByteBuffer.wrap(bytes).getInt(mvhd + 12) * mvhdSeconds)
            val file = folder.newFile().apply { writeBytes(bytes) }
            return Media3Chapters(RuntimeEnvironment.getApplication()).read(file.absolutePath, 6_000)?.chapters?.map { it.startMs }
        }
        assertEquals(listOf(0L, 4_000L), starts(1_000))
        assertEquals(listOf(0L, 4_000L, 8_000L), starts(50))
    }
}
