package app.lyrify.backup

import app.lyrify.audio.EqProfiles
import app.lyrify.audio.EqProfilesJson
import app.lyrify.backup.JsonFields.flag
import app.lyrify.backup.JsonFields.int
import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.backup.JsonFields.long
import app.lyrify.backup.JsonFields.text
import app.lyrify.books.BookState
import app.lyrify.books.BooksJson
import app.lyrify.data.LedgerJson
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.downloads.DownloadState
import app.lyrify.downloads.DownloadsJson
import app.lyrify.downloads.DownloadsMemory
import app.lyrify.huddle.HuddleBackup
import app.lyrify.library.PlaylistsJson
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.AbPart
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueuesJson
import app.lyrify.player.Repeat
import app.lyrify.player.SongState
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.asPicked
import app.lyrify.settings.BackupSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import app.lyrify.stats.Interaction
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.TargetKind
import app.lyrify.tags.CoversTagsMemory
import app.lyrify.tags.NamePair
import app.lyrify.tones.TonesState
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** A part of a backup the user can choose to restore, one JSON file in the zip each, in the restore summary's order. */
enum class Section(val key: String, val version: Int) {
    /** Playlists and Favourites (songs, albums, artists, folders and playlists). */
    PLAYLISTS("playlists", 1),

    /** The queue playing at its song and second, the saved and recent queues, and Repeat. */
    QUEUES("queues", 1),

    /** The play log (`plays.db`): every play, so each song's play count too, and the interaction log beside it. */
    PLAYS("plays", 1),

    /** `song-state.json`: bookmarks, Remember my place's places, the speeds and the part repeating. */
    BOOKMARKS("bookmarks", 1),

    /** The equalizer's profiles, by output and Bluetooth device name, and the user's own presets. */
    EQUALIZER("equalizer", 1),

    /** The lyrics ledger: what KJB did with each song's lyrics and what the user chose. */
    LYRICS("lyrics", 1),

    /**
     * `settings.json`, without Settings > Backup and the devices picked for Start when connected (only their names), which
     * belong to the phone; with the AI lyrics switch.
     */
    SETTINGS("settings", 1),

    /** "Your tones": how each was cut, found again on the phone by its file in Ringtones, Notifications or Alarms. */
    TONES("tones", 1),

    /** Duplicates: the groups marked "Not duplicates" and the groups opened, each by its songs. */
    DUPLICATES("duplicates", 1),

    /** Covers & tags: the albums done or skipped. */
    COVERS("covers", 1),

    /** The names kept apart with "Not the same" (Merge artists' suggestions). */
    NAMES("names", 1),

    /** Search's recent searches. */
    SEARCHES("searches", 1),

    /**
     * `books.json`: each book's place, speed, finished and last played, and the user's "Mark as book" and "Not a book";
     * never chapters (read again from the files).
     */
    BOOKS("books", 1),

    /** The book log (`book-plays.db`, KJB 3.2): the time heard in books, its plays kept as the play log keeps its own. */
    BOOK_PLAYS("bookPlays", 1),

    /**
     * `downloads.json`: Settings > Downloads and the Downloads page's list, saved and not saved; never one waiting or
     * under way, which belongs to the run of the phone that made the backup. With Huddle's answers to "Is this the song?".
     */
    DOWNLOADS("downloads", 1),
    ;

    /** Its file in the zip. */
    val file: String get() = "$key.json"

    /** Whether it may come in parts ([partFile]): the play log and the book log, which grow as long as KJB is used. */
    val inParts: Boolean get() = this == PLAYS || this == BOOK_PLAYS

    /** The file of its part [part] (from 2) in the zip, gzipped ([BackupBundle.PART_BYTES]). */
    fun partFile(part: Int): String = "$key-$part.json.gz"
}

/** What the stores held when the backup was made; a store that could not be read is null, and its section is left out. */
data class BackupSnapshot(
    val playlists: PlaylistsState? = null,
    val queues: QueueBook? = null,
    val plays: List<LoggedPlay>? = null,
    val songState: SongState? = null,
    val equalizer: EqProfiles? = null,
    val ledger: LedgerState? = null,
    val settings: Settings? = null,
    /** Repeat, kept with the queue playing (`playback.json`). */
    val repeat: Repeat? = null,
    /** The AI lyrics switch, kept with the settings. */
    val aiLyrics: Boolean? = null,
    val tones: TonesState? = null,
    val duplicates: DuplicateChoices? = null,
    val coversTags: CoversTagsMemory? = null,
    val keptApart: Set<NamePair>? = null,
    val searches: List<String>? = null,
    val books: BookState? = null,
    /** The interaction log, kept with the plays; null when it could not be read. */
    val interactions: List<Interaction>? = null,
    val bookPlays: List<LoggedPlay>? = null,
    /**
     * Huddle's friends, keys and history (huddle/HuddleStore.kt, HuddleBackup): sealed with the user's backup passphrase,
     * plain without one; null when its history could not be read.
     */
    val huddle: String? = null,
    val downloads: DownloadsMemory? = null,
    /** What KJB calls some queues itself: a picked queue called so is written as one never renamed. */
    val labels: List<String> = emptyList(),
    /** What KJB calls a queue after anyone, `%1$s` in their place: so with the time it started after it, whoever it is. */
    val made: List<String> = emptyList(),
) {
    /** What each store gave, null for one that could not be read. */
    val stores: List<Any?>
        get() = listOf(
            playlists, queues, plays, songState, equalizer, ledger, settings, repeat, aiLyrics, tones, duplicates, coversTags, keptApart, searches, books,
            interactions, bookPlays, huddle, downloads,
        )
}

