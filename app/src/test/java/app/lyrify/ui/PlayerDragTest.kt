package app.lyrify.ui

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The player dragged down from anywhere on it (DR1, user request 2026-11-17), as pure rules: a finger nothing under it
 * took drags the player once it has gone down first past 12 dp, never sideways, up, or from the system's gesture edge; a
 * list already at its top hands a finger's pull down over, and takes a push back up only once the player is home; let
 * go, the player closes past a quarter of its height or on a fling down, else springs back. What on the player only
 * acts once it is clearly not that drag: the seek buttons, the seek bar and the A-B handles (review 2026-11-17).
 */
class PlayerDragTest {
    @Test
    fun `a finger anywhere on the player that goes down first past 12 dp drags it`() {
        // Not yet past the lock: wait and see.
        assertEquals(SheetDrag.WAIT, playerSwipe(dx = 3f, dy = 11f, inEdge = false))
        assertEquals(SheetDrag.WAIT, playerSwipe(dx = 0f, dy = -11f, inEdge = false))
        // Down, more than sideways: the player follows.
        assertEquals(SheetDrag.TAKE, playerSwipe(dx = 5f, dy = 13f, inEdge = false))
        assertEquals(SheetDrag.TAKE, playerSwipe(dx = -30f, dy = 31f, inEdge = false))
    }

    @Test
    fun `sideways or up, the finger is left to what is under it, the cover's skip and the seek bar included`() {
        assertEquals(SheetDrag.LEAVE, playerSwipe(dx = -13f, dy = 4f, inEdge = false))
        assertEquals(SheetDrag.LEAVE, playerSwipe(dx = 20f, dy = 19f, inEdge = false))
        assertEquals(SheetDrag.LEAVE, playerSwipe(dx = 0f, dy = -13f, inEdge = false))
    }

    @Test
    fun `a finger landing in the system's gesture edge is the system's back, never the player's drag`() {
        assertEquals(SheetDrag.LEAVE, playerSwipe(dx = 0f, dy = 200f, inEdge = true))
        assertEquals(SheetDrag.LEAVE, playerSwipe(dx = 0f, dy = 0f, inEdge = true))
        // Nor a list's pull under it.
        assertEquals(0f, listPull(available = 40f, scrolled = false, byFinger = true, held = false), 0f)
    }

    @Test
    fun `a list already at its top hands a finger's pull down to the player`() {
        // At its top the list uses none of the pull: all of it moves the player.
        assertEquals(40f, listPull(available = 40f, scrolled = false, byFinger = true, held = true), 0f)
        // Down the lyrics the list uses it all: nothing is left over.
        assertEquals(0f, listPull(available = 0f, scrolled = false, byFinger = true, held = true), 0f)
        // A push up is the list's.
        assertEquals(0f, listPull(available = -40f, scrolled = false, byFinger = true, held = true), 0f)
    }

    @Test
    fun `a list that scrolled since the finger landed keeps the whole drag, and a fling never pulls the player`() {
        // Scrolled back to its top in this drag: what is left goes nowhere, as a sheet's content keeps such a drag.
        assertEquals(0f, listPull(available = 40f, scrolled = true, byFinger = true, held = true), 0f)
        // A fling reaching the top never drags the player down.
        assertEquals(0f, listPull(available = 40f, scrolled = false, byFinger = false, held = true), 0f)
    }

    @Test
    fun `pushed back up, the player goes home first and the list scrolls only with what is left`() {
        // Pulled 30 px down: a push of 50 takes the player home, 20 is left for the list.
        assertEquals(-30f, listPush(available = -50f, pulled = 30f, byFinger = true), 0f)
        assertEquals(-10f, listPush(available = -10f, pulled = 30f, byFinger = true), 0f)
        // Home, or not pulled by a list: the list scrolls as ever.
        assertEquals(0f, listPush(available = -10f, pulled = 0f, byFinger = true), 0f)
        // A pull down goes to the list first (at its top it is left over, listPull).
        assertEquals(0f, listPush(available = 10f, pulled = 30f, byFinger = true), 0f)
        assertEquals(0f, listPush(available = -10f, pulled = 30f, byFinger = false), 0f)
    }

