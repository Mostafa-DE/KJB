@file:kotlin.jvm.JvmName("LedgerShared")

package app.lyrify.data

import app.lyrify.syncFile
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.use

/** What happened to a track's lyrics. */
@Serializable
enum class LyricsStatus {
    /** KJB wrote a synced `.lrc`. */
    SYNCED,

    /**
     * A `.lrc` with timed lines was already there (or one from before 3.0, which may hold plain lyrics until it is read
     * again); KJB never touches it.
     */
    EXISTING,

    /** A `.lrc` without timed lines (plain lyrics) was already there; KJB never touches it. */
    EXISTING_PLAIN,

    /** LRCLIB has untimed lyrics only (kept for v2). */
    PLAIN_ONLY,
    NOT_FOUND,
    INSTRUMENTAL,

    /** LRCLIB has synced lyrics, but only for a version of another length. */
    DURATION_MISMATCH,

    /** LRCLIB could not be asked (overloaded, offline) or the file could not be written. */
    ERROR,

    /**
     * Neither the tags nor the file name name an artist, so nothing is written by itself (a title alone could match any
     * song), and a search by title found nothing to offer.
     */
    UNIDENTIFIED,

    /**
     * Nothing could be written by itself, but LRCLIB may have the song: [LedgerEntry.candidates] wait for the user to
     * pick one (or none) in the app. The AI leaves the song alone meanwhile.
     */
    NEEDS_CHECK,

    /** The user removed lyrics KJB wrote. Never added again automatically. */
    REMOVED,

    /**
     * KJB is creating the `.lrc`; the entry holds its text, hash and size. Still there later
     * only if the app died meanwhile: the file then decides what happened (see LyricsPipeline).
     */
    WRITING,

    /** No lyrics were known: the on-device AI wrote down what it heard, and KJB wrote the `.lrc`. */
    AI_TRANSCRIBED,

    /** The on-device AI timed LRCLIB's plain lyrics, and KJB wrote the `.lrc`. */
    AI_ALIGNED,

    /** The AI heard (almost) no singing: nothing written. */
    AI_INSTRUMENTAL,

    /** The AI's lyrics were not good enough to write; [LedgerEntry.agreement] says how close the timing came. */
    AI_REJECTED,

    /** The AI could not run on this song; it tries again later ([LedgerEntry.aiRetryAt]). */
    AI_FAILED,
    ;

    /** KJB wrote the `.lrc` (LRCLIB's lyrics or the AI's): the user can remove it while it is unchanged. */
    val written: Boolean get() = this == SYNCED || this == AI_TRANSCRIBED || this == AI_ALIGNED

    /** One of the AI's statuses: what the on-device AI made of the song. */
    val byAi: Boolean get() = this == AI_TRANSCRIBED || this == AI_ALIGNED || this == AI_INSTRUMENTAL || this == AI_REJECTED || this == AI_FAILED

    /** LRCLIB had no lyrics to write and the AI has not settled the song (a failed run is tried again): the AI may try it. */
    val waitsForAi: Boolean get() = this == PLAIN_ONLY || this == NOT_FOUND || this == AI_FAILED
}

/** When to ask LRCLIB again. */
object Retry {
    /** Attempts per request within one lookup before the lookup is recorded as an error. */
    const val SESSION_ATTEMPTS: Int = 4
    const val ERROR_FIRST_DELAY_MS: Long = 30 * 60_000L
    const val ERROR_MAX_DELAY_MS: Long = 24 * 60 * 60_000L

    /** Not found, plain only, another version, instrumental, no artist, to check: LRCLIB (and the tags) change, so look again after 30 days. */
    const val RECHECK_AFTER_MS: Long = 30 * 24 * 60 * 60_000L

    /** A first miss (not found, no artist) is looked up again sooner, once: LRCLIB grows every day. */
    const val FIRST_MISS_RECHECK_AFTER_MS: Long = 7 * 24 * 60 * 60_000L

    /** AI runs that failed are tried again after a day (the next night), doubling, at most 30 days. */
    const val AI_FIRST_DELAY_MS: Long = 24 * 60 * 60_000L
    const val AI_MAX_DELAY_MS: Long = 30 * AI_FIRST_DELAY_MS

