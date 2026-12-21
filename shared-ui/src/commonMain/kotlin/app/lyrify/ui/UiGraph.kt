@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.runtime.staticCompositionLocalOf
import app.lyrify.settings.DockTab
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * What a shared screen asks of the app, one member group per screen that needs it (lyrify-bench handoff/ios/u-plan.md,
 * D4): Android's AndroidUiGraph forwards to today's graphs; the iPhone's IosUiGraph is idle until its screens come.
 */
@HiddenFromObjC
interface UiGraph {
    /** A double tap's favourite ([rememberDoubleTaps]): adds it and says so, Undo included. */
    suspend fun addFavourite(target: FavouriteTarget)

    /** The features this phone's KJB has of those a platform drops or leaves for later. */
    val features: UiFeatures
}

/**
 * The features one platform drops or leaves for later (handoff/ios/design.md section 7, u-plan.md D5), all on for
 * Android. A row of a feature that is off is not drawn, never greyed.
 */
@HiddenFromObjC
data class UiFeatures(
    val ai: Boolean = true,
    val downloads: Boolean = true,
    val tones: Boolean = true,
    val companion: Boolean = true,
    val startWhenConnected: Boolean = true,
    val widgets: Boolean = true,
    val lockLyrics: Boolean = true,
    val crossfade: Boolean = true,
    val tagEditing: Boolean = true,
    val coversTags: Boolean = true,
    val updates: Boolean = true,
    val trash: Boolean = true,
    val insights: Boolean = true,
) {
    /** Whether the bottom bar may hold [tab] at all: Downloads and Insights only where their features are. */
    fun offers(tab: DockTab): Boolean = when (tab) {
        DockTab.DOWNLOADS -> downloads
        DockTab.INSIGHTS -> insights
        else -> true
    }
}

@HiddenFromObjC
val LocalUiGraph = staticCompositionLocalOf<UiGraph> {
    error("No UiGraph: provide LocalUiGraph above this composable.")
}
