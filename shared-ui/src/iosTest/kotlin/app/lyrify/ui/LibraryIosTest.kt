package app.lyrify.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.library.CollectionKind
import app.lyrify.library.FavouriteCollection
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.NoPlayback
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.ListSort
import app.lyrify.settings.LyricsFilter
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import app.lyrify.settings.SongList
import app.lyrify.settings.SortAlbums
import app.lyrify.settings.SortArtists
import app.lyrify.settings.SortSongs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock

/** The Library's shared screens on the iPhone (U4b). */
@OptIn(ExperimentalTestApi::class)
class LibraryIosTest {
    private val own = OwnSettings(library = true)

    /** For what reads Huddle or the Camp (Library's friends row, a folder's menu): the iPhone's own takes its host from KJB's Info.plist. */
    private val offline = OfflineGraph()

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() {
        offline.close()
        own.close()
    }

    @Test
    fun splitArtistsShowsItsSeparatorsAndRemovesOne() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(
                LocalToasts provides rememberToastState(null),
                LocalUiGraph provides IosUiGraph,
                LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                LocalLedger provides remember { mutableStateOf(LedgerState()) },
            ) {
                LyrifyTheme { SplitArtistsPage() }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Remove feat.").fetchSemanticsNodes().size == 1 }
        onNodeWithText("On each artist's page").assertExists()
        onNodeWithContentDescription("Remove feat.").performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Remove feat.").fetchSemanticsNodes().isEmpty() }
        onNodeWithContentDescription("Remove ft.").assertExists()
        // The names never split, last on the page, with the merge icon.
        onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        waitForIdle()
        onNodeWithContentDescription("Remove AC/DC").assertExists()
    }

    @Test
    fun aSongOfTwoArtistsAsksWhichPageToOpen() = runComposeUiTest {
        val opened = mutableListOf<String>()
        setContent {
            LyrifyTheme { ArtistLink(listOf("Wren", "Kit"), { opened += it }) { go -> Text("Wren feat. Kit", Modifier.clickable { go?.invoke() }) } }
        }
        onNodeWithText("Wren feat. Kit").performClick()
        waitForIdle()
        onNodeWithText("Kit").performClick()
        waitForIdle()
        assertEquals(listOf("Kit"), opened)
    }

