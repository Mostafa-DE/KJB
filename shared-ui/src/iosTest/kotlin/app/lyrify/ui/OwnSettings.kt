package app.lyrify.ui

import app.lyrify.library.IosPlaylists
import app.lyrify.settings.IosSettings
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import kotlin.random.Random

/** A test's settings, playlists and Favourites ([IosUiGraph]'s) in a folder of its own, not the simulator's KJB folder: [start] before it, [close] after. */
internal class OwnSettings {
    val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-settings-${Random.nextLong().toULong()}"
    val file = folder / "datastore" / "settings.json"

    /** KJB started, or started again: the stores before let go, [text] put in the settings' file, then new stores over the files. */
    fun start(text: String? = null) = runBlocking {
        IosSettings.close()
        IosPlaylists.close()
        if (text != null) {
            FileSystem.SYSTEM.createDirectories(checkNotNull(file.parent))
            FileSystem.SYSTEM.write(file) { writeUtf8(text) }
        }
        IosSettings.store { folder }
        IosPlaylists.store { folder }
        Unit
    }

    fun close() = runBlocking {
        IosSettings.close()
        IosPlaylists.close()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }
}
