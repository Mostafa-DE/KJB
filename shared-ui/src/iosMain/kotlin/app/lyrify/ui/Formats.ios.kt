@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

@HiddenFromObjC
actual fun plainNumber(number: Long): String = NSNumberFormatter().apply {
    usesGroupingSeparator = false
    negativePrefix = "-"
}.stringFromNumber(NSNumber(longLong = number))!!
