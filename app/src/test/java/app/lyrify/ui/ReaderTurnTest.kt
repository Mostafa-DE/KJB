package app.lyrify.ui

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import app.lyrify.R
import app.lyrify.dupes.ContentHasher
import app.lyrify.reading.ShelfGraph
import app.lyrify.reading.ShelfId
import app.lyrify.reading.filesOf
import app.lyrify.reading.identity
import app.lyrify.settings.DockTab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The reader across a turn of the phone, on a PDF this host can't open (unreadable): a failed open writes no session
 * (no "0 m" day), and a turn is no close, so a death from an earlier process stays counted and the next one asks (5.1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReaderTurnTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `a PDF that does not open writes no session`() {
        val (id, members) = unreadable("ten.pdf")
        compose.setContent { Reader(id) }
        compose.waitUntil("the open failed", TIMEOUT_MS) { compose.onAllNodesWithText(app.getString(R.string.reader_open_failed)).fetchSemanticsNodes().isNotEmpty() }
        // After the writes the reader queued.
        runBlocking { ShelfGraph.change(app, rerun = false) { stored, _ -> stored } }
        assertEquals(0, ShelfGraph.shelf.value!!.sessions.values.count { it.recordId in members })
    }

    @Test
    fun `a turn of the phone is no close, so a death before it stays counted and the next one asks`() {
        val (id, members) = unreadable("ar-amiri.pdf")
        val key = ShelfGraph.shelf.value!!.parts.values.first { it.recordId in members }.key
        // Kit's KJB died drawing page 50 in an earlier process.
        val mark = File(app.filesDir, "shelf/render/${key.substringAfterLast(':')}.mark")
        mark.apply { parentFile?.mkdirs() }.writeText("earlier:1\n50")
        compose.setContent { Reader(id) }
        val failed = app.getString(R.string.reader_open_failed)
        compose.waitUntil("the open failed", TIMEOUT_MS) { compose.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty() }
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity { it.setContent { Reader(id) } }
        // The turned reader's open runs on the render thread after anything the turn queued there.
        compose.waitUntil("the turned reader's open failed", TIMEOUT_MS) { compose.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty() }
        mark.writeText("earlier:1\n50")
        assertEquals(RenderMarks.MAX_DEATHS, RenderMarks(mark.parentFile!!, "next:1").opened(key))
    }

    /** [fixture] opened with KJB, then its file made unreadable, so the reader's own open fails: the record and its members. */
    private fun unreadable(fixture: String): Pair<String, List<ShelfId>> {
        val pdf = File(app.cacheDir, "Salt Lattice $fixture").apply { writeBytes(checkNotNull(ReaderTurnTest::class.java.getResource("/reading/$fixture")).readBytes()) }
        ShelfGraph.start(app)
        val id = checkNotNull(runBlocking { ShelfGraph.openPdf(app, Uri.fromFile(pdf)) })
        val members = ShelfGraph.shelf.value!!.identity().groupOf(id)
        val key = ShelfGraph.shelf.value!!.parts.values.first { it.recordId in members }.key
        runBlocking { filesOf(ShelfGraph.store(app), ContentHasher(), key) }.forEach { File(it).setReadable(false) }
        return id.hex to members
    }

    @Composable
    private fun Reader(id: String) {
        CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }, LocalToasts provides remember { ToastState() }) {
            LyrifyTheme { ReaderView(FullScreen.Reader(id)) }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
