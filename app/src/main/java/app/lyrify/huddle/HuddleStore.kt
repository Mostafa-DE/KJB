package app.lyrify.huddle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import androidx.core.database.sqlite.transaction
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import app.lyrify.LOG_TAG
import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.backup.JsonFields.text
import app.lyrify.data.StartedOver
import app.lyrify.data.writeWithRetries
import app.lyrify.stats.PlayRow
import app.lyrify.stats.PlaysSchema
import app.lyrify.stats.SqlPlayLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Reads and writes [HuddleState]. A file that is not Huddle's state at all is first copied to [backupDir] as
 * `huddle-corrupt-<epochMillis>.json` (the newest copy only, in app-private files like the file itself), then reported,
 * so Huddle starts over without losing it; one from a newer KJB is left as it is. The log gets the copy's name and size only.
 */
internal class HuddleSerializer(private val backupDir: File, private val clock: () -> Long, private val log: (String) -> Unit) : Serializer<HuddleState> {
    override val defaultValue: HuddleState = HuddleState()

    override suspend fun readFrom(input: InputStream): HuddleState {
        val bytes = input.readBytes()
        val text = bytes.decodeToString()
        // Not corrupt: left as it is for the newer KJB, never started over (an IOException, not a CorruptionException).
        if (HuddleJson.fromNewer(text)) throw IOException("huddle from a newer schema")
        return try {
            HuddleJson.decode(text)
        } catch (e: SerializationException) {
            throw CorruptionException("Unreadable huddle, kept as ${keep(bytes)}", e)
        }
    }

    override suspend fun writeTo(t: HuddleState, output: OutputStream) {
        output.write(HuddleJson.encode(t).encodeToByteArray())
    }

    private fun keep(bytes: ByteArray): String {
        StartedOver(backupDir, NOTE).mark()
        val copies = backupDir.listFiles().orEmpty().filter { it.name.startsWith(BACKUP_PREFIX) && it.name.endsWith(BACKUP_SUFFIX) }
        copies.firstOrNull { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }?.let { return it.name }
        val copy = File(backupDir, "$BACKUP_PREFIX${clock()}$BACKUP_SUFFIX")
        // On storage before Huddle starts over.
        Files.write(copy.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
        log("huddle unreadable: kept as ${copy.name} (${bytes.size} bytes), starting over")
        copies.forEach { old ->
            try {
                Files.deleteIfExists(old.toPath())
            } catch (e: IOException) {
                log("huddle: old copy ${old.name} not removed: ${e.javaClass.simpleName}")
            }
        }
        return copy.name
    }

    companion object {
        /** Its [StartedOver] note's name. */
        const val NOTE: String = "huddle"
        private const val BACKUP_PREFIX: String = "huddle-corrupt-"
        private const val BACKUP_SUFFIX: String = ".json"
    }
}

/** Huddle's DataStore at [file]: one per file and process. It starts over only once [HuddleSerializer] kept a copy in [backupDir]. */
internal fun huddleStore(file: File, backupDir: File, scope: CoroutineScope, clock: () -> Long, log: (String) -> Unit): DataStore<HuddleState> =
    DataStoreFactory.create(
        serializer = HuddleSerializer(backupDir, clock, log),
        corruptionHandler = ReplaceFileCorruptionHandler { HuddleState() },
        scope = scope,
        produceFile = { file },
    )

/** [HuddleStorage] on a DataStore; a failed write is retried a few times, then reported. */
class HuddleFiles internal constructor(private val store: DataStore<HuddleState>, private val log: (String) -> Unit) : HuddleStorage {
    /** False while `huddle.json` cannot be read (an empty Huddle stands in), so a backup leaves Huddle out, as [SettingsRepository.readable]. */
    @Volatile
    var readable: Boolean = false
        private set

    override val state: Flow<HuddleState> = store.data.onEach { readable = true }.catch { e ->
        if (e !is IOException) throw e
        readable = false
        log("huddle unreadable: ${e.javaClass.simpleName}")
        emit(HuddleState())
    }

    override suspend fun change(change: (HuddleState) -> HuddleState): Boolean =
        writeWithRetries(onFailure = { log("huddle not written: ${it.javaClass.simpleName}") }) { store.updateData(change) }

