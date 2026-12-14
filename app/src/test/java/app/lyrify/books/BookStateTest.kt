package app.lyrify.books

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.Speed
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `books.json`: places, speeds, finished, chapters and the user's marks, kept and read back leniently. Made-up names only. */
class BookStateTest {
    private val parts = listOf("1", "2", "3").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", durationMs = 60_000) }
    private val folderBook = booksOf(parts, BookMarks()).single()
    private val single = booksOf(listOf(song("Audiobooks/Lantern Keeper.m4b", title = "Lantern Keeper", durationMs = 3_600_000)), BookMarks()).single()

    @Test
    fun `a place is kept with when it played, and a book never played starts at its start`() {
        assertEquals(BookPlace(), BookState().placeOf(folderBook))
        val state = BookState().withPlace(folderBook, BookPlace(1, 20_000), now = 500)
        val entry = state.entryOf(folderBook)!!
        assertEquals(BookPlace(1, 20_000), state.placeOf(folderBook))
        assertEquals(parts[1].path, entry.partPath)
        assertEquals(500L, entry.lastPlayedAt)
        assertEquals("Folder Book", entry.title)
        assertEquals(parts.map { it.path }, entry.parts)
    }

    @Test
    fun `the place follows its part by path when parts are added before it, and stands at the end when no part is left after it`() {
        val state = BookState().withPlace(folderBook, BookPlace(1, 20_000), now = 1)
        val more = booksOf(listOf(song("Audiobooks/Folder Book/0.mp3", album = "Folder Book")) + parts, BookMarks()).single()
        assertEquals(BookPlace(2, 20_000), state.placeOf(more))
        val fewer = booksOf(parts.take(1), BookMarks(folders = setOf("Audiobooks/Folder Book"))).single()
        assertEquals(BookPlace(0, 60_000), state.placeOf(fewer))
    }

    @Test
    fun `played to its end a book is finished and back at its start, until it plays on past the start`() {
        val done = BookState().withPlace(folderBook, BookPlace(2, 50_000), now = 1).finished(folderBook, now = 2)
        assertTrue(done.entryOf(folderBook)!!.finished)
        assertEquals(BookPlace(), done.placeOf(folderBook))
        // The pause that follows the end keeps the start: still finished.
        assertTrue(done.withPlace(folderBook, BookPlace(), now = 3).entryOf(folderBook)!!.finished)
        assertFalse(done.withPlace(folderBook, BookPlace(0, 15_000), now = 4).entryOf(folderBook)!!.finished)
        val over = done.withPlace(folderBook, BookPlace(1, 5_000), now = 5).startOver(folderBook)
        assertEquals(BookPlace(), over.placeOf(folderBook))
        assertFalse(over.entryOf(folderBook)!!.finished)
    }

    @Test
    fun `each book has its own speed, a new one 1x`() {
        val state = BookState().withSpeed(single, Speed(1.5f))
        assertEquals(Speed(1.5f), state.speedOf(single))
        assertEquals(Speed(), state.speedOf(folderBook))
        assertEquals(Speed(2f), state.withSpeed(single, Speed(3.7f)).speedOf(single))
    }

    @Test
    fun `marks on songs and folders, each the other way dropped`() {
        val a = parts[0].path
        val state = BookState().markSongs(listOf(a), on = false)
        assertEquals(setOf(a), state.marks.notSongs)
        val marked = state.markSongs(listOf(a), on = true)
        assertEquals(setOf(a), marked.marks.songs)
        assertTrue(marked.marks.notSongs.isEmpty())
        // A folder's answer holds for each of its own songs.
        val folder = marked.markFolder("Audiobooks/Folder Book", parts.map { it.path }, on = false)
        assertEquals(setOf("Audiobooks/Folder Book"), folder.marks.notFolders)
        assertTrue(folder.marks.songs.isEmpty())
        val back = folder.markFolder("Audiobooks/Folder Book", parts.map { it.path }, on = true)
        assertEquals(BookMarks(folders = setOf("Audiobooks/Folder Book")), back.marks)
    }

    @Test
    fun `Not a book on a book says it of its file or of its folder`() {
        assertEquals(BookMarks(notSongs = setOf(single.id)), BookState().notABook(single).marks)
        assertEquals(BookMarks(notFolders = setOf("Audiobooks/Folder Book")), BookState().notABook(folderBook).marks)
    }

    @Test
    fun `the menus' book row is Mark as book on music, Not a book on a book's part or a folder holding one`() {
        val music = song("Music/Rips/Quiet Orchard.mp3")
        assertEquals(BookMarks(songs = setOf(music.path)), BookState().toggled(music, book = null).marks)
        assertEquals(BookMarks(notFolders = setOf("Audiobooks/Folder Book")), BookState().toggled(parts[1], folderBook).marks)
        assertEquals(BookMarks(notSongs = setOf(single.id)), BookState().toggled(single.parts.single(), single).marks)
        assertEquals(BookMarks(folders = setOf("Music/Rips")), BookState().toggledFolder("Music/Rips", listOf(music.path), holdsBook = false).marks)
        assertEquals(BookMarks(notFolders = setOf("Audiobooks/Folder Book")), BookState().toggledFolder("Audiobooks/Folder Book", parts.map { it.path }, holdsBook = true).marks)
    }

    @Test
    fun `everything kept reads back the same`() {
        val state = BookState()
            .withPlace(folderBook, BookPlace(2, 30_000), now = 1_700)
            .withSpeed(folderBook, Speed(1.25f, keepPitch = true))
            .withChapters(single, "4000:9", listOf(Chapter(0, 4_000, "One"), Chapter(4_000, 8_000, null)))
            .finished(single, now = 2_000)
            .markSongs(listOf("/storage/emulated/0/Music/Quiet Orchard.mp3"), on = true)
            .markFolder("Music/Rips", emptyList(), on = false)
        assertEquals(state, BooksJson.decode(BooksJson.encode(state)))
    }

    @Test
    fun `read leniently, one bad book or chapter is left out and counted`() {
        val text = """
            {"schemaVersion": 1, "future": true,
             "books": [
               {"id": "a", "title": "Lantern Keeper", "partIndex": 0, "positionMs": 5000, "chapters": [{"startMs": 0, "endMs": 10, "title": "One"}, {"startMs": "x"}]},
               {"title": "no id"},
               "not a book",
               {"id": "b", "title": "Quiet Orchard", "speed": {"speed": "fast"}, "finished": true}
             ],
             "marks": {"songs": ["/x.mp3", 3], "notFolders": ["Music/Rips"]}}
        """.trimIndent()
        var dropped = 0
        val state = BooksJson.decode(text) { dropped += it }!!
        assertEquals(setOf("a", "b"), state.books.keys)
        assertEquals(listOf(Chapter(0, 10, "One")), state.books.getValue("a").chapters)
        assertEquals(5_000L, state.books.getValue("a").place.positionMs)
        assertEquals(Speed(), state.books.getValue("b").speed)
        assertTrue(state.books.getValue("b").finished)
        assertEquals(BookMarks(songs = setOf("/x.mp3"), notFolders = setOf("Music/Rips")), state.marks)
        assertEquals(4, dropped)
        assertNull(BooksJson.decode("[]"))
        assertNull(BooksJson.decode("not json"))
    }

