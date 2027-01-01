@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.huddle

import app.lyrify.NormalForm
import app.lyrify.data.writeSynced
import app.lyrify.downloads.safeName
import app.lyrify.dupes.ContentKeys
import app.lyrify.library.FolderSource
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.keepOrigin
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.lyrics.Conversion
import app.lyrify.lyrics.LrcFormat
import app.lyrify.moveWithoutReplacing
import app.lyrify.normalize
import app.lyrify.phoneLog
import app.lyrify.player.QueueBook
import app.lyrify.settings.ReceivedSongs
import app.lyrify.settings.Settings
import app.lyrify.syncFile
import app.lyrify.tags.PayloadHash
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okio.EOFException
import okio.FileHandle
import okio.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.use
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey
import platform.Foundation.dateWithTimeIntervalSinceNow
import kotlin.concurrent.Volatile

/**
 * The iPhone's parts of song files, as Android's PhoneFiles: a received song is saved into [documents], where the library's
 * [source] lists it. A song's path is the library's `kjb-docs:/` one, found again ([FolderSource.fileOf]) each time it is
 * opened, as iOS moves the container; a part's is its own.
 */
internal class IosPhoneFiles(
    /** KJB's folder in Application Support ([IosHuddleGraph.kjbFolder]), on the one volume the songs are on too. */
    private val folder: Path,
    private val documents: Path,
    private val source: FolderSource,
    private val library: LibraryRepository,
    private val settings: Flow<Settings>,
    private val jobs: SongFileJobs,
    /** The name of a song with no title and no artist. */
    private val noName: String,
    /** Where songs, parts and their maps are made ([UnlockedFiles]). */
    private val files: FileSystem,
    /** The player's queues, once read; null while they cannot be. */
    private val queues: Flow<QueueBook?>,
    /** The playlists and Favourites; null while they cannot be read. */
    private val playlists: Flow<PlaylistsState?>,
    /** A change made in them, with no other change of them meanwhile; false when it was not stored. */
    private val updateLists: suspend ((PlaylistsState) -> PlaylistsState) -> Boolean,
) : FilePhone {
    private val keys = ContentKeys()

    override suspend fun hash(path: String, size: Long): String? = withContext(Dispatchers.IO) { fileAt(path)?.let { full(it, size) } }

    override suspend fun save(part: Path, song: CardSong, ext: String, at: String?, chosen: suspend (String) -> Boolean, moved: suspend (String) -> Boolean): String? = withContext(Dispatchers.IO) {
        // As the library names it ([FolderSource]); before it is cut, as NFC can make it longer.
        val name = safeName(normalize("${listOfNotNull(song.artist, song.title.takeIf(String::isNotBlank)).joinToString(" - ").ifEmpty { noName }}.$ext", NormalForm.NFC), ext)
        val hidden = documents / ".$name.part"
        val target = try {
            files.copy(part, hidden)
            // On storage before the server and the part let it go.
            syncFile(hidden)
            // Written down by a run stopped before its song was there (c5): that name again, while no file has it.
            val again = at?.takeIf { it.startsWith(FolderSource.DOCUMENTS) }?.removePrefix(FolderSource.DOCUMENTS)?.takeIf { it.isNotEmpty() && '/' !in it }?.let { documents / it }
            (sequenceOf(again) + generateSequence(1) { it + 1 }.map { documents / if (it == 1) name else "${name.substringBeforeLast('.')} ($it).$ext" }).filterNotNull().filterNot(files::exists).first {
                // Written down before the song has it: a run stopped from here on finds it ([at]).
                if (!chosen(FolderSource.DOCUMENTS + it.name)) return@withContext null
                moveWithoutReplacing(hidden, it)
            }
        } catch (e: IOException) {
            phoneLog("song file: not saved (${e::class.simpleName})")
            return@withContext null
        } finally {
            letGo(hidden)
        }
        val saved = FolderSource.DOCUMENTS + target.name
        // Not written down: it goes, so a run that tries again never leaves a second copy (u6).
        if (!moved(saved)) {
            try {
                files.delete(target)
            } catch (e: IOException) {
                phoneLog("song file: not taken back (${e::class.simpleName})")
            }
            return@withContext null
        }
        library.refresh()
        saved
    }

    override fun stored(path: String): StoredSong? = try {
        val file = songAt(path)
        // [FolderSource.fileOf] has null for a song out of reach too; asked for its metadata, Okio's iPhone throws for that and
        // answers null only for one not there.
        if (file == null && path.startsWith(FolderSource.DOCUMENTS)) files.metadataOrNull(documents / path.removePrefix(FolderSource.DOCUMENTS))
        val found = file?.let(files::metadata)
        object : StoredSong {
            override val size: Long = found?.size ?: 0
            override val modifiedAt: Long = found?.lastModifiedAtMillis ?: 0

            override fun <T> read(body: (SongBytes) -> T): T = files.openReadOnly(songAt(path) ?: throw FileNotFoundException("song file: not there")).use { body(bytes(it)) }
        }
    } catch (_: IOException) {
        null
    }

    override fun isFile(path: String): Boolean = try {
        fileAt(path)?.let(files::metadataOrNull)?.isRegularFile == true
    } catch (_: IOException) {
        false
    }

    override fun arrival(part: String, size: Long, keep: Boolean, waitMs: Long, window: Int, whole: Boolean): SongArrival =
        IosArrival(files, { fileAt(part) }, "$part.got".takeIf { keep && !whole }?.toPath(), size, keep, waitMs, window, whole)

    override val playsArriving: Boolean = false

    override fun plays(ending: String): Boolean = FolderSource.plays(ending)

    override fun canSave(): Boolean = true

    override fun room(size: Long): Boolean {
        val free = (NSURL.fileURLWithPath(folder.toString()).resourceValuesForKeys(listOf(NSURLVolumeAvailableCapacityForImportantUsageKey), null)?.get(NSURLVolumeAvailableCapacityForImportantUsageKey) as? NSNumber)?.longLongValue
        // Not known is not full: a write that finds the disk full is tried again.
        if (free == null) phoneLog("song file: the disk's room not known")
        return free == null || free - size > FilePhone.SPARE_BYTES
    }

    override fun receiveLater(fileId: String, wifiOnly: Boolean, follow: Boolean) = jobs.receive(fileId, wifiOnly, follow)

    override fun sendLater(fileId: String) = jobs.send(fileId)

    override fun sendFirst(fileId: String) = jobs.send(fileId, first = true)

    override suspend fun wifiOnly(): Boolean = settings.first().huddle.wifiOnly

    override suspend fun askFirst(): Boolean = settings.first().huddle.askFirst

    override suspend fun receivedSongs(): ReceivedSongs = settings.first().huddle.received

    override fun queues(): Flow<QueueBook?> = queues

    override fun playlists(): Flow<PlaylistsState?> = playlists

    override suspend fun updatePlaylists(change: (PlaylistsState) -> PlaylistsState): Boolean = updateLists(change)

    override suspend fun scan(path: String) = library.refresh()

    // Unreadable (the phone not unlocked since it started) is null, never empty: a friend's ask then waits (fx16).
    override suspend fun songs(): List<Song>? = (library.state.first { it !is LibraryState.Loading } as? LibraryState.Ready)?.library?.songs

    override suspend fun sameAudio(paths: List<String>, hash: String): String? = withContext(Dispatchers.IO) {
        paths.distinct().firstOrNull { path ->
            val file = fileAt(path) ?: return@firstOrNull false
            val size = try {
                files.metadata(file).size
            } catch (_: IOException) {
                null
            } ?: return@firstOrNull false
            // Another format (or, for a file that is no known audio, another size) says so in its start: never read whole.
            val start = PayloadHash.slice(file, ContentKeys.SLICE_BYTES.toLong())?.let { keys.audio(it.format, it.sha256) } ?: read(file, size) { keys.partial(size, it) }
            start?.substringBeforeLast(':') == hash.substringBeforeLast(':') && full(file, size) == hash
        }
    }

    override suspend fun song(ref: SongRef): Song? = (library.state.first { it !is LibraryState.Loading } as? LibraryState.Ready)?.library?.resolver?.find(ref)

    // Who made them is not known here: the iPhone keeps no lyrics ledger.
    override suspend fun lyricsOf(path: String, durationMs: Long): CardLyrics? = withContext(Dispatchers.IO) {
        source.readLrc(SongRef(path))?.let { Messages.lyrics(it, durationMs, status = null) }
    }

    // Without any from the friend the song has none: the iPhone looks no lyrics up. A `.lrc` already there is the person's own.
    override suspend fun lyrics(path: String, song: CardSong, lyrics: CardLyrics?): Unit = withContext(Dispatchers.IO) {
        val text = lyrics?.let { LrcFormat.convert(it.lrc, song.durationMs) as? Conversion.Ready }?.text ?: return@withContext
        val audio = songAt(path) ?: return@withContext
        val sidecar = LrcFormat.sidecarPath(audio.toString())?.toPath() ?: return@withContext
        val hidden = checkNotNull(sidecar.parent) / ".${sidecar.name}.part"
        try {
            val bytes = LrcFormat.encode(text)
            writeSynced(files, hidden, bytes)
            // So it goes when its song is deleted.
            keepOrigin(hidden, FolderSource.lyricsMark(audio, bytes))
            if (!moveWithoutReplacing(hidden, sidecar)) phoneLog("song file: its lyrics not written (some there)")
        } catch (e: IOException) {
            phoneLog("song file: its lyrics not written (${e::class.simpleName})")
        } finally {
            letGo(hidden)
        }
    }

    /**
     * What a save cut short by KJB's end left in [documents]: its hidden copy, which the Files app does not show. As KJB
     * starts, before any save.
     */
    suspend fun clearCutShort(): Unit = withContext(Dispatchers.IO) {
        for (hidden in files.listOrNull(documents).orEmpty().filter { it.name.startsWith(".") && it.name.endsWith(".part") }) {
            letGo(hidden)
        }
    }

    /** A save's [hidden] copy deleted; none once it moved to its name. */
    private fun letGo(hidden: Path) = try {
        files.delete(hidden, mustExist = false)
    } catch (e: IOException) {
        phoneLog("song file: a hidden copy not deleted (${e::class.simpleName})")
    }

    private fun songAt(path: String): Path? = source.fileOf(SongRef(path))

    /** A song's file, or a part's by its own path; null for a song not there or out of reach. */
    fun fileAt(path: String): Path? = if (path.startsWith(FolderSource.DOCUMENTS)) songAt(path) else path.toPath()

    /** As Android's ContentHasher.full: the audio's key, else every byte's of a [file] that is [size] long. */
    private suspend fun full(file: Path, size: Long): String? {
        val context = currentCoroutineContext()
        return PayloadHash.of(file) { context.ensureActive() }?.let { keys.audio(it.format, it.sha256) } ?: read(file, size) { keys.full(size, it) }
    }

    private suspend fun read(file: Path, size: Long, key: suspend (SongBytes) -> String): String? = try {
        files.openReadOnly(file).use { handle -> if (handle.size() == size) key(bytes(handle)) else null }
    } catch (_: IOException) {
        null
    }

    private fun bytes(handle: FileHandle) = SongBytes { offset, into -> handle.readFully(offset, into, 0, into.size) }
}

