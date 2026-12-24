package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.lyrify.R
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.settings.LibrarySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The queue over the player under a real finger (PQ1, user feedback 2026-11-25 items 87, 120 and 121; PQ2, item 134):
 * swiped up from the player's bottom part ([QueueSwipe]) its panel ([QueuePanel]) rises with the finger pixel for pixel,
 * and let go it settles open past half way up or on a fling up, else shut; dragged down from its top, or from its list
 * at the list's top, it goes down with the finger and shuts the same way. A finger landing in Android's bottom gesture
 * area never moves it; a swipe up never presses a button nor closes the player, and a drag down from the controls still
 * closes the player. Made-up names only.
 */
@RunWith(AndroidJUnit4::class)
class QueueDragDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var closed = 0
    private var taps = 0
    private var jumps = 0
    private lateinit var queue: QueueDrag

    /** The player's frame around its bottom part (the controls row, then the Next strip) and the queue's panel over it. */
    private fun player() {
        val ui = ui()
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalToasts provides remember { ToastState() }) {
                    val scope = rememberCoroutineScope()
                    val drag = remember(scope) { QueueDrag(scope).also { queue = it } }
                    // As PlayerView draws them: the queue beside the player's frame, over it.
                    Box(Modifier.fillMaxSize()) {
                        PlayerFrame(onClose = { closed++ }) {
                            Column(
                                Modifier
                                    .fillMaxSize()
                                    // Shrinking back behind the queue as PlayerView's does: a finger on it is read where it is on the screen.
                                    .graphicsLayer {
                                        val scale = 1f - QUEUE_BEHIND_SHRINK * drag.share
                                        scaleX = scale
                                        scaleY = scale
                                        transformOrigin = TransformOrigin(0.5f, 0f)
                                    }
                                    .padding(horizontal = 24.dp),
                                verticalArrangement = Arrangement.Bottom,
                            ) {
                                Text(TITLE, Modifier.fillMaxWidth().weight(1f).padding(vertical = 16.dp))
                                QueueSwipe(ui, LibrarySettings(), drag) {
                                    Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                        SeekJump(app.lyrify.sharedui.R.drawable.ic_replay_10, BACK) { jumps++ }
                                        RoundButton(R.drawable.ic_skip_previous_fill, PREVIOUS, size = 56.dp) { taps++ }
                                        RoundButton(R.drawable.ic_skip_next_fill, NEXT, size = 56.dp) { taps++ }
                                        SeekJump(R.drawable.ic_forward_10, FORWARD) { jumps++ }
                                    }
                                }
                            }
                        }
                        QueuePanel(drag) {
                            LazyColumn(Modifier.fillMaxSize().testTag(LIST)) {
                                items((1..60).toList()) { Text("Made-up song $it", Modifier.fillMaxWidth().height(56.dp)) }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    // Swiped up, it follows the finger

    @Test
    fun aSwipeUpFromTheNextStripBringsTheQueueUpWithTheFingerPixelForPixelBothWays() {
        player()
        val shut = shut()
        val from = strip()
        val up = shut * 0.2f
        compose.onRoot().performTouchInput {
            down(from)
            steps(from, from - Offset(0f, up))
        }
        // Taken past the 12 dp lock, from where the finger landed: the panel is as far up as the finger.
        compose.runOnIdle {
            assertEquals(shut - up, queue.state.offset, 1f)
            assertEquals(up / shut, queue.share, 0.002f)
        }
        compose.onRoot().performTouchInput { steps(from - Offset(0f, up), from - Offset(0f, up * 2)) }
        compose.runOnIdle { assertEquals(shut - up * 2, queue.state.offset, 1f) }
        // Back down a little: it comes down with the finger, never ahead of it.
        compose.onRoot().performTouchInput { steps(from - Offset(0f, up * 2), from - Offset(0f, up * 1.5f)) }
        compose.runOnIdle {
            assertEquals(shut - up * 1.5f, queue.state.offset, 1f)
            assertEquals(0, closed)
        }
        compose.onRoot().performTouchInput {
            advanceEventTime(300)
            up()
        }
    }

    @Test
    fun letGoSlowlyPastHalfWayUpTheQueueSettlesOpen() {
        player()
        val shut = shut()
        val from = strip()
        compose.onRoot().performTouchInput { still(from, from - Offset(0f, shut * 0.6f)) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(queue.state.currentValue)
            assertEquals(0f, queue.state.offset, 0.5f)
            assertEquals(0, closed)
        }
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, PANE)).assertExists()
    }

    @Test
    fun letGoSlowlyShortOfHalfWayTheQueueGoesBackShutAndIsGone() {
        player()
        val shut = shut()
        val from = strip()
        compose.onRoot().performTouchInput { still(from, from - Offset(0f, shut * 0.3f)) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(queue.state.currentValue)
            assertEquals(shut, queue.state.offset, 0.5f)
            assertFalse(queue.shown)
        }
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, PANE)).assertDoesNotExist()
    }

    @Test
    fun aQuickFlickUpOpensTheQueueFromAShortSwipe() {
        player()
        val shut = shut()
        val from = strip()
        compose.onRoot().performTouchInput {
            down(from)
            for (step in 1..4) moveTo(from - Offset(0f, shut * 0.2f * step / 4), delayMillis = 10)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(queue.state.currentValue) }
    }

    // Dragged down, it follows the finger and shuts

    @Test
    fun aDragDownFromTheOpenQueuesTopFollowsTheFingerAndShutsIt() {
        player()
        opened()
        val shut = shut()
        val top = handle()
        compose.onRoot().performTouchInput {
            down(top)
            steps(top, top + Offset(0f, shut * 0.2f))
        }
        val before = compose.runOnIdle { queue.state.offset }
        compose.onRoot().performTouchInput { steps(top + Offset(0f, shut * 0.2f), top + Offset(0f, shut * 0.6f)) }
        compose.runOnIdle {
            // Each move once it is taken, pixel for pixel.
            assertEquals(before + shut * 0.4f, queue.state.offset, 1f)
        }
        compose.onRoot().performTouchInput {
            advanceEventTime(300)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(queue.state.currentValue)
            assertEquals(shut, queue.state.offset, 0.5f)
            // The player under it never took the drag.
            assertEquals(0, closed)
        }
    }

    @Test
    fun aShortDragDownFromTheOpenQueuesTopSpringsItBackOpen() {
        player()
        opened()
        val shut = shut()
        val top = handle()
        compose.onRoot().performTouchInput { still(top, top + Offset(0f, shut * 0.3f)) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(queue.state.currentValue)
            assertEquals(0f, queue.state.offset, 0.5f)
        }
    }

    @Test
    fun aPullDownOnTheQueuesListAtItsTopShutsTheQueueAndNeverThePlayer() {
        player()
        opened()
        val shut = shut()
        compose.onNodeWithTag(LIST).performTouchInput { still(Offset(centerX, height * 0.2f), Offset(centerX, height * 0.2f + shut * 0.6f)) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(queue.state.currentValue)
            assertEquals(0, closed)
        }
    }

    @Test
    fun aDragOnTheQueuesListThatScrolledItFirstOnlyScrollsAndTheQueueStaysOpen() {
        player()
        opened()
        val list = compose.onNodeWithTag(LIST)
        fun scrolled(): Float = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        list.performTouchInput {
            val from = Offset(centerX, height * 0.7f)
            down(from)
            steps(from, from - Offset(0f, height * 0.3f))
            steps(from - Offset(0f, height * 0.3f), from + Offset(0f, height * 0.2f))
            advanceEventTime(300)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(queue.state.currentValue)
            assertEquals(0f, queue.state.offset, 0.5f)
            assertEquals(0f, scrolled(), 1f)
        }
    }

    @Test
    fun backAndTalkBacksDismissShutTheQueueAndLeaveThePlayerOpen() {
        player()
        opened()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(queue.state.currentValue)
            assertEquals(0, closed)
        }
        opened()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, PANE)).performSemanticsAction(SemanticsActions.Dismiss)
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(queue.state.currentValue)
            assertEquals(0, closed)
        }
    }

    @Test
    fun aTapOnTheDimBesideTheOpenQueueShutsIt() {
        // Review 2026-11-26: only the strip above it shut it; .qdim shuts it on a tap anywhere off the panel.
        player()
        opened()
        compose.onRoot().performTouchInput { click(Offset(2f, centerY)) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(queue.state.currentValue)
            assertEquals(0, closed)
        }
    }

    @Test
    fun aTapOnTheOpenQueuesHandleLeavesItOpen() {
        player()
        opened()
        compose.onRoot().performTouchInput { click(handle()) }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(queue.state.currentValue) }
    }

    @Test
    fun theQueueOpenedTakesTalkBacksFocusOnItsHandleNamedQueue() {
        // Review 2026-11-26: the strip or Queue button focused left the tree and focus went nowhere.
        player()
        opened()
        compose.onNode(isFocused()).assert(hasContentDescription(PANE))
    }

    // Android's bottom area, the buttons and the player's own drag (PQ1, items 87, 120 and 121)

    @Test
    fun aFingerLandingInAndroidsBottomGestureAreaNeverMovesTheQueue() {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        player()
        val insets = compose.runOnIdle { ViewCompat.getRootWindowInsets(compose.activity.window.decorView) }
        val bottom = insets?.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.mandatorySystemGestures())?.bottom ?: 0
        // A phone with no bottom bar or gesture area (on its side, bars at the side) has nothing to tell apart.
        assumeTrue(bottom > 2)
        val shut = shut()
        compose.onRoot().performTouchInput {
            val from = Offset(centerX, height - 2f)
            still(from, from - Offset(0f, shut * 0.6f))
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(queue.state.currentValue)
            assertEquals(shut, queue.state.offset, 0.5f)
            assertFalse(queue.shown)
            assertEquals(0, closed)
        }
    }

    @Test
    fun aFingerLandingInAndroidsBottomGestureAreaNeverMovesTheOpenQueue() {
        // Review 2026-11-26: the open queue's drag took a finger there (rules 120 and 121).
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        player()
        val insets = compose.runOnIdle { ViewCompat.getRootWindowInsets(compose.activity.window.decorView) }
        val bottom = insets?.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.mandatorySystemGestures())?.bottom ?: 0
        assumeTrue(bottom > 2)
        opened()
        val shut = shut()
        compose.onRoot().performTouchInput {
            down(Offset(centerX, height - 2f))
            steps(Offset(centerX, height - 2f), Offset(centerX, height - 2f + shut * 0.6f))
            advanceEventTime(300)
            up()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(queue.state.currentValue)
            assertEquals(0f, queue.state.offset, 0.5f)
            assertEquals(0, closed)
        }
    }

    @Test
    fun aSwipeUpFromAButtonOfTheControlsOpensTheQueueAndNeverPressesItNorClosesThePlayer() {
        player()
        compose.onNodeWithContentDescription(PREVIOUS).performTouchInput { still(center, center - Offset(0f, shut() * 0.6f)) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(queue.state.currentValue)
            assertEquals(0, taps)
            assertEquals(0, closed)
        }
    }

    @Test
    fun aTapOnTheNextStripOpensTheQueue() {
        player()
        compose.onNodeWithContentDescription(STRIP, substring = true).performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(queue.state.currentValue) }
    }

    @Test
    fun aDragDownFromTheControlsStillClosesThePlayerAndLeavesTheQueueShut() {
        player()
        val pull = compose.onRoot().fetchSemanticsNode().size.height * 0.32f
        compose.onNodeWithContentDescription(NEXT).performTouchInput {
            down(center)
            steps(center, center + Offset(0f, pull))
            up()
        }
        compose.runOnIdle {
            assertEquals(1, closed)
            assertFalse(queue.state.currentValue)
            assertEquals(0, taps)
        }
    }

    @Test
    fun aSeekButtonSwipedUpNeverJumps() {
        player()
        compose.onNodeWithContentDescription(FORWARD).performTouchInput { still(center, center - Offset(0f, shut() * 0.6f)) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(queue.state.currentValue)
            assertEquals(0, jumps)
        }
    }

    /** How far the panel goes shut, px: from where it shows whole to the window's foot. */
    private fun shut(): Float = compose.runOnIdle { queue.state.anchors.positionOf(false) }

    /** The middle of the Next strip, in the root. */
    private fun strip(): Offset = compose.onNodeWithContentDescription(STRIP, substring = true).getBoundsInRoot().let {
        with(compose.density) { Offset(((it.left + it.right) / 2).toPx(), ((it.top + it.bottom) / 2).toPx()) }
    }

    /** On the open panel's handle, at its top. */
    private fun handle(): Offset = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, PANE)).getBoundsInRoot().let {
        with(compose.density) { Offset(((it.left + it.right) / 2).toPx(), (it.top + 14.dp).toPx()) }
    }

    /** The queue opened by its strip, settled. */
    private fun opened() {
        compose.runOnIdle { queue.open() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0f, queue.state.offset, 0.5f) }
    }

    /** A finger's drag from [from] to [to], held still a moment before the lift: no fling. */
    private fun TouchInjectionScope.still(from: Offset, to: Offset) {
        down(from)
        steps(from, to)
        advanceEventTime(300)
        up()
    }

    /** The finger moved from [from] to [to] in [STEPS] moves, as a real finger reports them. */
    private fun TouchInjectionScope.steps(from: Offset, to: Offset) {
        for (step in 1..STEPS) moveTo(lerp(from, to, step / STEPS.toFloat()))
    }

    private fun ui(): PlayerUi {
        val songs = listOf("Paper Lantern", "Harbour Glass").map { SongRef("/Music/KJB test/$it.mp3") }
        val book = QueueBook().play(songs, 0, QueueSource(SourceKind.ALBUM, "album:x", "Harbour Demo"), now = 1).book
        val queue = book.current!!
        return PlayerUi(book, queue, queue.current!!, song = null, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = DURATION_MS, repeat = Repeat.OFF, library = null)
    }

    private companion object {
        const val TITLE = "Paper Lantern"
        const val STRIP = "Next: Harbour Glass"
        const val BACK = "Back 10 seconds"
        const val FORWARD = "Forward 10 seconds"
        const val PREVIOUS = "Previous"
        const val NEXT = "Next"
        const val PANE = "Queue"
        const val LIST = "queue list"
        const val DURATION_MS = 200_000L
        const val STEPS = 12
    }
}
