package app.lyrify.reading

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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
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
            if (last != null && abbreviation(text.substring(last[0], last[1]))) last[1] = end else spans += intArrayOf(from, end)
            from = end
        }
        var word = 0
        return spans.mapNotNull { (_, end) ->
            val first = word
            while (word < places.size && starts[word] < end) word++
            if (word == first) null else PageWords.between(places[first], places[word - 1])
        }
    }

    private fun abbreviation(sentence: String): Boolean {
        val token = ENDS_WITH_DOT.find(sentence.trimEnd())?.groupValues?.get(1)?.lowercase() ?: return false
        return token in ABBREVIATIONS || token.length == 1 && token[0] in 'a'..'z' || INITIALS.matches(token)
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

    private const val MODELS = "readalong-models"
    private const val RETRY_MINUTES = 15L
    private val JSON = Json { ignoreUnknownKeys = true }

    /** [ModelSpec.WAV2VEC2]'s file, size and SHA-256 (one pin for both apps), on this build's release (readAlongModelsUrl). */
    val specs: List<ModelSpec> = listOf(ModelSpec.WAV2VEC2.copy(url = "${BuildConfig.READ_ALONG_MODELS_URL.trimEnd('/')}/wav2vec2-base-960h_q4.onnx"))

    private fun folder(context: Context) = File(context.applicationContext.filesDir, "readalong")

    fun modelsFolder(context: Context): File = File(folder(context), "models")

    internal fun modelFile(context: Context): File = File(modelsFolder(context), specs.single().name)

    internal fun greedyFile(context: Context): File = File(folder(context), "greedy")

    private fun jobFile(context: Context) = File(folder(context), "job")

    internal fun readJob(context: Context): ReadAlongJob? = try {
        JSON.decodeFromString(ReadAlongJob.serializer(), jobFile(context).readText())
    } catch (_: Exception) {
        null
    }

    internal fun writeJob(context: Context, job: ReadAlongJob) = replace(jobFile(context), JSON.encodeToString(ReadAlongJob.serializer(), job))

    /** A book's word times (its words' index to start and end frames), for its text layer's [hash]. */
    internal fun times(context: Context, book: String, hash: String): Map<Int, BookTiming.WordTime> = try {
        JSON.decodeFromString<Map<Int, List<Int>>>(timesFile(context, book, hash).readText()).mapValues { (_, t) -> BookTiming.WordTime(t[0], t[1]) }
    } catch (_: Exception) {
        emptyMap()
    }

    /** The job's checkpoint, then [times] added to its book's, so a kill between the two only times a slice again. */
    internal fun save(context: Context, job: ReadAlongJob, times: Map<Int, BookTiming.WordTime>) {
        writeJob(context, job)
        if (times.isEmpty()) return
        val all = times(context, job.book, job.textHash) + times
        replace(timesFile(context, job.book, job.textHash), JSON.encodeToString(all.mapValues { (_, t) -> listOf(t.start, t.end) }))
    }

    private fun timesFile(context: Context, book: String, hash: String) = File(folder(context), "times/$book-$hash.json")

    private fun replace(file: File, text: String) {
        file.parentFile?.mkdirs()
        val aside = File(file.path + ".new")
        aside.writeText(text)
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
    private const val WINDOWS = "readalong-windows"
    private const val PROGRESS_MAX = 1_000
    private const val EXTRA_BOOK = "book"
    private const val EXTRA_PLAYING = "playing"

    /** Words a second of paired audio below which the text is a scan with no text layer: a ninth of FROZEN's 4.5. */
    private const val MIN_WORDS_PER_SEC = 0.5

    /** A charging window's foreground was refused with no cap marker: the rest waits for battery settings. Cleared by the next run. */
    val held = MutableStateFlow(false)

    @Volatile private var runLog: Pair<File, AiRunLog>? = null

    /** Read-along's own run log (AiRunLog), beside its files: counts, parts and steps, never titles or paths. One per file. */
    internal fun log(context: Context, event: String) {
        val file = File(folder(context), "run.log")
        val log = runLog?.takeIf { it.first == file } ?: synchronized(this) { runLog?.takeIf { it.first == file } ?: (file to AiRunLog(file, System::currentTimeMillis)).also { runLog = it } }
        log.second.append(event)
    }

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
     * the download.
     */
    fun start(context: Context, book: ShelfId, playing: Int) {
        if (!modelFile(context).isFile) {
            download(context)
            return log(context, "read-along: waiting for the model")
        }
        val battery = ContextCompat.registerReceiver(context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        if (battery?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false) == true) return log(context, "read-along: the battery is low, waiting")
        held.value = false
        val intent = Intent(context, ReadAlongRun::class.java).putExtra(EXTRA_BOOK, book.hex).putExtra(EXTRA_PLAYING, playing)
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: IllegalStateException) {
            log(context, "read-along: the run was not allowed to start (${e.javaClass.simpleName})")
        }
    }

    /** Part [part] of library book [book] playing while KJB is visible (B3): a paired book's run starts unless that part is timed. */
    suspend fun played(context: Context, book: String, part: Int) {
        val record = ShelfGraph.view.value?.pageOf(book) ?: return
        val shelf = ShelfGraph.shelf.value ?: return
        if (paired(shelf, shelf.identity().groupOf(record)) == null) return
        val job = withContext(Dispatchers.IO) { readJob(context) }
        if (job?.book == record.hex && part in job.timed) return
        start(context, record, part)
    }

    internal fun book(intent: Intent?): Pair<ShelfId, Int>? = intent?.getStringExtra(EXTRA_BOOK)?.let { ShelfId(it) to intent.getIntExtra(EXTRA_PLAYING, 0) }

    /** The hourly charging windows ([ReadAlongWorker]), with the battery and storage not low; KEEP leaves a schedule as it is. */
    private fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<ReadAlongWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WINDOWS, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /**
     * [book]'s job from part [playing] (its group's parts on this phone, in order, and its paired e-book's whole text, read
     * through the reader's own path with read-along's client), and the words of the pages the playing part's start is
     * estimated in; null, logged, when a part or the text is not here, the text is a scan, or the read was stopped. The
     * job on file for the same parts and text goes on instead, with its located starts and checkpoints. While the text
     * is read, [anchors] has `:readalong` decode the playing part's first [BookText.LOCATE_SEC] (B1, r3).
     */
    internal suspend fun make(context: Context, book: ShelfId, playing: Int, anchors: suspend (ReadAlongJob) -> Boolean): Pair<ReadAlongJob, IntRange?>? {
        val shelf = ShelfGraph.shelf.value ?: return null
        val identity = shelf.identity()
        val members = identity.groupOf(book)
        val ebook = paired(shelf, members) ?: return null
        val paths = withContext(Dispatchers.IO) { ShelfGraph.store(context).paths() } ?: return null
        fun here(part: GroupPart): String? = part.holders.firstNotNullOfOrNull { holder -> paths[holder to part.key]?.firstOrNull { File(it).isFile } }
        // A PDF paired from the audiobook's own group shares its parts.
        fun inPdf(part: GroupPart): Boolean = part.holders.any { shelf.records[it]?.kind == PDF }
        val audio = shelf.groupParts(members).filterNot(::inPdf).sortedBy { it.index ?: Long.MAX_VALUE }
        val audioPaths = audio.map { here(it) ?: return null.also { log(context, "read-along: a part is not on this phone") } }
        val lengths = audio.map { it.length }
        val pdf = shelf.groupParts(identity.groupOf(ebook)).firstOrNull(::inPdf) ?: return null
        val pdfPath = here(pdf) ?: return null.also { log(context, "read-along: the e-book is not on this phone") }
        val hash = shelf.textHashes.firstOrNull { it.partKey == pdf.key && it.layer == PdfText.LAYER }?.hash ?: return null
        val onFile = withContext(Dispatchers.IO) { readJob(context) }
        onFile?.takeIf { it.book == book.hex && it.textHash == hash && it.paths == audioPaths && it.words.isNotEmpty() }?.let { return it.copy(playing = playing) to null }

        // The decode wrote a job of its own: the one on file before it goes back.
        suspend fun refused(why: String): Pair<ReadAlongJob, IntRange?>? {
            withContext(Dispatchers.IO) { onFile?.let { writeJob(context, it) } ?: jobFile(context).delete() }
            log(context, why)
            return null
        }
        val pages = pdf.holders.firstNotNullOfOrNull { shelf.parts[it to pdf.key]?.fields?.get("pages")?.jsonPrimitive?.intOrNull } ?: 0
        val first = BookText.firstPage(pages, lengths, playing)
        val out = File(context.filesDir, "shelf/text/${pdf.key.substringAfterLast(':')}-${PdfText.LAYER}.json.gz")
        val failed = coroutineScope {
            val decode = launch { anchors(ReadAlongJob(book.hex, hash, audioPaths, lengths, playing, emptyList(), emptyList(), step = JobStep(BookText.Step.Kind.LOCATE, playing))) }
            readText(context, File(pdfPath), out, first, pages).also { if (it != null) decode.cancel() }
        }
        if (failed != null) return refused("read-along: the text was not read ($failed); trying again later")
        val text = withContext(Dispatchers.Default) {
            val read = ReadingService.cached(out).sortedBy { it.page }
            val flat = read.flatMap { page -> page.words.indices.map { page.page to it } }.withIndex().associate { (i, place) -> place to i }
            val texts = read.flatMap { page -> page.words.map { it.text } }
            ReadAlongText.sentences(read).map { s ->
                val tokens = BookText.tokens(texts.subList(flat.getValue(s.startPage to s.startWord), flat.getValue(s.endPage to s.endWord) + 1).joinToString(" "))
                s.startPage to tokens
            }
        }
        val words = text.flatMap { it.second }
        if (words.size < MIN_WORDS_PER_SEC * lengths.sum() / 1000) return refused("read-along: no text layer")
        val before = text.takeWhile { it.first < first }.sumOf { it.second.size }
        val inWindow = text.dropWhile { it.first < first }.takeWhile { it.first < first + BookText.WINDOW_PAGES }.sumOf { it.second.size }
        schedule(context)
        return ReadAlongJob(book.hex, hash, audioPaths, lengths, playing, words, text.map { it.second.size }) to (before until before + inWindow)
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
     * One run: the model and the heap checked, then the job (made for [start], the book and its playing part, or the one
     * on file) stepped through `:readalong` until [enough] holds or it ends; [stepped] hears each step handed over and
     * each beat.
     */
    internal suspend fun run(context: Context, start: Pair<ShelfId, Int>?, enough: (ReadAlongJob) -> Boolean, stepped: () -> Unit) {
        if (!modelFile(context).isFile) {
            download(context)
            return log(context, "read-along: waiting for the model")
        }
        if (!BookText.heapFits(Runtime.getRuntime().maxMemory())) return log(context, "read-along: the heap is too small for a part")
        val manager = context.getSystemService(NotificationManager::class.java)
        var shown: ReadAlongJob? = null
        val port = ReadAlongPort(context) { frame ->
            stepped()
            manager.notify(NOTIFICATION_ID, notification(context, shown?.let { ReadAlongSteps.timedMs(it) + Math.round(frame * Ctc.FRAME_SEC * 1000) to it.lengthsMs.sum() }))
        }
        if (!port.bind()) return log(context, "read-along: its process did not start")
        try {
            val made = if (start == null) {
                withContext(Dispatchers.IO) { readJob(context) }?.takeIf { it.words.isNotEmpty() }?.let { it to null }
            } else {
                make(context, start.first, start.second) { job ->
                    stepped()
                    port.hand(job) {}
                }
            }
            val (job, window) = made ?: return
            shown = job
            val total = job.lengthsMs.sum()
            val steps = ReadAlongSteps(
                hand = { at, slice ->
                    stepped()
                    port.hand(at, slice)
                },
                greedy = { greedyFile(context).readText().split(' ').filter(String::isNotEmpty) },
                save = { at, times ->
                    shown = at
                    save(context, at, times)
                },
                log = { log(context, it) },
            )
            // The whole text is read before the first locate, so the wider read follows at once.
            val (end, at) = steps.run(job, window, enough).let { (end, at) -> if (end == ReadAlongSteps.End.WIDER) steps.run(at, null, enough) else end to at }
            log(context, "read-along: run ended, ${end.name.lowercase()}, ${ReadAlongSteps.timedMs(at) / 1000} s of ${total / 1000} s timed")
        } finally {
            port.close()
        }
    }

    /** Why a paired book's run waits, as its sheet says in the AI card's style: the model not here, battery settings, the day's cap. */
    enum class Hold { MODEL, BATTERY, LIMIT }

    /** The first reason of [Hold] that holds now; null while none does. It reads files: off the main thread. */
    fun hold(context: Context): Hold? = when {
        !modelFile(context).isFile -> Hold.MODEL
        held.value -> Hold.BATTERY
        AiLyrics.limitHolds(context, System.currentTimeMillis()) -> Hold.LIMIT
        else -> null
    }

    /** The PDF [members]'s audiobook is paired with (Q5); null when none is or read-along was stopped. */
    fun paired(shelf: Shelf, members: Collection<ShelfId>): ShelfId? = (shelf.groupField(members, EBOOK) as? JsonPrimitive)?.contentOrNull?.let(::ShelfId)

    /** The shelf's PDFs [members]'s audiobook can be paired with: those in its own group first, then one a group, by title; never a removed one. */
    internal fun pdfs(view: ShelfView, members: Collection<ShelfId>): List<ShelfId> = view.shelf.records.values
        .filter { it.kind == PDF && !view.shelf.shownRemoved(it.id) }
        .distinctBy { if (it.id in members) it.id else view.identity.groupOf(it.id).first() }
        .sortedWith(compareBy({ it.id !in members }, { it.title?.lowercase() }))
        .map { it.id }

    /**
     * Pairs [members]'s audiobook, library book [book], with [pdf] on every member (Q5), or stops read-along with null.
     * Either way the run going and the job on file for it stop. A pairing then starts the run from part [playing], which
     * fetches the model first.
     */
    suspend fun pair(context: Context, book: String, members: List<ShelfId>, pdf: ShelfId?, playing: Int) {
        if (!ShelfGraph.change(context) { shelf, clock -> shelf.edited(members, EBOOK, pdf?.let { JsonPrimitive(it.hex) } ?: JsonNull, clock) }) return
        if (withContext(Dispatchers.IO) { readJob(context) }?.book in members.map(ShelfId::hex)) {
            context.stopService(Intent(context, ReadAlongRun::class.java))
            WorkManager.getInstance(context).cancelUniqueWork(WINDOWS)
            withContext(Dispatchers.IO) { jobFile(context).delete() }
        }
        if (pdf == null) return log(context, "read-along: stopped")
        start(context, ShelfGraph.view.value?.pageOf(book) ?: members.first(), playing)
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
                Download.Done -> Result.success()
                is Download.Interrupted -> Result.retry()
                is Download.Failed -> Result.failure().also { ReadAlong.log(context, "read-along: the model download failed (${end.reason}), waiting for the model") }
            }
    }
}

