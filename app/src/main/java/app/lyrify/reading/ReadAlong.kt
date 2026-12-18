package app.lyrify.reading

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.icu.text.BreakIterator
import android.icu.util.ULocale
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import android.os.Process
import android.os.RemoteException
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.lyrify.BuildConfig
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.addon.ADDON_BIND_FLAGS
import app.lyrify.ai.BookText
import app.lyrify.ai.BookTiming
import app.lyrify.ai.Ctc
import app.lyrify.ai.CtcModel
import app.lyrify.ai.Emissions
import app.lyrify.ai.Floats
import app.lyrify.ai.MixDecoder
import app.lyrify.ai.MixSource
import app.lyrify.ai.Progress
import app.lyrify.ai.Rates
import app.lyrify.ai.ResampleFrac
import app.lyrify.ai.channelMean
import app.lyrify.models.Download
import app.lyrify.models.ModelSpec
import app.lyrify.models.inForeground
import app.lyrify.overnight.AiLyrics
import app.lyrify.overnight.AiRunLog
import app.lyrify.sound.ModelLock
import app.lyrify.sound.Ort
import app.lyrify.sound.SoundModels
import app.lyrify.tags.PayloadHash
import app.lyrify.tags.fileSha256
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.math.min

/**
 * Read-along (1b): a PDF part's sentences, the bench's way (lyrify-bench R0's SentSplit.java and booktext.sentences_icu):
 * ICU's sentence breaks for en@ss=standard over the words joined by single spaces, a break after a known abbreviation,
 * a lone letter or initials undone. Each sentence is the words that start in it.
 */
object ReadAlongText {
    fun sentences(pages: List<PageText>): List<PageWords> {
        val places = pages.flatMap { page -> page.words.indices.map { page.page to it } }
        val texts = pages.flatMap { page -> page.words.map { it.text } }
        val text = texts.joinToString(" ")
        val starts = texts.runningFold(0) { at, word -> at + word.length + 1 }
        val breaks = BreakIterator.getSentenceInstance(ULocale("en@ss=standard")).apply { setText(text) }
        val spans = ArrayList<IntArray>()
        var from = 0
        for (end in generateSequence { breaks.next().takeIf { it != BreakIterator.DONE } }) {
            val last = spans.lastOrNull()
            val token = last?.let { ENDS_WITH_DOT.find(text.substring(it[0], it[1]).trimEnd())?.groupValues?.get(1)?.lowercase() }
            if (last != null && token != null && (token in ABBREVIATIONS || token.length == 1 && token[0] in 'a'..'z' || INITIALS.matches(token))) last[1] = end else spans += intArrayOf(from, end)
            from = end
        }
        var word = 0
        return spans.mapNotNull { (_, end) ->
            val first = word
            while (word < places.size && starts[word] < end) word++
            if (word == first) null else PageWords.between(places[first], places[word - 1])
        }
    }

    private val ENDS_WITH_DOT = Regex("""([A-Za-z.]+)\.$""")
    private val INITIALS = Regex("""([a-z]\.)+[a-z]""")
    private val ABBREVIATIONS = setOf(
        "mr", "mrs", "ms", "dr", "st", "mt", "jr", "sr", "prof", "rev", "capt", "col", "gen", "lt", "sgt", "hon", "vs",
        "etc", "cf", "no", "vol", "ch", "fig", "messrs", "esq", "e.g", "i.e", "viz", "p", "pp", "ed",
    )
}

/**
 * Read-along's state in the main process and its files in `filesDir/readalong`: the job main and `:readalong` share, the
 * greedy words back, each book's times by its text layer's hash, and its own wav2vec2 (P5), outside `filesDir/models`,
 * which ModelHandover hands over and deletes.
 */
object ReadAlong {
    /** Up while a user-started run waits for the models: a running AI night stops after its current step (AiRunEnd.READ_ALONG). */
    val wantsModels = MutableStateFlow(false)

    /** Off in release builds until the held-out accuracy run passes (READ_ALONG, app/build.gradle.kts); the tests set it. */
    internal var on = BuildConfig.READ_ALONG

    private const val MODELS = "readalong-models"
    private const val RETRY_MINUTES = 15L
    private val JSON = Json { ignoreUnknownKeys = true }

    /** [ModelSpec.WAV2VEC2]'s file, size and SHA-256 (one pin for both apps), on this build's release (readAlongModelsUrl). */
    val specs: List<ModelSpec> = listOf(ModelSpec.WAV2VEC2.copy(url = "${BuildConfig.READ_ALONG_MODELS_URL.trimEnd('/')}/wav2vec2-base-960h_q4.onnx"))

    private fun folder(context: Context) = File(context.applicationContext.filesDir, "readalong")

    fun modelsFolder(context: Context): File = File(folder(context), "models")

    internal fun modelFile(context: Context): File = File(modelsFolder(context), specs.single().name)

    /** The words `:readalong` heard at a part's start, one file per book, so a stop of one book never takes another's (r3 S7). */
    internal fun greedyFile(context: Context, book: String): File = File(folder(context), "greedy/$book")

    /** One job file per book (r1 B5): `readalong/jobs/<book>.json`. */
    private fun jobFile(context: Context, book: String) = File(folder(context), "jobs/$book.json")

    internal fun readJob(context: Context, book: String): ReadAlongJob? = try {
        JSON.decodeFromString(ReadAlongJob.serializer(), jobFile(context, book).readText())
    } catch (_: Exception) {
        null
    }

    internal fun writeJob(context: Context, job: ReadAlongJob) = replace(jobFile(context, job.book), JSON.encodeToString(ReadAlongJob.serializer(), job))

    /**
     * The job a charging window serves: the most recently played book's that is not finished, refused or stuck; the others
     * resume when played. A job that no longer fits the shelf goes first, with its times (r2 R9); a removed book's is only
     * skipped, its files kept for Undo until Remove's toast ends ([forget], r3 S4); none while the shelf is not read. To
     * [serve], it is taken as the run's book under the gate, none while a stop waits or once it removed the job (r3 S8).
     */
    internal fun next(context: Context, serve: Boolean = false): ReadAlongJob? {
        val shelf = ShelfGraph.shelf.value ?: ShelfGraph.store(context).load() ?: return null
        val job = File(folder(context), "jobs").listFiles().orEmpty()
            .filter { it.name.endsWith(".json") }
            .mapNotNull { readJob(context, it.name.removeSuffix(".json")) }
            .filterNot { job -> shelf.shownRemoved(ShelfId(job.book)) || stale(shelf, job).also { if (it) listOf(jobFile(context, job.book), timesFile(context, job.book, job.textHash), greedyFile(context, job.book)).forEach(File::delete) } }
            .filter { !it.ended && it.stuck == null && it.words.isNotEmpty() }
            .maxByOrNull { it.playedAt }
        if (!serve) return job
        return synchronized(gate) { job?.takeIf { claims == 0 && jobFile(context, it.book).isFile }?.also { currentBook = it.book } }
    }

    /** [job] no longer fits [shelf]: its book removed, or not paired with the PDF it was made for, or that PDF's text hash changed. */
    internal fun stale(shelf: Shelf, job: ReadAlongJob): Boolean {
        val book = ShelfId(job.book)
        val (pdf, known) = pdfOf(shelf, shelf.identity().groupOf(book)) ?: return true
        return shelf.shownRemoved(book) || pdf.key != job.pdf || known.orEmpty() != job.textHash
    }

    /** The PDF part of the e-book [members]'s audiobook is paired with, and its text layer's hash on the shelf (null until made). */
    private fun pdfOf(shelf: Shelf, members: Collection<ShelfId>): Pair<GroupPart, String?>? {
        val ebook = paired(shelf, members) ?: return null
        val pdf = shelf.groupParts(shelf.identity().groupOf(ebook)).firstOrNull { part -> part.holders.any { shelf.records[it]?.kind == PDF } } ?: return null
        return pdf to shelf.textHashes.firstOrNull { it.partKey == pdf.key && it.layer == PdfText.LAYER }?.hash
    }