    @Test
    fun `the caps hold on reading and on change, the books played longest ago going first`() {
        val many = (0 until BookState.MAX_BOOKS + 5).fold(BookState()) { state, n ->
            val book = booksOf(listOf(song("Audiobooks/$n.m4b", title = "Book $n")), BookMarks()).single()
            state.withPlace(book, BookPlace(0, 10_000), now = n.toLong())
        }
        assertEquals(BookState.MAX_BOOKS, many.books.size)
        assertFalse(many.books.values.any { it.lastPlayedAt!! < 5 })
        val long = BookState().withChapters(single, "1:1", List(BookState.MAX_CHAPTERS + 10) { Chapter(it * 1_000L, it * 1_000L + 1_000, "x".repeat(300)) })
        val chapters = long.entryOf(single)!!.chapters!!
        assertEquals(BookState.MAX_CHAPTERS, chapters.size)
        assertEquals(BookState.MAX_TITLE, chapters.first().title!!.length)
        val stored = Json.parseToJsonElement(BooksJson.encode(many)) as JsonObject
        assertEquals(BookState.MAX_BOOKS, (stored["books"] as JsonArray).size)
    }

    // A book's id and place as its parts change (phone session 11)

    private val road = (1..3).map { n -> song("Audiobooks/Lantern Road/0$n Part $n.mp3", title = "Part $n", album = "Lantern Road", track = n, durationMs = 60_000, id = 40L + n) }

    private fun shelf(songs: List<Song>, hidden: List<Song> = emptyList()): Library =
        Library.of(songs, Settings(library = LibrarySettings(hiddenSongs = hidden.map { it.ref })))

    @Test
    fun `a folder book keeps its id as its parts are hidden, unhidden, added or removed, down to one file`() {
        val two = road.take(2)
        val id = shelf(two).books.single().id
        val one = shelf(two, hidden = listOf(two[0])).books.single()
        assertEquals(id, one.id)
        // One file left: its chapters are in it.
        assertEquals(BookKind.SINGLE, one.kind)
        assertEquals(id, shelf(two).books.single().id)
        assertEquals(id, shelf(road).books.single().id)
        assertEquals(id, shelf(road.take(1)).books.single().id)
        // Not a book on it names its file, never its id.
        assertEquals(BookMarks(notSongs = setOf(two[1].path)), BookState().notABook(one).marks)
    }

    @Test
    fun `the place stays on its part by path, and when the part playing is hidden it goes to the start of the next one`() {
        val book = shelf(road).books.single()
        val inSecond = BookState().withPlace(book, BookPlace(1, 41_000), now = 1)
        assertEquals(BookPlace(0, 41_000), inSecond.placeOf(shelf(road, hidden = listOf(road[0])).books.single()))
        val noSecond = shelf(road, hidden = listOf(road[1])).books.single()
        assertEquals(BookPlace(1, 0), inSecond.placeOf(noSecond))
        // It stays there through a change made while the part is hidden (its speed; a lone file's chapters read).
        assertEquals(BookPlace(1, 0), inSecond.withSpeed(noSecond, Speed(1.5f)).placeOf(noSecond))
        // The last part playing hidden: nothing is left after it, so the book stands at its end.
        val inLast = BookState().withPlace(book, BookPlace(2, 30_000), now = 2)
        assertEquals(BookPlace(1, 60_000), inLast.placeOf(shelf(road, hidden = listOf(road[2])).books.single()))
        // A two-file book down to one file: the same second in the file left, or its start when the other one played.
        val two = shelf(road.take(2)).books.single()
        val lone = shelf(road.take(2), hidden = listOf(road[0])).books.single()
        assertEquals(BookPlace(0, 41_000), BookState().withPlace(two, BookPlace(1, 41_000), now = 3).placeOf(lone))
        assertEquals(BookPlace(0, 0), BookState().withPlace(two, BookPlace(0, 41_000), now = 3).placeOf(lone))
    }

    @Test
    fun `a book kept under its file's path, as books json had a lone file, is found and moved to the book's id at its next change`() {
        val path = road[0].path
        val old = BooksJson.decode(
            """{"schemaVersion": 1, "books": [{"id": "$path", "title": "Part 1", "parts": ["$path"], "partIndex": 0, "positionMs": 41000, "partPath": "$path", "speed": {"speed": 1.5}, "lastPlayedAt": 9}]}""",
        )!!
        // A part added beside it since: one folder book now, at the same second of its first part.
        val grown = shelf(road).books.single()
        assertEquals(BookPlace(0, 41_000), old.placeOf(grown))
        assertEquals(Speed(1.5f), old.speedOf(grown))
        val moved = old.withPlace(grown, BookPlace(1, 5_000), now = 10)
        assertEquals(setOf(grown.id), moved.books.keys)
        assertEquals(Speed(1.5f), moved.speedOf(grown))
        // A book's queue keeps the id it was played with: the old one still names the book.
        assertEquals(grown, shelf(road).book(path))
    }

    @Test
    fun `a book reads the place, speed and finished it played with last, whichever of its ids kept them, and its next change keeps its id alone`() {
        val book = shelf(road).books.single()
        fun lone(part: Int, at: Long, played: Long, speed: Float) =
            BookEntry(road[part].path, "Part ${part + 1}", parts = listOf(road[part].path), place = BookPlace(0, at), partPath = road[part].path, speed = Speed(speed), lastPlayedAt = played)
        // Its folder's id while it had three parts (finished then), and its first file's path once that file was left alone, newer.
        val folder = BookEntry(book.id, "Lantern Road", parts = road.map { it.path }, place = BookPlace(), speed = Speed(1.25f), lastPlayedAt = 5, finished = true)
        val stale = BookState(books = mapOf(book.id to folder, road[0].path to lone(0, 41_000, played = 9, speed = 1.5f)))
        assertEquals(BookPlace(0, 41_000), stale.placeOf(book))
        assertEquals(Speed(1.5f), stale.speedOf(book))
        assertFalse(stale.entryOf(book)!!.finished)
        // No folder id: a later part played more recently wins over the first part in play order.
        val parts = BookState(books = mapOf(road[0].path to lone(0, 1_000, played = 3, speed = 1f), road[1].path to lone(1, 2_000, played = 7, speed = 2f)))
        assertEquals(BookPlace(1, 2_000), parts.placeOf(book))
        assertEquals(Speed(2f), parts.speedOf(book))
        // Its next change keeps it under its id alone, at the place it read.
        val changed = stale.withSpeed(book, Speed(1.75f))
        assertEquals(setOf(book.id), changed.books.keys)
        assertEquals(BookPlace(0, 41_000), changed.placeOf(book))
        assertEquals(setOf(book.id), parts.withPlace(book, BookPlace(2, 500), now = 10).books.keys)
    }

