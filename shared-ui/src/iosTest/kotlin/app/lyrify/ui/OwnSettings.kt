package app.lyrify.ui

import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.IosPlaylists
import app.lyrify.library.search.IosSearch
import app.lyrify.settings.IosSettings
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import kotlin.random.Random

/**
 * A test's settings, playlists, Favourites and recent searches ([IosUiGraph]'s) in a folder of its own, not the simulator's KJB folder:
 * [start] before it, [close] after. With [library] its songs too, those in [songs]; without, nothing but the test reads
 * the settings.
 */
internal class OwnSettings(private val library: Boolean = false) {
    val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-settings-${Random.nextLong().toULong()}"
    val file = folder / "datastore" / "settings.json"
    val songs = folder / "songs"

    /** KJB started, or started again: the stores before let go, [text] put in the settings' file, then new stores over the files. */
    fun start(text: String? = null) = runBlocking {
        // First: it reads the settings.
        IosLibraryGraph.close()
        IosSettings.close()
        IosPlaylists.close()
        IosSearch.close()
        if (text != null) {
            FileSystem.SYSTEM.createDirectories(checkNotNull(file.parent))
            FileSystem.SYSTEM.write(file) { writeUtf8(text) }
        }
        IosSettings.store { folder }
        IosPlaylists.store { folder }
        IosSearch.recent { folder }
        if (library) {
            FileSystem.SYSTEM.createDirectories(songs)
            IosLibraryGraph.graph { songs }
        }
        Unit
    }

    fun close() = runBlocking {
        IosLibraryGraph.close()
        IosSettings.close()
        IosPlaylists.close()
        IosSearch.close()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }
}
