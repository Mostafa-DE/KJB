package app.lyrify.backup

import app.lyrify.books.BookFiles
import app.lyrify.books.BookState
import app.lyrify.books.BookStateSerializer
import app.lyrify.books.booksStore
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerJson
import app.lyrify.data.LedgerRepository
import app.lyrify.data.LedgerSerializer
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.data.StartedOver
import app.lyrify.data.ledgerStore
import app.lyrify.downloads.DownloadsMemory
import app.lyrify.downloads.DownloadsStore
import app.lyrify.dupes.DuplicatesMemory
import app.lyrify.dupes.DuplicatesStore
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleSerializer
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.huddleStore
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistsJson
import app.lyrify.library.PlaylistsRepository
import app.lyrify.library.PlaylistsSerializer
import app.lyrify.library.PlaylistsState
import app.lyrify.library.playlistsStore
import app.lyrify.library.search.RecentSearchesStore
import app.lyrify.player.PlaceFile
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueFiles
import app.lyrify.player.QueuesSerializer
import app.lyrify.player.SongState
import app.lyrify.player.SongStateFiles
import app.lyrify.player.SongStateSerializer
import app.lyrify.player.Speed
import app.lyrify.player.queuesStore
import app.lyrify.player.songStateStore
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsRepository
import app.lyrify.settings.SettingsSerializer
import app.lyrify.settings.settingsStore
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.tags.CoversTagsMemory
import app.lyrify.tags.CoversTagsStore
import app.lyrify.tags.KeptApart
import app.lyrify.tags.NameKind
import app.lyrify.tags.NamePair
import app.lyrify.tones.ToneListStore
import app.lyrify.tones.TonesJson
import app.lyrify.tones.TonesSerializer
import app.lyrify.tones.TonesState
import app.lyrify.tones.tonesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The seams a backup and a restore use in each store, on the stores' real files: one write for a whole restore, and the
 * play log's export and import. (The real `plays.db` is checked on the phone, PlaysBackupDeviceTest.) Made-up names only.
 */
class BackupSeamsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @After
    fun stop() = scope.cancel()

    private val lantern = BackupFixtures.lantern.ref
    private val bell = BackupFixtures.bell.ref

    @Test
    fun `playlists take a whole restore in one write, stored in their file`() = runBlocking {
        val file = File(folder.root, "playlists.json")
        val store = PlaylistsRepository(playlistsStore(file, folder.newFolder("files"), scope, clock = { 1 }) {}, clock = { 1 }, newId = { "x" }) {}
        assertTrue(store.put(Playlist("a", "Kitchen", listOf(bell), 1)))

        assertTrue(store.update { it.put(Playlist("b", "Road trip", listOf(lantern), 2)).favourite(listOf(lantern), favourite = true) })

        val stored = checkNotNull(PlaylistsJson.decode(file.readText()))
        assertEquals(listOf("Kitchen", "Road trip"), stored.playlists.map { it.name })
        assertEquals(listOf(lantern), stored.favouriteSongs)
        assertEquals(stored, store.state.first())
    }

    @Test
    fun `the ledger takes a whole restore in one write, stored in its file`() = runBlocking {
        val file = File(folder.root, "ledger.json")
        val store = LedgerRepository(ledgerStore(file, folder.newFolder("files"), scope, clock = { 1 }) {}) {}
        val entry = LedgerEntry(lantern.path, "Paper Lantern", "Kit Calloway", null, 201_000, LyricsStatus.NOT_FOUND, updatedAt = 1)
        val other = entry.copy(path = bell.path, title = "Tide Bell")

        assertTrue(store.update { it.put(entry).put(other) })

        assertEquals(setOf(lantern.path, bell.path), LedgerJson.decode(file.readText()).entries.keys)
        assertEquals(entry, store.entry(lantern.path))
    }

    @Test
    fun `a ledger that cannot be read takes no restore, and its file stays as it was`() = runBlocking {
        val broken = "{ not a ledger"
        val file = File(folder.root, "ledger.json").apply { writeText(broken) }
        // Its copy cannot be kept aside, so the ledger cannot be read.
        val noFolder = File(folder.root, "not-a-folder").apply { writeText("") }
        val logs = mutableListOf<String>()
        val store = LedgerRepository(ledgerStore(file, noFolder, scope, clock = { 1 }) {}) { logs += it }

        assertFalse(store.update { LedgerState() })

        assertEquals(broken, file.readText())
        assertTrue(logs.toString(), logs.isNotEmpty() && logs.all { "ledger not written" in it })
    }

    @Test
    fun `playlists that cannot be read give a backup none, never empty ones, and their file stays as it was`() = runBlocking {
        val readable = PlaylistsRepository(playlistsStore(File(folder.root, "playlists.json"), folder.newFolder("files"), scope, clock = { 1 }) {}, clock = { 1 }, newId = { "x" }) {}
        assertTrue(readable.put(Playlist("a", "Kitchen", listOf(bell), 1)))
        assertEquals(listOf("Kitchen"), readable.stored()?.playlists?.map { it.name })

        val broken = "{ not playlists"
        val file = File(folder.root, "broken.json").apply { writeText(broken) }
        // Its copy cannot be kept aside, so the playlists cannot be read.
        val noFolder = File(folder.root, "not-a-folder").apply { writeText("") }
        val store = PlaylistsRepository(playlistsStore(file, noFolder, scope, clock = { 1 }) {}, clock = { 1 }, newId = { "x" }) {}

        assertNull(store.stored())
        assertEquals(broken, file.readText())
    }

    // A store that starts over from a file it cannot read is not read for a backup (null), until it writes its own
    // file, so an automatic backup is not kept and rotation never drops the backups that still hold it (AutoBackups.keeps).

    @Test
    fun `playlists started over from a corrupt file give a backup none, until a playlist is stored`() = runBlocking {
        val file = File(folder.root, "playlists.json").apply { writeText("{ not playlists") }
        val files = folder.newFolder("files")
        val store = PlaylistsRepository(playlistsStore(file, files, scope, clock = { 1 }) {}, clock = { 1 }, newId = { "x" }, log = {}, startedOver = StartedOver(files, PlaylistsSerializer.NOTE))

        assertNull(store.stored())
        // Another process: the file holds the empty playlists the store started over with (one DataStore per file here).
        val next = file.copyTo(File(folder.root, "next.json"))
        val again = PlaylistsRepository(playlistsStore(next, files, scope, clock = { 2 }) {}, clock = { 2 }, newId = { "y" }, log = {}, startedOver = StartedOver(files, PlaylistsSerializer.NOTE))
        assertNull(again.stored())
        assertTrue(again.put(Playlist("a", "Kitchen", listOf(bell), 1)))
        assertEquals(listOf("Kitchen"), again.stored()?.playlists?.map { it.name })
        // Emptied by the user later, with the copy still kept: read, as no playlists.
        assertTrue(again.delete("a"))
        assertEquals(PlaylistsState(), again.stored())
        assertTrue(files.listFiles().orEmpty().any { it.name.startsWith("playlists-corrupt-") })
    }

    // Settings, tones and Huddle read as their defaults while their file cannot be read at all (no note then, as the
    // copy and the note could not be made): readable says so, and AppBackupStores reads them as none. No file is read.

    @Test
    fun `settings that cannot be read are not read for a backup, and a missing file is`() = runBlocking {
        val noFolder = File(folder.root, "not-a-folder").apply { writeText("") }
        val file = File(folder.root, "settings.json").apply { writeText("{ not settings") }
        val store = SettingsRepository(settingsStore(file, noFolder, scope, clock = { 1 }) {}, StartedOver(noFolder, SettingsSerializer.NOTE)) {}
        val fresh = SettingsRepository(settingsStore(File(folder.root, "fresh.json"), noFolder, scope, clock = { 1 }) {}, null) {}

        assertEquals(Settings(), store.settings.first())
        assertFalse(store.readable)
        assertEquals(Settings(), fresh.settings.first())
        assertTrue(fresh.readable)
        assertEquals("{ not settings", file.readText())
    }

    @Test
    fun `tones that cannot be read are not read for a backup, and a missing file is`() = runBlocking {
        val noFolder = File(folder.root, "not-a-folder").apply { writeText("") }
        val file = File(folder.root, "tones.json").apply { writeText("{ not tones") }
        val store = ToneListStore(tonesStore(file, noFolder, scope, clock = { 1 }) {}, StartedOver(noFolder, TonesSerializer.NOTE)) {}
        val fresh = ToneListStore(tonesStore(File(folder.root, "fresh.json"), noFolder, scope, clock = { 1 }) {}) {}

        assertEquals(TonesState(), store.state.first())
        assertFalse(store.readable)
        assertEquals(TonesState(), fresh.state.first())
        assertTrue(fresh.readable)
        assertEquals("{ not tones", file.readText())
    }

    @Test
    fun `huddle that cannot be read is not read for a backup, and a missing file is`() = runBlocking {
        val noFolder = File(folder.root, "not-a-folder").apply { writeText("") }
        val file = File(folder.root, "huddle.json").apply { writeText("{ not a huddle") }
        val huddle = HuddleFiles(huddleStore(file, noFolder, scope, clock = { 1 }) {}, StartedOver(noFolder, HuddleSerializer.NOTE)) {}
        val fresh = HuddleFiles(huddleStore(File(folder.root, "fresh.json"), noFolder, scope, clock = { 1 }) {}) {}

        assertEquals(HuddleState(), huddle.state.first())
        assertFalse(huddle.readable)
        assertEquals(HuddleState(), fresh.state.first())
        assertTrue(fresh.readable)
        assertEquals("{ not a huddle", file.readText())
    }

    // The other stores that start over keep the same note (StartedOver): made when the file is set aside, gone at the
    // store's first write; while it is there AppBackupStores reads the store as none.

    @Test
    fun `settings started over from a corrupt file leave a note, until they are written`() = runBlocking {
        val file = File(folder.root, "settings.json").apply { writeText("{ not settings") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, SettingsSerializer.NOTE)
        val store = SettingsRepository(settingsStore(file, files, scope, clock = { 1 }) {}, note) {}

        assertEquals(Settings(), store.settings.first())
        assertTrue(note.pending)
        assertTrue(store.update { it.copy(playerUi = it.playerUi.copy(showLyrics = false)) })
        assertFalse(note.pending)
    }

    @Test
    fun `queues started over from a corrupt file leave a note, until they are written`() = runBlocking {
        val file = File(folder.root, "queues.json").apply { writeText("{ not queues") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, QueuesSerializer.NOTE)
        val queues = QueueFiles(queuesStore(file, files, scope, clock = { 1 }) {}, PlaceFile(File(folder.root, "playback.json")), Dispatchers.IO, note) {}

        assertEquals(QueueBook(), queues.load().first)
        assertTrue(note.pending)
        queues.saveBook(QueueBook(jumps = 1))
        assertFalse(note.pending)
    }

    @Test
    fun `tones started over from a corrupt file leave a note, until a tone is stored`() = runBlocking {
        val file = File(folder.root, "tones.json").apply { writeText("{ not tones") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, TonesSerializer.NOTE)
        val store = ToneListStore(tonesStore(file, files, scope, clock = { 1 }) {}, note) {}

        assertEquals(TonesState(), store.state.first())
        assertTrue(note.pending)
        assertTrue(store.put(BackupFixtures.tone))
        assertFalse(note.pending)
    }

    @Test
    fun `a ledger started over from a corrupt file leaves a note, until an entry is stored`() = runBlocking {
        val file = File(folder.root, "ledger.json").apply { writeText("{ not a ledger") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, LedgerSerializer.NOTE)
        val store = LedgerRepository(ledgerStore(file, files, scope, clock = { 1 }) {}, note) {}

        assertEquals(emptyMap<String, LedgerEntry>(), store.ledger.first().entries)
        assertTrue(note.pending)
        assertTrue(store.update { it.put(LedgerEntry(lantern.path, "Paper Lantern", "Kit Calloway", null, 201_000, LyricsStatus.NOT_FOUND, updatedAt = 1)) })
        assertFalse(note.pending)
    }

    @Test
    fun `books started over from a corrupt file leave a note, until they are written`() = runBlocking {
        val file = File(folder.root, "books.json").apply { writeText("{ not books") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, BookStateSerializer.NOTE)
        val books = BookFiles(booksStore(file, files, scope, clock = { 1 }) {}, Dispatchers.IO, note) {}

        assertEquals(BookState(), books.load())
        assertTrue(note.pending)
        books.save(BookState().markSongs(listOf(lantern.path), on = true))
        assertFalse(note.pending)
    }

    @Test
    fun `song state started over from a corrupt file leaves a note, until it is written`() = runBlocking {
        val file = File(folder.root, "song-state.json").apply { writeText("{ not a song state") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, SongStateSerializer.NOTE)
        val songs = SongStateFiles(songStateStore(file, files, scope, clock = { 1 }) {}, Dispatchers.IO, note) {}

        assertEquals(SongState(), songs.load())
        assertTrue(note.pending)
        songs.save(SongState(usual = Speed(1.25f)))
        assertFalse(note.pending)
    }

    @Test
    fun `huddle started over from a corrupt file leaves a note, until it is written`() = runBlocking {
        val file = File(folder.root, "huddle.json").apply { writeText("{ not a huddle") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, HuddleSerializer.NOTE)
        val huddle = HuddleFiles(huddleStore(file, files, scope, clock = { 1 }) {}, note) {}

        assertEquals(HuddleState(), huddle.state.first())
        assertTrue(note.pending)
        assertTrue(huddle.change { it.copy(name = "Juniper") })
        assertFalse(note.pending)
    }

    @Test
    fun `duplicate choices from a corrupt file are not read for a backup, until the tab writes its own`() {
        val file = File(folder.root, "duplicates.json").apply { writeText("{ not a memory") }
        val store = DuplicatesStore(file)

        assertEquals(DuplicatesMemory(), store.load())
        assertFalse(store.readable)
        // Another process: the file is still the corrupt one.
        assertFalse(DuplicatesStore(file).also { it.load() }.readable)
        assertTrue(store.save(DuplicatesMemory()))
        assertTrue(store.readable)
        assertTrue(DuplicatesStore(File(folder.root, "none.json")).also { it.load() }.readable)
    }

    @Test
    fun `covers and tags from a corrupt file are not read for a backup, until they are written again`() {
        val file = File(folder.root, "covers-tags.json").apply { writeText("{ not covers") }
        val store = CoversTagsStore(file)

        assertEquals(CoversTagsMemory(), store.load())
        assertFalse(store.readable)
        // Another process: the corrupt file was set aside, none in its place.
        assertFalse(CoversTagsStore(file).also { it.load() }.readable)
        assertTrue(store.save(CoversTagsMemory()))
        assertTrue(CoversTagsStore(file).also { it.load() }.readable)
    }

    @Test
    fun `names kept apart from a corrupt file are not read for a backup, until a pair is stored`() = runBlocking {
        val file = File(folder.root, "same-names.json").apply { writeText("{ not pairs") }
        val apart = KeptApart(file)

        assertEquals(emptySet<NamePair>(), apart.load())
        assertFalse(apart.readable)
        assertTrue(apart.add(NamePair.of(NameKind.ARTIST, "Kit Calloway", "Kit Caloway")))
        assertTrue(apart.readable)
    }

    @Test
    fun `recent searches from a corrupt file are not read for a backup, until they are written again`() {
        val file = File(folder.root, "recent-searches.json").apply { writeText("not searches") }
        val store = RecentSearchesStore(file)

        assertEquals(emptyList<String>(), store.load())
        assertFalse(store.readable)
        assertTrue(store.save(listOf("tide")))
        assertTrue(store.readable)
    }

    @Test
    fun `downloads from a corrupt file are not read for a backup, until they are written again`() {
        val file = File(folder.root, "downloads.json").apply { writeText("not downloads") }
        val store = DownloadsStore(file)

        assertEquals(DownloadsMemory(), store.load())
        assertFalse(store.readable)
        assertTrue(store.save(DownloadsMemory()))
        assertTrue(store.readable)
    }

    @Test
    fun `the play log's made-up stand-in exports its plays, oldest first, and takes them back once`() = runBlocking {
        val first = LoggedPlay(lantern, 1_000, 90_000, counted = true)
        val second = LoggedPlay(bell, 500, 10_000, counted = false)
        val log = FakePlayLog(listOf(first, second))

        assertEquals(listOf(second, first), log.all())
        assertTrue(log.putAll(listOf(first, second, first.copy(heardMs = 120_000))))
        assertEquals(setOf(second, first.copy(heardMs = 120_000)), log.plays.toSet())
        log.failing = true
        assertEquals(null, log.all())
        assertFalse(log.putAll(listOf(first)))
    }

    @Test
    fun `tones take a whole restore in one write, stored in their file`() = runBlocking {
        val file = File(folder.root, "tones.json")
        val store = ToneListStore(tonesStore(file, folder.root, scope, { 0L }) {}) {}
        val tone = BackupFixtures.tone
        val other = tone.copy(id = 502, name = "Tide Bell (KJB)", fileName = "Tide Bell (KJB).m4a")

        assertTrue(store.putAll(listOf(tone, other)))

        assertEquals(setOf(501L, 502L), TonesJson.decode(file.readText()).tones.keys)
        assertEquals(setOf(501L, 502L), store.state.first().tones.keys)
    }

    @Test
    fun `an empty playlists file takes a restore as well`() = runBlocking {
        val file = File(folder.root, "playlists.json")
        val store = PlaylistsRepository(playlistsStore(file, folder.newFolder("files"), scope, clock = { 1 }) {}, clock = { 1 }, newId = { "x" }) {}

        assertTrue(store.update { PlaylistsState(listOf(Playlist("b", "Road trip", listOf(lantern), 2))) })

        assertEquals(listOf("Road trip"), store.state.first().playlists.map { it.name })
    }
}
