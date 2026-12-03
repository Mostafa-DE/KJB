package app.lyrify.backup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Environment
import android.provider.BaseColumns
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.lyrify.BuildConfig
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.audio.EqProfiles
import app.lyrify.audio.EqProfilesStore
import app.lyrify.books.BookState
import app.lyrify.books.BookStateSerializer
import app.lyrify.books.BooksGraph
import app.lyrify.data.LedgerRepository
import app.lyrify.data.LedgerSerializer
import app.lyrify.data.LedgerState
import app.lyrify.data.SharedWrite
import app.lyrify.data.SharedWrites
import app.lyrify.data.StartedOver
import app.lyrify.downloads.Downloads
import app.lyrify.downloads.DownloadsMemory
import app.lyrify.downloads.DownloadsStore
import app.lyrify.dupes.DuplicatesStore
import app.lyrify.dupes.duplicates
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleSerializer
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsSerializer
import app.lyrify.library.PlaylistsState
import app.lyrify.library.search.RecentSearchesStore
import app.lyrify.library.search.SearchGraph
import app.lyrify.overnight.AiLyrics
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueuesSerializer
import app.lyrify.player.Repeat
import app.lyrify.player.SongState
import app.lyrify.player.SongStateSerializer
import app.lyrify.settings.BackupSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsRepository
import app.lyrify.settings.SettingsSerializer
import app.lyrify.stats.Interaction
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlaysSchema
import app.lyrify.stats.StatsGraph
import app.lyrify.tags.AlbumRecord
import app.lyrify.tags.CoversTagsMemory
import app.lyrify.tags.CoversTagsStore
import app.lyrify.tags.FileMark
import app.lyrify.tags.KeptApart
import app.lyrify.tags.NamePair
import app.lyrify.tags.TagsGraph
import app.lyrify.tags.fileMark as markOf
import app.lyrify.tones.SavedTone
import app.lyrify.tones.ToneListStore
import app.lyrify.tones.TonesSerializer
import app.lyrify.tones.TonesState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** A file in the automatic backup folder: its document id and its name. */
data class FolderFile(val id: String, val name: String)

/** What a run of the automatic backup does. */
enum class AutoStep {
    /** Automatic backup is off, or has no folder. */
    OFF,

    /** The folder cannot be reached (its permission was taken back): nothing is written. */
    FOLDER_GONE,

    /** The phone is not plugged in: the next run looks again. */
    WAIT_FOR_POWER,

    /** The newest backup in the folder is less than a week old. */
    NOT_DUE,

    BACK_UP,
}

/** The automatic backup's rules: weekly while plugged in, into the folder the user picked, the last [KEEP] kept. */
object AutoBackups {
    const val KEEP: Int = 5
    const val EVERY_DAYS: Long = 7

    /** The day in a backup's file name, `KJB backup 2026-11-10.zip` (or a provider's `... (1).zip`); null for any other file. */
    fun dateOf(name: String): LocalDate? = NAME.matchEntire(name)?.let { match ->
        try {
            LocalDate.parse(match.groupValues[1])
        } catch (_: DateTimeParseException) {
            null
        }
    }

    /**
     * What a run on [today] does, with the folder's files [inFolder] (null when it cannot be listed): a backup when the
     * phone is [plugged] in and the newest backup there (one made by hand counts too) is [EVERY_DAYS] days old. A backup
     * dated after today, from a clock that was wrong, counts for nothing.
     */
    fun step(settings: BackupSettings, plugged: Boolean, today: LocalDate, inFolder: List<FolderFile>?): AutoStep {
        if (!settings.automatic || settings.folderUri == null) return AutoStep.OFF
        if (inFolder == null) return AutoStep.FOLDER_GONE
        if (!plugged) return AutoStep.WAIT_FOR_POWER
        val newest = inFolder.mapNotNull { dateOf(it.name) }.filter { !it.isAfter(today) }.maxOrNull()
        return if (newest != null && newest.plusDays(EVERY_DAYS).isAfter(today)) AutoStep.NOT_DUE else AutoStep.BACK_UP
    }

