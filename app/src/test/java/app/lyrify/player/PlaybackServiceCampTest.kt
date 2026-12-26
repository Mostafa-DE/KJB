package app.lyrify.player

import android.app.Application
import android.media.AudioTrack
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLink
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.ClockSample
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.PostAnswer
import app.lyrify.huddle.StepOut
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.settings.CampSettings
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import kotlin.math.sin

/**
 * The playback service itself, its player and the app's own Camp, hosted by Wren with Kit invited: nothing goes on the
 * network. Each song is a WAV file, which Media3 plays without a decoder. The phone's clock goes with the real one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [PacedAudioTrack::class])
class PlaybackServiceCampTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val putBack = mutableListOf<() -> Unit>()
    private var movedAt = System.nanoTime()

    private lateinit var ferry: Song
    private lateinit var tin: Song
    private lateinit var camp: Camp
    private lateinit var core: PlayerCore
    private lateinit var service: ServiceController<PlaybackService>
    private val engine get() = service.get().playbackEngine

    @Before
    fun start() {
        ferry = tone("Ferry", 440, id = 1)
        tin = tone("Tin Roof", 330, id = 2)
        val library = LibraryGraph.putRepository(LibraryRepository(FakeLibrarySource(SongsRead.Songs(listOf(ferry, tin))), flowOf(Settings().let { it.copy(playback = it.playback.copy(skipShortClips = false)) }), scope))
        putBack += { LibraryGraph.putRepository(library) }
        camp = HuddleGraph.camp(app)
        val link = Camp::class.java.getDeclaredField("link").apply { isAccessible = true }
        val real = link.get(camp) as CampLink
        val ahead = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.CAMP_LEVEL)
        link.set(camp, object : CampLink by real {
            override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer = PostAnswer.POSTED

            override fun hold(): Job = Job()

            override suspend fun huddle(): HuddleState = HuddleState(name = "Wren", self = "s-wren", friends = listOf(kit))

            override suspend fun serverClock(): ClockSample {
                val sent = SystemClock.elapsedRealtimeNanos()
                return ClockSample(sent, sent / 1e6 + ahead, sent + 1_000_000)
            }

            override suspend fun sync(): Boolean = false
        })
        putBack += { link.set(camp, real) }
        // The app's one Camp asks for the clock so many times in 10 minutes: each test has them all.
        val room = Camp::class.java.getDeclaredField("clockRoom").apply { isAccessible = true }.get(camp)!!
        room.javaClass.getDeclaredField("left").apply { isAccessible = true }.setDouble(room, 40.0)
        service = Robolectric.buildService(PlaybackService::class.java).create()
        putBack += { service.destroy() }
        core = PlayerGraph.core(app)
        waitUntil("the queues are read") { core.ready.value }
        core.change { QueueBook().play(listOf(ferry.ref, tin.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book }
        putBack += { core.change { QueueBook() } }
        // The app's one Camp outlives a test: over before its queue and its link are put back.
        putBack += { asked("the Camp is over") { camp.leave() } }
        waitUntil("the player has the queue") { engine.loaded.size == 2 }
        engine.setPlayWhenReady(true)
        waitUntil("the ferry plays") { engine.isPlaying }
    }

    @After
    fun stop() {
        putBack.asReversed().forEach { it() }
        scope.cancel()
    }

    /** [SECONDS] of a tone of [hertz] as a song's file. */
    private fun tone(title: String, hertz: Int, id: Long): Song {
        val frames = RATE * SECONDS
        val bytes = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + frames * 2).put("WAVE".toByteArray())
        bytes.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
        bytes.put("data".toByteArray()).putInt(frames * 2)
        repeat(frames) { i -> bytes.putShort((sin(2 * Math.PI * hertz * i / RATE) * 8_000).toInt().toShort()) }
        val file = File(folder.root, "$title.wav").apply { writeBytes(bytes.array()) }
        return song("Music/$title.wav", title = title, id = id, durationMs = SECONDS * 1_000L).copy(ref = SongRef(file.path, id), sizeBytes = file.length())
    }

    /** The phone's clock and main thread go on with the real clock till [done], for a minute at most. */
    private fun waitUntil(what: String, done: () -> Boolean) {
        val from = System.nanoTime()
        while (!done()) {
            assertTrue("$what: ${story()}", System.nanoTime() - from < 60_000_000_000)
            Thread.sleep(5)
            val now = System.nanoTime()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofNanos(now - movedAt))
            movedAt = now
        }
    }

    private fun goOn(ms: Long) {
        val till = System.nanoTime() + ms * 1_000_000
        waitUntil("$ms ms") { System.nanoTime() >= till }
    }

    private fun story(): String = camp.view.value.let { "Camp ${it.phase}, away ${it.away}, ran out ${camp.ranOutAt()}; ${playing()} at ${engine.positionMs}, play ${engine.playWhenReady}, state ${engine.playbackState}, error ${engine.error}" }

    private fun playing(): String? = core.book.value.current?.items?.firstOrNull { it.uid == engine.loaded.getOrNull(engine.index) }?.song?.path

    private fun <T> asked(what: String, ask: suspend () -> T): T {
        val answer = scope.async { ask() }
        waitUntil(what) { answer.isCompleted }
        return runBlocking { answer.await() }
    }

    private fun hosts() {
        assertTrue(asked("the Camp starts") { camp.start(listOf("f-kit"), CampSettings()) })
        waitUntil("the Camp drives the player") { camp.view.value.phase == CampPhase.HOSTING && CampPart.following.value }
    }

    @Test
    fun `a song the Camp played before is heard here when its host adds it again once the Camp ran out`() {
        hosts()
        waitUntil("the Camp ran out") { camp.ranOutAt() }
        goOn(3_000)
        assertEquals("the last song ended: ${story()}", tin.path, playing())
        assertFalse("silent: ${story()}", engine.isPlaying)
        assertNull("nobody away before: ${story()}", camp.view.value.away)
        assertTrue(asked("the Camp takes the song") { camp.add(listOf(ferry.ref)) })
        goOn(5_000)
        assertNull("in the Camp: ${story()}", camp.view.value.away)
        assertEquals("the ferry: ${story()}", ferry.path, playing())
        assertTrue("heard: ${story()}", engine.isPlaying)
    }

    @Test
    fun `a song the Camp played before and added while its host was away on a Pause is heard here at their Play`() {
        hosts()
        waitUntil("the last song plays") { playing() == tin.path && engine.isPlaying }
        engine.setPlayWhenReady(false)
        waitUntil("away on the Pause") { camp.view.value.away == StepOut.PAUSED }
        waitUntil("the Camp ran out") { camp.ranOutAt() }
        assertTrue(asked("the Camp takes the song") { camp.add(listOf(ferry.ref)) })
        goOn(1_000)
        assertFalse("silent till the Play: ${story()}", engine.isPlaying)
        engine.setPlayWhenReady(true)
        goOn(5_000)
        assertNull("back in the Camp: ${story()}", camp.view.value.away)
        assertEquals("the ferry: ${story()}", ferry.path, playing())
        assertTrue("heard: ${story()}", engine.isPlaying)
    }

    private companion object {
        const val RATE = 44_100
        const val SECONDS = 12
    }
}

/** Robolectric's AudioTrack counts each byte written as played: this one takes no more than the phone's clock went on. */
@Implements(AudioTrack::class)
class PacedAudioTrack : ShadowAudioTrack() {
    private var tookAt = SystemClock.elapsedRealtime()

    @Implementation
    override fun native_write_native_bytes(audioData: ByteBuffer, positionInBytes: Int, sizeInBytes: Int, audioFormat: Int, isBlocking: Boolean): Int {
        val now = SystemClock.elapsedRealtime()
        // A pause gives no time back.
        val room = (now - tookAt).coerceAtMost(100).toInt() * 44_100 / 1_000 * 2
        if (room == 0) return 0
        tookAt = now
        return super.native_write_native_bytes(audioData, positionInBytes, minOf(sizeInBytes, room), audioFormat, isBlocking)
    }
}
