package app.lyrify.sync

import app.lyrify.ConcurrentMap
import app.lyrify.SecureRandom
import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.backup.JsonFields.text
import app.lyrify.huddle.CampClock
import app.lyrify.huddle.ClockSample
import app.lyrify.huddle.HttpAnswer
import app.lyrify.huddle.HttpPort
import app.lyrify.huddle.HttpRequest
import app.lyrify.huddle.HuddleClient
import app.lyrify.huddle.HuddleCrypto
import app.lyrify.reading.DAY_MS
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import okio.ByteString
import okio.ByteString.Companion.toByteString
import kotlin.math.abs

// The sync loop (lyrify-bench handoff/sync/plan.md 3.3, 4.4, 5.1 and 5.3, the draft's sections 5 and 7): pull to the end,
// check the head before any store write, hold far-future elements, let the store merge, rebuild, push.

/** The account this device syncs with (3.4 `meta`): its device [token], the [serverDevice] id `open` gave (R9), and the [keys] at [keyVersion]. */
class SyncBinding(val token: ByteArray, val serverDevice: ByteArray, val keys: SyncKeys, val keyVersion: Int)

/** Elements held back (5.3) of the item made from [info], each kept as it came, by element key. */
class HeldItem(val info: ByteArray, val elements: JsonObject)

/**
 * What this device holds of its account (3.4): the seq it [pulledTo], the highest head seq it [verified], each item's
 * blob SHA-256 by item id ([items]), and the [held] elements by item id.
 */
class SyncState(val pulledTo: Long, val verified: Long, val items: Map<ByteString, ByteString>, val held: Map<ByteString, HeldItem>)

/**
 * A pulled [item] and its [plain]text. [elements] are what the store merges, the held ones left out; null when the payload
 * is not this KJB's (another item format, or not a JSON object), so the store keeps [plain] whole (3.4 `opaque`).
 */
class PulledItem(val item: SyncItem, val plain: Plain, val elements: JsonObject?)

/**
 * A pull that passed every head check (4.4), for the store to write in one transaction: the [items] pulled, the held
 * elements now [due], the hold as it is after this pull ([held]), and the seqs it [pulledTo] and [verified].
 */
class SyncPull(val items: List<PulledItem>, val due: List<HeldItem>, val held: Map<ByteString, HeldItem>, val pulledTo: Long, val verified: Long)

/**
 * An item to push, rebuilt from the synced copy and local edits (3.3): its [info] and [elements]. Stamps are written
 * `"<at>:<device hex>"` (3.5) in each element's own `stamp`, `savedAt`, `deletedStamp` or `stamps` map, the only places
 * the hold reads (`SyncLoop.STAMPED`, plan.md:541), or the hold misses them: a place or bookmark is its own songState
 * element (plan.md:537), never nested in another.
 */
class Outgoing(val info: ByteArray, val elements: JsonObject)

/** A provisional stamp's record (5.1): the wall clock at the write ([wallMs]), the [boot] it was made in, and the server time of the last good sample before it ([floor]). */
data class Provisional(val wallMs: Long, val boot: Int, val floor: Long)

/** Where the loop keeps what it learns (Y3's `sync.db`, with Y4a's merges behind [apply] and [outbox]). */
interface SyncStore {
    suspend fun state(): SyncState

    /** Writes [pull] in one transaction: the item rows and hold, the merges into the stores, and the seqs. */
    suspend fun apply(pull: SyncPull)

    /** The items whose plaintext differs from what the account holds. */
    suspend fun outbox(): List<Outgoing>

    /**
     * Records [items] as the server took them, each with its seq, and the seqs after them. Each [Outgoing] carries the
     * item's held elements too (5.3): never merge those into `values` before they are due, and never compare the next
     * [outbox] rebuild, which lacks them, against this item's hash, or the item stays dirty and is pushed every sync.
     */
    suspend fun pushed(items: List<Pair<Outgoing, SyncItem>>, pulledTo: Long, verified: Long)

    /** Every provisional stamp re-stamped to [at] of its record, then past-the-field again (5.1). */
    suspend fun restamp(at: (Provisional) -> Long)
}

