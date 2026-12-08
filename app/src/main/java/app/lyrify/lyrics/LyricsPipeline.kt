package app.lyrify.lyrics

import app.lyrify.ai.AiResult
import app.lyrify.ai.RejectReason
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LedgerStore
import app.lyrify.data.LyricsSource
import app.lyrify.data.LyricsStatus
import app.lyrify.data.PathLocks
import app.lyrify.data.Retry
import app.lyrify.data.SharedWrite
import app.lyrify.data.SharedWrites
import app.lyrify.data.WholeWrite
import app.lyrify.data.recorded
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * The version of the lookup: raised when it can find more than before, so songs an older one found nothing for
 * ([LedgerEntry.lookupStale]) are looked up once more. 1: file names, loose searches and the check list. 2 (3.1): a tag
 * naming several artists asked for by one of them, lyrics in the file's own tags, relevance by score, another length
 * timed by the AI.
 */
const val LOOKUP_REV: Int = 2

/** A local audio file with its MediaStore tags. [path] is absolute; the file itself is only ever read, for its tags' lyrics. */
data class LocalTrack(
    val path: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
)

/** What [LyricsPipeline.process] did with a file: its [status] now, and whether LRCLIB was too busy to answer this time. */
data class Processed(val status: LyricsStatus, val lrclibBusy: Boolean = false)

/**
 * Whether the user can remove [entry]'s lyrics in the app: KJB wrote them and knows their
 * hash, or they are marked removed while the file is still there (its delete and the undo of
 * the entry both failed). Blocking: may look at the file.
 */
fun canRemove(entry: LedgerEntry): Boolean =
    entry.removable ||
        (
            entry.status == LyricsStatus.REMOVED &&
                entry.sha256 != null &&
                LrcFormat.sidecarPath(entry.path)?.let { Files.exists(File(it).toPath(), LinkOption.NOFOLLOW_LINKS) } == true
            )

/** LRCLIB's plain lyrics of a record, for the AI to time ([LyricsPipeline.plainLyrics]); never stored. */
sealed interface PlainLyrics {
    data class Found(val text: String) : PlainLyrics

    /** The record is gone, instrumental or holds no lyrics: the song is transcribed instead. */
    data object None : PlainLyrics

    /**
     * LRCLIB could not be asked (overloaded, offline), or the song's file could not be read for the lyrics in its tags: the
     * song waits for another run. [cause] is for the log.
     */
    data class Unavailable(val cause: String) : PlainLyrics
}

/**
 * Audio paths the on-device AI is working on. Its engine runs for up to a minute per song outside the pipeline's per-file
 * exclusivity (only the write at the end goes through it, and checks the song again), so meanwhile the queue sweep skips
 * the song instead of looking it up on LRCLIB for nothing. In memory only; never blocks.
 */
class AiPaths {
    private val paths = MutableStateFlow<Set<String>>(emptySet())

    operator fun contains(path: String): Boolean = path in paths.value

    fun hold(path: String) = paths.update { it + path }

    fun release(path: String) = paths.update { it - path }
}

/** What the user's answer on the check list did ([LyricsPipeline.choose], [LyricsPipeline.decline]). */
sealed interface Checked {
    /** Recorded: the song's [status] now (SYNCED, PLAIN_ONLY or NOT_FOUND; EXISTING when a `.lrc` appeared meanwhile). */
    data class Done(val status: LyricsStatus) : Checked

    /** The song no longer waits for a check (it was settled meanwhile): nothing changed. */
    data object Changed : Checked

    /** LRCLIB no longer has lyrics there that fit the song: nothing changed. */
    data object Gone : Checked

    /** LRCLIB could not be asked: nothing changed, the user can try again. [cause] is for the log. */
    data class Unavailable(val cause: String) : Checked

    /** The lyrics file or the ledger could not be written: the song is looked up again later, or stays to check. */
    data object NotSaved : Checked
}

/** The first lines of a record's lyrics, for the user to recognise the song ([LyricsPipeline.preview]); never stored. */
sealed interface LyricsPreview {
    data class Lines(val lines: List<String>) : LyricsPreview

    /** The record is gone or holds no lyrics. */
    data object None : LyricsPreview

    data class Unavailable(val cause: String) : LyricsPreview
}

/** What the user's own search found ([LyricsPipeline.search]). */
sealed interface Searched {
    data class Found(val candidates: List<Candidate>) : Searched

    data class Unavailable(val cause: String) : Searched
}

/** What [LyricsPipeline.remove] did. */
enum class Removal {
    /** The `.lrc` KJB wrote is deleted, and the track will not get lyrics again by itself. */
    REMOVED,

    /** The `.lrc` was gone already; the track will not get lyrics again by itself either. */
    ALREADY_GONE,

    /** The file is not what KJB wrote any more: nothing was deleted. */
    CHANGED,

    /** KJB did not write this track's lyrics, or cannot tell its file is unchanged (v1 files changed since). */
    NOT_REMOVABLE,

    /** The file could not be read or deleted, or the ledger not written: nothing changed. */
    FAILED,
}

/**
 * Gets lyrics for one file: skips files that have a sidecar or are not due, reads the lyrics the file holds in its own
 * tags ([EmbeddedLyrics]), asks LRCLIB with [TrackNames] queries, picks with [Matcher], writes Samsung-safe synced lyrics
 * with [LrcFormat], and records every outcome in the ledger. When nothing of this recording can
 * be written, a loose search by title may find [Candidates] for the user to check
 * ([LyricsStatus.NEEDS_CHECK]); the user's pick is written here too ([choose]). The
 * on-device AI's lyrics are written and recorded here too ([recordAi]), through the same path.
 *
 * Files: only ever creates `<audio name>.lrc` next to the audio, and only where nothing
 * exists ([SidecarFile]). Opens the audio file only to read its tags' lyrics, read-only ([tagLyrics]); never changes
 * it. Deletes only what [SidecarFile] allows. Every create and delete
 * asks [writes] first; a song whose `.lrc` it would refuse is skipped before any lookup.
 * A write is marked in the ledger before the file is created ([LyricsStatus.WRITING]), so one
 * the app's death interrupted is settled the next time the track is seen ([reconcile]).
 * Different files are handled side by side (LRCLIB still gets one request at a time, see
 * [HttpLrclibClient]); the same file never twice at once.
 */
