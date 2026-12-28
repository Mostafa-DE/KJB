@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.library.Library
import app.lyrify.library.Playlist
import app.lyrify.library.Song
import app.lyrify.library.mostPlayed
import app.lyrify.library.needsPlays
import app.lyrify.library.notPlayed
import app.lyrify.library.recentlyAdded
import app.lyrify.library.recentlyPlayed
import app.lyrify.library.sortSongs
import app.lyrify.newCollator
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueTarget
import app.lyrify.player.SongsTabSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.LyricsFilter
import app.lyrify.settings.Settings
import app.lyrify.settings.SongList
import app.lyrify.settings.SortSongs
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.add_title
import app.lyrify.sharedui.lib_built_for_you
import app.lyrify.sharedui.lib_new_playlist
import app.lyrify.sharedui.lib_no_songs
import app.lyrify.sharedui.lib_noun_playlists
import app.lyrify.sharedui.lib_noun_songs
import app.lyrify.sharedui.lib_open_first
import app.lyrify.sharedui.lib_opens_on
import app.lyrify.sharedui.lib_queues
import app.lyrify.sharedui.lib_queues_count
import app.lyrify.sharedui.lib_show
import app.lyrify.sharedui.lib_show_all
import app.lyrify.sharedui.lib_songs
import app.lyrify.sharedui.lib_sort
import app.lyrify.sharedui.lib_sort_filter
import app.lyrify.sharedui.lib_tab_hold
import app.lyrify.sharedui.lib_your_playlists
import app.lyrify.sharedui.library_tab_albums
import app.lyrify.sharedui.library_tab_artists
import app.lyrify.sharedui.library_tab_books
import app.lyrify.sharedui.library_tab_folders
import app.lyrify.sharedui.library_tab_genres
import app.lyrify.sharedui.library_tab_playlists
import app.lyrify.sharedui.library_tab_songs
import app.lyrify.sharedui.menu_more
import app.lyrify.sharedui.nav_attention
import app.lyrify.sharedui.songs_empty_folder
import app.lyrify.sharedui.songs_empty_title
import app.lyrify.sharedui.songs_no_match
import app.lyrify.sharedui.songs_title
import app.lyrify.sharedui.suggest_on_repeat
import app.lyrify.sharedui.suggest_weekly
import app.lyrify.stats.sinceOf
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// Library's pages: its root with the tabs, the Playlists tab's root, and Library > Songs with a lyrics filter.

/**
 * Library, the first tab, at its root: the text tabs ("Library tabs" in Settings shows, hides and orders them) over
 * Songs, Playlists, Albums, Artists, Folders and Genres, as pages that follow the finger left and right ([TabsFrame]):
 * each keeps its list and its place while another shows. Library's icon opens it on the tab it opens on
 * ([libraryOpensOn]: the first in the order, or the one chosen by holding it, "Open here first"); tapping it again there
 * goes to the top of its list. While the bar leaves Search or Tools off, the buttons of those the phone has sit in its top
 * bar ([OffBarButtons]).
 * [onAddMusic] opens Add music, from the "⋯" on every tab and from an empty library: the iPhone's, null on Android.
 * The marks are the tour's, Android's to pass: on the tabs, on each of those buttons, and on a song's row, which a tap plays.
 */
