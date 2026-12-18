package app.lyrify.reading

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.models.inForeground
import app.lyrify.overnight.whenStopped
import app.lyrify.sound.SoundAnalysis
import app.lyrify.ui.EXTRA_DESTINATION
import app.lyrify.ui.MainActivity
import app.lyrify.ui.readerDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.serializer
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * 5.4's background reading of the book the reader left part read: it binds [ReadingService] through [ReadingClient]
 * in the foreground ("Reading <title>: page 40 of 312" with Stop, opening the book), with the OCR models once they are
 * here. One book at a time ([WORK]): the reader cancels it when it opens a book, as pages the open reader asks for come
 * first. A text hash it gets (3.2) goes to the shelf, whose pass may then attach the same text (13.4).
 *
 * It waits, retried later, while the sound analysis runs, so two runtimes never load together, and while a read-along
 * run started on the phone goes, as its READ would stop that run's read: checked at its start and again on the main
 * thread as its READ is sent, where the user run marks itself before its own READ. A user run that starts after the
 * READ stops this read instead, which then retries. A run that waited at its start goes again at the user run's end
 * ([Trigger.ReadAlongEnd]), not after WorkManager's backoff.
 */
class ReadingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // A reader shows a book: no read and nothing counted; its leave's settle asks for the run again (design F).
        if (ReadingWork.shown.isNotEmpty()) return Result.success()
        if (SoundAnalysis.running.isLocked) return Result.retry()
        if (synchronized(ReadAlong.gate) { ReadAlong.userRun != null }) return Result.retry()
        val app = applicationContext
        val file = File(inputData.getString(FILE) ?: return Result.failure())
        val key = inputData.getString(KEY) ?: return Result.failure()
        val title = inputData.getString(TITLE).orEmpty()
        val record = inputData.getString(RECORD).orEmpty()
        val count = inputData.getInt(PAGES, 0)
        ReadingWork.record(app, withContext(Dispatchers.IO) { BookState(file.path, key, title, record, count, file.length(), file.lastModified()) })
        val out = ReadingService.textFile(app.filesDir, key)
        val models = OcrModels.folder(app.filesDir).takeIf { withContext(Dispatchers.IO) { OcrModels.ready(it, OcrModels.release) } }
        val before = withContext(Dispatchers.IO) { ReadingService.cached(out) }
        var done = before.size
        var found: TextHash? = null
        var failed: PdfText.Refusal? = null
        try {
            inForeground({
                setForeground(foregroundInfo(app, id, title, record, done, count))
                ReadingWork.foregroundStarted(app.filesDir, System.currentTimeMillis())
            }) { e ->
                Log.w(LOG_TAG, "reading: not in the foreground (${e.javaClass.simpleName})")
            }
            failed = withContext(Dispatchers.Main) {
                val client = ReadingClient(app, background = true, yields = { synchronized(ReadAlong.gate) { ReadAlong.userRun != null } })
                try {
                    suspendCancellableCoroutine { ended ->
                        client.read(file, out, 0, true, object : ReadingClient.Reader {
                            override fun contents(entries: List<Contents>) = Unit

                            override fun page(text: PageText) {
                                done++
                                setForegroundAsync(foregroundInfo(app, id, title, record, done, count))
                            }

                            override fun hashed(layer: String, hash: String, letters: Long) {
                                found = TextHash(key, layer, hash, letters)
                            }

                            override fun ended(failed: PdfText.Refusal?) = ended.resume(failed)
                        }, models)
                    }
                } finally {
                    client.close()
                }
            }
        } catch (e: CancellationException) {
            // getStopReason reads WorkManager's own field, which a cancel sets to 1 on every API (work-runtime 2.12.0's
            // CancelWorkRunnable).
            @SuppressLint("NewApi") val reason = stopReason
            ReadingWork.stopped(app.filesDir, id, key, reason, System.currentTimeMillis())
            throw e
        } finally {
            // A page written is one more page on disk that no longer waits.
            Lyrify.background.launch {
                val wrote = ReadingService.cached(out).count { !Ocr.waits(it, models = true) } > before.count { !Ocr.waits(it, models = true) }
                ReadingWork.afterRun(app, key, Trigger.RunEnd(failed.takeIf { it != PdfText.Refusal.RETRY }, wrote), WorkManager.getInstance(app).getWorkInfoByIdFlow(id).map { it?.state == WorkInfo.State.RUNNING })
            }
        }
        found?.let { ReadingWork.shelve(app, it) }
        return if (failed == PdfText.Refusal.RETRY) Result.retry() else Result.success()
    }

    companion object {
        /** The one book read in the background. */
        const val WORK = "reading"
        private const val FILE = "file"
        private const val KEY = "key"
        private const val TITLE = "title"
        private const val RECORD = "record"
        private const val PAGES = "pages"
        private const val CHANNEL = "reading"
        private const val NOTIFICATION_ID = 11
        internal const val RETRY_MINUTES = 15L

        /** A run of [book] after [delayMs], under the constraints and backoff 623e65db's start used, tagged with its key. */
        internal fun request(book: BookState, delayMs: Long): OneTimeWorkRequest = OneTimeWorkRequestBuilder<ReadingWorker>()
            .setInputData(workDataOf(FILE to book.file, KEY to book.key, RECORD to book.record, TITLE to book.title, PAGES to book.pages))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_MINUTES, TimeUnit.MINUTES)
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .addTag(ReadingWork.TAG + book.key)
            .build()

        /** "Reading <title>: page 40 of 312" with Stop, opening the book; mediaProcessing on Android 15 and later, dataSync before (5.4). */
        private fun foregroundInfo(context: Context, work: UUID, title: String, record: String, done: Int, count: Int): ForegroundInfo {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.reader_channel), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(
                context,
                0,
                // SINGLE_TOP: with KJB open already, MainActivity gets the destination in onNewIntent (as the player's does).
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_DESTINATION, readerDestination(record)),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val stop = WorkManager.getInstance(context).createCancelPendingIntent(work)
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_kjb)
                .setContentTitle(context.getString(R.string.reader_reading, title, done.coerceAtMost(count), count))
                .setProgress(count, done.coerceAtMost(count), count == 0)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, context.getString(R.string.reader_stop), stop).build())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            return ForegroundInfo(NOTIFICATION_ID, notification, type)
        }
    }
}

