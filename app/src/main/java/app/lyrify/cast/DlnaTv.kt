package app.lyrify.cast

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Socket
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * The phone on its Wi-Fi or cable: its own [address] there with the subnet's [prefix], and sockets that go by it, each for the
 * address it is given. Those and [bind] throw where there is no safe way to it. [vpn]: one is on, and may keep the TVs out of reach.
 */
class DlnaNet(val address: Inet4Address, val prefix: Int, val vpn: Boolean, val socket: (Inet4Address) -> Socket, val bind: (DatagramSocket) -> Unit)

/** What [DlnaTv] needs of the phone. */
interface DlnaSide {
    /** Where the phone is now; null on no Wi-Fi or cable. Not on the main thread. */
    fun net(): DlnaNet?

    /** The TVs that answer a search on [net], as they are found; it ends by itself. */
    fun search(net: DlnaNet): Flow<List<DlnaDevice>>

    /** Whether the phone is where a TV can be, and each change of it. By itself it says so once only: then a network that goes is known by the TV's silence alone. */
    fun near(): Flow<Boolean> = flow { emit(net() != null) }.flowOn(Dispatchers.IO)
}

/**
 * A TV with DLNA under KJB's TV engine: the queue stays on the phone, which hands it one song at a time. Such a TV tells
 * nothing by itself and has no word for why it stopped, so it is asked every second while it plays ([DlnaPlayer.see]), and one
 * command follows the other. It takes a song only to play it: paused before its start, or moved while it stands paused, a
 * song waits on the phone, and Play sends it. [scope] is on the main thread; [log] gets codes and times, never a name, a
 * title or an address.
 */
class DlnaTv(private val side: DlnaSide, private val scope: CoroutineScope, private val clock: () -> Long, private val log: (String) -> Unit) : TvPort {
    private class Handed(val song: TvSong, val call: Long)

    private var events: TvEvents? = null
    private val near = MutableStateFlow(false)
    private var nearing: Job? = null

    /** The TV picked, till that has ended; [player] tells it what to do. */
    private var device: DlnaDevice? = null
    private var player: DlnaPlayer? = null

    /** Its sockets are made on other threads. */
    @Volatile
    private var net: DlnaNet? = null
    private var connected = false
    private var broken = false
    private var leaving = false

    /** Whether the TV takes calls. */
    private val up: Boolean get() = connected && !broken && !leaving
    private var pickedAt = 0L
    private var brokeAt = 0L

    /** One command and its answers at a time, for every TV: one left is silent before the next one plays. */
    private val turn = Mutex()

    /** All that runs for the connection, and the part of it that a load or a clear overtakes. */
    private var session: Job = SupervisorJob(scope.coroutineContext[Job])
    private var pending: Job = SupervisorJob(session)
    private var looking: Job? = null

    /**
     * The song being sent as somebody wants to hear it, and the start under way for each TV. One that was given up by a pause,
     * a clear or a [leave] goes on by itself: only so can it stop a TV that says yes late. A newer one ends it.
     */
    private var begins: Handed? = null
    private var starts = emptyMap<DlnaPlace, Job>()
    private val starting: Job? get() = device?.let { starts[it.transport.control] }?.takeIf { it.isActive }

    /** The TV hasn't taken the song yet. After that a start only tells of it. */
    private val sending: Boolean get() = starting != null && !there

    /** The last Play or Pause and the last jump, overtaken by a newer one. */
    private var playing: Pair<Long, Job>? = null
    private var moving: Pair<Long, Job>? = null

    /** The look that waits its turn for whoever asks how the TV stands. Another may be under way: an answer has to be newer than its question. */
    private var asking: Job? = null

    /** Commands that wait for their [turn]: no look begins before them, as a slow TV may need ten seconds for one. */
    private var ordered = 0

    private var calls = 0L

    /** Calls not answered yet, the oldest first. */
    private var open = emptyList<Long>()
    private val answered: Long get() = open.firstOrNull()?.let { it - 1 } ?: calls

    /** Counts what was asked of the TV: how it stood before that is no news any more. */
    private var change = 0

    /** The songs handed over and not over yet, the one the TV is on first; and the one that ended, with none after it. */
    private var list = emptyList<Handed>()
    private var over: Handed? = null

    /** The ends of all addresses handed over on this connection: by these the TV's song is known as KJB's. */
    private var ends = emptySet<String>()

    /** The song the TV was given last, whole; whether it has the first one at its place, playing or paused; and whether it was seen playing it. */
    private var sent: Handed? = null
    private var there = false
    private var begun = false

    /** The TV has called the song by its address: any other one is another song. */
    private var named = false

    /** The song that was sent once more, as the TV played another one of KJB's in its place. */
    private var resent: Handed? = null
    private var startedAt = 0L

    /** The TV may play something of KJB's. */
    private var mine = false

    /** Whether music is wanted, by the last call for it or what somebody did at the TV since. */
    private var plays = false

    /** Cleared, and nothing loaded since. */
    private var emptied = false
    private var theirs = false
    private var others = 0
    private var doing = TvDoing.IDLE
        set(now) {
            waitsFrom = if (now == TvDoing.LOADING) waitsFrom ?: (clock() + SLOW_MS) else null
            trouble = null
            field = now
        }
    private var idle: TvIdle? = null

