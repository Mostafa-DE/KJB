@file:kotlin.jvm.JvmName("PlayLogShared")

package app.lyrify.stats

import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import app.lyrify.audio.OutputKind
import app.lyrify.data.StartedOver
import app.lyrify.library.SongRef
import app.lyrify.player.OWN_QUEUE_KEY
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import kotlin.time.Clock

/**
 * Where plays are kept: `plays.db`, one row per play. Safe from any thread; a failure is false or an empty answer,
 * never thrown, so counting goes on.
 */
interface PlayLogStore {
    /**
     * Writes [play] as it stands. A play of the same song and start is the same play: it keeps the most time heard, its
     * count once counted, and its id hint unless [play] has one. With [open], the play is kept as still going, with where
     * it stands, so a restart of the app resumes it; without, it is let go.
     */
    suspend fun put(play: LoggedPlay, open: OpenState? = null): Boolean

    /** The plays still going when the app last stopped, as they were last kept. */
    suspend fun openPlays(): List<StoredPlay>

    /**
     * Each song's totals over the plays that started from [from] (inclusive) until [until] (exclusive), either end open:
     * its plays that counted, the last of those, the time heard in all its plays, and the id hint of its latest play.
     */
    suspend fun totals(from: Long? = null, until: Long? = null): List<SongPlays>

    /** Every play in the log, the oldest first, for a backup (backup/); null when the log cannot be read. */
    suspend fun all(): List<LoggedPlay>?

    /**
     * The plays that started from [from] (wall-clock millis, inclusive), the short ones too, the oldest first, with all
     * they keep: what suggestions read as plays come (suggestions/), and Insights the plays written since they last read
     * (stats/Listening.kt, PlayStats); null when the log cannot be read.
     */
    suspend fun since(from: Long): List<LoggedPlay>? = all()?.filter { it.startedAt >= from }

    /**
     * The log's last write: every play written or changed takes the next one, by any writer of the file, and none goes
     * down; null when the log cannot be read.
     */
    suspend fun writes(): Long?

    /** [since]'s plays from [from] written after the write [after] ([writes]); null when the log cannot be read. */
    suspend fun written(after: Long, from: Long): List<LoggedPlay>?

    /**
     * A restore's [plays], each written as [put] writes it without an [OpenState], and its [interactions], all in one go
     * or none: a play of the same song and start is the same play, and an interaction of the same time and kind the same
     * one (kept as the phone has it, so words forgotten stay forgotten), so restoring a backup twice adds nothing. False
     * when none was written.
     */
    suspend fun putAll(plays: List<LoggedPlay>, interactions: List<Interaction> = emptyList()): Boolean

    /**
     * An import's Undo (backup/ImportPlan.kt): [plays] taken out of the log, each by its song and start, all in one go
     * or none. False when none was taken out.
     */
    suspend fun removeAll(plays: List<LoggedPlay>): Boolean

    /** Notes [interaction] (stats/Interactions.kt): one of the same time and kind is the same one, which it replaces. */
    suspend fun note(interaction: Interaction): Boolean

    /**
     * The interactions from [from] (inclusive) until [until] (exclusive), either end open, the oldest first; null when
     * the log cannot be read.
     */
    suspend fun interactions(from: Long? = null, until: Long? = null): List<Interaction>?

    /** Forgets the words of the searches made at [times], the searches kept, all in one go or none. */
    suspend fun forget(times: List<Long>): Boolean

    /**
     * Notes [offer], a song Keep this mood offered (KJB 4.2): one of the same session, time and song is the same offer,
     * which keeps what it was first noted with and takes the outcome when one comes.
     */
    suspend fun offer(offer: MoodOffer): Boolean

    /** The offers made from [from] (inclusive) until [until] (exclusive), either end open, the oldest first; null when the log cannot be read. */
    suspend fun offers(from: Long? = null, until: Long? = null): List<MoodOffer>?

    /**
     * Notes [batches], the songs Autoplay and Smart shuffle put into queue [queue], which took the place of the ones at
     * [replaced] still waiting there. An offered song's play in that queue ([put], [PlayStart.queue]) marks its latest offer
     * played, once. What is older than [OFFERS_KEPT_MS] goes, its songs' paths after [SONGS_KEPT_DAYS].
     */
    suspend fun offered(queue: String, batches: List<OfferBatch>, replaced: List<String>): Boolean

    /** Notes [look], its songs with those of the day's looks at the list before. Those older than [SONGS_KEPT_DAYS] go. */
    suspend fun looked(look: Look): Boolean

    /** The looks from the day [from] on; null when the log cannot be read. */
    suspend fun looks(from: LocalDate): List<Look>?
}

/**
 * A song Keep this mood offered (KJB 4.2), for its impression log: in the session that began at [session], at [at],
 * [song] by its path, as the [slot]th song of the session, drawn with the [chance] it had, as an exploration or not
 * ([explore]), for its [reason] (a code: "kept", "started", "explore", "changed"). Its [outcome] once known, at
 * [outcomeAt]: how it was heard (Heard's codes), "not_now", "never", or "replaced" when it was picked again before it
 * played; none for one never played. [sim]: the similarity it came from, "metadata" or "sound" (SimKind's codes; KJB 4.2
 * sa1, item 136), none from before.
 */
data class MoodOffer(
    val session: Long,
    val at: Long,
    val song: String,
    val slot: Int,
    val chance: Double,
    val explore: Boolean,
    val reason: String?,
    val outcome: String? = null,
    val outcomeAt: Long? = null,
    val sim: String? = null,
)

/** What Autoplay or Smart shuffle ([surface]) put into a queue at [at], under [setting] (Familiar, Mix or Discover, by its code). */
data class OfferBatch(val at: Long, val surface: Suggested, val setting: String, val offers: List<Offer>)

/** A song of an [OfferBatch], by its path: its [kind] (familiar, rediscover or discover), and whether it was drawn as one [close] to the songs that led. */
data class Offer(val song: String, val kind: String, val close: Boolean)

/** How long offers are kept: a year. */
const val OFFERS_KEPT_MS: Long = 365 * 86_400_000L

/** How many days an offer keeps its song's path, and a look is kept: a first guess. */
const val SONGS_KEPT_DAYS: Int = 90

/** The [songs], by their paths, that somebody was shown on [day] in [list] ("for_you", "weekly_mix"). */
data class Look(val day: LocalDate, val list: String, val songs: Set<String>)

/** Where a play still going stands: the song's length, its position, and the parts of it heard. */
data class OpenState(val durationMs: Long, val positionMs: Long, val spans: List<HeardSpan>)

/** A play kept as still going: its row so far and where it stood. */
data class StoredPlay(val play: LoggedPlay, val state: OpenState)

/** [spans] as `plays.db` keeps them: "0-5000,8000-12000". */
fun spansText(spans: List<HeardSpan>): String = spans.joinToString(",") { "${it.startMs}-${it.endMs}" }

/** [seeks] as `plays.db` and backups keep them: "30000>10000@31000,..." (from, to, after the play began); none as null. */
fun seeksText(seeks: List<PlaySeek>): String? = seeks.takeIf { it.isNotEmpty() }?.joinToString(",") { "${it.fromMs}>${it.toMs}@${it.afterMs}" }

/** The seeks [text] holds; a damaged one (not three numbers from 0 up) is dropped. */
fun seeksOf(text: String?): List<PlaySeek> = text.orEmpty().split(',').mapNotNull { part ->
    val (from, to, after) = SEEK.matchEntire(part.trim())?.destructured ?: return@mapNotNull null
    PlaySeek(from.toLongOrNull() ?: return@mapNotNull null, to.toLongOrNull() ?: return@mapNotNull null, after.toLongOrNull() ?: return@mapNotNull null)
}

private val SEEK = Regex("""^(\d+)>(\d+)@(\d+)$""")

/** The parts heard that [text] holds; a damaged part (not two numbers from 0 up, the second past the first) is dropped. */
fun spansOf(text: String?): List<HeardSpan> = text.orEmpty().split(',').mapNotNull { part ->
    val ends = part.trim().split('-')
    val start = ends.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
    val end = ends.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
    HeardSpan(start, end).takeIf { ends.size == 2 && start >= 0 && end > start }
}

/**
 * A kept play as a row of [PlaysSchema.OPEN_PLAYS] has it, read as leniently as [songPlaysOf]: a value missing or below
 * 0 is 0, a damaged part heard is dropped, real minutes and the time covered missing none (a play from before they were
 * kept). A row without a song or a start is dropped.
 */
@Suppress("LongParameterList")
fun storedPlayOf(path: String?, startedAt: Long?, mediaId: Long?, heardMs: Long?, counted: Long?, durationMs: Long?, positionMs: Long?, spans: String?, clockMs: Long? = null, coveredMs: Long? = null): StoredPlay? {
    if (path.isNullOrBlank() || startedAt == null || startedAt <= 0) return null
    return StoredPlay(
        LoggedPlay(SongRef(path, mediaId?.takeIf { it > 0 }), startedAt, (heardMs ?: 0).coerceAtLeast(0), (counted ?: 0) != 0L, clockMs = clockMs?.coerceAtLeast(0), coveredMs = coveredMs?.coerceAtLeast(0)),
        OpenState((durationMs ?: 0).coerceAtLeast(0), (positionMs ?: 0).coerceAtLeast(0), spansOf(spans)),
    )
}

/**
 * A row of `plays.db` as a query gives it, on every platform as Android's SQLiteCursor reads it: a column by its exact
 * name (case counts; one the query lacks is none), or by its place from 0 (a computed column has no name). [text] gives
 * any value but NULL as text, a number too, which [moodOfferOf] relies on for its `chance`, kept as a REAL; [number]
 * gives a whole number, a REAL cut to one, and none for NULL or text.
 */
