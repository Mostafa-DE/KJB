package app.lyrify.ui

import android.text.format.DateUtils
import androidx.activity.compose.ReportDrawn
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Artist
import app.lyrify.library.FolderRow
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.Song
import app.lyrify.library.mostPlayed
import app.lyrify.library.notPlayed
import app.lyrify.library.recentlyAdded
import app.lyrify.library.recentlyPlayed
import app.lyrify.library.sortAlbums
import app.lyrify.library.sortArtists
import app.lyrify.library.needsPlays
import app.lyrify.library.sortSongs
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueTarget
import app.lyrify.player.SongsTabSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.LyricsFilter
import app.lyrify.settings.SettingsSection
import app.lyrify.settings.Settings
import app.lyrify.settings.SortAlbums
import app.lyrify.settings.SortArtists
import app.lyrify.settings.SongList
import app.lyrify.settings.SortSongs
import app.lyrify.stats.SongPlays
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.sinceOf
import app.lyrify.stats.recapDue
import app.lyrify.stats.recapMonthOf
import app.lyrify.suggestions.WeeklyMix
import app.lyrify.tags.NameKind
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Received
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext
import java.text.Collator
import java.time.ZoneId
import java.time.YearMonth

// Library's pages: its root with the tabs, the Playlists tab's root, Library > Songs with a lyrics filter, and Settings >
// Folders to skip.

/**
 * Library, the first tab, at its root: the text tabs ("Library tabs" in Settings shows, hides and orders them) over
 * Songs, Playlists, Albums, Artists, Folders and Genres, as pages that follow the finger left and right ([TabsFrame]):
 * each keeps its list and its place while another shows. Library's icon opens it on the tab it opens on
 * ([libraryOpensOn]: the first in the order, or the one chosen by holding it, "Open here first"); tapping it again there
 * goes to the top of its list. While the bar leaves Search or Tools off, their buttons sit in its top bar ([OffBarButtons]).
 */
@Composable
fun LibraryPage() {
    val nav = LocalNavigator.current
    val ui = rememberLibraryUi() ?: return
    val dock = LocalDockBar.current
    val tabs = shownLibraryTabs(ui.settings.library, ui.library)
    val opensOn = libraryOpensOn(tabs, ui.settings.library.opensOn)
    val tab = nav.state.libraryTab?.takeIf { it in tabs } ?: opensOn
    val head = rememberLibraryHead(ui.settings, opensOn)
    val reselect = nav.state.reselectsOf(DockTab.LIBRARY)
    val sheets = rememberSongSheets()
    // The Playlists tab's "⋯" rows (B1).
    val m3u = rememberM3uActions()
    val pager = rememberTabPager(tabs, tabs.indexOf(tab)) { at -> tabs.getOrNull(at)?.let { pickLibraryTabAt(nav, it, opensOn) } }
    // A kept tab that is the one Library opens on (the tour's Songs, "Open here first" on the tab shown) is forgotten,
    // so one tap of the icon there goes to the top.
    LaunchedEffect(tab, opensOn) { pickLibraryTabAt(nav, tab, opensOn) }
    val labels = tabs.map { stringResource(it.label) }
    val hold = rememberOpenHereFirst(tabs, opensOn)
    val topBar: @Composable (Boolean, GlassBackdrop) -> Unit = { under, backdrop ->
        Column {
            MainTopBar(DockTab.LIBRARY, under, backdrop, actions = {
                if (pager.current == LibraryTab.PLAYLISTS) PlaylistsMenu(sheets, m3u)
                OffBarButtons(dock, nav::select)
            })
            TopBand(under, backdrop) { PagerTabs(pager, labels, Modifier.tourTarget(TourStop.TABS), hold) }
        }
    }
    val library = ui.library
    if (library == null) {
        PageFrame(topBar = topBar) { padding -> LibraryUnavailable(ui.state, Modifier.padding(padding)) }
    } else {
        TabsFrame(pager, topBar) { shown ->
            when (shown) {
                LibraryTab.SONGS -> SongsTab(ui, library, head, reselect, topBar)
                else -> PageFrame(topBar = topBar) { padding ->
                    when (shown) {
                        LibraryTab.PLAYLISTS -> PlaylistsTab(ui, library, padding, reselect, sheets, inLibrary = true, head)
                        LibraryTab.ALBUMS -> AlbumsTab(ui, library, head, padding, reselect)
                        LibraryTab.ARTISTS -> ArtistsTab(ui, library, head, padding, reselect)
                        LibraryTab.FOLDERS -> FoldersTab(library, head, padding, reselect)
                        LibraryTab.GENRES -> GenresTab(library, head, padding, reselect)
                        LibraryTab.BOOKS -> BooksTab(library, padding, reselect, inLibrary = true, head)
                        LibraryTab.SONGS -> Unit
                    }
                }
            }
        }
    }
    SongSheetsHost(sheets, ui)
}

/**
 * What leads the tab Library opens on ([opensOn]): the month's recap card while it is due ([recap]), and the friends row
 * once there is a friend ([friends]), with Huddle's state and the cards friends sent for the row to draw as they change.
 * Equal while what shows is, so a friend starting a song redraws the row, never the tabs.
 */
@Stable
data class LibraryHead(val opensOn: LibraryTab, val recap: YearMonth?, val friends: Boolean, val huddle: State<HuddleState?>, val inbox: State<List<Received>?>)

/**
 * [LibraryHead], null until Huddle, the cards friends sent and the month's recap are read: the tabs show no row until
 * then, so the friends row, a friend's card and the recap card are in the first frame with the songs and never push
 * them down a moment later (area council u4). Space kept for them instead would leave a gap for a user with no friends.
 * All three are read from the phone, never the network, while the songs are sorted; one still unread after
 * [HEAD_WAIT_MS] (the recap reads the whole play log) is left out until it is read, so it never holds the songs back.
 */
