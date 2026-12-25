package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.LinkAnnotation
import app.lyrify.books.Book
import app.lyrify.books.BookKind
import app.lyrify.books.BookNow
import app.lyrify.books.Chapter
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.albumKey
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.Repeat
import app.lyrify.player.SongsTabSource
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The player's title, its links and its glow on the iPhone (U3c). The cover's swipe reads the Camp, which the iPhone's
 * graph has from U2h on; its smoke test comes with it.
 */
@OptIn(ExperimentalTestApi::class)
class PlayerCoverIosTest {
    private val song = Song(
        SongRef("Music/Wren - Paper Lantern.flac"), "Paper Lantern", "Wren", "Harbour Glass", null, 200_000, null, null, null, null,
        "Music/", null, null, 4_000_000, "audio/flac",
    )
    private val nav = Navigator(NavState.start(DockTab.LIBRARY))
    private var shown by mutableStateOf<Song?>(song)
    private var book by mutableStateOf<BookNow?>(null)
    private var chapters = 0
    private var ground = Color.Unspecified

    @BeforeTest
    fun covers() {
        coverPort = IosCovers
    }

    private fun ComposeUiTest.showTitle() = setContent {
        val item = QueueItem(1, song.ref)
        val queue = Queue("q1", SongsTabSource, listOf(item))
        val ui = PlayerUi(QueueBook(listOf(queue), "q1"), queue, item, shown, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = Library.of(listOf(song), Settings()))
        CompositionLocalProvider(LocalNavigator provides nav) {
            LyrifyTheme {
                ground = MaterialTheme.colorScheme.background
                Box(Modifier.fillMaxSize().background(ground)) {
                    Backdrop(song.path, null)
                    Column { TitleAndLinks(ui, LibrarySettings(), book, onChapters = { chapters++ }) }
                }
            }
        }
    }

    private fun ComposeUiTest.tapLink(tag: String) {
        onNodeWithText("Wren · Harbour Glass").performFirstLinkClick { (it.item as? LinkAnnotation.Clickable)?.tag == tag }
        waitForIdle()
    }

    @Test
    fun theCoverGlowsBehindTheTitleAndIsGoneFurtherDownThePage() = runComposeUiTest {
        appCovers = object : CoverPort {
            override val versions = MutableStateFlow(emptyMap<String, Int>())

            @Composable
            override fun Cover(model: Any, at: CoverAt, modifier: Modifier) = Box(modifier.background(if (at == CoverAt.BACKDROP && model == SongArt(song.path)) Color.Red else Color.Green))

            @Composable
            override fun backdropReady(art: SongArt) = false

            @Composable
            override fun ReadAhead(covers: List<SongArt>, playerPx: Int, barPx: Int) = Unit
        }
        try {
            showTitle()
            val page = onRoot().captureToImage().toPixelMap()
            val glow = page[page.width / 4, page.height / 4]
            assertTrue(glow.red > glow.green + 0.2f, "the glow is $glow")
            val below = page[page.width / 4, page.height * 9 / 10]
            val off = maxOf(abs(below.red - ground.red), abs(below.green - ground.green), abs(below.blue - ground.blue))
            assertTrue(off < 0.01f, "below it is $below, the page is $ground")
        } finally {
            appCovers = IosCovers
        }
    }

    @Test
    fun theArtistAndTheAlbumEachOpenTheirPage() = runComposeUiTest {
        showTitle()
        onNodeWithText("Paper Lantern").assertExists()
        tapLink("artist")
        assertEquals(listOf<Page>(Page.Artist("Wren")), nav.state.pages)
        tapLink("album")
        assertEquals(listOf(Page.Artist("Wren"), Page.Album(checkNotNull(albumKey(song)))), nav.state.pages)
    }

    @Test
    fun missingTagsShowTheirPlaceholdersAndASongTheLibraryLacksSaysSo() = runComposeUiTest {
        shown = song.copy(artist = null, album = null)
        showTitle()
        onNodeWithText("No artist · No album").assertExists()
        shown = null
        waitForIdle()
        onNodeWithText("Wren - Paper Lantern.flac").assertExists()
        onNodeWithText("Not on your phone").assertExists()
    }

    @Test
    fun aBookShowsItsChapterAndItsLineOpensTheChapters() = runComposeUiTest {
        book = BookNow(
            Book("b1", BookKind.SINGLE, "Lantern Keeper", "Kit", listOf(song)), partIndex = 0,
            listOf(Chapter(0, 100_000, "The harbour"), Chapter(100_000, 200_000, null)), chapter = 1, bookMs = 100_000,
        )
        showTitle()
        onNodeWithText("Chapter 2").assertExists()
        onNodeWithText("Kit").assertExists()
        onNodeWithText("Chapter 2 of 2").performClick()
        waitForIdle()
        assertEquals(1, chapters)
        book = book?.copy(chapter = 0)
        waitForIdle()
        onNodeWithText("The harbour").assertExists()
        onNodeWithText("Chapter 1 of 2").assertExists()
    }
}
