package app.lyrify.ui

import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.lyrify.huddle.NowCover
import app.lyrify.settings.DockTab
import app.lyrify.widget.CropRect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIAccessibilityVoiceOverStatusDidChangeNotification
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the shared screens take from the iPhone: its back swipe, VoiceOver (u-plan.md, U1d) and its one root (U1e). */
@OptIn(ExperimentalTestApi::class)
class PlatformUiIosTest {
    @Test
    fun `Huddle's glyph reads as its vector with the friends and the note HuddleButton cuts apart and an id no glyph has as nothing`() = runComposeUiTest {
        var names = emptyList<String>()
        var none = listOf(-1, -1)
        setContent {
            names = vectorOf(glyph(Glyph.HUDDLE)).root.filterIsInstance<VectorPath>().map { it.name }
            none = listOf(0, Glyph.entries.size + 1).map { vectorOf(it).root.size }
        }
        waitForIdle()
        assertEquals(listOf("friends", "note"), names)
        assertEquals(listOf(0, 0), none)
    }

    @Test
    fun `a friend's cover decodes to its picture and one that is not a picture to none`() {
        // A 3 by 2 PNG.
        val png = intArrayOf(137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 0, 3, 0, 0, 0, 2, 8, 2, 0, 0, 0, 18, 22, 241, 77, 0, 0, 0, 16, 73, 68, 65, 84, 120, 218, 99, 56, 161, 17, 5, 65, 12, 112, 22, 0, 80, 0, 7, 189, 80, 172, 182, 209, 0, 0, 0, 0, 73, 69, 78, 68, 174, 66, 96, 130).map { it.toByte() }.toByteArray()
        assertEquals(3 to 2, NowCover(png).picture?.let { it.width to it.height })
        assertNull(NowCover(byteArrayOf(1, 2, 3)).picture)
    }

    @Test
    fun `a picture is a JPEG of its own width and height and px across when a square is wider`() {
        val red = ImageBitmap(3, 2).also { Canvas(it).drawRect(0f, 0f, 3f, 2f, Paint().apply { color = Color.Red }) }
        val jpeg = red.jpeg(128, 90)
        assertEquals(listOf(0xFF, 0xD8, 0xFF), jpeg.take(3).map { it.toInt() and 0xFF })
        val made = NowCover(jpeg).picture
        assertEquals(3 to 2, made?.let { it.width to it.height })
        val middle = made!!.toPixelMap()[1, 1]
        assertTrue(middle.red > 0.8f && middle.green < 0.2f && middle.blue < 0.2f, "$middle")
        assertEquals(128 to 128, NowCover(ImageBitmap(300, 300).jpeg(128, 90)).picture?.let { it.width to it.height })
    }

    @Test
    fun `the circle's square is cut pixel for pixel and one not inside the picture is refused`() {
        // 4 by 3, every pixel its own colour.
        val picture = ImageBitmap(4, 3).also { bitmap ->
            val canvas = Canvas(bitmap)
            for (x in 0 until 4) for (y in 0 until 3) canvas.drawRect(x.toFloat(), y.toFloat(), x + 1f, y + 1f, Paint().apply { color = Color(x * 60, y * 100, 255 - x * 40) })
        }
        val source = picture.toPixelMap()
        val cut = picture.cropped(CropRect(1, 1, 2, 2)).toPixelMap()
        assertEquals(2 to 2, cut.width to cut.height)
        for (x in 0 until 2) for (y in 0 until 2) assertEquals(source[x + 1, y + 1], cut[x, y], "($x, $y)")
        for (square in listOf(CropRect(-1, 0, 2, 2), CropRect(0, -1, 2, 2), CropRect(3, 0, 2, 2), CropRect(0, 2, 2, 2))) {
            assertFailsWith<IllegalArgumentException>("$square") { picture.cropped(square) }
        }
    }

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