class LyricsPipeline(
    private val client: LrclibClient,
    private val ledger: LedgerStore,
    private val clock: () -> Long,
    /** What the pipeline may change in shared storage: in a debug build, only the test folder. */
    private val writes: SharedWrites,
    private val random: Random = Random.Default,
    private val log: (String) -> Unit = {},
    /** For what needs a person to look: the ledger failing where a file's safety depends on it. */
    private val warn: (String) -> Unit = log,
    /** The song's outcome with its LRCLIB record, for debugging: the app passes it to logcat only under VERBOSE. Never a title or lyrics. */
    private val detail: (String) -> Unit = {},
    /** How the bytes go into a new `.lrc`; tests make it fail. */
    private val writeBytes: (FileChannel, ByteBuffer) -> Unit = SidecarFile::writeFully,
    /** The per-path lock shared with the tag writer ([app.lyrify.Lyrify.locks]): one file is never handled twice at once. */
    private val locks: PathLocks = PathLocks(),
    /** Whether a file is a book's part (books/): a book never gets a lookup or a `.lrc`. It may wait for the library. */
    private val isBook: suspend (String) -> Boolean = { false },
    /** The artists an artist tag names, as the user's "Artists with several names" splits it; the tag alone by default. */
    private val artistNames: suspend (String) -> List<String> = { listOf(it) },
    /** The lyrics a song file holds in its own tags, read (only read) before any request. Blocking. */
    private val tagLyrics: (String) -> TagLyrics? = { EmbeddedLyrics.read(File(it)) },
    /**
     * Whether KJB's AI add-on is on the phone: LRCLIB's lyrics only of another length, a little off
     * ([RETIME_MAX_SECONDS]), are then left for it to time anew instead of waiting as another length. Blocking.
     */
    private val aiTimes: () -> Boolean = { false },
) : PathHold {

    /** Songs the AI is working on, for the queue sweep to skip (one set with the pipeline, so one per process). */
    val aiPaths: AiPaths = AiPaths()

    /**
     * Handles [track] and returns its status, or null when it cannot have a sidecar. With
     * [force], a track that is not due yet is looked up anyway (lyrics on disk still win,
     * and lyrics the user removed are never looked up again). A track an older lookup found
     * nothing for ([LedgerEntry.lookupStale]) is due at once. While the ledger cannot be read
     * ([LedgerState.readable]), nothing is done (null): every song would look new. A book's part ([isBook]) is never
     * looked up and never gets a sidecar (null).
     */
    suspend fun process(track: LocalTrack, lane: Lane = Lane.HIGH, force: Boolean = false): Processed? = exclusive(track.path) {
        if (isBook(track.path)) return@exclusive null
        val sidecarPath = LrcFormat.sidecarPath(track.path)
        if (sidecarPath == null) {
            log("lyrics: a song skipped, its file has no extension")
            return@exclusive null
        }
        if (!writes.allows(SharedWrite.LRC_CREATE, sidecarPath)) return@exclusive null
        val sidecar = File(sidecarPath).toPath()
        val state = ledger.ledger.first()
        if (!state.readable) {
            log("lyrics: a song skipped, the ledger cannot be read")
            return@exclusive null
        }
        val previous = state.entries[track.path]
        when {
            // A write of the user's lyrics the app's death cut short ([placeMine]): the file decides, nothing is looked up.
            previous?.mine == true && previous.status == LyricsStatus.WRITING -> settleMine(track, sidecar, previous)
            // Lyrics the user made or edited: nothing replaces them by itself, not even once their file is gone.
            previous?.mine == true -> Processed(previous.status)
            previous?.status == LyricsStatus.REMOVED -> Processed(LyricsStatus.REMOVED)
            previous != null && previous.status == LyricsStatus.WRITING -> reconcile(track, sidecar, previous, lane)
            // Waiting for a check since Covers & tags renamed it: its `.lrc` is still KJB's own, not one that was there.
            previous?.retagCheck == true && Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS) -> Processed(LyricsStatus.NEEDS_CHECK)
            Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS) -> Processed(onDisk(previous, track))
            previous != null && previous.status !in ON_DISK && !force && !previous.isDue(clock()) && !previous.lookupStale ->
                Processed(previous.status)
            TrackNames.isInstrumental(track.title) -> Processed(outcome(previous, track, LyricsStatus.INSTRUMENTAL))
            else -> lookUpAndWrite(track, sidecar, previous, lane)
        }
    }

    /**
     * Covers & tags changed [track]'s tags ([track] has the new names; [namesChanged]: its normalised title or artist).
     * The `.lrc` is never touched: a song not found, or with no artist, is looked up again under its new names, and KJB's
     * own `.lrc` from LRCLIB, still exactly as written, waits for a check ([retagEffect]). Returns what was done.
     */
    suspend fun retagged(track: LocalTrack, namesChanged: Boolean): Retag {
        val effect = exclusive(track.path) {
            val entry = ledger.entry(track.path)
            val effect = retagEffect(entry, namesChanged)
            val sidecar = LrcFormat.sidecarPath(track.path)?.let { File(it).toPath() }
            when {
                effect != Retag.NEEDS_CHECK -> effect
                entry?.sha256 == null || sidecar == null || SidecarFile.compare(sidecar, entry.sha256, log) != Compared.SAME -> Retag.NONE
                ledger.put(entry.retagged(track, clock())) -> effect
                else -> Retag.NONE
            }
        }
        if (effect == Retag.LOOK_UP) process(track, Lane.LOW, force = true)
        return effect
    }

    /**
     * Writes the synced [lrc] a friend's KJB sent with [track]'s song file (4.3, huddle/SongFiles.kt) as its `.lrc`, through
     * the same marker, exclusive create and hash as LRCLIB's, so KJB can remove it; recorded as [status], the sender's
     * ([LyricsStatus.SYNCED], or the AI's two), as from the song file itself ([LyricsSource.TAGS]: they came with it, never
     * this phone's AI, so a write that fails is looked up again and one the app's death cut short reads as synced). Only where the song has no `.lrc` and no lyrics the user made or removed, and only lyrics Samsung Music shows
     * for its length ([LrcFormat.convert]). Returns the status recorded, or null when nothing was written: [process] then
     * does as it always does.
     */
    suspend fun received(track: LocalTrack, lrc: String, status: LyricsStatus): LyricsStatus? = exclusive(track.path) {
        if (isBook(track.path)) return@exclusive null
        val sidecarPath = LrcFormat.sidecarPath(track.path) ?: return@exclusive null
        if (!writes.allows(SharedWrite.LRC_CREATE, sidecarPath)) return@exclusive null
        val sidecar = File(sidecarPath).toPath()
        val state = ledger.ledger.first()
        val previous = state.entries[track.path]
        val text = (LrcFormat.convert(lrc, track.durationMs) as? Conversion.Ready)?.text
        when {
            !state.readable || text == null -> null
            previous != null && (previous.mine || previous.status == LyricsStatus.REMOVED || previous.status == LyricsStatus.WRITING) -> null
            Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS) -> null
            // The file and its ledger entries go together, even if the caller moves on.
            else -> withContext(NonCancellable) { write(track, sidecar, previous, text, Written(status, LyricsSource.TAGS, lrclibId = null)) }
        }
    }

    /**
     * Records what the AI made of [track] and writes its lyrics, through the same marker, exclusive create and hash as
     * LRCLIB's: only while the song still waits for the AI ([LyricsStatus.waitsForAi]), its lookup is this version's
     * ([LedgerEntry.lookupStale]) and it has no `.lrc`. A song that changed during the run (lyrics written or removed
     * meanwhile, a write interrupted, a check to make) is left as it is. Returns the song's status, or null when the
     * ledger does not know it or it cannot have a sidecar.
     */
    suspend fun recordAi(track: LocalTrack, result: AiResult): LyricsStatus? = exclusive(track.path) {
        // A file that became a book while the run worked on it: nothing written, the ledger as it was.
        if (isBook(track.path)) return@exclusive null
        val sidecarPath = LrcFormat.sidecarPath(track.path) ?: return@exclusive null
        val sidecar = File(sidecarPath).toPath()
        val previous = ledger.entry(track.path) ?: return@exclusive null
        when {
            previous.mine || !previous.status.waitsForAi || previous.lookupStale -> previous.status
            Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS) -> foreign(previous, track)
            // The file and its ledger entries go together, even if the run is stopped.
            else -> withContext(NonCancellable) { recordAiResult(track, sidecar, previous, result) }
        }
    }

    /**
     * LRCLIB's plain lyrics of record [id], for the AI to time (`/api/get/{id}` in the LOW lane, asked again while busy
     * as lookups are); for a record with synced lyrics only, their lines' words. Fetched when needed and never stored.
     */
    suspend fun plainLyrics(id: Long): PlainLyrics = when (val result = withRetries { client.byId(id, Lane.LOW) }) {
        is LrclibResult.Found ->
            result.records.firstOrNull { it.id == id && !it.instrumental }?.let(::plainWords)?.let(PlainLyrics::Found) ?: PlainLyrics.None
        LrclibResult.NotFound -> PlainLyrics.None
        is LrclibResult.Transient -> PlainLyrics.Unavailable(result.cause)
    }

    /** [record]'s plain lyrics, else the words of its synced lines, a line each; null for none. */
    private fun plainWords(record: LrclibRecord): String? {
        if (record.hasPlainLyrics) return record.plainLyrics
        if (!record.hasSyncedLyrics) return null
        return LrcFormat.parseLrclib(record.syncedLyrics.orEmpty()).map { it.text }.filter(String::isNotBlank).joinToString("\n").ifEmpty { null }
    }

    /**
     * Once at startup: songs waiting for a check whose candidates an older Lyrify stored before their lyrics were compared
     * ([LedgerEntry.candidatesCompared]) get them compared now, as [Candidates.offered] does, so the same lyrics show
     * once. Each record is fetched by id in the LOW lane (asked again while busy, as [plainLyrics] is); its lyrics are
     * never stored. Once LRCLIB cannot answer, the pass stops: that song and the rest wait for the next start. A song
     * answered or looked up meanwhile is left as it is. The song keeps its place on the list. A book's part ([isBook]),
     * left on the list from before it was a book, is never asked about. Returns how many songs were compared.
     */
    suspend fun compareStored(): Int {
        var compared = 0
        for (stored in ledger.ledger.first().entries.values.filter { it.status == LyricsStatus.NEEDS_CHECK && !it.candidatesCompared && !isBook(it.path) }) {
            val lyrics = storedLyrics(stored) ?: break
            if (saveCompared(stored, lyrics)) compared++
        }
        return compared
    }

    /**
     * The lyrics of [stored]'s candidates by id, as [Candidates.normalizedLyricLines]; null when LRCLIB could not be
     * asked. One card has nothing to be compared with. A record gone from LRCLIB is never merged ("Use" then says so).
     */
    private suspend fun storedLyrics(stored: LedgerEntry): Map<Long, List<String>>? {
        if (stored.candidates.size < 2) return emptyMap()
        return buildMap {
            for (candidate in stored.candidates) {
                when (val result = withRetries { client.byId(candidate.id, Lane.LOW) }) {
                    is LrclibResult.Transient -> return null
                    LrclibResult.NotFound -> Unit
                    is LrclibResult.Found -> result.records.firstOrNull { it.id == candidate.id }
                        ?.let { put(candidate.id, Candidates.normalizedLyricLines(Candidates.usedLyrics(it, candidate))) }
                }
            }
        }
    }

    private suspend fun saveCompared(stored: LedgerEntry, lyrics: Map<Long, List<String>>): Boolean =
        exclusive(stored.path) {
            // Answered or looked up again meanwhile.
            if (ledger.entry(stored.path) != stored) return@exclusive false
            val candidates = Candidates.compared(stored.candidates, lyrics, stored.track, stored.candidates.size)
            ledger.put(stored.copy(candidates = candidates, candidatesCompared = true))
        }

    /** "Retry failed now": every track whose last lookup failed, due or not; the queue sweep looks them up. */
    suspend fun failed(): List<LocalTrack> = ledger.ledger.first().failed().map { it.track }

    /**
     * Once at startup: every write the app's death interrupted is settled as [process] would
     * (in the LOW lane, should a file need looking up again). Returns how many there were.
     */
    suspend fun finishInterrupted(): Int =
        ledger.ledger.first().entries.values
            .filter { it.status == LyricsStatus.WRITING }
            .onEach { process(it.track, Lane.LOW) }
            .size

    /**
     * Tracks whose last lookup failed and that are due for another one now, with the tags the
     * ledger keeps. One whose audio file is gone is left out, its entry as it is. Blocking.
     */
    suspend fun dueErrors(): List<LocalTrack> = ledger.ledger.first().retryDue(clock()).map { it.track }.filter { File(it.path).isFile }

    /**
     * Tracks an older lookup found nothing for ([LedgerEntry.lookupStale]), most recently handled first, with the tags
     * the ledger keeps, while their audio file is there: the queue sweep looks each up once more ([process] finds them
     * due). Blocking.
     */
    suspend fun staleLookups(): List<LocalTrack> =
        ledger.ledger.first().entries.values.filter { it.lookupStale }.sortedByDescending { it.updatedAt }.map { it.track }.filter { File(it.path).isFile }

    /**
     * "This one" on the check list: record [id] for the song at [audioPath], which waits for a check. LRCLIB is asked
     * once for the record (the user is waiting, and can tap again), which must still fit the song as a candidate
     * ([Candidates.searched]). Synced lyrics are written through the same marker and exclusive create as any; plain
     * lyrics are kept as PLAIN_ONLY with that record, for the AI to time. With [song] (the player's Search, its tags
     * from the library), the song need not wait for a check; a write under way and lyrics the user made (unless they
     * removed them) still win. A book's part ([isBook]) is never asked for and never gets a `.lrc`: nothing changed.
     */
    suspend fun choose(audioPath: String, id: Long, song: LocalTrack? = null): Checked = exclusive(audioPath) {
        if (isBook(audioPath)) return@exclusive Checked.Changed
        val stored = ledger.entry(audioPath)
        val theirs = stored?.mine == true && stored.status != LyricsStatus.REMOVED
        val searched = song != null && stored?.status != LyricsStatus.WRITING && !theirs
        val previous = stored?.takeIf { it.status == LyricsStatus.NEEDS_CHECK || searched }
        val sidecar = LrcFormat.sidecarPath(audioPath)?.let { File(it).toPath() }
        val track = song ?: previous?.track
        if ((previous == null && !searched) || track == null || sidecar == null) return@exclusive Checked.Changed
        val retag = previous?.takeIf { it.retagCheck && Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS) }
        // "This one" on the lyrics a retag check has: they stay, KJB's own as before.
        if (retag != null && id == retag.lrclibId) return@exclusive if (ledger.put(retag.kept(clock()))) Checked.Done(retag.writtenStatus()) else Checked.NotSaved
        if (retag == null && Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS)) return@exclusive Checked.Done(foreign(previous, track))
        val found = when (val result = client.byId(id, Lane.HIGH)) {
            is LrclibResult.Found -> result.records.firstOrNull { it.id == id }
            LrclibResult.NotFound -> null
            is LrclibResult.Transient -> return@exclusive Checked.Unavailable(result.cause)
        }
        val candidate = found?.let { Candidates.searched(listOf(it), track).firstOrNull() }
        if (found == null || candidate == null) return@exclusive Checked.Gone
        val text = found.syncedLyrics?.takeIf { candidate.synced }?.let { synced ->
            when (val lrc = LrcFormat.convert(synced, track.durationMs)) {
                is Conversion.Ready -> lrc.text
                is Conversion.Rejected -> null
            }
        }
        // The file and its ledger entries go together, even if the screen closes.
        withContext(NonCancellable) {
            when {
                // Synced lyrics over a retag check's own `.lrc`: replaced in one step, never deleted first.
                retag != null && text != null -> replaceRetagged(track, sidecar, retag, text, id)
                // Plain lyrics for the AI: the ledger first, then KJB's own `.lrc` goes, only while it is still exactly
                // what KJB wrote; when the ledger can't be saved, it stays.
                retag != null -> when {
                    !record(retag, track, LyricsStatus.PLAIN_ONLY, id, durationMatched = true) -> Checked.NotSaved
                    !clearRetagged(sidecar, retag) -> Checked.Done(foreign(retag, track))
                    else -> Checked.Done(LyricsStatus.PLAIN_ONLY)
                }
                // A `.lrc` made during the fetch wins.
                Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS) -> Checked.Done(foreign(previous, track))
                // The user picked them: put in place whole and marked as theirs, so nothing replaces them by itself.
                text != null -> {
                    val bytes = LrcFormat.encode(text)
                    val entry = recorded(previous, track, LyricsStatus.SYNCED, id, clock(), sha256 = SidecarFile.sha256(bytes), size = bytes.size.toLong(), source = LyricsSource.LRCLIB)
                    if (placeMine(ledger, writes, sidecar, bytes, previous, entry, replace = false, log, writeBytes)) Checked.Done(LyricsStatus.SYNCED) else Checked.NotSaved
                }
                record(previous, track, LyricsStatus.PLAIN_ONLY, id, durationMatched = true) -> Checked.Done(LyricsStatus.PLAIN_ONLY)
                else -> Checked.NotSaved
            }
        }
    }

    /**
     * "None of these": the song at [audioPath] is not found, so the AI may take it, and no candidates are offered for it
     * again. A book's part ([isBook]) is left as it is, its entry and any `.lrc` beside it: nothing changed.
     */
    suspend fun decline(audioPath: String): Checked = exclusive(audioPath) {
        if (isBook(audioPath)) return@exclusive Checked.Changed
        val previous = ledger.entry(audioPath)?.takeIf { it.status == LyricsStatus.NEEDS_CHECK } ?: return@exclusive Checked.Changed
        val sidecar = LrcFormat.sidecarPath(audioPath)?.let { File(it).toPath() }?.takeIf { previous.retagCheck && Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
        withContext(NonCancellable) {
            when {
                // The ledger first: if it can't be saved, the lyrics stay as they are.
                !record(previous, previous.track, LyricsStatus.NOT_FOUND, declined = true) -> Checked.NotSaved
                // A retag check's own lyrics are not the song either: KJB's `.lrc` goes, while it is still exactly what
                // KJB wrote. One changed since is someone else's now, and stays.
                sidecar != null && !clearRetagged(sidecar, previous) -> Checked.Done(foreign(previous, previous.track))
                else -> Checked.Done(LyricsStatus.NOT_FOUND)
            }
        }
    }

    /**
     * The user picked other synced lyrics for a retag check: KJB's own `.lrc`, still exactly as KJB wrote it, is replaced
     * in one step and the lyrics are the user's ([placeMine]). When the write fails, the `.lrc` and the ledger stay as
     * they were. One changed since is someone else's, and stays.
     */
    private suspend fun replaceRetagged(track: LocalTrack, sidecar: Path, previous: LedgerEntry, text: String, id: Long): Checked {
        val sha256 = previous.sha256
        if (sha256 == null || SidecarFile.compare(sidecar, sha256, log) != Compared.SAME) return Checked.Done(foreign(previous, track))
        val bytes = LrcFormat.encode(text)
        val entry = recorded(previous, track, LyricsStatus.SYNCED, id, clock(), sha256 = SidecarFile.sha256(bytes), size = bytes.size.toLong(), source = LyricsSource.LRCLIB)
        return if (placeMine(ledger, writes, sidecar, bytes, previous, entry, replace = true, log, writeBytes)) Checked.Done(LyricsStatus.SYNCED) else Checked.NotSaved
    }

    /** Deletes a retag check's own `.lrc`, only while it is still exactly what KJB wrote. False when it stays. */
    private fun clearRetagged(sidecar: Path, entry: LedgerEntry): Boolean {
        val sha256 = entry.sha256 ?: return false
        return when (SidecarFile.compare(sidecar, sha256, log)) {
            Compared.SAME -> SidecarFile.delete(sidecar, writes, log) == Removal.REMOVED
            Compared.MISSING -> true
            Compared.CHANGED, Compared.UNREADABLE -> false
        }
    }

    /** "Show lyrics": the first [PREVIEW_LINES] lines of record [id], asked for once. Shown, never stored or logged. */
    suspend fun preview(id: Long): LyricsPreview = when (val result = client.byId(id, Lane.HIGH)) {
        is LrclibResult.Found ->
            result.records.firstOrNull { it.id == id }?.let(::firstLines)?.takeIf { it.isNotEmpty() }?.let(LyricsPreview::Lines)
                ?: LyricsPreview.None
        LrclibResult.NotFound -> LyricsPreview.None
        is LrclibResult.Transient -> LyricsPreview.Unavailable(result.cause)
    }

    /**
     * "Search myself": what LRCLIB has for [text] (`q=`, asked once) that fits [track] ([Candidates.searched]). Nothing
     * for a book's part ([isBook]), and LRCLIB is not asked.
     */
    suspend fun search(track: LocalTrack, text: String): Searched {
        val words = text.trim().take(MAX_SEARCH_CHARS)
        if (words.isEmpty() || isBook(track.path)) return Searched.Found(emptyList())
        return when (val result = client.search(words, null, Lane.HIGH)) {
            is LrclibResult.Found -> Searched.Found(Candidates.searched(result.records, track))
            LrclibResult.NotFound -> Searched.Found(emptyList())
            is LrclibResult.Transient -> Searched.Unavailable(result.cause)
        }
    }

    private fun firstLines(record: LrclibRecord): List<String> {
        val lines = if (record.hasSyncedLyrics) LrcFormat.parseLrclib(record.syncedLyrics.orEmpty()).map { it.text } else record.plainLyrics.orEmpty().lines()
        return lines.map(String::trim).filter { it.isNotEmpty() }.take(PREVIEW_LINES)
    }

    /**
     * The audio file at [audioPath] left its place: the user moved it to the phone's trash from KJB, and MediaStore
     * confirmed IS_TRASHED, or deleted it for good in Tools > Trash after another app moved it there. The `.lrc` KJB
     * wrote for it is deleted as [remove] deletes it (only while byte for byte what KJB wrote), then its ledger entry
     * goes, so a song restored from the trash later is new to KJB. A `.lrc` KJB did not write, or one changed since,
     * stays. The entry stays when the `.lrc` could not be deleted (FAILED), so it can still be removed from the app.
     */
    suspend fun trashed(audioPath: String): Removal = exclusive(audioPath) {
        val entry = ledger.entry(audioPath)
        if (entry == null) return@exclusive Removal.NOT_REMOVABLE
        val sha256 = entry.sha256
        val sidecar = LrcFormat.sidecarPath(audioPath)?.let { File(it).toPath() }
        // The deletion and the ledger go together, even if the screen closes.
        withContext(NonCancellable) {
            val removal = if (!canRemove(entry) || sha256 == null || sidecar == null) {
                Removal.NOT_REMOVABLE
            } else {
                when (SidecarFile.compare(sidecar, sha256) {}) {
                    Compared.SAME -> {
                        if (!ledger.put(entry.removed(clock()))) {
                            Removal.FAILED
                        } else {
                            val deleted = when (SidecarFile.compare(sidecar, sha256) {}) {
                                Compared.SAME -> SidecarFile.delete(sidecar, writes) {}
                                Compared.MISSING -> Removal.ALREADY_GONE
                                Compared.CHANGED -> Removal.CHANGED
                                Compared.UNREADABLE -> Removal.FAILED
                            }
                            if ((deleted == Removal.CHANGED || deleted == Removal.FAILED) && !ledger.put(entry)) {
                                warn("trash cleanup: 1 entry not restored")
                            }
                            deleted
                        }
                    }
                    Compared.MISSING -> Removal.ALREADY_GONE
                    Compared.CHANGED -> Removal.CHANGED
                    Compared.UNREADABLE -> Removal.FAILED
                }
            }
            if (removal != Removal.FAILED && !ledger.drop(audioPath)) log("trash cleanup: 1 entry not dropped")
            log("trash cleanup: ${if (removal == Removal.REMOVED) 1 else 0} sidecars removed")
            removal
        }
    }

    /**
     * Deletes the `.lrc` KJB wrote next to the audio file at [audioPath], only if it is
     * still byte for byte what KJB wrote, and records [LyricsStatus.REMOVED]. A file
     * already gone is only recorded as removed. See [canRemove].
     */
    suspend fun remove(audioPath: String): Removal = exclusive(audioPath) {
        val entry = ledger.entry(audioPath)?.takeIf(::canRemove)
        val sha256 = entry?.sha256
        val sidecar = LrcFormat.sidecarPath(audioPath)?.let { File(it).toPath() }
        if (entry == null || sha256 == null || sidecar == null) return@exclusive Removal.NOT_REMOVABLE
        withContext(NonCancellable) {
            // The deletion and its ledger entry go together, even if the screen closes.
            when (SidecarFile.compare(sidecar, sha256, log)) {
                Compared.SAME -> deleteRemoved(entry, sidecar, sha256)
                Compared.MISSING -> if (ledger.put(entry.removed(clock()))) Removal.ALREADY_GONE else Removal.FAILED
                Compared.CHANGED -> Removal.CHANGED
                Compared.UNREADABLE -> Removal.FAILED
            }
        }
    }

    /**
     * REMOVED is stored before the file goes: deleted without it, the file would be looked up
     * and written again. The file is then checked once more and deleted only if it is still
     * exactly what KJB wrote; a file that stays gets its entry back.
     */
    private suspend fun deleteRemoved(entry: LedgerEntry, sidecar: Path, sha256: String): Removal {
        if (!ledger.put(entry.removed(clock()))) return Removal.FAILED
        val removal = when (SidecarFile.compare(sidecar, sha256, log)) {
            Compared.SAME -> SidecarFile.delete(sidecar, writes, log)
            Compared.MISSING -> Removal.ALREADY_GONE
            Compared.CHANGED -> Removal.CHANGED
            Compared.UNREADABLE -> Removal.FAILED
        }
        if ((removal == Removal.CHANGED || removal == Removal.FAILED) && !ledger.put(entry)) {
            warn("lyrics: marked removed, but the lyrics file is still there; it can be removed again")
        }
        return removal
    }

    /**
     * v1 kept no hashes. A SYNCED file last modified within [ADOPT_WINDOW_MS] of its ledger
     * entry is still as v1 wrote it, so its hash is stored now and the user can remove it.
     * Running it again changes nothing. Returns how many files were adopted.
     */
    suspend fun adoptLegacy(): Int =
        ledger.ledger.first().entries.values
            .filter { it.status == LyricsStatus.SYNCED && it.sha256 == null }
            .count { adopt(it.path) }

    private suspend fun adopt(audioPath: String): Boolean = exclusive(audioPath) {
        val entry = ledger.entry(audioPath)?.takeIf { it.status == LyricsStatus.SYNCED && it.sha256 == null }
        val sidecar = LrcFormat.sidecarPath(audioPath)?.let { File(it).toPath() }
        if (entry == null || sidecar == null) return@exclusive false
        val stamp = try {
            SidecarFile.stamp(sidecar)
        } catch (e: IOException) {
            log("lyrics: a lyrics file not readable: ${e.javaClass.simpleName}")
            null
        }
        if (stamp == null || abs(stamp.modifiedAt - entry.updatedAt) > ADOPT_WINDOW_MS) return@exclusive false
        ledger.put(entry.copy(sha256 = stamp.sha256, writtenAt = stamp.modifiedAt)).also { if (it) log("lyrics: 1 file of v1 adopted") }
    }

    /** The sync editor's save and undo (LrcEdits) hold the song as a lookup does: never at the same time as one. */
    override suspend fun <T> holding(path: String, block: suspend () -> T): T = exclusive(path, block)

    /** Runs [block] once no other call (nor the tag writer) is handling [path], keeping others off it meanwhile. */
    private suspend fun <T> exclusive(path: String, block: suspend () -> T): T = locks.exclusive(path, block)

    /**
     * The lyrics the file holds in its own tags first ([tagLyrics]): synced ones Samsung Music can show are written as
     * they are, with no request. Then at most [TrackNames.MAX_REQUESTS] requests: the [TrackNames.queries] (from the
     * tags, and the file name when they say too little; a tag naming several artists ([artistNames]) by one of them
     * last), then, when they found nothing of this recording ([Verdict.unsure]), the loose searches of [settle]. Plain
     * lyrics in the tags (or synced ones Samsung could not show) still let LRCLIB's synced ones win; without those they
     * are the song's plain lyrics, for the AI to time, and nothing waits for a check.
     */
    private suspend fun lookUpAndWrite(track: LocalTrack, sidecar: Path, previous: LedgerEntry?, lane: Lane): Processed {
        val inTags = tagLyrics(track.path)
        if (inTags is TagLyrics.Synced) {
            when (val lrc = LrcFormat.convert(inTags.lrc, track.durationMs)) {
                // The file and its ledger entries go together, even if the listener moves on.
                is Conversion.Ready -> return withContext(NonCancellable) {
                    Processed(write(track, sidecar, previous, lrc.text, Written(LyricsStatus.SYNCED, LyricsSource.TAGS, lrclibId = null)))
                }
                is Conversion.Rejected -> log("lyrics: a song's own synced lyrics unusable (${lrc.problem}), kept as plain")
            }
        }
        val artists = track.artist?.let { artistNames(it) }.orEmpty()
        val fileName = File(track.path).name
        val queries = TrackNames.queries(track.artist, track.title, track.album, fileName, artists)
        // The tag's own queries come first, those by one artist alone last.
        val tagged = TrackNames.queries(track.artist, track.title, track.album, fileName).size
        val result = if (queries.isEmpty()) Lookup.Answer(Match.NotFound, emptyList(), emptySet()) else lookUp(track, queries, tagged, lane)
        return when (result) {
            // The file and its ledger entries go together, even if the listener moves on.
            is Lookup.Write -> withContext(NonCancellable) {
                Processed(write(track, sidecar, previous, result.text, Written(LyricsStatus.SYNCED, LyricsSource.LRCLIB, result.record.id)))
            }
            is Lookup.Answer ->
                if (inTags != null) {
                    Processed(outcome(previous, track, LyricsStatus.PLAIN_ONLY, durationMatched = true, plainInTags = true))
                } else {
                    val verdict = if (queries.isEmpty()) Verdict(LyricsStatus.UNIDENTIFIED) else verdict(result.match, track.durationMs / MS_PER_SECOND)
                    settle(track, previous, verdict, result, queries, lane)
                }
            is Lookup.Failed -> busy(previous, track, result.cause, plainInTags = inTags != null)
        }
    }

    /**
     * LRCLIB could not be asked: an error, tried again soon ([Retry.errorDelayMs]). With [plainInTags], the plain lyrics
     * in the file's own tags stand meanwhile, as when LRCLIB has none, and LRCLIB is asked again on the same waits.
     */
    private suspend fun busy(previous: LedgerEntry?, track: LocalTrack, cause: String, plainInTags: Boolean = false): Processed {
        log("lyrics: LRCLIB unavailable ($cause)")
        val status = if (plainInTags) {
            outcome(previous, track, LyricsStatus.PLAIN_ONLY, durationMatched = true, plainInTags = true, unasked = true)
        } else {
            outcome(previous, track, LyricsStatus.ERROR)
        }
        return Processed(status, lrclibBusy = true)
    }

    /**
     * Records LRCLIB's [verdict]. When it holds nothing of this recording, the loose searches ([TrackNames.looseQueries],
     * those the [answer] did not ask already) may find [Candidates], and so may the maybes of the lookup's own [queries]
     * ([Matcher.MAYBE_SCORE]): the song then waits for the user's check. A song the user said none of the candidates is
     * ([LedgerEntry.declined]) is not searched again, and stays not found.
     */
    private suspend fun settle(track: LocalTrack, previous: LedgerEntry?, verdict: Verdict, answer: Lookup.Answer, queries: List<TrackQuery>, lane: Lane): Processed {
        if (!verdict.unsure) return Processed(outcome(previous, track, verdict.status, verdict.lrclibId, verdict.durationMatched, retime = verdict.retime))
        if (previous?.declined == true) return Processed(outcome(previous, track, LyricsStatus.NOT_FOUND))
        var records = answer.records
        for (text in TrackNames.looseQueries(track.title, File(track.path).name)) {
            if (TrackNames.normalize(text) in answer.searched) continue
            when (val result = withRetries { client.search(text, null, lane) }) {
                is LrclibResult.Transient -> return busy(previous, track, result.cause)
                LrclibResult.NotFound -> Unit
                is LrclibResult.Found -> records = records + result.records
            }
        }
        val candidates = Candidates.offered(records.distinctBy { it.id }, track, queries)
        if (candidates.isEmpty()) return Processed(outcome(previous, track, verdict.status, verdict.lrclibId, verdict.durationMatched))
        return Processed(outcome(previous, track, LyricsStatus.NEEDS_CHECK, candidates = candidates))
    }

    /** The AI's [result] for [track], which waits for it and has no `.lrc`: its lyrics written (validated first), or its verdict recorded. */
    private suspend fun recordAiResult(track: LocalTrack, sidecar: Path, previous: LedgerEntry, result: AiResult): LyricsStatus {
        // The LRCLIB record and what it said about the duration stay, so a failed run can be tried again the same way.
        fun ai(status: LyricsStatus, agreement: Double? = null, reason: String? = null) =
            Written(status, LyricsSource.AI, previous.lrclibId, previous.durationMatched, agreement, reason)
        return when (result) {
            is AiResult.Transcribed -> writeAi(track, sidecar, previous, result.lrc, ai(LyricsStatus.AI_TRANSCRIBED))
            is AiResult.Aligned -> writeAi(track, sidecar, previous, result.lrc, ai(LyricsStatus.AI_ALIGNED, result.agreement))
            is AiResult.Instrumental -> verdict(previous, track, ai(LyricsStatus.AI_INSTRUMENTAL))
            is AiResult.Rejected -> verdict(previous, track, ai(LyricsStatus.AI_REJECTED, result.agreement, result.reason.name))
            is AiResult.Failed -> verdict(previous, track, ai(LyricsStatus.AI_FAILED))
        }
    }

    /** The AI's lyrics, checked once more with Samsung's rules before anything is written (the engine checked them too). */
    private suspend fun writeAi(track: LocalTrack, sidecar: Path, previous: LedgerEntry, text: String, written: Written): LyricsStatus {
        val problem = LrcFormat.validate(text, track.durationMs) ?: return write(track, sidecar, previous, text, written)
        log("lyrics: AI lyrics unusable ($problem)")
        return verdict(previous, track, written.copy(status = LyricsStatus.AI_REJECTED, aiReason = RejectReason.INVALID_LRC.name))
    }

    /** An AI verdict without a file. */
    private suspend fun verdict(previous: LedgerEntry, track: LocalTrack, written: Written): LyricsStatus =
        outcome(previous, track, written.status, written.lrclibId, written.durationMatched, written.agreement, written.aiReason)

    /** What a write records once its file is complete: [status] (a written one), who made the lyrics, and what stays from the entry before. */
    private data class Written(
        val status: LyricsStatus,
        val source: LyricsSource,
        val lrclibId: Long?,
        val durationMatched: Boolean? = null,
        val agreement: Double? = null,
        /** Why the AI rejected its lyrics ([LedgerEntry.aiReason]). */
        val aiReason: String? = null,
    )

    /** A write that made no file: LRCLIB lyrics are looked up again after a while, the AI's song waits for its next try. */
    private suspend fun notWritten(previous: LedgerEntry?, track: LocalTrack, written: Written): LyricsStatus =
        if (written.source == LyricsSource.AI) {
            outcome(previous, track, LyricsStatus.AI_FAILED, written.lrclibId, written.durationMatched)
        } else {
            outcome(previous, track, LyricsStatus.ERROR)
        }

    /**
     * Writes [text] at [sidecar]. The ledger first gets a WRITING entry with the text, hash
     * and size of the exact bytes, so a write the app's death interrupts can be told from a
     * file someone else made ([reconcile]); when that entry cannot be stored, no file is made.
     */
    private suspend fun write(track: LocalTrack, sidecar: Path, previous: LedgerEntry?, text: String, written: Written): LyricsStatus {
        val bytes = LrcFormat.encode(text)
        val sha256 = SidecarFile.sha256(bytes)
        val size = bytes.size.toLong()
        val marker = recorded(
            previous, track, LyricsStatus.WRITING, written.lrclibId, clock(), written.durationMatched,
            sha256 = sha256, size = size, pendingText = text, source = written.source, agreement = written.agreement,
        )
        if (!ledger.put(marker)) {
            log("lyrics: ledger not writable, no lyrics written")
            return notWritten(previous, track, written)
        }
        return when (SidecarFile.create(sidecar, bytes, writes, log, writeBytes)) {
            Created.YES -> {
                // Should this entry be lost, the marker stays and reconcile finds the file complete.
                record(
                    previous, track, written.status, written.lrclibId, written.durationMatched,
                    sha256 = sha256, size = size, source = written.source, agreement = written.agreement,
                )
                written.status
            }
            Created.ALREADY_THERE -> keepForeign(previous, track, marker)
            Created.FAILED ->
                if (Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS)) {
                    // The partial file could not be deleted: the marker stays, so reconcile deletes it and tries again.
                    log("lyrics: partial lyrics file left, settled next time")
                    LyricsStatus.WRITING
                } else {
                    notWritten(previous, track, written)
                }
        }
    }

    /**
     * Records EXISTING over the WRITING [marker] for a `.lrc` KJB did not write. If that
     * cannot be stored, the marker loses its text instead, so reconcile can never take the
     * file for KJB's own partial and delete it.
     */
    private suspend fun keepForeign(previous: LedgerEntry?, track: LocalTrack, marker: LedgerEntry): LyricsStatus {
        val status = foreignStatus(track)
        if (!record(previous, track, status) && !ledger.put(marker.copy(pendingText = null))) {
            warn("lyrics: ledger not writable twice; a WRITING entry keeps its text, so a later look could delete a file that is not KJB's")
        }
        return status
    }

    /**
     * [marker] says a write began and its end was never recorded: the app died in between, or
     * the ledger failed. The file decides. Missing: looked up again. Complete: recorded as
     * written. KJB's own partial: deleted, then looked up again. Anything else: kept.
     */
    private suspend fun reconcile(track: LocalTrack, sidecar: Path, marker: LedgerEntry, lane: Lane): Processed {
        val left = try {
            SidecarFile.interrupted(sidecar, marker)
        } catch (e: IOException) {
            // Left as it is: settled the next time the track is seen.
            log("lyrics: a lyrics file not readable: ${e.javaClass.simpleName}")
            return Processed(LyricsStatus.WRITING)
        }
        return when (left) {
            Interrupted.MISSING -> lookUpAndWrite(track, sidecar, marker, lane)
            Interrupted.COMPLETE -> {
                // Should this entry be lost too, the marker stays and the next look finds the file complete again.
                val status = marker.writtenStatus()
                record(
                    marker, track, status, marker.lrclibId, marker.durationMatched.takeIf { marker.source == LyricsSource.AI },
                    sha256 = marker.sha256, size = marker.size, source = marker.source ?: LyricsSource.LRCLIB, agreement = marker.agreement,
                )
                Processed(status)
            }
            Interrupted.PARTIAL ->
                if (SidecarFile.deleteInterrupted(sidecar, writes, log)) lookUpAndWrite(track, sidecar, marker, lane) else Processed(LyricsStatus.WRITING)
            Interrupted.FOREIGN -> Processed(keepForeign(marker, track, marker))
        }
    }

    /**
     * [marker] began a whole-file write of the user's lyrics ([placeMine]) whose end was never recorded. The rename is
     * one step, so the `.lrc` is the new file or the one before: the new one is the user's lyrics as meant; the one
     * before (or none, where there was none) brings its entry back; anything else is left as it is, kept as the user's
     * (Synced or Lyrics by what it holds).
     * Never a delete of the `.lrc`, never a lookup; only the temporary file the marker names goes. Should the entry not
     * be stored, the next look tries again.
     */
    private suspend fun settleMine(track: LocalTrack, sidecar: Path, marker: LedgerEntry): Processed? {
        val whole = marker.whole
        whole?.temp?.let { SidecarFile.deleteTemp(sidecar, it, writes, log) }
        val there = Files.exists(sidecar, LinkOption.NOFOLLOW_LINKS)
        val onDisk = try {
            if (there) SidecarFile.stamp(sidecar)?.sha256 else null
        } catch (e: IOException) {
            log("lyrics: a lyrics file not readable: ${e.javaClass.simpleName}")
            return Processed(LyricsStatus.WRITING)
        }
        val asBefore = whole != null && if (there) onDisk != null && onDisk == whole.oldSha256 else whole.oldSha256 == null
        val settled = when {
            there && onDisk != null && onDisk == marker.sha256 -> marker.copy(status = LyricsStatus.SYNCED, whole = null)
            asBefore -> whole?.before
            // Synced or Lyrics by what the file holds, as any lyrics file KJB did not write.
            else -> recorded(marker, track, foreignStatus(track), marker.lrclibId, clock()).copy(mine = true)
        }
        // The song had no entry before: it has none again.
        if (settled == null) return if (ledger.drop(marker.path)) null else Processed(LyricsStatus.WRITING)
        return Processed(if (ledger.put(settled)) settled.status else LyricsStatus.WRITING)
    }

    /** What LRCLIB's answer means for the ledger. [retime]: lyrics of another length the AI times anew ([LedgerEntry.retime]). */
    private data class Verdict(val status: LyricsStatus, val lrclibId: Long? = null, val durationMatched: Boolean? = null, val retime: Boolean = false) {
        /** Nothing of this recording's lyrics: a loose search may still find some for the user to check. */
        val unsure: Boolean get() = when (status) {
            LyricsStatus.NOT_FOUND, LyricsStatus.DURATION_MISMATCH, LyricsStatus.UNIDENTIFIED -> true
            LyricsStatus.PLAIN_ONLY -> durationMatched == false && !retime
            else -> false
        }
    }

    /**
     * [match] for a song of [seconds]. Lyrics of the song only of another length, at most [RETIME_MAX_SECONDS] off, are
     * left for the AI to time anew when its add-on is there ([aiTimes]): plain lyrics, as LRCLIB's of this recording
     * are, only marked [Verdict.retime]. Otherwise, or further off, another length is as it was.
     */
    private fun verdict(match: Match, seconds: Double): Verdict = when (match) {
        is Match.Instrumental -> Verdict(LyricsStatus.INSTRUMENTAL, match.record.id)
        is Match.DurationMismatch ->
            if (retimes(match.record, seconds)) {
                Verdict(LyricsStatus.PLAIN_ONLY, match.record.id, durationMatched = false, retime = true)
            } else {
                Verdict(LyricsStatus.DURATION_MISMATCH, match.record.id)
            }
        is Match.PlainOnly ->
            Verdict(LyricsStatus.PLAIN_ONLY, match.record.id, match.durationMatched, retime = !match.durationMatched && retimes(match.record, seconds))
        // Synced lyrics Samsung could not show (the reason is logged by firstWritable): their text is still worth keeping for v2.
        is Match.Synced ->
            if (match.record.hasPlainLyrics) Verdict(LyricsStatus.PLAIN_ONLY, match.record.id, durationMatched = true) else Verdict(LyricsStatus.NOT_FOUND)
        Match.NotFound -> Verdict(LyricsStatus.NOT_FOUND)
    }

    /** [record] is a little off a song of [seconds] ([RETIME_MAX_SECONDS]), and the AI add-on is there to time it anew. */
    private fun retimes(record: LrclibRecord, seconds: Double): Boolean =
        record.duration?.let { abs(it - seconds) <= RETIME_MAX_SECONDS } == true && aiTimes()

    private sealed interface Lookup {
        data class Write(val record: LrclibRecord, val text: String) : Lookup

        /** LRCLIB answered every query; nothing writable. [records]: all it gave; [searched]: the `q=` texts asked, normalised. */
        data class Answer(val match: Match, val records: List<LrclibRecord>, val searched: Set<String>) : Lookup

        data class Failed(val cause: String) : Lookup
    }

    /**
     * Queries in order, `/api/get` then `/api/search` each, until synced lyrics Samsung can
     * show turn up. Records gathered so far are matched again after every answer, against the first [tagged] queries
     * (the tag's own) and those asked so far: a record that only names one artist of several ([TrackNames.queries]' last
     * queries) counts once that artist is asked for, after the whole tag missed.
     */
    private suspend fun lookUp(track: LocalTrack, queries: List<TrackQuery>, tagged: Int, lane: Lane): Lookup {
        val durationSeconds = track.durationMs / MS_PER_SECOND
        var pool = Pool(emptyList(), emptySet())
        for ((index, query) in queries.withIndex()) {
            val counted = queries.take(maxOf(tagged, index + 1))
            for (request in requests(query, track.durationMs, lane)) {
                when (val result = withRetries(request)) {
                    is LrclibResult.Transient -> return Lookup.Failed(result.cause)
                    LrclibResult.NotFound -> Unit
                    is LrclibResult.Found -> pool = pool.with(result.records)
                }
                val (write, checked) = firstWritable(pool, counted, track.durationMs)
                if (write != null) return write
                pool = checked
            }
        }
        val searched = queries.filter { it.artist == null }.map { TrackNames.normalize(it.title) }.toSet()
        return Lookup.Answer(Matcher.match(pool.usable(), queries, durationSeconds), pool.usable(), searched)
    }

    private fun requests(query: TrackQuery, durationMs: Long, lane: Lane): List<suspend () -> LrclibResult> = buildList {
        val artist = query.artist
        if (artist != null && durationMs > 0) {
            add { client.get(artist, query.title, query.album, (durationMs / MS_PER_SECOND).roundToLong(), lane) }
        }
        add { client.search(query.title, query.artist, lane) }
    }

    /** Records seen so far (first copy of each id) and ids whose synced lyrics Samsung could not show. */
    private data class Pool(val records: List<LrclibRecord>, val unusableSynced: Set<Long>) {
        fun with(found: List<LrclibRecord>): Pool =
            copy(records = records + found.filter { new -> records.none { it.id == new.id } }.distinctBy { it.id })

        /** Records as the matcher should see them: unusable synced lyrics count as absent. */
        fun usable(): List<LrclibRecord> = records.map { if (it.id in unusableSynced) it.copy(syncedLyrics = null) else it }
    }

    /** The best synced candidate that passes [LrcFormat] validation, and the pool with the failures marked. */
    private fun firstWritable(pool: Pool, queries: List<TrackQuery>, durationMs: Long): Pair<Lookup.Write?, Pool> {
        var current = pool
        while (true) {
            val match = Matcher.match(current.usable(), queries, durationMs / MS_PER_SECOND)
            if (match !is Match.Synced) return null to current
            when (val lrc = LrcFormat.convert(match.record.syncedLyrics.orEmpty(), durationMs)) {
                is Conversion.Ready -> return Lookup.Write(match.record, lrc.text) to current
                is Conversion.Rejected -> {
                    log("lyrics: an LRCLIB record's synced lyrics unusable (${lrc.problem})")
                    current = current.copy(unusableSynced = current.unusableSynced + match.record.id)
                }
            }
        }
    }

    /** Up to [Retry.SESSION_ATTEMPTS] tries while LRCLIB is busy, waiting 2, 4, 8 s (with jitter) between them. */
    private suspend fun withRetries(request: suspend () -> LrclibResult): LrclibResult {
        var attempt = 1
        while (true) {
            val result = request()
            if (result !is LrclibResult.Transient || attempt == Retry.SESSION_ATTEMPTS) return result
            val wait = Retry.sessionDelayMs(attempt, random.nextDouble())
            log("LRCLIB busy (${result.cause}), retry $attempt in $wait ms")
            delay(wait)
            attempt++
        }
    }

    private suspend fun record(
        previous: LedgerEntry?,
        track: LocalTrack,
        status: LyricsStatus,
        lrclibId: Long? = null,
        durationMatched: Boolean? = null,
        sha256: String? = null,
        size: Long? = null,
        source: LyricsSource? = null,
        agreement: Double? = null,
        aiReason: String? = null,
        candidates: List<Candidate> = emptyList(),
        declined: Boolean = false,
        plainInTags: Boolean = false,
        retime: Boolean = false,
        unasked: Boolean = false,
    ): Boolean {
        val entry = recorded(
            previous, track, status, lrclibId, clock(), durationMatched, sha256, size, source = source, agreement = agreement,
            aiReason = aiReason, candidates = candidates, declined = declined, plainInTags = plainInTags, retime = retime,
            unasked = unasked,
        )
        val stored = ledger.put(entry)
        log("lyrics: $status${if (stored) "" else ", not stored"}")
        detail("lyrics: $status${lrclibId?.let { " (LRCLIB $it)" }.orEmpty()}")
        return stored
    }

    /**
     * [record] where a ledger failure needs nothing more: the entry stays as it was, so the
     * track is simply handled again the next time it is seen. Returns [status].
     */
    /**
     * [track] has a `.lrc`: its status when that is lyrics KJB wrote; else the file is one KJB did not write, read again
     * each time (when the song plays, on a library read), and recorded again only when what it holds changed: timed lines
     * over plain ones, or back. A lyrics file on disk always wins.
     */
    private suspend fun onDisk(previous: LedgerEntry?, track: LocalTrack): LyricsStatus {
        val status = previous?.status
        if (status != null && status in ON_DISK && status !in FOREIGN) return status
        val now = foreignStatus(track)
        return if (now == status) now else outcome(previous, track, now)
    }

    /** Records [track]'s `.lrc` as one KJB did not write, by what it holds ([foreignStatus]). */
    private suspend fun foreign(previous: LedgerEntry?, track: LocalTrack): LyricsStatus = outcome(previous, track, foreignStatus(track))

    /**
     * What [track]'s `.lrc`, one KJB did not write, holds: [LyricsStatus.EXISTING] for timed lines, or when it cannot be
     * read (a link, too large); [LyricsStatus.EXISTING_PLAIN] for plain lyrics. Blocking.
     */
    private fun foreignStatus(track: LocalTrack): LyricsStatus {
        val path = LrcFormat.sidecarPath(track.path) ?: return LyricsStatus.EXISTING
        val bytes = try {
            readSidecar(File(path).toPath())
        } catch (e: IOException) {
            log("lyrics: a lyrics file not readable: ${e.javaClass.simpleName}")
            null
        }
        return if (bytes == null || LrcFormat.timed(bytes.decodeToString())) LyricsStatus.EXISTING else LyricsStatus.EXISTING_PLAIN
    }

    private suspend fun outcome(
        previous: LedgerEntry?,
        track: LocalTrack,
        status: LyricsStatus,
        lrclibId: Long? = null,
        durationMatched: Boolean? = null,
        agreement: Double? = null,
        aiReason: String? = null,
        candidates: List<Candidate> = emptyList(),
        plainInTags: Boolean = false,
        retime: Boolean = false,
        unasked: Boolean = false,
    ): LyricsStatus {
        record(
            previous, track, status, lrclibId, durationMatched, agreement = agreement, aiReason = aiReason, candidates = candidates,
            plainInTags = plainInTags, retime = retime, unasked = unasked,
        )
        return status
    }

    private companion object {
        const val MS_PER_SECOND: Double = 1_000.0

        /**
         * LRCLIB's lyrics at most this far off the song's length are timed anew by the AI ([aiTimes]): an intro or an
         * ending of another cut. Further off, the words likely differ too (another version).
         */
        const val RETIME_MAX_SECONDS: Double = 15.0

        /** "Show lyrics" shows this many lines. */
        const val PREVIEW_LINES: Int = 4

        /** A search the user types is cut to this many characters. */
        const val MAX_SEARCH_CHARS: Int = 200

        /** How far a v1 file's modification time may be from its ledger entry to count as untouched since. */
        const val ADOPT_WINDOW_MS: Long = 120_000

        /** Statuses that mean a `.lrc` is on disk: decided by the file, never by the schedule. */
        /** A `.lrc` KJB did not write: read again each time, as what it holds may change. */
        private val FOREIGN: Set<LyricsStatus> = setOf(LyricsStatus.EXISTING, LyricsStatus.EXISTING_PLAIN)

        val ON_DISK: Set<LyricsStatus> = setOf(LyricsStatus.SYNCED, LyricsStatus.EXISTING, LyricsStatus.EXISTING_PLAIN, LyricsStatus.AI_TRANSCRIBED, LyricsStatus.AI_ALIGNED)
    }
}