/**
 * A read-along job, the one file main and `:readalong` share (`filesDir/readalong/job`), rewritten by main only, before
 * each [step] it hands over. [words] is the book's text as [BookText.tokens] gives it, [sentences] its words per sentence;
 * [starts] each located part's first word; [cursors] the checkpoint of a part being timed (frame, word from its start).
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
)

@Serializable
internal data class JobCursor(val frame: Int, val word: Int)

/** What `:readalong` does next: [part]'s first [BookText.LOCATE_SEC] decoded, or its slices over [from] until [to] (exclusive). */
@Serializable
internal data class JobStep(val kind: BookText.Step.Kind, val part: Int, val from: Int = 0, val to: Int = 0)

/**
 * `:readalong`'s side of a job on its one session ([model]): a part's first [BookText.LOCATE_SEC] decoded for its anchors
 * and kept, then reused as that part's first windows. [open] gives a part's audio, [beat] hears each 25 s of audio handed
 * on, so main's no-progress watch sees a long decode live.
 */
internal class ReadAlongEngine(private val model: (FloatArray) -> Emissions, private val open: (String) -> MixSource, private val beat: () -> Unit) {
    private val kept = HashMap<String, Emissions>()

    /** [path]'s first frames, kept for its timing; the words a greedy read of them gives. */
    fun locate(path: String): List<String> = Ctc.greedyWords(kept.getOrPut(path) { open(path).use { stream(it, 0).get(0, LOCATE_FRAMES) } })

