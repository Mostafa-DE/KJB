package app.lyrify.ui

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 5.1's crash marker: a render KJB died in is counted once at the next open, and a PDF that died twice asks before it opens. */
class CrashMarkTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val key = "bytes:" + "ab".repeat(32)

    @Test
    fun `a render KJB died in is counted once, at the next open`() {
        assertEquals(0, RenderMarks(folder.root).opened(key))
        RenderMarks(folder.root).rendering(key)
        assertEquals(1, RenderMarks(folder.root).opened(key))
        assertEquals(1, RenderMarks(folder.root).opened(key))
    }

    @Test
    fun `a render that ends leaves no mark`() {
        val marks = RenderMarks(folder.root)
        marks.rendering(key)
        marks.rendered(key)
        assertEquals(0, RenderMarks(folder.root).opened(key))
    }

    @Test
    fun `a PDF that died twice asks before it opens, and another PDF opens`() {
        repeat(2) {
            RenderMarks(folder.root).opened(key)
            RenderMarks(folder.root).rendering(key)
        }
        assertEquals(RenderMarks.MAX_DEATHS, RenderMarks(folder.root).opened(key))
        assertEquals(0, RenderMarks(folder.root).opened("bytes:" + "cd".repeat(32)))
    }
}
