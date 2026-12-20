package app.lyrify.ui

import android.content.ContentUris
import android.app.ActivityManager
import android.content.Context
import android.content.res.Resources
import android.provider.MediaStore
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.lerp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.data.LyricsStatus
import app.lyrify.player.OpenedFiles
import app.lyrify.settings.DockStyle
import app.lyrify.settings.DockTab
import app.lyrify.tags.CoverVersions
import coil3.ImageLoader
import coil3.asImage
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.crossfade
import coil3.serviceLoaderEnabled
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.pxOrElse
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.addon.AddonState
import app.lyrify.addon.KjbAddons
import app.lyrify.addon.packageChanges
import app.lyrify.downloads.DlAddon
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext

// The parts of Chrome.kt, Components.kt and BottomBar.kt that still need :app (where each goes: u-plan.md, U2b and U2c).


@Composable
fun rememberDockOffers(): DockOffers {
    val context = LocalContext.current
    val downloads by remember(context) {
        packageChanges(context.applicationContext, KjbAddons.DOWNLOADS.packageName).onStart { emit(Unit) }
            .map { withContext(Dispatchers.IO) { DlAddon.peek(context) != AddonState.Missing } }
    }.collectAsStateWithLifecycle(initialValue = null)
    val library by remember(context) { LibraryGraph.repository(context).state }.collectAsStateWithLifecycle()
    val books = when (val read = library) {
        is LibraryState.Ready -> read.library.books.isNotEmpty()
        LibraryState.Unreadable -> false
        LibraryState.Loading -> null
    }
    return DockOffers(downloads, books)
}

/**
 * Library's top bar buttons for Search and Tools while the bar leaves them off ([offBar]), so both, and Settings in
 * Tools, stay in reach; Tools' button carries its dot, and TalkBack hears it as on the bar. The tour points at them.
 */
@Composable
fun OffBarButtons(bar: DockBar, onSelect: (DockTab) -> Unit) {
    offBar(bar.items).forEach { tab ->
        val dot = tab == DockTab.TOOLS && bar.toolsDot
        val name = dockItemName(stringResource(tab.label), if (dot) stringResource(R.string.nav_attention) else null)
        Box(Modifier.tourTarget(dockStop(tab))) {
            ChromeIconButton(tab.icon, name, { onSelect(tab) })
            if (dot) DotBadge(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp))
        }
    }
}

// The dock

@get:StringRes
val DockTab.label: Int
    get() = when (this) {
        DockTab.LIBRARY -> R.string.nav_library
        DockTab.PLAYLISTS -> R.string.nav_playlists
        DockTab.QUEUES -> R.string.nav_queues
        DockTab.FAVOURITES -> R.string.nav_favourites
        DockTab.DOWNLOADS -> R.string.nav_downloads
        DockTab.BOOKS -> R.string.nav_books
        DockTab.INSIGHTS -> R.string.nav_insights
        DockTab.HUDDLE -> R.string.huddle_title
        DockTab.SEARCH -> R.string.nav_search
        DockTab.TOOLS -> R.string.nav_tools
    }

@get:DrawableRes
val DockTab.icon: Int
    get() = when (this) {
        DockTab.LIBRARY -> R.drawable.ic_library_music
        DockTab.PLAYLISTS -> R.drawable.ic_queue_music
        DockTab.QUEUES -> R.drawable.ic_queues
        DockTab.FAVOURITES -> R.drawable.ic_favorite
        DockTab.DOWNLOADS -> R.drawable.ic_download
        DockTab.BOOKS -> R.drawable.ic_auto_stories
        DockTab.INSIGHTS -> R.drawable.ic_bar_chart
        DockTab.HUDDLE -> R.drawable.ic_group
        DockTab.SEARCH -> R.drawable.ic_search
        DockTab.TOOLS -> R.drawable.ic_handyman
    }

