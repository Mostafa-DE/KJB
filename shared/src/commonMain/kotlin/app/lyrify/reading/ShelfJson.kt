package app.lyrify.reading

import app.lyrify.backup.JsonFields.flag
import app.lyrify.backup.JsonFields.int
import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.backup.JsonFields.long
import app.lyrify.backup.JsonFields.text
import kotlin.io.encoding.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okio.IOException

/**
 * Every shelf row as JSON and back (S7): `format`, `extra` and stamps as stored, ink points and cover bytes as base64,
 * `opaque` rows verbatim. A row whose `format` this KJB does not know becomes an `OpaqueRow` (13.6).
 */
object ShelfJson {
    /** A cover as it travels (9.1): its sha, its stored bytes' size, and the bytes, read only when its part is built. */
    class Cover(val coverSha: String, val size: Long, val bytes: () -> ByteArray)

    /**
     * A part as read: its rows, its covers, how many rows of each kind from a newer KJB this KJB leaves out, and how many
     * opaque rows it leaves out as damaged (their json not an object).
     */
    class Part(val shelf: Shelf, val covers: List<Cover>, val skipped: Map<String, Int>, val damaged: Int)

    /**
     * The shelf as parts of at most [partBytes] each (UTF-8; one row bigger alone has a part of its own), table by table
     * with the covers last, packed as BackupSections.plays packs its parts. Each part is built when called, reading only
     * its own covers' bytes, and throws when one of them cannot be read or is not the size it was packed at.
     */
    fun parts(shelf: Shelf, covers: List<Cover>, partBytes: Int): List<() -> String> {
        val rows = mutableListOf<Pair<String, () -> JsonObject>>()
        val sizes = mutableListOf<Long>()
        fun add(table: String, json: () -> JsonObject, size: Long = json().toString().encodeToByteArray().size.toLong()) {
            rows += table to json
            sizes += size
        }
        shelf.records.values.forEach { add("records", { stamped(listOf("id" to it.id.hex), it.fields, it.stamps, it.format) }) }
        shelf.places.values.forEach {
            add("places", {
                row(
                    "recordId" to JsonPrimitive(it.recordId.hex), "device" to JsonPrimitive(it.device.hex),
                    "place" to it.place?.toJson(), "savedAt" to it.savedAt?.let(::stampText),
                    "fileHere" to JsonPrimitive(it.fileHere), "reportedAt" to JsonPrimitive(it.reportedAt),
                    "stamp" to stampText(it.stamp), "format" to JsonPrimitive(it.format), "extra" to it.extra,
                )
            })
        }
        shelf.devices.values.forEach {
            add("devices", {
                row(
                    "device" to JsonPrimitive(it.device.hex), "name" to JsonPrimitive(it.name), "kind" to JsonPrimitive(it.kind),
                    "stamp" to stampText(it.stamp), "format" to JsonPrimitive(it.format), "extra" to it.extra,
                )
            })
        }
        shelf.parts.values.forEach { add("parts", { stamped(listOf("recordId" to it.recordId.hex, "key" to it.key), it.fields, it.stamps, it.format) }) }
        shelf.annotations.values.forEach { add("annotations", { stamped(listOf("id" to it.id.hex, "recordId" to it.recordId.hex), it.fields, it.stamps, it.format) }) }
        shelf.ink.values.forEach {
            add("ink", {
                row(
                    "id" to JsonPrimitive(it.id.hex), "recordId" to JsonPrimitive(it.recordId.hex), "page" to JsonPrimitive(it.page),
                    "createdAt" to JsonPrimitive(it.createdAt), "points" to JsonPrimitive(Base64.encode(it.points)),
                    "deleted" to JsonPrimitive(it.deleted), "stamp" to stampText(it.deletedStamp), "format" to JsonPrimitive(it.format), "extra" to it.extra,
                )
            })
        }
        shelf.sessions.values.forEach {
            add("sessions", {
                row(
                    "id" to JsonPrimitive(it.id.hex), "recordId" to JsonPrimitive(it.recordId.hex), "device" to JsonPrimitive(it.device.hex),
                    "start" to JsonPrimitive(it.start), "end" to JsonPrimitive(it.end), "activeMs" to JsonPrimitive(it.activeMs),
                    "fromMs" to it.fromMs?.let(::JsonPrimitive), "toMs" to it.toMs?.let(::JsonPrimitive),
                    "pages" to it.pages?.let { pages -> JsonArray(pages.map(::JsonPrimitive)) },
                    "stamp" to stampText(it.stamp), "format" to JsonPrimitive(it.format), "extra" to it.extra,
                )
            })
        }
        shelf.tombstones.values.forEach {
            add("tombstones", {
                row("key" to JsonPrimitive(it.key), "removed" to JsonPrimitive(it.removed), "stamp" to stampText(it.stamp), "format" to JsonPrimitive(it.format), "extra" to it.extra)
            })
        }
        shelf.aliases.values.forEach {
            add("aliases", {
                row("oldKey" to JsonPrimitive(it.oldKey), "newKey" to JsonPrimitive(it.newKey), "stamp" to stampText(it.stamp), "format" to JsonPrimitive(it.format), "extra" to it.extra)
            })
        }
        shelf.textHashes.forEach {
            add("textHashes", { row("partKey" to JsonPrimitive(it.partKey), "layer" to JsonPrimitive(it.layer), "hash" to JsonPrimitive(it.hash), "letters" to JsonPrimitive(it.letters)) })
        }
        shelf.pairs.values.forEach { add("pairs", { stamped(listOf("a" to it.a.hex, "b" to it.b.hex), it.fields, it.stamps, it.format) }) }
        shelf.opaque.values.forEach {
            add("opaque", { row("type" to JsonPrimitive(it.type), "id" to JsonPrimitive(it.id), "format" to JsonPrimitive(it.format), "json" to JsonPrimitive(it.json)) })
        }
        // Sized from its length, so sizing reads no bytes: base64 takes 4 bytes for every 3.
        covers.forEach {
            add(
                "covers",
                {
                    val bytes = it.bytes()
                    if (bytes.size.toLong() != it.size) throw IOException("cover ${it.coverSha}: ${bytes.size} bytes, packed at ${it.size}")
                    row("coverSha" to JsonPrimitive(it.coverSha), "bytes" to JsonPrimitive(Base64.encode(bytes)))
                },
                row("coverSha" to JsonPrimitive(it.coverSha), "bytes" to JsonPrimitive("")).toString().encodeToByteArray().size + 4 * ((it.size + 2) / 3),
            )
        }
        val partOf = IntArray(rows.size)
        var parts = 1
        var used = 0L
        sizes.forEachIndexed { index, size ->
            // Its JSON and the comma before it.
            if (used > 0 && used + size + 1 > partBytes - PART_FRAME_BYTES) {
                parts++
                used = 0
            }
            used += size + 1
            partOf[index] = parts - 1
        }
        return List(parts) { index ->
            { JsonObject(rows.indices.filter { partOf[it] == index }.groupBy({ rows[it].first }, { rows[it].second() }).mapValues { JsonArray(it.value) }).toString() }
        }
    }

