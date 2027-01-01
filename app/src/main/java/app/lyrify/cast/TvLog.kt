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
import kotlinx.coroutines.async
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

    /** What [loadedAt] is the time of. */
    private var since = ""

    /** The songs handed over after the first, by their uid. */
    private val ahead = HashMap<Long, String>()

    /** Cleared while on a TV: the next line opens the log anew. */
    private var headless = false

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
        begin("the load")
        asked = call
        last = null
        ahead.clear()
        write("load $call: ${file(type, bytes)}, ${if (play) "playing" else "paused"} from $positionMs ms")
    }

    /** The song [uid] was handed over after the others: its MIME [type] and its file's [bytes], told as the TV goes on to it. */
    @Synchronized
    fun append(uid: Long, type: String, bytes: Long) {
        ahead[uid] = file(type, bytes)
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
        over(before, report.uid)
        follows(report.uid)
        if (before != null && before.uid == report.uid && before.doing == report.doing && before.idle == report.idle && before.theirs == report.theirs && now - placeAt < PLACE_MS) return
        placeAt = now
        write("${report.doing}${report.idle?.let { " $it" }.orEmpty()}${if (report.theirs) ", somebody else's" else ""}${report.positionMs?.let { " at $it ms" } ?: ", place unknown"}")
    }

    /** The song [uid] failed on the TV, with the TV's own [code]; the TV may never have told of it. */
    @Synchronized
    fun failed(uid: Long?, code: String?) {
        if (uid != null && last?.uid != uid) {
            over(last, uid)
            last = null
        }
        follows(uid)
        write("song failed, ${plain(code)}")
    }

    /** The song last told of, [before], is over once the TV is on [uid]. */
    private fun over(before: TvReport?, uid: Long?) {
        if (before?.uid == null || before.uid == uid) return
        val left = before.positionMs?.let { before.durationMs?.minus(it) }
        write("song over, ${before.positionMs?.let { "last heard of at $it ms" } ?: "its place unknown"}, ${if (left == null) "its length unknown" else if (left <= NEAR_END_MS) "near its end" else "not near its end"}")
    }

    /** The song [uid], where it was handed over after the others and not told of yet ([append]). */
    private fun follows(uid: Long?) {
        val song = ahead.remove(uid ?: return) ?: return
        begin("the song's start")
        write("next song: $song")
    }

    /** The TV refused the call numbered [call]. */
    @Synchronized
    fun refused(call: Long, code: String?) {
        write("call $call refused, ${plain(code)}")
        if (call == asked) asked = null
    }

    /** A [line] of the [SongServer]'s log, each kind of them once a song, and no file's size: only lines it is known to write. */
    @Synchronized
    fun server(line: String) {
        val told = line.removePrefix("cast: ").replace(BYTES, "").takeIf(SERVER::matches) ?: "another line"
        if (told.startsWith("GET")) askedAt = clock()
        if (served.add(told.replace(COUNTS, ""))) write("server: $told, ${loadedAt?.let { "${clock() - it} ms after $since" } ?: "before any load"}")
    }

    /** A [line] of [GoogleTv]'s, only as it is known to write it: a code that could be a name keeps the whole line out. */
    fun google(line: String) = write(line.removePrefix("cast: ").takeIf(GOOGLE::matches) ?: "another line of Google's library")

    /** A [line] of [dlnaDevices], a [DlnaPlayer], a [DlnaTv] or the [PhoneSide], only as they are known to write it. */
    fun dlna(line: String) = write(line.removePrefix("cast: ").takeIf(DLNA::matches) ?: "another line of a DLNA TV")

    fun screen(on: Boolean) = write(if (on) "screen on" else "screen off")

    /** All that is kept, the oldest first; empty when nothing is. Blocking. */
    fun text(): String = log.tail(Int.MAX_VALUE).joinToString("\n")

    /** Nothing kept, not even a line still waiting to be written; false when the phone kept it. */
    suspend fun clear(): Boolean = synchronized(this) {
        headless = !where.startsWith(PHONE)
        scope.async { log.clear() }
    }.await()

    private fun begin(what: String) {
        loadedAt = clock()
        since = what
        served.clear()
    }

    private fun file(type: String, bytes: Long): String {
        val size = SIZES_MB.firstOrNull { bytes < it * MB }?.let { "under $it MB" } ?: "${SIZES_MB.last()} MB or more"
        return "${type.lowercase().takeIf(TYPE::matches) ?: "another type"}, $size"
    }

    @Synchronized
    private fun write(line: String) {
        if (headless) {
            headless = false
            scope.launch { log.append(head) }
        }
        scope.launch { log.append(line) }
    }

    private fun ago(at: Long?): String = at?.let { "${clock() - it} ms ago" } ?: "never"

    /** A code as it is, never a sentence: one could name the song. */
    private fun plain(code: String?): String = if (code == null) "no code" else if (code.length <= CODE_MAX && CODE.matches(code)) "code $code" else "another code"

    companion object {
        /** Hours of songs, and little enough for one share. */
        const val MAX_BYTES: Long = 64L * 1024
        private const val PHONE = "on the phone"
        private const val ON_TV = "on the TV"
        private const val MB = 1024L * 1024
        private val SIZES_MB = listOf(1, 5, 10, 25, 50, 100)
        private const val NEAR_END_MS = 10_000L
        private const val PLACE_MS = 60_000L
        private val TYPE = Regex("""(?:audio|video|application)/[a-z0-9.+-]{1,20}""")
        private val BYTES = Regex(""", \d+ bytes""")
        private val COUNTS = Regex("""\d+ ms|: \d+""")
        private const val NETWORK = """the phone (?:refused the network callback, asked again each minute|took the network callback)"""
        private val SERVER = Regex(
            listOf(
                """(?:GET|HEAD) (?:audio|video|application|image) \d{3}(?:, last)?""",
                """404""",
                """hung up on IPv4, (?:same|another|unknown) network, (?:not )?the phone's own address, (?:\d+ ms after the last hand-out|nothing handed out yet)""",
                """strangers hung up on: \d+, connections beyond \d+ threads: \d+""",
                """the connection that stood still longest made room""",
                NETWORK,
                """(?:hung up on an unknown one, networks not read|no connection taken|connection ended|not opened|a song not read|no server), [A-Za-z]{1,40}(?:Exception|Error)""",
                """no server, the TV has the phone's own address""",
            ).joinToString("|"),
        )
        private const val CODE_MAX = 80

        /** Numbers, constants with an underscore, and the few words alone that are Google's: no title is only those. */
        private const val CODE_PART = """(?:-?\d{1,6}|[A-Z0-9]+(?:_[A-Z0-9]+)+|ERROR|TIMEOUT|CANCELED|INTERRUPTED|FAILED|null)"""
        private const val CODES = "$CODE_PART(?: $CODE_PART){0,4}"
        private val CODE = Regex(CODES)
        private val GOOGLE = Regex(
            listOf(
                """(?:Google's library is ready|Google's library didn't start|list of TVs open|first TV seen|TV picked|connected, (?:no IPv4 address|IPv4)), \d+ ms after the tap""",
                """Google's library did not start \((?:Google Play services: \d+|no answer in \d+ ms|null|[A-Za-z]{1,40}Exception)\)""",
                """Google Play services (?:aren't ready, \d+|are ready)""",
                NETWORK,
                """load \d+ failed, $CODES""",
                """call \d+ refused, unchanged (?:true|false), (?:$CODES|the TV has run out|not connected|the load failed|waited in vain|lost with the connection)""",
                """connection broke, \d+""",
                """connection back after \d+ ms""",
                """looking for the TV again|the TV is there again, \d+ ms after the break""",
                """ended, -?\d+, reason \d+, asked (?:true|false)""",
                """the TV's error, $CODES, of (?:no song known|a song of \d+)""",
                """no volume \([A-Za-z]{1,40}Exception\)""",
            ).joinToString("|"),
        )

        private val DLNA_CODE = "(?:(?:${DlnaWhy.entries.joinToString("|")})(?: \\d{1,3})?|[A-Za-z]{1,40}Exception)"
        private val DLNA = Regex(
            listOf(
                """searched, \d+ answers of players, \d+ refused""",
                """the search broke off, $DLNA_CODE""",
                """a player found, pause (?:true|false), jumps (?:true|false), volume (?:true|false)""",
                """a player not read, $DLNA_CODE""",
                """on a home network, sockets tied (?:true|false), VPN (?:true|false)|sockets tied (?:true|false) from now on|held back, (?:a VPN's route covers the TV|the VPN's routes not told|sockets not tied and no VPN on|the Wi-Fi has gone|the VPN goes by mobile data)|the phone's network not read, SecurityException""",
                NETWORK,
                """(?:not )?silent after \d+ ms""",
                """the song plays from its start""",
                """(?:SetAVTransportURI|Play|Pause|Stop|Seek|SetVolume|SetMute|GetProtocolInfo) (?:done, \d+ ms|failed, \d+ ms, $DLNA_CODE)""",
                """TV picked|connected, \d+ ms after the pick|no connection, \d+ ms after the pick|the connection ended, asked (?:true|false)""",
                """connection broke|looking for the TV again|connection back after \d+ ms""",
                """call \d+ refused, unchanged (?:true|false), (?:not connected|the TV has run out|NO_JUMPS|NOT_SILENT|DLNA_$DLNA_CODE)""",
                """load \d+ failed, (?:NO_ANSWER|DLNA_$DLNA_CODE)""",
                """the TV hasn't taken its first song, \d+ ms|the song stands, (?:${DlnaEnd.entries.joinToString("|")})""",
                """the volume doesn't move, taken as fixed|the TV's volume is \d+ of \d+|volume \d+ sent, (?:\d+|none) heard, of \d+|the TV's mute is (?:true|false)|the TV tells no (?:volume|mute), DLNA_$DLNA_CODE""",
            ).joinToString("|"),
        )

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
