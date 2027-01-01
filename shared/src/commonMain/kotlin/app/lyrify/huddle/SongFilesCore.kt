@file:OptIn(ExperimentalAtomicApi::class)

package app.lyrify.huddle

import app.lyrify.ConcurrentMap
import app.lyrify.SecureRandom
import app.lyrify.backup.SongMatcher
import app.lyrify.cut.CutFormats
import app.lyrify.data.keepCopy
import app.lyrify.data.writeSynced
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.lyrics.LrcFormat
import app.lyrify.lyrics.TrackNames
import app.lyrify.player.QueueBook
import app.lyrify.readIfThere
import app.lyrify.settings.ReceivedSongs
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndIncrement
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.time.TimeSource

/** Huddle as song files use it: friends, a card to one, and a Camp signal (a RESEND) at once. */
interface FileFriends {
    suspend fun friends(): List<Friend>

    /** Sends [card] to [friendId], with its song file's synced [lyrics] beside it (4.3); false for a friend gone. */
    suspend fun send(friendId: String, card: Card, lyrics: CardLyrics? = null): Boolean

    suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer?

    /** The server's clock, which no change of this phone's clock moves. */
    val time: ServerTime
}

/** The phone's parts of song files: hashing, saving into the KJB folder, room on the disk, the background jobs. */
interface FilePhone {
    /** The song at [path]'s audio hash, as ContentHasher.full makes it; null when it cannot be read or is not [size] long. */
    suspend fun hash(path: String, size: Long): String?

    /**
     * [part] copied into the kjb folder as "<Artist> - <Title>.<ext>": its path; null when not saved.
     * [chosen] hears that path before anything goes there (c5): false, not written down, saves nothing. [at], a path
     * written down so by a run stopped part way, is taken again while it holds no song and, on Android, no hidden copy of it is
     * there: never a second copy, nor an empty one.
     * [moved] hears that path as soon as the copy is there, before the scan (u6): false, not written down, takes it back.
     */
    suspend fun save(part: Path, song: CardSong, ext: String, at: String? = null, chosen: suspend (String) -> Boolean = { true }, moved: suspend (String) -> Boolean = { true }): String?

    /**
     * The song at [path] as it is now, one look for all of it; null while it cannot be reached, which says nothing of it.
     * One gone has size and time 0, as java.io says it. The time is java.io's on Android, never Okio's: File.lastModified
     * has whole seconds before Android 14, and those are in the books of songs still waiting to go.
     */
    fun stored(path: String): StoredSong?

    /** Whether the song or part at [path] is there, a file; never an error. */
    fun isFile(path: String): Boolean

    /**
     * The song file of [size] bytes arriving at [part] ([SongArrival]): with a map of its records beside it ([keep]), else a
     * [window] of them in memory. Its reader waits [waitMs] for a record. [whole]: a file already here.
     */
    fun arrival(part: String, size: Long, keep: Boolean, waitMs: Long, window: Int = SongArrival.WINDOW_RECORDS, whole: Boolean = false): SongArrival

    /** Whether the player reads a song file still arriving ([SongFiles.source]); the iPhone's opens whole files alone ([SongFiles.file]). */
    val playsArriving: Boolean get() = true

    /**
     * Whether this phone plays a song file with this [ending], without its dot. One it can't never comes by itself, in a Camp not at
     * all ([SongFiles.fetch]); Download and Get it, where they are offered, fetch it all the same ([SongFiles.download]).
     */
    fun plays(ending: String): Boolean = true

    /** Whether a song of [size] bytes fits on the disk, with room to spare. */
    fun room(size: Long): Boolean

    /** Whether songs may be saved into the kjb folder now: All files access given. */
    fun canSave(): Boolean

    /** The download of [fileId] as a background job, on Wi-Fi only or any network; [follow]: after one running now, never dropped. */
    fun receiveLater(fileId: String, wifiOnly: Boolean, follow: Boolean = false)

    /** The upload of [fileId] as a background job. */
    fun sendLater(fileId: String)

    /** A live Camp needs the upload of [fileId]: on the iPhone it takes one of the Camp's own places ([SongFileJobs.send]). */
    fun sendFirst(fileId: String) {}

    /** Settings > Huddle > "Download received songs on Wi-Fi only". */
    suspend fun wifiOnly(): Boolean

    /** Settings > Huddle > "Song requests from friends" on Ask me (item 140, fx13). */
    suspend fun askFirst(): Boolean

    /** Settings > Huddle > "Songs friends send me": Listen first, Always keep, or Ask before downloading (fx13). */
    suspend fun receivedSongs(): ReceivedSongs

    /** The player's queues, once read; null while they cannot be. */
    fun queues(): Flow<QueueBook?>

    /** The playlists and Favourites; null while they cannot be read. */
    fun playlists(): Flow<PlaylistsState?>

    /** [change] made in the playlists and Favourites, with no other change of them meanwhile; false when it was not stored. */
    suspend fun updatePlaylists(change: (PlaylistsState) -> PlaylistsState): Boolean

    /** The library told of the song saved at [path], as [save] tells it once its copy is there. */
    suspend fun scan(path: String)

    /** The name a stopped Keep took at [path] in the kjb folder given back while it is still empty: never a song. Nothing where [save] takes no empty name. */
    suspend fun letGo(path: String) {}

    /** The library's songs, once it is read for the first time; null when it could not be read. */
    suspend fun songs(): List<Song>?

    /**
     * The first of the songs at [paths] whose audio hash is [hash], as [hash] makes it: the start of each read first, so
     * one of another format is never read whole (u6). Null for none.
     */
    suspend fun sameAudio(paths: List<String>, hash: String): String?

    /** The library's song [ref] names. */
    suspend fun song(ref: SongRef): Song?

    /**
     * The synced lyrics of the song at [path], [durationMs] long, to send with its file (4.3): its `.lrc` and who made it
     * ([Messages.lyrics]); null without one that can go.
     */
    suspend fun lyricsOf(path: String, durationMs: Long): CardLyrics?

    /**
     * The received song saved at [path] ([save]) handed to KJB's lyrics pipeline as [song], as a download is (4.3): the
     * synced [lyrics] its friend sent written as its `.lrc` where it has none, else the usual lookup.
     */
    suspend fun lyrics(path: String, song: CardSong, lyrics: CardLyrics?)

    companion object {
        /** The room a received song leaves free, as an opened file's copy does. */
        const val SPARE_BYTES: Long = 200L * 1024 * 1024
    }
}

/** A song of this phone as [FilePhone.stored] found it: its [size] in bytes and its time, as [SentFile] keeps them. */
interface StoredSong {
    val size: Long
    val modifiedAt: Long

    /** [body] over its bytes, opened for this and closed after; throws IOException when they cannot be read. */
    fun <T> read(body: (SongBytes) -> T): T
}

/** How a background job's run went: done, to be tried again, or over for good. */
enum class FileStep { DONE, RETRY, FAILED }

/** A job's place among the few that run at once: given back while its run only waits, so files with bytes to move go first. */
interface FileTurn {
    fun leave()

    /**
     * In line for a place again; nothing for a run that has one. Cancelled for a download once a Camp needs the song or
     * nothing more of it can be kept: the run goes on without a place then.
     */
    suspend fun take()

    /** [work], one part of an upload with its later tries, as it may begin. */
    suspend fun <T> part(work: suspend () -> T): T = work()
}

/** A song file as the player reads it. */
interface RecordSource {
    val size: Long

    /**
     * Up to [length] bytes from [position] into [into] at [offset], never past the record that holds [position]: how many,
     * or -1 at the end. Blocks for a record not here yet; IOException when it does not come in time.
     */
    fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int

    /** A reader opened it. */
    fun hold()

    /** That reader let go of it. */
    fun release()
}

/**
 * A song file as its fetch fills it, record by record, while the player may read it: the phone's own
 * ([FilePhone.arrival]). Thread-safe.
 */
interface SongArrival : RecordSource {
    /** How many records it has in all. */
    val records: Int

    /** Its records stay on the disk; else only a window of them, in memory. */
    val keep: Boolean

    /** Records here: on disk, or fetched once. */
    val count: Int
    val complete: Boolean

    /** The player moved or waits: the fetch looks again ([next]). */
    val moved: StateFlow<Long>

    /** The file will not come (tampered, gone, or let go): readers and the fetch stop waiting. */
    var failed: Boolean

    fun has(record: Int): Boolean

    /** Whether [records] are here, and the first: a Camp song not playing yet plays from them without waiting (C). */
    fun readyAt(records: IntRange): Boolean

    /** The record to fetch next; null for none now. */
    fun next(): Int?

    /** The last record of one fetch from [first] (one GET). */
    fun runEnd(first: Int): Int

    /** Record [record], opened. */
    fun put(record: Int, plain: ByteArray)

    /** Writes down which records are on disk, after the records themselves ([keepRecords]). */
    fun keepMap()

    /** Lets go of the file (a window's records too); the files on disk stay. */
    fun close()

    /** Deletes its part and map: now, or once the player reading it lets go. */
    fun delete()

    companion object {
        /** A window's records: 4 MiB, the full disk's small cache. */
        const val WINDOW_RECORDS: Int = 64
    }
}

/**
 * The records a song of [records] records, [lengthMs] long, needs here to play from [fromMs] without waiting: from the one
 * before its place (by its share of the length; tags, a cover and a variable bit rate move it a little) to
 * [READY_AHEAD_MS] on. All of them for a length not known.
 */
fun campRecords(fromMs: Long, lengthMs: Long, records: Int): IntRange {
    if (lengthMs <= 0 || records <= 0) return 0 until records
    fun at(ms: Long) = (ms.coerceIn(0, lengthMs).toDouble() / lengthMs * records).toInt().coerceIn(0, records - 1)
    return (at(fromMs) - 1).coerceAtLeast(0)..at(fromMs + READY_AHEAD_MS)
}

/** A Camp song coming in plays this far on from where it comes in without waiting. */
const val READY_AHEAD_MS: Long = 10_000

/**
 * A song file this phone sent ([path], its audio [hash]): its id and end on the server, its owner id and key (dropped
 * once it [expiresAt]), each friend's [tokens], and the [waiting] cards that go once the upload is [done]. Kept
 * [SongFiles.KEEP_MS] after it ended, so a friend's Ask again finds the song. While it uploads, the SHA-256 of each part's
 * plain bytes as first [sealed] (fx17): a part's records always take the same nonces, so it only ever goes from those bytes.
 * The friends on 4.4 whose card went at once with the file on request ([SongFile.onRequest], u6), till they answer
 * ([asked]): it goes up once one needs it, or at [askedUntil]; a friend who has the song gives back their token. [forCamp]:
 * sent for a Camp this phone has not left since, nor heard the end of.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SentFile(
    val fileId: String,
    val owner: String?,
    val key: String?,
    val hash: String,
    val path: String,
    val ext: String,
    val size: Long,
    val modifiedAt: Long,
    val parts: Int,
    val expiresAt: Long,
    val song: CardSong,
    val tokens: Map<String, String> = emptyMap(),
    val waiting: List<WaitingCard> = emptyList(),
    val done: Boolean = false,
    val sealed: Map<Int, String> = emptyMap(),
    val asked: List<String> = emptyList(),
    val askedUntil: Long = 0,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val forCamp: Boolean = false,
)

/**
 * A song file's card for [friendId], with its [note], for the Camp [campId] or none, naming the [song] as this send named
 * it (a friend's "Get <name>'s copy" names it as their card does, item 140); none from before: the file's own. The song's
 * synced [lyrics] go beside it to a friend whose KJB reads them (4.3, [Messages.LYRICS_LEVEL]).
 */
@Serializable
data class WaitingCard(val friendId: String, val note: String? = null, val campId: String? = null, val song: CardSong? = null, val lyrics: CardLyrics? = null)

/** A token let go whose ack has not answered yet: sent again at each [SongFiles.resume] till its file's end (c5). */
@Serializable
private data class OwedAck(val fileId: String, val token: String, val expiresAt: Long)

/** [acks] owed on top of these, one per file and token. */
private fun List<OwedAck>.owing(acks: List<OwedAck>): List<OwedAck> = (this + acks).distinctBy { it.fileId to it.token }

/** These without [token] of [fileId]: a row or card that takes it again needs it, so it is no longer owed (c5). */
private fun List<OwedAck>.takenBack(fileId: String, token: String?): List<OwedAck> = filterNot { it.fileId == fileId && it.token == token }

/**
 * What `huddle-files.json` holds: song files sent, song files received, friends' asks to send one again, and acks owed.
 * [leaving]: the names of the listen folder's files that are to go (kept, or their days over), written down with the change
 * that ended each, till they went or their song is here again; no other file of that folder is ever deleted, one no record
 * names stays.
 */
@Serializable
private data class FileBook(
    val sent: List<SentFile> = emptyList(),
    val incoming: List<IncomingFile> = emptyList(),
    val asks: List<ResendAsk> = emptyList(),
    val wants: List<Want> = emptyList(),
    val owed: List<OwedAck> = emptyList(),
    val leaving: List<String> = emptyList(),
)

/**
 * Sending and receiving song files (spec 3, items 98, 103, 110 to 113): end to end sealed, through the server's bucket,
 * kept there 3 days at most.
 *
 * - [send]: the song (150 MiB at most) to friends at level 2, each with their own token; a friend on an older KJB gets the
 *   song's card alone. A file sent before with the same hash is granted, not uploaded again (a Camp's NEED, a RESEND).
 *   Its [upload] runs as a background job: 3 parts at once, retried after 2, 10 and 30 s, then `files/done`, whose list of
 *   missing parts also resumes a run stopped half way. The cards go then; a Camp's at once, so members stream while the
 *   host uploads. A friend on 4.4 gets theirs at once, its file on request (u6): the upload waits for their phone's answer
 *   ([ASK_MS] at most) and never goes when every one of them has the song.
 * - A card with a file ([received]) is fetched in the background ([receive]): records by Range into a sparse file, each
 *   checked on arrival, resumed from the records on disk; the whole song's hash checked, saved into the kjb folder (item 139),
 *   or on Listen first the app's own ([listenDir]), and acknowledged, so the server lets it go once every friend has it. A
 *   card past its end, or the server's gone, says the song expired: [askAgain] asks the friend, who [sendAgain]s it.
 * - "Get <name>'s copy" ([getCopy], item 140): a WANT wakes the friend's phone, which [send]s its copy of the song at once
 *   (with "Song requests from friends" on Ask me, an ask on the Huddle page and in a notification first, whose Not now
 *   answers NOT_NOW), or answers NOT_HERE: no copy here, or none whose file can go; the ask is kept when that did not
 *   reach them.
 * - With "Songs friends send me" on Ask before downloading, a card's file is [FileStage.HELD] on the server till its end, or
 *   till [download]; one asked for with Get <name>'s copy comes at once. On Listen first it comes whole into the app's own
 *   listen folder ([IncomingFile.listen]), plays from its card and is saved only by [keep]; it goes [LISTEN_MS]
 *   after it landed ([start], [resume], the server's first answer). On Always keep, and for one asked for, it is saved as above. One this phone can't play ([FilePhone.plays]) is HELD either
 *   way, its sender told nothing, and a Camp's failed, without a window too.
 * - A Camp's song ([fetch]) plays while it arrives (`kjbfile://<fileId>`, [source]); on a full disk only through a small
 *   window in memory, never saved, and let go once the Camp moved on ([played]). A temporary copy (fx14) comes whole as a
 *   kept one does, into the app's own folder, and goes on leave, end ([ended]) or the next [start]. On a phone whose player
 *   opens whole files alone ([FilePhone.playsArriving]) it plays once it is all here, and a full disk is no room for it.
 * - A song's synced lyrics (4.3) go beside its card to a friend whose KJB reads them ([Messages.LYRICS_LEVEL]); once the
 *   song is saved they are written as its `.lrc` through the lyrics pipeline, or without any it is looked up as a download
 *   is ([FilePhone.lyrics]). A temporary copy's lie beside it till it goes, and Save takes them along ([keep]).
 *
 * `huddle-files.json` ([book]) keeps keys and tokens: never in a backup. Logs hold no id, hash, key, token, name or tag.
 */
