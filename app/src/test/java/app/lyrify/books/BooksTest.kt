package app.lyrify.books

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** What makes a book, how books group, their chapters and where a listener is in one. Made-up names only. */
class BooksTest {
    private val tale = song("Audiobooks/Lantern Keeper/Lantern Keeper.mp3", album = "Lantern Keeper", durationMs = 3_600_000)

    // What makes a song a book

    @Test
    fun `each strong signal alone makes a book`() {
        assertTrue(autoBook(song("Music/Rips/Quiet Orchard.mp3", isAudiobook = true)))
        assertTrue(autoBook(song("Audiobooks/Quiet Orchard.mp3")))
        assertTrue(autoBook(song("Music/Quiet Orchard.m4b")))
        assertTrue(autoBook(song("Music/Quiet Orchard.M4B")))
        listOf("Audiobook", " audiobooks ", "Audio Book", "SPOKEN WORD").forEach { genre ->
            assertTrue(genre, autoBook(song("Music/Quiet Orchard.mp3", genre = genre)))
        }
    }

    @Test
    fun `plain music, podcasts and long files are not books by themselves`() {
        assertFalse(autoBook(song("Music/Harbour Glass/01 Paper Lantern.mp3", genre = "Folk")))
        assertFalse(autoBook(song("Music/Live/Tin Roof Set.mp3", durationMs = 3 * 3_600_000)))
        assertFalse(autoBook(song("Podcasts/Glass Talk/Episode 4.mp3")))
        assertFalse(autoBook(song("Music/Quiet Orchard.m4a")))
        assertFalse(autoBook(song("Music/Audiobooks Mix/Paper Lantern.mp3")))
    }

    @Test
    fun `an Audiobooks folder counts at any depth and in any case`() {
        assertTrue(inAudiobooksFolder("Audiobooks/"))
        assertTrue(inAudiobooksFolder("Music/audiobooks/Lantern Keeper/"))
        assertTrue(inAudiobooksFolder("AUDIOBOOKS"))
        assertFalse(inAudiobooksFolder("Music/Audiobook/"))
        assertFalse(inAudiobooksFolder(""))
    }

    @Test
    fun `the user's own mark wins over the folder's, both ways`() {
        val file = song("Music/Rips/Quiet Orchard.mp3")
        assertEquals(null, userMark(file, BookMarks()))
        assertEquals(true, userMark(file, BookMarks(folders = setOf("Music/Rips"))))
        assertEquals(false, userMark(file, BookMarks(folders = setOf("Music/Rips"), notSongs = setOf(file.path))))
        assertEquals(true, userMark(file, BookMarks(songs = setOf(file.path), notFolders = setOf("Music/Rips"))))
        assertEquals(false, userMark(file, BookMarks(notFolders = setOf("Music/Rips"))))
    }

    // Books from the library's songs

    @Test
    fun `a single file with a signal is a book of its own, titled by its title tag`() {
        val books = booksOf(listOf(tale, song("Music/Harbour Glass/01 Paper Lantern.mp3", album = "Harbour Glass")), BookMarks())
        val book = books.single()
        assertEquals(BookKind.SINGLE, book.kind)
        // Named by its folder and album, as it would be with more parts: its id holds when one is added beside it.
        assertEquals(folderBookId(VOLUME + "Audiobooks/Lantern Keeper", "Lantern Keeper"), book.id)
        assertEquals(listOf(tale), book.parts)
        assertEquals("Lantern Keeper", book.title)
        assertEquals(3_600_000L, book.durationMs)
    }

    /** PF10 review: the id was "<folder>/|<album>", which a file named "|<album>" or a folder named "|..." could have too. */
    @Test
    fun `a folder book's id is never a file's path nor another folder's book's, and a file listed twice is one book`() {
        val road = (1..2).map { song("Audiobooks/Lantern Road/0$it.mp3", album = "Harbour") }
        val marked = song("Audiobooks/Lantern Road/|Harbour")
        val nested = (1..2).map { song("Audiobooks/A/0$it.mp3", album = "B/|C") } + (1..2).map { song("Audiobooks/A/|B/0$it.mp3", album = "C") }
        val songs = road + marked + nested

        val books = booksOf(songs, BookMarks(songs = setOf(marked.path)))

        assertEquals(4, books.size)
        assertEquals(4, books.map { it.id }.toSet().size)
        assertTrue(books.filter { it.parts.size > 1 }.none { book -> songs.any { it.path == book.id } })
        val keeper = song("Audiobooks/Lantern Keeper.m4b")
        assertEquals(listOf(keeper.path), booksOf(listOf(keeper, keeper), BookMarks()).map { it.id })
    }

