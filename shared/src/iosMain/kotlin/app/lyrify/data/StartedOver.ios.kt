@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.data

import app.lyrify.books.IosBooks
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.IosPlaylists
import app.lyrify.library.search.IosSearch
import app.lyrify.library.search.RecentSearchesFile
import app.lyrify.player.IosPlayerGraph
import app.lyrify.settings.IosSettings
import app.lyrify.stats.PlaysSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** The [StartedOver] notes of the iPhone's stores, what Android's AppBackupStores does for Settings there. */
@HiddenFromObjC
object IosStartedOver {
    /** Where the stores leave them: KJB's folder, and Huddle's own in it, which iCloud backups leave out. */
    private val folders: List<Path> get() = IosHuddleGraph.launchFolder().let { listOf(it, IosHuddleGraph.keysIn(it)) }

    /** Whether Settings has a lost file to tell of. */
    suspend fun told(): Boolean = withContext(Dispatchers.IO) { folders.flatMap { StartedOver.all(FileSystem.SYSTEM, it) }.any(::tells) }

    /** Start fresh ([StartedOver.startFresh]), done to its end though Settings is left; whether there is still one to tell of. */
    suspend fun startFresh(): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        folders.flatMap { StartedOver.startFresh(FileSystem.SYSTEM, it, ::reads) }.any(::tells)
    }

    /** Recent searches keep no copy, so nothing is said of them. */
    private fun tells(note: StartedOver) = note.store != RecentSearchesFile.NOTE

    /** Whether the store that left [note] reads again, as a backup asks it on Android; the answers to "Is this the song?" can't say. */
    private suspend fun reads(note: StartedOver): Boolean = when (note.store) {
        "huddle" -> !IosHuddleGraph.graph().huddle.state.first().standIn
        "playlists" -> IosPlaylists.store().stored() != null
        "settings" -> IosSettings.now() != null
        PlaysSchema.NAME -> IosHuddleGraph.graph().history.received(0, 1) != null
        "queues" -> withContext(Dispatchers.Main) {
            IosPlayerGraph.graph.core.ready.first { it }
            IosPlayerGraph.graph.core.stored
        }
        "song-state" -> withContext(Dispatchers.Main) {
            IosPlayerGraph.graph.extras.ready.first { it }
            IosPlayerGraph.graph.extras.readable
        }
        "books" -> withContext(Dispatchers.Main) {
            // Ready only once books.json could be read, so not waited for without end, with the note gone meanwhile.
            withTimeoutOrNull(BOOKS_WAIT_MS) { IosBooks.store().ready.first { it } } != null
        }
        RecentSearchesFile.NOTE -> IosSearch.recent().run {
            state.first { it != null }
            readable
        }
        else -> true
    }

    /** Past a store's second try, a second after the first. */
    private const val BOOKS_WAIT_MS = 3_000L
}
