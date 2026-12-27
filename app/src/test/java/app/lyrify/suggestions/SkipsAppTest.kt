package app.lyrify.suggestions

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.player.SourceKind
import app.lyrify.settings.Settings
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import app.lyrify.stats.StatsGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A skip on its way through the app's own objects: the play counter, plays.db and the app's Suggestions. Made-up names only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SkipsAppTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val day = DAY_MS.toLong()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val songs = listOf("Copper Sky", "Harbour Glass", "Ember Road", "Paper Lantern").mapIndexed { n, title ->
        song("Music/Made up/$title.mp3", title = title, artist = "Artist $n", album = "Album $n", genre = "Indie folk", id = n + 1L)
    }

    /** [work] off the main thread, whose looper runs on meanwhile. */
    private fun <T> done(work: suspend () -> T): T {
        val result = scope.async { work() }
        val end = System.nanoTime() + 30_000_000_000
        while (!result.isCompleted && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        check(result.isCompleted) { "nothing within 30 s" }
        return runBlocking { result.await() }
    }

    private fun until(what: String, met: suspend () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000
        while (!done(met)) check(System.nanoTime() < end) { "$what: not within 30 s" }
    }

    /** The app's objects made again for this test, then put back: an earlier test's hold its own library and plays. */
    private fun afresh(check: () -> Unit) {
        val held = (listOf("db", "store", "counter", "stats", "interactions", "share").map { StatsGraph to it } + (SuggestionsGraph to "suggestions"))
            .map { (owner, name) -> owner to owner.javaClass.getDeclaredField(name).apply { isAccessible = true } }
        val before = held.map { (owner, field) -> field.get(owner) }
        held.forEach { (owner, field) -> field.set(owner, null) }
        val library = LibraryGraph.putRepository(LibraryRepository(FakeLibrarySource(SongsRead.Songs(songs)), flowOf(Settings()), scope))
        try {
            check()
        } finally {
            LibraryGraph.putRepository(library)
            held.forEachIndexed { i, (owner, field) -> field.set(owner, before[i]) }
            scope.cancel()
        }
    }

    private fun skipped(id: Long, song: Song, at: Long) {
        val counter = StatsGraph.counter(app)
        counter.onEvent(PlayEvent.Started(id, song.ref, at, song.durationMs, PlayStart(StartedBy.NEXT, SourceKind.ALBUM, false, null)))
        counter.onEvent(PlayEvent.Position(id, song.ref, at, 0, playing = true))
        counter.onEvent(PlayEvent.Ended(id, song.ref, at + 5_000, 5_000, PlayEnd.NEXT))
    }

    @Test
    fun `a song skipped in the player two days ago rests, and one skipped before its rest was over is back`() = afresh {
        val now = System.currentTimeMillis()
        until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
        skipped(1, songs[2], now - Weights().skipRestMs - day)
        skipped(2, songs[1], now - 2 * day)
        until("two plays kept") { StatsGraph.log(app).all()?.count { it.end?.how == PlayEnd.NEXT } == 2 }

        val more = done { SuggestionsGraph.suggestions(app).moreLike(Seed.OfSong(songs[0]), Basis.entries.toSet()) }

        assertEquals(setOf(songs[2].path, songs[3].path), more.picks.map { it.song.path }.toSet())
    }
}
