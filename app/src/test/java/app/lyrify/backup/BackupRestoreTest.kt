package app.lyrify.backup

import app.lyrify.audio.EqProfile
import app.lyrify.audio.EqProfiles
import app.lyrify.audio.EqSound
import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import app.lyrify.backup.BackupFixtures.RESTORED_AT
import app.lyrify.backup.BackupFixtures.T0
import app.lyrify.backup.BackupFixtures.bell
import app.lyrify.backup.BackupFixtures.contents
import app.lyrify.backup.BackupFixtures.archive
import app.lyrify.backup.BackupFixtures.keeperId
import app.lyrify.backup.BackupFixtures.keeperOne
import app.lyrify.backup.BackupFixtures.keeperTwo
import app.lyrify.backup.BackupFixtures.lantern
import app.lyrify.backup.BackupFixtures.newArchive
import app.lyrify.backup.BackupFixtures.newBell
import app.lyrify.backup.BackupFixtures.newKeeperOne
import app.lyrify.backup.BackupFixtures.newLantern
import app.lyrify.backup.BackupFixtures.newLibrary
import app.lyrify.backup.BackupFixtures.newWater
import app.lyrify.backup.BackupFixtures.water
import app.lyrify.books.BookEntry
import app.lyrify.books.BookMarks
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.BooksJson
import app.lyrify.books.Chapter
import app.lyrify.books.continueBook
import app.lyrify.books.folderBookId
import app.lyrify.books.openedAsBook
import app.lyrify.books.resumeAsBook
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.downloads.DownloadsMemory
import app.lyrify.library.CollectionKind
import app.lyrify.library.FavouriteCollection
import app.lyrify.library.Library
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongResolver
import app.lyrify.player.Repeat
import app.lyrify.tags.CoversTagsMemory
import app.lyrify.tags.FileMark
import app.lyrify.tones.TonesState
import app.lyrify.library.song
import app.lyrify.player.Bookmark
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.PlayerCore
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueStorage
import app.lyrify.player.SongState
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.withPlace
import app.lyrify.settings.BackupSettings
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.NavSettings
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A restore against the stores of a made-up phone: what replaces, what merges, a new phone's other paths, songs not
 * found, a second restore, and a section that fails. Made-up names only.
 */
class BackupRestoreTest {
    private var ids = 0
    private val newId = { "new${++ids}" }
    private val all = Section.entries.toSet()

    /** The songs' files on this phone, so Covers & tags can mark the albums it restores. */
    private val files = BackupFixtures.library.associate { it.path to FileMark(it.path, it.sizeBytes, T0) }

    private fun plan(library: List<Song> = BackupFixtures.library, contents: BackupContents = contents()) = RestorePlan(contents, library)

    private fun restore(stores: MemoryStores, library: List<Song> = BackupFixtures.library, chosen: Set<Section> = all): RestoreResult =
        runBlocking { plan(library).apply(chosen, stores, newId, now = RESTORED_AT) }

    // Each section on an empty phone

    @Test
    fun `on an empty phone every section comes back as it was`() {
        val stores = MemoryStores()

        val result = restore(stores)

        assertEquals(Section.entries to emptyList<Section>(), result.restored to result.failed)
        assertEquals(BackupFixtures.playlists, stores.playlists)
        // The queue playing is playing again, at its song and second.
        assertEquals(BackupFixtures.queues, stores.queues)
        assertEquals(Repeat.ALL, stores.repeat)

        assertEquals(BackupFixtures.plays.toSet(), stores.log.plays.toSet())
        assertEquals(mapOf(water.path to 600_000L), stores.songState.places)
        assertEquals(listOf(30_000L to "Chorus", 95_000L to ""), stores.songState.bookmarksOf(lantern.path).map { it.positionMs to it.note })
        assertEquals(BackupFixtures.equalizer, stores.equalizer)
        assertEquals(BackupFixtures.ledger.entries, stores.ledger.entries)
        assertEquals(BackupFixtures.settings.copy(backup = BackupSettings(), nav = NavSettings(setupDone = false)), stores.settings)
        assertEquals(BackupFixtures.songState, stores.songState)
        assertEquals(true, stores.aiLyrics)
        assertEquals(BackupFixtures.duplicates, stores.duplicates)
        assertEquals(BackupFixtures.keptApart, stores.keptApart)
        assertEquals(BackupFixtures.searches, stores.searches)
        assertEquals(BackupFixtures.booksKept, stores.books)
    }

    // Replace and merge

    @Test
    fun `settings and the equalizer replace what is there, but the phone keeps its own backup folder and setup`() {
        val folder = BackupSettings(automatic = true, folderUri = "content://com.android.externalstorage.documents/tree/primary%3AKJB")
        val mine = Settings(playback = PlaybackSettings(countPlayAfterPercent = 30), library = LibrarySettings(showFileNames = true), backup = folder, nav = NavSettings(setupDone = true))
        val car = EqProfiles(profiles = mapOf(OutputKey(OutputKind.CAR) to EqProfile(EqSound(enabled = true))))
        val stores = MemoryStores(settings = mine, equalizer = car)

        restore(stores, chosen = setOf(Section.SETTINGS, Section.EQUALIZER))

        assertEquals(BackupFixtures.settings.copy(backup = folder, nav = NavSettings(setupDone = true)), stores.settings)
        assertEquals(BackupFixtures.equalizer, stores.equalizer)
    }

    @Test
    fun `a restore brings back which of Settings' sections were open and which closed`() {
        val sections = mapOf(SettingsSection.LYRICS to true, SettingsSection.ABOUT to false)
        val backup = BackupFixtures.contents(BackupFixtures.zip(BackupFixtures.snapshot.copy(settings = BackupFixtures.settings.copy(nav = NavSettings(settingsSections = sections)))))
        val fresh = MemoryStores(settings = Settings())

        runBlocking { plan(contents = backup).apply(setOf(Section.SETTINGS), fresh, newId) }

        assertEquals(sections, fresh.settings.nav.settingsSections)
    }

    @Test
    fun `a restore keeps the phone's own tour, What's new and notifications state, so a new phone sees the tour once`() {
        val seen = BackupFixtures.settings.copy(nav = NavSettings(setupDone = true, tourSeen = true, notificationsDenied = true, notificationDenials = 2))
        val backup = BackupFixtures.contents(BackupFixtures.zip(BackupFixtures.snapshot.copy(settings = seen)))
        val fresh = MemoryStores(settings = Settings())
        val toured = MemoryStores(settings = Settings(nav = NavSettings(tourSeen = true, whatsNewSeen = 19, notificationsDenied = true, notificationDenials = 1)))

        runBlocking { plan(contents = backup).apply(setOf(Section.SETTINGS), fresh, newId) }
        restore(toured, chosen = setOf(Section.SETTINGS))

        assertEquals(NavSettings(), fresh.settings.nav)
        assertEquals(NavSettings(setupDone = false, tourSeen = true, whatsNewSeen = 19, notificationsDenied = true, notificationDenials = 1), toured.settings.nav)
    }

