package app.lyrify.sound

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.lyrify.BuildConfig
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.ai.MixDecoder
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.models.Download
import app.lyrify.models.ModelSpec
import app.lyrify.suggestions.music
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

// The sound analysis's runs (KJB 4.2 sa1, item 137): each song of the library once, then new songs as they come, only
// while the phone is plugged in and idle, a few minutes at a time through WorkManager, going on from where the last run
// stopped. It times itself on its first songs and keeps to MusiCNN alone on a phone too slow for EffNet. Its log lines
// hold counts and times, never a song.

/** Why a run ended: every song done, the phone unplugged, its time up, or songs failing one after another. */
enum class SoundEnd { DONE, UNPLUGGED, TIME, FAILING }

/** A run's [end], the analysis after it ([data], saved), and how many songs it [analysed]. */
class SoundRun(val end: SoundEnd, val data: SoundData, val analysed: Int)

/**
 * One run over the library's [songs]: those the analysis does not have yet, or whose file changed, in a fixed order
 * (by the path's hash: a spread over the library, so the basis fitted from the first songs fits the rest), each through
 * [analyse] with the backbone of the moment. It looks at [pluggedIn] before each song and stops once the phone is
 * unplugged, or after [budgetMs] by [clock], or after [FAIL_STREAK] songs failing in a row; [save] gets the analysis
 * every [SAVE_EVERY] songs and at the end, also when the run is cancelled. [log] hears counts and times only.
 *
 * Its first [SPEED_SONGS] songs with EffNet are timed: over [SLOW_MS] each (the median), the phone is too slow for it,
 * and the analysis starts again with MusiCNN alone (item 137: about 3 s a song on the CPU). Once [FIT_SONGS] songs are in
 * (or all of a smaller library, of [MIN_FIT_SONGS] or more), the basis is fitted from them and every song is kept in its
 * 64 dimensions from then on.
 */
