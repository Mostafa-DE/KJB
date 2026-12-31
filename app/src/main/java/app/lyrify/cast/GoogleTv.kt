package app.lyrify.cast

import android.app.Dialog
import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.mediarouter.app.MediaRouteChooserDialog
import androidx.mediarouter.app.MediaRouteControllerDialog
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import app.lyrify.LOG_TAG
import app.lyrify.huddle.done
import app.lyrify.logFailures
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueData
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastReasonCodes
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.MediaQueue
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.PendingResult
import com.google.android.gms.common.images.WebImage
import com.google.android.gms.tasks.Task
import java.io.IOException
import java.net.Inet4Address
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What Google's Cast library is started with: Google's own player on the TV, and no media session or notification of
 * Google's, as KJB has its own. "Stop casting" stops the TV's music too. A connection of an earlier run isn't taken
 * up; one lost to the Wi-Fi or the phone's sleep is left to Google's ReconnectionService, on by default; not yet seen
 * on a TV. The library makes this by the name in AndroidManifest.xml.
 */
class GoogleTvOptions : OptionsProvider {
    override fun getCastOptions(appContext: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setCastMediaOptions(CastMediaOptions.Builder().setMediaSessionEnabled(false).setNotificationOptions(null).build())
        .setResumeSavedSession(false)
        .setStopReceiverApplicationWhenEndingSession(true)
        .build()

    override fun getAdditionalSessionProviders(appContext: Context): List<SessionProvider>? = null
}

private const val START_MS = 10_000L

/**
 * Google's Cast library, started by this call and by nothing else of KJB's; after a crash while a TV played, Android may
 * start it again for its ReconnectionService. Null, and a line in the log, on a phone without Google Play services, where
 * it is never started, and where it can't start or takes longer than [START_MS], though the
 * library then goes on starting. Main thread, as all of the library is: a call off it throws.
 */
suspend fun googleCast(
    context: Context,
    start: () -> Task<CastContext> = { CastContext.getSharedInstance(context, Dispatchers.IO.asExecutor()) },
): CastContext? {
    check(Looper.getMainLooper().isCurrentThread) { "Google's Cast library is for the main thread" }
    val services = playServices(context)
    if (services != ConnectionResult.SUCCESS) return notStarted(context, "Google Play services: $services")
    val starting = try {
        start()
    } catch (e: IllegalStateException) {
        return notStarted(context, e.javaClass.simpleName)
    }
    val started = withTimeoutOrNull(START_MS) { starting.done() } ?: return notStarted(context, "no answer in $START_MS ms")
    return if (started.isSuccessful) started.result else notStarted(context, "${started.exception?.javaClass?.simpleName}")
}

/** Whether this phone has the Google Play services that casting needs; starts nothing. */
fun canCast(context: Context): Boolean = playServices(context) == ConnectionResult.SUCCESS

private fun playServices(context: Context): Int = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)

private fun notStarted(context: Context, why: String): CastContext? {
    val line = "cast: Google's library did not start ($why)"
    Log.w(LOG_TAG, line)
    TvLog.of(context).google(line)
    return null
}

/**
 * [TvPort] over Google's Cast library ([CastSide]). A song is known on the TV by its address, new for each hand-over: what
 * the TV shows of an address from before a load is no answer to that load. [log] gets codes and times, never a name,
 * a title or an address.
 */
internal class GoogleTv(private val tv: CastSide, private val clock: () -> Long, private val log: (String) -> Unit) : TvPort, CastTold {
    /** A call not answered yet: [song] is a load's first, [play] whether it asks for music. [heard]: the TV said how it stands since. */
    private class Call(val number: Long, val song: Long?, val play: Boolean?, var heard: Boolean = false, var outcome: Outcome = Outcome.OPEN)

    /** [WRONG]: told as such already. */
    private enum class Outcome { OPEN, DONE, WRONG, REPLACED }

    /** Songs to take out by their addresses, waiting till the TV has said which numbers it gave them. */
    private class Removal(val call: Call, val urls: Set<String>)

    private class Handed(val uid: Long, val call: Long)

