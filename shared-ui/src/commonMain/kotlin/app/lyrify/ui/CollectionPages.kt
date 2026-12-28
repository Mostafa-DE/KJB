package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.lyrify.huddle.CardKind
import app.lyrify.library.Album
import app.lyrify.library.Artist
import app.lyrify.library.CollectionKind
import app.lyrify.library.FavouriteCollection
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.SongList
import app.lyrify.settings.SortSongs
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.check_back
import app.lyrify.sharedui.lib_gone
import app.lyrify.sharedui.lib_gone_title
import app.lyrify.sharedui.lib_minutes
import app.lyrify.sharedui.lib_more_album
import app.lyrify.sharedui.lib_more_artist
import app.lyrify.sharedui.lib_noun_songs
import app.lyrify.sharedui.lib_songs
import app.lyrify.sharedui.lib_sort_album_order
import app.lyrify.sharedui.lib_sort_file_name
import app.lyrify.sharedui.lib_sort_title
import app.lyrify.sharedui.lib_sort_track
import app.lyrify.sharedui.lib_unknown_album
import app.lyrify.sharedui.library_tab_albums
import app.lyrify.sharedui.suggest_more_like
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// The collection pages whose songs the library decides: an album, artist, folder or genre, and Unknown album, with the top bar,
// head and missing page every collection page has. A playlist, Built for you and Favourites are :app's CollectionScreens.kt.

/** A page whose collection is gone from the phone (moved, deleted), or not read yet; the bar's Favourites while it is read ([root]). */
@Composable
fun MissingPage(ui: LibraryUi, root: Boolean = false) {
    val nav = LocalNavigator.current
    PageFrame(topBar = { under, backdrop -> if (root) CollectionTopBar("", under, backdrop, ui, root = true) else BackTopBar("", under, backdrop) { nav.back() } }) { padding ->
        if (ui.library != null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                EmptyState(EmptyArt.Icon(glyph(Glyph.SEARCH_OFF)), stringResource(Res.string.lib_gone_title), text = stringResource(Res.string.lib_gone))
            }
        }
    }
}

/**
 * A collection's top bar: Back with the [heart] beside it (favouriting the collection itself, apart from its songs),
 * the title once the page scrolls under the bar (or always, [alwaysTitle], for pages without a hero), and [actions].
 * Favourites as the bar's item ([root]) has the bar's header instead, with its [actions].
 */
@Composable
fun CollectionTopBar(
    title: String,
    under: Boolean,
    backdrop: GlassBackdrop,
    ui: LibraryUi,
    heart: FavouriteCollection? = null,
    alwaysTitle: Boolean = false,
    root: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val nav = LocalNavigator.current
    if (root) return MainTopBar(DockTab.FAVOURITES, under, backdrop, actions)
    LyrifyTopBar(
        title = { if (under || alwaysTitle) Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        under = under,
        backdrop = backdrop,
        navigation = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChromeIconButton(glyph(Glyph.ARROW_BACK), stringResource(Res.string.check_back), { nav.back() })
                if (heart != null) HeartButton(heart, ui)
            }
        },
        actions = actions,
    )
}

/**
 * The collection's heart: TalkBack hears what a tap does ("Favourite this album", "Remove from Favourites"); Added or
 * Removed with Undo. An artist's is on too while a heart kept on a whole tag naming them stands for them ([artistHearts]).
 */
