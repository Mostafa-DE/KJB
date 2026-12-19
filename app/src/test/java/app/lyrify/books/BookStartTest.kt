package app.lyrify.books

import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.StepOut
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.Move
import app.lyrify.player.Openable
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.PlayerCore
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueStorage
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Switched
import app.lyrify.player.campCopy
import app.lyrify.player.campSplit
import app.lyrify.player.openedSong
import app.lyrify.settings.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A book started from anywhere plays as a book (decided 2026-11-22): a list's tap, a queue's song, Resume or Play from
 * start on a book's file plays the book's own queue, as its card on the Books tab does. Made-up names only.
 */
class BookStartTest {
    private val parts = listOf("1", "2", "3").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", durationMs = 600_000) }
    private val orchard = song("Download/Quiet Orchard.m4b", durationMs = 900_000)
    private val lantern = song("Music/Harbour Glass/01 Paper Lantern.mp3", album = "Harbour Glass")
    private val tin = song("Music/Harbour Glass/02 Tin Lighthouse.mp3", album = "Harbour Glass")
    private val library = Library.of(parts + orchard + lantern + tin, Settings())
    private val folderBook = library.bookOf(parts[0].path)!!
    private val oneFile = library.bookOf(orchard.path)!!

    /** Played before: the folder book in its second part, 4 min in; the one-file book 7 min in. */
    private val state = BookState().withPlace(folderBook, BookPlace(1, 240_000), now = 5, library = library, write = PlaceWrite.HEARD).withPlace(oneFile, BookPlace(0, 420_000), now = 6, library = library, write = PlaceWrite.HEARD)

    private val album = QueueSource(SourceKind.ALBUM, "album", "Harbour Glass")
    private val opened = QueueSource(SourceKind.OPENED, "opened", "")
    private val folder = QueueSource(SourceKind.FOLDER, "Audiobooks/Folder Book", "Folder Book")
    private val search = QueueSource(SourceKind.SEARCH, "orchard", "orchard")
    private val playlist = QueueSource(SourceKind.PLAYLIST, "p1", "Road Trip")

    /** Music playing: the album's first song. */
    private val musicPlaying: QueueBook = QueueBook().play(listOf(lantern.ref, tin.ref), 0, album, now = 1).book

    /** [change] of this book as the app makes it: the book's own queue when it starts a book's file. */
    private fun QueueBook.started(change: (QueueBook) -> Switched): QueueBook = asBook(change(this), library, state, now = 10).book

    @Test
    fun `a one-file book started from an opened file, search or a playlist plays its own queue from its place`() {
        listOf(opened to listOf(orchard.ref), search to listOf(lantern.ref, orchard.ref, tin.ref), playlist to listOf(tin.ref, orchard.ref)).forEach { (source, songs) ->
            val start = songs.indexOf(orchard.ref)
            val queue = musicPlaying.started { it.play(songs, start, source, now = 10) }.current!!
            assertEquals(source.kind.name, bookSource(oneFile), queue.source)
            assertTrue(inBook(queue))
            assertEquals(listOf(orchard.path), queue.items.map { it.song.path })
            assertEquals(0, queue.index)
            assertEquals(420_000L, queue.positionMs)
        }
    }

    @Test
    fun `a folder book's part that holds its place, started from its folder or a playlist, plays the book from that place`() {
        listOf(folder to parts.map { it.ref }, playlist to listOf(lantern.ref, parts[1].ref)).forEach { (source, songs) ->
            val start = songs.indexOf(parts[1].ref)
            val queue = musicPlaying.started { it.play(songs, start, source, now = 10) }.current!!
            assertEquals(source.kind.name, bookSource(folderBook), queue.source)
            assertEquals(parts.map { it.path }, queue.items.map { it.song.path })
            assertEquals(1, queue.index)
            assertEquals(240_000L, queue.positionMs)
        }
    }

    @Test
    fun `another part of a folder book starts the book at the start of that part`() {
        listOf(0, 2).forEach { part ->
            val queue = musicPlaying.started { it.play(parts.map { song -> song.ref }, part, folder, now = 10) }.current!!
            assertEquals(bookSource(folderBook), queue.source)
            assertEquals(part, queue.index)
            assertEquals(0L, queue.positionMs)
        }
        assertEquals(BookStart(folderBook, BookPlace(2, 0)), bookStart(parts[2].path, library, state))
        assertEquals(BookStart(folderBook, BookPlace(1, 240_000)), bookStart(parts[1].path, library, state))
        assertEquals(BookStart(oneFile, BookPlace(0, 420_000)), bookStart(orchard.path, library, state))
        // Never played: from its start.
        assertEquals(BookStart(oneFile, BookPlace()), bookStart(orchard.path, library, BookState()))
    }

    @Test
    fun `a book a file manager opens by its own address plays as the book when its name and size are the library file's`() {
        val address = "content://com.example.files.provider/root/Download/Quiet%20Orchard.m4b"
        val all = parts + orchard + lantern + tin
        val found = openedSong(address, all) { Openable(orchard.fileName, orchard.sizeBytes) }!!
        // The library's own file, never a copy: its book, at its place.
        val queue = musicPlaying.started { it.play(listOf(found.ref), 0, opened, now = 10) }.current!!
        assertEquals(bookSource(oneFile), queue.source)
        assertEquals(listOf(orchard.path), queue.items.map { it.song.path })
        assertEquals(420_000L, queue.positionMs)
        // Music found the same way plays as an opened file, the library's own.
        val song = openedSong(address, all) { Openable(tin.fileName, tin.sizeBytes) }!!
        val music = musicPlaying.started { it.play(listOf(song.ref), 0, opened, now = 10) }.current!!
        assertEquals(opened, music.source)
        assertEquals(listOf(tin.path), music.items.map { it.song.path })
    }