@Composable
private fun rememberLibraryHead(settings: Settings, opensOn: LibraryTab): LibraryHead? {
    val context = LocalContext.current
    val huddle = rememberHuddle()
    val state = huddle.state.collectAsStateWithLifecycle(initialValue = null)
    val inbox = huddle.inbox.collectAsStateWithLifecycle(initialValue = null)
    // The day, so an app kept running across the 1st (the player keeps it alive) turns to the new month's card.
    val today = rememberToday()
    val zone = ZoneId.systemDefault()
    val month = remember(today) { recapMonthOf(System.currentTimeMillis(), zone) }
    val seen = settings.nav.recapSeen
    // Opened or closed already this month: no need to read the plays.
    val open = seen?.let { it >= month } != true
    // Read again when a song is left out of Insights or let back in: a month whose plays all left has no recap.
    // Read off the main thread; never null again once read or skipped, so a card coming due while the app runs leaves
    // the tabs showing while it is read.
    val months by produceState<List<YearMonth>?>(null, month, settings.library.leftOutOfInsights, open) {
        value = if (open) withContext(Dispatchers.Default) { StatsGraph.stats(context).recaps(System.currentTimeMillis(), zone) } else value.orEmpty()
    }
    // What the month's first read found, kept in settings: a later cold start that month waits for no read of the play
    // log (council round 2). The read still runs, and what it finds is shown and kept.
    val kept = settings.nav.recapDue.takeIf { settings.nav.recapRead == month }
    LaunchedEffect(month, open, seen) {
        if (open) {
            snapshotFlow { months }.filterNotNull().collect { read ->
                val due = recapDue(month, read, seen)
                Lyrify.settings(context).update { if (it.nav.recapRead == month && it.nav.recapDue == due) it else it.copy(nav = it.nav.copy(recapRead = month, recapDue = due)) }
            }
        }
    }
    val waited by produceState(false) {
        delay(HEAD_WAIT_MS)
        value = true
    }
    return remember(opensOn, month, seen, open, kept) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (!waited && (state.value == null || inbox.value == null || (open && months == null && kept == null))) return@derivedStateOf null
            val recap = if (open) month.takeIf { (months?.let { read -> recapDue(month, read, seen) } ?: kept) == true } else null
            LibraryHead(opensOn, recap, state.value?.friends.orEmpty().isNotEmpty(), state, inbox)
        }
    }.value
}

/** Library's tabs as it shows them: those shown in [settings]' order that [library] has (Books only with a book); Songs at least. */
fun shownLibraryTabs(settings: LibrarySettings, library: Library?): List<LibraryTab> =
    settings.tabs.filter { it.shown && libraryTabShows(it.tab, library) }.map { it.tab }.ifEmpty { listOf(LibraryTab.SONGS) }

/**
 * The tab Library opens on (user feedback 2026-11-17, item 1): the one the user [chosen] by holding it ("Open here
 * first") while it is among the [shown] tabs, else the first of them in their order. [shown] is never empty.
 */
fun libraryOpensOn(shown: List<LibraryTab>, chosen: LibraryTab?): LibraryTab = chosen?.takeIf { it in shown } ?: shown.first()

/**
 * What the navigator keeps for [tab] chosen in Library's tabs: nothing (null) for the tab Library opens on, so the
 * Library icon there goes straight to the top of its list, as it went on Songs before.
 */
fun libraryTabPicked(tab: LibraryTab, opensOn: LibraryTab): LibraryTab? = tab.takeUnless { it == opensOn }

/** Tells [nav] the tab Library's pages are on now ([libraryTabPicked]), only when that changes what it keeps. */
internal fun pickLibraryTabAt(nav: Navigator, tab: LibraryTab, opensOn: LibraryTab) {
    val kept = libraryTabPicked(tab, opensOn)
    if (kept != nav.state.libraryTab) nav.pickLibraryTab(kept)
}

/**
 * Playlists, the second tab, at its root: the same list as Library's Playlists tab ([PlaylistsTab]) and the same "⋯",
 * under its own top bar. Tapping Playlists again goes to the top of the list.
 */
@Composable
fun PlaylistsPage() {
    val nav = LocalNavigator.current
    val ui = rememberLibraryUi() ?: return
    val sheets = rememberSongSheets()
    val m3u = rememberM3uActions()
    val library = ui.library
    PageFrame(
        topBar = { under, backdrop ->
            MainTopBar(DockTab.PLAYLISTS, under, backdrop, actions = { PlaylistsMenu(sheets, m3u) })
        },
    ) { padding ->
        FadeThrough(library, Modifier.fillMaxSize(), kind = { it == null }) { shown ->
            if (shown == null) LibraryUnavailable(ui.state, Modifier.padding(padding)) else PlaylistsTab(ui, shown, padding, nav.state.reselectsOf(DockTab.PLAYLISTS), sheets, inLibrary = false, head = null)
        }
    }
    SongSheetsHost(sheets, ui)
}

/**
 * Holding one of Library's tabs: "Open here first", on (checked) for the tab Library opens on; picked, Library opens
 * there whatever the order (Settings > Library tabs goes back to the first in the order), and a message says so.
 */
@Composable
private fun rememberOpenHereFirst(tabs: List<LibraryTab>, opensOn: LibraryTab): TabHold {
    val change = rememberSettingsChange()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.lib_tab_hold)
    val picked by rememberUpdatedState(tabs to opensOn)
    return remember(label) {
        TabHold(label) { index, close ->
            val (shown, first) = picked
            val chosen = shown.getOrNull(index)
            MenuRow(stringResource(R.string.lib_open_first), R.drawable.ic_flag, selected = chosen == first, onClick = {
                close()
                if (chosen != null) {
                    change { it.copy(library = it.library.copy(opensOn = chosen)) }
                    scope.launch { toasts.say(resources, R.string.lib_opens_on, resources.getString(chosen.label)) }
                }
            })
        }
    }
}

/** The Playlists list's "⋯": New playlist, then Export all and Import (B1). */
@Composable
private fun PlaylistsMenu(sheets: SongSheets, m3u: M3uActions) {
    var menu by remember { mutableStateOf(false) }
    Box {
        ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.menu_more), { menu = true })
        LyrifyMenu(expanded = menu, onDismiss = { menu = false }) {
            MenuRow(stringResource(R.string.lib_new_playlist), R.drawable.ic_playlist_add, onClick = {
                menu = false
                sheets.show(OpenSheet.NewPlaylist(emptyList()))
            })
            PlaylistsM3uRows(m3u, close = { menu = false })
        }
    }
}

/** While the songs are read, nothing; when they cannot be, why, and the way to Settings. */
@Composable
private fun LibraryUnavailable(state: LibraryState, modifier: Modifier) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    LifecycleResumeEffect(state) {
        // All files access may have been turned on meanwhile.
        if (state == LibraryState.Unreadable) LibraryGraph.repository(context).refresh()
        onPauseOrDispose {}
    }
    if (state != LibraryState.Unreadable) return
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        EmptyState(
            EmptyArt.Icon(R.drawable.ic_folder_off),
            stringResource(R.string.lib_unreadable_title),
            text = stringResource(R.string.lib_unreadable),
            action = stringResource(R.string.settings_title),
            // All files access is under Lyrics, which starts closed.
            onAction = { nav.open(Page.Settings(SettingsSection.LYRICS)) },
        )
    }
}