@Suppress("LongParameterList")
class SoundRunner(
    private val songs: List<Song>,
    private val analyse: suspend (Song, SoundModel) -> SongAnalysis?,
    private val save: (SoundData) -> Boolean,
    private val pluggedIn: () -> Boolean,
    private val clock: () -> Long,
    private val budgetMs: Long,
    private val log: (String) -> Unit,
) {
    suspend fun run(start: SoundData): SoundRun {
        var data = start
        var end: SoundEnd? = null
        var analysed = 0
        val began = clock()
        val timed = ArrayList<Pair<Long, SongAnalysis>>()
        try {
            var pending = pending(data)
            var at = 0
            var unsaved = 0
            var failing = 0
            while (end == null) {
                end = when {
                    at >= pending.size -> SoundEnd.DONE
                    failing >= FAIL_STREAK -> SoundEnd.FAILING
                    !pluggedIn() -> SoundEnd.UNPLUGGED
                    clock() - began >= budgetMs -> SoundEnd.TIME
                    else -> null
                }
                if (end != null) break
                val song = pending[at++]
                val model = data.model
                val from = clock()
                // A song too short or too long gave no sound but was read: only a throw counts as failing.
                val result = try {
                    analyse(song, model).also { failing = 0 }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Sound: a song could not be analysed (${e.javaClass.simpleName})")
                    failing++
                    null
                } catch (e: OutOfMemoryError) {
                    // The song is held whole at 16 kHz: one too big for this phone is left, not tried at every run.
                    log("Sound: a song could not be analysed (${e.javaClass.simpleName})")
                    failing++
                    null
                }
                val ms = clock() - from
                if (result != null) timed += ms to result
                data = data.copy(songs = data.songs + (song.path to sound(song, result, data.basis)))
                analysed++
                unsaved++
                if (result != null && !data.speedChecked) {
                    data = timedSong(data, ms)
                    if (data.model != model) {
                        pending = pending(data)
                        at = 0
                    }
                }
                if (data.basis == null) data = fitted(data, last = at >= pending.size)
                if (unsaved >= SAVE_EVERY) {
                    save(data)
                    unsaved = 0
                }
            }
        } finally {
            withContext(NonCancellable) {
                save(data)
                summary(timed, analysed, clock() - began, data, end)
            }
        }
        return SoundRun(checkNotNull(end), data, analysed)
    }

    /** The songs [data] lacks, or has from a file since changed, in the run's order. */
    private fun pending(data: SoundData): List<Song> =
        songs.filter { data.songs[it.path]?.isOf(it) != true }.sortedWith(compareBy<Song>({ it.path.hashCode() }, { it.path }))

    /** [song]'s entry: its sound in 64 dimensions on [basis], or whole until there is one; none from no [result]. */
    private fun sound(song: Song, result: SongAnalysis?, basis: Pca?): SongSound = when {
        result == null -> SongSound(song.modifiedAt, song.sizeBytes)
        basis == null -> SongSound(song.modifiedAt, song.sizeBytes, raw = result.embedding, av = result.av)
        else -> Int8.of(basis.project(result.embedding)).let { SongSound(song.modifiedAt, song.sizeBytes, it.code, it.scale, av = result.av) }
    }

    /** [data] with one more song's time; after [SPEED_SONGS], settled: EffNet kept, or MusiCNN from a fresh start. */
    private fun timedSong(data: SoundData, ms: Long): SoundData {
        val times = data.speedMs + ms
        if (times.size < SPEED_SONGS) return data.copy(speedMs = times)
        val median = times.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
        if (data.model != SoundModel.EFFNET || median <= SLOW_MS) return data.copy(speedMs = times, speedChecked = true)
        log("Sound: the first ${times.size} songs took a median ${seconds(median)} s each with EffNet, over ${seconds(SLOW_MS)} s: MusiCNN only from now on")
        return SoundData(model = SoundModel.MUSICNN, speedMs = times, speedChecked = true)
    }

    /** [data] with its basis fitted, once [FIT_SONGS] songs are in, or at the [last] song with [MIN_FIT_SONGS] or more. */
    private fun fitted(data: SoundData, last: Boolean): SoundData {
        val raw = data.songs.filterValues { it.raw != null }
        if (raw.size < FIT_SONGS && !(last && raw.size >= MIN_FIT_SONGS)) return data
        val basis = Pca.fit(raw.values.map { checkNotNull(it.raw) })
        log("Sound: the basis was fitted from ${raw.size} songs")
        return data.copy(
            basis = basis,
            songs = data.songs.mapValues { (_, song) ->
                song.raw?.let { Int8.of(basis.project(it)).let { code -> SongSound(song.modifiedAt, song.bytes, code.code, code.scale, av = song.av) } } ?: song
            },
        )
    }

    /** The run in one line: songs, minutes, the median time a song and its parts, the backbone, how far, and why it ended. */
    private fun summary(timed: List<Pair<Long, SongAnalysis>>, analysed: Int, ms: Long, data: SoundData, end: SoundEnd?) {
        fun median(of: (Pair<Long, SongAnalysis>) -> Long): Long = timed.map(of).sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        val times = if (timed.isEmpty()) {
            "no song timed"
        } else {
            "${seconds(median { it.first })} s a song (median: decoding ${median { it.second.frontMs }} ms, " +
                "mel ${median { it.second.melMs }} ms, models ${median { it.second.modelMs }} ms)"
        }
        val done = soundDone(data, songs)
        log(
            "Sound: run ended (${end?.name?.lowercase(Locale.ROOT) ?: "stopped by the system"}): $analysed songs in ${ms / MS_PER_MINUTE} min, $times, " +
                "${data.model.name.lowercase(Locale.ROOT)}; $done of ${songs.size} songs done",
        )
    }

    private fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.1f", ms / MS_PER_SECOND)

    companion object {
        /** Songs timed with EffNet before it is kept or left. */
        const val SPEED_SONGS: Int = 8

        /** A median slower than this a song with EffNet keeps the phone to MusiCNN (item 137: about 3 s). */
        const val SLOW_MS: Long = 3_000

        /** Songs the basis is fitted from: a spread of the library. */
        const val FIT_SONGS: Int = 256

        /** A library smaller than this gets no basis (and no sound matching) until it grows. */
        const val MIN_FIT_SONGS: Int = 32

        /** Songs between two saves. */
        const val SAVE_EVERY: Int = 20

        /** Songs failing in a row that stop a run: something is wrong beyond one file. */
        const val FAIL_STREAK: Int = 5

        private const val MS_PER_SECOND = 1000.0
        private const val MS_PER_MINUTE = 60_000L
    }
}

/** How many of [songs] the analysis has done (with a sound or without one), each from its file as it is now. */
fun soundDone(data: SoundData, songs: List<Song>): Int = songs.count { data.songs[it.path]?.isOf(it) == true }