    @Test
    fun `playlists, queues, plays, bookmarks and lyrics choices are added to what is there`() {
        val other = song("Music/Salt Road/01 Salt Road.mp3", title = "Salt Road", artist = "Mira Solen", durationMs = 199_000, id = 14)
        val library = BackupFixtures.library + other
        val mix = Playlist("mine", "Kitchen", listOf(other.ref), createdAt = T0 - 5)
        val queue = Queue("q1", QueueSource(SourceKind.SONGS, "songs", "Songs"), listOf(QueueItem(1, other.ref, 0)), updatedAt = T0)
        val myPlay = LoggedPlay(other.ref, T0 - 1_000, 100_000, counted = true)
        val myMark = Bookmark(7, 10_000, "Intro")
        val myEntry = LedgerEntry(other.path, "Salt Road", "Mira Solen", null, 199_000, LyricsStatus.SYNCED, updatedAt = T0)
        val stores = MemoryStores(
            playlists = PlaylistsState(listOf(mix), favouriteSongs = listOf(other.ref)),
            queues = QueueBook(listOf(queue), currentId = "q1", nextId = 2, nextUid = 2),
            log = FakePlayLog(listOf(myPlay)),
            songState = SongState(places = mapOf(other.path to 400_000L), bookmarks = mapOf(lantern.path to listOf(myMark)), nextBookmarkId = 8),
            ledger = LedgerState(entries = mapOf(other.path to myEntry)),
        )

        restore(stores, library)

        assertEquals(listOf("Kitchen", "Road trip", "Night drive"), stores.playlists.playlists.map { it.name })
        // The backup's favourites in its order, the phone's own after them.
        assertEquals(listOf(water.ref, lantern.ref, other.ref), stores.playlists.favouriteSongs)
        assertEquals("q1", stores.queues.currentId)
        assertEquals(4, stores.queues.queues.size)
        assertEquals((1L..6L).toList(), stores.queues.queues.flatMap { q -> q.items.map { it.uid } }.sorted())
        assertEquals(4, stores.queues.queues.map { it.id }.distinct().size)
        assertEquals((BackupFixtures.plays + myPlay).toSet(), stores.log.plays.toSet())
        assertEquals(mapOf(other.path to 400_000L, water.path to 600_000L), stores.songState.places)
        assertEquals(listOf(10_000L, 30_000L, 95_000L), stores.songState.bookmarksOf(lantern.path).map { it.positionMs })
        assertEquals(3, stores.songState.bookmarksOf(lantern.path).map { it.id }.distinct().size)
        assertEquals(myEntry, stores.ledger.entries[other.path])
        assertEquals(4, stores.ledger.entries.size)
    }

    @Test
    fun `a suggestion the user placed in a queue comes back from a backup placed`() {
        val queues = BackupFixtures.queues.let { book ->
            book.copy(queues = book.queues.map { queue -> queue.copy(items = queue.items.map { if (it.uid == 2L) it.copy(suggested = Suggested.AUTOPLAY, placed = true) else it }) })
        }
        val stores = MemoryStores()

        runBlocking { RestorePlan(contents(BackupFixtures.zip(BackupFixtures.snapshot.copy(queues = queues))), BackupFixtures.library).apply(setOf(Section.QUEUES), stores, newId) }

        assertEquals(listOf(bell.path to Suggested.AUTOPLAY), stores.queues.queues.flatMap { it.items }.filter { it.placed }.map { it.song.path to it.suggested })
    }

    @Test
    fun `a custom order made by dragging goes in the backup and comes back in that order, a playlist's and Favourites'`() {
        // Road trip with Tide Bell dragged to the top, and Favourites with Paper Lantern above Low Water.
        val dragged = BackupFixtures.playlists.arrange("p1", listOf(bell.ref, lantern.ref, lantern.ref)).arrangeFavourites(listOf(lantern.ref, water.ref))
        val stores = MemoryStores()

        runBlocking { RestorePlan(contents(BackupFixtures.zip(BackupFixtures.snapshot.copy(playlists = dragged))), BackupFixtures.library).apply(setOf(Section.PLAYLISTS), stores, newId) }

        assertEquals(listOf(bell.ref, lantern.ref, lantern.ref), stores.playlists.playlist("p1")?.songs)
        assertEquals(listOf(lantern.ref, water.ref), stores.playlists.favouriteSongs)
    }

    @Test
    fun `on a phone that has the playlists and Favourites already, the backup's order comes back, songs only on the phone after it`() {
        // The phone moved its songs about since the backup, and added a song to Road trip and to Favourites.
        val other = song("Music/Salt Road/01 Salt Road.mp3", title = "Salt Road", artist = "Mira Solen", durationMs = 199_000, id = 14)
        val library = BackupFixtures.library + other
        val stores = MemoryStores(
            PlaylistsState(
                listOf(BackupFixtures.roadTrip.copy(songs = listOf(other.ref, lantern.ref, lantern.ref, bell.ref)), Playlist("p2", "Night drive", listOf(water.ref), createdAt = T0 + 1)),
                favouriteSongs = listOf(lantern.ref, other.ref, water.ref),
            ),
        )

        restore(stores, library, chosen = setOf(Section.PLAYLISTS))

        // Road trip: Paper Lantern, Tide Bell, Paper Lantern as in the backup, then Salt Road; no second Road trip.
        assertEquals(listOf("Road trip", "Night drive"), stores.playlists.playlists.map { it.name })
        assertEquals(listOf(lantern.ref, bell.ref, lantern.ref, other.ref), stores.playlists.playlist("p1")?.songs)
        // Favourites: Low Water, Paper Lantern as in the backup, then Salt Road.
        assertEquals(listOf(water.ref, lantern.ref, other.ref), stores.playlists.favouriteSongs)
    }

    @Test
    fun `a playlist with a name already there gets (restored), and the next one a number`() {
        val stores = MemoryStores(
            PlaylistsState(
                listOf(
                    Playlist("a", "Road trip", listOf(water.ref), createdAt = T0 - 2),
                    Playlist("b", "road trip (restored)", emptyList(), createdAt = T0 - 1),
                    Playlist("c", "Night drive", listOf(lantern.ref), createdAt = T0 - 1),
                ),
            ),
        )

        restore(stores, chosen = setOf(Section.PLAYLISTS))

        assertEquals(listOf("Road trip", "road trip (restored)", "Night drive", "Road trip (restored) (2)", "Night drive (restored)"), stores.playlists.playlists.map { it.name })
    }

    @Test
    fun `a lyrics choice the phone has already, the user's own above all, is never replaced`() {
        val mine = LedgerEntry(lantern.path, "Paper Lantern", "Kit Calloway", null, 201_000, LyricsStatus.EXISTING, updatedAt = T0 + 9, mine = true)
        val stores = MemoryStores(ledger = LedgerState(entries = mapOf(lantern.path to mine)))

        restore(stores, chosen = setOf(Section.LYRICS))

        assertEquals(mine, stores.ledger.entries[lantern.path])
        assertEquals(BackupFixtures.ledger.entries[bell.path], stores.ledger.entries[bell.path])
    }