    private var events: TvEvents? = null
    private var near = false

    /** A TV was picked, and that hasn't ended. */
    private var picked = false
    private var connected = false
    private var broken = false
    private var leaving = false

    /** From a tap on the cast sign till Google's list is open. */
    private var opening = false
    private var tappedAt = 0L
    private var brokeAt = 0L

    private var calls = 0L
    private var open = emptyList<Call>()
    private val answered: Long get() = open.firstOrNull()?.let { it.number - 1 } ?: calls
    private var handed = emptyMap<String, Handed>()
    private var removals = emptyList<Removal>()

    /** Addresses the TV has given a number; the number itself is asked for as it is used. */
    private var numbered = emptySet<String>()
    private var last: TvReport? = null

    /** Whether music is wanted, by the last call for it or what the TV did since: while it loads it doesn't say. */
    private var plays = false

    init {
        tv.listen(this)
    }

    override fun listen(events: TvEvents?) {
        this.events = events
        if (events == null) return
        events.onNear(near)
        leave(stop = true)
    }

    /**
     * A tap on the cast sign, [dark] as KJB's theme is: opens Google's own list of TVs over [activity], or its card for the TV
     * connected, with "Stop casting". This alone starts Google's library, and waits for it: a TV picked before it is there
     * gets no connection. False when it didn't start; a tap while this or the list is open does nothing.
     */
    suspend fun pick(activity: ComponentActivity, dark: Boolean): Boolean {
        if (opening || tv.choosing) return true
        opening = true
        tappedAt = clock()
        try {
            val ready = tv.start()
            timed(if (ready) "Google's library is ready" else "Google's library didn't start")
            if (ready && !activity.isFinishing && !activity.isDestroyed) {
                tv.choose(activity, dark)
                timed("list of TVs open")
            }
            return ready
        } finally {
            opening = false
        }
    }

    private fun timed(what: String) = log("cast: $what, ${clock() - tappedAt} ms after the tap")

    override fun load(songs: List<TvSong>, positionMs: Long, play: Boolean): Long = call(songs.first().uid, play) { call ->
        forgetRemovals()
        hand(songs, call)
        tv.load(songs, positionMs, play) { answered(call, it) }
    }

    override fun append(songs: List<TvSong>): Long = call { call ->
        if (open.none { it.song != null } && reportOf(tv.status()).doing == TvDoing.IDLE) {
            tv.post { answered(call, CastAnswer(CastStatusCodes.INVALID_REQUEST, code = "the TV has run out")) }
        } else {
            hand(songs, call)
            tv.append(songs) { answered(call, it) }
        }
    }

    override fun remove(uids: List<Long>): Long = call { call ->
        removals = removals + Removal(call, handed.filterValues { it.uid in uids }.keys)
        takeOut()
    }

    override fun seek(uid: Long, positionMs: Long): Long = call { call ->
        if (handed[tv.status()?.content]?.uid == uid) tv.seek(positionMs) { answered(call, it) } else ask(call)
    }

    override fun setPlaying(play: Boolean): Long = call(play = play) { call -> tv.setPlaying(play) { answered(call, it) } }

    override fun clear(): Long = call { call ->
        forgetRemovals()
        if (tv.status() == null) ask(call) else tv.clear { answered(call, it) }
    }

    override fun ask(): Long = call(send = ::ask)

    override fun setVolume(volume: Float) = tv.setVolume(volume)

    override fun leave(stop: Boolean) {
        if (!picked) return
        leaving = true
        tv.leave(stop)
    }

    private fun call(song: Long? = null, play: Boolean? = null, send: (Call) -> Unit): Long {
        val call = Call(++calls, song, play)
        if (connected && !broken) {
            open = open + call
            send(call)
        } else {
            tv.post { events?.onRefused(call.number, unchanged = true, "not connected") }
        }
        return call.number
    }

    /** Asks the TV, for [call] or to hear it anew: its answer says how it stands, also when nothing changed. */
    private fun ask(call: Call?) = tv.ask { answer ->
        if (call != null) answered(call, answer)
        if (answer.status == CastStatusCodes.SUCCESS) onStatus()
    }