    @Test
    fun `the fling after a list's pull is the player's, whether it comes before or after the player sees the lift`() {
        // After the lift: the pull was let go of.
        assertTrue(listFling(letGo = true, pulling = false, pulled = 0f))
        // Before the player has seen the lift (the list handles the same lift first): the pull is still on (review 2026-11-17).
        assertTrue(listFling(letGo = false, pulling = true, pulled = 30f))
        // A pull pushed back home, or a plain scroll: the list flings.
        assertFalse(listFling(letGo = false, pulling = true, pulled = 0f))
        assertFalse(listFling(letGo = false, pulling = false, pulled = 0f))
    }

    @Test
    fun `let go, a drag from anywhere or a list's pull closes the player past a quarter of its height or on a fling down`() {
        val height = 2000f
        val fling = 2400f
        assertFalse(dragCloses(offset = 499f, velocity = 0f, height = height, fling = fling))
        assertTrue(dragCloses(offset = 501f, velocity = 0f, height = height, fling = fling))
        assertTrue(dragCloses(offset = 60f, velocity = 2500f, height = height, fling = fling))
        // Pushed back home before the lift, a fling down from there leaves it.
        assertFalse(dragCloses(offset = 0f, velocity = 2500f, height = height, fling = fling))
    }

    // The queue's swipe up from the bottom of the player (PQ1, user feedback 2026-11-25 items 87, 120 and 121)

    @Test
    fun `Android's bottom gesture area starts above the larger of the navigation bar and the system gestures, with gestures or 3 buttons`() {
        // Gesture navigation: a thin bar, a taller gesture area.
        assertEquals(2316f, systemBottomTop(height = 2400f, navigation = 63f, gestures = 84f), 0f)
        // 3-button navigation: the buttons' bar, no gesture area of its own.
        assertEquals(2274f, systemBottomTop(height = 2400f, navigation = 126f, gestures = 0f), 0f)
        // Nothing at the bottom (a phone on its side with the bar at the side).
        assertEquals(1080f, systemBottomTop(height = 1080f, navigation = 0f, gestures = 0f), 0f)
    }

    @Test
    fun `a finger on the player's bottom part that goes up first past 12 dp drags the queue up`() {
        val top = 2316f
        assertEquals(SheetDrag.WAIT, queueSwipe(dx = 2f, dy = -11f, landedY = 2200f, systemTop = top))
        assertEquals(SheetDrag.TAKE, queueSwipe(dx = 4f, dy = -13f, landedY = 2200f, systemTop = top))
        assertEquals(SheetDrag.TAKE, queueSwipe(dx = -20f, dy = -21f, landedY = 2315f, systemTop = top))
    }

    @Test
    fun `down or sideways the finger is the player's drag or a button's, never the queue's`() {
        val top = 2316f
        assertEquals(SheetDrag.LEAVE, queueSwipe(dx = 0f, dy = 13f, landedY = 2200f, systemTop = top))
        assertEquals(SheetDrag.LEAVE, queueSwipe(dx = -14f, dy = -3f, landedY = 2200f, systemTop = top))
        // The player's own drag down still takes it from there.
        assertEquals(SheetDrag.TAKE, playerSwipe(dx = 0f, dy = 13f, inEdge = false))
    }

    @Test
    fun `a finger landing in Android's bottom gesture area is Home or the system's buttons, never the queue's swipe`() {
        val top = 2316f
        assertEquals(SheetDrag.LEAVE, queueSwipe(dx = 0f, dy = -40f, landedY = top, systemTop = top))
        assertEquals(SheetDrag.LEAVE, queueSwipe(dx = 0f, dy = -200f, landedY = 2390f, systemTop = top))
        assertEquals(SheetDrag.LEAVE, queueSwipe(dx = 0f, dy = 0f, landedY = 2390f, systemTop = top))
    }

    // The queue follows the finger (PQ2, user feedback 2026-11-26 item 134): its panel rises with the finger pixel for
    // pixel and settles open or shut on release, by where it is and how fast it was let go.

    @Test
    fun `the queue's panel rests open at 0 and shut its own height down, its top at the window's foot`() {
        val anchors = queueAnchors(closed = 2000f)
        assertEquals(0f, anchors.positionOf(true), 0f)
        assertEquals(2000f, anchors.positionOf(false), 0f)
        assertEquals(true, anchors.closestAnchor(999f))
        assertEquals(false, anchors.closestAnchor(1001f))
    }

