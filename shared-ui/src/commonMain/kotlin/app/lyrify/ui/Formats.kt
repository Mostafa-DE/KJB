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

/** A minute, the resolution the relative lines ask for (`DateUtils.MINUTE_IN_MILLIS`). */
@HiddenFromObjC
const val MINUTE_MILLIS: Long = 60_000

/** A day, the resolution a card's day asks for (`DateUtils.DAY_IN_MILLIS`). */
@HiddenFromObjC
const val DAY_MILLIS: Long = 86_400_000

/**
 * [timeMillis] against [nowMillis], in steps no finer than [minResolutionMillis]: "5 minutes ago", "Yesterday",
 * "Jun 7, 2026". The screens pass [MINUTE_MILLIS] or [DAY_MILLIS].
 */
@HiddenFromObjC
expect fun relativeTime(timeMillis: Long, nowMillis: Long, minResolutionMillis: Long): String

/** A minute span in the short form: "5 min. ago", "Yesterday", "June 7". */
@HiddenFromObjC
expect fun relativeTimeShort(timeMillis: Long, nowMillis: Long): String

/** [timeMillis] as a clock time, on a 24-hour clock when [hour24]. */
@HiddenFromObjC
expect fun clockTime(timeMillis: Long, hour24: Boolean): String

/** [bytes] as a short file size: "1.5 MB". */
@HiddenFromObjC
expect fun shortFileSize(bytes: Long): String

/** [names] as the phone writes a list: "Wren, Auk, and Kit". */
@HiddenFromObjC
expect fun nameList(names: List<String>): String

/** [number] with grouping separators: "1,234". */
@HiddenFromObjC
expect fun groupedNumber(number: Int): String

/** [number] with a sign, as a %+d writes it: "+3", "-2", "+0". */
@HiddenFromObjC
expect fun signedNumber(number: Int): String

/** [timeMillis] as an abbreviated month and a year: "Nov 2026". */
@HiddenFromObjC
expect fun monthYear(timeMillis: Long): String