    /**
     * The backups this phone made in [files] (their document ids [own]) past the [KEEP] newest, by the day in their
     * names, then a provider's numbered copy (made after the first of that name) before the first; other files, and
     * another phone's backups in a shared folder, never count and are never deleted. A backup dated after [today], from a
     * clock that was wrong, counts for nothing, as in [step]: it never pushes out today's, and is never deleted.
     */
    fun toDelete(files: List<FolderFile>, today: LocalDate, own: Set<String>): List<FolderFile> = files
        .filter { it.id in own }
        .mapNotNull { file -> dateOf(file.name)?.takeUnless { it.isAfter(today) }?.let { Dated(file, it, copyOf(file.name)) } }
        .sortedWith(compareByDescending(Dated::date).thenByDescending(Dated::copy))
        .drop(KEEP)
        .map { it.file }

    /**
     * Whether older backups may be deleted for this one, [snapshot]: only when it read every store. A store left out (its
     * file failed this run, or it started over and its StartedOver note waits for a restore or Start fresh) may have lost
     * what the older backups still hold, so they all stay until every store is read again.
     */
    fun rotates(snapshot: BackupSnapshot): Boolean = snapshot.stores.all { it != null }

    /**
     * Whether an automatic backup, its zip [bytes], may be saved: only one that holds the library ([libraryRead]) and
     * reads back as a restore reads it, within its [limits]. One made while the library could not be read (audio access
     * taken back) names no song, and one past the limits (a play log of many years) restores nothing: it is not saved. A
     * store not read is left out of it, never saved empty, and no older backup goes for it ([rotates]).
     */
    fun keeps(libraryRead: Boolean, bytes: ByteArray, limits: ZipLimits = ZipLimits()): Boolean =
        libraryRead && BackupBundle.read(bytes.inputStream(), limits) is BackupRead.Read

    private data class Dated(val file: FolderFile, val date: LocalDate, val copy: Int)

    /** A provider's number for a copy of a name already there, `KJB backup 2026-11-10 (1).zip`; 0 for the first. */
    private fun copyOf(name: String): Int = NAME.matchEntire(name)?.groupValues?.get(2)?.toIntOrNull() ?: 0

    private val NAME = Regex("""KJB backup (\d{4}-\d{2}-\d{2})(?: \((\d{1,4})\))?\.zip""")
}

// The app's side: its stores, the system's documents, and the weekly run.

/**
 * The app's stores as a backup and a restore see them, each through its own API (Duplicates and Covers & tags through
 * their engines, so a restore never writes under them). The queues, Repeat, the song state and the books live on the
 * main thread and are read once they are loaded; the rest are read and written where their stores say.
 */
class AppBackupStores(context: Context) : BackupStores {
    private val app = context.applicationContext
    private val ledger = LedgerRepository(app)

    /** None while `playlists.json` cannot be read, or the playlists started over: a backup leaves them out rather than save none. */
    override suspend fun playlists(): PlaylistsState? = LibraryGraph.playlists(app).stored()?.takeUnless { startedOver(PlaylistsSerializer.NOTE) }

    override suspend fun updatePlaylists(change: (PlaylistsState) -> PlaylistsState): Boolean = LibraryGraph.playlists(app).update(change)

    /**
     * The book with the place of the queue playing now folded in, so a backup holds its song and second. Null while
     * `queues.json` could not be read (PlayerCore.stored), or the queues started over from it ([startedOver]): a backup
     * leaves the queues out rather than save none.
     */
    override suspend fun queues(): QueueBook? = withContext(Dispatchers.Main) {
        val core = PlayerGraph.core(app)
        core.ready.first { it }
        if (core.stored && !startedOver(QueuesSerializer.NOTE)) core.edit { it to it } ?: core.book.value else null
    }

    /**
     * The merge off the main thread ([app.lyrify.player.PlayerCore.changeNow]). False while `queues.json` could not be
     * read (the change would live in memory only, and be lost), or when it was not written: the restore waits for the
     * file, so the queues' note goes only once they are in it.
     */
    override suspend fun updateQueues(change: (QueueBook) -> QueueBook): Boolean = withContext(Dispatchers.Main) { PlayerGraph.core(app).changeNow(MERGE_TRIES, change = change) }

