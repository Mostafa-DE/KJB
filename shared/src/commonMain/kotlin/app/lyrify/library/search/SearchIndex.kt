@file:kotlin.jvm.JvmName("SearchIndexShared")

package app.lyrify.library.search

import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind

/** The results' queue: "Search · words", with the words as typed. Every search is one place, so Recent keeps one search queue. */
fun searchSource(query: String): QueueSource = QueueSource(SourceKind.SEARCH, "search", query.trim().replace(SPACES, " "))

private val SPACES = Regex("""\s+""")
