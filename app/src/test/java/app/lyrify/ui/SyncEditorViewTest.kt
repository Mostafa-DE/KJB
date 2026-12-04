package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.lyrics.LrcFormat
import app.lyrify.player.PlayerConnection
import app.lyrify.player.PlayerGraph
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.time.Duration

/**
 * The sync editor on screen (u5fix): Stamp takes the time as the finger lands, the lines fit at text twice the size,
 * the playhead and Fix text survive a turn of the phone, and the song pauses as KJB leaves the screen. A made-up song of
 * 3:20 whose `.lrc` holds plain lines, played by Robolectric's MediaPlayer, in a made-up library. Made-up names and
 * lines only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
// Text measured as the phone measures it, for the sizes at 2.0.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SyncEditorViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var putBack: () -> Unit = {}

    private val lines = listOf("Paper lanterns rise over the harbour glass where the lanterns drift all night", "Over the harbour glass", "And the ferry hums")

    @After
    fun putBackTheLibrary() {
        putBack()
        scope.cancel()
    }

    private fun words(id: Int) = compose.activity.getString(id)

    /**
     * The editor for "Lantern Keeper", once it plays: its library the made-up one, the player's connection made over it;
     * its text at [fontScale]; set in [restoration] to turn the phone, or in place.
     */
    private fun open(fontScale: Float = 1f, restoration: StateRestorationTester? = null) {
        val file = File(folder.root, "Lantern Keeper.mp3").apply { writeBytes(ByteArray(16)) }
        File(LrcFormat.sidecarPath(file.path)!!).writeText(lines.joinToString("\n"))
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.path), ShadowMediaPlayer.MediaInfo(200_000, 0))
        val keeper = song("Music/Made up/Lantern Keeper.mp3", title = "Lantern Keeper").copy(ref = SongRef(file.path))
        val source = object : LibrarySource {
            override fun read() = SongsRead.Songs(listOf(keeper))
            override fun stamp(): String? = "1"
            override val changes = emptyFlow<Unit>()
        }
        val library = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        // The player's connection is made once per process, over the library of its time: made again over this one.
        val made = PlayerGraph::class.java.getDeclaredField("connection").apply { isAccessible = true }
        val connection = made.get(PlayerGraph) as PlayerConnection?
        made.set(PlayerGraph, null)
        putBack = {
            made.set(PlayerGraph, connection)
            LibraryGraph.putRepository(library)
        }
        val content = @Composable {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
            CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalToasts provides remember { ToastState() }, LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                LyrifyTheme { SyncEditorView(FullScreen.SyncEditor(keeper.ref)) }
            }
        }
        if (restoration != null) restoration.setContent(content) else compose.setContent(content)
        ready()
    }

    /** Waits until the song is open and Stamp can stamp. */
    private fun ready() {
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodes(hasText(words(R.string.sync_stamp)) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** The song to [share] of its length, as TalkBack's seek does. */
    private fun seek(share: Float) {
        compose.onNodeWithContentDescription(words(R.string.player_position)).performSemanticsAction(SemanticsActions.SetProgress) { it(share) }
        compose.waitForIdle()
    }

    /** The first time a line shows, as text. */
    private fun firstTime(): String? = (0L until 200_000L step 100).map(::stampText).firstOrNull { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }

    /** Whether a line shows a time from [fromMs] up to a second later. */
    private fun stampedFrom(fromMs: Long): Boolean = (fromMs until fromMs + 1_000 step 100).any { compose.onAllNodesWithText(stampText(it)).fetchSemanticsNodes().isNotEmpty() }

    @Test(timeout = TIMEOUT_MS)
    fun stampTakesTheTimeAsTheFingerLandsNotAsItLiftsAndATapStampsOneLine() {
        open()
        // The song plays from 0:30.
        seek(0.15f)
        val stamp = compose.onNodeWithText(words(R.string.sync_stamp))
        stamp.performTouchInput { down(center) }
        // A press held five seconds of the song.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        stamp.performTouchInput { up() }
        compose.waitForIdle()
        assertTrue("the first line is stamped where the finger landed, at 0:30, not ${firstTime()}", stampedFrom(30_000))
        // One tap, one line: the next two still have no time.
        compose.onAllNodesWithText(words(R.string.sync_no_time)).assertCountEquals(lines.size - 1)
        // TalkBack's double-tap, which comes without a finger, stamps too.
        stamp.performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onAllNodesWithText(words(R.string.sync_no_time)).assertCountEquals(lines.size - 2)
    }

    @Test(timeout = TIMEOUT_MS)
    fun afterAFingerStampsTheLastLineAndUndoTalkBacksDoubleTapStillStamps() {
        open()
        seek(0.15f)
        val stamp = compose.onNodeWithText(words(R.string.sync_stamp))
        repeat(lines.size - 1) {
            stamp.performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
        }
        // The last line by a finger: Stamp turns to All stamped as it lands, before the lift (Grok review).
        stamp.performTouchInput { down(center) }
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.sync_all_stamped)).performTouchInput { up() }
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.sync_undo)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onAllNodesWithText(words(R.string.sync_no_time)).assertCountEquals(1)
        compose.onNodeWithText(words(R.string.sync_stamp)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onAllNodesWithText(words(R.string.sync_no_time)).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun atTextTwiceTheSizeTheTimeStaysOnOneLineTheLineToolsWrapAndALongLineIsNeverCut() {
        open(fontScale = 2f)
        seek(0.15f)
        compose.onNodeWithText(words(R.string.sync_stamp)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        // The first line picked again: its time, the nudges and Fix text under it.
        compose.onNode(hasContentDescription(lines[0], substring = true)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        // The time and each tool's words whole on one line: none wrapped, cut or squeezed out of its row.
        (listOf(firstTime()!!) + listOf(R.string.sync_earlier, R.string.sync_later, R.string.sync_fix).map(::words)).forEach { text ->
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            val layout = layouts.single()
            val fits = layout.lineCount == 1 && !layout.isLineEllipsized(0) && layout.getLineRight(0) <= layout.size.width + 0.5f
            assertTrue("$text: ${layout.lineCount} lines, ${layout.getLineRight(0)} px wide in ${layout.size.width}", fits)
        }
        // A line long enough to wrap wraps inside its row, never laid out past it and cut (a Row gives it the room left).
        val row = compose.onNode(hasContentDescription(lines[0], substring = true)).getUnclippedBoundsInRoot()
        val long = compose.onNodeWithText(lines[0]).getUnclippedBoundsInRoot()
        assertTrue("the long line ends at ${long.right}, past its row's ${row.right}", long.right <= row.right)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theEditorsPlayheadSurvivesATurnOfThePhoneAndTheAppsDeath() {
        val restoration = StateRestorationTester(compose)
        open(restoration = restoration)
        seek(0.3f)
        // Paused at 1:00.
        compose.onNodeWithContentDescription(words(R.string.player_pause)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        ready()
        val position = compose.onNodeWithContentDescription(words(R.string.player_position)).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals("1:00 / 3:20", position)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theFixTextDialogAndTheWordsTypedInItSurviveATurnOfThePhone() {
        val restoration = StateRestorationTester(compose)
        open(restoration = restoration)
        compose.onNodeWithText(words(R.string.sync_fix)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextReplacement("Paper lanterns rising")
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        ready()
        compose.onNodeWithText(words(R.string.sync_fix_title)).assertExists()
        compose.onNodeWithText("Paper lanterns rising").assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun theEditorsSongPausesAsKjbLeavesTheScreenForHomeOrThePowerButton() {
        // Grok, council u5 round 2: it played on with no controls anywhere.
        open()
        compose.onNodeWithContentDescription(words(R.string.player_pause)).assertExists()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        compose.onNodeWithContentDescription(words(R.string.player_play)).assertExists()
    }

    private companion object {
        /** Each test ends within this or fails, never holding the build. */
        const val TIMEOUT_MS = 60_000L
    }
}