interface PlayRow {
    fun text(column: String): String?

    fun number(column: String): Long?

    fun text(index: Int): String?

    fun number(index: Int): Long?
}

/**
 * `plays.db` as the play log and Huddle's history run it, on the platform's SQLite. Every platform's side keeps what
 * Android's SQLiteOpenHelper gives today (OpenHelperSql):
 * - Any thread calls at any time, several at once: the play log and Huddle's history share one, each on Dispatchers.IO.
 * - A [transaction] belongs to the thread that runs it, and [work] never suspends: [query] and [execute] from it are
 *   part of it and see what it wrote so far. Another thread's write waits for it to end; another thread's read sees
 *   only what was committed (plays.db is in WAL mode). It is exclusive, all of it or none: a throw rolls it back and
 *   goes on.
 * - [execute] binds null, String, Long, Int and Double values; [query] binds its values as text, as Android binds
 *   a query's.
 * - Rows read as [PlayRow] says.
 */
interface Sql {
    /** [sql]'s rows with [args], each given to [each]; inside [transaction], with what it has written so far. */
    fun query(sql: String, args: Array<out String>, each: (PlayRow) -> Unit)

    /** Runs [sql], a write, with [args]. */
    fun execute(sql: String, args: Array<out Any?> = emptyArray())

    /** [work] in one transaction, all of it or none: a throw rolls it back and goes on up. */
    fun <T> transaction(work: () -> T): T
}

/**
 * [Sql] over an androidx.sqlite [driver] (the iPhone's bundled SQLite), `plays.db` at [fileName], kept as PlaysDb keeps
 * it on Android: opened at the first call in WAL mode and taken to [PlaysSchema.VERSION] (a newer file kept as it is),
 * then one connection that one thread at a time holds, a [transaction] for all of its length, so another thread's read
 * waits for it and sees only what was committed. A file that does not open is tried again at the next call. One per file
 * and process.
 */
internal class DriverSql(
    private val driver: SQLiteDriver,
    private val fileName: String,
    private val fileSystem: FileSystem? = null,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val noteDir: Path? = null,
    private val log: (String) -> Unit = {},
) : Sql {
    private val lock = SynchronizedObject()
    private var opened: SQLiteConnection? = null

    /** How deep the running [transaction] is: an inner one is part of the outer, as Android nests them. */
    private var depth = 0

    /** An inner [transaction] threw: the outer one then rolls back even if its own work goes on, as Android's. */
    private var childFailed = false

    override fun query(sql: String, args: Array<out String>, each: (PlayRow) -> Unit): Unit = synchronized(lock) {
        connected(again = false) { connection ->
            connection.prepare(sql).use { statement ->
                args.forEachIndexed { at, value -> statement.bindText(at + 1, value) }
                val row = StatementRow(statement)
                while (statement.step()) each(row)
            }
        }
    }

    override fun execute(sql: String, args: Array<out Any?>): Unit = synchronized(lock) {
        connected { connection ->
            connection.prepare(sql).use { statement ->
                args.forEachIndexed { at, value ->
                    when (value) {
                        null -> statement.bindNull(at + 1)
                        is String -> statement.bindText(at + 1, value)
                        is Long -> statement.bindLong(at + 1, value)
                        is Int -> statement.bindLong(at + 1, value.toLong())
                        is Double -> statement.bindDouble(at + 1, value)
                        else -> throw IllegalArgumentException("cannot bind a ${value::class.simpleName}")
                    }
                }
                statement.step()
            }
        }
    }

    override fun <T> transaction(work: () -> T): T = synchronized(lock) {
        if (depth > 0) return@synchronized nested(work)
        connected { connection ->
            connection.execSQL("BEGIN EXCLUSIVE")
            childFailed = false
            try {
                nested(work).also { connection.execSQL(if (childFailed) "ROLLBACK" else "COMMIT") }
            } catch (e: Throwable) {
                rollBack(connection, e)
            }
        }
    }

    /** Its connection closed, so SQLite checkpoints the WAL into the file and deletes it; a later call opens a new one. */
    fun close(): Unit = synchronized(lock) {
        opened?.close()
        opened = null
    }

    private fun <T> nested(work: () -> T): T {
        depth++
        try {
            return work()
        } catch (e: Throwable) {
            if (depth > 1) childFailed = true
            throw e
        } finally {
            depth--
        }
    }

    /** ROLLBACK, then [failure] thrown on: a ROLLBACK that fails too (SQLite may have rolled back already) is kept with it. */
    private fun rollBack(connection: SQLiteConnection, failure: Throwable): Nothing {
        runCatching { connection.execSQL("ROLLBACK") }.exceptionOrNull()?.let(failure::addSuppressed)
        throw failure
    }

    /**
     * [work] on the open connection, under [lock]. A file SQLite finds corrupt there, outside a running [transaction], is
     * closed and kept aside ([keptAside]): Android's onCorruption runs at any statement. A write is then run [again] on a
     * new one; a query throws on, as Android's does, since the rows it already handed over are not all of them.
     */
    private fun <T> connected(again: Boolean = true, work: (SQLiteConnection) -> T): T {
        val connection = connection()
        return try {
            work(connection)
        } catch (e: Exception) {
            if (depth > 0 || !unreadable(e)) throw e
            opened = null
            runCatching { connection.close() }
            if (!keptAside() || !again) throw e
            work(connection())
        }
    }

    /**
     * The open connection. As PlaysDb's onCorruption on Android, with a [fileSystem] and a [noteDir] for the note: a file
     * that is no database is kept aside ([keptAside]) before SQLite opens it, and one SQLite finds corrupt as it opens
     * once closed; then a new one opens. Any other failure throws, as does a file that cannot be kept aside.
     */
    private fun connection(): SQLiteConnection = opened ?: run {
        // SQLite's own test (the first 16 bytes), made first since closing a failed open removes its WAL. Not with a WAL
        // or journal longer than its header: SQLite may read a good first page there.
        val noDatabase = fileSystem != null && noteDir != null && try {
            val file = fileName.toPath()
            listOf("-wal", "-journal").none { (fileSystem.metadataOrNull("$fileName$it".toPath())?.size ?: 0) > 32 } &&
                (fileSystem.metadataOrNull(file)?.size ?: 0) > 0 && fileSystem.read(file) { !request(16) || readByteString(16) != SQLITE_HEADER }
        } catch (_: IOException) {
            false
        }
        if (noDatabase && !keptAside()) throw IOException("$fileName is no database and could not be kept aside")
        try {
            open()
        } catch (e: Exception) {
            if (noDatabase || !unreadable(e) || !keptAside()) throw e
            open()
        }
    }.also { opened = it }

    /** [fileName] kept aside ([keepAside]) and logged as PlaysDb logs it on Android; false when it could not be, or without a [noteDir]. */
    private fun keptAside(): Boolean {
        val kept = keepAside(fileSystem ?: return false, fileName.toPath(), clock(), noteDir ?: return false, log) != null
        log(if (kept) "plays: plays.db unreadable, kept aside" else "plays: plays.db unreadable, could not be kept aside")
        return kept
    }

    /** A new connection to [fileName], set up as PlaysDb's and taken to [PlaysSchema.VERSION]; closed again when that fails. */
    private fun open(): SQLiteConnection = driver.open(fileName).also { connection ->
        try {
            connection.execSQL("PRAGMA journal_mode=WAL")
            // Android's own for WAL: a commit is safe from a crash of the app, and waits for the disk only at checkpoints.
            connection.execSQL("PRAGMA synchronous=NORMAL")
            // Android's too: every connection's busy timeout (SQLiteConnection.cpp BUSY_TIMEOUT_MS), a file's journal
            // limit (config.xml db_journal_size_limit), so a WAL file does not keep its peak size, and a checkpoint every
            // 100 pages (db_wal_autocheckpoint; SQLite's own is 1000).
            connection.execSQL("PRAGMA busy_timeout=2500")
            connection.execSQL("PRAGMA journal_size_limit=524288")
            connection.execSQL("PRAGMA wal_autocheckpoint=100")
            val version = connection.prepare("PRAGMA user_version").use { it.step(); it.getLong(0).toInt() }
            if (version != PlaysSchema.VERSION) {
                connection.execSQL("BEGIN EXCLUSIVE")
                try {
                    PlaysSchema.upgrade(version, PlaysSchema.VERSION) { table -> columns(connection, table) }.forEach(connection::execSQL)
                    connection.execSQL("PRAGMA user_version = ${PlaysSchema.VERSION}")
                    connection.execSQL("COMMIT")
                } catch (e: Throwable) {
                    rollBack(connection, e)
                }
            }
        } catch (e: Throwable) {
            connection.close()
            throw e
        }
    }

    /** [table]'s columns now; none when it is not there. */
    private fun columns(connection: SQLiteConnection, table: String): Set<String> = connection.prepare("PRAGMA table_info($table)").use { statement ->
        val name = (0 until statement.getColumnCount()).first { statement.getColumnName(it) == "name" }
        buildSet { while (statement.step()) add(statement.getText(name)) }
    }

    /**
     * The row [statement] is at. A column is found by its exact name, case and all, and a name the query has twice is its
     * last column, as Android's SQLiteCursor.getColumnIndex finds it (a HashMap); unlike it, a `table.` prefix is not
     * dropped. The plain Cursor.getColumnIndex (any case, the first match) differs; no statement here meets either.
     */
    private class StatementRow(private val statement: SQLiteStatement) : PlayRow {
        private val places = (0 until statement.getColumnCount()).associateBy(statement::getColumnName)

        override fun text(column: String): String? = places[column]?.let(::text)

        override fun number(column: String): Long? = places[column]?.let(::number)

        override fun text(index: Int): String? = if (statement.isNull(index)) null else statement.getText(index)

        override fun number(index: Int): Long? = when (statement.getColumnType(index)) {
            SQLITE_DATA_INTEGER -> statement.getLong(index)
            SQLITE_DATA_FLOAT -> statement.getDouble(index).toLong()
            else -> null
        }
    }
}

