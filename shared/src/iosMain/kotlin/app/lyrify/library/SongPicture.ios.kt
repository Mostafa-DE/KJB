@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.library

import app.lyrify.player.CoverFound
import okio.Path
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** A song's real [file] as it is now, for its cover, and the [folder] its album's picture may be in. */
@HiddenFromObjC
data class SongPicture(val file: Path, val size: Long?, val modifiedMs: Long?, val folder: Path?) {
    fun read(): CoverFound<ByteArray>? = null

    companion object {
        fun of(path: String): SongPicture? = null
    }
}
