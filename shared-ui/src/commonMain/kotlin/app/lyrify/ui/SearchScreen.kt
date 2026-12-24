@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.library.Album
import app.lyrify.library.Artist
import app.lyrify.library.Folder
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.mostPlayed
import app.lyrify.library.notPlayed
import app.lyrify.library.recentlyAdded
import app.lyrify.library.recentlyPlayed
import app.lyrify.library.search.Hit
import app.lyrify.library.search.LibraryHits
import app.lyrify.library.search.LyricHit
import app.lyrify.library.search.LyricsSearch
import app.lyrify.library.search.Match
import app.lyrify.library.search.NoLyricsSearch
import app.lyrify.library.search.SearchIndex
import app.lyrify.library.search.ranked
import app.lyrify.library.search.searchQueue
import app.lyrify.library.search.searchSource
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.SongList
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.check_back
import app.lyrify.sharedui.lib_songs
import app.lyrify.sharedui.search_all_title
import app.lyrify.sharedui.search_clear
import app.lyrify.sharedui.search_field_hint
import app.lyrify.sharedui.search_field_hint_names
import app.lyrify.sharedui.search_folder_line
import app.lyrify.sharedui.search_group_albums
import app.lyrify.sharedui.search_group_artists
import app.lyrify.sharedui.search_group_folders
import app.lyrify.sharedui.search_group_lyrics
import app.lyrify.sharedui.search_group_playlists
import app.lyrify.sharedui.search_group_songs
import app.lyrify.sharedui.search_no_matches
import app.lyrify.sharedui.search_open
import app.lyrify.sharedui.search_play
import app.lyrify.sharedui.search_reading_lyrics
import app.lyrify.sharedui.search_recent
import app.lyrify.sharedui.search_recent_none
import app.lyrify.sharedui.search_recent_remove
import app.lyrify.sharedui.search_results
import app.lyrify.sharedui.search_shuffle
import app.lyrify.sharedui.search_view_all
import app.lyrify.stats.sinceOf
import app.lyrify.stats.Target
import app.lyrify.stats.TargetKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock

// Search's pages: the field with recent searches or results, and "View all" of one group.

/** A list Search finds by its name: a built-in list or one of the user's playlists, the [page] it opens, how many [songs]. */
@HiddenFromObjC
data class ListRow(val page: Page, val name: String, val songs: Int, val icon: Int)

/**
 * What a search for [query] found, each group ranked. [lyrics] is null while the lyrics are still being searched, else
 * the songs read so far (the first [SEARCH_PREVIEW], or the pages "View all" read), and [lyricsCount] how many there are.
 */
@HiddenFromObjC
data class SearchResults(
    val query: String,
    val songs: List<Hit<Song>> = emptyList(),
    val artists: List<Hit<Artist>> = emptyList(),
    val albums: List<Hit<Album>> = emptyList(),
    val folders: List<Hit<Folder>> = emptyList(),
    val lists: List<Hit<ListRow>> = emptyList(),
    val lyrics: List<LyricHit>? = null,
    val lyricsCount: Int = lyrics?.size ?: 0,
) {
    /** What a song tapped in the results plays ("Search · words"): the song results, then the [lyrics] read, if not among them. */
    val queue: List<Song> get() = searchQueue(songs.map { it.item }, lyrics.orEmpty().map { it.song })

    fun count(group: SearchGroup): Int = when (group) {
        SearchGroup.SONGS -> songs.size
        SearchGroup.ARTISTS -> artists.size
        SearchGroup.ALBUMS -> albums.size
        SearchGroup.FOLDERS -> folders.size
        SearchGroup.PLAYLISTS -> lists.size
        SearchGroup.LYRICS -> if (lyrics == null) 0 else lyricsCount
    }
}

/**
 * What the interaction log (stats/Interactions.kt) notes a result or page as: an album, artist, folder or playlist by its
 * key; none for anything else (a built-in list, Tools' pages).
 */
@HiddenFromObjC
fun targetOf(page: Page): Target? = when (page) {
    is Page.Album -> Target(TargetKind.ALBUM, page.key)
    is Page.Artist -> Target(TargetKind.ARTIST, page.name)
    is Page.Folder -> Target(TargetKind.FOLDER, page.path)
    is Page.Playlist -> Target(TargetKind.PLAYLIST, page.id)
    else -> null
}

