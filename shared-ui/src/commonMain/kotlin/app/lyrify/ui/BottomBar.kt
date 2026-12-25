@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.lerp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.lyrify.library.LibraryState
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockItemSetting
import app.lyrify.settings.DockStyle
import app.lyrify.settings.DockTab
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.huddle_live_dot
import app.lyrify.sharedui.huddle_title
import app.lyrify.sharedui.nav_attention
import app.lyrify.sharedui.nav_books
import app.lyrify.sharedui.nav_downloads
import app.lyrify.sharedui.nav_favourites
import app.lyrify.sharedui.nav_insights
import app.lyrify.sharedui.nav_library
import app.lyrify.sharedui.nav_playlists
import app.lyrify.sharedui.nav_queues
import app.lyrify.sharedui.nav_search
import app.lyrify.sharedui.nav_tools
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// The bottom bar the user makes (KJB 3.1, user 2026-11-18): which items it holds and in what order, how its names fit,
// and hiding it while a page scrolls. The rules are pure, so they are tested on the JVM; the bar itself ([Dock]) is below.

/** Whether the phone can offer [tab] on the bar now: Downloads while its add-on is installed, Books while the library holds a book. */
@HiddenFromObjC
fun dockOffers(tab: DockTab, downloads: Boolean, books: Boolean): Boolean = when (tab) {
    DockTab.DOWNLOADS -> downloads
    DockTab.BOOKS -> books
    else -> true
}

/**
 * The bar's items in order: those switched on in [setting] that are [offered] now, at most [DisplaySettings.MAX_DOCK],
 * Library always among them. More than that only once an item the phone could not offer is back (its add-on installed
 * again): then Library and the first others in the order, so the bar never grows past its size.
 */
@HiddenFromObjC
fun dockItems(setting: List<DockItemSetting>, offered: (DockTab) -> Boolean): List<DockTab> {
    val on = setting.filter { it.on && offered(it.tab) }.map { it.tab }
    if (on.size <= DisplaySettings.MAX_DOCK) return on
    val kept = on.filter { it != DockTab.LIBRARY }.take(DisplaySettings.MAX_DOCK - 1).toSet() + DockTab.LIBRARY
    return on.filter { it in kept }
}

/** Whether one more item fits on the bar: fewer than [DisplaySettings.MAX_DOCK] of those switched on are [offered]. */
@HiddenFromObjC
fun dockHasRoom(setting: List<DockItemSetting>, offered: (DockTab) -> Boolean): Boolean =
    setting.count { it.on && offered(it.tab) } < DisplaySettings.MAX_DOCK

/** [setting] with [tab] switched [on]; Library never goes off, and nothing goes on once the bar is full ([dockHasRoom]). */
@HiddenFromObjC
fun dockSwitched(setting: List<DockItemSetting>, tab: DockTab, on: Boolean, offered: (DockTab) -> Boolean): List<DockItemSetting> = when {
    tab == DockTab.LIBRARY -> setting
    on && setting.any { it.tab == tab && it.on } -> setting
    on && !dockHasRoom(setting, offered) -> setting
    else -> setting.map { if (it.tab == tab) it.copy(shown = on) else it }
}

/**
 * [setting] with [tab] moved one place [up] (or down) among the items [offered], as Settings lists them: it swaps with
 * the nearest of them that way, and the items not offered now (not listed) keep their places.
 */
@HiddenFromObjC
fun dockMoved(setting: List<DockItemSetting>, tab: DockTab, up: Boolean, offered: (DockTab) -> Boolean): List<DockItemSetting> =
    setting.moved(setting.indexOfFirst { it.tab == tab }, up) { offered(it.tab) }

/** This list with its item [at] swapped with the nearest one [listed] above it ([up]) or below; the others keep their places. No such item, no change. */
internal fun <T> List<T>.moved(at: Int, up: Boolean, listed: (T) -> Boolean): List<T> {
    if (at < 0) return this
    val way = if (up) (at - 1 downTo 0) else (at + 1..lastIndex)
    val other = way.firstOrNull { listed(this[it]) } ?: return this
    return mapIndexed { index, item ->
        when (index) {
            at -> this[other]
            other -> this[at]
            else -> item
        }
    }
}

