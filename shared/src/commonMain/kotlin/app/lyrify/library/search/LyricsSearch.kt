package app.lyrify.library.search

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.settings.LibrarySettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A song found by its lyrics: its [title] as shown, the first [line] that matched, when it is sung, and where it matched. */
data class LyricHit(val song: Song, val title: String, val line: String, val timeMs: Long?, val match: Match)

/** Search's songs by their lyrics: Android's LyricsIndex. */
interface LyricsSearch {
    /** Moves each time the index changes: results found before may be out of date. */
    val version: StateFlow<Int>

    /** True while lyrics are being read: In lyrics may be missing songs. */
    val building: StateFlow<Boolean>

    /** The songs of [library] with a line that has [query]'s words, titles as [settings] shows them: from the [from]th found, at most [limit]. */
    suspend fun find(query: String, library: Library, settings: LibrarySettings, from: Int = 0, limit: Int = Int.MAX_VALUE): List<LyricHit>

    /** How many songs [find] has for [query] in all. */
    suspend fun count(query: String): Int
}

/** No song is found by its lyrics: tests, and the iPhone till its lyrics index is made. */
object NoLyricsSearch : LyricsSearch {
    override val version: StateFlow<Int> = MutableStateFlow(0)
    override val building: StateFlow<Boolean> = MutableStateFlow(false)

    override suspend fun find(query: String, library: Library, settings: LibrarySettings, from: Int, limit: Int): List<LyricHit> = emptyList()

    override suspend fun count(query: String): Int = 0
}
