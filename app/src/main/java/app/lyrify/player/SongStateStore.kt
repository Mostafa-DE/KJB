package app.lyrify.player

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import app.lyrify.data.StartedOver
import app.lyrify.data.writeWithRetries
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/** [SongStateStorage] on its DataStore, written on change. A file that cannot be read throws: [PlayerExtras] then writes nothing over it till it is. */
class SongStateFiles internal constructor(
    private val store: DataStore<SongState>,
    private val io: CoroutineDispatcher,
    private val log: (String) -> Unit,
) : SongStateStorage {
    override suspend fun load(): SongState = withContext(io) { store.data.first() }

    override suspend fun save(state: SongState): Boolean =
        writeWithRetries(onFailure = { log("song state not written: ${it.javaClass.simpleName}") }) { store.updateData { state } }
}

internal class SongStateSerializer(private val backupDir: File, private val clock: () -> Long, private val log: (String) -> Unit) : Serializer<SongState> {
    override val defaultValue: SongState = SongState()

    override suspend fun readFrom(input: InputStream): SongState {
        val bytes = input.readBytes()
        return SongStateJson.decode(bytes.decodeToString()) { log("song state: $it entries this version cannot read left out") }
            ?: throw CorruptionException("Unreadable song state, kept as ${keep(bytes)}")
    }

    override suspend fun writeTo(t: SongState, output: OutputStream) {
        output.write(SongStateJson.encode(t).encodeToByteArray())
    }

    /** The newest unreadable file only, kept in [backupDir] before the store starts over. */
    private fun keep(bytes: ByteArray): String {
        StartedOver(backupDir, NOTE).mark()
        val copies = backupDir.listFiles().orEmpty().filter { it.name.startsWith(BACKUP_PREFIX) && it.name.endsWith(BACKUP_SUFFIX) }
        copies.firstOrNull { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }?.let { return it.name }
        val copy = File(backupDir, "$BACKUP_PREFIX${clock()}$BACKUP_SUFFIX")
        Files.write(copy.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
        log("song state unreadable: kept as ${copy.name} (${bytes.size} bytes), starting over")
        copies.forEach { old ->
            try {
                Files.deleteIfExists(old.toPath())
            } catch (e: IOException) {
                log("song state: old copy ${old.name} not removed: ${e.javaClass.simpleName}")
            }
        }
        return copy.name
    }

    companion object {
        /** Its [StartedOver] note's name. */
        const val NOTE: String = "song-state"
        private const val BACKUP_PREFIX: String = "song-state-corrupt-"
        private const val BACKUP_SUFFIX: String = ".json"
    }
}

/** The song state's DataStore at [file]: one per file and process. */
internal fun songStateStore(file: File, backupDir: File, scope: CoroutineScope, clock: () -> Long, log: (String) -> Unit): DataStore<SongState> =
    DataStoreFactory.create(
        serializer = SongStateSerializer(backupDir, clock, log),
        corruptionHandler = ReplaceFileCorruptionHandler { SongState() },
        scope = scope,
        produceFile = { file },
    )