/**
 * Scrolls [state] to the top whenever Library is tapped again at its root ([reselect] grows), on the tab shown only
 * ([LocalTabCurrent]: the others are kept, not shown); coming back keeps the place.
 */
@Composable
internal fun ReselectToTop(reselect: Int, top: suspend () -> Unit) {
    var handled by rememberSaveable { mutableIntStateOf(reselect) }
    val shown by rememberUpdatedState(LocalTabCurrent.current)
    LaunchedEffect(reselect) {
        if (reselect != handled) {
            handled = reselect
            if (shown) top()
        }
    }
}

/** Songs: every song in the chosen order and "Show" filter, with headings; the sort and filter sheet from the chip. */
@Composable
private fun SongsTab(ui: LibraryUi, library: Library, head: LibraryHead?, reselect: Int, topBar: @Composable (Boolean, GlassBackdrop) -> Unit) {
    val settings = ui.settings.library
    val change = rememberSettingsChange()
    val plays = rememberPlays(settings.songSort.needsPlays)
    // Today and This week turn with the day in an app kept running, as Insights' days do.
    val today = rememberToday()
    val now = remember(library, today) { System.currentTimeMillis() }
    // A sort by plays waits for them: never shown first in the order of a list without any. Its headings and the index
    // strip's stops are worked out with it, off the main thread too (PW1). Only while Library shows: kept behind another
    // dock destination or a page, or under a full-screen view (the player, Companion Now), a ledger write (one per song a
    // sweep looks up) sorts nothing, and the list it had stays until one catch-up sort as it shows again, none when
    // nothing changed meanwhile (the same inputs, told apart by identity: comparing a ledger by its entries would cost
    // the main thread on every write while Library shows). Its focus, Back and TalkBack follow the page layer as before.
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
                val sections = sectionsOf(songs, settings, now, ZoneId.systemDefault(), known)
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
    val reduced = LocalReducedMotion.current
    SongListFrame(ui, songs, source, topBar, state, loaded = listed != null, index = listed?.third) { list ->
        // Nothing until what leads the list is known too, so it never moves in above the songs (area council u4).
        if (head == null) return@SongListFrame
        recapCard(LibraryTab.SONGS, head)
        // Huddle's friends and the newest card a friend sent, on the tab Library opens on (plan part 3).
        huddleFriends(LibraryTab.SONGS, head)
        item(key = "built for you", contentType = "built for you") { Box(rowMotion(reduced)) { BuiltForYouShelf(ui) } }
        item(key = "header", contentType = "header") {
            Box(rowMotion(reduced)) { ListHeader(songs.size, R.plurals.lib_noun_songs, list::shuffle, { list.play() }, sort = songsOrder(settings), onSort = { sorting = true }) }
        }
        if (listed != null && songs.isEmpty()) {
            item(key = "empty", contentType = "empty") {
                if (library.songs.isEmpty()) {
                    EmptyState(EmptyArt.Glyph, stringResource(R.string.songs_empty_title), rowMotion(reduced), text = stringResource(R.string.lib_no_songs))
                } else {
                    EmptyState(
                        EmptyArt.Icon(R.drawable.ic_search_off),
                        stringResource(R.string.songs_no_match),
                        rowMotion(reduced),
                        action = stringResource(R.string.lib_show_all),
                        onAction = { change { it.copy(library = it.library.copy(songFilter = LyricsFilter.ALL)) } },
                    )
                }
            }
        }
        sections.forEachIndexed { at, (section, start, slice) ->
            if (section != ListSection.None) stickyHeader(key = "section $start", contentType = "section") { SectionChip(sectionWords(section)) }
            songRows(list, slice, offset = start, keys = keys[at], tour = true)
        }
    }
    if (sorting) {
        // Counted off the main thread on each ledger write while the sheet is open, each told apart by which ledger it is.
        val counts by produceState<Map<LyricsFilter, Int>?>(null, library) {
            snapshotFlow { Kept(ui.ledger) }.collectLatest { kept -> value = withContext(Dispatchers.Default) { filterCounts(library.songs) { kept.value.entries[it.path]?.status } } }
        }
        SortSheet(
            title = stringResource(R.string.lib_sort_filter),
            options = SortSongs.entries.map { it to stringResource(it.words) },
            selected = settings.songSort,
            onSelect = { sort -> if (sort != settings.songSort) change { it.copy(library = it.library.copy(songSort = sort, songReversed = false)) } },
            onDismiss = { sorting = false },
        ) {
            SortWayChips(settings.songSort.ways, settings.songReversed) { reversed -> change { it.copy(library = it.library.copy(songReversed = reversed)) } }
            SectionTitle(stringResource(R.string.lib_show), Modifier.padding(top = 16.dp, bottom = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LyricsFilter.entries.forEach { filter ->
                    LyrifyChip(
                        selected = settings.songFilter == filter,
                        onClick = { change { it.copy(library = it.library.copy(songFilter = filter)) } },
                        role = Role.RadioButton,
                        count = counts?.get(filter),
                    ) {
                        Text(stringResource(filter.words), maxLines = 1)
                    }
                }
            }
        }
    }
}

/** The Songs tab's rows by heading: each heading, where its songs start in [songs], and its songs. */
private fun sectionsOf(songs: List<Song>, settings: LibrarySettings, now: Long, zone: ZoneId, plays: Map<String, SongPlays>): List<Triple<ListSection, Int, List<Song>>> {
    val out = ArrayList<Triple<ListSection, Int, List<Song>>>()
    var start = 0
    while (start < songs.size) {
        val section = listSection(songs[start], settings.songSort, settings, now, zone, plays)
        var end = start + 1
        while (end < songs.size && listSection(songs[end], settings.songSort, settings, now, zone, plays) == section) end++
        out += Triple(section, start, songs.subList(start, end))
        start = end
    }
    return out
}

/** A heading's words. */
@Composable
private fun sectionWords(section: ListSection): String = when (section) {
    is ListSection.Letter -> section.letter
    is ListSection.Name -> section.name ?: stringResource(R.string.lib_no_name)
    is ListSection.Added -> stringResource(section.time.words)
    is ListSection.Year -> section.year?.toString() ?: stringResource(R.string.lib_no_year)
    is ListSection.Played -> stringResource(section.time?.words ?: R.string.lib_not_played)
    ListSection.None -> ""
}

@get:StringRes
private val AddedWhen.words: Int
    get() = when (this) {
        AddedWhen.TODAY -> R.string.header_today
        AddedWhen.THIS_WEEK -> R.string.header_week
        AddedWhen.THIS_MONTH -> R.string.lib_this_month
        AddedWhen.EARLIER -> R.string.header_earlier
    }

/** A heading over the rows as they scroll under it: a small capsule at the start (Library's lists, a friend's plays by day). */
@Composable
internal fun SectionChip(text: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 6.dp)) {
        SectionTitle(
            text,
            Modifier
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                .heightIn(min = 28.dp)
                .wrapContentHeight()
                .padding(horizontal = 12.dp),
        )
    }
}

