@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lyrify.data.LyricsStatus
import app.lyrify.settings.DockTab
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.kjb_default_cover
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.roundToInt
import kotlin.native.HiddenFromObjC
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

// Glass

/** What glass chrome blurs: the screen's content, recorded by [glassSource]. */
@HiddenFromObjC
@Stable
class GlassBackdrop internal constructor(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

@HiddenFromObjC
@Composable
fun rememberGlassBackdrop(): GlassBackdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { GlassBackdrop(layer) }
}

/**
 * Records this content for the glass over it, and draws it as usual. On Android 12 and later the layer is a RenderNode,
 * so a scrolling list updates the glass without the glass recording again. Without blur ([enabled] false: Android 11,
 * Battery Saver, raised contrast) nothing is recorded: the glass is solid then and the content draws directly.
 */
@HiddenFromObjC
fun Modifier.glassSource(backdrop: GlassBackdrop, enabled: Boolean): Modifier = if (!enabled) {
    this
} else {
    this
        .onGloballyPositioned { backdrop.origin = it.positionInRoot() }
        .drawWithContent {
            backdrop.layer.record { this@drawWithContent.drawContent() }
            drawLayer(backdrop.layer)
        }
}

/**
 * Frosted glass: the content under it blurred (when [LocalGlassBlur]) under the translucent glass tint, a hairline and a
 * soft shadow; without blur the tint is nearly opaque, so text on it always has its contrast. [solid] (the Now bar and
 * the dock) never blurs: it is the opaque [ChromeColors.bar], with the same hairline and shadow.
 */
@Composable
fun GlassSurface(
    backdrop: GlassBackdrop?,
    shape: Shape,
    modifier: Modifier = Modifier,
    elevation: Dp = GLASS_SHADOW,
    solid: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val chrome = LocalChromeColors.current
    val under = MaterialTheme.colorScheme.background
    val source = backdrop?.takeIf { LocalGlassBlur.current && !solid }
    val blurred = rememberGraphicsLayer()
    val radius = with(LocalDensity.current) { GLASS_BLUR.toPx() }
    val blur = remember(radius) { BlurEffect(radius, radius, TileMode.Clamp) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier = modifier
            .then(if (elevation > 0.dp) Modifier.shadow(elevation, shape, ambientColor = chrome.shadow, spotColor = chrome.shadow) else Modifier)
            .onGloballyPositioned { origin = it.positionInRoot() }
            .clip(shape)
            .drawBehind {
                if (source != null) {
                    // This window of the content, blurred, on the screen's own background (a list draws none of its own).
                    drawRect(under)
                    blurred.renderEffect = blur
                    val offset = origin - source.origin
                    blurred.record { translate(-offset.x, -offset.y) { drawLayer(source.layer) } }
                    drawLayer(blurred)
                    drawRect(chrome.glass)
                } else {
                    drawRect(if (solid) chrome.bar else chrome.glassSolid)
                }
            }
            .border(1.dp, chrome.glassEdge, shape),
    ) {
        // Words on the glass take the theme's ink, light or dark, whatever surrounds the surface.
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { content() }
    }
}

/**
 * A count on a row or a dock item: a coral capsule ringed in [ring], the glass colour unless it sits on something else
 * (the headers' Huddle pill), so it reads as cut out of it. Decorative.
 */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier, ring: Color = MaterialTheme.colorScheme.surfaceContainer) {
    val brand = LocalBrandColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clearAndSetSemantics {}
            .background(ring, CircleShape)
            .padding(2.dp)
            .background(brand.highlight, CircleShape)
            .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
            .padding(horizontal = 5.dp),
    ) {
        Text(formatCount(count), style = MaterialTheme.typography.labelSmall.tabular(), fontWeight = FontWeight.Bold, color = brand.onHighlight, maxLines = 1)
    }
}

/** An 8 dp coral dot with the same ring, for "something needs you". Decorative. */
@Composable
fun DotBadge(modifier: Modifier = Modifier) {
    Box(
        modifier
            .clearAndSetSemantics {}
            .background(MaterialTheme.colorScheme.surfaceContainer, CircleShape)
            .padding(2.dp)
            .size(8.dp)
            .background(LocalBrandColors.current.highlight, CircleShape),
    )
}

// Top bars

/**
 * KJB's top bar: the title in Bricolage, its navigation and actions as glass circles. The page's colour at rest, opaque
 * ([TopBand]); once content is [under] it, a glass band and a hairline fade in. No colour flip. Its line: maybe Back,
 * the title (one heading, in the title style), and the actions at the end, the sign for a TV last ([TvSign]). [below]: more of the band under the line, as
 * [MainTopBar]'s (Insights' period switch).
 */
