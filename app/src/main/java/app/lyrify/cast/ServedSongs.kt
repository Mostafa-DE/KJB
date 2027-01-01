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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The queue's songs as the TV gets them from [server], their titles as [settings] show them. A song's file
 * has [fileMs] to be opened, its cover [coverMs] to be read. [log] gets an exception's name only. [dlna] is whether the TV is
 * one with DLNA, whose addresses end as the files do.
 */
class ServedSongs(
    private val context: Context,
    private val server: SongServer,
    private val settings: () -> LibrarySettings,
    private val fileMs: Long = FILE_MS,
    private val coverMs: Long = COVER_MS,
    private val log: (String) -> Unit,
    private val dlna: Boolean = false,
) : TvSongs {
    /**
     * [item] with its file and cover at new addresses; null when there is no file of it to give: gone, empty, not to be opened
     * in time, or a friend's not all here. Its cover is the one the phone shows; none for a song without one, or one not read in time.
     */
    override suspend fun ready(item: Projected): TvSong? {
        val song = item.song
        val file = try {
            files.read(song.path, fileMs) { file(song) } ?: throw InterruptedIOException()
        } catch (e: IOException) {
            log("cast: a song not read, ${e.javaClass.simpleName}")
            return null
        }
        val cover = covers.read(song.path, coverMs) { cover(song) }
        // Handed out only here, with nothing left to wait for: cancelled before, it leaves no address behind.
        return TvSong(
            item.uid,
            server.song(file, if (dlna) endingOf(song) else null),
            file.type,
            displayTitle(song, settings()),
            song.artist,
            song.album,
            cover?.let { server.song(it, if (dlna) ".jpg" else null) },
            song.durationMs.takeIf { it > 0 },
        )
    }

    /** [song]'s addresses are gone, its cover's too. */
    override fun forget(song: TvSong) {
        server.forget(song.url)
        song.cover?.let(server::forget)
    }

    /** Its file's own, as far as it can stand in an address. */
    private fun endingOf(song: Song): String = song.path.substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf(ENDING::matches)?.let { ".$it" }.orEmpty()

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
        /** A drive that sleeps may take seconds to open a file. With the cover's time it stays within the engine's 20 s for a start. */
        const val FILE_MS = 10_000L

        /** The first sound on the TV waits for its song's cover. */
        const val COVER_MS = 3_000L

        val ENDING = Regex("[a-z0-9]{1,8}")

        /** For every session together. */
        val files = Reads()
        val covers = Reads()
    }
}

/**
 * Reads on threads of their own, four at most, as one that hangs can't be ended: a path is never read twice at once, so it
 * holds one. Four different files that hang stop the rest till one ends.
 */
private class Reads {
    private val threads = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(4))

    /** The reads going on, by path. */
    private val going = ConcurrentHashMap<String, Deferred<CastFile?>>()

    /**
     * What [read] gives of [path], null after [waitMs]. A read of it still going is waited for in place of a new one, also when
     * whoever began it has left.
     */
    suspend fun read(path: String, waitMs: Long, read: () -> CastFile?): CastFile? {
        val reading = going.computeIfAbsent(path) {
            threads.async {
                try {
                    read()
                } finally {
                    going.remove(path)
                }
            }
        }
        return withTimeoutOrNull(waitMs) { reading.await() }
    }
}