@Composable
private fun HeartButton(collection: FavouriteCollection, ui: LibraryUi) {
    val chrome = LocalChromeColors.current
    val brand = LocalBrandColors.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val actions = rememberSongActions()
    val stored = ui.playlists.favouriteCollections
    val library = ui.library?.takeIf { collection.kind == CollectionKind.ARTIST }
    val on = if (library != null) artistHearts(collection.key, stored, library).isNotEmpty() else collection in stored
    val name = stringResource(heartLabel(collection.kind, on))
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clickable(role = Role.Button) {
                val change = if (on && library != null) artistHeartOff(collection.key, stored, library) else null
                scope.launch { toasts.say(change?.let { actions.favourite(it) } ?: actions.favourite(collection, !on)) }
            }
            .semantics { contentDescription = name }
            .minimumInteractiveComponentSize(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(40.dp).background(chrome.glassSolid, CircleShape).border(1.dp, chrome.glassEdge, CircleShape),
        ) {
            Icon(
                painterOf(glyph(if (on) Glyph.FAVORITE_FILL else Glyph.FAVORITE)),
                contentDescription = null,
                tint = if (on) brand.highlight else LocalContentColor.current,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * The head of a collection page: its art (with the strong shadow), its title, maybe a link (the album's artist), and a
 * line of facts; behind it, [glow]'s cover blurred and faded into the page (the prototype's .abg), from under the top bar;
 * on Android 11, which has no blur, the page alone.
 */
@Composable
fun Hero(title: String, meta: String, art: @Composable () -> Unit, link: (@Composable () -> Unit)? = null, glow: SongArt? = null) {
    val chrome = LocalChromeColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding),
    ) {
        if (glow != null && blurs) HeroGlow(glow)
        Box(Modifier.padding(bottom = 12.dp).shadow(22.dp, RoundedCornerShape(28.dp), ambientColor = chrome.shadowStrong, spotColor = chrome.shadowStrong)) { art() }
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
        link?.invoke()
        Text(meta, style = HeroMeta.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

/**
 * The blurred cover behind a hero, none on Android 11 ([blurs]): 312 dp from the page's top, wider than the page so its
 * blur has no edge; takes no space. Its cover is the player's backdrop's ([backdropArt]), small and in memory once for
 * both: blurred this much, a cover of the glow's full width would only cost decoding and memory (PW1).
 */
@Composable
private fun HeroGlow(cover: SongArt) {
    val surface = MaterialTheme.colorScheme.background
    val art = backdropArt(cover.path, cover.mediaStoreId)
    val density = LocalDensity.current
    val above = WindowInsets.statusBars.getTop(density) + with(density) { HERO_BAR.roundToPx() }
    Box(
        Modifier.layout { measurable, constraints ->
            val side = ScreenPadding.roundToPx()
            val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth + 2 * side, GLOW_HEIGHT.roundToPx()))
            layout(constraints.maxWidth, 0) { placeable.place(-side, -above) }
        },
    ) {
        coverPort.Cover(
            art,
            CoverAt.BACKDROP,
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = GLOW_SCALE
                scaleY = GLOW_SCALE
            }.blur(44.dp).alpha(GLOW_ALPHA),
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to surface.copy(alpha = 0.72f), 0.34f to surface.copy(alpha = 0.28f), 0.66f to surface.copy(alpha = 0.4f), 1f to surface)))
    }
}

/** A big cover for a hero: the song's art, or the glyph. */
@Composable
private fun BigCover(song: Song?) {
    SongCover(song?.let { SongArt(it.path, it.ref.mediaStoreId) }, size = HERO, shape = RoundedCornerShape(28.dp))
}

/**
 * "12 songs · 48 min", after the [lead] facts; with [hours], the length as Insights say it ("83 songs · 7 h 3 min", only
 * minutes under an hour: [listenedText]), as the period lists have it (user 2026-11-22).
 */
@Composable
fun songsMeta(songs: List<Song>, vararg lead: String?, hours: Boolean = false): String {
    val minutes = songs.sumOf { it.durationMs.coerceAtLeast(0) } / 60_000
    return (
        lead.filterNotNull() + pluralStringResource(Res.plurals.lib_songs, songs.size, plainNumber(songs.size.toLong())) +
            (if (hours) listenedText(songs.sumOf { it.durationMs.coerceAtLeast(0) }) else pluralStringResource(Res.plurals.lib_minutes, minutes.toInt(), plainNumber(minutes)))
        ).joinToString(" · ")
}