/**
 * A backup read and checked, before anything is written: each section this version can restore (null when the backup
 * has none), the songs they name, and what was skipped.
 */
data class BackupContents(
    /** When it was made, wall-clock millis. */
    val createdAt: Long,
    /** The KJB version that made it. */
    val appVersion: String,
    val songs: List<BackupSong> = emptyList(),
    val playlists: PlaylistsState? = null,
    /** The saved and recent queues, and the one playing ([QueueBook.currentId]) at its song and second. */
    val queues: QueueBook? = null,
    /** Repeat, with the queues; null in a backup from before it was kept. */
    val repeat: Repeat? = null,
    val plays: List<LoggedPlay>? = null,
    /** Places, bookmarks and own speeds, by song. */
    val bookmarks: List<BackupMarks>? = null,
    /** With the bookmarks: the speed of every other song, and the part repeating; null in a backup from before they were kept. */
    val usualSpeed: Speed? = null,
    val part: AbPart? = null,
    val equalizer: EqProfiles? = null,
    val lyrics: LedgerState? = null,
    val settings: Settings? = null,
    /**
     * The settings as the backup stores them, read again over the phone's own when restored ([SettingsJson.decode]'s
     * base), so what they do not carry stays as the phone has it; [settings] is the same read over the defaults.
     */
    val settingsStored: String? = null,
    /** With the settings: the AI lyrics switch; null in a backup from before it was kept. */
    val aiLyrics: Boolean? = null,
    /** With the settings: the names of the devices picked for Start when connected, to pick again on this phone. */
    val connectNames: List<String> = emptyList(),
    val tones: List<BackupTone>? = null,
    val duplicates: BackupDuplicates? = null,
    val covers: BackupCovers? = null,
    val names: Set<NamePair>? = null,
    val searches: List<String>? = null,
    /** The books by their ids on the phone that made it, their parts and the marked songs by path; no chapters. */
    val books: BookState? = null,
    /** The book log's plays, by path, as the plays are. */
    val bookPlays: List<LoggedPlay>? = null,
    /**
     * Huddle's part as the backup holds it, opened at the restore (huddle/HuddleStore.kt, HuddleBackup): with its
     * passphrase when sealed, as it is when plain; null for none.
     */
    val huddle: String? = null,
    /**
     * The manifest names a Huddle part this version left out ([huddle] null): a newer form, or one that is not what it
     * says. Its history, which `plays.db` holds with the plays, does not come back.
     */
    val huddleSkipped: Boolean = false,
    /** Sections a newer KJB wrote in a form this version cannot read: skipped, and the summary says so. */
    val tooNew: List<Section> = emptyList(),
    /** How many sections this version does not know at all (a newer KJB's): skipped. */
    val unknown: Int = 0,
    /** With the plays: the interaction log; none in a backup from before it was kept. */
    val interactions: List<Interaction> = emptyList(),
    /** Settings > Downloads and the downloads saved and not saved. */
    val downloads: DownloadsMemory? = null,
) {
    /** The sections it holds, in the summary's order. */
    val sections: List<Section> get() = Section.entries.filter(::has)

    fun has(section: Section): Boolean = when (section) {
        Section.PLAYLISTS -> playlists != null
        Section.QUEUES -> queues != null
        Section.PLAYS -> plays != null
        Section.BOOKMARKS -> bookmarks != null
        Section.EQUALIZER -> equalizer != null
        Section.LYRICS -> lyrics != null
        Section.SETTINGS -> settings != null
        Section.TONES -> tones != null
        Section.DUPLICATES -> duplicates != null
        Section.COVERS -> covers != null
        Section.NAMES -> names != null
        Section.SEARCHES -> searches != null
        Section.BOOKS -> books != null
        Section.BOOK_PLAYS -> bookPlays != null
        Section.DOWNLOADS -> downloads != null
    }
}

/** A picked file read as a backup: its contents, or why nothing in it can be restored. */
sealed interface BackupRead {
    data class Read(val contents: BackupContents) : BackupRead