/** The Songs tab's chip: "Title", "Year · Oldest first" reversed, or "Title · Synced" while a filter is on. */
@Composable
private fun songsOrder(settings: LibrarySettings): String {
    val sort = sortChip(settings.songSort.words, settings.songSort.ways, settings.songReversed)
    return if (settings.songFilter == LyricsFilter.ALL) sort else stringResource(R.string.lib_after, sort, stringResource(settings.songFilter.short))
}

@get:StringRes
private val LyricsFilter.words: Int
    get() = when (this) {
        LyricsFilter.ALL -> R.string.lib_filter_all
        LyricsFilter.SYNCED -> R.string.lib_mark_synced_short
        LyricsFilter.PLAIN -> R.string.lib_filter_plain
        LyricsFilter.NONE -> R.string.lib_filter_none
    }

@get:StringRes
private val LyricsFilter.short: Int
    get() = when (this) {
        LyricsFilter.PLAIN -> R.string.lib_filter_plain_short
        else -> words
    }

/** Albums: a two-column grid of covers, "Unknown album" last; Play plays them all, album by album. */
@Composable
private fun AlbumsTab(ui: LibraryUi, library: Library, head: LibraryHead?, padding: PaddingValues, reselect: Int) {
    val nav = LocalNavigator.current
    val playback = rememberPlayback()
    val change = rememberSettingsChange()
    val order = ui.settings.library.albumSort
    val reversed = ui.settings.library.albumReversed
    val plays = rememberPlays(order == SortAlbums.PLAY_COUNT || order == SortAlbums.LAST_PLAYED)
    val sorted = rememberSorted(plays, library, order, reversed) { sortAlbums(library.albums, order, reversed, it) }
    val albums = sorted.orEmpty()
    val songs = remember(albums, library) { albums.flatMap { it.songs } + library.unknownAlbum }
    val source = QueueSource(SourceKind.SONGS, "tab:albums", stringResource(R.string.library_tab_albums))
    val state = rememberLazyGridState()
    var sorting by rememberSaveable { mutableStateOf(false) }
    ReselectToTop(reselect) { state.animateScrollToItem(0) }
    val reduced = LocalReducedMotion.current
    val index = rememberListIndex(albums, order) { album ->
        when (order) {
            SortAlbums.TITLE -> IndexKey.Name(album.title)
            SortAlbums.ARTIST -> album.artist?.let { IndexKey.Name(it) }
            SortAlbums.YEAR -> IndexKey.Year(album.year)
            SortAlbums.RECENTLY_ADDED -> IndexKey.Added(album.songs.mapNotNull { it.addedAt }.maxOrNull())
            SortAlbums.PLAY_COUNT, SortAlbums.LAST_PLAYED, SortAlbums.DURATION -> null
        }
    }
    // "Unknown album" comes after the albums the strip goes by.
    IndexedList(index, state, padding, after = if (library.unknownAlbum.isEmpty()) 0 else 1) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = state,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Nothing until the albums are sorted, so the place kept over a turn of the phone lands where it was, and what
            // leads the list is known, so it never moves in above them.
            if (sorted == null || head == null) return@LazyVerticalGrid
            recapCard(LibraryTab.ALBUMS, head)
            huddleFriends(LibraryTab.ALBUMS, head)
            item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                Box(rowMotion(reduced)) {
                    ListHeader(
                        library.albums.size + if (library.unknownAlbum.isEmpty()) 0 else 1,
                        R.plurals.lib_noun_albums,
                        onShuffle = { playback.shuffle(songs.map { it.ref }, source) },
                        onPlay = { playback.play(songs.map { it.ref }, 0, source) },
                        songs = songs.size,
                        sort = sortChip(order.words, order.ways, reversed),
                        onSort = { sorting = true },
                        gutter = 0.dp,
                    )
                }
            }
            item(key = "same", span = { GridItemSpan(maxLineSpan) }, contentType = "same") { SameNamesLine(NameKind.ALBUM, library, rowMotion(reduced)) }
            items(albums, key = { it.key }, contentType = { "album" }) { album ->
                AlbumCard(album.title, album.artist, album.songs.firstOrNull(), rowMotion(reduced), favourite = FavouriteTarget.album(album.key)) { nav.open(Page.Album(album.key)) }
            }
            if (library.unknownAlbum.isNotEmpty()) {
                item(key = "unknown", contentType = "album") {
                    val count = library.unknownAlbum.size
                    AlbumCard(stringResource(R.string.lib_unknown_album), pluralStringResource(R.plurals.lib_songs, count, count), null, rowMotion(reduced)) { nav.open(Page.UnknownAlbum) }
                }
            }
        }
    }
    if (sorting) {
        SortSheet(
            stringResource(R.string.lib_sort_albums),
            SortAlbums.entries.map { it to stringResource(it.words) },
            order,
            onSelect = { sort -> if (sort != order) change { it.copy(library = it.library.copy(albumSort = sort, albumReversed = false)) } },
            onDismiss = { sorting = false },
        ) {
            SortWayChips(order.ways, reversed) { way -> change { it.copy(library = it.library.copy(albumReversed = way)) } }
        }
    }
}

@get:StringRes
private val SortAlbums.words: Int
    get() = when (this) {
        SortAlbums.TITLE -> R.string.lib_sort_title
        SortAlbums.ARTIST -> R.string.lib_sort_artist
        SortAlbums.YEAR -> R.string.lib_sort_year
        SortAlbums.RECENTLY_ADDED -> R.string.lib_sort_date_added
        SortAlbums.PLAY_COUNT -> R.string.lib_sort_play_count
        SortAlbums.LAST_PLAYED -> R.string.lib_sort_last_played
        SortAlbums.DURATION -> R.string.lib_sort_length
    }