    /**
     * [path]'s slices over [words] from [from] ([BookTiming.part]), or only its first ([firstOnly], [BookTiming.slice]
     * on the words from its start); [checkpoint] hears each slice. Its kept frames are its first; the rest come from a
     * stream sought to the window before the first frame needed where the seek is exact ([MixSource.seek]).
     */
    fun time(path: String, words: List<String>, from: BookTiming.Cursor, firstOnly: Boolean, progress: Progress, checkpoint: (BookTiming.Slice) -> Unit): Map<Int, BookTiming.WordTime> =
        open(path).use { mix ->
            val head = kept.remove(path)?.takeIf { from.frame < it.frames }
            val after = head?.frames ?: from.frame
            val window = BookTiming.startWindow(after)
            val stream = stream(mix, if (window > 0 && mix.seek(BookTiming.seekFrame(window))) window else 0)
            val frames = if (head == null) stream else BookTiming.Frames { a, b ->
                when {
                    b <= head.frames -> head.slice(a, b)
                    a >= head.frames -> stream.get(a, b)
                    else -> Emissions.concat(listOf(head.slice(a, head.frames), stream.get(head.frames, b)))
                }
            }
            if (firstOnly) {
                BookTiming.slice(frames.get(0, SLICE_FRAMES), words, BookTiming.Cursor(0, 0), final = false, progress = progress).also(checkpoint).words
            } else {
                BookTiming.part(words, frames, from, progress = progress, checkpoint = checkpoint)
            }
        }