    /** U2b council r1 N10, on the iPhone's first shell with pages: what is left of the swipe is a back for no one under it. */
    @Test
    fun `a swipe begun on a leaf that leaves mid-swipe commits no back on the shell's views or pages under it`() = runComposeUiTest {
        val back = DirectNavigationEventInput()
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        var leaf by mutableStateOf(false)
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner, LocalNavigator provides nav) {
                val pages = remember { SeekableTransitionState(pageLayerOf(nav.state)) }
                val swipe = remember { BackSwipe() }
                PagesBack(nav, pages, swipe, reduced = true)
                PageLayers(pages, swipe, rtl = false, reduced = true) { Box(Modifier.fillMaxSize()) }
                ViewsBack(nav, swipe, reduced = true)
                if (leaf) PredictiveBack { events -> events.collect {} }
            }
        }
        runOnUiThread {
            nav.open(Page.Huddle())
            nav.show(FullScreen.FullLyrics)
        }
        waitForIdle()
        // The leaf comes over the view's Back, as a view's own sheet does, and leaves as the swipe on it is under way.
        fun leftMidSwipe() {
            leaf = true
            waitForIdle()
            swipe(back, NavigationEvent.EDGE_LEFT)
            leaf = false
            waitForIdle()
            back.backCompleted()
            waitForIdle()
        }
        fun pressBack() {
            back.backCompleted()
            waitForIdle()
        }

        leftMidSwipe()
        assertEquals(listOf<FullScreen>(FullScreen.FullLyrics), nav.state.views)
        pressBack()
        assertEquals(emptyList<FullScreen>(), nav.state.views)
        leftMidSwipe()
        assertEquals(listOf<Page>(Page.Huddle()), nav.state.pages)
        pressBack()
        assertEquals(emptyList<Page>(), nav.state.pages)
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
    fun `a Back before a sheet has been in sight answers nothing and one after it does`() = runComposeUiTest {
        val back = DirectNavigationEventInput()
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        var away = 0
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner, LocalToasts provides rememberToastState(null)) {
                LyrifyTheme { LyrifySheet(onDismiss = { away++ }) { BasicText("Notes") } }
            }
        }
        untilInSight {
            assertEquals(0, away)
            back.backCompleted()
        }
        mainClock.advanceTimeBy(700)
        assertEquals(0, away)
        onNodeWithText("Notes").assertIsDisplayed()
        back.backCompleted()
        mainClock.advanceTimeBy(700)
        assertEquals(1, away)
    }

    @Test
    fun `Back over a sheet not in sight yet or one that must be answered is never the page's under it`() = runComposeUiTest {
        val back = DirectNavigationEventInput()
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        var page = 0
        var away = 0
        var busy by mutableStateOf(false)
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner, LocalToasts provides rememberToastState(null)) {
                PredictiveBack { events ->
                    events.collect {}
                    page++
                }
                LyrifyTheme { LyrifySheet(onDismiss = { away++ }, dismissible = !busy) { BasicText("Notes") } }
            }
        }
        untilInSight { back.backCompleted() }
        mainClock.autoAdvance = true
        busy = true
        waitForIdle()
        back.backCompleted()
        waitForIdle()
        swipe(back, NavigationEvent.EDGE_LEFT)
        back.backCompleted()
        waitForIdle()
        assertEquals(0 to 0, page to away)
        onNodeWithText("Notes").assertIsDisplayed()
    }

    /** A sheet that says Notes while [open], Back sent to it by [back], a fling in it by [inside]; and a scope that outlives it. */
    private fun ComposeUiTest.sheetToFling(back: DirectNavigationEventInput, inside: NestedScrollDispatcher, open: () -> Boolean, onDismiss: () -> Unit): CoroutineScope {
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        lateinit var outside: CoroutineScope
        setContent {
            outside = rememberCoroutineScope()
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner, LocalToasts provides rememberToastState(null)) {
                LyrifyTheme {
                    if (open()) LyrifySheet(onDismiss = onDismiss) { BasicText("Notes", Modifier.height(300.dp).nestedScroll(object : NestedScrollConnection {}, inside)) }
                }
            }
        }
        waitForIdle()
        return outside
    }

    @Test
    fun `a fling that waited for Back does not take the sheet from the finger that catches it`() = runComposeUiTest {
        val back = DirectNavigationEventInput()
        val inside = NestedScrollDispatcher()
        var away = 0
        val outside = sheetToFling(back, inside, { true }) { away++ }
        val notes = onNodeWithText("Notes")
        fun top() = notes.getUnclippedBoundsInRoot().top
        val rest = top()
        mainClock.autoAdvance = false
        runOnUiThread { back.backCompleted() }
        mainClock.advanceTimeByFrame()
        val fling = runOnUiThread { outside.launch { inside.dispatchPostFling(Velocity.Zero, Velocity.Zero) } }
        mainClock.advanceTimeByFrame()
        assertFalse(fling.isCompleted, "it didn't wait")
        notes.performTouchInput {
            down(center)
            repeat(2) { moveBy(Offset(0f, 60f)) }
        }
        mainClock.advanceTimeByFrame()
        val held = top()
        assertTrue(held > rest, "Back never slid it: $held, from $rest")
        repeat(20) {
            mainClock.advanceTimeByFrame()
            assertEquals(held, top(), "from under the finger, frame $it")
        }
        notes.performTouchInput {
            repeat(3) { moveBy(Offset(0f, -60f)) }
            up()
        }
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(Triple(true, 0, rest), Triple(fling.isCompleted, away, top()))
    }

    @Test
    fun `a fling that ends in a sheet as Back slides it away does not keep it there`() = runComposeUiTest {
        val back = DirectNavigationEventInput()
        val inside = NestedScrollDispatcher()
        var open by mutableStateOf(true)
        val outside = sheetToFling(back, inside, { open }) { open = false }
        // By a finger or not, the fling's end in frames after Back, and a second Back's after that, if any.
        val cases = listOf(false, true).flatMap { finger -> (0..3).flatMap { end -> listOf(null, 0, 1, 3).map { Triple(finger, end, it) } } }
        val after = cases.associateWith { (finger, end, second) ->
            open = true
            waitForIdle()
            mainClock.autoAdvance = false
            if (finger) swipe(back, NavigationEvent.EDGE_LEFT)
            runOnUiThread { back.backCompleted() }
            repeat(end) { mainClock.advanceTimeByFrame() }
            val fling = runOnUiThread { outside.launch { inside.dispatchPostFling(Velocity.Zero, Velocity.Zero) } }
            repeat(second ?: 3) { mainClock.advanceTimeByFrame() }
            // Without the wait this one is over in a frame. Material itself keeps a later one longer than the wait does.
            if (end == 1 && (second ?: 3) > 1) assertFalse(fling.isCompleted, "it didn't wait, by a finger $finger, a second Back after $second")
            if (second != null) runOnUiThread { back.backCompleted() }
            mainClock.autoAdvance = true
            waitForIdle()
            fling.isCompleted to open
        }
        assertEquals(after.mapValues { true to false }, after)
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