/** How many results a group shows before "View all". */
@HiddenFromObjC
const val SEARCH_PREVIEW: Int = 4

/** A group of results with its [count]; "View all" shows when it has more than [SEARCH_PREVIEW]. */
@HiddenFromObjC
data class ResultGroup(val group: SearchGroup, val count: Int) {
    val viewAll: Boolean get() = count > SEARCH_PREVIEW
}

/** The groups with results, in the order they show: Songs, Artists, Albums, Folders, Playlists, In lyrics. */
@HiddenFromObjC
fun resultGroups(results: SearchResults): List<ResultGroup> =
    SearchGroup.entries.map { ResultGroup(it, results.count(it)) }.filter { it.count > 0 }

/** How many of [group]'s results show: the first [SEARCH_PREVIEW], or every one in "View all" ([all]). */
@HiddenFromObjC
fun shownCount(results: SearchResults, group: SearchGroup, all: Boolean): Int =
    results.count(group).let { if (all) it else minOf(it, SEARCH_PREVIEW) }

/**
 * Search, the second tab, at its root: the field at the top, focused with its words selected (typing replaces them)
 * whenever Search is tapped, not when the phone turns. With the field empty, the recent searches, each with an "×";
 * else the results in groups. The search goes among the recent ones, and into the interaction log with the result
 * tapped, when the keyboard's search key is pressed, View all or a result is tapped; its "×" forgets the words there too.
 */
@Composable
fun SearchPage() {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val recentList = rememberLazyListState()
    val resultList = rememberLazyListState()
    val reselects = nav.state.reselectsOf(DockTab.SEARCH)
    FocusOnOpen(focus, nav.state.searchOpens, onOpen = { query = nameField(query.text) })
    // A tap on Search while this page shows: both lists to the top, each on its own, as the one not shown (the results
    // under an empty field) waits for its first layout.
    ReselectToTop(reselects) { recentList.scrollToItem(0) }
    ReselectToTop(reselects) { resultList.scrollToItem(0) }
    // New words start at the top; coming back to the tab or turning the phone keeps the place.
    var shownQuery by rememberSaveable { mutableStateOf(query.text) }
    LaunchedEffect(query.text) {
        if (query.text != shownQuery) {
            shownQuery = query.text
            resultList.scrollToItem(0)
        }
    }
    val recent = remember(graph) { graph.recentSearches }
    val interactions = remember(graph) { graph.interactions }
    val searches by recent.state.collectAsStateWithLifecycle()
    // The lyrics index, where there is one, looks again when Search opens and after lyrics were written or removed.
    val ledger by LocalLedger.current
    LaunchedEffect(ledger) { if (graph.features.lyricsSearch) graph.refreshLyrics() }
    val results = rememberSearchResults(query.text)
    val commit = { result: Target? ->
        recent.add(query.text)
        interactions.searched(query.text, result)
    }
    val ui = rememberLibraryUi()
    val sheets = rememberSongSheets()

    PageFrame(
        topBar = { under, backdrop ->
            SearchBar(query, { query = it }, focus, onSearch = {
                commit(null)
                keyboard?.hide()
            }, under, backdrop)
        },
    ) { padding ->
        val modifier = Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()
        FadeThrough(query.text.isBlank()) { blank ->
            if (blank) {
                RecentSearches(searches, recentList, onPick = { query = TextFieldValue(it, TextRange(it.length)) }, onRemove = { recent.remove(it); interactions.forget(it) }, modifier)
            } else {
                val play = rememberPlay(commit)
                val reading by remember(graph) { graph.searchedLyrics.building }.collectAsStateWithLifecycle()
                val reduced = LocalReducedMotion.current
                LazyColumn(state = resultList, modifier = modifier, contentPadding = PaddingValues(bottom = 16.dp)) {
                    if (results == null || ui == null) return@LazyColumn
                    val groups = resultGroups(results)
                    // Not "0 results" while this query's lyrics are still searched.
                    if (groups.isNotEmpty() || results.lyrics != null) item(key = "count", contentType = "count") { Box(rowMotion(reduced)) { ResultCount(groups.sumOf { it.count }) } }
                    if (groups.isEmpty() && results.lyrics != null) {
                        item(key = "none", contentType = "empty") { EmptyState(EmptyArt.Icon(glyph(Glyph.SEARCH_OFF)), stringResource(Res.string.search_no_matches), rowMotion(reduced)) }
                    }
                    groups.forEach { group ->
                        item(key = "group ${group.group}", contentType = "group") {
                            Box(rowMotion(reduced)) {
                                GroupHeader(group) {
                                    commit(null)
                                    nav.open(Page.SearchAll(group.group, results.query))
                                }
                            }
                        }
                        resultRows(results, group.group, all = false, ui, reduced, onSong = { play(results, it) }, onMore = if (graph.features.songSheets) sheets::openSong else null) {
                            commit(targetOf(it))
                            nav.open(it)
                        }
                    }
                    if (reading) item(key = "reading", contentType = "reading") { Box(rowMotion(reduced)) { ReadingLyrics() } }
                }
            }
        }
    }
    ui?.let { graph.SongSheetsSlot(sheets, it) {} }
}

