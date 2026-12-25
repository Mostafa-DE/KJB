package app.lyrify.ui

import android.os.Looper
import android.os.SystemClock
import android.text.Selection
import android.text.Spannable
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import app.lyrify.R
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Library
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.lyrics.LocalTrack
import app.lyrify.lyrics.LrcFormat
import app.lyrify.lyrics.LrcLine
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Transport
import app.lyrify.player.playerUi
import app.lyrify.settings.DockTab
import app.lyrify.settings.LyricsSize
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/**
 * The synced lines following the song on screen (u5fix): where the line playing is in the first frames after the lines
 * open, the wait after words were selected or a touch with no finger (TalkBack's), the line playing changing as its line
 * starts, a song change, and the lock screen while lyrics are found. Made-up names and lines only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class LyricsFollowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val lines = (0 until 60).map { LrcLine(it * 4_000L, "Lantern line $it") }

    /** The middle of the line showing [words], from the top of the lines' box, px; null while it is not laid out. */
    private fun middleOf(words: String): Float? {
        val box = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot
        return compose.onAllNodesWithText(words).fetchSemanticsNodes().singleOrNull()?.boundsInRoot?.center?.y?.minus(box.top)
    }

    /** A frame on the screen's clock, where the waits run, and on the phone's, which tells where the song is. */
    private fun frame() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS))
        compose.mainClock.advanceTimeByFrame()
    }

    @Test(timeout = TIMEOUT_MS)
    fun linesOpenedMidSongShowTheLinePlayingAtItsPlaceFromTheFirstFramesWithNoScroll() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LyrifyTheme {
                Box(Modifier.fillMaxWidth().height(600.dp).testTag("lines")) {
                    SyncedLyrics(lines, { 160_500L }, playing = false, enabled = true, PanelLine, PanelFrame, ui = null, entry = null, quote = remember { mutableStateOf(null) }) {}
                }
            }
        }
        // Three frames: a scroll over the 40 lines above it (the token's 300 ms) is far from done by then.
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        val middle = middleOf("Lantern line 40")
        assertNotNull("line 40 is not on screen yet: the lines scroll there from the top", middle)
        val viewport = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot.height
        assertEquals(viewport * PanelFrame.anchor, middle!!, 2f)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theLinePlayingScrolledOffScreenIsGlidedBackToAfterTheWaitAndLandsAtTheAnchor() {
        compose.setContent {
            LyrifyTheme {
                Box(Modifier.fillMaxWidth().height(600.dp).testTag("lines")) {
                    SyncedLyrics(lines, { 40_500L }, playing = false, enabled = true, PanelLine, PanelFrame, ui = null, entry = null, quote = remember { mutableStateOf(null) }) {}
                }
            }
        }
        compose.waitForIdle()
        val viewport = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot.height
        // Scrolled on two screens, line 10 playing far above them.
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, viewport * 2) }
        compose.waitForIdle()
        assertNull(middleOf("Lantern line 10"))
        compose.mainClock.autoAdvance = false
        // The wait, on the phone's clock the follow reads and on the screen's.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(LEAVE_ALONE_MS))
        compose.mainClock.advanceTimeBy(LEAVE_ALONE_MS)
        var frames = 0
        while (middleOf("Lantern line 10") == null && frames < 100) {
            compose.mainClock.advanceTimeByFrame()
            frames++
        }
        // Coming in from the edge, not cut to the anchor (council u5, round 2): the line's middle far from it as it first shows.
        val first = middleOf("Lantern line 10")!!
        assertTrue("line 10 cut to $first, its anchor ${viewport * PanelFrame.anchor}", abs(first - viewport * PanelFrame.anchor) > viewport * 0.2f)
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(viewport * PanelFrame.anchor, middleOf("Lantern line 10")!!, 2f)
    }

    /** A made-up song playing, for the lines a hold selects words in. */
    private val playing: PlayerUi by lazy {
        val lantern = song("Music/Made up/Paper Lantern.mp3", title = "Paper Lantern")
        val book = QueueBook().play(listOf(lantern.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        playerUi(book, Repeat.OFF, place = null, Transport(), library = Library.of(listOf(lantern), Settings()), now = 0)!!
    }

    /** The selectable text (a platform TextView) showing [words], if any. */
    private fun textWith(words: String): TextView? {
        fun find(view: View): TextView? = when {
            view is TextView && view.text.contains(words) -> view
            view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }
        return find(compose.activity.window.decorView)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aLineOffersSelectWordsOnlyWhereTheGraphSelectsThem() {
        var selects by mutableStateOf(true)
        compose.setContent {
            val app = rememberAndroidUiGraph(remember { ToastState() })
            val graph = remember(app) { object : UiGraph by app { override val features get() = app.features.copy(selectLyrics = selects) } }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                LyrifyTheme {
                    Box(Modifier.fillMaxWidth().height(600.dp)) {
                        SyncedLyrics(lines, { 40_500L }, playing = false, enabled = true, PanelLine, PanelFrame, ui = playing, entry = null, quote = remember { mutableStateOf(null) }) {}
                    }
                }
            }
        }
        val hold = { compose.onNodeWithText("Lantern line 10").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick)?.label }
        assertEquals("Select words", hold())
        compose.runOnIdle { selects = false }
        assertNull(hold())
        compose.onNodeWithText("Lantern line 10").assert(hasClickAction())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aHoldOnALineWithNoWordsToSelectIsATapOnThePlayerAndTheLockScreen() {
        var selects by mutableStateOf(false)
        var ui by mutableStateOf<PlayerUi?>(playing)
        val tapped = mutableListOf<LrcLine>()
        compose.setContent {
            val toasts = remember { ToastState() }
            val app = rememberAndroidUiGraph(toasts)
            val graph = remember(app) { object : UiGraph by app { override val features get() = app.features.copy(selectLyrics = selects) } }
            CompositionLocalProvider(LocalUiGraph provides graph, LocalToasts provides toasts) {
                LyrifyTheme {
                    Box(Modifier.fillMaxWidth().height(600.dp)) {
                        SyncedLyrics(lines, { 40_500L }, playing = false, enabled = true, PanelLine, PanelFrame, ui = ui, entry = null, quote = remember { mutableStateOf(null) }) { tapped += it }
                    }
                }
            }
        }
        compose.waitForIdle()
        fun hold(line: Int) {
            compose.onNodeWithText("Lantern line $line").performTouchInput { longClick() }
            compose.waitForIdle()
        }
        // The iPhone's player: its graph selects no words.
        hold(10)
        assertNull(textWith("Lantern line 10"))
        assertEquals(listOf(lines[10]), tapped)
        // Android's lock screen: no song to select words of.
        compose.runOnIdle { selects = true; ui = null }
        hold(11)
        assertNull(textWith("Lantern line 11"))
        assertEquals(listOf(lines[10], lines[11]), tapped)
        // Android's player: the same hold selects a word, and is no tap.
        compose.runOnIdle { ui = playing }
        hold(12)
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            textWith("Lantern line 12") != null
        }
        assertEquals(listOf(lines[10], lines[11]), tapped)
    }

    @Test(timeout = TIMEOUT_MS)
    fun linesLeftAfterSelectingWordsWaitBeforeFollowingTheSongAgainEvenIfItMovedOnSeveralLinesMeanwhile() {
        var position by mutableLongStateOf(40_500L)
        compose.setContent {
            CompositionLocalProvider(LocalToasts provides remember { ToastState() }) {
                LyrifyTheme {
                    Box(Modifier.fillMaxWidth().height(600.dp).testTag("lines")) {
                        SyncedLyrics(lines, { position }, playing = false, enabled = true, PanelLine, PanelFrame, ui = playing, entry = null, quote = remember { mutableStateOf(null) }) {}
                    }
                }
            }
        }
        compose.waitForIdle()
        val viewport = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot.height
        assertEquals(viewport * PanelFrame.anchor, middleOf("Lantern line 10")!!, 2f)
        // Words of line 10 selected while the song moves on three lines.
        compose.onNodeWithText("Lantern line 10").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            textWith("Lantern line 10") != null
        }
        compose.runOnIdle { position = 52_500L }
        // Nothing selected and a tap: back to the lines, left where they were for the wait after any touch.
        compose.runOnUiThread {
            val text = textWith("Lantern line 10")!!
            Selection.removeSelection(text.text as Spannable)
            text.performClick()
        }
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            textWith("Lantern line 10") == null
        }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("the lines followed the song at once", viewport * PanelFrame.anchor, middleOf("Lantern line 10") ?: Float.NaN, 2f)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theLinePlayingChangesAsItsLineStartsNotAtTheClocksNextTick() {
        // Lines a second apart, off the clock's quarter seconds, the song playing from 0 with the screen's frames (a test's
        // phone time runs on its own). The 250 ms clock alone lit each line up to a tick late (council u5).
        val harbour = (0 until 60).map { LrcLine(it * 1_000L + 130, "Harbour line $it") }
        compose.mainClock.autoAdvance = false
        val start = compose.mainClock.currentTime
        compose.setContent {
            LyrifyTheme {
                Box(Modifier.fillMaxWidth().height(600.dp).testTag("lines")) {
                    SyncedLyrics(harbour, { compose.mainClock.currentTime - start }, playing = true, enabled = true, PanelLine, PanelFrame, ui = null, entry = null, quote = remember { mutableStateOf(null) }) {}
                }
            }
        }
        // How late each line starts toward the anchor (its follow, as it becomes the line playing) after its time: from
        // where it rests, the line before's follow done. Lines 0 and 1 rest above the anchor already, at the list's top.
        // A frame at a time, a bounded number of them; the follow shows from its third frame on.
        val late = (2..5).map { n ->
            val time = harbour[n].timeMs
            repeat(100) { if (compose.mainClock.currentTime - start < time - 100) compose.mainClock.advanceTimeByFrame() }
            val rest = middleOf("Harbour line $n")!!
            repeat(40) { if (abs(middleOf("Harbour line $n")!! - rest) < 1f) compose.mainClock.advanceTimeByFrame() }
            compose.mainClock.currentTime - start - time
        }
        assertTrue("late by $late ms", late.all { it <= 80 })
    }

    @Test(timeout = TIMEOUT_MS)
    fun theLinesStopWakingTheAppOnceItIsStoppedAndAreAtTheLinePlayingAsItComesBack() {
        // U3b-5: the wait for the next line was a plain `delay`, which woke the app for it in the background.
        var looks = 0
        compose.mainClock.autoAdvance = false
        val start = SystemClock.elapsedRealtime()
        compose.setContent {
            LyrifyTheme {
                Box(Modifier.fillMaxWidth().height(600.dp).testTag("lines")) {
                    SyncedLyrics(lines, { now -> looks++; 40_000L + now - start }, playing = true, enabled = true, PanelLine, PanelFrame, ui = null, entry = null, quote = remember { mutableStateOf(null) }) {}
                }
            }
        }
        fun later(ms: Long) = repeat((ms / FRAME_MS).toInt()) { frame() }
        later(1_000)
        assertTrue("the song's place is looked at while the app is started", looks > 1)
        val anchor = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot.height * PanelFrame.anchor
        assertEquals(anchor, middleOf("Lantern line 10")!!, 2f)
        val rest = middleOf("Lantern line 12")!!
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        later(100)
        looks = 0
        // Two lines go by.
        later(8_000)
        assertEquals("looks at the song's place while the app is stopped", 0, looks)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        // On its way within 10 frames, not at the clock's next tick (250 ms).
        var frames = 0
        while (abs(middleOf("Lantern line 12")!! - rest) < 1f && frames < 100) {
            frame()
            frames++
        }
        assertTrue("line 12 goes to its place $frames frames after KJB came back", frames <= 10)
        later(1_000)
        assertEquals(anchor, middleOf("Lantern line 12")!!, 2f)
        later(4_000)
        assertEquals("and goes on", anchor, middleOf("Lantern line 13")!!, 2f)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theWaitAfterAScrollRestsOnceTheAppIsStoppedAndTheLinesGlideBackAsItComesBack() {
        // A plain `delay` before: Home within the wait, and it woke the app to scroll lines nobody sees (council on U3b-5).
        compose.setContent {
            LyrifyTheme {
                Box(Modifier.fillMaxWidth().height(600.dp).testTag("lines")) {
                    SyncedLyrics(lines, { 40_500L }, playing = false, enabled = true, PanelLine, PanelFrame, ui = null, entry = null, quote = remember { mutableStateOf(null) }) {}
                }
            }
        }
        compose.waitForIdle()
        val viewport = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot.height
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, viewport * 2) }
        compose.waitForIdle()
        assertNull(middleOf("Lantern line 10"))
        compose.mainClock.autoAdvance = false
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        repeat(5) { frame() }
        // Written by the lines' own code: any other write in the process is not theirs.
        val writes = CopyOnWriteArrayList<Any>()
        val observer = Snapshot.registerGlobalWriteObserver { state -> if (Throwable().stackTrace.any { it.className.startsWith("app.lyrify.ui.LyricsLinesKt") }) writes += state }
        try {
            repeat(((LEAVE_ALONE_MS + 1_000) / FRAME_MS).toInt()) { frame() }
        } finally {
            observer.dispose()
        }
        assertEquals("what the lines did while the app was stopped", emptyList<Any>(), writes.toList())
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        var frames = 0
        while (middleOf("Lantern line 10") == null && frames < 100) {
            frame()
            frames++
        }
        assertTrue("line 10 not cut to its place", abs(middleOf("Lantern line 10")!! - viewport * PanelFrame.anchor) > viewport * 0.2f)
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals(viewport * PanelFrame.anchor, middleOf("Lantern line 10")!!, 2f)
    }

    /**
     * The lines, line 10 playing at the anchor, after a [touch] that is no finger on them: the song going on a line
     * leaves them where they are, as after any touch, never following at once.
     */
    private fun stayAfter(touch: () -> Unit) {
        var position by mutableLongStateOf(40_500L)
        compose.setContent {
            LyrifyTheme {
                Box(Modifier.fillMaxWidth().height(600.dp).testTag("lines")) {
                    SyncedLyrics(lines, { position }, playing = false, enabled = true, PanelLine, PanelFrame, ui = null, entry = null, quote = remember { mutableStateOf(null) }) {}
                }
            }
        }
        compose.waitForIdle()
        touch()
        compose.waitForIdle()
        val rest = middleOf("Lantern line 10")!!
        compose.runOnIdle { position = 44_500L }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("the lines followed the song at once", rest, middleOf("Lantern line 10") ?: Float.NaN, 2f)
    }

    @Test(timeout = TIMEOUT_MS)
    fun talkBacksExploreByTouchOnTheLinesHoldsThemAsAFingerDoes() = stayAfter {
        // A finger exploring the screen with TalkBack on: hover events of a finger, never a press.
        val at = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInWindow.center
        compose.runOnUiThread {
            listOf(MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE).forEach { action ->
                val finger = MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_FINGER }
                val place = MotionEvent.PointerCoords().apply { x = at.x; y = at.y }
                val event = MotionEvent.obtain(0, SystemClock.uptimeMillis(), action, 1, arrayOf(finger), arrayOf(place), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                compose.activity.window.decorView.dispatchGenericMotionEvent(event)
                event.recycle()
            }
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aScrollOfTheLinesWithNoFingerOnThemLeavesThemAloneAsAFingersDoes() = stayAfter {
        // TalkBack's scroll: the list's own scroll action, no finger on it.
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 150f) }
    }

    @get:Rule
    val folder = TemporaryFolder()

    /** Whether a node shows [words], in part. */
    private fun shows(words: String) = compose.onAllNodesWithText(words, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test(timeout = TIMEOUT_MS)
    fun aSongChangeNeverShowsTheOldSongsLinesWithTheNextSongPlaying() {
        // Two made-up songs, each with a minute of synced lines, in a made-up library.
        val songs = listOf("Paper Lantern" to "Paper lanterns over the bay", "Brass Bell" to "A brass bell rings at noon").map { (title, words) ->
            val path = File(folder.root, "$title.mp3").apply { writeBytes(ByteArray(16)) }.path
            File(LrcFormat.sidecarPath(path)!!).writeText((0 until 60).joinToString("") { "[00:${"%02d".format(it)}.00]$words $it\n" })
            song("Music/Made up/$title.mp3", title = title).copy(ref = SongRef(path))
        }
        val library = Library.of(songs, Settings())
        fun ui(at: Int) = playerUi(QueueBook().play(songs.map { it.ref }, at, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book, Repeat.OFF, place = null, Transport(), library = library, now = 0)!!
        var playing by mutableStateOf(ui(0))
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
            CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides remember { ToastState() }) {
                LyrifyTheme { LyricsPanel(playing, enabled = true, onFlipBack = {}, onSeek = {}, onPlay = {}, onRoute = {}) }
            }
        }
        compose.waitUntil(5_000) { shows("Paper lanterns over the bay 0") }
        // The next song, a frame at a time until its lines show (its file read meanwhile): never the first song's on the way,
        // from the frame the panel shows the next song (its cover chip's label).
        val next = sharedWords("player_show_cover", "Brass Bell")
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { playing = ui(1) }
        var frames = 0
        do {
            compose.mainClock.advanceTimeByFrame()
            Thread.sleep(5)
            frames++
            val shown = compose.onAllNodesWithContentDescription(next).fetchSemanticsNodes().isNotEmpty()
            assertFalse("frame $frames: the first song's lines with the next one playing", shown && shows("Paper lanterns over the bay"))
        } while (!shows("A brass bell rings at noon 0") && frames < 500)
        assertTrue("the next song's lines never showed", shows("A brass bell rings at noon 0"))
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSongNotInTheLibraryHasNoLyricsYetWithoutSearchWhichWouldCloseAtOnce() {
        // Sense audit M-9: Search myself needs the library's song (PlayerLyricsSheet). Wren's song is in the made-up
        // library; Auk's file is not, as a file another app opened.
        val paths = listOf("Paper Lantern", "Brass Bell").map { File(folder.root, "$it.mp3").apply { writeBytes(ByteArray(16)) }.path }
        val library = Library.of(listOf(song("Music/Made up/Paper Lantern.mp3", title = "Paper Lantern").copy(ref = SongRef(paths[0]))), Settings())
        val ledger = LedgerState(entries = paths.associateWith { LedgerEntry(it, "Made up", durationMs = 200_000, status = LyricsStatus.NOT_FOUND, updatedAt = 1) })
        fun ui(path: String) = playerUi(QueueBook().play(listOf(SongRef(path)), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book, Repeat.OFF, place = null, Transport(), library = library, now = 0)!!
        var playing by mutableStateOf(ui(paths[0]))
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            val lyrics = LyricsUi(ledger, PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
            CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides remember { ToastState() }) {
                LyrifyTheme { LyricsPanel(playing, enabled = true, onFlipBack = {}, onSeek = {}, onPlay = {}, onRoute = {}) }
            }
        }
        val none = compose.activity.getString(R.string.player_no_lyrics)
        val search = sharedWords("player_search_lyrics")
        compose.waitUntil(5_000) { shows(none) }
        compose.onNodeWithText(search).assertExists()
        compose.runOnIdle { playing = ui(paths[1]) }
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Brass Bell", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) { shows(none) }
        compose.onAllNodesWithText(search).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theLockScreenShowsNothingWhileTheLyricsAreFoundAndNoLyricsYetOnlyOnceNoneWere() {
        // As on the player: loading is blank, never "No lyrics yet" (the lead's rule, u5fix round 2).
        var lyrics by mutableStateOf<PanelLyrics?>(PanelLyrics.Finding)
        compose.setContent { LyrifyTheme { LockLines(lyrics, position = { 0L }, playing = false) {} } }
        compose.waitForIdle()
        val none = compose.activity.getString(R.string.player_no_lyrics)
        compose.onAllNodesWithText(none).assertCountEquals(0)
        compose.runOnIdle { lyrics = PanelLyrics.None }
        compose.onNodeWithText(none).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun atTextTwiceTheSizeALongStatusOnThePanelLeavesFullScreenWhole() {
        // Council u5 round 2: the pill took its whole width first and squeezed Full screen to two lines or its icon.
        val path = playing.item.song.path
        val ledger = LedgerState(entries = mapOf(path to LedgerEntry(path, "Paper Lantern", "Kit Calloway", durationMs = 200_000, status = LyricsStatus.INSTRUMENTAL, updatedAt = 1)))
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            val lyrics = LyricsUi(ledger, PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
            CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides remember { ToastState() }, LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                LyrifyTheme { Box(Modifier.width(360.dp).height(420.dp)) { LyricsPanel(playing, enabled = true, onFlipBack = {}, onSeek = {}, onPlay = {}, onRoute = {}) } }
            }
        }
        compose.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(sharedWords("player_full_screen")).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        val layout = layouts.single()
        assertTrue("Full screen: ${layout.lineCount} lines, ellipsized ${layout.isLineEllipsized(0)}", layout.lineCount == 1 && !layout.isLineEllipsized(0))
    }

    @Test(timeout = TIMEOUT_MS)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun rightToLeftLinesAtTextTwiceTheSizeKeepTheLinePlayingAtItsPlace() {
        // U3f-3: words long enough to wrap at this size, from right to left.
        val words = { line: Int -> "\u0641\u0648\u0642 \u0632\u062C\u0627\u062C \u0627\u0644\u0645\u064A\u0646\u0627\u0621 \u0627\u0644\u0647\u0627\u062F\u0626 \u0633\u0637\u0631 $line" }
        val arabic = (0 until 60).map { LrcLine(it * 4_000L, words(it)) }
        var position by mutableLongStateOf(160_500L)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                LyrifyTheme {
                    Box(Modifier.fillMaxWidth().height(600.dp).testTag("lines")) {
                        SyncedLyrics(arabic, { position }, playing = false, enabled = true, PanelLine, PanelFrame, ui = null, entry = null, quote = remember { mutableStateOf(null) }) {}
                    }
                }
            }
        }
        compose.waitForIdle()
        val anchor = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot.height * PanelFrame.anchor
        assertEquals(anchor, middleOf(words(40))!!, 2f)
        position = 164_500L
        compose.waitForIdle()
        assertEquals(anchor, middleOf(words(41))!!, 2f)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words(41)).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        assertTrue("the line did not wrap", layouts.single().lineCount > 1)
    }

    private val toasts = ToastState()
    private var lookup by mutableStateOf(true)
    private var shown by mutableStateOf<PanelLyrics>(PanelLyrics.None)
    private val loaded = MutableStateFlow<PlayerUi?>(null)

    /** Paper Lantern playing, a song of the library or, as a file another app opened, not one ([known] false). */
    private fun lantern(known: Boolean = true): PlayerUi {
        val ref = SongRef("/storage/emulated/0/Music/Made up/Paper Lantern.mp3")
        val library = Library.of(if (known) listOf(song("Music/Made up/Paper Lantern.mp3", title = "Paper Lantern").copy(ref = ref)) else emptyList(), Settings())
        return playerUi(QueueBook().play(listOf(ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book, Repeat.OFF, place = null, Transport(), library = library, now = 0)!!
    }

    /** [content] (full lyrics) over Android's graph, with [loaded] playing, [shown] its lyrics, [lookup] and [change]'s own. */
    private fun setFull(change: (UiGraph) -> UiGraph = { it }, content: @Composable () -> Unit = { FullLyricsView() }) = compose.setContent {
        val app = rememberAndroidUiGraph(toasts)
        val graph = remember(app) {
            change(
                object : UiGraph by app {
                    override val features get() = app.features.copy(lyricsLookup = lookup)
                    override val player = object : PlayerUiPort by app.player { override val ui = loaded }

                    @Composable
                    override fun rememberSongLyrics(path: String, entries: Map<String, LedgerEntry>, book: Boolean?): PanelLyrics? = shown
                },
            )
        }
        val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
        CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides toasts, LocalUiGraph provides graph) {
            LyrifyTheme(content = content)
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun whereLyricsAreNotLookedUpFullLyricsOffersNeitherSearchNorAnEditor() {
        val search = sharedWords("player_search_lyrics")
        val more = sharedWords("lyrics_more")
        lookup = false
        loaded.value = lantern()
        setFull()
        compose.onNodeWithText(sharedWords("player_no_lyrics")).assertExists()
        compose.onAllNodesWithText(search).assertCountEquals(0)
        lookup = true
        compose.waitForIdle()
        compose.onNodeWithText(search).assertExists()

        // Edit timing, then Make synced.
        for (kind in listOf(PanelLyrics.Synced(lines), PanelLyrics.Plain(listOf("Lantern line 0")))) {
            lookup = true
            shown = kind
            compose.waitForIdle()
            assertEquals("$kind", 1, compose.onAllNodesWithContentDescription(more).fetchSemanticsNodes().size)
            lookup = false
            compose.waitForIdle()
            assertEquals("$kind", 0, compose.onAllNodesWithContentDescription(more).fetchSemanticsNodes().size)
        }
        // A song not in the library: the editor could not save it (SyncEditor.kt), and Search needs the library's song.
        lookup = true
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription(more).assertCountEquals(1)
        loaded.value = lantern(known = false)
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription(more).assertCountEquals(0)
        shown = PanelLyrics.None
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("player_no_lyrics")).assertExists()
        compose.onAllNodesWithText(search).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun whereLyricsAreNotLookedUpThePlayersPanelOffersNoSearchEither() {
        lookup = false
        val playing = lantern()
        loaded.value = playing
        setFull { LyricsPanel(playing, enabled = true, onFlipBack = {}, onSeek = {}, onPlay = {}, onRoute = {}) }
        compose.onNodeWithText(sharedWords("player_no_lyrics")).assertExists()
        compose.onAllNodesWithText(sharedWords("player_search_lyrics")).assertCountEquals(0)
        lookup = true
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("player_search_lyrics")).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun searchAskedForWhereLyricsAreNotLookedUpClosesAndNeverAsksForItsSheet() {
        // The iPhone's slot is an error: one caller that forgets the flag would end KJB there.
        lookup = false
        var asked = false
        var closed = 0
        setFull(change = { app ->
            object : UiGraph by app {
                @Composable
                override fun LyricsSearchSheet(track: LocalTrack, onDismiss: () -> Unit) {
                    asked = true
                }
            }
        }) { PlayerLyricsSheet(PlayerRoute.SEARCH_LYRICS, lantern()) { closed++ } }
        compose.waitForIdle()
        assertEquals("asked to closed", false to 1, asked to closed)
    }

    @Test(timeout = TIMEOUT_MS)
    fun searchInFullLyricsOpensAndroidsSearchMyselfForTheSong() {
        loaded.value = lantern()
        setFull()
        compose.onNode(hasText(sharedWords("player_search_lyrics")) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.check_search_myself)).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSizePickedInAaIsKeptAndOneThatCannotBeKeptIsSaid() {
        val kept = MutableStateFlow(Settings())
        var full = false
        loaded.value = lantern()
        shown = PanelLyrics.Synced(lines)
        setFull(change = { app ->
            object : UiGraph by app {
                override val settings = object : SettingsStore {
                    override val settings = kept

                    override suspend fun update(change: (Settings) -> Settings): Boolean = !full && run {
                        kept.update(change)
                        true
                    }
                }
            }
        })
        compose.onNode(hasContentDescription(sharedWords("player_lyrics_text"))).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        fun pick(size: String) = compose.onNode(hasText(sharedWords(size)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        pick("lyrics_size_xl")
        runCatching { compose.waitUntil(5_000) { kept.value.lyrics.textSize == LyricsSize.XL } }
        assertEquals(LyricsSize.XL, kept.value.lyrics.textSize)
        assertNull(toasts.current?.toast?.text)
        // No space left.
        full = true
        pick("lyrics_size_s")
        runCatching { compose.waitUntil(5_000) { toasts.current != null } }
        assertEquals(sharedWords("lyrics_not_saved"), toasts.current?.toast?.text)
        assertEquals(LyricsSize.XL, kept.value.lyrics.textSize)
    }

    private companion object {
        /** Each test ends within this or fails: a wait on the song's clock that never settles once held the build for half an hour. */
        const val TIMEOUT_MS = 60_000L
        const val FRAME_MS = 16L
    }
}