@Composable
fun LyrifyTopBar(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    under: Boolean = false,
    backdrop: GlassBackdrop? = null,
    navigation: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    below: (@Composable () -> Unit)? = null,
) {
    TopBand(under, backdrop, modifier) {
        Box(Modifier.statusBarsPadding()) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.heightIn(min = BAR_HEIGHT).padding(start = if (navigation != null) 8.dp else 20.dp, end = 12.dp),
                ) {
                    navigation?.let {
                        it()
                        Spacer(Modifier.width(4.dp))
                    }
                    Box(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                        ProvideTextStyle(MaterialTheme.typography.headlineSmall) { title() }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        actions()
                        TvSign()
                    }
                }
                below?.invoke()
            }
        }
    }
}

/**
 * The header of the main pages, the bar's roots (Library, Playlists, Search, Tools and what else the bar holds): the KJB
 * logo at the start, then the page's title in the title style, the page's own actions (user decision 2026-11-11) and the
 * sign for a TV ([TvSign]), then
 * Insights ([InsightsButton], user 2026-12-13) and at the very end Huddle ([HuddleButton]: a pill at the end, user
 * 2026-11-24), each in reach from every root but its own. One line measured as the list header's: so the title fits
 * whole, Insights' word gives way, then Huddle's, then the Insights chip ([headerGiveWay]); only then is the title cut.
 * The logo is decorative, so TalkBack reads one heading, the title alone, then the page's buttons, Insights, then Huddle.
 * [below]: more of the band under the line, as Search's field. Inner pages keep [LyrifyTopBar] with Back and their own
 * title. No Insights or Huddle on a phone without it ([UiFeatures]).
 */
@Composable
fun MainTopBar(tab: DockTab, under: Boolean, backdrop: GlassBackdrop?, actions: @Composable RowScope.() -> Unit = {}, below: (@Composable () -> Unit)? = null) {
    val title = stringResource(headerPage(tab))
    val features = LocalUiGraph.current.features
    val hasInsights = features.insights && tab != DockTab.INSIGHTS
    val hasHuddle = features.huddle && tab != DockTab.HUDDLE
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
                val own = subcompose("actions") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        actions()
                        TvSign()
                    }
                }.map { it.measure(loose) }
                val buttons = own.sumOf { it.width }
                // Insights keeps the top bar's 4 dp item gap before Huddle, clear of Huddle's resting live ring.
                val gap = if (!hasHuddle) 0 else 4.dp.roundToPx()
                // Each pill with its word and without, measured from copies never shown; Huddle's loop no clocks (bars, ring).
                val insightsWide = if (!hasInsights) 0 else subcompose("insights wide") { InsightsButton(word = true) {} }.single().measure(loose).width + gap
                val insightsNarrow = if (!hasInsights) 0 else subcompose("insights narrow") { InsightsButton(word = false) {} }.single().measure(loose).width + gap
                val huddleWide = if (!hasHuddle) 0 else subcompose("huddle wide") { CompositionLocalProvider(LocalLayerHeaded provides false) { HuddleButton(word = true) {} } }.single().measure(loose).width
                val huddleNarrow = if (!hasHuddle) 0 else subcompose("huddle narrow") { CompositionLocalProvider(LocalLayerHeaded provides false) { HuddleButton(word = false) {} } }.single().measure(loose).width
                val giveWay = headerGiveWay(constraints.maxWidth, titlePart.sumOf { it.maxIntrinsicWidth(constraints.maxHeight) }, buttons, insightsWide, insightsNarrow, huddleWide, huddleNarrow)
                val insights = if (!hasInsights || giveWay == GiveWay.INSIGHTS) emptyList() else subcompose("insights") {
                    // Opened as Tools' Insights row or Most played open it, inside the page where it can be; Back comes back here.
                    val nav = LocalNavigator.current
                    InsightsButton(giveWay == GiveWay.NOTHING) { nav.open(Page.Listening, keepOrigin = true) }
                }.map { it.measure(loose) }
                val huddle = if (!hasHuddle) emptyList() else subcompose("huddle") {
                    // Opened as Tools' Huddle row opens it (so on its name step until one is picked); Back comes back here.
                    val nav = LocalNavigator.current
                    HuddleButton(giveWay < GiveWay.HUDDLE_WORD) { nav.open(Page.Huddle(), keepOrigin = true) }
                }.map { it.measure(loose) }
                val end = buttons + insights.sumOf { it.width + gap } + huddle.sumOf { it.width }
                // The title shortens (ending in "...") only once all else has given way and the line is still too short.
                val shownTitle = titlePart.map { it.measure(loose.copy(maxWidth = (constraints.maxWidth - end).coerceAtLeast(0))) }
                val height = maxOf((shownTitle + own + insights + huddle).maxOf { it.height }, constraints.minHeight)
                layout(constraints.maxWidth, height) {
                    shownTitle.forEach { it.placeRelative(0, (height - it.height) / 2) }
                    own.forEach { it.placeRelative(constraints.maxWidth - end, (height - it.height) / 2) }
                    insights.forEach { it.placeRelative(constraints.maxWidth - end + buttons, (height - it.height) / 2) }
                    huddle.forEach { it.placeRelative(constraints.maxWidth - it.width, (height - it.height) / 2) }
                }
            }
            below?.invoke()
        }
    }
}