private fun FileHandle.readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
    var read = 0
    while (read < length) {
        val count = read(position + read, into, offset + read, length - read)
        // Ended early: the file shrank meanwhile.
        if (count <= 0) throw EOFException()
        read += count
    }
}

/**
 * A song file arriving, as Android's Arrival: [part] is found again each time it is opened, as a saved song's place moves with
 * the container, and [map] says which records a part holds (none for a window or a file already here).
 */
private class IosArrival(
    private val files: FileSystem,
    private val part: () -> Path?,
    private val map: Path?,
    override val size: Long,
    override val keep: Boolean,
    private val waitMs: Long,
    window: Int,
    whole: Boolean,
) : SongArrival {
    // Not reentrant, unlike Android's lock.
    private val lock = NSCondition()

    /** Which records are here and which come next. Under [lock]. */
    private val index = ArrivalRecords(
        size, keep, window, whole,
        kept = try {
            map?.takeIf { part()?.let(files::metadataOrNull)?.isRegularFile == true && files.exists(it) }?.let { path -> files.read(path) { readByteArray() } }
        } catch (_: IOException) {
            null
        },
    )
    override val records: Int = index.records
    private var file: FileHandle? = null

    /** A part deleted while a reader has it goes once the last lets go. */
    private var deleted = false

    override val moved: StateFlow<Long> = index.moved

    @Volatile
    override var failed: Boolean = false
        set(value) {
            field = value
            locked { lock.broadcast() }
            index.moved.update { it + 1 }
        }

    override val count: Int get() = locked { index.count }

    override val complete: Boolean get() = locked { index.complete }

    override fun has(record: Int): Boolean = locked { index.has(record) }

    override fun put(record: Int, plain: ByteArray) = locked {
        // Nothing back into one deleted or let go (fx14, cs2 item 3).
        if (!deleted && !failed) {
            if (keep) open().write(record.toLong() * FileSeal.RECORD_BYTES, plain, 0, plain.size)
            index.came(record, plain)
            lock.broadcast()
        }
    }

    override fun keepMap() = locked {
        if (map != null && !deleted) {
            try {
                index.writeMap(files, map) { part()?.let(::syncFile) }
            } catch (_: IOException) {
                // The next run fetches these records again.
            }
        }
    }

    override fun runEnd(first: Int): Int = locked { index.runEnd(first) }

    override fun readyAt(records: IntRange): Boolean = locked { index.readyAt(records) }

    override fun next(): Int? = locked { index.next() }

    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        val record = (position / FileSeal.RECORD_BYTES).toInt()
        val end = NSDate.dateWithTimeIntervalSinceNow(waitMs / 1000.0)
        return locked {
            index.readsAt(record)
            var late = false
            while (!index.has(record)) {
                if (failed) throw IOException("song file: failed")
                if (late) throw IOException("song file: record not here in time")
                index.want(record)
                late = !lock.waitUntilDate(end)
            }
            index.span(record, position, length).also { count ->
                if (keep) open().readFully(position, into, offset, count) else index.copy(record, position, into, offset, count)
            }
        }
    }

    override fun hold() {
        locked { index.readers++ }
    }

    override fun release() = locked {
        if (--index.readers <= 0) {
            closeFile()
            if (deleted) deleteFiles()
        }
    }

    override fun close() = locked {
        closeFile()
        index.letGo()
    }

    override fun delete() = locked {
        deleted = true
        if (index.readers <= 0) {
            closeFile()
            index.letGo()
            deleteFiles()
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

    private fun deleteFiles() {
        for (path in listOfNotNull(part(), map)) {
            try {
                files.delete(path)
            } catch (e: IOException) {
                phoneLog("song file: a part not deleted (${e::class.simpleName})")
            }
        }
    }

    /** The part, opened once; never made anew once deleted (a reader that came late opens the saved song instead). */
    private fun open(): FileHandle = file ?: run {
        if (deleted) throw IOException("song file: saved meanwhile")
        val path = part() ?: throw FileNotFoundException("song file: not there")
        if (index.complete) return@run files.openReadOnly(path)
        path.parent?.let(files::createDirectories)
        files.openReadWrite(path)
    }.also { file = it }

    private inline fun <T> locked(body: () -> T): T {
        lock.lock()
        try {
            return body()
        } finally {
            lock.unlock()
        }
    }
}
