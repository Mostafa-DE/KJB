@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import app.lyrify.data.LyricsStatus
import app.lyrify.lyrics.LrcFormat
import app.lyrify.lyrics.LrcLine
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

    /** "No lyrics yet", with Search. */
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
        val plain = lrc.removePrefix("\uFEFF").lines().map(String::trim).filter { it.isNotEmpty() && !HEADER_TAG.matches(it) }
        if (plain.isNotEmpty()) return PanelLyrics.Plain(plain)
        return PanelLyrics.None
    }
    return if (status == null || status == LyricsStatus.WRITING) PanelLyrics.Finding else PanelLyrics.None
}

private val HEADER_TAG = Regex("""^\[[a-zA-Z#]+:.*]$""")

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
