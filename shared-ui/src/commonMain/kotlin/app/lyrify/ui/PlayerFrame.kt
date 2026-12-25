@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.lyrify.player.PlayerUi
import app.lyrify.settings.LibrarySettings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.player_next_open
import app.lyrify.sharedui.player_pane
import app.lyrify.sharedui.player_queue_open
import app.lyrify.sharedui.queue_close
import app.lyrify.sharedui.queue_title
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

// The player's frame, which a drag down closes, and the queue's panel over it, which a swipe up from the player's foot
// brings. PlayerView (PlayerScreen.kt) lays them out; the drags' rules are PlayerRules.kt's and Transitions.kt's.

/**
 * The player's frame, around all of it: dragged down from anywhere on it, it follows the finger, shrinking and rounding
 * as it goes ([dragPeek]; with reduced motion it stays put and fades instead, so a drag never closes it unseen), and let
 * go it closes ([onClose]) or springs back ([PlayerDrag]). Closing into the Now bar, the drag is held where the finger
 * left it and goes as the card closes ([closeHeld]), so the player carries on from there into the bar. Whatever on the
 * player takes a drag first keeps it: the seek bar, the A-B handles, the cover's sideways swipe, a list scrolling; a list
 * already at its top hands a pull down over. A finger landing in the system's gesture edge is the system's back. For
 * TalkBack it is a pane named Player; its dismiss is on the chevron ([PlayerCloseButton]), the node TalkBack focuses.
 */
@Composable
fun PlayerFrame(onClose: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    val drag = remember(scope) { PlayerDrag(scope) }
    val density = LocalDensity.current
    val fling = with(density) { DRAG_FLING_DP.dp.toPx() }
    val momentum = with(density) { CLOSE_MOMENTUM_DP.dp.toPx() }
    val container = LocalContainer.current
    val close by rememberUpdatedState(onClose)
    val letGo = rememberUpdatedState { drag.lift(fling, momentum, container, reduced, close) }
    // Shown again while it was leaving (opened again at once), the player comes back whole.
    val headed = LocalLayerHeaded.current
    LaunchedEffect(headed) {
        if (!headed) return@LaunchedEffect
        container?.rest(scope)
        drag.reset()
    }
    // The cover, drawn above everything while the transform runs, takes the frame's drag shrink from here (containerCover).
    DisposableEffect(container, drag) {
        if (container != null) container.frameScale = { drag.peek(container).scale }
        onDispose { container?.frameScale = { 1f } }
    }
    // The system's gesture edges (back), in the window, and where the player sits in it: a finger landing there is the system's.
    val direction = LocalLayoutDirection.current
    val gestures = WindowInsets.systemGestures
    val window = LocalWindowInfo.current
    val origin = remember { Kept(Offset.Zero) }
    val edge = rememberUpdatedState { at: Offset ->
        inGestureEdge(origin.value.x + at.x, window.containerSize.width.toFloat(), gestures.getLeft(density, direction).toFloat(), gestures.getRight(density, direction).toFloat())
    }
    val pane = stringResource(Res.string.player_pane)
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { drag.height = it.height.toFloat() }
            .onGloballyPositioned { origin.value = it.positionInWindow() }
            .graphicsLayer {
                if (reduced) {
                    alpha = reducedDragAlpha(drag.offset.value, size.height)
                    return@graphicsLayer
                }
                val peek = drag.peek(container)
                translationY = peek.shiftY
                scaleX = peek.scale
                scaleY = peek.scale
                shape = RoundedCornerShape(PEEK_CORNER * peek.corner)
                clip = peek.corner > 0f
            }
            .nestedScroll(drag.lists)
            .pointerInput(drag) { dragsDown(drag, edge = { edge.value(it) }, letGo = { letGo.value() }) }
            .semantics { paneTitle = pane }
            .background(MaterialTheme.colorScheme.background),
        content = content,
    )
}