    @Test
    fun `music, a copy of an opened file, a book the library has not read yet and a file marked Not a book play as before`() {
        val copy = SongRef("/data/user/0/app.lyrify/cache/opened/1800000000000/0/Quiet Orchard.m4b")
        val notABook = Library.of(parts + orchard + lantern + tin, Settings(), BookMarks(notSongs = setOf(orchard.path)))
        val cases = listOf(
            Triple(listOf(lantern.ref, tin.ref), album, library),
            Triple(listOf(copy), opened, library),
            Triple(listOf(orchard.ref), opened, null),
            Triple(listOf(orchard.ref), opened, notABook),
        )
        cases.forEach { (songs, source, known) ->
            val plain = musicPlaying.play(songs, songs.lastIndex, source, now = 10)
            assertSame(plain, musicPlaying.asBook(plain, known, state, now = 10))
            assertFalse(inBook(plain.book.current))
        }
        assertNull(bookStart(lantern.path, library, state))
        assertNull(bookStart(copy.path, library, state))
        assertNull(bookStart(orchard.path, null, state))
    }

    @Test
    fun `a book's file tapped in a queue, or a queue resumed or played from the start on one, plays the book`() {
        // An "Opened file" queue from before, music first, then the one-file book, left in Recent.
        val mixed = QueueBook().play(listOf(lantern.ref, orchard.ref), 0, opened, now = 1).book
        val mixedId = mixed.currentId!!
        val tapped = mixed.started { it.jump(mixedId, 1, now = 10) }.current!!
        assertEquals(bookSource(oneFile), tapped.source)
        assertEquals(420_000L, tapped.positionMs)

        val left = mixed.jump(mixedId, 1, now = 2).book.play(listOf(tin.ref), 0, album, now = 3).book
        val resumed = left.started { it.resume(mixedId, now = 10) }.current!!
        assertEquals(bookSource(oneFile), resumed.source)
        assertEquals(420_000L, resumed.positionMs)

        val bookFirst = QueueBook().play(listOf(parts[2].ref, lantern.ref), 1, playlist, now = 1).book
        val fromStart = bookFirst.started { it.playFromStart(bookFirst.currentId!!, now = 10) }.current!!
        assertEquals(bookSource(folderBook), fromStart.source)
        assertEquals(2, fromStart.index)
        assertEquals(0L, fromStart.positionMs)

        // A music song of that queue stays music.
        val music = mixed.started { it.jump(mixedId, 0, now = 10) }.current!!
        assertEquals(mixedId, music.id)
        assertFalse(inBook(music))
    }

    @Test
    fun `inside the book's own queue a chapter's part is a plain jump`() {
        val playing = QueueBook().play(parts.map { it.ref }, 1, bookSource(folderBook), now = 1).book.place(1, 100_000)
        val id = playing.currentId!!
        val jumped = playing.started { it.jump(id, 2, now = 10) }
        assertEquals(id, jumped.currentId)
        assertEquals(2, jumped.current!!.index)
        assertEquals(0L, jumped.current!!.positionMs)
        assertEquals(playing.jumps + 1, jumped.jumps)
    }

    @Test
    fun `the book's own queue playing goes on where it is for the part playing, and goes to another part tapped`() {
        val playing = QueueBook().play(parts.map { it.ref }, 1, bookSource(folderBook), now = 1).book.place(1, 100_000)
        val id = playing.currentId!!
        // The part playing, tapped in its folder: it plays on, nothing moved.
        assertSame(playing, playing.started { it.play(parts.map { song -> song.ref }, 1, folder, now = 10) })
        // Another part: the same queue goes there, from its start.
        val other = playing.started { it.play(parts.map { song -> song.ref }, 2, folder, now = 10) }
        assertEquals(id, other.currentId)
        assertEquals(2, other.current!!.index)
        assertEquals(0L, other.current!!.positionMs)
        assertEquals(playing.jumps + 1, other.jumps)
    }

    @Test
    fun `a part taken out of the book's own queue and started again goes back in at its place in that queue`() {
        val playing = QueueBook().play(parts.map { it.ref }, 0, bookSource(folderBook), now = 1).book
        val id = playing.currentId!!
        val without = playing.remove(id, playing.current!!.items[2].uid)!!.book
        // A tap on it in its folder: the same queue, the part back after the ones before it, from its start.
        val tapped = without.started { it.play(parts.map { song -> song.ref }, 2, folder, now = 10) }
        assertEquals(id, tapped.currentId)
        assertEquals(parts.map { it.path }, tapped.current!!.items.map { it.song.path })
        assertEquals(2, tapped.current!!.index)
        assertEquals(0L, tapped.current!!.positionMs)
        // Its bookmark: the same, at the spot.
        val marked = without.toBookmark(parts[2].path, 30_000, library, now = 11)!!.book
        assertEquals(id, marked.currentId)
        assertEquals(parts.map { it.path }, marked.current!!.items.map { it.song.path })
        assertEquals(2, marked.current!!.index)
        assertEquals(30_000L, marked.current!!.positionMs)
    }

    @Test
    fun `a part put back goes after the book's parts before it, one moved with Play next too`() {
        val playing = QueueBook().play(parts.map { it.ref }, 0, bookSource(folderBook), now = 1).book
        val id = playing.currentId!!
        // The second part moved with Play next (it keeps no place in the list), the third taken out.
        val moved = playing.playNext(listOf(parts[1].ref), QueueSource(SourceKind.PICKED, "picked", ""), now = 2)!!.book
        val edited = moved.remove(id, moved.current!!.items[2].uid)!!.book
        val marked = edited.toBookmark(parts[2].path, 30_000, library, now = 11)!!.book
        assertEquals(parts.map { it.path }, marked.current!!.items.map { it.song.path })
        assertEquals(2, marked.current!!.index)
    }