    fun decode(text: String): Part? = try {
        val root = jsonObject(text) ?: return null
        val skipped = root.filterKeys { it !in TABLES }.mapValues { (_, rows) -> (rows as? JsonArray)?.size ?: 1 }
        var damaged = 0
        val opaque = mutableMapOf<Pair<String, String>, OpaqueRow>()
        val records = mutableMapOf<ShelfId, ShelfRecord>()
        objects(root, "records").forEach { obj ->
            val id = obj.text("id") ?: bad()
            if (formatOf(obj) != FORMAT) opaque["record" to id] = opaqueOf("record", id, formatOf(obj), obj)
            else records[ShelfId(id)] = ShelfRecord(ShelfId(id), fields(obj, RECORD_KEYS), stamps(obj["stamps"]), formatOf(obj))
        }
        val parts = mutableMapOf<Pair<ShelfId, String>, RecordPart>()
        objects(root, "parts").forEach { obj ->
            val recordId = obj.text("recordId") ?: bad()
            val key = obj.text("key") ?: bad()
            val id = "${recordId.length}:$recordId$key"
            if (formatOf(obj) != FORMAT) opaque["part" to id] = opaqueOf("part", id, formatOf(obj), obj)
            else parts[ShelfId(recordId) to key] = RecordPart(ShelfId(recordId), key, fields(obj, PART_KEYS, PART_DROP), stamps(obj["stamps"]), formatOf(obj))
        }
        val places = mutableMapOf<Pair<ShelfId, ShelfId>, DevicePlace>()
        objects(root, "places").forEach { obj ->
            val recordId = obj.text("recordId") ?: bad()
            val device = obj.text("device") ?: bad()
            val id = "$recordId:$device"
            if (formatOf(obj) != FORMAT) opaque["place" to id] = opaqueOf("place", id, formatOf(obj), obj)
            else places[ShelfId(recordId) to ShelfId(device)] = DevicePlace(
                ShelfId(recordId), ShelfId(device),
                when (val place = obj["place"]) {
                    null, is JsonNull -> null
                    is JsonObject -> Place.of(place)
                    else -> bad()
                },
                when (val saved = obj["savedAt"]) {
                    null, is JsonNull -> null
                    is JsonPrimitive -> stamp(saved.contentOrNull ?: bad())
                    else -> bad()
                },
                obj.flag("fileHere") ?: bad(), obj.long("reportedAt") ?: bad(), stamp(obj.text("stamp") ?: bad()), formatOf(obj), extra(obj, PLACE_KEYS),
            )
        }
        val devices = mutableMapOf<ShelfId, ShelfDevice>()
        objects(root, "devices").forEach { obj ->
            val device = obj.text("device") ?: bad()
            if (formatOf(obj) != FORMAT) opaque["device" to device] = opaqueOf("device", device, formatOf(obj), obj)
            else devices[ShelfId(device)] = ShelfDevice(ShelfId(device), obj.text("name") ?: bad(), obj.text("kind") ?: bad(), stamp(obj.text("stamp") ?: bad()), formatOf(obj), extra(obj, DEVICE_KEYS))
        }
        val annotations = mutableMapOf<ShelfId, Annotation>()
        objects(root, "annotations").forEach { obj ->
            val id = obj.text("id") ?: bad()
            val recordId = obj.text("recordId") ?: bad()
            if (formatOf(obj) != FORMAT) opaque["annotation" to id] = opaqueOf("annotation", id, formatOf(obj), obj)
            else annotations[ShelfId(id)] = Annotation(ShelfId(id), ShelfId(recordId), fields(obj, ANNOTATION_KEYS), stamps(obj["stamps"]), formatOf(obj))
        }
        val ink = mutableMapOf<ShelfId, InkStroke>()
        objects(root, "ink").forEach { obj ->
            val id = obj.text("id") ?: bad()
            val recordId = obj.text("recordId") ?: bad()
            if (formatOf(obj) != FORMAT) opaque["ink" to id] = opaqueOf("ink", id, formatOf(obj), obj)
            else ink[ShelfId(id)] = InkStroke(
                ShelfId(id), ShelfId(recordId), obj.int("page") ?: bad(), obj.long("createdAt") ?: bad(), Base64.decode(obj.text("points") ?: bad()),
                obj.flag("deleted") ?: bad(), stamp(obj.text("stamp") ?: bad()), formatOf(obj), extra(obj, INK_KEYS),
            )
        }
        val sessions = mutableMapOf<ShelfId, ReadSession>()
        objects(root, "sessions").forEach { obj ->
            val id = obj.text("id") ?: bad()
            val recordId = obj.text("recordId") ?: bad()
            val device = obj.text("device") ?: bad()
            if (formatOf(obj) != FORMAT) opaque["session" to id] = opaqueOf("session", id, formatOf(obj), obj)
            else sessions[ShelfId(id)] = ReadSession(
                ShelfId(id), ShelfId(recordId), ShelfId(device), obj.long("start") ?: bad(), obj.long("end") ?: bad(), obj.long("activeMs") ?: bad(),
                longOrNull(obj["fromMs"]), longOrNull(obj["toMs"]), stamp(obj.text("stamp") ?: bad()), formatOf(obj), extra(obj, SESSION_KEYS),
                when (val pages = obj["pages"]) {
                    null, is JsonNull -> null
                    is JsonArray -> pages.map { (it as? JsonPrimitive)?.intOrNull ?: bad() }
                    else -> bad()
                },
            )
        }
        val tombstones = mutableMapOf<String, RecordTombstone>()
        objects(root, "tombstones").forEach { obj ->
            val key = obj.text("key") ?: bad()
            if (formatOf(obj) != FORMAT) opaque["tombstone" to key] = opaqueOf("tombstone", key, formatOf(obj), obj)
            else tombstones[key] = RecordTombstone(key, obj.flag("removed") ?: bad(), stamp(obj.text("stamp") ?: bad()), formatOf(obj), extra(obj, TOMBSTONE_KEYS))
        }
        val aliases = mutableMapOf<String, KeyAlias>()
        objects(root, "aliases").forEach { obj ->
            val oldKey = obj.text("oldKey") ?: bad()
            if (formatOf(obj) != FORMAT) opaque["alias" to oldKey] = opaqueOf("alias", oldKey, formatOf(obj), obj)
            else aliases[oldKey] = KeyAlias(oldKey, obj.text("newKey") ?: bad(), stamp(obj.text("stamp") ?: bad()), formatOf(obj), extra(obj, ALIAS_KEYS))
        }
        val pairs = mutableMapOf<Pair<ShelfId, ShelfId>, RecordPair>()
        objects(root, "pairs").forEach { obj ->
            val a = obj.text("a") ?: bad()
            val b = obj.text("b") ?: bad()
            val id = "$a:$b"
            if (formatOf(obj) != FORMAT) opaque["pair" to id] = opaqueOf("pair", id, formatOf(obj), obj)
            else {
                val left = ShelfId(a)
                val right = ShelfId(b)
                val pair = if (left < right) RecordPair(left, right, fields(obj, PAIR_KEYS), stamps(obj["stamps"]), formatOf(obj))
                else RecordPair(right, left, fields(obj, PAIR_KEYS), stamps(obj["stamps"]), formatOf(obj))
                pairs[pair.a to pair.b] = pair
            }
        }
        // A row that clean-up or export cannot read would stop every later one.
        objects(root, "opaque").forEach { obj ->
            val row = OpaqueRow(obj.text("type") ?: bad(), obj.text("id") ?: bad(), obj.int("format") ?: bad(), obj.text("json") ?: bad())
            if (jsonObject(row.json) == null) damaged++ else opaque[row.type to row.id] = row
        }
        val textHashes = objects(root, "textHashes").map { obj ->
            TextHash(obj.text("partKey") ?: bad(), obj.text("layer") ?: bad(), obj.text("hash") ?: bad(), obj.long("letters") ?: bad())
        }.toSet()
        val covers = objects(root, "covers").map { obj -> Base64.decode(obj.text("bytes") ?: bad()).let { bytes -> Cover(obj.text("coverSha") ?: bad(), bytes.size.toLong()) { bytes } } }
        Part(
            Shelf(records, places, devices, parts, annotations, ink, sessions, tombstones, aliases, textHashes, pairs, opaque),
            covers,
            skipped,
            damaged,
        )
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SerializationException) {
        null
    }

