package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import app.lyrify.reading.Ocr
import app.lyrify.reading.PageSource
import app.lyrify.reading.PageText
import app.lyrify.reading.PageWords
import app.lyrify.reading.PdfText
import app.lyrify.reading.ReaderLook
import app.lyrify.reading.TextBox
import app.lyrify.reading.TextDir
import app.lyrify.reading.TextLine
import app.lyrify.reading.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The reader's pages on screen (4.3, 4.4, 4.8): a scroll within a page and a sideways pan are reading time, and Rotate
 * page selects the word under the finger at every quarter turn. Pages here have text and no drawing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class ReaderPagesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var touches = 0
    private var selected: PageWords? = null
    private val look = mutableStateOf(ReaderLook())
    private var drawn: ReaderLook? = null

    private fun pages(zoom: Float = 1f, texts: Map<Int, PageText> = (0 until 3).associateWith(::page)): LazyListState {
        lateinit var list: LazyListState
        compose.setContent {
            list = rememberLazyListState()
            LyrifyTheme {
                ReaderPages(3, null, texts, list, PaddingValues(), null, emptyMap(), emptyList(), look.value, remember { mutableFloatStateOf(zoom) }, TITLE, { touches++ }, { selected = it }, {})
                SideEffect { drawn = look.value }
            }
        }
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithContentDescription("Page 1 of 3, $TITLE").fetchSemanticsNodes().isNotEmpty() }
        return list
    }

    @Test
    fun `a scroll within a page is reading time`() {
        val list = pages()
        compose.onNodeWithContentDescription("Page 1 of 3, $TITLE").performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f) }
        compose.waitUntil(TIMEOUT_MS) { list.firstVisibleItemScrollOffset > 0 }
        assertEquals(0, list.firstVisibleItemIndex)
        assertTrue("${list.firstVisibleItemScrollOffset}", list.firstVisibleItemScrollOffset > 0)
        assertTrue("$touches touches", touches > 0)
    }

    @Test
    fun `a sideways pan of a zoomed page is reading time`() {
        pages(zoom = 2f)
        val page = compose.onNodeWithContentDescription("Page 1 of 3, $TITLE")
        val before = page.fetchSemanticsNode().positionInRoot.x
        // On the screen's middle: the zoomed page is twice the screen wide.
        compose.onRoot().performTouchInput { swipeLeft(startX = centerX, endX = centerX - 300f) }
        compose.waitUntil(TIMEOUT_MS) { page.fetchSemanticsNode().positionInRoot.x < before }
        assertTrue("the page moved from $before", page.fetchSemanticsNode().positionInRoot.x < before)
        assertTrue("$touches touches", touches > 0)
    }

    @Test
    fun `a long press on a turned page selects the word under the finger at every quarter turn`() {
        pages()
        (0..3).forEach { turns ->
            selected = null
            compose.runOnUiThread {
                look.value = ReaderLook(turns = mapOf(0 to turns))
                Snapshot.sendApplyNotifications()
            }
            compose.waitUntil(TIMEOUT_MS) { drawn == look.value }
            val place = compose.onNodeWithContentDescription("Page 1 of 3, $TITLE").fetchSemanticsNode().boundsInRoot
            // Kit's word, top left on the upright page, wherever the turn puts it on screen.
            val at = turned(0.15f, 0.085f, turns, place.width, place.height)
            compose.onRoot().performTouchInput { longClick(Offset(place.left + at.x, place.top + at.y)) }
            compose.waitUntil(TIMEOUT_MS) { selected != null }
            assertEquals("$turns quarter turns", PageWords(0, 0, 0, 0), selected)
        }
    }

    @Test
    fun `an OCR page under the confidence line says its text may be imperfect, and a surer one does not`() {
        val ocr = page(0).copy(source = PageSource.OCR, layer = Ocr.LAYER)
        pages(texts = mapOf(0 to ocr.copy(confidence = Ocr.IMPERFECT - 0.1f), 1 to ocr.copy(page = 1, confidence = Ocr.IMPERFECT + 0.05f), 2 to page(2)))
        compose.onAllNodesWithText("Text may be imperfect").assertCountEquals(1)
        compose.onNodeWithText("Text may be imperfect").assertIsDisplayed()
    }

    @Test
    fun `the reader's writes outlive a turn of the phone, and its session is written when it shows`() {
        // Robolectric draws no PDF page, so the reader itself runs on a phone (ReaderDeviceTest); here, its source.
        val reader = File("src/main/java/app/lyrify/ui/ReaderScreen.kt").readText().substringAfter("private fun ReaderBook(").substringBefore("\n}\n")
        assertEquals(emptyList<String>(), Regex("scope\\.launch \\{\\s*(ShelfGraph\\.change|settings\\.put)").findAll(reader).map { it.value }.toList())
        // The fifth: a whole read's text hash (3.2).
        assertEquals(5, Regex("Lyrify\\.background\\.launch \\{ (ShelfGraph\\.change|settings\\.put|placeWrites\\.withLock)").findAll(reader).count())
        // The cache read again when a read ends runs on a scope that is still alive, not the effect's, which has ended.
        val ended = reader.substringAfter("override fun ended(").substringBefore("\n            }\n")
        assertTrue(ended.contains("Lyrify.background.launch {"))
        assertFalse(Regex("(?m)^\\s+launch \\{").containsMatchIn(ended))
        // A place still settling is written when the reader goes, a turn of the phone too.
        assertTrue(reader.contains("onDispose { writePlace() }"))
        // A turn comes back to the reader's own last place, written yet or not, before the shelf's, which may not have it yet.
        // Kept in a plain holder, not a state read in composition, so a scroll never recomposes the reader.
        assertTrue(reader.contains("val here = rememberSaveable(key, saver = "))
        assertTrue(reader.contains("val place = remember(key) { here.get() ?: shelf.groupPlace(members)"))
        // 5.1's count is read on RENDER, behind a calm close's reset still queued there, never beside it.
        assertTrue(File("src/main/java/app/lyrify/ui/ReaderScreen.kt").readText().contains("withContext(RENDER) { marks.opened(key) }"))
        assertTrue(reader.substringAfter("LifecycleResumeEffect(Unit) {").substringBefore("onPauseOrDispose").contains("save()"))
        assertFalse(reader.substringAfter("val save by rememberUpdatedState {").substringBefore("\n    }\n").contains("if (ms > 0)"))
        // 4.8: one session per open, so the turn's new reader goes on with the same one, its time and its pages.
        listOf("val time = rememberSaveable(saver = ReadTime.Saver)", "val seen = rememberSaveable", "val session = ShelfId(rememberSaveable", "val opened = rememberSaveable").forEach {
            assertTrue(it, reader.contains(it))
        }
    }

    /** Where the page's point ([u], [v], shares of the upright page) shows when the page is turned [turns] quarters clockwise in a place [w] by [h]. */
    private fun turned(u: Float, v: Float, turns: Int, w: Float, h: Float): Offset {
        val (uw, uh) = if (turns % 2 == 1) h to w else w to h
        val dx = u * uw - uw / 2
        val dy = v * uh - uh / 2
        val (x, y) = when (turns % 4) {
            0 -> dx to dy
            1 -> -dy to dx
            2 -> -dx to -dy
            else -> dy to -dx
        }
        return Offset(w / 2 + x, h / 2 + y)
    }

    /** Page [n]: a word in each corner, Kit's top left, so a hit read in the wrong frame lands on another. */
    private fun page(n: Int): PageText {
        val words = listOf("Kit" to TextBox(0.05f, 0.05f, 0.25f, 0.12f), "Auk" to TextBox(0.75f, 0.05f, 0.95f, 0.12f), "Wren" to TextBox(0.05f, 0.88f, 0.25f, 0.95f), "Salt" to TextBox(0.75f, 0.88f, 0.95f, 0.95f))
        return PageText(n, 600f, 800f, 0, PageSource.TEXT, PdfText.LAYER, lines = words.map { (text, box) -> TextLine(TextDir.LTR, box, listOf(Word(text, box, 0))) })
    }

    private companion object {
        const val TITLE = "Salt Lattice"
        const val TIMEOUT_MS = 10_000L
    }
}