    /** [mix] as 16 kHz mono (channelMean, then the bench's resampler) into a [BookTiming.Stream] at [startWindow]. */
    private fun stream(mix: MixSource, startWindow: Int): BookTiming.Stream {
        val left = FloatArray(CHUNK)
        val right = FloatArray(CHUNK)
        val mono = FloatArray(CHUNK)
        val toSpeech = TO_SPEECH.Stream()
        val out = Floats(Rates.SPEECH)
        var ended = false
        var handed = 0L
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
            if ((handed + n) / BEAT_SAMPLES > handed / BEAT_SAMPLES) beat()
            handed += n
            n
        }, model, startWindow)
    }

    companion object {
        private const val CHUNK = 8192
        private val LOCATE_FRAMES = (BookText.LOCATE_SEC / Ctc.FRAME_SEC).toInt()
        private val SLICE_FRAMES = (BookTiming.FROZEN.sliceSec / Ctc.FRAME_SEC).toInt()
        private val BEAT_SAMPLES = (Ctc.SONG_HOP_SEC * Rates.SPEECH).toLong()
        private val TO_SPEECH by lazy { ResampleFrac(Rates.MIX, Rates.SPEECH) }
    }
}

/**
 * Read-along's worker in `:readalong`, bound only (never a foreground service): main's foreground service ([ReadAlongRun]
 * or a charging window) binds it with [ADDON_BIND_FLAGS] for a run and sends [STEP] once the job file holds the next
 * step. One job per bind: it waits for the models' lock ([ModelLock]), opens the one wav2vec2 session, and runs each step
 * on its own thread, replying [BEAT] while it works or waits, [SLICE] for each slice, then [DONE] or [FAILED]. Unbound,
 * it stops the step and waits for it a short bound, as AiService does, then ends the process if it is still running.
 */