    @Test
    fun `with Recent full, a restore keeps every saved queue, the phone's and the backup's`() {
        val source = QueueSource(SourceKind.SONGS, "songs", "Songs")
        val other = song("Music/Salt Road/01 Salt Road.mp3", title = "Salt Road", id = 14)
        // Recent full, the first queue holding the songs of the backup's saved queue, and a saved one.
        val full = QueueBook.MAX_RECENT
        val recent = (1..full).map { n -> Queue("q$n", source, listOf(QueueItem(n.toLong(), if (n == 1) water.ref else SongRef(VOLUME_PHONE + "Music/r$n.mp3"))), updatedAt = T0) }
        val mine = Queue("q${full + 1}", source, listOf(QueueItem(full + 1L, other.ref)), name = "Mine", updatedAt = T0)
        val stores = MemoryStores(queues = QueueBook(recent + mine, recent = recent.map { it.id }, saved = listOf(mine.id), nextId = full + 2L, nextUid = full + 2L))
        // The backup saves a queue of the songs of one of its recent queues.
        val backup = contents().let { it.copy(queues = it.queues!!.let { book -> book.copy(queues = book.queues + book.queue("q1")!!.copy(id = "q9", name = "Kept"), saved = book.saved + "q9") }) }

        runBlocking { plan(BackupFixtures.library + other, backup).apply(setOf(Section.QUEUES), stores, newId, now = RESTORED_AT) }

        val book = stores.queues
        assertEquals(recent.map { it.id }, book.recent)
        assertEquals(listOf("Mine", "Ferry songs", "Kept"), book.saved.map { book.queue(it)!!.name })
        assertEquals(listOf(listOf(other.ref), listOf(water.ref), listOf(lantern.ref, bell.ref)), book.saved.map { id -> book.queue(id)!!.items.map { it.song } })
    }

    @Test
    fun `Repeat comes back with the backup's queue playing, never over the queue the phone plays`() {
        val mine = Queue("q1", QueueSource(SourceKind.SONGS, "songs", "Songs"), listOf(QueueItem(1, water.ref, 0)), updatedAt = T0)
        val playing = MemoryStores(queues = QueueBook(listOf(mine), currentId = "q1", nextId = 2, nextUid = 2), repeat = Repeat.ONE)
        val empty = MemoryStores()

        restore(playing, chosen = setOf(Section.QUEUES))
        restore(empty, chosen = setOf(Section.QUEUES))

        assertEquals("q1", playing.queues.currentId)
        assertEquals(Repeat.ONE, playing.repeat)
        assertEquals(Repeat.ALL, empty.repeat)
    }

    @Test
    fun `a restore keeps the backup's pins on their queues, new ids and all, and drops a pin whose queue is not here`() {
        val pinned = contents().let { it.copy(queues = it.queues!!.copy(pinned = listOf("q2"))) }
        // An empty phone: the book as it was, pin and all.
        val fresh = MemoryStores()
        runBlocking { plan(contents = pinned).apply(setOf(Section.QUEUES), fresh, newId, now = RESTORED_AT) }
        assertEquals(listOf("q2"), fresh.queues.pinned)
        // The pinned queue's only song is not on this phone: the queue stays out, and so does its pin.
        val missing = MemoryStores()
        runBlocking { plan(BackupFixtures.library - water, pinned).apply(setOf(Section.QUEUES), missing, newId, now = RESTORED_AT) }
        assertEquals(emptyList<String>(), missing.queues.pinned)
        // A phone with a pinned queue of its own: the backup's comes in under a new id, pinned after it.
        val other = song("Music/Salt Road/01 Salt Road.mp3", title = "Salt Road", id = 14)
        val mine = Queue("q1", QueueSource(SourceKind.SONGS, "songs", "Songs"), listOf(QueueItem(1, other.ref)), name = "Mine", updatedAt = T0)
        val stores = MemoryStores(queues = QueueBook(listOf(mine), saved = listOf("q1"), pinned = listOf("q1"), nextId = 2, nextUid = 2))
        runBlocking { plan(BackupFixtures.library + other, pinned).apply(setOf(Section.QUEUES), stores, newId, now = RESTORED_AT) }
        val book = stores.queues
        assertEquals(listOf("Mine", "Ferry songs"), book.pinned.map { book.queue(it)!!.name })
        assertTrue(book.pinned.all { it in book.saved })
    }

    @Test
    fun `a restore adds the backup's recent queues only while Recent has room for their songs too`() {
        val source = QueueSource(SourceKind.SONGS, "songs", "Songs")
        fun shelf(id: String, name: String, from: Long) = Queue(id, source, (1..7_000).map { i -> QueueItem(from + i, SongRef(VOLUME_PHONE + "Music/$name $i.mp3")) }, updatedAt = T0)
        val now = QueueBook(listOf(shelf("q1", "Long Shelf", 0), shelf("q2", "Far Shelf", 10_000)), recent = listOf("q1", "q2"), nextId = 3, nextUid = 20_001)
        val small = Queue("q2", source, listOf(QueueItem(1, water.ref)), updatedAt = T0)
        val backup = QueueBook(listOf(shelf("q1", "Wide Shelf", 0), small), recent = listOf("q1", "q2"), nextId = 3, nextUid = 10_000)
        // 14,000 songs here, 7,000 more would pass 20,000: the backup's Recent stays out, the small queue after it too.
        assertEquals(listOf("q1", "q2"), RestorePlan.mergeQueues(now, backup).recent)
        // With room for it, a small one comes in.
        assertEquals(3, RestorePlan.mergeQueues(now, backup.copy(recent = listOf("q2"))).recent.size)
    }

    @Test
    fun `a saved queue with no name of its own is never taken for another with no name`() {
        val now = QueueBook(listOf(Queue("q1", QueueSource(SourceKind.SONGS, "songs", "Songs"), listOf(QueueItem(1, water.ref)), updatedAt = T0)), saved = listOf("q1"), nextId = 2, nextUid = 2)
        val artist = QueueSource(SourceKind.ARTIST, "artist:Mira Solen", "Mira Solen")
        val backup = QueueBook(listOf(Queue("q1", artist, listOf(QueueItem(1, water.ref), QueueItem(2, bell.ref)), updatedAt = T0)), saved = listOf("q1"), nextId = 2, nextUid = 3)

        val book = RestorePlan.mergeQueues(now, backup)

        assertEquals(listOf(listOf(water.ref), listOf(water.ref, bell.ref)), book.saved.map { id -> book.queue(id)!!.items.map { it.song } })
    }

    @Test
    fun `a recent queue is matched against a saved queue as the restore grows it`() {
        val source = QueueSource(SourceKind.ARTIST, "artist:Mira Solen", "Mira Solen")
        val now = QueueBook(listOf(Queue("q1", source, listOf(QueueItem(1, water.ref)), name = "Ferry songs", updatedAt = T0)), saved = listOf("q1"), nextId = 2, nextUid = 2)
        val both = listOf(QueueItem(1, water.ref), QueueItem(2, bell.ref))
        val backup = QueueBook(
            listOf(Queue("q1", source, both, name = "Ferry songs", updatedAt = T0), Queue("q2", source, both, updatedAt = T0), Queue("q3", source, listOf(QueueItem(3, water.ref)), updatedAt = T0)),
            recent = listOf("q2", "q3"),
            saved = listOf("q1"),
            nextId = 4,
            nextUid = 4,
        )

        val book = RestorePlan.mergeQueues(now, backup)

        // The saved queue holds both songs now: the recent one with both is there already, the one with Water's alone is not.
        assertEquals(listOf(listOf(water.ref, bell.ref)), book.saved.map { id -> book.queue(id)!!.items.map { it.song } })
        assertEquals(listOf(listOf(water.ref)), book.recent.map { id -> book.queue(id)!!.items.map { it.song } })
    }

