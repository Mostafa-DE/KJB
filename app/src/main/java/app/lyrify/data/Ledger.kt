package app.lyrify.data

import app.lyrify.lyrics.Candidate
import app.lyrify.lyrics.LOOKUP_REV
import app.lyrify.lyrics.LocalTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardOpenOption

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

/** Who made the lyrics KJB wrote. */
@Serializable
enum class LyricsSource {
    LRCLIB,

    /** The on-device AI, from the audio (with LRCLIB's plain lyrics when it timed them). */
    AI,

    /** The song file's own tags: synced lyrics it holds, put in a `.lrc` as they are (3.1). */
    TAGS,
}

/** One audio file's lyrics history, keyed by its absolute [path]. Times are wall-clock millis. */
@Serializable
data class LedgerEntry(
    val path: String,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long,
    val status: LyricsStatus,
    /** The LRCLIB record behind [status]: the lyrics written, or the plain lyrics v2 will time. */
    val lrclibId: Long? = null,
    /**
     * Lookups in a row that could not ask LRCLIB ([lookupFailed]); AI runs in a row that failed, for
     * [LyricsStatus.AI_FAILED]; 0 otherwise.
     */
    val attempts: Int = 0,
    /** The last lookup, or the last AI run for the AI statuses. */
    val lastAttemptAt: Long? = null,
    /** When to ask LRCLIB again; null for never (lyrics are on disk, or removed by the user). */
    val nextAttemptAt: Long? = null,
    val updatedAt: Long,
    /** For [LyricsStatus.PLAIN_ONLY]: whether the plain lyrics' record has this file's duration (v2 decides what to use). */
    val durationMatched: Boolean? = null,
    /** SHA-256 (hex) of the `.lrc` bytes KJB wrote (or is writing); only a file still equal to it may be removed. */
    val sha256: String? = null,
    /** When those bytes were written; for [LyricsStatus.WRITING], when the write began. */
    val writtenAt: Long? = null,
    /** How many bytes those are. */
    val size: Long? = null,
    /** For [LyricsStatus.WRITING] only: the text being written, to recognise a file cut short (a few KB). */
    val pendingText: String? = null,
    /**
     * Who made the lyrics written ([LyricsStatus.written]), being written ([LyricsStatus.WRITING]) or removed by the user
     * ([LyricsStatus.REMOVED]); null otherwise. Since schema 2; schema 1 entries are LRCLIB's.
     */
    val source: LyricsSource? = null,
    /** The share of lines the AI's two timings agree on: [LyricsStatus.AI_ALIGNED], [LyricsStatus.AI_REJECTED] and their write. */
    val agreement: Double? = null,
    /**
     * For [LyricsStatus.AI_REJECTED]: why, by the engine's reason name (`LOW_AGREEMENT`, `NOT_MONOTONIC`, `NO_WORDS`,
     * `NO_ALIGNMENT`, `TOO_LONG`, `UNSUPPORTED_AUDIO`, `INVALID_LRC`), so a later version can try selected ones again; null otherwise and in
     * entries from before Lyrify 2.0's reasons. A name, not an enum: a reason this version does not know still reads.
     */
    val aiReason: String? = null,
    /** For [LyricsStatus.NEEDS_CHECK]: what LRCLIB may have for the song, best first; empty otherwise. Never lyrics. */
    val candidates: List<Candidate> = emptyList(),
    /** The user said none of the candidates is the song ("None of these"): no candidates are offered for it again. */
    val declined: Boolean = false,
    /** The version of the lookup ([LOOKUP_REV]) behind a lookup status; 0 in entries from before it was kept. */
    val lookupRev: Int = 0,
    /**
     * For [LyricsStatus.NEEDS_CHECK]: the [candidates]' lyrics were compared (the same lyrics shown once, nearly the same
     * with [Candidate.differingLines]). False in entries from before that (Lyrify 2.0.0), compared once their records can
     * be fetched ([app.lyrify.lyrics.LyricsPipeline.compareStored]).
     */
    val candidatesCompared: Boolean = false,
    /**
     * Lyrics the user made or edited in the app (the synced lyrics editor): nothing replaces them by itself, not the
     * pipeline, Covers & tags or a restore. False in entries from before 3.0, which read as not the user's.
     */
    val mine: Boolean = false,
    /**
     * For [LyricsStatus.WRITING] of the user's lyrics put in place whole ([app.lyrify.lyrics.placeMine]): its temporary
     * file and what was there before, so the next start settles it by the `.lrc` alone; null for any other entry.
     */
    val whole: WholeWrite? = null,
    /**
     * For [LyricsStatus.PLAIN_ONLY], and the AI's statuses after it: the plain lyrics are the song's own, in its file's
     * tags (app.lyrify.lyrics.EmbeddedLyrics), read from there when the AI times them or a view shows them; [lrclibId] is
     * null then. False otherwise, and in entries from before 3.1.
     */
    val plainInTags: Boolean = false,
    /**
     * For [LyricsStatus.PLAIN_ONLY], and the AI's statuses after it: LRCLIB's lyrics ([lrclibId]) are only of another
     * length, a little off, and the AI add-on was there to time them anew (3.1); [durationMatched] stays false. False
     * otherwise, and in entries from before 3.1.
     */
    val retime: Boolean = false,
) {
    val track: LocalTrack get() = LocalTrack(path, title, artist, album, durationMs)

    /**
     * Not found, or no artist, by an older lookup than this version's: looked up once more (due at once, in the queue
     * sweep), and until then the AI leaves it alone, as LRCLIB's lyrics beat the AI's.
     */
    val lookupStale: Boolean get() = (status == LyricsStatus.NOT_FOUND || status == LyricsStatus.UNIDENTIFIED) && lookupRev < LOOKUP_REV

    /** KJB wrote this track's `.lrc` and knows its bytes, so the user can remove it from the app. */
    val removable: Boolean get() = status.written && sha256 != null

    fun isDue(now: Long): Boolean = nextAttemptAt != null && now >= nextAttemptAt

    /**
     * The last lookup could not ask LRCLIB: [LyricsStatus.ERROR], or [LyricsStatus.PLAIN_ONLY] of the file's own plain
     * lyrics standing meanwhile ([attempts] counts it then). Asked again on the errors' waits ([Retry.errorDelayMs]).
     */
    val lookupFailed: Boolean get() = status == LyricsStatus.ERROR || (status == LyricsStatus.PLAIN_ONLY && attempts > 0)

    /** For [LyricsStatus.AI_FAILED]: when the AI may try this song again; null for any other status. */
    val aiRetryAt: Long? get() = if (status == LyricsStatus.AI_FAILED) (lastAttemptAt ?: updatedAt) + Retry.aiDelayMs(attempts) else null

    /** For [LyricsStatus.WRITING]: the status once the file is complete. AI lyrics are timed ones exactly when they have an [agreement]. */
    fun writtenStatus(): LyricsStatus = when {
        source != LyricsSource.AI -> LyricsStatus.SYNCED
        agreement != null -> LyricsStatus.AI_ALIGNED
        else -> LyricsStatus.AI_TRANSCRIBED
    }

    /** After the user removed the lyrics at [now]: never looked up again, the LRCLIB id kept for v2. */
    fun removed(now: Long): LedgerEntry = copy(status = LyricsStatus.REMOVED, nextAttemptAt = null, updatedAt = now)
}