internal enum class Created { YES, ALREADY_THERE, FAILED }

/** A `.lrc` compared with the bytes KJB wrote there. */
internal enum class Compared { SAME, CHANGED, MISSING, UNREADABLE }

/** What a write the app's death interrupted left at the `.lrc` path. */
internal enum class Interrupted {
    MISSING,

    /** All the bytes: only the ledger entry saying so was lost. */
    COMPLETE,

    /** A strict prefix of the bytes being written (empty included): KJB's own, cut short. */
    PARTIAL,

    /** Not what the write would have left (other bytes, a link or a folder), or the marker cannot tell. */
    FOREIGN,
}

/**
 * The one way KJB puts lyrics the user chose in place as a song's `.lrc`, marked as theirs ([LedgerEntry.mine]): the
 * sync editor's Save ([LrcEdits]) and a pick in Check these ([LyricsPipeline.choose]). The caller holds the song.
 *
 * A WRITING marker goes into the ledger first, marked as the user's, with the new bytes' hash and size, [entry] as it is
 * to be, the temporary file's name, the old `.lrc`'s hash ([replace]) and [before] ([LedgerEntry.whole]); none stored,
 * nothing is written. The bytes then go into that temporary file beside the `.lrc`, synced, and are renamed into place in
 * one step ([SidecarFile.putWhole]): the `.lrc` is never deleted first nor holds part of them. Then [entry] replaces the
 * marker. Should the app die, or the ledger fail, before that, the next start settles the marker by the `.lrc` alone
 * ([LyricsPipeline.finishInterrupted]). When the bytes can't be put in place, [before] comes back. True when the `.lrc`
 * holds the bytes, as the user's or soon to be.
 */