    @Test
    fun `places past the cap are left out and counted, never pushing out the phone's own`() {
        val mine = (1..SongState.MAX_PLACES).associate { n -> "${VOLUME_PHONE}Music/p$n.mp3" to n * 1_000L }
        val stores = MemoryStores(songState = SongState(places = mine))

        val result = restore(stores, chosen = setOf(Section.BOOKMARKS))

        assertEquals(mine, stores.songState.places)
        assertEquals(1, result.placesLeftOut)
        assertEquals(2, stores.songState.bookmarksOf(lantern.path).size)
        assertEquals(0, result.bookmarksLeftOut)
    }

    @Test
    fun `bookmarks past a song's cap or the cap of all are left out and counted`() {
        val full = (1..SongState.MAX_BOOKMARKS_PER_SONG).map { Bookmark(it.toLong(), it * 1_000L, "Mine") }
        val perSong = MemoryStores(songState = SongState(bookmarks = mapOf(lantern.path to full), nextBookmarkId = 1_000))
        val all = (1..SongState.MAX_BOOKMARKS / SongState.MAX_BOOKMARKS_PER_SONG).associate { n -> "${VOLUME_PHONE}Music/b$n.mp3" to full }
        val everywhere = MemoryStores(songState = SongState(bookmarks = all, nextBookmarkId = 1_000))

        val one = restore(perSong, chosen = setOf(Section.BOOKMARKS))
        val two = restore(everywhere, chosen = setOf(Section.BOOKMARKS))

        assertEquals(full, perSong.songState.bookmarksOf(lantern.path))
        assertEquals(Triple(listOf(Section.BOOKMARKS), 0, 2), Triple(one.restored, one.placesLeftOut, one.bookmarksLeftOut))
        assertEquals(all, everywhere.songState.bookmarks)
        assertEquals(2, two.bookmarksLeftOut)
    }

    @Test
    fun `a bookmark is compared in the form the phone keeps it, so a second restore adds nothing`() {
        val loose = contents().copy(bookmarks = listOf(BackupMarks(lantern.path, null, listOf(BackupBookmark(30_500, " Chorus "), BackupBookmark(30_200, "Chorus")))))
        val stores = MemoryStores()

        repeat(2) { runBlocking { plan(contents = loose).apply(setOf(Section.BOOKMARKS), stores, newId) } }

        assertEquals(listOf(30_000L to "Chorus"), stores.songState.bookmarksOf(lantern.path).map { it.positionMs to it.note })
    }

    // Books

    @Test
    fun `books are added to the phone's own and counted, the phone's marks kept`() {
        val shelf = "${VOLUME_PHONE}Audiobooks/Quiet Shelf.m4b"
        val mine = BookEntry(shelf, "Quiet Shelf", "Ada Quill", listOf(shelf), BookPlace(0, 90_000), shelf, lastPlayedAt = T0 + 1)
        val stores = MemoryStores(books = BookState(mapOf(shelf to mine), BookMarks(notSongs = setOf(water.path))))

        val result = restore(stores, chosen = setOf(Section.BOOKS))

        assertEquals(listOf(Section.BOOKS), result.restored)
        assertEquals(2, result.counts[Section.BOOKS])
        assertEquals(BackupFixtures.booksKept.books + (shelf to mine), stores.books.books)
        // The phone said Low Water is no book, the backup that it is one: the phone's word stays.
        assertEquals(BookMarks(folders = setOf("Spoken/Ada Quill"), notSongs = setOf(water.path), notFolders = setOf("Music/Night Ferry")), stores.books.marks)
    }

    @Test
    fun `a book whose part playing is not on this phone starts again, never at that place in another file`() {
        val stores = MemoryStores()

        restore(stores, library = BackupFixtures.library - keeperTwo, chosen = setOf(Section.BOOKS))

        val keeper = stores.books.books.values.single { it.title == "Lantern Keeper" }
        assertEquals(listOf(keeperOne.path), keeper.parts)
        assertEquals(BookPlace(), keeper.place)
        assertEquals(null, keeper.partPath)
    }

    @Test
    fun `of a book on both, the one played last wins, with the phone's chapters, and a tie keeps the phone's`() {
        val backup = BackupFixtures.booksKept.books.getValue(archive.path)
        val chapters = listOf(Chapter(0, 36_000_000, "The Whole Archive"))
        val phone = backup.copy(place = BookPlace(0, 1_200_000), partPath = archive.path, speed = null, finished = false, chapters = chapters, chaptersStamp = "300000000:9")
        fun merged(phone: BookEntry, backup: BookEntry) = RestorePlan.mergeBooks(BookState(mapOf(phone.id to phone)), BookState(mapOf(backup.id to backup))).books.getValue(archive.path)

        // The backup's played later, or the phone's never: the backup's place, with the phone's chapters.
        assertEquals(backup.copy(chapters = chapters, chaptersStamp = "300000000:9"), merged(phone.copy(lastPlayedAt = T0 + 2), backup))
        assertEquals(backup.copy(chapters = chapters, chaptersStamp = "300000000:9"), merged(phone.copy(lastPlayedAt = null), backup))
        // The phone's was played after the backup's, at the same time, or the backup's never was: the phone's stays.
        assertEquals(phone.copy(lastPlayedAt = T0 + 9), merged(phone.copy(lastPlayedAt = T0 + 9), backup))
        assertEquals(phone.copy(lastPlayedAt = T0 + 7), merged(phone.copy(lastPlayedAt = T0 + 7), backup))
        assertEquals(phone.copy(lastPlayedAt = T0 + 2), merged(phone.copy(lastPlayedAt = T0 + 2), backup.copy(lastPlayedAt = null)))
    }

    @Test
    fun `of a book on both, the phone's count of chapters not shown stays with its chapters`() {
        val backup = BackupFixtures.booksKept.books.getValue(archive.path).copy(lastPlayedAt = T0 + 9)
        val phone = backup.copy(lastPlayedAt = T0 + 2, chapters = listOf(Chapter(0, 36_000_000, "The Whole Archive")), chaptersStamp = "300000000:9", chaptersLeftOut = 40)
        fun left(phone: BookEntry, backup: BookEntry) = RestorePlan.mergeBooks(BookState(mapOf(phone.id to phone)), BookState(mapOf(backup.id to backup))).books.getValue(archive.path).chaptersLeftOut

        assertEquals(40, left(phone, backup))
        // One a backup brought never pairs with the phone's chapters.
        assertEquals(40, left(phone, backup.copy(chaptersLeftOut = 7)))
        assertEquals(0, left(phone.copy(chaptersLeftOut = 0), backup.copy(chaptersLeftOut = 7)))
    }

