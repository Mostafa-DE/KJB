@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.runtime.staticCompositionLocalOf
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
}

@HiddenFromObjC
val LocalUiGraph = staticCompositionLocalOf<UiGraph> {
    error("No UiGraph: provide LocalUiGraph above this composable.")
}
