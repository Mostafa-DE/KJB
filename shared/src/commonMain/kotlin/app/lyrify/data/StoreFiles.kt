package app.lyrify.data

import androidx.datastore.core.IOException as DataStoreIOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path

/**
 * [fileSystem] for a DataStore over Okio, whose storage only flushes a file before it moves it over the one before: here
 * [sync] puts a file written whole on storage as it is closed, so a power cut leaves the old file or the new one, never an
 * empty one. Not at the move: DataStore's memory has the change by then, and would show one whose sync failed.
 */
internal class SyncedMoves(fileSystem: FileSystem, private val sync: (Path) -> Unit) : ForwardingFileSystem(fileSystem) {
    override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle =
        Synced(file, super.openReadWrite(file, mustCreate, mustExist))

    /** The file at [path], open as [handle]. DataStore's flush comes before its last bytes do, so only the close syncs. */
    private inner class Synced(private val path: Path, private val handle: FileHandle) : FileHandle(handle.readWrite) {
        /** A write to it failed: DataStore deletes it, so it needs no sync. */
        private var short = false

        override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int =
            handle.read(fileOffset, array, arrayOffset, byteCount)

        override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) =
            whole { handle.write(fileOffset, array, arrayOffset, byteCount) }

        override fun protectedFlush() = whole { handle.flush() }

        override fun protectedResize(size: Long) = whole { handle.resize(size) }

        override fun protectedSize(): Long = handle.size()

        /** A close that throws is not followed by a sync either. */
        override fun protectedClose() {
            handle.close()
            if (!short) sync(path)
        }

        private inline fun whole(change: () -> Unit) = try {
            change()
        } catch (e: IOException) {
            short = true
            throw e
        }
    }
}

/**
 * This as okio's IOException, or null when it is no IOException. On the iPhone DataStore has an IOException class of its
 * own, thrown when it cannot start a damaged file over (CorruptionException); on Android both are java.io's.
 */
internal fun Throwable.asIOException(): IOException? = this as? IOException ?: (this as? DataStoreIOException)?.let { IOException(it.message, it) }

/**
 * A store's data read again after a failed read, for as long as it is collected ([reading]): an iPhone woken before its
 * first unlock cannot read files yet, and a damaged file cannot be started over while there is no room. One per store.
 */
internal class ReadAgain {
    /** Counts what [worked]: the file can be read then, so no collector waits longer. */
    private val works = MutableStateFlow(0)

    /** The store was read or written. */
    fun worked() = works.update { it + 1 }

    /**
     * [data], with what [failed] gives in its place until it can be read, asked once for reads that fail in a row. A read
     * that fails after one that worked is asked again, with the waits from the start, but changes nothing for who
     * collects: what they have stays.
     */
    fun <T> reading(data: Flow<T>, failed: (IOException) -> T): Flow<T> = flow {
        var seen = works.value
        var given = false
        var failures = 0
        emitAll(
            data.onEach {
                given = true
                failures = 0
                worked()
            }.retryWhen { e, _ ->
                val failure = e.asIOException() ?: return@retryWhen false
                if (failures == 0) failed(failure).let { if (!given) emit(it) }
                val wait = (FIRST_WAIT_MS shl failures++.coerceAtMost(5)).coerceAtMost(MAX_WAIT_MS)
                withTimeoutOrNull(wait) { works.first { it != seen } }
                seen = works.value
                true
            },
        )
    }

    /** What [load] gives, once it can. */
    suspend fun <T : Any> read(load: suspend () -> T): T = reading<T?>(flow { emit(load()) }) { null }.filterNotNull().first()

    private companion object {
        const val FIRST_WAIT_MS: Long = 1_000
        const val MAX_WAIT_MS: Long = 30_000
    }
}