class ReadAlongService : Service() {
    /** True for each [STEP], false once unbound. */
    private val steps = LinkedBlockingQueue<Boolean>()
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == STEP) message.replyTo?.let {
            replyTo = it
            steps.add(true)
        }
        true
    })

    @Volatile private var replyTo: Messenger? = null
    private var job: Thread? = null

    @Volatile private var stop = false

    override fun onBind(intent: Intent): IBinder {
        if (job == null) job = thread(name = "readalong") { run() }
        return messenger.binder
    }

    override fun onUnbind(intent: Intent): Boolean {
        stop = true
        steps.add(false)
        val running = job ?: return false
        // A process no client binds is cached, then frozen: the wait runs here, bounded (AiService.shutDown).
        running.join(SHUTDOWN_WAIT_MS)
        if (running.isAlive) Process.killProcess(Process.myPid())
        return false
    }

    private fun run() {
        val beat: () -> Unit = { replyTo?.let { reply(it, BEAT) } }
        try {
            runBlocking {
                val waiting = launch {
                    while (true) {
                        delay(LOCK_BEAT_MS)
                        beat()
                    }
                }
                ModelLock.of(this@ReadAlongService).holding(wait = true) {
                    waiting.cancel()
                    val (emissions, session) = model(ReadAlong.modelFile(this@ReadAlongService))
                    session.use {
                        val engine = ReadAlongEngine({ x -> if (stop) throw CancellationException("unbound"); beat(); emissions(x) }, audio, beat)
                        while (steps.take() && !stop) step(engine, checkNotNull(replyTo))
                    }
                }
            }
        } catch (e: Exception) {
            if (!stop) Log.w(LOG_TAG, "read-along: the job failed (${e.javaClass.simpleName})")
            replyTo?.let { reply(it, FAILED) }
        }
    }

    private fun step(engine: ReadAlongEngine, to: Messenger) {
        val job = ReadAlong.readJob(this) ?: return reply(to, FAILED)
        val step = job.step ?: return reply(to, FAILED)
        val path = job.paths[step.part]
        when (step.kind) {
            BookText.Step.Kind.LOCATE -> {
                ReadAlong.greedyFile(this).writeText(engine.locate(path).joinToString(" "))
                reply(to, DONE)
            }
            else -> {
                val cursor = job.cursors[step.part]
                val words = job.words.subList(step.from, step.to)
                val first = step.kind == BookText.Step.Kind.FIRST_SLICE
                // The frame within the slice, which restarts each slice; the read-back steps again at earlier frames.
                var furthest = 0
                engine.time(path, words, BookTiming.Cursor(cursor?.frame ?: 0, cursor?.word ?: 0), first, { done, _ ->
                    if (done > furthest) furthest = done
                    reply(to, BEAT, furthest)
                }) { slice ->
                    furthest = 0
                    val times = IntArray(slice.words.size * 3).also { array ->
                        slice.words.entries.forEachIndexed { i, (word, time) ->
                            array[3 * i] = word
                            array[3 * i + 1] = time.start
                            array[3 * i + 2] = time.end
                        }
                    }
                    to.send(Message.obtain(null, SLICE, slice.next.frame, slice.next.word).apply { data = Bundle().apply { putIntArray(TIMES, times) } })
                }
                reply(to, DONE)
            }
        }
    }

    private fun reply(to: Messenger, what: Int, arg: Int = 0) {
        try {
            to.send(Message.obtain(null, what, arg, 0))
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
        const val TIMES = "times"

        /** FROZEN's 4 ORT threads, as the add-on's ENGINE_THREADS. */
        private const val THREADS = 4
        private const val LOCK_BEAT_MS = 30_000L
        private const val SHUTDOWN_WAIT_MS = 5_000L

        /** The one session on the model file (its emissions, closed after the job) and a part's audio: the JVM tests, which cannot load ORT, set their own. */
        internal var model: (File) -> Pair<(FloatArray) -> Emissions, AutoCloseable> = { file ->
            CtcModel(Ort.cpuSessionOptions(THREADS).use { Ort.env.createSession(file.path, it) }).let { it::emissions to it }
        }
        internal var audio: (String) -> MixSource = { MixDecoder(File(it), Long.MAX_VALUE) }
    }
}

