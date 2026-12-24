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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.AbPart
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.Repeat
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SongsTabSource
import app.lyrify.player.Speed
import app.lyrify.player.Suggested
import app.lyrify.player.sleepAfter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** The player's chips on the iPhone (U3b-3): what is on shows and says so, its tap leads on, and no suggestion shows. */
@OptIn(ExperimentalTestApi::class)
class PlayerChipsIosTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val extras = PlayerExtras(
        object : SongStateStorage {
            override suspend fun load() = SongState()
            override suspend fun save(state: SongState) = true
        },
        scope,
    )
    private val books = BookStore(
        object : BookStorage {
            override suspend fun load() = BookState()
            override suspend fun save(state: BookState) = true
        },
        scope,
    )
    private val graph = object : UiGraph by IosUiGraph {
        override val extras get() = this@PlayerChipsIosTest.extras
        override val books get() = this@PlayerChipsIosTest.books
    }
    private val opened = mutableListOf<String>()
    private var camp by mutableStateOf(false)

    private fun ComposeUiTest.showChips(mood: String? = null) {
        val item = QueueItem(1, SongRef(SONG), suggested = Suggested.AUTOPLAY)
        val queue = Queue("q1", SongsTabSource, listOf(item), mood = mood)
        val song = Song(item.song, "Paper Lantern", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/flac")
        val ui = PlayerUi(QueueBook(listOf(queue), "q1"), queue, item, song, playing = false, positionMs = 50_000, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
        setContent {
            CompositionLocalProvider(LocalUiGraph provides graph) {
                LyrifyTheme {
                    Column {
                        ExtrasChips(ui, extras, camp, onSpeed = { opened += "speed" }, onSleep = { opened += "sleep" }, onStopPart = { opened += "stop part" })
                        PartHandles(ui, extras)
                    }
                }
            }
        }
    }

    @Test
    fun theSpeedThePartAndTheSleepTimerEachHaveTheirChipAndTheirTap() = runComposeUiTest {
        showChips()
        onNodeWithText("A-B").assertDoesNotExist()
        extras.change { it.copy(usual = Speed(1.25f, keepPitch = false, semitones = 2), part = AbPart(SONG, 10_000, 20_000)) }
        extras.sleep.value = sleepAfter(3)
        waitForIdle()
        onNodeWithText("3 songs").assertExists()
        onNodeWithText("1.25× · +2").performClick()
        onNodeWithText("A-B").performClick()
        onNodeWithContentDescription("Sleep timer, 3 songs left").performClick()
        waitForIdle()
        assertEquals(listOf("speed", "stop part", "sleep"), opened)
        extras.sleep.value = sleepAfter(1)
        waitForIdle()
        onNodeWithContentDescription("Sleep timer, at the end of this song").assertExists()
    }

    @Test
    fun inACampTheSpeedAndThePartHaveNoChipAndTheSleepTimerKeepsIts() = runComposeUiTest {
        extras.change { it.copy(usual = Speed(1.25f), part = AbPart(SONG, 10_000, 20_000)) }
        extras.sleep.value = sleepAfter(3)
        showChips()
        onNodeWithText("1.25×").assertExists()
        camp = true
        waitForIdle()
        onNodeWithText("1.25×").assertDoesNotExist()
        onNodeWithText("A-B").assertDoesNotExist()
        onNodeWithText("3 songs").assertExists()
    }

    @Test
    fun aSuggestedSongHasNoPillWhereThePhoneHasNoSuggestions() = runComposeUiTest {
        extras.sleep.value = sleepAfter(3)
        showChips()
        onNodeWithText("3 songs").assertExists()
        onNodeWithText("Why this?", substring = true).assertDoesNotExist()
    }

    @Test
    fun aQueueThatKeepsAMoodHasNoMoodChipWhereThePhoneHasNoSuggestions() = runComposeUiTest {
        extras.sleep.value = sleepAfter(3)
        showChips(mood = SONG)
        onNodeWithText("3 songs").assertExists()
        onNodeWithText("Keep this mood").assertDoesNotExist()
        onNodeWithText("Why this?", substring = true).assertDoesNotExist()
    }

    @Test
    fun thePartsHandlesSayWhereTheyStandAndMoveBySecondsOrWhereVoiceOverSetsThem() = runComposeUiTest {
        extras.change { it.copy(part = AbPart(SONG, 10_000, 20_000)) }
        showChips()
        val start = onNodeWithContentDescription("Part start, A")
        start.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "0:10"))
        val moves = start.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Earlier", "Later"), moves.map { it.label })
        runOnIdle { moves.first().action() }
        waitForIdle()
        assertEquals(AbPart(SONG, 9_000, 20_000), extras.state.value.part)
        onNodeWithContentDescription("Part end, B").performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        waitForIdle()
        assertEquals(AbPart(SONG, 9_000, 100_000), extras.state.value.part)
    }

    private companion object {
        const val SONG = "Music/Wren - Paper Lantern.flac"
    }
}
