package app.lyrify.sound

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import app.lyrify.LOG_TAG
import app.lyrify.USER_AGENT
import app.lyrify.addon.GitHubReleases
import app.lyrify.ai.Floats
import app.lyrify.ai.MixSource
import app.lyrify.ai.MoodExcerpts
import app.lyrify.ai.MoodMel
import app.lyrify.ai.Rates
import app.lyrify.ai.ResampleFrac
import app.lyrify.ai.channelMean
import app.lyrify.models.Download
import app.lyrify.models.ModelDownloader
import app.lyrify.models.ModelSpec
import app.lyrify.models.ModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption
import java.net.URI
import java.nio.FloatBuffer

// Keep this mood's sound analysis (KJB 4.2, items 136 and 137; lyrify-bench handoff/sg-research/council-mood.md): Essentia's
// Discogs-EffNet for how alike songs sound, and MSD-MusiCNN with its DEAM and emoMusic heads for valence and arousal, on
// three 15 s excerpts of each song, through ONNX Runtime on the CPU. The front end is the md0 mood test's (MoodExcerpts,
// MoodMel in ai-shared), which matches Essentia's own to a cosine of 1.00000 on the same audio. The models are not in the
// APK: KJB downloads them once, over Wi-Fi, from its GitHub release, each pinned by size and SHA-256 ([SoundModels]).
// Essentia's models are CC BY-NC-SA 4.0 (Music Technology Group, Universitat Pompeu Fabra): see NOTICE.

/** A backbone: its file, its input patch and patch hop in mel frames, and the size of its "embeddings" output. */
enum class SoundModel(val file: String, val patch: Int, val hop: Int, val dim: Int) {
    EFFNET("discogs-effnet-bsdynamic-1.onnx", 128, 62, 1280),
    MUSICNN("msd-musicnn-1.onnx", 187, 93, 200),
}

/** A head on MusiCNN's embeddings: its file; each gives valence, then arousal (the order in its .json "classes"). */
enum class SoundHead(val file: String) {
    DEAM("deam-msd-musicnn-2.onnx"),
    EMOMUSIC("emomusic-msd-musicnn-2.onnx"),
}

/**
 * The four model files KJB downloads, about 21 MB: Essentia's official ONNX files, unchanged (essentia.upf.edu/models,
 * fetched 2026-11-26; lyrify-bench handoff/md0-report.md has where each came from), attached to KJB's GitHub release.
 */
object SoundModels {
    /** Each file, its size and SHA-256. */
    private val FILES: List<Triple<String, Long, String>> = listOf(
        Triple(SoundModel.EFFNET.file, 18_027_718, "a280825b334797cf677939db8cd5762c0392aedd0ca6415dbc1cd083f045e43c"),
        Triple(SoundModel.MUSICNN.file, 3_168_334, "49668ffec47e52e94b96f45930bb46a28a1368d4bdfb5c05378fa834aca616e1"),
        Triple(SoundHead.DEAM.file, 82_032, "2cb8f33f188d73fcb651f7c065b049959166c7852f454a59c13e66fe2c092bde"),
        Triple(SoundHead.EMOMUSIC.file, 82_012, "f9e6ac891f07c30d8b8d53b93a760f9bd0c7c45686241b5a4386ce34cda66407"),
    )

    /** The files in the release folder [base] (BuildConfig.SOUND_MODELS_URL, app/build.gradle.kts). */
    fun specs(base: String): List<ModelSpec> = FILES.map { (name, bytes, sha256) -> ModelSpec(name, "${base.trimEnd('/')}/$name", sha256, bytes) }

    /** Every file of [specs] is in [folder], checked before it was moved there ([ModelStore]). */
    fun ready(folder: File, specs: List<ModelSpec>): Boolean = ModelStore(folder, specs, folder).isReady()

    /**
     * Downloads what [folder] lacks of [specs] with the verified downloader: each file resumed from its part, checked
     * against its size and SHA-256 before it is moved into place (a mismatch deletes it), from GitHub's releases only.
     */
    suspend fun download(
        folder: File,
        specs: List<ModelSpec>,
        open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
        log: (String) -> Unit = {},
    ): Download = ModelDownloader(ModelStore(folder, specs, folder), USER_AGENT, GitHubReleases, open = open, log = log).downloadAll { _, _ -> }

    /** Deletes the files and their parts: one did not load, so they are downloaded again. True when none is left. */
    fun delete(folder: File, specs: List<ModelSpec>): Boolean = ModelStore(folder, specs, folder).delete()
}