    companion object {
        private var shared: HuddleFiles? = null

        /**
         * The app's: app-private `files/datastore/huddle.json`, a copy of an unreadable one in `files`; never in Android's
         * backups (allowBackup is off), only in KJB's own ([HuddleBackup]), sealed when a passphrase is set. One per process.
         */
        @Synchronized
        fun of(context: Context): HuddleFiles = shared ?: run {
            val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
            val file = context.applicationContext.dataStoreFile("huddle.json")
            HuddleFiles(huddleStore(file, context.applicationContext.filesDir, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis, log), log)
        }.also { shared = it }
    }
}

/**
 * Huddle's photos (4.3, av1): yours ([OWN]) and each friend's by their [Friend.id], as their profile brought it
 * ([Message.Profile.photo]), a small JPEG file each in [dir], app-private (never in huddle.json, which is written often,
 * nor Android's backups; KJB's own backup carries them, [HuddleBackup]). Read once off the main thread ([load]); [shown]
 * holds them, empty until then.
 */
class HuddlePhotos(private val dir: File, private val io: CoroutineDispatcher = Dispatchers.IO, private val log: (String) -> Unit = {}) {
    private val held = MutableStateFlow<Map<String, NowCover>>(emptyMap())

    /** Every photo held, yours under [OWN]: what the faces draw. */
    val shown: StateFlow<Map<String, NowCover>> = held.asStateFlow()

    /** One read or write at a time; [read] once [dir] was read. */
    private val lock = Mutex()
    private var read = false

    /** Every photo, read from [dir] at the first call: each `<id>.jpg` within [Messages.PHOTO_MAX_BYTES]. */
    suspend fun load(): Map<String, NowCover> = lock.withLock { loaded() }

    /**
     * [id]'s photo kept (written aside, then moved over the one before), or let go for none; false when it could not be
     * written, or [id] is not a key KJB makes, and the one before stays.
     */
    suspend fun put(id: String, photo: NowCover?): Boolean = lock.withLock {
        loaded()
        if (!KEY.matches(id)) return@withLock false
        val file = File(dir, id + SUFFIX)
        val aside = File(dir, id + SUFFIX + PART)
        val written = withContext(io) {
            try {
                if (photo == null) {
                    Files.deleteIfExists(file.toPath())
                } else {
                    dir.mkdirs()
                    FileOutputStream(aside).use { out ->
                        out.write(photo.jpeg)
                        out.fd.sync()
                    }
                    Files.move(aside.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                }
                true
            } catch (e: IOException) {
                aside.delete()
                log("huddle: a photo not written (${e.javaClass.simpleName})")
                false
            }
        }
        if (written) held.update { if (photo == null) it - id else it + (id to photo) }
        written
    }

    /** The photos of friends not among [ids] let go: friends who left or were removed. Yours stays. */
    suspend fun keep(ids: Set<String>) {
        load().keys.filter { it != OWN && it !in ids }.forEach { put(it, null) }
    }

    /** What [dir] holds, read at the first call; under [lock]. */
    private suspend fun loaded(): Map<String, NowCover> {
        if (!read) {
            held.value = withContext(io) {
                dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(SUFFIX) && it.length() in 1..Messages.PHOTO_MAX_BYTES }.mapNotNull { file ->
                    try {
                        file.name.removeSuffix(SUFFIX) to NowCover(file.readBytes())
                    } catch (e: IOException) {
                        log("huddle: a photo not read (${e.javaClass.simpleName})")
                        null
                    }
                }.toMap()
            }
            read = true
        }
        return held.value
    }

