package app.lyrify.books

import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.FakeExtrasPort
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.PlayerCore
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueStorage
import app.lyrify.player.Repeat
import app.lyrify.player.SkipAmounts
import app.lyrify.player.SleepTimer
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.Settings
import app.lyrify.stats.PlayEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Book mode: its seek jumps, the book playing, the place kept as it plays, and plays never logged. Made-up names only. */
@OptIn(ExperimentalCoroutinesApi::class)
class BookPlaybackTest {
    private val parts = listOf("1", "2", "3").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", durationMs = 600_000) }
    private val music = song("Music/Harbour Glass/01 Paper Lantern.mp3", album = "Harbour Glass")
    private val library = Library.of(parts + music, Settings())
    private val book = library.books.single()

    private fun bookQueue(start: Int = 0): QueueBook = QueueBook().play(parts.map { it.ref }, start, bookSource(book), now = 1).book
    private fun musicQueue(): QueueBook = QueueBook().play(listOf(music.ref), 0, QueueSource(SourceKind.ALBUM, "album", "Harbour Glass"), now = 1).book

    @Test
    fun `a book's queue is book mode, with 30 s jumps whatever the music's Skip amounts`() {
        val playback = PlaybackSettings(skipBackSeconds = 5, skipForwardSeconds = 10)
        assertTrue(inBook(bookQueue().current))
        assertFalse(inBook(musicQueue().current))
        assertFalse(inBook(null))
        assertEquals(SkipAmounts(30_000, 30_000), skipsFor(bookQueue().current, playback))
        assertEquals(SkipAmounts(5_000, 10_000), skipsFor(musicQueue().current, playback))
        assertEquals(QueueSource(SourceKind.BOOK, book.id, "Folder Book"), bookSource(book))
    }

    @Test
    fun `the book playing is the queue's book with the part playing, never music or a song added to it`() {
        val queue = bookQueue(start = 1).current!!
        assertEquals(PlayingBook(book, 1), playingBook(queue, library))
        assertEquals(PlayingBook(book, 2), playingBook(queue, library, uid = queue.items[2].uid))
        assertNull(playingBook(musicQueue().current, library))
        assertNull(playingBook(queue, null))
        val added = QueueBook().play(parts.map { it.ref }, 0, bookSource(book), now = 1).book.playNext(listOf(music.ref), bookSource(book), now = 2)!!.book.current!!
        assertNull(playingBook(added, library, uid = added.items[1].uid))
        // A book gone from the library (its files marked Not a book) plays as music.
        assertNull(playingBook(queue, Library.of(parts, Settings(), BookMarks(notFolders = setOf("Audiobooks/Folder Book")))))
    }

    @Test
    fun `a book's queue plays as a book while the library loads, and once it is read a song added to it does not`() {
        val queue = bookQueue().current!!
        assertTrue(playsAsBook(queue, null, queue.items[0].uid))
        assertTrue(playsAsBook(queue, library, queue.items[0].uid))
        val added = QueueBook().play(parts.map { it.ref }, 0, bookSource(book), now = 1).book.playNext(listOf(music.ref), bookSource(book), now = 2)!!.book.current!!
        assertTrue(playsAsBook(added, null, added.items[1].uid))
        assertFalse(playsAsBook(added, library, added.items[1].uid))
        val songs = musicQueue().current!!
        assertFalse(playsAsBook(songs, null, songs.items[0].uid))
        assertFalse(playsAsBook(songs, library, songs.items[0].uid))
    }

