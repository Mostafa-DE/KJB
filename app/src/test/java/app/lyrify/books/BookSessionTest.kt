package app.lyrify.books

import android.os.Looper
import androidx.media3.common.PlaybackException
import app.lyrify.audio.FadeRig
import app.lyrify.library.Library
import app.lyrify.library.song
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

    /** The book playing from its start for 5 s, its place kept in [keptPart] at 5:00 and not read yet: [move], and where it is 36 s later, read meanwhile. */
    private fun TestScope.after(keptPart: Int, move: (LyrifyPlayer, FadeRig) -> Unit): BookPlace {
        var fails = true
        var kept = BookState().withPlace(book, BookPlace(keptPart, 300_000), now = 1)
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = if (fails) throw IOException("read failed") else kept

            override suspend fun save(state: BookState): Boolean = true.also { kept = state }
        }, backgroundScope)
        val core = PlayerCore(object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = QueueBook().play(parts.map { it.ref }, 0, bookSource(book), now = 1).book to Repeat.OFF

            override suspend fun saveBook(book: QueueBook): Boolean = true

            override suspend fun savePlace(place: PlaybackPlace) = Unit
        }, backgroundScope, wall = { testScheduler.currentTime })
        val rig = FadeRig(this, crossfadeSeconds = 0, songs = parts, source = bookSource(book), before = { rig ->
            val engine = rig.engine
            val driver = BookDriver(engine, { playingBook(core.book.value.current, library, engine.loaded.getOrNull(engine.index)) }, store, { start -> core.upkeep { it.toPlace(start, library, core.now()).book } }) { testScheduler.currentTime }
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                    if (!lap) core.change { it.at(uid, core.now()) }
                }

                override fun onError(error: PlaybackException, next: Int) {
                    driver.failed()
                    skipAfterError(engine, next, failedInARow = 1)
                }
            })
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) = driver.songStarted(uid, lap, natural)

                override fun onPlayingChanged(playing: Boolean) = driver.playingChanged(playing)

                override fun onSeeked(fromMs: Long, toMs: Long) = driver.seeked(toMs)
            })
            backgroundScope.launch { driver.run() }
        })
        val engine = rig.engine
        val bridge = QueueBridge(engine)
        backgroundScope.launch(Dispatchers.Unconfined) { core.book.collect { queues -> bridge.sync(queues, library.resolver::find) } }
        val player = LyrifyPlayer(Looper.getMainLooper(), engine, core, { SkipAmounts(BOOK_SKIP_MS, BOOK_SKIP_MS) }, {}, beforeSeek = { to ->
            to?.let { playingBook(core.book.value.current, library, it) }?.let { store.chose(it.book) }
        })
        shadowOf(Looper.getMainLooper()).idle()
        rig.run(5_000)
        assertEquals("before the move", 0, engine.index)
        move(player, rig)
        shadowOf(Looper.getMainLooper()).idle()
        rig.run(5_000)
        fails = false
        rig.run(31_000)
        assertTrue("read", store.readable)
        val at = BookPlace(engine.index, engine.positionMs)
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
            val at = after(keptPart = 1) { player, _ -> player.seekTo(part, 0) }
            assertEquals(part, at.partIndex)
            assertTrue("at $at", at.positionMs in 30_000..37_000)
        }
    }

    @Test
    fun `30 s forward from the lock screen in the kept part before its place is read stays there`() = runTest {
        val at = after(keptPart = 0) { player, _ -> player.seekForward() }
        assertEquals(0, at.partIndex)
        assertTrue("at $at", at.positionMs in 65_000..72_000)
    }

    @Test
    fun `a part that cannot be played, skipped before the book's place is read, leaves the book to go to the kept place`() = runTest {
        val at = after(keptPart = 2) { _, rig -> rig.slots.single().fail() }
        assertEquals(2, at.partIndex)
        assertTrue("at $at", at.positionMs >= 300_000)
    }
}
