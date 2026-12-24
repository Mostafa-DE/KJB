package app.lyrify.ui

import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.Lyrify
import app.lyrify.R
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
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.LyricsAlign
import app.lyrify.settings.LyricsSettings
import app.lyrify.settings.LyricsSize
import app.lyrify.settings.LyricsWeight
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

// Lyrics on the player (P3): the song's lyrics as the views read them, full lyrics over the player, and the
// sheets behind the panel's routes ("Aa", Search). Their lines are shared-ui's LyricsLines.kt. Lyrics text is never logged.

// Rules, as pure functions

/** The plain words the song at [path] holds in its own tags ([EmbeddedLyrics]), read when shown, never kept; null without. Blocking. */
fun tagPlainText(path: String): String? = EmbeddedLyrics.read(File(path))?.words?.takeIf(String::isNotBlank)

/** Plain lyrics as lines: each trimmed, without empty lines and header tags (`[ar:...]`). */
fun plainLines(text: String): List<String> = text.removePrefix("\uFEFF").lines().map(String::trim).filter { it.isNotEmpty() && !HEADER_LINE.matches(it) }

private val HEADER_LINE = Regex("""^\[[a-zA-Z#]+:.*]$""")

/** Which editor the lyrics' "⋯" opens: Edit timing for synced lyrics, Make synced for plain ones. */
enum class SyncAction { MAKE, EDIT }

fun syncAction(lyrics: PanelLyrics?): SyncAction? = when (lyrics) {
    is PanelLyrics.Synced -> SyncAction.EDIT
    is PanelLyrics.Plain -> SyncAction.MAKE
    else -> null
}

// The song's lyrics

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
 * The lyrics of the song at [path] as the views show them: its `.lrc` ([lrc] reads it) as [panelLyrics] tells it with its
 * ledger [entry]; without a file, the plain lyrics LRCLIB has for it ([plainRecord], [plain] asks) or those in its own
 * tags ([plainInTags], [tags] reads them). A [book]'s part is
 * [PanelLyrics.Book] at once: books never have lyrics, so nothing beside it is read and LRCLIB is never asked, whatever
 * its ledger still says from before it was a book. [book] null, not known yet ([knownBookPart]): null, nothing read. A song
 * no lookup is made for ([looked] false: a Camp's temporary copy, 4.3) without lyrics has none, never [PanelLyrics.Finding].
 */
suspend fun songLyrics(
    path: String,
    entry: LedgerEntry?,
    book: Boolean?,
    lrc: suspend (String) -> String?,
    plain: suspend (Long) -> String?,
    tags: suspend (String) -> String? = { tagPlainText(it) },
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
        value = own to withContext(Dispatchers.IO) { songLyrics(own, entry, book, lrc = { readLrc(it) }, plain = { plainText(context, it) }, looked = !camp || (file?.temporary == false && own != path)) }
    }
    return read?.takeIf { it.first == own }?.second
}

// Full lyrics

/**
 * Full lyrics, over the player: the song, "Aa", and "⋯" with Edit timing (synced lyrics) or Make synced (plain ones);
 * the lines large, a tap on one goes there; "No lyrics yet" with Search; the position and Play/Pause at the bottom. It
 * closes itself when nothing is loaded.
 */