    @Test
    fun `a book kept under its folder id as written before PF10 is found and moved, never by a book whose files it does not hold`() {
        val book = shelf(road).books.single()
        val old = road[0].path.substringBeforeLast('/') + "/|Lantern Road"
        val state = BookState(books = mapOf(old to BookEntry(old, "Lantern Road", parts = road.map { it.path }, place = BookPlace(1, 5_000), partPath = road[1].path, lastPlayedAt = 9)))
        assertEquals(BookPlace(1, 5_000), state.placeOf(book))
        assertEquals(setOf(book.id), state.withSpeed(book, Speed(1.5f)).books.keys)
        // Its queue, kept with that id, still names it.
        assertEquals(book, shelf(road).book(old))
        // Two books that had one id then: folder A with album "B/|C", and folder A/|B with album "C". The entry is the one whose files it holds.
        val first = (1..2).map { song("Audiobooks/A/0$it.mp3", album = "B/|C", durationMs = 60_000, id = 60L + it) }
        val second = (1..2).map { song("Audiobooks/A/|B/0$it.mp3", album = "C", durationMs = 60_000, id = 70L + it) }
        val both = shelf(first + second)
        val shared = first[0].path.substringBeforeLast('/') + "/|B/|C"
        val kept = BookState(books = mapOf(shared to BookEntry(shared, "C", parts = second.map { it.path }, place = BookPlace(1, 7_000), partPath = second[1].path, lastPlayedAt = 4)))
        assertEquals(BookPlace(), kept.placeOf(both.bookOf(first[0].path)!!))
        assertEquals(BookPlace(1, 7_000), kept.placeOf(both.bookOf(second[0].path)!!))
        assertEquals(setOf(shared), kept.withSpeed(both.bookOf(first[0].path)!!, Speed(2f)).books.keys - both.bookOf(first[0].path)!!.id)
        // A queue kept with it named both: it names neither now.
        assertNull(both.book(shared))
    }

    @Test
    fun `a book down to one file never shows another file's chapters`() {
        val two = road.take(2)
        val first = shelf(two, hidden = listOf(two[1])).books.single()
        val state = BookState().withChapters(first, chaptersStamp(two[0]), listOf(Chapter(0, 30_000, "One")))
        assertEquals(listOf(Chapter(0, 30_000, "One")), bookChapters(first, state))
        val second = shelf(two, hidden = listOf(two[0])).books.single()
        assertEquals(emptyList<Chapter>(), bookChapters(second, state))
        assertNull(state.entryOf(second)?.chaptersStamp)
    }

    // Books audit, red until fixed

    // Books audit B3: a book whose file or folder moved keeps its place and speed, once the library is read.
    @Test
    fun `a book moved to another folder keeps its place and its speed`() {
        val before = song("Download/Lantern Keeper.m4b", title = "Lantern Keeper", durationMs = 36_000_000, id = 77)
        val after = Library.of(listOf(song("Audiobooks/Lantern Keeper.m4b", title = "Lantern Keeper", durationMs = 36_000_000, id = 77)), Settings())
        val state = BookState().withPlace(alone(before), BookPlace(0, 7_800_000), now = 1).withSpeed(alone(before), Speed(1.5f)).settled(after)
        assertEquals(BookPlace(0, 7_800_000), state.placeOf(after.books.single()))
        assertEquals(Speed(1.5f), state.speedOf(after.books.single()))

        val tales = { folder: String -> Library.of((1..3).map { song("Audiobooks/$folder/0$it.mp3", album = "Tin Roof Tales", durationMs = 600_000, id = 80L + it) }, Settings()) }
        val played = BookState().withPlace(tales("Tin Roof Tales").books.single(), BookPlace(2, 90_000), now = 1)
        val renamed = tales("Tin Roof Tales (2019)")
        assertEquals(BookPlace(2, 90_000), played.settled(renamed).placeOf(renamed.books.single()))
    }

    private fun alone(song: Song): Book = booksOf(listOf(song), BookMarks()).single()

    private fun at(song: Song, path: String, id: Long? = song.ref.mediaStoreId) = song.copy(ref = SongRef(VOLUME + path, id), folder = path.substringBeforeLast('/') + "/")

    // Books audit B3: by name and size when the ids changed; never when a copy or a second entry could be it.
    @Test
    fun `a moved book with new ids is found by its files' names and sizes, never when a copy or another entry could be it`() {
        val before = song("Download/Quiet Orchard.m4b", durationMs = 36_000_000, id = 5)
        fun library(vararg songs: Song) = Library.of(songs.toList(), Settings())
        val state = BookState().withPlace(alone(before), BookPlace(0, 600_000), now = 1).withSpeed(alone(before), Speed(1.5f))
        val now = library(at(before, "Audiobooks/Quiet Orchard.m4b", 900))
        val moved = state.settled(now)
        assertEquals(BookPlace(0, 600_000), moved.placeOf(now.books.single()))
        assertEquals(Speed(1.5f), moved.speedOf(now.books.single()))
        // Kept under the new id alone.
        assertEquals(setOf(now.books.single().id), moved.books.keys)
        // A copy beside the book: the book keeps its own, the copy starts fresh; two copies with the book gone: neither.
        val copy = at(before, "Backup/Quiet Orchard.m4b", 901)
        val beside = library(before, copy)
        assertEquals(listOf(BookPlace(0, 600_000), BookPlace()), listOf(before, copy).map { state.settled(beside).placeOf(beside.bookOf(it.path)!!) })
        val copies = library(now.books.single().parts.single(), copy)
        assertEquals(listOf(BookPlace(), BookPlace()), copies.books.map(state.settled(copies)::placeOf))
        // Another size is another file.
        val bigger = library(now.books.single().parts.single().copy(sizeBytes = 4_000_001))
        assertEquals(BookPlace(), state.settled(bigger).placeOf(bigger.books.single()))
        // Two entries it could be (kept while both files were there): neither.
        val old = at(before, "Old/Quiet Orchard.m4b", 6)
        val twice = state.withPlace(alone(old), BookPlace(0, 9_000), now = 2)
        assertEquals(BookPlace(), twice.settled(now).placeOf(now.books.single()))
    }

    // Council r1 (I4): an entry follows only to the one book that holds every file of it still on the phone.
    @Test
    fun `one moved file never carries its book's place, and two books never follow one entry`() {
        val tales = (1..3).map { song("Audiobooks/Tin Roof Tales/0$it.mp3", durationMs = 600_000, id = 70L + it) }
        val orchard = (1..2).map { song("Audiobooks/Quiet Orchard/$it.mp3", durationMs = 600_000, id = 80L + it) }
        val state = BookState().withPlace(Library.of(tales + orchard, Settings()).bookOf(tales[0].path)!!, BookPlace(2, 90_000), now = 1)
        // One file moved into another book's folder: that book starts fresh, the rest keep the place.
        val one = Library.of(tales.take(2) + orchard + at(tales[2], "Audiobooks/Quiet Orchard/03.mp3"), Settings())
        val settled = state.settled(one)
        assertEquals(BookPlace(), settled.placeOf(one.bookOf(orchard[0].path)!!))
        assertEquals(BookPlace(1, 600_000), settled.placeOf(one.bookOf(tales[0].path)!!))
        // Split into two folders: neither follows, and the entry stays as it was.
        val shelves = tales.take(2).map { at(it, "Audiobooks/Shelf A/${it.fileName}") } + at(tales[2], "Audiobooks/Shelf B/03.mp3")
        val two = Library.of(orchard + shelves, Settings())
        val split = state.settled(two)
        assertEquals(listOf(BookPlace(), BookPlace()), listOf(shelves[0], shelves[2]).map { split.placeOf(two.bookOf(it.path)!!) })
        assertEquals(state.books, split.books)
        // Its files with one of another book still played elsewhere: that folder's book is neither's.
        val both = state.withPlace(Library.of(tales + orchard, Settings()).bookOf(orchard[0].path)!!, BookPlace(1, 5_000), now = 2)
        val mixed = tales.map { at(it, "Audiobooks/Shelf C/${it.fileName}") } + at(orchard[0], "Audiobooks/Shelf C/1.mp3") + orchard[1]
        val shelf = Library.of(mixed, Settings())
        assertEquals(BookPlace(), both.settled(shelf).placeOf(shelf.bookOf(mixed[0].path)!!))
    }

