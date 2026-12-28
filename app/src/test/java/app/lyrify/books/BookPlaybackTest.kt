package app.lyrify.books

import app.lyrify.huddle.CampView
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistStore
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.Edit
import app.lyrify.player.ExtrasPort
import app.lyrify.player.FakeExtrasPort
import app.lyrify.player.Move
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.PlayerAt
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerExtras
import app.lyrify.player.Projected
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueBridge
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueStorage
import app.lyrify.player.Repeat
import app.lyrify.player.SkipAmounts
import app.lyrify.player.SleepTimer
import app.lyrify.player.SongStart
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.Undo
import app.lyrify.player.savePlaces
import app.lyrify.player.withPlace
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.Settings
import app.lyrify.stats.PlayEvent
import app.lyrify.ui.OwnPlayerPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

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
        run.starts(uid = 1)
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

    private inner class Run(val port: FakeExtrasPort, val store: BookStore, val driver: BookDriver, var playing: PlayingBook?) {
        /** Where the book was taken. */
        val went = mutableListOf<BookStart>()

        /** How the queues tell of the last song's start. */
        var start: SongStart? = null
            private set

        /** The song [uid] of the queue starts, by itself unless [picked]. */
        fun starts(uid: Long, natural: Boolean = false, picked: Boolean = false) {
            start = SongStart(bookQueue().current, null, picked)
            driver.songStarted(uid, lap = false, natural)
        }
    }

    private fun TestScope.driving(): Run {
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()
            override suspend fun save(state: BookState): Boolean = true
        }, TestScope(StandardTestDispatcher(testScheduler)))
        val port = FakeExtrasPort().apply { positionMs = 0 }
        lateinit var run: Run
        val driver = BookDriver(port, { run.playing }, store, goTo = { run.went += it }, savePlace = { _, _ -> }, started = { run.start }, library = MutableStateFlow(LibraryState.Ready(library))) { testScheduler.currentTime }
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
        assertNull(run.store.state.value.entryOf(book))
        run.port.positionMs = 15_000
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(BookPlace(0, 15_000), run.store.state.value.placeOf(book))
        run.port.positionMs = 21_000
        run.driver.playingChanged(false)
        runCurrent()
        assertEquals(BookPlace(0, 21_000), run.store.state.value.placeOf(book))
        assertEquals(testScheduler.currentTime, run.store.state.value.entryOf(book)?.lastPlayedAt)
        // Paused: no more saves.
        run.port.positionMs = 99_000
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(21_000L, run.store.state.value.placeOf(book).positionMs)
    }

    @Test
    fun `the next part starting by itself is kept, a jump waits for the next save, and the stop keeps it`() = runTest {
        val run = driving()
        run.playing = PlayingBook(book, 1)
        run.port.positionMs = 0
        run.starts(uid = 2, natural = true)
        runCurrent()
        assertEquals(BookPlace(1, 0), run.store.state.value.placeOf(book))
        run.playing = PlayingBook(book, 2)
        run.starts(uid = 3, picked = true)
        runCurrent()
        assertEquals(BookPlace(1, 0), run.store.state.value.placeOf(book))
        run.port.positionMs = 33_000
        run.driver.stopped()
        runCurrent()
        assertEquals(BookPlace(2, 33_000), run.store.state.value.placeOf(book))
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
        assertTrue(run.store.state.value.entryOf(book)!!.finished)
        assertEquals(BookPlace(), run.store.state.value.placeOf(book))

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
        run.starts(uid = 9, picked = true)
        runCurrent()
        assertEquals(BookPlace(0, 37_000), run.store.state.value.placeOf(book))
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
        run.starts(uid = 7, picked = true)
        runCurrent()
        assertEquals(BookPlace(1, 52_000), run.store.state.value.placeOf(book))
        assertNull(run.store.state.value.entryOf(other))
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
        run.starts(uid = 9, natural = true)
        runCurrent()
        assertEquals(BookPlace(2, 0), run.store.state.value.placeOf(book))
        assertFalse(run.store.state.value.entryOf(book)!!.finished)

        val last = driving()
        last.playing = PlayingBook(book, 2)
        last.driver.playingChanged(true)
        last.port.positionMs = 599_000
        advanceTimeBy(1_100)
        runCurrent()
        last.playing = null
        last.starts(uid = 9, natural = true)
        runCurrent()
        assertTrue(last.store.state.value.entryOf(book)!!.finished)
        assertEquals(BookPlace(), last.store.state.value.placeOf(book))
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
        assertEquals(BookPlace(0, 70_000), run.store.state.value.placeOf(book))
        // Back 30 s, then a song at once, before the next look.
        run.port.positionMs = 40_000
        run.driver.seeked(40_000)
        run.playing = null
        run.port.positionMs = 0
        run.starts(uid = 9, picked = true)
        runCurrent()
        assertEquals(BookPlace(0, 40_000), run.store.state.value.placeOf(book))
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
        assertEquals(BookPlace(0, 42_000), run.store.state.value.placeOf(book))
        assertEquals(SongRef(parts[0].path, null), parts[0].ref)
    }

    // The place, when books.json can be read only later

    /**
     * [BookDriver] on the real queues ([PlayerCore], [QueueBridge]) and a made-up player, wired as BookPart and
     * PlaybackService wire them. `books.json` holds [kept], and cannot be read while it [fails]. The service made [anew]
     * in the same process has the queue loaded before the driver is there.
     */
    private inner class Late(
        private val test: TestScope, var kept: BookState, firstReadMs: Long = 0, queues: QueueBook = QueueBook(), private val books: Library = library, known: Library? = books, var fails: Boolean = true,
        val of: Book = book, private val anew: Late? = null, before: (BookStore) -> Unit = {},
    ) : ExtrasPort {
        private val read = MutableStateFlow<LibraryState>(known?.let(LibraryState::Ready) ?: LibraryState.Loading)

        /** The library as the player knows it, null before it is read. */
        var known: Library?
            get() = (read.value as? LibraryState.Ready)?.library
            set(library) {
                read.value = library?.let(LibraryState::Ready) ?: LibraryState.Loading
            }
        val saves = mutableListOf<BookState>()
        private var storedQueues = queues
        private var storedPlace: PlaybackPlace? = null

        /** The queues as the next start of KJB reads them. */
        val stored: QueueBook get() = anew?.stored ?: withPlace(storedQueues, storedPlace)

        /** `books.json` as it is written. */
        val file: BookState get() = anew?.file ?: kept

        /** What this player's service runs, till it closes. */
        private val alive = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]))
        val store: BookStore = anew?.store ?: BookStore(object : BookStorage {
            override suspend fun load(): BookState {
                delay(firstReadMs)
                return if (fails) throw IOException("read failed") else kept
            }

            override suspend fun save(state: BookState): Boolean {
                kept = state
                saves += state
                return true
            }
        }, test.backgroundScope)
        val core: PlayerCore = anew?.core ?: PlayerCore(object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = queues to Repeat.OFF

            override suspend fun saveBook(book: QueueBook): Boolean = true.also { storedQueues = book }

            override suspend fun savePlace(place: PlaybackPlace) {
                storedPlace = place
            }
        }, test.backgroundScope, wall = { test.testScheduler.currentTime })
        override var loaded: List<Long> = emptyList()
        override var index: Int = -1
        override var positionMs: Long = 0
        val at: BookPlace get() = BookPlace(index, positionMs)
        val driver = BookDriver(this, { playingBook(core.book.value.current, this@Late.known, loaded.getOrNull(index)) }, store, { start -> core.upkeep { it.toPlace(start, books, core.now()).book } }, core::savePlace, core::started, read) { test.testScheduler.currentTime }

        /** The screens' own port, whose Play makes this player sound. */
        val page = object : OwnPlayerPort(
            core, MutableStateFlow(LibraryState.Ready(books)), test.backgroundScope, store,
            camp = { CampView() }, liveCamp = MutableStateFlow(null), opened = flowOf(emptyMap()), names = { queues -> queues.queues.associate { it.id to it.id } }, ticks = { 0 }, suggests = false,
        ) {
            override fun play() = sound()

            override fun pause() = this@Late.pause()

            override fun next() = Unit

            override fun previous() = Unit

            override fun attach() = Unit

            override fun detach() = Unit

            override fun seekTo(positionMs: Long) = seek(this@Late.index, positionMs)

            override fun sourceName(source: QueueSource, songs: Int): String = source.name

            override suspend fun copyOf(path: String, library: Library): Song? = null

            override fun extras(): PlayerExtras = error("not asked")

            override fun playlists(): PlaylistStore = error("not asked")
        }

        private val bridge = QueueBridge(this) { setPlayWhenReady(false) }

        private val sounding = MutableStateFlow(false)

        /** Whether the driver is there to hear the player. */
        private var hears = anew == null

        init {
            core.follow { loaded.getOrNull(index)?.let { PlayerAt(it, positionMs) } }
            if (anew != null) sync(core.book.value)
            hears = true
            alive.launch(Dispatchers.Unconfined) { savePlaces(sounding) { loaded.getOrNull(index)?.let { core.savePlace(it, positionMs) } } }
            loaded.getOrNull(index)?.let { driver.songStarted(it, lap = false, natural = false) }
            driver.playingChanged(false)
            alive.launch { core.book.collect { queues -> sync(queues) } }
            test.runCurrent()
            before(store)
            alive.launch { driver.run() }
            test.runCurrent()
        }

        /** KJB is killed: nothing runs on, nothing more is written. */
        fun kill() = alive.cancel()

        /** The service closes, its last place kept. */
        fun close() {
            core.savePlaceNow(loaded[index], positionMs)
            core.follow(null)
            driver.stopped()
            alive.cancel()
            test.runCurrent()
        }

        private fun sync(queues: QueueBook) = bridge.sync(queues, (known ?: books).resolver::find)

        /** The library read again without the song. */
        fun songGone() {
            known = Library.of(books.all - music, Settings())
            sync(core.book.value)
        }

        override fun load(items: List<Projected>, index: Int, positionMs: Long) {
            loaded = items.map { it.uid }
            this.index = index
            this.positionMs = positionMs
            if (index >= 0) started()
        }

        /** The song the player is at has started: heard by the queues first, as in the service. */
        private fun started(natural: Boolean = false) {
            core.takeMove(loaded[index])
            core.change { it.at(loaded[index], core.now()) }
            core.savePlace(loaded[index], positionMs)
            if (hears) driver.songStarted(loaded[index], lap = false, natural)
            if (hears && sounds && buffers) {
                driver.playingChanged(false)
                driver.playingChanged(true)
            }
            val uid = loaded[index]
            if (core.book.value.current!!.items.first { it.uid == uid }.song.path == unplayable) alive.launch {
                // The player may have been taken elsewhere meanwhile.
                when {
                    loaded[index] != uid -> Unit
                    index < loaded.lastIndex -> seek(index + 1, 0)
                    else -> setPlayWhenReady(false)
                }
            }
        }

        override fun apply(edit: Edit) {
            val uid = loaded[index]
            loaded = when (edit) {
                is Edit.Remove -> loaded.take(edit.at) + loaded.drop(edit.at + edit.count)
                is Edit.Insert -> loaded.take(edit.at) + edit.items.map { it.uid } + loaded.drop(edit.at)
                is Edit.Move -> loaded.toMutableList().apply { add(edit.to, removeAt(edit.from)) }
                is Edit.Replace, is Edit.Refresh -> loaded
            }
            index = loaded.indexOf(uid)
        }

        override fun seek(index: Int, positionMs: Long) {
            val inside = index == this.index
            this.index = index
            this.positionMs = positionMs
            if (inside) return driver.seeked(positionMs)
            started()
        }

        /** Continue, or the book's card (BooksScreen's play, the connection's playFrom). */
        fun goOn() {
            val place = store.state.value.placeOf(of)
            page.playFrom(of.parts.map { it.ref }, place.partIndex, place.positionMs, bookSource(of))
        }

        /** A list's tap on the book's file [part]. */
        fun tap(part: Int) {
            page.play(parts.map { it.ref }, part, QueueSource(SourceKind.FOLDER, "folder", "Folder Book"))
        }

        /** Next, Previous, a chapter's row or the cover's swipe into the part [index]. */
        fun chapter(index: Int) = page.toChapter(bookNow(book, this.index, positionMs, store.state.value), index)

        fun playMusic() {
            core.switch { it.play(listOf(music.ref), 0, QueueSource(SourceKind.ALBUM, "album", "Harbour Glass"), core.now()) }
            sound()
        }

        /** The book's queue, kept as 3.0.0's "Keep" did: any other queue of a book goes once something else plays. */
        fun keepQueue(): String = core.book.value.currentId!!.also { id -> core.change { it.keep(id) } }

        private var sounds: Boolean by sounding::value
        override val playing: Boolean get() = sounds
        override val durationMs: Long = 600_000
        override val speed: Float = 1f
        override var volume: Float = 1f

        override fun setSpeed(speed: Float, pitch: Float) = Unit

        override fun setPlayWhenReady(play: Boolean) {
            if (play || !sounds) return
            sounds = false
            driver.playingChanged(false)
        }

        val finished: Boolean get() = store.state.value.entryOf(of)?.finished == true

        /** Silent for a moment while another song loads, as Android's player; the iPhone's is not. */
        var buffers = true

        /** The file that does not open: the player is in it for a moment, and skips to the song after it, or stops at the last. */
        var unplayable: String? = null

        /** The player takes a queue just chosen only after Play, as it may. */
        var takesLate = false

        private fun sound() {
            if (!takesLate) test.runCurrent()
            if (!sounds) driver.playingChanged(true)
            sounds = true
        }

        /** Play next on a song: the book's queue goes on with it after the part playing. */
        fun addSong() {
            core.change { it.playNext(listOf(music.ref), QueueSource(SourceKind.PICKED, "", ""), core.now())!!.book }
            loaded = core.book.value.current!!.items.map { it.uid }
        }

        /** A song after the book's last part, tapped in the queue. */
        fun playLastSong() {
            core.change { it.addToCurrent(listOf(music.ref), QueueSource(SourceKind.PICKED, "", ""), core.now())!!.book }
            loaded = core.book.value.current!!.items.map { it.uid }
            seek(3, 0)
        }

        /** The queue ends, and KJB waits at its first song, which the player says it started after the end. */
        fun queueEnds() {
            sounds = false
            index = 0
            positionMs = 0
            driver.ended()
            driver.playingChanged(false)
            started()
            test.runCurrent()
        }

        /** The song at [index] starts as the one before it ends. */
        fun byItself(index: Int) {
            this.index = index
            positionMs = 0
            started(natural = true)
        }

        fun hear(seconds: Int) = repeat(seconds) {
            positionMs += 1_000
            test.advanceTimeBy(1_000)
            test.runCurrent()
        }

        /** The file can be read again, and is within the 31 s between two tries. */
        fun readAt(seconds: Int = 31) {
            fails = false
            hear(seconds)
        }

        fun pause() {
            sounds = false
            driver.playingChanged(false)
            test.runCurrent()
        }
    }

    private fun keptAt(part: Int, positionMs: Long): BookState = BookState().withPlace(book, BookPlace(part, positionMs), now = 1).withSpeed(book, Speed(1.25f))

    @Test
    fun `a book started before its place could be read goes on from the kept place once it can, and the start is never kept`() = runTest {
        val before = parts[0].path
        for (kept in listOf(
            keptAt(1, 300_000),
            keptAt(0, 300_000),
            // Kept under its file's path, as before PF10.
            BookState(mapOf(before to BookEntry(before, "Folder Book", parts = listOf(before), place = BookPlace(0, 300_000), partPath = before, lastPlayedAt = 1))),
        )) {
            val place = kept.placeOf(book)
            val run = Late(this, kept)
            run.goOn()
            run.hear(20)
            assertEquals(BookPlace(0, 20_000), run.at)
            assertEquals(BookPlace(0, 15_000), run.store.state.value.placeOf(book))
            assertTrue(run.saves.isEmpty())

            run.readAt()
            assertEquals(place.partIndex, run.at.partIndex)
            assertTrue("at ${run.at}", run.at.positionMs in place.positionMs..place.positionMs + 31_000)
            run.hear(20)
            run.pause()
            assertEquals(run.at, run.kept.placeOf(book))
            assertEquals(kept.speedOf(book), run.kept.speedOf(book))
            assertEquals(setOf(book.id), run.kept.books.keys)
            for (save in run.saves) assertTrue("kept ${save.placeOf(book)}", save.placeOf(book).let { it.partIndex == place.partIndex && it.positionMs >= place.positionMs })
        }
    }

    @Test
    fun `a book started before the first read has failed goes on from the kept place too`() = runTest {
        val run = Late(this, keptAt(1, 300_000), firstReadMs = 3_000)
        run.goOn()
        run.hear(5)
        assertTrue(run.store.ready.value)
        run.readAt(60)
        assertEquals(1, run.at.partIndex)
        assertTrue("at ${run.at}", run.at.positionMs >= 300_000)
    }

    @Test
    fun `a book whose next part came by itself before the first read has failed goes on from the kept place too`() = runTest {
        val run = Late(this, keptAt(1, 300_000), firstReadMs = 3_000)
        run.goOn()
        run.hear(1)
        run.byItself(1)
        run.hear(5)
        run.readAt(60)
        assertEquals(1, run.at.partIndex)
        assertTrue("at ${run.at}", run.at.positionMs >= 300_000)
    }

    @Test
    fun `a book paused before its place is read waits at the kept place once it is`() = runTest {
        val run = Late(this, keptAt(1, 300_000))
        run.goOn()
        run.hear(5)
        run.pause()
        run.fails = false
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(BookPlace(1, 300_000), run.at)
        assertEquals(BookPlace(1, 300_000), run.kept.placeOf(book))
    }

    @Test
    fun `a place the person went to before the book's place is read stays, in the part playing and in another`() = runTest {
        for (part in listOf(0, 2)) {
            val run = Late(this, keptAt(1, 300_000))
            run.goOn()
            run.hear(5)
            if (part == 0) run.seek(0, 200_000) else run.page.jump(run.core.book.value.currentId!!, part)
            runCurrent()
            val from = run.at.positionMs
            run.readAt()
            assertEquals(BookPlace(part, from + 31_000), run.at)
            for (save in run.saves) assertEquals(part, save.placeOf(book).partIndex)
            run.pause()
            assertEquals(run.at, run.kept.placeOf(book))
        }
    }

    // A tap that names a part: on the kept one the book goes to its place, on any other it plays from that part's start, as
    // it does when the places are read (bookStart).

    @Test
    fun `a tap on another part of a book not playing, before its place is read, is the person's choice and stays`() = runTest {
        for (part in listOf(0, 2)) {
            val run = Late(this, keptAt(1, 300_000))
            run.playMusic()
            run.tap(part)
            run.hear(5)
            run.readAt()
            assertEquals(BookPlace(part, 36_000), run.at)
            run.pause()
            assertEquals(run.at, run.kept.placeOf(book))
            for (save in run.saves) assertEquals(part, save.placeOf(book).partIndex)
        }
    }

    @Test
    fun `a tap on the kept part before the book's place is read goes to that place once it is, the book playing or not`() = runTest {
        for (playing in listOf(false, true)) {
            val run = Late(this, keptAt(1, 300_000))
            if (playing) run.goOn() else run.playMusic()
            run.hear(5)
            // Another part first: the last tap counts.
            run.tap(2)
            run.hear(5)
            run.tap(1)
            run.hear(5)
            assertEquals("playing $playing", BookPlace(1, 5_000), run.at)
            run.readAt()
            assertEquals("playing $playing", 1, run.at.partIndex)
            assertTrue("playing $playing: ${run.at}", run.at.positionMs >= 300_000)
            for (save in run.saves) assertTrue("kept ${save.placeOf(book)}", save.placeOf(book).let { it.partIndex == 1 && it.positionMs >= 300_000 })
        }
    }

    @Test
    fun `a part of the book's own queue tapped, or that queue played from its start, before the place is read stays`() = runTest {
        val taps = listOf<Pair<BookPlace, (Late, String) -> Boolean>>(
            BookPlace(2, 36_000) to { run, queue -> run.core.switchAsBook({ library }, run.store) { it.jump(queue, 2, run.core.now()) } },
            BookPlace(0, 36_000) to { run, queue -> run.core.switchAsBook({ library }, run.store) { it.jump(queue, 0, run.core.now()) } },
            BookPlace(0, 36_000) to { run, queue -> run.core.switchAsBook({ library }, run.store, Move.START) { it.playFromStart(queue, run.core.now()) } },
        )
        for ((place, tap) in taps) {
            // Kept in the part played from its start too: the book's own queue never goes by the kept place.
            val run = Late(this, keptAt(0, 300_000))
            run.goOn()
            run.hear(5)
            val queue = run.keepQueue()
            run.playMusic()
            assertTrue(tap(run, queue))
            runCurrent()
            run.hear(5)
            run.readAt()
            assertEquals(place, run.at)
            run.pause()
            assertEquals(run.at, run.kept.placeOf(book))
        }
    }

    @Test
    fun `a tap on the part playing already, not the kept one, before the place is read stays there`() = runTest {
        val run = Late(this, keptAt(1, 300_000))
        run.goOn()
        run.hear(5)
        run.tap(0)
        run.hear(5)
        run.readAt()
        assertEquals(BookPlace(0, 41_000), run.at)
        run.pause()
        assertEquals(run.at, run.kept.placeOf(book))
    }

    @Test
    fun `the kept part started from a queue of songs before its place is read goes to that place, and a tap that plays nothing is none`() = runTest {
        val car = QueueSource(SourceKind.PICKED, "", "")
        val starts = listOf<Pair<Int, (Late, String) -> Boolean>>(
            // A queue of songs played from its start, and a row that is gone.
            0 to { run, _ ->
                run.core.change { it.newQueue("Car", parts.map { part -> part.ref }, car, run.core.now())!!.book }
                run.core.switchAsBook({ library }, run.store, Move.START) { it.playFromStart(it.saved.first(), run.core.now()) }
            },
            1 to { run, _ -> run.core.switchAsBook({ library }, run.store) { it.jump("gone", 0, run.core.now()) } },
        )
        starts.forEachIndexed { at, (part, start) ->
            val run = Late(this, keptAt(part, 300_000))
            run.goOn()
            run.hear(5)
            assertTrue("start $at", start(run, run.core.book.value.currentId!!))
            runCurrent()
            run.hear(5)
            run.readAt()
            assertEquals("start $at", part, run.at.partIndex)
            assertTrue("start $at: ${run.at}", run.at.positionMs >= 300_000)
        }
    }

    @Test
    fun `a part tapped after the read, in a book left before it, stays`() = runTest {
        val run = Late(this, keptAt(1, 300_000))
        run.goOn()
        run.hear(5)
        run.playMusic()
        run.readAt()
        run.tap(2)
        run.hear(5)
        assertEquals(BookPlace(2, 5_000), run.at)
        run.pause()
        assertEquals(run.at, run.kept.placeOf(book))
    }

    @Test
    fun `the player's own moves before the book's place is read are no place the person went to`() = runTest {
        val own = listOf<(Late) -> Unit>(
            // Back where it stood (PlayerYield), and parked by the sleep timer at the start of the next part.
            { it.seek(it.index, it.positionMs) },
            {
                it.byItself(1)
                it.seek(1, 0)
            },
        )
        own.forEachIndexed { at, move ->
            val run = Late(this, keptAt(2, 300_000))
            run.goOn()
            run.hear(5)
            move(run)
            run.readAt()
            assertEquals("move $at", 2, run.at.partIndex)
            assertTrue("move $at: ${run.at}", run.at.positionMs >= 300_000)
        }
    }

    @Test
    fun `a book whose place is never read writes nothing over the kept one, and goes on where it was left till then`() = runTest {
        val kept = keptAt(1, 300_000)
        val run = Late(this, kept)
        run.goOn()
        run.hear(100)
        run.pause()
        run.driver.stopped()
        runCurrent()
        assertTrue(run.saves.isEmpty())
        assertEquals(kept, run.kept)
        assertEquals(BookPlace(0, 100_000), run.store.state.value.placeOf(book))
    }

    @Test
    fun `a book left for music before its place is read goes on from the kept place when its queue plays again`() = runTest {
        for (heard in listOf(0, 20)) {
            val run = Late(this, keptAt(1, 300_000))
            run.playMusic()
            run.goOn()
            run.hear(heard)
            val queue = run.keepQueue()
            run.playMusic()
            run.readAt()
            assertEquals(BookPlace(1, 300_000), run.kept.placeOf(book))
            // Left again, then paused, before the player has gone there.
            run.core.switch { it.resume(queue, run.core.now()) }
            runCurrent()
            run.playMusic()
            assertEquals(BookPlace(1, 300_000), run.kept.placeOf(book))
            run.core.switch { it.resume(queue, run.core.now()) }
            runCurrent()
            run.driver.playingChanged(false)
            runCurrent()
            assertEquals(BookPlace(1, 300_000), run.kept.placeOf(book))
            run.driver.playingChanged(true)
            run.hear(2)
            assertEquals(1, run.at.partIndex)
            assertTrue("at ${run.at}", run.at.positionMs >= 300_000)
            run.pause()
            assertEquals(run.at, run.kept.placeOf(book))
        }
    }

    @Test
    fun `a book left for music and continued before its place is read goes to the kept place once it is`() = runTest {
        val run = Late(this, keptAt(1, 300_000))
        run.goOn()
        run.hear(20)
        run.playMusic()
        run.goOn()
        assertEquals(BookPlace(0, 20_000), run.at)
        run.hear(5)
        run.readAt()
        assertTrue("at ${run.at}", run.at.partIndex == 1 && run.at.positionMs in 300_000..331_000)
    }

    @Test
    fun `a book with no place kept plays on as its file is read, and keeps its own`() = runTest {
        for (kept in listOf(BookState(), BookState().finished(book, now = 1))) {
            // The read comes between two saves of the place, and before and after the first one.
            for (heard in listOf(5, 20)) {
                val run = Late(this, kept)
                run.hear(8)
                run.goOn()
                run.hear(heard)
                run.readAt()
                assertEquals(BookPlace(0, (heard + 31) * 1_000L), run.at)
                run.pause()
                assertEquals(run.at, run.kept.placeOf(book))
                assertFalse(run.kept.entryOf(book)!!.finished)
            }
        }
    }

    // The queue's own place, as a restart brings it, is newer than the kept one: it stays, as a song's does.

    @Test
    fun `a book a restart brought back at its queue's place goes on there as the kept one is read, and from its start goes to the kept one`() = runTest {
        for ((queued, kept) in listOf(BookPlace(1, 300_000) to 1, BookPlace(1, 310_000) to 1, BookPlace(0, 200_000) to 1, BookPlace(0, 2_000) to 1, BookPlace(2, 0) to 1)) {
            for (plays in listOf(true, false)) {
                val run = Late(this, keptAt(kept, 300_000), queues = bookQueue(queued.partIndex).place(queued.partIndex, queued.positionMs))
                if (plays) {
                    run.goOn()
                    run.hear(5)
                    run.readAt()
                } else {
                    advanceTimeBy(5_000)
                    run.fails = false
                    advanceTimeBy(31_000)
                    runCurrent()
                }
                assertEquals("$queued, plays: $plays", BookPlace(queued.partIndex, queued.positionMs + if (plays) 36_000 else 0), run.at)
                run.pause()
                assertEquals("$queued, plays: $plays", run.at, run.kept.placeOf(book))
                for (save in run.saves) assertEquals("$queued, plays: $plays", queued.partIndex, save.placeOf(book).partIndex)
            }
        }
        val run = Late(this, keptAt(1, 300_000), queues = bookQueue())
        run.goOn()
        run.hear(5)
        run.readAt()
        assertEquals(1, run.at.partIndex)
        assertTrue("at ${run.at}", run.at.positionMs >= 300_000)
    }

    @Test
    fun `a book a restart brought back before the library is read goes on at its queue's place too`() = runTest {
        val run = Late(this, keptAt(1, 300_000), queues = bookQueue(1).place(1, 200_000), known = null)
        run.driver.playingChanged(true)
        run.hear(2)
        run.known = library
        run.hear(5)
        run.readAt()
        assertEquals(BookPlace(1, 238_000), run.at)
    }

    @Test
    fun `a book a restart brought back at its queue's start, first seen at the driver's first look, goes to the kept place`() = runTest {
        val run = Late(this, keptAt(1, 300_000), queues = bookQueue(), known = null)
        run.known = library
        // As BookPart starts: the queue was loaded before it.
        run.driver.playingChanged(false)
        run.driver.playingChanged(true)
        run.hear(5)
        run.readAt()
        assertTrue("at ${run.at}", run.at.partIndex == 1 && run.at.positionMs in 300_000..331_000)
    }

    @Test
    fun `a tap on the part a restart brought back, before the driver has seen it, changes nothing`() = runTest {
        // The library not there yet for the driver: the service starts after the screens.
        val run = Late(this, keptAt(1, 300_000), queues = bookQueue(1).place(1, 200_000), known = null)
        run.tap(1)
        run.known = library
        run.hear(5)
        run.readAt()
        assertEquals(BookPlace(1, 236_000), run.at)
    }

    @Test
    fun `a book heard to its end and started again before its place is read stays there`() = runTest {
        val ends = listOf<Pair<BookPlace, (Late) -> Unit>>(
            // The queue's end, parked at its first song, then Continue; or a song added to the queue plays after the last part,
            // then a list's tap on the kept part.
            BookPlace(0, 51_000) to { run ->
                run.seek(0, 0)
                run.driver.ended()
                run.goOn()
            },
            BookPlace(1, 51_000) to { run ->
                run.core.change { it.addToCurrent(listOf(music.ref), QueueSource(SourceKind.PICKED, "", ""), run.core.now())!!.book }
                run.loaded = run.core.book.value.current!!.items.map { it.uid }
                run.byItself(3)
                run.hear(2)
                run.tap(1)
            },
        )
        ends.forEachIndexed { way, (place, end) ->
            val run = Late(this, keptAt(1, 300_000))
            run.goOn()
            run.hear(2)
            for (part in listOf(1, 2)) {
                run.byItself(part)
                run.hear(2)
            }
            end(run)
            runCurrent()
            // Past a save of the place, which finishes it no more.
            run.hear(20)
            run.readAt()
            assertEquals("way $way", place, run.at)
            run.pause()
            assertEquals("way $way", run.at, run.kept.placeOf(book))
        }
    }

    @Test
    fun `a list's tap on the kept part of a book marked finished before its place is read plays that part from its start`() = runTest {
        val run = Late(this, keptAt(1, 300_000))
        run.playMusic()
        // The card's Mark finished (BooksScreen).
        run.store.markFinished(book)
        run.tap(1)
        // Past a save of the place, which finishes it no more.
        run.hear(20)
        run.readAt()
        assertEquals(BookPlace(1, 51_000), run.at)
    }

    @Test
    fun `a book brought back at its place before the first read has failed goes on there too`() = runTest {
        val run = Late(this, keptAt(1, 300_000), firstReadMs = 3_000, queues = bookQueue(1).place(1, 300_000))
        run.goOn()
        run.hear(5)
        run.readAt(60)
        assertEquals(BookPlace(1, 365_000), run.at)
    }

    @Test
    fun `an opened file gone on as its book before the place is read stays where it was heard last, there or in the book`() = runTest {
        val opened = QueueBook().play(listOf(parts[0].ref), 0, QueueSource(SourceKind.OPENED, "", ""), now = 100).book.place(0, 400_000)
        // Left at 100, or at 300 as the music started.
        for (playedAt in listOf(50L, 400L)) {
            for (resumed in listOf(false, true)) {
                val case = "kept at $playedAt, resumed: $resumed"
                val kept = BookState().withPlace(book, BookPlace(1, 300_000), now = playedAt)
                // Left paused as the service starts, or resumed from the queues while music plays.
                val run = Late(this, kept, queues = if (resumed) opened.play(listOf(music.ref), 0, QueueSource(SourceKind.ALBUM, "album", "Harbour Glass"), now = 300).book else opened)
                if (resumed) run.page.resume(opened.currentId!!) else run.core.openedIntoBook(library, run.store, { null }) { true }
                runCurrent()
                assertEquals(case, bookSource(book), run.core.book.value.current!!.source)
                if (!resumed) run.goOn()
                run.hear(5)
                run.readAt()
                if (playedAt < 100) assertEquals(case, BookPlace(0, 436_000), run.at) else assertTrue("$case: ${run.at}", run.at.partIndex == 1 && run.at.positionMs in 300_000..331_000)
                run.pause()
                assertEquals(case, run.at, run.kept.placeOf(book))
            }
        }
    }

    @Test
    fun `a queue of songs resumed on a book's part before the place is read is a tap on that part`() = runTest {
        for (part in listOf(1, 2)) {
            val songs = QueueBook().play(parts.map { it.ref }, part, QueueSource(SourceKind.PICKED, "", ""), now = 1).book
            val run = Late(this, keptAt(1, 300_000), queues = songs.play(listOf(music.ref), 0, QueueSource(SourceKind.ALBUM, "album", "Harbour Glass"), now = 2).book)
            run.page.resume(songs.currentId!!)
            runCurrent()
            run.hear(5)
            run.readAt()
            assertEquals(part, run.at.partIndex)
            if (part == 1) assertTrue("at ${run.at}", run.at.positionMs >= 300_000) else assertEquals(36_000L, run.at.positionMs)
        }
    }

    @Test
    fun `the book's own queue resumed over music before the place is read goes on at that queue's place, also in the kept part`() = runTest {
        for (part in listOf(1, 2)) {
            val left = bookQueue(part).place(part, 200_000).let { it.keep(it.currentId!!) }
            val run = Late(this, keptAt(1, 300_000), queues = left.play(listOf(music.ref), 0, QueueSource(SourceKind.ALBUM, "album", "Harbour Glass"), now = 2).book)
            run.page.resume(left.currentId!!)
            runCurrent()
            run.hear(5)
            run.readAt()
            assertEquals(BookPlace(part, 236_000), run.at)
            run.pause()
            assertEquals(run.at, run.kept.placeOf(book))
        }
    }

    @Test
    fun `a part gone to with Next, Previous or its chapter before the book's place is read plays from its start and stays, the kept one too`() = runTest {
        for (part in listOf(1, 2)) {
            val run = Late(this, keptAt(1, 300_000))
            run.goOn()
            run.hear(5)
            run.chapter(part)
            run.hear(5)
            run.readAt()
            assertEquals(BookPlace(part, 36_000), run.at)
            run.pause()
            assertEquals(run.at, run.kept.placeOf(book))
            for (save in run.saves) assertTrue("kept ${save.placeOf(book)}", save.placeOf(book).let { it.partIndex == part && it.positionMs < 300_000 })
        }
    }

    @Test
    fun `a list's tap on the kept part goes to its place after a chapter or the queue's own place, till one of those is kept`() = runTest {
        val cases = listOf<Triple<QueueBook, LongRange, (Late) -> Unit>>(
            // A chapter, right away and after the wrong start was kept.
            Triple(QueueBook(), 300_000L..331_000L, { run -> run.chapter(1) }),
            Triple(QueueBook(), 300_000L..331_000L, { run ->
                run.hear(20)
                run.chapter(1)
            }),
            // The queue's own place, in another part, left for music, and playing: the part playing plays on.
            Triple(bookQueue(2).place(2, 100_000), 300_000L..331_000L, { }),
            Triple(bookQueue(1).place(1, 300_000), 336_000L..336_000L, { run -> run.playMusic() }),
            Triple(bookQueue(1).place(1, 300_000), 341_000L..341_000L, { }),
        )
        cases.forEachIndexed { at, (queues, since, first) ->
            val run = Late(this, keptAt(1, 300_000), queues = queues)
            run.buffers = false
            run.goOn()
            first(run)
            run.hear(5)
            if (at < 2) run.tap(2)
            run.tap(1)
            run.hear(5)
            run.readAt()
            assertEquals("case $at", 1, run.at.partIndex)
            assertTrue("case $at: ${run.at}", run.at.positionMs in since)
        }
    }

    @Test
    fun `Next or Previous after a list's tap, before the place is read, plays that part from its start and stays, the kept one too`() = runTest {
        val run = Late(this, keptAt(1, 300_000))
        run.goOn()
        run.hear(5)
        run.tap(1)
        run.hear(5)
        run.chapter(2)
        run.chapter(1)
        run.hear(5)
        run.readAt()
        assertEquals(BookPlace(1, 36_000), run.at)
    }

    @Test
    fun `a list's tap on the kept part some time after its chapter was tapped goes on from there, the place read late or at once`() = runTest {
        for (late in listOf(true, false)) {
            val run = Late(this, keptAt(1, 300_000), firstReadMs = if (late) 0 else 1)
            run.buffers = false
            run.fails = late
            run.hear(1)
            run.goOn()
            run.hear(5)
            run.chapter(1)
            // Past a save of the place: the kept one is this one now.
            run.hear(20)
            run.chapter(2)
            run.tap(1)
            run.hear(5)
            run.readAt()
            // Kept where the chapter was left, at 0:20, or before the read at the last save, 0:10; the part's start would be at 0:36 now.
            assertEquals("late: $late", BookPlace(1, if (late) 46_000 else 56_000), run.at)
        }
    }

    // The person's own marks, Mark finished and Start over (BooksScreen)

    @Test
    fun `a book marked finished while it plays pauses and stays finished`() = runTest {
        val run = Late(this, keptAt(1, 300_000), fails = false)
        run.goOn()
        run.hear(8)
        run.store.markFinished(book)
        runCurrent()
        assertFalse("it plays on", run.playing)
        advanceTimeBy(20_000)
        run.driver.stopped()
        runCurrent()
        assertTrue(run.finished)
        assertEquals(BookPlace(), run.kept.placeOf(book))
    }

    @Test
    fun `a book marked finished while paused stays so through a stop, a restart, a seek and a start nobody heard, until 2 s of it are heard`() = runTest {
        val run = Late(this, keptAt(1, 300_000), fails = false)
        run.goOn()
        run.hear(8)
        run.pause()
        run.store.markFinished(book)
        runCurrent()
        val quiet = listOf<Pair<String, (Late) -> Unit>>(
            "a stop" to { it.driver.stopped() },
            "another speed" to { late -> late.store.change { it.withSpeed(book, Speed(1.5f)) } },
            "a seek" to { it.seek(1, 400_000) },
            "a start nobody heard" to {
                it.page.play()
                it.pause()
            },
        )
        for ((what, act) in quiet) {
            act(run)
            runCurrent()
            assertTrue(what, run.finished)
            assertEquals(what, BookPlace(), run.store.state.value.placeOf(book))
        }
        // The queue comes back where it was left.
        val again = Late(this, run.kept, queues = bookQueue(1).place(1, 400_000), fails = false)
        again.driver.playingChanged(false)
        again.driver.stopped()
        runCurrent()
        assertTrue("a restart", again.finished)
        again.page.play()
        again.hear(2)
        again.pause()
        assertFalse("heard again", again.finished)
        assertEquals(BookPlace(1, 402_000), again.kept.placeOf(book))
    }

    @Test
    fun `a finished book heard for less than a look of the driver is one listened to again`() = runTest {
        val run = Late(this, BookState().finished(book, now = 1), fails = false)
        run.goOn()
        run.positionMs = 600
        advanceTimeBy(600)
        run.pause()
        assertFalse(run.finished)
        assertEquals(BookPlace(0, 600), run.kept.placeOf(book))
    }

    @Test
    fun `a book started over goes to its start in the player, plays on if it played, and stays there`() = runTest {
        for (plays in listOf(true, false)) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            if (!plays) run.pause()
            run.store.startOver(book)
            runCurrent()
            assertEquals("plays: $plays", BookPlace(), run.at)
            assertEquals(plays, run.playing)
            if (plays) run.hear(20)
            run.driver.stopped()
            runCurrent()
            assertEquals("plays: $plays", BookPlace(0, if (plays) 20_000 else 0), run.kept.placeOf(book))
            assertFalse(run.finished)
        }
    }

    @Test
    fun `a mark on another book, or while a song plays, touches nothing that plays`() = runTest {
        val other = booksOf(listOf(song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)), BookMarks()).single()
        for ((playing, marked) in listOf(PlayingBook(book, 1) to other, null to book)) {
            val run = driving()
            run.playing = playing
            run.driver.playingChanged(true)
            run.store.markFinished(marked)
            runCurrent()
            run.store.startOver(marked)
            runCurrent()
            assertTrue(run.port.playing)
            assertEquals(emptyList<BookStart>(), run.went)
        }
    }

    @Test
    fun `a book marked finished goes to its start in the player too, so its card and Play there both play it from 0`() = runTest {
        for (plays in listOf(true, false)) {
            for (card in listOf(true, false)) {
                val run = Late(this, keptAt(1, 300_000), fails = false)
                run.goOn()
                run.hear(8)
                if (!plays) run.pause()
                run.store.markFinished(book)
                runCurrent()
                assertEquals("plays: $plays", BookPlace(), run.at)
                assertFalse(run.playing)
                assertTrue(run.finished)
                if (card) run.goOn() else run.page.play()
                run.hear(2)
                run.pause()
                assertEquals("plays: $plays, card: $card", BookPlace(0, 2_000), run.kept.placeOf(book))
                assertFalse(run.finished)
            }
        }
    }

    @Test
    fun `of two marks made close together the player follows the last`() = runTest {
        for (finished in listOf(true, false)) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            if (finished) run.store.startOver(book)
            run.store.markFinished(book)
            if (!finished) run.store.startOver(book)
            runCurrent()
            assertEquals("finished: $finished", !finished, run.playing)
            assertEquals(finished, run.finished)
            assertEquals(BookPlace(), run.at)
        }
    }

    @Test
    fun `a finished book listened to again is kept there also once the library numbers its parts anew`() = runTest {
        for (now in listOf(listOf(song("Audiobooks/Folder Book/0.mp3", album = "Folder Book", durationMs = 600_000)) + parts, parts.drop(1))) {
            val run = Late(this, keptAt(1, 300_000).finished(book, now = 2), fails = false)
            run.goOn()
            run.seek(1, 0)
            run.pause()
            run.known = Library.of(now + music, Settings())
            val book = run.known!!.books.single()
            run.page.play()
            run.hear(20)
            assertEquals("part ${now.indexOf(parts[1])}", BookPlace(now.indexOf(parts[1]), 15_000), run.store.state.value.placeOf(book))
            run.hear(2_380)
            run.pause()
            run.playMusic()
            assertEquals(BookPlace(now.indexOf(parts[1]), 2_400_000), run.kept.placeOf(book))
            assertFalse(run.kept.entryOf(book)!!.finished)
        }
    }

    @Test
    fun `a mark made while a song plays in the book's queue is followed once the song has played to its end`() = runTest {
        val other = booksOf(listOf(song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)), BookMarks()).single()
        for ((finished, away) in listOf(true to false, false to false, true to true, false to true)) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            run.addSong()
            run.byItself(2)
            run.hear(5)
            // Two books marked in one turn.
            if (away) run.store.markFinished(other)
            if (finished) run.store.markFinished(book) else run.store.startOver(book)
            if (!away) run.store.startOver(other)
            runCurrent()
            run.hear(5)
            assertEquals("the song plays on", BookPlace(2, 10_000), run.at)
            assertTrue(run.playing)
            if (away) {
                val queue = run.keepQueue()
                run.playMusic()
                run.hear(5)
                run.core.switch { it.resume(queue, run.core.now()) }
                runCurrent()
                assertEquals(2, run.at.partIndex)
            } else {
                // The song once more, as a second one would start.
                run.byItself(2)
            }
            run.hear(5)
            run.byItself(3)
            runCurrent()
            assertEquals("finished: $finished, away: $away", BookPlace(), run.at)
            assertEquals("finished: $finished, away: $away", !finished, run.playing)
            assertEquals("finished: $finished, away: $away", BookPlace(), run.kept.placeOf(book))
            if (!finished) run.hear(20)
            run.driver.stopped()
            runCurrent()
            assertEquals("finished: $finished, away: $away", BookPlace(0, if (finished) 0 else 20_000), run.kept.placeOf(book))
            assertEquals(finished, run.finished)
        }
    }

    @Test
    fun `a mark made while a song plays in the book's queue is followed also when the player skips the song`() = runTest {
        for (finished in listOf(true, false)) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            run.addSong()
            run.byItself(2)
            run.hear(5)
            if (finished) run.store.markFinished(book) else run.store.startOver(book)
            runCurrent()
            run.seek(3, 0)
            runCurrent()
            assertEquals("finished: $finished", BookPlace(), run.at)
            assertEquals("finished: $finished", !finished, run.playing)
            run.hear(if (finished) 0 else 5)
            run.driver.stopped()
            runCurrent()
            assertEquals("finished: $finished", BookPlace(0, if (finished) 0 else 5_000), run.kept.placeOf(book))
            assertEquals(finished, run.finished)
        }
    }

    @Test
    fun `of two books marked in one turn the one in the player goes to its start`() = runTest {
        val other = booksOf(listOf(song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)), BookMarks()).single()
        for (finished in listOf(true, false)) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            run.store.markFinished(book)
            if (finished) run.store.markFinished(other) else run.store.startOver(other)
            runCurrent()
            assertEquals("the other finished: $finished", BookPlace(), run.at)
            assertFalse("the other finished: $finished", run.playing)
            assertTrue("the other finished: $finished", run.finished)
        }
    }

    @Test
    fun `a mark on a book left in its queue is let go once the person starts it, by its card or Resume`() = runTest {
        for (finished in listOf(true, false)) {
            for (card in listOf(true, false)) {
                val run = Late(this, keptAt(1, 300_000), fails = false)
                run.goOn()
                run.hear(8)
                val queue = run.keepQueue()
                run.playMusic()
                run.hear(5)
                if (finished) run.store.markFinished(book) else run.store.startOver(book)
                runCurrent()
                run.takesLate = true
                if (card) run.goOn() else run.page.resume(queue)
                runCurrent()
                run.hear(5)
                val what = "finished: $finished, card: $card"
                assertTrue("$what: paused", run.playing)
                assertEquals(what, if (card) BookPlace(0, 5_000) else BookPlace(1, 313_000), run.at)
                run.pause()
                assertEquals(what, run.at, run.kept.placeOf(book))
                assertFalse(what, run.finished)
            }
        }
    }

    @Test
    fun `a song that ends the book's queue leaves the book at its kept place, in the player too`() = runTest {
        for (mark in listOf(null, true, false)) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            run.playLastSong()
            run.hear(5)
            if (mark == true) run.store.markFinished(book) else if (mark == false) run.store.startOver(book)
            runCurrent()
            val jumps = run.core.book.value.jumps
            run.queueEnds()
            val what = "finished: $mark"
            assertEquals("$what: jumps", if (mark == null) 1 else 0, run.core.book.value.jumps - jumps)
            val place = if (mark == null) BookPlace(1, 308_000) else BookPlace()
            assertEquals(what, place, run.at)
            assertFalse(what, run.playing)
            run.driver.stopped()
            advanceTimeBy(20_000)
            runCurrent()
            assertEquals(what, place, run.kept.placeOf(book))
            assertEquals(what, mark == true, run.finished)
            assertEquals("$what: after a restart", place.partIndex to place.positionMs, run.stored.current!!.let { it.index to it.positionMs })
            run.goOn()
            run.hear(2)
            run.pause()
            assertEquals(what, place.copy(positionMs = place.positionMs + 2_000), run.kept.placeOf(book))
            assertFalse(what, run.finished)
        }
    }

    private val orchard = song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)
    private val lowTide = song("Music/Harbour Glass/02 Low Tide.mp3", album = "Harbour Glass")
    private val shelf = Library.of(parts + music + lowTide + orchard, Settings())
    private val single = shelf.bookOf(orchard.path)!!

    /**
     * Where [of] stands as a song in its own queue, at [songAt], plays: heard from [from] on into the song ([playedOn]), or
     * the song tapped 8 s later. Its place is then [kept]. Parts of it come after the song, or none ([goesOn]). Or the
     * song [wentBack] once already, to the start of the book marked finished (true) or started over as it played, and the
     * book was heard from there on into the song again. With the parts in [another] order they stand as 1, 3, 2.
     */
    private class Stand(
        val name: String, val of: Book, val from: BookPlace, val songAt: Int, val playedOn: Boolean, val goesOn: Boolean, val kept: BookPlace, val wentBack: Boolean? = null, val another: Boolean = false,
    ) {
        /** The parts as the queue has them, without the song. */
        val order: List<Int> = if (another) listOf(0, 2, 1) else of.parts.indices.toList()

        /** Added by Play next; else at the end, and dragged up. */
        val playedNext: Boolean get() = songAt == order.indexOf(from.partIndex) + 1
    }

    private val stands: List<Stand> = listOf(
        Stand("played on into, parts after", book, BookPlace(0, 590_000), songAt = 1, playedOn = true, goesOn = true, kept = BookPlace(1, 0)),
        Stand("played on into, none after", book, BookPlace(2, 590_000), songAt = 3, playedOn = true, goesOn = false, kept = BookPlace()),
        Stand("played on into, one file", single, BookPlace(0, 890_000), songAt = 1, playedOn = true, goesOn = false, kept = BookPlace()),
        Stand("tapped, parts after", book, BookPlace(1, 300_000), songAt = 2, playedOn = false, goesOn = true, kept = BookPlace(1, 308_000)),
        Stand("tapped, none after", book, BookPlace(1, 300_000), songAt = 3, playedOn = false, goesOn = false, kept = BookPlace(1, 308_000)),
        Stand("tapped, one file", single, BookPlace(0, 300_000), songAt = 1, playedOn = false, goesOn = false, kept = BookPlace(0, 308_000)),
        Stand("above the book", book, BookPlace(1, 300_000), songAt = 0, playedOn = false, goesOn = true, kept = BookPlace(1, 308_000)),
        Stand("above one file", single, BookPlace(0, 300_000), songAt = 0, playedOn = false, goesOn = true, kept = BookPlace(0, 308_000)),
    )

    /** 1, the song, 3, 2 and 1, 3, the song, 2. */
    private val otherOrders: List<Stand> = listOf(
        Stand("1, song, 3, 2 played on into", book, BookPlace(0, 590_000), songAt = 1, playedOn = true, goesOn = true, kept = BookPlace(1, 0), another = true),
        Stand("1, 3, song, 2 played on into", book, BookPlace(2, 590_000), songAt = 2, playedOn = true, goesOn = true, kept = BookPlace(), another = true),
        Stand("1, song, 3, 2 tapped", book, BookPlace(0, 300_000), songAt = 1, playedOn = false, goesOn = true, kept = BookPlace(0, 308_000), another = true),
        Stand("1, 3, song, 2 tapped", book, BookPlace(2, 300_000), songAt = 2, playedOn = false, goesOn = true, kept = BookPlace(2, 308_000), another = true),
    )

    /** With the ones a song took back once already: the song comes again by itself only below a part. */
    private fun List<Stand>.andBackOnce(): List<Stand> = this + filter { it.songAt > 0 }.flatMap { stand ->
        val last = stand.order[stand.songAt - 1]
        val kept = if (last == stand.of.parts.lastIndex) BookPlace() else BookPlace(last + 1, 0)
        listOf(true, false).map { finished ->
            Stand("${stand.name}, back once, finished: $finished", stand.of, stand.from, stand.songAt, playedOn = true, stand.goesOn, kept, wentBack = finished, stand.another)
        }
    }

    /** The person's marks on the book, before the song or while it plays. */
    private enum class Marked(val finished: Boolean?, val before: Boolean) {
        NEVER(null, false), FINISHED_BEFORE(true, true), STARTED_OVER_BEFORE(false, true), FINISHED_DURING(true, false), STARTED_OVER_DURING(false, false)
    }

    /** How the song goes, from the player it plays in to the one the book is in then. */
    private enum class Way {
        TO_ITS_END, SWIPED, TRASHED, FILE_GONE, ERROR, UNDONE,
        SERVICE_ANEW_TO_ITS_END, SERVICE_ANEW_SWIPED, SERVICE_ANEW_FILE_GONE,
        KILLED_TO_ITS_END, KILLED_SWIPED, KILLED_FILE_GONE,
        ANOTHER_QUEUE_AND_BACK,

        // With the parts in another order only.
        SECOND_PLAYED_NEXT, SECOND_TAPPED, PAUSED_AND_CONTINUED, PART_UNPLAYABLE
    }

    /** When `books.json` is read. Read during the song or after it, it has the book at its start; else where the book was before the song. */
    private enum class Read { IN_TIME, DURING_THE_SONG, AFTER_IT, AFTER_IT_KJB_STARTED_AGAIN }

    private fun cannotBe(stand: Stand, marked: Marked, way: Way, read: Read): String? = when {
        stand.playedOn && marked.before -> "a part heard to its end comes after a mark before the song"
        read == Read.AFTER_IT_KJB_STARTED_AGAIN && way == Way.UNDONE -> "Undo goes with KJB"
        read == Read.AFTER_IT_KJB_STARTED_AGAIN && (way == Way.KILLED_TO_ITS_END || way == Way.KILLED_SWIPED) -> "KJB starts again before every late read"
        read == Read.AFTER_IT && (way == Way.KILLED_TO_ITS_END || way == Way.KILLED_SWIPED || way == Way.KILLED_FILE_GONE) -> "KJB starting again is a read of its own"
        way == Way.UNDONE && !stand.playedNext -> "the song came by no Play next"
        else -> null
    }

    /** The song plays in the queue of [stand]'s book, for 5 s; what takes its Play next back. */
    private fun TestScope.onTheSong(stand: Stand, marked: Marked, read: Read = Read.IN_TIME): Pair<Late, Undo> {
        val unread = read == Read.DURING_THE_SONG || read == Read.AFTER_IT
        val run = Late(this, BookState().withPlace(stand.of, if (unread) BookPlace() else stand.from, now = 1), books = shelf, fails = unread, of = stand.of)
        fun mark() = if (marked.finished == true) run.store.markFinished(stand.of) else run.store.startOver(stand.of)
        run.goOn()
        val queue = run.core.book.value.currentId!!
        if (stand.another) run.page.move(queue, 1, 2)
        runCurrent()
        if (unread) {
            repeat(stand.order.indexOf(stand.from.partIndex)) {
                run.hear(2)
                run.byItself(run.index + 1)
            }
            run.positionMs = stand.from.positionMs
        }
        run.hear(8)
        val undo = checkNotNull(if (stand.playedNext) run.page.playNext(listOf(music.ref)) else run.page.addToQueue(listOf(music.ref)))
        run.page.move(queue, run.core.book.value.current!!.items.indexOfFirst { it.song == music.ref }, stand.songAt)
        runCurrent()
        if (marked.before) mark()
        runCurrent()
        if (stand.playedOn) run.byItself(stand.songAt) else run.page.jump(queue, stand.songAt)
        run.hear(5)
        if (stand.wentBack != null) {
            if (stand.wentBack) run.store.markFinished(stand.of) else run.store.startOver(stand.of)
            runCurrent()
            run.songEnds()
            runCurrent()
            assertEquals("${stand.name}: the first time", BookPlace(), run.at)
            run.page.play()
            for (next in 1..stand.songAt) {
                run.hear(2)
                run.byItself(next)
            }
            run.hear(5)
        }
        if (marked.finished != null && !marked.before) mark()
        runCurrent()
        assertEquals("${stand.name}, $marked: the song", BookPlace(stand.songAt, 5_000) to true, run.at to run.playing)
        if (read == Read.DURING_THE_SONG) run.readAt()
        assertEquals(read != Read.AFTER_IT, run.store.readable)
        return run to undo
    }

    private fun Late.songEnds() = if (index < loaded.lastIndex) byItself(index + 1) else queueEnds()

    private fun Late.swipeSong() {
        page.remove(core.book.value.currentId!!, loaded[index])
    }

    /** The song goes by [way]: the player the book is in then. */
    private fun TestScope.goes(run: Late, undo: Undo, way: Way): Late {
        val again = when (way) {
            Way.SERVICE_ANEW_TO_ITS_END, Way.SERVICE_ANEW_SWIPED, Way.SERVICE_ANEW_FILE_GONE -> {
                run.pause()
                run.close()
                Late(this, run.kept, books = shelf, known = if (way == Way.SERVICE_ANEW_FILE_GONE) withoutSong else shelf, fails = false, of = run.of, anew = run)
            }
            Way.KILLED_TO_ITS_END, Way.KILLED_SWIPED, Way.KILLED_FILE_GONE -> {
                run.kill()
                Late(this, run.kept, queues = run.stored, books = shelf, known = if (way == Way.KILLED_FILE_GONE) withoutSong else shelf, fails = false, of = run.of)
            }
            else -> run
        }
        if (again !== run && again.known === shelf) {
            again.page.play()
            again.hear(2)
        }
        when (way) {
            Way.TO_ITS_END, Way.SERVICE_ANEW_TO_ITS_END, Way.KILLED_TO_ITS_END -> again.songEnds()
            Way.SWIPED, Way.SERVICE_ANEW_SWIPED, Way.KILLED_SWIPED -> again.swipeSong()
            Way.TRASHED -> again.core.trashed(setOf(music.path))
            Way.FILE_GONE -> again.songGone()
            Way.ERROR -> if (again.index < again.loaded.lastIndex) again.seek(again.index + 1, 0) else again.setPlayWhenReady(false)
            Way.UNDONE -> undo.undo()
            Way.SERVICE_ANEW_FILE_GONE, Way.KILLED_FILE_GONE -> Unit
            Way.ANOTHER_QUEUE_AND_BACK -> {
                val queue = again.keepQueue()
                again.playMusic()
                again.hear(5)
                again.page.resume(queue)
                runCurrent()
                again.hear(2)
                again.songEnds()
            }
            Way.SECOND_PLAYED_NEXT, Way.SECOND_TAPPED -> {
                checkNotNull(again.page.playNext(listOf(lowTide.ref)))
                runCurrent()
                if (way == Way.SECOND_TAPPED) again.page.jump(again.core.book.value.currentId!!, again.index + 1) else again.songEnds()
                again.hear(5)
                again.songEnds()
            }
            Way.PAUSED_AND_CONTINUED -> {
                again.pause()
                again.goOn()
                again.hear(2)
                again.songEnds()
            }
            Way.PART_UNPLAYABLE -> {
                again.unplayable = again.core.book.value.current!!.items.first { it.uid == again.loaded[again.index + 1] }.song.path
                again.songEnds()
            }
        }
        runCurrent()
        return again
    }

    private val withoutSong = Library.of(parts + lowTide + orchard, Settings())

    /** KJB starts again on the song while `books.json` cannot be read: the song goes by [way], and only then is the file read, before the first save of the part after it. */
    private fun TestScope.goesUnread(song: Late, undo: Undo, way: Way): Late {
        song.kill()
        val closed = way == Way.KILLED_FILE_GONE
        val run = Late(this, song.kept, queues = song.stored, books = shelf, known = if (closed) withoutSong else shelf, of = song.of)
        // The tries come 1, 3, 7, 15 and 31 s after the start.
        val readAt = testScheduler.currentTime + 31_000
        advanceTimeBy(17_000)
        if (!closed) {
            run.page.play()
            run.hear(5)
        }
        val again = if (closed) run else goes(run, undo, way)
        assertFalse(again.store.readable)
        run.fails = false
        if (again.playing) again.hear(((readAt - testScheduler.currentTime) / 1_000).toInt())
        advanceTimeBy(readAt - testScheduler.currentTime + 100)
        runCurrent()
        assertTrue(again.store.readable)
        return again
    }

    /** What is [wrong] in every cell that can be, given the player the book is in once the song went and its entry while the song played; `books.json` [read] then. */
    private fun TestScope.inEveryCell(stands: List<Stand>, read: Read, leftOutOf: Map<String, Int>, wrong: (stand: Stand, marked: Marked, way: Way, run: Late, entry: BookEntry) -> String?) {
        val all = mutableListOf<String>()
        val leftOut = mutableMapOf<String, Int>()
        for (stand in stands.andBackOnce()) for (marked in Marked.entries) for (way in Way.entries.filter { stand.another || it < Way.SECOND_PLAYED_NEXT }) {
            val no = cannotBe(stand, marked, way, read)
            if (no != null) {
                leftOut[no] = (leftOut[no] ?: 0) + 1
                continue
            }
            val (song, undo) = onTheSong(stand, marked, read)
            val entry = song.store.state.value.entryOf(stand.of)!!
            val run = if (read == Read.AFTER_IT_KJB_STARTED_AGAIN) goesUnread(song, undo, way) else goes(song, undo, way)
            if (read == Read.AFTER_IT) {
                song.fails = false
                if (run.playing) run.hear(31) else advanceTimeBy(31_100)
                assertTrue(run.store.readable)
            }
            run.driver.stopped()
            advanceTimeBy(20_000)
            runCurrent()
            wrong(stand, marked, way, run, entry)?.let { all += "${stand.name}, $marked, $way: $it" }
            run.close()
        }
        assertEquals("", all.joinToString("\n"))
        assertEquals(leftOutOf, leftOut)
    }

    private val leftOut = mapOf("a part heard to its end comes after a mark before the song" to 390, "the song came by no Play next" to 21)
    private val leftOutLate = mapOf("a part heard to its end comes after a mark before the song" to 390, "Undo goes with KJB" to 70, "KJB starts again before every late read" to 140)

    /**
     * The player, the queue and `books.json` at the book's kept place, playing on only into a part after the song and never
     * when finished; then Play plays from there. With the parts in another order the queue plays on, the kept place standing
     * till that part is heard, when the part before the song played to its end and nothing came between that the driver
     * cannot tell from a choice, or that it was not there for.
     */
    private fun TestScope.atTheKeptPlaceInEveryCell(stands: List<Stand>, read: Read, leftOutOf: Map<String, Int>) = inEveryCell(stands, read, leftOutOf) { stand, marked, way, run, _ ->
        fun says(player: BookPlace, queue: BookPlace, books: BookPlace, finished: Boolean, plays: Boolean) = "player $player, queue $queue, books.json $books, finished $finished, plays $plays"
        fun stands(): String {
            fun placeOf(item: QueueItem, positionMs: Long) = BookPlace(stand.of.parts.indexOfFirst { it.path == item.song.path }, positionMs)
            val player = placeOf(run.core.book.value.current!!.items.first { it.uid == run.loaded[run.index] }, run.positionMs)
            val queue = run.stored.current!!.let { placeOf(it.current!!, it.positionMs) }
            return "player $player, queue $queue, books.json ${run.file.placeOf(stand.of)}, finished ${run.file.entryOf(stand.of)!!.finished}, plays ${run.playing}"
        }
        val place = if (marked == Marked.NEVER) stand.kept else BookPlace()
        val finished = marked.finished ?: (stand.playedOn && stand.kept == BookPlace())
        // Nothing to skip to: the player stays on the song, the error showing.
        val stays = way == Way.ERROR && !stand.goesOn
        val plays = stand.goesOn && !finished && way != Way.SERVICE_ANEW_FILE_GONE && way != Way.KILLED_FILE_GONE
        // Read late, a part that came after the song at the kept place itself has played on meanwhile: from the way out to the read.
        val meanwhile = when (way) {
            Way.SERVICE_ANEW_TO_ITS_END, Way.SERVICE_ANEW_SWIPED -> 7_000L
            Way.ANOTHER_QUEUE_AND_BACK -> 2_000L
            else -> 9_000L
        }
        val started = read == Read.AFTER_IT_KJB_STARTED_AGAIN
        // The parts in another order, heard to the end into the song and unmarked: the queue plays on, also after Undo, a second song by Play next, a pause, and into a part that cannot be played. Not after the [forgotten] ways: the driver no longer knows how that part ended, and the book goes to its kept place.
        val queueGoesOn = stand.another && stand.playedOn && marked == Marked.NEVER && !started && way !in forgotten
        // The part after the song cannot be played: the player goes on to the one after it, or stops at the queue's last.
        val unplayable = way == Way.PART_UNPLAYABLE
        val stuck = unplayable && stand.songAt == stand.order.lastIndex && (queueGoesOn || started)
        // As in 4.7.0: a skip before the read, and a book kept at its start plays on in the part skipped to.
        val skipped = unplayable && started && !stuck && place == BookPlace()
        val next = if (!queueGoesOn && !skipped) place else BookPlace(
            stand.order[stand.songAt + if (unplayable && !stuck) 1 else 0],
            // Undo starts it where the song was.
            if (way != Way.UNDONE) 0 else if (read == Read.DURING_THE_SONG) 36_000 else 5_000,
        )
        val sounds = !stuck && (queueGoesOn || skipped || plays)
        val heardMs = when {
            !sounds -> 0
            read == Read.AFTER_IT -> 31_000
            skipped || started && place == BookPlace(stand.order[stand.songAt], 0) -> meanwhile
            else -> 0
        }
        val at = next.copy(positionMs = next.positionMs + heardMs)
        val song = BookPlace(-1, 5_000)
        val right = says(if (stays) song else at, if (stays) song else next, if (heardMs > 0) at else place, finished && heardMs == 0L, sounds)
        val now = stands()
        if (now != right) return@inEveryCell "$now, not $right"
        if (stays || queueGoesOn && stuck) return@inEveryCell null
        run.page.play()
        run.hear(2)
        run.pause()
        val then = at.copy(positionMs = at.positionMs + 2_000)
        stands().takeIf { it != says(then, then, then, finished = false, plays = false) }?.let { "then Play: $it" }
    }

    @Test
    fun `however a song in the book's queue goes the book is at its kept place, playing on only into a part after it, never when finished`() = runTest {
        atTheKeptPlaceInEveryCell(stands, Read.IN_TIME, leftOut)
    }

    @Test
    fun `so it is with books json read only after the song went`() = runTest {
        atTheKeptPlaceInEveryCell(stands, Read.AFTER_IT_KJB_STARTED_AGAIN, leftOutLate)
    }

    /** After these the book goes to its kept place, with the parts in another order too. */
    private val forgotten = setOf(
        Way.SERVICE_ANEW_TO_ITS_END, Way.SERVICE_ANEW_SWIPED, Way.SERVICE_ANEW_FILE_GONE, Way.KILLED_TO_ITS_END, Way.KILLED_SWIPED, Way.KILLED_FILE_GONE,
        Way.ANOTHER_QUEUE_AND_BACK, Way.SECOND_TAPPED,
    )

    @Test
    fun `with the book's parts in another order the queue plays on after a song when the part before it was heard to its end, else the book is at its kept place`() = runTest {
        val before = "a part heard to its end comes after a mark before the song" to 340
        atTheKeptPlaceInEveryCell(otherOrders, Read.IN_TIME, mapOf(before))
        atTheKeptPlaceInEveryCell(otherOrders, Read.DURING_THE_SONG, mapOf(before))
        atTheKeptPlaceInEveryCell(otherOrders, Read.AFTER_IT, mapOf(before, "KJB starting again is a read of its own" to 120))
        atTheKeptPlaceInEveryCell(otherOrders, Read.AFTER_IT_KJB_STARTED_AGAIN, mapOf(before, "Undo goes with KJB" to 40, "KJB starts again before every late read" to 80))
    }

    @Test
    fun `however a song in the book's queue goes the way back to the kept place writes nothing in books json`() = runTest {
        inEveryCell(stands, Read.IN_TIME, leftOut) { stand, _, way, run, entry ->
            val now = run.file.entryOf(stand.of)!!
            // Undo starts the part after where the song was, and it sounds there till the way back.
            val was = if (way == Way.UNDONE) entry.copy(lastPlayedAt = now.lastPlayedAt) else entry
            "$now, not $was".takeIf { now != was }
        }
    }

    @Test
    fun `a part the person picked that never started counts for no later one, nor does Play on the song`() = runTest {
        val ways = listOf<Pair<String, (Late) -> Unit>>(
            // Its file is gone: the player goes on to the part after it.
            "a gone part" to { run ->
                run.known = Library.of(parts.drop(1) + music, Settings())
                run.page.jump(run.core.book.value.currentId!!, 0)
            },
            "the card" to { run ->
                run.goOn()
                run.songEnds()
            },
            "the song again" to { run ->
                run.page.jump(run.core.book.value.currentId!!, 2)
                run.songEnds()
            },
        )
        for ((way, go) in ways) {
            val (run, _) = onTheSong(stands[3], Marked.NEVER)
            go(run)
            runCurrent()
            assertEquals(way, parts[1].path to 308_000L, run.core.book.value.current!!.let { queue -> queue.items.first { it.uid == run.loaded[run.index] }.song.path to run.positionMs })
            assertTrue(way, run.playing)
            run.close()
        }
        // One that does start stays where it was picked.
        val (run, _) = onTheSong(stands[3], Marked.NEVER)
        run.page.jump(run.core.book.value.currentId!!, 3)
        runCurrent()
        assertEquals(BookPlace(3, 0), run.at)
    }

    @Test
    fun `a pause on the way back to the kept place keeps the book there, not at the part it left`() = runTest {
        val (run, _) = onTheSong(stands[3], Marked.NEVER)
        run.songEnds()
        assertEquals("not there yet", BookPlace(3, 0), run.at)
        run.pause()
        assertEquals(BookPlace(1, 308_000), run.at)
        assertEquals(BookPlace(1, 308_000), run.kept.placeOf(book))
    }

    @Test
    fun `a book whose place cannot be read stays after a song where its queue has it, and nothing is written`() = runTest {
        val (song, _) = onTheSong(stands[3], Marked.NEVER)
        song.kill()
        for (gone in listOf(false, true)) {
            val run = Late(this, song.kept, queues = song.stored, books = shelf, known = if (gone) withoutSong else shelf)
            run.page.play()
            if (!gone) {
                run.hear(2)
                run.songEnds()
            }
            runCurrent()
            assertEquals("gone: $gone", parts[2].path to 0L, run.core.book.value.current!!.let { queue -> queue.items.first { it.uid == run.loaded[run.index] }.song.path to run.positionMs })
            assertTrue("gone: $gone", run.playing)
            run.hear(20)
            run.pause()
            assertEquals("gone: $gone", emptyList<BookState>(), run.saves)
            run.close()
        }
    }

    @Test
    fun `a book whose place is read only after the song before it ended goes to its kept place then, paused when finished`() = runTest {
        for (marked in listOf(Marked.NEVER, Marked.FINISHED_BEFORE, Marked.STARTED_OVER_BEFORE)) {
            val (song, _) = onTheSong(stands[3], marked)
            song.kill()
            val run = Late(this, song.kept, queues = song.stored, books = shelf, known = shelf)
            // So the read comes before the first save of the part's place.
            advanceTimeBy(20_000)
            run.page.play()
            run.hear(5)
            run.songEnds()
            run.hear(5)
            assertTrue("$marked: before the read", run.playing)
            run.fails = false
            advanceTimeBy(1_100)
            runCurrent()
            assertTrue(run.store.readable)
            assertEquals("$marked: plays", marked != Marked.FINISHED_BEFORE, run.playing)
            run.pause()
            val entry = run.store.state.value.entryOf(book)!!
            assertEquals("$marked: finished", marked.finished == true, entry.finished)
            val kept = if (marked == Marked.NEVER) stands[3].kept else BookPlace()
            assertEquals("$marked", kept, run.at)
            run.close()
        }
    }

    @Test
    fun `a half-heard book goes to its kept place also when the part after a song was heard for a while, or paused, before the read`() = runTest {
        for (pauses in listOf(false, true)) {
            val (song, _) = onTheSong(stands[3], Marked.NEVER)
            song.kill()
            val run = Late(this, song.kept, queues = song.stored, books = shelf)
            run.page.play()
            run.hear(2)
            run.songEnds()
            // Past the first save of the part's place.
            run.hear(20)
            if (pauses) run.pause()
            assertEquals("pauses: $pauses", BookPlace(3, 20_000), run.at)
            assertEquals("pauses: $pauses", 2, run.store.state.value.placeOf(book).partIndex)
            run.fails = false
            advanceTimeBy(9_100)
            runCurrent()
            assertTrue(run.store.readable)
            assertEquals("pauses: $pauses", BookPlace(1, 308_000) to !pauses, run.at to run.playing)
            run.driver.stopped()
            runCurrent()
            assertEquals("pauses: $pauses", BookPlace(1, 308_000), run.kept.placeOf(book))
            run.close()
        }
    }

    @Test
    fun `a mark while a song plays again in the book's queue is followed as the first one was`() = runTest {
        for (finished in listOf(true, false)) {
            // Finished before the song first played: it took the player to the start, paused, with no mark meanwhile.
            val (run, _) = onTheSong(stands[3], Marked.FINISHED_BEFORE)
            run.songEnds()
            runCurrent()
            assertEquals(BookPlace() to false, run.at to run.playing)
            run.page.play()
            run.hear(2)
            run.byItself(1)
            run.hear(2)
            run.byItself(2)
            run.hear(5)
            if (finished) run.store.markFinished(book) else run.store.startOver(book)
            runCurrent()
            run.songEnds()
            runCurrent()
            assertEquals("finished: $finished", BookPlace() to !finished, run.at to run.playing)
            run.driver.stopped()
            runCurrent()
            assertEquals("finished: $finished", BookPlace() to finished, run.kept.placeOf(book) to run.kept.entryOf(book)!!.finished)
            run.close()
        }
    }

    @Test
    fun `whatever else comes to the queue or the book while a song plays, the book goes on from its kept place`() = runTest {
        val left = BookPlace(1, 308_000)
        val ways = listOf<Triple<String, BookPlace, (Late) -> Unit>>(
            Triple("two songs in a row", left) { run ->
                checkNotNull(run.page.playNext(listOf(lowTide.ref)))
                runCurrent()
                run.byItself(3)
                run.hear(5)
                run.songEnds()
            },
            Triple("a file of another book", left) { run ->
                checkNotNull(run.page.playNext(listOf(orchard.ref)))
                runCurrent()
                run.byItself(3)
                run.hear(5)
                assertNull(run.store.state.value.entryOf(single))
                run.songEnds()
            },
            Triple("the song swiped, and Undo", left) { run ->
                val undo = checkNotNull(run.page.remove(run.core.book.value.currentId!!, run.loaded[run.index]))
                runCurrent()
                assertEquals(left, run.at)
                undo.undo()
            },
            Triple("a restore", BookPlace(0, 120_000)) { run ->
                run.store.change { it.withPlace(book, BookPlace(0, 120_000), now = 9_000_000) }
                runCurrent()
                run.songEnds()
            },
        )
        for ((way, at, goes) in ways) {
            val (run, _) = onTheSong(stands[3], Marked.NEVER)
            goes(run)
            runCurrent()
            val playing = run.core.book.value.current!!.items.first { it.uid == run.loaded[run.index] }.song.path
            assertEquals(way, Triple(parts[at.partIndex].path, at.positionMs, true), Triple(playing, run.positionMs, run.playing))
            run.driver.stopped()
            runCurrent()
            assertEquals(way, at, run.kept.placeOf(book))
            run.close()
        }
    }

    @Test
    fun `a book heard to its end stays finished through music and another book after it, its place read or not`() = runTest {
        for (of in listOf(book, single)) {
            for (read in listOf(true, false)) {
                val last = of.parts.lastIndex
                val run = Late(this, BookState().withPlace(of, BookPlace(last, 500_000), now = 1), books = shelf, fails = !read, of = of)
                run.page.playFrom(of.parts.map { it.ref }, last, 500_000, bookSource(of))
                run.hear(20)
                run.queueEnds()
                run.playMusic()
                run.hear(5)
                val other = if (of === book) single else book
                run.page.playFrom(other.parts.map { it.ref }, 0, 0, bookSource(other))
                run.hear(20)
                run.pause()
                run.fails = false
                advanceTimeBy(31_000)
                runCurrent()
                assertTrue(run.store.readable)
                val what = "${of.title}, read: $read"
                assertEquals(what, true to BookPlace(), run.store.state.value.let { it.entryOf(of)!!.finished to it.placeOf(of) })
                assertEquals(what, BookPlace(0, 20_000), run.store.state.value.placeOf(other))
                run.close()
            }
        }
    }

    @Test
    fun `a finished book the person starts by hand, or seeks in, before its place is read plays on once it is`() = runTest {
        val ways = listOf<Triple<String, BookPlace, (Late) -> Unit>>(
            Triple("its card", BookPlace(0, 4_000)) { it.goOn() },
            Triple("a part picked after a song", BookPlace(3, 4_000)) { it.page.jump(it.core.book.value.currentId!!, 3) },
            Triple("a seek in the part after the song", BookPlace(3, 104_000)) {
                it.songEnds()
                it.seek(3, 100_000)
            },
        )
        for ((way, at, byHand) in ways) {
            val (song, _) = onTheSong(stands[3], Marked.FINISHED_BEFORE)
            song.kill()
            val card = way == "its card"
            val run = Late(this, song.kept, queues = if (card) QueueBook() else song.stored, books = shelf)
            val readAt = testScheduler.currentTime + 31_000
            advanceTimeBy(17_000)
            if (!card) {
                run.page.play()
                run.hear(5)
            }
            byHand(run)
            run.hear(4)
            assertFalse(way, run.store.readable)
            run.fails = false
            advanceTimeBy(readAt - testScheduler.currentTime + 100)
            runCurrent()
            assertTrue(way, run.store.readable)
            assertEquals(way, at to true, run.at to run.playing)
            run.pause()
            assertFalse(way, run.finished)
            run.close()
        }
    }

    @Test
    fun `a part of the book gone or renamed as KJB starts again is no song of its queue`() = runTest {
        val renamed = song("Audiobooks/Folder Book/2b.mp3", album = "Folder Book", durationMs = 600_000)
        for ((files, at) in listOf(listOf(parts[0], parts[2]) to (parts[2].path to 0L), listOf(parts[0], renamed, parts[2]) to (renamed.path to 5_000L))) {
            val queue = QueueBook().play(listOf(parts[0], if (renamed in files) renamed else parts[1], parts[2]).map { it.ref }, 1, bookSource(book), now = 1).book.place(1, 5_000)
            for (late in listOf(false, true)) {
                val run = Late(this, keptAt(1, 300_000).finished(book, now = 2), queues = queue, books = Library.of(files + music, Settings()), fails = late)
                runCurrent()
                fun stands() = run.core.book.value.current!!.items.first { it.uid == run.loaded[run.index] }.song.path to run.positionMs
                run.fails = false
                advanceTimeBy(5_000)
                runCurrent()
                assertTrue(run.store.readable)
                assertEquals("late: $late", at, stands())
                run.page.play()
                run.hear(2)
                assertEquals("late: $late", at.copy(second = at.second + 2_000) to true, stands() to run.playing)
            }
        }
    }

    @Test
    fun `a part told started before the library is read is no song, and the book plays on into its next part`() = runTest {
        val run = Late(this, keptAt(1, 300_000), queues = bookQueue(1).place(1, 590_000), known = null, fails = false)
        run.page.play()
        run.hear(2)
        run.known = library
        run.hear(5)
        run.byItself(2)
        runCurrent()
        assertEquals(BookPlace(2, 0) to true, run.at to run.playing)
    }

    @Test
    fun `a book's queue that comes back by itself after another queue's song stays where it stands`() = runTest {
        val run = Late(this, keptAt(1, 300_000), fails = false)
        run.goOn()
        run.hear(8)
        val queue = run.keepQueue()
        run.playMusic()
        run.hear(5)
        run.store.markFinished(book)
        run.core.upkeep { it.resume(queue, run.core.now()).book }
        runCurrent()
        assertEquals(BookPlace(1, 308_000) to true, run.at to run.playing)
    }

    @Test
    fun `a book left for a song in mid-part plays through to its end by itself, the song once more`() = runTest {
        val (run, _) = onTheSong(stands[3], Marked.NEVER)
        val heard = mutableListOf<BookPlace>()
        repeat(4) {
            run.songEnds()
            runCurrent()
            heard += run.at
            run.hear(3)
            run.positionMs = 599_000
            run.hear(1)
        }
        // The queue: two parts, the song, the last part.
        assertEquals(listOf(BookPlace(1, 308_000), BookPlace(2, 0), BookPlace(3, 0), BookPlace()), heard)
        assertTrue(run.finished)
        assertEquals(BookPlace(), run.kept.placeOf(book))
    }

    @Test
    fun `after a song the player does not go again and again to a part that cannot be played`() = runTest {
        val (run, _) = onTheSong(stands[3], Marked.NEVER)
        run.songEnds()
        runCurrent()
        assertEquals(BookPlace(1, 308_000), run.at)
        // The player skips the part, and the song plays to its end.
        run.seek(2, 0)
        run.songEnds()
        runCurrent()
        assertEquals(BookPlace(3, 0), run.at)
        assertTrue(run.playing)
        // Its place is kept till the part playing on in its stead is heard.
        run.driver.stopped()
        runCurrent()
        assertEquals(BookPlace(1, 308_000), run.kept.placeOf(book))
        run.hear(2)
        run.pause()
        assertEquals(BookPlace(2, 2_000), run.kept.placeOf(book))

        // Paused there before it sounded, and the song picked again: it is to go there once more.
        val (again, _) = onTheSong(stands[3], Marked.NEVER)
        again.songEnds()
        runCurrent()
        again.pause()
        again.page.jump(again.core.book.value.currentId!!, 2)
        again.hear(2)
        again.songEnds()
        runCurrent()
        assertEquals(BookPlace(1, 308_000), again.at)
    }

    @Test
    fun `nor does it when the kept place was read only after the song`() = runTest {
        val (song, _) = onTheSong(stands[3], Marked.NEVER)
        song.kill()
        val run = Late(this, song.kept, queues = song.stored, books = shelf)
        run.unplayable = parts[1].path
        advanceTimeBy(20_000)
        run.page.play()
        run.hear(5)
        run.songEnds()
        run.hear(5)
        assertEquals(BookPlace(3, 5_000), run.at)
        run.fails = false
        advanceTimeBy(1_100)
        runCurrent()
        assertTrue(run.store.readable)
        assertEquals("skipped to the song after it", BookPlace(2, 0) to true, run.at to run.playing)
        run.hear(5)
        run.songEnds()
        runCurrent()
        assertEquals(BookPlace(3, 0) to true, run.at to run.playing)
        run.driver.stopped()
        runCurrent()
        assertEquals(BookPlace(1, 308_000), run.kept.placeOf(book))
    }

    /** The file the player is in and where, and whether it plays. */
    private val Late.playsAt: Triple<String, Long, Boolean> get() = Triple(core.book.value.current!!.items.first { it.uid == loaded[index] }.song.path, positionMs, playing)

    /** Part [from] of the book's queue plays to its end into a song, heard for 5 s: 1, the song, 2, 3, say; with the parts in [another] order 1, the song, 3, 2 or 1, 3, the song, 2. */
    private fun TestScope.intoASong(from: Int, another: Boolean): Late {
        val run = Late(this, keptAt(from, 590_000), fails = false)
        run.goOn()
        run.hear(8)
        if (another) run.page.move(run.core.book.value.currentId!!, 1, 2)
        checkNotNull(run.page.playNext(listOf(music.ref)))
        runCurrent()
        run.byItself(run.index + 1)
        run.hear(5)
        return run
    }

    @Test
    fun `a queue with the book's parts in another order plays each of them after a song, unless the book was marked during it`() = runTest {
        // Part 1, the song, 3, 2; and 1, 3, the song, 2. The part before the song plays to its end.
        for ((from, next) in listOf(0 to 2, 2 to 1)) {
            for (marked in listOf(null, true, false)) {
                for (swiped in listOf(false, true)) {
                    val what = "from $from, finished: $marked, swiped: $swiped"
                    val run = intoASong(from, another = true)
                    // A finished book's sheet offers Start over only.
                    if (marked == false || marked == true && run.finished) run.store.startOver(book)
                    if (marked == true) run.store.markFinished(book)
                    runCurrent()
                    if (swiped) run.swipeSong() else run.songEnds()
                    runCurrent()
                    if (marked != null) {
                        assertEquals(what, Triple(parts[0].path, 0L, !marked), run.playsAt)
                        assertEquals(what, BookPlace() to marked, run.kept.placeOf(book) to run.finished)
                    } else {
                        assertEquals(what, Triple(parts[next].path, 0L, true), run.playsAt)
                        // Till it is heard the book stays as the part before the song left it.
                        run.driver.stopped()
                        runCurrent()
                        assertEquals(what, if (from == 2) BookPlace() to true else BookPlace(1, 0) to false, run.kept.placeOf(book) to run.finished)
                        run.hear(5)
                        run.driver.stopped()
                        runCurrent()
                        assertEquals(what, BookPlace(next, 5_000) to false, run.kept.placeOf(book) to run.finished)
                        if (run.index < run.loaded.lastIndex) {
                            run.byItself(run.index + 1)
                            assertEquals(what, Triple(parts[1].path, 0L, true), run.playsAt)
                            run.hear(5)
                        }
                        run.pause()
                        assertEquals(what, BookPlace(1, 5_000) to false, run.kept.placeOf(book) to run.finished)
                        run.queueEnds()
                        assertTrue(what, run.finished)
                    }
                    run.close()
                }
            }
        }
    }

    @Test
    fun `so it does when books json is read during or after the song, unless that has a place of its own`() = runTest {
        for ((from, next) in listOf(0 to 2, 2 to 1)) for (own in listOf(false, true)) for (after in listOf(false, true)) {
            val what = "from $from, a place of its own: $own, read after the song: $after"
            val run = Late(this, if (own) keptAt(1, 300_000) else keptAt(0, 0))
            run.goOn()
            run.page.move(run.core.book.value.currentId!!, 1, 2)
            run.hear(8)
            if (from == 2) run.byItself(1)
            run.hear(8)
            checkNotNull(run.page.playNext(listOf(music.ref)))
            runCurrent()
            run.byItself(run.index + 1)
            run.hear(5)
            assertFalse(what, run.store.readable)
            if (!after) run.readAt()
            run.songEnds()
            runCurrent()
            run.hear(5)
            if (after) run.readAt()
            assertTrue(what, run.store.readable)
            val (path, positionMs, plays) = run.playsAt
            assertTrue(what, plays)
            // Heard to its end meanwhile, the book is finished, whatever the file says.
            val goes = own && from == 0
            assertEquals(what, parts[if (goes) 1 else next].path, path)
            // Read after the song, the part after it sounded for some of the time till then.
            if (goes && after) assertTrue("$what: $positionMs", positionMs in 300_000L..336_000L) else assertEquals(what, (if (goes) 300_000L else 0L) + if (after) 36_000L else 5_000L, positionMs)
            run.close()
        }
    }

    /** KJB starts again on the song at [songAt] in the book's queue, which ends [before] seconds before the try to read `books.json`, with [kept], that comes 31 s after the start. */
    private fun TestScope.songEndsUnread(songAt: Int, kept: BookState, before: Int): Late {
        val first = Late(this, BookState(), fails = false)
        first.goOn()
        val queue = first.core.book.value.currentId!!
        checkNotNull(first.page.addToQueue(listOf(music.ref)))
        first.page.move(queue, 3, songAt)
        runCurrent()
        first.page.jump(queue, songAt)
        first.hear(5)
        first.kill()
        val run = Late(this, kept, queues = first.stored)
        advanceTimeBy((26 - before) * 1_000L)
        run.page.play()
        run.hear(5)
        assertEquals(Triple(music.path, true, false), Triple(run.playsAt.first, run.playing, run.store.readable))
        run.songEnds()
        runCurrent()
        return run
    }

    @Test
    fun `a part picked after a song plays on once books json is read`() = runTest {
        val run = songEndsUnread(songAt = 1, keptAt(1, 300_000), before = 9)
        // As on the iPhone: Android's player is silent at the tap, and the place is kept then.
        run.buffers = false
        run.hear(3)
        run.chapter(2)
        run.hear(3)
        run.fails = false
        run.hear(5)
        assertTrue(run.store.readable)
        assertEquals(Triple(parts[2].path, 8_000L, true), run.playsAt)
        run.pause()
        assertEquals(BookPlace(2, 8_000), run.kept.placeOf(book))
    }

    @Test
    fun `a part heard for a while after a song plays on once books json is read with no place of the book's`() = runTest {
        for (kept in listOf(BookState(), keptAt(0, 0), BookState().finished(book, now = 1))) {
            val run = songEndsUnread(songAt = 0, kept, before = 24)
            run.hear(17)
            run.fails = false
            run.hear(10)
            assertTrue(run.store.readable)
            assertEquals("$kept", Triple(parts[0].path, 27_000L, true), run.playsAt)
            run.pause()
            assertEquals("$kept", BookPlace(0, 27_000) to false, run.kept.placeOf(book) to run.finished)
            run.close()
        }
    }

    @Test
    fun `a book marked finished after a song and played again plays on once books json is read`() = runTest {
        val run = songEndsUnread(songAt = 0, keptAt(1, 300_000), before = 9)
        run.hear(2)
        run.store.markFinished(book)
        runCurrent()
        assertEquals(Triple(parts[0].path, 0L, false), run.playsAt)
        run.page.play()
        run.fails = false
        run.hear(10)
        assertTrue(run.store.readable)
        assertEquals(Triple(parts[0].path, 10_000L, true), run.playsAt)
        run.pause()
        assertEquals(BookPlace(0, 10_000) to false, run.kept.placeOf(book) to run.finished)
    }

    @Test
    fun `a part after a song that stands near the book's kept place as books json is read plays on`() = runTest {
        // Past the kept place by more than 3 s before the place is first kept, 10 s into the part.
        val run = songEndsUnread(songAt = 0, keptAt(0, 4_000), before = 5)
        run.fails = false
        run.hear(9)
        assertTrue(run.store.readable)
        assertEquals(Triple(parts[0].path, 9_000L, true), run.playsAt)
        run.pause()
        assertEquals(BookPlace(0, 9_000), run.kept.placeOf(book))
    }

    @Test
    fun `a place the person goes to after a song is kept without Play`() = runTest {
        val run = Late(this, keptAt(1, 300_000), fails = false)
        run.goOn()
        run.hear(8)
        checkNotNull(run.page.playNext(listOf(music.ref)))
        runCurrent()
        run.page.jump(run.core.book.value.currentId!!, 2)
        run.hear(5)
        run.pause()
        run.swipeSong()
        runCurrent()
        assertEquals(Triple(parts[1].path, 308_000L, false), run.playsAt)
        run.page.seekTo(400_000)
        run.close()
        assertEquals(BookPlace(1, 400_000), run.kept.placeOf(book))
    }

    @Test
    fun `a part that came by itself before the library is read leaves the kept place, unless it is heard after that`() = runTest {
        for (song in listOf(true, false)) for (heard in listOf(false, true)) {
            val what = "after a song: $song, heard: $heard"
            val first = Late(this, keptAt(0, if (song) 300_000 else 587_000), fails = false)
            first.goOn()
            first.hear(8)
            if (song) {
                checkNotNull(first.page.playNext(listOf(music.ref)))
                runCurrent()
                first.page.jump(first.core.book.value.currentId!!, 1)
                first.hear(5)
            }
            first.kill()
            val run = Late(this, first.kept, queues = first.stored, known = null, fails = false)
            run.page.play()
            run.hear(2)
            run.byItself(run.index + 1)
            run.hear(5)
            if (!heard) run.pause()
            run.known = library
            if (heard) run.hear(2)
            run.pause()
            assertEquals(what, Triple(parts[1].path, if (heard) 7_000L else 5_000L, false), run.playsAt)
            run.close()
            assertEquals(what, if (heard) BookPlace(1, 7_000) else first.kept.placeOf(book), run.kept.placeOf(book))
        }
    }

    /** The library with "Not a book" on the book's folder. */
    private val asMusic = Library.of(parts + music, Settings(), BookMarks(notFolders = setOf(book.folder)))

    @Test
    fun `a book heard as music and marked as a book again goes on from where it was heard to`() = runTest {
        val wrong = mutableListOf<String>()
        for ((to, again) in listOf(2 to false, 1 to false, 2 to true)) for (tapped in listOf(false, true)) {
            var end = Late(this, keptAt(0, 590_000), fails = false)
            end.goOn()
            end.hear(8)
            end.known = asMusic
            if (again) {
                end.kill()
                end = Late(this, end.kept, queues = end.stored, known = asMusic, fails = false)
                end.page.play()
            }
            for (part in 1..to) {
                end.byItself(part)
                end.hear(5)
            }
            end.pause()
            end.known = library
            runCurrent()
            if (tapped) {
                end.playMusic()
                runCurrent()
                end.kill()
            } else end.close()
            val outside = end.stored.play(listOf(music.ref), 0, QueueSource(SourceKind.OPENED, "", ""), now = testScheduler.currentTime).book
            val roads = mapOf(
                "music, closed twice" to {
                    val run = Late(this, end.kept, queues = end.stored, fails = false)
                    run.playMusic()
                    run.hear(20)
                    run.pause()
                    run.close()
                    Late(this, run.kept, queues = run.stored, fails = false)
                },
                "music from another app before the queue is loaded" to { Late(this, end.kept, queues = outside, fails = false).also { it.page.play(); it.hear(20) } },
                "a backup restored without the queue" to { Late(this, end.kept, fails = false) },
            )
            for ((road, start) in roads) {
                val run = start()
                run.goOn()
                run.hear(2)
                if (run.playsAt != Triple(parts[to].path, 7_000L, true)) wrong += "into ${to + 1}, started again: $again, music tapped: $tapped, $road: ${run.playsAt}"
                run.close()
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test
    fun `a finished book heard as music is finished no more once its folder is a book again, one not heard stays so`() = runTest {
        for (heard in listOf(true, false)) for (tapped in listOf(false, true)) {
            val run = Late(this, BookState().finished(book, now = 1), queues = bookQueue(), known = asMusic, fails = false)
            if (heard) {
                run.page.play()
                run.byItself(1)
                run.hear(5)
                run.pause()
            }
            run.known = library
            runCurrent()
            if (tapped) {
                run.playMusic()
                runCurrent()
                run.kill()
            } else run.close()
            assertEquals("heard: $heard, music tapped: $tapped", (if (heard) BookPlace(1, 5_000) else BookPlace()) to !heard, run.kept.placeOf(book) to run.finished)
        }
    }

    @Test
    fun `a song heard in a finished book's queue is no listen of the part picked after it`() = runTest {
        val run = Late(this, BookState().finished(book, now = 1), queues = bookQueue(), fails = false)
        val queue = run.core.book.value.currentId!!
        checkNotNull(run.page.playNext(listOf(music.ref)))
        runCurrent()
        run.page.jump(queue, 1)
        run.hear(5)
        run.page.jump(queue, 2)
        runCurrent()
        run.pause()
        run.close()
        assertEquals(BookPlace() to true, run.kept.placeOf(book) to run.finished)
    }

    @Test
    fun `a part taken out once its folder is a book again stays out`() = runTest {
        for (plays in listOf(false, true)) {
            val run = Late(this, keptAt(0, 590_000), queues = bookQueue(1), known = asMusic, fails = false)
            run.page.play()
            run.hear(5)
            if (!plays) run.pause()
            run.known = library
            runCurrent()
            run.page.remove(run.core.book.value.currentId!!, run.loaded[1])
            runCurrent()
            assertEquals("plays: $plays", Triple(parts[2].path, 0L, plays) to 2, run.playsAt to run.loaded.size)
            run.close()
            assertEquals("plays: $plays", BookPlace(2, 0), run.kept.placeOf(book))
        }
    }

    @Test
    fun `a book marked again while it plays, or as KJB closes before the library is grouped, is kept where the part began or was heard to`() = runTest {
        for ((grouped, place) in listOf(true to BookPlace(1, 5_000), false to BookPlace(1, 0))) {
            val run = Late(this, keptAt(0, 590_000), fails = false)
            run.goOn()
            run.hear(8)
            run.known = asMusic
            run.byItself(1)
            run.hear(5)
            if (grouped) run.known = library
            run.close()
            assertEquals("grouped: $grouped", place, run.kept.placeOf(book))
        }
    }

    @Test
    fun `a part come to after a song, its folder marked as a book again before it is heard, leaves the kept place when it is taken out, once heard it is kept`() = runTest {
        for (heard in listOf(false, true)) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(1)
            checkNotNull(run.page.playNext(listOf(music.ref)))
            run.page.jump(run.core.book.value.currentId!!, 2)
            run.hear(5)
            run.pause()
            val kept = run.kept.placeOf(book)
            run.known = asMusic
            run.page.play()
            run.byItself(3)
            run.known = library
            runCurrent()
            if (heard) run.hear(5)
            run.page.remove(run.core.book.value.currentId!!, run.loaded[3])
            runCurrent()
            run.close()
            assertEquals("heard: $heard", if (heard) BookPlace(2, 5_000) else kept, run.kept.placeOf(book))
        }
    }

    @Test
    fun `a part picked after one found late is kept when it is left for music unheard`() = runTest {
        val run = Late(this, keptAt(0, 590_000), queues = bookQueue(), known = asMusic, fails = false)
        // Loading would keep the part picked at once.
        run.buffers = false
        run.page.play()
        run.hear(5)
        run.byItself(1)
        run.known = library
        runCurrent()
        run.page.jump(run.core.book.value.currentId!!, 2)
        runCurrent()
        run.playMusic()
        runCurrent()
        run.kill()
        assertEquals(BookPlace(2, 0), run.kept.placeOf(book))
    }

    @Test
    fun `a part left before its end is kept where it was last heard, also one taken out`() = runTest {
        for (finished in listOf(false, true)) {
            val kept = if (finished) BookState().finished(book, now = 1) else keptAt(1, 300_000)
            val heard = if (finished) BookPlace(0, 5_000) else BookPlace(1, 305_000)
            val ways = listOf<Triple<String, BookPlace, (Late) -> Unit>>(
                Triple("taken out", heard) { run -> run.page.remove(run.core.book.value.currentId!!, run.loaded[run.index]) },
                Triple("the next picked", heard) { run -> run.page.jump(run.core.book.value.currentId!!, 2) },
            )
            for ((way, place, leave) in ways) {
                val run = Late(this, kept, fails = false)
                // Loading would keep the part picked at once.
                run.buffers = false
                run.goOn()
                run.hear(5)
                leave(run)
                runCurrent()
                run.kill()
                assertEquals("$way, finished: $finished", place to false, run.kept.placeOf(book) to run.finished)
            }
        }
    }

    @Test
    fun `a part that came by itself before books json and its marks are read leaves the kept place`() = runTest {
        val first = Late(this, keptAt(0, 587_000), fails = false)
        first.goOn()
        first.hear(8)
        first.kill()
        val run = Late(this, first.kept, queues = first.stored, known = asMusic)
        run.page.play()
        run.hear(2)
        run.byItself(1)
        run.hear(5)
        run.pause()
        run.fails = false
        advanceTimeBy(31_100)
        assertTrue(run.store.readable)
        run.known = library
        run.close()
        assertEquals(first.kept.placeOf(book), run.kept.placeOf(book))
    }

    @Test
    fun `whatever is taken out of the queue or moved in it during the song, the part after the song plays`() = runTest {
        val ways = listOf<Triple<String, Int, (Late) -> Unit>>(
            Triple("1 taken out of 1, the song, 3, 2", 2) { run ->
                run.page.remove(run.core.book.value.currentId!!, run.loaded[0])
            },
            Triple("1 and 3 taken out of 1, 3, the song, 2", 1) { run ->
                run.loaded.take(2).forEach { run.page.remove(run.core.book.value.currentId!!, it) }
            },
            Triple("1 and 2 played next in 1, 2, the song, 3", 0) { run -> run.page.playNext(parts.take(2).map { it.ref }) },
            Triple("the song dragged below 2 in 1, the song, 2, 3", 2) { run -> run.page.move(run.core.book.value.currentId!!, 1, 2) },
            Triple("2 taken out of 1, the song, 2, 3", 2) { run ->
                run.page.remove(run.core.book.value.currentId!!, run.loaded[2])
            },
            Triple("another book marked in 1, the song, 3, 2", 2) { run -> run.store.markFinished(single) },
        )
        val before = listOf(0 to true, 2 to true, 1 to false, 0 to false, 0 to false, 0 to true)
        for ((way, start) in ways.zip(before)) {
            val (what, part, edit) = way
            val run = intoASong(start.first, another = start.second)
            edit(run)
            runCurrent()
            run.songEnds()
            runCurrent()
            assertEquals(what, Triple(parts[part].path, 0L, true), run.playsAt)
            run.close()
        }
        // Not once a restore has changed the book.
        val restored = intoASong(2, another = true)
        assertTrue(restored.finished)
        restored.store.change { it.startOver(book) }
        restored.songEnds()
        runCurrent()
        assertEquals(Triple(parts[0].path, 0L, true), restored.playsAt)
    }

    @Test
    fun `after a song the person picked, or one that ends the queue, the book goes on at the part after the one heard to its end`() = runTest {
        val picked = Late(this, keptAt(0, 590_000), books = shelf, fails = false)
        picked.goOn()
        picked.hear(8)
        val queue = picked.core.book.value.currentId!!
        checkNotNull(picked.page.playNext(listOf(music.ref)))
        checkNotNull(picked.page.addToQueue(listOf(lowTide.ref)))
        picked.page.move(queue, 4, 3)
        runCurrent()
        picked.byItself(1)
        picked.hear(5)
        picked.page.jump(queue, 3)
        picked.hear(5)
        picked.songEnds()
        runCurrent()
        assertEquals(Triple(parts[1].path, 0L, true), picked.playsAt)

        val last = Late(this, keptAt(1, 590_000), fails = false)
        last.goOn()
        last.hear(8)
        last.page.remove(last.core.book.value.currentId!!, last.loaded[2])
        checkNotNull(last.page.playNext(listOf(music.ref)))
        runCurrent()
        last.byItself(2)
        last.hear(5)
        last.songEnds()
        runCurrent()
        assertEquals(Triple(parts[0].path, 0L, false), last.playsAt)
        last.driver.stopped()
        runCurrent()
        assertEquals(BookPlace(2, 0), last.kept.placeOf(book))
    }

    @Test
    fun `once the queue has ended, a song above the book is followed by its first part when the kept place's part is taken out`() = runTest {
        // The song above, 1, 2, a song with 3 taken out; and the song above, 2, 3, a song with 1 taken out.
        for ((from, out, right) in listOf(
            Triple(1, 2, Triple(parts[0].path, 0L, true)),
            Triple(2, 0, Triple(parts[1].path, 0L, true)),
        )) {
            val run = Late(this, keptAt(from, 590_000), books = shelf, fails = false)
            run.goOn()
            run.hear(8)
            val queue = run.core.book.value.currentId!!
            run.page.remove(queue, run.loaded[out])
            checkNotNull(run.page.playNext(listOf(music.ref)))
            checkNotNull(run.page.addToQueue(listOf(lowTide.ref)))
            run.page.move(queue, 3, 0)
            runCurrent()
            run.byItself(3)
            run.hear(5)
            run.queueEnds()
            assertEquals("from $from", Triple(lowTide.path, 0L, false), run.playsAt)
            run.page.play()
            run.hear(5)
            run.songEnds()
            runCurrent()
            assertEquals("from $from", right, run.playsAt)
            run.driver.stopped()
            runCurrent()
            assertEquals("from $from", (if (from == 1) BookPlace(2, 0) else BookPlace()) to (from == 2), run.kept.placeOf(book) to run.finished)
            run.close()
        }
    }

    @Test
    fun `a song below or above parts in another order is followed by the part after the one heard, or by the finished book's start`() = runTest {
        // 1, 3, 2, the song; and the song, 1, 3, 2.
        for ((above, right) in listOf(false to BookPlace(2, 0), true to BookPlace())) {
            val run = Late(this, keptAt(1, 590_000), fails = false)
            run.goOn()
            run.hear(8)
            val queue = run.core.book.value.currentId!!
            run.page.move(queue, 1, 2)
            checkNotNull(run.page.addToQueue(listOf(music.ref)))
            if (above) run.page.move(queue, 3, 0)
            runCurrent()
            if (above) {
                run.queueEnds()
                run.page.play()
            } else {
                run.byItself(3)
            }
            run.hear(5)
            run.songEnds()
            runCurrent()
            assertEquals("above: $above", Triple(parts[right.partIndex].path, 0L, false), run.playsAt)
            run.close()
            assertEquals("above: $above", right to above, run.kept.placeOf(book) to run.finished)
        }
    }

    @Test
    fun `a part taken out as it plays leaves the book at the part after it, one taken out while paused where it was heard to, for music or once KJB is killed`() = runTest {
        for (plays in listOf(false, true)) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            if (!plays) run.pause()
            run.page.remove(run.core.book.value.currentId!!, run.loaded[1])
            runCurrent()
            assertEquals("plays: $plays", Triple(parts[2].path, 0L, plays), run.playsAt)
            run.kill()
            // The player falls silent for a moment to load the next part, which keeps it; paused, nothing does.
            val kept = if (plays) BookPlace(2, 0) else BookPlace(1, 308_000)
            assertEquals("plays: $plays", kept, run.kept.placeOf(book))
            val music = Late(this, run.kept, queues = run.stored.play(listOf(music.ref), 0, QueueSource(SourceKind.OPENED, "opened", ""), now = 9_000_000).book, fails = false)
            music.page.play()
            music.hear(5)
            music.goOn()
            assertEquals("plays: $plays, then music", Triple(parts[kept.partIndex].path, kept.positionMs, true), music.playsAt)
            music.hear(2)
            music.pause()
            assertEquals("plays: $plays, then music", kept.copy(positionMs = kept.positionMs + 2_000), music.kept.placeOf(book))
            music.close()
        }
    }

    @Test
    fun `a part taken out of the queue before a song after it stays out, and the part after the song plays`() = runTest {
        partOutBySong("the song heard", "the song taken out too")
    }

    @Test
    fun `a part taken out of the queue during a song after it stays out, and the part after the song plays`() = runTest {
        partOutBySong("taken out during the song")
    }

    /** Part 2 is taken out of [1, 2, song, 3] in each of the [ways]: 3 plays after the song and is kept before a second of it is heard. */
    private fun TestScope.partOutBySong(vararg ways: String) {
        for (way in ways) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            val queue = run.core.book.value.currentId!!
            checkNotNull(run.page.playNext(listOf(music.ref)))
            runCurrent()
            if (way == "taken out during the song") run.page.jump(queue, 2)
            run.page.remove(queue, run.loaded[1])
            runCurrent()
            if (way == "the song taken out too") {
                run.page.remove(queue, run.loaded[1])
            } else {
                run.hear(5)
                run.songEnds()
            }
            runCurrent()
            assertEquals(way, Triple(parts[2].path, 0L, true), run.playsAt)
            assertFalse(way, run.core.book.value.current!!.items.any { it.song.path == parts[1].path })
            assertEquals(way, BookPlace(2, 0), run.kept.placeOf(book))
            run.hear(2)
            run.pause()
            assertEquals(way, BookPlace(2, 2_000), run.kept.placeOf(book))
            run.close()
        }
    }

    @Test
    fun `a part taken out before a song stays out also when books json is read only after that song`() = runTest {
        for (kept in listOf(BookState(), BookState().finished(book, now = 1))) {
            val first = Late(this, kept, fails = false)
            first.goOn()
            runCurrent()
            val queue = first.core.book.value.currentId!!
            checkNotNull(first.page.playNext(listOf(music.ref)))
            first.page.jump(queue, 1)
            first.page.remove(queue, first.loaded[0])
            runCurrent()
            first.pause()
            first.kill()
            val run = Late(this, first.kept, queues = first.stored)
            run.page.play()
            run.hear(5)
            run.songEnds()
            run.fails = false
            advanceTimeBy(31_000)
            runCurrent()
            assertTrue(run.store.readable)
            assertEquals("$kept", Triple(parts[1].path, 0L, true) to 3, run.playsAt to run.loaded.size)
            run.close()
        }
    }

    @Test
    fun `a finished book heard before books json is read is finished no more, also when the part heard is taken out`() = runTest {
        val run = Late(this, BookState().finished(book, now = 1), queues = bookQueue(1))
        run.page.play()
        run.hear(5)
        run.page.remove(run.core.book.value.currentId!!, run.loaded[1])
        runCurrent()
        run.pause()
        run.fails = false
        advanceTimeBy(31_000)
        runCurrent()
        assertTrue(run.store.readable)
        assertEquals(BookPlace(2, 0) to false, run.store.state.value.placeOf(book) to run.finished)
    }

    @Test
    fun `a part found again as a book's counts as heard or played to its end also when nothing was saved or left to save`() = runTest {
        val heard = Late(this, keptAt(0, 300_000), queues = bookQueue(1), known = asMusic, fails = false)
        heard.page.play()
        heard.hear(5)
        heard.known = library
        runCurrent()
        heard.playMusic()
        runCurrent()
        heard.kill()
        assertEquals(BookPlace(1, 5_000), heard.kept.placeOf(book))

        // The library read late, and left before books.json can be read.
        val unread = Late(this, keptAt(0, 300_000), queues = bookQueue(1), known = null)
        unread.page.play()
        unread.hear(2)
        unread.known = library
        unread.hear(3)
        unread.playMusic()
        unread.readAt()
        assertTrue(unread.store.readable)
        assertEquals(BookPlace(1, 5_000), unread.store.state.value.placeOf(book))

        // Saved in the very second it ends.
        val ended = Late(this, keptAt(0, 300_000), queues = bookQueue(2), known = asMusic, fails = false)
        checkNotNull(ended.page.playNext(listOf(music.ref)))
        ended.page.play()
        ended.hear(5)
        ended.known = library
        ended.hear(10)
        assertEquals(BookPlace(2, 15_000), ended.kept.placeOf(book))
        ended.byItself(3)
        runCurrent()
        assertTrue(ended.finished)
    }

    @Test
    fun `a part after one taken out, not heard yet and left for music, is where the book goes on`() = runTest {
        val run = Late(this, keptAt(1, 300_000), fails = false)
        run.goOn()
        run.hear(8)
        run.pause()
        run.page.remove(run.core.book.value.currentId!!, run.loaded[1])
        runCurrent()
        run.playMusic()
        run.hear(5)
        assertEquals(BookPlace(2, 0), run.kept.placeOf(book))
    }

    @Test
    fun `what was heard of a part taken out of the queue is no listen to the book started next`() = runTest {
        val run = Late(this, keptAt(1, 300_000).finished(single, now = 2), books = shelf, fails = false)
        run.goOn()
        run.hear(5)
        run.page.remove(run.core.book.value.currentId!!, run.loaded[1])
        runCurrent()
        val before = run.store.state.value.entryOf(single)
        run.page.playFrom(single.parts.map { it.ref }, 0, 0, bookSource(single))
        runCurrent()
        run.pause()
        assertEquals(orchard.path, run.playsAt.first)
        assertEquals(before, run.store.state.value.entryOf(single))
    }

    @Test
    fun `the book's own last part finishes it also after a song, picked by hand or played on for a moment`() = runTest {
        val run = Late(this, keptAt(1, 300_000), fails = false)
        run.goOn()
        run.hear(8)
        run.addSong()
        run.byItself(2)
        run.hear(5)
        run.chapter(2)
        run.hear(5)
        run.queueEnds()
        assertTrue(run.finished)

        val brief = Late(this, keptAt(2, 599_500), fails = false)
        brief.goOn()
        brief.playLastSong()
        brief.hear(5)
        brief.queueEnds()
        assertFalse(brief.finished)
        brief.goOn()
        brief.queueEnds()
        assertTrue(brief.finished)
    }

    @Test
    fun `a book marked before the player started plays on into its next part`() = runTest {
        val run = Late(this, keptAt(1, 300_000), queues = bookQueue(1).place(1, 590_000), fails = false, before = { it.markFinished(book) })
        run.page.play()
        run.hear(9)
        run.byItself(2)
        run.hear(5)
        assertEquals(BookPlace(2, 5_000), run.at)
        assertTrue(run.playing)
    }

    @Test
    fun `a book left and read late goes to its kept place, a song having ended its queue meanwhile`() = runTest {
        val run = Late(this, keptAt(1, 300_000))
        run.goOn()
        run.hear(20)
        val leftForTheSong = run.at
        assertEquals(BookPlace(0, 20_000), leftForTheSong)
        run.playLastSong()
        run.hear(5)
        run.queueEnds()
        // The place this session knows, till the kept one is read.
        assertEquals(leftForTheSong, run.at)
        run.fails = false
        advanceTimeBy(31_000)
        runCurrent()
        assertEquals(BookPlace(1, 300_000), run.at)
        assertEquals(BookPlace(1, 300_000), run.store.state.value.placeOf(book))
    }

    @Test
    fun `a book whose last part was heard last is finished as its queue ends`() = runTest {
        val run = Late(this, keptAt(2, 590_000), fails = false)
        run.goOn()
        run.hear(9)
        run.queueEnds()
        assertTrue(run.finished)
        assertEquals(BookPlace(), run.kept.placeOf(book))
        assertEquals(BookPlace(), run.at)
    }

    @Test
    fun `a mark on the part the book stands in is there after KJB is killed`() = runTest {
        for (finished in listOf(true, false)) {
            for (plays in listOf(true, false)) {
                for (waitMs in listOf(0L, 20_000L)) {
                    val run = Late(this, keptAt(0, 300_000), fails = false)
                    run.goOn()
                    run.hear(8)
                    if (!plays) run.pause()
                    if (finished) run.store.markFinished(book) else run.store.startOver(book)
                    runCurrent()
                    advanceTimeBy(waitMs)
                    runCurrent()
                    val what = "finished: $finished, plays: $plays, after $waitMs ms"
                    assertEquals(what, 0 to 0L, run.stored.current!!.let { it.index to it.positionMs })
                    // KJB again, from what was stored: its card plays the book from its start.
                    val again = Late(this, run.kept, queues = run.stored, fails = false)
                    again.goOn()
                    again.hear(2)
                    again.pause()
                    assertEquals(what, BookPlace(0, 2_000), again.kept.placeOf(book))
                }
            }
        }
    }

    @Test
    fun `a finished book left with one file is one listened to again also once that file is renamed in the player`() = runTest {
        val left = Library.of(parts.take(1) + music, Settings())
        val named = song("Audiobooks/Folder Book/One.mp3", album = "Folder Book", durationMs = 600_000)
        val run = Late(this, BookState().finished(left.books.single(), now = 2), queues = QueueBook().play(listOf(parts[0].ref), 0, bookSource(book), now = 1).book, known = left, fails = false)
        run.known = Library.of(listOf(named, music), Settings())
        run.core.upkeep { queues -> queues.refresh { named.ref } }
        run.page.play()
        run.hear(20)
        run.pause()
        val book = run.known!!.books.single()
        assertFalse(run.kept.entryOf(book)!!.finished)
        assertEquals(BookPlace(0, 20_000), run.kept.placeOf(book))
    }

    @Test
    fun `a mark made while a song plays in the book's queue is let go once the person picks a part, in the queue, by its chapter or in a list`() = runTest {
        val picks = listOf<(Late) -> Unit>({ it.page.jump(it.core.book.value.currentId!!, 2) }, { it.chapter(1) }, { it.tap(1) })
        for ((finished, pick) in listOf(true, false).flatMap { finished -> picks.map { finished to it } }) {
            val run = Late(this, keptAt(0, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            run.addSong()
            run.byItself(1)
            run.hear(5)
            if (finished) run.store.markFinished(book) else run.store.startOver(book)
            runCurrent()
            pick(run)
            runCurrent()
            assertEquals("finished: $finished", BookPlace(2, 0), run.at)
            run.hear(5)
            run.byItself(3)
            run.hear(5)
            assertTrue("finished: $finished", run.playing)
            assertEquals("finished: $finished", BookPlace(3, 5_000), run.at)
            run.pause()
            assertEquals("finished: $finished", BookPlace(2, 5_000), run.kept.placeOf(book))
            assertFalse(run.finished)
        }
    }

    @Test
    fun `music tapped after Mark finished plays, and the book stays finished`() = runTest {
        val run = Late(this, keptAt(1, 300_000), fails = false)
        run.goOn()
        run.hear(8)
        run.store.markFinished(book)
        runCurrent()
        run.playMusic()
        run.hear(5)
        assertTrue(run.playing)
        run.pause()
        assertTrue(run.finished)
    }

    @Test
    fun `other sound than the book's own leaves it finished, a song of its queue or a file opened`() = runTest {
        val others = listOf<Pair<String, (Late) -> Unit>>(
            "a song of its queue" to { run ->
                run.core.change { it.addToCurrent(listOf(music.ref), QueueSource(SourceKind.PICKED, "", ""), run.core.now())!!.book }
                run.loaded = run.core.book.value.current!!.items.map { it.uid }
                run.seek(3, 0)
                run.page.play()
                run.hear(5)
                run.pause()
                run.seek(1, 308_000)
            },
            "a file opened" to { run ->
                val queue = run.keepQueue()
                run.core.switch { it.play(listOf(music.ref), 0, QueueSource(SourceKind.OPENED, "", ""), run.core.now()) }
                run.page.play()
                run.hear(5)
                run.pause()
                run.core.switch { it.resume(queue, run.core.now()) }
                runCurrent()
            },
        )
        for ((way, sound) in others) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            run.pause()
            run.store.markFinished(book)
            runCurrent()
            run.seek(1, 308_000)
            sound(run)
            assertEquals(way, BookPlace(1, 308_000), run.at)
            run.driver.stopped()
            runCurrent()
            assertTrue(way, run.finished)
        }
    }

    @Test
    fun `a pause as the player goes from a song or another part to a finished book's part, before it says so, is no listen`() = runTest {
        for (before in listOf(null, PlayingBook(book, 0))) {
            val run = driving()
            run.store.markFinished(book)
            runCurrent()
            run.went.clear()
            run.playing = before
            run.starts(uid = 9)
            run.driver.playingChanged(true)
            run.playing = PlayingBook(book, 1)
            run.port.positionMs = 308_000
            run.driver.playingChanged(false)
            run.starts(uid = 2)
            run.driver.stopped()
            runCurrent()
            assertTrue("from $before", run.store.state.value.entryOf(book)!!.finished)
            assertEquals("from $before", if (before == null) listOf(BookStart(book, BookPlace())) else emptyList(), run.went)
        }
    }

    @Test
    fun `an opened file of a finished book, played and left paused, is a listen once it goes on as the book`() = runTest {
        val opened = QueueBook().play(listOf(parts[0].ref), 0, QueueSource(SourceKind.OPENED, "", ""), now = 100).book.place(0, 400_000)
        for (late in listOf(false, true)) {
            val run = Late(this, BookState().finished(book, now = 50), queues = opened, fails = late)
            run.core.openedIntoBook(library, run.store, { null }) { true }
            run.fails = false
            advanceTimeBy(31_000)
            runCurrent()
            assertFalse("late: $late", run.finished)
            assertEquals("late: $late", BookPlace(0, 400_000), run.store.state.value.placeOf(book))
        }
    }

    @Test
    fun `a restore's Finished never moves the player, and stays while the book is paused`() = runTest {
        for (plays in listOf(true, false)) {
            val run = Late(this, keptAt(1, 300_000), fails = false)
            run.goOn()
            run.hear(8)
            if (!plays) run.pause()
            assertTrue(run.store.changeNow(1, StandardTestDispatcher(testScheduler)) { it.markFinished(book) })
            runCurrent()
            assertEquals(plays, run.playing)
            assertEquals(BookPlace(1, 308_000), run.at)
            if (plays) run.hear(2)
            run.driver.stopped()
            runCurrent()
            assertEquals("plays: $plays", !plays, run.finished)
        }
    }

    @Test
    fun `a finished book a restart brought back stays finished when its place is read later, unless it was heard or started over`() = runTest {
        val ways = listOf<Triple<String, BookPlace?, (Late) -> Unit>>(
            Triple("left alone", null) {},
            Triple("a seek", null) { it.seek(1, 250_000) },
            Triple("heard", BookPlace(1, 220_000)) {
                it.page.play()
                it.hear(20)
                it.pause()
            },
            Triple("started over", BookPlace()) {
                it.store.startOver(book)
                runCurrent()
            },
        )
        for ((way, listenedAt, act) in ways) {
            val run = Late(this, keptAt(1, 300_000).finished(book, now = 2), queues = bookQueue(1).place(1, 200_000))
            run.driver.playingChanged(false)
            act(run)
            run.fails = false
            advanceTimeBy(31_000)
            runCurrent()
            assertTrue(run.store.readable)
            run.driver.stopped()
            runCurrent()
            assertEquals(way, listenedAt == null, run.finished)
            assertEquals(way, listenedAt ?: BookPlace(), run.store.state.value.placeOf(book))
        }
    }

    @Test
    fun `a finished book a restart brought back near its start plays on as its place is read`() = runTest {
        val run = Late(this, keptAt(1, 300_000).finished(book, now = 2), queues = bookQueue().place(0, 500))
        run.driver.playingChanged(false)
        // So the read comes before the first save of its place.
        advanceTimeBy(8_000)
        run.page.play()
        run.hear(5)
        run.readAt()
        assertEquals(BookPlace(0, 36_500), run.at)
        assertFalse(run.finished)
    }

    @Test
    fun `an opened file resumed as a book marked finished leaves it finished until it is heard`() = runTest {
        val opened = QueueBook().play(listOf(parts[0].ref), 0, QueueSource(SourceKind.OPENED, "", ""), now = 100).book.place(0, 400_000)
        val run = Late(this, keptAt(1, 300_000), queues = opened, fails = false)
        run.playMusic()
        run.pause()
        run.store.markFinished(book)
        run.page.resume(opened.currentId!!)
        runCurrent()
        assertEquals(BookPlace(0, 400_000), run.at)
        run.pause()
        assertTrue(run.finished)
        run.page.play()
        run.hear(2)
        run.pause()
        assertFalse(run.finished)
        assertEquals(BookPlace(0, 402_000), run.kept.placeOf(book))
    }

    @Test
    fun `the service hands the book driver the way to a kept place, and a part picked in the car to the store`() {
        val part = File("src/main/java/app/lyrify/books/BookPlayback.kt").readText()
        assertTrue(part.contains("BookDriver(EngineExtras(engine), ::playing, store, { start -> core.upkeep { it.toPlace(start, (library.value as? LibraryState.Ready)?.library, core.now()).book } }, core::savePlace, core::started, library, System::currentTimeMillis)"))
        val service = File("src/main/java/app/lyrify/player/PlaybackService.kt").readText()
        val beforeSeek = service.substringAfter("beforeSeek = {").substringBefore("campTap = {").filterNot(Char::isWhitespace)
        assertTrue(beforeSeek, "playingBook(core.book.value.current,library.value,it)" in beforeSeek && "BooksGraph.store(this).chose(it.book)" in beforeSeek)
    }
}