    @Test
    fun aSongActionSaysWhatItDidAndItsUndoTakesItBack() = runComposeUiTest {
        val actions = SongActions(NoPlayback, IosUiGraph.playlists)
        val songs = List(3) { SongRef("Music/Night Ferry/Song $it.mp3") }
        lateinit var toasts: ToastState
        lateinit var scope: CoroutineScope
        setContent {
            toasts = rememberToastState(null)
            scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides IosUiGraph) { LyrifyTheme { ToastSlot() } }
        }
        runOnIdle { scope.launch { toasts.say(actions.newPlaylist("Kit's list", songs)) } }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Added 3 songs to Kit's list").fetchSemanticsNodes().size == 1 }
        assertEquals(songs, runBlocking { IosUiGraph.playlists.state.first() }.playlists.single().songs)
        runOnIdle { scope.launch { toasts.say(actions.hide(songs, IosUiGraph.settings)) } }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("3 songs hidden").fetchSemanticsNodes().size == 1 }
        assertEquals(songs, stored().hiddenSongs)
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 10_000) { stored().hiddenSongs.isEmpty() }
    }

    @Test
    fun aDoubleTapOnAnAlbumKeepsItAsAFavouriteUntilItsUndo() = runComposeUiTest {
        val album = FavouriteCollection(CollectionKind.ALBUM, "low-harbour")
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                LyrifyTheme {
                    Column(Modifier.doubleTapHost(rememberDoubleTaps())) {
                        NavRow("Low Harbour", "Wren", favourite = FavouriteTarget.album(album.key), lead = {}) {}
                        Spacer(Modifier.height(200.dp))
                        ToastSlot()
                    }
                }
            }
        }
        fun kept() = runBlocking { IosUiGraph.playlists.state.first().favouriteCollections }
        onNodeWithContentDescription("Low Harbour, Wren").performTouchInput { doubleClick() }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Added to Favourites").fetchSemanticsNodes().size == 1 }
        assertEquals(listOf(album), kept())
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 10_000) { kept().isEmpty() }
    }

    @Test
    fun aSongsHeartIsStillOnWhenKjbStartsAgainAndTurnsOff() {
        val tide = SongRef("kjb-docs:/Low Harbour/tide.mp3")
        fun tapHeart(on: Boolean) = runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                    val (favourite, tap) = rememberHeart(tide)
                    LyrifyTheme { Text(if (favourite) "On" else "Off", Modifier.clickable(onClick = tap)) }
                }
            }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(if (on) "Off" else "On").fetchSemanticsNodes().size == 1 }
            onNodeWithText(if (on) "Off" else "On").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(if (on) "On" else "Off").fetchSemanticsNodes().size == 1 }
        }
        tapHeart(on = true)
        own.start()
        assertEquals(listOf(tide), runBlocking { IosUiGraph.favourites.songs.first() })
        tapHeart(on = false)
        own.start()
        assertEquals(emptyList(), runBlocking { IosUiGraph.favourites.songs.first() })
    }

    @Test
    fun foldersToSkipListsASkippedFolderAndItsSwitchTakesItOut() {
        own.start("""{"library":{"foldersToSkip":["Music/Night Ferry"]}}""")
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(
                    LocalToasts provides rememberToastState(null),
                    LocalUiGraph provides IosUiGraph,
                    LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                    LocalLedger provides remember { mutableStateOf(LedgerState()) },
                ) {
                    LyrifyTheme { FoldersToSkipPage() }
                }
            }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Music/Night Ferry").fetchSemanticsNodes().size == 1 }
            onNodeWithText("0 songs").assertExists()
            onNodeWithText("Music/Night Ferry").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Music/Night Ferry").fetchSemanticsNodes().isEmpty() }
            assertEquals(emptyList(), stored().foldersToSkip)
        }
    }

    @Test
    fun theSongPickerListsTheLibrarysSongsAndATapPicksTheFile() = runComposeUiTest {
        val songs = listOf("One" to "Wren", "Two" to "Auk").map { (folder, artist) ->
            Song(SongRef("Music/$folder/tide.mp3"), "Made-up Tide", artist, null, null, 300_000, null, null, null, null, "Music/$folder/", null, null, 4_000_000, "audio/mpeg")
        }
        val graph = object : UiGraph by IosUiGraph {
            override val library = MutableStateFlow(LibraryState.Ready(Library.of(songs, Settings())))
        }
        val picked = mutableListOf<String>()
        coverPort = IosCovers
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                LyrifyTheme { SongPickerScreen(LedgerState(), onDismiss = {}) { picked += it.path } }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("2 songs").fetchSemanticsNodes().size == 1 }
        onNodeWithContentDescription("Made-up Tide, Auk, 5 minutes").performClick()
        waitForIdle()
        assertEquals(listOf("Music/Two/tide.mp3"), picked)
    }

    @Test
    fun theSongPickerSaysWhenTheLibraryCantBeRead() = runComposeUiTest {
        val graph = object : UiGraph by IosUiGraph {
            override val library = MutableStateFlow(LibraryState.Unreadable)
        }
        coverPort = IosCovers
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                LyrifyTheme { SongPickerScreen(LedgerState(), onDismiss = {}) {} }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Can't read your songs").fetchSemanticsNodes().size == 1 }
    }

    @Test
    fun aHandleDraggedPastARowStoresTheNewOrder() = runComposeUiTest {
        val songs = listOf("Paper Lantern", "Tide Bell", "Low Water").map { title ->
            Song(SongRef("Music/$title.mp3"), title, "Kit", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        }
        val stored = mutableListOf<List<SongRef>>()
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme {
                    val rows = rememberLazyListState()
                    val entries = remember { OrderedEntries().apply { of(songs.map { it.ref }) } }
                    val reorder = rememberSongReorder(rows, entries, { songs.indices.toList() }) { order ->
                        stored += order
                        null
                    }
                    LazyColumn(state = rows) {
                        items(reorder.shown(songs), key = { songs[it].path }) { at ->
                            Box(Modifier.height(64.dp)) { DragHandle(reorder, songs, at, songs[at].path) { with(density) { 64.dp.toPx() } } }
                        }
                    }
                }
            }
        }
        onAllNodesWithTag(HANDLE_TAG, useUnmergedTree = true)[0].performTouchInput {
            down(center)
            repeat(12) { moveBy(Offset(0f, 64.dp.toPx() / 10)) }
            up()
        }
        waitUntil(timeoutMillis = 10_000) { stored.isNotEmpty() }
        assertEquals(listOf(listOf(songs[1], songs[0], songs[2]).map { it.ref }), stored)
    }

    @Test
    fun theStripJumpsToALettersFirstRowWhileTheIndexOfRowsJustAddedIsWorkedOut() = runComposeUiTest {
        val all = ('A'..'Z').flatMap { letter -> List(12) { "$letter made-up song ${it + 1}" } }
        var names by mutableStateOf(all.filter { it < "N" })
        val state = LazyListState()
        val held = CompletableDeferred<Unit>()
        setContent {
            LyrifyTheme {
                val shown = names
                val index = rememberListIndex(shown, rowKey = { it }) {
                    if (shown.size == all.size) runBlocking { held.await() }
                    IndexKey.Name(it)
                }
                IndexedList(index, state, PaddingValues()) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) { items(shown, key = { it }) { Text(it, Modifier.height(64.dp)) } }
                }
            }
        }
        try {
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Jump to a letter").fetchSemanticsNodes().size == 1 }
            names = all
            waitForIdle()
            assertEquals(all.size, state.layoutInfo.totalItemsCount)
            // "#" is the first stop, so F is the seventh.
            onNodeWithContentDescription("Jump to a letter").performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
            waitForIdle()
            assertEquals("F made-up song 1", state.layoutInfo.visibleItemsInfo.first().key)
            assertEquals("F", onNodeWithContentDescription("Jump to a letter").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
            // Among the rows just added, the last letter it knows.
            state.requestScrollToItem(200)
            waitForIdle()
            assertEquals("M", onNodeWithContentDescription("Jump to a letter").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        } finally {
            held.complete(Unit)
        }
    }

    @Test
    fun theSortSheetNamesItsOwnOrderAndTurnsAKeyRound() = runComposeUiTest {
        var sort by mutableStateOf(ListSort.OWN)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                LyrifyTheme { ListSortSheet(SongList.PLAYLIST, sort, "Custom order", onSort = { sort = it(sort) }, onDismiss = {}) }
            }
        }
        onNodeWithText("Custom order").assertExists()
        onNodeWithText("Play count").assertDoesNotExist()
        onNodeWithText("Date added").performClick()
        waitForIdle()
        onNodeWithText("Oldest first").performClick()
        waitForIdle()
        assertEquals(ListSort(SortSongs.RECENTLY_ADDED, reversed = true), sort)
    }

    @Test
    fun aSongsRowSaysItsLyricsAndLengthAndThatItIsAFavouriteAndATapOnMoreOpensItsMenu() = runComposeUiTest {
        val song = Song(SongRef("Music/tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        val entry = LedgerEntry("Music/tide.mp3", "Made-up Tide", "Wren", durationMs = 200_000, status = LyricsStatus.SYNCED, updatedAt = 0)
        var menus = 0
        var playlists by mutableStateOf(PlaylistsState())
        coverPort = IosCovers
        setContent {
            val ledger = remember { mutableStateOf(LedgerState(entries = mapOf(entry.path to entry))) }
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph, LocalLedger provides ledger) {
                LyrifyTheme {
                    val ui = remember(playlists) { LibraryUi(LibraryState.Loading, Settings(), playlists, ledger) }
                    SongRow(song, ui, selecting = false, selected = false, onTap = {}, onLongPress = null, onMore = { menus++ })
                }
            }
        }
        onNodeWithContentDescription("Made-up Tide, Wren, Synced lyrics, 3 minutes 20 seconds").assertExists()
        onNodeWithContentDescription("More for Made-up Tide").performClick()
        waitForIdle()
        assertEquals(1, menus)
        runOnIdle { playlists = PlaylistsState(favouriteSongs = listOf(song.ref)) }
        waitForIdle()
        onNodeWithContentDescription("Made-up Tide, Wren, Synced lyrics, Favourite, 3 minutes 20 seconds").assertExists()
    }

    @Test
    fun aPageOfSongsHasTheWaysToItsSheets() = runComposeUiTest {
        val song = Song(SongRef("Music/tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        coverPort = IosCovers
        setContent {
            val ledger = remember { mutableStateOf(LedgerState()) }
            CompositionLocalProvider(
                LocalToasts provides rememberToastState(null),
                LocalUiGraph provides offline,
                LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                LocalLedger provides ledger,
            ) {
                LyrifyTheme {
                    val ui = remember { LibraryUi(LibraryState.Ready(Library.of(listOf(song), Settings())), Settings(), PlaylistsState(), ledger) }
                    SongListFrame(ui, listOf(song), QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> Text("Songs") }) { list ->
                        item { ListHeader(1, "song", list::shuffle, { list.play() }, onAddAll = list::addAll) }
                        songRows(list)
                    }
                }
            }
        }
        onNodeWithText("Songs").assertExists()
        onNodeWithContentDescription("Made-up Tide, Wren, 3 minutes 20 seconds").assertExists()
        assertEquals(1, onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).fetchSemanticsNodes().size)
        onNodeWithContentDescription("1 song").assertExists()
        assertEquals(1, onAllNodesWithContentDescription("Add all 1 song").fetchSemanticsNodes().size)
        onNodeWithContentDescription("More for Made-up Tide").performClick()
        waitUntil("the song's sheet opens", 10_000) { onAllNodesWithText("Song info").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun libraryAndPlaylistsShowTheirSongsAndOnlyTheListsTheIPhoneKeeps() = runComposeUiTest {
        val song = Song(SongRef("Music/tide.mp3"), "Made-up Tide", "Wren", "Low Harbour", null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        val graph = object : UiGraph by offline {
            override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(song), Settings())))
        }
        var playlists by mutableStateOf(false)
        coverPort = IosCovers
        setContent {
            val ledger = remember { mutableStateOf(LedgerState()) }
            CompositionLocalProvider(
                LocalToasts provides rememberToastState(null),
                LocalUiGraph provides graph,
                LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                LocalLedger provides ledger,
            ) {
                LyrifyTheme { if (playlists) PlaylistsPage() else LibraryPage() }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Made-up Tide, Wren, 3 minutes 20 seconds").fetchSemanticsNodes().isNotEmpty() }
        // Library's pager also places Playlists beside Songs, off the screen, with a heading of the same words.
        assertEquals(0, onAllNodes(hasText("Built for you") and SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }).fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithText("Books").fetchSemanticsNodes().size)
        playlists = true
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("2 playlists").fetchSemanticsNodes().isNotEmpty() }
        // Changed on purpose (U3h): Queues is there with the player.
        listOf("Queues", "Favourites", "Recently added").forEach { list -> assertEquals(1, onAllNodesWithContentDescription(list, substring = true).fetchSemanticsNodes().size, list) }
        listOf("Weekly mix", "On Repeat", "Most played", "Recently played", "Not played").forEach { list ->
            assertEquals(0, onAllNodesWithContentDescription(list, substring = true).fetchSemanticsNodes().size, list)
        }
        assertEquals(1, onAllNodesWithContentDescription("New playlist").fetchSemanticsNodes().size)
        assertEquals(1, onAllNodesWithContentDescription("More options").fetchSemanticsNodes().size)
    }

    @Test
    fun theAlbumsAndArtistsTabsShowTheirListsAndNoSortByPlays() = runComposeUiTest {
        val song = Song(SongRef("Music/tide.mp3"), "Made-up Tide", "Wren", "Low Harbour", null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        val made = Library.of(listOf(song), Settings())
        // Sorted by plays, as a backup of a phone that keeps them brings.
        own.start(SettingsJson.encode(Settings(library = LibrarySettings(albumSort = SortAlbums.PLAY_COUNT, albumReversed = true, artistSort = SortArtists.LAST_PLAYED, artistReversed = true))))
        val graph = object : UiGraph by offline {
            override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(made))
        }
        var artists by mutableStateOf(false)
        coverPort = IosCovers
        setContent {
            val ledger = remember { mutableStateOf(LedgerState()) }
            CompositionLocalProvider(
                LocalToasts provides rememberToastState(null),
                LocalUiGraph provides graph,
                LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                LocalLedger provides ledger,
            ) {
                LyrifyTheme {
                    val ui = rememberLibraryUi()
                    val head = remember { LibraryHead(LibraryTab.SONGS, recap = null, friends = false, huddle = mutableStateOf(null), inbox = mutableStateOf(null)) }
                    when {
                        ui == null -> Unit
                        artists -> ArtistsTab(ui, made, head, PaddingValues(), reselect = 0)
                        else -> AlbumsTab(ui, made, head, PaddingValues(), reselect = 0)
                    }
                }
            }
        }
        listOf(Triple(false, "Low Harbour, Wren", "Sort by Title"), Triple(true, "Wren, 1 album · 1 song", "Sort by Name")).forEach { (tab, row, chip) ->
            artists = tab
            // The placed one: the header measures its chip with its word and without.
            val placed = hasContentDescription(chip) and SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }
            waitUntil(timeoutMillis = 10_000) { onAllNodes(placed).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(row).assertExists()
            onNode(placed).performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Date added").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, onAllNodesWithText("Play count").fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithText("Last played").fetchSemanticsNodes().size)
        }
    }

    @Test
    fun everyCollectionsPageShowsItsSongsAndOnlyTheRowsTheIPhoneHas() = runComposeUiTest {
        val song = Song(SongRef("Music/tide.mp3"), "Made-up Tide", "Wren", "Low Harbour", null, 200_000, null, null, null, "Shanty", "Music/", Clock.System.now().toEpochMilliseconds(), null, 4_000_000, "audio/mpeg")
        val made = Library.of(listOf(song, song.copy(ref = SongRef("Music/loose.mp3"), title = "Loose Tide", album = null, genre = null)), Settings())
        val graph = object : UiGraph by offline {
            override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(made))
            override val playlists = object : PlaylistStore by IosUiGraph.playlists {
                override val state = MutableStateFlow(PlaylistsState(playlists = listOf(Playlist("p1", "Low Road", listOf(song.ref), createdAt = 1)), favouriteSongs = listOf(song.ref)))
            }
        }
        var page by mutableStateOf<Page.CollectionPages>(Page.Album(made.albums.single().key))
        coverPort = IosCovers
        setContent {
            val ledger = remember { mutableStateOf(LedgerState()) }
            CompositionLocalProvider(
                LocalToasts provides rememberToastState(null),
                LocalUiGraph provides graph,
                LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                LocalLedger provides ledger,
            ) {
                LyrifyTheme { CollectionPage(page) }
            }
        }
        fun scrollTo(title: String) {
            // The list has nothing to scroll to until its songs are in order (rememberInOrder, off the main thread).
            waitUntil(timeoutMillis = 10_000) { onAllNodes(hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().isNotEmpty() }
            // The page's list, its first scrollable: an artist's row of albums is another, inside it.
            onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasContentDescription("$title, Wren", substring = true))
        }
        val rows = listOf("Play next", "Add to…", "Shuffle", "Send to a friend", "Go to artist", "Covers & tags", "Edit album", "Rename artist", "Merge with…", "Mark as book", "Hide folder", "Rename", "Export", "Delete playlist", "More like this")
        // Changed on purpose (sendSongs on): an album and a playlist go to a friend.
        listOf(
            Triple(Page.Album(made.albums.single().key), "More for this album", listOf("Play next", "Add to…", "Shuffle", "Send to a friend", "Go to artist")),
            Triple(Page.Artist("Wren"), "More for this artist", listOf("Play next", "Add to…", "Shuffle")),
            Triple(Page.Playlist("p1"), "More for this playlist", listOf("Send to a friend", "Rename", "Delete playlist")),
            // Changed on purpose (U3h): Mark as book came with the books. Changed on purpose (U4e): with Settings to take it back in, a folder has Hide folder.
            Triple(Page.Folder("Music"), "More for this folder", listOf("Mark as book", "Hide folder")),
        ).forEach { (shown, more, has) ->
            page = shown
            waitUntil("the button $more", 10_000) { onAllNodesWithContentDescription(more).fetchSemanticsNodes().isNotEmpty() }
            scrollTo("Made-up Tide")
            onNodeWithContentDescription(more).performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(has.first()).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(has, rows.filter { onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }, more)
        }
        listOf(BuiltInList.FAVOURITES to "Favourites", BuiltInList.RECENTLY_ADDED to "Recently added").forEach { (list, title) ->
            page = Page.BuiltIn(list)
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() && onAllNodesWithContentDescription("Made-up Tide, Wren", substring = true).fetchSemanticsNodes().isNotEmpty() }
        }
        listOf(Triple(Page.Genre("Shanty"), "Shanty", "Made-up Tide"), Triple(Page.UnknownAlbum, "Unknown album", "Loose Tide")).forEach { (shown, name, title) ->
            page = shown
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
            scrollTo(title)
        }
        page = Page.Album("gone")
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("It was moved, renamed or deleted.").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun theTabsRowsAndHeadingsSayTheirWords() = runComposeUiTest {
        val song = Song(SongRef("Music/tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        val library = Library.of(listOf(song), Settings())
        setContent {
            CompositionLocalProvider(
                LocalToasts provides rememberToastState(null),
                LocalUiGraph provides offline,
                LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                LocalLedger provides remember { mutableStateOf(LedgerState()) },
            ) {
                LyrifyTheme {
                    LazyColumn {
                        item { Text(songsOrder(LibrarySettings(songSort = SortSongs.YEAR, songReversed = true, songFilter = LyricsFilter.PLAIN))) }
                        item { Text(sectionWords(ListSection.Added(AddedWhen.THIS_MONTH))) }
                        item { Text(artistLine(library.artists.single())) }
                        item { BuiltInRow(BuiltInList.RECENTLY_ADDED, 2) }
                        folderRows(library.root.rows, reduced = true)
                    }
                }
            }
        }
        onNodeWithText("Year · Oldest first · Plain").assertExists()
        onNodeWithText("This month").assertExists()
        onNodeWithText("0 albums · 1 song").assertExists()
        onNodeWithContentDescription("Recently added, 2 songs").assertExists()
        onNodeWithContentDescription("Music, 1 song").assertExists()
    }

    private fun stored() = runBlocking { IosUiGraph.settings.settings.first().library }
}