    // Council r2 (J5): an entry follows only to a book of its own files, none other.
    @Test
    fun `an entry never follows into a book that holds files not its own`() {
        val tales = (1..3).map { song("Audiobooks/Tin Roof Tales/0$it.mp3", durationMs = 600_000, id = 70L + it) }
        val orchard = (1..2).map { song("Audiobooks/Quiet Orchard/$it.mp3", durationMs = 600_000, id = 80L + it) }
        val state = BookState().withPlace(Library.of(tales + orchard, Settings()).bookOf(tales[0].path)!!, BookPlace(2, 90_000), now = 1)
        // Two files deleted, the third moved into a book never played; then all three moved in beside its files.
        listOf(listOf(at(tales[2], "Audiobooks/Quiet Orchard/03.mp3")), tales.map { at(it, "Audiobooks/Quiet Orchard/${it.fileName}") }).forEach { moved ->
            val now = Library.of(orchard + moved, Settings())
            val settled = state.settled(now)
            assertEquals(BookPlace(), settled.placeOf(now.bookOf(orchard[0].path)!!))
            assertEquals(state.books, settled.books)
        }
    }

    // Council r2 (J6): an entry of a volume not mounted now never follows, so a copy on another one never takes its state.
    @Test
    fun `an entry of an unmounted card never follows to a copy on the phone`() {
        val card = "/storage/1234-ABCD/"
        fun onCard(song: Song) = song.copy(ref = SongRef(card + song.path.removePrefix(VOLUME), song.ref.mediaStoreId))
        val copy = (1..2).map { song("Audiobooks/Tin Roof Tales/0$it.mp3", durationMs = 600_000, id = 90L + it) }
        val gone = (1..2).map { onCard(song("Audiobooks/Tin Roof Tales/0$it.mp3", durationMs = 600_000, id = 70L + it)) }
        val state = BookState().withPlace(Library.of(gone, Settings()).books.single(), BookPlace(1, 90_000), now = 1)
        val unmounted = Library.of(copy, Settings())
        assertEquals(BookPlace(), state.settled(unmounted).placeOf(unmounted.books.single()))
        assertEquals(state.books, state.settled(unmounted).books)
        // With the card mounted and the book gone from it, the copy is where it moved.
        val mounted = Library.of(copy + onCard(song("Music/Harbour Glass/Paper Lantern.mp3", id = 99)), Settings())
        assertEquals(BookPlace(1, 90_000), state.settled(mounted).placeOf(mounted.bookOf(copy[0].path)!!))
    }