@Composable
fun LibraryPage(
    tabsMark: Modifier = Modifier,
    barMark: (DockTab) -> Modifier = { Modifier },
    songMark: @Composable (title: String, onTap: () -> Unit) -> Modifier = { _, _ -> Modifier },
    onAddMusic: (() -> Unit)? = null,
) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val ui = rememberLibraryUi() ?: return
    val dock = LocalDockBar.current
    val tabs = shownLibraryTabs(ui.settings.library, ui.library, graph.features.books)
    val opensOn = libraryOpensOn(tabs, ui.settings.library.opensOn)
    val tab = nav.state.libraryTab?.takeIf { it in tabs } ?: opensOn
    val head = rememberLibraryHead(ui.settings, opensOn)
    val reselect = nav.state.reselectsOf(DockTab.LIBRARY)
    val sheets = rememberSongSheets()
    // The rows only the Playlists tab's "⋯" has (B1).
    val fileRows = if (graph.features.backupFiles) graph.rememberPlaylistFileRows() else null
    val pager = rememberTabPager(tabs, tabs.indexOf(tab)) { at -> tabs.getOrNull(at)?.let { pickLibraryTabAt(nav, it, opensOn) } }
    // A kept tab that is the one Library opens on (the tour's Songs, "Open here first" on the tab shown) is forgotten,
    // so one tap of the icon there goes to the top.
    LaunchedEffect(tab, opensOn) { pickLibraryTabAt(nav, tab, opensOn) }
    val labels = tabs.map { stringResource(it.words) }
    val hold = rememberOpenHereFirst(tabs, opensOn)
    val topBar: @Composable (Boolean, GlassBackdrop) -> Unit = { under, backdrop ->
        Column {
            MainTopBar(DockTab.LIBRARY, under, backdrop, actions = {
                LibraryMenu(sheets, fileRows, playlists = pager.current == LibraryTab.PLAYLISTS, onAddMusic)
                OffBarButtons(dock, barMark, nav::select)
            })
            TopBand(under, backdrop) { PagerTabs(pager, labels, tabsMark, hold) }
        }
    }
    val library = ui.library
    if (library == null) {
        PageFrame(topBar = topBar) { padding -> graph.LibraryUnavailable(ui.state, Modifier.padding(padding)) }
    } else {
        TabsFrame(pager, topBar) { shown ->
            when (shown) {
                LibraryTab.SONGS -> SongsTab(ui, library, head, reselect, topBar, songMark, onAddMusic)
                LibraryTab.FOLDERS -> FoldersTab(ui, library, head, reselect, topBar)
                else -> PageFrame(topBar = topBar) { padding ->
                    when (shown) {
                        LibraryTab.PLAYLISTS -> PlaylistsTab(ui, library, padding, reselect, sheets, inLibrary = true, head)
                        LibraryTab.ALBUMS -> AlbumsTab(ui, library, head, padding, reselect)
                        LibraryTab.ARTISTS -> ArtistsTab(ui, library, head, padding, reselect)
                        LibraryTab.GENRES -> GenresTab(library, head, padding, reselect)
                        LibraryTab.BOOKS -> BooksTab(library, padding, reselect, inLibrary = true, head)
                        LibraryTab.SONGS, LibraryTab.FOLDERS -> Unit
                    }
                }
            }
        }
    }
    SongSheetsHost(sheets, ui)
}

/**
 * [LibraryHead], null until Huddle, the cards friends sent and the month's recap are read: the tabs show no row until
 * then, so the friends row, a friend's card and the recap card are in the first frame with the songs and never push
 * them down a moment later (area council u4). Space kept for them instead would leave a gap for a user with no friends.
 * All three are read from the phone, never the network, while the songs are sorted; one still unread after
 * [HEAD_WAIT_MS] (the recap reads the whole play log) is left out until it is read, so it never holds the songs back.
 */
@Composable
private fun rememberLibraryHead(settings: Settings, opensOn: LibraryTab): LibraryHead? {
    val graph = LocalUiGraph.current
    val huddle = rememberHuddle()
    val state = huddle.state.collectAsStateWithLifecycle(initialValue = null)
    val inbox = huddle.inbox.collectAsStateWithLifecycle(initialValue = null)
    val recap = if (graph.features.insights) graph.rememberRecapDue(settings) else null
    val waited by produceState(false) {
        delay(HEAD_WAIT_MS)
        value = true
    }
    return remember(opensOn, recap) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (!waited && (state.value == null || inbox.value == null || (recap != null && recap.value == null))) return@derivedStateOf null
            LibraryHead(opensOn, recap?.value?.month, state.value?.friends.orEmpty().isNotEmpty(), state, inbox)
        }
    }.value
}

/** Whether Library shows [tab] now: the Books tab only on a phone with [books], while the library holds one. */
fun libraryTabShows(tab: LibraryTab, library: Library?, books: Boolean): Boolean = tab != LibraryTab.BOOKS || books && library?.books?.isNotEmpty() == true