/** A whole-file write of the user's lyrics under way ([LedgerEntry.whole]). */
@Serializable
data class WholeWrite(
    /** The temporary file's name, beside the `.lrc`: the one file the next start deletes. */
    val temp: String,
    /** The hash of the `.lrc` the write replaces; null when there was none. */
    val oldSha256: String? = null,
    /** The song's entry before the write, which comes back when the `.lrc` is as it was; null for none. */
    val before: LedgerEntry? = null,
)

/** The ledger, stored by [LedgerJson]. */
data class LedgerState(
    val schemaVersion: Int = SCHEMA_VERSION,
    val entries: Map<String, LedgerEntry> = emptyMap(),
    /**
     * Entries this version cannot read (a newer version's status or value), by path, kept exactly as stored and written
     * back so: going back to an older Lyrify loses nothing. Recording the song again replaces its entry.
     */
    val unknownEntries: Map<String, JsonElement> = emptyMap(),
    /**
     * False only for [UNREADABLE]: the ledger file could not be read at all, so nothing is known about any song. While
     * so, nothing is looked up, run by the AI or written. Never stored.
     */
    val readable: Boolean = true,
) {
    fun put(entry: LedgerEntry): LedgerState = copy(entries = entries + (entry.path to entry), unknownEntries = unknownEntries - entry.path)

    /** Without [path]'s entry; the other entries and [unknownEntries] as they are. */
    fun drop(path: String): LedgerState = if (path in entries) copy(entries = entries - path) else this

    /** Every status with its number of tracks, zeros included. */
    fun counts(): Map<LyricsStatus, Int> {
        val counted = entries.values.groupingBy { it.status }.eachCount()
        return LyricsStatus.entries.associateWith { counted[it] ?: 0 }
    }

    /** The last [limit] tracks handled, newest first. */
    fun recent(limit: Int): List<LedgerEntry> = entries.values.sortedByDescending { it.updatedAt }.take(limit)

    /** Tracks waiting for a retry after an error, newest first. */
    fun failed(): List<LedgerEntry> = entries.values.filter { it.status == LyricsStatus.ERROR }.sortedByDescending { it.updatedAt }

    /** Tracks whose last lookup could not ask LRCLIB ([LedgerEntry.lookupFailed]) and that are due again at [now]. */
    fun retryDue(now: Long): List<LedgerEntry> = entries.values.filter { it.lookupFailed && it.isDue(now) }

    companion object {
        /** What the app sees while its ledger file cannot be read ([readable] false): never an empty ledger, which would mean no song is known. */
        val UNREADABLE: LedgerState = LedgerState(readable = false)

        /** 2: AI statuses, [LedgerEntry.source] and [LedgerEntry.agreement] (Lyrify 2.0). */
        const val SCHEMA_VERSION: Int = 2
    }
}