    @Test
    fun `how open the queue is goes with its panel, from shut to open, and is shut before it is laid out`() {
        assertEquals(0f, queueShare(offset = 2000f, closed = 2000f), 0f)
        assertEquals(1f, queueShare(offset = 0f, closed = 2000f), 0f)
        assertEquals(0.25f, queueShare(offset = 1500f, closed = 2000f), 0.0001f)
        assertEquals(0.5f, queueShare(offset = 1000f, closed = 2000f), 0.0001f)
        // Nothing laid out yet (no anchors: the offset is NaN, or nothing to go): shut.
        assertEquals(0f, queueShare(offset = Float.NaN, closed = 2000f), 0f)
        assertEquals(0f, queueShare(offset = 0f, closed = 0f), 0f)
        assertEquals(0f, queueShare(offset = Float.NaN, closed = Float.NaN), 0f)
    }

    @Test
    fun `let go slowly, the queue settles open past half way up and shut short of it`() {
        val closed = 2000f
        val fling = 2400f
        assertTrue(queueSettlesOpen(offset = 999f, closed = closed, velocity = 0f, fling = fling))
        assertFalse(queueSettlesOpen(offset = 1001f, closed = closed, velocity = 0f, fling = fling))
        // A slow drift either way still goes by where it is.
        assertTrue(queueSettlesOpen(offset = 900f, closed = closed, velocity = 2000f, fling = fling))
        assertFalse(queueSettlesOpen(offset = 1100f, closed = closed, velocity = -2000f, fling = fling))
        assertTrue(queueSettlesOpen(offset = 0f, closed = closed, velocity = 0f, fling = fling))
        assertFalse(queueSettlesOpen(offset = closed, closed = closed, velocity = 0f, fling = fling))
    }

    @Test
    fun `flung up the queue opens from anywhere, flung down it shuts from anywhere`() {
        val closed = 2000f
        val fling = 2400f
        assertTrue(queueSettlesOpen(offset = 1900f, closed = closed, velocity = -2500f, fling = fling))
        assertFalse(queueSettlesOpen(offset = 100f, closed = closed, velocity = 2500f, fling = fling))
    }

    @Test
    fun `the queue's panel follows the finger pixel for pixel, never past open nor below shut`() = runTest {
        val queue = QueueDrag(backgroundScope)
        queue.anchor(2000f)
        runCurrent()
        assertEquals(2000f, queue.state.offset, 0f)
        // Up from the strip: the lock's 13 px, then each move as it comes.
        queue.follow(-13f)
        runCurrent()
        assertEquals(1987f, queue.state.offset, 0f)
        queue.follow(-400f)
        runCurrent()
        assertEquals(1587f, queue.state.offset, 0f)
        queue.follow(150f)
        runCurrent()
        assertEquals(1737f, queue.state.offset, 0f)
        queue.follow(-5000f)
        runCurrent()
        assertEquals(0f, queue.state.offset, 0f)
        queue.follow(9000f)
        runCurrent()
        assertEquals(2000f, queue.state.offset, 0f)
    }