    /** A book's word times (its words' index to start and end frames), for its text layer's [hash]; none when there is no file, null when it does not read. */
    internal fun times(context: Context, book: String, hash: String): Map<Int, BookTiming.WordTime>? {
        val file = timesFile(context, book, hash)
        if (!file.exists()) return emptyMap()
        return try {
            JSON.decodeFromString<Map<Int, List<Int>>>(file.readText()).mapValues { (_, t) -> BookTiming.WordTime(t[0], t[1]) }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * [times] added to the book's, then the job's checkpoint (r2 R5): a kill between the two times a slice again, over the
     * same words. False, logged and the file kept, when the times on file do not read.
     */
    internal fun save(context: Context, job: ReadAlongJob, times: Map<Int, BookTiming.WordTime>): Boolean {
        if (times.isNotEmpty()) {
            val all = times(context, job.book, job.textHash) ?: return false.also { log(context, "read-along: the times file did not read, nothing saved") }
            replace(timesFile(context, job.book, job.textHash), JSON.encodeToString((all + times).mapValues { (_, t) -> listOf(t.start, t.end) }))
        }
        writeJob(context, job)
        return true
    }

    private fun timesFile(context: Context, book: String, hash: String) = File(folder(context), "times/$book-$hash.json")

    /** [text] into [file] whole or not at all: written beside it and synced, then renamed over it. */
    internal fun replace(file: File, text: String) {
        file.parentFile?.mkdirs()
        val aside = File(file.path + ".new")
        FileOutputStream(aside).use {
            it.write(text.encodeToByteArray())
            it.fd.sync()
        }
        Files.move(aside.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** The audiobook record's stamped field naming its paired e-book (Q5), on every member of its group. */
    const val EBOOK = "ebook"

    internal const val NOTIFICATION_ID = 9

    /** The no-progress stop: `:readalong` is never silent this long while a step is out (a window is about 45 s on a slow phone). */
    internal const val SILENT_MS = 180_000L

    /** Named limit 2's worst case and the residual waits (section 6); re-armed at each step. */
    internal const val WAKE_MS = 40 * 60_000L

    private const val CHANNEL = "read_along"
    internal const val WINDOWS = "readalong-windows"
    private const val PROGRESS_MAX = 1_000
    private const val EXTRA_BOOK = "book"
    private const val EXTRA_PLAYING = "playing"

    /** Steps failed in a row after which a job is stuck until its book is played again or paired again (r2 R7). */
    private const val MAX_FAILURES = 3

    /** Words a second of paired audio below which the text is a scan with no text layer: a ninth of FROZEN's 4.5. */
    private const val MIN_WORDS_PER_SEC = 0.5

    /** A charging window's foreground was refused with no cap marker: the rest waits for battery settings. Cleared by the next run. */
    val held = MutableStateFlow(false)

    /**
     * The model, its size and SHA-256 right, failed to load in `:readalong` for every book alike: the sheet says read-along
     * can't start on this phone now, and no run loads it again until KJB comes to the front (MainActivity.onStart, r5).
     */
    val modelFailed = MutableStateFlow(false)

    /**
     * The books whose user run ended before their PDF's text was read, and why: RETRY, read again at their next play, or
     * the PDF's own refusal, which only another PDF ends. The sheet says so until their next run's make, or a stop or
     * Change PDF ([forget]). In memory only, which is accepted: the next play reads the PDF again and marks it again.
     */
    internal val unread = MutableStateFlow<Map<String, PdfText.Refusal>>(emptyMap())

    /** The book whose run waits for the model's download, started when it lands (the download-ended trigger). */
    @Volatile private var waiting: Pair<ShelfId, Int>? = null

    @Volatile private var runLog: Pair<File, AiRunLog>? = null

    /** One run at a time (r1 B6), owned here in main: [owning]'s holder; under [gate], the run going, its book, and the stops waiting. */
    private val running = Mutex()
    internal val gate = Any()

    /** The books the user run ([ReadAlongRun]) is asked for, the first being served; Stop and Remove take a book out (r4 T2). Under [gate]. */
    internal val asked = ArrayDeque<Pair<ShelfId, Int>>()

    /** The user run each queued book is served by: a play on a new run takes it over, and a run serves and ends only its own (r6). Under [gate]. */
    internal val askedBy = HashMap<ShelfId, Any>()

    /** The user run whose loop goes now: only its end lowers [wantsModels] (r6). Under [gate]. */
    internal var userRun: Any? = null
    private var current: Job? = null
    private var currentBook: String? = null
    private var claims = 0

    /**
     * [block] as the one run going: a [user]'s run stops a charging window's and waits for it to end; a window's skips
     * (false) while another runs or a stop waits. A claim and the run it stops are taken in one step (r2 R3).
     */
    internal suspend fun owning(user: Boolean, block: suspend () -> Unit): Boolean {
        if (user) {
            val going = synchronized(gate) { claims++; current }
            try {
                going?.cancelAndJoin()
                running.lock()
            } finally {
                synchronized(gate) { claims-- }
            }
        }
        return coroutineScope {
            val mine = synchronized(gate) { (user || claims == 0 && running.tryLock()).also { if (it) current = coroutineContext.job } }
            if (!mine) return@coroutineScope false
            try {
                block()
            } finally {
                synchronized(gate) {
                    current = null
                    currentBook = null
                }
                running.unlock()
            }
            true
        }
    }

    /** The run going serves [book]: a stop of that book stops it, and no other (r2 N2). */
    internal fun serving(book: String) = synchronized(gate) { currentBook = book }

    /**
     * Stops a run of [members]'s book and, once it has ended, removes their jobs, times and greedy words, so nothing
     * writes back (r1 B6, r2 R9), and their [unread] mark; the windows stop with the last job. No window starts meanwhile.
     */
    suspend fun forget(context: Context, members: Collection<ShelfId>) {
        val going = synchronized(gate) {
            claims++
            asked.removeAll { it.first in members }
            askedBy.keys.removeAll(members.toSet())
            if (waiting?.first in members) waiting = null
            current.takeIf { currentBook in members.map { it.hex } }
        }
        try {
            going?.cancelAndJoin()
            unread.update { marks -> marks - members.map { it.hex }.toSet() }
            withContext(Dispatchers.IO) {
                members.forEach { listOf(jobFile(context, it.hex), greedyFile(context, it.hex)).forEach(File::delete) }
                File(folder(context), "times").listFiles().orEmpty().filter { file -> members.any { file.name.startsWith("${it.hex}-") } }.forEach(File::delete)
                if (next(context) == null) WorkManager.getInstance(context).cancelUniqueWork(WINDOWS)
            }
        } finally {
            synchronized(gate) { claims-- }
        }
    }

    /** Read-along's own run log (AiRunLog), beside its files: counts, parts and steps, never titles or paths. One per file. */
    fun runLog(context: Context): AiRunLog {
        val file = File(folder(context), "run.log")
        return (runLog?.takeIf { it.first == file } ?: synchronized(this) { runLog?.takeIf { it.first == file } ?: (file to AiRunLog(file, System::currentTimeMillis)).also { runLog = it } }).second
    }

    internal fun log(context: Context, event: String) = runLog(context).append(event)

    internal fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

    /** The run's one notification: "Getting ready", then the job's audio timed over all of it ([progress], ms). */
    internal fun notification(context: Context, progress: Pair<Long, Long>?): Notification {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.read_along_channel), NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_kjb)
            .setContentTitle(context.getString(R.string.read_along_notification_title))
            .setContentText(context.getString(if (progress == null) R.string.read_along_notification_starting else R.string.read_along_notification_timing))
            .apply { progress?.let { (done, total) -> setProgress(PROGRESS_MAX, (done * PROGRESS_MAX / total.coerceAtLeast(1)).toInt().coerceIn(0, PROGRESS_MAX), false) } }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    /**
     * The user-started run for [book] from part [playing], while KJB is visible ([ReadAlongRun]), with the model here and
     * the battery not low; refused (from the background), it waits for the charging windows. With no model it only starts
     * the download. A removed book never raises it (r5). True once the run's start went out.
     */
    fun start(context: Context, book: ShelfId, playing: Int): Boolean {
        if (!on) return false
        if (ShelfGraph.shelf.value?.shownRemoved(book) == true) return false.also { log(context, "read-along: the book was removed") }
        if (!modelFile(context).isFile) {
            waiting = book to playing
            download(context)
            return false.also { log(context, "read-along: waiting for the model") }
        }
        if (modelFailed.value) return false.also { log(context, "read-along: the model did not load on this phone, trying again when KJB opens") }
        val battery = ContextCompat.registerReceiver(context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        if (battery?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false) == true) return false.also { log(context, "read-along: the battery is low, waiting") }
        held.value = false
        val intent = Intent(context, ReadAlongRun::class.java).putExtra(EXTRA_BOOK, book.hex).putExtra(EXTRA_PLAYING, playing)
        return try {
            ContextCompat.startForegroundService(context, intent)
            if (waiting?.first == book) waiting = null
            true
        } catch (e: IllegalStateException) {
            false.also { log(context, "read-along: the run was not allowed to start (${e.javaClass.simpleName})") }
        }
    }

    /**
     * Part [part] of library book [book] playing while KJB is visible (B3): a paired book's run starts for a part not timed
     * yet, never for a finished or refused book; the play clears a stuck mark (r2 R7).
     */
    suspend fun played(context: Context, book: String, part: Int) {
        val record = ShelfGraph.view.value?.pageOf(book) ?: return
        val shelf = ShelfGraph.shelf.value ?: return
        if (paired(shelf, shelf.identity().groupOf(record)) == null) return
        val job = withContext(Dispatchers.IO) { readJob(context, record.hex) }?.takeUnless { stale(shelf, it) }
        if (job?.ended == true) return log(context, "read-along: the book is finished or was refused")
        if (job?.stuck != null) {
            withContext(Dispatchers.IO) { writeJob(context, job.copy(stuck = null, failures = 0)) }
            schedule(context)
        }
        if (job != null && part in job.timed) return
        start(context, record, part)
    }

    internal fun book(intent: Intent?): Pair<ShelfId, Int>? = intent?.getStringExtra(EXTRA_BOOK)?.let { ShelfId(it) to intent.getIntExtra(EXTRA_PLAYING, 0) }

    /** The hourly charging windows ([ReadAlongWorker]), with the battery and storage not low; KEEP leaves a schedule as it is. */
    private fun schedule(context: Context) {
        if (!on) return
        val request = PeriodicWorkRequestBuilder<ReadAlongWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WINDOWS, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /**
     * [book]'s job from part [playing] (its group's parts on this phone, in order, and its paired e-book's whole text, read
     * through the reader's own path with read-along's client), and the words of the pages the playing part's start is
     * estimated in; null, logged, when a part or the text is not here or the read was stopped. All of this comes before
     * `:readalong` is bound (r2 R4). The job on file for the same parts and text goes on instead, with its located starts
     * and checkpoints; nothing is written over it before the text is read (r2 R9). Text with no hash (pages waiting for
     * OCR) or no text layer is refused on a job of its own, which stands until the pairing or the text hash changes.
     */
    internal suspend fun make(context: Context, book: ShelfId, playing: Int): Pair<ReadAlongJob, IntRange?>? {
        unread.update { it - book.hex }
        val shelf = ShelfGraph.shelf.value ?: return null.also { log(context, "read-along: the shelf is not read yet") }
        val members = shelf.identity().groupOf(book)
        if (shelf.shownRemoved(book)) return null.also { log(context, "read-along: the book was removed") }
        if (paired(shelf, members) == null) return null.also { log(context, "read-along: the book is not paired") }
        val paths = withContext(Dispatchers.IO) { ShelfGraph.store(context).paths() } ?: return null.also { log(context, "read-along: the files were not read") }
        fun here(part: GroupPart): String? = part.holders.firstNotNullOfOrNull { holder -> paths[holder to part.key]?.firstOrNull { File(it).isFile } }
        // A PDF paired from the audiobook's own group shares its parts.
        val audio = shelf.groupParts(members).filterNot { part -> part.holders.any { shelf.records[it]?.kind == PDF } }.sortedBy { it.index ?: Long.MAX_VALUE }
        val audioPaths = audio.map { here(it) ?: return null.also { log(context, "read-along: a part is not on this phone") } }
        val lengths = audio.map { it.length }
        val (pdf, known) = pdfOf(shelf, members) ?: return null.also { log(context, "read-along: the e-book has no PDF part") }
        val pdfPath = here(pdf) ?: return null.also { log(context, "read-along: the e-book is not on this phone") }
        val same = withContext(Dispatchers.IO) { readJob(context, book.hex) }?.takeIf { it.paths == audioPaths && it.pdf == pdf.key }
        // The job on file for the same parts and text goes on, with the part now playing first, written at once (r1 B3).
        suspend fun resumed(job: ReadAlongJob): Pair<ReadAlongJob, IntRange?>? {
            val now = if (job.ended) job else job.copy(playing = playing, playedAt = System.currentTimeMillis(), step = null, failures = 0, stuck = null)
            withContext(Dispatchers.IO) { writeJob(context, now) }
            if (job.ended) return null.also { log(context, "read-along: the book is finished or was refused") }
            schedule(context)
            return now to null
        }
        if (same != null && same.textHash == known.orEmpty() && (known != null || same.ended)) return resumed(same)
        suspend fun refused(why: String, hash: String): Pair<ReadAlongJob, IntRange?>? {
            withContext(Dispatchers.IO) { writeJob(context, ReadAlongJob(book.hex, hash, audioPaths, lengths, playing, emptyList(), emptyList(), pdf = pdf.key, ended = true)) }
            log(context, why)
            return null
        }
        val pages = pdf.holders.firstNotNullOfOrNull { shelf.parts[it to pdf.key]?.fields?.get("pages")?.jsonPrimitive?.intOrNull } ?: 0
        val first = BookText.firstPage(pages, lengths, playing)
        val out = File(context.filesDir, "shelf/text/${pdf.key.substringAfterLast(':')}-${PdfText.LAYER}.json.gz")
        val failed = readText(context, File(pdfPath), out, first, pages)
        if (failed != null) {
            unread.update { it + (book.hex to failed) }
            return null.also { log(context, if (failed == PdfText.Refusal.RETRY) "read-along: the text was not read (RETRY); trying again later" else "read-along: the PDF was refused ($failed)") }
        }
        val read = withContext(Dispatchers.IO) { ReadingService.cached(out).sortedBy { it.page } }
        // 3.2's text hash, made once the whole text is read and written to the shelf for the reader (r1 B1).
        val hash = known ?: run {
            val count = maxOf(pages, read.size)
            val (layer, sha, letters) = ReadingService.textHash(read.associateBy { it.page }, count)
                ?: return refused("read-along: page text not ready, ${count - read.count { it.source != PageSource.OCR }} pages need OCR", "")
            if (!ShelfGraph.change(context, rerun = false) { stored, _ -> stored.copy(textHashes = stored.textHashes + TextHash(pdf.key, layer, sha, letters)) }) {
                return null.also { log(context, "read-along: the text hash was not written") }
            }
            sha
        }
        if (known == null && same?.textHash == hash) return resumed(same)
        val text = withContext(Dispatchers.Default) {
            val flat = read.flatMap { page -> page.words.indices.map { page.page to it } }.withIndex().associate { (i, place) -> place to i }
            val texts = read.flatMap { page -> page.words.map { it.text } }
            ReadAlongText.sentences(read).map { s ->
                val tokens = BookText.tokens(texts.subList(flat.getValue(s.startPage to s.startWord), flat.getValue(s.endPage to s.endWord) + 1).joinToString(" "))
                s.startPage to tokens
            }
        }
        val words = text.flatMap { it.second }
        if (words.size < MIN_WORDS_PER_SEC * lengths.sum() / 1000) return refused("read-along: no text layer", hash)
        val before = text.takeWhile { it.first < first }.sumOf { it.second.size }
        val inWindow = text.dropWhile { it.first < first }.takeWhile { it.first < first + BookText.WINDOW_PAGES }.sumOf { it.second.size }
        schedule(context)
        return ReadAlongJob(book.hex, hash, audioPaths, lengths, playing, words, text.map { it.second.size }, pdf = pdf.key, playedAt = System.currentTimeMillis()) to (before until before + inWindow)
    }

    /**
     * [pdf]'s text into [out] by read-along's background client, the page [first] first: null once it is all read, else
     * why not. While a reader's client is open it sends no READ and waits ([waitForReader]) for that client to close,
     * then reads on from the pages cached, or for the reader's own read to cache all [pages].
     */
    private suspend fun readText(context: Context, pdf: File, out: File, first: Int, pages: Int): PdfText.Refusal? {
        while (true) {
            val end = withContext(Dispatchers.Main) {
                val client = ReadingClient(context.applicationContext, background = true)
                try {
                    suspendCancellableCoroutine<PdfText.Refusal?> { done ->
                        client.read(pdf, out, first, true, object : ReadingClient.Reader {
                            override fun contents(entries: List<Contents>) = Unit

                            override fun page(text: PageText) = Unit

                            override fun ended(failed: PdfText.Refusal?) {
                                if (done.isActive) done.resume(failed)
                            }
                        })
                    }
                } finally {
                    client.close()
                }
            }
            if (end != PdfText.Refusal.RETRY || ReadingClient.readers.value == 0) return end
            log(context, "read-along: the book is open in the reader, waiting")
            if (waitForReader(out, pages)) return null
        }
    }

    /**
     * Waits while a reader's client is open (B2): false once none is, true once the reader's read has swapped in a cache
     * file [out] holding every page below [pages] (a [FileObserver] on its folder), or already holds them.
     */
    internal suspend fun waitForReader(out: File, pages: Int): Boolean {
        val folder = checkNotNull(out.parentFile).apply { mkdirs() }
        val renamed = Channel<Unit>(Channel.CONFLATED).apply { trySend(Unit) }
        // CREATE as well: a rename shows as one where the folder is watched through java.nio (the JVM tests).
        val observer = object : FileObserver(folder, FileObserver.MOVED_TO or FileObserver.CREATE) {
            override fun onEvent(event: Int, path: String?) {
                if (path == out.name) renamed.trySend(Unit)
            }
        }
        observer.startWatching()
        try {
            return merge(
                ReadingClient.readers.filter { it == 0 }.map { false },
                renamed.receiveAsFlow().filter { pages > 0 && withContext(Dispatchers.IO) { ReadingService.cached(out).mapTo(HashSet()) { it.page }.containsAll((0 until pages).toList()) } }.map { true },
            ).first()
        } finally {
            observer.stopWatching()
        }
    }

    /**
     * One run: the model and the heap checked, then the job (made for [start], the book and its playing part, or [next]),
     * and only then `:readalong` bound (r2 R4), the job stepped through it until [quota] frames are decoded or it ends;
     * [stepped] hears each step handed over. A finished or refused job ends its book's runs, a job whose steps fail
     * [MAX_FAILURES] times in a row is stuck (r2 R7), and the windows stop with the last job served.
     */
    internal suspend fun run(context: Context, start: Pair<ShelfId, Int>?, quota: Int, silentMs: Long = SILENT_MS, stepped: () -> Unit) {
        if (!modelFile(context).isFile) {
            download(context)
            return log(context, "read-along: waiting for the model")
        }
        if (modelFailed.value) return log(context, "read-along: the model did not load on this phone, trying again when KJB opens")
        if (!BookText.heapFits(Runtime.getRuntime().maxMemory())) return log(context, "read-along: the heap is too small for a part")
        if (start != null) serving(start.first.hex)
        val made = if (start == null) withContext(Dispatchers.IO) { next(context, serve = true) }?.let { it to null } else make(context, start.first, start.second)
        val (job, window) = made ?: return
        val manager = context.getSystemService(NotificationManager::class.java)
        var shown = job
        var bar = -1L
        // The bar moves with each decoded window (the part's frame), never back, and is posted only when it moves.
        val port = ReadAlongPort(context, silentMs) { frame ->
            val done = shown.timed.sumOf { shown.lengthsMs[it] } + Math.round(frame * Ctc.FRAME_SEC * 1000)
            val total = shown.lengthsMs.sum().coerceAtLeast(1)
            if (done * PROGRESS_MAX / total > bar) {
                bar = done * PROGRESS_MAX / total
                manager.notify(NOTIFICATION_ID, notification(context, done to total))
            }
        }
        if (!port.bind()) return log(context, "read-along: its process did not start")
        try {
            val steps = ReadAlongSteps(
                quota,
                hand = { at, slice ->
                    stepped()
                    port.hand(at, slice)
                },
                greedy = { runCatching { greedyFile(context, job.book).readText() }.getOrNull()?.split(' ')?.filter(String::isNotEmpty) },
                save = { at, times -> save(context, at, times).also { if (it) shown = at } },
                log = { log(context, it) },
            )
            // The whole text is read before the first locate, so the wider read follows at once.
            val (end, at) = steps.run(job, window).let { (end, at) -> if (end == ReadAlongSteps.End.WIDER) steps.run(at, null) else end to at }
            log(context, "read-along: run ended, ${end.name.lowercase()}, ${ReadAlongSteps.timedMs(at) / 1000} s of ${job.lengthsMs.sum() / 1000} s timed")
            when {
                end == ReadAlongSteps.End.DONE || end == ReadAlongSteps.End.NO_START -> withContext(Dispatchers.IO) { writeJob(context, at.copy(ended = true)) }
                (end == ReadAlongSteps.End.FAILED || end == ReadAlongSteps.End.STOPPED) && at.failures >= MAX_FAILURES -> {
                    val why = if (at.paths.any { !File(it).isFile }) "audiobook file missing" else "its steps keep failing"
                    withContext(Dispatchers.IO) { writeJob(context, at.copy(stuck = why)) }
                    log(context, "read-along: stuck, $why; the windows skip it until the book is played again")
                }
                end == ReadAlongSteps.End.BUSY -> log(context, "read-along: the model is busy, trying again later")
            }
            // A model that fails every book shows as the model's status, not each book stuck (r3): a damaged file is
            // downloaded again, a sound one that still fails says this phone can't run it now (r4).
            if (end == ReadAlongSteps.End.MODEL) {
                val spec = specs.single()
                modelFailed.value = withContext(Dispatchers.IO) { modelFile(context).let { it.length() == spec.bytes && PayloadHash.fileSha256(it.toPath()) == spec.sha256 } }
                if (modelFailed.value) {
                    log(context, "read-along: the model did not load on this phone")
                } else {
                    withContext(Dispatchers.IO) { SoundModels.delete(modelsFolder(context), specs) }
                    download(context)
                    log(context, "read-along: the model file was damaged, downloading it again")
                }
            }
            withContext(Dispatchers.IO) { if (next(context) == null) WorkManager.getInstance(context).cancelUniqueWork(WINDOWS) }
        } finally {
            port.close()
        }
    }

    /**
     * Why a paired book's run waits or can't go, as its sheet says in the AI card's style: the model not here, the book
     * stuck, its PDF not read yet, a PDF KJB can't read (locked or DRM, too big, not opened), battery settings, the day's
     * cap.
     */
    enum class Hold { MODEL, UNABLE, STUCK, TEXT, LOCKED, TOO_BIG, UNREADABLE, BATTERY, LIMIT }

    /** The first reason of [Hold] that holds now for [members]'s book; null while none does. It reads files: off the main thread. */
    fun hold(context: Context, members: Collection<ShelfId>): Hold? {
        val refused = members.firstNotNullOfOrNull { unread.value[it.hex] }
        return when {
            !modelFile(context).isFile -> Hold.MODEL
            modelFailed.value -> Hold.UNABLE
            members.any { readJob(context, it.hex)?.stuck != null } -> Hold.STUCK
            refused == PdfText.Refusal.RETRY -> Hold.TEXT
            refused == PdfText.Refusal.LOCKED || refused == PdfText.Refusal.DRM -> Hold.LOCKED
            refused == PdfText.Refusal.TOO_BIG -> Hold.TOO_BIG
            refused == PdfText.Refusal.UNREADABLE -> Hold.UNREADABLE
            held.value -> Hold.BATTERY
            AiLyrics.limitHolds(context, System.currentTimeMillis()) -> Hold.LIMIT
            else -> null
        }
    }

    /** The PDF [members]'s audiobook is paired with (Q5); null when none is or read-along was stopped. */
    fun paired(shelf: Shelf, members: Collection<ShelfId>): ShelfId? = (shelf.groupField(members, EBOOK) as? JsonPrimitive)?.contentOrNull?.let(::ShelfId)

    /** The shelf's PDFs [members]'s audiobook can be paired with: those in its own group first, then one a group, by title; never a removed one. */
    internal fun pdfs(view: ShelfView, members: Collection<ShelfId>): List<ShelfId> = view.shelf.records.values
        .filter { it.kind == PDF && !view.shelf.shownRemoved(it.id) }
        .sortedWith(compareBy({ it.id !in members }, { it.title?.lowercase() }))
        .distinctBy { if (it.id in members) it.id else view.identity.groupOf(it.id).first() }
        .map { it.id }

    /**
     * Pairs [members]'s audiobook, library book [book], with [pdf] on every member (Q5), or stops read-along with null.
     * Either way the book's run stops and its files go ([forget]). A pairing then starts the run from part [playing], which
     * fetches the model first; the PDF it is already paired with only starts it.
     */
    suspend fun pair(context: Context, book: String, members: List<ShelfId>, pdf: ShelfId?, playing: Int) {
        val shelf = ShelfGraph.shelf.value
        val record = ShelfGraph.view.value?.pageOf(book) ?: members.first()
        if (pdf == null || shelf == null || paired(shelf, members) != pdf) {
            if (!ShelfGraph.change(context) { stored, clock -> stored.edited(members, EBOOK, pdf?.let { JsonPrimitive(it.hex) } ?: JsonNull, clock) }) return
            // Only this book's run stops, a user run of another book goes on (r3 S3).
            forget(context, members)
        }
        if (pdf == null) return log(context, "read-along: stopped")
        start(context, record, playing)
    }

    /**
     * The model landed: the book that waited for it starts its run while KJB is in front, as the other triggers (r4 T1);
     * otherwise, or refused, it waits for its next play.
     */
    internal fun modelReady(context: Context) {
        val (book, playing) = waiting ?: return
        val front = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance <=
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        if (front) start(context, book, playing)
    }

    /**
     * At the main process's start no Remove toast shows: a book removed during one that KJB's end cut short is forgotten
     * (r4), its job, times and greedy words alike (r5): `<book>.json`, `<book>-<hash>.json`, `<book>`.
     */
    internal suspend fun forgetRemoved(context: Context) {
        val shelf = ShelfGraph.shelf.filterNotNull().first()
        val removed = withContext(Dispatchers.IO) { listOf("jobs", "times", "greedy").flatMap { File(folder(context), it).listFiles().orEmpty().toList() } }
            .map { ShelfId(it.name.substringBefore('.').substringBefore('-')) }
            .distinct()
            .filter(shelf::shownRemoved)
        if (removed.isNotEmpty()) forget(context, removed)
    }

    /** The model's download, started at the pairing tap: once, over an unmetered network (Wi-Fi), with storage not low. */
    fun download(context: Context) {
        val request = OneTimeWorkRequestBuilder<ReadAlongModelsWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_MINUTES, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(MODELS, ExistingWorkPolicy.KEEP, request)
    }
}

/** Read-along's model download ([ReadAlong.download]), as the sound analysis's ([SoundModels.download]). */
class ReadAlongModelsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = fetch(applicationContext)

    internal companion object {
        /** The model, over [open]'s connections; a release without it (HTTP 404) fails, logged, and the runs wait for the model. */
        suspend fun fetch(context: Context, open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection }): Result =
            when (val end = SoundModels.download(ReadAlong.modelsFolder(context), ReadAlong.specs, open, log = { Log.i(LOG_TAG, "read-along model: $it") })) {
                Download.Done -> Result.success().also { ReadAlong.modelReady(context) }
                is Download.Interrupted -> Result.retry()
                is Download.Failed -> Result.failure().also { ReadAlong.log(context, "read-along: the model download failed (${end.reason}), waiting for the model") }
            }
    }
}

/**
 * A book's read-along job, the file main and `:readalong` share (`filesDir/readalong/jobs/<book>.json`), rewritten by main
 * only, before each [step] it hands over. [words] is the book's text as [BookText.tokens] gives it, [sentences] its words
 * per sentence; [starts] each located part's first word; [cursors] the checkpoint of a part being timed (frame, word from
 * its start). [pdf]: the paired PDF part it was made for. [noStart]: parts whose start was not found, skipped (r2 R8).
 * [playedAt]: when the book last started a run; [ended]: finished or refused, so no run serves it until its pairing or
 * text hash changes; [failures]: its steps failed in a row, and [stuck] why, once there were too many (r2 R7).
 */
@Serializable
internal data class ReadAlongJob(
    val book: String,
    val textHash: String,
    val paths: List<String>,
    val lengthsMs: List<Long>,
    val playing: Int,
    val words: List<String>,
    val sentences: List<Int>,
    val starts: Map<Int, Int> = emptyMap(),
    val timed: Set<Int> = emptySet(),
    val cursors: Map<Int, JobCursor> = emptyMap(),
    val step: JobStep? = null,
    val pdf: String = "",
    val noStart: Set<Int> = emptySet(),
    val playedAt: Long = 0,
    val ended: Boolean = false,
    val failures: Int = 0,
    val stuck: String? = null,
)

@Serializable
internal data class JobCursor(val frame: Int, val word: Int)

/**
 * What `:readalong` does next: [part]'s first [BookText.LOCATE_SEC] decoded, or its slices over [from] until [to]
 * (exclusive), none past frame [until] (the run's quota); the part's last slice owns every word left unless [owns] is
 * false (the next part has no start, r3 S1).
 */
@Serializable
internal data class JobStep(val kind: BookText.Step.Kind, val part: Int, val from: Int = 0, val to: Int = 0, val until: Int = Int.MAX_VALUE, val owns: Boolean = true)

/**
 * `:readalong`'s side of a job on its one session ([model]): a part's first [BookText.LOCATE_SEC] decoded for its anchors
 * and kept, then reused as that part's first windows. [open] gives a part's audio, [beat] hears the part's frame at each
 * 25 s of audio handed on, so main's no-progress watch sees a long decode live and its bar moves.
 */
internal class ReadAlongEngine(private val model: (FloatArray) -> Emissions, private val open: (String) -> MixSource, private val beat: (Int) -> Unit) {
    private val kept = HashMap<String, Emissions>()

    /** [path]'s first frames, kept for its timing; the words a greedy read of them gives. */
    fun locate(path: String): List<String> = Ctc.greedyWords(kept.getOrPut(path) { open(path).use { stream(it, 0).get(0, LOCATE_FRAMES) } })

    /**
     * [path]'s slices over [words] from [from] ([BookTiming.part]), or only its first ([firstOnly], [BookTiming.slice]
     * on the words from its start), none past frame [until], the last owning every word left unless [owns] is false;
     * [checkpoint] hears each slice, and [end] the frame the decode
     * reached and whether that was the audio's end (r2 R1). Its kept frames are its first; the rest come from a stream
     * sought to the window before the first frame needed where the seek is exact ([MixSource.seek]).
     */
    fun time(
        path: String,
        words: List<String>,
        from: BookTiming.Cursor,
        firstOnly: Boolean,
        until: Int,
        progress: Progress,
        end: (Int, Boolean) -> Unit = { _, _ -> },
        owns: Boolean = true,
        checkpoint: (BookTiming.Slice) -> Unit,
    ): Map<Int, BookTiming.WordTime> =
        open(path).use { mix ->
            val head = kept.remove(path)?.takeIf { from.frame < it.frames }
            val after = head?.frames ?: from.frame
            val window = BookTiming.startWindow(after)
            val stream = stream(mix, if (window > 0 && mix.seek(BookTiming.seekFrame(window))) window else 0)
            var reached = from.frame
            var ended = false
            // Fewer frames than asked for: the audio ended there.
            val frames = BookTiming.Frames { a, b ->
                when {
                    head == null -> stream.get(a, b)
                    b <= head.frames -> head.slice(a, b)
                    a >= head.frames -> stream.get(a, b)
                    else -> Emissions.concat(listOf(head.slice(a, head.frames), stream.get(head.frames, b)))
                }.also {
                    reached = maxOf(reached, a + it.frames)
                    if (it.frames < b - a) ended = true
                }
            }
            if (firstOnly) {
                BookTiming.slice(frames.get(0, min(SLICE_FRAMES, until)), words, BookTiming.Cursor(0, 0), final = false, progress = progress).also(checkpoint).words
            } else {
                BookTiming.part(words, frames, from, progress = progress, until = until, owns = owns, checkpoint = checkpoint)
            }.also { end(reached, ended) }
        }

    /** [mix] as 16 kHz mono (channelMean, then the bench's resampler) into a [BookTiming.Stream] at [startWindow]. */
    private fun stream(mix: MixSource, startWindow: Int): BookTiming.Stream {
        val left = FloatArray(CHUNK)
        val right = FloatArray(CHUNK)
        val mono = FloatArray(CHUNK)
        val toSpeech = TO_SPEECH.Stream()
        val out = Floats(Rates.SPEECH)
        var ended = false
        var handed = Math.rint(startWindow * Ctc.SONG_HOP_SEC * Rates.SPEECH).toLong()
        return BookTiming.Stream({ into, at, count ->
            while (out.size < count && !ended) {
                val n = mix.read(left, right, 0, CHUNK)
                if (n <= 0) {
                    ended = true
                    toSpeech.finish(out)
                } else {
                    for (i in 0 until n) mono[i] = channelMean(left[i], right[i])
                    toSpeech.push(mono, 0, n, out)
                }
            }
            val n = min(count, out.size)
            out.data.copyInto(into, at, 0, n)
            out.drop(n)
            if ((handed + n) / BEAT_SAMPLES > handed / BEAT_SAMPLES) beat(((handed + n) / SAMPLES_PER_FRAME).toInt())
            handed += n
            n
        }, model, startWindow)
    }

    companion object {
        private const val CHUNK = 8192
        private val LOCATE_FRAMES = (BookText.LOCATE_SEC / Ctc.FRAME_SEC).toInt()
        private val SLICE_FRAMES = (BookTiming.FROZEN.sliceSec / Ctc.FRAME_SEC).toInt()
        private val BEAT_SAMPLES = (Ctc.SONG_HOP_SEC * Rates.SPEECH).toLong()
        private val SAMPLES_PER_FRAME = Math.round(Ctc.FRAME_SEC * Rates.SPEECH)
        private val TO_SPEECH by lazy { ResampleFrac(Rates.MIX, Rates.SPEECH) }
    }
}

/**
 * Read-along's worker in `:readalong`, bound only (never a foreground service): main's foreground service ([ReadAlongRun]
 * or a charging window) binds it with [ADDON_BIND_FLAGS] for a run and sends [STEP] (its run and book) once the book's
 * job file holds the next step. It waits for the models' lock ([ModelLock]) up to [lockWaitMs], answering [BUSY] past it,
 * opens the one wav2vec2 session, and runs each step on its own thread, replying [BEAT] while it works or waits (to the
 * step waiting first, r2 R6), [SLICE] for each slice, then [DONE] (the frame its decode reached, 1 at the audio's end)
 * or [FAILED], each with the step's run. Unbound, it stops the step and waits for it a short bound, as AiService does,
 * then ends the process if it is still running; bound again, it starts over.
 */
class ReadAlongService : Service() {
    private val handler = Handler(Looper.getMainLooper())

    /** Each [STEP] as sent (its client, run and book); an empty message once unbound. */
    private val steps = LinkedBlockingQueue<Message>()
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == STEP && message.replyTo != null) if (refusing != 0) reply(message, refusing) else steps.add(Message.obtain(message))
        true
    })

    /** The step running, whose client hears the beats; [refusing] once the session is gone or the lock was not had, so each step after hears it at once. */
    @Volatile private var current: Message? = null
    private var refusing = 0
    private var job: Thread? = null

    @Volatile private var stop = false

    override fun onBind(intent: Intent): IBinder {
        if (job == null) {
            stop = false
            refusing = 0
            current = null
            steps.clear()
            job = thread(name = "readalong") { run() }
        }
        return messenger.binder
    }

    override fun onUnbind(intent: Intent): Boolean {
        stop = true
        steps.add(Message.obtain())
        val running = job ?: return false
        // A process no client binds is cached, then frozen: the wait runs here, bounded (AiService.shutDown).
        running.join(SHUTDOWN_WAIT_MS)
        if (running.isAlive) Process.killProcess(Process.myPid())
        job = null
        return false
    }

    private fun run() {
        val beat: (Int) -> Unit = { frame -> (current ?: steps.peek()?.takeIf { it.what == STEP })?.let { reply(it, BEAT, frame) } }
        try {
            runBlocking {
                val waiting = launch {
                    while (true) {
                        delay(lockBeatMs)
                        beat(-1)
                    }
                }
                val lock = ModelLock.of(this@ReadAlongService)
                val held = withTimeoutOrNull(lockWaitMs) { lock.acquire(wait = true) }
                waiting.cancel()
                if (held == null) {
                    Log.i(LOG_TAG, "read-along: the model is busy")
                    return@runBlocking refuse(BUSY)
                }
                try {
                    val (emissions, session) = model(ReadAlong.modelFile(this@ReadAlongService))
                    session.use {
                        val engine = ReadAlongEngine({ x -> if (stop) throw CancellationException("unbound"); beat(-1); emissions(x) }, audio, beat)
                        while (true) {
                            val sent = steps.take()
                            if (sent.what != STEP || stop) break
                            current = sent
                            try {
                                step(engine, sent)
                            } catch (e: Exception) {
                                if (stop) throw e
                                Log.w(LOG_TAG, "read-along: a step failed (${e.javaClass.simpleName})")
                                reply(sent, FAILED)
                            }
                        }
                    }
                } finally {
                    held.release()
                    lock.mutex.unlock()
                }
            }
        } catch (e: Exception) {
            // The session failed, so every book would: the model's failure, not the book's (r3).
            if (!stop) Log.w(LOG_TAG, "read-along: the model failed (${e.javaClass.simpleName})")
            refuse(MODEL)
        }
    }

    /** [what] to the step running and each one waiting, and to each step sent after. */
    private fun refuse(what: Int) {
        handler.post {
            refusing = what
            (listOfNotNull(current) + generateSequence { steps.poll() }).filter { it.what == STEP }.forEach { reply(it, what) }
        }
    }

    private fun step(engine: ReadAlongEngine, sent: Message) {
        val job = sent.data.getString(BOOK)?.let { ReadAlong.readJob(this, it) } ?: return reply(sent, FAILED)
        val step = job.step ?: return reply(sent, FAILED)
        val path = job.paths[step.part]
        when (step.kind) {
            BookText.Step.Kind.LOCATE -> {
                ReadAlong.replace(ReadAlong.greedyFile(this, job.book), engine.locate(path).joinToString(" "))
                reply(sent, DONE)
            }
            else -> {
                val cursor = job.cursors[step.part]
                val words = job.words.subList(step.from, step.to)
                val first = step.kind == BookText.Step.Kind.FIRST_SLICE
                var end = 0 to false
                engine.time(path, words, BookTiming.Cursor(cursor?.frame ?: 0, cursor?.word ?: 0), first, step.until, { _, _ -> reply(sent, BEAT, -1) }, { frame, ended -> end = frame to ended }, step.owns) { slice ->
                    val times = IntArray(slice.words.size * 3).also { array ->
                        slice.words.entries.forEachIndexed { i, (word, time) ->
                            array[3 * i] = word
                            array[3 * i + 1] = time.start
                            array[3 * i + 2] = time.end
                        }
                    }
                    reply(sent, SLICE, slice.next.frame, slice.next.word, times, slice.final)
                }
                reply(sent, DONE, end.first, if (end.second) 1 else 0)
            }
        }
    }

    /** [what] to the client that [sent] a step, with that step's run, so a reply to another step is dropped there. */
    private fun reply(sent: Message, what: Int, arg1: Int = 0, arg2: Int = 0, times: IntArray? = null, final: Boolean = false) {
        try {
            sent.replyTo.send(
                Message.obtain(null, what, arg1, arg2).apply {
                    data = Bundle().apply {
                        putInt(RUN, sent.arg1)
                        times?.let { putIntArray(TIMES, it) }
                        putBoolean(FINAL, final)
                    }
                },
            )
        } catch (_: RemoteException) {
            stop = true
        }
    }

    companion object {
        const val STEP = 1
        const val BEAT = 2
        const val SLICE = 3
        const val DONE = 4
        const val FAILED = 5
        const val BUSY = 6
        const val MODEL = 7
        const val TIMES = "times"
        const val FINAL = "final"
        const val RUN = "run"
        const val BOOK = "book"

        /** FROZEN's 4 ORT threads, as the add-on's ENGINE_THREADS. */
        private const val THREADS = 4
        private const val SHUTDOWN_WAIT_MS = 5_000L

        /** A beat while it waits for the lock, so main's no-progress watch hears it live; the wait's bound (r2 R6). The tests set their own. */
        internal var lockBeatMs = 30_000L
        internal var lockWaitMs = 10 * 60_000L

        /** The one session on the model file (its emissions, closed after the job) and a part's audio: the JVM tests, which cannot load ORT, set their own. */
        internal var model: (File) -> Pair<(FloatArray) -> Emissions, AutoCloseable> = { file ->
            CtcModel(Ort.cpuSessionOptions(THREADS).use { Ort.env.createSession(file.path, it) }).let { it::emissions to it }
        }
        internal var audio: (String) -> MixSource = { MixDecoder(File(it), Long.MAX_VALUE) }
    }
}