/**
 * The player's bottom part, from just above Previous and Play down to the queue's handle under the second row (user
 * feedback 2026-11-25, items 87, 120 and 121; the dash alone since fx10, the next song said to TalkBack only): a finger
 * landing on it that goes up first ([queueSwipe]) brings the queue up with it pixel for pixel ([QueueDrag.follow], user
 * feedback 2026-11-26 item 134), and let go it settles open or shut ([QueueDrag.lift]), as YouTube Music's does; a tap
 * on the handle opens it too, and the Queue button stays its twin.
 * Android's Home gesture is never KJB's: the handle sits above both the navigation bar and the system gestures' bottom
 * insets, nothing is excluded from Android's gestures, and a finger landing in that area ([systemBottomTop]) is left
 * alone, with gestures or 3 buttons alike. A drag down, or sideways, stays the player's drag ([PlayerFrame]) and the
 * buttons'.
 */
@Composable
fun QueueSwipe(ui: PlayerUi, names: LibrarySettings, queue: QueueDrag, controls: @Composable ColumnScope.() -> Unit) {
    val window = LocalWindowInfo.current
    val navigation = WindowInsets.navigationBars
    val gestures = WindowInsets.mandatorySystemGestures
    val place = remember { Kept<LayoutCoordinates?>(null) }
    Column(
        Modifier
            .onGloballyPositioned { place.value = it }
            .pointerInput(queue) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val systemTop = systemBottomTop(window.containerSize.height.toFloat(), navigation.getBottom(this).toFloat(), gestures.getBottom(this).toFloat())
                    // The finger read in the window, where the panel is drawn: the player under it shrinks back as the
                    // queue comes up, so a move read here would run ahead of the finger (review 2026-11-26).
                    val landedY = place.value?.localToWindow(down.position)?.y ?: down.position.y
                    var lastY = landedY
                    queue.land(down, inEdge = false)
                    var moved = Offset.Zero
                    var mine = SheetDrag.WAIT
                    while (mine != SheetDrag.LEAVE) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        queue.track(change)
                        if (!change.pressed) break
                        val y = place.value?.localToWindow(change.position)?.y ?: change.position.y
                        if (mine == SheetDrag.WAIT) {
                            // Taken first by something under it (a seek button held): theirs to the lift.
                            if (change.isConsumed) {
                                mine = SheetDrag.LEAVE
                            } else {
                                moved += change.positionChange()
                                mine = queueSwipe(moved.x / density, moved.y / density, landedY, systemTop)
                                // Taken: the queue comes up from where the finger is, the lock's 12 dp included.
                                if (mine == SheetDrag.TAKE) queue.follow(y - landedY)
                            }
                        } else {
                            queue.follow(y - lastY)
                        }
                        lastY = y
                        if (mine == SheetDrag.TAKE) change.consume()
                    }
                    if (mine == SheetDrag.TAKE) queue.lift(DRAG_FLING_DP.dp.toPx())
                }
            },
    ) {
        controls()
        val title = upNext(ui.queue, ui.repeat)?.let { playingTitle(it, live = null, ui.library, names) }
        val label = if (title != null) stringResource(Res.string.player_next_open, title) else stringResource(Res.string.player_queue_open)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                // Above Android's gesture area where it is taller than the navigation bar the player already keeps clear of.
                .windowInsetsPadding(WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom))
                .padding(bottom = 6.dp)
                .clip(RoundedCornerShape(12.dp))
                // Slimmer than 48 dp to see; Compose still takes a touch 48 dp tall around it, the buttons above keeping theirs.
                .clickable(role = Role.Button, onClick = queue::open)
                .semantics { contentDescription = label }
                .height(QUEUE_HANDLE),
        ) {
            Box(Modifier.size(32.dp, 3.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.55f), CircleShape))
        }
    }
}

/**
 * The queue over the player ([QueueDrag], user feedback 2026-11-26 item 134; mockup player/preview-player-queue-v1.html,
 * .qpanel): a panel from under the status bar to above the navigation bar, 8 dp in, that follows the finger up from the
 * player's bottom part ([QueueSwipe]) and down from its top or its list at its top, over the player dimmed behind it.
 * Drawn beside the player's frame ([PlayerFrame]), never in it, so the player's own drag down and its lists never see a
 * finger on the queue. Shut, nothing of it is drawn or composed but the room it measures ([QueueDrag.anchor]); shown, the
 * dim takes every touch off the panel and a tap on it shuts it (.qdim), as back does; a finger landing in Android's
 * bottom gesture area ([systemBottomTop]) never moves it (items 120 and 121), and TalkBack goes to its handle in a pane
 * named Queue with a dismiss. [content] fills it under its handle.
 */
