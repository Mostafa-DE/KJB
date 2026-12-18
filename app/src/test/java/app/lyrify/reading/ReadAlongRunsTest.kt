package app.lyrify.reading

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import app.lyrify.BuildConfig
import app.lyrify.ai.BookTiming
import app.lyrify.overnight.AiLyrics
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Read-along's runs, one at a time (r1 B6): a charging window skips while a run goes, and a user's run stops the
 * window's and waits for it; the user run holds the CPU awake while it runs and lets go at its end; a window with no
 * job to serve, or only finished or refused ones, ends at once with no foreground or service and stops the windows
 * (B4); a window stopped for the job quota logs the battery and sets no hold and no cap marker. Council r2: no window
 * starts once a user's run claims (R3); a stop of one book leaves another's run and says so (N2); a window's own cancel
 * logs no system stop (N3); a job whose steps keep failing is stuck and the next book is served (R7); the windows drop
 * a job that no longer fits the shelf (R9); the times go before the checkpoint and an unreadable times file is kept (R5);
 * and the plan's run tests (R10). Council r3: a book removed keeps its files while Remove's toast shows (S4); a stop of
 * one book leaves another's greedy words (S7) and waits for a window taking that book's job (S8); a silent process counts
 * toward stuck; a model that fails every book shows as the model's status; the model landing starts the waiting book's
 * run. Council r4: the landing starts it only with KJB in front and the battery not low, the book waiting otherwise; a
 * damaged model is downloaded again, a sound one that fails says this phone can't start read-along now, untouched by a
 * busy model; make refuses a removed book; KJB's start forgets a book removed during a toast its end cut short.
 * Council r5: a model that failed on this phone is not loaded again until KJB comes to the front; a removed book never
 * starts a run; Stop or Remove ends a book's wait for the model; KJB's start forgets a removed book's times and greedy
 * words with no job left. Off (release builds, until the held-out run passes), read-along schedules no charging windows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongRunsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun log() = File(app.filesDir, "readalong/run.log").takeIf { it.isFile }?.readLines().orEmpty()

    private fun plugged() = app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC))

    private fun model() = ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")

    /** A new audiobook on the shelf paired with a new PDF whose text hash is "hash", and its job, which fits the shelf. */
    private fun job(ended: Boolean = false, playedAt: Long = 1, path: String = "part"): ReadAlongJob {
        ShelfGraph.start(app)
        val book = ShelfId.random(SecureRandom())
        val pdf = ShelfId.random(SecureRandom())
        val key = "sha256:" + pdf.hex.repeat(2)
        fun record(id: ShelfId, kind: String) = ShelfRecord(id, JsonObject(mapOf("kind" to JsonPrimitive(kind))), emptyMap())
        // The shelf's clock comes once ShelfGraph has started; a change before it is refused.
        assertTrue(
            runBlocking {
                withTimeoutOrNull(10_000) { while (ShelfGraph.device == null) delay(10) }
                ShelfGraph.change(app) { shelf, clock ->
                    shelf.copy(
                        records = shelf.records + (book to record(book, "AUDIOBOOK")) + (pdf to record(pdf, PDF)),
                        parts = shelf.parts + ((pdf to key) to RecordPart(pdf, key, JsonObject(emptyMap()), emptyMap())),
                        textHashes = shelf.textHashes + TextHash(key, PdfText.LAYER, "hash", 1),
                    ).edited(listOf(book), ReadAlong.EBOOK, JsonPrimitive(pdf.hex), clock)
                }
            },
        )
        return ReadAlongJob(book.hex, "hash", listOf(path), listOf(600_000L), 0, List(200) { "W$it" }, listOf(200), starts = mapOf(0 to 0), pdf = key, playedAt = playedAt, ended = ended)
    }

    /** A `:readalong` that answers each STEP for its run with [what] (never with 0), and counts them. */
    private fun readalong(what: Int = 0, frame: Int = 0, ended: Int = 0): AtomicInteger {
        val steps = AtomicInteger()
        val service = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.what == ReadAlongService.STEP) {
                steps.incrementAndGet()
                if (what != 0) message.replyTo.send(Message.obtain(null, what, frame, ended).apply { data = Bundle().apply { putInt(ReadAlongService.RUN, message.arg1) } })
            }
            true
        })
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(Intent(app, ReadAlongService::class.java), ComponentName(app, ReadAlongService::class.java), service.binder)
        return steps
    }

    /** [deferred]'s result, the main looper idled meanwhile, within [ms]. */
    private fun <T> drive(deferred: Deferred<T>, ms: Long = 20_000): T {
        val until = System.currentTimeMillis() + ms
        while (!deferred.isCompleted && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("not done in $ms ms; log ${log()}", deferred.isCompleted)
        return runBlocking { deferred.await() }
    }

    private fun until(ms: Long = 30_000, done: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!done() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun windows(): WorkInfo.State? = WorkManager.getInstance(app).getWorkInfosForUniqueWork(ReadAlong.WINDOWS).get().singleOrNull()?.state

    private fun schedule() = WorkManager.getInstance(app).enqueueUniquePeriodicWork(ReadAlong.WINDOWS, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<ReadAlongWorker>(1, TimeUnit.HOURS).build()).result.get()

    @After
    fun cleanUp() {
        ReadAlong.modelFile(app).delete()
        AiLyrics.appOpened(app)
        File(app.filesDir, "readalong/jobs").deleteRecursively()
        ReadAlong.held.value = false
        ReadAlong.wantsModels.value = false
        ReadAlong.modelFailed.value = false
        ReadAlong.on = BuildConfig.READ_ALONG
    }

    @Test
    fun `with read-along off a resumed job schedules no charging windows, and with it on it does`() {
        val job = job().copy(paths = emptyList())
        ReadAlong.writeJob(app, job)
        val (pdf, key) = ShelfGraph.shelf.value!!.parts.keys.single { it.second == job.pdf }
        assertTrue(ShelfGraph.store(app).notePaths(mapOf(File(app.filesDir, "${pdf.hex}.pdf").apply { writeText("pdf") }.path to (pdf to key))))
        WorkManager.getInstance(app).cancelUniqueWork(ReadAlong.WINDOWS).result.get()
        ReadAlong.on = false
        assertEquals(job.book, runBlocking { ReadAlong.make(app, ShelfId(job.book), 0) }?.first?.book)
        assertTrue(WorkManager.getInstance(app).getWorkInfosForUniqueWork(ReadAlong.WINDOWS).get().none { it.state == WorkInfo.State.ENQUEUED })

        ReadAlong.on = true
        assertEquals(job.book, runBlocking { ReadAlong.make(app, ShelfId(job.book), 0) }?.first?.book)
        assertTrue(WorkManager.getInstance(app).getWorkInfosForUniqueWork(ReadAlong.WINDOWS).get().any { it.state == WorkInfo.State.ENQUEUED })
        WorkManager.getInstance(app).cancelUniqueWork(ReadAlong.WINDOWS).result.get()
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
    fun `no window starts in the gap after a user's run stops the window going and before it takes the run`() = runBlocking {
        val going = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = CoroutineScope(Dispatchers.Default).launch {
            ReadAlong.owning(user = false) {
                try {
                    going.complete(Unit)
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
            }
        }
        going.await()
        val thread = Executors.newSingleThreadExecutor()
        try {
            val user = CoroutineScope(thread.asCoroutineDispatcher()).async { ReadAlong.owning(user = true) {} }
            cancelled.await()
            // The barrier: the user's run, waiting for the first window to end, can not go on to take the run until the gate opens.
            val gate = CountDownLatch(1)
            thread.execute { gate.await() }
            release.complete(Unit)
            first.join()
            val second = ReadAlong.owning(user = false) {}
            gate.countDown()

            assertFalse("a window started in the gap", second)
            assertEquals(true, withTimeoutOrNull(5_000) { user.await() })
        } finally {
            thread.shutdownNow()
        }
    }

    @Test
    fun `a stop of one book leaves a window serving another, and a window stopped for its own book says so`() {
        plugged()
        model()
        val other = job()
        readalong()
        val going = CompletableDeferred<Unit>()
        val window = CoroutineScope(Dispatchers.Default).async {
            ReadAlong.owning(user = false) {
                ReadAlong.serving(other.book)
                going.complete(Unit)
                awaitCancellation()
            }
        }
        runBlocking { going.await() }
        drive(CoroutineScope(Dispatchers.Default).async { ReadAlong.forget(app, listOf(ShelfId.random(SecureRandom()))) })
        assertTrue("the other book's run was stopped", window.isActive)
        runBlocking { window.cancelAndJoin() }

        val mine = job()
        ReadAlong.writeJob(app, mine)
        val worker = TestListenableWorkerBuilder.from(app, ReadAlongWorker::class.java).build()
        val result = worker.startWork()
        until { ReadAlong.readJob(app, mine.book)?.step != null }
        drive(CoroutineScope(Dispatchers.Default).async { ReadAlong.forget(app, listOf(ShelfId(mine.book))) })
        until { result.isDone }

        assertTrue(log().toString(), log().last().endsWith("read-along: the book was stopped, this window ends"))
    }

    @Test
    fun `a window that ends because read-along cancelled the windows logs no stop by the system`() {
        plugged()
        model()
        ReadAlong.writeJob(app, job())
        readalong()
        val worker = TestListenableWorkerBuilder.from(app, ReadAlongWorker::class.java).build()
        val result = worker.startWork()
        until { File(app.filesDir, "readalong/jobs").listFiles().orEmpty().any { ReadAlong.readJob(app, it.name.removeSuffix(".json"))?.step != null } }
        worker.stop(WorkInfo.STOP_REASON_CANCELLED_BY_APP)
        result.cancel(true)
        until(5_000) { false }

        assertTrue(log().toString(), log().none { "stopped by the system" in it })
    }

    @Test
    fun `a window with only a finished or refused job ends at once with no service, and the windows stop`() {
        plugged()
        ReadAlong.writeJob(app, job(ended = true))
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
        model()
        val job = job()
        ReadAlong.writeJob(app, job)
        // A `:readalong` that never answers: the run waits on its step until the stop.
        readalong()
        val worker = TestListenableWorkerBuilder.from(app, ReadAlongWorker::class.java).build()
        val result = worker.startWork()
        // The step written to the job: the window's run is out on it.
        until { ReadAlong.readJob(app, job.book)?.step != null || result.isDone }
        val step = ReadAlong.readJob(app, job.book)?.step
        // As WorkManager stops a worker: the reason first, then its future cancelled.
        worker.stop(WorkInfo.STOP_REASON_QUOTA)
        result.cancel(true)
        // The future ends at the cancel; the window logs as its run unwinds.
        until(10_000) { log().any { "read-along: stopped" in it } }

        assertTrue("step $step, ended ${result.isDone}, log ${log()}", log().any { it.contains("stopped by the job quota, plugged in") })
        assertFalse(ReadAlong.held.value)
        assertFalse(AiLyrics.limitHolds(app, System.currentTimeMillis()))
    }

    @Test
    fun `a window refused the foreground holds for battery settings, and the next run started clears it`() {
        plugged()
        model()
        val job = job()
        ReadAlong.writeJob(app, job)
        val worker = TestListenableWorkerBuilder.from(app, ReadAlongWorker::class.java)
            .setForegroundUpdater(ForegroundUpdater { _, _, _ -> Futures.immediateFailedFuture(IllegalStateException("not allowed")) })
            .build()

        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
        assertTrue(ReadAlong.held.value)
        assertEquals(ReadAlong.Hold.BATTERY, ReadAlong.hold(app, listOf(ShelfId(job.book))))
        ReadAlong.start(app, ShelfId(job.book), 0)
        assertFalse(ReadAlong.held.value)
    }

    @Test
    fun `a run whose read-along process dies stops, and the run is free after`() {
        model()
        val job = job()
        ReadAlong.writeJob(app, job)
        readalong()
        val run = CoroutineScope(Dispatchers.Default).async { ReadAlong.owning(user = false) { ReadAlong.run(app, null, Int.MAX_VALUE) {} } }
        until { ReadAlong.readJob(app, job.book)?.step != null }
        shadowOf(app).boundServiceConnections.forEach { it.onServiceDisconnected(ComponentName(app, ReadAlongService::class.java)) }

        assertTrue(drive(run))
        assertTrue(log().last().contains("run ended, stopped"))
        assertTrue(runBlocking { ReadAlong.owning(user = false) {} })
    }

    @Test
    fun `a job whose steps fail three times in a row is stuck, says why, and the windows serve the next book`() {
        model()
        val older = job(playedAt = 1)
        val broken = job(playedAt = 2, path = File(app.filesDir, "gone.m4b").path)
        ReadAlong.writeJob(app, older)
        ReadAlong.writeJob(app, broken)
        readalong(ReadAlongService.FAILED)
        repeat(3) { drive(CoroutineScope(Dispatchers.Default).async { ReadAlong.run(app, null, Int.MAX_VALUE) {} }) }

        assertEquals("audiobook file missing", ReadAlong.readJob(app, broken.book)?.stuck)
        assertTrue(log().toString(), log().any { it.endsWith("read-along: stuck, audiobook file missing; the windows skip it until the book is played again") })
        assertEquals(ReadAlong.Hold.STUCK, ReadAlong.hold(app, listOf(ShelfId(broken.book))))
        assertEquals(older.book, ReadAlong.next(app)?.book)
    }

    @Test
    fun `each book keeps its own job, and a window serves the most recently played unfinished one`() {
        val a = job(playedAt = 5)
        val b = job(playedAt = 9, ended = true)
        val c = job(playedAt = 7)
        listOf(a, b, c).forEach { ReadAlong.writeJob(app, it) }

        assertEquals(listOf(5L, 9L, 7L), listOf(a, b, c).map { ReadAlong.readJob(app, it.book)?.playedAt })
        assertEquals(c.book, ReadAlong.next(app)?.book)
    }

    @Test
    fun `the windows drop a job whose book is no longer paired, with its greedy words, and the times of a text whose hash changed`() {
        val unpaired = job().copy(book = ShelfId.random(SecureRandom()).hex)
        val changed = job().copy(textHash = "old")
        ReadAlong.writeJob(app, unpaired)
        ReadAlong.replace(ReadAlong.greedyFile(app, unpaired.book), "THE START")
        ReadAlong.save(app, changed, mapOf(0 to BookTiming.WordTime(1, 2)))

        assertNull(ReadAlong.next(app))
        assertNull(ReadAlong.readJob(app, unpaired.book))
        assertFalse(ReadAlong.greedyFile(app, unpaired.book).exists())
        assertNull(ReadAlong.readJob(app, changed.book))
        assertFalse(File(app.filesDir, "readalong/times/${changed.book}-old.json").exists())
    }

    @Test
    fun `a save writes the times before the checkpoint, so a stop between the two never leaves the checkpoint ahead`() {
        val job = job()
        ReadAlong.writeJob(app, job)
        // The times can not be written: what a kill between the two writes leaves behind.
        File(app.filesDir, "readalong/times").apply { deleteRecursively(); parentFile?.mkdirs(); writeText("not a folder") }
        try {
            runCatching { ReadAlong.save(app, job.copy(cursors = mapOf(0 to JobCursor(15_000, 40))), mapOf(0 to BookTiming.WordTime(1, 2))) }

            assertEquals(emptyMap<Int, JobCursor>(), ReadAlong.readJob(app, job.book)?.cursors)
        } finally {
            File(app.filesDir, "readalong/times").delete()
        }
    }

    @Test
    fun `a times file that does not read is kept, the save refused and logged, never read as empty`() {
        val job = job()
        val file = File(app.filesDir, "readalong/times/${job.book}-hash.json").apply { parentFile?.mkdirs(); writeText("{\"0\":[1,") }

        assertFalse(ReadAlong.save(app, job.copy(cursors = mapOf(0 to JobCursor(15_000, 40))), mapOf(5 to BookTiming.WordTime(1, 2))))
        assertEquals("{\"0\":[1,", file.readText())
        assertNull(ReadAlong.readJob(app, job.book))
        assertTrue(log().last().endsWith("read-along: the times file did not read, nothing saved"))
    }

    @Test
    fun `a book removed is skipped while Remove's toast shows, its job and times kept, so Undo brings them back`() {
        val job = job()
        val book = ShelfId(job.book)
        ReadAlong.save(app, job, mapOf(0 to BookTiming.WordTime(1, 2)))
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, clock -> shelf.removal(listOf(book), true, clock) } })

        assertNull(ReadAlong.next(app))
        assertEquals(job, ReadAlong.readJob(app, job.book))
        assertEquals(mapOf(0 to BookTiming.WordTime(1, 2)), ReadAlong.times(app, job.book, job.textHash))
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, clock -> shelf.removal(listOf(book), false, clock) } })
        assertEquals(job.book, ReadAlong.next(app)?.book)
    }

    @Test
    fun `a stop of one book leaves another book's greedy words`() {
        val (a, b) = List(2) { ShelfId.random(SecureRandom()) }
        listOf(a, b).forEach { ReadAlong.replace(ReadAlong.greedyFile(app, it.hex), "THE START") }
        drive(CoroutineScope(Dispatchers.Default).async { ReadAlong.forget(app, listOf(b)) })

        assertEquals(listOf(true, false), listOf(a, b).map { ReadAlong.greedyFile(app, it.hex).isFile })
    }

    @Test
    fun `a stop that comes while a window takes its job waits for that window, which writes nothing back`() {
        val job = job()
        ReadAlong.writeJob(app, job)
        val taken = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val window = CoroutineScope(Dispatchers.Default).async {
            ReadAlong.owning(user = false) {
                val served = checkNotNull(ReadAlong.next(app, serve = true))
                taken.complete(Unit)
                go.await()
                ReadAlong.save(app, served.copy(cursors = mapOf(0 to JobCursor(15_000, 40))), mapOf(0 to BookTiming.WordTime(1, 2)))
            }
        }
        runBlocking { withTimeout(10_000) { taken.await() } }
        val forget = CoroutineScope(Dispatchers.Default).async { ReadAlong.forget(app, listOf(ShelfId(job.book))) }
        runBlocking { withTimeoutOrNull(2_000) { forget.await() } }
        go.complete(Unit)
        runBlocking { withTimeoutOrNull(5_000) { window.join() } }
        drive(forget)

        assertNull(ReadAlong.readJob(app, job.book))
        assertFalse(File(app.filesDir, "readalong/times/${job.book}-${job.textHash}.json").exists())
    }

    @Test
    fun `a job whose read-along process goes silent three times is stuck`() {
        model()
        val job = job()
        ReadAlong.writeJob(app, job)
        readalong()
        repeat(3) { drive(CoroutineScope(Dispatchers.Default).async { ReadAlong.run(app, null, Int.MAX_VALUE, silentMs = 300) {} }) }

        assertEquals(3 to "audiobook file missing", ReadAlong.readJob(app, job.book)?.let { it.failures to it.stuck })
    }

    @Test
    fun `a model file that does not load and is not the model's bytes is downloaded again, no book counting it`() {
        // Not the model's size and SHA-256.
        model()
        val job = job()
        ReadAlong.writeJob(app, job)
        readalong(ReadAlongService.MODEL)
        drive(CoroutineScope(Dispatchers.Default).async { ReadAlong.run(app, null, Int.MAX_VALUE) {} })

        assertEquals(0, ReadAlong.readJob(app, job.book)?.failures)
        assertFalse(ReadAlong.modelFile(app).exists())
        assertEquals(1, WorkManager.getInstance(app).getWorkInfosForUniqueWork("readalong-models").get().size)
        assertEquals(ReadAlong.Hold.MODEL, ReadAlong.hold(app, listOf(ShelfId(job.book))))
        assertTrue(log().toString(), log().last().endsWith("read-along: the model file was damaged, downloading it again"))
    }

    @Test
    fun `a model here that did not load says this phone can't start read-along now, and no run loads it again until KJB is in front`() {
        model()
        val job = job()
        ReadAlong.writeJob(app, job)
        ReadAlong.modelFailed.value = true
        readalong(ReadAlongService.BUSY)
        drive(CoroutineScope(Dispatchers.Default).async { ReadAlong.run(app, null, Int.MAX_VALUE) {} })

        assertEquals(ReadAlong.Hold.UNABLE, ReadAlong.hold(app, listOf(ShelfId(job.book))))
        assertEquals(emptyList<Any>(), shadowOf(app).boundServiceConnections.filterIsInstance<ReadAlongPort>())
        assertTrue(log().toString(), log().last().endsWith("read-along: the model did not load on this phone, trying again when KJB opens"))
        // MainActivity.onStart, as KJB comes to the front.
        val front = File("src/main/java/app/lyrify/ui/MainActivity.kt").readText().substringAfter("override fun onStart() {", "").substringBefore("\n    }\n")
        assertTrue(front, front.contains("ReadAlong.modelFailed.value = false"))
        // An open read-along sheet reads its hold again as that clears it, and as a run's end or start changes the rest.
        val sheet = File("src/main/java/app/lyrify/ui/BooksScreen.kt").readText().substringAfter("internal fun BookActionsSheet(", "").substringBefore("\n}\n")
        assertTrue(sheet.contains("hold = produceState<ReadAlong.Hold?>(null, ReadAlong.modelFailed.collectAsStateWithLifecycle().value, ReadAlong.held.collectAsStateWithLifecycle().value, ReadAlong.unread.collectAsStateWithLifecycle().value)"))
    }

    @Test
    fun `a model that did not load on this phone starts no run on a play, nor a charging window's foreground`() {
        plugged()
        model()
        val job = job()
        ReadAlong.writeJob(app, job)
        ReadAlong.modelFailed.value = true
        inFront(true)
        assertFalse(ReadAlong.start(app, ShelfId(job.book), 0))
        assertNull(shadowOf(app).nextStartedService)
        assertFalse(ReadAlong.wantsModels.value)
        var foreground = 0
        val worker = TestListenableWorkerBuilder.from(app, ReadAlongWorker::class.java)
            .setForegroundUpdater(ForegroundUpdater { _, _, _ -> foreground++; Futures.immediateFuture(null) })
            .build()

        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
        assertEquals(0, foreground)
        assertTrue(log().toString(), log().last().endsWith("read-along: the model did not load on this phone, trying again when KJB opens"))
    }

    @Test
    fun `a removed book never starts a run, nor waits for the model`() {
        val book = ShelfId(job().book)
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, clock -> shelf.removal(listOf(book), true, clock) } })
        inFront(true)
        assertFalse(ReadAlong.start(app, book, 0))
        model()
        ReadAlong.modelReady(app)
        assertFalse(ReadAlong.start(app, book, 0))

        assertNull(shadowOf(app).nextStartedService)
        assertTrue(log().toString(), log().last().endsWith("read-along: the book was removed"))
    }

    @Test
    fun `Stop or Remove ends a book's wait for the model, so its landing starts nothing`() {
        val book = ShelfId.random(SecureRandom())
        ReadAlong.start(app, book, 3)
        runBlocking { ReadAlong.forget(app, listOf(book)) }
        model()
        inFront(true)
        ReadAlong.modelReady(app)

        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun `make refuses a removed book before it writes anything`() {
        val job = job()
        val book = ShelfId(job.book)
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, clock -> shelf.removal(listOf(book), true, clock) } })

        assertNull(runBlocking { ReadAlong.make(app, book, 0) })
        assertNull(ReadAlong.readJob(app, job.book))
        assertTrue(log().toString(), log().last().endsWith("read-along: the book was removed"))
    }

    @Test
    fun `at KJB's start a book removed during a Remove toast that KJB's end cut short is forgotten, and no other`() {
        val removed = job()
        val kept = job()
        ReadAlong.save(app, removed, mapOf(0 to BookTiming.WordTime(1, 2)))
        ReadAlong.replace(ReadAlong.greedyFile(app, removed.book), "THE START")
        ReadAlong.writeJob(app, kept)
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, clock -> shelf.removal(listOf(ShelfId(removed.book)), true, clock) } })
        drive(CoroutineScope(Dispatchers.Default).async { ReadAlong.forgetRemoved(app) })

        assertNull(ReadAlong.readJob(app, removed.book))
        assertFalse(ReadAlong.greedyFile(app, removed.book).exists())
        assertEquals(emptyMap<Int, BookTiming.WordTime>(), ReadAlong.times(app, removed.book, removed.textHash))
        assertEquals(kept, ReadAlong.readJob(app, kept.book))
    }

    @Test
    fun `at KJB's start a removed book's times and greedy words go too, with no job left`() {
        val removed = job()
        ReadAlong.save(app, removed, mapOf(0 to BookTiming.WordTime(1, 2)))
        ReadAlong.replace(ReadAlong.greedyFile(app, removed.book), "THE START")
        assertTrue(File(app.filesDir, "readalong/jobs/${removed.book}.json").delete())
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, clock -> shelf.removal(listOf(ShelfId(removed.book)), true, clock) } })
        drive(CoroutineScope(Dispatchers.Default).async { ReadAlong.forgetRemoved(app) })

        assertFalse(ReadAlong.greedyFile(app, removed.book).exists())
        assertEquals(emptyMap<Int, BookTiming.WordTime>(), ReadAlong.times(app, removed.book, removed.textHash))
    }

    /** KJB's process in front of the user, or behind. */
    private fun inFront(front: Boolean) = shadowOf(app.getSystemService(ActivityManager::class.java)).setProcesses(
        listOf(
            ActivityManager.RunningAppProcessInfo().apply {
                pid = Process.myPid()
                importance = if (front) ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND else ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
            },
        ),
    )

    @Test
    fun `the model landing while KJB is not in front starts nothing, and the book waits for KJB in front`() {
        val book = ShelfId.random(SecureRandom())
        ReadAlong.start(app, book, 3)
        assertNull(shadowOf(app).nextStartedService)
        model()
        inFront(false)
        ReadAlong.modelReady(app)
        assertNull(shadowOf(app).nextStartedService)
        inFront(true)
        ReadAlong.modelReady(app)

        val started = shadowOf(app).nextStartedService
        assertEquals(listOf(ReadAlongRun::class.java.name, book.hex, 3), listOf(started?.component?.className, started?.getStringExtra("book"), started?.getIntExtra("playing", -1)))
    }

    @Test
    fun `the model landing with the battery low starts nothing, and the book still waits`() {
        val book = ShelfId.random(SecureRandom())
        ReadAlong.start(app, book, 3)
        model()
        inFront(true)
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_BATTERY_LOW, true))
        ReadAlong.modelReady(app)
        assertNull(shadowOf(app).nextStartedService)
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_BATTERY_LOW, false))
        ReadAlong.modelReady(app)

        assertEquals(book.hex, shadowOf(app).nextStartedService?.getStringExtra("book"))
    }
}
