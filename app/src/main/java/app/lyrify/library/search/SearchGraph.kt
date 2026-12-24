package app.lyrify.library.search

import android.content.Context
import android.util.Log
import app.lyrify.LOG_TAG
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.logFailures
import app.lyrify.player.LibraryTree
import app.lyrify.player.QueueSource
import app.lyrify.player.TreeSearch
import app.lyrify.settings.LibrarySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import java.io.File

/**
 * Search's songs for a search typed or said in the car ([TreeSearch], auto/CarBrowse.kt), what a song tapped in Search's
 * results plays: the songs found by their names as Search ranks them, then those found only by their [lyrics]; they play
 * as Search's queue ("Search · words").
 */
class SearchSongs(private val lyrics: suspend (query: String, library: Library, settings: LibrarySettings) -> List<Song>) : TreeSearch {
    override suspend fun songs(query: String, library: Library, settings: LibrarySettings): List<Song> =
        searchQueue(SearchGraph.names(library, settings).find(query).songs.map { it.item }, lyrics(query, library, settings))

    override fun source(query: String): QueueSource = searchSource(query)
}

/** Search's objects, built by hand, one of each per process. */
@OptIn(FlowPreview::class)
object SearchGraph {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + logFailures)
    private val asks = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var lyrics: LyricsIndex? = null
    private var recent: RecentSearches? = null

    /** Read and replaced whole, without the lock: see [names]. */
    @Volatile
    private var names: Triple<Library, Boolean, SearchIndex>? = null

    /**
     * The index of [library]'s names, titles as [settings] shows them: the last one built while it is for the same
     * library and the same "Show file names", so opening Search again or a "View all" does not build it again. On
     * Dispatchers.Default, and without the lock [lyrics] and [recent] take, as Compose asks for those on the main thread:
     * a library's index is built first, then put in place whole. Two built at once both serve; the last one is kept.
     */
    fun names(library: Library, settings: LibrarySettings): SearchIndex {
        names?.let { (built, fileNames, index) -> if (built === library && fileNames == settings.showFileNames) return index }
        return SearchIndex.of(library, settings).also { names = Triple(library, settings.showFileNames, it) }
    }

    /**
     * The lyrics index in app-private `databases/search.db`. From its first use it follows the library: it reads the
     * `.lrc` files that changed each time the library changes, and after [refreshLyrics] asks, one update at a time,
     * in the background.
     */
    @Synchronized
    fun lyrics(context: Context): LyricsIndex = lyrics ?: run {
        val app = context.applicationContext
        val index = LyricsIndex(SqliteLyricsIndexStore(app), FileLrcFiles, log = { Log.i(LOG_TAG, it) })
        val library = LibraryGraph.repository(app).state
        scope.launch {
            // Asks come in bursts (each lyrics write changes the ledger): one update after they stop, and a burst during
            // an update gives one more after it.
            merge(library.filterIsInstance<LibraryState.Ready>().map { }, asks.debounce(ASK_DEBOUNCE_MS)).conflate().collect {
                (library.value as? LibraryState.Ready)?.let { index.sync(it.library.songs) }
            }
        }
        index
    }.also { lyrics = it }

    /** Search for the car ([SearchSongs]): the names index, then the songs the lyrics index finds, as many as a car list holds. */
    fun songs(context: Context): TreeSearch = SearchSongs { query, library, settings ->
        lyrics(context).find(query, library, settings, limit = LibraryTree.MAX_CHILDREN).map { it.song }
    }

    /** Looks at the `.lrc` files again soon: Search opened, or lyrics were written or removed. */
    fun refreshLyrics() {
        asks.tryEmit(Unit)
    }

    /** Recent searches in app-private `files/search-history.json`. */
    @Synchronized
    fun recent(context: Context): RecentSearches = recent ?: RecentSearches(
        RecentSearchesStore(File(context.applicationContext.filesDir, "search-history.json")) { Log.w(LOG_TAG, it) },
        scope,
    ).also { recent = it }

    private const val ASK_DEBOUNCE_MS: Long = 2_000
}