    /** "Couldn't read this backup": nothing is restored. [why] is for the log. */
    data class Unreadable(val why: Why) : BackupRead

    enum class Why {
        /** Not a zip, or cut short, or damaged (an entry's CRC). */
        CORRUPT,

        /** No manifest, or one that is no backup's, or a section that is not what it says. */
        NOT_A_BACKUP,

        /** Bigger unpacked than [ZipLimits] allows: a zip bomb, or not KJB's. */
        TOO_BIG,

        /** Two entries of one name: which one counts would be a guess. */
        DUPLICATE,
    }
}

/**
 * The backup zip (spec "Backup and restore"; user feedback 2026-11-11, point 23: everything KJB knows but past Camps, so
 * a new phone shows the rest as the old one did): `manifest.json` (the format version, the KJB version and when it was made,
 * nothing about the phone, and each section with its version), `songs.json` (every song a section names, with its path
 * below the storage root, title, artist, album, length and size, so another phone can find it), then one JSON file per
 * [Section]: the stores' own stored forms where they name songs by path only, else the backup's own form
 * ([SectionJson]). Never in it: the songs and their `.lrc` files (they move with the Music folder), the AI models,
 * caches, Covers & tags' Undo copies, MediaStore ids, Bluetooth addresses and Start when connected's links, the
 * automatic backup's folder, the Camp log (a Camp's queue still in the queues goes with them).
 *
 * Format 2 added the paths below the root and sizes, the queue playing, Repeat, the speeds and the part repeating, the
 * AI switch, and the tones, Duplicates, Covers & tags, names kept apart and recent searches sections, all as new keys or
 * sections: format 1 backups read as before, and a format 1 KJB reads a format 2 backup's sections it knows. The queues
 * section keeps version 1: a format 1 KJB reads its Recent and Saved queues and leaves the one playing, as before. The
 * books and book log sections came later, sections only: a KJB without them skips them as ones it does not know. A long
 * play log came later still: the plays section in parts ([PART_BYTES] each), the first in `plays.json` as before with
 * the newest plays, the others gzipped beside it (`plays-2.json.gz`, ...) and their count in the manifest, so a KJB
 * without parts restores the newest plays and reads a zip no bigger than it can (each part is small in the zip), and
 * every play comes back here. The book log's section is in parts the same way. The Downloads section came later still, a
 * section only.
 *
 * Read as untrusted input: only the known entry names are kept, no entry name ever becomes a path, each entry and all of
 * them together are capped unpacked ([ZipLimits]), two entries of one name make it unreadable, and every section is
 * decoded and checked before a restore writes anything.
 */
object BackupBundle {
    const val FORMAT: Int = 2
    const val MANIFEST: String = "manifest.json"
    const val SONGS: String = "songs.json"
    const val SONGS_VERSION: Int = 1

    /**
     * Huddle's part (plan Q3.3), in every backup (user 2026-11-23): its friends, keys and history
     * (huddle/HuddleStore.kt, HuddleBackup), sealed on the phone with the user's backup passphrase when one is set, plain
     * without. Not a [Section]: it is opened at the restore, apart from the sections (with that passphrase when sealed),
     * and names no song. The manifest names it with its version; a KJB without Huddle neither reads nor keeps it. Version 2
     * holds Huddle's history too, and version 3 may be plain; a KJB of an older version leaves a newer one (one of version
     * 2 would ask for a passphrase a plain part has none of), this one reads them all.
     */
    const val HUDDLE: String = "huddle.json"
    const val HUDDLE_VERSION: Int = 3
    const val MIME_TYPE: String = "application/zip"

    /**
     * How much of the plays section, or of the book log's, one part holds, unpacked: half of what any KJB reads of one
     * entry ([ZipLimits.entryBytes]), so 3.1.1 and before read the first part, the newest plays.
     */
    const val PART_BYTES: Int = 16 * 1024 * 1024

    /** What the open dialog offers: zip files, as providers name them. */
    val MIME_TYPES: Array<String> = arrayOf(MIME_TYPE, "application/x-zip-compressed", "application/octet-stream")

    /** `KJB backup 2026-11-10.zip`. */
    fun fileName(date: LocalDate): String = "KJB backup $date.zip"

    // Writing