    @Test
    fun `the phone's marks stay, the backup's are added for songs and folders the phone has no mark for either way`() {
        val note = "${VOLUME_PHONE}Music/Spoken/Note.mp3"
        val now = BookState(marks = BookMarks(songs = setOf(bell.path), folders = setOf("Music/Night Ferry"), notSongs = setOf(water.path), notFolders = setOf("Talks")))
        val restored = BookState(
            marks = BookMarks(songs = setOf(water.path, lantern.path), folders = setOf("Talks", "Spoken/Ada Quill"), notSongs = setOf(bell.path, note), notFolders = setOf("Music/Night Ferry", "Music/Rips")),
        )

        assertEquals(
            BookMarks(
                songs = setOf(bell.path, lantern.path),
                folders = setOf("Music/Night Ferry", "Spoken/Ada Quill"),
                notSongs = setOf(water.path, note),
                notFolders = setOf("Talks", "Music/Rips"),
            ),
            RestorePlan.mergeBooks(now, restored).marks,
        )
    }

    @Test
    fun `books past the cap are left out, those played longest ago first`() {
        val mine = (1..BookState.MAX_BOOKS).map { n -> "${VOLUME_PHONE}Books/b$n.m4b".let { BookEntry(it, "Book $n", null, listOf(it), lastPlayedAt = T0 + n) } }
        val now = BookState(mine.associateBy { it.id })

        val merged = RestorePlan.mergeBooks(now, BackupFixtures.booksKept)

        assertEquals(BookState.MAX_BOOKS, merged.books.size)
        // The backup's were played at T0 + 7 and T0 + 8: the phone's two oldest go.
        assertEquals(setOf(mine[0].id, mine[1].id), now.books.keys - merged.books.keys)
        assertTrue(archive.path in merged.books && keeperId in merged.books)
    }

    @Test
    fun `when the books can't be written they stay as they were and the part is named as failed`() {
        val mine = BookState(marks = BookMarks(notSongs = setOf(keeperOne.path)))
        val stores = MemoryStores(failing = mutableSetOf(Section.BOOKS), books = mine)

        val result = restore(stores)

        assertEquals(listOf(Section.BOOKS), result.failed)
        assertEquals(mine, stores.books)
    }

    // A backup of a phone whose clock ran ahead

    /** The Salt Archive 10 minutes in, not finished, last played [at]. */
    private fun archiveAt(at: Long) = BackupFixtures.booksKept.books.getValue(archive.path).copy(place = BookPlace(0, 600_000), partPath = archive.path, finished = false, lastPlayedAt = at)

    private val keeperKept = BackupFixtures.booksKept.books.getValue(keeperId)

    private fun backupOf(vararg books: BookEntry, queues: QueueBook? = null) =
        contents(BackupFixtures.zip(BackupSnapshot(queues = queues, books = BookState(books.associateBy { it.id }))))

    private val shelf = Library.of(BackupFixtures.library, Settings())
    private val archiveBook = checkNotNull(shelf.bookOf(archive.path))
    private val keeperBook = checkNotNull(shelf.bookOf(keeperOne.path))

    /** The Salt Archive's file opened from another app, left 5 minutes in [at]. */
    private fun openedAt(at: Long) = QueueBook().play(listOf(archive.ref), 0, QueueSource(SourceKind.OPENED, "opened", ""), now = 1).book.place(0, 300_000, at)

    /** [openedAt], in Recent. */
    private fun leftAt(at: Long) = openedAt(at).let { it.copy(currentId = null, recent = listOf(it.currentId!!)) }

    @Test
    fun `an Opened file queue left after the restore goes on at its own place, though the backup's book is stamped far ahead`() {
        val stores = MemoryStores()

        runBlocking { plan(contents = backupOf(archiveAt(FAR))).apply(setOf(Section.BOOKS), stores, newId, now = T0 + 100) }

        assertEquals(300_000L, openedAt(T0 + 200).openedAsBook(shelf, stores.books, { null }, now = T0 + 300)!!.book.current!!.positionMs)
    }

    @Test
    fun `Continue names the book played after the restore, not the backup's stamped far ahead`() {
        val stores = MemoryStores()

        runBlocking { plan(contents = backupOf(archiveAt(FAR), keeperKept)).apply(setOf(Section.BOOKS), stores, newId, now = T0 + 100) }

        assertEquals(keeperBook, continueBook(shelf.books, stores.books.withPlace(keeperBook, BookPlace(0, 5_000), now = T0 + 200)))
    }

    @Test
    fun `stamps after the restore come in from its time on, one apart and in their order, and those before it stay`() {
        val stores = MemoryStores()
        val shelfOf = listOf(FAR + 5, T0 + 100, T0 + 8, FAR).mapIndexed { i, at -> "${VOLUME_PHONE}Audiobooks/Quiet Shelf $i.m4b".let { BookEntry(it, "Quiet Shelf $i", parts = listOf(it), lastPlayedAt = at) } }
        val songs = shelfOf.map { song(it.id.removePrefix(VOLUME_PHONE), title = it.title) }

        val backup = contents(BackupFixtures.zip(BackupSnapshot(books = BookState(shelfOf.associateBy { it.id })), songs))
        runBlocking { RestorePlan(backup, songs).apply(setOf(Section.BOOKS), stores, newId, now = T0 + 100) }

        assertEquals(listOf(T0 + 102, T0 + 100, T0 + 8, T0 + 101), shelfOf.map { stores.books.books.getValue(it.id).lastPlayedAt })
    }

    @Test
    fun `a backup's book played before the restore keeps its time, so it wins over an older place here though another book ran ahead`() {
        val stores = MemoryStores(books = BookState(mapOf(archive.path to archiveAt(T0 + 40).copy(place = BookPlace(0, 60_000)))))

        runBlocking { plan(contents = backupOf(archiveAt(T0 + 50), keeperKept.copy(lastPlayedAt = FAR))).apply(setOf(Section.BOOKS), stores, newId, now = T0 + 100) }

        assertEquals(BookPlace(0, 600_000), stores.books.placeOf(archiveBook))
        assertEquals(T0 + 50, stores.books.entryOf(archiveBook)?.lastPlayedAt)
    }

    @Test
    fun `a restore with this phone's clock at the epoch keeps every played time, in its order, after a restart`() {
        val stores = MemoryStores()

        runBlocking { plan(contents = backupOf(archiveAt(T0 + 7), keeperKept)).apply(setOf(Section.BOOKS), stores, newId, now = 0) }

        // books.json takes a time of 0 or less for never played.
        val restarted = checkNotNull(BooksJson.decode(BooksJson.encode(stores.books)))
        assertEquals(listOf<Long?>(1, 2), listOf(archiveBook, keeperBook).map { restarted.entryOf(it)?.lastPlayedAt })
    }

    @Test
    fun `a restore goes by this phone's clock`() {
        val stores = MemoryStores()
        val before = System.currentTimeMillis()

        runBlocking { plan(contents = backupOf(archiveAt(FAR))).apply(setOf(Section.BOOKS), stores, newId) }

        val played = checkNotNull(stores.books.entryOf(archiveBook)?.lastPlayedAt)
        assertTrue("played at $played", played in before..System.currentTimeMillis())
    }

    @Test
    fun `of an Opened file queue and its book in one backup, both stamped far ahead, the one heard last is where it goes on`() {
        fun goesOn(book: Long, queue: Long): Long {
            val stores = MemoryStores()
            runBlocking { plan(contents = backupOf(archiveAt(book), queues = leftAt(queue))).apply(setOf(Section.QUEUES, Section.BOOKS), stores, newId, now = T0 + 100) }
            return stores.queues.resumeAsBook(stores.queues.recent.single(), shelf, stores.books, { null }, now = T0 + 200).book.current!!.positionMs
        }

        assertEquals(600_000L, goesOn(book = FAR + 10, queue = FAR))
        assertEquals(300_000L, goesOn(book = FAR, queue = FAR + 10))
    }