/**
 * A run of the sound analysis, from WorkManager: with the analysis not paused, the models in place (else their download
 * is started), the phone plugged in (any source, charging or not: WorkManager's charging state lags the cable by many
 * minutes, see AiLyrics.schedule) and idle (its constraint), and access to the music; at most [RUN_MS], as WorkManager
 * gives a run 10 minutes, after which it asks for the next run at once ([SoundAnalysis.more]). Unplugged or stopped, it
 * finishes the song it is on and keeps what it did.
 */
class SoundWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        if (Lyrify.settings(app).settings.first().suggestions.soundPaused) return Result.success()
        val folder = SoundAnalysis.modelsFolder(app)
        if (!withContext(Dispatchers.IO) { SoundModels.ready(folder, SoundAnalysis.specs) }) {
            SoundAnalysis.download(app)
            return Result.success()
        }
        if (!SoundAnalysis.pluggedIn(app) || !Environment.isExternalStorageManager()) return Result.success()
        val state = withTimeoutOrNull(LIBRARY_WAIT_MS) { LibraryGraph.repository(app).state.first { it !is LibraryState.Loading } }
        val library = (state as? LibraryState.Ready)?.library ?: return Result.success()
        val songs = library.songs.filter { music(library, it) }
        // One run at a time: the hourly one and a run asked for at once can meet.
        if (!SoundAnalysis.running.tryLock()) return Result.success()
        val run = try {
            // The models' lock across KJB's processes, tried once: read-along or the AI night holding it ends this run.
            ModelLock.of(app).holding(wait = false) {
                val store = SoundAnalysis.store(app)
                val data = withContext(Dispatchers.IO) { store.read() }
                val analyser = try {
                    SoundAnalyser(data.model) { file -> Ort.cpuSessionOptions(THREADS).use { Ort.env.createSession(File(folder, file).path, it) } }
                } catch (e: Exception) {
                    // A file that matched its SHA-256 and still does not load: downloaded again, then tried again.
                    Log.w(LOG_TAG, "Sound: a model did not load (${e.javaClass.simpleName}); downloading the models again")
                    SoundModels.delete(folder, SoundAnalysis.specs)
                    SoundAnalysis.download(app)
                    return Result.success()
                }
                analyser.use {
                    SoundRunner(
                        songs = songs,
                        analyse = { song, model ->
                            currentCoroutineContext().ensureActive()
                            if (song.durationMs > MAX_SONG_MS) null else analyser.analyse(MixDecoder(File(song.path), MAX_SONG_MS / MS_PER_SECOND), model)
                        },
                        save = store::write,
                        pluggedIn = { SoundAnalysis.pluggedIn(app) },
                        clock = SystemClock::elapsedRealtime,
                        budgetMs = RUN_MS,
                        log = { Log.i(LOG_TAG, it) },
                    ).run(data)
                }
            } ?: return Result.success()
        } finally {
            SoundAnalysis.running.unlock()
        }
        // Asked for once this run has let go: a next run started at once would find it still running, and end there.
        if (run.end == SoundEnd.TIME) SoundAnalysis.more(app)
        return Result.success()
    }

    private companion object {
        /** CPU threads for the models: the phone is idle and plugged in, as the md0 bench ran them. */
        const val THREADS = 4

        /** A run's own limit, under WorkManager's 10 minutes. */
        const val RUN_MS: Long = 9 * 60_000

        /** Songs longer than this are left out: mixes and live sets, and memory (a song is held whole at 16 kHz). */
        const val MAX_SONG_MS: Long = 15 * 60_000

        const val MS_PER_SECOND = 1000L

        const val LIBRARY_WAIT_MS: Long = 60_000
    }
}

/** The models' download, on Wi-Fi only; WorkManager tries again after a network that got nowhere. */
class SoundModelsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        if (Lyrify.settings(app).settings.first().suggestions.soundPaused) return Result.success()
        return when (val end = SoundModels.download(SoundAnalysis.modelsFolder(app), SoundAnalysis.specs, log = { Log.i(LOG_TAG, "Sound models: $it") })) {
            Download.Done -> Result.success()
            is Download.Interrupted -> Result.retry()
            is Download.Failed -> Result.failure().also { Log.w(LOG_TAG, "Sound models: ${end.reason}") }
        }
    }
}

/**
 * The sound analysis, process-wide: its schedule follows Settings > Suggestions > Pause sound analysis ([follow]), its
 * models and its file in app-private storage, and what it has for Keep this mood ([points]) and the settings ([progress]).
 */