    /**
     * Writes the backup of [snapshot] to [output] and closes it: the manifest, the songs the sections name (their tags
     * from [library], the songs MediaStore lists), then each section a store could be read for.
     */
    fun write(snapshot: BackupSnapshot, library: List<Song>, appVersion: String, createdAt: Long, output: OutputStream, partBytes: Int = PART_BYTES) {
        val pathOf = library.mapNotNull { song -> song.ref.mediaStoreId?.let { it to song.path } }.toMap()
        // The play log and the book log in parts ([Section.inParts]): the first in the section's file, as before.
        val parts = buildMap {
            snapshot.plays?.let { put(Section.PLAYS, SectionJson.plays(it, snapshot.interactions, partBytes)) }
            snapshot.bookPlays?.let { put(Section.BOOK_PLAYS, SectionJson.plays(it, partBytes = partBytes)) }
        }
        val sections = buildList {
            snapshot.playlists?.let { add(Section.PLAYLISTS to PlaylistsJson.encode(bare(it))) }
            snapshot.queues?.let { add(Section.QUEUES to withKeys(QueuesJson.encode(bare(it, picked = snapshot.huddle?.let(HuddleBackup::locked) != false, snapshot.labels, snapshot.made)), REPEAT_KEY to snapshot.repeat?.name?.let(::JsonPrimitive))) }
            parts[Section.PLAYS]?.let { add(Section.PLAYS to it[0]) }
            snapshot.songState?.let { add(Section.BOOKMARKS to SectionJson.marks(it)) }
            snapshot.equalizer?.let { add(Section.EQUALIZER to EqProfilesJson.encode(it.copy(unknownProfiles = emptyMap()))) }
            snapshot.ledger?.let { add(Section.LYRICS to LedgerJson.encode(bare(it))) }
            snapshot.settings?.let { add(Section.SETTINGS to settings(it, snapshot.aiLyrics)) }
            snapshot.tones?.let { add(Section.TONES to SectionJson.tones(it)) }
            snapshot.duplicates?.let { add(Section.DUPLICATES to SectionJson.duplicates(it, pathOf::get)) }
            snapshot.coversTags?.let { add(Section.COVERS to SectionJson.covers(it)) }
            snapshot.keptApart?.let { add(Section.NAMES to SectionJson.names(it)) }
            snapshot.searches?.let { add(Section.SEARCHES to SectionJson.searches(it)) }
            snapshot.books?.let { add(Section.BOOKS to BooksJson.encode(bare(it))) }
            parts[Section.BOOK_PLAYS]?.let { add(Section.BOOK_PLAYS to it[0]) }
            snapshot.downloads?.let { add(Section.DOWNLOADS to DownloadsJson.encode(bare(it))) }
        }
        val byPath = library.associateBy { it.path }
        val songs = named(snapshot, pathOf::get).mapNotNull(byPath::get).map { song ->
            BackupSong(song.path, song.title, song.artist, song.album, song.durationMs, (song.folder + song.fileName).trimStart('/'), song.sizeBytes.takeIf { it > 0 })
        }
        ZipOutputStream(output).use { zip ->
            zip.put(MANIFEST, manifest(appVersion, createdAt, sections.map { it.first }, parts.mapValues { it.value.size }, huddle = snapshot.huddle != null))
            zip.put(SONGS, songs(songs))
            sections.forEach { (section, text) -> zip.put(section.file, text) }
            // The further parts, each made and gzipped as it is written.
            parts.forEach { (section, texts) ->
                (1 until texts.size).forEach { at ->
                    val gzipped = ByteArrayOutputStream().also { bytes -> GZIPOutputStream(bytes).use { it.write(texts[at].encodeToByteArray()) } }
                    zip.put(section.partFile(at + 1), gzipped.toByteArray())
                }
            }
            snapshot.huddle?.let { zip.put(HUDDLE, it) }
        }
    }

    private fun ZipOutputStream.put(name: String, text: String) = put(name, text.encodeToByteArray())

    private fun ZipOutputStream.put(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(bytes)
        closeEntry()
    }

    /** Every song path a section names, in order, each once; Duplicates' groups through [pathOf], their MediaStore ids. */
    private fun named(snapshot: BackupSnapshot, pathOf: (Long) -> String?): List<String> = buildList {
        snapshot.playlists?.let { state -> state.playlists.forEach { playlist -> playlist.songs.forEach { add(it.path) } }; state.favouriteSongs.forEach { add(it.path) } }
        snapshot.queues?.let { book -> book.queues.forEach { queue -> queue.items.forEach { add(it.song.path) } } }
        snapshot.plays?.forEach { add(it.song.path) }
        snapshot.interactions?.forEach { interaction -> interaction.target?.takeIf { it.kind == TargetKind.SONG }?.let { add(it.key) } }
        snapshot.songState?.let { state -> addAll(state.places.keys + state.bookmarks.keys + state.speeds.keys + listOfNotNull(state.part?.path)) }
        snapshot.ledger?.let { state -> addAll(bare(state).entries.keys) }
        snapshot.tones?.let { state -> state.tones.values.forEach { add(it.songPath) } }
        snapshot.duplicates?.let { choices -> (choices.notDuplicates + choices.reviewed).forEach { key -> key.split(',').mapNotNull { it.toLongOrNull()?.let(pathOf) }.forEach(::add) } }
        snapshot.coversTags?.let { memory -> memory.albums.forEach { album -> album.songs.forEach { add(it.path) } } }
        // Hidden songs, those left out of Insights and those held out of suggestions, so another phone finds them and keeps
        // them so.
        snapshot.settings?.let { settings ->
            (settings.library.hiddenSongs + settings.library.leftOutOfInsights).forEach { add(it.path) }
            (settings.suggestions.never + settings.suggestions.notNow).forEach { add(it.song.path) }
        }
        snapshot.books?.let { state -> state.books.values.forEach { entry -> addAll(entry.parts + listOfNotNull(entry.partPath)) }; addAll(state.marks.songs + state.marks.notSongs) }
        snapshot.bookPlays?.forEach { add(it.song.path) }
        snapshot.downloads?.let { memory ->
            memory.items.forEach { item -> (item.state as? DownloadState.Done)?.let { add(it.path) } }
            memory.answers.forEach { add(it.path) }
        }
    }.distinct()