/**
 * The items switched on and [offered] that the bar has no room for ([dockItems]): only once an item the phone could not
 * offer is back on a full bar. Settings says so on their rows rather than show them as on the bar.
 */
@HiddenFromObjC
fun dockLeftOff(setting: List<DockItemSetting>, offered: (DockTab) -> Boolean): Set<DockTab> {
    val items = dockItems(setting, offered)
    return setting.filter { it.on && offered(it.tab) && it.tab !in items }.map { it.tab }.toSet()
}

/** Search and Tools when the bar ([items]) leaves them off: Library's top bar shows a button for each, so both stay in reach. */
@HiddenFromObjC
fun offBar(items: List<DockTab>): List<DockTab> = listOf(DockTab.SEARCH, DockTab.TOOLS).filter { it !in items }

/** The tab the app opens on: the [last] one while it is on the bar ([items]), else Library. */
@HiddenFromObjC
fun dockStart(last: DockTab, items: List<DockTab>): DockTab = last.takeIf { it in items } ?: DockTab.LIBRARY

/**
 * The share of their full size a Standard bar's names are drawn at, one for all of them: whole while the [widest] fits
 * its item's [room] (px), else just small enough to fit (rounded down to a hundredth), down to [DOCK_LABEL_SMALLEST];
 * null when even that is too wide, and the names are left out (icons only, a hold shows the name), so no name is ever
 * cut or wrapped.
 */
@HiddenFromObjC
fun dockLabelShare(widest: Float, room: Float): Float? {
    if (room <= 0f) return null
    if (widest <= room) return 1f
    // The hair over the floor keeps a share that is exactly a hundredth (0.9) from falling to the one below.
    val share = floor(room / widest * 100f + 0.001f) / 100f
    return share.takeIf { it >= DOCK_LABEL_SMALLEST }
}

/** How small a Standard bar's names may get: a little (user 2026-11-18, "shrinks slightly"). */
@HiddenFromObjC
const val DOCK_LABEL_SMALLEST: Float = 0.75f

/**
 * Where the bar's items sit: [count] of them share the [width] (px) between the capsule's ends equally, from its start.
 * The items are laid out in these slots and the sung line is drawn at their middles, both from here, so the line is
 * always under its item. Each slot starts on a whole pixel and together they cover the width exactly, none more than
 * a pixel wider than another.
 */
@HiddenFromObjC
class DockSlots(count: Int, private val width: Int) {
    private val count = count.coerceAtLeast(1)

    /**
     * Where slot [index] starts, px from the bar's start, at the pixel nearest its share, so its middle is within
     * half a pixel of the line's; slot [count]'s start is the bar's end.
     */
    fun start(index: Int): Int = ((index.toLong() * width * 2 + count) / (2L * count)).toInt()

    /** How wide slot [index] is. */
    fun size(index: Int): Int = start(index + 1) - start(index)

    /** The middle of the place [at], px from the bar's start: a slot's index, or between two while the line travels. */
    fun middle(at: Float): Float = (at + 0.5f) * width / count
}

/**
 * Hide while scrolling: whether the bar is [hidden] after the page's scrolls, and how far the content has moved the same
 * way since it last turned ([travel], px, toward its end when positive). Pure, so its rules are tested on the JVM.
 */
@Immutable
@HiddenFromObjC
data class DockScroll(val hidden: Boolean = false, val travel: Float = 0f) {
    /**
     * After one scroll of a page: [consumedY] is what the page's list moved (Compose's sign: negative as the content goes
     * toward its end), [availableY] what it left over. Moving [threshold] px toward the end hides the bar, as far back
     * shows it; a finger pulling down with nothing left to scroll (the list at its top, or a page that cannot scroll)
     * shows it at once. A drag the page could not follow changes nothing.
     */
    fun scrolled(consumedY: Float, availableY: Float, threshold: Float): DockScroll {
        if (availableY > PULL_SLOP) return DockScroll()
        val moved = -consumedY
        if (moved == 0f) return this
        val total = if (moved * travel > 0f) travel + moved else moved
        val hide = when {
            total >= threshold -> true
            total <= -threshold -> false
            else -> hidden
        }
        return DockScroll(hide, total)
    }