/**
 * Main's side of a job (P6, B4): [BookText.steps] in order, each handed to `:readalong` by [hand] (the job written with
 * its step, then the step's slices as they come; how it ended, null when it went silent or the process went), each part
 * located from its greedy words ([greedy]) in its gap, the job's first located part in [window] when there is one. Each
 * slice's times go to [save] with the job holding its checkpoint, so a kill resumes there. It stops once this run has
 * decoded [quota] frames (r1 B2, B3): each step ends there, and a user run's last takes at least [MIN_FRAMES] (r2 R2).
 */
internal class ReadAlongSteps(
    quota: Int,
    private val hand: suspend (ReadAlongJob, (BookTiming.Slice) -> Boolean) -> Handed?,
    private val greedy: () -> List<String>?,
    private val save: (ReadAlongJob, Map<Int, BookTiming.WordTime>) -> Boolean,
    private val log: (String) -> Unit,
) {
    enum class End { DONE, ENOUGH, WIDER, NO_START, STOPPED, FAILED, BUSY, MODEL }

    private var left = quota

    /** The job's steps from [start]; [WIDER] when the first part's start is not in [window], for a read of the whole text. */
    suspend fun run(start: ReadAlongJob, window: IntRange?): Pair<End, ReadAlongJob> {
        var job = start
        // A step's end other than DONE: a failed step, a silence, a dead process and a refused save count toward the job's
        // failures (r2 R7, r3); a busy model and one that fails every book do not.
        fun stopped(handed: Handed?, at: ReadAlongJob): Pair<End, ReadAlongJob> = when (handed?.what) {
            ReadAlongService.BUSY -> End.BUSY to at
            ReadAlongService.MODEL -> End.MODEL to at
            else -> (if (handed?.what == ReadAlongService.FAILED) End.FAILED else End.STOPPED) to at.copy(failures = at.failures + 1).also { save(it, emptyMap()) }
        }
        for (step in BookText.steps(job.lengthsMs, job.playing, job.starts.keys + job.noStart, job.timed + job.noStart, SLICE_MS)) {
            if (left <= 0) return End.ENOUGH to job
            val k = step.part
            when (step.kind) {
                BookText.Step.Kind.LOCATE -> {
                    val located = hand(job.copy(step = JobStep(step.kind, k))) { true }
                    if (located?.what != ReadAlongService.DONE) return stopped(located, job)
                    val heard = greedy() ?: return stopped(Handed(ReadAlongService.FAILED), job)
                    val range = if (job.starts.isEmpty() && window != null) window else BookText.gap(k, job.starts, job.words.size)
                    val at = BookText.locate(heard, job.words, range.first, range.last + 1)
                    if (at == null && job.starts.isEmpty()) {
                        if (window != null) return End.WIDER to job
                        log("read-along: part ${k + 1}: no start found")
                        return End.NO_START to job
                    }
                    if (at == null) {
                        // A later part with no start in its gap is skipped, and the book goes on (r2 R8).
                        log("read-along: part ${k + 1}: no start found, skipped")
                        job = job.copy(noStart = job.noStart + k, step = null, failures = 0).also { save(it, emptyMap()) }
                        continue
                    }
                    job = job.copy(starts = job.starts + (k to at), step = null, failures = 0).also { save(it, emptyMap()) }
                }
                BookText.Step.Kind.FIRST_SLICE, BookText.Step.Kind.TIME -> {
                    if (k !in job.starts || step.kind == BookText.Step.Kind.FIRST_SLICE && k in job.cursors) continue
                    val from = job.starts.getValue(k)
                    // A part's words end at the next located part's start, so no slice times a later part's (r3 S1).
                    val to = if (step.kind == BookText.Step.Kind.TIME) (k + 1 until job.lengthsMs.size).firstNotNullOfOrNull { job.starts[it] } ?: job.words.size else job.words.size
                    val first = job.cursors[k]?.frame ?: 0
                    val until = first + min(maxOf(left, MIN_FRAMES), Int.MAX_VALUE - first)
                    // Before a part with no start, the last slice owns only the words its audio reaches.
                    var at = job.copy(step = JobStep(step.kind, k, from, to, until, owns = k + 1 !in job.noStart))
                    var kept = true
                    var lastTimed = false
                    val handed = hand(at) { slice ->
                        // The failures' reset goes to the file with the slice (r3 S2).
                        // A part's last slice with times marks it timed in the same write, so a kill between the two never loses it (r4).
                        val last = step.kind == BookText.Step.Kind.TIME && slice.final && slice.words.isNotEmpty()
                        val next = at.copy(
                            cursors = if (last) at.cursors - k else at.cursors + (k to JobCursor(slice.next.frame, slice.next.word)),
                            timed = if (last) at.timed + k else at.timed,
                            failures = 0,
                        )
                        // A refused save ends the step there, its checkpoint at the last slice saved (r2 R5, r3).
                        kept = save(next, slice.words.mapKeys { from + it.key })
                        if (kept) {
                            at = next
                            lastTimed = slice.words.isNotEmpty()
                        }
                        kept
                    }
                    job = at.copy(step = null)
                    if (!kept) return stopped(null, job)
                    if (handed?.what != ReadAlongService.DONE) return stopped(handed, job)
                    job = job.copy(failures = 0)
                    // The quota counts the frames this step decoded (r2 R1).
                    if (left != Int.MAX_VALUE) left -= (min(handed.frame, until) - first).coerceAtLeast(0)
                    // A part is timed once its words all have times, or its audio ended on a slice that got times; never by its
                    // length on the shelf (r2 R1), nor when its last slice was past the budget (r3 S1).
                    val rest = job.cursors[k]
                    if (step.kind == BookText.Step.Kind.TIME && k !in job.timed && (handed.ended && lastTimed || rest != null && rest.word >= to - from)) {
                        job = job.copy(timed = job.timed + k, cursors = job.cursors - k).also { save(it, emptyMap()) }
                    } else if (step.kind == BookText.Step.Kind.TIME && k !in job.timed && handed.ended) {
                        log("read-along: part ${k + 1}: its last slice got no times, left untimed")
                    }
                }
            }
        }
        return End.DONE to job
    }

    companion object {
        val SLICE_MS = (BookTiming.FROZEN.sliceSec * 1000).toLong()
        private val FRAME_MS = Math.round(Ctc.FRAME_SEC * 1000)
        val SLICE_FRAMES = (SLICE_MS / FRAME_MS).toInt()

        /** A user's run: its first [SLICE_MS] of audio decoded; a charging window has no quota. */
        val USER_QUOTA = SLICE_FRAMES

        /** The least a user run's last step is given, so its first minutes always finish: a slice well past the 5 s overlap. */
        val MIN_FRAMES = (60_000 / FRAME_MS).toInt()

        /** The audio timed so far, from the job's start: the timed parts and each checkpoint's frames. */
        fun timedMs(job: ReadAlongJob): Long =
            job.timed.sumOf { job.lengthsMs[it] } + job.cursors.values.sumOf { Math.round(it.frame * Ctc.FRAME_SEC * 1000) }
    }
}

