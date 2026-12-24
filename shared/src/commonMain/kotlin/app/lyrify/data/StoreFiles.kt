package app.lyrify.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path

/**
 * [fileSystem] for a DataStore over Okio, whose storage only flushes a file before it moves it over the one before: here
 * [sync] puts it on storage first, so a power cut leaves the old file or the new one, never an empty one.
 */
internal class SyncedMoves(fileSystem: FileSystem, private val sync: (Path) -> Unit) : ForwardingFileSystem(fileSystem) {
    override fun atomicMove(source: Path, target: Path) {
        sync(source)
        super.atomicMove(source, target)
    }
}

/**
 * A store's data read again after a failed read, for as long as it is collected ([reading]): an iPhone woken before its
 * first unlock cannot read files yet. One per store.
 */
internal class ReadAgain {
    /** Counts what [worked]: the file can be read then, so no collector waits longer. */
    private val works = MutableStateFlow(0)

    /** The store was read or written. */
    fun worked() = works.update { it + 1 }

    /**
     * [data], with what [failed] gives in its place until it can be read, asked once per collection. A read that fails
     * after one that worked changes nothing for who collects: what they have stays.
     */
    fun <T> reading(data: Flow<T>, failed: (IOException) -> T): Flow<T> = flow {
        var seen = works.value
        var given = false
        emitAll(
            data.onEach {
                given = true
                worked()
            }.retryWhen { e, failures ->
                if (e !is IOException) return@retryWhen false
                if (failures == 0L) failed(e).let { if (!given) emit(it) }
                val wait = (FIRST_WAIT_MS shl failures.coerceAtMost(5).toInt()).coerceAtMost(MAX_WAIT_MS)
                withTimeoutOrNull(wait) { works.first { it != seen } }
                seen = works.value
                true
            },
        )
    }

    private companion object {
        const val FIRST_WAIT_MS: Long = 1_000
        const val MAX_WAIT_MS: Long = 30_000
    }
}
