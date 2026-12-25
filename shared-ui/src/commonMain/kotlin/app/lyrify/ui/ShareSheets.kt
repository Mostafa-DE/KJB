@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LyricsStatus
import app.lyrify.lyrics.LrcFormat
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.insights_share_failed
import app.lyrify.sharedui.share_as_text
import app.lyrify.sharedui.share_as_text_line
import app.lyrify.sharedui.share_failed
import app.lyrify.sharedui.share_lyrics
import app.lyrify.sharedui.share_lyrics_file
import app.lyrify.sharedui.share_lyrics_file_line
import app.lyrify.sharedui.share_no_lyrics
import app.lyrify.sharedui.share_not_found
import app.lyrify.sharedui.share_pick_lyrics
import app.lyrify.sharedui.share_pick_song
import app.lyrify.sharedui.share_song
import app.lyrify.sharedui.share_too_many
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

// Share, on both phones: how many songs go at once and how a share went, what of a song's lyrics can be shared, its words
// as text, and the menu and sheet that ask. How a share reaches the phone's share sheet is each phone's own (Android's
// ui/Share.kt, the iPhone's UiGraph.ios.kt).

// Songs

/**
 * The most songs one share carries: each costs about 0.3 KB in Android's intent and its ClipData, so 500 stay well inside
 * the 1 MB Binder buffer the share passes through; the iPhone keeps to the same. A larger selection is refused with the
 * limit in a toast, never cut short.
 */
@HiddenFromObjC
const val SHARE_SONGS_MAX: Int = 500

/** Whether [count] songs go in one share: one to [SHARE_SONGS_MAX]. */
@HiddenFromObjC
fun fitsOneShare(count: Int): Boolean = count in 1..SHARE_SONGS_MAX

/** How a share went; all but [Opened] say so in a toast. */
@HiddenFromObjC
sealed interface Shared {
    data object Opened : Shared

    /** More than [SHARE_SONGS_MAX] songs, or more than one share can carry. */
    data object TooMany : Shared

    /** [songs] of them are no longer on the phone (Android: in MediaStore): nothing was shared. */
    data class NotFound(val songs: Int) : Shared

    /** The lyrics could not be read (the `.lrc` changed, or LRCLIB could not be asked). */
    data object NoLyrics : Shared

    /** The share of [songs] songs (1 for lyrics) could not start: MediaStore gave no answer, or nothing opens a share sheet. */
    data class Failed(val songs: Int) : Shared

    /** A recap's picture could not be made or kept for the share (Insights, KJB 3.2). */
    data object NoPicture : Shared
}

/** Says what stopped a share; nothing for one that opened. */
@HiddenFromObjC
suspend fun ToastState.say(shared: Shared) {
    val text = when (shared) {
        Shared.Opened -> return
        Shared.TooMany -> getPluralString(Res.plurals.share_too_many, SHARE_SONGS_MAX, plainNumber(SHARE_SONGS_MAX.toLong()))
        is Shared.NotFound -> getPluralString(Res.plurals.share_not_found, shared.songs, plainNumber(shared.songs.toLong()))
        Shared.NoLyrics -> getString(Res.string.share_no_lyrics)
        is Shared.Failed -> getPluralString(Res.plurals.share_failed, shared.songs)
        Shared.NoPicture -> getString(Res.string.insights_share_failed)
    }
    show(Toast(text, glyph(Glyph.ERROR), Tone.ERROR))
}

// Lyrics

/** What a song's lyrics can be shared as: plain ones as text, synced ones as text or as their `.lrc`. */
@HiddenFromObjC
enum class LyricsShare { PLAIN, SYNCED }

/**
 * What the song with the `.lrc` text [lrc] (null without one) and the ledger [entry] can share: SYNCED for timed lines
 * with words, PLAIN for untimed words or the plain lyrics the player shows without a file (LRCLIB's, [plainRecord], or
 * the song's own, [plainInTags]); null without words.
 */
@HiddenFromObjC
fun lyricsShare(lrc: String?, entry: LedgerEntry?): LyricsShare? = when {
    lrc != null && LrcFormat.timed(lrc) -> LyricsShare.SYNCED
    lrc != null && words(lrc).isNotEmpty() -> LyricsShare.PLAIN
    plainRecord(entry) != null || plainInTags(entry) -> LyricsShare.PLAIN
    else -> null
}

/**
 * "As text": "Title · Artist", a blank line, then [lyrics]' words line by line, without times, header tags or the word
 * times of enhanced LRC; a line sung twice shows twice, in time order; one blank line between verses. Null without words.
 */
@HiddenFromObjC
fun lyricsText(title: String, artist: String?, lyrics: String): String? {
    val lines = words(lyrics).takeIf { it.isNotEmpty() } ?: return null
    val head = listOfNotNull(title.trim(), artist?.trim()?.takeIf(String::isNotEmpty)).joinToString(" · ")
    return (listOf(head, "") + lines).joinToString("\n")
}