/** An album: its cover, title, the artist as a link, year, count and length; then its tracks in disc and track order. */
@Composable
fun AlbumPage(ui: LibraryUi, library: Library, key: String) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val album = library.album(key) ?: return MissingPage(ui)
    val (sort, onSort) = rememberListSort(ui, SongList.ALBUM)
    val byTitle = sort.key == SortSongs.TITLE
    var sorting by rememberSaveable { mutableStateOf(false) }
    var menu by rememberSaveable { mutableStateOf(false) }
    // The album artists to choose from when its album artist tag names several (Go to artist, ArtistNames.kt).
    var artists by remember { mutableStateOf<List<String>?>(null) }
    val sorted = rememberInOrder(album.songs, sort, ui.settings.library) { it }
    val songs = sorted.orEmpty()
    val source = QueueSource(SourceKind.ALBUM, key, album.title)
    val reduced = LocalReducedMotion.current
    SongListFrame(ui, songs, source, loaded = sorted != null, index = rememberSongIndex(songs, sort.key, ui.settings.library), topBar = { under, backdrop ->
        CollectionTopBar(album.title, under, backdrop, ui, heart = FavouriteCollection(CollectionKind.ALBUM, key)) {
            Box {
                ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.lib_more_album), { menu = true })
                ArtistsMenu(artists, { artists = null }) { nav.open(Page.Artist(it)) }
            }
        }
    }, sheet = { list -> AlbumMenu(menu, album, library, list, byTitle, onChooseArtist = { artists = it }) { menu = false } }) { list ->
        item(key = "hero", contentType = "hero") {
            Box(rowMotion(reduced)) {
                Hero(
                    album.title,
                    songsMeta(songs, album.year?.toString()),
                    art = { BigCover(album.songs.firstOrNull()) },
                    link = album.artist?.let { name -> { ArtistLink(library.artistsIn(name).map { it.name }, { nav.open(Page.Artist(it)) }) { go -> LinkText(name, go) } } },
                    glow = album.songs.firstOrNull()?.let { SongArt(it.path, it.ref.mediaStoreId) },
                )
            }
        }
        if (graph.features.suggestions) item(key = "more like", contentType = "more like") { Box(rowMotion(reduced)) { MoreLikeButton { nav.open(Page.MoreLike(SeedKind.ALBUM, key)) } } }
        item(key = "header", contentType = "header") {
            Box(rowMotion(reduced)) {
                ListHeader(songs.size, pluralStringResource(Res.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, onAddAll = list::addAll, sort = sortChip(sort, stringResource(Res.string.lib_sort_track)), onSort = { sorting = true })
            }
        }
        songRows(list)
    }
    if (sorting) ListSortSheet(SongList.ALBUM, sort, stringResource(Res.string.lib_sort_track), onSort) { sorting = false }
}

/** An artist: their image, name and counts, a row of their albums, then their songs. */
@Composable
fun ArtistPage(ui: LibraryUi, library: Library, name: String) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val artist = library.artist(name) ?: return MissingPage(ui)
    val edits = if (graph.features.tagEditing) graph.rememberArtistEdits(library, name) else null
    val (sort, onSort) = rememberListSort(ui, SongList.ARTIST)
    var sorting by rememberSaveable { mutableStateOf(false) }
    var menu by rememberSaveable { mutableStateOf(false) }
    val sorted = rememberInOrder(artist.songs, sort, ui.settings.library) { it }
    val songs = sorted.orEmpty()
    val source = QueueSource(SourceKind.ARTIST, name, name)
    val reduced = LocalReducedMotion.current
    SongListFrame(ui, songs, source, loaded = sorted != null, index = rememberSongIndex(songs, sort.key, ui.settings.library), topBar = { under, backdrop ->
        CollectionTopBar(name, under, backdrop, ui, heart = FavouriteCollection(CollectionKind.ARTIST, name)) {
            ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.lib_more_artist), { menu = true })
        }
    }, sheet = { list -> ArtistMenu(menu, artist, list, edits) { menu = false } }) { list ->
        item(key = "hero", contentType = "hero") {
            val face = artist.albums.firstOrNull()?.songs?.firstOrNull()
            Box(rowMotion(reduced)) { Hero(name, artistLine(artist), art = { ArtistAvatar(artist, size = AVATAR) }, glow = face?.let { SongArt(it.path, it.ref.mediaStoreId) }) }
        }
        if (graph.features.suggestions) item(key = "more like", contentType = "more like") { Box(rowMotion(reduced)) { MoreLikeButton { nav.open(Page.MoreLike(SeedKind.ARTIST, name)) } } }
        if (artist.albums.isNotEmpty()) {
            item(key = "albums heading", contentType = "heading") { Box(rowMotion(reduced)) { ListHeading(stringResource(Res.string.library_tab_albums), artist.albums.size) } }
            item(key = "albums", contentType = "albums") { Box(rowMotion(reduced)) { AlbumsRow(artist.albums) } }
        }
        item(key = "header", contentType = "header") {
            Box(rowMotion(reduced)) {
                ListHeader(songs.size, pluralStringResource(Res.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, onAddAll = list::addAll, sort = sortChip(sort, stringResource(Res.string.lib_sort_album_order)), onSort = { sorting = true })
            }
        }
        songRows(list)
    }
    if (sorting) ListSortSheet(SongList.ARTIST, sort, stringResource(Res.string.lib_sort_album_order), onSort) { sorting = false }
}

