package app.lyrify.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.CancellationException
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIAccessibilityVoiceOverStatusDidChangeNotification
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the shared screens take from the iPhone: its back swipe, VoiceOver (u-plan.md, U1d) and its one root (U1e). */
@OptIn(ExperimentalTestApi::class)
class PlatformUiIosTest {
    @Test
    fun `a back swipe's moves reach PredictiveBack with their edge and it ends in Back or a cancel`() = runComposeUiTest {
        val back = DirectNavigationEventInput()
        val seen = mutableListOf<BackProgress>()
        val ends = mutableListOf<String>()
        predictiveBack(back, seen, ends) { true }
        swipe(back, NavigationEvent.EDGE_LEFT)
        back.backCompleted()
        waitForIdle()
        swipe(back, NavigationEvent.EDGE_RIGHT)
        back.backCancelled()
        waitForIdle()
        // A back with no swipe before it, as Android's PredictiveBackHandler takes one: a back with no moves.
        back.backCompleted()
        waitForIdle()
        assertEquals(listOf(BackProgress(0.5f, true), BackProgress(0.5f, false)), seen)
        assertEquals(listOf("back", "cancelled", "back"), ends)
    }

    @Test
    fun `a swipe under way when PredictiveBack leaves ends in a cancel and the next back goes to the one under it`() = runComposeUiTest {
        val back = DirectNavigationEventInput()
        var shown by mutableStateOf(true)
        val ends = mutableListOf<String>()
        predictiveBack(back, mutableListOf(), ends) { shown }
        swipe(back, NavigationEvent.EDGE_LEFT)
        shown = false
        waitForIdle()
        // The swipe ends with PredictiveBack, a back for no one; the next is the outer one's, which a handler left behind would take.
        back.backCompleted()
        waitForIdle()
        assertEquals(listOf("cancelled"), ends)
        swipe(back, NavigationEvent.EDGE_LEFT)
        back.backCompleted()
        waitForIdle()
        assertEquals(listOf("cancelled", "outer back"), ends)
    }

    @Test
    fun `BackHandler takes a back while enabled and the one under it takes the next once it is not`() = runComposeUiTest {
        val back = DirectNavigationEventInput()
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        var enabled by mutableStateOf(true)
        val ends = mutableListOf<String>()
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                PredictiveBack { events ->
                    events.collect {}
                    ends += "outer back"
                }
                BackHandler(enabled) { ends += "back" }
            }
        }
        waitForIdle()
        back.backCompleted()
        waitForIdle()
        enabled = false
        waitForIdle()
        back.backCompleted()
        waitForIdle()
        assertEquals(listOf("back", "outer back"), ends)
    }

    @Test
    fun `the iPhone's one root provides a live LocalToasts`() = runComposeUiTest {
        var seen: ToastState? = null
        val failure = runCatching {
            setContent { KjbRoot { seen = LocalToasts.current } }
            waitForIdle()
        }.exceptionOrNull()
        assertNull(failure, failure?.toString())
        assertTrue(seen != null && seen !== ToastState.Detached)
    }

    @Test
    fun `touch exploring follows VoiceOver when the phone says it changed`() = runComposeUiTest {
        val before = voiceOverOn
        var on = false
        voiceOverOn = { on }
        try {
            setContent { BasicText("exploring ${rememberTouchExploring()}") }
            onNodeWithText("exploring false").assertExists()
            on = true
            NSNotificationCenter.defaultCenter.postNotificationName(UIAccessibilityVoiceOverStatusDidChangeNotification, null)
            waitForIdle()
            onNodeWithText("exploring true").assertExists()
        } finally {
            voiceOverOn = before
        }
    }

    /**
     * PredictiveBack while [shown], under a dispatcher of its own that [back] feeds, its moves into [seen] and how each swipe
     * ended into [ends], over an outer PredictiveBack that writes "outer back" for each back it takes.
     */
    private fun ComposeUiTest.predictiveBack(back: DirectNavigationEventInput, seen: MutableList<BackProgress>, ends: MutableList<String>, shown: () -> Boolean) {
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
                PredictiveBack { events ->
                    events.collect {}
                    ends += "outer back"
                }
                if (shown()) {
                    PredictiveBack { events ->
                        try {
                            events.collect { seen += it }
                            ends += "back"
                        } catch (cancel: CancellationException) {
                            ends += "cancelled"
                            throw cancel
                        }
                    }
                }
            }
        }
        waitForIdle()
    }

    /** A swipe from [edge], started and moved halfway. */
    private fun ComposeUiTest.swipe(back: DirectNavigationEventInput, edge: Int) {
        back.backStarted(NavigationEvent(touchX = 0f, touchY = 900f, progress = 0f, swipeEdge = edge))
        back.backProgressed(NavigationEvent(touchX = 300f, touchY = 900f, progress = 0.5f, swipeEdge = edge))
        waitForIdle()
    }
}