    private companion object {
        /** Under half a pixel left over is a list's rounding, not a pull past its top. */
        const val PULL_SLOP = 0.5f
    }
}

/** On the bar: Library always is, whatever a hand-made setting says. */
private val DockItemSetting.on: Boolean get() = shown || tab == DockTab.LIBRARY

// In the composition

/**
 * The bar as the shell shows it ([LocalDockBar]): its [items] in order, whether Tools has its dot ([toolsDot]), what
 * the phone offers now ([offered]: KJB Downloads installed, a book in the library), and Huddle's live state, a friend
 * playing now ([huddleLive]: the shell's one state, which the dock's dot and every header's Huddle read where they show,
 * so nothing else redraws; null outside the shell).
 */
@Stable
@HiddenFromObjC
data class DockBar(
    val items: List<DockTab> = DOCK_TABS,
    val toolsDot: Boolean = false,
    val offered: DockOffers = DockOffers(downloads = false, books = false),
    val huddleLive: State<HuddleLive>? = null,
) {
    fun offers(tab: DockTab): Boolean = offered.offers(tab)
}

/** The shell's [DockBar], for Library's top bar and Settings > Bottom bar. */
@HiddenFromObjC
val LocalDockBar = compositionLocalOf { DockBar() }

/**
 * What the bar's Huddle item and the headers' Huddle show: whether a name is picked ([joined]; the headers' plus until
 * then), and the friends still here playing now by the names you see, those begun last first ([playing]; the bar's live
 * dot, the headers' bars, their count, TalkBack's name).
 */
@HiddenFromObjC
data class HuddleLive(val joined: Boolean = true, val playing: List<String> = emptyList())

/**
 * What the phone can put on the bar now: whether KJB Downloads is installed (looked at again whenever it is installed or
 * removed, and as the app comes back) and whether the library holds a book; each null until known.
 */
@Immutable
@HiddenFromObjC
data class DockOffers(val downloads: Boolean?, val books: Boolean?) {
    /** Whether [tab] is on offer: until the phone has said, it is, so the bar never fills in a moment after each start. */
    fun offers(tab: DockTab): Boolean = dockOffers(tab, downloads != false, books != false)
}

/** Whether Books is on offer with this [library]: once it holds a book; null while it is read. */
@HiddenFromObjC
fun offersBooks(library: LibraryState): Boolean? = when (library) {
    is LibraryState.Ready -> library.library.books.isNotEmpty()
    LibraryState.Unreadable -> false
    LibraryState.Loading -> null
}

/**
 * Hide while scrolling, once for the whole shell (user 2026-11-18): a nested scroll connection on the page layer, so it
 * sees every page's and list's scrolls without any of them knowing ([DockScroll]). It only watches, never taking a
 * pixel, and sideways scrolls (a pager, a row of chips) are not the page's. [hidden] is what the bar shows; [show]
 * brings it back. While [on] is false (the setting, the tour, TalkBack) it stays shown.
 */
@Stable
@HiddenFromObjC
class DockHide(private val threshold: Float) : NestedScrollConnection {
    var on: Boolean = false
    private var scroll = DockScroll()

    var hidden: Boolean by mutableStateOf(false)
        private set

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (on && abs(consumed.y) + abs(available.y) > abs(consumed.x) + abs(available.x)) {
            scroll = scroll.scrolled(consumed.y, available.y, threshold)
            hidden = scroll.hidden
        }
        return Offset.Zero
    }

    fun show() {
        scroll = DockScroll()
        hidden = false
    }
}

@Composable
@HiddenFromObjC
fun rememberDockHide(): DockHide {
    val density = LocalDensity.current
    return remember(density) { DockHide(with(density) { DOCK_HIDE_TRAVEL.toPx() }) }
}

/** How far a page scrolls one way before the bar hides or comes back: past a finger's wobble. */
private val DOCK_HIDE_TRAVEL = 16.dp

// The dock

