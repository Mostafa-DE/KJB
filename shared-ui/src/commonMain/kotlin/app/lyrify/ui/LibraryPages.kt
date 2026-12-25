@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.lyrify.library.Song
import app.lyrify.player.PlaybackCommands
import app.lyrify.player.QueueSource
import app.lyrify.player.pickedSource
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lib_add
import app.lyrify.sharedui.lib_favourite
import app.lyrify.sharedui.lib_more
import app.lyrify.sharedui.lib_play
import app.lyrify.sharedui.lib_songs
import app.lyrify.sharedui.share
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// What every page of songs is built from: its songs, selection and sheets, the song-list frame, and its rows.

/** KJB's own player, for the lists' taps and headers. */
@Composable
fun rememberPlayback(): PlaybackCommands = LocalUiGraph.current.player

// A page of songs

/** A page's songs as listed, where they play from, its selection and its sheets: what its header and rows act on. */
@Stable
@HiddenFromObjC
class PageSongs(
    val ui: LibraryUi,
    val songs: List<Song>,
    val source: QueueSource,
    val sheets: SongSheets,
    val selection: SongSelection,
    val onSelection: (SongSelection) -> Unit,
    private val playback: PlaybackCommands,
    private val sourceName: String,
) {
    fun play(at: Int = 0) = playback.play(songs.map { it.ref }, at, source)

    fun shuffle() = playback.shuffle(songs.map { it.ref }, source)

    /** "Add all": the Add to sheet for every song, in the list's order. */
    fun addAll() = addTo(songs)

    /** The Add to sheet for [these], from this list's source: an album's "⋯" gives its songs in album order. */
    fun addTo(these: List<Song>) = sheets.show(OpenSheet.AddTo(these.map { it.ref }, source, sourceName))

    /** A tap on [song] at [at] in [songs]: it plays from there, or while selecting, it is picked or unpicked. */
    fun tap(song: Song, at: Int) = if (selection.active) onSelection(selection.toggle(song)) else play(at)

    /** A tap on [song]'s round check: it is picked or unpicked, as a tap on its row while selecting; it never plays. */
    fun check(song: Song) = onSelection(selection.toggle(song))
}

/**
 * A page of songs under its own top bar ([topBar], or the selection's while it selects): the list, its selection and
 * its sheets. [content] adds the list's items, the header and the rows ([songRows]) among them, the rows last; [index]
 * is theirs for the index strip of a long list, [after] of them left out at its end ([IndexedList]). [loaded] false:
 * [songs] is empty only because the list is still being read, and it has no items yet, so a place restored after a turn
 * of the phone or the process ending lands where it was, never on the header alone (area council u4). [selectable]: the
 * songs a selection and its All keep to, when the page plays more than it has rows for (Folders). [sheet] is the page's
 * own sheet on its songs (an album's or an artist's "⋯"), always in the composition.
 */
@Composable
fun SongListFrame(
    ui: LibraryUi,
    songs: List<Song>,
    source: QueueSource,
    topBar: @Composable (under: Boolean, backdrop: GlassBackdrop) -> Unit,
    state: LazyListState = rememberLazyListState(),
    loaded: Boolean = true,
    index: ListIndex? = null,
    after: Int = 0,
    selectable: List<Song> = songs,
    sheet: @Composable (PageSongs) -> Unit = {},
    content: LazyListScope.(PageSongs) -> Unit,
) {
    SongPageFrame(ui, songs, source, topBar, loaded, selectable, sheet) { list, padding ->
        IndexedList(index, state, padding, after) {
            LazyColumn(state = state, modifier = Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp)) {
                if (loaded) content(list)
            }
        }
    }
}

/**
 * [SongListFrame] with a [body] of the page's own (Favourites' tabs under its hero), given the page's songs and the
 * room the bars take. In a [TabsFrame] (Library's Songs and Folders tabs) the selection's top bar takes the shared bar's place.
 */