/**
 * Main's side of a job (P6, B4): [BookText.steps] in order, each handed to `:readalong` by [hand] (the job written with
 * its step, then the step's slices as they come; false when it failed or stopped), each part located from its greedy
 * words ([greedy]) in its gap, the job's first located part in [window] when there is one. Each slice's times go to [save]
 * with the job holding its checkpoint, so a kill resumes there. It stops once [enough] holds.
 */
internal class ReadAlongSteps(
    private val hand: suspend (ReadAlongJob, (BookTiming.Slice) -> Unit) -> Boolean,
    private val greedy: () -> List<String>,
    private val save: (ReadAlongJob, Map<Int, BookTiming.WordTime>) -> Unit,
    private val log: (String) -> Unit,
) {
    enum class End { DONE, ENOUGH, WIDER, NO_START, STOPPED }

    /** The job's steps from [start]; [WIDER] when the first part's start is not in [window], for a read of the whole text. */
    suspend fun run(start: ReadAlongJob, window: IntRange?, enough: (ReadAlongJob) -> Boolean): Pair<End, ReadAlongJob> {
        var job = start
        for (step in BookText.steps(job.lengthsMs, job.playing, job.starts.keys, job.timed, SLICE_MS)) {
            if (enough(job)) return End.ENOUGH to job
            val k = step.part
            when (step.kind) {
                BookText.Step.Kind.LOCATE -> {
                    if (!hand(job.copy(step = JobStep(step.kind, k))) {}) return End.STOPPED to job
                    val range = if (job.starts.isEmpty() && window != null) window else BookText.gap(k, job.starts, job.words.size)
                    val at = BookText.locate(greedy(), job.words, range.first, range.last + 1)
                    if (at == null) {
                        if (job.starts.isEmpty() && window != null) return End.WIDER to job
                        log("read-along: part ${k + 1}: no start found")
                        return End.NO_START to job
                    }
                    job = job.copy(starts = job.starts + (k to at), step = null).also { save(it, emptyMap()) }
                }
                BookText.Step.Kind.FIRST_SLICE, BookText.Step.Kind.TIME -> {
                    if (step.kind == BookText.Step.Kind.FIRST_SLICE && k in job.cursors) continue
                    val from = job.starts.getValue(k)
                    val to = if (step.kind == BookText.Step.Kind.TIME) job.starts[k + 1] ?: job.words.size else job.words.size
                    var at = job.copy(step = JobStep(step.kind, k, from, to))
                    val handed = hand(at) { slice ->
                        at = at.copy(cursors = at.cursors + (k to JobCursor(slice.next.frame, slice.next.word)))
                        save(at, slice.words.mapKeys { from + it.key })
                    }
                    job = at.copy(step = null)
                    if (!handed) return End.STOPPED to job
                    if (step.kind == BookText.Step.Kind.TIME) job = job.copy(timed = job.timed + k, cursors = job.cursors - k).also { save(it, emptyMap()) }
                }
            }
        }
        return End.DONE to job
    }

    companion object {
        val SLICE_MS = (BookTiming.FROZEN.sliceSec * 1000).toLong()

        /** The audio timed so far, from the job's start: the timed parts and each checkpoint's frames. */
        fun timedMs(job: ReadAlongJob): Long =
            job.timed.sumOf { job.lengthsMs[it] } + job.cursors.values.sumOf { Math.round(it.frame * Ctc.FRAME_SEC * 1000) }
    }
}