@HiddenFromObjC
val DockTab.label: StringResource
    get() = when (this) {
        DockTab.LIBRARY -> Res.string.nav_library
        DockTab.PLAYLISTS -> Res.string.nav_playlists
        DockTab.QUEUES -> Res.string.nav_queues
        DockTab.FAVOURITES -> Res.string.nav_favourites
        DockTab.DOWNLOADS -> Res.string.nav_downloads
        DockTab.BOOKS -> Res.string.nav_books
        DockTab.INSIGHTS -> Res.string.nav_insights
        DockTab.HUDDLE -> Res.string.huddle_title
        DockTab.SEARCH -> Res.string.nav_search
        DockTab.TOOLS -> Res.string.nav_tools
    }

@HiddenFromObjC
val DockTab.icon: Int
    get() = when (this) {
        DockTab.LIBRARY -> glyph(Glyph.LIBRARY_MUSIC)
        DockTab.PLAYLISTS -> glyph(Glyph.QUEUE_MUSIC)
        DockTab.QUEUES -> glyph(Glyph.QUEUES)
        DockTab.FAVOURITES -> glyph(Glyph.FAVORITE)
        DockTab.DOWNLOADS -> glyph(Glyph.DOWNLOAD)
        DockTab.BOOKS -> glyph(Glyph.AUTO_STORIES)
        DockTab.INSIGHTS -> glyph(Glyph.BAR_CHART)
        DockTab.HUDDLE -> glyph(Glyph.GROUP)
        DockTab.SEARCH -> glyph(Glyph.SEARCH)
        DockTab.TOOLS -> glyph(Glyph.HANDYMAN)
    }

private val DockTab.selectedIcon: Int
    get() = when (this) {
        DockTab.LIBRARY -> glyph(Glyph.LIBRARY_MUSIC_FILL)
        DockTab.FAVOURITES -> glyph(Glyph.FAVORITE_FILL)
        DockTab.TOOLS -> glyph(Glyph.HANDYMAN_FILL)
        // Material Symbols' filled queue_music, download, auto_stories and search are the outlined shapes (or KJB has none);
        // Queues' Up next is strokes, the same in both states.
        else -> icon
    }

/** The dot on Tools: songs to check, duplicate groups not opened yet, or the AI needing the user. */
@HiddenFromObjC
fun toolsDot(checks: Int, duplicates: Int, aiAttention: Boolean): Boolean = checks > 0 || duplicates > 0 || aiAttention

/**
 * The dot on a dock item: it pops in and out, never appearing at once. [ping]: a ring spreads from it and fades, again
 * and again (Huddle's "a friend is playing now"); not when motion is off.
 */
@Composable
private fun DockDot(dot: Boolean, modifier: Modifier, ping: Boolean = false) {
    val reduced = LocalReducedMotion.current
    val highlight = LocalBrandColors.current.highlight
    AnimatedVisibility(dot, modifier, enter = badgeIn(reduced), exit = badgeOut(reduced)) {
        val spread = if (ping && !reduced) rememberInfiniteTransition(label = "ping").animateFloat(0f, 1f, infiniteRepeatable(tween(PING_MS, easing = Motion.EmphasizedIn)), label = "spread") else null
        DotBadge(
            Modifier.drawBehind {
                spread?.let { drawCircle(highlight.copy(alpha = 0.7f * (1f - it.value)), radius = size.minDimension / 2 * (1f + 1.6f * it.value)) }
            },
        )
    }
}

/** A dock item's name for TalkBack: its label, then its dot when it has one. */
@HiddenFromObjC
fun dockItemName(vararg parts: String?): String = parts.filterNotNull().joinToString(", ")

/**
 * The dock: a glass capsule with the user's [items] (Library, Playlists, Search and Tools by default), the selected one
 * marked by the sung line, none while the tab shown is off the bar; a dot on Tools when something there needs the user,
 * and a pinging one on Huddle while a friend plays now ([live]).
 * [style]: Standard, 64 dp, each icon over its name (all names a little smaller when one would not fit, else icons
 * only), or Slim, 48 dp, icons only (user 2026-11-18); without names, holding an icon shows its name. TalkBack hears
 * every item's name either way.
 * [capsule] and [itemTarget]: the first-run tour's marks on the capsule and on each item.
 */