    // The player's chapter Next and Previous, a chapter's tap and the cover's swipe (BC1): a folder book's chapter is its
    // part, so a part taken out of the book's queue goes back in, as a part started again does, and plays from its start.

    @Test
    fun `Next chapter to a part taken out of the book's queue puts it back after the part playing and plays it, up to the last chapter (BC1)`() {
        val playing = QueueBook().play(parts.map { it.ref }, 0, bookSource(folderBook), now = 1).book.place(0, 100_000)
        val id = playing.currentId!!
        // The second and third parts taken out.
        val alone = listOf(1, 2).fold(playing) { queues, gone -> queues.remove(id, queues.current!!.items.first { it.song.path == parts[gone].path }.uid)!!.book }
        val inFirst = bookNow(folderBook, 0, 100_000, BookState(), library)
        val second = alone.toChapter(inFirst, nextChapter(inFirst)!!, library, now = 10).book
        assertEquals(id, second.currentId)
        assertEquals(parts.take(2).map { it.path }, second.current!!.items.map { it.song.path })
        assertEquals(1, second.current!!.index)
        assertEquals(0L, second.current!!.positionMs)
        assertEquals(alone.jumps + 1, second.jumps)
        // From there the last chapter, back at the end.
        val inSecond = bookNow(folderBook, 1, 60_000, BookState(), library)
        val last = second.toChapter(inSecond, nextChapter(inSecond)!!, library, now = 11).book
        assertEquals(id, last.currentId)
        assertEquals(parts.map { it.path }, last.current!!.items.map { it.song.path })
        assertEquals(2, last.current!!.index)
        // The last chapter's Next goes nowhere: nothing to put back.
        assertNull(nextChapter(bookNow(folderBook, 2, 60_000, BookState(), library)))
    }

    @Test
    fun `Previous chapter to a part taken out of the book's queue puts it back before the part playing and plays it, down to the first chapter (BC1)`() {
        val playing = QueueBook().play(parts.map { it.ref }, 2, bookSource(folderBook), now = 1).book
        val id = playing.currentId!!
        // The first and second parts taken out.
        val alone = listOf(0, 1).fold(playing) { queues, gone -> queues.remove(id, queues.current!!.items.first { it.song.path == parts[gone].path }.uid)!!.book }
        // Within 3 s of a part's start Previous goes to the chapter before.
        val inThird = bookNow(folderBook, 2, 1_000, BookState(), library)
        val second = alone.toChapter(inThird, previousChapter(inThird)!!, library, now = 10).book
        assertEquals(id, second.currentId)
        assertEquals(parts.drop(1).map { it.path }, second.current!!.items.map { it.song.path })
        assertEquals(0, second.current!!.index)
        assertEquals(0L, second.current!!.positionMs)
        assertEquals(alone.jumps + 1, second.jumps)
        // From there the first chapter, back at the top.
        val inSecond = bookNow(folderBook, 1, 2_000, BookState(), library)
        val first = second.toChapter(inSecond, previousChapter(inSecond)!!, library, now = 11).book
        assertEquals(id, first.currentId)
        assertEquals(parts.map { it.path }, first.current!!.items.map { it.song.path })
        assertEquals(0, first.current!!.index)
        // The first chapter's Previous, and any Previous past 3 s, stays in the part playing (the player seeks): nothing
        // to put back.
        val inFirst = bookNow(folderBook, 0, 1_000, BookState(), library)
        assertEquals(BookPlace(0, 0), chapterPlace(inFirst, previousChapter(inFirst)!!))
        assertEquals(2, previousChapter(bookNow(folderBook, 2, 5_000, BookState(), library)))
    }

    @Test
    fun `in a one-file book every chapter is in the part playing, so its own queue goes to the chapter's start, nothing put back (BC1)`() {
        val chapters = BookState().withChapters(oneFile, "stamp", listOf(Chapter(0, 300_000, "One"), Chapter(300_000, 600_000, "Two"), Chapter(600_000, 900_000, "Three")), library)
        val playing = QueueBook().play(listOf(orchard.ref), 0, bookSource(oneFile), now = 1).book.place(0, 400_000)
        val now = bookNow(oneFile, 0, 400_000, chapters, library)
        val next = playing.toChapter(now, nextChapter(now)!!, library, now = 10).book
        assertEquals(playing.currentId, next.currentId)
        assertEquals(playing.current!!.items, next.current!!.items)
        assertEquals(600_000L, next.current!!.positionMs)
        assertEquals(now.partIndex, chapterPlace(now, previousChapter(now)!!).partIndex)
    }

    @Test
    fun `the chapter buttons, a chapter's tap and the cover's swipe all go to another part through toChapter (BC1)`() {
        // Unit tests run in the module's folder.
        val books = File("src/main/java/app/lyrify/ui/BooksScreen.kt").readText()
        assertTrue(books.contains("if (place.partIndex == now.partIndex) connection.seekTo(place.positionMs) else connection.toChapter(now, index)"))
        val connection = File("src/main/java/app/lyrify/player/PlayerConnection.kt").readText()
        assertTrue(connection.contains("core.switch { it.toChapter(book, index, library(), core.now()) }"))
        // The chapter buttons and the cover's swipe step through goToChapter, a chapter's tap too.
        assertTrue(books.contains("if (target != null) goToChapter(connection, fresh, target) else if (!forward) connection.seekTo(0)"))
        assertTrue(books.contains("goToChapter(connection, now, index)"))
        // The swipe's cover shows the part the very same step plays.
        val player = File("src/main/java/app/lyrify/ui/PlayerScreen.kt").readText()
        assertTrue(player.contains("ui.book.toChapter(fresh, chapter, ui.library, now = 0)"))
    }

