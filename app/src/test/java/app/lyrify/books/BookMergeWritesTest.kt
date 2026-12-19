package app.lyrify.books

import app.lyrify.backup.BackupFixtures
import app.lyrify.backup.BackupSnapshot
import app.lyrify.backup.MemoryStores
import app.lyrify.backup.RestorePlan
import app.lyrify.backup.Section
import app.lyrify.books.v460.BookEntry as V460Entry
import app.lyrify.books.v460.BookMarks as V460Marks
import app.lyrify.books.v460.BookPlace as V460Place
import app.lyrify.books.v460.BookState as V460State
import app.lyrify.books.v460.BooksJson as V460Json
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.Bookmark
import app.lyrify.player.SongState
import app.lyrify.player.Speed
import app.lyrify.player.followLibrary
import app.lyrify.player.marksOf
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.ui.bookmarkGroups
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The merge table's write and store rows (D, P, MK, W, X) and the 4.6.0 upgrade and round trips. Made-up names only. */
class BookMergeWritesTest : BookMergeRows() {
    /** An `.m4b` file [name] in [folder], 30 minutes, titled [title]. */
    private fun pM4b(name: String, album: String?, id: Long, folder: String = "Audiobooks/Iron Orchard", title: String = name): Song =
        song("$folder/$name.m4b", title = title, album = album, id = id, durationMs = 1_800_000)

    /** "Iron Orchard Part 1" to "Part 3": one P1 set. */
    private fun pParts(): List<Song> = (1..3).map { pM4b("Iron Orchard Part $it", "Iron Orchard", it.toLong()) }

    /** A 4.6.0 entry of the single book [file]: keyed by its path, titled by its title, at [ms] on it when given. */
    private fun pSingle(file: Song, ms: Long? = null, played: Long? = null, finished: Boolean = false, speed: Float? = null): Pair<String, BookEntry> =
        piece(listOf(file), at = ms?.let { file }, ms = ms ?: 0, played = played, finished = finished, speed = speed, id = file.path)
            .let { (id, entry) -> id to entry.copy(title = file.title) }

    /** [a] and [b] are two books, each read from its own entry alone. */
    private fun pSeparate(a: Song, b: Song) {
        val library = lib(listOf(a, b))
        assertEquals(2, library.books.size)
        val state = state(pSingle(a, ms = 100_000, played = 10, speed = 1.25f), pSingle(b, finished = true, played = 20))
        val first = state.read(library, library.bookOf(a.path)!!)
        assertRead(first, BookPlace(0, 100_000))
        assertEquals(Speed(1.25f), first.speed)
        assertEquals(10L, first.playedAt)
        val second = state.read(library, library.bookOf(b.path)!!)
        assertRead(second, BookPlace(), finished = true)
        assertEquals(Speed(), second.speed)
        assertEquals(20L, second.playedAt)
    }

    /** Disc [cd] of a book outside the Audiobooks folder, so no file of it has a book signal. */
    private fun kDisc(cd: Int): List<Song> =
        (1..4).map { song("Talks/Lantern Road/CD$cd/%02d.mp3".format(it), album = "Lantern Road", track = it, disc = cd, id = 1000L * cd + it, durationMs = 1_800_000) }