    @Test
    fun `flung hard up from near open, the queue settles open on a spring that never runs past it`() = runTest {
        // Review 2026-11-26: the spring took the finger's speed straight through dragTo, so a hard fling ran the panel
        // past open (above where it shows whole) and back. Critically damped from 300 px at 12,500 px/s it would dip
        // about 48 px past 0.
        val seen = mutableListOf<Float>()
        lateinit var queue: QueueDrag
        val clock = object : MonotonicFrameClock {
            var now = 0L

            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                now += 16_000_000L
                return onFrame(now).also { seen += queue.state.offset }
            }
        }
        queue = QueueDrag(CoroutineScope(backgroundScope.coroutineContext + clock))
        queue.anchor(2000f)
        runCurrent()
        queue.follow(-1700f)
        runCurrent()
        queue.settle(open = true, velocity = -12_500f)
        runCurrent()
        assertTrue(queue.state.currentValue)
        assertEquals(0f, queue.state.offset, 0f)
        assertTrue("ran past open: ${seen.min()}", seen.min() >= 0f)
        // Flung hard down from near shut, it never goes below shut either.
        seen.clear()
        queue.follow(1700f)
        runCurrent()
        queue.settle(open = false, velocity = 12_500f)
        runCurrent()
        assertFalse(queue.state.currentValue)
        assertEquals(2000f, queue.state.offset, 0f)
        assertTrue("ran past shut: ${seen.max()}", seen.max() <= 2000f)
    }

    @Test
    fun `KJB never takes the bottom edge from Android, with no gesture exclusion, and the strip sits above both insets`() {
        val player = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerScreen.kt").readText()
        val frame = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerFrame.kt").readText()
        assertFalse((player + frame).contains("systemGestureExclusion"))
        assertTrue(frame.contains("WindowInsets.mandatorySystemGestures"))
        assertTrue(frame.contains("WindowInsets.navigationBars"))
    }

    // Review 2026-11-17: a drag down that starts on a seek button, the seek bar or an A-B handle is the player's

    @Test
    fun `a seek button jumps on a tap, never on a drag down or a finger the player took, and waits while pressed`() {
        assertEquals(SeekPress.WAIT, seekPress(Offset(3f, 4f), lifted = false, consumed = false))
        assertEquals(SeekPress.JUMP, seekPress(Offset(3f, 4f), lifted = true, consumed = false))
        // A drag down from it is the player's once it has gone down first past 12 dp: no jump, then or at the lift.
        assertEquals(SeekPress.NONE, seekPress(Offset(2f, 13f), lifted = false, consumed = false))
        assertEquals(SeekPress.NONE, seekPress(Offset(2f, 40f), lifted = true, consumed = false))
        // Sliding off sideways or up is no tap either.
        assertEquals(SeekPress.NONE, seekPress(Offset(-25f, 0f), lifted = true, consumed = false))
        assertEquals(SeekPress.NONE, seekPress(Offset(0f, -13f), lifted = true, consumed = false))
        // The player's drag took it first: nothing.
        assertEquals(SeekPress.NONE, seekPress(Offset(0f, 10f), lifted = false, consumed = true))
    }

    @Test
    fun `a tap that drifts past the touch slop but short of the player's 12 dp lock still jumps`() {
        // Review 2026-11-18: past the 8 dp touch slop the button let go, and short of 12 dp the player had not taken the
        // finger, so a lift there did nothing. Until the player takes the finger or it slides off, it is a press.
        assertEquals(SeekPress.JUMP, seekPress(Offset(0f, 10f), lifted = true, consumed = false))
        assertEquals(SeekPress.JUMP, seekPress(Offset(9f, 9f), lifted = true, consumed = false))
        assertEquals(SeekPress.JUMP, seekPress(Offset(-11f, 3f), lifted = true, consumed = false))
        assertEquals(SeekPress.WAIT, seekPress(Offset(0f, 11f), lifted = false, consumed = false))
    }

    @Test
    fun `the seek bar and the A-B handles take a sideways drag and leave a mostly vertical one to the player`() {
        val slop = 18f
        assertEquals(SheetDrag.WAIT, sidewaysDrag(Offset(10f, 10f), slop))
        assertEquals(SheetDrag.TAKE, sidewaysDrag(Offset(30f, 4f), slop))
        // 45 degrees still seeks.
        assertEquals(SheetDrag.TAKE, sidewaysDrag(Offset(-20f, 20f), slop))
        // Mostly down, even when the sideways wobble alone has passed the slop (the old detector took that one).
        assertEquals(SheetDrag.LEAVE, sidewaysDrag(Offset(19f, 24f), slop))
        assertEquals(SheetDrag.LEAVE, sidewaysDrag(Offset(3f, 30f), slop))
        assertEquals(SheetDrag.LEAVE, sidewaysDrag(Offset(3f, -30f), slop))
    }

    @Test
    fun `once a sideways drag is taken, every move of it counts to the lift, not only the first`() {
        // Review 2026-11-18: the move was read after the change was consumed, and a consumed change reports none, so an
        // A-B handle stopped following the finger once it had passed the slop.
        var x = 100f
        var dragged = 0f
        repeat(4) { frame ->
            val change = PointerInputChange(PointerId(1L), uptimeMillis = 16L * (frame + 1), position = Offset(x + 30f, 52f), pressed = true, previousUptimeMillis = 16L * frame, previousPosition = Offset(x, 50f), previousPressed = true, isInitiallyConsumed = false)
            dragged += change.takeMoveX()
            // Still taken: nothing under the bar or the handle sees it.
            assertTrue(change.isConsumed)
            x += 30f
        }
        assertEquals(120f, dragged, 0f)
    }
}
