package app.lyrify.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.NoPlayback
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.ListSort
import app.lyrify.settings.Settings
import app.lyrify.settings.SongList
import app.lyrify.settings.SortSongs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Library's shared screens on the iPhone (U4b). */
@OptIn(ExperimentalTestApi::class)
class LibraryIosTest {
    private val own = OwnSettings()

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() = own.close()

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
        // No playlist is kept here yet, and an add says so.
        runOnIdle { scope.launch { toasts.say(actions.addToPlaylist(Playlist("p1", "Kit's list", emptyList(), createdAt = 1), songs)) } }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Couldn't save. Try again.").fetchSemanticsNodes().size == 1 }
        runOnIdle { scope.launch { toasts.say(actions.hide(songs, IosUiGraph.settings)) } }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("3 songs hidden").fetchSemanticsNodes().size == 1 }
        assertEquals(songs, stored().hiddenSongs)
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 10_000) { stored().hiddenSongs.isEmpty() }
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
    fun theSongPickerFiltersByGroupAndATapPicks() = runComposeUiTest {
        val tide = LedgerEntry("Music/tide.mp3", "Made-up Tide", "Wren", durationMs = 300_000, status = LyricsStatus.SYNCED, updatedAt = 0)
        val bell = LedgerEntry("Music/bell.mp3", "Tide Bell", null, durationMs = 120_000, status = LyricsStatus.NEEDS_CHECK, updatedAt = 0)
        val picked = mutableListOf<LedgerEntry>()
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                LyrifyTheme { SongPickerScreen(LedgerState(entries = listOf(tide, bell).associateBy { it.path }), onDismiss = {}) { picked += it } }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("2 songs").fetchSemanticsNodes().size == 1 }
        onNodeWithContentDescription("To check, 1 songs").performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("1 song").fetchSemanticsNodes().size == 1 }
        onNodeWithContentDescription("Tide Bell, No artist, To check, 2 minutes").performClick()
        waitForIdle()
        assertEquals(listOf(bell), picked)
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
    fun theSortSheetNamesItsOwnOrderAndTurnsAKeyRound() = runComposeUiTest {
        var sort by mutableStateOf(ListSort.OWN)
        setContent {
            CompositionLocalProvider(LocalUiGraph provides IosUiGraph) {
                LyrifyTheme { ListSortSheet(SongList.PLAYLIST, sort, "Custom order", onSort = { sort = it }, onDismiss = {}) }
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
    fun aSongsRowSaysItsLyricsAndLengthAndATapOnMoreOpensItsMenu() = runComposeUiTest {
        val song = Song(SongRef("Music/tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        val entry = LedgerEntry("Music/tide.mp3", "Made-up Tide", "Wren", durationMs = 200_000, status = LyricsStatus.SYNCED, updatedAt = 0)
        var menus = 0
        coverPort = IosCovers
        setContent {
            val ledger = remember { mutableStateOf(LedgerState(entries = mapOf(entry.path to entry))) }
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph, LocalLedger provides ledger) {
                LyrifyTheme {
                    val ui = remember { LibraryUi(LibraryState.Loading, Settings(), PlaylistsState(), ledger) }
                    SongRow(song, ui, selecting = false, selected = false, onTap = {}, onLongPress = null, onMore = { menus++ })
                }
            }
        }
        onNodeWithContentDescription("Made-up Tide, Wren, Synced lyrics, 3 minutes 20 seconds").assertExists()
        onNodeWithContentDescription("More for Made-up Tide").performClick()
        waitForIdle()
        assertEquals(1, menus)
    }

    @Test
    fun aPageOfSongsShowsItsRowsWithNoWayToTheSheetsItLacks() = runComposeUiTest {
        val song = Song(SongRef("Music/tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        coverPort = IosCovers
        setContent {
            val ledger = remember { mutableStateOf(LedgerState()) }
            CompositionLocalProvider(
                LocalToasts provides rememberToastState(null),
                LocalUiGraph provides IosUiGraph,
                LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                LocalLedger provides ledger,
            ) {
                LyrifyTheme {
                    val ui = remember { LibraryUi(LibraryState.Loading, Settings(), PlaylistsState(), ledger) }
                    SongListFrame(ui, listOf(song), QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> Text("Songs") }) { list -> songRows(list) }
                }
            }
        }
        onNodeWithText("Songs").assertExists()
        onNodeWithContentDescription("Made-up Tide, Wren, 3 minutes 20 seconds").assertExists()
        assertEquals(0, onAllNodesWithContentDescription("More for Made-up Tide").fetchSemanticsNodes().size)
    }

    private fun stored() = runBlocking { IosUiGraph.settings.settings.first().library }
}
