@file:kotlin.jvm.JvmName("SongFilesShared")

package app.lyrify.huddle

/** The scheme a song arriving plays by: `kjbfile://<fileId>` (SongFiles.source). */
const val SONG_FILE_SCHEME: String = "kjbfile"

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