    /** A song as a backup keeps it: by its path only, as a MediaStore id names a file on this phone alone. */
    private fun bare(ref: SongRef): SongRef = if (ref.mediaStoreId == null) ref else SongRef(ref.path)

    /** The playlists without ids, nor what only a newer version could read; with when each favourite became one. */
    private fun bare(state: PlaylistsState): PlaylistsState = PlaylistsState(
        playlists = state.playlists.map { playlist -> playlist.copy(songs = playlist.songs.map(::bare)) },
        favouriteSongs = state.favouriteSongs.map(::bare),
        favouriteCollections = state.favouriteCollections,
        favouriteAdded = state.favouriteAdded,
    )

    /** Every queue, the one playing at its song and second, without ids; [picked]: by [asPicked], and without [labels] and [made]. */
    private fun bare(book: QueueBook, picked: Boolean, labels: List<String>, made: List<String>): QueueBook = book.copy(
        queues = book.queues.map { queue -> (if (picked) unlabelled(asPicked(queue), labels, made) else queue).copy(items = queue.items.map { it.copy(song = bare(it.song)) }) },
    )

    /** [queue], a picked one called by one of [labels], alone or with the time it started, or by one of [made] with it, as one never renamed. */
    private fun unlabelled(queue: Queue, labels: List<String>, made: List<String>): Queue {
        val name = queue.name?.takeIf { queue.source.kind == SourceKind.PICKED } ?: return queue
        val kjbs = labels.any { name.startsWith(it, ignoreCase = true) && STARTED.matches(name.drop(it.length)) } ||
            made.any { Regex(it.split("%1\$s").joinToString(".+", transform = Regex::escape) + TIME, RegexOption.IGNORE_CASE).matches(name) }
        return if (kjbs) queue.copy(name = null) else queue
    }

    /** The books without the chapters read from their files: the phone they come back to reads them again. */
    private fun bare(state: BookState): BookState = state.copy(books = state.books.mapValues { (_, entry) -> entry.copy(chapters = null, chaptersStamp = null, chaptersLeftOut = 0) })

    /** The downloads saved and not saved: one waiting or under way belongs to the run of the phone it was asked on. */
    private fun bare(memory: DownloadsMemory): DownloadsMemory = memory.copy(items = memory.items.filterNot { it.active })

    /** The lyrics choices: no write cut short (its entry holds lyrics text), nor what only a newer version could read. */
    private fun bare(state: LedgerState): LedgerState = LedgerState(entries = state.entries.filterValues { it.status != LyricsStatus.WRITING })

    /**
     * The settings without Settings > Backup, and Start when connected's devices by their names only: Android links each
     * device to one phone (Companion Device Manager), so the user picks them again there. Hidden songs, those left out of
     * Insights and the songs held out of suggestions, without their ids. With the AI switch, when known.
     */
    private fun settings(settings: Settings, ai: Boolean?): String {
        val bare = settings.copy(
            backup = BackupSettings(),
            playback = settings.playback.copy(connectDevices = emptyList()),
            // Hidden songs, those left out and held ones by their paths only, as a MediaStore id names a file on this phone alone.
            library = settings.library.copy(hiddenSongs = settings.library.hiddenSongs.map(::bare), leftOutOfInsights = settings.library.leftOutOfInsights.map(::bare)),
            suggestions = settings.suggestions.copy(
                never = settings.suggestions.never.map { it.copy(song = bare(it.song)) },
                notNow = settings.suggestions.notNow.map { it.copy(song = bare(it.song)) },
            ),
        )
        return withKeys(
            SettingsJson.encode(bare),
            AI_KEY to ai?.let(::JsonPrimitive),
            CONNECT_KEY to JsonArray(settings.playback.connectDevices.map { JsonPrimitive(it.name) }),
        )
    }

    /** [text], a JSON object, with [extra] keys its store's form does not hold (those null left out). */
    private fun withKeys(text: String, vararg extra: Pair<String, JsonElement?>): String =
        JsonObject(checkNotNull(jsonObject(text)) + extra.mapNotNull { (key, value) -> value?.let { key to it } }).toString()

