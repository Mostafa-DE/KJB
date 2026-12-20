package app.lyrify.data

import app.lyrify.lyrics.Candidate
import app.lyrify.lyrics.LOOKUP_REV
import app.lyrify.lyrics.LocalTrack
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
