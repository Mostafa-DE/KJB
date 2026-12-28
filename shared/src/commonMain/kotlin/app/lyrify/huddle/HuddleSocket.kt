@file:kotlin.jvm.JvmName("HuddleSocketShared")
@file:OptIn(ExperimentalAtomicApi::class)

package app.lyrify.huddle

import app.lyrify.ConcurrentMap
import app.lyrify.backup.JsonFields.flag
import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.backup.JsonFields.long
import app.lyrify.backup.JsonFields.text
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okio.utf8Size
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndIncrement

/**
 * How long [HuddleSocket] waits for each thing (KJB 4.2 spec 1.4), shorter in tests: the socket's ping ([pingMs], 0 for
 * none; only the port reads it, as the port sends the pings: OkHttpSockets(pingMs) on Android), a reconnect's first step
 * and its most ([stepMs], [maxStepMs]), how long a socket stays open before its steps start over ([steadyMs]), the window
 * in which 3 failed opens fall back to the held read ([failWindowMs]) and how long that lasts ([fallbackMs]), how long
 * the socket stays after KJB leaves ([lingerMs]), and how long a frame's answer and the server's `ready` are waited for
 * ([answerMs], [readyMs]).
 */
data class SocketTimes(
    val pingMs: Long = 20_000,
    val stepMs: Long = 1_000,
    val maxStepMs: Long = 30_000,
    val steadyMs: Long = 60_000,
    val failWindowMs: Long = 2 * 60_000L,
    val fallbackMs: Long = 5 * 60_000L,
    val lingerMs: Long = 60_000,
    val answerMs: Long = 15_000,
    val readyMs: Long = 10_000,
)

/** One socket a [SocketPort] opened. */
interface SocketLink {
    /**
     * [text] queued as a frame, never suspending (HuddleSocket sends under its lock); false only when closed or past 16 MiB
     * queued, and past 16 MiB it also closes the socket (1001, as OkHttp does), so HuddleSocket reconnects.
     */
    fun send(text: String): Boolean

    /** Closes it with [code] once what is queued went. */
    fun close(code: Int)

    /** Drops it at once, what is queued with it. */
    fun cancel()
}

/** A socket's events, each with the [SocketLink] it is of, on the port's own threads. */
interface SocketEvents {
    fun opened(link: SocketLink)

    fun text(link: SocketLink, text: String)

    /** The server closes with [code] and [reason]. */
    fun closing(link: SocketLink, code: Int, reason: String)

    /**
     * The socket failed, also when the connection dropped after this side's own close, or its upgrade was answered [status]
     * (with its Retry-After header, [retryAfter]); null without an answer.
     */
    fun failed(link: SocketLink, status: Int?, retryAfter: String?)
}

/** WebSockets under [HuddleSocket] (design 5.4): each phone's own. */
fun interface SocketPort {
    /** A socket to [url] with [headers] and [subprotocol], opening by itself, its events to [events]. */
    fun open(url: String, headers: Map<String, String>, subprotocol: String, events: SocketEvents): SocketLink
}

/**
 * A [SocketLink]'s frames before its socket takes them, for a port whose socket keeps no queue like OkHttp's but takes a
 * frame only as it can send it (design 5.4, A4 6.3): [offer] never suspends, and refuses only when closed or when the
 * frame would put more than 16 MiB of UTF-8 in it, which also closes it with 1001, as OkHttp's send does; [drain] hands
 * each frame on in order, then the close's code.
 */
internal class SendQueue {
    private val lock = SynchronizedObject()
    private val frames = Channel<String>(Channel.UNLIMITED)

    /** UTF-8 bytes in [frames], under [lock]. */
    private var queued = 0L
    private var code: Int? = null
    private var cancelled = false

    fun offer(text: String): Boolean = synchronized(lock) {
        val size = text.utf8Size()
        if (queued + size > MAX_QUEUED_BYTES) {
            close(HuddleSocket.GOING_AWAY)
            return@synchronized false
        }
        frames.trySend(text).isSuccess.also { if (it) queued += size }
    }

    /** No frame is queued after this; [code] goes once what is queued went, and the first close's code stays. */
    fun close(code: Int): Unit = synchronized(lock) {
        if (this.code != null || cancelled) return@synchronized
        this.code = code
        frames.close()
    }

