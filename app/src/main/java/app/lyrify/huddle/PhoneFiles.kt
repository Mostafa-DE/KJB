package app.lyrify.huddle

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.Environment
import android.os.StatFs
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerRepository
import app.lyrify.data.SharedWrite
import app.lyrify.data.SharedWrites
import app.lyrify.downloads.DownloadFolders
import app.lyrify.downloads.safeName
import app.lyrify.dupes.AudioFile
import app.lyrify.dupes.ContentHasher
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.lyrics.LocalTrack
import app.lyrify.models.inForeground
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.settings.ReceivedSongs
import app.lyrify.tags.durableCopy
import app.lyrify.tags.fsyncDirectory
import app.lyrify.ui.readLrc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.resume

// On the phone: the background jobs, and the phone's parts of song files.

/**
 * A song file's upload ([SEND]) or download in the background (spec 3.3): unique per file (`song-send-<fileId>`,
 * `song-file-<fileId>`), in a foreground service of type dataSync with its progress on the "Sending and receiving songs"
 * channel, or as an ordinary job when the phone does not allow one now. A run stopped goes on from where it was.
 */
class SongFileWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val fileId = inputData.getString(FILE) ?: return Result.failure()
        val sending = inputData.getBoolean(SEND, false)
        val files = HuddleGraph.files(applicationContext)
        val shown = foreground(sending, 0)
        val step = if (sending) {
            files.upload(fileId, null) { done, parts -> if (shown) foreground(sending, done * PERCENT / parts.coerceAtLeast(1)) }
        } else {
            files.receive(fileId, null) { got, records -> if (shown) foreground(sending, got * PERCENT / records.coerceAtLeast(1)) }
        }
        return when (step) {
            // Failed for good is an end too: a download queued after this job still runs (Grok review).
            FileStep.DONE, FileStep.FAILED -> Result.success()
            FileStep.RETRY -> Result.retry()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(applicationContext, inputData.getBoolean(SEND, false), 0)

    private suspend fun foreground(sending: Boolean, percent: Int): Boolean =
        inForeground({ setForeground(info(applicationContext, sending, percent)) }) { e -> Log.w(LOG_TAG, "song file: not in the foreground (${e.javaClass.simpleName})") }

    companion object {
        private const val FILE = "file"
        private const val SEND = "send"
        private const val CHANNEL = "huddle_transfers"
        private const val RECEIVING_ID = 6
        private const val SENDING_ID = 7
        private const val PERCENT = 100
        private const val RETRY_MINUTES = 1L

        /**
         * [fileId]'s download as a job on [wifiOnly]'s network: one waiting takes the new network, one running goes on as it
         * is (it takes it at its next run); one on Wi-Fi only while a have it's ack runs on any network follows it, once
         * (council, Grok review), as does one to [follow] a job running, which may be ending (Opus).
         */
        fun receive(context: Context, fileId: String, wifiOnly: Boolean, follow: Boolean) {
            val work = WorkManager.getInstance(context)
            val name = "song-file-$fileId"
            val network = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val jobs = work.getWorkInfosForUniqueWork(name).get()
            val policy = when {
                jobs.none { it.state == WorkInfo.State.RUNNING } -> ExistingWorkPolicy.REPLACE
                jobs.any { !it.state.isFinished && it.constraints.requiredNetworkType == network && !(follow && it.state == WorkInfo.State.RUNNING) } -> ExistingWorkPolicy.KEEP
                follow || wifiOnly -> ExistingWorkPolicy.APPEND_OR_REPLACE
                else -> ExistingWorkPolicy.KEEP
            }
            work.enqueueUniqueWork(name, policy, request(fileId, send = false, network))
        }

        /** [fileId]'s upload as a job, on any network: one waiting starts again now, its backoff over; one running goes on. */
        fun send(context: Context, fileId: String) {
            val work = WorkManager.getInstance(context)
            val name = "song-send-$fileId"
            val policy = if (work.getWorkInfosForUniqueWork(name).get().none { it.state == WorkInfo.State.RUNNING }) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            work.enqueueUniqueWork(name, policy, request(fileId, send = true, NetworkType.CONNECTED))
        }

        private fun request(fileId: String, send: Boolean, network: NetworkType) = OneTimeWorkRequestBuilder<SongFileWorker>()
            .setInputData(workDataOf(FILE to fileId, SEND to send))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_MINUTES, TimeUnit.MINUTES)
            .build()

        /** "Sending a song: 42%" or "Receiving a song: 42%", over a progress bar. */
        private fun info(context: Context, sending: Boolean, percent: Int): ForegroundInfo {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.huddle_transfers_channel), NotificationManager.IMPORTANCE_LOW))
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_kjb)
                .setContentTitle(context.getString(if (sending) R.string.huddle_file_sending else R.string.huddle_file_receiving_note))
                .setContentText(context.getString(R.string.huddle_file_percent, percent))
                .setProgress(PERCENT, percent, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            return ForegroundInfo(if (sending) SENDING_ID else RECEIVING_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
    }
}