    /** The manifest; a section's parts counted when it has more than one ([parts]), and Huddle's part named when there is one. */
    private fun manifest(appVersion: String, createdAt: Long, sections: List<Section>, parts: Map<Section, Int>, huddle: Boolean): String = JsonObject(
        mapOf(
            FORMAT_KEY to JsonPrimitive(FORMAT),
            APP_VERSION_KEY to JsonPrimitive(appVersion),
            CREATED_AT_KEY to JsonPrimitive(createdAt),
            SectionJson.SONGS_KEY to version(SONGS_VERSION),
            SECTIONS_KEY to JsonObject(sections.associate { it.key to version(it.version, parts[it] ?: 1) }),
        ) + listOfNotNull((HUDDLE_KEY to version(HUDDLE_VERSION)).takeIf { huddle }),
    ).toString()

    private fun version(version: Int, parts: Int = 1): JsonObject = JsonObject(
        buildMap {
            put(VERSION_KEY, JsonPrimitive(version))
            if (parts > 1) put(PARTS_KEY, JsonPrimitive(parts))
        },
    )

    private fun songs(songs: List<BackupSong>): String = JsonObject(
        mapOf(
            SectionJson.SONGS_KEY to JsonArray(
                songs.map { song ->
                    JsonObject(
                        buildMap {
                            put(SectionJson.PATH_KEY, JsonPrimitive(song.path))
                            put(SectionJson.TITLE_KEY, JsonPrimitive(song.title))
                            song.artist?.let { put(SectionJson.ARTIST_KEY, JsonPrimitive(it)) }
                            song.album?.let { put(ALBUM_KEY, JsonPrimitive(it)) }
                            put(DURATION_KEY, JsonPrimitive(song.durationMs))
                            song.relativePath?.let { put(RELATIVE_PATH_KEY, JsonPrimitive(it)) }
                            song.sizeBytes?.let { put(SIZE_KEY, JsonPrimitive(it)) }
                        },
                    )
                },
            ),
        ),
    ).toString()

    // Reading

    /**
     * The backup in [input], read whole (and closed) before anything is restored. Only the manifest, the songs and the
     * sections are kept; every entry counts towards [limits] as it is unpacked, read or not. A section the manifest lists
     * must be there and read as what it says; one from a newer KJB ([Section.version]) or one this version does not know
     * is skipped. Unknown keys are ignored throughout, and items a store's own reading leaves out cost nothing else. The
     * play log's and the book log's parts after their first ([Section.inParts]) must be there too, each unpacked within
     * [ZipLimits.entryBytes] and all of them together within [ZipLimits.partsBytes], and read one at a time; a parts
     * count on another section is ignored, as a KJB without parts does.
     */
    fun read(input: InputStream, limits: ZipLimits = ZipLimits()): BackupRead {
        val files = when (val unzipped = unzip(input, limits)) {
            is Unzipped.Files -> unzipped.files
            is Unzipped.Refused -> return BackupRead.Unreadable(unzipped.why)
        }
        val notABackup = BackupRead.Unreadable(BackupRead.Why.NOT_A_BACKUP)
        val manifest = files[MANIFEST]?.let { jsonObject(it.decodeToString()) } ?: return notABackup
        if (manifest.int(FORMAT_KEY) == null) return notABackup
        val songsVersion = (manifest[SectionJson.SONGS_KEY] as? JsonObject)?.int(VERSION_KEY)
        val songs = when {
            songsVersion == null -> emptyList()
            songsVersion < 1 -> return notABackup
            // A newer form of the songs: what this version can read of it, or none (the songs are then not found).
            songsVersion > SONGS_VERSION -> files[SONGS]?.decodeToString()?.let(::songs).orEmpty()
            else -> songs(files[SONGS]?.decodeToString() ?: return notABackup) ?: return notABackup
        }
        val huddleRead = (manifest[HUDDLE_KEY] as? JsonObject)?.int(VERSION_KEY) in 1..HUDDLE_VERSION
        // Named in a form this version reads, it must be there, as a listed section must: a zip cut just before it reads whole.
        if (huddleRead && HUDDLE !in files) return notABackup
        // Opened only with its passphrase, at the restore: here only that it is what it says. One of another form is left out.
        val huddle = files[HUDDLE]?.decodeToString()?.takeIf { huddleRead && jsonObject(it) != null }
        var contents = BackupContents(
            createdAt = manifest.long(CREATED_AT_KEY) ?: 0,
            appVersion = manifest.text(APP_VERSION_KEY).orEmpty(),
            songs = songs,
            huddle = huddle,
            huddleSkipped = HUDDLE_KEY in manifest && huddle == null,
        )
        val tooNew = mutableListOf<Section>()
        var unknown = 0
        var partsLeft = limits.partsBytes
        (manifest[SECTIONS_KEY] as? JsonObject).orEmpty().forEach { (key, about) ->
            val section = Section.entries.firstOrNull { it.key == key }
            val version = (about as? JsonObject)?.int(VERSION_KEY)
            when {
                section == null -> unknown++
                version == null || version < 1 -> return notABackup
                version > section.version -> tooNew += section
                else -> contents = section(contents, section, files[section.file]?.decodeToString() ?: return notABackup) ?: return notABackup
            }
            // The play log's and the book log's further parts ([Section.inParts]), as far as this version reads the section.
            if (section == null || !section.inParts || version != section.version) return@forEach
            val parts = about.int(PARTS_KEY) ?: 1
            if (parts !in 1..limits.entries) return notABackup
            for (part in 2..parts) {
                val text = try {
                    unpacked(files[section.partFile(part)] ?: return notABackup, minOf(limits.entryBytes, partsLeft))
                } catch (_: IOException) {
                    return BackupRead.Unreadable(BackupRead.Why.CORRUPT)
                } ?: return BackupRead.Unreadable(BackupRead.Why.TOO_BIG)
                partsLeft -= text.size
                val more = SectionJson.plays(text.decodeToString()) ?: return notABackup
                // A later part holds older ones: they go first, the plays and the skips apart, as one part reads them.
                val (plays, skips) = (if (section == Section.PLAYS) contents.plays else contents.bookPlays).orEmpty().partition { !it.isShort }
                val (olderPlays, olderSkips) = more.plays.partition { !it.isShort }
                contents = if (section == Section.PLAYS) {
                    contents.copy(plays = olderPlays + plays + olderSkips + skips, interactions = more.interactions + contents.interactions)
                } else {
                    contents.copy(bookPlays = olderPlays + plays + olderSkips + skips)
                }
            }
        }
        return BackupRead.Read(contents.copy(tooNew = tooNew.sorted(), unknown = unknown))
    }