    @Test
    fun `a chapter step stays in the book's queue saved under its id before PF10, as the player plays that queue as the book (BC1)`() {
        // Queues written before PF10 name a folder book by its old id; the library still finds the book by it.
        val old = QueueSource(SourceKind.BOOK, oldFolderBookId(folderBook.id)!!, folderBook.title)
        val playing = QueueBook().play(parts.map { it.ref }, 0, old, now = 1).book
        val id = playing.currentId!!
        val without = playing.remove(id, playing.current!!.items[1].uid)!!.book
        assertEquals(folderBook, playingBook(without.current, library)?.book)
        val inFirst = bookNow(folderBook, 0, 100_000, BookState(), library)
        // The part taken out goes back into that queue and plays; no new queue.
        val second = without.toChapter(inFirst, nextChapter(inFirst)!!, library, now = 10).book
        assertEquals(id, second.currentId)
        assertEquals(old, second.current!!.source)
        assertEquals(parts.map { it.path }, second.current!!.items.map { it.song.path })
        assertEquals(1, second.current!!.index)
        // A part still in it: a jump in the same queue.
        val inSecond = bookNow(folderBook, 1, 60_000, BookState(), library)
        val last = second.toChapter(inSecond, nextChapter(inSecond)!!, library, now = 11).book
        assertEquals(id, last.currentId)
        assertEquals(2, last.current!!.index)
        assertEquals(second.queues.map { it.id }, last.queues.map { it.id })
    }

    @Test
    fun `a bookmark in a book's file plays the book's own queue from that spot, from music or inside the book, never for music`() {
        // From music: the folder book's third part, 2 min in, in the book's own queue, not at the book's place.
        val fromMusic = musicPlaying.toBookmark(parts[2].path, 120_000, library, now = 10)!!.book.current!!
        assertEquals(bookSource(folderBook), fromMusic.source)
        assertEquals(parts.map { it.path }, fromMusic.items.map { it.song.path })
        assertEquals(2, fromMusic.index)
        assertEquals(120_000L, fromMusic.positionMs)
        // The book's own queue playing another part: the same queue goes there, at the bookmark.
        val reading = QueueBook().play(parts.map { it.ref }, 1, bookSource(folderBook), now = 1).book.place(1, 100_000)
        val jumped = reading.toBookmark(parts[0].path, 30_000, library, now = 11)!!.book
        assertEquals(reading.currentId, jumped.currentId)
        assertEquals(0, jumped.current!!.index)
        assertEquals(30_000L, jumped.current!!.positionMs)
        // On the very part it plays: the same queue, at the bookmark, as a jump the player seeks to.
        val here = reading.toBookmark(parts[1].path, 30_000, library, now = 11)!!.book
        assertEquals(reading.currentId, here.currentId)
        assertEquals(1, here.current!!.index)
        assertEquals(30_000L, here.current!!.positionMs)
        assertEquals(reading.jumps + 1, here.jumps)
        // The file playing as music, reached by playing on: the book's own queue, not a seek in the music.
        val asMusic = QueueBook().play(listOf(lantern.ref, parts[0].ref), 1, album, now = 1).book
        assertEquals(bookSource(folderBook), asMusic.toBookmark(parts[0].path, 30_000, library, now = 11)!!.book.current!!.source)
        // The one-file book, at the bookmark rather than its place.
        val single = musicPlaying.toBookmark(orchard.path, 61_000, library, now = 10)!!.book.current!!
        assertEquals(bookSource(oneFile), single.source)
        assertEquals(61_000L, single.positionMs)
        // Music, or a library not read yet: nothing here, the queue playing takes the jump.
        assertNull(musicPlaying.toBookmark(lantern.path, 30_000, library, now = 10))
        assertNull(musicPlaying.toBookmark(orchard.path, 30_000, null, now = 10))
    }

    @Test
    fun `nothing changed is nothing instead, even on an old queue that holds a book's file`() {
        val old = QueueBook().play(listOf(orchard.ref), 0, opened, now = 1).book
        val nothing = old.play(emptyList(), 0, album, now = 10)
        assertSame(nothing, old.asBook(nothing, library, state, now = 10))
        val again = old.resume(old.currentId!!, now = 10)
        assertSame(again, old.asBook(again, library, state, now = 10))
    }

    @Test
    fun `the music left for the book stays in Recent, and the book plays as a book`() {
        val started = musicPlaying.started { it.play(listOf(orchard.ref), 0, opened, now = 10) }
        assertEquals(musicPlaying.currentId, started.recent.first())
        assertEquals(PlayingBook(oneFile, 0), playingBook(started.current, library))
    }

    // A paused "Opened file" queue from before (3.1.1): it goes on as its book

    /** An "Opened file" queue as KJB 3.1.0 left one: [refs], at song [index], [positionMs] in, last played at [at]. */
    private fun openedLeft(refs: List<SongRef>, index: Int, positionMs: Long, at: Long): QueueBook =
        QueueBook().play(refs, index, opened, now = 1).book.place(index, positionMs, at = at)

    private val noCopy: (SongRef) -> Song? = { null }

    /** This book of queues once [openedAsBook] made its Opened file queue its book's; failing when nothing changed. */
    private fun QueueBook.goesOnAsBook(state: BookState, copyOf: (SongRef) -> Song?): QueueBook {
        val switched = openedAsBook(library, state, copyOf, now = 300)
        assertNotNull("nothing changed", switched)
        return switched!!.book
    }