/** "View all" of one group of results for the page's words: every result, with Shuffle and Play over songs. */
@Composable
fun SearchAllPage(page: Page.SearchAll) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val results = rememberSearchResults(page.query, lyricPages = list.takeIf { page.group == SearchGroup.LYRICS })
    val recent = remember(graph) { graph.recentSearches }
    val interactions = remember(graph) { graph.interactions }
    val commands = remember(graph) { graph.player }
    val play = rememberPlay { song ->
        recent.add(page.query)
        interactions.searched(page.query, song)
    }
    val title = stringResource(Res.string.search_all_title, groupLabel(page.group), page.query.trim())
    val ui = rememberLibraryUi()
    val sheets = rememberSongSheets()
    PageFrame(
        topBar = { under, backdrop ->
            LyrifyTopBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                under = under,
                backdrop = backdrop,
                navigation = { ChromeIconButton(glyph(Glyph.ARROW_BACK), stringResource(Res.string.check_back), { nav.back() }) },
            )
        },
    ) { padding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            if (results == null || ui == null) return@LazyColumn
            val songs = when (page.group) {
                SearchGroup.SONGS -> results.songs.map { it.item }
                SearchGroup.LYRICS -> results.lyrics.orEmpty().map { it.song }
                else -> null
            }
            item(key = "head", contentType = "head") {
                Box(rowMotion(reduced)) {
                    if (songs == null) {
                        GroupHeader(ResultGroup(page.group, results.count(page.group)), onViewAll = null)
                    } else {
                        val source = searchSource(page.query)
                        // In lyrics has read only the pages shown: Shuffle and Play read every song found.
                        fun every(start: (List<SongRef>) -> Unit) {
                            if (page.group == SearchGroup.LYRICS) scope.launch { start(lyricSongs(graph, page.query).map { it.ref }) } else start(songs.map { it.ref })
                        }
                        SongsHeader(
                            count = results.count(page.group),
                            onShuffle = { every { commands.shuffle(it, source) } },
                            onPlay = { every { commands.play(it, 0, source) } },
                        )
                    }
                }
            }
            resultRows(results, page.group, all = true, ui, reduced, onSong = { play(results, it) }, onMore = if (graph.features.songSheets) sheets::openSong else null) {
                interactions.searched(page.query, targetOf(it))
                nav.open(it)
            }
        }
    }
    ui?.let { graph.SongSheetsSlot(sheets, it) {} }
}

/**
 * Search's results for [query] as it is typed: the library's names at once, the lyrics a moment later (each key press
 * starts over), again when the library, the playlists or the lyrics index change. In lyrics reads its first
 * [SEARCH_PREVIEW] songs, or with [lyricPages] ("View all" of In lyrics) a page at a time as that list nears the end of
 * those read. Null while [query] is blank or the library is not read yet.
 */
