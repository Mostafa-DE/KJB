package app.lyrify.books

import app.lyrify.backup.BackupFixtures
import app.lyrify.backup.BackupSnapshot
import app.lyrify.backup.MemoryStores
import app.lyrify.backup.RestorePlan
import app.lyrify.backup.Section
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.Speed
import app.lyrify.settings.Settings
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The merge table's fixtures, shared by [BookMergeReadsTest] and [BookMergeWritesTest]. */
abstract class BookMergeRows {
    /** Disc [cd] of [book]: [tracks] files `CDn/01.mp3`.., each 30 minutes, ids 1000 * cd + track. */
    protected fun disc(cd: Int, tracks: Int = 4, book: String = "Lantern Road", album: String? = book, folder: String = "CD$cd") =
        (1..tracks).map { song("Audiobooks/$book/$folder/%02d.mp3".format(it), album = album, track = it, disc = cd, id = 1000L * cd + it, durationMs = 1_800_000) }

    protected fun lib(songs: List<Song>, marks: BookMarks = BookMarks(), settings: Settings = Settings()): Library = Library.of(songs, settings, marks)

    protected fun Library.only(): Book = books.single()

    /** A 4.6.0 disc entry, under its 4.6.0 id (the disc folder plus the album) unless [id] says otherwise. */
    protected fun piece(
        files: List<Song>,
        at: Song? = null,
        ms: Long = 0,
        played: Long? = null,
        finished: Boolean = false,
        speed: Float? = null,
        writtenAt: Long? = null,
        id: String = folderBookId(files[0].path.substringBeforeLast('/'), files[0].album),
    ): Pair<String, BookEntry> = id to BookEntry(
        id, files[0].album ?: files[0].title, "Kit Calloway", files.map { it.path },
        if (at != null) BookPlace(files.indexOf(at), ms) else BookPlace(), at?.path, speed?.let(::Speed), played, finished,
        partIds = files.map { it.ref.mediaStoreId }, partSizes = files.map { it.sizeBytes }, writtenAt = writtenAt,
    )

    protected fun state(vararg pieces: Pair<String, BookEntry>): BookState = BookState(mapOf(*pieces))

    protected fun BookState.read(library: Library, book: Book = library.only()): BookRead = readOf(book, library)

    /** [book]'s place on [file] at [ms]. */
    protected fun on(book: Book, file: Song, ms: Long = 0): BookPlace = BookPlace(book.parts.indexOfFirst { it.path == file.path }.also { check(it >= 0) { "${file.path} not in the book" } }, ms)

    protected fun assertRead(read: BookRead, place: BookPlace, finished: Boolean = false, kind: PlaceKind? = null) {
        assertEquals("place", place, read.place)
        assertEquals("finished", finished, read.finished)
        kind?.let { assertEquals("kind", it, read.kind) }
    }
}

/** The merge table's read rows (tools/books-merge-spec.md: M, R, E, F, G, H, K, S), one test per row, named by its id. Made-up names only. */
class BookMergeReadsTest : BookMergeRows() {
    @Test
    fun `every row of the merge table has a test named by its id, and every row test names a row`() {
        val spec = listOf(File("../tools/books-merge-spec.md"), File("tools/books-merge-spec.md")).first(File::exists).readText()
        val id = """(?:MK|[MREFGDPKHSWX])\d+"""
        val rows = Regex("""^\| ($id) \|""", RegexOption.MULTILINE).findAll(spec).map { it.groupValues[1] }.toSortedSet()
        val tests = listOf(BookMergeReadsTest::class.java, BookMergeWritesTest::class.java).flatMap { it.declaredMethods.toList() }.filter { it.isAnnotationPresent(Test::class.java) }
            .mapNotNull { Regex("""^($id) """).find(it.name)?.groupValues?.get(1) }.toSortedSet()
        assertEquals(115, rows.size)
        assertEquals("rows with no test", emptySet<String>(), rows - tests)
        assertEquals("tests naming no row", emptySet<String>(), tests - rows)
    }

    /** [s] at [relativePath] with its tags kept, under [id]: a rename, a move or a rewrite. */
    private fun gAt(s: Song, relativePath: String, id: Long? = null): Song =
        song(relativePath, album = s.album, track = s.track, disc = s.disc, id = id, durationMs = s.durationMs)

    private fun gBookOf(library: Library, file: Song): Book = library.books.single { book -> book.parts.any { it.path == file.path } }