    @Test
    fun `an m4b another app opens plays as its book when it is the library's, a copy as a plain file that keeps nothing`() = runTest {
        val orchard = song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)
        val withOrchard = Library.of(parts + music + orchard, Settings())
        // MediaStore's own address opens the library's file; any other (Files) a copy in KJB's cache (player/OpenedFiles.kt).
        val copy = SongRef("/data/user/0/app.lyrify/cache/opened/1800000000000/Quiet Orchard.m4b")
        val opened = QueueSource(SourceKind.OPENED, "opened", "")
        assertEquals(orchard.path, withOrchard.bookOf(orchard.path)?.id)
        // The library's file plays as its book (BK1, BookStartTest), as the Books tab plays it.
        val own = QueueBook().let { it.asBook(it.play(listOf(orchard.ref), 0, opened, now = 1), withOrchard, BookState(), now = 1) }.book.current!!
        assertTrue(inBook(own))
        assertEquals(PlayingBook(withOrchard.bookOf(orchard.path)!!, 0), playingBook(own, withOrchard))
        // A copy is in no library: a plain file.
        val queue = QueueBook().let { it.asBook(it.play(listOf(copy), 0, opened, now = 1), withOrchard, BookState(), now = 1) }.book.current!!
        assertFalse(inBook(queue))
        assertNull(playingBook(queue, withOrchard))
        assertFalse(playsAsBook(queue, null, queue.items[0].uid))
        assertFalse(playsAsBook(queue, withOrchard, queue.items[0].uid))
        assertNull(withOrchard.bookOf(copy.path))
        // The copy played, paused, stopped and played to its end: books.json gets nothing.
        val run = driving()
        run.playing = playingBook(queue, withOrchard)
        run.driver.songStarted(uid = 1, lap = false, natural = false)
        run.driver.playingChanged(true)
        run.port.positionMs = 40_000
        advanceTimeBy(30_000)
        run.driver.seeked(60_000)
        run.driver.playingChanged(false)
        run.driver.ended()
        run.driver.stopped()
        runCurrent()
        assertTrue(run.store.state.value.books.isEmpty())
    }

    @Test
    fun `End of chapter stops at the end of the chapter playing, in a file with chapters only`() {
        val chapters = listOf(Chapter(0, 4_000, "One"), Chapter(4_000, 8_000, "Two"), Chapter(8_000, 12_000, "Three"))
        assertEquals(SleepTimer.ByChapter(8_000, listOf(4_000, 8_000, 12_000)), sleepToChapterEnd(chapters, 5_000))
        assertEquals(4_000L, sleepToChapterEnd(chapters, 0)?.endMs)
        assertNull(sleepToChapterEnd(emptyList(), 5_000))
    }

    @Test
    fun `a play of a book's part goes to the book log, never the music one, music plays the other way`() {
        val passed = mutableListOf<PlayEvent>()
        val booked = mutableListOf<PlayEvent>()
        val filter = BookPlayFilter({ passed += it }, { booked += it }) { path -> library.bookOf(path) != null }
        val part = parts[0].ref
        filter.onEvent(PlayEvent.Started(1, part, 10, 600_000))
        filter.onEvent(PlayEvent.Position(1, part, 20, 5_000, playing = true))
        filter.onEvent(PlayEvent.Seeked(1, part, 30, 5_000, 60_000))
        filter.onEvent(PlayEvent.Ended(1, part, 40, 61_000))
        filter.onEvent(PlayEvent.Started(2, music.ref, 50, 200_000))
        filter.onEvent(PlayEvent.Ended(2, music.ref, 60, 200_000))
        // The same play id again, now music: its book play ended.
        filter.onEvent(PlayEvent.Started(1, music.ref, 70, 200_000))
        assertEquals(listOf(2L, 2L, 1L), passed.map { it.playId })
        assertEquals(listOf(1L, 1L, 1L, 1L), booked.map { it.playId })
        assertEquals(listOf(10L, 20L, 30L, 40L), booked.map { it.at })
    }

    @Test
    fun `while the library is read a play is a book's by its path or its book's queue, once read by the library`() {
        val orchard = song("Download/Quiet Orchard.m4b", durationMs = 900_000)
        val tagged = song("Music/Night Readings/01 Lantern Keeper.mp3", album = "Night Readings", genre = "Audiobook", durationMs = 900_000)
        val withBooks = Library.of(parts + music + orchard + tagged, Settings())
        val inBookQueue = QueueBook().play(listOf(tagged.ref), 0, bookSource(withBooks.bookOf(tagged.path)!!), now = 1).book.current
        val inMusicQueue = musicQueue().current
        // Not read yet (a cold start): an .m4b or a file in an Audiobooks folder by its path, a book's queue by its source.
        assertTrue(playIsBook(orchard.path, inMusicQueue, null))
        assertTrue(playIsBook(parts[0].path, inMusicQueue, null))
        assertTrue(playIsBook(tagged.path, inBookQueue, null))
        assertFalse(playIsBook(music.path, inMusicQueue, null))
        // Read: the library says, whatever the queue.
        assertTrue(playIsBook(tagged.path, inMusicQueue, withBooks))
        assertTrue(playIsBook(orchard.path, inMusicQueue, withBooks))
        assertFalse(playIsBook(music.path, inBookQueue, withBooks))
        assertFalse(playIsBook(music.path, inMusicQueue, withBooks))
        // A file the library does not have goes by its path, as the lyrics judge it: a cache copy of an .m4b is a book's.
        assertTrue(playIsBook("/data/user/0/app.lyrify/cache/opened/1800000000000/0/Quiet Orchard.m4b", inMusicQueue, withBooks))
        // The play counter and Friends sharing (Huddle) wired to it in the service.
        val service = java.io.File("src/main/java/app/lyrify/player/PlaybackService.kt").readText()
        assertTrue(
            service.contains(
                "BookPlayFilter({ event -> Lyrify.playEvents(this).onEvent(event); shared.onEvent(event) }, { event -> Lyrify.bookEvents(this).onEvent(event) }) { path -> playIsBook(path, core.book.value.current, library.value) }",
            ),
        )
        // The book log: a play counter of its own over a file of its own, which Insights read and nothing else.
        val graph = java.io.File("src/main/java/app/lyrify/stats/PlaysQuery.kt").readText()
        assertTrue(graph.contains("PlayCounter(bookLog(context), share(context)"))
        assertTrue(graph.contains("PlaysDb(context.applicationContext, name = BOOK_PLAYS"))
        assertTrue(graph.contains("books = bookLog(context)"))
    }

    // The place, kept as the book plays

    private class Run(val port: FakeExtrasPort, val store: BookStore, val driver: BookDriver, var playing: PlayingBook?)

    /** [toStart]: what the player does when the driver takes it to a book's start (Start over on the book playing). */
    private fun TestScope.driving(toStart: Run.(Book) -> Unit = {}): Run {
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()
            override suspend fun save(state: BookState): Boolean = true
        }, TestScope(StandardTestDispatcher(testScheduler)))
        val port = FakeExtrasPort().apply { positionMs = 0 }
        lateinit var run: Run
        val driver = BookDriver(port, { run.playing }, { library }, store, { run.toStart(it) }) { testScheduler.currentTime }
        run = Run(port, store, driver, PlayingBook(book, 0))
        backgroundScope.launch { driver.run() }
        runCurrent()
        return run
    }

    @Test
    fun `while a book plays its place is kept every 15 s, and at once on a pause`() = runTest {
        val run = driving()
        run.driver.playingChanged(true)
        run.port.positionMs = 14_000
        advanceTimeBy(14_000)
        runCurrent()
        assertNull(run.store.state.value.entryOf(book, library))
        run.port.positionMs = 15_000
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(BookPlace(0, 15_000), run.store.state.value.placeOf(book, library))
        run.port.positionMs = 21_000
        run.driver.playingChanged(false)
        runCurrent()
        assertEquals(BookPlace(0, 21_000), run.store.state.value.placeOf(book, library))
        assertEquals(testScheduler.currentTime, run.store.state.value.entryOf(book, library)?.lastPlayedAt)
        // Paused: no more saves.
        run.port.positionMs = 99_000
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(21_000L, run.store.state.value.placeOf(book, library).positionMs)
    }

    @Test
    fun `the next part starting by itself is kept, a jump waits for the next save, and the stop keeps it`() = runTest {
        val run = driving()
        run.playing = PlayingBook(book, 1)
        run.port.positionMs = 0
        run.driver.songStarted(uid = 2, lap = false, natural = true)
        runCurrent()
        assertEquals(BookPlace(1, 0), run.store.state.value.placeOf(book, library))
        run.playing = PlayingBook(book, 2)
        run.driver.songStarted(uid = 3, lap = false, natural = false)
        runCurrent()
        assertEquals(BookPlace(1, 0), run.store.state.value.placeOf(book, library))
        run.port.positionMs = 33_000
        run.driver.stopped()
        runCurrent()
        assertEquals(BookPlace(2, 33_000), run.store.state.value.placeOf(book, library))
    }

    @Test
    fun `the book's end makes it finished, back at its start, and music keeps nothing`() = runTest {
        val run = driving()
        run.playing = PlayingBook(book, 2)
        run.port.positionMs = 500_000
        run.driver.playingChanged(false)
        run.playing = PlayingBook(book, 0)
        run.port.positionMs = 0
        run.driver.ended()
        run.driver.playingChanged(false)
        runCurrent()
        assertTrue(run.store.state.value.entryOf(book, library)!!.finished)
        assertEquals(BookPlace(), run.store.state.value.placeOf(book, library))

        val other = driving()
        other.playing = null
        other.driver.playingChanged(true)
        other.driver.playingChanged(false)
        other.driver.ended()
        other.driver.stopped()
        runCurrent()
        assertTrue(other.store.state.value.books.isEmpty())
    }

    @Test
    fun `music started while a book plays keeps the book where it was left, to the second`() = runTest {
        val run = driving()
        run.driver.playingChanged(true)
        run.port.positionMs = 37_000
        advanceTimeBy(7_100)
        runCurrent()
        // A tap on a song: the player is in the music already when it says so.
        run.playing = null
        run.port.positionMs = 0
        run.driver.songStarted(uid = 9, lap = false, natural = false)
        runCurrent()
        assertEquals(BookPlace(0, 37_000), run.store.state.value.placeOf(book, library))
    }

    @Test
    fun `another book started keeps the first where it was left, and the new one waits for its own save`() = runTest {
        val other = booksOf(listOf(song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)), BookMarks()).single()
        val run = driving()
        run.playing = PlayingBook(book, 1)
        run.driver.playingChanged(true)
        run.port.positionMs = 52_000
        advanceTimeBy(3_100)
        runCurrent()
        run.playing = PlayingBook(other, 0)
        run.port.positionMs = 0
        run.driver.songStarted(uid = 7, lap = false, natural = false)
        runCurrent()
        assertEquals(BookPlace(1, 52_000), run.store.state.value.placeOf(book, library))
        assertNull(run.store.state.value.entryOf(other, Library.of(other.parts, Settings())))
    }

    @Test
    fun `a part played to its end into a song added after it keeps the book at its next part, or finished after the last`() = runTest {
        val run = driving()
        run.playing = PlayingBook(book, 1)
        run.driver.playingChanged(true)
        run.port.positionMs = 599_000
        advanceTimeBy(1_100)
        runCurrent()
        run.playing = null
        run.port.positionMs = 0
        run.driver.songStarted(uid = 9, lap = false, natural = true)
        runCurrent()
        assertEquals(BookPlace(2, 0), run.store.state.value.placeOf(book, library))
        assertFalse(run.store.state.value.entryOf(book, library)!!.finished)

        val last = driving()
        last.playing = PlayingBook(book, 2)
        last.driver.playingChanged(true)
        last.port.positionMs = 599_000
        advanceTimeBy(1_100)
        runCurrent()
        last.playing = null
        last.driver.songStarted(uid = 9, lap = false, natural = true)
        runCurrent()
        assertTrue(last.store.state.value.entryOf(book, library)!!.finished)
        assertEquals(BookPlace(), last.store.state.value.placeOf(book, library))
    }

    @Test
    fun `a seek is kept at once, and music started right after it keeps the place it jumped to`() = runTest {
        val run = driving()
        run.driver.playingChanged(true)
        run.port.positionMs = 10_000
        advanceTimeBy(1_100)
        runCurrent()
        run.port.positionMs = 70_000
        run.driver.seeked(70_000)
        runCurrent()
        assertEquals(BookPlace(0, 70_000), run.store.state.value.placeOf(book, library))
        // Back 30 s, then a song at once, before the next look.
        run.port.positionMs = 40_000
        run.driver.seeked(40_000)
        run.playing = null
        run.port.positionMs = 0
        run.driver.songStarted(uid = 9, lap = false, natural = false)
        runCurrent()
        assertEquals(BookPlace(0, 40_000), run.store.state.value.placeOf(book, library))
    }

    @Test
    fun `a song of the queue that is not the book's never moves the book's place`() = runTest {
        val run = driving()
        run.port.positionMs = 42_000
        run.driver.playingChanged(false)
        runCurrent()
        run.playing = null
        run.port.positionMs = 7_000
        run.driver.playingChanged(false)
        runCurrent()
        assertEquals(BookPlace(0, 42_000), run.store.state.value.placeOf(book, library))
        assertEquals(SongRef(parts[0].path, null), parts[0].ref)
    }

    // Council bf1 r1 (B1): Mark finished or Start over on the Books tab while the book is paused at 5:00 of part 2 in the player.
    // Nothing the player writes with nothing heard since is a play: the service's start and stop, a seek, chapter 1, a jump to
    // part 3, a speed change, music. The book keeps the mark, at its start, and its played time, so Insights' finish date stays.
    // A seek is the user's own act, so after a Start over it moves the place (council r2 nit 4), never the played time.
    @Test
    fun `a book paused in the player keeps a Mark finished or a Start over through every write with nothing heard since`() = runTest {
        val marks: List<BookState.(Long) -> BookState> = listOf({ markFinished(book, it, library) }, { startOver(book, it, library) })
        for ((mark, finished) in marks.zip(listOf(true, false))) {
            val run = driving()
            run.playing = PlayingBook(book, 1)
            run.driver.playingChanged(true)
            run.port.positionMs = 300_000
            advanceTimeBy(5_100)
            run.driver.playingChanged(false)
            runCurrent()
            val playedAt = testScheduler.currentTime
            advanceTimeBy(1_000)
            run.store.change { it.mark(testScheduler.currentTime) }
            val writes = listOf<() -> Unit>(
                { run.driver.playingChanged(false) },
                { run.driver.stopped() },
                { run.driver.seeked(330_000) },
                {
                    run.playing = PlayingBook(book, 0)
                    run.driver.songStarted(uid = 1, lap = false, natural = false)
                    run.driver.seeked(0)
                },
                {
                    run.playing = PlayingBook(book, 2)
                    run.port.positionMs = 45_000
                    run.driver.songStarted(uid = 3, lap = false, natural = false)
                    run.driver.stopped()
                },
                {
                    run.store.change { it.withSpeed(book, Speed(1.5f), testScheduler.currentTime, library) }
                    run.driver.stopped()
                },
                {
                    run.playing = null
                    run.driver.songStarted(uid = 9, lap = false, natural = false)
                },
            )
            val reads = writes.map { write ->
                advanceTimeBy(1_000)
                write()
                runCurrent()
                val entry = run.store.state.value.entryOf(book, library)
                Triple(run.store.state.value.placeOf(book, library), entry?.finished, entry?.lastPlayedAt)
            }
            assertEquals(List(writes.size) { i -> Triple(if (!finished && i == 2) BookPlace(1, 330_000) else BookPlace(), finished, playedAt) }, reads)
            // What Insights counts as finished, and when (PlaysQuery.kt).
            val insights = java.io.File("src/main/java/app/lyrify/stats/PlaysQuery.kt").readText()
            assertTrue(insights.contains("books.filter { it.finished && it.id !in superseded }.mapNotNull { it.lastPlayedAt }"))
            val books = run.store.state.value.books.values
            val superseded = books.flatMapTo(HashSet()) { it.supersedes }
            assertEquals(listOfNotNull(playedAt.takeIf { finished }), books.filter { it.finished && it.id !in superseded }.mapNotNull { it.lastPlayedAt })
        }
    }

    // A place the player writes with nothing heard since its last write is kept, as the paused player stands there, but is
    // no play: the played time, which orders Continue, stays the last real listen's.
    @Test
    fun `a seek and a stop with nothing heard keep the place but not the played time`() = runTest {
        val run = driving()
        run.driver.playingChanged(true)
        run.port.positionMs = 60_000
        advanceTimeBy(5_100)
        run.driver.playingChanged(false)
        runCurrent()
        val playedAt = testScheduler.currentTime
        advanceTimeBy(1_000)
        run.driver.seeked(180_000)
        advanceTimeBy(1_000)
        run.port.positionMs = 180_000
        run.driver.stopped()
        runCurrent()
        val entry = run.store.state.value.entryOf(book, library)
        assertEquals(Triple(BookPlace(0, 180_000), false, playedAt), Triple(run.store.state.value.placeOf(book, library), entry?.finished, entry?.lastPlayedAt))
    }

    // A book Finished by playing to its end (on another phone, restored) while the player here stands at 5:00 of part 2: the
    // service's start writes that place with nothing heard. No play: the entry keeps a finished place, the start with no path
    // (W1, G11), and its played time.
    @Test
    fun `a book read Finished keeps its stored start and played time through a place written with nothing heard`() = runTest {
        val run = driving()
        run.store.change { it.finished(book, 5, library) }
        run.playing = PlayingBook(book, 1)
        run.port.positionMs = 300_000
        advanceTimeBy(1_000)
        run.driver.playingChanged(false)
        runCurrent()
        val entry = run.store.state.value.books.values.single()
        assertEquals(listOf(BookPlace(), null, true, 5L), listOf(entry.place, entry.partPath, entry.finished, entry.lastPlayedAt))
    }

    // G12 after a mark: Play heard past the book's start is Listening again, with its place and played time. A pause within
    // the first second of part 1 is at the book's start, so no play: the mark and its played time stay.
    @Test
    fun `after Mark finished a play heard past the book's start is Listening again, one paused within its first second is not`() = runTest {
        val run = driving()
        run.playing = PlayingBook(book, 1)
        run.driver.playingChanged(true)
        run.port.positionMs = 300_000
        advanceTimeBy(5_100)
        run.driver.playingChanged(false)
        runCurrent()
        val playedAt = testScheduler.currentTime
        advanceTimeBy(1_000)
        run.store.change { it.markFinished(book, testScheduler.currentTime, library) }
        run.playing = PlayingBook(book, 0)
        run.port.positionMs = 0
        run.driver.songStarted(uid = 1, lap = false, natural = false)
        run.port.setPlayWhenReady(true)
        run.driver.playingChanged(true)
        run.port.positionMs = 400
        advanceTimeBy(400)
        run.driver.playingChanged(false)
        runCurrent()
        val start = run.store.state.value.entryOf(book, library)
        assertEquals(Triple(BookPlace(), true, playedAt), Triple(run.store.state.value.placeOf(book, library), start?.finished, start?.lastPlayedAt))
        run.port.setPlayWhenReady(true)
        run.driver.playingChanged(true)
        run.port.positionMs = 15_000
        advanceTimeBy(15_000)
        runCurrent()
        val heard = run.store.state.value.entryOf(book, library)
        assertEquals(Triple(BookPlace(0, 15_000), false, testScheduler.currentTime), Triple(run.store.state.value.placeOf(book, library), heard?.finished, heard?.lastPlayedAt))
    }

    // Council bf1 r2 (B1): sound that is not the book's is no play of it. Mark finished with the book paused at 5:00 of part 2;
    // Next to a song added with Play next, played 3 s and paused; Previous back to part 2, paused; KJB swiped away.
    @Test
    fun `a Play next song heard after Mark finished is no play of the book, back on it through the service's stop`() = runTest {
        val run = driving()
        run.playing = PlayingBook(book, 1)
        run.port.positionMs = 300_000
        run.driver.playingChanged(true)
        advanceTimeBy(5_100)
        run.port.setPlayWhenReady(false)
        run.driver.playingChanged(false)
        runCurrent()
        val playedAt = testScheduler.currentTime
        advanceTimeBy(1_000)
        run.store.change { it.markFinished(book, testScheduler.currentTime, library) }
        runCurrent()
        run.playing = null
        run.port.positionMs = 0
        run.driver.songStarted(uid = 9, lap = false, natural = false)
        run.port.setPlayWhenReady(true)
        run.driver.playingChanged(true)
        run.port.positionMs = 3_000
        advanceTimeBy(3_000)
        run.port.setPlayWhenReady(false)
        run.driver.playingChanged(false)
        run.playing = PlayingBook(book, 1)
        run.port.positionMs = 300_000
        run.driver.songStarted(uid = 2, lap = false, natural = false)
        advanceTimeBy(1_000)
        run.driver.stopped()
        runCurrent()
        val entry = run.store.state.value.entryOf(book, library)
        assertEquals(Triple(BookPlace(), true, playedAt), Triple(run.store.state.value.placeOf(book, library), entry?.finished, entry?.lastPlayedAt))
    }

    // Council bf1 r2 (B1), the Opened file: part 2's file opened from a file manager plays 20 s as music to the driver, is
    // paused and goes on as the book (openedIntoBook keeps that real listen, keptFor). Mark finished, then KJB swiped away.
    @Test
    fun `an Opened file of the book heard, then the book Mark finished, stays Finished through the service's stop`() = runTest {
        val run = driving()
        run.playing = null
        run.port.positionMs = 280_000
        run.driver.playingChanged(true)
        run.port.positionMs = 300_000
        advanceTimeBy(20_000)
        run.port.setPlayWhenReady(false)
        run.driver.playingChanged(false)
        runCurrent()
        run.store.change { it.keptFor(bookQueue(1).place(1, 300_000), library, testScheduler.currentTime) }
        run.playing = PlayingBook(book, 1)
        run.driver.songStarted(uid = 2, lap = false, natural = false)
        runCurrent()
        val playedAt = run.store.state.value.entryOf(book, library)?.lastPlayedAt
        advanceTimeBy(1_000)
        run.store.change { it.markFinished(book, testScheduler.currentTime, library) }
        runCurrent()
        advanceTimeBy(1_000)
        run.driver.stopped()
        runCurrent()
        val entry = run.store.state.value.entryOf(book, library)
        assertEquals(listOf(BookPlace(), true, playedAt), listOf(run.store.state.value.placeOf(book, library), entry?.finished, entry?.lastPlayedAt))
    }

    // Council bf1 r2 (B2), lead ruling (a): Mark finished on the book playing pauses the player, a finished book having nothing
    // left to play, and only sound after the mark counts. The engine tells the pause once (CrossfadeEngine tells a change
    // only), after a look of the driver's while it still sounds.
    @Test
    fun `Mark finished on the book playing pauses the player, and the pause the engine then tells keeps it Finished`() = runTest {
        val run = driving()
        run.playing = PlayingBook(book, 1)
        run.port.positionMs = 300_000
        run.driver.playingChanged(true)
        advanceTimeBy(17_100)
        runCurrent()
        val playedAt = run.store.state.value.entryOf(book, library)?.lastPlayedAt
        run.store.change { it.markFinished(book, testScheduler.currentTime, library) }
        runCurrent()
        val paused = !run.port.playing
        advanceTimeBy(1_000)
        run.driver.playingChanged(false)
        runCurrent()
        val entry = run.store.state.value.entryOf(book, library)
        assertEquals(listOf(true, BookPlace(), true, playedAt), listOf(paused, run.store.state.value.placeOf(book, library), entry?.finished, entry?.lastPlayedAt))
    }

    // Council bf1 r2 (B2): Start over on the book playing takes the player to the book's start, still playing, so the next
    // 15 s save keeps the start, never the place it was at before.
    @Test
    fun `Start over on the book playing takes the player to its start, and the next save keeps the start`() = runTest {
        val run = driving { started ->
            playing = PlayingBook(started, 0)
            port.positionMs = 0
            driver.songStarted(uid = 1, lap = false, natural = false)
        }
        run.playing = PlayingBook(book, 1)
        run.port.positionMs = 300_000
        run.driver.playingChanged(true)
        advanceTimeBy(17_100)
        runCurrent()
        run.store.change { it.startOver(book, testScheduler.currentTime, library) }
        runCurrent()
        advanceTimeBy(15_000)
        runCurrent()
        val entry = run.store.state.value.entryOf(book, library)
        assertEquals(listOf(BookPlace(), false, true), listOf(run.store.state.value.placeOf(book, library), entry?.finished, run.port.playing))
    }

    // Council bf1 r2 (Grok 4): after Mark finished on the book playing, Play from the Books tab starts it at its start; heard
    // 2 s, past the book's first second, it is Listening again (G12).
    @Test
    fun `after Mark finished on the book playing, Play heard 2 s from its start is Listening again`() = runTest {
        val run = driving()
        run.playing = PlayingBook(book, 1)
        run.port.positionMs = 300_000
        run.driver.playingChanged(true)
        advanceTimeBy(17_100)
        run.store.change { it.markFinished(book, testScheduler.currentTime, library) }
        runCurrent()
        run.port.setPlayWhenReady(false)
        run.driver.playingChanged(false)
        advanceTimeBy(5_000)
        run.playing = PlayingBook(book, 0)
        run.port.positionMs = 0
        run.driver.songStarted(uid = 1, lap = false, natural = false)
        run.port.setPlayWhenReady(true)
        run.driver.playingChanged(true)
        run.port.positionMs = 2_000
        advanceTimeBy(2_000)
        run.driver.playingChanged(false)
        runCurrent()
        val entry = run.store.state.value.entryOf(book, library)
        assertEquals(Triple(BookPlace(0, 2_000), false, testScheduler.currentTime), Triple(run.store.state.value.placeOf(book, library), entry?.finished, entry?.lastPlayedAt))
    }

    // Council bf1 r2 (B1): part 2 played to its end into a song added with Play next, still sounding; Mark finished on the
    // Books tab while that song plays; Previous back to the book, paused; KJB swiped away. Nothing of the book was heard since.
    @Test
    fun `Mark finished while a Play next song plays on from the book is no play of the book, back on it through the service's stop`() = runTest {
        val run = driving()
        run.playing = PlayingBook(book, 1)
        run.port.positionMs = 595_000
        run.driver.playingChanged(true)
        advanceTimeBy(5_100)
        run.playing = null
        run.port.positionMs = 0
        run.driver.songStarted(uid = 9, lap = false, natural = true)
        runCurrent()
        val playedAt = run.store.state.value.entryOf(book, library)?.lastPlayedAt
        advanceTimeBy(3_000)
        run.store.change { it.markFinished(book, testScheduler.currentTime, library) }
        run.port.positionMs = 6_000
        advanceTimeBy(3_000)
        run.port.setPlayWhenReady(false)
        run.driver.playingChanged(false)
        run.playing = PlayingBook(book, 1)
        run.driver.songStarted(uid = 2, lap = false, natural = false)
        advanceTimeBy(1_000)
        run.driver.stopped()
        runCurrent()
        val entry = run.store.state.value.entryOf(book, library)
        assertEquals(Triple(BookPlace(), true, playedAt), Triple(run.store.state.value.placeOf(book, library), entry?.finished, entry?.lastPlayedAt))
    }

    // W1, G11: the user's seek with nothing heard moves a Started-over book's place, never a Finished book's stored start.
    @Test
    fun `a seek with nothing heard keeps a Finished book's stored start and played time`() = runTest {
        val run = driving()
        run.store.change { it.finished(book, 5, library) }
        run.playing = PlayingBook(book, 1)
        run.port.positionMs = 300_000
        advanceTimeBy(1_000)
        run.driver.seeked(330_000)
        runCurrent()
        val entry = run.store.state.value.books.values.single()
        assertEquals(listOf(BookPlace(), null, true, 5L), listOf(entry.place, entry.partPath, entry.finished, entry.lastPlayedAt))
    }

    // r16 (X9, W1): every write the player makes reads the library. Lantern Road: CD1 here, CD2 in Folders to skip, CD3
    // away since the last write listed it, CD4 away.
    private val discs = (1..4).map { cd -> (1..2).map { song("Audiobooks/Lantern Road/CD$cd/0$it.mp3", album = "Lantern Road", track = it, disc = cd, id = 10L * cd + it, durationMs = 600_000) } }
    private val skipping = Library.of(discs[0] + discs[1], Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Lantern Road/CD2"))))

    private fun disc(files: List<Song>, played: Long): Pair<String, BookEntry> = folderBookId(files[0].path.substringBeforeLast('/'), "Lantern Road").let { id ->
        id to BookEntry(id, "Lantern Road", "Kit Calloway", files.map { it.path }, BookPlace(1, 30_000), files[1].path, null, played, partIds = files.map { it.ref.mediaStoreId }, partSizes = files.map { it.sizeBytes })
    }

    private fun skippingStored(): BookState {
        val then = Library.of(discs[0] + discs[2], Settings())
        return BookState(mapOf(disc(discs[0], 10))).withPlace(then.books.single(), BookPlace(1, 60_000), 30, then, PlaceWrite.HEARD).let { it.copy(books = it.books + disc(discs[1], 20) + disc(discs[3], 25)) }
    }

    @Test
    fun `each place the player keeps leaves a disc in Folders to skip out of supersedes, supersedes an away disc and carries its paths`() = runTest {
        val lantern = skipping.books.single()
        val (cd2Id, cd2Entry) = disc(discs[1], 20)
        val (cd4Id, cd4Entry) = disc(discs[3], 25)
        mapOf(
            "a pause" to BookPlace(0, 42_000),
            "a seek" to BookPlace(0, 42_000),
            "music after a jump" to BookPlace(0, 42_000),
            "a part played into music" to BookPlace(1, 0),
            "the book's end" to BookPlace(),
        ).forEach { (act, place) ->
            var part: Int? = if (act == "the book's end") 1 else 0
            val store = BookStore(object : BookStorage {
                override suspend fun load(): BookState = skippingStored()
                override suspend fun save(state: BookState): Boolean = true
            }, TestScope(StandardTestDispatcher(testScheduler)))
            val port = FakeExtrasPort().apply { positionMs = 42_000 }
            val driver = BookDriver(port, { part?.let { PlayingBook(lantern, it) } }, { skipping }, store, {}) { 1_000 }
            runCurrent()
            driver.playingChanged(true)
            when (act) {
                "a pause" -> driver.playingChanged(false)
                "a seek" -> driver.seeked(42_000)
                "the book's end" -> driver.ended()
                else -> {
                    part = null
                    driver.songStarted(uid = 9, lap = false, natural = act == "a part played into music")
                }
            }
            runCurrent()
            val saved = BooksJson.decode(BooksJson.encode(store.state.value))!!
            val merged = saved.books.getValue(lantern.id)
            assertEquals(act, place, merged.place)
            assertEquals(act, act == "the book's end", merged.finished)
            assertFalse("$act: supersedes contained $cd2Id", cd2Id in merged.supersedes)
            assertTrue(act, cd4Id in merged.supersedes)
            assertEquals(act, discs[2].map { it.path }.toSet(), merged.carried)
            assertEquals(act, cd2Entry, saved.books[cd2Id])
            assertEquals(act, cd4Entry, saved.books[cd4Id])
        }
    }

    @Test
    fun `music after a book within a second of CD2 going away keeps CD2's entry and supersedes it`() = runTest {
        val both = Library.of(discs[0] + discs[1], Settings())
        var library = both
        val (cd2Id, cd2Entry) = disc(discs[1], 10)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState(mapOf(disc(discs[0], 20), cd2Id to cd2Entry))
            override suspend fun save(state: BookState): Boolean = true
        }, TestScope(StandardTestDispatcher(testScheduler)))
        val port = FakeExtrasPort().apply { positionMs = 42_000 }
        var part: Int? = 0
        val driver = BookDriver(port, { part?.let { PlayingBook(both.books.single(), it) } }, { library }, store, {}) { 1_000 }
        runCurrent()
        driver.playingChanged(true)
        // The card out: the library is read again without CD2, and music starts before the player names a book again.
        library = Library.of(discs[0], Settings())
        part = null
        driver.songStarted(uid = 9, lap = false, natural = false)
        runCurrent()
        val saved = BooksJson.decode(BooksJson.encode(store.state.value))!!
        // W1, J42: an absent entry is kept, never folded, and the write supersedes it.
        assertEquals(cd2Entry, saved.books[cd2Id])
        assertTrue(cd2Id in saved.books.getValue(library.books.single().id).supersedes)
    }

    @Test
    fun `an opened file or a resumed queue turned into its book keeps its place leaving a disc in Folders to skip out of supersedes`() {
        val lantern = skipping.books.single()
        val queues = QueueBook().play(lantern.parts.map { it.ref }, 1, bookSource(lantern), now = 1).book
        val merged = skippingStored().keptFor(queues, skipping, 1_000).books.getValue(lantern.id)
        assertEquals(BookPlace(1, 0), merged.place)
        val cd2Id = disc(discs[1], 20).first
        assertFalse("supersedes contained $cd2Id", cd2Id in merged.supersedes)
        assertTrue(disc(discs[3], 25).first in merged.supersedes)
        assertEquals(discs[2].map { it.path }.toSet(), merged.carried)
    }

    @Test
    fun `the book playing takes the readable disc's speed, never one from a disc in Folders to skip played later`() = runTest {
        val lantern = skipping.books.single()
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState(mapOf(disc(discs[0], 10).let { (id, entry) -> id to entry.copy(speed = Speed(1.25f)) }, disc(discs[1], 20).let { (id, entry) -> id to entry.copy(speed = Speed(2f)) }))
            override suspend fun save(state: BookState): Boolean = true
        }, TestScope(StandardTestDispatcher(testScheduler)))
        val core = PlayerCore(object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = QueueBook() to Repeat.OFF
            override suspend fun saveBook(book: QueueBook): Boolean = true
            override suspend fun savePlace(place: PlaybackPlace) = Unit
        }, backgroundScope, wall = { currentTime })
        runCurrent()
        core.switch { it.play(lantern.parts.map { part -> part.ref }, 0, bookSource(lantern), currentTime) }
        runCurrent()
        assertEquals(Speed(1.25f), bookSpeeds(core, MutableStateFlow(LibraryState.Ready(skipping)), store).first())
    }

    @Test
    fun `an opened file left after the readable disc was played goes on there, never held back by a disc in Folders to skip played later`() {
        val lantern = skipping.books.single()
        val left = QueueBook().play(listOf(discs[0][0].ref), 0, QueueSource(SourceKind.OPENED, "opened", ""), now = 1).book.place(0, 5_000, at = 15)
        val queue = left.openedAsBook(skipping, BookState(mapOf(disc(discs[0], 10), disc(discs[1], 20))), { null }, now = 300)!!.book.current!!
        assertEquals(bookSource(lantern), queue.source)
        assertEquals(0, queue.index)
        assertEquals(5_000L, queue.positionMs)
    }

    // Council r1 (I3): a queue saved under a book's 4.6.0 id resumes as the book holding its files now, from any Play.
    @Test
    fun `a queue saved under a v460 book id plays as the book holding its files, its place kept at the book's speed`() = runTest {
        val library = Library.of(Books460.library, Settings())
        val state = BooksJson.decode(Books460.json)!!.settled(library)
        val lantern = library.bookOf(Books460.road[3].path)!!
        // The CD2 book's queue of then, on its second file, as Play on the notification resumes it.
        val cd2 = QueueSource(SourceKind.BOOK, "${VOLUME}Audiobooks/Lantern Road/CD2\u0000Lantern Road", "Lantern Road")
        val queue = QueueBook().play(Books460.road.drop(2).map { it.ref }, 1, cd2, now = 1).book.current!!
        assertEquals(PlayingBook(lantern, 3), playingBook(queue, library))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = state
            override suspend fun save(state: BookState): Boolean = true
        }, TestScope(StandardTestDispatcher(testScheduler)))
        val port = FakeExtrasPort().apply { positionMs = 420_000 }
        val driver = BookDriver(port, { playingBook(queue, library) }, { library }, store, {}) { testScheduler.currentTime }
        backgroundScope.launch { driver.run() }
        runCurrent()
        driver.playingChanged(true)
        port.positionMs = 450_000
        driver.playingChanged(false)
        runCurrent()
        assertEquals(BookPlace(3, 450_000), store.state.value.placeOf(lantern, library))
        assertEquals(1.5f, store.state.value.speedOf(lantern, library).speed)
        // The untagged "Audiobooks" book of then, split: the file playing plays as its own book now.
        val audiobooks = QueueSource(SourceKind.BOOK, "${VOLUME}Audiobooks\u0000", "Audiobooks")
        val split = QueueBook().play(listOf(Books460.orchard, Books460.tales).map { it.ref }, 1, audiobooks, now = 1).book.current!!
        assertEquals(PlayingBook(library.bookOf(Books460.tales.path)!!, 0), playingBook(split, library))
    }

    // Council r3 (J11): a one-file queue's end parks it with a seek to its start in the same song, told after the end.
    @Test
    fun `a v460 one-file disc queue played to its end keeps the next disc's start, and after the last disc the book finished`() = runTest {
        val library = Library.of(Books460.library, Settings())
        val state = BooksJson.decode(Books460.json)!!.settled(library)
        val steps = library.bookOf(Books460.steps[0].path)!!
        listOf(1 to BookPlace(1, 0), 2 to BookPlace()).forEach { (disc, place) ->
            val source = QueueSource(SourceKind.BOOK, "${VOLUME}Audiobooks/Harbour Steps/Disc $disc\u0000Harbour Steps", "Harbour Steps")
            val queue = QueueBook().play(listOf(Books460.steps[disc - 1].ref), 0, source, now = 1).book.current!!
            assertEquals(PlayingBook(steps, disc - 1), playingBook(queue, library))
            val store = BookStore(object : BookStorage {
                override suspend fun load(): BookState = state
                override suspend fun save(state: BookState): Boolean = true
            }, TestScope(StandardTestDispatcher(testScheduler)))
            val port = FakeExtrasPort().apply { positionMs = 1_000_000 }
            val driver = BookDriver(port, { playingBook(queue, library) }, { library }, store, {}) { testScheduler.currentTime }
            runCurrent()
            driver.songStarted(uid = 1, lap = false, natural = false)
            driver.playingChanged(true)
            port.positionMs = 0
            driver.ended()
            driver.seeked(0)
            driver.playingChanged(false)
            driver.stopped()
            runCurrent()
            assertEquals("disc $disc", disc == 2, store.state.value.entryOf(steps, library)?.finished)
            assertEquals("disc $disc", place, store.state.value.placeOf(steps, library))
        }
    }

    // Council r2 (J3): a 4.6.0 disc's queue played to its end leaves the book at its next disc, never finished.
    @Test
    fun `a v460 disc queue played to its end keeps the book at the next disc's start, not finished`() = runTest {
        val library = Library.of(Books460.library, Settings())
        val state = BooksJson.decode(Books460.json)!!.settled(library)
        val lantern = library.bookOf(Books460.road[0].path)!!
        val cd1 = QueueSource(SourceKind.BOOK, "${VOLUME}Audiobooks/Lantern Road/CD1\u0000Lantern Road", "Lantern Road")
        var queue: Queue? = QueueBook().play(Books460.road.take(2).map { it.ref }, 1, cd1, now = 1).book.current!!
        assertEquals(PlayingBook(lantern, 1), playingBook(queue, library))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = state
            override suspend fun save(state: BookState): Boolean = true
        }, TestScope(StandardTestDispatcher(testScheduler)))
        val port = FakeExtrasPort().apply { positionMs = 1_000_000 }
        val driver = BookDriver(port, { playingBook(queue, library) }, { library }, store, {}) { testScheduler.currentTime }
        backgroundScope.launch { driver.run() }
        runCurrent()
        driver.songStarted(uid = 2, lap = false, natural = true)
        driver.playingChanged(true)
        port.positionMs = 1_799_000
        // The end: the service parks the queue at its first song, paused, and later stops.
        queue = QueueBook().play(Books460.road.take(2).map { it.ref }, 0, cd1, now = 1).book.current!!
        port.positionMs = 0
        driver.ended()
        driver.songStarted(uid = 1, lap = false, natural = false)
        driver.playingChanged(false)
        driver.stopped()
        // Music then.
        queue = null
        driver.songStarted(uid = 9, lap = false, natural = false)
        driver.playingChanged(true)
        runCurrent()
        assertEquals(false, store.state.value.entryOf(lantern, library)?.finished)
        assertEquals(BookPlace(2, 0), store.state.value.placeOf(lantern, library))
    }


    // Hub data safety (a): a place kept before books.json is read waits for the read, and lands on the books read.
    @Test
    fun `a place kept before books_json is read is written over the books read, every other entry as it was`() = runTest {
        val orchard = song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)
        val both = Library.of(parts + orchard, Settings())
        val folderBook = both.bookOf(parts[0].path)!!
        val done = both.bookOf(orchard.path)!!
        val stored = BookState(
            mapOf(
                folderBook.id to BookEntry(folderBook.id, "Folder Book", parts = parts.map { it.path }, place = BookPlace(1, 5_000), partPath = parts[1].path, lastPlayedAt = 1),
                done.id to BookEntry(done.id, "Quiet Orchard", parts = listOf(orchard.path), lastPlayedAt = 2, finished = true, supersedes = setOf("${VOLUME}Download/Quiet Orchard.m4b")),
            ),
        )
        val read = CompletableDeferred<BookState>()
        val saved = mutableListOf<BookState>()
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = read.await()
            override suspend fun save(state: BookState): Boolean = saved.add(state)
        }, TestScope(StandardTestDispatcher(testScheduler)))
        val driver = BookDriver(FakeExtrasPort().apply { positionMs = 42_000 }, { PlayingBook(folderBook, 2) }, { both }, store, {}) { 1_000 }
        runCurrent()
        driver.stopped()
        runCurrent()
        assertTrue(saved.isEmpty())
        assertEquals(BookState(), store.state.value)

        read.complete(stored)
        runCurrent()
        val file = BooksJson.decode(BooksJson.encode(saved.last()))!!.books
        assertEquals(stored.books.getValue(done.id), file.getValue(done.id))
        val playing = file.getValue(folderBook.id)
        assertEquals(parts.map { it.path }, playing.parts)
        assertEquals(BookPlace(2, 42_000), playing.place)
        assertFalse(playing.finished)
        assertEquals(setOf(folderBook.id, done.id), file.keys)
    }


    // X4's last sentence and S2: a book wholly away has no book to write; a rescan finds nothing mid-play.
    @Test
    fun `a library read empty mid-play leaves every stored entry as it was through the player's next write and the settle pass`() = runTest {
        val lantern = skipping.books.single()
        val before = skippingStored()
        val saved = mutableListOf<BookState>()
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = before
            override suspend fun save(state: BookState): Boolean = saved.add(state)
        }, TestScope(StandardTestDispatcher(testScheduler)))
        val queue = QueueBook().play(discs[0].map { it.ref }, 0, bookSource(lantern), now = 1).book.current!!
        val skip = Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Lantern Road/CD2")))
        var known = skipping
        val driver = BookDriver(FakeExtrasPort().apply { positionMs = 42_000 }, { playingBook(queue, known) }, { known }, store, {}) { 1_000 }
        runCurrent()
        driver.playingChanged(true)
        known = Library.of(emptyList(), skip)
        driver.songStarted(uid = 2, lap = false, natural = true)
        runCurrent()
        store.settle(flowOf(LibraryState.Ready(known)), StandardTestDispatcher(testScheduler))
        runCurrent()

        assertEquals(before, store.state.value)
        assertTrue(saved.all { it == before })
    }
}