@Composable
fun FullLyricsView() {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    val store = remember(context) { Lyrify.settings(context) }
    val library = store.settings.collectAsStateWithLifecycle(initialValue = null).value?.library ?: LibrarySettings()
    val ui = connection.ui.collectAsStateWithLifecycle().value
    LaunchedEffect(ui == null) { if (ui == null) nav.close(FullScreen.FullLyrics) }
    if (ui == null) return
    val close = { nav.close(FullScreen.FullLyrics) }
    val path = ui.item.song.path
    val book = knownBookPart(path, ui.library)
    val lyrics = rememberSongLyrics(path, LocalLyrics.current.ledger.entries, book)
    var sheet by remember { mutableStateOf<PlayerRoute?>(null) }
    // Quote's card, above the lyrics' kinds: it stays open with its song when the next one's lyrics are another kind.
    val quote = remember { mutableStateOf<Quote?>(null) }
    val type = MaterialTheme.typography

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LyricsBackdrop(path)
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp)) {
                ChromeIconButton(R.drawable.ic_keyboard_arrow_down, stringResource(R.string.lyrics_close), close)
                SongCover(SongArt(path), size = 40.dp, shape = RoundedCornerShape(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(shownTitle(ui, library), style = type.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ui.named?.artist?.takeIf(String::isNotBlank)?.let { Text(it, style = type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                if (book == false) AaButton { sheet = PlayerRoute.LYRICS_TEXT }
                syncAction(lyrics)?.takeIf { ui.song != null }?.let { action -> SyncMenu(action) { nav.show(FullScreen.SyncEditor(ui.item.song)) } }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val padding = PaddingValues(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 120.dp)
                when (lyrics) {
                    // Each song's own lines, follow and place: never the old song's laid against the next one's clock.
                    is PanelLyrics.Synced -> key(path) {
                        SyncedLyrics(lyrics.lines, ui::positionAt, ui.playing, enabled = true, FullLine, FullFrame, ui = ui, entry = LocalLyrics.current.ledger.entries[path], quote = quote) { line ->
                            val tap = lineTap(line, ui.playing)
                            connection.seekTo(tap.seekMs)
                            if (tap.play) connection.play()
                        }
                    }
                    is PanelLyrics.Plain -> StillLyrics(lyrics.lines, FullStill, padding, ui, LocalLyrics.current.ledger.entries[path], quote)
                    PanelLyrics.Finding -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
                        BrandGlyph(width = 28.dp, sweeping = true)
                        Text(stringResource(R.string.player_finding_lyrics), style = LyricsStateTitle)
                    }
                    PanelLyrics.None -> EmptyState(
                        EmptyArt.Glyph,
                        stringResource(R.string.player_no_lyrics),
                        Modifier.align(Alignment.Center),
                        action = stringResource(R.string.player_search_lyrics).takeIf { ui.song != null },
                    ) { sheet = PlayerRoute.SEARCH_LYRICS }
                    PanelLyrics.Book -> EmptyState(EmptyArt.Glyph, stringResource(R.string.book_no_lyrics), Modifier.align(Alignment.Center))
                    null -> Unit
                }
            }
            ToastSlot(Modifier.padding(horizontal = ScreenPadding, vertical = 4.dp))
            GlassSurface(null, RoundedCornerShape(28.dp), Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(start = 18.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)) {
                    Column(Modifier.weight(1f)) { ProgressBar(ui, onTop = nav.state.views.lastOrNull() == FullScreen.FullLyrics, onSeek = connection::seekTo) }
                    PlayPauseButton(ui.playing, connection::playPause)
                }
            }
        }
    }
    sheet?.let { PlayerLyricsSheet(it, ui) { sheet = null } }
    quote.value?.let { QuoteSheet(it) { quote.value = null } }
}

/** The cover, blurred and faded, behind a full-screen view; on Android 11, which has no blur, a soft gradient as the player's ([Backdrop]). */
@Composable
private fun LyricsBackdrop(path: String) {
    val colors = MaterialTheme.colorScheme
    val surface = colors.background
    val context = LocalContext.current
    Box(Modifier.fillMaxSize()) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // A small cover: blurred this much, a full-size one would only cost decoding time. The player's backdrop's, under its
            // own key, so it never takes the place of a size a row or the player keeps in memory (PW1).
            val request = remember(path, context) { backdropRequest(context, SongArt(path)) }
            AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().blur(52.dp).alpha(0.5f))
        } else {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(colors.primaryContainer, colors.surface))))
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(surface.copy(alpha = 0.6f), surface.copy(alpha = 0.85f), surface))))
    }
}

/** "Aa", in the surface's ink whatever is around it: the lyrics text sheet. */
@Composable
fun AaButton(enabled: Boolean = true, onClick: () -> Unit) {
    val label = stringResource(R.string.player_lyrics_text)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
    ) { Text("Aa", style = AaLetters, color = MaterialTheme.colorScheme.onSurface) }
}