    private fun hand(songs: List<TvSong>, call: Call) {
        handed = handed + songs.associate { it.url to Handed(it.uid, call.number) }
    }

    /** What still waits for the TV's numbers goes with all the TV had. */
    private fun forgetRemovals() {
        val waiting = removals
        removals = emptyList()
        waiting.forEach { ask(it.call) }
    }

    private fun answered(call: Call, answer: CastAnswer) {
        if (call !in open) return
        when {
            answer.status == CastStatusCodes.SUCCESS -> call.outcome = Outcome.DONE
            answer.status in REPLACED || answer.error == MediaError.ERROR_TYPE_LOAD_CANCELLED -> call.outcome = Outcome.REPLACED
            else -> return wentWrong(call, answer)
        }
        if (settle()) report()
    }

    private fun wentWrong(call: Call, answer: CastAnswer) {
        call.outcome = Outcome.WRONG
        call.heard = false
        if (call.song != null && (answer.error in SONG_FAILURES || answer.status == CastStatusCodes.MEDIA_ERROR)) {
            log("cast: load ${call.number} failed, ${answer.code}")
            events?.onFailed(call.song, call.number, answer.code)
        } else {
            val unchanged = answer.status in UNCHANGED || answer.error in UNCHANGED_ERRORS
            log("cast: call ${call.number} refused, unchanged $unchanged, ${answer.code}")
            if (unchanged) {
                handed = handed.filterValues { it.call != call.number }
            } else {
                // Perhaps the TV never got them, and then never numbers them: no removal waits for that.
                numbered = numbered + handed.filterValues { it.call == call.number }.keys
            }
            events?.onRefused(call.number, unchanged, answer.code)
        }
        ask(null)
    }

    /** Lets go of the calls answered, in their order. Whether there were any. */
    private fun settle(): Boolean {
        val status = tv.status()
        val shown = (handed[status?.content] ?: handed[status?.loading])?.call ?: 0
        fun settled(call: Call) = when (call.outcome) {
            // A song of an older hand-over is still what the TV showed before; one it no longer has, or somebody else's, is news.
            Outcome.DONE -> call.heard && (call.song == null || shown == 0L || shown >= call.number)
            Outcome.WRONG -> call.heard
            else -> false
        }
        val done = open.withIndex().takeWhile { (at, call) ->
            settled(call) || call.outcome == Outcome.REPLACED && open.drop(at + 1).any(::settled)
        }.map { it.value }
        if (done.isEmpty()) return false
        open = open.drop(done.size)
        plays = done.lastOrNull { it.outcome == Outcome.DONE && it.play != null }?.play ?: plays
        done.lastOrNull { it.outcome == Outcome.DONE && it.song != null }?.let { load ->
            handed = handed.filterValues { it.call >= load.number }
            last = last?.takeIf { report -> handed.values.any { it.uid == report.uid } }
        }
        return true
    }

    /** Takes out what the TV has numbered. A song it numbered and no longer has is gone already; the one playing stays. */
    private fun takeOut() {
        if (removals.isEmpty()) return
        val there = tv.items()
        numbered = numbered + there.keys
        val status = tv.status()
        val (ready, waiting) = removals.partition { removal -> status == null || removal.urls.all { it in numbered || it !in handed } }
        removals = waiting
        ready.forEach { removal ->
            val ids = (removal.urls - setOfNotNull(status?.content)).mapNotNull(there::get)
            removal.call.heard = false
            if (ids.isEmpty()) ask(removal.call) else tv.remove(ids) { answered(removal.call, it) }
        }
    }

    private fun report() {
        val status = tv.status()
        val before = last
        val report = reportOf(status)
        last = report
        events?.onReport(report)
        val song = handed[status?.content]
        // The TV may stand idle for a failed song without an error of its own.
        if (report.idle == TvIdle.FAILED && song != null && (before?.idle != TvIdle.FAILED || before.uid != song.uid)) events?.onFailed(song.uid, song.call, "IDLE_REASON_ERROR")
    }