internal suspend fun placeMine(
    ledger: LedgerStore,
    writes: SharedWrites,
    sidecar: Path,
    bytes: ByteArray,
    before: LedgerEntry?,
    entry: LedgerEntry,
    replace: Boolean,
    log: (String) -> Unit,
    writeBytes: (FileChannel, ByteBuffer) -> Unit = SidecarFile::writeFully,
): Boolean {
    if (!writes.allows(if (replace) SharedWrite.LRC_REPLACE else SharedWrite.LRC_CREATE, sidecar.toString())) return false
    val old = if (replace) {
        try {
            SidecarFile.stamp(sidecar)?.sha256
        } catch (e: IOException) {
            log("lyrics: not written, the file before not read (${e.javaClass.simpleName})")
            return false
        }
    } else {
        null
    }
    val mine = entry.copy(mine = true)
    val marker = mine.copy(status = LyricsStatus.WRITING, pendingText = null, whole = WholeWrite(SidecarFile.temp(sidecar).fileName.toString(), old, before))
    if (!ledger.put(marker)) {
        log("lyrics: not written, the ledger not marked")
        return false
    }
    try {
        SidecarFile.putWhole(sidecar, bytes, replace, writeBytes)
    } catch (e: IOException) {
        log("lyrics: not written (${e.javaClass.simpleName}), the file before stays")
        if (!(if (before != null) ledger.put(before) else ledger.drop(entry.path))) log("lyrics: the entry before not put back")
        return false
    }
    if (!ledger.put(mine)) log("lyrics: written, the ledger settles it at the next start")
    return true
}

