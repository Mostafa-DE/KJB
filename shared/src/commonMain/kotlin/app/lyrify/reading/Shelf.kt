package app.lyrify.reading

import app.lyrify.SecureRandom
import app.lyrify.backup.JsonFields.jsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// The forever record's model and the contracts sync relies on (lyrify-bench handoff/readalong/reader-design-r12a.md 2
// and 13): pure functions, with the clock, ids and this device's id passed in.

const val DAY_MS: Long = 24 * 60 * 60 * 1000L

/** What R2 and R3 name a device by when its `devices` row has not arrived (13.5). */
const val ANOTHER_DEVICE: String = "Another device"

/** A page's live ink at most, for a stroke drawn here (2.4). */
const val INK_PAGE_BYTES: Long = 2L * 1024 * 1024

/** A stable id (13.1): 16 random bytes as 32 lowercase hex digits, so text order is 13.2's unsigned byte order. */
data class ShelfId(val hex: String) : Comparable<ShelfId> {
    override fun compareTo(other: ShelfId): Int = hex.compareTo(other.hex)

    override fun toString(): String = hex

    companion object {
        fun random(random: SecureRandom): ShelfId = ShelfId(ByteArray(16).also(random::nextBytes).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') })
    }
}

/** A field's or a row's stamp (13.2). Greater wins: the newer [at], and on a tie the lower [device]. */
data class Stamp(val at: Long, val device: ShelfId) : Comparable<Stamp> {
    override fun compareTo(other: Stamp): Int = if (at != other.at) at.compareTo(other.at) else other.device.compareTo(device)
}

/**
 * This install's hybrid logical clock (13.2): [highest] is `meta.hlc`, [now] the corrected wall clock. What it has seen
 * never moves past now plus a day, whether received or written here.
 */
class ShelfClock(val device: ShelfId, highest: Long, val now: () -> Long) {
    var highest: Long = highest
        private set

    fun saw(at: Long) {
        highest = maxOf(highest, minOf(at, now() + DAY_MS))
    }

    /** 13.2's next `at`: never before now, past everything seen. */
    fun next(): Long = maxOf(now(), highest + 1).also(::saw)

    /** A stamp at [at], or just past [after] when that is later (13.2's past-the-field rule). */
    fun past(at: Long, after: Stamp?): Stamp = Stamp(if (after == null) at else maxOf(at, after.at + 1), device).also { saw(it.at) }
}

/** One pair of records (2.2), [a] below [b]: KJB's automatic merge and the person's answer, each stamped (13.4). */
data class RecordPair(val a: ShelfId, val b: ShelfId, val fields: JsonObject, val stamps: Map<String, Stamp>, val format: Int = 1) {
    val auto: Boolean get() = fields.flag("auto")

    /** True for "Same book", false for "Not the same book" or "These are different books", null with no answer. */
    val answer: Boolean? get() = (fields["answer"] as? JsonPrimitive)?.booleanOrNull

    fun edited(key: String, value: JsonElement, stamp: Stamp): RecordPair = copy(fields = JsonObject(fields + (key to value)), stamps = stamps + (key to stamp))
}

/** A device's row (2.2), written only by that device: born with its id, rewritten on a rename (W4). */
data class ShelfDevice(val device: ShelfId, val name: String, val kind: String, val stamp: Stamp, val format: Int = 1, val extra: JsonObject = NO_EXTRA) {
    companion object {
        /** A new device id and its row, written together (13.1). */
        fun born(random: SecureRandom, name: String, kind: String, now: Long): ShelfDevice = ShelfId.random(random).let { ShelfDevice(it, name, kind, Stamp(now, it)) }
    }
}

/** Where a person is in a book (2.2); [Unknown] keeps a newer KJB's kind as it came, and [extra] a known kind's newer keys (13.6). */
sealed interface Place {
    val extra: JsonObject

    data class Audio(val partKey: String, val ms: Long, val chapter: Long? = null, override val extra: JsonObject = NO_EXTRA) : Place

    data class Page(val page: Long, val top: Double, val zoom: Double, override val extra: JsonObject = NO_EXTRA) : Place

    data class Epub(val locator: String, override val extra: JsonObject = NO_EXTRA) : Place

    data class Unknown(val raw: JsonObject) : Place {
        override val extra: JsonObject get() = NO_EXTRA
    }

    fun toJson(): JsonObject = when (this) {
        is Audio -> JsonObject(extra + mapOf("type" to JsonPrimitive("audio"), "partKey" to JsonPrimitive(partKey), "ms" to JsonPrimitive(ms)) + listOfNotNull(chapter?.let { "chapter" to JsonPrimitive(it) }))
        is Page -> JsonObject(extra + mapOf("type" to JsonPrimitive("page"), "page" to JsonPrimitive(page), "top" to JsonPrimitive(top), "zoom" to JsonPrimitive(zoom)))
        is Epub -> JsonObject(extra + mapOf("type" to JsonPrimitive("epub"), "locator" to JsonPrimitive(locator)))
        is Unknown -> raw
    }