@Composable
fun SongPageFrame(
    ui: LibraryUi,
    songs: List<Song>,
    source: QueueSource,
    topBar: @Composable (under: Boolean, backdrop: GlassBackdrop) -> Unit,
    loaded: Boolean = true,
    selectable: List<Song> = songs,
    sheet: @Composable (PageSongs) -> Unit = {},
    body: @Composable (PageSongs, PaddingValues) -> Unit,
) {
    val graph = LocalUiGraph.current
    val sheets = rememberSongSheets()
    var selection by rememberSaveable(stateSaver = SongSelection.Saver) { mutableStateOf(SongSelection()) }
    val playback = rememberPlayback()
    val name = sourceLabel(source)
    // Made again only when what it holds changes: every row's taps hold it (area council u4).
    val list = remember(ui, songs, source, sheets, selection, playback, name) { PageSongs(ui, songs, source, sheets, selection, { selection = it }, playback, name) }
    // Without song sheets no hold picks a song ([songRows]).
    if (graph.features.songSheets) SelectionHost(selection, selectable, loaded, ui, sheets) { selection = it }
    LocalTabPage.current?.OwnTopBar(if (selection.active) { under, backdrop -> SelectionTopBar(selection, selectable, under, backdrop) { selection = it } } else null)
    PageFrame(
        topBar = { under, backdrop -> if (selection.active) SelectionTopBar(selection, selectable, under, backdrop) { selection = it } else topBar(under, backdrop) },
    ) { padding ->
        body(list, padding)
        // Still read after Library's wait for what leads it: the "Looking up" glyph, no words (council round 2, P3-E; on
        // Favourites too, council round 3). Only while the page shows: kept behind another dock destination, beside the
        // tab shown or under the player, it would sweep every frame unseen (council round 3, Opus P3-1).
        if (!loaded && LocalLayerHeaded.current && LocalTabCurrent.current) {
            val nav = LocalNavigator.current
            val uncovered by remember(nav) { derivedStateOf { nav.state.views.isEmpty() } }
            if (uncovered) {
                val late by produceState(false) {
                    delay(HEAD_WAIT_MS)
                    value = true
                }
                if (late) Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { BrandGlyph(width = 28.dp, sweeping = true) }
            }
        }
    }
    // What it was begun on: a song picked while a delete runs stays picked.
    val begun = selection
    SongSheetsHost(sheets, ui) { selection = SongSelection(selection.paths - begun.paths) }
    sheet(list)
}

/**
 * An item of a page's list kept clear of the shell's Now bar and dock: once laid out, the list scrolls just enough for
 * all of it to show above them (an empty playlist's hint, under its hero).
 */
@Composable
fun AboveChrome(content: @Composable () -> Unit) {
    val chrome = with(LocalDensity.current) { LocalShellChrome.current.bottom.toPx() }
    val requester = remember { BringIntoViewRequester() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(size, chrome) {
        if (size.height > 0) requester.bringIntoView(Rect(0f, 0f, size.width.toFloat(), size.height + chrome))
    }
    Box(Modifier.bringIntoViewRequester(requester).onSizeChanged { size = it }) { content() }
}

/**
 * The rows of [shown], the page's songs from [offset] on (all of them, a heading's, or a folder's own songs, which come
 * first), each playing [PageSongs.songs] from where it is in them. [place] says where the song sheet opens (a playlist:
 * the song's place in it); [note] adds a word after the artist ("12 plays"); [keys]: the rows' own keys, by place (the
 * entries of a list that may hold a song twice, [OrderedEntries]), else each song's path. With [reorder] (a list in its
 * custom order, all of it shown) each row starts with a drag handle and has TalkBack's Move up and Move down. [mark]
 * marks a row, given its song and its tap (the tour's Play a song, on Library's Songs). [reason]: a suggestion's reason
 * under a row (For you, More like this).
 */
@HiddenFromObjC
fun LazyListScope.songRows(
    list: PageSongs,
    shown: List<Song> = list.songs,
    offset: Int = 0,
    place: (Int) -> SheetPlace = { SheetPlace.List },
    note: (@Composable (Song) -> String?)? = null,
    keys: List<String> = songRowKeys(shown),
    reorder: SongReorder? = null,
    mark: @Composable (Song, onTap: () -> Unit) -> Modifier = { _, _ -> Modifier },
    reason: ((Song) -> String?)? = null,
) {
    // Places in [shown]: while a row is dragged, in the drag's order.
    val places = reorder?.shown(shown) ?: shown.indices.toList()
    items(places, key = { songRowKey(keys, it) }, contentType = { "song" }) { at ->
        val song = shown[at]
        val index = offset + at
        val reduced = LocalReducedMotion.current
        val opens = LocalUiGraph.current.features.songSheets
        val key = songRowKey(keys, at)
        val lift = reorder?.let { animateFloatAsState(if (it.heldKey == key) 1f else 0f, motion(Motion.press, reduced), label = "row lift") }
        var height by remember { mutableFloatStateOf(0f) }
        SongRow(
            song = song,
            ui = list.ui,
            selecting = list.selection.active,
            selected = song.path in list.selection.paths,
            note = note?.invoke(song),
            reason = reason?.invoke(song),
            onTap = { list.tap(song, index) },
            onCheck = { list.check(song) },
            onLongPress = if (opens) ({ list.onSelection(SongSelection(setOf(song.path))) }) else null,
            onMore = if (opens) ({ list.sheets.show(OpenSheet.Menu(song.ref, place(index))) }) else null,
            handle = reorder?.let { { DragHandle(it, shown, at, key) { height } } },
            moves = if (reorder == null) emptyList() else rowMoves(at, shown.size).map { move -> CustomAccessibilityAction(stringResource(move.words)) { reorder.move(at, move.to, shown.size); true } },
            // An extension on the list, not a composable: reduced motion is read in the row.
            modifier = if (reorder != null && lift != null) {
                reorderMotion(reorder, key, lift, MaterialTheme.colorScheme.surfaceContainerHigh, reduced, LocalDensity.current).onSizeChanged { height = it.height.toFloat() }
            } else {
                rowMotion(reduced)
            }.then(mark(song) { list.tap(song, index) }),
        )
    }
}

/**
 * The keys of [songs]' rows, by place: a song's path, so a sort or a song added at the top moves rows instead of making
 * each one new. A list that may hold a song twice keys its rows by entry instead ([OrderedEntries]).
 */
@HiddenFromObjC
fun songRowKeys(songs: List<Song>): List<String> = songs.map { "song ${it.path}" }

/**
 * The key of the row at [at] of a list's rows, by place ([keys]). A page takes its rows and their keys from one list
 * ([ListedEntry]), so no row is past the keys; should one be asked for all the same, it gets a key of its own, equal to
 * no row's and saveable as a lazy list's key must be, never a crash.
 */
@HiddenFromObjC
fun songRowKey(keys: List<String>, at: Int): String = keys.getOrNull(at) ?: "past the keys $at"

/** The longest Library waits for what leads its list before it shows the songs without it. */
internal const val HEAD_WAIT_MS: Long = 250

// Selection

/**
 * A page's selection: back leaves it, songs that leave [list] leave it once the list is [loaded] (a selection kept across
 * a turn of the phone is not cleared by the empty list before), and while it is on, its bar of verbs (Play, Add,
 * Favourite, Share, and More where its sheet has a row) stands in for the Now bar and the dock.
 */
@Composable
fun SelectionHost(selection: SongSelection, list: List<Song>, loaded: Boolean, ui: LibraryUi, sheets: SongSheets, onChange: (SongSelection) -> Unit) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val actions = rememberSongActions()
    var sharing by remember { mutableStateOf(false) }
    BackHandler(enabled = selection.active) { onChange(SongSelection()) }
    LaunchedEffect(list, loaded) { selection.within(list.takeIf { loaded }).let { if (it != selection) onChange(it) } }
    val bar: @Composable () -> Unit = {
        val picked = selection.picked(list)
        val refs = picked.map { it.ref }
        val source = pickedSource(pluralStringResource(Res.plurals.lib_songs, refs.size, plainNumber(refs.size.toLong())))
        val name = sourceLabel(source)
        SelectionBar(
            onPlay = {
                graph.player.play(refs, 0, source)
                onChange(SongSelection())
            },
            onAdd = { sheets.show(OpenSheet.AddTo(refs, source, name)) },
            onFavourite = {
                onChange(SongSelection())
                scope.launch { toasts.say(actions.favourite(refs, ui.playlists.favouriteSongs)) }
            },
            // The selection stays when nothing was shared (too many songs), so it can be made smaller.
            // A tap while the songs' files are still looked up opens no second share sheet.
            onShare = {
                if (!sharing) {
                    sharing = true
                    scope.launch {
                        val shared = try {
                            graph.shareSheet.shareSongs(picked, ui::title)
                        } finally {
                            sharing = false
                        }
                        if (shared == Shared.Opened) onChange(SongSelection())
                        toasts.say(shared)
                    }
                }
            },
            // Song info is one song's alone: no More with no row in it.
            onMore = if (refs.size == 1 || listOf(SheetRow.EDIT_TAGS, SheetRow.HIDE, SheetRow.MOVE_TO_TRASH).any(graph::offers)) ({ sheets.show(OpenSheet.More(refs)) }) else null,
        )
    }
    val current by rememberUpdatedState(bar)
    // A kept root hidden behind another dock destination keeps its selection, but not the bottom chrome.
    val active = selection.active && LocalLayerHeaded.current
    DisposableEffect(active) {
        if (active) nav.selectionBar = { current() }
        onDispose { if (active) nav.selectionBar = null }
    }
}

