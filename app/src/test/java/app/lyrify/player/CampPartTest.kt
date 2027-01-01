package app.lyrify.player

import android.app.Notification
import android.app.PendingIntent
import android.net.Uri
import android.os.Bundle
import androidx.core.graphics.drawable.IconCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.lyrify.SHARED_SOURCE_ROOTS
import app.lyrify.audio.ALBUM
import app.lyrify.audio.CrossfadeEngine
import app.lyrify.audio.FadeRig
import app.lyrify.audio.FadeRules
import app.lyrify.audio.FakeFocus
import app.lyrify.audio.FakeSlot
import app.lyrify.audio.MainFront
import app.lyrify.audio.PLAYLIST
import app.lyrify.audio.tones
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampFetch
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSeek
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampStep
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.StepOut
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs

/** Over this off its timeline a member is out of step (the Camp's own SEEK_OVER_MS, huddle/Camp.kt). */
private const val SEEK_OVER_MS: Long = 400

/**
 * A Camp in the player (player/CampPart.kt): the decisions its follower's loop makes about the player, and the host's side
 * of a tap on a song of the Camp queue (pk1, [CampPart.pick]): which of its queue's songs plays now, found among its next
 * songs as its Camp's state names them to the members ([CampPart.playing]). Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
class CampPartTest {
    @Test
    fun `a live Camp's step wakes off the main thread and runs ahead of the UI work queued there, on time`() {
        // mt1 (ss1-spec 4): the follower's loop ran on Dispatchers.Main.immediate, so its wake and its seek waited behind
        // whatever an app switch or a recomposition had queued on the main thread.
        // The wake thread's waits end only as the test says (in2: run after other tests of this class, the real thread ended
        // the second wait while the UI tasks moved the clock past it now and then, and a task of theirs left on the main
        // thread took a UI task's turn).
        // Whatever earlier tests left on the main thread (a real ExoPlayer's last news, fx3) runs first, never in a UI task's turn.
        shadowOf(Looper.getMainLooper()).idle()
        val wake = HandlerThread("camp-wake-test").apply { start() }
        shadowOf(wake.looper).pause()
        val scope = CoroutineScope(SupervisorJob() + CampFront(Handler.createAsync(Looper.getMainLooper()), Handler(wake.looper)))
        val start = SystemClock.uptimeMillis()
        val steps = mutableListOf<Long>()
        var uiRan = 0
        // The loop's shape: wait for the next step, or a wake, then step (here: note when).
        scope.launch {
            repeat(2) {
                withTimeoutOrNull(CampFollower.STEP_MS) { awaitCancellation() }
                steps += SystemClock.uptimeMillis() - start
            }
        }
        // An app switch: three 300 ms tasks queued on the main thread before the step is due.
        repeat(3) { Handler(Looper.getMainLooper()).post { uiRan++; ShadowSystemClock.advanceBy(Duration.ofMillis(300)) } }
        ShadowSystemClock.advanceBy(Duration.ofMillis(CampFollower.STEP_MS))
        shadowOf(wake.looper).idle()
        shadowOf(Looper.getMainLooper()).runOneTask()
        assertEquals("the step ran first, at its time", listOf(CampFollower.STEP_MS), steps)
        assertEquals(0, uiRan)
        // The next step comes at the first moment the main thread is free again.
        repeat(100) { if (uiRan < 3) shadowOf(Looper.getMainLooper()).runOneTask() }
        assertEquals(3, uiRan)
        assertEquals(listOf(CampFollower.STEP_MS), steps)
        shadowOf(wake.looper).idle()
        shadowOf(Looper.getMainLooper()).runOneTask()
        assertEquals(listOf(CampFollower.STEP_MS, CampFollower.STEP_MS + 900), steps)
        scope.cancel()
        wake.quitSafely()
        // CampPart's follower is the loop that runs on it (Grok review).
        val part = java.io.File("src/main/java/app/lyrify/player/CampPart.kt").readText()
        assertTrue(part.contains("scope.launch(front) {\n            camp.view.map { it.phase in Camp.LIVE }.distinctUntilChanged().collectLatest { on ->"))
    }

    @Test
    fun `steps woken off the main thread run there before the UI work queued, in the order they were woken`() {
        val wake = HandlerThread("camp-wake-test").apply { start() }
        val front = CampFront(Handler.createAsync(Looper.getMainLooper()), Handler(wake.looper))
        val ran = mutableListOf<String>()
        val on = mutableListOf<Looper?>()
        Handler(Looper.getMainLooper()).post { ran += "ui" }
        Thread {
            front.dispatch(EmptyCoroutineContext) { ran += "first"; on += Looper.myLooper() }
            front.dispatch(EmptyCoroutineContext) { ran += "second"; on += Looper.myLooper() }
        }.apply { start() }.join()
        assertEquals("nothing ran on the thread that woke them", emptyList<String>(), ran)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("first", "second", "ui"), ran)
        assertEquals(listOf(Looper.getMainLooper(), Looper.getMainLooper()), on)
        wake.quitSafely()
    }

    @Test
    fun `a move made as Media3 tells of an error is heard after the rest of that error's news, naming the song it went to then, on a real ExoPlayer (finding fx2-F1)`() {
        // CrossfadeEngine moves a player as its listeners hear of its error (PlaybackService skips the song) or of its end,
        // and in the same callback changes the songs that player holds. On Media3's ListenerSet the news of a change made
        // inside a callback waits till the change heard of is told in full (here the error's own idle state), and a song
        // change is told with the song as it was when the change was made, though the player holds other songs by then.
        // FakeSlot tells its listeners in this order (cx1).
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(org.robolectric.RuntimeEnvironment.getApplication()).build()
        try {
            val heard = mutableListOf<String>()
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    heard += "error"
                    if (heard.count { it == "error" } > 1) return
                    player.seekTo(1, 0)
                    player.prepare()
                    player.removeMediaItem(0)
                    player.seekTo(1, 0)
                    heard += "moved"
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    heard += "state $playbackState"
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    heard += "song ${mediaItem?.mediaId} at ${player.currentMediaItemIndex}"
                }
            })
            player.setMediaItems((1..3).map { MediaItem.Builder().setMediaId("$it").setUri("file:///nowhere/fx2-f1-$it.mp3").build() })
            player.playWhenReady = true
            player.prepare()
            // The file is looked for on Media3's own threads, on the phone's clock: it moves on here only as the test says.
            val until = System.currentTimeMillis() + 10_000
            while (heard.count { it == "error" } < 2 && System.currentTimeMillis() < until) {
                Thread.sleep(2)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            }
            val first = heard.indexOf("error")
            assertTrue("$heard", first >= 0)
            assertEquals(
                "$heard",
                listOf("error", "moved", "state ${Player.STATE_IDLE}", "song 2 at 1", "state ${Player.STATE_BUFFERING}", "song 3 at 1"),
                heard.subList(first, minOf(heard.size, first + 6)),
            )
        } finally {
            player.release()
            // Nothing of Media3's left on the main thread for the tests after this one (Grok review).
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `a step woken just as the player stops ends inside the stop, on the main thread, never after the player is gone`() {
        // Grok review (mt1): a wait the wake thread ended as the service stopped queued the loop's end (its finally, which
        // sets the player's gain) on the main thread, to run after PlaybackService.onDestroy released the player.
        val wake = HandlerThread("camp-wake-test").apply { start() }
        val front = CampFront(Handler.createAsync(Looper.getMainLooper()), Handler(wake.looper))
        val scope = CoroutineScope(SupervisorJob() + front)
        var endedOn: Looper? = null
        scope.launch {
            try {
                delay(10)
                awaitCancellation()
            } finally {
                endedOn = Looper.myLooper()
            }
        }
        ShadowSystemClock.advanceBy(Duration.ofMillis(10))
        shadowOf(wake.looper).idle()
        scope.cancel()
        front.close()
        assertEquals(Looper.getMainLooper(), endedOn)
    }

    @Test
    fun `the host's own move fades out what plays within 300 ms, silent till its time to be ready, is made then, held, and plays a start's lead before its start (ss1, sync441)`() {
        // The owner's option C (ss1): the host's player never moves at the tap, so the old song's tail never comes back.
        val move = HostMove(1, uid = 7, positionMs = 30_000)
        // Its start at 10 s on the Camp's clock; a start takes 100 ms to sound, a move 200 ms to be ready.
        fun step(at: HostMove = move, now: Long, goes: Boolean = true, ended: Boolean = false, lateMs: Long = 0) = campHostStep(at, 10_000, now, goes, ended, false, 100, 200, 120, lateMs)
        assertEquals(CampStep(fadeOutMs = CampFollower.TAP_FADE_MS, wakeMs = 1_700), step(now = 8_000))
        assertEquals("ready: made, silent and held", CampStep(seekTo = 30_000, playing = false, held = true, wakeMs = 200), step(now = 9_700))
        assertEquals("woken a moment late for it: made, held, playing at once", CampStep(seekTo = 30_000, playing = false, held = true, wakeMs = 0), step(now = 9_920))
        // Woken past its start, not made yet: made held first, silent (Grok review), then let go at the live place below.
        assertEquals("woken late for it: made, held, at once", CampStep(seekTo = 30_000, playing = false, held = true, wakeMs = 0), step(now = 10_050))
        // Made and woken past its start (fx3 item 5, GPT P2): where the Camp is by the time it sounds, a seek's lead and a
        // start's on (the seek made ready, then sounding from its hold; council round 4, Grok, fx6 item 6), and plays.
        assertEquals(CampStep(seekTo = 30_270), step(move.copy(made = true), now = 10_050))
        // Its song at its end before then (it pauses there, never going on into its next song): made at once.
        assertEquals(CampStep(seekTo = 30_000, playing = false, held = true, wakeMs = 1_900), step(now = 8_000, ended = true))
        val made = move.copy(made = true)
        assertEquals(CampStep(playing = false, held = true, wakeMs = 100), step(made, now = 9_800))
        assertEquals("a start's lead before its start: it plays", CampStep(), step(made, now = 9_900))
        assertEquals("let go late (a long task on the main thread): at the live place first", CampStep(seekTo = 30_620), step(made, now = 10_400))
        assertEquals("a moment late plays on from where it is", CampStep(), step(made, now = 9_940))
        // Paused for everyone, the host's own Pause or away, before or after it was made: made now, as it is.
        assertEquals(CampStep(seekTo = 30_000), step(now = 8_000, goes = false))
        assertEquals(CampStep(seekTo = 30_000), step(made, now = 9_800, goes = false))
        assertEquals("no clock: at once, as before 4.4", CampStep(seekTo = 30_000), campHostStep(move, null, 8_000, true, false, false, 100, 200, 120, 0))
        // The host's own "My speaker is late", 50 ms (council round 4, Opus P2): everything that much earlier, so it is heard at
        // its start; let go late, that much further on.
        assertEquals(CampStep(fadeOutMs = CampFollower.TAP_FADE_MS, wakeMs = 1_650), step(now = 8_000, lateMs = 50))
        assertEquals(CampStep(seekTo = 30_000, playing = false, held = true, wakeMs = 200), step(now = 9_650, lateMs = 50))
        assertEquals(CampStep(playing = false, held = true, wakeMs = 50), step(made, now = 9_800, lateMs = 50))
        assertEquals(CampStep(), step(made, now = 9_850, lateMs = 50))
        assertEquals(CampStep(seekTo = 30_670), step(made, now = 10_400, lateMs = 50))
    }

    @Test
    fun `the host's move made and still loading at its time to play stays held, looked at a frame on, and once loaded goes to the live place (council round 6, Opus F2, Fable F1)`() {
        // Council round 6: a load slower than the host's learnt time to be ready was let go at its time to play while it still
        // loaded, and sounded late from its held place; the host's next state pulled every member back to it.
        val made = HostMove(1, uid = 7, positionMs = 30_000, made = true)
        // Its start at 10 s on the Camp's clock, its time to play 100 ms before it.
        fun step(now: Long, loading: Boolean) = campHostStep(made, 10_000, now, true, false, loading, 100, 200, 120, 0)
        assertEquals("loading before its time to play: held till then", CampStep(playing = false, held = true, wakeMs = 100), step(9_800, loading = true))
        assertEquals("still loading at its time to play: held, a frame on", CampStep(playing = false, held = true, wakeMs = 10), step(9_900, loading = true))
        assertEquals(CampStep(playing = false, held = true, wakeMs = 10), step(10_200, loading = true))
        assertEquals("loaded a moment late: plays on from where it is", CampStep(), step(9_940, loading = false))
        assertEquals("loaded late: at the live place, as one let go late", CampStep(seekTo = 30_420), step(10_200, loading = false))
        // Bounded: still loading a stall's time past its time to play, it goes as before, never held for good.
        assertEquals(CampStep(playing = false, held = true, wakeMs = 10), step(11_390, loading = true))
        assertEquals(CampStep(seekTo = 31_630), step(11_410, loading = true))
    }

    @Test
    fun `only the user's own Pause steps a following phone out, the player's pause at a song's end goes on, another app's sound holds it`() {
        // Camp sync (cs1 item 2): KJB 4.3 took every pause it did not make itself for the user's, so a song's end, or
        // another app's music, stepped the member out of the Camp.
        assertEquals(PausedBy.CAMP, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM))
        assertEquals(PausedBy.PHONE, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS))
        assertEquals(PausedBy.PHONE, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG))
        assertEquals(PausedBy.USER, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST))
        assertEquals(PausedBy.USER, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE))
        // Headphones out: the music stops, as the user would want, and they Play to come back in.
        assertEquals(PausedBy.USER, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY))
    }

    private val ferry = SongRef("/storage/emulated/0/Music/Night Ferry.mp3")

    @Test
    fun `a Play goes once the player is on the queue's song, never on the song it was on, and a pause goes at once`() {
        // cs1 item 1: at a song's end KJB 4.3 played at once, before the queue's change reached the player, so it went on
        // to its next song from the start before the Camp's song, put on at its place, reached it.
        assertNull(campPlay(CampStep(play = ferry, seekTo = 61_000), playWhenReady = false, onQueueSong = false))
        assertNull("a later step before the player is there", campPlay(CampStep(), playWhenReady = false, onQueueSong = false))
        assertEquals(true, campPlay(CampStep(), playWhenReady = false, onQueueSong = true))
        assertEquals(false, campPlay(CampStep(play = ferry, seekTo = 61_000, playing = false), playWhenReady = true, onQueueSong = false))
        assertEquals(false, campPlay(CampStep(playing = false), playWhenReady = true, onQueueSong = true))
        assertNull("playing already: the song comes in over the short fade", campPlay(CampStep(play = ferry, seekTo = 61_000), playWhenReady = true, onQueueSong = false))
        assertNull(campPlay(CampStep(playing = false), playWhenReady = false, onQueueSong = true))
    }

    @Test
    fun `the follower steps again at once for a new state and for a Camp song found on this phone, not for anything else`() {
        // cs1 items 1 and 7: a copy found waited up to half a second for the next step.
        val state = Message.CampState("s1", 0, "c".repeat(22), 1, 5_000, 0, true, CardSong("Night Ferry", "Kit Calloway", null, 240_000), "h-ferry")
        val was = CampView(state = state)
        assertFalse(campWakes(was, was.copy(weak = true, filling = true)))
        assertTrue(campWakes(was, was.copy(copies = mapOf("h-ferry" to ferry))))
        assertTrue("looked for and not here: a filler now", campWakes(was, was.copy(lookedUp = setOf("h-ferry"))))
        assertTrue(campWakes(was, was.copy(state = state.copy(seq = 2, positionMs = 30_000))))
        // Grok review (cs1): a Rejoin waited up to half a second for the next step, its player's pause at a song's end off.
        val away = CampView(phase = CampPhase.STEPPED_OUT, state = state, away = StepOut.PAUSED)
        assertTrue("back in: it follows again", campWakes(away, away.copy(phase = CampPhase.LISTENING, away = null)))
        assertTrue("stepped out", campWakes(away.copy(phase = CampPhase.LISTENING, away = null), away))
    }

    @Test
    fun `the queue's end parked inside one of Media3's own callbacks still reads as the player's own pause, never the user's (fx3 item 1)`() {
        // Council round 3 (Opus P2-1): the service parks the queue's end as ExoPlayer tells of it, inside its listener's
        // callback. Media3 holds the Pause it makes there till that callback returns, then tells it as the user's, so a
        // host whose queue ran out was stepped out of its Camp on a real phone. Here on a real ExoPlayer.
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val engine = GaplessEngine(context, { app.lyrify.settings.Settings() }, object : SongLevels {
            override fun albumInOrder(mediaId: String): Boolean = false
        }) { item -> MediaItem.Builder().setMediaId("${item.uid}").setUri("file:///nowhere/${item.uid}.mp3").build() }
        try {
            var parks = 0
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                    parks++
                    engine.pauseAtQueueEnd()
                }
            })
            engine.setPlayWhenReady(true)
            engine.load(listOf(Projected(1, tones(1).single())), 0, 0)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("parked inside the callback", 1, parks)
            assertFalse(engine.playWhenReady)
            assertEquals(PausedBy.CAMP, pausedBy(engine.pausedFor))
            // The user's own Pause after it is the user's again.
            engine.setPlayWhenReady(true)
            engine.setPlayWhenReady(false)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(PausedBy.USER, pausedBy(engine.pausedFor))
        } finally {
            engine.release()
        }
    }

    /**
     * KJB's engine with Crossfade off over real ExoPlayers ([GaplessEngine], as the service has them) in Robolectric, each
     * song a WAV file of [seconds] of a tone (Media3 plays its PCM without a decoder), its coroutines on the main thread
     * at once as CampFront runs them. Robolectric's AudioTrack counts each byte written as played, and a paused player
     * writes a short file whole: its place moves only on the player's own thread's turns. [step] moves virtual time.
     */
    private class RealPlayer(seconds: Int = 3) {
        private val wav = java.io.File.createTempFile("camp-tone", ".wav").apply {
            deleteOnExit()
            val frames = 44_100 * seconds
            val bytes = java.nio.ByteBuffer.allocate(44 + frames * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bytes.put("RIFF".toByteArray()).putInt(36 + frames * 4).put("WAVE".toByteArray())
            bytes.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(44_100).putInt(44_100 * 4).putShort(4).putShort(16)
            bytes.put("data".toByteArray()).putInt(frames * 4)
            repeat(frames) { i -> (kotlin.math.sin(2 * Math.PI * 440 * i / 44_100) * 8_000).toInt().toShort().let { bytes.putShort(it).putShort(it) } }
            writeBytes(bytes.array())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val slots = mutableListOf<GaplessEngine>()
        val engine = CrossfadeEngine(
            newSlot = {
                GaplessEngine(org.robolectric.RuntimeEnvironment.getApplication(), { app.lyrify.settings.Settings() }, object : SongLevels {
                    override fun albumInOrder(mediaId: String): Boolean = false
                }) { item -> MediaItem.Builder().setMediaId("${item.uid}").setUri(android.net.Uri.fromFile(wav)).build() }.also { slots += it }
            },
            itemOf = { item -> MediaItem.Builder().setMediaId("${item.uid}").build() },
            rules = object : FadeRules {
                override fun mayFade(from: Long, to: Long): Boolean = false

                override fun parametersOf(uid: Long): PlaybackParameters? = null

                override fun placeOf(uid: Long, durationMs: Long): Long? = null
            },
            focusOf = { control -> FakeFocus().also { it.control = control } },
            scope = scope,
            clock = SystemClock::uptimeMillis,
            later = { task -> scope.launch { task() } },
        )

        /** Each player's ExoPlayer, and its own thread. */
        val exos get() = slots.map { slot -> GaplessEngine::class.java.getDeclaredField("player").apply { isAccessible = true }.get(slot) as androidx.media3.exoplayer.ExoPlayer }
        private val loopers get() = exos.map { shadowOf(it.playbackLooper) }

        /** [ms] of virtual time, 10 ms at a time: each player's thread, then the main thread. */
        fun step(ms: Long) = repeat((ms / 10).toInt()) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(10))
            loopers.forEach { it.idle() }
            shadowOf(Looper.getMainLooper()).idle()
        }

        /**
         * Till the player playing is ready: Media3's loader reads the file in real time, and the player's own thread looks
         * again every 10 ms of virtual time while it buffers, so both move.
         */
        fun ready() {
            repeat(3_000) {
                if (engine.playbackState == Player.STATE_READY) return
                ShadowSystemClock.advanceBy(Duration.ofMillis(10))
                loopers.forEach { it.idle() }
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            error("never ready: state ${engine.playbackState}, ${engine.error}")
        }

        /**
         * Till the player playing has [ms] of music read ahead (the songs after it loaded too), as [ready]: the loader reads in
         * real time, and a song not loaded by the time the one before ends is no gapless change, whatever the test.
         */
        fun buffered(ms: Long) {
            repeat(3_000) {
                if (exos.first().totalBufferedDuration >= ms) return
                ShadowSystemClock.advanceBy(Duration.ofMillis(10))
                loopers.forEach { it.idle() }
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            error("never read ahead: ${exos.first().totalBufferedDuration} ms")
        }

        fun release() {
            scope.cancel()
            engine.release()
        }
    }

    @Test
    fun `a held start's lead is its time from its release to its first sound, though a real ExoPlayer reads as playing inside the release (fx6 item 1)`() {
        // Council round 4 (Opus + Fable): START was the time from the release to onPlayingChanged(true), which Media3 tells
        // inside the Play on a ready player: 0, the lead shrinking toward 0 while the phone's audio starts later. Now it is
        // the time to the first move of the player's place, which follows the audio played out (the audio sink's place).
        val real = RealPlayer()
        try {
            val follower = CampFollower { SystemClock.elapsedRealtimeNanos() }
            var inRelease = false
            val told = mutableListOf<Boolean>()
            real.engine.addListener(object : EngineListener {
                override fun onPlayingChanged(playing: Boolean) {
                    if (playing) {
                        told += inRelease
                        follower.ready()
                    }
                }
            })
            val core = PlayerCore(Unstored, real.scope, wall = SystemClock::uptimeMillis)
            val hands = CampHands(real.engine, core, object : CampSide {
                override suspend fun played() {}
                override suspend fun paused() {}
                override suspend fun stepOut(why: StepOut): Boolean = true
                override fun filling(on: Boolean) {}
                override val files: CampFiles get() = error("no files")
                override suspend fun decoded(hash: String, durationMs: Long) {}
                override fun prepares(ms: Long, seekMs: Long) {}
                override fun chose(path: String) = true
            }, follower, real.scope, { 0 }, {}, {}, {}) {}
            // The host's move made, held silent for its start, and ready.
            real.engine.load(listOf(Projected(1, tones(1).single())), 0, 0)
            real.engine.campHold(true)
            real.ready()
            real.step(50)
            assertTrue(real.engine.campHolding)
            val at = real.engine.positionMs
            val lead = follower.leadMs(CampSeek.START)
            // Its start, as the host's turn lets it go (campHostStep's start: measured as a start, the hold let go).
            follower.started()
            inRelease = true
            hands.apply(CampMoves(hold = false), hosting = false)
            inRelease = false
            assertEquals("Media3 told it playing inside the release itself", listOf(true), told)
            assertEquals("its place had not moved then", at, real.engine.positionMs)
            var heardAfter = 0L
            while (real.engine.positionMs == at && heardAfter < 1_000) {
                real.step(10)
                heardAfter += 10
            }
            assertTrue("its place moved later: $heardAfter ms", heardAfter in 10..990)
            real.step(50)
            // The phone's own first start is taken at once (decision 31); the loop's look at the place may come a look (10 ms)
            // after Media3's news of it reached the main thread.
            assertTrue("the start's lead is its time to its first sound, $heardAfter ms: ${follower.leadMs(CampSeek.START)}", follower.leadMs(CampSeek.START) in heardAfter..heardAfter + 10)
            assertTrue("moved at all (Grok review): ${follower.leadMs(CampSeek.START)}", follower.leadMs(CampSeek.START) != lead)
        } finally {
            real.release()
        }
    }

    @Test
    fun `a real ExoPlayer that pauses at the last song's end is no person's Pause as its end is told`() {
        // Media3 tells the end before the pause that came with it and its reason; the follower steps as the end is told.
        val real = RealPlayer()
        try {
            val told = mutableListOf<Pair<Boolean, PausedBy>>()
            real.engine.addListener(object : EngineListener {
                override fun onEnded() {
                    told += real.engine.playWhenReady to pausedBy(real.engine.pausedFor)
                }
            })
            real.engine.setPauseAtEndOfItems(true)
            real.engine.load(listOf(Projected(1, tones(1).single())), 0, 0)
            real.ready()
            real.engine.setPlayWhenReady(true)
            real.step(4_000)
            assertEquals(listOf(false to PausedBy.CAMP), told)
        } finally {
            real.release()
        }
    }

    @Test
    fun `a pause at a song's end let go once a real ExoPlayer read that song to its end makes the change no gapless one, let go before it is (fx6 item 4, P3-8)`() {
        // Council round 4 (Fable P3-8): the run-on into the Camp's next song lets the pause at the end go. ExoPlayer reads a
        // song's last samples ahead of playing them; with the pause on it marks the song's stream final then
        // (ExoPlayerImplInternal.maybeUpdateReadingPeriod), and a stream final cannot be followed by the next song's: the
        // audio renderer plays out, is disabled and enabled again (RendererHolder.replaceStreamsOrDisableRendererForTransition),
        // a gap. Robolectric's AudioTrack takes a short song whole, so here the song's end is read as soon as it is ready.
        for (lateRelease in listOf(true, false)) {
            val real = RealPlayer()
            try {
                real.engine.setPauseAtEndOfItems(true)
                if (!lateRelease) real.engine.setPauseAtEndOfItems(false)
                real.engine.load(listOf(Projected(1, tones(2)[0]), Projected(2, tones(2)[1])), 0, 0)
                var disabled = 0
                real.exos.single().addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                    override fun onAudioDisabled(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderCounters: androidx.media3.exoplayer.DecoderCounters) {
                        disabled++
                    }
                })
                val started = mutableListOf<Pair<Long, Boolean>>()
                real.engine.addListener(object : EngineListener {
                    override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                        started += uid to natural
                    }
                })
                real.ready()
                // The first song read whole, and 1 s of the next, before Play: Robolectric's AudioTrack counts what is written
                // while playing as played, so a first song still being read would jump to its end, and pause there, before the
                // pause is let go. Read is not written yet: a second more, paused, for the player to write it.
                real.buffered(4_000)
                real.step(1_000)
                real.engine.setPlayWhenReady(true)
                real.step(500)
                if (lateRelease) real.engine.setPauseAtEndOfItems(false)
                real.step(4_000)
                assertEquals("late $lateRelease: the next song went on by itself", listOf(2L to true), started)
                assertEquals("late $lateRelease: the audio renderer went off and on again between the songs", if (lateRelease) 1 else 0, disabled)
            } finally {
                real.release()
            }
        }
    }

    @Test
    fun `a player is at its song's end once it paused there by itself or ended, and no more once a song is put on`() {
        val end = pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
        assertTrue(campEnded(playerState(Player.STATE_READY), atItemEnd = false, playWhenReady = false, pausedFor = end, positionMs = 201_000, durationMs = 201_000))
        assertTrue("the queue's end", campEnded(playerState(Player.STATE_ENDED), atItemEnd = false, playWhenReady = false, pausedFor = end, positionMs = 201_000, durationMs = 201_000))
        assertEquals(listOf(PlayerState.IDLE, PlayerState.BUFFERING, PlayerState.READY, PlayerState.ENDED), listOf(Player.STATE_IDLE, Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED).map(::playerState))
        // The next song put on at the Camp's place, waiting to play: its pause is still the one at the song's end.
        assertFalse(campEnded(playerState(Player.STATE_BUFFERING), atItemEnd = false, playWhenReady = false, pausedFor = end, positionMs = 1_130, durationMs = 187_500))
        assertFalse(campEnded(playerState(Player.STATE_READY), atItemEnd = false, playWhenReady = false, pausedFor = end, positionMs = 1_130, durationMs = 187_500))
        assertFalse("not known yet", campEnded(playerState(Player.STATE_BUFFERING), atItemEnd = false, playWhenReady = false, pausedFor = end, positionMs = 0, durationMs = C.TIME_UNSET))
        assertFalse("the user's Pause", campEnded(playerState(Player.STATE_READY), atItemEnd = false, playWhenReady = false, pausedFor = pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST), positionMs = 201_000, durationMs = 201_000))
        assertFalse(campEnded(playerState(Player.STATE_READY), atItemEnd = false, playWhenReady = true, pausedFor = end, positionMs = 1_130, durationMs = 187_500))
    }

    @Test
    fun `a call holds the player as long as Media3 does before it counts as the phone's own pause on every phone`() {
        assertEquals(ExoPlayer.DEFAULT_STUCK_SUPPRESSED_DETECTION_TIMEOUT_MS.toLong(), FollowPort.SUPPRESS_LIMIT_MS)
    }

    @Test
    fun `a player is at its song's end from its own pause there till it moves, though its place reads short of the length (cs1 item 17)`() = runTest {
        // Council round 2: the end was read from the place alone, and ExoPlayer's place at its pause at a song's end can
        // read a moment short of the decoded length.
        val end = pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
        assertTrue(campEnded(playerState(Player.STATE_READY), atItemEnd = true, playWhenReady = false, pausedFor = end, positionMs = 200_960, durationMs = 201_000))
        val rig = FadeRig(this, crossfadeSeconds = 0)
        rig.engine.setPauseAtEndOfItems(true)
        rig.runToLeft(100)
        rig.run(300)
        assertFalse(rig.engine.playWhenReady)
        assertTrue("paused at its end", rig.engine.atItemEnd)
        rig.engine.seek(0, 30_000)
        assertFalse("a seek", rig.engine.atItemEnd)
        rig.engine.setPlayWhenReady(true)
        rig.runToLeft(100)
        rig.run(300)
        assertTrue(rig.engine.atItemEnd)
        rig.engine.load(rig.uids.map { Projected(it, rig.songOf(it)) }, 1, 50_000)
        assertFalse("a load", rig.engine.atItemEnd)
        rig.engine.setPlayWhenReady(true)
        rig.runToLeft(100)
        rig.run(300)
        assertTrue(rig.engine.atItemEnd)
        rig.engine.setPlayWhenReady(true)
        assertFalse("a Play", rig.engine.atItemEnd)
    }

    @Test
    fun `a host's state names its song as long as its player decoded it, so every phone moves on where the host's does`() {
        // cs1 item 4 (Grok #4): the library's length of a VBR file can be seconds off the decoded one.
        val tagged = song("Music/Harbour Glass/01 Paper Lantern.mp3", title = "Paper Lantern", durationMs = 203_000)
        assertEquals(201_000L, campCard(tagged, decodedMs = 201_000).durationMs)
        assertEquals("Paper Lantern", campCard(tagged, decodedMs = 201_000).title)
        assertEquals(203_000L, campCard(tagged, decodedMs = C.TIME_UNSET).durationMs)
        assertEquals(203_000L, campCard(tagged, decodedMs = 0).durationMs)
    }

    @Test
    fun `a catch-up seek's dip seeks nothing once the player went on to another song in its fade out, and seeks in the same song`() = runTest {
        // cs1 item 5 (Claude R5): the dip's seek went to the old song's place in whatever song played by then.
        val rig = FadeRig(this, crossfadeSeconds = 0)
        rig.run(10_000)
        val first = launch { campDipSeek(rig.engine, 0, 30_000) }
        rig.run(50)
        rig.engine.seek(1, 5_000)
        rig.run(CampFollower.DIP_OUT_MS + 300)
        assertEquals(1, rig.engine.index)
        assertTrue("no seek to the old song's place: ${rig.engine.positionMs}", rig.engine.positionMs < 30_000)
        rig.run(CampFollower.DIP_IN_MS + 2_000)
        assertTrue(first.isCompleted)
        assertEquals(1f, rig.engine.campGain)
        launch { campDipSeek(rig.engine, 1, 40_000) }
        rig.run(CampFollower.DIP_OUT_MS + 50)
        assertTrue(rig.engine.positionMs >= 40_000)
    }

    @Test
    fun `a catch-up seek's dip seeks nothing once another song took its place in the queue at the same index`() = runTest {
        val rig = FadeRig(this, crossfadeSeconds = 0)
        rig.run(10_000)
        launch { campDipSeek(rig.engine, 0, 30_000) }
        rig.run(50)
        // The queue changed in the fade out: the song after it now first, at the same index.
        rig.engine.load(listOf(rig.uids[1], rig.uids[0], rig.uids[2], rig.uids[3]).map { Projected(it, rig.songOf(it)) }, 0, 5_000)
        rig.run(CampFollower.DIP_OUT_MS + 300)
        assertEquals(0, rig.engine.index)
        assertEquals(rig.uids[1], rig.engine.loaded[0])
        assertTrue("no seek to the old song's place: ${rig.engine.positionMs}", rig.engine.positionMs < 30_000)
    }

    // A live Camp's loop, turn by turn ([CampTurns], [CampHands]), on fake players

    /** Queues kept nowhere: the loop's queues live for the test. */
    private object Unstored : QueueStorage {
        override suspend fun load(): Pair<QueueBook, Repeat> = QueueBook() to Repeat.OFF

        override suspend fun saveBook(book: QueueBook): Boolean = true

        override suspend fun savePlace(place: PlaybackPlace) {}
    }

    /**
     * A member's player in a live Camp of [songs] (by their own paths as hashes), its loop turned by hand ([turn]) or as
     * the service turns it ([follow]: at each turn's wake, or at once when the player moves), on fake players in virtual
     * time. The queues follow the player and the player the queues as the service has them ([QueueBridge], a song start
     * moving the queue's place); the Camp hears what [asked] notes.
     */
    private class Loop(private val test: TestScope, val songs: List<Song> = tones(4), private val decoded: Map<Int, Long> = emptyMap(), copy: (Queue) -> Boolean = { false }, filler: (except: String?) -> SongRef? = { null }, bridged: CoroutineContext = Dispatchers.Unconfined) {
        val clock: () -> Long = { test.testScheduler.currentTime }
        val core = PlayerCore(Unstored, test.backgroundScope, wall = clock, copy = copy)
        val slots = mutableListOf<FakeSlot>()
        val engine: CrossfadeEngine
        val follower = CampFollower { clock() * 1_000_000 }
        val asked = mutableListOf<String>()

        /** Whether a song still arriving can play from its live place. */
        var ready = true

        /** Each song start: when (virtual ms), and the song (by its place in [songs]). */
        val starts = mutableListOf<Pair<Long, Int>>()

        /** The player moved (a song started, it played or stopped, it ended): the loop turns at once, as CampPart's does. */
        private var stirred = 0
        private val hands: CampHands
        val turns: CampTurns

        /** Each time the loop asked the phone to stay awake (true) or let it sleep (false), as CampPart's wake lock does. */
        val awake = mutableListOf<Boolean>()

        /** The host's own move being made ([CampPart]'s `moving`): no move of the gate's. */
        private var moving = false

        /** The start (server ms) of the host's own move of each number ([gate]; Camp.startOf in the app). */
        var startOf: (Long) -> Long? = { null }

        init {
            fun songOf(uid: Long): Song = core.book.value.queues.flatMap { it.items }.first { it.uid == uid }.song.let { ref -> songs.first { it.ref == ref } }
            engine = CrossfadeEngine(
                newSlot = { FakeSlot(slots.size, clock, { uid -> songOf(uid).let { song -> decoded[songs.indexOf(song)] ?: song.durationMs } }, resumeMs = RESUME_MS).also { slots += it } },
                itemOf = { item -> MediaItem.Builder().setMediaId("${item.uid}").build() },
                rules = object : FadeRules {
                    override fun mayFade(from: Long, to: Long): Boolean = false

                    override fun parametersOf(uid: Long): PlaybackParameters? = null

                    override fun placeOf(uid: Long, durationMs: Long): Long? = null
                },
                focusOf = { control -> FakeFocus().also { it.control = control } },
                scope = test.backgroundScope,
                clock = clock,
                later = { task -> test.backgroundScope.launch { task() } },
            )
            engine.setCrossfade(0)
            val bridge = QueueBridge(engine)
            test.backgroundScope.launch(bridged) { core.book.collect { book -> bridge.sync(book) { ref -> songs.firstOrNull { it.ref == ref } } } }
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                    starts += clock() to songs.indexOf(songOf(uid))
                    if (!lap) core.change { it.at(uid, clock()) }
                    stirred++
                }

                override fun onPlayingChanged(playing: Boolean) {
                    if (playing) follower.ready()
                    stirred++
                }

                override fun onEnded() {
                    stirred++
                }
            })
            // The players play on, and the clock since boot the player part reads (SystemClock: a move's time to be ready and to
            // its first sound) moves with them, as in the Camp simulation.
            test.backgroundScope.launch {
                while (true) {
                    delay(FadeRig.STEP_MS)
                    ShadowSystemClock.advanceBy(Duration.ofMillis(FadeRig.STEP_MS))
                    slots.toList().forEach { it.advance() }
                }
            }
            val side = object : CampSide {
                override suspend fun played() {
                    asked += "played"
                }

                override suspend fun paused() {
                    asked += "paused"
                }

                override suspend fun stepOut(why: StepOut): Boolean = asked.add("step out $why")

                override fun filling(on: Boolean) {}

                override val files: CampFiles = object : CampFiles {
                    override suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean = false

                    override suspend fun cardAgain(song: SongRef, friendId: String, campId: String): Boolean = false

                    override fun uploading(hash: String): Boolean = false

                    override fun room(size: Long): Boolean = true

                    override fun fetch(file: SongFile, how: CampFetch, keep: suspend () -> Unit) {}

                    override fun playable(hash: String): SongRef? = null

                    override fun ready(hash: String, fromMs: Long, lengthMs: Long): Boolean = ready

                    override fun played(hash: String) {}

                    override fun ended() {}
                }

                override suspend fun decoded(hash: String, durationMs: Long) {}

                override fun prepares(ms: Long, seekMs: Long) {}

                override fun chose(path: String) = true
            }
            // The host's own move made as CampPart makes it (ss1).
            val make = { move: HostMove ->
                moving = true
                try {
                    engine.loaded.indexOf(move.uid).takeIf { it >= 0 }?.let { engine.seek(it, move.positionMs) }
                } finally {
                    moving = false
                }
                Unit
            }
            // On the main thread as CampFront runs it (council round 3, fx2 7c): a ramp's first step as the turn asks for it.
            hands = CampHands(engine, core, side, follower, test.backgroundScope + MainFront(StandardTestDispatcher(test.testScheduler)), { 0 }, make, { awake += it }, {}, {})
            turns = CampTurns(follower, side.files, { _, _, _, except -> filler(except) }, engine.playWhenReady)
            test.runCurrent()
        }

        /** The Camp's state: song [song] at [positionMs] at server time [SERVER] + [atMs], the songs after it next. */
        fun state(song: Int = 0, positionMs: Long = 10_000, atMs: Long = 0, playing: Boolean = true, seq: Long = 1) = Message.CampState(
            "s$seq", 0, CAMP, seq, SERVER + atMs, positionMs, playing, card(song), songs[song].path,
            next = songs.drop(song + 1).map { CampSong(card(songs.indexOf(it)), it.path) },
        )

        private fun card(n: Int) = songs[n].let { CardSong(it.title, it.artist, it.album, it.durationMs) }

        /** A member listening to [state] ([away]: stepped out), every song here as itself and looked for. */
        fun view(state: Message.CampState = state(), away: StepOut? = null) = CampView(
            phase = if (away == null) CampPhase.LISTENING else CampPhase.STEPPED_OUT, campId = CAMP, hostId = "f-wren", hostName = "Wren", state = state, away = away,
            copies = songs.associate { it.path to it.ref }, lookedUp = songs.mapTo(HashSet()) { it.path },
        )

        /** The host of [state]'s Camp, the Camp following its own queue. */
        fun host(state: Message.CampState = state()) = CampView(
            phase = CampPhase.HOSTING, campId = CAMP, state = state, ownQueue = true,
            copies = songs.associate { it.path to it.ref }, lookedUp = songs.mapTo(HashSet()) { it.path },
        )

        /** The host's own moves taken for their start while its Camp plays [view] (ss1), as CampPart's gate takes them. */
        fun gate(view: CampView) {
            var number = 0L
            engine.campMoves = { uid, positionMs ->
                val left = uid in engine.loaded && core.book.value.current?.items?.none { it.uid == engine.loaded.getOrNull(engine.index) } == true
                !moving && turns.takes(view, uid, positionMs, engine.playWhenReady, left) { ++number }
            }
        }

        /** One turn now, at "My speaker is late" [lateMs]; the next turn's wake (ms). */
        fun turn(view: CampView, lateMs: Long = 0): Long {
            val moves = turns.turn(view, SERVER + clock(), lateMs, hands.now(), turns.hostMove?.let { startOf(it.number) })
            turns.applied(hands.apply(moves, view.phase == CampPhase.HOSTING))
            test.runCurrent()
            return moves.wakeMs
        }

        /** Virtual time on [ms], the players with it. */
        fun run(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        /** How long the player was heard (playing, the Camp's gain up) over [SEEK_OVER_MS] off the timeline, in [follow]. */
        var heardOffMs = 0L
            private set

        /** Each tick of [follow] the player was heard (playing, the Camp's gain up): when (virtual ms) and the song. */
        val heard = mutableListOf<Pair<Long, Int>>()

        /** Each tick of [follow] the player was heard under full gain (a fade, a dip, a ramp): when (virtual ms) and the gain. */
        val quiet = mutableListOf<Pair<Long, Float>>()

        /** Each tick of [follow] the player was heard: when (virtual ms) and its player's own volume (fx6 item 3). */
        val volumes = mutableListOf<Pair<Long, Float>>()

        /**
         * The loop for [ms] as the service turns it: at each turn's wake, or at once when the player moved; each tick the
         * player is heard off its [view]'s timeline counts in [heardOffMs].
         */
        fun follow(view: CampView, ms: Long, lateMs: Long = 0) {
            val until = clock() + ms
            while (clock() < until) {
                val wake = clock() + turn(view, lateMs)
                val was = stirred
                while (clock() < minOf(wake, until) && stirred == was) {
                    run(TICK_MS)
                    val heard = engine.isPlaying && engine.campGain > 0f && song >= 0
                    if (heard) this.heard += clock() to song
                    if (heard) volumes += clock() to slots.last { !it.released }.volume
                    if (heard && engine.campGain < 1f) quiet += clock() to engine.campGain
                    if (heard && view.state?.let { abs(positionMs - lateMs - timelineIn(song, it)) > SEEK_OVER_MS } == true) heardOffMs += TICK_MS
                }
            }
        }

        /** The song the player is on (from 0, by its path in [songs]), and where in it. */
        val song: Int get() = core.book.value.current?.items?.firstOrNull { it.uid == engine.loaded.getOrNull(engine.index) }?.let { item -> songs.indexOfFirst { it.ref == item.song } } ?: -1
        val positionMs: Long get() = engine.positionMs

        /** The player of the song playing (crossfade off: the one). */
        val slot: FakeSlot get() = slots.single { !it.released }

        /** Where the Camp's timeline is in song [n] now: [state]'s place played on, less the songs before. */
        fun timelineIn(n: Int, state: Message.CampState): Long {
            val at = songs.indexOfFirst { it.path == state.hash }
            val place = state.positionMs + (clock() - (state.serverMs - SERVER))
            // A song before the state's: the timeline is that far past it.
            return if (n >= at) place - songs.subList(at, n).sumOf { it.durationMs } else place + songs.subList(n, at).sumOf { it.durationMs }
        }

        companion object {
            const val SERVER: Long = 1_000_000
            const val TICK_MS: Long = 10

            /** A player's audio starts this long after it begins to play (an AudioTrack starting; council round 3, fx2 7b). */
            const val RESUME_MS: Long = 40
            val CAMP = "c".repeat(22)
        }
    }

    @Test
    fun `a member's player follows the Camp's song, waits at its end as the Camp's own pause, and plays the next one in step`() = runTest {
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        val view = loop.view(state)
        loop.follow(view, 2_000)
        assertEquals(0, loop.song)
        assertTrue(loop.engine.isPlaying)
        assertTrue("in step: ${loop.positionMs} vs ${loop.timelineIn(0, state)}", abs(loop.positionMs - loop.timelineIn(0, state)) <= CampFollower.STEP_MS)
        // The song's end, 50 s on: the player's own pause there is the Camp's, no Pause of the user's.
        loop.follow(view, 49_000)
        loop.follow(view, 2_000)
        assertEquals(1, loop.song)
        assertTrue(loop.engine.isPlaying)
        assertTrue("in step: ${loop.positionMs} vs ${loop.timelineIn(1, state)}", abs(loop.positionMs - loop.timelineIn(1, state)) <= 400)
        assertEquals(emptyList<String>(), loop.asked.filter { it != "played" })
    }

    @Test
    fun `a member's silent player loads the song it fills in with before it is asked to play, and plays that one on (the iPhone's pattern, SlotFollowTest)`() = runTest {
        val songs = tones(4)
        // The queue's change reaches the player after the turn.
        val loop = Loop(this, songs, filler = { except -> listOf(songs[2].ref, songs[3].ref).first { it.path != except } }, bridged = StandardTestDispatcher(testScheduler))
        val view = loop.view().let { it.copy(copies = it.copies - songs[0].path) }
        loop.turn(view)
        assertFalse(loop.engine.playWhenReady)
        assertEquals(Player.STATE_BUFFERING, loop.engine.playbackState)
        loop.follow(view, 5_000)
        assertTrue(loop.engine.isPlaying)
        assertEquals(listOf(2), loop.heard.map { it.second }.distinct())
        loop.engine.setPlayWhenReady(false)
        assertEquals("paused, it stays loaded", Player.STATE_READY, loop.engine.playbackState)
    }

    @Test
    fun `a turn takes the player as a plain snapshot and gives plain moves, so a member's own Pause is told to the Camp and keeps the music down`() {
        // The Camp simulation drives the loop this way, on its own fake player (lead, 2026-12-02).
        val songs = tones(2)
        val queue = QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.CAMP, Loop.CAMP, "Wren"), 1).book.current!!
        val card = songs[0].let { CardSong(it.title, it.artist, it.album, it.durationMs) }
        val state = Message.CampState("s1", 0, Loop.CAMP, 1, Loop.SERVER, 30_000, true, card, songs[0].path)
        val view = CampView(phase = CampPhase.LISTENING, campId = Loop.CAMP, hostId = "f-wren", hostName = "Wren", state = state, copies = mapOf(songs[0].path to songs[0].ref), lookedUp = setOf(songs[0].path))
        val files = object : CampFiles {
            override suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean = false

            override suspend fun cardAgain(song: SongRef, friendId: String, campId: String): Boolean = false

            override fun uploading(hash: String): Boolean = false

            override fun room(size: Long): Boolean = true

            override fun fetch(file: SongFile, how: CampFetch, keep: suspend () -> Unit) {}

            override fun playable(hash: String): SongRef? = null

            override fun ready(hash: String, fromMs: Long, lengthMs: Long): Boolean = true

            override fun played(hash: String) {}

            override fun ended() {}
        }
        val turns = CampTurns(CampFollower { 0 }, files, { _, _, _, _ -> null }, wanted = true)
        val playing = CampPlayerNow(true, PausedBy.USER, false, false, true, false, 30_000, 1f, 60_000, false, queue, queue.items[0].uid, queue.items[1].uid, 1f, false, false)
        // Each turn also tells the Camp this phone's time from a move to its sound, and from a seek in its song (sync441), and
        // lets a start's fade go (ss1).
        val prepares = CampFollower { 0 }.let { it.leadMs(CampSeek.PREPARE) + it.leadMs(CampSeek.START) }
        val seekPrepares = CampFollower { 0 }.let { it.leadMs(CampSeek.IN_SONG) + it.leadMs(CampSeek.START) }
        val inStep = turns.turn(view, Loop.SERVER, 0, playing)
        // A member names its song's length to its host too (14.8).
        assertEquals(CampMoves(pauseAtEnd = true, speed = Speed(), step = CampStep(), source = QueueSource(SourceKind.CAMP, Loop.CAMP, "Wren"), following = true, decoded = songs[0].path to 60_000L, prepares = prepares, seekPrepares = seekPrepares, cancelFade = true), inStep)
        turns.applied(true)
        val paused = turns.turn(view, Loop.SERVER + 500, 0, playing.copy(playWhenReady = false, playing = false, positionMs = 30_500))
        assertEquals(CampMoves(calls = listOf(CampCall.PAUSED), speed = Speed(), cancelDip = true, gain = 0f, prepares = prepares, seekPrepares = seekPrepares, cancelFade = true, hold = false), paused)
    }

    /** The member is in step in song [n] of [state]'s timeline, [lateMs] ahead of it ("My speaker is late"), its music heard. */
    private fun Loop.assertInStep(n: Int, state: Message.CampState, lateMs: Long = 0) {
        assertEquals(n, song)
        assertTrue(engine.isPlaying)
        assertEquals("heard", 1f, engine.campGain)
        assertTrue("in step: $positionMs vs ${timelineIn(n, state)} + $lateMs", abs(positionMs - lateMs - timelineIn(n, state)) <= SEEK_OVER_MS)
    }

    @Test
    fun `paused at 30 s and played with the Camp at 45 s, the member is never heard at 30 s, silent till placed (cs1 item 14)`() = runTest {
        // Council round 2: its Play played the old place for about 1.6 s before a dip took it to the live one.
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        loop.follow(loop.view(state), 20_000)
        loop.engine.setPlayWhenReady(false)
        loop.turn(loop.view(state))
        assertEquals(listOf("paused"), loop.asked)
        val away = loop.view(state, away = StepOut.PAUSED)
        loop.follow(away, 15_000)
        assertEquals("silent while it waits for Play", 0f, loop.engine.campGain)
        assertTrue(abs(loop.positionMs - 30_000) <= SEEK_OVER_MS)
        // Play, 45 s into the Camp's song: the player plays from 30 s, silent, and the Camp hears the Play (Rejoin).
        loop.engine.setPlayWhenReady(true)
        loop.turn(away)
        assertEquals(listOf("paused", "played"), loop.asked)
        loop.run(100)
        assertTrue(loop.engine.isPlaying)
        assertEquals(0f, loop.engine.campGain)
        loop.follow(loop.view(state), 1_500)
        assertEquals(0L, loop.heardOffMs)
        loop.assertInStep(0, state)
    }

    @Test
    fun `stepped out paused, a Rejoin puts the member on at the live place, heard only there (cs1 item 14)`() = runTest {
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        loop.follow(loop.view(state), 20_000)
        loop.engine.setPlayWhenReady(false)
        loop.turn(loop.view(state))
        loop.follow(loop.view(state, away = StepOut.PAUSED), 15_000)
        loop.follow(loop.view(state), 1_500)
        assertEquals(0L, loop.heardOffMs)
        loop.assertInStep(0, state)
    }

    @Test
    fun `another app's sound holds a member silent in the Camp, and its Play is heard only at the live place (cs1 item 14)`() = runTest {
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        val view = loop.view(state)
        loop.follow(view, 20_000)
        loop.slot.focusLost()
        loop.follow(view, 15_000)
        assertEquals("no Pause of the user's", emptyList<String>(), loop.asked)
        assertEquals(0f, loop.engine.campGain)
        loop.engine.setPlayWhenReady(true)
        loop.follow(view, 1_500)
        assertEquals(listOf("played"), loop.asked)
        assertEquals(0L, loop.heardOffMs)
        loop.assertInStep(0, state)
    }

    @Test
    fun `a host's own song playing is carried on into its Camp's queue, never dipped at a landing though its speaker is 150 ms late (host adopts)`() = runTest {
        // The timeline names the host's place without "My speaker is late", so the put-on the
        // follower asked for landed 150 ms off and was dipped ~1.5 s into the Camp, though nothing was loaded.
        val loop = Loop(this)
        loop.core.campWrite { it.play(loop.songs.map { song -> song.ref }, 0, PLAYLIST, loop.clock()) }
        loop.engine.setPlayWhenReady(true)
        loop.run(10_000)
        val state = loop.state(positionMs = loop.positionMs, atMs = loop.clock())
        val view = loop.view(state).copy(phase = CampPhase.HOSTING)
        val before = loop.slot.calls.size
        loop.follow(view, 6_000, lateMs = 150)
        assertEquals(SourceKind.CAMP, loop.core.book.value.current?.source?.kind)
        assertEquals("the same song, carried on", 0, loop.song)
        val moves = loop.slot.calls.drop(before).filter { it.startsWith("seek") || it.startsWith("load") }
        assertEquals("no load, no seek: $moves", emptyList<String>(), moves)
        assertEquals("never dipped: ${loop.quiet}", emptyList<Pair<Long, Float>>(), loop.quiet)
        assertTrue(loop.engine.isPlaying)
    }

    @Test
    fun `a host's own song paused is put on into its Camp's queue once, as a member's is, never carried on (host adopts)`() = runTest {
        // Carried on only while it plays on; a paused one is put on and timed as a put-on, once.
        val loop = Loop(this)
        loop.core.campWrite { it.play(loop.songs.map { song -> song.ref }, 0, PLAYLIST, loop.clock()) }
        loop.engine.setPlayWhenReady(true)
        loop.run(10_000)
        loop.engine.setPlayWhenReady(false)
        loop.run(100)
        val state = loop.state(positionMs = 20_000, atMs = loop.clock())
        val view = loop.view(state).copy(phase = CampPhase.HOSTING)
        val before = loop.slot.calls.size
        loop.follow(view, 4_000)
        assertEquals(SourceKind.CAMP, loop.core.book.value.current?.source?.kind)
        assertEquals("put on once: ${loop.slot.calls.drop(before)}", 1, loop.core.book.value.queues.count { it.source.kind == SourceKind.CAMP })
        assertEquals(0, loop.song)
        assertTrue(loop.engine.isPlaying)
        loop.assertInStep(0, state)
    }

    @Test
    fun `another app's music pausing a host that follows its Timeline steps it out paused, never held as a member is (5_3, 14_10)`() = runTest {
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        val view = loop.view(state).copy(phase = CampPhase.HOSTING)
        loop.follow(view, 20_000)
        loop.slot.focusLost()
        loop.follow(view, 1_000)
        assertEquals("away, as for its own Pause", listOf("paused"), loop.asked)
    }

    @Test
    fun `a call holds a member silent, and after it the music comes back only at the live place (cs1 item 14)`() = runTest {
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        val view = loop.view(state)
        loop.follow(view, 20_000)
        loop.slot.hold(true)
        loop.follow(view, 15_000)
        assertEquals(0f, loop.engine.campGain)
        // The call over: the player plays on from 30 s by itself.
        loop.slot.hold(false)
        loop.follow(view, 1_500)
        assertEquals(emptyList<String>(), loop.asked)
        assertEquals(0L, loop.heardOffMs)
        loop.assertInStep(0, state)
    }

    /** A member in a Camp whose song is not on this phone, other music of theirs heard for 5 s instead; and that Camp's view. */
    private fun TestScope.filledIn(): Pair<Loop, CampView> {
        val songs = tones(4)
        val loop = Loop(this, songs, filler = { except -> listOf(songs[2].ref, songs[3].ref).first { it.path != except } })
        val view = loop.view().let { it.copy(copies = it.copies - songs[0].path) }
        loop.follow(view, 5_000)
        assertEquals("heard filling in", 2, loop.heard.last().second)
        loop.heard.clear()
        return loop to view
    }

    /** The music filling in plays on for 20 s of [view] and is heard, all but its first moment, at full volume by the end. */
    private fun Loop.assertFillerHeard(view: CampView) {
        follow(view, 20_000)
        assertTrue("it plays", engine.isPlaying)
        assertTrue("other music fills in", song in 2..3)
        assertTrue("playing for 20 s, heard for ${heard.size * Loop.TICK_MS} ms, the Camp's gain ${engine.campGain}", heard.size * Loop.TICK_MS >= 19_000)
        assertEquals("at full volume", 1f, engine.campGain)
    }

    @Test
    fun `a member who pauses and plays again while the Camp's song is still arriving hears the music that fills in, then that song in step`() = runTest {
        val (loop, missing) = filledIn()
        loop.ready = false
        val view = missing.copy(copies = missing.copies + (loop.songs[0].path to SongRef(CampFollower.ARRIVING + "1")))
        loop.follow(view, 1_000)
        loop.engine.setPlayWhenReady(false)
        loop.turn(view)
        loop.follow(view.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED), 5_000)
        loop.heard.clear()
        loop.engine.setPlayWhenReady(true)
        loop.assertFillerHeard(view)
        val here = loop.view(view.state!!)
        loop.follow(here, 1_500)
        loop.assertInStep(0, here.state!!)
    }

    @Test
    fun `another app's music over the music that fills in keeps it silent till the member's Play, and then it is heard again`() = runTest {
        val (loop, view) = filledIn()
        loop.slot.focusLost()
        loop.follow(view, 5_000)
        assertEquals("silent under the other app", 0, loop.heard.size)
        loop.engine.setPlayWhenReady(true)
        loop.assertFillerHeard(view)
        assertEquals(listOf("played"), loop.asked)
    }

    @Test
    fun `a member who pauses and plays again while other music fills in hears it again`() = runTest {
        val (loop, view) = filledIn()
        loop.engine.setPlayWhenReady(false)
        loop.turn(view)
        loop.follow(view.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED), 5_000)
        loop.engine.setPlayWhenReady(true)
        loop.turn(view.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED))
        assertEquals(listOf("paused", "played"), loop.asked)
        loop.assertFillerHeard(view)
    }

    @Test
    fun `a member who pauses and taps Rejoin while other music fills in hears it again`() = runTest {
        val (loop, view) = filledIn()
        loop.engine.setPlayWhenReady(false)
        loop.turn(view)
        loop.follow(view.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED), 5_000)
        loop.assertFillerHeard(view)
    }

    @Test
    fun `a call over while other music fills in, that music is heard again`() = runTest {
        val (loop, view) = filledIn()
        loop.slot.hold(true)
        loop.follow(view, 5_000)
        assertEquals("silent in the call", 0f, loop.engine.campGain)
        loop.heard.clear()
        loop.slot.hold(false)
        loop.assertFillerHeard(view)
    }

    @Test
    fun `a member who paused on a Camp song plays again once the Camp is on one not on this phone, and hears the song they paused on fill in`() = runTest {
        val loop = Loop(this)
        loop.follow(loop.view(), 5_000)
        loop.engine.setPlayWhenReady(false)
        loop.turn(loop.view())
        val moved = loop.view(loop.state(1, 0, atMs = loop.clock(), seq = 2)).let { it.copy(copies = it.copies - loop.songs[1].path) }
        loop.follow(moved.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED), 5_000)
        loop.heard.clear()
        loop.engine.setPlayWhenReady(true)
        loop.follow(moved, 20_000)
        assertEquals("the song it paused on", 0, loop.song)
        assertTrue("playing for 20 s, heard for ${loop.heard.size * Loop.TICK_MS} ms, the Camp's gain ${loop.engine.campGain}", loop.heard.size * Loop.TICK_MS >= 19_000)
        assertEquals("at full volume", 1f, loop.engine.campGain)
    }

    @Test
    fun `a member who plays again while the Camp's new song is still looked for on this phone hears what they paused on`() = runTest {
        val loop = Loop(this)
        loop.follow(loop.view(), 5_000)
        loop.engine.setPlayWhenReady(false)
        loop.turn(loop.view())
        val found = loop.view(loop.state(1, 0, atMs = loop.clock(), seq = 2))
        val looking = found.copy(copies = found.copies - loop.songs[1].path, lookedUp = found.lookedUp - loop.songs[1].path)
        loop.follow(looking.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED), 5_000)
        loop.heard.clear()
        loop.engine.setPlayWhenReady(true)
        loop.follow(looking, 5_000)
        assertTrue("looked for 5 s, heard for ${loop.heard.size * Loop.TICK_MS} ms, the Camp's gain ${loop.engine.campGain}", loop.heard.size * Loop.TICK_MS >= 4_000)
        assertEquals("the song it paused on, no other", listOf(0), loop.heard.map { it.second }.distinct())
        assertEquals("at full volume", 1f, loop.engine.campGain)
        loop.follow(found, 300)
        assertEquals("found, it comes in", 1, loop.song)
        // On a song it has, a Play is silent again till placed (cs1 item 14), one a moment after it came in too.
        val before = loop.heardOffMs
        loop.engine.setPlayWhenReady(false)
        loop.turn(found)
        loop.follow(found.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED), 700)
        loop.engine.setPlayWhenReady(true)
        loop.follow(found, 2_500)
        assertEquals("heard off its place, ms", before, loop.heardOffMs)
        loop.assertInStep(1, found.state!!)
    }

    @Test
    fun `a member who paused just before a song's end and plays as the Camp's next one starts never hears that end, also after other music filled in`() = runTest {
        val (loop, missing) = filledIn()
        val view = loop.view(missing.state!!)
        // The song's file came: the Camp's song plays to 1.2 s before its end.
        loop.follow(view, 48_800 - loop.clock())
        assertEquals("on the Camp's song", 0, loop.song)
        loop.assertInStep(0, view.state!!)
        loop.engine.setPlayWhenReady(false)
        loop.turn(view)
        loop.follow(view.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED), 1_700)
        loop.heard.clear()
        loop.engine.setPlayWhenReady(true)
        loop.follow(view, 5_000)
        assertEquals("the song before heard, ms", 0, loop.heard.count { it.second == 0 } * Loop.TICK_MS)
        loop.assertInStep(1, view.state!!)
    }

    @Test
    fun `back after a pause to other music filling in, a member is placed at once as the Camp moves on to that very song`() = runTest {
        val (loop, view) = filledIn()
        loop.engine.setPlayWhenReady(false)
        loop.turn(view)
        loop.follow(view.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED), 5_000)
        loop.engine.setPlayWhenReady(true)
        loop.assertFillerHeard(view)
        assertEquals("the same one plays on", 2, loop.song)
        val before = loop.heardOffMs
        val now = loop.view(loop.state(2, 50_000, atMs = loop.clock(), seq = 2))
        loop.follow(now, 1_500)
        assertTrue("heard off its place for ${loop.heardOffMs - before} ms", loop.heardOffMs - before <= 2 * CampFollower.DIP_OUT_MS)
        loop.assertInStep(2, now.state!!)
    }

    @Test
    fun `a catch-up dip on its way when the host seeks elsewhere never seeks the old place, and the member is at the new one at once (cs1 item 18)`() = runTest {
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        val view = loop.view(state)
        loop.follow(view, 20_000)
        // A slip of a second (an underrun): a first read, then the dip, its seek after the fade out.
        loop.engine.seek(loop.engine.index, loop.positionMs - 1_000)
        loop.turn(view)
        loop.run(CampFollower.STEP_MS)
        loop.turn(view)
        loop.run(50)
        // The host seeks to 45 s during the fade out.
        val sought = loop.state(positionMs = 45_000, atMs = loop.clock(), seq = 2)
        val before = loop.slot.calls.size
        loop.follow(loop.view(sought), 1_000)
        val seeks = loop.slot.calls.drop(before).filter { it.startsWith("seek") }.map { it.substringAfterLast(' ').toLong() }
        assertTrue("no seek to the old place: $seeks", seeks.isNotEmpty() && seeks.all { it >= 45_000 })
        loop.assertInStep(0, sought)
    }

    @Test
    fun `a host on its own queue held by a call or paused by another app is away, and back at the Camp's place once it plays (cs1 item 15)`() = runTest {
        // Council round 2 (Fable P1): neither was the host's Pause, so its Play, or the call's end, played on from where it
        // stopped, and the Camp's state went back there for everyone.
        val loop = Loop(this)
        loop.core.switch { it.play(loop.songs.map { song -> song.ref }, 0, PLAYLIST, loop.clock()) }
        loop.engine.setPlayWhenReady(true)
        val host = loop.host()
        val away = host.copy(away = StepOut.PAUSED)
        loop.follow(host, 5_000)
        // Its Play before the Camp went live.
        loop.asked.clear()
        loop.slot.hold(true)
        loop.follow(host, 1_000)
        // Away for the call, no Pause of its own: the empty Camp's 15 minutes do not count a call (Grok review, round 2).
        assertEquals("away while the call holds it", listOf("step out PAUSED"), loop.asked)
        assertEquals("silent while held", 0f, loop.engine.campGain)
        loop.follow(away, 2_000)
        // The call's end: the player plays on from where the call held it, silent till its Rejoin took it to the Camp's
        // place (Grok review, round 2: heard at the frozen place).
        loop.slot.hold(false)
        loop.follow(away, 1_000)
        assertEquals("back once the call lets it go", listOf("step out PAUSED", "played"), loop.asked)
        assertTrue(loop.engine.isPlaying)
        assertEquals("silent till back", 0f, loop.engine.campGain)
        loop.follow(host, 1_000)
        assertEquals("heard once back", 1f, loop.engine.campGain)
        loop.slot.focusLost()
        loop.follow(host, 1_000)
        assertEquals(listOf("step out PAUSED", "played", "paused"), loop.asked)
        loop.engine.setPlayWhenReady(true)
        loop.follow(host, 1_000)
        assertEquals(listOf("step out PAUSED", "played", "paused", "played"), loop.asked)
        // A Pause of its own during a call: away, and the call's end plays nothing.
        loop.slot.hold(true)
        loop.follow(host, 1_000)
        loop.engine.setPlayWhenReady(false)
        loop.follow(away, 1_000)
        loop.slot.hold(false)
        loop.follow(away, 1_000)
        assertEquals(listOf("step out PAUSED", "played", "paused", "played", "step out PAUSED", "paused"), loop.asked)
    }

    @Test
    fun `a member in step runs on into the Camp's next song gapless at its end, no pause there, no Play, no load, no seek and no fade (cs1 item 16, fx2 item 4)`() = runTest {
        for (lateMs in listOf(0L, 250L)) {
            val loop = Loop(this)
            val state = loop.state(positionMs = 10_000, atMs = loop.clock())
            val view = loop.view(state)
            loop.follow(view, 45_000, lateMs)
            val before = loop.slot.calls.size
            var faded = false
            // The song's end 5 s on; then 5 s into the next.
            repeat(1_000) {
                loop.follow(view, 10, lateMs)
                faded = faded || loop.engine.campGain < 1f
            }
            loop.assertInStep(1, state, lateMs)
            val calls = loop.slot.calls.drop(before).filterNot { it.startsWith("apply") || it.startsWith("pauseAtEnd") }
            // Council round 3 (Opus P2-7): it paused at the end and was played again, the player's start a gap each time.
            assertEquals("late $lateMs: it only runs on", emptyList<String>(), calls)
            assertFalse("no fade", faded)
            assertEquals(0L, loop.heardOffMs)
            assertEquals(emptyList<String>(), loop.asked)
        }
    }

    @Test
    fun `a member running on into its next song pauses at its end again once a start ahead fades it out (fx6 item 4, P3-1)`() = runTest {
        // Council round 4 (Fable P3-1): the run-on kept through a fade for the host's Next, so the player went on by itself
        // into the song after it mid-fade, unheld, instead of waiting for the start.
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000, atMs = loop.clock())
        loop.follow(loop.view(state), 48_800)
        assertFalse("running on into its next song", loop.slot.pauseAtEnd)
        val next = loop.state(song = 2, positionMs = 0, atMs = loop.clock(), seq = 2).copy(startMs = Loop.SERVER + loop.clock() + 1_500)
        loop.turn(loop.view(next))
        assertTrue("its fade out: no song starts by itself", loop.slot.pauseAtEnd)
    }

    @Test
    fun `the user's Pause while a start holds the player at its song's end is the user's own, never the Camp's (fx6 item 4, P3-3)`() = runTest {
        // Council round 4 (Fable P3-3): held from a song's end, the player is already paused there by itself, so the user's
        // Pause makes no change of its own. Already so: the hold's own pause is told again as a request (Media3 tells a
        // change of the reason alone, ExoPlayerImpl.updatePlaybackInfo), so the end's reason is gone before the Pause.
        val loop = Loop(this, decoded = mapOf(0 to 57_000))
        val view = loop.view(loop.state(positionMs = 10_000))
        loop.follow(view, 47_500)
        assertFalse("waiting at the song's end", loop.engine.isPlaying)
        val next = loop.view(loop.state(song = 2, positionMs = 0, atMs = loop.clock(), seq = 2).copy(startMs = Loop.SERVER + loop.clock() + 1_000))
        loop.follow(next, 300)
        assertTrue("held for the start", loop.engine.campHolding)
        assertEquals(PausedBy.USER, pausedBy(loop.engine.pausedFor))
        loop.engine.setPlayWhenReady(false)
        loop.follow(next, 200)
        assertEquals(listOf("paused"), loop.asked)
    }

    @Test
    fun `headphones out or another app's music while a start holds the player end the hold as a pause, never playing at the start (fx6 item 4, Opus P3)`() = runTest {
        // Council round 4 (Opus P3): the player held paused hears its pause for the phone with no change of play, so the hold
        // stood and played at the start, out of the speaker or over the other app.
        for (unplug in listOf(true, false)) {
            val loop = Loop(this)
            val view = loop.view(loop.state(positionMs = 10_000))
            loop.follow(view, 3_000)
            val next = loop.view(loop.state(song = 2, positionMs = 0, atMs = loop.clock(), seq = 2).copy(startMs = Loop.SERVER + loop.clock() + 1_000))
            // Held from its time to be ready till a start's lead before its start (the Loop's leads as measured).
            loop.follow(next, 1_000 - loop.follower.leadMs(CampSeek.START) - 20)
            assertTrue("held for the start", loop.engine.campHolding)
            if (unplug) loop.slot.unplugged() else loop.slot.focusLost()
            loop.follow(next, 100)
            assertFalse(loop.engine.campHolding)
            // Headphones out is the user's own Pause (cs1 item 2), the member stepped out by it; another app's music holds
            // the player in the Camp.
            assertEquals("unplugged $unplug", if (unplug) listOf("paused") else emptyList(), loop.asked)
            loop.follow(if (unplug) loop.view(next.state!!, away = StepOut.PAUSED) else next, 2_000)
            assertFalse("unplugged $unplug: silent after the start", loop.engine.isPlaying)
        }
    }

    @Test
    fun `a hold made inside one of the player's callbacks stands, though the player's last pause, long played on since, was for headphones out (fx6, Grok review)`() = runTest {
        // Grok review (fx6 item 4, Opus P3): the player keeps the reason of its last pause through a Play, and a hold made in
        // one of its callbacks is told after that callback's own change, which read that old reason as a new pause.
        val loop = Loop(this)
        loop.follow(loop.view(loop.state(positionMs = 10_000)), 2_000)
        loop.slot.unplugged()
        runCurrent()
        loop.engine.setPlayWhenReady(true)
        loop.run(200)
        assertTrue(loop.engine.isPlaying)
        loop.engine.addListener(object : EngineListener {
            override fun onPlayingChanged(playing: Boolean) {
                if (!playing && !loop.engine.campHolding) loop.engine.campHold(true)
            }
        })
        loop.slot.hold(true)
        runCurrent()
        assertTrue("the hold stands", loop.engine.campHolding)
        // Headphones out now, while it holds: that ends it.
        loop.slot.unplugged()
        runCurrent()
        assertFalse(loop.engine.campHolding)
    }

    @Test
    fun `a start let go before its player is ready and sought meanwhile is timed from its readiness to its first sound, never to the seek (fx6, Grok review)`() = runTest {
        // Grok review (fx6 item 1): the first sound was the place moving from where it was at the release, so a seek while
        // the player got ready read as its sound at once.
        val loop = Loop(this)
        loop.core.switch { it.play(listOf(loop.songs[1].ref), 0, ALBUM, loop.clock()) }
        loop.engine.campHold(true)
        runCurrent()
        val lead = loop.follower.leadMs(CampSeek.START)
        loop.follower.started()
        loop.engine.campHold(false)
        backgroundScope.campSound(loop.engine, loop.follower)
        runCurrent()
        loop.engine.seek(loop.engine.index, 30_000)
        repeat(40) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(10))
            loop.run(10)
        }
        // The phone's own first start, its time taken at once (decision 31), never moved a part of the way from the default.
        assertTrue("timed to its sound, its audio ${Loop.RESUME_MS} ms after it plays: ${loop.follower.leadMs(CampSeek.START)}", loop.follower.leadMs(CampSeek.START) in Loop.RESUME_MS until app.lyrify.huddle.seekLead(lead, Loop.RESUME_MS))
    }

    @Test
    fun `the phone stays awake while a member waits at its song's end for the timeline (fx6 item 4, P3-7)`() = runTest {
        // Council round 4 (Fable P3-7): paused at its end, the player lets its wake lock go, and a phone asleep then starts
        // the next song late.
        val loop = Loop(this, decoded = mapOf(0 to 57_000))
        val view = loop.view(loop.state(positionMs = 10_000))
        loop.follow(view, 47_500)
        assertFalse(loop.engine.isPlaying)
        assertEquals("awake while it waits", true, loop.awake.lastOrNull())
        loop.follow(view, 4_000)
        assertTrue(loop.engine.isPlaying)
        assertEquals("let sleep once it plays", false, loop.awake.lastOrNull())
    }

    @Test
    fun `a Play while the member waits at a song's end for the timeline never starts the next song before it (cs1 item 19)`() = runTest {
        // Council round 2: the player paused at its song's end shows as paused, and a Play there went on to the next song
        // from its start at once, seconds before the Camp.
        val loop = Loop(this, decoded = mapOf(0 to 57_000))
        val state = loop.state(positionMs = 10_000)
        val view = loop.view(state)
        // The file ends 3 s before its card: the player waits there for the timeline.
        loop.follow(view, 47_500)
        assertEquals(0, loop.song)
        assertFalse(loop.engine.playWhenReady)
        loop.engine.setPlayWhenReady(true)
        loop.follow(view, 1_000)
        assertEquals("still waiting at the song's end", 0, loop.song)
        assertFalse(loop.engine.isPlaying)
        loop.follow(view, 3_000)
        loop.assertInStep(1, state)
        assertEquals(0L, loop.heardOffMs)
        // The next song started once, as the timeline got there (50 s on), and the Play asked nothing of the Camp.
        assertEquals(listOf(50_000L to 1), loop.starts.filter { it.second == 1 })
        assertEquals(emptyList<String>(), loop.asked)
    }

    @Test
    fun `a song of the member's own picked while it waits at a song's end plays at once, its Play not held for the Camp (cs1 item 19)`() = runTest {
        val loop = Loop(this, decoded = mapOf(0 to 57_000))
        val state = loop.state(positionMs = 10_000)
        loop.follow(loop.view(state), 47_500)
        assertFalse(loop.engine.playWhenReady)
        // Play just for me: another queue, then its Play, before the loop's next turn.
        loop.core.switch { it.play(loop.songs.map { song -> song.ref }, 3, PLAYLIST, loop.clock()) }
        loop.engine.setPlayWhenReady(true)
        loop.run(200)
        assertTrue(loop.engine.isPlaying)
        assertEquals(3, loop.song)
    }

    @Test
    fun `a Pause while the member waits at a song's end is the user's own, and the next song never plays for them (cs1 item 19)`() = runTest {
        val loop = Loop(this, decoded = mapOf(0 to 57_000))
        val state = loop.state(positionMs = 10_000)
        loop.follow(loop.view(state), 47_500)
        // A headset's Pause: the player is paused already, waiting.
        loop.engine.setPlayWhenReady(false)
        loop.follow(loop.view(state), CampFollower.STEP_MS + 100)
        assertEquals(listOf("paused"), loop.asked)
        loop.follow(loop.view(state, away = StepOut.PAUSED), 4_000)
        assertFalse(loop.engine.isPlaying)
        assertEquals(0, loop.song)
    }

    private fun song(title: String, book: Boolean = false, podcast: Boolean = false) =
        Song(SongRef("/storage/emulated/0/Music/$title.mp3"), title, "Kit Calloway", null, null, 200_000, null, null, null, null, "Music/", null, null, 1, null, isAudiobook = book, isPodcast = podcast)

    /** A queue of [songs] in their order, each its index + 100 as uid, playing the one at [index]. */
    private fun queue(songs: List<Song>, index: Int = 0) = Queue("q-1", SongsTabSource, songs.mapIndexed { at, song -> QueueItem(100L + at, song.ref) }, index)

    private suspend fun picked(songs: List<Song>, hashes: Map<String, String?>, hash: String, nth: Int, index: Int = 0, library: List<Song> = songs): Long? =
        picked(queue(songs, index), { path -> library.firstOrNull { it.path == path } }, { hashes[it.title] }, hash, nth)

    @Test
    fun `a member's player fades out for a move's start, holds the new song silent, and starts it at the start, never heard before (in2, ss1 through the turn)`() = runTest {
        // ss1's member side, merged into cs1's turn: the fade, the hold and the start are CampMoves the engine carries out.
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        loop.follow(loop.view(state), 5_000)
        loop.assertInStep(0, state)
        // The host's Next: song 1 from its start, 1.2 s ahead on the Camp's clock.
        val tap = loop.clock()
        val start = tap + 1_200
        val next = loop.state(song = 1, positionMs = 0, atMs = tap, seq = 2).copy(startMs = Loop.SERVER + start)
        loop.heard.clear()
        loop.follow(loop.view(next), 3_000)
        val first = loop.heard.firstOrNull { it.second == 1 }?.first
        assertNotNull("song 1 heard", first)
        assertTrue("song 1 first heard at its start: $first vs $start", first!! in start - 150..start + 100)
        assertTrue("song 0 not heard once song 1 starts", loop.heard.none { (at, song) -> song == 0 && at >= start })
        assertEquals(1, loop.song)
        assertFalse(loop.engine.campHolding)
        assertEquals(1f, loop.engine.campGain)
        assertTrue("in step: ${loop.positionMs} vs ${loop.clock() - start}", abs(loop.positionMs - (loop.clock() - start)) <= SEEK_OVER_MS)
    }

    @Test
    fun `a member's start plays its first notes at full gain, as the host's do, no ramp up from the hold (council round 3, fx2 item 1)`() = runTest {
        // Grok P1, Opus P3-3: the turn that let the hold go ramped the gain up from 0 over 250 ms, while the host started at 1.
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        loop.follow(loop.view(state), 5_000)
        val tap = loop.clock()
        val start = tap + 1_200
        val next = loop.state(song = 1, positionMs = 0, atMs = tap, seq = 2).copy(startMs = Loop.SERVER + start)
        loop.follow(loop.view(next), 3_000)
        assertEquals(1, loop.song)
        // From its release, a start's lead before its start (the fade out before the hold ends just before it).
        assertEquals("heard under full gain from its start", emptyList<Pair<Long, Float>>(), loop.quiet.filter { (at, _) -> at >= start - loop.follower.leadMs(CampSeek.START) })
    }

    @Test
    fun `a member's seek in its song held for a start never moves its time to be ready, a song put on for one does (council round 5, Opus F2)`() = runTest {
        // Council round 5 (Opus F2): a seek in the song playing is ready at once; timed as a load, it pulled the lead down
        // 30 % each time, so the next song change on a slow phone sounded late.
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        loop.follow(loop.view(state), 5_000)
        loop.follower.prepared(400)
        val tap = loop.clock()
        loop.follow(loop.view(loop.state(positionMs = 30_000, atMs = tap, seq = 2).copy(startMs = Loop.SERVER + tap + 2_000)), 4_000)
        assertEquals("a seek's hold, no load", 400L, loop.follower.leadMs(CampSeek.PREPARE))
        val next = loop.clock()
        loop.follow(loop.view(loop.state(song = 1, positionMs = 0, atMs = next, seq = 3).copy(startMs = Loop.SERVER + next + 2_000)), 4_000)
        assertEquals(1, loop.song)
        assertTrue("a song put on is a load: ${loop.follower.leadMs(CampSeek.PREPARE)}", loop.follower.leadMs(CampSeek.PREPARE) != 400L)
    }

    @Test
    fun `the host's Resume for everyone, a seek in its own song held for its start, is made a seek's lead before it and never moves its time to be ready (council round 5, Opus F2)`() = runTest {
        val loop = Loop(this)
        loop.hosting()
        loop.follower.prepared(400)
        loop.engine.setPlayWhenReady(false)
        runCurrent()
        val start = loop.clock() + 1_500
        val view = loop.host().let { it.copy(state = it.state!!.copy(startMs = Loop.SERVER + start)) }
        loop.startOf = { Loop.SERVER + start }
        // As CampPart's control does it: held for the start, then the player's Play.
        campResume(loop.engine, loop.turns, view) { 1 }
        loop.engine.setPlayWhenReady(true)
        val made = start - loop.follower.leadMs(CampSeek.START) - loop.follower.leadMs(CampSeek.IN_SONG)
        loop.follow(view, made - 100 - loop.clock())
        assertEquals("not made a load's time before it", false, loop.turns.hostMove?.made)
        loop.follow(view, 2_000)
        assertNull(loop.turns.hostMove)
        assertTrue(loop.engine.isPlaying)
        assertEquals("a seek's hold, no load", 400L, loop.follower.leadMs(CampSeek.PREPARE))
    }

    @Test
    fun `a Pause for everyone while a start's fade is down pauses the player first, then sets the gain back, never a moment at full gain (fx2 item 6)`() = runTest {
        // Council round 3 (Grok P3): the turn set the gain back to 1 before the pause, a blip of the music at full gain.
        val loop = Loop(this)
        val state = loop.state(positionMs = 10_000)
        loop.follow(loop.view(state), 5_000)
        val tap = loop.clock()
        val seek = loop.state(positionMs = 30_000, atMs = tap, seq = 2).copy(startMs = Loop.SERVER + tap + 2_000)
        loop.follow(loop.view(seek), 600)
        assertTrue("fading: ${loop.engine.campGain}", loop.engine.campGain < 0.9f)
        loop.slot.calls.clear()
        loop.turn(loop.view(loop.state(positionMs = 30_000, atMs = loop.clock(), playing = false, seq = 3)))
        val calls = loop.slot.calls.filter { it == "play false" || it.startsWith("volume") }
        assertEquals(listOf("play false", "volume 1.0"), calls)
        assertFalse(loop.engine.playWhenReady)
    }

    @Test
    fun `a host's own Next waits for its start, the old song fades out, the new one is held silent and starts at the start (in2, ss1 through the turn)`() = runTest {
        // ss1's host side, merged into cs1's turn: the gate takes the move, CampTurns decides it, CampHands makes it.
        val loop = Loop(this)
        loop.core.switch { it.play(loop.songs.map { song -> song.ref }, 0, PLAYLIST, loop.clock()) }
        loop.engine.setPlayWhenReady(true)
        val host = loop.host()
        loop.gate(host)
        loop.follow(host, 5_000)
        val tap = loop.clock()
        val start = tap + 1_200
        loop.startOf = { Loop.SERVER + start }
        loop.engine.seek(loop.engine.index + 1, 0)
        assertEquals("the player stays at the tap", 0, loop.song)
        loop.heard.clear()
        loop.follow(host, 3_000)
        val first = loop.heard.firstOrNull { it.second == 1 }?.first
        assertNotNull("song 1 heard", first)
        assertTrue("song 1 first heard at its start: $first vs $start", first!! in start - 150..start + 100)
        assertTrue("song 0 not heard once song 1 starts", loop.heard.none { (at, song) -> song == 0 && at >= start })
        assertEquals(1, loop.song)
        assertFalse(loop.engine.campHolding)
        assertEquals(1f, loop.engine.campGain)
        assertTrue("from its start: ${loop.positionMs} vs ${loop.clock() - start}", abs(loop.positionMs - (loop.clock() - start)) <= SEEK_OVER_MS)
    }

    /** The host playing its own queue of the Loop's songs from song 0 at [positionMs], its Camp's gate on, 5 s on. */
    private fun Loop.hosting(positionMs: Long = 0): CampView {
        core.switch { it.play(songs.map { song -> song.ref }, 0, PLAYLIST, clock()).let { played -> played.copy(book = played.book.place(0, positionMs)) } }
        engine.setPlayWhenReady(true)
        return host().also { host ->
            gate(host)
            follow(host, 5_000)
        }
    }

    @Test
    fun `a second Next while the host's own move waits goes on from the song to come, and the session shows that song (fx3 item 2)`() = runTest {
        // Council round 3 (Fable P2-1, Opus P2-2): the session counted Next from the song still playing, so a double Next
        // moved one song, and the notification showed the old song through the wait.
        val loop = Loop(this)
        loop.hosting()
        val tap = loop.clock()
        loop.startOf = { Loop.SERVER + tap + 1_200 }
        val player = LyrifyPlayer(Looper.getMainLooper(), loop.engine, loop.core, { SkipAmounts(10_000, 10_000) }, {}, campWaiting = { loop.turns.hostMove })
        player.seekToNext()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the session shows the song to come", 1, player.currentMediaItemIndex)
        assertEquals("from its start", 0L, player.currentPosition)
        player.seekToNext()
        shadowOf(Looper.getMainLooper()).idle()
        val uids = loop.core.book.value.current!!.items.map { it.uid }
        assertEquals("two Nexts, two songs on", uids[2], loop.turns.hostMove?.uid)
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals("the player stays at the tap", 0, loop.song)
        player.seekToPrevious()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Previous from the song to come", uids[1], loop.turns.hostMove?.uid)
        player.release()
    }

    @Test
    fun `a controller's Next, Previous, pick and seek on a host that follows its Timeline are its Camp's taps, the player left where it is (5_3)`() = runTest {
        val loop = Loop(this)
        loop.core.switch { it.play(loop.songs.map { song -> song.ref }, 0, PLAYLIST, loop.clock()) }
        loop.engine.setPlayWhenReady(true)
        loop.run(5_000)
        val taps = mutableListOf<Pair<CampAction, Long?>>()
        var taking = true
        val player = LyrifyPlayer(Looper.getMainLooper(), loop.engine, loop.core, { SkipAmounts(10_000, 10_000) }, {}, campTap = { action, at -> taking.also { if (it) taps += action to at } })
        player.seekToNext()
        player.seekToPrevious()
        player.seekTo(1, 0)
        player.seekTo(0, 0)
        player.seekTo(30_000)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(CampAction.NEXT to null, CampAction.PREVIOUS to null, CampAction.NEXT to null, CampAction.SEEK to 0L, CampAction.SEEK to 30_000L), taps)
        assertEquals("the player stays on its song", 0, loop.song)
        assertTrue("and its place: ${loop.positionMs}", loop.positionMs in 4_000..6_000)
        // Not the Camp's (its own music, a host on its own queue): the player moves as ever.
        taking = false
        player.seekToNext()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, loop.song)
        player.release()
    }

    @Test
    fun `while the host's copy of its Camp queue plays the guard refuses no Next, Previous, seek or song's end (u3 copy guard, condition 1)`() = runTest {
        // copy-guard-design.md: the session's Next, Previous and seek (notification, media buttons, the car's skip) are the
        // Camp's taps; the player's own moves in the copy (a song's end, a Next or seek not the Camp's) are place-only.
        val loop = Loop(this, copy = { it.source == PLAYLIST })
        loop.core.campWrite { it.play(loop.songs.map { song -> song.ref }, 0, PLAYLIST, loop.clock()) }
        loop.engine.setPlayWhenReady(true)
        loop.run(5_000)
        val taps = mutableListOf<Pair<CampAction, Long?>>()
        var taking = true
        val player = LyrifyPlayer(Looper.getMainLooper(), loop.engine, loop.core, { SkipAmounts(10_000, 10_000) }, {}, campTap = { action, at -> taking.also { if (it) taps += action to at } })
        val copy = loop.core.book.value.current!!
        player.seekToNext()
        player.seekToPrevious()
        player.seekTo(30_000)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(CampAction.NEXT to null, CampAction.PREVIOUS to null, CampAction.SEEK to 30_000L), taps)
        assertEquals(copy.items, loop.core.book.value.current!!.items)
        taking = false
        player.seekToNext()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("a Next not the Camp's moves the player", 1, loop.song)
        assertEquals(1, loop.core.book.value.current!!.index)
        player.seekTo(50_000)
        shadowOf(Looper.getMainLooper()).idle()
        loop.run(15_000)
        assertEquals("the song's end moves it on", 2, loop.song)
        assertEquals(2, loop.core.book.value.current!!.index)
        assertEquals(copy.items, loop.core.book.value.current!!.items)
        player.release()
    }

    @Test
    fun `a controller's remove on a host that follows its Timeline goes to its Camp for the song playing and its next only, and a move changes nothing (5_3, u3 fix 2)`() = runTest {
        // host-edit-paths.md E3 and E4: the host's copy holds the songs played, the song playing and one next.
        val loop = Loop(this)
        loop.core.switch { it.play(loop.songs.map { song -> song.ref }, 0, PLAYLIST, loop.clock()) }
        loop.engine.setPlayWhenReady(true)
        loop.run(5_000)
        val edits = mutableListOf<List<Int>>()
        var taking = true
        val player = LyrifyPlayer(Looper.getMainLooper(), loop.engine, loop.core, { SkipAmounts(10_000, 10_000) }, {}, campEdit = { ahead -> taking.also { if (it) edits += ahead } })
        player.seekTo(1, 0)
        shadowOf(Looper.getMainLooper()).idle()
        val before = loop.core.book.value
        player.removeMediaItem(1)
        player.removeMediaItems(0, 3)
        player.removeMediaItem(3)
        player.moveMediaItem(2, 3)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(listOf(0), listOf(0, 1), emptyList(), emptyList()), edits)
        assertEquals("the copy as it was", before, loop.core.book.value)
        // The service reads the Camp queue's rows as the remove comes, not once its launch runs (a song's end between).
        val service = File("src/main/java/app/lyrify/player/PlaybackService.kt").readText().replace(Regex("\\s+"), " ")
        assertTrue(service.contains("if (taken) { val rows = camp.queue() scope.launch { ahead.sortedDescending()"))
        // Its own music: the song leaves the queue as ever.
        taking = false
        player.removeMediaItem(3)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before.current!!.items.dropLast(1), loop.core.book.value.current!!.items)
        player.release()
    }

    @Test
    fun `in a long queue a controller's pick, remove and move are the songs it was shown, though the player moves as the Camp is asked`() = runTest {
        val loop = Loop(this, songs = tones(300))
        loop.core.switch { it.play(loop.songs.map { song -> song.ref }, 249, PLAYLIST, loop.clock()) }
        val taps = mutableListOf<CampAction>()
        val edits = mutableListOf<List<Int>>()
        var taking = true
        // The player goes to the first song before the Camp says it takes nothing: the session shows other songs by then.
        fun jumped(): Boolean = false.also { loop.core.switch { it.jump(it.currentId!!, 0, loop.clock()) } }
        val player = LyrifyPlayer(
            Looper.getMainLooper(), loop.engine, loop.core, { SkipAmounts(10_000, 10_000) }, {},
            campTap = { action, _ -> if (taking) taps.add(action) else jumped() },
            campEdit = { ahead -> if (taking) edits.add(ahead) else jumped() },
        )
        fun shown(): Int {
            loop.core.switch { it.jump(it.currentId!!, 249, loop.clock()) }
            shadowOf(Looper.getMainLooper()).idle()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
            return player.currentMediaItemIndex
        }
        val at = shown()
        assertEquals("songs shown", 200, player.mediaItemCount)
        player.seekTo(at + 1, 0)
        player.seekTo(at - 1, 0)
        player.seekTo(at, 0)
        player.removeMediaItems(at - 1, at + 3)
        assertEquals(listOf(CampAction.NEXT, CampAction.PREVIOUS, CampAction.SEEK), taps)
        assertEquals("the song playing and its next", listOf(listOf(0, 1)), edits)

        taking = false
        player.seekTo(at + 10, 0)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the song picked", 259, loop.song)
        val before = loop.core.book.value.current!!.items
        player.removeMediaItem(shown() + 3)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the song removed", before - before[252], loop.core.book.value.current!!.items)
        val left = loop.core.book.value.current!!.items
        shown().let { player.moveMediaItem(it + 5, it + 6) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the song moved", left.toMutableList().apply { add(255, removeAt(254)) }, loop.core.book.value.current!!.items)
        player.release()
    }

    @Test
    fun `this phone's Camp copy is the host's on its Timeline and every live member's, never with no live Camp nor on a host's own queue`() {
        val copy = Queue("q1", QueueSource(SourceKind.CAMP, "c", "Wren"), emptyList())
        val other = Queue("q2", QueueSource(SourceKind.CAMP, "c0", "Wren"), emptyList())
        val own = Queue("q3", ALBUM, emptyList())
        val live = listOf(
            CampView(phase = CampPhase.HOSTING, campId = "c"),
            CampView(phase = CampPhase.HOSTING, campId = "c", away = StepOut.PAUSED),
            CampView(phase = CampPhase.JOINING, campId = "c"),
            CampView(phase = CampPhase.LISTENING, campId = "c"),
            CampView(phase = CampPhase.STEPPED_OUT, campId = "c", away = StepOut.PAUSED),
            CampView(phase = CampPhase.STEPPED_OUT, campId = "c", away = StepOut.OWN),
        )
        live.forEach { view ->
            assertEquals("$view", "c", campCopyId(view))
            assertTrue("$view", campCopy(view, copy))
            assertFalse("an earlier Camp's copy: $view", campCopy(view, other))
            assertFalse("its own music: $view", campCopy(view, own))
            assertFalse("no queue: $view", campCopy(view, null))
        }
        // Playing the Camp copy after "Listen on my own" (STEPPED_OUT + OWN) is the member's own playback till Rejoin.
        val listenOnOwn = CampView(phase = CampPhase.STEPPED_OUT, campId = "c", away = StepOut.OWN)
        assertNull(campCopyId(listenOnOwn, playing = true))
        assertFalse(campCopy(listenOnOwn, copy, playing = true))
        assertEquals("c", campCopyId(listenOnOwn, playing = false))
        assertTrue(campCopy(listenOnOwn, copy, playing = false))
        val gone = listOf(
            CampView(phase = CampPhase.HOSTING, campId = "c", ownQueue = true),
            CampView(phase = CampPhase.NONE, campId = "c"),
            CampView(phase = CampPhase.INVITED, campId = "c"),
            CampView(phase = CampPhase.LEFT, campId = "c"),
            CampView(phase = CampPhase.ENDED, campId = "c"),
            CampView(phase = CampPhase.NONE),
        )
        gone.forEach { view ->
            assertNull("$view", campCopyId(view))
            assertFalse("$view", campCopy(view, copy))
            assertFalse("$view", campPlayNext(view))
        }
        // Play next goes to the Camp on its copy, paused just for itself too; never while joining (still on its own queue) or away on its own music.
        assertEquals(listOf(true, true, false, true, true, false), live.map(::campPlayNext))
        // A controller's moves stay the host's alone.
        assertEquals(listOf(true, true, false, false, false, false), live.map(::campIntents))
        // One rule for every Play next: a member's goes to the Camp only while its copy plays and it may add; none on its
        // copy while it may not (the copy takes no edits, the Camp would refuse it); its own queue playing on takes it.
        val listening = CampView(phase = CampPhase.LISTENING, campId = "c")
        assertEquals(PlayNextTo.CAMP, playNextTo(listening, copy, adds = true))
        assertNull(playNextTo(listening, copy, adds = false))
        assertNull(playNextTo(listening.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED), copy, adds = false))
        assertEquals(PlayNextTo.QUEUE, playNextTo(listening, own, adds = false))
        assertEquals(PlayNextTo.QUEUE, playNextTo(listening.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.OWN), copy, adds = false))
        assertEquals(PlayNextTo.QUEUE, playNextTo(CampView(phase = CampPhase.NONE), copy, adds = false))
        assertEquals("a host on its Timeline, whatever plays", PlayNextTo.CAMP, playNextTo(CampView(phase = CampPhase.HOSTING, campId = "c"), own, adds = true))
        assertEquals("a host on its own queue", PlayNextTo.QUEUE, playNextTo(CampView(phase = CampPhase.HOSTING, campId = "c", ownQueue = true), copy, adds = true))
    }

    @Test
    fun `a member's own edits of its Camp copy after Listen on my own make it a queue of its own, which a Rejoin keeps whole`() = runTest {
        var view = CampView(phase = CampPhase.STEPPED_OUT, campId = "c", away = StepOut.OWN)
        var core: PlayerCore? = null
        fun playing(queue: Queue) = queue.id == core?.book?.value?.currentId
        val made = PlayerCore(Unstored, backgroundScope, wall = { testScheduler.currentTime }, copy = { campCopy(view, it, playing(it)) }, split = { campSplit(view, it, playing(it)) { "Wren's Camp" } })
        core = made
        runCurrent()
        val camp = QueueSource(SourceKind.CAMP, "c", "Wren")
        val songs = (1..4).map { SongRef("/storage/emulated/0/Music/KJB test/Lantern Moss $it.mp3") }
        made.campWrite { it.play(songs.take(2), 0, camp, now = 1) }
        // Not edited, it stays the Camp's copy: a jump, a place, the app's own upkeep (a song gone) make nothing its own.
        made.change { it.place(1, 5_000) }
        made.upkeep { it.forget(setOf(SongRef("/elsewhere/none.mp3").path)) }
        assertEquals(camp, made.book.value.current!!.source)
        // An upkeep that does change its songs (a trashed one) leaves it the Camp's copy too.
        made.trashed(setOf(songs[1].path))
        assertEquals(camp, made.book.value.current!!.source)
        assertEquals(listOf(songs[0]), made.book.value.current!!.items.map { it.song })
        made.campWrite { it.play(songs.take(2), 0, camp, now = 1) }
        // A Play next through edit() (its Undo with it) makes it its own as well.
        val other = made.book.value.currentId!!
        assertTrue(made.edit { book -> book.playNext(listOf(songs[3]), pickedSource(""), now = 1)?.let { it.book to Unit } } != null)
        assertEquals(SourceKind.PICKED, made.book.value.queue(other)!!.source.kind)
        made.campWrite { it.play(songs.take(2), 0, camp, now = 1) }
        val id = made.book.value.currentId!!
        assertTrue(made.switch { book -> book.addTo(id, songs.drop(2))?.let { Switched(it.book, toRecent = false) } })
        val own = made.book.value.queue(id)!!
        assertEquals(songs, own.items.map { it.song })
        assertEquals("picked songs under a key of its own, this phone's own queue", QueueSource(SourceKind.PICKED, "c#$id", "Wren"), own.source)
        assertEquals("the Camp's name kept, not Picked", "Wren's Camp", own.name)
        assertFalse(campCopy(view, own, playing = false))
        // Rejoin: the follower puts the Camp's song on in a new copy, the song after it next; the edited queue keeps all four.
        view = CampView(phase = CampPhase.LISTENING, campId = "c")
        made.campWrite(Move.PICK) { book -> book.playAlong(songs[0], 0, camp, now = 2).let { it.copy(book = it.book.campNext(it.book.currentId!!, songs[1]) { false } ?: it.book) } }
        val book = made.book.value
        assertTrue(book.currentId != id)
        assertEquals(camp, book.current!!.source)
        assertEquals(songs, book.queue(id)!!.items.map { it.song })
        assertTrue(id in book.recent)
        // Never split otherwise: no Listen on my own, the copy stays guarded.
        assertNull(campSplit(view, book.current!!, playing = true) { "" })
        assertNull(campSplit(CampView(phase = CampPhase.STEPPED_OUT, campId = "c", away = StepOut.OWN), book.current!!, playing = false) { "" })
        assertNull(campSplit(CampView(phase = CampPhase.STEPPED_OUT, campId = "c", away = StepOut.PAUSED), book.current!!, playing = true) { "" })
        assertNull(campSplit(CampView(phase = CampPhase.HOSTING, campId = "c", away = StepOut.OWN), book.current!!, playing = true) { "" })
    }

    @Test
    fun `Listen on my own makes Wren's Camp copy their own queue at the tap, named as it showed, so Shuffle works at once, a Rejoin keeps it whole and the next one reads apart`() = runTest {
        // Shuffle, Repeat and Keep this mood stayed dead on the copy till its first edit split it.
        var view = CampView(phase = CampPhase.LISTENING, campId = "c")
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        var core: PlayerCore? = null
        fun playing(queue: Queue) = queue.id == core?.book?.value?.currentId
        val made = PlayerCore(Unstored, backgroundScope, wall = { testScheduler.currentTime }, copy = { campCopy(view, it, playing(it)) }, split = { campSplit(view, it, playing(it)) { queueLabel(context, core?.book?.value ?: QueueBook(), it) } })
        core = made
        runCurrent()
        val camp = QueueSource(SourceKind.CAMP, "c", "Wren")
        val songs = (1..4).map { SongRef("/storage/emulated/0/Music/KJB test/Lantern Moss $it.mp3") }
        made.campWrite { it.play(songs.take(2), 0, camp, now = 1) }
        val id = made.book.value.currentId!!
        val shown = queueLabel(context, made.book.value, made.book.value.current!!)
        assertTrue(shown, shown.startsWith("Wren's Camp · "))
        made.ownCopy()
        assertEquals("still listening: the Camp's copy", camp, made.book.value.current!!.source)
        view = view.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.OWN)
        made.ownCopy()
        val own = made.book.value.queue(id)!!
        assertEquals(QueueSource(SourceKind.PICKED, "c#$id", "Wren"), own.source)
        assertEquals(shown, own.name)
        assertEquals(songs.take(2), own.items.map { it.song })
        assertFalse(onLiveCamp(own, "c"))
        assertTrue(made.change { it.toggleShuffle(kotlin.random.Random(1), liveCamp = "c") })
        assertTrue("shuffled at once", made.book.value.queue(id)!!.unshuffled != null)
        // Rejoin: the follower puts the Camp's song on in a new copy; this one stays whole in Recent.
        view = CampView(phase = CampPhase.LISTENING, campId = "c")
        made.campWrite(Move.PICK) { book -> book.playAlong(songs[0], 0, camp, now = 2).let { it.copy(book = it.book.campNext(it.book.currentId!!, songs[1]) { false } ?: it.book) } }
        val book = made.book.value
        assertTrue(book.currentId != id)
        assertEquals(camp, book.current!!.source)
        assertEquals(songs.take(2).toSet(), book.queue(id)!!.items.map { it.song }.toSet())
        assertEquals(shown, book.queue(id)!!.name)
        assertTrue(id in book.recent)
        // Listen on my own again in the same minute: this copy takes the next number, so Recent tells the two apart.
        view = view.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.OWN)
        made.ownCopy()
        assertEquals("$shown 2", made.book.value.current!!.name)
        assertEquals(shown, made.book.value.queue(id)!!.name)
        // The tap's sheet splits before it moves on; the app names it as the Camp's copy read ("Wren's Camp · 21:30").
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampSheets.kt").readText().replace(Regex("\\s+"), " ")
        assertTrue(sheets.contains("if (camp.stepOut(StepOut.OWN)) { connection.ownCopy() connection.next()"))
        val graph = File("src/main/java/app/lyrify/player/PlayerGraph.kt").readText()
        assertTrue(graph.contains("{ queueLabel(app, core?.book?.value ?: QueueBook(), it) } },"))
    }

    @Test
    fun `the queue bridge and the player hear the same Repeat and the bridge the live Camp on both phones`() {
        // Repeat all in a live Camp: the player plays Repeat off, so the bridge must not keep the queue for a round that never
        // comes. The rule itself: QueueBridgeTest (repeatPlayed).
        val service = File("src/main/java/app/lyrify/player/PlaybackService.kt").readText().replace(Regex("\\s+"), " ")
        assertTrue(service.contains("QueueBridge(engine, repeat = { repeatPlayed(core.book.value.current, core.repeat.value, CampPart.liveCamp.value) },"))
        assertTrue(service.contains("core.repeat, CampPart.liveCamp, ::repeatPlayed) .collect { engine.setRepeat(it); player.changed() }"))
        assertTrue(service.contains("following = { CampPart.following.value }, liveCamp = { CampPart.liveCamp.value }) { engine.setPlayWhenReady(false)"))
        val iphone = File("../shared/src/iosMain/kotlin/app/lyrify/player/PlayerGraph.ios.kt").readText().replace(Regex("\\s+"), " ")
        assertTrue(iphone.contains("following = ::following, liveCamp = { liveCamp.value }) { states.pause()"))
    }

    @Test
    fun `on the live Camp's queue a car's Repeat or Shuffle press changes neither the setting nor the queue`() = runTest {
        // Sense fix round 1 (F1): the session offers neither, as for a book; the Camp's Previous and Next stay.
        val loop = Loop(this)
        loop.core.switch { it.play(loop.songs.map { song -> song.ref }, 0, QueueSource(SourceKind.CAMP, "camp-1", "Auk"), loop.clock()) }
        loop.core.setRepeat(Repeat.ALL)
        loop.engine.setPlayWhenReady(true)
        loop.run(5_000)
        var live: String? = "camp-1"
        val player = LyrifyPlayer(Looper.getMainLooper(), loop.engine, loop.core, { SkipAmounts(10_000, 10_000) }, {}, liveCamp = { live })
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))
        assertFalse(player.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE))
        assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
        player.setRepeatMode(Player.REPEAT_MODE_ONE)
        player.setShuffleModeEnabled(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Repeat.ALL, loop.core.repeat.value)
        assertFalse(loop.core.book.value.current!!.shuffled)
        // Once that Camp is over its queue is like any other.
        live = null
        player.changed()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE))
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
        player.release()
        // The service hands its player the live Camp; the Repeat rule's collect above reads the session again as it changes.
        val service = File("src/main/java/app/lyrify/player/PlaybackService.kt").readText().replace(Regex("\\s+"), " ")
        assertTrue(service.contains("liveCamp = { CampPart.liveCamp.value }"))
    }

    @Test
    fun `only the live Camp's own queue is on the live Camp, and every rule asks that one check`() {
        // Sense fix round 1 (F6): Shuffle, Keep this mood, Repeat as off, the session, the notification and the widget.
        val queue = QueueBook().play(tones(2).map { it.ref }, 0, QueueSource(SourceKind.CAMP, "camp-1", "Auk"), 1).book.current!!
        assertTrue(onLiveCamp(queue, "camp-1"))
        assertFalse(onLiveCamp(queue, "camp-2"))
        assertFalse(onLiveCamp(queue, null))
        assertFalse(onLiveCamp(QueueBook().play(tones(2).map { it.ref }, 0, PLAYLIST, 1).book.current!!, "camp-1"))
        assertFalse(onLiveCamp(null, "camp-1"))
        val copies = (listOf("src/main/java/app/lyrify") + SHARED_SOURCE_ROOTS.map { "$it/app/lyrify" }).flatMap { root -> File(root).walk().filter { it.extension == "kt" } }.sumOf { file -> Regex("""kind == SourceKind\.CAMP &&""").findAll(file.readText()).count() }
        assertEquals(1, copies)
    }

    @Test
    fun `the session's own answer to a pick the Camp took leaves the player where it is, with no seek`() = runTest {
        // A car's pick the Camp took is answered with the songs as they are, no index and no place (tl2b): a seek to the
        // same place would flush the buffers, a gap on the host.
        val loop = Loop(this)
        loop.core.switch { it.play(loop.songs.map { song -> song.ref }, 0, PLAYLIST, loop.clock()) }
        loop.engine.setPlayWhenReady(true)
        loop.run(5_000)
        val player = LyrifyPlayer(Looper.getMainLooper(), loop.engine, loop.core, { SkipAmounts(10_000, 10_000) }, {})
        shadowOf(Looper.getMainLooper()).idle()
        val calls = loop.slots.sumOf { it.calls.size }
        player.setMediaItems(loop.core.book.value.current!!.items.map { MediaItem.Builder().setMediaId("${it.uid}").build() })
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<String>(), loop.slots.flatMap { it.calls }.drop(calls).filter { it.startsWith("seek") })
        player.release()
    }

    @Test
    fun `a controller's remove takes the songs at the indices of the session's state, after a change too`() = runTest {
        val loop = Loop(this)
        loop.core.switch { it.play(loop.songs.map { song -> song.ref }, 0, PLAYLIST, loop.clock()) }
        loop.engine.setPlayWhenReady(true)
        loop.run(5_000)
        val player = LyrifyPlayer(Looper.getMainLooper(), loop.engine, loop.core, { SkipAmounts(10_000, 10_000) }, {}, campEdit = { false })
        shadowOf(Looper.getMainLooper()).idle()
        val items = loop.core.book.value.current!!.items
        loop.core.change { it.removeUids(it.currentId!!, setOf(items[1].uid)) }
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        player.removeMediaItems(1, 9)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(items[0]), loop.core.book.value.current!!.items)
        player.release()
    }

    @Test
    fun `a controller's moves are the Camp's taps only on a host that follows its Timeline, paused just for itself too, never on its own music or its own queue (5_3, 18_14)`() {
        val timeline = CampView(phase = CampPhase.HOSTING, campId = "c")
        assertTrue(campIntents(timeline))
        assertTrue(campIntents(timeline.copy(away = StepOut.PAUSED)))
        assertFalse(campIntents(timeline.copy(away = StepOut.OWN)))
        assertFalse(campIntents(timeline.copy(ownQueue = true)))
        assertFalse(campIntents(timeline.copy(phase = CampPhase.LISTENING)))
    }

    @Test
    fun `a song of another queue tapped on the host waits for its start like a move, held silent, and is first heard at the start (fx3 item 4)`() = runTest {
        // Council round 3 (GPT P2): a queue loaded went at once, unscheduled, so the host heard it first and the members
        // joined it part way through.
        val loop = Loop(this)
        val host = loop.hosting()
        val tap = loop.clock()
        val start = tap + 1_200
        loop.startOf = { Loop.SERVER + start }
        loop.core.switch { it.play(listOf(loop.songs[2].ref, loop.songs[3].ref), 0, ALBUM, loop.clock()) }
        runCurrent()
        assertEquals("the song tapped waits for its start", loop.core.book.value.current!!.items[0].uid, loop.turns.hostMove?.uid)
        loop.heard.clear()
        loop.follow(host, 3_000)
        val first = loop.heard.firstOrNull { it.second == 2 }?.first
        assertNotNull("song 2 heard", first)
        assertTrue("song 2 first heard at its start: $first vs $start", first!! in start - 150..start + 100)
        assertEquals(2, loop.song)
        assertFalse(loop.engine.campHolding)
        assertEquals(1f, loop.engine.campGain)
        assertTrue("from its start: ${loop.positionMs} vs ${loop.clock() - start}", abs(loop.positionMs - (loop.clock() - start)) <= SEEK_OVER_MS)
    }

    @Test
    fun `a song of another queue tapped on the host plays at full volume from its start, as on its members, no fade in left from the tap (fx6 item 3)`() = runTest {
        // Council round 4 (GPT P2, Fable): the tap's change by hand fades the song tapped in on its own player; held, that
        // fade stood still, so it ran at the start and the host came in over 300 ms while its members started at full gain.
        val loop = Loop(this)
        loop.engine.handFadeMs = 300
        val host = loop.hosting()
        val start = loop.clock() + 1_200
        loop.startOf = { Loop.SERVER + start }
        loop.core.switch { it.play(listOf(loop.songs[2].ref, loop.songs[3].ref), 0, ALBUM, loop.clock()) }
        runCurrent()
        loop.volumes.clear()
        loop.follow(host, 3_000)
        val first = loop.volumes.filter { it.first >= start - 150 }.take(5)
        assertTrue("song 2 at full volume from its first notes: $first", first.isNotEmpty() && first.all { it.second == 1f })
    }

    @Test
    fun `a host whose loop wakes past its own move's start is put at the live place first, never behind its members (fx3 item 5)`() = runTest {
        // Council round 3 (GPT P2): let go late (a long task on the main thread over the start), the host played the move
        // from its place then, behind the members, and its next state pulled them back.
        val loop = Loop(this)
        val host = loop.hosting()
        val tap = loop.clock()
        val start = tap + 1_200
        loop.startOf = { Loop.SERVER + start }
        loop.engine.seek(loop.engine.index + 1, 0)
        loop.follow(host, 1_050)
        assertTrue("made and held", loop.engine.campHolding)
        // No turn till 700 ms past the start.
        loop.run(start + 700 - loop.clock())
        loop.follow(host, 2_000)
        assertEquals(1, loop.song)
        assertFalse(loop.engine.campHolding)
        assertTrue("at the live place: ${loop.positionMs} vs ${loop.clock() - start}", abs(loop.positionMs - (loop.clock() - start)) <= 200)
    }

    @Test
    fun `the host's move into a song already buffered is no load and never moves its time to be ready, a cold one does (council round 6, Grok P2)`() = runTest {
        // Grok round 6 (P2): a warm Next, ready in tens of ms, was taken at once as the host's time to be ready.
        val loop = Loop(this)
        val host = loop.hosting()
        loop.slots.forEach { it.warmNextMs = 20 }
        val warm = loop.clock() + 1_500
        loop.startOf = { Loop.SERVER + warm }
        loop.engine.seek(loop.engine.index + 1, 0)
        loop.follow(host, 3_000)
        assertEquals(1, loop.song)
        assertEquals("a warm Next, no load", 600L, loop.follower.leadMs(CampSeek.PREPARE))
        loop.slots.forEach { it.bufferMs = 300 }
        val cold = loop.clock() + 1_500
        loop.startOf = { Loop.SERVER + cold }
        loop.engine.seek(3, 0)
        loop.follow(host, 3_000)
        assertEquals(3, loop.song)
        assertTrue("a cold load is timed: ${loop.follower.leadMs(CampSeek.PREPARE)}", loop.follower.leadMs(CampSeek.PREPARE) in 300L..340L)
        // A quick cold load, under a seek's untimed lead (120 ms) but no read ahead, is a load too (Grok review of fx8, round 2).
        loop.slots.forEach { it.bufferMs = 80 }
        val quick = loop.clock() + 1_500
        loop.startOf = { Loop.SERVER + quick }
        loop.engine.seek(0, 0)
        loop.follow(host, 3_000)
        assertEquals(0, loop.song)
        assertTrue("a quick cold load is timed: ${loop.follower.leadMs(CampSeek.PREPARE)}", loop.follower.leadMs(CampSeek.PREPARE) < 300L)
    }

    @Test
    fun `a host let go late at the live place times its start from its sound, never the seek made with it (council round 5, Grok P3)`() = runTest {
        // Grok round 5 (P3): the turn that lets a late hold go seeks to the live place too; the start's time to its sound
        // was looked for from there, the seek's own move of the place taken as its first sound.
        val loop = Loop(this)
        val host = loop.hosting()
        val start = loop.clock() + 1_200
        loop.startOf = { Loop.SERVER + start }
        loop.engine.seek(loop.engine.index + 1, 0)
        loop.follow(host, 1_050)
        assertTrue("made and held", loop.engine.campHolding)
        loop.run(start + 700 - loop.clock())
        loop.follow(host, 2_000)
        assertFalse(loop.engine.campHolding)
        assertEquals("no start timed from a seek", 120L, loop.follower.leadMs(CampSeek.START))
    }

    @Test
    fun `a host whose loop wakes past its own move's start before the move was made is never heard on the old song, and plays at the live place (fx3 item 5, Grok review)`() = runTest {
        val loop = Loop(this)
        // As PlaybackService sets it in a live Camp: a move by hand while the music plays fades.
        loop.engine.handFadeMs = 300
        val host = loop.hosting()
        val tap = loop.clock()
        val start = tap + 1_200
        loop.startOf = { Loop.SERVER + start }
        loop.engine.seek(loop.engine.index + 1, 0)
        loop.turn(host)
        // No turn from the tap till 700 ms past the start: the move was never made.
        loop.run(start + 700 - loop.clock())
        loop.follow(host, 2_000)
        assertEquals(1, loop.song)
        assertEquals("no second player for a fade by hand: the old song never came back up", 1, loop.slots.size)
        assertTrue("at the live place: ${loop.positionMs} vs ${loop.clock() - start}", abs(loop.positionMs - (loop.clock() - start)) <= 200)
    }

    @Test
    fun `only Resume for everyone, its start stamped, holds the host's paused player for it, never the Camp's first Play (fx3 item 3, Grok review)`() = runTest {
        val loop = Loop(this)
        loop.hosting()
        loop.engine.setPlayWhenReady(false)
        runCurrent()
        val paused = loop.host()
        val view = paused.copy(state = paused.state!!.copy(playing = true))
        var number = 0L
        campResume(loop.engine, loop.turns, view) { ++number }
        assertFalse("the Camp's first Play: no start to hold for", loop.engine.campHolding)
        assertNull(loop.turns.hostMove)
        campResume(loop.engine, loop.turns, view.copy(state = view.state!!.copy(startMs = Loop.SERVER + loop.clock() + 1_000))) { ++number }
        assertTrue("Resume for everyone: held for its start", loop.engine.campHolding)
        assertNotNull(loop.turns.hostMove)
    }

    @Test
    fun `a song added once the host's queue ran out waits silent at its start for the Camp's start, then plays from there (fx4, fx2-F2)`() = runTest {
        addedOnceRanOut(resumeFirst = false)
    }

    @Test
    fun `a song added once the host's queue ran out is held for the Camp's start though the hold came before the player moved to it (fx4, Grok review)`() = runTest {
        // In the service the queue's change reaches the engine after CampPart.playNext's campResume (Grok review): the hold
        // is first taken on the parked song, then the gate takes the move to the added song.
        addedOnceRanOut(resumeFirst = true)
    }

    /**
     * The host's queue parked at its end, a song added as CampPart.playNext plays it: the jump to the song (queue index 2) and
     * campResume on the Camp's timeline that ran out, stamped with its start ([resumeFirst]: campResume before the jump
     * reaches the engine), then Play; heard first at the start, from its start.
     */
    private fun TestScope.addedOnceRanOut(resumeFirst: Boolean) {
        val loop = Loop(this)
        loop.hosting()
        // The queue played out: parked, paused by KJB.
        loop.engine.setPlayWhenReady(false)
        runCurrent()
        val tap = loop.clock()
        val start = tap + 1_000
        // The timeline ran out, stamped with its start again by the add (Camp.add).
        val ranOut = loop.host(loop.state(atMs = tap).copy(song = null, hash = null, next = emptyList(), startMs = Loop.SERVER + start))
        loop.gate(ranOut)
        loop.startOf = { Loop.SERVER + start }
        var number = 10L
        if (resumeFirst) campResume(loop.engine, loop.turns, ranOut) { ++number }
        loop.core.switch { book -> book.current?.let { book.jump(it.id, 2, loop.clock()) } }
        if (!resumeFirst) campResume(loop.engine, loop.turns, ranOut) { ++number }
        loop.engine.setPlayWhenReady(true)
        assertEquals("the move waits for the added song", loop.core.book.value.current!!.items[2].uid, loop.turns.hostMove?.uid)
        assertTrue("held for the start", loop.engine.campHolding)
        loop.heard.clear()
        // Its next state names the song from its start then.
        loop.follow(loop.host(loop.state(song = 2, positionMs = 0, atMs = tap, seq = 2).copy(startMs = Loop.SERVER + start)), 2_500)
        val first = loop.heard.firstOrNull()
        assertNotNull("heard", first)
        assertEquals("the added song", 2, first!!.second)
        assertTrue("first heard at the Camp's start: ${first.first} vs $start", first.first in start - 150..start + 100)
        assertEquals(2, loop.song)
        assertTrue("from its start: ${loop.positionMs} vs ${loop.clock() - start}", abs(loop.positionMs - (loop.clock() - start)) <= 150)
        assertFalse(loop.engine.campHolding)
    }

    @Test
    fun `the phone stays awake while a start holds its player, and may sleep once it plays (fx3 item 7)`() = runTest {
        // Council round 3 (Opus P3-4): held, the player is paused and lets its wake lock go, so with the screen off the
        // phone could sleep through the start.
        val loop = Loop(this)
        val host = loop.hosting()
        val tap = loop.clock()
        loop.startOf = { Loop.SERVER + tap + 1_200 }
        loop.engine.seek(loop.engine.index + 1, 0)
        loop.follow(host, 1_050)
        assertTrue(loop.engine.campHolding)
        assertEquals("awake while held", true, loop.awake.lastOrNull())
        loop.follow(host, 1_000)
        assertFalse(loop.engine.campHolding)
        assertEquals("let sleep once it plays", false, loop.awake.lastOrNull())
    }

    @Test
    fun `a host stays awake while its Camp is live and its player does not play, each turn, and may sleep once it plays (14_9, 16_3, tl2b)`() = runTest {
        val loop = Loop(this)
        val host = loop.hosting()
        assertEquals(false, loop.awake.lastOrNull())
        loop.engine.setPlayWhenReady(false)
        loop.awake.clear()
        loop.follow(host, 120_000)
        assertFalse(loop.engine.isPlaying)
        // A turn at least every CampFollower.STEP_MS, each renewing the lock, well inside its HOLD_AWAKE_MS.
        assertTrue("${loop.awake.size}", loop.awake.size >= 120_000 / CampFollower.STEP_MS && loop.awake.all { it })
        loop.engine.setPlayWhenReady(true)
        loop.follow(host, 1_000)
        assertEquals("let sleep once it plays", false, loop.awake.lastOrNull())
        loop.engine.setPlayWhenReady(false)
        loop.follow(loop.view(away = StepOut.PAUSED), 1_000)
        assertEquals("a member stepped out, paused: no lock", false, loop.awake.lastOrNull())
    }

    @Test
    fun `while a Camp or a TV holds the service in the foreground a cover read late is posted again through Media3's update hook once per cover, which keeps it there (16_2, 14_9, tl2b)`() {
        var cover = Uri.parse("content://app.lyrify/covers/1")
        val player = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState(): State = State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(listOf(MediaItemData.Builder("juniper").setMediaMetadata(MediaMetadata.Builder().setArtworkUri(cover).build()).build()))
                .build()

            fun covered(uri: Uri) {
                cover = uri
                invalidateState()
            }
        }
        val session = MediaSession.Builder(ApplicationProvider.getApplicationContext(), player).setId("tl2b").build()
        val late = mutableListOf<MediaNotification.Provider.Callback>()
        val inner = object : MediaNotification.Provider {
            override fun createNotification(session: MediaSession, mediaButtonPreferences: ImmutableList<CommandButton>, actionFactory: MediaNotification.ActionFactory, onNotificationChangedCallback: MediaNotification.Provider.Callback) =
                MediaNotification(1, Notification()).also { late += onNotificationChangedCallback }

            override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle) = false

            override fun getNotificationChannelInfo() = MediaNotification.Provider.NotificationChannelInfo("kjb", "KJB")
        }
        val actions = object : MediaNotification.ActionFactory {
            override fun createMediaAction(mediaSession: MediaSession, icon: IconCompat, title: CharSequence, command: Int) = error("not used")

            override fun createCustomAction(mediaSession: MediaSession, icon: IconCompat, title: CharSequence, customAction: String, extras: Bundle) = error("not used")

            override fun createCustomActionFromCustomCommandButton(mediaSession: MediaSession, customCommandButton: CommandButton) = error("not used")

            override fun createMediaActionPendingIntent(mediaSession: MediaSession, command: Int): PendingIntent = error("not used")
        }
        var live = true
        var updates = 0
        val posted = mutableListOf<MediaNotification>()
        val notifications = SessionNotifications(inner, { live }) { updates++ }
        fun coverRead() {
            notifications.createNotification(session, ImmutableList.of(), actions) { posted += it }
            late.last().onNotificationChanged(MediaNotification(1, Notification()))
        }
        coverRead()
        assertEquals(1, updates)
        coverRead()
        assertEquals("once per cover", 1, updates)
        player.covered(Uri.parse("content://app.lyrify/covers/2"))
        shadowOf(Looper.getMainLooper()).idle()
        coverRead()
        assertEquals(2, updates)
        assertTrue("never posted by itself", posted.isEmpty())
        assertTrue(notifications.foreground(false))
        live = false
        coverRead()
        assertEquals("with neither, as Media3 posts it", 1, posted.size)
        assertFalse(notifications.foreground(false))
        assertTrue(notifications.foreground(true))
        session.release()
    }

    @Test
    fun `the host's song ending while its own move waits is no stop of its Camp (fx3 item 8, Fable P3-4)`() = runTest {
        // Council round 3: the song's end during the wait was told as the queue's end, and the empty Camp's 15 minutes
        // counted the host as stopped from then on.
        val loop = Loop(this)
        val host = loop.hosting(positionMs = 53_800)
        val tap = loop.clock()
        loop.startOf = { Loop.SERVER + tap + 1_500 }
        loop.engine.seek(loop.engine.index + 1, 0)
        loop.follow(host, 3_000)
        assertEquals(1, loop.song)
        assertTrue(loop.engine.isPlaying)
    }

    @Test
    fun `the song playing taken out of the host's queue moves its player on at once, no move of the host's to wait for (fx3 item 8, Fable P3-3)`() = runTest {
        // Council round 3: the bridge's move off the song leaving was taken as the host's own move, so the next song
        // played at once and started again at the move's start.
        val loop = Loop(this)
        val host = loop.hosting()
        loop.startOf = { Loop.SERVER + loop.clock() + 1_200 }
        val queue = loop.core.book.value.current!!
        loop.core.change { it.removeUids(queue.id, setOf(queue.items[0].uid)) }
        runCurrent()
        assertNull("no move waits", loop.turns.hostMove)
        loop.starts.clear()
        loop.follow(host, 2_000)
        assertEquals(1, loop.song)
        assertTrue(loop.engine.isPlaying)
        assertTrue("never started again: ${loop.starts}", loop.starts.isEmpty())
    }

    @Test
    fun `a host's own move whose song leaves its queue during the wait goes to the song now in its place at the same start, never back to the old song (fx3 item 8, Opus P3-5)`() = runTest {
        // Council round 3: the move was made nowhere, held the old song silent, and let it play again at the start.
        val loop = Loop(this)
        val host = loop.hosting()
        val tap = loop.clock()
        val start = tap + 1_500
        loop.startOf = { Loop.SERVER + start }
        loop.engine.seek(loop.engine.index + 1, 0)
        loop.follow(host, 300)
        val queue = loop.core.book.value.current!!
        loop.core.change { it.removeUids(queue.id, setOf(queue.items[1].uid)) }
        runCurrent()
        loop.heard.clear()
        loop.follow(host, 3_000)
        assertEquals("the song now after the old one", 2, loop.song)
        val first = loop.heard.firstOrNull { it.second == 2 }?.first
        assertNotNull("song 2 heard", first)
        assertTrue("song 2 first heard at the start: $first vs $start", first!! in start - 150..start + 100)
        assertTrue("the old song, fading out over the wait, not heard once song 2 starts", loop.heard.none { (at, song) -> song == 0 && at >= start })
    }

    @Test
    fun `a read of the host's player right after its waiting move's song left the queue names the song after it with the move's number, before any turn (fx5's finding, fx6)`() = runTest {
        // fx5's finding: till the next turn put the song after it in its place, a read named the song playing with no start,
        // and the members went back to it.
        val loop = Loop(this)
        val host = loop.hosting()
        loop.startOf = { Loop.SERVER + loop.clock() + 1_500 }
        loop.engine.seek(loop.engine.index + 1, 0)
        loop.follow(host, 300)
        val move = loop.turns.hostMove!!
        val queue = loop.core.book.value.current!!
        loop.core.change { it.removeUids(queue.id, setOf(queue.items[1].uid)) }
        assertEquals("no turn yet", move, loop.turns.hostMove)
        assertEquals(HostMove(move.number, queue.items[2].uid, 0), loop.turns.waitingIn(loop.core.book.value.current))
        assertEquals("the queue as the move left it", move, loop.turns.waitingIn(queue))
    }

    @Test
    fun `a host's own move whose song leaves its queue goes to the song after that one, never the one after the song playing (council round 4, Grok)`() = runTest {
        // Grok round 4: the move went to the engine's song after the one playing, so a tap two songs on whose song was taken
        // out moved the Camp back to the song right after the old one.
        val loop = Loop(this)
        val host = loop.hosting()
        val start = loop.clock() + 1_500
        loop.startOf = { Loop.SERVER + start }
        loop.engine.seek(2, 0)
        loop.follow(host, 300)
        val queue = loop.core.book.value.current!!
        assertEquals("the tap on song 2 waits", queue.items[2].uid, loop.turns.hostMove?.uid)
        loop.core.change { it.removeUids(queue.id, setOf(queue.items[2].uid)) }
        runCurrent()
        loop.heard.clear()
        loop.follow(host, 3_000)
        assertEquals("the song after the one taken out", 3, loop.song)
        val first = loop.heard.firstOrNull { it.second == 3 }?.first
        assertNotNull("song 3 heard", first)
        assertTrue("song 3 first heard at the start: $first vs $start", first!! in start - 150..start + 100)
        assertTrue("song 1 never heard: ${loop.heard.filter { it.second == 1 }}", loop.heard.none { it.second == 1 })
    }

    @Test
    fun `a host's own move whose song leaves its queue before its player hears of it goes to the song after it there (council round 4, Grok item 7)`() {
        // Grok round 4: the turn ran before the queue's change reached the player: the engine's song after the one playing
        // was still the removed one, so the move was let go and the old song came back.
        val songs = tones(3)
        val queue = QueueBook().play(songs.map { it.ref }, 0, PLAYLIST, 1).book.current!!
        val card = songs[0].let { CardSong(it.title, it.artist, it.album, it.durationMs) }
        val state = Message.CampState("s1", 0, Loop.CAMP, 1, Loop.SERVER, 30_000, true, card, songs[0].path)
        val view = CampView(phase = CampPhase.HOSTING, campId = Loop.CAMP, state = state, ownQueue = true)
        val turns = CampTurns(CampFollower { 0 }, object : CampFiles {
            override suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean = false

            override suspend fun cardAgain(song: SongRef, friendId: String, campId: String): Boolean = false

            override fun uploading(hash: String): Boolean = false

            override fun room(size: Long): Boolean = true

            override fun fetch(file: SongFile, how: CampFetch, keep: suspend () -> Unit) {}

            override fun playable(hash: String): SongRef? = null

            override fun ready(hash: String, fromMs: Long, lengthMs: Long): Boolean = true

            override fun played(hash: String) {}

            override fun ended() {}
        }, { _, _, _, _ -> null }, wanted = true)
        val (a, b, c) = queue.items.map { it.uid }
        val playing = CampPlayerNow(true, PausedBy.USER, false, false, true, false, 30_000, 1f, 60_000, false, queue, a, b, 1f, false, false)
        assertTrue(turns.takes(view, b, 0, playWhenReady = true, left = false) { 1 })
        turns.turn(view, Loop.SERVER, 0, playing, hostStartMs = Loop.SERVER + 1_500)
        // B out of the book's queue; the engine still has it after A.
        val without = queue.copy(items = queue.items.filterNot { it.uid == b })
        turns.turn(view, Loop.SERVER + 100, 0, playing.copy(queue = without), hostStartMs = Loop.SERVER + 1_500)
        assertEquals(HostMove(1, c, 0), turns.hostMove)
    }

    @Test
    fun `a host's own move whose song, the queue's last, leaves its queue is let go, and the song playing comes back up from its fade (council round 4, Grok)`() = runTest {
        val loop = Loop(this)
        val host = loop.hosting()
        val start = loop.clock() + 1_500
        loop.startOf = { Loop.SERVER + start }
        loop.engine.seek(3, 0)
        loop.follow(host, 600)
        assertTrue("fading out: ${loop.engine.campGain}", loop.engine.campGain < 0.9f)
        val queue = loop.core.book.value.current!!
        loop.core.change { it.removeUids(queue.id, setOf(queue.items[3].uid)) }
        runCurrent()
        loop.quiet.clear()
        loop.follow(host, 2_000)
        assertNull("no move waits", loop.turns.hostMove)
        assertEquals("the song playing plays on", 0, loop.song)
        assertTrue(loop.engine.isPlaying)
        assertFalse(loop.engine.campHolding)
        assertEquals(1f, loop.engine.campGain)
        assertTrue("back up over a ramp, never at once", loop.quiet.isNotEmpty())
    }

    @Test
    fun `a host's own move waiting as its queue goes is let go, never held for good (council round 4, Grok review)`() = runTest {
        val loop = Loop(this)
        val host = loop.hosting()
        val start = loop.clock() + 1_500
        loop.startOf = { Loop.SERVER + start }
        loop.engine.seek(2, 0)
        loop.follow(host, 300)
        assertNotNull(loop.turns.hostMove)
        loop.core.change { QueueBook() }
        runCurrent()
        loop.follow(host, 2_000)
        assertNull("no move waits", loop.turns.hostMove)
        assertFalse(loop.engine.campHolding)
    }

    @Test
    fun `a Play while the host's own move waits never takes its place, and none while the player plays (council round 4)`() = runTest {
        // Council round 4 (P3): a member's Play (Resume for everyone on a Camp not paused) or the notification's, while a Next
        // waited, took the song playing at its place as a new move: the Next was gone.
        val loop = Loop(this)
        val host = loop.hosting()
        val start = loop.clock() + 1_200
        loop.startOf = { Loop.SERVER + start }
        loop.engine.seek(loop.engine.index + 1, 0)
        val next = loop.core.book.value.current!!.items[1].uid
        assertEquals(next, loop.turns.hostMove?.uid)
        val stamped = host.copy(state = host.state!!.copy(startMs = Loop.SERVER + loop.clock() + 1_000))
        var number = 10L
        campResume(loop.engine, loop.turns, stamped) { ++number }
        assertEquals("the Next still waits", next, loop.turns.hostMove?.uid)
        loop.follow(host, 3_000)
        assertNull(loop.turns.hostMove)
        assertEquals(1, loop.song)
        // Playing, its state still naming the start just passed: nothing to resume.
        campResume(loop.engine, loop.turns, stamped) { ++number }
        assertNull(loop.turns.hostMove)
        assertFalse(loop.engine.campHolding)
    }

    @Test
    fun `the Camp's music is a song of the library, never a podcast, an audiobook or a song not in it (council round 4, P1)`() {
        val lanternSong = song("Paper Lantern")
        val podcast = song("Harbour Talk 7", podcast = true)
        val book = song("Lantern Keeper 01", book = true)
        val gone = song("Moved Away")
        val songs = listOf(lanternSong, podcast, book, gone)
        val lib = Library.of(songs - gone, Settings())
        val queue = queue(songs)
        assertEquals(lanternSong.path, campMusic(queue, lib, 100)?.path)
        assertNull("a podcast", campMusic(queue, lib, 101))
        assertNull("an audiobook", campMusic(queue, lib, 102))
        assertNull("not in the library", campMusic(queue, lib, 103))
        assertNull("not in the queue", campMusic(queue, lib, 999))
    }

    @Test
    fun `a Camp starts at the music playing, else at the next music after a podcast or a book, and at none with no music (tl2b council 1 Grok P2 D)`() {
        val lanternSong = song("Paper Lantern")
        val podcast = song("Harbour Talk 7", podcast = true)
        val book = song("Lantern Keeper 01", book = true)
        val bell = song("Brass Bell")
        val songs = listOf(podcast, book, lanternSong, bell)
        val lib = Library.of(songs, Settings())
        assertEquals(2, campStart(queue(songs), lib, 0))
        assertEquals(3, campStart(queue(songs), lib, 3))
        assertNull("no music", campStart(queue(listOf(podcast, book)), lib, 0))
    }

    @Test
    fun `a host's End plays on with its Camp's songs after the one its player is on, never again the song it just finished (tl2b council 2 Opus P3-4)`() {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val (lantern, bell, ferry) = listOf(song("Paper Lantern"), song("Brass Bell"), song("Night Ferry")).map { it.ref }
        // Its player ran on into the bell at the lantern's end, a moment before its Camp's line did.
        val ranOn = QueueBook().play(listOf(lantern, bell), 1, camp, now = 1).book
        val ended = ranOn.campEnd(listOf(lantern, bell, ferry), emptySet(), camp, now = 2)
        assertEquals(listOf(lantern, bell, ferry), ended.current!!.items.map { it.song })
        assertEquals(1, ended.current!!.index)
        val inStep = QueueBook().play(listOf(lantern, bell), 0, camp, now = 1).book
        val onLantern = inStep.campEnd(listOf(lantern, bell, ferry), emptySet(), camp, now = 2)
        assertEquals(listOf(lantern, bell, ferry), onLantern.current!!.items.map { it.song })
        assertEquals(0, onLantern.current!!.index)
    }

    @Test
    fun `a song queued twice plays the one the tap counted from the end, the songs before it passed over`() = runTest {
        val songs = listOf(song("Paper Lantern"), song("Gale"), song("Brass Bell"), song("Gale copy"), song("Night Ferry"))
        val hashes = mapOf("Paper Lantern" to "h-lantern", "Gale" to "h-gale", "Brass Bell" to "h-bell", "Gale copy" to "h-gale", "Night Ferry" to "h-ferry")
        assertEquals("the last one, none after it", 103L, picked(songs, hashes, "h-gale", 0))
        assertEquals(101L, picked(songs, hashes, "h-gale", 1))
        assertNull("no third", picked(songs, hashes, "h-gale", 2))
        assertEquals(104L, picked(songs, hashes, "h-ferry", 0))
        assertNull("a song not next", picked(songs, hashes, "h-moss", 0))
    }

    @Test
    fun `a host back from its own Pause goes only onto the Camp's song, never by its queue's offset alone (council round 5, Fable P1)`() {
        val songs = listOf(song("Night Ferry"), song("Brass Bell"), song("Tin Roof"))
        val hashes = mapOf("Night Ferry" to "h-ferry", "Brass Bell" to "h-bell", "Tin Roof" to "h-tin")
        val hashOf = { item: QueueItem -> songs.first { it.ref == item.song }.let { hashes[it.title] } }
        assertEquals("the Camp's song where it was", 0, campRejoinAt(queue(songs), 0, "h-ferry", "h-ferry", hashOf))
        assertEquals("the Camp moved on a song", 1, campRejoinAt(queue(songs), 1, "h-bell", "h-ferry", hashOf))
        assertNull("a song tapped while paused: its own place, the Camp's song not there", campRejoinAt(queue(songs, index = 2), 0, "h-ferry", "h-ferry", hashOf))
        assertNull("past the queue's end", campRejoinAt(queue(songs, index = 2), 1, "h-moss", "h-tin", hashOf))
        assertNull("a song not read yet", campRejoinAt(queue(songs), 0, "h-ferry", "h-ferry") { null })
    }

    @Test
    fun `a host back from its own Pause finds the Camp's song by its hash, after a queue edit or a song change of its own player (council round 6, Opus F1)`() {
        val songs = listOf(song("Night Ferry"), song("Tin Roof"), song("Brass Bell"), song("Paper Lantern"))
        val hashes = mapOf("Night Ferry" to "h-ferry", "Brass Bell" to "h-bell", "Tin Roof" to "h-tin", "Paper Lantern" to "h-lantern")
        val hashOf = { item: QueueItem -> songs.first { it.ref == item.song }.let { hashes[it.title] } }
        // Paused on the ferry, the Camp moved on to the bell, and the host put Tin Roof next: the bell, past it.
        assertEquals("a song put next while paused", 2, campRejoinAt(queue(songs), 1, "h-bell", "h-ferry", hashOf))
        // Its player went on to the bell by itself just before the Pause, the state still the ferry's (or the host's own Next
        // while paused onto it): the bell, there.
        assertEquals("on the Camp's song already", 2, campRejoinAt(queue(songs, index = 2), 1, "h-bell", "h-ferry", hashOf))
        assertNull("another song the host chose while paused leads", campRejoinAt(queue(songs, index = 1), 1, "h-bell", "h-ferry", hashOf))
        assertNull("the Camp's song nowhere in the queue", campRejoinAt(queue(songs), 1, "h-moss", "h-ferry", hashOf))
        // The Camp's song dragged above the paused one while paused (Grok review of fx8, F2): the nearest before it.
        val dragged = listOf(songs[2], songs[0], songs[1], songs[3])
        assertEquals("a song dragged before the one paused on", 0, campRejoinAt(queue(dragged, index = 1), 1, "h-bell", "h-ferry", hashOf))
        assertNull("a song never read", campRejoinAt(queue(songs), 1, "h-bell", "h-ferry") { item -> hashOf(item).takeIf { it != "h-ferry" } })
        // Found within the songs the state named after the one paused on, the Camp's next songs on.
        val long = listOf(song("Night Ferry")) + (1..Messages.CAMP_NEXT_MAX).map { song("Gale $it") } + song("Brass Bell")
        val longOf = { item: QueueItem -> long.first { it.ref == item.song }.title.let { hashes[it] ?: "h-$it" } }
        assertEquals(Messages.CAMP_NEXT_MAX + 1, campRejoinAt(queue(long), 1, "h-bell", "h-ferry", longOf))
        assertNull("past them", campRejoinAt(queue(long), 0, "h-bell", "h-ferry", longOf))
    }

    @Test
    fun `the song playing and those before it are never picked, only the ones after it`() = runTest {
        val songs = listOf(song("Gale"), song("Brass Bell"), song("Gale copy"), song("Night Ferry"))
        val hashes = mapOf("Gale" to "h-gale", "Brass Bell" to "h-bell", "Gale copy" to "h-gale", "Night Ferry" to "h-ferry")
        assertEquals(102L, picked(songs, hashes, "h-gale", 0, index = 1))
        assertNull(picked(songs, hashes, "h-gale", 1, index = 1))
        assertNull("the song playing", picked(songs, hashes, "h-gale", 0, index = 2))
    }

    @Test
    fun `books, podcasts and songs not in the library are not the Camp's, and past its 20 next songs none is picked`() = runTest {
        val book = song("Lantern Keeper 01", book = true)
        val podcast = song("Harbour Talk 7", podcast = true)
        val gone = song("Moved Away")
        val unread = song("Unread")
        val music = List(Messages.CAMP_NEXT_MAX) { song("Song $it") }
        val songs = listOf(song("Paper Lantern"), book, podcast, gone, unread) + music + song("Gale")
        val gales = listOf("Song ${Messages.CAMP_NEXT_MAX - 2}", "Song ${Messages.CAMP_NEXT_MAX - 1}", "Gale", book.title, podcast.title, gone.title)
        val hashes = music.associate { it.title to "h-${it.title}" } + gales.associateWith { "h-gale" } + (unread.title to null)
        // The Camp's next songs are the first 20 music songs of the library after the one playing, Unread's slot among them
        // though its audio cannot be read, as its state names them: the last Gale it knows is the 19th of them.
        val last = 100L + 5 + Messages.CAMP_NEXT_MAX - 2
        assertEquals(last, picked(songs, hashes, "h-gale", 0, library = songs - gone))
        assertNull("the book, the podcast and the song gone are none of them", picked(songs, hashes, "h-gale", 1, library = songs - gone))
        assertEquals(105L, picked(songs, hashes, "h-Song 0", 0, library = songs - gone))
    }
}
