package app.lyrify.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import app.lyrify.library.SongRef
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.library.Artist
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.player.PlaybackCommands
import app.lyrify.player.QueueSource
import app.lyrify.settings.Settings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.Serializable

// What every Library page is built from: the state it reads, the list header, rows and tiles, and the song-list frame.

/** The [LibraryUi] of the app's stores; null until the settings are read. */
@Composable
fun rememberLibraryUi(): LibraryUi? {
    val context = LocalContext.current
    val state by remember(context) { LibraryGraph.repository(context).state }.collectAsStateWithLifecycle()
    val settings by remember(context) { Lyrify.settings(context).settings }.collectAsStateWithLifecycle(null)
    val playlists by remember(context) { LibraryGraph.playlists(context).state }.collectAsStateWithLifecycle(PlaylistsState())
    val ledger = LocalLedger.current
    val read = settings ?: return null
    return remember(state, read, playlists, ledger) { LibraryUi(state, read, playlists, ledger) }
}

/** Changes the settings in the background; a change that could not be stored says so. */
@Composable
fun rememberSettingsChange(): ((Settings) -> Settings) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    return remember(context, scope) {
        { change -> scope.launch { if (!Lyrify.settings(context).update(change)) toasts.say(resources, R.string.settings_not_saved) } }
    }
}

/** KJB's own player, for the lists' taps and headers. */
@Composable
fun rememberPlayback(): PlaybackCommands {
    val context = LocalContext.current
    return remember(context) { Lyrify.playback(context) }
}

// A page of songs

/** A page's songs as listed, where they play from, its selection and its sheets: what its header and rows act on. */
@Stable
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
 * is theirs for the index strip of a long list ([IndexedList]). [loaded] false: [songs] is empty only because the list
 * is still being read, and it has no items yet, so a place restored after a turn of the phone or the process ending
 * lands where it was, never on the header alone (area council u4). [sheet] is the page's own sheet on its songs (an
 * album's or an artist's "⋯"), always in the composition.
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
    sheet: @Composable (PageSongs) -> Unit = {},
    content: LazyListScope.(PageSongs) -> Unit,
) {
    SongPageFrame(ui, songs, source, topBar, loaded, sheet) { list, padding ->
        IndexedList(index, state, padding) {
            LazyColumn(state = state, modifier = Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp)) {
                if (loaded) content(list)
            }
        }
    }
}

/**
 * [SongListFrame] with a [body] of the page's own (Favourites' tabs under its hero), given the page's songs and the
 * room the bars take. In a [TabsFrame] (Library's Songs tab) the selection's top bar takes the shared bar's place.
 */
@Composable
fun SongPageFrame(
    ui: LibraryUi,
    songs: List<Song>,
    source: QueueSource,
    topBar: @Composable (under: Boolean, backdrop: GlassBackdrop) -> Unit,
    loaded: Boolean = true,
    sheet: @Composable (PageSongs) -> Unit = {},
    body: @Composable (PageSongs, PaddingValues) -> Unit,
) {
    val sheets = rememberSongSheets()
    var selection by rememberSaveable(stateSaver = SongSelection.Saver) { mutableStateOf(SongSelection()) }
    val playback = rememberPlayback()
    val name = sourceLabel(LocalResources.current, source)
    // Made again only when what it holds changes: every row's taps hold it (area council u4).
    val list = remember(ui, songs, source, sheets, selection, playback, name) { PageSongs(ui, songs, source, sheets, selection, { selection = it }, playback, name) }
    SelectionHost(selection, songs, loaded, ui, sheets) { selection = it }
    LocalTabPage.current?.OwnTopBar(if (selection.active) { under, backdrop -> SelectionTopBar(selection, songs, under, backdrop) { selection = it } } else null)
    PageFrame(
        topBar = { under, backdrop -> if (selection.active) SelectionTopBar(selection, songs, under, backdrop) { selection = it } else topBar(under, backdrop) },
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
    SongSheetsHost(sheets, ui) { selection = SongSelection() }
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
 * custom order, all of it shown) each row starts with a drag handle and has TalkBack's Move up and Move down. [tour]: the
 * tour's Play a song may point at these rows (Library's Songs). [reason]: a suggestion's reason in grey under a row
 * (For you, More like this).
 */
