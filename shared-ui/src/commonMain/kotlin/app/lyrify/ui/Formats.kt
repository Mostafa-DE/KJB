@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

// Numbers, dates and sizes as each phone writes them (lyrify-bench handoff/ios/u-plan.md 3, design.md 5.6).

import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * [number] as Android's getString writes a %d: in the phone's own digits, ungrouped, with a plain minus. A shared string
 * takes it as %1$s, for compose resources would put any number in as 0 to 9.
 */
@HiddenFromObjC
expect fun plainNumber(number: Long): String