    private fun reportOf(status: CastStatus?): TvReport {
        // After the last song the TV lets go of the queue and says no more why it is idle.
        if (status == null) return last?.takeIf { it.doing == TvDoing.IDLE && !it.theirs }?.copy(answered = answered) ?: TvReport(answered, TvDoing.IDLE, null, null)
        val doing = when (status.state) {
            MediaStatus.PLAYER_STATE_PLAYING -> TvDoing.PLAYING
            MediaStatus.PLAYER_STATE_PAUSED -> TvDoing.PAUSED
            MediaStatus.PLAYER_STATE_IDLE -> TvDoing.IDLE
            else -> TvDoing.LOADING
        }
        val song = handed[status.content]
        val next = handed[status.loading] ?: handed[status.after].takeIf { status.idle == MediaStatus.IDLE_REASON_FINISHED }
        val wanted = open.lastOrNull { it.play != null && it.outcome != Outcome.WRONG }?.play ?: plays
        val willPlay = doing == TvDoing.PLAYING || doing == TvDoing.LOADING && wanted
        val uid = song?.uid ?: last?.uid?.takeIf { doing == TvDoing.IDLE }
        return when {
            next != null && (doing == TvDoing.IDLE || status.state == MediaStatus.PLAYER_STATE_LOADING) -> TvReport(answered, TvDoing.LOADING, next.uid, null, willPlay = wanted)
            song == null && next == null && (status.content ?: status.loading) != null -> TvReport(answered, doing, null, null, willPlay = willPlay, theirs = true)
            else -> TvReport(
                answered = answered,
                doing = doing,
                uid = uid,
                // Idle, the TV has let go of the song and with it of the place.
                positionMs = if (doing == TvDoing.IDLE) last?.takeIf { it.uid == uid }?.positionMs else status.positionMs,
                durationMs = status.durationMs.takeIf { it > 0 },
                idle = if (doing == TvDoing.IDLE) idleOf(status.idle) else null,
                willPlay = willPlay,
            )
        }
    }

    private fun idleOf(reason: Int): TvIdle? = when (reason) {
        MediaStatus.IDLE_REASON_FINISHED -> TvIdle.FINISHED
        MediaStatus.IDLE_REASON_CANCELED -> TvIdle.STOPPED
        MediaStatus.IDLE_REASON_ERROR -> TvIdle.FAILED
        else -> null
    }

    override fun onNear(near: Boolean) {
        if (near == this.near) return
        this.near = near
        events?.onNear(near)
    }

    override fun onSeen() = timed("first TV seen")

    override fun onStarting(name: String?) {
        // Another TV, picked while on one.
        if (picked) end(asked = true)
        picked = true
        leaving = false
        timed("TV picked")
        events?.onConnecting(name)
    }

    override fun onStarted(name: String?, address: Inet4Address?) {
        // Left while it was still connecting.
        if (leaving) return tv.leave(stop = true)
        picked = true
        connected = true
        timed("connected, ${if (address == null) "no IPv4 address" else "IPv4"}")
        events?.onConnected(name, address, back = false)
        ask(null)
    }

    override fun onBroken(reason: Int) {
        if (!picked) return
        log("cast: connection broke, $reason")
        broken = true
        brokeAt = clock()
        open = emptyList()
        removals = emptyList()
        events?.onBroken()
    }

    override fun onBack(name: String?, address: Inet4Address?) {
        // Of an earlier run of KJB.
        if (!picked) return tv.leave(stop = false)
        log("cast: connection back after ${clock() - brokeAt} ms")
        broken = false
        events?.onConnected(name, address, back = true)
        ask(null)
    }

    override fun onDevice(name: String?, address: Inet4Address?) {
        if (connected && !broken) events?.onConnected(name, address, back = true)
    }

    override fun onEnded(status: Int, reason: Int) {
        if (!picked) return
        val asked = leaving || reason in BY_THE_PERSON
        log("cast: ended, $status, reason $reason, asked $asked")
        end(asked)
    }

    private fun end(asked: Boolean) {
        picked = false
        connected = false
        broken = false
        leaving = false
        open = emptyList()
        handed = emptyMap()
        removals = emptyList()
        numbered = emptySet()
        last = null
        plays = false
        events?.onEnded(asked)
    }