/** Where the ledger is kept: a DataStore file in the app, in memory in tests. */
interface LedgerStore {
    val ledger: Flow<LedgerState>

    suspend fun entry(path: String): LedgerEntry?

    /** Stores [entry]; false when it could not be written, so the caller skips what depends on it. Never throws for that. */
    suspend fun put(entry: LedgerEntry): Boolean

    /** Forgets [path]'s entry (its song went to the phone's trash); false when that could not be written. A path without one changes nothing. */
    suspend fun drop(path: String): Boolean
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

/**
 * The note a store leaves in [dir] ([mark]) when a file that is not that store at all makes it start over empty: a
 * DataStore serializer with its copy of the file, the play logs and the equalizer with theirs, and the stores that keep
 * no copy (names kept apart, recent searches, downloads) as they find it. While it is there ([pending]) the store lacks what the user had, so a backup
 * leaves the store out and rotation keeps the backups that still have it (backup/AutoBackup.kt). The store's own writes
 * keep it: only a restore of its section ([clear], AppBackupStores.restored) or the user's Start fresh takes it away.
 */
class StartedOver(dir: File, val store: String) {
    private val note = File(dir, "$store$SUFFIX")

    val pending: Boolean get() = note.isFile

    /** Throws an IOException when it cannot be made: the read then fails as one, and the file stays as it is. */
    fun mark() {
        Files.write(note.toPath(), ByteArray(0), StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
    }

    fun clear() {
        note.delete()
    }

    companion object {
        private const val SUFFIX = "-started-over"

        /** Every note in [dir] still there: Settings tells the user while there is one, and Start fresh clears them all. */
        fun all(dir: File): List<StartedOver> =
            dir.list().orEmpty().filter { it.endsWith(SUFFIX) }.map { StartedOver(dir, it.removeSuffix(SUFFIX)) }.filter { it.pending }

        /**
         * Start fresh: every note in [dir] goes, but for a store that still [reads] none (its fresh file could not be
         * written), whose note is made again, so the notice stays. The notes still there.
         */
        suspend fun startFresh(dir: File, reads: suspend (StartedOver) -> Boolean): List<StartedOver> = all(dir).filter { note ->
            note.clear()
            if (!reads(note)) {
                try {
                    note.mark()
                } catch (_: IOException) {
                    // Gone then, the notice with it; the store still reads as none, so backups leave it out.
                }
            }
            note.pending
        }
    }
}

/**
 * The entry after a lookup (or a sidecar found on disk, or an AI run) for [track] ended in
 * [status] at [now]. [sha256] and [size] describe the `.lrc` bytes written, for a written
 * status, or about to be, for [LyricsStatus.WRITING]; [pendingText], their text, is kept for
 * WRITING only. [source] says who made those lyrics; [agreement] is the AI's, when it timed them; [aiReason] why the AI
 * rejected its lyrics, kept for [LyricsStatus.AI_REJECTED] only; [candidates] are kept for [LyricsStatus.NEEDS_CHECK]
 * only, their lyrics compared ([app.lyrify.lyrics.Candidates.offered]). [declined] stays once set. A status only a
 * lookup gives ([LOOKUP_STATUSES]) carries this version's [LOOKUP_REV]; any other keeps the one before. [plainInTags]
 * and [retime] are kept for [LyricsStatus.PLAIN_ONLY], and through the AI's statuses from the entry before. [unasked]: a
 * PLAIN_ONLY of the file's own lyrics while LRCLIB could not be asked, which waits as an error does and counts with the
 * errors before it ([LedgerEntry.lookupFailed]).
 */
fun recorded(
    previous: LedgerEntry?,
    track: LocalTrack,
    status: LyricsStatus,
    lrclibId: Long?,
    now: Long,
    durationMatched: Boolean? = null,
    sha256: String? = null,
    size: Long? = null,
    pendingText: String? = null,
    source: LyricsSource? = null,
    agreement: Double? = null,
    aiReason: String? = null,
    candidates: List<Candidate> = emptyList(),
    declined: Boolean = false,
    plainInTags: Boolean = false,
    retime: Boolean = false,
    unasked: Boolean = false,
): LedgerEntry {
    // Failures in a row: lookups that could not ask LRCLIB (the file's plain lyrics standing or not), AI runs for AI_FAILED.
    val lookupFailed = status == LyricsStatus.ERROR || (status == LyricsStatus.PLAIN_ONLY && unasked)
    // What the AI times stays with the song through its runs, as its record and length do.
    val aiRun = status.byAi || (status == LyricsStatus.WRITING && source == LyricsSource.AI)
    val attempts = when {
        lookupFailed -> (previous?.takeIf { it.lookupFailed }?.attempts ?: 0) + 1
        status == LyricsStatus.AI_FAILED -> (previous?.takeIf { it.status == status }?.attempts ?: 0) + 1
        else -> 0
    }
    return LedgerEntry(
        path = track.path,
        title = track.title,
        artist = track.artist,
        album = track.album,
        durationMs = track.durationMs,
        status = status,
        lrclibId = if (status == LyricsStatus.ERROR) lrclibId ?: previous?.lrclibId else lrclibId,
        attempts = attempts,
        lastAttemptAt = if (status == LyricsStatus.EXISTING || status == LyricsStatus.EXISTING_PLAIN) previous?.lastAttemptAt else now,
        nextAttemptAt = when (status) {
            LyricsStatus.SYNCED, LyricsStatus.EXISTING, LyricsStatus.EXISTING_PLAIN, LyricsStatus.REMOVED, LyricsStatus.WRITING -> null
            // The AI settled the song (a failed run has its own retry, aiRetryAt): LRCLIB is not asked again by itself.
            LyricsStatus.AI_TRANSCRIBED,
            LyricsStatus.AI_ALIGNED,
            LyricsStatus.AI_INSTRUMENTAL,
            LyricsStatus.AI_REJECTED,
            LyricsStatus.AI_FAILED,
            -> null
            LyricsStatus.ERROR -> now + Retry.errorDelayMs(attempts)
            // A miss after a miss waits the 30 days; a first one, a week.
            LyricsStatus.NOT_FOUND, LyricsStatus.UNIDENTIFIED ->
                now + if (previous?.status in MISSES) Retry.RECHECK_AFTER_MS else Retry.FIRST_MISS_RECHECK_AFTER_MS
            LyricsStatus.PLAIN_ONLY -> now + if (lookupFailed) Retry.errorDelayMs(attempts) else Retry.RECHECK_AFTER_MS
            LyricsStatus.INSTRUMENTAL,
            LyricsStatus.DURATION_MISMATCH,
            LyricsStatus.NEEDS_CHECK,
            -> now + Retry.RECHECK_AFTER_MS
        },
        updatedAt = now,
        durationMatched = durationMatched,
        sha256 = sha256,
        writtenAt = sha256?.let { now },
        size = size,
        pendingText = pendingText.takeIf { status == LyricsStatus.WRITING },
        source = source,
        agreement = agreement,
        aiReason = aiReason.takeIf { status == LyricsStatus.AI_REJECTED },
        candidates = if (status == LyricsStatus.NEEDS_CHECK) candidates else emptyList(),
        declined = declined || previous?.declined == true,
        lookupRev = if (status in LOOKUP_STATUSES) LOOKUP_REV else previous?.lookupRev ?: 0,
        candidatesCompared = status == LyricsStatus.NEEDS_CHECK,
        plainInTags = if (status == LyricsStatus.PLAIN_ONLY) plainInTags else aiRun && previous?.plainInTags == true,
        retime = if (status == LyricsStatus.PLAIN_ONLY) retime else aiRun && previous?.retime == true,
    )
}

/** A lookup that found nothing: looked up again sooner the first time ([Retry.FIRST_MISS_RECHECK_AFTER_MS]). */
private val MISSES: Set<LyricsStatus> = setOf(LyricsStatus.NOT_FOUND, LyricsStatus.UNIDENTIFIED)

/** What only a lookup (or the user's check of one) records: this version's lookup when recorded now. */
private val LOOKUP_STATUSES: Set<LyricsStatus> = setOf(
    LyricsStatus.PLAIN_ONLY,
    LyricsStatus.NOT_FOUND,
    LyricsStatus.INSTRUMENTAL,
    LyricsStatus.DURATION_MISMATCH,
    LyricsStatus.UNIDENTIFIED,
    LyricsStatus.NEEDS_CHECK,
)

/** The stored form of [LedgerState]: JSON with an explicit schema version. */
object LedgerJson {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** The entries this version reads, then [LedgerState.unknownEntries] ones as they were stored. */
    fun encode(state: LedgerState): String {
        val entries = state.unknownEntries + state.entries.mapValues { (_, entry) -> json.encodeToJsonElement(LedgerEntry.serializer(), entry) }
        val root = JsonObject(mapOf(SCHEMA_VERSION_KEY to JsonPrimitive(state.schemaVersion), ENTRIES_KEY to JsonObject(entries)))
        return json.encodeToString(JsonObject.serializer(), root)
    }

