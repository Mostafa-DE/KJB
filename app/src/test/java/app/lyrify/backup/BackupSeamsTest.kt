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
import app.lyrify.data.all
import app.lyrify.data.ledgerStore
import app.lyrify.data.startFresh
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
import app.lyrify.library.search.RecentSearchesFile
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

    // A store that starts over from a file it cannot read leaves its started-over note, which its own writes keep: only a
    // restore of its section or Start fresh takes it away. While it is there AppBackupStores reads the store as none and
    // rotation keeps every older backup (AutoBackups.rotates).

    @Test
    fun `playlists started over from a corrupt file leave a note that a stored playlist keeps`() = runBlocking {
        val file = File(folder.root, "playlists.json").apply { writeText("{ not playlists") }
        val files = folder.newFolder("files")
        val store = PlaylistsRepository(playlistsStore(file, files, scope, clock = { 1 }) {}, clock = { 1 }, newId = { "x" }, log = {})

        val note = StartedOver(files, PlaylistsSerializer.NOTE)

        assertEquals(PlaylistsState(), store.state.first())
        assertTrue(note.pending)
        assertTrue(store.put(Playlist("a", "Kitchen", listOf(bell), 1)))
        assertTrue(note.pending)
        assertTrue(files.listFiles().orEmpty().any { it.name.startsWith("playlists-corrupt-") })
    }

    // Settings, tones and Huddle read as their defaults while their file cannot be read at all (no note then, as the
    // copy and the note could not be made): readable says so, and AppBackupStores reads them as none. No file is read.

    @Test
    fun `settings that cannot be read are not read for a backup, and a missing file is`() = runBlocking {
        val noFolder = File(folder.root, "not-a-folder").apply { writeText("") }
        val file = File(folder.root, "settings.json").apply { writeText("{ not settings") }
        val store = SettingsRepository(settingsStore(file, noFolder, scope, clock = { 1 }) {}) {}
        val fresh = SettingsRepository(settingsStore(File(folder.root, "fresh.json"), noFolder, scope, clock = { 1 }) {}) {}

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
        val store = ToneListStore(tonesStore(file, noFolder, scope, clock = { 1 }) {}) {}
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
        val huddle = HuddleFiles(huddleStore(file, noFolder, scope, clock = { 1 }) {}) {}
        val fresh = HuddleFiles(huddleStore(File(folder.root, "fresh.json"), noFolder, scope, clock = { 1 }) {}) {}

        assertEquals(HuddleState(standIn = true), huddle.state.first())
        assertFalse(huddle.readable)
        assertEquals(HuddleState(), fresh.state.first())
        assertTrue(fresh.readable)
        assertEquals("{ not a huddle", file.readText())
    }


    @Test
    fun `settings started over from a corrupt file leave a note that a write keeps`() = runBlocking {
        val file = File(folder.root, "settings.json").apply { writeText("{ not settings") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, SettingsSerializer.NOTE)
        val store = SettingsRepository(settingsStore(file, files, scope, clock = { 1 }) {}) {}

        assertEquals(Settings(), store.settings.first())
        assertTrue(note.pending)
        assertTrue(store.update { it.copy(playerUi = it.playerUi.copy(showLyrics = false)) })
        assertTrue(note.pending)
    }

    @Test
    fun `queues started over from a corrupt file leave a note that a write keeps`() = runBlocking {
        val file = File(folder.root, "queues.json").apply { writeText("{ not queues") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, QueuesSerializer.NOTE)
        val queues = QueueFiles(queuesStore(file, files, scope, clock = { 1 }) {}, PlaceFile(File(folder.root, "playback.json")), Dispatchers.IO) {}

        assertEquals(QueueBook(), queues.load().first)
        assertTrue(note.pending)
        queues.saveBook(QueueBook(jumps = 1))
        assertTrue(note.pending)
    }

    @Test
    fun `tones started over from a corrupt file leave a note that a stored tone keeps`() = runBlocking {
        val file = File(folder.root, "tones.json").apply { writeText("{ not tones") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, TonesSerializer.NOTE)
        val store = ToneListStore(tonesStore(file, files, scope, clock = { 1 }) {}) {}

        assertEquals(TonesState(), store.state.first())
        assertTrue(note.pending)
        assertTrue(store.put(BackupFixtures.tone))
        assertTrue(note.pending)
    }

    @Test
    fun `a ledger started over from a corrupt file leaves a note that a stored entry keeps`() = runBlocking {
        val file = File(folder.root, "ledger.json").apply { writeText("{ not a ledger") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, LedgerSerializer.NOTE)
        val store = LedgerRepository(ledgerStore(file, files, scope, clock = { 1 }) {}) {}

        assertEquals(emptyMap<String, LedgerEntry>(), store.ledger.first().entries)
        assertTrue(note.pending)
        assertTrue(store.update { it.put(LedgerEntry(lantern.path, "Paper Lantern", "Kit Calloway", null, 201_000, LyricsStatus.NOT_FOUND, updatedAt = 1)) })
        assertTrue(note.pending)
    }

    @Test
    fun `books started over from a corrupt file leave a note that a write keeps`() = runBlocking {
        val file = File(folder.root, "books.json").apply { writeText("{ not books") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, BookStateSerializer.NOTE)
        val books = BookFiles(booksStore(file, files, scope, clock = { 1 }) {}, Dispatchers.IO) {}

        assertEquals(BookState(), books.load())
        assertTrue(note.pending)
        books.save(BookState().markSongs(listOf(lantern.path), on = true))
        assertTrue(note.pending)
    }

    @Test
    fun `song state started over from a corrupt file leaves a note that a write keeps`() = runBlocking {
        val file = File(folder.root, "song-state.json").apply { writeText("{ not a song state") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, SongStateSerializer.NOTE)
        val songs = SongStateFiles(songStateStore(file, files, scope, clock = { 1 }) {}, Dispatchers.IO) {}

        assertEquals(SongState(), songs.load())
        assertTrue(note.pending)
        songs.save(SongState(usual = Speed(1.25f)))
        assertTrue(note.pending)
    }

    @Test
    fun `huddle started over from a corrupt file leaves a note that a write keeps`() = runBlocking {
        val file = File(folder.root, "huddle.json").apply { writeText("{ not a huddle") }
        val files = folder.newFolder("files")
        val note = StartedOver(files, HuddleSerializer.NOTE)
        val huddle = HuddleFiles(huddleStore(file, files, scope, clock = { 1 }) {}) {}

        assertEquals(HuddleState(), huddle.state.first())
        assertTrue(note.pending)
        assertTrue(huddle.change { it.copy(name = "Juniper") })
        assertTrue(note.pending)
    }

    @Test
    fun `duplicate choices from a corrupt file leave a note and start over on disk, so Start fresh sticks`() = runBlocking {
        val file = File(folder.root, "duplicates.json").apply { writeText("{ not a memory") }
        val note = StartedOver(folder.root, DuplicatesStore.NOTE)
        val store = DuplicatesStore(file)

        assertEquals(DuplicatesMemory(), store.load())
        assertTrue(note.pending)
        // The note keeps the choices out of backups; the file holds the fresh start now.
        assertTrue(store.readable)
        // Start fresh, then the next start: the fresh file is read and no note comes back.
        assertTrue(StartedOver.startFresh(folder.root) { store.readable }.isEmpty())
        assertTrue(DuplicatesStore(file).also { it.load() }.readable)
        assertFalse(note.pending)
    }

    @Test
    fun `covers and tags from a corrupt file leave a note and start over on disk, so Start fresh sticks`() = runBlocking {
        val file = File(folder.root, "covers-tags.json").apply { writeText("{ not covers") }
        val note = StartedOver(folder.root, CoversTagsStore.NOTE)
        val store = CoversTagsStore(file)

        assertEquals(CoversTagsMemory(), store.load())
        assertTrue(note.pending)
        // Set aside, and a fresh file in its place: the note keeps covers and tags out of backups.
        assertEquals("{ not covers", File(folder.root, "covers-tags.json.unreadable").readText())
        assertTrue(store.readable)
        assertTrue(StartedOver.startFresh(folder.root) { store.readable }.isEmpty())
        val next = CoversTagsStore(file)
        // historySeen 0, not null (a file from before it was kept): History still rebuilds the Done rows from it.
        assertEquals(0L, next.load().historySeen)
        assertTrue(next.readable)
        assertFalse(note.pending)
    }

    @Test
    fun `a covers and tags file set aside with none in its place keeps them out only while its note is there`() {
        File(folder.root, "covers-tags.json.unreadable").writeText("{ not covers")
        val store = CoversTagsStore(File(folder.root, "covers-tags.json"))

        assertEquals(CoversTagsMemory(), store.load())
        assertTrue(store.readable)
        assertFalse(StartedOver(folder.root, CoversTagsStore.NOTE).pending)
    }

    @Test
    fun `Start fresh keeps the note of covers and tags whose fresh file could not be written`() = runBlocking {
        val file = File(folder.root, "covers-tags.json").apply { writeText("{ not covers") }
        val blocked = File(folder.root, "covers-tags.json.tmp").apply { mkdir() }
        val note = StartedOver(folder.root, CoversTagsStore.NOTE)
        val store = CoversTagsStore(file)

        assertEquals(CoversTagsMemory(), store.load())
        assertFalse(store.readable)
        // The note and the notice stay: Start fresh does not take covers and tags for read with no file to read.
        assertEquals(listOf(CoversTagsStore.NOTE), StartedOver.startFresh(folder.root) { store.readable }.map { it.store })
        assertTrue(note.pending)
        // Once the fresh file is written, Start fresh lets the note go.
        blocked.delete()
        assertTrue(store.save(CoversTagsMemory()))
        assertTrue(StartedOver.startFresh(folder.root) { store.readable }.isEmpty())
        assertFalse(note.pending)
    }

    @Test
    fun `names kept apart from a corrupt file leave a note and start over on disk, so Start fresh sticks`() = runBlocking {
        val file = File(folder.root, "same-names.json").apply { writeText("{ not pairs") }
        val note = StartedOver(folder.root, KeptApart.NOTE)
        val apart = KeptApart(file)

        assertEquals(emptySet<NamePair>(), apart.load())
        assertTrue(note.pending)
        assertTrue(apart.readable)
        assertTrue(StartedOver.startFresh(folder.root) { apart.readable }.isEmpty())
        assertTrue(KeptApart(file).also { it.load() }.readable)
        assertFalse(note.pending)
    }

    @Test
    fun `recent searches from a corrupt file leave a note and start over on disk, so Start fresh sticks`() = runBlocking {
        val file = File(folder.root, "recent-searches.json").apply { writeText("not searches") }
        val note = StartedOver(folder.root, RecentSearchesFile.NOTE)
        val store = RecentSearchesStore(file)

        assertEquals(emptyList<String>(), store.load())
        assertTrue(note.pending)
        assertTrue(store.readable)
        assertTrue(StartedOver.startFresh(folder.root) { store.readable }.isEmpty())
        assertTrue(RecentSearchesStore(file).also { it.load() }.readable)
        assertFalse(note.pending)
    }

    @Test
    fun `downloads from a corrupt file leave a note and start over on disk, so Start fresh sticks`() = runBlocking {
        val file = File(folder.root, "downloads.json").apply { writeText("not downloads") }
        val note = StartedOver(folder.root, DownloadsStore.NOTE)
        val store = DownloadsStore(file)

        assertEquals(DownloadsMemory(), store.load())
        assertTrue(note.pending)
        assertTrue(store.readable)
        assertTrue(StartedOver.startFresh(folder.root) { store.readable }.isEmpty())
        assertTrue(DownloadsStore(file).also { it.load() }.readable)
        assertFalse(note.pending)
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
    fun `start fresh finds every started-over note and clears them, and the stores' files stay`() {
        val files = folder.newFolder("files")
        val playlists = File(files, "playlists.json").apply { writeText("{}") }
        StartedOver(files, PlaylistsSerializer.NOTE).mark()
        StartedOver(files, "plays.db").mark()

        val notes = StartedOver.all(files)

        assertEquals(2, notes.size)
        assertTrue(notes.all { it.pending })
        notes.forEach { it.clear() }
        assertEquals(emptyList<StartedOver>(), StartedOver.all(files))
        assertFalse(StartedOver(files, PlaylistsSerializer.NOTE).pending)
        assertFalse(StartedOver(files, "plays.db").pending)
        assertEquals("{}", playlists.readText())
    }

    @Test
    fun `an empty playlists file takes a restore as well`() = runBlocking {
        val file = File(folder.root, "playlists.json")
        val store = PlaylistsRepository(playlistsStore(file, folder.newFolder("files"), scope, clock = { 1 }) {}, clock = { 1 }, newId = { "x" }) {}

        assertTrue(store.update { PlaylistsState(listOf(Playlist("b", "Road trip", listOf(lantern), 2))) })

        assertEquals(listOf("Road trip"), store.state.first().playlists.map { it.name })
    }
}