    override fun onStatus() {
        if (!connected || broken) return
        open.forEach { it.heard = true }
        settle()
        when (tv.status()?.state) {
            MediaStatus.PLAYER_STATE_PLAYING -> plays = true
            MediaStatus.PLAYER_STATE_PAUSED -> plays = false
        }
        takeOut()
        report()
    }

    override fun onItems() = takeOut()

    override fun onError(error: String?, code: String) {
        if (error !in SONG_FAILURES) return
        // Google's error names no song: it is the one the TV was on its way to. While one plays or is paused, it may be a later one.
        val status = tv.status()
        val load = open.lastOrNull { it.song != null }
        val song = when {
            load == null -> handed[status?.loading] ?: handed[status?.content].takeUnless { status?.state in setOf(MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.PLAYER_STATE_PAUSED) }
            // The TV still shows the song before; a load not answered yet is told by its answer.
            load.outcome == Outcome.DONE && load.song != null -> Handed(load.song, load.number)
            else -> null
        }
        log("cast: the TV's error, $code, ${if (song == null) "of no song known" else "of a song of ${song.call}"}")
        if (song != null || load == null && last?.uid != null) events?.onFailed(song?.uid, song?.call, code)
        ask(null)
    }

    override fun onVolume(volume: Float?) {
        events?.onVolume(volume)
    }

    companion object {
        private var made: GoogleTv? = null

        /**
         * The one of this process, for the player's service and the screens alike: a tap must reach the one the service
         * listens to. Null on a phone without Google Play services. Making it starts nothing of Google's.
         */
        fun of(context: Context): GoogleTv? = made ?: context.applicationContext.takeIf(::canCast)?.let {
            val log = TvLog.of(it)::google
            GoogleTv(GoogleCast(it, log), SystemClock::elapsedRealtime, log)
        }?.also { made = it }

        /** A call that a later one took the place of: the later one's answer is its own. */
        private val REPLACED = setOf(CastStatusCodes.REPLACED, CastStatusCodes.CANCELED)

        /** What says for sure that the TV did nothing; after anything else nobody knows. */
        private val UNCHANGED = setOf(CastStatusCodes.INVALID_REQUEST, CastStatusCodes.APPLICATION_NOT_RUNNING)
        private val UNCHANGED_ERRORS = setOf(MediaError.ERROR_TYPE_INVALID_REQUEST, MediaError.ERROR_TYPE_INVALID_PLAYER_STATE)
        private val SONG_FAILURES = setOf(MediaError.ERROR_TYPE_LOAD_FAILED, MediaError.ERROR_TYPE_ERROR)
        private val BY_THE_PERSON = setOf(CastReasonCodes.CASTING_STOPPED, CastReasonCodes.CASTING_ROUTE_CHANGED, CastReasonCodes.CAST_CANCELLED)
    }
}

/** How a call went: a [CastStatusCodes] code, and the TV's own [error] type (MediaError). [code] is all of it, for the log. */
internal data class CastAnswer(val status: Int, val error: String? = null, val code: String = "$status")

/** How the TV stands: MediaStatus's [state] and [idle] reason, and the addresses of the song it is on, of the one it loads after it, and of the one [after] it in its queue. */
internal data class CastStatus(
    val state: Int,
    val idle: Int = MediaStatus.IDLE_REASON_NONE,
    val content: String? = null,
    val loading: String? = null,
    val after: String? = null,
    val positionMs: Long = 0,
    val durationMs: Long = MediaInfo.UNKNOWN_DURATION,
)

/**
 * Google's library as [GoogleTv] uses it, for the tests to stand in for. Main thread, both ways. Each call is answered once,
 * after it returned and after the status the answer brought ([CastTold.onStatus]); without a connection it is refused.
 */
internal interface CastSide {
    fun listen(told: CastTold)

    /** Starts Google's library, once; false when it can't, or not in time ([googleCast]). */
    suspend fun start(): Boolean

