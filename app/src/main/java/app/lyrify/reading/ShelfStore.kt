package app.lyrify.reading

import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import app.lyrify.SecureRandom
import app.lyrify.data.StartedOver
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException

/**
 * `files/shelf/shelf.db`'s schema (lyrify-bench handoff/readalong/reader-design-r12a.md 2.5): [STEPS] take the file from
 * each version to the next, as `plays.db`'s do (stats/PlayLog.kt, PlaysSchema). Version 1: every table of 2.5. A record's,
 * part's, annotation's and pair's known fields are columns, the rest of its fields `extra`, and `stamps` every field's
 * stamp; the other synced rows carry their row stamp, `format` and `extra` (13.6).
 */
object ShelfSchema {
    const val VERSION: Int = 1
    const val FORMAT: Int = 1

    /** A page's encoded ink at most (2.4). */
    const val INK_PAGE_BYTES: Long = 2L * 1024 * 1024

    val STEPS: List<List<String>> = listOf(emptyList())

    fun upgrade(from: Int, to: Int): List<String> = STEPS.subList(from.coerceIn(0, STEPS.size), to.coerceIn(0, STEPS.size)).flatten()

    /** The known fields of the stamped-field rows and their columns; every other field goes to `extra`. */
    val RECORD_COLUMNS: List<Pair<String, String>> = listOf(
        "kind" to "kind", "title" to "title", "author" to "author", "language" to "language", "pageOrder" to "page_order", "coverSha" to "cover_sha",
        "addedAt" to "added_at", "finishedAt" to "finished_at", "removed" to "removed", "chapters" to "chapters",
    )
    val PART_COLUMNS: List<Pair<String, String>> = listOf(
        "index" to "idx", "slice" to "slice", "size" to "size", "length" to "length", "pages" to "pages", "title" to "title",
    )
    val ANNOTATION_COLUMNS: List<Pair<String, String>> = listOf(
        "kind" to "kind", "colour" to "colour", "note" to "note", "anchor" to "anchor", "createdAt" to "created_at", "deleted" to "deleted",
    )
    val PAIR_COLUMNS: List<Pair<String, String>> = listOf("auto" to "auto", "answer" to "answer")
}

/**
 * `shelf.db` ([name] null: in memory). A file SQLite can't read is moved aside ([keepShelfAside]) and a new one started,
 * never deleted; the new file gets a new device id (13.1). A newer KJB's file is never written: its open fails, so every
 * read and write of the store does, and its version stays.
 */
class ShelfDb(context: Context, name: String? = File(context.filesDir, "shelf/shelf.db").also { it.parentFile?.mkdirs() }.path, clock: () -> Long = System::currentTimeMillis, log: (String) -> Unit = {}) :
    SQLiteOpenHelper(context, name, null, ShelfSchema.VERSION, KeepAside(clock, log, name?.let { StartedOver(context.filesDir, "shelf.db") })) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) = ShelfSchema.upgrade(0, ShelfSchema.VERSION).forEach(db::execSQL)

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = ShelfSchema.upgrade(oldVersion, newVersion).forEach(db::execSQL)

    /** Throwing rolls back the helper's version write, which returning would commit. */
    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int): Unit = throw IOException("shelf.db is version $oldVersion, newer than ${ShelfSchema.VERSION}")

    // Copied from stats/PlayLog.kt's PlaysDb (frozen until A10); S7 moves one copy to data/ for both stores (2.5).
    private class KeepAside(private val clock: () -> Long, private val log: (String) -> Unit, private val note: StartedOver?) : DatabaseErrorHandler {
        override fun onCorruption(db: SQLiteDatabase) {
            if (db.isOpen) runCatching { db.close() }
            val file = File(db.path)
            if (!file.exists()) return
            val kept = keepShelfAside(file, clock(), note ?: return) != null
            log(if (kept) "shelf: shelf.db unreadable, kept aside" else "shelf: shelf.db unreadable, could not be kept aside")
        }
    }
}

/** As stats/PlayLog.kt's keepAside, for `shelf.db`: moved aside as `shelf-unreadable-<now>.db` with its journal files, never deleted. */
fun keepShelfAside(file: File, now: Long, note: StartedOver): File? = null

/**
 * The shelf as stored on this device: [load] reads every synced row into a [Shelf], [save] writes rows. Never called from
 * the `:reading` process (2.5). A failure is false or null, logged by exception name only.
 */
class ShelfStore(private val db: ShelfDb, private val log: (String) -> Unit = {}) {
    /**
     * This install's device id, born with its `devices` row in one transaction the first time a file is opened (13.1); a
     * new file after a corrupt one gets a new one. Null when the file cannot be read or written.
     */
    fun device(random: SecureRandom, name: String, kind: String, now: Long): ShelfId? = null