/** Why settle runs (design F, "Where it runs"), with the facts each hands it. */
internal sealed interface Trigger {
    /** An open of the book: it may be read again after a Stop, and the runs that wrote no page are counted from none. */
    data object Open : Trigger

    /** A leave or handoff, with the reader's [facts] (input, PDF size and time): a book that owes a run becomes the background book; otherwise the background book is settled again. */
    data class Leave(val facts: BookState) : Trigger

    /** A run's end: its lasting [refusal] (never RETRY) and whether it [wrote] a page to disk. */
    data class RunEnd(val refusal: PdfText.Refusal?, val wrote: Boolean) : Trigger

    /** The main process's start. */
    data object Start : Trigger

    /** `MainActivity`'s start cleared a spent window. */
    data object Window : Trigger

    /** A read-along user run's end: the background book's work that waited for it at its start (retried, never run) goes at once. */
    data object ReadAlongEnd : Trigger
}

/** An unfinished `reading` work: its id, the book its tag names, whether it runs, WorkManager's run attempts and when it [starts]. */
internal data class Found(val id: UUID, val key: String?, val running: Boolean, val attempts: Int, val starts: Long)

/** The WorkManager calls settle makes, as parameters so tests fake them (as AiNightTest fakes its flows). */
internal class Works(val found: suspend () -> List<Found>, val enqueue: suspend (OneTimeWorkRequest, ExistingWorkPolicy) -> Unit, val cancel: suspend () -> Unit) {
    companion object {
        fun of(context: Context) = Works(
            found = {
                WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ReadingWorker.WORK).first().filter { !it.state.isFinished }.map { info ->
                    Found(info.id, info.tags.firstOrNull { it.startsWith(ReadingWork.TAG) }?.removePrefix(ReadingWork.TAG), info.state == WorkInfo.State.RUNNING, info.runAttemptCount, info.nextScheduleTimeMillis)
                }
            },
            // Done once WorkManager lists the run, so the next settle finds it.
            enqueue = { request, policy -> WorkManager.getInstance(context).enqueueUniqueWork(ReadingWorker.WORK, policy, request).await() },
            // Done once WorkManager no longer lists the work as unfinished.
            cancel = { WorkManager.getInstance(context).cancelUniqueWork(ReadingWorker.WORK).await() },
        )
    }
}

