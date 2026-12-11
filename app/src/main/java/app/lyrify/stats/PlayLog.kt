package app.lyrify.stats

import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import app.lyrify.data.StartedOver
import java.io.File
import java.io.IOException

/**
 * `plays.db` in app-private storage ([name] null: in memory, for device tests). A file SQLite can't read is moved aside
 * ([keepAside]) and a new one started, never deleted, so the plays can still be rescued.
 */
class PlaysDb(context: Context, name: String? = PlaysSchema.NAME, clock: () -> Long = System::currentTimeMillis, log: (String) -> Unit = {}) :
    SQLiteOpenHelper(context, name, null, PlaysSchema.VERSION, KeepAside(clock, log, name?.let { StartedOver(context.filesDir, it) })) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) = PlaysSchema.upgrade(0, PlaysSchema.VERSION) { columns(db, it) }.forEach(db::execSQL)

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = PlaysSchema.upgrade(oldVersion, newVersion) { columns(db, it) }.forEach(db::execSQL)

    /** A newer KJB's file: kept as it is, since its steps only added to what this version reads. */
    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** [table]'s columns now; none when it is not there. */
    private fun columns(db: SQLiteDatabase, table: String): Set<String> = db.rawQuery("PRAGMA table_info($table)", null).use { rows ->
        val name = rows.getColumnIndexOrThrow("name")
        buildSet { while (rows.moveToNext()) add(rows.getString(name)) }
    }

    private class KeepAside(private val clock: () -> Long, private val log: (String) -> Unit, private val note: StartedOver?) : DatabaseErrorHandler {
        override fun onCorruption(db: SQLiteDatabase) {
            // A file that is no database at all is found while SQLiteDatabase.open() is still opening it: the database is
            // not open yet, and open() starts again on a new file once this returns. Closing it then dropped its last
            // reference, so the helper's first query threw IllegalStateException and the first read or write failed.
            if (db.isOpen) runCatching { db.close() }
            val file = File(db.path)
            if (!file.exists()) return
            val kept = keepAside(file, clock(), note ?: return) != null
            log(if (kept) "plays: plays.db unreadable, kept aside" else "plays: plays.db unreadable, could not be kept aside")
        }
    }
}

/**
 * Moves [file], an unreadable `plays.db`, aside with its journal files as `plays-unreadable-<now>.db` (and `-wal`, `-shm`,
 * `-journal`) beside it, so the next open starts a new file. Never deletes, and never overwrites: when a name is taken,
 * the next millisecond's is used. Its [note] is left first, so backups keep the ones that still hold the plays. Null
 * when there is no file, or the note could not be made or the file moved.
 */
fun keepAside(file: File, now: Long, note: StartedOver): File? {
    if (!file.exists()) return null
    try {
        note.mark()
    } catch (_: IOException) {
        return null
    }
    val ends = listOf("", "-wal", "-shm", "-journal")
    val dir = file.absoluteFile.parentFile
    val aside = generateSequence(now) { it + 1 }.map { File(dir, "plays-unreadable-$it.db") }.first { taken -> ends.none { File(taken.path + it).exists() } }
    if (!file.renameTo(aside)) return null
    ends.drop(1).forEach { end -> File(file.path + end).takeIf(File::exists)?.renameTo(File(aside.path + end)) }
    return aside
}

/**
 * [next], telling [changed] the start of each play written, or null for many at once (a restore, an import or its
 * Undo), once it is written: so Insights read again only what changed ([PlayStats.changed]).
 */
class WatchedPlayLog(private val next: PlayLogStore, private val changed: (Long?) -> Unit) : PlayLogStore by next {
    override suspend fun put(play: LoggedPlay, open: OpenState?): Boolean = next.put(play, open).also { if (it) changed(play.startedAt) }

    override suspend fun putAll(plays: List<LoggedPlay>, interactions: List<Interaction>): Boolean = next.putAll(plays, interactions).also { if (it) changed(null) }

    override suspend fun removeAll(plays: List<LoggedPlay>): Boolean = next.removeAll(plays).also { if (it) changed(null) }
}

/** [Sql] over Android's SQLite: [db], `plays.db`'s helper, each row read through a [CursorRow]. */
class OpenHelperSql(private val db: SQLiteOpenHelper) : Sql {
    override fun query(sql: String, args: Array<out String>, each: (PlayRow) -> Unit) {
        db.readableDatabase.rawQuery(sql, args).use { rows ->
            val row = CursorRow(rows)
            while (rows.moveToNext()) each(row)
        }
    }

    override fun execute(sql: String, args: Array<out Any?>) = db.writableDatabase.execSQL(sql, args)

    override fun <T> transaction(work: () -> T): T = db.writableDatabase.transaction { work() }
}

/** The row [rows] is at, its columns by name or by place; a column the query lacks is none. Huddle's history reads its rows so too. */
internal class CursorRow(private val rows: Cursor) : PlayRow {
    override fun text(column: String): String? = rows.getColumnIndex(column).takeIf { it >= 0 }?.let(rows::text)

    override fun number(column: String): Long? = rows.getColumnIndex(column).takeIf { it >= 0 }?.let(rows::number)

    override fun text(index: Int): String? = rows.text(index)

    override fun number(index: Int): Long? = rows.number(index)
}

private fun Cursor.text(column: Int): String? = if (isNull(column)) null else getString(column)

/** A number, whole or not, or null: a value of another kind (text in a damaged row) reads as none. */
private fun Cursor.number(column: Int): Long? = when (getType(column)) {
    Cursor.FIELD_TYPE_INTEGER -> getLong(column)
    Cursor.FIELD_TYPE_FLOAT -> getDouble(column).toLong()
    else -> null
}