    @Test
    fun `with this phone's clock set back, the backup's later place of a book still comes in over the one here`() {
        val stores = MemoryStores(books = BookState(mapOf(archive.path to archiveAt(T0 + 500).copy(place = BookPlace(0, 60_000)))))

        runBlocking { plan(contents = backupOf(archiveAt(T0 + 900))).apply(setOf(Section.BOOKS), stores, newId, now = T0 - 1_000) }

        assertEquals(BookPlace(0, 600_000), stores.books.placeOf(archiveBook))
        assertEquals(T0 + 501, stores.books.entryOf(archiveBook)?.lastPlayedAt)
    }

    @Test
    fun `with this phone's clock set back, Continue names the backup's book over one played earlier here`() {
        val stores = MemoryStores(books = BookState(mapOf(keeperId to keeperKept.copy(lastPlayedAt = T0 + 500))))

        runBlocking { plan(contents = backupOf(archiveAt(T0 + 900))).apply(setOf(Section.BOOKS), stores, newId, now = T0 - 1_000) }

        assertEquals(archiveBook.title, continueBook(shelf.books, stores.books)?.title)
    }

    @Test
    fun `with this phone's clock set back, an Opened file queue left here goes on where the backup's book was heard later`() {
        val stores = MemoryStores(queues = leftAt(T0 + 500))

        runBlocking { plan(contents = backupOf(archiveAt(T0 + 900))).apply(setOf(Section.BOOKS), stores, newId, now = T0 - 1_000) }

        assertEquals(600_000L, stores.queues.resumeAsBook(stores.queues.recent.single(), shelf, stores.books, { null }, now = T0 - 900).book.current!!.positionMs)
    }

    @Test
    fun `on a phone with books of its own and a right clock, a stamp far ahead comes in at the restore's time`() {
        val stores = MemoryStores(books = BookState(mapOf(keeperId to keeperKept.copy(lastPlayedAt = T0 + 40))))

        runBlocking { plan(contents = backupOf(archiveAt(FAR))).apply(setOf(Section.BOOKS), stores, newId, now = T0 + 100) }

        assertEquals(T0 + 100, stores.books.entryOf(archiveBook)?.lastPlayedAt)
    }

    @Test
    fun `books restored alone come in one apart, though the backup's queue was played between them`() {
        val stores = MemoryStores()

        runBlocking { plan(contents = backupOf(keeperKept.copy(lastPlayedAt = FAR), archiveAt(FAR + 10), queues = leftAt(FAR + 5))).apply(setOf(Section.BOOKS), stores, newId, now = T0 + 100) }

        assertEquals(listOf<Long?>(T0 + 100, T0 + 101), listOf(keeperBook, archiveBook).map { stores.books.entryOf(it)?.lastPlayedAt })
    }

    @Test
    fun `the phone's own queues and books are read only when a chosen section has a stamp at or after the restore`() {
        fun read(contents: BackupContents, chosen: Set<Section>): List<String> {
            val read = mutableListOf<String>()
            val phone = MemoryStores(files = files)
            val stores = object : BackupStores by phone {
                override suspend fun queues(): QueueBook = phone.queues.also { read += "queues" }

                override suspend fun books(): BookState = phone.books.also { read += "books" }
            }
            assertEquals(contents.sections.filter { it in chosen }, runBlocking { plan(contents = contents).apply(chosen, stores, newId, now = RESTORED_AT) }.restored)
            return read
        }

        val ahead = contents().copy(queues = leftAt(FAR), books = BookState(mapOf(archive.path to archiveAt(FAR))))
        assertEquals("right stamps", emptyList<String>(), read(contents(), all))
        assertEquals("only Settings chosen", emptyList<String>(), read(ahead, setOf(Section.SETTINGS)))
        listOf(setOf(Section.QUEUES), setOf(Section.BOOKS), all).forEach { assertEquals("$it", listOf("queues", "books"), read(ahead, it)) }
    }

    /** [phone], whose own queues or books can't be read (or started over). */
    private fun unread(phone: MemoryStores, queues: Boolean, books: Boolean) = object : BackupStores by phone {
        override suspend fun queues(): QueueBook? = phone.queues.takeUnless { queues }

        override suspend fun books(): BookState? = phone.books.takeUnless { books }
    }

    @Test
    fun `where the phone's own queues and books cannot be read, every section comes back, a stamp far ahead at the restore's time`() {
        val phone = MemoryStores(files = files)
        val ahead = contents().copy(books = BookState(mapOf(archive.path to archiveAt(FAR))))

        val result = runBlocking { plan(contents = ahead).apply(all, unread(phone, queues = true, books = true), newId, now = RESTORED_AT) }

        assertEquals(ahead.sections to emptyList<Section>(), result.restored to result.failed)
        assertEquals(RESTORED_AT, phone.books.entryOf(archiveBook)?.lastPlayedAt)
    }

    @Test
    fun `where only one of the phone's queues and books can be read, a stamp far ahead comes in just after the latest of that one`() {
        val queues = MemoryStores(queues = leftAt(T0 + 500))
        val books = MemoryStores(books = BookState(mapOf(keeperId to keeperKept.copy(lastPlayedAt = T0 + 500))))

        listOf(queues to unread(queues, queues = false, books = true), books to unread(books, queues = true, books = false)).forEach { (phone, stores) ->
            runBlocking { plan(contents = backupOf(archiveAt(FAR))).apply(setOf(Section.BOOKS), stores, newId, now = T0 + 100) }
            assertEquals(T0 + 501, phone.books.entryOf(archiveBook)?.lastPlayedAt)
        }
    }