@Composable
private fun rememberSearchResults(query: String, lyricPages: LazyListState? = null): SearchResults? {
    val graph = LocalUiGraph.current
    val state by remember(graph) { graph.library }.collectAsStateWithLifecycle()
    val playlists by remember(graph) { graph.playlists.state }.collectAsStateWithLifecycle(null)
    val settings by remember(graph) { graph.settings.settings }.collectAsStateWithLifecycle(null)
    val lyrics = remember(graph) { graph.searchedLyrics }
    val version by lyrics.version.collectAsStateWithLifecycle()
    val library = (state as? LibraryState.Ready)?.library
    val shown = settings?.library ?: LibrarySettings()
    val names = builtInNames()
    val index by produceState<Pair<Library, SearchIndex>?>(null, library, shown.showFileNames) {
        value = library?.let { withContext(Dispatchers.Default) { it to SearchIndex.kept(it, shown) } }
    }
    // The built-in lists' counts follow the day turning and, where plays are kept, each one logged, as Library's do.
    val written by remember(graph) { if (graph.features.playCounts) graph.playsWritten else MutableStateFlow(0) }.collectAsStateWithLifecycle()
    val today = rememberToday()
    val lists by produceState(emptyList<ListRow>(), library, playlists, names, shown, written, today) {
        value = library?.let { listRows(it, playlists ?: PlaylistsState(), names, graph, shown) }.orEmpty()
    }
    val results by produceState<SearchResults?>(null, query, index, lists, version) {
        val (searched, byName) = index?.takeIf { query.isNotBlank() } ?: run {
            value = null
            return@produceState
        }
        val before = value
        value = withContext(Dispatchers.Default) { namedResults(query, byName.find(query), ranked(lists, query) { it.name }, before) }
        // New words: the lyrics are searched once typing pauses (each key press starts over).
        if (before?.query != query) delay(LYRICS_DELAY_MS)
        val total = lyrics.count(query)
        if (lyricPages == null) {
            val first = withContext(Dispatchers.Default) { lyrics.find(query, searched, shown, limit = SEARCH_PREVIEW) }
            value = value?.copy(lyrics = first, lyricsCount = total)
            return@produceState
        }
        var read = emptyList<LyricHit>()
        var from = 0
        // The same words read again (a play counted, the index read again) read on to as many rows as were shown before
        // they show, so the list keeps its length and place.
        val shownRows = value?.lyrics?.size ?: 0
        do {
            read = read + withContext(Dispatchers.Default) { lyrics.find(query, searched, shown, from, LYRICS_PAGE) }
            from += LYRICS_PAGE
            if (read.size < shownRows && from < total) continue
            value = value?.copy(lyrics = read, lyricsCount = total)
            // The next page once the list comes within half a page of the rows read (its first item is the header).
            val rows = read.size
            snapshotFlow { lyricPages.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.first { it >= rows - LYRICS_PAGE / 2 }
        } while (from < total)
    }
    return results
}

/**
 * The results for [query] by name, with In lyrics from [before] only when it was for the same words (the index, the
 * library or the playlists changed), so it does not blink. New words wait for their own: the last words' lyric rows never
 * show under them or join their queue.
 */
@HiddenFromObjC
fun namedResults(query: String, found: LibraryHits, lists: List<Hit<ListRow>>, before: SearchResults?): SearchResults {
    val kept = before?.takeIf { it.query == query }
    return SearchResults(query, found.songs, found.artists, found.albums, found.folders, lists, kept?.lyrics, kept?.lyricsCount ?: 0)
}

/** The lyrics Search asks: none where [UiFeatures.lyricsSearch] is off, whatever the graph holds. */
private val UiGraph.searchedLyrics: LyricsSearch get() = if (features.lyricsSearch) lyricsSearch else NoLyricsSearch

/** Every song In lyrics finds for [query], for Shuffle and Play in its "View all", whose list reads only the pages shown. */
private suspend fun lyricSongs(graph: UiGraph, query: String): List<Song> {
    val library = (graph.library.value as? LibraryState.Ready)?.library ?: return emptyList()
    val settings = graph.settings.settings.first().library
    return withContext(Dispatchers.Default) { graph.searchedLyrics.find(query, library, settings).map { it.song } }
}

/**
 * The built-in lists, then the user's playlists, each with how many of its songs the library shows (a built-in list over
 * the period it was left on, [settings]), those by plays only where plays are kept. Off the main thread.
 */
private suspend fun listRows(library: Library, playlists: PlaylistsState, names: Map<BuiltInList, String>, graph: UiGraph, settings: LibrarySettings): List<ListRow> =
    withContext(Dispatchers.Default) {
        suspend fun count(list: BuiltInList): Int = when (list) {
            BuiltInList.FAVOURITES -> library.listed(playlists.favouriteSongs).size
            BuiltInList.MOST_PLAYED -> mostPlayed(graph.plays, library, sinceOf(settings.periodOf(SongList.MOST_PLAYED), Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault())).size
            BuiltInList.RECENTLY_PLAYED -> recentlyPlayed(graph.plays, library, sinceOf(settings.periodOf(SongList.RECENTLY_PLAYED), Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault())).size
            BuiltInList.RECENTLY_ADDED -> recentlyAdded(library, sinceOf(settings.periodOf(SongList.RECENTLY_ADDED), Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault())).size
            BuiltInList.NOT_PLAYED -> notPlayed(graph.plays, library, sinceOf(settings.periodOf(SongList.NOT_PLAYED), Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault())).size
        }
        val icons = mapOf(
            BuiltInList.FAVOURITES to glyph(Glyph.QUEUE_MUSIC),
            BuiltInList.MOST_PLAYED to glyph(Glyph.BAR_CHART),
            BuiltInList.RECENTLY_PLAYED to glyph(Glyph.HISTORY),
            BuiltInList.RECENTLY_ADDED to glyph(Glyph.SCHEDULE),
            BuiltInList.NOT_PLAYED to glyph(Glyph.TIMER_OFF),
        )
        BuiltInList.entries.filter { graph.features.playCounts || it !in LISTS_BY_PLAYS }.map { ListRow(Page.BuiltIn(it), names.getValue(it), count(it), icons.getValue(it)) } +
            playlists.playlists.map { ListRow(Page.Playlist(it.id), it.name, library.listed(it.songs).size, glyph(Glyph.QUEUE_MUSIC)) }
    }

@Composable
private fun builtInNames(): Map<BuiltInList, String> = BuiltInList.entries.associateWith { stringResource(it.words) }

/**
 * A song tapped in the results: the search counts with the song as its result ([onCommit]), and the results' queue plays
 * from the song.
 */
@Composable
private fun rememberPlay(onCommit: (Target) -> Unit): (SearchResults, Song) -> Unit {
    val graph = LocalUiGraph.current
    val commands = remember(graph) { graph.player }
    return { results, song ->
        onCommit(Target(TargetKind.SONG, song.path))
        val queue = results.queue
        commands.play(queue.map { it.ref }, queue.indexOf(song).coerceAtLeast(0), searchSource(results.query))
    }
}

/**
 * [group]'s rows: songs are the library's song rows (a tap plays from the results' queue, "⋯" opens the song sheet,
 * [onMore], and is not there without it), anything else opens its page.
 */
private fun LazyListScope.resultRows(
    results: SearchResults,
    group: SearchGroup,
    all: Boolean,
    ui: LibraryUi,
    reduced: Boolean,
    onSong: (Song) -> Unit,
    onMore: ((SongRef) -> Unit)?,
    onOpen: (Page) -> Unit,
) {
    val count = shownCount(results, group, all)
    when (group) {
        SearchGroup.SONGS -> items(results.songs.take(count), key = { "song ${it.item.path}" }, contentType = { "song" }) { hit ->
            val song = hit.item
            SongRow(song, ui, selecting = false, selected = false, onTap = { onSong(song) }, onLongPress = null, onMore = if (onMore != null) ({ onMore(song.ref) }) else null, modifier = rowMotion(reduced), shownTitle = highlighted(hit.text, hit.match))
        }
        SearchGroup.ARTISTS -> items(results.artists.take(count), key = { "artist ${it.item.name}" }, contentType = { "result" }) { hit ->
            val songs = hit.item.songs.size
            Box(rowMotion(reduced)) {
                NavResult(highlighted(hit.text, hit.match), pluralStringResource(Res.plurals.lib_songs, songs, formatCount(songs)), { onOpen(Page.Artist(hit.item.name)) }, FavouriteTarget.artist(hit.item.name)) {
                    SongCover(SongArt(hit.item.songs.first().path), shape = CircleShape)
                }
            }
        }
        SearchGroup.ALBUMS -> items(results.albums.take(count), key = { "album ${it.item.key}" }, contentType = { "result" }) { hit ->
            Box(rowMotion(reduced)) {
                NavResult(highlighted(hit.text, hit.match), hit.item.artist, { onOpen(Page.Album(hit.item.key)) }, FavouriteTarget.album(hit.item.key)) {
                    SongCover(SongArt(hit.item.songs.first().path))
                }
            }
        }
        SearchGroup.FOLDERS -> items(results.folders.take(count), key = { "folder ${it.item.path}" }, contentType = { "result" }) { hit ->
            val songs = hit.item.allSongs.size
            val line = stringResource(Res.string.search_folder_line, pluralStringResource(Res.plurals.lib_songs, songs, formatCount(songs)), hit.item.path)
            Box(rowMotion(reduced)) { NavResult(highlighted(hit.text, hit.match), line, { onOpen(Page.Folder(hit.item.path)) }) { IconTile(glyph(Glyph.FOLDER_OPEN)) } }
        }
        SearchGroup.PLAYLISTS -> items(results.lists.take(count), key = { "list ${it.item.page}" }, contentType = { "result" }) { hit ->
            val songs = hit.item.songs
            // The user's playlists; the built-in lists have no heart of their own.
            val favourite = (hit.item.page as? Page.Playlist)?.let { FavouriteTarget.playlist(it.id) }
            Box(rowMotion(reduced)) {
                NavResult(highlighted(hit.text, hit.match), pluralStringResource(Res.plurals.lib_songs, songs, formatCount(songs)), { onOpen(hit.item.page) }, favourite) {
                    IconTile(hit.item.icon)
                }
            }
        }
        SearchGroup.LYRICS -> items(results.lyrics.orEmpty().take(count), key = { "lyrics ${it.song.path}" }, contentType = { "song" }) { hit ->
            val song = hit.song
            SongRow(song, ui, selecting = false, selected = false, onTap = { onSong(song) }, onLongPress = null, onMore = if (onMore != null) ({ onMore(song.ref) }) else null, modifier = rowMotion(reduced), line = highlighted(hit.line, hit.match))
        }
    }
}

/** The header, then the field in the same band: Clear while there is text; the keyboard's search key calls [onSearch]. */
@Composable
private fun SearchBar(query: TextFieldValue, onQuery: (TextFieldValue) -> Unit, focus: FocusRequester, onSearch: () -> Unit, under: Boolean, backdrop: GlassBackdrop) {
    // The main pages' header, "KJB Music · Search", with the field under it in the same band.
    MainTopBar(DockTab.SEARCH, under, backdrop) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.heightIn(min = 68.dp).padding(horizontal = ScreenPadding, vertical = 8.dp),
        ) {
            LyrifySearchField(
                value = query,
                onValueChange = onQuery,
                placeholder = stringResource(if (LocalUiGraph.current.features.lyricsSearch) Res.string.search_field_hint else Res.string.search_field_hint_names),
                focus = focus,
                onSearch = onSearch,
                modifier = Modifier.weight(1f),
            ) {
                if (query.text.isNotEmpty()) {
                    ChromeIconButton(glyph(Glyph.CLOSE), stringResource(Res.string.search_clear), {
                        onQuery(TextFieldValue())
                        focus.requestFocus()
                    }, glass = false, size = 36.dp)
                }
            }
        }
    }
}

