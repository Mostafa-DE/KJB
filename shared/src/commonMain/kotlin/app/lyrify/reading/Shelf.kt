package app.lyrify.reading

import app.lyrify.SecureRandom
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

// The forever record's model and the contracts sync relies on (lyrify-bench handoff/readalong/reader-design-r12a.md 2
// and 13): pure functions, with the clock, ids and this device's id passed in.

const val DAY_MS: Long = 24 * 60 * 60 * 1000L

/** What R2 and R3 name a device by when its `devices` row has not arrived (13.5). */
const val ANOTHER_DEVICE: String = "Another device"

/** A stable id (13.1): 16 random bytes as 32 lowercase hex digits, so text order is 13.2's unsigned byte order. */
data class ShelfId(val hex: String) : Comparable<ShelfId> {
    override fun compareTo(other: ShelfId): Int = hex.compareTo(other.hex)

    override fun toString(): String = hex

    companion object {
        fun random(random: SecureRandom): ShelfId = ShelfId("")
    }
}

/** A field's or a row's stamp (13.2). Greater wins: the newer [at], and on a tie the lower [device]. */
data class Stamp(val at: Long, val device: ShelfId) : Comparable<Stamp> {
    override fun compareTo(other: Stamp): Int = 0
}

/**
 * This install's hybrid logical clock (13.2): [highest] is `meta.hlc`, [now] the corrected wall clock. What it has seen
 * never moves past now plus a day, whether received or written here.
 */
class ShelfClock(val device: ShelfId, highest: Long, val now: () -> Long) {
    var highest: Long = highest
        private set

    fun saw(at: Long) {
    }

    /** 13.2's next `at`: never before now, past everything seen. */
    fun next(): Long = now()

    /** A stamp at [at], or just past [after] when that is later (13.2's past-the-field rule). */
    fun past(at: Long, after: Stamp?): Stamp = Stamp(at, device)
}

/** A device's row (2.2), written only by that device: born with its id, rewritten on a rename (W4). */
data class ShelfDevice(val device: ShelfId, val name: String, val kind: String, val stamp: Stamp, val format: Int = 1, val extra: JsonObject = NO_EXTRA) {
    companion object {
        /** A new device id and its row, written together (13.1). */
        fun born(random: SecureRandom, name: String, kind: String, now: Long): ShelfDevice = ShelfId.random(random).let { ShelfDevice(it, name, kind, Stamp(now, it)) }
    }
}

/** Where a person is in a book (2.2); [Unknown] keeps a newer KJB's kind as it came (13.6). */
sealed interface Place {
    data class Audio(val partKey: String, val ms: Long, val chapter: Int? = null) : Place

    data class Page(val page: Int, val top: Double, val zoom: Double) : Place

    data class Epub(val locator: String) : Place

    data class Unknown(val raw: JsonObject) : Place
}

/** One device's place and presence in one record (2.2, 13.5), written only by that device, merged whole by [stamp]. */
data class DevicePlace(
    val recordId: ShelfId,
    val device: ShelfId,
    val place: Place?,
    val savedAt: Stamp?,
    val fileHere: Boolean,
    val reportedAt: Long,
    val stamp: Stamp,
    val format: Int = 1,
    val extra: JsonObject = NO_EXTRA,
)

/**
 * A book's record (2.2): every field by name, known or not, each with its own stamp, so a merge is per key and a newer
 * KJB's fields survive (13.6). A field with no stamp is fixed at creation.
 */
data class ShelfRecord(val id: ShelfId, val fields: JsonObject, val stamps: Map<String, Stamp>, val format: Int = 1) {
    val removed: Boolean get() = (fields["removed"] as? JsonPrimitive)?.booleanOrNull ?: false
    val finishedAt: Long? get() = (fields["finishedAt"] as? JsonPrimitive)?.longOrNull
    val title: String? get() = (fields["title"] as? JsonPrimitive)?.contentOrNull

    fun edited(key: String, value: JsonElement, stamp: Stamp): ShelfRecord = copy(fields = JsonObject(fields + (key to value)), stamps = stamps + (key to stamp))
}

/** Everything stored about books on this device, and what a merge of two copies gives (13.7). */
data class Shelf(
    val records: Map<ShelfId, ShelfRecord> = emptyMap(),
    val places: Map<Pair<ShelfId, ShelfId>, DevicePlace> = emptyMap(),
    val devices: Map<ShelfId, ShelfDevice> = emptyMap(),
) {
    /** Both copies as one: commutative, associative and idempotent. */
    fun mergedWith(other: Shelf): Shelf = this

    /** Every stamp held, for the clock to see after a merge. */
    fun stamps(): Sequence<Stamp> = emptySequence()

    fun added(row: DevicePlace): Shelf = copy(places = places + ((row.recordId to row.device) to row))

    /** W4: a rename writes only that device's row, its `extra` kept. */
    fun renamed(device: ShelfId, name: String, clock: ShelfClock): Shelf = this

    /** A field edit made on a group (13.4): every member, one stamp past that field's newest on any member. */
    fun edited(members: Collection<ShelfId>, key: String, value: JsonElement, clock: ShelfClock): Shelf = this

    fun rowsOf(members: Collection<ShelfId>): List<DevicePlace> = places.values.filter { it.recordId in members }

    /** 13.5's place member: the member holding the first on-disk part's path ([pathMember]); with none, the prior place's member, else the survivor. */
    fun placeMember(members: Collection<ShelfId>, device: ShelfId, pathMember: ShelfId?): ShelfId = members.min()

    /** W1, a move to [place] (a turn, a seek, an Undo's prior place, Start over's start); [pathMember] null when no part is on disk. */
    fun moved(members: Collection<ShelfId>, device: ShelfId, pathMember: ShelfId?, place: Place, clock: ShelfClock): Shelf = this

    /** Start over: one W1 to [start] on the place member, and `finishedAt` null on every member (13.4, 13.5). */
    fun startedOver(members: Collection<ShelfId>, device: ShelfId, pathMember: ShelfId?, start: Place, clock: ShelfClock): Shelf = this

    /** W2, presence at a `Ready` library read; [pathMember] null when no path of the group is on disk. */
    fun reported(members: Collection<ShelfId>, device: ShelfId, pathMember: ShelfId?, clock: ShelfClock): Shelf = this

    /** R1: the newest known place over every member and device; null is the start of the book. */
    fun groupPlace(members: Collection<ShelfId>): DevicePlace? = null

    /** R2: where the book opens, the device the continue toast names (files here only), and Undo's prior place. */
    fun opened(members: Collection<ShelfId>, device: ShelfId, filesHere: Boolean): Opened = Opened(null, null, null)

    /** R3: one line per device with a known place, at its newest, newest first. */
    fun placesList(members: Collection<ShelfId>): List<PlaceLine> = emptyList()

    /** R4: with no file here, each listed other device whose row on any member says its file is there, newest report first. */
    fun onYour(members: Collection<ShelfId>, device: ShelfId, listed: Set<ShelfId>, filesHere: Boolean): List<OnDevice> = emptyList()
}

data class Opened(val place: Place?, val from: String?, val undo: Place?)

data class PlaceLine(val device: ShelfId, val name: String, val place: Place, val savedAt: Stamp)

data class OnDevice(val device: ShelfId, val name: String, val checkedAt: Long)

/** Per key (13.6): the newer stamp's value; a key on one side only is kept; an unstamped key is fixed at creation. */
fun mergedRecord(a: ShelfRecord, b: ShelfRecord): ShelfRecord = a

private val NO_EXTRA = JsonObject(emptyMap())