    /** Whether Google's list or card is open. */
    val choosing: Boolean
    fun choose(activity: ComponentActivity, dark: Boolean)
    fun load(songs: List<TvSong>, positionMs: Long, play: Boolean, answer: (CastAnswer) -> Unit)
    fun append(songs: List<TvSong>, answer: (CastAnswer) -> Unit)
    fun remove(ids: List<Int>, answer: (CastAnswer) -> Unit)
    fun clear(answer: (CastAnswer) -> Unit)
    fun seek(positionMs: Long, answer: (CastAnswer) -> Unit)
    fun setPlaying(play: Boolean, answer: (CastAnswer) -> Unit)
    fun ask(answer: (CastAnswer) -> Unit)
    fun status(): CastStatus?

    /** The TV's own numbers of the songs it has, by their address, as far as it has told; the rest is asked for, and [CastTold.onItems] follows. */
    fun items(): Map<String, Int>
    fun setVolume(volume: Float)

    /** Its end comes later, never from inside this. */
    fun leave(stop: Boolean)

    /** Runs [run] once this has returned. */
    fun post(run: () -> Unit)
}

internal interface CastTold {
    /** Whether the phone is where a TV can be: on Wi-Fi or a cable. */
    fun onNear(near: Boolean)

    /** The first TV in Google's list. */
    fun onSeen()
    fun onStarting(name: String?)
    fun onStarted(name: String?, address: Inet4Address?)
    fun onBroken(reason: Int)
    fun onBack(name: String?, address: Inet4Address?)
    fun onDevice(name: String?, address: Inet4Address?)

    /** [status] is a CastStatusCodes code, [reason] the CastReasonCodes one for it. */
    fun onEnded(status: Int, reason: Int)
    fun onStatus()
    fun onItems()
    fun onError(error: String?, code: String)
    fun onVolume(volume: Float?)
}

internal class GoogleCast(private val context: Context, private val log: (String) -> Unit) : CastSide {
    private val main = Handler(Looper.getMainLooper())
    private val selector = MediaRouteSelector.Builder()
        .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
        .build()
    private var told: CastTold? = null
    private var cast: CastContext? = null
    private var session: CastSession? = null

    /** The one picked last: the end of one before it is no news. */
    private var latest: CastSession? = null
    private var dialog: Dialog? = null

    /** Addresses by the TV's own numbers of its queue's songs. */
    private var addresses = emptyMap<Int, String>()

    private val sessions = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {
            latest = session
            told?.onStarting(session.castDevice?.friendlyName)
        }

        override fun onSessionStarted(session: CastSession, sessionId: String) {
            attach(session)
            told?.onStarted(session.castDevice?.friendlyName, addressOf(session))
            tellVolume()
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) = ended(session, error)