    @Test
    fun `a paused Opened file queue on a library book becomes the book's queue, where it was listened to last`() {
        // Listened to as an opened file after the book's last place in books.json (lastPlayedAt 6): the queue's own place.
        val left = openedLeft(listOf(orchard.ref), 0, 600_000, at = 100)
        val book = left.goesOnAsBook(state, noCopy)
        val queue = book.current!!
        assertEquals(bookSource(oneFile), queue.source)
        assertEquals(listOf(orchard.path), queue.items.map { it.song.path })
        assertEquals(600_000L, queue.positionMs)
        // The Opened file queue is kept in Recent, as any queue left.
        assertEquals(left.currentId, book.recent.first())
        // books.json newer than the queue (played from the Books tab since): the book's own place.
        val later = state.withPlace(oneFile, BookPlace(0, 500_000), now = 200, library = library, write = PlaceWrite.HEARD)
        assertEquals(500_000L, left.goesOnAsBook(later, noCopy).current!!.positionMs)
        // Never played as a book: the queue's place.
        assertEquals(600_000L, left.goesOnAsBook(BookState(), noCopy).current!!.positionMs)
    }

    @Test
    fun `a folder book's part goes on at that part, and a cache copy found by name and size goes on as the library's book`() {
        val folderLeft = openedLeft(listOf(lantern.ref, parts[2].ref), 1, 30_000, at = 100)
        val inParts = folderLeft.goesOnAsBook(state, noCopy).current!!
        assertEquals(bookSource(folderBook), inParts.source)
        assertEquals(2, inParts.index)
        assertEquals(30_000L, inParts.positionMs)
        // books.json newer: where the book was left there, its own part (the second), not the part the queue was on.
        val later = state.withPlace(folderBook, BookPlace(1, 90_000), now = 200, library = library, write = PlaceWrite.HEARD)
        val kept = folderLeft.goesOnAsBook(later, noCopy).current!!
        assertEquals(1, kept.index)
        assertEquals(90_000L, kept.positionMs)
        val copy = SongRef("/data/user/0/app.lyrify/cache/opened/1800000000000/0/Quiet Orchard.m4b")
        val copyLeft = openedLeft(listOf(copy), 0, 700_000, at = 100)
        val found = copyLeft.goesOnAsBook(state, { ref -> orchard.takeIf { ref == copy } }).current!!
        assertEquals(bookSource(oneFile), found.source)
        assertEquals(listOf(orchard.path), found.items.map { it.song.path })
        assertEquals(700_000L, found.positionMs)
    }

    @Test
    fun `music, an unmatched copy, a music queue, a book's own queue and a library not read change nothing`() {
        val copy = SongRef("/data/user/0/app.lyrify/cache/opened/1800000000000/0/Quiet Orchard.m4b")
        assertNull(openedLeft(listOf(tin.ref, orchard.ref), 0, 5_000, at = 100).openedAsBook(library, state, noCopy, now = 300))
        assertNull(openedLeft(listOf(copy), 0, 5_000, at = 100).openedAsBook(library, state, noCopy, now = 300))
        // A music queue that played on into a book's file: out of scope, as it was.
        val album = QueueBook().play(listOf(tin.ref, orchard.ref), 1, playlist, now = 1).book
        assertNull(album.openedAsBook(library, state, noCopy, now = 300))
        val own = QueueBook().play(listOf(orchard.ref), 0, bookSource(oneFile), now = 1).book
        assertNull(own.openedAsBook(library, state, noCopy, now = 300))
        assertNull(openedLeft(listOf(orchard.ref), 0, 5_000, at = 100).openedAsBook(null, state, noCopy, now = 300))
        assertNull(QueueBook().openedAsBook(library, state, noCopy, now = 300))
    }

    @Test
    fun `an Opened file queue on a book resumed from the queues goes on where it was listened to last`() {
        // Listened to as an opened file at 100, after the book's place in books.json (6), then left for music at 150.
        val left = openedLeft(listOf(orchard.ref), 0, 600_000, at = 100)
        val openedId = left.currentId!!
        val music = left.play(listOf(tin.ref), 0, album, now = 150).book
        val resumed = music.resumeAsBook(openedId, library, state, noCopy, now = 300).book.current!!
        assertEquals(bookSource(oneFile), resumed.source)
        assertEquals(600_000L, resumed.positionMs)
        // Played from the Books tab since (200): the book's own place.
        val later = state.withPlace(oneFile, BookPlace(0, 500_000), now = 200, library = library, write = PlaceWrite.HEARD)
        assertEquals(500_000L, music.resumeAsBook(openedId, library, later, noCopy, now = 300).book.current!!.positionMs)
        // Any other queue resumes as Resume does, a book's file in it starting its book (asBook).
        val musicId = music.currentId!!
        val back = music.resumeAsBook(openedId, library, state, noCopy, now = 300).book
        assertEquals(musicId, back.resumeAsBook(musicId, library, state, noCopy, now = 400).book.currentId)
    }

    @Test
    fun `the place an Opened file queue goes on at is written into books json, and music writes nothing`() {
        val converted = openedLeft(listOf(orchard.ref), 0, 600_000, at = 100).goesOnAsBook(state, noCopy)
        val kept = state.keptFor(converted, library, now = 300)
        assertEquals(BookPlace(0, 600_000), kept.placeOf(oneFile, library))
        assertEquals(300L, kept.entryOf(oneFile, library)?.lastPlayedAt)
        // The folder book's other place is left as it was.
        assertEquals(state.placeOf(folderBook, library), kept.placeOf(folderBook, library))
        assertSame(state, state.keptFor(musicPlaying, library, now = 300))
        assertSame(state, state.keptFor(converted, null, now = 300))
        // Resume on the queues pages writes it too.
        val connection = File("src/main/java/app/lyrify/player/PlayerConnection.kt").readText()
        assertTrue(connection.contains("if (core.resumeIntoBook(queueId, library(), bookStore) { path -> library()?.let { OpenedFiles.libraryCopyOf(context, path, it.all) } }) send { it.play() }"))
    }

