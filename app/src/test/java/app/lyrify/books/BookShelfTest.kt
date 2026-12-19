package app.lyrify.books

import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.player.Speed
import app.lyrify.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Books tab and the player show of a book: its card, the Continue row, the chapter playing. Made-up names only. */
class BookShelfTest {
    private val parts = listOf("1", "2", "3").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", durationMs = 1_200_000) }
    private val folder = booksOf(parts, BookMarks()).single()
    private val single = booksOf(listOf(song("Audiobooks/Lantern Keeper.m4b", title = "Lantern Keeper", durationMs = 7_800_000)), BookMarks()).single()
    private val chapters = listOf(Chapter(0, 600_000, "One"), Chapter(600_000, 3_000_000, "Two"), Chapter(3_000_000, 7_800_000, "Three"))
    private val library = Library.of(parts + single.parts, Settings())
    private val read = BookState().withChapters(single, chaptersStamp(single.parts.single()), chapters, library)

    @Test
    fun `a card says Not started, where it is with the time left at its speed, or Finished`() {
        assertEquals(BookStatus.NotStarted(3_600_000), bookStatus(folder, BookState(), library))
        val listening = BookState().withPlace(folder, BookPlace(1, 600_000), now = 1, library = library, write = PlaceWrite.HEARD)
        assertEquals(BookStatus.Listening(2, 3, 1_800_000, 0.5f), bookStatus(folder, listening, library))
        assertEquals(BookStatus.Listening(2, 3, 1_200_000, 0.5f), bookStatus(folder, listening.withSpeed(folder, Speed(1.5f), 0, library), library))
        assertEquals(BookStatus.Finished, bookStatus(folder, listening.finished(folder, now = 2, library = library), library))
        // A single file without chapters: the time left only.
        val plain = booksOf(listOf(song("Audiobooks/Quiet Orchard.m4b", durationMs = 1_000_000)), BookMarks()).single()
        val alone = Library.of(plain.parts, Settings())
        assertEquals(BookStatus.Listening(null, 0, 750_000, 0.25f), bookStatus(plain, BookState().withPlace(plain, BookPlace(0, 250_000), now = 1, library = alone, write = PlaceWrite.HEARD), alone))
        // Chapters read, not played: still not started.
        assertEquals(BookStatus.NotStarted(7_800_000), bookStatus(single, read, library))
    }

    @Test
    fun `Continue is the book played last that is not finished, and played books come first, the latest first`() {
        val other = booksOf(listOf(song("Audiobooks/Quiet Orchard.m4b", title = "Quiet Orchard")), BookMarks()).single()
        val books = listOf(folder, single, other)
        val shelf = Library.of(parts + single.parts + other.parts, Settings())
        assertNull(continueBook(books, BookState(), shelf))
        val state = BookState().withPlace(single, BookPlace(0, 1_000), now = 5, library = library, write = PlaceWrite.HEARD).withPlace(folder, BookPlace(0, 1_000), now = 9, library = library, write = PlaceWrite.HEARD)
        assertEquals(folder, continueBook(books, state, shelf))
        assertEquals(single, continueBook(books, state.finished(folder, now = 10, library = library), shelf))
        assertEquals(listOf(folder, single, other), booksInOrder(books, state, shelf))
        assertEquals(listOf(single, folder, other), booksInOrder(books, state.withPlace(single, BookPlace(0, 2_000), now = 11, library = library, write = PlaceWrite.HEARD), shelf))
    }

    // Council r7 (J25): of books played at the same time, Continue is one with a place in it, not one at its start.
    @Test
    fun `Continue at a tie of played times takes the book with a place, the 4_6_0 split Audiobooks book's tales`() {
        val library = Library.of(Books460.library, Settings())
        val state = BooksJson.decode(Books460.json)!!.settled(library)
        val orchard = library.bookOf(Books460.orchard.path)!!
        val tales = library.bookOf(Books460.tales.path)!!
        assertEquals(state.entryOf(orchard, library)?.lastPlayedAt, state.entryOf(tales, library)?.lastPlayedAt)
        // TEST CHANGED: S1, E14, R8 (r15): orchard's half reads at its end (rule B clause 3, END_SHOWN), so tales, with a playable place, wins the tie.
        assertEquals(tales, continueBook(listOf(orchard, tales), state, library))
        assertEquals(BookPlace(0, 900_000), state.placeOf(tales, library))
    }

