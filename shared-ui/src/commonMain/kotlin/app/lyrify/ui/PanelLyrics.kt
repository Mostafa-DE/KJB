@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import app.lyrify.books.knownBookPart
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LyricsStatus
import app.lyrify.lyrics.LrcFormat
import app.lyrify.lyrics.LrcLine
import app.lyrify.lyrics.TagLyrics
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** What the lyrics panel shows. */
@HiddenFromObjC
sealed interface PanelLyrics {
    /** Timed lines with text, in time order. */
    data class Synced(val lines: List<LrcLine>) : PanelLyrics

    /** Lyrics without times, line by line. */
    data class Plain(val lines: List<String>) : PanelLyrics

    /** No lyrics yet, and a lookup is under way or due. */
    data object Finding : PanelLyrics

    /** "No lyrics yet", with Search where lyrics are looked up ([UiFeatures.lyricsLookup]). */
    data object None : PanelLyrics

    /** A book's part: books never have lyrics, so nothing is read or looked up for one, and nothing offered. */
    data object Book : PanelLyrics
}

/** The panel for a song whose `.lrc` holds [lrc] (null without one), and whose ledger entry has [status] (null without one). */
@HiddenFromObjC
fun panelLyrics(lrc: String?, status: LyricsStatus?): PanelLyrics {
    if (lrc != null) {
        val timed = LrcFormat.parseLrclib(lrc).filter { it.text.isNotBlank() }
        if (timed.isNotEmpty()) return PanelLyrics.Synced(timed)
        val plain = plainLines(lrc)
        if (plain.isNotEmpty()) return PanelLyrics.Plain(plain)
        return PanelLyrics.None
    }
    return if (status == null || status == LyricsStatus.WRITING) PanelLyrics.Finding else PanelLyrics.None
}

/** Plain lyrics as lines: each trimmed, without empty lines and header tags (`[ar:...]`). */
@HiddenFromObjC
fun plainLines(text: String): List<String> = text.removePrefix("\uFEFF").lines().map(String::trim).filter { it.isNotEmpty() && !HEADER_TAG.matches(it) }

private val HEADER_TAG = Regex("""^\[[a-zA-Z#]+:.*]$""")

/**
 * The lyrics of the song at [path] as the views show them: its `.lrc` ([lrc] reads it) as [panelLyrics] tells it with its
 * ledger [entry]; without a file, the plain lyrics LRCLIB has for it ([plainRecord], [plain] asks) or those in its own
 * tags ([plainInTags], [tags] reads them). A [book]'s part is
 * [PanelLyrics.Book] at once: books never have lyrics, so nothing beside it is read and LRCLIB is never asked, whatever
 * its ledger still says from before it was a book. [book] null, not known yet ([knownBookPart]): null, nothing read. A song
 * no lookup is made for ([looked] false: a Camp's temporary copy, 4.3) without lyrics has none, never [PanelLyrics.Finding].
 */
@HiddenFromObjC
suspend fun songLyrics(
    path: String,
    entry: LedgerEntry?,
    book: Boolean?,
    lrc: suspend (String) -> String?,
    plain: suspend (Long) -> String?,
    tags: suspend (String) -> String?,
    looked: Boolean = true,
): PanelLyrics? {
    if (book == null) return null
    if (book) return PanelLyrics.Book
    // A song no lookup is made for: no lyrics on it are none, never still to find.
    val read = panelLyrics(lrc(path), entry?.status).let { if (it == PanelLyrics.Finding && !looked) PanelLyrics.None else it }
    if (read != PanelLyrics.None) return read
    val text = plainRecord(entry)?.let { plain(it) } ?: path.takeIf { plainInTags(entry) }?.let { tags(it) }
    return text?.let(::plainLines)?.takeIf { it.isNotEmpty() }?.let(PanelLyrics::Plain) ?: read
}

/**
 * [songLyrics] where no lookup is made and no ledger kept, as on the iPhone (u-plan.md A9): the song's `.lrc` ([lrc]
 * reads it), else what its own tags hold ([tags] reads them), timed or plain; without either none, never [PanelLyrics.Finding].
 * A `.lrc` of time stamps with no words holds no lyrics.
 */
@HiddenFromObjC
suspend fun fileLyrics(path: String, book: Boolean?, lrc: suspend (String) -> String?, tags: suspend (String) -> TagLyrics?): PanelLyrics? {
    val read = songLyrics(path, entry = null, book, lrc, plain = { null }, tags = { null }, looked = false)
        .let { if (it is PanelLyrics.Plain && it.lines.all { line -> LrcFormat.parseLrclib(line).isNotEmpty() }) PanelLyrics.None else it }
    if (read != PanelLyrics.None) return read
    return tags(path)?.let { panelLyrics(if (it is TagLyrics.Synced) it.lrc else it.words, status = null) } ?: read
}

/** Which editor the lyrics' "⋯" opens: Edit timing for synced lyrics, Make synced for plain ones. */
@HiddenFromObjC
enum class SyncAction { MAKE, EDIT }

@HiddenFromObjC
fun syncAction(lyrics: PanelLyrics?): SyncAction? = when (lyrics) {
    is PanelLyrics.Synced -> SyncAction.EDIT
    is PanelLyrics.Plain -> SyncAction.MAKE
    else -> null
}

/**
 * The line playing at [positionMs]: the last one that has started, or with others sharing its time the first of them
 * (they play together, `lineState`); -1 before the first.
 */
@HiddenFromObjC
fun currentLine(lines: List<LrcLine>, positionMs: Long): Int {
    val last = lines.indexOfLast { it.timeMs <= positionMs }
    if (last < 0) return -1
    val time = lines[last].timeMs
    return lines.indexOfFirst { it.timeMs == time }
}
