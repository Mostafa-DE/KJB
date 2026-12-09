@file:kotlin.jvm.JvmName("PlayLogShared")

package app.lyrify.stats

/** A row of `plays.db` as a query gives it: a column's value by its name, null when it is NULL or of another kind. */
interface PlayRow {
    fun text(column: String): String?

    fun number(column: String): Long?
}