/**
 * The phone's parts of song files: the audio's hash as Duplicates takes it ([ContentHasher.full]), a received song saved
 * into the kjb folder ([SongFiles.kjbFolder]) through [SharedWrites] and scanned into the library, the disk's room, the jobs
 * ([SongFileWorker]), and Settings > Huddle.
 */
internal class PhoneFiles(
    private val context: Context,
    private val volume: () -> File = Environment::getExternalStorageDirectory,
    private val writes: SharedWrites = Lyrify.writes,
    private val canWrite: () -> Boolean = Environment::isExternalStorageManager,
    private val syncDir: (File) -> Unit = ::fsyncDirectory,
    /** Tells the library of a song saved, or moved back. */
    private val scan: suspend (File) -> Unit = { song ->
        withTimeoutOrNull(SCAN_TIMEOUT_MS) {
            suspendCancellableCoroutine { done -> MediaScannerConnection.scanFile(context, arrayOf(song.path), arrayOf(DownloadFolders.mime(song.extension))) { _, _ -> done.resume(Unit) } }
        }
        LibraryGraph.repository(context).refresh()
    },
    private val log: (String) -> Unit = { Log.w(LOG_TAG, it) },
) : FilePhone {
    private val hasher = ContentHasher()

    /** Held from a save's choice of its name to its last move, so [clearCutShort] never comes between: a job may save as KJB starts. */
    private val saving = Mutex()

    override suspend fun hash(path: String, size: Long): String? = withContext(Dispatchers.IO) {
        hasher.full(AudioFile(id = 0, path = path, displayName = File(path).name, title = "", durationMs = 0, size = size))
    }

    override suspend fun save(part: Path, song: CardSong, ext: String, at: String?, chosen: suspend (String) -> Boolean, moved: suspend (String) -> Boolean): String? = withContext(Dispatchers.IO) {
        if (!canSave()) return@withContext null
        val folder = kjbFolder()
        val name = listOfNotNull(song.artist, song.title.takeIf(String::isNotBlank)).joinToString(" - ").ifEmpty { context.getString(R.string.huddle_file_name) }
        val target = saving.withLock {
            // Never a name whose hidden copy is there, nor its own again: it may be all there is of a saved song ([clearCutShort]).
            // Written down by a run stopped before its song was there (c5): only ever the empty name it took, or none.
            val again = at?.let(::File)?.takeIf { it.parentFile == folder && it.length() == 0L && !hiddenCopy(it).exists() }
            val target = again ?: DownloadFolders.free(folder, safeName("$name.$ext", ext)) { it.exists() || hiddenCopy(it).exists() }
            val hidden = hiddenCopy(target)
            if (!writes.allows(SharedWrite.RECEIVED_SAVE, target.path) || !writes.allows(SharedWrite.RECEIVED_SAVE, hidden.path)) return@withContext null
            // Written down before the name is taken: a run stopped from here on finds it ([at]).
            if (!chosen(target.path)) return@withContext null
            try {
                // On storage before the server and the part let it go.
                durableCopy(part.toFile(), hidden, ::sync)
                // The name is taken by creating it, so nothing is ever replaced.
                if (again == null || !target.exists()) Files.createFile(target.toPath())
                try {
                    Files.move(hidden.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (e: IOException) {
                    // The name taken goes too, so no empty song stays in the kjb folder (fx17).
                    if (writes.allows(SharedWrite.RECEIVED_DELETE, target.path)) target.delete()
                    throw e
                }
                sync(folder)
            } catch (e: IOException) {
                log("song file: not saved (${e.javaClass.simpleName})")
                if (writes.allows(SharedWrite.RECEIVED_DELETE, hidden.path)) hidden.delete()
                return@withContext null
            }
            target
        }
        // Not written down: it goes, so a run that tries again never leaves a second copy (u6).
        if (!moved(target.path)) {
            if (writes.allows(SharedWrite.RECEIVED_DELETE, target.path)) target.delete()
            return@withContext null
        }
        scan(target)
        target.path
    }

    private fun hiddenCopy(song: File) = File(song.parentFile, ".${song.name}$HIDDEN")

    /** Refused on some storage: the song is saved all the same, and [clearCutShort] makes good a move a flat battery undid. */
    private fun sync(folder: File) = try {
        syncDir(folder)
    } catch (e: IOException) {
        log("song file: its folder not synced (${e.javaClass.simpleName})")
    }

    /**
     * The hidden copies left in the kjb folder by saves cut short, as KJB starts. One whose song the book has as [saved]
     * under its name, with nothing there, is that song, its last move undone by a flat battery: moved again, and given
     * back. The others are deleted; none while the book cannot be read ([saved] null).
     */
    suspend fun clearCutShort(saved: List<IncomingFile>?): List<File> {
        if (saved == null) return emptyList()
        return saving.withLock {
            withContext(Dispatchers.IO) {
                kjbFolder().listFiles { _, name -> name.startsWith(".") && name.endsWith(HIDDEN) }.orEmpty().mapNotNull { hidden ->
                    val song = File(hidden.parentFile, hidden.name.removePrefix(".").removeSuffix(HIDDEN))
                    val rows = saved.filter { it.saved == song.path && it.file.size == hidden.length() && song.length() == 0L }
                    if (rows.isEmpty()) {
                        if (writes.allows(SharedWrite.RECEIVED_DELETE, hidden.path)) hidden.delete()
                        return@mapNotNull null
                    }
                    // Hashed as the song it is: its own name ends in no format, which gives another hash.
                    val hash = hasher.full(AudioFile(id = 0, path = hidden.path, displayName = song.name, title = "", durationMs = 0, size = hidden.length()), song.name)
                    // Not that song after all, or not read or moved now: left for the next start.
                    if (rows.none { it.file.hash == hash } || !writes.allows(SharedWrite.RECEIVED_SAVE, song.path)) return@mapNotNull null
                    try {
                        Files.move(hidden.toPath(), song.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                        song.also { sync(hidden.parentFile!!) }
                    } catch (e: IOException) {
                        log("song file: not moved back (${e.javaClass.simpleName})")
                        null
                    }
                }
            }
        }
    }

    /**
     * KJB starts: what saves cut short left cleared or moved back ([clearCutShort]), the saved songs looked for again if any
     * were moved back, [songs] started, then the library told of those moved back ([scan]).
     */
    suspend fun start(songs: SongFiles) {
        val back = clearCutShort(songs.saved())
        // The book's first read looked for them before they were back: their cards would offer the friend's copy.
        if (back.isNotEmpty()) songs.lookAgain()
        songs.start()
        // Last, as the phone's scan may take long: a Camp joined meanwhile would lose its song to the late start.
        back.forEach { scan(it) }
    }

    // A build that changes only its test folder keeps the same folders inside it, as Downloads does.
    private fun kjbFolder(): File = SongFiles.kjbFolder(volume().let { if (writes.testFolderOnly) File(it, SharedWrites.TEST_FOLDER) else it })

    override fun stored(path: String): StoredSong = StoredFile(File(path))

    override fun isFile(path: String): Boolean = File(path).isFile

    override fun arrival(part: String, size: Long, keep: Boolean, waitMs: Long, window: Int, whole: Boolean): SongArrival = Arrival(File(part), size, keep, waitMs, window, whole)

    override fun canSave(): Boolean = canWrite()

    override fun room(size: Long): Boolean = listOf(context.noBackupFilesDir, Environment.getExternalStorageDirectory()).all { folder ->
        try {
            StatFs(folder.path).availableBytes - size > FilePhone.SPARE_BYTES
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    override fun receiveLater(fileId: String, wifiOnly: Boolean, follow: Boolean) = SongFileWorker.receive(context, fileId, wifiOnly, follow)

    override fun sendLater(fileId: String) = SongFileWorker.send(context, fileId)

    override suspend fun wifiOnly(): Boolean = Lyrify.settings(context).settings.first().huddle.wifiOnly

    override suspend fun askFirst(): Boolean = Lyrify.settings(context).settings.first().huddle.askFirst

    override suspend fun receivedSongs(): ReceivedSongs = Lyrify.settings(context).settings.first().huddle.received

    override fun queues(): Flow<QueueBook?> = PlayerGraph.core(context).read

    override fun playlists(): Flow<PlaylistsState?> = LibraryGraph.playlists(context).state.map { it.takeIf(PlaylistsState::readable) }

    override suspend fun updatePlaylists(change: (PlaylistsState) -> PlaylistsState): Boolean = LibraryGraph.playlists(context).update(change)

    override suspend fun scan(path: String) = scan(File(path))

    override suspend fun letGo(path: String) {
        withContext(Dispatchers.IO) { File(path).takeIf { it.isFile && it.length() == 0L && writes.allows(SharedWrite.RECEIVED_DELETE, it.path) }?.delete() }
    }

    // Unreadable (no All files access yet) is null, never empty: a friend's ask then waits for the owner (fx16).
    override suspend fun songs(): List<Song>? = (LibraryGraph.repository(context).state.first { it !is LibraryState.Loading } as? LibraryState.Ready)?.library?.songs

    override suspend fun sameAudio(paths: List<String>, hash: String): String? = withContext(Dispatchers.IO) {
        paths.distinct().firstOrNull { path ->
            val file = AudioFile(id = 0, path = path, displayName = File(path).name, title = "", durationMs = 0, size = File(path).length())
            // Another format (or, for a file that is no known audio, another size) says so in its start: never read whole.
            hasher.partial(file)?.key?.substringBeforeLast(':') == hash.substringBeforeLast(':') && hasher.full(file) == hash
        }
    }

    override suspend fun song(ref: SongRef): Song? = (LibraryGraph.repository(context).state.first { it !is LibraryState.Loading } as? LibraryState.Ready)?.library?.resolver?.find(ref)

    override suspend fun lyricsOf(path: String, durationMs: Long): CardLyrics? = withContext(Dispatchers.IO) {
        readLrc(path)?.let { Messages.lyrics(it, durationMs, LedgerRepository(context).entry(path)?.status) }
    }

    override suspend fun lyrics(path: String, song: CardSong, lyrics: CardLyrics?) {
        val track = LocalTrack(path, song.title.ifBlank { File(path).nameWithoutExtension }, song.artist, song.album, song.durationMs)
        val pipeline = Lyrify.pipeline(context)
        // Where the friend's could not be written (a file of its own there, the user's lyrics), the pipeline does as always.
        lyrics?.let { pipeline.received(track, it.lrc, it.status) }
        pipeline.process(track)
    }

    private companion object {
        const val SCAN_TIMEOUT_MS = 30_000L

        /** The end of a save's hidden copy: no download's or cut's, whose own may lie in the same folder. */
        const val HIDDEN = ".received.part"
    }
}

/**
 * Where received songs are saved on the volume at [root] (item 139): the kjb folder there is, in any case, at the top or in
 * Music, the top one first; else a new Music/kjb.
 */
fun SongFiles.Companion.kjbFolder(root: File): File = listOf(root, File(root, MUSIC)).firstNotNullOfOrNull { folder ->
    folder.listFiles().orEmpty().filter { it.isDirectory && it.name.equals(KJB_FOLDER, ignoreCase = true) }.minByOrNull { it.name }
} ?: File(root, "$MUSIC/$KJB_FOLDER")

private const val MUSIC = "Music"

// Read with java.io: after a short read, Okio 3.18.2's JVM handle writes over the first bytes (JvmFileHandle.protectedRead).
internal class StoredFile(private val file: File) : StoredSong {
    override val size: Long = file.length()
    override val modifiedAt: Long = file.lastModified()

    override fun <T> read(body: (SongBytes) -> T): T = RandomAccessFile(file, "r").use { song -> body { offset, into -> song.seek(offset); song.readFully(into) } }
}

/**
 * A song file arriving (spec 3.3, 3.5), [size] bytes. [keep]: into a sparse [part] beside a map of the records it holds
 * (`<part>.got`), so a download stopped half way goes on from them; else into a small window of [window] records in
 * memory from where the player reads (a full disk, Amendment 2), never written anywhere. [whole]: a file already here.
 *
 * The player reads it meanwhile ([read]): a record not here is asked for first ([next]) and waited for up to [waitMs],
 * then an IOException, and Media3 tries again. Thread-safe.
 */
class Arrival(private val part: File, override val size: Long, override val keep: Boolean, private val waitMs: Long, window: Int = SongArrival.WINDOW_RECORDS, whole: Boolean = false) : SongArrival {
    private val lock = ReentrantLock()
    private val came = lock.newCondition()
    private val map = File(part.path + MAP)

    /** Which records are here and which come next. Under [lock]. */
    private val index = ArrivalRecords(
        size, keep, window, whole,
        kept = try {
            if (keep && !whole && map.isFile && part.isFile) map.readBytes() else null
        } catch (_: IOException) {
            null
        },
    )
    override val records: Int = index.records
    private var file: RandomAccessFile? = null

    /** A part deleted while a reader has it goes once the last lets go. */
    private var deleted = false

    override val moved: StateFlow<Long> = index.moved

    /** The most records a window held at once. */
    val mostHeld: Int get() = index.mostHeld

    /** The file will not come (tampered, gone, or let go): readers and the fetch stop waiting. */
    @Volatile
    override var failed: Boolean = false
        set(value) {
            field = value
            lock.withLock { came.signalAll() }
            index.moved.update { it + 1 }
        }

    override val count: Int get() = lock.withLock { index.count }

    override val complete: Boolean get() = lock.withLock { index.complete }

    override fun has(record: Int): Boolean = lock.withLock { index.has(record) }

    /**
     * Record [record], opened; none once its part is deleted (a Camp's temporary copy let go mid-run, fx14), or once it
     * [failed]: a fetch still under way puts nothing back into a window let go (cs2 item 3).
     */
    override fun put(record: Int, plain: ByteArray) = lock.withLock {
        if (deleted || failed) return@withLock
        if (keep) {
            if (!part.isFile) part.parentFile?.mkdirs()
            open().apply {
                seek(record.toLong() * FileSeal.RECORD_BYTES)
                write(plain)
            }
        }
        index.came(record, plain)
        came.signalAll()
    }

    /**
     * Writes down which records are on disk, after the records themselves: a run stopped goes on from there. None once the
     * part is deleted (a Camp's temporary copy let go mid-run, fx14).
     */
    override fun keepMap() = lock.withLock {
        if (!keep || deleted) return@withLock
        try {
            // The part's own handle, as Okio flushes none opened to read only.
            index.writeMap(FileSystem.SYSTEM, map.toOkioPath()) { file?.channel?.force(false) }
        } catch (_: IOException) {
            // The next run fetches these records again.
        }
    }

    override fun runEnd(first: Int): Int = lock.withLock { index.runEnd(first) }

    override fun readyAt(records: IntRange): Boolean = lock.withLock { index.readyAt(records) }

    override fun next(): Int? = lock.withLock { index.next() }

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        val record = (position / FileSeal.RECORD_BYTES).toInt()
        lock.withLock {
            index.readsAt(record)
            var left = TimeUnit.MILLISECONDS.toNanos(waitMs)
            while (!index.has(record)) {
                if (failed) throw IOException("song file: failed")
                if (left <= 0) throw IOException("song file: record not here in time")
                index.want(record)
                left = came.awaitNanos(left)
            }
            val count = index.span(record, position, length)
            if (keep) {
                open().apply {
                    seek(position)
                    readFully(into, offset, count)
                }
            } else {
                index.copy(record, position, into, offset, count)
            }
            return count
        }
    }

    override fun hold() {
        lock.withLock { index.readers++ }
    }

    /** The last reader gone: its file closed (a window's records stay), and a part deleted meanwhile goes. */
    override fun release() {
        lock.withLock {
            if (--index.readers > 0) return
            closeFile()
            if (deleted) {
                part.delete()
                map.delete()
            }
        }
    }

    /** Lets go of the file (a window's records too); the files on disk stay. */
    override fun close() = lock.withLock {
        closeFile()
        index.letGo()
    }

    /** Deletes its part and map: now, or once the player reading it lets go ([release]). */
    override fun delete() {
        lock.withLock {
            deleted = true
            if (index.readers > 0) return
            close()
            part.delete()
            map.delete()
        }
    }

    private fun closeFile() {
        try {
            file?.close()
        } catch (_: IOException) {
            // Closed or gone.
        }
        file = null
    }

    /** The part, opened once; never made anew once deleted (a reader that came late opens the saved song instead). */
    private fun open(): RandomAccessFile = file ?: if (deleted) {
        throw IOException("song file: saved meanwhile")
    } else {
        // java.io, as [StoredFile].
        RandomAccessFile(part, if (part.isFile && index.complete) "r" else "rw").also { file = it }
    }

    private companion object {
        const val MAP = ".got"
    }
}