/** "Recent", then the recent searches (a tap puts one in the field, its "×" removes it), or "Nothing yet". */
@Composable
private fun RecentSearches(searches: List<String>?, state: LazyListState, onPick: (String) -> Unit, onRemove: (String) -> Unit, modifier: Modifier) {
    val reduced = LocalReducedMotion.current
    LazyColumn(state = state, modifier = modifier, contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = "title", contentType = "title") {
            SectionTitle(stringResource(Res.string.search_recent), rowMotion(reduced).padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 8.dp, bottom = 8.dp))
        }
        when {
            // Still being read: nothing rather than "Nothing yet".
            searches == null -> Unit
            searches.isEmpty() -> item(key = "none", contentType = "empty") {
                Text(
                    stringResource(Res.string.search_recent_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = rowMotion(reduced).padding(horizontal = ScreenPadding, vertical = 8.dp),
                )
            }
            else -> items(searches, key = { "recent $it" }, contentType = { "recent" }) { search ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = rowMotion(reduced).fillMaxWidth().padding(start = 8.dp, end = 4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onPick(search) }
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 8.dp),
                    ) {
                        Icon(painterOf(glyph(Glyph.HISTORY)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
                        Text(search, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ChromeIconButton(glyph(Glyph.CLOSE), stringResource(Res.string.search_recent_remove, search), { onRemove(search) }, glass = false, size = 36.dp)
                }
            }
        }
    }
}

