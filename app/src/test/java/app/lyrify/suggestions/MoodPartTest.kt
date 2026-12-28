package app.lyrify.suggestions

import android.os.Looper
import androidx.annotation.OptIn
import androidx.datastore.core.DataStore
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.PlaylistsJson
import app.lyrify.library.PlaylistsRepository
import app.lyrify.library.PlaylistsState
import app.lyrify.library.playlistsStore
import app.lyrify.library.song
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.MoodOffer
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayLogStore
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlin.random.Random

/** Keep this mood's part of the playback service ([MoodPart]), started as the service starts it, on the app's queues. Made-up names only. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class MoodPartTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val putBack = mutableListOf<() -> Unit>()

    @After
    fun stop() {
        putBack.asReversed().forEach { it() }
        scope.cancel()
    }

    private val songs = (0 until 60).map { n ->
        song("Music/Artist ${n % 12}/Song $n.mp3", title = "Song $n", artist = "Artist ${n % 12}", album = "Album ${n % 12}", genre = "Genre ${n % 3}", id = n + 1L, addedAt = 1L)
    }

    /** What the impression log is told, each time it is. */
    private val told = mutableListOf<MoodOffer>()
    private val played = FakePlayLog(
        songs.take(30).mapIndexed { n, song ->
            LoggedPlay(song.ref, NOW - (n % 20 + 2) * DAY_MS.toLong(), song.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, song.durationMs))
        },
    )
    private val log = object : PlayLogStore by played {
        override suspend fun offer(offer: MoodOffer): Boolean {
            told += offer
            return played.offer(offer)
        }
    }
    private val defaults = object : SettingsStore {
        override val settings: Flow<Settings> = flowOf(Settings())

        override suspend fun update(change: (Settings) -> Settings): Boolean = false
    }

    /** [made] in place of [graph]'s own [name] until the test ends. */
    private fun put(graph: Any, name: String, made: Any) {
        val field = graph::class.java.getDeclaredField(name).apply { isAccessible = true }
        val before = field.get(graph)
        field.set(graph, made)
        putBack += { field.set(graph, before) }
    }

    private fun waitUntil(what: String, done: () -> Boolean) {
        repeat(2_000) {
            if (done()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(5)
        }
        assertTrue(what, done())
    }

    @Test
    fun `favourites read after a failed read are not told as just loved, and a heart made after that is`() {
        val file = File(folder.root, "playlists.json")
        file.writeText(PlaylistsJson.encode(PlaylistsState(favouriteSongs = songs.slice(40..42).map { it.ref })))
        val unreadable = mutableListOf<String>()
        val stored = playlistsStore(file, folder.newFolder("files"), scope, clock = { NOW }) {}
        var locked = true
        // How many states the part has taken in full. It reads on the main thread; the Huddle's files, which the first
        // player core of a JVM starts, read them too, on another.
        var taken = 0
        val counted = object : DataStore<PlaylistsState> by stored {
            override val data: Flow<PlaylistsState> = flow {
                if (locked) throw IOException("not permitted")
                stored.data.collect {
                    emit(it)
                    if (Looper.getMainLooper().isCurrentThread) taken++
                }
            }
        }
        val playlists = PlaylistsRepository(counted, clock = { NOW }, newId = { "id" }) { if (Looper.getMainLooper().isCurrentThread) unreadable += it }
        val library = Library.of(songs, Settings())
        val suggestions = Suggestions(log, { library }, { emptyMap() }, defaults, null, clock = { NOW }, compute = Dispatchers.Unconfined, random = Random(7))
        val keeper = MoodKeeper(suggestions, log, clock = { NOW }, random = Random(1))
        put(LibraryGraph, "playlists", playlists)
        put(MoodGraph, "keeper", keeper)

        val service = Robolectric.buildService(PlaybackService::class.java).get()
        val core = PlayerGraph.core(service)
        waitUntil("the queues are read") { core.ready.value }
        core.change { QueueBook().play(songs.slice(1..3).map { it.ref }, 0, QueueSource(SourceKind.PLAYLIST, "trip", "Road trip"), NOW).book.moodOn() }
        putBack += { core.change { it.moodOff() } }
        val player = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState(): State = State.Builder().build()
        }
        val session = MediaLibrarySession.Builder(service, player, object : MediaLibrarySession.Callback {}).setId("mood").build()
        putBack += { session.release() }
        val part = MoodPart()
        part.start(service, session)
        putBack += { part.stop() }

        waitUntil("the mood is kept and the playlists were tried") { told.size == 3 && unreadable.isNotEmpty() }
        assertEquals(listOf(null, null, null), told.map { it.outcome })

        locked = false
        waitUntil("the kept hearts are read") { taken == 1 }
        assertTrue(runBlocking { playlists.setSongs(listOf(songs[50].ref), favourite = true) })
        waitUntil("the new heart is read") { taken == 2 }
        // Each heart told picks the two songs after the next one again.
        waitUntil("the new heart is told") { told.count { it.outcome == "replaced" } >= 2 }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertEquals("songs picked again: 2 for the new heart, none for the 3 kept ones", 2, told.count { it.outcome == "replaced" })
    }

    private companion object {
        /** 22 November 2026, 09:00 UTC. */
        const val NOW: Long = 1_795_338_000_000L
    }
}
