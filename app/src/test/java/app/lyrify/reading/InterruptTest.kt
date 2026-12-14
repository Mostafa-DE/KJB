package app.lyrify.reading

import androidx.work.WorkInfo
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Design F's "Stop and cancel": the notification's Stop and the app's own cancels read the same stop reason, so the app
 * notes the works it cancels or replaces first, and only a Stop it did not note writes `.stopped`; Android's foreground
 * timeout marks the window spent, and any other stop leaves nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InterruptTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val filesDir by lazy { tmp.newFolder("files") }
    private val stopped by lazy { StateFiles.stopped(ReadingService.textFile(filesDir, KEY)) }

    @After
    fun forget() = ReadingWork.appCancels.clear()

    @Test
    fun `the open's cancel notes every unfinished work first, so their stops write no stopped file`() {
        val running = UUID.randomUUID()
        val waiting = UUID.randomUUID()
        var cancelled = false
        runBlocking { ReadingWork.cancel(Works({ listOf(Found(running, KEY, running = true, attempts = 0, starts = NOW), Found(waiting, null, running = false, attempts = 1, starts = NOW)) }, { _, _ -> error("no run is asked") }, { cancelled = true })) }
        assertTrue(cancelled)
        assertEquals(setOf(running, waiting), ReadingWork.appCancels.keys)
        ReadingWork.stopped(filesDir, running, KEY, WorkInfo.STOP_REASON_CANCELLED_BY_APP, NOW)
        assertFalse(stopped.exists())
        assertEquals("a noted id is taken back at its stop", setOf(waiting), ReadingWork.appCancels.keys)
    }

    @Test
    fun `the notification's Stop writes the stopped file for the worker's own book`() {
        ReadingWork.appCancels[UUID.randomUUID()] = NOW
        ReadingWork.stopped(filesDir, UUID.randomUUID(), KEY, WorkInfo.STOP_REASON_CANCELLED_BY_APP, NOW)
        assertEquals(NOW, StateFiles.read(stopped, Long.serializer()))
    }

    @Test
    fun `Android's foreground timeout marks the window spent, keeping its start, or 6 hours back when none was stored`() {
        val window = StateFiles.window(filesDir)
        ReadingWork.stopped(filesDir, UUID.randomUUID(), KEY, WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT, NOW)
        assertEquals(ForegroundWindow(NOW - 6 * HOUR, spent = true), StateFiles.read(window, ForegroundWindow.serializer()))
        StateFiles.write(window, ForegroundWindow.serializer(), ForegroundWindow(NOW - HOUR))
        ReadingWork.stopped(filesDir, UUID.randomUUID(), KEY, WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT, NOW)
        assertEquals(ForegroundWindow(NOW - HOUR, spent = true), StateFiles.read(window, ForegroundWindow.serializer()))
        assertFalse(stopped.exists())
    }

    @Test
    fun `a constraint stop leaves nothing`() {
        ReadingWork.stopped(filesDir, UUID.randomUUID(), KEY, WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW, NOW)
        assertFalse(stopped.exists())
        assertNull(StateFiles.read(StateFiles.window(filesDir), ForegroundWindow.serializer()))
    }

    private companion object {
        const val KEY = "0123"
        const val NOW = 1_800_000_000_000L
        const val HOUR = 3_600_000L
    }
}
