package app.lyrify.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.Lyrify
import app.lyrify.books.knownBookPart
import app.lyrify.data.LedgerEntry
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.SongFiles
import app.lyrify.lyrics.EmbeddedLyrics
import app.lyrify.lyrics.LocalTrack
import app.lyrify.lyrics.LrcFormat
import app.lyrify.lyrics.PlainLyrics
import app.lyrify.lyrics.read
import app.lyrify.lyrics.readSidecar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

// Lyrics on the player (P3): the song's lyrics as the views read them, and Search myself. Full lyrics and "Aa" are
// shared-ui's FullLyrics.kt, their lines its LyricsLines.kt. Lyrics text is never logged.

// The song's lyrics

/** The plain words the song at [path] holds in its own tags ([EmbeddedLyrics]), read when shown, never kept; null without. Blocking. */
fun tagPlainText(path: String): String? = EmbeddedLyrics.read(File(path))?.words?.takeIf(String::isNotBlank)

/** The `.lrc` next to the song at [path]; null without one, or for a link, a folder or a file too large to be lyrics ([readSidecar]). Blocking. */
fun readLrc(path: String): String? = try {
    LrcFormat.sidecarPath(path)?.let { readSidecar(File(it).toPath()) }?.decodeToString()
} catch (_: IOException) {
    null
}

/** LRCLIB's plain lyrics by record, for the views and the editor: a few songs' worth, in memory for this run only. */
private object PlainCache {
    private val texts = object : LinkedHashMap<Long, String>(PLAIN_KEPT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String>?): Boolean = size > PLAIN_KEPT
    }

    @Synchronized
    fun get(id: Long): String? = texts[id]

    @Synchronized
    fun put(id: Long, text: String) {
        texts[id] = text
    }
}

private const val PLAIN_KEPT = 8

/** LRCLIB's plain lyrics of record [id] ([plainRecord]); null when it has none, or cannot be asked now. */
suspend fun plainText(context: Context, id: Long): String? {
    PlainCache.get(id)?.let { return it }
    val found = withContext(Dispatchers.IO) { Lyrify.pipeline(context.applicationContext).plainLyrics(id) }
    return (found as? PlainLyrics.Found)?.text?.also { PlainCache.put(id, it) }
}

/**
 * The lyrics of the song at [path] as the views show them ([songLyrics]): its `.lrc` read off the main thread, again
 * whenever its ledger entry ([entries]) changes; without a file, the plain lyrics LRCLIB has for it; for a [book]'s part,
 * none. Null while reading a song's first time, and while it is not known whether it is a book ([knownBookPart]).
 */
@Composable
fun rememberSongLyrics(path: String, entries: Map<String, LedgerEntry>, book: Boolean?): PanelLyrics? {
    val context = LocalContext.current
    val incoming by remember(context) { HuddleGraph.files(context).incoming }.collectAsStateWithLifecycle()
    // A Camp's song file playing as it arrives (`kjbfile://`, fx14) shows its copy's once saved, a temporary one's too, from
    // the `.lrc` that came with it (4.3). No lookup is made for a temporary copy, nor one not here: none, never Finding.
    val camp = path.startsWith("${SongFiles.SCHEME}://")
    val file = if (camp) incoming[path.substringAfter("://")] else null
    val own = file?.takeIf { it.stage == FileStage.SAVED }?.saved ?: path
    val entry = entries[own]
    // With the song they were read for: the next song's are null until read, never the old song's lines (u5fix).
    val read by produceState<Pair<String, PanelLyrics?>?>(null, own, entry?.status, entry?.updatedAt, book) {
        value = own to withContext(Dispatchers.IO) { songLyrics(own, entry, book, lrc = { readLrc(it) }, plain = { plainText(context, it) }, tags = { tagPlainText(it) }, looked = !camp || (file?.temporary == false && !file.listen && own != path)) }
    }
    return read?.takeIf { it.first == own }?.second
}

/**
 * "Search myself" for a song with no lyrics ([track]; the player's, or the song sheet's): LRCLIB's results of the song's
 * length, and "Use" writes the lyrics picked as the check list does (the app's message says how, also once the sheet is gone).
 */
@Composable
internal fun LyricsSearchSheet(track: LocalTrack, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val timing = LocalLyrics.current.timing
    val answers = Lyrify.checkAnswers
    val busy by answers.busy.collectAsStateWithLifecycle()
    val actions = remember(context) {
        CheckActions(
            choose = { path, id -> Lyrify.choose(context, path, id) },
            decline = { Lyrify.decline(context, it) },
            preview = { Lyrify.preview(context, it) },
            search = { found, text -> Lyrify.search(context, found, text) },
        )
    }
    SearchMyselfSheet(track, busy = track.path in busy, actions = actions, onDismiss = onDismiss) { id ->
        onDismiss()
        answers.answer(track.path, timing) { withContext(Dispatchers.IO) { Lyrify.pipeline(context.applicationContext).choose(track.path, id, track) } }
    }
}
