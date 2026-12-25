package app.lyrify.huddle

import android.content.Context
import android.util.Log
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import app.lyrify.LOG_TAG
import app.lyrify.backup.JsonFields.text
import app.lyrify.data.StartedOver
import app.lyrify.data.writeWithRetries
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Reads and writes [HuddleState]. A file that is not Huddle's state at all is first copied to [backupDir] as
 * `huddle-corrupt-<epochMillis>.json` (the newest copy only, in app-private files like the file itself), then reported,
 * so Huddle starts over without losing it; one from a newer KJB is left as it is. The log gets the copy's name and size only.
 */
internal class HuddleSerializer(private val backupDir: File, private val clock: () -> Long, private val log: (String) -> Unit) : Serializer<HuddleState> {
    override val defaultValue: HuddleState = HuddleState()

    override suspend fun readFrom(input: InputStream): HuddleState {
        val bytes = input.readBytes()
        val text = bytes.decodeToString()
        // Not corrupt: left as it is for the newer KJB, never started over (an IOException, not a CorruptionException).
        if (HuddleJson.fromNewer(text)) throw IOException("huddle from a newer schema")
        return try {
            HuddleJson.decode(text)
        } catch (e: SerializationException) {
            throw CorruptionException("Unreadable huddle, kept as ${keep(bytes)}", e)
        }
    }

    override suspend fun writeTo(t: HuddleState, output: OutputStream) {
        output.write(HuddleJson.encode(t).encodeToByteArray())
    }

    private fun keep(bytes: ByteArray): String {
        StartedOver(backupDir, NOTE).mark()
        val copies = backupDir.listFiles().orEmpty().filter { it.name.startsWith(BACKUP_PREFIX) && it.name.endsWith(BACKUP_SUFFIX) }
        copies.firstOrNull { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }?.let { return it.name }
        val copy = File(backupDir, "$BACKUP_PREFIX${clock()}$BACKUP_SUFFIX")
        // On storage before Huddle starts over.
        Files.write(copy.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
        log("huddle unreadable: kept as ${copy.name} (${bytes.size} bytes), starting over")
        copies.forEach { old ->
            try {
                Files.deleteIfExists(old.toPath())
            } catch (e: IOException) {
                log("huddle: old copy ${old.name} not removed: ${e.javaClass.simpleName}")
            }
        }
        return copy.name
    }

    companion object {
        /** Its [StartedOver] note's name. */
        const val NOTE: String = "huddle"
        private const val BACKUP_PREFIX: String = "huddle-corrupt-"
        private const val BACKUP_SUFFIX: String = ".json"
    }
}

/** Huddle's DataStore at [file]: one per file and process. It starts over only once [HuddleSerializer] kept a copy in [backupDir]. */
internal fun huddleStore(file: File, backupDir: File, scope: CoroutineScope, clock: () -> Long, log: (String) -> Unit): DataStore<HuddleState> =
    DataStoreFactory.create(
        serializer = HuddleSerializer(backupDir, clock, log),
        corruptionHandler = ReplaceFileCorruptionHandler { HuddleState() },
        scope = scope,
        produceFile = { file },
    )

/** [HuddleStorage] on a DataStore; a failed write is retried a few times, then reported. */
class HuddleFiles internal constructor(private val store: DataStore<HuddleState>, private val log: (String) -> Unit) : HuddleStorage {
    /** False while `huddle.json` cannot be read (an empty Huddle stands in), so a backup leaves Huddle out, as [SettingsRepository.readable]. */
    @Volatile
    var readable: Boolean = false
        private set

    override val state: Flow<HuddleState> = store.data.onEach { readable = true }.catch { e ->
        if (e !is IOException) throw e
        readable = false
        log("huddle unreadable: ${e.javaClass.simpleName}")
        emit(HuddleState(standIn = true))
    }

    override suspend fun change(change: (HuddleState) -> HuddleState): Boolean =
        writeWithRetries(onFailure = { log("huddle not written: ${it.javaClass.simpleName}") }) { store.updateData(change) }

    companion object {
        private var shared: HuddleFiles? = null

        /**
         * The app's: app-private `files/datastore/huddle.json`, a copy of an unreadable one in `files`; never in Android's
         * backups (allowBackup is off), only in KJB's own ([HuddleBackup]), sealed when a passphrase is set. One per process.
         */
        @Synchronized
        fun of(context: Context): HuddleFiles = shared ?: run {
            val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
            val file = context.applicationContext.dataStoreFile("huddle.json")
            HuddleFiles(huddleStore(file, context.applicationContext.filesDir, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis, log), log)
        }.also { shared = it }
    }
}

/**
 * [HuddlePhotos] as files: a small JPEG each in [dir], app-private (never in huddle.json, which is written often, nor
 * Android's backups; KJB's own backup carries them, [HuddleBackup]).
 */
class HuddlePhotoFiles(private val dir: File, private val io: CoroutineDispatcher = Dispatchers.IO, private val log: (String) -> Unit = {}) : HuddlePhotos {
    private val held = MutableStateFlow<Map<String, NowCover>>(emptyMap())

    override val shown: StateFlow<Map<String, NowCover>> = held.asStateFlow()

    /** One read or write at a time; [read] once [dir] was read. */
    private val lock = Mutex()
    private var read = false

    /** Every photo, read from [dir] at the first call: each `<id>.jpg` within [Messages.PHOTO_MAX_BYTES]. */
    override suspend fun load(): Map<String, NowCover> = lock.withLock { loaded() }

    /**
     * [id]'s photo kept (written aside, then moved over the one before), or let go for none; false when it could not be
     * written, or [id] is not a key KJB makes, and the one before stays.
     */
    override suspend fun put(id: String, photo: NowCover?): Boolean = lock.withLock {
        loaded()
        if (!KEY.matches(id)) return@withLock false
        val file = File(dir, id + SUFFIX)
        val aside = File(dir, id + SUFFIX + PART)
        val written = withContext(io) {
            try {
                if (photo == null) {
                    Files.deleteIfExists(file.toPath())
                } else {
                    dir.mkdirs()
                    FileOutputStream(aside).use { out ->
                        out.write(photo.jpeg)
                        out.fd.sync()
                    }
                    Files.move(aside.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                }
                true
            } catch (e: IOException) {
                aside.delete()
                log("huddle: a photo not written (${e.javaClass.simpleName})")
                false
            }
        }
        if (written) held.update { if (photo == null) it - id else it + (id to photo) }
        written
    }

    override suspend fun keep(ids: Set<String>) {
        load().keys.filter { it != HuddlePhotos.OWN && it !in ids }.forEach { put(it, null) }
    }

    /** What [dir] holds, read at the first call; under [lock]. */
    private suspend fun loaded(): Map<String, NowCover> {
        if (!read) {
            held.value = withContext(io) {
                dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(SUFFIX) && it.length() in 1..Messages.PHOTO_MAX_BYTES }.mapNotNull { file ->
                    try {
                        file.name.removeSuffix(SUFFIX) to NowCover(file.readBytes())
                    } catch (e: IOException) {
                        log("huddle: a photo not read (${e.javaClass.simpleName})")
                        null
                    }
                }.toMap()
            }
            read = true
        }
        return held.value
    }

    companion object {
        /** A key KJB makes: [HuddlePhotos.OWN] or a friend's id, base64url, so always a plain file name. */
        private val KEY = Regex("[A-Za-z0-9_-]{1,64}")
        private const val SUFFIX = ".jpg"
        private const val PART = ".part"
    }
}