    @Test
    fun `a folder of parts with one album makes one folder book in natural order`() {
        val parts = listOf("10", "2", "1").map { n -> song("Audiobooks/Folder Book/$n.mp3", title = n, artist = "Ada Quill", album = "Folder Book", durationMs = 60_000) }
        val book = booksOf(parts, BookMarks()).single()
        assertEquals(BookKind.FOLDER, book.kind)
        assertEquals(folderBookId(VOLUME + "Audiobooks/Folder Book", "Folder Book"), book.id)
        assertEquals(listOf("1.mp3", "2.mp3", "10.mp3"), book.parts.map { it.fileName })
        assertEquals("Folder Book", book.title)
        assertEquals("Ada Quill", book.author)
        assertEquals("Audiobooks/Folder Book", book.folder)
        assertEquals(180_000L, book.durationMs)
        assertEquals(120_000L, book.partStartMs(2))
    }

    @Test
    fun `track numbers order a folder book when every part has one, the disc first`() {
        val parts = listOf(
            song("Audiobooks/Folder Book/a.mp3", album = "Folder Book", track = 2, disc = 1),
            song("Audiobooks/Folder Book/b.mp3", album = "Folder Book", track = 1, disc = 2),
            song("Audiobooks/Folder Book/c.mp3", album = "Folder Book", track = 1, disc = 1),
        )
        assertEquals(listOf("c.mp3", "a.mp3", "b.mp3"), partOrder(parts).map { it.fileName })
        // One part without a number comes after them (books audit B8).
        assertEquals(listOf("c.mp3", "a.mp3", "b.mp3", "d.mp3"), partOrder(parts + song("Audiobooks/Folder Book/d.mp3", album = "Folder Book")).map { it.fileName })
    }

    @Test
    fun `natural order compares numbers by value, the rest without case`() {
        assertTrue(naturalCompare("2.mp3", "10.mp3") < 0)
        assertTrue(naturalCompare("Part 9", "part 10") < 0)
        assertTrue(naturalCompare("01 Wolf", "1 Wolf") != 0)
        assertEquals(0, naturalCompare("Part 2", "Part 2"))
        assertTrue(naturalCompare("a", "B") < 0)
    }

    @Test
    fun `a folder book without an album tag is named by its folder`() {
        val parts = listOf("1", "2").map { song("Audiobooks/Folder Book/$it.mp3", album = null) }
        assertEquals("Folder Book", booksOf(parts, BookMarks()).single().title)
    }

    @Test
    fun `mixed albums in one folder do not group, one file alone does not group`() {
        val parts = listOf(
            song("Audiobooks/Shelf/1.mp3", album = "Lantern Keeper"),
            song("Audiobooks/Shelf/2.mp3", album = "Lantern Keeper"),
            song("Audiobooks/Shelf/3.mp3", album = "Quiet Orchard"),
        )
        val books = booksOf(parts, BookMarks()).associateBy { it.title }
        assertEquals(BookKind.FOLDER, books.getValue("Lantern Keeper").kind)
        assertEquals(2, books.getValue("Lantern Keeper").parts.size)
        assertEquals(BookKind.SINGLE, books.getValue("3").kind)
    }

    @Test
    fun `an m4b is a book of its own unless it is one of two or more numbered parts of one album in its folder`() {
        // Books audit B5: numbered parts of one album join; a lone one keeps its path as its id.
        val parts = listOf("Part 1.m4b", "Part 2.m4b").map { song("Music/Shelf/$it", album = "Lantern Keeper") }
        assertEquals(listOf(BookKind.FOLDER), booksOf(parts, BookMarks()).map { it.kind })
        assertEquals(listOf(parts[0].path), booksOf(parts.take(1), BookMarks()).map { it.id })
        // No album, two albums, or no part number: each its own.
        val untagged = parts.map { it.copy(album = null) }
        val twoAlbums = listOf(parts[0], parts[1].copy(album = "Quiet Orchard"))
        val unnumbered = listOf("Lantern Keeper.m4b", "Quiet Orchard.m4b").map { song("Music/Shelf/$it", album = "Lantern Keeper") }
        listOf(untagged, twoAlbums, unnumbered).forEach { files ->
            assertEquals(files.toString(), files.map { it.path }.toSet(), booksOf(files, BookMarks()).map { it.id }.toSet())
        }
    }