/**
 * Every file operation on `.lrc` files. KJB deletes exactly three kinds of file, all here:
 * a partial `.lrc` the same [create] call just made; (by [delete], when the user asks) a `.lrc`
 * KJB wrote whose bytes still have the hash it recorded; and (by [deleteInterrupted]) the
 * partial `.lrc` of KJB's own write that the app's death cut short. Each create and delete asks [SharedWrites]
 * first, and changes nothing when refused.
 */
internal object SidecarFile {
    /** Larger than any lyrics file; such a file is not one KJB wrote. */
    private const val MAX_BYTES: Long = 1024 * 1024

    private const val TEMP = ".kjb-tmp"

    /** A file's content hash and modification time. */
    data class Stamp(val sha256: String, val modifiedAt: Long)

    /**
     * Creates [path] holding [bytes], only if nothing at all is there: CREATE_NEW is
     * O_CREAT|O_EXCL, so an existing file, folder or symbolic link (dangling or not) makes it
     * fail, and the check and the create are one step. The bytes are synced to storage.
     */
    fun create(
        path: Path,
        bytes: ByteArray,
        writes: SharedWrites,
        log: (String) -> Unit,
        write: (FileChannel, ByteBuffer) -> Unit = ::writeFully,
    ): Created {
        if (!writes.allows(SharedWrite.LRC_CREATE, path.toString())) return Created.FAILED
        val channel = try {
            FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        } catch (_: FileAlreadyExistsException) {
            log("lyrics: a lyrics file appeared during the lookup, kept as it is")
            return Created.ALREADY_THERE
        } catch (e: IOException) {
            log("lyrics: a lyrics file not created: ${e.javaClass.simpleName}")
            return Created.FAILED
        }
        return try {
            channel.use {
                write(it, ByteBuffer.wrap(bytes))
                it.force(true)
            }
            Created.YES
        } catch (e: IOException) {
            log("lyrics: a lyrics file not written: ${e.javaClass.simpleName}")
            deletePartial(path, log)
            Created.FAILED
        } catch (e: Throwable) {
            // Anything else (a cancellation, an Error) still leaves no partial file, and goes on up.
            log("lyrics: a lyrics file not written: ${e.javaClass.simpleName}")
            deletePartial(path, log)
            throw e
        }
    }