/** ONNX Runtime in KJB, for the sound analysis: as the AI add-on's (ai-addon Npu.kt `Ort`), on the CPU only. */
object Ort {
    val env: OrtEnvironment by lazy {
        OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_WARNING, "KJB").also {
            // onnxruntime-android ships 1DS telemetry. The manifest removes its initializer; this switches the native
            // events off as well. Never worth failing a run over.
            runCatching { it.setTelemetry(false) }.onFailure { e -> Log.w(LOG_TAG, "could not disable ONNX Runtime telemetry: ${e.javaClass.simpleName}") }
        }
    }

    /** CPU execution provider, [threads] intra-op threads, one inter-op thread, memory arena off (as the add-on's). */
    fun cpuSessionOptions(threads: Int): OrtSession.SessionOptions {
        val options = OrtSession.SessionOptions()
        try {
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(1)
            options.setCPUArenaAllocator(false)
        } catch (e: Exception) {
            options.close()
            throw e
        }
        return options
    }
}

/**
 * One model session at a time across KJB's processes (read-along, the AI night, the sound analysis): an OS file lock on
 * [file], which the OS lets go of when its holder's process dies. A Java [FileLock] cannot be taken twice in one
 * process, so every holder in a process goes through its one [ModelLock] ([of]): its Mutex, then the lock on the one
 * channel it keeps open, since closing any channel on the file would let go of the lock.
 */
class ModelLock(private val file: File) {
    @PublishedApi internal val mutex = Mutex()
    private var channel: FileChannel? = null

    /** [block] holding the lock, waited for ([wait]) or tried once; null, and [block] not run, when another holder has it. */
    suspend inline fun <T> holding(wait: Boolean, block: () -> T): T? {
        val lock = acquire(wait) ?: return null
        try {
            return block()
        } finally {
            lock.release()
            mutex.unlock()
        }
    }

    @PublishedApi
    internal suspend fun acquire(wait: Boolean): FileLock? {
        if (wait) mutex.lock() else if (!mutex.tryLock()) return null
        try {
            // A wait cut short closes the channel (an interrupted lock()): the next holder opens it again.
            val open = channel?.takeIf { it.isOpen } ?: withContext(Dispatchers.IO) {
                FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            }.also { channel = it }
            val lock = if (wait) runInterruptible(Dispatchers.IO) { open.lock() } else open.tryLock()
            if (lock == null) mutex.unlock()
            return lock
        } catch (e: Throwable) {
            mutex.unlock()
            throw e
        }
    }

    companion object {
        @Volatile private var process: ModelLock? = null

        /** This process's one, on `filesDir/models.lock`. */
        fun of(context: Context): ModelLock = process ?: synchronized(this) {
            process ?: ModelLock(File(context.filesDir, "models.lock")).also { process = it }
        }
    }
}

/** A backbone's session: the patches of an excerpt's mel bands in, one embedding per patch out (the md0 test's MoodEmbedder). */
class SoundEmbedder(val model: SoundModel, private val session: OrtSession) : AutoCloseable {
    private val input = session.inputNames.first()

    /** count x dim values, row-major: patch p from frame p x hop, as Essentia's lastPatchMode "discard" cuts them. */
    fun embed(mel: FloatArray, frames: Int): FloatArray {
        val count = MoodMel.patchCount(frames, model.patch, model.hop)
        if (count == 0) return FloatArray(0)
        val patchValues = model.patch * MoodMel.BANDS
        val x = FloatArray(count * patchValues)
        for (p in 0 until count) mel.copyInto(x, p * patchValues, p * model.hop * MoodMel.BANDS, (p * model.hop + model.patch) * MoodMel.BANDS)
        val shape = longArrayOf(count.toLong(), model.patch.toLong(), MoodMel.BANDS.toLong())
        return OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(x), shape).use { tensor ->
            session.run(mapOf(input to tensor), setOf(EMBEDDINGS)).use { result ->
                val values = checkNotNull((result.get(0) as OnnxTensor).floatBuffer) { "no float view of ${model.name}'s embeddings" }
                check(values.remaining() == count * model.dim) { "${model.name} gave ${values.remaining()} values for $count patches" }
                FloatArray(count * model.dim).also { values.get(it) }
            }
        }
    }

    override fun close() = session.close()

    private companion object {
        const val EMBEDDINGS = "embeddings"
    }
}

/** The heads' sessions: a few dozen kB each. */
class SoundHeads(private val sessions: Map<SoundHead, OrtSession>) : AutoCloseable {
    /**
     * DEAM's valence and arousal, then emoMusic's, each the mean over [count] patches' MusiCNN [embeddings]
     * ([count] x 200 values).
     */
    fun of(embeddings: FloatArray, count: Int): FloatArray {
        val out = FloatArray(SoundHead.entries.size * 2)
        for (head in SoundHead.entries) {
            val session = sessions.getValue(head)
            val dim = SoundModel.MUSICNN.dim.toLong()
            OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(embeddings), longArrayOf(count.toLong(), dim)).use { tensor ->
                session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                    val values = checkNotNull((result.get(0) as OnnxTensor).floatBuffer) { "no float view of ${head.name}'s output" }
                    check(values.remaining() == count * 2) { "${head.name} gave ${values.remaining()} values for $count patches" }
                    for (c in 0 until 2) out[head.ordinal * 2 + c] = ((0 until count).sumOf { values.get(it * 2 + c).toDouble() } / count).toFloat()
                }
            }
        }
        return out
    }

    override fun close() = sessions.values.forEach { it.close() }
}