    /** None while `plays.db` started over (its [StartedOver] note), as [ledger]; the interactions are kept with them. */
    override suspend fun plays(): List<LoggedPlay>? = StatsGraph.log(app).all()?.takeUnless { startedOver(PlaysSchema.NAME) }

    override suspend fun interactions(): List<Interaction>? = StatsGraph.log(app).interactions()?.takeUnless { startedOver(PlaysSchema.NAME) }

    override suspend fun addPlays(plays: List<LoggedPlay>, interactions: List<Interaction>): Boolean = StatsGraph.log(app).putAll(plays, interactions)

    /** Null while `song-state.json` could not be read ([PlayerExtras.readable]) or the state started over, as [books]. */
    override suspend fun songState(): SongState? = withContext(Dispatchers.Main) {
        val extras = PlayerExtras.of(app)
        extras.ready.first { it }
        extras.state.value.takeIf { extras.readable && !startedOver(SongStateSerializer.NOTE) }
    }

    /**
     * [change] worked out off the main thread (a restore's merge of up to a thousand bookmarks copies the song state's
     * maps over and over), then put in on it unless the state changed meanwhile, when it is worked out again; after
     * [MERGE_TRIES] such changes, on the main thread. False while `song-state.json` could not be read (nothing is stored),
     * or when it was not written: the restore waits for the file, as [updateQueues].
     */
    override suspend fun updateSongState(change: (SongState) -> SongState): Boolean {
        val extras = withContext(Dispatchers.Main) { PlayerExtras.of(app).also { extras -> extras.ready.first { it } } }
        if (!extras.readable) return false
        for (attempt in 1..MERGE_TRIES) {
            val before = extras.state.value
            val after = withContext(Dispatchers.Default) { change(before) }
            if (withContext(Dispatchers.Main) { extras.edit { now -> (after to Unit).takeIf { now === before } } } != null) return extras.writeNow()
        }
        return withContext(Dispatchers.Main) { extras.edit { change(it) to Unit } != null } && extras.writeNow()
    }

    /** None while `eq-profiles.json` cannot be read or started over, as [ledger]: never every output Flat in its place. */
    override suspend fun equalizer(): EqProfiles? = withContext(Dispatchers.IO) {
        EqProfilesStore.of(app).let { store -> store.load().takeIf { store.readable && !startedOver(EqProfilesStore.NOTE) } }
    }

    override suspend fun replaceEqualizer(profiles: EqProfiles): Boolean = withContext(Dispatchers.IO) { EqProfilesStore.of(app).save(profiles) }

    /** None while the ledger cannot be read, or started over: a backup leaves it out rather than save it empty. */
    override suspend fun ledger(): LedgerState? = ledger.ledger.first().takeIf { it.readable && !startedOver(LedgerSerializer.NOTE) }

    override suspend fun updateLedger(change: (LedgerState) -> LedgerState): Boolean = ledger.update(change)

    /** None while the settings cannot be read or started over, as [ledger]. */
    override suspend fun settings(): Settings? = SettingsRepository(app).let { store -> store.settings.first().takeIf { store.readable && !startedOver(SettingsSerializer.NOTE) } }

    override suspend fun updateSettings(change: (Settings) -> Settings): Boolean = Lyrify.settings(app).update(change)

    /** Null while the queues could not be read, Repeat read with them, as [queues]. */
    override suspend fun repeat(): Repeat? = withContext(Dispatchers.Main) {
        val core = PlayerGraph.core(app)
        core.ready.first { it }
        core.repeat.value.takeIf { core.stored }
    }

    /** False while the queues could not be read, as [updateQueues]. */
    override suspend fun replaceRepeat(repeat: Repeat): Boolean = withContext(Dispatchers.Main) {
        val core = PlayerGraph.core(app)
        core.ready.first { it }
        if (core.stored) core.setRepeat(repeat)
        core.stored
    }

