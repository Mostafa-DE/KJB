@file:kotlin.jvm.JvmName("SongFilesShared")

package app.lyrify.huddle

import app.lyrify.library.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import okio.Buffer
import okio.FileSystem
import okio.HashingSink
import okio.Path
import okio.blackholeSink

/** The scheme a song arriving plays by: `kjbfile://<fileId>` (SongFiles.source). */
const val SONG_FILE_SCHEME: String = "kjbfile"

/**
 * A song file's sealed form (spec 3.1): the song in records of [RECORD_BYTES], each sealed with AES-256-GCM under the
 * file's own key, its nonce the record's index (12 bytes, big-endian) and its AAD `"kjb-file-1" || index (8 bytes) ||
 * last (1 byte)`. A record opens only with that key, at its own place, as the last record or not: a part tampered with,
 * records swapped, or the file cut short never opens. [PART_RECORDS] records make a part, one object in the bucket.
 */
object FileSeal {
    const val RECORD_BYTES: Int = 65_536
    /** A record sealed: its text and GCM's 16-byte tag. */
    const val SEALED_RECORD_BYTES: Int = RECORD_BYTES + 16
    const val PART_RECORDS: Int = 16

    /** The records a song of [size] bytes takes. */
    fun records(size: Long): Int = ((size + RECORD_BYTES - 1) / RECORD_BYTES).toInt()

    /** [plain], record [index] of the song, sealed with [key]; [last] for the song's last record. */
    fun seal(key: ByteArray, index: Int, last: Boolean, plain: ByteArray): ByteArray = RecordCipher.seal(key, nonce(index), aad(index, last), plain)

    /** Record [index] opened from [sealed]; null when it is not that record of the file sealed with [key]. */
    fun open(key: ByteArray, index: Int, last: Boolean, sealed: ByteArray): ByteArray? = RecordCipher.open(key, nonce(index), aad(index, last), sealed)

    /** Record [index]'s length before sealing, in a song of [size] bytes. */
    fun length(size: Long, index: Int): Int = minOf(RECORD_BYTES.toLong(), size - index.toLong() * RECORD_BYTES).toInt()

    /** Where record [index] starts in its part, sealed. */
    fun offset(index: Int): Long = (index % PART_RECORDS).toLong() * SEALED_RECORD_BYTES

    private fun nonce(index: Int): ByteArray = ByteArray(NONCE_BYTES - Long.SIZE_BYTES) + bigEndian(index.toLong())

    private fun aad(index: Int, last: Boolean): ByteArray = AAD + bigEndian(index.toLong()) + byteArrayOf(if (last) 1 else 0)

    private fun bigEndian(value: Long): ByteArray = ByteArray(Long.SIZE_BYTES) { (value shr (Long.SIZE_BITS - Byte.SIZE_BITS * (it + 1))).toByte() }

    private const val NONCE_BYTES = 12
    private val AAD = "kjb-file-1".encodeToByteArray()
}

/** AES-256-GCM with a 128-bit tag, one [FileSeal] record at a time: JCA on Android, cryptography-kotlin on the iPhone. */
expect object RecordCipher {
    fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray

    /** Null when [sealed] does not open with [key], [nonce] and [aad]. */
    fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray?
}

/** A song's bytes from [offset], filling [into] whole; throws IOException when they cannot be read. */
fun interface SongBytes {
    fun read(offset: Long, into: ByteArray)
}

/** Part [part] of a song of [size] bytes read through [song]: the SHA-256 of its plain bytes, and each record sealed with [key]. */
fun sealPart(song: SongBytes, key: ByteArray, size: Long, part: Int): Pair<String, ByteArray> {
    val records = FileSeal.records(size)
    val first = part * FileSeal.PART_RECORDS
    val last = minOf(records, first + FileSeal.PART_RECORDS) - 1
    val sealed = Buffer()
    val digest = HashingSink.sha256(blackholeSink())
    for (record in first..last) {
        val plain = ByteArray(FileSeal.length(size, record))
        song.read(record.toLong() * FileSeal.RECORD_BYTES, plain)
        digest.write(Buffer().write(plain), plain.size.toLong())
        sealed.write(FileSeal.seal(key, record, record == records - 1, plain))
    }
    return HuddleCrypto.encode(digest.hash.toByteArray()) to sealed.readByteArray()
}

