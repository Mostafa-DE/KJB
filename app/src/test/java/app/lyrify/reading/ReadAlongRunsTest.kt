package app.lyrify.reading

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.Messenger
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import app.lyrify.overnight.AiLyrics
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Read-along's runs, one at a time (r1 B6): a charging window skips while a run goes, and a user's run stops the
 * window's and waits for it; the user run holds the CPU awake while it runs and lets go at its end; a window with no
 * job to serve, or only finished or refused ones, ends at once with no foreground or service and stops the windows
 * (B4); a window stopped for the job quota logs the battery and sets no hold and no cap marker.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongRunsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun log() = File(app.filesDir, "readalong/run.log").takeIf { it.isFile }?.readLines().orEmpty()

    private fun plugged() = app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC))

    private fun job(book: String, ended: Boolean = false) =
        ReadAlongJob(book, "hash", listOf("part"), listOf(600_000L), 0, List(200) { "W$it" }, listOf(200), playedAt = 1, ended = ended)

    private fun windows(): WorkInfo.State? = WorkManager.getInstance(app).getWorkInfosForUniqueWork(ReadAlong.WINDOWS).get().singleOrNull()?.state

    private fun schedule() = WorkManager.getInstance(app).enqueueUniquePeriodicWork(ReadAlong.WINDOWS, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<ReadAlongWorker>(1, TimeUnit.HOURS).build()).result.get()

    @After
    fun cleanUp() {
        ReadAlong.modelFile(app).delete()
        AiLyrics.appOpened(app)
    }

    @Test
    fun `a window skips while a run goes, and a user's run stops the window's and waits for it to end`() = runBlocking {
        val order = mutableListOf<String>()
        val going = CompletableDeferred<Unit>()
        val window = CoroutineScope(Dispatchers.Default).launch {
            ReadAlong.owning(user = false) {
                try {
                    going.complete(Unit)
                    awaitCancellation()
                } finally {
                    order += "window ended"
                }
            }
        }
        going.await()

        assertFalse(ReadAlong.owning(user = false) { order += "second window" })
        assertTrue(withTimeout(5_000) { ReadAlong.owning(user = true) { order += "user's run" } })
        window.join()
        assertEquals(listOf("window ended", "user's run"), order)
    }

    @Test
    fun `the user run keeps the CPU awake while it runs and lets go at its end`() {
        ShadowPowerManager.clearWakeLocks()
        val run = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", "ab").putExtra("playing", 0)).create().startCommand(0, 1)
        val lock = ShadowPowerManager.getLatestWakeLock()

        assertTrue(lock.isHeld)
        val until = System.currentTimeMillis() + 10_000
        while (!shadowOf(run.get()).isStoppedBySelf && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue(shadowOf(run.get()).isStoppedBySelf)
        run.destroy()
        assertFalse(lock.isHeld)
    }

    @Test
    fun `a window with only a finished or refused job ends at once with no service, and the windows stop`() {
        plugged()
        ReadAlong.writeJob(app, job("aa", ended = true))
        schedule()
        val worker = TestListenableWorkerBuilder.from(app, ReadAlongWorker::class.java).build()

        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
        assertTrue(shadowOf(app).boundServiceConnections.isEmpty())
        assertNull(shadowOf(app).nextStartedService)
        assertEquals(WorkInfo.State.CANCELLED, windows())
    }

    @Test
    fun `a window stopped for the job quota logs the battery, and sets no hold and no cap marker`() {
        plugged()
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        ReadAlong.writeJob(app, job("bb"))
        // A `:readalong` that never answers: the run waits on its step until the stop.
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, ReadAlongService::class.java), Messenger(Handler(Looper.getMainLooper())).binder)
        val worker = TestListenableWorkerBuilder.from(app, ReadAlongWorker::class.java).build()
        val result = worker.startWork()
        // The step written to the job: the window's run is out on it.
        val handed = System.currentTimeMillis() + 30_000
        while (ReadAlong.readJob(app, "bb")?.step == null && !result.isDone && System.currentTimeMillis() < handed) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        val step = ReadAlong.readJob(app, "bb")?.step
        // As WorkManager stops a worker: the reason first, then its future cancelled.
        worker.stop(WorkInfo.STOP_REASON_QUOTA)
        result.cancel(true)
        // The future ends at the cancel; the window logs as its run unwinds.
        val stopped = System.currentTimeMillis() + 10_000
        while (log().none { "read-along: stopped" in it } && System.currentTimeMillis() < stopped) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }

        assertTrue("step $step, ended ${result.isDone}, log ${log()}", log().any { it.contains("stopped by the job quota, plugged in") })
        assertFalse(ReadAlong.held.value)
        assertFalse(AiLyrics.limitHolds(app, System.currentTimeMillis()))
    }

    @Test
    fun `each book keeps its own job, and a window serves the most recently played unfinished one`() {
        ReadAlong.writeJob(app, job("cc").copy(playedAt = 5))
        ReadAlong.writeJob(app, job("dd").copy(playedAt = 9, ended = true))
        ReadAlong.writeJob(app, job("ee").copy(playedAt = 7))

        assertEquals(listOf(5L, 9L, 7L), listOf("cc", "dd", "ee").map { ReadAlong.readJob(app, it)?.playedAt })
        assertEquals("ee", ReadAlong.next(app)?.book)
    }
}