/**
 * An album's "⋯" while [open]: Play next and Add to for its songs in album order (whatever order the page shows),
 * Shuffle as the header's, Send to a friend (Huddle), Go to artist when the artist has a page (an album artist tag of
 * several names asks which, [onChooseArtist]), Covers & tags at this album's review, Edit album.
 */
@Composable
private fun AlbumMenu(open: Boolean, album: Album, library: Library, list: PageSongs, byTitle: Boolean, onChooseArtist: (List<String>) -> Unit, onClose: () -> Unit) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val playSongsNext = rememberPlayNext()
    if (!open) return
    val features = graph.features
    val artists = library.artistsIn(album.artist).map { it.name }
    val first = album.songs.firstOrNull()
    val actions = object : CollectionActions {
        override fun playNext() = playSongsNext?.invoke(album.songs) ?: Unit

        override fun addTo() = list.addTo(album.songs)

        override fun shuffle() = list.shuffle()

        override fun send() = list.sheets.show(OpenSheet.SendTo(album.songs.map { it.ref }, CardKind.ALBUM, album.title))

        override fun goToArtist() {
            artistTap(artists, { nav.open(Page.Artist(it)) }, onChooseArtist)?.invoke()
        }

        // The review of this album, through its first song, with no song ticked: "Select all" is one tap.
        override fun coversTags() {
            first?.let { graph.openAlbumCoversTags(it, nav) }
        }

        override fun editAlbum() = nav.show(FullScreen.EditAlbum(album.key, byTitle))

        // An artist's rows.
        override fun renameArtist() = Unit

        override fun mergeWith() = Unit
    }
    CollectionMenuSheet(
        title = album.title,
        line = songsMeta(album.songs, album.artist),
        art = { SongCover(first?.let { SongArt(it.path, it.ref.mediaStoreId) }, size = MENU_ART, shape = MaterialTheme.shapes.medium) },
        rows = albumRows(
            artistPage = artists.isNotEmpty(),
            coversTags = features.coversTags && first != null,
            playNext = playSongsNext != null,
            addTo = features.songSheets,
            send = features.offers(SheetRow.SEND),
            edit = features.tagEditing,
        ),
        onDismiss = onClose,
    ) { row ->
        onClose()
        actions.act(row)
    }
}

/** An artist's "⋯" while [open]: Play next and Add to for their songs by album, Shuffle as the header's, Rename and Merge. */
@Composable
private fun ArtistMenu(open: Boolean, artist: Artist, list: PageSongs, edits: ArtistEdits?, onClose: () -> Unit) {
    val playSongsNext = rememberPlayNext()
    if (!open) return
    val actions = object : CollectionActions {
        override fun playNext() = playSongsNext?.invoke(artist.songs) ?: Unit

        override fun addTo() = list.addTo(artist.songs)

        override fun shuffle() = list.shuffle()

        override fun renameArtist() = edits?.rename() ?: Unit

        override fun mergeWith() = edits?.merge() ?: Unit

        // An album's rows.
        override fun send() = Unit

        override fun goToArtist() = Unit

        override fun coversTags() = Unit

        override fun editAlbum() = Unit
    }
    CollectionMenuSheet(
        title = artist.name,
        line = artistLine(artist),
        art = { ArtistAvatar(artist, size = MENU_ART) },
        rows = artistRows(playNext = playSongsNext != null, addTo = LocalUiGraph.current.features.songSheets, edit = edits != null),
        onDismiss = onClose,
    ) { row ->
        onClose()
        actions.act(row)
    }
}