/**
 * Writes down in [map] which records of a part are [here], a byte each, once [syncPart] put the part itself on storage: the
 * map never promises a record that a power cut took. Neither when the part cannot be synced.
 */
fun keepRecords(fileSystem: FileSystem, map: Path, here: BooleanArray, syncPart: () -> Unit) {
    syncPart()
    fileSystem.write(map) { write(ByteArray(here.size) { if (here[it]) 1 else 0 }) }
}

/** The name of the kjb folder, the user's own music folder (item 139), in any case. */
const val KJB_FOLDER: String = "kjb"

/**
 * Whether the song at [path] is in the kjb folder, at any depth (item 139). Of two copies of a song, its copy wins
 * (item 105).
 */
fun songInKjbFolder(path: String): Boolean = path.split('/').dropLast(1).any { it.equals(KJB_FOLDER, ignoreCase = true) }

/** A friend a file goes to: the mailbox you send them messages in, and their own [token] for it. */
data class FileRecipient(val mailbox: String, val token: String)

/** What `files/create` answered. */
sealed interface FileMade {
    /** The server's id for the file, its parts and end, and a PUT link for each part, in order. */
    data class Made(val file: String, val parts: Int, val expiresAt: Long, val urls: List<String>) : FileMade

    /** The server's no, with its error code: too large, a daily amount used up, the bucket full. */
    data class Refused(val error: String?) : FileMade

    data object NoAnswer : FileMade
}

/** What `files/grant` answered: granted, the file gone, or its 9 recipients all taken. */
enum class FileGrant { GRANTED, GONE, FULL, NO_ANSWER }

/** What `files/done` answered. */
sealed interface FileDone {
    data object Complete : FileDone

    /** The [parts] the bucket lacks, each with a new PUT link. */
    data class Missing(val parts: List<Int>, val urls: List<String>) : FileDone

    data object Gone : FileDone

    data object NoAnswer : FileDone
}

/** What `files/download` answered. */
sealed interface FileLinks {
    /** A GET link per part; [complete] once the owner's upload is done (a part may still be on its way before). */
    data class Ready(val size: Long, val parts: Int, val expiresAt: Long, val complete: Boolean, val urls: List<String>) : FileLinks

    /** Ended, expired, or never this token's. */
    data object Gone : FileLinks

    data object NoAnswer : FileLinks
}

/** Huddle's server's song file routes (huddle-server/API.md "Song files"). Never throws. */
interface FileServer {
    suspend fun createFile(owner: String, size: Long, recipients: List<FileRecipient>): FileMade

    suspend fun grantFile(owner: String, file: String, recipient: FileRecipient): FileGrant

    suspend fun doneFile(owner: String, file: String): FileDone

    suspend fun downloadFile(file: String, token: String): FileLinks

    suspend fun ackFile(file: String, token: String): Boolean

    suspend fun deleteFile(owner: String, file: String): Boolean
}

/**
 * A friend's song file as the screens ask for it: [SongFiles], or [NoSongFiles] in a test.
 * It grows with the screens that read it (U2c part 2).
 */
interface SongFilesPort {
    /** "Get <name>'s copy": asks [friendId]'s phone for its copy of [song]; false when that did not go. */
    suspend fun getCopy(friendId: String, song: CardSong): Boolean

    /** Download or Get it, for the file [fileId] left on the server or another version of a song here. */
    suspend fun download(fileId: String)

    /** "Ask <name> to send it again" for the expired file [fileId]; false when that did not go. */
    suspend fun askAgain(fileId: String): Boolean

    /** Whether a saved song's copy at [path] is still on the disk. */
    suspend fun onDisk(path: String): Boolean

    /** Friends' files by id, as their cards say them (a kept postcard's file words). */
    val cards: StateFlow<Map<String, IncomingFile>>

    /** Song files received, by id: where each file stands, a Camp's copy of a friend's file too. */
    val incoming: StateFlow<Map<String, IncomingFile>>

    /** Whether this phone plays a song still arriving, so that a full disk stops none of a Camp's; the iPhone plays whole files alone. */
    val playsArriving: Boolean get() = true