/** How a sync ended. */
enum class SyncResult {
    SYNCED,

    /** No network, the server down, or an answer that was not one: the next sync tries again. */
    NO_ANSWER,

    /** The server asked to wait (429): not asked again until its Retry-After is over. */
    WAITING,

    /** 401: signed out elsewhere, or the account was removed after 180 days. */
    SIGNED_OUT,

    /** 410: sync was reset on another device. */
    RESET,

    /** "KJB's server sent an old or incomplete copy. Sync is paused" (4.4): nothing was written. */
    PAUSED,

    /** "Your phone's clock is off": pulled, but pushes wait for a sample within a day (5.3). */
    CLOCK_OFF,

    /** 413 `account_full`: the account is over its cap. */
    ACCOUNT_FULL,

    /** 507: the server's store is full; changes stay here. */
    SERVER_FULL,

    /** 409 `key_changed`: the account moved to a key version this KJB does not have (v2's rotation); nothing is pushed. */
    KEY_CHANGED,

    /** An item's payload, with its held elements added back, passed 40 KiB: the rest was pushed, that item stays here. */
    TOO_LARGE,

    /** Every push met another device's push first (409) for [SyncLoop.ROUNDS] rounds. */
    BUSY,
}

/**
 * The clock sync stamps by (draft 7, 5.1): `correctedNow` is the last good sample's server time plus the monotonic clock
 * since it ([ticks], nanos since boot). Before a sample in this [boot] it is the wall clock plus the last good offset, and
 * stamps made then are provisional. A sample more than a day off the wall clock, or a day off the last good one in the
 * same boot, is refused and pushes wait.
 */
class SyncClock(val wall: () -> Long, private val ticks: () -> Long, private val boot: Int, state: ClockState?) {
    /** The last good sample: the server's clock [offsetMs] ahead of the wall clock, [serverMs] at [ticks] of boot [boot]. */
    data class ClockState(val offsetMs: Long, val serverMs: Long, val ticks: Long, val boot: Int)

    var state: ClockState? = state
        private set

    var off: Boolean = false
        private set

    /** A good sample in this boot and none refused since: nothing stamped now is provisional. */
    val pushes: Boolean get() = !off && state?.boot == boot

    fun now(): Long = state?.takeIf { it.boot == boot }?.let { it.serverMs + (ticks() - it.ticks) / NANOS } ?: (wall() + (state?.offsetMs ?: 0))

    /** What a stamp made now must record (5.1); null when it is not provisional. */
    fun provisional(): Provisional? = Provisional(wall(), boot, state?.serverMs ?: 0).takeUnless { state?.boot == boot }

    /** Keeps [sample] unless it is refused; then [off] until a good one comes. */
    fun add(sample: ClockSample): Boolean {
        // As CampClock: a round trip past a second, or a negative one, says nothing of the server's time.
        if (sample.backNanos - sample.sentNanos !in 0..CampClock.RTT_MAX_MS * NANOS) return false
        val mid = sample.sentNanos / 2 + sample.backNanos / 2
        val serverMs = sample.serverMs.toLong()
        val offset = serverMs - (wall() - (ticks() - mid) / NANOS)
        val last = state
        off = abs(offset) > DAY_MS || (last != null && last.boot == boot && abs(offset - last.offsetMs) > DAY_MS)
        if (!off) state = ClockState(offset, serverMs, mid, boot)
        return !off
    }

    /**
     * [stamp]'s `at` from its own write's wall clock and the good offset, never the sample's time (G2-N2): at least its
     * floor, and never past now. A floor past now came from a sample ahead of this one, so now wins.
     */
    fun restamp(stamp: Provisional): Long = (stamp.wallMs + checkNotNull(state).offsetMs).coerceAtLeast(stamp.floor).coerceAtMost(now())

    private companion object {
        const val NANOS = 1_000_000L
    }
}