    /** Why the song stands though nobody paused it, for as long as it does. */
    private var trouble: TvTrouble? = null

    /**
     * From when on the engine hears of the song that loads as of [waitsForYes]. After [SLOW_MS], as how long a slow TV has is
     * decided here; and at once for the next song of the queue. No TV goes on to that by itself, as the engine takes a
     * loading one to do: it would keep back a pause till the song sounds.
     */
    private var waitsFrom: Long? = null
    private val waits: Boolean get() = _waitsForYes.value || plays && waitsFrom?.let { clock() >= it } == true
    private var toldWaits = false

    /** Where the song was at [placeAt]. */
    private var place = 0L
    private var placeAt = 0L

    /** When a start was given up, or the TV was last stopped: a song of KJB's that begins just after is nobody's wish. */
    private var cutAt: Long? = null
    private var stoppedAt: Long? = null
    private val late: Boolean get() = cutAt?.let { clock() - it < LATE_MS } == true || stoppedAt?.let { clock() - it < SETTLE_MS } == true

    /** Since when the TV gives no answer. */
    private var silentFrom: Long? = null

    /** Connected, or back after a break, and not looked at since. */
    private var unseen = false

    /** The TV has taken a song on this connection. */
    private var agreed = false
    private val _waitsForYes = MutableStateFlow(false)

    /**
     * The TV has been given its first song for [YES_MS] and hasn't taken it: it may be asking on its screen whether the phone
     * may play there. The engine hears of it as a song that stands paused and will play, so that its own wait for a song's
     * start doesn't end while somebody looks for the remote.
     */
    val waitsForYes: StateFlow<Boolean> = _waitsForYes.asStateFlow()

    /** The volume the TV told last, up to [DlnaDevice.loudest]; the one asked for last; how many keys in a row it hasn't followed; and whether it is taken as fixed. */
    private var loudness: Int? = null
    private var wished = 0
    private var unmoved = 0
    private var fixed = false
    private var louder: Job? = null

    /** Whether the TV is muted, as it said last; and how often in a row it failed to say: after [MUTE_TRIES] it isn't asked again on this connection. */
    private var muted = false
    private var muteMisses = 0

    /** It still says that it is muted, so the phone shows 0. Of a TV that no longer tells, [muted] is only for the next key to end. */
    private val silent get() = muted && muteMisses < MUTE_TRIES

    /** Why a look got no volume or no mute, as the log knows it: each reason once a pick. */
    private var saidWhy = emptySet<String>()

    /** An end the TV's [player] told, till [look] sees to it: it tells each one once, whoever asked. */
    private var told: DlnaEnd? = null

    override fun listen(events: TvEvents?) {
        this.events = events
        nearing?.cancel()
        if (events == null) return
        events.onNear(near.value)
        nearing = scope.launch { side.near().collect(::onNear) }
        leave(stop = true)
    }

    private fun onNear(near: Boolean) {
        if (near == this.near.value) return
        this.near.value = near
        events?.onNear(near)
        if (!near) lose()
    }

    /** The person picked [device] in the list. The TV connected before is left, its music ended. */
    fun connect(device: DlnaDevice) {
        val was = this.device
        if (was != null && !leaving && broken && was.isLike(device)) return again(device)
        if (up && was?.isAlso(device) == true) return
        if (was != null) {
            if (!leaving) letGo(stop = true)
            end(asked = true)
        }
        this.device = device
        pickedAt = clock()
        log("cast: TV picked")
        events?.onConnecting(device.name)
        work {
            val answers = withTimeoutOrNull(CONNECT_MS) {
                while (!reach(device)) delay(LOOK_MS)
                true
            }
            if (answers == null) {
                log("cast: no connection, ${clock() - pickedAt} ms after the pick")
                return@work end(asked = false)
            }
            log("cast: connected, ${clock() - pickedAt} ms after the pick")
            connected = true
            unseen = true
            fixed = !device.hasVolume
            events?.onConnected(device.name, device.address, back = false)
            attend()
            if (fixed && up) events?.onVolume(null)
        }
    }

    /** Whether [device] answers; [player] is its own then. One that is where it was keeps the player it has, which knows the song. */
    private suspend fun reach(device: DlnaDevice): Boolean {
        val net = withContext(Dispatchers.IO) { side.net() } ?: return false
        this.net = net
        val same = player?.takeIf { this.device?.transport?.control == device.transport.control }
        val player = same ?: DlnaPlayer(DlnaHttp { checkNotNull(this.net).socket(it) }, device, clock, log)
        if (turn.withLock { see(player) } == null) return false
        if (same == null) {
            there = false
            sent = null
        }
        this.player = player
        return true
    }