fun LazyListScope.songRows(
    list: PageSongs,
    shown: List<Song> = list.songs,
    offset: Int = 0,
    place: (Int) -> SheetPlace = { SheetPlace.List },
    note: (@Composable (Song) -> String?)? = null,
    keys: List<Any> = songRowKeys(shown),
    reorder: SongReorder? = null,
    tour: Boolean = false,
    reason: ((Song) -> String?)? = null,
) {
    // Places in [shown]: while a row is dragged, in the drag's order.
    val places = reorder?.shown(shown) ?: shown.indices.toList()
    items(places, key = { songRowKey(keys, it) }, contentType = { "song" }) { at ->
        val song = shown[at]
        val index = offset + at
        val reduced = LocalReducedMotion.current
        val key = songRowKey(keys, at)
        val lift = reorder?.let { animateFloatAsState(if (it.heldKey == key) 1f else 0f, motion(Motion.press, reduced), label = "row lift") }
        var height by remember { mutableFloatStateOf(0f) }
        val resources = LocalResources.current
        SongRow(
            song = song,
            ui = list.ui,
            selecting = list.selection.active,
            selected = song.path in list.selection.paths,
            note = note?.invoke(song),
            reason = reason?.invoke(song),
            onTap = { list.tap(song, index) },
            onCheck = { list.check(song) },
            onLongPress = { list.onSelection(SongSelection(setOf(song.path))) },
            onMore = { list.sheets.show(OpenSheet.Menu(song.ref, place(index))) },
            handle = reorder?.let { { DragHandle(it, shown, at, key) { height } } },
            moves = if (reorder == null) emptyList() else rowMoves(at, shown.size).map { move -> CustomAccessibilityAction(resources.getString(move.words)) { reorder.move(at, move.to, shown.size); true } },
            // An extension on the list, not a composable: reduced motion is read in the row.
            modifier = if (reorder != null && lift != null) {
                reorderMotion(reorder, key, lift, MaterialTheme.colorScheme.surfaceContainerHigh, reduced, LocalDensity.current).onSizeChanged { height = it.height.toFloat() }
            } else {
                rowMotion(reduced)
            }.tourTarget(TourStop.SONG.takeIf { tour }, if (tour) stringResource(R.string.tour_play_song, list.ui.title(song)) else null) { list.tap(song, index) },
        )
    }
}

/**
 * The keys of [songs]' rows, by place: a song's path, so a sort or a song added at the top moves rows instead of making
 * each one new. A list that may hold a song twice keys its rows by entry instead ([OrderedEntries]).
 */
fun songRowKeys(songs: List<Song>): List<Any> = songs.map { "song ${it.path}" }

/**
 * The key of the row at [at] of a list's rows, by place ([keys]). A page takes its rows and their keys from one list
 * ([ListedEntry]), so no row is past the keys; should one be asked for all the same, it gets a key of its own, equal to
 * no row's and saveable as a lazy list's key must be, never a crash.
 */
fun songRowKey(keys: List<Any>, at: Int): Any = keys.getOrNull(at) ?: PastTheKeys(at)

/** The key of a song row asked for past its list's keys ([songRowKey]). */
private data class PastTheKeys(val at: Int) : Serializable

// The list header

/** One choice of a few in a sort sheet: the chosen one on the brand's container with a check. */
@Composable
fun <T> SortSheet(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, onDismiss: () -> Unit, extra: @Composable () -> Unit = {}) {
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, footer = { LyrifyButton(stringResource(R.string.lib_done), onDismiss, Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY) }) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp).semantics { heading() })
        Column(Modifier.selectableGroup()) {
            options.forEach { (value, words) -> MenuRow(words, icon = null, onClick = { onSelect(value) }, selected = value == selected) }
        }
        extra()
    }
}

// Rows and tiles