    /** A full disk's Camp songs: their audio's hash by file id, while they only play, never saved (fx12). */
    val streaming: StateFlow<Map<String, String>>

    /** Save on the Camp song [fileId]'s temporary copy (fx14), and Keep on a friend's Listen first copy; Get it ([other]) saves it beside another version here (u6). */
    suspend fun keep(fileId: String, other: Boolean = false): KeepAnswer

    /** The friend's Listen first copy [file] as its card plays it (`kjbfile://<fileId>`): its own, never another card's; null once it is gone. */
    fun listen(file: IncomingFile): Song?

    /** The days the Listen first copy [file] stays yet unless kept, 1 at least; all of them till they are counted. */
    fun daysLeft(file: IncomingFile): Int

    /** The addresses of the songs in the queue playing and the kept queues: a Listen first copy there stays. Null while they are not read. */
    val queued: StateFlow<Set<String>?>

    /** Send to a friend's "Send the song file too": [song]'s file to [friendIds] with the card's [note]. */
    suspend fun send(song: Song, friendIds: List<String>, note: String?): SendAnswer

    /** No thanks to the friend's file [fileId] with another version of its song here (u6); false when that did not go. */
    suspend fun decline(fileId: String): Boolean

    /** "Get <name>'s copy" asks waiting on a friend's phone ([Want]). */
    val wants: StateFlow<List<Want>>

    /** Friends' asks to send a song again, the oldest first. */
    val asks: StateFlow<List<ResendAsk>>

    /**
     * Whether [ask]'s song is on this phone: a RESEND's as it was sent, a want's as the card names it. True: its Send can go.
     * Null while the library cannot be read, which says nothing either way (fx16), and for one here whose file never goes.
     */
    suspend fun canSend(ask: ResendAsk): Boolean?

    /** Sends [ask]'s song to its friend; the ask goes. Null when it was answered already, so nothing is said. */
    suspend fun sendAgain(ask: ResendAsk): Boolean?

    /** Not now: [ask] goes, its friend told first. False, the ask kept, when that could not reach them. */
    suspend fun dismiss(ask: ResendAsk): Boolean
}

/** No friend's song files: nothing goes, nothing comes. */
object NoSongFiles : SongFilesPort {
    override suspend fun getCopy(friendId: String, song: CardSong): Boolean = false

    override suspend fun download(fileId: String) = Unit

    override suspend fun askAgain(fileId: String): Boolean = false

    override suspend fun onDisk(path: String): Boolean = false

    override val cards: StateFlow<Map<String, IncomingFile>> = MutableStateFlow(emptyMap<String, IncomingFile>()).asStateFlow()

    override val incoming: StateFlow<Map<String, IncomingFile>> = MutableStateFlow(emptyMap<String, IncomingFile>()).asStateFlow()

    override val streaming: StateFlow<Map<String, String>> = MutableStateFlow(emptyMap<String, String>()).asStateFlow()

    override suspend fun keep(fileId: String, other: Boolean): KeepAnswer = KeepAnswer.NOT_SAVED

    override fun listen(file: IncomingFile): Song? = null

    override fun daysLeft(file: IncomingFile): Int = 1

    override val queued: StateFlow<Set<String>?> = MutableStateFlow(null)

    override suspend fun send(song: Song, friendIds: List<String>, note: String?): SendAnswer = SendAnswer.NO_ANSWER

    override suspend fun decline(fileId: String): Boolean = false

    override val wants: StateFlow<List<Want>> = MutableStateFlow(emptyList<Want>()).asStateFlow()

    override val asks: StateFlow<List<ResendAsk>> = MutableStateFlow(emptyList<ResendAsk>()).asStateFlow()

    override suspend fun canSend(ask: ResendAsk): Boolean? = null

    override suspend fun sendAgain(ask: ResendAsk): Boolean? = null

    override suspend fun dismiss(ask: ResendAsk): Boolean = false
}

/** What a bucket's link answered: its status and its bytes. */
class Got(val status: Int, val bytes: ByteArray)

/** The bucket, through the links the server signs: a part's PUT, and a range of one by GET. Null without an answer. */
interface Bucket {
    suspend fun put(url: String, body: ByteArray): Int?

    suspend fun get(url: String, from: Long, to: Long): Got?
}

