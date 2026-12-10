package app.lyrify.dupes

import app.lyrify.huddle.SongBytes
import app.lyrify.tags.AudioFormat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Buffer
import okio.HashingSink
import okio.blackholeSink

/**
 * The content keys of song files, however a phone opens them (ContentHasher on Android): "audio:<format>:<sha256>" by
 * the audio payload ([audio]), else "bytes:<size>:<sha256>" by the first and last [sliceBytes] ([partial]) or every byte
 * ([full]). Friends match songs by these keys, so every phone makes them alike.
 */
class ContentKeys(private val sliceBytes: Int = SLICE_BYTES) {
    /** The two slices hold every byte of a file of [size]: its partial hash is its full one. */
    fun partialIsWhole(size: Long): Boolean = size <= 2L * sliceBytes

    /** Equal partial hashes of two files of [size] still leave their middles unknown. */
    fun needsFull(size: Long): Boolean = !partialIsWhole(size)

    /** The key of a song whose audio payload is [format] with [sha256]. */
    fun audio(format: AudioFormat, sha256: String): String = "$AUDIO$format:$sha256"

    /** The key of the first and last slices of a file of [size] read through [bytes] (all of it, when that is no more). */
    suspend fun partial(size: Long, bytes: SongBytes): String =
        if (partialIsWhole(size)) full(size, bytes) else key(size, bytes, 0L to sliceBytes.toLong(), size - sliceBytes to sliceBytes.toLong())

    /** The key of every byte of a file of [size] read through [bytes]. */
    suspend fun full(size: Long, bytes: SongBytes): String = key(size, bytes, 0L to size)

    /** [size] and the SHA-256 of the [ranges] (start, length) read through [bytes]. */
    private suspend fun key(size: Long, bytes: SongBytes, vararg ranges: Pair<Long, Long>): String {
        val digest = HashingSink.sha256(blackholeSink())
        val buffer = ByteArray(BUFFER_BYTES)
        for ((start, length) in ranges) {
            var at = start
            while (at < start + length) {
                currentCoroutineContext().ensureActive()
                val left = start + length - at
                val chunk = if (left >= BUFFER_BYTES) buffer else ByteArray(left.toInt())
                bytes.read(at, chunk)
                digest.write(Buffer().write(chunk), chunk.size.toLong())
                at += chunk.size
            }
        }
        return "$BYTES$size:${digest.hash.hex()}"
    }

    companion object {
        const val SLICE_BYTES: Int = 1024 * 1024
        private const val BUFFER_BYTES: Int = 64 * 1024
        private const val AUDIO = "audio:"
        private const val BYTES = "bytes:"
    }
}
