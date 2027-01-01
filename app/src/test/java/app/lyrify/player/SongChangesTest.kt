package app.lyrify.player

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.SessionToken
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import app.lyrify.Lyrify
import app.lyrify.cast.FakeTv
import app.lyrify.cast.LOOPBACK
import app.lyrify.cast.ServedSongs
import app.lyrify.cast.SongServer
import app.lyrify.cast.TvDoing
import app.lyrify.cast.TvGraph
import app.lyrify.cast.TvParts
import app.lyrify.data.SharedWrites
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileFriends
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.PhoneFiles
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SongFiles
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryReader
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.tags.CoverVersions
import app.lyrify.ui.SongActions
import app.lyrify.widget.WidgetCommand
import app.lyrify.widget.WidgetHeart
import app.lyrify.widget.WidgetState
import app.lyrify.widget.Widgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowMediaSession
import org.robolectric.shadows.ShadowNotificationManager
import org.robolectric.shadows.StorageVolumeBuilder
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * What the phone's own process is handed of a loaded queue, as songs change on the phone and as a person plays: the real
 * service, session and library reader, over a made-up MediaStore. Each hand-over carries every song of a queue of 200 or
 * less, and of a longer one the 200 round the song playing. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [SongChangesTest.CountedSession::class, SongChangesTest.CountedNotifications::class, PlaybackServiceTest.Track::class])
class SongChangesTest {
    private val app: Context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val connection = PlayerGraph::class.java.getDeclaredField("connection").apply { isAccessible = true }
    private val coreOf = PlayerGraph::class.java.getDeclaredField("core").apply { isAccessible = true }
    private val graphScope = PlayerGraph::class.java.getDeclaredField("scope").apply { isAccessible = true }
    private val detailsOf by lazy { PlaybackService::class.java.getDeclaredField("details").apply { isAccessible = true } }
    private lateinit var repository: LibraryRepository
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var core: PlayerCore