/**
 * Where a received song file stands: waiting for its job (or Wi-Fi), arriving, saved, not to be had, or [HELD] on the server
 * till the owner's Download, with "Songs friends send me" on Ask before downloading (fx13), or till its end, as this phone can't play it
 * ([FilePhone.plays]); or [OTHER_COPY], on the server till Get it or No thanks, as this phone has another version of the song (u6).
 */
enum class FileStage { WAITING, RECEIVING, SAVED, FAILED, EXPIRED, NO_ROOM, HELD, OTHER_COPY }

/**
 * A song file a friend sent ([friendId]; none for a Camp's, which the Camp fetches): the card's [song] and [file], where it
 * stands, how many of its records are [got], and the path it was [saved] at. A Camp's [temporary] copy (fx14) is saved in
 * the app's own folder instead of the kjb folder, and goes on leave, end or the next start. The synced [lyrics] that came
 * with it (4.3), till they go to the lyrics pipeline with the song saved; a temporary copy keeps them for Save. [had]: the
 * same audio was on this phone already (u6), [saved] names that copy, and nothing was fetched or saved for it. [tries]: the
 * runs whose save did not go, All files access given (c5). [yes]: another version of the song here, theirs was wanted all
 * the same (Get <name>'s copy, or Get it to "Get theirs too?", c5): nothing else saves another version; a Listen first copy
 * with it is to be kept, at each start till it is, and never goes. [stalledAt]: since
 * when a kept Camp song's upload brought none of it (council, Grok review). [card]: the friend's card as it was, while a
 * Camp holds its file (c5 presence design): shown as it was (`SongFiles.cards`), and its row again when the Camp is over,
 * unless the Camp's copy became that card's own. [listen]: a friend's song on Listen first, its copy in the app's own listen
 * folder ([saved]) and played from its card, never in the library, till Keep (`SongFiles.keep`); gone 7 days after it
 * [landed] by the server's clock (0: not counted yet), its row then [FileStage.EXPIRED]. Never a Camp's: a Camp's end leaves
 * it. [keeping]: the name its Keep took in the kjb folder, written down before the copy goes there; still a Listen first copy
 * till the copy is there.
 */
@Serializable
data class IncomingFile(
    val fileId: String,
    val friendId: String?,
    val song: CardSong,
    val file: SongFile,
    val stage: FileStage = FileStage.WAITING,
    val got: Int = 0,
    val saved: String? = null,
    val at: Long = 0,
    val temporary: Boolean = false,
    val lyrics: CardLyrics? = null,
    val had: Boolean = false,
    val tries: Int = 0,
    val yes: Boolean = false,
    val stalledAt: Long = 0,
    val card: IncomingFile? = null,
    val listen: Boolean = false,
    val landed: Long = 0,
    val keeping: String? = null,
)

/**
 * A friend's ask for a song, kept until it is sent or let go: "Ask <name> to send it again" ([CampSignalType.RESEND]) for
 * the song file [fileId], [song] of [hash]; or "Get <name>'s copy" ([CampSignalType.WANT], item 140, neither [hash] nor
 * [fileId]) while "Song requests from friends" is on Ask me, or when the copy, or the word that it is not here, could not
 * go at once.
 */
@Serializable
data class ResendAsk(val friendId: String, val song: CardSong, val hash: String?, val fileId: String?, val at: Long)

/**
 * "Get <name>'s copy" asked of the friend [friendId] for [song] at [at] (item 140): waiting for their phone, until the song's
 * file comes ([IncomingFile] of the same friend and song), or until they say it is [notHere], or [notNow] (fx13).
 */
@Serializable
data class Want(val friendId: String, val song: CardSong, val at: Long, val notHere: Boolean = false, val notNow: Boolean = false)

/**
 * How a send went: sent (or under way), too big, the file not readable (or, for a friend's ask or a Camp, of a format no KJB
 * takes), or the server's no or none.
 */
enum class SendAnswer { SENT, TOO_BIG, NOT_READ, REFUSED, NO_ANSWER }

/**
 * How a Camp's Save went (fx14, u6): saved, the same audio here already, another version here (asked first), not saved, or
 * not saved as the library cannot be read now.
 */
enum class KeepAnswer { SAVED, HAD, OTHER_COPY, NOT_SAVED, NOT_READ }
