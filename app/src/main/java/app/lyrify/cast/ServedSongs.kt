package app.lyrify.cast

import android.content.Context
import android.graphics.Bitmap
import app.lyrify.auto.CarCovers
import app.lyrify.auto.coverUri
import app.lyrify.downloads.DownloadFolders
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.SongFiles
import app.lyrify.library.FolderSource
import app.lyrify.library.Song
import app.lyrify.library.displayTitle
import app.lyrify.player.CoverFound
import app.lyrify.player.Projected
import app.lyrify.settings.LibrarySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException

/**
 * The queue's songs as the TV gets them from [server], their titles as [settings] show them. A song's file and its cover each
 * have [waitMs] to be read. [log] gets an exception's name only.
 */
class ServedSongs(
    private val context: Context,
    private val server: SongServer,
    private val settings: () -> LibrarySettings,
    private val waitMs: Long = WAIT_MS,
    private val log: (String) -> Unit,
) : TvSongs {
    /**
     * [item] with its file and cover at new addresses; null when there is no file of it to give: gone, empty, not to be opened
     * in time, or a friend's not all here. Its cover is the session's; none for a song without one, or one not read in time.
     */
    override suspend fun ready(item: Projected): TvSong? {
        val song = item.song
        val file = try {
            inTime(files) { file(song) } ?: throw InterruptedIOException()
        } catch (e: IOException) {
            log("cast: a song not read, ${e.javaClass.simpleName}")
            return null
        }
        val cover = inTime(covers) { cover(song) }
        // Handed out only here, with nothing left to wait for: cancelled before, it leaves no address behind.
        return TvSong(item.uid, server.song(file), file.type, displayTitle(song, settings()), song.artist, song.album, cover?.let(server::song), song.durationMs.takeIf { it > 0 })
    }

    /** [song]'s addresses are gone, its cover's too. */
    override fun forget(song: TvSong) {
        server.forget(song.url)
        song.cover?.let(server::forget)
    }

    /** What [read] gives, null after [waitMs]: on one of [threads], as a read that hangs can't be cancelled. */
    private suspend fun <T> inTime(threads: CoroutineScope, read: () -> T): T? {
        val reading = threads.async { read() }
        return try {
            withTimeoutOrNull(waitMs) { reading.await() }
        } finally {
            reading.cancel()
        }
    }

    /** [song]'s file, opened once to see that it can be; an IOException when there is none to give. Blocking. */
    private fun file(song: Song): CastFile {
        val file = File(if (song.path.startsWith("${SongFiles.SCHEME}://")) HuddleGraph.files(context).file(song.path) ?: throw FileNotFoundException() else song.path)
        // Android plays more endings than FolderSource lists. Of one nobody knows the TV is told nothing, and tries.
        val type = song.mimeType?.takeIf(CastFile::isType)
            ?: FolderSource.mimeTypeOf(file.extension)
            ?: DownloadFolders.mime(file.extension).takeIf { it.startsWith("audio/") }
            ?: "application/octet-stream"
        return CastFile.of(file, type).also {
            it.open(0).close()
            if (it.length == 0L) throw IOException("empty")
        }
    }

    /**
     * [song]'s own cover as the server draws it; null without one, or when it can't be read or drawn now. Not from the
     * session's kept covers (PlaybackService.sessionCover): asked for the songs ahead, those set the lock screen's read aside.
     * Blocking.
     */
    private fun cover(song: Song): CastFile? {
        val found = CarCovers.read<CoverFound<CastFile>>(context, coverUri(CarCovers.uris(context), song), { own ->
            server.cover(ByteArrayOutputStream().also { own.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())?.let { CoverFound.Own(it) } ?: CoverFound.NoArt
        }) { CoverFound.NoArt }
        return (found as? CoverFound.Own)?.cover
    }

    private companion object {
        /** The first sound on the TV waits for its song's file and cover. */
        const val WAIT_MS = 3_000L

        /** Two at once each, for every session together, so reads that hang hold no more threads than these. */
        val files = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))
        val covers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))
    }
}