object SoundAnalysis {
    private const val RUN = "sound-analysis"
    private const val MORE = "sound-analysis-more"
    private const val MODELS = "sound-models"
    private const val RUN_EVERY_HOURS = 1L
    private const val RETRY_MINUTES = 15L

    /** The four files on this build's release (app/build.gradle.kts, soundModelsUrl). */
    val specs: List<ModelSpec> = SoundModels.specs(BuildConfig.SOUND_MODELS_URL)

    /** Held by a run. */
    internal val running = Mutex()

    @Volatile
    private var points: Pair<Long, Map<String, SoundPoint>>? = null

    fun modelsFolder(context: Context): File = File(context.applicationContext.filesDir, "sound/models")

    fun store(context: Context): SoundStore = SoundStore(File(context.applicationContext.filesDir, "sound/sound.bin")) { Log.w(LOG_TAG, it) }

    /** The models' download: once, over an unmetered network (Wi-Fi), with storage not low. */
    fun modelsRequest(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<SoundModelsWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresStorageNotLow(true).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_MINUTES, TimeUnit.MINUTES)
        .build()

    /**
     * The analysis, looked at every hour while the phone is idle (Android's idle: screen off and unused for a while) with
     * the battery and storage not low; the worker checks the cable itself. An idle job takes no backoff.
     */
    fun runRequest(): PeriodicWorkRequest = PeriodicWorkRequestBuilder<SoundWorker>(RUN_EVERY_HOURS, TimeUnit.HOURS).setConstraints(runConstraints()).build()

    private fun runConstraints(): Constraints =
        Constraints.Builder().setRequiresDeviceIdle(true).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()

    /**
     * Follows Pause sound analysis for the life of the process, from KJB's start, as similar artists follow their switch:
     * not paused, the hourly run is scheduled (KEEP: a schedule there stays as it is) and the models' download started if
     * they are not all in place; paused, both are cancelled, a run going on included, which keeps what it did.
     */
    fun follow(context: Context, scope: CoroutineScope) {
        val app = context.applicationContext
        scope.launch {
            Lyrify.settings(app).settings.map { it.suggestions.soundPaused }.distinctUntilChanged().collect { paused ->
                val work = WorkManager.getInstance(app)
                if (paused) {
                    listOf(RUN, MORE, MODELS).forEach(work::cancelUniqueWork)
                } else {
                    work.enqueueUniquePeriodicWork(RUN, ExistingPeriodicWorkPolicy.KEEP, runRequest())
                    if (!withContext(Dispatchers.IO) { SoundModels.ready(modelsFolder(app), specs) }) download(app)
                }
            }
        }
    }

    /** Starts the models' download unless one is under way or waiting. */
    fun download(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(MODELS, ExistingWorkPolicy.KEEP, modelsRequest())
    }

    /** A run whose time was up asks for the next one at once, under the same constraints, after itself. */
    internal fun more(context: Context) {
        val next = OneTimeWorkRequestBuilder<SoundWorker>().setConstraints(runConstraints()).build()
        WorkManager.getInstance(context).enqueueUniqueWork(MORE, ExistingWorkPolicy.APPEND_OR_REPLACE, next)
    }

    /** Whether the phone is plugged in now (any `EXTRA_PLUGGED` source), from the battery's sticky broadcast. */
    fun pluggedIn(context: Context): Boolean {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val battery = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(null, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(null, filter)
        }
        return (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }

    /**
     * Keep this mood's sound for each song analysed ([soundPoints]), read again only when the file changed; none before
     * the basis is fitted.
     */
    suspend fun points(context: Context): Map<String, SoundPoint> = withContext(Dispatchers.IO) {
        val file = File(context.applicationContext.filesDir, "sound/sound.bin")
        val stamp = file.lastModified()
        points?.takeIf { it.first == stamp }?.second ?: soundPoints(store(context).read()).also { points = stamp to it }
    }

    /** Settings' line: the library's songs analysed and all of them; null while the library cannot be read. */
    suspend fun progress(context: Context): Pair<Int, Int>? {
        val state = LibraryGraph.repository(context).state.first { it !is LibraryState.Loading }
        val library = (state as? LibraryState.Ready)?.library ?: return null
        val songs = library.songs.filter { music(library, it) }
        return withContext(Dispatchers.IO) { soundDone(store(context).read(), songs) } to songs.size
    }
}