@get:DrawableRes
private val DockTab.selectedIcon: Int
    get() = when (this) {
        DockTab.LIBRARY -> R.drawable.ic_library_music_fill
        DockTab.FAVOURITES -> R.drawable.ic_favorite_fill
        DockTab.TOOLS -> R.drawable.ic_handyman_fill
        // Material Symbols' filled queue_music, download, auto_stories and search are the outlined shapes (or KJB has none);
        // Queues' Up next is strokes, the same in both states.
        else -> icon
    }

/** The dot on Tools: songs to check, duplicate groups not opened yet, or the AI needing the user. */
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
fun dockItemName(vararg parts: String?): String = parts.filterNotNull().joinToString(", ")

/**
 * The dock: a glass capsule with the user's [items] (Library, Playlists, Search and Tools by default), the selected one
 * marked by the sung line, none while the tab shown is off the bar; a dot on Tools when something there needs the user,
 * and a pinging one on Huddle while a friend plays now ([live]).
 * [style]: Standard, 64 dp, each icon over its name (all names a little smaller when one would not fit, else icons
 * only), or Slim, 48 dp, icons only (user 2026-11-18); without names, holding an icon shows its name. TalkBack hears
 * every item's name either way.
 */
@Composable
fun Dock(items: List<DockTab>, selected: DockTab, style: DockStyle, dot: Boolean, onSelect: (DockTab) -> Unit, modifier: Modifier = Modifier, live: Boolean = false) {
    GlassSurface(null, CircleShape, modifier.fillMaxWidth().padding(horizontal = 12.dp).tourChrome(), solid = true) {
        DockItems(items, selected, style, dot, onSelect, live)
    }
}

/**
 * The items in equal slots ([DockSlots]), and the sung line under the selected one; its leading end travels faster, so
 * it stretches on the way. The names' size is one for all ([dockLabelShare]), measured at the selected weight so none
 * grows past its room when picked.
 */