private val SortAlbums.ways: SortWays
    get() = when (this) {
        SortAlbums.TITLE, SortAlbums.ARTIST -> SortWays.NAMES
        SortAlbums.YEAR, SortAlbums.RECENTLY_ADDED, SortAlbums.LAST_PLAYED -> SortWays.TIMES
        SortAlbums.PLAY_COUNT -> SortWays.COUNTS
        SortAlbums.DURATION -> SortWays.LENGTHS
    }

@get:StringRes
private val SortArtists.words: Int
    get() = when (this) {
        SortArtists.NAME -> R.string.lib_sort_name
        SortArtists.MOST_SONGS -> R.string.lib_sort_most_songs
        SortArtists.RECENTLY_ADDED -> R.string.lib_sort_date_added
        SortArtists.PLAY_COUNT -> R.string.lib_sort_play_count
        SortArtists.LAST_PLAYED -> R.string.lib_sort_last_played
    }

private val SortArtists.ways: SortWays
    get() = when (this) {
        SortArtists.NAME -> SortWays.NAMES
        SortArtists.MOST_SONGS, SortArtists.PLAY_COUNT -> SortWays.COUNTS
        SortArtists.RECENTLY_ADDED, SortArtists.LAST_PLAYED -> SortWays.TIMES
    }

/** Artists: each with a round image, how many albums and songs; by name or the most songs first. */
@Composable
private fun ArtistsTab(ui: LibraryUi, library: Library, head: LibraryHead?, padding: PaddingValues, reselect: Int) {
    val nav = LocalNavigator.current
    val playback = rememberPlayback()
    val change = rememberSettingsChange()
    val order = ui.settings.library.artistSort
    val reversed = ui.settings.library.artistReversed
    val plays = rememberPlays(order == SortArtists.PLAY_COUNT || order == SortArtists.LAST_PLAYED)
    val sorted = rememberSorted(plays, library, order, reversed) { sortArtists(library.artists, order, reversed, it) }
    val artists = sorted.orEmpty()
    val songs = remember(artists) { artists.flatMap { it.songs }.distinctBy { it.path } }
    val source = QueueSource(SourceKind.SONGS, "tab:artists", stringResource(R.string.library_tab_artists))
    val state = rememberLazyListState()
    var sorting by rememberSaveable { mutableStateOf(false) }
    ReselectToTop(reselect) { state.animateScrollToItem(0) }
    val reduced = LocalReducedMotion.current
    val index = rememberListIndex(artists, order) { artist ->
        when (order) {
            SortArtists.NAME -> IndexKey.Name(artist.name)
            SortArtists.RECENTLY_ADDED -> IndexKey.Added(artist.songs.mapNotNull { it.addedAt }.maxOrNull())
            SortArtists.MOST_SONGS, SortArtists.PLAY_COUNT, SortArtists.LAST_PLAYED -> null
        }
    }
    IndexedList(index, state, padding) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp)) {
            // Nothing until the artists are sorted, so the place kept over a turn of the phone lands where it was, and what
            // leads the list is known, so it never moves in above them.
            if (sorted == null || head == null) return@LazyColumn
            recapCard(LibraryTab.ARTISTS, head)
            huddleFriends(LibraryTab.ARTISTS, head)
            item(key = "header", contentType = "header") {
                Box(rowMotion(reduced)) {
                    ListHeader(
                        library.artists.size,
                        R.plurals.lib_noun_artists,
                        onShuffle = { playback.shuffle(songs.map { it.ref }, source) },
                        onPlay = { playback.play(songs.map { it.ref }, 0, source) },
                        songs = songs.size,
                        sort = sortChip(order.words, order.ways, reversed),
                        onSort = { sorting = true },
                    )
                }
            }
            item(key = "same", contentType = "same") { SameNamesLine(NameKind.ARTIST, library, rowMotion(reduced).padding(horizontal = ScreenPadding)) }
            // Prefixed: an artist named "header" or "same" would take a fixed row's key, and two rows with one key crash the list.
            items(artists, key = { "artist ${it.name}" }, contentType = { "row" }) { artist ->
                NavRow(artist.name, artistLine(artist), rowMotion(reduced), favourite = FavouriteTarget.artist(artist.name), lead = { ArtistAvatar(artist) }) { nav.open(Page.Artist(artist.name)) }
            }
        }
    }
    if (sorting) {
        SortSheet(
            stringResource(R.string.lib_sort_artists),
            SortArtists.entries.map { it to stringResource(it.words) },
            order,
            onSelect = { sort -> if (sort != order) change { it.copy(library = it.library.copy(artistSort = sort, artistReversed = false)) } },
            onDismiss = { sorting = false },
        ) {
            SortWayChips(order.ways, reversed) { way -> change { it.copy(library = it.library.copy(artistReversed = way)) } }
        }
    }
}

/** "2 albums · 14 songs". */
@Composable
internal fun artistLine(artist: Artist): String = stringResource(
    R.string.lib_after,
    pluralStringResource(R.plurals.lib_albums, artist.albums.size, artist.albums.size),
    pluralStringResource(R.plurals.lib_songs, artist.songs.size, artist.songs.size),
)

/** Folders: the top folders that hold music, a chain of folders with one subfolder each as one row. */
@Composable
private fun FoldersTab(library: Library, head: LibraryHead?, padding: PaddingValues, reselect: Int) {
    val playback = rememberPlayback()
    val rows = remember(library) { library.root.rows }
    val songs = library.root.allSongs
    val source = QueueSource(SourceKind.FOLDER, "", stringResource(R.string.library_tab_folders))
    val state = rememberLazyListState()
    ReselectToTop(reselect) { state.animateScrollToItem(0) }
    val reduced = LocalReducedMotion.current
    IndexedList(rememberListIndex(rows) { IndexKey.Name(it.names.first()) }, state, padding) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp)) {
            // Nothing until what leads the list is known, so it never moves in above the folders.
            if (head == null) return@LazyColumn
            recapCard(LibraryTab.FOLDERS, head)
            huddleFriends(LibraryTab.FOLDERS, head)
            item(key = "header", contentType = "header") {
                Box(rowMotion(reduced)) { ListHeader(rows.size, R.plurals.lib_noun_folders, { playback.shuffle(songs.map { it.ref }, source) }, { playback.play(songs.map { it.ref }, 0, source) }, songs = songs.size) }
            }
            folderRows(rows, reduced)
        }
    }
}

