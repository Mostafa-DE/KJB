package app.lyrify.huddle

import app.lyrify.library.Song
import app.lyrify.library.SongRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.io.File
import java.security.SecureRandom

/** The sealed form of a song file (spec 3.1). */
object FileSeal {
    const val RECORD_BYTES: Int = 65_536
    const val SEALED_RECORD_BYTES: Int = RECORD_BYTES + 16
    const val PART_RECORDS: Int = 16

    fun records(size: Long): Int = 0

    fun seal(key: ByteArray, index: Int, last: Boolean, plain: ByteArray): ByteArray = ByteArray(0)

    fun open(key: ByteArray, index: Int, last: Boolean, sealed: ByteArray): ByteArray? = sealed
}

data class FileRecipient(val mailbox: String, val token: String)

sealed interface FileMade {
    data class Made(val file: String, val parts: Int, val expiresAt: Long, val urls: List<String>) : FileMade

    data class Refused(val error: String?) : FileMade

    data object NoAnswer : FileMade
}

enum class FileGrant { GRANTED, GONE, FULL, NO_ANSWER }

sealed interface FileDone {
    data object Complete : FileDone

    data class Missing(val parts: List<Int>, val urls: List<String>) : FileDone

    data object Gone : FileDone

    data object NoAnswer : FileDone
}

sealed interface FileLinks {
    data class Ready(val size: Long, val parts: Int, val expiresAt: Long, val complete: Boolean, val urls: List<String>) : FileLinks

    data object Gone : FileLinks

    data object NoAnswer : FileLinks
}

interface FileServer {
    suspend fun createFile(owner: String, size: Long, recipients: List<FileRecipient>): FileMade

    suspend fun grantFile(owner: String, file: String, recipient: FileRecipient): FileGrant

    suspend fun doneFile(owner: String, file: String): FileDone

    suspend fun downloadFile(file: String, token: String): FileLinks

    suspend fun ackFile(file: String, token: String): Boolean

    suspend fun deleteFile(owner: String, file: String): Boolean
}

class Got(val status: Int, val bytes: ByteArray)

interface Bucket {
    suspend fun put(url: String, body: ByteArray): Int?

    suspend fun get(url: String, from: Long, to: Long): Got?
}

interface FileFriends {
    suspend fun friends(): List<Friend>

    suspend fun send(friendId: String, card: Card): Boolean

    suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer?
}

interface FilePhone {
    suspend fun hash(path: String, size: Long): String?

    suspend fun save(part: File, song: CardSong, ext: String): String?

    fun room(size: Long): Boolean

    fun receiveLater(fileId: String, wifiOnly: Boolean)

    fun sendLater(fileId: String)

    suspend fun wifiOnly(): Boolean

    suspend fun song(ref: SongRef): Song?
}

enum class FileStage { WAITING, RECEIVING, SAVED, FAILED, EXPIRED, NO_ROOM }

@Serializable
data class IncomingFile(val fileId: String, val friendId: String, val song: CardSong, val file: SongFile, val stage: FileStage = FileStage.WAITING, val got: Int = 0, val saved: String? = null, val at: Long = 0)

@Serializable
data class ResendAsk(val friendId: String, val song: CardSong, val hash: String, val fileId: String, val at: Long)

enum class SendAnswer { SENT, TOO_BIG, NOT_READ, REFUSED, NO_ANSWER }

enum class FileStep { DONE, RETRY, FAILED }

interface RecordSource {
    val size: Long

    fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int
}

class Arrival(private val part: File, override val size: Long, private val keep: Boolean, private val waitMs: Long) : RecordSource {
    fun put(record: Int, plain: ByteArray) = Unit

    fun next(): Int? = null

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int = 0
}

class SongFiles(
    private val friends: FileFriends,
    private val server: FileServer,
    private val bucket: Bucket,
    private val phone: FilePhone,
    private val dir: File,
    private val book: File,
    private val host: String,
    private val hosts: List<String>,
    private val clock: () -> Long,
    private val random: SecureRandom,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val retryMs: List<Long> = listOf(2_000, 10_000, 30_000),
    private val waitMs: Long = 10_000,
    private val windowRecords: Int = 64,
) : HuddleFeatures {
    private val _incoming = MutableStateFlow<Map<String, IncomingFile>>(emptyMap())
    val incoming: StateFlow<Map<String, IncomingFile>> = _incoming.asStateFlow()
    private val _asks = MutableStateFlow<List<ResendAsk>>(emptyList())
    val asks: StateFlow<List<ResendAsk>> = _asks.asStateFlow()

    suspend fun send(song: Song, friendIds: List<String>, note: String? = null, campId: String? = null): SendAnswer = SendAnswer.NO_ANSWER

    suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean = false

    suspend fun upload(fileId: String): FileStep = FileStep.FAILED

    suspend fun receive(fileId: String): FileStep = FileStep.RETRY

    override suspend fun received(friend: Friend, message: Message) = Unit

    suspend fun askAgain(fileId: String): Boolean = false

    fun canSend(ask: ResendAsk): Boolean = false

    suspend fun sendAgain(ask: ResendAsk): Boolean = false

    suspend fun wifiOnlyChanged(on: Boolean) = Unit

    fun room(size: Long): Boolean = true

    fun fetch(file: SongFile, keep: Boolean) = Unit

    fun playable(hash: String): SongRef? = null

    fun played(hash: String) = Unit

    fun source(fileId: String): RecordSource? = null

    internal fun mostHeld(): Int = Int.MAX_VALUE
}