        override fun onSessionSuspended(session: CastSession, reason: Int) {
            told?.onBroken(reason)
        }

        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            attach(session)
            told?.onBack(session.castDevice?.friendlyName, addressOf(session))
            tellVolume()
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) = ended(session, error)
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionEnded(session: CastSession, error: Int) = ended(session, error)
    }

    private val player = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            session?.remoteMediaClient?.mediaStatus?.queueItems?.forEach(::learn)
            told?.onStatus()
        }

        override fun onMediaError(error: MediaError) {
            told?.onError(error.type, codeOf(error))
        }
    }

    private val queue = object : MediaQueue.Callback() {
        override fun itemsReloaded() {
            addresses = emptyMap()
        }

        override fun mediaQueueChanged() {
            told?.onItems()
        }
    }

    private val device = object : Cast.Listener() {
        override fun onDeviceNameChanged() {
            val session = session ?: return
            told?.onDevice(session.castDevice?.friendlyName, addressOf(session))
        }

        override fun onVolumeChanged() = tellVolume()
    }

    override fun listen(told: CastTold) {
        this.told = told
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures).launch {
            homeAddress(context.getSystemService(ConnectivityManager::class.java), onlyFrom = null, log).collect { told.onNear(it != null) }
        }
    }

    override suspend fun start(): Boolean {
        val cast = googleCast(context) ?: return false
        if (this.cast == null) {
            this.cast = cast
            // One left over from an earlier run of KJB.
            cast.sessionManager.endCurrentSession(false)
            cast.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
        }
        return true
    }

    override val choosing get() = dialog != null

    override fun choose(activity: ComponentActivity, dark: Boolean) {
        val shown = tvDialog(activity, dark, selector.takeIf { session == null })
        val router = MediaRouter.getInstance(context)
        // For the log alone, and no search of its own: the list searches while it is open.
        val seen = object : MediaRouter.Callback() {
            override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
                router.removeCallback(this)
                told?.onSeen()
            }
        }
        val gone = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) shown.dismiss() }
        shown.setOnDismissListener {
            dialog = null
            router.removeCallback(seen)
            activity.lifecycle.removeObserver(gone)
        }
        dialog = shown
        when {
            session != null -> Unit
            router.isRouteAvailable(selector, MediaRouter.AVAILABILITY_FLAG_REQUIRE_MATCH) -> told?.onSeen()
            else -> router.addCallback(selector, seen, 0)
        }
        activity.lifecycle.addObserver(gone)
        shown.show()
    }

    private fun attach(session: CastSession) {
        detach()
        this.session = session
        session.addCastListener(device)
        session.remoteMediaClient?.registerCallback(player)
        session.remoteMediaClient?.mediaQueue?.registerCallback(queue)
    }

    private fun detach() {
        val session = session ?: return
        session.removeCastListener(device)
        session.remoteMediaClient?.unregisterCallback(player)
        session.remoteMediaClient?.mediaQueue?.unregisterCallback(queue)
        this.session = null
        addresses = emptyMap()
    }

    private fun ended(session: CastSession, status: Int) {
        if (latest != null && session !== latest) return
        latest = null
        detach()
        told?.onEnded(status, cast?.getCastReasonCodeForCastStatusCode(status) ?: CastReasonCodes.UNKNOWN_REASON)
    }

    private fun addressOf(session: CastSession) = session.castDevice?.inetAddress as? Inet4Address

    override fun load(songs: List<TvSong>, positionMs: Long, play: Boolean, answer: (CastAnswer) -> Unit) =
        send(answer) { load(loadOf(songs, positionMs, play)) }

    override fun append(songs: List<TvSong>, answer: (CastAnswer) -> Unit) =
        send(answer) { queueInsertItems(songs.map(::itemOf).toTypedArray(), MediaQueueItem.INVALID_ITEM_ID, null) }

    override fun remove(ids: List<Int>, answer: (CastAnswer) -> Unit) = send(answer) { queueRemoveItems(ids.toIntArray(), null) }

    override fun clear(answer: (CastAnswer) -> Unit) = send(answer) { stop() }

    override fun seek(positionMs: Long, answer: (CastAnswer) -> Unit) = send(answer) { seek(MediaSeekOptions.Builder().setPosition(positionMs).build()) }

    override fun setPlaying(play: Boolean, answer: (CastAnswer) -> Unit) = send(answer) { if (play) play() else pause() }

    override fun ask(answer: (CastAnswer) -> Unit) = send(answer) { requestStatus() }

    private fun send(answer: (CastAnswer) -> Unit, call: RemoteMediaClient.() -> PendingResult<RemoteMediaClient.MediaChannelResult>) {
        val client = session?.remoteMediaClient
        if (client == null) {
            main.post { answer(CastAnswer(CastStatusCodes.APPLICATION_NOT_RUNNING, code = "not connected")) }
            return
        }
        client.call().setResultCallback { result ->
            val status = result.status.statusCode
            val error = result.mediaError
            // Posted: the status that came with the answer is told first.
            main.post { answer(CastAnswer(status, error?.type, if (error == null) "$status" else "$status ${codeOf(error)}")) }
        }
    }

    private fun codeOf(error: MediaError) = "${error.type} ${error.reason} ${error.detailedErrorCode}"

    override fun status(): CastStatus? {
        val client = session?.remoteMediaClient ?: return null
        val status = client.mediaStatus ?: return null
        val at = status.queueItems.indexOfFirst { it.itemId == status.currentItemId }
        return CastStatus(
            state = status.playerState,
            idle = status.idleReason,
            content = (status.getQueueItemById(status.currentItemId)?.media ?: status.mediaInfo)?.contentId,
            loading = status.getQueueItemById(status.loadingItemId)?.media?.contentId,
            after = if (at < 0) null else status.queueItems.getOrNull(at + 1)?.media?.contentId,
            positionMs = client.approximateStreamPosition,
            durationMs = client.streamDuration,
        )
    }

    override fun items(): Map<String, Int> {
        val queue = session?.remoteMediaClient?.mediaQueue ?: return emptyMap()
        val ids = queue.itemIds
        ids.forEachIndexed { index, id -> if (id !in addresses) queue.getItemAtIndex(index, true)?.let(::learn) }
        return ids.toList().mapNotNull { id -> addresses[id]?.let { it to id } }.toMap()
    }

    private fun learn(item: MediaQueueItem) {
        val address = item.media?.contentId ?: return
        addresses = addresses + (item.itemId to address)
    }

    override fun setVolume(volume: Float) = device {
        if (volumeFixed()) return@device
        if (volume > 0 && it.isMute) it.isMute = false
        it.volume = volume.toDouble()
    }

    private fun tellVolume() = device {
        told?.onVolume(if (volumeFixed()) null else if (it.isMute) 0f else it.volume.toFloat())
    }

    private fun volumeFixed() = MediaRouter.getInstance(context).selectedRoute.volumeHandling == MediaRouter.RouteInfo.PLAYBACK_VOLUME_FIXED

    /** The TV's own volume, which Google's library throws at when the connection has just gone. */
    private fun device(use: (CastSession) -> Unit) {
        try {
            session?.let(use)
        } catch (e: IOException) {
            log("cast: no volume (${e.javaClass.simpleName})")
        } catch (e: IllegalStateException) {
            log("cast: no volume (${e.javaClass.simpleName})")
        }
    }

    override fun leave(stop: Boolean) = post {
        cast?.sessionManager?.endCurrentSession(stop)
        // Still connecting: there is no session yet to end, only the TV picked.
        if (session == null && latest != null) MediaRouter.getInstance(context).unselect(MediaRouter.UNSELECT_REASON_STOPPED)
    }

    override fun post(run: () -> Unit) {
        main.post(run)
    }
}