/**
 * A folder list's rows: "Music › Rips" for a collapsed chain, with how many songs it holds below it, and its "⋯" with
 * Hide folder ([FolderMenu]).
 */
internal fun LazyListScope.folderRows(rows: List<FolderRow>, reduced: Boolean) {
    items(rows, key = { "folder ${it.folder.path}" }, contentType = { "row" }) { row ->
        val nav = LocalNavigator.current
        val count = row.folder.allSongs.size
        NavRow(
            row.names.joinToString(" › "),
            pluralStringResource(R.plurals.lib_songs, count, count),
            rowMotion(reduced),
            lead = { Tile(R.drawable.ic_folder_fill) },
            trailing = { FolderMenu(row.folder) },
        ) { nav.open(Page.Folder(row.folder.path)) }
    }
}

/**
 * Playlists, in Library's Playlists tab and on the Playlists tab's root: the pinned Queues row ("4 queues"), Built for
 * you (Favourites, the Weekly mix while it is on, On Repeat, Most played, Recently played, Recently added, Not played),
 * then the user's playlists by name and New playlist.
 */
@Composable
private fun PlaylistsTab(ui: LibraryUi, library: Library, padding: PaddingValues, reselect: Int, sheets: SongSheets, inLibrary: Boolean, head: LibraryHead?) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val playback = rememberPlayback()
    val brand = LocalBrandColors.current
    // Favourites, every song in a playlist and each playlist by name with its count, found off the main thread once per
    // change: several long playlists are thousands of lookups (area council u4). The list shows once they are found, so
    // no count reads 0 first.
    val listed by produceState<Triple<List<Song>, List<Song>, List<Pair<Playlist, Int>>>?>(null, library, ui.playlists) {
        value = withContext(Dispatchers.Default) {
            val favourites = library.listed(ui.playlists.favouriteSongs)
            val playlists = ui.playlists.playlists.sortedWith(compareBy(Collator.getInstance()) { it.name }).map { it to library.listed(it.songs) }
            Triple(favourites, (favourites + playlists.flatMap { it.second }).distinctBy { it.path }, playlists.map { (playlist, songs) -> playlist to songs.size })
        }
    }
    val playlists = listed?.third.orEmpty()
    // Counted again on each play logged and as the day turns, each over the period its list was left on.
    val written by remember(context) { StatsGraph.counter(context).written }.collectAsState()
    val today = rememberToday()
    // Null until read, so no row reads 0 first.
    val most by produceState<Int?>(null, library, written, ui.settings.library, today) {
        value = mostPlayed(Lyrify.plays(context), library, sinceOf(ui.settings.library.periodOf(SongList.MOST_PLAYED), System.currentTimeMillis(), ZoneId.systemDefault())).size
    }
    val played by produceState<Int?>(null, library, written, ui.settings.library, today) {
        value = recentlyPlayed(Lyrify.plays(context), library, sinceOf(ui.settings.library.periodOf(SongList.RECENTLY_PLAYED), System.currentTimeMillis(), ZoneId.systemDefault())).size
    }
    // Off the main thread: over all time each may be the whole library.
    val added by produceState<Int?>(null, library, ui.settings.library, today) {
        value = withContext(Dispatchers.Default) { recentlyAdded(library, sinceOf(ui.settings.library.periodOf(SongList.RECENTLY_ADDED), System.currentTimeMillis(), ZoneId.systemDefault())).size }
    }
    val unplayed by produceState<Int?>(null, library, written, ui.settings.library, today) {
        value = withContext(Dispatchers.Default) { notPlayed(Lyrify.plays(context), library, sinceOf(ui.settings.library.periodOf(SongList.NOT_PLAYED), System.currentTimeMillis(), ZoneId.systemDefault())).size }
    }
    val weekly = rememberWeekly(library, ui.settings.suggestions)
    val repeat = rememberOnRepeat(library)
    val queues by remember(context) { Lyrify.playback(context).queues }.collectAsStateWithLifecycle()
    val source = QueueSource(SourceKind.SONGS, "tab:playlists", stringResource(R.string.library_tab_playlists))
    val state = rememberLazyListState()
    ReselectToTop(reselect) { state.animateScrollToItem(0) }
    val reduced = LocalReducedMotion.current
    // New playlist comes after the playlists the strip goes by.
    IndexedList(rememberListIndex(playlists) { IndexKey.Name(it.first.name) }, state, padding, after = 1) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp)) {
            val (favourites, songs) = listed ?: return@LazyColumn
            if (inLibrary) {
                // Nothing until what leads the list is known, so it never moves in above the playlists.
                if (head == null) return@LazyColumn
                recapCard(LibraryTab.PLAYLISTS, head)
                huddleFriends(LibraryTab.PLAYLISTS, head)
            }
            item(key = "header", contentType = "header") {
                // The lists Built for you shows: the built-in ones, On Repeat, and the Weekly mix while it is on.
                Box(rowMotion(reduced)) { ListHeader(playlists.size + BuiltInList.entries.size + if (ui.settings.suggestions.weeklyMix) 2 else 1, R.plurals.lib_noun_playlists, { playback.shuffle(songs.map { it.ref }, source) }, { playback.play(songs.map { it.ref }, 0, source) }, songs = songs.size) }
            }
            item(key = "queues", contentType = "row") {
                NavRow(stringResource(R.string.lib_queues), queuesCount(queues)?.let { pluralStringResource(R.plurals.lib_queues_count, it, it) }, rowMotion(reduced), lead = { Tile(R.drawable.ic_queues, brand.highlightContainer, brand.onHighlightContainer) }) {
                    nav.open(Page.Queues)
                }
            }
            item(key = "built heading", contentType = "heading") { Box(rowMotion(reduced)) { ListHeading(stringResource(R.string.lib_built_for_you)) } }
            item(key = "favourites", contentType = "built in") { Box(rowMotion(reduced)) { BuiltInRow(BuiltInList.FAVOURITES, favourites.size) } }
            if (ui.settings.suggestions.weeklyMix) {
                item(key = "weekly", contentType = "built in") {
                    NavRow(
                        stringResource(R.string.suggest_weekly),
                        when (weekly) {
                            is WeeklyMix.Made -> listOf(
                                pluralStringResource(R.plurals.lib_songs, weekly.picks.size, weekly.picks.size),
                                DateUtils.formatDateTime(context, weekly.made.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY),
                            ).joinToString(" · ")
                            is WeeklyMix.Waiting -> stringResource(R.string.suggest_weekly_first, weekdayText(weekly.next))
                            null -> null
                        },
                        rowMotion(reduced),
                        lead = { Tile(R.drawable.ic_calendar_month, brand.suggestionContainer, brand.suggestion) },
                    ) { nav.open(Page.WeeklyMix) }
                }
            }
            item(key = "on repeat", contentType = "built in") {
                NavRow(
                    stringResource(R.string.suggest_on_repeat),
                    when {
                        repeat == null -> null
                        repeat.ready -> listOf(pluralStringResource(R.plurals.lib_songs, repeat.songs.size, repeat.songs.size), stringResource(R.string.suggest_last_30_days)).joinToString(" · ")
                        repeat.played -> pluralStringResource(R.plurals.suggest_so_far, repeat.songs.size, repeat.songs.size)
                        else -> stringResource(R.string.suggest_on_repeat_none_title)
                    },
                    rowMotion(reduced),
                    lead = { Tile(R.drawable.ic_repeat, brand.suggestionContainer, brand.suggestion) },
                ) { nav.open(Page.OnRepeat) }
            }
            item(key = "most", contentType = "built in") { Box(rowMotion(reduced)) { BuiltInRow(BuiltInList.MOST_PLAYED, most) } }
            item(key = "played", contentType = "built in") { Box(rowMotion(reduced)) { BuiltInRow(BuiltInList.RECENTLY_PLAYED, played) } }
            item(key = "added", contentType = "built in") { Box(rowMotion(reduced)) { BuiltInRow(BuiltInList.RECENTLY_ADDED, added) } }
            item(key = "unplayed", contentType = "built in") { Box(rowMotion(reduced)) { BuiltInRow(BuiltInList.NOT_PLAYED, unplayed) } }
            item(key = "yours heading", contentType = "heading") { Box(rowMotion(reduced)) { ListHeading(stringResource(R.string.lib_your_playlists)) } }
            items(playlists, key = { "playlist ${it.first.id}" }, contentType = { "row" }) { (playlist, count) ->
                NavRow(playlist.name, pluralStringResource(R.plurals.lib_songs, count, count), rowMotion(reduced), favourite = FavouriteTarget.playlist(playlist.id), lead = { PlaylistTile(playlist) }) {
                    nav.open(Page.Playlist(playlist.id))
                }
            }
            item(key = "new", contentType = "new") { Box(rowMotion(reduced)) { NewRow(stringResource(R.string.lib_new_playlist)) { sheets.show(OpenSheet.NewPlaylist(emptyList())) } } }
        }
    }
}