/** Said, not shown: TalkBack hears how many results there are as the words change. */
@Composable
private fun ResultCount(total: Int) {
    val text = pluralStringResource(Res.plurals.search_results, total, plainNumber(total.toLong()))
    Spacer(
        Modifier.fillMaxWidth().height(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = text
        },
    )
}

/** A group's name, its count, and "View all" when it has more than it shows ([onViewAll] null: this is "View all"). */
@Composable
private fun GroupHeader(group: ResultGroup, onViewAll: (() -> Unit)?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(start = ScreenPadding, end = 4.dp, top = 4.dp).heightIn(min = 48.dp),
    ) {
        Text(groupLabel(group.group), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text(
            formatCount(group.count),
            style = MaterialTheme.typography.labelMedium.tabular(),
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                .widthIn(min = 22.dp)
                .heightIn(min = 22.dp)
                .wrapContentHeight()
                .padding(horizontal = 7.dp),
        )
        Spacer(Modifier.weight(1f))
        if (onViewAll != null && group.viewAll) LyrifyButton(stringResource(Res.string.search_view_all), onClick = onViewAll, kind = ButtonKind.GHOST, compact = true)
    }
}

/** "View all" of songs: their count, Shuffle and Play. */
@Composable
private fun SongsHeader(count: Int, onShuffle: () -> Unit, onPlay: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 8.dp),
    ) {
        Text(pluralStringResource(Res.plurals.lib_songs, count, formatCount(count)), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        LyrifyButton(stringResource(Res.string.search_shuffle), onClick = onShuffle, kind = ButtonKind.SECONDARY, enabled = count > 0, compact = true)
        LyrifyButton(stringResource(Res.string.search_play), onClick = onPlay, icon = glyph(Glyph.PLAY_ARROW_FILL), enabled = count > 0, compact = true)
    }
}