/**
 * Play next for a "⋯" sheet's songs, in the activity's scope as SongSheetsHost's: while it goes to the Camp the add goes
 * there, the page gone or not. Null while there is no Play next ([rememberPlayNextTo]).
 */
@Composable
private fun rememberPlayNext(): ((List<Song>) -> Unit)? {
    val toasts = LocalToasts.current
    val lasting = LocalLifecycleOwner.current.lifecycleScope
    val actions = rememberSongActions()
    if (rememberPlayNextTo() == null) return null
    return { songs -> lasting.launch { toasts.say(actions.playNext(songs.map { it.ref }, songs.firstOrNull()?.title.orEmpty())) } }
}

/** An album's or an artist's More like this, beside its page's own buttons (the mockup's version 1 button, kept). */
@Composable
private fun MoreLikeButton(onClick: () -> Unit) {
    Box(Modifier.padding(horizontal = ScreenPadding, vertical = 4.dp)) {
        LyrifyButton(stringResource(Res.string.suggest_more_like), onClick, kind = ButtonKind.SECONDARY, icon = glyph(Glyph.EXPLORE), compact = true)
    }
}

/** An artist's albums, the newest first, as a row of cards that scrolls sideways inside the page. */
@Composable
private fun AlbumsRow(albums: List<Album>) {
    val nav = LocalNavigator.current
    val reduced = LocalReducedMotion.current
    LazyRow(contentPadding = PaddingValues(horizontal = ScreenPadding), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(albums, key = { it.key }, contentType = { "album" }) { album ->
            AlbumCard(album.title, album.year?.toString(), album.songs.firstOrNull(), rowMotion(reduced).width(ALBUM_CARD), favourite = FavouriteTarget.album(album.key)) {
                nav.open(Page.Album(album.key))
            }
        }
    }
}

