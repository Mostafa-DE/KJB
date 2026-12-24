package app.lyrify.library

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import app.lyrify.data.StartedOver
import kotlinx.coroutines.CoroutineScope
import okio.FileSystem
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/**
 * Reads and writes [PlaylistsState]. A file that is not playlists at all is first copied to [backupDir] as
 * `playlists-corrupt-<epochMillis>.json` (the [MAX_BACKUPS] newest copies are kept) with a [StartedOver] note, and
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
            ?: throw CorruptionException("Unreadable playlists, kept as ${keep(bytes)}")
        if (state.unknownPlaylists.isNotEmpty() || state.unknownCollections.isNotEmpty()) {
            log("playlists: ${state.unknownPlaylists.size + state.unknownCollections.size} entries from a newer version kept as they are")
        }
        return state
    }

    override suspend fun writeTo(t: PlaylistsState, output: OutputStream) {
        output.write(PlaylistsJson.encode(t).encodeToByteArray())
    }

    /** The name of a copy of [bytes] in [backupDir]: one already there, or a new one. Throws an IOException when it cannot make one. */
    private fun keep(bytes: ByteArray): String {
        StartedOver(backupDir, NOTE).mark()
        backups().firstOrNull { (_, copy) -> copy.length() == bytes.size.toLong() && copy.readBytes().contentEquals(bytes) }?.let { return it.second.name }
        val copy = File(backupDir, "$BACKUP_PREFIX${clock()}$BACKUP_SUFFIX")
        // On storage before the store starts over.
        Files.write(copy.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
        log("playlists unreadable: kept as ${copy.name} (${bytes.size} bytes), starting over")
        // The new copy always stays, even when the clock stepped back and it is not the newest by its name.
        backups().filter { it.second != copy }.sortedByDescending { it.first }.drop(MAX_BACKUPS - 1).forEach { (_, old) ->
            try {
                Files.deleteIfExists(old.toPath())
            } catch (e: IOException) {
                log("playlists: old copy ${old.name} not removed: ${e.javaClass.simpleName}")
            }
        }
        return copy.name
    }

    /** The copies in [backupDir], with the time in their names. */
    private fun backups(): List<Pair<Long, File>> = backupDir.listFiles().orEmpty().mapNotNull { file ->
        val time = file.name.takeIf { it.startsWith(BACKUP_PREFIX) && it.endsWith(BACKUP_SUFFIX) }
            ?.removePrefix(BACKUP_PREFIX)?.removeSuffix(BACKUP_SUFFIX)?.toLongOrNull()
        time?.let { it to file }
    }

    companion object {
        const val MAX_BACKUPS: Int = 3

        /** Its [StartedOver] note's name. */
        const val NOTE: String = "playlists"
        private const val BACKUP_PREFIX: String = "playlists-corrupt-"
        private const val BACKUP_SUFFIX: String = ".json"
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