/** An artist, album, folder or list: its [lead], name (matched part highlighted) and one line under it; a tap opens it. */
@Composable
private fun NavResult(title: AnnotatedString, sub: String?, onClick: () -> Unit, favourite: FavouriteTarget? = null, lead: @Composable () -> Unit) {
    ResultRow(title, sub, listOfNotNull(title.text, sub).joinToString(", "), stringResource(Res.string.search_open), onClick, favourite, lead)
}

/** A result that opens its page; with [favourite] a second tap soon after the one that opened it makes that a favourite. */
@Composable
private fun ResultRow(title: AnnotatedString, sub: String?, description: String, clickLabel: String, onClick: () -> Unit, favourite: FavouriteTarget?, lead: @Composable () -> Unit) {
    // A NavRow (.nrow): 14 dp gaps and a chevron at the end.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // The press tints a pill inside the gutter, not a band across the screen.
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .doubleTapFavourite(favourite)
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .semantics { contentDescription = description }
            .heightIn(min = 64.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            lead()
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub != null) {
                    Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(painterOf(glyph(Glyph.CHEVRON_RIGHT)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

/** A 48 dp tile with an icon: a folder or a list without a cover of its own. Decorative. */
@Composable
private fun IconTile(icon: Int) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Icon(painterOf(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
    }
}

/** While the lyrics index reads the `.lrc` files for the first time (or many changed): In lyrics is not complete yet. */
@Composable
private fun ReadingLyrics() {
    Fact(glyph(Glyph.LYRICS), stringResource(Res.string.search_reading_lyrics), Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp))
}

/** [text] with the part that [match]ed on the brand's container. */
@Composable
private fun highlighted(text: String, match: Match): AnnotatedString {
    val brand = LocalBrandColors.current
    return remember(text, match, brand) {
        buildAnnotatedString {
            append(text)
            addStyle(SpanStyle(background = brand.highlightContainer, color = brand.onHighlightContainer), match.start, match.end)
        }
    }
}

@Composable
private fun groupLabel(group: SearchGroup): String = stringResource(
    when (group) {
        SearchGroup.SONGS -> Res.string.search_group_songs
        SearchGroup.ARTISTS -> Res.string.search_group_artists
        SearchGroup.ALBUMS -> Res.string.search_group_albums
        SearchGroup.FOLDERS -> Res.string.search_group_folders
        SearchGroup.PLAYLISTS -> Res.string.search_group_playlists
        SearchGroup.LYRICS -> Res.string.search_group_lyrics
    },
)

/** After the last key press, before the lyrics are searched: the names show at once, the lyrics once typing pauses. */
private const val LYRICS_DELAY_MS: Long = 150

/** Songs "View all" of In lyrics reads at a time. */
private const val LYRICS_PAGE: Int = 50
