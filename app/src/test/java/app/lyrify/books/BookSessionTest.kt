package app.lyrify.books

import android.os.Looper
import androidx.media3.common.PlaybackException
import app.lyrify.audio.FadeRig
import app.lyrify.backup.RestorePlan
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.song
import app.lyrify.player.EngineExtras
import app.lyrify.player.EngineListener
import app.lyrify.player.LyrifyPlayer
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.PlayerAt
import app.lyrify.player.PlayerCore
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueBridge
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueStorage
import app.lyrify.player.Repeat
import app.lyrify.player.SkipAmounts
import app.lyrify.player.SleepDriver
import app.lyrify.player.SleepTimer
import app.lyrify.player.SourceKind
import app.lyrify.player.parkAtEnd
import app.lyrify.player.savePlaces
import app.lyrify.player.skipAfterError
import app.lyrify.player.sleepAfter
import app.lyrify.player.withPlace
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.IOException

/**
 * A book's place read late, the book moved from outside the app: the session's own player ([LyrifyPlayer]) over the real
 * engine on fake players, wired as PlaybackService and BookPart wire them. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BookSessionTest {
    private val parts = listOf("1", "2", "3").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", durationMs = 600_000) }
    private val music = song("Music/Harbour Glass/01 Paper Lantern.mp3", album = "Harbour Glass", durationMs = 30_000)
    private val orchard = song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)
    private val library = Library.of(parts + music + orchard, Settings())
    private val book = library.bookOf(parts[0].path)!!
    private val single = library.bookOf(orchard.path)!!

    /**
     * The queue [book] plays, of [songs], brought back at song [index] and [positionMs], left paused: the driver and the store on
     * [storage] over the real engine, wired as PlaybackService, SleepPart and BookPart wire them. The service made anew after
     * [was], in its process, or after KJB was [killed], goes on with its queue; the phone has the songs [known].
     */
    private inner class Wired(
        test: TestScope, val storage: BookStorage, songs: List<Song> = parts, index: Int = 0, positionMs: Long = 0, crossfade: Int = 0, book: Book = this.book,
        was: Wired? = null, killed: Boolean = false, known: Library = library,
    ) {
        private val read = MutableStateFlow<LibraryState>(LibraryState.Ready(known))

        /** The library as the player knows it, null before it is read. */
        var known: Library?
            get() = (read.value as? LibraryState.Ready)?.library
            set(library) {
                read.value = library?.let(LibraryState::Ready) ?: LibraryState.Loading
            }
        private val before = was?.takeUnless { killed }
        private var storedQueues: QueueBook = was?.let { withPlace(it.storedQueues, it.storedPlace) } ?: QueueBook().play(songs.map { it.ref }, index, bookSource(book), now = 1).book.place(index, positionMs)
        private var storedPlace: PlaybackPlace? = null

        /** The song and place the next start of KJB reads. */
        val stored: Pair<Int, Long> get() = before?.stored ?: withPlace(storedQueues, storedPlace).current!!.let { it.index to it.positionMs }
        private val alive = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]))
        val store: BookStore = before?.store ?: BookStore(storage, test.backgroundScope)
        val core: PlayerCore = before?.core ?: PlayerCore(object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = storedQueues to Repeat.OFF

            override suspend fun saveBook(book: QueueBook): Boolean = true.also { storedQueues = book }

            override suspend fun savePlace(place: PlaybackPlace) {
                storedPlace = place
            }
        }, test.backgroundScope, wall = { test.testScheduler.currentTime })
        val rig = FadeRig(test, crossfade, songs, bookSource(book), play = false)
        val engine = rig.engine
        val timer = MutableStateFlow<SleepTimer?>(null)
        private val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }
        private val driver: BookDriver

        private fun savePlace() = engine.loaded.getOrNull(engine.index)?.let { core.savePlace(it, engine.positionMs) }

        private fun sync(queues: QueueBook) = bridge.sync(queues, (known ?: library).resolver::find)

        init {
            val playing = MutableStateFlow(false)
            // No song of a book's queue fades into the next (mayCrossfade).
            rig.mayFade = { _, _ -> false }
            engine.load(emptyList(), -1, 0)
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                    core.takeMove(uid)
                    if (!lap) core.change { it.at(uid, core.now()) }
                    savePlace()
                }

                override fun onPlayingChanged(now: Boolean) {
                    playing.value = now
                }

                override fun onEnded() = parkAtEnd(engine, following = false)

                override fun onError(error: PlaybackException, next: Int) {
                    skipAfterError(engine, next, failedInARow = 1)
                }
            })
            core.follow { engine.loaded.getOrNull(engine.index)?.let { PlayerAt(it, engine.positionMs) } }
            alive.launch(Dispatchers.Unconfined) { savePlaces(playing) { savePlace() } }
            fun follow() = alive.launch(Dispatchers.Unconfined) { core.book.collect(::sync) }
            // A service made anew has its queue loaded before its parts start, a new process only once it is read.
            if (before != null) follow()
            val sleep = SleepDriver(EngineExtras(engine), timer, { test.testScheduler.currentTime })
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                    if (natural) sleep.songEnded()
                }

                override fun onEnded() = sleep.queueEnded()
            })
            alive.launch { sleep.run() }
            driver = BookDriver(EngineExtras(engine), { playingBook(core.book.value.current, this@Wired.known, engine.loaded.getOrNull(engine.index)) }, store, { start -> core.upkeep { it.toPlace(start, this@Wired.known ?: library, core.now()).book } }, core::savePlace, core::started, read) { test.testScheduler.currentTime }
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) = driver.songStarted(uid, lap, natural)

                override fun onPlayingChanged(playing: Boolean) = driver.playingChanged(playing)

                override fun onSeeked(fromMs: Long, toMs: Long) = driver.seeked(toMs)

                override fun onEnded() = driver.ended()
            })
            engine.loaded.getOrNull(engine.index)?.let { driver.songStarted(it, lap = false, natural = false) }
            driver.playingChanged(engine.isPlaying)
            alive.launch { driver.run() }
            if (before == null) follow()
            shadowOf(Looper.getMainLooper()).idle()
            rig.run(0)
        }

        /** The library read again without the song. */
        fun songGone() {
            known = withoutSong
            sync(core.book.value)
        }

        /** KJB is killed: nothing runs on, nothing more is written. */
        fun kill() {
            core.follow(null)
            alive.cancel()
            engine.setPlayWhenReady(false)
        }

        /** The service closes, as PlaybackService does. */
        fun close() {
            core.savePlaceNow(engine.loaded[engine.index], engine.positionMs)
            core.follow(null)
            driver.stopped()
            alive.cancel()
            engine.release()
        }
    }

    private val withoutSong = Library.of(parts + orchard, Settings())

    /** The book brought back at [queued], playing for 5 s, its place kept in [keptPart] at 5:00 and not read yet: [move], and where it is 36 s later, read meanwhile. */
    private fun TestScope.after(keptPart: Int, queued: BookPlace = BookPlace(), move: (LyrifyPlayer, FadeRig, PlayerCore) -> Unit): BookPlace {
        var fails = true
        var kept = BookState().withPlace(book, BookPlace(keptPart, 300_000), now = 1)
        val run = Wired(this, object : BookStorage {
            override suspend fun load(): BookState = if (fails) throw IOException("read failed") else kept

            override suspend fun save(state: BookState): Boolean = true.also { kept = state }
        }, index = queued.partIndex, positionMs = queued.positionMs)
        val store = run.store
        val core = run.core
        val rig = run.rig
        val engine = run.engine
        val player = LyrifyPlayer(Looper.getMainLooper(), engine, core, { SkipAmounts(BOOK_SKIP_MS, BOOK_SKIP_MS) }, {}, beforeSeek = { to ->
            to?.let { playingBook(core.book.value.current, library, it) }?.let { store.chose(it.book) }
        })
        shadowOf(Looper.getMainLooper()).idle()
        engine.setPlayWhenReady(true)
        rig.run(5_000)
        assertEquals("before the move", queued.partIndex, engine.index)
        move(player, rig, core)
        shadowOf(Looper.getMainLooper()).idle()
        rig.run(5_000)
        fails = false
        rig.run(31_000)
        assertTrue("read", store.readable)
        val at = BookPlace(playingBook(core.book.value.current, library, engine.loaded[engine.index])!!.partIndex, engine.positionMs)
        // Kept as it stands, by a pause.
        engine.setPlayWhenReady(false)
        rig.run(100)
        assertEquals(at.partIndex, kept.placeOf(book).partIndex)
        assertTrue("kept ${kept.placeOf(book)}, at $at", kept.placeOf(book).positionMs in at.positionMs - 1_000..at.positionMs + 1_000)
        player.release()
        return at
    }

    @Test
    fun `a part picked in the car's list of the book's queue before its place is read plays from its start and stays, the kept one too`() = runTest {
        for (part in listOf(1, 2)) {
            val at = after(keptPart = 1) { player, _, _ -> player.seekTo(part, 0) }
            assertEquals(part, at.partIndex)
            assertTrue("at $at", at.positionMs in 30_000..37_000)
        }
    }

    @Test
    fun `30 s forward from the lock screen in the kept part before its place is read stays there`() = runTest {
        val at = after(keptPart = 0) { player, _, _ -> player.seekForward() }
        assertEquals(0, at.partIndex)
        assertTrue("at $at", at.positionMs in 65_000..72_000)
    }

    @Test
    fun `a part that cannot be played or leaves the queue before the book's place is read leaves the book to go to the kept place`() = runTest {
        val gone = listOf<(FadeRig, PlayerCore) -> Unit>(
            { rig, _ -> rig.slots.last().fail() },
            { _, core -> core.change { queues -> queues.current!!.let { queues.remove(it.id, it.items[0].uid)!!.book } } },
        )
        gone.forEachIndexed { way, go ->
            val at = after(keptPart = 2) { _, rig, core -> go(rig, core) }
            assertEquals("way $way", 2, at.partIndex)
            assertTrue("way $way: $at", at.positionMs >= 300_000)
        }
    }

    @Test
    fun `a book a restart brought back at its place goes on there when the kept one is read`() = runTest {
        val at = after(keptPart = 1, queued = BookPlace(1, 300_000)) { _, _, _ -> }
        assertEquals(1, at.partIndex)
        assertTrue("at $at", at.positionMs in 338_000..342_000)
    }

    /** Nothing kept yet but [kept], and what is kept stays in memory; it cannot be read while it [fails]. */
    private class InMemory(private var kept: BookState = BookState(), var fails: Boolean = false) : BookStorage {
        override suspend fun load(): BookState = if (fails) throw IOException("read failed") else kept

        override suspend fun save(state: BookState): Boolean = true.also { kept = state }
    }

    /** The engine's song and place, and whether it is to play. */
    private val Wired.stands: Triple<Int, Long, Boolean> get() = Triple(engine.index, engine.positionMs, engine.playWhenReady)

    @Test
    fun `a book marked finished between two looks of the driver waits at its start and stays finished until it is heard again`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val run = Wired(this, InMemory(), index = 1, positionMs = 300_000, crossfade = crossfade)
            run.engine.setPlayWhenReady(true)
            run.rig.run(8_500)
            assertEquals(1, run.engine.index)
            run.store.markFinished(book)
            run.rig.run(20_000)
            assertEquals("crossfade $crossfade", Triple(0, 0L, false), run.stands)
            assertFalse("crossfade $crossfade: it plays on", run.engine.isPlaying)
            assertTrue("crossfade $crossfade", run.store.state.value.entryOf(book)!!.finished)
            run.engine.setPlayWhenReady(true)
            run.rig.run(2_000)
            run.engine.setPlayWhenReady(false)
            run.rig.run(100)
            assertFalse("crossfade $crossfade: heard again", run.store.state.value.entryOf(book)!!.finished)
            val place = run.store.state.value.placeOf(book)
            assertTrue("crossfade $crossfade: $place", place.partIndex == 0 && place.positionMs in 1_500..2_100)
        }
    }

    @Test
    fun `a mark made while a song plays in the book's queue lets it end, and then the book is at its start, paused when finished`() = runTest {
        for (crossfade in listOf(0, 6)) {
            // The song between two parts, and last in the queue.
            for (at in listOf(1, 3)) {
                for (finished in listOf(true, false)) {
                    val run = Wired(this, InMemory(), parts.take(at) + music + parts.drop(at), index = at, crossfade = crossfade)
                    val what = "crossfade $crossfade, song $at, finished: $finished"
                    run.engine.setPlayWhenReady(true)
                    run.rig.run(10_000)
                    if (finished) run.store.markFinished(book) else run.store.startOver(book)
                    run.rig.run(15_000)
                    assertTrue(what, run.engine.isPlaying && run.engine.index == at)
                    run.rig.run(20_000)
                    val plays = at == 1 && !finished
                    assertEquals(what, 0 to plays, run.engine.index to run.engine.isPlaying)
                    assertTrue("$what: ${run.engine.positionMs}", run.engine.positionMs in if (plays) 13_000L..16_000L else 0L..0L)
                    run.engine.setPlayWhenReady(false)
                    run.rig.run(100)
                    assertEquals(what, finished, run.store.state.value.entryOf(book)!!.finished)
                    assertEquals(what, BookPlace(0, run.engine.positionMs), run.store.state.value.placeOf(book))
                }
            }
        }
    }

    @Test
    fun `a mark made while a song plays in the book's queue is followed however the song goes`() = runTest {
        val ways = listOf<Pair<String, (Wired) -> Unit>>(
            "to its end" to { it.rig.run(21_000) },
            "cannot be played" to { run -> run.rig.live.single { it.isPlaying }.fail() },
            "swiped away" to { run -> run.core.change { queues -> queues.current!!.let { queues.remove(it.id, it.items[1].uid)!!.book } } },
        )
        for (crossfade in listOf(0, 6)) {
            for ((way, go) in ways) {
                for (finished in listOf(true, false)) {
                    val run = Wired(this, InMemory(), parts.take(1) + music + parts.drop(1), index = 1, crossfade = crossfade)
                    val what = "crossfade $crossfade, $way, finished: $finished"
                    run.engine.setPlayWhenReady(true)
                    run.rig.run(10_000)
                    if (finished) run.store.markFinished(book) else run.store.startOver(book)
                    run.rig.run(100)
                    go(run)
                    shadowOf(Looper.getMainLooper()).idle()
                    run.rig.run(8_000)
                    assertEquals(what, 0 to !finished, run.engine.index to run.engine.isPlaying)
                    assertTrue("$what: ${run.engine.positionMs}", run.engine.positionMs in if (finished) 0L..0L else 6_000L..9_000L)
                    run.engine.setPlayWhenReady(false)
                    run.rig.run(100)
                    assertEquals(what, finished, run.store.state.value.entryOf(book)!!.finished)
                    assertEquals(what, BookPlace(0, run.engine.positionMs), run.store.state.value.placeOf(book))
                }
            }
        }
    }

    @Test
    fun `a song tapped in the book's queue that ends it leaves the book where it was, paused, or at its start once marked`() = runTest {
        for (crossfade in listOf(0, 6)) {
            for ((of, songs, at) in listOf(Triple(single, listOf(orchard, music), 0), Triple(book, parts + music, 1))) {
                for (mark in listOf(null, true, false)) {
                    val run = Wired(this, InMemory(), songs, index = at, positionMs = 300_000, crossfade = crossfade, book = of)
                    val what = "crossfade $crossfade, ${of.title}, finished: $mark"
                    run.engine.setPlayWhenReady(true)
                    run.rig.run(5_500)
                    run.core.switchAsBook({ library }, run.store) { it.jump(it.currentId!!, songs.lastIndex, run.core.now()) }
                    run.rig.run(10_000)
                    if (mark == true) run.store.markFinished(of) else if (mark == false) run.store.startOver(of)
                    run.rig.run(25_000)
                    val (index, positionMs, plays) = run.stands
                    assertEquals(what, (if (mark == null) at else 0) to false, index to plays)
                    assertTrue("$what: $positionMs", positionMs in if (mark == null) 304_000L..305_600L else 0L..0L)
                    assertEquals(what, BookPlace(index, positionMs), run.store.state.value.placeOf(of))
                    assertEquals(what, mark == true, run.store.state.value.entryOf(of)!!.finished)
                    assertEquals("$what: after a restart", index to positionMs, run.stored)
                    run.engine.setPlayWhenReady(true)
                    run.rig.run(2_000)
                    run.engine.setPlayWhenReady(false)
                    run.rig.run(100)
                    val place = run.store.state.value.placeOf(of)
                    assertTrue("$what: played on at $place", place.partIndex == index && place.positionMs in positionMs + 1_400..positionMs + 2_100)
                }
            }
        }
    }

    /** The song of the book's queue [songs] tapped as [of] stands 5:05 in at [part], [marked] before it or not, and heard for 10 s. */
    private fun TestScope.songTapped(songs: List<Song>, crossfade: Int, of: Book = book, part: Song = parts[1], marked: Boolean? = null): Wired {
        val run = Wired(this, InMemory(), songs, index = songs.indexOf(part), positionMs = 300_000, crossfade = crossfade, book = of)
        run.engine.setPlayWhenReady(true)
        run.rig.run(5_500)
        if (marked == true) run.store.markFinished(of) else if (marked == false) run.store.startOver(of)
        run.rig.run(100)
        run.core.switchAsBook({ library }, run.store) { it.jump(it.currentId!!, songs.indexOf(music), run.core.now()) }
        run.engine.setPlayWhenReady(true)
        run.rig.run(10_000)
        assertEquals("the song plays", songs.indexOf(music), run.engine.index)
        return run
    }

    /** The player is in [of]'s part [part], within 8 s after [fromMs] while it [plays], the queue and `books.json` with it once paused. */
    private fun Wired.standsIn(what: String, part: Int, fromMs: Long, plays: Boolean, of: Book = book, finished: Boolean = false) {
        fun at() = BookPlace(playingBook(core.book.value.current, known, engine.loaded[engine.index])?.partIndex ?: -1, engine.positionMs)
        assertEquals(what, part to plays, at().partIndex to engine.playWhenReady)
        assertTrue("$what: ${at()}", at().positionMs in fromMs..fromMs + if (plays) 8_000 else 600)
        engine.setPlayWhenReady(false)
        rig.run(100)
        assertEquals(what, at() to finished, store.state.value.let { it.placeOf(of) to it.entryOf(of)!!.finished })
        assertEquals("$what: after a restart", core.book.value.current!!.items.indexOfFirst { it.uid == engine.loaded[engine.index] } to engine.positionMs, stored)
    }

    private val between = parts.take(2) + music + parts.drop(2)

    @Test
    fun `after a song tapped in the book's queue played to its end the book goes on where it was left`() = runTest {
        for (crossfade in listOf(0, 6)) {
            for (songs in listOf(between, listOf(music) + parts)) {
                for (marked in listOf(null, true, false)) {
                    val run = songTapped(songs, crossfade, marked = marked)
                    run.rig.run(25_000)
                    val what = "crossfade $crossfade, song ${songs.indexOf(music)}, finished: $marked"
                    if (marked == null) run.standsIn(what, 1, 305_000, plays = true) else run.standsIn(what, 0, 0, plays = !marked, finished = marked)
                }
            }
        }
    }

    @Test
    fun `after a song that leaves the book's queue or cannot be played the book goes on where it was left`() = runTest {
        for (crossfade in listOf(0, 6)) {
            for ((way, go) in leaves + ("cannot be played" to { run -> run.rig.live.single { it.isPlaying }.fail() })) {
                val run = songTapped(between, crossfade)
                go(run)
                shadowOf(Looper.getMainLooper()).idle()
                run.rig.run(5_000)
                run.standsIn("crossfade $crossfade, $way", 1, 305_000, plays = true)
            }
        }
    }

    /** The song playing leaves the queue. */
    private val leaves = listOf<Pair<String, (Wired) -> Unit>>(
        "swiped away" to { run -> run.core.change { queues -> queues.current!!.let { queues.remove(it.id, it.current!!.uid)!!.book } } },
        "trashed" to { run -> run.core.trashed(setOf(music.path)) },
        "its file gone" to { run -> run.songGone() },
    )

    @Test
    fun `a song that leaves the book's queue with nothing after it leaves the book where it was, paused`() = runTest {
        for (crossfade in listOf(0, 6)) {
            for ((way, go) in leaves) {
                for ((of, songs) in listOf(single to listOf(orchard, music), book to parts + music)) {
                    val run = songTapped(songs, crossfade, of, part = songs[songs.size - 2])
                    go(run)
                    shadowOf(Looper.getMainLooper()).idle()
                    run.rig.run(5_000)
                    run.standsIn("crossfade $crossfade, $way, ${of.title}", of.parts.lastIndex, 305_000, plays = false, of = of)
                }
                // Heard to its end before the song.
                val run = Wired(this, InMemory(), parts + music, index = 2, positionMs = 595_000, crossfade = crossfade)
                run.engine.setPlayWhenReady(true)
                run.rig.run(15_000)
                assertEquals("the song plays", 3, run.engine.index)
                go(run)
                shadowOf(Looper.getMainLooper()).idle()
                run.rig.run(5_000)
                run.standsIn("crossfade $crossfade, $way, heard to its end", 0, 0, plays = false, finished = true)
            }
        }
    }

    @Test
    fun `Play next taken back while its song plays leaves the book where it was, not where the song was`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val tapped = songTapped(between, crossfade)
            val playedOn = Wired(this, InMemory(), between, index = 1, positionMs = 595_000, crossfade = crossfade)
            playedOn.engine.setPlayWhenReady(true)
            playedOn.rig.run(20_000)
            assertEquals("the song plays", 2, playedOn.engine.index)
            for ((run, place) in listOf(tapped to BookPlace(1, 305_000), playedOn to BookPlace(2, 0))) {
                run.core.change { queues -> queues.current!!.let { queue -> queues.restore(queue.id, queue.items.filter { it.song != music.ref }) } }
                shadowOf(Looper.getMainLooper()).idle()
                run.rig.run(5_000)
                run.standsIn("crossfade $crossfade, $place", place.partIndex, place.positionMs, plays = true)
            }
        }
    }

    @Test
    fun `a service made anew on a song of the book's queue leaves the book at its place once the song ends or goes`() = runTest {
        for (crossfade in listOf(0, 6)) {
            for ((way, go) in listOf<Pair<String, (Wired) -> Unit>>("to its end" to {}) + leaves.first()) {
                for (marked in listOf(null, false)) {
                    val was = songTapped(parts + music, crossfade, marked = marked)
                    was.close()
                    val run = Wired(this, was.storage, parts + music, crossfade = crossfade, was = was)
                    run.engine.setPlayWhenReady(true)
                    run.rig.run(2_000)
                    go(run)
                    shadowOf(Looper.getMainLooper()).idle()
                    run.rig.run(25_000)
                    val what = "crossfade $crossfade, $way, started over: ${marked != null}"
                    run.standsIn(what, if (marked == null) 1 else 0, if (marked == null) 305_000 else 0, plays = false)
                }
            }
        }
    }

    @Test
    fun `a mark made while a song plays in the book's queue holds once KJB starts again on that song`() = runTest {
        for (crossfade in listOf(0, 6)) {
            for (killed in listOf(true, false)) {
                for (finished in listOf(true, false)) {
                    val was = songTapped(between, crossfade)
                    if (finished) was.store.markFinished(book) else was.store.startOver(book)
                    was.rig.run(100)
                    if (killed) was.kill() else was.close()
                    val run = Wired(this, was.storage, between, crossfade = crossfade, was = was, killed = killed)
                    run.engine.setPlayWhenReady(true)
                    run.rig.run(35_000)
                    assertTrue(run.engine.index != 2)
                    run.engine.positionMs.let { at -> if (!finished) assertTrue("at $at", at in 1_000..26_000) }
                    if (!finished) run.engine.seek(run.engine.index, 0)
                    run.standsIn("crossfade $crossfade, killed: $killed, finished: $finished", 0, 0, plays = !finished, finished = finished)
                }
            }
        }
    }

    @Test
    fun `a song of the book's queue deleted while KJB was closed leaves the book where it was`() = runTest {
        for (crossfade in listOf(0, 6)) {
            for (killed in listOf(true, false)) {
                for (songs in listOf(between, parts + music, listOf(music) + parts)) {
                    val was = songTapped(songs, crossfade)
                    was.engine.setPlayWhenReady(false)
                    was.rig.run(100)
                    if (killed) was.kill() else was.close()
                    val run = Wired(this, was.storage, songs, crossfade = crossfade, was = was, killed = killed, known = withoutSong)
                    run.standsIn("crossfade $crossfade, killed: $killed, song ${songs.indexOf(music)}", 1, 305_000, plays = false)
                }
            }
        }
    }

    @Test
    fun `a book heard to its end below a song of its queue is finished`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val run = Wired(this, InMemory(), listOf(music) + parts, index = 3, positionMs = 595_000, crossfade = crossfade)
            run.engine.setPlayWhenReady(true)
            run.rig.run(15_000)
            assertEquals("crossfade $crossfade", Triple(0, 0L, false), run.stands)
            assertTrue("crossfade $crossfade", run.store.state.value.entryOf(book)!!.finished)
            assertEquals("crossfade $crossfade", BookPlace(), run.store.state.value.placeOf(book))
        }
    }

    @Test
    fun `a queue with the book's parts in another order plays on after a song, the part before it heard to its end`() = runTest {
        // To its end, swiped, and to its end with the parts before it taken out as it plays.
        for (crossfade in listOf(0, 6)) for (way in listOf("ends", "swiped", "parts before it taken out")) {
            for ((from, next) in listOf(0 to 2, 2 to 1)) {
                val order = listOf(parts[0], parts[2], parts[1])
                val songAt = order.indexOf(parts[from]) + 1
                val run = Wired(this, InMemory(), order.take(songAt) + music + order.drop(songAt), index = songAt - 1, positionMs = 595_000, crossfade = crossfade)
                run.engine.setPlayWhenReady(true)
                run.rig.run(15_000)
                assertEquals("crossfade $crossfade: the song plays", songAt, run.engine.index)
                if (way == "swiped") leaves[0].second(run)
                if (way == "parts before it taken out") run.core.change { queues -> queues.removeUids(queues.currentId!!, queues.current!!.items.take(songAt).map { it.uid }) }
                shadowOf(Looper.getMainLooper()).idle()
                run.rig.run(if (way == "swiped") 5_000 else 25_000)
                run.standsIn("crossfade $crossfade, song $songAt, $way", next, 0, plays = true)
            }
        }
    }

    @Test
    fun `once the queue has ended on a song, a song above the book is followed by the book's kept place`() = runTest {
        val above = song("Music/Harbour Glass/02 Low Tide.mp3", album = "Harbour Glass", durationMs = 30_000)
        val known = Library.of(parts + music + above, Settings())
        // The song above, 1, 3, 2, a song: 3 is next after 2. The song above, 2, 1, 3, a song: after 3 the book is finished.
        for (crossfade in listOf(0, 6)) for ((order, kept) in listOf(listOf(0, 2, 1) to 2, listOf(1, 0, 2) to 0)) {
            val what = "crossfade $crossfade, parts $order"
            val run = Wired(this, InMemory(), listOf(above) + order.map(parts::get) + music, index = 3, positionMs = 595_000, crossfade = crossfade, known = known)
            run.engine.setPlayWhenReady(true)
            run.rig.run(45_000)
            assertEquals(what, Triple(0, 0L, false), run.stands)
            run.engine.setPlayWhenReady(true)
            run.rig.run(35_000)
            run.standsIn(what, kept, 0, plays = kept == 2, finished = kept == 0)
        }
    }

    @Test
    fun `a book whose queue goes as it plays is left where it was, not finished`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val run = Wired(this, InMemory(), index = 1, positionMs = 300_000, crossfade = crossfade)
            run.engine.setPlayWhenReady(true)
            run.rig.run(20_000)
            run.core.change { QueueBook() }
            shadowOf(Looper.getMainLooper()).idle()
            run.rig.run(0)
            assertEquals("crossfade $crossfade", emptyList<Long>(), run.engine.loaded)
            assertFalse("crossfade $crossfade", run.store.state.value.entryOf(book)!!.finished)
            assertEquals("crossfade $crossfade", 1, run.store.state.value.placeOf(book).partIndex)
        }
    }

    @Test
    fun `a last part shorter than a second finishes the book after a song too`() = runTest {
        val brief = parts.take(2) + song("Audiobooks/Folder Book/3.mp3", album = "Folder Book", durationMs = 700)
        val known = Library.of(brief + music, Settings())
        val book = known.bookOf(brief[0].path)!!
        for (crossfade in listOf(0, 6)) {
            val run = Wired(this, InMemory(), brief.take(2) + music + brief.last(), index = 1, positionMs = 595_000, crossfade = crossfade, book = book, known = known)
            run.engine.setPlayWhenReady(true)
            run.rig.run(45_000)
            assertEquals("crossfade $crossfade", Triple(0, 0L, false), run.stands)
            assertTrue("crossfade $crossfade", run.store.state.value.entryOf(book)!!.finished)
        }
    }

    private val asMusic = Library.of(parts + music + orchard, Settings(), BookMarks(notFolders = setOf(book.folder)))

    @Test
    fun `a finished book heard as music goes on from where it was heard to once it is a book again, a part taken out stays out`() = runTest {
        for (crossfade in listOf(0, 6)) for (plays in listOf(false, true)) for (out in listOf(false, true)) {
            val what = "crossfade $crossfade, plays: $plays, taken out: $out"
            val run = Wired(this, InMemory(BookState().finished(book, now = 1)), positionMs = 595_000, crossfade = crossfade, known = asMusic)
            run.engine.setPlayWhenReady(true)
            run.rig.run(10_000)
            assertEquals(what, 1, run.engine.index)
            run.engine.setPlayWhenReady(plays)
            run.rig.run(100)
            run.known = library
            run.rig.run(100)
            if (out) {
                run.core.change { queues -> queues.current!!.let { queues.remove(it.id, it.items[1].uid)!!.book } }
                run.rig.run(100)
                assertEquals("$what: the player", Triple(1, 2, plays), Triple(run.engine.index, run.engine.loaded.size, run.engine.playWhenReady))
                assertTrue("$what: at ${run.engine.positionMs}", run.engine.positionMs in 0..200)
            }
            run.close()
            val (place, finished) = run.store.state.value.let { it.placeOf(book) to it.entryOf(book)!!.finished }
            assertTrue("$what: kept $place", if (out) place.partIndex == 2 && place.positionMs in 0..200 else place.partIndex == 1 && place.positionMs in 3_500..6_000)
            assertFalse(what, finished)
        }
    }

    @Test
    fun `a part taken out of the queue or trashed leaves the book at the part after it, also with a song between them`() = runTest {
        for (crossfade in listOf(0, 6)) for (plays in listOf(false, true)) for (songs in listOf(parts, between)) for (trashed in listOf(false, true)) {
            val what = "crossfade $crossfade, plays: $plays, ${songs.size} in the queue, trashed: $trashed"
            val run = Wired(this, InMemory(), songs, index = 1, positionMs = 300_000, crossfade = crossfade)
            run.engine.setPlayWhenReady(true)
            run.rig.run(5_000)
            run.engine.setPlayWhenReady(plays)
            run.rig.run(100)
            if (trashed) run.core.trashed(setOf(parts[1].path)) else run.core.change { queues -> queues.remove(queues.currentId!!, queues.current!!.items[1].uid)!!.book }
            run.rig.run(100)
            // Paused, the next part is kept only once it plays.
            run.engine.setPlayWhenReady(true)
            if (songs !== parts) {
                assertEquals("$what: the song", 1, run.engine.index)
                run.rig.run(35_000)
            }
            assertEquals("$what: the player", songs.size - 2 to songs.size - 1, run.engine.index to run.engine.loaded.size)
            run.standsIn(what, 2, 0, plays = true)
        }
    }

    @Test
    fun `a part taken out of the queue goes on where it was heard to once its file is tapped`() = runTest {
        for (crossfade in listOf(0, 6)) for (plays in listOf(false, true)) for (part in listOf(1, 2)) {
            val what = "crossfade $crossfade, plays: $plays, part $part"
            val run = Wired(this, InMemory(), index = part, positionMs = 300_000, crossfade = crossfade)
            run.engine.setPlayWhenReady(true)
            run.rig.run(5_000)
            run.engine.setPlayWhenReady(plays)
            run.rig.run(100)
            run.core.change { queues -> queues.remove(queues.currentId!!, queues.current!!.items[part].uid)!!.book }
            run.rig.run(100)
            run.core.switchAsBook({ library }, run.store) { it.play(parts.map(Song::ref), part, QueueSource(SourceKind.FOLDER, "folder", "Folder Book"), run.core.now()) }
            run.rig.run(100)
            assertEquals(what, part, run.engine.index)
            // Without crossfade the player falls silent to load the part after it, which keeps that one.
            val from = if (plays && crossfade == 0 && part == 1) 0L else 303_500L
            assertTrue("$what: at ${run.engine.positionMs}", run.engine.positionMs in from..from + 2_500)
        }
    }

    @Test
    fun `a book whose only file is taken out of the queue stays where it was heard to once music plays`() = runTest {
        for (crossfade in listOf(0, 6)) for (plays in listOf(false, true)) {
            val run = Wired(this, InMemory(), listOf(orchard), positionMs = 300_000, crossfade = crossfade, book = single)
            run.engine.setPlayWhenReady(true)
            run.rig.run(5_000)
            run.engine.setPlayWhenReady(plays)
            run.rig.run(100)
            run.core.change { queues -> queues.current!!.let { queues.remove(it.id, it.items[0].uid)!!.book } }
            run.rig.run(100)
            run.core.change { it.play(listOf(music.ref), 0, QueueSource(SourceKind.FOLDER, "music", "Harbour Glass"), run.core.now()).book }
            run.rig.run(100)
            val place = run.store.state.value.placeOf(single)
            assertTrue("crossfade $crossfade, plays: $plays, kept $place", place.positionMs in 303_500..306_000)
        }
    }

    @Test
    fun `a part the player skipped to from one that broke off, left for music before it is heard, leaves the book where it was heard to`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val run = Wired(this, InMemory(), index = 1, positionMs = 300_000, crossfade = crossfade)
            run.engine.setPlayWhenReady(true)
            run.rig.run(5_000)
            run.rig.slots.last { !it.released && it.playWhenReady }.fail()
            run.engine.setPlayWhenReady(false)
            run.rig.run(100)
            assertEquals("crossfade $crossfade", Triple(2, 0L, false), run.stands)
            run.core.change { it.play(listOf(music.ref), 0, QueueSource(SourceKind.FOLDER, "music", "Harbour Glass"), run.core.now()).book }
            run.rig.run(100)
            val place = run.store.state.value.placeOf(book)
            assertTrue("crossfade $crossfade, kept $place", place.partIndex == 1 && place.positionMs in 303_500..306_000)
        }
    }

    @Test
    fun `a book a restore puts on after the file of another book was taken out stays at its kept place until it is heard`() = runTest {
        // Music played before the book there, so none of its songs has the uid of the file taken out.
        val backup = QueueBook().play(listOf(music.ref), 0, QueueSource(SourceKind.FOLDER, "music", "Harbour Glass"), now = 1).book.play(parts.map(Song::ref), 2, bookSource(book), now = 2).book
        for (crossfade in listOf(0, 6)) {
            val run = Wired(this, InMemory(BookState().withPlace(book, BookPlace(1, 300_000), now = 1)), listOf(orchard), positionMs = 300_000, crossfade = crossfade, book = single)
            run.engine.setPlayWhenReady(true)
            run.rig.run(5_000)
            run.engine.setPlayWhenReady(false)
            run.rig.run(100)
            run.core.change { queues -> queues.current!!.let { queues.remove(it.id, it.items[0].uid)!!.book } }
            run.rig.run(100)
            assertEquals("crossfade $crossfade", emptyList<Long>(), run.engine.loaded)
            run.core.change { RestorePlan.mergeQueues(it, backup) }
            run.rig.run(100)
            assertEquals("crossfade $crossfade", Triple(2, 0L, false), run.stands)
            run.close()
            assertEquals("crossfade $crossfade", BookPlace(1, 300_000), run.store.state.value.placeOf(book))
        }
    }

    @Test
    fun `the part left by Next is kept where it was last heard, the one picked only when the player falls silent to load it`() = runTest {
        for ((crossfade, now) in listOf(0 to 1, 6 to 2)) {
            val run = Wired(this, InMemory(), index = 1, positionMs = 300_000, crossfade = crossfade)
            val kept = mutableListOf<BookPlace>()
            backgroundScope.launch(Dispatchers.Unconfined) { run.store.state.collect { kept += it.placeOf(book) } }
            run.engine.setPlayWhenReady(true)
            run.rig.run(5_000)
            run.engine.seek(2, 0)
            run.rig.run(100)
            run.kill()
            assertEquals("crossfade $crossfade", 2, run.engine.index)
            assertTrue("crossfade $crossfade: $kept", kept.any { it.partIndex == 1 && it.positionMs in 303_000..305_500 })
            assertEquals("crossfade $crossfade: $kept", now, kept.last().partIndex)
        }
    }

    @Test
    fun `a part heard as music is kept once its folder is a book again, one before the library is read is not`() = runTest {
        for (crossfade in listOf(0, 6)) for ((read, positions) in listOf(asMusic to 3_500L..6_000L, null to 0L..0L)) for (tapped in listOf(false, true)) {
            val run = Wired(this, InMemory(), positionMs = 595_000, crossfade = crossfade)
            run.engine.setPlayWhenReady(true)
            run.rig.run(1_000)
            run.known = read
            run.rig.run(9_000)
            assertEquals("crossfade $crossfade", 1, run.engine.index)
            run.engine.setPlayWhenReady(false)
            run.rig.run(100)
            run.known = library
            run.rig.run(100)
            if (tapped) {
                run.core.change { it.play(listOf(music.ref), 0, QueueSource(SourceKind.FOLDER, "music", "Harbour Glass"), run.core.now()).book }
                run.rig.run(100)
            } else run.close()
            val place = run.store.state.value.placeOf(book)
            assertTrue("crossfade $crossfade, read: ${read != null}, music tapped: $tapped, kept $place", place.partIndex == 1 && place.positionMs in positions)
        }
    }

    @Test
    fun `a part heard to its end as music, the sleep timer stopping there, leaves the book at the next one once its folder is a book again`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val run = Wired(this, InMemory(BookState().withPlace(book, BookPlace(0, 300_000), now = 1)), positionMs = 595_000, crossfade = crossfade, known = asMusic)
            run.timer.value = sleepAfter(1)
            run.engine.setPlayWhenReady(true)
            run.rig.run(10_000)
            assertEquals("crossfade $crossfade", Triple(1, 0L, false), run.stands)
            run.known = library
            run.rig.run(100)
            run.close()
            assertEquals("crossfade $crossfade", BookPlace(1, 0), run.store.state.value.placeOf(book))
        }
    }

    @Test
    fun `a part that came by itself before books json and its marks are read leaves the kept place`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val storage = InMemory(BookState().withPlace(book, BookPlace(0, 595_000), now = 1), fails = true)
            val run = Wired(this, storage, positionMs = 595_000, crossfade = crossfade, known = asMusic)
            run.engine.setPlayWhenReady(true)
            run.rig.run(10_000)
            assertEquals("crossfade $crossfade", 1, run.engine.index)
            run.engine.setPlayWhenReady(false)
            storage.fails = false
            run.rig.run(31_000)
            assertTrue("crossfade $crossfade", run.store.readable)
            run.known = library
            run.rig.run(100)
            run.close()
            assertEquals("crossfade $crossfade", BookPlace(0, 595_000), run.store.state.value.placeOf(book))
        }
    }

    @Test
    fun `a sleep timer that ends with a song of the book's queue leaves the book where it was, paused`() = runTest {
        for (crossfade in listOf(0, 6)) {
            for (songs in listOf(between, parts + music)) {
                val run = songTapped(songs, crossfade)
                run.timer.value = sleepAfter(1)
                run.rig.run(25_000)
                run.standsIn("crossfade $crossfade, song ${songs.indexOf(music)}", 1, 305_000, plays = false)
            }
        }
    }

    @Test
    fun `a book marked in any part is at its start after KJB is killed too`() = runTest {
        for (crossfade in listOf(0, 6)) {
            for ((of, songs, part) in listOf(Triple(single, listOf(orchard), 0), Triple(book, parts, 0), Triple(book, parts, 1))) {
                for ((finished, plays) in listOf(true to false, true to true, false to false, false to true)) {
                    val run = Wired(this, InMemory(), songs, index = part, positionMs = 300_000, crossfade = crossfade, book = of)
                    val what = "crossfade $crossfade, ${of.title}, part $part, finished: $finished, plays: $plays"
                    run.engine.setPlayWhenReady(true)
                    run.rig.run(5_500)
                    run.engine.setPlayWhenReady(plays)
                    run.rig.run(100)
                    if (finished) run.store.markFinished(of) else run.store.startOver(of)
                    run.rig.run(100)
                    assertTrue("$what: ${run.stored}", run.stored.first == 0 && run.stored.second in 0L..100L)
                    run.rig.run(20_000)
                    assertTrue("$what: later ${run.stored}", run.stored.first == 0 && run.stored.second in 0L..if (plays && !finished) 20_100L else 0L)
                }
            }
        }
    }

    @Test
    fun `a book heard to its end stays finished, its first part taken out of the queue`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val run = Wired(this, InMemory(), parts.drop(1), index = 1, positionMs = 590_000, crossfade = crossfade)
            run.engine.setPlayWhenReady(true)
            run.rig.run(15_000)
            assertEquals("crossfade $crossfade", Triple(0, 0L, false), run.stands)
            assertTrue("crossfade $crossfade", run.store.state.value.entryOf(book)!!.finished)
            assertEquals("crossfade $crossfade", BookPlace(), run.store.state.value.placeOf(book))
        }
    }
}
