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
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.SessionToken
import app.lyrify.data.SharedWrites
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryReader
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.Settings
import app.lyrify.tags.CoverVersions
import app.lyrify.widget.WidgetCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.time.Duration
import kotlin.random.Random

/**
 * What the phone's own process is handed of a loaded queue, as songs change on the phone and as a person plays: the real
 * service, session and library reader, over a made-up MediaStore. Each hand-over of the queue carries every song of it.
 * Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [SongChangesTest.CountedSession::class, SongChangesTest.CountedNotifications::class])
class SongChangesTest {
    private val app: Context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val connection = PlayerGraph::class.java.getDeclaredField("connection").apply { isAccessible = true }
    private val coreOf = PlayerGraph::class.java.getDeclaredField("core").apply { isAccessible = true }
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
        Sent.clear()
        Sent.queue = emptyList()
        Sent.longest = 0
        Sent.phone = null
        Sent.state = null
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

    /** The service ends and a new one starts in the same process, the queue loaded before the tap on Play or by it ([playFirst]). */
    private fun goesOn(queued: Int, playFirst: Boolean) {
        queued(queued)
        tap { onSkipToNext() }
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
        waitFor("the music") { player.playWhenReady && player.mediaItemCount >= minOf(queued, 200) }
        pass(1_000)

        assertEquals("Paper Lantern 2", player.currentMediaItem?.mediaMetadata?.title)
    }

    @Test
    fun `KJB's service closed while a song plays, and started again, has it at the place it got to`() {
        queued(40)
        tap { onSkipToNext() }
        tap { onSeekTo(10_000) }
        tap { onPlay() }
        waitFor("the music") { player.playWhenReady }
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
    fun `a song added to a short queue goes to the phone once`() = added(40, queues = 1)

    private fun added(queued: Int, queues: Int) {
        queued(queued)
        core.change { it.addTo(it.currentId!!, listOf(ref(7_500)))!!.book }
        pass(1_000)

        assertEquals("queues handed over", queues, Sent.queues)
        playAt(queued)
        assertEquals("Paper Lantern 7500", marked())
    }

    @Test
    fun `a tap posts a short queue's notification once a change, and again only when it shows something new`() = taps(40)

    @Test
    fun `a tap posts the whole phone's notification once a change, and again only when it shows something new`() = taps(PHONE.size)

    /**
     * Media3 posts the notification once for each change it follows (counted here on the player), [more] for new buttons and
     * for a cover read late; KJB posts it twice [again] once the taps are over, only if it shows something new ([NotificationRepost]).
     */
    private fun taps(queued: Int) {
        queued(queued)
        var changes = 0
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_TIMELINE_CHANGED)) changes++
            }
        })
        fun posts(what: String, details: Int = 0, more: Int = 0, again: Int = 0, act: () -> Unit) {
            Sent.clear()
            changes = 0
            act()
            repeat(20) { pass(500) }
            assertTrue("$what: the details of ${Sent.metadata.map { it.getString(MediaMetadata.METADATA_KEY_TITLE) }}", Sent.metadata.size <= details)
            assertTrue("$what: ${Sent.notifications} notifications for $changes changes", Sent.notifications in changes + again..changes + more + again)
        }
        posts("Play", again = 2) { tap { onPlay() } }
        posts("playing on") { }
        // Far from the song's end: a test plays all it has buffered at once (65.6 s).
        posts("a seek") { tap { onSeekTo(10_000) } }
        posts("the heart", more = 1, again = 2) { tap { onCustomAction(COMMAND_FAVOURITE, Bundle.EMPTY) } }
        posts("Shuffle") { tap { onCustomAction(COMMAND_SHUFFLE, Bundle.EMPTY) } }
        posts("Next", details = 2, more = 2, again = 2) { tap { onSkipToNext() } }
        posts("Pause", again = 2) { tap { onPause() } }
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

    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 30_000_000_000
        while (!done()) {
            assertTrue("waited 30 s for $what", System.nanoTime() < until)
            pass(20)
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
        var notifications = 0

        /** What the phone's own controllers may do now, among the rest. */
        var state: PlaybackState? = null

        /** Where the phone hands on a tap outside KJB. */
        var phone: MediaSession.Callback? = null

        fun coverOf(place: Int): Uri? = queue[place - 1].description.iconUri

        /** The counts start again; the last queue stays the one the phone has. */
        fun clear() {
            queues = 0
            queueBytes = 0
            metadata.clear()
            notifications = 0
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
            if (id == PLAYER_NOTIFICATION) Sent.notifications++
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

        /** Where a song is left: far enough from its end (200 s) for a test, which plays all it has buffered (65.6 s) at once. */
        const val LEFT_MS = 50_000L

        /** Between two songs written one after another, by their files' sizes. */
        val EACH_SECOND = longArrayOf(1_100, 900, 1_050, 1_020, 930)
        val EACH_SECOND_AND_A_HALF = longArrayOf(1_500)
        val EACH_FIVE_SECONDS = longArrayOf(5_000)
    }
}
