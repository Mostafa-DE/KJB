package app.lyrify.player

import app.lyrify.books.BookChapters
import app.lyrify.books.BookMarks
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.Chapter
import app.lyrify.books.ReadChapters
import app.lyrify.books.bookSource
import app.lyrify.books.switchAsBook
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.song
import app.lyrify.settings.RememberPlace
import app.lyrify.settings.Settings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sleep timer, a song's own speed and place, the part repeating and a book, on the iPhone's [SlotEngine] over a fake
 * graph, wired as IosPlayerGraph wires them. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SlotPartsTest {
    private val songs = (1..3).map { song("Music/Harbour Glass/0$it Paper Lantern $it.flac", album = "Harbour Glass", track = it, durationMs = 180_000) }

    private class Rig(private val test: TestScope, songs: List<Song>, private val state: SongState = SongState(), queues: QueueBook = QueueBook(), private val marks: (Library) -> BookState = { BookState() }) {
        val library = Library.of(songs, Settings())
        val read = MutableStateFlow<LibraryState>(LibraryState.Ready(library))
        val graph = SlotEngineTest.FakeNodeGraph().apply { songs.forEach { formats[it.path] = SongFormat(48_000, it.durationMs * 48) } }
        private var storedQueues = queues
        private var storedPlace: PlaybackPlace? = null

        /** The song and place the next start of KJB reads. */
        val restored: Pair<Int, Long> get() = queues.current!!.let { it.index to it.positionMs }

        /** The queues it reads. */
        val queues: QueueBook get() = withPlace(storedQueues, storedPlace)

        /** The paths of the songs the player holds. */
        val queued: List<String> get() = core.book.value.current!!.items.associate { it.uid to it.song.path }.let { paths -> engine.loaded.map(paths::getValue) }

        /** The starts, by place, and the ends the engine told of, in its order. */
        val told = mutableListOf<String>()
        val core = PlayerCore(
            object : QueueStorage {
                override suspend fun load() = queues to Repeat.OFF

                override suspend fun saveBook(book: QueueBook) = true.also { storedQueues = book }

                override suspend fun savePlace(place: PlaybackPlace) {
                    storedPlace = place
                }
            },
            test.backgroundScope,
            { test.currentTime },
        )

        /** No file can be read, as on an iPhone before its first unlock. */
        var locked = false

        /** The phone is full: song state's writes fail. */
        var full = false

        /** The song state last written. */
        var stored: SongState? = null
        val extras = PlayerExtras(
            object : SongStateStorage {
                override suspend fun load() = if (locked) throw IOException("not permitted") else state

                override suspend fun save(state: SongState) = !full.also { if (!it) stored = state }
            },
            test.backgroundScope,
        )
        val books = BookStore(
            object : BookStorage {
                override suspend fun load() = if (locked) throw IOException("not permitted") else marks(library)

                override suspend fun save(state: BookState) = true
            },
            test.backgroundScope,
        )

        /** The files asked for their chapters. */
        val chaptersOf = mutableListOf<String>()
        private val chapters = BookChapters(
            books,
            { path, _ ->
                chaptersOf += path
                ReadChapters(listOf(Chapter(0, 60_000, "One"), Chapter(60_000, 600_000, "Two")))
            },
            test.backgroundScope,
        )
        val speeds = mutableListOf<Float>()
        val said = mutableListOf<ExtrasSaid>()
        val engine: SlotEngine = SlotEngine(
            graph,
            object : SlotListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                    told += "start ${engine.loaded.indexOf(uid)}"
                    core.takeMove(uid)
                    if (!lap) core.change { it.at(uid, core.now()) }
                    core.savePlace(uid, engine.positionMs)
                    parts.songStarted(uid, lap, natural)
                }

                override fun onSeeked(fromMs: Long, toMs: Long) = parts.seeked(toMs)

                override fun onPlayingChanged(playing: Boolean) = parts.playingChanged(playing)

                override fun onEnded() {
                    told += "end"
                    engine.setPlayWhenReady(false)
                    engine.seek(0, 0)
                    parts.ended()
                }
            },
        )
        private val parts: SlotParts = SlotParts(
            engine, core, read, extras, books, chapters,
            campSpeed = MutableStateFlow(null),
            mode = { RememberPlace.ALL_SONGS },
            play = engine::setPlayWhenReady,
            speedChanged = { speeds += engine.speed },
            ticks = { test.currentTime },
        )
        private val bridge = QueueBridge(engine) {
            engine.setPlayWhenReady(false)
            parts.queueStopped()
        }

        /** KJB starts, on the songs of [from]. */
        fun open(from: Library = library) {
            if (from !== library) read.value = LibraryState.Ready(from)
            test.backgroundScope.launch { parts.run() }
            test.backgroundScope.launch { extras.said.collect { said += it } }
            test.runCurrent()
            core.follow { engine.loaded.getOrNull(engine.index)?.let { PlayerAt(it, engine.positionMs) } }
            sync(from)
            test.runCurrent()
        }

        fun play(source: QueueSource, index: Int = 0, plays: Boolean = true) {
            open()
            core.change { it.play(library.all.map(Song::ref), index, source, core.now()).book }
            sync()
            engine.setPlayWhenReady(plays)
            test.runCurrent()
        }

        /** The queue playing handed to the engine, as IosPlayerGraph does at each change of it. */
        fun sync(from: Library = (read.value as? LibraryState.Ready)?.library ?: library) = bridge.sync(core.book.value, from.resolver::find)

        /** The song playing taken out of the queue. */
        fun remove() {
            core.change { book -> book.removeUids(book.currentId!!, listOf(engine.loaded[engine.index])) }
            sync()
            test.runCurrent()
        }

        fun without(song: Song): Library = Library.of(library.all - song, Settings())

        /** The library read again without [song]. */
        fun songGone(song: Song) {
            read.value = LibraryState.Ready(without(song))
            sync()
        }

        /** The player closes. */
        fun close() = parts.stopped()

        /** Slot [slot] rendered [ms] of what it was given, and the player's tick after it. */
        fun rendered(ms: Long, slot: Int = 0) {
            graph.render(slot, ms * 48, atNs = graph.nowNs + 1_000)
            engine.tick()
            test.runCurrent()
        }

        /** The song on slot [slot] played to its end. */
        fun toTheEnd(slot: Int = 0) {
            graph.finish(slot)
            graph.deliver()
            test.runCurrent()
        }
    }

    private val album = QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass")

    /** In the order given from any song: an album's queue wraps round from the song tapped, so none of its songs is last. */
    private val list = QueueSource(SourceKind.SONGS, "songs", "")

    @Test
    fun eachSongPlaysAtItsOwnSpeedAndTheScreensHearOfIt() = runTest {
        val rig = Rig(this, songs, SongState(speeds = mapOf(songs[1].path to Speed(1.5f), songs[2].path to Speed(0.5f, keepPitch = false))))
        rig.play(album)
        rig.engine.seek(1, 0)
        runCurrent()
        assertEquals(1.5f, rig.engine.speed)
        assertEquals("rate 1.5 1.0 true", rig.graph.calls.last { it.startsWith("rate") })
        rig.engine.seek(2, 0)
        runCurrent()
        // Its pitch goes with its speed: the graph's varispeed.
        assertEquals("rate 0.5 0.5 false", rig.graph.calls.last { it.startsWith("rate") })
        assertEquals(listOf(1f, 1.5f, 0.5f), rig.speeds)
    }

    @Test
    fun aSongGoesOnFromItsKeptPlaceAndAPauseKeepsTheNewOne() = runTest {
        val rig = Rig(this, songs, SongState(places = mapOf(songs[1].path to 60_000L)))
        rig.play(album)
        rig.engine.seek(1, 0)
        assertEquals(60_000L, rig.engine.positionMs)
        runCurrent()
        assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Resumed(songs[1].path, 60_000)), rig.said)
        rig.rendered(10_000)
        rig.engine.setPlayWhenReady(false)
        assertEquals(70_000L, rig.extras.state.value.places[songs[1].path])
    }

    @Test
    fun aSongWhoseFileIsGoneKeepsItsPlaceAndTheNextOneStartsAtItsOwn() = runTest {
        for (tapped in listOf(false, true)) {
            val rig = Rig(this, songs, SongState(places = mapOf(songs[1].path to 60_000L)))
            rig.graph.formats -= songs[1].path
            rig.play(list)
            rig.extras.sleep.value = sleepAfter(5)
            rig.rendered(100_000)
            if (tapped) rig.engine.seek(1, 0) else rig.toTheEnd()
            runCurrent()
            assertEquals(2 to 0L, rig.engine.index to rig.engine.positionMs, "tapped: $tapped")
            assertEquals(emptyList(), rig.said, "tapped: $tapped")
            assertEquals(if (tapped) mapOf(songs[0].path to 100_000L, songs[1].path to 60_000L) else mapOf(songs[1].path to 60_000L), rig.extras.state.value.places)
            // The song that ended counts, the one nobody heard does not, as on Android.
            assertEquals<SleepTimer?>(SleepTimer.BySongs(songs = 5, left = if (tapped) 5 else 4), rig.extras.sleep.value)
        }
    }

    @Test
    fun thePartRepeatingGoesBackToItsStart() = runTest {
        val rig = Rig(this, songs, SongState(part = AbPart(songs[0].path, 10_000, 20_000)))
        rig.play(album)
        rig.rendered(19_000)
        assertEquals(19_000L, rig.engine.positionMs)
        rig.rendered(20_000)
        advanceTimeBy(1_001)
        assertEquals(10_000L, rig.engine.positionMs)
    }

    @Test
    fun theSleepTimersLastSongFadesOutAndPausesAtTheNextOnesStart() = runTest {
        // The next one has a kept place too: it waits at its start all the same.
        val rig = Rig(this, songs, SongState(places = mapOf(songs[1].path to 60_000L)))
        rig.play(album)
        rig.extras.sleep.value = sleepAfter(1)
        rig.rendered(176_000)
        advanceTimeBy(1_001)
        assertTrue(rig.engine.volume < 0.05f, "4 s from the end the volume is ${rig.engine.volume}")
        rig.toTheEnd()
        assertFalse(rig.engine.playWhenReady)
        assertEquals(1 to 0L, rig.engine.index to rig.engine.positionMs)
        assertEquals(1f, rig.engine.volume)
        assertNull(rig.extras.sleep.value)
        assertEquals(listOf<ExtrasSaid>(ExtrasSaid.SleepEnded), rig.said)
    }

    @Test
    fun theSleepTimersLastSongPausesAtTheStartOfTheSongAfterAGoneOne() = runTest {
        val rig = Rig(this, songs, SongState(places = mapOf(songs[2].path to 60_000L)))
        rig.graph.formats -= songs[1].path
        rig.play(list)
        rig.extras.sleep.value = sleepAfter(1)
        rig.rendered(176_000)
        rig.toTheEnd()
        assertFalse(rig.engine.playWhenReady)
        assertEquals(2 to 0L, rig.engine.index to rig.engine.positionMs)
        assertEquals(listOf<ExtrasSaid>(ExtrasSaid.SleepEnded), rig.said)
    }

    @Test
    fun aPauseInTheSleepTimersFadeHoldsItAndThePlayAfterItComesBackThere() = runTest {
        val (old, moved) = listOf("Harbour Glass", "Archive").map { song("Music/$it/01 Paper Lantern 1.flac", durationMs = 180_000, id = 1) }
        val rig = Rig(this, listOf(old))
        rig.play(list)
        rig.extras.sleep.value = sleepAfter(1)
        rig.rendered(175_000)
        advanceTimeBy(1_001)
        val faded = rig.engine.volume
        assertTrue(faded < 0.05f, "5 s from the end the volume is $faded")
        rig.engine.setPlayWhenReady(false)
        advanceTimeBy(1_001)
        assertEquals(faded, rig.engine.volume)
        rig.graph.formats[moved.path] = rig.graph.formats.getValue(old.path)
        rig.sync(Library.of(listOf(moved), Settings()))
        advanceTimeBy(1_001)
        assertEquals(faded, rig.engine.volume, "its file moved")
        rig.engine.setPlayWhenReady(true)
        assertEquals<Float?>(faded, rig.graph.gains[0])
    }

    @Test
    fun theQueuesEndWaitsAtTheFirstSongsStartAndEndsATimerBySongs() = runTest {
        val rig = Rig(this, songs, SongState(places = mapOf(songs[0].path to 60_000L)))
        rig.play(list, index = 2)
        rig.extras.sleep.value = sleepAfter(5)
        rig.rendered(176_000)
        rig.toTheEnd()
        assertEquals(0 to 0L, rig.engine.index to rig.engine.positionMs)
        assertNull(rig.extras.sleep.value)
    }

    @Test
    fun aTimerBySongsCountsASongPlayedToItsEndNeverAJumpToAnother() = runTest {
        val rig = Rig(this, songs)
        rig.play(album)
        rig.extras.sleep.value = sleepAfter(5)
        rig.rendered(176_000)
        rig.toTheEnd()
        assertEquals<SleepTimer?>(SleepTimer.BySongs(songs = 5, left = 4), rig.extras.sleep.value)
        rig.engine.seek(0, 0)
        runCurrent()
        assertEquals(0, rig.engine.index)
        assertEquals<SleepTimer?>(SleepTimer.BySongs(songs = 5, left = 4), rig.extras.sleep.value)
    }

    @Test
    fun aTimerBySongsEndsWhenTheSongPlayingLeavesTheQueueWithNoneAfterIt() = runTest {
        val rig = Rig(this, songs)
        rig.play(list, index = 2)
        rig.extras.sleep.value = sleepAfter(5)
        runCurrent()
        rig.remove()
        assertFalse(rig.engine.playWhenReady)
        assertNull(rig.extras.sleep.value)
    }

    @Test
    fun aTimerBySongsEndsWhenTheOnlySongLeavesTheQueue() = runTest {
        val rig = Rig(this, songs.take(1))
        rig.play(list)
        rig.extras.sleep.value = sleepAfter(5)
        runCurrent()
        rig.remove()
        assertEquals(emptyList(), rig.engine.loaded)
        assertNull(rig.extras.sleep.value)
    }

    @Test
    fun aTimerEndsWithThePlayer() = runTest {
        val rig = Rig(this, songs)
        rig.play(list)
        rig.extras.sleep.value = sleepFor(minutes = 30, now = currentTime)
        rig.close()
        assertNull(rig.extras.sleep.value)
    }

    @Test
    fun aBookPlaysAtItsSpeedKeepsItsPlaceAndIsFinishedAtItsEnd() = runTest {
        val parts = (1..2).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        val rig = Rig(this, parts) { BookState().withSpeed(it.books.single(), Speed(1.25f)) }
        val book = rig.library.books.single()
        rig.play(bookSource(book))
        assertEquals(1.25f, rig.engine.speed)
        rig.rendered(30_000)
        rig.engine.setPlayWhenReady(false)
        assertEquals(BookPlace(0, 30_000), rig.books.state.value.placeOf(book))
        assertEquals(emptyMap(), rig.extras.state.value.places, "a book's place kept as a song's")
        rig.engine.seek(1, 0)
        rig.engine.setPlayWhenReady(true)
        rig.rendered(599_000)
        rig.toTheEnd()
        assertEquals(true, rig.books.state.value.entryOf(book)?.finished)
    }

    @Test
    fun aBookMarkedFinishedInThePlayerPausesAndStaysFinishedUntilItIsHeardAgain() = runTest {
        val rig = Rig(this, (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) })
        val book = rig.library.books.single()
        rig.play(bookSource(book), index = 1)
        rig.rendered(30_000)
        rig.books.markFinished(book)
        runCurrent()
        rig.sync()
        assertFalse(rig.engine.isPlaying, "it plays on")
        assertEquals(0 to 0L, rig.engine.index to rig.engine.positionMs)
        rig.engine.seek(1, 60_000)
        rig.close()
        assertEquals(true to BookPlace(), rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book) })
        rig.engine.setPlayWhenReady(true)
        // Its first render is the start.
        rig.rendered(100)
        rig.rendered(2_000)
        rig.engine.setPlayWhenReady(false)
        assertEquals(false to BookPlace(1, 62_000), rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book) })
    }

    @Test
    fun aBookStartedOverInThePlayerGoesToItsStartAndPlaysOnIfItPlayed() = runTest {
        for (plays in listOf(true, false)) {
            val rig = Rig(this, (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) })
            val book = rig.library.books.single()
            rig.play(bookSource(book), index = 1)
            rig.rendered(30_000)
            rig.engine.setPlayWhenReady(plays)
            rig.books.startOver(book)
            runCurrent()
            rig.sync()
            assertEquals(0 to 0L, rig.engine.index to rig.engine.positionMs, "plays: $plays")
            assertEquals(plays, rig.engine.playWhenReady)
            rig.close()
            assertEquals(false to BookPlace(), rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book) }, "plays: $plays")
        }
    }

    @Test
    fun aMarkMadeWhileASongPlaysInTheBooksQueueIsFollowedAtTheSongsEnd() = runTest {
        val music = song("Music/Harbour Glass/01 Paper Lantern.flac", album = "Harbour Glass", durationMs = 180_000)
        val parts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        // The song between two parts, and last in the queue.
        for (at in listOf(1, 3)) {
            for (finished in listOf(true, false)) {
                val rig = Rig(this, parts.take(at) + music + parts.drop(at))
                val book = rig.library.books.single()
                rig.play(bookSource(book), index = at)
                rig.rendered(30_000)
                if (finished) rig.books.markFinished(book) else rig.books.startOver(book)
                runCurrent()
                rig.sync()
                assertEquals(at to true, rig.engine.index to rig.engine.isPlaying, "the song plays on")
                rig.toTheEnd()
                rig.sync()
                val what = "song $at, finished: $finished"
                assertEquals(0 to 0L, rig.engine.index to rig.engine.positionMs, what)
                assertEquals(at == 1 && !finished, rig.engine.playWhenReady, what)
                rig.close()
                assertEquals(finished to BookPlace(), rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book) }, what)
            }
        }
    }

    @Test
    fun aMarkMadeWhileASongIsInThePlayerInTheBooksQueueIsFollowedHoweverTheSongGoes() = runTest {
        val music = song("Music/Harbour Glass/01 Paper Lantern.flac", album = "Harbour Glass", durationMs = 180_000)
        val parts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        for (way in listOf("to its end", "cannot be played", "swiped away")) {
            for (finished in listOf(true, false)) {
                val rig = Rig(this, parts.take(1) + music + parts.drop(1))
                val book = rig.library.books.single()
                val unreadable = way == "cannot be played"
                if (unreadable) rig.graph.formats -= music.path
                rig.play(bookSource(book), index = 1, plays = !unreadable)
                if (!unreadable) rig.rendered(30_000)
                if (finished) rig.books.markFinished(book) else rig.books.startOver(book)
                runCurrent()
                rig.sync()
                assertEquals(1, rig.engine.index, way)
                when (way) {
                    "to its end" -> rig.toTheEnd()
                    "cannot be played" -> rig.engine.setPlayWhenReady(true)
                    else -> rig.remove()
                }
                runCurrent()
                rig.sync()
                assertEquals(0 to 0L, rig.engine.index to rig.engine.positionMs, "$way, finished: $finished")
                assertEquals(!finished, rig.engine.playWhenReady, "$way, finished: $finished")
                rig.close()
                assertEquals(finished to BookPlace(), rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book) }, "$way, finished: $finished")
            }
        }
    }

    @Test
    fun aBookWhoseQueueGoesAsItPlaysIsLeftWhereItWasNotFinished() = runTest {
        val parts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        val rig = Rig(this, parts)
        val book = rig.library.books.single()
        rig.play(bookSource(book), index = 1)
        rig.engine.seek(1, 300_000)
        rig.rendered(5_000)
        rig.core.change { QueueBook() }
        rig.sync()
        runCurrent()
        assertEquals(emptyList(), rig.engine.loaded)
        assertEquals(false to 1, rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book).partIndex })
    }

    @Test
    fun aSongThatEndsTheBooksQueueLeavesTheBookWhereItWasPausedOrAtItsStartOnceMarked() = runTest {
        val music = song("Music/Harbour Glass/01 Paper Lantern.flac", album = "Harbour Glass", durationMs = 180_000)
        val parts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        for ((files, at) in listOf(listOf(song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)) to 0, parts to 1)) {
            for (mark in listOf(null, true, false)) {
                val rig = Rig(this, files + music)
                val book = rig.library.books.single()
                val what = "${book.title}, finished: $mark"
                rig.play(bookSource(book), index = at)
                rig.engine.seek(at, 300_000)
                rig.rendered(5_000)
                rig.core.switchAsBook({ rig.library }, rig.books) { it.jump(it.currentId!!, files.size, rig.core.now()) }
                rig.sync()
                rig.rendered(10_000)
                if (mark == true) rig.books.markFinished(book) else if (mark == false) rig.books.startOver(book)
                runCurrent()
                rig.toTheEnd()
                rig.sync()
                runCurrent()
                val place = if (mark == null) BookPlace(at, 305_000) else BookPlace()
                assertEquals(place, BookPlace(rig.engine.index, rig.engine.positionMs), what)
                assertFalse(rig.engine.playWhenReady, what)
                rig.close()
                advanceTimeBy(20_000)
                runCurrent()
                assertEquals((mark == true) to place, rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book) }, what)
                assertEquals(place.partIndex to place.positionMs, rig.restored, "$what: after a restart")
            }
        }
    }

    private val lantern = song("Music/Harbour Glass/01 Paper Lantern.flac", album = "Harbour Glass", durationMs = 180_000)
    private val folderParts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
    private val between = folderParts.take(2) + lantern + folderParts.drop(2)

    /** The song of the book's queue [songs] tapped as the book stands 5:05 in at [part], [marked] before it or not, and heard for 10 s. */
    private fun TestScope.songTapped(songs: List<Song>, part: Song = folderParts[1], marked: Boolean? = null): Rig {
        val rig = Rig(this, songs)
        val book = rig.library.books.single()
        rig.play(bookSource(book), index = songs.indexOf(part))
        rig.engine.seek(songs.indexOf(part), 300_000)
        rig.rendered(5_000)
        if (marked == true) rig.books.markFinished(book) else if (marked == false) rig.books.startOver(book)
        runCurrent()
        rig.sync()
        rig.core.switchAsBook({ rig.library }, rig.books) { it.jump(it.currentId!!, songs.indexOf(lantern), rig.core.now()) }
        rig.sync()
        rig.engine.setPlayWhenReady(true)
        rig.rendered(10_000)
        assertEquals(songs.indexOf(lantern) to true, rig.engine.index to rig.engine.isPlaying, "the song plays")
        return rig
    }

    /** The player, the queue as the next start reads it, and `books.json` all have the book at [part] and [positionMs], and the player [plays]. */
    private fun TestScope.standsIn(rig: Rig, what: String, part: Int, positionMs: Long, plays: Boolean, finished: Boolean = false) {
        runCurrent()
        rig.sync()
        runCurrent()
        val book = rig.library.books.single()
        val index = rig.queued.indexOf(book.parts[part].path)
        assertEquals(Triple(index, positionMs, plays), Triple(rig.engine.index, rig.engine.positionMs, rig.engine.playWhenReady), what)
        rig.close()
        runCurrent()
        assertEquals(finished to BookPlace(part, positionMs), rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book) }, what)
        assertEquals(rig.core.book.value.current!!.items.indexOfFirst { it.song.path == book.parts[part].path } to positionMs, rig.restored, "$what: after a restart")
    }

    @Test
    fun afterASongTappedInTheBooksQueuePlayedToItsEndTheBookGoesOnWhereItWasLeft() = runTest {
        for (songs in listOf(between, listOf(lantern) + folderParts)) {
            for (marked in listOf(null, true, false)) {
                val rig = songTapped(songs, marked = marked)
                rig.toTheEnd()
                val what = "song ${songs.indexOf(lantern)}, finished: $marked"
                if (marked == null) standsIn(rig, what, 1, 305_000, plays = true) else standsIn(rig, what, 0, 0, plays = !marked, finished = marked)
            }
        }
    }

    @Test
    fun afterASongThatLeavesTheBooksQueueOrCannotBePlayedTheBookGoesOnWhereItWasLeft() = runTest {
        for ((way, go) in leaves + ("cannot be played" to { rig: Rig ->
            // Its file can be read no more once it is asked for again.
            rig.graph.formats -= lantern.path
            rig.engine.seek(rig.engine.index, 0)
        })) {
            val rig = songTapped(between)
            go(rig)
            standsIn(rig, way, 1, 305_000, plays = true)
        }
    }

    /** The song playing leaves the queue. */
    private val leaves = listOf<Pair<String, (Rig) -> Unit>>(
        "swiped away" to { rig -> rig.remove() },
        "trashed" to { rig ->
            rig.core.trashed(setOf(lantern.path))
            rig.sync()
        },
        "its file gone" to { rig -> rig.songGone(lantern) },
    )

    @Test
    fun aSongThatLeavesTheBooksQueueWithNothingAfterItLeavesTheBookWhereItWasPaused() = runTest {
        for ((way, go) in leaves) {
            for (files in listOf(listOf(song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)), folderParts)) {
                val rig = songTapped(files + lantern, part = files.last())
                go(rig)
                standsIn(rig, "$way, ${files.size} parts", files.lastIndex, 305_000, plays = false)
            }
            // Heard to its end before the song.
            val rig = Rig(this, folderParts + lantern)
            rig.play(bookSource(rig.library.books.single()), index = 2)
            rig.rendered(599_000)
            rig.toTheEnd()
            rig.rendered(10_000)
            assertEquals(3, rig.engine.index, "the song plays")
            go(rig)
            standsIn(rig, "$way, heard to its end", 0, 0, plays = false, finished = true)
        }
    }

    @Test
    fun playNextTakenBackWhileItsSongPlaysLeavesTheBookWhereItWasNotWhereTheSongWas() = runTest {
        val tapped = songTapped(between)
        val playedOn = Rig(this, between)
        playedOn.play(bookSource(playedOn.library.books.single()), index = 1)
        playedOn.rendered(599_000)
        playedOn.toTheEnd()
        playedOn.rendered(10_000)
        assertEquals(2, playedOn.engine.index, "the song plays")
        for ((rig, place) in listOf(tapped to BookPlace(1, 305_000), playedOn to BookPlace(2, 0))) {
            rig.core.change { queues -> queues.current!!.let { queue -> queues.restore(queue.id, queue.items.filter { it.song != lantern.ref }) } }
            rig.sync()
            standsIn(rig, "$place", place.partIndex, place.positionMs, plays = true)
        }
    }

    @Test
    fun aMarkMadeWhileASongPlaysInTheBooksQueueHoldsOnceKjbStartsAgainOnThatSong() = runTest {
        for (finished in listOf(true, false)) {
            val was = songTapped(between)
            val book = was.library.books.single()
            if (finished) was.books.markFinished(book) else was.books.startOver(book)
            runCurrent()
            val rig = Rig(this, between, queues = was.queues) { was.books.state.value }
            rig.open()
            assertEquals(2, rig.engine.index, "the song")
            rig.engine.setPlayWhenReady(true)
            rig.rendered(1_000)
            rig.toTheEnd()
            standsIn(rig, "finished: $finished", 0, 0, plays = !finished, finished = finished)
        }
    }

    @Test
    fun aSongOfTheBooksQueueDeletedWhileKjbWasClosedLeavesTheBookWhereItWas() = runTest {
        for (songs in listOf(between, folderParts + lantern, listOf(lantern) + folderParts)) {
            val was = songTapped(songs)
            was.engine.setPlayWhenReady(false)
            runCurrent()
            val rig = Rig(this, songs, queues = was.queues) { was.books.state.value }
            rig.open(rig.without(lantern))
            standsIn(rig, "song ${songs.indexOf(lantern)}", 1, 305_000, plays = false)
        }
    }

    @Test
    fun aBookHeardToItsEndBelowASongOfItsQueueIsFinished() = runTest {
        val rig = Rig(this, listOf(lantern) + folderParts)
        val book = rig.library.books.single()
        rig.play(bookSource(book), index = 3)
        rig.rendered(599_000)
        rig.toTheEnd()
        rig.sync()
        assertEquals(0 to false, rig.engine.index to rig.engine.playWhenReady)
        assertEquals(true to BookPlace(), rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book) })
    }

    @Test
    fun aQueueWithTheBooksPartsInAnotherOrderPlaysOnAfterASong() = runTest {
        // To its end, swiped, and to its end with the parts before it taken out as it plays.
        for (way in listOf("ends", "swiped", "parts before it taken out")) for ((from, next) in listOf(0 to 2, 2 to 1)) {
            val what = "song after part $from, $way"
            val order = listOf(folderParts[0], folderParts[2], folderParts[1])
            val songAt = order.indexOf(folderParts[from]) + 1
            val rig = Rig(this, order.take(songAt) + lantern + order.drop(songAt))
            val book = rig.library.books.single()
            rig.play(bookSource(book), index = songAt - 1)
            rig.rendered(599_000)
            // Each on the slot the one before it left free.
            rig.toTheEnd(0)
            rig.sync()
            assertEquals(songAt to true, rig.engine.index to rig.engine.playWhenReady, "the song plays")
            rig.rendered(10_000, slot = 1)
            if (way == "parts before it taken out") {
                rig.core.change { queues -> queues.removeUids(queues.currentId!!, rig.engine.loaded.take(songAt)) }
                rig.sync()
            }
            if (way == "swiped") rig.remove() else rig.toTheEnd(1)
            rig.sync()
            assertEquals(Triple(folderParts[next].path, 0L, true), Triple(rig.queued[rig.engine.index], rig.engine.positionMs, rig.engine.playWhenReady), what)
            rig.rendered(5_000)
            rig.engine.setPlayWhenReady(false)
            assertEquals(false to BookPlace(next, 5_000), rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book) }, what)
        }
    }

    @Test
    fun onceTheQueueHasEndedOnASongASongAboveTheBookIsFollowedByItsFirstPartWhenTheKeptPlacesPartIsTakenOut() = runTest {
        val above = song("Music/Harbour Glass/02 Low Tide.flac", album = "Harbour Glass", durationMs = 180_000)
        for (out in listOf(2, 0)) {
            val what = "without part $out"
            val rig = Rig(this, listOf(above) + folderParts + lantern)
            rig.play(bookSource(rig.library.books.single()), index = if (out == 2) 2 else 3)
            rig.core.change { queues -> queues.removeUids(queues.currentId!!, listOf(rig.engine.loaded[out + 1])) }
            rig.sync()
            rig.rendered(599_000)
            // Each on the slot the one before it left free.
            rig.toTheEnd(0)
            rig.sync()
            assertEquals(3 to true, rig.engine.index to rig.engine.playWhenReady, "$what: the last song plays")
            rig.rendered(10_000, slot = 1)
            rig.toTheEnd(1)
            rig.sync()
            assertEquals(0 to false, rig.engine.index to rig.engine.playWhenReady, what)
            rig.engine.setPlayWhenReady(true)
            rig.rendered(10_000)
            rig.toTheEnd()
            assertEquals(Triple(folderParts[if (out == 2) 0 else 1].path, 0L, true), Triple(rig.queued[rig.engine.index], rig.engine.positionMs, rig.engine.playWhenReady), what)
            // Not heard yet: 3 is next after 2; after 3 the book is finished.
            assertEquals((out == 0) to BookPlace(if (out == 2) 2 else 0, 0), rig.books.state.value.let { it.entryOf(rig.library.books.single())?.finished to it.placeOf(rig.library.books.single()) }, what)
        }
    }

    @Test
    fun aLastPartShorterThanASecondFinishesTheBookAfterASongToo() = runTest {
        val rig = Rig(this, folderParts.take(2) + lantern + song("Audiobooks/Folder Book/3.mp3", album = "Folder Book", track = 3, durationMs = 700))
        val book = rig.library.books.single()
        rig.play(bookSource(book), index = 1)
        rig.rendered(599_000)
        // Each on the slot the one before it left free.
        for (slot in listOf(0, 1, 0)) {
            rig.toTheEnd(slot)
            rig.sync()
        }
        assertEquals(0 to false, rig.engine.index to rig.engine.playWhenReady)
        assertEquals(true to BookPlace(), rig.books.state.value.let { it.entryOf(book)?.finished to it.placeOf(book) })
    }

    @Test
    fun aPartHeardAsMusicIsKeptOnceItsFolderIsABookAgainAndOneBeforeTheLibraryIsReadIsNot() = runTest {
        for ((read, positionMs) in listOf(folderAsMusic to 5_000L, LibraryState.Loading to 0L)) for (tapped in listOf(false, true)) {
            val rig = Rig(this, folderParts + lantern)
            val book = rig.library.books.single()
            rig.play(bookSource(book))
            rig.rendered(599_000)
            rig.read.value = read
            rig.toTheEnd()
            rig.rendered(5_000, slot = 1)
            rig.engine.setPlayWhenReady(false)
            rig.read.value = LibraryState.Ready(rig.library)
            runCurrent()
            if (tapped) {
                rig.core.change { it.play(listOf(lantern.ref), 0, album, rig.core.now()).book }
                rig.sync()
                runCurrent()
            } else rig.close()
            assertEquals(BookPlace(1, positionMs), rig.books.state.value.placeOf(book), "$positionMs, music tapped: $tapped")
        }
    }

    private val folderAsMusic = LibraryState.Ready(Library.of(folderParts, Settings(), BookMarks(notFolders = setOf("Audiobooks/Folder Book"))))

    @Test
    fun aFinishedBookHeardAsMusicGoesOnFromWhereItWasHeardToOnceItIsABookAgainAndAPartTakenOutStaysOut() = runTest {
        for (plays in listOf(false, true)) for (out in listOf(false, true)) {
            val what = "plays: $plays, taken out: $out"
            val rig = Rig(this, folderParts, marks = { BookState().finished(it.books.single(), now = 1) })
            val book = rig.library.books.single()
            rig.play(bookSource(book), plays = false)
            rig.read.value = folderAsMusic
            rig.engine.setPlayWhenReady(true)
            rig.rendered(599_000)
            rig.toTheEnd()
            rig.rendered(5_000, slot = 1)
            rig.engine.setPlayWhenReady(plays)
            rig.read.value = LibraryState.Ready(rig.library)
            runCurrent()
            if (out) {
                rig.remove()
                assertEquals(listOf(folderParts[0].path, folderParts[2].path), rig.queued, what)
                assertEquals(Triple(1, 0L, plays), Triple(rig.engine.index, rig.engine.positionMs, rig.engine.playWhenReady), what)
            }
            rig.close()
            assertEquals((if (out) BookPlace(2, 0) else BookPlace(1, 5_000)) to false, rig.books.state.value.let { it.placeOf(book) to it.entryOf(book)?.finished }, what)
        }
    }

    @Test
    fun aPartTakenOutOfTheQueueLeavesTheBookAtThePartAfterItAlsoWithASongBetweenThem() = runTest {
        for (plays in listOf(false, true)) for (songs in listOf(folderParts, between)) {
            val what = "plays: $plays, ${songs.size} in the queue"
            val rig = Rig(this, songs)
            val book = rig.library.books.single()
            rig.play(bookSource(book), index = 1)
            rig.rendered(300_000)
            rig.engine.setPlayWhenReady(plays)
            rig.remove()
            // Paused, the next part is kept only once it plays.
            rig.engine.setPlayWhenReady(true)
            if (songs === between) {
                assertEquals(1, rig.engine.index, "$what: the song")
                rig.rendered(10_000)
                rig.toTheEnd()
            }
            assertEquals(songs.map { it.path } - folderParts[1].path, rig.queued, what)
            standsIn(rig, what, 2, 0, plays = true)
        }
    }

    @Test
    fun aPartTakenOutOfTheQueueGoesOnWhereItWasHeardToOnceItsFileIsTappedAlsoOnceKjbIsKilled() = runTest {
        for (plays in listOf(false, true)) for (part in listOf(1, 2)) for (killed in listOf(false, true)) {
            val what = "plays: $plays, part $part, killed: $killed"
            val first = Rig(this, folderParts)
            first.play(bookSource(first.library.books.single()), index = part)
            first.rendered(1_000)
            first.rendered(300_000)
            advanceTimeBy(1_100)
            first.engine.setPlayWhenReady(plays)
            first.remove()
            val rig = if (killed) Rig(this, folderParts, queues = first.queues, marks = { first.books.state.value }).apply { open() } else first
            rig.core.switchAsBook({ rig.library }, rig.books) { it.play(folderParts.map(Song::ref), part, list, rig.core.now()) }
            rig.sync()
            runCurrent()
            assertEquals(part to 300_000L, rig.engine.index to rig.engine.positionMs, what)
        }
    }

    @Test
    fun thePartLeftByNextIsKeptWhereItWasLastHeard() = runTest {
        val rig = Rig(this, folderParts)
        val book = rig.library.books.single()
        rig.play(bookSource(book), index = 1)
        rig.rendered(1_000)
        rig.rendered(5_000)
        advanceTimeBy(1_100)
        rig.engine.seek(2, 0)
        runCurrent()
        assertEquals(BookPlace(1, 5_000), rig.books.state.value.placeOf(book))
    }

    @Test
    fun aPartThatCameByItselfBeforeBooksJsonAndItsMarksAreReadLeavesTheKeptPlace() = runTest {
        val rig = Rig(this, folderParts, marks = { BookState().withPlace(it.books.single(), BookPlace(0, 595_000), now = 1) })
        val book = rig.library.books.single()
        rig.locked = true
        rig.read.value = folderAsMusic
        rig.play(bookSource(book))
        rig.rendered(599_000)
        rig.toTheEnd()
        rig.rendered(5_000, slot = 1)
        rig.engine.setPlayWhenReady(false)
        rig.locked = false
        advanceTimeBy(31_100)
        assertTrue(rig.books.readable)
        rig.read.value = LibraryState.Ready(rig.library)
        runCurrent()
        rig.close()
        assertEquals(BookPlace(0, 595_000), rig.books.state.value.placeOf(book))
    }

    @Test
    fun aSleepTimerThatEndsWithASongOfTheBooksQueueLeavesTheBookWhereItWasPaused() = runTest {
        for (songs in listOf(between, folderParts + lantern)) {
            val rig = songTapped(songs)
            rig.extras.sleep.value = sleepAfter(1)
            runCurrent()
            rig.toTheEnd()
            standsIn(rig, "song ${songs.indexOf(lantern)}", 1, 305_000, plays = false)
        }
    }

    @Test
    fun theQueuesEndIsHeardBeforeItsFirstSongStartsAgain() = runTest {
        val rig = Rig(this, songs)
        rig.play(list, index = 2)
        rig.rendered(176_000)
        rig.toTheEnd()
        assertEquals(listOf("start 2", "end", "start 0"), rig.told)
    }

    @Test
    fun aBookMarkedInAnyPartIsAtItsStartAfterKjbIsKilledToo() = runTest {
        val parts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        for ((files, part) in listOf(listOf(song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)) to 0, parts to 0, parts to 1)) {
            for ((finished, plays) in listOf(true to false, true to true, false to false, false to true)) {
                val rig = Rig(this, files)
                val book = rig.library.books.single()
                rig.play(bookSource(book), index = part)
                rig.engine.seek(part, 300_000)
                rig.rendered(5_000)
                rig.engine.setPlayWhenReady(plays)
                if (finished) rig.books.markFinished(book) else rig.books.startOver(book)
                runCurrent()
                rig.sync()
                runCurrent()
                assertEquals(0 to 0L, rig.restored, "${book.title}, part $part, finished: $finished, plays: $plays")
                advanceTimeBy(20_000)
                runCurrent()
                assertEquals(0 to 0L, rig.restored, "${book.title}, part $part, finished: $finished, plays: $plays, later")
            }
        }
    }

    @Test
    fun aOneFileBooksChaptersAreReadOnceItIsOnThePlayerNeverMusicsOrAFolderBooks() = runTest {
        val music = Rig(this, songs)
        music.play(album)
        val parts = (1..2).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        val folder = Rig(this, parts)
        folder.play(bookSource(folder.library.books.single()))
        assertEquals(emptyList(), music.chaptersOf + folder.chaptersOf)

        // Left paused, as after a launch.
        val rig = Rig(this, listOf(song("Stories/Quiet Orchard.m4b", durationMs = 600_000)))
        val book = rig.library.books.single()
        rig.play(bookSource(book), plays = false)
        assertEquals(listOf("One", "Two"), rig.books.state.value.entryOf(book)?.chapters?.map { it.title })
        rig.engine.setPlayWhenReady(true)
        rig.rendered(70_000)
        rig.engine.setPlayWhenReady(false)
        assertEquals(listOf(song("Stories/Quiet Orchard.m4b").path), rig.chaptersOf)
    }

    @Test
    fun aBookStartedBeforeItsPlaceCouldBeReadGoesThereOnceItCanAlsoPastAPartThatCannotBePlayed() = runTest {
        val parts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        for (gone in listOf(false, true)) {
            val rig = Rig(this, parts) { library -> BookState().withPlace(library.books.single(), BookPlace(2, 300_000), 1) }
            rig.locked = true
            if (gone) rig.graph.formats -= parts[0].path
            rig.play(bookSource(rig.library.books.single()))
            assertEquals(if (gone) 1 else 0, rig.engine.index)
            rig.locked = false
            advanceTimeBy(2_001)
            rig.sync()
            assertEquals(2 to 300_000L, rig.engine.index to rig.engine.positionMs, "the first part gone: $gone")
        }
    }

    @Test
    fun aGonePartTappedBeforeTheBooksPlaceCouldBeReadIsNoTapOnTheKeptPartAfterIt() = runTest {
        val parts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        for (tapped in listOf(true, false)) {
            val rig = Rig(this, parts) { library -> BookState().withPlace(library.books.single(), BookPlace(2, 300_000), 1) }
            rig.locked = true
            rig.graph.formats -= parts[1].path
            rig.play(bookSource(rig.library.books.single()))
            if (tapped) {
                rig.core.switchAsBook({ rig.library }, rig.books) { it.jump(it.currentId!!, 1, now = 2) }
                rig.sync()
            }
            assertEquals(if (tapped) 2 else 0, rig.engine.index)
            rig.locked = false
            advanceTimeBy(2_001)
            rig.sync()
            assertEquals(2 to if (tapped) 0L else 300_000L, rig.engine.index to rig.engine.positionMs, "the gone part tapped: $tapped")
        }
    }

    @Test
    fun aBooksPartRepeatingThatPlaysToItsEndKeepsTheBookInItNotInThePartAfterIt() = runTest {
        val parts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        for (gone in listOf(false, true)) {
            val rig = Rig(this, parts, SongState(part = AbPart(parts[0].path, 589_000, 599_000)))
            val book = rig.library.books.single()
            if (gone) rig.graph.formats -= parts[1].path
            rig.play(bookSource(book))
            rig.rendered(595_000)
            // Its end comes before the loop looks again.
            rig.toTheEnd()
            assertEquals(0 to 589_000L, rig.engine.index to rig.engine.positionMs, "the part after it gone: $gone")
            assertEquals(BookPlace(0, 589_000), rig.books.state.value.placeOf(book), "the part after it gone: $gone")
        }
    }

    @Test
    fun aBooksPartRepeatingBeforeTheBooksPlaceCouldBeReadIsNoTapAndTheBookGoesToItsPlace() = runTest {
        val parts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        for (gone in listOf(false, true)) {
            var unread = true
            val rig = Rig(this, parts, SongState(part = AbPart(parts[0].path, 589_000, 599_000))) { library ->
                if (unread) throw IOException("not permitted")
                BookState().withPlace(library.books.single(), BookPlace(2, 300_000), 1)
            }
            if (gone) rig.graph.formats -= parts[1].path
            rig.play(bookSource(rig.library.books.single()))
            rig.rendered(595_000)
            rig.toTheEnd()
            assertEquals(0 to 589_000L, rig.engine.index to rig.engine.positionMs, "the part after it gone: $gone")
            unread = false
            advanceTimeBy(2_001)
            rig.sync()
            assertEquals(2 to 300_000L, rig.engine.index to rig.engine.positionMs, "the part after it gone: $gone")
        }
    }

    @Test
    fun aSongStartedBeforeItsPlaceCouldBeReadGoesThereOnceItCan() = runTest {
        val rig = Rig(this, songs, SongState(places = mapOf(songs[0].path to 60_000L)))
        rig.locked = true
        rig.play(album)
        rig.rendered(5_000)
        rig.locked = false
        advanceTimeBy(2_001)
        assertEquals(60_000L, rig.engine.positionMs)
        assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Resumed(songs[0].path, 60_000)), rig.said)
    }

    @Test
    fun aSongWhoseFileMovedStartedAsTheLibraryIsReadGoesOnFromThePlaceKeptUnderItsOldPath() = runTest {
        val moved = song("Music/Archive/02 Paper Lantern 2.flac", durationMs = 180_000, id = 2)
        val rig = Rig(this, listOf(songs[0], moved), SongState(places = mapOf(songs[1].path to 60_000L), ids = mapOf(songs[1].path to 2L)))
        rig.read.value = LibraryState.Loading
        backgroundScope.launch { rig.extras.followLibrary(rig.read) }
        rig.play(list)
        // Tapped before anything that listens to the library has heard of it.
        rig.read.value = LibraryState.Ready(rig.library)
        rig.engine.seek(1, 0)
        assertEquals(60_000L, rig.engine.positionMs)
        rig.rendered(10_000)
        rig.engine.setPlayWhenReady(false)
        assertEquals(mapOf(moved.path to 70_000L), rig.extras.state.value.places)
    }

    @Test
    fun aPlaceAFullPhoneCouldNotWriteIsWrittenOnceTheSongIsPausedThereAgain() = runTest {
        val rig = Rig(this, songs)
        rig.full = true
        rig.play(album)
        rig.rendered(60_000)
        rig.engine.setPlayWhenReady(false)
        runCurrent()
        rig.full = false
        assertNull(rig.stored)
        rig.engine.setPlayWhenReady(true)
        rig.rendered(0)
        rig.engine.setPlayWhenReady(false)
        runCurrent()
        assertEquals(mapOf(songs[0].path to 60_000L), rig.stored?.places)
    }

    @Test
    fun aSongWhoseFileMovedBeforeItsPlaceCouldBeReadGoesThereAndKeepsItsPlaceFromThere() = runTest {
        val (old, moved) = listOf("Harbour Glass", "Archive").map { song("Music/$it/01 Paper Lantern 1.flac", durationMs = 180_000, id = 1) }
        val rig = Rig(this, listOf(old), SongState(places = mapOf(old.path to 60_000L), ids = mapOf(old.path to 1L)))
        rig.locked = true
        backgroundScope.launch { rig.extras.followLibrary(rig.read) }
        rig.play(album)
        rig.rendered(5_000)
        rig.read.value = LibraryState.Ready(Library.of(listOf(moved), Settings()))
        rig.locked = false
        advanceTimeBy(2_001)
        assertEquals(60_000L, rig.engine.positionMs)
        rig.rendered(10_000)
        rig.engine.setPlayWhenReady(false)
        assertEquals(mapOf(moved.path to 70_000L), rig.extras.state.value.places)
    }

    @Test
    fun aPartReadOnlyAfterASongPlayedIsLetGo() = runTest {
        val rig = Rig(this, songs, SongState(part = AbPart(songs[0].path, 10_000, 20_000)))
        rig.locked = true
        rig.play(album)
        rig.rendered(5_000)
        rig.locked = false
        advanceTimeBy(2_001)
        assertEquals(5_000L, rig.engine.positionMs)
        assertNull(rig.extras.state.value.part)
    }

    @Test
    fun aPartReadLateStaysWithItsSongOnlyLoadedByEitherPathAndIsLetGoBesideAnotherOne() = runTest {
        val (old, moved) = listOf("Harbour Glass", "Archive").map { song("Music/$it/01 Paper Lantern 1.flac", durationMs = 180_000, id = 1) }
        val other = song("Music/Harbour Glass/02 Paper Lantern 2.flac", durationMs = 180_000, id = 2)
        val part = AbPart(old.path, 10_000, 20_000)
        listOf(old to part.copy(path = moved.path), moved to part.copy(path = moved.path), other to null).forEach { (loaded, kept) ->
            val rig = Rig(this, listOf(loaded), SongState(part = part, ids = mapOf(old.path to 1L)))
            rig.locked = true
            rig.read.value = LibraryState.Ready(Library.of(listOf(moved, other), Settings()))
            backgroundScope.launch { rig.extras.followLibrary(rig.read) }
            rig.play(album, plays = false)
            rig.locked = false
            advanceTimeBy(2_001)
            assertEquals(kept, rig.extras.state.value.part, loaded.path)
        }
    }
}