    @Test
    fun `R1 nothing played and no place reads Not started with the first non-1x speed by disc order`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2 + disc(3))
        val read = state(piece(cd1, speed = 1f), piece(cd2, speed = 1.5f)).read(library)
        assertRead(read, BookPlace())
        assertEquals(Speed(1.5f), read.speed)
        assertNull(read.playedAt)
    }

    @Test
    fun `R1 two speed-only entries give the first one's speed by disc order`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val read = state(piece(cd2, speed = 2f), piece(cd1, speed = 1.25f)).read(lib(cd1 + cd2))
        assertRead(read, BookPlace())
        assertEquals(Speed(1.25f), read.speed)
        assertNull(read.playedAt)
    }

    @Test
    fun `R2 one piece played gives its place, speed and played time, unfinished`() {
        val cd1 = disc(1)
        val library = lib(cd1 + disc(2))
        val read = state(piece(cd1, at = cd1[2], ms = 60_000, played = 10, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), cd1[2], 60_000), kind = PlaceKind.DIRECT)
        assertEquals(cd1[2].path, read.partPath)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(10L, read.playedAt)
    }

    @Test
    fun `R3 two unfinished pieces read the one played last`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val read = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10, speed = 1.25f), piece(cd2, at = cd2[2], ms = 60_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), cd2[2], 60_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `R3 the one played last wins even on an earlier disc`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val read = state(piece(cd1, at = cd1[1], ms = 5_000, played = 20, speed = 1.25f), piece(cd2, at = cd2[2], ms = 60_000, played = 10, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), cd1[1], 5_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.25f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `R4 a finished piece played last gives the speed and time, the older unfinished one the place`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val read = state(piece(cd1, at = cd1[2], ms = 60_000, played = 10, speed = 1.25f), piece(cd2, played = 20, finished = true, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), cd1[2], 60_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `R4 a rename, a move up or a deletion in the finished disc played last keeps the unfinished piece's place and gives its speed`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val pieces = state(piece(cd1, played = 20, finished = true, speed = 1.25f), piece(cd2, at = cd2[0], ms = 120_000, played = 10, speed = 1.5f))
        listOf(
            lib(cd1 - cd1[0] + gAt(cd1[0], "Audiobooks/Lantern Road/CD1/01 renamed.mp3", 9001) + cd2),
            lib(cd1 - cd1[0] + gAt(cd1[0], "Audiobooks/Lantern Road/01.mp3", 9001) + cd2),
            lib(cd1 - cd1[0] + cd2),
        ).forEach { library ->
            val read = pieces.read(library)
            assertRead(read, on(library.only(), cd2[0], 120_000), kind = PlaceKind.DIRECT)
            assertEquals(Speed(1.25f), read.speed)
            assertEquals(20L, read.playedAt)
        }
    }

    @Test
    fun `R5 every piece finished reads Finished at the start with the speed of the one played last`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val read = state(piece(cd1, played = 10, finished = true, speed = 1.25f), piece(cd2, played = 20, finished = true, speed = 1.5f)).read(lib(cd1 + cd2))
        assertRead(read, BookPlace(), finished = true)
        assertNull(read.partPath)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `R5 none played, the speed is the first non-1x by disc order`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val read = state(piece(cd1, finished = true), piece(cd2, finished = true, speed = 1.5f)).read(lib(cd1 + cd2))
        assertRead(read, BookPlace(), finished = true)
        assertEquals(Speed(1.5f), read.speed)
        assertNull(read.playedAt)
    }

    @Test
    fun `R5 a deleted finished disc played last gives no speed and no played time`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val read = state(piece(cd1, played = 10, finished = true, speed = 1.25f), piece(cd2, played = 20, finished = true, speed = 2f)).read(lib(cd1))
        assertRead(read, BookPlace(), finished = true)
        assertEquals(Speed(1.25f), read.speed)
        assertEquals(10L, read.playedAt)
    }

    @Test
    fun `R6 every played piece finished and a disc never played reads at that disc's start`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val read = state(piece(cd1, played = 10, finished = true, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), cd2[0]), kind = PlaceKind.FALLBACK)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(10L, read.playedAt)
    }

    @Test
    fun `R6 an unheard loose intro takes the place before finished discs`() {
        val intro = song("Audiobooks/Lantern Road/00 Intro.mp3", album = "Lantern Road", id = 1, durationMs = 1_800_000)
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(listOf(intro) + cd1 + cd2)
        val read = state(piece(cd1, played = 10, finished = true, speed = 1.25f), piece(cd2, played = 20, finished = true, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), intro), kind = PlaceKind.FALLBACK)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `R7 with no file changed the place piece decides, never a finished piece played last`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val cd3 = disc(3)
        val library = lib(cd1 + cd2 + cd3)
        val read = state(
            piece(cd1, at = cd1[1], ms = 5_000, played = 10),
            piece(cd2, at = cd2[2], ms = 60_000, played = 30),
            piece(cd3, played = 40, finished = true, speed = 1.5f),
        ).read(library)
        assertRead(read, on(library.only(), cd2[2], 60_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(40L, read.playedAt)
    }

    @Test
    fun `R7 after a deletion the next older unfinished piece's own place is the resume point`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val cd3 = disc(3)
        val library = lib(cd1 + cd2)
        val read = state(
            piece(cd1, at = cd1[1], ms = 5_000, played = 10),
            piece(cd2, at = cd2[2], ms = 60_000, played = 20),
            piece(cd3, at = cd3[3], ms = 90_000, played = 30, speed = 1.5f),
        ).read(library)
        assertRead(read, on(library.only(), cd2[2], 60_000))
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(30L, read.playedAt)
    }

    @Test
    fun `R8 on equal played times the Continue book is the one with a place, else the first by title`() {
        val cd1 = disc(1)
        val harbor = disc(5, book = "Quiet Harbor")
        val library = lib(cd1 + harbor)
        val lantern = gBookOf(library, cd1[0])
        val quiet = gBookOf(library, harbor[0])
        assertEquals(quiet, continueBook(library.books, state(piece(cd1, played = 10), piece(harbor, at = harbor[1], ms = 5_000, played = 10)), library))
        assertEquals(lantern, continueBook(library.books, state(piece(cd1, at = cd1[2], ms = 5_000, played = 10), piece(harbor, at = harbor[1], ms = 5_000, played = 10)), library))
    }

    @Test
    fun `R8 on equal played times the half of a split with a playable place wins Continue over the half at a shown end, which still shows alone`() {
        val before = (1..4).map { song("Audiobooks/Lantern Road/%02d.mp3".format(it), album = "Lantern Road", track = it, id = 100L + it, durationMs = 1_800_000) }
        val retagged = before.take(2) + before.drop(2).map { it.copy(album = "Lantern Road II") }
        val library = lib(retagged)
        val first = gBookOf(library, retagged[0])
        val second = gBookOf(library, retagged[2])
        val pieces = state(piece(before, at = before[2], ms = 60_000, played = 10))
        assertEquals(PlaceKind.END_SHOWN, pieces.read(library, first).kind)
        assertEquals(second, continueBook(listOf(first, second), pieces, library))
        assertEquals(first, continueBook(listOf(first), pieces, library))
    }

    @Test
    fun `R8 on equal played times a book reset to its Start wins Continue over a book at a shown end`() {
        val before = (1..4).map { song("Audiobooks/Lantern Road/%02d.mp3".format(it), album = "Lantern Road", track = it, id = 100L + it, durationMs = 1_800_000) }
        val harbor = disc(5, book = "Quiet Harbor")
        val library = lib(before.take(2) + before.drop(2).map { it.copy(album = "Lantern Road II") } + harbor)
        val shown = gBookOf(library, before[0])
        val reset = gBookOf(library, harbor[0])
        val pieces = state(piece(before, at = before[2], ms = 60_000, played = 10), piece(harbor, at = harbor[1], ms = 5_000, played = 10)).startOver(reset, 100, library)
        assertEquals(PlaceKind.END_SHOWN, pieces.read(library, shown).kind)
        assertRead(pieces.read(library, reset), BookPlace())
        assertEquals(10L, pieces.read(library, reset).playedAt)
        assertEquals(reset, continueBook(listOf(shown, reset), pieces, library))
    }

    @Test
    fun `R9 on equal played times a piece with a place comes before one at its start`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val read = state(piece(cd1, played = 10, speed = 1.25f), piece(cd2, at = cd2[1], ms = 5_000, played = 10, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), cd2[1], 5_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), read.speed)
    }

    @Test
    fun `R9 on equal played times with places the earlier disc comes first`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val read = state(piece(cd2, at = cd2[1], ms = 5_000, played = 10, speed = 1.5f), piece(cd1, at = cd1[2], ms = 5_000, played = 10, speed = 1.25f)).read(library)
        assertRead(read, on(library.only(), cd1[2], 5_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.25f), read.speed)
    }

    @Test
    fun `R9 on one disc the place further in comes first, then the entry id`() {
        val cd1 = disc(1)
        val library = lib(cd1)
        val id = folderBookId(cd1[0].path.substringBeforeLast('/'), "Lantern Road")
        val old = checkNotNull(oldFolderBookId(id))
        val further = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10, speed = 1.25f), piece(cd1, at = cd1[2], ms = 5_000, played = 10, speed = 1.5f, id = old)).read(library)
        assertRead(further, on(library.only(), cd1[2], 5_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), further.speed)
        // The same place: plain string order of the ids, the current id first.
        val same = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10, speed = 1.25f), piece(cd1, at = cd1[1], ms = 5_000, played = 10, speed = 1.5f, id = old)).read(library)
        assertRead(same, on(library.only(), cd1[1], 5_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.25f), same.speed)
    }

    @Test
    fun `H1 the speed of the piece played last, even 1x over an older faster one`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val read = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10, speed = 1.5f), piece(cd2, at = cd2[0], ms = 1_000, played = 20)).read(lib(cd1 + cd2))
        assertEquals(Speed(), read.speed)
    }

    @Test
    fun `H1 a set-aside piece that is not the place piece gives no speed`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1)
        val read = state(piece(cd1, at = cd1[1], ms = 5_000, played = 20, speed = 1.25f), piece(cd2, played = 30, finished = true, speed = 2f)).read(library)
        assertRead(read, on(library.only(), cd1[1], 5_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.25f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `H1 the set-aside place piece still gives its speed and played time`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1)
        val read = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10, speed = 1.25f), piece(cd2, at = cd2[1], ms = 5_000, played = 20, speed = 2f)).read(library)
        assertRead(read, on(library.only(), cd1[1], 5_000))
        assertEquals(Speed(2f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `H2 the played time shown is the latest played time, never a writtenAt`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val merged = piece(cd1 + cd2, at = cd2[0], ms = 1_000, played = 20, writtenAt = 50, id = library.only().id)
        val read = state(merged, piece(cd1, at = cd1[1], ms = 5_000, played = 10)).read(library)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `H2 Start over keeps the latest played time`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val book = library.only()
        val over = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10), piece(cd2, at = cd2[0], ms = 1_000, played = 20)).startOver(book, 100, library)
        val read = over.read(library)
        assertRead(read, BookPlace())
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `H3 a book reset to its start stays Listening`() {
        val cd1 = disc(1)
        val library = lib(cd1 + disc(2))
        val read = state(piece(cd1, at = cd1[2], ms = 5_000, played = 10)).startOver(library.only(), 100, library).read(library)
        assertRead(read, BookPlace())
        assertEquals(10L, read.playedAt)
    }

    @Test
    fun `H3 a speed change on a book never played keeps it Not started`() {
        val library = lib(disc(1) + disc(2))
        val read = BookState().withSpeed(library.only(), Speed(1.5f), 100, library).read(library)
        assertRead(read, BookPlace())
        assertNull(read.playedAt)
        assertEquals(Speed(1.5f), read.speed)
    }

    @Test
    fun `G1 a set-aside unfinished piece keeps the book unfinished`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, at = cd2[1], ms = 5_000, played = 20)).read(library)
        assertRead(read, on(library.only(), cd1[3], 1_800_000), kind = PlaceKind.END_SHOWN)
    }

    @Test
    fun `G1 a set-aside finished piece does not block`() {
        val cd1 = disc(1)
        val read = state(piece(cd1, played = 10, finished = true), piece(disc(2), played = 20, finished = true)).read(lib(cd1))
        assertRead(read, BookPlace(), finished = true)
    }

    @Test
    fun `G1 a claimed duplicate does not keep the book unfinished`() {
        val cd1 = disc(1)
        val old = checkNotNull(oldFolderBookId(folderBookId(cd1[0].path.substringBeforeLast('/'), "Lantern Road")))
        val read = state(piece(cd1, played = 20, finished = true), piece(cd1, at = cd1[1], ms = 5_000, played = 10, id = old)).read(lib(cd1))
        assertRead(read, BookPlace(), finished = true)
    }

    @Test
    fun `G1 a finishing merged entry covers the files of the entry it supersedes`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val old = piece(cd2, at = cd2[1], ms = 5_000, played = 10)
        val merged = piece(cd1, finished = true, writtenAt = 50, id = library.only().id).let { (id, entry) -> id to entry.copy(supersedes = setOf(old.first)) }
        assertRead(state(merged, old).read(library), BookPlace(), finished = true)
    }

    @Test
    fun `G2 every piece finished and a file renamed with its id still reads Finished`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val renamed = gAt(cd1[1], "Audiobooks/Lantern Road/CD1/02 renamed.mp3", 1002)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(lib(cd1 - cd1[1] + renamed + cd2))
        assertRead(read, BookPlace(), finished = true)
    }

    @Test
    fun `G2 every piece finished and a file moved up with a new id, the only free file, still reads Finished`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val moved = gAt(cd2[2], "Audiobooks/Lantern Road/03.mp3", 9003)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(lib(cd1 + cd2 - cd2[2] + moved))
        assertRead(read, BookPlace(), finished = true)
    }

    @Test
    fun `G3 every piece finished and a whole disc renamed with new ids reads Finished`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val renamed = cd2.mapIndexed { i, s -> gAt(s, "Audiobooks/Lantern Road/CD2/Track ${i + 1}.mp3", 6001L + i) }
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(lib(cd1 + renamed))
        assertRead(read, BookPlace(), finished = true)
    }

    @Test
    fun `G3 every piece finished and a one-file disc renamed with a new id reads Finished`() {
        val cd1 = disc(1)
        val cd2 = disc(2, tracks = 1)
        val renamed = gAt(cd2[0], "Audiobooks/Lantern Road/CD2/Epilogue.mp3", 6001)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(lib(cd1 + renamed))
        assertRead(read, BookPlace(), finished = true)
    }

    @Test
    fun `G4 every piece finished and a file deleted reads Finished`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(lib(cd1 - cd1[2] + cd2))
        assertRead(read, BookPlace(), finished = true)
    }

    @Test
    fun `G5 a file of the same album added inside a finished disc's folder is covered`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val added = song("Audiobooks/Lantern Road/CD1/05.mp3", album = "Lantern Road", track = 5, disc = 1, id = 1005, durationMs = 1_800_000)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(lib(cd1 + added + cd2))
        assertRead(read, BookPlace(), finished = true)
    }

    @Test
    fun `G6 a gone unmatched file and a new file in the book folder read Finished`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val bonus = song("Audiobooks/Lantern Road/Bonus.mp3", album = "Lantern Road", id = 9100, durationMs = 1_800_000)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(lib(cd1 + cd2 - cd2[2] + bonus))
        assertRead(read, BookPlace(), finished = true)
    }

    @Test
    fun `G6 a finished disc's file moved up with a new id beside a disc never played is covered, so the place is that disc's start`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 - cd1[0] + gAt(cd1[0], "Audiobooks/Lantern Road/01.mp3", 9001) + cd2)
        assertRead(state(piece(cd1, played = 10, finished = true)).read(library), on(library.only(), cd2[0]), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `G7 a file renamed and moved into another finished disc's folder with its album reads Finished`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val moved = gAt(cd1[1], "Audiobooks/Lantern Road/CD2/02 moved.mp3", 7002)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(lib(cd1 - cd1[1] + cd2 + moved))
        assertRead(read, BookPlace(), finished = true)
    }

    @Test
    fun `G8 a disc never played keeps the book unfinished, at the place piece's place`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2 + disc(3))
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, at = cd2[1], ms = 5_000, played = 20)).read(library)
        assertRead(read, on(library.only(), cd2[1], 5_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `G8 a new disc in a finished book reads unfinished at its start`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val cd3 = disc(3)
        val library = lib(cd1 + cd2 + cd3)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(library)
        assertRead(read, on(library.only(), cd3[0]), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `G9 a finished disc losing a file beside a disc never played reads at the unplayed disc's start`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val pieces = state(piece(cd1, played = 10, finished = true, speed = 1.5f))
        listOf(lib(cd1 - cd1[1] + cd2), lib(cd1 - cd1[1] + gAt(cd1[1], "Audiobooks/Lantern Road/CD1/02.mp3", 8002) + cd2)).forEach { library ->
            val read = pieces.read(library)
            assertRead(read, on(library.only(), cd2[0]), kind = PlaceKind.FALLBACK)
            assertEquals(Speed(1.5f), read.speed)
            assertEquals(10L, read.playedAt)
        }
    }

    @Test
    fun `G10 every piece marked finished and none played reads Finished with the first non-1x speed`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val read = state(piece(cd1, finished = true), piece(cd2, finished = true, speed = 1.5f)).read(lib(cd1 + cd2))
        assertRead(read, BookPlace(), finished = true)
        assertEquals(Speed(1.5f), read.speed)
        assertNull(read.playedAt)
    }

    @Test
    fun `G11 a finished book after a change reads at the start with no path`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val added = song("Audiobooks/Lantern Road/CD2/05.mp3", album = "Lantern Road", track = 5, disc = 2, id = 2005, durationMs = 1_800_000)
        val library = lib(cd1 + cd2 - cd2[1] + added)
        val read = state(piece(cd1 + cd2, played = 40, finished = true, writtenAt = 40, id = library.only().id)).read(library)
        assertRead(read, BookPlace(), finished = true)
        assertNull(read.partPath)
    }

    @Test
    fun `G11 a finished entry storing a place on a later file still reads at the start`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, at = cd2[2], ms = 5_000, played = 20, finished = true)).read(lib(cd1 + cd2))
        assertRead(read, BookPlace(), finished = true)
        assertNull(read.partPath)
    }

    @Test
    fun `G12 a finished book played past its start reads unfinished, the pause at its start keeps it finished`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val book = library.only()
        val done = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true))
        val played = done.withPlace(book, on(book, cd1[0], 15_000), 100, library, PlaceWrite.HEARD).read(library)
        assertRead(played, on(book, cd1[0], 15_000))
        assertEquals(100L, played.playedAt)
        assertRead(done.withPlace(book, BookPlace(), 100, library, PlaceWrite.HEARD).read(library), BookPlace(), finished = true)
        // After a Mark finished with nothing played since, the book's start is its first part's first second (G1 (e)).
        val marked = done.markFinished(book, 50, library)
        assertRead(marked.withPlace(book, on(book, cd1[0], 400), 100, library, PlaceWrite.HEARD).read(library), BookPlace(), finished = true)
        val past = marked.withPlace(book, on(book, cd1[0], 1_000), 100, library, PlaceWrite.HEARD).read(library)
        assertRead(past, on(book, cd1[0], 1_000))
        assertEquals(100L, past.playedAt)
    }

    @Test
    fun `G13 an untagged file the book takes in inside a finished disc's folder is not covered`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val extra = song("Audiobooks/Lantern Road/CD1/05 Extra.mp3", album = null, disc = 1, id = 1005, durationMs = 1_800_000)
        val library = lib(cd1 + extra + cd2)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(library)
        assertRead(read, on(library.only(), extra), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `F1 a file the piece passed deleted, renamed or moved keeps its place`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val pieces = state(piece(cd1, at = cd1[2], ms = 60_000, played = 10))
        listOf(
            lib(cd1 - cd1[0] + cd2),
            lib(cd1 - cd1[1] + gAt(cd1[1], "Audiobooks/Lantern Road/CD1/02 renamed.mp3", 9002) + cd2),
            lib(cd1 - cd1[0] + cd2 + gAt(cd1[0], "Audiobooks/Lantern Road/CD2/01 moved.mp3", 1001)),
        ).forEach { library -> assertRead(pieces.read(library), on(library.only(), cd1[2], 60_000), kind = PlaceKind.DIRECT) }
    }

    @Test
    fun `F2 a later file of the piece deleted, renamed or moved keeps its place`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val pieces = state(piece(cd1, at = cd1[1], ms = 60_000, played = 10))
        listOf(
            lib(cd1 - cd1[3] + cd2),
            lib(cd1 - cd1[2] + gAt(cd1[2], "Audiobooks/Lantern Road/CD1/03 renamed.mp3", 9003) + cd2),
            lib(cd1 - cd1[3] + cd2 + gAt(cd1[3], "Audiobooks/Lantern Road/CD2/04 moved.mp3", 1004)),
        ).forEach { library -> assertRead(pieces.read(library), on(library.only(), cd1[1], 60_000), kind = PlaceKind.DIRECT) }
    }

    @Test
    fun `F3 a file of another unfinished piece later in order changed keeps the first piece's place`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2 - cd2[2])
        val read = state(piece(cd1, at = cd1[1], ms = 5_000, played = 20), piece(cd2, at = cd2[2], ms = 60_000, played = 10)).read(library)
        assertRead(read, on(library.only(), cd1[1], 5_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `F4 a file of a disc never played deleted keeps the place, the book unfinished`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val cd3 = disc(3)
        val library = lib(cd1 + cd2 + cd3 - cd3[1])
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, at = cd2[1], ms = 5_000, played = 20)).read(library)
        assertRead(read, on(library.only(), cd2[1], 5_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `F5 a new file added before the place keeps the place on its file`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val prologue = song("Audiobooks/Lantern Road/CD1/00 Prologue.mp3", album = "Lantern Road", disc = 1, id = 1000, durationMs = 1_800_000)
        val library = lib(listOf(prologue) + cd1 + cd2)
        val read = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10)).read(library)
        assertRead(read, on(library.only(), cd1[1], 5_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `F5 a new disc added to a finished book leaves it unfinished by G1`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val cd3 = disc(3)
        val library = lib(cd1 + cd2 + cd3)
        val read = state(piece(cd1, played = 10, finished = true), piece(cd2, played = 20, finished = true)).read(library)
        assertFalse(read.finished)
        assertEquals(on(library.only(), cd3[0]), read.place)
    }

    @Test
    fun `K1 an entry with no saved path reads that part of its own stored list`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2 - cd2[0])
        val (id, entry) = piece(cd2, played = 10)
        val read = state(id to entry.copy(place = BookPlace(2, 60_000), partPath = null)).read(library)
        assertRead(read, on(library.only(), cd2[2], 60_000))
    }

    @Test
    fun `K1 a part number past its own list reads its last stored file still in the book, at its start`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2)
        val (id, entry) = piece(cd2, played = 10)
        val read = state(id to entry.copy(place = BookPlace(9, 60_000), partPath = null)).read(library)
        assertRead(read, on(library.only(), cd2[3]))
    }

    @Test
    fun `K1 that part of its own list gone reads by rule N, its next own file at its start`() {
        val cd1 = disc(1)
        val cd2 = disc(2)
        val library = lib(cd1 + cd2 - cd2[2])
        val (id, entry) = piece(cd2, played = 10)
        val read = state(id to entry.copy(place = BookPlace(2, 60_000), partPath = null)).read(library)
        assertRead(read, on(library.only(), cd2[3]))
    }

    @Test
    fun `K2 an entry with no ids reads a rename by rule N, its next own file when the new name sorts after it`() {
        val cd1 = (1..4).map { song("Audiobooks/Lantern Road/CD1/%02d.mp3".format(it), album = "Lantern Road", disc = 1, id = 1000L + it, durationMs = 1_800_000) }
        val library = lib(cd1 - cd1[1] + gAt(cd1[1], "Audiobooks/Lantern Road/CD1/10.mp3", 1002))
        val (id, entry) = piece(cd1, at = cd1[1], ms = 60_000, played = 10)
        val read = state(id to entry.copy(partIds = emptyList(), partSizes = emptyList())).read(library)
        assertRead(read, on(library.only(), cd1[2]))
    }

    @Test
    fun `K2 the same rename with its ids noted is found by id`() {
        val cd1 = (1..4).map { song("Audiobooks/Lantern Road/CD1/%02d.mp3".format(it), album = "Lantern Road", disc = 1, id = 1000L + it, durationMs = 1_800_000) }
        val renamed = gAt(cd1[1], "Audiobooks/Lantern Road/CD1/10.mp3", 1002)
        val library = lib(cd1 - cd1[1] + renamed)
        val read = state(piece(cd1, at = cd1[1], ms = 60_000, played = 10)).read(library)
        assertRead(read, on(library.only(), renamed, 60_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `S1 a book split by a retag gives the place to the half with the kept file, the speed and played time to both`() {
        val before = (1..4).map { song("Audiobooks/Lantern Road/%02d.mp3".format(it), album = "Lantern Road", track = it, id = 100L + it, durationMs = 1_800_000) }
        val retagged = before.take(2) + before.drop(2).map { it.copy(album = "Lantern Road II") }
        val library = lib(retagged)
        val first = gBookOf(library, retagged[0])
        val second = gBookOf(library, retagged[2])
        val pieces = state(piece(before, at = before[2], ms = 60_000, played = 10, speed = 1.5f))
        val kept = pieces.read(library, second)
        assertRead(kept, on(second, retagged[2], 60_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), kept.speed)
        assertEquals(10L, kept.playedAt)
        // The kept file is in the other book: nothing here is left after it, so rule B clause 3.
        val other = pieces.read(library, first)
        assertRead(other, on(first, retagged[1], 1_800_000), kind = PlaceKind.END_SHOWN)
        assertEquals(Speed(1.5f), other.speed)
        assertEquals(10L, other.playedAt)
    }

    @Test
    fun `S1 a finished book split by a retag reads Finished in both halves`() {
        val before = (1..4).map { song("Audiobooks/Lantern Road/%02d.mp3".format(it), album = "Lantern Road", track = it, id = 100L + it, durationMs = 1_800_000) }
        val retagged = before.take(2) + before.drop(2).map { it.copy(album = "Lantern Road II") }
        val library = lib(retagged)
        val pieces = state(piece(before, played = 10, finished = true, speed = 1.5f))
        listOf(gBookOf(library, retagged[0]), gBookOf(library, retagged[2])).forEach { book ->
            val read = pieces.read(library, book)
            assertRead(read, BookPlace(), finished = true)
            assertEquals(Speed(1.5f), read.speed)
            assertEquals(10L, read.playedAt)
        }
    }

    @Test
    fun `S2 an entry whose key maps to no book is not read and a write keeps it as it is`() {
        val cd1 = disc(1)
        val library = lib(cd1 + disc(2))
        val book = library.only()
        val stray = piece(listOf(song("Audiobooks/Lantern Road/CD1/Old 01.mp3", album = "Old Album", durationMs = 1_800_000)), at = null, played = 99)
        val pieces = state(piece(cd1, at = cd1[1], ms = 5_000, played = 10), stray)
        val read = pieces.read(library)
        assertRead(read, on(book, cd1[1], 5_000), kind = PlaceKind.DIRECT)
        assertEquals(10L, read.playedAt)
        assertEquals(stray.second, pieces.withPlace(book, on(book, cd1[1], 90_000), 100, library, PlaceWrite.HEARD).books[stray.first])
    }

    @Test
    fun `S2 the entry of a book with no file left is kept through a write to another book`() {
        val cd1 = disc(1)
        val harbor = disc(7, book = "Quiet Harbor")
        val library = lib(harbor)
        val lantern = piece(cd1, at = cd1[1], ms = 5_000, played = 10)
        val written = state(lantern).withPlace(library.only(), on(library.only(), harbor[1], 5_000), 100, library, PlaceWrite.HEARD)
        assertEquals(lantern.second, written.books[lantern.first])
    }

    /** A file of Lantern Road at [rel] under its book folder, 30 minutes, album Lantern Road. */
    private fun eFile(rel: String, track: Int?, cd: Int?, id: Long?) =
        song("Audiobooks/Lantern Road/$rel", album = "Lantern Road", track = track, disc = cd, id = id, durationMs = 1_800_000)

    /** The Lantern Road book of [library], when another book sits beside it. */
    private fun eLantern(library: Library): Book =
        library.books.single { it.id == folderBookId(VOLUME + "Audiobooks/Lantern Road", "Lantern Road") }

    /** [piece] as 4.6.0 wrote it: no ids, no sizes. */
    private fun mNoIds(piece: Pair<String, BookEntry>): Pair<String, BookEntry> =
        piece.first to piece.second.copy(partIds = emptyList(), partSizes = emptyList())

    @Test
    fun `M1 folders CD1, Disc 2 and part_3 of one album are one book, and each 4_6_0 disc entry is a piece`() {
        val c1 = disc(1)
        val c2 = disc(2, folder = "Disc 2")
        val c3 = disc(3, folder = "part_3")
        val library = lib(c1 + c2 + c3)
        val book = library.only()
        assertEquals((c1 + c2 + c3).map { it.path }, book.parts.map { it.path })
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 10), piece(c2, at = c2[1], ms = 300_000, played = 20)).read(library)
        assertRead(read, on(book, c2[1], 300_000), kind = PlaceKind.DIRECT)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `M1 a folder named CD Collection is no disc, so its entry is no piece of the book`() {
        val c1 = disc(1)
        val other = disc(2, folder = "CD Collection")
        val library = lib(c1 + other)
        assertEquals(2, library.books.size)
        val book = eLantern(library)
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 10), piece(other, at = other[1], ms = 300_000, played = 20)).read(library, book)
        assertRead(read, on(book, c1[2], 600_000), kind = PlaceKind.DIRECT)
        assertEquals(10L, read.playedAt)
    }

    @Test
    fun `M1 disc folders straight in the Audiobooks folder are no discs`() {
        val songs = (1..2).flatMap { cd -> (1..2).map { song("Audiobooks/CD$cd/%02d.mp3".format(it), album = "Lantern Road", track = it, disc = cd, id = 1000L * cd + it) } }
        assertEquals(2, lib(songs).books.size)
    }

    @Test
    fun `M2 a file renamed in its folder with its id is still the piece's file`() {
        val c1 = disc(1)
        val renamed = eFile("CD1/03 Gate.mp3", 3, 1, 1003)
        val library = lib(c1 - c1[2] + renamed + disc(2))
        val book = library.only()
        assertRead(state(piece(c1, at = c1[2], ms = 600_000, played = 20)).read(library), on(book, renamed, 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `M2 a file that kept its name in another folder with its id is still the piece's file`() {
        val c1 = disc(1)
        val moved = eFile("CD3/03.mp3", 3, 3, 1003)
        val library = lib(c1 - c1[2] + disc(2) + moved)
        val book = library.only()
        assertRead(state(piece(c1, at = c1[2], ms = 600_000, played = 20)).read(library), on(book, moved, 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `M3 a file renamed and moved with its id is not found and reads as a deletion`() {
        val c1 = disc(1)
        val moved = eFile("CD3/Gate.mp3", 3, 3, 1003)
        val library = lib(c1 - c1[2] + disc(2) + moved)
        val book = library.only()
        assertRead(state(piece(c1, at = c1[2], ms = 600_000, played = 20)).read(library), on(book, c1[3], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `M3 an entry left with no file by a rename and move is absent, and a write keeps it`() {
        val c1 = disc(1)
        val c2 = disc(2, tracks = 1)
        val moved = eFile("CD3/Gate.mp3", 1, 3, 2001)
        val library = lib(c1 + moved)
        val book = library.only()
        val cd2 = piece(c2, at = c2[0], ms = 300_000, played = 20)
        val st = state(piece(c1, at = c1[2], ms = 600_000, played = 10), cd2)
        assertRead(st.read(library), on(book, moved, 0), kind = PlaceKind.FALLBACK)
        assertTrue(cd2.first in st.withSpeed(book, Speed(1.5f), now = 100, library = library).books)
    }

    @Test
    fun `M4 a file moved up into the book folder with a new id, the only free file, is found by name and size`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val up = eFile("03.mp3", 3, null, 9003)
        val library = lib(c1 - c1[2] + up + c2)
        val book = library.only()
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 20), piece(c2)).read(library)
        assertRead(read, on(book, up, 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `M4 two gone entries matching the one free file are both refused and read by the deletion rows`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val up = eFile("01.mp3", 1, null, 9001)
        val library = lib(c1 - c1[0] + c2 - c2[0] + up)
        val book = library.only()
        val read = state(piece(c1, at = c1[0], ms = 600_000, played = 10), piece(c2, at = c2[0], ms = 300_000, played = 20)).read(library)
        assertRead(read, on(book, c2[1], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `M4 a twin of name and size in a disc folder is never matched`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val twin = eFile("CD3/03.mp3", 3, 3, 9003)
        val library = lib(c1 - c1[2] + c2 + twin)
        val book = library.only()
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 20), piece(c2)).read(library)
        assertRead(read, on(book, c1[3], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `M5 a gone file's id on a file another entry holds never matches`() {
        val c1 = disc(1)
        val c2 = disc(2).map { if (it.track == 3) eFile("CD2/03.mp3", 3, 2, 1003) else it }
        val library = lib(c1 - c1[2] + c2)
        val book = library.only()
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 20), piece(c2, at = c2[1], ms = 100_000, played = 10)).read(library)
        assertRead(read, on(book, c1[3], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `M6 an entry of another book folder whose file is found here by id alone does not join`() {
        val c1 = disc(1)
        val side = (1..2).map { song("Audiobooks/Side Road/%02d.mp3".format(it), album = "Lantern Road", track = it, id = 7000L + it, durationMs = 1_800_000) }
        val moved = eFile("CD3/02.mp3", 2, 3, 7002)
        val library = lib(c1 + side[0] + moved)
        val book = eLantern(library)
        val read = state(piece(c1, at = c1[1], ms = 100_000, played = 10), piece(side, at = side[1], ms = 500_000, played = 20)).read(library, book)
        assertRead(read, on(book, c1[1], 100_000), kind = PlaceKind.DIRECT)
        assertEquals(10L, read.playedAt)
    }

    @Test
    fun `M7 an entry 4_6_0 wrote is followed by path only, so a renamed file with its id is not found`() {
        val c1 = disc(1)
        val renamed = eFile("CD1/02 Gate.mp3", 9, 1, 1002)
        val library = lib(c1 - c1[1] + renamed)
        val book = library.only()
        val read = state(mNoIds(piece(c1, at = c1[1], ms = 600_000, played = 20))).read(library)
        assertRead(read, on(book, c1[2], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `M7 an entry 4_6_0 wrote gets its ids and sizes once all its files are where it kept them`() {
        val c1 = disc(1)
        val cd1 = mNoIds(piece(c1, at = c1[1], ms = 600_000, played = 20))
        val noted = state(cd1).settled(lib(c1)).books.getValue(cd1.first)
        assertEquals(c1.map { it.ref.mediaStoreId }, noted.partIds)
        assertEquals(c1.map { it.sizeBytes }, noted.partSizes)
        val partial = state(cd1).settled(lib(c1 - c1[3])).books.getValue(cd1.first)
        assertTrue(partial.partIds.isEmpty())
        assertTrue(partial.partSizes.isEmpty())
    }

    @Test
    fun `M8 finished is judged over the first 500 files, so an uncovered file past them keeps it finished`() {
        val c1 = disc(1, tracks = 500)
        val library = lib(c1 + disc(2, tracks = 2))
        assertRead(state(piece(c1, finished = true, played = 10)).read(library), BookPlace(), finished = true)
    }

    @Test
    fun `M8 a place on a file past the 500th is kept by its saved path`() {
        val c1 = disc(1, tracks = 502)
        val library = lib(c1)
        val book = library.only()
        val past = piece(c1.take(500), played = 20).let { (key, entry) -> key to entry.copy(place = BookPlace(501, 100_000), partPath = c1[501].path) }
        val read = state(past).read(library)
        assertRead(read, on(book, c1[501], 100_000), kind = PlaceKind.DIRECT)
        assertEquals(c1[501].path, read.partPath)
    }

    @Test
    fun `M9 a book moved to a new folder with its ids follows as a set`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val n1 = disc(1, book = "Lantern Road (2019)", album = "Lantern Road")
        val n2 = disc(2, book = "Lantern Road (2019)", album = "Lantern Road")
        val library = lib(n1 + n2)
        val book = library.only()
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 10), piece(c2, at = c2[1], ms = 300_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(book, n2[1], 300_000))
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `M9 entries with no ids follow a moved book by title, author and relative paths`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val n1 = disc(1, book = "Lantern Road (2019)", album = "Lantern Road")
        val n2 = disc(2, book = "Lantern Road (2019)", album = "Lantern Road")
        val library = lib(n1 + n2)
        val book = library.only()
        val read = state(mNoIds(piece(c1, at = c1[2], ms = 600_000, played = 10)), mNoIds(piece(c2, at = c2[1], ms = 300_000, played = 20))).read(library)
        assertRead(read, on(book, n2[1], 300_000))
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `M9 two folders matching the same title, author and relative paths refuse the move`() {
        val c1 = disc(1)
        val a = disc(1, book = "Lantern Road (2019)", album = "Lantern Road")
        val b = disc(1, book = "Lantern Road (copy)", album = "Lantern Road").map { it.copy(ref = it.ref.copy(mediaStoreId = it.ref.mediaStoreId!! + 50_000)) }
        val library = lib(a + b)
        val st = state(mNoIds(piece(c1, at = c1[2], ms = 600_000, played = 20)))
        assertEquals(2, library.books.size)
        library.books.forEach { book ->
            val read = st.read(library, book)
            assertRead(read, BookPlace())
            assertNull(read.playedAt)
        }
    }

    @Test
    fun `M9 with one file of the set not found the set does not follow`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val n1 = disc(1, book = "Lantern Road (2019)", album = "Lantern Road")
        val n2 = disc(2, book = "Lantern Road (2019)", album = "Lantern Road")
        val library = lib(n1 + n2 - n2[3])
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 10), piece(c2, at = c2[1], ms = 300_000, played = 20)).read(library)
        assertRead(read, BookPlace())
        assertNull(read.playedAt)
    }

    @Test
    fun `M9 a move settled on launch carries the state and stamps no writtenAt`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val n1 = disc(1, book = "Lantern Road (2019)", album = "Lantern Road")
        val n2 = disc(2, book = "Lantern Road (2019)", album = "Lantern Road")
        val library = lib(n1 + n2)
        val settled = state(piece(c1, at = c1[2], ms = 600_000, played = 10), piece(c2, at = c2[1], ms = 300_000, played = 20, speed = 1.5f)).settled(library)
        assertEquals((n1 + n2).map { it.path }.toSet(), settled.books.values.flatMap { it.parts }.toSet())
        assertEquals(emptyList<Long>(), settled.books.values.mapNotNull { it.writtenAt })
        val read = settled.read(library)
        assertRead(read, on(library.only(), n2[1], 300_000))
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
        assertEquals(settled, settled.settled(library))
    }

    @Test
    fun `M9 a carried path whose file moved with the book follows it to the new path`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val full = lib(c1 + c2)
        val before = lib(c1 + c2 - c2[3])
        val written = state(piece(c1, finished = true, played = 10), piece(c2, at = c2[3], ms = 300_000, played = 20))
            .withSpeed(full.only(), Speed(1.25f), now = 50, library = full)
            .withSpeed(before.only(), Speed(1.5f), now = 100, library = before)
        val merged = written.books.getValue(before.only().id)
        assertEquals(setOf(c2[3].path), merged.carried)
        assertEquals(c2[3].path, merged.partPath)
        val n1 = disc(1, book = "Lantern Road (2019)", album = "Lantern Road")
        val n2 = disc(2, book = "Lantern Road (2019)", album = "Lantern Road")
        val after = lib(n1 + n2)
        val read = written.read(after)
        assertRead(read, on(after.only(), n2[3], 300_000), kind = PlaceKind.DIRECT)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
        assertEquals((n1 + n2).map { it.path }, written.settled(after).books.values.single().parts)
    }

    @Test
    fun `M10 a carried path never blocks a later move of the whole book`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val full = lib(c1 + c2)
        val before = lib(c1 + c2 - c2[3])
        val written = state(piece(c1, at = c1[2], ms = 600_000, played = 10), piece(c2, at = c2[1], ms = 300_000, played = 20))
            .withSpeed(full.only(), Speed(1.25f), now = 50, library = full)
            .withSpeed(before.only(), Speed(1.5f), now = 100, library = before)
        assertTrue(c2[3].path in written.books.getValue(before.only().id).carried)
        val n1 = disc(1, book = "Lantern Road (2019)", album = "Lantern Road")
        val n2 = disc(2, book = "Lantern Road (2019)", album = "Lantern Road")
        val after = lib(n1 + n2 - n2[3])
        val read = written.read(after)
        assertRead(read, on(after.only(), n2[1], 300_000))
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `M11 a book folder moved to the card and back follows each way while the card is mounted and its files are gone from the disk`() {
        val other = song("Music/Harbour Glass/Lantern.mp3", id = 9)
        val home = (1..2).map { song("Audiobooks/Tin Roof/0$it.mp3", album = "Tin Roof", id = it.toLong(), durationMs = 1_800_000) }
        val card = home.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), 10L + i)) }
        val back = home.mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 20L + i)) }
        val (first, there, again) = listOf(home, card, back).map { files ->
            Library.of(files + other, Settings(), volumes = setOf("/storage/emulated/0", "/storage/AAAA-1111"), onDisk = { path -> (files + other).any { it.path == path } })
        }
        val moved = BookState().withPlace(first.only(), BookPlace(1, 60_000), 10, first, PlaceWrite.HEARD).settled(there)
        assertRead(moved.read(there), BookPlace(1, 60_000), kind = PlaceKind.DIRECT)
        assertRead(moved.settled(again).read(again), BookPlace(1, 60_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `M12 a restore finds disc files alike by name under a new top folder by their whole path below the storage root`() {
        val steps = (1..2).map { song("Audiobooks/Harbour Steps/Disc $it/01.mp3", album = "Harbour Steps", track = 1, disc = it, id = it.toLong(), durationMs = 1_800_000) }
        val old = lib(steps)
        val stored = state(*steps.map { piece(listOf(it), played = 10, finished = true) }.toTypedArray()).settled(old)
        val moved = steps.mapIndexed { i, it -> it.copy(ref = SongRef(it.path.replace("/Audiobooks/", "/Spoken/Audiobooks/"), 100L + i), folder = "Spoken/" + it.folder) }
        val stores = MemoryStores()
        runBlocking { RestorePlan(BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(books = stored), old.all)), moved).apply(setOf(Section.BOOKS), stores, newId = { "u" }) }
        val new = lib(moved)
        assertEquals(true to 10L, stores.books.settled(new).read(new).let { it.finished to it.playedAt })
        val twice = moved + moved.map { it.copy(ref = SongRef(it.path.replace("/Spoken/", "/Copy/Spoken/"), it.ref.mediaStoreId?.plus(10))) }
        val none = MemoryStores()
        runBlocking { RestorePlan(BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(books = stored), old.all)), twice).apply(setOf(Section.BOOKS), none, newId = { "u" }) }
        assertTrue(none.books.books.isEmpty())
    }

    @Test
    fun `M14 a file not listed is its twin at the same path on another volume, of the same size, at the same second`() {
        val phone = (1..3).map { song("Audiobooks/Tin Roof/0$it.mp3", album = "Tin Roof", id = it.toLong(), durationMs = 1_800_000).copy(sizeBytes = 3_000L + it) }
        val card = phone.map { it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), 10 + it.ref.mediaStoreId!!)) }
        val written = lib(card).let { BookState().withPlace(it.only(), BookPlace(1, 90_000), 1, it, PlaceWrite.HEARD) }
        val copy = lib(phone)
        assertRead(written.settled(copy).read(copy), BookPlace(1, 90_000), kind = PlaceKind.DIRECT)
        assertEquals(written.books, written.settled(copy).books)
        val other = lib(phone.map { it.copy(sizeBytes = it.sizeBytes + 500) })
        assertRead(written.settled(other).read(other), BookPlace())
    }

    @Test
    fun `M13 a restored written entry with none of its files here goes along the one move its book's other songs show`() {
        val old = (1..4).map { song("Audiobooks/Glass Tide/b0$it.mp3", title = "Glass Tide B$it", album = "Glass Tide B", id = 30L + it) } + song("Audiobooks/Lantern Keeper.m4b", id = 40)
        val card = old.map { it.copy(ref = SongRef(it.path.replace("/storage/emulated/0/", "/storage/BBBB-2222/"), it.ref.mediaStoreId)) }
        val listed = lib(listOf(card[1], card[4]))
        val stored = BookState().withPlace(listed.bookOf(card[4].path)!!, BookPlace(0, 60_000), 10, listed, PlaceWrite.HEARD).markFinished(listed.bookOf(card[1].path)!!, 11, listed)
        val phone = listOf(old[3], old[4]).mapIndexed { i, it -> it.copy(ref = SongRef(it.path, 50L + i)) }
        val stores = MemoryStores()
        runBlocking { RestorePlan(BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(books = stored), listed.all)), phone).apply(setOf(Section.BOOKS), stores, newId = { "u" }) }
        val new = lib(phone)
        assertEquals(true, stores.books.settled(new).readOf(new.bookOf(phone[0].path)!!, new).finished)
    }

    @Test
    fun `E1 nothing changed reads the place piece's own place`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val library = lib(c1 + c2)
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 10), piece(c2, at = c2[1], ms = 300_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), c2[1], 300_000), kind = PlaceKind.DIRECT)
        assertEquals(c2[1].path, read.partPath)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `E2 renamed in its folder with its id reads the renamed file at the same second`() {
        val c1 = disc(1)
        val renamed = eFile("CD1/02 Gate.mp3", 2, 1, 1002)
        val library = lib(c1 - c1[1] + renamed)
        val read = state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library)
        assertRead(read, on(library.only(), renamed, 600_000), kind = PlaceKind.DIRECT)
        assertEquals(renamed.path, read.partPath)
    }

    @Test
    fun `E2 renamed in its folder with its id reads the renamed file even when it sorts after the next own file`() {
        val c1 = disc(1)
        val renamed = eFile("CD1/02 Gate.mp3", 9, 1, 1002)
        val library = lib(c1 - c1[1] + renamed)
        val read = state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library)
        assertRead(read, on(library.only(), renamed, 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `E3 renamed with a new id sorting before the next own file stands in at the same second`() {
        val c1 = disc(1)
        val renamed = eFile("CD1/02 Gate.mp3", 2, 1, 9002)
        val library = lib(c1 - c1[1] + renamed)
        assertRead(state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library), on(library.only(), renamed, 600_000))
    }

    @Test
    fun `E3 renamed with a new id sorting after the next own file reads that own file at its start`() {
        val c1 = disc(1)
        val renamed = eFile("CD1/02 Gate.mp3", 9, 1, 9002)
        val library = lib(c1 - c1[1] + renamed)
        assertRead(state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library), on(library.only(), c1[2], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `E3 with several new files of its own disc the first in book order stands in`() {
        val c1 = disc(1)
        val a = eFile("CD1/02a.mp3", 2, 1, 9021)
        val b = eFile("CD1/02b.mp3", 2, 1, 9022)
        val library = lib(c1 - c1[1] + b + a)
        assertRead(state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library), on(library.only(), a, 600_000))
    }

    @Test
    fun `E3 a one-file disc renamed with a new id stands in before any set-aside`() {
        val c1 = disc(1)
        val c2 = disc(2, tracks = 1)
        val renamed = eFile("CD2/01 Gate.mp3", 1, 2, 9201)
        val library = lib(c1 + renamed)
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 10), piece(c2, at = c2[0], ms = 300_000, played = 20)).read(library)
        assertRead(read, on(library.only(), renamed, 300_000))
    }

    @Test
    fun `E4 replaced in place with a new id keeps its place`() {
        val c1 = disc(1)
        val replaced = eFile("CD1/02.mp3", 2, 1, 9002)
        val library = lib(c1 - c1[1] + replaced)
        assertRead(state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library), on(library.only(), replaced, 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `E5 moved to another disc folder with its id reads it there at the same second`() {
        val c1 = disc(1)
        val moved = eFile("CD3/02.mp3", 2, 3, 1002)
        val library = lib(c1 - c1[1] + disc(2) + moved)
        assertRead(state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library), on(library.only(), moved, 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `E6 moved to another disc folder with a new id is not found and reads by rule N`() {
        val c1 = disc(1)
        val moved = eFile("CD3/02.mp3", 2, 3, 9002)
        val library = lib(c1 - c1[1] + disc(2) + moved)
        assertRead(state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library), on(library.only(), c1[2], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `E7 moved up into the book folder with its id reads it at the same second`() {
        val c1 = disc(1)
        val up = eFile("02.mp3", 2, null, 1002)
        val library = lib(c1 - c1[1] + up + disc(2))
        assertRead(state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library), on(library.only(), up, 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `E8 moved up with a new id, the only free file, reads it at the same second`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val up = eFile("02.mp3", 2, null, 9002)
        val library = lib(c1 - c1[1] + up + c2)
        val read = state(piece(c1, at = c1[1], ms = 600_000, played = 20), piece(c2)).read(library)
        assertRead(read, on(library.only(), up, 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `E9 moved up with a new id beside a disc never played is not found and reads by rule N`() {
        val c1 = disc(1)
        val up = eFile("02.mp3", 2, null, 9002)
        val library = lib(c1 - c1[1] + up + disc(2))
        assertRead(state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library), on(library.only(), c1[2], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `E9 the last disc's last file moved up with a new id beside a disc never played goes by rule B to the first unheard file, the moved one`() {
        val c2 = disc(2)
        val up = eFile("04.mp3", 4, null, 9204)
        val library = lib(disc(1) + c2 - c2[3] + up)
        assertRead(state(piece(c2, at = c2[3], ms = 600_000, played = 20)).read(library), on(library.only(), up, 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `E10 deleted with an own file left in its disc reads that file at its start`() {
        val c1 = disc(1)
        val library = lib(c1 - c1[1] + disc(2))
        assertRead(state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library), on(library.only(), c1[2], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `E10 deleted with a free file of its disc before the next own file takes that file at the same second`() {
        val c1 = disc(1)
        val fresh = eFile("CD1/02x.mp3", 2, 1, 9002)
        val library = lib(c1 - c1[1] + fresh)
        assertRead(state(piece(c1, at = c1[1], ms = 600_000, played = 20)).read(library), on(library.only(), fresh, 600_000))
    }

    @Test
    fun `E11 the last disc's tracks from the place on deleted shows the end of the last track left, display only`() {
        val c1 = disc(1, tracks = 6)
        val library = lib(c1.take(4))
        val read = state(piece(c1, at = c1[4], ms = 600_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), c1[3], 1_800_000), kind = PlaceKind.END_SHOWN)
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `E11 the rest of its disc deleted goes on to the next disc's first uncovered file`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val library = lib(c1.take(2) + c2)
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 20)).read(library)
        assertRead(read, on(library.only(), c2[0], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `E12 deleted with a twin in another disc folder never takes the twin`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val twin = eFile("CD3/04.mp3", 4, 3, 9304)
        val library = lib(c1 - c1[3] + c2 + twin)
        val read = state(piece(c1, at = c1[3], ms = 600_000, played = 20), piece(c2)).read(library)
        assertRead(read, on(library.only(), c2[0], 0))
    }

    @Test
    fun `E12 the last disc's kept file deleted with its twin in a new disc folder after it goes on by rule B to the twin's start`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val twin = eFile("CD3/04.mp3", 4, 3, 9304)
        val library = lib(c1 + c2 - c2[3] + twin)
        val read = state(piece(c1, at = c1[1], ms = 120_000, played = 10), piece(c2, at = c2[3], ms = 600_000, played = 20)).read(library)
        assertRead(read, on(library.only(), twin, 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `E13 deleted with a file of its name and size in the book folder, the only free file, takes it at the same second`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val copy = eFile("04.mp3", 4, null, 9004)
        val library = lib(c1 - c1[3] + copy + c2)
        val read = state(piece(c1, at = c1[3], ms = 600_000, played = 20), piece(c2)).read(library)
        assertRead(read, on(library.only(), copy, 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `E14 a kept file retagged into another book reads as gone here and at its place there`() {
        val c1 = disc(1)
        val retagged = c1[2].copy(album = "Other Tale")
        val library = lib(c1 - c1[2] + retagged + disc(2))
        val book = eLantern(library)
        val other = library.books.single { it.id != book.id }
        val st = state(piece(c1, at = c1[2], ms = 600_000, played = 20))
        assertRead(st.read(library, book), on(book, c1[3], 0), kind = PlaceKind.FALLBACK)
        assertRead(st.read(library, other), on(other, retagged, 600_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `E14 no new file here is taken as the kept file renamed when it went to another book`() {
        val c1 = disc(1)
        val retagged = c1[2].copy(album = "Other Tale")
        val fresh = eFile("CD1/03x.mp3", 3, 1, 9033)
        val library = lib(c1 - c1[2] + retagged + fresh + disc(2))
        val book = eLantern(library)
        assertRead(state(piece(c1, at = c1[2], ms = 600_000, played = 20)).read(library, book), on(book, c1[3], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `E15 the place piece's disc deleted resumes an older unfinished piece at its own place`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val library = lib(c1)
        val read = state(piece(c1, at = c1[2], ms = 600_000, played = 10), piece(c2, at = c2[1], ms = 300_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), c1[2], 600_000))
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `E15 the last disc deleted beside a finished disc shows the end of that disc's last file, unfinished`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val library = lib(c1)
        val read = state(piece(c1, finished = true, played = 10), piece(c2, at = c2[1], ms = 300_000, played = 20)).read(library)
        assertRead(read, on(library.only(), c1[3], 1_800_000), kind = PlaceKind.END_SHOWN)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `E16 the place piece's last file deleted resumes CD1 at its own place on track 5`() {
        val c1 = disc(1, tracks = 6)
        val c2 = disc(2)
        val library = lib(c1 + c2.take(3))
        val read = state(piece(c1, at = c1[4], ms = 900_000, played = 10, speed = 1.25f), piece(c2, at = c2[3], ms = 300_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), c1[4], 900_000))
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `E16 all of the place piece's disc deleted resumes CD1 at its own place on track 5`() {
        val c1 = disc(1, tracks = 6)
        val c2 = disc(2)
        val library = lib(c1)
        val read = state(piece(c1, at = c1[4], ms = 900_000, played = 10, speed = 1.25f), piece(c2, at = c2[3], ms = 300_000, played = 20, speed = 1.5f)).read(library)
        assertRead(read, on(library.only(), c1[4], 900_000))
        assertEquals(Speed(1.5f), read.speed)
        assertEquals(20L, read.playedAt)
    }

    @Test
    fun `E17 both discs' last tracks deleted shows the end of CD2's last remaining file, never recursing`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val library = lib(c1.take(3) + c2.take(3))
        val read = state(piece(c1, at = c1[3], ms = 600_000, played = 10), piece(c2, at = c2[3], ms = 300_000, played = 20)).read(library)
        assertRead(read, on(library.only(), c2[2], 1_800_000), kind = PlaceKind.END_SHOWN)
    }

    @Test
    fun `E18 CD3 deleted resumes CD2's own place before the never played CD1`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val c3 = disc(3)
        val library = lib(c1 + c2)
        val read = state(piece(c2, at = c2[2], ms = 600_000, played = 10), piece(c3, at = c3[1], ms = 300_000, played = 20)).read(library)
        assertRead(read, on(library.only(), c2[2], 600_000))
    }

    @Test
    fun `E19 CD2 deleted goes on to the never played CD3 before CD1's own place`() {
        val c1 = disc(1, tracks = 6)
        val c2 = disc(2)
        val c3 = disc(3)
        val library = lib(c1 + c3)
        val read = state(piece(c1, at = c1[4], ms = 900_000, played = 10), piece(c2, at = c2[1], ms = 300_000, played = 20)).read(library)
        assertRead(read, on(library.only(), c3[0], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `E20 CD1's last file deleted goes on to the never played CD2, not CD3's place`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val c3 = disc(3)
        val library = lib(c1.take(3) + c2 + c3)
        val read = state(piece(c1, at = c1[3], ms = 600_000, played = 20), piece(c3, at = c3[1], ms = 300_000, played = 10)).read(library)
        assertRead(read, on(library.only(), c2[0], 0), kind = PlaceKind.FALLBACK)
    }

    @Test
    fun `E21 the last disc deleted with no readable piece left goes back to the never played CD1`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val c3 = disc(3)
        val library = lib(c1 + c2)
        val read = state(piece(c2, finished = true, played = 5), piece(c3, at = c3[1], ms = 300_000, played = 20)).read(library)
        assertRead(read, on(library.only(), c1[0], 0), kind = PlaceKind.FALLBACK)
    }

    // Code council r1

    @Test
    fun `M8 a gone kept file past the 500th never puts the place back on the files before it`() {
        val c1 = disc(1, tracks = 502)
        val full = lib(c1)
        val written = BookState().withPlace(full.only(), on(full.only(), c1[500], 600_000), now = 20, library = full, write = PlaceWrite.HEARD)
        val library = lib(c1 - c1[500])
        // Rule N: passed means the stored files up to and including the kept one, so every file before track 501.
        assertEquals(on(library.only(), c1[501]).partIndex, written.read(library).place.partIndex)
    }

    @Test
    fun `M8 a gone kept file past the 500th in a later disc gets no stand-in on that disc's first tracks`() {
        val discs = (1..40).map { disc(it, tracks = 14) }
        val cd38 = discs[37]
        val full = lib(discs.flatten())
        val written = BookState().withPlace(full.only(), on(full.only(), cd38[4], 600_000), now = 20, library = full, write = PlaceWrite.HEARD)
        val library = lib(discs.flatten() - cd38[4])
        val read = written.read(library)
        assertTrue("rule N past CD38 track 5, read ${read.place} ${read.kind}", read.place.partIndex > on(library.only(), cd38[3]).partIndex)
    }

    @Test
    fun `M8 a superseded entry's kept file past the 500th has heard every file before it`() {
        val c1 = disc(1, tracks = 2)
        val c2 = disc(2, tracks = 502)
        val library = lib(c1 - c1[1] + c2)
        val book = library.only()
        val cd2 = piece(c2.take(500), played = 10).let { (key, entry) -> key to entry.copy(place = BookPlace(501, 300_000), partPath = c2[501].path) }
        val merged = book.id to BookEntry(book.id, "Lantern Road", "Kit Calloway", c1.map { it.path }, BookPlace(1, 60_000), c1[1].path, lastPlayedAt = 20, writtenAt = 20, supersedes = setOf(cd2.first))
        // Rule B clause 1 from CD1: CD2's files before its kept one are heard wholly (Words), so its kept file at its second.
        assertRead(state(merged, cd2).read(library), on(book, c2[501], 300_000))
    }

    @Test
    fun `M6 a flat folder's entry whose files moved by id into a CD1 folder and were retagged is one piece, and a write keeps its place`() {
        val old = (1..4).map { song("Audiobooks/Saga/%02d.mp3".format(it), album = "Saga Old", track = it, id = 500L + it, durationMs = 1_800_000) }
        val now = (1..4).map { song("Audiobooks/Saga/CD1/%02d.mp3".format(it), album = "Saga", track = it, disc = 1, id = 500L + it, durationMs = 1_800_000) }
        val library = lib(now)
        val book = library.only()
        val st = state(piece(old, at = old[2], ms = 600_000, played = 20))
        assertRead(st.read(library), on(book, now[2], 600_000))
        assertRead(st.withSpeed(book, Speed(1.5f), now = 50, library = library).read(library), on(book, now[2], 600_000))
    }

    @Test
    fun `M9 a partial scan that lists a second copy before the original never moves a 4_6_0 entry onto the copy`() {
        val c1 = disc(1)
        val copy = disc(1, book = "Lantern Road (copy)", album = "Lantern Road").map { it.copy(ref = it.ref.copy(mediaStoreId = it.ref.mediaStoreId!! + 50_000)) }
        val full = lib(c1 + copy)
        val settled = state(mNoIds(piece(c1, at = c1[2], ms = 600_000, played = 20))).settled(lib(copy)).settled(full)
        // X5: once the scan lists the original again, its files read directly.
        assertRead(settled.read(full, eLantern(full)), on(eLantern(full), c1[2], 600_000))
    }

    @Test
    fun `M10 settle moves a carried path found in a moved set with the rest of the set`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val c3 = disc(3)
        val full = lib(c1 + c2)
        val before = lib(c1 + c2 - c2[3])
        val written = state(piece(c1, finished = true, played = 10), piece(c2, at = c2[3], ms = 300_000, played = 20), piece(c3, played = 5))
            .withSpeed(full.only(), Speed(1.25f), now = 50, library = full)
            .withSpeed(before.only(), Speed(1.5f), now = 100, library = before)
        assertEquals(setOf(c2[3].path), written.books.getValue(before.only().id).carried)
        val moved = (1..3).flatMap { disc(it, book = "Lantern Road (2019)", album = "Lantern Road") }
        assertEquals(moved.map { it.path }.toSet(), written.settled(lib(moved)).books.values.flatMap { it.parts }.toSet())
    }

    @Test
    fun `M4 a write carrying a 4_6_0 path with no size keeps the other files' sizes, so a file moved up out of its disc is still found`() {
        val c1 = disc(1)
        val c2 = disc(2)
        val gone = lib(c1 + c2 - c2[2])
        val played = state(piece(c1, played = 10), mNoIds(piece(c2, at = c2[2], ms = 300_000, played = 20)))
            .withSpeed(gone.only(), Speed(1.5f), now = 50, library = gone)
            .withPlace(gone.only(), on(gone.only(), c1[1], 300_000), now = 100, library = gone, write = PlaceWrite.HEARD)
            .settled(gone)
        val up = eFile("02.mp3", 2, null, 9002)
        val library = lib(c1 - c1[1] + up + c2 - c2[2])
        assertRead(played.read(library), on(library.only(), up, 300_000), kind = PlaceKind.DIRECT)
    }

    @Test
    fun `R1 a finished disc set aside keeps the card off Not started`() {
        val library = lib(disc(1))
        // R1: Not started only with no piece finished; H3: Not started only by R1. CD2 is a finished piece, set aside (D1).
        val status = bookStatus(library.only(), state(piece(disc(2), finished = true, played = 20)), library)
        assertTrue("card: $status", status is BookStatus.Listening)
    }
}