    companion object {
        /** A stored or received place: a kind this KJB does not know, or a known one it cannot read, stays [Unknown] and is written back as it came. */
        fun of(json: JsonObject): Place {
            fun rest(vararg known: String) = JsonObject(json.filterKeys { it != "type" && it !in known })
            val type = json.text("type")
            return when {
                type == "audio" && json.text("partKey") != null && json.number("ms") != null -> Audio(json.text("partKey")!!, json.number("ms")!!, json.number("chapter"), rest("partKey", "ms", "chapter"))
                type == "page" && json.number("page") != null && json.real("top") != null && json.real("zoom") != null -> Page(json.number("page")!!, json.real("top")!!, json.real("zoom")!!, rest("page", "top", "zoom"))
                type == "epub" && json.text("locator") != null -> Epub(json.text("locator")!!, rest("locator"))
                else -> Unknown(json)
            }
        }
    }
}

/** A row whose `format` this KJB does not know (13.6): kept whole and written back unchanged, never decoded or merged. */
data class OpaqueRow(val type: String, val id: String, val format: Int, val json: String) {
    /**
     * The cover it names, which clean-up keeps and a backup carries (2.5, 9.1): its `coverSha`, or under `fields` as
     * ShelfJson keeps a newer KJB's record. Null when [json] is not an object.
     */
    val coverSha: String? get() = jsonObject(json)?.let { it.text("coverSha") ?: (it["fields"] as? JsonObject)?.text("coverSha") }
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
    val removed: Boolean get() = fields.flag("removed")
    val finishedAt: Long? get() = fields.number("finishedAt")
    val title: String? get() = fields.text("title")
    val kind: String? get() = fields.text("kind")

    fun edited(key: String, value: JsonElement, stamp: Stamp): ShelfRecord = copy(fields = JsonObject(fields + (key to value)), stamps = stamps + (key to stamp))
}

/**
 * A record's part (2.2) by its content key, its fields stamped as a record's; `slice`, `size` and `pages` are fixed by the
 * key, and `length`, measured by each device, merges to the longest (13.7). Paths are this device's and never stored here.
 */
data class RecordPart(val recordId: ShelfId, val key: String, val fields: JsonObject, val stamps: Map<String, Stamp>, val format: Int = 1) {
    val index: Long? get() = fields.number("index")
    val title: String? get() = fields.text("title")
    val length: Long get() = fields.number("length") ?: 0

    fun edited(key: String, value: JsonElement, stamp: Stamp): RecordPart = copy(fields = JsonObject(fields + (key to value)), stamps = stamps + (key to stamp))
}

/** A bookmark, highlight, note or quote (2.2): fields stamped as a record's; `deleted` is kept forever (13.3). */
data class Annotation(val id: ShelfId, val recordId: ShelfId, val fields: JsonObject, val stamps: Map<String, Stamp>, val format: Int = 1) {
    val deleted: Boolean get() = fields.flag("deleted")
    val note: String? get() = fields.text("note")
    val colour: String? get() = fields.text("colour")