/**
 * A song's row: its cover, title and artist, the lyrics icon after the artist for a song with lyrics, and for the song
 * playing its coral title, the equalizer mark and the green dot before the artist ([rowMarks]), which fade from row to
 * row as the song changes; a tap plays once a moment has passed with no second tap ([WaitingTap]), a double tap only
 * makes it a favourite ([doubleTapFavourite]; while selecting a tap acts at once), "⋯" opens the song sheet, a long
 * press selects (none without [onLongPress]). Search passes its [shownTitle] with the match highlighted, and for a song
 * found in its lyrics the matching [line] under the artist. While selecting, a tap on the row or on its round check
 * ([onCheck], 48 dp) picks or unpicks it, and a picked row has its own rounded fill ([rowFill]). In a custom order the
 * row starts with its [handle], before the cover, and TalkBack gets the row's [moves]. A suggested song may carry the suggestion [mark] before
 * its artist and its [reason] in grey under it (suggestions/). The song's length ends the artist's line ([SongLength]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    song: Song,
    ui: LibraryUi,
    selecting: Boolean,
    selected: Boolean,
    onTap: () -> Unit,
    onLongPress: (() -> Unit)?,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    onCheck: () -> Unit = onTap,
    handle: (@Composable () -> Unit)? = null,
    moves: List<CustomAccessibilityAction> = emptyList(),
    note: String? = null,
    shownTitle: AnnotatedString? = null,
    line: AnnotatedString? = null,
    mark: String? = null,
    reason: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val title = shownTitle?.text ?: ui.title(song)
    val artist = song.artist ?: stringResource(R.string.check_no_artist)
    // Its own status only: a ledger write that leaves it as it was does not draw this row again.
    val status by remember(ui, song) { derivedStateOf { ui.status(song) } }
    val marks = rowMarks(status, song.path, LocalPlayingPath.current)
    val markWords = when (marks.lyrics) {
        LyricsMark.SYNCED -> stringResource(R.string.lib_mark_synced)
        LyricsMark.PLAIN -> stringResource(R.string.lib_mark_plain)
        LyricsMark.NONE -> null
    }
    // TalkBack says the length in words, "5 minutes 7 seconds".
    val description = songRowWords(title, artist, markWords, note, line?.text, if (marks.playing) stringResource(R.string.lib_playing) else null, mark, reason, lengthWords(song.durationMs).ifEmpty { null })
    val tapLabel = stringResource(if (selecting) R.string.lib_select else R.string.lib_play)
    val holdLabel = if (onLongPress != null) stringResource(R.string.lib_select) else null
    val tap = rememberWaitingTap(onTap)
    val brand = LocalBrandColors.current
    val playing = marks.playing
    val reduced = LocalReducedMotion.current
    val fill by animateColorAsState(if (selected) brand.highlightContainer.copy(alpha = SELECTED_ALPHA) else Color.Transparent, motion(tween(Motion.QUICK_MS), reduced), label = "row fill")
    val titleInk by animateColorAsState(
        when {
            playing && selected -> brand.onHighlightContainer
            playing -> brand.highlight
            else -> colors.onSurface
        },
        motion(tween(Motion.OPEN_MS), reduced),
        label = "row title",
    )
    // The fill is the whole row's, inset from its sides and ends ([rowFill]), so neighbours selected read as two rows.
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().drawBehind { drawRowFill(fill) }.padding(start = 8.dp, end = 4.dp)) {
        // The handle starts the row where the cover would, the cover and the words moving over by its width (fx15).
        handle?.invoke()
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(ROW_FILL_CORNER))
                .doubleTapFavourite(if (selecting) null else FavouriteTarget.Song(song.ref), waiting = tap)
                .combinedClickable(onClickLabel = tapLabel, onLongClickLabel = holdLabel, onLongClick = onLongPress?.takeUnless { selecting }, onClick = tap::click)
                .semantics {
                    contentDescription = description
                    if (selecting) this.selected = selected
                    if (moves.isNotEmpty()) customActions = moves
                }
                .heightIn(min = 64.dp)
                .padding(8.dp),
        ) {
            SongCover(SongArt(song.path, song.ref.mediaStoreId))
            Column(Modifier.weight(1f).clearAndSetSemantics {}) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The song playing (.srow.playing): the equalizer mark and its title in coral.
                    RowMark(playing, reduced) {
                        Icon(painterResource(R.drawable.ic_graphic_eq), contentDescription = null, tint = if (selected) brand.onHighlightContainer else brand.highlight, modifier = Modifier.padding(end = 4.dp).size(18.dp))
                    }
                    Text(
                        shownTitle ?: AnnotatedString(title),
                        style = MaterialTheme.typography.bodyLarge,
                        color = titleInk,
                        fontWeight = if (playing) FontWeight.SemiBold else null,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The artist gives way first, so a note ("3 days ago") and the length after it always show whole.
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        // Only the song playing has the green dot.
                        RowMark(playing, reduced) { PlayingDot(Modifier.padding(end = 6.dp)) }
                        if (mark != null) SuggestedMark(mark, Modifier.padding(end = 6.dp))
                        Text(
                            artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (note != null) Text(stringResource(R.string.lib_after_dot, note), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // A song with lyrics, synced or plain: the lyrics icon right after its artist.
                        if (marks.lyrics != LyricsMark.NONE) LyricsIcon(Modifier.padding(start = 6.dp))
                    }
                    // The song's length at the row's end, before "⋯": small print in the secondary ink, never wrapped or cut.
                    SongLength(song.durationMs, Modifier.padding(start = 8.dp))
                }
                if (line != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        Icon(painterResource(R.drawable.ic_lyrics), contentDescription = null, tint = LocalBrandColors.current.highlight, modifier = Modifier.padding(top = 2.dp).size(16.dp))
                        Text(line, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (reason != null) ReasonLine(reason)
            }
        }
        // Selection starts and ends with "⋯" and the checkbox fading through each other, never swapped at once.
        Crossfade(selecting, animationSpec = tween(if (reduced) Motion.REDUCED_MS else Motion.FADE_IN_MS), label = "row end") { checking ->
            if (checking) {
                // A tap on the check picks or unpicks the song, as a tap on the row does; TalkBack has it on the row.
                val press = remember { MutableInteractionSource() }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag(CHECK_TAG)
                        .clearAndSetSemantics {}
                        .clickable(interactionSource = press, indication = null, onClick = onCheck),
                ) { LyrifyCheckbox(selected, Modifier.indication(press, PressIndication(CircleShape, 0.9f))) }
            } else {
                ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.lib_more_for, title), onMore, glass = false, tint = colors.onSurfaceVariant)
            }
        }
    }
}

/**
 * What TalkBack says for a song's row: its title, artist, lyrics, note, [length] in words and lyrics line, ([playing]) that
 * it plays, and a suggestion's [mark] and [reason].
 */