    @Test
    fun `a folder and album is a book only when each of its files has a sign, so one spoken track never takes its album`() {
        val tagged = listOf("01", "02").map { song("Music/Rips/Lantern Keeper/$it.mp3", album = "Lantern Keeper", genre = "Audiobook") }
        assertEquals(2, booksOf(tagged, BookMarks()).single().parts.size)
        val album = (1..10).map { n -> song("Music/Harbour Glass/$n.mp3", album = "Harbour Glass", track = n, genre = if (n == 4) "Spoken Word" else "Folk") }
        assertTrue(booksOf(album, BookMarks()).isEmpty())
        val library = Library.of(album, Settings())
        assertEquals(album.map { it.path }, library.album(library.albums.single().key)!!.songs.map { it.path })
        // The user can still make it a book, or that one track alone.
        assertEquals(10, booksOf(album, BookMarks(folders = setOf("Music/Harbour Glass"))).single().parts.size)
        assertEquals(BookKind.SINGLE, booksOf(album, BookMarks(songs = setOf(album[3].path))).single().kind)
    }

    @Test
    fun `music without a signal is no book, until the user marks it`() {
        val parts = listOf("01", "02").map { song("Music/Rips/Lantern Keeper/$it.mp3", album = "Lantern Keeper") }
        assertTrue(booksOf(parts, BookMarks()).isEmpty())
        val folder = booksOf(parts, BookMarks(folders = setOf("Music/Rips/Lantern Keeper"))).single()
        assertEquals(BookKind.FOLDER, folder.kind)
        // A song marked alone is a book of its own and leaves its group.
        val single = booksOf(parts, BookMarks(songs = setOf(parts[0].path))).single()
        assertEquals(BookKind.SINGLE, single.kind)
        assertEquals(parts[0].path, single.id)
    }

    @Test
    fun `Not a book keeps a song or a folder music whatever the signals say`() {
        assertTrue(booksOf(listOf(tale), BookMarks(notSongs = setOf(tale.path))).isEmpty())
        assertTrue(booksOf(listOf(tale), BookMarks(notFolders = setOf("Audiobooks/Lantern Keeper"))).isEmpty())
        val parts = listOf("1", "2", "3").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book") }
        assertEquals(listOf("1.mp3", "3.mp3"), booksOf(parts, BookMarks(notSongs = setOf(parts[1].path))).single().parts.map { it.fileName })
    }

    @Test
    fun `books come by title`() {
        val books = booksOf(listOf(song("Audiobooks/b.m4b", title = "Quiet Orchard"), song("Audiobooks/a.m4b", title = "Lantern Keeper")), BookMarks())
        assertEquals(listOf("Lantern Keeper", "Quiet Orchard"), books.map { it.title })
    }

    // Chapters and places

    @Test
    fun `a folder book's chapters are its parts, titled by tag or by file name`() {
        val parts = listOf(
            song("Audiobooks/Folder Book/01 The Wolf.mp3", album = "Folder Book", durationMs = 60_000),
            song("Audiobooks/Folder Book/02.mp3", album = "Folder Book", durationMs = 30_000),
            song("Audiobooks/Folder Book/03.mp3", title = "Part Three", album = "Folder Book", durationMs = 45_000),
        )
        val book = booksOf(parts, BookMarks()).single()
        assertEquals(
            listOf(Chapter(0, 60_000, "The Wolf"), Chapter(60_000, 90_000, null), Chapter(90_000, 135_000, "Part Three")),
            partChapters(book),
        )
    }

    @Test
    fun `a place reads in the book's own time, within it`() {
        val parts = listOf("1", "2").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", durationMs = 60_000) }
        val book = booksOf(parts, BookMarks()).single()
        assertEquals(75_000L, bookMs(book, BookPlace(1, 15_000)))
        assertEquals(0L, bookMs(book, BookPlace(0, -5)))
        assertEquals(120_000L, bookMs(book, BookPlace(1, 90_000)))
        // A part index past the parts is the last part.
        assertEquals(70_000L, bookMs(book, BookPlace(7, 10_000)))
    }