/**
 * Main's binding of `:readalong` for one run ([ADDON_BIND_FLAGS]: it runs at the binding foreground service's priority).
 * [hand] writes the job with its step, sends [ReadAlongService.STEP] and takes the replies until the step ends; with no
 * reply for [ReadAlong.SILENT_MS] while a step is out, or the process gone, the step fails and the run stops.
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

    suspend fun hand(job: ReadAlongJob, slice: (BookTiming.Slice) -> Unit): Boolean {
        withContext(Dispatchers.IO) { ReadAlong.writeJob(context, job) }
        val to = withTimeoutOrNull(silentMs) { service.await() } ?: return false
        try {
            to.send(Message.obtain(null, ReadAlongService.STEP).apply { replyTo = this@ReadAlongPort.replyTo })
        } catch (_: RemoteException) {
            return false
        }
        while (true) {
            val reply = withTimeoutOrNull(silentMs) { replies.receiveCatching().getOrNull() } ?: return false
            when (reply.what) {
                ReadAlongService.BEAT -> beat(reply.arg1)
                ReadAlongService.SLICE -> {
                    val times = reply.data.getIntArray(ReadAlongService.TIMES) ?: IntArray(0)
                    val words = (times.indices step 3).associate { times[it] to BookTiming.WordTime(times[it + 1], times[it + 2]) }
                    withContext(Dispatchers.IO) { slice(BookTiming.Slice(words, BookTiming.Cursor(reply.arg1, reply.arg2))) }
                }
                ReadAlongService.DONE -> return true
                else -> return false
            }
        }
    }

    fun close() {
        if (bound) runCatching { context.unbindService(this) }
        bound = false
    }
}

/**
 * Read-along's user-started run (B2, section 1): started while KJB is visible, it goes to the foreground at once with
 * "Getting ready", keeps the CPU awake (re-armed at each step), raises [ReadAlong.wantsModels] so a running AI night
 * yields, and runs the job until its first [ReadAlongSteps.SLICE_MS] of audio are timed; the rest goes to the charging
 * windows ([ReadAlongWorker]). Android 15+'s timeout stops it at once and writes the shared cap marker.
 */
