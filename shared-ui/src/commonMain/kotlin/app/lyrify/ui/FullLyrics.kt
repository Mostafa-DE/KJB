@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.books.knownBookPart
import app.lyrify.lyrics.LocalTrack
import app.lyrify.player.PlayerUi
import app.lyrify.settings.LyricsAlign
import app.lyrify.settings.LyricsSettings
import app.lyrify.settings.LyricsSize
import app.lyrify.settings.LyricsWeight
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.book_no_lyrics
import app.lyrify.sharedui.lyrics_align
import app.lyrify.sharedui.lyrics_bold
import app.lyrify.sharedui.lyrics_centre
import app.lyrify.sharedui.lyrics_close
import app.lyrify.sharedui.lyrics_done
import app.lyrify.sharedui.lyrics_edit_timing
import app.lyrify.sharedui.lyrics_left
import app.lyrify.sharedui.lyrics_make_synced
import app.lyrify.sharedui.lyrics_more
import app.lyrify.sharedui.lyrics_not_saved
import app.lyrify.sharedui.lyrics_regular
import app.lyrify.sharedui.lyrics_size
import app.lyrify.sharedui.lyrics_size_l
import app.lyrify.sharedui.lyrics_size_m
import app.lyrify.sharedui.lyrics_size_s
import app.lyrify.sharedui.lyrics_size_xl
import app.lyrify.sharedui.lyrics_text
import app.lyrify.sharedui.lyrics_text_sample
import app.lyrify.sharedui.lyrics_weight
import app.lyrify.sharedui.player_finding_lyrics
import app.lyrify.sharedui.player_lyrics_text
import app.lyrify.sharedui.player_no_lyrics
import app.lyrify.sharedui.player_pause
import app.lyrify.sharedui.player_play
import app.lyrify.sharedui.player_search_lyrics
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// Full lyrics over the player, and the sheets behind the lyrics panel's routes ("Aa", Search). Lyrics text is never logged.

/**
 * Full lyrics, over the player: the song, "Aa", and "⋯" with Edit timing (synced lyrics) or Make synced (plain ones);
 * the lines large, a tap on one goes there; "No lyrics yet" with Search; the position and Play/Pause at the bottom.
 * Neither the "⋯" nor Search where lyrics are not looked up ([UiFeatures.lyricsLookup]). It closes itself when nothing
 * is loaded.
 */
@Composable
@HiddenFromObjC
fun FullLyricsView() {
    val nav = LocalNavigator.current
    val graph = LocalUiGraph.current
    val connection = remember(graph) { graph.player }
    val library = rememberSettings().library
    val ledger = LocalLedger.current.value
    val ui = connection.ui.collectAsStateWithLifecycle().value
    LaunchedEffect(ui == null) { if (ui == null) nav.close(FullScreen.FullLyrics) }
    if (ui == null) return
    val close = { nav.close(FullScreen.FullLyrics) }
    val path = ui.item.song.path
    val book = knownBookPart(path, ui.library)
    val lyrics = graph.rememberSongLyrics(path, ledger.entries, book)
    var sheet by remember { mutableStateOf<PlayerRoute?>(null) }
    // Quote's card, above the lyrics' kinds: it stays open with its song when the next one's lyrics are another kind.
    val quote = remember { mutableStateOf<Quote?>(null) }
    val type = MaterialTheme.typography

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LyricsBackdrop(path)
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp)) {
                ChromeIconButton(glyph(Glyph.KEYBOARD_ARROW_DOWN), stringResource(Res.string.lyrics_close), close)
                SongCover(SongArt(path), size = 40.dp, shape = RoundedCornerShape(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(shownTitle(ui, library), style = type.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ui.named?.artist?.takeIf(String::isNotBlank)?.let { Text(it, style = type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                if (book == false) AaButton { sheet = PlayerRoute.LYRICS_TEXT }
                if (graph.features.lyricsLookup) syncAction(lyrics)?.takeIf { ui.song != null }?.let { action -> SyncMenu(action) { nav.show(FullScreen.SyncEditor(ui.item.song)) } }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val padding = PaddingValues(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 120.dp)
                when (lyrics) {
                    // Each song's own lines, follow and place: never the old song's laid against the next one's clock.
                    is PanelLyrics.Synced -> key(path) {
                        SyncedLyrics(lyrics.lines, ui::positionAt, ui.playing, enabled = true, FullLine, FullFrame, ui = ui, entry = ledger.entries[path], quote = quote) { line ->
                            val tap = lineTap(line, ui.playing)
                            connection.seekTo(tap.seekMs)
                            if (tap.play) connection.play()
                        }
                    }
                    is PanelLyrics.Plain -> StillLyrics(lyrics.lines, FullStill, padding, ui, ledger.entries[path], quote)
                    PanelLyrics.Finding -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
                        BrandGlyph(width = 28.dp, sweeping = true)
                        Text(stringResource(Res.string.player_finding_lyrics), style = LyricsStateTitle)
                    }
                    PanelLyrics.None -> EmptyState(
                        EmptyArt.Glyph,
                        stringResource(Res.string.player_no_lyrics),
                        Modifier.align(Alignment.Center),
                        action = stringResource(Res.string.player_search_lyrics).takeIf { ui.song != null && graph.features.lyricsLookup },
                    ) { sheet = PlayerRoute.SEARCH_LYRICS }
                    PanelLyrics.Book -> EmptyState(EmptyArt.Glyph, stringResource(Res.string.book_no_lyrics), Modifier.align(Alignment.Center))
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
    quote.value?.let { graph.QuoteSheet(it) { quote.value = null } }
}

/** The cover, blurred and faded, behind a full-screen view; on Android 11, which has no blur, a soft gradient as the player's ([Backdrop]). */
@Composable
private fun LyricsBackdrop(path: String) {
    val colors = MaterialTheme.colorScheme
    val surface = colors.background
    Box(Modifier.fillMaxSize()) {
        if (blurs) {
            // A small cover: blurred this much, a full-size one would only cost decoding time. The player's backdrop's, under its
            // own key, so it never takes the place of a size a row or the player keeps in memory (PW1).
            coverPort.Cover(SongArt(path), CoverAt.BACKDROP, Modifier.fillMaxSize().blur(52.dp).alpha(0.5f))
        } else {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(colors.primaryContainer, colors.surface))))
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(surface.copy(alpha = 0.6f), surface.copy(alpha = 0.85f), surface))))
    }
}

