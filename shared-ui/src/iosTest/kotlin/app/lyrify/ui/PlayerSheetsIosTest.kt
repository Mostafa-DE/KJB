package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.Chapter
import app.lyrify.books.bookSource
import app.lyrify.data.LedgerState
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.ExtrasSaid
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.Repeat
import app.lyrify.player.SleepTimer
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SongsTabSource
import app.lyrify.player.Speed
import app.lyrify.player.sleepAfter
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.sinceBootNanos
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow

/** The player's sheets on the iPhone (U3d): the sleep timer, the speed, bookmarks, a book's chapters and the toasts the player sends. */
@OptIn(ExperimentalTestApi::class)
class PlayerSheetsIosTest {
    private val own = OwnSettings()
    private val extras = PlayerExtras(
        object : SongStateStorage {
            override suspend fun load() = SongState()
            override suspend fun save(state: SongState) = true
        },
        CoroutineScope(Dispatchers.Unconfined),
    )
    private val player = FakePlayer()
    // Its Camp too, which the song sheets ask for: the iPhone's own reads the app's Info.plist, and a test binary has none.
    private val offline by lazy { OfflineGraph() }
    private val graph by lazy {
        object : UiGraph by offline {
            override val extras get() = this@PlayerSheetsIosTest.extras
            override val player get() = this@PlayerSheetsIosTest.player
            override val books get() = this@PlayerSheetsIosTest.books
            override val chaptersFailed = MutableStateFlow(setOf(this@PlayerSheetsIosTest.library.books.single().id))
        }
    }
    private val item = QueueItem(1, SongRef(SONG))
    private val song = Song(item.song, "Paper Lantern", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/flac")
    private val queue = Queue("q1", SongsTabSource, listOf(item))
    private val ui = PlayerUi(QueueBook(listOf(queue), "q1"), queue, item, song, playing = false, positionMs = 62_000, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
    private lateinit var sheets: PlayerExtrasUi

    // Chapter 2 of Lantern Keeper plays; it has no title of its own.
    private val part = song.copy(ref = SongRef("Audiobooks/Lantern Keeper.m4b"), title = "Lantern Keeper", folder = "Audiobooks/", durationMs = 900_000)
    private val library = Library.of(listOf(part), Settings())
    private val chapters = listOf(Chapter(0, 300_000, "Low Tide"), Chapter(300_000, 600_000, null), Chapter(600_000, 900_000, "Harbour Lights"))
    private val books = BookStore(
        object : BookStorage {
            override suspend fun load() = BookState().withChapters(library.books.single(), "stamp", chapters)
            override suspend fun save(state: BookState) = true
        },
        CoroutineScope(Dispatchers.Unconfined),
    )
    private val reading = Queue("b", bookSource(library.books.single()), listOf(QueueItem(2, part.ref))).let {
        ui.copy(book = QueueBook(listOf(it), "b"), queue = it, item = it.items[0], song = part, positionMs = 400_000, durationMs = 900_000, library = library)
    }

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() {
        offline.close()
        own.close()
    }

    private fun ComposeUiTest.showSheets() {
        setContent {
            CompositionLocalProvider(
                LocalToasts provides rememberToastState(null),
                LocalUiGraph provides graph,
                LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                LocalLedger provides remember { mutableStateOf(LedgerState()) },
            ) {
                LyrifyTheme {
                    Box(Modifier.fillMaxSize()) {
                        sheets = rememberPlayerExtras()
                        PlayerExtrasHost(sheets, ui)
                        ExtrasToasts()
                        ToastSlot(Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
    }

    private fun ComposeUiTest.route(route: PlayerRoute) {
        runOnIdle { assertEquals(true, sheets.route(route, ui, LibrarySettings(), null)) }
        waitForIdle()
    }

    @Test
    fun aSleepTimerPickedPlaysTheMusicAndClosesTheSheetAndTurnOffSaysSo() = runComposeUiTest {
        showSheets()
        route(PlayerRoute.SLEEP)
        onNodeWithText("End of song").performClick()
        waitUntil(timeoutMillis = 10_000) { !shows("End of song") }
        assertEquals<SleepTimer?>(sleepAfter(1), extras.sleep.value)
        assertEquals(listOf("play"), player.taps)
        route(PlayerRoute.SLEEP)
        onNodeWithText("to the end of this song").assertExists()
        onNodeWithText("Turn off").performClick()
        waitUntil(timeoutMillis = 10_000) { shows("Sleep timer off") }
        assertNull(extras.sleep.value)
    }

    @Test
    fun aCustomTimeStepsByFiveMinutesAboveTen() = runComposeUiTest {
        showSheets()
        runOnIdle { sheets.open = ExtrasSheet.SLEEP_MINUTES }
        onNodeWithText("Custom timer").assertExists()
        onNodeWithContentDescription("More").performClick()
        val before = sinceBootNanos() / 1_000_000
        onNodeWithText("Start timer").performClick()
        waitUntil("the paused music plays", 10_000) { player.taps == listOf("play") }
        val timer = assertIs<SleepTimer.ByTime>(extras.sleep.value)
        assertEquals(25 to true, timer.minutes to timer.custom)
        assertTrue(timer.endsAt - 25 * 60_000 in before..sinceBootNanos() / 1_000_000, "it ends 25 minutes from the tap")
    }

    @Test
    fun theSpeedSheetSetsTheUsualSpeedAndThisSongOnlyMovesItToTheSong() = runComposeUiTest {
        showSheets()
        route(PlayerRoute.SPEED)
        onNodeWithText("1.5×").performClick()
        waitForIdle()
        assertEquals(Speed(1.5f), extras.state.value.usual)
        onNodeWithText("This song only").performClick()
        waitForIdle()
        assertEquals(Speed(), extras.state.value.usual)
        assertEquals(Speed(1.5f), extras.state.value.speedOf(SONG))
        onNodeWithText("Done").performClick()
        waitUntil(timeoutMillis = 10_000) { !shows("This song only") }
    }

    @Test
    fun aBookmarkIsKeptAtOnceTakesItsNoteAndPlaysFromItsSpot() = runComposeUiTest {
        showSheets()
        route(PlayerRoute.BOOKMARK)
        assertEquals(listOf(62_000L), extras.state.value.bookmarksOf(SONG).map { it.positionMs })
        waitUntil(timeoutMillis = 10_000) { shows("Bookmark added at 1:02") }
        onNodeWithText("Add note").performClick()
        waitUntil(timeoutMillis = 10_000) { shows("Bookmark at 1:02") }
        onNode(hasSetTextAction()).performTextInput("Tide in")
        onNodeWithText("Save").performClick()
        // Saved once the dialog has closed.
        waitUntil(timeoutMillis = 10_000) { !shows("Bookmark at 1:02") }
        assertEquals(listOf("Tide in"), extras.state.value.bookmarksOf(SONG).map { it.note })
        route(PlayerRoute.BOOKMARKS)
        onNodeWithContentDescription("Play from 1:02, Tide in").performClick()
        waitUntil(timeoutMillis = 10_000) { !shows("Bookmarks") }
        assertEquals(listOf("jumpTo $SONG 62000"), player.taps)
    }

    @Test
    fun startOverOnAResumedSongGoesToItsStartAndForgetsItsPlace() = runComposeUiTest {
        player.ui.value = ui
        extras.change { it.withPlace(SongRef(SONG), 62_000) }
        showSheets()
        waitForIdle()
        extras.say(ExtrasSaid.Resumed(SONG, 62_000))
        waitUntil(timeoutMillis = 10_000) { shows("Resumed at 1:02") }
        onNodeWithText("Start over").performClick()
        waitUntil("the song is at its start", 10_000) { player.taps == listOf("seekTo 0") }
        waitUntil("its place is forgotten", 10_000) { extras.state.value.places[SONG] == null }
    }

    @Test
    fun playOnSaysWhenThePhoneOpenedNoPicker() = runComposeUiTest {
        showSheets()
        route(PlayerRoute.PLAY_ON)
        waitUntil(timeoutMillis = 10_000) { shows("Your phone could not open its output picker.") }
    }

    @Test
    fun aBooksChaptersSayWhichAreHeardAndATapPlaysFromItsStartAndClosesThem() = runComposeUiTest {
        var closed = 0
        setContent { CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) { LyrifyTheme { ChapterSheet(reading) { closed++ } } } }
        waitForIdle()
        onAllNodesWithContentDescription("Heard").assertCountEquals(1)
        onNodeWithText("Chapter 2").assertIsSelected()
        onNodeWithText("10:00").assertExists()
        onNodeWithText("Harbour Lights").performClick()
        waitForIdle()
        assertEquals(listOf("seekTo 600000"), player.taps)
        assertEquals(1, closed)
    }

    @Test
    fun aBooksChaptersEndWithHowManyMoreItHas() = runComposeUiTest {
        books.change { it.withChapters(library.books.single(), "stamp", chapters, leftOut = 1_200) }
        setContent { CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) { LyrifyTheme { ChapterSheet(reading) {} } } }
        waitUntil(timeoutMillis = 10_000) { shows("1200 more chapters not shown") }
    }

    @Test
    fun aBookWhoseFileCouldNotBeReadSaysNoChaptersWhereTheyWouldBeAndOnATap() = runComposeUiTest {
        books.change { it.withChapters(library.books.single(), "stamp", emptyList()) }
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalLedger provides remember { mutableStateOf(LedgerState()) }) {
                LyrifyTheme {
                    Box(Modifier.fillMaxSize()) {
                        SecondaryRow(reading, player, onQueue = {}, onLibrary = {}, book = rememberBookNow(reading))
                        ToastSlot(Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
        onNodeWithContentDescription("No chapters").performClick()
        waitUntil(timeoutMillis = 10_000) { shows("No chapters") }
        books.change { it.withChapters(library.books.single(), "stamp", chapters) }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Chapters").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription("No chapters").assertDoesNotExist()
        for (name in listOf("Queue", "Library")) onNodeWithContentDescription(name).assertExists()
    }

    @Test
    fun aFolderBooksChapterTappedPlaysItsFile() = runComposeUiTest {
        val parts = listOf("Low Tide", "Wren's Watch", "Harbour Lights").mapIndexed { index, title -> song.copy(ref = SongRef("Audiobooks/Folder Book/${index + 1}.mp3"), title = title, album = "Folder Book", folder = "Audiobooks/Folder Book/", durationMs = 600_000) }
        val shelf = Library.of(parts, Settings())
        val queue = Queue("f", bookSource(shelf.books.single()), parts.mapIndexed { index, part -> QueueItem(index + 1L, part.ref) })
        val folder = ui.copy(book = QueueBook(listOf(queue), "f"), queue = queue, item = queue.items[0], song = parts[0], positionMs = 0, durationMs = 600_000, library = shelf)
        setContent { CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) { LyrifyTheme { ChapterSheet(folder) {} } } }
        onNodeWithText("Harbour Lights").performClick()
        waitUntil("the chapter's file plays", 10_000) { player.taps == listOf("toChapter Folder Book 2") }
    }

    @Test
    fun theBarHasATickWhereEachChapterButTheFirstStarts() = runComposeUiTest {
        setContent { CompositionLocalProvider(LocalUiGraph provides graph) { LyrifyTheme { Box(Modifier.size(300.dp, 48.dp).background(Color.Black).testTag("bar")) { ChapterTicks(reading) } } } }
        waitForIdle()
        val shot = onNodeWithTag("bar").captureToImage().toPixelMap()
        fun ink(share: Float) = shot[(shot.width * share).toInt(), shot.height / 2] != Color.Black
        assertEquals(listOf(false, false, true, false, true, false), listOf(0f, 1 / 6f, 1 / 3f, 1 / 2f, 2 / 3f, 5 / 6f).map(::ink))
    }

    private fun ComposeUiTest.shows(text: String): Boolean = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private companion object {
        const val SONG = "Music/Paper Lantern.flac"
    }
}
