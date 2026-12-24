package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.library.Artist
import app.lyrify.library.Library
import app.lyrify.library.sortAlbums
import app.lyrify.library.sortArtists
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.SortAlbums
import app.lyrify.settings.SortArtists
import app.lyrify.tags.NameKind
import kotlinx.datetime.toJavaYearMonth
import org.jetbrains.compose.resources.stringResource

// Library's tabs that are one list of the library's own: Albums, Artists, Folders and Genres, and what leads each.

/** Albums: a two-column grid of covers, "Unknown album" last; Play plays them all, album by album. */
@Composable
fun AlbumsTab(ui: LibraryUi, library: Library, head: LibraryHead?, padding: PaddingValues, reselect: Int) {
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
                    val count = library.albums.size + if (library.unknownAlbum.isEmpty()) 0 else 1
                    ListHeader(
                        count,
                        pluralStringResource(R.plurals.lib_noun_albums, count),
                        onShuffle = { playback.shuffle(songs.map { it.ref }, source) },
                        onPlay = { playback.play(songs.map { it.ref }, 0, source) },
                        songs = songs.size,
                        sort = sortChip(stringResource(order.words), order.ways, reversed),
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

/** Artists: each with a round image, how many albums and songs; by name or the most songs first. */
@Composable
fun ArtistsTab(ui: LibraryUi, library: Library, head: LibraryHead?, padding: PaddingValues, reselect: Int) {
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
                        pluralStringResource(R.plurals.lib_noun_artists, library.artists.size),
                        onShuffle = { playback.shuffle(songs.map { it.ref }, source) },
                        onPlay = { playback.play(songs.map { it.ref }, 0, source) },
                        songs = songs.size,
                        sort = sortChip(stringResource(order.words), order.ways, reversed),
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

/** Folders: the top folders that hold music, a chain of folders with one subfolder each as one row. */
@Composable
fun FoldersTab(library: Library, head: LibraryHead?, padding: PaddingValues, reselect: Int) {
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
                Box(rowMotion(reduced)) { ListHeader(rows.size, pluralStringResource(R.plurals.lib_noun_folders, rows.size), { playback.shuffle(songs.map { it.ref }, source) }, { playback.play(songs.map { it.ref }, 0, source) }, songs = songs.size) }
            }
            folderRows(rows, reduced)
        }
    }
}

/** Genres (off by default): each with how many songs it has. */
@Composable
fun GenresTab(library: Library, head: LibraryHead?, padding: PaddingValues, reselect: Int) {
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
                Box(rowMotion(reduced)) { ListHeader(library.genres.size, pluralStringResource(R.plurals.lib_noun_genres, library.genres.size), { playback.shuffle(songs.map { it.ref }, source) }, { playback.play(songs.map { it.ref }, 0, source) }, songs = songs.size) }
            }
            items(library.genres, key = { "genre ${it.name}" }, contentType = { "row" }) { genre ->
                NavRow(genre.name, pluralStringResource(R.plurals.lib_songs, genre.songs.size, genre.songs.size), rowMotion(reduced), lead = { Tile(R.drawable.ic_category) }) { nav.open(Page.Genre(genre.name)) }
            }
        }
    }
}

/** The recap card ([RecapStartCard]) as the first row of Library's [tab] list while [head] has it there. */
fun LazyListScope.recapCard(tab: LibraryTab, head: LibraryHead) {
    val month = head.recap?.takeIf { tab == head.opensOn } ?: return
    item(key = "recap", contentType = "recap") {
        RecapStartCard(month.toJavaYearMonth(), rowMotion(LocalReducedMotion.current).padding(start = ScreenPadding, end = ScreenPadding, top = 8.dp, bottom = 4.dp))
    }
}

/** The recap card as the first row of Library's [tab] grid (Albums, Books), whose sides are the grid's. */
fun LazyGridScope.recapCard(tab: LibraryTab, head: LibraryHead) {
    val month = head.recap?.takeIf { tab == head.opensOn } ?: return
    item(key = "recap", span = { GridItemSpan(maxLineSpan) }, contentType = "recap") {
        RecapStartCard(month.toJavaYearMonth(), rowMotion(LocalReducedMotion.current).padding(top = 8.dp, bottom = 4.dp))
    }
}