@Composable
@HiddenFromObjC
fun Dock(items: List<DockTab>, selected: DockTab, style: DockStyle, dot: Boolean, onSelect: (DockTab) -> Unit, capsule: Modifier, itemTarget: (DockTab) -> Modifier, modifier: Modifier = Modifier, live: Boolean = false) {
    GlassSurface(null, CircleShape, modifier.fillMaxWidth().padding(horizontal = 12.dp).then(capsule), solid = true) {
        DockItems(items, selected, style, dot, onSelect, live, itemTarget)
    }
}

/**
 * The items in equal slots ([DockSlots]), and the sung line under the selected one; its leading end travels faster, so
 * it stretches on the way. The names' size is one for all ([dockLabelShare]), measured at the selected weight so none
 * grows past its room when picked.
 */
@Composable
private fun DockItems(items: List<DockTab>, selected: DockTab, style: DockStyle, dot: Boolean, onSelect: (DockTab) -> Unit, live: Boolean, itemTarget: (DockTab) -> Modifier) {
    val highlight = LocalBrandColors.current.highlight
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val line = items.indexOf(selected)
    // Made again whenever the line comes back after a tab off the bar, so it shows at its item at once.
    val start = remember(line >= 0) { Animatable(line.toFloat()) }
    val end = remember(line >= 0) { Animatable(line.toFloat()) }
    LaunchedEffect(line, reduced) {
        if (line < 0) return@LaunchedEffect
        val target = line.toFloat()
        if (reduced) {
            start.snapTo(target)
            end.snapTo(target)
            return@LaunchedEffect
        }
        val forward = target > start.value
        launch { start.animateTo(target, if (forward) LINE_TRAIL else LINE_LEAD) }
        launch { end.animateTo(target, if (forward) LINE_LEAD else LINE_TRAIL) }
    }
    val slim = style == DockStyle.SLIM
    val labels = items.map { stringResource(it.label) }
    val full = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    BoxWithConstraints {
        val room = (maxWidth - DOCK_SIDE * 2) / items.size.coerceAtLeast(1) - DOCK_LABEL_SIDE * 2
        val share = if (slim) null else remember(labels, room, full, density) {
            val widest = labels.maxOfOrNull { measurer.measure(it, full.copy(fontWeight = FontWeight(650)), maxLines = 1, softWrap = false).size.width } ?: 0
            dockLabelShare(widest.toFloat(), with(density) { room.toPx() })
        }
        val names = share?.let { full.copy(fontSize = full.fontSize * it, lineHeight = full.lineHeight * it) }
        val height = if (slim) SLIM_DOCK_HEIGHT else DOCK_HEIGHT
        Layout(
            content = {
                items.forEachIndexed { index, tab ->
                    DockItem(tab, labels[index], tab == selected, dot && tab == DockTab.TOOLS, live && tab == DockTab.HUDDLE, names, height, itemTarget(tab)) { onSelect(tab) }
                }
            },
            modifier = Modifier
                .selectableGroup()
                .heightIn(min = height)
                .padding(horizontal = DOCK_SIDE)
                .drawWithCache {
                    // Built again only when the bar's size or items change; while the line travels only the draw runs.
                    val slots = DockSlots(items.size, size.width.roundToInt())
                    val half = SUNG_LINE_WIDTH.toPx() / 2
                    val thick = SUNG_LINE_HEIGHT.toPx()
                    val top = size.height - (if (slim) SLIM_LINE_BOTTOM else LINE_BOTTOM).toPx() - thick
                    onDrawBehind {
                        if (line < 0) return@onDrawBehind
                        val left = slots.middle(min(start.value, end.value)) - half
                        val right = slots.middle(max(start.value, end.value)) + half
                        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - right else left
                        drawRoundRect(highlight, Offset(x, top), Size(right - left, thick), CornerRadius(thick / 2))
                    }
                },
        ) { measurables, constraints ->
            // Each item gets its slot here, not from a Row's weight: Material's TooltipBox puts the modifier it is
            // given on a box inside one of its own, so the weight of an item without a name (Slim, or Standard with
            // its names left out) never reached the Row, and the first such item took the whole bar (user 2026-11-19).
            val slots = DockSlots(measurables.size, constraints.maxWidth)
            val placeables = measurables.mapIndexed { index, item ->
                item.measure(Constraints(minWidth = slots.size(index), maxWidth = slots.size(index), maxHeight = constraints.maxHeight))
            }
            val tallest = (placeables.maxOfOrNull { it.height } ?: 0).coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(constraints.maxWidth, tallest) {
                placeables.forEachIndexed { index, item -> item.placeRelative(slots.start(index), 0) }
            }
        }
    }
}