    @Test
    fun `the chapter playing is the last one started`() {
        val chapters = listOf(Chapter(0, 4_000, "One"), Chapter(4_000, 8_000, "Two"), Chapter(8_000, 12_000, "Three"))
        assertEquals(0, chapterAt(chapters, 0))
        assertEquals(0, chapterAt(chapters, 3_999))
        assertEquals(1, chapterAt(chapters, 4_000))
        assertEquals(2, chapterAt(chapters, 50_000))
        assertEquals(-1, chapterAt(emptyList(), 1_000))
        assertEquals(-1, chapterAt(listOf(Chapter(2_000, 4_000, "Late")), 1_000))
    }

    @Test
    fun `time left is at the book's own speed and whole minutes round up`() {
        assertEquals(3_600_000L, leftMs(7_200_000, 3_600_000, 1f))
        assertEquals(2_400_000L, leftMs(7_200_000, 3_600_000, 1.5f))
        assertEquals(0L, leftMs(7_200_000, 9_000_000, 1f))
        assertEquals(2 to 10, hoursAndMinutes(7_800_000))
        assertEquals(0 to 1, hoursAndMinutes(30_000))
        assertEquals(0 to 0, hoursAndMinutes(0))
        assertEquals(9 to 4, hoursAndMinutes(32_640_000))
    }

    // Books audit, red until fixed

    // Books audit B4: disc folders of one book are one book, disc 1 then disc 2.
    @Test
    fun `a book in disc folders is one book, its discs in order`() {
        val cd1 = (1..2).map { song("Audiobooks/Lantern Road/CD1/0$it.mp3", album = "Lantern Road", track = it, disc = 1) }
        val cd2 = (1..2).map { song("Audiobooks/Lantern Road/CD2/0$it.mp3", album = "Lantern Road", track = it, disc = 2) }
        val books = booksOf(cd2 + cd1, BookMarks())
        assertEquals(1, books.size)
        assertEquals(cd1 + cd2, books.single().parts)
    }

    // Books audit B4: every way a disc folder is named, by its number; a folder named otherwise stays a book of its own.
    @Test
    fun `disc folders named CD 2, Disc 1, Disk 02, Part 1 or with Arabic-Indic digits are one book by disc number, named by its album`() {
        listOf(listOf("CD 2", "CD 10"), listOf("Disc 1", "Disc 2"), listOf("Disk 1", "Disk 02"), listOf("Part 1", "part 2"), listOf("CD ١", "CD ٢"), listOf("Disc_3", "Disc-۴")).forEach { discs ->
            val parts = discs.map { song("Audiobooks/Lantern Road/$it/Opening.mp3", album = "Lantern Road") }
            val books = booksOf(parts.reversed(), BookMarks())
            assertEquals(discs.toString(), listOf(parts), books.map { it.parts })
            assertEquals("Lantern Road", books.single().title)
            // Not a book on it names the folder of its discs.
            assertEquals(BookMarks(notFolders = setOf("Audiobooks/Lantern Road")), BookState().notABook(books.single()).marks)
            assertTrue(booksOf(parts, BookMarks(notFolders = setOf("Audiobooks/Lantern Road"))).isEmpty())
        }
        val extras = song("Audiobooks/Lantern Road/Extras/Map.mp3", album = "Lantern Road")
        val elsewhere = song("Audiobooks/Harbour Steps/CD2/Opening.mp3", album = "Lantern Road")
        val disc = song("Audiobooks/Lantern Road/CD1/Opening.mp3", album = "Lantern Road")
        assertEquals(3, booksOf(listOf(disc, extras, elsewhere), BookMarks()).size)
    }

    // Books audit B5: numbered m4b parts of one album in one folder play on as one book.
    @Test
    fun `numbered m4b parts of one album in a book's folder are one book`() {
        val parts = listOf("Part 1.m4b", "Part 2.m4b").map { song("Audiobooks/Lantern Keeper/$it", album = "Lantern Keeper") }
        val books = booksOf(parts, BookMarks())
        assertEquals(1, books.size)
        assertEquals(parts, books.single().parts)
    }