/** The Queues row's count: every queue, the one playing too; null when there is none, so the row never reads 0. */
internal fun queuesCount(queues: List<QueueTarget>): Int? = queues.size.takeIf { it > 0 }

/** A Built for you row: its tile, its name and how many songs it holds. */
@Composable
private fun BuiltInRow(list: BuiltInList, count: Int?) {
    val nav = LocalNavigator.current
    NavRow(stringResource(list.words), count?.let { pluralStringResource(R.plurals.lib_songs, it, it) }, lead = { BuiltInTile(list) }) { nav.open(Page.BuiltIn(list)) }
}

/** A Built for you list's tile: the heart on the brand's container for Favourites, an icon for the others; [corner] as [Tile]'s. */
@Composable
internal fun BuiltInTile(list: BuiltInList, size: Dp = 48.dp, corner: Dp = if (size > 64.dp) 28.dp else 14.dp) {
    val brand = LocalBrandColors.current
    when (list) {
        BuiltInList.FAVOURITES -> Tile(R.drawable.ic_favorite_fill, brand.highlightContainer, brand.highlight, size, corner)
        BuiltInList.MOST_PLAYED -> Tile(R.drawable.ic_bar_chart, size = size, corner = corner)
        BuiltInList.RECENTLY_PLAYED -> Tile(R.drawable.ic_history, size = size, corner = corner)
        BuiltInList.RECENTLY_ADDED -> Tile(R.drawable.ic_schedule, size = size, corner = corner)
        BuiltInList.NOT_PLAYED -> Tile(R.drawable.ic_timer_off, size = size, corner = corner)
    }
}

@get:StringRes
internal val BuiltInList.words: Int
    get() = when (this) {
        BuiltInList.FAVOURITES -> R.string.lib_favourites
        BuiltInList.MOST_PLAYED -> R.string.lib_most_played
        BuiltInList.RECENTLY_PLAYED -> R.string.lib_recently_played
        BuiltInList.RECENTLY_ADDED -> R.string.lib_recently_added
        BuiltInList.NOT_PLAYED -> R.string.lib_not_played
    }

/** Where a Built for you list's order is remembered. */
internal val BuiltInList.songList: SongList
    get() = when (this) {
        BuiltInList.FAVOURITES -> SongList.FAVOURITES
        BuiltInList.MOST_PLAYED -> SongList.MOST_PLAYED
        BuiltInList.RECENTLY_PLAYED -> SongList.RECENTLY_PLAYED
        BuiltInList.RECENTLY_ADDED -> SongList.RECENTLY_ADDED
        BuiltInList.NOT_PLAYED -> SongList.NOT_PLAYED
    }

/** Genres (off by default): each with how many songs it has. */
@Composable
private fun GenresTab(library: Library, head: LibraryHead?, padding: PaddingValues, reselect: Int) {
    val nav = LocalNavigator.current
    val playback = rememberPlayback()
    val songs = remember(library) { library.genres.flatMap { it.songs } }
    val source = QueueSource(SourceKind.SONGS, "tab:genres", stringResource(R.string.library_tab_genres))
    val state = rememberLazyListState()
    ReselectToTop(reselect) { state.animateScrollToItem(0) }
    val reduced = LocalReducedMotion.current
    IndexedList(rememberListIndex(library.genres) { IndexKey.Name(it.name) }, state, padding) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp)) {
            // Nothing until what leads the list is known, so it never moves in above the genres.
            if (head == null) return@LazyColumn
            recapCard(LibraryTab.GENRES, head)
            huddleFriends(LibraryTab.GENRES, head)
            item(key = "header", contentType = "header") {
                Box(rowMotion(reduced)) { ListHeader(library.genres.size, R.plurals.lib_noun_genres, { playback.shuffle(songs.map { it.ref }, source) }, { playback.play(songs.map { it.ref }, 0, source) }, songs = songs.size) }
            }
            items(library.genres, key = { "genre ${it.name}" }, contentType = { "row" }) { genre ->
                NavRow(genre.name, pluralStringResource(R.plurals.lib_songs, genre.songs.size, genre.songs.size), rowMotion(reduced), lead = { Tile(R.drawable.ic_category) }) { nav.open(Page.Genre(genre.name)) }
            }
        }
    }
}