@Composable
fun QueuePanel(queue: QueueDrag, content: @Composable () -> Unit) {
    // Open, it shows whole from under the status bar: from there to the window's foot is the way it goes shut.
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top)).padding(top = QUEUE_GAP).onSizeChanged { queue.anchor(it.height.toFloat()) })
    if (!queue.shown) return
    BackHandler(onBack = queue::close)
    // Its sheet comes the frame after it shows: the frame a drag starts in moves the panel alone, never held up building
    // the whole list (u2fix).
    var filled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { filled = true }
    val chrome = LocalChromeColors.current
    val colors = MaterialTheme.colorScheme
    val pane = stringResource(Res.string.queue_title)
    val window = LocalWindowInfo.current
    val navigation = WindowInsets.navigationBars
    val gestures = WindowInsets.mandatorySystemGestures
    val place = remember { Kept<LayoutCoordinates?>(null) }
    // What TalkBack had on the player (the queue's handle, the Queue button) leaves its tree as the queue shows.
    val handle = remember { FocusRequester() }
    LaunchedEffect(Unit) { handle.requestFocus() }
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(chrome.scrim, alpha = queue.share) }
            .clickable(interactionSource = null, indication = null, onClickLabel = stringResource(Res.string.queue_close), onClick = queue::close),
    )
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
            .padding(top = QUEUE_GAP)
            .padding(horizontal = QUEUE_GAP)
            .navigationBarsPadding()
            .padding(bottom = QUEUE_GAP)
            .graphicsLayer { translationY = queue.state.offset.takeUnless { it.isNaN() } ?: size.height }
            .onGloballyPositioned { place.value = it }
            .nestedScroll(queue.lists)
            .pointerInput(queue) {
                dragsDown(
                    queue,
                    edge = { at ->
                        val y = place.value?.localToWindow(at)?.y ?: at.y
                        y >= systemBottomTop(window.containerSize.height.toFloat(), navigation.getBottom(this).toFloat(), gestures.getBottom(this).toFloat())
                    },
                    letGo = { queue.lift(DRAG_FLING_DP.dp.toPx()) },
                )
            }
            .shadow(16.dp, RoundedCornerShape(32.dp), ambientColor = chrome.shadow, spotColor = chrome.shadow)
            .background(chrome.sheet, RoundedCornerShape(32.dp))
            .semantics {
                paneTitle = pane
                dismiss {
                    queue.close()
                    true
                }
            },
    ) {
        Box(
            Modifier
                .align(Alignment.CenterHorizontally)
                .focusRequester(handle)
                .focusable()
                .semantics { contentDescription = pane }
                .padding(vertical = 12.dp)
                .size(36.dp, 4.dp)
                .background(colors.onSurfaceVariant.copy(alpha = 0.4f), CircleShape),
        )
        if (filled) CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}

/**
 * Each finger on the player, seen after everything on it has had it (the Main pass, children first): one that nothing
 * took and that goes down first ([playerSwipe]) drags [drag] (the player, or the queue over it), every move of it the
 * drag's from then on; its lift, or that of a finger whose list handed its pull over ([DownDrag.lists]), lets go
 * ([letGo]). A finger landing in the system's gesture [edge] is left alone.
 */
private suspend fun PointerInputScope.dragsDown(drag: DownDrag, edge: (Offset) -> Boolean, letGo: () -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val inEdge = edge(down.position)
        drag.land(down, inEdge)
        var moved = Offset.Zero
        var mine = SheetDrag.WAIT
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            drag.track(change)
            if (!change.pressed) break
            if (mine == SheetDrag.WAIT) {
                // Taken first by something on it (the seek bar, the cover's skip, a list): it is theirs to the lift.
                if (change.isConsumed) {
                    mine = SheetDrag.LEAVE
                } else {
                    moved += change.positionChange()
                    mine = playerSwipe(moved.x / density, moved.y / density, inEdge)
                }
            }
            if (mine == SheetDrag.TAKE) {
                drag.follow(change.positionChangeIgnoreConsumed().y)
                change.consume()
            }
        }
        letGo()
    }
}

