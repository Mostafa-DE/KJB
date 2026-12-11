package app.lyrify.ui

import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.reading.PdfText
import app.lyrify.reading.Place
import app.lyrify.reading.ReaderSettingsStore
import app.lyrify.reading.ReadingService
import app.lyrify.reading.ShelfGraph
import app.lyrify.reading.groupField
import app.lyrify.reading.identity
import app.lyrify.reading.words
import app.lyrify.settings.DockTab
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * The PDF reader on a phone (reader S2b, design 11's device line): ar-amiri.pdf opened with KJB, its first word selected
 * by a long press once `:reading` has read page 1, and a yellow highlight from the bar lands on the record. Every wait
 * is bounded.
 */
@RunWith(AndroidJUnit4::class)
class ReaderDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val pdf = File(context.cacheDir, "reader-device-test.pdf")

    @After
    fun cleanUp() {
        pdf.delete()
    }

    @Test
    fun aPdfOpensAndAWordHeldThenHighlightedLandsOnTheRecord() {
        assets.open("reading/ar-amiri.pdf").use { input -> pdf.outputStream().use { input.copyTo(it) } }
        val id = runBlocking { ShelfGraph.openPdf(context, Uri.fromFile(pdf)) }
        assertNotNull(id)
        val members = ShelfGraph.shelf.value!!.identity().groupOf(id!!)
        val key = ShelfGraph.shelf.value!!.parts.values.first { it.recordId in members }.key
        compose.setContent {
            CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }, LocalToasts provides remember { ToastState() }) {
                LyrifyTheme { ReaderView(FullScreen.Reader(id.hex)) }
            }
        }
        val text = File(context.filesDir, "shelf/text/${key.substringAfterLast(':')}-${PdfText.LAYER}.json.gz")
        compose.waitUntil("page 1's text", TIMEOUT_MS) { text.isFile }
        val first = GZIPInputStream(text.inputStream()).bufferedReader().use { ReadingService.JSON.decodeFromString(ReadingService.PAGES, it.readText()) }.first { it.page == 0 }.words.first()
        val title = (ShelfGraph.shelf.value!!.groupField(members, "title") as JsonPrimitive).content
        val page = context.getString(R.string.reader_page_in, 1, 3, title)
        compose.waitUntil("page 1 drawn", TIMEOUT_MS) { compose.onAllNodesWithContentDescription(page).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(page).performTouchInput {
            longClick(Offset((first.box.left + first.box.right) / 2 * width, (first.box.top + first.box.bottom) / 2 * height))
        }
        val yellow = context.getString(R.string.reader_highlight_in, context.getString(R.string.reader_yellow))
        compose.waitUntil("the selection's bar", TIMEOUT_MS) { compose.onAllNodesWithContentDescription(yellow).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(yellow).performClick()
        compose.waitUntil("the highlight on the record", TIMEOUT_MS) {
            ShelfGraph.shelf.value!!.annotationsOf(members).any { kindOf(it) == "HIGHLIGHT" && anchorOf(it)?.first?.exact == first.text }
        }
    }

    @Test
    fun aTurnOfThePhoneKeepsTheSessionThePlaceAndAViewChange() {
        assets.open("reading/ar-amiri.pdf").use { input -> pdf.outputStream().use { input.copyTo(it) } }
        val id = checkNotNull(runBlocking { ShelfGraph.openPdf(context, Uri.fromFile(pdf)) })
        val members = ShelfGraph.shelf.value!!.identity().groupOf(id)
        val title = (ShelfGraph.shelf.value!!.groupField(members, "title") as JsonPrimitive).content
        compose.setContent { Reader(id.hex) }
        val page = context.getString(R.string.reader_page_in, 1, 3, title)
        compose.waitUntil("page 1 drawn", TIMEOUT_MS) { compose.onAllNodesWithContentDescription(page).fetchSemanticsNodes().isNotEmpty() }
        // Within the first 30 s: the session is written when the reader shows, the place once a move settles.
        compose.waitUntil("the session", TIMEOUT_MS) { ShelfGraph.shelf.value!!.sessions.values.any { it.recordId in members } }
        compose.waitUntil("the place", TIMEOUT_MS) { ShelfGraph.shelf.value!!.groupPlace(members)?.place is Place.Page }
        compose.onNodeWithContentDescription(context.getString(R.string.reader_view)).performClick()
        compose.onNodeWithText(context.getString(R.string.reader_night)).performClick()
        compose.activityRule.scenario.recreate()
        // The activity made by the turn has no content of its own: the reader is set on it again, its saved state restored.
        compose.activityRule.scenario.onActivity { it.setContent { Reader(id.hex) } }
        compose.waitUntil("page 1 drawn after the turn", TIMEOUT_MS) { compose.onAllNodesWithContentDescription(page).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil("Night kept", TIMEOUT_MS) { runBlocking { ReaderSettingsStore.of(context).state.first() }.records[members.first().hex]?.night == true }
        val shown = System.currentTimeMillis()
        // The turned reader saves as it leaves the screen.
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.waitUntil("the turned reader's save", TIMEOUT_MS) { ShelfGraph.shelf.value!!.sessions.values.any { it.recordId in members && it.end >= shown } }
        // 4.8: one session per open; the turned reader goes on with it.
        assertEquals(1, ShelfGraph.shelf.value!!.sessions.values.count { it.recordId in members })
    }

    @Test
    fun aTurnWithinTheSettleComesBackToTheNewPlaceAndKeepsIt() {
        assets.open("reading/ar-amiri.pdf").use { input -> pdf.outputStream().use { input.copyTo(it) } }
        val id = checkNotNull(runBlocking { ShelfGraph.openPdf(context, Uri.fromFile(pdf)) })
        val members = ShelfGraph.shelf.value!!.identity().groupOf(id)
        compose.setContent { Reader(id.hex) }
        compose.waitUntil("the place", TIMEOUT_MS) { (ShelfGraph.shelf.value!!.groupPlace(members)?.place as? Place.Page)?.page == 0L }
        // The shelf's writes held, so the turned reader shows before the old one's last place lands.
        val holding = CountDownLatch(1)
        val held = CountDownLatch(1)
        Lyrify.background.launch { ShelfGraph.change(context, rerun = false) { stored, _ -> stored.also { holding.countDown(); held.await(TIMEOUT_MS, TimeUnit.MILLISECONDS) } } }
        try {
            assertTrue(holding.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
            // Wren moves to page 2 and turns the phone within the second.
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
            compose.activityRule.scenario.recreate()
            compose.activityRule.scenario.onActivity { it.setContent { Reader(id.hex) } }
            compose.waitForIdle()
        } finally {
            held.countDown()
        }
        compose.waitUntil("page 2 kept", TIMEOUT_MS) { (ShelfGraph.shelf.value!!.groupPlace(members)?.place as? Place.Page)?.page == 1L }
        // Past the turned reader's own settle: it wrote page 2 too, not the shelf's page 1.
        Thread.sleep(3_000)
        compose.waitForIdle()
        assertEquals(1L, (ShelfGraph.shelf.value!!.groupPlace(members)?.place as Place.Page).page)
    }

    @Composable
    private fun Reader(id: String) {
        CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }, LocalToasts provides remember { ToastState() }) {
            LyrifyTheme { ReaderView(FullScreen.Reader(id)) }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 60_000L
    }
}
