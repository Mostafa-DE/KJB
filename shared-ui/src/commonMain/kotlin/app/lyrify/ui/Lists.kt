@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** A list header part's width in pixels: with its word, and as its icon alone. */
@HiddenFromObjC
data class PartWidth(val label: Int, val icon: Int) {
    fun of(withLabel: Boolean): Int = if (withLabel) label else icon
}

/** How the sort chip fits: with its word, as its icon, or left out. */
@HiddenFromObjC
enum class ChipFit { LABEL, ICON, NONE }

/** How the list header fits its width: Shuffle's and Play's words, and the sort chip. */
@HiddenFromObjC
data class HeaderFit(val shuffleLabel: Boolean, val playLabel: Boolean, val chip: ChipFit)

@HiddenFromObjC
fun headerFit(maxWidth: Int, fixed: Int, shuffle: PartWidth, play: PartWidth, chip: PartWidth?): HeaderFit = HeaderFit(false, false, ChipFit.NONE)
