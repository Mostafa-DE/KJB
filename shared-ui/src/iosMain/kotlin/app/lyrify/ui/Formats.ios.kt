@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.currentLocale
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

@HiddenFromObjC
actual fun plainNumber(number: Long): String = plainNumber(number, NSLocale.currentLocale)

/** [number] as Android's %d writes it in [locale]. */
internal fun plainNumber(number: Long, locale: NSLocale): String = NSNumberFormatter().apply {
    usesGroupingSeparator = false
    negativePrefix = "-"
}.stringFromNumber(NSNumber(longLong = number))!!
