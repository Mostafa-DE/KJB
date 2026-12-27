package app.lyrify.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SongsTabSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.Settings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow

/** The player's controls on the iPhone (U3b-2): each button's spoken name, and what its tap asks of the player. */
@OptIn(ExperimentalTestApi::class)
class PlayerControlsIosTest {
    private val own = OwnSettings()

    /** For the heart, which asks for friends' songs: the iPhone's own takes its host from KJB's Info.plist. */
    private val offline = OfflineGraph()

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() {
        offline.close()
        own.close()
    }

    private val player = FakePlayer()
    private val toasts = ToastState()
    private val seeks = mutableListOf<Long>()
    private val opened = mutableListOf<String>()
    private var ui by mutableStateOf(playing(SongsTabSource))
    private val graph = object : UiGraph by offline {
        override val books = BookStore(
            object : BookStorage {
                override suspend fun load() = BookState()
                override suspend fun save(state: BookState) = true
            },
            CoroutineScope(Dispatchers.Unconfined),
        )
        override val chaptersFailed = MutableStateFlow(emptySet<String>())
    }

    private fun playing(source: QueueSource): PlayerUi {
        val item = QueueItem(1, SongRef("Music/Wren - Paper Lantern.flac"))
        val queue = Queue("q1", source, listOf(item))
        return PlayerUi(QueueBook(listOf(queue), "q1"), queue, item, null, playing = false, positionMs = 50_000, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
    }

    private fun ComposeUiTest.showControls() = setContent {
        CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides graph) {
            LyrifyTheme {
                Column {
                    ProgressBar(ui, onTop = true, onSeek = { seeks += it })
                    MainRow(ui, Settings(), player)
                    SecondaryRow(ui, player, onQueue = { opened += "queue" }, onLibrary = { opened += "library" })
                }
            }
        }
    }

    private fun ComposeUiTest.tap(name: String) {
        onNodeWithContentDescription(name).performClick()
        waitForIdle()
    }

    @Test
    fun theMainRowsButtonsTapThePlayerUnderTheirSpokenNames() = runComposeUiTest {
        showControls()
        listOf("Back 30 seconds", "Previous", "Play", "Next", "Forward 10 seconds").forEach { tap(it) }
        assertEquals(listOf("seekBy -30000", "previous", "playPause", "next", "seekBy 10000"), player.taps)
        ui = ui.copy(playing = true)
        waitForIdle()
        onNodeWithContentDescription("Play").assertDoesNotExist()
        tap("Pause")
        assertEquals("playPause", player.taps.last())
    }

    @Test
    fun shuffleAndRepeatTapThePlayerAndSayTheStepTheyAreOnNow() = runComposeUiTest {
        showControls()
        tap("Shuffle, off")
        waitUntil(timeoutMillis = 10_000) { toasts.current?.toast?.text == "Shuffle on" }
        tap("Repeat off")
        waitUntil(timeoutMillis = 10_000) { toasts.current?.toast?.text == "Repeat all" }
        assertEquals(listOf("shuffle", "repeat"), player.taps)
        tap("Queue")
        tap("Library")
        assertEquals(listOf("queue", "library"), opened)
        ui = ui.copy(queue = ui.queue.copy(unshuffled = listOf(1)), repeat = Repeat.ONE)
        waitForIdle()
        onNodeWithContentDescription("Shuffle, on").assertExists()
        onNodeWithContentDescription("Repeat one").assertExists()
    }

    @Test
    fun onTheLiveCampsQueueTheSecondRowHasNoShuffleAndNoRepeat() = runComposeUiTest {
        ui = playing(QueueSource(SourceKind.CAMP, "camp-1", "Kit's Camp"))
        showControls()
        onNodeWithContentDescription("Shuffle, off").assertExists()
        onNodeWithContentDescription("Repeat off").assertExists()
        player.liveCamp.value = "camp-1"
        waitForIdle()
        onNodeWithContentDescription("Shuffle, off").assertDoesNotExist()
        onNodeWithContentDescription("Repeat off").assertDoesNotExist()
        onNodeWithContentDescription("Queue").assertExists()
    }

    @Test
    fun theProgressBarSaysWhereTheSongIsAndSeeksWhereVoiceOverSetsIt() = runComposeUiTest {
        showControls()
        val bar = onNodeWithContentDescription("Position")
        bar.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "0:50 / 3:20"))
        bar.performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        waitForIdle()
        assertEquals(listOf(100_000L), seeks)
    }

    @Test
    fun aSeekButtonHeldJumpsAgainAndAgainUntilTheLift() = runComposeUiTest {
        showControls()
        mainClock.autoAdvance = false
        val forward = onNodeWithContentDescription("Forward 10 seconds")
        forward.performTouchInput { down(center) }
        mainClock.advanceTimeBy(HOLD_DELAY_MS / 2)
        assertEquals(emptyList(), player.taps)
        mainClock.advanceTimeBy(HOLD_DELAY_MS / 2 + 2 * HOLD_EVERY_MS + 100)
        forward.performTouchInput { up() }
        mainClock.advanceTimeBy(5 * HOLD_EVERY_MS)
        assertEquals(List(3) { "seekBy 10000" }, player.taps)
    }
}
