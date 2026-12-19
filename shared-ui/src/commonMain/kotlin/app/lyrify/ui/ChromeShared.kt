@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

// The part of :app's Chrome.kt that the shared PageFrame and TabsFrame draw with, the rest following at U1e. Its own
// name, as uiSources (app SourceRoots.kt) keys the ui files by name.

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

// Top bars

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

@HiddenFromObjC
val BAR_HEIGHT = 64.dp