    fun edited(key: String, value: JsonElement, stamp: Stamp): Annotation = copy(fields = JsonObject(fields + (key to value)), stamps = stamps + (key to stamp))
}

/** A pen stroke (2.2): immutable but for [deleted], so an erase and its Undo keep one id (13.3, 13.6); [points] is 2.4's binary encoding, compared by content. */
data class InkStroke(
    val id: ShelfId,
    val recordId: ShelfId,
    val page: Int,
    val createdAt: Long,
    val points: ByteArray,
    val deleted: Boolean,
    val deletedStamp: Stamp,
    val format: Int = 1,
    val extra: JsonObject = NO_EXTRA,
) {
    override fun equals(other: Any?): Boolean = other is InkStroke && id == other.id && recordId == other.recordId && page == other.page && createdAt == other.createdAt &&
        points.contentEquals(other.points) && deleted == other.deleted && deletedStamp == other.deletedStamp && format == other.format && extra == other.extra

    override fun hashCode(): Int = listOf(id, recordId, page, createdAt, points.contentHashCode(), deleted, deletedStamp, format, extra).hashCode()

    override fun toString(): String =
        "InkStroke(id=$id, recordId=$recordId, page=$page, createdAt=$createdAt, points=${points.contentToString()}, deleted=$deleted, deletedStamp=$deletedStamp, format=$format, extra=$extra)"
}

/** One play or reading run (2.2), saved as it goes: the same id with a newer [stamp] and a later [end]; an e-book's [pages] shown in it. */
data class ReadSession(
    val id: ShelfId,
    val recordId: ShelfId,
    val device: ShelfId,
    val start: Long,
    val end: Long,
    val activeMs: Long,
    val fromMs: Long? = null,
    val toMs: Long? = null,
    val stamp: Stamp,
    val format: Int = 1,
    val extra: JsonObject = NO_EXTRA,
    val pages: List<Int>? = null,
)

/** A content key removed on purpose (2.2): a read-time filter while its newest stamp says [removed] (13.3). */
data class RecordTombstone(val key: String, val removed: Boolean, val stamp: Stamp, val format: Int = 1, val extra: JsonObject = NO_EXTRA)

/** A part key that changed (9.2): reads resolve [oldKey] to [newKey]. */
data class KeyAlias(val oldKey: String, val newKey: String, val stamp: Stamp, val format: Int = 1, val extra: JsonObject = NO_EXTRA)

/** One text layer's hash of a part (3.2): fixed by content, so a set. */
data class TextHash(val partKey: String, val layer: String, val hash: String, val letters: Long)

/** Everything stored about books on this device, and what a merge of two copies gives (13.7). */
data class Shelf(
    val records: Map<ShelfId, ShelfRecord> = emptyMap(),
    val places: Map<Pair<ShelfId, ShelfId>, DevicePlace> = emptyMap(),
    val devices: Map<ShelfId, ShelfDevice> = emptyMap(),
    val parts: Map<Pair<ShelfId, String>, RecordPart> = emptyMap(),
    val annotations: Map<ShelfId, Annotation> = emptyMap(),
    val ink: Map<ShelfId, InkStroke> = emptyMap(),
    val sessions: Map<ShelfId, ReadSession> = emptyMap(),
    val tombstones: Map<String, RecordTombstone> = emptyMap(),
    val aliases: Map<String, KeyAlias> = emptyMap(),
    val textHashes: Set<TextHash> = emptySet(),
    val pairs: Map<Pair<ShelfId, ShelfId>, RecordPair> = emptyMap(),
    val opaque: Map<Pair<String, String>, OpaqueRow> = emptyMap(),
) {
    /** Both copies as one (13.7): commutative, associative and idempotent, and nothing is written because of a tombstone. */
    fun mergedWith(other: Shelf): Shelf = Shelf(
        records = records.unionWith(other.records) { a, b -> mergedFields(a.fields, a.stamps, b.fields, b.stamps).let { (fields, stamps) -> ShelfRecord(a.id, fields, stamps, maxOf(a.format, b.format)) } },
        places = places.unionWith(other.places) { a, b -> newer(a, b, DevicePlace::stamp) },
        devices = devices.unionWith(other.devices) { a, b -> newer(a, b, ShelfDevice::stamp) },
        parts = parts.unionWith(other.parts) { a, b ->
            mergedFields(a.fields, a.stamps, b.fields, b.stamps).let { (fields, stamps) ->
                val length = listOfNotNull(a.fields.number("length"), b.fields.number("length")).maxOrNull()
                RecordPart(a.recordId, a.key, if (length == null) fields else JsonObject(fields + ("length" to JsonPrimitive(length))), stamps, maxOf(a.format, b.format))
            }
        },
        annotations = annotations.unionWith(other.annotations) { a, b -> mergedFields(a.fields, a.stamps, b.fields, b.stamps).let { (fields, stamps) -> Annotation(a.id, a.recordId, fields, stamps, maxOf(a.format, b.format)) } },
        ink = ink.unionWith(other.ink) { a, b -> newer(a, b, InkStroke::deletedStamp) },
        sessions = sessions.unionWith(other.sessions) { a, b -> newer(a, b, ReadSession::stamp) },
        tombstones = tombstones.unionWith(other.tombstones) { a, b -> newer(a, b, RecordTombstone::stamp) },
        aliases = aliases.unionWith(other.aliases) { a, b -> newer(a, b, KeyAlias::stamp) },
        textHashes = textHashes + other.textHashes,
        pairs = pairs.ordered().unionWith(other.pairs.ordered(), ::mergedPair),
        opaque = opaque.unionWith(other.opaque) { a, b -> if (a.json >= b.json) a else b },
    )

    /** Every stamp held, for the clock to see after a merge. */
    fun stamps(): Sequence<Stamp> = records.values.asSequence().flatMap { it.stamps.values } +
        places.values.asSequence().flatMap { listOfNotNull(it.stamp, it.savedAt) } + devices.values.asSequence().map { it.stamp } +
        parts.values.asSequence().flatMap { it.stamps.values } + annotations.values.asSequence().flatMap { it.stamps.values } +
        ink.values.asSequence().map { it.deletedStamp } + sessions.values.asSequence().map { it.stamp } +
        tombstones.values.asSequence().map { it.stamp } + aliases.values.asSequence().map { it.stamp } + pairs.values.asSequence().flatMap { it.stamps.values }

    /** Removed as shown (13.3): its own `removed`, or every key of its parts tombstoned removed; a read-time filter only. */
    fun shownRemoved(recordId: ShelfId): Boolean {
        val keys = parts.values.filter { it.recordId == recordId }.map { it.key }
        return records[recordId]?.removed == true || keys.isNotEmpty() && keys.all(::keyRemoved)
    }

    /** A content key removed on purpose (13.3, 9.2 step 2): of the tombstones on it and on keys either side of its re-key, the newest says removed. */
    fun keyRemoved(key: String): Boolean = tombstones.values.filter { resolved(it.key) == resolved(key) }.maxByOrNull { it.stamp }?.removed == true

    /** Annotations shown for [members]: the ones whose newest `deleted` says false. */
    fun annotationsOf(members: Collection<ShelfId>): List<Annotation> = annotations.values.filter { it.recordId in members && !it.deleted }

    /** Strokes shown for [members]: the ones whose newest `deleted` says false. */
    fun strokesOf(members: Collection<ShelfId>): List<InkStroke> = ink.values.filter { it.recordId in members && !it.deleted }

    /** 2.4's cap, checked by the pen before a stroke drawn here: its page's live strokes stay within [INK_PAGE_BYTES]. Merged rows are never refused. */
    fun inkFits(stroke: InkStroke): Boolean = strokesOf(listOf(stroke.recordId)).filter { it.page == stroke.page && it.id != stroke.id }
        .sumOf { it.points.size.toLong() } + stroke.points.size <= INK_PAGE_BYTES

    fun added(row: DevicePlace): Shelf = copy(places = places + ((row.recordId to row.device) to row))

    /** A re-key's alias (9.2): written only when no row for [oldKey] exists, so the same file on two devices gives one row. */
    fun aliased(oldKey: String, newKey: String, clock: ShelfClock): Shelf =
        if (oldKey in aliases) this else copy(aliases = aliases + (oldKey to KeyAlias(oldKey, newKey, Stamp(clock.next(), clock.device))))

    /** W4: a rename writes only [clock]'s device's row, its `extra` kept. */
    fun renamed(name: String, clock: ShelfClock): Shelf {
        val device = clock.device
        val row = devices[device] ?: return this
        return copy(devices = devices + (device to row.copy(name = name, stamp = clock.past(clock.next(), row.stamp))))
    }

    /** A field edit made on a group (13.4): every member, one stamp past that field's newest on any member. */
    fun edited(members: Collection<ShelfId>, key: String, value: JsonElement, clock: ShelfClock): Shelf {
        val rows = members.mapNotNull(records::get)
        val stamp = clock.past(clock.next(), rows.mapNotNull { it.stamps[key] }.maxOrNull())
        return copy(records = records + rows.associate { it.id to it.edited(key, value, stamp) })
    }

    fun rowsOf(members: Collection<ShelfId>): List<DevicePlace> = places.values.filter { it.recordId in members }

    /** 13.5's place member: the member holding the first on-disk part's path ([pathMember]); with none, the prior place's member, else the survivor. */
    fun placeMember(members: Collection<ShelfId>, device: ShelfId, pathMember: ShelfId?): ShelfId = pathMember ?: priorRow(members, device)?.recordId ?: members.min()

    /** W1, a move by [clock]'s device to [place] (a turn, a seek, an Undo's prior place, Start over's start); [pathMember] null when no part is on disk. */
    fun moved(members: Collection<ShelfId>, pathMember: ShelfId?, place: Place, clock: ShelfClock): Shelf {
        val device = clock.device
        val member = placeMember(members, device, pathMember)
        val row = places[member to device]
        val at = clock.next()
        val savedAt = clock.past(at, rowsOf(members).mapNotNull { it.savedAt }.maxOrNull())
        val now = clock.now()
        val here = pathMember != null
        return added(
            DevicePlace(
                recordId = member,
                device = device,
                place = place,
                savedAt = savedAt,
                fileHere = if (here) true else row?.fileHere ?: false,
                reportedAt = if (here || row == null) now else row.reportedAt,
                stamp = clock.past(at, row?.stamp),
                format = row?.format ?: 1,
                extra = row?.extra ?: NO_EXTRA,
            ),
        )
    }

    /**
     * Remove from shelf ([removed] true) or its Undo (4.1): `removed` on every member, and a tombstone on each content key
     * of the group's parts as stored, one stamp past the newest tombstone that resolves to the same key (9.2 step 2).
     */
    fun removal(members: Collection<ShelfId>, removed: Boolean, clock: ShelfClock): Shelf {
        val stones = parts.values.filter { it.recordId in members }.map { it.key }.distinct().associateWith { key ->
            val row = tombstones[key]
            val newest = tombstones.values.filter { resolved(it.key) == resolved(key) }.maxOfOrNull { it.stamp }
            RecordTombstone(key, removed, clock.past(clock.next(), newest), row?.format ?: 1, row?.extra ?: NO_EXTRA)
        }
        return edited(members, "removed", JsonPrimitive(removed), clock).copy(tombstones = tombstones + stones)
    }

    /** Start over: one W1 to [start] on the place member, and `finishedAt` null on every member (13.4, 13.5). */
    fun startedOver(members: Collection<ShelfId>, pathMember: ShelfId?, start: Place, clock: ShelfClock): Shelf =
        moved(members, pathMember, start, clock).edited(members, "finishedAt", JsonNull, clock)

    /** W2, [clock]'s device's presence at a `Ready` library read; [pathMember] null when no path of the group is on disk. */
    fun reported(members: Collection<ShelfId>, pathMember: ShelfId?, clock: ShelfClock): Shelf {
        val device = clock.device
        val now = clock.now()
        val written = if (pathMember != null) {
            val row = places[pathMember to device]
            when {
                row == null -> listOf(DevicePlace(pathMember, device, null, null, true, now, Stamp(clock.next(), device)))
                !row.fileHere || now - row.reportedAt > WEEK_MS -> listOf(row.copy(fileHere = true, reportedAt = now, stamp = clock.past(clock.next(), row.stamp)))
                else -> emptyList()
            }
        } else {
            rowsOf(members).filter { it.device == device && it.fileHere }.map { it.copy(fileHere = false, reportedAt = now, stamp = clock.past(clock.next(), it.stamp)) }
        }
        return written.fold(this, Shelf::added)
    }

    /** A play or reading run saved as it goes (2.2): the same [id] again with a later [end], a newer stamp and its `extra` kept; an e-book's [pages] shown, kept when a save names none. */
    fun ran(id: ShelfId, recordId: ShelfId, start: Long, end: Long, activeMs: Long, fromMs: Long?, toMs: Long?, clock: ShelfClock, pages: List<Int>? = null): Shelf {
        val row = sessions[id]
        val stamp = clock.past(clock.next(), row?.stamp)
        return copy(sessions = sessions + (id to ReadSession(id, recordId, clock.device, start, end, activeMs, fromMs, toMs, stamp, row?.format ?: 1, row?.extra ?: NO_EXTRA, pages ?: row?.pages)))
    }

    /** `readMs` (13.7): every run's time on any member, from every device. */
    fun readMs(members: Collection<ShelfId>): Long = sessions.values.filter { it.recordId in members }.sumOf { it.activeMs }

    /** R1: the newest known place over every member and device; null is the start of the book. */
    fun groupPlace(members: Collection<ShelfId>): DevicePlace? = rowsOf(members).filter(::isKnownPlace).maxByOrNull { it.savedAt!! }

    /** R2: where the book opens, the device the continue toast names (files here only), and Undo's prior place. */
    fun opened(members: Collection<ShelfId>, device: ShelfId, filesHere: Boolean): Opened {
        val r1 = groupPlace(members)
        val from = r1?.device?.takeIf { filesHere && it != device }?.let(::nameOf)
        return Opened(r1?.place, from, priorRow(members, device)?.place?.takeIf { from != null })
    }

    /** R3: one line per device with a known place, at its newest, newest first. */
    fun placesList(members: Collection<ShelfId>): List<PlaceLine> = rowsOf(members).filter(::isKnownPlace).groupBy { it.device }
        .map { (device, rows) -> rows.maxBy { it.savedAt!! }.let { PlaceLine(device, nameOf(device), it.place!!, it.savedAt!!) } }
        .sortedByDescending { it.savedAt }

    /** R4: with no file here, each listed other device whose row on any member says its file is there, newest report first. */
    fun onYour(members: Collection<ShelfId>, device: ShelfId, listed: Set<ShelfId>, filesHere: Boolean): List<OnDevice> {
        if (filesHere) return emptyList()
        return rowsOf(members).filter { it.fileHere && it.device != device && it.device in listed }.groupBy { it.device }
            .map { (other, rows) -> OnDevice(other, nameOf(other), rows.maxOf { it.reportedAt }) }
            .sortedByDescending { it.checkedAt }
    }

    private fun priorRow(members: Collection<ShelfId>, device: ShelfId): DevicePlace? = rowsOf(members).filter { it.device == device && isKnownPlace(it) }.maxByOrNull { it.savedAt!! }

    private fun nameOf(device: ShelfId): String = devices[device]?.name ?: ANOTHER_DEVICE
}

data class Opened(val place: Place?, val from: String?, val undo: Place?)

data class PlaceLine(val device: ShelfId, val name: String, val place: Place, val savedAt: Stamp)

data class OnDevice(val device: ShelfId, val name: String, val checkedAt: Long)

/** 13.4's reading of the pairs: each record's group, members sorted so the first is the survivor, and the records the book page asks about. */
data class Identity(val groups: Map<ShelfId, List<ShelfId>>, val asking: Set<ShelfId>) {
    fun groupOf(id: ShelfId): List<ShelfId> = groups[id] ?: listOf(id)
}

/** One content key of a group (13.4): `index` and `title` by their newest stamps over the rows holding it, the longest `length`. */
data class GroupPart(val key: String, val index: Long?, val title: String?, val length: Long, val holders: List<ShelfId>)

/** A part key read through the key aliases (9.2). */
fun Shelf.resolved(key: String): String = aliases[key]?.newKey ?: key

/** [id]'s own keyed parts' keys. */
fun Shelf.keysOf(id: ShelfId): Set<String> = parts.values.filter { it.recordId == id }.mapTo(mutableSetOf()) { resolved(it.key) }

/**
 * 13.4 rule 2, from each record's own keyed parts: audiobooks when one's keys hold the other's (Full, Grown) or the shared
 * keys are more than half of each (Majority); e-books of one format on a shared key or a shared text layer above 3.2's floor.
 */
fun Shelf.autoHolds(x: ShelfId, y: ShelfId): Boolean {
    val kind = records[x]?.kind ?: return false
    if (kind != records[y]?.kind) return false
    val kx = keysOf(x)
    val ky = keysOf(y)
    if (kx.isEmpty() || ky.isEmpty()) return false
    return if (kind in EBOOKS) kx.any { it in ky } || layersAbove(kx).any { it in layersAbove(ky) } else audioMatch(kx, ky)
}

/** A live audiobook on disk at a library read (3.1): its parts in live order, each with its key once the background job has hashed it. */
data class LiveBook(val path: String, val title: String, val parts: List<LivePart>)

data class LivePart(val path: String, val key: String?, val length: Long)

/** A question a library read leaves on the book page (3.1). */
sealed interface Ask {
    /** Mixed: [record], the live book's own record, shares parts with the group of [other]; the answer is a pair answer. */
    data class Mixed(val record: ShelfId, val other: ShelfId) : Ask