/** What the main pages' header has given up at its end so its title fits whole, each step after the one before. */
@HiddenFromObjC
enum class GiveWay { NOTHING, INSIGHTS_WORD, HUDDLE_WORD, INSIGHTS }

/**
 * What the main pages' header gives up, from what is measured, never from the font scale alone: the [title] whole (the
 * logo, its gap and the words) and the page's own [buttons] beside Insights and Huddle with their words ([insights],
 * [huddle]) or their glyphs alone. The title keeps priority (user 2026-11-24, 2026-12-13): Insights' word goes, then
 * Huddle's, then the Insights chip (still in Tools); Huddle's glyph stays. Insights' widths take in its gap
 * before Huddle; a pill not on the page measures 0.
 */
@HiddenFromObjC
fun headerGiveWay(maxWidth: Int, title: Int, buttons: Int, insights: Int, insightsGlyph: Int, huddle: Int, huddleGlyph: Int): GiveWay {
    val room = maxWidth - title - buttons
    return when {
        insights + huddle <= room -> GiveWay.NOTHING
        insightsGlyph + huddle <= room -> GiveWay.INSIGHTS_WORD
        insightsGlyph + huddleGlyph <= room -> GiveWay.HUDDLE_WORD
        else -> GiveWay.INSIGHTS
    }
}

/** The name a dock destination's header shows after the logo: the dock's own word for it. */
@HiddenFromObjC
fun headerPage(tab: DockTab): StringResource = tab.label

/** The header's logo: the launcher's black tile with the Note arm K, as default cover A. */
@HiddenFromObjC
val HEADER_LOGO = 30.dp

/** The KJB logo at [HEADER_LOGO], its corners rounded as the launcher's; in dark theme a hairline keeps it off the page. Decorative. */
@Composable
private fun HeaderLogo() {
    val shape = RoundedCornerShape(HEADER_LOGO * 10 / 36)
    val edge = if (LocalDarkTheme.current) Modifier.border(1.dp, BrandBlackBorder, shape) else Modifier
    Image(painterResource(Res.drawable.kjb_default_cover), contentDescription = null, modifier = Modifier.size(HEADER_LOGO).clip(shape).then(edge))
}

/**
 * The band behind a top bar, from the top of the status bar: the page's own colour at rest, opaque ([ChromeColors.topBar]),
 * so a list scrolls under it and never shows through; glass and a hairline while content is [under] it.
 */
@Composable
fun TopBand(under: Boolean, backdrop: GlassBackdrop?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val band by animateFloatAsState(if (under) 1f else 0f, motion(tween(BAND_FADE_MS), LocalReducedMotion.current), label = "band")
    Box(modifier.fillMaxWidth().background(LocalChromeColors.current.topBar)) {
        if (band > 0f) GlassSurface(backdrop, RectangleShape, Modifier.matchParentSize().graphicsLayer { alpha = band }, elevation = 0.dp) {}
        content()
    }
}

/**
 * Whether the list has scrolled under the top bar. The bar keeps the scroll state's limit, as Material's bar does: it is
 * what lets the state say how much content is under it. Changes only when the answer does, not on every scrolled pixel.
 */
@HiddenFromObjC
@ExperimentalMaterial3Api
@Composable
fun TopAppBarScrollBehavior.contentUnder(): Boolean {
    val limit = with(LocalDensity.current) { -BAR_HEIGHT.toPx() }
    SideEffect { if (state.heightOffsetLimit != limit) state.heightOffsetLimit = limit }
    val under by remember(state) { derivedStateOf { state.overlappedFraction > 0.01f } }
    return under
}

/**
 * A round icon button: a 40 dp glass circle in top bars (back, close, actions), or with [glass] false a plain one
 * (inside a field, on a row). The tap, and what TalkBack outlines, take a target of at least 48 dp round it; the press
 * shows on the circle.
 */
@Composable
fun ChromeIconButton(
    icon: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    glass: Boolean = true,
    size: Dp = 40.dp,
    iconSize: Dp = 22.dp,
    tint: Color = LocalContentColor.current,
) {
    ChromeIconButton(contentDescription, onClick, modifier, enabled, glass, size) {
        Icon(painterOf(icon), contentDescription = null, tint = if (enabled) tint else tint.copy(alpha = DISABLED_ALPHA), modifier = Modifier.size(iconSize))
    }
}