    /**
     * Fields written by a newer version are ignored, and fields added since (hashes, the
     * source, the AI's agreement and reason, candidates, the lookup version) take their defaults. Each entry is read on
     * its own: one this version cannot read (a newer version's status or value) is kept as it is
     * ([LedgerState.unknownEntries]), never the reason the ledger is lost. A schema 1 ledger (Lyrify 1.x) is
     * migrated: every lyrics file it wrote, was writing or the user removed came from LRCLIB.
     * Throws a SerializationException only for text that is not a ledger at all (not a JSON object, or entries that are
     * not one).
     */
    fun decode(text: String): LedgerState {
        val root = json.parseToJsonElement(text) as? JsonObject ?: throw SerializationException("not a ledger: no JSON object")
        val stored = when (val entries = root[ENTRIES_KEY]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> entries
            else -> throw SerializationException("not a ledger: its entries are not a JSON object")
        }
        val read = stored.mapValues { (_, element) -> entry(element) }
        val state = LedgerState(
            schemaVersion = (root[SCHEMA_VERSION_KEY] as? JsonPrimitive)?.intOrNull ?: LedgerState.SCHEMA_VERSION,
            entries = read.mapNotNull { (path, entry) -> entry?.let { path to it } }.toMap(),
            unknownEntries = stored.filterKeys { read[it] == null },
        )
        val current = if (state.schemaVersion < 2) fromSchema1(state) else state
        return if (current.schemaVersion == LedgerState.SCHEMA_VERSION) current else current.copy(schemaVersion = LedgerState.SCHEMA_VERSION)
    }

    /** [element] as an entry; null when this version cannot read it (an unknown status or value, a missing field). */
    private fun entry(element: JsonElement): LedgerEntry? = try {
        json.decodeFromJsonElement(LedgerEntry.serializer(), element)
    } catch (_: IllegalArgumentException) {
        // A SerializationException is one.
        null
    }

    private const val SCHEMA_VERSION_KEY: String = "schemaVersion"
    private const val ENTRIES_KEY: String = "entries"

    private fun fromSchema1(state: LedgerState): LedgerState = state.copy(
        entries = state.entries.mapValues { (_, entry) ->
            if (entry.status in LRCLIB_IN_SCHEMA_1) entry.copy(source = LyricsSource.LRCLIB) else entry
        },
    )

    private val LRCLIB_IN_SCHEMA_1: Set<LyricsStatus> = setOf(LyricsStatus.SYNCED, LyricsStatus.WRITING, LyricsStatus.REMOVED)
}
