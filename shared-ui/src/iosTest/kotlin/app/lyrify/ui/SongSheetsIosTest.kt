package app.lyrify.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.data.LedgerState
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.Settings
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A song's, an album's and a selection's sheets on the iPhone (U4c): their words, icons and rows, and what each hands back. */
@OptIn(ExperimentalTestApi::class)
class SongSheetsIosTest {
    private val lantern = Song(
        ref = SongRef("Music/Harbour Glass/01 Paper Lantern.m4a"),
        title = "Paper Lantern",
        artist = "Wren",
        album = "Harbour Glass",
        albumArtist = null,
        durationMs = 200_000,
        track = 1,
        disc = 2,
        year = 2026,
        genre = null,
        folder = "Music/Harbour Glass/",
        addedAt = null,
        modifiedAt = null,
        sizeBytes = 4_000_000,
        mimeType = "audio/mp4",
    )
    private val ui = LibraryUi(LibraryState.Ready(Library.of(listOf(lantern), Settings())), Settings(), PlaylistsState(), mutableStateOf(LedgerState()))

    @BeforeTest
    fun covers() {
        coverPort = IosCovers
    }

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) { LyrifyTheme(content = content) }
    }

    @Test
    fun aSongsMenuShowsItsRowsAndHandsBackTheOneTapped() = runComposeUiTest {
        val tapped = mutableListOf<SheetRow>()
        val artists = mutableListOf<String>()
        show {
            SongMenuSheet(
                lantern,
                "Paper Lantern",
                listOf("Wren"),
                sheetRows(SheetPlace.List, album = false, artist = true, coversTags = false),
                onArtist = { artists += it },
                onAlbum = null,
                onShareLyrics = null,
                onDismiss = {},
                ui = ui,
                hasChapters = { it == lantern },
            ) { tapped += it }
        }
        onNodeWithText("Go to").assertExists()
        onNodeWithText("Playback").assertExists()
        onNodeWithText("Wren").performClick()
        onNodeWithText("Add to…").performClick()
        onNodeWithText("Song info").performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf("Wren"), artists)
        assertEquals(listOf(SheetRow.ADD_TO, SheetRow.SONG_INFO), tapped)
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("This looks like a book.").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun withNoOneToReadChaptersAShortSongIsNotSuggestedAsABook() = runComposeUiTest {
        show {
            SongMenuSheet(lantern, "Paper Lantern", emptyList(), listOf(SheetRow.BOOK), onArtist = {}, onAlbum = null, onShareLyrics = null, onDismiss = {}, ui = ui) {}
        }
        onNodeWithText("Mark as book").assertExists()
        onNodeWithText("This looks like a book.").assertDoesNotExist()
    }

    @Test
    fun songInfoWithNoPlaysCountedLeavesTheirTwoLinesOut() = runComposeUiTest {
        val plays = mutableStateOf<PlaysInfo?>(null)
        show { SongInfoSheet(lantern, ui, plays.value, onEditTags = {}, onDismiss = {}) }
        onNodeWithText("1 · Disc 2").assertExists()
        onNodeWithText("Harbour Glass · 2026").assertExists()
        onNodeWithText("M4A · 160 kbps", substring = true).assertExists()
        onNodeWithText("Not looked up yet").assertExists()
        onNodeWithText("Plays").assertDoesNotExist()
        onNodeWithText("Last played").assertDoesNotExist()
        plays.value = PlaysInfo("Played 23 times", "Yesterday")
        waitForIdle()
        onNodeWithText("Played 23 times").assertExists()
        onNodeWithText("Last played").assertExists()
    }

    @Test
    fun anAlbumsMenuTheSelectionsMoreAndTheTrashQuestionSayTheirCounts() = runComposeUiTest {
        val done = mutableListOf<String>()
        val shown = mutableStateOf(0)
        show {
            when (shown.value) {
                0 -> CollectionMenuSheet("Harbour Glass", "Wren", art = { Text("cover") }, albumRows(artistPage = true, coversTags = false), onDismiss = {}) { done += it.name }
                1 -> SelectionMoreSheet(2, onInfo = null, onEditTags = {}, onHide = { done += "hide" }, onTrash = {}, onDismiss = {})
                else -> SongTrashDialog(1, onCancel = {}) { done += "trash" }
            }
        }
        onNodeWithText("Go to artist").performClick()
        shown.value = 1
        waitForIdle()
        onNodeWithText("2 selected").assertExists()
        onNodeWithText("Song info").assertDoesNotExist()
        onNodeWithText("Hide").performClick()
        shown.value = 2
        waitForIdle()
        onNodeWithText("Move 1 song to trash?").assertExists()
        onNodeWithText("Move to trash").performClick()
        waitForIdle()
        assertEquals(listOf("GO_TO_ARTIST", "hide", "trash"), done)
    }
}
