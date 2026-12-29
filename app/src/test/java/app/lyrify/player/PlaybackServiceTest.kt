package app.lyrify.player

import android.content.Context
import android.content.Intent
import android.media.AudioTrack
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.media3.common.Player
import androidx.media3.datasource.FileDataSource
import androidx.media3.session.MediaSession.ControllerInfo
import app.lyrify.Lyrify
import app.lyrify.audio.CrossfadeEngine
import app.lyrify.books.BookPlace
import app.lyrify.books.BooksGraph
import app.lyrify.books.bookSource
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.settings.Settings
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayEvents
import app.lyrify.stats.StatsGraph
import app.lyrify.suggestions.AUTOPLAY_SONGS
import app.lyrify.suggestions.SuggestionsGraph
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAudioTrack
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random

/** What the play counter and Remember my place are told by the real service, session and players, over made-up songs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [PlaybackServiceTest.Storage::class, PlaybackServiceTest.Track::class], instrumentedPackages = ["androidx.media3.datasource"])
class PlaybackServiceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val app: Context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val source = FakeLibrarySource()
    private val told = mutableListOf<PlayEvent>()
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var core: PlayerCore

    /** The session's player, as the notification, the lock screen and a car have it. */
    private val player: Player get() = checkNotNull(service.get().onGetSession(ControllerInfo.createTestOnlyControllerInfo(app.packageName, 0, 0, 0, 0, true, Bundle.EMPTY, true))).player

    /** The service with [songs] in its queue, paused on the first; what it tells the play counter goes to [told]. */
    private fun queued(vararg songs: Song) {
        source.result = SongsRead.Songs(songs.toList())
        LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope, io = Dispatchers.Main, compute = Dispatchers.Main))
        forget()
        core = PlayerGraph.core(app)
        waitFor("the queues") { core.ready.value }
        core.change { QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book }
        open(songs.size)
        val tracker = PlaybackService::class.java.getDeclaredField("tracker").apply { isAccessible = true }.get(service.get())
        PlayTracker::class.java.getDeclaredField("events").apply { isAccessible = true }.let { events ->
            val counter = events.get(tracker) as PlayEvents
            events.set(tracker, PlayEvents { told += it; counter.onEvent(it) })
        }
    }

    /** The service starts, on the queue of [songs] songs. */
    private fun open(songs: Int) {
        service = Robolectric.buildService(PlaybackService::class.java, Intent("android.media.browse.MediaBrowserService")).create().bind()
        waitFor("the queue on the session") { player.mediaItemCount == songs && player.playbackState == Player.STATE_READY }
    }

    /** The player's own graph and the books' are made again at their next use. */
    private fun forget() {
        listOf("connection", "core", "extras").forEach { PlayerGraph::class.java.getDeclaredField(it).apply { isAccessible = true }.set(PlayerGraph, null) }
        listOf("db", "store", "counter", "stats", "interactions", "share").forEach { StatsGraph::class.java.getDeclaredField(it).apply { isAccessible = true }.set(StatsGraph, null) }
        SuggestionsGraph::class.java.getDeclaredField("suggestions").apply { isAccessible = true }.set(SuggestionsGraph, null)
        listOf("store", "chapters").forEach { BooksGraph::class.java.getDeclaredField(it).apply { isAccessible = true }.set(BooksGraph, null) }
    }

    @After
    fun close() {
        if (::service.isInitialized) service.destroy()
        scope.cancel()
        LibraryGraph.putRepository(null)
        forget()
    }

    /** The plays that ended by themselves: each one's id and song. */
    private fun finished() = told.filterIsInstance<PlayEvent.Ended>().filter { it.how == PlayEnd.FINISHED }.map { it.playId to it.song.path }

    @Test
    fun `a queue of one song played twice is two plays`() = twice(crossfade = 0)

    @Test
    fun `a queue of one song played twice with Crossfade on is two plays`() = twice(crossfade = 5)

    private fun twice(crossfade: Int) {
        val lantern = silence("Paper Lantern")
        queued(lantern)
        service.get().playbackEngine.setCrossfade(crossfade)
        player.seekTo(5_000)
        pass(500)
        assertEquals("a seek inside the song playing is no play of its own", 1 to 0, told.count { it is PlayEvent.Seeked } to told.count { it is PlayEvent.Started })

        listOf("first", "second").forEachIndexed { times, name ->
            player.play()
            passUntil { finished().size == times + 1 && !player.playWhenReady }
            assertEquals("plays that finished after the $name", List(times + 1) { lantern.path }, finished().map { it.second })
        }
        val plays = finished().map { it.first }
        assertEquals("a play each", 2, plays.toSet().size)
        assertTrue("the second was heard", told.any { it is PlayEvent.Position && it.playId == plays[1] && it.playing })
        assertEquals("one jump, the seek", 1, told.count { it is PlayEvent.Seeked })
        assertEquals("waits at its start", 0L to false, player.currentPosition to player.playWhenReady)
    }

    @Test
    fun `a queue of two songs played to its end is a play of each, and the first waits to be another`() {
        val songs = listOf(silence("Paper Lantern", seconds = 3), silence("Tide Bell", seconds = 3))
        queued(*songs.toTypedArray())
        player.play()
        passUntil { finished().isNotEmpty() }
        assertEquals("finished first", songs.take(1).map { it.path }, finished().map { it.second })
        passUntil { finished().size == 2 && !player.playWhenReady }
        assertEquals(songs.map { it.path }, finished().map { it.second })
        assertEquals("started since the first", listOf(songs[1].path, songs[0].path), told.filterIsInstance<PlayEvent.Started>().map { it.song.path })
    }

    @Test
    fun `the queue's end is heard before the song it waits at starts, with Crossfade too`() {
        val songs = listOf(silence("Paper Lantern", seconds = 3), silence("Tide Bell", seconds = 3))
        queued(*songs.toTypedArray())
        val engine = service.get().playbackEngine
        val heard = mutableListOf<String>()
        engine.addListener(object : EngineListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                heard += "start ${engine.loaded.indexOf(uid)}"
            }

            override fun onEnded() {
                heard += "end"
            }
        })
        for (crossfade in listOf(0, 1)) {
            engine.setCrossfade(crossfade)
            heard.clear()
            player.play()
            passUntil { "end" in heard && !player.playWhenReady }
            pass(500)
            assertEquals("crossfade $crossfade", listOf("start 1", "end", "start 0"), heard)
        }
    }

    @Test
    fun `suggestions picked again as one song fades into the next leave the fade and its song alone, and the new one comes after it`() {
        val (lantern, bell, road, moon) = listOf("Paper Lantern", "Tide Bell", "Ember Road", "Copper Moon").map { silence(it, seconds = 12) }
        queued(lantern, bell, road, moon)
        core.change { book ->
            book.play(listOf(lantern.ref), 0, QueueSource(SourceKind.PLAYLIST, "trip", "Road trip"), now = 2).book
                .let { it.suggest(it.currentId!!, listOf(bell, road).map { song -> it.current!!.items.single().uid to song.ref }, Suggested.AUTOPLAY) }
        }
        val engine = service.get().playbackEngine
        engine.setCrossfade(5)
        fun fading() = CrossfadeEngine::class.java.getDeclaredField("tail").apply { isAccessible = true }.get(engine)
        waitFor("the three songs") { player.mediaItemCount == 3 }
        player.play()
        waitFor("the fade") { fading() != null }
        pass(500)
        val out = fading()
        assertEquals(bell.path, core.book.value.current!!.current!!.song.path)
        told.clear()
        val at = player.currentPosition
        core.upkeep { it.unsuggest(it.currentId!!, Suggested.AUTOPLAY, evenPlaced = false).suggest(it.currentId!!, listOf(it.current!!.current!!.uid to moon.ref), Suggested.AUTOPLAY) }
        pass(500)
        assertSame("the same song still goes out", out, fading())
        assertTrue("plays", player.isPlaying)
        assertTrue("from $at on to ${player.currentPosition}", player.currentPosition in at..at + 1_500)
        assertEquals("no song starts or ends, and no jump", 0, told.count { it !is PlayEvent.Position })
        assertEquals(listOf(lantern, bell, moon).map { it.path }, core.book.value.current!!.items.map { it.song.path })
        waitFor("the new one") { core.book.value.current!!.current!!.song.path == moon.path }
        assertEquals("the song before it was heard to its fade", listOf(bell.path), told.filterIsInstance<PlayEvent.Ended>().filter { it.how == PlayEnd.FINISHED }.map { it.song.path })
    }

    @Test
    fun `a book left for a song of its queue is there again once that song ends, the service made anew meanwhile`() {
        val orchard = silence("Quiet Orchard").let { it.copy(ref = SongRef("/storage/emulated/0/Audiobooks/Quiet Orchard.wav", null), folder = "Audiobooks") }
        val lantern = silence("Paper Lantern", seconds = 3)
        queued(orchard, lantern)
        val store = BooksGraph.store(app)
        waitFor("the books") { store.readable }
        val book = Library.of(listOf(orchard, lantern), Settings()).books.single()
        store.change { it.withPlace(book, BookPlace(0, 8_000), now = 1) }
        core.change { queues -> queues.play(listOf(orchard.ref, lantern.ref), 1, bookSource(book), now = 2).book.let { it.jump(it.currentId!!, 1, now = 2).book } }
        waitFor("the song") { player.currentMediaItemIndex == 1 }
        service.destroy()
        open(songs = 2)
        assertEquals("the song", 1, player.currentMediaItemIndex)
        player.play()
        waitFor("the song's end") { player.currentMediaItemIndex == 0 && !player.playWhenReady }
        pass(500)
        assertEquals(8_000L, player.currentPosition)
        assertEquals(BookPlace(0, 8_000) to false, store.state.value.let { it.placeOf(book) to it.entryOf(book)!!.finished })
    }

    @Test
    fun `a paused song whose file moves stays where it is and says no Resumed at`() = moves(playing = false, crossfade = 0)

    @Test
    fun `a playing song whose file moves goes on where it was and says no Resumed at`() = moves(playing = true, crossfade = 0)

    @Test
    fun `a playing song whose file moves with Crossfade on goes on where it was and says no Resumed at`() = moves(playing = true, crossfade = 5)

    private fun moves(playing: Boolean, crossfade: Int) {
        // Long enough for Remember my place, as the library says it.
        val talk = silence("Night Ferry Talk", seconds = 600, id = 101).copy(durationMs = 700_000)
        queued(talk)
        val engine = service.get().playbackEngine
        engine.setCrossfade(crossfade)
        val extras = PlayerGraph.extras(app)
        waitFor("song state") { extras.readable }
        player.seekTo(AT_MS)
        pass(500)
        if (playing) {
            player.play()
            waitFor("the music") { player.isPlaying }
        }
        // Where it was left another day.
        extras.change { it.withPlace(talk.ref, LEFT_MS) }
        val said = mutableListOf<ExtrasSaid>()
        scope.launch(Dispatchers.Unconfined) { extras.said.collect { said += it } }
        told.clear()
        val before = player.currentPosition

        val moved = talk.copy(ref = SongRef("/storage/emulated/0/Archive/Night Ferry Talk.wav", 101))
        source.result = SongsRead.Songs(listOf(moved))
        source.stampNow = "v1:2"
        LibraryGraph.repository(app).refresh()
        waitFor("the moved file on the player") { engine.items.single().localConfiguration?.uri?.path == moved.path }
        pass(500)

        assertEquals("said", emptyList<ExtrasSaid>(), said)
        assertTrue("from $before to ${player.currentPosition}", player.currentPosition in before until LEFT_MS)
        assertEquals("jumps the play counter heard of", 0, told.count { it is PlayEvent.Seeked })
        assertTrue("places it heard of: $told", told.filterIsInstance<PlayEvent.Position>().all { it.positionMs >= before })
        assertEquals("a place kept for it", setOf(moved.path), extras.state.value.places.keys)
        if (!playing) assertEquals("the place kept", LEFT_MS, extras.state.value.places[moved.path])
    }

    // KJB started anew on the queue it was left on, which comes before the library

    private val read = CountDownLatch(1)

    /** 40 more songs on the phone, each by an artist of its own: what suggestions pick from. */
    private val others = (0 until 40).map { n -> song("Music/Wide $n/Song $n.mp3", title = "Wide $n", artist = "Wide $n", album = "Wide $n", genre = "Genre ${n % 3}", id = 1_000L + n) }
    private val queue get() = core.book.value.current!!

    /** The songs suggestions put after the one playing. */
    private val suggested get() = queue.items.drop(queue.index + 1).mapNotNull { it.suggested }

    /** The service starts on [book], KJB's queues as they were left, with [songs] and the [others] on the phone: the library is read only once it [comes]. */
    private fun leftOn(vararg songs: Song, book: QueueBook) {
        source.result = SongsRead.Songs(songs.toList() + others)
        val late = object : LibrarySource by source {
            override fun read(): SongsRead {
                read.await(60, TimeUnit.SECONDS)
                return source.read()
            }
        }
        LibraryGraph.putRepository(LibraryRepository(late, flowOf(Settings()), scope))
        forget()
        core = PlayerGraph.core(app)
        waitFor("the queues") { core.ready.value }
        core.change { book }
        service = Robolectric.buildService(PlaybackService::class.java, Intent("android.media.browse.MediaBrowserService")).create().bind()
        pass(1_000)
        assertEquals("set-up: no library yet", 0, player.mediaItemCount)
    }

    private fun comes() {
        read.countDown()
        waitFor("the queue on the session") { player.mediaItemCount == queue.items.size && player.playbackState == Player.STATE_READY }
        pass(2_000)
    }

    private fun lastOf(vararg songs: Song, kind: SourceKind = SourceKind.PLAYLIST) = QueueBook().play(songs.map { it.ref }, songs.lastIndex, QueueSource(kind, "trip", "Road trip"), now = 1).book

    private fun playsOn() {
        player.play()
        waitFor("the music") { player.isPlaying }
        passSlowly()
    }

    /** 3 s on the phone, and half as long by the computer's clock: a pick that is slow to come is there too. */
    private fun passSlowly() = repeat(100) { pass(30) }

    /** How many answers suggestions gave from here on, none to add among them. */
    private fun answers(): AtomicInteger {
        val answers = AtomicInteger()
        val counted = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Dispatchers.Default.dispatch(context) {
                block.run()
                answers.incrementAndGet()
            }
        }
        val suggestions = SuggestionsGraph.suggestions(app)
        suggestions.javaClass.getDeclaredField("compute").apply { isAccessible = true }.set(suggestions, counted)
        return answers
    }

    /** The suggestions that came after the song playing, while it still played. */
    private fun fed(): List<Suggested> {
        val song = queue.current
        passUntil { suggested.isNotEmpty() || queue.current != song }
        return if (queue.current == song) suggested else emptyList()
    }

    /** How many times suggestions were picked from here on: each picking asks for the zone right before it draws, and with [held] waits there. */
    private fun pickings(held: CountDownLatch = CountDownLatch(0)): AtomicInteger {
        val picking = AtomicBoolean(false)
        val pickings = AtomicInteger()
        val own = Random(7)
        val zone: () -> ZoneId = {
            picking.set(true)
            held.await(60, TimeUnit.SECONDS)
            ZoneId.systemDefault()
        }
        val drawn = object : Random() {
            override fun nextBits(bitCount: Int): Int {
                if (picking.getAndSet(false)) pickings.incrementAndGet()
                return own.nextBits(bitCount)
            }
        }
        val suggestions = SuggestionsGraph.suggestions(app)
        mapOf("zone" to zone, "random" to drawn).forEach { (name, value) -> suggestions.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(suggestions, value) }
        return pickings
    }

    @Test
    fun `a queue left on its last song has Autoplay's songs once it plays, and no more after a pause or as the library is read again`() {
        val (bell, lantern) = listOf(silence("Tide Bell", 60), silence("Paper Lantern", 60))
        leftOn(bell, lantern, book = lastOf(bell, lantern))
        comes()
        assertEquals("nothing till it plays", emptyList<Suggested>(), suggested)
        val pickings = pickings()
        player.play()
        assertEquals("as it plays", List(AUTOPLAY_SONGS) { Suggested.AUTOPLAY }, fed())
        val came = queue.items
        player.pause()
        pass(1_000)
        playsOn()
        source.stampNow = "v1:2"
        source.result = SongsRead.Songs(listOf(bell, lantern.copy(title = "Paper Lanterns")) + others)
        LibraryGraph.repository(app).refresh()
        waitFor("the library again") { player.currentMediaItem?.mediaMetadata?.title == "Paper Lanterns" }
        pass(3_000)
        assertEquals(came, queue.items)
        assertEquals("picked once", 1, pickings.get())
    }

    @Test
    fun `Play on a headset after KJB was closed has Autoplay's songs come after the queue's last one`() {
        val (bell, lantern) = listOf(silence("Tide Bell", 60), silence("Paper Lantern", 60))
        leftOn(bell, lantern, book = lastOf(bell, lantern))
        // As Media3's receiver and Start when connected send it.
        val press = Intent(Intent.ACTION_MEDIA_BUTTON).setClass(app, PlaybackService::class.java).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        service.get().onStartCommand(press, 0, 1)
        pass(1_000)
        read.countDown()
        waitFor("the music") { player.isPlaying }
        assertEquals(lantern.path, queue.current!!.song.path)
        assertEquals(List(AUTOPLAY_SONGS) { Suggested.AUTOPLAY }, fed())
    }

    @Test
    fun `a queue left on Smart shuffle has suggestions among its songs once it plays`() {
        val songs = (0 until 12).map { silence("Ember Road $it", 60) }
        leftOn(*songs.toTypedArray(), book = QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.PLAYLIST, "trip", "Road trip"), now = 1).book.cycleShuffle(Random(7)).cycleShuffle(Random(7)))
        assertEquals("set-up", ShuffleStep.SMART, queue.shuffleStep)
        comes()
        assertEquals("nothing till it plays", emptyList<Suggested>(), suggested)
        player.play()
        assertEquals(setOf(Suggested.SMART_SHUFFLE), fed().toSet())
    }

    @Test
    fun `Autoplay turned off before the first play adds nothing`() {
        val (bell, lantern) = listOf(silence("Tide Bell", 60), silence("Paper Lantern", 60))
        leftOn(bell, lantern, book = lastOf(bell, lantern))
        comes()
        val answers = answers()
        try {
            autoplay(on = false)
            // Those that came and went again count too.
            var most = 0
            scope.launch(Dispatchers.Unconfined) { core.book.collect { most = maxOf(most, suggested.size) } }
            player.play()
            waitFor("suggestions' answer") { answers.get() > 0 }
            playsOn()
            assertEquals(0, most)
        } finally {
            autoplay(on = true)
        }
    }

    /** Autoplay in Settings, as the service has heard of it. */
    private fun autoplay(on: Boolean) {
        val set = scope.launch(Dispatchers.IO) { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = on)) } }
        waitFor("the settings") { set.isCompleted }
        pass(500)
    }

    @Test
    fun `an audiobook's queue left on its last part gets no songs as it plays`() {
        val (one, two) = listOf(silence("Quiet Orchard 1", 60), silence("Quiet Orchard 2", 60))
        leftOn(one, two, book = lastOf(one, two, kind = SourceKind.BOOK))
        comes()
        val answers = answers()
        player.play()
        waitFor("suggestions' answer") { answers.get() > 0 }
        assertEquals("answered while the song left on plays", two.path, queue.current!!.song.path)
        playsOn()
        assertEquals(listOf(one.path, two.path), queue.items.map { it.song.path })
    }

    @Test
    fun `the queue the person changed before the first play is the one Autoplay looks at`() {
        val songs = listOf(silence("Tide Bell", 60), silence("Ember Road", 60), silence("Paper Lantern", 60))
        leftOn(*songs.toTypedArray(), book = lastOf(*songs.toTypedArray()))
        comes()
        val answers = answers()
        // The last song up to the front: the same song and as many, but two are still to come.
        core.change { it.move(it.currentId!!, 2, 0) }
        pass(500)
        player.play()
        waitFor("suggestions' answer") { answers.get() > 0 }
        assertEquals("answered while the song left on plays", songs[2].path, queue.current!!.song.path)
        playsOn()
        assertEquals(listOf(2, 0, 1).map { songs[it].path }, queue.items.map { it.song.path })
    }

    @Test
    fun `another list tapped at its last song before the first play has its songs picked once`() {
        val (bell, lantern) = listOf(silence("Tide Bell", 60), silence("Paper Lantern", 60))
        leftOn(bell, lantern, book = lastOf(bell, lantern))
        comes()
        val pickings = pickings()
        core.change { it.play(listOf(lantern.ref, bell.ref), 1, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), now = 2).book }
        player.play()
        waitFor("Autoplay's songs") { suggested.size == AUTOPLAY_SONGS }
        waitFor("the music") { player.isPlaying }
        pass(3_000)
        assertEquals("walk", queue.source.key)
        assertEquals(AUTOPLAY_SONGS to 1, suggested.size to pickings.get())
    }

    @Test
    fun `a last song that ends before Autoplay's songs are picked leaves the queue waiting at its first, left on it or tapped`() {
        val (bell, lantern) = listOf(silence("Tide Bell", 60), silence("Paper Lantern", 1))
        assertEquals(List(2) { Triple(bell.path, false, emptyList<Suggested>()) }, endsFirst(bell, lantern))
    }

    @Test
    fun `a queue of one song that ends before Autoplay's songs are picked gets them and waits, left on it or tapped`() {
        val lantern = silence("Paper Lantern", 1)
        assertEquals(List(2) { Triple(lantern.path, false, List(AUTOPLAY_SONGS) { Suggested.AUTOPLAY }) }, endsFirst(lantern))
    }

    /** The queue of [songs] played from its last one, which ends as its suggestions are picked: left on it by an earlier run, then tapped. The song it is at, whether it plays, and the suggestions to come. */
    private fun endsFirst(vararg songs: Song): List<Triple<String, Boolean, List<Suggested>>> {
        leftOn(*songs, book = lastOf(*songs))
        comes()
        var ended = false
        service.get().playbackEngine.addListener(object : EngineListener {
            override fun onEnded() {
                ended = true
            }
        })
        return listOf("left on it", "tapped").map { how ->
            ended = false
            val held = CountDownLatch(1)
            pickings(held)
            if (how == "tapped") core.change { it.play(songs.map { song -> song.ref }, songs.lastIndex, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), now = 2).book }
            player.play()
            waitFor("$how: its end") { ended && !player.playWhenReady }
            held.countDown()
            if (songs.size == 1) passUntil { suggested.isNotEmpty() }
            passSlowly()
            Triple(queue.current!!.song.path, player.playWhenReady, suggested)
        }
    }

    @Test
    fun `Next before the first play goes from the queue's last song to its first, paused, and nothing is added`() {
        val (bell, lantern) = listOf(silence("Tide Bell", 60), silence("Paper Lantern", 60))
        leftOn(bell, lantern, book = lastOf(bell, lantern))
        comes()
        val answers = answers()
        player.seekToNext()
        waitFor("suggestions' answer") { answers.get() > 0 }
        passSlowly()
        assertEquals(bell.path to false, queue.current!!.song.path to player.playWhenReady)
        playsOn()
        assertEquals(listOf(bell.path, lantern.path), queue.items.map { it.song.path })
    }

    /** A made-up song, a file of [seconds] of silence. */
    private fun silence(title: String, seconds: Int = 20, id: Long? = null): Song {
        val data = seconds * 16_000
        val file = folder.newFile("$title.wav")
        file.writeBytes(
            ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(data).array(),
        )
        Storage.files = folder.root
        return song("Music/$title.wav", durationMs = seconds * 1_000L).copy(ref = SongRef("/storage/emulated/0/Music/$title.wav", id))
    }

    /** [ms] go by on the phone, and what other threads bring to the main one lands. */
    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        repeat(3) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** Until [done], 30 s at most: what is not by then, the test's own assertion says. */
    private fun passUntil(done: () -> Boolean) {
        val until = System.nanoTime() + 30_000_000_000
        while (!done() && System.nanoTime() < until) pass(100)
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        passUntil(done)
        val stands = if (::service.isInitialized) player.run { "state $playbackState, play $playWhenReady, held back by $playbackSuppressionReason, at $currentPosition, read to $bufferedPosition, loading $isLoading, error ${playerError?.errorCodeName}" } else "no service yet"
        assertTrue("waited 30 s for $what: $stands", done())
    }

    /** The phone's storage, which a computer has none of: ExoPlayer reads a song there from [files], by its name. */
    @Implements(FileDataSource::class)
    class Storage {
        companion object {
            lateinit var files: File

            @JvmStatic
            @Implementation
            fun openLocalFile(uri: Uri) = RandomAccessFile(File(files, uri.lastPathSegment!!), "r")
        }
    }

    /**
     * The phone's audio track, played by the phone's clock. Robolectric's own counts sound as played once it is written: with
     * a song read only after Play, the player is at once at the end of what was read and stands there, Media3's alone too.
     */
    @Implements(AudioTrack::class)
    class Track : ShadowAudioTrack() {
        @RealObject
        lateinit var track: AudioTrack
        private var written = 0L
        private var played = 0L
        private var since = 0L
        private var playing = false

        @Implementation
        @Synchronized
        override fun getPlaybackHeadPosition(): Int {
            val now = SystemClock.elapsedRealtime()
            if (playing) played = minOf(written, played + (now - since) * track.sampleRate / 1_000)
            since = now
            return played.toInt()
        }

        @Implementation
        @Synchronized
        override fun native_write_native_bytes(audioData: ByteBuffer, positionInBytes: Int, sizeInBytes: Int, format: Int, blocking: Boolean): Int {
            val frame = track.format.frameSizeInBytes
            val taken = minOf((sizeInBytes / frame).toLong(), track.bufferSizeInFrames - (written - getPlaybackHeadPosition())).coerceAtLeast(0)
            written += taken
            return super.native_write_native_bytes(audioData, positionInBytes, (taken * frame).toInt(), format, blocking)
        }

        @Implementation
        @Synchronized
        override fun play() {
            getPlaybackHeadPosition()
            playing = true
            super.play()
        }

        @Implementation
        @Synchronized
        fun pause() {
            getPlaybackHeadPosition()
            playing = false
            Shadow.directlyOn<Any?, AudioTrack>(track, AudioTrack::class.java, "pause")
        }

        @Implementation
        @Synchronized
        override fun flush() {
            written = 0
            played = 0
            super.flush()
        }
    }

    private companion object {
        /** Where the song is as its file moves, and where Remember my place has it from another day. */
        const val AT_MS = 30_000L
        const val LEFT_MS = 400_000L
    }
}