/** Library > Songs with a lyrics filter, from the AI's results and Check these: the library's songs with that status, by title. */
@Composable
fun SongsPage(page: Page.Songs) {
    val nav = LocalNavigator.current
    val ui = rememberLibraryUi() ?: return
    val library = ui.library
    val title = stringResource(page.status?.style?.label ?: page.group?.label ?: R.string.songs_title)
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
        item(key = "header", contentType = "header") { Box(rowMotion(reduced)) { ListHeader(songs.size, R.plurals.lib_noun_songs, list::shuffle, { list.play() }, onAddAll = list::addAll) } }
        if (matching != null && songs.isEmpty()) item(key = "empty", contentType = "empty") { EmptyState(EmptyArt.Icon(R.drawable.ic_search_off), stringResource(R.string.songs_no_match), rowMotion(reduced)) }
        songRows(list)
    }
}

/** A top bar with Back and [title]. */
@Composable
internal fun BackTopBar(title: String, under: Boolean, backdrop: GlassBackdrop, actions: @Composable RowScope.() -> Unit = {}, onBack: () -> Unit) {
    LyrifyTopBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        under = under,
        backdrop = backdrop,
        navigation = { ChromeIconButton(R.drawable.ic_arrow_back, stringResource(R.string.check_back), onBack) },
        actions = actions,
    )
}

/** 2.0's song list over the ledger, with its status bar and chips, for Library and Search until L1 and L2. */
@Composable
internal fun LedgerSongs(query: SongQuery, onQuery: (SongQuery) -> Unit, reselect: Int, modifier: Modifier) {
    val nav = LocalNavigator.current
    val lyrics = LocalLyrics.current
    Box(modifier.fillMaxSize().imePadding()) {
        SongsScreen(
            ledger = lyrics.ledger,
            query = query,
            onQuery = onQuery,
            timing = lyrics.timing,
            removal = lyrics.removal,
            retrying = lyrics.retrying,
            connected = lyrics.connected,
            reselect = reselect,
            onRetryFailed = lyrics.onRetryFailed,
            onPickLyrics = { nav.open(Page.Check(it)) },
            banner = { LyricsBanners(lyrics, Modifier.padding(start = ScreenPadding, end = ScreenPadding, bottom = 8.dp), listener = false) },
        )
    }
}

// The lists, as pure functions

/** Favourites' card in Built for you, at the top of Songs: how many favourite songs ("120 songs", or "None yet"), and the page it opens. */
data class FavouritesRow(val line: ToolLine, val page: Page)

fun favouritesRow(songs: Int): FavouritesRow = FavouritesRow(
    if (songs > 0) ToolLine.Count(R.plurals.lib_songs, songs) else ToolLine.Text(R.string.lib_none_yet),
    Page.BuiltIn(BuiltInList.FAVOURITES),
)

/** Whether a song has lyrics, as its row and the Songs filter see it: synced, plain, or none. */
enum class LyricsMark { SYNCED, PLAIN, NONE }

/** The mark for a song whose ledger status is [status] (null: KJB has not looked it up). */
fun lyricsMark(status: LyricsStatus?): LyricsMark = when (status) {
    LyricsStatus.SYNCED, LyricsStatus.EXISTING, LyricsStatus.AI_ALIGNED, LyricsStatus.AI_TRANSCRIBED -> LyricsMark.SYNCED
    LyricsStatus.PLAIN_ONLY, LyricsStatus.EXISTING_PLAIN -> LyricsMark.PLAIN
    else -> LyricsMark.NONE
}

/**
 * What a song's row marks besides its title: the lyrics icon after the artist ([lyrics]: synced or plain, none without
 * lyrics), and the green dot before it for the song [playing] now, which only one row of a list can have.
 */
@Immutable
data class RowMarks(val lyrics: LyricsMark, val playing: Boolean)

/** The marks of the row of the song at [path], whose ledger status is [status], while the song at [playingPath] plays. */
fun rowMarks(status: LyricsStatus?, path: String, playingPath: String?): RowMarks = RowMarks(lyricsMark(status), playing = path == playingPath)

/** Whether a song with [mark] shows under the Songs tab's "Show" filter. */
fun LyricsFilter.shows(mark: LyricsMark): Boolean = when (this) {
    LyricsFilter.ALL -> true
    LyricsFilter.SYNCED -> mark == LyricsMark.SYNCED
    LyricsFilter.PLAIN -> mark == LyricsMark.PLAIN
    LyricsFilter.NONE -> mark == LyricsMark.NONE
}

/**
 * The Songs tab: [songs] that pass the filter, in the sort, either way round ([LibrarySettings.songFilter],
 * [LibrarySettings.songSort], [LibrarySettings.songReversed]); [plays] by path for the plays' keys. [sorted]: [songs] in
 * that sort already, kept from before, so a ledger write only filters them and sorts nothing (area council u4).
 */
fun songsTab(
    songs: List<Song>,
    statuses: (Song) -> LyricsStatus?,
    settings: LibrarySettings,
    plays: Map<String, SongPlays> = emptyMap(),
    sorted: List<Song> = sortSongs(songs, settings.songSort, settings, settings.songReversed, plays),
): List<Song> = sorted.filter { settings.songFilter.shows(lyricsMark(statuses(it))) }

/** How many of [songs] each "Show" filter shows, for the sort and filter sheet. */
fun filterCounts(songs: List<Song>, statuses: (Song) -> LyricsStatus?): Map<LyricsFilter, Int> {
    val marks = songs.groupingBy { lyricsMark(statuses(it)) }.eachCount()
    return LyricsFilter.entries.associateWith { filter -> marks.filterKeys(filter::shows).values.sum() }
}

/** The longest Library waits for what leads its list before it shows the songs without it. */
private const val HEAD_WAIT_MS: Long = 250