    override fun load(songs: List<TvSong>, positionMs: Long, play: Boolean): Long {
        if (up) {
            overtake()
            cut()
        }
        return call { number ->
            change++
            unseen = false
            emptied = false
            theirs = false
            others = 0
            hand(songs, number)
            there = false
            plays = play
            doing = if (play) TvDoing.LOADING else TvDoing.PAUSED
            idle = null
            over = null
            put(positionMs)
            if (play) begin(number) else inTurn { if (quiet()) answer(number) else refuse(number, unchanged = false, NOT_SILENT) }
        }
    }

    override fun append(songs: List<TvSong>): Long = call { number ->
        val ranOut = list.isEmpty()
        if (!ranOut) hand(songs, number, list)
        later {
            if (ranOut) refuse(number, unchanged = true, "the TV has run out") else answer(number)
        }
    }

    override fun remove(uids: List<Long>): Long = call { number ->
        list = list.take(1) + list.drop(1).filterNot { it.song.uid in uids }
        later { answer(number) }
    }

    override fun seek(uid: Long, positionMs: Long): Long = call { number ->
        change++
        overtake(moving)
        moving = number to inTurn(wait = true) {
            when {
                list.firstOrNull()?.song?.uid != uid -> answer(number)
                // Some play on by themselves when they are moved while paused: Play sends the song to its new place.
                !there || !plays -> {
                    there = false
                    put(positionMs)
                    // The pause after it may have answered it, with the place before.
                    if (number in open) answer(number) else report()
                }
                device?.jumps != true -> refuse(number, unchanged = true, "NO_JUMPS")
                else -> try {
                    val on = insist { player().seek(positionMs) }
                    put(positionMs)
                    if (on) return@inTurn answer(number)
                    // Over meanwhile.
                    there = false
                    doing = TvDoing.LOADING
                    begin(number)
                } catch (e: IOException) {
                    refuse(number, unchanged = true, codeOf(e))
                }
            }
        }
    }

    override fun setPlaying(play: Boolean): Long = call { number ->
        change++
        plays = play && list.isNotEmpty()
        overtake(playing)
        playing = number to when {
            list.isEmpty() || play && begins != null -> later { answer(number) }
            play -> inTurn { goOn(number) }
            sending -> {
                giveUp()
                doing = TvDoing.PAUSED
                // The load given up: the song waits on the phone.
                open = open.filter { it >= number }
                work(pending) {
                    answer(number)
                    say { whole { player().pause() } }
                }
            }
            else -> inTurn { pause(number) }
        }
    }

    override fun clear(): Long {
        if (up) overtake()
        return call { number ->
            change++
            unseen = false
            list = emptyList()
            over = null
            val sending = sending
            there = false
            plays = false
            emptied = true
            doing = TvDoing.IDLE
            idle = null
            if (sending) {
                giveUp()
                work(pending) {
                    say { whole { player().stop() } }
                    answer(number)
                }
            } else {
                inTurn { if (quiet()) answer(number) else refuse(number, unchanged = false, NOT_SILENT) }
            }
        }
    }

    override fun ask(): Long = call { number ->
        val look = asking?.takeIf { it.isActive } ?: work(pending) {
            // A start may take half a minute, and how it stands is known.
            if (starting != null) return@work
            while (!turn.withLock { if (ordered > 0) false else { asking = null; look() } }) delay(LOOK_MS)
        }.also { asking = it }
        work(pending) {
            look.join()
            answer(number)
        }
    }

    override fun setVolume(volume: Float) {
        val device = device ?: return
        if (!up || fixed) return
        louder?.cancel()
        // Not in turn: the keys work while a song loads.
        louder = work {
            val exact = volume * device.loudest
            val was = loudness
            val mute = muted
            // A step smaller than one of the TV's own is one of them all the same.
            val wanted = exact.roundToInt().let { if (it == was && abs(exact - it) > 0.1f) it + (exact - it).sign.toInt() else it }
                // Up from the 0 that the phone shows.
                .coerceAtLeast(if (silent && volume > 0) 1 else 0)
            wished = wanted
            unmoved = if (wanted == was) 0 else unmoved + 1
            val from = clock()
            var heard: Int? = null
            var sounds = false
            var refused = false
            val answers = try {
                try {
                    player().setVolume(wanted)
                } catch (e: IOException) {
                    if (!mute || !e.isNo) throw e
                    refused = true
                }
                // After the volume, or it would sound as loud as before for a moment.
                if (volume > 0 && mute && device.unmutes) {
                    try {
                        player().unmute()
                        sounds = true
                    } catch (_: IOException) {
                        // Still muted, which says nothing of its volume.
                    }
                }
                delay(VOLUME_MS)
                heard = player().volume()
                while (heard != wanted && clock() - from < STILL_MS) {
                    delay(LOOK_MS)
                    heard = player().volume()
                }
                true
            } catch (e: IOException) {
                e.isNo
            }
            log("cast: volume $wanted sent, ${heard ?: "none"} heard, of ${device.loudest}")
            val now = heard ?: was
            // Not before the number is known: the next key would take the one from the mute for the TV's own.
            if (sounds && heard != null || volume > 0 && muteMisses == MUTE_TRIES) muted = false
            // A TV still muted may say 0 whatever it does, and a number that comes back with the sound doesn't follow the keys.
            if (if (mute) !sounds && !refused || now == wanted else now != was) unmoved = 0
            // Without an answer too: the phone shows the number asked for.
            if (unmoved < 2 || !answers) return@work now?.let(::tellVolume) ?: Unit
            log("cast: the volume doesn't move, taken as fixed")
            fixed = true
            loudness = now
            events?.onVolume(null)
        }
    }

