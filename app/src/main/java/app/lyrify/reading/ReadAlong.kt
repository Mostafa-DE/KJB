package app.lyrify.reading

import android.app.Service
import android.content.Context
import android.content.Intent
import android.icu.text.BreakIterator
import android.icu.util.ULocale
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.lyrify.BuildConfig
import app.lyrify.LOG_TAG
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
import app.lyrify.sound.ModelLock
import app.lyrify.sound.Ort
import app.lyrify.sound.SoundModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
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

    fun start(context: Context, book: ShelfId, playing: Int) = Unit

    internal fun book(intent: Intent?): Pair<ShelfId, Int>? = null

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
    override suspend fun doWork(): Result =
        when (val end = SoundModels.download(ReadAlong.modelsFolder(applicationContext), ReadAlong.specs, log = { Log.i(LOG_TAG, "read-along model: $it") })) {
            Download.Done -> Result.success()
            is Download.Interrupted -> Result.retry()
            is Download.Failed -> Result.failure().also { Log.w(LOG_TAG, "read-along model: ${end.reason}") }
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
                    val session = Ort.cpuSessionOptions(THREADS).use { Ort.env.createSession(ReadAlong.modelFile(this@ReadAlongService).path, it) }
                    CtcModel(session).use { ctc ->
                        val engine = ReadAlongEngine({ x -> if (stop) throw CancellationException("unbound"); beat(); ctc.emissions(x) }, { MixDecoder(File(it), Long.MAX_VALUE) }, beat)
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

class ReadAlongRun : Service() {
    override fun onBind(intent: Intent): IBinder? = null
}
