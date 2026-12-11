package app.lyrify.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 5.1's crash marker: a render KJB died in is counted once at the next open, a render this process still runs (a turn of
 * the screen) is no death, a render that throws (out of memory too) is caught and counted, the count starts over only
 * when the page that died is drawn whole or the reader closes with no death, a PDF that died twice asks before it opens,
 * and no page bitmap is larger than the cache.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashMarkTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val key = "bytes:" + "ab".repeat(32)

    private fun marks(process: String = NOW) = RenderMarks(folder.root, process)

    /** KJB died in [process]'s render of [page]: its mark is left for the next open. */
    private fun diesOn(page: Int, process: String) = File(folder.root, "${"ab".repeat(32)}.mark").writeText("$process\n$page")

    @Test
    fun `a render KJB died in is counted once, at the next open`() {
        assertEquals(0, marks().opened(key))
        // The open of the next process, while the mark of the one that died is there.
        assertEquals(1, marks(BEFORE).drawn(key, 5, whole = false) { marks().opened(key) })
        assertEquals(1, marks().opened(key))
    }

    @Test
    fun `a turn of the screen while a page is drawn is no death`() {
        assertEquals(0, marks().drawn(key, 3, whole = false) { marks().opened(key) })
        assertEquals(0, marks().opened(key))
    }

    @Test
    fun `a render that runs out of memory is caught, counted once, and the page shows it couldn't be drawn`() {
        assertNull(marks().drawn<Unit>(key, 7, whole = true) { throw OutOfMemoryError("Kit's huge page") })
        assertEquals(1, marks().opened(key))
        assertEquals(1, marks(LATER).opened(key))
    }

    @Test
    fun `Kit's book dies on page 5 each open, past a page 4 drawn whole, and asks before the next`() {
        diesOn(5, BEFORE)
        assertEquals(1, marks(NOW).opened(key))
        // The next open draws page 4 whole, then dies on page 5 again.
        assertEquals(Unit, marks(NOW).drawn(key, 4, whole = true) {})
        diesOn(5, NOW)
        assertEquals(RenderMarks.MAX_DEATHS, marks(LATER).opened(key))
    }

    @Test
    fun `the page that died drawn whole starts the count over, and a tile of it does not`() {
        marks().drawn<Unit>(key, 5, whole = true) { throw IllegalStateException("Auk's broken page") }
        marks().drawn(key, 5, whole = false) { "tile" }
        assertEquals(1, marks(LATER).opened(key))
        assertEquals("page", marks().drawn(key, 5, whole = true) { "page" })
        assertEquals(0, marks(LATER).opened(key))
    }

    @Test
    fun `a reader closed with no death starts the count over, and one that had a death does not`() {
        diesOn(5, BEFORE)
        val now = marks(NOW)
        assertEquals(1, now.opened(key))
        now.closed(key)
        assertEquals(0, marks(LATER).opened(key))
        now.drawn<Unit>(key, 2, whole = true) { throw OutOfMemoryError() }
        now.closed(key)
        assertEquals(1, marks(LATER).opened(key))
    }

    @Test
    fun `a death caught before a turn of the phone still keeps the count when the turned reader closes`() {
        marks(NOW).drawn<Unit>(key, 2, whole = true) { throw OutOfMemoryError() }
        // The reader made after the turn has marks of its own, in the same process.
        marks(NOW).closed(key)
        assertEquals(1, marks(LATER).opened(key))
    }

    @Test
    fun `a reading with a death keeps the count when it closes, and a later reading closed with no death starts it over`() {
        marks(NOW).drawn<Unit>(key, 300, whole = false) { throw OutOfMemoryError() }
        marks(NOW).closed(key)
        assertEquals(1, marks(LATER).opened(key))
        // Auk reads the book again, days later in the same process, and closes it with no death.
        marks(NOW).closed(key)
        assertEquals(0, marks(LATER).opened(key))
    }

    @Test
    fun `a PDF that died twice asks before it opens, and another PDF opens`() {
        repeat(2) { marks().drawn<Unit>(key, 9, whole = true) { throw OutOfMemoryError() } }
        assertEquals(RenderMarks.MAX_DEATHS, marks(LATER).opened(key))
        assertEquals(0, marks(LATER).opened("bytes:" + "cd".repeat(32)))
    }

    @Test
    fun `a giant page is drawn within the cache's budget, its shape kept`() {
        val budget = 128 * 1024 * 1024 / 8
        // Wren's 200 by 1000 inch poster at the reader's 1440 pixels wide, five times as tall as wide (PdfPages' bound).
        val size = withinBudget(1440, 7200, budget)
        assertTrue("$size", size.width.toLong() * size.height * 4 <= budget)
        assertEquals(1440f / 7200, size.width.toFloat() / size.height, 0.01f)
        // A tile of a page zoomed five times stays within it too, and a page that fits keeps its size.
        val tile = withinBudget(7200, 9000, budget)
        assertTrue("$tile", tile.width.toLong() * tile.height * 4 <= budget)
        assertEquals(1080 to 1440, withinBudget(1080, 1440, budget).let { it.width to it.height })
    }

    private companion object {
        const val BEFORE = "101:5000"
        const val NOW = "202:9000"
        const val LATER = "303:12000"
    }
}