/** [ChromeIconButton] with its own drawing in the circle ([content]) in place of an icon: Insights' Play your story. */
@Composable
fun ChromeIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    glass: Boolean = true,
    size: Dp = 40.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val chrome = LocalChromeColors.current
    val source = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
            .minimumInteractiveComponentSize(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .indication(source, PressIndication(CircleShape, 0.9f))
                .then(if (glass) Modifier.background(chrome.glassSolid, CircleShape).border(1.dp, chrome.glassEdge, CircleShape) else Modifier),
            content = content,
        )
    }
}

/** The search field of Songs and the Tone picker: a 52 dp capsule with the search icon, a coral caret and focus ring. */
@Composable
fun LyrifySearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    focus: FocusRequester? = null,
    onSearch: () -> Unit = {},
    trailing: @Composable RowScope.() -> Unit = {},
) {
    LyrifyField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
        placeholder = placeholder,
        shape = CircleShape,
        ring = 1.5.dp,
        leading = { Icon(painterOf(glyph(Glyph.SEARCH)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp)) },
        trailing = trailing,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
    )
}

/** [LyrifySearchField] with its text's selection: Search's own field, whose words each Search tap selects. */
@Composable
fun LyrifySearchField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    focus: FocusRequester? = null,
    onSearch: () -> Unit = {},
    trailing: @Composable RowScope.() -> Unit = {},
) {
    LyrifyField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
        placeholder = placeholder,
        shape = CircleShape,
        ring = 1.5.dp,
        leading = { Icon(painterOf(glyph(Glyph.SEARCH)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp)) },
        trailing = trailing,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
    )
}

// Menus

/** KJB's menu: DropdownMenu (its anchoring, dismiss and focus) as a 20 dp card with a hairline and a soft shadow. */
@HiddenFromObjC
@Composable
fun LyrifyMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
        shadowElevation = 16.dp,
        border = BorderStroke(1.dp, LocalChromeColors.current.glassEdge),
        content = content,
    )
}

/**
 * A menu item: 48 dp, inset from the menu's edge; the selected one on the brand's container with a check, a destructive
 * one in red. A [detail] (what a running sleep timer has left) shows under the text in the quieter ink; [description]
 * is what TalkBack says for the row instead of its words.
 */
@Composable
fun MenuRow(text: String, icon: Int?, onClick: () -> Unit, selected: Boolean = false, destructive: Boolean = false, detail: String? = null, description: String? = null) {
    val colors = MaterialTheme.colorScheme
    val brand = LocalBrandColors.current
    val content = when {
        destructive -> colors.error
        selected -> brand.onHighlightContainer
        else -> colors.onSurface
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .padding(horizontal = 6.dp)
            .fillMaxWidth()
            .sizeIn(minWidth = 160.dp, maxWidth = 280.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) brand.highlightContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 12.dp),
    ) {
        if (icon != null) Icon(painterOf(icon), contentDescription = null, tint = if (destructive || selected) content else colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        if (detail == null) {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = content, modifier = Modifier.weight(1f))
        } else {
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(text, style = MaterialTheme.typography.bodyLarge, color = content)
                Text(detail, style = MaterialTheme.typography.bodyMedium.tabular(), color = colors.onSurfaceVariant)
            }
        }
        if (selected) Icon(painterOf(glyph(Glyph.CHECK)), contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
    }
}

// Toasts

/** A short message: its text, maybe a status icon on its tone, maybe one action. One that [holds] its place is read out before any newer one but its like; one that [wraps] is never cut. */
@Immutable
data class Toast(val text: String, val icon: Int? = null, val tone: Tone? = null, val action: String? = null, val holds: Boolean = false, val wraps: Boolean = false)

/**
 * KJB's messages, in place of SnackbarHostState: one at a time, and the newest wins but over one that [Toast.holds] its
 * place. [show] replaces the message on screen at once, as Android's Snackbar does: the replaced one's caller hears "no
 * action" (its Undo goes away, its change stays done), but a message with an action only at its own time ([toastMillis]),
 * so what its Undo needs (a backup, a record) is never let go sooner than had it stayed. Under one that holds its place a
 * newer one waits, the newest of them, and is shown once that has gone; the message such a one finds on screen waits the
 * same way, and comes back for its whole time, though what its Undo needs is kept for sure only for the time it had at
 * first. [show] waits until its message has gone and says whether its action was tapped. A message floats at the newest
 * [ToastSlot] of an open sheet's or full screen's window, else at the newest one no view covers (the shell's above the Now
 * bar and the dock), over the content, never moving it. [a11y], the window's [LocalAccessibilityManager], stretches each
 * message's time to the phone's accessibility timeout.
 */
