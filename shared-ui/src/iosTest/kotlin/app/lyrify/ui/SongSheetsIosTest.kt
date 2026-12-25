package app.lyrify.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.data.LedgerState
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.Settings
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import platform.Foundation.NSURL
import platform.UIKit.UIModalPresentationPopover
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIAccessibilityTraitButton
import platform.UIKit.UIColor
import platform.UIKit.UIControl
import platform.UIKit.accessibilityTraits
import platform.UIKit.isAccessibilityElement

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

    private fun ComposeUiTest.show(graph: UiGraph = IosUiGraph, content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) { LyrifyTheme(content = content) }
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
    fun playOnIsTheSystemsOwnButtonAndNothingBesideIt() = runComposeUiTest {
        // Compose's tests have no place for a UIView, so words stand for Apple's button in the menu.
        val graph = object : UiGraph by IosUiGraph {
            override val outputButton: @Composable (Modifier, Color) -> Unit = { modifier, _ -> Text("AirPlay", modifier) }
        }
        val rows = mutableListOf<SheetRow>()
        show(graph) {
            SongMenuSheet(lantern, "Paper Lantern", emptyList(), listOf(SheetRow.PLAY_ON).filter(graph.features::offers), onArtist = {}, onAlbum = null, onShareLyrics = null, onDismiss = {}) { rows += it }
        }
        onNodeWithText("AirPlay").performClick()
        assertEquals(emptyList(), rows)
        onNodeWithText("Play on").assertDoesNotExist()
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun applesButtonIsOneButtonAndEveryPlaceOnTheTileIsIt() {
        val asked = routeButton()
        assertTrue(asked.isAccessibilityElement)
        assertEquals(UIAccessibilityTraitButton, asked.accessibilityTraits)
        assertEquals(UIColor.clearColor, asked.tintColor)
        assertEquals(UIColor.clearColor, asked.activeTintColor)
        // Half a row beside Bookmarks, the whole row alone, and half a row of large text.
        val wrong = listOf(180.0 to 52.0, 353.0 to 52.0, 170.0 to 120.0).flatMap { (width, height) ->
            val button = routeButton()
            button.setFrame(CGRectMake(0.0, 0.0, width, height))
            button.layoutIfNeeded()
            listOf(width / 2 to height / 2, 1.0 to 1.0, width - 1 to 1.0, 1.0 to height - 1, width - 1 to height - 1).mapNotNull { (x, y) ->
                val hit = button.hitTest(CGPointMake(x, y), withEvent = null)
                val control = hit is UIControl && hit != button && hit.isDescendantOfView(button)
                println("PLAY ON: $width x $height at $x, $y: $hit, a control inside: $control")
                "$width x $height at $x, $y".takeUnless { control }
            }
        }
        assertEquals(emptyList(), wrong, "places where a tap is not on Apple's own control")
    }

    @Test
    fun theIphonesOwnGraphOffersPlayOnWithTheSystemsButton() {
        val graph: UiGraph = IosUiGraph
        assertTrue(graph.features.offers(SheetRow.PLAY_ON))
        assertNotNull(graph.outputButton, "without it the row asks playOn, which opens nothing here")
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

    @Test
    fun sharedSongsGoAsTheirFilesAndOneGoneMeanwhileStopsThemAll() = runBlocking {
        val own = OwnSettings()
        val songs = own.folder / "Documents"
        own.start()
        try {
            IosLibraryGraph.close()
            val source = IosLibraryGraph.graph { songs }.source
            val names = listOf("Harbour Glass/01 Paper Lantern.m4a", "Low Water #2 50%?.mp3")
            names.forEach { name ->
                val file = songs / name
                FileSystem.SYSTEM.createDirectories(checkNotNull(file.parent))
                FileSystem.SYSTEM.write(file) { writeUtf8("made-up song") }
            }
            val both = names.map { lantern.copy(ref = SongRef("kjb-docs:/$it")) }
            val opened = mutableListOf<List<NSURL>>()
            assertEquals(Shared.Opened, shareSongFiles(both, source::fileOf) { opened.add(it) })
            assertEquals(names.map { FileSystem.SYSTEM.canonicalize(songs / it).toString() }, opened.single().map { it.path })
            assertTrue(opened.single().all { it.fileURL })
            assertEquals(Shared.Failed(2), shareSongFiles(both, source::fileOf) { false })
            // From here on through the graph's own share sheet, which must refuse before it asks for the window a test binary has none of.
            val sheet = IosUiGraph.shareSheet
            FileSystem.SYSTEM.delete(songs / names[0])
            assertEquals(Shared.NotFound(1), sheet.shareSongs(both, Song::title))
            assertEquals(Shared.Failed(0), sheet.shareSongs(emptyList(), Song::title))
            assertEquals(Shared.TooMany, sheet.shareSongs(List(SHARE_SONGS_MAX + 1) { both[1] }, Song::title))
        } finally {
            IosLibraryGraph.close()
            own.close()
        }
    }

    @Test
    fun theShareSheetHasAPlaceToStandWhereIosShowsItAsAPopover() {
        val top = UIViewController()
        // A plain controller for the share sheet: a real UIActivityViewController has no place in a test binary with no app.
        val sheet = UIViewController().apply { modalPresentationStyle = UIModalPresentationPopover }
        val popover = assertNotNull(shareSheetOn(top, sheet).popoverPresentationController)
        assertEquals(top.view, popover.sourceView)
        assertEquals(0uL, popover.permittedArrowDirections)
    }
}