/**
 * One device's sync with its account on [host] (3.3): [sync] takes a clock [sample], re-stamps provisional stamps, pulls
 * to the end, checks the head, holds what is over a day ahead, has [store] merge, then pushes what changed, at most 16
 * items and [MAX_PUSH_BYTES] a push. A 409 pulls again and rebuilds from scratch, never resending a body. Retries as
 * HuddleClient.call does, which is private to it (G-N10): a 502, or a 503 without the server's error, once more after
 * [HuddleClient.RETRY_MS]; a 429 holds its route back for its Retry-After. [wholeKinds] are settings, playlist and device
 * (plan.md:541): a payload of one is held or applied whole by the stamps at its root and in its top-level entries,
 * one level and no deeper (settings: one `{value, stamp}` per synced setting); every other kind is held per element.
 * Never list a set kind (22 to 25): its element keys are user names, which would then be read as stamps.
 */
class SyncLoop(
    private val host: String,
    private val userAgent: String,
    private val http: HttpPort,
    private val binding: SyncBinding,
    private val store: SyncStore,
    private val wholeKinds: Set<Byte>,
    private val clock: SyncClock,
    private val sample: suspend () -> ClockSample?,
    private val random: SecureRandom,
    private val log: (String) -> Unit = {},
) {
    /** By route, no call to it before this wall-clock time: the server asked it to wait (429). */
    private val quietUntil = ConcurrentMap<String, Long>()

    /** One sync at a time: a stale write after another sync's push would move `pulled_to` back. */
    private val running = Mutex()

    suspend fun sync(): SyncResult = running.withLock {
        sample()?.let(clock::add)
        if (clock.pushes) {
            var late = false
            store.restamp { stamp -> clock.restamp(stamp).also { late = late || it < stamp.floor } }
            if (late) log("sync: a provisional stamp's floor was past now, stamped at now")
        }
        repeat(ROUNDS) {
            pull()?.let { return it }
            if (!clock.pushes) return if (clock.off) SyncResult.CLOCK_OFF else SyncResult.NO_ANSWER
            push()?.let { return it }
        }
        SyncResult.BUSY
    }

    /** Pulls to the end and has the store write it; null when it did, else why not. */
    private suspend fun pull(): SyncResult? {
        val state = store.state()
        val items = ArrayList<SyncItem>()
        var next = state.pulledTo
        var sealedHead: ByteArray?
        var gathered = 0L
        var last = state.pulledTo
        do {
            val ask = JsonObject(mapOf(TOKEN to JsonPrimitive(HuddleCrypto.encode(binding.token)), AFTER to JsonPrimitive(next)))
            val answer = call(PULL, ask.toString().encodeToByteArray(), mapOf(CONTENT_TYPE to JSON_TYPE)) ?: return quiet(PULL)
            if (answer.status != OK) return ended(answer)
            val body = answer.body ?: return SyncResult.NO_ANSWER
            val page = SyncCodec.readPull(body) ?: return SyncResult.NO_ANSWER
            gathered += body.size
            if (gathered > MAX_PULL_BYTES) {
                log("sync: a pull past ${MAX_PULL_BYTES / MIB} MiB, stopped")
                return SyncResult.NO_ANSWER
            }
            // With more set a page ends at its last item (huddle-server/API.md), so the next ask moves on.
            if (page.more && page.next != page.items.lastOrNull()?.seq) return paused("a page that does not end at its last item")
            for (item in page.items) {
                if (item.seq <= last) return paused("an item out of order")
                last = item.seq
            }
            items += page.items
            sealedHead = page.head
            next = page.next
        } while (page.more)
        if (last > next) return paused("an item past the pull's last seq")
        // An id twice is another device's push between pages, or an old blob: only the newest copy is checked and applied.
        val latest = items.asReversed().distinctBy { it.id.toByteString() }.asReversed()
        val copy = state.items + latest.associate { it.id.toByteString() to SyncCodec.sha(it.blob) }
        val head = sealedHead?.let { SyncCodec.openHead(binding.keys, binding.keyVersion, it) }
        val whole = if (sealedHead == null) {
            next == 0L && state.verified == 0L && copy.isEmpty()
        } else {
            head != null && head.seq == next && head.seq >= state.verified && head.count == copy.size && head.digest.contentEquals(SyncCodec.digest(binding.keys, copy))
        }
        if (!whole) return paused("an old or incomplete copy")
        // Without a good sample in this boot the wall clock may be anything: hold from the last good server time, or hold all.
        val limit = (if (clock.pushes) clock.now() else clock.state?.serverMs)?.plus(DAY_MS) ?: Long.MIN_VALUE
        val hold = HashMap<ByteString, HeldItem>()
        val due = state.held.mapNotNull { (id, item) ->
            val (later, now) = split(item.elements, item.info[0], limit)
            if (later.isNotEmpty()) hold[id] = HeldItem(item.info, later)
            HeldItem(item.info, now).takeIf { now.isNotEmpty() }
        }
        val pulled = latest.map { item ->
            val plain = SyncCodec.open(binding.keys, item) ?: return paused("an item that does not open")
            val elements = plain.payload.takeIf { plain.format == SyncCodec.FORMAT }?.let { if (it.isEmpty()) JsonObject(emptyMap()) else jsonObject(it.decodeToString()) }
                ?: return@map PulledItem(item, plain, null)
            val (later, now) = split(elements, plain.info[0], limit)
            if (later.isNotEmpty()) item.id.toByteString().let { id -> hold[id] = HeldItem(plain.info, JsonObject(hold[id]?.elements.orEmpty() + later)) }
            PulledItem(item, plain, now)
        }
        store.apply(SyncPull(pulled, due, hold, next, head?.seq ?: 0))
        return null
    }

    /** Pushes the outbox; null after a 409 (pull again), else how it ended. */
    private suspend fun push(): SyncResult? {
        val state = store.state()
        var tooLarge = false
        val sealed = store.outbox().mapNotNull { out ->
            val carried = state.held[SyncCodec.itemId(binding.keys, out.info).toByteString()]?.elements.orEmpty()
            val merged = Outgoing(out.info, JsonObject(out.elements + carried))
            val payload = merged.elements.toString().encodeToByteArray()
            if (payload.size > SyncCodec.MAX_PAYLOAD_BYTES) {
                log("sync: an item of ${payload.size} B with its held elements, over ${SyncCodec.MAX_PAYLOAD_BYTES} B, kept here")
                tooLarge = true
                return@mapNotNull null
            }
            merged to SyncCodec.seal(binding.keys, binding.keyVersion, out.info, payload, binding.serverDevice, random)
        }
        val batches = sealed.fold(ArrayList<MutableList<Pair<Outgoing, SyncItem>>>()) { batches, next ->
            val last = batches.lastOrNull()
            val bytes = last.orEmpty().sumOf { SyncCodec.ITEM_FRAME_BYTES + it.second.blob.size } + SyncCodec.ITEM_FRAME_BYTES + next.second.blob.size
            if (last != null && last.size < MAX_PUSH_ITEMS && bytes <= MAX_PUSH_BYTES) last += next else batches += mutableListOf(next)
            batches
        }
        var pulledTo = state.pulledTo
        var items = state.items
        for (batch in batches) {
            items = items + batch.associate { (_, item) -> item.id.toByteString() to SyncCodec.sha(item.blob) }
            val seq = pulledTo + batch.size
            val head = SyncCodec.sealHead(binding.keys, binding.keyVersion, SyncHead(seq, items.size, SyncCodec.digest(binding.keys, items), binding.serverDevice, clock.now()), random)
            val headers = mapOf(CONTENT_TYPE to OCTETS, AUTHORIZATION to "Bearer ${HuddleCrypto.encode(binding.token)}", SEQ to pulledTo.toString())
            val answer = call(PUSH, SyncCodec.pushBody(batch.map { it.second }, head), headers) ?: return quiet(PUSH)
            if (answer.status == CONFLICT && errorOf(answer) != KEY_CHANGED) return null
            if (answer.status != OK) return ended(answer)
            val seqs = (answer.body?.let { jsonObject(it.decodeToString()) }?.get(SEQS) as? JsonArray)?.map { (it as? JsonPrimitive)?.longOrNull }
            if (seqs != List(batch.size) { pulledTo + 1 + it }) return paused("a push answer with other seqs")
            store.pushed(batch.mapIndexed { i, (out, item) -> out to SyncItem(item.id, item.kind, item.keyVersion, item.blob, pulledTo + 1 + i) }, seq, seq)
            pulledTo = seq
        }
        return if (tooLarge) SyncResult.TOO_LARGE else SyncResult.SYNCED
    }

    /**
     * [elements] split into those whose newest stamp is past [limit], a day ahead, and the rest (5.3). A payload of one
     * of [wholeKinds] is held or applied whole, its root and top-level entries read, never deeper (plan.md:541).
     */
    private fun split(elements: JsonObject, kind: Byte, limit: Long): Pair<JsonObject, JsonObject> {
        val none = JsonObject(emptyMap())
        if (kind in wholeKinds) return if ((elements.values.filterIsInstance<JsonObject>().map { newest(it, STAMPED) } + newest(elements, WHOLE_STAMPED)).max() > limit)
            elements to none else none to elements
        val (later, now) = elements.entries.partition { (_, element) -> ((element as? JsonObject)?.let { newest(it, STAMPED) } ?: Long.MIN_VALUE) > limit }
        return JsonObject(later.associate { it.toPair() }) to JsonObject(now.associate { it.toPair() })
    }

    /**
     * The newest `at` of [row]'s own [fields] and of its `stamps` map's values, read as `ShelfStore.stampOf` reads it
     * (app/.../ShelfStore.kt:500, out of :shared's reach); one it cannot read counts as the far future, so it is held.
     * Only these fixed places: an object key elsewhere may be a user's name (a favourite folder called `stamp`).
     */
    private fun newest(row: JsonObject, fields: Set<String>): Long =
        (fields.mapNotNull { row[it] } + (row[STAMPS] as? JsonObject)?.values.orEmpty()).filter { it !is JsonNull }
            .maxOfOrNull { (it as? JsonPrimitive)?.takeIf { it.isString }?.content?.substringBefore(':')?.toLongOrNull() ?: Long.MAX_VALUE } ?: Long.MIN_VALUE

    private fun bug(what: String): SyncResult {
        log("sync: $what, a bug in this KJB")
        return SyncResult.NO_ANSWER
    }

    private fun paused(why: String): SyncResult {
        log("sync: paused, $why")
        return SyncResult.PAUSED
    }

    private fun quiet(route: String): SyncResult = if ((quietUntil[route] ?: 0L) > clock.wall()) SyncResult.WAITING else SyncResult.NO_ANSWER

    private fun ended(answer: HttpAnswer.Answered): SyncResult = when (answer.status) {
        UNAUTHORIZED -> SyncResult.SIGNED_OUT
        CONFLICT -> if (errorOf(answer) == KEY_CHANGED) SyncResult.KEY_CHANGED else SyncResult.NO_ANSWER
        GONE -> SyncResult.RESET
        BAD_REQUEST -> bug("400 bad_request, a push the server could not read")
        // Past a push limit this loop's batches keep under: a bug, not the account.
        TOO_LARGE -> if (errorOf(answer) == ACCOUNT_FULL) SyncResult.ACCOUNT_FULL else bug("413 too_large, a push past the server's limits")
        TOO_MANY_REQUESTS -> SyncResult.WAITING
        INSUFFICIENT_STORAGE -> SyncResult.SERVER_FULL
        else -> SyncResult.NO_ANSWER
    }

    private fun errorOf(answer: HttpAnswer.Answered): String? = answer.body?.let { jsonObject(it.decodeToString()) }?.text(ERROR)

    /** POSTs [body] to [route], once more after a restart's 502 or bare 503; null without an answer or while held back. */
    private suspend fun call(route: String, body: ByteArray, headers: Map<String, String>): HttpAnswer.Answered? {
        if ((quietUntil[route] ?: 0L) > clock.wall()) return null
        val first = exchange(route, body, headers)
        if (first == null || !restarting(first)) return first
        delay(HuddleClient.RETRY_MS)
        return exchange(route, body, headers)
    }

    private fun restarting(answer: HttpAnswer.Answered): Boolean = answer.status == BAD_GATEWAY || (answer.status == SERVICE_UNAVAILABLE && errorOf(answer) == null)

    private suspend fun exchange(route: String, body: ByteArray, headers: Map<String, String>): HttpAnswer.Answered? {
        val request = HttpRequest(POST, "https://$host$API/$route", headers + (USER_AGENT to userAgent), body, TIMEOUT_MS, TIMEOUT_MS, MAX_ANSWER_BYTES) { it !in REDIRECTS }
        val answer = when (val sent = http.exchange(request)) {
            is HttpAnswer.Answered -> sent
            HttpAnswer.Unsent -> return null
            is HttpAnswer.Failed -> {
                holdBack(route, sent.status, sent.headers)
                log("sync: $route got no answer (${sent.cause})")
                return null
            }
        }
        holdBack(route, answer.status, answer.headers)
        if (answer.status in REDIRECTS || answer.body == null) return null
        if (answer.status != OK) log("sync: $route answered ${answer.status}")
        return answer
    }

    /** After a 429, no call to [route] until its Retry-After is over ([HuddleClient.MAX_WAIT_MS] at most). */
    private fun holdBack(route: String, status: Int?, headers: Map<String, String>) {
        if (status != TOO_MANY_REQUESTS) return
        headers[RETRY_AFTER]?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { seconds ->
            quietUntil[route] = clock.wall() + minOf(seconds, HuddleClient.MAX_WAIT_MS / 1_000) * 1_000
        }
    }

    companion object {
        /** Pull-and-push rounds one sync tries before it leaves the rest to the next sync. */
        const val ROUNDS: Int = 3

        /** A push's items at most (draft 5): 16 sealed 48 KiB items fit a 1 MiB body. */
        const val MAX_PUSH_ITEMS: Int = 16

        /** A push's framed items at most, under the server's 1 MiB body cap with room for the count and the head. */
        const val MAX_PUSH_BYTES: Int = 960 * 1024

        /** An answer at most: the server pages a pull to 1 MiB with all its framing (huddle-server/API.md, "Sync"). */
        const val MAX_ANSWER_BYTES: Int = 1024 * 1024

        /** One sync's pull answers at most: past v1a's 12 MiB account with room for v1b's raise (D16). */
        const val MAX_PULL_BYTES: Long = 64L * 1024 * 1024

        private const val API = "/api/v1/sync"
        private const val PULL = "pull"
        private const val PUSH = "push"
        private const val POST = "POST"
        private const val CONTENT_TYPE = "Content-Type"
        private const val USER_AGENT = "User-Agent"
        private const val AUTHORIZATION = "Authorization"
        private const val JSON_TYPE = "application/json"
        private const val OCTETS = "application/octet-stream"
        private const val SEQ = "X-Sync-Seq"
        private const val TOKEN = "token"
        private const val AFTER = "after"
        private const val SEQS = "seqs"
        private const val KEY_CHANGED = "key_changed"
        private const val ACCOUNT_FULL = "account_full"
        private const val RETRY_AFTER = "retry-after"
        private const val ERROR = "error"
        private const val MIB = 1024 * 1024
        private const val TIMEOUT_MS = 15_000
        private const val OK = 200
        private const val BAD_REQUEST = 400
        private const val UNAUTHORIZED = 401
        private const val CONFLICT = 409
        private const val GONE = 410
        private const val TOO_LARGE = 413
        private const val TOO_MANY_REQUESTS = 429
        private const val BAD_GATEWAY = 502
        private const val SERVICE_UNAVAILABLE = 503
        private const val INSUFFICIENT_STORAGE = 507
        private val REDIRECTS = 300..399
        private const val STAMPS = "stamps"

        /**
         * A row's own stamp fields as its JSON names them, the model's names that ShelfStore maps to columns
         * (ShelfStore.kt:76-84): `stamp` (Shelf.kt:70, 124, 194, 201, 204), a place's `savedAt` (Shelf.kt:121) and ink's
         * `deletedStamp` (Shelf.kt:171); with the per-field `stamps` map (Shelf.kt:60, 133, 146, 155).
         */
        private val STAMPED = setOf("stamp", "savedAt", "deletedStamp")

        /** A whole payload's: a row's, a manifest's `stamp`, and an emptied chunk's `emptied` (plan 3.5). */
        private val WHOLE_STAMPED = STAMPED + "emptied"
    }
}
