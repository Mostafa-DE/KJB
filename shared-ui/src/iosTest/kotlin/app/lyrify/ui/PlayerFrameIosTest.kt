package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.Repeat
import app.lyrify.player.SongsTabSource
import app.lyrify.settings.LibrarySettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The player's frame and the queue over it on the iPhone (U3c): the drags, the handle, its back swipe and VoiceOver's dismiss. */
@OptIn(ExperimentalTestApi::class)
class PlayerFrameIosTest {
    private val back = DirectNavigationEventInput()
    private val items = listOf("Wren - Paper Lantern.flac", "Kit - Harbour Lamp.flac").mapIndexed { at, name -> QueueItem(at + 1L, SongRef("Music/$name")) }
    private var closed = 0
    private lateinit var queue: QueueDrag

    private fun ComposeUiTest.showPlayer() {
        val songs = Queue("q1", SongsTabSource, items)
        val ui = PlayerUi(QueueBook(listOf(songs), "q1"), songs, items.first(), null, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                LyrifyTheme {
                    val scope = rememberCoroutineScope()
                    val drag = remember(scope) { QueueDrag(scope).also { queue = it } }
                    Box(Modifier.fillMaxSize()) {
                        PlayerFrame(onClose = { closed++ }) {
                            Column(Modifier.fillMaxSize()) {
                                Box(Modifier.fillMaxWidth().weight(1f).testTag("cover"))
                                QueueSwipe(ui, LibrarySettings(), drag) { Spacer(Modifier.height(96.dp)) }
                            }
                        }
                        QueuePanel(drag) { BasicText("The queue's songs") }
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.handle() = onNodeWithContentDescription("Open the queue. Next: Kit - Harbour Lamp.flac. Or swipe up.")

    private fun ComposeUiTest.pane() = onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Queue"))

    private fun TouchInjectionScope.steps(from: Offset, to: Offset) = repeat(10) { moveTo(from + (to - from) * ((it + 1) / 10f)) }

    /** Lifted after a rest, so where the finger is decides, not its speed. */
    private fun TouchInjectionScope.rested() {
        advanceEventTime(300)
        up()
    }

    @Test
    fun theHandleOpensTheQueueAndTheBackSwipeOrVoiceOversDismissShutsItNeverThePlayer() = runComposeUiTest {
        showPlayer()
        onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Player")).assertExists()
        pane().assertDoesNotExist()
        handle().performClick()
        waitForIdle()
        onNodeWithText("The queue's songs").assertExists()
        back.backCompleted()
        waitForIdle()
        pane().assertDoesNotExist()
        handle().performClick()
        waitForIdle()
        pane().performSemanticsAction(SemanticsActions.Dismiss)
        waitForIdle()
        pane().assertDoesNotExist()
        assertEquals(0, closed)
    }

    @Test
    fun aSwipeUpFromTheFootBringsTheQueueUpWithTheFingerAndPastHalfWayItOpens() = runComposeUiTest {
        showPlayer()
        val shut = queue.state.anchors.positionOf(false)
        val from = handle().fetchSemanticsNode().boundsInRoot.center
        val third = from - Offset(0f, shut * 0.3f)
        onRoot().performTouchInput {
            down(from)
            steps(from, third)
        }
        runOnIdle { assertEquals(shut * 0.7f, queue.state.offset, 1f) }
        onRoot().performTouchInput {
            steps(third, from - Offset(0f, shut * 0.6f))
            rested()
        }
        waitForIdle()
        assertTrue(queue.state.currentValue)
        assertEquals(0f, queue.state.offset, 0.5f)
        // Let go short of half way down, it comes back; the player under it never took a finger.
        val top = onNodeWithContentDescription("Queue").fetchSemanticsNode().boundsInRoot.center
        onRoot().performTouchInput {
            down(top)
            steps(top, top + Offset(0f, shut * 0.3f))
            rested()
        }
        waitForIdle()
        assertTrue(queue.state.currentValue)
        onRoot().performTouchInput {
            down(top)
            steps(top, top + Offset(0f, shut * 0.6f))
            rested()
        }
        waitForIdle()
        assertFalse(queue.shown)
        assertEquals(0, closed)
    }

    @Test
    fun aDragDownOnThePlayerClosesItPastAQuarterAndAShorterOneSpringsBack() = runComposeUiTest {
        showPlayer()
        val height = onRoot().fetchSemanticsNode().size.height
        fun drag(share: Float) {
            onNodeWithTag("cover").performTouchInput {
                val from = Offset(centerX, height * 0.1f)
                down(from)
                steps(from, from + Offset(0f, height * share))
                rested()
            }
            waitForIdle()
        }
        drag(0.15f)
        assertEquals(0, closed)
        drag(0.4f)
        assertEquals(1, closed)
        assertFalse(queue.shown)
    }

    // In parts of the screen's height. The one that closes comes last: the player stays where it was let go.
    private val pulls = listOf(
        Triple("a slow pull", List(50) { 0.004f }, false),
        Triple("down, flicked up at the end", List(6) { 0.04f } + List(4) { -0.03f }, false),
        Triple("a quick flick", List(5) { 0.04f }, true),
    )

    /** Which of [pulls] shut what is dragged from [from], as [gone] says after each. */
    private fun ComposeUiTest.pulled(from: () -> Offset, gone: () -> Boolean) = pulls.associate { (pull, moves) ->
        val start = from()
        val height = onRoot().fetchSemanticsNode().size.height
        pullBy(onRoot(), { start }, moves.map { it * height })
        pull to gone()
    }

    @Test
    fun aFlickShutsTheQueueShortOfHalfWayAndASlowPullOrAFlickBackUpDoesNot() = runComposeUiTest {
        showPlayer()
        handle().performClick()
        waitForIdle()
        val shut = pulled({ onNodeWithContentDescription("Queue").fetchSemanticsNode().boundsInRoot.center }) { !queue.shown }
        assertEquals(pulls.associate { (pull, _, closes) -> pull to closes }, shut)
        assertEquals(0, closed)
    }

    @Test
    fun aFlickUpFromTheFootOpensTheQueueShortOfHalfWay() = runComposeUiTest {
        showPlayer()
        val from = handle().fetchSemanticsNode().boundsInRoot.center
        pullBy(onRoot(), { from }, List(5) { -0.04f * onRoot().fetchSemanticsNode().size.height })
        assertTrue(queue.state.currentValue)
        assertEquals(0, closed)
    }

    @Test
    fun aFlickClosesThePlayerShortOfAQuarterAndASlowPullOrAFlickBackUpDoesNot() = runComposeUiTest {
        showPlayer()
        val gone = pulled({ onNodeWithTag("cover").fetchSemanticsNode().boundsInRoot.run { topCenter + Offset(0f, height * 0.1f) } }) { closed == 1 }
        assertEquals(pulls.associate { (pull, _, closes) -> pull to closes }, gone)
    }
}