    /** Conflict: the live book at [book] matches each of [groups] (their survivors), or a group another live book matches too. */
    data class Conflict(val book: String, val groups: List<ShelfId>) : Ask
}

/**
 * A library read's result (3.1): the shelf with what it wrote, each attached book's group survivor by the book's path,
 * each keyed part's member and key by the part's path, the keys of an attached group not on this phone, and the questions.
 */
data class LibraryRead(val shelf: Shelf, val attached: Map<String, ShelfId>, val paths: Map<String, Pair<ShelfId, String>>, val missing: Map<ShelfId, Set<String>>, val asks: List<Ask>)

/**
 * 3.1 at a `Ready` library read, against groups (13.4): a book attaches to the one group it matches Full, Grown or Majority,
 * its new parts joining the member holding most of its keys (ties to the lowest id) at their live index; a Conflict asks
 * until [picks] (this device's, by book path and a member's id, chosen or rejected) answers it for any member of the
 * group (a file that matched two groups, or a group another live book matched too, never attaches without a "Same",
 * whatever the others were told), and a rejected copy, or one whose group another live copy was picked for, is left
 * alone; otherwise a new record unless every
 * key is tombstoned, asking Mixed about each group it shares parts with and no answer joins or cuts. A part not keyed yet
 * takes part in nothing.
 */
fun Shelf.libraryRead(books: List<LiveBook>, picks: Map<Pair<String, ShelfId>, Boolean>, random: SecureRandom, clock: ShelfClock): LibraryRead {
    val identity = identity()
    val groups = records.keys.map(identity::groupOf).distinct().associateBy { it.first() }
    val ownKeys = parts.values.groupBy({ it.recordId }, { resolved(it.key) }).mapValues { it.value.toSet() }
    val holders = parts.values.groupBy({ resolved(it.key) }, { it.recordId })
    val groupKeys = groups.mapValues { (_, members) -> members.flatMap { ownKeys[it].orEmpty() }.toSet() }
    val live = books.associateWith { book -> book.parts.mapNotNull { it.key?.let(::resolved) }.toSet() }
    val pick = { path: String, group: ShelfId ->
        val answers = groups.getValue(group).mapNotNull { picks[path to it] }
        if (true in answers) true else if (false in answers) false else null
    }
    val sharing = live.mapValues { (_, keys) -> keys.flatMap { holders[it].orEmpty() }.map { identity.groupOf(it).first() }.filter { it in groups }.toSet() }
    val matched = live.mapValues { (book, keys) -> sharing.getValue(book).filter { audioMatch(keys, groupKeys.getValue(it)) } }
    // Each group's chosen live copy (the last in library order when two were): another copy matching it is left to
    // Duplicates (3.1) for this read only, so once the chosen copy's files go the other attaches.
    val chosen = live.keys.flatMap { book -> matched.getValue(book).filter { pick(book.path, it) == true }.map { it to book.path } }.toMap()
    val candidates = live.mapValues { (book, _) -> matched.getValue(book).filter { pick(book.path, it) != false && (chosen[it] ?: book.path) == book.path }.sorted() }
    val claims = matched.values.flatten().groupingBy { it }.eachCount()
    val rejected = picks.filterValues { !it }.keys.filter { (path, id) -> identity.groupOf(id).first().let { it in groups && pick(path, it) == false } }.mapTo(mutableSetOf()) { it.first }
    val made = mutableMapOf<ShelfId, ShelfRecord>()
    val added = mutableMapOf<Pair<ShelfId, String>, RecordPart>()
    val attached = mutableMapOf<String, ShelfId>()
    val paths = mutableMapOf<String, Pair<ShelfId, String>>()
    val missing = mutableMapOf<ShelfId, Set<String>>()
    val asks = mutableListOf<Ask>()
    for (book in books.filter { live.getValue(it).isNotEmpty() }) {
        val keys = live.getValue(book)
        val mine = candidates.getValue(book)
        val group = mine.firstOrNull { pick(book.path, it) == true } ?: mine.singleOrNull()?.takeIf { claims[it] == 1 && matched.getValue(book).size == 1 }
        val others = sharing.getValue(book).filter { pick(book.path, it) != false }
        when {
            group != null -> {
                val members = groups.getValue(group)
                val target = members.maxWith(compareBy<ShelfId> { member -> ownKeys[member].orEmpty().count { it in keys } }.thenByDescending { it })
                book.parts.withIndex().filter { it.value.key != null && resolved(it.value.key!!) !in groupKeys.getValue(group) }.forEach { (index, part) ->
                    added[target to part.key!!] = RecordPart(target, part.key, JsonObject(mapOf("index" to JsonPrimitive(index), "length" to JsonPrimitive(part.length))), emptyMap())
                }
                book.parts.filter { it.key != null }.forEach { part -> paths[part.path] = (holders[resolved(part.key!!)].orEmpty().filter { it in members }.minOrNull() ?: target) to part.key }
                (groupKeys.getValue(group) - keys).takeIf { it.isNotEmpty() }?.let { missing[group] = it }
                attached[book.path] = group
                asks += mixed(group, others, identity)
            }
            mine.isNotEmpty() -> asks += Ask.Conflict(book.path, mine)
            book.path in rejected || matched.getValue(book).any { (chosen[it] ?: book.path) != book.path } || keys.all(::keyRemoved) -> Unit
            else -> {
                val id = ShelfId.random(random)
                val stamp = Stamp(clock.next(), clock.device)
                made[id] = ShelfRecord(id, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"), "title" to JsonPrimitive(book.title), "addedAt" to JsonPrimitive(clock.now()))), mapOf("title" to stamp))
                book.parts.withIndex().filter { it.value.key != null }.forEach { (index, part) ->
                    added[id to part.key!!] = RecordPart(id, part.key, JsonObject(mapOf("index" to JsonPrimitive(index), "length" to JsonPrimitive(part.length))), emptyMap())
                    paths[part.path] = id to part.key
                }
                attached[book.path] = id
                asks += mixed(id, others, identity)
            }
        }
    }
    return LibraryRead(copy(records = records + made, parts = parts + added), attached, paths, missing, asks)
}

/**
 * An e-book file of [kind] opened or found here (4.1; 3.2's Same bytes): the group holding its [key], its removal undone
 * as Add a book does when it was removed, else a new record with the file as its one part (its pages are the reader's to
 * write, once it opens the file). The shelf, and the group's survivor.
 */
fun Shelf.ebookOpened(kind: String, key: String, size: Long, title: String, random: SecureRandom, clock: ShelfClock): Pair<Shelf, ShelfId> {
    parts.values.firstOrNull { resolved(it.key) == key && records[it.recordId]?.kind == kind }?.let { part ->
        val members = identity().groupOf(part.recordId)
        return (if (members.all(::shownRemoved)) removal(members, false, clock) else this) to members.first()
    }
    val id = ShelfId.random(random)
    val fields = mapOf("kind" to JsonPrimitive(kind), "title" to JsonPrimitive(title.take(TITLE_CHARS)), "addedAt" to JsonPrimitive(clock.now()))
    val part = mapOf("index" to JsonPrimitive(0), "size" to JsonPrimitive(size))
    return copy(records = records + (id to ShelfRecord(id, JsonObject(fields), mapOf("title" to Stamp(clock.next(), clock.device)))), parts = parts + ((id to key) to RecordPart(id, key, JsonObject(part), emptyMap()))) to id
}

/** Mixed questions for [group]: each of [others], the groups sharing a key with its live book, with no person answer between their members. */
private fun Shelf.mixed(group: ShelfId, others: Collection<ShelfId>, identity: Identity): List<Ask.Mixed> =
    others.filter { it != group }.sorted().filter { other ->
        val ours = identity.groupOf(group)
        val theirs = identity.groupOf(other)
        pairs.values.none { pair -> pair.answer != null && (pair.a in ours && pair.b in theirs || pair.a in theirs && pair.b in ours) }
    }.map { Ask.Mixed(group, it) }

/** 13.4 rules 1 to 5 over the stored pairs, the same on every device. */
fun Shelf.identity(): Identity {
    val person = pairs.values.filter { it.answer == true }
    val cuts = pairs.values.filter { it.answer == false }
    val autos = pairs.values.filter { it.answer == null && it.auto }
    val autoGroups = components(autos)
    val failing = autoGroups.values.toSet().filter { group -> group.any { x -> group.any { y -> x < y && !autoHolds(x, y) } } }.flatten().toSet()
    val joined = components(person + autos.filter { it.a !in failing })
    val cut = joined.values.toSet().filter { group -> cuts.any { it.a in group && it.b in group } }.flatten().toSet()
    return Identity(joined.filterKeys { it !in cut }, failing + cut)
}

/** The person's answer on the pair of [x] and [y] (13.4): a manual link writes `true`, "These are different books" `false`. */
fun Shelf.answered(x: ShelfId, y: ShelfId, same: Boolean, clock: ShelfClock): Shelf = pairEdited(x, y, "answer", JsonPrimitive(same), clock)

/**
 * 13.4's "when `auto` is written": once per pair of records this device holds whose predicate holds, neither removed and
 * neither with a part this device has not keyed yet ([keyless]).
 */
fun Shelf.autoWritten(keyless: Set<ShelfId>, clock: ShelfClock): Shelf {
    val byKey = parts.values.groupBy({ resolved(it.key) }, { it.recordId }) + textHashes.groupBy({ "${it.layer} ${it.hash}" }, { it.partKey }).mapValues { (_, keys) ->
        parts.values.filter { resolved(it.key) in keys }.map { it.recordId }
    }
    val candidates = byKey.values.flatMap { ids -> ids.distinct().sorted().let { sorted -> sorted.flatMap { x -> sorted.filter { it > x }.map { x to it } } } }.toSet()
    return candidates.filter { (x, y) ->
        pairs[x to y]?.auto != true && x !in keyless && y !in keyless && !shownRemoved(x) && !shownRemoved(y) && autoHolds(x, y)
    }.fold(this) { shelf, (x, y) -> shelf.pairEdited(x, y, "auto", JsonPrimitive(true), clock) }
}

/** The group's parts once per content key, ordered by `index`, ties by key (13.4). */
fun Shelf.groupParts(members: Collection<ShelfId>): List<GroupPart> = parts.values.filter { it.recordId in members }.groupBy { resolved(it.key) }
    .map { (key, rows) ->
        val fields = rows.map { it.fields to it.stamps }.reduce { (fa, sa), (fb, sb) -> mergedFields(fa, sa, fb, sb) }.first
        GroupPart(key, fields.number("index"), fields.text("title"), rows.maxOf { it.length }, rows.map { it.recordId }.sorted())
    }
    .sortedWith(compareBy<GroupPart, Long?>(nullsLast()) { it.index }.thenBy { it.key })

/** The group's duration: each part's longest length, summed (13.4). */
fun Shelf.groupLength(members: Collection<ShelfId>): Long = groupParts(members).sumOf { it.length }

/** A field read over a group (13.4): the value with the newest stamp on any member. */
fun Shelf.groupField(members: Collection<ShelfId>, key: String): JsonElement? =
    members.mapNotNull(records::get).filter { key in it.fields }.maxWithOrNull(compareBy<ShelfRecord, Stamp?>(nullsFirst()) { it.stamps[key] })?.fields?.get(key)

/** A part field edited on a group (13.4): every member row holding [key], one stamp past that field's newest on those rows. */
fun Shelf.partEdited(members: Collection<ShelfId>, key: String, field: String, value: JsonElement, clock: ShelfClock): Shelf {
    val rows = parts.values.filter { it.recordId in members && resolved(it.key) == key }
    val stamp = clock.past(clock.next(), rows.mapNotNull { it.stamps[field] }.maxOrNull())
    return copy(parts = parts + rows.associate { (it.recordId to it.key) to it.edited(field, value, stamp) })
}

/** 13.5's place member when a part is on disk: the member holding the path of the group's first part, in group order, whose key is in [onDisk]. */
fun Shelf.placePath(members: Collection<ShelfId>, onDisk: Set<String>): ShelfId? = groupParts(members).firstOrNull { it.key in onDisk }?.let { pathMember(members, it.key) }

/** The member a live file with [key] belongs to, and new rows opened from it (13.4): the one holding the key, the lowest id when several do. */
fun Shelf.pathMember(members: Collection<ShelfId>, key: String): ShelfId? = parts.values.filter { it.recordId in members && resolved(it.key) == key }.minOfOrNull { it.recordId }

/** 3.1's Full, Grown and Majority, and 13.4's audiobook predicate: one key set holds the other, or the shared keys are more than half of each. */
private fun audioMatch(a: Set<String>, b: Set<String>): Boolean {
    val shared = a.count { it in b }
    return shared > 0 && (a.containsAll(b) || b.containsAll(a) || shared * 2 > a.size && shared * 2 > b.size)
}

private fun mergedPair(a: RecordPair, b: RecordPair): RecordPair =
    mergedFields(a.fields, a.stamps, b.fields, b.stamps).let { (fields, stamps) -> RecordPair(a.a, a.b, fields, stamps, maxOf(a.format, b.format)) }

/** Pairs by their ids in unsigned order (13.4): one that came with its ids reversed is turned round and merged with its twin. */
fun Map<Pair<ShelfId, ShelfId>, RecordPair>.ordered(): Map<Pair<ShelfId, ShelfId>, RecordPair> =
    values.map { if (it.a < it.b) it else it.copy(a = it.b, b = it.a) }.groupBy { it.a to it.b }.mapValues { (_, same) -> same.reduce(::mergedPair) }

private fun Shelf.pairEdited(x: ShelfId, y: ShelfId, key: String, value: JsonElement, clock: ShelfClock): Shelf {
    val (a, b) = if (x < y) x to y else y to x
    val pair = pairs[a to b] ?: RecordPair(a, b, NO_EXTRA, emptyMap())
    return copy(pairs = pairs + ((a to b) to pair.edited(key, value, clock.past(clock.next(), pair.stamps[key]))))
}

private fun Shelf.layersAbove(keys: Set<String>): Set<Pair<String, String>> = textHashes.filter { hash ->
    val pages = parts.values.firstOrNull { resolved(it.key) == hash.partKey }?.fields?.number("pages") ?: 1
    hash.partKey in keys && hash.letters >= MIN_LETTERS && hash.letters >= MIN_LETTERS_A_PAGE * pages
}.mapTo(mutableSetOf()) { it.layer to it.hash }

/** Each record joined by [edges] to its component, sorted. */
private fun components(edges: List<RecordPair>): Map<ShelfId, List<ShelfId>> {
    val next = mutableMapOf<ShelfId, MutableSet<ShelfId>>()
    edges.forEach { next.getOrPut(it.a) { mutableSetOf() }.add(it.b); next.getOrPut(it.b) { mutableSetOf() }.add(it.a) }
    val found = mutableMapOf<ShelfId, List<ShelfId>>()
    for (start in next.keys) {
        if (start in found) continue
        val seen = mutableSetOf(start)
        val queue = ArrayDeque(listOf(start))
        while (queue.isNotEmpty()) next.getValue(queue.removeFirst()).forEach { if (seen.add(it)) queue.add(it) }
        val group = seen.sorted()
        group.forEach { found[it] = group }
    }
    return found
}

/** Stamped fields merged per key (13.6): the newer stamp's value; a key on one side only is kept; an unstamped key is fixed at creation. */
fun mergedFields(a: JsonObject, aStamps: Map<String, Stamp>, b: JsonObject, bStamps: Map<String, Stamp>): Pair<JsonObject, Map<String, Stamp>> {
    val fields = mutableMapOf<String, JsonElement>()
    val stamps = mutableMapOf<String, Stamp>()
    for (key in a.keys + b.keys + aStamps.keys + bStamps.keys) {
        val sa = aStamps[key]
        val sb = bStamps[key]
        val fromA = when {
            sa != null && sb != null && sa != sb -> sa > sb
            sa != null && sb == null -> true
            sa == null && sb != null -> false
            else -> b[key] == null || a[key] != null && a[key].toString() >= b[key].toString()
        }
        (if (fromA) a[key] else b[key])?.let { fields[key] = it }
        (if (fromA) sa else sb)?.let { stamps[key] = it }
    }
    return JsonObject(fields) to stamps
}

private const val WEEK_MS: Long = 7 * DAY_MS

/** 2.2's cap on a title. */
private const val TITLE_CHARS = 200

/** 3.2's floor for a text layer to count for identity: 1,000 letters, and 100 a page. */
private const val MIN_LETTERS: Long = 1_000
private const val MIN_LETTERS_A_PAGE: Long = 100

private val EBOOKS = setOf("PDF", "EPUB")

private val NO_EXTRA = JsonObject(emptyMap())

private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false

private fun JsonObject.number(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

private fun JsonObject.real(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

private fun isKnownPlace(row: DevicePlace): Boolean = row.savedAt != null && row.place != null && row.place !is Place.Unknown

/** The copy with the newer stamp; equal stamps (one write) give equal rows, and their text breaks any other tie alike everywhere. */
private fun <T> newer(a: T, b: T, stamp: (T) -> Stamp): T = when {
    stamp(a) > stamp(b) -> a
    stamp(b) > stamp(a) -> b
    a.toString() >= b.toString() -> a
    else -> b
}

private fun <K, V> Map<K, V>.unionWith(other: Map<K, V>, pick: (V, V) -> V): Map<K, V> = (keys + other.keys).associateWith { key ->
    val a = this[key]
    val b = other[key]
    if (a == null) b!! else if (b == null) a else pick(a, b)
}