    /** What is queued is dropped and the rest refused: [drain] ends with no close. */
    fun cancel(): Unit = synchronized(lock) {
        cancelled = true
        frames.close()
    }

    /** Each frame to [send], in order, as the socket takes it, then the close's code; null once cancelled. */
    suspend fun drain(send: suspend (String) -> Unit): Int? {
        for (text in frames) {
            if (synchronized(lock) { cancelled }) return null
            send(text)
            synchronized(lock) { queued -= text.utf8Size() }
        }
        return synchronized(lock) { code.takeUnless { cancelled } }
    }

    private companion object {
        /** OkHttp's bound on a socket's queue (RealWebSocket.MAX_QUEUE_SIZE). */
        const val MAX_QUEUED_BYTES = 16L * 1024 * 1024
    }
}

/**
 * Huddle's live link to its server (KJB 4.2 spec 1, huddle-server/API.md "Sockets"): one WebSocket at [url], subprotocol
 * `kjb.huddle.v1`, JSON text frames, open while [open] holds it (KJB in front, a live Camp: Huddle.syncWhileInFront) and
 * closed [SocketTimes.lingerMs] after [close].
 *
 * - The mailboxes go only in frames, never the address: the `hello` names the boxes [inbox] asks, each after where this
 *   phone got to, and the server pushes each message the moment it lands. A `msgs` with more, or a `wake`, is read on at
 *   once. What came waits here until Huddle's next read says it kept it, so one it could not keep is handed again; while
 *   [inbox] answers none (KJB left, the socket closed or coming back) Huddle reads it beside its HTTP read ([waiting]).
 * - [send], [ack] and [serverClock] go as frames with a request number, their answers read as HTTP's; none within
 *   [SocketTimes.answerMs] is no answer.
 * - A socket dropped comes back by itself after `random(0.5, 1) * min(30 s, 1 s * 2^n)` ([backoffMs]), `n` the drops in
 *   a row, started over once one stayed open a minute; at once on a network change ([networkChanged]); after a 4429 its
 *   `retryAfter` at least. Its `hello` resumes after what it already got.
 * - It falls back to the held HTTP read (every call answers null, so Huddle asks by HTTP) after 3 failed opens in 2
 *   minutes, or at once when the server has no sockets (an upgrade answered 404, 403 or 426, or a close 4426), and is
 *   tried again [SocketTimes.fallbackMs] later.
 *
 * Every call answers null while the socket is not open, so the caller goes by HTTP. The log gets frame names, close codes,
 * statuses and counts only, never a mailbox or what a message holds.
 */
