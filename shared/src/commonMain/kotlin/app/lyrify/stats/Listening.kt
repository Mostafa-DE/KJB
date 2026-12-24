@file:kotlin.jvm.JvmName("ListeningShared")

package app.lyrify.stats

/** Your listening's periods: this week, this month, this year, or all time, in the phone's own calendar. */
enum class ListeningPeriod { WEEK, MONTH, YEAR, ALL_TIME }