    /** The books come in again, at the second restore's time: over a listen, a mark or a speed set in between. */
    @Test
    fun `a backup stamped far ahead restored twice adds no second queue or book, and its books keep their order`() {
        val stores = MemoryStores()
        val twice = plan(contents = backupOf(archiveAt(FAR + 10), keeperKept.copy(lastPlayedAt = FAR), queues = leftAt(FAR + 5)))
        fun played() = listOf(keeperBook, archiveBook).map { stores.books.entryOf(it)?.lastPlayedAt }

        runBlocking { twice.apply(setOf(Section.QUEUES, Section.BOOKS), stores, newId, now = T0 + 100) }
        val queues = stores.queues
        assertEquals(listOf<Long?>(T0 + 100, T0 + 102), played())
        runBlocking { twice.apply(setOf(Section.QUEUES, Section.BOOKS), stores, newId, now = T0 + 200) }

        assertEquals(queues, stores.queues)
        assertEquals(setOf(keeperId, archive.path), stores.books.books.keys)
        assertEquals(listOf<Long?>(T0 + 200, T0 + 202), played())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the queue a restore plays again keeps the place this phone plays it to over a restart, though its backup is stamped far ahead`() = runTest {
        val stores = MemoryStores()
        val ahead = BackupFixtures.queues.copy(queues = BackupFixtures.queues.queues.map { it.copy(updatedAt = FAR) })
        plan(contents = backupOf(queues = ahead)).apply(setOf(Section.QUEUES), stores, newId, now = T0 + 100)
        var kept: PlaybackPlace? = null
        val files = object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = withPlace(stores.queues, kept) to Repeat.OFF

            override suspend fun saveBook(book: QueueBook): Boolean = stores.updateQueues { book }

            override suspend fun savePlace(place: PlaybackPlace) {
                kept = place
            }
        }

        val core = PlayerCore(files, backgroundScope, wall = { T0 + 200 })
        runCurrent()
        core.savePlace(core.book.value.current!!.current!!.uid, 90_000)
        runCurrent()
        val restarted = PlayerCore(files, backgroundScope, wall = { T0 + 300 })
        runCurrent()

        assertEquals(90_000L, restarted.book.value.current!!.positionMs)
    }

    // Twice

    @Test
    fun `restoring the same backup twice adds nothing the second time`() {
        val stores = MemoryStores()
        restore(stores)
        val once = listOf(stores.playlists, stores.queues, stores.log.plays.toSet(), stores.songState, stores.ledger, stores.settings, stores.equalizer, stores.books)

        restore(stores)

        assertEquals(once, listOf(stores.playlists, stores.queues, stores.log.plays.toSet(), stores.songState, stores.ledger, stores.settings, stores.equalizer, stores.books))
        assertEquals(BackupFixtures.plays.size, stores.log.plays.size)
    }

    @Test
    fun `a second restore once more songs are found adds them to what the first one made, never a second copy`() {
        // The phone's own Road trip, so the backup's comes back as Road trip (restored); a saved queue of two songs.
        val stores = MemoryStores(PlaylistsState(listOf(Playlist("mine", "Road trip", listOf(water.ref), createdAt = T0 - 1))))
        val ferry = Queue("q2", QueueSource(SourceKind.ARTIST, "artist:Mira Solen", "Mira Solen"), listOf(QueueItem(3, water.ref, 0), QueueItem(6, bell.ref, 1)), name = "Ferry songs", updatedAt = T0 + 1)
        val queues = BackupFixtures.queues.copy(queues = BackupFixtures.queues.queues.map { if (it.id == "q2") ferry else it }, nextUid = 7)
        val backup = contents(BackupFixtures.zip(BackupFixtures.snapshot.copy(queues = queues)))
        val chosen = setOf(Section.PLAYLISTS, Section.QUEUES)
        // Tide Bell not found yet: the new phone was still reading its songs.
        runBlocking { RestorePlan(backup, BackupFixtures.library - bell).apply(chosen, stores, newId, now = RESTORED_AT) }
        assertEquals(listOf(lantern.ref, lantern.ref), stores.playlists.playlists.single { it.name == "Road trip (restored)" }.songs)

        runBlocking { RestorePlan(backup, BackupFixtures.library).apply(chosen, stores, newId, now = RESTORED_AT) }

        assertEquals(listOf("Road trip", "Road trip (restored)", "Night drive"), stores.playlists.playlists.map { it.name })
        assertEquals(listOf(lantern.ref, bell.ref, lantern.ref), stores.playlists.playlists[1].songs)
        assertEquals(1, stores.playlists.favouriteCollections.count { it.kind == CollectionKind.PLAYLIST })
        assertEquals(listOf(listOf(water.path, bell.path)), stores.queues.saved.mapNotNull(stores.queues::queue).map { queue -> queue.items.map { it.song.path } })
        val uids = stores.queues.queues.flatMap { queue -> queue.items.map { it.uid } }
        assertEquals(uids.size, uids.distinct().size)
    }

    // A new phone

    @Test
    fun `on a new phone songs are found by title, artist and length, under their new paths`() {
        val stores = MemoryStores()

        restore(stores, newLibrary)

        assertEquals(listOf(listOf(newLantern.ref, newBell.ref, newLantern.ref), listOf(newWater.ref)), stores.playlists.playlists.map { it.songs })
        assertEquals(listOf(newWater.ref, newLantern.ref), stores.playlists.favouriteSongs)
        assertEquals(setOf(newLantern.path, newBell.path), stores.log.plays.map { it.song.path }.toSet())
        assertEquals(mapOf(newWater.path to 600_000L), stores.songState.places)
        assertEquals(2, stores.songState.bookmarksOf(newLantern.path).size)
        assertEquals(setOf(newLantern.path, newBell.path, newWater.path), stores.ledger.entries.keys)
        assertEquals(newBell.path, stores.ledger.entries.getValue(newBell.path).path)
        assertEquals(setOf(newBell.path, newWater.path, newLantern.path), stores.queues.queues.flatMap { q -> q.items.map { it.song.path } }.toSet())
        assertEquals(setOf(newArchive.path, folderBookId(newKeeperOne.path.substringBeforeLast('/'), "Lantern Keeper")), stores.books.books.keys)
        assertEquals(setOf(newWater.path), stores.books.marks.songs)
        assertEquals(emptyList<MissingSong>(), plan(newLibrary).missing(all))
    }

    @Test
    fun `bookmarks restored where the song has a new path land on that song, known as the phone knows it, and follow it`() {
        val stores = MemoryStores()

        restore(stores, newLibrary, chosen = setOf(Section.BOOKMARKS))

        val state = stores.songState
        assertEquals(listOf(30_000L to "Chorus", 95_000L to ""), state.bookmarksOf(newLantern.path).map { it.positionMs to it.note })
        assertEquals(mapOf(newLantern.path to newLantern.ref.mediaStoreId, newWater.path to newWater.ref.mediaStoreId), state.ids)
        // Renamed in its folder later: found by its id hint, as queues and Favourites are, its bookmarks go with it.
        val renamed = BackupFixtures.moved(newLantern, "/storage/1A2B-3C4D/Songs/Paper Lantern (live).flac", newLantern.durationMs)
            .let { it.copy(ref = it.ref.copy(mediaStoreId = newLantern.ref.mediaStoreId)) }
        val after = state.refresh { ref -> SongResolver(listOf(renamed, newBell, newWater)).find(ref)?.ref }
        assertEquals(2, after.bookmarksOf(renamed.path).size)
    }

    @Test
    fun `songs not on the phone are listed, and left out of what they were in`() {
        val stores = MemoryStores()
        val library = BackupFixtures.library - water

        assertEquals(listOf(MissingSong(water.path, "Low Water", "Mira Solen")), plan(library).missing(all))
        assertEquals(emptyList<MissingSong>(), plan(library).missing(setOf(Section.SETTINGS, Section.EQUALIZER, Section.PLAYS)))

        restore(stores, library)

        assertEquals(listOf(emptyList<SongRef>()), stores.playlists.playlists.filter { it.name == "Night drive" }.map { it.songs })
        assertEquals(listOf(lantern.ref), stores.playlists.favouriteSongs)
        assertEquals(emptyMap<String, Long>(), stores.songState.places)
        assertFalse(water.path in stores.ledger.entries)
        assertFalse(stores.queues.queues.any { q -> q.items.any { it.song.path == water.path } })
        // The saved queue held only the missing song.
        assertEquals(emptyList<String>(), stores.queues.saved)
        assertEquals(BackupFixtures.booksKept.books, stores.books.books)
        assertEquals(emptySet<String>(), stores.books.marks.songs)
    }

    @Test
    fun `a song two songs of this phone could be is not guessed`() {
        val twin = song("Music/Copies/Low Water.mp3", title = "Low Water", artist = "Mira Solen", album = "Night Ferry", durationMs = 240_500)

        assertEquals(listOf(water.path), plan(newLibrary - newWater + moved(newWater) + twin).missing(setOf(Section.PLAYLISTS)).map { it.path })
    }

    private companion object {
        const val VOLUME_PHONE: String = "/storage/emulated/0/"

        /** The year 2100, as a phone with a wrong clock stamps. */
        const val FAR: Long = 4_102_444_800_000L
    }

    private fun moved(song: Song) = BackupFixtures.moved(song, "/storage/1A2B-3C4D/Other/Low Water.flac", 239_000)

    // Choices and failures

    @Test
    fun `sections not chosen are left as they were`() {
        val stores = MemoryStores()

        assertEquals(listOf(Section.PLAYS, Section.SETTINGS), restore(stores, chosen = setOf(Section.PLAYS, Section.SETTINGS)).restored)

        assertEquals(PlaylistsState(), stores.playlists)
        assertEquals(QueueBook(), stores.queues)
        assertEquals(SongState(), stores.songState)
        assertEquals(EqProfiles(), stores.equalizer)
        assertEquals(LedgerState(), stores.ledger)
        assertEquals(BookState(), stores.books)
        assertEquals(3, stores.log.plays.size)
    }

    @Test
    fun `a section that fails leaves its store as it was, the others are restored, and the result names it`() {
        val stores = MemoryStores(failing = mutableSetOf(Section.PLAYS, Section.QUEUES), files = files)

        val result = restore(stores)

        assertEquals(Section.entries - Section.QUEUES - Section.PLAYS, result.restored)
        assertEquals(listOf(Section.QUEUES, Section.PLAYS), result.failed)
        // Each section written, and only those, takes its store's started-over note away (AppBackupStores.restored).
        assertEquals(result.restored, stores.restored)
        assertEquals(QueueBook(), stores.queues)
        assertEquals(emptyList<LoggedPlay>(), stores.log.plays)
        assertEquals(2, stores.playlists.playlists.size)
        assertEquals(BackupFixtures.equalizer, stores.equalizer)
    }

    @Test
    fun `a section that brings none of its songs back keeps its note, so the backups that hold them stay`() {
        val stores = MemoryStores()
        // Playlists kept with none of their songs, and tones whose songs are gone, bring nothing back either.
        val songs = setOf(Section.PLAYLISTS, Section.QUEUES, Section.PLAYS, Section.LYRICS, Section.TONES, Section.BOOKS)

        // The card out, or the music not copied yet: none of the backup's songs is on this phone.
        val result = restore(stores, library = emptyList(), chosen = songs + Section.SETTINGS)

        assertEquals(songs + Section.SETTINGS, result.restored.toSet())
        assertEquals(listOf(Section.SETTINGS), stores.restored)
    }

    @Test
    fun `covers and duplicates keep their note until every album and group of them came back`() {
        val units = setOf(Section.DUPLICATES, Section.COVERS)
        val part = MemoryStores(files = files)

        // Paper Lantern not here: Harbour Glass and the pair it is in stay out, Night Ferry and the other group come back.
        val result = restore(part, library = BackupFixtures.library - lantern, chosen = units)

        assertEquals(units, result.restored.toSet())
        assertEquals(emptyList<Section>(), part.restored)
        // Every song here, but one no longer a file: its album stays out.
        val unmarked = MemoryStores(files = files - bell.path)
        restore(unmarked, chosen = units)
        assertEquals(listOf(Section.DUPLICATES), unmarked.restored)
        val whole = MemoryStores(files = files)
        restore(whole, chosen = units)
        assertEquals(units, whole.restored.toSet())
    }

    @Test
    fun `plays keep their note while Huddle's history, in the same file, did not come back with them`() {
        val stores = MemoryStores()
        val withHuddle = plan(contents = contents().copy(huddle = "sealed"))

        runBlocking { withHuddle.apply(setOf(Section.PLAYS), stores, newId, huddleBack = false) }
        assertEquals(emptyList<Section>(), stores.restored)
        runBlocking { withHuddle.apply(setOf(Section.PLAYS), stores, newId, huddleBack = true) }
        assertEquals(listOf(Section.PLAYS), stores.restored)
        // A backup with no Huddle has none to bring back.
        runBlocking { plan().apply(setOf(Section.PLAYS), stores, newId, huddleBack = false) }
        assertEquals(listOf(Section.PLAYS, Section.PLAYS), stores.restored)
    }