/** Google's list of the TVs [selector] fits, or without one its card for the TV connected. */
internal fun tvDialog(activity: ComponentActivity, dark: Boolean, selector: MediaRouteSelector?): Dialog {
    val themed = ContextThemeWrapper(activity, if (dark) androidx.appcompat.R.style.Theme_AppCompat else androidx.appcompat.R.style.Theme_AppCompat_Light)
    return if (selector == null) MediaRouteControllerDialog(themed) else MediaRouteChooserDialog(themed).also { it.routeSelector = selector }
}

/** [songs] as one queue that ends with its last. The TV finds a song's length itself, so what it tells is its own. */
internal fun loadOf(songs: List<TvSong>, positionMs: Long, play: Boolean): MediaLoadRequestData = MediaLoadRequestData.Builder()
    .setQueueData(
        MediaQueueData.Builder().setItems(songs.map(::itemOf)).setStartIndex(0).setStartTime(positionMs)
            .setRepeatMode(MediaStatus.REPEAT_MODE_REPEAT_OFF).build(),
    )
    .setCurrentTime(positionMs)
    .setAutoplay(play)
    .build()

internal fun itemOf(song: TvSong): MediaQueueItem {
    val shown = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK)
    shown.putString(MediaMetadata.KEY_TITLE, song.title)
    song.artist?.let { shown.putString(MediaMetadata.KEY_ARTIST, it) }
    song.album?.let { shown.putString(MediaMetadata.KEY_ALBUM_TITLE, it) }
    song.cover?.let { shown.addImage(WebImage(it.toUri())) }
    val media = MediaInfo.Builder(song.url).setStreamType(MediaInfo.STREAM_TYPE_BUFFERED).setContentType(song.type).setMetadata(shown).build()
    return MediaQueueItem.Builder(media).setAutoplay(true).build()
}