class ReadAlongRun : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null
    private var run: Job? = null

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(this, ReadAlong.NOTIFICATION_ID, ReadAlong.notification(this, null), ReadAlong.foregroundType())
        val lock = wake ?: (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KJB:read-along").also {
            it.setReferenceCounted(false)
            wake = it
        }
        lock.acquire(ReadAlong.WAKE_MS)
        val (book, playing) = ReadAlong.book(intent) ?: return START_NOT_STICKY.also { stopSelf() }
        if (run == null) {
            run = scope.launch {
                ReadAlong.wantsModels.value = true
                try {
                    ReadAlong.run(this@ReadAlongRun, book to playing, { ReadAlongSteps.timedMs(it) >= ReadAlongSteps.SLICE_MS }) { lock.acquire(ReadAlong.WAKE_MS) }
                } finally {
                    ReadAlong.wantsModels.value = false
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        ReadAlong.log(this, "read-along: stopped at the system's time limit")
        AiLyrics.limitReached(this, System.currentTimeMillis())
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
 * marker; in the foreground (refused: read-along's hold) for the job's next steps until it ends or the cable comes off.
 */
class ReadAlongWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        if (ReadAlong.readJob(app)?.words.isNullOrEmpty() || !AiLyrics.pluggedIn(app).first() || AiLyrics.limitHolds(app, System.currentTimeMillis())) return Result.success()
        val allowed = inForeground({ setForeground(ForegroundInfo(ReadAlong.NOTIFICATION_ID, ReadAlong.notification(app, null), ReadAlong.foregroundType())) }) { e ->
            ReadAlong.log(app, "read-along: not allowed to start in the background (${e.javaClass.simpleName})")
        }
        ReadAlong.held.value = !allowed
        if (!allowed) return Result.success()
        try {
            coroutineScope {
                val work = async { ReadAlong.run(app, null, { false }) {} }
                val unplugged = launch {
                    AiLyrics.pluggedIn(app).first { !it }
                    ReadAlong.log(app, "read-along: unplugged, stopping")
                    work.cancel()
                }
                work.join()
                unplugged.cancel()
            }
        } catch (e: CancellationException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ReadAlong.log(app, "read-along: stopped by the system (WorkManager stop reason $stopReason)")
                if (stopReason == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT) AiLyrics.limitReached(app, System.currentTimeMillis())
            }
            throw e
        }
        return Result.success()
    }
}