    /** Whether [path] is a regular file (never through a link) whose bytes hash to [sha256]. */
    fun compare(path: Path, sha256: String, log: (String) -> Unit): Compared {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            log("lyrics: a lyrics file gone already")
            return Compared.MISSING
        }
        val stamp = try {
            stamp(path)
        } catch (e: IOException) {
            log("lyrics: a lyrics file not readable: ${e.javaClass.simpleName}")
            return Compared.UNREADABLE
        }
        if (stamp?.sha256 == sha256) return Compared.SAME
        log("lyrics: a lyrics file changed outside KJB, left alone")
        return Compared.CHANGED
    }

    /**
     * Deletes [path], which [compare] just found unchanged: REMOVED, ALREADY_GONE, or FAILED
     * while the file is still there (also when [writes] refuses). The file is not held open from the hash to the delete:
     * only another app rewriting this very `.lrc` in those microseconds could lose its change,
     * which is not worth the complexity.
     */
    fun delete(path: Path, writes: SharedWrites, log: (String) -> Unit): Removal {
        if (!writes.allows(SharedWrite.LRC_DELETE, path.toString())) return Removal.FAILED
        return try {
            Files.delete(path)
            log("lyrics: a lyrics file removed")
            Removal.REMOVED
        } catch (_: NoSuchFileException) {
            log("lyrics: a lyrics file gone already")
            Removal.ALREADY_GONE
        } catch (e: IOException) {
            log("lyrics: a lyrics file not removed: ${e.javaClass.simpleName}")
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) Removal.FAILED else Removal.ALREADY_GONE
        }
    }

    /**
     * What the write [marker] ([LyricsStatus.WRITING]) describes left at [path], judged by the
     * bytes alone: all of them, or a strict prefix of them, or anything else. A marker without
     * its text cannot tell a prefix, so nothing is KJB's then.
     */
    fun interrupted(path: Path, marker: LedgerEntry): Interrupted {
        val attributes = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return Interrupted.MISSING
        }
        val pending = marker.pendingText?.let(LrcFormat::encode)
        val size = attributes.size()
        if (!attributes.isRegularFile || pending == null || size > pending.size || size > MAX_BYTES) return Interrupted.FOREIGN
        // Read no further than the size just seen (more means the file grew: not a write that died), never through a link.
        val bytes = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { readCapped(it, size.toInt()) } ?: return Interrupted.FOREIGN
        return when {
            sha256(bytes) == marker.sha256 -> Interrupted.COMPLETE
            bytes.size < pending.size && bytes.contentEquals(pending.copyOf(bytes.size)) -> Interrupted.PARTIAL
            else -> Interrupted.FOREIGN
        }
    }

    /** Deletes the partial file [interrupted] found at [path]; true when it is gone, false when it stays (or [writes] refuses). */
    fun deleteInterrupted(path: Path, writes: SharedWrites, log: (String) -> Unit): Boolean {
        if (!writes.allows(SharedWrite.LRC_DELETE, path.toString())) return false
        return try {
            Files.deleteIfExists(path)
            log("lyrics: the partial lyrics file of an interrupted write removed")
            true
        } catch (e: IOException) {
            log("lyrics: the partial lyrics file of an interrupted write not removed: ${e.javaClass.simpleName}")
            false
        }
    }

    /** The hash and modification time of the regular file at [path]; null for anything else (missing, a link, too large). */
    fun stamp(path: Path): Stamp? {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_BYTES) return null
        val modifiedAt = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis()
        return Stamp(sha256(Files.readAllBytes(path)), modifiedAt)
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    fun writeFully(channel: FileChannel, buffer: ByteBuffer) {
        while (buffer.hasRemaining()) channel.write(buffer)
    }

    /** Where a whole-file write of [path] goes first ([putWhole]): hidden, beside it, so the rename stays on one file system. */
    fun temp(path: Path): Path = path.resolveSibling(".${path.fileName}$TEMP")

    /** Whether a file named [name] is a temporary file of a whole-file write ([temp]). */
    fun isTemp(name: String): Boolean = name.startsWith(".") && name.endsWith(TEMP)

    /**
     * [bytes] as [path] in one step: into a temporary file beside it ([temp]; one a write the app's death cut short left
     * goes first), synced, then renamed over the regular file there ([replace]) or into place where nothing is. The file
     * is never deleted first, so it holds the old bytes or the new ones, whole. Throws an IOException, the temporary
     * file deleted, and nothing changed.
     */
    fun putWhole(path: Path, bytes: ByteArray, replace: Boolean, write: (FileChannel, ByteBuffer) -> Unit = ::writeFully) {
        val temp = temp(path)
        try {
            Files.deleteIfExists(temp)
            FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { channel ->
                write(channel, ByteBuffer.wrap(bytes))
                channel.force(true)
            }
            if (replace) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } else {
                if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) throw FileAlreadyExistsException(path.fileName.toString())
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE)
            }
        } catch (e: IOException) {
            deletePartial(temp, log = {})
            throw e
        }
    }

    /** Deletes [name], the temporary file a whole-file write of [path] named in its marker, if it is one ([isTemp]) and there. */
    fun deleteTemp(path: Path, name: String, writes: SharedWrites, log: (String) -> Unit) {
        if (!isTemp(name) || name.contains('/')) return
        val temp = path.resolveSibling(name)
        if (!writes.allows(SharedWrite.LRC_DELETE, temp.toString())) return
        try {
            Files.deleteIfExists(temp)
        } catch (e: IOException) {
            log("lyrics: temp file not removed (${e.javaClass.simpleName})")
        }
    }

    /** [path] was created by this very call (which [SharedWrites] allowed) and is incomplete: KJB's own partial file. */
    private fun deletePartial(path: Path, log: (String) -> Unit) {
        try {
            Files.deleteIfExists(path)
        } catch (e: IOException) {
            log("lyrics: a partial lyrics file not removed: ${e.javaClass.simpleName}")
        }
    }
}
