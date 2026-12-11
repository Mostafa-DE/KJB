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

/**
 * 5.1's crash marker: a render KJB died in is counted once at the next open, a render this process still runs (a turn of
 * the screen) is no death, a render that throws (out of memory too) is caught and counted, a whole page drawn resets the
 * count, a PDF that died twice asks before it opens, and no page bitmap is larger than the cache.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashMarkTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val key = "bytes:" + "ab".repeat(32)

    private fun marks(process: String = NOW) = RenderMarks(folder.root, process)

    @Test
    fun `a render KJB died in is counted once, at the next open`() {
        assertEquals(0, marks().opened(key))
        // The open of the next process, while the mark of the one that died is there.
        assertEquals(1, marks(BEFORE).drawn(key, whole = false) { marks().opened(key) })
        assertEquals(1, marks().opened(key))
    }

    @Test
    fun `a turn of the screen while a page is drawn is no death`() {
        assertEquals(0, marks().drawn(key, whole = false) { marks().opened(key) })
        assertEquals(0, marks().opened(key))
    }

    @Test
    fun `a render that runs out of memory is caught, counted once, and the page shows it couldn't be drawn`() {
        assertNull(marks().drawn<Unit>(key, whole = true) { throw OutOfMemoryError("Kit's huge page") })
        assertEquals(1, marks().opened(key))
        assertEquals(1, marks(LATER).opened(key))
    }

    @Test
    fun `a whole page drawn after a death resets the count, and a tile does not`() {
        marks().drawn<Unit>(key, whole = true) { throw IllegalStateException("Auk's broken page") }
        marks().drawn(key, whole = false) { "tile" }
        assertEquals(1, marks().opened(key))
        assertEquals("page", marks().drawn(key, whole = true) { "page" })
        assertEquals(0, marks().opened(key))
    }

    @Test
    fun `a PDF that died twice asks before it opens, and another PDF opens`() {
        repeat(2) { marks().drawn<Unit>(key, whole = true) { throw OutOfMemoryError() } }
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