@Stable
class ToastState private constructor(private val live: Boolean, private val a11y: AccessibilityManager?) {
    constructor(a11y: AccessibilityManager? = null) : this(live = true, a11y)

    /** The newest last, each with where its layer lies. */
    private val slots = mutableStateListOf<State<LayerPlace>>()

    /** How a message left the screen. */
    internal enum class End {
        /** Its action was tapped. */
        ACTED,

        /** Its time ran out, or it was swiped or dismissed away. */
        DISMISSED,

        /** A newer message took its place. */
        REPLACED,
    }

    /** The message on screen, for [millis] ([toastMillis]); [dismiss] takes it off, [acted] when its action was tapped. */
    class Shown internal constructor(val toast: Toast, internal val millis: Long) {
        internal val result = CompletableDeferred<End>()

        /** Its time runs: on screen, or replaced while it waited. */
        internal val begun = Job()

        fun dismiss(acted: Boolean = false) {
            result.complete(if (acted) End.ACTED else End.DISMISSED)
        }
    }

    var current: Shown? by mutableStateOf(null)
        private set

    /** The message that waits for one that [Toast.holds] its place. */
    private var waiting: Shown? = null

    suspend fun show(toast: Toast): Boolean {
        if (!live || ended) return false
        val shown = Shown(toast, toastMillis(toast, a11y))
        val up = current
        if (up?.toast?.holds == true && !toast.holds) {
            waiting?.run {
                result.complete(End.REPLACED)
                begun.complete()
            }
            waiting = shown
        } else {
            // A message on screen that is replaced goes at once, its action with it: a late tap or timer on it changes nothing.
            // Under one that holds its place it waits instead, and only its action, tapped as it fades, ends it ([ToastPill]).
            if (toast.holds && up?.toast?.holds == false) waiting = up else up?.result?.complete(End.REPLACED)
            current = shown
            shown.begun.complete()
        }
        return try {
            coroutineScope {
                // Its own time: replaced, a message with an action ends for its caller no sooner.
                val due = if (toast.action != null) launch { shown.begun.join(); delay(shown.millis) } else null
                val end = shown.result.await()
                if (end == End.REPLACED) due?.join() else due?.cancel()
                end == End.ACTED
            }
        } finally {
            if (waiting === shown) waiting = null
            if (current === shown) {
                current = waiting?.also { it.begun.complete() }
                waiting = null
            }
        }
    }

    suspend fun show(text: String): Boolean = show(Toast(text))

    /** Whether the screen that showed these messages has gone ([end]): a turn of the phone makes a new one. */
    var ended = false
        private set

    /** The screen has gone: the message on screen and the one that waits end as dismissed, and any message after drops at once. */
    internal fun end() {
        ended = true
        // The waiting one first: a caller that goes on at once would put it on the screen.
        waiting?.dismiss()
        current?.dismiss()
    }

    internal fun register(slot: State<LayerPlace>) {
        slots += slot
    }

    internal fun unregister(slot: State<LayerPlace>) {
        slots -= slot
    }

    /**
     * Whether [slot] shows the message: the newest in a window does, else the newest on top. The newest of all may be under
     * them: the player's slot comes once its queues are read, and a Scaffold's (Settings') as it is laid out.
     * The shell's own ([BottomChrome]) is always on top, so a message under a player with no slot yet still ends.
     */
    internal fun showsIn(slot: State<LayerPlace>): Boolean =
        (slots.lastOrNull { it.value == LayerPlace.WINDOW } ?: slots.lastOrNull { it.value == LayerPlace.TOP }) === slot

    @HiddenFromObjC
    companion object {
        /** Stands in where no message can show (an editor not yet on screen, the lock screen): drops each at once. */
        val Detached = ToastState(live = false, a11y = null)
    }
}

/**
 * An activity's [ToastState], ended with it ([ToastState.end]) so no message's caller waits on it for ever; the newest
 * activity's is [newestToasts].
 */
@Composable
fun rememberToastState(a11y: AccessibilityManager?): ToastState {
    val toasts = remember { ToastState(a11y) }
    DisposableEffect(toasts) {
        newestToasts = toasts
        onDispose {
            toasts.end()
            if (newestToasts === toasts) newestToasts = null
        }
    }
    return toasts
}

/** The [ToastState] of the activity made last, while it lives: where a message a turn of the phone cut short shows again. */
@HiddenFromObjC
var newestToasts by mutableStateOf<ToastState?>(null)
    private set

/**
 * The app's one [ToastState]; each root provides it through its wrapper (setKjbContent, kjbViewController), so the
 * shell, its sheets and full screens find it. A screen with none above it is a mistake and fails loud, in any build.
 */
val LocalToasts = staticCompositionLocalOf<ToastState> { error("No ToastState: provide LocalToasts above this composable (each root does).") }