    companion object {
        /** Your own photo's key, never a friend's id (base64url of [Huddle]'s friend id bytes). */
        const val OWN: String = HuddleBackup.OWN

        /** A key KJB makes: [OWN] or a friend's id, base64url, so always a plain file name. */
        private val KEY = Regex("[A-Za-z0-9_-]{1,64}")
        private const val SUFFIX = ".jpg"
        private const val PART = ".part"
    }
}

/** [card]'s values in [PlaysSchema.KEEP_CARD]'s order: the card itself as a message holds it ([Messages.cardJson]). */
internal fun keptCardArgs(card: KeptCard): Array<Any?> = arrayOf(
    card.id,
    card.friend,
    if (card is Sent) 1L else 0L,
    card.at,
    Messages.cardJson(card.card).toString(),
    if ((card as? Received)?.opened == true) 1L else 0L,
    if ((card as? Received)?.dismissed == true) 1L else 0L,
    if ((card as? Sent)?.delivered == false) 0L else 1L,
)

/** [play]'s values in [PlaysSchema.KEEP_FRIEND_PLAY]'s order. */
internal fun friendPlayArgs(play: FriendPlay): Array<Any?> =
    arrayOf(play.friend, play.at, play.song.title, play.song.artist, play.song.album, play.song.durationMs, if (play.favourite) 1L else 0L)

/**
 * A card as a row of [PlaysSchema.CARD] has it, read leniently: one without its id, friend or time, or whose card does not
 * read ([Messages.cardOf]), is dropped; a mark that is not a number reads as not opened, not put away, and delivered.
 */
internal fun keptCardOf(row: PlayRow): KeptCard? {
    val id = row.text("id")?.takeIf(String::isNotEmpty) ?: return null
    val friend = row.text("friend")?.takeIf(String::isNotEmpty) ?: return null
    val at = row.number("at") ?: return null
    val card = row.text("card")?.let(::jsonObject)?.let(Messages::cardOf) ?: return null
    return if ((row.number("sent") ?: 0) != 0L) {
        Sent(id, friend, at, card, delivered = row.number("delivered") != 0L)
    } else {
        Received(id, friend, at, card, opened = (row.number("opened") ?: 0) != 0L, dismissed = (row.number("dismissed") ?: 0) != 0L)
    }
}

/**
 * A friend's play as a row of [PlaysSchema.FRIEND_PLAYS] has it, read leniently: one without a friend, a time or a title is
 * dropped; a length below 0 (or none) is 0, a favourite mark that is not a number is not one.
 */
internal fun friendPlayOf(row: PlayRow): FriendPlay? {
    val friend = row.text("friend")?.takeIf(String::isNotEmpty) ?: return null
    val at = row.number("at") ?: return null
    val title = row.text("title")?.takeIf(String::isNotEmpty) ?: return null
    val song = CardSong(title, row.text("artist"), row.text("album"), (row.number("duration_ms") ?: 0).coerceAtLeast(0))
    return FriendPlay(friend, at, song, favourite = (row.number("favourite") ?: 0) != 0L)
}

/** The Camp [campId]'s raw rows and its recap: each of PlaysSchema's reads of one Camp run by [query] with its values, each row given to the reader. */
internal fun campRowsOf(campId: String, query: (sql: String, args: Array<String>, each: (PlayRow) -> Unit) -> Unit): CampHistory {
    fun <T> rows(sql: String, row: (PlayRow) -> T?): List<T> = buildList { query(sql, arrayOf(campId)) { row(it)?.let(::add) } }
    return CampHistory(
        campVisitsOf(rows(PlaysSchema.CAMP_VISIT_OF, ::campVisitOf)),
        rows(PlaysSchema.CAMP_REACTIONS_OF, ::keptReactionOf),
        rows(PlaysSchema.CAMP_SONGS_OF, ::keptCampSongOf),
        rows(PlaysSchema.CAMP_MOMENTS_OF, ::keptMomentOf),
        rows(PlaysSchema.CAMP_RECAP_OF, ::campRecapOf),
    )
}

/** Insights' Camps from [from] ([CampLog.campHistorySince]): each read run by [query] with its values, as [campRowsOf]'s. */
internal fun campsSinceOf(from: Long, query: (sql: String, args: Array<String>, each: (PlayRow) -> Unit) -> Unit): CampHistory {
    val at = from.toString()
    fun <T> rows(sql: String, vararg args: String, row: (PlayRow) -> T?): List<T> = buildList { query(sql, arrayOf(*args)) { row(it)?.let(::add) } }
    return CampHistory(
        campVisitsOf(rows(PlaysSchema.CAMP_VISITS, at, row = ::campVisitOf)),
        rows(PlaysSchema.CAMP_REACTIONS, at, row = ::keptReactionOf),
        rows(PlaysSchema.CAMP_SONGS, at, row = ::keptCampSongOf),
        recaps = rows(PlaysSchema.CAMP_RECAPS, at, at, row = ::campRecapOf),
    )
}

/**
 * [HuddleLog] and the Camp log ([CampLog]) over `plays.db` ([db]: the play log's own helper, StatsGraph.db), on [io]. The log
 * gets counts and exception names only.
 */
class SqlHuddleLog(private val db: SQLiteOpenHelper, private val io: CoroutineDispatcher = Dispatchers.IO, private val log: (String) -> Unit = {}) : HuddleLog, CampLog {
    override suspend fun keep(cards: List<KeptCard>, plays: List<FriendPlay>, playsFrom: Long): Boolean = withContext(io) {
        try {
            db.writableDatabase.transaction {
                cards.forEach { execSQL(PlaysSchema.KEEP_CARD, keptCardArgs(it)) }
                plays.forEach { execSQL(PlaysSchema.KEEP_FRIEND_PLAY, friendPlayArgs(it)) }
                execSQL(PlaysSchema.FRIEND_PLAYS_BEFORE, arrayOf<Any?>(playsFrom))
                plays.mapTo(HashSet()) { it.friend }.forEach { friend -> execSQL(PlaysSchema.FRIEND_PLAYS_PAST, arrayOf<Any?>(friend, HuddleLog.PLAYS_PER_FRIEND)) }
            }
            true
        } catch (e: Exception) {
            log("huddle: ${cards.size} cards and ${plays.size} plays not kept (${e.javaClass.simpleName})")
            false
        }
    }