fun songRowWords(title: String, artist: String, lyrics: String?, note: String?, line: String?, playing: String?, mark: String? = null, reason: String? = null, length: String? = null): String =
    listOfNotNull(title, artist, lyrics, note, length, line, playing, mark, reason).joinToString(", ")

/**
 * The path of the song KJB's own player has loaded; the shell provides it, so its row shows it playing. A song change
 * redraws the rows that read it, not the whole shell under it (area council u1).
 */
val LocalPlayingPath = compositionLocalOf<String?> { null }

/** A selected row's fill: the brand's container at 62% (.srow.sel). */
private const val SELECTED_ALPHA = 0.62f


/** A mark of the song playing that fades and slides in and out beside the words, never appearing at once. */
@Composable
private fun RowMark(shown: Boolean, reduced: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(shown, enter = chipIn(reduced), exit = chipOut(reduced)) { content() }
}

/** The green dot before the artist of the song playing. Decorative: the row is marked by its coral title. */
@Composable
private fun PlayingDot(modifier: Modifier) {
    val color = LocalStatusColors.current[Tone.SYNCED].accent
    Canvas(modifier.size(8.dp)) { drawCircle(color) }
}

/** The lyrics icon after a song's artist, in the secondary ink. Decorative: the row says "Synced lyrics" or "Lyrics". */
@Composable
fun LyricsIcon(modifier: Modifier = Modifier) {
    Icon(painterResource(R.drawable.ic_lyrics), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier.size(15.dp))
}

/** "New playlist", "New queue": a row with a plus tile and a coral title. */
@Composable
fun NewRow(title: String, onClick: () -> Unit) {
    val brand = LocalBrandColors.current
    NavRow(title = title, sub = null, titleColor = brand.highlight, lead = { Tile(R.drawable.ic_add, MaterialTheme.colorScheme.surfaceContainerHigh, brand.highlight) }, trailing = null, onClick = onClick)
}

/**
 * The covers of a list's mosaic (the prototype's .mosaic): the first song of each folder (an album, mostly), the first
 * four; two or three fill the four places in turn; one stays a single cover.
 */
fun mosaicCovers(songs: List<SongRef>): List<SongRef> {
    val firsts = songs.distinctBy { it.path.substringBeforeLast('/') }.take(MOSAIC)
    return if (firsts.size in 2 until MOSAIC) List(MOSAIC) { firsts[it % firsts.size] } else firsts
}

