@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import app.lyrify.settings.DockTab
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.roundToInt
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Above the gesture area: the toast slot, then (in [slot]) the Now bar and the dock, or a page's [selection] bar in
 * their place, faded through as selection starts and ends; nothing while the keyboard is up or a full screen shows (the
 * message stays). The chrome slides as a whole and never resizes while it moves, so the room it takes at the bottom
 * (what pages pad by) changes once, not on every frame. The Now bar's visibility is one end of the player's container
 * transform ([LocalContainer]), and it tells the other end where the bar sits ([barTop]). [hidden] (Hide while
 * scrolling): the dock slides away and fades, the Now bar and the message move down into its place, all by placement
 * only, so the room pages pad by stays the same and their last row stays in reach; with reduced motion nothing slides
 * (the dock fades, the Now bar is put there). Hidden, the dock takes no touch and says nothing to TalkBack. [previewed]:
 * a back swipe takes the page off a view under it, and the bar and the dock stay on the page until it has gone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
@HiddenFromObjC
fun SharedTransitionScope.BottomChrome(
    modifier: Modifier,
    barTop: Kept<Float>,
    slot: BottomSlot,
    still: Boolean,
    previewed: Boolean,
    hidden: Boolean,
    selection: (@Composable () -> Unit)?,
    bar: @Composable () -> Unit,
    dock: @Composable () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    // The selection bar stays drawn while it fades out after selection ends, and the slot stays on it while hiding so a
    // Tools page's selection bar exits straight out instead of flashing the dock.
    val lastSelection = remember { Kept(selection) }
    if (selection != null) lastSelection.value = selection
    val lastSlot = remember { Kept(if (slot == BottomSlot.SELECTION) BottomSlot.SELECTION else BottomSlot.BAR_AND_DOCK) }
    if (slot != BottomSlot.NONE) lastSlot.value = slot
    // The transform has one visible end: with two, Compose lays them out for ever. While a page lies over the player that
    // is the player. After the page was let go the bar comes back as a new arrival: only to one does Compose move the player.
    val chrome = remember { Kept(MutableTransitionState(slot != BottomSlot.NONE)) }
    val isEnd = remember { Kept(true) }
    val letGo = remember { Kept(false) }
    if (previewed) {
        isEnd.value = false
        if (slot == BottomSlot.NONE) letGo.value = true
    } else {
        if (slot != BottomSlot.NONE) {
            if (letGo.value) chrome.value = MutableTransitionState(false)
            letGo.value = false
            isEnd.value = true
        }
        chrome.value.targetState = slot != BottomSlot.NONE
    }
    val ends = isEnd.value
    val away = if (hidden) 1f else 0f
    // Read while placing and drawing only, so a slide never recomposes the chrome.
    val slide = animateFloatAsState(away, if (reduced) snap() else tween(DOCK_SLIDE_MS, easing = Motion.Standard), label = "dock slide")
    val fade = animateFloatAsState(away, tween(if (reduced) Motion.REDUCED_MS else DOCK_SLIDE_MS, easing = Motion.Standard), label = "dock fade")
    val density = LocalDensity.current
    var dockHeight by remember { mutableIntStateOf(0) }
    val gap = with(density) { NOW_BAR_GAP.roundToPx() }
    val margin = with(density) { DOCK_MARGIN.roundToPx() }
    // The Now bar ends where the dock's bottom was: down by the dock and the gap the bar keeps above it.
    val barShift: Density.() -> IntOffset = { IntOffset(0, (slide.value * (dockHeight + gap)).roundToInt()) }
    val taking by rememberUpdatedState(!hidden)
    Column(modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(bottom = DOCK_MARGIN)) {
        ToastSlot(Modifier.padding(horizontal = ScreenPadding).offset(barShift), padding = PaddingValues(bottom = TOAST_GAP))
        // While the Now bar grows into the player or the player shrinks into it, the chrome stays where it is: the bar is
        // one end of the transform, so it must not slide or fade under it; the player covers the dock meanwhile.
        AnimatedVisibility(
            visibleState = chrome.value,
            enter = if (still) EnterTransition.None else chromeEnter(reduced),
            // No exit of its own: the shared bounds keep the chrome composed, as it was, until the transform has ended.
            exit = if (still) ExitTransition.None else chromeExit(reduced),
        ) {
            val container = remember(this) { Container(this@BottomChrome, this, bar = true, barTop) }
            CompositionLocalProvider(LocalContainer provides container.takeIf { ends }) {
                AnimatedContent(
                    targetState = lastSlot.value == BottomSlot.SELECTION,
                    transitionSpec = { chromeSwap(reduced) },
                    contentAlignment = Alignment.BottomCenter,
                    label = "bottom chrome",
                ) { selecting ->
                    if (selecting) {
                        lastSelection.value?.invoke()
                    } else {
                        Column {
                            Box(Modifier.offset(barShift)) { bar() }
                            Box(
                                Modifier
                                    .onSizeChanged { dockHeight = it.height }
                                    .offset { IntOffset(0, (slide.value * (dockHeight + margin)).roundToInt()) }
                                    .graphicsLayer { alpha = 1f - fade.value }
                                    .inertUnless { taking }
                                    .then(if (hidden) Modifier.clearAndSetSemantics {} else Modifier),
                            ) { dock() }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Whether the bottom chrome stays put for its current change ([chromeStays]): decided when it starts showing or hiding,
 * from the view opening over it (with the bar on screen just before) or the view that has just closed (with the bar on
 * screen now), and kept until the next change. Never with reduced motion: there everything fades.
 */
@Composable
@HiddenFromObjC
fun rememberChromeStill(shown: Boolean, views: List<FullScreen>, barOnScreen: Boolean, reduced: Boolean): Boolean {
    val before = remember { Kept(ChromeMoment(shown, views, barOnScreen)) }
    val still = remember { Kept(false) }
    val was = before.value
    if (shown != was.shown) {
        still.value = !reduced && if (shown) chromeStays(was.views.lastOrNull(), barOnScreen) else chromeStays(views.lastOrNull(), was.barOnScreen)
    }
    SideEffect { before.value = ChromeMoment(shown, views, barOnScreen) }
    return still.value
}

/** What the bottom chrome saw in the composition before: whether it showed, the views, and whether the bar was on screen. */
private data class ChromeMoment(val shown: Boolean, val views: List<FullScreen>, val barOnScreen: Boolean)

/**
 * The page layer's moves and Back over it: the layer follows every move of [nav]; while a back swipe drives it, the
 * swipe does. A swipe back into a view (the player) takes the layer as a whole: it comes to rest on the page taken, under
 * the finger too, and stays on it until that has faded. Whenever no swipe has it, it converges on the page that is
 * current, whatever a swipe left behind: a page can never stay drawn half way, nor current but hidden under another. Back
 * takes the pages and then the tab history ([backFromPages]); a page's own back (selection, a page's sheet) is composed
 * later and comes first.
 */
@Composable
@HiddenFromObjC
fun PagesBack(nav: Navigator, pages: SeekableTransitionState<PageLayer>, swipe: BackSwipe, reduced: Boolean) {
    val state = nav.state
    val resting = when (val taking = swipe.taking) {
        is BackTaking.Page -> null
        is BackTaking.Pages -> taking.page
        else -> pageLayerOf(state)
    }
    LaunchedEffect(resting) {
        val target = resting ?: return@LaunchedEffect
        if (pages.currentState != target || pages.targetState != target) pages.animateTo(target)
    }
    PredictiveBack(enabled = state.views.isEmpty() && (state.pages.isNotEmpty() || state.history.isNotEmpty())) { events ->
        // One swipe at a time: a new one waits for the last one's ending, so two never pull the layers two ways.
        swipe.serial.withLock {
            val back = backFromPages(nav, pages, swipe, reduced)
            try {
                events.collect { back.follow(it) }
            } catch (e: CancellationException) {
                // The platform cancelled it (given up, slow or fast): everything goes back to rest, nothing moves.
                withContext(NonCancellable) { back.cancel() }
                throw e
            }
            // Only the progress ending normally commits; a plain Back (three buttons, a key) ends with no move at all.
            withContext(NonCancellable) { back.commit() }
        }
    }
}

/**
 * Whether the pages, with their bar and dock, take touches in [state]: while a back swipe has them over a view, only as
 * long as the page it took is the one [state] is on. So not as they fade once let go of, nor under the finger once
 * another page was opened; let go of after that, Back goes from the opened page to the one taken, which is the app's own
 * again and takes touches as it fades. A tap on pages that take none does nothing, for the view under them neither;
 * beside the shrunk page that view is seen, and a tap there is its own.
 */
@HiddenFromObjC
fun BackSwipe.pagesTakeTouches(state: NavState): Boolean = taking.let { it !is BackTaking.Pages || it.page == pageLayerOf(state) }

/**
 * The page layer: the shown tab's top page, moving as [pageChange] says (a push or a pop along the screen, another
 * dock destination or a stack emptied fading through). A back swipe ([BackTaking.Page]) seeks it toward the page it
 * goes back to, drawn under the one leaving, which shrinks; the page under it dims and lights up as the swipe goes on.
 * Each dock destination's root is drawn by [KeptRoots], under the pages, while [reachable] holds it, and only holds its
 * place in the change here.
 */
@Composable
@HiddenFromObjC
fun PageLayers(
    pages: SeekableTransitionState<PageLayer>,
    swipe: BackSwipe,
    rtl: Boolean,
    reduced: Boolean,
    order: List<DockTab> = DOCK_TABS,
    reachable: Set<DockTab> = DOCK_TABS.toSet(),
    content: @Composable (PageLayer) -> Unit,
) {
    val moves = rememberTransition(pages, label = "pages")
    Box(Modifier.fillMaxSize()) {
        // The roots in a box of their own, so their order among themselves never puts one over the pages; but a root a
        // back swipe takes stays over the page it goes back to.
        Box(Modifier.fillMaxSize().zIndex(if (rootsOverPages(swipe.taking)) 1f else 0f)) { KeptRoots(moves, swipe, rtl, reduced, reachable, content) }
        moves.AnimatedContent(
            transitionSpec = {
                val change = pageChange(initialState, targetState, order)
                val taking = swipe.taking
                if (taking is BackTaking.Page) backTransition(enterSide(change, rtl), reduced, takenArrives = targetState.key == taking.key) else pageTransition(change, rtl, reduced)
            },
            contentKey = { it.key },
        ) { layer ->
            // A root is drawn by KeptRoots: here an empty layer as large as a page, which takes no touch.
            if (layer.stack.isEmpty()) {
                Box(Modifier.fillMaxSize())
                return@AnimatedContent
            }
            val taken = { (swipe.taking as? BackTaking.Page)?.key == layer.key }
            val under = { (swipe.taking as? BackTaking.Page)?.let { it.key != layer.key } == true }
            Box(
                Modifier
                    .fillMaxSize()
                    // Only the page arriving or resting takes touches; the one leaving is gone for the finger at once.
                    .inertUnless { takesInput(headed = transition.targetState == EnterExitState.Visible, settled = true, container = false) }
                    .backPeek(swipe, taken)
                    .drawWithContent {
                        drawContent()
                        if (under()) drawRect(Color.Black, alpha = backPeek(swipe.progress, swipe.fromLeft, size.width).dim)
                    },
            ) { content(layer) }
        }
    }
}

/**
 * Each dock destination's root (Library with its tabs, Playlists, Search, Tools, and what else the bar holds), composed
 * once it has shown and kept so: a dock switch, or Back to a root from a page over it, never builds it again, so its
 * lists keep their place and their rows, with nothing to load or fade in again (phone test 2026-11-11). One taken off
 * the bar ([reachable] no longer holds it) is let go of, and built again only once it shows again. A root is drawn
 * and placed only while it shows or moves; it moves as a page would under the same change ([rootFade], [rootSlide]),
 * seeks with a back swipe, and shrinks when one takes it. Hidden, it takes no touch, says nothing to TalkBack, lets go of the focus, its Back
 * handlers stand down, and its selection leaves the bottom chrome ([LocalLayerHeaded]).
 */
@Composable
private fun KeptRoots(moves: Transition<PageLayer>, swipe: BackSwipe, rtl: Boolean, reduced: Boolean, reachable: Set<DockTab>, content: @Composable (PageLayer) -> Unit) {
    val now = listOf(moves.currentState, moves.targetState).filter { it.stack.isEmpty() }.map { it.tab }
    val shown = remember { mutableSetOf<DockTab>() }
    SideEffect {
        shown += now
        shown.retainAll(reachable)
    }
    DockTab.entries.filter { it in now || it in shown && it in reachable }.forEach { tab ->
        key(tab) { KeptRoot(PageLayer(tab, emptyList()), moves, swipe, rtl, reduced, content) }
    }
}

@Composable
private fun KeptRoot(root: PageLayer, moves: Transition<PageLayer>, swipe: BackSwipe, rtl: Boolean, reduced: Boolean, content: @Composable (PageLayer) -> Unit) {
    val swiping = swipe.taking is BackTaking.Page
    val alpha = moves.animateFloat(transitionSpec = { rootFade(root, initialState, targetState, swiping, reduced) }, label = "root fade") { rootAlpha(root, it) }
    val shift = moves.animateFloat(transitionSpec = { rootSlide(root, initialState, targetState, swiping, reduced) }, label = "root slide") { rootShift(root, it, rtl, reduced) }
    val headed = moves.targetState == root
    val drawn = headed || moves.currentState == root
    // Its Back handlers (a selection's) answer only while it is the root on its way to the screen or on it.
    val back = rememberNavigationEventDispatcherOwner(enabled = headed)
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(headed) { if (!headed && focused) focus.clearFocus(force = true) }
    Box(
        Modifier
            // The root coming over the one leaving, and the one a back swipe takes over all until the swipe has ended.
            .zIndex(rootOrder(root, moves.targetState, swipe.taking))
            .fillMaxSize()
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { if (drawn) placeable.place(0, 0) }
            }
            .then(if (drawn) Modifier else Modifier.clearAndSetSemantics {})
            .graphicsLayer {
                this.alpha = alpha.value
                translationX = shift.value * size.width
            }
            .inertUnless { moves.targetState == root }
            .onFocusChanged { focused = it.hasFocus }
            .backPeek(swipe) { (swipe.taking as? BackTaking.Page)?.key == root.key }
            .drawWithContent {
                drawContent()
                val under = (swipe.taking as? BackTaking.Page)?.let { it.key != root.key } == true
                if (under) drawRect(Color.Black, alpha = backPeek(swipe.progress, swipe.fromLeft, size.width).dim)
            },
    ) {
        CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides back, LocalLayerHeaded provides headed, LocalLayerDrawn provides drawn) { content(root) }
    }
}

/**
 * Back over the views, the newest on top: it comes before the pages' and after the views' own. An editor on top takes
 * its own Back (it asks before typing is lost), so this one is off then.
 */
@Composable
@HiddenFromObjC
fun ViewsBack(nav: Navigator, swipe: BackSwipe, reduced: Boolean) {
    val views = nav.state.views
    if (views.isEmpty()) return
    key(views.size) {
        PredictiveBack(enabled = views.last() !is FullScreen.EditTags && views.last() !is FullScreen.EditAlbum) { events ->
            swipe.serial.withLock {
                val back = backFromView(nav, swipe, reduced)
                try {
                    events.collect { back.follow(it) }
                } catch (e: CancellationException) {
                    withContext(NonCancellable) { back.cancel() }
                    throw e
                }
                withContext(NonCancellable) { back.commit() }
            }
        }
    }
}

/**
 * The views over everything, the newest on top, each arriving and leaving as [viewMotion] says: the player grows out
 * of the Now bar and goes back into it when the bar is on screen ([barOnScreen]), every other view rises. A view that
 * closes stays drawn until it has left ([drawnViews]); the layer under a view dims; a back swipe shrinks the top one.
 * [preview]: the views a back swipe from a page goes back to, drawn under that page at once, without arriving; given up,
 * those only the swipe showed go at once too, without leaving.
 * [barTop]: where the Now bar sits, the end of the player's way into it. A view under another, or under a page, says nothing
 * to VoiceOver and TalkBack; the shell sees to the pages under a view.
 */
@Composable
@HiddenFromObjC
fun SharedTransitionScope.ViewLayers(
    shown: List<FullScreen>,
    preview: List<FullScreen>,
    barOnScreen: Boolean,
    swipe: BackSwipe,
    reduced: Boolean,
    barTop: Kept<Float>,
    content: @Composable (FullScreen) -> Unit,
) {
    val wanted = shown + preview.filterNot { it in shown }
    val restored = remember { shown }
    var drawn by remember { mutableStateOf(wanted) }
    // Given up, a swipe takes the views it alone showed with it at once, under the page. One it was let go to has [stood]
    // in [shown], and leaves by its own motion, also when it closes before the page has faded.
    val peeked = remember { Kept(emptyList<FullScreen>()) }
    val stood = remember { Kept(emptyList<FullScreen>()) }
    val all = drawnViews(drawn, wanted).filterNot { it in peeked.value && it !in wanted }
    SideEffect {
        if (all != drawn) drawn = all
        stood.value = preview.filter { it in shown || it in stood.value }
        peeked.value = preview - stood.value.toSet()
    }
    // Whether the bar was on screen as a view was asked for: the composition before this one.
    val barBefore = remember { Kept(barOnScreen) }
    SideEffect { barBefore.value = barOnScreen }
    all.forEach { view ->
        key(view) {
            val visible = remember { MutableTransitionState(view in restored || view in preview) }
            visible.targetState = view in wanted
            val arrives = remember { viewMotion(view, barBefore.value) }
            val leaves = viewMotion(view, barOnScreen)
            // The swipe that is taking this view, if one is: the layer lets go of it, and only of it, once the view has left.
            val swiped = swipe.taking?.takeIf { it == BackTaking.View(view) }
            if (visible.isIdle && !visible.currentState) {
                LaunchedEffect(Unit) {
                    drawn = drawn - view
                    swiped?.let(swipe::clear)
                }
            }
            // Going back into the bar, the player lets go of the swipe's shrink as it shrinks to the bar.
            if (!visible.targetState && swiped != null && leaves == ViewMotion.CONTAINER) LaunchedEffect(swiped) { swipe.settle(swiped) }
            AnimatedVisibility(visibleState = visible, enter = EnterTransition.None, exit = ExitTransition.None) {
                val grows = arrives == ViewMotion.CONTAINER || leaves == ViewMotion.CONTAINER
                val growing = grows && !reduced
                // How far it has closed into the Now bar: the progress its card and drag follow; its content, dim and fill
                // follow it with a fling's lead ([Container.along]).
                val closing = rememberUpdatedState(if (growing) closeProgress(this) else null)
                // Closed by Back's gesture, the cover above everything keeps the swipe's shrink as a drag's ([Container.drawnScale]).
                val end = remember(this) {
                    Container(this@ViewLayers, this, bar = false, barTop) { closing.value?.value ?: 0f }.also {
                        it.swipeScale = { swipe.scaleOf(BackTaking.View(view)) }
                        it.inOverlay = { swipe.taking !is BackTaking.Pages }
                    }
                }
                val container = end.takeIf { grows }
                // The one on top is the last drawn: a view under another that is asked for again keeps its place.
                val covered = view in wanted && view != all.lastOrNull { it in shown }
                Box(Modifier.fillMaxSize().then(if (covered) Modifier.clearAndSetSemantics {} else Modifier)) {
                    // The layer under this one dims as it arrives, and lights up again under a back swipe and as the
                    // player closes into the bar.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .animateEnterExit(fadeIn(tween(if (reduced) Motion.REDUCED_MS else Motion.OPEN_MS)), if (growing) ExitTransition.None else fadeOut(tween(if (reduced) Motion.REDUCED_MS else Motion.SETTLE_MS)))
                            .drawBehind {
                                val dim = if (swipe.taking == BackTaking.View(view)) backPeek(swipe.progress, swipe.fromLeft, size.width).dim else DIM_UNDER
                                drawRect(Color.Black, alpha = dim * closeDimShare(end.along()))
                            },
                    )
                    val page = MaterialTheme.colorScheme.background
                    val fill = if (growing) containerFill(this@AnimatedVisibility, page) else null
                    Surface(
                        Modifier
                            .fillMaxSize()
                            // Leaving, or growing out of the bar or into it (drawn where its layout is not), it takes no touches.
                            .inertUnless { takesInput(headed = visible.targetState, settled = transition.currentState == transition.targetState, container = container != null) }
                            .animateEnterExit(viewEnter(arrives, reduced), viewExit(leaves, reduced))
                            .then(containerBounds(container))
                            .backPeek(swipe) { swipe.taking == BackTaking.View(view) }
                            // The card the player grows in: opaque from its first frame, so the dock stays under it; it
                            // clears as it lands in the bar.
                            .drawBehind { drawRect(fill?.value ?: page, alpha = closeFillAlpha(end.along())) },
                        color = Color.Transparent,
                        // The card is drawn behind, so the Surface cannot tell the ink from it: the page's, light or dark.
                        contentColor = MaterialTheme.colorScheme.onBackground,
                    ) {
                        // Inside the growing card, the player's own content fades in, and out over the first half of its
                        // way back into the bar.
                        val content = if (growing) Modifier.animateEnterExit(containerContentEnter(), ExitTransition.None).graphicsLayer { alpha = closeContentAlpha(end.along()) } else Modifier
                        Box(content) {
                            CompositionLocalProvider(LocalContainer provides container, LocalLayerHeaded provides visible.targetState, LocalLayerPlace provides if (covered) LayerPlace.COVERED else LayerPlace.TOP) { content(view) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * One back swipe of the shell: each move of the finger it [follow]s, then it [commit]s when let go or [cancel]s when
 * given up, both run to their end in the swipe's own handler. Each cleans up only after itself ([BackSwipe.owns]).
 */
private interface ShellBack {
    suspend fun follow(event: BackProgress)

    suspend fun commit()

    suspend fun cancel()
}

/** Back with nothing following the finger (reduced motion): it just goes back, with the move's own fade. */
private class PlainBack(private val nav: Navigator) : ShellBack {
    override suspend fun follow(event: BackProgress) = Unit

    override suspend fun commit() {
        nav.back()
    }

    override suspend fun cancel() = Unit
}

/**
 * Back from a page or across the tab history, following the finger ([PageSwipe]): the page it goes back to (or the tab)
 * is drawn under the one leaving, which shrinks and stays whole. Committed (the platform's progress ended normally), the
 * move happens at once and the page carries on shrinking as it fades away ([BackSwipe.finish]) while the one under it
 * settles and lights up. A plain Back (three buttons, a key) is a swipe committed before any move: the same motion from
 * its start, never a cut (phone test 2026-11-11). Cancelled (given up, slow or fast), the
 * page springs back to rest, covering the screen again, while the page layer runs back to it, and only then is the page
 * under it let go of, so every layer is as it was: its offset, scale, alpha, which page is drawn, and the order they are
 * drawn in. Back to the player (or another view) a page was opened from draws that view under the page, its bar and
 * dock instead. With reduced motion nothing follows the finger: Back just fades.
 */
private fun backFromPages(nav: Navigator, pages: SeekableTransitionState<PageLayer>, swipe: BackSwipe, reduced: Boolean): ShellBack {
    val from = nav.state
    val to = nav.behind
    if (to == null || reduced) return PlainBack(nav)
    val origin = pageLayerOf(from)
    val dest = pageLayerOf(to)
    val intoViews = to.views.isNotEmpty()
    val taking = if (intoViews) BackTaking.Pages(origin, to.views) else BackTaking.Page(origin.key)
    var layers = PageSwipe(origin).started(dest)
    swipe.start(taking)
    return object : ShellBack {
        override suspend fun follow(event: BackProgress) {
            swipe.follow(event)
            layers = layers.moved(event.progress)
            if (!intoViews) pages.seekTo(layers.progress, dest)
        }

        override suspend fun commit() {
            layers = layers.committed()
            nav.back()
            try {
                coroutineScope {
                    launch { swipe.finish(taking) }
                    if (!intoViews) pages.animateTo(layers.current)
                }
                // Over a view the page stays what it is till it has faded, then the one the app is on by now is put there:
                // another finger or a notification may have opened one meanwhile, and Back may have come to this one again.
                if (intoViews) pages.snapTo(pageLayerOf(nav.state))
            } finally {
                swipe.clear(taking)
            }
            // The next Back starts the swipe anew, and must find the page under the view already.
            if (intoViews) withFrameNanos {}
        }

        override suspend fun cancel() {
            layers = layers.cancelled()
            try {
                coroutineScope {
                    // Run back, never snapped: a snap after a seek leaves the page current, taking touches, but drawn
                    // as it was leaving (gone), with the page under it showing through.
                    launch { swipe.springBack(taking) }
                    if (!intoViews) pages.animateTo(layers.current)
                }
            } finally {
                swipe.clear(taking)
            }
        }
    }
}

/**
 * Back from the top view, following the finger: it shrinks over the layer under it, which lights up; let go, it leaves
 * from there (into the Now bar for the player), and its layer lets go of the swipe once it has left; given up, it comes
 * back. With reduced motion it just fades.
 */
private fun backFromView(nav: Navigator, swipe: BackSwipe, reduced: Boolean): ShellBack {
    val view = nav.state.views.lastOrNull()
    if (view == null || reduced) return PlainBack(nav)
    val taking = BackTaking.View(view)
    swipe.start(taking)
    return object : ShellBack {
        override suspend fun follow(event: BackProgress) = swipe.follow(event)

        override suspend fun commit() {
            nav.back()
        }

        override suspend fun cancel() {
            try {
                swipe.springBack(taking)
            } finally {
                swipe.clear(taking)
            }
        }
    }
}

/** The bar's margin above the gesture area, and the gap the Now bar keeps above the bar (NowBar.kt). */
private val DOCK_MARGIN = 12.dp
private val NOW_BAR_GAP = 8.dp

/** Hide while scrolling: the preview's 280 ms on the standard curve (user pick 2026-11-18). */
private const val DOCK_SLIDE_MS = 280
