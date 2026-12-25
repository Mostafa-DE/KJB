package app.lyrify.library

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import app.lyrify.data.StartedOver
import app.lyrify.data.keepAside
import kotlinx.coroutines.CoroutineScope
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Reads and writes [PlaylistsState]. A file that is not playlists at all is first copied to [backupDir] as
 * `playlists-corrupt-<epochMillis>.json` (the [MAX_BACKUPS] newest copies are kept, [keepAside]) with a [StartedOver] note, and
 * only then reported as corrupt, so the store starts over without losing the user's playlists. When they cannot be made, the read fails with a
 * plain IOException instead and the file stays as it is. DataStore reads a corrupt file twice before it starts over: the
 * second read finds the copy of the first. The log gets counts, sizes and names of copies only.
 */
internal class PlaylistsSerializer(
    private val backupDir: File,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) : Serializer<PlaylistsState> {
    override val defaultValue: PlaylistsState = PlaylistsState()

    override suspend fun readFrom(input: InputStream): PlaylistsState {
        val bytes = input.readBytes()
        val state = PlaylistsJson.decode(bytes.decodeToString()) { log("playlists: $it song entries without a path left out") }
            ?: throw CorruptionException("Unreadable playlists, kept as ${keepAside(fileSystem, backupDir.toOkioPath(), NOTE, bytes, clock, log, MAX_BACKUPS)}")
        if (state.unknownPlaylists.isNotEmpty() || state.unknownCollections.isNotEmpty()) {
            log("playlists: ${state.unknownPlaylists.size + state.unknownCollections.size} entries from a newer version kept as they are")
        }
        return state
    }

    override suspend fun writeTo(t: PlaylistsState, output: OutputStream) {
        output.write(PlaylistsJson.encode(t).encodeToByteArray())
    }

    companion object {
        const val MAX_BACKUPS: Int = 3

        /** Its [StartedOver] note's name. */
        const val NOTE: String = "playlists"
    }
}

/** The playlists' DataStore at [file]: one per file and process. It starts over only once [PlaylistsSerializer] kept a copy in [backupDir]. */
internal fun playlistsStore(file: File, backupDir: File, scope: CoroutineScope, clock: () -> Long, log: (String) -> Unit): DataStore<PlaylistsState> =
    DataStoreFactory.create(
        serializer = PlaylistsSerializer(backupDir, clock, log),
        corruptionHandler = ReplaceFileCorruptionHandler { PlaylistsState() },
        scope = scope,
        produceFile = { file },
    )