    private fun stamped(ids: List<Pair<String, String>>, fields: JsonObject, stamps: Map<String, Stamp>, format: Int): JsonObject =
        JsonObject(ids.associate { it.first to JsonPrimitive(it.second) } + mapOf("format" to JsonPrimitive(format), "fields" to fields, "stamps" to JsonObject(stamps.mapValues { stampText(it.value) })))

    private fun row(vararg fields: Pair<String, JsonElement?>): JsonObject = JsonObject(fields.mapNotNull { (key, value) -> value?.let { key to it } }.toMap())

    private fun stampText(stamp: Stamp): JsonPrimitive = JsonPrimitive("${stamp.at}:${stamp.device.hex}")

    private fun objects(root: JsonObject, key: String): List<JsonObject> {
        val value = root[key] ?: return emptyList()
        val array = value as? JsonArray ?: bad()
        return array.map { it as? JsonObject ?: bad() }
    }

    private fun fields(obj: JsonObject, known: Set<String>, drop: Set<String> = emptySet()): JsonObject {
        val stored = when (val value = obj["fields"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> value
            else -> bad()
        }
        val extra = when (val value = obj["extra"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> value
            else -> bad()
        }
        return JsonObject(obj.filterKeys { it !in known && it !in drop } + extra + stored)
    }

    private fun extra(obj: JsonObject, known: Set<String>): JsonObject {
        val stored = when (val value = obj["extra"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> value
            else -> bad()
        }
        val rest = obj.filterKeys { it !in known }
        return if (rest.isEmpty()) stored else JsonObject(stored + rest)
    }

    private fun stamps(value: JsonElement?): Map<String, Stamp> {
        if (value == null) return emptyMap()
        val obj = value as? JsonObject ?: bad()
        return obj.mapValues { (_, element) -> stamp((element as? JsonPrimitive)?.contentOrNull ?: bad()) }
    }

    private fun stamp(text: String): Stamp {
        val at = text.substringBefore(':').toLongOrNull() ?: bad()
        val device = text.substringAfter(':', missingDelimiterValue = "")
        if (device.isEmpty()) bad()
        return Stamp(at, ShelfId(device))
    }

    private fun longOrNull(value: JsonElement?): Long? = when (value) {
        null, is JsonNull -> null
        is JsonPrimitive -> value.longOrNull ?: bad()
        else -> bad()
    }

    private fun formatOf(obj: JsonObject): Int {
        val value = obj["format"] ?: return FORMAT
        return (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: Int.MIN_VALUE
    }

    private fun opaqueOf(type: String, id: String, format: Int, obj: JsonObject) = OpaqueRow(type, id, format, obj.toString())

    private fun bad(): Nothing = throw IllegalArgumentException()

    private const val FORMAT = 1
    private val TABLES = setOf("records", "places", "devices", "parts", "annotations", "ink", "sessions", "tombstones", "aliases", "textHashes", "pairs", "opaque", "covers")

    /** A part's braces and every table's name with its brackets, at most. */
    private const val PART_FRAME_BYTES: Int = 256
    private val RECORD_KEYS = setOf("id", "format", "fields", "stamps", "extra")
    private val PART_KEYS = setOf("recordId", "key", "format", "fields", "stamps", "extra")
    private val PART_DROP = setOf("paths", "sketch")
    private val ANNOTATION_KEYS = setOf("id", "recordId", "format", "fields", "stamps", "extra")
    private val PAIR_KEYS = setOf("a", "b", "format", "fields", "stamps", "extra")
    private val PLACE_KEYS = setOf("recordId", "device", "place", "savedAt", "fileHere", "reportedAt", "stamp", "format", "extra")
    private val DEVICE_KEYS = setOf("device", "name", "kind", "stamp", "format", "extra")
    private val INK_KEYS = setOf("id", "recordId", "page", "createdAt", "points", "deleted", "stamp", "format", "extra")
    private val SESSION_KEYS = setOf("id", "recordId", "device", "start", "end", "activeMs", "fromMs", "toMs", "pages", "stamp", "format", "extra")
    private val TOMBSTONE_KEYS = setOf("key", "removed", "stamp", "format", "extra")
    private val ALIAS_KEYS = setOf("oldKey", "newKey", "stamp", "format", "extra")
}