/** The selection's bar in place of the Now bar and the dock: Play, Add, Favourite, Share and More (null: none), each an icon over its word. */
@Composable
private fun SelectionBar(onPlay: () -> Unit, onAdd: () -> Unit, onFavourite: () -> Unit, onShare: () -> Unit, onMore: (() -> Unit)?) {
    GlassSurface(null, CircleShape, Modifier.fillMaxWidth().padding(horizontal = 12.dp), solid = true) {
        Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 4.dp)) {
            SelectionVerb(painterOf(glyph(Glyph.PLAY_ARROW_FILL)), stringResource(Res.string.lib_play), Modifier.weight(1f), onPlay)
            SelectionVerb(painterOf(glyph(Glyph.PLAYLIST_ADD)), stringResource(Res.string.lib_add), Modifier.weight(1f), onAdd)
            SelectionVerb(painterOf(glyph(Glyph.FAVORITE)), stringResource(Res.string.lib_favourite), Modifier.weight(1f), onFavourite)
            SelectionVerb(painterOf(glyph(Glyph.SHARE)), stringResource(Res.string.share), Modifier.weight(1f), onShare)
            onMore?.let { SelectionVerb(painterOf(glyph(Glyph.MORE_HORIZ)), stringResource(Res.string.lib_more), Modifier.weight(1f), it) }
        }
    }
}

@Composable
private fun SelectionVerb(icon: Painter, label: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .clickable(interactionSource = null, indication = PressIndication(RoundedCornerShape(20.dp), 0.92f), role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
}