/**
 * One item: its icon (filled while selected, maybe with its dot) over its name in [names]' style, or, with no [names],
 * the icon alone in the middle of the bar's [height], where a hold shows the name in a tooltip.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DockItem(tab: DockTab, label: String, selected: Boolean, dot: Boolean, live: Boolean, names: TextStyle?, height: Dp, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val brand = LocalBrandColors.current
    // The label and icon take the selected look over the line's own travel time, never at once.
    val lit by animateFloatAsState(if (selected) 1f else 0f, motion(tween(Motion.SHORT_MS, easing = Motion.Standard), LocalReducedMotion.current), label = "dock item")
    val name = dockItemName(label, if (dot) stringResource(Res.string.nav_attention) else null, if (live) stringResource(Res.string.huddle_live_dot) else null)
    val press = PressIndication(RoundedCornerShape(20.dp), 0.92f)
    val icon: @Composable () -> Unit = {
        Box(Modifier.testTag(DOCK_ICON_TAG)) {
            Icon(
                painterOf(if (selected) tab.selectedIcon else tab.icon),
                contentDescription = null,
                tint = lerp(colors.onSurfaceVariant, brand.highlight, lit),
                modifier = Modifier.size(24.dp),
            )
            DockDot(dot || live, Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp), ping = live)
        }
    }
    if (names != null) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = modifier
                .selectable(selected, interactionSource = null, indication = press, role = Role.Tab, onClick = onClick)
                .semantics { contentDescription = name }
                .heightIn(min = 56.dp)
                .padding(top = 9.dp, bottom = 14.dp),
        ) {
            icon()
            Text(
                label,
                style = names,
                fontWeight = lerp(FontWeight.Medium, FontWeight(650), lit),
                color = lerp(colors.onSurfaceVariant, colors.onSurface, lit),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(top = 2.dp).clearAndSetSemantics {},
            )
        }
        return
    }
    val tip = rememberTooltipState()
    val scope = rememberCoroutineScope()
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = tip,
        modifier = modifier,
        enableUserInput = false,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .semantics { this.selected = selected }
                .combinedClickable(interactionSource = null, indication = press, role = Role.Tab, onLongClick = { scope.launch { tip.show() } }, onClick = onClick)
                .semantics { contentDescription = name }
                .fillMaxWidth()
                .heightIn(min = height),
        ) { icon() }
    }
}

/** A bar item's icon's test tag: it is no TalkBack stop of its own, so device tests find it by this. */
@HiddenFromObjC
const val DOCK_ICON_TAG: String = "dock icon"

/** One spread of the live dot's ring (the mockup's ping). */
private const val PING_MS = 1_800

/** The sung line sits this far above the capsule's bottom edge, under the labels; on the Slim bar a little lower. */
private val LINE_BOTTOM = 7.dp
private val SLIM_LINE_BOTTOM = 5.dp

/** The bar's height: Standard, and Slim (user 2026-11-18). */
private val DOCK_HEIGHT = 64.dp
private val SLIM_DOCK_HEIGHT = 48.dp

/** The room at the capsule's ends, and at each side of a name, so neighbours' names never touch. */
private val DOCK_SIDE = 6.dp
private val DOCK_LABEL_SIDE = 2.dp
private val LINE_LEAD = spring(dampingRatio = 0.8f, stiffness = 700f, visibilityThreshold = 0.001f)
private val LINE_TRAIL = spring(dampingRatio = 0.8f, stiffness = 260f, visibilityThreshold = 0.001f)
