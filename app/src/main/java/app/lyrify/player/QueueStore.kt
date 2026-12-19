package app.lyrify.player

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import app.lyrify.data.StartedOver
import kotlinx.coroutines.CoroutineScope
import okio.buffer
import okio.sink
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Reads and writes [QueueBook]. A file that is not queues at all is first copied to [backupDir] as
 * `queues-corrupt-<epochMillis>.json` (the newest copy only), then reported, so the store starts over without losing it.
 * When the copy cannot be made, the read fails with a plain IOException instead and the file stays as it is. The log
 * gets counts and the copy's name and size only. Writes encode only the song lists changed since the last ([encoder]).
 */
internal class QueuesSerializer(private val backupDir: File, private val clock: () -> Long, private val log: (String) -> Unit) : Serializer<QueueBook> {
    override val defaultValue: QueueBook = QueueBook()

    private val encoder = QueuesJson.Encoder()

    override suspend fun readFrom(input: InputStream): QueueBook {
        val bytes = input.readBytes()
        return QueuesJson.decode(bytes.decodeToString()) { log("queues: $it queues or songs this version cannot read left out") }
            ?: throw CorruptionException("Unreadable queues, kept as ${keep(bytes)}")
    }

    override suspend fun writeTo(t: QueueBook, output: OutputStream) {
        // The encoder writes in small and large pieces; okio's buffer hands them to the file in 8 KiB segments.
        val buffered = output.sink().buffer()
        encoder.write(t, buffered)
        buffered.flush()
    }

    private fun keep(bytes: ByteArray): String {
        StartedOver(backupDir, NOTE).mark()
        val copies = backupDir.listFiles().orEmpty().filter { it.name.startsWith(BACKUP_PREFIX) && it.name.endsWith(BACKUP_SUFFIX) }
        copies.firstOrNull { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }?.let { return it.name }
        val copy = File(backupDir, "$BACKUP_PREFIX${clock()}$BACKUP_SUFFIX")
        // On storage before the store starts over.
        Files.write(copy.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
        log("queues unreadable: kept as ${copy.name} (${bytes.size} bytes), starting over")
        copies.forEach { old ->
            try {
                Files.deleteIfExists(old.toPath())
            } catch (e: IOException) {
                log("queues: old copy ${old.name} not removed: ${e.javaClass.simpleName}")
            }
        }
        return copy.name
    }

    companion object {
        /** Its [StartedOver] note's name. */
        const val NOTE: String = "queues"
        private const val BACKUP_PREFIX: String = "queues-corrupt-"
        private const val BACKUP_SUFFIX: String = ".json"
    }
}

/** The queues' DataStore at [file]: one per file and process. It starts over only once [QueuesSerializer] kept a copy in [backupDir]. */
internal fun queuesStore(file: File, backupDir: File, scope: CoroutineScope, clock: () -> Long, log: (String) -> Unit): DataStore<QueueBook> =
    DataStoreFactory.create(
        serializer = QueuesSerializer(backupDir, clock, log),
        corruptionHandler = ReplaceFileCorruptionHandler { QueueBook() },
        scope = scope,
        produceFile = { file },
    )

/**
 * `playback.json`: one small app-private file, written whole or not at all (aside, then moved over). One that cannot be
 * read is no place: the queues open at their stored places. Blocking.
 */
class PlaceFile(private val file: File, private val log: (String) -> Unit = {}) {
    fun load(): PlaybackPlace? {
        if (!file.isFile) return null
        val text = try {
            file.readText()
        } catch (e: IOException) {
            log("playback place not readable (${e.javaClass.simpleName})")
            return null
        }
        return PlaybackJson.decode(text) ?: null.also { log("playback place unreadable (${text.length} chars)") }
    }

    /** False when it could not be written; the file before stays then. */
    fun save(place: PlaybackPlace): Boolean {
        val aside = File(file.path + TMP)
        return try {
            file.parentFile?.mkdirs()
            // On storage before the move: a power cut after it must not leave an empty file, which loses Repeat.
            FileOutputStream(aside).use { out ->
                out.write(PlaybackJson.encode(place).encodeToByteArray())
                out.fd.sync()
            }
            Files.move(aside.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (e: IOException) {
            aside.delete()
            log("playback place not written (${e.javaClass.simpleName})")
            false
        }
    }

    private companion object {
        const val TMP: String = ".tmp"
    }
}