    override fun leave(stop: Boolean) {
        val left = device ?: return
        if (leaving) return
        letGo(stop)
        leaving = true
        later { if (leaving && device === left) end(asked = true) }
    }

    /** Nothing more is asked of the TV but, with [stop], to end the music of KJB's. */
    private fun letGo(stop: Boolean) {
        drop()
        val player = player?.takeIf { stop && mine && !theirs } ?: return cut()
        mine = false
        val silencing = scope.launch {
            turn.withLock {
                withTimeoutOrNull(LEFT_MS) {
                    while (true) {
                        try {
                            if (silence(player) { player.stop() }) break
                        } catch (_: IOException) {
                            delay(LOOK_MS)
                        }
                    }
                }
            }
        }
        scope.launch {
            delay(STOP_MS)
            while (device == null && silencing.isActive) delay(SOON_MS)
            silencing.cancel()
        }
    }

    private fun end(asked: Boolean) {
        drop()
        device = null
        player = null
        told = null
        connected = false
        broken = false
        leaving = false
        list = emptyList()
        over = null
        ends = emptySet()
        sent = null
        resent = null
        there = false
        mine = false
        plays = false
        emptied = false
        theirs = false
        others = 0
        doing = TvDoing.IDLE
        idle = null
        cutAt = null
        stoppedAt = null
        silentFrom = null
        unseen = false
        agreed = false
        loudness = null
        wished = 0
        unmoved = 0
        fixed = false
        muted = false
        muteMisses = 0
        saidWhy = emptySet()
        log("cast: the connection ended, asked $asked")
        events?.onEnded(asked)
    }

    /** Of the calls under way nothing more is told. */
    private fun drop() {
        session.cancel()
        session = SupervisorJob(scope.coroutineContext[Job])
        overtake()
    }

    // The calls

    private fun call(run: (Long) -> Unit): Long {
        val number = ++calls
        if (up) {
            open = open + number
            run(number)
        } else {
            later { events?.onRefused(number, unchanged = true, "not connected") }
        }
        return number
    }

    /** What hasn't been answered yet is overtaken by a load or a clear, which takes all the TV has. */
    private fun overtake() {
        giveUp()
        pending.cancel()
        pending = SupervisorJob(session)
        open = emptyList()
    }

    /** Nobody wants the song any more that is being sent: its start says so to the TV itself. */
    private fun giveUp() {
        if (starting != null) cutAt = clock()
        begins = null
        _waitsForYes.value = false
    }

    /** For another song, for which nobody waits till the TV has answered the last one. */
    private fun cut() {
        starting?.cancel()
    }

    /** By a newer call of the same kind. */
    private fun overtake(older: Pair<Long, Job>?) {
        older?.second?.cancel()
        open = open - setOfNotNull(older?.first)
    }

    private fun answer(call: Long) {
        if (call !in open) return
        open = open - call
        report()
    }

    private fun refuse(call: Long, unchanged: Boolean, code: String) {
        if (call !in open) return
        open = open - call
        log("cast: call $call refused, unchanged $unchanged, $code")
        events?.onRefused(call, unchanged, code)
        report()
    }

    private fun hand(songs: List<TvSong>, call: Long, after: List<Handed> = emptyList()) {
        list = after + songs.map { Handed(it, call) }
        ends = ends + songs.map { it.url.substringAfterLast('/') }
    }

    /** [run] for as long as the connection holds, never from inside the call that begins it. */
    private fun work(parent: Job = session, run: suspend CoroutineScope.() -> Unit): Job = CoroutineScope(scope.coroutineContext + parent).launch {
        yield()
        run()
    }

    private fun later(run: () -> Unit): Job = scope.launch {
        yield()
        run()
    }

    /** [run] once those before it are done, with [wait] a song's start too, unless a load or a clear overtakes it. */
    private fun inTurn(wait: Boolean = false, run: suspend CoroutineScope.() -> Unit): Job = work(pending) {
        while (wait && begins != null) delay(SOON_MS)
        first { run() }
    }

    /** [run] in its [turn], before any look that waits. */
    private suspend fun first(run: suspend () -> Unit) {
        ordered++
        try {
            turn.lock()
        } finally {
            ordered--
        }
        try {
            run()
        } finally {
            turn.unlock()
        }
    }

    /** Ends whoever still asks something of a TV that was left. */
    private fun player(): DlnaPlayer = player ?: throw CancellationException("the TV was left")

    /** Says [command], whatever the TV answers. */
    private suspend fun say(command: suspend () -> Unit) {
        try {
            command()
        } catch (_: IOException) {
            // A start under way is given up all the same.
        }
    }

    /** [command], a Pause or a Stop, isn't cut off by a newer load, whose start waits a while for the answer: it might land on the new song instead. */
    private suspend fun whole(command: suspend () -> Unit) = CoroutineScope(scope.coroutineContext + session).async(start = CoroutineStart.UNDISPATCHED) { command() }.await()

