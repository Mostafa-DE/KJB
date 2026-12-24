package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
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
import app.lyrify.settings.LibrarySettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** The player's sheets on the iPhone (U3d-1): the sleep timer, the speed, bookmarks, and the toasts the player sends. */
@OptIn(ExperimentalTestApi::class)
class PlayerSheetsIosTest {
    private val extras = PlayerExtras(
        object : SongStateStorage {
            override suspend fun load() = SongState()
            override suspend fun save(state: SongState) = true
        },
        CoroutineScope(Dispatchers.Unconfined),
    )
    private val player = FakePlayer()
    private val graph = object : UiGraph by IosUiGraph {
        override val extras get() = this@PlayerSheetsIosTest.extras
        override val player get() = this@PlayerSheetsIosTest.player
    }
    private val item = QueueItem(1, SongRef(SONG))
    private val song = Song(item.song, "Paper Lantern", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/flac")
    private val queue = Queue("q1", SongsTabSource, listOf(item))
    private val ui = PlayerUi(QueueBook(listOf(queue), "q1"), queue, item, song, playing = false, positionMs = 62_000, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
    private lateinit var sheets: PlayerExtrasUi

    private fun ComposeUiTest.showSheets() {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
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
        waitForIdle()
        assertEquals<SleepTimer?>(sleepAfter(1), extras.sleep.value)
        assertEquals(listOf("play"), player.taps)
        onNodeWithText("End of song").assertDoesNotExist()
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
        onNodeWithText("Start timer").performClick()
        waitForIdle()
        val timer = assertIs<SleepTimer.ByTime>(extras.sleep.value)
        assertEquals(25 to true, timer.minutes to timer.custom)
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
        waitForIdle()
        onNodeWithText("This song only").assertDoesNotExist()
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
        waitForIdle()
        assertEquals(listOf("Tide in"), extras.state.value.bookmarksOf(SONG).map { it.note })
        route(PlayerRoute.BOOKMARKS)
        onNodeWithContentDescription("Play from 1:02, Tide in").performClick()
        waitForIdle()
        assertEquals(listOf("jumpTo $SONG 62000"), player.taps)
        onNodeWithText("Bookmarks").assertDoesNotExist()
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
        waitForIdle()
        assertEquals(listOf("seekTo 0"), player.taps)
        assertNull(extras.state.value.places[SONG])
    }

    @Test
    fun playOnSaysWhenThePhoneOpenedNoPicker() = runComposeUiTest {
        showSheets()
        route(PlayerRoute.PLAY_ON)
        waitUntil(timeoutMillis = 10_000) { shows("Your phone could not open its output picker.") }
    }

    private fun ComposeUiTest.shows(text: String): Boolean = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private companion object {
        const val SONG = "Music/Paper Lantern.flac"
    }
}
