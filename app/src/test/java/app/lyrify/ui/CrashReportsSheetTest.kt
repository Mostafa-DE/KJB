package app.lyrify.ui

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lyrify.cast.TvLog
import app.lyrify.cast.TvState
import app.lyrify.crash.CrashLog
import app.lyrify.crash.CrashReport
import app.lyrify.overnight.AiRunLog
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Crash reports with the log of a TV session beside them: shown once there is one, shared as it is kept, and cleared with them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class CrashReportsSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val log get() = TvLog.of(compose.activity)
    private val kept = TvLog::class.java.getDeclaredField("kept").apply { isAccessible = true }
    private val store get() = CrashLog.store(compose.activity)

    /** KJB's one log is the process's: each test has its own, and leaves none to the next. */
    @Before
    @After
    fun clear() {
        runBlocking { log.clear() }
        kept.set(null, null)
        store.clear()
    }

    private fun waitFor(what: String, count: Int = 1, substring: Boolean = false) {
        fun there() = compose.onAllNodesWithText(what, substring = substring).fetchSemanticsNodes().size
        try {
            compose.waitUntil(10_000) { compose.waitForIdle(); there() == count }
        } catch (_: ComposeTimeoutException) {
            assertEquals(what, count, there())
        }
    }

    private fun tap(what: String) = compose.onNodeWithText(what).performClick().let { compose.waitForIdle() }

    @Suppress("DEPRECATION")
    private fun shared(): List<String?> = shadowOf(compose.activity).nextStartedActivity.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!.let { listOf(it.getStringExtra(Intent.EXTRA_SUBJECT), it.getStringExtra(Intent.EXTRA_TEXT)) }

    @Test(timeout = 60_000)
    fun `the log of a TV session is there once there is one, is shared as it is kept, and is cleared too`() {
        var open by mutableStateOf(true)
        compose.setContent { CompositionLocalProvider(LocalToasts provides remember { ToastState() }) { LyrifyTheme {
            Column {
                Text(crashLine(open))
                if (open) CrashReportsSheet {}
            }
        } } }
        waitFor("No crashes so far.")
        waitFor("None")
        compose.onAllNodesWithText(ROW).assertCountEquals(0)
        compose.onAllNodesWithText("Clear").assertCountEquals(0)

        open = false
        compose.waitForIdle()
        log.state(TvState.Connecting("Living Room"))
        compose.waitUntil("the log is written", 10_000) { "connecting" in log.text() }
        open = true
        waitFor(ROW)
        waitFor("No crashes, and a TV log")
        compose.onNodeWithText("No crashes so far.").assertExists()
        tap(ROW)
        waitFor("connecting", substring = true)
        compose.onNodeWithText("What happened while music played on a TV. No song names, no TV name.").assertExists()
        tap("Share")
        assertEquals(listOf("KJB on a TV", log.text()), shared())

        tap("Back")
        tap("Clear")
        // The sheet's button, then the question's.
        waitFor("Clear", count = 2)
        val folder = File(compose.activity.filesDir, "cast")
        folder.setWritable(false)
        try {
            compose.onAllNodesWithText("Clear")[1].performClick()
            waitFor("Couldn't clear the TV log")
            compose.onNodeWithText(ROW).assertExists()
        } finally {
            folder.setWritable(true)
        }
        tap("Clear")
        waitFor("Clear", count = 2)
        compose.onNodeWithText("Clear crash reports and the TV log?").assertExists()
        compose.onAllNodesWithText("Clear")[1].performClick()
        waitFor(ROW, count = 0)
        assertEquals("", log.text())
    }

    @Test(timeout = 60_000)
    fun `Clear clears the log of a TV session too when the sheet is closed meanwhile`() {
        val writer = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
        kept.set(null, TvLog(AiRunLog(File(compose.activity.filesDir, "cast/tv.log"), { 0 }), "KJB 1", writer) { 0 })
        var open by mutableStateOf(true)
        store.write(CrashReport(1_000, "4.7", "16", "Made up", mainThread = true, trace = "java.lang.IllegalStateException: made up"))
        log.state(TvState.Connecting("Living Room"))
        compose.waitUntil("the log is written", 10_000) { "connecting" in log.text() }
        compose.setContent { CompositionLocalProvider(LocalToasts provides remember { ToastState() }) { LyrifyTheme {
            Column {
                Text(crashLine(open))
                if (open) CrashReportsSheet {}
            }
        } } }
        waitFor(ROW)
        tap("Clear")
        waitFor("Clear", count = 2)
        // The log's own writer is held, so Clear takes the crashes and waits there.
        val held = CountDownLatch(1)
        writer.launch { held.await() }
        try {
            compose.onAllNodesWithText("Clear")[1].performClick()
            compose.waitUntil("the crashes are cleared", 10_000) { compose.waitForIdle(); store.list().isEmpty() }
            open = false
            // The row has read what is kept as the sheet closed, before Clear is through.
            waitFor("No crashes, and a TV log")
        } finally {
            held.countDown()
        }
        waitFor("None")
        assertEquals("", log.text())
    }

    @Test(timeout = 60_000)
    fun `a crash keeps its name, its line and its own subject`() {
        store.write(CrashReport(1_000, "4.7", "16", "Made up", mainThread = true, trace = "java.lang.IllegalStateException: made up\n\tat app.lyrify.Made.up(Made.kt:1)"))
        compose.setContent { CompositionLocalProvider(LocalToasts provides remember { ToastState() }) { LyrifyTheme { CrashReportsSheet {} } } }
        val kept = store.list().single()
        val name = kept.headline.substringAfterLast('.')
        waitFor(name)
        compose.onAllNodesWithText(ROW).assertCountEquals(0)
        compose.onNodeWithText(" · KJB 4.7", substring = true).assertExists()
        tap("Clear")
        waitFor("Clear crash reports?")
        tap("Cancel")
        tap(name)
        waitFor("Made.kt:1", substring = true)
        compose.onNodeWithText(name).assertExists()
        tap("Share")
        assertEquals(listOf("KJB crash report", store.read(kept.id)), shared())
    }

    private companion object {
        const val ROW = "Playing on a TV"
    }
}
