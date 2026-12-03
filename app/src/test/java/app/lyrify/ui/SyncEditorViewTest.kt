package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.time.Duration

/**
 * The sync editor on screen (u5fix): Stamp takes the time as the finger lands. A made-up song of 3:20 whose `.lrc` holds
 * plain lines, played by Robolectric's MediaPlayer, in a made-up library. Made-up names and lines only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class SyncEditorViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var putBack: () -> Unit = {}

    private val lines = listOf("Paper lanterns rise", "Over the harbour glass", "And the ferry hums")

    @After
    fun putBackTheLibrary() {
        putBack()
        scope.cancel()
    }

    private fun words(id: Int) = compose.activity.getString(id)

    /** The editor for "Lantern Keeper", once it plays: its library the made-up one, the player's connection made over it. */
    private fun open() {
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
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
            CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalToasts provides remember { ToastState() }) {
                LyrifyTheme { SyncEditorView(FullScreen.SyncEditor(keeper.ref)) }
            }
        }
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodes(hasText(words(R.string.sync_stamp)) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** The first time a line shows, as text. */
    private fun firstTime(): String? = (0L until 200_000L step 100).map(::stampText).firstOrNull { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }

    /** Whether a line shows a time from [fromMs] up to a second later. */
    private fun stampedFrom(fromMs: Long): Boolean = (fromMs until fromMs + 1_000 step 100).any { compose.onAllNodesWithText(stampText(it)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun stampTakesTheTimeAsTheFingerLandsNotAsItLiftsAndATapStampsOneLine() {
        open()
        // The song plays from 0:30.
        compose.onNodeWithContentDescription(words(R.string.player_position)).performSemanticsAction(SemanticsActions.SetProgress) { it(0.15f) }
        compose.waitForIdle()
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
}
