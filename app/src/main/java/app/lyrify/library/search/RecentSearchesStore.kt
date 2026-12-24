package app.lyrify.library.search

import app.lyrify.data.StartedOver
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The recent searches in one app-private file (Android's backup skips it, as allowBackup is off; KJB's own backup
 * carries them in its searches section, and a restore adds them with [RecentSearches.addAll]), written whole or not at
 * all (written aside, then moved over). One that cannot be read is logged by its size only, and the list starts over.
 * Blocking.
 */
class RecentSearchesStore(private val file: File, private val log: (String) -> Unit = {}) {
    /**
     * Whether the file was read, or there is none: false while the one there cannot be, until a save writes over it, so
     * a backup leaves the searches out rather than keep none.
     */
    @Volatile
    var readable: Boolean = false
        private set

    fun load(): List<String> {
        readable = !file.isFile
        if (!file.isFile) return emptyList()
        val text = try {
            file.readText()
        } catch (e: IOException) {
            log("recent searches: not readable (${e.javaClass.simpleName}), starting over")
            return emptyList()
        }
        val searches = RecentSearchesJson.decode(text) ?: return emptyList<String>().also {
            // No copy is kept: the note tells a backup the searches are lost, so the backups that hold them stay. The file
            // starts over too, so the note alone keeps them out and Start fresh sticks.
            try {
                StartedOver(file.absoluteFile.parentFile ?: throw IOException("no folder"), NOTE).mark()
                log("recent searches: stored file unreadable (${text.length} chars), starting over")
                save(emptyList())
            } catch (e: IOException) {
                log("recent searches: stored file unreadable (${text.length} chars), starting over, no note made (${e.javaClass.simpleName})")
            }
        }
        readable = true
        return searches
    }

    /** False when they could not be written; the file before stays then. */
    fun save(searches: List<String>): Boolean {
        val aside = File(file.path + TMP)
        return try {
            file.parentFile?.mkdirs()
            aside.writeText(RecentSearchesJson.encode(searches))
            Files.move(aside.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            readable = true
            true
        } catch (e: IOException) {
            aside.delete()
            log("recent searches: not written (${e.javaClass.simpleName})")
            false
        }
    }

    companion object {
        /** Its [StartedOver] note, beside the file: a backup leaves the searches out while it is there. */
        const val NOTE: String = "search-history"
        private const val TMP: String = ".tmp"
    }
}