/** Library's tabs as it shows them: those shown in [settings]' order that [library] has (Books only with a book, on a phone with [books]); Songs at least. */
fun shownLibraryTabs(settings: LibrarySettings, library: Library?, books: Boolean): List<LibraryTab> =
    settings.tabs.filter { it.shown && libraryTabShows(it.tab, library, books) }.map { it.tab }.ifEmpty { listOf(LibraryTab.SONGS) }

/**
 * Playlists, the second tab, at its root: the same list as Library's Playlists tab ([PlaylistsTab]) and the same "⋯" but
 * for Library's Add music, under its own top bar. Tapping Playlists again goes to the top of the list.
 */
@Composable
fun PlaylistsPage() {
    val nav = LocalNavigator.current
    val ui = rememberLibraryUi() ?: return
    val graph = LocalUiGraph.current
    val sheets = rememberSongSheets()
    val fileRows = if (graph.features.backupFiles) graph.rememberPlaylistFileRows() else null
    val library = ui.library
    PageFrame(
        topBar = { under, backdrop ->
            MainTopBar(DockTab.PLAYLISTS, under, backdrop, actions = { LibraryMenu(sheets, fileRows) })
        },
    ) { padding ->
        FadeThrough(library, Modifier.fillMaxSize(), kind = { it == null }) { shown ->
            if (shown == null) graph.LibraryUnavailable(ui.state, Modifier.padding(padding)) else PlaylistsTab(ui, shown, padding, nav.state.reselectsOf(DockTab.PLAYLISTS), sheets, inLibrary = false, head = null)
        }
    }
    SongSheetsHost(sheets, ui)
}

/**
 * Library's top bar buttons for Search and Tools while the bar leaves them off ([offBar]) and the phone has them, so both,
 * and Settings in Tools, stay in reach; Tools' button carries its dot, and TalkBack hears it as on the bar. The tour
 * points at them by [mark].
 */
@Composable
private fun OffBarButtons(bar: DockBar, mark: (DockTab) -> Modifier, onSelect: (DockTab) -> Unit) {
    offBar(bar.items).filter(LocalUiGraph.current.features::offers).forEach { tab ->
        val dot = tab == DockTab.TOOLS && bar.toolsDot
        val name = dockItemName(stringResource(tab.label), if (dot) stringResource(Res.string.nav_attention) else null)
        Box(mark(tab)) {
            ChromeIconButton(tab.icon, name, { onSelect(tab) })
            if (dot) DotBadge(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp))
        }
    }
}

/**
 * Holding one of Library's tabs: "Open here first", on (checked) for the tab Library opens on; picked, Library opens
 * there whatever the order (Settings > Library tabs goes back to the first in the order), and a message says so.
 */
@Composable
private fun rememberOpenHereFirst(tabs: List<LibraryTab>, opensOn: LibraryTab): TabHold {
    val change = rememberSettingsChange()
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val label = stringResource(Res.string.lib_tab_hold)
    val picked by rememberUpdatedState(tabs to opensOn)
    return remember(label) {
        TabHold(label) { index, close ->
            val (shown, first) = picked
            val chosen = shown.getOrNull(index)
            MenuRow(stringResource(Res.string.lib_open_first), glyph(Glyph.FLAG), selected = chosen == first, onClick = {
                close()
                if (chosen != null) {
                    change { it.copy(library = it.library.copy(opensOn = chosen)) }
                    scope.launch { toasts.show(Toast(getString(Res.string.lib_opens_on, getString(chosen.words)))) }
                }
            })
        }
    }
}

/**
 * The "⋯" over Library and Playlists: [onAddMusic]'s Add music, then over the list of [playlists] New playlist and
 * [fileRows], Export all and Import (B1), each where the phone has it. None with no row in it.
 */