    /** What [tell] says, asked again while the TV gives no answer at all; [IOException] when it says no. */
    private suspend fun <T> insist(tell: suspend () -> T): T {
        while (true) {
            val from = clock()
            try {
                return tell().also { silentFrom = null }
            } catch (e: IOException) {
                if (e.isNo) throw e
                silent(from)
            }
            delay(LOOK_MS)
        }
    }

    /** No answer to what was asked at [from]; one that gives none for [GONE_MS] is gone, which ends whoever asks. */
    private suspend fun silent(from: Long) {
        val since = silentFrom ?: from
        silentFrom = since
        if (clock() - since >= GONE_MS) {
            told = DlnaEnd.LOST
            lose()
        }
        currentCoroutineContext().ensureActive()
    }

    // A song's start, its pause and its end

    /** Sends the first song to the TV, playing from its place; for [call], or as its turn has come. */
    private fun begin(call: Long? = null) {
        val next = list.first()
        val to = checkNotNull(device).transport.control
        cut()
        if (call != null) waitsFrom = clock() + SLOW_MS
        begins = next
        starts = starts.filterValues { it.isActive } + (to to scope.launch {
            yield()
            if (call != null) {
                first { quiet() }
                answer(call)
            }
            send(next, player ?: return@launch)
        })
    }

    private suspend fun CoroutineScope.send(next: Handed, player: DlnaPlayer) {
        val waits = if (agreed) null else launch {
            delay(YES_MS)
            if (begins !== next) return@launch
            log("cast: the TV hasn't taken its first song, ${YES_MS} ms")
            _waitsForYes.value = true
            report()
        }
        val failure = try {
            take(next, player)
        } finally {
            waits?.cancel()
        }
        if (begins !== next) {
            // Given up, on this connection still: a pause may have come just as the TV said yes.
            if (this@DlnaTv.player === player && begins == null) {
                cutAt = clock()
                first { quiet() }
            }
            return
        }
        _waitsForYes.value = false
        if (failure != null) {
            fail(next, failure)
        } else {
            begins = null
            silentFrom = null
            agreed = true
            sent = next
            there = true
            startedAt = clock()
            // The TV has the newest song now: whatever plays is no late start.
            cutAt = null
            stoppedAt = null
            put(place)
            doing = TvDoing.LOADING
            report()
        }
        attend()
    }

    /** Has the TV play [next] from its place, for as long as that is wanted; what it says instead, null once it has taken it. */
    private suspend fun take(next: Handed, player: DlnaPlayer): String? {
        var refusals = 0
        var unanswered = 0
        // Asked right before each start: whoever stopped the music meanwhile wins.
        while (begins === next) {
            mine = true
            begun = false
            named = false
            told = null
            sent = null
            try {
                player.start(next.song, place)
                return null
            } catch (e: IOException) {
                if (begins !== next) return null
                if (e.isNo) {
                    if ((e as? DlnaFailure)?.code != NOT_NOW || ++refusals == NOT_NOW_TIMES) return codeOf(e)
                } else {
                    val from = clock()
                    // It answers, but not to this: the song is too much for it, or nobody has said yes yet, for which it is asked again.
                    if (see(player) == null) silent(from) else if (agreed || ++unanswered == YES_TIMES) return "NO_ANSWER"
                }
            }
            delay(LOOK_MS)
        }
        return null
    }

    /** The song [failed] can't be played there: it is told, and the TV stands. */
    private suspend fun fail(failed: Handed, code: String) {
        log("cast: load ${failed.call} failed, $code")
        try {
            mine = !silence()
        } catch (_: IOException) {
            // The looks say when it is gone.
        }
        currentCoroutineContext().ensureActive()
        if (list.firstOrNull() !== failed) return
        begins = null
        stand(TvIdle.FAILED)
        events?.onFailed(failed.song.uid, failed.call, code)
        report()
    }

    /**
     * The song waits where it is, shown as paused: nothing more is sent. Play sends it anew, and one that somebody plays
     * with the TV's remote is taken up again ([mind]), which it couldn't be if it were told as stopped. It may sound all the
     * same, so it is stopped once the TV is left or gets another one.
     */
    private fun stay(why: TvTrouble? = null) {
        put(here)
        there = false
        plays = false
        doing = TvDoing.PAUSED
        trouble = why
    }

    /** With no song to go on to by itself. */
    private fun stand(why: TvIdle) {
        put(here)
        over = list.firstOrNull() ?: over
        list = emptyList()
        there = false
        plays = false
        doing = TvDoing.IDLE
        idle = why
    }

    /** The first song played to its end: the next one's turn, if there is one and nothing broke meanwhile. */
    private fun next(afterBreak: Boolean) {
        mine = false
        if (afterBreak || list.size == 1) {
            lengthMs?.let(::put)
            // What comes next the engine knows, and whether it was paused since.
            return stand(TvIdle.FINISHED)
        }
        list = list.drop(1)
        there = false
        put(0)
        doing = if (plays) TvDoing.LOADING else TvDoing.PAUSED
        if (plays) waitsFrom = clock()
        val was = change
        report()
        if (was == change && plays) begin()
    }

