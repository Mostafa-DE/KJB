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
    private val library = Library.of(parts + single.parts, Settings())

    @Test
    fun `a place is kept with when it played, and a book never played starts at its start`() {
        assertEquals(BookPlace(), BookState().placeOf(folderBook, library))
        val state = BookState().withPlace(folderBook, BookPlace(1, 20_000), now = 500, library = library, write = PlaceWrite.HEARD)
        val entry = state.entryOf(folderBook, library)!!
        assertEquals(BookPlace(1, 20_000), state.placeOf(folderBook, library))
        assertEquals(parts[1].path, entry.partPath)
        assertEquals(500L, entry.lastPlayedAt)
        assertEquals("Folder Book", entry.title)
        assertEquals(parts.map { it.path }, entry.parts)
    }

    @Test
    fun `the place follows its part by path when parts are added before it, and stands at the end when no part is left after it`() {
        val state = BookState().withPlace(folderBook, BookPlace(1, 20_000), now = 1, library = library, write = PlaceWrite.HEARD)
        val more = Library.of(listOf(song("Audiobooks/Folder Book/0.mp3", album = "Folder Book")) + parts, Settings())
        assertEquals(BookPlace(2, 20_000), state.placeOf(more.books.single(), more))
        val fewer = Library.of(parts.take(1), Settings(), BookMarks(folders = setOf("Audiobooks/Folder Book")))
        assertEquals(BookPlace(0, 60_000), state.placeOf(fewer.books.single(), fewer))
    }

    @Test
    fun `played to its end a book is finished and back at its start, until it plays on past the start`() {
        val done = BookState().withPlace(folderBook, BookPlace(2, 50_000), now = 1, library = library, write = PlaceWrite.HEARD).finished(folderBook, now = 2, library = library)
        assertTrue(done.entryOf(folderBook, library)!!.finished)
        assertEquals(BookPlace(), done.placeOf(folderBook, library))
        // The pause that follows the end keeps the start: still finished.
        assertTrue(done.withPlace(folderBook, BookPlace(), now = 3, library = library, write = PlaceWrite.HEARD).entryOf(folderBook, library)!!.finished)
        assertFalse(done.withPlace(folderBook, BookPlace(0, 15_000), now = 4, library = library, write = PlaceWrite.HEARD).entryOf(folderBook, library)!!.finished)
        val over = done.withPlace(folderBook, BookPlace(1, 5_000), now = 5, library = library, write = PlaceWrite.HEARD).startOver(folderBook, 0, library)
        assertEquals(BookPlace(), over.placeOf(folderBook, library))
        assertFalse(over.entryOf(folderBook, library)!!.finished)
    }

    @Test
    fun `each book has its own speed, a new one 1x`() {
        val state = BookState().withSpeed(single, Speed(1.5f), 0, library)
        assertEquals(Speed(1.5f), state.speedOf(single, library))
        assertEquals(Speed(), state.speedOf(folderBook, library))
        assertEquals(Speed(2f), state.withSpeed(single, Speed(3.7f), 0, library).speedOf(single, library))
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
            .withPlace(folderBook, BookPlace(2, 30_000), now = 1_700, library = library, write = PlaceWrite.HEARD)
            .withSpeed(folderBook, Speed(1.25f, keepPitch = true), 0, library)
            .withChapters(single, "4000:9", listOf(Chapter(0, 4_000, "One"), Chapter(4_000, 8_000, null)), library)
            .finished(single, now = 2_000, library = library)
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
            val alone = Library.of(listOf(song("Audiobooks/$n.m4b", title = "Book $n")), Settings())
            state.withPlace(alone.books.single(), BookPlace(0, 10_000), now = n.toLong(), library = alone, write = PlaceWrite.HEARD)
        }
        assertEquals(BookState.MAX_BOOKS, many.books.size)
        assertFalse(many.books.values.any { it.lastPlayedAt!! < 5 })
        val long = BookState().withChapters(single, "1:1", List(BookState.MAX_CHAPTERS + 10) { Chapter(it * 1_000L, it * 1_000L + 1_000, "x".repeat(300)) }, library)
        val chapters = long.entryOf(single, library)!!.chapters!!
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
        val inSecond = BookState().withPlace(book, BookPlace(1, 41_000), now = 1, library = shelf(road), write = PlaceWrite.HEARD)
        assertEquals(BookPlace(0, 41_000), shelf(road, hidden = listOf(road[0])).let { hid -> inSecond.placeOf(hid.books.single(), hid) })
        val skipped = shelf(road, hidden = listOf(road[1]))
        val noSecond = skipped.books.single()
        assertEquals(BookPlace(1, 0), inSecond.placeOf(noSecond, skipped))
        // It stays there through a change made while the part is hidden (its speed; a lone file's chapters read).
        assertEquals(BookPlace(1, 0), inSecond.withSpeed(noSecond, Speed(1.5f), 0, skipped).placeOf(noSecond, skipped))
        // The last part playing hidden: nothing is left after it, so the book stands at its end.
        val inLast = BookState().withPlace(book, BookPlace(2, 30_000), now = 2, library = shelf(road), write = PlaceWrite.HEARD)
        assertEquals(BookPlace(1, 60_000), shelf(road, hidden = listOf(road[2])).let { hid -> inLast.placeOf(hid.books.single(), hid) })
        // A two-file book down to one file: the same second in the file left, or its start when the other one played.
        val two = shelf(road.take(2)).books.single()
        val oneLeft = shelf(road.take(2), hidden = listOf(road[0]))
        val lone = oneLeft.books.single()
        assertEquals(BookPlace(0, 41_000), BookState().withPlace(two, BookPlace(1, 41_000), now = 3, library = shelf(road.take(2)), write = PlaceWrite.HEARD).placeOf(lone, oneLeft))
        assertEquals(BookPlace(0, 0), BookState().withPlace(two, BookPlace(0, 41_000), now = 3, library = shelf(road.take(2)), write = PlaceWrite.HEARD).placeOf(lone, oneLeft))
    }

    @Test
    fun `a book kept under its file's path, as books json had a lone file, is found and moved to the book's id at its next change`() {
        val path = road[0].path
        val old = BooksJson.decode(
            """{"schemaVersion": 1, "books": [{"id": "$path", "title": "Part 1", "parts": ["$path"], "partIndex": 0, "positionMs": 41000, "partPath": "$path", "speed": {"speed": 1.5}, "lastPlayedAt": 9}]}""",
        )!!
        // A part added beside it since: one folder book now, at the same second of its first part.
        val grown = shelf(road).books.single()
        assertEquals(BookPlace(0, 41_000), old.placeOf(grown, shelf(road)))
        assertEquals(Speed(1.5f), old.speedOf(grown, shelf(road)))
        val moved = old.withPlace(grown, BookPlace(1, 5_000), now = 10, library = shelf(road), write = PlaceWrite.HEARD)
        assertEquals(setOf(grown.id), moved.books.keys)
        assertEquals(Speed(1.5f), moved.speedOf(grown, shelf(road)))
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
        assertEquals(BookPlace(0, 41_000), stale.placeOf(book, shelf(road)))
        assertEquals(Speed(1.5f), stale.speedOf(book, shelf(road)))
        assertFalse(stale.entryOf(book, shelf(road))!!.finished)
        // No folder id: a later part played more recently wins over the first part in play order.
        val parts = BookState(books = mapOf(road[0].path to lone(0, 1_000, played = 3, speed = 1f), road[1].path to lone(1, 2_000, played = 7, speed = 2f)))
        assertEquals(BookPlace(1, 2_000), parts.placeOf(book, shelf(road)))
        assertEquals(Speed(2f), parts.speedOf(book, shelf(road)))
        // Its next change keeps it under its id alone, at the place it read.
        val changed = stale.withSpeed(book, Speed(1.75f), 0, shelf(road))
        assertEquals(setOf(book.id), changed.books.keys)
        assertEquals(BookPlace(0, 41_000), changed.placeOf(book, shelf(road)))
        assertEquals(setOf(book.id), parts.withPlace(book, BookPlace(2, 500), now = 10, library = shelf(road), write = PlaceWrite.HEARD).books.keys)
    }

    @Test
    fun `a book kept under its folder id as written before PF10 is found and moved, never by a book whose files it does not hold`() {
        val book = shelf(road).books.single()
        val old = road[0].path.substringBeforeLast('/') + "/|Lantern Road"
        val state = BookState(books = mapOf(old to BookEntry(old, "Lantern Road", parts = road.map { it.path }, place = BookPlace(1, 5_000), partPath = road[1].path, lastPlayedAt = 9)))
        assertEquals(BookPlace(1, 5_000), state.placeOf(book, shelf(road)))
        assertEquals(setOf(book.id), state.withSpeed(book, Speed(1.5f), 0, shelf(road)).books.keys)
        // Its queue, kept with that id, still names it.
        assertEquals(book, shelf(road).book(old))
        // Two books that had one id then: folder A with album "B/|C", and folder A/|B with album "C". The entry is the one whose files it holds.
        val first = (1..2).map { song("Audiobooks/A/0$it.mp3", album = "B/|C", durationMs = 60_000, id = 60L + it) }
        val second = (1..2).map { song("Audiobooks/A/|B/0$it.mp3", album = "C", durationMs = 60_000, id = 70L + it) }
        val both = shelf(first + second)
        val shared = first[0].path.substringBeforeLast('/') + "/|B/|C"
        val kept = BookState(books = mapOf(shared to BookEntry(shared, "C", parts = second.map { it.path }, place = BookPlace(1, 7_000), partPath = second[1].path, lastPlayedAt = 4)))
        assertEquals(BookPlace(), kept.placeOf(both.bookOf(first[0].path)!!, both))
        assertEquals(BookPlace(1, 7_000), kept.placeOf(both.bookOf(second[0].path)!!, both))
        assertEquals(setOf(shared), kept.withSpeed(both.bookOf(first[0].path)!!, Speed(2f), 0, both).books.keys - both.bookOf(first[0].path)!!.id)
        // A queue kept with it named both: it names neither now.
        assertNull(both.book(shared))
    }

    @Test
    fun `a book down to one file never shows another file's chapters`() {
        val two = road.take(2)
        val first = shelf(two, hidden = listOf(two[1])).books.single()
        val state = BookState().withChapters(first, chaptersStamp(two[0]), listOf(Chapter(0, 30_000, "One")), shelf(two, hidden = listOf(two[1])))
        assertEquals(listOf(Chapter(0, 30_000, "One")), bookChapters(first, state, shelf(two, hidden = listOf(two[1]))))
        val second = shelf(two, hidden = listOf(two[0])).books.single()
        assertEquals(emptyList<Chapter>(), bookChapters(second, state, shelf(two, hidden = listOf(two[0]))))
        assertNull(state.entryOf(second, shelf(two, hidden = listOf(two[0])))?.chaptersStamp)
    }

    // Books audit, red until fixed

    // Books audit B3: a book whose file or folder moved keeps its place and speed, once the library is read.
    @Test
    fun `a book moved to another folder keeps its place and its speed`() {
        val before = song("Download/Lantern Keeper.m4b", title = "Lantern Keeper", durationMs = 36_000_000, id = 77)
        val after = Library.of(listOf(song("Audiobooks/Lantern Keeper.m4b", title = "Lantern Keeper", durationMs = 36_000_000, id = 77)), Settings())
        val state = BookState().withPlace(alone(before), BookPlace(0, 7_800_000), now = 1, library = Library.of(listOf(before), Settings()), write = PlaceWrite.HEARD)
            .withSpeed(alone(before), Speed(1.5f), 0, Library.of(listOf(before), Settings())).settled(after)
        assertEquals(BookPlace(0, 7_800_000), state.placeOf(after.books.single(), after))
        assertEquals(Speed(1.5f), state.speedOf(after.books.single(), after))

        val tales = { folder: String -> Library.of((1..3).map { song("Audiobooks/$folder/0$it.mp3", album = "Tin Roof Tales", durationMs = 600_000, id = 80L + it) }, Settings()) }
        val played = tales("Tin Roof Tales").let { all -> BookState().withPlace(all.books.single(), BookPlace(2, 90_000), now = 1, library = all, write = PlaceWrite.HEARD) }
        val renamed = tales("Tin Roof Tales (2019)")
        assertEquals(BookPlace(2, 90_000), played.settled(renamed).placeOf(renamed.books.single(), renamed))
    }

    private fun alone(song: Song): Book = booksOf(listOf(song), BookMarks()).single()

    private fun at(song: Song, path: String, id: Long? = song.ref.mediaStoreId) = song.copy(ref = SongRef(VOLUME + path, id), folder = path.substringBeforeLast('/') + "/")

    // Books audit B3: by name and size when the ids changed; never when a copy or a second entry could be it.
    @Test
    fun `a moved book with new ids is found by its files' names and sizes, never when a copy or another entry could be it`() {
        val before = song("Download/Quiet Orchard.m4b", durationMs = 36_000_000, id = 5)
        fun library(vararg songs: Song) = Library.of(songs.toList(), Settings())
        val state = BookState().withPlace(alone(before), BookPlace(0, 600_000), now = 1, library = library(before), write = PlaceWrite.HEARD).withSpeed(alone(before), Speed(1.5f), 0, library(before))
        val now = library(at(before, "Audiobooks/Quiet Orchard.m4b", 900))
        val moved = state.settled(now)
        assertEquals(BookPlace(0, 600_000), moved.placeOf(now.books.single(), now))
        assertEquals(Speed(1.5f), moved.speedOf(now.books.single(), now))
        // Kept under the new id alone.
        assertEquals(setOf(now.books.single().id), moved.books.keys)
        // A copy beside the book: the book keeps its own, the copy starts fresh; two copies with the book gone: neither.
        val copy = at(before, "Backup/Quiet Orchard.m4b", 901)
        val beside = library(before, copy)
        assertEquals(listOf(BookPlace(0, 600_000), BookPlace()), listOf(before, copy).map { state.settled(beside).placeOf(beside.bookOf(it.path)!!, beside) })
        val copies = library(now.books.single().parts.single(), copy)
        assertEquals(listOf(BookPlace(), BookPlace()), copies.books.map { state.settled(copies).placeOf(it, copies) })
        // Another size is another file.
        val bigger = library(now.books.single().parts.single().copy(sizeBytes = 4_000_001))
        assertEquals(BookPlace(), state.settled(bigger).placeOf(bigger.books.single(), bigger))
        // Two entries it could be (kept while both files were there): neither.
        val old = at(before, "Old/Quiet Orchard.m4b", 6)
        val twice = state.withPlace(alone(old), BookPlace(0, 9_000), now = 2, library = library(old), write = PlaceWrite.HEARD)
        assertEquals(BookPlace(), twice.settled(now).placeOf(now.books.single(), now))
    }

    // Council r1 (I4): an entry follows only to the one book that holds every file of it still on the phone.
    @Test
    fun `one moved file never carries its book's place, and two books never follow one entry`() {
        val tales = (1..3).map { song("Audiobooks/Tin Roof Tales/0$it.mp3", durationMs = 600_000, id = 70L + it) }
        val orchard = (1..2).map { song("Audiobooks/Quiet Orchard/$it.mp3", durationMs = 600_000, id = 80L + it) }
        val state = Library.of(tales + orchard, Settings()).let { all -> BookState().withPlace(all.bookOf(tales[0].path)!!, BookPlace(2, 90_000), now = 1, library = all, write = PlaceWrite.HEARD) }
        // One file moved into another book's folder: that book starts fresh, the rest keep the place.
        val one = Library.of(tales.take(2) + orchard + at(tales[2], "Audiobooks/Quiet Orchard/03.mp3"), Settings())
        val settled = state.settled(one)
        assertEquals(BookPlace(), settled.placeOf(one.bookOf(orchard[0].path)!!, one))
        assertEquals(BookPlace(1, 600_000), settled.placeOf(one.bookOf(tales[0].path)!!, one))
        // Split into two folders: neither follows, and the entry stays as it was.
        val shelves = tales.take(2).map { at(it, "Audiobooks/Shelf A/${it.fileName}") } + at(tales[2], "Audiobooks/Shelf B/03.mp3")
        val two = Library.of(orchard + shelves, Settings())
        val split = state.settled(two)
        assertEquals(listOf(BookPlace(), BookPlace()), listOf(shelves[0], shelves[2]).map { split.placeOf(two.bookOf(it.path)!!, two) })
        assertEquals(state.books, split.books)
        // Its files with one of another book still played elsewhere: that folder's book is neither's.
        val both = Library.of(tales + orchard, Settings()).let { all -> state.withPlace(all.bookOf(orchard[0].path)!!, BookPlace(1, 5_000), now = 2, library = all, write = PlaceWrite.HEARD) }
        val mixed = tales.map { at(it, "Audiobooks/Shelf C/${it.fileName}") } + at(orchard[0], "Audiobooks/Shelf C/1.mp3") + orchard[1]
        val shelf = Library.of(mixed, Settings())
        assertEquals(BookPlace(), both.settled(shelf).placeOf(shelf.bookOf(mixed[0].path)!!, shelf))
    }

    // Council r2 (J5): an entry follows only to a book of its own files, none other.
    @Test
    fun `an entry never follows into a book that holds files not its own`() {
        val tales = (1..3).map { song("Audiobooks/Tin Roof Tales/0$it.mp3", durationMs = 600_000, id = 70L + it) }
        val orchard = (1..2).map { song("Audiobooks/Quiet Orchard/$it.mp3", durationMs = 600_000, id = 80L + it) }
        val state = Library.of(tales + orchard, Settings()).let { all -> BookState().withPlace(all.bookOf(tales[0].path)!!, BookPlace(2, 90_000), now = 1, library = all, write = PlaceWrite.HEARD) }
        // Two files deleted, the third moved into a book never played; then all three moved in beside its files.
        listOf(listOf(at(tales[2], "Audiobooks/Quiet Orchard/03.mp3")), tales.map { at(it, "Audiobooks/Quiet Orchard/${it.fileName}") }).forEach { moved ->
            val now = Library.of(orchard + moved, Settings())
            val settled = state.settled(now)
            assertEquals(BookPlace(), settled.placeOf(now.bookOf(orchard[0].path)!!, now))
            assertEquals(state.books, settled.books)
        }
    }

    // Council r2 (J6): an entry of a volume not mounted now never moves, so the card's copy keeps its state; a copy on another
    // volume only reads it (M14).
    @Test
    fun `an entry of an unmounted card never moves to a copy on the phone, which reads its place`() {
        val card = "/storage/1234-ABCD/"
        fun onCard(song: Song) = song.copy(ref = SongRef(card + song.path.removePrefix(VOLUME), song.ref.mediaStoreId))
        val copy = (1..2).map { song("Audiobooks/Tin Roof Tales/0$it.mp3", durationMs = 600_000, id = 90L + it) }
        val gone = (1..2).map { onCard(song("Audiobooks/Tin Roof Tales/0$it.mp3", durationMs = 600_000, id = 70L + it)) }
        val state = Library.of(gone, Settings()).let { all -> BookState().withPlace(all.books.single(), BookPlace(1, 90_000), now = 1, library = all, write = PlaceWrite.HEARD) }
        val unmounted = Library.of(copy, Settings())
        assertEquals(BookPlace(1, 90_000), state.settled(unmounted).placeOf(unmounted.books.single(), unmounted))
        assertEquals(state.books, state.settled(unmounted).books)
        // With the card mounted and the book gone from it, the copy is where it moved.
        val mounted = Library.of(copy + onCard(song("Music/Harbour Glass/Paper Lantern.mp3", id = 99)), Settings())
        assertEquals(BookPlace(1, 90_000), state.settled(mounted).placeOf(mounted.bookOf(copy[0].path)!!, mounted))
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
        assertEquals(BookPlace(1, 30_000), after.placeOf(book(done[0]), now))
        assertEquals(Speed(1.5f), after.speedOf(book(done[0]), now))
        assertEquals(true, after.entryOf(book(done[3]), now)?.finished)
        assertTrue(now.books.any { kept[0] in it.parts })
        // Moved before the update read them: by the title, author and every file name, though another book has the same names.
        val early = Library.of(done, Settings())
        assertEquals(BookPlace(1, 30_000), read.settled(early).placeOf(early.bookOf(done[0].path)!!, early))
        // A book of that title with other files is another book.
        val more = Library.of(done.take(3) + song("Audiobooks/Done/Lantern Keeper/04.mp3", album = "Lantern Keeper"), Settings())
        assertEquals(BookPlace(), read.settled(more).placeOf(more.bookOf(done[0].path)!!, more))
        // Two books it could be by those: neither.
        val twice = Library.of(done + keeper.map { at(it, "Audiobooks/Copy/Lantern Keeper/${it.fileName}", id = null) }, Settings())
        assertEquals(BookPlace(), read.settled(twice).placeOf(twice.bookOf(done[0].path)!!, twice))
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
        val bookIn = Library.of(discs + notes, Settings())
        val book = bookIn.books.single()
        assertEquals(5, book.parts.size)
        // Council r2 (J2): the part never played is not finished, so neither is the book; at that part's start.
        assertEquals(false, state.entryOf(book, bookIn)?.finished)
        assertEquals(BookPlace(book.parts.indexOf(notes), 0), state.placeOf(book, bookIn))
        // Disc 1 finished, disc 2 never played: at disc 2's start.
        val roadIn = Library.of(discs, Settings())
        val road = roadIn.books.single()
        val first = state.books.filterKeys { "CD1" in it }.let(::BookState)
        assertEquals(false, first.entryOf(road, roadIn)?.finished)
        assertEquals(BookPlace(2, 0), first.placeOf(road, roadIn))
        // Disc 2 played and left unfinished, disc 1 finished after it: at disc 2's place.
        val cd2 = "${VOLUME}Audiobooks/Lantern Road/CD2\u0000Lantern Road"
        val left = BookState(first.books + (cd2 to BookEntry(cd2, "Lantern Road", "Kit Calloway", discs.drop(2).map { it.path }, BookPlace(1, 60_000), partPath = discs[3].path, lastPlayedAt = 0)))
        assertEquals(false, left.entryOf(road, roadIn)?.finished)
        assertEquals(BookPlace(3, 60_000), left.placeOf(road, roadIn))
    }

    // Council r3 (Opus nit 2): a finished book under its own id that takes in a file never played is not finished.
    @Test
    fun `a finished book under its own id that gains a file never played is not finished, at that file's start`() {
        val tagged = (1..2).map { song("Audiobooks/Shelf/Keeper $it.mp3", album = "Lantern Keeper", track = it) }
        val notes = song("Audiobooks/Shelf/Notes.mp3")
        val id = folderBookId("${VOLUME}Audiobooks/Shelf", "Lantern Keeper")
        val state = BookState(mapOf(id to BookEntry(id, "Lantern Keeper", "Kit Calloway", tagged.map { it.path }, lastPlayedAt = 1, finished = true)))
        val bookIn = Library.of(tagged + notes, Settings())
        val book = bookIn.books.single()
        assertEquals(id, book.id)
        assertEquals(false, state.entryOf(book, bookIn)?.finished)
        assertEquals(BookPlace(book.parts.indexOf(notes), 0), state.placeOf(book, bookIn))
    }

    // Council r4 (J12): a file of a finished book renamed or moved within it is no new file, and a file it cannot tell keeps it finished.
    @Test
    fun `a finished book stays finished when a file of it is renamed or moved within it`() {
        val road = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/${disc}0$it.mp3", album = "Lantern Road", track = it, disc = disc, id = 60L + 10 * disc + it) } }
        val state = BookState().markFinished(booksOf(road, BookMarks()).single(), 0, Library.of(road, Settings()))
        // Renamed in place, the same id.
        val renamedIn = Library.of(road.take(3) + at(road[3], "Audiobooks/Lantern Road/CD2/202 Harbour.mp3"), Settings())
        val renamed = renamedIn.books.single()
        assertEquals(true, state.entryOf(renamed, renamedIn)?.finished)
        // Moved out of its disc folder into the book's folder, with a new id: by its name and size, the one file no entry holds.
        val movedIn = Library.of(road - road[1] + at(road[1], "Audiobooks/Lantern Road/102.mp3", 160), Settings())
        val moved = movedIn.books.single()
        assertEquals(4, moved.parts.size)
        assertEquals(true, state.entryOf(moved, movedIn)?.finished)
        assertEquals(BookPlace(), state.placeOf(moved, movedIn))
        val at102 = BookState().withPlace(booksOf(road, BookMarks()).single(), BookPlace(1, 30_000), now = 1, library = Library.of(road, Settings()), write = PlaceWrite.HEARD)
        assertEquals(BookPlace(moved.parts.indexOfFirst { it.path.endsWith("Lantern Road/102.mp3") }, 30_000), at102.placeOf(moved, movedIn))
        assertEquals(false, at102.entryOf(moved, movedIn)?.finished)
        // Council r7 (J28): the match itself; a miss reads the entry as it is, still on CD1's 102.mp3.
        assertEquals("${VOLUME}Audiobooks/Lantern Road/102.mp3", at102.entryOf(moved, movedIn)?.partPath)
        // One file gone and a new one in: it may be that file, so it stays finished.
        val unsureIn = Library.of(road.take(3) + song("Audiobooks/Lantern Road/CD2/notes.mp3", album = "Lantern Road"), Settings())
        val unsure = unsureIn.books.single()
        assertEquals(true, state.entryOf(unsure, unsureIn)?.finished)
        // TEST CHANGED: G5, G1 (b): a file renamed and a new one in a finished disc's folder with its album tag is covered, so still finished.
        val moreIn = Library.of(road.take(3) + at(road[3], "Audiobooks/Lantern Road/CD2/202 Harbour.mp3") + song("Audiobooks/Lantern Road/CD2/notes.mp3", album = "Lantern Road"), Settings())
        val more = moreIn.books.single()
        assertEquals(true, state.entryOf(more, moreIn)?.finished)
    }

    // Council r4 (J13): a book of more files than an entry keeps finishes all the same.
    @Test
    fun `a book of more than 500 files stays finished after its end and after Mark finished`() {
        listOf(501, 1_189).forEach { count ->
            val long = Library.of((1..count).map { song("Audiobooks/Long Book/${"%04d".format(it)}.mp3", album = "Long Book", track = it) }, Settings())
            val book = long.books.single()
            assertEquals("$count", true, BookState().finished(book, now = 1, library = long).entryOf(book, long)?.finished)
            assertEquals("$count", true, BookState().markFinished(book, 0, long).entryOf(book, long)?.finished)
        }
    }

    // Council r4 (J14): a file renamed in a book still kept in its 4.6.0 pieces keeps their state; a deleted one keeps it too.
    @Test
    fun `a file renamed or deleted in a book kept in its v460 pieces keeps its finished and its place`() {
        val songs = Books460.library.mapIndexed { i, song -> song.copy(ref = song.ref.copy(mediaStoreId = 900L + i)) }
        val state = BooksJson.decode(Books460.json)!!.settled(Library.of(songs, Settings()))
        // Harbour Steps, both discs finished: disc 1's file renamed.
        val disc1 = songs.single { it.path == Books460.steps[0].path }
        val harbour = Library.of(songs - disc1 + at(disc1, "Audiobooks/Harbour Steps/Disc 1/01 Harbour.mp3"), Settings())
        val steps = harbour.bookOf(Books460.steps[1].path)!!
        assertEquals(2, steps.parts.size)
        assertEquals(true, state.entryOf(steps, harbour)?.finished)
        assertEquals(BookPlace(), state.placeOf(steps, harbour))
        assertEquals(listOf(steps.id), state.withPlace(steps, BookPlace(1, 5_000), now = 1, library = harbour, write = PlaceWrite.HEARD).books.keys.filter { "Harbour Steps" in it })
        // Lantern Road at 420000 ms in CD2's second file: that file renamed.
        val cd2 = songs.single { it.path == Books460.road[3].path }
        val roadIn = Library.of(songs - cd2 + at(cd2, "Audiobooks/Lantern Road/CD2/02 Harbour.mp3"), Settings())
        val road = roadIn.bookOf(Books460.road[0].path)!!
        assertEquals(BookPlace(road.parts.indexOfFirst { "02 Harbour" in it.path }, 420_000), state.placeOf(road, roadIn))
        // A disc 1 file deleted: the place stays, and a book of finished discs stays finished.
        val deletedIn = Library.of(songs.filter { it.path != Books460.road[1].path }, Settings())
        val deleted = deletedIn.bookOf(Books460.road[0].path)!!
        assertEquals(BookPlace(2, 420_000), state.placeOf(deleted, deletedIn))
        val discs = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/0$it.mp3", album = "Lantern Road", track = it, disc = disc) } }
        val done = BookState(
            (1..2).associate { disc ->
                val id = "${VOLUME}Audiobooks/Lantern Road/CD$disc\u0000Lantern Road"
                id to BookEntry(id, "Lantern Road", "Kit Calloway", discs.drop(2 * disc - 2).take(2).map { it.path }, lastPlayedAt = disc.toLong(), finished = true)
            },
        )
        assertEquals(true, Library.of(discs - discs[1], Settings()).let { left -> done.entryOf(left.books.single(), left) }?.finished)
    }

    // Council r5 (J17): a one-file 4.6.0 piece keeps its state when its file is replaced in place or moved up in the book.
    @Test
    fun `a one-file v460 piece keeps its state when its file is replaced in place or moved up within the book`() {
        val songs = Books460.library.mapIndexed { i, song -> song.copy(ref = song.ref.copy(mediaStoreId = 900L + i)) }
        val state = BooksJson.decode(Books460.json)!!.settled(Library.of(songs, Settings()))
        val part2 = songs.single { it.path == Books460.archive[1].path }
        val archiveIn = Library.of(songs - part2 + at(part2, "Audiobooks/The Salt Archive/Part 2.m4b", 990), Settings())
        val archive = archiveIn.bookOf(part2.path)!!
        assertEquals(BookPlace(1, 3_600_000), state.placeOf(archive, archiveIn))
        assertEquals(1.75f, state.entryOf(archive, archiveIn)?.speed?.speed)
        assertEquals(false, state.entryOf(archive, archiveIn)?.finished)
        val disc1 = songs.single { it.path == Books460.steps[0].path }
        val upIn = Library.of(songs - disc1 + at(disc1, "Audiobooks/Harbour Steps/01.mp3"), Settings())
        val up = upIn.bookOf(Books460.steps[1].path)!!
        assertEquals(2, up.parts.size)
        assertEquals(true, state.entryOf(up, upIn)?.finished)
        // Into another book's folder: never joins it.
        val awayIn = Library.of(songs - disc1 + at(disc1, "Audiobooks/Lantern Road/01.mp3").copy(album = "Lantern Road"), Settings())
        val away = awayIn.bookOf(Books460.road[0].path)!!
        assertEquals(5, away.parts.size)
        assertEquals(BookPlace(away.parts.indexOfFirst { it.path == Books460.road[3].path }, 420_000), state.placeOf(away, awayIn))
        assertEquals(false, state.entryOf(away, awayIn)?.finished)
        assertEquals(1.5f, state.entryOf(away, awayIn)?.speed?.speed)
    }

    // Council r5 (J18): a file rewritten under a new name and id is no other disc's file of its old name.
    @Test
    fun `a file rewritten under a new name and id never moves the place to another disc's file of its old name`() {
        val road = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/0$it.mp3", album = "Lantern Road", track = it, disc = disc, id = 60L + 10 * disc + it) } }
        val cd1 = "${VOLUME}Audiobooks/Lantern Road/CD1\u0000Lantern Road"
        val state = BookState(
            mapOf(cd1 to BookEntry(cd1, "Lantern Road", "Kit Calloway", road.take(2).map { it.path }, BookPlace(0, 60_000), road[0].path, lastPlayedAt = 1, partIds = listOf(71L, 72L), partSizes = road.take(2).map { it.sizeBytes })),
        )
        val bookIn = Library.of(listOf(at(road[0], "Audiobooks/Lantern Road/CD1/01 Harbour.mp3", 170)) + road.drop(1), Settings())
        val book = bookIn.books.single()
        assertEquals(BookPlace(0, 60_000), state.placeOf(book, bookIn))
        assertEquals(false, state.entryOf(book, bookIn)?.finished)
        assertEquals(1L, state.entryOf(book, bookIn)?.lastPlayedAt)
    }

    // Council r5 (J19), r6 (J21, J22): a split piece's place on a file outside the book is no place in it: the place of
    // another piece in it, else the start; the book stays played.
    @Test
    fun `a split piece played last whose place is on another book's file gives this book no place`() {
        val bee = (1..2).map { song("Audiobooks/Bee/0$it.mp3", album = "Bee", track = it) }
        val wasp = song("Audiobooks/Wasp/01.mp3", album = "Wasp")
        val p2 = BookEntry("p2", "Bee", parts = listOf(bee[1].path, wasp.path), place = BookPlace(1, 90_000), partPath = wasp.path, lastPlayedAt = 2)
        val bookIn = Library.of(bee, Settings())
        val book = bookIn.books.single()
        val both = BookState(mapOf("p1" to BookEntry("p1", "Bee", parts = listOf(bee[0].path), place = BookPlace(0, 5_000), partPath = bee[0].path, lastPlayedAt = 1), "p2" to p2))
        assertEquals(BookPlace(0, 5_000), both.placeOf(book, bookIn))
        val alone = BookState(mapOf("p2" to p2))
        assertEquals(BookPlace(), alone.placeOf(book, bookIn))
        assertEquals(2L, alone.entryOf(book, bookIn)?.lastPlayedAt)
    }

    // Council r6 (J20, J21): a 4.6.0 piece's file moved or renamed with a new id keeps its place, as 4.6.0 kept it.
    @Test
    fun `a v460 piece keeps its place when the file it was in is moved up or renamed with a new id`() {
        val songs = Books460.library.mapIndexed { i, song -> song.copy(ref = song.ref.copy(mediaStoreId = 900L + i)) }
        val state = BooksJson.decode(Books460.json)!!.settled(Library.of(songs, Settings()))
        val cd2 = songs.single { it.path == Books460.road[3].path }
        listOf("Audiobooks/Lantern Road/02.mp3", "Audiobooks/Lantern Road/CD2/02 Harbour.mp3").forEach { path ->
            val roadIn = Library.of(songs - cd2 + at(cd2, path, 990), Settings())
            val road = roadIn.bookOf(Books460.road[0].path)!!
            assertEquals(path, BookPlace(road.parts.indexOfFirst { it.path == VOLUME + path }, 420_000), state.placeOf(road, roadIn))
            assertEquals(path, 1.5f, state.entryOf(road, roadIn)?.speed?.speed)
            assertEquals(path, false, state.entryOf(road, roadIn)?.finished)
            assertTrue(path, state.entryOf(road, roadIn)?.lastPlayedAt != null)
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
        val bookIn = Library.of(road.drop(1), Settings())
        val book = bookIn.books.single()
        assertEquals(BookPlace(book.parts.indexOf(road[1]), 0), state.placeOf(book, bookIn))
        assertEquals(road[1].path, state.entryOf(book, bookIn)?.partPath)
    }

    // Council r7 (J29): 4.6.0's placeOf in the folder of the file it was in: the first file not passed, wherever it sorts, past
    // files another entry holds; a new one is the kept one renamed, at the same second.
    @Test
    fun `a file renamed with a new id that now sorts before the parts it passed keeps the place, past another entry's file`() {
        val parts = listOf("01", "02").map { song("Audiobooks/Opening Book/$it.mp3", album = "Opening Book", id = 30L + it.toLong()) }
        val intro = song("Audiobooks/Opening Book/00 Intro.mp3", album = "Opening Book", id = 39)
        val old = BookEntry("old", "Opening Book", "Kit Calloway", parts.map { it.path }, BookPlace(1, 300_000), parts[1].path, lastPlayedAt = 2, partIds = listOf(31L, 32L), partSizes = parts.map { it.sizeBytes })
        val renamed = at(parts[1], "Audiobooks/Opening Book/00 Opening.mp3", 990)
        val bookIn = Library.of(listOf(parts[0], renamed), Settings())
        val book = bookIn.books.single()
        assertEquals(listOf(renamed, parts[0]), book.parts)
        // v4.6.0's placeOf on this: passed 01 and 02, the first part not passed is 00 Opening, new to it: (0, 300000).
        assertEquals(BookPlace(0, 300_000), BookState(mapOf("old" to old)).placeOf(book, bookIn))
        val withIntroIn = Library.of(listOf(intro, parts[0], renamed), Settings())
        val withIntro = withIntroIn.books.single()
        assertEquals(listOf(intro, renamed, parts[0]), withIntro.parts)
        val state = BookState(mapOf("old" to old, "intro" to BookEntry("intro", "Intro", parts = listOf(intro.path), lastPlayedAt = 1, finished = true)))
        assertEquals(BookPlace(withIntro.parts.indexOf(renamed), 300_000), state.placeOf(withIntro, withIntroIn))
        assertEquals(renamed.path, state.entryOf(withIntro, withIntroIn)?.partPath)
    }

    // Council r6 (J23): a piece found by its ids joins only from the book's folder or a disc folder in it.
    @Test
    fun `a book in a subfolder moved up into another book's folder never joins it`() {
        val shelf = (1..2).map { song("Audiobooks/Shelf/0$it.mp3", album = null, track = it, id = 40L + it, durationMs = 20_000_000) }
        val y = (1..2).map { song("Audiobooks/Shelf/Y/y$it.mp3", album = null, track = it, id = 50L + it, durationMs = 20_000_000) }
        val state = BookState().withPlace(booksOf(shelf, BookMarks()).single(), BookPlace(0, 5_000), now = 1, library = Library.of(shelf, Settings()), write = PlaceWrite.HEARD)
            .withPlace(booksOf(y, BookMarks()).single(), BookPlace(1, 70_000), now = 2, library = Library.of(y, Settings()), write = PlaceWrite.HEARD)
        val movedIn = Library.of(shelf + y.map { at(it, "Audiobooks/Shelf/${it.fileName}") }, Settings())
        val moved = movedIn.books.single()
        assertEquals(4, moved.parts.size)
        assertEquals(BookPlace(0, 5_000), state.placeOf(moved, movedIn))
    }

    // Council r4 (J16): by name and size only among files no entry holds, so another disc's file of that name never stands in.
    @Test
    fun `a renamed file with a new id never takes another disc's file of its name and size`() {
        val road = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/0$it.mp3", album = "Lantern Road", track = it, disc = disc, id = 60L + 10 * disc + it) } }
        val bookIn = Library.of(road, Settings())
        val book = bookIn.books.single()
        val library = Library.of(road, Settings())
        val renamedIn = Library.of(road.drop(1) + at(road[0], "Audiobooks/Lantern Road/CD1/01 Harbour.mp3", 170), Settings())
        val renamed = renamedIn.books.single()
        assertEquals(true, BookState().markFinished(book, 0, library).entryOf(renamed, renamedIn)?.finished)
        val playing = BookState().withPlace(book, BookPlace(0, 60_000), now = 1, library = library, write = PlaceWrite.HEARD)
        assertEquals(BookPlace(renamed.parts.indexOfFirst { "01 Harbour" in it.path }, 60_000), playing.placeOf(renamed, renamedIn))
        // CD1's 01.mp3 moved up with its id and CD2's deleted: that one is found nowhere, so a new file may be it.
        val movedIn = Library.of(listOf(at(road[0], "Audiobooks/Lantern Road/01.mp3"), road[1], road[3], song("Audiobooks/Lantern Road/CD2/03.mp3", album = "Lantern Road", track = 3, disc = 2)), Settings())
        val moved = movedIn.books.single()
        assertEquals(true, BookState().markFinished(book, 0, library).entryOf(moved, movedIn)?.finished)
        // The file it was in renamed, and a new file before it: the place follows the renamed one.
        val laterIn = Library.of(road.take(3) + at(road[3], "Audiobooks/Lantern Road/CD2/02 Harbour.mp3") + song("Audiobooks/Lantern Road/CD1/03.mp3", album = "Lantern Road", track = 3, disc = 1), Settings())
        val later = laterIn.books.single()
        assertEquals(BookPlace(later.parts.indexOfFirst { "02 Harbour" in it.path }, 420_000), BookState().withPlace(book, BookPlace(3, 420_000), now = 1, library = library, write = PlaceWrite.HEARD).placeOf(later, laterIn))
        // CD1's 01.mp3 deleted and its id given again to 02.mp3, which an entry holds: 01.mp3 is found nowhere.
        val reusedIn = Library.of(listOf(at(road[1], "Audiobooks/Lantern Road/CD1/02.mp3", 71)) + road.drop(2) + song("Audiobooks/Lantern Road/CD2/03.mp3", album = "Lantern Road", track = 3, disc = 2), Settings())
        val reused = reusedIn.books.single()
        assertEquals(true, BookState().markFinished(book, 0, library).entryOf(reused, reusedIn)?.finished)
    }

    // Books audit B3-B7, hub: books json from 4.6.0 under today's grouping.
    @Test
    fun `books json from v460 keeps every place, speed, finished and mark under today's grouping, and keeps the entries no book maps to`() {
        val kept = BooksJson.decode(Books460.json)!!
        assertEquals(13, kept.books.size)
        Books460.assertKept(kept)
        // Each book's next change keeps what it read: the entries it merged gone, a split one and those it does not use kept.
        val library = Library.of(Books460.library, Settings(), kept.marks)
        val changed = library.books.fold(kept.settled(library)) { state, book -> state.withSpeed(book, state.speedOf(book, library), 0, library) }
        Books460.assertKept(changed)
        assertTrue(Books460.gone in changed.books && "odd" in changed.books && "${VOLUME}Audiobooks\u0000" in changed.books)
        assertFalse(changed.books.keys.any { "/CD" in it || it == Books460.archive[0].path || "Download" in it })
    }

    // Books audit, red until fixed

    // Books audit U11: how many chapters were left out at the cap is kept in books.json with the chapters.
    @Test
    fun `the chapters left out at the cap are kept with the chapters`() {
        val state = BookState().withChapters(single, "1:1", listOf(Chapter(0, 1_000, "One")), library, leftOut = 312)
        assertEquals(312, state.entryOf(single, library)?.chaptersLeftOut)
        assertEquals(state, BooksJson.decode(BooksJson.encode(state)))
        assertEquals(312, BooksJson.decode(BooksJson.encode(state))?.entryOf(single, library)?.chaptersLeftOut)
    }
}
