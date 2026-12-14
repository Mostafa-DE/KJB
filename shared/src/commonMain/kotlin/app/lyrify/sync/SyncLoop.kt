package app.lyrify.sync

import app.lyrify.SecureRandom
import app.lyrify.huddle.ClockSample
import app.lyrify.huddle.HttpPort
import kotlinx.serialization.json.JsonObject
import okio.ByteString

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
 * An item to push, rebuilt from the synced copy and local edits (3.3): its [info] and [elements]. Each element is a JSON
 * object whose `stamp` is its newest stamp, written `"<at>:<device hex>"` (3.5), so the hold can read it.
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

    /** Records [items] as the server took them, each with its seq, and the seqs after them. */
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

    /** Every push met another device's push first (409) for [SyncLoop.ROUNDS] rounds. */
    BUSY,
}

class SyncClock(val wall: () -> Long, ticks: () -> Long, boot: Int, state: ClockState?) {
    data class ClockState(val offsetMs: Long, val serverMs: Long, val ticks: Long, val boot: Int)

    val state: ClockState? = null
    val off: Boolean = false
    val pushes: Boolean = false

    fun now(): Long = 0

    fun provisional(): Provisional? = null

    fun add(sample: ClockSample): Boolean = false

    fun restamp(stamp: Provisional): Long = 0
}

class SyncLoop(
    host: String,
    userAgent: String,
    http: HttpPort,
    binding: SyncBinding,
    store: SyncStore,
    clock: SyncClock,
    sample: suspend () -> ClockSample?,
    random: SecureRandom,
    log: (String) -> Unit = {},
) {
    suspend fun sync(): SyncResult = SyncResult.BUSY

    companion object {
        const val ROUNDS: Int = 3
        const val MAX_PUSH_ITEMS: Int = 16
        const val MAX_PUSH_BYTES: Int = 960 * 1024
    }
}