class HuddleSocket(
    private val url: String,
    private val userAgent: String,
    private val scope: CoroutineScope,
    private val sockets: SocketPort,
    private val clock: () -> Long,
    /** The phone's clock in nanos (KJB's: since boot, deep sleep counted): around a reading of the server's clock, and for the failed opens' window. */
    private val ticks: () -> Long,
    private val log: (String) -> Unit = {},
    /** A reconnect step's random part, from 0 to 1. */
    private val jitter: () -> Double,
    private val times: SocketTimes = SocketTimes(),
    /** Told the server's clock by its `ready` and each `msgs`. */
    private val time: ServerTime = ServerTime(ticks),
) {
    /** Everything below, from the coroutines and from the port's threads. */
    private val lock = SynchronizedObject()

    /** Counted at each change a waiting [inbox] looks at: news, the socket gone or closed, a fallback. */
    private val changes = MutableStateFlow(0L)

    private val _lingered = MutableStateFlow(0L)

    /**
     * Counted at each play that came while the socket lingers ([close]): no read is held, so Huddle keeps it at once, never
     * only here in memory, where a process Android ends would lose it (and an older server let it go as it pushed it).
     */
    val lingered: StateFlow<Long> = _lingered.asStateFlow()

    private val _held = MutableStateFlow(false)

    /** [wanted], as it changes. */
    val held: StateFlow<Boolean> = _held.asStateFlow()

    /**
     * Held open: between [open] and [close]. Set under [lock]; once false (KJB left) Huddle holds no HTTP read either, as
     * it would not see a play this link took (Grok review, c2fix round 3).
     */
    var wanted: Boolean
        get() = _held.value
        private set(on) {
            _held.value = on
        }

    /** The socket open or opening; null between sockets. */
    private var socket: SocketLink? = null

    /**
     * The socket let go (KJB left a minute ago, or the network changed) until its own close or failure: the server may have
     * pushed a play into it before it heard, so its `msgs` are still read (D12).
     */
    private var leaving: SocketLink? = null

    /** This socket's `hello` went; the server said `ready` to it, and `synced` once its replay was through. */
    private var greeted = false
    private var ready = false
    private var synced = false

    /** The boxes the hello named, in [inbox]'s order. */
    private var boxes: List<String> = emptyList()

    /** By box: the newest seq this link got, where its next read or hello starts. */
    private val cursor = HashMap<String, Long>()

    /** By box: the newest seq Huddle kept, as its reads say: what came up to it is never taken again. */
    private val kept = HashMap<String, Long>()

    /** By box: what came and Huddle has not kept yet ([inbox], [waiting]). */
    private val news = HashMap<String, MutableList<Posted>>()

    /** Boxes read with a `read` frame whose `msgs` has not come yet. */
    private val reading = HashSet<String>()

    /** Drops in a row since a socket stayed open [SocketTimes.steadyMs]: the next reconnect's step. */
    private var drops = 0

    /** When each recent open failed ([ticks]), within [SocketTimes.failWindowMs]. */
    private val failedOpens = ArrayDeque<Long>()

    /** Fallen back to the held HTTP read until the socket is tried again; [retrying] while that try is under way. */
    private var fellBack = false
    private var retrying = false
    private var reconnect: Job? = null
    private var steady: Job? = null
    private var linger: Job? = null
    private var readyWait: Job? = null

    /**
     * By frame and kind ("send now", "clock"...), no frame before this time (wall-clock millis): the server answered it
     * rate_limited with a retryAfter, as HuddleClient keeps its endpoints quiet.
     */
    private val quietUntil = HashMap<String, Long>()

    /** The frames waiting for their answer, by request number. */
    private val answers = ConcurrentMap<Long, CompletableDeferred<JsonObject>>()
    private val requests = AtomicLong(0)

    /** KJB is in front, or a Camp is live: the socket opens (once it knows its boxes) and stays. */
    fun open() {
        synchronized(lock) {
            linger?.cancel()
            wanted = true
            connect()
        }
    }

    /** KJB left and no Camp is live: the socket closes [SocketTimes.lingerMs] later, unless [open] comes first. */
    fun close() {
        synchronized(lock) {
            wanted = false
            linger?.cancel()
            linger = scope.launch {
                delay(times.lingerMs)
                synchronized(lock) {
                    if (wanted) return@launch
                    reconnect?.cancel()
                    val closing = socket ?: return@launch
                    log("huddle: socket closed")
                    gone()
                    leaving = closing
                    closing.close(NORMAL)
                }
            }
        }
    }

    /**
     * The phone's network changed: the socket opens again at once on the new one, an open socket left behind (its
     * failure then is no drop), one waiting to come back no longer waiting.
     */
    fun networkChanged() {
        synchronized(lock) {
            if (!wanted || fellBack) return
            socket?.let { left ->
                log("huddle: socket moved to a new network")
                gone()
                leaving = left
                left.cancel()
            }
            reconnect?.cancel()
            connect()
        }
    }

    /**
     * What waits in [boxes] after [after] (by box, the newest seq Huddle kept), held up to [waitMs] until something comes;
     * empty when nothing did. Null when the socket is not open, has fallen back, or waits to come back (the caller reads by
     * HTTP), and, for a read that does not wait, while its replay is not through.
     */
    suspend fun inbox(boxes: List<String>, after: Map<String, Long>, waitMs: Long): Map<String, List<Posted>>? {
        val asked = boxes.distinct()
        if (asked.isEmpty() || asked.size > BOXES_MAX) return null
        // The socket the read is held on, when ready: once it drops, the read answers none and Huddle asks by HTTP.
        val held = synchronized(lock) {
            if (!wanted || fellBack || (socket == null && reconnect?.isActive == true)) return null
            // Not waiting: only a socket whose replay is through.
            val caughtUp = ready && synced && reading.isEmpty() && asked.toSet() == this.boxes.toSet()
            if (waitMs <= 0 && !caughtUp) return null
            watch(asked, after)
            socket?.takeIf { ready }
        }
        if (waitMs > 0) {
            withTimeoutOrNull(waitMs) {
                changes.first { synchronized(lock) { fellBack || (!wanted && socket == null) || (held != null && socket !== held) || asked.any { !news[it].isNullOrEmpty() } } }
            }
        }
        synchronized(lock) {
            if (fellBack || (held != null && socket !== held && asked.all { news[it].isNullOrEmpty() })) return null
            // Kept here until Huddle's next read says it kept them ([watch]).
            return asked.mapNotNull { box -> news[box]?.sortedBy { it.seq }?.takeIf { it.isNotEmpty() }?.let { box to it } }.toMap()
        }
    }

    /**
     * What came on this link for [boxes] and Huddle has not kept yet ([after], by box, the newest seq it kept), for a read
     * by HTTP while [inbox] answers none (KJB left, the socket closed or coming back): a play an older server let go as it
     * pushed it is only here (council c2, Grok). What Huddle kept goes.
     */
    fun waiting(boxes: List<String>, after: Map<String, Long>): Map<String, List<Posted>> = synchronized(lock) {
        boxes.distinct().mapNotNull { box ->
            after[box]?.let { from -> news[box]?.removeAll { it.seq <= from } }
            news[box]?.sortedBy { it.seq }?.takeIf { it.isNotEmpty() }?.let { box to it }
        }.toMap()
    }

    /** Posts [data] of [kind] in [box], as `messages/send` (with [wake], the friend's phone is woken); null when not open. */
    suspend fun send(box: String, kind: Kind, data: String, wake: String?): PostAnswer? {
        val answer = ask(
            "$SEND ${kind.name.lowercase()}",
            buildMap {
                put(TYPE, JsonPrimitive(SEND))
                put(MAILBOX, JsonPrimitive(box))
                put(KIND, JsonPrimitive(kind.name.lowercase()))
                put(DATA, JsonPrimitive(data))
                wake?.let { put(WAKE, JsonPrimitive(it)) }
            },
        ) ?: return null
        return when (answer.text(TYPE)) {
            SENT -> if (answer.text(WAKE) == GONE) PostAnswer.WAKE_GONE else PostAnswer.POSTED
            // As HTTP's 400, 409, 413 and 415: the same send would fail again soon. A rate or a full store is no answer for now.
            ERROR -> if (answer.text(ERROR) in REFUSALS) PostAnswer.REFUSED else PostAnswer.NO_ANSWER
            else -> PostAnswer.NO_ANSWER
        }
    }

    /** Deletes each box's messages up to its seq, as `messages/ack`; false without the server's yes, null when not open. */
    suspend fun ack(upTo: Map<String, Long>): Boolean? {
        if (upTo.size > BOXES_MAX) return null
        val acks = JsonArray(upTo.map { (box, last) -> JsonObject(mapOf(MAILBOX to JsonPrimitive(box), UP_TO to JsonPrimitive(last.toString()))) })
        return ask(ACK, mapOf(TYPE to JsonPrimitive(ACK), ACKS to acks))?.let { it.text(TYPE) == ACKED }
    }

    /** One reading of the server's clock (a `clock` frame), this phone's clock ([ticks]) around it; null when not open or not answered. */
    suspend fun serverClock(): ClockSample? {
        val sent = ticks()
        val answer = ask(CLOCK, mapOf(TYPE to JsonPrimitive(CLOCK))) ?: return null
        val back = ticks()
        val now = (answer[NOW] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return null
        return ClockSample(sent, now, back).takeIf { answer.text(TYPE) == CLOCK }
    }

    /**
     * Sends [fields] as a frame with a request number and waits for its answer: a frame of no type when none came within
     * [SocketTimes.answerMs] or the socket went, or at once while the server keeps frames of its [quiet] name waiting
     * ([quietUntil]); null when the socket is not ready (the caller goes by HTTP).
     */
    private suspend fun ask(quiet: String, fields: Map<String, JsonElement>): JsonObject? {
        val r = requests.fetchAndIncrement()
        val answer = CompletableDeferred<JsonObject>()
        synchronized(lock) {
            val open = socket?.takeIf { ready } ?: return null
            val left = (quietUntil[quiet] ?: 0L) - clock()
            if (left > 0) {
                log("huddle: socket $quiet not asked (retry_after, ${(left + 999) / 1_000} s left)")
                return UNANSWERED
            }
            answers[r] = answer
            if (!open.send(JsonObject(fields + (REQUEST to JsonPrimitive(r))).toString())) answer.complete(UNANSWERED)
        }
        val answered = try {
            withTimeoutOrNull(times.answerMs) { answer.await() } ?: UNANSWERED
        } finally {
            answers.remove(r)
        }
        answered.long(RETRY_AFTER_KEY)?.takeIf { it > 0 && answered.text(TYPE) == ERROR }?.let { seconds ->
            synchronized(lock) { quietUntil[quiet] = clock() + minOf(seconds, MAX_QUIET_S) * 1_000 }
        }
        return answered
    }

    /**
     * Under [lock]: [asked] are the boxes now, each after Huddle's cursor in [after]: what Huddle kept goes, what it did not
     * stays to be handed again; a socket not open yet opens, one open with other boxes is told the new ones.
     */
    private fun watch(asked: List<String>, after: Map<String, Long>) {
        val changed = asked.toSet() != boxes.toSet()
        for (box in boxes - asked.toSet()) {
            cursor -= box
            kept -= box
            news -= box
            reading -= box
        }
        boxes = asked
        for (box in asked) {
            val from = after[box] ?: continue
            kept[box] = from
            if ((cursor[box] ?: -1) < from) cursor[box] = from
            news[box]?.removeAll { it.seq <= from }
        }
        val open = socket
        if (open == null) {
            connect()
        } else if (changed && greeted) {
            open.send(JsonObject(mapOf(TYPE to JsonPrimitive(BOXES), BOXES to named())).toString())
        }
    }

    /** Under [lock]: the boxes as a hello or a `boxes` frame names them, each after this link's cursor. */
    private fun named(): JsonArray = JsonArray(
        boxes.map { box -> JsonObject(listOfNotNull(MAILBOX to JsonPrimitive(box), cursor[box]?.let { AFTER to JsonPrimitive(it.toString()) }).toMap()) },
    )

    /**
     * Under [lock]: reads [box] on after this link's cursor (more waits there, a wake, or Huddle did not keep it); before
     * the hello, the hello asks it so.
     */
    private fun read(box: String) {
        val open = socket?.takeIf { greeted } ?: return
        reading += box
        open.send(JsonObject(listOfNotNull(TYPE to JsonPrimitive(READ), MAILBOX to JsonPrimitive(box), cursor[box]?.let { AFTER to JsonPrimitive(it.toString()) }).toMap()).toString())
    }

    /** Under [lock]: opens a socket when one is wanted, knows its boxes, and is not waiting to come back or fallen back. */
    private fun connect() {
        if (!wanted || socket != null || fellBack || boxes.isEmpty() || reconnect?.isActive == true) return
        socket = sockets.open(url, mapOf(USER_AGENT to userAgent), PROTOCOL, Listener())
    }

    /** Under [lock]: the socket is gone (closed or dropped): what waited for it is answered and told. */
    private fun gone() {
        socket = null
        greeted = false
        ready = false
        synced = false
        reading.clear()
        readyWait?.cancel()
        steady?.cancel()
        answers.values.forEach { it.complete(UNANSWERED) }
        changes.update { it + 1 }
    }

    /**
     * [dropped] went (a close with [code], or a failure with the upgrade's [status]): reconnects after its step, or after
     * [retryAfterMs] when the server asked for that; falls back when the server has no sockets, or after 3 failed opens.
     */
    private fun dropped(dropped: SocketLink, code: Int?, status: Int?, retryAfterMs: Long) {
        synchronized(lock) {
            if (dropped === leaving) leaving = null
            if (dropped !== socket) return
            val opened = ready
            gone()
            if (!wanted) return
            val failedOpen = !opened && failedOpens.let { recent ->
                val now = ticks()
                recent.addLast(now)
                while (now - recent.first() > times.failWindowMs * 1_000_000) recent.removeFirst()
                recent.size >= FAILED_OPENS_MAX
            }
            if (code == UNKNOWN_VERSION || status in NO_SOCKETS || failedOpen || (!opened && retrying)) {
                log("huddle: socket fell back to held reads (${status ?: code ?: "failed_opens"}), next try in ${times.fallbackMs / 1_000} s")
                fellBack = true
                retrying = false
                failedOpens.clear()
                scope.launch {
                    delay(times.fallbackMs)
                    synchronized(lock) {
                        fellBack = false
                        retrying = true
                        connect()
                    }
                }
                return
            }
            // A deploy's close comes back at once, the new server up, when it is the first drop since a socket stayed open
            // steadyMs; one sooner waits its step as any drop, so a server that says ready and closes so is not asked again
            // and again (council c2).
            val wait = if (code == GOING_AWAY && drops == 0) 0 else maxOf(backoffMs(drops, jitter(), times), retryAfterMs)
            drops++
            log("huddle: socket dropped (${code ?: status ?: "no_answer"}), next try in ${wait / 1_000} s")
            reconnect = scope.launch {
                delay(wait)
                synchronized(lock) {
                    reconnect = null
                    connect()
                }
            }
        }
    }

    /** One socket's events, read only while it is the socket ([socket]), and its `msgs` while it is [leaving]. */
    private inner class Listener : SocketEvents {
        override fun opened(link: SocketLink) {
            synchronized(lock) {
                if (link !== socket) return
                greeted = true
                // It acknowledges plays (D12), so the server keeps each until then and never lets one go at a pong.
                link.send(
                    JsonObject(mapOf(TYPE to JsonPrimitive(HELLO), VERSION to JsonPrimitive(1), BOXES to named(), APP to JsonPrimitive(userAgent.take(APP_MAX)), ACKS to JsonArray(listOf(JsonPrimitive(PLAYS))))).toString(),
                )
                // A server that opens but never says ready is a failed open.
                readyWait = scope.launch {
                    delay(times.readyMs)
                    // Under the lock: a ready that came meanwhile keeps the socket.
                    synchronized(lock) {
                        if (link !== socket || ready) return@launch
                        link.cancel()
                        dropped(link, null, null, 0)
                    }
                }
            }
        }

        override fun text(link: SocketLink, text: String) {
            // Not JSON: passed over, as a frame of a type this KJB does not know.
            val frame = jsonObject(text) ?: return
            synchronized(lock) {
                if (link !== socket && (link !== leaving || frame.text(TYPE) != MSGS)) return
                when (frame.text(TYPE)) {
                    READY -> {
                        time.heard(frame.long(NOW))
                        ready = true
                        retrying = false
                        failedOpens.clear()
                        readyWait?.cancel()
                        steady = scope.launch {
                            delay(times.steadyMs)
                            synchronized(lock) { drops = 0 }
                        }
                    }
                    MSGS -> {
                        val box = frame.text(MAILBOX) ?: return
                        // Read on or not, a box let go meanwhile is not waited for; one the leaving link hands answers no read.
                        if (link === socket) reading -= box
                        if (box !in boxes) return
                        val serverNow = frame.long(NOW).also(time::heard)
                        val came = news.getOrPut(box) { ArrayList() }
                        var plays = false
                        for (message in (frame[MESSAGES] as? JsonArray).orEmpty()) {
                            val one = message as? JsonObject ?: continue
                            val seq = one.text(ID)?.toLongOrNull() ?: continue
                            val data = one.text(DATA) ?: continue
                            // Once each, and never what Huddle has: a box read again brings some twice.
                            if (seq <= (kept[box] ?: -1) || came.any { it.seq == seq }) continue
                            // Its age by the server's own clock, as HuddleClient dates it.
                            val ageMs = serverNow?.let { now -> one.long(SENT_AT)?.let { now - it } }?.coerceAtLeast(0) ?: 0
                            came += Posted(seq, data, clock() - ageMs)
                            if ((cursor[box] ?: -1) < seq) cursor[box] = seq
                            if (one.text(KIND) == PLAY) plays = true
                        }
                        if (plays && !wanted) _lingered.update { it + 1 }
                        if (frame.flag(MORE) == true) read(box)
                    }
                    WAKE -> (frame[MAILBOXES] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { box -> box.isString }?.content }.filter { it in boxes }.forEach { read(it) }
                    SYNCED -> synced = true
                    else -> frame.long(REQUEST)?.let { answers[it]?.complete(frame) }
                }
                changes.update { it + 1 }
            }
        }

        override fun closing(link: SocketLink, code: Int, reason: String) {
            link.close(NORMAL)
            // A 4429's reason says how long to wait, in seconds.
            val retryAfter = if (code == RATE_LIMITED) jsonObject(reason)?.long(RETRY_AFTER_KEY)?.coerceAtLeast(0) ?: 0 else 0
            dropped(link, code, null, retryAfter * 1_000)
        }

        override fun failed(link: SocketLink, status: Int?, retryAfter: String?) {
            val seconds = retryAfter?.trim()?.toLongOrNull()?.coerceAtLeast(0) ?: 0
            dropped(link, null, status, seconds * 1_000)
        }
    }

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

    companion object {
        /**
         * How long the reconnect after [failures] drops in a row waits: `random(0.5, 1) * min(30 s, 1 s * 2^failures)`
         * (spec 1.4), [jitter] the random part from 0 to 1.
         */
        fun backoffMs(failures: Int, jitter: Double, times: SocketTimes = SocketTimes()): Long {
            val step = if (failures >= MAX_DOUBLINGS) times.maxStepMs else minOf(times.maxStepMs, times.stepMs shl failures)
            return ((0.5 + 0.5 * jitter) * step).toLong()
        }

        /** Past this many doublings the step is the most anyway, and a shift no longer doubles. */
        private const val MAX_DOUBLINGS = 30

        /** Boxes one hello or acknowledgement names, at most (the server's, as `inbox`'s). */
        private const val BOXES_MAX = 64

        /** Failed opens within [SocketTimes.failWindowMs] that fall back to the held read. */
        private const val FAILED_OPENS_MAX = 3

        /** The server keeps a hello's app name to this many characters. */
        private const val APP_MAX = 64
        private const val NORMAL = 1000
        internal const val GOING_AWAY = 1001

        /** The longest a retryAfter keeps a frame waiting: a day, as HuddleClient's. */
        private const val MAX_QUIET_S = 24 * 60 * 60L
        private const val RATE_LIMITED = 4429
        private const val UNKNOWN_VERSION = 4426

        /** An upgrade answered so is a server without sockets (or not KJB's): the held read for a while. */
        private val NO_SOCKETS = setOf(403, 404, 426)

        /** The server's codes for its no to this very send, as HTTP's 400, 409, 413 and 415 (HuddleClient's refusals). */
        private val REFUSALS = setOf("bad_request", "mailbox_full", "too_large", "unsupported_media_type")

        /** The answer of a frame none came for. */
        private val UNANSWERED = JsonObject(emptyMap())
        private const val PROTOCOL = "kjb.huddle.v1"
        private const val USER_AGENT = "User-Agent"
        private const val RETRY_AFTER_KEY = "retryAfter"
        private const val TYPE = "t"
        private const val REQUEST = "r"
        private const val HELLO = "hello"
        private const val VERSION = "v"
        private const val APP = "app"
        private const val BOXES = "boxes"
        private const val READ = "read"
        private const val SEND = "send"
        private const val SENT = "sent"
        private const val ACK = "ack"
        private const val ACKED = "acked"
        private const val CLOCK = "clock"
        private const val READY = "ready"
        private const val MSGS = "msgs"
        private const val WAKE = "wake"
        private const val SYNCED = "synced"
        private const val ERROR = "error"
        private const val GONE = "gone"
        private const val MAILBOX = "mailbox"
        private const val MAILBOXES = "mailboxes"
        private const val AFTER = "after"
        private const val KIND = "kind"
        private const val PLAY = "play"
        private const val PLAYS = "plays"
        private const val DATA = "data"
        private const val ACKS = "acks"
        private const val UP_TO = "upTo"
        private const val MESSAGES = "messages"
        private const val ID = "id"
        private const val SENT_AT = "sentAt"
        private const val MORE = "more"
        private const val NOW = "now"
    }
}
