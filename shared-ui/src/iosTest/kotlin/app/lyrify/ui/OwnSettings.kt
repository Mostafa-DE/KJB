package app.lyrify.ui

import app.lyrify.books.IosBooks
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.IosPlaylists
import app.lyrify.library.search.IosSearch
import app.lyrify.settings.IosSettings
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import kotlin.random.Random
import kotlin.test.assertTrue

/**
 * A test's settings, playlists, Favourites and recent searches ([IosUiGraph]'s) in a folder of its own, not the simulator's KJB folder:
 * [start] before it, [close] after. With [library] its songs, those in [songs], and its books too; without, nothing but
 * the test reads the settings.
 */
internal class OwnSettings(private val library: Boolean = false) {
    val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-settings-${Random.nextLong().toULong()}"
    val file = folder / "datastore" / "settings.json"
    val songs = folder / "songs"

    /** KJB started, or started again: the stores before let go, [text] put in the settings' file, then new stores over the files. */
    fun start(text: String? = null) {
        letGo()
        if (text != null) {
            FileSystem.SYSTEM.createDirectories(checkNotNull(file.parent))
            FileSystem.SYSTEM.write(file) { writeUtf8(text) }
        }
        IosSettings.store { folder }
        IosPlaylists.store { folder }
        IosSearch.recent { folder }
        if (library) {
            // The library waits for the books' marks, read on the main queue, which a waiting Compose test does not run.
            val books = IosBooks.store { folder }
            assertTrue(mainUntil { books.ready.value }, "books not read")
            FileSystem.SYSTEM.createDirectories(songs)
            IosLibraryGraph.graph { songs }
        }
    }

    fun close() {
        letGo()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    private fun letGo() {
        runBlocking {
            // First: it reads the settings.
            IosLibraryGraph.close()
            IosSettings.close()
            IosPlaylists.close()
            IosSearch.close()
        }
        if (library) IosBooks.close()?.let { work -> assertTrue(mainUntil { work.isCompleted }, "books not closed") }
    }
}