/** The words of [lyrics] as lines, "" between verses and none at the ends: synced lyrics in time order, plain ones as written. */
private fun words(lyrics: String): List<String> {
    val raw = if (LrcFormat.timed(lyrics)) {
        LrcFormat.parseLrclib(lyrics).map { it.text }
    } else {
        lyrics.removePrefix("\uFEFF").lines().filterNot { HEADER_TAG.matches(it.trim()) }.map { it.replace(LINE_TIMES, "") }
    }
    return verses(raw.map { it.replace(WORD_TIME, "").replace(SPACES, " ").trim() })
}

/** Trimmed [lines] with one blank line at most between verses and none at the ends: "As text", Copy all lyrics and Quote. */
@HiddenFromObjC
fun verses(lines: List<String>): List<String> = lines.fold(ArrayList<String>()) { kept, line ->
    if (line.isNotEmpty() || kept.lastOrNull()?.isNotEmpty() == true) kept += line
    kept
}.dropLastWhile(String::isEmpty)

private val HEADER_TAG = Regex("""^\[[a-zA-Z#]+:.*]$""")
private val LINE_TIMES = Regex("""^\s*(?:\[\d{1,4}:\d{1,2}(?:[.:]\d{1,3})?]\s*)+""")
private val WORD_TIME = Regex("""<\d{1,4}:\d{1,2}(?:[.:]\d{1,3})?>""")
private val SPACES = Regex("""\s+""")

/**
 * The LRCLIB record whose plain lyrics stand in for a missing `.lrc`: a song LRCLIB has only plain lyrics for. They are
 * fetched when shown (`LyricsPipeline.plainLyrics` in :app) and kept in memory only. Null for any other song.
 */
@HiddenFromObjC
fun plainRecord(entry: LedgerEntry?): Long? = entry?.takeIf { it.status == LyricsStatus.PLAIN_ONLY }?.lrclibId

/** Whether [entry]'s plain lyrics (PLAIN_ONLY) are the song's own, in its file's tags ([LedgerEntry.plainInTags]). */
@HiddenFromObjC
fun plainInTags(entry: LedgerEntry?): Boolean = entry?.status == LyricsStatus.PLAIN_ONLY && entry.plainInTags

// The sheets

/**
 * A song's one Share ([content], given what a tap does): with lyrics to share ([lyrics], [lyricsShare]) a tap asks which
 * first, in a small menu under it ([ShareMenu]), as a tag of several artists asks which one; without, it
 * shares the song at once ([onSong]).
 */
@HiddenFromObjC
@Composable
fun ShareChoice(lyrics: Boolean, onSong: () -> Unit, onLyrics: () -> Unit, modifier: Modifier = Modifier, content: @Composable (onClick: () -> Unit) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Box(modifier) {
        content { if (lyrics) choosing = true else onSong() }
        ShareMenu(choosing, onDismiss = { choosing = false }, onSong = onSong, onLyrics = onLyrics)
    }
}

/**
 * The small menu a song's Share opens while [expanded] (3.1, one row for both): "Song" shares its file ([onSong]),
 * "Lyrics" opens Share lyrics ([onLyrics], [ShareLyricsSheet]); a screen reader says "Share song" and "Share lyrics".
 */
@HiddenFromObjC
@Composable
fun ShareMenu(expanded: Boolean, onDismiss: () -> Unit, onSong: () -> Unit, onLyrics: () -> Unit) {
    LyrifyMenu(expanded = expanded, onDismiss = onDismiss) {
        MenuRow(stringResource(Res.string.share_pick_song), glyph(Glyph.MUSIC_NOTE), onClick = {
            onDismiss()
            onSong()
        }, description = stringResource(Res.string.share_song))
        MenuRow(stringResource(Res.string.share_pick_lyrics), glyph(Glyph.LYRICS), onClick = {
            onDismiss()
            onLyrics()
        }, description = stringResource(Res.string.share_lyrics))
    }
}

/** Share lyrics for the song [title]: "As text" always, "Lyrics file" for [synced] lyrics only, each with what goes. */
@HiddenFromObjC
@Composable
fun ShareLyricsSheet(title: String, synced: Boolean, onText: () -> Unit, onFile: () -> Unit, onDismiss: () -> Unit) {
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
            Text(stringResource(Res.string.share_lyrics), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        NavRow(title = stringResource(Res.string.share_as_text), sub = stringResource(Res.string.share_as_text_line), lead = { Tile(glyph(Glyph.NOTES)) }, trailing = null, onClick = onText)
        if (synced) {
            NavRow(title = stringResource(Res.string.share_lyrics_file), sub = stringResource(Res.string.share_lyrics_file_line), lead = { Tile(glyph(Glyph.DESCRIPTION)) }, trailing = null, onClick = onFile)
        }
    }
}
