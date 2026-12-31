package app.lyrify.player

import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.media3.datasource.FileDataSource
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.MediaSessionService
import app.lyrify.cast.CastAnswer
import app.lyrify.Lyrify
import app.lyrify.cast.FakeTv
import app.lyrify.cast.FakeTvSongs
import app.lyrify.audio.OutputKind
import app.lyrify.books.BookMarks
import app.lyrify.cast.GoogleTv
import app.lyrify.cast.GoogleTvCallsTest
import app.lyrify.cast.GoogleTvTest
import app.lyrify.cast.HomeAddressTest
import app.lyrify.cast.TvDoing
import app.lyrify.cast.TvGraph
import app.lyrify.cast.TvLeft
import app.lyrify.cast.TvLog
import app.lyrify.cast.TvParts
import app.lyrify.cast.TvReport
import app.lyrify.cast.TvState
import app.lyrify.cast.TvStuck
import app.lyrify.cast.TvTrouble
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.settings.ConnectDevice
import app.lyrify.settings.Settings
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayEvents
import app.lyrify.stats.StartedBy
import app.lyrify.tags.TagsGraph
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
import org.robolectric.shadows.AssociationInfoBuilder
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowWifiManager
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaError
import com.google.android.gms.common.ConnectionResult

/** What the play counter and Remember my place are told by the real service, session and players, over made-up songs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [PlaybackServiceTest.Storage::class, PlaybackServiceTest.Track::class, PlaybackServiceTest.Power::class, PlaybackServiceTest.Wifi::class], instrumentedPackages = ["androidx.media3.datasource"])
class PlaybackServiceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val app: Context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val source = FakeLibrarySource()
    private val told = mutableListOf<PlayEvent>()
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var core: PlayerCore

    /** KJB's own, put back after each test. */
    private val parts = TvGraph.parts

    /** The session's player, as the notification, the lock screen and a car have it. */
    private val player: Player get() = checkNotNull(service.get().onGetSession(ControllerInfo.createTestOnlyControllerInfo(app.packageName, 0, 0, 0, 0, true, Bundle.EMPTY, true))).player

    /** The service with [songs] in its queue, paused on the first; what it tells the play counter goes to [told]. */
    private fun queued(vararg songs: Song, marks: BookMarks = BookMarks()) {
        source.result = SongsRead.Songs(songs.toList())
        LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope, io = Dispatchers.Main, compute = Dispatchers.Main, marks = flowOf(marks)))
        forget()
        core = PlayerGraph.core(app)
        waitFor("the queues") { core.ready.value }
        core.change { QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book }
        service = started()
        waitFor("the queue on the session") { player.mediaItemCount == songs.size && player.playbackState == Player.STATE_READY }
        val tracker = PlaybackService::class.java.getDeclaredField("tracker").apply { isAccessible = true }.get(service.get())
        PlayTracker::class.java.getDeclaredField("events").apply { isAccessible = true }.let { events ->
            val counter = events.get(tracker) as PlayEvents
            events.set(tracker, PlayEvents { told += it; counter.onEvent(it) })
        }
    }

    private fun started(): ServiceController<PlaybackService> =
        Robolectric.buildService(PlaybackService::class.java, Intent("android.media.browse.MediaBrowserService")).create().bind()

    /** The player's own graph is made again at its next use. */
    private fun forget() = listOf("connection", "core", "extras").forEach { PlayerGraph::class.java.getDeclaredField(it).apply { isAccessible = true }.set(PlayerGraph, null) }

    @After
    fun close() {
        if (::service.isInitialized) service.destroy()
        scope.cancel()
        LibraryGraph.putRepository(null)
        TvGraph.parts = parts
        googleTv(null)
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

    /** A TV picked while the first song plays, the queue being [songs]. */
    private fun onTv(vararg songs: Song, marks: BookMarks = BookMarks(), lengthOf: (Long) -> Long = { 20_000 }): FakeTv {
        val tv = FakeTv(scope, SystemClock::elapsedRealtime, lengthOf)
        TvGraph.parts = { TvParts(tv) { _, _ -> flowOf(FakeTvSongs()) } }
        queued(*songs, marks = marks)
        player.play()
        passUntil { player.currentPosition > 2_000 }
        told.clear()
        assertNotNull("the service takes no TV", TvGraph.tv.value)
        connect(tv)
        return tv
    }

    /** The process's own connection to a TV. */
    private fun googleTv(tv: GoogleTv?) = GoogleTv::class.java.getDeclaredField("made").apply { isAccessible = true }.set(null, tv)

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a service started while Google Play services update has a TV to pick once they are ready`() {
        GoogleTvTest.Play.services = ConnectionResult.SERVICE_UPDATING
        googleTv(null)
        Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java)).join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        queued(silence("Paper Lantern"))
        assertNotNull("the service takes no TV", TvGraph.tv.value)
        assertEquals(TvState.Phone(near = false), TvGraph.tv.value?.state?.value)
        GoogleTvTest.Play.services = ConnectionResult.SUCCESS
        pass(10_000)
        assertEquals(TvState.Phone(near = true), TvGraph.tv.value?.state?.value)
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `with KJB's own parts a TV gets the song from the phone, and nothing of Google's starts before a tap`() {
        GoogleTvTest.Play.services = ConnectionResult.SUCCESS
        TvLog::class.java.getDeclaredField("kept").apply { isAccessible = true }.set(null, null)
        val google = GoogleTvCallsTest.FakeCast()
        googleTv(GoogleTv(google, SystemClock::elapsedRealtime, TvLog.of(app)::google))
        Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java)).join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        // Listed where their files are: KJB opens them itself to hand them out.
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell")).map { it.copy(ref = SongRef(File(folder.root, "${it.title}.wav").path)) }
        queued(*songs.toTypedArray())
        player.play()
        passUntil { player.currentPosition > 2_000 }
        assertNotNull("the service takes no TV", TvGraph.tv.value)
        google.told.onNear(true)
        assertEquals(TvState.Phone(near = true), TvGraph.tv.value?.state?.value)
        assertEquals("Google's library started", 0, google.starts)

        google.told.onStarting("Rook's TV")
        google.told.onStarted("Rook's TV", InetAddress.getByName("127.0.0.1") as Inet4Address)
        // A TV that reaches no song, then one that gets it and can't play it.
        for ((song, why) in listOf(songs[0] to TvTrouble.CANT_REACH, songs[1] to TvTrouble.CANT_PLAY)) {
            val before = google.loaded.size
            var tried = before
            if (song === songs[1]) player.seekToNext()
            waitFor("$why") {
                google.loaded.drop(tried).forEach { load ->
                    tried++
                    val url = URI(load.first().url)
                    if (why == TvTrouble.CANT_PLAY) {
                        assertArrayEquals(File(song.path).readBytes(), url.toURL().readBytes())
                    } else {
                        assertThrows(IOException::class.java) { url.resolve("/none").toURL().readBytes() }
                    }
                    pass(100)
                    repeat(google.unanswered) { google.answer(CastAnswer(CastStatusCodes.FAILED, MediaError.ERROR_TYPE_LOAD_FAILED, "2100 LOAD_FAILED")) }
                }
                (TvGraph.tv.value?.state?.value as? TvState.On)?.stuck != null && tried > before
            }
            assertEquals(why, (TvGraph.tv.value?.state?.value as TvState.On).stuck?.why)
        }
        val log = TvLog.of(app)
        waitFor("the log") { "server: GET audio 200" in log.text() && "connected, IPv4" in log.text() }
        assertTrue(log.text(), listOf("Paper", "Tide", "Rook", "127.0", "http", "another line").none { it in log.text() })
    }

    @Test
    fun `the song after the one that plays on a TV is in the log once its turn comes`() {
        TvLog::class.java.getDeclaredField("kept").apply { isAccessible = true }.set(null, null)
        val tv = onTv(silence("Paper Lantern"), silence("Tide Bell"))
        passUntil { tv.aloud && tv.uid == core.book.value.current?.items?.get(1)?.uid }
        val log = TvLog.of(app)
        waitFor("the next song in the log") { "next song: " in log.text() }
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `without Google Play services the player has no TV, so there is no sign`() {
        GoogleTvTest.Play.services = ConnectionResult.SERVICE_MISSING
        queued(silence("Paper Lantern"))
        assertNull(TvGraph.tv.value)
    }

    private fun connect(tv: FakeTv, back: Boolean = false) {
        if (!back) tv.events.onConnecting("Rook's TV")
        tv.events.onConnected("Rook's TV", InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) as Inet4Address, back)
        passUntil { tv.aloud && player.isPlaying }
    }

    @Test
    fun `the session's player goes to a TV and back as one play, and its buttons work there`() {
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell"))
        val tv = onTv(*songs)
        assertTrue(TvGraph.tv.value?.state?.value is TvState.On)
        assertTrue("${player.currentPosition}", player.currentPosition in 2_000L..5_000L)
        assertEquals(2, player.mediaItemCount)
        assertEquals("one play goes on", 0, told.count { it is PlayEvent.Started || it is PlayEvent.Ended || it is PlayEvent.Seeked })
        assertTrue("awake for the TV", Power.locks.getValue("KJB:tv").isHeld)
        assertEquals("the phone holds nothing", emptyList<Long>(), service.get().playbackEngine.loaded)
        assertNotNull("nor the audio focus", shadowOf(app.getSystemService(AudioManager::class.java)).lastAbandonedAudioFocusRequest)

        player.seekToNext()
        passUntil { tv.aloud && tv.uid == core.book.value.current?.items?.get(1)?.uid }
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(1, core.book.value.current?.index)
        assertEquals(listOf(songs[0].path to PlayEnd.NEXT), told.filterIsInstance<PlayEvent.Ended>().map { it.song.path to it.how })
        player.pause()
        passUntil { tv.doing == TvDoing.PAUSED }
        player.seekTo(7_000)
        player.play()
        passUntil { tv.aloud && tv.positionMs > 8_000 }

        checkNotNull(TvGraph.tv.value).leave()
        val place = player.currentPosition
        assertTrue("$place", place in 7_900L..9_000L)
        assertFalse("asleep again", Power.locks.getValue("KJB:tv").isHeld)
        pass(3_000)
        assertFalse("aloud by itself", player.playWhenReady || service.get().playbackEngine.isPlaying)
        assertEquals(1 to place, player.currentMediaItemIndex to player.currentPosition)
        player.play()
        passUntil { service.get().playbackEngine.isPlaying && player.currentPosition > place }
        assertEquals("the second song is one play", 1, told.count { it is PlayEvent.Started })
    }

    @Test
    fun `why the TV was left is told till the phone plays again or another one is picked`() {
        val tv = onTv(silence("Paper Lantern"))
        fun left() = (TvGraph.tv.value?.state?.value as? TvState.Phone)?.left
        // As the app, the notification, a headset, the widget and a car ask, and straight at the phone's player as a Camp does.
        for ((who, play) in listOf<Pair<String, () -> Unit>>("the session" to { player.play() }, "the player" to { service.get().playbackEngine.setPlayWhenReady(true) })) {
            tv.events.onEnded(asked = false)
            tv.fresh()
            pass(2_000)
            assertEquals(who, TvLeft.LOST, left())
            play()
            waitFor("the phone to play by $who") { service.get().playbackEngine.isPlaying }
            assertNull("the phone plays again by $who", left())
            connect(tv)
        }
        tv.events.onEnded(asked = false)
        tv.events.onConnecting("Kit's TV")
        assertNull(left())
        // One that never got the music: the phone played on, so its playing is no news.
        player.play()
        waitFor("the phone") { service.get().playbackEngine.isPlaying }
        tv.events.onEnded(asked = false)
        pass(2_000)
        assertEquals(TvLeft.NOT_CONNECTED, left())
    }

    @Test
    fun `what happens on a TV is kept in its log, the phone's screen too, and no song's name`() {
        // One made for this test's own files.
        TvLog::class.java.getDeclaredField("kept").apply { isAccessible = true }.set(null, null)
        val tv = onTv(silence("Paper Lantern"))
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        pass(3_000)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        pass(100)
        tv.events.onFailed(null, null, "2100")
        tv.events.onRefused(1, unchanged = false, "7")
        // How it stands, asked after a failure it named no song for.
        pass(200)
        tv.events.onBroken()
        checkNotNull(TvGraph.tv.value).leave()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        pass(100)
        val log = TvLog.of(app)
        passUntil { log.text().endsWith(" on the phone") }
        assertTrue(log.text(), log.text().endsWith(" on the phone"))
        val lines = log.text().lines().map { it.drop("01-01 00:00:00 ".length) }
        val steps = listOf("KJB ", "connecting", "on the TV", "load ", "load ", "PLAYING", "screen off", "screen on", "song failed, code 2100", "call 1 refused, code 7", "last word from the TV", "connection broken", "on the phone")
        var at = 0
        for (step in steps) {
            val found = lines.drop(at).indexOfFirst { it.startsWith(step) }
            assertTrue("no \"$step\" from line $at on: $lines", found >= 0)
            at += found + 1
        }
        assertEquals("nothing of the screen once it is over", 2, lines.count { it.startsWith("screen") })
        assertTrue("$lines", lines.none { line -> listOf("Paper", "Rook", ".wav", "http").any { it in line } })
    }

    @Test
    fun `Next in the session off a song the TV can't play plays the one after it, but not where the music was paused`() {
        val tv = onTv(silence("Paper Lantern"), silence("Tide Bell"), silence("Wind Chime"), silence("Night Ferry"), silence("Salt Road"))
        val uids = core.book.value.current!!.items.map { it.uid }
        tv.cantPlay = setOf(uids[1], uids[3])
        fun stuck() = (TvGraph.tv.value?.state?.value as? TvState.On)?.stuck?.uid
        player.seekToNext()
        waitFor("the second song to be stuck") { stuck() == uids[1] }
        assertFalse(player.playWhenReady)
        player.seekToNext()
        waitFor("the third song") { tv.aloud && tv.uid == uids[2] && player.isPlaying }

        player.pause()
        passUntil { tv.doing == TvDoing.PAUSED }
        player.seekToNext()
        waitFor("the fourth song to be stuck") { stuck() == uids[3] }
        player.seekToNext()
        waitFor("the fifth song") { tv.doing == TvDoing.PAUSED && tv.uid == uids[4] }
        pass(2_000)
        assertFalse(tv.aloud || player.playWhenReady)
    }

    @Test
    fun `a stuck song whose file is gone leaves the queue, and the one after it waits for Play`() {
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell"), silence("Wind Chime"))
        val tv = onTv(*songs)
        val uids = core.book.value.current!!.items.map { it.uid }
        tv.cantPlay = setOf(uids[1])
        player.seekToNext()
        waitFor("the second song to be stuck") { (TvGraph.tv.value?.state?.value as? TvState.On)?.stuck?.uid == uids[1] }
        source.result = SongsRead.Songs(listOf(songs[0], songs[2]))
        source.stampNow = "v1:2"
        LibraryGraph.repository(app).refresh()
        waitFor("the third song") { tv.uid == uids[2] && tv.doing != TvDoing.LOADING }
        pass(2_000)
        assertFalse("nobody asked for it", tv.aloud || player.playWhenReady)
        player.play()
        waitFor("its Play") { tv.aloud && tv.uid == uids[2] && player.isPlaying }
    }

    @Test
    fun `a song queued next while the TV's connection is broken plays there next, and one that ended meanwhile is a finished play`() {
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell"), silence("Wind Chime"))
        val tv = onTv(*songs)
        waitFor("the songs to come") { tv.has.size == 3 }
        fun broken(ms: Long, change: () -> Unit = {}) {
            tv.cut = true
            tv.events.onBroken()
            change()
            pass(ms)
            tv.cut = false
            connect(tv, back = true)
            pass(1_000)
        }
        broken(3_000) { core.change { it.playNext(listOf(songs[2].ref), QueueSource(SourceKind.SONGS, "songs", ""), now = 2)!!.book } }
        assertEquals(core.book.value.current!!.items.map { it.uid }, tv.has.map { it.uid })
        passUntil { finished().size == 1 && player.isPlaying }
        assertEquals(songs[2].path, core.book.value.current?.current?.song?.path)
        broken(20_000)
        assertEquals(listOf(songs[0].path, songs[2].path), finished().map { it.second })
        assertEquals(songs[1].path, core.book.value.current?.current?.song?.path)
    }

    @Test
    fun `the last song taken out while the TV's connection is broken ends the queue with the song before it, paused at the first`() {
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell"), silence("Wind Chime"))
        val tv = onTv(*songs)
        val uids = core.book.value.current!!.items.map { it.uid }
        player.seekToNext()
        waitFor("the second song") { tv.aloud && tv.uid == uids[1] && tv.has.size == 2 && player.isPlaying }
        tv.cut = true
        tv.events.onBroken()
        core.change { it.remove(it.current!!.id, uids[2])!!.book }
        pass(25_000)
        assertTrue("the TV is on it", tv.aloud && tv.uid == uids[2])
        tv.cut = false
        tv.events.onConnected("Rook's TV", InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) as Inet4Address, back = true)
        pass(2_000)
        assertFalse("nobody asked for it", tv.aloud || player.playWhenReady)
        assertEquals(listOf(songs[1].path), finished().map { it.second })
        assertEquals(0 to 0L, player.currentMediaItemIndex to player.currentPosition)
        assertEquals(songs[0].path, core.book.value.current?.current?.song?.path)
    }

    @Test
    fun `the last song picked with the TV's remote and taken out while the connection is broken leaves the song before it paused at its place`() {
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell"), silence("Wind Chime"))
        val tv = onTv(*songs, lengthOf = { 200_000 })
        val uids = core.book.value.current!!.items.map { it.uid }
        player.seekToNext()
        waitFor("the second song") { tv.aloud && tv.uid == uids[1] && tv.has.size == 2 && player.isPlaying }
        pass(5_000)
        tv.cut = true
        tv.events.onBroken()
        val at = player.currentPosition
        tv.remoteNext()
        core.change { it.remove(it.current!!.id, uids[2])!!.book }
        pass(5_000)
        assertTrue("the TV is on it", tv.aloud && tv.uid == uids[2])
        tv.cut = false
        tv.events.onConnected("Rook's TV", InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) as Inet4Address, back = true)
        pass(2_000)
        assertFalse("nobody asked for it", tv.aloud || player.playWhenReady)
        assertEquals(emptyList<String>(), finished().map { it.second })
        assertEquals(songs[1].path, core.book.value.current?.current?.song?.path)
        assertEquals(1 to at, player.currentMediaItemIndex to player.currentPosition)
        assertTrue("$at", at > 4_000)
        player.play()
        waitFor("its Play") { tv.aloud && tv.uid == uids[1] && player.isPlaying }
    }

    @Test
    fun `End of song on a TV stops the music before the next song, though the TV takes no pause while it changes songs`() {
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell"))
        val tv = onTv(*songs)
        val sleep = PlayerGraph.extras(app).sleep
        sleep.value = sleepAfter(1)
        waitFor("the second song, paused") { sleep.value == null && tv.doing == TvDoing.PAUSED && tv.uid == core.book.value.current!!.items[1].uid }
        pass(1_000)
        assertEquals(listOf(songs[0].path), finished().map { it.second })
        assertFalse("the TV plays on", tv.aloud || player.playWhenReady)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(0L to 0L, player.currentPosition to tv.positionMs)
        assertEquals("nothing of it was heard", "load [${core.book.value.current!!.items[1].uid}] 0 false", tv.calls.last { it.startsWith("load") })
    }

    @Test
    fun `a long song that comes up on a TV goes on from its kept place`() {
        val mix = silence("Night Ferry Mix").copy(durationMs = 2_400_000)
        val tv = onTv(silence("Paper Lantern"), mix, lengthOf = { if (it == core.book.value.current!!.items[1].uid) 2_400_000 else 20_000 })
        val extras = PlayerGraph.extras(app)
        waitFor("song state") { extras.readable }
        extras.change { it.withPlace(mix.ref, 1_390_000) }
        waitFor("the mix at its place") { finished().size == 1 && tv.aloud && minOf(tv.positionMs, player.currentPosition) >= 1_390_000 }
        assertTrue("${tv.positionMs}", tv.positionMs in 1_390_000L..1_396_000L)
        assertTrue("${player.currentPosition}", player.currentPosition in 1_390_000L..1_396_000L)
    }

    @Test
    fun `a file marked Not a book goes to the TV like any song, a podcast and a book's part stay on the phone`() {
        val mix = silence("Tide Bell").copy(isAudiobook = true)
        val podcast = silence("Wind Chime").copy(isPodcast = true)
        val part = silence("Night Ferry")
        val tv = onTv(silence("Paper Lantern"), mix, podcast, part, marks = BookMarks(songs = setOf(part.path), notSongs = setOf(mix.path)))
        val uids = core.book.value.current!!.items.map { it.uid }
        fun stuck() = (TvGraph.tv.value?.state?.value as? TvState.On)?.stuck
        player.seekToNext()
        waitFor("the second song's turn") { stuck() != null || tv.aloud && tv.uid == uids[1] }
        assertNull(stuck())
        for (uid in uids.drop(2)) {
            player.seekToNext()
            waitFor("the next one's turn") { stuck()?.uid == uid || tv.aloud && tv.uid == uid }
            assertEquals(TvStuck(uid, TvTrouble.PHONE_ONLY), stuck())
        }
    }

    @Test
    fun `Play after Stop plays on the TV again`() {
        val tv = onTv(silence("Paper Lantern"))
        player.stop()
        pass(1_000)
        assertFalse(tv.aloud)
        player.play()
        waitFor("the TV again") { tv.aloud && player.isPlaying }
    }

    @Test
    fun `back from the TV a song plays at the speed its sheet shows, not at that of the song before`() {
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell"))
        val tv = onTv(*songs)
        val phone = service.get().playbackEngine
        val extras = PlayerGraph.extras(app)
        waitFor("song state") { extras.readable }
        extras.change { it.copy(speeds = mapOf(songs[0].path to Speed(1.5f))) }
        waitFor("the first song's speed") { phone.playbackParameters.speed == 1.5f }
        assertEquals("the TV plays it as it is", 1f, player.playbackParameters.speed)
        player.seekToNext()
        waitFor("the second song") { tv.aloud && tv.uid == core.book.value.current!!.items[1].uid && player.isPlaying }
        checkNotNull(TvGraph.tv.value).leave()
        waitFor("the queue on the phone") { phone.loaded.size == 2 }
        player.play()
        waitFor("the phone") { phone.isPlaying }
        pass(500)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("as it is heard", 1f, phone.playbackParameters.speed)
    }

    @Test
    fun `Stop on a TV lets the phone sleep`() {
        onTv(silence("Paper Lantern"))
        assertTrue(Power.locks.getValue("KJB:tv").isHeld && Wifi.locks.getValue("KJB:tv").isHeld)
        player.stop()
        pass(100)
        assertEquals("the phone's wake, its Wi-Fi", false to false, Power.locks.getValue("KJB:tv").isHeld to Wifi.locks.getValue("KJB:tv").isHeld)
    }

    @Test
    fun `the Wi-Fi is let go of in time when nothing more is said`() {
        val awake = stayAwake(app, "KJB:test", 5_000)
        val wifi = Wifi.locks.getValue("KJB:test")
        repeat(2) {
            awake(true)
            pass(4_000)
            assertTrue(wifi.isHeld)
        }
        pass(2_000)
        assertFalse(wifi.isHeld)
    }

    @Test
    fun `the last song before End of song, and one that repeats a part, are alone on the TV`() {
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell"), silence("Wind Chime"))
        val tv = onTv(*songs)
        val extras = PlayerGraph.extras(app)
        waitFor("the songs to come") { tv.has.size == 3 }
        fun has(songs: Int) = passUntil { tv.has.size == songs }.let { tv.has.size }
        extras.sleep.value = sleepAfter(1)
        assertEquals("End of song", 1, has(1))
        extras.sleep.value = sleepAfter(2)
        assertEquals("two songs", 2, has(2))
        extras.sleep.value = null
        assertEquals("no timer", 3, has(3))
        extras.change { it.copy(part = AbPart(songs[0].path, 1_000, 15_000)) }
        assertEquals("a part", 1, has(1))
        extras.change { it.copy(part = null) }
        assertEquals("no part", 3, has(3))
    }

    @Test
    fun `earbuds that connect never start the music on a TV, nor on the phone while one is being connected`() {
        val tv = onTv(silence("Paper Lantern"))
        player.pause()
        waitFor("the pause") { tv.doing == TvDoing.PAUSED }
        // The phone's own name is what Robolectric gives an output.
        val buds = AssociationInfoBuilder.newBuilder().setId(7).setPackageName(app.packageName).setDisplayName(Build.MODEL).build()
        shadowOf(app.getSystemService(CompanionDeviceManager::class.java)).addAssociation(buds)
        shadowOf(app.getSystemService(AudioManager::class.java)).setAudioDevicesForAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            ImmutableList.of(AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()),
        )
        var picked = false
        scope.launch { picked = Lyrify.settings(app).update { it.copy(playback = it.playback.withConnectDevice(ConnectDevice(7, "Kit's buds"))) } }
        waitFor("the settings") { picked }
        val connects = Robolectric.buildService(ConnectService::class.java).create()
        /** The Plays sent as the earbuds connect. */
        fun plays(): Int {
            connects.get().onDeviceAppeared(buds)
            pass(2_000)
            return generateSequence { shadowOf(RuntimeEnvironment.getApplication()).nextStartedService }.count { it.action == Intent.ACTION_MEDIA_BUTTON }
        }
        try {
            assertEquals("on the TV", 0, plays())
            checkNotNull(TvGraph.tv.value).leave()
            pass(500)
            assertEquals("on the phone", 1, plays())
            tv.events.onConnecting("Kit's TV")
            assertEquals("while one is being connected", 0, plays())
        } finally {
            connects.destroy()
            StartWhenConnected.sent = null
        }
    }

    @Test
    fun `songs the TV plays to their end are finished plays, heard all along, none of them on the phone's own output`() {
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell"), silence("Wind Chime"))
        val tv = onTv(*songs)
        passUntil { finished().size == 2 }
        assertEquals(songs.take(2).map { it.path }, finished().map { it.second })
        val starts = told.filterIsInstance<PlayEvent.Started>()
        assertEquals(songs.drop(1).map { it.path }, starts.map { it.song.path })
        assertEquals(listOf(StartedBy.AUTO, StartedBy.AUTO), starts.map { it.start?.by })
        assertEquals(listOf(OutputKind.TV, OutputKind.TV), starts.map { it.start?.output })
        val heard = told.filterIsInstance<PlayEvent.Position>().filter { it.playId == starts[0].playId && it.playing }.map { it.positionMs }
        assertTrue("$heard", heard.first() < 2_000 && heard.last() > 14_000 && heard.zipWithNext().all { (a, b) -> b - a in -500..6_000 })
        waitFor("the third song") { tv.aloud && player.isPlaying && player.currentMediaItemIndex == 2 }
        assertEquals("the TV went on by itself", 1, tv.calls.count { it.startsWith("load") })
    }

    @Test
    fun `a song left by the TV's own remote is not finished, and songs that passed unheard are a play each`() {
        val songs = arrayOf(silence("Paper Lantern"), silence("Tide Bell"), silence("Wind Chime"), silence("Night Ferry"))
        val tv = onTv(*songs)
        val uids = core.book.value.current!!.items.map { it.uid }
        passUntil { tv.has.size == 4 }
        pass(1_000)
        tv.silent = true
        tv.events.onReport(TvReport(tv.answered, TvDoing.PLAYING, uids[2], 3_000))
        assertEquals(listOf(songs[0].path to PlayEnd.UNKNOWN, songs[1].path to PlayEnd.FINISHED), told.filterIsInstance<PlayEvent.Ended>().map { it.song.path to it.how })
        assertEquals(listOf(songs[1].path, songs[2].path), told.filterIsInstance<PlayEvent.Started>().map { it.song.path })
        assertEquals(uids[2], core.book.value.current?.current?.uid)
    }

    @Test
    fun `the volume keys are the TV's while the music is there, and the phone's own again after`() {
        val tv = onTv(silence("Paper Lantern"))
        // A TV that doesn't say how loud it is, or whose volume is fixed: the keys do nothing, on the phone neither.
        assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE, player.deviceInfo.playbackType)
        assertFalse(player.isCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS))
        tv.events.onVolume(0.5f)
        pass(100)
        assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE to 10, player.deviceInfo.playbackType to player.deviceVolume)
        player.increaseDeviceVolume(0)
        player.increaseDeviceVolume(0)
        player.decreaseDeviceVolume(0)
        player.setDeviceVolume(0, 0)
        player.decreaseDeviceVolume(0)
        assertEquals(listOf(0.55f, 0.6f, 0.55f, 0f, 0f).map { "volume $it" }, tv.calls.filter { it.startsWith("volume") })
        assertNull("a car's or a watch's mute", runCatching { player.setDeviceMuted(true, 0) }.exceptionOrNull())
        tv.events.onVolume(null)
        pass(100)
        assertFalse(player.isCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS))
        checkNotNull(TvGraph.tv.value).leave()
        pass(100)
        assertEquals(DeviceInfo.PLAYBACK_TYPE_LOCAL, player.deviceInfo.playbackType)
        assertFalse(player.isCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS))
    }

    @Test
    fun `the service ending on a TV ends the TV's music and keeps the place`() {
        val tv = onTv(silence("Paper Lantern"))
        passUntil { player.currentPosition > 6_000 }
        service.destroy()
        assertEquals("leave true", tv.calls.lastOrNull { it.startsWith("leave") })
        assertNull("the port may outlive it", tv.listener)
        assertNull(TvGraph.tv.value)
        assertTrue("${core.book.value.current?.positionMs}", core.book.value.current!!.positionMs in 6_000L..7_000L)
        // Started again, it stands paused on the phone.
        service = started()
        waitFor("the queue again") { player.mediaItemCount == 1 && player.playbackState == Player.STATE_READY }
        assertTrue("${player.currentPosition}", player.currentPosition in 6_000L..7_000L)
        assertFalse(player.playWhenReady)
        assertEquals(TvState.Phone(), TvGraph.tv.value?.state?.value)
    }

    /** The service with a song never played, no news of it left to post, and the TV it can go to. */
    private fun neverPlayed(): FakeTv {
        val tv = FakeTv(scope, SystemClock::elapsedRealtime) { 20_000 }
        TvGraph.parts = { TvParts(tv) { _, _ -> flowOf(FakeTvSongs()) } }
        queued(silence("Paper Lantern"))
        pass(10_000)
        assertFalse("in the foreground before", inForeground)
        posts()
        return tv
    }

    /** KJB's screens gone, their controller with them: Android keeps a service nobody is bound to only in the foreground. */
    private fun leaveKjb() {
        val token = checkNotNull(service.get().onGetSession(ControllerInfo.createTestOnlyControllerInfo(app.packageName, 0, 0, 0, 0, true, Bundle.EMPTY, true))).token
        val screens = MediaController.Builder(app, token).buildAsync()
        waitFor("the screens' controller") { screens.isDone }
        screens.get().release()
        pass(10_000)
    }

    private val inForeground: Boolean get() = shadowOf(service.get()).run { lastForegroundNotification != null && !isForegroundStopped }

    /** How often the service was put in the foreground since the last call: Media3 starts it anew with each notification there. */
    private fun posts(): Int = generateSequence { shadowOf(service.get()).nextStartedService }.count { it.component?.className == PlaybackService::class.java.name }

    private fun picked(tv: FakeTv) = tv.events.run {
        onConnecting("Rook's TV")
        onConnected("Rook's TV", InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) as Inet4Address, back = false)
    }

    @Test
    fun `a TV picked with the music paused stays connected as KJB is left, in the foreground, and nothing is posted again and again`() {
        val tv = neverPlayed()
        picked(tv)
        waitFor("the song on the TV") { tv.doing == TvDoing.PAUSED }
        leaveKjb()
        assertTrue("Android ends the service, and the TV with it", inForeground)
        posts()
        pass(60_000)
        assertEquals("posted with nothing new", 0, posts())
        assertTrue(inForeground && TvGraph.tv.value?.state?.value is TvState.On)
        assertEquals("let go of", emptyList<String>(), tv.calls.filter { it.startsWith("leave") })
        assertFalse(player.playWhenReady)
    }

    @Test
    fun `the service is in the foreground at once as a TV is picked, and no longer when that one doesn't connect`() {
        val tv = neverPlayed()
        tv.events.onConnecting("Rook's TV")
        waitFor("the foreground, while KJB shows") { inForeground }
        pass(100)
        assertEquals("one update as it begins", 1, posts())
        leaveKjb()
        assertTrue(inForeground)
        tv.events.onEnded(asked = false)
        waitFor("the foreground's end, with no TV") { !inForeground }
        assertEquals(TvLeft.NOT_CONNECTED, (TvGraph.tv.value?.state?.value as? TvState.Phone)?.left)
    }

    @Test
    fun `a break keeps the service in the foreground till the TV is back or given up, then Media3's own rule holds`() {
        val tv = neverPlayed()
        picked(tv)
        waitFor("the song on the TV") { tv.doing == TvDoing.PAUSED }
        leaveKjb()
        tv.events.onBroken()
        pass(50_000)
        assertTrue(TvGraph.tv.value?.state?.value is TvState.Lost)
        assertTrue("gone in the break", inForeground)
        tv.events.onConnected("Rook's TV", InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) as Inet4Address, back = true)
        pass(10_000)
        assertTrue("gone with the TV back", inForeground && TvGraph.tv.value?.state?.value is TvState.On)
        tv.events.onBroken()
        pass(65_000)
        assertEquals(TvLeft.LOST, (TvGraph.tv.value?.state?.value as? TvState.Phone)?.left)
        assertFalse("held with no TV", inForeground)
        assertFalse(player.playWhenReady)
    }

    @Test
    fun `music paused on a TV for longer than Media3 waits keeps it, and back on the phone the service is let go of`() {
        val tv = onTv(silence("Paper Lantern"))
        player.pause()
        passUntil { tv.doing == TvDoing.PAUSED }
        leaveKjb()
        pass(MediaSessionService.DEFAULT_FOREGROUND_SERVICE_TIMEOUT_MS + 60_000)
        assertTrue("Android ends the service, and the TV with it", inForeground)
        assertTrue(TvGraph.tv.value?.state?.value is TvState.On)
        checkNotNull(TvGraph.tv.value).leave()
        pass(10_000)
        assertFalse("held with no TV", inForeground)
    }

    @Test
    fun `KJB swiped away with the music paused on a TV ends the service, and the TV with it`() {
        val tv = neverPlayed()
        picked(tv)
        waitFor("the song on the TV") { tv.doing == TvDoing.PAUSED }
        assertTrue(inForeground)
        service.get().onTaskRemoved(null)
        assertTrue("goes on by itself", shadowOf(service.get()).isStoppedBySelf)
        service.destroy()
        assertEquals("leave true", tv.calls.lastOrNull { it.startsWith("leave") })
        service = started()
    }

    @Test
    fun `on a TV each part of the service follows the music, and what is the phone's own stays with the phone`() {
        val lantern = silence("Paper Lantern")
        val tv = onTv(lantern)
        val phone = service.get().playbackEngine
        assertTrue("a song's writer knows it is open", lantern.path in checkNotNull(TagsGraph.player).holding())
        // The sleep timer fades the phone's player, never the TV, and pauses the TV.
        val sleep = PlayerGraph.extras(app).sleep
        sleep.value = SleepTimer.ByTime(SystemClock.elapsedRealtime() + 2_000, minutes = 1)
        passUntil { phone.volume < 0.5f }
        assertTrue(tv.aloud)
        passUntil { sleep.value == null }
        passUntil { tv.doing == TvDoing.PAUSED }
        assertFalse(player.playWhenReady)
        assertEquals(1f, phone.volume)
        assertEquals(emptyList<String>(), tv.calls.filter { it.startsWith("volume") })
        // The parts told apart by what they take, as only one of the two engines has songs at a time.
        val parts = mapOf(
            "player/Sleep.kt" to true, "player/PlaybackExtras.kt" to true, "player/PlayerYield.kt" to true, "books/BookPlayback.kt" to true,
            "player/CampPart.kt" to false, "audio/OutputRoutes.kt" to false,
        )
        for ((file, music) in parts) {
            val source = File("src/main/java/app/lyrify/$file").readText()
            assertEquals(file, music to !music, source.contains("service.musicEngine") to source.contains("service.playbackEngine"))
        }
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

    /** The phone's wake locks by their names: of Robolectric's own only the last one made can be asked. */
    @Implements(PowerManager::class)
    class Power : ShadowPowerManager() {
        @Implementation
        override fun newWakeLock(flags: Int, tag: String): PowerManager.WakeLock = super.newWakeLock(flags, tag).also { locks[tag] = it }

        companion object {
            val locks = ConcurrentHashMap<String, PowerManager.WakeLock>()
        }
    }

    /** The phone's Wi-Fi locks by their names, as [Power] has the others. */
    @Implements(WifiManager::class)
    class Wifi : ShadowWifiManager() {
        @Implementation
        override fun createWifiLock(lockType: Int, tag: String): WifiManager.WifiLock = super.createWifiLock(lockType, tag).also { locks[tag] = it }

        companion object {
            val locks = ConcurrentHashMap<String, WifiManager.WifiLock>()
        }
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