@Composable
private fun LibraryMenu(sheets: SongSheets, fileRows: (@Composable (close: () -> Unit) -> Unit)?, playlists: Boolean = true, onAddMusic: (() -> Unit)? = null) {
    val newPlaylist = playlists && LocalUiGraph.current.features.newPlaylists
    val files = fileRows?.takeIf { playlists }
    if (!newPlaylist && files == null && onAddMusic == null) return
    var menu by remember { mutableStateOf(false) }
    Box {
        ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.menu_more), { menu = true })
        LyrifyMenu(expanded = menu, onDismiss = { menu = false }) {
            if (onAddMusic != null) {
                MenuRow(stringResource(Res.string.add_title), glyph(Glyph.LIBRARY_MUSIC), onClick = {
                    menu = false
                    onAddMusic()
                })
            }
            if (newPlaylist) {
                MenuRow(stringResource(Res.string.lib_new_playlist), glyph(Glyph.PLAYLIST_ADD), onClick = {
                    menu = false
                    sheets.show(OpenSheet.NewPlaylist(emptyList()))
                })
            }
            files?.invoke { menu = false }
        }
    }
}

/** Songs: every song in the chosen order and "Show" filter, with headings; the sort and filter sheet from the chip. */
@Composable
private fun SongsTab(ui: LibraryUi, library: Library, head: LibraryHead?, reselect: Int, topBar: @Composable (Boolean, GlassBackdrop) -> Unit, songMark: @Composable (String, () -> Unit) -> Modifier, onAddMusic: (() -> Unit)?) {
    val settings = ui.settings.library
    val change = rememberSettingsChange()
    val plays = rememberPlays(settings.songSort.needsPlays)
    // Today and This week turn with the day in an app kept running, as Insights' days do.
    val today = rememberToday()
    val now = remember(library, today) { Clock.System.now().toEpochMilliseconds() }
    // A sort by plays waits for them: never shown first in the order of a list without any. Its headings and the index
    // strip's stops are worked out with it, off the main thread too (PW1). Only while Library shows: kept behind another
    // dock destination or a page, or under a full-screen view (the player, Companion Now), a ledger write (one per song a
    // sweep looks up) sorts nothing, and the list it had stays until one catch-up sort as it shows again, none when
    // nothing changed meanwhile (the same inputs, told apart by identity: comparing a ledger by its entries would cost
    // the main thread on every write while Library shows). Its focus and Back follow the page layer as before, and the
    // shell keeps it from TalkBack under a full-screen view.
    // The ledger is read only under a "Show" filter, here and not by the tab, and a write filters the library's sort
    // kept from before ([songsTab]): it sorts nothing, and leaves the list as it was unless its songs changed (area
    // council u4). That sort is made before any write is read, so a sweep's writes never restart it, and kept by what
    // the order reads: a change of "Show" filter only filters it.
    val nav = LocalNavigator.current
    val uncovered by remember(nav) { derivedStateOf { nav.state.views.isEmpty() } }
    val shown = LocalLayerHeaded.current && uncovered
    val sortedFor = remember { Kept<List<Any?>?>(null) }
    val inOrder = remember { Kept<Pair<List<Any?>, List<Song>>?>(null) }
    val listed by produceState<Triple<List<Song>, List<Triple<ListSection, Int, List<Song>>>, ListIndex>?>(null, library, settings, plays, shown, now) {
        val known = plays ?: return@produceState
        if (!shown) return@produceState
        // No sort reads the ledger or the filter (sortSongs takes neither); one that did would key on it here.
        val sorting = settings.copy(songFilter = LyricsFilter.ALL)
        val all = inOrder.value?.takeIf { (by, _) -> by[0] === library && by[1] == sorting && by[2] === known }?.second
            ?: withContext(Dispatchers.Default) { sortSongs(library.songs, settings.songSort, settings, settings.songReversed, known) }.also { inOrder.value = listOf(library, sorting, known) to it }
        // Each write told apart by which ledger it is ([Kept]), never by its entries, which would walk every song's.
        snapshotFlow { Kept(if (settings.songFilter != LyricsFilter.ALL) ui.ledger else null) }.collectLatest { kept ->
            val ledger = kept.value
            val inputs = listOf(library, ledger, settings, known, today)
            if (sortedFor.value?.zip(inputs)?.all { (kept, now) -> kept === now } == true) return@collectLatest
            val before = value
            // Only a ledger write may leave the list as it was: a play, a setting or a new day can head the same songs
            // differently (Last played after a replay of the top song, council round 2).
            val onlyLedger = sortedFor.value?.let { it[0] === library && it[2] === settings && it[3] === known && it[4] === today } == true
            value = withContext(Dispatchers.Default) {
                val songs = songsTab(library.songs, { ledger?.entries?.get(it.path)?.status }, settings, known, sorted = all)
                if (onlyLedger && songs == before?.first) return@withContext before
                val sections = sectionsOf(songs, settings, now, TimeZone.currentSystemDefault(), known)
                val heads = sections.filter { it.first != ListSection.None }.mapTo(HashSet()) { it.second }
                Triple(songs, sections, listIndex(songs, headed = { it in heads }) { songIndexKey(it, settings.songSort, settings) })
            }
            sortedFor.value = inputs
        }
    }
    val songs = listed?.first.orEmpty()
    val sections = listed?.second.orEmpty()
    // Made once per sort: a ledger write that leaves the list as it was makes no row keys again (area council u1).
    val keys = remember(sections) { sections.map { songRowKeys(it.third) } }
    // The songs are sorted and about to show: Android's "fully drawn" for a start on Songs, the tab Library opens on
    // unless the user chose another, and the startup benchmark's time to full display.
    if (listed != null && head != null) ReportDrawn()
    val state = rememberLazyListState()
    var sorting by rememberSaveable { mutableStateOf(false) }
    ReselectToTop(reselect) { state.animateScrollToItem(0) }
    val source = SongsTabSource
    val graph = LocalUiGraph.current
    val reduced = LocalReducedMotion.current
    SongListFrame(ui, songs, source, topBar, state, loaded = listed != null, index = listed?.third) { list ->
        // Nothing until what leads the list is known too, so it never moves in above the songs (area council u4).
        if (head == null) return@SongListFrame
        recapCard(LibraryTab.SONGS, head)
        // Huddle's friends and the newest card a friend sent, on the tab Library opens on (plan part 3).
        huddleFriends(LibraryTab.SONGS, head)
        if (graph.features.suggestions) item(key = "built for you", contentType = "built for you") { Box(rowMotion(reduced)) { graph.BuiltForYouShelf(ui) } }
        item(key = "header", contentType = "header") {
            Box(rowMotion(reduced)) { ListHeader(songs.size, pluralStringResource(Res.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, sort = songsOrder(settings), onSort = { sorting = true }) }
        }
        if (listed != null && songs.isEmpty()) {
            item(key = "empty", contentType = "empty") {
                if (library.songs.isEmpty()) {
                    EmptyState(
                        EmptyArt.Glyph,
                        stringResource(Res.string.songs_empty_title),
                        rowMotion(reduced),
                        text = stringResource(if (graph.features.otherPlayers) Res.string.lib_no_songs else Res.string.songs_empty_folder),
                        action = if (onAddMusic != null) stringResource(Res.string.add_title) else null,
                        onAction = { onAddMusic?.invoke() },
                    )
                } else {
                    EmptyState(
                        EmptyArt.Icon(glyph(Glyph.SEARCH_OFF)),
                        stringResource(Res.string.songs_no_match),
                        rowMotion(reduced),
                        action = stringResource(Res.string.lib_show_all),
                        onAction = { change { it.copy(library = it.library.copy(songFilter = LyricsFilter.ALL)) } },
                    )
                }
            }
        }
        sections.forEachIndexed { at, (section, start, slice) ->
            if (section != ListSection.None) stickyHeader(key = "section $start", contentType = "section") { SectionChip(sectionWords(section)) }
            songRows(list, slice, offset = start, keys = keys[at], mark = { song, tap -> songMark(ui.title(song), tap) })
        }
    }
    if (sorting) {
        val filters = graph.features.lyricsLookup
        // Counted off the main thread on each ledger write while the sheet is open, each told apart by which ledger it is.
        val counts by produceState<Map<LyricsFilter, Int>?>(if (filters) null else emptyMap(), library) {
            if (filters) snapshotFlow { Kept(ui.ledger) }.collectLatest { kept -> value = withContext(Dispatchers.Default) { filterCounts(library.songs) { kept.value.entries[it.path]?.status } } }
        }
        // Opened once counted, a few milliseconds: no chip widens as its count comes while the sheet slides in (council
        // round 3).
        val counted = counts ?: return
        SortSheet(
            title = stringResource(if (filters) Res.string.lib_sort_filter else Res.string.lib_sort),
            options = songSorts().map { it to stringResource(it.words) },
            selected = settings.songSort,
            onSelect = { sort -> change { if (sort == it.library.songSort) it else it.copy(library = it.library.copy(songSort = sort, songReversed = false)) } },
            onDismiss = { sorting = false },
        ) {
            SortWayChips(settings.songSort.ways, settings.songReversed) { reversed -> change { it.copy(library = it.library.copy(songSort = it.library.shownWith(graph.features).songSort, songReversed = reversed)) } }
            if (filters) {
                SectionTitle(stringResource(Res.string.lib_show), Modifier.padding(top = 16.dp, bottom = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LyricsFilter.entries.forEach { filter ->
                        LyrifyChip(
                            selected = settings.songFilter == filter,
                            onClick = { change { it.copy(library = it.library.copy(songFilter = filter)) } },
                            role = Role.RadioButton,
                            count = counted[filter],
                        ) {
                            Text(stringResource(filter.words), maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Playlists, in Library's Playlists tab and on the Playlists tab's root: the pinned Queues row ("4 queues"), Built for
 * you (Favourites, the Weekly mix while it is on, On Repeat, Most played, Recently played, Recently added, Not played),
 * then the user's playlists by name and New playlist; Queues, the mixes, the lists by plays and New playlist only where
 * [UiFeatures] has them.
 */
@Composable
private fun PlaylistsTab(ui: LibraryUi, library: Library, padding: PaddingValues, reselect: Int, sheets: SongSheets, inLibrary: Boolean, head: LibraryHead?) {
    val nav = LocalNavigator.current
    val graph = LocalUiGraph.current
    val playback = rememberPlayback()
    val brand = LocalBrandColors.current
    // Favourites, every song in a playlist and each playlist by name with its count, found off the main thread once per
    // change: several long playlists are thousands of lookups (area council u4). The list shows once they are found, so
    // no count reads 0 first.
    val listed by produceState<Triple<List<Song>, List<Song>, List<Pair<Playlist, Int>>>?>(null, library, ui.playlists) {
        value = withContext(Dispatchers.Default) {
            val favourites = library.listed(ui.playlists.favouriteSongs)
            val playlists = ui.playlists.playlists.sortedWith(compareBy(Comparator(newCollator()::compare)) { it.name }).map { it to library.listed(it.songs) }
            Triple(favourites, (favourites + playlists.flatMap { it.second }).distinctBy { it.path }, playlists.map { (playlist, songs) -> playlist to songs.size })
        }
    }
    val playlists = listed?.third.orEmpty()
    // Counted again on each play logged and as the day turns, each over the period its list was left on.
    val written by remember(graph) { graph.playsWritten }.collectAsState()
    val today = rememberToday()
    val features = graph.features
    // Null until read, so no row reads 0 first.
    val most by produceState<Int?>(null, library, written, ui.settings.library, today) {
        if (features.playCounts) value = mostPlayed(graph.plays, library, sinceOf(ui.settings.library.periodOf(SongList.MOST_PLAYED), Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault())).size
    }
    val played by produceState<Int?>(null, library, written, ui.settings.library, today) {
        if (features.playCounts) value = recentlyPlayed(graph.plays, library, sinceOf(ui.settings.library.periodOf(SongList.RECENTLY_PLAYED), Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault())).size
    }
    // Off the main thread: over all time each may be the whole library.
    val added by produceState<Int?>(null, library, ui.settings.library, today) {
        value = withContext(Dispatchers.Default) { recentlyAdded(library, sinceOf(ui.settings.library.periodOf(SongList.RECENTLY_ADDED), Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault())).size }
    }
    val unplayed by produceState<Int?>(null, library, written, ui.settings.library, today) {
        if (features.playCounts) value = withContext(Dispatchers.Default) { notPlayed(graph.plays, library, sinceOf(ui.settings.library.periodOf(SongList.NOT_PLAYED), Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault())).size }
    }
    val weekly = if (features.suggestions && ui.settings.suggestions.weeklyMix) graph.rememberWeeklyLine(library, ui.settings.suggestions) else null
    val repeat = if (features.suggestions) graph.rememberOnRepeatLine(library) else null
    val queues by remember(playback) { playback.queues }.collectAsStateWithLifecycle()
    val source = QueueSource(SourceKind.SONGS, "tab:playlists", stringResource(Res.string.library_tab_playlists))
    // The lists Built for you shows: the built-in ones, those by plays only where plays are kept, On Repeat, and the
    // Weekly mix while it is on.
    val builtIn = BuiltInList.entries.count { features.playCounts || it !in LISTS_BY_PLAYS } + listOfNotNull(weekly, repeat).size
    val state = rememberLazyListState()
    ReselectToTop(reselect) { state.animateScrollToItem(0) }
    val reduced = LocalReducedMotion.current
    // New playlist comes after the playlists the strip goes by.
    IndexedList(rememberListIndex(playlists, rowKey = { it.first.id }) { IndexKey.Name(it.first.name) }, state, padding, after = if (features.newPlaylists) 1 else 0) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp)) {
            val (favourites, songs) = listed ?: return@LazyColumn
            if (inLibrary) {
                // Nothing until what leads the list is known, so it never moves in above the playlists.
                if (head == null) return@LazyColumn
                recapCard(LibraryTab.PLAYLISTS, head)
                huddleFriends(LibraryTab.PLAYLISTS, head)
            }
            item(key = "header", contentType = "header") {
                Box(rowMotion(reduced)) {
                    val count = playlists.size + builtIn
                    ListHeader(count, pluralStringResource(Res.plurals.lib_noun_playlists, count), { playback.shuffle(songs.map { it.ref }, source) }, { playback.play(songs.map { it.ref }, 0, source) }, songs = songs.size)
                }
            }
            if (features.player) item(key = "queues", contentType = "row") {
                NavRow(stringResource(Res.string.lib_queues), queuesCount(queues)?.let { pluralStringResource(Res.plurals.lib_queues_count, it, plainNumber(it.toLong())) }, rowMotion(reduced), lead = { Tile(glyph(Glyph.QUEUES), brand.highlightContainer, brand.onHighlightContainer) }) {
                    nav.open(Page.Queues)
                }
            }
            item(key = "built heading", contentType = "heading") { Box(rowMotion(reduced)) { ListHeading(stringResource(Res.string.lib_built_for_you)) } }
            item(key = "favourites", contentType = "built in") { Box(rowMotion(reduced)) { BuiltInRow(BuiltInList.FAVOURITES, favourites.size) } }
            if (weekly != null) {
                item(key = "weekly", contentType = "built in") {
                    NavRow(stringResource(Res.string.suggest_weekly), weekly, rowMotion(reduced), lead = { Tile(glyph(Glyph.CALENDAR_MONTH), brand.suggestionContainer, brand.suggestion) }) { nav.open(Page.WeeklyMix) }
                }
            }
            if (repeat != null) {
                item(key = "on repeat", contentType = "built in") {
                    NavRow(stringResource(Res.string.suggest_on_repeat), repeat, rowMotion(reduced), lead = { Tile(glyph(Glyph.REPEAT), brand.suggestionContainer, brand.suggestion) }) { nav.open(Page.OnRepeat) }
                }
            }
            if (features.playCounts) item(key = "most", contentType = "built in") { Box(rowMotion(reduced)) { BuiltInRow(BuiltInList.MOST_PLAYED, most) } }
            if (features.playCounts) item(key = "played", contentType = "built in") { Box(rowMotion(reduced)) { BuiltInRow(BuiltInList.RECENTLY_PLAYED, played) } }
            item(key = "added", contentType = "built in") { Box(rowMotion(reduced)) { BuiltInRow(BuiltInList.RECENTLY_ADDED, added) } }
            if (features.playCounts) item(key = "unplayed", contentType = "built in") { Box(rowMotion(reduced)) { BuiltInRow(BuiltInList.NOT_PLAYED, unplayed) } }
            if (features.newPlaylists || playlists.isNotEmpty()) item(key = "yours heading", contentType = "heading") { Box(rowMotion(reduced)) { ListHeading(stringResource(Res.string.lib_your_playlists)) } }
            items(playlists, key = { "playlist ${it.first.id}" }, contentType = { "row" }) { (playlist, count) ->
                NavRow(playlist.name, pluralStringResource(Res.plurals.lib_songs, count, plainNumber(count.toLong())), rowMotion(reduced), favourite = FavouriteTarget.playlist(playlist.id), lead = { PlaylistTile(playlist) }) {
                    nav.open(Page.Playlist(playlist.id))
                }
            }
            if (features.newPlaylists) item(key = "new", contentType = "new") { Box(rowMotion(reduced)) { NewRow(stringResource(Res.string.lib_new_playlist)) { sheets.show(OpenSheet.NewPlaylist(emptyList())) } } }
        }
    }
}

/** The Queues row's count: every queue, the one playing too; null when there is none, so the row never reads 0. */
internal fun queuesCount(queues: List<QueueTarget>): Int? = queues.size.takeIf { it > 0 }

/** Library > Songs with a lyrics filter, from the AI's results and Check these: the library's songs with that status, by title. */
@Composable
fun SongsPage(page: Page.Songs) {
    val nav = LocalNavigator.current
    val ui = rememberLibraryUi() ?: return
    val library = ui.library
    val title = (page.status?.style?.label ?: page.group?.label)?.let { stringResource(it) } ?: stringResource(Res.string.songs_title)
    val settings = ui.settings.library
    // By title once, off the main thread; each ledger write (the AI's run or a sweep this page was opened from) filters
    // that again there, and the list changes only when its songs do (area council u4).
    val matching by produceState<List<Song>?>(null, library, page, settings) {
        if (library == null) return@produceState
        val all = withContext(Dispatchers.Default) { sortSongs(library.songs, SortSongs.TITLE, settings) }
        // Each write told apart by which ledger it is ([Kept]), never by its entries, which would walk every song's.
        snapshotFlow { Kept(ui.ledger) }.collectLatest { kept ->
            val ledger = kept.value
            value = withContext(Dispatchers.Default) {
                all.filter { song ->
                    val status = ledger.entries[song.path]?.status
                    (page.group == null || status?.group == page.group) && (page.status == null || status == page.status)
                }
            }
        }
    }
    val songs = matching.orEmpty()
    val source = QueueSource(SourceKind.SONGS, "status:${page.group}:${page.status}", title)
    val reduced = LocalReducedMotion.current
    SongListFrame(ui, songs, source, topBar = { under, backdrop -> BackTopBar(title, under, backdrop) { nav.back() } }, loaded = matching != null, index = rememberSongIndex(songs, SortSongs.TITLE, settings)) { list ->
        item(key = "header", contentType = "header") { Box(rowMotion(reduced)) { ListHeader(songs.size, pluralStringResource(Res.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, onAddAll = list::addAll) } }
        if (matching != null && songs.isEmpty()) item(key = "empty", contentType = "empty") { EmptyState(EmptyArt.Icon(glyph(Glyph.SEARCH_OFF)), stringResource(Res.string.songs_no_match), rowMotion(reduced)) }
        songRows(list)
    }
}

/** A Library tab's name. */
@HiddenFromObjC
val LibraryTab.words: StringResource
    get() = when (this) {
        LibraryTab.SONGS -> Res.string.library_tab_songs
        LibraryTab.ALBUMS -> Res.string.library_tab_albums
        LibraryTab.ARTISTS -> Res.string.library_tab_artists
        LibraryTab.FOLDERS -> Res.string.library_tab_folders
        LibraryTab.PLAYLISTS -> Res.string.library_tab_playlists
        LibraryTab.GENRES -> Res.string.library_tab_genres
        LibraryTab.BOOKS -> Res.string.library_tab_books
    }