/** A folder: where it is, then its subfolders, then its own songs; Play plays it and its subfolders in path order. */
@Composable
fun FolderPage(ui: LibraryUi, library: Library, path: String) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val folder = library.folder(path)?.takeIf { path.isNotEmpty() } ?: return MissingPage(ui)
    val (sort, onSort) = rememberListSort(ui, SongList.FOLDER)
    var sorting by rememberSaveable { mutableStateOf(false) }
    // Its own songs in the order chosen, first; then its subfolders' in path order, as Play plays them.
    val sorted = rememberInOrder(folder.songs, sort, ui.settings.library) { it }
    val own = sorted.orEmpty()
    val songs = remember(folder, own) { own + folder.folders.flatMap { it.allSongs } }
    val source = QueueSource(SourceKind.FOLDER, path, folder.name)
    val reduced = LocalReducedMotion.current
    // The strip goes by the folder's own songs, the rows under its subfolders; by the subfolders when it has no songs of its
    // own.
    SongListFrame(ui, songs, source, loaded = sorted != null, index = if (folder.songs.isEmpty()) rememberListIndex(folder.rows, rowKey = { it.folder.path }) { IndexKey.Name(it.names.first()) } else rememberSongIndex(own, sort.key, ui.settings.library), topBar = { under, backdrop ->
        CollectionTopBar(folder.name, under, backdrop, ui, heart = FavouriteCollection(CollectionKind.FOLDER, path), alwaysTitle = true) {
            // Audiobooks: Mark as book and Not a book for the folder's own files ([BookFolderRow]), above Hide folder.
            FolderMenu(folder, onHidden = { nav.back() }, more = if (graph.features.books && folder.songs.isNotEmpty()) ({ close -> BookFolderRow(folder, library, close) }) else null)
        }
    }) { list ->
        item(key = "path", contentType = "path") {
            Text(
                path.split('/').joinToString(" › "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                modifier = rowMotion(reduced).padding(horizontal = ScreenPadding + 4.dp),
            )
        }
        item(key = "header", contentType = "header") {
            Box(rowMotion(reduced)) { ListHeader(songs.size, pluralStringResource(Res.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, onAddAll = list::addAll, sort = sortChip(sort, stringResource(Res.string.lib_sort_file_name)), onSort = { sorting = true }) }
        }
        folderRows(folder.rows, reduced)
        songRows(list, own)
    }
    if (sorting) ListSortSheet(SongList.FOLDER, sort, stringResource(Res.string.lib_sort_file_name), onSort) { sorting = false }
}

/** A genre (when the Genres tab is on): its songs. */
@Composable
fun GenrePage(ui: LibraryUi, library: Library, name: String) {
    val genre = library.genre(name) ?: return MissingPage(ui)
    val (sort, onSort) = rememberListSort(ui, SongList.GENRE)
    var sorting by rememberSaveable { mutableStateOf(false) }
    val sorted = rememberInOrder(genre.songs, sort, ui.settings.library) { it }
    val songs = sorted.orEmpty()
    val reduced = LocalReducedMotion.current
    SongListFrame(ui, songs, QueueSource(SourceKind.GENRE, name, name), loaded = sorted != null, index = rememberSongIndex(songs, sort.key, ui.settings.library), topBar = { under, backdrop ->
        CollectionTopBar(name, under, backdrop, ui, alwaysTitle = true)
    }) { list ->
        item(key = "header", contentType = "header") {
            Box(rowMotion(reduced)) { ListHeader(songs.size, pluralStringResource(Res.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, onAddAll = list::addAll, sort = sortChip(sort, stringResource(Res.string.lib_sort_title)), onSort = { sorting = true }) }
        }
        songRows(list)
    }
    if (sorting) ListSortSheet(SongList.GENRE, sort, stringResource(Res.string.lib_sort_title), onSort) { sorting = false }
}

/** "Unknown album": the songs without an album tag. */
@Composable
fun UnknownAlbumPage(ui: LibraryUi, library: Library) {
    val title = stringResource(Res.string.lib_unknown_album)
    val (sort, onSort) = rememberListSort(ui, SongList.UNKNOWN_ALBUM)
    var sorting by rememberSaveable { mutableStateOf(false) }
    val sorted = rememberInOrder(library.unknownAlbum, sort, ui.settings.library) { it }
    val songs = sorted.orEmpty()
    val reduced = LocalReducedMotion.current
    SongListFrame(ui, songs, QueueSource(SourceKind.ALBUM, "", title), loaded = sorted != null, index = rememberSongIndex(songs, sort.key, ui.settings.library), topBar = { under, backdrop ->
        CollectionTopBar(title, under, backdrop, ui, alwaysTitle = true)
    }) { list ->
        item(key = "header", contentType = "header") {
            Box(rowMotion(reduced)) { ListHeader(songs.size, pluralStringResource(Res.plurals.lib_noun_songs, songs.size), list::shuffle, { list.play() }, onAddAll = list::addAll, sort = sortChip(sort, stringResource(Res.string.lib_sort_title)), onSort = { sorting = true }) }
        }
        songRows(list)
    }
    if (sorting) ListSortSheet(SongList.UNKNOWN_ALBUM, sort, stringResource(Res.string.lib_sort_title), onSort) { sorting = false }
}

/** The side of a hero's art. */
val HERO = 200.dp

/** The hero's glow (.abg), none on Android 11: 312 dp tall, its blurred cover at 150% and 62%; the page's top bar it starts under. */
private val GLOW_HEIGHT = 312.dp
private const val GLOW_SCALE = 1.5f
private const val GLOW_ALPHA = 0.62f
private val HERO_BAR = 64.dp

/** A hero's line of facts (.hmeta): 13.5/19. */
private val HeroMeta = body(13.5f, 19)
private val AVATAR = 104.dp
private val ALBUM_CARD = 112.dp

/** The art at the head of an album's or an artist's "⋯", as the song sheet's. */
private val MENU_ART = 72.dp
