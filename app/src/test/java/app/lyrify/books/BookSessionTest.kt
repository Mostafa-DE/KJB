package app.lyrify.books

import android.os.Looper
import androidx.media3.common.PlaybackException
import app.lyrify.audio.FadeRig
import app.lyrify.library.Library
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
import app.lyrify.player.QueueStorage
import app.lyrify.player.Repeat
import app.lyrify.player.SkipAmounts
import app.lyrify.player.parkAtEnd
import app.lyrify.player.savePlaces
import app.lyrify.player.skipAfterError
import app.lyrify.player.withPlace
import app.lyrify.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
     * [storage] over the real engine, wired as PlaybackService and BookPart wire them.
     */
    private inner class Wired(test: TestScope, storage: BookStorage, songs: List<Song> = parts, index: Int = 0, positionMs: Long = 0, crossfade: Int = 0, book: Book = this.book) {
        private var storedQueues = QueueBook().play(songs.map { it.ref }, index, bookSource(book), now = 1).book.place(index, positionMs)
        private var storedPlace: PlaybackPlace? = null

        /** The song and place the next start of KJB reads. */
        val stored: Pair<Int, Long> get() = withPlace(storedQueues, storedPlace).current!!.let { it.index to it.positionMs }
        val store = BookStore(storage, test.backgroundScope)
        val core = PlayerCore(object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = storedQueues to Repeat.OFF

            override suspend fun saveBook(book: QueueBook): Boolean = true.also { storedQueues = book }

            override suspend fun savePlace(place: PlaybackPlace) {
                storedPlace = place
            }
        }, test.backgroundScope, wall = { test.testScheduler.currentTime })
        val rig = FadeRig(test, crossfade, songs, bookSource(book), play = false)
        val engine = rig.engine

        init {
            val playing = MutableStateFlow(false)
            fun savePlace() = engine.loaded.getOrNull(engine.index)?.let { core.savePlace(it, engine.positionMs) }
            val driver = BookDriver(EngineExtras(engine), { playingBook(core.book.value.current, library, engine.loaded.getOrNull(engine.index)) }, store, { start -> core.upkeep { it.toPlace(start, library, core.now()).book } }, core::savePlace) { test.testScheduler.currentTime }
            // No song of a book's queue fades into the next (mayCrossfade).
            rig.mayFade = { _, _ -> false }
            engine.load(emptyList(), -1, 0)
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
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
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) = driver.songStarted(uid, lap, natural)

                override fun onPlayingChanged(playing: Boolean) = driver.playingChanged(playing)

                override fun onSeeked(fromMs: Long, toMs: Long) = driver.seeked(toMs)

                override fun onEnded() = driver.ended()
            })
            core.follow { engine.loaded.getOrNull(engine.index)?.let { PlayerAt(it, engine.positionMs) } }
            test.backgroundScope.launch(Dispatchers.Unconfined) { savePlaces(playing) { savePlace() } }
            test.backgroundScope.launch { driver.run() }
            val bridge = QueueBridge(engine)
            test.backgroundScope.launch(Dispatchers.Unconfined) { core.book.collect { queues -> bridge.sync(queues, library.resolver::find) } }
            shadowOf(Looper.getMainLooper()).idle()
            rig.run(0)
        }
    }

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

    /** Nothing kept yet, and what is kept stays in memory. */
    private class NoBooks : BookStorage {
        override suspend fun load(): BookState = BookState()

        override suspend fun save(state: BookState): Boolean = true
    }

    /** The engine's song and place, and whether it is to play. */
    private val Wired.stands: Triple<Int, Long, Boolean> get() = Triple(engine.index, engine.positionMs, engine.playWhenReady)

    @Test
    fun `a book marked finished between two looks of the driver waits at its start and stays finished until it is heard again`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val run = Wired(this, NoBooks(), index = 1, positionMs = 300_000, crossfade = crossfade)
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
                    val run = Wired(this, NoBooks(), parts.take(at) + music + parts.drop(at), index = at, crossfade = crossfade)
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
                    val run = Wired(this, NoBooks(), parts.take(1) + music + parts.drop(1), index = 1, crossfade = crossfade)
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
                    val run = Wired(this, NoBooks(), songs, index = at, positionMs = 300_000, crossfade = crossfade, book = of)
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

    @Test
    fun `a book marked in the part it stands in is at its start after KJB is killed too`() = runTest {
        for (crossfade in listOf(0, 6)) {
            for ((of, songs) in listOf(single to listOf(orchard), book to parts)) {
                for ((finished, plays) in listOf(true to false, true to true, false to false, false to true)) {
                    val run = Wired(this, NoBooks(), songs, positionMs = 300_000, crossfade = crossfade, book = of)
                    val what = "crossfade $crossfade, ${of.title}, finished: $finished, plays: $plays"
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
            val run = Wired(this, NoBooks(), parts.drop(1), index = 1, positionMs = 590_000, crossfade = crossfade)
            run.engine.setPlayWhenReady(true)
            run.rig.run(15_000)
            assertEquals("crossfade $crossfade", Triple(0, 0L, false), run.stands)
            assertTrue("crossfade $crossfade", run.store.state.value.entryOf(book)!!.finished)
            assertEquals("crossfade $crossfade", BookPlace(), run.store.state.value.placeOf(book))
        }
    }
}