/**
 * Something a finger drags down on the player ([dragsDown]) or a list at its top pulls down ([lists]): the player itself
 * ([PlayerDrag]) or the queue over it ([QueueDrag]). It follows the finger from where it is drawn ([drawn]), never above
 * where it rests (0) nor below [most], and [letGo] tells the speed the finger left it at.
 */
@HiddenFromObjC
@Stable
abstract class DownDrag {
    private val tracker = VelocityTracker()

    // Where the finger landed and its own moves since, for its speed; up to 4% ahead on what shrinks as it is dragged.
    private var tracked = Offset.Zero

    // The finger on it: whether it landed outside the gesture edges (only then may a list hand its pull over), whether
    // the list under it has scrolled since, whether it follows the finger and by a list's pull, and how far down it has
    // taken it (ahead of the frame drawn).
    private var held = false
    private var scrolled = false
    protected var dragging = false
    protected var byList = false
    protected var at = 0f

    // A list's pull let go at the lift: the list's fling, before the lift is seen here or after, is the drag's ([listFling]).
    private var flingTaken = false

    /** Where it is drawn now, px down from where it rests. */
    protected abstract val drawn: Float

    /** The furthest down it goes, px. */
    protected open val most: Float get() = Float.POSITIVE_INFINITY

    /** Draws it [to] px down. */
    protected abstract fun moveTo(to: Float)

    /** A finger lands, in the system's gesture edge ([inEdge]) or not: nothing is taken yet. */
    fun land(down: PointerInputChange, inEdge: Boolean) {
        held = !inEdge
        scrolled = false
        flingTaken = false
        tracker.resetTracking()
        tracker.addPointerInputChange(down)
        tracked = down.position
    }

    /** Each move of that finger, whoever takes it: the speed it lets go at. */
    fun track(change: PointerInputChange) {
        tracked += change.positionChangeIgnoreConsumed()
        tracker.addFinger(change, tracked)
    }

    /** [dy] px further down (up when negative), between where it rests and [most]; returns how far it went. */
    fun follow(dy: Float): Float {
        val from = if (dragging) at else drawn
        dragging = true
        at = (from + dy).coerceIn(0f, most)
        moveTo(at)
        return at - from
    }

    /** The finger lifts: the speed (px/s, down positive) a drag, its own or a list's pull, let go at; null with none. */
    protected fun letGo(): Float? {
        held = false
        if (!dragging) return null
        val velocity = tracker.calculateVelocity().y
        tracker.resetTracking()
        flingTaken = byList && at > 0f
        dragging = false
        byList = false
        return velocity
    }

    /** A list on it: pulled down at its top, it moves the drag ([listPull]); pushed back up, the drag goes home first ([listPush]). */
    val lists = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            val push = listPush(available.y, if (byList) at else 0f, byFinger = source == NestedScrollSource.UserInput)
            return if (push == 0f) Offset.Zero else Offset(0f, follow(push))
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed.y != 0f) scrolled = true
            val pull = listPull(available.y, scrolled, byFinger = source == NestedScrollSource.UserInput, held = held)
            if (pull == 0f) return Offset.Zero
            byList = true
            return Offset(0f, follow(pull))
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (!listFling(flingTaken, byList, at)) return Velocity.Zero
            flingTaken = false
            return available
        }
    }
}

/**
 * The player dragged down ([PlayerFrame]): by a finger nothing on it took ([follow]), or by a list at its top pulled
 * further down ([lists]). It follows the finger ([dragPeek]); let go, it closes past a quarter of its [height] or on a
 * fling down ([dragCloses]), else springs back on [Motion.close] at the finger's speed. Closing into the Now bar, it is
 * held where the finger left it and the container transform takes it on with the finger's speed ([Container.letGo]);
 * falling away, it leaves from where the finger left it ([dragLetGo]).
 */
@Stable
private class PlayerDrag(private val scope: CoroutineScope) : DownDrag() {
    val offset = Animatable(0f)
    var height = 0f

    override val drawn: Float get() = offset.value

    override fun moveTo(to: Float) {
        scope.launch { offset.snapTo(to) }
    }

    /** How the frame draws the drag closing into the bar with [container] ([Container.held]), or as it is with none. */
    fun peek(container: Container?): Peek = container?.held(offset.value, height) ?: dragPeek(offset.value, height)

