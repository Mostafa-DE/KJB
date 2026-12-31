package app.lyrify.cast

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.lyrify.BuildConfig
import app.lyrify.overnight.AiRunLog
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

/** The phone's screen going on, true, and off. */
fun screenOn(context: Context): Flow<Boolean> = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trySend(intent.action == Intent.ACTION_SCREEN_ON)
        }
    }
    // Both reach only receivers registered at run time.
    ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }, ContextCompat.RECEIVER_NOT_EXPORTED)
    awaitClose { context.unregisterReceiver(receiver) }
}

/**
 * What happened while music played on a TV, kept on the phone in [log] and never sent by KJB: Crash reports in Settings shows
 * it and shares it. Each call takes only what may be kept, so no title, name, address or TV's name can get in. [head] opens
 * each session. Any thread, no call waits; [scope] writes one line after the other, [clock] counts milliseconds.
 */
class TvLog(private val log: AiRunLog, private val head: String, private val scope: CoroutineScope, private val clock: () -> Long) {
    private var where = PHONE
    private var loadedAt: Long? = null

    /** The load not answered yet. */
    private var asked: Long? = null
    private var last: TvReport? = null
    private var placeAt = 0L

    /** When the TV last told how it stands, and when it last asked the phone for a song, in this session. */
    private var heardAt: Long? = null
    private var askedAt: Long? = null
    private val served = HashSet<String>()

    /** Where the music sounds, at every change of it. */
    @Synchronized
    fun state(state: TvState) {
        val now = when (state) {
            is TvState.Phone -> PHONE + state.left?.let { ", $it" }.orEmpty()
            is TvState.Connecting -> "connecting"
            is TvState.On -> ON_TV + state.stuck?.let { ", stuck: ${it.why}" }.orEmpty()
            is TvState.Lost -> "connection broken"
        }
        if (now == where) return
        if (where.startsWith(PHONE) && !now.startsWith(PHONE)) {
            heardAt = null
            askedAt = null
            write(head)
        }
        if (where.startsWith(ON_TV) && !now.startsWith(ON_TV) && heardAt != null) write("last word from the TV ${ago(heardAt)}, last asked for a song ${ago(askedAt)}")
        where = now
        write(now)
    }

    /** The load numbered [call] was asked for: its first song's MIME [type] and its file's [bytes], from [positionMs]. */
    @Synchronized
    fun load(call: Long, type: String, bytes: Long, positionMs: Long, play: Boolean) {
        loadedAt = clock()
        asked = call
        last = null
        served.clear()
        val size = SIZES_MB.firstOrNull { bytes < it * MB }?.let { "under $it MB" } ?: "${SIZES_MB.last()} MB or more"
        write("load $call: ${type.lowercase().takeIf(TYPE::matches) ?: "another type"}, $size, ${if (play) "playing" else "paused"} from $positionMs ms")
    }

    /** Every report of the TV's: the load's answer, each change, and the place now and then. */
    @Synchronized
    fun report(report: TvReport) {
        val now = clock()
        heardAt = now
        asked?.let { call ->
            if (report.answered < call) return
            asked = null
            write("load $call answered after ${now - (loadedAt ?: now)} ms")
        }
        val before = last
        last = report
        if (before?.uid != null && before.uid != report.uid) {
            val left = before.positionMs?.let { before.durationMs?.minus(it) }
            write("song over, ${before.positionMs?.let { "last heard of at $it ms" } ?: "its place unknown"}, ${if (left == null) "its length unknown" else if (left <= NEAR_END_MS) "near its end" else "not near its end"}")
        }
        if (before != null && before.uid == report.uid && before.doing == report.doing && before.idle == report.idle && before.theirs == report.theirs && now - placeAt < PLACE_MS) return
        placeAt = now
        write("${report.doing}${report.idle?.let { " $it" }.orEmpty()}${if (report.theirs) ", somebody else's" else ""}${report.positionMs?.let { " at $it ms" } ?: ", place unknown"}")
    }

    /** A song failed on the TV, with the TV's own [code]. */
    fun failed(code: String?) = write("song failed, ${plain(code)}")

    /** The TV refused the call numbered [call]. */
    @Synchronized
    fun refused(call: Long, code: String?) {
        write("call $call refused, ${plain(code)}")
        if (call == asked) asked = null
    }

    /** A [line] of the [SongServer]'s log, each kind of them once a load, and no file's size: only lines it is known to write. */
    @Synchronized
    fun server(line: String) {
        val told = line.removePrefix("cast: ").replace(BYTES, "").takeIf(SERVER::matches) ?: "another line"
        if (told.startsWith("GET")) askedAt = clock()
        if (served.add(told.replace(MS, ""))) write("server: $told, ${loadedAt?.let { "${clock() - it} ms after the load" } ?: "before any load"}")
    }

    fun screen(on: Boolean) = write(if (on) "screen on" else "screen off")

    /** All that is kept, the oldest first; empty when nothing is. Blocking. */
    fun text(): String = log.tail(Int.MAX_VALUE).joinToString("\n")

    /** Blocking. */
    fun clear() = log.clear()

    private fun write(line: String) {
        scope.launch { log.append(line) }
    }

    private fun ago(at: Long?): String = at?.let { "${clock() - it} ms ago" } ?: "never"

    /** A code as it is, never a sentence: one could name the song. */
    private fun plain(code: String?): String = if (code == null) "no code" else if (CODE.matches(code)) "code $code" else "another code"

    companion object {
        /** A few days of songs, and little enough for one share. */
        const val MAX_BYTES: Long = 64L * 1024
        private const val PHONE = "on the phone"
        private const val ON_TV = "on the TV"
        private const val MB = 1024L * 1024
        private val SIZES_MB = listOf(1, 5, 10, 25, 50, 100)
        private const val NEAR_END_MS = 10_000L
        private const val PLACE_MS = 60_000L
        private val TYPE = Regex("""(?:audio|video|application)/[a-z0-9.+-]{1,20}""")
        private val BYTES = Regex(""", \d+ bytes""")
        private val MS = Regex("""\d+ ms""")
        private val SERVER = Regex(
            listOf(
                """(?:GET|HEAD) (?:audio|video|application|image) \d{3}(?:, last)?""",
                """404""",
                """hung up on IPv4, (?:same|another|unknown) network, (?:not )?the phone's own address, (?:\d+ ms after the last hand-out|nothing handed out yet)""",
                """strangers hung up on: \d+, connections beyond \d+ threads: \d+""",
                """the connection that stood still longest made room""",
                """the phone (?:refused the network callback, asked again each minute|took the network callback)""",
                """(?:hung up on an unknown one, networks not read|no connection taken|connection ended|not opened|a song not read|no server), [A-Za-z]{1,40}(?:Exception|Error)""",
            ).joinToString("|"),
        )
        private val CODE = Regex("""-?\d{1,6}|[A-Z]+(?:_[A-Z]+)+""")

        @Volatile
        private var kept: TvLog? = null

        /** KJB's own, one per process: app-private `files/cast`, never backed up. */
        fun of(context: Context): TvLog = kept ?: synchronized(this) {
            kept ?: TvLog(
                AiRunLog(File(context.applicationContext.filesDir, "cast/tv.log"), System::currentTimeMillis, maxBytes = MAX_BYTES),
                "KJB ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1)),
                SystemClock::elapsedRealtime,
            ).also { kept = it }
        }
    }
}
