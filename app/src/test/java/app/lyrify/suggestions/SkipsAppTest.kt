package app.lyrify.suggestions

import android.app.Application
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.test.core.app.ApplicationProvider
import app.lyrify.Lyrify
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.player.CampPart
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.settings.Settings
import app.lyrify.settings.SuggestionSettings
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A skip on its way through the app's own objects: the play counter, plays.db, the app's Suggestions, and its part of the
 * playback service with the queue. Made-up names only.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SkipsAppTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val day = DAY_MS.toLong()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 45 artists of 4 songs, the genre by artist, for the queue's tests. */
    private val wide = (0 until 45).flatMap { a ->
        (0 until 4).map { n -> song("Music/Wide $a/Song $n.mp3", title = "Wide $a $n", artist = "Wide $a", album = "Wide $a", genre = "Genre ${a % 3}", id = 1_000L + a * 4 + n) }
    }

    /** Song [n] of genre [genre], each by an artist of its own. */
    private fun wideSong(genre: Int, n: Int): Song = wide[(genre + 3 * n) * 4]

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
    private fun afresh(songs: List<Song> = this.songs, check: () -> Unit) {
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

    // The queue after a search

    private val core get() = PlayerGraph.core(app)
    private val queue get() = checkNotNull(core.book.value.current)
    private val waiting get() = queue.items.drop(queue.index + 1)
    private var clock = System.currentTimeMillis() - 10 * 60_000L
    private var playId = 100L

    /** The song playing and how far it is, until it is left. */
    private var playing: Pair<SongRef, Long>? = null

    /** The app's suggestions part over a queue whose last song plays, with Autoplay's 20 songs waiting. */
    private fun withAutoplay(check: () -> Unit) = afresh(wide) {
        val service = Robolectric.buildService(PlaybackService::class.java).get()
        val session = MediaLibrarySession.Builder(service, object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState(): State = State.Builder().build()
        }, object : MediaLibrarySession.Callback {}).setId("suggestions").build()
        val part = SuggestionsPart()
        try {
            until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
            until("the queues read") { core.ready.value }
            core.setRepeat(Repeat.OFF)
            core.change { QueueBook().play((10..12).map { wideSong(2, it).ref }, 2, QueueSource(SourceKind.PLAYLIST, "trip", "Road trip"), clock).book }
            part.start(service, session)
            until("Autoplay's songs") { waiting.size == AUTOPLAY_SONGS }
            check()
        } finally {
            part.stop()
            session.release()
            core.setRepeat(Repeat.OFF)
            core.change { QueueBook() }
            done { Lyrify.settings(app).update { it.copy(suggestions = SuggestionSettings()) } }
        }
    }

    /** The song at [index] of the queue plays for [seconds], told as the player tells it: every 5 s, and [left] at its end. */
    private fun plays(index: Int, seconds: Int, left: Boolean = true) {
        core.change { it.jump(it.currentId!!, index, clock).book }
        val counter = StatsGraph.counter(app)
        playing?.let { (song, at) -> counter.onEvent(PlayEvent.Ended(playId, song, clock, at, PlayEnd.NEXT)) }
        val song = queue.current!!.song
        val id = ++playId
        counter.onEvent(PlayEvent.Started(id, song, clock, 200_000, PlayStart(StartedBy.NEXT, SourceKind.PLAYLIST, false, null)))
        (0..seconds step 5).forEach { counter.onEvent(PlayEvent.Position(id, song, clock + it * 1_000L, it * 1_000L, playing = true)) }
        clock += seconds * 1_000L
        if (left) counter.onEvent(PlayEvent.Ended(id, song, clock, seconds * 1_000L, PlayEnd.NEXT))
        playing = if (left) null else song to seconds * 1_000L
        until("${song.path} in the log") { StatsGraph.log(app).all()!!.any { it.song == song && it.heardMs >= seconds / 15 * 15_000L && (it.end != null) == left } }
    }

    /** Three songs Next is pressed on at once: the search. */
    private fun search() = repeat(3) { plays(queue.index + 1, 5) }

    /** Time for the part to do what it should not. */
    private fun settled() = repeat(100) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(5)
    }

    private fun genres(items: List<QueueItem>) = items.groupingBy { item -> wide.single { it.path == item.song.path }.genre }.eachCount()

    @Test
    fun `after a search the waiting suggestions are picked again 30 seconds into the song kept, the user's own songs stay`() = withAutoplay {
        search()
        val found = wideSong(1, 0).ref
        val own = wideSong(0, 14).ref
        core.change { it.addTo(it.currentId!!, listOf(own))!!.book.playNext(listOf(found), queue.source, clock)!!.book }
        val before = waiting.drop(1)
        assertEquals(own, before.last().song)
        plays(queue.index + 1, 25, left = false)
        settled()
        assertEquals("25 s in, nothing changes", before, waiting)
        // The same play goes on to 30 s.
        val counter = StatsGraph.counter(app)
        counter.onEvent(PlayEvent.Position(playId, found, clock + 5_000, 30_000, playing = true))
        until("picked again") { waiting.none { it.suggested != null && it in before } }
        assertEquals(found, queue.current!!.song)
        assertEquals("the user's own song stays, and the new ones come after it", before.last(), waiting.first())
        assertEquals(List(AUTOPLAY_SONGS) { Suggested.AUTOPLAY }, waiting.drop(1).map { it.suggested })
        assertTrue("${genres(waiting)}", genres(waiting.drop(1)).getValue("Genre 1") >= 15)
        // Once a search: the next song kept changes nothing.
        val after = waiting
        counter.onEvent(PlayEvent.Ended(playId, found, clock + 200_000, 200_000, PlayEnd.FINISHED))
        playing = null
        clock += 200_000
        plays(queue.index + 1, 45, left = false)
        settled()
        assertEquals(after.drop(1), waiting)
    }

    @Test
    fun `nothing waiting is taken out in a live Camp, with Keep this mood on, or when the found song is skipped too`() = withAutoplay {
        @Suppress("UNCHECKED_CAST")
        val live = CampPart::class.java.getDeclaredField("_liveCamp").apply { isAccessible = true }.get(null) as MutableStateFlow<String?>
        /** A search and a song kept to 45 s leave what waited after that song. */
        fun stays(said: String) {
            search()
            val before = waiting.drop(1)
            plays(queue.index + 1, 45, left = false)
            settled()
            assertEquals(said, before, waiting)
        }
        try {
            live.value = "made-up camp"
            stays("in a live Camp")
        } finally {
            live.value = null
        }
        core.change { it.moodOn() }
        stays("with Keep this mood on")
        core.change { it.moodOff() }
        search()
        val before = waiting.drop(1)
        plays(queue.index + 1, 20)
        settled()
        assertEquals("when the found song is skipped too", before, waiting)
        // The search goes on, and the next song kept ends it.
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.none { it in before } && waiting.size == AUTOPLAY_SONGS }
    }

    @Test
    fun `Autoplay off or Repeat on during a search, and the waiting songs leave once and none come back`() = withAutoplay {
        val found = queue.index + 4
        search()
        assertTrue(done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = false)) } })
        until("Autoplay's songs gone") { waiting.isEmpty() }
        core.change { it.playNext(listOf(wideSong(1, 0).ref), queue.source, clock)!!.book }
        assertEquals(found, queue.index + 1)
        plays(found, 45, left = false)
        settled()
        assertEquals("Autoplay off", emptyList<QueueItem>(), waiting)

        assertTrue(done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = true)) } })
        until("Autoplay's songs again") { waiting.size == AUTOPLAY_SONGS }
        search()
        core.setRepeat(Repeat.ALL)
        until("Autoplay's songs gone again") { waiting.isEmpty() }
        core.change { it.playNext(listOf(wideSong(1, 1).ref), queue.source, clock)!!.book }
        plays(queue.index + 1, 45, left = false)
        settled()
        assertEquals("Repeat on", emptyList<QueueItem>(), waiting)
    }
}
