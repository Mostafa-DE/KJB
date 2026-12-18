package app.lyrify.reading

import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import androidx.core.database.sqlite.transaction
import app.lyrify.SecureRandom
import app.lyrify.backup.BackupBundle
import app.lyrify.data.StartedOver
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * `files/shelf/shelf.db`'s schema (lyrify-bench handoff/readalong/reader-design-r12a.md 2.5): [STEPS] take the file from
 * each version to the next, as `plays.db`'s do (stats/PlayLog.kt, PlaysSchema). Version 1: every table of 2.5. A record's,
 * part's, annotation's and pair's known fields are columns, the rest of its fields `extra`, and `stamps` every field's
 * stamp; the other synced rows carry their row stamp, `format` and `extra` (13.6).
 */
object ShelfSchema {
    const val VERSION: Int = 1

    val STEPS: List<List<String>> = listOf(
        listOf(
            "CREATE TABLE IF NOT EXISTS records (id TEXT NOT NULL PRIMARY KEY, kind TEXT, title TEXT, author TEXT, language TEXT, page_order TEXT, " +
                "cover_sha TEXT, added_at INTEGER, finished_at INTEGER, removed INTEGER, chapters TEXT, stamps TEXT NOT NULL, format INTEGER NOT NULL, extra TEXT NOT NULL)",
            "CREATE INDEX IF NOT EXISTS records_removed ON records (removed)",
            "CREATE TABLE IF NOT EXISTS parts (record_id TEXT NOT NULL, idx INTEGER, key TEXT, slice TEXT, sketch TEXT, size INTEGER, length INTEGER, " +
                "pages INTEGER, title TEXT, paths TEXT, stamps TEXT NOT NULL, format INTEGER NOT NULL, extra TEXT NOT NULL, PRIMARY KEY (record_id, key))",
            "CREATE INDEX IF NOT EXISTS parts_key ON parts (key)",
            "CREATE INDEX IF NOT EXISTS parts_slice ON parts (slice)",
            "CREATE INDEX IF NOT EXISTS parts_size ON parts (size)",
            "CREATE TABLE IF NOT EXISTS text_hashes (part_key TEXT NOT NULL, layer TEXT NOT NULL, hash TEXT NOT NULL, letters INTEGER NOT NULL, PRIMARY KEY (part_key, layer, hash)) WITHOUT ROWID",
            "CREATE INDEX IF NOT EXISTS text_hashes_by_hash ON text_hashes (layer, hash)",
            "CREATE TABLE IF NOT EXISTS places (record_id TEXT NOT NULL, device TEXT NOT NULL, place TEXT, saved_at TEXT, file_here INTEGER NOT NULL, " +
                "reported_at INTEGER NOT NULL, stamp TEXT NOT NULL, format INTEGER NOT NULL, extra TEXT NOT NULL, PRIMARY KEY (record_id, device)) WITHOUT ROWID",
            "CREATE TABLE IF NOT EXISTS devices (device TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, kind TEXT NOT NULL, stamp TEXT NOT NULL, format INTEGER NOT NULL, extra TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS key_aliases (old_key TEXT NOT NULL PRIMARY KEY, new_key TEXT NOT NULL, stamp TEXT NOT NULL, format INTEGER NOT NULL, extra TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS annotations (id TEXT NOT NULL PRIMARY KEY, record_id TEXT NOT NULL, kind TEXT, colour TEXT, note TEXT, anchor TEXT, " +
                "created_at INTEGER, deleted INTEGER, stamps TEXT NOT NULL, format INTEGER NOT NULL, extra TEXT NOT NULL)",
            "CREATE INDEX IF NOT EXISTS annotations_record ON annotations (record_id)",
            "CREATE TABLE IF NOT EXISTS ink (id TEXT NOT NULL PRIMARY KEY, record_id TEXT NOT NULL, page INTEGER NOT NULL, stroke BLOB NOT NULL, created_at INTEGER NOT NULL, " +
                "deleted INTEGER NOT NULL, stamp TEXT NOT NULL, format INTEGER NOT NULL, extra TEXT NOT NULL)",
            "CREATE INDEX IF NOT EXISTS ink_page ON ink (record_id, page)",
            "CREATE TABLE IF NOT EXISTS sessions (id TEXT NOT NULL PRIMARY KEY, record_id TEXT NOT NULL, device TEXT NOT NULL, start INTEGER NOT NULL, end INTEGER NOT NULL, " +
                "active_ms INTEGER NOT NULL, pages TEXT, from_ms INTEGER, to_ms INTEGER, stamp TEXT NOT NULL, format INTEGER NOT NULL, extra TEXT NOT NULL)",
            "CREATE INDEX IF NOT EXISTS sessions_record ON sessions (record_id)",
            "CREATE TABLE IF NOT EXISTS tombstones (key TEXT NOT NULL PRIMARY KEY, removed INTEGER NOT NULL, stamp TEXT NOT NULL, format INTEGER NOT NULL, extra TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS prints (path TEXT NOT NULL PRIMARY KEY, size INTEGER NOT NULL, mtime INTEGER NOT NULL, key TEXT, slice TEXT, at INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS picks (path TEXT NOT NULL, record_id TEXT NOT NULL, chosen INTEGER NOT NULL, PRIMARY KEY (path, record_id)) WITHOUT ROWID",
            "CREATE TABLE IF NOT EXISTS pairs (a TEXT NOT NULL, b TEXT NOT NULL, auto INTEGER, answer INTEGER, stamps TEXT NOT NULL, format INTEGER NOT NULL, extra TEXT NOT NULL, PRIMARY KEY (a, b)) WITHOUT ROWID",
            "CREATE TABLE IF NOT EXISTS opaque (type TEXT NOT NULL, id TEXT NOT NULL, format INTEGER NOT NULL, json TEXT NOT NULL, PRIMARY KEY (type, id)) WITHOUT ROWID",
            "CREATE TABLE IF NOT EXISTS cover_files (cover_sha TEXT NOT NULL PRIMARY KEY, file_sha TEXT NOT NULL, at INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS anchors_here (annotation_id TEXT NOT NULL, layer TEXT NOT NULL, spot TEXT NOT NULL, PRIMARY KEY (annotation_id, layer)) WITHOUT ROWID",
            "CREATE TABLE IF NOT EXISTS meta (k TEXT NOT NULL PRIMARY KEY, v TEXT NOT NULL)",
        ),
    )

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
 * `shelf.db` ([name] null: in memory) and the [covers] beside it. A file SQLite can't read is moved aside ([keepShelfAside])
 * and a new one started, never deleted; the new file gets a new device id (13.1). A newer KJB's file is never written: its
 * open fails, so every read and write of the store does, and its version stays.
 */
class ShelfDb(
    context: Context,
    name: String? = File(context.filesDir, "shelf/shelf.db").also { it.parentFile?.mkdirs() }.path,
    clock: () -> Long = System::currentTimeMillis,
    log: (String) -> Unit = {},
    val covers: File = File(context.filesDir, "shelf/covers"),
) : SQLiteOpenHelper(context, name, null, ShelfSchema.VERSION, KeepAside(clock, log, name?.let { StartedOver(context.filesDir, "shelf.db") })) {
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
fun keepShelfAside(file: File, now: Long, note: StartedOver): File? {
    if (!file.exists()) return null
    try {
        note.mark()
    } catch (_: IOException) {
        return null
    }
    val ends = listOf("", "-wal", "-shm", "-journal")
    val dir = file.absoluteFile.parentFile
    val aside = generateSequence(now) { it + 1 }.map { File(dir, "shelf-unreadable-$it.db") }.first { taken -> ends.none { File(taken.path + it).exists() } }
    if (!file.renameTo(aside)) return null
    ends.drop(1).forEach { end -> File(file.path + end).takeIf(File::exists)?.renameTo(File(aside.path + end)) }
    return aside
}

/**
 * The shelf as stored on this device: [load] reads every synced row into a [Shelf], [save] writes rows. Never called from
 * the `:reading` process (2.5). A failure is false or null, logged by exception name only.
 */
class ShelfStore(private val db: ShelfDb, private val log: (String) -> Unit = {}) {
    /**
     * This install's device id, born with its `devices` row in one transaction the first time a file is opened (13.1); a
     * new file after a corrupt one gets a new one. Null when the file cannot be read or written.
     */
    fun device(random: SecureRandom, name: String, kind: String, now: Long): ShelfId? = try {
        val database = db.writableDatabase
        meta(database, DEVICE_ID)?.let(::ShelfId) ?: ShelfDevice.born(random, name, kind, now).let { row ->
            database.transaction {
                execSQL("INSERT INTO meta (k, v) VALUES (?, ?)", arrayOf<Any?>(DEVICE_ID, row.device.hex))
                putDevice(this, row)
            }
            row.device
        }
    } catch (e: Exception) {
        log("shelf: device id not read (${e.javaClass.simpleName})")
        null
    }

    /** This device's clock, from `meta.hlc`. Null when the file cannot be read. */
    fun clock(device: ShelfId, now: () -> Long): ShelfClock? = try {
        ShelfClock(device, meta(db.readableDatabase, HLC)?.toLongOrNull() ?: 0, now)
    } catch (e: Exception) {
        log("shelf: clock not read (${e.javaClass.simpleName})")
        null
    }

    /** Every synced row. Null when the file cannot be read. */
    fun load(): Shelf? = try {
        read(db.readableDatabase)
    } catch (e: Exception) {
        log("shelf: not read (${e.javaClass.simpleName})")
        null
    }

    /**
     * One read-modify-write on this device (W1, W2, a session tick): [change] runs on the stored shelf inside one exclusive
     * transaction, so writers queue and none writes back an older copy, and [clock] first sees the stored `hlc`. Only the
     * rows [change] changed are written. The new shelf, or null when not read or written.
     */
    fun update(clock: ShelfClock, change: (Shelf) -> Shelf): Shelf? = try {
        db.writableDatabase.transaction {
            meta(this, HLC)?.toLongOrNull()?.let(clock::saw)
            val before = read(this)
            change(before).also { after -> write(this, changed(before, after), clock) }
        }
    } catch (e: Exception) {
        log("shelf: not updated (${e.javaClass.simpleName})")
        null
    }

    /**
     * Writes every row of [shelf], a shelf built whole, over the stored ones, and `hlc` past [clock]'s, in one transaction.
     * A merge or a restore goes through `update(clock) { it.mergedWith(other) }` instead. False when not written.
     */
    fun save(shelf: Shelf, clock: ShelfClock): Boolean = try {
        db.writableDatabase.transaction { write(this, shelf, clock) }
        true
    } catch (e: Exception) {
        log("shelf: not written (${e.javaClass.simpleName})")
        false
    }

    /**
     * The synced rows and the covers a record or an `opaque` row names, as JSON parts of at most [partBytes]. One read
     * transaction, so the parts are one snapshot while another writer keeps going (WAL). Null when the file cannot be read.
     */
    fun export(partBytes: Int = BackupBundle.PART_BYTES): List<String>? = try {
        val path = db.readableDatabase.path
        val file = path?.let(::File)
        // A second connection sees committed rows only; before API 35 the helper's reserved lock is the snapshot Android offers.
        if (file != null && file.isFile && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { read ->
                read.beginTransactionReadOnly()
                try {
                    val shelf = read(read)
                    val covers = coversOf(read, shelf)
                    read.setTransactionSuccessful()
                    ShelfJson.parts(shelf, covers, partBytes)
                } finally {
                    read.endTransaction()
                }
            }
        } else {
            val database = db.readableDatabase
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) database.beginTransactionReadOnly() else database.beginTransactionNonExclusive()
            try {
                val shelf = read(database)
                val covers = coversOf(database, shelf)
                database.setTransactionSuccessful()
                ShelfJson.parts(shelf, covers, partBytes)
            } finally {
                database.endTransaction()
            }
        }
    } catch (e: Exception) {
        log("shelf: not exported (${e.javaClass.simpleName})")
        null
    }

    /**
     * Merges the rows [part] names into the stored copies of those rows, writes what changed, and lets [clock] see the
     * part's stamps. Writes no stamp of its own. False when [part] is not read or not written.
     */
    fun import(part: String, clock: ShelfClock): Boolean = try {
        val incoming = ShelfJson.decode(part)?.shelf ?: return false
        incoming.stamps().forEach { clock.saw(it.at) }
        db.writableDatabase.transaction {
            val stored = readNamed(this, incoming)
            write(this, changed(stored, stored.mergedWith(incoming)), clock)
        }
        true
    } catch (e: Exception) {
        log("shelf: not imported (${e.javaClass.simpleName})")
        false
    }

    /** [storeCover]: the bytes under their own sha, and the `cover_files` row under [coverSha]. */
    fun importCover(coverSha: String, bytes: ByteArray, now: Long): String? = storeCover(bytes, coverSha, now)

    /** The stored copies of the rows [named] holds, and no others. */
    private fun readNamed(database: SQLiteDatabase, named: Shelf): Shelf = Shelf(
        records = whereIds(database, "records", "id", named.records.keys.map { it.hex }) {
            stampedOf(it, ShelfSchema.RECORD_COLUMNS) { fields, stamps, format -> ShelfRecord(ShelfId(it.text("id").orEmpty()), fields, stamps, format) }
        }.associateBy { it.id },
        places = whereAll(database, "places", listOf("record_id", "device"), named.places.keys.map { listOf(it.first.hex, it.second.hex) }, ::placeOf).associateBy { it.recordId to it.device },
        devices = whereIds(database, "devices", "device", named.devices.keys.map { it.hex }) {
            ShelfDevice(ShelfId(it.text("device").orEmpty()), it.text("name").orEmpty(), it.text("kind").orEmpty(), stampOf(it.text("stamp").orEmpty()), it.int("format"), extraOf(it))
        }.associateBy { it.device },
        parts = whereAll(database, "parts", listOf("record_id", "key"), named.parts.keys.map { listOf(it.first.hex, it.second) }) {
            stampedOf(it, ShelfSchema.PART_COLUMNS) { fields, stamps, format -> RecordPart(ShelfId(it.text("record_id").orEmpty()), it.text("key").orEmpty(), fields, stamps, format) }
        }.associateBy { it.recordId to it.key },
        annotations = whereIds(database, "annotations", "id", named.annotations.keys.map { it.hex }) {
            stampedOf(it, ShelfSchema.ANNOTATION_COLUMNS) { fields, stamps, format -> Annotation(ShelfId(it.text("id").orEmpty()), ShelfId(it.text("record_id").orEmpty()), fields, stamps, format) }
        }.associateBy { it.id },
        ink = whereIds(database, "ink", "id", named.ink.keys.map { it.hex }) {
            InkStroke(ShelfId(it.text("id").orEmpty()), ShelfId(it.text("record_id").orEmpty()), it.number("page")?.toInt() ?: 0, it.number("created_at") ?: 0, it.getBlob(it.getColumnIndexOrThrow("stroke")), it.number("deleted") != 0L, stampOf(it.text("stamp").orEmpty()), it.int("format"), extraOf(it))
        }.associateBy { it.id },
        sessions = whereIds(database, "sessions", "id", named.sessions.keys.map { it.hex }) {
            ReadSession(ShelfId(it.text("id").orEmpty()), ShelfId(it.text("record_id").orEmpty()), ShelfId(it.text("device").orEmpty()), it.number("start") ?: 0, it.number("end") ?: 0, it.number("active_ms") ?: 0, it.number("from_ms"), it.number("to_ms"), stampOf(it.text("stamp").orEmpty()), it.int("format"), extraOf(it), it.text("pages")?.let(::pagesOf))
        }.associateBy { it.id },
        tombstones = whereIds(database, "tombstones", "key", named.tombstones.keys) {
            RecordTombstone(it.text("key").orEmpty(), it.number("removed") != 0L, stampOf(it.text("stamp").orEmpty()), it.int("format"), extraOf(it))
        }.associateBy { it.key },
        aliases = whereIds(database, "key_aliases", "old_key", named.aliases.keys) {
            KeyAlias(it.text("old_key").orEmpty(), it.text("new_key").orEmpty(), stampOf(it.text("stamp").orEmpty()), it.int("format"), extraOf(it))
        }.associateBy { it.oldKey },
        textHashes = whereAll(database, "text_hashes", listOf("part_key", "layer", "hash"), named.textHashes.map { listOf(it.partKey, it.layer, it.hash) }) {
            TextHash(it.text("part_key").orEmpty(), it.text("layer").orEmpty(), it.text("hash").orEmpty(), it.number("letters") ?: 0)
        }.toSet(),
        pairs = whereAll(database, "pairs", listOf("a", "b"), named.pairs.keys.map { listOf(it.first.hex, it.second.hex) }) {
            stampedOf(it, ShelfSchema.PAIR_COLUMNS) { fields, stamps, format -> RecordPair(ShelfId(it.text("a").orEmpty()), ShelfId(it.text("b").orEmpty()), fields, stamps, format) }
        }.associateBy { it.a to it.b }.ordered(),
        opaque = whereAll(database, "opaque", listOf("type", "id"), named.opaque.keys.map { listOf(it.first, it.second) }) {
            OpaqueRow(it.text("type").orEmpty(), it.text("id").orEmpty(), it.int("format"), it.text("json").orEmpty())
        }.associateBy { it.type to it.id },
    )

    /** Covers named by a record's or an `opaque` row's `coverSha`, read through `cover_files`. */
    private fun coversOf(database: SQLiteDatabase, shelf: Shelf): List<ShelfJson.Cover> {
        val named = shelf.records.values.mapNotNull { (it.fields["coverSha"] as? JsonPrimitive)?.contentOrNull } +
            shelf.opaque.values.mapNotNull { row ->
                try {
                    ((Json.parseToJsonElement(row.json) as? JsonObject)?.get("coverSha") as? JsonPrimitive)?.contentOrNull
                } catch (_: Exception) {
                    null
                }
            }
        return named.distinct().mapNotNull { sha ->
            val fileSha = database.rawQuery("SELECT file_sha FROM cover_files WHERE cover_sha = ?", arrayOf(sha)).use { if (it.moveToFirst()) it.getString(0) else null } ?: return@mapNotNull null
            val file = File(db.covers, "$fileSha.jpg").takeIf(File::isFile) ?: return@mapNotNull null
            ShelfJson.Cover(sha, file.readBytes())
        }
    }

    private fun changed(before: Shelf, after: Shelf) = Shelf(
        records = after.records.changedFrom(before.records),
        places = after.places.changedFrom(before.places),
        devices = after.devices.changedFrom(before.devices),
        parts = after.parts.changedFrom(before.parts),
        annotations = after.annotations.changedFrom(before.annotations),
        ink = after.ink.changedFrom(before.ink),
        sessions = after.sessions.changedFrom(before.sessions),
        tombstones = after.tombstones.changedFrom(before.tombstones),
        aliases = after.aliases.changedFrom(before.aliases),
        textHashes = after.textHashes - before.textHashes,
        pairs = after.pairs.changedFrom(before.pairs),
        opaque = after.opaque.changedFrom(before.opaque),
    )

    private fun <T> whereIds(database: SQLiteDatabase, table: String, column: String, ids: Collection<String>, map: (Cursor) -> T): List<T> {
        if (ids.isEmpty()) return emptyList()
        return ids.chunked(500).flatMap { chunk ->
            database.rawQuery("SELECT * FROM $table WHERE $column IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray()).use { rows ->
                buildList { while (rows.moveToNext()) add(map(rows)) }
            }
        }
    }

    private fun <T> whereAll(database: SQLiteDatabase, table: String, columns: List<String>, keys: List<List<String>>, map: (Cursor) -> T): List<T> {
        if (keys.isEmpty()) return emptyList()
        val clause = columns.joinToString(" AND ") { "$it = ?" }
        return keys.chunked(500 / columns.size).flatMap { chunk ->
            database.rawQuery("SELECT * FROM $table WHERE " + chunk.joinToString(" OR ") { "($clause)" }, chunk.flatten().toTypedArray()).use { rows ->
                buildList { while (rows.moveToNext()) add(map(rows)) }
            }
        }
    }

    private fun read(database: SQLiteDatabase): Shelf = Shelf(
            records = rows(database, "SELECT * FROM records") { stampedOf(it, ShelfSchema.RECORD_COLUMNS) { fields, stamps, format -> ShelfRecord(ShelfId(it.text("id")!!), fields, stamps, format) } }.associateBy { it.id },
            places = rows(database, "SELECT * FROM places") { placeOf(it) }.associateBy { it.recordId to it.device },
            devices = rows(database, "SELECT * FROM devices") { ShelfDevice(ShelfId(it.text("device")!!), it.text("name")!!, it.text("kind")!!, stampOf(it.text("stamp")!!), it.int("format"), extraOf(it)) }.associateBy { it.device },
            parts = rows(database, "SELECT * FROM parts WHERE key IS NOT NULL") { stampedOf(it, ShelfSchema.PART_COLUMNS) { fields, stamps, format -> RecordPart(ShelfId(it.text("record_id")!!), it.text("key")!!, fields, stamps, format) } }.associateBy { it.recordId to it.key },
            annotations = rows(database, "SELECT * FROM annotations") { stampedOf(it, ShelfSchema.ANNOTATION_COLUMNS) { fields, stamps, format -> Annotation(ShelfId(it.text("id")!!), ShelfId(it.text("record_id")!!), fields, stamps, format) } }.associateBy { it.id },
            ink = rows(database, "SELECT * FROM ink") {
                InkStroke(ShelfId(it.text("id")!!), ShelfId(it.text("record_id")!!), it.number("page")!!.toInt(), it.number("created_at")!!, it.getBlob(it.getColumnIndexOrThrow("stroke")), it.number("deleted") != 0L, stampOf(it.text("stamp")!!), it.int("format"), extraOf(it))
            }.associateBy { it.id },
            sessions = rows(database, "SELECT * FROM sessions") {
                ReadSession(ShelfId(it.text("id")!!), ShelfId(it.text("record_id")!!), ShelfId(it.text("device")!!), it.number("start")!!, it.number("end")!!, it.number("active_ms")!!, it.number("from_ms"), it.number("to_ms"), stampOf(it.text("stamp")!!), it.int("format"), extraOf(it), it.text("pages")?.let(::pagesOf))
            }.associateBy { it.id },
            tombstones = rows(database, "SELECT * FROM tombstones") { RecordTombstone(it.text("key")!!, it.number("removed") != 0L, stampOf(it.text("stamp")!!), it.int("format"), extraOf(it)) }.associateBy { it.key },
            aliases = rows(database, "SELECT * FROM key_aliases") { KeyAlias(it.text("old_key")!!, it.text("new_key")!!, stampOf(it.text("stamp")!!), it.int("format"), extraOf(it)) }.associateBy { it.oldKey },
            textHashes = rows(database, "SELECT * FROM text_hashes") { TextHash(it.text("part_key")!!, it.text("layer")!!, it.text("hash")!!, it.number("letters")!!) }.toSet(),
            pairs = rows(database, "SELECT * FROM pairs") { stampedOf(it, ShelfSchema.PAIR_COLUMNS) { fields, stamps, format -> RecordPair(ShelfId(it.text("a")!!), ShelfId(it.text("b")!!), fields, stamps, format) } }.associateBy { it.a to it.b }.ordered(),
            opaque = rows(database, "SELECT * FROM opaque") { OpaqueRow(it.text("type")!!, it.text("id")!!, it.int("format"), it.text("json")!!) }.associateBy { it.type to it.id },
        )

    /** Notes the file a cover is stored in (2.5): every stored cover writes its row, [at] this device's ms. */
    fun putCover(coverSha: String, fileSha: String, at: Long): Boolean = try {
        db.writableDatabase.execSQL("INSERT OR REPLACE INTO cover_files (cover_sha, file_sha, at) VALUES (?, ?, ?)", arrayOf<Any?>(coverSha, fileSha, at))
        true
    } catch (e: Exception) {
        log("shelf: cover not noted (${e.javaClass.simpleName})")
        false
    }

    /** The stored cover file and when its row was written, by the cover's sha. */
    fun coverFile(coverSha: String): Pair<String, Long>? = try {
        db.readableDatabase.rawQuery("SELECT file_sha, at FROM cover_files WHERE cover_sha = ?", arrayOf(coverSha)).use { if (it.moveToFirst()) it.getString(0) to it.getLong(1) else null }
    } catch (e: Exception) {
        log("shelf: cover not read (${e.javaClass.simpleName})")
        null
    }

    /**
     * A cover written to `files/shelf/covers` under its bytes' sha, with its row; [coverSha] the sha a received cover travels
     * with, else the same (2.5). The row goes first, so a clean-up never finds the file without it, and the file is written
     * aside and moved in, as auto/CoverUris.kt does, so it is never seen half written.
     */
    fun storeCover(bytes: ByteArray, coverSha: String?, now: Long): String? = try {
        val fileSha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val sha = (coverSha ?: fileSha).takeIf { putCover(it, fileSha, now) } ?: return null
        db.covers.mkdirs()
        val file = File(db.covers, "$fileSha.jpg")
        val next = File(db.covers, "$fileSha.jpg.new")
        next.writeBytes(bytes)
        if (!next.renameTo(file)) throw IOException("rename")
        sha
    } catch (e: IOException) {
        log("shelf: cover not stored (${e.javaClass.simpleName})")
        null
    }

    /** The cover file that [coverSha] shows, always through its `cover_files` row. */
    fun coverOf(coverSha: String): File? = coverFile(coverSha)?.let { File(db.covers, "${it.first}.jpg") }?.takeIf(File::isFile)

    /**
     * Clean-up at a library read (2.5), none while a pull has pages left ([pulling]): drops a `cover_files` row no record's
     * and no `opaque` row's `coverSha` names once it is more than a day old in one transaction, so a cover stored meanwhile
     * keeps its file; then, once that is committed, every cover file no row points at by its exact name (a `.new` a crash
     * left too), so a rollback never leaves a row without its file. Null when skipped, false when it failed.
     */
    fun cleanCovers(now: Long, pulling: Boolean): Boolean? = if (pulling) null else try {
        val dead = db.writableDatabase.transaction {
            val named = rows(this, "SELECT cover_sha FROM records WHERE cover_sha IS NOT NULL") { it.text("cover_sha")!! } +
                rows(this, "SELECT json FROM opaque") { (Json.parseToJsonElement(it.text("json")!!).jsonObject["coverSha"] as? JsonPrimitive)?.contentOrNull }.filterNotNull()
            rows(this, "SELECT cover_sha, at FROM cover_files") { it.text("cover_sha")!! to it.number("at")!! }
                .filter { (sha, at) -> sha !in named && now - at > DAY_MS }
                .forEach { (sha, _) -> execSQL("DELETE FROM cover_files WHERE cover_sha = ?", arrayOf<Any?>(sha)) }
            val kept = rows(this, "SELECT file_sha FROM cover_files") { "${it.text("file_sha")!!}.jpg" }.toSet()
            db.covers.listFiles().orEmpty().filter { it.isFile && it.name !in kept }
        }
        dead.forEach(File::delete)
        true
    } catch (e: Exception) {
        log("shelf: covers not cleaned (${e.javaClass.simpleName})")
        false
    }

    /** Each live file's [paths] entry, by its part (record and key), first in that part's `paths`: the last 20 known, newest first (2.2). */
    fun notePaths(paths: Map<String, Pair<ShelfId, String>>): Boolean = try {
        db.writableDatabase.transaction {
            paths.entries.groupBy({ it.value }, { it.key }).forEach { (part, live) ->
                val args = arrayOf(part.first.hex, part.second)
                val known = rawQuery("SELECT paths FROM parts WHERE record_id = ? AND key = ?", args).use { if (it.moveToFirst() && !it.isNull(0)) pathsOf(it.getString(0)) else emptyList() }
                val next = (live.sorted() + known).distinct().take(MAX_PATHS)
                if (next != known) execSQL("UPDATE parts SET paths = ? WHERE record_id = ? AND key = ?", arrayOf<Any?>(JsonArray(next.map(::JsonPrimitive)).toString(), *args))
            }
        }
        true
    } catch (e: Exception) {
        log("shelf: paths not noted (${e.javaClass.simpleName})")
        false
    }

    /** 3.3's re-anchor results on this device in [layer]'s text (`anchors_here`, never synced): each annotation's spot, null where it was not found. */
    fun anchorsHere(found: Map<ShelfId, PageWords?>, layer: String): Boolean = try {
        db.writableDatabase.transaction {
            found.forEach { (id, spot) -> execSQL("INSERT OR REPLACE INTO anchors_here (annotation_id, layer, spot) VALUES (?, ?, ?)", arrayOf<Any?>(id.hex, layer, spot?.toJson()?.toString().orEmpty())) }
        }
        true
    } catch (e: Exception) {
        log("shelf: anchors not written (${e.javaClass.simpleName})")
        false
    }

    /** The annotations 3.3 could not find in [layer]'s text on this device. Null when the file cannot be read. */
    fun unplaced(layer: String): Set<ShelfId>? = try {
        db.readableDatabase.rawQuery("SELECT annotation_id FROM anchors_here WHERE layer = ? AND spot = ''", arrayOf(layer)).use { rows -> buildSet { while (rows.moveToNext()) add(ShelfId(rows.getString(0))) } }
    } catch (e: Exception) {
        log("shelf: anchors not read (${e.javaClass.simpleName})")
        null
    }

    /** Each stored part's last known paths on this device, newest first. Null when the file cannot be read. */
    fun paths(): Map<Pair<ShelfId, String>, List<String>>? = try {
        rows(db.readableDatabase, "SELECT record_id, key, paths FROM parts WHERE key IS NOT NULL AND paths IS NOT NULL") { (ShelfId(it.text("record_id")!!) to it.text("key")!!) to pathsOf(it.text("paths")!!) }.toMap()
    } catch (e: Exception) {
        log("shelf: paths not read (${e.javaClass.simpleName})")
        null
    }

    /** This device's Conflict answers (3.1): by book path and a member's id, chosen or rejected. Null when not read. */
    fun picks(): Map<Pair<String, ShelfId>, Boolean>? = try {
        rows(db.readableDatabase, "SELECT * FROM picks") { (it.text("path")!! to ShelfId(it.text("record_id")!!)) to (it.number("chosen") != 0L) }.toMap()
    } catch (e: Exception) {
        log("shelf: picks not read (${e.javaClass.simpleName})")
        null
    }

    /** Wren's answer to a Conflict, in one transaction: the copy at each path is the book of that record's group, or not. */
    fun pick(answers: Map<Pair<String, ShelfId>, Boolean>): Boolean = try {
        db.writableDatabase.transaction {
            answers.forEach { (at, chosen) -> execSQL("INSERT OR REPLACE INTO picks (path, record_id, chosen) VALUES (?, ?, ?)", arrayOf<Any?>(at.first, at.second.hex, if (chosen) 1 else 0)) }
        }
        true
    } catch (e: Exception) {
        log("shelf: pick not written (${e.javaClass.simpleName})")
        false
    }

    /** The content keys known for [files] (path to size and change time) while each is as it was keyed (`prints`). Null when not read. */
    fun keys(files: Map<String, Pair<Long, Long>>): Map<String, String>? = try {
        rows(db.readableDatabase, "SELECT path, size, mtime, key FROM prints WHERE key IS NOT NULL") { it.text("path")!! to Triple(it.number("size")!!, it.number("mtime")!!, it.text("key")!!) }
            .filter { (path, print) -> files[path] == print.first to print.second }
            .associate { (path, print) -> path to print.third }
    } catch (e: Exception) {
        log("shelf: keys not read (${e.javaClass.simpleName})")
        null
    }

    /** A file's content [key], kept while it is [size] bytes changed at [mtime]. */
    fun putKey(path: String, size: Long, mtime: Long, key: String, at: Long): Boolean = try {
        db.writableDatabase.execSQL("INSERT OR REPLACE INTO prints (path, size, mtime, key, slice, at) VALUES (?, ?, ?, ?, NULL, ?)", arrayOf<Any?>(path, size, mtime, key, at))
        true
    } catch (e: Exception) {
        log("shelf: key not written (${e.javaClass.simpleName})")
        false
    }

    /** When the mirror first ran on this file (`meta`), [now] the first time; plays before it become a session a day. Null when not read. */
    fun since(now: Long): Long? = try {
        db.writableDatabase.transaction {
            meta(this, SINCE)?.toLongOrNull() ?: now.also { execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf<Any?>(SINCE, it.toString())) }
        }
    } catch (e: Exception) {
        log("shelf: first run not read (${e.javaClass.simpleName})")
        null
    }

