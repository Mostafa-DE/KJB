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
 * The features one platform drops or leaves for later (handoff/ios/design.md section 7, u-plan.md D5 and 8.1), all on for
 * Android; no defaults, so each graph chooses every new one. A row of a feature that is off is not drawn, never greyed.
 */
@HiddenFromObjC
data class UiFeatures(
    val ai: Boolean,
    val downloads: Boolean,
    val tones: Boolean,
    val companion: Boolean,
    val startWhenConnected: Boolean,
    val widgets: Boolean,
    val lockLyrics: Boolean,
    val crossfade: Boolean,
    val tagEditing: Boolean,
    val coversTags: Boolean,
    val updates: Boolean,
    val trash: Boolean,
    val insights: Boolean,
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

/**
 * The app's [UiGraph], set once at start before anything is drawn: Android's Lyrify.onCreate, the iPhone's
 * MainViewController (u-plan.md D4). Read before that, it fails.
 */
@HiddenFromObjC
var uiGraph: UiGraph
    get() = appGraph ?: error("No UiGraph: set uiGraph at app start, before the first composition (the Application's onCreate, MainViewController).")
    set(value) {
        appGraph = value
    }

internal var appGraph: UiGraph? = null