/**
 * Android's keepAside (app stats/PlayLog.kt) over Okio, for the iPhone's `plays.db`: [file] moved aside with its journal
 * files as `plays-unreadable-<now>.db` (and `-wal`, `-shm`, `-journal`) beside it, so the next open starts a new file.
 * Never deletes, and never overwrites: when a name is taken, the next millisecond's is used. Its started-over note,
 * `<name>-started-over` in [noteDir] as StartedOver names it, is made first, so backups keep the ones that still hold the
 * plays. The journals move before [file]: SQLite deletes one it finds beside a new, empty file. Null when there is no
 * file, or the note could not be made or a file moved; [file] then stays where it is, and the journals already moved are
 * moved back beside it when they can be, so the next open does not lose its WAL.
 */
internal fun keepAside(fileSystem: FileSystem, file: Path, now: Long, noteDir: Path, log: (String) -> Unit): Path? {
    val dir = file.parent
    if (dir == null || !fileSystem.exists(file)) return null
    try {
        StartedOver(fileSystem, noteDir, file.name).mark()
    } catch (_: IOException) {
        return null
    }
    val ends = listOf("-wal", "-shm", "-journal", "")
    val aside = generateSequence(now) { it + 1 }.map { "plays-unreadable-$it.db" }.first { taken -> ends.none { fileSystem.exists(dir / "$taken$it") } }
    val moved = ArrayList<String>()
    try {
        ends.filter { fileSystem.exists(dir / "${file.name}$it") }.forEach { end ->
            fileSystem.atomicMove(dir / "${file.name}$end", dir / "$aside$end")
            moved += end
        }
    } catch (_: IOException) {
        moved.forEach { end -> runCatching { fileSystem.atomicMove(dir / "$aside$end", dir / "${file.name}$end") }.onFailure { log("plays: a journal could not be moved back") } }
        return null
    }
    return dir / aside
}

/** The first 16 bytes of every SQLite database file. */
private val SQLITE_HEADER = "SQLite format 3\u0000".encodeUtf8()

/** SQLite's result code in the bundled driver's error message. */
private val SQLITE_CODE = Regex("""^Error code: (\d+)""")

/** SQLITE_CORRUPT and SQLITE_NOTADB, as primary codes. */
private val UNREADABLE_CODES = setOf(11, 26)