    @Test
    fun `the player's chapter, ticks and jumps in a single file`() {
        val now = bookNow(single, 0, 700_000, read, library)
        assertEquals(1, now.chapter)
        assertEquals(700_000L, now.bookMs)
        assertEquals(listOf(600_000f / 7_800_000, 3_000_000f / 7_800_000), chapterTicks(now, 7_800_000))
        assertEquals(BookPlace(0, 3_000_000), chapterPlace(now, 2))
        assertEquals(2, nextChapter(now))
        // More than 3 s in: back to the start of this chapter; within 3 s: the one before.
        assertEquals(1, previousChapter(now))
        assertEquals(0, previousChapter(bookNow(single, 0, 601_000, read, library)))
        assertEquals(0, previousChapter(bookNow(single, 0, 1_000, read, library)))
        assertNull(nextChapter(bookNow(single, 0, 4_000_000, read, library)))
    }

    @Test
    fun `a folder book's chapters are its parts, with no ticks, and a jump goes to a part`() {
        val now = bookNow(folder, 1, 30_000, BookState(), library)
        assertEquals(1, now.chapter)
        assertEquals(1_230_000L, now.bookMs)
        assertEquals(emptyList<Float>(), chapterTicks(now, 1_200_000))
        assertEquals(BookPlace(2, 0), chapterPlace(now, 2))
        assertEquals(1, previousChapter(now))
        // Without chapters nothing jumps.
        val orchard = Library.of(listOf(song("Audiobooks/Quiet Orchard.m4b")), Settings())
        val plain = bookNow(orchard.books.single(), 0, 5_000, BookState(), orchard)
        assertEquals(-1, plain.chapter)
        assertNull(previousChapter(plain))
        assertNull(nextChapter(plain))
        assertEquals(emptyList<Float>(), chapterTicks(plain, 200_000))
    }

    // Hub perf check: the Books tab reads every card's status, each in the full library, with entries of books moved away.
    @Test
    fun `every card's status at 1,000 books of 20 parts, with 50 entries away, reads in under a second`() {
        val songs = (1..1000).flatMap { n -> (1..20).map { i -> song("Audiobooks/Book $n/${"%02d".format(i)}.mp3", album = "Book $n", durationMs = 600_000, track = i) } }
        val library = Library.of(songs, Settings())
        val own = library.books.associate { book -> book.id to BookEntry(book.id, book.title, parts = book.parts.map { it.path }, place = BookPlace(3, 1_000), partPath = book.parts[3].path, lastPlayedAt = 1) }
        val away = (1..50).associate { n ->
            val dir = songs.first().path.substringBefore("Audiobooks/") + "Audiobooks/Old $n"
            folderBookId(dir, "Book $n") to BookEntry(folderBookId(dir, "Book $n"), "Book $n", parts = (1..20).map { "$dir/${"%02d".format(it)}.mp3" }, place = BookPlace(5, 2_000), partPath = "$dir/06.mp3", lastPlayedAt = 2)
        }
        val state = BookState(own + away)
        // Warmed on a copy: the timed pass starts with nothing read, as after each write.
        state.copy().let { warm -> library.books.forEach { bookStatus(it, warm, library) } }
        val started = System.nanoTime()
        library.books.forEach { bookStatus(it, state, library) }
        val ms = (System.nanoTime() - started) / 1_000_000
        println("books: every card's status at 1,000 books of 20 parts, 50 away, on the JVM: $ms ms")
        assertTrue("$ms ms", ms < 1_000)
    }
}