    // Books audit B6: a part with a blank album tag stays in its folder's book.
    @Test
    fun `a part with no album tag in a folder of one album stays in that book`() {
        val tagged = (1..2).map { song("Audiobooks/Lantern Keeper/0$it.mp3", album = "Lantern Keeper") }
        val blank = song("Audiobooks/Lantern Keeper/03.mp3", album = null)
        val books = booksOf(tagged + blank, BookMarks())
        assertEquals(1, books.size)
        assertEquals(tagged + blank, books.single().parts)
    }

    // Books audit B6: a folder of two albums leaves the untagged part on its own.
    @Test
    fun `a part with no album tag in a folder of two albums joins neither`() {
        val keeper = song("Audiobooks/Shelf/Keeper 1.mp3", album = "Lantern Keeper")
        val orchard = song("Audiobooks/Shelf/Orchard 1.mp3", album = "Quiet Orchard")
        val blank = song("Audiobooks/Shelf/Notes.mp3")
        assertEquals(listOf(listOf(keeper), listOf(blank), listOf(orchard)), booksOf(listOf(keeper, orchard, blank), BookMarks()).map { it.parts })
    }

    // Council r1: the album goes to a blank part only when two or more other files there all have it, outside the Audiobooks folder itself.
    @Test
    fun `a part with no album joins only a book of two or more files that are every other file of its folder`() {
        val keeper = song("Audiobooks/Shelf/Keeper 1.mp3", album = "Lantern Keeper")
        val blank = song("Audiobooks/Shelf/Notes.mp3")
        assertEquals(2, booksOf(listOf(keeper, blank), BookMarks()).size)
        val tagged = (1..2).map { song("Audiobooks/Shelf/Keeper $it.mp3", album = "Lantern Keeper") }
        val blanks = listOf("Notes", "Extra").map { song("Audiobooks/Shelf/$it.mp3") }
        assertEquals(listOf(tagged, blanks.reversed()), booksOf(tagged + blanks, BookMarks()).map { it.parts })
        val root = (1..2).map { song("Audiobooks/Keeper $it.mp3", album = "Lantern Keeper") } + song("Audiobooks/Notes.mp3")
        assertEquals(listOf(root.take(2), root.drop(2)), booksOf(root, BookMarks()).map { it.parts })
    }

    // Books audit B7: two untagged single-file books side by side in Audiobooks stay two books.
    @Test
    fun `two untagged books side by side in Audiobooks are two books`() {
        val orchard = song("Audiobooks/Quiet Orchard.mp3", durationMs = 36_000_000)
        val tales = song("Audiobooks/Tin Roof Tales.mp3", durationMs = 30_000_000)
        val books = booksOf(listOf(orchard, tales), BookMarks())
        assertEquals(listOf("Quiet Orchard", "Tin Roof Tales"), books.map { it.title })
    }

    // Books audit B7, council r1: in the Audiobooks folder itself each file is a book, tagged or not; untagged files in a
    // subfolder are one book, as 4.6.0 had them.
    @Test
    fun `each untagged file in the Audiobooks folder itself is a book, and untagged files in a subfolder are one book`() {
        listOf(
            listOf("01.mp3", "02.mp3", "03.mp3"),
            listOf("Chapter 1.mp3", "Chapter 2.mp3"),
            listOf("Quiet Orchard.mp3", "Tin Roof Tales.mp3"),
            listOf("01.mp3", "Afterword.mp3"),
        ).forEach { names ->
            val parts = names.map { song("Audiobooks/Lantern Keeper/$it") }
            val books = booksOf(parts.reversed(), BookMarks())
            assertEquals(names.toString(), listOf(parts), books.map { it.parts })
            assertEquals("Lantern Keeper", books.single().title)
        }
        // A numbered series and a tagged book beside two untagged ones: each its own; two files of one album: one book, as in 4.6.0 (council r2 J1).
        val dune = (1..2).map { song("Audiobooks/Dune $it.mp3") }
        assertEquals(dune.map(::listOf), booksOf(dune, BookMarks()).map { it.parts })
        val tagged = song("Audiobooks/Dune.mp3", album = "Dune")
        val loose = listOf("Quiet Orchard", "Tin Roof Tales").map { song("Audiobooks/$it.mp3") }
        assertEquals(listOf("Dune", "Quiet Orchard", "Tin Roof Tales"), booksOf(loose + tagged, BookMarks()).map { it.title })
        val album = (1..2).map { song("Audiobooks/Harbour Glass $it.mp3", album = "Harbour Glass") }
        assertEquals(listOf(album), booksOf(album, BookMarks()).map { it.parts })
        assertEquals(folderBookId("${VOLUME}Audiobooks", "Harbour Glass"), booksOf(album, BookMarks()).single().id)
        // Disc folders straight in the Audiobooks folder are not its files: each disc stays a book of its own, as in 4.6.0.
        val discs = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/CD$disc/0$it.mp3", album = "Harbour Glass") } }
        assertEquals(discs.chunked(2), booksOf(discs, BookMarks()).sortedBy { it.id }.map { it.parts })
    }