    @Test
    fun `Resume of an Opened file queue goes to its place though the book's queue stands on that part elsewhere, and a copy found goes on as the book`() {
        val left = openedLeft(listOf(orchard.ref), 0, 600_000, at = 100)
        val openedId = left.currentId!!
        // The book started since at its old place in books.json, not played yet.
        val onIt = left.play(listOf(orchard.ref), 0, bookSource(oneFile), now = 150).book.place(0, 100_000)
        val resumed = onIt.resumeAsBook(openedId, library, state, noCopy, now = 300).book
        assertEquals(bookSource(oneFile), resumed.current!!.source)
        assertEquals(600_000L, resumed.current!!.positionMs)
        assertEquals(onIt.jumps + 1, resumed.jumps)
        // A cache copy left in Recent, matched to the library's book.
        val copy = SongRef("/data/user/0/app.lyrify/cache/opened/1800000000000/0/Quiet Orchard.m4b")
        val copyLeft = openedLeft(listOf(copy), 0, 700_000, at = 100)
        val copyId = copyLeft.currentId!!
        val music = copyLeft.play(listOf(tin.ref), 0, album, now = 150).book
        val found = music.resumeAsBook(copyId, library, state, { ref -> orchard.takeIf { ref == copy } }, now = 300).book.current!!
        assertEquals(bookSource(oneFile), found.source)
        assertEquals(700_000L, found.positionMs)
    }

    /** Queues as a restart reads them: [book] as stored. */
    private class Stored(private val book: QueueBook) : QueueStorage {
        override suspend fun load(): Pair<QueueBook, Repeat> = book to Repeat.OFF

        override suspend fun saveBook(book: QueueBook): Boolean = true

        override suspend fun savePlace(place: PlaybackPlace) = Unit
    }

