@file:kotlin.jvm.JvmName("SongFilesShared")

package app.lyrify.huddle

import okio.Buffer
import okio.HashingSink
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

/** What a bucket's link answered: its status and its bytes. */
class Got(val status: Int, val bytes: ByteArray)

/** The bucket, through the links the server signs: a part's PUT, and a range of one by GET. Null without an answer. */
interface Bucket {
    suspend fun put(url: String, body: ByteArray): Int?

    suspend fun get(url: String, from: Long, to: Long): Got?
}
