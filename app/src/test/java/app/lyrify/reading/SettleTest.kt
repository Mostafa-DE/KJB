package app.lyrify.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/**
 * Design F's settle(book), the one scheduler of the background reading: what a book owes from its state on disk, the
 * delays and the policy, each row settled twice from the same state with the same result. WorkManager does not run in
 * these JVM tests (SimilarArtistsTest), so its side is faked through [Works], but for the row that holds its steps to
 * see settle wait for its enqueue.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val out = ReadingService.textFile(context.filesDir, KEY)
    private val pdf = File(context.filesDir, "books/kitab.pdf")

    @After
    fun forget() {
        ReadingWork.shown.clear()
        ReadingWork.appCancels.clear()
    }

    @Test
    fun `an unread page owes the background book a run 15 minutes on, tagged with its key, under the worker's constraints`() {
        book(stored = 1)
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(ENDED))
        val fake = Fake()
        runBlocking { ReadingWork.settle(context, KEY, ENDED, fake.works, NOW) }
        val spec = fake.requests.single().workSpec
        assertTrue(spec.constraints.requiresBatteryNotLow())
        assertTrue(spec.constraints.requiresStorageNotLow())
        assertEquals(listOf(pdf.path, KEY, "record", "Kitab", PAGES), listOf(spec.input.getString("file"), spec.input.getString("key"), spec.input.getString("record"), spec.input.getString("title"), spec.input.getInt("pages", 0)))
    }

    @Test
    fun `each run that wrote no page doubles the delay up to 5 hours, then only the first start try's 24-hour mark is owed`() {
        val delays = (0..6).map { runs ->
            book(stored = 1, emptyRuns = runs)
            settled(ENDED).singleOrNull()?.delayMs
        }
        assertEquals(listOf(15, 30, 60, 120, 240, 300).map { it * MINUTE } + null, delays)
        book(stored = 1, emptyRuns = 6)
        StateFiles.write(StateFiles.nuqta(out), NuqtaState.serializer(), NuqtaState(startTries = 2, firstStartTry = NOW - 23 * HOUR))
        assertEquals(listOf(Asked(KEY, HOUR, ExistingWorkPolicy.KEEP)), settled(ENDED))
        StateFiles.write(StateFiles.nuqta(out), NuqtaState.serializer(), NuqtaState(startTries = 2, firstStartTry = NOW - 25 * HOUR))
        assertEquals(emptyList<Asked>(), settled(ENDED))
    }

    @Test
    fun `an open asks for no run while its reader shows the book, lets a stopped book be read again and starts the doubling over`() {
        book(stored = 1)
        StateFiles.write(StateFiles.stopped(out), Long.serializer(), NOW)
        assertEquals(emptyList<Asked>(), settled(Trigger.Start))
        book(stored = 1, emptyRuns = 7)
        assertEquals(emptyList<Asked>(), settled(Trigger.Start))
        ReadingWork.shown += KEY
        assertEquals(emptyList<Asked>(), settled(Trigger.Open))
        assertFalse(StateFiles.stopped(out).exists())
        assertEquals(0, stored().emptyRuns)
        ReadingWork.shown.clear()
        assertEquals("an open settled after its reader left still asks for nothing", emptyList<Asked>(), settled(Trigger.Open))
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(Trigger.Start))
    }

    @Test
    fun `a refusal stands for the same file, and a file changed in size or time is read again`() {
        book(stored = 1, refusal = PdfText.Refusal.LOCKED)
        val modified = pdf.lastModified()
        assertEquals(emptyList<Asked>(), settled(Trigger.Start))
        pdf.writeBytes(ByteArray(PDF_BYTES + 1))
        pdf.setLastModified(modified)
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(Trigger.Start))
        pdf.writeBytes(ByteArray(PDF_BYTES))
        pdf.setLastModified(modified + 60_000)
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(Trigger.Start))
    }

    @Test
    fun `a missing PDF drops the book's record, a missing text file does not and owes a run`() {
        book(stored = 0)
        assertFalse(out.exists())
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(ENDED))
        assertTrue(StateFiles.book(out).exists())
        pdf.delete()
        assertEquals(emptyList<Asked>(), settled(ENDED))
        assertFalse(StateFiles.book(out).exists())
    }

    @Test
    fun `with every page read a state file left owes a run, and pages waiting for models that are not here owe none`() {
        book(stored = PAGES)
        StateFiles.write(StateFiles.nuqta(out), NuqtaState.serializer(), NuqtaState(readTries = 1))
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(ENDED))
        StateFiles.nuqta(out).delete()
        book(stored = PAGES, waiting = setOf(1))
        assertEquals(emptyList<Asked>(), settled(ENDED, store = { error("a book with a page waiting is not complete") }))
        assertTrue(StateFiles.book(out).exists())
    }

    @Test
    fun `a complete book gets its hash and loses its record, stopped or not, and keeps it while the hash is not stored`() {
        val shelved = mutableListOf<TextHash>()
        book(stored = PAGES)
        StateFiles.write(StateFiles.stopped(out), Long.serializer(), NOW)
        assertEquals(emptyList<Asked>(), settled(ENDED, store = { shelved += it; false }))
        assertTrue(StateFiles.book(out).exists())
        assertEquals(emptyList<Asked>(), settled(ENDED, store = { shelved += it; true }))
        assertFalse(StateFiles.book(out).exists())
        val (layer, hash, letters) = checkNotNull(ReadingService.textHashWithOcr(ReadingService.cached(out).associateBy { it.page }, PAGES))
        assertEquals(setOf(TextHash(KEY, layer, hash, letters)), shelved.toSet())
    }

    @Test
    fun `a complete book read partly by OCR gets its hash under its OCR layer`() {
        val shelved = mutableListOf<TextHash>()
        book(stored = PAGES)
        val pages = ReadingService.cached(out).map { if (it.page == 1) it.copy(source = PageSource.OCR, layer = Ocr.LAYER) else it }
        GZIPOutputStream(out.outputStream()).bufferedWriter().use { it.write(Json.encodeToString(ReadingService.PAGES, pages)) }
        assertEquals(emptyList<Asked>(), settled(ENDED, store = { shelved += it; true }))
        assertEquals(listOf(Ocr.LAYER), shelved.map { it.layer })
        assertFalse(StateFiles.book(out).exists())
    }

    @Test
    fun `only the background book is owed a run, and none while a reader shows a book`() {
        book(stored = 1)
        StateFiles.write(StateFiles.readingBook(context.filesDir), String.serializer(), "other")
        assertEquals(emptyList<Asked>(), settled(ENDED))
        StateFiles.write(StateFiles.readingBook(context.filesDir), String.serializer(), KEY)
        ReadingWork.shown += "other"
        assertEquals(emptyList<Asked>(), settled(ENDED))
    }

    @Test
    fun `its own work is kept, one a system stop put back is replaced no earlier than a spent window's end, and another book's is left`() {
        book(stored = 1)
        val id = UUID.randomUUID()
        assertEquals(emptyList<Asked>(), settled(ENDED, Fake(Found(id, KEY, running = false, attempts = 0, starts = NOW))))
        assertEquals(emptyList<Asked>(), settled(ENDED, Fake(Found(id, KEY, running = true, attempts = 1, starts = NOW))))
        assertEquals(emptyList<Asked>(), settled(ENDED, Fake(Found(id, "other", running = false, attempts = 1, starts = NOW))))
        assertEquals(emptySet<UUID>(), ReadingWork.appCancels.keys)
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.REPLACE)), settled(ENDED, Fake(Found(id, KEY, running = false, attempts = 1, starts = NOW))))
        assertEquals("a replaced work's stop is the app's", setOf(id), ReadingWork.appCancels.keys)
        StateFiles.write(StateFiles.window(context.filesDir), ForegroundWindow.serializer(), ForegroundWindow(NOW - 20 * HOUR, spent = true))
        assertEquals(listOf(Asked(KEY, 4 * HOUR, ExistingWorkPolicy.REPLACE)), settled(ENDED, Fake(Found(id, KEY, running = false, attempts = 1, starts = NOW))))
        assertEquals(listOf(Asked(KEY, 4 * HOUR, ExistingWorkPolicy.KEEP)), settled(ENDED))
        StateFiles.write(StateFiles.window(context.filesDir), ForegroundWindow.serializer(), ForegroundWindow(NOW - 20 * HOUR))
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.REPLACE)), settled(ENDED, Fake(Found(id, KEY, running = false, attempts = 1, starts = NOW))))
    }

    @Test
    fun `a leave makes its book the background book at once, past a spent window, replacing another book's work but never its own`() {
        book(stored = 1)
        StateFiles.write(StateFiles.readingBook(context.filesDir), String.serializer(), "other")
        StateFiles.write(StateFiles.window(context.filesDir), ForegroundWindow.serializer(), ForegroundWindow(NOW - 20 * HOUR, spent = true))
        assertEquals(listOf(Asked(KEY, 0, ExistingWorkPolicy.KEEP)), settled(leave()))
        assertEquals(KEY, StateFiles.read(StateFiles.readingBook(context.filesDir), String.serializer()))
        val other = UUID.randomUUID()
        assertEquals(listOf(Asked(KEY, 0, ExistingWorkPolicy.REPLACE)), settled(leave(), Fake(Found(other, "other", running = true, attempts = 0, starts = NOW))))
        assertEquals(setOf(other), ReadingWork.appCancels.keys)
        assertEquals(emptyList<Asked>(), settled(leave(), Fake(Found(UUID.randomUUID(), KEY, running = false, attempts = 0, starts = NOW))))
        assertEquals("its own work due later", listOf(Asked(KEY, 0, ExistingWorkPolicy.REPLACE)), settled(leave(), Fake(Found(UUID.randomUUID(), KEY, running = false, attempts = 0, starts = NOW + 15 * MINUTE))))
    }

    @Test
    fun `a leave keeps its own work while it runs, which WorkManager lists with no next start`() {
        book(stored = 1)
        assertEquals(emptyList<Asked>(), settled(leave(), Fake(Found(UUID.randomUUID(), KEY, running = true, attempts = 0, starts = Long.MAX_VALUE))))
        assertEquals(emptySet<UUID>(), ReadingWork.appCancels.keys)
    }

    @Test
    fun `settle returns once WorkManager lists the run it asked for, so the next settle finds it`() {
        book(stored = 1)
        val real = Works.of(context)
        val holding = CountDownLatch(1)
        val held = CountDownLatch(1)
        // WorkManager runs its steps one at a time: a listener that waits on its thread holds the steps after it.
        fun hold() {
            val caller = Thread.currentThread()
            WorkManager.getInstance(context).cancelAllWorkByTag(HOLD).result.addListener({
                if (Thread.currentThread() === caller) hold() else {
                    holding.countDown()
                    held.await(WAIT_S, TimeUnit.SECONDS)
                }
            }, Executor(Runnable::run))
        }
        val works = Works({ real.found().also { hold(); assertTrue(holding.await(WAIT_S, TimeUnit.SECONDS)) } }, real.enqueue, real.cancel)
        try {
            runBlocking { real.cancel() }
            runBlocking(Dispatchers.IO) {
                // A leave on WorkManager's clock asks for a run whether or not the app's own start settle got there first.
                val settled = launch { ReadingWork.settle(context, KEY, leave(), works, System.currentTimeMillis()) }
                assertNull("settle waits for WorkManager to take its run", withTimeoutOrNull(WAIT_MS) { settled.join() })
                held.countDown()
                settled.join()
            }
            assertEquals(listOf(KEY to false), runBlocking { real.found() }.map { it.key to it.running })
        } finally {
            held.countDown()
            runBlocking { real.cancel() }
        }
    }

    @Test
    fun `a leave hands the record the reader's facts and keeps its counts, and its refusal only for the same file`() {
        book(stored = 1, emptyRuns = 3, refusal = PdfText.Refusal.UNREADABLE)
        settled(leave())
        assertEquals(BookState(pdf.path, KEY, "Kitab al-Ayn", "record2", PAGES, PDF_BYTES.toLong(), pdf.lastModified(), PdfText.Refusal.UNREADABLE, 3), stored())
        pdf.writeBytes(ByteArray(PDF_BYTES + 1))
        assertEquals(listOf(Asked(KEY, 0, ExistingWorkPolicy.KEEP)), settled(leave()))
        assertEquals(BookState(pdf.path, KEY, "Kitab al-Ayn", "record2", PAGES, PDF_BYTES + 1L, pdf.lastModified(), null, 3), stored())
    }

    @Test
    fun `a worker's start keeps the refusal only for the same file`() {
        book(stored = 1, refusal = PdfText.Refusal.LOCKED)
        runBlocking { ReadingWork.record(context, stored()) }
        assertEquals(PdfText.Refusal.LOCKED, stored().refusal)
        runBlocking { ReadingWork.record(context, stored().copy(pdfBytes = PDF_BYTES + 1L)) }
        assertNull(stored().refusal)
    }

    @Test
    fun `a leave of a PDF that did not open records nothing and asks again for the background book's run its open cancelled`() {
        book(stored = 1)
        book(stored = 1, key = OTHER)
        val before = StateFiles.book(out).readText()
        assertEquals(listOf(Asked(OTHER, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(Trigger.Leave(BookState(pdf.path, KEY, "Kitab", "record", 0, pdf.length(), pdf.lastModified()))))
        assertEquals(before, StateFiles.book(out).takeIf { it.exists() }?.readText())
        assertEquals(OTHER, StateFiles.read(StateFiles.readingBook(context.filesDir), String.serializer()))
    }

    @Test
    fun `a leave of the background book itself before its PDF opened asks again for its run from its record`() {
        book(stored = 1)
        val before = StateFiles.book(out).readText()
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(Trigger.Leave(BookState(pdf.path, KEY, "Kitab", "record", 0, pdf.length(), pdf.lastModified()))))
        assertEquals(before, StateFiles.book(out).readText())
    }

    @Test
    fun `a stopped left book does not take the background turn, so the background book gets its run back`() {
        book(stored = 1, key = OTHER)
        book(stored = 1)
        StateFiles.write(StateFiles.readingBook(context.filesDir), String.serializer(), OTHER)
        StateFiles.write(StateFiles.stopped(out), Long.serializer(), NOW)
        assertEquals(listOf(Asked(OTHER, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(leave()))
        assertEquals(OTHER, StateFiles.read(StateFiles.readingBook(context.filesDir), String.serializer()))
    }

    @Test
    fun `after a Stop, a leave that waits for the open finds the book readable again, however long the open's cancel takes`() {
        book(stored = 1)
        StateFiles.write(StateFiles.stopped(out), Long.serializer(), NOW)
        val release = CompletableDeferred<Unit>()
        val unique = Unique(release)
        val dying = UUID.randomUUID()
        unique.work = Found(dying, KEY, running = false, attempts = 0, starts = NOW + 15 * MINUTE)
        ReadingWork.shown += KEY
        runBlocking(Dispatchers.IO) {
            val opened = launch {
                ReadingWork.cancel(unique.works, NOW)
                ReadingWork.settle(context, KEY, Trigger.Open, unique.works, NOW)
            }
            ReadingWork.shown -= KEY
            val left = launch {
                opened.join()
                ReadingWork.settle(context, KEY, leave(), unique.works, NOW)
            }
            assertNull(withTimeoutOrNull(WAIT_MS) { left.join() })
            release.complete(Unit)
            left.join()
        }
        assertFalse(StateFiles.stopped(out).exists())
        assertEquals(listOf(dying), unique.cancelled)
        assertEquals(KEY to NOW, unique.work?.let { it.key to it.starts })
    }

    @Test
    fun `an open then a leave of the background book replace its work the open cancelled, still listed, with the run it owes`() {
        for (pages in listOf(PAGES, 0)) {
            book(stored = 1)
            ReadingWork.appCancels.clear()
            val unique = Unique()
            val dying = UUID.randomUUID()
            unique.work = Found(dying, KEY, running = false, attempts = 0, starts = NOW + 15 * MINUTE)
            ReadingWork.shown += KEY
            runBlocking {
                ReadingWork.cancel(unique.works, NOW)
                ReadingWork.settle(context, KEY, Trigger.Open, unique.works, NOW)
                ReadingWork.shown -= KEY
                ReadingWork.settle(context, KEY, Trigger.Leave(BookState(pdf.path, KEY, "Kitab al-Ayn", "record2", pages, pdf.length(), pdf.lastModified())), unique.works, NOW)
            }
            assertEquals("$pages", listOf(dying), unique.cancelled)
            assertEquals("$pages", KEY to NOW + if (pages == 0) 15 * MINUTE else 0, unique.work?.let { it.key to it.starts })
        }
    }

    @Test
    fun `an open then a leave of the background book while its run stops give the book its run at once, also past a run end that asked again`() {
        for (ended in listOf(false, true)) {
            book(stored = 1)
            ReadingWork.appCancels.clear()
            val unique = Unique()
            val running = UUID.randomUUID()
            unique.work = Found(running, KEY, running = true, attempts = 0, starts = Long.MAX_VALUE)
            ReadingWork.shown += KEY
            runBlocking {
                ReadingWork.cancel(unique.works, NOW)
                ReadingWork.settle(context, KEY, Trigger.Open, unique.works, NOW)
                ReadingWork.shown -= KEY
                if (ended) {
                    ReadingWork.stopped(context.filesDir, running, KEY, WorkInfo.STOP_REASON_CANCELLED_BY_APP, NOW)
                    unique.work = null
                    ReadingWork.settle(context, KEY, Trigger.RunEnd(null, wrote = true), unique.works, NOW)
                }
                ReadingWork.settle(context, KEY, leave(), unique.works, NOW)
            }
            assertEquals("$ended", KEY to NOW, unique.work?.let { it.key to it.starts })
            assertFalse("$ended", StateFiles.stopped(out).exists())
        }
    }

    @Test
    fun `a book is complete only with every page index stored, so a missing page owes a run and keeps the record`() {
        book(stored = PAGES + 1)
        val pages = ReadingService.cached(out).filter { it.page != 1 }
        GZIPOutputStream(out.outputStream()).bufferedWriter().use { it.write(Json.encodeToString(ReadingService.PAGES, pages)) }
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(ENDED, store = { error("no hash for a book missing a page") }))
        assertTrue(StateFiles.book(out).exists())
    }

    @Test
    fun `a leave of a book whose read ended at once, complete or refused, asks again for the background book's run its open cancelled`() {
        val hashed = mutableListOf<TextHash>()
        book(stored = 1, key = OTHER)
        book(stored = PAGES)
        StateFiles.write(StateFiles.readingBook(context.filesDir), String.serializer(), OTHER)
        assertEquals(listOf(Asked(OTHER, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(leave(), store = { hashed += it; true }))
        assertEquals(listOf(KEY), hashed.map { it.partKey }.distinct())
        assertEquals(OTHER, StateFiles.read(StateFiles.readingBook(context.filesDir), String.serializer()))
        book(stored = 1, key = OTHER)
        book(stored = 1, refusal = PdfText.Refusal.TOO_BIG)
        StateFiles.write(StateFiles.readingBook(context.filesDir), String.serializer(), OTHER)
        assertEquals(listOf(Asked(OTHER, 15 * MINUTE, ExistingWorkPolicy.KEEP)), settled(leave()))
        assertEquals(OTHER, StateFiles.read(StateFiles.readingBook(context.filesDir), String.serializer()))
    }

    @Test
    fun `a record with no known page count is never complete, with or without its text file`() {
        val hashed = mutableListOf<TextHash>()
        book(stored = 0)
        StateFiles.write(StateFiles.book(out), BookState.serializer(), stored().copy(pages = 0))
        assertEquals(emptyList<Asked>(), settled(ENDED, store = { hashed += it; true }))
        assertTrue(StateFiles.book(out).exists())
        book(stored = PAGES)
        StateFiles.write(StateFiles.book(out), BookState.serializer(), stored().copy(pages = 0))
        assertEquals(emptyList<Asked>(), settled(ENDED, store = { hashed += it; true }))
        assertTrue(StateFiles.book(out).exists())
        assertEquals(emptyList<TextHash>(), hashed)
    }

    @Test
    fun `after the notification's Stop, the next open and leave ask for the run again`() {
        book(stored = 1)
        ReadingWork.stopped(context.filesDir, UUID.randomUUID(), KEY, WorkInfo.STOP_REASON_CANCELLED_BY_APP, NOW)
        assertEquals(emptyList<Asked>(), settled(leave()))
        ReadingWork.shown += KEY
        assertEquals(emptyList<Asked>(), settled(Trigger.Open))
        ReadingWork.shown -= KEY
        assertEquals(listOf(Asked(KEY, 0, ExistingWorkPolicy.KEEP)), settled(leave()))
    }

    @Test
    fun `a run's end or the main process's start asks for nothing while the book is shown, and does once it is closed`() {
        book(stored = 1)
        ReadingWork.shown += KEY
        val fake = Fake()
        runBlocking {
            ReadingWork.afterRun(context, KEY, ENDED, MutableStateFlow(false), fake.works) { true }
            ReadingWork.processStarted(context, fake.works) { true }
        }
        assertEquals(emptyList<Asked>(), fake.asked)
        ReadingWork.shown -= KEY
        runBlocking { ReadingWork.processStarted(context, fake.works) { true } }
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), fake.asked)
    }

    @Test
    fun `one settle at a time across books, as reading is one unique work`() {
        book(stored = 1, key = OTHER)
        book(stored = 1)
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val held = Works({ inside.complete(Unit); release.await(); emptyList() }, { _, _ -> }, {})
        runBlocking(Dispatchers.IO) {
            val first = launch { ReadingWork.settle(context, KEY, Trigger.Start, held, NOW) }
            inside.await()
            assertNull("another book's settle waits", withTimeoutOrNull(WAIT_MS) { ReadingWork.settle(context, OTHER, Trigger.Open, Fake().works, NOW) })
            release.complete(Unit)
            first.join()
        }
    }

    @Test
    fun `a run's end for one book and a leave of another queue the left book once, and every work replaced was noted first`() {
        for (endFirst in listOf(true, false)) {
            book(stored = 1)
            book(stored = 1, key = OTHER)
            ReadingWork.appCancels.clear()
            val unique = Unique()
            runBlocking {
                val end = suspend { ReadingWork.settle(context, OTHER, Trigger.RunEnd(null, wrote = true), unique.works, NOW) }
                val left = suspend { ReadingWork.settle(context, KEY, leave(), unique.works, NOW) }
                if (endFirst) {
                    end()
                    left()
                } else {
                    left()
                    end()
                }
            }
            assertEquals(KEY, unique.work?.key)
            assertTrue("$endFirst", ReadingWork.appCancels.keys.containsAll(unique.cancelled))
        }
    }

    @Test
    fun `a work still running behind one put back keeps its book's settle from replacing it`() {
        book(stored = 1)
        assertEquals(emptyList<Asked>(), settled(ENDED, Fake(Found(UUID.randomUUID(), KEY, running = false, attempts = 1, starts = NOW), Found(UUID.randomUUID(), KEY, running = true, attempts = 0, starts = NOW))))
    }

    @Test
    fun `a run's end still settles when WorkManager says nothing within a minute`() {
        book(stored = 1)
        val fake = Fake()
        runTest {
            val end = launch { ReadingWork.afterRun(context, KEY, ENDED, MutableStateFlow(true), fake.works) { true } }
            advanceTimeBy(MINUTE - 1)
            runCurrent()
            assertEquals(emptyList<Asked>(), fake.asked)
            end.join()
        }
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), fake.asked)
    }

    @Test
    fun `a noted cancel is forgotten a day after its work is gone, never sooner, as a cancelled run's stop comes after the open's settle`() {
        book(stored = 1)
        val old = UUID.randomUUID()
        val fresh = UUID.randomUUID()
        val queued = UUID.randomUUID()
        ReadingWork.appCancels[old] = NOW - 24 * HOUR
        ReadingWork.appCancels[fresh] = NOW - MINUTE
        ReadingWork.appCancels[queued] = NOW - 48 * HOUR
        settled(ENDED, Fake(Found(queued, KEY, running = false, attempts = 0, starts = NOW)))
        assertEquals(setOf(fresh, queued), ReadingWork.appCancels.keys)
    }

    @Test
    fun `a cleared window replaces the work held to its end at once, even one that never ran`() {
        book(stored = 1)
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.REPLACE)), settled(Trigger.Window, Fake(Found(UUID.randomUUID(), KEY, running = false, attempts = 0, starts = NOW))))
    }

    @Test
    fun `a run counts as writing no page from its start until its end says it wrote one, and its end keeps its refusal`() {
        book(stored = 1, emptyRuns = 2)
        runBlocking { ReadingWork.record(context, stored().copy(title = "Kitab al-Ayn")) }
        assertEquals(3, stored().emptyRuns)
        assertEquals("Kitab al-Ayn", stored().title)
        settled(Trigger.RunEnd(PdfText.Refusal.TOO_BIG, wrote = false))
        assertEquals(3 to PdfText.Refusal.TOO_BIG, stored().emptyRuns to stored().refusal)
        runBlocking { ReadingWork.record(context, stored()) }
        settled(Trigger.RunEnd(null, wrote = true))
        assertEquals(0, stored().emptyRuns)
        assertNull(stored().refusal)
    }

    @Test
    fun `the record's updates are made one at a time, so none is lost`() {
        book(stored = 1)
        val facts = stored()
        runBlocking(Dispatchers.IO) { (1..UPDATES).map { async { ReadingWork.record(context, facts) } }.awaitAll() }
        assertEquals(UPDATES, stored().emptyRuns)
    }

    @Test
    fun `the worker's first foreground start after 24 hours or more opens a window, and one inside it keeps it`() {
        val window = StateFiles.window(context.filesDir)
        ReadingWork.foregroundStarted(context.filesDir, NOW)
        assertEquals(ForegroundWindow(NOW), StateFiles.read(window, ForegroundWindow.serializer()))
        ReadingWork.foregroundStarted(context.filesDir, NOW + 23 * HOUR)
        assertEquals(ForegroundWindow(NOW), StateFiles.read(window, ForegroundWindow.serializer()))
        ReadingWork.foregroundStarted(context.filesDir, NOW + 24 * HOUR)
        assertEquals(ForegroundWindow(NOW + 24 * HOUR), StateFiles.read(window, ForegroundWindow.serializer()))
    }

    @Test
    fun `KJB's start clears a spent window and asks again at once for the run held to its end, and leaves an open one`() {
        book(stored = 1)
        val window = StateFiles.window(context.filesDir)
        val fake = Fake(Found(UUID.randomUUID(), KEY, running = false, attempts = 0, starts = NOW))
        StateFiles.write(window, ForegroundWindow.serializer(), ForegroundWindow(NOW - 20 * HOUR))
        runBlocking { ReadingWork.activityStarted(context, fake.works, NOW) }
        assertTrue(window.exists())
        assertEquals(emptyList<Asked>(), fake.asked)
        StateFiles.write(window, ForegroundWindow.serializer(), ForegroundWindow(NOW - 20 * HOUR, spent = true))
        runBlocking { ReadingWork.activityStarted(context, fake.works, NOW) }
        assertFalse(window.exists())
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.REPLACE)), fake.asked)
    }

    @Test
    fun `a run's end settles once WorkManager no longer runs it, as its own work found running is left alone`() {
        book(stored = 1)
        val fake = Fake()
        val running = MutableStateFlow(true)
        runBlocking {
            val end = launch { ReadingWork.afterRun(context, KEY, ENDED, running, fake.works) { true } }
            yield()
            assertEquals(emptyList<Asked>(), fake.asked)
            running.value = false
            end.join()
        }
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), fake.asked)
    }

    @Test
    fun `the main process's start settles the background book and every record, whose complete book gets its hash`() {
        val shelved = mutableListOf<TextHash>()
        book(stored = PAGES, key = DONE)
        book(stored = 1)
        val fake = Fake()
        runBlocking { ReadingWork.processStarted(context, fake.works) { shelved += it; true } }
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), fake.asked)
        assertEquals(listOf(DONE), shelved.map { it.partKey })
        assertFalse(StateFiles.book(ReadingService.textFile(context.filesDir, DONE)).exists())
        assertTrue(StateFiles.book(out).exists())
    }

    @Test
    fun `a WorkManager call or a shelf write that fails for one book leaves the other books their settle`() {
        val shelved = mutableListOf<TextHash>()
        book(stored = PAGES, key = DONE)
        book(stored = 1)
        // WorkManager's database failing the background book's enqueue, as its Operation then fails settle's await.
        val failing = Works({ emptyList() }, { _, _ -> throw IllegalStateException("enqueue") }, {})
        val started = runBlocking { runCatching { ReadingWork.processStarted(context, failing) { shelved += it; true } } }
        assertEquals(listOf(DONE), shelved.map { it.partKey })
        assertTrue("logged, not thrown: $started", started.isSuccess)

        // A left book complete whose hash fails to be stored: the background book still gets back its run.
        book(stored = PAGES, key = DONE)
        book(stored = 1)
        val fake = Fake()
        val left = runBlocking { runCatching { ReadingWork.settle(context, DONE, Trigger.Leave(BookState(pdf.path, DONE, "Kitab", "record", PAGES, pdf.length(), pdf.lastModified())), fake.works, NOW) { error("the shelf") } } }
        assertEquals(listOf(Asked(KEY, 15 * MINUTE, ExistingWorkPolicy.KEEP)), fake.asked)
        assertTrue("logged, not thrown: $left", left.isSuccess)
    }

    @Test
    fun `a read-along run's end asks at once for the background book's run that waited for it, and leaves one that never ran, a running one and another book's`() {
        book(stored = 1)
        assertEquals(listOf(Asked(KEY, 0, ExistingWorkPolicy.REPLACE)), settled(Trigger.ReadAlongEnd, Fake(Found(UUID.randomUUID(), KEY, running = false, attempts = 1, starts = NOW + 15 * MINUTE))))
        assertEquals(emptyList<Asked>(), settled(Trigger.ReadAlongEnd, Fake(Found(UUID.randomUUID(), KEY, running = false, attempts = 0, starts = NOW + 15 * MINUTE))))
        assertEquals(emptyList<Asked>(), settled(Trigger.ReadAlongEnd, Fake(Found(UUID.randomUUID(), KEY, running = true, attempts = 1, starts = NOW))))
        assertEquals(emptyList<Asked>(), settled(Trigger.ReadAlongEnd, Fake(Found(UUID.randomUUID(), OTHER, running = false, attempts = 1, starts = NOW + 15 * MINUTE))))
        // With no work listed there was none that waited.
        assertEquals(emptyList<Asked>(), settled(Trigger.ReadAlongEnd))
        // At the end of a user run's loop (ReadAlongRun), as WorkManager does not run in these tests.
        val end = File("src/main/java/app/lyrify/reading/ReadAlong.kt").readText().substringAfter("class ReadAlongRun", "").substringAfter("                } finally {\n                    lock.release()", "").substringBefore("stopSelf(latest)")
        assertTrue(end, end.contains("ReadingWork.settle(applicationContext, it, Trigger.ReadAlongEnd)"))
    }

    @Test
    fun `settle runs at the main process's start, at KJB's start and at the reader's leave, after the open's noted cancel`() {
        val app = File("src/main/java/app/lyrify/Lyrify.kt").readText()
        assertTrue(app.substringAfter("if (getProcessName() == packageName) {").substringBefore("\n        }\n").contains("ReadingWork.processStarted(this@LyrifyApplication)"))
        val main = File("src/main/java/app/lyrify/ui/MainActivity.kt").readText()
        assertTrue(main.substringAfter("override fun onStart()").substringBefore("override fun onStop()").contains("ReadingWork.activityStarted(applicationContext)"))
        val reader = File("src/main/java/app/lyrify/ui/ReaderScreen.kt").readText()
        assertFalse(reader.contains("LaunchedEffect(key) {"))
        assertTrue(File("src/main/java/app/lyrify/reading/ReadingWork.kt").readText().contains("cancelUniqueWork(ReadingWorker.WORK).await()"))
        assertFalse(reader.contains("cancelUniqueWork(ReadingWorker.WORK)"))
        val effect = reader.substringAfter("val pageCount by rememberUpdatedState(count)").substringAfter("DisposableEffect(key) {").substringBefore("// The text and outline")
        val opened = effect.substringBefore("onDispose {")
        val steps = listOf("ReadingWork.shown += key", "val opened = Lyrify.background.launch {", "ReadingWork.cancel(Works.of(context.applicationContext))", "ReadingWork.settle(context.applicationContext, key, Trigger.Open)").map { opened.indexOf(it) }
        assertTrue("$steps", steps.all { it >= 0 } && steps == steps.sorted())
        val leave = effect.substringAfter("onDispose {")
        val left = listOf("ReadingWork.shown -= key", "if (activity?.isChangingConfigurations != true) {", "opened.join()", "ReadingWork.settle(context.applicationContext, key, Trigger.Leave(BookState(file.path, key, title, view.recordId, pageCount, file.length(), file.lastModified())))").map { leave.indexOf(it) }
        assertTrue("$left", left.all { it >= 0 } && left == left.sorted())
        assertTrue(reader.substringAfter("override fun ended(failed: PdfText.Refusal?) {").contains("if (!reading) Lyrify.background.launch { ReadingWork.settle(context.applicationContext, key, Trigger.Open) }"))
    }

    @Test
    fun `the worker reads nothing while a reader shows a book, counts its run, opens the window and settles at its end`() {
        // As OcrJobTest reads the run's first step, from the source: WorkManager does not run in these tests.
        val work = File("src/main/java/app/lyrify/reading/ReadingWork.kt").readText().substringAfter("override suspend fun doWork(): Result {").substringBefore("companion object")
        val steps = listOf("if (ReadingWork.shown.isNotEmpty()) return Result.success()", "if (SoundAnalysis.running.isLocked) return Result.retry()", "ReadingWork.record(app, ", "client.read(").map { work.indexOf(it) }
        assertTrue("$steps", steps.all { it >= 0 } && steps == steps.sorted())
        assertTrue(Regex("""setForeground\(foregroundInfo\([^)]*\)\)\s*ReadingWork\.foregroundStarted\(app\.filesDir, """).containsMatchIn(work))
        assertTrue(Regex("""catch \(e: CancellationException\) \{[^}]*val reason = stopReason\s*ReadingWork\.stopped\(app\.filesDir, id, key, reason, """).containsMatchIn(work))
        assertTrue(Regex("""finally \{[\s\S]*ReadingWork\.afterRun\(app, key, Trigger\.RunEnd\([\s\S]*getWorkInfoByIdFlow\(id\)\.map \{ it\?\.state == WorkInfo\.State\.RUNNING \}""").containsMatchIn(work))
    }

    /** What settle asked of WorkManager: a run of the book its tag names, after [delayMs], under [policy]. */
    private data class Asked(val key: String?, val delayMs: Long, val policy: ExistingWorkPolicy)

    /** WorkManager's side, faked: the unfinished work it holds, and what settle asked of it. */
    private class Fake(vararg found: Found) {
        val requests = mutableListOf<OneTimeWorkRequest>()
        val asked = mutableListOf<Asked>()
        val works = Works({ found.toList() }, { request, policy ->
            requests += request
            asked += Asked(request.tags.firstOrNull { it.startsWith(ReadingWork.TAG) }?.removePrefix(ReadingWork.TAG), request.workSpec.initialDelay, policy)
        }, {})
    }

    /** WorkManager's one unique `reading` work, faked: KEEP keeps the work there, REPLACE cancels it; found answers once [release] is done. */
    private class Unique(release: CompletableDeferred<Unit> = CompletableDeferred(Unit)) {
        var work: Found? = null
        val cancelled = mutableListOf<UUID>()
        // The cancel leaves the work listed, as WorkManager does until its Operation is done.
        val works = Works({ release.await(); listOfNotNull(work) }, { request, policy ->
            if (work == null || policy == ExistingWorkPolicy.REPLACE) {
                work?.let { cancelled += it.id }
                work = Found(request.id, request.tags.first { it.startsWith(ReadingWork.TAG) }.removePrefix(ReadingWork.TAG), running = false, attempts = 0, starts = NOW + request.workSpec.initialDelay)
            }
        }, {})
    }

    /** Settles [KEY] twice from the same state, as settle may run again at any time, and returns what it asked once. */
    private fun settled(trigger: Trigger, fake: Fake = Fake(), store: suspend (TextHash) -> Boolean = { true }): List<Asked> = runBlocking {
        val runs = (1..2).map {
            fake.asked.clear()
            ReadingWork.settle(context, KEY, trigger, fake.works, NOW, store)
            fake.asked.toList() to listOf(StateFiles.book(out), StateFiles.stopped(out), StateFiles.readingBook(context.filesDir)).map { file -> file.takeIf { it.exists() }?.readText() }
        }
        assertEquals("settled twice", runs[0], runs[1])
        runs[0].first
    }

    private fun leave() = Trigger.Leave(BookState(pdf.path, KEY, "Kitab al-Ayn", "record2", PAGES, pdf.length(), pdf.lastModified()))

    private fun stored(): BookState = checkNotNull(StateFiles.read(StateFiles.book(out), BookState.serializer()))

    /** The background book [key]: its PDF, its record, and its first [stored] pages read ([waiting] stored waiting for OCR). */
    private fun book(stored: Int, emptyRuns: Int = 0, refusal: PdfText.Refusal? = null, waiting: Set<Int> = emptySet(), key: String = KEY) {
        val out = ReadingService.textFile(context.filesDir, key)
        pdf.parentFile?.mkdirs()
        pdf.writeBytes(ByteArray(PDF_BYTES))
        StateFiles.write(StateFiles.book(out), BookState.serializer(), BookState(pdf.path, key, "Kitab", "record", PAGES, PDF_BYTES.toLong(), pdf.lastModified(), refusal, emptyRuns))
        StateFiles.write(StateFiles.readingBook(context.filesDir), String.serializer(), key)
        out.delete()
        if (stored > 0) {
            val pages = (0 until stored).map { i ->
                if (i in waiting) {
                    PageText(i, 600f, 800f, 0, PageSource.OCR, PdfText.LAYER, lines = emptyList())
                } else {
                    PageText(i, 600f, 800f, 0, PageSource.TEXT, PdfText.LAYER, lines = listOf(TextLine(TextDir.LTR, TextBox(0f, 0f, 1f, 1f), listOf(Word("Kit$i", TextBox(0f, 0f, 1f, 1f), 0)))))
                }
            }
            out.parentFile?.mkdirs()
            GZIPOutputStream(out.outputStream()).bufferedWriter().use { it.write(Json.encodeToString(ReadingService.PAGES, pages)) }
        }
    }

    private companion object {
        const val KEY = "0123"
        const val DONE = "4567"
        const val OTHER = "89ab"
        // A settle that does not wait ends in milliseconds, so 2 s still tells the two apart on a loaded host.
        const val WAIT_MS = 2_000L
        const val WAIT_S = 30L
        const val HOLD = "settle-test-hold"
        const val PAGES = 3
        const val PDF_BYTES = 10
        const val UPDATES = 40
        const val NOW = 1_800_000_000_000L
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        val ENDED = Trigger.RunEnd(null, wrote = false)
    }
}