    override suspend fun aiLyrics(): Boolean = AiLyrics.enabled(app).value

    override suspend fun replaceAiLyrics(on: Boolean): Boolean {
        if (AiLyrics.enabled(app).value != on) if (on) AiLyrics.turnOn(app) else AiLyrics.turnOff(app)
        return true
    }

    /** None while the tones cannot be read or started over, as [ledger]. */
    override suspend fun tones(): TonesState? = ToneListStore.of(app).let { store -> store.state.first().takeIf { store.readable && !startedOver(TonesSerializer.NOTE) } }

    override suspend fun addTones(tones: List<SavedTone>): Boolean = ToneListStore.of(app).putAll(tones)

    override suspend fun findTone(folder: String, fileName: String, size: Long): Long? = withContext(Dispatchers.IO) {
        try {
            val audio = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.SIZE} = ?"
            app.contentResolver.query(audio, arrayOf(BaseColumns._ID), selection, arrayOf(folder, fileName, size.toString()), null)?.use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getLong(0)) }
            }?.singleOrNull()
        } catch (e: Exception) {
            // SecurityException, or the provider's own.
            Log.w(LOG_TAG, "restore: tone not looked up: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Null while the stored choices cannot be read (a file there the tab started over from); so for the others below. */
    override suspend fun duplicates(): DuplicateChoices? = duplicates(app).let { dupes ->
        dupes.state.first { it.loaded }.memory.takeIf { dupes.readable && !startedOver(DuplicatesStore.NOTE) }?.let { DuplicateChoices(it.notDuplicates, it.reviewed) }
    }

    override suspend fun addDuplicates(choices: DuplicateChoices): Boolean = duplicates(app).restoreChoices(choices.notDuplicates, choices.reviewed)

    override suspend fun coversTags(): CoversTagsMemory? = TagsGraph.coversTags(app).let { tags -> tags.state.first { it.loaded }.memory.takeIf { tags.readable && !startedOver(CoversTagsStore.NOTE) } }

    override suspend fun addSettledAlbums(albums: List<AlbumRecord>, checkedOnce: Boolean, noted: Boolean): Boolean =
        TagsGraph.coversTags(app).restoreSettled(albums, checkedOnce, noted)

    override suspend fun keptApart(): Set<NamePair>? = TagsGraph.keptApart(app).let { apart -> apart.load().takeIf { apart.readable && !startedOver(KeptApart.NOTE) } }

    override suspend fun addKeptApart(pairs: Set<NamePair>): Boolean = TagsGraph.keptApart(app).addAll(pairs)

    override suspend fun searches(): List<String>? = SearchGraph.recent(app).let { recent -> recent.state.first { it != null }.takeIf { recent.readable && !startedOver(RecentSearchesStore.NOTE) } }

    override suspend fun addSearches(searches: List<String>): Boolean = SearchGraph.recent(app).addAll(searches)

    override suspend fun fileMark(path: String): FileMark? = withContext(Dispatchers.IO) { markOf(path) }

    /** Null when `books.json` could not be read, or the books started over: a backup leaves them out rather than keep none. */
    override suspend fun books(): BookState? = withContext(Dispatchers.Main) {
        val store = BooksGraph.store(app)
        store.ready.first { it }
        store.state.value.takeIf { store.readable && !startedOver(BookStateSerializer.NOTE) }
    }

    /** The merge off the main thread ([app.lyrify.books.BookStore.changeNow]); false when `books.json` could not be read, or was not written, as [updateQueues]. */
    override suspend fun updateBooks(change: (BookState) -> BookState): Boolean = withContext(Dispatchers.Main) { BooksGraph.store(app).changeNow(MERGE_TRIES, change = change) }

    /** None while `book-plays.db` started over, as [plays]. */
    override suspend fun bookPlays(): List<LoggedPlay>? = StatsGraph.bookLog(app).all()?.takeUnless { startedOver(StatsGraph.BOOK_PLAYS) }

    override suspend fun addBookPlays(plays: List<LoggedPlay>): Boolean = StatsGraph.bookLog(app).putAll(plays)

    /** Read once for the screens if they have not yet; null while `downloads.json` cannot be read (the screens start over). */
    override suspend fun downloads(): DownloadsMemory? {
        Downloads.load(app)
        return Downloads.state.first { it.loaded }.takeIf { Downloads.readable && !startedOver(DownloadsStore.NOTE) }?.let { DownloadsMemory(it.settings, it.items, it.answers) }
    }

    override suspend fun updateDownloads(change: (DownloadsMemory) -> DownloadsMemory): Boolean = Downloads.change(app, change)

    /** The store [section] was restored into holds the user's data again: its [StartedOver] note goes. */
    override fun restored(section: Section) {
        StartedOver(app.filesDir, note(section)).clear()
    }

    /**
     * Start fresh ([StartedOver.startFresh]): the user lets the data lost go, so backups are whole again and rotation
     * resumes, but a store that still reads as none (its fresh file could not be written) keeps its note. The notes left.
     */
    suspend fun startFresh(): List<StartedOver> = StartedOver.startFresh(app.filesDir) { note ->
        if (note.store == HuddleSerializer.NOTE) {
            // Read first, as a backup reads it.
            HuddleGraph.huddle(app).backupSection() != null && HuddleFiles.of(app).readable
        } else {
            Section.entries.filter { note(it) == note.store }.all { section ->
                when (section) {
                    Section.PLAYLISTS -> playlists()
                    Section.QUEUES -> queues()
                    Section.PLAYS -> plays()
                    Section.BOOKMARKS -> songState()
                    Section.EQUALIZER -> equalizer()
                    Section.LYRICS -> ledger()
                    Section.SETTINGS -> settings()
                    Section.TONES -> tones()
                    Section.BOOKS -> books()
                    Section.BOOK_PLAYS -> bookPlays()
                    Section.DUPLICATES -> duplicates()
                    Section.COVERS -> coversTags()
                    Section.NAMES -> keptApart()
                    Section.SEARCHES -> searches()
                    Section.DOWNLOADS -> downloads()
                } != null
            }
        }
    }

    /** The [StartedOver] note of the store [section] is restored into. */
    private fun note(section: Section): String = when (section) {
        Section.PLAYLISTS -> PlaylistsSerializer.NOTE
        Section.QUEUES -> QueuesSerializer.NOTE
        Section.PLAYS -> PlaysSchema.NAME
        Section.BOOKMARKS -> SongStateSerializer.NOTE
        Section.EQUALIZER -> EqProfilesStore.NOTE
        Section.LYRICS -> LedgerSerializer.NOTE
        Section.SETTINGS -> SettingsSerializer.NOTE
        Section.TONES -> TonesSerializer.NOTE
        Section.BOOKS -> BookStateSerializer.NOTE
        Section.BOOK_PLAYS -> StatsGraph.BOOK_PLAYS
        Section.DUPLICATES -> DuplicatesStore.NOTE
        Section.COVERS -> CoversTagsStore.NOTE
        Section.NAMES -> KeptApart.NOTE
        Section.SEARCHES -> RecentSearchesStore.NOTE
        Section.DOWNLOADS -> DownloadsStore.NOTE
    }

    /** Whether the store whose [StartedOver] note is [note] started over from a file it could not read, and wrote none since. */
    private fun startedOver(note: String): Boolean = StartedOver(app.filesDir, note).pending

    private companion object {
        const val MERGE_TRIES: Int = 3
    }
}

/** Making a backup of the app and reading one back. The log gets counts and section names only. */
object Backups {
    /** A backup's zip [bytes], and whether it read every store, so older ones may go for it ([AutoBackups.rotates]). */
    class Made(val bytes: ByteArray, val complete: Boolean)

    /**
     * A backup of every store that can be read now, the others left out. For the automatic backup ([whole]), null unless
     * it holds the library and reads back ([AutoBackups.keeps]): one that holds less is not saved.
     */
    suspend fun make(context: Context, whole: Boolean = false): Made? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        // Huddle always: sealed with the backup passphrase, plain without one (huddle/HuddleStore.kt, HuddleBackup); none
        // while its file cannot be read or it started over from one (StartedOver), as the other stores; the flag is checked
        // after the section's own read.
        val huddle = HuddleGraph.huddle(app).backupSection().takeIf { HuddleFiles.of(app).readable && !StartedOver(app.filesDir, HuddleSerializer.NOTE).pending }
        val snapshot = AppBackupStores(app).snapshot().copy(huddle = huddle)
        val songs = library(app)?.all
        val bytes = ByteArrayOutputStream().also { BackupBundle.write(snapshot, songs.orEmpty(), BuildConfig.VERSION_NAME, System.currentTimeMillis(), it) }.toByteArray()
        val read = snapshot.stores.count { it != null }
        Log.i(LOG_TAG, "backup: ${bytes.size} bytes, $read of ${snapshot.stores.size} stores read, ${songs?.size?.let { "$it songs listed" } ?: "library not read"}")
        Made(bytes, AutoBackups.rotates(snapshot)).takeUnless { whole && !AutoBackups.keeps(libraryRead = songs != null, bytes) }
    }

    /** The backup in [document], picked in the open dialog; unreadable when it cannot be opened at all. */
    suspend fun read(context: Context, document: Uri): BackupRead = withContext(Dispatchers.IO) {
        val read = try {
            context.contentResolver.openInputStream(document)?.let(BackupBundle::read) ?: BackupRead.Unreadable(BackupRead.Why.CORRUPT)
        } catch (e: Exception) {
            // FileNotFoundException, SecurityException, or the provider's own.
            Log.w(LOG_TAG, "restore: file not opened: ${e.javaClass.simpleName}")
            BackupRead.Unreadable(BackupRead.Why.CORRUPT)
        }
        when (read) {
            is BackupRead.Read -> Log.i(LOG_TAG, "restore: read ${read.contents.sections.joinToString { it.key }}; ${read.contents.tooNew.size} too new, ${read.contents.unknown} unknown")
            is BackupRead.Unreadable -> Log.w(LOG_TAG, "restore: unreadable (${read.why.name.lowercase()})")
        }
        read
    }

    /** [contents] matched against the library as it is now (no song is found while it cannot be read). */
    suspend fun plan(context: Context, contents: BackupContents): RestorePlan = withContext(Dispatchers.Default) {
        RestorePlan(contents, library(context.applicationContext)?.all.orEmpty())
    }

    /**
     * Restores the [chosen] sections of [plan] into the app's stores; the queues, the song state and the books on the
     * main thread. [huddleBack]: Huddle came back first ([RestorePlan.apply]).
     */
    suspend fun restore(context: Context, plan: RestorePlan, chosen: Set<Section>, huddleBack: Boolean): RestoreResult = withContext(Dispatchers.Default) {
        plan.apply(chosen, AppBackupStores(context), newId = { UUID.randomUUID().toString() }, huddleBack = huddleBack) { Log.i(LOG_TAG, it) }
    }

    private suspend fun library(app: Context) = (LibraryGraph.repository(app).state.first { it !is LibraryState.Loading } as? LibraryState.Ready)?.library
}