/** Shows the words of the string [message] as a plain message; [ToastState.show]'s answer. */
@HiddenFromObjC
suspend fun ToastState.say(message: StringResource): Boolean = show(Toast(getString(message)))

/**
 * How long a message stays: 3 s, 6 s with an action or two lines, or the phone's accessibility timeout ([a11y], asked
 * for text, and for controls when it has an action) when that is longer. Never shorter, whatever the phone answers.
 */
fun toastMillis(toast: Toast, a11y: AccessibilityManager?): Long {
    val own = if (toast.action != null || toast.text.length > TWO_LINES) LONG_MS else SHORT_MS
    val asked = a11y?.calculateRecommendedTimeoutMillis(own, containsIcons = toast.icon != null, containsText = true, containsControls = toast.action != null) ?: own
    return maxOf(own, asked)
}

/** Which way a message floats from its [ToastSlot]: up from it (above a dock or buttons), or down from it (under a top bar). */
enum class ToastFloat { UP, DOWN }

/** A message's pill: one line but where it [Toast.wraps], at least this high (the phone test of 2026-11-11 found the old two-line card too big). */
val TOAST_HEIGHT = 40.dp

/** How far a sheet's message floats above the sheet's buttons, or its end. */
internal val SHEET_TOAST_GAP = 8.dp

/** Above and under the words of a message's action. */
private val TOAST_ACTION_PADDING = 8.dp

/** What a message over a sheet takes of the sheet's end, its gap too: the room a sheet leaves under its last row. */
@Composable
fun toastRoom(): Dp {
    // Measured, as Android lets small words grow by a larger share than a line height given in sp.
    val line = rememberTextMeasurer().measure(" ", MaterialTheme.typography.labelLarge).size.height
    return maxOf(TOAST_HEIGHT, with(LocalDensity.current) { line.toDp() } + TOAST_ACTION_PADDING * 2) + SHEET_TOAST_GAP
}

/** How far the shell's message floats above the Now bar, or above the dock when nothing plays: clear of them, close to them. */
val TOAST_GAP = 10.dp

/**
 * Where a message of [size] sits from its slot, [slotWidth] wide: centred, and up from the slot ([ToastFloat.UP], its
 * bottom edge [gap] px above it) or down from it (its top edge [gap] px below it). Never off the slot's start.
 */
fun toastPlace(float: ToastFloat, slotWidth: Int, size: IntSize, gap: Int): IntOffset =
    IntOffset(((slotWidth - size.width) / 2).coerceAtLeast(0), if (float == ToastFloat.UP) -(size.height + gap) else gap)

/**
 * Where the app's message floats in this window. The slot takes no space: the message, a compact pill as wide as its
 * words, is drawn centred over the content, up from the slot ([ToastFloat.UP], its bottom edge the bottom of [padding]
 * above it) or down from it (the top of [padding] below it), and nothing under it moves. Each slot registers while it is
 * composed and one alone shows the message, by where its layer lies ([LocalLayerPlace]): one raised under an open sheet
 * appears in the sheet, and never under a view. Put the slot after the content it floats over, so it draws on top. A newer
 * message replaces the one shown at once, unless that one [Toast.holds] its place: the old one fades, the new one rises in
 * (the prototype's toastIn). [pill] goes on the message itself, as the slot has no height to touch.
 */
@Composable
fun ToastSlot(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(0.dp),
    float: ToastFloat = ToastFloat.UP,
    state: ToastState = LocalToasts.current,
    pill: Modifier = Modifier,
) {
    val slot = rememberUpdatedState(LocalLayerPlace.current)
    DisposableEffect(state) {
        state.register(slot)
        onDispose { state.unregister(slot) }
    }
    val shown = state.current?.takeIf { state.showsIn(slot) }
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val rise = with(density) { TOAST_RISE.roundToPx() }
    val gap = with(density) { (if (float == ToastFloat.UP) padding.calculateBottomPadding() else padding.calculateTopPadding()).roundToPx() }
    AnimatedContent(
        targetState = shown,
        transitionSpec = {
            val enter = if (reduced) {
                fadeIn(tween(TOAST_IN_MS))
            } else {
                fadeIn(tween(TOAST_IN_MS, easing = ToastEasing)) +
                    scaleIn(tween(TOAST_IN_MS, easing = ToastEasing), initialScale = TOAST_SCALE, transformOrigin = TransformOrigin(0.5f, if (float == ToastFloat.UP) 1f else 0f)) +
                    slideInVertically(tween(TOAST_IN_MS, easing = ToastEasing)) { if (float == ToastFloat.UP) rise else -rise }
            }
            (enter togetherWith fadeOut(tween(TOAST_OUT_MS))).using(SizeTransform(clip = false))
        },
        contentAlignment = if (float == ToastFloat.UP) Alignment.BottomCenter else Alignment.TopCenter,
        label = "toast",
        modifier = modifier.floatOver(float, gap),
    ) { message ->
        if (message != null) ToastPill(message, state, pill)
    }
}

