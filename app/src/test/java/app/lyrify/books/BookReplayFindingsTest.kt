package app.lyrify.books

import app.lyrify.backup.BackupFixtures
import app.lyrify.backup.BackupSnapshot
import app.lyrify.backup.MemoryStores
import app.lyrify.backup.RestorePlan
import app.lyrify.backup.Section
import app.lyrify.books.v460.BooksJson as V460Json
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.Library
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.FakeExtrasPort
import app.lyrify.player.QueueBook
import app.lyrify.player.SongState
import app.lyrify.player.Speed
import app.lyrify.player.followLibrary
import app.lyrify.player.marksOf
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What BookReplayTest found beyond the council's four blockers, one row each, through the real callers. */
class BookReplayFindingsTest : BookMergeRows() {
    @Test
    fun `MK4 an SD card taken out loses no bookmark of a book never played`() {
        val card = disc(1).map { it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), it.ref.mediaStoreId)) }
        val other = disc(1, book = "Harbour Steps")
        val (songs, mark) = SongState().withBookmark(card[2].ref, 60_000, "Quote")!!
        val out = songs.followLibrary(LibraryState.Ready(lib(other)), BookState())
        assertEquals(listOf(mark), out.bookmarksOf(card[2].path))
        val back = lib(card + other)
        val book = back.bookOf(card[0].path)!!
        assertEquals(listOf(card[2].path to 60_000L), out.followLibrary(LibraryState.Ready(back), BookState()).marksOf(card[0].path, book, back, BookState()).map { it.song.path to it.mark.positionMs })
    }

    @Test
    fun `I6 a v460 split file's chapters, backed up and restored, read back from books json as restored`() {
        val library = Library.of(Books460.library, Settings(), BookMarks())
        val state = checkNotNull(BooksJson.decode(Books460.json)).settled(library)
        val orchard = library.books.first { it.parts.singleOrNull()?.path?.endsWith("Quiet Orchard.mp3") == true }
        val written = state.withChapters(orchard, chaptersStamp(orchard.parts.single()), listOf(Chapter(0, 1_000, "One")), library, 1)
        val bytes = BackupFixtures.zip(BackupSnapshot(books = written), library.all)
        val stores = MemoryStores()
        runBlocking { RestorePlan(BackupFixtures.contents(bytes), library.all).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT) }
        assertEquals(stores.books, BooksJson.decode(BooksJson.encode(stores.books)))
    }

    @Test
    fun `W7 H1 a speed write on one half of a v460 split while the other half's file is away leaves that half its own speed`() {
        val library = Library.of(Books460.library, Settings(), BookMarks())
        val orchard = library.bookOf(Books460.orchard.path)!!
        val set = checkNotNull(BooksJson.decode(Books460.json)).settled(library).withSpeed(orchard, Speed(2f), NOW, library)
        val away = Library.of(Books460.library - Books460.orchard, Settings(), BookMarks())
        val tales = set.settled(away).withSpeed(away.bookOf(Books460.tales.path)!!, Speed(1.5f), NOW + 60_000, away)
        assertEquals(Speed(2f), tales.settled(library).readOf(orchard, library).speed)
    }

    @Test
    fun `M2 a lone disc file moved up out of its disc with the same id keeps its place while another disc's entry is away`() {
        val cd1 = disc(1, tracks = 2)
        val cd2 = disc(2, tracks = 2)
        val here = lib(listOf(cd1[1]))
        val book = here.only()
        val played = state(piece(cd2, at = cd2[0], ms = 5_000, played = 5)).settled(here).withPlace(book, on(book, cd1[1], 699_000), 100, here, PlaceWrite.HEARD)
        val up = song("Audiobooks/Lantern Road/02.mp3", album = "Lantern Road", track = 2, disc = 1, id = cd1[1].ref.mediaStoreId, durationMs = 1_800_000)
        val moved = lib(listOf(up))
        assertRead(played.settled(moved).read(moved), on(moved.only(), up, 699_000), kind = PlaceKind.DIRECT)
    }

    // Discs of one length per track: CD2/01 has CD1/01's name and size. Left out of a scan as CD1/01 moved up with its id, it
    // would read as that file, heard long ago.
    @Test
    fun `M4 a hidden kept file is never read on another file of its name and size that an id finds`() {
        val cd1 = disc(1, tracks = 2).map { it.copy(sizeBytes = 1_000L + (it.track ?: 0)) }
        val cd2 = disc(2, tracks = 2).map { it.copy(sizeBytes = 1_000L + (it.track ?: 0)) }
        val all = lib(cd1 + cd2)
        val played = BookState().withPlace(all.only(), on(all.only(), cd2[0], 300_000), NOW, all, PlaceWrite.HEARD)
        val up = cd1[0].copy(ref = SongRef(cd1[0].path.replace("CD1/", ""), cd1[0].ref.mediaStoreId), folder = cd1[0].folder.replace("CD1/", ""))
        val now = lib(listOf(up, cd1[1], cd2[1]))
        for (state in listOf(played, played.settled(now))) assertEquals(on(now.only(), cd2[1]), state.playPlaceOf(now.only(), now))
    }

    @Test
    fun `a single file's chapters stay stored when another file of its folder, alone today, is written under the same id`() {
        val files = (1..2).map { song("Audiobooks/Paper Moon/0$it.mp3", album = "Paper Moon", id = 70L + it, durationMs = 600_000) }
        val second = lib(listOf(files[1]))
        val chapters = listOf(Chapter(0, 300_000, "One"), Chapter(300_000, 600_000, "Two"))
        val read = BookState().withPlace(second.only(), BookPlace(0, 561_000), 100, second, PlaceWrite.HEARD)
            .withChapters(second.only(), chaptersStamp(files[1]), chapters, second, 2)
        val first = lib(listOf(files[0]))
        val written = read.settled(first).withSpeed(first.only(), Speed(1.25f), 200, first).settled(second)
        assertEquals(chapters to 2, bookChapters(second.only(), written, second) to written.entryOf(second.only(), second)?.chaptersLeftOut)
    }

    @Test
    fun `MK4 a partial scan that leaves out a whole disc keeps its bookmark while another disc of its book is listed`() {
        val cd1 = disc(1)
        val (songs, mark) = SongState().withBookmark(cd1[2].ref, 60_000, "Quote")!!
        val out = songs.followLibrary(LibraryState.Ready(lib(disc(2))), BookState())
        assertEquals(listOf(mark), out.bookmarksOf(cd1[2].path))
    }

    @Test
    fun `a restore that brings the Audiobooks folders of two volumes into one keeps each v460 entry's speed and plays`() {
        fun loose(root: String, title: String, id: Long) = listOf("", " Tales").mapIndexed { i, half ->
            song("Audiobooks/$title$half.mp3", durationMs = 3_600_000, id = id + i).let { it.copy(ref = SongRef(root + it.path.removePrefix(VOLUME), id + i)) }
        }
        fun v460(files: List<Song>, speed: Float, played: Long) = piece(files, at = files[1], ms = 5_000, played = played, speed = speed, id = folderBookId(files[0].path.substringBeforeLast('/'), null))
            .let { (key, entry) -> key to entry.copy(partIds = emptyList(), partSizes = emptyList()) }
        val here = loose(VOLUME, "Paper Moon", 1)
        val card = loose("/storage/AAAA-1111/", "Glass Tide", 3)
        val old = lib(here + card)
        val stored = state(v460(here, 1.5f, 10), v460(card, 1.25f, 20)).settled(old)
        val moved = (here + card).mapIndexed { i, it -> it.copy(ref = SongRef("/storage/BBBB-2222/Audiobooks/" + it.path.substringAfterLast('/'), 100L + i)) }
        val stores = MemoryStores()
        val bytes = BackupFixtures.zip(BackupSnapshot(books = stored), old.all)
        runBlocking { RestorePlan(BackupFixtures.contents(bytes), moved).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT) }
        val new = lib(moved)
        fun reads(state: BookState, library: Library) = library.books.map { book -> state.readOf(book, library).let { book.parts.single().fileName to (it.speed to (it.playedAt != null)) } }.sortedBy { it.first }
        assertEquals(reads(stored, old), reads(stores.books.settled(new), new))
    }

    @Test
    fun `M2 a disc file moved up with its id keeps the place written after its folder moved, while a v460 entry from before the move holds that id`() {
        val old = disc(1) + disc(2)
        val (key, v460) = piece(disc(1), at = disc(1)[2], ms = 282_000, played = 5)
        val before = state(key to v460.copy(partIds = emptyList(), partSizes = emptyList())).settled(lib(old))
        val moved = old.map { it.copy(ref = SongRef(it.path.replace("Lantern Road/", "Lantern Road m0/"), it.ref.mediaStoreId), folder = it.folder.replace("Lantern Road/", "Lantern Road m0/")) }
        val all = lib(moved)
        val played = before.settled(all).withPlace(all.only(), on(all.only(), moved[0], 316_000), 100, all, PlaceWrite.HEARD)
        val skip = Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Lantern Road m0/CD2")))
        val up = song("Audiobooks/Lantern Road m0/01.mp3", album = "Lantern Road", track = 1, disc = 1, id = moved[0].ref.mediaStoreId, durationMs = 1_800_000)
        val books = listOf(moved, listOf(up) + moved.drop(1), listOf(up) + moved.drop(4)).fold(played) { state, songs -> state.settled(lib(songs, settings = skip)) }
        val now = lib(listOf(up) + moved.drop(4), settings = skip)
        assertRead(books.read(now), on(now.only(), up, 316_000), kind = PlaceKind.DIRECT)
    }

    // BookReplayTest seed 9732 (also 16608, 24425): each loose file was alone in a partial scan in turn.
    @Test
    fun `G1 a loose Audiobooks book marked finished stays finished after another loose book there is played, each left out of a scan in turn`() {
        val full = lib(Books460.library)
        val noTales = lib(Books460.library - Books460.tales)
        val noOrchard = lib(Books460.library - Books460.orchard)
        val marked = checkNotNull(BooksJson.decode(Books460.json)).settled(full).settled(noTales)
            .let { it.markFinished(noTales.bookOf(Books460.orchard.path)!!, NOW, noTales) }
        val played = marked.settled(noOrchard).let { it.withPlace(noOrchard.bookOf(Books460.tales.path)!!, BookPlace(0, 2_926_000), NOW + 60_000, noOrchard, PlaceWrite.HEARD) }
        val back = played.settled(full)
        assertEquals("full scan", true, back.readOf(full.bookOf(Books460.orchard.path)!!, full).finished)
        assertEquals("Tin Roof Tales deleted", true, back.settled(noTales).readOf(noTales.bookOf(Books460.orchard.path)!!, noTales).finished)
    }

    // J1, M1: a loose untagged file alone in the Audiobooks folder is a book of its own, so a write on it never lands on another's.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M1 a loose untagged file left alone in the Audiobooks folder by a partial scan keeps its own path as its book id, through the store`() = runTest {
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = checkNotNull(BooksJson.decode(Books460.json))

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val noTales = lib(Books460.library - Books460.tales)
        val noOrchard = lib(Books460.library - Books460.orchard)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(noTales))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        val orchard = noTales.bookOf(Books460.orchard.path)!!
        assertEquals(Books460.orchard.path, orchard.id)
        store.change { it.markFinished(orchard, NOW, noTales) }
        reads.value = LibraryState.Ready(noOrchard)
        runCurrent()
        val tales = noOrchard.bookOf(Books460.tales.path)!!
        assertEquals(Books460.tales.path, tales.id)
        store.change { it.withPlace(tales, BookPlace(0, 2_926_000), NOW + 60_000, noOrchard, PlaceWrite.HEARD) }
        reads.value = LibraryState.Ready(noTales)
        runCurrent()
        assertTrue(store.state.value.readOf(noTales.bookOf(Books460.orchard.path)!!, noTales).finished)
    }

    // BookReplayTest seed 24425: a write on one loose book never deletes the merged entry of another whose files a scan left out.
    @Test
    fun `G1 a moved loose book marked finished stays finished after a play on a loose book its entry carries, while a scan leaves it out`() {
        val loose = listOf("Paper Moon", "Paper Moon Tales", "Paper Moon Notes").mapIndexed { i, name -> song("Audiobooks/$name.mp3", genre = "Audiobook", id = 1L + i, durationMs = 3_600_000) }
        val (key, entry) = piece(loose, played = 5, finished = true, id = folderBookId("${VOLUME}Audiobooks", null))
        val moved = song("Audiobooks m0/Paper Moon.mp3", genre = "Audiobook", id = 1, durationMs = 3_600_000)
        val alone = lib(listOf(moved))
        val marked = listOf(lib(loose), lib(loose.take(1)), alone).fold(state(key to entry.copy(partIds = emptyList(), partSizes = emptyList()))) { books, library -> books.settled(library) }
            .markFinished(alone.only(), NOW, alone)
        val tales = lib(listOf(loose[1]))
        val read = marked.settled(tales).withChapters(tales.only(), chaptersStamp(loose[1]), listOf(Chapter(0, 1_800_000, "One"), Chapter(1_800_000, 3_600_000, "Two")), tales, 1)
        val played = read.withPlace(tales.only(), BookPlace(0, 3_043_000), NOW + 60_000, tales, PlaceWrite.HEARD)
        val back = lib(listOf(moved, loose[1]))
        assertTrue(played.settled(back).readOf(back.bookOf(moved.path)!!, back).finished)
    }

    // BookReplayTest seed 2218 (K1, 140 of 100k): a place on the last file past the 500th, that file left out of a scan.
    @Test
    fun `M8 rule B a place past the 500th file, left out of a partial scan, never falls back onto a file before it`() {
        val all = (1..508).map { song("Audiobooks/Tin Roof/%03d.mp3".format(it), album = "Tin Roof", id = it.toLong(), durationMs = 60_000) }
        val full = lib(all)
        val placed = BookState().withPlace(full.only(), on(full.only(), all[507], 26_000), NOW, full, PlaceWrite.HEARD)
        val partial = lib(all.filterIndexed { i, _ -> i + 1 !in setOf(3, 250, 501, 504, 507, 508) })
        assertRead(placed.settled(partial).read(partial), on(partial.only(), all[505], 60_000), kind = PlaceKind.END_SHOWN)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M8 rule B the player starts no file before a place past the 500th that a partial scan left out, through the store`() = runTest {
        val all = (1..508).map { song("Audiobooks/Tin Roof/%03d.mp3".format(it), album = "Tin Roof", id = it.toLong(), durationMs = 60_000) }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val full = lib(all)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(full))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(full.only(), on(full.only(), all[507], 26_000), NOW, full, PlaceWrite.HEARD) }
        val partial = lib(all.filterIndexed { i, _ -> i + 1 !in setOf(3, 250, 501, 504, 507, 508) })
        reads.value = LibraryState.Ready(partial)
        runCurrent()
        assertEquals(null, store.state.value.playPlaceOf(partial.only(), partial))
    }

    // BookReplayTest seed 3330 (also 4023, 4312): the loose file's merged entry carries the file its v460 entry shared,
    // which a partial scan left out, so the loose file renamed with its id was no piece of it (M2, M6).
    @Test
    fun `M2 a loose file renamed with its id keeps its place while its merged entry carries a file a partial scan left out`() {
        val loose = listOf("", " Tales").mapIndexed { i, half -> song("Audiobooks/Paper Moon$half.mp3", genre = "Audiobook", id = 1L + i, durationMs = 3_600_000) }
        val alone = lib(listOf(loose[0]))
        val written = state(piece(loose, at = loose[1], ms = 110_000, played = 5, id = folderBookId("${VOLUME}Audiobooks", null))).settled(lib(loose)).settled(alone)
            .withChapters(alone.only(), chaptersStamp(loose[0]), listOf(Chapter(0, 3_600_000, "One")), alone)
            .withPlace(alone.only(), on(alone.only(), loose[0], 2_803_000), NOW, alone, PlaceWrite.HEARD)
        val renamed = song("Audiobooks/09 r0.mp3", genre = "Audiobook", id = 1, durationMs = 3_600_000)
        val now = lib(listOf(renamed))
        assertRead(written.settled(now).read(now), on(now.only(), renamed, 2_803_000), kind = PlaceKind.DIRECT)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M2 the player starts a loose file renamed with its id at its place while its merged entry carries a file left out, through the store`() = runTest {
        val loose = listOf("", " Tales").mapIndexed { i, half -> song("Audiobooks/Paper Moon$half.mp3", genre = "Audiobook", id = 1L + i, durationMs = 3_600_000) }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = state(piece(loose, at = loose[1], ms = 110_000, played = 5, id = folderBookId("${VOLUME}Audiobooks", null)))

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(lib(loose)))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        val alone = lib(listOf(loose[0]))
        reads.value = LibraryState.Ready(alone)
        runCurrent()
        store.change { it.withChapters(alone.only(), chaptersStamp(loose[0]), listOf(Chapter(0, 3_600_000, "One")), alone) }
        store.change { it.withPlace(alone.only(), on(alone.only(), loose[0], 2_803_000), NOW, alone, PlaceWrite.HEARD) }
        val renamed = song("Audiobooks/09 r0.mp3", genre = "Audiobook", id = 1, durationMs = 3_600_000)
        val now = lib(listOf(renamed))
        reads.value = LibraryState.Ready(now)
        runCurrent()
        assertEquals(on(now.only(), renamed, 2_803_000), store.state.value.playPlaceOf(now.only(), now))
    }

    // BookReplayTest seed 5866 (also 5064): a file the place passed, moved with its id into a later disc, was rule B
    // clause 1's next file.
    @Test
    fun `rule B never lands on a file the place passed that moved with its id into a later disc`() {
        val cd1 = listOf("amber", "birch", "cedar").mapIndexed { i, word -> song("Audiobooks/Glass Tide/CD1/$word.mp3", album = "Glass Tide", track = i + 1, disc = 1, id = 11L + i, durationMs = 600_000) }
        val cd2 = listOf("delta", "ember").mapIndexed { i, word -> song("Audiobooks/Glass Tide/CD2/$word.mp3", album = "Glass Tide", track = i + 1, disc = 2, id = 21L + i, durationMs = 600_000) }
        val all = lib(cd1 + cd2)
        val placed = BookState().withPlace(all.only(), on(all.only(), cd1[2], 274_000), NOW, all, PlaceWrite.HEARD)
        val birch = song("Audiobooks/Glass Tide/CD2/birch.mp3", album = "Glass Tide", track = 2, disc = 1, id = 12, durationMs = 600_000)
        val skip = Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Glass Tide/CD1")))
        val now = lib(listOf(cd1[0], cd1[2], birch) + cd2, settings = skip)
        assertRead(placed.settled(now).read(now), on(now.only(), cd2[0]), kind = PlaceKind.FALLBACK)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `rule B the player starts no file the place passed that moved with its id into a later disc, through the store`() = runTest {
        val cd1 = listOf("amber", "birch", "cedar").mapIndexed { i, word -> song("Audiobooks/Glass Tide/CD1/$word.mp3", album = "Glass Tide", track = i + 1, disc = 1, id = 11L + i, durationMs = 600_000) }
        val cd2 = listOf("delta", "ember").mapIndexed { i, word -> song("Audiobooks/Glass Tide/CD2/$word.mp3", album = "Glass Tide", track = i + 1, disc = 2, id = 21L + i, durationMs = 600_000) }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val all = lib(cd1 + cd2)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(all))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(all.only(), on(all.only(), cd1[2], 274_000), NOW, all, PlaceWrite.HEARD) }
        val birch = song("Audiobooks/Glass Tide/CD2/birch.mp3", album = "Glass Tide", track = 2, disc = 1, id = 12, durationMs = 600_000)
        val now = lib(listOf(cd1[0], cd1[2], birch) + cd2, settings = Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Glass Tide/CD1"))))
        reads.value = LibraryState.Ready(now)
        runCurrent()
        assertEquals(on(now.only(), cd2[0]), store.state.value.playPlaceOf(now.only(), now))
    }

    // BookReplayTest seed 21940: the last file, past the 500th so stored with no id, renamed to sort first; rule N took no
    // file before where the kept one sat, so rule B fell back on the renamed file's start.
    @Test
    fun `M8 rule N a place past the 500th file renamed to sort first reads on the renamed file at its second`() {
        val all = (1..508).map { song("Audiobooks/Tin Roof/%03d.mp3".format(it), album = "Tin Roof", id = it.toLong(), durationMs = 60_000) }
        val full = lib(all)
        val placed = BookState().withPlace(full.only(), on(full.only(), all[507], 22_000), NOW, full, PlaceWrite.HEARD)
        val renamed = song("Audiobooks/Tin Roof/00 r0.mp3", album = "Tin Roof", id = 508, durationMs = 60_000)
        val now = lib(all.dropLast(1) + renamed)
        assertRead(placed.settled(now).read(now), on(now.only(), renamed, 22_000), kind = PlaceKind.DIRECT)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M8 rule N the player starts a place past the 500th file renamed to sort first on the renamed file at its second, through the store`() = runTest {
        val all = (1..508).map { song("Audiobooks/Tin Roof/%03d.mp3".format(it), album = "Tin Roof", id = it.toLong(), durationMs = 60_000) }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val full = lib(all)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(full))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(full.only(), on(full.only(), all[507], 22_000), NOW, full, PlaceWrite.HEARD) }
        val renamed = song("Audiobooks/Tin Roof/00 r0.mp3", album = "Tin Roof", id = 508, durationMs = 60_000)
        val now = lib(all.dropLast(1) + renamed)
        reads.value = LibraryState.Ready(now)
        runCurrent()
        assertEquals(on(now.only(), renamed, 22_000), store.state.value.playPlaceOf(now.only(), now))
    }

    // BookReplayTest seed 10153 (also 7018, 32436): a set part's chapters, read while a partial scan left it alone, were
    // on its own entry, which the set's next write removed (all its files listed) without keeping them.
    @Test
    fun `I3 a set part's chapters read while it was alone stay after a write to the set`() {
        val set = (1..2).map { song("Audiobooks/Saga/Saga Part $it.m4b", title = "Saga Part $it", album = "Saga", id = it.toLong(), durationMs = 3_600_000) }
        val full = lib(set)
        val alone = lib(set.take(1))
        val chapters = listOf(Chapter(0, 1_800_000, "One"), Chapter(1_800_000, 3_600_000, "Two"))
        val read = BookState().withPlace(full.only(), on(full.only(), set[0], 549_000), NOW, full, PlaceWrite.HEARD).settled(alone)
            .withChapters(alone.only(), chaptersStamp(set[0]), chapters, alone)
        val played = read.settled(full).withPlace(full.only(), on(full.only(), set[0], 1_007_000), NOW + 60_000, full, PlaceWrite.HEARD).settled(alone)
        assertEquals(chapters, bookChapters(alone.only(), played, alone))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `I3 the player keeps a set part's chapters read while it was alone after a write to the set, through the store`() = runTest {
        val set = (1..2).map { song("Audiobooks/Saga/Saga Part $it.m4b", title = "Saga Part $it", album = "Saga", id = it.toLong(), durationMs = 3_600_000) }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val full = lib(set)
        val alone = lib(set.take(1))
        val chapters = listOf(Chapter(0, 1_800_000, "One"), Chapter(1_800_000, 3_600_000, "Two"))
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(full))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(full.only(), on(full.only(), set[0], 549_000), NOW, full, PlaceWrite.HEARD) }
        reads.value = LibraryState.Ready(alone)
        runCurrent()
        store.change { it.withChapters(alone.only(), chaptersStamp(set[0]), chapters, alone) }
        reads.value = LibraryState.Ready(full)
        runCurrent()
        store.change { it.withPlace(full.only(), on(full.only(), set[0], 1_007_000), NOW + 60_000, full, PlaceWrite.HEARD) }
        reads.value = LibraryState.Ready(alone)
        runCurrent()
        assertEquals(chapters, bookNow(alone.only(), 0, 0, store.state.value, alone).chapters)
    }

    // BookReplayTest seed 51810: a partial scan left only files alike by name and tags on the phone's own volume, so the
    // restore matched no song and so saw no move: it found no disc file of the book under Spoken/.
    @Test
    fun `I4 a restore under a new folder finds a disc book's files alike by name when no song shows the move`() {
        val steps = (1..2).map { song("Audiobooks/Harbour Steps/Disc $it/01.mp3", album = "Harbour Steps", track = 1, disc = it, id = it.toLong(), durationMs = 1_800_000) }
        val card = (1..2).map { song("Audiobooks/Folder Book/0$it.mp3", album = "Folder Book", id = 10L + it, durationMs = 600_000) }.map { it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), it.ref.mediaStoreId)) }
        val old = lib(steps + card)
        val stored = state(*steps.map { piece(listOf(it), played = 10, finished = true) }.toTypedArray()).settled(old)
        val moved = (steps + card).mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace("/Audiobooks/", "/Spoken/Audiobooks/"), 100L + i), folder = "Spoken/" + it.folder) }
        val stores = MemoryStores()
        runBlocking { RestorePlan(BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(books = stored), old.all)), moved).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT) }
        val new = lib(moved)
        assertEquals(true to 10L, stores.books.settled(new).readOf(new.bookOf(moved[0].path)!!, new).let { it.finished to it.playedAt })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `I4 a disc book restored under a new folder shows Finished on its card when no song shows the move, through the store`() = runTest {
        val steps = (1..2).map { song("Audiobooks/Harbour Steps/Disc $it/01.mp3", album = "Harbour Steps", track = 1, disc = it, id = it.toLong(), durationMs = 1_800_000) }
        val card = (1..2).map { song("Audiobooks/Folder Book/0$it.mp3", album = "Folder Book", id = 10L + it, durationMs = 600_000) }.map { it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), it.ref.mediaStoreId)) }
        val old = lib(steps + card)
        val stored = state(*steps.map { piece(listOf(it), played = 10, finished = true) }.toTypedArray()).settled(old)
        val moved = (steps + card).mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace("/Audiobooks/", "/Spoken/Audiobooks/"), 100L + i), folder = "Spoken/" + it.folder) }
        val stores = MemoryStores()
        RestorePlan(BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(books = stored), old.all)), moved).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = stores.books

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val new = lib(moved)
        store.settle(MutableStateFlow<LibraryState>(LibraryState.Ready(new)), StandardTestDispatcher(testScheduler))
        runCurrent()
        assertEquals(BookStatus.Finished, bookStatus(new.bookOf(moved[0].path)!!, store.state.value, new))
    }

    // BookReplayTest seed 22333: a partial scan left out tracks 1 and 4 of a disc, then the book folder was renamed; the
    // write stored their old paths after the disc's files, as their old folder sorts after the new one, not as disc 2.
    @Test
    fun `BM a gone track's bookmark never anchors on an earlier track when the book folder was renamed while a partial scan left tracks out`() {
        fun disc(folder: String) = (1..2).map { song("Audiobooks/$folder/CD1/0$it.mp3", title = "Tin Roof 1.$it", album = "Tin Roof", track = it, disc = 1, id = it.toLong()) } +
            (1..4).map { song("Audiobooks/$folder/CD2/0$it.mp3", title = "Tin Roof 2.$it", album = "Tin Roof", track = it, disc = 2, id = 10L + it) } +
            (1..2).map { song("Audiobooks/$folder/CD3/0$it.mp3", title = "Tin Roof 3.$it", album = "Tin Roof", track = it, disc = 3, id = 20L + it) }
        val old = lib(disc("Tin Roof"))
        val moved = disc("Tin Roof m0")
        val partial = lib(moved.filter { it.disc != 2 || it.track in 2..3 })
        val written = BookState().withPlace(old.only(), on(old.only(), old.all[0], 10_000), NOW, old, PlaceWrite.HEARD).settled(partial).markFinished(partial.only(), NOW + 1, partial)
        val (songs, mark) = SongState().withBookmark(moved[4].ref, 74_000, "Quote")!!
        val full = lib(moved - moved[4])
        val state = written.settled(full)
        // CD2/04 is carried, so it places nothing (Words, MK4): CD2/03 sits at its disc's end.
        assertEquals(moved[6].path to 0L, songs.marksOf(full.only().parts.first().path, full.only(), full, state).single { it.stored?.mark?.id == mark.id }.let { it.song.path to it.mark.positionMs })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `BM the book sheet never shows a gone track's bookmark on an earlier track when the book folder was renamed while a partial scan left tracks out, through the store`() = runTest {
        fun disc(folder: String) = (1..2).map { song("Audiobooks/$folder/CD1/0$it.mp3", title = "Tin Roof 1.$it", album = "Tin Roof", track = it, disc = 1, id = it.toLong()) } +
            (1..4).map { song("Audiobooks/$folder/CD2/0$it.mp3", title = "Tin Roof 2.$it", album = "Tin Roof", track = it, disc = 2, id = 10L + it) } +
            (1..2).map { song("Audiobooks/$folder/CD3/0$it.mp3", title = "Tin Roof 3.$it", album = "Tin Roof", track = it, disc = 3, id = 20L + it) }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val old = lib(disc("Tin Roof"))
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(old))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(old.only(), on(old.only(), old.all[0], 10_000), NOW, old, PlaceWrite.HEARD) }
        val moved = disc("Tin Roof m0")
        val partial = lib(moved.filter { it.disc != 2 || it.track in 2..3 })
        reads.value = LibraryState.Ready(partial)
        runCurrent()
        store.change { it.markFinished(partial.only(), NOW + 1, partial) }
        val (songs, mark) = SongState().withBookmark(moved[4].ref, 74_000, "Quote")!!
        val full = lib(moved - moved[4])
        reads.value = LibraryState.Ready(full)
        runCurrent()
        assertEquals(moved[6].path, songs.marksOf(full.only().parts.first().path, full.only(), full, store.state.value).single { it.stored?.mark?.id == mark.id }.song.path)
    }

    // BookReplayTest seed 94297: Mark finished while a partial scan listed one file of a folder book on an SD card, then a
    // restore onto the phone's own volume found none of the entry's files and kept it keyed to the card, though the other
    // songs showed the card's folders under the new volume: the book read Not started there, Finished on the card.
    @Test
    fun `I4 a finished folder book restored onto another volume with none of its entry's files there goes along the volume move`() {
        val old = (1..4).map { song("Audiobooks/Glass Tide/b0$it.mp3", title = "Glass Tide B$it", album = "Glass Tide B", id = 30L + it) } + song("Audiobooks/Lantern Keeper.m4b", id = 40)
        val card = old.map { it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/BBBB-2222/"), it.ref.mediaStoreId)) }
        val listed = lib(listOf(card[1], card[4]))
        val stored = BookState().withPlace(listed.bookOf(card[4].path)!!, BookPlace(0, 60_000), NOW, listed, PlaceWrite.HEARD).markFinished(listed.bookOf(card[1].path)!!, NOW + 1, listed)
        val phone = listOf(old[3], old[4]).mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 50L + i)) }
        val stores = MemoryStores()
        runBlocking { RestorePlan(BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(books = stored), listed.all)), phone).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT) }
        val new = lib(phone)
        assertEquals(true, stores.books.settled(new).readOf(new.bookOf(phone[0].path)!!, new).finished)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `I4 a finished folder book restored onto another volume with none of its entry's files there shows Finished on its card, through the store`() = runTest {
        val old = (1..4).map { song("Audiobooks/Glass Tide/b0$it.mp3", title = "Glass Tide B$it", album = "Glass Tide B", id = 30L + it) } + song("Audiobooks/Lantern Keeper.m4b", id = 40)
        val card = old.map { it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/BBBB-2222/"), it.ref.mediaStoreId)) }
        val listed = lib(listOf(card[1], card[4]))
        val stored = BookState().withPlace(listed.bookOf(card[4].path)!!, BookPlace(0, 60_000), NOW, listed, PlaceWrite.HEARD).markFinished(listed.bookOf(card[1].path)!!, NOW + 1, listed)
        val phone = listOf(old[3], old[4]).mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 50L + i)) }
        val stores = MemoryStores()
        RestorePlan(BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(books = stored), listed.all)), phone).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = stores.books

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val new = lib(phone)
        store.settle(MutableStateFlow<LibraryState>(LibraryState.Ready(new)), StandardTestDispatcher(testScheduler))
        runCurrent()
        assertEquals(BookStatus.Finished, bookStatus(new.bookOf(phone[0].path)!!, store.state.value, new))
    }

    // BookReplayTest seed 39684: Part 2 renamed while Part 1 was unlisted, then Part 1 listed alone and a speed change; the
    // old entry, superseded and left with only Part 1, a file the new entry claims, gave no heard floor.
    @Test
    fun `heard a superseded entry left a claimed duplicate still marks the part before its kept one as heard`() {
        val parts = (1..2).map { song("Audiobooks/The Salt Archive/Part $it.m4b", album = "The Salt Archive", durationMs = 7_200_000, id = 6L + it) }
        val full = lib(parts)
        val renamed = song("Audiobooks/The Salt Archive/02 r0.m4b", title = "Part 2", album = "The Salt Archive", durationMs = 7_200_000, id = 8)
        val alone = lib(listOf(renamed))
        val first = lib(listOf(parts[0]))
        val state = BookState().withPlace(full.only(), on(full.only(), parts[1], 3_779_000), NOW, full, PlaceWrite.HEARD).settled(lib(listOf(parts[1]))).settled(alone).settled(first)
            .withSpeed(first.only(), Speed(1.5f), NOW + 1, first).settled(first)
        assertRead(state.read(first), on(first.only(), parts[0], 7_200_000), kind = PlaceKind.END_SHOWN)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `heard the player never starts a part a superseded claimed duplicate passed, through the store`() = runTest {
        val parts = (1..2).map { song("Audiobooks/The Salt Archive/Part $it.m4b", album = "The Salt Archive", durationMs = 7_200_000, id = 6L + it) }
        val full = lib(parts)
        val renamed = song("Audiobooks/The Salt Archive/02 r0.m4b", title = "Part 2", album = "The Salt Archive", durationMs = 7_200_000, id = 8)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(full))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(full.only(), on(full.only(), parts[1], 3_779_000), NOW, full, PlaceWrite.HEARD) }
        for (now in listOf(lib(listOf(parts[1])), lib(listOf(renamed)), lib(listOf(parts[0])))) {
            reads.value = LibraryState.Ready(now)
            runCurrent()
        }
        val first = lib(listOf(parts[0]))
        store.change { it.withSpeed(first.only(), Speed(1.5f), NOW + 1, first) }
        assertNull(store.state.value.playPlaceOf(first.only(), first))
    }

    // BookReplayTest seed 34966: the kept 03 renamed to "03 r1" with a new id, read on it as rule N's stand-in; a speed
    // change listed the stand-in as the entry's own file, so the next read passed it and fell back on a later file.
    @Test
    fun `W5 a speed change on a stand-in keeps the place on it and leaves it out of the list`() {
        val files = (1..7).map { song("Audiobooks/Harbour Steps/0$it.mp3", album = "Harbour Steps", id = it.toLong()) }
        val full = lib(files)
        val placed = BookState().withPlace(full.only(), on(full.only(), files[2], 3_000), NOW, full, PlaceWrite.HEARD).settled(lib(files - files[1] - files[4] - files[6]))
        val r0 = song("Audiobooks/Harbour Steps/04 r0.mp3", title = "01", album = "Harbour Steps", id = 1)
        val r1 = song("Audiobooks/Harbour Steps/03 r1.mp3", title = "03", album = "Harbour Steps", id = 32)
        val now = lib(listOf(r0, r1, files[3], files[5]))
        val before = placed.settled(now)
        assertRead(before.read(now), on(now.only(), r1, 3_000), kind = PlaceKind.DIRECT)
        val written = before.withSpeed(now.only(), Speed(2f), NOW + 1, now)
        assertTrue(r1.path !in written.books.getValue(now.only().id).parts)
        assertRead(written.settled(now).read(now), on(now.only(), r1, 3_000), kind = PlaceKind.DIRECT)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `W5 the player resumes a stand-in at its second after a speed change, through the store`() = runTest {
        val files = (1..7).map { song("Audiobooks/Harbour Steps/0$it.mp3", album = "Harbour Steps", id = it.toLong()) }
        val full = lib(files)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(full))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(full.only(), on(full.only(), files[2], 3_000), NOW, full, PlaceWrite.HEARD) }
        val r0 = song("Audiobooks/Harbour Steps/04 r0.mp3", title = "01", album = "Harbour Steps", id = 1)
        val r1 = song("Audiobooks/Harbour Steps/03 r1.mp3", title = "03", album = "Harbour Steps", id = 32)
        val now = lib(listOf(r0, r1, files[3], files[5]))
        for (read in listOf(lib(files - files[1] - files[4] - files[6]), now)) {
            reads.value = LibraryState.Ready(read)
            runCurrent()
        }
        store.change { it.withSpeed(now.only(), Speed(2f), NOW + 1, now) }
        assertEquals(on(now.only(), r1, 3_000), store.state.value.playPlaceOf(now.only(), now))
    }

    // BookReplayTest seed 31609: a restore over a partial scan stored CD2/02's path with no id; CD1/02, passed, later moved
    // onto that path with its id. The file there read as CD2/02's own, unheard, so the read went back onto CD1/02's audio.
    @Test
    fun `M2 a passed file moved onto a stored path with no id is that file moved, never the path's own`() {
        val cd1 = (1..4).map { song("Audiobooks/Harbour Steps/CD1/0$it.mp3", album = "Harbour Steps", track = it, disc = 1, id = it.toLong()) }
        val cd2 = (1..2).map { song("Audiobooks/Harbour Steps/CD2/0$it.mp3", album = "Harbour Steps", track = it, disc = 2, id = 10L + it) }
        val (id, entry) = piece(cd1 + cd2, at = cd1[2], ms = 142_000, played = NOW, id = lib(cd1 + cd2).only().id)
        val stored = state(id to entry.copy(partIds = entry.partIds.dropLast(1) + null))
        val moved = cd1[1].copy(ref = SongRef(cd2[1].path, cd1[1].ref.mediaStoreId), folder = cd2[1].folder)
        val now = lib(listOf(moved))
        assertEquals(PlaceKind.END_SHOWN, stored.settled(now).read(now).kind)
        val full = lib(listOf(cd1[3], cd2[0], moved))
        assertRead(stored.settled(full).read(full), on(full.only(), cd1[3]))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M2 the player never replays a passed file moved onto a stored path with no id, through the store`() = runTest {
        val cd1 = (1..4).map { song("Audiobooks/Harbour Steps/CD1/0$it.mp3", album = "Harbour Steps", track = it, disc = 1, id = it.toLong()) }
        val cd2 = (1..2).map { song("Audiobooks/Harbour Steps/CD2/0$it.mp3", album = "Harbour Steps", track = it, disc = 2, id = 10L + it) }
        val (id, entry) = piece(cd1 + cd2, at = cd1[2], ms = 142_000, played = NOW, id = lib(cd1 + cd2).only().id)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = state(id to entry.copy(partIds = entry.partIds.dropLast(1) + null))

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val moved = cd1[1].copy(ref = SongRef(cd2[1].path, cd1[1].ref.mediaStoreId), folder = cd2[1].folder)
        val now = lib(listOf(moved))
        store.settle(MutableStateFlow<LibraryState>(LibraryState.Ready(now)), StandardTestDispatcher(testScheduler))
        runCurrent()
        assertNull(store.state.value.playPlaceOf(now.only(), now))
    }

    // BookReplayTest seeds 12270 and 10456: a set split by a partial scan; one part played on, then a speed change on the
    // other copied the set's older place with a newer write time. Rejoined, the read took that older place, on heard audio.
    @Test
    fun `E1 the place piece is the one played last, not the one written last`() {
        val parts = (1..2).map { song("Audiobooks/Glass Tide/Glass Tide Part $it.m4b", album = "Glass Tide", durationMs = 3_600_000, id = 13L + it) }
        val full = lib(parts)
        val (second, third) = parts.map { lib(listOf(it)) }
        val state = BookState().withPlace(full.only(), on(full.only(), parts[0], 668_000), NOW, full, PlaceWrite.HEARD).settled(second)
            .withPlace(second.only(), on(second.only(), parts[0], 1_299_000), NOW + 1, second, PlaceWrite.HEARD).settled(third)
            .withSpeed(third.only(), Speed(0.75f), NOW + 2, third).settled(full)
        assertRead(state.read(full), on(full.only(), parts[0], 1_299_000))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `E1 the player resumes where a split part was played last after a speed change on the other, through the store`() = runTest {
        val parts = (1..2).map { song("Audiobooks/Glass Tide/Glass Tide Part $it.m4b", album = "Glass Tide", durationMs = 3_600_000, id = 13L + it) }
        val full = lib(parts)
        val (second, third) = parts.map { lib(listOf(it)) }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(full))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(full.only(), on(full.only(), parts[0], 668_000), NOW, full, PlaceWrite.HEARD) }
        reads.value = LibraryState.Ready(second)
        runCurrent()
        store.change { it.withPlace(second.only(), on(second.only(), parts[0], 1_299_000), NOW + 1, second, PlaceWrite.HEARD) }
        reads.value = LibraryState.Ready(third)
        runCurrent()
        store.change { it.withSpeed(third.only(), Speed(0.75f), NOW + 2, third) }
        reads.value = LibraryState.Ready(full)
        runCurrent()
        assertEquals(on(full.only(), parts[0], 1_299_000), store.state.value.playPlaceOf(full.only(), full))
    }

    // BookReplayTest seed 92166: a finish written while a partial scan hid most of CD2 put the listed track 2 before the hidden
    // track 1 in the stored list. Gone later, track 2's bookmark anchored before track 1, a carried path's guessed place.
    @Test
    fun `BM a carried path's place in the stored list never anchors a gone track's bookmark`() {
        val all = listOf("CD1/birch" to 1, "CD1/heron" to 2, "CD2/grove" to 1, "CD2/birch" to 2, "CD2/heron" to 3, "CD2/amber" to 4, "CD3/cedar" to 1, "CD3/ember" to 2).mapIndexed { i, (name, track) ->
            song("Audiobooks/Lantern Road/$name.mp3", album = "Lantern Road", track = track, disc = name[2].digitToInt(), id = i + 1L, durationMs = 1_800_000)
        }
        val (birch, cedar) = all[3] to all[6]
        val first = lib(all - birch - cedar)
        val hidden = lib(listOf(all[0], birch, cedar))
        val written = BookState().withPlace(first.only(), on(first.only(), all[0], 213_000), NOW, first, PlaceWrite.HEARD).settled(hidden).markFinished(hidden.only(), NOW + 1, hidden)
        val (songs, mark) = SongState().withBookmark(birch.ref, 521_000, "Quote")!!
        val now = lib(all - birch)
        val state = written.settled(now).markFinished(now.only(), NOW + 2, now).settled(now)
        assertEquals(cedar.path to 0L, songs.marksOf(now.only().parts.first().path, now.only(), now, state).single { it.stored?.mark?.id == mark.id }.let { it.song.path to it.mark.positionMs })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `BM the book sheet never shows a gone track's bookmark on an earlier track a carried path was guessed after, through the store`() = runTest {
        val all = listOf("CD1/birch" to 1, "CD1/heron" to 2, "CD2/grove" to 1, "CD2/birch" to 2, "CD2/heron" to 3, "CD2/amber" to 4, "CD3/cedar" to 1, "CD3/ember" to 2).mapIndexed { i, (name, track) ->
            song("Audiobooks/Lantern Road/$name.mp3", album = "Lantern Road", track = track, disc = name[2].digitToInt(), id = i + 1L, durationMs = 1_800_000)
        }
        val (birch, cedar) = all[3] to all[6]
        val first = lib(all - birch - cedar)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(first))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(first.only(), on(first.only(), all[0], 213_000), NOW, first, PlaceWrite.HEARD) }
        val hidden = lib(listOf(all[0], birch, cedar))
        reads.value = LibraryState.Ready(hidden)
        runCurrent()
        store.change { it.markFinished(hidden.only(), NOW + 1, hidden) }
        val (songs, mark) = SongState().withBookmark(birch.ref, 521_000, "Quote")!!
        val now = lib(all - birch)
        reads.value = LibraryState.Ready(now)
        runCurrent()
        store.change { it.markFinished(now.only(), NOW + 2, now) }
        assertEquals(cedar.path, songs.marksOf(now.only().parts.first().path, now.only(), now, store.state.value).single { it.stored?.mark?.id == mark.id }.song.path)
    }

    // BookReplayTest seed 68080: a split part marked finished superseded the set's entry; a seek on the rejoined set then
    // superseded the part's. Split again, the part's old finish hid the newer seek and the part read Finished at its start.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `W15 the player resumes a split part at the set's newer seek, not its older finish, through the store`() = runTest {
        val parts = (1..3).map { song("Audiobooks/Paper Moon/Paper Moon Part $it.m4b", album = "Paper Moon", durationMs = 3_600_000, id = 4L + it) }
        val full = lib(parts)
        val split = lib(listOf(parts[2]))
        val rejoined = lib(parts.drop(1))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(full))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(full.only(), on(full.only(), parts[0], 192_000), NOW, full, PlaceWrite.HEARD) }
        reads.value = LibraryState.Ready(split)
        runCurrent()
        store.change { it.withChapters(split.only(), chaptersStamp(parts[2]), listOf(Chapter(0, 3_600_000, "One")), split, 1) }
        store.change { it.markFinished(split.only(), NOW + 1, split) }
        reads.value = LibraryState.Ready(rejoined)
        runCurrent()
        store.change { it.withPlace(rejoined.only(), on(rejoined.only(), parts[2], 1_041_000), NOW + 2, rejoined, PlaceWrite.HEARD) }
        reads.value = LibraryState.Ready(split)
        runCurrent()
        assertEquals(on(split.only(), parts[2], 1_041_000), store.state.value.playPlaceOf(split.only(), split))
    }

    // Lead ruling b2 (A): a partial scan proves nothing about a card; the disk does. A card skipped by a scan, its files still
    // on the disk, keeps its entry where it is, even with an internal copy of the same names and sizes listed.
    @Test
    fun `M11 a partial scan that skipped a mounted card with its files on the disk never moves its entry onto an internal copy`() {
        val other = song("Music/Harbour Glass/Lantern.mp3", id = 9)
        val home = (1..2).map { song("Audiobooks/Tin Roof/0$it.mp3", album = "Tin Roof", id = it.toLong(), durationMs = 1_800_000) }
        val card = home.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), 10L + i)) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val listed = Library.of(card + other, Settings(), volumes = volumes, onDisk = { true })
        val written = BookState().withPlace(listed.only(), BookPlace(1, 60_000), NOW, listed, PlaceWrite.HEARD)
        val skipped = Library.of(home + other, Settings(), volumes = volumes, onDisk = { true })
        assertEquals(written.books.keys, written.settled(skipped).books.keys)
        val pulled = Library.of(home + other, Settings(), volumes = setOf("/storage/emulated/0"), onDisk = { path -> !path.startsWith("/storage/AAAA-1111/") })
        assertEquals(written.books.keys, written.settled(pulled).books.keys)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M11 the player resumes a book moved to an empty card and back, through the library read and the store`() = runTest {
        val other = song("Music/Harbour Glass/Lantern.mp3", id = 9)
        val home = (1..2).map { song("Audiobooks/Tin Roof/0$it.mp3", album = "Tin Roof", id = it.toLong(), durationMs = 1_800_000) }
        val card = home.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), 10L + i)) }
        val back = home.mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 20L + i)) }
        fun read(files: List<Song>) = SongsRead.Songs(files + other, setOf("/storage/emulated/0", "/storage/AAAA-1111")) { path -> (files + other).any { it.path == path } }
        val source = FakeLibrarySource(read(home))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = LibraryRepository(source, flowOf(Settings()), backgroundScope, io = dispatcher, compute = dispatcher)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        store.settle(repository.state, dispatcher)
        runCurrent()
        val first = (repository.state.value as LibraryState.Ready).library
        store.change { it.withPlace(first.only(), BookPlace(1, 60_000), NOW, first, PlaceWrite.HEARD) }
        for (files in listOf(card, back)) {
            source.result = read(files)
            repository.refresh()
            runCurrent()
        }
        val again = (repository.state.value as LibraryState.Ready).library
        assertEquals(BookPlace(1, 60_000), store.state.value.playPlaceOf(again.only(), again))
    }

    // BookReplayTest seeds 76139, 1284: the kept file renamed with its id, then a partial scan hid a sibling. The entry joins
    // by ids alone (M6) only when nothing holds it back, and the absent sibling did, so the renamed file read as a new book.
    @Test
    fun `M6 a stored file absent in this scan never holds back a join by ids, so the renamed kept file keeps its place`() {
        val parts = (1..3).map { song("Audiobooks/Copper Stair/Copper Stair Part $it.m4b", album = "Copper Stair", durationMs = 3_600_000, id = 60L + it) }
        val two = lib(parts.take(2))
        val written = BookState().withPlace(two.only(), on(two.only(), parts[1], 851_000), NOW, two, PlaceWrite.HEARD)
        val renamed = parts[1].copy(ref = SongRef(parts[1].path.replace("Part 2.m4b", "Part 2 r0.m4b"), 62))
        val now = Library.of(listOf(renamed), Settings(), volumes = setOf("/storage/emulated/0"), onDisk = { it == parts[0].path || it == renamed.path })
        assertRead(written.settled(now).read(now), on(now.only(), renamed, 851_000), kind = PlaceKind.DIRECT)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M6 the player resumes a renamed kept file while a partial scan hides a sibling, through the store`() = runTest {
        val parts = (1..3).map { song("Audiobooks/Copper Stair/Copper Stair Part $it.m4b", album = "Copper Stair", durationMs = 3_600_000, id = 60L + it) }
        val two = lib(parts.take(2))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(two))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(two.only(), on(two.only(), parts[1], 851_000), NOW, two, PlaceWrite.HEARD) }
        val renamed = parts[1].copy(ref = SongRef(parts[1].path.replace("Part 2.m4b", "Part 2 r0.m4b"), 62))
        val now = Library.of(listOf(renamed), Settings(), volumes = setOf("/storage/emulated/0"), onDisk = { it == parts[0].path || it == renamed.path })
        reads.value = LibraryState.Ready(now)
        runCurrent()
        assertEquals(on(now.only(), renamed, 851_000), store.state.value.playPlaceOf(now.only(), now))
    }

    // BookReplayTest seed 51511: a finished book, 02 and 03 hidden by a partial scan, moved to the card and back. Its entry
    // carries 02 and 03 on internal storage, back on the disk there, which held it on the card it left for good.
    @Test
    fun `M11 a carried file on the disk the book moves back to never holds its entry on the card it left`() {
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val home = (1..3).map { song("Audiobooks/Tin Roof/0$it.mp3", album = "Tin Roof", id = it.toLong(), durationMs = 1_800_000) }
        val card = home.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), 10L + i)) }
        val back = home.mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 20L + i)) }
        fun first(files: List<Song>, also: String? = null) = Library.of(files.take(1), Settings(), volumes = volumes, onDisk = { path -> path == also || files.any { it.path == path } })
        val (full, partial) = Library.of(home, Settings()) to first(home)
        val again = BookState().finished(full.only(), NOW, full).withChapters(partial.only(), chaptersStamp(home[0]), listOf(Chapter(0, 1_000, "One")), partial)
            .settled(first(card)).settled(first(back))
        assertRead(again.read(first(back)), BookPlace(), finished = true)
        assertEquals(listOf(Chapter(0, 1_000, "One")), bookChapters(first(back).only(), again, first(back)))
        // A carried file still on the card it would leave holds it there: the disk shows no move.
        val whole = Library.of(card, Settings())
        val written = BookState().withPlace(whole.only(), BookPlace(0, 60_000), NOW, whole, PlaceWrite.HEARD).withSpeed(first(card).only(), Speed(1.5f), NOW + 1, first(card))
        assertEquals(written.books.keys, written.settled(first(back, also = card[1].path)).books.keys)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M11 the player resumes a book moved to the card and back while a partial scan hides its later files, through the library read and the store`() = runTest {
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val home = (1..3).map { song("Audiobooks/Tin Roof/0$it.mp3", album = "Tin Roof", id = it.toLong(), durationMs = 1_800_000) }
        val card = home.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), 10L + i)) }
        val back = home.mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 20L + i)) }
        fun read(files: List<Song>, listed: Int = 1) = SongsRead.Songs(files.take(listed), volumes) { path -> files.any { it.path == path } }
        val source = FakeLibrarySource(read(home, listed = 3))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = LibraryRepository(source, flowOf(Settings()), backgroundScope, io = dispatcher, compute = dispatcher)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        store.settle(repository.state, dispatcher)
        runCurrent()
        fun library() = (repository.state.value as LibraryState.Ready).library
        store.change { it.withPlace(library().only(), BookPlace(0, 60_000), NOW, library(), PlaceWrite.HEARD) }
        for (files in listOf(home, card, back)) {
            source.result = read(files)
            repository.refresh()
            runCurrent()
            if (files === home) store.change { it.withSpeed(library().only(), Speed(1.5f), NOW + 1, library()) }
        }
        assertEquals(BookPlace(0, 60_000), store.state.value.playPlaceOf(library().only(), library()))
        assertEquals(1.5f, store.state.value.speedOf(library().only(), library()).speed)
    }

    // M6, "an id another book's entry holds never joins": two books in one folder, a2 renamed and retagged into the other one
    // and played there, then its first book played on and hidden by a partial scan. Only the id of a2 is left to join by.
    @Test
    fun `M6 an entry never joins a book by the id of a file another book's entry holds`() {
        fun night(half: String, name: String, id: Long) = song("Audiobooks/Night Shelf/$name.mp3", album = "Night Shelf $half", id = id, durationMs = 1_800_000)
        val (a1, a2, b1) = listOf(night("A", "a01", 1), night("A", "a02", 2), night("B", "b01", 3))
        val b2 = night("B", "b02", 2)
        fun Library.of(file: Song) = bookOf(file.path)!!
        val both = lib(listOf(a1, a2, b1))
        val retagged = lib(listOf(a1, b1, b2))
        val written = BookState().withPlace(both.of(a1), on(both.of(a1), a2, 50_000), NOW, both, PlaceWrite.HEARD)
            .withPlace(retagged.of(b1), on(retagged.of(b1), b2, 100_000), NOW + 1, retagged, PlaceWrite.HEARD).withPlace(retagged.of(a1), on(retagged.of(a1), a1, 30_000), NOW + 2, retagged, PlaceWrite.HEARD)
        val partial = lib(listOf(b1, b2))
        assertRead(written.settled(partial).read(partial), on(partial.only(), b2, 100_000), kind = PlaceKind.DIRECT)
    }

    // The phone's media index built again numbers its files anew: an id a deleted book noted is another book's file now.
    @Test
    fun `M6 a deleted book's entry never joins a book whose own entry holds the file that has its id now`() {
        fun night(half: String, n: Int, id: Long) = song("Audiobooks/Night Shelf/${half.lowercase()}0$n.mp3", album = "Night Shelf $half", id = id, durationMs = 1_800_000).copy(sizeBytes = (if (half == "A") 1_000L else 2_000L) + n)
        val (a, b) = listOf("A", "B").mapIndexed { i, half -> (1..3).map { night(half, it, 10L * i + it) } }
        val both = lib(a + b)
        val written = BookState().withPlace(both.bookOf(b[0].path)!!, BookPlace(1, 100_000), NOW, both, PlaceWrite.HEARD).withPlace(both.bookOf(a[0].path)!!, BookPlace(0, 20_000), NOW + 1, both, PlaceWrite.HEARD)
        val anew = lib(listOf(night("B", 1, 1), night("B", 2, 7), night("B", 3, 8)))
        assertRead(written.settled(anew).read(anew), BookPlace(1, 100_000), kind = PlaceKind.DIRECT)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M6 the player resumes a book at its own place when one of its files has a deleted book's id now, through the store`() = runTest {
        fun night(half: String, n: Int, id: Long) = song("Audiobooks/Night Shelf/${half.lowercase()}0$n.mp3", album = "Night Shelf $half", id = id, durationMs = 1_800_000).copy(sizeBytes = (if (half == "A") 1_000L else 2_000L) + n)
        val (a, b) = listOf("A", "B").mapIndexed { i, half -> (1..3).map { night(half, it, 10L * i + it) } }
        val both = lib(a + b)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(both))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(both.bookOf(b[0].path)!!, BookPlace(1, 100_000), NOW, both, PlaceWrite.HEARD) }
        store.change { it.withPlace(both.bookOf(a[0].path)!!, BookPlace(0, 20_000), NOW + 1, both, PlaceWrite.HEARD) }
        val anew = lib(listOf(night("B", 1, 1), night("B", 2, 7), night("B", 3, 8)))
        reads.value = LibraryState.Ready(anew)
        runCurrent()
        assertEquals(BookPlace(1, 100_000), store.state.value.playPlaceOf(anew.only(), anew))
    }

    // The same book's own entries never block each other: a part listened to as a book of its own, deleted, then the set's
    // Part 2 renamed onto that path while Part 1 is out of the scan. The set's later place is the file's.
    @Test
    fun `M6 a part's own older entry at the renamed path never keeps the set's later place out`() {
        val parts = (1..2).map { song("Audiobooks/Copper Stair/Copper Stair Part $it.m4b", album = "Copper Stair", durationMs = 3_600_000, id = 60L + it).copy(sizeBytes = 5_000L + it) }
        val old = song("Audiobooks/Copper Stair/Copper Stair 2.m4b", title = "Copper Stair Part 2", album = "Copper Stair", durationMs = 3_600_000, id = 70).copy(sizeBytes = 7_000)
        val renamed = parts[1].copy(ref = SongRef(old.path, 62))
        val (single, set, now) = Triple(lib(listOf(old)), lib(parts), lib(listOf(renamed)))
        val written = BookState().withPlace(single.only(), BookPlace(0, 90_000), NOW, single, PlaceWrite.HEARD).withPlace(set.only(), on(set.only(), parts[1], 851_000), NOW + 1, set, PlaceWrite.HEARD)
        assertRead(written.settled(now).read(now), BookPlace(0, 851_000), kind = PlaceKind.DIRECT)
    }

    // The index built again gave every file of a book the ids a deleted book of as many files noted: nothing moved.
    @Test
    fun `M9 a deleted book never follows as a set onto files their own entry holds at their size, whatever ids they have now`() {
        fun night(half: String, n: Int, id: Long) = song("Audiobooks/Night Shelf/${half.lowercase()}0$n.mp3", album = "Night Shelf $half", id = id, durationMs = 1_800_000).copy(sizeBytes = (if (half == "A") 1_000L else 2_000L) + n)
        val (a, b) = listOf("A", "B").mapIndexed { i, half -> (1..3).map { night(half, it, 10L * i + it) } }
        val both = lib(a + b)
        val written = BookState().withPlace(both.bookOf(b[0].path)!!, BookPlace(1, 100_000), NOW, both, PlaceWrite.HEARD).finished(both.bookOf(a[0].path)!!, NOW + 1, both)
        val anew = lib((1..3).map { night("B", it, it.toLong()) })
        assertRead(written.settled(anew).read(anew), BookPlace(1, 100_000), kind = PlaceKind.DIRECT)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M9 a book whose files have a deleted finished book's ids now is not Finished on its card and plays from its own place, through the store`() = runTest {
        fun night(half: String, n: Int, id: Long) = song("Audiobooks/Night Shelf/${half.lowercase()}0$n.mp3", album = "Night Shelf $half", id = id, durationMs = 1_800_000).copy(sizeBytes = (if (half == "A") 1_000L else 2_000L) + n)
        val (a, b) = listOf("A", "B").mapIndexed { i, half -> (1..3).map { night(half, it, 10L * i + it) } }
        val both = lib(a + b)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(both))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(both.bookOf(b[0].path)!!, BookPlace(1, 100_000), NOW, both, PlaceWrite.HEARD) }
        store.change { it.finished(both.bookOf(a[0].path)!!, NOW + 1, both) }
        val anew = lib((1..3).map { night("B", it, it.toLong()) })
        reads.value = LibraryState.Ready(anew)
        runCurrent()
        assertEquals(BookPlace(1, 100_000), store.state.value.playPlaceOf(anew.only(), anew))
        assertTrue(bookStatus(anew.only(), store.state.value, anew) is BookStatus.Listening)
    }

    // A book copied, the copy listened to, the first one deleted and the copy's folder renamed to its name: the entry left at
    // those paths noted the same sizes, so the copy's entry, played last, still follows; as it does with no size noted.
    @Test
    fun `M9 the newest entry still follows its files onto paths an older entry of the book was left at`() {
        fun tin(folder: String, id: Long) = (1..3).map { song("Audiobooks/$folder/0$it.mp3", album = "Tin Roof", id = id + it, durationMs = 1_800_000).copy(sizeBytes = 3_000L + it) }
        val (first, copy, now) = Triple(lib(tin("Tin Roof", 0)), lib(tin("Tin Roof copy", 20)), lib(tin("Tin Roof", 20)))
        val written = BookState().withPlace(first.only(), BookPlace(0, 60_000), NOW, first, PlaceWrite.HEARD).withPlace(copy.only(), BookPlace(2, 90_000), NOW + 1, copy, PlaceWrite.HEARD)
        assertRead(written.settled(now).read(now), BookPlace(2, 90_000), kind = PlaceKind.DIRECT)
        val unknown = written.copy(books = written.books.mapValues { (_, entry) -> entry.copy(partSizes = emptyList()) })
        assertRead(unknown.settled(now).read(now), BookPlace(2, 90_000), kind = PlaceKind.DIRECT)
    }

    // Early review, finding 1: amber, passed by CD1's own entry, moved with its id to the top of CD3, then CD2's kept file was
    // deleted. Rule B clause 1 from CD2 took amber as the next file; CD1's own place is the resume point past it.
    @Test
    fun `rule B never lands on a file another unfinished piece passed that moved with its id into a later disc`() {
        val (cd1, cd2, cd3) = listOf(listOf("amber", "birch", "cedar"), listOf("delta", "ember"), listOf("fjord", "grove")).mapIndexed { d, words ->
            words.mapIndexed { i, word -> song("Audiobooks/Glass Tide/CD${d + 1}/$word.mp3", album = "Glass Tide", id = 10L * (d + 1) + i, durationMs = 600_000) }
        }
        val all = lib(cd1 + cd2 + cd3)
        val stored = state(piece(cd1, at = cd1[2], ms = 100_000, played = 5), piece(cd2, at = cd2[1], ms = 50_000, played = 10)).settled(all)
        val now = lib(cd1.drop(1) + cd2[0] + cd1[0].copy(ref = SongRef(cd3[0].path.replace("fjord", "amber"), 10), folder = cd3[0].folder) + cd3)
        assertRead(stored.settled(now).read(now), on(now.only(), cd1[2], 100_000), kind = PlaceKind.DIRECT)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `rule B the player starts no file another unfinished piece passed that moved with its id into a later disc, through the store`() = runTest {
        val (cd1, cd2, cd3) = listOf(listOf("amber", "birch", "cedar"), listOf("delta", "ember"), listOf("fjord", "grove")).mapIndexed { d, words ->
            words.mapIndexed { i, word -> song("Audiobooks/Glass Tide/CD${d + 1}/$word.mp3", album = "Glass Tide", id = 10L * (d + 1) + i, durationMs = 600_000) }
        }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = state(piece(cd1, at = cd1[2], ms = 100_000, played = 5), piece(cd2, at = cd2[1], ms = 50_000, played = 10))

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(lib(cd1 + cd2 + cd3)))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        val now = lib(cd1.drop(1) + cd2[0] + cd1[0].copy(ref = SongRef(cd3[0].path.replace("fjord", "amber"), 10), folder = cd3[0].folder) + cd3)
        reads.value = LibraryState.Ready(now)
        runCurrent()
        assertEquals(on(now.only(), cd1[2], 100_000), store.state.value.playPlaceOf(now.only(), now))
    }

    // Early review, finding 4: the book folder renamed while a partial scan hid the kept file. A loose file's old folder is no
    // disc, so the kept file sorted after every loose file, not between its neighbours, and the book read at its end.
    @Test
    fun `E10 a kept loose file hidden as its book folder was renamed sits by its track, so the next file is the place`() {
        fun tin(folder: String) = (1..4).map { song("Audiobooks/$folder/0$it.mp3", album = "Tin Roof", track = it, id = it.toLong(), durationMs = 1_800_000) }
        val (old, now) = lib(tin("Tin Roof")) to lib(tin("Tin Roof m0").filter { it.track != 2 })
        val state = BookState().withPlace(old.only(), BookPlace(1, 60_000), NOW, old, PlaceWrite.HEARD).settled(now)
        assertRead(state.read(now), BookPlace(1, 0), kind = PlaceKind.FALLBACK)
        val (songs, mark) = SongState().withBookmark(old.only().parts[1].ref, 74_000, "Quote")!!
        assertEquals(now.only().parts[1].path to 0L, songs.marksOf(now.only().parts[0].path, now.only(), now, state).single { it.stored?.mark?.id == mark.id }.let { it.song.path to it.mark.positionMs })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `E10 the player goes on to the next loose file when the kept one is hidden as its book folder was renamed, through the store`() = runTest {
        fun tin(folder: String) = (1..4).map { song("Audiobooks/$folder/0$it.mp3", album = "Tin Roof", track = it, id = it.toLong(), durationMs = 1_800_000) }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val (old, now) = lib(tin("Tin Roof")) to lib(tin("Tin Roof m0").filter { it.track != 2 })
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(old))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(old.only(), BookPlace(1, 60_000), NOW, old, PlaceWrite.HEARD) }
        reads.value = LibraryState.Ready(now)
        runCurrent()
        assertEquals(BookPlace(1, 0), store.state.value.playPlaceOf(now.only(), now))
    }

    /** [state], backed up on a phone of [from], restored onto one of [to]. */
    private fun restored(state: BookState, from: List<Song>, to: List<Song>): BookState {
        val stores = MemoryStores()
        runBlocking { RestorePlan(BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(books = state), from)), to).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT) }
        return stores.books
    }

    private fun List<Song>.onCard(): List<Song> = map { it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/BBBB-2222/"), it.ref.mediaStoreId)) }

    // Early review, finding 2: the phone's own copy and the card's came to one id, the later one's old id that very id, so
    // both were stored under it and one was lost.
    @Test
    fun `I4 a restore that brings two copies of a book to one id keeps both entries`() {
        val tin = (1..4).map { song("Audiobooks/Tin Roof/0$it.mp3", album = "Tin Roof", id = it.toLong(), durationMs = 600_000L * it) }
        val card = tin.drop(2).onCard()
        val (first, second) = lib(card) to lib(tin.take(2))
        val stored = BookState().withPlace(first.only(), BookPlace(0, 30_000), NOW, first, PlaceWrite.HEARD).withPlace(second.only(), BookPlace(1, 90_000), NOW + 1, second, PlaceWrite.HEARD)
        val books = restored(stored, card + tin.take(2), tin)
        assertEquals(stored.books.keys, books.books.keys)
        val phone = lib(tin)
        assertRead(books.settled(phone).read(phone), BookPlace(1, 90_000), kind = PlaceKind.DIRECT)
    }

    // Early review, finding 2 (M13): the card book's files are not here, and another of its songs shows the card's folders
    // on the phone's own storage, where the phone's own copy has its entry.
    @Test
    fun `M13 a written entry never goes along a move onto another restored entry's id`() {
        val tin = (1..4).map { song("Audiobooks/Tin Roof/0$it.mp3", album = "Tin Roof", id = it.toLong(), durationMs = 600_000L * it) }
        val keeper = song("Audiobooks/Lantern Keeper.m4b", id = 40)
        val card = (tin.drop(2) + keeper).onCard()
        val (first, second) = lib(card) to lib(tin.take(2))
        val stored = BookState().withPlace(first.bookOf(card[0].path)!!, BookPlace(0, 30_000), NOW, first, PlaceWrite.HEARD).withPlace(first.bookOf(card[2].path)!!, BookPlace(0, 5_000), NOW, first, PlaceWrite.HEARD)
            .withPlace(second.only(), BookPlace(1, 90_000), NOW + 1, second, PlaceWrite.HEARD)
        val books = restored(stored, card + tin.take(2), tin.take(2) + keeper)
        assertEquals(stored.books.getValue(first.bookOf(card[0].path)!!.id).parts, books.books[first.bookOf(card[0].path)!!.id]?.parts)
        val phone = lib(tin.take(2) + keeper)
        assertRead(books.settled(phone).read(phone, phone.bookOf(tin[0].path)!!), BookPlace(1, 90_000), kind = PlaceKind.DIRECT)
    }

    /** Glass Tide, Lantern Keeper and Paper Moon on a card, each played there: the state, the card's files and Glass Tide's id. */
    private fun cardBooks(): Triple<BookState, List<Song>, String> {
        val tide = (1..2).map { song("Audiobooks/Glass Tide/b0$it.mp3", title = "Glass Tide B$it", album = "Glass Tide B", id = 30L + it) }
        val card = (tide + song("Audiobooks/Lantern Keeper.m4b", id = 40) + song("Audiobooks/Paper Moon.m4b", id = 41)).onCard()
        val listed = lib(card)
        return Triple(listed.books.fold(BookState()) { state, book -> state.withPlace(book, BookPlace(book.parts.lastIndex, 60_000), NOW, listed, PlaceWrite.HEARD) }, card, listed.bookOf(card[0].path)!!.id)
    }

    // M13's other refusals: the entry stays as it was written, under the card.
    @Test
    fun `M13 a written entry stays as written with two moves or with a moved path on another song`() {
        val (stored, card, id) = cardBooks()
        val (keeper, moon) = song("Audiobooks/Lantern Keeper.m4b", id = 40) to song("Audiobooks/Paper Moon.m4b", id = 41)
        fun kept(state: BookState) = state.books[id]?.let { it.parts to it.partPath }
        val moved = moon.copy(ref = SongRef(moon.path.replace("/Audiobooks/", "/Spoken/Audiobooks/"), 41), folder = "Spoken/Audiobooks/")
        assertEquals(kept(stored), kept(restored(stored, card, listOf(keeper, moved))))
        val another = song("Audiobooks/Glass Tide/b02.mp3", title = "Copper Stair", album = "Copper Stair", id = 50, durationMs = 900_000)
        assertEquals(kept(stored), kept(restored(stored, card, listOf(keeper, moon, another))))
    }

    // Early review, finding 3: a kept file now in another book (E14) is in no stored list, so it can sit outside the folder moved.
    @Test
    fun `M13 a written entry stays as written when its kept file sits outside the folder moved`() {
        val (stored, card, id) = cardBooks()
        val outside = stored.copy(books = stored.books + (id to stored.books.getValue(id).copy(partPath = "${VOLUME}Audiobooks/Night Shelf/b02.mp3")))
        val books = restored(outside, card, listOf(song("Audiobooks/Lantern Keeper.m4b", id = 40), song("Audiobooks/Paper Moon.m4b", id = 41)))
        assertEquals(outside.books.getValue(id).let { it.parts to it.partPath }, books.books[id]?.let { it.parts to it.partPath })
    }

    // M12: a file the matcher gave to another path of the backup is that one's, however alike by its path and tags.
    @Test
    fun `M12 a restore never finds a book's file on a song another path of the backup has`() {
        val gone = song("Audiobooks/Harbour Steps/Disc 1/01.mp3", album = "Harbour Steps", track = 1, disc = 1, id = 1, durationMs = 1_800_000)
        val here = song("Spoken/Audiobooks/Harbour Steps/Disc 1/01.mp3", album = "Harbour Steps", track = 1, disc = 1, id = 2, durationMs = 1_800_000)
        val books = restored(state(piece(listOf(here), at = here, ms = 60_000, played = 10), piece(listOf(gone), at = gone, ms = 900_000, played = 20)), listOf(gone, here), listOf(here))
        val phone = lib(listOf(here))
        assertRead(books.settled(phone).read(phone), BookPlace(0, 60_000), kind = PlaceKind.DIRECT)
    }

    // Two discs ripped alike: 01.mp3 of each has one name and size. The book folder renamed while a partial scan hid CD2/01,
    // the kept file: settle took the one 01.mp3 listed, CD1's, for it too, so the place went back onto CD1's audio.
    @Test
    fun `M4 settle never finds a hidden file on another file of its name and size that an id finds`() {
        fun tin(folder: String) = (1..2).flatMap { d -> (1..2).map { song("Audiobooks/$folder/CD$d/0$it.mp3", title = "Tin Roof $d.$it", album = "Tin Roof", track = it, disc = d, id = 10L * d + it, durationMs = 1_800_000).copy(sizeBytes = 3_000L + it) } }
        val (old, now) = lib(tin("Tin Roof")) to lib(tin("Tin Roof m0").filter { it.disc != 2 || it.track != 1 })
        val state = BookState().withPlace(old.only(), BookPlace(2, 60_000), NOW, old, PlaceWrite.HEARD).settled(now)
        val parts = state.books.getValue(now.only().id).parts
        assertEquals(parts.distinct(), parts)
        assertRead(state.read(now), BookPlace(2, 0), kind = PlaceKind.FALLBACK)
        // Moved to the card with new ids, only CD1/01 listed: both discs' 01.mp3 would take it, so neither does and nothing moves.
        val card = lib(tin("Tin Roof").take(1).map { it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), 31)) })
        val both = Library.of(card.all, Settings(), volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111"))
        val written = BookState().withPlace(old.only(), BookPlace(2, 60_000), NOW, old, PlaceWrite.HEARD)
        assertEquals(written.books, written.settled(both).books)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M4 the player never goes back to a disc's file alike the kept one hidden as the book folder was renamed, through the store`() = runTest {
        fun tin(folder: String) = (1..2).flatMap { d -> (1..2).map { song("Audiobooks/$folder/CD$d/0$it.mp3", title = "Tin Roof $d.$it", album = "Tin Roof", track = it, disc = d, id = 10L * d + it, durationMs = 1_800_000).copy(sizeBytes = 3_000L + it) } }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        val (old, now) = lib(tin("Tin Roof")) to lib(tin("Tin Roof m0").filter { it.disc != 2 || it.track != 1 })
        val reads = MutableStateFlow<LibraryState>(LibraryState.Ready(old))
        store.settle(reads, StandardTestDispatcher(testScheduler))
        runCurrent()
        store.change { it.withPlace(old.only(), BookPlace(2, 60_000), NOW, old, PlaceWrite.HEARD) }
        reads.value = LibraryState.Ready(now)
        runCurrent()
        assertEquals(BookPlace(2, 0), store.state.value.playPlaceOf(now.only(), now))
    }

    // M13: a path a write carried is one of the entry's parts too, so on a song of this phone it stops the move. One a move
    // left in carried alone (settled() moves the parts only) holds no file, so it stops nothing and claims nothing.
    @Test
    fun `M13 a written entry's carried path never claims another book's song on the phone`() {
        val (played, card, id) = cardBooks()
        val without = lib(card.filter { !it.path.endsWith("b02.mp3") })
        val stored = played.markFinished(without.bookOf(card[0].path)!!, NOW + 1, without)
        val entry = stored.books.getValue(id)
        assertEquals(setOf(card[1].path), entry.carried)
        val another = song("Audiobooks/Glass Tide/b02.mp3", title = "Copper Stair", album = "Copper Stair", id = 50, durationMs = 900_000)
        val here = listOf(song("Audiobooks/Lantern Keeper.m4b", id = 40), song("Audiobooks/Paper Moon.m4b", id = 41), another)
        val phone = lib(here)
        val alone = stored.copy(books = stored.books + (id to entry.copy(parts = entry.parts.take(1), partIds = emptyList(), partSizes = emptyList())))
        val (kept, moved) = restored(stored, card, here) to restored(alone, card, here)
        assertEquals(entry.parts to entry.carried, kept.books[id]?.let { it.parts to it.carried })
        assertEquals(listOf(another.path.replace("b02", "b01")), moved.books[id.replace("/storage/BBBB-2222/", VOLUME)]?.parts)
        for (state in listOf(kept, moved)) {
            val read = state.settled(phone).readOf(phone.bookOf(another.path)!!, phone)
            assertEquals(listOf(BookPlace(), false, null), listOf(read.place, read.finished, read.playedAt))
        }
    }

    /**
     * A book on the phone's storage and the card, through the library read and the store: each stop moves it to a root with
     * new ids ([sameIds]: its own), lists its first files only, and plays to a place there (null: nothing played). [on]: the
     * files on the disk at a stop, when not all. The state and the last library.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.trips(
        files: List<Song>, vararg stops: Triple<String, Int, BookPlace?>, first: BookState = BookState(), pulledLast: Boolean = false, sameIds: Boolean = false,
        on: (Int, List<Song>) -> List<Song> = { _, all -> all }, size: (Int, Song) -> Long = { _, file -> file.sizeBytes }, act: BookState.(Book, BookPlace, Long, Library) -> BookState = { book, place, now, library -> withPlace(book, place, now, library, PlaceWrite.HEARD) },
    ): Pair<BookState, Library> {
        val source = FakeLibrarySource(SongsRead.Songs(emptyList()))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = LibraryRepository(source, flowOf(Settings()), backgroundScope, io = dispatcher, compute = dispatcher)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = first

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        store.settle(repository.state, dispatcher)
        stops.forEachIndexed { n, (root, listed, place) ->
            val there = on(n, files).mapIndexed { i, file -> file.copy(ref = SongRef(file.path.replace(VOLUME, root), file.ref.mediaStoreId?.takeIf { sameIds } ?: (1_000L * n + i)), sizeBytes = size(n, file)) }
            val volumes = setOf("/storage/emulated/0") + if (pulledLast && n == stops.lastIndex) emptySet() else setOf("/storage/AAAA-1111")
            source.result = SongsRead.Songs(there.take(listed), volumes) { path -> there.any { it.path == path } }
            repository.refresh()
            runCurrent()
            val library = (repository.state.value as LibraryState.Ready).library
            place?.let { at -> store.change { it.act(library.only(), at, NOW + n, library) } }
        }
        return store.state.value to (repository.state.value as LibraryState.Ready).library
    }

    private val tinOnPhone = (1..3).map { song("Audiobooks/Tin Roof/0$it.mp3", album = "Tin Roof", track = it, durationMs = 1_800_000).copy(sizeBytes = 3_000L + it) }

    private fun assertPlays(place: BookPlace?, now: Pair<BookState, Library>) = assertEquals(place, now.first.playPlaceOf(now.second.only(), now.second))

    @Test
    fun `M11 a book played further on the card resumes there once moved back`() = runTest {
        assertPlays(BookPlace(1, 90_000), trips(tinOnPhone, Triple(VOLUME, 3, BookPlace(0, 60_000)), Triple(CARD, 3, BookPlace(1, 90_000)), Triple(VOLUME, 3, null)))
    }

    // The card's first scan listed 01 only: settle moved the entry's 01, its 02 and 03 stayed on the phone's storage and were
    // carried, so once back the entry was in use there and never moved, its kept file gone: the book went on at 03.
    @Test
    fun `M14 a book played further on the card, its first scan there partial, resumes there once moved back`() = runTest {
        assertPlays(BookPlace(1, 90_000), trips(tinOnPhone, Triple(VOLUME, 3, BookPlace(0, 60_000)), Triple(CARD, 1, BookPlace(0, 120_000)), Triple(CARD, 3, BookPlace(1, 90_000)), Triple(VOLUME, 3, null)))
        val (state, library) = trips(tinOnPhone, Triple(VOLUME, 3, BookPlace(0, 60_000)), Triple(CARD, 1, BookPlace(0, 120_000)), Triple(CARD, 3, null), Triple(VOLUME, 3, null))
        val place = state.playPlaceOf(library.only(), library)
        assertEquals(BookPlace(0, 120_000), place)
        assertEquals(0 to 120_000L, bookNow(library.only(), place!!.partIndex, place.positionMs, state, library).let { it.chapter to it.bookMs })
    }

    @Test
    fun `M14 a book finished on the card, its first scan there partial, is Finished once moved back`() = runTest {
        val (state, library) = trips(
            tinOnPhone, Triple(VOLUME, 3, BookPlace(0, 60_000)), Triple(CARD, 1, BookPlace(0, 120_000)), Triple(CARD, 3, BookPlace(2, 0)), Triple(VOLUME, 3, null),
            act = { book, place, now, at -> if (place.partIndex == 2) finished(book, now, at) else withPlace(book, place, now, at, PlaceWrite.HEARD) },
        )
        assertRead(state.read(library), BookPlace(), finished = true)
    }

    // The same path below the storage root with another size, or with a size not known, is not the file: rule B, as before.
    @Test
    fun `M14 a file of another size, or of a size not known, at the same path on the other volume is not the kept one`() = runTest {
        val files = tinOnPhone.map { it.copy(track = null) }
        val stops = arrayOf(Triple(VOLUME, 3, BookPlace(0, 60_000)), Triple(CARD, 1, BookPlace(0, 120_000)))
        assertPlays(BookPlace(1, 0), trips(files, *stops, Triple(VOLUME, 3, null), size = { n, file -> if (n == 2) file.sizeBytes + 500 else file.sizeBytes }))
        val unknown = trips(files, *stops).first.let { state -> state.copy(books = state.books.mapValues { (_, entry) -> entry.copy(partSizes = entry.parts.map { 0L }) }) }
        assertPlays(BookPlace(1, 0), trips(files, Triple(VOLUME, 3, null), Triple(VOLUME, 3, null), first = unknown, size = { _, _ -> 0 }))
    }

    // CD1/02 and CD2/02 ripped alike, one size: each is found at its own whole path only.
    @Test
    fun `M14 two discs' files alike are each found at their own path on the other volume`() = runTest {
        val discs = (1..2).flatMap { d -> (1..2).map { song("Audiobooks/Tin Roof/CD$d/0$it.mp3", album = "Tin Roof", track = it, disc = d, durationMs = 1_800_000).copy(sizeBytes = if (it == 2) 3_000 else 3_000L + d) } }
        assertPlays(BookPlace(1, 90_000), trips(discs, Triple(VOLUME, 4, BookPlace(0, 60_000)), Triple(CARD, 3, BookPlace(1, 90_000)), Triple(VOLUME, 4, null)))
    }

    @Test
    fun `M14 an older entry of the book at the old paths never takes the place from the newest`() = runTest {
        val played = trips(tinOnPhone, Triple(VOLUME, 3, BookPlace(0, 60_000)), Triple(CARD, 1, BookPlace(0, 120_000))).first
        val home = lib(tinOnPhone)
        val stale = BookState().withPlace(home.only(), BookPlace(0, 60_000), NOW - 1, home, PlaceWrite.HEARD)
        assertPlays(BookPlace(0, 120_000), trips(tinOnPhone, Triple(VOLUME, 3, null), first = played.copy(books = played.books + stale.books)))
    }

    // Played on at home after that, then to the card once more: the place is the latest, whether its scan is whole or partial
    // first. The entry its files left must not stay under the card's id with its older place.
    @Test
    fun `M14 a book played on at home is read at that place when moved to the card again`() = runTest {
        val stops = arrayOf(Triple(VOLUME, 3, BookPlace(0, 60_000)), Triple(CARD, 1, BookPlace(0, 120_000)), Triple(VOLUME, 3, BookPlace(2, 30_000)))
        assertPlays(BookPlace(2, 30_000), trips(tinOnPhone, *stops, Triple(CARD, 3, null)))
        assertPlays(BookPlace(2, 30_000), trips(tinOnPhone, *stops, Triple(CARD, 1, null), Triple(CARD, 3, null)))
    }

    private val twoDiscs = (1..2).flatMap { d -> (1..2).map { song("Audiobooks/Tin Roof/CD$d/0$it.mp3", album = "Tin Roof", track = it, disc = d, durationMs = 1_800_000).copy(sizeBytes = 3_000) } }

    // The two discs' files alike, so settle never moved the phone's entry (M4) and the card's is another: no file of it is
    // listed once back, each is found by its whole path, so it is a piece of the book and the latest played gives the place.
    @Test
    fun `M14 an entry on the card beside the book's older one is read once moved back, its place and Finished`() = runTest {
        val stops = arrayOf(Triple(VOLUME, 4, BookPlace(0, 60_000)), Triple(CARD, 1, BookPlace(0, 120_000)), Triple(CARD, 4, BookPlace(2, 90_000)), Triple(VOLUME, 4, null))
        assertPlays(BookPlace(2, 90_000), trips(twoDiscs, *stops))
        // Home and the card out before the next read: the place is still the card's.
        assertPlays(BookPlace(2, 90_000), trips(twoDiscs, *stops, pulledLast = true))
        val (state, library) = trips(twoDiscs, *stops, act = { book, place, now, at -> if (place.partIndex == 2) finished(book, now, at) else withPlace(book, place, now, at, PlaceWrite.HEARD) })
        assertRead(state.read(library), BookPlace(), finished = true)
    }

    private val harbour = (1..3).map { song("Audiobooks/Harbour Steps/0$it.mp3", album = "Harbour Steps", track = it, durationMs = 18_000_000).copy(sizeBytes = 7_000L + it) }

    /** Both copies of Harbour Steps, the phone's at 10 min and the card's later at 5 h and 1.5x, or finished there; with the libraries of both and of the phone's alone. */
    private fun copies(finished: Boolean = false): Triple<BookState, Library, Library> {
        val home = harbour.mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 1L + i)) }
        val card = harbour.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 11L + i)) }
        val both = Library.of(home + card, Settings(), volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111"), onDisk = { true })
        val out = Library.of(home, Settings(), volumes = setOf("/storage/emulated/0"), onDisk = { !it.startsWith(CARD) })
        val (phones, cards) = both.bookOf(home[0].path)!! to both.bookOf(card[0].path)!!
        val played = BookState().settled(both).withPlace(phones, BookPlace(0, 600_000), NOW, both, PlaceWrite.HEARD).withSpeed(cards, Speed(1.5f), NOW + 1, both)
        return Triple(if (finished) played.finished(cards, NOW + 2, both) else played.withPlace(cards, BookPlace(1, 0), NOW + 2, both, PlaceWrite.HEARD), both, out)
    }

    // Council r2 B1: the copy changed last held the files, so the copy played later gave no place, and settle kept the other.
    @Test
    fun `M14 R6 the copy played last gives the place once the other, changed later, is deleted, before and after settle`() {
        val home = harbour.mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 1L + i)) }
        val card = harbour.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 11L + i)) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(home + card, Settings(), volumes = volumes, onDisk = { true })
        val left = Library.of(home, Settings(), volumes = volumes, onDisk = { !it.startsWith(CARD) })
        val (phones, cards) = both.bookOf(home[0].path)!! to both.bookOf(card[0].path)!!
        // One copy to 1:00, the other to 5:00:00 later, then the first one's speed changed; the card's copy then deleted.
        for ((first, last) in listOf(cards to phones, phones to cards)) {
            val state = BookState().settled(both).withPlace(first, BookPlace(0, 60_000), NOW, both, PlaceWrite.HEARD).withPlace(last, BookPlace(1, 0), NOW + 1, both, PlaceWrite.HEARD).withSpeed(first, Speed(1.5f), NOW + 3, both)
            assertEquals(listOf(BookPlace(1, 0), BookPlace(1, 0)), listOf(state, state.settled(left)).map { it.playPlaceOf(left.only(), left) })
        }
    }

    // R6 split: the card's speed set after the phone's wins, and a later place save on the phone does not override it.
    @Test
    fun `M14 R6 the speed set last is read wherever the place comes from, before and after settle`() {
        val home = harbour.mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 1L + i)) }
        val card = harbour.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 11L + i)) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(home + card, Settings(), volumes = volumes, onDisk = { true })
        val left = Library.of(home, Settings(), volumes = volumes, onDisk = { !it.startsWith(CARD) })
        val (phones, cards) = both.bookOf(home[0].path)!! to both.bookOf(card[0].path)!!
        val set = BookState().settled(both).withPlace(phones, BookPlace(0, 60_000), NOW, both, PlaceWrite.HEARD).withSpeed(phones, Speed(1.25f), NOW + 1, both)
            .withPlace(cards, BookPlace(1, 0), NOW + 2, both, PlaceWrite.HEARD).withSpeed(cards, Speed(2f), NOW + 3, both)
        for ((state, place) in listOf(set to BookPlace(1, 0), set.withPlace(phones, BookPlace(2, 0), NOW + 4, both, PlaceWrite.HEARD) to BookPlace(2, 0))) {
            assertEquals(List(2) { place to 2f }, listOf(state, state.settled(left)).map { it.playPlaceOf(left.only(), left) to it.readOf(left.only(), left).speed.speed })
        }
    }

    // Council r3 (Opus B2): copies one file apart were no copies, so the phone's earlier place came first, settle deleted the
    // card's later one, and a partial scan that had not listed the third file flipped it back (R13).
    @Test
    fun `R13 copies one file apart read the place played last and the speed set last, before and after settle, a partial scan too`() {
        val home = harbour.mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 1L + i)) }
        val card = harbour.take(2).mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 11L + i)) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(home + card, Settings(), volumes = volumes, onDisk = { true })
        val left = Library.of(home, Settings(), volumes = volumes, onDisk = { !it.startsWith(CARD) })
        val partial = Library.of(home.take(2), Settings(), volumes = volumes, onDisk = { !it.startsWith(CARD) })
        val (phones, cards) = checkNotNull(both.bookOf(home[0].path)) to checkNotNull(both.bookOf(card[0].path))
        val state = BookState().withPlace(phones, BookPlace(0, 60_000), NOW + 1, both, PlaceWrite.HEARD).withPlace(cards, BookPlace(1, 300_000), NOW + 3, both, PlaceWrite.HEARD).withSpeed(phones, Speed(1.5f), NOW + 4, both)
        val reads = listOf(left, partial).flatMap { at -> listOf(state, state.settled(at), state.settled(left)).map { it.playPlaceOf(at.only(), at) to it.readOf(at.only(), at).speed.speed } }
        assertEquals(List(6) { BookPlace(1, 300_000) to 1.5f }, reads)
    }

    // R13: settle keeps an entry played later than the one it keeps, here behind a Start over on the copy played earlier.
    @Test
    fun `R13 settle never deletes a copy played later than the one it keeps`() {
        val keeper = song("Audiobooks/Lantern Keeper.m4b", durationMs = 3_600_000).copy(sizeBytes = 9_000)
        val (before, after, home) = homeAgain(keeper, { book, at -> withPlace(book, BookPlace(0, 60_000), NOW, at, PlaceWrite.HEARD) }, later = { book, at -> startOver(book, NOW + 10, at) })
        assertEquals(before.books.keys, after.books.keys)
        assertEquals(BookPlace(), after.playPlaceOf(home.only(), home))
    }

    // Seed 81: 4.6.0's one entry over loose files that are books of their own today. A chapters write copies its played time,
    // so on that tie the Mark finished written later comes first (R6, then the latest activity).
    @Test
    fun `M14 R6 a loose book marked finished beside 4_6_0's shared entry of the same played time stays Finished`() {
        val loose = listOf("", " Tales", " Notes").mapIndexed { i, it -> song("Audiobooks/Lantern Road$it.mp3", genre = "Audiobook", id = 31L + i, durationMs = 3_600_000).copy(sizeBytes = 6_000L + i) }
        val library = lib(loose)
        val tales = checkNotNull(library.bookOf(loose[1].path))
        val state = state(piece(loose, played = NOW - 10))
            .withChapters(tales, chaptersStamp(tales.parts.single()), listOf(Chapter(0, 1_000, "One")), library).markFinished(tales, NOW, library)
        assertEquals(true, state.readOf(tales, library).finished)
    }

    // 100k seed 43944: 4.6.0's entry over two loose files on the card, played; one moved to the phone and marked finished
    // there, then the other moved to a folder of its own with its id, so the phone's file is the twin of the first (M14).
    // Both entries hold it, and Mark finished is the later act.
    @Test
    fun `M14 R6 a loose book marked finished beside 4_6_0's played entry stays Finished once a move makes them copies`() {
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val card = listOf("Audiobooks/Glass Tide", "Audiobooks/Glass Tide Tales", "Audiobooks m0/Glass Tide Tales").mapIndexed { i, it ->
            song("$it.mp3", genre = "Audiobook", id = 3L + minOf(i, 1), durationMs = 3_600_000).copy(sizeBytes = 6_000L + minOf(i, 1)).let { song -> song.copy(ref = SongRef(song.path.replace(VOLUME, CARD), 3L + minOf(i, 1))) }
        }
        val phone = song("Audiobooks/Glass Tide.mp3", genre = "Audiobook", id = 5, durationMs = 3_600_000).copy(sizeBytes = 6_000L)
        val (home, moved) = listOf(card[1], card[2]).map { Library.of(listOf(phone, it), Settings(), volumes = volumes, onDisk = { path -> path != card[0].path }) }
        val glassTide = checkNotNull(home.bookOf(phone.path))
        val state = state(piece(card.take(2), played = NOW - 10, speed = 1.5f)).settled(home).markFinished(glassTide, NOW, home)
        assertEquals(listOf(true, true), listOf(state to home, state.settled(moved) to moved).map { (it, library) -> it.readOf(checkNotNull(library.bookOf(phone.path)), library).finished })
    }

    // Council r3 (Grok B1): the phone's clock set back. A write stamps after the book's latest time, so the entry under the
    // book's id stays the latest and the other copy's older place or speed never comes back (R11).
    @Test
    fun `R11 a write after the clock is set back keeps the phone copy's later place and the speed set last, before and after settle`() {
        val keeper = song("Audiobooks/Lantern Keeper.m4b", durationMs = 3_600_000).copy(sizeBytes = 9_000)
        val (phone, card) = keeper.copy(ref = SongRef(keeper.path, 1)) to keeper.copy(ref = SongRef(keeper.path.replace(VOLUME, CARD), 2))
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(listOf(phone, card), Settings(), volumes = volumes, onDisk = { true })
        val left = Library.of(listOf(phone), Settings(), volumes = volumes, onDisk = { it == phone.path })
        val cards = checkNotNull(both.bookOf(card.path))
        val placed = BookState().withPlace(cards, BookPlace(0, 300_000), NOW + 2_000, both, PlaceWrite.HEARD).withPlace(left.only(), BookPlace(0, 360_000), NOW + 3_000, left, PlaceWrite.HEARD)
            .withPlace(left.only(), BookPlace(0, 360_000), NOW + 1_000, left, PlaceWrite.HEARD)
        val sped = BookState().withSpeed(cards, Speed(1.5f), NOW + 5_000, both).withSpeed(left.only(), Speed(2f), NOW + 1_000, left)
        assertEquals(List(2) { BookPlace(0, 360_000) }, listOf(placed, placed.settled(left)).map { it.playPlaceOf(left.only(), left) })
        assertEquals(List(2) { 2f }, listOf(sped, sped.settled(left)).map { it.readOf(left.only(), left).speed.speed })
    }

    // 20k seeds 6129, 707, 11373: the 2x set while both copies are in, so the card's entry is another book's then; it joins once the card is out.
    @Test
    fun `R11 a speed set on one copy after the clock is set back, while the other copy is still in, is read once that copy is out`() {
        val keeper = song("Audiobooks/Lantern Keeper.m4b", durationMs = 3_600_000).copy(sizeBytes = 9_000)
        val (phone, card) = keeper.copy(ref = SongRef(keeper.path, 1)) to keeper.copy(ref = SongRef(keeper.path.replace(VOLUME, CARD), 2))
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(listOf(phone, card), Settings(), volumes = volumes, onDisk = { true })
        val left = Library.of(listOf(phone), Settings(), volumes = volumes, onDisk = { it == phone.path })
        val sped = BookState().withSpeed(checkNotNull(both.bookOf(card.path)), Speed(1.5f), NOW + 5_000, both).withSpeed(checkNotNull(both.bookOf(phone.path)), Speed(2f), NOW + 1_000, both)
        assertEquals(List(2) { 2f }, listOf(sped, sped.settled(left)).map { it.readOf(left.only(), left).speed.speed })
    }

    // 100k seeds 6008, 8164, 47793: the card part's entry supersedes the phone part's, which superseded the folder's. The folder's
    // is no copy of the card part's, or the phone part's, written between, came first and the write on the card was lost.
    @Test
    fun `M14 R6 a speed, Mark finished or chapters written on a part moved to the card are read beside the entries it supersedes`() {
        val parts = tinRoof("m4b", 3)
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val all = Library.of(parts, Settings(), volumes = volumes, onDisk = { true })
        val phone = Library.of(listOf(parts[1]), Settings(), volumes = volumes, onDisk = { it != parts[0].path })
        val card = Library.of(listOf(parts[1].copy(ref = SongRef(parts[1].path.replace(VOLUME, CARD), 31))), Settings(), volumes = volumes, onDisk = { it.startsWith(CARD) })
        val book = card.only()
        val moved = BookState().withPlace(all.only(), BookPlace(0, 256_000), NOW, all, PlaceWrite.HEARD).withSpeed(phone.only(), Speed(2f), NOW + 1, phone)
        val chapters = listOf(Chapter(0, 1_000, "One"))
        val read = Triple(
            moved.withSpeed(book, Speed(0.75f), NOW + 2, card).readOf(book, card).speed.speed,
            moved.markFinished(book, NOW + 2, card).readOf(book, card).finished,
            bookChapters(book, moved.withChapters(book, chaptersStamp(book.parts.single()), chapters, card), card),
        )
        assertEquals(Triple(0.75f, true, chapters), read)
    }

    // 100k seed 47793: a played folder entry started over, then two parts each read alone in a partial scan, each written.
    @Test
    fun `M14 R6 a part's chapters written after Start over are read beside the entries it supersedes`() {
        val parts = tinRoof("m4b", 3)
        val all = lib(parts)
        val (second, first) = lib(listOf(parts[1])) to lib(listOf(parts[0]))
        val chapters = listOf(Chapter(0, 1_000, "One"))
        val state = BookState().withPlace(all.only(), BookPlace(0, 60_000), NOW, all, PlaceWrite.HEARD).startOver(all.only(), NOW + 1, all).withSpeed(second.only(), Speed(1.5f), NOW + 2, second)
            .startOver(first.only(), NOW + 3, first).withChapters(first.only(), chaptersStamp(parts[0]), chapters, first)
        assertEquals(chapters, bookChapters(first.only(), state, first))
    }

    // 100k seed 33285: a finished folder book's first part started over alone in a partial scan, then moved to the card.
    @Test
    fun `M14 R6 a part's chapters written on the card are read after an older entry its copy supersedes`() {
        val parts = tinRoof("m4b", 2)
        val (all, first) = lib(parts) to lib(listOf(parts[0]))
        val card = Library.of(listOf(parts[0].copy(ref = SongRef(parts[0].path.replace(VOLUME, CARD), 14))), Settings(), volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111"), onDisk = { it.startsWith(CARD) })
        val book = card.only()
        val chapters = listOf(Chapter(0, 1_000, "One"))
        val state = BookState().withPlace(all.only(), BookPlace(0, 231_000), NOW, all, PlaceWrite.HEARD).markFinished(all.only(), NOW + 1, all).startOver(first.only(), NOW + 2, first)
            .withChapters(book, chaptersStamp(book.parts.single()), chapters, card)
        assertEquals(chapters, bookChapters(book, state, card))
    }

    // 100k seed 41467: a part's speed set while a partial scan left it alone, then its folder book marked finished without it.
    @Test
    fun `R6 a speed set on a part a partial scan left out is the book's once it is back`() {
        val parts = tinRoof("m4b", 3)
        val (all, third, two) = Triple(lib(parts), lib(listOf(parts[2])), lib(parts.take(2)))
        val state = BookState().withSpeed(third.only(), Speed(1.5f), NOW, third).markFinished(two.only(), NOW + 1, two)
        val played = state.withPlace(all.only(), BookPlace(0, 658_000), NOW + 2, all, PlaceWrite.HEARD)
        assertEquals(List(3) { 1.5f }, listOf(state, played, played.settled(all)).map { it.readOf(all.only(), all).speed.speed })
    }

    private fun readAt(state: BookState, library: Library, root: String) = state.readOf(library.books.single { it.parts[0].path.startsWith(root) }, library)

    // X4 and M14: two copies are two books while both are listed. The card out, the phone's copy goes on from the later place,
    // and nothing the card's copy had is lost by a write meanwhile, nor anything of either without one.
    @Test
    fun `M14 X4 a copy on a card taken out is read by the phone's copy and loses nothing once back`() {
        val (state, both, out) = copies()
        val away = state.settled(out)
        assertEquals(state.books, away.books)
        assertRead(readAt(away, out, VOLUME), BookPlace(1, 0))
        assertEquals(1.5f, readAt(away, out, VOLUME).speed.speed)
        val back = away.settled(both)
        for (root in listOf(VOLUME, CARD)) assertEquals(readAt(state, both, root), readAt(back, both, root))
        val played = away.withPlace(out.only(), BookPlace(1, 600_000), NOW + 3, out, PlaceWrite.HEARD).settled(both)
        assertEquals(readAt(state, both, CARD), readAt(played, both, CARD))
        assertRead(readAt(played, both, VOLUME), BookPlace(1, 600_000))
        assertEquals(1.5f, readAt(played, both, VOLUME).speed.speed)
    }

    @Test
    fun `M14 X4 a copy finished on a card taken out stays Finished once back, whatever the phone's copy does meanwhile`() {
        val (state, both, out) = copies(finished = true)
        val away = state.settled(out)
        assertEquals(state.books, away.books)
        assertRead(readAt(away, out, VOLUME), BookPlace(), finished = true)
        assertEquals(1.5f, readAt(away, out, VOLUME).speed.speed)
        val back = away.settled(both)
        for (root in listOf(VOLUME, CARD)) assertEquals(readAt(state, both, root), readAt(back, both, root))
        val changed = away.withSpeed(out.only(), Speed(1.25f), NOW + 3, out).settled(both)
        assertEquals(readAt(state, both, CARD), readAt(changed, both, CARD))
        assertRead(readAt(changed, both, VOLUME), BookPlace(), finished = true)
        assertEquals(1.25f, readAt(changed, both, VOLUME).speed.speed)
    }

    // An entry found in two listed books joins neither, its kept file found or not. One file found in one book is enough: the
    // kept one gone, it goes on at the first file not passed (rule B), not its own, never 01 again.
    @Test
    fun `M14 an entry whose files are in two books is a piece of none, one with a file in one book is a piece of it`() {
        fun on(root: String, files: List<Song> = harbour) = files.map { it.copy(ref = SongRef(it.path.replace(VOLUME, root), null)) }
        val other = "/storage/BBBB-2222/"
        val card = lib(on(CARD))
        val written = BookState().withPlace(card.only(), BookPlace(1, 90_000), NOW, card, PlaceWrite.HEARD)
        val two = Library.of(harbour + on(other), Settings(), volumes = setOf("/storage/emulated/0", "/storage/BBBB-2222"))
        for (root in listOf(VOLUME, other)) assertEquals(null, readAt(written, two, root).playedAt)
        val split = Library.of(harbour.take(2) + on(other, harbour.drop(2)), Settings(), volumes = setOf("/storage/emulated/0", "/storage/BBBB-2222"))
        for (root in listOf(VOLUME, other)) assertEquals(null, readAt(written, split, root).playedAt)
        // A carried path was no file of the book at its write, so the book it is in now says nothing.
        val aside = written.copy(books = written.books.mapValues { (_, entry) -> entry.copy(carried = setOf(entry.parts.last())) })
        assertRead(readAt(aside, split, VOLUME), BookPlace(1, 90_000), kind = PlaceKind.DIRECT)
        val part = Library.of(listOf(harbour[0], song("Audiobooks/Harbour Steps/04.mp3", album = "Harbour Steps", track = 4, durationMs = 18_000_000)), Settings(), volumes = setOf("/storage/emulated/0"))
        assertPlays(BookPlace(1, 0), written to part)
    }

    // A file deleted or renamed, then the whole book moved before anything was written: the stored list names a file found
    // nowhere, so the book read as a new one, from 0:00. All its files being found, or the kept one, is the evidence.
    @Test
    fun `M14 a book with a file deleted or renamed before it moved to the other volume keeps its place`() = runTest {
        val renamed = { n: Int, all: List<Song> -> if (n == 1) all.dropLast(1) + all.last().let { it.copy(ref = SongRef(it.path.replace("/03.mp3", "/03 end.mp3"))) } else all }
        for ((from, to) in listOf(VOLUME to CARD, CARD to VOLUME)) {
            assertPlays(BookPlace(1, 90_000), trips(tinOnPhone, Triple(from, 3, BookPlace(1, 90_000)), Triple(to, 3, null), on = renamed))
            assertPlays(BookPlace(2, 90_000), trips(twoDiscs, Triple(from, 4, BookPlace(2, 90_000)), Triple(to, 3, null), on = { n, all -> if (n == 1) all.dropLast(1) else all }))
            // The kept file itself deleted: on at the next one's start, never the first again.
            assertPlays(BookPlace(1, 0), trips(twoDiscs, Triple(from, 4, BookPlace(1, 90_000)), Triple(to, 3, null), on = { n, all -> if (n == 1) all - all[1] else all }))
        }
        val (state, library) = trips(
            tinOnPhone, Triple(VOLUME, 3, BookPlace(1, 0)), Triple(CARD, 3, null), on = renamed, act = { book, _, now, at -> withSpeed(book, Speed(1.5f), now, at).finished(book, now, at) },
        )
        assertRead(state.read(library), BookPlace(), finished = true)
        assertEquals(1.5f, state.read(library).speed.speed)
    }

    // The phone has the first two files of the card's book. The place in them is read there. The place in the third: all the
    // phone has was heard, so its end is shown and Play starts nothing, as while a scan is partial (X7), never 01 again.
    @Test
    fun `M14 the phone's first half of a book on a card taken out reads the card's place, or its end when the place is further on`() {
        val card = lib(harbour.map { it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), null)) })
        val half = Library.of(harbour.take(2), Settings(), volumes = setOf("/storage/emulated/0"), onDisk = { !it.startsWith(CARD) })
        for ((at, plays) in listOf(BookPlace(1, 90_000) to BookPlace(1, 90_000), BookPlace(2, 90_000) to null)) {
            val written = BookState().withPlace(card.only(), at, NOW, card, PlaceWrite.HEARD)
            assertEquals(written.books, written.settled(half).books)
            assertPlays(plays, written.settled(half) to half)
            assertPlays(at, written.settled(half) to card)
        }
        // The phone's own later place wins, and the card's entry stays for when the card is back.
        val both = BookState().withPlace(card.only(), BookPlace(1, 90_000), NOW, card, PlaceWrite.HEARD).withPlace(half.only(), BookPlace(0, 60_000), NOW + 1, half, PlaceWrite.HEARD)
        assertPlays(BookPlace(0, 60_000), both.settled(half) to half)
        assertEquals(both.books, both.settled(half).books)
        val back = Library.of(half.all + card.all, Settings(), volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111"), onDisk = { true })
        assertRead(readAt(both.settled(half).settled(back), back, CARD), BookPlace(1, 90_000), kind = PlaceKind.DIRECT)
    }

    // The card's first scan there left 03 out, so the entry of before the move joined only at the next scan, after Play had
    // gone on to 04: no write had superseded it, and once 04 was deleted its older place was read, on audio already heard.
    @Test
    fun `M14 an entry the first scan after a move lists in part is superseded by the next play`() = runTest {
        val four = tinOnPhone + song("Audiobooks/Tin Roof/04.mp3", album = "Tin Roof", track = 4, durationMs = 1_800_000).copy(sizeBytes = 3_004)
        val disk = { n: Int, all: List<Song> -> if (n == 0 || n == 3) all.take(3) else listOf(all[0], all[1], all[3], all[2]) }
        val stops = arrayOf(Triple(VOLUME, 3, BookPlace(1, 82_000)), Triple(CARD, 3, BookPlace(2, 144_000)), Triple(CARD, 4, null))
        assertPlays(BookPlace(3, 144_000), trips(four, *stops, on = disk))
        val (state, library) = trips(four, *stops, Triple(CARD, 3, null), on = disk)
        assertEquals(PlaceKind.END_SHOWN, state.read(library).kind)
        // As when the kept file is the one left out: one file found is enough to join.
        val first = { n: Int, all: List<Song> -> if (n == 0 || n == 3) all.take(3) else listOf(all[0], all[3], all[1], all[2]) }
        assertPlays(null, trips(four, Triple(VOLUME, 3, BookPlace(1, 82_000)), Triple(CARD, 2, BookPlace(1, 144_000)), Triple(CARD, 4, null), Triple(CARD, 3, null), on = first))
    }

    private val threeDiscs = (1..3).flatMap { d -> (1..2).map { song("Audiobooks/Tin Roof/CD$d/0$it.mp3", title = "Tin Roof $d.$it", album = "Tin Roof", track = it, disc = d, id = 10L * d + it, durationMs = 1_800_000).copy(sizeBytes = 3_000L + 10 * d + it) } }

    /**
     * A book 4.6.0 kept as three disc entries, CD1 finished and CD2 at 1:00 in its 02, marked finished while a scan lists
     * only the first file of those two, then at each of [stops]; [sameIds]: in its folder renamed, its ids kept.
     */
    private fun TestScope.finishedThen(vararg stops: Triple<String, Int, BookPlace?>, sameIds: Boolean = false): Pair<BookState, Library> = trips(
        threeDiscs, Triple(VOLUME, 6, null), Triple(VOLUME, 2, BookPlace()), Triple(VOLUME, 6, null), *stops,
        first = state(piece(threeDiscs.take(2), finished = true, played = 5), piece(threeDiscs.subList(2, 4), at = threeDiscs[3], ms = 60_000, played = 10), piece(threeDiscs.drop(4))),
        sameIds = sameIds,
        on = { n, all -> if (n == 1) listOf(all[0], all[2]) + (all - setOf(all[0], all[2])) else if (n > 2 && sameIds) all.map(::renamed) else all },
        act = { book, _, now, library -> finished(book, now, library) },
    )

    private fun renamed(song: Song): Song = song.copy(ref = SongRef(song.path.replace("/Tin Roof/", "/Tin Roof m0/"), song.ref.mediaStoreId))

    private fun assertFinished(now: Pair<BookState, Library>) {
        val (state, library) = now
        assertEquals(BookStatus.Finished, bookStatus(library.only(), state, library))
        assertPlays(BookPlace(), now)
        assertEquals(0L, bookNow(library.only(), 0, 0, state, library).bookMs)
    }

    // The entry a finish wrote while a scan was partial supersedes the disc entries by their ids. Settle gave those new ids
    // with the renamed folder, so they counted again: the book read unfinished, at CD2's old place.
    @Test
    fun `M9 a finished book stays Finished when its folder is renamed, its disc entries superseded under their new ids`() = runTest {
        assertFinished(finishedThen(Triple(VOLUME, 6, null), sameIds = true))
        // And before settle has renamed them.
        assertFinished(finishedThen(sameIds = true).first to lib(threeDiscs.map(::renamed)))
    }

    // The same book moved to the card: none of its entries has the book's id there, so nothing was superseded.
    @Test
    fun `M14 a finished book stays Finished on the other volume and back, its disc entries superseded`() = runTest {
        assertFinished(finishedThen(Triple(CARD, 6, null)))
        assertFinished(finishedThen(Triple(CARD, 6, null), Triple(VOLUME, 6, null)))
    }

    // Insights counts a finished entry no other supersedes as one book (W12).
    @Test
    fun `M14 an entry that supersedes one settle brings home supersedes it under its new id`() {
        val keeper = song("Audiobooks/Lantern Keeper.m4b", durationMs = 3_600_000).copy(sizeBytes = 9_000)
        val retagged = BookEntry("Old tag", "Lantern Keeper", lastPlayedAt = NOW + 10, finished = true, supersedes = setOf(keeper.path.replace(VOLUME, CARD)))
        val (state, _, home) = homeAgain(keeper, { book, at -> withPlace(book, BookPlace(0, 60_000), NOW, at, PlaceWrite.HEARD) })
        val after = state.copy(books = state.books + (retagged.id to retagged)).settled(home)
        assertEquals(setOf(home.only().id, retagged.id), after.books.keys)
        assertEquals(setOf(home.only().id), after.books.getValue(retagged.id).supersedes)
    }

    private fun tinRoof(ext: String, count: Int): List<Song> = (1..count).map {
        val name = if (ext == "mp3") "0$it" else if (count == 1) "Tin Roof" else "Tin Roof Part $it"
        song("Audiobooks/Tin Roof/$name.$ext", title = if (ext == "mp3") "Tin Roof $it" else name, album = "Tin Roof", track = it.takeIf { ext == "mp3" }, id = 10L + it, durationMs = 1_800_000).copy(sizeBytes = 3_000L + it)
    }

    /** Files with no track tags, so they sort by their names. */
    private fun named(vararg names: String) = names.mapIndexed { i, name -> song("Audiobooks/$name.mp3", album = "Paper Moon", id = 21L + i, durationMs = 1_800_000).copy(sizeBytes = 4_000L + i) }

    /** [files] played to [place] (null: marked finished), those [renamed] picks renamed with their ids (to [to], else in their order), then all moved to the card with new ids, the library read after each. */
    private fun TestScope.renamedThenMoved(files: List<Song>, place: BookPlace?, to: String? = null, renamed: (Int) -> Boolean): Pair<BookState, Library> = trips(
        files, Triple(VOLUME, files.size, place ?: BookPlace()), Triple(VOLUME, files.size, null), Triple(CARD, files.size, null), sameIds = true,
        on = { n, all ->
            all.mapIndexed { i, file ->
                val path = if (n > 0 && renamed(i)) (to?.let { file.path.substringBeforeLast('/') + "/" + it } ?: file.path.substringBeforeLast('.') + " r0") + "." + file.path.substringAfterLast('.') else file.path
                file.copy(ref = SongRef(path, if (n == 2) 900L + i else file.ref.mediaStoreId))
            }
        },
        act = { book, at, now, library -> if (place == null) finished(book, now, library) else withPlace(book, at, now, library, PlaceWrite.HEARD) },
    )

    // A renamed file was found by its id only, which another volume gives anew: the move lost what its entry kept.
    @Test
    fun `M14 a finished book stays Finished when renamed, then moved to the other volume`() = runTest {
        assertFinished(renamedThenMoved(tinRoof("m4b", 1), null) { true })
        assertFinished(renamedThenMoved(tinRoof("m4b", 3), null) { it == 1 })
        assertFinished(renamedThenMoved(tinRoof("m4b", 3), null) { true })
        assertFinished(renamedThenMoved(tinRoof("mp3", 3), null) { true })
    }

    // Out of its order, the old path stays stored (M14). An mp3 is its folder and album's (G1 (b)); a set's `.m4b` part is covered by G1 (c).
    @Test
    fun `M14 a finished book with a file renamed out of its order, then moved, stays Finished, a set of m4b parts too`() = runTest {
        for (to in listOf("00", "zz")) assertFinished(renamedThenMoved(named("Paper Moon/ember", "Paper Moon/grove", "Paper Moon/heron"), null, to) { it == 1 })
        for (to in listOf("00", "zz")) assertFinished(renamedThenMoved(tinRoof("m4b", 3), null, to) { it == 1 })
    }

    // Council r2 nit 1: G1 (c) covered the book folder's first files, own ones again, so a part renamed to sort anywhere but first was unheard.
    @Test
    fun `M14 R7 a finished set of m4b parts with one renamed to any place in its order, then moved, stays Finished`() = runTest {
        for ((part, to) in listOf(0 to "Tin Roof Part 2b", 2 to "Tin Roof Part 1b", 2 to "Tin Roof Part 0")) assertFinished(renamedThenMoved(tinRoof("m4b", 3), null, to) { it == part })
    }

    @Test
    fun `M14 a book keeps its place when its kept file is renamed, then moved to the other volume`() = runTest {
        assertPlays(BookPlace(0, 5_000), renamedThenMoved(tinRoof("m4b", 1), BookPlace(0, 5_000)) { true })
        assertPlays(BookPlace(1, 5_000), renamedThenMoved(tinRoof("mp3", 3), BookPlace(1, 5_000)) { it == 1 })
        assertPlays(BookPlace(1, 5_000), renamedThenMoved(tinRoof("mp3", 3), BookPlace(1, 5_000)) { true })
    }

    @Test
    fun `M14 settle stores no file's new path while its old one is on the disk, nor one stored already, carried or two files' own`() {
        val files = tinRoof("mp3", 3)
        val renamed = files[1].copy(ref = SongRef("${VOLUME}Audiobooks/Tin Roof/02 r0.mp3", 12))
        val entry = BookState().withPlace(lib(files).only(), BookPlace(1, 5_000), NOW, lib(files), PlaceWrite.HEARD).books.values.single()
        fun settled(vararg entries: BookEntry, onDisk: Boolean = false): List<List<String>> =
            BookState(entries.associateBy { it.id }).settled(Library.of(listOf(files[0], renamed, files[2]), Settings()) { onDisk && it == files[1].path }).books.values.map { it.parts }
        assertEquals(listOf(listOf(files[0].path, renamed.path, files[2].path)), settled(entry))
        assertEquals(listOf(entry.parts), settled(entry, onDisk = true))
        assertEquals(listOf(entry.parts), settled(entry.copy(carried = setOf(files[1].path))))
        val stores = BookEntry("$VOLUME?Other", "Other", parts = listOf(renamed.path), partIds = listOf(12), partSizes = listOf(3_002))
        assertEquals(listOf(entry.parts, stores.parts), settled(entry, stores))
        val twice = entry.copy(parts = entry.parts + "${VOLUME}Audiobooks/Tin Roof/04.mp3", partIds = entry.partIds + 12L, partSizes = entry.partSizes + 3_002L)
        assertEquals(listOf(twice.parts), settled(twice))
    }

    // Seeds 4516, 9409: stored where it sorts before files already heard, then deleted, the next write listed those after it, and the book went back to them.
    @Test
    fun `M14 settle leaves the stored path of a file that now sorts elsewhere, so once deleted the place never goes back`() {
        fun after(files: List<Song>, kept: Int, now: String): Pair<BookState, Library> {
            val left = lib(files - files[kept])
            val there = files.mapIndexed { i, file -> if (i == kept) file.copy(ref = SongRef("${VOLUME}Audiobooks/$now", file.ref.mediaStoreId)) else file }
            val state = BookState().withPlace(lib(files).only(), BookPlace(kept, 301_000), NOW, lib(files), PlaceWrite.HEARD).settled(lib(there)).settled(left)
            return state.withSpeed(left.only(), Speed(1.5f), NOW + 1, left) to left
        }
        assertPlays(BookPlace(2), after(named("Paper Moon/ember", "Paper Moon/grove", "Paper Moon/heron", "Paper Moon/inlet"), 2, "Paper Moon/amber.mp3"))
        assertPlays(BookPlace(3), after(named("Paper Moon/CD1/ember", "Paper Moon/CD1/grove", "Paper Moon/CD2/heron", "Paper Moon/CD2/inlet", "Paper Moon/CD3/juniper"), 3, "Paper Moon/inlet.mp3"))
        // Seed 86633: nor while a scan leaves out a file it may sort before, still on the disk.
        val files = named("Paper Moon/ember", "Paper Moon/grove", "Paper Moon/heron")
        val played = BookState().withPlace(lib(files).only(), BookPlace(2, 301_000), NOW, lib(files), PlaceWrite.HEARD)
        val partial = listOf(files[0], files[2].copy(ref = SongRef("${VOLUME}Audiobooks/Paper Moon/fig.mp3", 23)))
        assertEquals(played.books, played.settled(Library.of(partial, Settings()) { it == files[1].path }).books)
    }

    @Test
    fun `M14 settle stores no new path of a file moved to another folder, even where it keeps its order`() {
        val files = named("Paper Moon/CD1/ember", "Paper Moon/CD1/grove", "Paper Moon/CD2/heron", "Paper Moon/CD2/inlet")
        val played = BookState().withPlace(lib(files).only(), BookPlace(2, 301_000), NOW, lib(files), PlaceWrite.HEARD)
        val there = files.mapIndexed { i, file -> if (i == 2) file.copy(ref = SongRef("${VOLUME}Audiobooks/Paper Moon/CD1/heron.mp3", file.ref.mediaStoreId)) else file }
        assertEquals(there.map { it.path }, lib(there).only().parts.map { it.path })
        assertEquals(played.books, played.settled(lib(there)).books)
    }

    @Test
    fun `M14 a part renamed onto the path of a deleted part keeps its own entry, and the deleted part's stays`() {
        val files = tinRoof("m4b", 2)
        val entries = files.mapIndexed { i, file -> BookEntry(file.path, file.title, parts = listOf(file.path), partIds = listOf(file.ref.mediaStoreId), partSizes = listOf(file.sizeBytes), place = BookPlace(0, 5_000L + i), lastPlayedAt = NOW + i) }
        val there = lib(listOf(files[1].copy(ref = SongRef(files[0].path, files[1].ref.mediaStoreId))))
        assertEquals(entries.associateBy { it.id }, BookState(entries.associateBy { it.id }).settled(there).books)
    }

    // A media index built again gives the ids out anew (M9): two entries may have noted the id one file has now.
    @Test
    fun `M14 two parts' entries that noted one id never both go to the file that has it`() {
        val (one, two) = tinRoof("m4b", 2)
        val entries = listOf(one, two).mapIndexed { i, file -> BookEntry(file.path, file.title, parts = listOf(file.path), partIds = listOf(11), partSizes = listOf(3_001), place = BookPlace(0, 5_000L + i), lastPlayedAt = NOW + i) }
        val there = lib(listOf(one.copy(ref = SongRef("${VOLUME}Audiobooks/Tin Roof/Tin Roof r0.m4b", 11))))
        assertEquals(entries.associateBy { it.id }, BookState(entries.associateBy { it.id }).settled(there).books)
    }

    // 02 deleted, and another file there given its id, as an index built again does: of another size, it is not 02 renamed.
    @Test
    fun `M14 settle stores no new path of a file of another size that has the stored id`() = runTest {
        val files = tinRoof("mp3", 3)
        fun stored(size: Long): List<String> = trips(
            files, Triple(VOLUME, 3, BookPlace(1, 5_000)), Triple(VOLUME, 3, null), sameIds = true,
            on = { n, all -> if (n == 0) all else all.map { if (it == files[1]) it.copy(ref = SongRef("${VOLUME}Audiobooks/Tin Roof/02 extra.mp3", 12)) else it } },
            size = { n, file -> if (n > 0 && file.ref.mediaStoreId == 12L) size else file.sizeBytes },
        ).first.books.values.single().parts
        assertEquals(files.map { it.path }, stored(9_999))
        assertEquals(listOf(files[0].path, "${VOLUME}Audiobooks/Tin Roof/02 extra.mp3", files[2].path), stored(3_002))
    }

    // Stored under its old path, the entry was read by the file put there later, and the renamed book read as not started.
    @Test
    fun `M14 another file later put at a renamed one-file book's old path is a book of its own, not started`() = runTest {
        val file = tinRoof("m4b", 1).single()
        val renamed = file.copy(ref = SongRef("${VOLUME}Audiobooks/Tin Roof/Old Roof.m4b", file.ref.mediaStoreId))
        val other = song("Audiobooks/Tin Roof/Tin Roof.m4b", title = "New Roof", album = "New Roof", id = 77, durationMs = 1_800_000).copy(sizeBytes = 8_000)
        val (state, library) = trips(
            listOf(file), Triple(VOLUME, 1, BookPlace(0, 5_000)), Triple(VOLUME, 1, null), Triple(VOLUME, 2, null), sameIds = true,
            on = { n, _ -> listOf(listOf(file), listOf(renamed), listOf(renamed, other))[n] },
        )
        assertEquals(listOf(BookPlace(0, 5_000), BookPlace()), listOf(renamed, other).map { state.placeOf(checkNotNull(library.bookOf(it.path)), library) })
        assertEquals(setOf(renamed.path), state.books.keys)
    }

    // Seed 16788: another book's only file, deleted, has the name and size of this one's.
    @Test
    fun `M11 a deleted book's entry never goes to a moved book that has its own`() {
        val phone = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val road = (1..2).map { song("Audiobooks/Lantern Road/CD$it/01.mp3", title = "Lantern Road $it", album = "Lantern Road", track = 1, disc = it, id = it.toLong(), durationMs = 600_000).copy(sizeBytes = 5_000) }
        val steps = song("Audiobooks/Harbour Steps/01.mp3", title = "Harbour Steps", album = "Harbour Steps", track = 1, id = 3, durationMs = 600_000).copy(sizeBytes = 5_000)
        val before = Library.of(road + steps, Settings(), volumes = phone)
        val (lantern, harbour) = listOf(road[0], steps).map { checkNotNull(before.bookOf(it.path)) }
        val played = BookState().withPlace(lantern, BookPlace(1, 301_000), NOW, before, PlaceWrite.HEARD).withPlace(harbour, BookPlace(0, 60_000), NOW + 1, before, PlaceWrite.HEARD)
        // Both first files deleted, then Lantern Road moved to the card.
        val left = Library.of(listOf(road[1]), Settings(), volumes = phone)
        val card = Library.of(listOf(road[1].copy(ref = SongRef(road[1].path.replace(VOLUME, CARD), 26))), Settings(), volumes = phone)
        val now = played.settled(left).settled(card)
        assertPlays(BookPlace(0, 301_000), now to card)
    }

    /** [finished] books only marked finished, then each of [plays] (a book past those, and where) played in turn, through the store. */
    private fun TestScope.shelfOf(finished: Int, books: Int, plays: List<Pair<Int, Long>>): Pair<BookState, Library> {
        val library = lib((1..books).map { song("Audiobooks/Book %03d.m4b".format(it), title = "Book %03d".format(it), id = 5_000L + it, durationMs = 1_800_000).copy(sizeBytes = 9_000L + it) })
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()

            override suspend fun save(state: BookState): Boolean = true
        }, backgroundScope)
        runCurrent()
        library.books.take(finished).forEachIndexed { n, book -> store.change { it.markFinished(book, NOW + n, library) } }
        plays.forEachIndexed { n, (book, at) -> store.change { it.withPlace(library.books[book], BookPlace(0, at), NOW + 1_000 + n, library, PlaceWrite.HEARD) } }
        return store.state.value to library
    }

    // 200 or more books only marked finished are never dropped, so the one just played was: its place was never kept.
    @Test
    fun `W16 a book played keeps its place however many others are marked finished, read back and restored`() = runTest {
        val (one, shelf) = shelfOf(200, 201, listOf(200 to 60_000L))
        assertEquals(BookPlace(0, 60_000), one.placeOf(shelf.books[200], shelf))
        // A and B played in turn: neither write drops the other.
        val (two, library) = shelfOf(220, 222, listOf(220 to 60_000L, 221 to 120_000L))
        val bytes = BackupFixtures.zip(BackupSnapshot(books = two), library.all)
        val stores = MemoryStores()
        RestorePlan(BackupFixtures.contents(bytes), library.all).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT)
        for (state in listOf(two, checkNotNull(BooksJson.decode(BooksJson.encode(two))), stores.books)) {
            assertEquals(listOf(BookPlace(0, 60_000), BookPlace(0, 120_000)), library.books.drop(220).map { state.placeOf(it, library) })
            assertEquals(220, library.books.count { state.readOf(it, library).finished })
        }
    }

    @Test
    fun `W16 of books in progress the 200 played last are kept, beside those marked finished`() = runTest {
        for (finished in listOf(0, 30)) {
            val (state, library) = shelfOf(finished, finished + 250, (0 until 250).map { finished + it to 60_000L })
            assertEquals((library.books.take(finished) + library.books.takeLast(200)).map { it.id }.toSet(), state.books.keys)
        }
    }

    private val long = (1..503).map { song("Audiobooks/Glass Tide/${"%03d".format(it)}.mp3", album = "Glass Tide", track = it, durationMs = 60_000).copy(sizeBytes = 5_000L + it) }

    // Written while a scan left out its first 250 files, the book's entry has them carried on top of the other 253. Moved,
    // whole (M11) or the first file first (M14), its carried marks stayed on the old paths, so it was read back with 500.
    @Test
    fun `M11 M14 a book past 500 files moved to the other volume drops no stored file when read back`() = runTest {
        val stops = arrayOf(Triple(VOLUME, 503, BookPlace(0, 1_000)), Triple(VOLUME, 253, BookPlace(9, 23_000)))
        val disk = { n: Int, all: List<Song> -> if (n == 1) all.drop(250) + all.take(250) else all }
        for (there in listOf(arrayOf(Triple(CARD, 503, null)), arrayOf(Triple(CARD, 1, null), Triple(CARD, 503, null)))) {
            val (state, library) = trips(long, *stops, *there, on = disk)
            val back = BooksJson.decode(BooksJson.encode(state))
            assertEquals(library.only().parts.map { it.path }, state.books.values.single().parts)
            assertEquals(state, back)
            assertPlays(BookPlace(259, 23_000), checkNotNull(back) to library)
        }
    }

    // The list stops at 500 files, so a place past them has no size noted: with every noted file found, its path is enough.
    @Test
    fun `M14 a place past the 500th file is kept when the book moves to the other volume`() = runTest {
        val moved = trips(long, Triple(VOLUME, 503, BookPlace(501, 23_000)), Triple(CARD, 503, null))
        assertPlays(BookPlace(501, 23_000), moved)
        assertPlays(BookPlace(501, 23_000), moved.first.withSpeed(moved.second.only(), Speed(1.5f), NOW + 9, moved.second) to moved.second)
        // That file deleted as well: on at the next one's start, never a place Play does nothing at.
        assertPlays(BookPlace(501, 0), trips(long, Triple(VOLUME, 503, BookPlace(501, 23_000)), Triple(CARD, 502, null), on = { n, all -> if (n == 1) all - all[501] else all }))
        // With a noted file gone, its path alone is not enough: on at the next one's start too.
        assertPlays(BookPlace(501, 0), trips(long, Triple(VOLUME, 503, BookPlace(501, 23_000)), Triple(CARD, 502, null), on = { n, all -> if (n == 1) all.drop(1) else all }))
    }

    // The next library is read before it is shown (readAll); a write in the one shown meanwhile hands its reads on (R2). Past
    // the stored 500, the kept file's path is what finds it on the phone's copy (M14), so a write that moves it is no such write.
    @Test
    fun `M14 a place written past the 500th file on the card is read on the phone's copy in the library read before the write`() {
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val card = Library.of(long.mapIndexed { i, file -> file.copy(ref = SongRef(file.path.replace(VOLUME, CARD), 9_000L + i)) }, Settings(), volumes = volumes)
        val phone = Library.of(long, Settings(), volumes = setOf("/storage/emulated/0"))
        val played = BookState().withPlace(card.only(), BookPlace(501, 23_000), NOW, card, PlaceWrite.HEARD).readAll(phone)
        assertEquals(BookPlace(501, 23_000), played.playPlaceOf(phone.only(), phone))
        val on = played.withPlace(card.only(), BookPlace(502, 5_000), NOW + 1, card, PlaceWrite.HEARD)
        assertEquals(BookPlace(502, 5_000), on.playPlaceOf(phone.only(), phone))
    }

    // Settle brings the entry home once its files are gone from the card, so the card's id keeps no older place for the next
    // trip's partial scan, which lists 01 only, to read. The place stays on 03, not listed: nothing to play, never 01 again.
    @Test
    fun `M14 a book played on at home never goes back to the card's older place while its next scan there is partial`() = runTest {
        val stops = arrayOf(Triple(VOLUME, 3, BookPlace(0, 60_000)), Triple(CARD, 1, BookPlace(0, 120_000)), Triple(VOLUME, 3, BookPlace(2, 30_000)))
        assertPlays(null, trips(tinOnPhone, *stops, Triple(CARD, 1, null)))
    }

    /** Two entries of one book [file] on the phone and the card, the card's played last, the phone's changed [later], and the phone's library once the card's file is gone ([there]: still on the disk). */
    private fun homeAgain(file: Song, older: BookState.(Book, Library) -> BookState, there: Boolean = false, later: BookState.(Book, Library) -> BookState = { _, _ -> this }): Triple<BookState, BookState, Library> {
        val (phone, card) = file.copy(ref = SongRef(file.path, 1)) to file.copy(ref = SongRef(file.path.replace(VOLUME, CARD), 2))
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(listOf(phone, card), Settings(), volumes = volumes, onDisk = { true })
        val home = Library.of(listOf(phone), Settings(), volumes = volumes, onDisk = { there || it == phone.path })
        val state = BookState().older(both.bookOf(phone.path)!!, both).withPlace(both.bookOf(card.path)!!, BookPlace(0, 90_000), NOW + 9, both, PlaceWrite.HEARD).later(both.bookOf(phone.path)!!, both)
        return Triple(state, state.settled(home), home)
    }

    // Council r2 (Grok): a speed on the copy played earlier, written after the other's play, made it the latest. A Start over
    // there is the listener's last act on the place now (R12), so it is read: see the R12 test.
    @Test
    fun `M14 R6 a speed on the copy played earlier keeps the other's later place once its file is deleted, before and after settle`() {
        val keeper = song("Audiobooks/Lantern Keeper.m4b", durationMs = 3_600_000).copy(sizeBytes = 9_000)
        val (before, after, home) = homeAgain(keeper, { book, at -> withPlace(book, BookPlace(0, 60_000), NOW, at, PlaceWrite.HEARD) }, later = { book, at -> withSpeed(book, Speed(1.5f), NOW + 10, at) })
        assertEquals(listOf(BookPlace(0, 90_000), BookPlace(0, 90_000)), listOf(before, after).map { it.playPlaceOf(home.only(), home) })
    }

    // Council r3 (Opus B1): a Mark finished or Start over on the copy played earlier counted at that old play, so the other
    // copy's later play came first once the card was out. The listener's last act on the place decides (R12).
    @Test
    fun `R12 a Mark finished or Start over on the copy played earlier is read once the other copy is out, before and after settle`() {
        val keeper = song("Audiobooks/Lantern Keeper.m4b", durationMs = 3_600_000).copy(sizeBytes = 9_000)
        val acts: List<BookState.(Book, Library) -> BookState> = listOf(
            { book, at -> markFinished(book, NOW + 10, at) },
            { book, at -> startOver(book, NOW + 10, at) },
            { book, at -> markFinished(book, NOW + 10, at).withSpeed(book, Speed(1.5f), NOW + 11, at) },
        )
        for ((later, finished) in acts.zip(listOf(true, false, true))) {
            val (before, after, home) = homeAgain(keeper, { book, at -> withPlace(book, BookPlace(0, 60_000), NOW, at, PlaceWrite.HEARD) }, later = later)
            val played = after.withPlace(home.only(), BookPlace(), NOW + 12, home, PlaceWrite.HEARD)
            assertEquals(List(3) { BookPlace() to finished }, listOf(before, after, played).map { it.playPlaceOf(home.only(), home) to it.readOf(home.only(), home).finished })
        }
    }

    // Council r5 (Grok B1): the card's Start over or Mark finished came first in the copy group, yet the phone's copy kept a
    // file of its own and stayed live, so Play went on at its earlier place and Mark finished read unfinished (R16).
    @Test
    fun `R16 a mark in a copy group overrules a copy acted on before it that still holds a file of its own, before and after settle`() {
        val (both, out, books) = harbourSteps()
        val (onCard, onPhone) = books
        val played = BookState().withPlace(onCard, BookPlace(1, 300_000), NOW + 1, both, PlaceWrite.HEARD).withPlace(onPhone, BookPlace(2, 60_000), NOW + 5, both, PlaceWrite.HEARD)
        val acts: List<Pair<BookState, Boolean>> = listOf(
            played.startOver(onCard, NOW + 7, both) to false,
            played.markFinished(onCard, NOW + 7, both) to true,
            played.markFinished(onPhone, NOW + 6, both).startOver(onCard, NOW + 7, both) to false,
        )
        // With the card pulled, before and after settle; with it in, the card's own book. Each still started (H3).
        val reads = acts.map { (state, _) -> listOf(state.readOf(out.only(), out), state.settled(out).readOf(out.only(), out), state.readOf(onCard, both)).map { Triple(it.place, it.finished, it.started) } }
        assertEquals(acts.map { (_, finished) -> List(3) { Triple(BookPlace(), finished, true) } }, reads)
    }

    // R16's guard: a play after the mark is the listener's last act, so that copy's place is read.
    @Test
    fun `R16 a copy played after another's mark is not overruled, before and after settle`() {
        val (both, out, books) = harbourSteps()
        val (onCard, onPhone) = books
        val state = BookState().withPlace(onCard, BookPlace(1, 300_000), NOW + 1, both, PlaceWrite.HEARD).startOver(onCard, NOW + 7, both).withPlace(onPhone, BookPlace(2, 60_000), NOW + 9, both, PlaceWrite.HEARD)
        assertEquals(List(2) { BookPlace(2, 60_000) }, listOf(state, state.settled(out)).map { it.playPlaceOf(out.only(), out) })
    }

    // R16: a mark speaks for its own copy group only. Disc 1 has a copy on one card, disc 2 on another; a Start over on
    // disc 2's copy never overrules disc 1's copy played before it.
    @Test
    fun `R16 a mark overrules only the copies of its own group, before and after settle`() {
        val discs = (1..2).flatMap { disc(it, 3, "Glass Tide") }.map { it.copy(sizeBytes = 4_000L + checkNotNull(it.ref.mediaStoreId)) }
        val (one, two) = discs.take(3) to discs.drop(3)
        val other = one.map { it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/BBBB-2222/"), checkNotNull(it.ref.mediaStoreId) + 90)) }
        val card = two.map { it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), checkNotNull(it.ref.mediaStoreId) + 50)) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111", "/storage/BBBB-2222")
        val all = Library.of(discs + other + card, Settings(), volumes = volumes, onDisk = { true })
        val home = Library.of(discs, Settings(), volumes = volumes, onDisk = { it.startsWith(VOLUME) })
        val state = state(piece(one, one[2], 60_000, played = NOW + 3), piece(two, two[1], 60_000, played = NOW + 1))
            .withPlace(checkNotNull(all.bookOf(other[0].path)), BookPlace(1, 300_000), NOW + 5, all, PlaceWrite.HEARD).startOver(checkNotNull(all.bookOf(card[0].path)), NOW + 7, all)
        assertEquals(List(2) { on(home.only(), one[1], 300_000) }, listOf(state, state.settled(home)).map { it.playPlaceOf(home.only(), home) })
    }

    // R16 and G1: Mark finished on the card's copy covers 03, which only the phone's copy it overrules holds, though 03 is
    // no kin of the card's files, as an .m4b part or with no album tag (another tag is another book). A later Start over
    // (Mark not finished) covers nothing.
    @Test
    fun `R16 Mark finished on a copy covers the files only the copy it overrules holds, m4b parts and an untagged file, before and after settle`() {
        for (files in harbourSets) {
            val (both, out, books) = harbourSteps(files)
            val (onCard, onPhone) = books
            val finished = BookState().withPlace(onCard, BookPlace(1, 300_000), NOW + 1, both, PlaceWrite.HEARD).withPlace(onPhone, BookPlace(2, 60_000), NOW + 5, both, PlaceWrite.HEARD).markFinished(onCard, NOW + 7, both)
            val reads = listOf(finished, finished.startOver(onCard, NOW + 8, both)).map { state ->
                listOf(state, state.settled(out)).map { it.playPlaceOf(out.only(), out) to it.readOf(out.only(), out).finished }
            }
            assertEquals(3, out.only().parts.size)
            assertEquals(listOf(List(2) { BookPlace() to true }, List(2) { BookPlace() to false }), reads)
        }
    }

    // A pause at 0, or a seek to chapter 1, writes BookPlace() and keeps finished. That is not listening, so the card's
    // Mark finished still covers 03, which only the phone's copy holds (G1 (e)).
    @Test
    fun `R16 a place at 0_00 after Mark finished on a copy keeps the book Finished with the card out, before and after settle`() {
        for (files in harbourSets) {
            val (both, out, books) = harbourSteps(files)
            val (onCard, onPhone) = books
            val state = BookState().withPlace(onCard, BookPlace(1, 300_000), NOW + 1, both, PlaceWrite.HEARD).withPlace(onPhone, BookPlace(2, 60_000), NOW + 5, both, PlaceWrite.HEARD)
                .markFinished(onCard, NOW + 7, both).withPlace(onCard, BookPlace(), NOW + 9, both, PlaceWrite.HEARD)
            val reads = listOf(state, state.settled(out)).map { it.playPlaceOf(out.only(), out) to it.readOf(out.only(), out).finished }
            assertEquals(3, out.only().parts.size)
            assertEquals(List(2) { BookPlace() to true }, reads)
        }
    }

    // A place past 0, or the copy played out so its played time moves, is listening: the mark no longer covers 03.
    @Test
    fun `R16 a play past the start after Mark finished on a copy covers nothing of the copy it overrules, before and after settle`() {
        for (files in harbourSets) {
            val (both, out, books) = harbourSteps(files)
            val (onCard, onPhone) = books
            val marked = BookState().withPlace(onPhone, BookPlace(2, 60_000), NOW + 5, both, PlaceWrite.HEARD).markFinished(onCard, NOW + 7, both)
            val past = marked.withPlace(onCard, BookPlace(0, 5_000), NOW + 9, both, PlaceWrite.HEARD)
            val ended = marked.finished(onCard, NOW + 10, both)
            val reads = listOf(past, ended).map { state ->
                listOf(state, state.settled(out)).map { it.playPlaceOf(out.only(), out) to it.readOf(out.only(), out).finished }
            }
            assertEquals(listOf(List(2) { BookPlace(0, 5_000) to false }, List(2) { BookPlace(2) to false }), reads)
        }
    }

    // BookDriver writes the place on a pause and again when the service stops, and a speed change on a Finished book stores
    // no path. None of them is listening, so the card's Mark finished still covers 03 after any of them (G1 (e)).
    @Test
    fun `R16 a pause and a service stop at 0_00, or a speed change, after Mark finished on a copy keep the book Finished with the card out, before and after settle`() {
        for (files in harbourSets) {
            val (both, out, books) = harbourSteps(files)
            val (onCard, onPhone) = books
            val marked = BookState().withPlace(onCard, BookPlace(1, 300_000), NOW + 1, both, PlaceWrite.HEARD).withPlace(onPhone, BookPlace(2, 60_000), NOW + 5, both, PlaceWrite.HEARD)
                .markFinished(onCard, NOW + 7, both).withPlace(onCard, BookPlace(), NOW + 9, both, PlaceWrite.HEARD)
            val states = listOf(
                marked.withPlace(onCard, BookPlace(), NOW + 10, both, PlaceWrite.HEARD),
                marked.withSpeed(onCard, Speed(1.5f), NOW + 10, both),
                marked.withSpeed(onCard, Speed(1.5f), NOW + 10, both).withPlace(onCard, BookPlace(), NOW + 11, both, PlaceWrite.HEARD),
            )
            val reads = states.flatMap { listOf(it, it.settled(out)) }.map { it.playPlaceOf(out.only(), out) to it.readOf(out.only(), out).finished }
            assertEquals(List(6) { BookPlace() to true }, reads)
        }
    }

    // What a 0:00 place after a mark leaves as it was: a Start over covers nothing, the overruled copy's own 0:00 place keeps the
    // book Finished, books.json keeps the cover; a copy played to its end, or past the start, before it covers nothing. Only
    // on a book Mark finished with nothing played since is it no play: the played time stays the phone's.
    @Test
    fun `R16 a 0_00 place after a mark changes no cover, a Start over, the overruled copy, books_json, a copy played since`() {
        for (files in harbourSets) {
            val (both, out, books) = harbourSteps(files)
            val (onCard, onPhone) = books
            val played = BookState().withPlace(onCard, BookPlace(1, 300_000), NOW + 1, both, PlaceWrite.HEARD).withPlace(onPhone, BookPlace(2, 60_000), NOW + 5, both, PlaceWrite.HEARD)
            val over = played.startOver(onCard, NOW + 7, both)
            val marked = played.markFinished(onCard, NOW + 7, both)
            val ended = marked.finished(onCard, NOW + 9, both)
            val states = listOf(
                over,
                over.withPlace(onCard, BookPlace(), NOW + 9, both, PlaceWrite.HEARD),
                marked.withPlace(out.only(), BookPlace(), NOW + 9, out, PlaceWrite.HEARD),
                checkNotNull(BooksJson.decode(BooksJson.encode(marked.withPlace(onCard, BookPlace(), NOW + 9, both, PlaceWrite.HEARD)))),
                ended.withPlace(onCard, BookPlace(), NOW + 10, both, PlaceWrite.HEARD).withPlace(onCard, BookPlace(), NOW + 11, both, PlaceWrite.HEARD),
                ended.withSpeed(onCard, Speed(1.5f), NOW + 10, both).withPlace(onCard, BookPlace(), NOW + 11, both, PlaceWrite.HEARD),
                marked.withPlace(onCard, BookPlace(1, 30_000), NOW + 9, both, PlaceWrite.HEARD).withPlace(onCard, BookPlace(), NOW + 10, both, PlaceWrite.HEARD),
                marked.withPlace(onCard, BookPlace(1, 0), NOW + 9, both, PlaceWrite.HEARD),
            )
            val reads = states.map { state -> listOf(state, state.settled(out)).map { Triple(it.playPlaceOf(out.only(), out), it.readOf(out.only(), out).finished, it.readOf(out.only(), out).playedAt) }.distinct() }
            val want = listOf(
                Triple(BookPlace(), false, NOW + 5), Triple(BookPlace(), false, NOW + 9), Triple(BookPlace(), true, NOW + 5), Triple(BookPlace(), true, NOW + 5),
                Triple(BookPlace(2), false, NOW + 11), Triple(BookPlace(2), false, NOW + 11), Triple(BookPlace(), false, NOW + 10), Triple(BookPlace(1), false, NOW + 9),
            )
            assertEquals(want.map(::listOf), reads)
        }
    }

    // Council bf1 r1 (B1) through BookDriver: the phone's copy played to 1:00 of 03, then the card's copy to 5:00 of 02 and
    // paused there; Mark finished on the card, then the service stops. Nothing was heard since the mark, so it still covers
    // 03, which only the phone's copy holds (G1 (e)), with the card out, before and after settle.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `R16 Mark finished on a copy paused in the player keeps the book Finished with the card out after the service stops`() = runTest {
        for (files in harbourSets) {
            val (both, out, books) = harbourSteps(files)
            val (onCard, onPhone) = books
            val store = BookStore(object : BookStorage {
                override suspend fun load(): BookState = BookState()

                override suspend fun save(state: BookState): Boolean = true
            }, backgroundScope)
            runCurrent()
            val port = FakeExtrasPort()
            var playing = PlayingBook(onPhone, 2)
            var clock = NOW + 5
            val driver = BookDriver(port, { playing }, { both }, store, {}) { clock }
            port.positionMs = 60_000
            driver.playingChanged(true)
            driver.playingChanged(false)
            clock = NOW + 6
            playing = PlayingBook(onCard, 1)
            port.positionMs = 300_000
            driver.songStarted(uid = 2, lap = false, natural = false)
            driver.playingChanged(true)
            driver.playingChanged(false)
            clock = NOW + 7
            store.change { it.markFinished(onCard, clock, both) }
            clock = NOW + 8
            driver.stopped()
            runCurrent()
            val state = store.state.value
            assertEquals(List(2) { BookPlace() to true }, listOf(state, state.settled(out)).map { it.playPlaceOf(out.only(), out) to it.readOf(out.only(), out).finished })
        }
    }

    // Why the book's start is no play after Mark finished: an "Opened file" of the card's copy, opened after the mark at its
    // start, becomes the book while paused and keeps its place (keptFor), a write outside BookDriver that knows of no sound.
    // The mark still covers 03 with the card out, at the first second as at 0:00 (G1 (e)).
    @Test
    fun `R16 an opened file turned into the book at its start after Mark finished on a copy keeps it Finished with the card out`() {
        for (files in harbourSets) {
            val (both, out, books) = harbourSteps(files)
            val (onCard, onPhone) = books
            val marked = BookState().withPlace(onCard, BookPlace(1, 300_000), NOW + 1, both, PlaceWrite.HEARD).withPlace(onPhone, BookPlace(2, 60_000), NOW + 5, both, PlaceWrite.HEARD).markFinished(onCard, NOW + 7, both)
            val reads = listOf(0L, 600L).flatMap { ms ->
                val queues = QueueBook().play(onCard.parts.map { it.ref }, 0, bookSource(onCard), now = NOW + 8).book.place(0, ms)
                val state = marked.keptFor(queues, both, NOW + 9)
                listOf(state, state.settled(out)).map { Triple(it.playPlaceOf(out.only(), out), it.readOf(out.only(), out).finished, it.readOf(out.only(), out).playedAt) }
            }
            assertEquals(List(4) { Triple(BookPlace(), true, NOW + 5) }, reads)
        }
    }

    // Council r6 (Grok B1): the card's copy played to its end after its Start over was read as a Mark finished, so G1 (e)
    // covered 03, never heard since. The overrule stands; 03 is read from its start and the book stays in Continue.
    @Test
    fun `R16 a copy played to its end after its Start over covers nothing of the copy it overrules, before and after settle`() {
        for (files in harbourSets) {
            val (both, out, books) = harbourSteps(files)
            val (onCard, onPhone) = books
            val state = BookState().withPlace(onPhone, BookPlace(2, 60_000), NOW + 5, both, PlaceWrite.HEARD).startOver(onCard, NOW + 7, both).finished(onCard, NOW + 10, both)
            val reads = listOf(state, state.settled(out)).map { Triple(it.playPlaceOf(out.only(), out), it.readOf(out.only(), out).finished, continueBook(out.books, it, out)) }
            assertEquals(List(2) { Triple(BookPlace(2), false, out.only()) }, reads)
        }
    }

    // Council r6 (Opus 3, Grok nit): only the latest mark over a copy covers its files, and only a Mark finished. Card A's Start
    // over overrules the phone's copy, though card B, played to its end later, takes every file A holds; 03 stays uncovered.
    // With A's Mark finished and B's Start over at one time (Opus 6), the unfinished mark is the latest, in either order.
    @Test
    fun `R16 only the latest mark over a copy covers its files, a Start over none, three copies and equal marks`() {
        val steps = (1..3).map { song("Audiobooks/Harbour Steps/Harbour Steps Part $it.m4b", album = "Harbour Steps", id = it.toLong(), durationMs = 1_200_000).copy(sizeBytes = 5_000L + it) }
        val (a, b) = listOf(CARD, "/storage/BBBB-2222/").mapIndexed { n, root -> steps.take(2).mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, root), 30L + 10 * n + i)) } }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111", "/storage/BBBB-2222")
        val all = Library.of(steps + a + b, Settings(), volumes = volumes, onDisk = { true })
        val out = Library.of(steps, Settings(), volumes = volumes, onDisk = { it.startsWith(VOLUME) })
        val (onA, onB) = listOf(a, b).map { checkNotNull(all.bookOf(it[0].path)) }
        val played = BookState().withPlace(out.only(), BookPlace(2, 60_000), NOW + 5, all, PlaceWrite.HEARD).startOver(onA, NOW + 7, all).finished(onB, NOW + 10, all)
        val phone = piece(steps, at = steps[2], ms = 60_000, played = NOW + 5, writtenAt = NOW + 5, id = out.only().id)
        val marked = piece(a, finished = true, writtenAt = NOW + 7, id = onA.id).let { (id, entry) -> id to entry.copy(markedAt = NOW + 7) }
        val over = piece(b, writtenAt = NOW + 7, id = onB.id).let { (id, entry) -> id to entry.copy(markedAt = NOW + 7) }
        val states = listOf(played, state(phone, marked, over), state(over, marked, phone))
        assertEquals(List(6) { BookPlace(2) to false }, states.flatMap { listOf(it, it.settled(out)) }.map { it.playPlaceOf(out.only(), out) to it.readOf(out.only(), out).finished })
    }

    // Council r6 (Opus 1): an overruled copy's played time still counts, so a Start over on a copy never played leaves the
    // book Listening (H3) with its played time (H2), and a write with the card out keeps it in books.json.
    @Test
    fun `R16 a copy's played time counts though a mark overrules it, so the book stays started and a write keeps it`() {
        val (both, out, books) = harbourSteps()
        val (onCard, onPhone) = books
        val state = BookState().markFinished(onCard, NOW + 3, both).withPlace(onPhone, BookPlace(2, 60_000), NOW + 5, both, PlaceWrite.HEARD).startOver(onCard, NOW + 7, both)
        val written = state.withSpeed(out.only(), Speed(1.5f), NOW + 8, out).markFinished(out.only(), NOW + 9, out)
        val reads = listOf(state, state.settled(out)).map { it.readOf(out.only(), out).let { read -> read.started to read.playedAt } }
        assertEquals(List(2) { true to NOW + 5 } + listOf(out.only()), reads + continueBook(out.books, state, out))
        assertEquals(NOW + 5, checkNotNull(BooksJson.decode(BooksJson.encode(written))).books.getValue(out.only().id).lastPlayedAt)
    }

    // Council r6 (Opus 2): a 4.6.0 speed with no stamp on the overruled phone copy is the book's while no live piece gives
    // one, so the first Play keeps it in books.json, read with the card back too.
    @Test
    fun `R16 an overruled copy's 4_6_0 speed is read while no live piece gives one, and the first Play keeps it`() {
        val (both, out, books) = harbourSteps()
        val (onCard, onPhone) = books
        val phone = onPhone.parts
        val state = state(piece(phone, speed = 1.5f, id = onPhone.id)).withPlace(onCard, BookPlace(1, 300_000), NOW + 1, both, PlaceWrite.HEARD)
            .withPlace(onPhone, BookPlace(2, 60_000), NOW + 5, both, PlaceWrite.HEARD).startOver(onCard, NOW + 7, both)
        val played = state.withPlace(out.only(), checkNotNull(state.playPlaceOf(out.only(), out)), NOW + 8, out, PlaceWrite.HEARD)
        val back = checkNotNull(BooksJson.decode(BooksJson.encode(played)))
        assertEquals(listOf(1.5f, 1.5f, 1.5f, 1.5f), listOf(state.readOf(out.only(), out), state.settled(out).readOf(out.only(), out), back.readOf(out.only(), out), back.readOf(onPhone, both)).map { it.speed.speed })
    }

    // Seed 55613: the phone's entry holds b01 at its path before a folder move. With the card out, a Start over on the phone
    // supersedes the card copy's entry (M14), which heard b03 to 1:05. A partial scan then left out m0/b01 and m0/b02, and the
    // read went on at b03's 1:05, heard before the Start over. A mark resets what was heard (R16); with a speed write in place
    // of the Start over, 1:05 stays the heard floor.
    @Test
    fun `R16 a Start over resets what a copy it supersedes heard, the place's file left out by a partial scan, before and after settle`() {
        val old = song("Audiobooks/Salt Archive/b01.mp3", album = "Salt Archive", track = 1, id = 5, durationMs = 1_200_000).copy(sizeBytes = 6_001)
        val moved = (1..3).map { song("Audiobooks/Salt Archive m0/b0$it.mp3", album = "Salt Archive", track = it, id = 13L + it, durationMs = 1_200_000).copy(sizeBytes = 6_000L + it) }
        val card = moved[2].copy(ref = SongRef(moved[2].path.replace(VOLUME, CARD), 16))
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(moved.drop(1) + card, Settings(), volumes = volumes, onDisk = { it != old.path })
        val (out, partial) = listOf(moved.drop(1), moved.drop(2)).map { Library.of(it, Settings(), volumes = volumes, onDisk = { path -> path.startsWith(VOLUME) && path != old.path }) }
        val heard = state(
            piece(listOf(old, moved[1], moved[2]), at = moved[1], ms = 465_000, played = NOW - 5, writtenAt = NOW - 5, id = out.only().id),
            piece(listOf(card), at = card, ms = 65_000, played = NOW, writtenAt = NOW, id = checkNotNull(both.bookOf(card.path)).id),
        )
        val reads = listOf(heard.startOver(out.only(), NOW + 5, out), heard.withSpeed(out.only(), Speed(1.5f), NOW + 5, out)).map { state ->
            listOf(state, state.settled(partial)).map { it.playPlaceOf(partial.only(), partial) }
        }
        assertEquals(listOf(List(2) { BookPlace() }, List(2) { BookPlace(0, 65_000) }), reads)
    }

    // Guard for 55613: the same stored shape with the Start over before the card copy's last play, so the mark resets
    // nothing it heard after it, and b03's 1:05 stays the heard floor.
    @Test
    fun `R16 a copy played after the Start over that supersedes it still gives the heard floor, the place's file left out by a partial scan`() {
        val old = song("Audiobooks/Salt Archive/b01.mp3", album = "Salt Archive", track = 1, id = 5, durationMs = 1_200_000).copy(sizeBytes = 6_001)
        val moved = (1..3).map { song("Audiobooks/Salt Archive m0/b0$it.mp3", album = "Salt Archive", track = it, id = 13L + it, durationMs = 1_200_000).copy(sizeBytes = 6_000L + it) }
        val card = moved[2].copy(ref = SongRef(moved[2].path.replace(VOLUME, CARD), 16))
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(moved.drop(1) + card, Settings(), volumes = volumes, onDisk = { it != old.path })
        val (out, partial) = listOf(moved.drop(1), moved.drop(2)).map { Library.of(it, Settings(), volumes = volumes, onDisk = { path -> path.startsWith(VOLUME) && path != old.path }) }
        val over = state(
            piece(listOf(old, moved[1], moved[2]), at = moved[1], ms = 465_000, played = NOW - 5, writtenAt = NOW - 5, id = out.only().id),
            piece(listOf(card), at = card, ms = 65_000, played = NOW, writtenAt = NOW, id = checkNotNull(both.bookOf(card.path)).id),
        ).startOver(out.only(), NOW + 5, out)
        val early = over.copy(books = over.books.mapValues { (_, entry) -> entry.markedAt?.let { entry.copy(markedAt = NOW - 3) } ?: entry })
        assertEquals(List(2) { BookPlace(0, 65_000) }, listOf(early, early.settled(partial)).map { it.playPlaceOf(partial.only(), partial) })
    }

    /** Harbour Steps as `.m4b` parts, and as mp3 files with 03 untagged: no kin of the card's 01 and 02 either way (G1 (b)). */
    private val harbourSets = listOf(
        (1..3).map { song("Audiobooks/Harbour Steps/Harbour Steps Part $it.m4b", album = "Harbour Steps", id = it.toLong(), durationMs = 1_200_000) },
        (1..3).map { song("Audiobooks/Harbour Steps/0$it.mp3", album = if (it < 3) "Harbour Steps" else null, track = it, id = it.toLong(), durationMs = 1_200_000) },
    )

    /** Harbour Steps: 01 to 03 on the phone, 01 and 02 on the card at the same paths below the root, and the books on the card and the phone. */
    private fun harbourSteps(
        files: List<Song> = (1..3).map { song("Audiobooks/Harbour Steps/0$it.mp3", album = "Harbour Steps", track = it, id = it.toLong(), durationMs = 1_200_000) },
    ): Triple<Library, Library, Pair<Book, Book>> {
        val steps = files.mapIndexed { i, it -> it.copy(sizeBytes = 5_001L + i) }
        val card = steps.take(2).mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 30L + i)) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(steps + card, Settings(), volumes = volumes, onDisk = { true })
        val out = Library.of(steps, Settings(), volumes = volumes, onDisk = { it.startsWith(VOLUME) })
        return Triple(both, out, checkNotNull(both.bookOf(card[0].path)) to checkNotNull(both.bookOf(steps[0].path)))
    }

    // 20k seeds 884, 328: a copy never played or marked, only sped up later, came first and read 0:00 (R12).
    @Test
    fun `R12 a speed on a copy never played keeps the other copy's place once that copy is out`() {
        val keeper = song("Audiobooks/Lantern Keeper.m4b", durationMs = 3_600_000).copy(sizeBytes = 9_000)
        val (phone, card) = keeper.copy(ref = SongRef(keeper.path, 1)) to keeper.copy(ref = SongRef(keeper.path.replace(VOLUME, CARD), 2))
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(listOf(phone, card), Settings(), volumes = volumes, onDisk = { true })
        val left = Library.of(listOf(phone), Settings(), volumes = volumes, onDisk = { it == phone.path })
        val state = BookState().withPlace(checkNotNull(both.bookOf(phone.path)), BookPlace(0, 60_000), NOW, both, PlaceWrite.HEARD).withSpeed(checkNotNull(both.bookOf(card.path)), Speed(1.5f), NOW + 5, both)
        assertEquals(List(2) { BookPlace(0, 60_000) to 1.5f }, listOf(state, state.settled(left)).map { it.playPlaceOf(left.only(), left) to it.readOf(left.only(), left).speed.speed })
    }

    // Seed 12: the card's copy renamed with its id kept. Its twin on the phone placed the entry there and settle took it
    // home, so the renamed file read Not started once the phone's copy was not listed. The id comes first (M2 before M14).
    @Test
    fun `M14 a copy renamed with its id is read on its renamed file, never on the other copy by its twin, before and after settle`() {
        val notes = song("Audiobooks/Tin Roof Notes.mp3", album = "Tin Roof Notes", id = 5, durationMs = 3_600_000).copy(sizeBytes = 8_000)
        val card = notes.copy(ref = SongRef(notes.path.replace(VOLUME, CARD), 526))
        val renamed = card.copy(ref = SongRef(card.path.replace("Notes.mp3", "Notes r0.mp3"), 526))
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        fun at(songs: List<Song>) = Library.of(songs, Settings(), volumes = volumes, onDisk = { path -> path.startsWith(VOLUME) || songs.any { it.path == path } })
        val (both, after, partial) = listOf(at(listOf(notes, card)), at(listOf(notes, renamed)), at(listOf(renamed)))
        val state = BookState().withPlace(checkNotNull(both.bookOf(card.path)), BookPlace(0, 1_669_000), NOW, both, PlaceWrite.HEARD)
        val reads = listOf(state, state.settled(after)).flatMap { now ->
            listOf(after to renamed, after to notes, partial to renamed).map { (library, song) -> now.playPlaceOf(checkNotNull(library.bookOf(song.path)), library) }
        }
        assertEquals(List(2) { listOf(BookPlace(0, 1_669_000), BookPlace(), BookPlace(0, 1_669_000)) }.flatten(), reads)
        assertEquals(BookPlace(0, 1_669_000), state.settled(after).settled(partial).playPlaceOf(partial.only(), partial))
    }

    // Seed 67140: the phone's entry keeps a carried path that is listed as a book of its own. With the phone's copy deleted,
    // that listed carried path kept the entry from its twin on the card, and the card's earlier place was read.
    @Test
    fun `M14 a carried path listed elsewhere never keeps the entry played last from its twin, before and after settle`() {
        val salt = song("Audiobooks/Salt Archive.mp3", genre = "Audiobook", id = 1, durationMs = 1_200_000).copy(sizeBytes = 1_000_000)
        val tales = song("Audiobooks/Salt Archive Tales.mp3", genre = "Audiobook", id = 2, durationMs = 1_200_000).copy(sizeBytes = 1_007_919)
        val notes = song("Audiobooks/Salt Archive Notes.mp3", genre = "Audiobook", id = 3, durationMs = 1_200_000).copy(sizeBytes = 1_015_838)
        val card = salt.copy(ref = SongRef(salt.path.replace(VOLUME, CARD), 8))
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val deleted = Library.of(listOf(tales, notes, card), Settings(), volumes = volumes, onDisk = { it != salt.path })
        // As the app wrote them (seed 67140): the speed set while Tales was not listed carried it on the phone's entry.
        val loose = BookEntry("${VOLUME}Audiobooks?", "", parts = listOf(salt, tales, notes).map { it.path }, place = BookPlace(1, 298_880), partPath = tales.path, lastPlayedAt = NOW - 20, partIds = listOf(1, 2, 3), partSizes = listOf(1_000_000, 1_007_919, 1_015_838))
        val phone = BookEntry(salt.path, "Salt Archive", parts = listOf(tales.path, salt.path), place = BookPlace(1, 892_000), partPath = salt.path, speed = Speed(2f), lastPlayedAt = NOW + 1, partIds = listOf(2, 1), partSizes = listOf(1_007_919, 1_000_000), carried = setOf(tales.path), supersedes = setOf(loose.id), speedSetAt = NOW - 10)
        val onCard = BookEntry(card.path, "Salt Archive", parts = listOf(card.path), place = BookPlace(0, 150_000), partPath = card.path, lastPlayedAt = NOW, partIds = listOf(8), partSizes = listOf(1_000_000))
        val state = BookState(books = listOf(loose, phone, onCard).associateBy { it.id })
        assertEquals(List(2) { BookPlace(0, 892_000) }, listOf(state, state.settled(deleted)).map { it.playPlaceOf(checkNotNull(deleted.bookOf(card.path)), deleted) })
    }

    // Seed 92231: each write stored the speed it read, 1x on a book never given one, so the copy played later read 1x over
    // the 4.6.0 speed the phone's entry kept once its first file moved to the card beside the copy.
    @Test
    fun `H1 a write stores no speed on a book never given one, so a 4_6_0 speed holds when a move joins a copy played later`() {
        val road = (1..2).map { song("Audiobooks/Lantern Road/0$it.mp3", album = "Lantern Road", track = it, id = 70L + it, durationMs = 1_200_000).copy(sizeBytes = 7_000L + it) }
        val card = road.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 80L + i)) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(road + card[1], Settings(), volumes = volumes, onDisk = { true })
        val (key, old) = piece(road, at = road[0], ms = 100_000, played = NOW - 10, speed = 1.25f, id = folderBookId(road[0].path.substringBeforeLast('/'), "Lantern Road")).let { (k, e) -> k to e.copy(partIds = emptyList(), partSizes = emptyList()) }
        val onCard = checkNotNull(both.bookOf(card[1].path))
        val played = BookState(books = mapOf(key to old)).withPlace(checkNotNull(both.bookOf(road[0].path)), BookPlace(0, 200_000), NOW, both, PlaceWrite.HEARD)
            .withPlace(onCard, BookPlace(0, 300_000), NOW + 1, both, PlaceWrite.HEARD).withPlace(onCard, BookPlace(0, 310_000), NOW + 2, both, PlaceWrite.HEARD)
        val copy = played.books.values.single { card[1].path in it.parts }
        // Downgrade: 4.6.0 reads no speed as 1x (speedOf, BookStore.kt:128 at v4.6.0).
        assertEquals(listOf(null, null), listOf(copy.speed, V460Json.decode(BooksJson.encode(played))!!.books.getValue(copy.id).speed))
        val moved = Library.of(card, Settings(), volumes = volumes, onDisk = { it in card.map(Song::path) })
        assertEquals(List(2) { Speed(1.25f) }, listOf(played, played.settled(moved)).map { it.readOf(checkNotNull(moved.bookOf(card[0].path)), moved).speed })
    }

    // Seed 24995: the folder entry the single file's entry supersedes held id 10 too, so settle moved neither to the folder
    // the file was moved into, and the file read at its start.
    @Test
    fun `M6 an entry another supersedes never holds a moved file back from it in settle`() {
        val part = song("Audiobooks/Salt Archive/Part 1.m4b", album = "Salt Archive", id = 9, durationMs = 3_600_000).copy(sizeBytes = 9_000)
        val six = song("Audiobooks/Salt Archive/06 r1.m4b", album = "Salt Archive", id = 10, durationMs = 3_600_000).copy(sizeBytes = 10_000)
        val moved = six.copy(ref = SongRef(six.path.replace("/Salt Archive/", "/Salt Archive m0/"), 10))
        val folder = BookEntry(folderBookId("${VOLUME}Audiobooks/Salt Archive", "Salt Archive"), "Salt Archive", parts = listOf(part.path, six.path), place = BookPlace(0, 241_000), partPath = part.path, lastPlayedAt = NOW, partIds = listOf(9, 10), partSizes = listOf(9_000, 10_000))
        val single = BookEntry(six.path, "06 r1", parts = listOf(six.path), place = BookPlace(0, 1_213_000), partPath = six.path, lastPlayedAt = NOW + 1, partIds = listOf(10), partSizes = listOf(10_000), supersedes = setOf(folder.id))
        val library = Library.of(listOf(moved), Settings(), volumes = setOf("/storage/emulated/0"), onDisk = { it == moved.path })
        val settled = BookState(books = listOf(folder, single).associateBy { it.id }).settled(library)
        assertEquals(BookPlace(0, 1_213_000), settled.playPlaceOf(checkNotNull(library.bookOf(moved.path)), library))
    }

    // Seed 27277: the disc entry the merged one supersedes found the renamed file by its id too, so settle stored it for
    // neither, and the move to the card lost the place on it.
    @Test
    fun `M6 an entry another supersedes never holds a renamed file back from it in settle, so a move keeps the place`() {
        val moon = (1..2).flatMap { d -> (1..3).map { song("Audiobooks/Paper Moon/CD$d/0$it.mp3", album = "Paper Moon", track = it, disc = d, id = 10L * d + it, durationMs = 1_800_000).copy(sizeBytes = 6_000L + 10 * d + it) } }
        val (one, three, disc2) = Triple(moon[0], moon[2], moon[3])
        val renamed = disc2.copy(ref = SongRef(disc2.path.replace("/01.mp3", "/10 r0.mp3"), disc2.ref.mediaStoreId))
        val cd2 = BookEntry(folderBookId("${VOLUME}Audiobooks/Paper Moon/CD2", "Paper Moon"), "Paper Moon", parts = listOf(disc2.path, moon[4].path), lastPlayedAt = NOW - 10, partIds = listOf(21, 22), partSizes = listOf(6_021, 6_022))
        val merged = BookEntry(folderBookId("${VOLUME}Audiobooks/Paper Moon", "Paper Moon"), "Paper Moon", parts = listOf(one.path, three.path, disc2.path), place = BookPlace(2, 17_000), partPath = disc2.path, lastPlayedAt = NOW, partIds = listOf(11, 13, 21), partSizes = listOf(6_011, 6_013, 6_021), supersedes = setOf(cd2.id))
        val here = Library.of(listOf(one, three, renamed), Settings(), volumes = setOf("/storage/emulated/0"), onDisk = { it in setOf(one.path, three.path, renamed.path) })
        val settled = BookState(books = listOf(cd2, merged).associateBy { it.id }).settled(here)
        val card = listOf(one, three, renamed).mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 90L + i)) }
        val there = Library.of(card, Settings(), volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111"), onDisk = { it in card.map(Song::path) })
        assertEquals(List(2) { BookPlace(2, 17_000) }, listOf(settled, settled.settled(there)).map { it.playPlaceOf(checkNotNull(there.bookOf(card[2].path)), there) })
    }

    // Seeds 90411, 95610: a speed set while the card's file of the place was not listed marked it carried, and a carried path
    // never twinned, so with the card out the phone's earlier place was read.
    @Test
    fun `M14 the entry's own place file twins though carried, so the copy played later still gives the place once its card is out`() {
        val road = (1..2).map { song("Audiobooks/Lantern Road/0$it.mp3", album = "Lantern Road", track = it, id = 50L + it, durationMs = 1_200_000).copy(sizeBytes = 8_000L + it) }
        val card = road.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 60L + i)) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(card + road, Settings(), volumes = volumes, onDisk = { true })
        val played = BookState().withPlace(checkNotNull(both.bookOf(road[1].path)), BookPlace(1, 200_000), NOW, both, PlaceWrite.HEARD).withPlace(checkNotNull(both.bookOf(card[1].path)), BookPlace(1, 529_000), NOW + 1, both, PlaceWrite.HEARD)
        val partial = Library.of(listOf(card[0]) + road, Settings(), volumes = volumes, onDisk = { true })
        val sped = played.withSpeed(checkNotNull(partial.bookOf(card[0].path)), Speed(1.25f), NOW + 2, partial)
        assertTrue(card[1].path in sped.books.values.single { card[0].path in it.parts }.carried)
        val out = Library.of(listOf(road[1]), Settings(), volumes = setOf("/storage/emulated/0"), onDisk = { it == road[1].path })
        val phone = checkNotNull(out.bookOf(road[1].path))
        assertEquals(List(2) { BookPlace(0, 529_000) }, listOf(sped, sped.settled(out)).map { it.playPlaceOf(phone, out) })
    }

    // Seed 98546: a disc in Folders to skip that holds none of the place kept the phone's entry home, so with its file of the place
    // deleted it never joined the card's copy by its twin, and the card's earlier place was read.
    @Test
    fun `M14 a listed file in Folders to skip that holds none of the place never keeps the entry played last from its twin`() {
        val tide = (1..2).map { cd -> song("Audiobooks/Glass Tide/CD$cd/01.mp3", album = "Glass Tide", disc = cd, id = 20L + cd, durationMs = 1_200_000).copy(sizeBytes = 7_000L + cd) }
        val card = tide.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 30L + i)) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(card + tide, Settings(), volumes = volumes, onDisk = { true })
        val played = BookState().withPlace(checkNotNull(both.bookOf(card[1].path)), BookPlace(1, 389_000), NOW, both, PlaceWrite.HEARD).withPlace(checkNotNull(both.bookOf(tide[1].path)), BookPlace(1, 411_000), NOW + 1, both, PlaceWrite.HEARD)
        val skipped = Library.of(card + tide[0], Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Glass Tide/CD1"))), volumes = volumes, onDisk = { it != tide[1].path })
        val cards = checkNotNull(skipped.bookOf(card[1].path))
        assertEquals(List(2) { card[1].path to 411_000L }, listOf(played, played.settled(skipped)).map { state -> checkNotNull(state.playPlaceOf(cards, skipped)).let { cards.parts[it.partIndex].path to it.positionMs } })
    }

    // Seed 18961: chapters read for the card's 02 after its 01 was deleted marked 01 carried, so with the card out its entry
    // no longer joined the phone's copy of 01 by its twin, and the phone's earlier place was read.
    @Test
    fun `a chapters write changes nothing that joins the entry, so the copy played later still gives the place once its card is out`() {
        val road = (1..2).map { song("Audiobooks/Lantern Road/0$it.mp3", album = "Lantern Road", track = it, durationMs = 1_200_000).copy(sizeBytes = 6_000L + it) }
        val card = road.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 19L + i)) }
        val phone = road[0].copy(ref = SongRef(road[0].path, 21))
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(card + phone, Settings(), volumes = volumes, onDisk = { true })
        val deleted = Library.of(listOf(card[1], phone), Settings(), volumes = volumes, onDisk = { it != card[0].path })
        val out = Library.of(listOf(phone), Settings(), volumes = setOf("/storage/emulated/0"), onDisk = { it == phone.path })
        val played = BookState().withPlace(checkNotNull(both.bookOf(phone.path)), BookPlace(0, 276_000), NOW, both, PlaceWrite.HEARD).withPlace(checkNotNull(both.bookOf(card[0].path)), BookPlace(0, 392_000), NOW + 1, both, PlaceWrite.HEARD)
        val cards = checkNotNull(deleted.bookOf(card[1].path))
        val read = played.withChapters(cards, chaptersStamp(card[1]), listOf(Chapter(0, 600_000, "One"), Chapter(600_000, 1_200_000, "Two")), deleted)
        assertEquals(List(2) { BookPlace(0, 392_000) }, listOf(read, read.settled(out)).map { it.playPlaceOf(out.only(), out) })
        assertEquals(played.books.mapValues { it.value.copy(chapters = null, chaptersStamp = null) }, read.books.mapValues { it.value.copy(chapters = null, chaptersStamp = null) })
        assertEquals(2, read.entryOf(cards, deleted)?.chapters?.size)
    }

    // Seed 13917: restore leaves the card's entry with no ids or sizes, so M9 reads it by title, author and relative paths;
    // the follow matched the relative paths alone, so another book with files of those names read its place too.
    @Test
    fun `M9 an entry read by its title and relative paths is read by its own book only, after a restore onto a new phone`() {
        val tin = (1..2).map { song("Audiobooks/Tin Roof/0$it.mp3", album = "Tin Roof", track = it, id = it.toLong(), durationMs = 1_200_000).copy(sizeBytes = 7_000L + it) }
        val orchard = (1..2).map { song("Audiobooks/Quiet Orchard/0$it.mp3", album = "Quiet Orchard", track = it, id = 4L + it, durationMs = 1_200_000).copy(sizeBytes = 8_000L + it) }
        val card = tin.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 11L + i)) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        val both = Library.of(card + tin + orchard, Settings(), volumes = volumes, onDisk = { true })
        val out = Library.of(tin + orchard, Settings(), volumes = setOf("/storage/emulated/0"), onDisk = { !it.startsWith(CARD) })
        val played = BookState().withPlace(checkNotNull(both.bookOf(card[1].path)), BookPlace(1, 277_000), NOW, both, PlaceWrite.HEARD)
        val spoken = (tin + orchard).mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, VOLUME + "Spoken/"), 40L + i)) }
        val phone = Library.of(spoken, Settings(), volumes = volumes, onDisk = { path -> spoken.any { it.path == path } })
        val restored = restored(played, out.all, spoken)
        val reads = listOf(restored, restored.settled(phone)).flatMap { state -> listOf(spoken[0], spoken[2]).map { state.readOf(checkNotNull(phone.bookOf(it.path)), phone).let { read -> read.place to read.started } } }
        assertEquals(listOf(tin, orchard).map { played.readOf(checkNotNull(out.bookOf(it[0].path)), out).let { read -> read.place to read.started } }, listOf(BookPlace(1, 277_000) to true, BookPlace() to false))
        assertEquals(List(2) { listOf(BookPlace(1, 277_000) to true, BookPlace() to false) }.flatten(), reads)
    }

    // Seed 45638: the card's copy at 02, its 02 not listed on the phone, the card then out. Rule B took the phone copy's own
    // place, 01, which the card's copy had passed: a speed set there, never played, or a play there before the card's.
    @Test
    fun `rule B never goes to a copy's own place on a file the place piece passed`() {
        val home = (1..5).map { song("Audiobooks/Paper Moon/0$it.mp3", album = "Paper Moon", track = it, id = it.toLong(), durationMs = 600_000).copy(sizeBytes = 5_000L + it) }
        val card = home.take(4).map { it.copy(ref = SongRef(it.path.replace(VOLUME, CARD), 10L + checkNotNull(it.ref.mediaStoreId))) }
        val volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111")
        fun at(songs: List<Song>) = Library.of(songs, Settings(), volumes = volumes, onDisk = { path -> path.startsWith(VOLUME) || songs.any { it.path == path } })
        val (both, partial, out) = listOf(at(home.take(4) + card), at(home.slice(listOf(0, 2, 4)) + card), at(home.slice(listOf(0, 2, 4))))
        val before: List<BookState.(Book, Library) -> BookState> = listOf({ _, _ -> this }, { book, library -> withPlace(book, BookPlace(0, 30_000), NOW - 1, library, PlaceWrite.HEARD) })
        for (phone in before) {
            val state = BookState().phone(checkNotNull(both.bookOf(home[0].path)), both).withPlace(checkNotNull(both.bookOf(card[0].path)), BookPlace(1, 77_000), NOW, both, PlaceWrite.HEARD)
                .withSpeed(checkNotNull(partial.bookOf(home[0].path)), Speed(2f), NOW + 1, partial)
            assertEquals(List(2) { BookPlace(1, 0) }, listOf(state, state.settled(out)).map { it.playPlaceOf(out.only(), out) })
        }
    }

    // R6 split: the place is the copy played last's, the speed the one the user set last (I3), here on the copy played earlier.
    @Test
    fun `M14 R6 a speed on the copy played earlier is read at the other's later place once its file is deleted, before and after settle`() {
        val keeper = song("Audiobooks/Lantern Keeper.m4b", durationMs = 3_600_000).copy(sizeBytes = 9_000)
        val (before, after, home) = homeAgain(keeper, { book, at -> withPlace(book, BookPlace(0, 60_000), NOW, at, PlaceWrite.HEARD) }, later = { book, at -> withSpeed(book, Speed(1.5f), NOW + 10, at) })
        assertEquals(List(2) { BookPlace(0, 90_000) to 1.5f }, listOf(before, after).map { it.playPlaceOf(home.only(), home) to it.readOf(home.only(), home).speed.speed })
    }


    @Test
    fun `M14 settle removes an older entry of the book only when it loses nothing of it`() {
        val keeper = song("Audiobooks/Lantern Keeper.m4b", durationMs = 3_600_000).copy(sizeBytes = 9_000)
        val chapters = listOf(Chapter(0, 1_000, "One"))
        val (_, one, home) = homeAgain(keeper, { book, at -> withPlace(book, BookPlace(0, 60_000), NOW, at, PlaceWrite.HEARD).withChapters(book, chaptersStamp(book.parts.single()), chapters, at) })
        assertEquals(setOf(home.only().id), one.books.keys)
        assertEquals(BookPlace(0, 90_000) to chapters, one.books.values.single().let { it.place to it.chapters })
        // A speed, or Finished, the latest has not: both entries stay, and the latest's place is read.
        for (older in listOf<BookState.(Book, Library) -> BookState>({ book, at -> withSpeed(book, Speed(1.5f), NOW, at) }, { book, at -> finished(book, NOW, at) })) {
            val (before, after, library) = homeAgain(keeper, older)
            assertEquals(before.books, after.books)
            assertRead(after.read(library), BookPlace(0, 90_000))
        }
        // Nor while the card's file is still on the disk there.
        val (before, after) = homeAgain(keeper, { book, at -> withPlace(book, BookPlace(0, 60_000), NOW, at, PlaceWrite.HEARD) }, there = true)
        assertEquals(before.books, after.books)
    }

    // X4: a card taken out is no move, so a write at home never removes the entry that stores its files.
    @Test
    fun `M14 X4 a write on the phone's copy keeps the entry of the files on a card taken out`() = runTest {
        val stops = arrayOf(Triple(VOLUME, 3, BookPlace(0, 60_000)), Triple(CARD, 1, BookPlace(0, 120_000)))
        val card = trips(tinOnPhone, *stops).first.books.values.single()
        val after = trips(tinOnPhone, *stops, Triple(VOLUME, 3, BookPlace(2, 30_000)), pulledLast = true)
        assertPlays(BookPlace(2, 30_000), after)
        assertEquals(card, after.first.books[card.id])
    }

    private companion object {
        const val CARD: String = "/storage/AAAA-1111/"
        /** After every time Books460 and [piece] store, as a write of the user's is. */
        const val NOW: Long = 1_900_000_000_000L
    }
}