/**
 * Backups in the places the user picks in the system's dialogs, through the Storage Access Framework: no permission
 * needed, and a persisted one for the automatic backup's folder. Each change asks [writes] first, with the place's path
 * when its provider gives one ([M3u.documentPath]), so a debug build writes and deletes only in its test folder. Only
 * documents KJB made are deleted. The log gets counts and exception names only.
 */
class BackupDocuments(private val resolver: ContentResolver, private val writes: SharedWrites, private val log: (String) -> Unit) {
    /**
     * Whether a backup goes through a folder the user picks (checked before any file exists, then a new document in it)
     * rather than the save dialog, which makes the document before KJB can check it: a debug build, as for m3u exports.
     */
    val byFolder: Boolean get() = writes.testFolderOnly

    /**
     * Writes [bytes] into [document], made in the save dialog or picked there to be replaced; false when refused or
     * failed. One the dialog made (empty) is deleted when it cannot be written. One that held a file (up to [KEPT_BYTES])
     * gets it back: its bytes are read first and put back, as the dialog gives no folder to write a new file in and swap.
     * One bigger, or not read, is never deleted.
     */
    fun write(document: Uri, bytes: ByteArray): Boolean {
        val path = documentPath(document)
        if (!writes.allows(SharedWrite.BACKUP_SAVE, path ?: "")) return false
        val before = try {
            resolver.openInputStream(document)?.use { input ->
                val read = ByteArrayOutputStream()
                val buffer = ByteArray(BUFFER)
                while (read.size() <= KEPT_BYTES) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    read.write(buffer, 0, count)
                }
                read.toByteArray().takeIf { it.size <= KEPT_BYTES }
            }
        } catch (e: Exception) {
            // FileNotFoundException, SecurityException, or the provider's own: written over as before.
            log("backup: file picked not read: ${e.javaClass.simpleName}")
            null
        }
        if (writeBytes(document, bytes)) return true
        if (before?.isEmpty() == true) delete(document, path) else if (before != null && writeBytes(document, before)) log("backup: file picked put back as it was")
        return false
    }

    /** Whether backups may be saved in the folder [tree] (a debug build: only its test folder). */
    fun allowsFolder(tree: Uri, name: String): Boolean = folder(tree)?.let { (_, path) -> writes.allows(SharedWrite.BACKUP_SAVE, path?.let { "$it/$name" } ?: "") } == true

    /**
     * A new document [name] in the folder [tree], holding [bytes]: its document id, as [list] gives it; null when refused
     * or failed, and then no document is left.
     */
    fun create(tree: Uri, name: String, bytes: ByteArray): String? {
        val (folder, path) = folder(tree) ?: return null
        val file = path?.let { "$it/$name" }
        if (!writes.allows(SharedWrite.BACKUP_SAVE, file ?: "")) return null
        val document = try {
            DocumentsContract.createDocument(resolver, folder, BackupBundle.MIME_TYPE, name)
        } catch (e: Exception) {
            // FileNotFoundException, SecurityException, or the provider's own.
            log("backup: document not made: ${e.javaClass.simpleName}")
            null
        } ?: return null
        if (writeBytes(document, bytes)) return DocumentsContract.getDocumentId(document)
        delete(document, file)
        return null
    }

    /** The files in the folder [tree]; null when it cannot be listed (its permission was taken back, say). */
    fun list(tree: Uri): List<FolderFile>? = try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { rows ->
            buildList { while (rows.moveToNext()) if (!rows.isNull(0) && !rows.isNull(1)) add(FolderFile(rows.getString(0), rows.getString(1))) }
        }
    } catch (e: Exception) {
        log("backup: folder not listed: ${e.javaClass.simpleName}")
        null
    }

    /** Deletes [file], a backup in the folder [tree] past the ones kept; false when refused or failed. */
    fun delete(tree: Uri, file: FolderFile): Boolean {
        val path = folder(tree)?.second?.let { "$it/${file.name}" }
        return delete(DocumentsContract.buildDocumentUriUsingTree(tree, file.id), path)
    }

    /** Whether KJB still holds its permission to write in the folder [tree]. */
    fun reachable(tree: String?): Boolean = tree != null && resolver.persistedUriPermissions.any { it.uri.toString() == tree && it.isWritePermission }

    private fun delete(document: Uri, path: String?): Boolean {
        if (!writes.allows(SharedWrite.BACKUP_DELETE, path ?: "")) return false
        return try {
            DocumentsContract.deleteDocument(resolver, document)
        } catch (e: Exception) {
            log("backup: document not deleted: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun writeBytes(document: Uri, bytes: ByteArray): Boolean = try {
        // "wt": a file picked to be replaced loses its old end.
        val output = resolver.openOutputStream(document, "wt") ?: throw IOException("no stream")
        output.use { it.write(bytes) }
        true
    } catch (e: Exception) {
        log("backup: not written: ${e.javaClass.simpleName}")
        false
    }

    /** The folder document of [tree] and its path, when its provider gives one; null when [tree] is no folder. */
    private fun folder(tree: Uri): Pair<Uri, String?>? = try {
        val id = DocumentsContract.getTreeDocumentId(tree)
        DocumentsContract.buildDocumentUriUsingTree(tree, id) to M3u.documentPath(tree.authority, id, primaryRoot())
    } catch (_: IllegalArgumentException) {
        log("backup: not a folder")
        null
    }

    private fun documentPath(document: Uri): String? = try {
        M3u.documentPath(document.authority, DocumentsContract.getDocumentId(document), primaryRoot())
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun primaryRoot(): String = Environment.getExternalStorageDirectory().absolutePath

    private companion object {
        /** The most of a file picked to be replaced that is kept to put back: past it, it is written over as before. */
        const val KEPT_BYTES: Int = 32 * 1024 * 1024
        const val BUFFER: Int = 64 * 1024
    }
}

/**
 * Automatic backup's run, looked at every [LOOK_EVERY_HOURS] hours while the battery and storage are not low: once a
 * week while the phone is plugged in ([AutoBackups.step]), a new backup in the folder when it holds the library
 * ([AutoBackups.keeps]), with every store it could read, then, only when it read them all ([AutoBackups.rotates]), the
 * oldest of this phone's own past [AutoBackups.KEEP] deleted ([BackupSettings.made]). "Plugged in" is the cable itself
 * (`EXTRA_PLUGGED`), not WorkManager's charging, which Samsung's charge pause makes come and go (overnight/AiWorker.kt). A folder it cannot reach writes nothing; Settings turns the switch off.
 */
class AutoBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val settings = Lyrify.settings(app).settings.first().backup
        val documents = BackupDocuments(app.contentResolver, Lyrify.writes) { Log.w(LOG_TAG, it) }
        val tree = settings.folderUri?.takeIf { settings.automatic }?.toUri()
        val today = LocalDate.now()
        val step = AutoBackups.step(settings, pluggedIn(app), today, tree?.let(documents::list))
        Log.i(LOG_TAG, "auto backup: ${step.name.lowercase()}")
        if (step != AutoStep.BACK_UP || tree == null) return Result.success()
        val backup = Backups.make(app, whole = true)
        if (backup == null) {
            Log.w(LOG_TAG, "auto backup: not saved, the library could not be read, or it would not read back; the older ones stay")
            return Result.success()
        }
        val made = documents.create(tree, BackupBundle.fileName(today), backup.bytes) ?: return Result.success()
        val own = settings.made + made
        val listed = documents.list(tree)
        // A store left out (not read, or started over until a restore or Start fresh): every older backup stays.
        val old = if (backup.complete) AutoBackups.toDelete(listed.orEmpty(), today, own.toSet()) else emptyList()
        val gone = old.filter { documents.delete(tree, it) }.mapTo(HashSet()) { it.id }
        // This phone's backups still there, for the next run's rotation; all of them when the folder could not be listed.
        val kept = listed?.map { it.id }?.filter { it in own && it !in gone } ?: own
        if (!Lyrify.settings(app).update { it.copy(backup = it.backup.copy(made = kept)) }) Log.w(LOG_TAG, "auto backup: its own backups not noted")
        Log.i(LOG_TAG, if (backup.complete) "auto backup: saved, ${gone.size} of ${old.size} old ones deleted" else "auto backup: saved without a store, the older ones stay")
        return Result.success()
    }

    companion object {
        private const val WORK: String = "auto-backup"
        private const val LOOK_EVERY_HOURS: Long = 6

        /** On: the run is looked at from now on. The folder is in the settings already. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(LOOK_EVERY_HOURS, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }

        /** Whether the phone is plugged in now (any `EXTRA_PLUGGED` source), charging or not; the battery's sticky broadcast. */
        private fun pluggedIn(context: Context): Boolean =
            ContextCompat.registerReceiver(context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
                ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } == true
    }
}