@Composable
private fun DockItems(items: List<DockTab>, selected: DockTab, style: DockStyle, dot: Boolean, onSelect: (DockTab) -> Unit, live: Boolean) {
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
                    DockItem(tab, labels[index], tab == selected, dot && tab == DockTab.TOOLS, live && tab == DockTab.HUDDLE, names, height, Modifier.tourTarget(dockStop(tab))) { onSelect(tab) }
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
    val name = dockItemName(label, if (dot) stringResource(R.string.nav_attention) else null, if (live) stringResource(R.string.huddle_live_dot) else null)
    val press = PressIndication(RoundedCornerShape(20.dp), 0.92f)
    val icon: @Composable () -> Unit = {
        Box(Modifier.testTag(DOCK_ICON_TAG)) {
            Icon(
                painterResource(if (selected) tab.selectedIcon else tab.icon),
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
const val DOCK_ICON_TAG: String = "dock icon"

// Top bars

/**
 * The header of the main pages, the bar's roots (Library, Playlists, Search, Tools and what else the bar holds): the KJB
 * logo at the start, then the page's title in the title style, the page's own actions (user decision 2026-11-11), and at
 * the very end Huddle ([HuddleButton]: in reach from every one but Huddle's own, user 2026-11-23; a pill at the end, user
 * 2026-11-24). One line measured as the list header's: Huddle shows its word only while the title still fits whole
 * beside it ([huddleWord]), else its glyph alone, and the title takes what is left. The logo is decorative, so TalkBack
 * reads one heading, the title alone, then the page's buttons, then Huddle. [below]: more of the band under the line, as
 * Search's field. Inner pages keep [LyrifyTopBar] with Back and their own title.
 */
@Composable
fun MainTopBar(tab: DockTab, under: Boolean, backdrop: GlassBackdrop?, actions: @Composable RowScope.() -> Unit = {}, below: (@Composable () -> Unit)? = null) {
    val title = stringResource(headerPage(tab))
    TopBand(under, backdrop) {
        Column(Modifier.statusBarsPadding()) {
            SubcomposeLayout(Modifier.heightIn(min = BAR_HEIGHT).padding(start = 20.dp, end = 12.dp)) { constraints ->
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val titlePart = subcompose("title") {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) { heading() }) {
                        HeaderLogo()
                        Spacer(Modifier.width(12.dp))
                        Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val own = subcompose("actions") { Row(verticalAlignment = Alignment.CenterVertically, content = actions) }.map { it.measure(loose) }
                val buttons = own.sumOf { it.width }
                val huddle = if (tab == DockTab.HUDDLE) emptyList() else {
                    // Huddle with its word, measured only for its width: a copy never shown, so it runs no clocks of its own.
                    val withWord = subcompose("huddle width") { CompositionLocalProvider(LocalLayerHeaded provides false) { HuddleButton(word = true) {} } }.sumOf { it.measure(loose).width }
                    val word = huddleWord(constraints.maxWidth, titlePart.sumOf { it.maxIntrinsicWidth(constraints.maxHeight) }, buttons, withWord)
                    subcompose("huddle") {
                        // Opened as Tools' Huddle row opens it (so on its name step until one is picked); Back comes back here.
                        val nav = LocalNavigator.current
                        HuddleButton(word) { nav.open(Page.Huddle(), keepOrigin = true) }
                    }.map { it.measure(loose) }
                }
                val end = buttons + huddle.sumOf { it.width }
                // The title shortens (ending in "...") only once Huddle is down to its glyph and the line is still too short.
                val shownTitle = titlePart.map { it.measure(loose.copy(maxWidth = (constraints.maxWidth - end).coerceAtLeast(0))) }
                val height = maxOf((shownTitle + own + huddle).maxOf { it.height }, constraints.minHeight)
                layout(constraints.maxWidth, height) {
                    shownTitle.forEach { it.placeRelative(0, (height - it.height) / 2) }
                    own.forEach { it.placeRelative(constraints.maxWidth - end, (height - it.height) / 2) }
                    huddle.forEach { it.placeRelative(constraints.maxWidth - it.width, (height - it.height) / 2) }
                }
            }
            below?.invoke()
        }
    }
}

/**
 * Whether the main pages' header shows Huddle with its word, from what is measured, never from the font scale alone:
 * only while the [title] whole (the logo, its gap and the words), the page's own [buttons] and Huddle with its word
 * ([huddle]) all fit [maxWidth], so the title keeps priority over the word (user 2026-11-24). Else the glyph alone.
 */
fun huddleWord(maxWidth: Int, title: Int, buttons: Int, huddle: Int): Boolean = title + buttons + huddle <= maxWidth

/** The name a dock destination's header shows after the logo: the dock's own word for it. */
fun headerPage(tab: DockTab): Int = tab.label

/** The header's logo: the launcher's black tile with the Note arm K, as default cover A. */
val HEADER_LOGO = 30.dp

/** The KJB logo at [HEADER_LOGO], its corners rounded as the launcher's; in dark theme a hairline keeps it off the page. Decorative. */
@Composable
private fun HeaderLogo() {
    val shape = RoundedCornerShape(HEADER_LOGO * 10 / 36)
    val edge = if (LocalDarkTheme.current) Modifier.border(1.dp, BrandBlackBorder, shape) else Modifier
    Image(painterResource(R.drawable.kjb_default_cover), contentDescription = null, modifier = Modifier.size(HEADER_LOGO).clip(shape).then(edge))
}

// Toasts

/** Shows the string [message] with the icon and tone that fit it ([messageToast]). */
suspend fun ToastState.say(resources: Resources, @StringRes message: Int, vararg args: Any): Boolean =
    show(messageToast(message, resources.getString(message, *args)))

/** [text], the words of the string or plural [message], with the icon and tone that fit it: failures in the error tone. */
fun messageToast(message: Int, text: String): Toast = when (message) {
    R.string.check_done_synced -> Toast(text, R.drawable.ic_lyrics, Tone.SYNCED)
    R.string.removal_done, R.string.removal_done_samsung, R.plurals.dupes_moved, R.plurals.dupes_moved_some, R.string.tones_deleted,
    R.plurals.trash_deleted, R.plurals.trash_deleted_some,
    -> Toast(text, R.drawable.ic_delete, Tone.NONE)
    R.string.dupes_restored -> Toast(text, R.drawable.ic_restore_from_trash, Tone.SYNCED)
    R.string.check_not_saved, R.string.check_busy, R.string.dupes_trash_unconfirmed -> Toast(text, R.drawable.ic_sync_problem, Tone.ERROR)
    R.string.removal_failed, R.string.dupes_trash_failed, R.plurals.dupes_moved_none, R.plurals.dupes_trash_refused,
    R.plurals.trash_deleted_none, R.plurals.trash_delete_refused,
    R.string.tones_not_saved, R.string.tones_song_unreadable, R.string.tones_not_deleted, R.string.tones_not_renamed,
    R.string.tones_not_played, R.string.tones_clock_not_opened,
    -> Toast(text, R.drawable.ic_error, Tone.ERROR)
    else -> Toast(text)
}

// Covers

/**
 * A song file's cover, by its path: MediaStore's thumbnail of the audio file (its embedded art). [mediaStoreId] is the
 * library's id for it, from the same MediaStore read: with it, a row's cover skips the lookup by path. [version] is the
 * cover's version in this process ([CoverVersions]): [SongCover] fills it in.
 */
data class SongArt(val path: String, val mediaStoreId: Long? = null, val version: Int = 0)

/**
 * Loads a [SongArt] through MediaStore, or a file another app opened from KJB's copy of it ([OpenedFiles.cover]); a song
 * without a cover fails, and the default cover under it shows.
 */
class SongArtFetcher(private val art: SongArt, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val context = options.context
        val px = options.size.width.pxOrElse { DEFAULT_PX }
        val uri = art.mediaStoreId?.let { ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it) } ?: audioUri(context, art.path)
            ?: return OpenedFiles.cover(context, art.path, px)?.let { ImageFetchResult(it.asImage(), isSampled = coverSampled(it.width, it.height, px), dataSource = DataSource.DISK) }
        val bitmap = try {
            context.contentResolver.loadThumbnail(uri, android.util.Size(px, px), null)
        } catch (e: IOException) {
            // No embedded cover: the default cover shows.
            return null
        }
        return ImageFetchResult(bitmap.asImage(), isSampled = coverSampled(bitmap.width, bitmap.height, px), dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<SongArt> {
        override fun create(data: SongArt, options: Options, imageLoader: ImageLoader): Fetcher = SongArtFetcher(data, options)
    }

    private companion object {
        const val DEFAULT_PX = 256
    }
}

/**
 * Whether a cover read for a [px] request, [width] by [height], was cut down from more (Coil's isSampled): only when
 * its longer side reached [px]. MediaStore's thumbnail never grows a cover and cuts one down only to at least the size
 * asked, as an opened copy's does ([OpenedFiles.cover]), so a smaller one is all there is: Coil then hands it to any
 * larger request of the song from memory (MemoryCacheService.isCacheValueValidForSize) instead of reading the same
 * picture again, and a cover read ahead at the player's size is found after the skip whatever its size (PW3).
 */
fun coverSampled(width: Int, height: Int, px: Int): Boolean = maxOf(width, height) >= px

class SongArtKeyer : Keyer<SongArt> {
    override fun key(data: SongArt, options: Options): String = coverKey(data)
}

/** A cover's key in the image loader: its path, and its version once Covers & tags changed the song (apply or Undo). */
fun coverKey(art: SongArt): String = if (art.version == 0) art.path else "${art.path}#${art.version}"

/** Where a [SongCover] is drawn, for where its bitmap is kept in memory ([songCoverRequest]). */
enum class CoverAt {
    /** The Now bar's orb: its bitmap under a key of its own ([barCoverKey]), the one the player's cover starts on. */
    BAR,

    /** The player's: its own size, starting on the bar's bitmap while it loads (as it grows out of the bar). */
    PLAYER,

    /** Anywhere else: starting on whatever size of the song's cover is already in memory. */
    ELSEWHERE,
}

/**
 * The key the Now bar keeps [art]'s cover under in memory: the song's ([coverKey]) marked as the bar's, never the key
 * Coil makes itself for the song (the same, with no extras), so a size loaded elsewhere and the bar's small one never
 * take each other's place.
 */
fun barCoverKey(art: SongArt): MemoryCache.Key = MemoryCache.Key(coverKey(art), mapOf(BAR_EXTRA to "1"))

/**
 * A [SongCover]'s request for [model], drawn [at] the bar, in the player or elsewhere. Coil keeps a cover under its own
 * key for the song at the size it was loaded at, and a smaller one in memory never stands in for a larger request; the
 * bar's is kept apart ([barCoverKey]). A size not loaded yet starts on one already there, never on the default: the
 * player's on the bar's (as it grows out of the bar), any other on the song's own key. A song's cover is asked to fit:
 * [SongArtFetcher] sizes it by its longer side, as MediaStore cuts it down, so Coil's memory check measures that side
 * too and a wide or tall cover is found by every size up to the one read; the screen still crops it (PW3).
 */
fun songCoverRequest(context: Context, model: Any, at: CoverAt = CoverAt.ELSEWHERE): ImageRequest {
    val request = ImageRequest.Builder(context).data(model)
    val art = model as? SongArt ?: return request.build()
    val own = MemoryCache.Key(coverKey(art))
    return when (at) {
        CoverAt.BAR -> request.memoryCacheKey(barCoverKey(art)).placeholderMemoryCacheKey(own)
        CoverAt.PLAYER -> request.placeholderMemoryCacheKey(barCoverKey(art))
        CoverAt.ELSEWHERE -> request.placeholderMemoryCacheKey(own)
    }.scale(Scale.FIT).build()
}

/** The extra on [barCoverKey] that sets the bar's bitmap apart. */
private const val BAR_EXTRA = "kjb#bar"

/**
 * [path]'s cover as the player's backdrop asks for it: its version in this process ([CoverVersions]) is in its key; by
 * the library's [mediaStoreId] when it has one, read with one MediaStore call (PW3).
 */
@Composable
fun backdropArt(path: String, mediaStoreId: Long? = null): SongArt {
    val versions by CoverVersions.versions.collectAsState()
    return SongArt(path, mediaStoreId, versions[path] ?: 0)
}

/**
 * The key the player's backdrop keeps [art]'s small cover under in memory: the song's ([coverKey], so a cover Covers &
 * tags changed is a new key) marked as the backdrop's, so its small bitmap never takes the place of a size the player or
 * a row shows.
 */
fun backdropCoverKey(art: SongArt): MemoryCache.Key = MemoryCache.Key(coverKey(art), mapOf(BACKDROP_EXTRA to "1"))

/**
 * The player's backdrop's request for [art]: [BACKDROP_PX] square (blurred, a larger one would only cost decoding),
 * kept under its own key ([backdropCoverKey]), and starting on whatever size of the song's cover is already in memory
 * while it loads: the blur hides the size. Asked to fit, as [songCoverRequest] asks.
 */
fun backdropRequest(context: Context, art: SongArt): ImageRequest = ImageRequest.Builder(context)
    .data(art)
    .size(BACKDROP_PX)
    .scale(Scale.FIT)
    .memoryCacheKey(backdropCoverKey(art))
    .placeholderMemoryCacheKey(MemoryCache.Key(coverKey(art)))
    .build()

/**
 * The requests that read [art]'s cover into memory ahead of a skip, as the screens will ask for it, so each finds its
 * own key at a size it takes and draws it in its first frame, with no fade (Coil fades no memory hit): the player's
 * cover and the swipe's neighbour at [playerPx] (Coil's own key for the song), the Now bar's at [barPx]
 * ([barCoverKey]), and the backdrop's ([backdropRequest]). [playerPx] is never smaller than the player draws its cover;
 * inexact, as AsyncImage asks for theirs, so a larger bitmap of the song already in memory is not read again (PW3).
 */
fun coverAheadRequests(context: Context, art: SongArt, playerPx: Int, barPx: Int): List<ImageRequest> = listOf(
    songCoverRequest(context, art, CoverAt.PLAYER).newBuilder().size(playerPx),
    songCoverRequest(context, art, CoverAt.BAR).newBuilder().size(barPx),
    backdropRequest(context, art).newBuilder(),
).map { it.precision(Precision.INEXACT).build() }

/** The extra on [backdropCoverKey] that sets the backdrop's bitmap apart. */
private const val BACKDROP_EXTRA = "kjb#backdrop"

/**
 * The image loader of the whole app: song covers from MediaStore, cross-fading in. No network. The covers it keeps in
 * memory take at most [COVERS_IN_MEMORY] of the phone's ordinary heap for an app (its memory class): Coil's own share,
 * which its default takes of the large heap KJB asks for (the manifest's largeHeap), some 100 MB on most phones (PW1).
 * Nothing joins its parts by Coil's service loader: coil-gif's AnimatedImageDecoder would play every GIF or animated
 * WebP, a cover preview in Covers and tags too; only a Camp reaction's own request asks for it ([reactionArtRequest]).
 */
fun songImageLoader(context: Context): ImageLoader =
    ImageLoader.Builder(context)
        .serviceLoaderEnabled(false)
        .components {
            add(SongArtKeyer())
            add(SongArtFetcher.Factory())
        }
        .memoryCache { MemoryCache.Builder().maxSizeBytes((context.getSystemService(ActivityManager::class.java).memoryClass * BYTES_PER_MB * COVERS_IN_MEMORY).toLong()).build() }
        .crossfade(true)
        .build()

/** The share of the ordinary heap the covers in memory may take ([songImageLoader]): a fifth, Coil's default share. */
private const val COVERS_IN_MEMORY = 0.2

private const val BYTES_PER_MB = 1_048_576L

/** The audio file's MediaStore uri, by its path (readable for all audio with All files access). Blocking. */
private fun audioUri(context: Context, path: String): android.net.Uri? {
    @Suppress("DEPRECATION")
    val data = MediaStore.Audio.Media.DATA
    return try {
        context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID), "$data = ?", arrayOf(path), null)
            ?.use { cursor -> if (cursor.moveToFirst()) ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0)) else null }
    } catch (e: SecurityException) {
        null
    }
}

