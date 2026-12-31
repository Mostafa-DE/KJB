package app.lyrify.cast

import android.content.Context
import android.graphics.Bitmap
import app.lyrify.auto.CarCovers
import app.lyrify.auto.coverUri
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.SongFiles
import app.lyrify.library.FolderSource
import app.lyrify.library.Song
import app.lyrify.library.displayTitle
import app.lyrify.player.CoverFound
import app.lyrify.player.Projected
import app.lyrify.settings.LibrarySettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * The queue's songs as the TV gets them from [server], their titles as [settings] show them. [log] gets an exception's name
 * only.
 */
class ServedSongs(private val context: Context, private val server: SongServer, private val settings: () -> LibrarySettings, private val log: (String) -> Unit) {
    /**
     * [item] with its file and cover at new addresses; null when there is no file of it to give: gone, empty, not to be opened,
     * or a friend's still arriving. Its cover is the session's; none for a song without one, or one not read in [COVER_MS].
     */
    suspend fun ready(item: Projected): TvSong? {
        var made: TvSong? = null
        try {
            return withContext(Dispatchers.IO) {
                val song = item.song
                val sent = song.path.startsWith("${SongFiles.SCHEME}://")
                val file = File(if (sent) HuddleGraph.files(context).file(song.path) ?: return@withContext null else song.path)
                // Android plays more endings than FolderSource lists: the TV is told nothing of those, and tries.
                val type = song.mimeType?.takeIf(CastFile::isType) ?: FolderSource.mimeTypeOf(file.extension) ?: "application/octet-stream"
                val served = CastFile.of(file, type)
                try {
                    served.open(0).close()
                    if (served.length == 0L) throw IOException("empty")
                } catch (e: IOException) {
                    log("cast: a song not read, ${e.javaClass.simpleName}")
                    return@withContext null
                }
                // Read on its own, as a read that hangs can't be cancelled.
                val reading = covers.async { cover(song) }
                val image = try {
                    withTimeoutOrNull(COVER_MS) { reading.await() }
                } finally {
                    reading.cancel()
                }
                // The song last: the time since it is what the log tells of a stranger.
                val cover = image?.let(server::cover)
                TvSong(item.uid, server.song(served), type, displayTitle(song, settings()), song.artist, song.album, cover, song.durationMs.takeIf { it > 0 }).also { made = it }
            }
        } catch (e: CancellationException) {
            // Nobody will take back what nobody got.
            made?.let(::forget)
            throw e
        }
    }

    /** [song]'s addresses are gone, its cover's too. */
    fun forget(song: TvSong) {
        server.forget(song.url)
        song.cover?.let(server::forget)
    }

    /** [song]'s own cover as a PNG, as the server makes the one JPEG of it; null without one, or when it can't be read now. Blocking. */
    private fun cover(song: Song): ByteArray? {
        val found = CarCovers.read<CoverFound<ByteArray>>(context, coverUri(CarCovers.uris(context), song), { own ->
            CoverFound.Own(ByteArrayOutputStream().also { own.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
        }) { CoverFound.NoArt }
        return (found as? CoverFound.Own)?.cover
    }

    private companion object {
        /** The first sound on the TV waits for its song's cover. */
        const val COVER_MS = 3_000L

        /** Few at once, for every session together, so covers that hang hold no more threads than these. */
        val covers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))
    }
}