    /** The service with the first [queued] songs of the phone in its queue, paused on the first, its start settled. */
    private fun queued(queued: Int = PHONE.size) {
        Media.songs = PHONE
        Media.generation = 1
        shadowOf(app.getSystemService(StorageManager::class.java)).addStorageVolume(
            StorageVolumeBuilder("primary", Environment.getExternalStorageDirectory(), "Phone", Process.myUserHandle(), Environment.MEDIA_MOUNTED).setIsPrimary(true).build(),
        )
        Robolectric.buildContentProvider(Media::class.java).create(MediaStore.AUTHORITY)
        readLibrary()
        connection.set(PlayerGraph, null)
        coreOf.set(PlayerGraph, null)
        core = PlayerGraph.core(app)
        waitFor("the queues") { core.ready.value }
        core.change { QueueBook().play(PHONE.entries.take(queued).map { (id, row) -> SongRef(row.path, id) }, 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book }
        service = started()
        waitFor("the queue on the session and its notification") { player.mediaItemCount >= minOf(queued, 200) && Sent.metadata.isNotEmpty() && Sent.notifications > 0 }
        settled()
        Media.reads = 0
    }

    /** The song read, its cover too, and the notification's own reposts done: what is counted from here on is new. */
    private fun settled() {
        repeat(20) { pass(1_000) }
        Sent.clear()
    }

    /** The library is read once [open] says so. */
    private fun readLibrary(open: StateFlow<Boolean> = MutableStateFlow(true)) {
        repository = LibraryRepository(LibraryReader(app, SharedWrites.ANYWHERE), open.filter { it }.map { Settings() }, scope, io = Dispatchers.Main, compute = Dispatchers.Main)
        LibraryGraph.putRepository(repository)
    }

    private fun started(): ServiceController<PlaybackService> =
        Robolectric.buildService(PlaybackService::class.java, Intent("android.media.browse.MediaBrowserService")).create().bind()

    /** The player the session shows its controllers. */
    private val player: Player get() = checkNotNull(service.get().onGetSession(ControllerInfo.createTestOnlyControllerInfo(app.packageName, 0, 0, 0, 0, true, Bundle.EMPTY, true))).player

    @After
    fun close() {
        if (::service.isInitialized) service.destroy()
        // The favourites outlive a test.
        runBlocking { LibraryGraph.favourites(app).setSongs(listOf(ref(1)), false) }
        scope.cancel()
        LibraryGraph.putRepository(null)
        connection.set(PlayerGraph, null)
        coreOf.set(PlayerGraph, null)
        // What follows the library for as long as the process lives would keep every test's library, queues and players.
        (graphScope.get(PlayerGraph) as CoroutineScope).coroutineContext.cancelChildren()
        shadowOf(Looper.getMainLooper()).idle()
        Sent.clear()
        Sent.queue = emptyList()
        Sent.longest = 0
        Sent.phone = null
        Sent.state = null
    }

    @Test
    fun `a queue of 200 songs is handed to the phone`() {
        queued(200)

        assertEquals(200, Sent.queue.size)
        assertEquals("Paper Lantern 200", Sent.queue.last().description.title)
    }

    @Test
    fun `of the whole phone queued the phone gets the 200 songs round the one playing`() {
        queued()
        assertEquals("the first songs", listOf(200, "Paper Lantern 1", "Paper Lantern 200"), onPhone())

        playAt(4_999)
        assertEquals("round song 5,000", listOf(200, "Paper Lantern 4950", "Paper Lantern 5149"), onPhone())
        playAt(7_499)
        assertEquals("round the last song", listOf(200, "Paper Lantern 7301", "Paper Lantern 7500"), onPhone())
        playAt(0)
        assertEquals("round the first song", listOf(200, "Paper Lantern 1", "Paper Lantern 200"), onPhone())
        assertEquals("queues handed over, one a jump", 3, Sent.queues)
        assertTrue("sent: ${Sent.queueBytes / 1_000} kB", Sent.queueBytes < 400_000)
    }

    @Test
    fun `a queue growing past 200 songs and back keeps the songs round the one playing on the phone`() {
        queued(200)
        val queue = core.book.value.currentId!!
        fun grown() = core.edit { book -> book.addTo(queue, listOf(ref(300)))!!.let { it.book to it.uids } }!!.also { pass(500) }
        val far = grown()
        assertEquals("a song added 200 songs on", listOf(200, "Paper Lantern 1", "Paper Lantern 200"), onPhone())
        core.change { it.removeUids(queue, far) }
        pass(500)
        assertEquals("queues handed over for a song the phone does not see", 0, Sent.queues)

        playAt(190)
        val near = grown()
        assertEquals("a song added near the one playing", listOf(200, "Paper Lantern 2", "Paper Lantern 300"), onPhone())
        core.change { it.removeUids(queue, near) }
        pass(500)
        assertEquals("200 songs again", listOf(200, "Paper Lantern 1", "Paper Lantern 200"), onPhone())
        assertEquals("queues handed over", 2, Sent.queues)
    }

    @Test
    fun `a tap on a song in the car's list plays that song, wherever in the whole phone's queue`() {
        queued()
        playAt(4_999)
        assertEquals("songs in the car's list", 200, Sent.queue.size)
        listOf(10, 199, 0, 60).forEach { place ->
            pass(2_000)
            val tapped = Sent.queue[place]
            tap { onSkipToQueueItem(tapped.queueId) }
            assertEquals("the song tapped, $place in the list", tapped.description.title, player.currentMediaItem?.mediaMetadata?.title)
            assertEquals("the song the car marks", tapped.description.title, marked())
        }
        assertEquals("songs in the longest queue handed over", 200, Sent.longest)
    }

    @Test
    fun `a tap on the list the car had before the queue moved on plays no wrong song, and two seconds later the song it names`() {
        queued()
        val old = Sent.queue[60]
        core.switch { it.jump(it.currentId!!, 4_999, 2) }
        pass(500)
        tap { onSkipToQueueItem(old.queueId) }
        assertEquals("the song after a tap on the old list", "Paper Lantern 5000", marked())
        tap { onSkipToNext() }
        assertEquals("Next", "Paper Lantern 5001", marked())

        pass(2_000)
        tap { onSkipToQueueItem(Sent.queue[60].queueId) }
        assertEquals("the song after a tap on the new one", "Paper Lantern 5010", marked())

        // Shuffle at the queue's first song: the first song shown stays, those after it are others.
        playAt(0)
        val sorted = Sent.queue[60]
        core.change { it.toggleShuffle(Random(9)) }
        pass(500)
        tap { onSkipToQueueItem(sorted.queueId) }
        assertEquals("the song after a tap on the list before Shuffle", "Paper Lantern 1", marked())
    }

    @Test
    fun `clearing the queue from outside KJB clears it whole, over 200 songs and under, just after it moved on too`() {
        queued()
        reachable()
        val connecting = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        waitFor("the controller") { connecting.isDone }
        val controller = connecting.get()
        core.switch { it.jump(it.currentId!!, 4_999, 2) }
        pass(500)
        controller.clearMediaItems()
        pass(500)
        assertEquals("songs left of 7,500", 0, core.book.value.current?.items.orEmpty().size)

        core.change { it.play((1L..40L).map(::ref), 0, QueueSource(SourceKind.ALBUM, "album", ""), now = 3).book }
        pass(2_500)
        controller.clearMediaItems()
        pass(500)
        assertEquals("songs left of 40", 0, core.book.value.current?.items.orEmpty().size)
        controller.release()
    }

    @Test
    fun `a tap on the list the car had before the queue was cleared and another long one played plays no wrong song`() {
        queued()
        val old = Sent.queue[60]
        core.change { it.removeUids(it.currentId!!, it.current!!.items.map { song -> song.uid }) }
        pass(100)
        assertEquals("songs loaded once cleared", 0, player.mediaItemCount)
        core.change { it.play(PHONE.keys.map(::ref), 5_049, QueueSource(SourceKind.SONGS, "songs", ""), now = 3).book }
        pass(500)
        assertEquals("the songs shown", listOf(200, "Paper Lantern 5000", "Paper Lantern 5199"), onPhone())
        tap { onSkipToQueueItem(old.queueId) }
        assertEquals("the song after a tap on the old list", "Paper Lantern 5050", marked())

        pass(2_000)
        tap { onSkipToQueueItem(Sent.queue[60].queueId) }
        assertEquals("the song after a tap on the new one", "Paper Lantern 5060", marked())
    }

    @Test
    fun `three hundred Nexts and eighty Previouses in the whole phone's queue hand the phone the queue three times`() {
        queued()
        playAt(4_999)
        Sent.clear()
        repeat(300) { step ->
            tap { onSkipToNext() }
            assertEquals("Next ${step + 1}", "Paper Lantern ${5_001 + step}", marked())
            assertTrue("songs left on both sides at Next ${step + 1}", Sent.state!!.activeQueueItemId in 25L..174L)
        }
        assertEquals("queues handed over by 300 Nexts", 2, Sent.queues)
        repeat(80) { step ->
            tap { onSkipToPrevious() }
            assertEquals("Previous ${step + 1}", "Paper Lantern ${5_299 - step}", marked())
            assertTrue("songs left on both sides at Previous ${step + 1}", Sent.state!!.activeQueueItemId in 25L..174L)
        }
        assertEquals("queues handed over by 80 Previouses more", 3, Sent.queues)
    }

    @Test
    fun `Next and Previous at the ends of the whole phone's queue go round it, not round the songs the car sees`() {
        queued()
        for (shuffled in listOf(false, true)) {
            if (shuffled) tap { onCustomAction(COMMAND_SHUFFLE, Bundle.EMPTY) }
            assertEquals(shuffled, core.book.value.current!!.shuffled)
            val uids = core.book.value.current!!.items.map { it.uid.toString() }
            for (repeat in Repeat.entries) {
                core.setRepeat(repeat)
                val case = "Repeat $repeat, shuffled $shuffled"
                playAt(7_499)
                assertEquals("$case: a song after the last", repeat == Repeat.ALL, player.hasNextMediaItem())
                assertTrue("$case: Next offered", Sent.state!!.actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L)
                tap { onSkipToNext() }
                assertEquals("$case: Next from the last", uids.first(), player.currentMediaItem!!.mediaId)
                assertEquals("$case: a song before the first", repeat == Repeat.ALL, player.hasPreviousMediaItem())
                tap { onSkipToPrevious() }
                assertEquals("$case: Previous from the first", if (repeat == Repeat.ALL) uids.last() else uids.first(), player.currentMediaItem!!.mediaId)
                playAt(3_000)
                assertTrue("$case: songs on both sides", player.hasNextMediaItem() && player.hasPreviousMediaItem())
                tap { onSkipToNext() }
                assertEquals("$case: Next", uids[3_001], player.currentMediaItem!!.mediaId)
                tap { onSkipToPrevious() }
                assertEquals("$case: Previous", uids[3_000], player.currentMediaItem!!.mediaId)
            }
        }
    }

    @Test
    fun `the whole phone's queue played to its end goes round with Repeat all, and waits at its first song without`() {
        queued()
        listOf(Repeat.ALL to true, Repeat.OFF to false).forEach { (repeat, goesOn) ->
            core.setRepeat(repeat)
            playAt(7_499)
            tap { onSeekTo(195_000) }
            tap { onPlay() }
            waitFor("$repeat: the first song") { player.currentMediaItem?.mediaMetadata?.title == "Paper Lantern 1" }
            pass(500)
            assertEquals("$repeat: plays on", goesOn, player.playWhenReady)
            assertEquals("$repeat", listOf(200, "Paper Lantern 1", "Paper Lantern 200"), onPhone())
            tap { onPause() }
        }
    }

    @Test
    fun `Shuffle on and off with the whole phone queued hand the phone the queue once each`() {
        queued()
        playAt(4_999)
        Sent.clear()
        tap { onCustomAction(COMMAND_SHUFFLE, Bundle.EMPTY) }
        assertEquals("the song playing, first now", "Paper Lantern 5000", Sent.queue.firstOrNull()?.description?.title)
        assertEquals("Paper Lantern 5000", marked())
        assertEquals("queues handed over by Shuffle on", 1, Sent.queues)

        tap { onCustomAction(COMMAND_SHUFFLE, Bundle.EMPTY) }
        assertEquals("Shuffle off", listOf(200, "Paper Lantern 4950", "Paper Lantern 5149"), onPhone())
        assertEquals("the song marked after Shuffle off", "Paper Lantern 5000", marked())
        assertEquals("queues handed over by both", 2, Sent.queues)
    }

    @Test
    fun `the queue changed round a paused song is one update for the phone and nothing for KJB's own parts`() = changedRound(playing = false, crossfade = 0)

    @Test
    fun `the queue changed round the song playing is no new song and no seek to KJB's own parts`() = changedRound(playing = true, crossfade = 0)

    @Test
    fun `the queue changed round the song playing with Crossfade on is no new song and no seek to KJB's own parts`() = changedRound(playing = true, crossfade = 5)

    /** What plays, history, friends, the Camp, the sleep timer and the place kept hear comes from the engine: [heard] has it all. */
    private fun changedRound(playing: Boolean, crossfade: Int) {
        queued(40)
        val engine = service.get().playbackEngine
        engine.setCrossfade(crossfade)
        playAt(9)
        waitFor("the song") { player.playbackState == Player.STATE_READY }
        settled()
        if (playing) {
            tap { onPlay() }
            waitFor("the music") { player.currentPosition > 0 }
        }
        val heard = mutableListOf<String>()
        engine.addListener(object : EngineListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                heard += "song $uid"
            }

            override fun onSeeked(fromMs: Long, toMs: Long) {
                heard += "seek"
            }

            override fun onEnded() {
                heard += "end"
            }
        })
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                heard += "the session's song"
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason != Player.DISCONTINUITY_REASON_INTERNAL) heard += "the session's jump $reason"
            }
        })
        val queue = core.book.value.currentId!!
        fun items() = core.book.value.current!!.items
        fun same(what: String, act: () -> Unit) {
            assertEquals("before $what: heard", emptyList<String>(), heard)
            // Far from the song's end: this seek is the test's own.
            if (playing) tap { onSeekTo(10_000) }
            heard.clear()
            Sent.clear()
            val before = player.currentPosition
            act()
            // Past both of the notification's reposts.
            repeat(if (playing) 1 else 14) { pass(500) }
            assertEquals("$what: heard", emptyList<String>(), heard)
            assertEquals("$what: the song marked", "Paper Lantern 10", marked())
            assertEquals("$what: the song in the queue", ref(10), core.book.value.current!!.current!!.song)
            assertTrue("$what: from $before back to ${player.currentPosition}", player.currentPosition >= before)
            assertEquals("$what: queues", 1, Sent.queues)
            assertEquals("$what: the song's details", 0, Sent.metadata.size)
            if (!playing) assertEquals("$what: notifications", 1, Sent.notifications)
        }
        same("a song before it gone") { core.change { it.removeUids(queue, setOf(items()[2].uid)) } }
        same("a song moved before it") { core.change { it.move(queue, 20, 0) } }
        same("a song after it gone") { core.change { it.removeUids(queue, setOf(items()[15].uid)) } }
        same("the song itself moved") { core.change { it.move(queue, it.current!!.index, 3) } }
        same("Shuffle on") { tap { onCustomAction(COMMAND_SHUFFLE, Bundle.EMPTY) } }
        same("Shuffle off") { tap { onCustomAction(COMMAND_SHUFFLE, Bundle.EMPTY) } }

        // A title that waits goes with the next change: one update for both.
        Sent.clear()
        retag(30, "Tide Bell")
        pass(SHOWN_WITHIN_MS)
        assertEquals("queues for a title that waits", 0, Sent.queues)
        same("a song before it gone, a title waiting") { core.change { it.removeUids(queue, setOf(items()[0].uid)) } }
        assertTrue("the title that waited", Sent.queue.any { it.description.title == "Tide Bell" })

        val next = items()[core.book.value.current!!.index + 1]
        core.change { it.removeUids(queue, setOf(it.current!!.current!!.uid)) }
        pass(500)
        assertEquals("the song itself gone: songs started, and seeks", listOf("song ${next.uid}"), heard.filterNot { it.startsWith("the session") })
        assertEquals(songOf(next.song.mediaStoreId!!)?.title, marked())
    }

    @Test
    fun `songs moved, removed and added outside the 200 the phone has hand it nothing`() {
        queued()
        playAt(4_999)
        waitFor("the song") { player.playbackState == Player.STATE_READY }
        settled()
        val queue = core.book.value.currentId!!
        var jumps = 0
        player.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                jumps++
            }
        })
        fun uid(place: Int) = core.book.value.current!!.items[place].uid
        core.change { it.move(queue, 100, 50) }
        pass(500)
        core.change { it.removeUids(queue, setOf(uid(10), uid(11), uid(7_000))) }
        pass(500)
        core.change { it.move(queue, 6_000, 20) }
        pass(500)
        core.change { it.addTo(queue, listOf(ref(1)))!!.book }
        pass(500)
        nothingSent()
        assertEquals("jumps told", 0, jumps)
        assertEquals("the song the phone marks", "Paper Lantern 5000", marked())

        tap { onSkipToQueueItem(Sent.queue[60].queueId) }
        assertEquals("a tap after them", "Paper Lantern 5010", marked())
        core.change { it.move(queue, it.current!!.index + 2, it.current!!.index + 1) }
        pass(500)
        assertEquals("queues handed over for a song moved among the 200", 1, Sent.queues)
    }

    @Test
    fun `a song removed or moved in the car's list is that song of the whole phone's queue`() {
        queued()
        playAt(4_999)
        fun titles(places: IntRange) = core.book.value.current!!.items.slice(places).map { it.song.path.substringAfterLast('/').removeSuffix(".wav").removePrefix("Paper Lantern ").toInt() }
        reachable()
        val connecting = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        waitFor("the controller") { connecting.isDone }
        val controller = connecting.get()
        controller.moveMediaItem(60, 62)
        pass(500)
        assertEquals("moved", listOf(5_009, 5_011, 5_012, 5_010, 5_013), titles(5_008..5_012))
        pass(2_000)
        controller.removeMediaItems(52, 54)
        pass(500)
        assertEquals("removed", listOf(5_000, 5_001, 5_004), titles(4_999..5_001))
        assertEquals("the whole queue but two", 7_498, core.book.value.current!!.items.size)
        assertEquals("Paper Lantern 5000", marked())

        core.switch { it.jump(it.currentId!!, 0, 2) }
        pass(500)
        val before = core.book.value.current!!.items
        fun seen() = (0..2).map { controller.getMediaItemAt(it).mediaMetadata.title }
        controller.removeMediaItem(0)
        assertEquals("what the controller shows till it is answered", listOf("Paper Lantern 2", "Paper Lantern 3", "Paper Lantern 4"), seen())
        controller.moveMediaItem(0, 1)
        pass(500)
        assertEquals("just after the queue moved on, the songs meant are not known", before, core.book.value.current!!.items)
        assertEquals("the songs the controller shows then", listOf("Paper Lantern 1", "Paper Lantern 2", "Paper Lantern 3"), seen())
        assertEquals("how many", 200, controller.mediaItemCount)
        controller.release()
    }

    @Test
    fun `a song carried far in KJB's own list ends where it is let go, just after the phone's part of the queue moved on too`() {
        queued()
        playAt(4_999)
        val queue = core.book.value.currentId!!
        fun at(place: Int) = core.book.value.current!!.items[place].song.path.substringAfterLast('/').removeSuffix(".wav")
        core.switch { it.jump(queue, 0, 2) }
        pass(500)
        // Within the two seconds in which a move from a car's list does nothing.
        assertTrue("far down", PlayerGraph.connection(app).move(queue, 1, 7_498))
        assertEquals("Paper Lantern 2", at(7_498))
        assertTrue("back up, among the songs the phone has", PlayerGraph.connection(app).move(queue, 7_498, 60))
        pass(500)
        assertEquals("Paper Lantern 2", at(60))
        assertEquals("the phone's own list", "Paper Lantern 2", Sent.queue[60].description.title)
        assertEquals("Paper Lantern 1", marked())
        assertEquals("the whole queue", 7_500, core.book.value.current!!.items.size)
    }

    @Test
    fun `with the whole phone queued, the phone's own buttons and Play a song by voice work`() {
        queued()
        val hearts = LibraryGraph.favourites(app).songs.stateIn(scope, SharingStarted.Eagerly, emptyList())
        tap { onPlay() }
        assertTrue("Play", player.playWhenReady)
        tap { onSkipToNext() }
        assertEquals("Next", 1, player.currentMediaItemIndex)
        assertEquals("Paper Lantern 2", Sent.metadata.last().getString(MediaMetadata.METADATA_KEY_TITLE))
        tap { onSeekTo(120_000) }
        assertTrue("a seek, at ${player.currentPosition}", player.currentPosition in 120_000..130_000)
        tap { onSkipToPrevious() }
        assertEquals("Previous late in the song", 1, player.currentMediaItemIndex)
        tap { onSkipToPrevious() }
        assertEquals("Previous at its start", 0, player.currentMediaItemIndex)
        tap { onCustomAction(COMMAND_FAVOURITE, Bundle.EMPTY) }
        waitFor("the heart") { hearts.value.map { it.path } == listOf(ref(1).path) }
        tap { onCustomAction(COMMAND_REPEAT, Bundle.EMPTY) }
        assertEquals(Repeat.ALL, core.repeat.value)
        tap { onCustomAction(COMMAND_SHUFFLE, Bundle.EMPTY) }
        assertEquals("Shuffle", true, core.book.value.current?.shuffled)
        tap { onPause() }
        assertEquals("Pause", false, player.playWhenReady)
        assertEquals("songs in the longest queue handed over", 200, Sent.longest)

        tap { onPlayFromSearch("Paper Lantern 5000", Bundle.EMPTY) }
        waitFor("the song asked for") { player.playWhenReady && player.currentMediaItem?.mediaMetadata?.title == "Paper Lantern 5000" }
    }

    /** Friends' songs on Listen first here since [landed], by [ids], as their cards play them: the app's own song files hold them, saving into a folder of this test's. */
    private fun listening(vararg ids: String, landed: Long = System.currentTimeMillis()): List<SongRef> {
        val files = HuddleGraph.files(app)
        waitFor("the song files") { HuddleGraph.filesStart?.isCompleted == true }
        // Made up, they can't be played: with a suggested song after it the queue would go on to that one.
        runBlocking { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = false)) } }
        val phone = SongFiles::class.java.getDeclaredField("phone").apply { isAccessible = true }.get(files)
        val music = Files.createTempDirectory("kept").toFile()
        // No media scanner answers here: a Keep would hold the next one for the scan's whole limit.
        val scan: suspend (File) -> Unit = {}
        listOf<Pair<String, Any>>("volume" to { music }, "writes" to SharedWrites.ANYWHERE, "canWrite" to { true }, "scan" to scan).forEach { (name, value) -> phone.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(phone, value) }
        val now = System.currentTimeMillis()
        val rows = ids.map { id ->
            val copy = File(app.noBackupFilesDir, "listen/$id.mp3").apply { parentFile!!.mkdirs() }.apply { writeText("made up $id") }
            IncomingFile(id, "f-wren", CardSong(id, "Wren", null, 187_000), SongFile("audio:mp3:$id", "mp3", id, "huddle.invalid", copy.length(), 1, now), FileStage.SAVED, got = 1, saved = copy.path, at = now, listen = true, landed = landed)
        }
        runBlocking { files.putIncoming(rows) }
        return ids.map { SongRef("${SongFiles.SCHEME}://$it") }
    }

    /** [song] alone in the queue playing, paused. */
    private fun playing(song: SongRef) {
        core.change { QueueBook().play(listOf(song), 0, QueueSource(SourceKind.HUDDLE, "c-1", "Wren"), now = 1).book }
        pass(500)
    }

    /** Whether [done] within 40 s. */
    private fun comes(done: () -> Boolean): Boolean = (1..400).any { pass(100); done() }

    @Test
    fun `a friend's song on Listen first put in a list by the notification, the widget, a queue saved as a playlist or Add to is kept, and the list has it from the library`() {
        queued(40)
        val lists = LibraryGraph.playlists(app)
        val roads = listOf<Pair<String, (SongRef) -> Unit>>(
            "notification" to { song -> playing(song).also { tap { onCustomAction(COMMAND_FAVOURITE, Bundle.EMPTY) } } },
            "widget" to { song -> widgetHeart(song, favourite = false) },
            "saved queue" to { song -> PlayerGraph.connection(app).saveAsPlaylist(listOf(song), "Road trip") {} },
            "Add to" to { song -> scope.launch { SongActions(PlayerGraph.commands(app), lists).addToPlaylist(lists.create("Night drive")!!, listOf(song)) } },
        )
        val cards = listening(*roads.map { (road, _) -> road }.toTypedArray())
        val state = lists.state.stateIn(scope, SharingStarted.Eagerly, PlaylistsState())
        fun listed() = state.value.let { it.favouriteSongs + it.playlists.flatMap { list -> list.songs } }.map { it.path }
        try {
            val had = roads.mapIndexed { at, (road, act) ->
                act(cards[at])
                comes { listed().size == at + 1 && listed().none { it.startsWith(SongFiles.SCHEME) } }
                road to listed().filter { it.substringAfterLast('/').contains(road) }.map { File(it).run { name to takeIf { isFile }?.readText() } }
            }
            assertEquals(roads.map { (road, _) -> road to listOf("Wren - $road.mp3" to "made up $road") }, had)
            assertEquals("songs in lists", roads.size, listed().size)
            assertEquals("none left on Listen first", emptyList<String>(), HuddleGraph.files(app).incoming.value.values.filter { it.listen }.map { it.fileId })
        } finally {
            emptied()
        }
    }

    @Test
    fun `a friend's song in a pinned queue, or alone in a kept one, is there and here past its days and a library read, and by its library address once kept`() {
        queued(40)
        val ids = listOf("pinned", "alone", "current")
        val (pinned, alone, current) = listening(*ids.toTypedArray(), landed = System.currentTimeMillis() - SongFiles.LISTEN_MS)
        val files = HuddleGraph.files(app)
        playing(current)
        val (trip, drive) = listOf(listOf(ref(1), ref(2), pinned), listOf(alone)).map { songs -> core.edit { book -> book.newQueue("Road trip", songs, QueueSource(SourceKind.HUDDLE, "c-1", "Wren"), now = 1)!!.book.let { it to it.saved.first() } }!! }
        core.change { it.pin(trip) }
        fun paths(queue: String?) = core.book.value.queues.firstOrNull { it.id == queue }?.items?.map { it.song.path }
        fun done(work: suspend () -> Unit) = scope.launch { work() }.let { job -> waitFor("the song files") { job.isCompleted } }

        /** The library read again without song [gone]: once it is out of the pinned queue, every queue followed. */
        fun read(gone: Long) {
            Media.songs -= gone
            changed(3, PHONE.getValue(3))
            waitFor("the read") { paths(trip).orEmpty().none { it == ref(gone).path } }
        }
        try {
            read(1)
            val queues = paths(trip) to paths(drive)
            val friends = SongFiles::class.java.getDeclaredField("friends").apply { isAccessible = true }.get(files) as FileFriends
            friends.time.heard(System.currentTimeMillis())
            done { files.resume() }
            assertEquals("their audio", ids.associateWith { "made up $it" }, ids.associateWith { id -> files.incoming.value[id]?.saved?.let(::File)?.takeIf { it.isFile }?.readText() })
            assertEquals("the pinned queue's and the kept one's", listOf(ref(2).path, pinned.path) to listOf(alone.path), queues)

            ids.forEach { done { files.keep(it) } }
            val kept = ids.associateWith { files.incoming.value.getValue(it).saved!! }
            Media.songs += ids.mapIndexed { at, id -> 9_001L + at to Row(id, kept.getValue(id)) }
            read(2)
            assertEquals("once kept", listOf(kept["pinned"]) to listOf(kept["alone"]), paths(trip) to paths(drive))
            assertEquals("the song playing", current.path, paths(core.book.value.currentId)?.first())
        } finally {
            emptied()
        }
    }

    @Test
    fun `a friend's song on Listen first that a TV plays can be read there while it is kept, plays on once the library has it, and is the library's once its queue is played again`() {
        val before = TvGraph.parts
        val server = SongServer(LOOPBACK, LOOPBACK, log = {})
        val tv = FakeTv(scope, SystemClock::elapsedRealtime)
        TvGraph.parts = { TvParts(tv) { _, _ -> flowOf(ServedSongs(app, server, { LibrarySettings() }, log = {})) } }
        try {
            queued(40)
            playing(listening("card").single())
            tv.events.onConnecting("Rook's TV")
            tv.events.onConnected("Rook's TV", InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) as Inet4Address, false)
            waitFor("the song at the TV") { tv.doing == TvDoing.PAUSED }
            player.play()
            waitFor("the music") { tv.aloud && player.isPlaying }
            fun read() = try {
                URL(tv.has.single().url).readText()
            } catch (e: IOException) {
                e.javaClass.simpleName
            }
            assertEquals("made up card", read())
            val files = HuddleGraph.files(app)
            val phone = SongFiles::class.java.getDeclaredField("phone").apply { isAccessible = true }.get(files)
            val syncDir = phone.javaClass.getDeclaredField("syncDir").apply { isAccessible = true }
            val sync = syncDir.get(phone)
            val reads = mutableListOf<Triple<String, Boolean, Boolean>>()
            lateinit var keep: Job
            // Keep syncs the folder once the copy is there, and again once it has its name: it goes on only after a read.
            val reading: (File) -> Unit = { reads += Triple(read(), files.incoming.value.getValue("card").listen, keep.isCompleted) }
            syncDir.set(phone, reading)
            try {
                keep = scope.launch { files.keep("card") }
                waitFor("Keep") { keep.isCompleted }
            } finally {
                syncDir.set(phone, sync)
            }
            assertEquals("read, on Listen first still, Keep done", List(2) { Triple("made up card", true, false) }, reads)
            val kept = files.incoming.value.getValue("card")
            assertEquals("kept for good", false to "made up card", kept.listen to File(kept.saved!!).readText())
            assertEquals("made up card", read())
            // As long, and told apart from the friend's copy.
            File(kept.saved!!).writeText("kept up card")
            val address = tv.has.single().url
            Media.songs += 9_001L to Row("card", kept.saved!!)
            changed(3, PHONE.getValue(3))
            waitFor("the library") { repository.state.value.let { it is LibraryState.Ready && it.library.song(kept.saved!!) != null } }
            repeat(50) { pass(50) }
            assertTrue("the music still", tv.aloud && player.isPlaying)
            assertEquals("the friend's copy, for as long as its queue plays", address to "made up card", tv.has.single().url to read())

            val queue = core.book.value.currentId!!
            core.switch { it.play(listOf(ref(1)), 0, QueueSource(SourceKind.SONGS, "songs", ""), core.now()) }
            waitFor("another list, its song without a file here") { !tv.aloud }
            retag(3, "Tide Bell 3")
            comes { core.book.value.queue(queue)?.items?.single()?.song?.path == kept.saved }
            core.switch { it.resume(queue, core.now()) }
            player.play()
            waitFor("its queue again") { tv.aloud && player.isPlaying }
            assertNotEquals("the address", address, tv.has.single().url)
            assertEquals("the library's song", "kept up card", read())
        } finally {
            emptied()
            TvGraph.parts = before
            server.close()
        }
    }

    @Test
    fun `the hearts outside KJB stay full once the friend's song playing is kept, and a tap then takes it out of Favourites, the song still kept`() {
        queued(40)
        val card = listening("heart").single()
        val hearts = LibraryGraph.favourites(app).songs.stateIn(scope, SharingStarted.Eagerly, emptyList())
        val widget = Widgets.states(app, MutableStateFlow(false)).stateIn(scope, SharingStarted.Eagerly, WidgetState.Empty)
        fun full(): Pair<Boolean, Boolean?> = service.get().onGetSession(ControllerInfo.createTestOnlyControllerInfo(app.packageName, 0, 0, 0, 0, true, Bundle.EMPTY, true))!!.mediaButtonPreferences.any { it.icon == CommandButton.ICON_HEART_FILLED } to (widget.value as? WidgetState.Loaded)?.favourite
        try {
            playing(card)
            assertEquals("before", false to false, full())
            tap { onCustomAction(COMMAND_FAVOURITE, Bundle.EMPTY) }
            assertTrue("kept: ${hearts.value}", comes { hearts.value.singleOrNull()?.path?.endsWith("Wren - heart.mp3") == true })
            pass(1_000)
            assertEquals("the notification's and the widget's", true to true, full())

            tap { onCustomAction(COMMAND_FAVOURITE, Bundle.EMPTY) }
            comes { hearts.value.isEmpty() }
            assertEquals("taken out", emptyList<SongRef>(), hearts.value)
            pass(1_000)
            assertEquals(false to false, full())
            widgetHeart(card, favourite = false)
            comes { hearts.value.isNotEmpty() }
            assertEquals("the widget's, by the song in the library", listOf("Wren - heart.mp3"), hearts.value.map { File(it.path).name })
            widgetHeart(card, favourite = true)
            comes { hearts.value.isEmpty() }
            assertEquals(emptyList<SongRef>(), hearts.value)
            val row = HuddleGraph.files(app).incoming.value.getValue("heart")
            assertEquals("still kept", false to "made up heart", row.listen to File(row.saved!!).readText())
        } finally {
            emptied()
        }
    }

    @Test
    fun `with a media scan that never answers a friend's song put in Favourites has its heart full at once, the next one too, and both are kept`() {
        queued(40)
        val cards = listening("scanned", "waiting")
        val files = HuddleGraph.files(app)
        val hand = TestCoroutineScheduler()
        val scans = CopyOnWriteArrayList<String>()
        val ended = CopyOnWriteArrayList<String>()
        fun scanOf(phone: Any) = phone.javaClass.getDeclaredField("scan").apply { isAccessible = true }
        val phone = SongFiles::class.java.getDeclaredField("phone").apply { isAccessible = true }.get(files)
        // The app's own scan and its limit, on a clock of this test's.
        @Suppress("UNCHECKED_CAST")
        val own = PhoneFiles(app).let { scanOf(it).get(it) } as suspend (File) -> Unit
        val scan: suspend (File) -> Unit = { song ->
            withContext(StandardTestDispatcher(hand)) {
                scans += song.name
                own(song)
                ended += song.name
            }
        }
        scanOf(phone).set(phone, scan)
        val hearts = LibraryGraph.favourites(app).songs.stateIn(scope, SharingStarted.Eagerly, emptyList())
        fun full() = service.get().onGetSession(ControllerInfo.createTestOnlyControllerInfo(app.packageName, 0, 0, 0, 0, true, Bundle.EMPTY, true))!!.mediaButtonPreferences.any { it.icon == CommandButton.ICON_HEART_FILLED }
        fun row(id: String) = files.incoming.value.getValue(id)
        fun heard(card: SongRef) = files.file(card.path)?.let { File(it).readText() }
        try {
            playing(cards[0])
            tap { onCustomAction(COMMAND_FAVOURITE, Bundle.EMPTY) }
            assertTrue("the first's heart, its scan not begun", comes { full() })
            assertTrue("the first's scan", comes { hand.runCurrent(); scans.toList() == listOf("Wren - scanned.mp3") })
            playing(cards[1])
            assertEquals("the second's before", false, full())
            tap { onCustomAction(COMMAND_FAVOURITE, Bundle.EMPTY) }
            assertTrue("the second's heart, the first's scan without an answer", comes { full() })
            assertTrue("the second to be kept", comes { row("waiting").yes })
            hand.advanceTimeBy(29_999)
            hand.runCurrent()
            pass(1_000)
            assertEquals("while the scan has no answer: ended, the second's turn, its heart", Triple(emptyList<String>(), true, true), Triple(ended.toList(), row("waiting").listen, full()))
            assertEquals("what plays", listOf("made up scanned", "made up waiting"), cards.map(::heard))

            hand.advanceTimeBy(1)
            assertTrue("the second's scan", comes { hand.runCurrent(); scans.toList() == listOf("Wren - scanned.mp3", "Wren - waiting.mp3") })
            assertTrue("both in Favourites from the library: ${hearts.value}", comes { hearts.value.map { File(it.path).name }.toSet() == scans.toSet() })
            assertEquals("both kept", listOf(false to "made up scanned", false to "made up waiting"), listOf("scanned", "waiting").map { row(it).listen to File(row(it).saved!!).readText() })
            pass(1_000)
            assertTrue("the heart at the end", full())
        } finally {
            comes { hand.advanceTimeBy(30_000); hand.runCurrent(); ended.size == 2 }
            emptied()
        }
    }

    @Test
    fun `the widget's heart takes a friend's song kept before out of Favourites as the first thing KJB does`() {
        queued(40)
        val card = listening("first").single()
        val hearts = LibraryGraph.favourites(app).songs.stateIn(scope, SharingStarted.Eagerly, emptyList())
        try {
            widgetHeart(card, favourite = false)
            assertTrue("kept: ${hearts.value}", comes { hearts.value.singleOrNull()?.path?.endsWith("Wren - first.mp3") == true })
            // KJB started anew: its song files' book is not read yet.
            fun field(name: String) = SongFiles::class.java.getDeclaredField(name).apply { isAccessible = true }
            val files = HuddleGraph.files(app)
            val book = File(field("book").get(files).toString())
            // Under the book's lock: the Keep above may still be writing it, and would have it in memory again.
            runBlocking {
                (field("lock").get(files) as Mutex).withLock {
                    field("kept").set(files, null)
                    @Suppress("UNCHECKED_CAST")
                    (field("_incoming").get(files) as MutableStateFlow<Map<String, IncomingFile>>).value = emptyMap()
                    assertTrue(book.setReadable(false))
                }
            }
            try {
                assertEquals("its book not to be read: said so", false, runBlocking { ReceivedFiles.setFavourite(app, card, favourite = false) })
            } finally {
                assertTrue(book.setReadable(true))
            }
            assertEquals("the heart as it was", listOf("Wren - first.mp3"), hearts.value.map { File(it.path).name })
            widgetHeart(card, favourite = true)
            comes { hearts.value.isEmpty() }
            assertEquals(emptyList<SongRef>(), hearts.value)
        } finally {
            emptied()
        }
    }

    /** A tap on the widget's heart, drawn for [song] and full or not ([favourite]). */
    private fun widgetHeart(song: SongRef, favourite: Boolean) {
        scope.launch { WidgetHeart().onAction(app, object : GlanceId {}, actionParametersOf(ActionParameters.Key<String>("path") to song.path, ActionParameters.Key<Boolean>("favourite") to favourite)) }
        pass(500)
    }

    /** The lists and the friends' songs outlive a test. */
    private fun emptied() = runBlocking {
        LibraryGraph.playlists(app).update { PlaylistsState() }
        Lyrify.settings(app).update { it.copy(suggestions = Settings().suggestions) }
        HuddleGraph.files(app).putIncoming(emptyList())
    }

    @Test
    fun `with the whole phone queued, the seek bar and the seek buttons outside KJB move inside the song playing`() {
        queued()
        playAt(4_999)
        fun offers(action: Long) = Sent.state!!.actions and action != 0L
        assertTrue("the seek bar", offers(PlaybackState.ACTION_SEEK_TO))
        assertTrue("the seek buttons", offers(PlaybackState.ACTION_FAST_FORWARD) && offers(PlaybackState.ACTION_REWIND))

        fun at(what: String, places: LongRange) {
            assertEquals("the song after $what", "Paper Lantern 5000", player.currentMediaItem?.mediaMetadata?.title)
            assertTrue("$what: at ${player.currentPosition}", player.currentPosition in places)
        }
        tap { onSeekTo(120_000) }
        at("the seek bar", 120_000L..121_000L)
        tap { onFastForward() }
        at("forward", 121_000L..160_000L)
        tap { onSeekTo(60_000) }
        tap { onRewind() }
        at("back", 20_000L..59_000L)
        assertTrue("a move to a place in the queue", offers(PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM))
    }

    @Test
    fun `a controller connected all along keeps the queue as it grows past 200 songs and back`() {
        queued(200)
        core.switch { it.jump(it.currentId!!, 99, 2) }
        reachable()
        val connecting = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        waitFor("the controller") { connecting.isDone }
        val controller = connecting.get()
        val queue = core.book.value.currentId!!
        fun sees() {
            listOf(Player.COMMAND_GET_TIMELINE, Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS).forEach { assertTrue("command $it", controller.isCommandAvailable(it)) }
            assertEquals("the songs it sees", 200, controller.mediaItemCount)
            assertEquals("the song it sees", "Paper Lantern 100", controller.currentMediaItem?.mediaMetadata?.title)
            assertTrue("the phone's own", Sent.state!!.actions and PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM != 0L)
        }
        pass(100)
        sees()
        val added = core.edit { book -> book.addTo(queue, listOf(ref(300)))!!.let { it.book to it.uids } }!!
        pass(100)
        sees()
        core.change { it.removeUids(queue, added) }
        pass(100)
        sees()
        controller.release()
    }

    @Test
    fun `with the whole phone queued, KJB's own screens show it all and a tap on a song plays it`() {
        queued()
        reachable()
        val screens = PlayerGraph.connection(app)
        screens.attach()
        val queue = screens.book.value.current!!
        assertEquals("songs on the Queue page", 7_500, queue.items.size)
        fun shows(title: String) = waitFor("$title, playing") { screens.ui.value?.let { it.playing && it.song?.title == title } == true }

        screens.jump(queue.id, 4_999)
        shows("Paper Lantern 5000")
        screens.next()
        shows("Paper Lantern 5001")
        screens.seekTo(90_000)
        waitFor("the place") { screens.ui.value!!.positionMs >= 90_000 }
        assertEquals("songs in the longest queue handed over", 200, Sent.longest)
        screens.detach()
    }

    @Test
    fun `with the whole phone queued, a widget's buttons work, and a place it seeks to is the song it has there`() {
        queued()
        reachable()
        val connecting = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        waitFor("the widget's controller") { connecting.isDone }
        val widget = connecting.get()
        var command = WidgetCommand.PLAY
        var took = false
        widget.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (command.took(player.isPlaying, events::contains)) took = true
            }
        })
        listOf(WidgetCommand.PLAY, WidgetCommand.NEXT, WidgetCommand.FORWARD, WidgetCommand.REWIND, WidgetCommand.PREVIOUS, WidgetCommand.NEXT, WidgetCommand.REPEAT, WidgetCommand.SHUFFLE, WidgetCommand.PAUSE).forEach {
            command = it
            took = false
            assertTrue("$it offered", widget.isCommandAvailable(it.offered))
            it.sendTo(widget)
            pass(500)
            assertTrue("$it taken", took)
        }
        val playing = player.currentMediaItem!!.mediaId
        assertEquals("the widget's song", playing, widget.currentMediaItem?.mediaId)

        playAt(4_999)
        val there = widget.getMediaItemAt(10).mediaId
        widget.seekTo(10, 5_000)
        pass(500)
        assertEquals("the song after a seek by place", there, player.currentMediaItem?.mediaId)
        assertEquals("songs in the longest queue handed over", 200, Sent.longest)
        widget.release()
    }

    @Test
    fun `KJB's service closed and started again with 40 songs, then Play, goes on at the song's place`() = goesOn(40, playFirst = false)

    @Test
    fun `Play that starts KJB's service again with 40 songs, before the library is read, goes on at the song's place`() = goesOn(40, playFirst = true)

    @Test
    fun `KJB's service closed and started again with 200 songs, then Play, goes on at the song's place`() = goesOn(200, playFirst = false)

    @Test
    fun `Play that starts KJB's service again with 200 songs, before the library is read, goes on at the song's place`() = goesOn(200, playFirst = true)

    @Test
    fun `KJB's service closed and started again with the whole phone's songs, then Play, goes on at the song's place`() = goesOn(7_500, playFirst = false)

    @Test
    fun `Play that starts KJB's service again with the whole phone's songs, before the library is read, goes on at the song's place`() = goesOn(7_500, playFirst = true)

    @Test
    fun `KJB's service closed at song 5,000 of the whole phone's and started again, then Play, goes on at its place`() = goesOn(7_500, playFirst = false, at = 5_000)

    @Test
    fun `Play that starts KJB's service again at song 5,000 of the whole phone's, before the library is read, goes on at its place`() = goesOn(7_500, playFirst = true, at = 5_000)

    @Test
    fun `KJB's service closed and started again while the queues' file can't be read, then Play, goes on at the song's place`() = goesOn(40, playFirst = false, unreadable = true)

    @Test
    fun `Play that starts KJB's service again while neither the queues' file nor the library is read goes on at the song's place`() = goesOn(40, playFirst = true, unreadable = true)

    /**
     * The service ends at song [at] and a new one starts in the same process, the queue loaded before the tap on Play or by
     * it ([playFirst]); with queues.json [unreadable], the queues are in memory only.
     */
    private fun goesOn(queued: Int, playFirst: Boolean, at: Int = 2, unreadable: Boolean = false) {
        // A folder where the file belongs: every read of it fails.
        if (unreadable) assertTrue("the folder", File(app.filesDir, "datastore/queues.json").mkdirs())
        queued(queued)
        playAt(at - 1)
        tap { onSeekTo(LEFT_MS) }
        service.destroy()
        val open = MutableStateFlow(!playFirst)
        readLibrary(open)
        service = started()
        if (playFirst) {
            tap { onPlay() }
            assertEquals("songs loaded before the library is read", 0, player.mediaItemCount)
            var loadedAt: Long? = null
            player.addListener(object : Player.Listener {
                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    if (loadedAt == null) loadedAt = player.currentPosition
                }
            })
            open.value = true
            waitFor("the queue") { player.mediaItemCount >= minOf(queued, 200) }
            assertEquals("the place loaded, before any music", LEFT_MS, loadedAt)
        } else {
            waitFor("the queue") { player.mediaItemCount >= minOf(queued, 200) }
            assertEquals("the place loaded", LEFT_MS, player.currentPosition)
            tap { onPlay() }
        }
        waitFor("the music, from the place it was left at") { player.playWhenReady && player.currentPosition > LEFT_MS }
        pass(1_000)

        assertEquals("Paper Lantern $at", player.currentMediaItem?.mediaMetadata?.title)
        assertEquals("the song the phone marks", "Paper Lantern $at", marked())
        assertTrue("at ${player.currentPosition}", player.currentPosition > LEFT_MS)
        assertEquals("the queues' file read", !unreadable, core.stored)
    }

    @Test
    fun `KJB's service closed while a song plays, and started again, has it at the place it got to`() {
        queued(40)
        tap { onSkipToNext() }
        tap { onSeekTo(10_000) }
        tap { onPlay() }
        waitFor("the music, well past the place sought") { player.currentPosition > 12_000 }
        pass(1_000)
        val left = player.currentPosition
        service.destroy()
        readLibrary()
        service = started()
        waitFor("the queue") { player.mediaItemCount == 40 }

        assertEquals("Paper Lantern 2", player.currentMediaItem?.mediaMetadata?.title)
        assertTrue("left at $left, loaded at ${player.currentPosition}", player.currentPosition in left - 1_000..left + 1_000)
    }

    @Test
    @Config(qualifiers = "xxhdpi")
    fun `KJB started paused with the whole phone queued hands the phone little in its first half minute`() = firstHalfMinute(play = false)

    @Test
    @Config(qualifiers = "xxhdpi")
    fun `KJB started and played with the whole phone queued hands the phone little in its first half minute`() = firstHalfMinute(play = true)

    /**
     * What reaches the phone from the service's start at the 701st of 7,500 songs, the ten after it retagged a second apart.
     * Only the first of them is next to the song playing and handed over at once; the others are held for a minute.
     * On a screen as sharp as a phone's: Media3 cuts a cover to 320 dp, which on the test's own screen hides one too large.
     */
    private fun firstHalfMinute(play: Boolean) {
        queued()
        playAt(700)
        service.destroy()
        readLibrary()
        Sent.clear()
        Sent.longest = 0
        val end = SystemClock.elapsedRealtime() + 30_000
        service = started()
        waitFor("the queue") { player.mediaItemCount >= 200 }
        if (play) tap { onPlay() }
        (702L..711L).forEach { retag(it, "Tide Bell $it") }
        val left = end - SystemClock.elapsedRealtime()
        assertTrue("the queue came too late: the last song was tagged ${-left} ms after the half minute", left >= 0)
        // In small steps, so that the player's own thread keeps up: Media3 gives up a song that stands still for 10 s.
        while (SystemClock.elapsedRealtime() < end) pass(100)

        assertEquals("playing", play, player.isPlaying)
        assertEquals("the song", "Paper Lantern 701", marked())
        val sent = "${Sent.notifications} notifications, ${Sent.queues} queues, the longest of ${Sent.longest} songs, ${Sent.queueBytes} bytes, ${Sent.metadata.size} details, a cover of ${Sent.coverBytes} bytes, ${Sent.states} states"
        assertTrue(sent, Sent.notifications in 1..8 && Sent.queues in 1..3 && Sent.longest <= 200 && Sent.queueBytes < 400_000)
        assertTrue(sent, Sent.states in 1..if (play) 30 else 12)
        assertTrue("larger than 512 px square, or none: $sent", Sent.coverBytes in 1..512 * 512 * 4)
    }

    @Test
    fun `a song added to a short queue goes to the phone once`() = added(40, queues = 1)

    @Test
    fun `a song added to the whole phone's queue is there, and the phone gets nothing`() = added(7_499, queues = 0)

    private fun added(queued: Int, queues: Int) {
        queued(queued)
        core.change { it.addTo(it.currentId!!, listOf(ref(7_500)))!!.book }
        pass(1_000)

        assertEquals("queues handed over", queues, Sent.queues)
        playAt(queued)
        assertEquals("Paper Lantern 7500", marked())
    }

    @Test
    fun `a tap posts a short queue's notification once a change, and twice more only when it shows something new`() = taps(40)

    @Test
    fun `a tap posts the whole phone's notification once a change, and twice more only when it shows something new`() = taps(PHONE.size)

    /**
     * Media3 posts the notification once for each change its controller hears, new buttons too (counted here on another
     * controller: changes of the player that wait together reach them as one, the last state in it). A cover read late is
     * one more as the session tells the phone the song again (Media3 1.11.1's MediaSessionLegacyStub), and may be one more
     * after a post without it, if the notification's own wait for it ends later still (DefaultMediaNotificationProvider).
     * KJB posts the same twice [again] once the taps are over, for a post Android dropped, only if it shows something new
     * ([NotificationRepost]). Up to KJB's first post that one more may come; after it, the cover there, the posts are counted
     * exactly. The usual taps bring no update between KJB's two. The tap named [late] does, the player held from before it
     * until the first: only there does a wait wrongly begun again show.
     */
    private fun taps(queued: Int, late: String? = null) {
        queued(queued)
        reachable()
        var changes = 0
        val connecting = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).setListener(object : MediaController.Listener {
            override fun onMediaButtonPreferencesChanged(controller: MediaController, mediaButtonPreferences: List<CommandButton>) {
                changes++
            }
        }).buildAsync()
        waitFor("the controller") { connecting.isDone }
        settled()
        var heart = "Favourite this song"
        connecting.get().addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_TIMELINE_CHANGED)) changes++
            }
        })
        fun posts(what: String, details: Int = 0, again: Boolean = false, act: () -> Unit) {
            Sent.clear()
            changes = 0
            val song = marked()
            val go = CountDownLatch(1)
            val held = CompletableFuture<Boolean>()
            var posted = 0
            var heard = 0
            try {
                if (what == late) {
                    assertEquals("$what: the player that has the music", service.get().musicEngine.run { items[index].mediaId }, exo().currentMediaItem?.mediaId)
                    playback().post { held.complete(go.await(90, TimeUnit.SECONDS)) }
                }
                act()
                if (again) {
                    waitFor("$what: the song's cover", step = 1) { shown().run { extras.getCharSequence(Notification.EXTRA_TITLE).toString() == marked() && getLargeIcon() != null } }
                    waitFor("$what: KJB's first post, its second still to come") { toPost() == 1 }
                    posted = Sent.notifications
                    heard = changes
                    val told = (Sent.metadata.size - 1).coerceAtLeast(0)
                    val named = heard + told + 1
                    assertTrue("$what: $posted notifications up to KJB's first for $heard changes, the song told again $told times, ${Sent.coverless} without its cover", posted in named..named + Sent.coverless.coerceAtMost(1))
                }
            } finally {
                go.countDown()
            }
            if (what == late) {
                assertTrue("$what: the player held until KJB's first post", held.get(5, TimeUnit.SECONDS))
                // A look is 1 ms of the phone's and 15 ms or more of the test's: the wait gives up long before KJB's second post.
                waitFor("$what: what the player held back", step = 1) { changes > heard }
            }
            repeat(20) {
                // The clock waits for the player's thread: Media3 gives up a song that stands still for 10 s, and KJB plays the next.
                val done = CountDownLatch(1)
                playback().post { done.countDown() }
                assertTrue("$what: waited 30 s for the player's thread", done.await(30, TimeUnit.SECONDS))
                pass(500)
            }
            assertEquals("$what: posts for ${changes - heard} changes${if (again) " after KJB's first post, and its second" else ""}", changes - heard + if (again) 1 else 0, Sent.notifications - posted)
            if (details == 0) assertEquals("$what: the song", song, marked())
            assertTrue("$what: the details of ${Sent.metadata.map { it.getString(MediaMetadata.METADATA_KEY_TITLE) }}", Sent.metadata.size <= details)
            val buttons = shown().actions.map { it.title.toString() }
            assertEquals("$what: the song on the notification", marked(), shown().extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertTrue("$what: its buttons $buttons", buttons.containsAll(listOf(if (player.playWhenReady) "Pause" else "Play", heart)))
        }
        if (late == "Play") {
            // A song ready to play brings nothing after a Play; one stopped is loaded by it.
            tap { onStop() }
            settled()
        }
        posts("Play", again = true) { tap { onPlay() } }
        posts("playing on") { }
        posts("a seek") { tap { onSeekTo(10_000) } }
        heart = "Remove from Favourites"
        posts("the heart", again = true) { tap { onCustomAction(COMMAND_FAVOURITE, Bundle.EMPTY) } }
        posts("Shuffle") { tap { onCustomAction(COMMAND_SHUFFLE, Bundle.EMPTY) } }
        heart = "Favourite this song"
        posts("Next", details = 2, again = true) { tap { onSkipToNext() } }
        posts("Pause", again = true) { tap { onPause() } }
        connecting.get().release()
    }

    @Test
    fun `a Play the player takes up only after KJB posted the notification again has it posted once more, not twice`() = taps(40, late = "Play")

    @Test
    fun `a Next whose song is ready only after KJB posted the notification again has it posted once more, not twice`() = taps(40, late = "Next")

    @Test
    fun `a Next just before KJB posts the notification for the last time has it posted twice more too`() {
        queued(40)
        tap { onSkipToNext() }
        pass(500)
        // Media3's own last post of a song comes as it is ready, which another thread decides.
        waitFor("song 2 ready", step = 0) { player.playbackState == Player.STATE_READY }
        Sent.clear()
        waitFor("the first of the two posts after a Next") { Sent.notifications == 1 }
        pass(REPOST_AGAIN_MS - 100)
        // The main thread is busy as the second is due, then takes the Next first.
        SystemClock.sleep(200)
        player.seekToNext()
        pass(1_000)
        waitFor("song 3 ready", step = 0) { player.playbackState == Player.STATE_READY }
        assertEquals("the song on the notification", "Paper Lantern 3", shown().extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        Sent.clear()
        pass(10_000)

        assertEquals("posts once the Next is over", listOf("Paper Lantern 3", "Paper Lantern 3"), Sent.titles)
    }

    @Test
    fun `a hundred changes the session does not carry, a second apart, hand the phone nothing`() = unseen(EACH_SECOND, PHONE.size)

    @Test
    fun `a hundred changes the session does not carry, five seconds apart, hand the phone nothing`() = unseen(EACH_FIVE_SECONDS, 200)

    private fun unseen(apart: LongArray, queued: Int) {
        queued(queued)
        (1L..100L).forEach { id -> changed(id, Media.songs.getValue(id).copy(genre = "Folk", year = 1_990, track = "7"), apart) }
        pass(SHOWN_WITHIN_MS)
        assertEquals("the last song's genre in the library", "Folk", songOf(100)?.genre)

        pass(WAIT_MS)
        nothingSent()
    }

    @Test
    fun `a hundred songs retagged a second apart hand the phone the queue three times at most, the last title too`() = retagged(EACH_SECOND, queues = 3)

    @Test
    fun `a hundred songs retagged five seconds apart hand the phone the queue once a minute at most, the last title too`() = retagged(EACH_FIVE_SECONDS, queues = 10)

    @Test
    fun `a hundred songs retagged a second and a half apart hand the phone the queue four times at most, the last title too`() = retagged(EACH_SECOND_AND_A_HALF, queues = 4)

    @Test
    fun `a hundred songs retagged beside the one playing with the whole phone queued hand the phone the queue three times at most`() = retagged(EACH_SECOND, queues = 3, queued = PHONE.size)

    private fun retagged(apart: LongArray, queues: Int, queued: Int = 200) {
        queued(queued)
        (2L..101L).forEach { retag(it, "Tide Bell $it", apart) }
        pass(SHOWN_WITHIN_MS)
        assertEquals("the last title in the library", "Tide Bell 101", songOf(101)?.title)

        pass(WAIT_MS)
        assertTrue("queues handed over: ${Sent.queues}, ${Sent.queueBytes / 1_000} kB", Sent.queues in 1..queues && Sent.queueBytes < queues * 120_000L)
        assertEquals("titles still old on the session", 0, (2..101).count { Sent.queue[it - 1].description.title != "Tide Bell $it" })
        assertEquals("the song playing did not change", 0, Sent.metadata.size)
        assertEquals("one post for each queue, none posted again", Sent.queues, Sent.notifications)
    }

    @Test
    fun `a hundred songs retagged far from the one playing hand the phone nothing, and are in the queue`() {
        queued()
        (1_002L..1_101L).forEach { retag(it, "Tide Bell $it") }
        pass(WAIT_MS)
        nothingSent()

        playAt(1_050)
        assertEquals("titles still old once they are near", 0, (1_002..1_101).count { id -> Sent.queue.none { it.description.title == "Tide Bell $id" } })
    }

    @Test
    fun `one song retagged shows at once, and the next one after the wait`() {
        queued(40)
        retag(5, "Tide Bell")
        pass(SHOWN_WITHIN_MS)
        assertEquals("Tide Bell", Sent.queue[4].description.title)
        assertEquals(1, Sent.queues)

        retag(6, "Salt Road")
        pass(SHOWN_WITHIN_MS)
        assertEquals("the second waits", 1, Sent.queues)
        pass(WAIT_MS)
        assertEquals("Salt Road", Sent.queue[5].description.title)
        assertEquals(2, Sent.queues)
    }

    @Test
    fun `a title after a change the session does not carry shows at once`() {
        queued(40)
        changed(5, Media.songs.getValue(5).copy(genre = "Folk"))
        pass(SHOWN_WITHIN_MS)
        nothingSent()

        retag(6, "Salt Road")
        pass(SHOWN_WITHIN_MS)
        assertEquals("Salt Road", Sent.queue[5].description.title)
        assertEquals(1, Sent.queues)
    }

    @Test
    fun `the song playing retagged shows its new title at once, whatever waits`() {
        queued(40)
        retag(5, "Tide Bell")
        pass(SHOWN_WITHIN_MS)
        retag(1, "Night Ferry")
        pass(SHOWN_WITHIN_MS)

        assertEquals("Night Ferry", Sent.metadata.last().getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals("Night Ferry", Sent.queue[0].description.title)
        assertEquals(2, Sent.queues)
    }

    @Test
    fun `a song picked outside KJB whose new title waits shows it as it starts`() {
        queued(40)
        retag(5, "Tide Bell")
        pass(SHOWN_WITHIN_MS)
        retag(3, "Salt Road")
        pass(SHOWN_WITHIN_MS)
        player.seekTo(2, 0)
        pass(500)

        assertEquals("Salt Road", Sent.metadata.last().getString(MediaMetadata.METADATA_KEY_TITLE))
    }

    @Test
    fun `the songs beside the one playing show their new titles at once, so a Next or Previous starts with them`() {
        queued(40)
        playAt(9)
        retag(5, "Tide Bell")
        pass(SHOWN_WITHIN_MS)
        retag(11, "Salt Road")
        pass(SHOWN_WITHIN_MS)
        retag(9, "Night Ferry")
        pass(SHOWN_WITHIN_MS)
        assertEquals("titles the phone has", listOf("Night Ferry", "Salt Road"), listOf(8, 10).map { Sent.queue[it].description.title })

        fun started(act: MediaSession.Callback.() -> Unit): List<String?> {
            Sent.clear()
            tap(act)
            return Sent.metadata.map { it.getString(MediaMetadata.METADATA_KEY_TITLE) }.distinct()
        }
        assertEquals("Next", listOf("Salt Road"), started { onSkipToNext() })
        assertEquals("Previous", listOf("Paper Lantern 10"), started { onSkipToPrevious() })
        assertEquals("Previous again", listOf("Night Ferry"), started { onSkipToPrevious() })
    }

    @Test
    fun `a song tapped in KJB whose new title waits starts with it`() {
        queued(40)
        retag(5, "Tide Bell")
        pass(SHOWN_WITHIN_MS)
        retag(20, "Salt Road")
        pass(SHOWN_WITHIN_MS)
        Sent.clear()
        playAt(19)

        assertEquals("titles shown", listOf("Salt Road"), Sent.metadata.map { it.getString(MediaMetadata.METADATA_KEY_TITLE) }.distinct())
        assertEquals("nothing waits any more", false, waiting())
    }

    @Test
    fun `a new title in a queue just played shows at once, whatever waited in the one before`() {
        queued(40)
        retag(5, "Tide Bell")
        pass(SHOWN_WITHIN_MS)
        retag(6, "Night Ferry")
        pass(SHOWN_WITHIN_MS)
        assertEquals("a title waits", true, waiting())
        core.change { it.play((41L..80L).map(::ref), 0, QueueSource(SourceKind.ALBUM, "album", ""), now = 3).book }
        pass(1_000)
        Sent.clear()

        retag(45, "Salt Road")
        pass(SHOWN_WITHIN_MS)
        assertEquals("Salt Road", Sent.queue[4].description.title)
        assertEquals(1, Sent.queues)
        assertEquals("nothing waits any more", false, waiting())
    }

    @Test
    fun `with Crossfade on, a change the session does not carry hands the phone nothing, and a new title the queue once`() {
        queued(40)
        service.get().playbackEngine.setCrossfade(5)
        pass(1_000)
        Sent.clear()
        changed(5, Media.songs.getValue(5).copy(genre = "Folk"))
        pass(SHOWN_WITHIN_MS)
        nothingSent()

        retag(6, "Salt Road")
        pass(SHOWN_WITHIN_MS)
        assertEquals("Salt Road", Sent.queue[5].description.title)
        assertEquals(1, Sent.queues)
    }

    @Test
    fun `a song moved in the queue goes out at once, the titles waiting with it`() {
        queued(40)
        retag(5, "Tide Bell")
        pass(SHOWN_WITHIN_MS)
        retag(6, "Salt Road")
        pass(SHOWN_WITHIN_MS)
        core.change { it.move(it.currentId!!, 9, 7) }
        pass(100)

        assertEquals("Paper Lantern 10", Sent.queue[7].description.title)
        assertEquals("Salt Road", Sent.queue[5].description.title)
        assertEquals(2, Sent.queues)
        assertEquals("nothing waits any more", false, waiting())
        pass(WAIT_MS)
        assertEquals("nothing more goes out", 2, Sent.queues)
    }

    @Test
    fun `a queue cleared while a title waits leaves nothing waiting`() {
        queued(40)
        retag(5, "Tide Bell")
        pass(SHOWN_WITHIN_MS)
        retag(6, "Salt Road")
        pass(SHOWN_WITHIN_MS)
        assertEquals("a title waits", true, waiting())
        core.change { it.removeUids(it.currentId!!, it.current!!.items.map { song -> song.uid }) }
        pass(500)

        assertEquals("songs loaded", 0, player.mediaItemCount)
        assertEquals("nothing waits any more", false, waiting())
    }

    @Test
    fun `an album copied to the phone hands it nothing`() {
        queued()
        val next = PHONE.size + 1L
        (next until next + 12).forEach { changed(it, Row("Salt Road $it", "$FOLDER/Salt Road $it.wav")) }
        pass(SHOWN_WITHIN_MS)

        assertEquals("the last song copied", "Salt Road ${next + 11}", songOf(next + 11)?.title)
        pass(WAIT_MS)
        nothingSent()
    }

    @Test
    fun `songs read again as they were hand the phone nothing`() {
        queued(40)
        repeat(5) {
            changed(1, Media.songs.getValue(1))
            pass(5_000)
        }

        assertEquals("library reads", 5, Media.reads)
        nothingSent()
    }

    /** KJB's own edit: MediaStore told of each file as it is written, then the covers' versions, all at once. */
    @Test
    fun `an album's tags and covers edited in KJB show at once for the song playing, the queue handed over three times at most`() {
        queued(40)
        (1L..12L).forEach { retag(it, "Quiet Ember $it") }
        CoverVersions.bump((1L..12L).map { Media.songs.getValue(it).path })
        pass(SHOWN_WITHIN_MS)
        assertEquals("the song playing", "Quiet Ember 1", Sent.metadata.last().getString(MediaMetadata.METADATA_KEY_TITLE))

        pass(WAIT_MS)
        assertEquals("the album's last song", "Quiet Ember 12", Sent.queue[11].description.title)
        assertTrue("queues handed over: ${Sent.queues}", Sent.queues <= 3)
    }

    @Test
    fun `covers changed album after album show at once for the song playing, the queue handed over twice`() {
        queued(40)
        val before = (1..40).map { Sent.coverOf(it) }
        (1L..40L step 4).forEach { first ->
            CoverVersions.bump((first until first + 4).map { Media.songs.getValue(it).path })
            pass(150)
        }
        assertTrue("the song playing's new cover", Sent.metadata.isNotEmpty())

        pass(WAIT_MS)
        assertEquals("songs still at their old cover", 0, (1..40).count { Sent.coverOf(it) == before[it - 1] })
        assertEquals("queues handed over", 2, Sent.queues)
    }

    private fun ref(id: Long) = SongRef(PHONE.getValue(id).path, id)

    /** A tap outside KJB (the notification, the lock screen, a headset), as the phone's session hands it on. */
    private fun tap(act: MediaSession.Callback.() -> Unit) {
        Sent.phone!!.act()
        pass(500)
    }

    /** KJB's own controllers, the screens' and the widgets', reach the service. */
    private fun reachable() =
        shadowOf(app as Application).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE)))

    /** A tap on the song at [place] of the queue playing, on KJB's Queue page. */
    private fun playAt(place: Int) {
        core.switch { it.jump(it.currentId!!, place, 2) }
        pass(2_500)
    }

    /** Whether songs' new details wait in the service for the queue's next change. */
    private fun waiting(): Boolean = (detailsOf.get(service.get()) as Job?)?.isActive == true

    /** The queue the phone has: how many songs, the first and the last. */
    private fun onPhone() = listOf(Sent.queue.size, Sent.queue.firstOrNull()?.description?.title, Sent.queue.lastOrNull()?.description?.title)

    /** The media notification as the phone has it. */
    private fun shown(): Notification = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(PLAYER_NOTIFICATION)

    /** How many of its own posts KJB has still to make. */
    private fun toPost(): Int = listOf("repost", "left").fold<String, Any>(service.get()) { of, name -> of.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(of)!! }.let { (it as List<*>).size }

    /** The phone's own player. */
    private fun exo(): ExoPlayer = listOf("active", "player").fold<String, Any>(service.get().playbackEngine) { of, name -> of.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(of)!! } as ExoPlayer

    /** Its own thread. */
    private fun playback(): Handler = Handler(exo().playbackLooper)

    /** The song the phone marks as playing in the queue it has. */
    private fun marked() = Sent.queue.getOrNull(Sent.state!!.activeQueueItemId.toInt())?.description?.title

    private fun nothingSent() = assertEquals("queues, song details and notifications sent", listOf(0, 0, 0), listOf(Sent.queues, Sent.metadata.size, Sent.notifications))

    /** Song [id]'s title written by another app: MediaStore reads the file again and says so. */
    private fun retag(id: Long, title: String, apart: LongArray = EACH_SECOND) = changed(id, Media.songs.getValue(id).copy(title = title), apart)

    private var gap = 0

    /** Some time after the change before it ([apart], in turn), MediaStore has song [id] as [row] and says so. */
    private fun changed(id: Long, row: Row, apart: LongArray = EACH_SECOND) {
        pass(apart[gap++ % apart.size])
        Media.songs += id to row
        Media.generation++
        app.contentResolver.notifyChange(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, null)
    }

    private fun songOf(id: Long): Song? = (repository.state.value as LibraryState.Ready).library.song(Media.songs.getValue(id).path)

    /** [ms] go by on the phone, and what other threads bring to the main one lands. */
    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        repeat(3) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** [step] ms go by between two looks: with 0 only other threads get time. */
    private fun waitFor(what: String, step: Long = 20, done: () -> Boolean) {
        val until = System.nanoTime() + 30_000_000_000
        while (!done()) {
            assertTrue("waited 30 s for $what", System.nanoTime() < until)
            pass(step)
        }
    }

    data class Row(val title: String, val path: String, val genre: String? = null, val year: Int? = null, val track: String? = null)

    /** MediaStore made up: its songs by id, its generation, and how often the library read them. */
    class Media : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? {
            if (!projection.contentEquals(LibraryReader.PROJECTION)) return null
            reads++
            return MatrixCursor(projection).apply {
                songs.forEach { (id, song) ->
                    val row = mapOf(
                        MediaStore.Audio.Media._ID to id,
                        "_data" to song.path,
                        MediaStore.MediaColumns.RELATIVE_PATH to "Music/Harbour Glass/",
                        MediaStore.MediaColumns.TITLE to song.title,
                        MediaStore.MediaColumns.ARTIST to "Kit Calloway",
                        MediaStore.MediaColumns.ALBUM to "Harbour Glass",
                        MediaStore.MediaColumns.GENRE to song.genre,
                        MediaStore.MediaColumns.YEAR to song.year,
                        MediaStore.MediaColumns.CD_TRACK_NUMBER to song.track,
                        MediaStore.MediaColumns.DURATION to 200_000L,
                        MediaStore.MediaColumns.SIZE to 16_044L,
                        MediaStore.Audio.AudioColumns.IS_MUSIC to 1,
                    )
                    addRow(projection!!.map(row::get))
                }
            }
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle = Bundle().apply {
            putString(Intent.EXTRA_TEXT, "v1")
            putLong(Intent.EXTRA_INDEX, generation)
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0

        companion object {
            var songs: Map<Long, Row> = emptyMap()
            var generation = 1L
            var reads = 0
        }
    }

    /** What KJB handed the phone's own process: how many queues, and the last one. */
    object Sent {
        var queue: List<MediaSession.QueueItem> = emptyList()

        /** Songs in the longest queue handed over since the service's start. */
        var longest = 0
        var queues = 0
        var queueBytes = 0L
        val metadata = mutableListOf<MediaMetadata>()

        /** The largest cover in them. */
        val coverBytes: Int get() = metadata.flatMap { of -> listOf(MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON).mapNotNull(of::getBitmap) }.maxOfOrNull { it.allocationByteCount } ?: 0
        var notifications = 0

        /** The song each of them names. */
        val titles = mutableListOf<String>()

        /** Of those, the ones without the song's cover. */
        var coverless = 0

        /** What the phone's own controllers may do now, among the rest, and how often it was handed over. */
        var state: PlaybackState? = null
        var states = 0

        /** Where the phone hands on a tap outside KJB. */
        var phone: MediaSession.Callback? = null

        fun coverOf(place: Int): Uri? = queue[place - 1].description.iconUri

        /** The counts start again; the last queue stays the one the phone has. */
        fun clear() {
            queues = 0
            queueBytes = 0
            metadata.clear()
            notifications = 0
            titles.clear()
            coverless = 0
            states = 0
        }
    }

    @Implements(MediaSession::class)
    class CountedSession : ShadowMediaSession() {
        @Implementation
        fun setCallback(callback: MediaSession.Callback?, handler: Handler?) {
            Sent.phone = callback
        }

        /** Each tap comes from the phone's System UI. */
        @Implementation
        fun getCurrentControllerInfo() = MediaSessionManager.RemoteUserInfo("com.android.systemui", 4_242, Process.SYSTEM_UID)

        @Implementation
        fun setQueue(queue: List<MediaSession.QueueItem>?) {
            Sent.queue = queue.orEmpty()
            if (Sent.queue.isEmpty()) return
            Sent.queues++
            Sent.longest = maxOf(Sent.longest, Sent.queue.size)
            val parcel = Parcel.obtain()
            Sent.queue.forEach { it.writeToParcel(parcel, 0) }
            Sent.queueBytes += parcel.dataSize()
            parcel.recycle()
        }

        @Implementation
        fun setPlaybackState(state: PlaybackState?) {
            Sent.state = state
            Sent.states++
        }

        @Implementation
        fun setMetadata(metadata: MediaMetadata?) {
            metadata?.let { Sent.metadata += it }
        }
    }

    @Implements(NotificationManager::class)
    class CountedNotifications : ShadowNotificationManager() {
        @Implementation
        override fun notify(tag: String?, id: Int, notification: Notification?) {
            if (id == PLAYER_NOTIFICATION) {
                Sent.notifications++
                Sent.titles += notification?.extras?.getCharSequence(Notification.EXTRA_TITLE).toString()
                if (notification?.getLargeIcon() == null) Sent.coverless++
            }
            super.notify(tag, id, notification)
        }
    }

    private companion object {
        private val FOLDER: String = File("build/tmp/songChanges").absolutePath

        /** A whole phone's songs, as a queue of all of them holds, each a file of [silence] as long as MediaStore says. */
        val PHONE: Map<Long, Row> = (1L..7_500L).associateWith { Row("Paper Lantern $it", "$FOLDER/Paper Lantern $it.wav") }.also { songs ->
            File(FOLDER).deleteRecursively()
            File(FOLDER).mkdirs()
            val first = File(songs.getValue(1).path).apply { writeBytes(silence(200)) }.toPath()
            songs.values.drop(1).forEach { Files.createLink(File(it.path).toPath(), first) }
        }

        private fun silence(seconds: Int): ByteArray {
            val data = seconds * 16_000
            return ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(data).array()
        }

        /** Media3's id for the media notification. */
        const val PLAYER_NOTIFICATION = 1001

        /** What a change may take to show, after the last one. */
        const val SHOWN_WITHIN_MS = 1_200L

        /** Longer than the queue's new titles may wait. */
        const val WAIT_MS = 62_000L

        /** Where a song is left. */
        const val LEFT_MS = 50_000L

        /** Between two songs written one after another, by their files' sizes. */
        val EACH_SECOND = longArrayOf(1_100, 900, 1_050, 1_020, 930)
        val EACH_SECOND_AND_A_HALF = longArrayOf(1_500)
        val EACH_FIVE_SECONDS = longArrayOf(5_000)
    }
}
