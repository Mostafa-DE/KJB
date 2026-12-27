package app.lyrify.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.RecordSource
import app.lyrify.huddle.SongFiles
import app.lyrify.library.LibraryGraph
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.ui.campOwnSong
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import java.io.FileNotFoundException
import java.io.IOException

/**
 * A song file a friend sent that is still arriving (spec 3.5), as the player reads it: `kjbfile://<fileId>`, from the
 * records here ([RecordSource], huddle/SongFilesCore.kt). A record not here yet is asked for first and waited for on the
 * loader's thread, then an IOException, and Media3 tries again. Decrypted as the records arrive, never in Media3: its
 * AesCipherDataSource cannot read a file with gaps (rt1).
 */
@OptIn(UnstableApi::class)
class ReceivedFileDataSource(private val sources: (fileId: String) -> RecordSource?) : BaseDataSource(false) {
    private var source: RecordSource? = null
    private var uri: Uri? = null
    private var position = 0L
    private var left = 0L

    override fun open(dataSpec: DataSpec): Long {
        val fileId = dataSpec.uri.takeIf { it.scheme == SongFiles.SCHEME }?.encodedAuthority ?: throw IOException("not a song file's address")
        transferInitializing(dataSpec)
        val found = sources(fileId) ?: throw FileNotFoundException("song file not here")
        if (dataSpec.position > found.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        found.hold()
        source = found
        uri = dataSpec.uri
        position = dataSpec.position
        left = if (dataSpec.length == C.LENGTH_UNSET.toLong()) found.size - position else minOf(dataSpec.length, found.size - position)
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val count = (source ?: throw IOException("song file not open")).read(position, buffer, offset, minOf(length.toLong(), left).toInt())
        if (count < 0) return C.RESULT_END_OF_INPUT
        position += count
        left -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        source?.let {
            it.release()
            source = null
            uri = null
            transferEnded()
        }
    }

    class Factory(private val sources: (fileId: String) -> RecordSource?) : DataSource.Factory {
        override fun createDataSource(): DataSource = ReceivedFileDataSource(sources)
    }
}

/** Songs arriving, for the player: what reads them, and their tags. */
@OptIn(UnstableApi::class)
object ReceivedFiles {
    /**
     * The player's data sources (GaplessEngine): Media3's own for a file and a `content:` address, and for any other
     * scheme its base, here KJB's for `kjbfile://`.
     */
    fun factory(context: Context): DataSource.Factory {
        val app = context.applicationContext
        return DefaultDataSource.Factory(app, ReceivedFileDataSource.Factory { fileId -> HuddleGraph.files(app).source(fileId) })
    }

    /** The player's song for [ref] when it is a song arriving (`kjbfile://`); null for any other. */
    fun song(context: Context, ref: SongRef): Song? =
        if (ref.path.startsWith("${SongFiles.SCHEME}://")) HuddleGraph.files(context.applicationContext).arriving.value[ref.path] else null

    /** The favourites for the hearts outside KJB: with the song playing, once kept, by its card's address too, as its queue has it still. */
    @kotlin.OptIn(ExperimentalCoroutinesApi::class)
    fun favourites(context: Context): Flow<List<SongRef>> {
        val stored = LibraryGraph.favourites(context).songs
        return PlayerGraph.core(context).book.map { book -> book.current?.current?.song?.takeIf { it.path.startsWith("${SongFiles.SCHEME}://") } }.distinctUntilChanged().flatMapLatest { card ->
            if (card == null) stored else combine(stored, HuddleGraph.files(context).incoming) { songs, incoming -> if (songs.any { it.path == campOwnSong(card, incoming)?.path }) songs + card else songs }
        }
    }

    /** The heart of [song] turned to [favourite] from outside KJB: a kept song's by its address in the library. */
    suspend fun setFavourite(context: Context, song: SongRef, favourite: Boolean): Boolean {
        val own = if (song.path.startsWith("${SongFiles.SCHEME}://")) {
            val files = HuddleGraph.files(context)
            // The tap may be what starts KJB: its book is read first, and unread it can't say which song's heart to empty.
            if (files.saved() == null && !favourite) return false
            campOwnSong(song, files.incoming.value)
        } else {
            null
        }
        return LibraryGraph.favourites(context).setSongs(if (favourite) listOf(own ?: song) else listOfNotNull(song, own), favourite)
    }
}