    private suspend fun goOn(call: Long) {
        val on = there && try {
            insist { player().play() } && until { it.state == PLAYING || it.state == TRANSITIONING }
        } catch (_: IOException) {
            false
        }
        if (on) {
            look()
            answer(call)
            return attend()
        }
        // A TV that forgot the song in a long pause, or has none: it is sent anew.
        there = false
        doing = TvDoing.LOADING
        begin(call)
    }

    /** Whatever the TV says to a pause, no music of KJB's goes on: what can't be paused is stopped, and Play sends it anew. */
    private suspend fun pause(call: Long) {
        if (there) {
            put(here)
            if (device?.pauses == true) {
                try {
                    insist { whole { player().pause() } }
                    until { it.state !in ALOUD }
                } catch (_: IOException) {
                    // Stopped below.
                }
            }
            doing = TvDoing.PAUSED
            there = see()?.state == PAUSED
        }
        val silent = there || quiet()
        plays = false
        if (list.isNotEmpty()) doing = TvDoing.PAUSED
        if (silent) return answer(call)
        there = true
        plays = true
        refuse(call, unchanged = false, NOT_SILENT)
    }

    /** Whether the TV says within [SETTLE_MS] what is [so]. */
    private suspend fun until(so: (DlnaLook) -> Boolean): Boolean {
        val from = clock()
        while (true) {
            if (see()?.let(so) == true) return true
            if (clock() - from >= SETTLE_MS) return false
            delay(SOON_MS)
        }
    }

    /** No music of KJB's on the TV any more, or at least an answer of it; false when it plays on. */
    private suspend fun quiet(): Boolean {
        if (!mine) {
            insist { see() ?: throw IOException() }
            return true
        }
        val silent = insist { silence() }
        mine = !silent
        stoppedAt = clock()
        return silent
    }

    /** Stops the TV and sees to it that it did: some refuse it while they load. */
    private suspend fun silence(player: DlnaPlayer = player(), stop: suspend () -> Unit = { whole { player.stop() } }): Boolean {
        repeat(SILENT_LOOKS) {
            try {
                if (it % 4 == 0) stop()
            } catch (e: IOException) {
                if (!e.isNo) throw e
            }
            if ((see(player) ?: throw IOException()).state !in ALOUD) return true
            delay(SOON_MS)
        }
        return false
    }

    // How the TV stands

    /** What the TV says, null when it gives no answer. */
    private suspend fun see(player: DlnaPlayer = player()): DlnaLook? {
        val (look, end) = player.see()
        if (end != null) told = end
        return look
    }

    /** Asks the TV how it stands, now and from now on. */
    private fun attend() {
        looking?.cancel()
        if (!up) return
        looking = work {
            var heardAt: Long? = null
            while (true) {
                turn.withLock { if (ordered == 0) look() }
                if (heardAt?.let { clock() - it >= VOLUME_LOOK_MS } != false) {
                    heardAt = clock()
                    hearVolume()
                }
                delay(if (doing == TvDoing.PLAYING || doing == TvDoing.LOADING || late) LOOK_MS else REST_MS)
            }
        }
    }

    /** One look at the TV, told where it brings news. False when it gave no answer. In its [turn] only. */
    private suspend fun look(): Boolean {
        if (starting != null) {
            if (waits || toldWaits) report()
            return true
        }
        val from = clock()
        val was = change
        val look = see()
        if (look == null) {
            silent(from)
            return false
        }
        silentFrom = null
        // Asked for something else meanwhile: this is from before that.
        if (was != change) return true
        val back = unseen
        unseen = false
        val before = stands()
        val at = here
        val end = told
        told = null
        if (look.url?.let(::isFirst) == true) named = true
        if (there) follow(look, end, back) else mind(look, end, back)
        // Back, but without the song: nothing sounds till it has been sent anew.
        if (back && !there && plays && list.isNotEmpty()) doing = TvDoing.LOADING
        if (was == change && (back || before != stands() || waits || toldWaits || abs(here - at) > OFF_MS)) report()
        // A start the break cut short. In a turn of its own: whoever asked how it stands hears that first, and may have paused it meanwhile.
        if (back) inTurn { if (!there && plays && list.isNotEmpty() && begins == null) begin() }
        return true
    }

    private fun stands(): List<Any?> = listOf(doing, idle, trouble, theirs, plays, over, list.firstOrNull())

