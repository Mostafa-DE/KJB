package app.lyrify.player

import androidx.datastore.core.IOException
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.song
import app.lyrify.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Song state and queues whose first read fails with DataStore's IOException, on the iPhone a class of its own. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerExtrasTest {
    /** Fails the first [times] reads. */
    private class Reads(private var times: Int) {
        fun <T> of(kept: T): T = if (times-- > 0) throw IOException("not started over") else kept
    }

    @Test
    fun `song state DataStore could not start over is read again by itself`() = runTest {
        // The second read comes at once, the third a second later: after the change.
        val reads = Reads(times = 2)
        val kept = SongState(usual = Speed(1.25f))
        var file = kept
        val extras = PlayerExtras(object : SongStateStorage {
            override suspend fun load(): SongState = reads.of(file)

            override suspend fun save(state: SongState): Boolean = true.also { file = state }
        }, backgroundScope)
        advanceTimeBy(500)
        assertFalse(extras.readable)
        extras.change { it.copy(usual = Speed(1.5f)) }
        assertEquals(kept, file)
        advanceTimeBy(2_000)
        assertTrue(extras.readable)
        assertEquals(kept.usual, extras.usualKept)
        assertEquals(SongState(usual = Speed(1.5f)), file)
    }

    @Test
    fun `queues DataStore could not start over are read again by themselves`() = runTest {
        // Past the tries of the first read ([app.lyrify.data.writeWithRetries]).
        val reads = Reads(times = 6)
        val core = PlayerCore(object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = reads.of(QueueBook() to Repeat.ALL)

            override suspend fun saveBook(book: QueueBook): Boolean = true

            override suspend fun savePlace(place: PlaybackPlace) = Unit
        }, backgroundScope, wall = { testScheduler.currentTime })
        advanceTimeBy(60_000)
        assertTrue(core.stored)
        assertEquals(Repeat.ALL, core.repeat.value)
    }

    @Test
    fun `a song moved and one gone while neither queues nor song state could be read are followed once they are`() = runTest {
        val (first, gone, last) = (1L..3L).map { song("Music/Night Ferry/Low Water $it.mp3", id = it) }
        val book = QueueBook().newQueue("Car", listOf(first, gone, last).map { it.ref }, QueueSource(SourceKind.PICKED, "picked", ""), now = 1)!!.book
        val kept = SongState(
            places = mapOf(first.path to 60_000L, gone.path to 5_000L), speeds = mapOf(first.path to Speed(1.5f)),
            ids = mapOf(first.path to 1L, gone.path to 2L),
        )
        var fails = true
        val core = PlayerCore(object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = if (fails) throw IOException("locked") else book to Repeat.OFF

            override suspend fun saveBook(book: QueueBook): Boolean = true

            override suspend fun savePlace(place: PlaybackPlace) = Unit
        }, backgroundScope, wall = { testScheduler.currentTime })
        val extras = PlayerExtras(object : SongStateStorage {
            override suspend fun load(): SongState = if (fails) throw IOException("locked") else kept

            override suspend fun save(state: SongState): Boolean = true
        }, backgroundScope)
        // The library is read, and does not change again.
        val moved = song("Music/Archive/Low Water 1.mp3", id = 1)
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(moved, last), Settings())))
        backgroundScope.launch { core.followLibrary(library) { null } }
        backgroundScope.launch { extras.followLibrary(library) }
        advanceTimeBy(10_000)
        assertEquals(QueueBook() to SongState(), core.book.value to extras.state.value)

        fails = false
        advanceTimeBy(31_000)
        assertEquals(mapOf(moved.path to 60_000L), extras.state.value.places)
        assertEquals(mapOf(moved.path to Speed(1.5f)), extras.state.value.speeds)
        // The queues' songs are looked up on threads of their own: a wait in real time, with an end.
        val followed = withContext(Dispatchers.Default) {
            withTimeoutOrNull(30_000) { core.book.first { queues -> queues.queues.single().items.map { it.song.path } == listOf(moved.path, last.path) } }
        }
        assertNotNull(followed, "the queue read late has ${core.book.value.queues.map { queue -> queue.items.map { it.song.path } }}")
    }
}
