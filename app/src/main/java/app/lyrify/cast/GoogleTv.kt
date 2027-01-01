package app.lyrify.cast

import android.app.Dialog
import android.content.Context
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.net.toUri
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.view.marginBottom
import androidx.core.view.marginTop
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.mediarouter.app.MediaRouteChooserDialog
import androidx.mediarouter.app.MediaRouteControllerDialog
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import app.lyrify.LOG_TAG
import app.lyrify.R
import app.lyrify.huddle.done
import app.lyrify.logFailures
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.CastDevice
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * What Google's Cast library is started with: Google's own player on the TV, and no media session or notification of
 * Google's, as KJB has its own. "Stop casting" stops the TV's music too. A connection of an earlier run isn't taken
 * up; one that breaks is left to Google's ReconnectionService, on by default, and one that ends with the phone's Wi-Fi
 * to [GoogleTv]'s own search. The library makes this by the name in AndroidManifest.xml.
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

private const val LIBRARY_MS = 10_000L

/**
 * Google's Cast library, started by this call and by nothing else of KJB's; after a crash while a TV played, Android may
 * start it again for its ReconnectionService. Null, and a line in the log, on a phone without Google Play services, where
 * it is never started, and where it can't start or takes longer than [LIBRARY_MS], though the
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
    val started = withTimeoutOrNull(LIBRARY_MS) { starting.done() } ?: return notStarted(context, "no answer in $LIBRARY_MS ms")
    return if (started.isSuccessful) started.result else notStarted(context, "${started.exception?.javaClass?.simpleName}")
}

/** Whether this phone has the Google Play services that casting needs, ready or just updating or too old; starts nothing. */
fun canCast(context: Context): Boolean =
    playServices(context) in setOf(ConnectionResult.SUCCESS, ConnectionResult.SERVICE_UPDATING, ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED)

private fun playServices(context: Context): Int = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)

private fun notStarted(context: Context, why: String): CastContext? {
    val line = "cast: Google's library did not start ($why)"
    Log.w(LOG_TAG, line)
    TvLog.of(context).google(line)
    return null
}

/**
 * [TvPort] over Google's Cast library ([CastSide]). A song is known on the TV by its address, new for each hand-over: what
 * the TV shows of an address from before a load is no answer to that load. What follows a load waits for the load's answer,
 * as the TV takes calls only for what it has loaded. [log] gets codes and times, never a name, a title or an address.
 */
internal class GoogleTv(private val tv: CastSide, private val clock: () -> Long, private val log: (String) -> Unit) : TvPort, CastTold {
    /** A call not answered yet: [song] is a load's first, [play] whether it asks for music. [heard]: the TV said how it stands since. */
    private class Call(val number: Long, val song: Long?, val play: Boolean?, var heard: Boolean = false, var outcome: Outcome = Outcome.OPEN)

    /** [WRONG]: told as such already. */
    private enum class Outcome { OPEN, DONE, WRONG, REPLACED }

    /** A call kept back: [go] sends it once it can go to the TV, and says whether it did. */
    private class Waiting(val call: Call, val go: () -> Boolean)

    private class Handed(val uid: Long, val call: Long)

    private var events: TvEvents? = null
    private var near = false

    /** A TV was picked, and that hasn't ended. */
    private var picked = false
    private var connected = false
    private var broken = false
    private var leaving = false

    /** The library ended the connection by itself, KJB's music still on the TV: to who listens it is broken, and this TV is looked for once the phone is on a network again. */
    private var missed = false

    /** The phone has been off its network since the connection broke. */
    private var away = false

    /** The TV [missed] is there again and gets its new connection. */
    private var coming = false

    /** Whether the music on the TV was to end with that. */
    private var stops = false

    /** From a tap on the cast sign till Google's list is open. */
    private var opening = false
    private var tappedAt = 0L

    /** When Google's card for the TV connected closed last. */
    private var closedAt: Long? = null
    private var brokeAt = 0L

    private var calls = 0L
    private var open = emptyList<Call>()
    private val answered: Long get() = open.firstOrNull()?.let { it.number - 1 } ?: calls
    private var handed = emptyMap<String, Handed>()

    /** A load was under way as the connection broke or was given up, and the TV hasn't said since what it plays. */
    private var adrift = false

    /** What came after a load not answered yet, in its order. */
    private var held = emptyList<Waiting>()

    /** Seeks to a song not begun yet, and removals till the TV has said which songs it has. */
    private var waiting = emptyList<Waiting>()

    /** Addresses the TV has given a number, or perhaps never got. */
    private var numbered = emptySet<String>()

    /** Cleared, and nothing loaded since: a song of KJB's that the TV begins all the same is stopped. */
    private var emptied = false
    private var stopping = false
    private var last: TvReport? = null

