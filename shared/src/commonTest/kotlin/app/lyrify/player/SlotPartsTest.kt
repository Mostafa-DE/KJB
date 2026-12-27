package app.lyrify.player

import app.lyrify.books.BookChapters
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

    private class Rig(private val test: TestScope, songs: List<Song>, private val state: SongState = SongState(), private val marks: (Library) -> BookState = { BookState() }) {
        val library = Library.of(songs, Settings())
        val read = MutableStateFlow<LibraryState>(LibraryState.Ready(library))
        val graph = SlotEngineTest.FakeNodeGraph().apply { songs.forEach { formats[it.path] = SongFormat(48_000, it.durationMs * 48) } }
        private var storedQueues = QueueBook()
        private var storedPlace: PlaybackPlace? = null

        /** The song and place the next start of KJB reads. */
        val restored: Pair<Int, Long> get() = withPlace(storedQueues, storedPlace).current!!.let { it.index to it.positionMs }
        val core = PlayerCore(
            object : QueueStorage {
                override suspend fun load() = QueueBook() to Repeat.OFF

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
                    if (!lap) core.change { it.at(uid, core.now()) }
                    core.savePlace(uid, engine.positionMs)
                    parts.songStarted(uid, lap, natural)
                }

                override fun onSeeked(fromMs: Long, toMs: Long) = parts.seeked(toMs)

                override fun onPlayingChanged(playing: Boolean) = parts.playingChanged(playing)

                override fun onEnded() {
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

        fun play(source: QueueSource, index: Int = 0, plays: Boolean = true) {
            test.backgroundScope.launch { parts.run() }
            test.backgroundScope.launch { extras.said.collect { said += it } }
            test.runCurrent()
            core.follow { engine.loaded.getOrNull(engine.index)?.let { PlayerAt(it, engine.positionMs) } }
            core.change { it.play(library.all.map(Song::ref), index, source, now = 1).book }
            sync()
            engine.setPlayWhenReady(plays)
            test.runCurrent()
        }

        /** The queue playing handed to the engine, as IosPlayerGraph does at each change of it. */
        fun sync(from: Library = library) = bridge.sync(core.book.value, from.resolver::find)

        /** The song playing taken out of the queue. */
        fun remove() {
            core.change { book -> book.removeUids(book.currentId!!, listOf(engine.loaded[engine.index])) }
            sync()
            test.runCurrent()
        }

        /** The player closes. */
        fun close() = parts.stopped()

        /** Slot [slot] rendered [ms] of what it was given, and the player's tick after it. */
        fun rendered(ms: Long, slot: Int = 0) {
            graph.render(slot, ms * 48, atNs = graph.nowNs + 1_000)
            engine.tick()
            test.runCurrent()
        }

        /** The song on slot 0 played to its end. */
        fun toTheEnd() {
            graph.finish(0)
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
        for (way in listOf("to its end", "cannot be played", "Next", "swiped away")) {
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
                    "Next" -> rig.engine.toNext()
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

    @Test
    fun aBookMarkedInThePartItStandsInIsAtItsStartAfterKjbIsKilledToo() = runTest {
        val parts = (1..3).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", track = it, durationMs = 600_000) }
        for (files in listOf(listOf(song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)), parts)) {
            for ((finished, plays) in listOf(true to false, true to true, false to false, false to true)) {
                val rig = Rig(this, files)
                val book = rig.library.books.single()
                rig.play(bookSource(book))
                rig.engine.seek(0, 300_000)
                rig.rendered(5_000)
                rig.engine.setPlayWhenReady(plays)
                if (finished) rig.books.markFinished(book) else rig.books.startOver(book)
                runCurrent()
                rig.sync()
                runCurrent()
                assertEquals(0 to 0L, rig.restored, "${book.title}, finished: $finished, plays: $plays")
                advanceTimeBy(20_000)
                runCurrent()
                assertEquals(0 to 0L, rig.restored, "${book.title}, finished: $finished, plays: $plays, later")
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