/** "⋯" with the one editor these lyrics have: Edit timing or Make synced. */
@Composable
private fun SyncMenu(action: SyncAction, onOpen: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.lyrics_more), { open = true })
        LyrifyMenu(expanded = open, onDismiss = { open = false }) {
            MenuRow(stringResource(if (action == SyncAction.EDIT) R.string.lyrics_edit_timing else R.string.lyrics_make_synced), R.drawable.ic_edit_note, {
                open = false
                onOpen()
            })
        }
    }
}

/** Play/Pause as a round button. */
@Composable
fun PlayPauseButton(playing: Boolean, onClick: () -> Unit, size: Dp = 52.dp) {
    val brand = LocalBrandColors.current
    val label = stringResource(if (playing) R.string.player_pause else R.string.player_play)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(brand.highlight, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
    ) {
        PlayPauseIcon(playing, tint = brand.onHighlight, modifier = Modifier.size(size * 0.5f))
    }
}

// The panel's routes

/** The lyrics panel's routes ([PlayerRoute.SEARCH_LYRICS], [PlayerRoute.LYRICS_TEXT]): Search myself for the song, or "Aa". */
@Composable
fun PlayerLyricsSheet(route: PlayerRoute, ui: PlayerUi, onDismiss: () -> Unit) {
    val song = ui.song
    when {
        route == PlayerRoute.LYRICS_TEXT -> LyricsTextSheet(onDismiss)
        route == PlayerRoute.SEARCH_LYRICS && song != null -> LyricsSearchSheet(LocalTrack(song.path, song.title, song.artist, song.album, song.durationMs), onDismiss)
        else -> LaunchedEffect(route) { onDismiss() }
    }
}

/**
 * "Aa": the size (S, M, L, XL), the weight (Regular, Bold) and the alignment (Left, Centre) of the lyrics, each kept as
 * soon as it is picked, with a line drawn as they make it.
 */
@Composable
fun LyricsTextSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { Lyrify.settings(context) }
    val settings = store.settings.collectAsStateWithLifecycle(initialValue = null).value?.lyrics ?: LyricsSettings()
    val scope = rememberCoroutineScope()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    fun set(change: (LyricsSettings) -> LyricsSettings) {
        scope.launch { if (!store.update { it.copy(lyrics = change(it.lyrics)) }) toasts.say(resources, R.string.lyrics_not_saved) }
    }
    val look = lyricsLook(settings)
    val colors = MaterialTheme.colorScheme
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 12.dp,
        footer = { LyrifyButton(stringResource(R.string.lyrics_done), onDismiss, Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY) },
    ) {
        Text(stringResource(R.string.lyrics_text), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(
            stringResource(R.string.lyrics_text_sample),
            style = look.style(MaterialTheme.typography.headlineSmall, playing = true),
            textAlign = look.align,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainerHigh).padding(16.dp),
        )
        SheetLabel(R.string.lyrics_size)
        LyrifySegmented(
            listOf(R.string.lyrics_size_s, R.string.lyrics_size_m, R.string.lyrics_size_l, R.string.lyrics_size_xl).map { stringResource(it) },
            settings.textSize.ordinal,
            { i -> set { it.copy(textSize = LyricsSize.entries[i]) } },
        )
        SheetLabel(R.string.lyrics_weight)
        LyrifySegmented(listOf(stringResource(R.string.lyrics_regular), stringResource(R.string.lyrics_bold)), settings.textWeight.ordinal, { i -> set { it.copy(textWeight = LyricsWeight.entries[i]) } })
        SheetLabel(R.string.lyrics_align)
        LyrifySegmented(listOf(stringResource(R.string.lyrics_left), stringResource(R.string.lyrics_centre)), settings.textAlign.ordinal, { i -> set { it.copy(textAlign = LyricsAlign.entries[i]) } })
    }
}

@Composable
private fun SheetLabel(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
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
