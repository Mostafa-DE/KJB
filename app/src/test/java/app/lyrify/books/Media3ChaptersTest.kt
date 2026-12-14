package app.lyrify.books

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The app's chapter reader ([Media3Chapters]) on the device fixtures (tools/make_book_fixtures.py). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Media3ChaptersTest {
    // Books audit B14: MediaStore's length can be short; a chapter that starts before the file's own end is kept.
    @Test
    fun `a chapter past a short MediaStore length is kept when the file states its own length`() = runTest {
        val file = File("src/androidTest/assets/books/lantern-qt-only.m4b")
        val read = Media3Chapters(RuntimeEnvironment.getApplication()).read(file.absolutePath, 6_000)
        assertEquals(listOf(0L, 4_000L, 8_000L), read?.chapters?.map { it.startMs })
        assertEquals(listOf(4_000L, 8_000L), read?.chapters?.dropLast(1)?.map { it.endMs })
    }
}
