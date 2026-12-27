package app.lyrify.books

import android.os.Looper
import androidx.media3.common.PlaybackException
import app.lyrify.audio.FadeRig
import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.player.EngineExtras
import app.lyrify.player.EngineListener
import app.lyrify.player.LyrifyPlayer
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.PlayerCore
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueBridge
import app.lyrify.player.QueueStorage
import app.lyrify.player.Repeat
import app.lyrify.player.SkipAmounts
import app.lyrify.player.skipAfterError
import app.lyrify.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
    private val library = Library.of(parts, Settings())
    private val book = library.books.single()

    /** The book brought back at [queued], playing for 5 s, its place kept in [keptPart] at 5:00 and not read yet: [move], and where it is 36 s later, read meanwhile. */
    private fun TestScope.after(keptPart: Int, queued: BookPlace = BookPlace(), move: (LyrifyPlayer, FadeRig, PlayerCore) -> Unit): BookPlace {
        var fails = true
        var kept = BookState().withPlace(book, BookPlace(keptPart, 300_000), now = 1)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = if (fails) throw IOException("read failed") else kept

            override suspend fun save(state: BookState): Boolean = true.also { kept = state }
        }, backgroundScope)
        val core = PlayerCore(object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = QueueBook().play(parts.map { it.ref }, queued.partIndex, bookSource(book), now = 1).book.place(queued.partIndex, queued.positionMs) to Repeat.OFF

            override suspend fun saveBook(book: QueueBook): Boolean = true

            override suspend fun savePlace(place: PlaybackPlace) = Unit
        }, backgroundScope, wall = { testScheduler.currentTime })
        val rig = FadeRig(this, crossfadeSeconds = 0, songs = parts, source = bookSource(book), play = false)
        val engine = rig.engine
        val driver = BookDriver(EngineExtras(engine), { playingBook(core.book.value.current, library, engine.loaded.getOrNull(engine.index)) }, store, { start -> core.upkeep { it.toPlace(start, library, core.now()).book } }) { testScheduler.currentTime }
        engine.load(emptyList(), -1, 0)
        engine.addListener(object : EngineListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                if (!lap) core.change { it.at(uid, core.now()) }
            }

            override fun onError(error: PlaybackException, next: Int) {
                skipAfterError(engine, next, failedInARow = 1)
            }
        })
        engine.addListener(object : EngineListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) = driver.songStarted(uid, lap, natural)

            override fun onPlayingChanged(playing: Boolean) = driver.playingChanged(playing)

            override fun onSeeked(fromMs: Long, toMs: Long) = driver.seeked(toMs)
        })
        backgroundScope.launch { driver.run() }
        val bridge = QueueBridge(engine)
        backgroundScope.launch(Dispatchers.Unconfined) { core.book.collect { queues -> bridge.sync(queues, library.resolver::find) } }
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

    @Test
    fun `a book marked finished between two looks of the driver pauses the engine and stays finished until it is heard again`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val store = BookStore(object : BookStorage {
                override suspend fun load(): BookState = BookState()

                override suspend fun save(state: BookState): Boolean = true
            }, backgroundScope)
            val rig = FadeRig(this, crossfade, songs = parts, source = bookSource(book), play = false)
            val engine = rig.engine
            val driver = BookDriver(EngineExtras(engine), { PlayingBook(book, engine.index) }, store, goTo = {}) { testScheduler.currentTime }
            engine.addListener(object : EngineListener {
                override fun onPlayingChanged(playing: Boolean) = driver.playingChanged(playing)
            })
            backgroundScope.launch { driver.run() }
            engine.setPlayWhenReady(true)
            rig.run(8_500)
            store.markFinished(book)
            rig.run(20_000)
            assertFalse("crossfade $crossfade: it plays on", engine.isPlaying)
            assertTrue("crossfade $crossfade", store.state.value.entryOf(book)!!.finished)
            engine.setPlayWhenReady(true)
            rig.run(2_000)
            engine.setPlayWhenReady(false)
            rig.run(100)
            assertFalse("crossfade $crossfade: heard again", store.state.value.entryOf(book)!!.finished)
        }
    }
}