    // Council r1: an untagged spoken word file in a music folder of one album stays a book of its own.
    @Test
    fun `an untagged spoken word file in a music folder of one album is still a book`() {
        val album = (1..3).map { song("Music/Harbour Glass/0$it.mp3", album = "Harbour Glass", track = it, genre = "Folk") }
        val talk = song("Music/Harbour Glass/Interview.mp3", genre = "Spoken Word")
        assertEquals(listOf(listOf(talk)), booksOf(album + talk, BookMarks()).map { it.parts })
    }

    // Council r1: numbered m4b files are one book only as parts of one title and album in a book's own folder.
    @Test
    fun `m4b files of a series album stay apart, and numbered parts join only in a book's own folder`() {
        val series = listOf("The Lantern Keeper.m4b", "The Quiet Orchard.m4b").map { song("Audiobooks/Harbour Series/$it", album = "Harbour Series") }
        assertEquals(2, booksOf(series, BookMarks()).size)
        val numbered = (1..2).map { song("Audiobooks/Harbour Series/Harbour Glass $it.m4b", album = "Harbour Series") }
        assertEquals(2, booksOf(numbered, BookMarks()).size)
        // Parts in the Audiobooks folder itself, of two titles, or with one part number twice: each its own.
        val root = (1..2).map { song("Audiobooks/Lantern Keeper Part $it.m4b", album = "Lantern Keeper") }
        val titles = listOf("Lantern Keeper Part 1.m4b", "Quiet Orchard Part 2.m4b").map { song("Audiobooks/Shelf/$it", album = "Lantern Keeper") }
        val same = listOf("Part 1.m4b", "Part 01.m4b").map { song("Audiobooks/Shelf/$it", album = "Lantern Keeper") }
        listOf(root, titles, same).forEach { files -> assertEquals(files.toString(), files.size, booksOf(files, BookMarks()).size) }
        // By the title tag when there is one, the number spelled or not.
        val tagged = listOf("Lantern Keeper, Part One" to "a.m4b", "Lantern Keeper (Part 2)" to "b.m4b").map { (title, name) -> song("Audiobooks/Shelf/$name", title = title, album = "Lantern Keeper") }
        assertEquals(listOf(tagged), booksOf(tagged, BookMarks()).map { it.parts })
    }

    // Council r2 (J4): two titles of numbered m4b parts under one series album in one folder are two books.
    @Test
    fun `numbered m4b parts of two titles under one series album are two books`() {
        val parts = listOf("Leviathan Wakes", "Caliban's War").flatMap { title -> (1..2).map { song("Audiobooks/The Expanse/$title Part $it.m4b", album = "The Expanse") } }
        val books = booksOf(parts, BookMarks())
        assertEquals(listOf(parts.drop(2), parts.take(2)), books.map { it.parts })
        assertEquals(listOf("Caliban's War", "Leviathan Wakes"), books.map { it.title })
    }

    // Council r2 (J8): two books of one folder are never one id, so neither is dropped, whatever order the files come in.
    @Test
    fun `an m4b set and an album of its title in one folder are two books, in any order`() {
        val set = (1..2).map { song("Audiobooks/Shelf/Leviathan Wakes Part $it.m4b", album = "The Expanse") }
        val album = (1..2).map { song("Audiobooks/Shelf/0$it.mp3", album = "Leviathan Wakes", track = it) }
        val books = booksOf(set + album, BookMarks())
        assertEquals(setOf(set, album), books.map { it.parts }.toSet())
        (1..5).map { seed -> (set + album).shuffled(Random(seed)) }.forEach { files -> assertEquals(books.map { it.id }, booksOf(files, BookMarks()).map { it.id }) }
    }