    /** A part [packed] in its gzip, unpacked; null past [limit] bytes. A damaged one throws an IOException. */
    private fun unpacked(packed: ByteArray, limit: Long): ByteArray? {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        GZIPInputStream(packed.inputStream()).use { gzip ->
            while (true) {
                val read = gzip.read(buffer)
                if (read < 0) break
                if (bytes.size() + read > limit) return null
                bytes.write(buffer, 0, read)
            }
        }
        return bytes.toByteArray()
    }

    /** [contents] with [section] read from [text]; null when it is not what it says. */
    private fun section(contents: BackupContents, section: Section, text: String): BackupContents? = when (section) {
        Section.PLAYLISTS -> PlaylistsJson.decode(text)?.let { contents.copy(playlists = bare(it)) }
        Section.QUEUES -> QueuesJson.decode(text)?.let { book ->
            contents.copy(queues = book, repeat = jsonObject(text)?.text(REPEAT_KEY)?.let { name -> Repeat.entries.firstOrNull { it.name == name } })
        }
        Section.PLAYS -> SectionJson.plays(text)?.let { contents.copy(plays = it.plays, interactions = it.interactions) }
        Section.BOOKMARKS -> SectionJson.marks(text)?.let { contents.copy(bookmarks = it.marks, usualSpeed = it.usual, part = it.part) }
        Section.EQUALIZER -> EqProfilesJson.decode(text)?.let { contents.copy(equalizer = it.copy(unknownProfiles = emptyMap())) }
        Section.LYRICS -> ledger(text)?.let { contents.copy(lyrics = bare(it)) }
        Section.SETTINGS -> SettingsJson.decode(text)?.let { settings ->
            val root = jsonObject(text)
            // A format 1 backup kept the devices with this phone's links: their names only.
            val names = (root?.get(CONNECT_KEY) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { name -> name.isString }?.content?.trim()?.takeIf(String::isNotEmpty) }
                ?: settings.playback.connectDevices.map { it.name }
            contents.copy(
                settings = settings.copy(backup = BackupSettings(), playback = settings.playback.copy(connectDevices = emptyList())),
                settingsStored = text,
                aiLyrics = root?.flag(AI_KEY),
                connectNames = names.distinct(),
            )
        }
        Section.TONES -> SectionJson.tones(text)?.let { contents.copy(tones = it) }
        Section.DUPLICATES -> SectionJson.duplicates(text)?.let { contents.copy(duplicates = it) }
        Section.COVERS -> SectionJson.covers(text)?.let { contents.copy(covers = it) }
        Section.NAMES -> SectionJson.names(text)?.let { contents.copy(names = it) }
        Section.SEARCHES -> SectionJson.searches(text)?.let { contents.copy(searches = it) }
        Section.BOOKS -> BooksJson.decode(text)?.let { contents.copy(books = bare(it)) }
        Section.BOOK_PLAYS -> SectionJson.plays(text)?.let { contents.copy(bookPlays = it.plays) }
        Section.DOWNLOADS -> DownloadsJson.decode(text)?.let { contents.copy(downloads = bare(it)) }
    }

