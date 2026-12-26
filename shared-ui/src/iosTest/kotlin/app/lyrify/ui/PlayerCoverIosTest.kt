package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.player_menu_album
import app.lyrify.sharedui.player_menu_artist
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.compose.resources.stringResource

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
    private var room by mutableStateOf(1_000.dp)
    private var still by mutableStateOf(false)
    private var chapters = 0
    private var ground = Color.Unspecified
    private var actionWords = emptyList<String>()

    @BeforeTest
    fun covers() {
        coverPort = IosCovers
    }

    private fun ComposeUiTest.showTitle() = setContent {
        val item = QueueItem(1, song.ref)
        val queue = Queue("q1", SongsTabSource, listOf(item))
        val ui = PlayerUi(QueueBook(listOf(queue), "q1"), queue, item, shown, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = Library.of(listOfNotNull(shown), Settings()))
        CompositionLocalProvider(LocalNavigator provides nav) {
            LyrifyTheme {
                ground = MaterialTheme.colorScheme.background
                actionWords = listOf(stringResource(Res.string.player_menu_artist), stringResource(Res.string.player_menu_album))
                Box(Modifier.fillMaxSize().background(ground)) {
                    Backdrop(song.path, null)
                    CompositionLocalProvider(LocalReducedMotion provides still) {
                        Column(Modifier.width(room)) { TitleAndLinks(ui, LibrarySettings(), book, onChapters = { chapters++ }) }
                    }
                }
            }
        }
    }

    /** What [words]' box shows. */
    private fun ComposeUiTest.drawn(words: String) = onNodeWithText(words).captureToImage().toPixelMap()

    /** How far, in px, [after]'s words sit right of [before]'s: the shift that best lines up their columns' ink. */
    private fun ComposeUiTest.drift(before: PixelMap, after: PixelMap): Int {
        val reach = (30 * density.density).toInt()
        fun ink(frame: PixelMap) = FloatArray(frame.width) { x -> (0 until frame.height).fold(0f) { sum, y -> sum + frame[x, y].run { red + green + blue } } }
        val a = ink(before)
        val b = ink(after)
        return (-reach..reach).minBy { shift -> (reach until a.size - reach).fold(0f) { sum, x -> sum + abs(a[x] - b[x + shift]) } }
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
        val line = onNodeWithText("Wren · Harbour Glass")
        line.performTouchInput { click(centerLeft + Offset(8 * density, 0f)) }
        waitForIdle()
        assertEquals(listOf<Page>(Page.Artist("Wren")), nav.state.pages)
        line.performTouchInput { click(centerRight - Offset(8 * density, 0f)) }
        waitForIdle()
        assertEquals(listOf(Page.Artist("Wren"), Page.Album(checkNotNull(albumKey(song)))), nav.state.pages)
    }

    @Test
    fun voiceOverHasTheArtistLineWholeAndOnceWithAnActionThatOpensEachNamesPage() = runComposeUiTest {
        // A self-titled album: the two actions must not sound the same.
        val titled = song.copy(artist = "Harbour Glass", album = "Harbour Glass")
        shown = titled
        room = 100.dp
        showTitle()
        val said = onNodeWithText("Harbour Glass · Harbour Glass").fetchSemanticsNode().config
        assertEquals(listOf("Harbour Glass · Harbour Glass"), said[SemanticsProperties.Text].map { it.text })
        val actions = said.getOrElse(SemanticsActions.CustomActions) { emptyList() }
        assertEquals(actionWords, actions.map { it.label }, "an action for each name")
        runOnIdle { actions.forEach { it.action() } }
        assertEquals(listOf(Page.Artist("Harbour Glass"), Page.Album(checkNotNull(albumKey(titled)))), nav.state.pages)
    }

    @Test
    fun aLongTitleAndItsArtistLineScrollTheWayTheirWordsReadAndHoldStillWithReduceMotion() = runComposeUiTest(effectContext = object : MotionDurationScale { override val scaleFactor = 3f }) {
        mainClock.autoAdvance = false
        room = 312.dp
        showTitle()
        for ((long, way) in listOf(
            song.copy(title = "A Made-up Song Whose Title Runs On and On Past Its Room", artist = "The Made-up Orchestra of Very Long Names", album = "An Album") to -1,
            song.copy(title = "أغنية من تأليفنا عن أجراس الميناء تحت قمر نحاسي في ليلة صيفية طويلة", artist = "فرقة الأسماء الطويلة جدا من المدينة القديمة على شاطئ البحر", album = "ألبوم البحر") to 1,
        )) {
            for (reduced in listOf(true, false)) {
                shown = long
                still = reduced
                waitForIdle()
                mainClock.advanceTimeBy(32)
                fun frames() = listOf(checkNotNull(long.title), "${long.artist} · ${long.album}").map { drawn(it) }
                val start = frames()
                mainClock.advanceTimeBy(1_200)
                for ((a, b) in start.zip(frames())) assertEquals(0, drift(a, b), "${long.title}, Reduce motion $reduced: still for 1.5 s")
                mainClock.advanceTimeBy(800)
                val before = frames()
                mainClock.advanceTimeBy(600)
                // 30 dp a second, whatever the phone's animation scale.
                for ((a, b) in before.zip(frames())) assertEquals(if (reduced) 0f else 18 * density.density * way, drift(a, b).toFloat(), 2f, "${long.title}, Reduce motion $reduced: after 2 s")
            }
        }
    }

    @Test
    fun wordsReadTheWayOfTheirFirstStrongLetterElseThePhones() = runComposeUiTest {
        var phone by mutableStateOf(LayoutDirection.Ltr)
        var words by mutableStateOf("")
        var read: LayoutDirection? = null
        setContent { CompositionLocalProvider(LocalLayoutDirection provides phone) { read = wordsDirection(words) } }
        for ((given, on, reads) in listOf(
            Triple("1999 أغنية", LayoutDirection.Ltr, LayoutDirection.Rtl),
            Triple("Paper أغنية", LayoutDirection.Rtl, LayoutDirection.Ltr),
            Triple("1999", LayoutDirection.Ltr, LayoutDirection.Ltr),
            Triple("1999", LayoutDirection.Rtl, LayoutDirection.Rtl),
            Triple("", LayoutDirection.Ltr, LayoutDirection.Ltr),
            Triple("", LayoutDirection.Rtl, LayoutDirection.Rtl),
        )) {
            phone = on
            words = given
            waitForIdle()
            assertEquals(reads, read, "\"$given\" on a phone that reads $on")
        }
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