/**
 * Measures the message at its own width but reports the slot's width and no height, and draws it centred, [gap] px up
 * or down from this point ([toastPlace]): it never pushes the layout. Its touch is where it is drawn: Compose hit-tests
 * a child outside its parent's bounds unless a layer clips it, so no layer between the message and the screen may clip
 * at the slot (hence SizeTransform(clip = false)).
 */
private fun Modifier.floatOver(float: ToastFloat, gap: Int): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity))
    layout(constraints.maxWidth, 0) { placeable.place(toastPlace(float, constraints.maxWidth, IntSize(placeable.width, placeable.height), gap)) }
}

/**
 * The ink pill: its icon, its words (on one line, ellipsised, or whole on more where the message [Toast.wraps]),
 * its action; hold it to keep it, swipe it away, TalkBack can dismiss it. As it fades behind one that holds its place, only its action does anything, and ends it: else it comes back.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ToastPill(message: ToastState.Shown, state: ToastState, modifier: Modifier) {
    val toast = message.toast
    val up = state.current === message
    // Asked as it happens: the message may have been put behind since this was composed.
    fun leave() {
        if (state.current === message) message.dismiss()
    }
    val chrome = LocalChromeColors.current
    // Its time stops while a finger is on it and starts again, whole, when the finger lifts or pulls the sheet under it.
    var held by remember(message) { mutableStateOf(false) }
    LaunchedEffect(message, held, up) {
        if (held || !up) return@LaunchedEffect
        delay(message.millis)
        leave()
    }
    // As round as the one-line pill, so no corner cuts into the words.
    val shape = if (toast.wraps) RoundedCornerShape(TOAST_HEIGHT / 2) else CircleShape
    SwipeToDismissBox(
        state = rememberSwipeToDismissBoxState(),
        backgroundContent = {},
        modifier = modifier,
        onDismiss = { leave() },
    ) {
        val pill = Modifier
            .shadow(8.dp, shape, ambientColor = chrome.shadow, spotColor = chrome.shadow)
            .background(chrome.toast, shape)
            .then(if (chrome.toastEdge.alpha > 0f) Modifier.border(1.dp, chrome.toastEdge, shape) else Modifier)
            .pointerInput(message) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    held = true
                    waitForUpOrCancellation()
                    held = false
                }
            }
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
                dismiss {
                    leave()
                    true
                }
            }
            .heightIn(min = TOAST_HEIGHT)
            .padding(start = if (toast.icon != null) 8.dp else 16.dp, end = if (toast.action != null && !toast.wraps) 4.dp else 16.dp)
        if (toast.wraps) {
            // The action beside the words where both fit, else under them.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.Center,
                itemVerticalAlignment = Alignment.CenterVertically,
                modifier = pill.padding(vertical = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { ToastWords(toast) }
                ToastAction(message)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = pill) {
                ToastWords(toast)
                ToastAction(message)
            }
        }
    }
}

@Composable
private fun RowScope.ToastWords(toast: Toast) {
    toast.icon?.let { ToneCircle(it, toast.tone ?: Tone.NONE, size = 24.dp) }
    Text(
        toast.text,
        style = MaterialTheme.typography.bodyMedium,
        color = LocalChromeColors.current.onToast,
        maxLines = if (toast.wraps) Int.MAX_VALUE else 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f, fill = false),
    )
}

/** The action keeps to the pill's height; Compose widens its touch to 48 dp, but never takes a touch from a control under it. */
@Composable
private fun ToastAction(message: ToastState.Shown) {
    message.toast.action?.let {
        Text(
            it,
            style = MaterialTheme.typography.labelLarge,
            color = LocalChromeColors.current.toastAction,
            maxLines = 1,
            modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { message.dismiss(acted = true) }.padding(horizontal = 12.dp, vertical = TOAST_ACTION_PADDING),
        )
    }
}

private val GLASS_BLUR = 24.dp
private val GLASS_SHADOW = 16.dp
@HiddenFromObjC
val BAR_HEIGHT = 64.dp
private const val BAND_FADE_MS = 180

/** Material's disabled opacity: a dimmed icon button, a sheet row that cannot act now ([ActionRow]'s enabled). */
internal const val DISABLED_ALPHA = 0.38f

private const val SHORT_MS = 3_000L
private const val LONG_MS = 6_000L