    // Books audit B8: one part without a track number keeps the track order of the others.
    @Test
    fun `one part without a track number keeps the others in track order`() {
        val arrival = song("Audiobooks/Folder Book/Arrival.mp3", album = "Folder Book", track = 2)
        val departure = song("Audiobooks/Folder Book/Departure.mp3", album = "Folder Book", track = 1)
        val notes = song("Audiobooks/Folder Book/notes.mp3", album = "Folder Book")
        val order = partOrder(listOf(arrival, departure, notes)).map { it.fileName }
        assertTrue(order.toString(), order.indexOf("Departure.mp3") < order.indexOf("Arrival.mp3"))
    }

    // Books audit B9: Roman numerals in untagged part names order by value.
    @Test
    fun `parts named with Roman numerals play in number order`() {
        val names = listOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X").map { "Part $it.mp3" }
        val parts = names.shuffled(Random(1)).map { song("Audiobooks/Folder Book/$it", album = "Folder Book") }
        assertEquals(names, partOrder(parts).map { it.fileName })
    }

    // Books audit B9: number words and Roman numerals after Part, Chapter, Book or Disc; plain words stay words.
    @Test
    fun `number words and Roman numerals order by value after Part, Chapter, Book or Disc, and plain words are never numbers`() {
        val words = listOf("One", "Two", "Three", "Nine", "Ten", "Eleven", "Seventeen", "Twenty").map { "Chapter $it.mp3" }
        assertEquals(words, partOrder(words.shuffled(Random(2)).map { song("Audiobooks/Folder Book/$it", album = "Folder Book") }).map { it.fileName })
        assertTrue(naturalCompare("Book xix", "Book XX") < 0)
        assertTrue(naturalCompare("Part XXXIX", "Part XL") < 0)
        // "I Am" and "Mix" are words: by letters, after "Harbour", as they always were.
        assertTrue(naturalCompare("Harbour.mp3", "I Am Here.mp3") < 0)
        assertTrue(naturalCompare("Lark.mp3", "Mix.mp3") < 0)
        assertTrue(naturalCompare("Part Ten.mp3", "Part Mix.mp3") < 0)
        assertTrue(naturalCompare("Book Ivy.mp3", "Book Two.mp3") > 0)
        // Not numerals either: "Part L" and "Book Ill" go after the numbers, as words.
        assertTrue(naturalCompare("Part L", "Part 1") > 0)
        assertTrue(naturalCompare("Book Ill", "Book 2") > 0)
    }

    // Books audit B3: the marks follow a file or a folder that moved or was renamed, and never to two files at once.
    @Test
    fun `Mark as book and Not a book follow a file and a folder that moved or were renamed`() {
        val talk = song("Music/Talks/Quiet Orchard.mp3", id = 31)
        val spoken = song("Audiobooks/Tin Roof Tales.mp3", id = 32)
        val rips = (1..2).map { song("Music/Rips/0$it.mp3", album = "Lantern Keeper", id = 40L + it) }
        val marks = BookState().markSongs(listOf(talk.path), on = true).markSongs(listOf(spoken.path), on = false)
            .markFolder("Music/Rips", rips.map { it.path }, on = true).withFiles(listOf(talk, spoken) + rips).marks
        fun moved(song: Song, to: String, id: Long? = song.ref.mediaStoreId) = song.copy(ref = SongRef(VOLUME + to, id), folder = to.substringBeforeLast('/') + "/")
        // Moved to another folder, renamed in place, and a folder renamed: the same ids.
        val renamed = listOf(moved(talk, "Music/Saved/Quiet Orchard.mp3"), moved(spoken, "Audiobooks/Tin Roof Tales (2019).mp3")) + rips.map { moved(it, "Music/Rips 2/${it.fileName}") }
        assertEquals(listOf("Lantern Keeper", "Quiet Orchard"), Library.of(renamed, Settings(), marks).books.map { it.title })
        // New ids, as a file copied back has: by its name and size.
        val copied = listOf(moved(talk, "Music/Saved/Quiet Orchard.mp3", id = 131), moved(spoken, "Audiobooks/Old/Tin Roof Tales.mp3", id = 132))
        assertEquals(listOf("Quiet Orchard"), Library.of(copied, Settings(), marks).books.map { it.title })
        // Two files it could be: neither.
        val twice = copied + moved(talk, "Music/Old/Quiet Orchard.mp3", id = 133)
        assertTrue(Library.of(twice, Settings(), marks).books.isEmpty())
        // A mark of the new path's own wins.
        val own = marks.copy(notSongs = marks.notSongs + copied[0].path)
        assertTrue(Library.of(copied, Settings(), own).books.isEmpty())
    }

