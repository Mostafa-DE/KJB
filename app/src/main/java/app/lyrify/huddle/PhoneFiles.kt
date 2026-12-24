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
import app.lyrify.dupes.AudioFile
import app.lyrify.dupes.ContentHasher
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.lyrics.LocalTrack
import app.lyrify.models.inForeground
import app.lyrify.ui.readLrc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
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
            files.upload(fileId) { done, parts -> if (shown) foreground(sending, done * PERCENT / parts.coerceAtLeast(1)) }
        } else {
            files.receive(fileId) { got, records -> if (shown) foreground(sending, got * PERCENT / records.coerceAtLeast(1)) }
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
internal class PhoneFiles(private val context: Context) : FilePhone {
    private val hasher = ContentHasher()

    override suspend fun hash(path: String, size: Long): String? = withContext(Dispatchers.IO) {
        hasher.full(AudioFile(id = 0, path = path, displayName = File(path).name, title = "", durationMs = 0, size = size))
    }

    override suspend fun save(part: Path, song: CardSong, ext: String, at: String?, chosen: suspend (String) -> Boolean, moved: suspend (String) -> Boolean): String? = withContext(Dispatchers.IO) {
        if (!canSave()) return@withContext null
        // A build that changes only its test folder keeps the same folders inside it, as Downloads does.
        val root = Environment.getExternalStorageDirectory().path.let { if (Lyrify.writes.testFolderOnly) "$it/${SharedWrites.TEST_FOLDER}" else it }
        val folder = SongFiles.kjbFolder(File(root))
        val name = listOfNotNull(song.artist, song.title.takeIf(String::isNotBlank)).joinToString(" - ").ifEmpty { context.getString(R.string.huddle_file_name) }
        // Written down by a run stopped before its song was there (c5): only ever the empty name it took, or none.
        val again = at?.let(::File)?.takeIf { it.parentFile == folder && it.length() == 0L }
        val target = again ?: DownloadFolders.free(folder, DownloadFolders.safeName("$name.$ext", ext))
        val hidden = File(folder, ".${target.name}.part")
        if (!Lyrify.writes.allows(SharedWrite.RECEIVED_SAVE, target.path) || !Lyrify.writes.allows(SharedWrite.RECEIVED_SAVE, hidden.path)) return@withContext null
        // Written down before the name is taken: a run stopped from here on finds it ([at]).
        if (!chosen(target.path)) return@withContext null
        try {
            folder.mkdirs()
            Files.copy(part.toNioPath(), hidden.toPath(), StandardCopyOption.REPLACE_EXISTING)
            // The name is taken by creating it, so nothing is ever replaced.
            if (again == null || !target.exists()) Files.createFile(target.toPath())
            try {
                Files.move(hidden.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: IOException) {
                // The name taken goes too, so no empty song stays in the kjb folder (fx17).
                if (Lyrify.writes.allows(SharedWrite.RECEIVED_DELETE, target.path)) target.delete()
                throw e
            }
        } catch (e: IOException) {
            Log.w(LOG_TAG, "song file: not saved (${e.javaClass.simpleName})")
            if (Lyrify.writes.allows(SharedWrite.RECEIVED_DELETE, hidden.path)) hidden.delete()
            return@withContext null
        }
        // Not written down: it goes, so a run that tries again never leaves a second copy (u6).
        if (!moved(target.path)) {
            if (Lyrify.writes.allows(SharedWrite.RECEIVED_DELETE, target.path)) target.delete()
            return@withContext null
        }
        withTimeoutOrNull(SCAN_TIMEOUT_MS) {
            suspendCancellableCoroutine { done -> MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf(DownloadFolders.mime(ext))) { _, _ -> done.resume(Unit) } }
        }
        LibraryGraph.repository(context).refresh()
        target.path
    }

    override fun stored(path: String): StoredSong = StoredFile(File(path))

    override fun isFile(path: String): Boolean = File(path).isFile

    override fun arrival(part: String, size: Long, keep: Boolean, waitMs: Long, window: Int, whole: Boolean): SongArrival = Arrival(File(part), size, keep, waitMs, window, whole)

    override fun canSave(): Boolean = Environment.isExternalStorageManager()

    override fun room(size: Long): Boolean = listOf(context.noBackupFilesDir, Environment.getExternalStorageDirectory()).all { folder ->
        try {
            StatFs(folder.path).availableBytes - size > SPARE_BYTES
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    override fun receiveLater(fileId: String, wifiOnly: Boolean, follow: Boolean) = SongFileWorker.receive(context, fileId, wifiOnly, follow)

    override fun sendLater(fileId: String) = SongFileWorker.send(context, fileId)

    override suspend fun wifiOnly(): Boolean = Lyrify.settings(context).settings.first().huddle.wifiOnly

    override suspend fun askFirst(): Boolean = Lyrify.settings(context).settings.first().huddle.askFirst

    override suspend fun autoDownload(): Boolean = Lyrify.settings(context).settings.first().huddle.autoDownload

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
        /** The room a received song leaves free, as an opened file's copy does. */
        const val SPARE_BYTES: Long = 200L * 1024 * 1024
        const val SCAN_TIMEOUT_MS = 30_000L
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
class Arrival(private val part: File, override val size: Long, override val keep: Boolean, private val waitMs: Long, private val window: Int = SongArrival.WINDOW_RECORDS, whole: Boolean = false) : SongArrival {
    override val records: Int = FileSeal.records(size)
    private val lock = ReentrantLock()
    private val came = lock.newCondition()
    private val map = File(part.path + MAP)

    /** On disk ([keep]), or fetched once (a window): the records this file has had. */
    private val here = BooleanArray(records) { whole }

    /** A window's records in memory. */
    private val held = HashMap<Int, ByteArray>()

    /** Records the player waits for, the first first. */
    private val wanted = ArrayDeque<Int>()

    /** The record the player reads. */
    private var cursor = 0
    private var file: RandomAccessFile? = null

    /** Readers open now ([hold]); a part [deleted] meanwhile goes once the last lets go. */
    private var readers = 0
    private var deleted = false

    /** The player moved or waits: the fetch looks again ([next]). */
    override val moved = MutableStateFlow(0L)

    /** The most records a window held at once. */
    @Volatile
    var mostHeld: Int = 0
        private set

    /** The file will not come (tampered, gone, or let go): readers and the fetch stop waiting. */
    @Volatile
    override var failed: Boolean = false
        set(value) {
            field = value
            lock.withLock { came.signalAll() }
            moved.update { it + 1 }
        }

    init {
        if (keep && !whole) {
            val kept = try {
                if (map.isFile && part.isFile) map.readBytes() else null
            } catch (_: IOException) {
                null
            }
            if (kept != null && kept.size == records) kept.forEachIndexed { at, byte -> here[at] = byte.toInt() == 1 }
        }
    }

    /** Records here: on disk, or fetched once. */
    override val count: Int get() = lock.withLock { here.count { it } }

    override val complete: Boolean get() = lock.withLock { here.all { it } }

    override fun has(record: Int): Boolean = lock.withLock { if (keep) here[record] else record in held }

    /** Whether a window has room for [record]: from where the player reads, [window] on. A file kept has room for all. */
    fun fits(record: Int): Boolean = keep || lock.withLock { record in cursor until cursor + window }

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
        } else {
            held[record] = plain
            // Behind the player, or past the window: gone again.
            held.keys.removeAll { it < cursor || it >= cursor + window }
            mostHeld = maxOf(mostHeld, held.size)
        }
        here[record] = true
        wanted.remove(record)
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
            keepRecords(FileSystem.SYSTEM, map.toOkioPath(), here) { file?.channel?.force(false) }
        } catch (_: IOException) {
            // The next run fetches these records again.
        }
    }

    /**
     * The last record of one fetch from [first] (one GET): [first] alone when the player waits for it, else on over the
     * records not here (with room in a window) to the end of its part; while a player reads it, [READ_RUN] records at most,
     * so a record it comes to wait for never waits behind a whole part's GET (camp-sync-audit.md 1).
     */
    override fun runEnd(first: Int): Int = lock.withLock {
        if (first in wanted) return first
        val partEnd = minOf(records, (first / FileSeal.PART_RECORDS + 1) * FileSeal.PART_RECORDS) - 1
        val end = if (readers > 0) minOf(partEnd, first + READ_RUN - 1) else partEnd
        var last = first
        while (last < end && !has(last + 1) && fits(last + 1)) last++
        last
    }

    /**
     * Whether [records] are here, and the first: a Camp song not playing yet plays from them without waiting (C). Till then
     * the fetch takes the first record (its header) and then those, as long as no player reads it (one that does leads).
     */
    override fun readyAt(records: IntRange): Boolean = lock.withLock {
        if (readers == 0 && cursor != records.first) {
            cursor = records.first
            moved.update { it + 1 }
        }
        if (!has(0) && 0 !in wanted) {
            wanted.addFirst(0)
            moved.update { it + 1 }
        }
        has(0) && records.all(::has)
    }

    /** The record to fetch next: one the player waits for, then from where it reads on (and, for a file kept, the rest). */
    override fun next(): Int? = lock.withLock {
        wanted.firstOrNull { !has(it) }?.let { return it }
        if (keep) {
            (cursor until records).firstOrNull { !here[it] } ?: (0 until cursor).firstOrNull { !here[it] }
        } else {
            (cursor until minOf(records, cursor + window)).firstOrNull { it !in held }
        }
    }

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        val record = (position / FileSeal.RECORD_BYTES).toInt()
        lock.withLock {
            if (cursor != record) {
                cursor = record
                moved.update { it + 1 }
            }
            var left = TimeUnit.MILLISECONDS.toNanos(waitMs)
            while (!has(record)) {
                if (failed) throw IOException("song file: failed")
                if (left <= 0) throw IOException("song file: record not here in time")
                if (record !in wanted) {
                    wanted.addFirst(record)
                    moved.update { it + 1 }
                }
                left = came.awaitNanos(left)
            }
            val inRecord = (position - record.toLong() * FileSeal.RECORD_BYTES).toInt()
            val count = minOf(length, FileSeal.length(size, record) - inRecord)
            if (keep) {
                open().apply {
                    seek(position)
                    readFully(into, offset, count)
                }
            } else {
                held.getValue(record).copyInto(into, offset, inRecord, inRecord + count)
            }
            return count
        }
    }

    override fun hold() {
        lock.withLock { readers++ }
    }

    /** The last reader gone: its file closed (a window's records stay), and a part deleted meanwhile goes. */
    override fun release() {
        lock.withLock {
            if (--readers > 0) return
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
        held.clear()
    }

    /** Deletes its part and map: now, or once the player reading it lets go ([release]). */
    override fun delete() {
        lock.withLock {
            deleted = true
            if (readers > 0) return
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
        RandomAccessFile(part, if (part.isFile && !here.contains(false)) "r" else "rw").also { file = it }
    }

    companion object {
        /** The most records one fetch takes while a player reads the file: 256 KiB. */
        private const val READ_RUN = 4
        private const val MAP = ".got"
    }
}
