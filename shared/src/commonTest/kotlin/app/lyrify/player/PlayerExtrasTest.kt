package app.lyrify.player

import androidx.datastore.core.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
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
        val reads = Reads(times = 1)
        val kept = SongState(usual = Speed(1.25f))
        val extras = PlayerExtras(object : SongStateStorage {
            override suspend fun load(): SongState = reads.of(kept)

            override suspend fun save(state: SongState): Boolean = true
        }, backgroundScope)
        advanceTimeBy(2_000)
        assertTrue(extras.readable)
        assertEquals(kept, extras.state.value)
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
}