    private fun ledger(text: String): LedgerState? = try {
        LedgerJson.decode(text)
    } catch (_: SerializationException) {
        null
    }

    /** The songs, each read on its own: one without a path, a title or a length is left out; the path below the root and the size may be missing. */
    private fun songs(text: String): List<BackupSong>? = (jsonObject(text)?.get(SectionJson.SONGS_KEY) as? JsonArray)?.mapNotNull { element ->
        val song = element as? JsonObject ?: return@mapNotNull null
        BackupSong(
            path = song.text(SectionJson.PATH_KEY)?.takeIf(String::isNotEmpty) ?: return@mapNotNull null,
            title = song.text(SectionJson.TITLE_KEY) ?: return@mapNotNull null,
            artist = song.text(SectionJson.ARTIST_KEY),
            album = song.text(ALBUM_KEY),
            durationMs = song.long(DURATION_KEY)?.takeIf { it >= 0 } ?: return@mapNotNull null,
            relativePath = song.text(RELATIVE_PATH_KEY)?.trim('/')?.takeIf(String::isNotEmpty),
            sizeBytes = song.long(SIZE_KEY)?.takeIf { it > 0 },
        )
    }?.distinctBy { it.path }

    private sealed interface Unzipped {
        data class Files(val files: Map<String, ByteArray>) : Unzipped

        data class Refused(val why: BackupRead.Why) : Unzipped
    }

    /**
     * Every entry of [input] unpacked, counted against [limits] as it goes; only [KEPT] names are kept, in memory, and
     * no name ever becomes a path. A damaged or cut zip is [BackupRead.Why.CORRUPT]: the entries' CRCs are checked, and a
     * cut that loses an entry leaves a section the manifest lists missing.
     */
    private fun unzip(input: InputStream, limits: ZipLimits): Unzipped {
        val kept = mutableMapOf<String, ByteArray>()
        val seen = mutableSetOf<String>()
        var total = 0L
        val buffer = ByteArray(BUFFER)
        return try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (seen.size == limits.entries) return Unzipped.Refused(BackupRead.Why.TOO_BIG)
                    if (!seen.add(entry.name)) return Unzipped.Refused(BackupRead.Why.DUPLICATE)
                    val bytes = if (entry.name in KEPT) ByteArrayOutputStream() else null
                    var size = 0L
                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        size += read
                        total += read
                        if (size > limits.entryBytes || total > limits.totalBytes) return Unzipped.Refused(BackupRead.Why.TOO_BIG)
                        bytes?.write(buffer, 0, read)
                    }
                    bytes?.let { kept[entry.name] = it.toByteArray() }
                }
            }
            Unzipped.Files(kept)
        } catch (_: IOException) {
            // A ZipException (a bad CRC, a bad entry name on Android), or an EOFException: cut short.
            Unzipped.Refused(BackupRead.Why.CORRUPT)
        } catch (_: IllegalArgumentException) {
            // An entry name that is not UTF-8.
            Unzipped.Refused(BackupRead.Why.CORRUPT)
        }
    }

    private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()

    private const val BUFFER: Int = 64 * 1024
    private const val FORMAT_KEY: String = "format"
    private const val APP_VERSION_KEY: String = "appVersion"
    private const val CREATED_AT_KEY: String = "createdAt"
    private const val SECTIONS_KEY: String = "sections"
    private const val HUDDLE_KEY: String = "huddle"
    private const val VERSION_KEY: String = "version"
    private const val PARTS_KEY: String = "parts"
    private const val ALBUM_KEY: String = "album"
    private const val DURATION_KEY: String = "durationMs"
    private const val RELATIVE_PATH_KEY: String = "relativePath"
    private const val SIZE_KEY: String = "sizeBytes"
    private const val REPEAT_KEY: String = "repeat"
    private const val AI_KEY: String = "aiLyrics"
    private const val CONNECT_KEY: String = "startWhenConnected"

    /** The time a queue started, as KJB puts it after a label in its name, in any clock, and a number when two read the same. */
    private const val TIME: String = """ · (\p{L}{1,3}[\s\u00a0\u202f]?)?\p{Nd}{1,2}[:.]\p{Nd}{2}([\s\u00a0\u202f]?\p{L}\.?){0,2}( \p{Nd}+)?"""
    private val STARTED = Regex("($TIME)?")

    /** The only entries read into memory: the parts of the sections in parts too, as many as a zip may hold entries. */
    private val KEPT: Set<String> = setOf(MANIFEST, SONGS, HUDDLE) + Section.entries.map { it.file } +
        Section.entries.filter { it.inParts }.flatMap { section -> (2..ZipLimits().entries).map(section::partFile) }
}