    override suspend fun card(id: String): KeptCard? = read("card", PlaysSchema.CARD, id, row = ::keptCardOf)?.firstOrNull()

    override suspend fun thread(friend: String, from: Int, limit: Int): List<KeptCard>? =
        read("thread", PlaysSchema.THREAD, friend, limit.toString(), from.toString(), row = ::keptCardOf)

    override suspend fun received(from: Int, limit: Int): List<Received>? =
        read("cards", PlaysSchema.RECEIVED, limit.toString(), from.toString()) { keptCardOf(it) as? Received }

    override suspend fun received(friend: String, from: Int, limit: Int): List<Received>? =
        read("cards", PlaysSchema.RECEIVED_FROM, friend, limit.toString(), from.toString()) { keptCardOf(it) as? Received }

    override suspend fun cards(from: Int, limit: Int): List<KeptCard>? = read("cards", PlaysSchema.CARDS, limit.toString(), from.toString(), row = ::keptCardOf)

    override suspend fun plays(friend: String?, from: Int, limit: Int): List<FriendPlay>? = if (friend == null) {
        read("plays", PlaysSchema.ALL_FRIEND_PLAYS, limit.toString(), from.toString(), row = ::friendPlayOf)
    } else {
        read("plays", PlaysSchema.FRIEND_PLAYS, friend, limit.toString(), from.toString(), row = ::friendPlayOf)
    }

    override suspend fun playsSince(from: Long): List<FriendPlay>? = read("plays", PlaysSchema.FRIEND_PLAYS_SINCE, from.toString(), row = ::friendPlayOf)

    override suspend fun opened(id: String, dismissed: Boolean): Boolean = write("opened") { execSQL(PlaysSchema.CARD_OPENED, arrayOf<Any?>(if (dismissed) 1L else 0L, id)) }

    override suspend fun opened(ids: List<String>): Boolean = write("opened") { ids.forEach { execSQL(PlaysSchema.CARD_OPENED, arrayOf<Any?>(0L, it)) } }

    override suspend fun forget(friend: String): Boolean = write("forget") {
        execSQL(PlaysSchema.FORGET_FRIEND_CARDS, arrayOf<Any?>(friend))
        execSQL(PlaysSchema.FORGET_FRIEND_PLAYS, arrayOf<Any?>(friend))
        execSQL(PlaysSchema.FORGET_FRIEND_PEOPLE, arrayOf<Any?>(friend, friend))
        execSQL(PlaysSchema.FORGET_FRIEND_CAMPS, arrayOf<Any?>(friend))
        execSQL(PlaysSchema.FORGET_FRIEND_REACTIONS, arrayOf<Any?>(friend))
        execSQL(PlaysSchema.FORGET_FRIEND_HOST, arrayOf<Any?>(friend))
        execSQL(PlaysSchema.FORGET_FRIEND_MOMENTS, arrayOf<Any?>(friend))
        execSQL(PlaysSchema.FORGET_FRIEND_DEDICATED, arrayOf<Any?>(CampRecap.DEDICATED, friend))
    } && forgetInRecaps(friend)

    override suspend fun keepCamp(visit: CampVisit): Boolean = write("camp") {
        execSQL(PlaysSchema.CAMP_VISIT, campVisitArgs(visit))
        visit.friends.forEach { (friend, ms) -> execSQL(PlaysSchema.CAMP_FRIEND, arrayOf<Any?>(visit.campId, friend, ms)) }
    }

    override suspend fun keepReaction(reaction: KeptReaction): Boolean = write("reaction") { execSQL(PlaysSchema.CAMP_REACTION, keptReactionArgs(reaction)) }