    /** The address [last] was told of, and the one last told as failed by the way the TV stood. */
    private var lastUrl: String? = null
    private var failedUrl: String? = null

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
            if (ready && !activity.isFinishing && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                tv.choose(activity, dark)
                timed("list of TVs open")
            }
            return ready
        } finally {
            opening = false
        }
    }

    private fun timed(what: String) = log("cast: $what, ${clock() - tappedAt} ms after the tap")

    override fun load(songs: List<TvSong>, positionMs: Long, play: Boolean): Long {
        overtake()
        emptied = false
        return call(songs.first().uid, play, waits = false) { call ->
            hand(songs, call)
            tv.load(songs, positionMs, play) { answered(call, it) }
        }
    }

    override fun append(songs: List<TvSong>): Long = call { call ->
        when {
            songs.isEmpty() -> ask(call)
            open.none { it.song != null && it.outcome == Outcome.DONE } && reportOf(tv.status()).doing == TvDoing.IDLE ->
                tv.post { answered(call, CastAnswer(CastStatusCodes.INVALID_REQUEST, code = "the TV has run out")) }
            else -> {
                hand(songs, call)
                tv.append(songs) { answered(call, it) }
            }
        }
    }

    override fun remove(uids: List<Long>): Long = call { call ->
        val urls = handed.filterValues { it.uid in uids }.keys
        await(call, WAIT_MS) { takeOut(call, urls) }
    }

    override fun seek(uid: Long, positionMs: Long): Long = call { call ->
        await(call, START_MS) {
            val status = tv.status()
            val url = current(status)
            when {
                // The load is answered, but the TV doesn't show its song yet.
                open.any { it.song != null && it.outcome == Outcome.DONE } -> false
                handed[url]?.uid != uid -> {
                    ask(call)
                    true
                }
                url != status?.content || status?.state == MediaStatus.PLAYER_STATE_LOADING -> false
                else -> {
                    tv.seek(positionMs) { answered(call, it) }
                    true
                }
            }
        }
    }

    override fun setPlaying(play: Boolean): Long = call(play = play) { call -> tv.setPlaying(play) { answered(call, it) } }

    override fun clear(): Long {
        overtake()
        if (up) emptied = true
        val number = call(send = ::stop)
        // A load that is never answered holds up nothing for good.
        tv.post(WAIT_MS) {
            val clear = held.firstOrNull { it.call.number == number } ?: return@post
            held = held - clear
            clear.go()
        }
        return number
    }

    override fun ask(): Long = call(waits = false, send = ::ask)

    override fun setVolume(volume: Float) = tv.setVolume(volume)

    override fun leave(stop: Boolean) {
        if (!picked || leaving) return
        // There is no connection to end.
        if (missed && !coming) return reset()
        leaving = true
        drop()
        stops = stop && ours
        tv.leave(stops)
    }

    /** What the TV plays is KJB's: a load cut off, whatever the TV still shows, or songs it got, unless it shows somebody else's. */
    private val ours: Boolean get() = adrift || handed.isNotEmpty() && !reportOf(tv.status()).theirs

    /** Whether the TV takes calls. */
    private val up: Boolean get() = connected && !broken && !leaving
    private val loading: Boolean get() = open.any { it.song != null && it.outcome == Outcome.OPEN }

    private fun call(song: Long? = null, play: Boolean? = null, waits: Boolean = true, send: (Call) -> Unit): Long {
        val call = Call(++calls, song, play)
        if (!up) {
            tv.post { events?.onRefused(call.number, unchanged = true, "not connected") }
            return call.number
        }
        val late = waits && loading
        open = open + call
        if (late) {
            held = held + Waiting(call) {
                send(call)
                true
            }
        } else {
            send(call)
        }
        return call.number
    }

    /** What hasn't gone to the TV yet is overtaken by a load or a clear, which takes all the TV has. */
    private fun overtake() {
        (held + waiting).forEach { it.call.outcome = Outcome.REPLACED }
        held = emptyList()
        waiting = emptyList()
    }

    /** The load is answered: what came after it goes out in its order, or, not [loaded], is refused, but for a clear. */
    private fun release(loaded: Boolean) {
        // Told of a refusal, the engine may load anew: what it asks for after that waits for that load.
        while (!loading) {
            val next = held.firstOrNull() ?: return
            held = held.drop(1)
            next.call.heard = false
            if (loaded || emptied) next.go() else wentWrong(next.call, CastAnswer(CastStatusCodes.INVALID_REQUEST, code = "the load failed"))
        }
    }

    /** Sends [call] by [go] now, or as soon as it can go; the wait has an end, told as a refusal. */
    private fun await(call: Call, ms: Long, go: () -> Boolean) {
        if (go()) return
        waiting = waiting + Waiting(call, go)
        tv.post(ms) {
            if (waiting.none { it.call === call }) return@post
            waiting = waiting.filterNot { it.call === call }
            wentWrong(call, CastAnswer(CastStatusCodes.TIMEOUT, code = "waited in vain"))
            ask(null)
        }
    }

    private fun goOn() {
        waiting = waiting.filterNot { next -> next.go().also { if (it) next.call.heard = false } }
    }

    /** Takes from the TV what KJB handed it, and nothing else; for [call], or because the TV began a song after a clear. */
    private fun stop(call: Call?) {
        val taken = open.any { it.song != null && it.outcome == Outcome.DONE }
        if (stopping || current(tv.status()) == null && !taken) return ask(call)
        stopping = true
        tv.clear {
            stopping = false
            if (call != null) answered(call, it)
        }
    }

    /** Asks the TV, for [call] or to hear it anew: its answer says how it stands, also when nothing changed. */
    private fun ask(call: Call?) = tv.ask { answer ->
        if (call != null) answered(call, answer)
        if (answer.status == CastStatusCodes.SUCCESS) onStatus()
    }

    private fun hand(songs: List<TvSong>, call: Call) {
        handed = handed + songs.associate { it.url to Handed(it.uid, call.number) }
    }

    private fun answered(call: Call, answer: CastAnswer) {
        if (call !in open || call.outcome != Outcome.OPEN) return
        // Of a call lost as the connection breaks nothing is told, and that it broke comes after this.
        if (answer.status == CastStatusCodes.DEVICE_CONNECTION_SUSPENDED && answer.code != LOST) {
            return tv.post(WAIT_MS) { answered(call, answer.copy(code = LOST)) }
        }
        val done = answer.status == CastStatusCodes.SUCCESS
        when {
            done -> call.outcome = Outcome.DONE
            answer.status in REPLACED || answer.error == MediaError.ERROR_TYPE_LOAD_CANCELLED -> {
                call.outcome = Outcome.REPLACED
                call.heard = false
            }
            else -> wentWrong(call, answer)
        }
        // What the TV shows may be from before the load: it is asked once more.
        val unseen = done && call.song != null && (handed[current(tv.status())]?.call ?: 0) < call.number
        if (unseen) call.heard = false
        if (call.song != null) release(loaded = done)
        if (settle()) {
            goOn()
            report()
        }
        if (unseen || call.outcome == Outcome.WRONG || call.outcome == Outcome.REPLACED && open.none { it.number > call.number && it.outcome in LIVE }) ask(null)
    }

    private fun wentWrong(call: Call, answer: CastAnswer) {
        call.outcome = Outcome.WRONG
        call.heard = false
        if (call.song != null && (answer.error in SONG_FAILURES || answer.error == null && answer.status == CastStatusCodes.MEDIA_ERROR)) {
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
    }

    /** The address of the song the TV is on, of those KJB handed it; between two songs that is the next one. */
    private fun current(status: CastStatus?): String? {
        if (status == null) return null
        val next = listOf(status.loading, status.after.takeIf { status.idle == MediaStatus.IDLE_REASON_FINISHED }).firstOrNull { it in handed }
        val between = status.state == MediaStatus.PLAYER_STATE_IDLE || status.state == MediaStatus.PLAYER_STATE_LOADING
        return next?.takeIf { between } ?: status.content?.takeIf { it in handed }
    }

    /** Lets go of the calls answered, in their order. Whether there were any. */
    private fun settle(): Boolean {
        val status = tv.status()
        val shown = handed[current(status)]?.call ?: 0
        fun settled(call: Call) = when (call.outcome) {
            // A song of an older hand-over is still what the TV showed before; one it no longer has, or somebody else's, is news.
            Outcome.DONE -> call.heard && (call.song == null || shown == 0L || shown >= call.number)
            Outcome.WRONG -> call.heard
            else -> false
        }
        val done = open.withIndex().takeWhile { (at, call) ->
            val later = open.drop(at + 1)
            // Another phone's call may have taken its place: then no later one of KJB's answers for it.
            settled(call) || call.outcome == Outcome.REPLACED && (later.any(::settled) || call.heard && later.none { it.outcome in LIVE })
        }.map { it.value }
        if (done.isEmpty()) return false
        open = open.drop(done.size)
        plays = done.lastOrNull { it.outcome == Outcome.DONE && it.play != null }?.play ?: plays
        done.lastOrNull { it.outcome == Outcome.DONE && it.song != null }?.let { load ->
            handed = handed.filterValues { it.call >= load.number }
            last = last?.takeIf { lastUrl in handed }
        }
        return true
    }

    /** Takes [urls] out once the TV has numbered them. One it no longer has is gone already, known once it has told all it has; the one it is on stays. */
    private fun takeOut(call: Call, urls: Set<String>): Boolean {
        val there = tv.items()
        val ids = there.entries.mapNotNull { (id, url) -> url?.let { it to id } }.toMap()
        numbered = numbered + ids.keys
        val status = tv.status()
        val all = there.isNotEmpty() && null !in there.values
        if (!urls.all { it in ids || it !in handed || all && it in numbered }) return false
        val on = if (status == null) setOfNotNull(lastUrl) else setOfNotNull(status.content, current(status))
        val out = (urls - on).mapNotNull(ids::get)
        if (out.isEmpty()) ask(call) else tv.remove(out) { answered(call, it) }
        return true
    }

    private fun report() {
        val status = tv.status()
        // The TV may stand idle for a failed song without an error of its own, or load the next one already: told first, as the report is of what follows.
        val broke = if (status?.idle == MediaStatus.IDLE_REASON_ERROR && status.content != failedUrl) handed[status.content] else null
        if (broke != null) {
            failedUrl = status?.content
            events?.onFailed(broke.uid, broke.call, "IDLE_REASON_ERROR")
        }
        val report = reportOf(status)
        last = report
        if (report.uid != null) lastUrl = current(status) ?: lastUrl
        events?.onReport(report)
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
        val url = current(status)
        val song = handed[url]
        val wanted = open.lastOrNull { it.play != null && it.outcome != Outcome.WRONG }?.play ?: plays
        val willPlay = doing == TvDoing.PLAYING || doing == TvDoing.LOADING && wanted
        val uid = song?.uid ?: last?.uid?.takeIf { doing == TvDoing.IDLE }
        return when {
            song != null && url != status.content -> TvReport(answered, TvDoing.LOADING, song.uid, null, willPlay = wanted)
            song == null && (status.content ?: status.loading) != null -> TvReport(answered, doing, null, null, willPlay = willPlay, theirs = true)
            else -> TvReport(
                answered = answered,
                doing = doing,
                uid = uid,
                // Idle, the TV has let go of the song and with it of the place.
                positionMs = if (doing == TvDoing.IDLE) last?.takeIf { url == null || url == lastUrl }?.positionMs else status.positionMs.coerceIn(0, DAY_MS),
                durationMs = status.durationMs.takeIf { it in 1..DAY_MS },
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
        if (!near) away = true
        if (missed && !coming) {
            if (near) look() else tv.search(false)
        }
    }

    override fun onSeen() = timed("first TV seen")

    override fun onClosed(card: Boolean) {
        if (card && connected && !missed) closedAt = clock()
    }

    override fun onStarting(name: String?, same: Boolean, own: Boolean) {
        if (missed && same && (own || !leaving)) {
            // Found, or picked in Google's list by the person. One found and given up since stays given up.
            coming = true
            return tv.search(false)
        }
        // Another TV, picked while on one.
        if (picked) end(asked = true)
        picked = true
        leaving = false
        timed("TV picked")
        events?.onConnecting(name)
    }

    override fun onStarted(name: String?, address: Inet4Address?) {
        // Left while it was still connecting, or before that; what plays there isn't KJB's, or nobody knows yet.
        if (leaving || !picked) return tv.leave(stop = false)
        if (missed) return onBack(name, address)
        picked = true
        connected = true
        timed("connected, ${if (address == null) "no IPv4 address" else "IPv4"}")
        events?.onConnected(name, address, back = false)
        ask(null)
    }

    override fun onBroken(reason: Int) {
        if (!picked) return
        log("cast: connection broke, $reason")
        lose()
    }

    private fun lose() {
        if (!broken) {
            away = !near
            brokeAt = clock()
        }
        broken = true
        // Perhaps the TV never got what was under way.
        numbered = numbered + handed.filterValues { song -> open.any { it.number == song.call } }.keys
        drop()
        events?.onBroken()
    }

    /** The TV plays on by itself: with the phone's Wi-Fi gone it is looked for once that is back, and with it still there the connection is over. */
    private fun miss() {
        missed = true
        coming = false
        lose()
        // Not from inside the library's own call: it may not be done with the TV yet.
        if (away) return tv.post { look() }
        // The library may know of the network's end a moment before the phone says so.
        tv.post(NETWORK_MS) { if (missed && !away && !coming) end(asked = false) }
    }

    private fun look() {
        if (!missed || !away || !near || coming) return
        log("cast: looking for the TV again")
        tv.search(true)
    }

    override fun onFound() {
        coming = true
        log("cast: the TV is there again, ${clock() - brokeAt} ms after the break")
    }

    override fun onBack(name: String?, address: Inet4Address?) {
        // Of an earlier run of KJB.
        if (!picked) return tv.leave(stop = false)
        // Given up while it was gone.
        if (leaving) return tv.leave(stops && ours)
        if (missed) tv.search(false)
        missed = false
        coming = false
        log("cast: connection back after ${clock() - brokeAt} ms")
        broken = false
        events?.onConnected(name, address, back = true)
        ask(null)
    }

    override fun onDevice(name: String?, address: Inet4Address?) {
        if (up) events?.onConnected(name, address, back = true)
    }

    override fun onEnded(status: Int, reason: Int) {
        if (!picked) return
        // The library says CASTING_STOPPED of a lost Wi-Fi too: only its own card has a Stop to tap. A list opened while the TV was still connecting stays open.
        val atCard = connected && (tv.card || closedAt?.let { clock() - it <= STOP_MS } == true)
        val asked = leaving || reason in BY_THE_PERSON || atCard && reason == CastReasonCodes.CASTING_STOPPED
        log("cast: ended, $status, reason $reason, asked $asked")
        if (missed && !leaving) {
            // Picked again by hand with the phone's Wi-Fi there all along: nothing is searched for, so nothing is left to wait for.
            if (coming && !away) return end(asked)
            // The new connection didn't come about: the break goes on.
            if (coming) tv.post(AGAIN_MS, ::look)
            coming = false
            return
        }
        if (!asked && connected && reason == CastReasonCodes.RECEIVER_APP_NOT_RUNNING) {
            // Another app took the TV over, or KJB's player there closed.
            leaving = true
            drop()
            events?.onReport(TvReport(calls, TvDoing.IDLE, null, null, theirs = true))
        } else if (!asked && connected && ours) {
            return miss()
        }
        end(asked)
    }

    /** Of the calls under way nothing more is told. */
    private fun drop() {
        adrift = adrift || open.any { it.song != null && it.outcome in LIVE }
        open = emptyList()
        held = emptyList()
        waiting = emptyList()
        stopping = false
    }

    private fun end(asked: Boolean) {
        reset()
        events?.onEnded(asked)
    }

    private fun reset() {
        if (missed) tv.search(false)
        missed = false
        away = false
        coming = false
        closedAt = null
        picked = false
        connected = false
        broken = false
        leaving = false
        drop()
        handed = emptyMap()
        numbered = emptySet()
        emptied = false
        adrift = false
        last = null
        lastUrl = null
        failedUrl = null
        plays = false
    }

    override fun onStatus() {
        if (!up) return
        adrift = false
        open.forEach { it.heard = true }
        settle()
        when (tv.status()?.state) {
            MediaStatus.PLAYER_STATE_PLAYING -> plays = true
            MediaStatus.PLAYER_STATE_PAUSED -> plays = false
        }
        goOn()
        report()
        // A load that landed after its clear.
        if (emptied && !stopping && held.isEmpty() && reportOf(tv.status()).let { it.uid != null && it.doing != TvDoing.IDLE }) stop(null)
    }

    override fun onItems() = goOn()

    override fun onError(error: String?, code: String) {
        if (error !in SONG_FAILURES || !up) return
        // Google's error names no song: it is the one the TV stands broken at. Otherwise it may be the one before or a later one.
        val status = tv.status()
        val load = open.lastOrNull { it.song != null }
        val song = when {
            load == null -> handed[status?.content].takeIf { status?.idle == MediaStatus.IDLE_REASON_ERROR }
            // The TV still shows the song before; a load not answered yet is told by its answer.
            load.outcome == Outcome.DONE && load.song != null -> Handed(load.song, load.number)
            else -> null
        }
        log("cast: the TV's error, $code, ${if (song == null) "of no song known" else "of a song of ${song.call}"}")
        if (song != null || load == null && last?.uid != null) events?.onFailed(song?.uid, song?.call, code)
        ask(null)
    }

    override fun onVolume(volume: Float?) {
        if (up) events?.onVolume(volume?.takeUnless(Float::isNaN)?.coerceIn(0f, 1f))
    }

    companion object {
        /** The longest a call is kept back, but for a seek, which has [START_MS], and one that a load holds up. */
        private const val WAIT_MS = 10_000L

        /** An end this soon after Google's card closed is its Stop: long enough for a slow TV's answer, too short for much else to end it. */
        private const val STOP_MS = 5_000L

        /** How long after the connection's end the phone may still say that its network is gone. */
        private const val NETWORK_MS = 2_000L

        /** After a try to connect that failed, till the next one. */
        private const val AGAIN_MS = 5_000L

        /** The longest place and length believed of a TV. */
        private const val DAY_MS = 86_400_000L
        private const val LOST = "lost with the connection"
        private var made: GoogleTv? = null

        /**
         * The one of this process, for the player's service and the screens alike: a tap must reach the one the service
         * listens to. Null on a phone that has no Google Play services ([canCast]). Making it starts nothing of Google's.
         */
        fun of(context: Context): GoogleTv? = made ?: context.applicationContext.takeIf(::canCast)?.let {
            val log = TvLog.of(it)::google
            GoogleTv(GoogleCast(it, log), SystemClock::elapsedRealtime, log)
        }?.also { made = it }

        /** A call that a later one took the place of: the later one's answer is its own. */
        private val REPLACED = setOf(CastStatusCodes.REPLACED, CastStatusCodes.CANCELED)

        /** Calls whose answer, or its effect, is still to come. */
        private val LIVE = setOf(Outcome.OPEN, Outcome.DONE)

        /** What says for sure that the TV did nothing; after anything else nobody knows. */
        private val UNCHANGED = setOf(
            CastStatusCodes.INVALID_REQUEST, CastStatusCodes.APPLICATION_NOT_RUNNING,
            CastStatusCodes.MESSAGE_TOO_LARGE, CastStatusCodes.MESSAGE_SEND_BUFFER_TOO_FULL,
        )
        private val UNCHANGED_ERRORS = setOf(MediaError.ERROR_TYPE_INVALID_REQUEST, MediaError.ERROR_TYPE_INVALID_PLAYER_STATE)
        private val SONG_FAILURES = setOf(MediaError.ERROR_TYPE_LOAD_FAILED, MediaError.ERROR_TYPE_ERROR)
        private val BY_THE_PERSON = setOf(CastReasonCodes.CASTING_ROUTE_CHANGED, CastReasonCodes.CAST_CANCELLED)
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
) {
    /** Never an address: a log or a test failure shows how the TV stands only. */
    override fun toString(): String = "CastStatus($state, $idle, $positionMs)"
}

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

    /** Whether it is the card for the TV connected: that alone has a Stop. */
    val card: Boolean
    fun choose(activity: ComponentActivity, dark: Boolean)

    /** Looks for the TV connected last till it is there or this is called with false; found, it is told ([CastTold.onFound]) and connected. */
    fun search(on: Boolean)
    fun load(songs: List<TvSong>, positionMs: Long, play: Boolean, answer: (CastAnswer) -> Unit)
    fun append(songs: List<TvSong>, answer: (CastAnswer) -> Unit)
    fun remove(ids: List<Int>, answer: (CastAnswer) -> Unit)
    fun clear(answer: (CastAnswer) -> Unit)
    fun seek(positionMs: Long, answer: (CastAnswer) -> Unit)
    fun setPlaying(play: Boolean, answer: (CastAnswer) -> Unit)
    fun ask(answer: (CastAnswer) -> Unit)
    fun status(): CastStatus?

    /** The addresses of the songs the TV has, by its own numbers; null for one it hasn't told: that is asked for, and [CastTold.onItems] follows. */
    fun items(): Map<Int, String?>
    fun setVolume(volume: Float)

    /** Its end comes later, never from inside this, also where the library had begun no connection. */
    fun leave(stop: Boolean)

    /** Runs [run] once this has returned, [delayMs] later. */
    fun post(delayMs: Long = 0, run: () -> Unit)
}

internal interface CastTold {
    /** Whether the phone is where a TV can be, on Wi-Fi or a cable, and Google Play services are ready. */
    fun onNear(near: Boolean)

    /** The first TV in Google's list. */
    fun onSeen()

    /** Google's list is closed, or its [card]. */
    fun onClosed(card: Boolean)

    /** The TV that [CastSide.search] was for: [onStarting] follows. */
    fun onFound()

    /** [same] is the TV connected last, [own] KJB's pick of it after [onFound]. */
    fun onStarting(name: String?, same: Boolean = false, own: Boolean = false)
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

    /** The one begun last: one before it gets no connection any more, and its end is no news. */
    private var latest: CastSession? = null
    private var dialog: Dialog? = null

    /** The TV connected last, as the router knows it: by this it is found again. */
    private var route: String? = null
    private var searching: MediaRouter.Callback? = null

    /** KJB picked the TV it searched for, and the library hasn't begun a connection since. */
    private var own = false

    /** Addresses by the TV's own numbers of its queue's songs. */
    private var addresses = emptyMap<Int, String>()

    internal val sessions = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {
            latest = session
            val own = own
            this@GoogleCast.own = false
            val picked = MediaRouter.getInstance(context).selectedRoute
            // Given up and unselected before the library began it.
            if (own && !picked.matchesSelector(selector)) return
            told?.onStarting(session.castDevice?.friendlyName, same = picked.id == route, own)
        }

        override fun onSessionStarted(session: CastSession, sessionId: String) {
            // Of a TV given up, another pick made since.
            if (latest != null && session !== latest) return
            addresses = emptyMap()
            route = MediaRouter.getInstance(context).selectedRoute.id
            attach(session)
            told?.onStarted(session.castDevice?.friendlyName, addressOf(session))
            tellVolume()
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) = ended(session, error)

        override fun onSessionSuspended(session: CastSession, reason: Int) {
            if (session === this@GoogleCast.session) told?.onBroken(reason)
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

        override fun onQueueStatusUpdated() = onStatusUpdated()

        override fun onMediaError(error: MediaError) {
            told?.onError(error.type, codeOf(error))
        }
    }

    private val queue = object : MediaQueue.Callback() {
        override fun itemsReloaded() {
            addresses = emptyMap()
            mediaQueueChanged()
        }

        override fun mediaQueueChanged() {
            told?.onItems()
        }

        override fun itemsUpdatedAtIndexes(indexes: IntArray) = mediaQueueChanged()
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
        // No longer asked for once they are ready.
        val ready = flow {
            var services = playServices(context)
            if (services != ConnectionResult.SUCCESS) {
                log("cast: Google Play services aren't ready, $services")
                emit(false)
                while (services != ConnectionResult.SUCCESS) {
                    delay(10_000)
                    services = playServices(context)
                }
                log("cast: Google Play services are ready")
            }
            emit(true)
        }
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures).launch {
            homeAddress(context.getSystemService(ConnectivityManager::class.java), onlyFrom = null, log)
                .combine(ready) { home, ready -> home != null && ready }
                .collect { told.onNear(it) }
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
    override val card get() = dialog is TvCard

    override fun choose(activity: ComponentActivity, dark: Boolean) {
        // DLNA TVs stand in the same list.
        val both = MediaRouteSelector.Builder(selector).addControlCategory(DLNA_CATEGORY).build()
        val shown = tvDialog(activity, dark, both.takeIf { session == null })
        val router = MediaRouter.getInstance(context)
        // For the log alone, and no search of its own: the list searches while it is open.
        val seen = object : MediaRouter.Callback() {
            override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
                router.removeCallback(this)
                told?.onSeen()
            }
        }
        val gone = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) shown.dismiss() }
        shown.setOnDismissListener {
            dialog = null
            router.removeCallback(seen)
            activity.lifecycle.removeObserver(gone)
            told?.onClosed(shown is TvCard)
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

    override fun search(on: Boolean) {
        val router = MediaRouter.getInstance(context)
        searching?.let(router::removeCallback)
        searching = null
        if (!on) return
        val look = object : MediaRouter.Callback() {
            override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = seen(router, route)
            override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = seen(router, route)
        }
        searching = look
        router.addCallback(selector, look, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        router.routes.toList().forEach { seen(router, it) }
    }

    private fun seen(router: MediaRouter, found: MediaRouter.RouteInfo) {
        if (searching == null || found.id != route || !found.isEnabled || !found.matchesSelector(selector)) return
        search(false)
        own = true
        told?.onFound()
        // Still picked from before, it would not be connected anew.
        if (found.isSelected) router.unselect(MediaRouter.UNSELECT_REASON_DISCONNECTED)
        found.select()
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

    override fun items(): Map<Int, String?> {
        val queue = session?.remoteMediaClient?.mediaQueue ?: return emptyMap()
        val ids = queue.itemIds
        ids.forEachIndexed { index, id -> if (id !in addresses) queue.getItemAtIndex(index, true)?.let(::learn) }
        return ids.associateWith(addresses::get)
    }

    private fun learn(item: MediaQueueItem) {
        val address = item.media?.contentId ?: return
        addresses = addresses + (item.itemId to address)
    }

    override fun setVolume(volume: Float) = device {
        if (volumeFixed()) return@device
        // It counts as 0, and the volume it had would be lost.
        if (volume == 0f && it.isMute) return@device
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
        val router = MediaRouter.getInstance(context)
        // Still connecting: there is no session yet to end, only the TV picked, and not the DLNA one picked since.
        if (session == null && (latest != null || router.selectedRoute.id == route) && !router.selectedRoute.supportsControlCategory(DLNA_CATEGORY)) router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
        // The TV found again got no session at all: the library has no end to tell.
        if (session == null && latest == null) told?.onEnded(CastStatusCodes.CANCELED, CastReasonCodes.CAST_CANCELLED)
    }

    override fun post(delayMs: Long, run: () -> Unit) {
        main.postDelayed(run, delayMs)
    }
}

/** What went wrong, for the log, in Google's own words alone: the TV may put any others there. */
internal fun codeOf(error: MediaError): String =
    listOf(error.type, error.reason).joinToString(" ") { word -> if (word == null || word in WORDS) "$word" else "OTHER_WORD" } + " ${error.detailedErrorCode}"

private val WORDS = setOf(
    MediaError.ERROR_TYPE_ERROR, MediaError.ERROR_TYPE_INVALID_PLAYER_STATE, MediaError.ERROR_TYPE_INVALID_REQUEST,
    MediaError.ERROR_TYPE_LOAD_CANCELLED, MediaError.ERROR_TYPE_LOAD_FAILED,
    MediaError.ERROR_REASON_APP_ERROR, MediaError.ERROR_REASON_AUTHENTICATION_EXPIRED, MediaError.ERROR_REASON_CONCURRENT_STREAM_LIMIT,
    MediaError.ERROR_REASON_CONTENT_ALREADY_PLAYING, MediaError.ERROR_REASON_CONTENT_FILTERED, MediaError.ERROR_REASON_DUPLICATE_REQUEST_ID,
    MediaError.ERROR_REASON_END_OF_QUEUE, MediaError.ERROR_REASON_GENERIC_LOAD_ERROR, MediaError.ERROR_REASON_INVALID_COMMAND,
    MediaError.ERROR_REASON_INVALID_MEDIA_SESSION_ID, MediaError.ERROR_REASON_INVALID_PARAMS, MediaError.ERROR_REASON_INVALID_REQUEST,
    MediaError.ERROR_REASON_LANGUAGE_NOT_SUPPORTED, MediaError.ERROR_REASON_NOT_AVAILABLE_IN_REGION, MediaError.ERROR_REASON_NOT_SUPPORTED,
    MediaError.ERROR_REASON_PARENTAL_CONTROL_RESTRICTED, MediaError.ERROR_REASON_PREMIUM_ACCOUNT_REQUIRED,
    MediaError.ERROR_REASON_SKIP_LIMIT_REACHED, MediaError.ERROR_REASON_VIDEO_DEVICE_REQUIRED,
)

/** Where the Cast TV of [route] is; null for any other route. */
private fun castAddress(route: MediaRouter.RouteInfo): String? = CastDevice.getFromBundle(route.extras)?.inetAddress?.hostAddress

/**
 * AndroidX's own list, with a line where Google's side has [notStarted], and one where a VPN may hide TVs. A TV that
 * [castAddress] knows as a Cast one stands once, as that.
 */
private class TvList(context: Context, private val scope: CoroutineScope, private val notStarted: Boolean, private val castAddress: (MediaRouter.RouteInfo) -> String?) : MediaRouteChooserDialog(context) {
    override fun onFilterRoutes(routes: MutableList<MediaRouter.RouteInfo>) {
        super.onFilterRoutes(routes)
        val cast = routes.mapNotNull(castAddress)
        routes.removeAll { it.extras?.getString(DLNA_ADDRESS) in cast }
    }

    private lateinit var lines: TvLines
    private lateinit var vpnLine: TextView
    private var vpn: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val castLine = tvLine(context, R.string.cast_not_started).apply { isVisible = notStarted }
        vpnLine = tvLine(context, R.string.cast_vpn).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val both = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(castLine)
            addView(vpnLine)
        }
        lines = TvLines(context).apply { addView(both) }
        // One column: the title, and below it what grows (mr_chooser_dialog.xml).
        (findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0) as? LinearLayout)?.addView(lines, 1)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        vpn = scope.launch {
            TvGraph.vpnHides.collect {
                // First, so that TalkBack hears of the line in it.
                lines.isVisible = it || notStarted
                vpnLine.isVisible = it
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        vpn?.cancel()
        TvGraph.vpnHides.value = false
    }
}

/** AndroidX's card of the TV connected, which says so while that one's volume can't be moved from the phone. */
private class TvCard(context: Context, private val scope: CoroutineScope) : MediaRouteControllerDialog(context) {
    private lateinit var lines: TvLines
    private lateinit var fixedLine: TextView
    private var fixed: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fixedLine = tvLine(context, R.string.cast_volume_fixed).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        lines = TvLines(context).apply { addView(fixedLine) }
        // One column: the TV's name, and below it its controls (mr_controller_material_dialog_b.xml).
        findViewById<ViewGroup>(androidx.mediarouter.R.id.mr_dialog_area)?.addView(lines, 1)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        fixed = scope.launch {
            TvGraph.tv.collectLatest { tv ->
                (tv?.state ?: flowOf(null)).collect { state ->
                    val stands = (state as? TvState.On)?.fixed != null
                    // First, so that TalkBack hears of the line in it.
                    lines.isVisible = stands
                    fixedLine.isVisible = stands
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        fixed?.cancel()
    }
}

/** [words] for a [TvLines], hidden at first. */
private fun tvLine(context: Context, words: Int) = TextView(context, null, 0, androidx.appcompat.R.style.TextAppearance_AppCompat_Body1).apply {
    setText(words)
    isVisible = false
    val side = (24 * resources.displayMetrics.density).roundToInt()
    setPadding(side, side / 2, side, side / 2)
}

/** KJB's own lines in the list and on a TV's card, which scroll where they would push the first TV, the OK of a search that found none, or the card's buttons out of sight. */
private class TvLines(context: Context) : ScrollView(context) {
    private var measuredFor = emptyList<Pair<View, Int>>()

    // What AndroidX shows below, and how high, changes without this being measured anew.
    private val again = ViewTreeObserver.OnGlobalLayoutListener { if (isVisible && measuredFor != below().map { it to it.height }) requestLayout() }

    init {
        isVisible = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalLayoutListener(again)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        viewTreeObserver.removeOnGlobalLayoutListener(again)
    }

    private fun below(): List<View> = (parent as? ViewGroup)?.run { children.drop(indexOfChild(this@TvLines) + 1).filter { it.isVisible }.toList() }.orEmpty()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val below = below()
        measuredFor = below.map { it to it.height }
        val needed = below.sumOf {
            // A ListView with no limit to its height measures one row.
            it.measure(widthMeasureSpec, MeasureSpec.UNSPECIFIED)
            it.measuredHeight + it.marginTop + it.marginBottom
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((MeasureSpec.getSize(heightMeasureSpec) - needed).coerceAtLeast(0), MeasureSpec.AT_MOST))
    }
}

/** Google's list of the TVs [selector] fits, which says so where Google's side has [notStarted], or without one its card for the TV connected. */
internal fun tvDialog(activity: ComponentActivity, dark: Boolean, selector: MediaRouteSelector?, notStarted: Boolean = false, castAddress: (MediaRouter.RouteInfo) -> String? = ::castAddress): Dialog {
    val themed = ContextThemeWrapper(activity, if (dark) androidx.appcompat.R.style.Theme_AppCompat else androidx.appcompat.R.style.Theme_AppCompat_Light)
    return if (selector == null) TvCard(themed, activity.lifecycleScope) else TvList(themed, activity.lifecycleScope, notStarted, castAddress).also { it.routeSelector = selector }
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