/**
 * Design F's settle(book), the one scheduler of the background reading, in the main process: what the book owes from
 * its state on disk, scheduled through [Works], one settle at a time across books, as `reading` is one unique work.
 */
internal object ReadingWork {
    /** The tag naming a request's book, `reading-book-<key>`. */
    const val TAG = "reading-book-"

    /** The book keys a reader shows (design F, "A reader shows a book"): added at the open, before its settle, and taken back at the leave. */
    val shown: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The `reading` works the app cancelled or replaced itself, with when, so their stop path writes no `.stopped`. */
    val appCancels: ConcurrentHashMap<UUID, Long> = ConcurrentHashMap()

    /** Every settle and record holds it: one unique work, and `reading-book` is app-wide. */
    private val lock = Mutex()

    /** settle for [key] after [trigger], idempotent: the same state on disk asks for the same run. */
    suspend fun settle(
        context: Context,
        key: String,
        trigger: Trigger,
        works: Works = Works.of(context),
        now: Long = System.currentTimeMillis(),
        store: suspend (TextHash) -> Boolean = { shelve(context, it) },
    ) = lock.withLock {
        // A WorkManager call (its database, the job limit) or a shelf write that fails for one book, logged, leaves the
        // other its settle.
        suspend fun settledFor(book: String, by: Trigger) = try {
            settled(context, book, by, works, now, store)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "reading: settle not done (${e.javaClass.simpleName})")
        }
        settledFor(key, trigger)
        // A left book that did not become the background book (no page count, stopped, refused or complete), or the
        // background book itself left before its PDF opened: the background book gets back the run its open cancelled.
        if (trigger is Trigger.Leave) StateFiles.read(StateFiles.readingBook(context.filesDir), String.serializer())?.takeIf { it != key || trigger.facts.pages == 0 }?.let { settledFor(it, Trigger.Start) }
    }

    /** The worker's start hands settle its input: `.book` from [facts], its refusal kept for the same file and this run counted as writing no page until its end says it did. */
    suspend fun record(context: Context, facts: BookState) = lock.withLock {
        val file = StateFiles.book(ReadingService.textFile(context.filesDir, facts.key))
        val old = StateFiles.read(file, BookState.serializer())
        StateFiles.write(file, BookState.serializer(), facts.copy(refusal = old?.refusal?.takeIf { old.pdfBytes == facts.pdfBytes && old.pdfModified == facts.pdfModified }, emptyRuns = (old?.emptyRuns ?: 0) + 1))
    }

    /** Adds [hash] to the shelf unless it is there; false before the shelf has started, so the book keeps its `.book` for the next settle. */
    suspend fun shelve(context: Context, hash: TextHash): Boolean =
        ShelfGraph.shelf.value?.textHashes?.contains(hash) == true || ShelfGraph.change(context) { stored, _ -> stored.copy(textHashes = stored.textHashes + hash) }

    /** The app's own cancel of `reading` (the open's): every unfinished work is noted first, so its stop writes no `.stopped`. */
    suspend fun cancel(works: Works, now: Long = System.currentTimeMillis()) {
        works.found().forEach { appCancels[it.id] = now }
        works.cancel()
    }

    /**
     * The stop path of the run [id] reading [key], from WorkManager's stop [reason] (design F, "Stop and cancel"):
     * Android's foreground timeout marks the window spent (one stored 6 hours back if none was, Android's 6 hours in 24
     * ending now); a cancel the app noted is taken back; any other cancel is the notification's Stop, which stops the
     * book until its next open; any other stop leaves nothing.
     */
    fun stopped(filesDir: File, id: UUID, key: String, reason: Int, now: Long) {
        when {
            reason == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> synchronized(this) {
                val window = StateFiles.window(filesDir)
                StateFiles.write(window, ForegroundWindow.serializer(), (StateFiles.read(window, ForegroundWindow.serializer()) ?: ForegroundWindow(now - FOREGROUND_MS)).copy(spent = true))
            }
            reason != WorkInfo.STOP_REASON_CANCELLED_BY_APP || appCancels.remove(id) != null -> Unit
            else -> StateFiles.write(StateFiles.stopped(ReadingService.textFile(filesDir, key)), Long.serializer(), now)
        }
    }

    /** The worker's foreground start: a window opens at the first one after 24 hours or more (design F, "Android's foreground time"). */
    fun foregroundStarted(filesDir: File, now: Long) = synchronized(this) {
        val window = StateFiles.window(filesDir)
        val old = StateFiles.read(window, ForegroundWindow.serializer())
        if (old == null || now - old.start >= DAY_MS) StateFiles.write(window, ForegroundWindow.serializer(), ForegroundWindow(now))
    }

    /** `MainActivity`'s start: KJB at the front gets Android's 6 hours back, so a spent window is cleared and the background book's held run asked for at once. */
    suspend fun activityStarted(context: Context, works: Works = Works.of(context), now: Long = System.currentTimeMillis()) {
        val window = StateFiles.window(context.filesDir)
        if (!synchronized(this) { StateFiles.read(window, ForegroundWindow.serializer())?.spent == true && window.delete() }) return
        StateFiles.read(StateFiles.readingBook(context.filesDir), String.serializer())?.let { settle(context, it, Trigger.Window, works, now) }
    }

    /** settle at a run's end once WorkManager no longer runs it ([running] false), as its own work found running is left alone; after a minute, as it is. */
    suspend fun afterRun(context: Context, key: String, end: Trigger.RunEnd, running: Flow<Boolean>, works: Works = Works.of(context), store: suspend (TextHash) -> Boolean = { shelve(context, it) }) =
        whenStopped(running, lock, RUN_END_MS) { settled(context, key, end, works, System.currentTimeMillis(), store) } ?: settle(context, key, end, works, store = store)

    /** The main process's start (never `:reading`'s): settle for the background book and every `.book`, whose complete book gets its hash. */
    suspend fun processStarted(context: Context, works: Works = Works.of(context), store: suspend (TextHash) -> Boolean = { shelve(context, it) }) {
        val books = File(context.filesDir, "shelf/text").listFiles { file -> file.name.endsWith(".book") }.orEmpty().mapNotNull { StateFiles.read(it, BookState.serializer())?.key }
        (listOfNotNull(StateFiles.read(StateFiles.readingBook(context.filesDir), String.serializer())) + books).distinct().forEach { settle(context, it, Trigger.Start, works, store = store) }
    }

    /** settle's body, holding [lock]. */
    private suspend fun settled(context: Context, key: String, trigger: Trigger, works: Works, now: Long, store: suspend (TextHash) -> Boolean) {
        val filesDir = context.filesDir
        val out = ReadingService.textFile(filesDir, key)
        val bookFile = StateFiles.book(out)
        if (trigger is Trigger.Open) StateFiles.stopped(out).delete()
        val old = StateFiles.read(bookFile, BookState.serializer())
        val book = when (trigger) {
            // A PDF that did not open has no page count: the leave records nothing.
            is Trigger.Leave -> trigger.facts.takeIf { it.pages > 0 }?.copy(refusal = old?.refusal?.takeIf { old.pdfBytes == trigger.facts.pdfBytes && old.pdfModified == trigger.facts.pdfModified }, emptyRuns = old?.emptyRuns ?: 0)
            is Trigger.Open -> old?.copy(emptyRuns = 0)
            is Trigger.RunEnd -> old?.copy(refusal = trigger.refusal, emptyRuns = if (trigger.wrote) 0 else old.emptyRuns)
            else -> old
        } ?: return
        if (book != old) StateFiles.write(bookFile, BookState.serializer(), book)
        val pdf = File(book.file)
        if (!pdf.exists()) {
            bookFile.delete()
            return
        }
        // No known page count is never complete and owes nothing until a leave brings one.
        if (book.refusal != null && pdf.length() == book.pdfBytes && pdf.lastModified() == book.pdfModified || book.pages == 0) return
        val models = OcrModels.ready(OcrModels.folder(filesDir), OcrModels.release)
        val pages = ReadingService.cached(out)
        if (pages.map { it.page }.toSet().containsAll((0 until book.pages).toList()) && pages.none { Ocr.waits(it, models) } && !StateFiles.nuqta(out).exists()) {
            // Complete only with no page waiting either, models here or not.
            if (pages.none { Ocr.waits(it, models = true) }) {
                val hash = ReadingService.textHashWithOcr(pages.associateBy { it.page }, book.pages)
                if (hash == null || store(TextHash(key, hash.first, hash.second, hash.third))) bookFile.delete()
            }
            return
        }
        if (StateFiles.stopped(out).exists()) return
        // Only a left book that owes a run becomes the background book.
        if (trigger is Trigger.Leave) StateFiles.write(StateFiles.readingBook(filesDir), String.serializer(), key)
        // An open always comes with its shown key, so it asks for nothing, also when its reader has already left.
        if (StateFiles.read(StateFiles.readingBook(filesDir), String.serializer()) != key || shown.isNotEmpty() || trigger is Trigger.Open) return
        val delay = when {
            trigger is Trigger.Leave || trigger is Trigger.ReadAlongEnd -> 0L
            book.emptyRuns < CAP_RUNS -> minOf(ReadingWorker.RETRY_MINUTES shl book.emptyRuns, CAP_MINUTES) * MINUTE_MS
            else -> StateFiles.read(StateFiles.nuqta(out), NuqtaState.serializer())?.firstStartTry?.let { it + DAY_MS - now }?.takeIf { it > 0 } ?: return
        }
        val listed = works.found()
        // A cancelled work is no longer found before its stop path has read its note, so a note goes a day after.
        appCancels.entries.removeIf { (id, at) -> now - at >= DAY_MS && listed.none { it.id == id } }
        // A noted work is going, enqueued or running: it is no book's live work, and KEEP would keep it.
        val found = listed.filter { !appCancels.containsKey(it.id) }
        val policy = when {
            // Its own work later than at once was asked by a run end, with a delay the leave does not owe.
            trigger is Trigger.Leave -> if (found.any { it.key == key && (it.running || it.starts <= now) }) return else if (listed.isEmpty()) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
            found.any { it.key != key || it.running } -> return
            // Only works noted as going are listed once this end has replaced the one that waited.
            trigger is Trigger.ReadAlongEnd -> if (found.any { it.attempts > 0 } || found.isEmpty() && listed.isNotEmpty()) ExistingWorkPolicy.REPLACE else return
            listed.isEmpty() -> ExistingWorkPolicy.KEEP
            // A work found ENQUEUED after a run was put back by a system stop (work-runtime 2.12.0's resetWorkerStatus).
            found.isEmpty() || found.any { it.attempts > 0 } || trigger is Trigger.Window -> ExistingWorkPolicy.REPLACE
            else -> return
        }
        if (policy == ExistingWorkPolicy.REPLACE) found.forEach { appCancels[it.id] = now }
        works.enqueue(
            ReadingWorker.request(
                book,
                maxOf(delay, StateFiles.read(StateFiles.window(filesDir), ForegroundWindow.serializer())?.takeIf { it.spent && trigger !is Trigger.Leave }?.let { it.start + DAY_MS - now } ?: 0L),
            ),
            policy,
        )
    }

    /** Runs that wrote no page before the book owes nothing until its next open: 15 minutes doubled five times reaches the 5-hour cap. */
    private const val CAP_RUNS = 6
    private const val CAP_MINUTES = 300L
    private const val MINUTE_MS = 60_000L
    private const val DAY_MS = 24 * 60 * MINUTE_MS
    private const val RUN_END_MS = MINUTE_MS
    private const val FOREGROUND_MS = 6 * 60 * MINUTE_MS
}
