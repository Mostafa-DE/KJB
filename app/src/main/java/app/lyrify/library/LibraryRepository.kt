package app.lyrify.library

import android.content.Context
import android.util.Log
import androidx.datastore.dataStoreFile
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.books.BooksGraph
import app.lyrify.logFailures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.UUID

/** The library's objects, built by hand, one of each per process. */
object LibraryGraph {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + logFailures)
    private var repository: LibraryRepository? = null
    private var playlists: PlaylistsRepository? = null

    /** The current library, read from MediaStore (a debug build: its test folder only). */
    @Synchronized
    fun repository(context: Context): LibraryRepository = repository ?: LibraryRepository(
        source = LibraryReader(context.applicationContext, Lyrify.writes),
        settings = Lyrify.settings(context).settings,
        scope = scope,
        marks = BooksGraph.store(context).marks,
        log = { Log.i(LOG_TAG, it) },
    ).also { repository = it }

    /** [made] put in place of the current library ([repository]; null: read again at its next use), answering the one it replaced: for tests. */
    @Synchronized
    internal fun putRepository(made: LibraryRepository?): LibraryRepository? = repository.also { repository = made }

    /** Playlists and Favourites in app-private `files/datastore/playlists.json`, copies of an unreadable one in `files`. */
    @Synchronized
    fun playlists(context: Context): PlaylistStore = playlists ?: run {
        val app = context.applicationContext
        val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
        val store = playlistsStore(app.dataStoreFile("playlists.json"), app.filesDir, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis, log)
        PlaylistsRepository(store, clock = System::currentTimeMillis, newId = { UUID.randomUUID().toString() }, log = log)
    }.also { playlists = it }

    fun favourites(context: Context): FavouritesPort = playlists(context)
}