class SongFiles(
    private val friends: FileFriends,
    private val server: FileServer,
    private val bucket: Bucket,
    private val phone: FilePhone,
    /** Where songs arriving are kept: `noBackupFilesDir/received`. */
    private val dir: Path,
    private val book: Path,
    /** The server new files go to: Huddle's. */
    private val host: String,
    /** The servers files are fetched from: Huddle's own. */
    private val hosts: List<String>,
    private val clock: () -> Long,
    private val random: SecureRandom,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    /** The waits before each try again of a part, or a range. */
    private val retryMs: List<Long> = RETRY_MS,
    /** How long the player waits for a record. */
    private val waitMs: Long = WAIT_MS,
    private val windowRecords: Int = SongArrival.WINDOW_RECORDS,
    /** Where a stream the Camp moved past is let go ([played]). */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** How long a file on request waits for its friends' answers before it goes up all the same (u6). */
    private val askMs: Long = ASK_MS,
    /** How old a look at a saved song's file may be before [playable] looks again (c5). */
    private val lookMs: Long = LOOK_MS,
    /** The book's bytes, null only when there is none; an IOException while it cannot be read. A test fails a read there. */
    private val readBook: (Path) -> ByteArray? = ::readIfThere,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) : HuddleFeatures, CampFiles, SongFilesPort {
    private val lock = Mutex()

    @Volatile
    private var kept: FileBook? = null

    /** The book was read for the first time ([kept]). */
    private val wasRead = CompletableDeferred<Unit>()

    /** Reads the book again till it can be ([readAgain]); one that ended, however it did, makes way for the next. Set under [lock]. */
    @Volatile
    private var reader: Job? = null

    /** [start] could not read the book: [reader] ends with it. Under [lock]. */
    private var unstarted = false

    /**
     * Friends' messages that came while the book could not be read, the oldest first: the inbox is acknowledged and hands each
     * over once, so they wait here, in memory, for the first read that works ([readAgain]). At most [UNHEARD_MAX] of each
     * friend's: past those, a song's card stays in the history and nothing fetches it, and an ask is not kept. Under [lock].
     */
    private val unheard = ArrayDeque<Pair<Friend, Message>>()

    private val _incoming = MutableStateFlow<Map<String, IncomingFile>>(emptyMap())

    /** The saved songs whose file was not there when last looked at ([keepLook]). */
    private val gone = MutableStateFlow<Set<String>>(emptySet())

    /** Song files received, by id: where each file stands, a Camp's copy of a friend's file too. */
    override val incoming: StateFlow<Map<String, IncomingFile>> = _incoming.asStateFlow()

    /**
     * The same, as friends' cards say it: one whose file a Camp holds as it was ([IncomingFile.card]); one under way whose
     * Camp copy downloads for it (Get it during the Camp) with that download's stage and progress (c5). None for a song saved
     * and deleted since ([gone]; a saved card a Camp holds, but one [IncomingFile.had], had its file gone when [fetch] took
     * it): nothing of it is being added, and its friend's copy can be asked for again.
     */
    override val cards: StateFlow<Map<String, IncomingFile>> = combine(_incoming, gone) { all, gone ->
        all.filterValues { row -> row.card?.let { it.stage != FileStage.SAVED || it.had } ?: (row.stage != FileStage.SAVED || row.temporary || row.fileId !in gone) }.mapValues { (_, row) -> row.card?.let { card -> if (card.stage in UNDER_WAY && row.stage in UNDER_WAY) card.copy(stage = row.stage, got = row.got) else card } ?: row }
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private val _asks = MutableStateFlow<List<ResendAsk>>(emptyList())

    /** Friends' asks to send a song again, the oldest first. */
    override val asks: StateFlow<List<ResendAsk>> = _asks.asStateFlow()

    private val _wants = MutableStateFlow<List<Want>>(emptyList())

    /** "Get <name>'s copy" asked of friends, not answered by a song's file yet. */
    override val wants: StateFlow<List<Want>> = _wants.asStateFlow()

    /** Song files sent, as the book has them: an upload waiting for answers hears each one (u6). */
    private val sentFiles = MutableStateFlow<List<SentFile>>(emptyList())

    /**
     * The files sent and not up yet as a Camp of [state] comes to need them: the song playing, the next ones, then those it
     * does not name, as they were sent. The Camp's word names [Messages.CAMP_NEXT_MAX] songs ahead at most.
     */
    fun sendOrder(state: Message.CampState?): List<String> {
        val songs = listOfNotNull(state?.hash) + state?.next.orEmpty().map { it.hash }
        return sentFiles.value.filter { !it.done }.sortedBy { sent -> songs.indexOf(sent.hash).let { if (it < 0) songs.size else it } }.map { it.fileId }
    }

    /**
     * Songs arriving that a queue plays, by their `kjbfile://` path ([playable]): their tags, for the player. A saved song's too,
     * by its own path, where the player opens whole files alone: only till the library has it, so a reader asks the library first.
     */
    private val _arriving = MutableStateFlow<Map<String, Song>>(emptyMap())
    val arriving: StateFlow<Map<String, Song>> = _arriving.asStateFlow()

    /** Files kept as they arrive, by id. */
    private val arrivals = ConcurrentMap<String, SongArrival>()

    /** When each upload last went on, by file id: made, or a part of it gone up ([uploading]). */
    private val uploadedAt = ConcurrentMap<String, Long>()

    /** A full disk's Camp songs, by id, with their file: in memory only. */
    private val streams = ConcurrentMap<String, Pair<SongFile, SongArrival>>()

    /** Held to add a stream or take one out of [streams]. */
    private val streamLock = SynchronizedObject()

    private val _streaming = MutableStateFlow<Map<String, String>>(emptyMap())

    /**
     * A full disk's Camp songs ([streams]): their audio's hash by file id, from their fetch till the Camp moves past them.
     * They only play, never saved, so the player says so instead of a download to wait for (fx12).
     */
    override val streaming: StateFlow<Map<String, String>> = _streaming.asStateFlow()

    override val playsArriving: Boolean get() = phone.playsArriving

    /** A Camp song file lands as kept or temporary as the book says at that moment, and a Save changes it, one at a time (fx14). */
    private val landing = Mutex()

    /** A Camp's temporary copies (fx14): the app's own folder beside [dir], never the library's or the kjb folder. */
    private val temporaryDir = checkNotNull(dir.parent) / "camp"

    /** Listen first copies ([IncomingFile.listen]): the app's own folder beside [dir], which a Camp's end never empties. */
    private val listenDir = checkNotNull(dir.parent) / "listen"

    override val queued: StateFlow<Set<String>?> = flow { emitAll(phone.queues().map(::inQueues)) }.stateIn(scope, SharingStarted.WhileSubscribed(), null)

    /** By file id, the last look at a saved row's copies ([stat]). */
    private val looked = ConcurrentMap<String, Look>()

    /** Held for each look, from its clock read through its keep ([keepLook]). */
    private val lookLock = SynchronizedObject()
    private val looking = ConcurrentMap<String, Unit>()

    /** The file ids a look was asked for and not begun yet ([look]). */
    private val lookAsked = ConcurrentMap<String, Unit>()

    /** The live Camp's number: each Camp end ([ended]) moves it on (council r8f). */
    private val camps = AtomicLong(0)

    /**
     * By file id, the number of the last Camp whose fetch or play used its row's part ([fetch], [playable]), or that this
     * phone sent it for ([send]), only ever raised:
     * a Camp end takes back only what no later Camp holds, and a later Camp is not handed what an end still to come takes.
     */
    private val campOf = ConcurrentMap<String, Long>()

    /** The last Camp end's book change ([ended]): a Camp's fetch after it waits for it. */
    @Volatile
    private var ending: Job? = null

    /** One fetch per file at a time, and one of Get it and No thanks ([download], [decline], c5). */
    private val pulling = ConcurrentMap<String, Mutex>()

    /** The files a Camp's [fetch] waits for: a job's run of one goes on without its [FileTurn], so it holds up no Camp. */
    private val wanted = MutableStateFlow<List<String>>(emptyList())

    /** One send per song's audio at a time (u6): a second waits, then finds the first's file in the book and is granted it. */
    private val sending = ConcurrentMap<String, Mutex>()

    /** One answer per friend's ask at a time (u6): Send again tapped twice, or the notification's Send with it, sends once. */
    private val answering = ConcurrentMap<ResendAsk, Mutex>()

    /** Camp songs' tags by file id, from their cards: a Camp's fetch names its file only. */
    private val campSongs = ConcurrentMap<String, CardSong>()

    /** Camp songs' synced lyrics by file id, from beside their cards (4.3), as [campSongs]. */
    private val campLyrics = ConcurrentMap<String, CardLyrics>()

    /** The PUT links `files/create` gave, for the first upload run in this process. */
    private val links = ConcurrentMap<String, List<String>>()

    /**
     * The songs the book has as saved, a friend's card a Camp holds too ([IncomingFile.card]); null while it cannot be read.
     * Asked before [start], for what a save cut short left.
     */
    suspend fun saved(): List<IncomingFile>? = book()?.incoming?.flatMap { listOfNotNull(it, it.card) }?.filter { it.stage == FileStage.SAVED }

    /**
     * Reads the book, ends what expired, deletes parts left over, and starts again the uploads and downloads under way:
     * once, as KJB starts (HuddleGraph).
     */
    suspend fun start() {
        val now = clock()
        // All here, its save not gone yet or asked about first (c5): never expired nor deleted, as it needs nothing of the
        // server but its ack; unless its entry goes now, a month on (council).
        val how = phone.receivedSongs()
        // A book not read stops here, its parts and rows as they are, and [readAgain] starts once it can be (fx17); one not
        // written, till the next start.
        val read = lock.withLock { loaded().also { unstarted = it == null } } ?: return
        // First of all, as each step below may wait for a song's save, or end the start: one put in a list is marked at once.
        scope.launch {
            // At every change of the lists, not only of the cards in them: one moved and put in again before the next look seems never gone.
            combine(phone.playlists().map { lists -> lists?.let(::listed).orEmpty().filterTo(HashSet()) { it.startsWith("$SCHEME://") } }, incoming) { listed, rows ->
                rows.values.filter { it.stage == FileStage.SAVED && !it.temporary && "$SCHEME://${it.fileId}" in listed }
            }.collect(::keepListed)
        }
        // Days run out are seen once an answer says the server's clock, not only as KJB next comes to the front.
        scope.launch {
            friends.time.known()
            sweep()
        }
        val here = withContext(Dispatchers.IO) { afterCamp(read.incoming, how).filter { now - it.at < KEEP_MS && (it.stage in UNDER_WAY || it.stage == FileStage.OTHER_COPY) && !it.temporary && arrival(it).complete }.mapTo(HashSet()) { it.fileId } }
        val book = change { book ->
            book.copy(
                sent = book.sent.filter { now - it.expiresAt < KEEP_MS }.map { if (it.expiresAt <= now) it.copy(owner = null, key = null, tokens = emptyMap(), waiting = emptyList(), sealed = emptyMap()) else it },
                // A Camp's temporary copies are over with the run they came in (fx14, a crash too), and the friends' cards it held back.
                // A Listen first copy here ends by its own days alone ([sweep]), a kept song's row below; a row whose file is
                // still to go stays till it went, as [clear] may give it back.
                incoming = afterCamp(book.incoming, how).filter { now - it.at < KEEP_MS || it.stage == FileStage.SAVED || nameOf(it) in book.leaving }.map { if ((it.stage in UNDER_WAY || it.stage == FileStage.HELD || it.stage == FileStage.OTHER_COPY) && it.file.expiresAt <= now && it.fileId !in here) it.copy(stage = FileStage.EXPIRED) else it },
                wants = book.wants.filter { now - it.at < KEEP_MS },
                asks = book.asks.filter { now - it.at < KEEP_MS },
                // The Camp's own token given back by [resume] below, never the one its card still needs (c5), as [ended] does.
                owed = book.owed.owing(campTokens(book.incoming)),
            )
        } ?: return
        // What is on disk, said now its parts are read (council): the book, read before them, said 0.
        lock.withLock { kept?.let(::show) }
        // Under the landing and the book's lock, from the book as it is then: a card or a Camp fetch that came since the
        // change above never loses its part or its copy (c5).
        landing.withLock {
            lock.withLock {
                val current = (loaded() ?: book).incoming
                val live = current.filter { it.stage in UNDER_WAY }.mapTo(HashSet()) { it.fileId } + here
                val camp = current.filter { it.temporary }.mapTo(HashSet()) { it.fileId }
                withContext(Dispatchers.IO) {
                    // A friend's card a Camp held never plays from the Camp's part (c5).
                    arrivals.keys.filter { it !in live }.forEach { arrivals.remove(it)?.delete() }
                    fileSystem.listOrNull(dir).orEmpty().filter { it.name.substringBefore('.') !in live }.forEach(::delete)
                    fileSystem.listOrNull(temporaryDir).orEmpty().filter { it.name.substringBefore('.') !in camp }.forEach(::delete)
                }
            }
        }
        // A kept song's row a month on goes once no queue has the song by its card's address ([queuedAs]), in a change after the
        // start's own, as the queues may be read late; none while they can't be, and not one changed since.
        val old = book.incoming.filter { it.stage == FileStage.SAVED && !it.listen && now - it.at >= KEEP_MS }
        if (old.isNotEmpty()) scope.launch {
            val named = inQueues(phone.queues().first()) ?: return@launch
            change { book -> book.copy(incoming = book.incoming.filter { it !in old || "$SCHEME://${it.fileId}" in named }) }
        }
        resume()
    }

    /**
     * The friends' song files still under way queued again now (a Camp's are the Camp's), a kept one's token left in its slot
     * (a Camp's too), and this phone's uploads, a Camp's first: at [start], and each time KJB comes to the front (fx8), so a save or an
     * upload that waited for All files access goes on at once, not at the job's backoff.
     */
    suspend fun resume() {
        val wifiOnly = phone.wifiOnly()
        // A book that cannot be read now: again once it can be ([readAgain]).
        val book = book() ?: return
        // Off the main thread, which calls this as KJB comes to the front: WorkManager's look-up waits for its database (fx17).
        // One all here already is only saved, on any network (council).
        withContext(Dispatchers.IO) {
            book.incoming.filter { it.stage in UNDER_WAY && it.file.campId == null }.forEach { phone.receiveLater(it.fileId, wifiOnly && !arrival(it).complete) }
            // A token left on a kept row (its ack had no answer, or KJB stopped before it went): its job acks it, on any network.
            book.incoming.filter { it.stage == FileStage.SAVED && !it.temporary && it.file.token != null && it.file.expiresAt > clock() }.forEach { phone.receiveLater(it.fileId, false) }
            book.sent.filter { it.owner != null && !it.done }.forEach {
                phone.sendLater(it.fileId)
                if (it.forCamp) phone.sendFirst(it.fileId)
            }
        }
        giveBack(book()?.owed.orEmpty())
        sweep()
        keepAsked()
    }

    /**
     * Friends' songs a list has by their card's address ([rows]): being put there counts as Keep, for good, also when taken out
     * again. All are marked first ([IncomingFile.yes]), then copied; one in the library is in its lists by its address there.
     */
    private suspend fun keepListed(rows: List<IncomingFile>) {
        val kept = rows.filter { !it.listen }.mapNotNull { row -> row.saved?.let { "$SCHEME://${row.fileId}" to it } }.toMap()
        if (kept.isNotEmpty()) phone.updatePlaylists { it.moved(kept) }
        val asked = rows.filter { it.listen && !it.yes }.mapTo(HashSet()) { it.fileId }
        if (asked.isEmpty()) return
        change { it.toKeep(asked) } ?: return
        // Beside this: a song put in a list meanwhile is marked at once too.
        scope.launch { keepAsked() }
    }

    /** The Listen first copies of [fileIds] still here marked to be kept ([IncomingFile.yes]): from then on none goes with its days. */
    private fun FileBook.toKeep(fileIds: Set<String>): FileBook =
        copy(incoming = incoming.map { if (it.fileId in fileIds && it.listen && it.stage == FileStage.SAVED && it.saved?.let(phone::isFile) == true) it.copy(yes = true) else it })

    /** The Listen first copies to be kept saved into the library, one after another; one that can't be now stays to be kept, for the next time. */
    private suspend fun keepAsked() = book()?.incoming.orEmpty().filter { it.listen && it.stage == FileStage.SAVED && it.yes }.forEach { if (phone.canSave()) keep(it.fileId, other = true, asked = true) }

    /**
     * Listen first copies not kept go [LISTEN_MS] after they landed, their rows saying so. By the server's clock alone
     * ([ServerTime]): till an answer says it none goes, and one not counted yet is from then on. None goes that is to be kept
     * ([IncomingFile.yes]) or that the person still has somewhere ([held]); one put there meanwhile, [clear] gives back.
     */
    private suspend fun sweep() {
        val now = if (book()?.incoming.orEmpty().any { it.listen && it.stage == FileStage.SAVED }) friends.time.now() else null
        // One landing for both: another song's, or its Keep, may take long, and none comes between a row that says it went and its file.
        landing.withLock {
            val due = if (now == null) emptyList() else book()?.incoming.orEmpty().filter { it.listen && it.stage == FileStage.SAVED && !it.yes && it.landed != 0L && now - it.landed >= LISTEN_MS }
            val held = if (due.isEmpty()) null else held()
            val ended = if (held == null) emptyList() else due.filter { "$SCHEME://${it.fileId}" !in held }
            // Nor does the end of who asked, KJB's screen closed. The queues and lists were read above then, so no first read is waited for.
            withContext(if (ended.isEmpty()) EmptyCoroutineContext else NonCancellable) {
                // The empty name a stopped Keep took goes first: after this no row names it.
                ended.forEach { row -> row.keeping?.let { phone.letGo(it) } }
                val over = ended.mapTo(HashSet()) { it.fileId }
                if (now != null) change { book ->
                    book.copy(
                        incoming = book.incoming.map {
                            when {
                                // Marked to be kept meanwhile: it stays, its file too ([clear]).
                                it.fileId in over && !it.yes -> it.copy(stage = FileStage.EXPIRED, saved = null, keeping = null)
                                it.listen && it.stage == FileStage.SAVED && it.landed == 0L -> it.copy(landed = now)
                                else -> it
                            }
                        },
                        leaving = (book.leaving + ended.map(::nameOf)).distinct(),
                    )
                }?.let { if (over.isNotEmpty()) log("song files: ${over.size} not kept are past their days") }
                clear()
            }
        }
    }

    /** The paths of the songs in the queue playing, the queues kept, the playlists and Favourites; null while one of them cannot be read. */
    private suspend fun held(): Set<String>? {
        val queues = inQueues(phone.queues().first()) ?: return null
        val lists = phone.playlists().first() ?: return null
        return queues + listed(lists)
    }

    private fun listed(lists: PlaylistsState): List<String> = (lists.favouriteSongs + lists.playlists.flatMap { it.songs }).map { it.path }

    /** The paths of the songs in the queue playing and the queues kept; Recent holds none. */
    private fun inQueues(book: QueueBook?): Set<String>? = book?.let { queues -> (listOfNotNull(queues.current) + queues.saved.mapNotNull(queues::queue)).flatMapTo(HashSet()) { queue -> queue.items.map { it.song.path } } }

    /**
     * What a queue has a friend's song by after a library read ([app.lyrify.player.PlayerCore.followLibrary]), from its card's
     * address: that address while its row is here or the book is not read yet, its path once saved into the library; null for a
     * Camp's temporary copy or a song no row names. It never waits for the book: [held] waits for the queues.
     */
    fun queuedAs(card: SongRef): SongRef? {
        val row = (kept ?: return card).incoming.firstOrNull { it.fileId == card.path.substringAfter("://") && !it.temporary } ?: return null
        return row.saved?.takeIf { row.stage == FileStage.SAVED && !row.listen }?.let(::SongRef) ?: card
    }

    /**
     * The listen folder's files that are to go ([FileBook.leaving]) deleted, their lyrics too, then off the book: one KJB stopped
     * before is at the next [resume]. One that a queue or a list has stays: a kept song's till none has it by its card, as the
     * player may open it again; a copy put there as its days ran out is here again, one in a list to be kept. Holding [landing].
     */
    private suspend fun clear() {
        val book = book()?.takeIf { it.leaving.isNotEmpty() } ?: return
        val queued = inQueues(phone.queues().first()) ?: return
        // In a list now or as the files go: either counts as Keep.
        val inLists = listed(phone.playlists().first() ?: return).toHashSet()
        // Come again since, or coming: that row's own.
        val here = book.incoming.flatMap { listOfNotNull(it, it.card) }.filter { it.listen && (it.stage == FileStage.SAVED || it.stage in UNDER_WAY) }.mapTo(HashSet(), ::nameOf)
        val done = book.leaving.filter { it !in here }
        if (done.isEmpty()) return
        fun free(name: String) = "$SCHEME://${name.substringBefore('.')}".let { it !in queued && it !in inLists }
        val (gone, back) = withContext(Dispatchers.IO) {
            var went = emptyList<String>()
            // While the lists stand still: a song put in one till now is seen there, and none is put in one as its file goes.
            if (done.any(::free)) phone.updatePlaylists { lists ->
                inLists += listed(lists)
                went = done.filter(::free)
                went.forEach { name -> listOfNotNull((listenDir / name).toString(), LrcFormat.sidecarPath((listenDir / name).toString())).forEach { delete(it.toPath()) } }
                lists
            }
            // Asked of the deleted ones alone: a look that fails takes no other off the book.
            val gone = went.filterNotTo(HashSet()) { phone.isFile((listenDir / it).toString()) }
            gone to book.incoming.filter { row -> row.listen && row.stage == FileStage.EXPIRED && nameOf(row) in done && !free(nameOf(row)) && phone.isFile((listenDir / nameOf(row)).toString()) }.mapTo(HashSet(), ::nameOf)
        }
        change { now ->
            now.copy(
                incoming = now.incoming.map {
                    when {
                        !it.listen || it.stage != FileStage.EXPIRED -> it
                        nameOf(it) in back -> it.copy(stage = FileStage.SAVED, saved = (listenDir / nameOf(it)).toString(), yes = "$SCHEME://${it.fileId}" in inLists)
                        nameOf(it) in gone -> it.copy(lyrics = null)
                        else -> it
                    }
                },
                leaving = now.leaving - gone - back,
            )
        }
        if (back.isNotEmpty()) scope.launch { keepAsked() }
    }

    /** [entry]'s file by its own id, in each of the app's folders. */
    private fun nameOf(entry: IncomingFile): String = "${entry.fileId}.${entry.file.ext}"

    /**
     * Sends [song]'s file to [friendIds] with [note] (for the Camp [campId], or none): the friends below level 2 get the
     * song's card alone at once; the others theirs once the upload is done, or at once for a Camp; a friend on 4.4 at once,
     * its file on request (u6). A song of a format no KJB takes ([CutFormats]) goes as its card alone, and not at all to a
     * friend's ask or a Camp. [again]: as [cardAgain].
     */
    suspend fun send(song: Song, friendIds: List<String>, note: String? = null, campId: String? = null, again: Boolean = false): SendAnswer {
        if (song.sizeBytes > Messages.FILE_MAX_BYTES) return SendAnswer.TOO_BIG
        // A friend's Get <name>'s copy of it waiting on the Huddle page: this answers it, as its Send would, naming the song
        // as their ask does and to a KJB that asked for a file (Grok review, Opus).
        // A friend's newest of those: their card names one song, and their other asks wait (Grok review).
        // A book that cannot be read may hold one: nothing goes.
        val asks = if (campId == null) (book() ?: return SendAnswer.NO_ANSWER).asks.filter { it.fileId == null && it.friendId in friendIds && copyOf(it.song, listOf(song)) != null }.associateBy { it.friendId }.values else emptyList()
        val askers = asks.associate { it.friendId to it.song }
        val answer = send(song.path, Messages.song(song), friends.friends().filter { it.id in friendIds }.map { if (it.id in askers) asker(it) else it }, note, campId, onRequest = campId == null, askers = askers, again = again)
        if (answer == SendAnswer.SENT && asks.isNotEmpty()) change { book -> book.copy(asks = book.asks - asks.toSet()) }
        return answer
    }

    override suspend fun send(song: Song, friendIds: List<String>, note: String?): SendAnswer = send(song, friendIds, note, campId = null)

    /** A Camp's send ([Camp]'s files): [song] of the library to [friendIds]; false when it did not go. */
    override suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean =
        phone.song(song)?.let { send(it, friendIds, campId = campId) } == SendAnswer.SENT

    override suspend fun cardAgain(song: SongRef, friendId: String, campId: String): Boolean =
        phone.song(song)?.let { send(it, listOf(friendId), campId = campId, again = true) } == SendAnswer.SENT

    /** A Camp's member waits on it as the host's side does on a kept Camp song's: till [STALL_END_MS] with none of it going up. */
    override fun uploading(hash: String): Boolean =
        sentFiles.value.any { sent -> sent.hash == hash && sent.owner != null && !sent.done && uploadedAt[sent.fileId]?.let { clock() - it < STALL_END_MS } == true }

    private suspend fun send(path: String, song: CardSong, all: List<Friend>, note: String?, campId: String?, onRequest: Boolean = false, askers: Map<String, CardSong> = emptyMap(), again: Boolean = false): SendAnswer {
        // Its card alone is no answer to a friend's ask for its copy, nor of use to a Camp: neither gets one.
        if (!CutFormats.reads(path) && (campId != null || askers.isNotEmpty())) return SendAnswer.NOT_READ
        // The Camp this send is for, as [fetch]'s.
        val camp = camps.load()
        val card = Card(CardKind.SONG, listOf(song), note = clip(note, Messages.NOTE_MAX))
        // An older KJB reads no file, nor any KJB one of a format it cannot play (its card drops it, c5): the song's card alone.
        all.filter { it.level < Messages.FILE_LEVEL || !CutFormats.reads(path) }.forEach { friends.send(it.id, askers[it.id]?.let { asked -> card.copy(songs = listOf(asked)) } ?: card) }
        val takers = all.filter { it.level >= Messages.FILE_LEVEL && CutFormats.reads(path) }
        if (takers.isEmpty()) return SendAnswer.SENT
        val stored = withContext(Dispatchers.IO) { phone.stored(path) } ?: return SendAnswer.NOT_READ
        val size = stored.size
        if (size > Messages.FILE_MAX_BYTES) return SendAnswer.TOO_BIG
        val ext = path.substringAfterLast('.', "").lowercase().takeIf { EXT.matches(it) }
        if (size <= 0 || ext == null) return SendAnswer.NOT_READ
        val hash = phone.hash(path, size) ?: return SendAnswer.NOT_READ
        // Its synced lyrics go with it to a KJB that reads them (4.3); a 4.2 one gets the song's file as before.
        val lyrics = if (takers.any { it.level >= Messages.LYRICS_LEVEL }) phone.lyricsOf(path, song.durationMs) else null
        val cards = takers.map { WaitingCard(it.id, card.note, campId, askers[it.id] ?: song, if (it.level >= Messages.LYRICS_LEVEL) lyrics else null) }
        return sending.getOrPutAtomic(hash) { Mutex() }.withLock {
            val there = (book() ?: return SendAnswer.NO_ANSWER).sent.filter { it.hash == hash && it.owner != null && it.expiresAt - clock() > REUSE_MS }
            // Asked for again by one friend who holds its token: the same card, the server not asked, so none of its answers
            // makes a second file.
            if (again) there.lastOrNull { cards.single().friendId in it.tokens }?.let { sent ->
                return if (friends.send(cards.single().friendId, cardOf(sent, cards.single()), cards.single().lyrics)) SendAnswer.SENT else SendAnswer.NO_ANSWER
            }
            // Sent before and still there for a while: granted to these friends too, the newest first (one that ended keeps a
            // card for its upload, Grok review).
            val left = there.lastOrNull()?.let { grant(it, takers, cards, askers, camp) } ?: takers
            if (left.isEmpty()) return SendAnswer.SENT
            val owner = newId()
            val key = ByteArray(KEY_BYTES).also(random::nextBytes)
            val tokens = left.associate { it.id to newId() }
            // From the server's file made to its upload queued, never cut short (b2 council r5, K1; r6, N3): a file with no book row,
            // or one with nothing uploading it, stalls the next friend's song. The client's timeouts bound each idle gap, not DNS.
            withContext(NonCancellable) {
                when (val made = server.createFile(owner, size, left.map { FileRecipient(it.outBox, tokens.getValue(it.id)) })) {
                    FileMade.NoAnswer -> SendAnswer.NO_ANSWER
                    is FileMade.Refused -> {
                        log("song file: not sent (${made.error ?: "refused"})")
                        SendAnswer.REFUSED
                    }
                    is FileMade.Made -> {
                        val mine = cards.filter { it.friendId in tokens }
                        // Friends on 4.4 asked first (u6): their cards wait with the upload too, till they went.
                        val asked = if (onRequest) left.filter { it.level >= Messages.CAMP_LEVEL }.map { it.id } else emptyList()
                        val sent = SentFile(
                            made.file, owner, HuddleCrypto.encode(key), hash, path, ext, size, stored.modifiedAt, made.parts, made.expiresAt, song, tokens,
                            waiting = mine.filter { it.campId == null }, asked = asked, askedUntil = if (asked.isEmpty()) 0 else clock() + askMs,
                        )
                        if (campId != null) campOf.mergeAtomic(made.file, camp) { a, b -> maxOf(a, b) }
                        // Not in the book, nothing would upload it: it goes from the server too, and the send did not go (fx17).
                        if (change { it.copy(sent = it.sent + sent.copy(forCamp = campId != null && camps.load() == camp)) } == null) {
                            server.deleteFile(owner, made.file)
                            return@withContext SendAnswer.NO_ANSWER
                        }
                        links[made.file] = made.urls
                        uploadedAt[made.file] = clock()
                        // A Camp's card goes now: the member streams while the host uploads; an asked friend's too (u6). One that could
                        // not go waits with the upload (c5), and its friend is not waited for.
                        val now = mine.filter { it.campId != null || it.friendId in asked }
                        val unsent = now.filter { !friends.send(it.friendId, cardOf(sent, it), it.lyrics) }
                        val went = now.filter { it.campId == null && it !in unsent }
                        // Cards that went but stay with the upload (the book not written) go again after it: never none.
                        val kept = (unsent.isEmpty() && went.isEmpty()) || change { book ->
                            book.copy(sent = book.sent.map { if (it.fileId == made.file) it.copy(waiting = it.waiting - went.toSet() + unsent.filter { card -> card.campId != null }, asked = it.asked - unsent.map { card -> card.friendId }.toSet()) else it })
                        } != null || unsent.isEmpty()
                        withContext(Dispatchers.IO) { phone.sendLater(made.file) }
                        if (campId != null) phone.sendFirst(made.file)
                        // Neither gone nor kept for the upload (Grok review): no send, so the Camp sends it again.
                        if (kept) SendAnswer.SENT else SendAnswer.NO_ANSWER
                    }
                }
            }
        }
    }

    /**
     * [sent] granted to [takers] (their [cards] go once it is uploaded, or now), the ones of [askers] on their ask: the
     * friends it could not take.
     */
    private suspend fun grant(sent: SentFile, takers: List<Friend>, cards: List<WaitingCard>, askers: Map<String, CardSong>, camp: Long): List<Friend> {
        val left = ArrayList<Friend>()
        // The cards that go now, once every grant is in: a file that ends meanwhile gives them a new one instead (Grok review).
        val now = ArrayList<Triple<Friend, WaitingCard, SentFile>>()
        // The cards this grant put with the upload, one each: taken out again if the file ends meanwhile.
        val added = ArrayList<WaitingCard>()
        for (friend in takers) {
            // Their own token: a phone sets the same file again aside, and a new one takes another of its 9 places (c5). Asked for
            // by a phone on 4.4 once their card went, its token maybe acknowledged, a new one (council): that phone takes it and
            // gives back the old one. A Camp's send too: a member who left and joined again gave theirs back with the first copy, and
            // the file would end with the others' acks while it comes to them.
            val card = cards.first { it.friendId == friend.id }
            val anew = card.campId != null || (friend.id in askers && friend.level >= Messages.CAMP_LEVEL)
            val token = sent.tokens[friend.id]?.takeIf { !anew || sent.waiting.any { waiting -> waiting.friendId == friend.id } } ?: newId()
            when (server.grantFile(sent.owner ?: return takers, sent.fileId, FileRecipient(friend.outBox, token))) {
                FileGrant.GRANTED -> {
                    // A Camp's card goes now, as [send]'s: the member streams while the host uploads (council); a friend still asked's
                    // too, as their first (council).
                    if (card.campId != null) campOf.mergeAtomic(sent.fileId, camp) { a, b -> maxOf(a, b) }
                    val kept = change { book -> book.copy(sent = book.sent.map { if (it.fileId == sent.fileId) it.copy(tokens = it.tokens + (friend.id to token), forCamp = it.forCamp || card.campId != null && camps.load() == camp, waiting = if (it.done || card.campId != null || friend.id in it.asked) it.waiting else it.waiting + card) else it }) }
                    // Not kept in the book: a new file for them, as for a friend the server could not grant (fx17).
                    if (kept == null) left += friend else kept.sent.first { it.fileId == sent.fileId }.let { if (it.done || card.campId != null || friend.id in it.asked) now += Triple(friend, card, it) else added += card }
                }
                // Ended on the server: a new file for all of them, the ones granted a moment ago too.
                FileGrant.GONE -> {
                    // The cards still waiting go first, their notes too, as [upload]'s (council); this send's not, its new file's go (Opus).
                    change { book -> book.copy(sent = book.sent.map { if (it.fileId == sent.fileId) it.copy(waiting = added.fold(it.waiting) { waiting, card -> waiting - card }) else it }) }
                    if (cards(sent.fileId) != FileStep.RETRY) drop(sent.fileId)
                    return takers
                }
                FileGrant.FULL, FileGrant.NO_ANSWER -> left += friend
            }
        }
        if (now.any { (_, card, file) -> card.campId != null && !file.done }) phone.sendFirst(sent.fileId)
        for ((friend, card, file) in now) {
            // One that could not go: a Camp's waits with the upload (c5), its friend no longer waited for, as [send]'s (Grok
            // review); once it is uploaded, or not kept for it either, a new file for them (Grok review).
            if (!friends.send(friend.id, cardOf(file, card), card.lyrics)) {
                if (file.done) left.add(friend) else change { book -> book.copy(sent = book.sent.map { if (it.fileId == sent.fileId) it.copy(waiting = it.waiting + card, asked = it.asked - friend.id) else it }) } ?: left.add(friend)
            }
        }
        return left
    }

    private fun cardOf(sent: SentFile, card: WaitingCard): Card = Card(
        CardKind.SONG,
        listOf(card.song ?: sent.song),
        note = card.note,
        file = SongFile(sent.hash, sent.ext, sent.fileId, host, sent.size, sent.parts, sent.expiresAt, sent.key, sent.tokens[card.friendId], card.campId, onRequest = card.friendId in sent.asked),
    )

    /**
     * The upload of [fileId] (its background job): the parts the bucket lacks, 3 at once, then `files/done`, then the cards
     * waiting. Retry when the network or the server did not answer; failed when the song changed or the server let it go. [turn]
     * is given back while it waits for its friends' answers.
     */
    suspend fun upload(fileId: String, turn: FileTurn?, progress: suspend (done: Int, parts: Int) -> Unit = { _, _ -> }): FileStep {
        // A book that cannot be read now: tried again, never failed for good (Grok review).
        val sent = (book() ?: return FileStep.RETRY).sent.firstOrNull { it.fileId == fileId && it.owner != null } ?: return FileStep.FAILED
        val owner = sent.owner ?: return FileStep.FAILED
        val key = sent.key?.let(HuddleCrypto::decode) ?: return FileStep.FAILED
        if (sent.done) return cards(fileId)
        // Its cards went on request (u6): it goes up once a friend needs it, or after a while (never longer, a clock set back
        // aside); when none does, never.
        val unanswered = { all: List<SentFile> -> all.any { it.fileId == fileId && it.tokens.isNotEmpty() && it.tokens.keys.all(it.asked::contains) } }
        val left = minOf(askMs, sent.askedUntil - clock())
        if (left > 0 && unanswered(sentFiles.value)) turn?.leave()
        val answered = withTimeoutOrNull(left) { sentFiles.first { !unanswered(it) } } != null || sent.asked.isEmpty()
        turn?.take()
        // Under the send lock: a send of this song now is granted the file only while it stays.
        sending.getOrPutAtomic(sent.hash) { Mutex() }.withLock {
            if (book()?.sent?.firstOrNull { it.fileId == fileId }?.tokens?.isEmpty() == true) {
                if (!server.deleteFile(owner, fileId)) return FileStep.RETRY
                // A card that could not go before still goes, its note too (Grok review).
                if (cards(fileId) == FileStep.RETRY) return FileStep.RETRY
                drop(fileId)
                return FileStep.DONE
            }
        }
        // A wait run out may have lost a have it whose ack ended the file (council): files/done first, which says so.
        var urls: Map<Int, String> = links.remove(fileId)?.takeIf { answered }?.withIndex()?.associate { it.index to it.value }.orEmpty()
        repeat(DONE_ROUNDS) {
            if (urls.isEmpty()) {
                when (val done = server.doneFile(owner, fileId)) {
                    FileDone.Complete -> {
                        // Not kept: no card goes, the next run asks again (Grok review).
                        change { book -> book.copy(sent = book.sent.map { if (it.fileId == fileId) it.copy(done = true, sealed = emptyMap()) else it }) } ?: return FileStep.RETRY
                        return cards(fileId)
                    }
                    is FileDone.Missing -> urls = done.parts.zip(done.urls).toMap()
                    FileDone.Gone -> {
                        log("song file: upload ended by the server")
                        // Under the send lock, as a send's Gone: its waiting cards handed on once (Grok review).
                        return sending.getOrPutAtomic(sent.hash) { Mutex() }.withLock {
                            if (cards(fileId) == FileStep.RETRY) FileStep.RETRY else FileStep.FAILED.also { drop(fileId) }
                        }
                    }
                    FileDone.NoAnswer -> return FileStep.RETRY
                }
            }
            val parallel = Semaphore(PARALLEL_PARTS)
            val uploaded = AtomicInt(sent.parts - urls.size)
            // Without All files access the song reads 0 bytes, as one changed: tried again till it is back, as a save waits.
            // Asked after the stat, so access taken back before it is seen.
            val song = withContext(Dispatchers.IO) { phone.stored(sent.path)?.takeIf { phone.canSave() } } ?: return FileStep.RETRY
            val answers = if (song.size != sent.size || song.modifiedAt != sent.modifiedAt) {
                listOf(CHANGED)
            } else {
                coroutineScope {
                    urls.map { (part, url) ->
                        async {
                            parallel.withPermit {
                                // A song shrunk mid-run: the next run's size check fails it. A read that throws at the same size
                                // and time is tried at the job's backoff till files/done answers Gone; access taken back waits on
                                // canSave above.
                                val (digest, body) = try {
                                    song.read { bytes -> sealPart(bytes, key, sent.size, part) }
                                } catch (e: IOException) {
                                    log("song file: a part could not be read (${e::class.simpleName})")
                                    return@withPermit null
                                }
                                // The part's bytes as first sealed, kept before it goes (fx17): only those ever go under its nonces.
                                val first = change { book -> book.copy(sent = book.sent.map { if (it.fileId == fileId && part !in it.sealed) it.copy(sealed = it.sealed + (part to digest)) else it }) }?.sent?.firstOrNull { it.fileId == fileId }?.sealed?.get(part)
                                when (first) {
                                    // Not kept: not sent this run.
                                    null -> null
                                    digest -> (if (turn == null) putPart(url, body) else turn.part { putPart(url, body) }).also {
                                        if (it == OK) {
                                            uploadedAt[fileId] = clock()
                                            progress(uploaded.incrementAndFetch(), sent.parts)
                                        }
                                    }
                                    else -> CHANGED
                                }
                            }
                        }
                    }.awaitAll()
                }
            }
            // The song changed since (its size or time, or a part's bytes since first sealed): its records would be sealed anew
            // under the same nonces, which GCM must never do. It goes.
            if (CHANGED in answers) {
                log("song file: the song changed during its upload, not sent")
                // Kept till the server let it go (council): a later run deletes it again.
                if (!server.deleteFile(owner, fileId)) return FileStep.RETRY
                drop(fileId)
                return FileStep.FAILED
            }
            // Every part in: done says so. A link refused (expired): new ones from done.
            if (answers.any { it == null }) return FileStep.RETRY
            urls = emptyMap()
        }
        return FileStep.RETRY
    }

    /** One part's PUT, tried again after each of [retryMs]: its status, null without one. */
    private suspend fun putPart(url: String, body: ByteArray): Int? {
        for (wait in listOf(0L) + retryMs) {
            if (wait > 0) delay(wait)
            val status = bucket.put(url, body) ?: continue
            if (status == OK) return status
            log("song file: a part's upload answered $status")
            // A link expired or refused: done hands out new ones.
            if (status in CLIENT_ERRORS) return status
        }
        return null
    }

    /** The cards waiting for [fileId]'s upload, sent; done once each went (or its friend is gone), else tried again. */
    private suspend fun cards(fileId: String): FileStep {
        val sent = (book() ?: return FileStep.RETRY).sent.firstOrNull { it.fileId == fileId } ?: return FileStep.FAILED
        var left = false
        for (card in sent.waiting) {
            // Not sent to a friend still here, their outbox not written (c5): it waits for the next run.
            if (!friends.send(card.friendId, cardOf(sent, card), card.lyrics) && friends.friends().any { it.id == card.friendId }) {
                left = true
                continue
            }
            change { book -> book.copy(sent = book.sent.map { if (it.fileId == fileId) it.copy(waiting = it.waiting - card) else it }) }
        }
        return if (left) FileStep.RETRY else FileStep.DONE
    }

    /** A file sent forgotten: its owner and key dropped, so it is never granted again. */
    private suspend fun drop(fileId: String) {
        change { book -> book.copy(sent = book.sent.map { if (it.fileId == fileId) it.copy(owner = null, key = null, tokens = emptyMap(), waiting = emptyList(), sealed = emptyMap()) else it }) }
    }

    override suspend fun received(friend: Friend, message: Message) {
        val campId = when (message) {
            is Message.Share -> (message.card.file ?: return).campId
            is Message.CampSignal -> message.campId
            else -> return
        }
        // A Camp's need no book here: a song's fetch waits for it ([fetch]).
        val waits = campId == null && lock.withLock {
            if (loaded() != null && unheard.isEmpty()) return@withLock false
            if (unheard.count { it.first.id == friend.id } < UNHEARD_MAX) unheard += friend to message else log("song files: too many messages of a friend's waiting, one left out")
            readAgain()
            true
        }
        if (!waits) take(friend, message)
    }

    /** [message] taken in, the book read ([received]). */
    private suspend fun take(friend: Friend, message: Message) {
        when (message) {
            is Message.Share -> {
                val file = message.card.file ?: return
                // A Camp's file is the Camp's to fetch ([fetch]): its tags kept for the name it is saved under, its lyrics to land with it.
                if (file.campId != null) {
                    campSongs[file.fileId] = message.card.songs.single()
                    message.lyrics?.let { campLyrics[file.fileId] = it }
                }
                // One without its key or token is a backup's, not to be had.
                val token = file.token
                if (file.campId != null || file.key == null || token == null) return
                val how = phone.receivedSongs()
                val stage = when {
                    file.host !in hosts -> {
                        log("song file: a card names a server KJB does not know, not fetched")
                        FileStage.FAILED
                    }
                    file.expiresAt <= clock() -> FileStage.EXPIRED
                    else -> FileStage.WAITING
                }
                val song = message.card.songs.single()
                // The same audio on this phone already, or another version of the song (u6), looked for before anything is fetched.
                val copy = if (stage == FileStage.WAITING) alreadyHere(song, file) else null
                var added = false
                var next = stage
                var held: IncomingFile? = null
                var parked = false
                // The token the Camp's copy of a parked card downloads with: never given back here (c5 r11).
                var busy: String? = null
                var unused: OwedAck? = null
                change { book ->
                    // A friend's card a Camp holds ([IncomingFile.card], c5): the card is what this file comes to, the Camp's copy its download.
                    val row = book.incoming.firstOrNull { it.fileId == file.fileId }
                    parked = row?.card != null
                    busy = row?.takeIf { parked }?.file?.token
                    val before = (row?.card ?: row).also { held = it }
                    // The friend's copy asked for ([getCopy]) came: from now on the card follows its file. Their phone grants
                    // the same file again for a newer ask: that ask is answered too, and a copy that failed, found no room or
                    // was left on the server is fetched again; a saved one whose file is gone (deleted, or a had copy moved, council)
                    // too, or kept as had where the same audio now is.
                    val taken = before == null || book.wants.any { it.friendId == friend.id && it.song == song && it.at > before.at }
                    added = taken && (before == null || before.stage in setOf(FileStage.FAILED, FileStage.NO_ROOM, FileStage.HELD, FileStage.OTHER_COPY) || (before.stage == FileStage.SAVED && copy?.path != before.saved && before.saved?.let(phone::isFile) != true))
                    // A token no longer used goes, so the server can let the file go: a card sent again with another one and not
                    // taken (council), or the one a row taken again held (Grok review); owed till its ack answers (c5).
                    unused = (if (added) before?.file else file.takeIf { before != null })?.let { gone -> gone.token?.takeIf { before?.file?.token != token && it != busy }?.let { OwedAck(file.fileId, it, gone.expiresAt) } }
                    val nextOwed = book.owed.owing(listOfNotNull(unused))
                    if (!taken) return@change book.copy(owed = nextOwed)
                    val wanted = book.wants.any { it.friendId == friend.id && it.song == song }
                    val wants = book.wants.filterNot { it.friendId == friend.id && it.song == song }
                    if (!added) return@change book.copy(wants = wants, owed = nextOwed)
                    next = when {
                        stage != FileStage.WAITING -> stage
                        // Nothing to fetch or save: its job only acknowledges it, so the server lets it go (u6).
                        copy?.path != null -> FileStage.SAVED
                        // Asked first, unless their copy was asked for (Get <name>'s copy, u6).
                        copy != null && !wanted -> FileStage.OTHER_COPY
                        // Ask before downloading: left on the server till Download, unless it was asked for (fx13). One this
                        // phone can't play stays there either way.
                        how == ReceivedSongs.ASK_FIRST && !wanted || !phone.plays(file.ext) -> FileStage.HELD
                        else -> FileStage.WAITING
                    }
                    // Listen first: into the listen folder, unless it was asked for, which is saved as Always keep saves it.
                    val made = IncomingFile(
                        file.fileId, friend.id, song, file, next, saved = copy?.path, at = clock(), lyrics = message.lyrics.takeIf { copy?.path == null }, had = copy?.path != null, yes = wanted,
                        listen = how == ReceivedSongs.LISTEN_FIRST && !wanted && next == FileStage.WAITING,
                    )
                    book.copy(incoming = if (parked) book.incoming.map { if (it.fileId == file.fileId) it.copy(card = made) else it } else book.incoming.filterNot { it.fileId == file.fileId } + made, wants = wants, owed = nextOwed.takenBack(file.fileId, token))
                } ?: return // Not kept: nothing to fetch (Grok review).
                giveBack(listOfNotNull(unused))
                // A card on request (u6): have it or need it, told at once; another version waits for Get it or No thanks. One this
                // phone can't play is neither.
                if (added && file.onRequest && (next in setOf(FileStage.SAVED, FileStage.WAITING) || next == FileStage.HELD && phone.plays(file.ext))) tell(friend.id, song, file.fileId, have = next == FileStage.SAVED)
                if (added && next == FileStage.WAITING) if (parked) claim(file.fileId, yes = true) else phone.receiveLater(file.fileId, phone.wifiOnly(), follow = held != null)
                // The same audio here: acknowledged now, so the server lets it go (c5); a job, on any network, only when that got no answer,
                // or once the Camp's copy that downloads with it has landed (c5 r11).
                if (added && next == FileStage.SAVED && (file.token == busy || !server.ackFile(file.fileId, token) || change { book -> book.copy(incoming = book.incoming.map { if (it.fileId != file.fileId) it else if (parked) it.copy(card = it.card?.let { held -> held.copy(file = held.file.copy(token = null)) }) else it.copy(file = it.file.copy(token = null)) }) } == null)) {
                    phone.receiveLater(file.fileId, false)
                }
            }
            is Message.CampSignal -> {
                // A Camp's signals are the Camp's.
                if (message.campId != null) return
                // An answer to a card on request (u6): its friend no longer waited for; one who has the song gives back their token.
                if (message.type == CampSignalType.HAVE || (message.type == CampSignalType.WANT && message.fileId != null)) {
                    change { book -> book.copy(sent = book.sent.map { if (it.fileId == message.fileId && friend.id in it.asked) it.copy(asked = it.asked - friend.id, tokens = if (message.type == CampSignalType.HAVE) it.tokens - friend.id else it.tokens) else it }) }
                    return
                }
                val song = message.song ?: return
                when (message.type) {
                    CampSignalType.RESEND -> keep(ResendAsk(friend.id, song, message.hash ?: return, message.fileId ?: return, clock()))
                    CampSignalType.WANT -> answer(friend, song)
                    CampSignalType.NOT_HERE -> change { book -> book.copy(wants = book.wants.map { if (it.friendId == friend.id && it.song == song) it.copy(notHere = true) else it }) }
                    CampSignalType.NOT_NOW -> change { book -> book.copy(wants = book.wants.map { if (it.friendId == friend.id && it.song == song) it.copy(notNow = true) else it }) }
                    else -> Unit
                }
            }
            else -> Unit
        }
    }

    /**
     * [ask] kept for the Huddle page, once: the same ask again is the same ask, and a friend's newer ask to send a song
     * again stands for their older ones of that song (c5). A want stays apart from those, as Not now answers it.
     */
    private suspend fun keep(ask: ResendAsk) {
        change { book ->
            val same = book.asks.filter { it.friendId == ask.friendId && it.song == ask.song && (it.fileId == null) == (ask.fileId == null) }
            if (same.any { it.fileId == ask.fileId }) book else book.copy(asks = book.asks - same.toSet() + ask)
        }
    }

    /**
     * A friend's "Get <name>'s copy" for [song] (item 140): this phone's copy ([copyOf]) goes at once, as the song the card
     * names, so the friend's card follows its file; with "Song requests from friends" on Ask me, or when it could not go
     * now or the library not be read, it waits as an ask on the Huddle page (and its notification, [HuddlePush]). With no copy whose file can go
     * ([goes]), whatever that setting, the friend's card says it is not here, and their older ask for it goes; the ask is
     * kept when that did not reach them.
     */
    private suspend fun answer(friend: Friend, song: CardSong) {
        val ask = ResendAsk(friend.id, song, hash = null, fileId = null, at = clock())
        // A library that could not be read is not one without the song: the owner's Send tries again.
        val songs = phone.songs() ?: return keep(ask)
        // Only of those that can go: [send] looks at the file again, and may find one fit that nobody was asked about.
        val copy = copyOf(song, songs.filter(::goes))
        if (copy != null && phone.askFirst()) return keep(ask)
        when (copy?.let { send(it.path, song, listOf(asker(friend)), note = null, campId = null, askers = mapOf(friend.id to song)) }) {
            SendAnswer.SENT -> Unit
            SendAnswer.REFUSED, SendAnswer.NO_ANSWER -> keep(ask)
            null, SendAnswer.TOO_BIG, SendAnswer.NOT_READ -> {
                val told = friends.post(friend.id, wake = false) { id, at -> Message.CampSignal(id, at, campId = null, type = CampSignalType.NOT_HERE, song = song) }
                // They didn't hear it: kept, so that Not now can tell them.
                if (told == PostAnswer.REFUSED || told == PostAnswer.NO_ANSWER) return keep(ask)
                change { book -> book.copy(asks = book.asks.filterNot { it.friendId == friend.id && it.song == song && it.fileId == null }) }
            }
        }
    }

    /**
     * This phone's copy of a friend's [song]: only one that is it for sure ([CardMatcher], [Match.Found]: a remaster or an
     * edition aside), the kjb folder's of several (item 139); never a loose match.
     */
    private suspend fun copyOf(song: CardSong, songs: List<Song>): Song? =
        withContext(Dispatchers.Default) { (CardMatcher(songs).match(song) as? Match.Found)?.song }

    /** Whether [copy]'s file can go to a friend: of a format KJB takes, and not too big. */
    private fun goes(copy: Song): Boolean = CutFormats.reads(copy.path) && copy.sizeBytes <= Messages.FILE_MAX_BYTES

    /**
     * This phone's copy of a friend's song file [file], the song [song] (u6), of the few songs that may be it only: a song
     * file received before with its audio hash, the library's songs of its format within [SAME_LENGTH_MS] whatever their
     * tags (a rip named otherwise, nearest first, [SAME_LENGTH_MAX] at most), then its songs of its title and artist
     * within 2 s (another version of it, when none has that hash; nearest first, as many at most) and its [CardMatcher]
     * match. Null for none, or with a
     * library that cannot be read and none received.
     */
    private suspend fun alreadyHere(song: CardSong, file: SongFile): Copy? {
        val received = book()?.incoming.orEmpty().filter { it.fileId != file.fileId && it.file.hash == file.hash && it.stage == FileStage.SAVED && !it.temporary && !it.listen }.mapNotNull { it.saved }
        val songs = phone.songs().orEmpty()
        val title = TrackNames.normalize(song.title)
        val (near, versions, loose) = withContext(Dispatchers.Default) {
            val match = CardMatcher(songs).match(song)
            Triple(
                songs.filter { it.path.substringAfterLast('.', "").equals(file.ext, ignoreCase = true) && abs(it.durationMs - song.durationMs) <= SAME_LENGTH_MS }
                    .sortedBy { abs(it.durationMs - song.durationMs) }.take(SAME_LENGTH_MAX),
                songs.filter { title.isNotEmpty() && abs(it.durationMs - song.durationMs) <= SongMatcher.LENGTH_TOLERANCE_MS && TrackNames.normalize(it.title) == title && TrackNames.normalize(it.artist.orEmpty()) == TrackNames.normalize(song.artist.orEmpty()) }
                    .sortedBy { abs(it.durationMs - song.durationMs) }.take(SAME_LENGTH_MAX) + listOfNotNull((match as? Match.Found)?.song),
                (match as? Match.Maybe)?.song,
            )
        }
        phone.sameAudio(received + (near + versions + listOfNotNull(loose)).map { it.path }, file.hash)?.let { return Copy(it) }
        return Copy(null).takeIf { versions.isNotEmpty() }
    }

    /**
     * This phone's answer to [friendId]'s card on request (u6): it [have]s the song, or needs its file [fileId]. It names
     * that file alone (and [song], as their card named it, in a need it): nothing else of this phone's library goes.
     */
    private suspend fun tell(friendId: String, song: CardSong, fileId: String, have: Boolean) {
        friends.post(friendId, wake = true) { id, at ->
            if (have) Message.CampSignal(id, at, campId = null, type = CampSignalType.HAVE, fileId = fileId) else Message.CampSignal(id, at, campId = null, type = CampSignalType.WANT, song = song, fileId = fileId)
        }
    }

    /**
     * [friend] as their ask (a WANT or a RESEND) tells: only KJB 4.2 or later asks, so their song file goes even while
     * their profile with that level has not come yet.
     */
    private fun asker(friend: Friend): Friend = friend.copy(level = maxOf(friend.level, Messages.FILE_LEVEL))

    /**
     * The download of [fileId] (its background job): the records not here, then the hash, the save and the ack. Retry
     * when the network did not answer or the disk refused; failed for good when it expired, was tampered with, or is not the song its card says.
     */
    suspend fun receive(fileId: String, turn: FileTurn?, progress: suspend (got: Int, records: Int) -> Unit = { _, _ -> }): FileStep {
        // A book that cannot be read now: tried again, never failed for good (Grok review).
        val entry = (book() ?: return FileStep.RETRY).incoming.firstOrNull { it.fileId == fileId } ?: return FileStep.FAILED
        when (entry.stage) {
            FileStage.SAVED -> {
                // Its ack did not go before: again, so the server lets the file go (till it expires).
                val token = entry.file.token?.takeIf { entry.file.expiresAt > clock() } ?: return FileStep.DONE
                val acked = server.ackFile(fileId, token)
                if (acked) slotCleared(fileId, token)
                // Asked for again meanwhile (Grok review, council): its grant's token kept, the same one too. This job, on any network
                // for the ack, fetches it only with Wi-Fi only off; else the job that asked does, on Wi-Fi.
                if ((book() ?: return FileStep.RETRY).incoming.firstOrNull { it.fileId == fileId }?.stage !in UNDER_WAY) return if (acked) FileStep.DONE else FileStep.RETRY
                return if (phone.wifiOnly()) FileStep.DONE else receive(fileId, turn, progress)
            }
            // Not to be had, or left on the server till Download ([download]).
            FileStage.FAILED, FileStage.EXPIRED, FileStage.NO_ROOM, FileStage.HELD, FileStage.OTHER_COPY -> return FileStep.FAILED
            FileStage.WAITING, FileStage.RECEIVING -> Unit
        }
        if (entry.file.host !in hosts) return stage(fileId, FileStage.FAILED).let { FileStep.FAILED }
        val arrival = arrival(entry)
        val mutex = pulling.getOrPutAtomic(fileId) { Mutex() }
        // A Camp's own run of it may go on for long: waited for without a turn.
        if (turn == null) {
            mutex.lock()
        } else {
            while (!mutex.tryLock()) {
                turn.leave()
                mutex.withLock { }
                turn.take()
            }
        }
        return try {
            // Another run finished it meanwhile, or it is gone (a Camp's temporary copy once the Camp ended, fx14).
            val now = (book() ?: return FileStep.RETRY).incoming.firstOrNull { it.fileId == fileId } ?: return FileStep.FAILED
            // One landed meanwhile with a token left in its slot (its ack's answer lost): tried again, so its SAVED branch acks it.
            if (now.stage !in UNDER_WAY) return if (now.stage != FileStage.SAVED) FileStep.FAILED else if (!now.temporary && now.file.token != null && now.file.expiresAt > clock()) FileStep.RETRY else FileStep.DONE
            // Room for the records still to come; the spare room covers the saved copy beside the part.
            if (!arrival.complete && !phone.room(entry.file.size - arrival.count.toLong() * FileSeal.RECORD_BYTES)) {
                log("song file: no room on the disk")
                arrivals.remove(fileId)?.delete()
                stage(fileId, FileStage.NO_ROOM)
                return FileStep.FAILED
            }
            // Waiting till some of it is here, as for an upload not begun yet (council): then receiving.
            var receiving = arrival.count > 0
            if (receiving) {
                stage(fileId, FileStage.RECEIVING)
                // Its parts read by this run (council): what is here, said now, as no new record may come.
                lock.withLock { kept?.let(::show) }
            }
            val before = arrival.count
            when (val end = pull(entry.file, arrival, turn) { got ->
                if (!receiving) {
                    receiving = true
                    stage(fileId, FileStage.RECEIVING)
                }
                // After the stage's book write, which shows the book's own count (Grok review).
                _incoming.update { all -> all[fileId]?.takeIf { it.stage in UNDER_WAY }?.let { all + (fileId to it.copy(got = got)) } ?: all }
                progress(got, arrival.records)
            }) {
                Pulled.DONE -> finish(entry, arrival)
                Pulled.RETRY -> FileStep.RETRY.also {
                    if (arrival.count > before && now.stalledAt != 0L) change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == fileId) it.copy(stalledAt = 0) else it }) }
                }
                // A kept Camp song's upload stalled (c5): tried again till none of it came for a while, however many runs tried
                // meanwhile, then it ends (council, Grok review). A friend's, whose card comes before its upload (u6), till it expires.
                Pulled.STALLED -> {
                    val since = if (arrival.count > before || now.stalledAt == 0L) clock() else now.stalledAt
                    if (now.file.campId == null || clock() - since < STALL_END_MS) {
                        if (since != now.stalledAt) change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == fileId) it.copy(stalledAt = since) else it }) }
                        FileStep.RETRY
                    } else {
                        log("song file: its upload stalled, given up")
                        arrival.failed = true
                        arrivals.remove(fileId)?.delete()
                        stage(fileId, FileStage.FAILED)
                        FileStep.FAILED
                    }
                }
                Pulled.GONE, Pulled.BROKEN -> {
                    arrival.failed = true
                    arrivals.remove(fileId)?.delete()
                    stage(fileId, if (end == Pulled.GONE) FileStage.EXPIRED else FileStage.FAILED)
                    FileStep.FAILED
                }
            }
        } catch (e: IOException) {
            // A disk full meanwhile: the next run asks for room first, and says so when there is none. Any other error of the
            // disk is tried again too, till the file expires.
            log("song file: its run stopped (${e::class.simpleName})")
            FileStep.RETRY
        } finally {
            mutex.unlock()
        }
    }

    /** [entry]'s file kept as it arrives, made once per process, from the records on disk. */
    private fun arrival(entry: IncomingFile): SongArrival = arrivals.getOrPutAtomic(entry.fileId) {
        val part = dir / nameOf(entry)
        // Landed as a Listen first copy by a run stopped before the book said so: its part again, so it need not come again.
        if (entry.listen && entry.stage in UNDER_WAY && !phone.isFile(part.toString()) && phone.isFile((listenDir / part.name).toString())) moveBack(part, listenDir)
        phone.arrival(part.toString(), entry.file.size, keep = true, waitMs = waitMs)
    }

    /**
     * The whole song arrived: its hash checked, saved into the KJB folder (on Listen first into the listen folder, and a Camp's
     * temporary copy into the app's own, fx14, as the book says then: a Save meanwhile keeps it), acknowledged; its part gone. Then its lyrics, as a download's
     * (4.3): the synced ones that came with it, else the usual lookup; a temporary copy's `.lrc` lies beside it, where the
     * lyrics panel reads it, and goes with it ([keep], [ended], [start]), and no lookup is made for it.
     */
    private suspend fun finish(entry: IncomingFile, arrival: SongArrival): FileStep {
        val part = dir / nameOf(entry)
        arrival.keepMap()
        // A library not read: tried again before the whole part is read for its hash (c5), as below.
        if (!entry.temporary && !entry.listen && entry.saved == null && phone.songs() == null) return FileStep.RETRY
        // Not read to the end now (u6): tried again, its part kept; only another audio than the card's is deleted.
        val hash = phone.hash(part.toString(), entry.file.size) ?: return FileStep.RETRY
        if (hash != entry.file.hash) {
            log("song file: not the song its card says, deleted")
            arrival.failed = true
            arrivals.remove(entry.fileId)?.delete()
            stage(entry.fileId, FileStage.FAILED)
            return FileStep.FAILED
        }
        var dropped: OwedAck? = null
        // Its days count from now; with no answer, from the next [sweep] that has one.
        val landed = if (entry.listen) friends.time.now() ?: 0 else 0
        val (done, lookup) = landing.withLock {
            // Gone from the book meanwhile: a temporary copy whose Camp ended ([ended]); or a friend's card it held put back then (c5).
            val now = (book() ?: return FileStep.RETRY).incoming.firstOrNull { it.fileId == entry.fileId } ?: return FileStep.FAILED.also { arrivals.remove(entry.fileId)?.delete() }
            if (now.stage !in UNDER_WAY) return FileStep.FAILED
            // Saved by a run stopped before the book said so (its path written down as it landed, u6): that copy, never a second.
            val kept = now.saved?.takeIf { !now.temporary && phone.hash(it, now.file.size) == now.file.hash }
            // A library not read says nothing of a copy here (Grok review): tried again, never saved on a guess.
            if (!now.temporary && !now.listen && now.saved == null && phone.songs() == null) return FileStep.RETRY
            // One stopped part way goes on at the name it took (c5), never at a second one. A Listen first copy is no song of
            // the library: Keep looks for one here ([keep]).
            val copy = if (now.temporary || now.listen || now.saved != null) null else alreadyHere(now.song, now.file)
            val had = copy?.path
            // A Camp's copy whose Camp is over lands as a friend's would (council r8f).
            val campOver = now.file.campId != null && !campLive(entry.fileId)
            // Another version here and no yes to theirs (c5, rule B): a friend's asks first, its part kept for Get it, and so
            // does a Camp's whose Camp ended, its part still read by a later Camp's play; a Camp's lands as its temporary copy,
            // so the Camp plays on and its Save asks ([keep]).
            val other = copy != null && copy.path == null && !now.yes
            if (other && (now.file.campId == null || campOver)) {
                stage(entry.fileId, FileStage.OTHER_COPY)
                return FileStep.FAILED
            }
            val temporary = now.temporary || other
            // Theirs moved beside this phone's copy for the Camp: moved back onto the part when not written.
            var moved = false
            val aside = if (now.listen) listenDir else temporaryDir
            val saved = if (temporary || now.listen) {
                withContext(Dispatchers.IO) {
                    try {
                        moveAside(part, aside).toString()
                    } catch (_: IOException) {
                        null
                    }?.also { copy ->
                        // Before the book says it is here, so the lyrics panel finds it once it reads the copy.
                        try {
                            now.lyrics?.let { lyrics -> LrcFormat.sidecarPath(copy)?.let { fileSystem.write(it.toPath()) { write(LrcFormat.encode(lyrics.lrc)) } } }
                        } catch (e: IOException) {
                            log("song file: a copy's lyrics not written (${e::class.simpleName})")
                        }
                    }
                }
            } else {
                // A Camp's with the same audio here (council P1): it may still read theirs at kjbfile://, so theirs stays as its
                // temporary copy, read there ([source]) till the Camp ends, never this phone's file at their offsets; tried
                // again while it cannot be kept so (Grok review).
                if (had != null && now.file.campId != null && !campOver) {
                    moved = withContext(Dispatchers.IO) {
                        try {
                            moveAside(part, temporaryDir)
                            true
                        } catch (e: IOException) {
                            log("song file: theirs not kept for the Camp (${e::class.simpleName})")
                            false
                        }
                    }
                    if (!moved) return FileStep.RETRY
                }
                // The same audio landed meanwhile (a friend's copy of it saved first, u6): nothing saved, as [received] does.
                // A friend's lyrics before the book says the song is here: the Camp then plays it, and the queue's lookup
                // must not write LRCLIB's first (Grok review).
                had ?: (kept ?: phone.save(part, entry.song, entry.file.ext, at = now.saved, chosen = { path -> change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == entry.fileId) it.copy(saved = path) else it }) } != null }))
                    ?.also { if (now.lyrics != null) phone.lyrics(it, now.song, now.lyrics) }
            } ?: run {
                // Tried again while All files access is not given; else only so often (c5): then failed, or no room on a full disk.
                if (!temporary && !now.listen && !phone.canSave()) return FileStep.RETRY
                if (now.tries + 1 < SAVE_TRIES) return FileStep.RETRY.also { change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == entry.fileId) it.copy(tries = it.tries + 1) else it }) } }
                log("song file: not saved, given up")
                arrival.failed = true
                arrivals.remove(entry.fileId)?.delete()
                stage(entry.fileId, if (phone.room(entry.file.size)) FileStage.FAILED else FileStage.NO_ROOM)
                return FileStep.FAILED
            }
            // The token stays till its ack went: the next run sends it again. A temporary copy never gives back the token of the
            // friend's card it holds while that card needs it (c5): not saved, or its saved file gone (Grok r11).
            // Kept, the friend's card's token, the row's own too when they are one (a friend's grant reuses its token), goes in the
            // token slot as the card goes and is acked after that write; while the row's own is not acked yet nothing is written.
            val shared = now.card?.takeIf { card -> !temporary || card.stage != FileStage.SAVED || !stat(card).there }?.file?.token?.takeIf { it == now.file.token }
            val tried = now.file.token?.takeUnless { it == shared }
            val acked = tried?.let { server.ackFile(entry.fileId, it) } ?: true
            if (!temporary && now.card?.file?.token != null && !acked) return FileStep.RETRY.also { if (now.listen || moved) withContext(Dispatchers.IO) { moveBack(part, aside) } }
            // Not written: the book stays as the disk has it, under way with its token, and the part stays for the next run (fx17);
            // a temporary copy goes back to it (Grok review), as theirs kept for the Camp does.
            // The lyrics go to the pipeline with the song saved; a temporary copy keeps them for Save. Kept, it is the friend's card's
            // own now (c5); temporary, a card that wanted it asks about the other version here, as its own download would.
            // The card as the book has it now (received() takes no landing lock): one sent again since [now] was read gives its
            // token, and the row's own, unless acked above or still that card's (a temporary copy keeps the card), is owed (c5).
            var given: String? = null
            change { book ->
                book.copy(
                    incoming = book.incoming.map {
                        if (it.fileId != entry.fileId) return@map it
                        given = if (temporary) null else it.card?.file?.token
                        val next = given ?: it.file.token.takeUnless { acked }
                        dropped = it.file.token?.takeIf { token -> token != next && !(acked && token == tried) && (!temporary || it.card?.file?.token != token) }?.let { token -> OwedAck(entry.fileId, token, it.file.expiresAt) }
                        it.copy(
                            stage = FileStage.SAVED, saved = saved, got = arrival.records, file = it.file.copy(key = null, token = next), lyrics = it.lyrics.takeIf { temporary || now.listen }, had = had != null, temporary = temporary, landed = if (now.listen) landed else 0,
                            friendId = if (temporary) it.friendId else it.card?.friendId ?: it.friendId,
                            card = if (temporary) it.card?.let { held -> if (other && held.stage in UNDER_WAY) held.copy(stage = FileStage.OTHER_COPY) else held } else null,
                        )
                    },
                    owed = book.owed.owing(listOfNotNull(dropped)),
                    // Come again, one let go before is this one now.
                    leaving = if (now.listen) book.leaving - part.name else book.leaving,
                )
            } ?: return FileStep.RETRY.also { if (temporary || now.listen || moved) withContext(Dispatchers.IO) { moveBack(part, aside) } }
            // With no answer it stays in the slot: the job waiting on this landing, or the next [resume], acks it ([receive]'s SAVED).
            val givenAcked = given?.let { token -> server.ackFile(entry.fileId, token).also { went -> if (went) slotCleared(entry.fileId, token) } } ?: true
            // A later Camp played it as it landed (council r8f): theirs kept beside this phone's copy for that Camp after all.
            if (had != null && campOver && campLive(entry.fileId)) {
                withContext(Dispatchers.IO) {
                    try {
                        moveAside(part, temporaryDir)
                    } catch (e: IOException) {
                        log("song file: theirs not kept for the Camp (${e::class.simpleName})")
                    }
                }
            }
            (acked && givenAcked) to saved.takeUnless { temporary || now.listen || now.lyrics != null || had != null }
        }
        // Outside the landing, as [ended]: an ack with no answer holds up no landing or Save meanwhile.
        giveBack(listOfNotNull(dropped))
        // A reader still open keeps the part till it lets go; any new one reads the saved song.
        arrivals.remove(entry.fileId)?.delete()
        // None came with it: the usual lookup, outside the landing as it may take a while.
        lookup?.let { phone.lyrics(it, entry.song, null) }
        // One to be kept, marked here or on its way ([keepHere], [keepListed]), goes into the library now.
        if (entry.listen) keepAsked()
        return if (done) FileStep.DONE else FileStep.RETRY
    }

    private enum class Pulled { DONE, RETRY, STALLED, GONE, BROKEN }

    /** This phone's copy of a friend's song (u6): the same audio at [path], or (null) another version of the song. */
    private class Copy(val path: String?)

    /** A look at a saved row's copy at [saved] and its copy kept for a Camp: [there] and [kept], begun at [at]. */
    private class Look(val at: TimeSource.Monotonic.ValueTimeMark, val saved: String?, val there: Boolean, val kept: Boolean)

    /**
     * Fetches [file]'s records [arrival] lacks, the ones the player waits for first: by Range, a run of a part's records in
     * one GET, each opened on arrival. A part not uploaded yet is asked again every [MISSING_PART_MS] while the upload is
     * not done, by the links it has, [turn] given back meanwhile; an expired link brings new ones. [got] hears how many
     * records are here after each run.
     */
    private suspend fun pull(file: SongFile, arrival: SongArrival, turn: FileTurn?, got: suspend (Int) -> Unit): Pulled {
        // All here already (a save that did not go before): nothing to ask, even once the server let it go.
        if (arrival.keep && arrival.complete) return Pulled.DONE
        val key = file.key?.let(HuddleCrypto::decode) ?: return Pulled.BROKEN
        val token = file.token ?: return Pulled.BROKEN
        var links = when (val answer = server.downloadFile(file.fileId, token)) {
            is FileLinks.Ready -> answer
            FileLinks.Gone -> return Pulled.GONE
            FileLinks.NoAnswer -> return Pulled.RETRY
        }
        var refused = 0
        // A kept song's parts not uploaded yet are waited for only so long with none coming (c5): then its job's backoff.
        var stalled = 0L
        // A window goes on till the Camp lets it go ([played]): a seek back fetches the records it let go again.
        while (!arrival.keep || !arrival.complete) {
            // The links asked again too (c5): never another file's, nor one short.
            if (arrival.failed || links.size != file.size || links.parts != file.parts || links.urls.size != file.parts) return Pulled.BROKEN
            // Read before asking, so a move in between is not missed.
            val seen = arrival.moved.value
            val first = arrival.next()
            if (first == null) {
                // A window full: the player reads on first.
                arrival.moved.first { it != seen }
                continue
            }
            val part = first / FileSeal.PART_RECORDS
            val last = arrival.runEnd(first)
            val from = FileSeal.offset(first)
            val to = FileSeal.offset(last) + FileSeal.length(file.size, last) + FileSeal.SEALED_RECORD_BYTES - FileSeal.RECORD_BYTES - 1
            val answer = range(links.urls[part], from, to) ?: return Pulled.RETRY.also { arrival.keepMap() }
            when (answer.status) {
                OK, PARTIAL -> {
                    val bytes = if (answer.status == OK) answer.bytes.copyOfRange(minOf(from, answer.bytes.size.toLong()).toInt(), minOf(to + 1, answer.bytes.size.toLong()).toInt()) else answer.bytes
                    var at = 0
                    for (record in first..last) {
                        val length = FileSeal.length(file.size, record) + FileSeal.SEALED_RECORD_BYTES - FileSeal.RECORD_BYTES
                        val plain = bytes.takeIf { at + length <= it.size }?.let { FileSeal.open(key, record, record == arrival.records - 1, it.copyOfRange(at, at + length)) }
                        if (plain == null) {
                            log("song file: a record did not open, the file is not taken")
                            return Pulled.BROKEN
                        }
                        arrival.put(record, plain)
                        at += length
                    }
                    if (part != (last + 1) / FileSeal.PART_RECORDS || last + 1 == arrival.records) arrival.keepMap()
                    got(arrival.count)
                    refused = 0
                    stalled = 0
                }
                else -> {
                    if (answer.status == NOT_FOUND) {
                        // Not uploaded yet, or the file ended: the server says which.
                        if (links.complete) {
                            log("song file: a part is missing from a finished upload")
                            return Pulled.BROKEN
                        }
                        turn?.leave()
                        delay(MISSING_PART_MS)
                        stalled += MISSING_PART_MS
                        if (arrival.keep && stalled >= STALLED_MS) return Pulled.STALLED.also { arrival.keepMap() }
                        turn?.let { takeAgain(it, file.fileId, arrival) }
                        // The links it has bring each part once up (an hour long): files/download, 600 an hour a network, asked
                        // again only after a while with none (council).
                        if (stalled % STALLED_MS != 0L) continue
                    } else {
                        log("song file: a part's download answered ${answer.status}")
                        if (++refused > REFUSALS) return Pulled.RETRY
                    }
                    links = when (val again = server.downloadFile(file.fileId, token)) {
                        is FileLinks.Ready -> again
                        FileLinks.Gone -> return Pulled.GONE
                        FileLinks.NoAnswer -> return Pulled.RETRY
                    }
                }
            }
        }
        arrival.keepMap()
        return Pulled.DONE
    }

    /**
     * [turn] taken again by a run that holds [fileId]'s lock, which a Camp's own run waits for: once a Camp needs the song it
     * goes on without a turn, as the Camp's would.
     */
    private suspend fun takeAgain(turn: FileTurn, fileId: String, arrival: SongArrival) = coroutineScope {
        val taking = launch { turn.take() }
        val camp = launch {
            combine(wanted, arrival.moved) { wanted, _ -> fileId in wanted || campLive(fileId) || arrival.failed }.first { it }
            taking.cancel()
        }
        taking.join()
        camp.cancel()
    }

    /** One range's GET, tried again after each of [retryMs] without an answer. */
    private suspend fun range(url: String, from: Long, to: Long): Got? {
        for (wait in listOf(0L) + retryMs) {
            if (wait > 0) delay(wait)
            bucket.get(url, from, to)?.let { return it }
        }
        return null
    }

    /**
     * "Ask <name> to send it again" for the expired file [fileId]: a RESEND to the friend who sent it, which wakes their
     * phone. False when it did not go.
     */
    override suspend fun askAgain(fileId: String): Boolean {
        // A friend's card a Camp holds is that card's ([IncomingFile.card], c5).
        val entry = book()?.incoming?.firstOrNull { it.fileId == fileId }?.let { it.card ?: it } ?: return false
        val friend = entry.friendId ?: return false
        val answer = friends.post(friend, wake = true) { id, at -> Message.CampSignal(id, at, campId = null, type = CampSignalType.RESEND, song = entry.song, hash = entry.file.hash, fileId = fileId) }
        return answer == PostAnswer.POSTED || answer == PostAnswer.WAKE_GONE
    }

    /**
     * "Get <name>'s copy" (item 140): asks the friend [friendId]'s phone for its copy of [song], which wakes it ([wants] until
     * the file comes). False when it did not go or was not kept, or for a friend on a KJB before 4.2, which cannot answer.
     */
    override suspend fun getCopy(friendId: String, song: CardSong): Boolean {
        friends.friends().firstOrNull { it.id == friendId && it.level >= Messages.FILE_LEVEL } ?: return false
        // Nobody woken for an ask that could not be kept.
        book() ?: return false
        val answer = friends.post(friendId, wake = true) { id, at -> Message.CampSignal(id, at, campId = null, type = CampSignalType.WANT, song = song) }
        if (answer != PostAnswer.POSTED && answer != PostAnswer.WAKE_GONE) return false
        return change { book -> book.copy(wants = book.wants.filterNot { it.friendId == friendId && it.song == song } + Want(friendId, song, clock())) } != null
    }

    override suspend fun onDisk(path: String): Boolean = withContext(io) { phone.isFile(path) }

    /**
     * Whether [ask]'s song is on this phone: a RESEND's as it was sent, a want's as the card names it. True: its Send can go.
     * Null while the library, or for a RESEND the book, cannot be read, which says nothing either way (fx16), and for a song
     * here whose file never goes ([goes]), its ask kept before that was known ([answer]): it is not gone.
     */
    override suspend fun canSend(ask: ResendAsk): Boolean? {
        if (ask.fileId != null) return book()?.let { sentFor(ask, it) != null }
        val songs = phone.songs() ?: return null
        if (copyOf(ask.song, songs.filter(::goes)) != null) return true
        return if (copyOf(ask.song, songs) != null) null else false
    }

    private suspend fun sentFor(ask: ResendAsk, book: FileBook): SentFile? {
        val sent = book.sent.filter { it.fileId == ask.fileId || it.hash == ask.hash }
        return withContext(Dispatchers.IO) { sent.firstOrNull { phone.stored(it.path)?.let { song -> song.size == it.size && song.modifiedAt == it.modifiedAt } == true } }
    }

    /**
     * Sends [ask]'s song to its friend (a RESEND's: a grant of the file while it lasts, else a new one; a want's: this
     * phone's copy as the card names it); the ask goes. Null when it was answered already, so nothing is said.
     */
    override suspend fun sendAgain(ask: ResendAsk): Boolean? = answering.getOrPutAtomic(ask) { Mutex() }.withLock {
        // A second tap, or the notification's Send or Not now, while the first went: that one answered it (u6). A book not
        // read: not sent, the ask stays.
        val read = book() ?: return@withLock false
        if (ask !in read.asks) return@withLock null
        val to = friends.friends().filter { it.id == ask.friendId }.map(::asker)
        val answer = if (ask.fileId == null) {
            phone.songs()?.let { copyOf(ask.song, it.filter(::goes)) }?.let { send(it.path, ask.song, to, note = null, campId = null, askers = mapOf(ask.friendId to ask.song)) }
        } else {
            sentFor(ask, read)?.let { send(it.path, it.song, to, note = null, campId = null) }
        }
        if (answer == SendAnswer.SENT) change { book -> book.copy(asks = book.asks - ask) }
        answer == SendAnswer.SENT
    }

    /**
     * Download, for a song's file left on the server ([FileStage.HELD], fx13), and Get it, for one asked about as this phone
     * has another version of the song ([FileStage.OTHER_COPY], u6): fetched now, on Wi-Fi only as set.
     */
    override suspend fun download(fileId: String) {
        // One at a time with No thanks ([decline], c5): the one tapped first is the answer.
        pulling.getOrPutAtomic(fileId) { Mutex() }.withLock {
            // A book not read: nothing to fetch yet, the card asks as before.
            val read = book() ?: return@withLock
            // On a friend's card a Camp holds (c5): the Camp's copy is that card's download.
            read.incoming.firstOrNull { it.fileId == fileId }?.card?.takeIf { it.stage == FileStage.HELD || it.stage == FileStage.OTHER_COPY }?.let { return@withLock claim(fileId, yes = it.stage == FileStage.OTHER_COPY) }
            val other = read.incoming.firstOrNull { it.fileId == fileId && it.stage == FileStage.OTHER_COPY }
            change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == fileId && (it.stage == FileStage.HELD || it.stage == FileStage.OTHER_COPY)) it.copy(stage = FileStage.WAITING, yes = it.yes || it.stage == FileStage.OTHER_COPY) else it }) }
            if (book()?.incoming.orEmpty().any { it.fileId == fileId && it.stage == FileStage.WAITING }) {
                // Off the main thread, which Download calls this on: WorkManager's look-up waits for its database (fx17). One all
                // here already (rule B) is only saved, on any network (council).
                withContext(Dispatchers.IO) { phone.receiveLater(fileId, phone.wifiOnly() && other?.let { arrival(it).complete } != true) }
                // Get it to a card on request (u6): its sender hears this phone needs it.
                other?.takeIf { it.file.onRequest }?.friendId?.let { tell(it, other.song, fileId, have = false) }
            }
        }
    }

    /**
     * The friend's card a Camp holds ([IncomingFile.card]) wants its file now (c5): Download, Get it ([yes] to theirs beside
     * another version), or their file come again for Get <name>'s copy. The Camp's copy is that card's download: one still
     * coming lands as theirs would ([finish]); one here is kept now, or that card asks about the other version first.
     */
    private suspend fun claim(fileId: String, yes: Boolean) {
        // As a landing reads the book ([finish]): one landing now lands as theirs.
        var was: FileStage? = null
        val landed = landing.withLock { change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == fileId) it.card?.let { held -> was = held.stage; it.copy(card = held.copy(stage = FileStage.WAITING, yes = held.yes || yes), yes = it.yes || yes, temporary = it.temporary && it.stage == FileStage.SAVED) } ?: it else it }) } }
            ?.incoming?.firstOrNull { it.fileId == fileId && it.stage == FileStage.SAVED && it.temporary && it.card != null } ?: return
        when (keep(fileId, landed.card?.yes == true)) {
            KeepAnswer.OTHER_COPY -> change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == fileId) it.copy(card = it.card?.copy(stage = FileStage.OTHER_COPY)) else it }) }
            // Not saved: the card as it was, so Download asks again; one [received] just parked waiting is left on the server as Download's.
            KeepAnswer.NOT_SAVED, KeepAnswer.NOT_READ -> change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == fileId) it.card?.takeIf { held -> held.stage == FileStage.WAITING }?.let { held -> it.copy(card = held.copy(stage = was?.takeIf { stage -> stage != FileStage.WAITING } ?: FileStage.HELD)) } ?: it else it }) }
            else -> Unit
        }
    }

    /**
     * The notification's Send ([send]) or Not now for the friend [friendId]'s ask for this phone's copy of [song] (fx13), as
     * the Huddle page's: on this part's scope, so it outlives the notification's receiver. [done] hears whether the ask is
     * answered now (one answered already in KJB is), so its notification goes, or stays to be tried again.
     */
    fun reply(friendId: String, song: CardSong, send: Boolean, done: (Boolean) -> Unit): Job = scope.launch {
        val ask = (book() ?: return@launch done(false)).asks.firstOrNull { it.friendId == friendId && it.fileId == null && it.song == song }
        done(ask == null || if (send) sendAgain(ask) != false else dismiss(ask))
    }

    /**
     * Not now: [ask] goes; a friend's Get <name>'s copy hears it first, so their card says so (fx13). False, the ask kept,
     * when that could not reach them, or while the book cannot be read: they hear nothing then.
     */
    override suspend fun dismiss(ask: ResendAsk): Boolean = answering.getOrPutAtomic(ask) { Mutex() }.withLock {
        // Sent meanwhile (Send again, or the notification's): nothing to tell them (Grok review).
        if (ask !in (book() ?: return@withLock false).asks) return@withLock true
        if (ask.fileId == null) {
            val answer = friends.post(ask.friendId, wake = false) { id, at -> Message.CampSignal(id, at, campId = null, type = CampSignalType.NOT_NOW, song = ask.song) }
            if (answer != PostAnswer.POSTED && answer != PostAnswer.WAKE_GONE) return false
        }
        change { book -> book.copy(asks = book.asks - ask) }
        true
    }

    /**
     * No thanks, for a song's file asked about as this phone has another version of the song ([FileStage.OTHER_COPY], u6):
     * the server lets it go, and its card asks no more; its token owed till that ack answers. False, still asked, when the book
     * could not be read or written.
     */
    override suspend fun decline(fileId: String): Boolean = pulling.getOrPutAtomic(fileId) { Mutex() }.withLock {
        val row = (book() ?: return@withLock false).incoming.firstOrNull { it.fileId == fileId }
        // On a friend's card a Camp holds (c5): that card goes, the Camp's copy and its download stay; its token once that copy
        // no longer acks it.
        val card = row?.card?.takeIf { it.stage == FileStage.OTHER_COPY }
        // Get it first: theirs comes, and the server is told nothing. Get it tapped meanwhile waits for this ([download], c5).
        if (card == null && row?.stage != FileStage.OTHER_COPY) return@withLock true
        var playing = false
        var dropped: OwedAck? = null
        var declinedCard: IncomingFile? = null
        var entry: IncomingFile? = null
        var token: OwedAck? = null
        change { book ->
            // That card as the book has it then: one sent again meanwhile ([received] takes no lock here) is left as it is.
            val holder = card?.let { asked ->
                book.incoming.firstOrNull {
                    val held = it.card
                    it.fileId == fileId && held != null && held.stage == FileStage.OTHER_COPY && held.at == asked.at && held.file.token == asked.file.token
                }
            }
            if (holder != null) {
                declinedCard = holder.card
                dropped = holder.card?.file?.takeIf { it.token != holder.file.token && it.expiresAt > clock() }?.let { held -> held.token?.let { OwedAck(fileId, it, held.expiresAt) } }
                return@change book.copy(incoming = book.incoming.map { if (it === holder) it.copy(card = null) else it }, owed = book.owed.owing(listOfNotNull(dropped)))
            }
            // The row as the book has it then: one taken again by a newer card meanwhile is left as it is; for a card, only that
            // card a Camp end put in its row's place meanwhile ([afterCamp]). Written down before its ack (c5): No thanks stands
            // once tapped, and Get it never meets a file the server let go.
            val now = book.incoming.firstOrNull { it.fileId == fileId && it.stage == FileStage.OTHER_COPY && (card == null || it.card == null && it.at == card.at && it.file.token == card.file.token) } ?: return@change book
            entry = now
            // A Camp plays its part now (c5): it stays for that Camp as a temporary copy, which goes as the Camp ends. Never once
            // the Camp ended (council r8f).
            playing = campLive(fileId)
            token = now.file.token?.takeIf { now.file.expiresAt > clock() }?.let { OwedAck(fileId, it, now.file.expiresAt) }
            book.copy(
                incoming = if (playing) book.incoming.map { if (it === now) it.copy(friendId = null, temporary = true, file = it.file.copy(token = null)) else it } else book.incoming - now,
                owed = book.owed.owing(listOfNotNull(token)),
            )
        } ?: return@withLock false
        declinedCard?.let { held ->
            giveBack(listOfNotNull(dropped))
            if (held.file.onRequest) held.friendId?.let { tell(it, held.song, fileId, have = true) }
            return@withLock true
        }
        val declined = entry ?: return@withLock true
        giveBack(listOfNotNull(token))
        // No thanks to a card on request (u6): its sender hears this phone has the song, so it never goes up for it; once
        // written down, never while still asked (Grok review).
        if (declined.file.onRequest) declined.friendId?.let { tell(it, declined.song, fileId, have = true) }
        // Its part goes now, never left till the next start (council).
        if (!playing) {
            arrival(declined).delete()
            arrivals.remove(fileId)
        }
        true
    }

    /** Settings' Wi-Fi only switched to [on]: the downloads still to come wait for it, or not, from now on. */
    suspend fun wifiOnlyChanged(on: Boolean) {
        // A book not read: [readAgain] queues them, as set by then.
        val waiting = book()?.incoming.orEmpty().filter { it.stage in UNDER_WAY && it.file.campId == null }
        withContext(Dispatchers.IO) { waiting.forEach { phone.receiveLater(it.fileId, on && !arrival(it).complete) } }
    }

    /** Whether [entry]'s saved copy (in the kjb folder, on Listen first in [listenDir], or as had) and its copy kept for a Camp are on the disk now: the one look (c5). */
    private fun stat(entry: IncomingFile) = Look(TimeSource.Monotonic.markNow(), entry.saved, entry.saved?.let(phone::isFile) == true, phone.isFile((temporaryDir / "${entry.fileId}.${entry.file.ext}").toString()))

    /**
     * [entry] looked at and kept, one look at a time: the last to look at the disk is the one kept, never an older look (c5).
     * Kept only while its row is still at that path, so a look at an old path never stands over one at the new, and taken back
     * if the row left the book meanwhile: [show] drops a row's looks without this lock, as it runs on the caller's thread, the
     * main one for a tap (Grok review).
     */
    private fun keepLook(entry: IncomingFile) {
        synchronized(lookLock) {
            val look = stat(entry)
            if (_incoming.value[entry.fileId]?.saved == entry.saved) {
                looked[entry.fileId] = look
                gone.update { if (look.there) it - entry.fileId else it + entry.fileId }
            }
            if (entry.fileId !in _incoming.value) looked.remove(entry.fileId)
        }
    }

    /**
     * Whether saved [entry]'s copy, and its copy kept for a Camp, were there when last looked at; looked at again on [io] once
     * that look is [lookMs] old, so [playable]'s callers (the follower's step on the main thread, Camp's lock) never wait on
     * the disk (council), nor look at it each step (Opus). Before the first look at its path, as a song just saved: its copy there.
     */
    private fun seen(entry: IncomingFile): Pair<Boolean, Boolean> {
        val last = looked[entry.fileId]?.takeIf { it.saved == entry.saved }
        if (last == null || last.at.elapsedNow().inWholeMilliseconds >= lookMs) look(entry)
        return last?.let { it.there to it.kept } ?: (true to false)
    }

    /** [entry] looked at on [io], one look per file id at a time; one asked for meanwhile runs after it, on the row as it is then. */
    private fun look(entry: IncomingFile) {
        lookAsked[entry.fileId] = Unit
        if (looking.put(entry.fileId, Unit) != null) return
        scope.launch(io) {
            try {
                while (lookAsked.remove(entry.fileId) != null) _incoming.value[entry.fileId]?.let(::keepLook)
            } finally {
                looking.remove(entry.fileId)
                if (entry.fileId in lookAsked) look(entry)
            }
        }
    }

    /** The library's matcher was made again (a library read, an answer, a song saved): each saved song is looked for on the disk anew, so [cards] drops one deleted since. */
    fun lookAgain() = _incoming.value.values.filter { it.stage == FileStage.SAVED }.forEach(::look)

    /** Whether a Camp song of [size] bytes can be saved: false on a full disk. */
    override fun room(size: Long): Boolean = phone.room(size)

    /**
     * Fetches a Camp song's [file] now: whole, saved into the kjb folder or kept as a temporary copy in the app's own folder
     * ([finish], fx14) the same way, or on a full disk only through a small window in memory, never saved. Without
     * [FilePhone.playsArriving] a window plays nothing: a temporary copy then, which finds no room ([receive]). One this phone
     * can't play ([FilePhone.plays]) opens no window either and failed at once: nothing of it comes, and the Camp's member
     * hears music of their own.
     */
    override fun fetch(file: SongFile, how: CampFetch, keep: suspend () -> Unit) {
        if (file.host !in hosts || file.key == null || file.token == null) return
        val plays = phone.plays(file.ext)
        if (how == CampFetch.STREAM && phone.playsArriving && plays) {
            val arrival = phone.arrival((dir / file.fileId).toString(), file.size, keep = false, waitMs = waitMs, window = windowRecords)
            // With [streaming] at once: a Camp moving past the song in between leaves no stream named there (Grok review).
            synchronized(streamLock) {
                if (file.fileId in streams) return
                streams[file.fileId] = file to arrival
                _streaming.update { it + (file.fileId to file.hash) }
            }
            scope.launch {
                // A network gone a while: tried again till the Camp lets the song go.
                while (pull(file, arrival, null) {} == Pulled.RETRY && !arrival.failed) delay(retryMs.last())
                arrival.failed = true
            }
            return
        }
        val stage = if (plays) FileStage.WAITING else FileStage.FAILED
        // The Camp this fetch is for (council r8f).
        val camp = camps.load()
        wanted.update { it + file.fileId }
        scope.launch {
            // After a Camp end called before it (c5): never a card put back over this Camp's copy.
            ending?.join()
            // Its row needs the book, and the start still to come clears the last Camp's copies: after both ([readAgain]).
            if (kept == null) book()
            reader?.join()
            // Before the wait for its download, which may outlast the Camp or this run of KJB.
            if (how == CampFetch.KEEP) keep()
            var taken: IncomingFile? = null
            var dropped: OwedAck? = null
            var over = false
            // One at a time with Get it and No thanks on the card it may take ([download], [decline], Opus).
            val written = pulling.getOrPutAtomic(file.fileId) { Mutex() }.withLock {
                change { book ->
                    val before = book.incoming.firstOrNull { it.fileId == file.fileId }
                    val next = when {
                        before == null -> book.copy(incoming = book.incoming + IncomingFile(file.fileId, null, campSongs[file.fileId] ?: CardSong("", null, null, 0), file, stage, at = clock(), temporary = how != CampFetch.KEEP, lyrics = campLyrics[file.fileId]), owed = book.owed.takenBack(file.fileId, file.token))
                        // One that cannot come by itself (a friend's card left on the server, asked first, failed or without room), or
                        // a saved one whose file was deleted since: the Camp's now, as the Camp keeps its songs, and a friend's card
                        // held aside as it was till the Camp is over ([IncomingFile.card], c5), its own answer to another version kept (Opus).
                        before.stage in setOf(FileStage.HELD, FileStage.OTHER_COPY, FileStage.FAILED, FileStage.NO_ROOM) || (before.stage == FileStage.SAVED && stat(before).let { !it.there && !it.kept }) -> {
                            taken = before
                            // A Camp's own earlier token given back, never the one its card still needs.
                            dropped = before.file.token?.takeIf { it != file.token && it != (before.card ?: before.takeIf { row -> row.friendId != null })?.file?.token }?.let { OwedAck(file.fileId, it, before.file.expiresAt) }
                            book.copy(incoming = book.incoming.map { if (it.fileId == file.fileId) it.copy(friendId = null, file = file, stage = stage, got = 0, saved = null, at = clock(), temporary = how != CampFetch.KEEP && it.card?.stage !in UNDER_WAY, lyrics = campLyrics[file.fileId] ?: it.lyrics, had = false, tries = 0, stalledAt = 0, listen = false, landed = 0, keeping = null, card = it.card ?: it.takeIf { row -> row.friendId != null }) else it }, owed = book.owed.owing(listOfNotNull(dropped)).takenBack(file.fileId, file.token))
                        }
                        else -> book
                    }
                    // Its Camp ended before this change: nothing written down, nothing fetched (council r8f).
                    over = camps.load() != camp
                    if (over) book else next
                }?.also { if (!over) campOf.mergeAtomic(file.fileId, camp) { a, b -> maxOf(a, b) } } != null
            }
            if (over) return@launch
            if (plays) phone.receiveLater(file.fileId, false)
            // Once its download is queued (Grok review): the token let go given back; a card on request asked first, its sender
            // hears this phone needs it, so its upload goes for the Camp.
            taken?.takeIf { written }?.let { before ->
                giveBack(listOfNotNull(dropped))
                if (plays && before.stage == FileStage.OTHER_COPY && before.file.onRequest) before.friendId?.let { tell(it, before.song, file.fileId, have = false) }
            }
            receive(file.fileId, null)
        }.invokeOnCompletion { wanted.update { it - file.fileId } }
    }

    override suspend fun keepHere(hash: String): Boolean {
        // Asked each second while a Camp is on the song.
        if (kept != null && _incoming.value.values.none { it.file.hash == hash && it.listen }) return false
        var here = false
        change { book -> book.copy(incoming = book.incoming.map { if (it.file.hash == hash && it.listen && (it.stage in UNDER_WAY || it.stage == FileStage.SAVED && it.saved?.let(phone::isFile) == true)) it.copy(yes = true).also { row -> if (row.stage == FileStage.SAVED) here = true } else it }) } ?: return false
        if (here) scope.launch { keepAsked() }
        return here
    }

    /**
     * Where the received song of [hash] plays from: its saved copy, or `kjbfile://<fileId>` once its first record is
     * here (a stream's once its records began to come, though its window let the first go since, fx14, and not once its
     * fetch failed); a temporary copy's by that address once here too (fx14), never as a song of the library; null till
     * then. Without [FilePhone.playsArriving] none before it is saved whole, and its tags in [arriving] for either path, as
     * the library reads a song just saved later.
     */
    /** [playable], every saved row of [hash] looked at on the disk first, on [io]: what Camp decides once on is never an old look (c5). */
    override suspend fun playableNow(hash: String): SongRef? {
        withContext(io) { _incoming.value.values.filter { it.file.hash == hash && it.stage == FileStage.SAVED }.forEach(::keepLook) }
        return playable(hash)
    }

    override fun playable(hash: String): SongRef? {
        // The Camp asking, read first: the number its rows are checked against and claimed for (council r8f).
        val live = camps.load()
        // A saved one only while its file is there: one deleted since is not here (Opus). None an earlier Camp's end takes back (c5 r11).
        val rows = _incoming.value.values.filter { it.file.hash == hash && !endPending(it, live) }
        val here = rows.firstOrNull { it.stage == FileStage.SAVED && !it.temporary && !it.listen && it.saved != null && seen(it).first }
        if (here?.saved != null) {
            if (!phone.playsArriving) tagged(here.saved, here.fileId, here.file.size)
            return SongRef(here.saved)
        }
        val (fileId, size) = streams.entries.firstOrNull { it.value.first.hash == hash && it.value.second.count > 0 && !it.value.second.failed }?.let { it.key to it.value.second.size }
            ?: rows.firstOrNull { (it.stage == FileStage.SAVED && seen(it).let { (saved, kept) -> saved || kept }) || (phone.playsArriving && arrivals[it.fileId]?.has(0) == true) }
                ?.let { it.fileId to it.file.size }?.also { campOf.mergeAtomic(it.first, live) { a, b -> maxOf(a, b) } }
            ?: return null
        val path = "$SCHEME://$fileId"
        tagged(path, fileId, size)
        return SongRef(path)
    }

    override fun listen(file: IncomingFile): Song? = file.takeIf { it.listen && it.stage == FileStage.SAVED && seen(it).first }?.let { _arriving.value["$SCHEME://${it.fileId}"] }

    override fun daysLeft(file: IncomingFile): Int =
        if (file.landed == 0L) (LISTEN_MS / DAY_MS).toInt() else ((file.landed + LISTEN_MS - (friends.time.now() ?: clock()) + DAY_MS - 1) / DAY_MS).coerceIn(1, LISTEN_MS / DAY_MS).toInt()

    /** [fileId]'s tags as the song at [path], for the player, the Now bar and the notification. */
    private fun tagged(path: String, fileId: String, size: Long) {
        val song = campSongs[fileId] ?: _incoming.value[fileId]?.song ?: CardSong("", null, null, 0)
        _arriving.update { it + (path to Song(SongRef(path), song.title, song.artist, song.album, null, song.durationMs, null, null, null, null, "", null, null, size, null)) }
    }

    /** [row] is an earlier Camp's to take back, its end still to come ([ended]): its temporary copy, or a friend's card it holds not under way. */
    private fun endPending(row: IncomingFile, live: Long) = (row.temporary || row.card?.let { it.stage !in UNDER_WAY } == true) && campOf[row.fileId]?.let { it < live } == true

    /** Whether the live Camp holds [fileId]'s part: its claim read before the Camp's number, as both only rise (council r8f). */
    private fun campLive(fileId: String): Boolean {
        val claim = campOf[fileId] ?: -1
        return claim == camps.load()
    }

    /**
     * A song saved, or one only streaming (a full disk: its window starts where the player reads), as soon as it plays at
     * all ([playable]); one arriving once its records from just before [fromMs] to [READY_AHEAD_MS] on are here
     * ([campRecords]), fetched from there first meanwhile; without [FilePhone.playsArriving] once it is all here.
     */
    override fun ready(hash: String, fromMs: Long, lengthMs: Long): Boolean {
        // None an earlier Camp's end takes back, as [playable] (c5 r11).
        val live = camps.load()
        val arrival = _incoming.value.values.firstNotNullOfOrNull { entry -> arrivals[entry.fileId]?.takeIf { phone.playsArriving && entry.file.hash == hash && entry.stage != FileStage.SAVED && !endPending(entry, live) } }
            ?: return playable(hash) != null
        return arrival.readyAt(campRecords(fromMs, lengthMs, arrival.records))
    }

    /**
     * The Camp moved past the song of [hash]: a full disk's window lets it go, acknowledged once every record came. No one
     * finds it from then ([source], [playable]) and its fetch and readers stop at once; the window closes after that on
     * [io], off the caller's thread (the follower's step, on the main one; cs2 item 3), so nothing reads it after.
     */
    override fun played(hash: String) {
        streams.entries.filter { it.value.first.hash == hash }.forEach { (fileId, stream) ->
            // Let go once: the follower's and the Camp's end may both come for it.
            synchronized(streamLock) {
                streams.remove(fileId) ?: return@forEach
                _streaming.update { it - fileId }
            }
            _arriving.update { it - "$SCHEME://$fileId" }
            // Its fetch stops too.
            stream.second.failed = true
            scope.launch(io) {
                stream.second.close()
                // Never a token a row still holds: a friend's card's, which it may still need (c5).
                if (!stream.second.complete) return@launch
                var dropped: OwedAck? = null
                change { book ->
                    dropped = stream.first.token?.takeIf { token -> book.incoming.none { it.file.token == token || it.card?.file?.token == token } }?.let { OwedAck(fileId, it, stream.first.expiresAt) }
                    book.copy(owed = book.owed.owing(listOfNotNull(dropped)))
                } ?: return@launch
                giveBack(listOfNotNull(dropped))
            }
        }
    }

    /**
     * Save on the Camp song [fileId]'s temporary copy (fx14): kept as Keep would have, into the kjb folder, at once when it
     * is here, else when its download lands ([finish]). Not saved when it is no temporary copy, or could not be saved. One
     * here hands its lyrics on (4.3), or goes to the usual lookup, once kept and off Save's wait, as it may take a while. With the same audio on this phone already nothing is saved: Save acts on this phone's copy, while the Camp
     * reads theirs on till it ends ([source], council P1); with another
     * version of the song here Save asks first, and Get it ([other]) saves theirs too (u6). Keep on a friend's Listen first
     * copy ([IncomingFile.listen]) is the same, its copy in the listen folder let go once kept or found here; it counts from the
     * tap, before the wait for another song's save, and one cut short or not saved is gone on with at each [resume].
     */
    override suspend fun keep(fileId: String, other: Boolean): KeepAnswer {
        change { it.toKeep(setOf(fileId)) }
        return keep(fileId, other, asked = false)
    }

    /** [asked]: only while it is marked. Asking about another version takes the mark off; a song in a list is marked again ([keepListed]). */
    private suspend fun keep(fileId: String, other: Boolean, asked: Boolean): KeepAnswer {
        var dropped: OwedAck? = null
        val answer = landing.withLock {
            // A Listen first copy only while it is here: one gone (its days, or its file) is kept no more.
            val entry = book()?.incoming?.firstOrNull { it.fileId == fileId && (it.temporary || it.stage == FileStage.SAVED && it.saved?.let(phone::isFile) == true) } ?: return@withLock KeepAnswer.NOT_SAVED
            // Kept already, by a Keep this one waited for.
            if (!entry.temporary && !entry.listen) return@withLock KeepAnswer.HAD
            if (asked && !entry.yes) return@withLock KeepAnswer.NOT_SAVED
            // A library not read says nothing of a copy here, as in [finish] (council): not saved now, so no check undoes it later.
            if (phone.songs() == null) return@withLock KeepAnswer.NOT_READ
            // Copied into the library by a Keep stopped before the book said so: that copy, never a second, as [finish] does.
            val landed = entry.keeping?.takeIf { phone.hash(it, entry.file.size) == entry.file.hash }
            val copy = if (landed != null) null else alreadyHere(entry.song, entry.file)
            if (copy != null && copy.path == null && !other) {
                if (entry.listen) change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == fileId) it.copy(yes = false) else it }) }
                return@withLock KeepAnswer.OTHER_COPY
            }
            val here = entry.stage == FileStage.SAVED
            // The card's token goes in the slot, acked after the write; the row's own first, so the slot never drops an owed one (c5).
            // The slot takes the card as the book has it then: one sent again during the save gives its own token, and the row's
            // own, unless acked here first, is owed.
            val preAcked = entry.file.token?.takeIf { token -> entry.card?.file?.token?.let { here && it != token } == true }
            if (preAcked != null && !server.ackFile(fileId, preAcked)) return@withLock KeepAnswer.NOT_SAVED
            var given: String? = null
            // One still coming with the same audio here lands as kept, and [finish] finds that copy then.
            val saved = when {
                !here -> entry.saved
                copy?.path != null -> copy.path
                // Written down whole once the copy is there (Grok review, u6, c5): not written, it goes, and Save again is one copy. Never
                // stopped half way by the activity's scope going (council): the lyrics are handed on after it, below. A Listen first
                // copy stays one till then, the name written down first and taken again by the next Keep.
                else -> entry.saved?.let { aside ->
                    val kept: suspend (String) -> Boolean = { path ->
                        change { book ->
                            book.copy(
                                incoming = book.incoming.map {
                                    if (it.fileId != fileId) return@map it
                                    given = it.card?.file?.token?.takeIf { token -> token != it.file.token }
                                    dropped = it.file.token?.takeIf { token -> given != null && token != preAcked }?.let { token -> OwedAck(fileId, token, it.file.expiresAt) }
                                    it.copy(temporary = false, listen = false, landed = 0, keeping = null, saved = path, lyrics = null, had = false, friendId = it.card?.friendId ?: it.friendId, card = null, file = it.file.copy(token = given ?: it.file.token))
                                },
                                owed = book.owed.owing(listOfNotNull(dropped)),
                                leaving = if (entry.listen) book.leaving + nameOf(entry) else book.leaving,
                            )
                        } != null
                    }
                    withContext(NonCancellable) {
                        if (landed != null) {
                            landed.takeIf { kept(it) }?.also { phone.scan(it) }
                        } else {
                            phone.save(
                                aside.toPath(), entry.song, entry.file.ext, at = entry.keeping,
                                chosen = { path -> !entry.listen || change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == fileId) it.copy(keeping = path) else it }) } != null },
                                moved = kept,
                            )
                        }
                    }
                } ?: return@withLock KeepAnswer.NOT_SAVED
            }
            // Not kept: still the temporary copy, its file too (Grok review). One still coming keeps the yes to theirs, so it
            // lands kept ([finish], c5).
            if (!here || copy?.path != null) {
                change { book ->
                    book.copy(
                        incoming = book.incoming.map {
                            if (it.fileId != fileId) return@map it
                            given = it.card?.file?.token?.takeIf { token -> here && token != it.file.token }
                            dropped = it.file.token?.takeIf { token -> given != null && token != preAcked }?.let { token -> OwedAck(fileId, token, it.file.expiresAt) }
                            it.copy(
                                temporary = false, listen = false, landed = 0, keeping = null, saved = saved, lyrics = it.lyrics.takeUnless { here }, had = here, yes = it.yes || other, file = it.file.copy(token = given ?: it.file.token),
                                friendId = if (here) it.card?.friendId ?: it.friendId else it.friendId, card = if (here) null else it.card?.let { held -> held.copy(stage = FileStage.WAITING, yes = held.yes || other) },
                            )
                        },
                        owed = book.owed.owing(listOfNotNull(dropped)),
                        leaving = if (entry.listen) book.leaving + nameOf(entry) else book.leaving,
                    )
                } ?: return@withLock KeepAnswer.NOT_SAVED
            }
            // With no answer it stays in the slot: its job acks it ([receive]'s SAVED), queued now or at the next start ([resume]).
            given?.let { token -> if (server.ackFile(fileId, token)) slotCleared(fileId, token) else phone.receiveLater(fileId, false) }
            // Their lyrics, else the usual lookup, once it is written down kept (council): none beside a copy that went.
            if (here && copy?.path == null) saved?.let { scope.launch { phone.lyrics(it, entry.song, entry.lyrics) } }
            withContext(NonCancellable) {
                if (entry.listen) {
                    // Any empty name a Keep stopped before took, now that this phone's own copy is found.
                    if (copy?.path != null) entry.keeping?.let { phone.letGo(it) }
                    clear()
                } else if (here && copy?.path == null) {
                    // The same audio here: the temporary copy stays till the Camp ends, as it may still read it ([source], council P1).
                    withContext(Dispatchers.IO) { entry.saved?.let { temporary -> listOfNotNull(temporary, LrcFormat.sidecarPath(temporary)).forEach { delete(it.toPath()) } } }
                }
            }
            if (copy?.path != null) KeepAnswer.HAD else KeepAnswer.SAVED
        }
        // The row's own given back outside the landing, as [ended]: an ack with no answer holds up no landing or Save meanwhile.
        giveBack(listOfNotNull(dropped))
        return answer
    }

    /**
     * The Camp ended, or this phone left it ([Camp] calls it): every song streamed through a window goes, and every
     * temporary copy (fx14) this Camp or an earlier one holds by its claim, its download stopped; one a later Camp claimed
     * stays for that Camp's end (council r8f).
     */
    override fun ended() {
        // This Camp's number, the next Camp's from now on: its end takes back only what no later Camp holds (council r8f).
        val camp = camps.fetchAndIncrement()
        streams.values.map { it.first.hash }.forEach(::played)
        // The Camp's lyrics waiting for a fetch go too: a friend's, never kept past their Camp (Grok review).
        campLyrics.clear()
        // After any landing or Save under way (Grok review), and after the last end (Grok r11): none is left half done in the
        // folder, nor a card put back over a newer Camp's copy.
        val last = ending
        ending = scope.launch {
            last?.join()
            val how = phone.receivedSongs()
            var dropped = emptyList<OwedAck>()
            landing.withLock {
                // A friend's card that wants its file now (c5), or comes now ([afterCamp]): the download goes on as that card's
                // own, from the records here; the others stop. A card whose file ended while the Camp held it says so (c5). The
                // Camp's own token given back, never the one its card still needs (c5). All from the book as it is then, as
                // [start] reads it, of the rows this Camp or an earlier one held; not written, nothing stops and nothing is given back.
                var cards = emptySet<String>()
                var stopped = emptyList<String>()
                val after = change { book ->
                    // Each claim read once: a row is this end's whole or not at all.
                    val mine = book.incoming.filter { (campOf[it.fileId] ?: -1) <= camp }
                    val owned = mine.mapTo(HashSet()) { it.fileId }
                    cards = mine.mapNotNullTo(HashSet()) { it.card?.fileId }
                    dropped = campTokens(mine)
                    val next = afterCamp(book.incoming, how) { it.fileId in owned }
                    val goesOn = next.filter { it.stage in UNDER_WAY }.mapTo(HashSet()) { it.fileId }
                    stopped = mine.filter { (it.temporary || it.card != null) && it.fileId !in goesOn }.map { it.fileId }
                    book.copy(incoming = next.map { if ((it.stage == FileStage.HELD || it.stage == FileStage.OTHER_COPY) && it.file.expiresAt <= clock() && it.fileId in cards) it.copy(stage = FileStage.EXPIRED) else it }, owed = book.owed.owing(dropped), sent = book.sent.map { if ((campOf[it.fileId] ?: -1) <= camp) it.copy(forCamp = false) else it })
                } ?: return@launch
                stopped.forEach { fileId ->
                    arrivals.remove(fileId)?.let { arrival ->
                        arrival.failed = true
                        arrival.delete()
                    }
                }
                // Nor played as arriving from now on: their tags go with them.
                _arriving.update { arriving -> arriving - stopped.mapTo(HashSet()) { "$SCHEME://$it" } }
                after.incoming.filter { it.stage in UNDER_WAY && it.fileId in cards }.forEach { phone.receiveLater(it.fileId, phone.wifiOnly()) }
                withContext(Dispatchers.IO) { fileSystem.listOrNull(temporaryDir).orEmpty().filter { (campOf[it.name.substringBefore('.')] ?: -1) <= camp }.forEach(::delete) }
            }
            // Outside the landing: an ack with no answer holds up no landing or Save meanwhile.
            giveBack(dropped)
        }
    }

    /**
     * [incoming] once a Camp is over: each friend's card it held as it was ([IncomingFile.card]), its temporary copies gone
     * (fx14, c5); the rows a later Camp holds (not [owned]) as they are. One left on the server comes now when asked for, or
     * unless "Songs friends send me" is on Ask before downloading ([how]), changed while the Camp held it too, when this phone
     * plays it: for the library, on Listen first too, as KJB 4.6.0 may have left it there, and no song from then ever goes.
     */
    private fun afterCamp(incoming: List<IncomingFile>, how: ReceivedSongs, owned: (IncomingFile) -> Boolean = { true }): List<IncomingFile> = incoming.mapNotNull { row ->
        if (!owned(row)) return@mapNotNull row
        row.card?.let { card ->
            when {
                // Saved by a landing KJB stopped before the book said so: the card's own download now, which [finish] ends (c5).
                row.stage in UNDER_WAY && row.saved != null && !row.temporary -> card.copy(stage = row.stage, saved = row.saved, listen = false)
                card.stage == FileStage.HELD && (card.yes || how != ReceivedSongs.ASK_FIRST) && phone.plays(card.file.ext) && card.file.expiresAt > clock() -> card.copy(stage = FileStage.WAITING)
                else -> card
            }
        } ?: row.takeUnless { it.temporary }
    }

    /** The Camp's own token of each row holding a friend's card, never the one that card still needs (c5). */
    private fun campTokens(rows: List<IncomingFile>): List<OwedAck> = rows.filter { row -> row.card?.let { it.file.token != row.file.token } == true }.mapNotNull { row -> row.file.token?.let { OwedAck(row.fileId, it, row.file.expiresAt) } }

    /**
     * [acks] sent, each off the book once answered: one for a file ended or a token acked before answers so too (files.ts ackFile,
     * ack.ts). One past its file's end, or that a row or a card holds again, goes off the book unsent (c5); one a stream holds
     * stays on it unsent, as the book is a stream's token's only record once KJB is gone: sent as that stream ends whole
     * ([played]), else, its replay cut short, at the next resume or start.
     * Known window (queued, server side): a replay granting the same token after the check and before the ack lands a download
     * under an acked token, as files.ts grantFile answers GRANTED for a token it holds and keeps its ackedAt.
     */
    private suspend fun giveBack(acks: List<OwedAck>) {
        acks.forEach { ack ->
            var send = false
            change { book ->
                val held = book.incoming.any { it.fileId == ack.fileId && (it.file.token == ack.token || it.card?.file?.token == ack.token) }
                val live = ack.expiresAt > clock()
                send = live && !held && streams[ack.fileId]?.first?.token != ack.token
                if (live && !held) book else book.copy(owed = book.owed.takenBack(ack.fileId, ack.token))
            }
            if (send && server.ackFile(ack.fileId, ack.token)) change { book -> book.copy(owed = book.owed.takenBack(ack.fileId, ack.token)) }
        }
    }

    /** The song file [fileId] as the player reads it: arriving, or saved; null for none. */
    fun source(fileId: String): RecordSource? {
        streams[fileId]?.let { return it.second }
        arrivals[fileId]?.let { arrival ->
            // One whose run stopped (a stalled upload, c5) goes on as the Camp reads it, not at its job's backoff (council).
            if (!arrival.complete && pulling[fileId]?.isLocked != true) scope.launch { receive(fileId, null) }
            return arrival
        }
        val entry = _incoming.value[fileId] ?: return null
        return when (entry.stage) {
            FileStage.SAVED -> whole(entry)?.let { phone.arrival(it, entry.file.size, keep = true, waitMs = waitMs, whole = true) }
            FileStage.WAITING, FileStage.RECEIVING -> arrival(entry).also { scope.launch { receive(fileId, null) } }
            else -> null
        }
    }

    /**
     * The file of the song at [path], a `kjbfile://` one of [playable]'s, for a player that opens whole files alone: the Camp's
     * copy, else where Save put it since, as the book names it; null for one not all here, or gone. It may go at the Camp's end
     * ([ended]): the phone's player goes on with the file it has open, a TV has it opened again for each part it asks for.
     */
    fun file(path: String): String? = _incoming.value[path.substringAfter("$SCHEME://", "")]?.takeIf { it.stage == FileStage.SAVED }?.let(::whole)?.takeIf(phone::isFile)

    /**
     * The file a saved [entry] is read from. Theirs kept for the Camp beside this phone's copy of it (council P1): read at their
     * offsets, never this phone's file, also once the Camp is over (Grok review). A Listen first copy kept or found here stays
     * the one read till it goes ([clear]).
     */
    private fun whole(entry: IncomingFile): String? = listOf(temporaryDir, listenDir).map { (it / nameOf(entry)).toString() }.firstOrNull(phone::isFile) ?: entry.saved?.takeUnless { entry.had }

    /** A download under way set to [stage]: never a friend's card a Camp end put back meanwhile ([ended], c5). */
    private suspend fun stage(fileId: String, stage: FileStage) {
        change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == fileId && it.stage in UNDER_WAY) it.copy(stage = stage) else it }) }
    }

    /** The book's song files received set to [incoming], written as a download's change writes them: for tests. */
    suspend fun putIncoming(incoming: List<IncomingFile>) {
        checkNotNull(change { it.copy(incoming = incoming) }) { "song files: the book was not written" }
    }

    /** A full disk's Camp songs ([streaming]) set to [streams], as a fetch sets them: for tests. */
    fun putStreaming(streams: Map<String, String>) {
        _streaming.value = streams
    }

    /** The book; null while it cannot be read (fx17): never an empty one, so each caller says what it does then. */
    private suspend fun book(): FileBook? = lock.withLock { loaded() }

    /**
     * Reads the book till it can be read, then takes in the messages [unheard] till then, in order, and goes on with the start
     * that could not read it ([start]), or with what is under way ([resume]). One at a time ([reader]). Holding [lock].
     */
    private fun readAgain() {
        if (reader?.isActive == true) return
        reader = scope.launch {
            var tries = 0
            // At once when another's read worked.
            while (book() == null) withTimeoutOrNull(retryMs[minOf(tries++, retryMs.lastIndex)]) { wasRead.await() }
            while (true) {
                // Off the list only once taken in, so one that comes meanwhile stays behind it.
                val (friend, message) = lock.withLock { unheard.firstOrNull() } ?: break
                try {
                    take(friend, message)
                } catch (e: Throwable) {
                    // An Error too: the ones behind it are nowhere but here.
                    currentCoroutineContext().ensureActive()
                    log("song files: a message kept waiting failed (${e::class.simpleName})")
                } finally {
                    lock.withLock { unheard.removeFirst() }
                }
            }
            if (lock.withLock { unstarted }) start() else resume()
        }
    }

    /** [token] off [fileId]'s kept row once its ack went, unless another took its place meanwhile. */
    private suspend fun slotCleared(fileId: String, token: String) = change { book -> book.copy(incoming = book.incoming.map { if (it.fileId == fileId && it.stage == FileStage.SAVED && it.file.token == token) it.copy(file = it.file.copy(token = null)) else it }) }

    /**
     * Changes the book and writes it whole, aside then moved over; the flows see it once written. Null when it could not be
     * written (a full disk): the book stays as the disk has it, never ahead of it, and the caller hears so (fx17).
     */
    private suspend fun change(change: (FileBook) -> FileBook): FileBook? = withContext(NonCancellable) {
        lock.withLock {
            val next = change(loaded() ?: return@withLock null)
            if (next == kept) return@withLock next
            if (!withContext(Dispatchers.IO) { written(next) }) return@withLock null
            next.also(::show)
        }
    }

    /** [next] written whole, aside then moved over the book; false when it could not be. On an IO thread, holding [lock]. */
    private fun written(next: FileBook): Boolean {
        val aside = "$book.new".toPath()
        return try {
            book.parent?.let(fileSystem::createDirectories)
            // On storage before the move: a power cut after it must not leave an empty file.
            writeSynced(fileSystem, aside, JSON.encodeToString(FileBook.serializer(), next).encodeToByteArray())
            fileSystem.atomicMove(aside, book)
            true
        } catch (e: IOException) {
            delete(aside)
            log("song files: not written (${e::class.simpleName})")
            false
        }
    }

    /**
     * The book, read once: empty only when there is none. Null while it cannot be read (an I/O error, its folder out of
     * reach): read again till it can be ([readAgain]), never written over, its parts kept (fx17). One that is no book at all is
     * first copied beside it as `huddle-files-corrupt-<epochMillis>.json` ([keepCopy]), then started over on the disk;
     * null when either could not be written. Holding [lock]: Okio looks whether the copy's name is taken and then makes it,
     * two steps that no one comes between, as only this process writes here and only under [lock].
     */
    private suspend fun loaded(): FileBook? = kept ?: withContext(Dispatchers.IO) {
        try {
            val bytes = readBook(book) ?: return@withContext FileBook()
            try {
                JSON.decodeFromString(FileBook.serializer(), bytes.decodeToString()).let { it.copy(incoming = it.incoming.map(::listening)) }
            } catch (_: IllegalArgumentException) {
                // A SerializationException is one too. On storage before the book starts over.
                keepCopy(fileSystem, checkNotNull(book.parent), "huddle-files", bytes, clock, log)
                // On the disk at once (Grok review): never an empty book in memory over a file still unreadable.
                FileBook().takeIf(::written)
            }
        } catch (e: IOException) {
            if (reader?.isActive != true) log("song files: unreadable (${e::class.simpleName}), left as it is")
            null
        }
    }.also { if (it == null) readAgain() else show(it) }

    /**
     * A saved [row] whose file is the listen folder's is a Listen first copy: at this run's listen folder, as iOS moves the
     * app's folders with an update. One without its mark was written again by a KJB from before (4.6.0), to which it was a song
     * saved: it is to be kept ([resume]), its days never counted anew.
     */
    private fun listening(row: IncomingFile): IncomingFile =
        if (row.stage == FileStage.SAVED && !row.temporary && row.saved?.endsWith("/${listenDir.name}/${nameOf(row)}") == true) row.copy(listen = true, yes = row.yes || !row.listen, saved = (listenDir / nameOf(row)).toString()) else row

    private fun show(book: FileBook) {
        val before = kept?.incoming.orEmpty().associateBy { it.fileId }
        kept = book
        wasRead.complete(Unit)
        // A song under way says what is here on disk, whatever this write was (Grok review): the book keeps no count.
        _incoming.value = book.incoming.associate { entry -> entry.fileId to (arrivals[entry.fileId]?.takeIf { entry.stage in UNDER_WAY }?.let { entry.copy(got = maxOf(entry.got, it.count)) } ?: entry) }
        // Saved again, a song is on its card at once, not only after its next look.
        gone.update { ids -> ids.filterTo(HashSet()) { _incoming.value[it]?.stage == FileStage.SAVED } }
        // A saved row looked for on disk now, so [playable] has its answer when asked: a new one, or one not there last time
        // and written now (saved again, council), never on each write of another row (Grok review).
        val rows = book.incoming.mapTo(HashSet()) { it.fileId }
        looked.keys.filter { it !in rows }.forEach(looked::remove)
        // A friend's song plays on by its card's address in the queue it was played in, kept since or not, after KJB starts again too.
        book.incoming.filter { it.stage == FileStage.SAVED && !it.temporary && it.friendId != null }.forEach { tagged("$SCHEME://${it.fileId}", it.fileId, it.file.size) }
        book.incoming.filter { it.stage == FileStage.SAVED && looked[it.fileId]?.let { last -> last.saved != it.saved || !last.there && before[it.fileId] != it } != false }.forEach(::look)
        _asks.value = book.asks
        _wants.value = book.wants
        sentFiles.value = book.sent
    }

    /** [part] moved to [folder], a Camp's temporary copies' or the Listen first ones', over one there: its path there. */
    private fun moveAside(part: Path, folder: Path): Path = (folder / part.name).also {
        fileSystem.createDirectories(folder)
        fileSystem.atomicMove(part, it)
    }

    /** [moveAside] undone, its landing not written down; one that cannot be is fetched again after KJB's next start. */
    private fun moveBack(part: Path, folder: Path) {
        try {
            fileSystem.createDirectories(dir)
            fileSystem.atomicMove(folder / part.name, part)
        } catch (e: IOException) {
            log("song file: a part not put back (${e::class.simpleName})")
        }
    }

    /** [path] deleted, as File.delete does: one that cannot be stays, till the next [start] at the latest. */
    private fun delete(path: Path) {
        try {
            fileSystem.delete(path, mustExist = false)
        } catch (_: IOException) {
            // Tried again then.
        }
    }

    private fun newId(): String = HuddleCrypto.encode(ByteArray(KEY_BYTES).also(random::nextBytes))

    companion object {
        /**
         * Whether the song at [path] is in the kjb folder: the user's own music folder named "kjb", in any case, at any
         * depth (item 139). Of two copies of a song, its copy wins (item 105).
         */
        fun inKjbFolder(path: String): Boolean = songInKjbFolder(path)

        /** The scheme a song arriving plays by: `kjbfile://<fileId>` ([source]). */
        const val SCHEME: String = SONG_FILE_SCHEME

        /** The waits before a part's or a range's tries again (spec 3.3). */
        private val RETRY_MS: List<Long> = listOf(2_000, 10_000, 30_000)

        /** How long the player waits for a record before Media3 tries again (spec 3.5). */
        private const val WAIT_MS: Long = 10_000

        /** A part not uploaded yet is asked for again after this (spec 3.2). */
        private const val MISSING_PART_MS: Long = 2_000

        /** A kept song waits this long for parts not uploaded yet, none coming (c5): then its job tries again later. */
        private const val STALLED_MS: Long = 2 * 60_000

        /** A kept Camp song whose upload brought none of it for this long ends, however many runs tried (council, Grok review). */
        private const val STALL_END_MS: Long = 30 * 60_000

        /** How long a song file's entry stays after it ended: Ask again still finds the song. */
        const val KEEP_MS: Long = 30L * 24 * 60 * 60_000

        /** How long a Listen first copy stays after it came, unless kept ("Goes away in 7 days"). */
        const val LISTEN_MS: Long = 7L * 24 * 60 * 60_000

        private const val DAY_MS: Long = 24L * 60 * 60_000

        /** A file on request goes up after this with no answer (u6): its card is there, the friend may be offline. */
        private const val ASK_MS: Long = 3 * 60_000

        /** A look at a saved song's file holds this long ([playable]): a file deleted is not here a few seconds on (c5). */
        private const val LOOK_MS: Long = 2_000

        /** A file sent is granted again only with this much of it left; else a new one. */
        private const val REUSE_MS: Long = 60 * 60_000

        /** A song of this phone that may be a friend's file under other tags (u6): its format, and a length this close. */
        private const val SAME_LENGTH_MS: Long = 250

        /** The most such songs read to tell (u6): each costs a whole read. */
        private const val SAME_LENGTH_MAX = 8

        /** The runs a song all here is tried to be saved in, All files access given (c5): then it failed. */
        const val SAVE_TRIES = 5

        private const val KEY_BYTES = 32
        private const val PARALLEL_PARTS = 3
        private const val DONE_ROUNDS = 4
        private const val REFUSALS = 3
        private const val OK = 200
        private const val PARTIAL = 206
        private const val NOT_FOUND = 404
        private val CLIENT_ERRORS = 400..499

        /** No HTTP status: a part's bytes are not the ones first sealed under its nonces (fx17). */
        private const val CHANGED = -1
        private val UNDER_WAY = setOf(FileStage.WAITING, FileStage.RECEIVING)

        /** The most messages of one friend's that wait for the book: a page of the server's inbox. */
        private const val UNHEARD_MAX = 100
        private val EXT = Regex("[a-z0-9]{1,8}")
        private val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