    /** The TV has the song: [look] is how that goes, and [end] what is to come of it. [back]: seen for the first time after a break. */
    private suspend fun follow(look: DlnaLook, end: DlnaEnd?, back: Boolean) {
        val at = here
        val now = player().place?.takeIf { end != null || look.state == PLAYING || look.state == PAUSED } ?: at
        // Told in whole seconds: behind by little it isn't.
        put(if (end != null || now > at || at - now > OFF_MS) now else at)
        val own = look.state == PLAYING && look.url?.let(::isOwn) == true
        val before = own && !isFirst(look.url)
        when {
            // A load that was overtaken, carried out late: once, as a TV may also be wrong about what it plays.
            before && resent !== list.first() -> if (end == DlnaEnd.TAKEN || clock() - startedAt > SETTLE_MS) {
                resent = list.first()
                there = false
                doing = TvDoing.LOADING
                begin()
            }
            end == null || end == DlnaEnd.BACK || end == DlnaEnd.LOST && own -> goesOn(look)
            end == DlnaEnd.NEXT -> {
                val ended = list.first()
                // Some play it again by themselves, or say that they play on.
                if (look.state !in DlnaLook.STOPPED) quiet()
                if (list.firstOrNull() === ended) next(back)
            }
            end == DlnaEnd.TAKEN && !before -> taken(look)
            end == DlnaEnd.STOPPED || end == DlnaEnd.LOST -> stay()
            else -> {
                log("cast: the song stands, $end")
                stay(if (end == DlnaEnd.UNTOLD) TvTrouble.NO_END else TvTrouble.TV_STOPPED)
            }
        }
    }

    private fun goesOn(look: DlnaLook) {
        if (look.state == PLAYING) begun = true
        doing = when {
            look.state == PLAYING -> TvDoing.PLAYING
            // Some stand paused or stopped for a moment as they begin.
            begun && look.state in DlnaLook.STOPPED -> return
            look.state == PAUSED && (begun || clock() - startedAt > SETTLE_MS) -> TvDoing.PAUSED
            else -> TvDoing.LOADING
        }
        if (doing == TvDoing.PLAYING) plays = true
        if (doing == TvDoing.PAUSED) plays = false
    }

    /** The TV isn't to play anything of KJB's: [look] is what it does. */
    private suspend fun mind(look: DlnaLook, end: DlnaEnd?, back: Boolean) {
        if (look.state != PLAYING) {
            others = 0
            if (theirs && look.state in DlnaLook.STOPPED) {
                theirs = false
                doing = TvDoing.IDLE
            }
            return
        }
        val url = look.url
        val own = url?.let(::isOwn)
        when {
            own != false && late || own == true && emptied -> {
                mine = true
                quiet()
            }
            // Play on the TV's remote, for the song that waits.
            own == true && isFirst(url) && sent === list.first() -> if (end == DlnaEnd.BACK) {
                there = true
                begun = true
                mine = true
                others = 0
                put(player().place ?: here)
                plays = true
                doing = TvDoing.PLAYING
            } else if (trouble != TvTrouble.NO_END) {
                // Its player doesn't follow it any more, after KJB's own Stop or a move in a pause.
                plays = true
                doing = TvDoing.LOADING
                begin()
            }
            // Of KJB's, or it may be: then it is KJB's to stop.
            own == true || agreed && (own == null && list.isNotEmpty() || trouble != null && !named) -> mine = true
            // What it played before KJB's first song there goes on till that.
            agreed && (++others >= 2 || back) -> taken(look)
        }
    }

    /** Something else plays there: what KJB had there is gone. */
    private fun taken(look: DlnaLook) {
        list = emptyList()
        over = null
        there = false
        mine = false
        plays = false
        theirs = true
        idle = null
        doing = if (look.state == PLAYING) TvDoing.PLAYING else TvDoing.IDLE
    }

    private fun isOwn(url: String): Boolean = ends.any { url.contains(it, ignoreCase = true) }

    private fun isFirst(url: String): Boolean = list.firstOrNull()?.song?.url?.substringAfterLast('/')?.let { url.contains(it, ignoreCase = true) } == true

    private val lengthMs: Long? get() = (list.firstOrNull() ?: over)?.song?.durationMs

    /** Where the song is now; a break without a look carries it on by [AHEAD_MS] only. */
    private val here: Long get() = if (doing == TvDoing.PLAYING) (place + minOf(clock() - placeAt, AHEAD_MS)).coerceAtMost(maxOf(place, lengthMs ?: Long.MAX_VALUE)) else place

    private fun put(positionMs: Long) {
        place = positionMs
        placeAt = clock()
    }

    private fun report() {
        if (!up) return
        val on = list.firstOrNull() ?: over
        toldWaits = waits
        events?.onReport(
            if (theirs) {
                TvReport(answered, doing, null, null, theirs = true)
            } else {
                TvReport(
                    answered = answered,
                    doing = if (waits) TvDoing.PAUSED else doing,
                    uid = on?.song?.uid,
                    positionMs = on?.let { here },
                    durationMs = lengthMs,
                    idle = idle,
                    willPlay = waits || doing == TvDoing.PLAYING || doing == TvDoing.LOADING && plays,
                    trouble = trouble,
                )
            },
        )
    }

