@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * What a shared screen asks the app to do. Members arrive with the screen that needs them (lyrify-bench handoff/ios/u-plan.md,
 * D4). Android forwards to today's graphs; iPhone answers idle until those screens arrive.
 */
@HiddenFromObjC
interface UiGraph {
    /** A double tap's favourite ([DoubleTap.rememberDoubleTaps]): adds it and says so, Undo included. */
    suspend fun addFavourite(target: FavouriteTarget)
}

@HiddenFromObjC
val LocalUiGraph = staticCompositionLocalOf<UiGraph> {
    error("No UiGraph: provide LocalUiGraph above this composable.")
}