/** How a step handed to `:readalong` ended: [ReadAlongService.DONE] with the [frame] its decode reached and whether the audio [ended] there, FAILED or BUSY. */
internal data class Handed(val what: Int, val frame: Int = 0, val ended: Boolean = false)

/**
 * Main's binding of `:readalong` for one run ([ADDON_BIND_FLAGS]: it runs at the binding foreground service's priority).
 * [hand] writes the job with its step, sends [ReadAlongService.STEP] under a run of its own and takes that run's replies
 * until the step ends, dropping any other's (r1 B6); with no reply for [silentMs] while a step is out, or the
 * process gone, it gives null and the run stops. A beat keeps the step alive; [beat] hears the part's frame at each
 * decoded window, never the lock wait's (r2 R6).
 */
internal class ReadAlongPort(private val context: Context, private val silentMs: Long = ReadAlong.SILENT_MS, private val beat: (Int) -> Unit) : ServiceConnection {
    private val replies = Channel<Message>(Channel.UNLIMITED)
    private val service = CompletableDeferred<Messenger>()
    private val replyTo = Messenger(Handler(Looper.getMainLooper()) { message ->
        replies.trySend(Message.obtain(message))
        true
    })
    private var bound = false

    fun bind(): Boolean = context.bindService(Intent(context, ReadAlongService::class.java), this, ADDON_BIND_FLAGS).also { bound = it }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        service.complete(Messenger(binder))
    }

    override fun onServiceDisconnected(name: ComponentName) {
        replies.close()
    }

    override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

    override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)

    suspend fun hand(job: ReadAlongJob, slice: (BookTiming.Slice) -> Boolean): Handed? {
        withContext(Dispatchers.IO) { ReadAlong.writeJob(context, job) }
        val to = withTimeoutOrNull(silentMs) { service.await() } ?: return null
        val run = RUNS.incrementAndGet()
        try {
            to.send(
                Message.obtain(null, ReadAlongService.STEP, run, 0).apply {
                    replyTo = this@ReadAlongPort.replyTo
                    data = Bundle().apply { putString(ReadAlongService.BOOK, job.book) }
                },
            )
        } catch (_: RemoteException) {
            return null
        }
        while (true) {
            val reply = withTimeoutOrNull(silentMs) { replies.receiveCatching().getOrNull() } ?: return null
            if (reply.data.getInt(ReadAlongService.RUN) != run) continue
            when (reply.what) {
                ReadAlongService.BEAT -> if (reply.arg1 >= 0) beat(reply.arg1)
                ReadAlongService.SLICE -> {
                    val times = reply.data.getIntArray(ReadAlongService.TIMES) ?: IntArray(0)
                    val words = (times.indices step 3).associate { times[it] to BookTiming.WordTime(times[it + 1], times[it + 2]) }
                    if (!withContext(Dispatchers.IO) { slice(BookTiming.Slice(words, BookTiming.Cursor(reply.arg1, reply.arg2), reply.data.getBoolean(ReadAlongService.FINAL))) }) return null
                }
                else -> return Handed(reply.what, reply.arg1, reply.arg2 == 1)
            }
        }
    }

    fun close() {
        if (bound) runCatching { context.unbindService(this) }
        bound = false
    }

    private companion object {
        val RUNS = AtomicInteger()
    }
}