    private suspend fun hearVolume() {
        val key = louder
        if (device?.hasVolume != true || key?.isActive == true) return
        val now = try {
            player().volume()
        } catch (e: IOException) {
            val why = codeOf(e)
            if (why !in saidWhy) log("cast: the TV tells no volume, $why")
            saidWhy += why
            return
        }
        var mute = muted
        var misses = muteMisses
        if (device?.tellsMute == true && misses < MUTE_TRIES) {
            try {
                mute = player().muted()
                misses = 0
            } catch (e: IOException) {
                val why = "cast: the TV tells no mute, ${codeOf(e)}"
                if (why !in saidWhy) log(why)
                saidWhy += why
                misses = if (e.isNo) MUTE_TRIES else misses + 1
            }
        }
        // A key pressed since has the newer number.
        if (louder !== key) return
        if (mute != muted) log("cast: the TV's mute is $mute")
        val before = silent
        muted = mute
        muteMisses = misses
        if (now == loudness && silent == before) return
        // What the number does while the TV is muted, or as that ends, is no proof that it follows the keys.
        val unproven = silent || before
        if (fixed && unproven) return
        log("cast: the TV's volume is $now of ${device?.loudest}")
        // Moved with the TV's own remote, unless it went where the last key wanted it, or some way there.
        if (fixed && loudness?.let { now in minOf(it, wished)..maxOf(it, wished) } != true) {
            loudness = now
            return
        }
        if (!unproven) {
            // Late, but it follows.
            fixed = false
            unmoved = 0
        }
        tellVolume(now)
    }

    private fun tellVolume(now: Int) {
        loudness = now
        events?.onVolume(if (silent) 0f else (now.toFloat() / checkNotNull(device).loudest).coerceIn(0f, 1f))
    }

    // A break

    /** The TV gives no answer any more, or the phone's network is gone: it is looked for till it is back or left. */
    private fun lose() {
        if (!up) return
        log("cast: connection broke")
        brokeAt = clock()
        // A load the engine never heard of again is made anew by it.
        if (list.firstOrNull()?.call in open) {
            list = emptyList()
            plays = false
            doing = TvDoing.IDLE
        }
        broken = true
        unseen = true
        silentFrom = null
        drop()
        cut()
        events?.onBroken()
        if (broken && !leaving) work { search() }
    }

    private suspend fun search() {
        log("cast: looking for the TV again")
        while (true) {
            near.first { it }
            val was = device ?: return
            val found = withContext(Dispatchers.IO) { side.net() }?.let { net -> side.search(net).mapNotNull { it.again(was) }.firstOrNull() }
            if (found != null && reach(found)) return back(found)
            delay(LOOK_MS)
        }
    }

    /** Picked by hand in the break. */
    private fun again(device: DlnaDevice) {
        drop()
        work { if (reach(device)) back(device) else search() }
    }

    private fun back(device: DlnaDevice) {
        log("cast: connection back after ${clock() - brokeAt} ms")
        this.device = device
        broken = false
        muted = silent
        muteMisses = 0
        events?.onConnected(device.name, device.address, back = true)
        attend()
        // Back by itself or picked again in the break: its card may be a new one, and a look tells only a number that changed.
        if (up && !fixed) loudness?.let(::tellVolume)
    }

    private companion object {
        /** How often the TV is asked how it stands: while it plays or may begin late, and while it is silent. */
        const val LOOK_MS = 1_000L
        const val REST_MS = 3_000L

        /** How often while it is to do something at once, and how long it may take to. */
        const val SOON_MS = 250L
        const val SETTLE_MS = 5_000L

        /** The longest try to connect, and to silence a TV that was left: with another one picked, and with none. */
        const val CONNECT_MS = 15_000L
        const val STOP_MS = 5_000L
        const val LEFT_MS = 15_000L
        const val SILENT_LOOKS = 16
        const val GONE_MS = 15_000L

        /** The first song not taken after this: the TV may be asking on its screen. */
        const val YES_MS = 3_000L
        const val YES_TIMES = 3

        /** A song that loads for this long is told as a wait: well within the engine's own [START_MS] for a TV that says all by itself. */
        const val SLOW_MS = 10_000L

        /** So long after a start was given up the TV may still begin that song: longer than it waits for a yes. */
        const val LATE_MS = 40_000L

        const val AHEAD_MS = 10_000L

        /** Less than this is no other place. */
        const val OFF_MS = 2_000L
        const val VOLUME_MS = 500L

        /** After two keys not followed, a volume that still stands this long after the last one is fixed. */
        const val STILL_MS = 3_000L
        const val VOLUME_LOOK_MS = 5_000L
        const val MUTE_TRIES = 2

        /** UPnP's "transition not available": the song still loads. */
        const val NOT_NOW = 701
        const val NOT_NOW_TIMES = 5
        const val NOT_SILENT = "NOT_SILENT"
        const val PLAYING = "PLAYING"
        const val PAUSED = "PAUSED_PLAYBACK"
        const val TRANSITIONING = "TRANSITIONING"
        val ALOUD = setOf(PLAYING, TRANSITIONING)

        /** The TV itself said no, or KJB meanwhile; anything else is no answer. */
        val IOException.isNo: Boolean get() = this is DlnaFailure && why in setOf(DlnaWhy.REFUSED, DlnaWhy.STATUS, DlnaWhy.NO_SERVICE, DlnaWhy.GIVEN_UP)

        /** As TvLog takes a code. */
        fun codeOf(e: IOException): String = "DLNA_${e.inShort}"
    }
}