    override suspend fun keepCampSong(song: KeptCampSong): Boolean = write("camp song") { execSQL(PlaysSchema.CAMP_SONG, keptCampSongArgs(song)) }

    override suspend fun closeCamps(): Boolean = write("camps closed") { execSQL(PlaysSchema.CLOSE_CAMPS) }

    override suspend fun keepMoment(moment: KeptMoment): Boolean = write("moment") { execSQL(PlaysSchema.CAMP_MOMENT, keptMomentArgs(moment)) }

    override suspend fun foldCamps(skip: Set<String>): Boolean {
        val camps = read("camps to fold", PlaysSchema.CAMPS_TO_FOLD) { it.text("camp_id") } ?: return false
        return camps.filterNot(skip::contains).map { campId ->
            write("camp folded") {
                val recap = campRecapsOf(campRows(campId)).singleOrNull()
                if (recap == null) {
                    execSQL(PlaysSchema.CAMP_MOMENTS_DROPPED, arrayOf<Any?>(campId))
                } else {
                    execSQL(PlaysSchema.CAMP_RECAP, campRecapArgs(recap))
                    PlaysSchema.CAMP_FOLDED.forEach { execSQL(it, arrayOf<Any?>(campId)) }
                }
            }
        }.all { it }
    }

    override suspend fun recapOf(campId: String): CampRecap? = withContext(io) {
        try {
            // In one transaction, so a sweep never runs between reading the recap and the rows it folds.
            db.writableDatabase.transaction { campRecapsOf(campRows(campId)).singleOrNull() }
        } catch (e: Exception) {
            log("huddle: recap not read (${e.javaClass.simpleName})")
            null
        }
    }

    override suspend fun campHistorySince(from: Long): CampHistory? = withContext(io) {
        try {
            // In one transaction, so a sweep never runs between reading the recaps and the raw rows.
            db.writableDatabase.transaction { campsSinceOf(from) { sql, args, each -> rows(sql, args, each) } }
        } catch (e: Exception) {
            log("huddle: camps not read (${e.javaClass.simpleName})")
            null
        }
    }

    /**
     * Each recap naming [friend] rewritten without them ([CampRecap.without]), one recap a transaction. One that names them
     * but cannot be read goes.
     */
    private suspend fun forgetInRecaps(friend: String): Boolean {
        val camps = read("recaps to scrub", PlaysSchema.RECAPS_WITH, friend) { it.text("camp_id") } ?: return false
        return camps.map { campId ->
            write("recap scrubbed") {
                val recap = campRows(campId).recaps.singleOrNull()
                if (recap == null) execSQL(PlaysSchema.CAMP_RECAP_DROPPED, arrayOf<Any?>(campId)) else execSQL(PlaysSchema.CAMP_RECAP, campRecapArgs(recap.without(friend)))
            }
        }.all { it }
    }

    /** The Camp [campId]'s raw rows and its recap ([campRowsOf]). */
    private fun SQLiteDatabase.campRows(campId: String): CampHistory = campRowsOf(campId) { sql, args, each -> rows(sql, args, each) }

    /** [sql]'s rows with [args], each given to [each]. */
    private fun SQLiteDatabase.rows(sql: String, args: Array<String>, each: (PlayRow) -> Unit) = rawQuery(sql, args).use { rows ->
        val at = SqlPlayLog.CursorRow(rows)
        while (rows.moveToNext()) each(at)
    }

    /** [sql]'s rows with [args] (text, as the platform binds a query's), each read by [row]; null when [what] could not be read. */
    private suspend fun <T> read(what: String, sql: String, vararg args: String, row: (PlayRow) -> T?): List<T>? = withContext(io) {
        try {
            db.readableDatabase.rawQuery(sql, args).use { rows ->
                val at = SqlPlayLog.CursorRow(rows)
                buildList { while (rows.moveToNext()) row(at)?.let(::add) }
            }
        } catch (e: Exception) {
            log("huddle: $what not read (${e.javaClass.simpleName})")
            null
        }
    }

    /** [work] in one transaction; false when [what] could not be written. */
    private suspend fun write(what: String, work: SQLiteDatabase.() -> Unit): Boolean = withContext(io) {
        try {
            db.writableDatabase.transaction(body = work)
            true
        } catch (e: Exception) {
            log("huddle: $what not written (${e.javaClass.simpleName})")
            false
        }
    }
}