/**
 * Read-along's user-started run (B2, section 1): started while KJB is visible, it goes to the foreground at once with
 * "Getting ready", keeps the CPU awake (re-armed at each step), raises [ReadAlong.wantsModels] so a running AI night
 * yields, and runs the job until this run has decoded [ReadAlongSteps.USER_QUOTA]; the rest goes to the charging windows
 * ([ReadAlongWorker]), whose run it stops and waits for first ([ReadAlong.owning]). Another book played meanwhile is
 * served next from its latest part played, unless Stop or Remove took it out ([ReadAlong.asked]); a run that fails is
 * logged and ends. Android 15+'s timeout stops it at once and writes the shared cap
 * marker. Each end lets go of the CPU.
 */
class ReadAlongRun : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null
    private var run: Job? = null

    /** The latest start's id: the run's end stops the service for it, so a start that came meanwhile is not lost (r4). */
    private var latest = 0


    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // First, always: a service started for the foreground that stops before this crashes the app.
        // A start while this run goes keeps its progress up, never "Getting ready" over it (r6).
        ServiceCompat.startForeground(
            this,
            ReadAlong.NOTIFICATION_ID,
            getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { run != null && it.id == ReadAlong.NOTIFICATION_ID }?.notification
                ?: ReadAlong.notification(this, null),
            ReadAlong.foregroundType(),
        )
        latest = startId
        // No book, or a removed one: no CPU taken, and with no run going the service ends for this start (r5).
        val start = ReadAlong.book(intent)?.takeUnless { ShelfGraph.shelf.value?.shownRemoved(it.first) == true }
            ?: return START_NOT_STICKY.also { if (run == null) stopSelf(startId) }
        val lock = wake ?: (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KJB:read-along").also {
            it.setReferenceCounted(false)
            wake = it
        }
        lock.acquire(ReadAlong.WAKE_MS)
        // A book is queued once with its latest play's part: one being served is served again from a new part (r5), and
        // one a dying run holds is taken over as a new entry, which that run's end leaves (r6).
        synchronized(ReadAlong.gate) {
            val at = ReadAlong.asked.indexOfFirst { it.first == start.first }
            if (at < 0) ReadAlong.asked.addLast(start) else if (ReadAlong.asked[at] != start || ReadAlong.askedBy[start.first] !== this) ReadAlong.asked[at] = start
            ReadAlong.askedBy[start.first] = this
        }
        if (run == null) {
            run = scope.launch {
                synchronized(ReadAlong.gate) { ReadAlong.userRun = this@ReadAlongRun }
                ReadAlong.wantsModels.value = true
                try {
                    while (true) {
                        val serving = synchronized(ReadAlong.gate) { ReadAlong.asked.firstOrNull { ReadAlong.askedBy[it.first] === this@ReadAlongRun } } ?: break
                        try {
                            ReadAlong.owning(user = true) { ReadAlong.run(this@ReadAlongRun, serving, ReadAlongSteps.USER_QUOTA) { lock.acquire(ReadAlong.WAKE_MS) } }
                        } catch (e: CancellationException) {
                            // A stop of this book ends its run only ([ReadAlong.forget]); the service's own end ends them all.
                            ensureActive()
                        } catch (e: Exception) {
                            // A failure in the run (a full disk) ends it, logged, never the app (r3 S6).
                            ReadAlong.log(this@ReadAlongRun, "read-along: the run failed (${e.javaClass.simpleName})")
                        } finally {
                            // Taken out by itself: a stop may have taken it out already, and a later play of it queued it again.
                            synchronized(ReadAlong.gate) { ReadAlong.asked.removeAll { it === serving } }
                        }
                    }
                } finally {
                    lock.release()
                    run = null
                    // A run cut short (the system's limit, the service's end) leaves none of its books for the next, and a
                    // newer run's flag and books as they are.
                    synchronized(ReadAlong.gate) {
                        ReadAlong.asked.removeAll { ReadAlong.askedBy[it.first] === this@ReadAlongRun }
                        ReadAlong.askedBy.values.removeAll { it === this@ReadAlongRun }
                        if (ReadAlong.userRun === this@ReadAlongRun) {
                            ReadAlong.userRun = null
                            ReadAlong.wantsModels.value = false
                        }
                    }
                    // A background reading that waited for this run at its start goes now, not after its backoff.
                    Lyrify.background.launch { StateFiles.read(StateFiles.readingBook(filesDir), String.serializer())?.let { ReadingWork.settle(applicationContext, it, Trigger.ReadAlongEnd) } }
                    stopSelf(latest)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        ReadAlong.log(this, "read-along: stopped at the system's time limit")
        AiLyrics.limitReached(this, System.currentTimeMillis())
        run?.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        ReadAlong.wantsModels.value = false
        wake?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }
}

/**
 * Read-along's charging windows: hourly, with the battery and storage not low, only while plugged in and with no cap
 * marker; in the foreground (refused: read-along's hold) for [ReadAlong.next]'s steps until it ends or the cable comes
 * off. With no such job they end at once and stop (r1 B4); while a run goes they skip (B6).
 */
class ReadAlongWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        if (ReadAlong.next(app) == null) {
            WorkManager.getInstance(app).cancelUniqueWork(ReadAlong.WINDOWS)
            return Result.success()
        }
        if (!AiLyrics.pluggedIn(app).first() || AiLyrics.limitHolds(app, System.currentTimeMillis())) return Result.success()
        if (ReadAlong.modelFailed.value) return Result.success().also { ReadAlong.log(app, "read-along: the model did not load on this phone, trying again when KJB opens") }
        val ran = try {
            ReadAlong.owning(user = false) {
                val allowed = inForeground({ setForeground(ForegroundInfo(ReadAlong.NOTIFICATION_ID, ReadAlong.notification(app, null), ReadAlong.foregroundType())) }) { e ->
                    ReadAlong.log(app, "read-along: not allowed to start in the background (${e.javaClass.simpleName})")
                }
                ReadAlong.held.value = !allowed
                if (allowed) window(app)
            }
        } catch (e: CancellationException) {
            if (isStopped) throw e
            ReadAlong.log(app, if (ReadAlong.wantsModels.value) "read-along: a run started on the phone takes over" else "read-along: the book was stopped, this window ends")
            true
        }
        if (!ran) ReadAlong.log(app, "read-along: a run is going, this window skips")
        return Result.success()
    }

    private suspend fun window(app: Context) {
        try {
            coroutineScope {
                val work = async { ReadAlong.run(app, null, Int.MAX_VALUE) {} }
                val unplugged = launch {
                    AiLyrics.pluggedIn(app).first { !it }
                    ReadAlong.log(app, "read-along: unplugged, stopping")
                    work.cancel()
                }
                work.join()
                unplugged.cancel()
            }
        } catch (e: CancellationException) {
            if (isStopped && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) when (stopReason) {
                WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> {
                    ReadAlong.log(app, "read-along: stopped at the system's time limit")
                    AiLyrics.limitReached(app, System.currentTimeMillis())
                }
                // The job quota (Android 16, plugged in but not charging): resumed at the next window, no hold, no cap marker.
                WorkInfo.STOP_REASON_QUOTA -> ReadAlong.log(app, "read-along: stopped by the job quota, ${AiLyrics.battery(app)}")
                // Read-along's own cancel of the windows once none is left to serve (r2 N3).
                WorkInfo.STOP_REASON_CANCELLED_BY_APP -> Unit
                else -> ReadAlong.log(app, "read-along: stopped by the system (WorkManager stop reason $stopReason)")
            }
            throw e
        }
    }
}