    // Council r1: a folder's mark follows only all its files moved together to a folder of their own.
    @Test
    fun `a folder mark follows its files only when all of them moved together to a folder holding nothing else`() {
        val rips = (1..2).map { song("Music/Rips/0$it.mp3", album = "Lantern Keeper", id = 40L + it) }
        val favourites = (1..2).map { song("Music/Favourites/1$it.mp3", album = "Harbour Glass", id = 50L + it) }
        val marks = BookState().markFolder("Music/Rips", rips.map { it.path }, on = true).withFiles(rips).marks
        fun moved(song: Song, to: String) = song.copy(ref = SongRef(VOLUME + to, song.ref.mediaStoreId), folder = to.substringBeforeLast('/') + "/")
        // One file moved into a music folder and the other gone, or both into it: Favourites stays music.
        assertTrue(Library.of(favourites + moved(rips[0], "Music/Favourites/01.mp3"), Settings(), marks).books.isEmpty())
        assertTrue(Library.of(favourites + rips.map { moved(it, "Music/Favourites/${it.fileName}") }, Settings(), marks).books.isEmpty())
        // One file moved to a folder of its own, the other gone: Rips only emptied, its mark stays there.
        assertTrue(Library.of(listOf(moved(rips[0], "Music/Saved/01.mp3")), Settings(), marks).books.isEmpty())
        // Both to a folder of their own: the mark goes with them.
        assertEquals(1, Library.of(rips.map { moved(it, "Music/Kept/${it.fileName}") }, Settings(), marks).books.size)
        // A disc folder's mark goes to the disc folder, never the folder above it with its other files.
        val cd = rips.map { moved(it, "Music/Box/CD1/${it.fileName}") }
        val disc = BookState().markFolder("Music/Box/CD1", cd.map { it.path }, on = true).withFiles(cd).marks
        val intro = song("Music/Crate/Intro.mp3", album = "Harbour Glass")
        assertEquals(listOf(rips.map { it.fileName }), Library.of(cd.map { moved(it, "Music/Crate/CD1/${it.fileName}") } + intro, Settings(), disc).books.map { book -> book.parts.map { it.fileName } })
    }

    // Council r2 (J9): a mark noted on a volume not mounted now never follows, so a copy on another one never takes it.
    @Test
    fun `a mark of an unmounted card never follows to a copy on the phone`() {
        val card = "/storage/1234-ABCD/"
        fun onCard(song: Song) = song.copy(ref = SongRef(card + song.path.removePrefix(VOLUME), song.ref.mediaStoreId))
        val talk = onCard(song("Music/Talks/Quiet Orchard.mp3", id = 31))
        val rips = (1..2).map { onCard(song("Music/Rips/0$it.mp3", album = "Lantern Keeper", id = 40L + it)) }
        val marks = BookState().markSongs(listOf(talk.path), on = true).markFolder("Music/Rips", rips.map { it.path }, on = true).withFiles(rips + talk).marks
        val copies = listOf(song("Music/Saved/Quiet Orchard.mp3", id = 131)) + (1..2).map { song("Music/Kept/0$it.mp3", album = "Lantern Keeper", id = 140L + it) }
        assertTrue(Library.of(copies, Settings(), marks).books.isEmpty())
        // With the card mounted and the files gone from it, the copies are where they moved.
        val mounted = copies + onCard(song("Music/Harbour Glass/Paper Lantern.mp3", id = 99))
        assertEquals(listOf("Lantern Keeper", "Quiet Orchard"), Library.of(mounted, Settings(), marks).books.map { it.title })
    }
}