    /** Tries of a failed ledger write after the first one, 100, 200 and 400 ms apart. */
    const val LEDGER_RETRIES: Int = 3
    const val LEDGER_FIRST_DELAY_MS: Long = 100
    private const val SESSION_FIRST_DELAY_MS: Long = 2_000
    private const val JITTER: Double = 0.2

    /** Wait before session retry [retry] (1-based): 2 s, 4 s, 8 s, each moved up to ±20% by [jitter] in [0, 1). */
    fun sessionDelayMs(retry: Int, jitter: Double): Long {
        val base = SESSION_FIRST_DELAY_MS shl (retry - 1).coerceIn(0, 16)
        return (base * (1 - JITTER + 2 * JITTER * jitter)).toLong()
    }

    /** Wait after the [errors]th failed lookup in a row: 30 min, doubling, at most a day. */
    fun errorDelayMs(errors: Int): Long {
        val doublings = (errors - 1).coerceIn(0, 16)
        return (ERROR_FIRST_DELAY_MS shl doublings).coerceAtMost(ERROR_MAX_DELAY_MS)
    }

    /** Wait after the [failures]th failed AI run in a row: a day, doubling, at most 30 days. */
    fun aiDelayMs(failures: Int): Long {
        val doublings = (failures - 1).coerceIn(0, 16)
        return (AI_FIRST_DELAY_MS shl doublings).coerceAtMost(AI_MAX_DELAY_MS)
    }
}

/**
 * Runs [write] until it works, at most [Retry.LEDGER_RETRIES] more times after an
 * IOException, waiting a little longer each time. False when every try failed; [onFailure]
 * hears each failure.
 */
suspend fun writeWithRetries(onFailure: (IOException) -> Unit, write: suspend () -> Unit): Boolean {
    var retry = 0
    while (true) {
        try {
            write()
            return true
        } catch (e: IOException) {
            onFailure(e)
            if (retry == Retry.LEDGER_RETRIES) return false
            delay(Retry.LEDGER_FIRST_DELAY_MS shl retry)
            retry++
        }
    }
}

/** Android's StartedOver note's suffix: the note of the store `<store>` is `<store>-started-over`. */
internal const val STARTED_OVER_SUFFIX: String = "-started-over"

/**
 * The unreadable [bytes] of [store] (`huddle`, `queues`) copied to [backupDir] as `<store>-corrupt-<epochMillis>.json`,
 * the newest copy only, and first the note Android's StartedOver reads (`<store>-started-over`), as its serializers do; the
 * copy's name. [backupDir] is made when missing. Throws an IOException when the note or the copy cannot be made: the store
 * then stays as it is.
 */
internal fun keepAside(fileSystem: FileSystem, backupDir: Path, store: String, bytes: ByteArray, clock: () -> Long, log: (String) -> Unit): String {
    fileSystem.createDirectories(backupDir)
    writeSynced(fileSystem, backupDir / "$store$STARTED_OVER_SUFFIX", ByteArray(0))
    val copies = fileSystem.listOrNull(backupDir).orEmpty().filter { it.name.startsWith("$store-corrupt-") && it.name.endsWith(".json") }
    copies.firstOrNull { fileSystem.metadataOrNull(it)?.size == bytes.size.toLong() && fileSystem.read(it) { readByteArray() }.contentEquals(bytes) }?.let { return it.name }
    val copy = backupDir / "$store-corrupt-${clock()}.json"
    // On storage before the store starts over.
    writeSynced(fileSystem, copy, bytes, mustCreate = true)
    log("$store unreadable: kept as ${copy.name} (${bytes.size} bytes), starting over")
    copies.forEach { old ->
        try {
            fileSystem.delete(old, mustExist = false)
        } catch (e: IOException) {
            log("$store: old copy ${old.name} not removed: ${e::class.simpleName}")
        }
    }
    return copy.name
}

/**
 * [bytes] written to [path] and synced to storage ([syncFile]) before this returns, as Android's SYNC writes (a file there
 * already is replaced, unless [mustCreate]).
 */
internal fun writeSynced(fileSystem: FileSystem, path: Path, bytes: ByteArray, mustCreate: Boolean = false) {
    fileSystem.openReadWrite(path, mustCreate = mustCreate).use { handle ->
        handle.resize(0)
        handle.write(0, bytes, 0, bytes.size)
        handle.flush()
    }
    syncFile(path)
}
