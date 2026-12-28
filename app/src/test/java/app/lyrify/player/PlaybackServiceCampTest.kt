package app.lyrify.player

import android.app.Application
import android.media.AudioTrack
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import app.lyrify.Lyrify
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampLink
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.ClockSample
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.PostAnswer
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.campPlace
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.settings.CampSettings
import app.lyrify.settings.Settings
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayEvents
import app.lyrify.stats.StartedBy
import app.lyrify.suggestions.Bucket
import app.lyrify.suggestions.Reason
import app.lyrify.suggestions.SuggestionsGraph
import app.lyrify.suggestions.Taste
import app.lyrify.suggestions.playValue
import app.lyrify.suggestions.reasonNow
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
import org.junit.Assert.assertNotEquals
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
import java.nio.file.Files
import java.time.Duration
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
    private val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.CAMP_LEVEL)

    /** What the Camp posts, as it is sent, once a test asks for it. */
    private var sent: MutableList<String>? = null

    private lateinit var ferry: Song
    private lateinit var tin: Song
    private lateinit var source: FakeLibrarySource
    private lateinit var camp: Camp
    private lateinit var core: PlayerCore
    private lateinit var service: ServiceController<PlaybackService>
    private val engine get() = service.get().playbackEngine

    /** The player the session shows its controllers. */
    private val controlled get() = (PlaybackService::class.java.getDeclaredField("session").apply { isAccessible = true }.get(service.get()) as MediaSession).player

    @Before
    fun start() {
        ferry = tone("Ferry", 440, id = 1)
        tin = tone("Tin Roof", 330, id = 2)
        source = FakeLibrarySource(SongsRead.Songs(listOf(ferry, tin)))
        val library = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings().let { it.copy(playback = it.playback.copy(skipShortClips = false)) }), scope))
        putBack += { LibraryGraph.putRepository(library) }
        // Autoplay would put a song after a queue's last one.
        runBlocking { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = false)) } }
        putBack += { runBlocking { Lyrify.settings(app).update { it.copy(suggestions = Settings().suggestions) } } }
        camp = HuddleGraph.camp(app)
        val link = Camp::class.java.getDeclaredField("link").apply { isAccessible = true }
        val real = link.get(camp) as CampLink
        val ahead = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        link.set(camp, object : CampLink by real {
            override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer {
                sent?.add(Messages.encode(make("m-${System.nanoTime()}", System.currentTimeMillis())).decodeToString())
                return PostAnswer.POSTED
            }

            override fun hold(): Job = Job()

            override suspend fun huddle(): HuddleState = HuddleState(name = "Wren", self = "s-wren", friends = listOf(kit))

            override suspend fun serverClock(): ClockSample {
                val sent = SystemClock.elapsedRealtimeNanos()
                return ClockSample(sent, sent / 1e6 + ahead, sent + 1_000_000)
            }

            override suspend fun sync(): Boolean = false
        })
        putBack += { link.set(camp, real) }
        allClockReads()
        service = Robolectric.buildService(PlaybackService::class.java).create()
        putBack += { service.destroy() }
        core = PlayerGraph.core(app)
        waitUntil("the queues are read") { core.ready.value }
        plays(ferry, tin, at = 0)
        // Its counters stay: ids given twice would be taken for the queue of the test before.
        putBack += { core.change { QueueBook(nextId = it.nextId, nextUid = it.nextUid) } }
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

    /** [count] more songs on this phone, each a file of its own with the ferry's tone. */
    private fun more(count: Int): List<Song> {
        val songs = (1L..count).map { n ->
            val file = File(folder.root, "Ferry $n.wav")
            Files.createLink(file.toPath(), File(ferry.path).toPath())
            song("Music/Ferry $n.wav", title = "Ferry $n", id = 100 + n, durationMs = ferry.durationMs).copy(ref = SongRef(file.path, 100 + n), sizeBytes = file.length())
        }
        onThePhone(ferry, tin, *songs.toTypedArray())
        return songs
    }

    /** The ids of the songs a controller sees of the long queue playing, which has more before and after them. */
    private fun shownInside(): List<String> {
        val queue = core.book.value.current!!.items.map { "${it.uid}" }
        val shown = List(controlled.mediaItemCount) { controlled.getMediaItemAt(it).mediaId }
        assertTrue("songs before and after the ${shown.size} shown", queue.indexOf(shown.first()) > 0 && queue.indexOf(shown.last()) in 0 until queue.lastIndex)
        return shown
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

    /** The app's one Camp asks for the clock so many times in 10 minutes: each Camp here has them all. */
    private fun allClockReads() {
        val room = Camp::class.java.getDeclaredField("clockRoom").apply { isAccessible = true }.get(camp)!!
        room.javaClass.getDeclaredField("left").apply { isAccessible = true }.setDouble(room, 40.0)
    }

    private fun plays(vararg songs: Song, at: Int) {
        core.change { it.play(songs.map(Song::ref), at, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book }
    }

    /** The library read again, with [songs] alone on the phone. */
    private fun onThePhone(vararg songs: Song) {
        source.result = SongsRead.Songs(songs.toList())
        LibraryGraph.repository(app).refresh()
        waitUntil("the library is read again") { (LibraryGraph.repository(app).state.value as? LibraryState.Ready)?.library?.songs?.map { it.title }?.toSet() == songs.map { it.title }.toSet() }
    }

    /** In Kit's Camp [id], whose song is not on this phone: [songs], this phone's own, play on, the one [at] now; [left] from a Camp of its own. */
    private fun listensOn(id: String, vararg songs: Song, at: Int = songs.lastIndex, left: Boolean = false) {
        plays(*songs, at = at)
        engine.setPlayWhenReady(true)
        waitUntil("the own songs play") { engine.loaded.size == songs.size && playing() == songs[at].path && engine.isPlaying }
        if (left) {
            allClockReads()
            hosts()
            waitUntil("the Camp before is told") { CampPart.liveCamp.value != null }
            // Its queue is seen while it is live, as the library is read again; and no more till a song is taken out.
            onThePhone(ferry.copy(title = "Ferry $id"), tin)
            goOn(500)
            asked("the Camp before is over") { camp.leave() }
            waitUntil("the Camp before lets the player go") { !CampPart.following.value }
        }
        allClockReads()
        val lantern = CardSong("Paper Lantern", "Kit Calloway", null, 201_000)
        val began = System.currentTimeMillis()
        asked("Kit's invite comes") { camp.received(kit, Message.CampSignal("i-$id", began, id, CampSignalType.INVITE, song = lantern, startedAt = began, join = CampJoin.FREE)) }
        assertTrue(asked("joined") { camp.join(id) })
        asked("Kit's state comes") { camp.received(kit, Message.CampState("s-$id", began, id, 1, began, 0, true, lantern, "h-lantern", autoSend = false, members = listOf(CampMember("Wren", CampMemberState.LISTENING, "s-wren")))) }
        waitUntil("the Camp drives the player") { camp.view.value.phase == CampPhase.LISTENING && "h-lantern" in camp.view.value.lookedUp && CampPart.following.value }
        goOn(1_000)
        assertNull("in the Camp: ${story()}", camp.view.value.away)
        assertEquals("their own song plays on: ${story()}", songs[at].path to true, playing() to engine.isPlaying)
        assertEquals("no song but their own", songs.map { it.path }, core.book.value.current!!.items.map { it.song.path })
        assertEquals("the queue of the Camp before", left, core.book.value.current!!.source.kind == SourceKind.CAMP)
    }

    private fun hosts() {
        assertTrue(asked("the Camp starts") { camp.start(listOf("f-kit"), CampSettings()) })
        waitUntil("the Camp drives the player") { camp.view.value.phase == CampPhase.HOSTING && CampPart.following.value }
    }

    @Test
    fun `a suggestion the person placed goes on in their Camp as any song, and its mark is in no message`() {
        plays(ferry, at = 0)
        core.change { book -> book.suggest(book.currentId!!, listOf(book.current!!.items.single().uid to tin.ref), Suggested.SMART_SHUFFLE).let { it.addTo(it.currentId!!, listOf(tin.ref))!!.book } }
        assertTrue(core.book.value.current!!.items.last().placed)
        val messages = Collections.synchronizedList(mutableListOf<String>()).also { sent = it }
        hosts()
        waitUntil("the song is the Camp's next") { camp.view.value.state?.next?.any { it.song.title == tin.title } == true }
        waitUntil("Kit is asked") { messages.isNotEmpty() }
        val state = Messages.encode(camp.view.value.state!!).decodeToString()
        assertTrue(state, tin.title in state)
        assertEquals(emptyList<String>(), (messages + state).filter { "placed" in it || Suggested.SMART_SHUFFLE.name in it })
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

    /**
     * The host's Camp runs out, its last song's own end here first ([ownFirst]) or the Camp's: the other side stands still
     * till then. The host then adds that song again: the plays begun by it.
     */
    private fun runsOut(ownFirst: Boolean): List<PlayEvent.Started> {
        val part = (PlaybackService::class.java.getDeclaredField("parts").apply { isAccessible = true }.get(service.get()) as List<*>).filterIsInstance<CampPart>().single()
        val lateMs = CampPart::class.java.getDeclaredField("lateMs").apply { isAccessible = true }
        val real = lateMs.get(part)
        fun place() = campPlace(camp.view.value.state!!, camp.serverNow()!!)?.takeIf { it.song.title == tin.title }?.positionMs
        fun ahead() = place()?.let { engine.positionMs - it }
        val told = mutableListOf<PlayEvent>()
        val tracker = PlaybackService::class.java.getDeclaredField("tracker").apply { isAccessible = true }.get(service.get())
        PlayTracker::class.java.getDeclaredField("events").apply { isAccessible = true }.let { events ->
            val counter = events.get(tracker) as PlayEvents
            events.set(tracker, PlayEvents { told += it; counter.onEvent(it) })
        }
        hosts()
        waitUntil("set-up: the last song plays, here and in the Camp") { playing() == tin.path && engine.isPlaying && (place() ?: 0) >= 1_000 }
        // Wherever the player is, the follower takes it for the right place: it leaves it there.
        lateMs.set(part, { ahead() ?: 0L })
        val bootMs = Camp::class.java.getDeclaredField("bootMs").apply { isAccessible = true }
        val clock = bootMs.get(camp)
        val letGo = {
            bootMs.set(camp, clock)
            PacedAudioTrack.held = false
        }
        putBack += letGo
        val stands = SystemClock.elapsedRealtime()
        if (ownFirst) bootMs.set(camp, { stands }) else PacedAudioTrack.held = true
        waitUntil("set-up: the end that is let come") { if (ownFirst) engine.playbackState == Player.STATE_ENDED else camp.ranOutAt() }
        assertEquals("set-up: one end alone: ${story()}", ownFirst to !ownFirst, (engine.playbackState == Player.STATE_ENDED) to camp.ranOutAt())
        letGo()
        waitUntil("the Camp ran out") { camp.ranOutAt() }
        lateMs.set(part, real)
        goOn(2_000)
        assertNull("nobody paused: ${story()}", camp.view.value.away)
        assertFalse("silent: ${story()}", engine.isPlaying)
        val play = told.filterIsInstance<PlayEvent.Started>().last { it.song.path == tin.path }
        assertEquals("its play is over: $told", ownFirst, told.any { it is PlayEvent.Ended && it.playId == play.playId })
        told.clear()
        assertTrue(asked("the Camp takes the song") { camp.add(listOf(tin.ref)) })
        goOn(5_000)
        assertEquals("the tin roof is heard: ${story()}", tin.path to true, playing() to engine.isPlaying)
        val started = told.filterIsInstance<PlayEvent.Started>()
        assertEquals("none over yet: $told", 0, told.count { it is PlayEvent.Ended })
        assertTrue("heard as one play: $told", told.any { it is PlayEvent.Position && it.playId == (started.lastOrNull() ?: play).playId && it.playing })
        return started
    }

    /** The plays the player begins from here on, as the log hears them. */
    private fun starts(): List<PlayEvent.Started> {
        val started = mutableListOf<PlayEvent.Started>()
        val tracker = PlaybackService::class.java.getDeclaredField("tracker").apply { isAccessible = true }.get(service.get())
        PlayTracker::class.java.getDeclaredField("events").apply { isAccessible = true }.let { events ->
            val counter = events.get(tracker) as PlayEvents
            events.set(tracker, PlayEvents { event -> (event as? PlayEvent.Started)?.let(started::add); counter.onEvent(event) })
        }
        return started
    }

    /** The last of [started] once it is [song] in a queue of [source], heard to its end on nine days: what one says of the song, and what Why this? says of the nine. */
    private fun nine(started: List<PlayEvent.Started>, song: Song, source: SourceKind): Pair<Double, Reason?> {
        waitUntil("${song.title} plays from $source") { started.lastOrNull()?.let { it.song.path == song.path && it.start?.source == source } == true }
        val start = started.last().start
        assertEquals("as the log keeps it", StartedBy.PICKED, start?.by)
        val now = 1_795_338_000_000 // 22 November 2026
        val plays = List(9) { LoggedPlay(song.ref, now - (12 - it) * 86_400_000L, song.durationMs, true, start, 180, PlayEnded(PlayEnd.FINISHED, song.durationMs)) }
        val library = (LibraryGraph.repository(app).state.value as LibraryState.Ready).library
        val zone = ZoneId.of("Asia/Amman")
        return playValue(plays.first(), song.durationMs) to reasonNow(library.song(song.path)!!, Bucket.FAMILIAR, Taste.of(plays, library, emptyMap(), now, zone), library, zone)
    }

    private fun assertPicked(of: Pair<Double, Reason?>) {
        assertEquals(2.0, of.first, 1e-9)
        assertTrue("${of.second}", (of.second as? Reason.Picked)?.times == 9)
    }

    private fun assertHeard(of: Pair<Double, Reason?>) {
        assertEquals(1.0, of.first, 1e-9)
        assertTrue("${of.second}", (of.second as? Reason.Played)?.times == 9)
    }

    @Test
    fun `a tap outside the Camp's queue is a pick, in a friend's list and on this phone's own`() {
        val started = starts()
        core.switch { it.play(listOf(ferry.ref, tin.ref), 1, QueueSource(SourceKind.SONGS, "songs", ""), core.now()) }
        assertPicked(nine(started, tin, SourceKind.SONGS))
        core.switch { it.playAlong(ferry.ref, 0, QueueSource(SourceKind.HUDDLE, "friend:f-kit", "Kit"), core.now()) }
        assertPicked(nine(started, ferry, SourceKind.HUDDLE))
    }

    @Test
    fun `a host's own tap in the Camp's queue counts as a song heard`() {
        plays(ferry, tin, at = 0)
        waitUntil("the ferry plays") { engine.loaded.size == 2 && playing() == ferry.path && engine.isPlaying }
        val started = starts()
        hosts()
        val row = camp.queue().single { (entry) -> entry.card.title == tin.title }.first
        assertTrue(asked("the tap goes") { camp.pick(row.id) })
        assertHeard(nine(started, tin, SourceKind.CAMP))
    }

    @Test
    fun `the songs a phone puts on by following a friend's Camp count as heard`() {
        hosts()
        asked("the Camp's next song") { camp.control(CampAction.NEXT) }
        waitUntil("the tin roof is the Camp's song") { camp.view.value.state?.song?.title == tin.title }
        val (card, hash) = camp.view.value.state!!.let { it.song to it.hash }
        asked("the own Camp is over") { camp.leave() }
        waitUntil("it lets the player go") { !CampPart.following.value }
        plays(ferry, at = 0)
        engine.setPlayWhenReady(true)
        waitUntil("the ferry plays") { engine.loaded.size == 1 && playing() == ferry.path && engine.isPlaying }
        val started = starts()
        allClockReads()
        val began = System.currentTimeMillis()
        asked("Kit's invite comes") { camp.received(kit, Message.CampSignal("i-follow", began, "c-follow", CampSignalType.INVITE, song = card, startedAt = began, join = CampJoin.FREE)) }
        assertTrue(asked("joined") { camp.join("c-follow") })
        asked("Kit's state comes") { camp.received(kit, Message.CampState("s-follow", began, "c-follow", 1, began, 0, true, card, hash, autoSend = false, members = listOf(CampMember("Wren", CampMemberState.LISTENING, "s-wren")))) }
        assertHeard(nine(started, tin, SourceKind.CAMP))
        assertEquals(CampPhase.LISTENING, camp.view.value.phase)
    }

    @Test
    fun `a Camp's last song that ended here is one new play when its host adds it again`() {
        assertEquals(listOf(tin.path), runsOut(ownFirst = true).map { it.song.path })
    }

    @Test
    fun `a Camp's last song cut before its end is the same play when its host adds it again`() {
        assertEquals(emptyList<PlayEvent>(), runsOut(ownFirst = false))
    }

    /** The person [takes] the song playing, the one [at] of their own [songs], the last [of] these, out: silent here and paused, till their Play. */
    private fun takenOut(songs: Int, way: String, left: Boolean = false, of: List<Song> = listOf(ferry, tin), at: Int = songs - 1, takes: () -> Unit) {
        val what = "$way, of $songs"
        listensOn("camp-$way-$songs", *of.takeLast(songs).toTypedArray(), at = at, left = left)
        takes()
        // In the same call: the follower has its turn only after it, and would put other music on.
        assertFalse("$what, stopped before the follower's turn: ${story()}", engine.playWhenReady)
        goOn(2_000)
        assertFalse("$what, silent: ${story()}", engine.playWhenReady)
        assertEquals("$what, paused here: ${story()}", StepOut.PAUSED, camp.view.value.away)
        engine.setPlayWhenReady(true)
        waitUntil("$what, their Play brings them back") { camp.view.value.away == null && engine.isPlaying }
        asked("the Camp is over") { camp.leave() }
        waitUntil("the Camp lets the player go") { !CampPart.following.value }
    }

    /** Each way the person takes the song playing out. */
    private val ways = listOf<Pair<String, () -> Unit>>(
        "removed" to { core.book.value.current!!.let { queue -> PlayerGraph.connection(app).remove(queue.id, queue.current!!.uid) } },
        "trashed" to { core.trashed(setOf(tin.path)) },
        "by a controller" to { controlled.run { removeMediaItem(currentMediaItemIndex) } },
    )

    @Test
    fun `the person's own last song taken out while they listen stops this phone till their Play`() {
        for (songs in listOf(1, 2)) for ((way, takes) in ways) takenOut(songs, way, takes = takes)
    }

    @Test
    fun `the person's only song left from a Camp before and taken out in another stops this phone till their Play`() {
        for ((way, takes) in ways) takenOut(1, way, left = true, takes = takes)
    }

    /** Repeat all, the tin roof playing: the ferry stays in the queue and leaves the phone, and the person takes the tin roof out. */
    private fun lastHereTakenOut() {
        core.setRepeat(Repeat.ALL)
        putBack += { core.setRepeat(Repeat.OFF) }
        onThePhone(tin)
        waitUntil("the ferry left the player") { engine.loaded.size == 1 && playing() == tin.path }
        ways.first().second()
    }

    @Test
    fun `under Repeat all their last song on this phone taken out in a Camp stops it till their Play`() {
        takenOut(2, "the last one here", takes = ::lastHereTakenOut)
    }

    @Test
    fun `under Repeat all the last song on this phone taken out stops the player and one back on the phone waits for a Play`() {
        plays(ferry, tin, at = 1)
        waitUntil("the tin roof plays") { playing() == tin.path && engine.isPlaying }
        lastHereTakenOut()
        assertFalse("stopped: ${story()}", engine.playWhenReady)
        onThePhone(ferry, tin)
        waitUntil("the ferry is back") { playing() == ferry.path }
        goOn(2_000)
        assertFalse("silent: ${story()}", engine.playWhenReady)
        engine.setPlayWhenReady(true)
        waitUntil("their Play plays it") { playing() == ferry.path && engine.isPlaying }
    }

    @Test
    fun `a long queue of their own cleared outside KJB goes whole, past the 200 songs shown, and stops this phone till their Play`() {
        takenOut(400, "cleared", of = more(400), at = 200) {
            shownInside()
            controlled.clearMediaItems()
            assertNull("songs left", core.book.value.current)
        }
    }

    @Test
    fun `every song shown from the one playing on taken out of a long queue of their own is no Pause, the song after them plays`() {
        listensOn("camp-shown-end", *more(400).toTypedArray(), at = 200)
        // Till then a controller may have the songs shown before.
        goOn(2_000)
        val shown = shownInside()
        val queue = core.book.value.current!!.items
        val after = queue[queue.indexOfFirst { "${it.uid}" == shown.last() } + 1].song.path
        val here = controlled.currentMediaItemIndex
        controlled.removeMediaItems(here, shown.size)
        goOn(1_000)
        assertEquals("songs left", 400 - (shown.size - here), core.book.value.current!!.items.size)
        assertEquals("the song after them: ${story()}", after to true, playing() to engine.isPlaying)
        assertNull("no Pause of theirs: ${story()}", camp.view.value.away)
    }

    @Test
    fun `other songs shown of a long queue of their own round the same song are no Pause, and a pick or a remove among those before does nothing`() {
        listensOn("camp-shown-anew", *more(249).toTypedArray(), tin)
        goOn(2_000)
        val first = controlled.getMediaItemAt(0).mediaId
        core.change { it.removeUids(it.currentId!!, setOf(first.toLong())) }
        goOn(100)
        assertNotEquals("the first song shown", first, controlled.getMediaItemAt(0).mediaId)
        controlled.run { seekTo(currentMediaItemIndex - 1, 0) }
        controlled.run { removeMediaItem(currentMediaItemIndex) }
        // By the phone's clock, which is behind the real one after a slow turn of the main thread.
        val since = SystemClock.elapsedRealtime()
        waitUntil("the songs shown are no longer new") { SystemClock.elapsedRealtime() - since >= 2_000 }
        assertEquals("songs left", 249, core.book.value.current!!.items.size)
        assertEquals("the same song plays on: ${story()}", tin.path to true, playing() to engine.isPlaying)
        assertNull("no Pause of theirs: ${story()}", camp.view.value.away)

        controlled.run { removeMediaItem(currentMediaItemIndex) }
        assertFalse("taken out, stopped before the follower's turn: ${story()}", engine.playWhenReady)
        goOn(1_000)
        assertEquals("paused here: ${story()}", StepOut.PAUSED, camp.view.value.away)
    }

    @Test
    fun `the live Camp's own queue past the 200 songs shown plays on, and can't be cleared outside KJB`() {
        val earlier = more(250)
        listensOn("camp-long", tin)
        controlled.removeMediaItem(0)
        waitUntil("paused here") { camp.view.value.away == StepOut.PAUSED }
        engine.setPlayWhenReady(true)
        waitUntil("other music plays in the Camp's queue") { onLiveCamp(core.book.value.current, CampPart.liveCamp.value) && engine.isPlaying }
        val song = playing()
        // As after hours of it: the songs it played before the one playing.
        core.campWrite { book ->
            val before = earlier.filter { it.path != song }.mapIndexed { i, one -> QueueItem(book.nextUid + i, one.ref) }
            Switched(book.copy(queues = book.queues.map { if (it.id == book.currentId) it.copy(items = before + it.items, index = it.index + before.size) else it }, nextUid = book.nextUid + before.size), toRecent = false)
        }
        goOn(1_000)
        val songs = core.book.value.current!!.items
        assertTrue("songs in it: ${songs.size}", songs.size >= 250)
        for (what in listOf("longer", "cleared")) {
            if (what == "cleared") controlled.clearMediaItems()
            goOn(1_000)
            assertEquals("$what, songs left", songs.size, core.book.value.current?.items.orEmpty().size)
            assertEquals("$what, songs shown", 200, controlled.mediaItemCount)
            assertEquals("$what, the same song plays on: ${story()}", song to true, playing() to engine.isPlaying)
            assertNull("$what, no Pause of theirs: ${story()}", camp.view.value.away)
        }
    }

    @Test
    fun `an Undo of the person's own last song taken out puts it back and starts nothing`() {
        listensOn("camp-undo", ferry, tin)
        val undo = core.book.value.current!!.let { queue -> PlayerGraph.connection(app).remove(queue.id, queue.current!!.uid) }
        waitUntil("paused here") { camp.view.value.away == StepOut.PAUSED }
        undo!!.undo()
        goOn(2_000)
        assertTrue("back in the queue: ${story()}", core.book.value.current!!.items.any { it.song.path == tin.path })
        assertFalse("silent: ${story()}", engine.playWhenReady)
        assertEquals("paused here: ${story()}", StepOut.PAUSED, camp.view.value.away)
    }

    @Test
    fun `the file of the person's own last song gone from the phone is no Pause of theirs`() {
        listensOn("camp-gone", tin)
        source.result = SongsRead.Songs(listOf(ferry))
        source.stampNow = "v1:2"
        LibraryGraph.repository(app).refresh()
        waitUntil("the player has it no more") { playing() != tin.path }
        goOn(1_000)
        assertNull("no Pause of theirs: ${story()}", camp.view.value.away)
        assertEquals("other music plays for the Camp's song: ${story()}", ferry.path to true, playing() to engine.isPlaying)
    }

    @Test
    fun `a queue left on its last song gets no songs of Autoplay's as it first plays while a friend's Camp is being joined`() {
        source.result = SongsRead.Songs(listOf(ferry, tin) + List(30) { n -> song("Music/Wide $n.mp3", artist = "Wide $n") })
        plays(ferry, tin, at = 1)
        service.destroy()
        // KJB started anew: its queue is there before the library is.
        val read = CountDownLatch(1)
        val late = object : LibrarySource by source {
            override fun read(): SongsRead {
                read.await(60, TimeUnit.SECONDS)
                return source.read()
            }
        }
        LibraryGraph.putRepository(LibraryRepository(late, flowOf(Settings().let { it.copy(playback = it.playback.copy(skipShortClips = false)) }), scope))
        SuggestionsGraph::class.java.getDeclaredField("suggestions").apply { isAccessible = true }.set(SuggestionsGraph, null)
        runBlocking { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = true)) } }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        goOn(500)
        read.countDown()
        waitUntil("the player has the queue") { engine.loaded.size == 2 }
        allClockReads()
        val began = System.currentTimeMillis()
        asked("Kit's invite comes") { camp.received(kit, Message.CampSignal("i-first", began, "camp-first", CampSignalType.INVITE, song = CardSong("Paper Lantern", "Kit Calloway", null, 201_000), startedAt = began, join = CampJoin.FREE)) }
        assertTrue(asked("joining") { camp.join("camp-first") })
        waitUntil("the Camp is live") { CampPart.liveCamp.value != null }
        // Kit's phone has not answered yet: the own queue is still on.
        engine.setPlayWhenReady(true)
        waitUntil("the own song plays") { playing() == tin.path && engine.isPlaying }
        goOn(3_000)
        assertEquals("still joining: ${story()}", CampPhase.JOINING, camp.view.value.phase)
        assertEquals(listOf(ferry.path, tin.path), core.book.value.current!!.items.map { it.song.path })
        asked("the Camp is left") { camp.leave() }
        plays(ferry, tin, at = 1)
        waitUntil("Autoplay's songs, out of the Camp") { core.book.value.current!!.items.size > 2 }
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
        if (held) tookAt = now
        // A pause gives no time back.
        val room = (now - tookAt).coerceAtMost(100).toInt() * 44_100 / 1_000 * 2
        if (room == 0) return 0
        tookAt = now
        return super.native_write_native_bytes(audioData, positionInBytes, minOf(sizeInBytes, room), audioFormat, isBlocking)
    }

    companion object {
        /** No track takes a byte: the song playing stands where it is. */
        @Volatile
        var held = false
    }
}