private const val MOSAIC = 4

/** A playlist's tile: a 2x2 mosaic of its covers ([mosaicCovers]), one cover, or the playlist icon when it is empty. */
@Composable
fun PlaylistTile(playlist: Playlist, size: Dp = 48.dp) = MosaicTile(playlist.songs, size)

/**
 * A list's tile: a 2x2 mosaic of [songs]' covers ([mosaicCovers]), one cover, or the playlist icon when there is none; its
 * [corner] the prototype's, 14 dp at 48 dp (.mosaic) and 28 dp on a page's hero (.mosaic.big), unless a smaller tile says.
 */
@Composable
fun MosaicTile(songs: List<SongRef>, size: Dp = 48.dp, corner: Dp = if (size > 64.dp) 28.dp else 14.dp) {
    val covers = remember(songs) { mosaicCovers(songs) }
    val shape = RoundedCornerShape(corner)
    when (covers.size) {
        0 -> Tile(R.drawable.ic_queue_music, size = size, corner = corner)
        1 -> covers.single().let { SongCover(SongArt(it.path, it.mediaStoreId), size = size, shape = shape) }
        else -> Column(Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            covers.chunked(2).forEach { pair ->
                Row {
                    pair.forEach { SongCover(SongArt(it.path, it.mediaStoreId), size = size / 2, shape = RectangleShape) }
                }
            }
        }
    }
}

/** An artist's round image: the cover of their newest album, or their initials. */
@Composable
fun ArtistAvatar(artist: Artist, size: Dp = 48.dp) {
    val cover = artist.albums.firstOrNull()?.songs?.firstOrNull() ?: artist.songs.firstOrNull()?.takeIf { artist.albums.isNotEmpty() }
    if (cover != null) {
        SongCover(SongArt(cover.path, cover.ref.mediaStoreId), size = size, shape = CircleShape)
        return
    }
    val initials = artist.name.split(' ').filter(String::isNotBlank).take(2).joinToString("") { it.take(1) }.uppercase()
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer)) {
        Text(initials, style = if (size > 64.dp) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

/**
 * An album as a card: its cover filling the width, its title and a line under it ([sub]: the artist, or the year). With
 * [favourite] a second tap soon after the one that opened it makes the album a favourite ([doubleTapFavourite]). Its
 * [ALBUM_CARD_TAG] reaches UiAutomator as a resource id, so a device test opens an album without knowing any.
 */
@Composable
fun AlbumCard(title: String, sub: String?, cover: Song?, modifier: Modifier = Modifier, favourite: FavouriteTarget? = null, onClick: () -> Unit) {
    val words = listOfNotNull(title, sub).joinToString(", ")
    Column(
        modifier
            .clip(RoundedCornerShape(22.dp))
            .doubleTapFavourite(favourite)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = words
                testTagsAsResourceId = true
            }
            .testTag(ALBUM_CARD_TAG)
            .padding(bottom = 8.dp),
    ) {
        // Square across the card, without measuring its width in a subcomposition per card (council round 2).
        SongCover(cover?.let { SongArt(it.path, it.ref.mediaStoreId) }, Modifier.fillMaxWidth().aspectRatio(1f), shape = RoundedCornerShape(20.dp))
        Text(title, style = CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp).clearAndSetSemantics {})
        if (sub != null) Text(sub, style = CardLine, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
    }
}

/** An album card's test tag. */
const val ALBUM_CARD_TAG: String = "album card"

/** An album card's title (.acard .at, 15/20 medium) and line (.aa, 13/18). */
private val CardTitle = body(15f, 20, 500)
private val CardLine = body(13f, 18)

/**
 * A section's title over a list, with its count and maybe "View all"; [top] dp above it (Built for you's less, fx5), at
 * least [height] tall (Built for you's lower, fx7).
 */
@Composable
fun ListHeading(title: String, count: Int? = null, top: Dp = 8.dp, height: Dp = 48.dp, onViewAll: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = height).padding(start = ScreenPadding, end = 4.dp, top = top),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        if (count != null) {
            Text(
                formatCount(count),
                style = MaterialTheme.typography.labelLarge.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Box(Modifier.weight(1f))
        if (onViewAll != null) LyrifyButton(stringResource(R.string.lib_view_all), onViewAll, kind = ButtonKind.GHOST, compact = true)
    }
}