/** About two lines of a toast at the default font size. */
private const val TWO_LINES = 48
/** The prototype's toastIn: 0.28 s on its pop curve, from 16 dp below at 92% size and transparent. */
private const val TOAST_IN_MS = Motion.ARRIVE_MS
private val ToastEasing = Motion.Pop
private const val TOAST_SCALE = 0.92f
private val TOAST_RISE = 16.dp
private const val TOAST_OUT_MS = Motion.QUICK_MS

// Covers

/**
 * A song file's cover, by its path: MediaStore's thumbnail of the audio file (its embedded art). [mediaStoreId] is the
 * library's id for it, from the same MediaStore read: with it, a row's cover skips the lookup by path. [version] is the
 * cover's version in this process (`CoverVersions`): [SongCover] fills it in.
 */
@HiddenFromObjC
data class SongArt(val path: String, val mediaStoreId: Long? = null, val version: Int = 0)

/** Where a [SongCover] is drawn, for where its bitmap is kept in memory (`songCoverRequest` in :app). */
@HiddenFromObjC
enum class CoverAt {
    /** The Now bar's orb: its bitmap under a key of its own (`barCoverKey` in :app), the one the player's cover starts on. */
    BAR,

    /** The player's: its own size, starting on the bar's bitmap while it loads (as it grows out of the bar). */
    PLAYER,

    /** Anywhere else: starting on whatever size of the song's cover is already in memory. */
    ELSEWHERE,

    /** Blurred behind a card, the player or a collection's head: a small one under its own key (`backdropRequest` in :app). */
    BACKDROP,
}

/** Where covers come from: the app sets its own at start ([coverPort]; Android: today's Coil loader). */
@HiddenFromObjC
interface CoverPort {
    /** Each cover's version in this process by song path: Covers & tags bumps it, so a changed cover is a new key. */
    val versions: StateFlow<Map<String, Int>>

    /** [model]'s cover (a [SongArt] at its version, or a bitmap) filling [modifier], cropped, over the default cover; nothing while it loads or when there is none. */
    @Composable
    fun Cover(model: Any, at: CoverAt, modifier: Modifier)

    /** Whether [art]'s small cover ([CoverAt.BACKDROP]) is in memory now, so the player's glow shows it at once ([Backdrop]). */
    @Composable
    fun backdropReady(art: SongArt): Boolean

    /**
     * Reads [covers] into memory one at a time, in their order, as the player ([playerPx]), the Now bar ([barPx]) and the
     * glow will ask for them, so a skip draws its cover in its first frame ([rememberOwnNow]).
     */
    @Composable
    fun ReadAhead(covers: List<SongArt>, playerPx: Int, barPx: Int)
}

/**
 * The app's covers ([CoverPort]), set once at start before anything is drawn: Android's Lyrify.onCreate, the iPhone's
 * MainViewController (u-plan.md D4). Read before that, it fails, so a missing setter never shows blank covers; set to
 * another port after, it fails too (tests swap [appCovers]).
 */
@HiddenFromObjC
var coverPort: CoverPort
    get() = appCovers ?: error("No CoverPort: set coverPort at app start, before the first composition (the Application's onCreate, MainViewController).")
    set(value) {
        check(appCovers == null || appCovers === value) { "coverPort is set once, at app start" }
        appCovers = value
    }

internal var appCovers: CoverPort? = null

/**
 * [path]'s cover as the player's backdrop asks for it: its version in this process (`CoverVersions`) is in its key; by
 * the library's [mediaStoreId] when it has one, read with one MediaStore call (PW3).
 */
@HiddenFromObjC
@Composable
fun backdropArt(path: String, mediaStoreId: Long? = null): SongArt {
    val versions by coverPort.versions.collectAsState()
    return SongArt(path, mediaStoreId, versions[path] ?: 0)
}

/**
 * A song's cover ([model]: a [SongArt], the player's bitmap, or null) on KJB's default cover (`kjb_default_cover`,
 * the one the widget, the notification and Android Auto show too): the default shows until the cover is in, and stays
 * when there is none. A song's cover already in memory at another size (the Now bar's, as the player's cover grows out
 * of it) shows while this size loads, never the default (phone test 2026-11-17); [at] says where it is drawn, for its
 * place in memory (`songCoverRequest` in :app). With [status], its badge sits on the bottom-end corner. Decorative: the song's
 * name and status are text next to it.
 */
@HiddenFromObjC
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
    val versions by coverPort.versions.collectAsState()
    val shown = (model as? SongArt)?.let { it.copy(version = versions[it.path] ?: 0) } ?: model
    Box(modifier.size(size)) {
        Box(Modifier.fillMaxSize().clip(shape)) {
            Image(painterResource(Res.drawable.kjb_default_cover), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (shown != null) coverPort.Cover(shown, at, Modifier.fillMaxSize())
        }
        if (status != null) StatusBadge(status, Modifier.align(Alignment.BottomEnd).padding(1.dp))
    }
}