/**
 * A song's cover ([model]: a [SongArt], the player's bitmap, or null) on KJB's default cover ([R.drawable.kjb_default_cover],
 * the one the widget, the notification and Android Auto show too): the default shows until the cover is in, and stays
 * when there is none. A song's cover already in memory at another size (the Now bar's, as the player's cover grows out
 * of it) shows while this size loads, never the default (phone test 2026-11-17); [at] says where it is drawn, for its
 * place in memory ([songCoverRequest]). With [status], its badge sits on the bottom-end corner. Decorative: the song's
 * name and status are text next to it.
 */
@Composable
fun SongCover(
    model: Any?,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    shape: Shape = MaterialTheme.shapes.small,
    status: LyricsStatus? = null,
    at: CoverAt = CoverAt.ELSEWHERE,
) {
    // A song Covers & tags changed gets its new cover at once: its version is part of the key.
    val versions by CoverVersions.versions.collectAsState()
    val shown = (model as? SongArt)?.let { it.copy(version = versions[it.path] ?: 0) } ?: model
    val context = LocalContext.current
    Box(modifier.size(size)) {
        Box(Modifier.fillMaxSize().clip(shape)) {
            Image(painterResource(R.drawable.kjb_default_cover), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (shown != null) {
                val request = remember(shown, context, at) { songCoverRequest(context, shown, at) }
                AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        if (status != null) StatusBadge(status, Modifier.align(Alignment.BottomEnd).padding(1.dp))
    }
}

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