/** SQLite found the file corrupt or no database: by the code the bundled driver names on the iPhone ("Error code: 11, ..."); the JVM host's names none. */
private fun unreadable(e: Exception): Boolean = SQLITE_CODE.find(e.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()?.and(0xFF) in UNREADABLE_CODES

/**
 * A play as a row of [PlaysSchema.ALL] has it, read as leniently as [storedPlayOf]: a code this version does not know is
 * UNKNOWN (a kind of list: none), a time-zone offset out of range none; a row without how it began has no
 * [LoggedPlay.start], one without how or where it ended no [LoggedPlay.end]. A row without a song or a start is dropped.
 */
fun loggedPlayOf(row: PlayRow): LoggedPlay? {
    val play = storedPlayOf(
        row.text("path"), row.number("started_at"), row.number("media_id"), row.number("heard_ms"), row.number("counted"), null, null, null, row.number("clock_ms"),
        row.number("covered_ms"),
    )?.play ?: return null
    return play.copy(
        start = playStartOf(
            row.text("started_by"), row.text("source"), row.number("shuffled")?.let { it != 0L }, row.text("song_key"), row.text("output"), row.text("playlist_id"),
            row.text("suggested"),
        ),
        zoneOffsetMinutes = zoneOffsetOf(row.number("zone_offset_min")),
        end = playEndedOf(row.text("ended_how"), row.number("ended_at_ms")),
        imported = (row.number("imported") ?: 0) != 0L,
        seeks = seeksOf(row.text("seeks")),
        replay = (row.number("replay") ?: 0) != 0L,
    )
}

/**
 * How a play began as `plays.db` or a backup keeps it, read leniently: none without how ([by]); a code this version
 * does not know is [StartedBy.UNKNOWN], a kind of list, an output or a suggestion it does not know none, Shuffle unknown
 * off; a playlist's id only as [playlistIdOf] gives it.
 */
@Suppress("LongParameterList")
fun playStartOf(by: String?, source: String?, shuffled: Boolean?, songKey: String?, output: String? = null, playlistId: String? = null, suggested: String? = null): PlayStart? = by?.let {
    val kind = enumOf<SourceKind>(source)
    PlayStart(
        enumOf<StartedBy>(it) ?: StartedBy.UNKNOWN,
        kind,
        shuffled ?: false,
        songKey,
        enumOf<OutputKind>(output),
        playlistIdOf(kind, playlistId),
        enumOf<Suggested>(suggested),
    )
}

/**
 * The playlist a play's queue came from, by the [key] of its source of [kind]: a playlist's own id only. Never another
 * list's key (an album's or a folder's holds names or paths), nor a saved queue's made from a playlist (New queue in Add
 * to: a key of its own, [OWN_QUEUE_KEY], as its songs are its own), nor a blank one. The player keeps it with each
 * play, and `plays.db` and backups are read through it.
 */
fun playlistIdOf(kind: SourceKind?, key: String?): String? =
    key?.takeIf { kind == SourceKind.PLAYLIST && it.isNotBlank() && !OWN_QUEUE_KEY.containsMatchIn(it) }

/** How a play ended as kept, read leniently: none without how or where; a code unknown here is [PlayEnd.UNKNOWN], a place below 0 the start. */
fun playEndedOf(how: String?, atMs: Long?): PlayEnded? =
    if (how == null || atMs == null) null else PlayEnded(enumOf<PlayEnd>(how) ?: PlayEnd.UNKNOWN, atMs.coerceAtLeast(0))

/** A time-zone offset as kept, in minutes; none past the farthest a zone is from UTC (18 hours). */
fun zoneOffsetOf(minutes: Long?): Int? = minutes?.takeIf { it in -MAX_ZONE_OFFSET_MINUTES..MAX_ZONE_OFFSET_MINUTES }?.toInt()

private const val MAX_ZONE_OFFSET_MINUTES: Long = 18 * 60

/** An offer as a row of [PlaysSchema.OFFERS] has it, read leniently: one without a session, time, song or chance is dropped. */
fun moodOfferOf(row: PlayRow): MoodOffer? = MoodOffer(
    session = row.number("session") ?: return null,
    at = row.number("at") ?: return null,
    song = row.text("path")?.takeIf(String::isNotBlank) ?: return null,
    slot = (row.number("slot") ?: 0).toInt(),
    chance = row.text("chance")?.toDoubleOrNull() ?: return null,
    explore = (row.number("explore") ?: 0) != 0L,
    reason = row.text("reason"),
    outcome = row.text("outcome"),
    outcomeAt = row.number("outcome_at"),
    sim = row.text("sim"),
)

/**
 * A song's totals as a row of [PlaysSchema.TOTALS] has them, read leniently, because the file may come from an older
 * KJB or a damaged backup: a missing value is none, a count or time below 0 is 0, a last play at 0 or before (or
 * without a play that counted) is none, a MediaStore id below 1 is no hint. A row without a song is dropped.
 */
fun songPlaysOf(path: String?, mediaId: Long?, plays: Long?, lastPlayedAt: Long?, heardMs: Long?): SongPlays? {
    if (path.isNullOrBlank()) return null
    val count = (plays ?: 0).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    return SongPlays(
        song = SongRef(path, mediaId?.takeIf { it > 0 }),
        count = count,
        lastPlayedAt = lastPlayedAt?.takeIf { it > 0 && count > 0 },
        heardMs = (heardMs ?: 0).coerceAtLeast(0),
    )
}

/**
 * `plays.db`'s schema: [STEPS] take the file from each version to the next, so a new install runs them all and an
 * upgrade the ones after its version. A step only adds (a play is never lost), and runs safely again: a downgrade keeps
 * a newer file as it is, and the next upgrade runs the newer steps once more.
 */
object PlaysSchema {
    const val NAME: String = "plays.db"

    /**
     * Version 1: the play log. A play is its song's path and its start (wall-clock millis); [LoggedPlay]'s other fields,
     * the song's MediaStore id as a hint, and `counted` as 0 or 1. Each song's totals are worked out from it.
     * Version 2: the plays still going ([StoredPlay]), each beside its row in the log.
     * Version 3: what each play keeps since the log keeps more ([LoggedPlay.start], [LoggedPlay.zoneOffsetMinutes],
     * [LoggedPlay.end]), codes by name in lower case ([codeOf]); the plays from before keep NULL there. And `imported`:
     * the plays an import made are marked, found by their shape (nothing heard and counted, which a play heard here never
     * is), so a file 3.1.0 kept after a downgrade gets the imports it made marked on the next upgrade too.
     * Version 4: each play's real minutes ([LoggedPlay.clockMs], Insights, KJB 3.2); the plays from before keep NULL.
     * Version 5: the interaction log ([Interaction]), one row per time and kind, codes as in version 3.
     * Version 6: Huddle's history (huddle/HuddleStore.kt, HuddleLog): every card between the user and their friends, both
     * ways, one row per message id with the card as Huddle's JSON, and friends' plays, one row each. Never in the plays
     * section of a backup: only in Huddle's, sealed with its passphrase.
     * Version 7: where each play was heard ([PlayStart.output], a kind of output by its code, never a device) and the
     * playlist it came from ([PlayStart.playlistId]), kept from KJB v4 on for Insights' Where you listen and Top
     * playlists (their cards since KJB v4.1); the plays from before keep NULL there.
     * Version 8: Keep this mood's signals (KJB 4.2): each play's seeks ([seeksText]), whether it was a replay, and the
     * suggestion that put its song in the queue ([PlayStart.suggested], by its code); the plays from before keep NULL
     * there. And `mood_offers`, the songs Keep this mood offered ([MoodOffer]), one row per session, time and song.
     * Version 9: the similarity each offer came from ([MoodOffer.sim], KJB 4.2 sa1); the offers from before keep NULL.
     * Version 10: the Camp log (huddle/CampLog.kt, KJB 4.4 ci1): each Camp this phone was in, one row per Camp id ([CampVisit]),
     * each friend's time in it, the reactions sent and received (one row per reaction id) and the songs it played. On the
     * phone only: never in a backup, never sent.
     * Version 11: Camp recaps (KJB 4.5): each Camp's moments ([KeptMoment]) and, once it ended, its recap ([CampRecap]), one
     * row per Camp id, which a sweep folds the Camp's raw rows into; and a Camp's host and how many in it were no friend.
     * Version 12: the time this phone was in each Camp ([CampVisit.inMs]); its own step because debug builds of 4.5 already
     * left files at version 11 without it. The Camps from before keep NULL there.
     * Version 13: whether a card a friend sent was played ([app.lyrify.huddle.Received.played]): the cards from before read
     * played, so only those that come from now on say "Not played yet".
     * Version 15: how much of its song each play covered ([LoggedPlay.coveredMs]); the plays from before keep NULL there.
     * Version 16: what Autoplay and Smart shuffle offered, a row per batch and one per song ([OfferBatch]): `outcome` is
     * 'played' (`played_at` is its play's start), 'replaced', or none while it was never reached; its song is a row of
     * its own, which goes sooner, as the songs that led the batch do, the strongest first (offer_leaders). `close` is what
     * the picker drew it as: 1 from the songs close to those that led, for the setting's share of them or where no other
     * song was left, or one that often follows in the place of one; 0 from the others. `led` (the number of the leader an
     * offer is close to), offer_leaders and `floor` are not written yet. And the lists looked at ([Look]), a row per song.
     * On the phone only: never in a backup.
     * Tables and columns only: no row is rewritten here.
     */
    val STEPS: List<List<String>> = listOf(
        listOf(
            "CREATE TABLE IF NOT EXISTS plays (path TEXT NOT NULL, started_at INTEGER NOT NULL, media_id INTEGER, " +
                "heard_ms INTEGER NOT NULL DEFAULT 0, counted INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (path, started_at)) WITHOUT ROWID",
            "CREATE INDEX IF NOT EXISTS plays_by_start ON plays (started_at)",
        ),
        listOf(
            "CREATE TABLE IF NOT EXISTS open_plays (path TEXT NOT NULL, started_at INTEGER NOT NULL, duration_ms INTEGER NOT NULL DEFAULT 0, " +
                "position_ms INTEGER NOT NULL DEFAULT 0, spans TEXT NOT NULL DEFAULT '', PRIMARY KEY (path, started_at)) WITHOUT ROWID",
        ),
        listOf(
            "ALTER TABLE plays ADD COLUMN started_by TEXT",
            "ALTER TABLE plays ADD COLUMN source TEXT",
            "ALTER TABLE plays ADD COLUMN shuffled INTEGER",
            "ALTER TABLE plays ADD COLUMN zone_offset_min INTEGER",
            "ALTER TABLE plays ADD COLUMN song_key TEXT",
            "ALTER TABLE plays ADD COLUMN ended_how TEXT",
            "ALTER TABLE plays ADD COLUMN ended_at_ms INTEGER",
            "ALTER TABLE plays ADD COLUMN imported INTEGER NOT NULL DEFAULT 0",
            "UPDATE plays SET imported = 1 WHERE heard_ms = 0 AND counted != 0",
        ),
        listOf("ALTER TABLE plays ADD COLUMN clock_ms INTEGER"),
        listOf(
            "CREATE TABLE IF NOT EXISTS interactions (at INTEGER NOT NULL, kind TEXT NOT NULL, zone_offset_min INTEGER, words TEXT, " +
                "target TEXT, target_key TEXT, PRIMARY KEY (at, kind)) WITHOUT ROWID",
        ),
        listOf(
            "CREATE TABLE IF NOT EXISTS huddle_cards (id TEXT NOT NULL PRIMARY KEY, friend TEXT NOT NULL, sent INTEGER NOT NULL, at INTEGER NOT NULL, " +
                "card TEXT NOT NULL, opened INTEGER NOT NULL DEFAULT 0, dismissed INTEGER NOT NULL DEFAULT 0, delivered INTEGER NOT NULL DEFAULT 1) WITHOUT ROWID",
            "CREATE INDEX IF NOT EXISTS huddle_cards_by_friend ON huddle_cards (friend, at)",
            "CREATE INDEX IF NOT EXISTS huddle_cards_by_time ON huddle_cards (sent, at)",
            "CREATE TABLE IF NOT EXISTS friend_plays (friend TEXT NOT NULL, at INTEGER NOT NULL, title TEXT NOT NULL, artist TEXT, album TEXT, " +
                "duration_ms INTEGER NOT NULL DEFAULT 0, favourite INTEGER NOT NULL DEFAULT 0)",
            "CREATE INDEX IF NOT EXISTS friend_plays_by_friend ON friend_plays (friend, at)",
            "CREATE INDEX IF NOT EXISTS friend_plays_by_time ON friend_plays (at)",
        ),
        listOf("ALTER TABLE plays ADD COLUMN output TEXT", "ALTER TABLE plays ADD COLUMN playlist_id TEXT"),
        listOf(
            "ALTER TABLE plays ADD COLUMN seeks TEXT",
            "ALTER TABLE plays ADD COLUMN replay INTEGER",
            "ALTER TABLE plays ADD COLUMN suggested TEXT",
            "CREATE TABLE IF NOT EXISTS mood_offers (session INTEGER NOT NULL, at INTEGER NOT NULL, path TEXT NOT NULL, slot INTEGER NOT NULL, " +
                "chance REAL NOT NULL, explore INTEGER NOT NULL DEFAULT 0, reason TEXT, outcome TEXT, outcome_at INTEGER, PRIMARY KEY (session, at, path)) WITHOUT ROWID",
        ),
        listOf("ALTER TABLE mood_offers ADD COLUMN sim TEXT"),
        listOf(
            "CREATE TABLE IF NOT EXISTS camp_visits (camp_id TEXT NOT NULL PRIMARY KEY, started_at INTEGER NOT NULL, hosted INTEGER NOT NULL DEFAULT 0, " +
                "ended_at INTEGER, last_seen INTEGER NOT NULL, together_ms INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID",
            "CREATE INDEX IF NOT EXISTS camp_visits_by_start ON camp_visits (started_at)",
            "CREATE TABLE IF NOT EXISTS camp_friends (camp_id TEXT NOT NULL, friend TEXT NOT NULL, together_ms INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY (camp_id, friend)) WITHOUT ROWID",
            "CREATE TABLE IF NOT EXISTS camp_reactions (id TEXT NOT NULL PRIMARY KEY, camp_id TEXT NOT NULL, at INTEGER NOT NULL, emoji TEXT NOT NULL, " +
                "sent INTEGER NOT NULL, friend TEXT, hash TEXT) WITHOUT ROWID",
            "CREATE INDEX IF NOT EXISTS camp_reactions_by_time ON camp_reactions (at)",
            "CREATE TABLE IF NOT EXISTS camp_songs (camp_id TEXT NOT NULL, at INTEGER NOT NULL, hash TEXT NOT NULL, title TEXT NOT NULL, artist TEXT, " +
                "album TEXT, duration_ms INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (camp_id, at)) WITHOUT ROWID",
            "CREATE INDEX IF NOT EXISTS camp_songs_by_time ON camp_songs (at)",
        ),
        listOf(
            "CREATE TABLE IF NOT EXISTS camp_moments (camp_id TEXT NOT NULL, at INTEGER NOT NULL, kind TEXT NOT NULL, friend TEXT, code TEXT, note TEXT, hash TEXT)",
            "CREATE INDEX IF NOT EXISTS camp_moments_by_camp ON camp_moments (camp_id)",
            "CREATE TABLE IF NOT EXISTS camp_recaps (camp_id TEXT NOT NULL PRIMARY KEY, started_at INTEGER NOT NULL, ended_at INTEGER, hosted INTEGER NOT NULL DEFAULT 0, " +
                "recap TEXT NOT NULL) WITHOUT ROWID",
            "CREATE INDEX IF NOT EXISTS camp_recaps_by_start ON camp_recaps (started_at)",
            "ALTER TABLE camp_visits ADD COLUMN host TEXT",
            "ALTER TABLE camp_visits ADD COLUMN others INTEGER",
        ),
        listOf("ALTER TABLE camp_visits ADD COLUMN in_ms INTEGER"),
        listOf("ALTER TABLE huddle_cards ADD COLUMN played INTEGER NOT NULL DEFAULT 1"),
        // Each play numbered with the log's next write as it is written or changed, by the file itself, so a KJB from
        // before does it too. Not on a change of `written` alone: that is the numbering.
        listOf(
            "CREATE TABLE IF NOT EXISTS play_writes (id INTEGER PRIMARY KEY CHECK (id = 0), n INTEGER NOT NULL)",
            "INSERT OR IGNORE INTO play_writes (id, n) VALUES (0, 0)",
            "ALTER TABLE plays ADD COLUMN written INTEGER",
            "CREATE INDEX IF NOT EXISTS plays_by_write ON plays (written)",
            "CREATE TRIGGER IF NOT EXISTS plays_written_new AFTER INSERT ON plays BEGIN " +
                "UPDATE play_writes SET n = n + 1; UPDATE plays SET written = (SELECT n FROM play_writes) WHERE path = NEW.path AND started_at = NEW.started_at; END",
            // Every play column but written: a column added to plays later goes in this list too, in a step that makes it again (step 15).
            "CREATE TRIGGER IF NOT EXISTS plays_written_changed AFTER UPDATE OF path, started_at, media_id, heard_ms, counted, started_by, source, shuffled, zone_offset_min, " +
                "song_key, ended_how, ended_at_ms, imported, clock_ms, output, playlist_id, seeks, replay, suggested ON plays BEGIN " +
                "UPDATE play_writes SET n = n + 1; UPDATE plays SET written = (SELECT n FROM play_writes) WHERE path = NEW.path AND started_at = NEW.started_at; END",
        ),
        listOf(
            "ALTER TABLE plays ADD COLUMN covered_ms INTEGER",
            // Made again with the new column: a file that has the trigger would keep the shorter list.
            "DROP TRIGGER IF EXISTS plays_written_changed",
            "CREATE TRIGGER IF NOT EXISTS plays_written_changed AFTER UPDATE OF path, started_at, media_id, heard_ms, counted, started_by, source, shuffled, zone_offset_min, " +
                "song_key, ended_how, ended_at_ms, imported, clock_ms, output, playlist_id, seeks, replay, suggested, covered_ms ON plays BEGIN " +
                "UPDATE play_writes SET n = n + 1; UPDATE plays SET written = (SELECT n FROM play_writes) WHERE path = NEW.path AND started_at = NEW.started_at; END",
        ),
        listOf(
            "CREATE TABLE IF NOT EXISTS offer_batches (id INTEGER PRIMARY KEY, at INTEGER NOT NULL, surface TEXT NOT NULL, queue TEXT NOT NULL, " +
                "setting TEXT NOT NULL, floor REAL)",
            "CREATE INDEX IF NOT EXISTS offer_batches_by_queue ON offer_batches (queue)",
            "CREATE INDEX IF NOT EXISTS offer_batches_by_time ON offer_batches (at)",
            "CREATE TABLE IF NOT EXISTS offers (batch INTEGER NOT NULL, n INTEGER NOT NULL, kind TEXT NOT NULL, close INTEGER NOT NULL DEFAULT 0, " +
                "outcome TEXT, played_at INTEGER, PRIMARY KEY (batch, n)) WITHOUT ROWID",
            "CREATE TABLE IF NOT EXISTS offer_songs (batch INTEGER NOT NULL, n INTEGER NOT NULL, path TEXT NOT NULL, led INTEGER, PRIMARY KEY (batch, n)) WITHOUT ROWID",
            "CREATE TABLE IF NOT EXISTS offer_leaders (batch INTEGER NOT NULL, n INTEGER NOT NULL, path TEXT NOT NULL, PRIMARY KEY (batch, n)) WITHOUT ROWID",
            "CREATE TABLE IF NOT EXISTS looks (day TEXT NOT NULL, list TEXT NOT NULL, path TEXT NOT NULL, PRIMARY KEY (day, list, path)) WITHOUT ROWID",
        ),
    )

    val VERSION: Int = STEPS.size

    /** The statements that take the file from version [from] to [to]; none to go down. */
    fun upgrade(from: Int, to: Int): List<String> {
        val start = from.coerceIn(0, STEPS.size)
        val end = to.coerceIn(0, STEPS.size)
        return if (start < end) STEPS.subList(start, end).flatten() else emptyList()
    }

    /**
     * [upgrade]'s statements for a file whose tables have the columns [has] gives (none for a table not there), without
     * the columns a step adds that a table has already: SQLite has no ADD COLUMN IF NOT EXISTS, and a file a newer KJB
     * left goes through the same steps again after a downgrade.
     */
    fun upgrade(from: Int, to: Int, has: (table: String) -> Set<String>): List<String> {
        val columns = HashMap<String, Set<String>>()
        return upgrade(from, to).filterNot { sql ->
            val (table, column) = ADD_COLUMN.matchEntire(sql)?.destructured ?: return@filterNot false
            column in columns.getOrPut(table) { has(table) }
        }
    }

    /** A step's column: "ALTER TABLE plays ADD COLUMN song_key TEXT", its table and its name. */
    private val ADD_COLUMN = Regex("""ALTER TABLE (\w+) ADD COLUMN (\w+) .+""")

    /** [play]'s values in [PUT]'s order. */
    fun putArgs(play: LoggedPlay): Array<Any?> = arrayOf(
        play.song.path,
        play.startedAt,
        play.song.mediaStoreId,
        play.heardMs,
        flag(play.counted),
        play.start?.by?.let(::codeOf),
        play.start?.source?.let(::codeOf),
        play.start?.shuffled?.let(::flag),
        play.zoneOffsetMinutes?.toLong(),
        play.start?.songKey,
        play.end?.how?.let(::codeOf),
        play.end?.atMs,
        flag(play.imported),
        play.clockMs,
        play.start?.output?.let(::codeOf),
        play.start?.playlistId,
        seeksText(play.seeks),
        flag(play.replay),
        play.start?.suggested?.let(::codeOf),
        play.coveredMs,
    )

    private fun flag(on: Boolean): Long = if (on) 1L else 0L

    /**
     * The same play again keeps the most heard, its count once counted, its id hint unless a new one is given, how it
     * began and its time zone as first written (a play that goes on after a restart began as it began; a part the first
     * write lacked, such as the song's key before the library was read, filled in by a later one; where it was heard and
     * its playlist too), how it ended as last
     * written, its import mark once marked, and the most real minutes and the most of the song covered written (none until
     * a write has them: NULL is no value to SQLite's max()); its seeks as last written with any (a restore that kept none takes none away), a replay
     * once marked, and the suggestion behind it as first written. Its values: [putArgs].
     */
    const val PUT: String = "INSERT INTO plays (path, started_at, media_id, heard_ms, counted, started_by, source, shuffled, zone_offset_min, song_key, " +
        "ended_how, ended_at_ms, imported, clock_ms, output, playlist_id, seeks, replay, suggested, covered_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
        "ON CONFLICT (path, started_at) DO UPDATE SET media_id = coalesce(excluded.media_id, media_id), " +
        "heard_ms = max(heard_ms, excluded.heard_ms), counted = max(counted, excluded.counted), " +
        "started_by = coalesce(started_by, excluded.started_by), source = coalesce(source, excluded.source), " +
        "shuffled = coalesce(shuffled, excluded.shuffled), zone_offset_min = coalesce(zone_offset_min, excluded.zone_offset_min), " +
        "song_key = coalesce(song_key, excluded.song_key), ended_how = coalesce(excluded.ended_how, ended_how), " +
        "ended_at_ms = coalesce(excluded.ended_at_ms, ended_at_ms), imported = max(imported, excluded.imported), " +
        "clock_ms = coalesce(max(clock_ms, excluded.clock_ms), clock_ms, excluded.clock_ms), " +
        "output = coalesce(output, excluded.output), playlist_id = coalesce(playlist_id, excluded.playlist_id), " +
        "seeks = coalesce(excluded.seeks, seeks), replay = max(coalesce(replay, 0), coalesce(excluded.replay, 0)), suggested = coalesce(suggested, excluded.suggested), " +
        "covered_ms = coalesce(max(covered_ms, excluded.covered_ms), covered_ms, excluded.covered_ms)"

    /** The log's last write (step 14's triggers number each play written or changed), 0 before any: it never goes down, a play taken out or not. */
    const val WRITES: String = "SELECT coalesce(max(n), 0) FROM play_writes"

    /** [SINCE]'s plays written after a write ([WRITES]), new or changed in place. */
    const val WRITTEN: String = "SELECT path, started_at, media_id, heard_ms, counted, started_by, source, shuffled, zone_offset_min, song_key, " +
        "ended_how, ended_at_ms, imported, clock_ms, output, playlist_id, seeks, replay, suggested, covered_ms FROM plays " +
        "WHERE written > CAST(? AS INTEGER) AND started_at >= CAST(? AS INTEGER) ORDER BY started_at, path"

    /** Every play, the short ones too, the oldest first, with all it keeps (a backup; [loggedPlayOf] reads them). */
    const val ALL: String = "SELECT path, started_at, media_id, heard_ms, counted, started_by, source, shuffled, zone_offset_min, song_key, " +
        "ended_how, ended_at_ms, imported, clock_ms, output, playlist_id, seeks, replay, suggested, covered_ms FROM plays ORDER BY started_at, path"

    /** [ALL] from a start on (inclusive), by plays_by_start: suggestions read only the plays since they last read. */
    const val SINCE: String = "SELECT path, started_at, media_id, heard_ms, counted, started_by, source, shuffled, zone_offset_min, song_key, " +
        "ended_how, ended_at_ms, imported, clock_ms, output, playlist_id, seeks, replay, suggested, covered_ms FROM plays WHERE started_at >= CAST(? AS INTEGER) ORDER BY started_at, path"

    const val KEEP_OPEN: String = "INSERT OR REPLACE INTO open_plays (path, started_at, duration_ms, position_ms, spans) VALUES (?, ?, ?, ?, ?)"

    const val LET_GO: String = "DELETE FROM open_plays WHERE path = ? AND started_at = ?"

    /** An import's Undo: its play taken out of the log ([PlayLogStore.removeAll]). */
    const val REMOVE: String = "DELETE FROM plays WHERE path = ? AND started_at = ?"

    /** [interaction]'s values in [NOTE]'s order. */
    fun noteArgs(interaction: Interaction): Array<Any?> = arrayOf(
        interaction.at,
        codeOf(interaction.kind),
        interaction.zoneOffsetMinutes?.toLong(),
        interaction.words,
        interaction.target?.kind?.let(::codeOf),
        interaction.target?.key,
    )

    /** An interaction, replacing the one of the same time and kind (a search's result tapped after it). Its values: [noteArgs]. */
    const val NOTE: String = "INSERT OR REPLACE INTO interactions (at, kind, zone_offset_min, words, target, target_key) VALUES (?, ?, ?, ?, ?, ?)"

    /** A restore's interaction: one of the same time and kind there already stays as the phone has it. Its values: [noteArgs]. */
    const val RESTORE_INTERACTION: String = "INSERT OR IGNORE INTO interactions (at, kind, zone_offset_min, words, target, target_key) VALUES (?, ?, ?, ?, ?, ?)"

    /** The interactions between two bounds, the oldest first ([interactionOf] reads them). */
    const val INTERACTIONS: String = "SELECT at, kind, zone_offset_min, words, target, target_key FROM interactions " +
        "WHERE at >= CAST(? AS INTEGER) AND at < CAST(? AS INTEGER) ORDER BY at, kind"

    /** [offer]'s values in [OFFER]'s order. */
    fun offerArgs(offer: MoodOffer): Array<Any?> =
        arrayOf(offer.session, offer.at, offer.song, offer.slot.toLong(), offer.chance, flag(offer.explore), offer.reason, offer.outcome, offer.outcomeAt, offer.sim)

    /** An offer, kept as first noted (its side too), its outcome taken when one comes and never taken away. Its values: [offerArgs]. */
    const val OFFER: String = "INSERT INTO mood_offers (session, at, path, slot, chance, explore, reason, outcome, outcome_at, sim) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
        "ON CONFLICT (session, at, path) DO UPDATE SET outcome = coalesce(excluded.outcome, outcome), outcome_at = coalesce(excluded.outcome_at, outcome_at)"

    /** The offers between two bounds, the oldest first ([moodOfferOf] reads them). */
    const val OFFERS: String = "SELECT session, at, path, slot, chance, explore, reason, outcome, outcome_at, sim FROM mood_offers " +
        "WHERE at >= CAST(? AS INTEGER) AND at < CAST(? AS INTEGER) ORDER BY at, path"

    /** Values: when, the surface's code, the queue's id, the setting's code. */
    const val BATCH: String = "INSERT INTO offer_batches (at, surface, queue, setting) VALUES (?, ?, ?, ?)"

    /** A song of the batch just written, in one transaction with it, then its path ([OFFER_SONG]). Values: its number from 0, its kind, close or not. */
    const val BATCH_OFFER: String = "INSERT INTO offers (batch, n, kind, close) SELECT max(id), ?, ?, ? FROM offer_batches"

    /** Values: the song's number in the batch just written, its path. */
    const val OFFER_SONG: String = "INSERT INTO offer_songs (batch, n, path) SELECT max(id), ?, ? FROM offer_batches"

    /** A song still waiting that made way for others. Values: its path, the queue's id. */
    const val OFFER_REPLACED: String = "UPDATE offers SET outcome = 'replaced' WHERE outcome IS NULL AND (batch, n) IN " +
        "(SELECT s.batch, s.n FROM offer_batches AS b JOIN offer_songs AS s ON s.batch = b.id WHERE s.path = ? AND b.queue = ?)"

    /** The latest offer of a play's song in its queue, unless it has an outcome. Values: the play's start, its path, the queue's id. */
    const val OFFER_PLAYED: String = "UPDATE offers SET outcome = 'played', played_at = ? WHERE outcome IS NULL AND (batch, n) = " +
        "(SELECT s.batch, s.n FROM offer_batches AS b JOIN offer_songs AS s ON s.batch = b.id WHERE s.path = ? AND b.queue = ? ORDER BY s.batch DESC LIMIT 1)"

    /** The offers' songs from before a time let go; and later the offers, then their batches ([BATCHES_BEFORE]). */
    const val OFFER_SONGS_BEFORE: String = "DELETE FROM offer_songs WHERE batch IN (SELECT id FROM offer_batches WHERE at < ?)"

    const val OFFER_LEADERS_BEFORE: String = "DELETE FROM offer_leaders WHERE batch IN (SELECT id FROM offer_batches WHERE at < ?)"

    const val OFFERS_BEFORE: String = "DELETE FROM offers WHERE batch IN (SELECT id FROM offer_batches WHERE at < ?)"

    const val BATCHES_BEFORE: String = "DELETE FROM offer_batches WHERE at < ?"

    const val LOOK: String = "INSERT OR IGNORE INTO looks (day, list, path) VALUES (?, ?, ?)"

    const val LOOKS_BEFORE: String = "DELETE FROM looks WHERE day < ?"

    const val LOOKS: String = "SELECT day, list, path FROM looks WHERE day >= ? ORDER BY day, list"

    /** A search's words forgotten (Recent searches' "×"), the search kept. */
    const val FORGET: String = "UPDATE interactions SET words = NULL WHERE at = ? AND kind = 'search'"

    /** A Huddle card, kept once: one of the same message id there already stays as it is (opened, delivered). */
    const val KEEP_CARD: String = "INSERT OR IGNORE INTO huddle_cards (id, friend, sent, at, card, opened, dismissed, delivered, played) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"

    /** A friend's play, kept once: one with all the same values there already is the same play, sent again. */
    const val KEEP_FRIEND_PLAY: String = "INSERT INTO friend_plays (friend, at, title, artist, album, duration_ms, favourite) SELECT ?1, ?2, ?3, ?4, ?5, ?6, ?7 " +
        "WHERE NOT EXISTS (SELECT 1 FROM friend_plays WHERE friend = ?1 AND at = ?2 AND title = ?3 AND artist IS ?4 AND album IS ?5 AND duration_ms = ?6 AND favourite = ?7)"

    /** Friends' plays from before a time let go. */
    const val FRIEND_PLAYS_BEFORE: String = "DELETE FROM friend_plays WHERE at < ?"

    /** A friend's plays past the newest so many ([friend], then how many) let go. */
    const val FRIEND_PLAYS_PAST: String = "DELETE FROM friend_plays WHERE rowid IN " +
        "(SELECT rowid FROM friend_plays WHERE friend = ?1 ORDER BY at DESC, rowid DESC LIMIT -1 OFFSET ?2)"

    /** A received card opened, and put away too when asked (1); a put away one stays so. */
    const val CARD_OPENED: String = "UPDATE huddle_cards SET opened = 1, dismissed = max(dismissed, ?) WHERE id = ? AND sent = 0"

    /** A received card played: a play of its song counted. */
    const val CARD_PLAYED: String = "UPDATE huddle_cards SET played = 1 WHERE id = ? AND sent = 0"

    const val FORGET_FRIEND_CARDS: String = "DELETE FROM huddle_cards WHERE friend = ?"

    const val FORGET_FRIEND_PLAYS: String = "DELETE FROM friend_plays WHERE friend = ?"

    private const val CARD_COLUMNS: String = "SELECT id, friend, sent, at, card, opened, dismissed, delivered, played FROM huddle_cards"

    /** One card by its message id. */
    const val CARD: String = "$CARD_COLUMNS WHERE id = ?"

    /**
     * Not a Camp's song file (sc1, user 2026-12-01): a song a Camp moved to a member so it plays in sync, which no friend
     * sent with Send. Only such a card's file names its Camp (`"c"`, Messages' CAMP_ID_KEY: the one key `c` a card's JSON
     * has), and every KJB since Camps (4.2) names it, so the rows kept before this hide too. Its row stays, as kept.
     */
    private const val NOT_CAMP: String = "instr(card, '\"c\":') = 0"

    /** A friend's cards, both ways, the newest first: a page, by how many and from which. */
    const val THREAD: String = "$CARD_COLUMNS WHERE friend = ? AND $NOT_CAMP ORDER BY at DESC, id DESC LIMIT CAST(? AS INTEGER) OFFSET CAST(? AS INTEGER)"

    /** The cards friends sent, the newest first: a page. */
    const val RECEIVED: String = "$CARD_COLUMNS WHERE sent = 0 AND $NOT_CAMP ORDER BY at DESC, id DESC LIMIT CAST(? AS INTEGER) OFFSET CAST(? AS INTEGER)"

    /** The cards friends sent not played yet, the newest first. */
    const val UNPLAYED: String = "$CARD_COLUMNS WHERE sent = 0 AND played = 0 AND $NOT_CAMP ORDER BY at DESC, id DESC"

    const val RECEIVED_FROM: String = "$CARD_COLUMNS WHERE sent = 0 AND friend = ? AND $NOT_CAMP ORDER BY at DESC, id DESC LIMIT CAST(? AS INTEGER) OFFSET CAST(? AS INTEGER)"

    /** Every card, both ways, the newest first: a page (a backup, Insights' You and your friends). */
    const val CARDS: String = "$CARD_COLUMNS WHERE $NOT_CAMP ORDER BY at DESC, id DESC LIMIT CAST(? AS INTEGER) OFFSET CAST(? AS INTEGER)"

    private const val FRIEND_PLAY_COLUMNS: String = "SELECT friend, at, title, artist, album, duration_ms, favourite FROM friend_plays"

    /** A friend's plays, the newest first: a page. */
    const val FRIEND_PLAYS: String = "$FRIEND_PLAY_COLUMNS WHERE friend = ? ORDER BY at DESC, rowid DESC LIMIT CAST(? AS INTEGER) OFFSET CAST(? AS INTEGER)"

    /** Every friend's plays, the newest first: a page (a backup). */
    const val ALL_FRIEND_PLAYS: String = "$FRIEND_PLAY_COLUMNS ORDER BY at DESC, rowid DESC LIMIT CAST(? AS INTEGER) OFFSET CAST(? AS INTEGER)"

    /** Every friend's plays from a start on (inclusive), the oldest first (Suggestions). */
    const val FRIEND_PLAYS_SINCE: String = "$FRIEND_PLAY_COLUMNS WHERE at >= CAST(? AS INTEGER) ORDER BY at, rowid"

    /**
     * A Camp this phone is in, written again as it goes ([CampLog.keepCamp]): one of the same Camp id is the same Camp (rejoined
     * after Leave too), which keeps its first start as first written (a rejoin with the clock set back moves nothing) and
     * whether this phone started it, takes the end as last written (none while it goes on again) and the latest look, and
     * adds the time together and in it; it keeps its host as first written, none staying none (a host forgotten is never
     * written back), and the most others it saw. Its values: [campVisitArgs].
     */
    const val CAMP_VISIT: String = "INSERT INTO camp_visits (camp_id, started_at, hosted, ended_at, last_seen, together_ms, host, others, in_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) " +
        "ON CONFLICT (camp_id) DO UPDATE SET ended_at = excluded.ended_at, " +
        "last_seen = max(last_seen, excluded.last_seen), together_ms = together_ms + excluded.together_ms, " +
        "others = max(coalesce(others, 0), coalesce(excluded.others, 0)), in_ms = coalesce(in_ms, 0) + excluded.in_ms"

    /** A friend's time in a Camp (its Camp id, the friend id, the time), added to what that Camp kept of them. */
    const val CAMP_FRIEND: String = "INSERT INTO camp_friends (camp_id, friend, together_ms) VALUES (?, ?, ?) " +
        "ON CONFLICT (camp_id, friend) DO UPDATE SET together_ms = together_ms + excluded.together_ms"

    /** A reaction, kept once by its id. Its values: [keptReactionArgs]. */
    const val CAMP_REACTION: String = "INSERT OR IGNORE INTO camp_reactions (id, camp_id, at, emoji, sent, friend, hash) VALUES (?, ?, ?, ?, ?, ?, ?)"

    /** A song a Camp played, kept once by its Camp and time. Its values: [keptCampSongArgs]. */
    const val CAMP_SONG: String = "INSERT OR IGNORE INTO camp_songs (camp_id, at, hash, title, artist, album, duration_ms) VALUES (?, ?, ?, ?, ?, ?, ?)"

    /** The Camps still going when the app last stopped (a crash, a kill): each ends at its last look. */
    const val CLOSE_CAMPS: String = "UPDATE camp_visits SET ended_at = last_seen WHERE ended_at IS NULL"

    private const val CAMP_VISIT_COLUMNS: String = "SELECT v.camp_id AS camp_id, v.started_at AS started_at, v.hosted AS hosted, v.ended_at AS ended_at, " +
        "v.last_seen AS last_seen, v.together_ms AS together_ms, v.host AS host, v.others AS others, v.in_ms AS in_ms, f.friend AS friend, f.together_ms AS friend_ms " +
        "FROM camp_visits AS v LEFT JOIN camp_friends AS f ON f.camp_id = v.camp_id"

    /** The Camps started from a time on (inclusive), each row with one friend of it (none: NULL), the oldest first ([campVisitsOf]). */
    const val CAMP_VISITS: String = "$CAMP_VISIT_COLUMNS WHERE v.started_at >= CAST(? AS INTEGER) ORDER BY v.started_at, v.camp_id, f.friend"

    /** The reactions from a time on (inclusive), the oldest first ([keptReactionOf]). */
    const val CAMP_REACTIONS: String = "SELECT id, camp_id, at, emoji, sent, friend, hash FROM camp_reactions WHERE at >= CAST(? AS INTEGER) ORDER BY at, id"

    /** The songs Camps played from a time on (inclusive), the oldest first ([keptCampSongOf]). */
    const val CAMP_SONGS: String = "SELECT camp_id, at, hash, title, artist, album, duration_ms FROM camp_songs WHERE at >= CAST(? AS INTEGER) ORDER BY at, camp_id"

    /** A moment of a Camp (KJB 4.5). Its values: [keptMomentArgs]. */
    const val CAMP_MOMENT: String = "INSERT INTO camp_moments (camp_id, at, kind, friend, code, note, hash) VALUES (?, ?, ?, ?, ?, ?, ?)"

    /** A Camp's recap, written over the one it had. Its values: [campRecapArgs]. */
    const val CAMP_RECAP: String = "INSERT OR REPLACE INTO camp_recaps (camp_id, started_at, ended_at, hosted, recap) VALUES (?, ?, ?, ?, ?)"

    /**
     * The recaps of the Camps started from a time on (inclusive), and of each Camp rejoined from then (its raw rows started
     * then), both bounds the same time; the oldest first ([campRecapOf]).
     */
    const val CAMP_RECAPS: String = "SELECT recap FROM camp_recaps WHERE started_at >= CAST(? AS INTEGER) " +
        "OR camp_id IN (SELECT camp_id FROM camp_visits WHERE started_at >= CAST(? AS INTEGER)) ORDER BY started_at, camp_id"

    /** The Camps with raw rows and none still going: what a sweep folds. */
    const val CAMPS_TO_FOLD: String = "SELECT camp_id FROM (SELECT camp_id FROM camp_visits UNION SELECT camp_id FROM camp_friends UNION " +
        "SELECT camp_id FROM camp_reactions UNION SELECT camp_id FROM camp_songs UNION SELECT camp_id FROM camp_moments) " +
        "WHERE camp_id NOT IN (SELECT camp_id FROM camp_visits WHERE ended_at IS NULL) ORDER BY camp_id"

    /** One Camp's rows, by its id ([campRowsOf]): its visit with each friend, its reactions, songs and moments, the oldest first, and its recap. */
    const val CAMP_VISIT_OF: String = "$CAMP_VISIT_COLUMNS WHERE v.camp_id = ? ORDER BY f.friend"
    const val CAMP_REACTIONS_OF: String = "SELECT id, camp_id, at, emoji, sent, friend, hash FROM camp_reactions WHERE camp_id = ? ORDER BY at, id"
    const val CAMP_SONGS_OF: String = "SELECT camp_id, at, hash, title, artist, album, duration_ms FROM camp_songs WHERE camp_id = ? ORDER BY at"
    const val CAMP_MOMENTS_OF: String = "SELECT camp_id, at, kind, friend, code, note, hash FROM camp_moments WHERE camp_id = ? ORDER BY at, rowid"
    const val CAMP_RECAP_OF: String = "SELECT recap FROM camp_recaps WHERE camp_id = ?"

    /** A Camp folded: its raw rows go, its recap kept. Each statement's value: the Camp's id. */
    val CAMP_FOLDED: List<String> = listOf("camp_visits", "camp_friends", "camp_reactions", "camp_songs", "camp_moments").map { "DELETE FROM $it WHERE camp_id = ?" }

    /** The moments of a Camp with neither a visit nor a recap, by its id. */
    const val CAMP_MOMENTS_DROPPED: String = "DELETE FROM camp_moments WHERE camp_id = ?"

    /** A recap that names a friend forgotten but cannot be read, by its Camp's id. */
    const val CAMP_RECAP_DROPPED: String = "DELETE FROM camp_recaps WHERE camp_id = ?"

    /** The Camps whose recap may name a friend, by the friend's id. */
    const val RECAPS_WITH: String = "SELECT camp_id FROM camp_recaps WHERE instr(recap, ?) > 0 ORDER BY camp_id"

    const val FORGET_FRIEND_CAMPS: String = "DELETE FROM camp_friends WHERE friend = ?"

    /** A friend forgotten: their reactions a stranger's, still counted; values: the friend's id. */
    const val FORGET_FRIEND_REACTIONS: String = "UPDATE camp_reactions SET friend = NULL WHERE friend = ?"

    /**
     * A friend forgotten still counts among the people of each Camp they were in or hosted, as one who is no friend, as
     * [CampRecap.without] keeps them; before [FORGET_FRIEND_CAMPS] and [FORGET_FRIEND_HOST]. Values: the friend's id, twice.
     */
    const val FORGET_FRIEND_PEOPLE: String = "UPDATE camp_visits SET others = coalesce(others, 0) + 1 WHERE host = ? OR camp_id IN (SELECT camp_id FROM camp_friends WHERE friend = ?)"

    /** A friend forgotten (KJB 4.5) is no Camp's host, and their moments are a stranger's, with no note; values: the friend's id. */
    const val FORGET_FRIEND_HOST: String = "UPDATE camp_visits SET host = NULL WHERE host = ?"

    const val FORGET_FRIEND_MOMENTS: String = "UPDATE camp_moments SET friend = NULL, note = NULL WHERE friend = ?"

    /** A dedication to a friend forgotten, with its note; values: the dedication's kind, the friend's id. */
    const val FORGET_FRIEND_DEDICATED: String = "UPDATE camp_moments SET code = NULL, note = NULL WHERE kind = ? AND code = ?"

    /** Per play still going: path, start, id hint, time heard, counted, length, position, parts heard, real minutes, time covered ([storedPlayOf]). */
    const val OPEN_PLAYS: String = "SELECT o.path, o.started_at, p.media_id, p.heard_ms, p.counted, o.duration_ms, o.position_ms, o.spans, p.clock_ms AS clock_ms, p.covered_ms AS covered_ms " +
        "FROM open_plays AS o JOIN plays AS p ON p.path = o.path AND p.started_at = o.started_at"

    /**
     * Per song, between two bounds: path, latest id hint, plays counted, the last of those, time heard ([songPlaysOf]).
     * Without the short plays ([LoggedPlay.isShort]), which the log keeps only since it keeps how plays end: every list,
     * count and total read from here reads as it did before.
     */
    const val TOTALS: String = "SELECT path, " +
        "(SELECT media_id FROM plays AS latest WHERE latest.path = plays.path AND (latest.counted != 0 OR latest.heard_ms >= ${PlayCounter.MIN_LOGGED_MS}) " +
        "ORDER BY started_at DESC LIMIT 1), " +
        "COUNT(CASE WHEN counted != 0 THEN 1 END), MAX(CASE WHEN counted != 0 THEN started_at END), SUM(heard_ms) " +
        "FROM plays WHERE started_at >= CAST(? AS INTEGER) AND started_at < CAST(? AS INTEGER) AND (counted != 0 OR heard_ms >= ${PlayCounter.MIN_LOGGED_MS}) GROUP BY path"
}

/** [PlayLogStore] over [db], on [io]. The log gets exception names only. */
class SqlPlayLog(private val db: Sql, private val io: CoroutineDispatcher = Dispatchers.IO, private val log: (String) -> Unit = {}) : PlayLogStore {
    override suspend fun put(play: LoggedPlay, open: OpenState?): Boolean = withContext(io) {
        try {
            val path = play.song.path
            db.transaction {
                db.execute(PlaysSchema.PUT, PlaysSchema.putArgs(play))
                if (open == null) {
                    db.execute(PlaysSchema.LET_GO, arrayOf<Any?>(path, play.startedAt))
                } else {
                    db.execute(PlaysSchema.KEEP_OPEN, arrayOf<Any?>(path, play.startedAt, open.durationMs, open.positionMs, spansText(open.spans)))
                }
            }
            play.start?.queue?.let { queue ->
                // On its own: an offer not marked never costs the play.
                try {
                    db.execute(PlaysSchema.OFFER_PLAYED, arrayOf<Any?>(play.startedAt, path, queue))
                } catch (e: Exception) {
                    log("offers: a play not marked (${e::class.simpleName})")
                }
            }
            true
        } catch (e: Exception) {
            log("plays: not written (${e::class.simpleName})")
            false
        }
    }

    override suspend fun openPlays(): List<StoredPlay> = withContext(io) {
        try {
            buildList {
                db.query(PlaysSchema.OPEN_PLAYS, emptyArray()) { row ->
                    storedPlayOf(row.text(0), row.number(1), row.number(2), row.number(3), row.number(4), row.number(5), row.number(6), row.text(7), row.number("clock_ms"), row.number("covered_ms"))
                        ?.let(::add)
                }
            }
        } catch (e: Exception) {
            log("plays: open plays not read (${e::class.simpleName})")
            emptyList()
        }
    }

    override suspend fun totals(from: Long?, until: Long?): List<SongPlays> = withContext(io) {
        try {
            val bounds = arrayOf((from ?: Long.MIN_VALUE).toString(), (until ?: Long.MAX_VALUE).toString())
            buildList {
                db.query(PlaysSchema.TOTALS, bounds) { row ->
                    songPlaysOf(row.text(0), row.number(1), row.number(2), row.number(3), row.number(4))?.let(::add)
                }
            }
        } catch (e: Exception) {
            log("plays: not read (${e::class.simpleName})")
            emptyList()
        }
    }

    override suspend fun all(): List<LoggedPlay>? = withContext(io) {
        try {
            buildList { db.query(PlaysSchema.ALL, emptyArray()) { row -> loggedPlayOf(row)?.let(::add) } }
        } catch (e: Exception) {
            log("plays: not read for a backup (${e::class.simpleName})")
            null
        }
    }

    override suspend fun since(from: Long): List<LoggedPlay>? = withContext(io) {
        try {
            buildList { db.query(PlaysSchema.SINCE, arrayOf(from.toString())) { row -> loggedPlayOf(row)?.let(::add) } }
        } catch (e: Exception) {
            log("plays: not read for suggestions (${e::class.simpleName})")
            null
        }
    }

    override suspend fun writes(): Long? = withContext(io) {
        try {
            var last = 0L
            db.query(PlaysSchema.WRITES, emptyArray()) { row -> last = row.number(0) ?: 0 }
            last
        } catch (e: Exception) {
            log("plays: writes not read (${e::class.simpleName})")
            null
        }
    }

    override suspend fun written(after: Long, from: Long): List<LoggedPlay>? = withContext(io) {
        try {
            buildList { db.query(PlaysSchema.WRITTEN, arrayOf(after.toString(), from.toString())) { row -> loggedPlayOf(row)?.let(::add) } }
        } catch (e: Exception) {
            log("plays: not read for friends' cards (${e::class.simpleName})")
            null
        }
    }

    override suspend fun putAll(plays: List<LoggedPlay>, interactions: List<Interaction>): Boolean = withContext(io) {
        try {
            db.transaction {
                plays.forEach { play -> db.execute(PlaysSchema.PUT, PlaysSchema.putArgs(play)) }
                interactions.forEach { interaction -> db.execute(PlaysSchema.RESTORE_INTERACTION, PlaysSchema.noteArgs(interaction)) }
            }
            true
        } catch (e: Exception) {
            log("plays: ${plays.size} not restored, with ${interactions.size} interactions (${e::class.simpleName})")
            false
        }
    }

    override suspend fun removeAll(plays: List<LoggedPlay>): Boolean = withContext(io) {
        try {
            db.transaction {
                plays.forEach { play ->
                    val key = arrayOf<Any?>(play.song.path, play.startedAt)
                    db.execute(PlaysSchema.LET_GO, key)
                    db.execute(PlaysSchema.REMOVE, key)
                }
            }
            true
        } catch (e: Exception) {
            log("plays: ${plays.size} not removed (${e::class.simpleName})")
            false
        }
    }

    override suspend fun note(interaction: Interaction): Boolean = withContext(io) {
        try {
            db.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(interaction))
            true
        } catch (e: Exception) {
            log("interactions: not written (${e::class.simpleName})")
            false
        }
    }

    override suspend fun interactions(from: Long?, until: Long?): List<Interaction>? = withContext(io) {
        try {
            val bounds = arrayOf((from ?: Long.MIN_VALUE).toString(), (until ?: Long.MAX_VALUE).toString())
            buildList { db.query(PlaysSchema.INTERACTIONS, bounds) { row -> interactionOf(row)?.let(::add) } }
        } catch (e: Exception) {
            log("interactions: not read (${e::class.simpleName})")
            null
        }
    }

    override suspend fun offer(offer: MoodOffer): Boolean = withContext(io) {
        try {
            db.execute(PlaysSchema.OFFER, PlaysSchema.offerArgs(offer))
            true
        } catch (e: Exception) {
            log("mood offers: not written (${e::class.simpleName})")
            false
        }
    }

    override suspend fun offers(from: Long?, until: Long?): List<MoodOffer>? = withContext(io) {
        try {
            val bounds = arrayOf((from ?: Long.MIN_VALUE).toString(), (until ?: Long.MAX_VALUE).toString())
            buildList { db.query(PlaysSchema.OFFERS, bounds) { row -> moodOfferOf(row)?.let(::add) } }
        } catch (e: Exception) {
            log("mood offers: not read (${e::class.simpleName})")
            null
        }
    }

    override suspend fun offered(queue: String, batches: List<OfferBatch>, replaced: List<String>): Boolean = withContext(io) {
        try {
            db.transaction {
                replaced.forEach { path -> db.execute(PlaysSchema.OFFER_REPLACED, arrayOf<Any?>(path, queue)) }
                batches.forEach { batch ->
                    listOf(PlaysSchema.OFFER_SONGS_BEFORE, PlaysSchema.OFFER_LEADERS_BEFORE).forEach { db.execute(it, arrayOf<Any?>(batch.at - SONGS_KEPT_DAYS * 86_400_000L)) }
                    listOf(PlaysSchema.OFFERS_BEFORE, PlaysSchema.BATCHES_BEFORE).forEach { db.execute(it, arrayOf<Any?>(batch.at - OFFERS_KEPT_MS)) }
                    db.execute(PlaysSchema.BATCH, arrayOf<Any?>(batch.at, codeOf(batch.surface), queue, batch.setting))
                    batch.offers.forEachIndexed { n, offer ->
                        db.execute(PlaysSchema.BATCH_OFFER, arrayOf<Any?>(n.toLong(), offer.kind, if (offer.close) 1L else 0L))
                        db.execute(PlaysSchema.OFFER_SONG, arrayOf<Any?>(n.toLong(), offer.song))
                    }
                }
            }
            true
        } catch (e: Exception) {
            log("offers: ${batches.size} batches not written (${e::class.simpleName})")
            false
        }
    }

    override suspend fun looked(look: Look): Boolean = withContext(io) {
        try {
            db.transaction {
                db.execute(PlaysSchema.LOOKS_BEFORE, arrayOf<Any?>(look.day.minus(SONGS_KEPT_DAYS, DateTimeUnit.DAY).toString()))
                look.songs.forEach { db.execute(PlaysSchema.LOOK, arrayOf<Any?>(look.day.toString(), look.list, it)) }
            }
            true
        } catch (e: Exception) {
            log("looks: not written (${e::class.simpleName})")
            false
        }
    }

    override suspend fun looks(from: LocalDate): List<Look>? = withContext(io) {
        try {
            buildList { db.query(PlaysSchema.LOOKS, arrayOf(from.toString())) { row -> add(Triple(row.text(0)!!, row.text(1)!!, row.text(2)!!)) } }
                .groupBy({ it.first to it.second }, { it.third }).map { (at, songs) -> Look(LocalDate.parse(at.first), at.second, songs.toSet()) }
        } catch (e: Exception) {
            log("looks: not read (${e::class.simpleName})")
            null
        }
    }

    override suspend fun forget(times: List<Long>): Boolean = withContext(io) {
        try {
            db.transaction {
                times.forEach { at -> db.execute(PlaysSchema.FORGET, arrayOf<Any?>(at)) }
            }
            true
        } catch (e: Exception) {
            log("interactions: ${times.size} searches' words not forgotten (${e::class.simpleName})")
            false
        }
    }
}
