package app.lyrify.player

import android.app.Application
import android.companion.CompanionDeviceManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.net.NetworkRequest
import android.net.RouteInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.widget.ListView
import androidx.activity.ComponentActivity
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.MediaSessionService
import androidx.mediarouter.R as MediaRouterR
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import app.lyrify.cast.AWAKE_MS
import app.lyrify.cast.BothTvs
import app.lyrify.cast.CastAnswer
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.cast.DLNA_CATEGORY
import app.lyrify.cast.DlnaCard
import app.lyrify.cast.DlnaHttp
import app.lyrify.cast.DlnaNet
import app.lyrify.cast.DlnaPort
import app.lyrify.cast.DlnaSide
import app.lyrify.cast.DlnaTv
import app.lyrify.cast.FakeTv
import app.lyrify.cast.FakeTvSongs
import app.lyrify.audio.CrossfadeEngine
import app.lyrify.audio.OutputKind
import app.lyrify.books.BookMarks
import app.lyrify.cast.GoogleTv
import app.lyrify.cast.GoogleTvCallsTest
import app.lyrify.cast.GoogleTvTest
import app.lyrify.cast.HomeAddressTest
import app.lyrify.cast.HomeAddressTest.Networks.Companion.route
import app.lyrify.cast.LOOPBACK
import app.lyrify.cast.PhoneSide
import app.lyrify.cast.PhoneSideTest
import app.lyrify.cast.PhoneTvs
import app.lyrify.cast.RoomTv
import app.lyrify.cast.ServedSongs
import app.lyrify.cast.SongServer
import app.lyrify.cast.TvDoing
import app.lyrify.cast.TvFixed
import app.lyrify.cast.TvGraph
import app.lyrify.cast.TvLeft
import app.lyrify.cast.TvLog
import app.lyrify.cast.TvParts
import app.lyrify.cast.TvReport
import app.lyrify.cast.TvSongs
import app.lyrify.cast.TvState
import app.lyrify.cast.TvStuck
import app.lyrify.cast.TvTrouble
import app.lyrify.cast.dlnaDevices
import app.lyrify.cast.tvDialog
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.settings.ConnectDevice
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.stats.HeardTime
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayEvents
import app.lyrify.stats.StartedBy
import app.lyrify.tags.TagsGraph
import com.google.android.gms.cast.framework.CastReasonCodes
import com.google.common.collect.ImmutableList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.fail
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowWifiManager
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import com.google.android.gms.cast.CastMediaControlIntent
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

    private val open = mutableListOf<Closeable>()

    @After
    fun close() {
        letGo()
        if (::service.isInitialized) service.destroy()
        scope.cancel()
        // Only now: the service's end asks for the router once more.
        MediaRouter.resetGlobalRouter()
        open.forEach(Closeable::close)
        LibraryGraph.putRepository(null)
        TvGraph.parts = parts
        googleTv(null)
        PhoneSideTest.Tied.run {
            refuses = false
            tied = 0
            refused.clear()
        }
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
        var stood = 0
        service.get().playbackEngine.addListener(object : EngineListener {
            override fun onStood() {
                stood++
            }
        })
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
        assertEquals("a wait is a TV's alone", 0, stood)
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
    private fun googleTv(tv: GoogleTv?) {
        GoogleTv::class.java.getDeclaredField("made").apply { isAccessible = true }.set(null, tv)
        Class.forName("app.lyrify.cast.PhoneTvs").getDeclaredField("made").apply { isAccessible = true }.set(null, null)
    }

    // TEST CHANGED (4.7.1): there are DLNA TVs to pick meanwhile, so the sign is there at once.
    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a service started while Google Play services update has a TV to pick at once, and once they are ready`() {
        GoogleTvTest.Play.services = ConnectionResult.SERVICE_UPDATING
        googleTv(null)
        Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java)).join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        queued(silence("Paper Lantern"))
        assertNotNull("the service takes no TV", TvGraph.tv.value)
        pass(100)
        assertEquals("while they update", TvState.Phone(near = true), TvGraph.tv.value?.state?.value)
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

    // TEST CHANGED (4.7.1): without Google Play services there are DLNA TVs to play on, so on Wi-Fi there is a sign.
    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `without Google Play services there is a sign on Wi-Fi and none off it, and no Cast TV is made`() {
        GoogleTvTest.Play.services = ConnectionResult.SERVICE_MISSING
        googleTv(null)
        val networks = Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java))
        queued(silence("Paper Lantern"))
        assertEquals(TvState.Phone(near = false), TvGraph.tv.value?.state?.value)
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_CELLULAR), "10.0.0.7")
        pass(100)
        assertEquals("on the mobile network", TvState.Phone(near = false), TvGraph.tv.value?.state?.value)
        networks.join(2, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        pass(100)
        assertEquals(TvState.Phone(near = true), TvGraph.tv.value?.state?.value)
        assertNull(GoogleTv::class.java.getDeclaredField("made").apply { isAccessible = true }.get(null))
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common", "androidx.media3.common.util"])
    fun `a phone without Google Play services that never casts plays as one with no casting at all, and nothing of a TV is made`() {
        GoogleTvTest.Play.services = ConnectionResult.SERVICE_MISSING
        PhoneSideTest.Tied.tied = 0
        val phone = app.getSystemService(ConnectivityManager::class.java)
        val networks = Shadow.extract<HomeAddressTest.Networks>(phone)
        // What it tells its callbacks of a network's addresses, it answers when asked too.
        phone.registerNetworkCallback(NetworkRequest.Builder().build(), object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = networks.setLinkProperties(network, link)
        })
        val songs = listOf("Paper Lantern", "Tide Bell", "Amber Mill").map { silence(it, seconds = 4) }
        val none: (Context) -> TvParts? = { null }
        googleTv(null)
        // The first evening also makes what the process makes once.
        val evenings = listOf(none, none, none, none, parts, parts, parts).map { made ->
            TvGraph.parts = made
            told.clear()
            TvLog::class.java.getDeclaredField("kept").apply { isAccessible = true }.set(null, null)
            Power.locks.clear()
            Wifi.locks.clear()
            queued(*songs.toTypedArray())
            val (phonePlayer, calls) = recorded()
            val inStep = inStepWith(phonePlayer)
            networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
            inStep(500)
            assertEquals("the sign", if (made === parts) TvState.Phone(near = true) else null, TvGraph.tv.value?.state?.value)
            player.play()
            inStep(1_000)
            assertTrue("no music", player.isPlaying)
            if (made === parts) nothingOfATv()
            player.seekTo(2_000)
            inStep(500)
            player.pause()
            inStep(500)
            player.play()
            player.seekToNext()
            inStep(500)
            // Gone and back while it plays.
            networks.leave(1)
            inStep(500)
            networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
            inStep(500)
            core.change { it.playNext(listOf(songs[0].ref), QueueSource(SourceKind.SONGS, "songs", ""), now = 2)!!.book }
            passUntil(inStep) { finished().size == 3 && !player.playWhenReady }
            core.change { QueueBook().play(songs.takeLast(2).map { it.ref }, 1, QueueSource(SourceKind.SONGS, "songs", ""), now = 3).book }
            inStep(1_000)
            player.stop()
            inStep(500)
            // The phone's own player ends its threads in its own time.
            val threads = Thread.getAllStackTraces().keys.map { it.name.replace(Regex("\\d+"), "") }.filterNot { it.startsWith("ExoPlayer:") }.toSet()
            Evening(
                calls.toList(),
                told.filterNot { it is PlayEvent.Position }.map { it.javaClass.simpleName },
                finished().map { it.second },
                posts(),
                shadowOf(app as Application).registeredReceivers.map { it.broadcastReceiver.javaClass.name }.toSet(),
                threads,
                shadowOf(app.getSystemService(WifiManager::class.java)).activeLockCount,
                networks.callbacks.size,
            ).also {
                if (made === parts) nothingOfATv()
                letGo()
                service.destroy()
            }
        }
        service = started()
        pass(500)
        val without = evenings[1]
        assertTrue("${without.calls}", listOf("setPlayWhenReady true", "seekTo", "addMediaItems", "stop").all { call -> without.calls.any { it.startsWith(call) } })
        for (evening in evenings.take(4)) assertEquals("evenings alike", without.calls to without.posts, evening.calls to evening.posts)
        for (with in evenings.takeLast(3)) {
            assertEquals("the phone's own player", without.calls, with.calls)
            assertEquals("posts: ${evenings.map { it.posts }}", without.posts, with.posts)
            assertEquals("a thread of a TV's", emptySet<String>(), with.threads - evenings.take(4).flatMap { it.threads }.toSet())
            assertEquals("the phone's network, heard for the sign, once for all services", without.networks + 1, with.networks)
            assertEquals(without.copy(threads = with.threads, networks = with.networks), with)
        }
        assertEquals(without.networks + 1, networks.callbacks.size)
    }

    private data class Evening(val calls: List<String>, val told: List<String>, val finished: List<String>, val posts: Int, val receivers: Set<String>, val threads: Set<String>, val locks: Int, val networks: Int)

    private fun nothingOfATv() {
        assertNull("a Cast TV", GoogleTv::class.java.getDeclaredField("made").apply { isAccessible = true }.get(null))
        fun of(from: Any, name: String): Any? = from.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(from)
        val tvs = Class.forName("app.lyrify.cast.PhoneTvs").getDeclaredField("made").apply { isAccessible = true }.get(null)!!
        assertNull("the list's routes", of(tvs, "routes"))
        assertFalse("a DLNA TV", (of(of(tvs, "port")!!, "made") as Lazy<*>).isInitialized())
        assertEquals("a socket on the Wi-Fi", 0, PhoneSideTest.Tied.tied)
        assertFalse("kept awake", Power.locks.getValue("KJB:tv").isHeld || Wifi.locks.getValue("KJB:tv").isHeld)
    }

    /** What the phone's own player is told from now on: each call and its plain values. */
    private fun recorded(): Pair<ExoPlayer, List<String>> {
        val calls = mutableListOf<String>()
        val slot = CrossfadeEngine::class.java.getDeclaredField("active").apply { isAccessible = true }.get(service.get().playbackEngine)!!
        val field = slot.javaClass.getDeclaredField("player").apply { isAccessible = true }
        val real = field.get(slot) as ExoPlayer
        val told = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { _, call, given ->
            val values = given.orEmpty()
            if (listOf("get", "is").none(call.name::startsWith)) calls += (listOf(call.name) + values.map { if (it is Number || it is Boolean) it else if (it is List<*>) "${it.size} of them" else it?.javaClass?.simpleName }).joinToString(" ")
            try {
                call.invoke(real, *values)
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
        field.set(slot, told)
        return real to calls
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

    /** As [onTv] with a DLNA [room], which reads the [songs] from the phone's own server; the server and the port are the service's as in the app. */
    private fun onRoom(vararg songs: Song, room: RoomTv = room(), fromMs: Long = 0, done: () -> Boolean = { room.aloud && player.isPlaying && onTheTv() != null }): RoomTv {
        val port = DlnaTv(room, scope, SystemClock::elapsedRealtime, tvLog::add)
        served.value = songsAt()
        TvGraph.parts = { TvParts(port) { _, _ -> served } }
        queued(*songs)
        if (fromMs > 0) player.seekTo(fromMs)
        player.play()
        passUntil { player.currentPosition > fromMs + 2_000 }
        told.clear()
        port.connect(room.device)
        hear(room, "the song on the TV", done)
        return room
    }

    private val tvLog = mutableListOf<String>()
    private val served = MutableStateFlow<TvSongs?>(null)

    /** The songs at an address of the phone's that is new. */
    private fun songsAt() = ServedSongs(app, SongServer(LOOPBACK, LOOPBACK, log = {}).also(open::add), { LibrarySettings() }, log = {}, dlna = true)

    /** What KJB's screens show, which hear of the player by its events alone. */
    private fun screen(): () -> PlayerUi {
        shadowOf(app as Application).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), service.get().onBind(Intent(MediaLibraryService.SERVICE_INTERFACE)))
        val connection = PlayerGraph.connection(app)
        connection.attach()
        waitFor("the screen") { connection.ui.value?.playing == true }
        return { checkNotNull(connection.ui.value) }
    }

    private fun PlayerUi.now() = positionAt(SystemClock.elapsedRealtime())

    /** The TV plays the song to its end, unshortened, as the queue may stand after a jump with its remote; then it waits with [held] of the next one. */
    private fun gap(room: RoomTv, held: String) {
        room.asked.clear()
        room.holds = setOf(held)
        hear(room, "the next one at the TV") { room.asked.lastOrNull() == held }
    }

    /** The TV takes the song now, and goes with the phone to [toMs], where it was moved meanwhile. In short steps: each word to the TV and back takes real time. */
    private fun jumped(room: RoomTv, title: String, toMs: Long) {
        pass(1_000)
        room.holds = emptySet()
        hear(room, "the song") { room.aloud && room.title == title && service.get().musicEngine.isPlaying }
        repeat(40) { pass(100) }
        assertTrue("$title: ${player.currentPosition}, and ${room.positionMs} at the TV", room.positionMs in toMs..toMs + 15_000 && abs(player.currentPosition - room.positionMs) < 3_000)
    }

    private fun room(id: String = "uuid:made-up") = RoomTv(SystemClock::elapsedRealtime, id, reads = true).also(open::add)

    /** A made-up song, listed where its file is: KJB opens it itself to hand it out. */
    private fun real(title: String, seconds: Int = 20) = silence(title, seconds).copy(ref = SongRef(File(folder.root, "$title.wav").path))

    private fun onTheTv() = TvGraph.tv.value?.state?.value as? TvState.On

    /** Until [done], and never both sounds at once. */
    private fun hear(room: RoomTv, what: String, done: () -> Boolean) = waitFor(what, { "${TvGraph.tv.value?.state?.value}, told ${room.asked.takeLast(8)}, fetched ${room.got.takeLast(3)}, log ${(tvLog + TvLog.of(app).text().lines()).takeLast(12)}" }) {
        assertFalse("two sounds at once, waiting for $what", room.aloud && service.get().playbackEngine.isPlaying)
        done()
    }

    @Test
    fun `a DLNA TV takes the song playing and gives it back as one play, never both aloud, and the buttons work there`() {
        val songs = arrayOf(real("Paper Lantern", 60), real("Tide Bell", 60), real("Wind Chime", 60))
        val room = onRoom(*songs, fromMs = 20_000)
        repeat(20) { pass(100) }
        assertTrue("${player.currentPosition}, and ${room.positionMs} at the TV", room.positionMs in 20_000L..40_000L && abs(player.currentPosition - room.positionMs) < 3_000)
        assertEquals("one play goes on", 0, told.count { it is PlayEvent.Started || it is PlayEvent.Ended || it is PlayEvent.Seeked })
        assertEquals("read by the TV, by the file's ending", listOf<Pair<String, String?>>("wav" to "audio/mpeg"), room.got)

        player.seekToNext()
        hear(room, "Next") { room.aloud && room.title == "Tide Bell" && player.isPlaying }
        assertEquals(listOf(songs[0].path to PlayEnd.NEXT), told.filterIsInstance<PlayEvent.Ended>().map { it.song.path to it.how })
        player.seekToPreviousMediaItem()
        hear(room, "Previous") { room.aloud && room.title == "Paper Lantern" && player.isPlaying }
        player.seekTo(2, 0)
        hear(room, "the third") { room.aloud && room.title == "Wind Chime" && player.isPlaying }
        player.seekTo(30_000)
        hear(room, "the jump") { room.aloud && room.positionMs > 31_000 && player.currentPosition > 31_000 }

        player.pause()
        hear(room, "the pause") { room.stands == "PAUSED_PLAYBACK" }
        val at = player.currentPosition
        repeat(600) { pass(1_000) }
        assertFalse("aloud by itself", room.aloud || player.playWhenReady)
        player.play()
        hear(room, "the music again") { room.aloud && player.isPlaying }
        assertTrue("from $at to ${room.positionMs}", room.positionMs in at - 2_000..at + 25_000)

        checkNotNull(TvGraph.tv.value).leave()
        waitFor("the TV's silence") { !room.aloud }
        pass(3_000)
        assertFalse("the TV plays on", room.aloud)
        assertFalse("aloud by itself", player.playWhenReady || service.get().playbackEngine.isPlaying)
        assertTrue("${player.currentPosition}", player.currentMediaItemIndex == 2 && player.currentPosition in at - 2_000..at + 25_000)
        player.play()
        hear(room, "the phone") { service.get().playbackEngine.isPlaying }
        assertEquals("sounded there", listOf("Paper Lantern", "Tide Bell", "Paper Lantern", "Wind Chime"), room.heard)
    }

    @Test
    fun `songs a DLNA TV plays to their end are finished plays, Autoplay's next too, and after the last it is silent`() {
        val songs = arrayOf(real("Paper Lantern", 12), real("Tide Bell", 6), real("Wind Chime", 6))
        val room = onRoom(*songs.take(2).toTypedArray())
        source.result = SongsRead.Songs(songs.toList())
        source.stampNow = "v1:2"
        LibraryGraph.repository(app).refresh()
        hear(room, "the second song") { room.aloud && room.title == "Tide Bell" }
        core.change { book -> book.current!!.let { book.suggest(it.id, listOf(it.items.last().uid to songs[2].ref), Suggested.AUTOPLAY) } }
        hear(room, "the end") { finished().size == 3 && !player.playWhenReady }
        assertEquals(songs.map { it.path }, finished().map { it.second })
        assertEquals(songs.map { it.title }, room.ended)
        assertEquals(room.ended, room.heard)
        val starts = told.filterIsInstance<PlayEvent.Started>()
        assertEquals(listOf(StartedBy.AUTO to OutputKind.TV, StartedBy.SUGGESTED to OutputKind.TV), starts.take(2).map { it.start?.by to it.start?.output })
        val heard = told.filterIsInstance<PlayEvent.Position>().filter { it.playId == starts[0].playId && it.playing }.map { it.positionMs }
        assertTrue("$heard", heard.first() < 2_500 && heard.last() > 3_000 && heard.zipWithNext().all { (a, b) -> b - a in -500..6_000 })
        pass(10_000)
        assertFalse("aloud by itself", room.aloud || player.playWhenReady)
    }

    @Test
    fun `on a DLNA TV Repeat plays one song or all again, and Shuffle's order is the TV's`() {
        val songs = arrayOf(real("Paper Lantern", 10), real("Tide Bell", 6), real("Wind Chime", 6))
        val room = onRoom(*songs)
        player.repeatMode = Player.REPEAT_MODE_ONE
        hear(room, "the song once more") { room.heard.size == 2 && room.aloud }
        assertEquals(listOf("Paper Lantern", "Paper Lantern"), room.heard)
        player.repeatMode = Player.REPEAT_MODE_ALL
        hear(room, "all of them again") { room.heard.size == 5 && room.aloud }
        assertEquals(listOf("Paper Lantern", "Paper Lantern", "Tide Bell", "Wind Chime", "Paper Lantern"), room.heard)
        assertEquals(room.ended, finished().map { File(it.second).nameWithoutExtension })
        player.shuffleModeEnabled = true
        hear(room, "two more") { room.heard.size == 7 && room.aloud }
        assertEquals(core.book.value.current!!.items.map { File(it.song.path).nameWithoutExtension }.take(player.currentMediaItemIndex + 1).last(), room.title)
        assertEquals("each one to its end", room.heard.dropLast(1), room.ended)
    }

    @Test
    fun `a song a DLNA TV can't play stands stuck, and Next goes on to the one after it`() {
        val songs = arrayOf(real("Paper Lantern", 8), real("Tide Bell"), real("Wind Chime"))
        val room = room().also { it.refuses = { action, title -> 716.takeIf { action == "SetAVTransportURI" && title == "Tide Bell" } } }
        onRoom(*songs, room = room)
        hear(room, "the second to be stuck") { onTheTv()?.stuck?.uid == core.book.value.current!!.items[1].uid }
        assertEquals(TvTrouble.CANT_PLAY, onTheTv()?.stuck?.why)
        pass(10_000)
        assertFalse(room.aloud || player.playWhenReady)
        player.seekToNext()
        hear(room, "the third") { room.aloud && room.title == "Wind Chime" && player.isPlaying }
        assertEquals(listOf("Paper Lantern", "Wind Chime"), room.heard)
    }

    @Test
    fun `a song a DLNA TV breaks off is said and waits there, Play tries it again and Next goes on`() {
        val room = onRoom(real("Paper Lantern", 120), real("Tide Bell", 60), real("Wind Chime", 60))
        val uids = core.book.value.current!!.items.map { it.uid }
        pass(5_000)
        room.errs = true
        room.remote("Stop")
        hear(room, "the word of it") { onTheTv()?.stuck == TvStuck(uids[0], TvTrouble.TV_STOPPED) }
        val at = player.currentPosition
        val asked = room.asked.size
        pass(30_000)
        assertFalse("aloud by itself", room.aloud || player.playWhenReady)
        assertEquals("sent since", asked, room.asked.size)
        assertEquals("the reason stands", TvStuck(uids[0], TvTrouble.TV_STOPPED), onTheTv()?.stuck)
        // At a new address of the phone's the TV can't have it any more, whoever presses Play there.
        served.value = songsAt()
        hear(room, "the TV without it") { room.asked.size > asked }
        room.errs = false
        room.remote("Play")
        hear(room, "silence") { !room.aloud }
        pass(10_000)
        assertFalse("aloud, and shown as stopped", room.aloud)
        assertEquals("the reason stands", TvStuck(uids[0], TvTrouble.TV_STOPPED), onTheTv()?.stuck)
        player.play()
        hear(room, "Play") { room.aloud && player.isPlaying }
        assertNull(onTheTv()?.stuck)
        assertTrue("from $at to ${room.positionMs}", room.title == "Paper Lantern" && room.positionMs in at - 3_000..at + 40_000)

        room.says = "TRANSITIONING"
        player.seekToNext()
        hear(room, "the word of the second") { onTheTv()?.stuck != null }
        assertEquals("not cut short by the wait for a song's start", TvStuck(uids[1], TvTrouble.TV_STOPPED), onTheTv()?.stuck)
        room.says = null
        hear(room, "the second, slow to say so") { onTheTv()?.stuck == null && player.isPlaying }
        assertEquals("sent once", listOf("Paper Lantern", "Paper Lantern", "Paper Lantern", "Tide Bell"), room.heard)
    }

    @Test
    fun `a DLNA TV that doesn't tell when a song ends has it said, and Next goes on to the one after it`() {
        val room = onRoom(real("Paper Lantern", 60), real("Tide Bell", 12), real("Wind Chime", 60))
        room.tells = false
        room.says = "PLAYING"
        player.seekToNext()
        hear(room, "the word of it") { onTheTv()?.stuck != null }
        assertEquals(TvStuck(core.book.value.current!!.items[1].uid, TvTrouble.NO_END), onTheTv()?.stuck)
        pass(20_000)
        assertEquals("the next one unasked", listOf("Paper Lantern", "Tide Bell") to false, room.heard to player.playWhenReady)
        player.seekToNext()
        hear(room, "Next") { room.aloud && room.title == "Wind Chime" && player.isPlaying }
        assertNull(onTheTv()?.stuck)
    }

    @Test
    fun `a DLNA TV that takes 25 s to say yes to the next song plays it, and nothing is said`() {
        val room = onRoom(real("Paper Lantern", 8), real("Tide Bell", 60))
        room.holds = setOf("Play")
        var paused = 0
        hear(room, "the second at the TV") {
            if (!player.isPlaying) paused++
            room.asked.count { it == "Play" } == 2
        }
        repeat(25) {
            pass(1_000)
            assertNull("after $it s", onTheTv()?.stuck)
            if (!player.isPlaying) paused++
        }
        room.holds = emptySet()
        hear(room, "the second") {
            if (!player.isPlaying) paused++
            room.aloud && service.get().musicEngine.isPlaying
        }
        assertEquals("shown as paused", 0, paused)
        assertEquals(listOf("Paper Lantern", "Tide Bell") to null, room.heard to onTheTv()?.stuck)
    }

    @Test
    fun `a DLNA TV that takes 25 s to say yes to a song picked in the queue plays it, and nothing is said`() {
        val room = onRoom(real("Paper Lantern", 120), real("Tide Bell", 60))
        room.holds = setOf("Play")
        player.seekToNext()
        hear(room, "the second at the TV") { room.asked.count { it == "Play" } == 2 }
        repeat(25) {
            pass(1_000)
            assertNull("after $it s", onTheTv()?.stuck)
        }
        room.holds = emptySet()
        hear(room, "the second") { room.aloud && player.isPlaying }
        assertEquals(listOf("Paper Lantern", "Tide Bell") to null, room.heard to onTheTv()?.stuck)
    }

    @Test
    fun `a pause between two songs of the queue on a DLNA TV holds, and the next one never sounds`() {
        val room = onRoom(real("Paper Lantern", 20), real("Tide Bell", 20), real("Wind Chime", 60))
        gap(room, "SetAVTransportURI")
        player.pause()
        pass(1_000)
        room.holds = emptySet()
        pass(20_000)
        assertEquals(listOf("Paper Lantern") to false, room.heard to player.playWhenReady)
        assertEquals("the song to come", 1 to 0L, player.currentMediaItemIndex to player.currentPosition)
        player.play()
        hear(room, "Play") { room.aloud && room.title == "Tide Bell" && player.isPlaying }

        gap(room, "Play")
        player.pause()
        pass(1_000)
        assertEquals("told before the TV says yes", "Pause", room.asked.last())
        room.holds = emptySet()
        hear(room, "the late yes, silenced") { "Wind Chime" in room.heard && !room.aloud }
        pass(10_000)
        assertFalse("aloud after a pause", room.aloud || player.playWhenReady)
        player.play()
        hear(room, "Play") { room.aloud && room.title == "Wind Chime" && player.isPlaying }
    }

    @Test
    fun `a jump between two songs of the queue on a DLNA TV is the new song's, and Next there goes past it unheard`() {
        val room = onRoom(real("Paper Lantern", 20), real("Tide Bell", 40), real("Wind Chime", 60), real("Night Ferry", 60))
        gap(room, "SetAVTransportURI")
        player.seekTo(20_000)
        jumped(room, "Tide Bell", 20_000)

        gap(room, "SetAVTransportURI")
        player.seekToNext()
        pass(1_000)
        room.holds = emptySet()
        hear(room, "Next") { room.aloud && room.title == "Night Ferry" && player.isPlaying }
        assertEquals(listOf("Paper Lantern", "Tide Bell", "Night Ferry"), room.heard)
    }

    @Test
    fun `a jump while a DLNA TV asks for permission, or loads a song that was picked, is made once the song sounds`() {
        val room = room().also { it.holds = setOf("Play") }
        onRoom(real("Paper Lantern", 120), real("Tide Bell", 120), room = room, done = { room.asked.lastOrNull() == "Play" })
        pass(5_000)
        player.seekTo(60_000)
        jumped(room, "Paper Lantern", 60_000)

        for (held in listOf("SetAVTransportURI", "Play")) {
            room.asked.clear()
            room.holds = setOf(held)
            player.seekTo(1, 0)
            hear(room, "the second at the TV") { room.asked.lastOrNull() == held }
            player.seekTo(40_000)
            jumped(room, "Tide Bell", 40_000)
            player.seekTo(0, 0)
            hear(room, "the first again") { room.aloud && room.title == "Paper Lantern" && service.get().musicEngine.isPlaying }
        }
    }

    @Test
    fun `at a song change on a DLNA TV the screen shows no pause, waits at 0 with a slow one, and is right once the song sounds`() {
        val room = onRoom(real("Paper Lantern", 20), real("Tide Bell", 20), real("Wind Chime", 60))
        val ui = screen()
        for (seconds in listOf(6, 25)) {
            gap(room, "Play")
            repeat(seconds) {
                pass(1_000)
                assertTrue("after $it s: shown paused", ui().playing)
                assertTrue("after $it s: ran on to ${ui().now()}", ui().now() <= 3_000)
            }
            room.holds = emptySet()
            hear(room, "the song") { room.aloud && service.get().musicEngine.isPlaying }
            pass(3_000)
            assertTrue("after $seconds s: ${ui().now()} but ${room.positionMs}", ui().playing && abs(ui().now() - room.positionMs) < 3_000)
        }
        assertEquals(listOf("Paper Lantern", "Tide Bell", "Wind Chime"), room.heard)
    }

    @Test
    fun `a DLNA TV that first asks for permission is waited for at the song's place, and the screen is right once it sounds`() {
        val room = room().also { it.holds = setOf("Play") }
        onRoom(real("Paper Lantern", 120), room = room, done = { room.asked.lastOrNull() == "Play" })
        pass(4_000)
        val ui = screen()
        val at = player.currentPosition
        assertTrue("$at", at > 1_500)
        repeat(17) {
            pass(1_000)
            assertTrue("after $it s: from $at to ${ui().now()}", ui().playing && ui().now() in at..at + 3_000)
        }
        room.holds = emptySet()
        hear(room, "the song") { room.aloud && service.get().musicEngine.isPlaying }
        pass(3_000)
        assertTrue("${ui().now()} but ${room.positionMs}", ui().playing && abs(ui().now() - room.positionMs) < 3_000)
    }

    @Test
    fun `paused while a DLNA TV asks for permission, the screen stands at the song's place`() {
        val room = room().also { it.holds = setOf("Play") }
        onRoom(real("Paper Lantern", 120), room = room, done = { room.asked.lastOrNull() == "Play" })
        pass(4_000)
        val ui = screen()
        val at = player.currentPosition
        pass(5_000)
        player.pause()
        waitFor("the pause on the screen") { !ui().playing }
        pass(10_000)
        assertEquals(at to at, ui().now() to player.currentPosition)
        room.holds = emptySet()
        hear(room, "the late yes, silenced") { room.heard.isNotEmpty() && !room.aloud }
        assertEquals(at, ui().now())
    }

    @Test
    fun `the seconds a DLNA TV still loads the next song aren't heard, and no jump is told to the play counter`() {
        val room = onRoom(real("Paper Lantern", 20), real("Tide Bell", 60))
        gap(room, "Play")
        repeat(30) { pass(1_000) }
        val play = told.filterIsInstance<PlayEvent.Started>().last()
        fun heardMs(): Long = HeardTime(play.durationMs).also { heard ->
            for (event in told.filter { it.playId == play.playId }) if (event is PlayEvent.Position) heard.position(event.positionMs, event.playing, event.at)
        }.heardMs
        assertEquals("while it loads", 0L, heardMs())
        assertEquals("the queue's saved place", 0L, player.currentPosition)
        room.holds = emptySet()
        hear(room, "the song") { room.aloud && room.positionMs > 6_000 }
        waitFor("the counter") { heardMs() > 3_000 }
        assertTrue("${heardMs()} but ${room.positionMs}", heardMs() <= room.positionMs + 1_000)
        assertEquals("jumps in it", 0, told.count { it is PlayEvent.Seeked && it.playId == play.playId })
    }

    @Test
    fun `stopped or paused at a DLNA TV the music stays so till Play, and taken over the TV is left alone`() {
        val room = onRoom(real("Paper Lantern", 120), real("Tide Bell"))
        for (button in listOf("Pause", "Stop")) {
            // The next song is handed over by then.
            pass(5_000)
            room.remote(button)
            hear(room, "$button at the TV") { !player.playWhenReady }
            assertNull("$button: $tvLog", onTheTv()?.stuck)
            val at = player.currentPosition
            pass(20_000)
            assertFalse("$button: aloud by itself", room.aloud || player.playWhenReady)
            player.play()
            hear(room, "Play after $button") { room.aloud && player.isPlaying }
            assertTrue("$button: from $at to ${room.positionMs}", room.title == "Paper Lantern" && room.positionMs in at - 3_000..at + 40_000)
        }
        room.remote("Stop")
        hear(room, "Stop at the TV") { !player.playWhenReady }
        room.remote("Play")
        hear(room, "Play at the TV") { room.aloud && player.isPlaying }
        pass(3_000)
        assertTrue("${player.currentPosition} but ${room.positionMs}", abs(player.currentPosition - room.positionMs) < 20_000)
        room.take()
        hear(room, "the takeover") { (TvGraph.tv.value?.state?.value as? TvState.Phone)?.left == TvLeft.TAKEN }
        pass(15_000)
        assertTrue("theirs plays on", room.aloud && room.title == "Kit's")
        assertFalse("aloud by itself", player.playWhenReady || service.get().playbackEngine.isPlaying)
        assertEquals(0, player.currentMediaItemIndex)
    }

    @Test
    fun `picked on while a DLNA TV still takes a song, only the last one is heard, and none after a pause, though the TV says yes`() {
        val room = onRoom(real("Paper Lantern", 60), real("Tide Bell", 60), real("Wind Chime", 60))
        fun waits() = room.asked.lastOrNull() == "SetAVTransportURI"
        room.holds = setOf("SetAVTransportURI")
        player.seekToNext()
        hear(room, "the second at the TV") { waits() }
        room.asked.clear()
        player.seekToNext()
        hear(room, "the third at the TV") { waits() }
        room.holds = emptySet()
        hear(room, "the third") { room.aloud && player.isPlaying }
        assertEquals(listOf("Paper Lantern", "Wind Chime"), room.heard)

        room.holds = setOf("Play")
        room.asked.clear()
        player.seekTo(0, 0)
        hear(room, "the first at the TV") { room.asked.lastOrNull() == "Play" }
        player.pause()
        pass(1_000)
        room.holds = emptySet()
        repeat(100) {
            pass(100)
            assertFalse("a pause, and then a yes", room.aloud && it > 20 || player.playWhenReady)
        }
        player.play()
        hear(room, "Play") { room.aloud && room.title == "Paper Lantern" && player.isPlaying }
    }

    @Test
    fun `the phone stays awake for as long as a song plays on a DLNA TV, and not once it is paused`() {
        val room = onRoom(real("Paper Lantern", 900))
        repeat(3) {
            repeat(AWAKE_MS.toInt() / 1_000 + 10) { pass(1_000) }
            assertTrue("asleep in the song", Power.locks.getValue("KJB:tv").isHeld && Wifi.locks.getValue("KJB:tv").isHeld)
            assertTrue(room.aloud && player.isPlaying)
        }
        player.pause()
        pass(2_000)
        assertFalse(Power.locks.getValue("KJB:tv").isHeld || Wifi.locks.getValue("KJB:tv").isHeld)
    }

    @Test
    fun `a DLNA TV lost and found goes on, a pause asked for meanwhile holds, and one that stays away leaves the phone paused`() {
        val room = onRoom(real("Paper Lantern", 300), real("Tide Bell"))
        room.off = true
        hear(room, "the break") { TvGraph.tv.value?.state?.value is TvState.Lost }
        pass(5_000)
        room.off = false
        hear(room, "the return") { onTheTv() != null }
        hear(room, "the music, by itself") { room.aloud && service.get().musicEngine.isPlaying }
        assertEquals("one start", listOf("Paper Lantern"), room.heard)

        room.off = true
        hear(room, "the second break") { TvGraph.tv.value?.state?.value is TvState.Lost }
        player.pause()
        room.off = false
        hear(room, "the pause") { onTheTv() != null && !room.aloud }
        pass(5_000)
        assertFalse(room.aloud || player.playWhenReady)
        player.play()
        hear(room, "the music again") { room.aloud && player.isPlaying }

        room.off = true
        waitFor("the TV given up") { (TvGraph.tv.value?.state?.value as? TvState.Phone)?.left == TvLeft.LOST }
        pass(5_000)
        assertFalse("aloud by itself", player.playWhenReady || service.get().playbackEngine.isPlaying)
        assertEquals(0, player.currentMediaItemIndex)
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

    /**
     * The app's own parts on a Wi-Fi, Google's side a stand-in or not there without [cast], and the first of [songs] playing on
     * the phone. With [found] every search asks at that TV alone, and [sent] has where each request went: nothing in a test asks the home network.
     */
    private fun atHome(vararg songs: Song, cast: Boolean = true, found: RoomTv? = null): Pair<BothTvs, GoogleTvCallsTest.FakeCast> {
        GoogleTvTest.Play.services = if (cast) ConnectionResult.SUCCESS else ConnectionResult.SERVICE_MISSING
        val google = GoogleTvCallsTest.FakeCast()
        googleTv(if (cast) GoogleTv(google, SystemClock::elapsedRealtime, TvLog.of(app)::google) else null)
        if (found != null) {
            val log = TvLog.of(app)::dlna
            val phone = PhoneSide(app, log)
            val side = object : DlnaSide by phone {
                override fun net() = phone.net()?.let { net -> DlnaNet(net.address, net.prefix, net.vpn, { noted(net.socket(it)) }, net.bind) }

                override fun search(net: DlnaNet) = dlnaDevices(net.address, net.prefix, DlnaHttp(net.socket), net.bind, found.searchedAt, collectMs = 500, log = log).also { searches.incrementAndGet() }
            }
            val tvs = PhoneTvs(app, side, side.near(), scope) { DlnaTv(side, scope, SystemClock::elapsedRealtime, log).let { DlnaPort(it, it.waitsForYes, it::connect) } }
            Class.forName("app.lyrify.cast.PhoneTvs").getDeclaredField("made").apply { isAccessible = true }.set(null, tvs)
        }
        Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java)).join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        queued(*songs)
        player.play()
        passUntil { player.currentPosition > 2_000 }
        return PhoneTvs.of(app).port to google
    }

    /** Each state from now on, however short. */
    private fun states(): List<TvState> = mutableListOf<TvState>().also { states ->
        scope.launch(Dispatchers.Unconfined) { checkNotNull(TvGraph.tv.value).state.collect { states += it } }
    }

    private val sent = CopyOnWriteArrayList<InetAddress>()
    private val made = CopyOnWriteArrayList<Socket>()
    private val searches = AtomicInteger()

    /** [own], with the address it is asked to go to in [sent], whether it gets there or not. */
    private fun noted(own: Socket) = object : Socket() {
        override fun connect(to: SocketAddress, timeout: Int) {
            sent += (to as InetSocketAddress).address
            own.connect(to, timeout)
        }

        override fun getInputStream() = own.getInputStream()

        override fun getOutputStream() = own.getOutputStream()

        override fun close() = own.close()
    }.also { made += own }

    /** Every socket was asked to go to the TV and nowhere else. One that never went, for a look given up for a command, was closed. */
    private fun onlyTheTv() {
        assertEquals("asked to go to", setOf<InetAddress>(LOOPBACK), sent.toSet())
        val idle = made.filter { !it.isConnected }
        waitFor("the end of the ${idle.size} of ${made.size} sockets that never went") { idle.all { it.isConnected || it.isClosed } }
    }

    /** A VPN that lets no app around it: the phone refuses every socket tied to the Wi-Fi. It takes what its [routes] say, and with these nothing at home. */
    private fun vpn(on: Boolean, vararg routes: RouteInfo = arrayOf(route("100.64.0.0/10"), route("100.100.100.100/32"))) {
        val networks = Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java))
        PhoneSideTest.Tied.refuses = on
        if (!on) return networks.leave(2)
        networks.join(2, listOf(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI), "100.64.0.9", vpn = true, routes = routes.toList())
        val active = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, 2, 0, true, NetworkInfo.State.CONNECTED)
        networks.addNetwork(ShadowNetwork.newInstance(2), active)
        networks.setActiveNetworkInfo(active)
    }

    private fun GoogleTvCallsTest.FakeCast.pick() {
        told.onStarting("Rook's TV")
        told.onStarted("Rook's TV", LOOPBACK)
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a DLNA TV gets the song at an address that ends as its file and a Cast TV at one that doesn't, whichever was picked before`() {
        val (tvs, google) = atHome(real("Paper Lantern", 60))
        val room = room()
        repeat(2) { round ->
            room.got.clear()
            tvs.connect(room.device)
            hear(room, "its first word, round $round") { room.got.isNotEmpty() }
            assertEquals("round $round", setOf("wav"), room.got.map { it.first }.toSet())
            hear(room, "the DLNA TV, round $round") { room.aloud && player.isPlaying }
            val before = google.loaded.size
            google.pick()
            waitFor("the Cast TV, round $round") { google.loaded.size > before }
            val path = URI(google.loaded.last().single().url).path
            assertFalse("round $round: $path", '.' in path)
        }
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `with a VPN on that refuses the Wi-Fi's sockets a DLNA TV is found at the tap and plays song after song, all from the phone's own address there`() {
        vpn(on = true)
        val room = room()
        val (tvs, _) = atHome(real("Paper Lantern", 60), real("Tide Bell", 60), cast = false, found = room)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_Lyrify_Main)
        assertEquals("asked for before the tap", 0, sent.size)
        assertTrue("KJB's own list", PhoneTvs.of(app).open(activity, dark = true))
        val list = ShadowDialog.getLatestDialog().findViewById<ListView>(MediaRouterR.id.mr_chooser_list)
        waitFor("the TV in the list") { list.adapter.count == 1 }
        list.performItemClick(list.adapter.getView(0, null, list), 0, 0)
        hear(room, "the song") { room.aloud && player.isPlaying }
        waitFor("its volume") { tvs.card.value?.volume != null }
        player.setDeviceVolume(6, 0)
        waitFor("the volume") { room.volume == 18 }
        player.pause()
        hear(room, "the pause") { room.stands == "PAUSED_PLAYBACK" }
        player.play()
        hear(room, "the music again") { room.aloud && player.isPlaying }
        player.seekTo(40_000)
        hear(room, "the jump") { room.aloud && room.positionMs > 41_000 }
        hear(room, "the next song by itself") { room.aloud && room.title == "Tide Bell" && player.isPlaying }
        pass(2_000)
        assertEquals(listOf("Paper Lantern", "Tide Bell"), room.heard)
        assertEquals("what it was told, came from", setOf(InetAddress.getByName("127.0.0.2")), room.from)
        assertEquals("the songs are at", setOf("127.0.0.2"), room.given.map { URI(it).host }.toSet())
        assertEquals("fetched", 2, room.got.size)
        onlyTheTv()
        assertTrue("a refused socket left open", PhoneSideTest.Tied.refused.isNotEmpty() && PhoneSideTest.Tied.refused.all { it.isClosed })
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a VPN that comes on in the middle of a song at a DLNA TV and goes in the next one is not heard, and nothing says lost`() {
        TvLog::class.java.getDeclaredField("kept").apply { isAccessible = true }.set(null, null)
        val room = room()
        val (tvs, _) = atHome(real("Paper Lantern", 35), real("Tide Bell", 30), real("Wind Chime", 30), found = room)
        tvs.connect(room.device)
        hear(room, "the song") { room.aloud && player.isPlaying }
        val states = states()
        val calls = room.calls.get()
        assertTrue("$calls words, ${PhoneSideTest.Tied.tied} sockets tied", PhoneSideTest.Tied.tied >= calls)

        vpn(on = true)
        pass(1_500)
        room.from.clear()
        repeat(150) { pass(100) }
        assertTrue("silent with the VPN on", room.aloud && player.isPlaying)
        assertEquals("told from", setOf(InetAddress.getByName("127.0.0.2")), room.from)
        hear(room, "the next song by itself") { room.aloud && room.title == "Tide Bell" && player.isPlaying }

        vpn(on = false)
        PhoneSideTest.Tied.tied = 0
        hear(room, "the third song by itself") { room.aloud && room.title == "Wind Chime" && player.isPlaying }
        assertTrue("tied again", PhoneSideTest.Tied.tied > 0)
        assertEquals(listOf<TvState>(TvState.On(room.device.name)), states)
        assertEquals("one song server for all three", 1, room.given.map { URI(it).run { host to port } }.toSet().size)
        onlyTheTv()
        assertTrue("a refused socket left open", PhoneSideTest.Tied.refused.isNotEmpty() && PhoneSideTest.Tied.refused.all { it.isClosed })
        val log = TvLog.of(app)
        waitFor("the log") { "sockets tied true from now on" in log.text() }
        assertEquals("said once each", listOf(1, 1), listOf(false, true).map { tied -> log.text().lines().count { "sockets tied $tied from now on" in it } })
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a VPN that takes all the phone sends in the middle of a song gets no word meant for a DLNA TV, which is lost till the VPN goes`() {
        TvLog::class.java.getDeclaredField("kept").apply { isAccessible = true }.set(null, null)
        val room = room()
        val (tvs, _) = atHome(real("Paper Lantern", 300), found = room)
        tvs.connect(room.device)
        hear(room, "the song") { room.aloud && player.isPlaying }
        waitFor("its volume") { player.deviceVolume == 10 }
        val states = states()
        val lost = TvState.Lost(room.device.name)
        fun nothingGoes(vararg routes: String, until: () -> Boolean) {
            vpn(on = true, *routes.map(::route).toTypedArray())
            pass(1_500)
            room.from.clear()
            val before = made.size
            fun nothing() = assertEquals("sockets made with ${routes.toList()}, and the TV told from", 0 to emptySet<InetAddress>(), made.size - before to room.from)
            player.setDeviceVolume(6, 0)
            repeat(30) { pass(100) }
            nothing()
            hear(room, "the end of the wait", until)
            nothing()
        }
        nothingGoes("0.0.0.0/0") { TvGraph.tv.value?.state?.value == lost }
        assertEquals("the key", 30, room.volume)
        vpn(on = false)
        hear(room, "the music, by itself") { onTheTv() != null && room.aloud && player.isPlaying }
        assertEquals("one start", listOf("Paper Lantern"), room.heard)

        // One with routes to its own network, and to the one at home that it shares.
        nothingGoes("100.64.0.0/10", "100.100.100.100/32", "127.0.0.0/24") { TvGraph.tv.value?.state?.value is TvState.Phone }
        assertEquals(listOf(TvState.On(room.device.name), lost, TvState.On(room.device.name), lost, TvState.Phone(near = true, left = TvLeft.LOST)), states)
        val log = TvLog.of(app)
        waitFor("the log: ${log.text()}") { log.text().lines().count { "held back, a VPN's route covers the TV" in it } == 2 }
        pass(5_000)
        assertFalse("aloud by itself", player.playWhenReady || service.get().playbackEngine.isPlaying)
        assertTrue("a refused socket left open", PhoneSideTest.Tied.refused.isNotEmpty() && PhoneSideTest.Tied.refused.all { it.isClosed })
        onlyTheTv()
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `with a VPN on that carries no IPv4 KJB doesn't hold back the keys nor the next song for a DLNA TV`() {
        // Whether the phone lets them through is Android's to say: nothing of that is here.
        vpn(on = true, route("fd00::/8"), route("::/0"), route("0.0.0.0/0", RouteInfo.RTN_UNREACHABLE))
        val room = room()
        val (tvs, _) = atHome(real("Paper Lantern", 30), real("Tide Bell", 30), found = room)
        tvs.connect(room.device)
        hear(room, "the song") { room.aloud && player.isPlaying }
        waitFor("its volume") { player.deviceVolume == 10 }
        player.setDeviceVolume(6, 0)
        waitFor("the key") { room.volume == 18 }
        hear(room, "the next song by itself") { room.aloud && room.title == "Tide Bell" && player.isPlaying }
        assertEquals("told from", setOf(InetAddress.getByName("127.0.0.2")), room.from)
        onlyTheTv()
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `with a VPN on a DLNA TV let go of after the phone went to another Wi-Fi gets no late Stop there, at the same address`() {
        TvLog::class.java.getDeclaredField("kept").apply { isAccessible = true }.set(null, null)
        val room = room()
        val (tvs, _) = atHome(real("Paper Lantern", 60), found = room)
        vpn(on = true)
        tvs.connect(room.device)
        hear(room, "the song") { room.aloud && player.isPlaying }
        val networks = Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java))
        networks.join(3, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        networks.leave(1)
        // What was on its way before.
        pass(1_500)
        room.from.clear()
        val before = made.size
        tvs.leaveDlna()
        repeat(170) { pass(100) }
        assertEquals("sockets made, and the TV told from", 0 to emptySet<InetAddress>(), made.size - before to room.from)
        val log = TvLog.of(app)
        waitFor("the log: ${log.text()}") { "held back, the Wi-Fi has gone" in log.text() }
        onlyTheTv()
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `with a VPN on that takes all the phone sends the tap asks for no DLNA TV, and the list says that a VPN is on`() {
        TvLog::class.java.getDeclaredField("kept").apply { isAccessible = true }.set(null, null)
        vpn(on = true, route("0.0.0.0/0"))
        val room = room()
        atHome(real("Paper Lantern", 60), cast = false, found = room)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_Lyrify_Main)
        assertTrue("KJB's own list", PhoneTvs.of(app).open(activity, dark = true))
        val dialog = ShadowDialog.getLatestDialog()
        fun line() = arrayListOf<View>().also { dialog.window!!.decorView.findViewsWithText(it, "A VPN is on.", View.FIND_VIEWS_WITH_TEXT) }.count { it.isShown }
        waitFor("a second search") { searches.get() > 1 }
        assertEquals("TVs, sockets, and the line", listOf(0, 0, 1), listOf(dialog.findViewById<ListView>(MediaRouterR.id.mr_chooser_list).adapter.count, made.size, line()))
        val log = TvLog.of(app)
        waitFor("the log") { "the search broke off, ConnectException" in log.text() }
        assertFalse("a search went out", "searched, " in log.text())
        dialog.dismiss()
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a DLNA TV stopped and another one picked before its end has come, by the app's own parts, end, connecting and connected come in that order and the music goes over`() {
        val (tvs, _) = atHome(real("Paper Lantern", 60))
        val first = room()
        val second = room("uuid:second")
        val name = second.device.name
        tvs.connect(first.device)
        hear(first, "the first TV") { first.aloud && player.isPlaying }
        val states = states()
        val at = first.positionMs
        tvs.leaveDlna()
        tvs.connect(second.device)
        hear(second, "the second TV") {
            assertFalse("both TVs at once", first.aloud && second.aloud)
            second.aloud && player.isPlaying
        }
        assertEquals(listOf(TvState.On(first.device.name), TvState.Phone(near = true), TvState.Connecting(name), TvState.On(name)), states)
        assertTrue("${second.positionMs} after $at", second.positionMs in at - 3_000..at + 15_000)
        assertFalse(first.aloud)
        assertEquals(true, tvs.card.value?.connected)
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a Cast TV picked while a DLNA TV is still connecting gets the music, and that one nothing, by the app's own parts`() {
        val (tvs, google) = atHome(real("Paper Lantern", 60))
        val room = room()
        val device = room.device
        room.off = true
        tvs.connect(device)
        pass(1_500)
        assertEquals(TvState.Connecting(device.name), TvGraph.tv.value?.state?.value)
        assertTrue("the phone plays on meanwhile", service.get().playbackEngine.isPlaying)
        google.pick()
        waitFor("the song at the Cast TV") { google.loaded.isNotEmpty() }
        room.from.clear()
        room.off = false
        repeat(30) { pass(500) }
        assertEquals("the DLNA TV let go of", emptySet<InetAddress>(), room.from)
        assertEquals("Rook's TV" to null, onTheTv()?.name to tvs.card.value)
        assertEquals("told to the DLNA TV", emptyList<String>(), room.asked)
        assertFalse("two sounds at once", service.get().playbackEngine.isPlaying)
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a DLNA TV picked while a Cast TV is still connecting gets the music, and that one nothing, by the app's own parts`() {
        val (tvs, google) = atHome(real("Paper Lantern", 60))
        val room = room()
        val device = room.device
        google.told.onStarting("Rook's TV")
        assertEquals(TvState.Connecting("Rook's TV"), TvGraph.tv.value?.state?.value)
        tvs.connect(device)
        assertEquals("the Cast TV let go of, with nothing of KJB's to stop", listOf(false), google.left)
        // It got through all the same, too late.
        google.told.onStarted("Rook's TV", LOOPBACK)
        assertEquals("and again once it is there", listOf(false, false), google.left)
        hear(room, "the song at the DLNA TV") { room.aloud && player.isPlaying }
        assertEquals(device.name, onTheTv()?.name)
        assertEquals("loaded at the Cast TV", 0, google.loaded.size)
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a DLNA TV picked again by hand in a break goes on with its song and has its card again, by the app's own parts`() {
        val room = room()
        val (tvs, _) = atHome(real("Paper Lantern", 60), found = room)
        val device = room.device
        tvs.connect(device)
        hear(room, "the TV") { room.aloud && player.isPlaying }
        waitFor("its volume") { tvs.card.value?.volume == 0.5f }
        val states = states()
        room.off = true
        hear(room, "the break") { TvGraph.tv.value?.state?.value is TvState.Lost }
        assertEquals(false, tvs.card.value?.connected)
        room.off = false
        tvs.connect(device)
        hear(room, "the way back") { onTheTv() != null && player.isPlaying }
        repeat(100) { pass(100) }
        assertEquals("its volume on the new card", DlnaCard(connected = true, volume = 0.5f), tvs.card.value)
        assertEquals(listOf(TvState.On(device.name), TvState.Lost(device.name), TvState.On(device.name)), states)
        assertEquals("one start", 1, room.asked.count { it == "SetAVTransportURI" })
        assertEquals(true, tvs.card.value?.connected)
        tvs.leaveDlna()
        waitFor("the TV's silence") { !room.aloud }
        assertEquals(null, tvs.card.value)
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `the volume keys move a DLNA TV and its own remote moves them, and where its volume stands still they do nothing any more`() {
        val room = room()
        val (tvs, _) = atHome(real("Paper Lantern", 60), found = room)
        tvs.connect(room.device)
        hear(room, "the song") { room.aloud && player.isPlaying }
        waitFor("its volume") { player.deviceVolume == 10 }
        assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE, player.deviceInfo.playbackType)
        player.increaseDeviceVolume(0)
        waitFor("a key") { room.volume == 33 }
        room.volume = 45
        waitFor("its remote") { player.deviceVolume == 15 }
        room.ignores = setOf("SetVolume")
        repeat(2) {
            player.increaseDeviceVolume(0)
            repeat(20) { pass(100) }
        }
        waitFor("a fixed volume") { !player.isCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS) }
        assertEquals(DlnaCard(connected = true, volume = null) to 45, tvs.card.value to room.volume)
        assertTrue("the music with it", room.aloud && player.isPlaying)
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `no TV of either kind is searched for before the sign is tapped nor after, but the DLNA TV or Cast TV that got lost`() {
        val room = room()
        val (_, google) = atHome(real("Paper Lantern", 300), found = room)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_Lyrify_Main)
        fun quiet(what: String, looks: Boolean = false) {
            val before = searches.get()
            repeat(100) { pass(100) }
            assertEquals(what, before to looks, searches.get() to google.searching)
        }
        quiet("before the tap")
        assertEquals("before the tap", listOf(0, 0, 0), listOf(searches.get(), google.starts, sent.size))
        // Google's side opens the list then, with the DLNA TVs in it.
        assertFalse(PhoneTvs.of(app).open(activity, dark = true))
        quiet("before the list")
        val both = MediaRouteSelector.Builder().addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)).addControlCategory(DLNA_CATEGORY).build()
        val dialog = tvDialog(activity, dark = true, both)
        dialog.show()
        val list = dialog.findViewById<ListView>(MediaRouterR.id.mr_chooser_list)!!
        waitFor("the TV in the list") { list.adapter.count == 1 }
        list.performItemClick(list.adapter.getView(0, null, list), 0, 0)
        hear(room, "the DLNA TV") { room.aloud && player.isPlaying }
        quiet("on the DLNA TV")

        val before = searches.get()
        room.off = true
        hear(room, "the search for the lost one") { TvGraph.tv.value?.state?.value is TvState.Lost && searches.get() > before }
        assertFalse("a Cast TV with it", google.searching)
        room.off = false
        hear(room, "the way back") { onTheTv() != null && player.isPlaying }
        quiet("back on it")

        google.pick()
        waitFor("the song at the Cast TV") { google.loaded.isNotEmpty() }
        quiet("on the Cast TV")
        google.told.onNear(false)
        google.told.onEnded(2156, CastReasonCodes.CASTING_STOPPED)
        google.told.onNear(true)
        google.runPosted()
        assertTrue("the lost Cast TV", google.searching)
        quiet("a DLNA TV with it", looks = true)
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a TV whose volume can't be moved says so on its card, a DLNA TV after two keys that did nothing and a Cast TV at once, and nothing of it is left on the next TV`() {
        val room = room()
        val (tvs, google) = atHome(real("Paper Lantern", 300), found = room)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_Lyrify_Main)
        fun fixed() = (TvGraph.tv.value?.state?.value as? TvState.On)?.fixed
        PhoneTvs.of(app).open(activity, dark = true)
        val list = tvDialog(activity, dark = true, MediaRouteSelector.Builder().addControlCategory(DLNA_CATEGORY).build())
        list.show()
        val rows = list.findViewById<ListView>(MediaRouterR.id.mr_chooser_list)!!
        waitFor("the TV in the list") { rows.adapter.count == 1 }
        rows.performItemClick(rows.adapter.getView(0, null, rows), 0, 0)
        hear(room, "the DLNA TV") { room.aloud && player.isPlaying }
        waitFor("its volume") { player.deviceVolume == 10 }
        val card = tvDialog(activity, dark = true, selector = null)
        card.show()
        fun line() = arrayListOf<View>().also { card.window!!.decorView.findViewsWithText(it, "This TV's volume only moves with its own remote.", View.FIND_VIEWS_WITH_TEXT) }.size
        fun slider() = card.findViewById<View>(MediaRouterR.id.mr_volume_slider).isShown

        room.volumeMs = 2_000
        repeat(2) {
            player.increaseDeviceVolume(0)
            repeat(3) { pass(100) }
        }
        waitFor("a slow TV") { room.volume == 36 && player.deviceVolume == 12 }
        assertEquals("it follows", 0 to true, line() to slider())
        room.volumeMs = 0
        room.ignores = setOf("SetVolume")
        repeat(2) {
            assertEquals("before the second key's end", 0, line())
            player.increaseDeviceVolume(0)
            repeat(20) { pass(100) }
        }
        waitFor("the line") { line() == 1 }
        assertEquals(false to TvFixed.FOUND, slider() to fixed())
        repeat(100) { pass(100) }
        assertEquals("it stays", 1 to 36, line() to room.volume)
        card.dismiss()

        google.pick()
        waitFor("the song at the Cast TV") { google.loaded.isNotEmpty() }
        assertEquals("the next TV", null, fixed())
        google.told.onVolume(null)
        waitFor("a Cast TV's fixed volume") { fixed() == TvFixed.SAID }
        room.ignores = emptySet()
        tvs.connect(room.device)
        hear(room, "the DLNA TV again") { room.aloud && player.isPlaying }
        assertEquals("the DLNA TV after it", null, fixed())
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class, HomeAddressTest.Networks::class, PhoneSideTest.Tied::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a DLNA TV without a volume says so on its card from the start, and the volume keys ask nothing of it`() {
        val room = RoomTv(SystemClock::elapsedRealtime, volumes = false, reads = true).also(open::add)
        atHome(real("Paper Lantern", 300), found = room)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_Lyrify_Main)
        PhoneTvs.of(app).open(activity, dark = true)
        val list = tvDialog(activity, dark = true, MediaRouteSelector.Builder().addControlCategory(DLNA_CATEGORY).build())
        list.show()
        val rows = list.findViewById<ListView>(MediaRouterR.id.mr_chooser_list)!!
        waitFor("the TV in the list") { rows.adapter.count == 1 }
        val states = states()
        rows.performItemClick(rows.adapter.getView(0, null, rows), 0, 0)
        hear(room, "the DLNA TV") { room.aloud && player.isPlaying }
        val card = tvDialog(activity, dark = true, selector = null)
        card.show()
        shadowOf(Looper.getMainLooper()).idle()
        fun says() = arrayListOf<View>().also { card.window!!.decorView.findViewsWithText(it, "This TV's volume only moves with its own remote.", View.FIND_VIEWS_WITH_TEXT) }.count { it.isShown } to card.findViewById<View>(MediaRouterR.id.mr_volume_slider).isShown
        assertEquals("the line and the slider", 1 to false, says())
        repeat(3) {
            player.increaseDeviceVolume(0)
            repeat(20) { pass(100) }
        }
        assertEquals("after the keys", 1 to false, says())
        assertEquals(listOf<TvState>(TvState.On(room.device.name, fixed = TvFixed.SAID)), states.filterIsInstance<TvState.On>())
        assertFalse("asked of it", "SetVolume" in room.asked)
        card.dismiss()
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

    /** The player's own thread, at a stand but in [inStepWith]'s steps. */
    private var held: ShadowLooper? = null

    /** The player's thread works by itself again: the player's end waits for it. */
    private fun letGo() {
        held?.unPause()
        held = null
    }

    /**
     * As [pass], with [player]'s own thread working only in these steps. By itself it works by the computer's time, so its
     * news lands before or after a step by chance, and Media3 posts once more or less. Its audio needs Media3's clock on
     * the phone's: instrumentedPackages with androidx.media3.common.util.
     */
    private fun inStepWith(player: ExoPlayer): (Long) -> Unit {
        val main = shadowOf(Looper.getMainLooper())
        val own = shadowOf(player.playbackLooper).also { held = it }
        own.pause()
        return { ms ->
            repeat((ms / 100).toInt()) {
                main.idleFor(Duration.ofMillis(100))
                // Songs are read on threads of their own: a step waits for them, 5 s of the computer's time at most. Read and
                // not ready yet, a song's length known, the player waits for the phone's clock, so for the next step.
                val until = System.nanoTime() + 5_000_000_000
                while (true) {
                    own.idle()
                    main.idle()
                    if (!player.isLoading && (player.playbackState != Player.STATE_BUFFERING || player.duration != C.TIME_UNSET)) break
                    if (System.nanoTime() > until) fail("the player has been reading for 5 s in one step: state ${player.playbackState}, loading ${player.isLoading}, at ${player.currentPosition}")
                    Thread.sleep(1)
                }
            }
        }
    }

    /** Until [done], 30 s at most: what is not by then, the test's own assertion says. */
    private fun passUntil(pass: (Long) -> Unit = ::pass, done: () -> Boolean) {
        val until = System.nanoTime() + 30_000_000_000
        while (!done() && System.nanoTime() < until) pass(100)
    }

    private fun waitFor(what: String, saw: () -> String = { "" }, done: () -> Boolean) {
        passUntil(done = done)
        if (done()) return
        val stands = if (::service.isInitialized) player.run { "state $playbackState, play $playWhenReady, held back by $playbackSuppressionReason, at $currentPosition, read to $bufferedPosition, loading $isLoading, error ${playerError?.errorCodeName}" } else "no service yet"
        fail("waited 30 s for $what: $stands ${saw()}")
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
