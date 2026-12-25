@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.library

import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.lyrics.EmbeddedLyrics
import app.lyrify.player.CoverFound
import okio.FileSystem
import okio.IOException
import okio.Path
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * A song's real [file] as it is now, for its cover: another [size] or [modifiedMs] is another picture. [folder] is where a
 * song without one of its own finds the album's, as Android's thumbnails do; null where they look for none.
 */
@HiddenFromObjC
data class SongPicture(val file: Path, val size: Long?, val modifiedMs: Long?, val folder: Path?) {
    /** The song's own picture, else its folder's best, none over [EmbeddedLyrics.MAX_PICTURE_BYTES]; null when that can't be told now, or for a song that can't be read. Blocking. */
    fun read(): CoverFound<ByteArray>? {
        val own = AvTagReader().picture(file)
        if (own != CoverFound.NoArt || folder == null) return own
        return try {
            // Of equals the first by name, where Android takes the first its storage lists.
            FileSystem.SYSTEM.list(folder).filter { !it.name.startsWith('.') && rank(it.name) >= 0 }.sorted().sortedByDescending { rank(it.name) }
                .firstOrNull { (FileSystem.SYSTEM.metadata(it).size ?: 0) in 1..EmbeddedLyrics.MAX_PICTURE_BYTES }
                ?.let { CoverFound.Own(FileSystem.SYSTEM.read(it) { readByteArray() }) } ?: CoverFound.NoArt
        } catch (_: IOException) {
            null
        }
    }

    companion object {
        /** The picture of the song at [path], the library's or one a Camp or a friend brought; null when its file isn't there now. Blocking. */
        fun of(path: String): SongPicture? = of(path, IosLibraryGraph.made?.source?.fileOf(SongRef(path)), IosHuddleGraph.made?.fileOf(path))

        /** As [of], from the library's [own] file of the song, or the one a Camp or a friend [brought]. */
        internal fun of(path: String, own: Path?, brought: Path?): SongPicture? {
            val file = own ?: brought ?: return null
            return try {
                val now = FileSystem.SYSTEM.metadata(file)
                SongPicture(file, now.size, now.lastModifiedAtMillis, own?.parent?.takeIf { it.name != "Download" && '/' in path.removePrefix(FolderSource.DOCUMENTS) })
            } catch (_: IOException) {
                null
            }
        }

        /** Which of a folder's files is its album's picture, as Android's ThumbnailUtils ranks them; -1 for none. */
        private fun rank(name: String): Int = name.lowercase().let {
            when {
                it == "albumart.jpg" -> 4
                !it.endsWith(".jpg") -> if (it.endsWith(".png")) 0 else -1
                it.startsWith("albumart") -> 3
                "albumart" in it -> 2
                else -> 1
            }
        }
    }
}
