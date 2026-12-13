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
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.dupes.ContentHasher
import app.lyrify.reading.ShelfGraph
import app.lyrify.reading.ShelfId
import app.lyrify.reading.filesOf
import app.lyrify.reading.identity
import app.lyrify.settings.DockTab
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        val before = Lyrify.background.coroutineContext.job.children.toSet()
        compose.setContent { Reader(id) }
        compose.waitUntil("the open failed", TIMEOUT_MS) { compose.onAllNodesWithText(app.getString(R.string.reader_open_failed)).fetchSemanticsNodes().isNotEmpty() }
        // After every write the reader queued on Lyrify.background since it showed.
        runBlocking { withTimeout(TIMEOUT_MS) { (Lyrify.background.coroutineContext.job.children.toSet() - before).forEach { it.join() } } }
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

    @Test
    fun `a View with no type keeps its file on the intent until the type is known, so a turn of the phone asks again`() {
        // MainActivity is not made on this host, so its source: the ask runs on every make of the activity, a turn's too.
        val open = File("src/main/java/app/lyrify/ui/MainActivity.kt").readText().substringAfter("private fun open(intent: Intent").substringBefore("\n    }\n")
        // Only a content address is asked about, as launchOf takes only those (Launches.kt).
        val asking = open.substringAfter("intent.getStringExtra(EXTRA_UNTYPED)?.takeIf(::openable)?.let", "")
        assertTrue(open.substringBefore("intent.getStringExtra(EXTRA_UNTYPED)?.takeIf(::openable)?.let").contains("intent.putExtra(EXTRA_UNTYPED, single)"))
        assertTrue(asking.indexOf("intent.removeExtra(EXTRA_UNTYPED)") > asking.indexOf("contentResolver.getType("))
        // Another app's intent never carries KJB's own pending opens: they are taken off a fresh one before anything reads them.
        val strip = open.indexOf("if (fresh) {\n            intent.removeExtra(EXTRA_UNTYPED)\n            intent.removeExtra(EXTRA_READ)\n        }")
        assertTrue(strip in 0 until open.indexOf("when (val asked"))
    }

    @Test
    fun `a PDF being copied stays on the intent until it opens, so a turn of the phone during the copy opens it again`() {
        val main = File("src/main/java/app/lyrify/ui/MainActivity.kt").readText()
        val read = main.substringAfter("private fun read(uri: String) {").substringBefore("\n    }\n")
        assertTrue(read.indexOf("intent.putExtra(EXTRA_READ, uri)") in 0 until read.indexOf("ShelfGraph.openPdf("))
        assertTrue(read.indexOf("intent.removeExtra(EXTRA_READ)") > read.indexOf("ShelfGraph.openPdf("))
        val open = main.substringAfter("private fun open(intent: Intent").substringBefore("\n    }\n")
        assertTrue(open.contains("if (!fresh) intent.getStringExtra(EXTRA_READ)?.takeIf(::openable)?.let(::read)"))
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