    @Test
    fun `D1 a deleted disc's unfinished entry keeps the book unfinished and gives its rule B place as the place piece`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1)
        val read = state(piece(cd1, finished = true, played = 10), piece(cd2, at = cd2[1], ms = 60_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), cd1[3], 1_800_000), kind = PlaceKind.END_SHOWN)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `D1 a deleted disc's finished entry does not block finished`() {
        val cd1 = disc(1)
        val read = state(piece(cd1, finished = true, played = 10), piece(disc(2), finished = true, played = 20)).read(lib(cd1))
        assertRead(read, BookPlace(), finished = true)
        assertNull(read.partPath)
    }

    @Test
    fun `D1 a set-aside entry is kept by every write, and a newer write supersedes it`() {
        val cd1 = disc(1)
        val library = lib(cd1)
        val book = library.only()
        val gone = piece(disc(2), at = disc(2)[1], ms = 60_000, played = 20)
        val state = state(piece(cd1, finished = true, played = 10), gone)
        listOf(
            state.withPlace(book, on(book, cd1[0], 5_000), 100, library, PlaceWrite.HEARD),
            state.finished(book, 100, library),
            state.startOver(book, 100, library),
            state.markFinished(book, 100, library),
            state.withSpeed(book, Speed(1.25f), 100, library),
        ).forEach { written -> assertEquals(gone.second, written.books[gone.first]) }
        assertRead(state.markFinished(book, 100, library).read(library), BookPlace(), finished = true)
    }

    @Test
    fun `D2 a deleted m4b in a flat folder of standalone books leaves every other book its own state`() {
        val north = pM4b("North Wind", "North Wind", 1, "Audiobooks/Shelf")
        val salt = pM4b("Salt Harbour", "Salt Harbour", 2, "Audiobooks/Shelf")
        val copper = pM4b("Copper Bell", "Copper Bell", 3, "Audiobooks/Shelf")
        val library = lib(listOf(north, copper))
        val gone = pSingle(salt, ms = 500_000, played = 30, speed = 2f)
        val state = state(pSingle(north, ms = 300_000, played = 10, speed = 1.25f), pSingle(copper, finished = true, played = 20), gone)
        val northBook = library.bookOf(north.path)!!
        val read = state.read(library, northBook)
        assertRead(read, BookPlace(0, 300_000))
        assertEquals(Speed(1.25f), read.speed)
        assertEquals(10L, read.playedAt)
        val copperRead = state.read(library, library.bookOf(copper.path)!!)
        assertRead(copperRead, BookPlace(), finished = true)
        assertEquals(20L, copperRead.playedAt)
        assertEquals(gone.second, state.withPlace(northBook, BookPlace(0, 400_000), 100, library, PlaceWrite.HEARD).books[gone.first])
    }

    @Test
    fun `D2 a deleted mp3 book beside books of other albums in its folder is a piece of none of them`() {
        val tide = song("Audiobooks/Shelf/Tide Clock.mp3", album = "Tide Clock", id = 11, durationMs = 1_800_000)
        val salt = song("Audiobooks/Shelf/Salt Harbour.mp3", album = "Salt Harbour", id = 12, durationMs = 1_800_000)
        val read = state(piece(listOf(tide), at = tide, ms = 300_000, played = 10), piece(listOf(salt), at = salt, ms = 500_000, played = 30, speed = 2f)).read(lib(listOf(tide)))
        assertRead(read, BookPlace(0, 300_000))
        assertEquals(Speed(), read.speed)
        assertEquals(10L, read.playedAt)
    }

    @Test
    fun `D3 two disc-named m4b files with different albums are two books, and a deleted one maps to neither`() {
        val one = pM4b("Ember Tide (Disc 1)", "Ember Tide", 1, "Audiobooks/Ember Tide")
        val two = pM4b("Ember Tide (Disc 2)", "Ember Tide Extras", 2, "Audiobooks/Ember Tide")
        assertEquals(2, lib(listOf(one, two)).books.size)
        val library = lib(listOf(two))
        val book = library.only()
        val gone = pSingle(one, ms = 900_000, played = 20, speed = 2f)
        val state = state(gone, pSingle(two, finished = true, played = 10, speed = 1.25f))
        val read = state.read(library, book)
        assertRead(read, BookPlace(), finished = true)
        assertEquals(Speed(1.25f), read.speed)
        assertEquals(10L, read.playedAt)
        assertEquals(gone.second, state.withSpeed(book, Speed(1.5f), 100, library).books[gone.first])
    }

    @Test
    fun `D4 a deleted part whose title names the one set in its folder keeps that set unfinished`() {
        val (p1, p2, p3) = pParts()
        val library = lib(listOf(p1, p2))
        val read = state(pSingle(p1, finished = true, played = 10), pSingle(p2, finished = true, played = 15), pSingle(p3, ms = 600_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), p2, 1_800_000), kind = PlaceKind.END_SHOWN)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `D4 a deleted part whose number a present part has maps nowhere`() {
        val (p1, p2) = pParts()
        val stale = pM4b("Iron Orchard Part 2 (old)", "Iron Orchard", 9, title = "Iron Orchard Part 2")
        val read = state(pSingle(p1, finished = true, played = 10), pSingle(p2, finished = true, played = 15, speed = 1.25f), pSingle(stale, ms = 600_000, played = 20, speed = 2f))
            .read(lib(listOf(p1, p2)))
        assertRead(read, BookPlace(), finished = true)
        assertEquals(Speed(1.25f), read.speed)
        assertEquals(15L, read.playedAt)
    }

    @Test
    fun `D4 the set-aside part is kept by a write, which supersedes it`() {
        val (p1, p2, p3) = pParts()
        val library = lib(listOf(p1, p2))
        val gone = pSingle(p3, ms = 600_000, played = 20)
        val done = state(pSingle(p1, finished = true, played = 10), pSingle(p2, finished = true, played = 15), gone).markFinished(library.only(), 100, library)
        assertEquals(gone.second, done.books[gone.first])
        assertRead(done.read(library), BookPlace(), finished = true)
    }

    @Test
    fun `D7 a deleted stray of another edition titled like an unplayed part covers nothing, so the set reads unfinished at that part's start`() {
        val (p1, p2, p3) = pParts()
        val stray = pM4b("Iron Orchard Part 3 (abridged)", "Iron Orchard Abridged", 9, title = p3.title).copy(sizeBytes = 2_500_000)
        val library = lib(listOf(p1, p2, p3))
        val read = state(pSingle(p1, finished = true, played = 10), pSingle(p2, finished = true, played = 15), pSingle(stray, finished = true, played = 20)).read(library)
        assertRead(read, on(library.only(), p3), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `D5 of a book kept under its id and its pre-PF10 id, the one played last owns the files`() {
        val cd1 = disc(1)
        val library = lib(cd1)
        val old = oldFolderBookId(piece(cd1).first)!!
        val finishedLast = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10), piece(cd1, finished = true, played = 20, id = old)).read(library)
        assertRead(finishedLast, BookPlace(), finished = true)
        assertNull(finishedLast.partPath)
        val listeningLast = state(piece(cd1, at = cd1[2], ms = 7_000, played = 20), piece(cd1, finished = true, played = 10, id = old)).read(library)
        assertRead(listeningLast, on(library.only(), cd1[2], 7_000))
        assertEquals(20L, listeningLast.playedAt)
    }

    @Test
    fun `D5 on an equal played time the pair is ordered by place, then by id`() {
        val cd1 = disc(1)
        val library = lib(cd1)
        val book = library.only()
        val old = oldFolderBookId(piece(cd1).first)!!
        assertRead(state(piece(cd1, played = 10), piece(cd1, at = cd1[1], ms = 5_000, played = 10, id = old)).read(library), on(book, cd1[1], 5_000))
        val same = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10, speed = 1.25f), piece(cd1, at = cd1[1], ms = 5_000, played = 10, speed = 1.75f, id = old)).read(library)
        assertRead(same, on(book, cd1[1], 5_000))
        assertEquals(Speed(1.25f), same.speed)
    }

    @Test
    fun `D5 the next write folds both`() {
        val cd1 = disc(1)
        val library = lib(cd1)
        val book = library.only()
        val old = oldFolderBookId(piece(cd1).first)!!
        val written = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10), piece(cd1, at = cd1[1], ms = 5_000, played = 10, id = old)).withPlace(book, on(book, cd1[2]), 100, library, PlaceWrite.HEARD)
        assertEquals(setOf(book.id), written.books.keys)
    }

    @Test
    fun `D6 a later entry with a path the first does not list stays a piece through it`() {
        val cd1 = disc(1)
        val library = lib(cd1)
        val old = oldFolderBookId(piece(cd1).first)!!
        val first = piece(cd1.take(3), finished = true, played = 20, speed = 1.25f)
        val read = state(first, piece(cd1, at = cd1[3], ms = 500, played = 10, id = old)).read(library)
        assertRead(read, on(library.only(), cd1[3], 500))
        assertEquals(Speed(1.25f), read.speed)
        assertEquals(20L, read.playedAt)
        assertRead(state(first, piece(cd1, finished = true, played = 10, id = old)).read(library), BookPlace(), finished = true)
    }

    @Test
    fun `D6 the next write folds both and keeps the place piece's place`() {
        val cd1 = disc(1)
        val library = lib(cd1)
        val book = library.only()
        val old = oldFolderBookId(piece(cd1).first)!!
        val written = state(piece(cd1.take(3), finished = true, played = 20), piece(cd1, at = cd1[3], ms = 500, played = 10, id = old)).withSpeed(book, Speed(1.5f), 100, library)
        assertEquals(setOf(book.id), written.books.keys)
        val read = written.read(library)
        assertRead(read, on(book, cd1[3], 500))
        assertEquals(Speed(1.5f), read.speed)
    }

    @Test
    fun `P1 numbered m4b parts of one title and album are one book read from each part's entry`() {
        val (p1, p2, p3) = pParts()
        val library = lib(listOf(p3, p1, p2))
        val book = library.only()
        assertEquals(listOf(p1, p2, p3).map { it.path }, book.parts.map { it.path })
        val read = state(pSingle(p1, finished = true, played = 10), pSingle(p2, ms = 900_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(book, p2, 900_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `P1 a spelled number and a leading zero are part numbers, Book Two is none, and a repeated number rejects the whole stem`() {
        val folder = "Audiobooks/Mixed Shelf"
        assertEquals(1, lib(listOf(pM4b("Harbour Lights, Part One", "Harbour Lights", 1, folder), pM4b("Harbour Lights, Part 02", "Harbour Lights", 2, folder))).books.size)
        assertEquals(2, lib(listOf(pM4b("Quiet Hills Book One", "Quiet Hills", 3, folder), pM4b("Quiet Hills Book Two", "Quiet Hills", 4, folder))).books.size)
        val stone = listOf(pM4b("Stone Path Part 1", "Stone Path", 5, folder), pM4b("Stone Path Pt 1", "Stone Path", 6, folder), pM4b("Stone Path Part 2", "Stone Path", 7, folder))
        assertEquals(3, lib(stone).books.size)
    }

    @Test
    fun `P1 parts titled only by their number join the album's folder book with its other files`() {
        val folder = "Audiobooks/Glass Fen"
        val intro = song("$folder/00 Intro.mp3", album = "Glass Fen", id = 30, durationMs = 1_800_000)
        val one = pM4b("Glass Fen 1", "Glass Fen", 31, folder, title = "Part 1")
        val two = pM4b("Glass Fen 2", "Glass Fen", 32, folder, title = "Part 2")
        assertEquals(setOf(intro.path, one.path, two.path), lib(listOf(intro, one, two)).only().parts.map { it.path }.toSet())
    }

    @Test
    fun `P2 a part renamed in its folder with the same id is found by id, at the same second`() {
        val (p1, p2, p3) = pParts()
        val renamed = pM4b("Iron Orchard Part 2 (remaster)", "Iron Orchard", 2, title = p2.title)
        val library = lib(listOf(p1, renamed, p3))
        val read = state(pSingle(p1, finished = true, played = 10), pSingle(p2, ms = 900_000, played = 20)).read(library)
        assertRead(read, on(library.only(), renamed, 900_000), kind = PlaceKind.DIRECT)
        assertEquals(renamed.path, read.partPath)
    }

    @Test
    fun `P3 a part renamed with a new id and its title kept is that part renamed, read at its saved place`() {
        val (p1, p2, p3) = pParts()
        val copy = pM4b("Copy of Iron Orchard Part 2", "Iron Orchard", 22, title = p2.title)
        val library = lib(listOf(p1, copy, p3))
        val read = state(pSingle(p1, finished = true, played = 10), pSingle(p2, ms = 900_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), copy, 900_000), kind = PlaceKind.DIRECT)
        assertEquals(copy.path, read.partPath)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `P3 a part renamed with a new id whose number is absent from the set is set aside and the place goes on to the next part's start`() {
        val (p1, p2, p3) = pParts()
        // A new title too, so it is a book of its own and the set has no part 2.
        val copy = pM4b("Copy of Iron Orchard Part 2", "Iron Orchard", 22)
        val library = lib(listOf(p1, copy, p3))
        val book = library.bookOf(p1.path)!!
        val read = state(pSingle(p1, finished = true, played = 10), pSingle(p2, ms = 900_000, played = 20, speed = 1.5f)).read(library, book)
        assertRead(read, on(book, p3), kind = PlaceKind.FALLBACK)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `P3 a part renamed with a new id and its title kept but another size than noted is set aside and the place goes on to the next part's start`() {
        val (p1, p2, p3) = pParts()
        val copy = pM4b("Copy of Iron Orchard Part 2", "Iron Orchard", 22, title = p2.title).copy(sizeBytes = 5_000_000)
        val library = lib(listOf(p1, copy, p3))
        val read = state(pSingle(p1, finished = true, played = 10), pSingle(p2, ms = 900_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), p3), kind = PlaceKind.FALLBACK)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `P3 a part renamed with a new id and its title kept, its entry noting no size, is set aside and the place goes on to the next part's start`() {
        val (p1, p2, p3) = pParts()
        val copy = pM4b("Copy of Iron Orchard Part 2", "Iron Orchard", 22, title = p2.title)
        val library = lib(listOf(p1, copy, p3))
        val unsized = pSingle(p2, ms = 900_000, played = 20, speed = 1.5f).let { (id, entry) -> id to entry.copy(partSizes = emptyList()) }
        val read = state(pSingle(p1, finished = true, played = 10), unsized).read(library)
        assertRead(read, on(library.only(), p3), kind = PlaceKind.FALLBACK)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `P3 the next part's own place wins when that part is a readable piece`() {
        val (p1, p2, p3) = pParts()
        // TEST CHANGED: P3 (r15): a free file of the set with part 2's number is that part renamed, so this case needs the number absent.
        val copy = pM4b("Copy of Iron Orchard Part 2", "Iron Orchard", 22)
        val library = lib(listOf(p1, copy, p3))
        val book = library.bookOf(p1.path)!!
        val read = state(pSingle(p1, finished = true, played = 10), pSingle(p2, ms = 900_000, played = 20), pSingle(p3, ms = 300_000, played = 5)).read(library, book)
        assertRead(read, on(book, p3, 300_000))
    }

    @Test
    fun `P4 a part never played between finished parts is uncovered, so the book reads unfinished at its start`() {
        val (p1, p2, p3) = pParts()
        val library = lib(listOf(p1, p2, p3))
        val read = state(pSingle(p1, finished = true, played = 10), pSingle(p3, finished = true, played = 20, speed = 1.25f)).read(library)
        assertRead(read, on(library.only(), p2))
        assertEquals(Speed(1.25f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `P5 untagged m4b files titled by a bare number are separate books`() =
        pSeparate(pM4b("1931", null, 1, "Audiobooks/Shelf"), pM4b("1947", null, 2, "Audiobooks/Shelf"))

    @Test
    fun `P5 episodes of a series album with no part word are separate books`() =
        pSeparate(pM4b("Episode 1", "Fen Stories", 1, "Audiobooks/Fen Stories"), pM4b("Episode 2", "Fen Stories", 2, "Audiobooks/Fen Stories"))

    @Test
    fun `P5 numbered parts with no album tag are separate books`() =
        pSeparate(pM4b("Cold River Part 1", null, 1, "Audiobooks/Cold River"), pM4b("Cold River Part 2", null, 2, "Audiobooks/Cold River"))

    @Test
    fun `P5 numbered parts straight in the Audiobooks folder are separate books`() =
        pSeparate(pM4b("Lamp Hollow Part 1", "Lamp Hollow", 1, "Audiobooks"), pM4b("Lamp Hollow Part 2", "Lamp Hollow", 2, "Audiobooks"))

    @Test
    fun `MK1 a song mark follows its file renamed with the same id, its book's entry with it, and a write keeps the mark as stored`() {
        val walk = song("Talks/Long Walk.mp3", album = "Long Walk", id = 50, durationMs = 1_800_000)
        val renamed = song("Talks/Long Walk (Full).mp3", album = "Long Walk", id = 50, durationMs = 1_800_000)
        val marks = BookState(marks = BookMarks(songs = setOf(walk.path))).withFiles(listOf(walk)).marks
        val library = lib(listOf(renamed), marks)
        val book = library.only()
        assertEquals(renamed.path, book.id)
        val state = BookState(mapOf(pSingle(walk, ms = 400_000, played = 10)), marks)
        assertRead(state.read(library), BookPlace(0, 400_000))
        assertEquals(marks, state.withPlace(book, BookPlace(0, 500_000), 100, library, PlaceWrite.HEARD).marks)
    }

    @Test
    fun `MK1 a folder mark follows its folder renamed only when every noted file is found there and nothing else is`() {
        val before = (1..2).map { song("Talks/Night Shift/%02d.mp3".format(it), album = "Night Shift", track = it, id = 60L + it, durationMs = 1_800_000) }
        val after = (1..2).map { song("Talks/Night Shift (Full)/%02d.mp3".format(it), album = "Night Shift", track = it, id = 60L + it, durationMs = 1_800_000) }
        val marks = BookState(marks = BookMarks(folders = setOf("Talks/Night Shift"))).withFiles(before).marks
        assertEquals(after.map { it.path }, lib(after, marks).only().parts.map { it.path })
        val extra = song("Talks/Night Shift (Full)/03.mp3", album = "Night Shift", track = 3, id = 70, durationMs = 1_800_000)
        assertEquals(emptyList<Book>(), lib(after + extra, marks).books)
    }

    @Test
    fun `MK2 two marks that would follow onto one file both stay stored, and neither applies there`() {
        val walk = song("Talks/Long Walk.mp3", album = "Long Walk", id = 50, durationMs = 1_800_000)
        val copy = song("Talks/Long Walk (copy).mp3", album = "Long Walk", id = 50, durationMs = 1_800_000)
        val now = song("Talks/Long Walk (Full).mp3", album = "Long Walk", id = 50, durationMs = 1_800_000)
        val marks = BookState(marks = BookMarks(songs = setOf(walk.path, copy.path))).withFiles(listOf(walk, copy)).marks
        val library = lib(listOf(now), marks)
        assertEquals(emptyList<Book>(), library.books)
        assertEquals(marks.copy(files = emptyMap()), BookState(marks = marks).settled(library).marks.copy(files = emptyMap()))
    }

    @Test
    fun `MK3 a mark whose file is gone stays stored, applies to no other file, and applies again when the file is back`() {
        val walk = song("Talks/Long Walk.mp3", album = "Long Walk", id = 50, durationMs = 1_800_000)
        val other = song("Talks/Short Walk.mp3", album = "Short Walk", id = 51, durationMs = 1_800_000)
        val cd1 = disc(1)
        val marks = BookState(marks = BookMarks(songs = setOf(walk.path))).withFiles(listOf(walk)).marks
        val library = lib(cd1 + other, marks)
        assertNull(library.bookOf(other.path))
        val book = library.only()
        val entry = pSingle(walk, ms = 400_000, played = 10)
        val state = BookState(mapOf(entry, piece(cd1, at = cd1[0], ms = 5_000, played = 5)), marks)
        assertEquals(marks.copy(files = emptyMap()), state.settled(library).marks.copy(files = emptyMap()))
        val written = state.withPlace(book, on(book, cd1[1]), 100, library, PlaceWrite.HEARD)
        assertEquals(marks, written.marks)
        assertEquals(entry.second, written.books[entry.first])
        val back = lib(cd1 + other + walk, marks)
        assertRead(written.read(back, back.bookOf(walk.path)!!), BookPlace(0, 400_000))
    }

    @Test
    fun `MK4 Tools Bookmarks lists a gone part's bookmark under its own path, as before`() {
        val cd1 = disc(1)
        val songs = SongState().withBookmark(cd1[2].ref, 60_000, "Quote")!!.first
        val group = bookmarkGroups(songs, lib(cd1 - cd1[2])).single()
        assertEquals(cd1[2].path, group.key)
        assertNull(group.book)
        assertNull(group.song)
        assertEquals(listOf(cd1[2].path to 60_000L), group.marks.map { it.song.path to it.mark.positionMs })
    }

    @Test
    fun `MK4 the book's sheet shows a gone part's bookmark at the start of the next file that exists, and at its stored place once back`() {
        // Asserted through the sheet's data source (BooksScreen.kt: SongState.marksOf(path, book)).
        val cd1 = disc(1)
        val songs = SongState().withBookmark(cd1[2].ref, 60_000, "Quote")!!.first
        val book = lib(cd1 - cd1[2]).only()
        assertEquals(listOf(cd1[3].path to 0L), songs.marksOf(book.parts.first().path, book, lib(cd1 - cd1[2]), BookState()).map { it.song.path to it.mark.positionMs })
        val back = lib(cd1).only()
        assertEquals(listOf(cd1[2].path to 60_000L), songs.marksOf(back.parts.first().path, back, lib(cd1), BookState()).map { it.song.path to it.mark.positionMs })
    }

    @Test
    fun `MK4 a bookmark on the gone last file shows at the end of the book's last file`() {
        val cd1 = disc(1)
        val songs = SongState().withBookmark(cd1[3].ref, 60_000, "")!!.first
        val book = lib(cd1 - cd1[3]).only()
        assertEquals(listOf(cd1[2].path to 1_800_000L), songs.marksOf(book.parts.first().path, book, lib(cd1 - cd1[3]), BookState()).map { it.song.path to it.mark.positionMs })
    }

    @Test
    fun `MK4 a library read keeps a gone part's bookmark on its stored path and second, and drops a gone song's as before`() {
        val cd1 = disc(1)
        val tune = song("Music/Harbour Glass/01 Paper Lantern.mp3", album = "Harbour Glass", id = 70, durationMs = 240_000)
        val (marked, mark) = SongState().withBookmark(cd1[2].ref, 60_000, "Quote")!!
        val songs = marked.withBookmark(tune.ref, 30_000, "")!!.first
        val followed = songs.followLibrary(LibraryState.Ready(lib(cd1 - cd1[2] + disc(2))))
        assertEquals(listOf(mark), followed.bookmarksOf(cd1[2].path))
        assertEquals(emptyList<Bookmark>(), followed.bookmarksOf(tune.path))
    }

    @Test
    fun `MK5 a disc folder marked Not a book is filtered out, its entry inert and kept by a write, and a piece again once unmarked`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val marks = BookMarks(notFolders = setOf("Audiobooks/Lantern Road/CD2"))
        val library = lib(cd1 + cd2, marks)
        val book = library.only()
        assertEquals(cd1.map { it.path }, book.parts.map { it.path })
        val filtered = piece(cd2, at = cd2[2], ms = 60_000, played = 20)
        val state = BookState(mapOf(piece(cd1, finished = true, played = 10), filtered), marks)
        assertRead(state.read(library), BookPlace(), finished = true)
        val written = state.withSpeed(book, Speed(1.5f), 100, library)
        assertEquals(filtered.second, written.books[filtered.first])
        assertEquals(marks, written.marks)
        val unmarked = lib(cd1 + cd2)
        assertRead(state.read(unmarked), on(unmarked.only(), cd2[2], 60_000))
        assertRead(written.read(unmarked), on(unmarked.only(), cd2[2], 60_000))
    }

    @Test
    fun `MK6 a bookmark on a part renamed with the same id shows in the book's sheet on that file at its stored second`() {
        val cd1 = disc(1)
        val renamed = song("Audiobooks/Lantern Road/CD1/03 Harbour.mp3", album = "Lantern Road", track = 3, disc = 1, id = 1003, durationMs = 1_800_000)
        val songs = SongState().withBookmark(cd1[2].ref, 60_000, "Quote")!!.first
        val library = lib(cd1 - cd1[2] + renamed)
        val book = library.only()
        assertEquals(listOf(renamed.path to 60_000L), songs.marksOf(book.parts.first().path, book, library, BookState()).map { it.song.path to it.mark.positionMs })
        val group = bookmarkGroups(songs, library).single()
        assertEquals(cd1[2].path, group.key)
        assertEquals(renamed.path, group.song?.path)
    }

    @Test
    fun `MK6 a library read never moves a part's bookmark, the book's sheet shows it on the file M2 or M9 finds, and a song's moves as before`() {
        val cd1 = disc(1)
        val (songs, mark) = SongState().withBookmark(cd1[2].ref, 60_000, "Quote")!!
        fun sheet(state: SongState, book: Book) = state.marksOf(book.parts.first().path, book, null, BookState()).map { it.song.path to it.mark.positionMs }
        val renamed = song("Audiobooks/Lantern Road/CD1/03 Harbour.mp3", album = "Lantern Road", track = 3, disc = 1, id = 1003, durationMs = 1_800_000)
        val byM2 = lib(cd1 - cd1[2] + renamed)
        val afterM2 = songs.followLibrary(LibraryState.Ready(byM2))
        assertEquals(listOf(mark), afterM2.bookmarksOf(cd1[2].path))
        assertEquals(emptyList<Bookmark>(), afterM2.bookmarksOf(renamed.path))
        assertEquals(listOf(renamed.path to 60_000L), sheet(afterM2, byM2.only()))
        val moved = disc(1, book = "Lantern Road (2019)", album = "Lantern Road")
        val byM9 = lib(moved)
        val afterM9 = songs.followLibrary(LibraryState.Ready(byM9))
        assertEquals(listOf(mark), afterM9.bookmarksOf(cd1[2].path))
        assertEquals(emptyList<Bookmark>(), afterM9.bookmarksOf(moved[2].path))
        assertEquals(listOf(moved[2].path to 60_000L), sheet(afterM9, byM9.only()))
        val tune = song("Music/Harbour Glass/01 Paper Lantern.mp3", album = "Harbour Glass", id = 70, durationMs = 240_000)
        val retitled = song("Music/Harbour Glass/01 Paper Lanterns.mp3", album = "Harbour Glass", id = 70, durationMs = 240_000)
        val (tuned, tuneMark) = SongState().withBookmark(tune.ref, 30_000, "")!!
        val followed = tuned.followLibrary(LibraryState.Ready(lib(cd1 + retitled)))
        assertEquals(listOf(tuneMark), followed.bookmarksOf(retitled.path))
        assertEquals(emptyList<Bookmark>(), followed.bookmarksOf(tune.path))
        // M3: a new name in a new folder is not found, so the file is absent.
        val far = song("Audiobooks/Lantern Road/CD3/Gate.mp3", album = "Lantern Road", track = 3, disc = 3, id = 1003, durationMs = 1_800_000)
        val kept = songs.followLibrary(LibraryState.Ready(lib(cd1 - cd1[2] + disc(2) + far)))
        assertEquals(listOf(mark), kept.bookmarksOf(cd1[2].path))
        assertEquals(emptyList<Bookmark>(), kept.bookmarksOf(far.path))
    }

    @Test
    fun `MK7 Mark as book on one disc folder takes in its sibling discs and loose files of that album, and a write keeps the mark`() {
        val cd1 = kDisc(1)
        val cd2 = kDisc(2)
        val intro = song("Talks/Lantern Road/00 Intro.mp3", album = "Lantern Road", id = 900, durationMs = 1_800_000)
        val marks = BookMarks(folders = setOf("Talks/Lantern Road/CD1"))
        val library = lib(listOf(intro) + cd1 + cd2, marks)
        val book = library.only()
        assertEquals((listOf(intro) + cd1 + cd2).map { it.path }, book.parts.map { it.path })
        val state = BookState(mapOf(piece(cd1, finished = true, played = 10)), marks)
        assertRead(state.read(library), on(book, intro))
        assertEquals(marks, state.markFinished(book, 100, library).marks)
    }

    @Test
    fun `MK7 a finished marked disc reads unfinished at its unheard sibling's start`() {
        val cd1 = kDisc(1)
        val cd2 = kDisc(2)
        val library = lib(cd1 + cd2, BookMarks(folders = setOf("Talks/Lantern Road/CD1")))
        assertRead(state(piece(cd1, finished = true, played = 10)).read(library), on(library.only(), cd2[0]))
    }

    /** [files] with tracks 3 and on retagged [album]: a split, so the 4.6.0 entry of [files] is a piece of both books. */
    private fun wRetagged(files: List<Song>, album: String): List<Song> = files.map { if (it.track!! > 2) it.copy(album = album) else it }

    private fun Library.wTitled(title: String): Book = books.single { it.title == title }

    /** A flat folder book of 4 files, 30 minutes each. */
    private fun wOrchard(): List<Song> =
        (1..4).map { song("Audiobooks/Quiet Orchard/%02d.mp3".format(it), album = "Quiet Orchard", track = it, id = 5000L + it, durationMs = 1_800_000) }

    @Test
    fun `W1 a progress write folds both discs into one merged entry under the book's id, stamped with now`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val book = library.only()
        val written = state(piece(cd1, at = cd1[2], ms = 1_000, played = 10), piece(cd2, at = cd2[1], ms = 60_000, played = 20))
            .withPlace(book, on(book, cd2[1], 90_000), 100, library, PlaceWrite.HEARD)
        assertEquals(setOf(book.id), written.books.keys)
        val merged = written.books.getValue(book.id)
        assertEquals(100L, merged.writtenAt)
        assertEquals(100L, merged.lastPlayedAt)
        assertEquals(on(book, cd2[1], 90_000), merged.place)
        assertEquals(cd2[1].path, merged.partPath)
        assertEquals(book.title, merged.title)
        assertEquals(book.parts.map { it.path }, merged.parts)
        assertEquals(book.parts.map { it.ref.mediaStoreId }, merged.partIds)
        assertEquals(emptySet<String>(), merged.carried)
        assertFalse(merged.finished)
        val read = written.read(library)
        assertRead(read, on(book, cd2[1], 90_000), kind = PlaceKind.DIRECT)
        assertEquals(100L, read.playedAt)
    }

    @Test
    fun `W1 a speed change keeps the place piece's stored place and the book's played time`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val book = library.only()
        val written = state(piece(cd1, at = cd1[2], ms = 1_000, played = 10), piece(cd2, at = cd2[1], ms = 60_000, played = 20))
            .withSpeed(book, Speed(1.5f), 100, library)
        assertEquals(setOf(book.id), written.books.keys)
        val merged = written.books.getValue(book.id)
        assertEquals(100L, merged.writtenAt)
        assertEquals(20L, merged.lastPlayedAt)
        assertEquals(cd2[1].path, merged.partPath)
        assertEquals(60_000L, merged.place.positionMs)
        assertEquals(Speed(1.5f), merged.speed)
        val read = written.read(library)
        assertRead(read, on(book, cd2[1], 60_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `W1 a write keeps each absent path the merged entry stored, at its place in book order, marked carried`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val full = lib(cd1 + cd2)
        val first = state(piece(cd1, at = cd1[1], ms = 1_000, played = 10)).withPlace(full.only(), on(full.only(), cd1[1], 2_000), 100, full, PlaceWrite.HEARD)
        val partial = lib(cd1.take(3) + cd2)
        val book = partial.only()
        val written = first.withPlace(book, on(book, cd1[2], 3_000), 200, partial, PlaceWrite.HEARD)
        assertEquals(setOf(book.id), written.books.keys)
        val merged = written.books.getValue(book.id)
        assertEquals((cd1 + cd2).map { it.path }, merged.parts)
        assertEquals(setOf(cd1[3].path), merged.carried)
        assertEquals(cd1[2].path, merged.partPath)
        assertEquals(200L, merged.writtenAt)
        assertRead(written.read(partial), on(book, cd1[2], 3_000), kind = PlaceKind.DIRECT)
        assertRead(written.read(full), on(full.only(), cd1[2], 3_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `W1 a write removes the entries it lists wholly and a claimed duplicate, and keeps one with a file unlisted`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val gone = song("Audiobooks/Lantern Road/CD1/05.mp3", album = "Lantern Road", track = 5, disc = 1, id = 1005, durationMs = 1_800_000)
        val library = lib(cd1 + cd2.take(3))
        val book = library.only()
        val own = piece(cd1, at = cd1[1], ms = 1_000, played = 20)
        // Its CD1 paths are claimed by the entry played later and its own extra path is absent.
        val duplicate = piece(cd1 + gone, at = cd1[0], ms = 5_000, played = 10, id = oldFolderBookId(own.first)!!)
        val partly = piece(cd2, at = cd2[1], ms = 2_000, played = 5)
        val written = state(own, duplicate, partly).withPlace(book, on(book, cd1[1], 9_000), 100, library, PlaceWrite.HEARD)
        assertEquals(setOf(book.id, partly.first), written.books.keys)
        assertEquals(partly.second, written.books.getValue(partly.first))
        assertEquals(100L, written.books.getValue(book.id).writtenAt)
        assertRead(written.read(library), on(book, cd1[1], 9_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `W2 a write keeps an entry that is also another book's piece, and that book still reads it fully`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(wRetagged(cd1, "Lantern Road II") + cd2)
        val road = library.wTitled("Lantern Road")
        val sequel = library.wTitled("Lantern Road II")
        val shared = piece(cd1, at = cd1[3], ms = 700_000, played = 10)
        val written = state(shared).withPlace(road, on(road, cd2[0], 1_000), 100, library, PlaceWrite.HEARD)
        assertEquals(setOf(road.id, shared.first), written.books.keys)
        assertEquals(shared.second, written.books.getValue(shared.first))
        assertEquals(100L, written.books.getValue(road.id).writtenAt)
        assertRead(written.read(library, road), on(road, cd2[0], 1_000), kind = PlaceKind.DIRECT)
        val other = written.read(library, sequel)
        assertRead(other, on(sequel, cd1[3], 700_000), kind = PlaceKind.DIRECT)
        assertEquals(10L, other.playedAt)
    }

    @Test
    fun `W3 a write leaves the marks as they were`() {
        val cd1 = disc(1)
        val marks = BookMarks(folders = setOf("Audiobooks/Lantern Road"), notSongs = setOf(VOLUME + "Music/Quiet Harbour.mp3"))
        val library = lib(cd1, marks)
        val book = library.only()
        // Bookmarks are stored apart from BookState, so no write here can touch them.
        val written = state(piece(cd1, at = cd1[1], ms = 1_000, played = 10)).copy(marks = marks).withPlace(book, on(book, cd1[2], 2_000), 100, library, PlaceWrite.HEARD)
        assertEquals(marks, written.marks)
        assertRead(written.read(library), on(book, cd1[2], 2_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `W4 Mark finished on a book at a shown end writes it finished, and CD2's absent entry is kept and superseded`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1)
        val book = library.only()
        val cd2Entry = piece(cd2, at = cd2[1], ms = 900_000, played = 20)
        val before = state(piece(cd1, finished = true, played = 10), cd2Entry)
        assertRead(before.read(library), on(book, cd1[3], 1_800_000), kind = PlaceKind.END_SHOWN)
        val written = before.markFinished(book, 100, library)
        assertEquals(setOf(book.id, cd2Entry.first), written.books.keys)
        assertEquals(cd2Entry.second, written.books.getValue(cd2Entry.first))
        val merged = written.books.getValue(book.id)
        assertTrue(merged.finished)
        assertEquals(BookPlace(), merged.place)
        assertNull(merged.partPath)
        assertEquals(100L, merged.writtenAt)
        assertEquals(20L, merged.lastPlayedAt)
        assertRead(written.read(library), BookPlace(), finished = true)
        assertRead(written.read(lib(cd1 + cd2)), BookPlace(), finished = true)
    }

    @Test
    fun `W5 a speed change while the kept file is absent keeps the place on that file, read there again when it is back`() {
        val cd1 = disc(1)
        val away = lib(cd1 - cd1[1])
        val book = away.only()
        val cd1Entry = piece(cd1, at = cd1[1], ms = 600_000, played = 10)
        val before = state(cd1Entry)
        assertRead(before.read(away), on(book, cd1[2]), kind = PlaceKind.FALLBACK)
        val written = before.withSpeed(book, Speed(1.5f), 100, away)
        val merged = written.books.getValue(book.id)
        assertEquals(cd1[1].path, merged.partPath)
        assertEquals(600_000L, merged.place.positionMs)
        assertEquals(10L, merged.lastPlayedAt)
        assertEquals(100L, merged.writtenAt)
        assertEquals(cd1Entry.second, written.books.getValue(cd1Entry.first))
        assertRead(written.read(away), on(book, cd1[2]))
        val back = lib(cd1)
        val read = written.read(back)
        assertRead(read, on(back.only(), cd1[1], 600_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), read.speed)
    }

    @Test
    fun `W6 Play to the end on the retagged half writes that half's merged entry finished, and the other half keeps the old place`() {
        val cd1 = disc(1)
        val library = lib(wRetagged(cd1, "Lantern Road II"))
        val road = library.wTitled("Lantern Road")
        val sequel = library.wTitled("Lantern Road II")
        val old = piece(cd1, at = cd1[1], ms = 300_000, played = 10)
        val written = state(old).finished(sequel, 100, library)
        assertEquals(setOf(sequel.id, old.first), written.books.keys)
        assertEquals(old.second, written.books.getValue(old.first))
        val merged = written.books.getValue(sequel.id)
        assertTrue(merged.finished)
        assertEquals(100L, merged.writtenAt)
        assertEquals(100L, merged.lastPlayedAt)
        assertEquals(sequel.parts.map { it.path }, merged.parts)
        assertRead(written.read(library, sequel), BookPlace(), finished = true)
        val other = written.read(library, road)
        assertRead(other, on(road, cd1[1], 300_000), kind = PlaceKind.DIRECT)
        assertEquals(10L, other.playedAt)
    }

    @Test
    fun `W7 a write to the half keeping the album first copies the old entry under the other half's id`() {
        val files = wOrchard()
        val library = lib(wRetagged(files, "Quiet Orchard II"))
        val orchard = library.wTitled("Quiet Orchard")
        val sequel = library.wTitled("Quiet Orchard II")
        val old = piece(files, at = files[3], ms = 500_000, played = 10)
        assertEquals(orchard.id, old.first)
        val written = state(old).withPlace(orchard, on(orchard, files[1], 1_000), 100, library, PlaceWrite.HEARD)
        assertEquals(setOf(orchard.id, sequel.id), written.books.keys)
        val copy = written.books.getValue(sequel.id)
        assertNull(copy.writtenAt)
        assertEquals(old.second, copy.copy(id = old.first))
        val merged = written.books.getValue(orchard.id)
        assertEquals(100L, merged.writtenAt)
        assertEquals(files[1].path, merged.partPath)
        assertRead(written.read(library, orchard), on(orchard, files[1], 1_000), kind = PlaceKind.DIRECT)
        val other = written.read(library, sequel)
        assertRead(other, on(sequel, files[3], 500_000), kind = PlaceKind.DIRECT)
        assertEquals(10L, other.playedAt)
    }

    @Test
    fun `W7 the copy under the other half's id takes that id out of the supersedes set`() {
        val files = wOrchard()
        val library = lib(wRetagged(files, "Quiet Orchard II"))
        val orchard = library.wTitled("Quiet Orchard")
        val sequel = library.wTitled("Quiet Orchard II")
        val old = piece(files, at = files[3], ms = 500_000, played = 10, writtenAt = 10).let { (id, entry) -> id to entry.copy(supersedes = setOf(sequel.id)) }
        val written = state(old).withPlace(orchard, on(orchard, files[1], 1_000), 100, library, PlaceWrite.HEARD)
        assertTrue(sequel.id in written.books)
        assertFalse(sequel.id in written.books.getValue(orchard.id).supersedes)
        assertRead(written.read(library, sequel), on(sequel, files[3], 500_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `W7 no copy is made when the other half already has its own merged entry`() {
        val files = wOrchard()
        val library = lib(wRetagged(files, "Quiet Orchard II"))
        val orchard = library.wTitled("Quiet Orchard")
        val sequel = library.wTitled("Quiet Orchard II")
        val own = sequel.id to BookEntry(
            sequel.id, sequel.title, "Kit Calloway", sequel.parts.map { it.path }, on(sequel, files[3], 800_000), files[3].path,
            lastPlayedAt = 50, writtenAt = 50,
        )
        val written = state(piece(files, at = files[3], ms = 500_000, played = 10), own).withPlace(orchard, on(orchard, files[1], 1_000), 100, library, PlaceWrite.HEARD)
        assertEquals(setOf(orchard.id, sequel.id), written.books.keys)
        assertEquals(own.second, written.books.getValue(sequel.id))
        assertRead(written.read(library, sequel), on(sequel, files[3], 800_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `W8 Mark finished on a book at its end with CD3 deleted writes it finished and keeps CD3's entry`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val cd3 = disc(3)
        val library = lib(cd1 + cd2)
        val book = library.only()
        val cd3Entry = piece(cd3, at = cd3[2], ms = 400_000, played = 30)
        val before = state(piece(cd1, finished = true, played = 10), piece(cd2, finished = true, played = 20), cd3Entry)
        assertRead(before.read(library), on(book, cd2[3], 1_800_000), kind = PlaceKind.END_SHOWN)
        val written = before.markFinished(book, 100, library)
        assertEquals(setOf(book.id, cd3Entry.first), written.books.keys)
        assertEquals(cd3Entry.second, written.books.getValue(cd3Entry.first))
        val merged = written.books.getValue(book.id)
        assertTrue(merged.finished)
        assertNull(merged.partPath)
        assertEquals(100L, merged.writtenAt)
        assertEquals(30L, merged.lastPlayedAt)
        assertEquals(setOf(cd3Entry.first), merged.supersedes)
        assertRead(written.read(library), BookPlace(), finished = true)
        assertRead(written.read(lib(cd1 + cd2 + cd3)), BookPlace(), finished = true)
    }

    @Test
    fun `W9 CD2 finished and moved out, a write, then back with new ids, stays covered and the place never lands on it`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val away = lib(cd1)
        val book = away.only()
        val cd2Entry = piece(cd2, finished = true, played = 10)
        val written = state(piece(cd1, at = cd1[1], ms = 1_000, played = 20), cd2Entry).withPlace(book, on(book, cd1[2], 5_000), 100, away, PlaceWrite.HEARD)
        assertEquals(setOf(book.id, cd2Entry.first), written.books.keys)
        assertEquals(cd2Entry.second, written.books.getValue(cd2Entry.first))
        val returned = cd2.map { it.copy(ref = SongRef(it.path, it.ref.mediaStoreId!! + 100)) }
        val back = lib(cd1 + returned)
        assertRead(written.read(back), on(back.only(), cd1[2], 5_000), kind = PlaceKind.DIRECT)
        // CD1 tracks 3 and 4 deleted: CD2 is covered, so rule B ends on CD1's last file left.
        val cut = lib(cd1.take(2) + returned)
        assertRead(written.read(cut), on(cut.only(), cd1[1], 1_800_000), kind = PlaceKind.END_SHOWN)
    }

    @Test
    fun `W10 a CD1 progress write while CD2 is away, then CD2 back, reads the merged place and never falls back onto CD2's heard tracks`() {
        val cd1 = disc(1, tracks = 10)
        val cd2 = disc(2, tracks = 6)
        val away = lib(cd1)
        val book = away.only()
        val cd2Entry = piece(cd2, at = cd2[3], ms = 700_000, played = 20)
        val written = state(piece(cd1, at = cd1[7], ms = 1_000, played = 10), cd2Entry).withPlace(book, on(book, cd1[8], 2_000), 100, away, PlaceWrite.HEARD)
        assertEquals(setOf(book.id, cd2Entry.first), written.books.keys)
        assertEquals(cd2Entry.second, written.books.getValue(cd2Entry.first))
        assertEquals(setOf(cd2Entry.first), written.books.getValue(book.id).supersedes)
        val back = lib(cd1 + cd2)
        val read = written.read(back)
        assertRead(read, on(back.only(), cd1[8], 2_000), kind = PlaceKind.DIRECT)
        assertEquals(100L, read.playedAt)
        val cut = lib(cd1.take(8) + cd2)
        assertRead(written.read(cut), on(cut.only(), cd2[3], 700_000), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `W11 Mark finished and Play to the end on the retagged half both read Finished, with the played time each act leaves`() {
        val cd1 = disc(1)
        val library = lib(wRetagged(cd1, "Lantern Road II"))
        val road = library.wTitled("Lantern Road")
        val sequel = library.wTitled("Lantern Road II")
        val old = piece(cd1, at = cd1[1], ms = 300_000, played = 10)
        val marked = state(old).markFinished(sequel, 100, library)
        val played = state(old).finished(sequel, 100, library)
        for ((written, playedAt) in listOf(marked to 10L, played to 100L)) {
            assertEquals(setOf(sequel.id, old.first), written.books.keys)
            val merged = written.books.getValue(sequel.id)
            assertEquals(100L, merged.writtenAt)
            assertEquals(playedAt, merged.lastPlayedAt)
            val read = written.read(library, sequel)
            assertRead(read, BookPlace(), finished = true)
            assertEquals(playedAt, read.playedAt)
            assertRead(written.read(library, road), on(road, cd1[1], 300_000), kind = PlaceKind.DIRECT)
        }
    }

    @Test
    fun `W11 Mark finished at the old entry's own played time still sorts first and reads Finished`() {
        val cd1 = disc(1)
        val library = lib(wRetagged(cd1, "Lantern Road II"))
        val sequel = library.wTitled("Lantern Road II")
        val old = piece(cd1, at = cd1[1], ms = 300_000, played = 10)
        val written = state(old).markFinished(sequel, 10, library)
        assertEquals(setOf(sequel.id, old.first), written.books.keys)
        // R11: written after the book's latest time, one past the old entry's played time.
        assertEquals(11L, written.books.getValue(sequel.id).writtenAt)
        val read = written.read(library, sequel)
        assertRead(read, BookPlace(), finished = true)
        assertEquals(10L, read.playedAt)
    }

    @Test
    fun `W12 Mark finished while CD2 is away, then CD2 back at its paths, reads Finished and keeps CD2's entry`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val away = lib(cd1)
        val cd2Entry = piece(cd2, at = cd2[3], ms = 200_000, played = 20)
        val written = state(piece(cd1, finished = true, played = 10), cd2Entry).markFinished(away.only(), 100, away)
        assertEquals(setOf(away.only().id, cd2Entry.first), written.books.keys)
        assertEquals(cd2Entry.second, written.books.getValue(cd2Entry.first))
        assertTrue(written.books.getValue(away.only().id).finished)
        val read = written.read(lib(cd1 + cd2))
        assertRead(read, BookPlace(), finished = true)
        assertNull(read.partPath)
    }

    @Test
    fun `W12 a write past 200 books never evicts an entry the merged one supersedes or a Mark finished one, but the one active longest ago`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val away = lib(cd1)
        val cd2Entry = piece(cd2, at = cd2[3], ms = 200_000, played = 20)
        val quiet = lib(listOf(song("Audiobooks/Quiet Harbour.m4b", id = 70)))
        val fillers = (0 until 199).associate { i -> "${VOLUME}Audiobooks/Filler $i.m4b".let { path -> path to BookEntry(path, "Filler $i", parts = listOf(path), lastPlayedAt = 100L + i) } }
        val before = state(piece(cd1, finished = true, played = 10), cd2Entry).markFinished(away.only(), 5_000, away)
            .markFinished(quiet.only(), 5_001, quiet)
            .let { it.copy(books = it.books + fillers) }
        // 200 that count, beside CD2's and Quiet Harbour's, which do not (W16).
        assertEquals(202, before.books.size)
        val tide = lib(listOf(song("Audiobooks/New Tide.m4b", id = 71)))
        val after = before.withPlace(tide.only(), BookPlace(0, 60_000), 6_000, tide, PlaceWrite.HEARD)
        // Spec (b): an absent entry is never deleted (CD2's, superseded, holds W12's Finished); then by latest activity.
        assertEquals(setOf("${VOLUME}Audiobooks/Filler 0.m4b"), before.books.keys + tide.only().id - after.books.keys)
    }

    @Test
    fun `W16 two books played in turn beside 220 only marked finished each keep their place`() {
        val library = lib((1..222).map { song("Audiobooks/Harbour $it.m4b", id = 1_000L + it) })
        val (a, b) = library.books.takeLast(2)
        val after = library.books.dropLast(2).fold(BookState()) { state, book -> state.markFinished(book, 5_000, library) }
            .withPlace(a, BookPlace(0, 60_000), 6_000, library, PlaceWrite.HEARD).withPlace(b, BookPlace(0, 120_000), 6_001, library, PlaceWrite.HEARD)
        assertEquals(listOf(BookPlace(0, 60_000), BookPlace(0, 120_000)), listOf(a, b).map { after.placeOf(it, library) })
        assertEquals(222, after.books.size)
    }

    @Test
    fun `W13 played to the end of CD1 while CD2 is away, then CD2 back, reads Finished`() {
        val cd1 = disc(1, tracks = 10)
        val cd2 = disc(2)
        val away = lib(cd1)
        val book = away.only()
        val cd2Entry = piece(cd2, at = cd2[3], ms = 200_000, played = 20)
        val before = state(piece(cd1, at = cd1[7], ms = 1_000, played = 10), cd2Entry)
        assertRead(before.read(away), on(book, cd1[7], 1_000))
        val written = before.finished(book, 100, away)
        assertEquals(setOf(book.id, cd2Entry.first), written.books.keys)
        assertEquals(cd2Entry.second, written.books.getValue(cd2Entry.first))
        val merged = written.books.getValue(book.id)
        assertTrue(merged.finished)
        assertEquals(BookPlace(), merged.place)
        assertNull(merged.partPath)
        assertEquals(100L, merged.writtenAt)
        assertEquals(100L, merged.lastPlayedAt)
        val read = written.read(lib(cd1 + cd2))
        assertRead(read, BookPlace(), finished = true)
        assertEquals(100L, read.playedAt)
    }

    @Test
    fun `W15 a write to a rejoined set takes its id out of a split part's supersedes, so the part reads the set's newer place`() {
        val parts = (1..3).map { song("Audiobooks/Paper Moon/Paper Moon Part $it.m4b", album = "Paper Moon", durationMs = 3_600_000, id = 4L + it) }
        val full = lib(parts)
        val split = lib(listOf(parts[2]))
        val rejoined = lib(parts.drop(1))
        val state = BookState().withPlace(full.only(), on(full.only(), parts[0], 192_000), 10, full, PlaceWrite.HEARD).settled(split)
            .withChapters(split.only(), chaptersStamp(parts[2]), listOf(Chapter(0, 3_600_000, "One")), split, 1).markFinished(split.only(), 20, split)
            .settled(rejoined).withPlace(rejoined.only(), on(rejoined.only(), parts[2], 1_041_000), 30, rejoined, PlaceWrite.HEARD).settled(split)
        assertTrue(state.books.values.none { a -> state.books.values.any { b -> a.id in b.supersedes && b.id in a.supersedes } })
        assertRead(state.read(split), on(split.only(), parts[2], 1_041_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `W14 a speed change or a CD1 progress write while CD2 is away carries CD2's paths, and CD2 back reads as before`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val full = lib(cd1 + cd2)
        val whole = full.only()
        val folded = state(piece(cd1, at = cd1[1], ms = 1_000, played = 10), piece(cd2, at = cd2[2], ms = 50_000, played = 20))
            .withPlace(whole, on(whole, cd2[2], 900_000), 100, full, PlaceWrite.HEARD)
        assertEquals(setOf(whole.id), folded.books.keys)
        val away = lib(cd1)
        val book = away.only()
        val sped = folded.withSpeed(book, Speed(1.5f), 200, away)
        val moved = folded.withPlace(book, on(book, cd1[3], 5_000), 200, away, PlaceWrite.HEARD)
        for (written in listOf(sped, moved)) {
            assertEquals(setOf(book.id), written.books.keys)
            val merged = written.books.getValue(book.id)
            assertEquals((cd1 + cd2).map { it.path }, merged.parts)
            assertEquals(cd2.map { it.path }.toSet(), merged.carried)
            assertEquals(200L, merged.writtenAt)
        }
        val spedRead = sped.read(full)
        assertRead(spedRead, on(whole, cd2[2], 900_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), spedRead.speed)
        assertEquals(100L, spedRead.playedAt)
        assertRead(moved.read(full), on(whole, cd1[3], 5_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `W14 a finished book stays Finished when its carried disc returns`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val full = lib(cd1 + cd2)
        val done = state(piece(cd1, finished = true, played = 10), piece(cd2, finished = true, played = 20)).withSpeed(full.only(), Speed(1.25f), 100, full)
        assertEquals(setOf(full.only().id), done.books.keys)
        val away = lib(cd1)
        val written = done.withSpeed(away.only(), Speed(1.5f), 200, away)
        val merged = written.books.getValue(away.only().id)
        assertTrue(merged.finished)
        assertEquals((cd1 + cd2).map { it.path }, merged.parts)
        assertEquals(cd2.map { it.path }.toSet(), merged.carried)
        val read = written.read(full)
        assertRead(read, BookPlace(), finished = true)
        assertEquals(Speed(1.5f), read.speed)
    }

    /** CD1 played to its end while CD2 is filtered out of [filtered] ([marks] stored too), then [back] with CD2 in the book again. */
    private fun xFinishedWhileCd2Filtered(filtered: Library, back: Library, marks: BookMarks = BookMarks()) {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val cd2Entry = piece(cd2, at = cd2[2], ms = 500_000, played = 20, speed = 1.5f)
        val before = state(piece(cd1, at = cd1[3], ms = 1_700_000, played = 10), cd2Entry).copy(marks = marks)
        val book = filtered.only()
        assertEquals(cd1.map { it.path }, book.parts.map { it.path })
        val read = before.read(filtered)
        assertRead(read, on(book, cd1[3], 1_700_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(), read.speed)
        assertEquals(10L, read.playedAt)
        val written = before.finished(book, 100, filtered)
        assertEquals(setOf(book.id, cd2Entry.first), written.books.keys)
        assertEquals(cd2Entry.second, written.books.getValue(cd2Entry.first))
        assertEquals(marks, written.marks)
        assertRead(written.read(filtered), BookPlace(), finished = true)
        // A filtered entry is never superseded: lifted, it keeps the book unfinished and gives the place.
        assertRead(written.read(back), on(back.only(), cd2[2], 500_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `X1 CD2 in Folders to skip is no piece, a write keeps its entry, and lifted it is a piece again`() {
        val songs = disc(1) + disc(2)
        xFinishedWhileCd2Filtered(lib(songs, settings = Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Lantern Road/CD2")))), lib(songs))
    }

    @Test
    fun `X2 CD2 marked Not a book is no piece, a write keeps its entry and the mark, and lifted it is a piece again`() {
        val songs = disc(1) + disc(2)
        val marks = BookMarks(notFolders = setOf("Audiobooks/Lantern Road/CD2"))
        xFinishedWhileCd2Filtered(lib(songs, marks), lib(songs), marks)
    }

    @Test
    fun `X3 a speed change while the kept song is hidden keeps the place on it, read there again once unhidden`() {
        val cd1 = disc(1)
        val hidden = lib(cd1, settings = Settings(library = LibrarySettings(hiddenSongs = listOf(cd1[1].ref))))
        val book = hidden.only()
        val cd1Entry = piece(cd1, at = cd1[1], ms = 600_000, played = 10)
        val before = state(cd1Entry)
        assertRead(before.read(hidden), on(book, cd1[2]), kind = PlaceKind.FALLBACK)
        val written = before.withSpeed(book, Speed(1.5f), 100, hidden)
        val merged = written.books.getValue(book.id)
        assertEquals(cd1[1].path, merged.partPath)
        assertEquals(600_000L, merged.place.positionMs)
        assertEquals(100L, merged.writtenAt)
        assertEquals(setOf(cd1[1].path), merged.carried)
        assertEquals(cd1Entry.second, written.books.getValue(cd1Entry.first))
        val shown = lib(cd1)
        val read = written.read(shown)
        assertRead(read, on(shown.only(), cd1[1], 600_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), read.speed)
    }

    @Test
    fun `X3 a hidden song that is not the kept file is covered again once unhidden, after a write too`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val hidden = lib(cd1 + cd2, settings = Settings(library = LibrarySettings(hiddenSongs = listOf(cd2[1].ref))))
        val shown = lib(cd1 + cd2)
        val book = hidden.only()
        val cd2Entry = piece(cd2, finished = true, played = 20)
        val before = state(piece(cd1, finished = true, played = 10), cd2Entry)
        assertRead(before.read(hidden), BookPlace(), finished = true)
        assertRead(before.read(shown), BookPlace(), finished = true)
        val written = before.withSpeed(book, Speed(1.5f), 100, hidden)
        assertEquals(setOf(book.id, cd2Entry.first), written.books.keys)
        assertEquals(cd2Entry.second, written.books.getValue(cd2Entry.first))
        assertTrue(written.books.getValue(book.id).finished)
        assertRead(written.read(shown), BookPlace(), finished = true)
    }

    @Test
    fun `X4 a disc on a removed card is set aside, a write keeps its entry, and the disc back reads directly`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val away = lib(cd1)
        val back = lib(cd1 + cd2)
        val book = away.only()
        val cd2Entry = piece(cd2, at = cd2[1], ms = 900_000, played = 20)
        val before = state(piece(cd1, finished = true, played = 10), cd2Entry)
        assertRead(before.read(away), on(book, cd1[3], 1_800_000), kind = PlaceKind.END_SHOWN)
        assertRead(before.read(back), on(back.only(), cd2[1], 900_000), kind = PlaceKind.DIRECT)
        val written = before.withSpeed(book, Speed(1.5f), 100, away)
        assertEquals(setOf(book.id, cd2Entry.first), written.books.keys)
        assertEquals(cd2Entry.second, written.books.getValue(cd2Entry.first))
        val merged = written.books.getValue(book.id)
        assertFalse(merged.finished)
        assertEquals(cd2[1].path, merged.partPath)
        assertEquals(900_000L, merged.place.positionMs)
        val read = written.read(back)
        assertRead(read, on(back.only(), cd2[1], 900_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `X4 S2 a write for a book the library holds none of the files of changes nothing`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val book = lib(cd1 + cd2).only()
        val gone = lib(emptyList())
        val before = state(piece(cd1, finished = true, played = 10), piece(cd2, at = cd2[1], ms = 900_000, played = 20))
        assertEquals(before, before.withPlace(book, BookPlace(1, 5_000), 100, gone, PlaceWrite.HEARD))
        assertEquals(before, before.finished(book, 100, gone))
        assertEquals(before, before.startOver(book, 100, gone))
        assertEquals(before, before.markFinished(book, 100, gone))
        assertEquals(before, before.withSpeed(book, Speed(1.5f), 100, gone))
        assertEquals(before, before.withChapters(book, "stamp", emptyList(), gone))
    }

    @Test
    fun `X5 a write during a partial scan carries the unlisted paths, and a finished book stays Finished when they are listed again`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val full = lib(cd1 + cd2)
        val done = state(piece(cd1, finished = true, played = 10), piece(cd2, finished = true, played = 20)).markFinished(full.only(), 100, full)
        val partial = lib(cd1.take(2))
        val book = partial.only()
        assertRead(done.read(partial), BookPlace(), finished = true)
        val written = done.withSpeed(book, Speed(1.5f), 200, partial)
        val merged = written.books.getValue(book.id)
        assertEquals((cd1 + cd2).map { it.path }, merged.parts)
        assertEquals((cd1.drop(2) + cd2).map { it.path }.toSet(), merged.carried)
        assertTrue(merged.finished)
        assertEquals(200L, merged.writtenAt)
        val read = written.read(full)
        assertRead(read, BookPlace(), finished = true)
        assertEquals(Speed(1.5f), read.speed)
    }

    @Test
    fun `X5 an entry with no file listed by a partial scan is never deleted by a write, and its disc reads directly again`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val partial = lib(cd1)
        val full = lib(cd1 + cd2)
        val book = partial.only()
        val cd2Entry = piece(cd2, at = cd2[2], ms = 300_000, played = 20)
        val before = state(piece(cd1, at = cd1[1], ms = 1_000, played = 10), cd2Entry)
        assertRead(before.read(partial), on(book, cd1[1], 1_000))
        assertRead(before.read(full), on(full.only(), cd2[2], 300_000), kind = PlaceKind.DIRECT)
        val written = before.withPlace(book, on(book, cd1[1], 5_000), 100, partial, PlaceWrite.HEARD)
        assertEquals(setOf(book.id, cd2Entry.first), written.books.keys)
        assertEquals(cd2Entry.second, written.books.getValue(cd2Entry.first))
        assertRead(written.read(full), on(full.only(), cd1[1], 5_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `X5 a scan listing a later file but not the kept one reads that later file's start, the known limit`() {
        val cd1 = disc(1)
        val partial = lib(cd1.drop(2))
        assertRead(state(piece(cd1, at = cd1[1], ms = 600_000, played = 10)).read(partial), on(partial.only(), cd1[2]), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `X6 with permission partly missing the book reads a rule-B place, and with permission back its files read directly`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val partial = lib(cd2)
        val full = lib(cd1 + cd2)
        val before = state(piece(cd1, at = cd1[2], ms = 400_000, played = 20), piece(cd2, at = cd2[1], ms = 100_000, played = 10))
        val read = before.read(partial)
        assertRead(read, on(partial.only(), cd2[1], 100_000))
        assertEquals(20L, read.playedAt)
        assertRead(before.read(full), on(full.only(), cd1[2], 400_000), kind = PlaceKind.DIRECT)
        // An unreadable library has no book to read or write, so the entries stay as stored.
        assertTrue(lib(emptyList()).books.isEmpty())
    }

    @Test
    fun `X7 a partial scan of one disc shows the end of its last listed track, and the full scan reads track 7 again`() {
        val cd1 = disc(1, tracks = 10)
        val before = state(piece(cd1, at = cd1[6], ms = 600_000, played = 10))
        val partial = lib(cd1.take(4))
        val read = before.read(partial)
        assertRead(read, on(partial.only(), cd1[3], 1_800_000), kind = PlaceKind.END_SHOWN)
        assertEquals(10L, read.playedAt)
        val full = lib(cd1)
        assertRead(before.read(full), on(full.only(), cd1[6], 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `X8 Play on a shown end changes no data, the read is END_SHOWN and the state stays as stored`() {
        // The missing-part notice (Mark finished, Start over) is tested at the UI step.
        val cd1 = disc(1)
        val cd2 = disc(2)
        val cd3 = disc(3)
        val library = lib(cd1 + cd2)
        val pieces = arrayOf(piece(cd1, finished = true, played = 10), piece(cd2, finished = true, played = 20), piece(cd3, at = cd3[2], ms = 400_000, played = 30))
        val before = state(*pieces)
        val read = before.read(library)
        assertEquals(PlaceKind.END_SHOWN, read.kind)
        assertRead(read, on(library.only(), cd2[3], 1_800_000), kind = PlaceKind.END_SHOWN)
        assertEquals(state(*pieces), before)
    }

    @Test
    fun `X9 a write while CD2 is in Folders to skip never supersedes it, so lifted CD2 is a readable piece again`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val skipped = lib(cd1 + cd2, settings = Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Lantern Road/CD2"))))
        val book = skipped.only()
        val cd2Entry = piece(cd2, at = cd2[2], ms = 500_000, played = 20)
        val written = state(piece(cd1, at = cd1[1], ms = 1_000, played = 10), cd2Entry).withPlace(book, on(book, cd1[1], 90_000), 100, skipped, PlaceWrite.HEARD)
        assertEquals(setOf(book.id, cd2Entry.first), written.books.keys)
        assertEquals(cd2Entry.second, written.books.getValue(cd2Entry.first))
        assertFalse(cd2Entry.first in written.books.getValue(book.id).supersedes)
        val lifted = lib(cd1 + cd2)
        val read = written.read(lifted)
        assertRead(read, on(lifted.only(), cd1[1], 90_000), kind = PlaceKind.DIRECT)
        assertEquals(100L, read.playedAt)
    }

    @Test
    fun `X10 a finish keeps CD2 superseded through a filter, so after a speed write and the skip lifted the book stays Finished`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val away = lib(cd1)
        val cd2Entry = piece(cd2, at = cd2[3], ms = 200_000, played = 20)
        val finished = state(piece(cd1, finished = true, played = 10), cd2Entry).markFinished(away.only(), 100, away)
        assertTrue(cd2Entry.first in finished.books.getValue(away.only().id).supersedes)
        val skipped = lib(cd1 + cd2, settings = Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Lantern Road/CD2"))))
        val sped = finished.withSpeed(skipped.only(), Speed(1.5f), 200, skipped)
        assertTrue(cd2Entry.first in sped.books.getValue(skipped.only().id).supersedes)
        assertRead(sped.read(lib(cd1 + cd2)), BookPlace(), finished = true)
    }

    @Test
    fun `X11 a folded finished book with CD2 skipped stays Finished after a speed write and the skip lifted, CD2's paths carried`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val full = lib(cd1 + cd2)
        val done = state(piece(cd1, at = cd1[2], ms = 600_000, played = 10), piece(cd2, at = cd2[1], ms = 300_000, played = 20)).finished(full.only(), 100, full)
        assertEquals(setOf(full.only().id), done.books.keys)
        val skipped = lib(cd1 + cd2, settings = Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Lantern Road/CD2"))))
        assertRead(done.read(skipped), BookPlace(), finished = true)
        val sped = done.withSpeed(skipped.only(), Speed(1.5f), 200, skipped)
        val merged = sped.books.getValue(full.only().id)
        assertTrue(merged.finished)
        assertEquals((cd1 + cd2).map { it.path }, merged.parts)
        assertEquals(cd2.map { it.path }.toSet(), merged.carried)
        val read = sped.read(full)
        assertRead(read, BookPlace(), finished = true)
        assertEquals(Speed(1.5f), read.speed)
    }

    @Test
    fun `the merged entry under the book's id is never a filtered entry, so with its disc skipped its finish and supersedes set still hold`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val away = lib(cd2)
        val cd1Entry = piece(cd1, at = cd1[2], ms = 200_000, played = 10)
        val finished = state(cd1Entry, piece(cd2, at = cd2[1], ms = 300_000, played = 20)).markFinished(away.only(), 100, away)
        val merged = finished.books.getValue(away.only().id)
        assertEquals(cd2.map { it.path }, merged.parts)
        assertTrue(cd1Entry.first in merged.supersedes)
        val skipped = lib(cd1 + cd2, settings = Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Lantern Road/CD2"))))
        assertEquals(away.only().id, skipped.only().id)
        assertEquals(cd1.map { it.path }, skipped.only().parts.map { it.path })
        assertRead(finished.read(skipped), BookPlace(), finished = true)
    }

    private val uT = 1_800_000_000_000L

    /** Books460's phone as 4.6.0 kept it, written by 4.6.0's own encoder: per disc, per m4b part, a folder book, a single m4b. */
    private fun uBytes460(): String = with(Books460) {
        fun entry(id: String, title: String, files: List<Song>, played: Long, finished: Boolean = false, at: Song? = null, ms: Long = 0, speed: Float? = null, author: String = "Kit Calloway") =
            id to V460Entry(id, title, author, files.map { it.path }, V460Place(at?.let(files::indexOf) ?: 0, ms), at?.path, speed?.let(::Speed), played, finished)
        fun idOf(files: List<Song>) = folderBookId(files[0].path.substringBeforeLast('/'), files[0].album)
        V460Json.encode(
            V460State(
                mapOf(
                    entry(idOf(road.take(2)), "Lantern Road", road.take(2), uT + 10, finished = true, speed = 1.25f),
                    entry(idOf(road.drop(2)), "Lantern Road", road.drop(2), uT + 20, at = road[3], ms = 420_000, speed = 1.5f),
                    entry(idOf(steps.take(1)), "Harbour Steps", steps.take(1), uT + 11, finished = true),
                    entry(idOf(steps.drop(1)), "Harbour Steps", steps.drop(1), uT + 12, finished = true),
                    entry(archive[0].path, "Part 1", archive.take(1), uT + 30, finished = true),
                    entry(archive[1].path, "Part 2", archive.drop(1), uT + 31, at = archive[1], ms = 3_600_000, speed = 1.75f),
                    entry(idOf(night), "Night Shelf", night, uT + 41, finished = true, speed = 2f),
                    entry(keeper.path, "Lantern Keeper", listOf(keeper), uT + 60, at = keeper, ms = 7_800_000, speed = 1.5f, author = "Ada Quill"),
                ),
                V460Marks(songs = setOf("${VOLUME}Music/Talks/Harbour Talk.mp3"), notFolders = setOf("Audiobooks/Scratch")),
            ),
        )
    }

    /** What 4.6.0 showed for each book of [uBytes460], read from [state] in Books460's library under today's grouping. */
    private fun uAssert460(state: BookState) {
        val library = Library.of(Books460.library, Settings(), state.marks)
        fun shows(song: Song, at: Song?, ms: Long, finished: Boolean, speed: Float, played: Long) {
            val book = library.books.single { song in it.parts }
            val read = state.readOf(book, library)
            assertEquals(
                song.path,
                listOf(at?.let { on(book, it, ms) } ?: BookPlace(), at?.path, finished, speed, played),
                listOf(read.place, read.partPath, read.finished, read.speed.speed, read.playedAt),
            )
        }
        with(Books460) {
            shows(road[0], at = road[3], ms = 420_000, finished = false, speed = 1.5f, played = uT + 20)
            shows(steps[0], at = null, ms = 0, finished = true, speed = 1f, played = uT + 12)
            shows(archive[0], at = archive[1], ms = 3_600_000, finished = false, speed = 1.75f, played = uT + 31)
            shows(night[0], at = null, ms = 0, finished = true, speed = 2f, played = uT + 41)
            shows(keeper, at = keeper, ms = 7_800_000, finished = false, speed = 1.5f, played = uT + 60)
        }
    }

    /**
     * A store over [loaded]: the first launch settle keeps every entry's state, writing only mark notes, M7's ids and
     * sizes notes and M9 moves; a second launch over what it saved and reads write nothing; the first user act writes once.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun uWritesOnlyOnAct(loaded: BookState) = runTest {
        var saved = loaded
        var saves = 0
        val storage = object : BookStorage {
            override suspend fun load(): BookState = saved

            override suspend fun save(state: BookState): Boolean = true.also { saved = state; saves++ }
        }
        val library = Library.of(Books460.library, Settings(), loaded.marks)
        fun started(): BookStore = BookStore(storage, TestScope(StandardTestDispatcher(testScheduler))).also { store ->
            runCurrent()
            store.settle(flowOf(LibraryState.Ready(library)), StandardTestDispatcher(testScheduler))
            runCurrent()
        }
        fun kept(entry: BookEntry) = entry.copy(parts = emptyList(), partIds = emptyList(), partSizes = emptyList())
        val here = library.all.mapTo(HashSet()) { it.path }
        started()
        assertEquals("marks after the first launch", loaded.marks.copy(files = emptyMap()), saved.marks.copy(files = emptyMap()))
        assertEquals("entries after the first launch", loaded.books.keys, saved.books.keys)
        loaded.books.forEach { (id, before) ->
            val after = saved.books.getValue(id)
            assertEquals(id, kept(before), kept(after))
            if (after.parts != before.parts) assertTrue("$id moved by M9", after.parts.size == before.parts.size && after.parts.all { it in here || it in after.carried })
        }
        saves = 0
        val store = started()
        assertEquals("writes at the second launch", 0, saves)
        repeat(3) { library.books.forEach { store.state.value.readOf(it, library) } }
        runCurrent()
        assertEquals("writes after reads", 0, saves)
        val steps = library.books.single { Books460.steps[0] in it.parts }
        store.change { it.withSpeed(steps, Speed(1.5f), now = 100, library = library) }
        runCurrent()
        assertEquals("writes after one user act", 1, saves)
    }

    @Test
    fun `books json written by v460 reads each book's place, speed, played time and finished as v460 showed, under today's grouping`() {
        val state = BooksJson.decode(uBytes460())!!

        assertEquals(8, state.books.size)
        state.books.values.forEach { assertEquals(it.id, null to emptySet<String>(), it.writtenAt to it.carried) }
        uAssert460(state)
    }

    @Test
    fun `upgrading from v460 keeps every entry's state at the first launch, noting only marks, ids and sizes and M9 moves, writes nothing at the second or on reads, and once at the first user act`() =
        uWritesOnlyOnAct(BooksJson.decode(uBytes460())!!)

    @Test
    fun `an old record with no writtenAt never beats the merged entry a write makes, even at the same time`() {
        // Latest activity = max(lastPlayedAt, writtenAt), null ignored; a merged entry wins a tie against what it supersedes.
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1)
        val book = library.only()
        val old = piece(cd2, at = cd2[2], ms = 60_000, played = 50)
        val before = state(piece(cd1, at = cd1[1], ms = 30_000, played = 40), old)

        for (now in listOf(50L, 100L)) {
            val written = before.markFinished(book, now = now, library = library)
            assertEquals("writtenAt, now $now (R11: after the old record's 50)", maxOf(now, 51L), written.books.getValue(book.id).writtenAt)
            assertTrue("finished, now $now", written.readOf(book, library).finished)
            assertEquals("the old record kept, now $now", old.second, written.books[old.first])
            val back = lib(cd1 + cd2)
            assertTrue("finished once CD2 is back, now $now", written.readOf(back.only(), back).finished)
        }
    }

    @Test
    fun `today's books json keeps writtenAt, the carried paths and supersedes`() {
        val files = disc(1)
        val old = piece(disc(2)).first
        val entry = piece(files, at = files[1], ms = 5_000, played = 40, writtenAt = 100).second.copy(carried = setOf(files[2].path), supersedes = setOf(old))

        val back = BooksJson.decode(BooksJson.encode(BookState(mapOf(entry.id to entry))))!!.books.getValue(entry.id)

        assertEquals(100L, back.writtenAt)
        assertEquals(setOf(files[2].path), back.carried)
        assertEquals(setOf(old), back.supersedes)
        assertEquals(entry, back)
    }

    @Test
    fun `a backup and its restore keep every entry verbatim but another phone's ids and sizes, a merged entry's id, writtenAt, carried paths and supersedes too`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val cd3 = disc(3)
        val gone = cd2[2]
        val here = cd1 + cd2 - gone + cd3
        val library = lib(here)
        val book = library.only()
        fun otherPhone(files: List<Song>) = files.map { it.ref.mediaStoreId!! + 90_000 } to files.map { it.sizeBytes + 1 }
        val old = piece(cd3, at = cd3[1], ms = 5_000, played = 30).let { (id, entry) ->
            otherPhone(cd3).let { (ids, sizes) -> id to entry.copy(partIds = ids, partSizes = sizes) }
        }
        val entry = otherPhone(cd1 + cd2).let { (ids, sizes) ->
            BookEntry(
                book.id, "Lantern Road", "Kit Calloway", (cd1 + cd2).map { it.path }, BookPlace(5, 60_000), cd2[1].path,
                lastPlayedAt = 40, partIds = ids, partSizes = sizes, writtenAt = 100, carried = setOf(gone.path), supersedes = setOf(old.first),
            )
        }
        val backedUp = BookState(mapOf(entry.id to entry, old))
        val bytes = BackupFixtures.zip(BackupSnapshot(books = backedUp), here)
        val stores = MemoryStores()

        runBlocking { RestorePlan(BackupFixtures.contents(bytes), here).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT) }

        assertEquals(setOf(book.id, old.first), stores.books.books.keys)
        val restored = stores.books.books.getValue(book.id)
        assertEquals(100L, restored.writtenAt)
        assertEquals(setOf(gone.path), restored.carried)
        assertTrue(gone.path in restored.parts)
        assertEquals(setOf(old.first), restored.supersedes)
        assertEquals(backedUp.copy(books = backedUp.books.mapValues { it.value.copy(partIds = emptyList(), partSizes = emptyList()) }), stores.books)
        // M7: one settle notes this phone's ids, on each entry whose files are all where it kept them.
        val settled = stores.books.settled(library)
        val ids = here.associate { it.path to it.ref.mediaStoreId }
        assertEquals(cd3.map { it.ref.mediaStoreId }, settled.books.getValue(old.first).partIds)
        settled.books.values.forEach { assertTrue(it.id, it.partIds.isEmpty() || it.partIds == it.parts.map(ids::get)) }
    }

    @Test
    fun `a backup holding v460's own books json restores the same reads, then settles only notes and moves and writes nothing more until a user act`() {
        val bytes460 = uBytes460()
        val made = BackupFixtures.zip(BackupSnapshot(books = BooksJson.decode(bytes460)), Books460.library)
        val bytes = BackupFixtures.zipOf(BackupFixtures.entries(made).map { (name, text) -> name to (if (name == Section.BOOKS.file) bytes460 else text).encodeToByteArray() })
        val stores = MemoryStores()

        runBlocking { RestorePlan(BackupFixtures.contents(bytes), Books460.library).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT) }

        uAssert460(stores.books)
        uWritesOnlyOnAct(stores.books)
    }

    @Test
    fun `v460 reads a new record's place, partPath and finished, ignores its new keys, takes carried paths as plain parts, and keeps the other books`() {
        // 4.6.0 has no carried key: the carried path in parts is a plain part to it, and its next write drops writtenAt and carried.
        val files = disc(1, tracks = 2) + disc(2, tracks = 2)
        val id = lib(files).only().id
        val parts = files.map { it.path }
        val old = piece(files.drop(2)).first
        val keeper = "${VOLUME}Audiobooks/Lantern Keeper.m4b"
        val text = """
            {"schemaVersion":1,"books":[{"id":"${id.replace("\u0000", "\\u0000")}","title":"Lantern Road","author":"Kit Calloway",
            "parts":[${parts.joinToString(",") { "\"$it\"" }}],"partIds":[1001,1002,2001,2002],"partSizes":[4000000,4000000,4000000,4000000],
            "partIndex":3,"positionMs":60000,"partPath":"${parts[3]}","lastPlayedAt":40,"finished":false,"writtenAt":100,"carried":["${parts[2]}"],
            "supersedes":["${old.replace("\u0000", "\\u0000")}"]},
            {"id":"$keeper","title":"Lantern Keeper","author":"Ada Quill","parts":["$keeper"],"partIndex":0,"positionMs":7800000,"partPath":"$keeper",
            "speed":{"speed":1.5,"keepPitch":true,"semitones":0},"lastPlayedAt":60,"finished":false,"speedSetAt":70,"markedAt":65}],
            "marks":{"songs":[],"folders":[],"notSongs":[],"notFolders":[]}}
        """.trimIndent()
        val keeperRead = V460Entry(keeper, "Lantern Keeper", "Ada Quill", listOf(keeper), V460Place(0, 7_800_000), keeper, Speed(1.5f), 60, false)
        var dropped = 0

        val read = V460Json.decode(text) { dropped += it }!!

        assertEquals(0, dropped)
        assertEquals(V460Entry(id, "Lantern Road", "Kit Calloway", parts, V460Place(3, 60_000), parts[3], null, 40, false), read.books.getValue(id))
        assertEquals(keeperRead, read.books.getValue(keeper))
        // The same through today's encoder, once it writes the new keys.
        val merged = BookEntry(
            id, "Lantern Road", "Kit Calloway", parts, BookPlace(3, 60_000), parts[3], lastPlayedAt = 40,
            partIds = files.map { it.ref.mediaStoreId }, partSizes = files.map { it.sizeBytes }, writtenAt = 100, carried = setOf(parts[2]), supersedes = setOf(old),
        )
        val own = BookEntry(keeper, "Lantern Keeper", "Ada Quill", listOf(keeper), BookPlace(0, 7_800_000), keeper, Speed(1.5f), 60, speedSetAt = 70, markedAt = 65)
        val today = V460Json.decode(BooksJson.encode(BookState(mapOf(merged.id to merged, own.id to own))))!!
        assertEquals(keeperRead, today.books.getValue(keeper))
        assertEquals(V460Place(3, 60_000), today.books.getValue(id).place)
        assertEquals(parts, today.books.getValue(id).parts)
    }

    // Council r3: a stamp on an entry with no speed went with another entry's speed (R6).
    @Test
    fun `W1 a speed stamp on an entry with no speed is no speed set, so a write keeps the speed and its stamp as a pair`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val book = library.only()
        val stamped = piece(cd2, played = 30).let { (id, entry) -> id to entry.copy(speedSetAt = 35) }
        val written = state(piece(cd1, at = cd1[1], ms = 30_000, played = 40, speed = 1.5f), stamped).withPlace(book, BookPlace(1, 60_000), 50, library, PlaceWrite.HEARD)
        assertEquals(Speed(1.5f) to null, written.books.getValue(book.id).let { it.speed to it.speedSetAt })
    }

    @Test
    fun `W1 a speed keeps the time it was set in books json and a backup, and a record from before has none`() {
        val library = lib(disc(1, tracks = 2))
        val book = library.only()
        val state = BookState().withPlace(book, BookPlace(0, 60_000), 40, library, PlaceWrite.HEARD).withSpeed(book, Speed(1.5f), 50, library).withPlace(book, BookPlace(1, 0), 60, library, PlaceWrite.HEARD)
        assertEquals(50L, state.books.getValue(book.id).speedSetAt)
        assertEquals(state, BooksJson.decode(BooksJson.encode(state)))
        val stores = MemoryStores()
        runBlocking { RestorePlan(BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(books = state), library.all)), library.all).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT) }
        assertEquals(Speed(1.5f) to 50L, stores.books.books.values.single().let { it.speed to it.speedSetAt })
        val old = BooksJson.encode(BookState(mapOf(book.id to state.books.getValue(book.id).copy(speedSetAt = null))))
        assertFalse("speedSetAt" in old)
        assertEquals(Speed(1.5f) to null, BooksJson.decode(old)!!.books.getValue(book.id).let { it.speed to it.speedSetAt })
    }

    @Test
    fun `W1 a Mark finished or Start over keeps its time in books json and a backup, and a record from before has none`() {
        val library = lib(disc(1, tracks = 2))
        val book = library.only()
        for (act in listOf<BookState.() -> BookState>({ markFinished(book, 50, library) }, { startOver(book, 50, library) })) {
            val state = BookState().withPlace(book, BookPlace(0, 60_000), 40, library, PlaceWrite.HEARD).act().withSpeed(book, Speed(1.5f), 60, library)
            assertEquals(50L, state.books.getValue(book.id).markedAt)
            assertEquals(state, BooksJson.decode(BooksJson.encode(state)))
            val stores = MemoryStores()
            runBlocking { RestorePlan(BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(books = state), library.all)), library.all).apply(setOf(Section.BOOKS), stores, newId = { "u" }, now = BackupFixtures.RESTORED_AT) }
            assertEquals(50L, stores.books.books.values.single().markedAt)
            val old = BooksJson.encode(BookState(mapOf(book.id to state.books.getValue(book.id).copy(markedAt = null))))
            assertFalse("markedAt" in old)
            assertEquals(null, BooksJson.decode(old)!!.books.getValue(book.id).markedAt)
        }
    }

    @Test
    fun `today's books json keeps 4_6_0's schema version, so 4_6_0 restores every book's state from a new file`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val merged = BookEntry(
            folderBookId("${VOLUME}Audiobooks/Lantern Road", "Lantern Road"), "Lantern Road", "Kit Calloway", (cd1 + cd2).map { it.path },
            BookPlace(5, 70_000), cd2[1].path, Speed(1.25f), 30, writtenAt = 40, carried = setOf(cd2[3].path), supersedes = setOf("old"),
        )
        val single = BookEntry("${VOLUME}Audiobooks/Quiet Orchard.m4b", "Quiet Orchard", parts = listOf("${VOLUME}Audiobooks/Quiet Orchard.m4b"), lastPlayedAt = 9, finished = true)
        val text = BooksJson.encode(BookState(mapOf(merged.id to merged, single.id to single)))
        assertEquals(V460Json.SCHEMA_VERSION, Json.parseToJsonElement(text).jsonObject["schemaVersion"]!!.jsonPrimitive.int)
        val read = V460Json.decode(text)!!
        listOf(merged, single).forEach { entry ->
            val old = read.books.getValue(entry.id)
            assertEquals(entry.place, BookPlace(old.place.partIndex, old.place.positionMs))
            assertEquals(entry.partPath, old.partPath)
            assertEquals(entry.finished, old.finished)
            assertEquals(entry.speed, old.speed)
            assertEquals(entry.lastPlayedAt, old.lastPlayedAt)
        }
    }
}