    // Council r1 (I6): books json from 4.6.0 notes its files' ids and sizes at the first read, so a move after the update
    // keeps the place, speed and finished; one moved before is found by its title, author and all its file names.
    @Test
    fun `a v460 book and mark moved after the update keep their state, and one moved before is found by all its file names`() {
        val keeper = (1..3).map { song("Audiobooks/Lantern Keeper/0$it.mp3", album = "Lantern Keeper", durationMs = 600_000, id = 90L + it) }
        val orchard = (1..3).map { song("Audiobooks/Quiet Orchard/0$it.mp3", durationMs = 600_000, id = 95L + it) }
        val rips = (1..2).map { song("Music/Rips/0$it.mp3", album = "Harbour Glass", id = 40L + it) }
        fun entry(book: List<Song>, title: String, rest: String) =
            "{\"id\":\"${book[0].path.substringBeforeLast('/')}\\u0000${book[0].album.orEmpty()}\",\"title\":\"$title\",\"author\":\"Kit Calloway\",\"parts\":[${book.joinToString { "\"${it.path}\"" }}],$rest}"
        val read = BooksJson.decode(
            """{"schemaVersion":1,"books":[""" +
                entry(keeper, "Lantern Keeper", "\"partIndex\":1,\"positionMs\":30000,\"partPath\":\"${keeper[1].path}\",\"speed\":{\"speed\":1.5,\"keepPitch\":true,\"semitones\":0},\"lastPlayedAt\":2,\"finished\":false") + "," +
                entry(orchard, "Quiet Orchard", "\"partIndex\":0,\"positionMs\":0,\"lastPlayedAt\":1,\"finished\":true") +
                """],"marks":{"songs":[],"folders":["Music/Rips"],"notSongs":[],"notFolders":[]}}""",
        )!!
        val first = read.settled(Library.of(keeper + orchard + rips, Settings(), read.marks))
        // Quiet Orchard has no album: its title is its folder's name, which changes here, so only its files' ids find it.
        val done = keeper.map { at(it, "Audiobooks/Done/Lantern Keeper/${it.fileName}") } + orchard.map { at(it, "Audiobooks/Done/Quiet Orchard (read)/${it.fileName}") }
        val kept = rips.map { at(it, "Music/Kept/${it.fileName}") }
        val now = Library.of(done + kept, Settings(), first.marks)
        val after = first.settled(now)
        fun book(song: Song) = now.bookOf(song.path)!!
        assertEquals(BookPlace(1, 30_000), after.placeOf(book(done[0])))
        assertEquals(Speed(1.5f), after.speedOf(book(done[0])))
        assertEquals(true, after.entryOf(book(done[3]))?.finished)
        assertTrue(now.books.any { kept[0] in it.parts })
        // Moved before the update read them: by the title, author and every file name, though another book has the same names.
        val early = Library.of(done, Settings())
        assertEquals(BookPlace(1, 30_000), read.settled(early).placeOf(early.bookOf(done[0].path)!!))
        // A book of that title with other files is another book.
        val more = Library.of(done.take(3) + song("Audiobooks/Done/Lantern Keeper/04.mp3", album = "Lantern Keeper"), Settings())
        assertEquals(BookPlace(), read.settled(more).placeOf(more.bookOf(done[0].path)!!))
        // Two books it could be by those: neither.
        val twice = Library.of(done + keeper.map { at(it, "Audiobooks/Copy/Lantern Keeper/${it.fileName}", id = null) }, Settings())
        assertEquals(BookPlace(), read.settled(twice).placeOf(twice.bookOf(done[0].path)!!))
    }

    // Council r1 (I7): a merged book is finished when every entry it is read from was; a part none of them had counts nothing.
    @Test
    fun `a merged book is finished only when every piece of it was, a part never played counting as not finished`() {
        val discs = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/0$it.mp3", album = "Lantern Road", track = it, disc = disc) } }
        val notes = song("Audiobooks/Lantern Road/CD2/notes.mp3")
        val state = BookState(
            (1..2).associate { disc ->
                val id = "${VOLUME}Audiobooks/Lantern Road/CD$disc\u0000Lantern Road"
                id to BookEntry(id, "Lantern Road", "Kit Calloway", discs.drop(2 * disc - 2).take(2).map { it.path }, lastPlayedAt = disc.toLong(), finished = true)
            },
        )
        val book = booksOf(discs + notes, BookMarks()).single()
        assertEquals(5, book.parts.size)
        // Council r2 (J2): the part never played is not finished, so neither is the book; at that part's start.
        assertEquals(false, state.entryOf(book)?.finished)
        assertEquals(BookPlace(book.parts.indexOf(notes), 0), state.placeOf(book))
        // Disc 1 finished, disc 2 never played: at disc 2's start.
        val road = booksOf(discs, BookMarks()).single()
        val first = state.books.filterKeys { "CD1" in it }.let(::BookState)
        assertEquals(false, first.entryOf(road)?.finished)
        assertEquals(BookPlace(2, 0), first.placeOf(road))
        // Disc 2 played and left unfinished, disc 1 finished after it: at disc 2's place.
        val cd2 = "${VOLUME}Audiobooks/Lantern Road/CD2\u0000Lantern Road"
        val left = BookState(first.books + (cd2 to BookEntry(cd2, "Lantern Road", "Kit Calloway", discs.drop(2).map { it.path }, BookPlace(1, 60_000), partPath = discs[3].path, lastPlayedAt = 0)))
        assertEquals(false, left.entryOf(road)?.finished)
        assertEquals(BookPlace(3, 60_000), left.placeOf(road))
    }

    // Council r3 (Opus nit 2): a finished book under its own id that takes in a file never played is not finished.
    @Test
    fun `a finished book under its own id that gains a file never played is not finished, at that file's start`() {
        val tagged = (1..2).map { song("Audiobooks/Shelf/Keeper $it.mp3", album = "Lantern Keeper", track = it) }
        val notes = song("Audiobooks/Shelf/Notes.mp3")
        val id = folderBookId("${VOLUME}Audiobooks/Shelf", "Lantern Keeper")
        val state = BookState(mapOf(id to BookEntry(id, "Lantern Keeper", "Kit Calloway", tagged.map { it.path }, lastPlayedAt = 1, finished = true)))
        val book = booksOf(tagged + notes, BookMarks()).single()
        assertEquals(id, book.id)
        assertEquals(false, state.entryOf(book)?.finished)
        assertEquals(BookPlace(book.parts.indexOf(notes), 0), state.placeOf(book))
    }

    // Council r4 (J12): a file of a finished book renamed or moved within it is no new file, and a file it cannot tell keeps it finished.
    @Test
    fun `a finished book stays finished when a file of it is renamed or moved within it`() {
        val road = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/${disc}0$it.mp3", album = "Lantern Road", track = it, disc = disc, id = 60L + 10 * disc + it) } }
        val state = BookState().markFinished(booksOf(road, BookMarks()).single())
        // Renamed in place, the same id.
        val renamed = booksOf(road.take(3) + at(road[3], "Audiobooks/Lantern Road/CD2/202 Harbour.mp3"), BookMarks()).single()
        assertEquals(true, state.entryOf(renamed)?.finished)
        // Moved out of its disc folder into the book's folder, with a new id: by its name and size, the one file no entry holds.
        val moved = booksOf(road - road[1] + at(road[1], "Audiobooks/Lantern Road/102.mp3", 160), BookMarks()).single()
        assertEquals(4, moved.parts.size)
        assertEquals(true, state.entryOf(moved)?.finished)
        assertEquals(BookPlace(), state.placeOf(moved))
        val at102 = BookState().withPlace(booksOf(road, BookMarks()).single(), BookPlace(1, 30_000), now = 1)
        assertEquals(BookPlace(moved.parts.indexOfFirst { it.path.endsWith("Lantern Road/102.mp3") }, 30_000), at102.placeOf(moved))
        assertEquals(false, at102.entryOf(moved)?.finished)
        // Council r7 (J28): the match itself; a miss reads the entry as it is, still on CD1's 102.mp3.
        assertEquals("${VOLUME}Audiobooks/Lantern Road/102.mp3", at102.entryOf(moved)?.partPath)
        // One file gone and a new one in: it may be that file, so it stays finished.
        val unsure = booksOf(road.take(3) + song("Audiobooks/Lantern Road/CD2/notes.mp3", album = "Lantern Road"), BookMarks()).single()
        assertEquals(true, state.entryOf(unsure)?.finished)
        // Council r4 (J15): a file renamed and a new one in: the new one was never played.
        val more = booksOf(road.take(3) + at(road[3], "Audiobooks/Lantern Road/CD2/202 Harbour.mp3") + song("Audiobooks/Lantern Road/CD2/notes.mp3", album = "Lantern Road"), BookMarks()).single()
        assertEquals(false, state.entryOf(more)?.finished)
    }

    // Council r4 (J13): a book of more files than an entry keeps finishes all the same.
    @Test
    fun `a book of more than 500 files stays finished after its end and after Mark finished`() {
        listOf(501, 1_189).forEach { count ->
            val book = booksOf((1..count).map { song("Audiobooks/Long Book/${"%04d".format(it)}.mp3", album = "Long Book", track = it) }, BookMarks()).single()
            assertEquals("$count", true, BookState().finished(book, now = 1).entryOf(book)?.finished)
            assertEquals("$count", true, BookState().markFinished(book).entryOf(book)?.finished)
        }
    }

    // Council r4 (J14): a file renamed in a book still kept in its 4.6.0 pieces keeps their state; a deleted one keeps it too.
    @Test
    fun `a file renamed or deleted in a book kept in its v460 pieces keeps its finished and its place`() {
        val songs = Books460.library.mapIndexed { i, song -> song.copy(ref = song.ref.copy(mediaStoreId = 900L + i)) }
        val state = BooksJson.decode(Books460.json)!!.settled(Library.of(songs, Settings()))
        // Harbour Steps, both discs finished: disc 1's file renamed.
        val disc1 = songs.single { it.path == Books460.steps[0].path }
        val steps = Library.of(songs - disc1 + at(disc1, "Audiobooks/Harbour Steps/Disc 1/01 Harbour.mp3"), Settings()).bookOf(Books460.steps[1].path)!!
        assertEquals(2, steps.parts.size)
        assertEquals(true, state.entryOf(steps)?.finished)
        assertEquals(BookPlace(), state.placeOf(steps))
        assertEquals(listOf(steps.id), state.withPlace(steps, BookPlace(1, 5_000), now = 1).books.keys.filter { "Harbour Steps" in it })
        // Lantern Road at 420000 ms in CD2's second file: that file renamed.
        val cd2 = songs.single { it.path == Books460.road[3].path }
        val road = Library.of(songs - cd2 + at(cd2, "Audiobooks/Lantern Road/CD2/02 Harbour.mp3"), Settings()).bookOf(Books460.road[0].path)!!
        assertEquals(BookPlace(road.parts.indexOfFirst { "02 Harbour" in it.path }, 420_000), state.placeOf(road))
        // A disc 1 file deleted: the place stays, and a book of finished discs stays finished.
        val deleted = Library.of(songs.filter { it.path != Books460.road[1].path }, Settings()).bookOf(Books460.road[0].path)!!
        assertEquals(BookPlace(2, 420_000), state.placeOf(deleted))
        val discs = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/0$it.mp3", album = "Lantern Road", track = it, disc = disc) } }
        val done = BookState(
            (1..2).associate { disc ->
                val id = "${VOLUME}Audiobooks/Lantern Road/CD$disc\u0000Lantern Road"
                id to BookEntry(id, "Lantern Road", "Kit Calloway", discs.drop(2 * disc - 2).take(2).map { it.path }, lastPlayedAt = disc.toLong(), finished = true)
            },
        )
        assertEquals(true, done.entryOf(booksOf(discs - discs[1], BookMarks()).single())?.finished)
    }

    // Council r5 (J17): a one-file 4.6.0 piece keeps its state when its file is replaced in place or moved up in the book.
    @Test
    fun `a one-file v460 piece keeps its state when its file is replaced in place or moved up within the book`() {
        val songs = Books460.library.mapIndexed { i, song -> song.copy(ref = song.ref.copy(mediaStoreId = 900L + i)) }
        val state = BooksJson.decode(Books460.json)!!.settled(Library.of(songs, Settings()))
        val part2 = songs.single { it.path == Books460.archive[1].path }
        val archive = Library.of(songs - part2 + at(part2, "Audiobooks/The Salt Archive/Part 2.m4b", 990), Settings()).bookOf(part2.path)!!
        assertEquals(BookPlace(1, 3_600_000), state.placeOf(archive))
        assertEquals(1.75f, state.entryOf(archive)?.speed?.speed)
        assertEquals(false, state.entryOf(archive)?.finished)
        val disc1 = songs.single { it.path == Books460.steps[0].path }
        val up = Library.of(songs - disc1 + at(disc1, "Audiobooks/Harbour Steps/01.mp3"), Settings()).bookOf(Books460.steps[1].path)!!
        assertEquals(2, up.parts.size)
        assertEquals(true, state.entryOf(up)?.finished)
        // Into another book's folder: never joins it.
        val away = Library.of(songs - disc1 + at(disc1, "Audiobooks/Lantern Road/01.mp3").copy(album = "Lantern Road"), Settings()).bookOf(Books460.road[0].path)!!
        assertEquals(5, away.parts.size)
        assertEquals(BookPlace(away.parts.indexOfFirst { it.path == Books460.road[3].path }, 420_000), state.placeOf(away))
        assertEquals(false, state.entryOf(away)?.finished)
        assertEquals(1.5f, state.entryOf(away)?.speed?.speed)
    }

    // Council r5 (J18): a file rewritten under a new name and id is no other disc's file of its old name.
    @Test
    fun `a file rewritten under a new name and id never moves the place to another disc's file of its old name`() {
        val road = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/0$it.mp3", album = "Lantern Road", track = it, disc = disc, id = 60L + 10 * disc + it) } }
        val cd1 = "${VOLUME}Audiobooks/Lantern Road/CD1\u0000Lantern Road"
        val state = BookState(
            mapOf(cd1 to BookEntry(cd1, "Lantern Road", "Kit Calloway", road.take(2).map { it.path }, BookPlace(0, 60_000), road[0].path, lastPlayedAt = 1, partIds = listOf(71L, 72L), partSizes = road.take(2).map { it.sizeBytes })),
        )
        val book = booksOf(listOf(at(road[0], "Audiobooks/Lantern Road/CD1/01 Harbour.mp3", 170)) + road.drop(1), BookMarks()).single()
        assertEquals(BookPlace(0, 60_000), state.placeOf(book))
        assertEquals(false, state.entryOf(book)?.finished)
        assertEquals(1L, state.entryOf(book)?.lastPlayedAt)
    }

    // Council r5 (J19), r6 (J21, J22): a split piece's place on a file outside the book is no place in it: the place of
    // another piece in it, else the start; the book stays played.
    @Test
    fun `a split piece played last whose place is on another book's file gives this book no place`() {
        val bee = (1..2).map { song("Audiobooks/Bee/0$it.mp3", album = "Bee", track = it) }
        val wasp = song("Audiobooks/Wasp/01.mp3", album = "Wasp")
        val p2 = BookEntry("p2", "Bee", parts = listOf(bee[1].path, wasp.path), place = BookPlace(1, 90_000), partPath = wasp.path, lastPlayedAt = 2)
        val book = booksOf(bee, BookMarks()).single()
        val both = BookState(mapOf("p1" to BookEntry("p1", "Bee", parts = listOf(bee[0].path), place = BookPlace(0, 5_000), partPath = bee[0].path, lastPlayedAt = 1), "p2" to p2))
        assertEquals(BookPlace(0, 5_000), both.placeOf(book))
        val alone = BookState(mapOf("p2" to p2))
        assertEquals(BookPlace(), alone.placeOf(book))
        assertEquals(2L, alone.entryOf(book)?.lastPlayedAt)
    }

    // Council r6 (J20, J21): a 4.6.0 piece's file moved or renamed with a new id keeps its place, as 4.6.0 kept it.
    @Test
    fun `a v460 piece keeps its place when the file it was in is moved up or renamed with a new id`() {
        val songs = Books460.library.mapIndexed { i, song -> song.copy(ref = song.ref.copy(mediaStoreId = 900L + i)) }
        val state = BooksJson.decode(Books460.json)!!.settled(Library.of(songs, Settings()))
        val cd2 = songs.single { it.path == Books460.road[3].path }
        listOf("Audiobooks/Lantern Road/02.mp3", "Audiobooks/Lantern Road/CD2/02 Harbour.mp3").forEach { path ->
            val road = Library.of(songs - cd2 + at(cd2, path, 990), Settings()).bookOf(Books460.road[0].path)!!
            assertEquals(path, BookPlace(road.parts.indexOfFirst { it.path == VOLUME + path }, 420_000), state.placeOf(road))
            assertEquals(path, 1.5f, state.entryOf(road)?.speed?.speed)
            assertEquals(path, false, state.entryOf(road)?.finished)
            assertTrue(path, state.entryOf(road)?.lastPlayedAt != null)
        }
    }

    // Council r7 (J27): by name and size only onto a file in the book's own folder, never onto another disc's file.
    @Test
    fun `a deleted file never stands in for another disc's file of its name and size`() {
        val road = listOf("CD1/01", "CD1/02", "CD2/01").mapIndexed { i, name -> song("Audiobooks/Lantern Road/$name.mp3", album = "Lantern Road", track = name.last().digitToInt(), disc = name[2].digitToInt(), id = 70L + i) }
        val cd1 = "${VOLUME}Audiobooks/Lantern Road/CD1\u0000Lantern Road"
        val state = BookState(
            mapOf(cd1 to BookEntry(cd1, "Lantern Road", "Kit Calloway", road.take(2).map { it.path }, BookPlace(0, 60_000), road[0].path, lastPlayedAt = 1, partIds = listOf(70L, 71L), partSizes = road.take(2).map { it.sizeBytes })),
        )
        val book = booksOf(road.drop(1), BookMarks()).single()
        assertEquals(BookPlace(book.parts.indexOf(road[1]), 0), state.placeOf(book))
        assertEquals(road[1].path, state.entryOf(book)?.partPath)
    }

    // Council r7 (J29): 4.6.0's placeOf in the folder of the file it was in: the first file not passed, wherever it sorts, past
    // files another entry holds; a new one is the kept one renamed, at the same second.
    @Test
    fun `a file renamed with a new id that now sorts before the parts it passed keeps the place, past another entry's file`() {
        val parts = listOf("01", "02").map { song("Audiobooks/Opening Book/$it.mp3", album = "Opening Book", id = 30L + it.toLong()) }
        val intro = song("Audiobooks/Opening Book/00 Intro.mp3", album = "Opening Book", id = 39)
        val old = BookEntry("old", "Opening Book", "Kit Calloway", parts.map { it.path }, BookPlace(1, 300_000), parts[1].path, lastPlayedAt = 2, partIds = listOf(31L, 32L), partSizes = parts.map { it.sizeBytes })
        val renamed = at(parts[1], "Audiobooks/Opening Book/00 Opening.mp3", 990)
        val book = booksOf(listOf(parts[0], renamed), BookMarks()).single()
        assertEquals(listOf(renamed, parts[0]), book.parts)
        // v4.6.0's placeOf on this: passed 01 and 02, the first part not passed is 00 Opening, new to it: (0, 300000).
        assertEquals(BookPlace(0, 300_000), BookState(mapOf("old" to old)).placeOf(book))
        val withIntro = booksOf(listOf(intro, parts[0], renamed), BookMarks()).single()
        assertEquals(listOf(intro, renamed, parts[0]), withIntro.parts)
        val state = BookState(mapOf("old" to old, "intro" to BookEntry("intro", "Intro", parts = listOf(intro.path), lastPlayedAt = 1, finished = true)))
        assertEquals(BookPlace(withIntro.parts.indexOf(renamed), 300_000), state.placeOf(withIntro))
        assertEquals(renamed.path, state.entryOf(withIntro)?.partPath)
    }

    // Council r7 (J30): each state of 4.6.0's two disc pieces crossed with each change to a file; every row the full read.
    @Test
    fun `v460 disc pieces read the right place, partPath, finished, speed and played time after each change to a file`() {
        val road = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/0$it.mp3", album = "Lantern Road", track = it, disc = disc, id = 60L + 10 * disc + it, durationMs = 1_800_000) } }
        fun piece(disc: Int, played: Long, speed: Float, at: Song? = null, ms: Long = 0) = "${VOLUME}Audiobooks/Lantern Road/CD$disc\u0000Lantern Road".let { id ->
            val files = road.filter { "/CD$disc/" in it.path }
            id to BookEntry(id, "Lantern Road", "Kit Calloway", files.map { it.path }, BookPlace(files.indexOf(at).coerceAtLeast(0), ms), at?.path, Speed(speed), played, at == null, partIds = files.map { it.ref.mediaStoreId }, partSizes = files.map { it.sizeBytes })
        }
        val states = mapOf(
            "A: CD1 finished, CD2 played last on its 02" to (mapOf(piece(1, 10, 1.25f), piece(2, 20, 1.5f, road[3], 420_000)) to road[3]),
            "B: CD1 played earlier on its 01, CD2 played last on its 02" to (mapOf(piece(1, 10, 1.25f, road[0], 60_000), piece(2, 20, 1.5f, road[3], 420_000)) to road[3]),
            "C: CD1 played on its 01, CD2 never played" to (mapOf(piece(1, 10, 1.25f, road[0], 60_000)) to road[0]),
            "D: both discs finished" to (mapOf(piece(1, 10, 1.25f), piece(2, 20, 1.5f)) to road[3]),
            "E: B, the change to CD1's 01, played earlier" to (mapOf(piece(1, 10, 1.25f, road[0], 60_000), piece(2, 20, 1.5f, road[3], 420_000)) to road[0]),
            "F: C, the change to CD2's 01, never played" to (mapOf(piece(1, 10, 1.25f, road[0], 60_000)) to road[2]),
        )
        fun rel(song: Song) = song.path.removePrefix(VOLUME)
        val same = "renamed, same id"
        val renamedNew = "renamed, new id"
        val upNew = "moved up to the book's folder, new id"
        val upSame = "moved up to the book's folder, same id"
        val disc3 = "moved into another disc folder, same id"
        val deleted = "deleted"
        val replaced = "replaced in place, new id"
        val events: Map<String, (Song) -> Song?> = mapOf(
            same to { song -> at(song, rel(song).replace(".mp3", " Harbour.mp3")) },
            renamedNew to { song -> at(song, rel(song).replace(".mp3", " Harbour.mp3"), 990) },
            upNew to { song -> at(song, "Audiobooks/Lantern Road/${song.fileName}", 990) },
            upSame to { song -> at(song, "Audiobooks/Lantern Road/${song.fileName}") },
            disc3 to { song -> at(song, "Audiobooks/Lantern Road/CD3/${song.fileName}") },
            deleted to { _ -> null },
            replaced to { song -> at(song, rel(song), 990) },
        )
        // (state, event) to (the file the place is on, NEW for the changed file, null for the start), ms, finished, speed, played, why.
        val new = "NEW"
        data class Row(val state: String, val event: String, val at: String?, val ms: Long, val finished: Boolean, val speed: Float, val played: Long, val why: String)
        val a = states.keys.elementAt(0)
        val b = states.keys.elementAt(1)
        val c = states.keys.elementAt(2)
        val rows = listOf(
            Row(a, same, new, 420_000, false, 1.5f, 20, "its id follows the rename"),
            Row(a, renamedNew, new, 420_000, false, 1.5f, 20, "4.6.0's rule: the first file not passed in its folder is new to it, the kept one renamed"),
            Row(a, upNew, new, 420_000, false, 1.5f, 20, "name and size: the one free file, in the book's folder (J20)"),
            Row(a, upSame, new, 420_000, false, 1.5f, 20, "its id"),
            Row(a, disc3, new, 420_000, false, 1.5f, 20, "its id"),
            Row(a, deleted, null, 0, false, 1.5f, 20, "nothing after it in its folder and no other place: the start, still played (J22); 4.6.0 went to the disc's end"),
            Row(a, replaced, rel(road[3]), 420_000, false, 1.5f, 20, "its path"),
            Row(b, same, new, 420_000, false, 1.5f, 20, "its id follows the rename"),
            Row(b, renamedNew, new, 420_000, false, 1.5f, 20, "CD2, played last, gives a place by 4.6.0's rule before CD1's older one (J26)"),
            Row(b, upNew, new, 420_000, false, 1.5f, 20, "name and size, the one free file in the book's folder"),
            Row(b, upSame, new, 420_000, false, 1.5f, 20, "its id"),
            Row(b, disc3, new, 420_000, false, 1.5f, 20, "its id"),
            Row(b, deleted, rel(road[0]), 60_000, false, 1.5f, 20, "CD2 gives no place: CD1's, played before (J21a); speed and time of the one played last"),
            Row(b, replaced, rel(road[3]), 420_000, false, 1.5f, 20, "its path"),
            Row(c, same, new, 60_000, false, 1.25f, 10, "its id follows the rename"),
            Row(c, renamedNew, new, 60_000, false, 1.25f, 10, "4.6.0's rule in CD1: the renamed file, never CD2's 01.mp3 (J18)"),
            Row(c, upNew, rel(road[1]), 0, false, 1.25f, 10, "three free files, so no name and size; 4.6.0's rule in CD1: its next part, at its start"),
            Row(c, upSame, new, 60_000, false, 1.25f, 10, "its id"),
            Row(c, disc3, new, 60_000, false, 1.25f, 10, "its id"),
            Row(c, deleted, rel(road[1]), 0, false, 1.25f, 10, "4.6.0's rule in CD1: its next part, at its start"),
            Row(c, replaced, rel(road[0]), 60_000, false, 1.25f, 10, "its path"),
        ) + events.keys.flatMap { event ->
            listOf(
                Row(states.keys.elementAt(3), event, null, 0, true, 1.5f, 20, "finished: every file left was, and a file found nowhere may be the new one"),
                Row(states.keys.elementAt(4), event, rel(road[3]), 420_000, false, 1.5f, 20, "CD2, played last, keeps its place"),
                Row(states.keys.elementAt(5), event, rel(road[0]), 60_000, false, 1.25f, 10, "the place is on CD1, untouched"),
            )
        }
        assertEquals(42, rows.size)
        val wrong = rows.mapNotNull { row ->
            val (entries, target) = states.getValue(row.state)
            val changed = events.getValue(row.event)(target)
            val book = booksOf(road - target + listOfNotNull(changed), BookMarks()).single()
            val state = BookState(entries)
            val path = when (row.at) { null -> null; new -> changed!!.path; else -> VOLUME + row.at }
            val expected = listOf(path?.let { p -> BookPlace(book.parts.indexOfFirst { it.path == p }, row.ms) } ?: BookPlace(), path, row.finished, row.speed, row.played)
            val entry = state.entryOf(book)
            val actual = listOf(state.placeOf(book), entry?.partPath, entry?.finished, entry?.speed?.speed, entry?.lastPlayedAt)
            "${row.state} / ${row.event}: expected $expected, was $actual (${row.why})".takeIf { expected != actual }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    // Council r6 (J23): a piece found by its ids joins only from the book's folder or a disc folder in it.
    @Test
    fun `a book in a subfolder moved up into another book's folder never joins it`() {
        val shelf = (1..2).map { song("Audiobooks/Shelf/0$it.mp3", album = null, track = it, id = 40L + it, durationMs = 20_000_000) }
        val y = (1..2).map { song("Audiobooks/Shelf/Y/y$it.mp3", album = null, track = it, id = 50L + it, durationMs = 20_000_000) }
        val state = BookState().withPlace(booksOf(shelf, BookMarks()).single(), BookPlace(0, 5_000), now = 1)
            .withPlace(booksOf(y, BookMarks()).single(), BookPlace(1, 70_000), now = 2)
        val moved = booksOf(shelf + y.map { at(it, "Audiobooks/Shelf/${it.fileName}") }, BookMarks()).single()
        assertEquals(4, moved.parts.size)
        assertEquals(BookPlace(0, 5_000), state.placeOf(moved))
    }

    // Council r4 (J16): by name and size only among files no entry holds, so another disc's file of that name never stands in.
    @Test
    fun `a renamed file with a new id never takes another disc's file of its name and size`() {
        val road = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/0$it.mp3", album = "Lantern Road", track = it, disc = disc, id = 60L + 10 * disc + it) } }
        val book = booksOf(road, BookMarks()).single()
        val renamed = booksOf(road.drop(1) + at(road[0], "Audiobooks/Lantern Road/CD1/01 Harbour.mp3", 170), BookMarks()).single()
        assertEquals(true, BookState().markFinished(book).entryOf(renamed)?.finished)
        val playing = BookState().withPlace(book, BookPlace(0, 60_000), now = 1)
        assertEquals(BookPlace(renamed.parts.indexOfFirst { "01 Harbour" in it.path }, 60_000), playing.placeOf(renamed))
        // CD1's 01.mp3 moved up with its id and CD2's deleted: that one is found nowhere, so a new file may be it.
        val moved = booksOf(listOf(at(road[0], "Audiobooks/Lantern Road/01.mp3"), road[1], road[3], song("Audiobooks/Lantern Road/CD2/03.mp3", album = "Lantern Road", track = 3, disc = 2)), BookMarks()).single()
        assertEquals(true, BookState().markFinished(book).entryOf(moved)?.finished)
        // The file it was in renamed, and a new file before it: the place follows the renamed one.
        val later = booksOf(road.take(3) + at(road[3], "Audiobooks/Lantern Road/CD2/02 Harbour.mp3") + song("Audiobooks/Lantern Road/CD1/03.mp3", album = "Lantern Road", track = 3, disc = 1), BookMarks()).single()
        assertEquals(BookPlace(later.parts.indexOfFirst { "02 Harbour" in it.path }, 420_000), BookState().withPlace(book, BookPlace(3, 420_000), now = 1).placeOf(later))
        // CD1's 01.mp3 deleted and its id given again to 02.mp3, which an entry holds: 01.mp3 is found nowhere.
        val reused = booksOf(listOf(at(road[1], "Audiobooks/Lantern Road/CD1/02.mp3", 71)) + road.drop(2) + song("Audiobooks/Lantern Road/CD2/03.mp3", album = "Lantern Road", track = 3, disc = 2), BookMarks()).single()
        assertEquals(true, BookState().markFinished(book).entryOf(reused)?.finished)
    }

    // Books audit B3-B7, hub: books json from 4.6.0 under today's grouping.
    @Test
    fun `books json from v460 keeps every place, speed, finished and mark under today's grouping, and keeps the entries no book maps to`() {
        val kept = BooksJson.decode(Books460.json)!!
        assertEquals(13, kept.books.size)
        Books460.assertKept(kept)
        // Each book's next change keeps what it read: the entries it merged gone, a split one and those it does not use kept.
        val library = Library.of(Books460.library, Settings(), kept.marks)
        val changed = library.books.fold(kept.settled(library)) { state, book -> state.withSpeed(book, state.speedOf(book)) }
        Books460.assertKept(changed)
        assertTrue(Books460.gone in changed.books && "odd" in changed.books && "${VOLUME}Audiobooks\u0000" in changed.books)
        assertFalse(changed.books.keys.any { "/CD" in it || it == Books460.archive[0].path || "Download" in it })
    }
}