    private fun write(database: SQLiteDatabase, shelf: Shelf, clock: ShelfClock) {
        shelf.records.values.forEach { putStamped(database, "records", "id", listOf("id" to it.id.hex), ShelfSchema.RECORD_COLUMNS, it.fields, it.stamps, it.format) }
        shelf.parts.values.forEach { putStamped(database, "parts", "record_id, key", listOf("record_id" to it.recordId.hex, "key" to it.key), ShelfSchema.PART_COLUMNS, it.fields, it.stamps, it.format) }
        shelf.annotations.values.forEach { putStamped(database, "annotations", "id", listOf("id" to it.id.hex, "record_id" to it.recordId.hex), ShelfSchema.ANNOTATION_COLUMNS, it.fields, it.stamps, it.format) }
        shelf.pairs.values.forEach { putStamped(database, "pairs", "a, b", listOf("a" to it.a.hex, "b" to it.b.hex), ShelfSchema.PAIR_COLUMNS, it.fields, it.stamps, it.format) }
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
                arrayOf<Any?>(it.id.hex, it.recordId.hex, it.page, it.points, it.createdAt, if (it.deleted) 1 else 0, stampText(it.deletedStamp), it.format, it.extra.toString()),
            )
        }
        shelf.sessions.values.forEach {
            database.execSQL(
                "INSERT INTO sessions (id, record_id, device, start, end, active_ms, pages, from_ms, to_ms, stamp, format, extra) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                    "ON CONFLICT (id) DO UPDATE SET record_id = excluded.record_id, device = excluded.device, start = excluded.start, end = excluded.end, " +
                    "active_ms = excluded.active_ms, pages = COALESCE(excluded.pages, sessions.pages), from_ms = excluded.from_ms, to_ms = excluded.to_ms, stamp = excluded.stamp, format = excluded.format, extra = excluded.extra",
                arrayOf<Any?>(it.id.hex, it.recordId.hex, it.device.hex, it.start, it.end, it.activeMs, it.pages?.let { pages -> JsonArray(pages.map { page -> JsonPrimitive(page) }).toString() }, it.fromMs, it.toMs, stampText(it.stamp), it.format, it.extra.toString()),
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
        database.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf<Any?>(HLC, maxOf(clock.highest, meta(database, HLC)?.toLongOrNull() ?: 0).toString()))
    }

    private fun putDevice(database: SQLiteDatabase, row: ShelfDevice) = database.execSQL(
        "INSERT OR REPLACE INTO devices (device, name, kind, stamp, format, extra) VALUES (?, ?, ?, ?, ?, ?)",
        arrayOf<Any?>(row.device.hex, row.name, row.kind, stampText(row.stamp), row.format, row.extra.toString()),
    )

    /**
     * A stamped-field row: its known fields in their columns, the rest in `extra`, its stamps as JSON (13.6). A stored row
     * keeps the columns the model does not carry (`parts.paths`, `parts.sketch`).
     */
    private fun putStamped(database: SQLiteDatabase, table: String, target: String, keys: List<Pair<String, String>>, columns: List<Pair<String, String>>, fields: JsonObject, stamps: Map<String, Stamp>, format: Int) {
        val known = columns.map { it.first }.toSet()
        val updated = columns.map { it.second } + listOf("stamps", "format", "extra")
        val names = keys.map { it.first } + updated
        val values = keys.map { it.second } + columns.map { (field, _) -> fields[field]?.let { columnValue(it) } } +
            listOf(JsonObject(stamps.mapValues { JsonPrimitive(stampText(it.value)) }).toString(), format, JsonObject(fields.filterKeys { it !in known }).toString())
        database.execSQL(
            "INSERT INTO $table (${names.joinToString()}) VALUES (${names.joinToString { "?" }}) ON CONFLICT ($target) DO UPDATE SET ${updated.joinToString { "$it = excluded.$it" }}",
            values.toTypedArray(),
        )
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

    private fun <T> rows(database: SQLiteDatabase, sql: String, read: (Cursor) -> T): List<T> = database.rawQuery(sql, null).use { rows ->
        buildList { while (rows.moveToNext()) add(read(rows)) }
    }

    private fun meta(database: SQLiteDatabase, key: String): String? = database.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    private companion object {
        const val DEVICE_ID = "deviceId"
        const val HLC = "hlc"
        const val SINCE = "mirrorSince"
        const val MAX_PATHS = 20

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

        fun pathsOf(text: String): List<String> = Json.parseToJsonElement(text).jsonArray.map { it.jsonPrimitive.content }

        fun pagesOf(text: String): List<Int> = Json.parseToJsonElement(text).jsonArray.map { it.jsonPrimitive.int }

        fun Cursor.text(column: String): String? = getColumnIndexOrThrow(column).let { if (isNull(it)) null else getString(it) }

        fun Cursor.number(column: String): Long? = getColumnIndexOrThrow(column).let { if (isNull(it)) null else getLong(it) }

        fun Cursor.int(column: String): Int = number(column)!!.toInt()
    }
}

/** The entries [before] lacks or holds otherwise. */
private fun <K, V> Map<K, V>.changedFrom(before: Map<K, V>): Map<K, V> = filter { (key, value) -> before[key] != value }