    /** This device's clock, from `meta.hlc`. */
    fun clock(device: ShelfId, now: () -> Long): ShelfClock = ShelfClock(device, meta(db.readableDatabase, HLC)?.toLongOrNull() ?: 0, now)

    /** Every synced row. Null when the file cannot be read. */
    fun load(): Shelf? = null

    /**
     * Writes every row of [shelf] over the stored ones, and [clock]'s `hlc`, in one transaction. False when not written;
     * a page whose ink would pass [ShelfSchema.INK_PAGE_BYTES] is refused whole.
     */
    fun save(shelf: Shelf, clock: ShelfClock? = null): Boolean = false

    /** Notes the file a cover is stored in (2.5): every stored cover writes its row, [at] this device's ms. */
    fun putCover(coverSha: String, fileSha: String, at: Long): Boolean = false

    /** The stored cover file and when its row was written, by the cover's sha. */
    fun coverFile(coverSha: String): Pair<String, Long>? = null

    private fun write(database: SQLiteDatabase, shelf: Shelf, clock: ShelfClock?) {
        shelf.records.values.forEach { putStamped(database, "records", listOf("id" to it.id.hex), ShelfSchema.RECORD_COLUMNS, it.fields, it.stamps, it.format) }
        shelf.parts.values.forEach { putStamped(database, "parts", listOf("record_id" to it.recordId.hex, "key" to it.key), ShelfSchema.PART_COLUMNS, it.fields, it.stamps, it.format) }
        shelf.annotations.values.forEach { putStamped(database, "annotations", listOf("id" to it.id.hex, "record_id" to it.recordId.hex), ShelfSchema.ANNOTATION_COLUMNS, it.fields, it.stamps, it.format) }
        shelf.pairs.values.forEach { putStamped(database, "pairs", listOf("a" to it.a.hex, "b" to it.b.hex), ShelfSchema.PAIR_COLUMNS, it.fields, it.stamps, it.format) }
        shelf.places.values.forEach {
            database.execSQL(
                "INSERT OR REPLACE INTO places (record_id, device, place, saved_at, file_here, reported_at, stamp, format, extra) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(it.recordId.hex, it.device.hex, it.place?.toJson()?.toString(), it.savedAt?.let { stamp -> stampText(stamp) }, if (it.fileHere) 1 else 0, it.reportedAt, stampText(it.stamp), it.format, it.extra.toString()),
            )
        }
        shelf.devices.values.forEach { putDevice(database, it) }
        shelf.ink.values.forEach {
            database.execSQL(
                "INSERT OR REPLACE INTO ink (id, record_id, page, stroke, created_at, deleted, stamp, format, extra) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(it.id.hex, it.recordId.hex, it.page, it.points.toByteArray(), it.createdAt, if (it.deleted) 1 else 0, stampText(it.deletedStamp), it.format, it.extra.toString()),
            )
        }
        shelf.sessions.values.forEach {
            database.execSQL(
                "INSERT OR REPLACE INTO sessions (id, record_id, device, start, end, active_ms, from_ms, to_ms, stamp, format, extra) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(it.id.hex, it.recordId.hex, it.device.hex, it.start, it.end, it.activeMs, it.fromMs, it.toMs, stampText(it.stamp), it.format, it.extra.toString()),
            )
        }
        shelf.tombstones.values.forEach {
            database.execSQL("INSERT OR REPLACE INTO tombstones (key, removed, stamp, format, extra) VALUES (?, ?, ?, ?, ?)", arrayOf<Any?>(it.key, if (it.removed) 1 else 0, stampText(it.stamp), it.format, it.extra.toString()))
        }
        shelf.aliases.values.forEach {
            database.execSQL("INSERT OR REPLACE INTO key_aliases (old_key, new_key, stamp, format, extra) VALUES (?, ?, ?, ?, ?)", arrayOf<Any?>(it.oldKey, it.newKey, stampText(it.stamp), it.format, it.extra.toString()))
        }
        shelf.textHashes.forEach {
            database.execSQL("INSERT OR IGNORE INTO text_hashes (part_key, layer, hash, letters) VALUES (?, ?, ?, ?)", arrayOf<Any?>(it.partKey, it.layer, it.hash, it.letters))
        }
        shelf.opaque.values.forEach {
            database.execSQL("INSERT OR REPLACE INTO opaque (type, id, format, json) VALUES (?, ?, ?, ?)", arrayOf<Any?>(it.type, it.id, it.format, it.json))
        }
        clock?.let { database.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf<Any?>(HLC, it.highest.toString())) }
    }

    private fun putDevice(database: SQLiteDatabase, row: ShelfDevice) = database.execSQL(
        "INSERT OR REPLACE INTO devices (device, name, kind, stamp, format, extra) VALUES (?, ?, ?, ?, ?, ?)",
        arrayOf<Any?>(row.device.hex, row.name, row.kind, stampText(row.stamp), row.format, row.extra.toString()),
    )

    /** A stamped-field row: its known fields in their columns, the rest in `extra`, its stamps as JSON (13.6). */
    private fun putStamped(database: SQLiteDatabase, table: String, keys: List<Pair<String, String>>, columns: List<Pair<String, String>>, fields: JsonObject, stamps: Map<String, Stamp>, format: Int) {
        val known = columns.map { it.first }.toSet()
        val names = keys.map { it.first } + columns.map { it.second } + listOf("stamps", "format", "extra")
        val values = keys.map { it.second } + columns.map { (field, _) -> fields[field]?.let { columnValue(it) } } +
            listOf(JsonObject(stamps.mapValues { JsonPrimitive(stampText(it.value)) }).toString(), format, JsonObject(fields.filterKeys { it !in known }).toString())
        database.execSQL("INSERT OR REPLACE INTO $table (${names.joinToString()}) VALUES (${names.joinToString { "?" }})", values.toTypedArray())
    }

    private fun <T> stampedOf(row: Cursor, columns: List<Pair<String, String>>, make: (JsonObject, Map<String, Stamp>, Int) -> T): T {
        val stamps = Json.parseToJsonElement(row.text("stamps")!!).jsonObject.mapValues { stampOf((it.value as JsonPrimitive).content) }
        val known = columns.mapNotNull { (field, column) ->
            val index = row.getColumnIndexOrThrow(column)
            when {
                !row.isNull(index) -> field to fieldValue(field, row, index)
                field in stamps -> field to JsonNull
                else -> null
            }
        }
        return make(JsonObject(extraOf(row) + known), stamps, row.int("format"))
    }

    private fun placeOf(row: Cursor) = DevicePlace(
        recordId = ShelfId(row.text("record_id")!!),
        device = ShelfId(row.text("device")!!),
        place = row.text("place")?.let { Place.of(Json.parseToJsonElement(it).jsonObject) },
        savedAt = row.text("saved_at")?.let { stampOf(it) },
        fileHere = row.number("file_here") != 0L,
        reportedAt = row.number("reported_at")!!,
        stamp = stampOf(row.text("stamp")!!),
        format = row.int("format"),
        extra = extraOf(row),
    )

    private fun inkBytes(database: SQLiteDatabase): Map<Pair<ShelfId, Int>, Map<String, Long>> =
        rows(database, "SELECT id, record_id, page, length(stroke) AS bytes FROM ink") { Triple(ShelfId(it.text("record_id")!!) to it.number("page")!!.toInt(), it.text("id")!!, it.number("bytes")!!) }
            .groupBy({ it.first }, { it.second to it.third }).mapValues { (_, rows) -> rows.toMap() }

    private fun <T> rows(database: SQLiteDatabase, sql: String, read: (Cursor) -> T): List<T> = database.rawQuery(sql, null).use { rows ->
        buildList { while (rows.moveToNext()) add(read(rows)) }
    }

    private fun meta(database: SQLiteDatabase, key: String): String? = database.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    private companion object {
        const val DEVICE_ID = "deviceId"
        const val HLC = "hlc"

        /** Fields kept as JSON text in their column; the rest are plain values. */
        val JSON_FIELDS = setOf("chapters", "anchor")
        val FLAG_FIELDS = setOf("removed", "deleted", "auto", "answer")

        fun stampText(stamp: Stamp): String = "${stamp.at}:${stamp.device.hex}"

        fun stampOf(text: String): Stamp = Stamp(text.substringBefore(':').toLong(), ShelfId(text.substringAfter(':')))

        fun columnValue(value: JsonElement): Any? = when {
            value is JsonNull -> null
            value !is JsonPrimitive -> value.toString()
            value.isString -> value.content
            value.booleanOrNull != null -> if (value.booleanOrNull == true) 1 else 0
            else -> value.longOrNull ?: value.content
        }

        fun fieldValue(field: String, row: Cursor, index: Int): JsonElement = when {
            field in JSON_FIELDS -> Json.parseToJsonElement(row.getString(index))
            field in FLAG_FIELDS -> JsonPrimitive(row.getLong(index) != 0L)
            row.getType(index) == Cursor.FIELD_TYPE_INTEGER -> JsonPrimitive(row.getLong(index))
            else -> JsonPrimitive(row.getString(index))
        }

        fun extraOf(row: Cursor): JsonObject = Json.parseToJsonElement(row.text("extra")!!).jsonObject

        fun Cursor.text(column: String): String? = getColumnIndexOrThrow(column).let { if (isNull(it)) null else getString(it) }

        fun Cursor.number(column: String): Long? = getColumnIndexOrThrow(column).let { if (isNull(it)) null else getLong(it) }

        fun Cursor.int(column: String): Int = number(column)!!.toInt()
    }
}