    @Test
    fun `a section a newer KJB wrote, or the backup lacks, is never restored`() {
        val stores = MemoryStores()
        val contents = contents().copy(plays = null, tooNew = listOf(Section.PLAYS), equalizer = null)

        val result = runBlocking { plan(contents = contents).apply(all, stores, newId, now = RESTORED_AT) }

        assertEquals(Section.entries - Section.PLAYS - Section.EQUALIZER, result.restored)
        assertEquals(emptyList<LoggedPlay>(), stores.log.plays)
    }

    @Test
    fun `a backup saved without a section restores what it has and leaves that store, and its note, on the phone as they are`() {
        // An automatic backup made while the playlists and the equalizer were left out (not read, or started over).
        val zip = BackupFixtures.zip(BackupFixtures.snapshot.copy(playlists = null, equalizer = null))
        val contents = (BackupBundle.read(zip.inputStream()) as BackupRead.Read).contents
        val stores = MemoryStores(playlists = BackupFixtures.playlists, equalizer = BackupFixtures.equalizer, files = files)

        val result = runBlocking { plan(contents = contents).apply(all, stores, newId, now = RESTORED_AT) }

        assertEquals(contents.sections, result.restored)
        assertEquals(emptyList<Section>(), result.failed)
        assertEquals(BackupFixtures.playlists, stores.playlists)
        assertEquals(BackupFixtures.equalizer, stores.equalizer)
        assertEquals(contents.sections, stores.restored)
    }

    @Test
    fun `a backup is read from every store, a store that cannot be read left out`() = runBlocking {
        val stores = MemoryStores(
            BackupFixtures.playlists, BackupFixtures.queues, FakePlayLog(BackupFixtures.plays), BackupFixtures.songState, BackupFixtures.equalizer, BackupFixtures.ledger, BackupFixtures.settings,
            books = BackupFixtures.books, bookLog = FakePlayLog(BackupFixtures.bookPlays),
        )

        assertEquals(
            BackupSnapshot(
                BackupFixtures.playlists, BackupFixtures.queues, BackupFixtures.plays, BackupFixtures.songState, BackupFixtures.equalizer, BackupFixtures.ledger, BackupFixtures.settings,
                repeat = Repeat.OFF, aiLyrics = false, tones = TonesState(), duplicates = DuplicateChoices(), coversTags = CoversTagsMemory(), keptApart = emptySet(), searches = emptyList(),
                books = BackupFixtures.books, interactions = emptyList(), bookPlays = BackupFixtures.bookPlays, downloads = DownloadsMemory(),
            ),
            stores.snapshot(),
        )
        stores.log.failing = true
        assertEquals(null, stores.snapshot().plays)
        assertEquals(null, stores.snapshot().interactions)
        stores.bookLog.failing = true
        assertEquals(null, stores.snapshot().bookPlays)
    }
}