    /** `books.json` as [state] has it, read when the test scope runs. */
    private fun TestScope.storedBooks(): BookStore = BookStore(object : BookStorage {
        override suspend fun load(): BookState = state

        override suspend fun save(state: BookState): Boolean = true
    }, backgroundScope)

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the service turns a paused Opened file queue into its book once, never while asked to play, and looks up only a copy`() = runTest {
        val left = openedLeft(listOf(orchard.ref), 0, 600_000, at = 100)
        val core = PlayerCore(Stored(left), backgroundScope, wall = { 300 })
        val books = storedBooks()
        runCurrent()
        val asked = mutableListOf<String>()
        val noneFound: suspend (String) -> Song? = { path -> asked += path; null }
        // Asked to play (a headset, Play pressed meanwhile): as it is, until the next pause.
        core.openedIntoBook(library, books, noneFound) { false }
        assertEquals(left.currentId, core.book.value.currentId)
        core.openedIntoBook(library, books, noneFound) { true }
        val queue = core.book.value.current!!
        assertEquals(bookSource(oneFile), queue.source)
        assertEquals(600_000L, queue.positionMs)
        // That place is the book's in books.json now: the Books tab's Continue shows it.
        assertEquals(BookPlace(0, 600_000), books.state.value.placeOf(oneFile, library))
        assertEquals(300L, books.state.value.entryOf(oneFile, library)?.lastPlayedAt)
        // Once: the book's own queue changes nothing more.
        val after = core.book.value
        core.openedIntoBook(library, books, noneFound) { true }
        assertSame(after, core.book.value)
        // The library's file is never looked up as a copy.
        assertTrue(asked.isEmpty())
        // A copy is, and goes on as the library's book.
        val copy = SongRef("/data/user/0/app.lyrify/cache/opened/1800000000000/0/Quiet Orchard.m4b")
        val copyCore = PlayerCore(Stored(openedLeft(listOf(copy), 0, 700_000, at = 100)), backgroundScope, wall = { 300 })
        val copyBooks = storedBooks()
        runCurrent()
        copyCore.openedIntoBook(library, copyBooks, { path -> asked += path; orchard.takeIf { path == copy.path } }) { true }
        assertEquals(listOf(copy.path), asked)
        assertEquals(bookSource(oneFile), copyCore.book.value.current!!.source)
        assertEquals(700_000L, copyCore.book.value.current!!.positionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a conversion asked for before the queues are read waits for them, and still keeps the place in books json`() = runTest {
        val read = CompletableDeferred<Unit>()
        val stored = openedLeft(listOf(orchard.ref), 0, 600_000, at = 100)
        val core = PlayerCore(object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = read.await().let { stored to Repeat.OFF }

            override suspend fun saveBook(book: QueueBook): Boolean = true

            override suspend fun savePlace(place: PlaybackPlace) = Unit
        }, backgroundScope, wall = { 300 })
        val books = storedBooks()
        backgroundScope.launch { core.openedIntoBook(library, books, { null }) { true } }
        runCurrent()
        assertFalse(core.ready.value)
        read.complete(Unit)
        runCurrent()
        assertEquals(bookSource(oneFile), core.book.value.current!!.source)
        assertEquals(BookPlace(0, 600_000), books.state.value.placeOf(oneFile, library))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the service converts as the library is read and at each pause, never while playing, and once`() = runTest {
        val core = PlayerCore(Stored(openedLeft(listOf(orchard.ref), 0, 600_000, at = 100)), backgroundScope, wall = { 300 })
        val books = storedBooks()
        val read = MutableStateFlow<LibraryState>(LibraryState.Loading)
        val paused = MutableStateFlow(false)
        val asked = mutableListOf<String>()
        backgroundScope.launch { core.openedIntoBooks(read, paused, books) { _, path -> asked += path; null } }
        runCurrent()
        read.value = LibraryState.Ready(library)
        runCurrent()
        // Playing: left as it is.
        assertEquals(opened, core.book.value.current!!.source)
        paused.value = true
        runCurrent()
        assertEquals(bookSource(oneFile), core.book.value.current!!.source)
        assertEquals(600_000L, core.book.value.current!!.positionMs)
        assertEquals(BookPlace(0, 600_000), books.state.value.placeOf(oneFile, library))
        // A book's own queue now: a library change or another pause changes nothing; the library's file was never looked up.
        val after = core.book.value
        read.value = LibraryState.Ready(Library.of(parts + orchard + lantern + tin, Settings()))
        paused.value = false
        paused.value = true
        runCurrent()
        assertSame(after, core.book.value)
        assertTrue(asked.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a books json stamp after now gives the place further on, from a far-future stamp or a clock set back a little`() = runTest {
        // Played at 500 s as a book at 1_000, then as an opened file to 600 s at 900 after a clock set back (R11 kept 1_000), or a stamp far ahead.
        listOf(1_000L to 950L, 4_102_444_800_000L to 300L).forEach { (stamp, now) ->
            listOf(500_000L to 600_000L, 700_000L to 700_000L).forEach { (booksPlace, goesOn) ->
                val ahead = state.withPlace(oneFile, BookPlace(0, booksPlace), now = stamp, library = library, write = PlaceWrite.HEARD)
                val core = PlayerCore(Stored(openedLeft(listOf(orchard.ref), 0, 600_000, at = now - 50)), backgroundScope, wall = { now })
                val books = BookStore(object : BookStorage {
                    override suspend fun load(): BookState = ahead

                    override suspend fun save(state: BookState): Boolean = true
                }, backgroundScope)
                runCurrent()
                core.openedIntoBook(library, books, { null }) { true }
                assertEquals("stamp $stamp, books.json at $booksPlace", goesOn, core.book.value.current!!.positionMs)
                assertEquals(BookPlace(0, goesOn), books.state.value.placeOf(oneFile, library))
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `Resume from the queues keeps the place in books json, and gives way to a queue started while a copy is looked up`() = runTest {
        val left = openedLeft(listOf(orchard.ref), 0, 600_000, at = 100)
        val openedId = left.currentId!!
        val core = PlayerCore(Stored(left.play(listOf(tin.ref), 0, album, now = 150).book), backgroundScope, wall = { 300 })
        val books = storedBooks()
        runCurrent()
        assertTrue(core.resumeIntoBook(openedId, library, books) { null })
        assertEquals(bookSource(oneFile), core.book.value.current!!.source)
        assertEquals(BookPlace(0, 600_000), books.state.value.placeOf(oneFile, library))
        // Like any Resume, a queue started for the play counter (LG1), not a song picked.
        assertEquals(Move.START, core.takeMove(core.book.value.current!!.current!!.uid))
        // A copy left in Recent; while it is looked up the user starts music: that music stays, nothing is written.
        val copy = SongRef("/data/user/0/app.lyrify/cache/opened/1800000000000/0/Quiet Orchard.m4b")
        val copyLeft = openedLeft(listOf(copy), 0, 700_000, at = 100)
        val copyId = copyLeft.currentId!!
        val other = PlayerCore(Stored(copyLeft.play(listOf(tin.ref), 0, album, now = 150).book), backgroundScope, wall = { 300 })
        val otherBooks = storedBooks()
        runCurrent()
        val late = other.resumeIntoBook(copyId, library, otherBooks) { other.switch { it.play(parts.map { part -> part.ref }, 0, folder, now = 200) }; orchard }
        assertFalse(late)
        assertEquals(folder, other.book.value.current!!.source)
        assertEquals(state.placeOf(oneFile, library), otherBooks.state.value.placeOf(oneFile, library))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `Auk's Play just for me in Wren's Camp, with no pick their copy is their own, and a cached Opened file's Resume leaves it the Camp's for Rejoin`() = runTest {
        val camp = QueueSource(SourceKind.CAMP, "c", "Wren")
        val copy = SongRef("/data/user/0/app.lyrify/cache/opened/1800000000000/0/Quiet Orchard.m4b")
        val left = openedLeft(listOf(copy), 0, 700_000, at = 100)
        val openedId = left.currentId!!
        val listening = left.play(listOf(lantern.ref, tin.ref), 0, camp, now = 150).book
        val campId = listening.currentId!!
        // Stepped out by the sheet's tap, before it plays the pick.
        var view = CampView(phase = CampPhase.STEPPED_OUT, campId = "c", away = StepOut.OWN)
        fun auk(): PlayerCore {
            var core: PlayerCore? = null
            fun playing(queue: Queue) = queue.id == core?.book?.value?.currentId
            return PlayerCore(Stored(listening), backgroundScope, wall = { 300 }, copy = { campCopy(view, it, playing(it)) }, split = { campSplit(view, it, playing(it)) { "Wren's Camp · 0:00" } }).also { core = it }
        }
        // No pick played: the copy playing is Auk's own queue at once.
        val alone = auk()
        runCurrent()
        alone.ownCopy()
        assertEquals(SourceKind.PICKED, alone.book.value.queue(campId)!!.source.kind)
        // The pick was a Resume of an Opened file still a cache copy: the copy plays on while it is looked up.
        val resumed = auk()
        val books = storedBooks()
        runCurrent()
        val looked = CompletableDeferred<Song?>()
        val resuming = launch { resumed.resumeIntoBook(openedId, library, books) { looked.await() } }
        runCurrent()
        assertEquals(campId, resumed.book.value.currentId)
        looked.complete(orchard)
        runCurrent()
        assertTrue(resuming.isCompleted)
        assertEquals(bookSource(oneFile), resumed.book.value.current!!.source)
        assertEquals(camp, resumed.book.value.queue(campId)!!.source)
        assertNull(resumed.book.value.queue(campId)!!.name)
        // Rejoin: the follower plays the Camp again in the copy Auk left.
        view = CampView(phase = CampPhase.LISTENING, campId = "c")
        resumed.campWrite(Move.PICK) { it.playAlong(lantern.ref, 0, camp, now = 400) }
        assertEquals(campId, resumed.book.value.currentId)
    }

    // Play at an end shown only (X8): CD3 played to track 3 and then deleted, so the book reads the end of CD2, display only

    private val discs = (1..3).map { cd -> (1..4).map { song("Audiobooks/Lantern Road/CD$cd/%02d.mp3".format(it), album = "Lantern Road", track = it, disc = cd, durationMs = 1_800_000) } }
    private val withoutCd3 = Library.of(discs[0] + discs[1], Settings())
    private val lanternRoad = withoutCd3.books.single()
    private val atCd3 = Library.of(discs.flatten(), Settings()).let { all -> BookState().withPlace(all.books.single(), BookPlace(10, 400_000), now = 30, library = all, write = PlaceWrite.HEARD) }

    @Test
    fun `Play at an end shown only plays nothing, and the file of that end tapped or opened plays from where it was, never its end`() {
        val read = atCd3.readOf(lanternRoad, withoutCd3)
        assertEquals(PlaceKind.END_SHOWN, read.kind)
        assertEquals(BookPlace(7, 1_800_000), read.place)
        assertFalse(read.finished)
        assertNull(atCd3.playPlaceOf(lanternRoad, withoutCd3))
        assertEquals(BookStart(lanternRoad, BookPlace(7, 0)), bookStart(discs[1][3].path, withoutCd3, atCd3))
        // Opened before the book's last play (30): not where it was listened to last, yet never the end.
        val left = openedLeft(listOf(discs[1][3].ref), 0, 300_000, at = 10)
        assertEquals(300_000L, left.openedAsBook(withoutCd3, atCd3, noCopy, now = 300)!!.book.current!!.positionMs)
    }

    @Test
    fun `the missing-part notice's Mark finished makes the book Finished, its Start over puts it at the start to play`() {
        val finished = atCd3.markFinished(lanternRoad, 40, withoutCd3).readOf(lanternRoad, withoutCd3)
        assertTrue(finished.finished)
        val over = atCd3.startOver(lanternRoad, 40, withoutCd3)
        val read = over.readOf(lanternRoad, withoutCd3)
        assertFalse(read.finished)
        assertEquals(BookPlace(), read.place)
        assertEquals(BookPlace(), over.playPlaceOf(lanternRoad, withoutCd3))
    }

    @Test
    fun `the service converts before a headset's play gets the queue, and runs the conversion for the paused player`() {
        // Unit tests run in the module's folder.
        val service = File("src/main/java/app/lyrify/player/PlaybackService.kt").readText()
        assertTrue(service.contains("core.openedIntoBook(known, books, { path -> OpenedFiles.libraryCopyOf(this@PlaybackService, path, known.all) }) { !engine.playWhenReady }"))
        // The headset's answer is built from the queue only after this, inside resumption's ready (QueueBridgeTest).
        assertTrue(Regex("ready = \\{[^}]*core\\.ready[\\s\\S]*?core\\.openedIntoBook[\\s\\S]*?\\}\\) \\{ playing\\(\\) \\}").containsMatchIn(service))
        val part = File("src/main/java/app/lyrify/books/BookPlayback.kt").readText()
        assertTrue(part.contains("scope.launch { core.openedIntoBooks(library, paused, store) { known, path -> OpenedFiles.libraryCopyOf(service, path, known.all) } }"))
    }

    @Test
    fun `every list, queue and car start goes through the book check, the Books tab's own start and Shuffle do not`() {
        // Unit tests run in the module's folder.
        val connection = File("src/main/java/app/lyrify/player/PlayerConnection.kt").readText()
        // Play from start and Shuffle note a queue started for the play counter (LG1), the others a pick.
        listOf(
            "switchAsBook { it.play(songs, start, source, core.now()) }",
            "switchAsBook(Move.START) { it.playFromStart(queueId, core.now()) }",
            "switchAsBook { it.jump(queueId, index, core.now()) }",
        ).forEach { start -> assertTrue(start, connection.contains(start)) }
        assertTrue(connection.contains("resuming?.cancel()"))
        assertFalse(connection.contains("core.switch { it.play(songs, start, source"))
        assertTrue(connection.contains("core.switch(Move.START) { it.shuffle(songs, source"))
        assertTrue(connection.contains("core.switch { book -> book.play(songs, start, source, core.now())"))
        val car = File("src/main/java/app/lyrify/auto/CarBrowse.kt").readText()
        assertTrue(car.contains("it.asBook(it.play(play.songs, play.start, play.source, core.now()), data.library, books.value, core.now())"))
        assertTrue(car.contains("it.asBook(it.jump(play.queueId, play.index, core.now()), data.library, books.value, core.now())"))
    }
}