    /**
     * The finger lifts: a drag, its own or a list's pull, lets go ([dragLetGo]), handing its speed to the [container]
     * transform when it closes into the Now bar, at most [momentum] px/s.
     */
    fun lift(fling: Float, momentum: Float, container: Container?, reduced: Boolean, close: () -> Unit) {
        val velocity = letGo() ?: return
        when (dragLetGo(dragCloses(at, velocity, height, fling), intoBar = container != null, reduced = reduced)) {
            DragLetGo.BACK -> scope.launch { offset.animateTo(0f, Motion.close(), initialVelocity = velocity) }
            DragLetGo.INTO_BAR -> {
                container?.letGo(closeVelocity(velocity, momentum), scope)
                close()
            }
            DragLetGo.AWAY -> close()
        }
    }

    /** Back to where it rests, as the player shows again. */
    suspend fun reset() {
        dragging = false
        byList = false
        if (offset.value != 0f) offset.animateTo(0f, Motion.close())
    }
}

/**
 * The queue over the player (PQ2, user feedback 2026-11-26 item 134, as YouTube Music's): its panel ([QueuePanel]) rises
 * with a finger swiping up from the player's bottom part ([QueueSwipe]) and goes down with one dragging it down, from
 * its top or from its list at its top ([dragsDown], [lists]), pixel for pixel; let go, it settles open or shut by where
 * it is and the finger's speed ([queueSettlesOpen]) on a spring that carries that speed on. Its [state] rests on two
 * anchors ([queueAnchors]) set from where the panel shows ([anchor]).
 */
@HiddenFromObjC
@Stable
class QueueDrag(private val scope: CoroutineScope) : DownDrag() {
    val state = AnchoredDraggableState(initialValue = false)

    override val most: Float get() = state.anchors.positionOf(false).takeUnless { it.isNaN() } ?: 0f

    override val drawn: Float get() = state.offset.takeUnless { it.isNaN() } ?: most

    /** How open it is, 0 to 1 ([queueShare]); read where it is drawn, as it changes every frame of a drag. */
    val share: Float get() = queueShare(state.offset, most)

    /** Whether the panel shows: open, opening, or on its way, up or down; changes only as it starts and ends. */
    val shown: Boolean by derivedStateOf { state.targetValue || share > 0f }

    override fun moveTo(to: Float) {
        // Before the panel is laid out there is nowhere to go.
        if (state.anchors.size == 0) return
        scope.launch { state.anchoredDrag { dragTo(to) } }
    }

    /** The panel's room, [closed] px from where it shows whole to the window's foot: the way it goes shut. */
    fun anchor(closed: Float) = state.updateAnchors(queueAnchors(closed), state.targetValue)

    /** The finger lifts: a drag lets go, open past half way or flung up, else shut ([queueSettlesOpen]); [fling] px/s. */
    fun lift(fling: Float) {
        val velocity = letGo() ?: return
        settle(queueSettlesOpen(at, most, velocity, fling), velocity)
    }

    /** Opens it (the queue's handle tapped, the Queue button). */
    fun open() = settle(open = true, velocity = 0f)

    /** Shuts it (back, a tap on the dim around it, a song's page opened from it). */
    fun close() = settle(open = false, velocity = 0f)

    /**
     * Settles open or shut from where it is, at [velocity] px/s (down positive), on [Motion.close]. Flung hard at an
     * anchor the spring would run past it and back; the panel stops there instead, never above open nor below shut.
     */
    fun settle(open: Boolean, velocity: Float) {
        scope.launch {
            state.anchoredDrag(open) { anchors, target ->
                animate(state.requireOffset(), anchors.positionOf(target), velocity, Motion.close()) { value, speed -> dragTo(value.coerceIn(0f, most), speed) }
            }
        }
    }
}

/** The queue's handle at the player's foot: the dash alone (fx10, the owner's 4.2 r7), the next song for TalkBack only. */
private val QUEUE_HANDLE = 16.dp

/** How much the player shrinks back behind the queue open (.pbody, 6%). */
@HiddenFromObjC
const val QUEUE_BEHIND_SHRINK: Float = 0.06f

/** The queue's panel's room from the status bar, the screen's sides and the navigation bar (.qpanel, 8 px). */
private val QUEUE_GAP = 8.dp