/** "Aa", in the surface's ink whatever is around it: the lyrics text sheet. */
@Composable
@HiddenFromObjC
fun AaButton(enabled: Boolean = true, onClick: () -> Unit) {
    val label = stringResource(Res.string.player_lyrics_text)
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
        ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.lyrics_more), { open = true })
        LyrifyMenu(expanded = open, onDismiss = { open = false }) {
            MenuRow(stringResource(if (action == SyncAction.EDIT) Res.string.lyrics_edit_timing else Res.string.lyrics_make_synced), glyph(Glyph.EDIT_NOTE), {
                open = false
                onOpen()
            })
        }
    }
}

/** Play/Pause as a round button. */
@Composable
@HiddenFromObjC
fun PlayPauseButton(playing: Boolean, onClick: () -> Unit, size: Dp = 52.dp) {
    val brand = LocalBrandColors.current
    val label = stringResource(if (playing) Res.string.player_pause else Res.string.player_play)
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

/** The lyrics panel's routes ([PlayerRoute.SEARCH_LYRICS], [PlayerRoute.LYRICS_TEXT]): Search myself for the song (where lyrics are looked up), or "Aa". */
@Composable
@HiddenFromObjC
fun PlayerLyricsSheet(route: PlayerRoute, ui: PlayerUi, onDismiss: () -> Unit) {
    val song = ui.song
    val graph = LocalUiGraph.current
    when {
        route == PlayerRoute.LYRICS_TEXT -> LyricsTextSheet(onDismiss)
        route == PlayerRoute.SEARCH_LYRICS && song != null && graph.features.lyricsLookup -> graph.LyricsSearchSheet(LocalTrack(song.path, song.title, song.artist, song.album, song.durationMs), onDismiss)
        else -> LaunchedEffect(route) { onDismiss() }
    }
}

/**
 * "Aa": the size (S, M, L, XL), the weight (Regular, Bold) and the alignment (Left, Centre) of the lyrics, each kept as
 * soon as it is picked, with a line drawn as they make it.
 */
@Composable
@HiddenFromObjC
fun LyricsTextSheet(onDismiss: () -> Unit) {
    val store = rememberSettingsStore()
    val settings = rememberSettings().lyrics
    val scope = rememberCoroutineScope()
    val toasts = LocalToasts.current
    fun set(change: (LyricsSettings) -> LyricsSettings) {
        scope.launch { if (!store.update { it.copy(lyrics = change(it.lyrics)) }) toasts.say(Res.string.lyrics_not_saved) }
    }
    val look = lyricsLook(settings)
    val colors = MaterialTheme.colorScheme
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 12.dp,
        footer = { LyrifyButton(stringResource(Res.string.lyrics_done), onDismiss, Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY) },
    ) {
        Text(stringResource(Res.string.lyrics_text), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(
            stringResource(Res.string.lyrics_text_sample),
            style = look.style(MaterialTheme.typography.headlineSmall, playing = true),
            textAlign = look.align,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainerHigh).padding(16.dp),
        )
        SheetLabel(Res.string.lyrics_size)
        LyrifySegmented(
            listOf(Res.string.lyrics_size_s, Res.string.lyrics_size_m, Res.string.lyrics_size_l, Res.string.lyrics_size_xl).map { stringResource(it) },
            settings.textSize.ordinal,
            { i -> set { it.copy(textSize = LyricsSize.entries[i]) } },
        )
        SheetLabel(Res.string.lyrics_weight)
        LyrifySegmented(listOf(stringResource(Res.string.lyrics_regular), stringResource(Res.string.lyrics_bold)), settings.textWeight.ordinal, { i -> set { it.copy(textWeight = LyricsWeight.entries[i]) } })
        SheetLabel(Res.string.lyrics_align)
        LyrifySegmented(listOf(stringResource(Res.string.lyrics_left), stringResource(Res.string.lyrics_centre)), settings.textAlign.ordinal, { i -> set { it.copy(textAlign = LyricsAlign.entries[i]) } })
    }
}

@Composable
private fun SheetLabel(text: StringResource) {
    Text(stringResource(text), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
}