/** [source] as sound.py `mono16`: MixDecoder's 44.1 kHz stereo, the mean of its channels, ResampleFrac to 16 kHz. */
fun mono16(source: MixSource): Floats {
    val stream = ResampleFrac(Rates.MIX, MoodExcerpts.SR).Stream()
    // Room for the whole song from the start, as far as the file says: no copies while it grows.
    val out = Floats((source.expectedFrames.toLong() * MoodExcerpts.SR / Rates.MIX + CHUNK).toInt())
    val left = FloatArray(CHUNK)
    val right = FloatArray(CHUNK)
    val mono = FloatArray(CHUNK)
    while (true) {
        val n = source.read(left, right, 0, CHUNK)
        if (n == 0) break
        for (i in 0 until n) mono[i] = channelMean(left[i], right[i])
        stream.push(mono, 0, n, out)
    }
    stream.finish(out)
    return out
}

private const val CHUNK = 8192

/**
 * What a song gave: [embedding], its backbone's (EffNet's, or MusiCNN's on a slow phone) mean over its excerpts, each
 * excerpt the mean of its patches; [av], DEAM's valence and arousal then emoMusic's, the same way; and how long its
 * decoding and resampling ([frontMs]), its mel bands ([melMs]) and the models ([modelMs]) took.
 */
class SongAnalysis(val embedding: FloatArray, val av: FloatArray, val frontMs: Long, val melMs: Long, val modelMs: Long)

/**
 * The models for [model] (MusiCNN and the heads always, EffNet too unless [model] is MusiCNN), each opened by [session]
 * from its file name, kept open from the first song to [close] (EffNet only until [analyse] is asked for MusiCNN). Not
 * thread safe: one song at a time.
 */
class SoundAnalyser(val model: SoundModel, session: (String) -> OrtSession) : AutoCloseable {
    private val opened = ArrayList<AutoCloseable>()
    private val musicnn: SoundEmbedder
    private var effnet: SoundEmbedder?
    private val heads: SoundHeads
    private val mel = MoodMel()

    init {
        try {
            musicnn = SoundEmbedder(SoundModel.MUSICNN, session(SoundModel.MUSICNN.file)).also { opened += it }
            effnet = if (model == SoundModel.EFFNET) SoundEmbedder(SoundModel.EFFNET, session(SoundModel.EFFNET.file)).also { opened += it } else null
            heads = SoundHeads(SoundHead.entries.associateWith { session(it.file).also { s -> opened += s } })
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    /**
     * [source] (closed here), with [backbone]'s embedding: null when it is shorter than [MoodExcerpts.MIN_SEC]. EffNet
     * only when this analyser opened it, and until it is first asked for MusiCNN: a run that moved to MusiCNN alone (a
     * phone too slow for EffNet) does not hold EffNet to its end.
     */
    fun analyse(source: MixSource, backbone: SoundModel = model): SongAnalysis? {
        if (backbone == SoundModel.MUSICNN) {
            effnet?.let {
                opened -= it
                it.close()
            }
            effnet = null
        }
        val started = System.nanoTime()
        val mono = source.use(::mono16)
        val cuts = MoodExcerpts.of(mono.size)
        if (cuts.isEmpty()) return null
        val decoded = System.nanoTime()
        val mels = cuts.map { (start, length) -> mel.compute(mono.data, start, length) to mel.frames(length) }
        val melled = System.nanoTime()
        val embedder = if (backbone == SoundModel.EFFNET) checkNotNull(effnet) { "EffNet was not opened" } else musicnn
        val embeddings = ArrayList<FloatArray>()
        val moods = ArrayList<FloatArray>()
        for ((values, frames) in mels) {
            val music = musicnn.embed(values, frames)
            val count = music.size / SoundModel.MUSICNN.dim
            moods += heads.of(music, count)
            val own = if (embedder === musicnn) music else embedder.embed(values, frames)
            embeddings += mean(List(own.size / backbone.dim) { p -> own.copyOfRange(p * backbone.dim, (p + 1) * backbone.dim) })
        }
        val done = System.nanoTime()
        return SongAnalysis(mean(embeddings), mean(moods), ms(started, decoded), ms(decoded, melled), ms(melled, done))
    }

    override fun close() = opened.forEach { runCatching { it.close() } }

    private fun ms(from: Long, to: Long): Long = (to - from) / NANOS_PER_MS

    private companion object {
        const val NANOS_PER_MS = 1_000_000L
    }
}

/** The mean of [rows], all the same size. */
private fun mean(rows: List<FloatArray>): FloatArray = FloatArray(rows.first().size) { d -> (rows.sumOf { it[d].toDouble() } / rows.size).toFloat() }
