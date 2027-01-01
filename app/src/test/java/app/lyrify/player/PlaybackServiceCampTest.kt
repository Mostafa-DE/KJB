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
import app.lyrify.huddle.CampPlayer
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.CampSong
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
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import app.lyrify.suggestions.Bucket
import app.lyrify.suggestions.Reason
import app.lyrify.suggestions.SuggestionsGraph
import app.lyrify.suggestions.Taste
import app.lyrify.suggestions.playValue
import app.lyrify.suggestions.reasonNow
import kotlinx.coroutines.CompletableDeferred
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

    /** What holds the Camp up once it is over, before it hands its songs to the player. */
    private var held: CompletableDeferred<Unit>? = null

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

            override suspend fun huddle(): HuddleState {
                if (camp.view.value.phase == CampPhase.ENDED) held?.await()
                return HuddleState(name = "Wren", self = "s-wren", friends = listOf(kit))
            }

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

    /** [seconds] of a tone of [hertz] as a song's file. */
    private fun tone(title: String, hertz: Int, id: Long, seconds: Int = SECONDS): Song {
        val frames = RATE * seconds
        val bytes = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + frames * 2).put("WAVE".toByteArray())
        bytes.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
        bytes.put("data".toByteArray()).putInt(frames * 2)
        repeat(frames) { i -> bytes.putShort((sin(2 * Math.PI * hertz * i / RATE) * 8_000).toInt().toShort()) }
        val file = File(folder.root, "$title.wav").apply { writeBytes(bytes.array()) }
        return song("Music/$title.wav", title = title, id = id, durationMs = seconds * 1_000L).copy(ref = SongRef(file.path, id), sizeBytes = file.length())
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

    private fun campPart() = (PlaybackService::class.java.getDeclaredField("parts").apply { isAccessible = true }.get(service.get()) as List<*>).filterIsInstance<CampPart>().single()

    /** [song] as Kit's phone, which has the same file, names it. */
    private fun named(song: Song): CampSong = asked("${song.title} read") { campPart().campSong(song.ref)!! }.copy(favourite = false)

    private fun hosts(settings: CampSettings = CampSettings()) {
        assertTrue(asked("the Camp starts") { camp.start(listOf("f-kit"), settings) })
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
        val part = campPart()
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

    /** How the log hears the play of [song] begin, the last of [started] once it plays. */
    private fun began(started: List<PlayEvent.Started>, song: SongRef): PlayStart {
        waitUntil("${song.path} plays") { started.lastOrNull()?.song?.path == song.path }
        return started.last().start!!
    }

    /** Autoplay on, its suggestions over this test's library, and the service, which was destroyed, made anew. */
    private fun autoplays() {
        val field = SuggestionsGraph::class.java.getDeclaredField("suggestions").apply { isAccessible = true }
        val suggestions = field.get(SuggestionsGraph)
        putBack += { field.set(SuggestionsGraph, suggestions) }
        field.set(SuggestionsGraph, null)
        runBlocking { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = true)) } }
        service = Robolectric.buildService(PlaybackService::class.java).create()
    }

    /** The queue's last song plays, and Autoplay's first after it: how the log hears that one begin. */
    private fun autoplayed(last: SongRef): PlayStart {
        service.destroy()
        autoplays()
        val started = starts()
        core.switch { it.jump(it.currentId!!, it.current!!.items.indexOfFirst { item -> item.song.path == last.path }, core.now()) }
        engine.setPlayWhenReady(true)
        waitUntil("Autoplay's songs") { core.book.value.current!!.items.any { it.suggested == Suggested.AUTOPLAY } }
        val song = core.book.value.current!!.items.first { it.suggested == Suggested.AUTOPLAY }.song
        core.switch(Move.NEXT) { it.jump(it.currentId!!, it.current!!.items.indexOfFirst { item -> item.song.path == song.path }, core.now()) }
        return began(started, song)
    }

    private fun assertPicked(worth: Double, of: Pair<Double, Reason?>) {
        assertEquals(worth, of.first, 1e-9)
        assertTrue("${of.second}", (of.second as? Reason.Picked)?.times == 9)
    }

    @Test
    fun `a tap outside the Camp's queue is a pick, one in a friend's list says less than one on this phone's own`() {
        val started = starts()
        core.switch { it.play(listOf(ferry.ref, tin.ref), 1, QueueSource(SourceKind.SONGS, "songs", ""), core.now()) }
        assertPicked(2.0, nine(started, tin, SourceKind.SONGS))
        core.switch { it.playAlong(ferry.ref, 0, QueueSource(SourceKind.HUDDLE, "friend:f-kit", "Kit"), core.now()) }
        assertPicked(0.25, nine(started, ferry, SourceKind.HUDDLE))
    }

    @Test
    fun `a host's own tap in the Camp's queue says nothing of what they like`() {
        plays(ferry, tin, at = 0)
        waitUntil("the ferry plays") { engine.loaded.size == 2 && playing() == ferry.path && engine.isPlaying }
        val started = starts()
        hosts()
        val row = camp.queue().single { (entry) -> entry.card.title == tin.title }.first
        assertTrue(asked("the tap goes") { camp.pick(row.id) })
        assertEquals(0.0 to null, nine(started, tin, SourceKind.CAMP))
    }

    @Test
    fun `once their Camp is over its host's songs in its queue are their own, by a tap, by Play next and by Autoplay`() {
        val (next, tapped) = more(30)
        val started = starts()
        hosts()
        val row = camp.queue().single { (entry) -> entry.card.title == tin.title }.first
        assertTrue(asked("the tap goes") { camp.pick(row.id) })
        assertEquals("while it is live", SourceKind.CAMP, began(started, tin.ref).source)
        asked("the Camp is over") { camp.end() }
        waitUntil("it lets the player go") { !CampPart.following.value }
        val queue = core.book.value.current!!
        assertEquals("set-up: its queue plays on", SourceKind.CAMP, queue.source.kind)
        core.change { it.addTo(queue.id, listOf(tapped.ref))!!.book.playNext(listOf(next.ref), queue.source, core.now())!!.book }
        controlled.seekToNext()
        assertEquals("Play next", StartedBy.PICKED to SourceKind.PICKED, began(started, next.ref).run { by to source })
        core.switch { it.jump(queue.id, it.current!!.items.indexOfFirst { item -> item.song.path == tapped.path }, core.now()) }
        assertEquals("a tap", SourceKind.PICKED, began(started, tapped.ref).source)
        // Heard so it is a song they like.
        assertPicked(2.0, nine(started, tapped, SourceKind.PICKED))
        assertEquals("Autoplay", StartedBy.SUGGESTED to SourceKind.PICKED, autoplayed(tapped.ref).run { by to source })
    }

    /** How the log hears [song] begin, the last of [started] once it plays, and what one such play heard to its end says of it. */
    private fun heard(started: List<PlayEvent.Started>, song: Song): Triple<StartedBy, SourceKind?, Double> {
        val start = began(started, song.ref)
        return Triple(start.by, start.source, playValue(LoggedPlay(song.ref, 0, song.durationMs, true, start, 180, PlayEnded(PlayEnd.FINISHED, song.durationMs)), song.durationMs))
    }

    /** The song playing is near its end, and the next one comes on by itself. */
    private fun runsOn() {
        waitUntil("its length is known") { engine.durationMs > 1_500 }
        engine.seek(engine.index, engine.durationMs - 1_500)
    }

    private val own by lazy { tone("Copper Moon", 550, id = 3, LONG) }
    private val last by lazy { tone("Reed Song", 660, id = 4, LONG) }
    private val auto by lazy { tone("Glass Steps", 770, id = 5, LONG) }
    private val kits by lazy { tone("Brass Bell", 880, id = 6, LONG) }

    /** The phone anew with Autoplay on and [more] songs, all of them long: none ends before a test has it end. */
    private fun longSongs(vararg more: Song) {
        service.destroy()
        ferry = tone("Ferry", 440, id = 1, LONG)
        tin = tone("Tin Roof", 330, id = 2, LONG)
        onThePhone(ferry, tin, *more)
        autoplays()
    }

    /** Wren hosts, the tin roof plays, and after it come Kit's Brass Bell, Wren's own Copper Moon and Reed Song, and Autoplay's Glass Steps. */
    private fun hostsWithKitsAndAutoplays() {
        longSongs(own, last)
        plays(ferry, tin, own, last, at = 0)
        engine.setPlayWhenReady(true)
        waitUntil("the ferry plays") { engine.loaded.size == 4 && playing() == ferry.path && engine.isPlaying }
        hosts(CampSettings(membersAdd = true))
        val id = camp.view.value.campId!!
        asked("Kit joins") { camp.received(kit, Message.CampSignal("m-join", 1, id, CampSignalType.JOIN)) }
        // Only now is there a song for Autoplay: with fewer than three to come it is the Camp's last.
        onThePhone(ferry, tin, own, last, auto)
        asked("the Camp's next song") { camp.control(CampAction.NEXT) }
        waitUntil("Autoplay's song is the Camp's") { coming() == listOf(own, last, auto).map { it.title } }
        onThePhone(ferry, tin, own, last, auto, kits)
        val bell = named(kits)
        asked("Kit adds a song") { camp.received(kit, Message.CampSignal("m-add", 2, id, CampSignalType.ADD, songs = listOf(bell))) }
        waitUntil("Kit's song is the Camp's next") { coming() == listOf(kits, own, last, auto).map { it.title } }
        waitUntil("the tin roof plays, Kit's after it") { playing() == tin.path && engine.isPlaying && core.book.value.current!!.items.last().song.path == kits.path }
    }

    private fun coming(): List<String> = camp.queue().map { (entry) -> entry.card.title }.dropWhile { it != tin.title }.drop(1)

    /** The queue playing holds the Camp's songs after the tin roof as they stood in the Camp, once it is over. */
    private fun playsOnWithThem() {
        waitUntil("the Camp lets the player go") { !CampPart.following.value }
        waitUntil("the songs to come are here") { core.book.value.current!!.items.size == 6 }
        assertEquals("as they stood", listOf(ferry, tin, kits, own, last, auto).map { it.path }, core.book.value.current!!.items.map { it.song.path })
        assertEquals("the tin roof plays on", tin.path, playing())
    }

    private val camps = SourceKind.CAMP to 0.0
    private val listed = SourceKind.PICKED to 1.0
    private val chosen = SourceKind.PICKED to 2.0

    private infix fun StartedBy.of(kind: Pair<SourceKind, Double>) = Triple(this, kind.first, kind.second)

    @Test
    fun `the songs a host's Camp still had play on once it is over, a friend's and Autoplay's as others' choice, the host's own as a list in order`() {
        hostsWithKitsAndAutoplays()
        val started = starts()
        asked("the Camp is over") { camp.end() }
        playsOnWithThem()
        val heard = listOf(kits, own, last, auto).map { song ->
            runsOn()
            song.title to heard(started, song)
        }
        assertEquals("ran on", listOf(kits to camps, own to listed, last to listed, auto to camps).map { (song, kind) -> song.title to (StartedBy.AUTO of kind) }, heard)
        controlled.seekToPreviousMediaItem()
        assertEquals("Back to an own one", StartedBy.BACK of listed, heard(started, last))
        // Tapped now, a friend's is what this person likes.
        core.switch { it.jump(it.currentId!!, 2, core.now()) }
        assertEquals("a tap", StartedBy.PICKED of chosen, heard(started, kits))
    }

    @Test
    fun `the songs of a Camp that is over keep whose they are through a second Camp its host starts from them`() {
        hostsWithKitsAndAutoplays()
        asked("the Camp is over") { camp.end() }
        playsOnWithThem()
        allClockReads()
        hosts()
        waitUntil("the second Camp has them") { core.book.value.current!!.run { source.key == camp.view.value.campId && items.map { it.song.path } == listOf(tin.path, kits.path) } }
        asked("the second Camp is over") { camp.end() }
        waitUntil("the songs to come are here") { !CampPart.following.value && core.book.value.current!!.items.map { it.song.path } == listOf(tin, kits, own, last, auto).map { it.path } }
        val started = starts()
        val heard = listOf(kits, own, last, auto).map { song ->
            runsOn()
            song.title to heard(started, song)
        }
        assertEquals(listOf(kits to camps, own to listed, last to listed, auto to camps).map { (song, kind) -> song.title to (StartedBy.AUTO of kind) }, heard)
    }

    /** Wren hosts as the first of Autoplay's three songs plays, the one at [place] of them added by Wren too, and the Camp is over: the three play on. */
    private fun hostedOnSuggestions(place: Int): List<Song> {
        longSongs(own, last)
        plays(ferry, at = 0)
        engine.setPlayWhenReady(true)
        waitUntil("Autoplay's songs") { core.book.value.current!!.items.count { it.suggested == Suggested.AUTOPLAY } == 3 }
        val songs = core.book.value.current!!.items.drop(1).map { item -> listOf(tin, own, last).single { it.path == item.song.path } }
        PlayerGraph.connection(app).addToQueue(listOf(songs[place].ref))
        controlled.seekToNextMediaItem()
        waitUntil("the first suggestion plays") { playing() == songs[0].path && engine.isPlaying }
        hosts()
        waitUntil("the second is the Camp's next") { core.book.value.current!!.run { source.kind == SourceKind.CAMP && items.map { it.song.path } == songs.take(2).map { it.path } } }
        asked("the Camp is over") { camp.end() }
        waitUntil("the songs to come are here") { !CampPart.following.value && core.book.value.current!!.items.size == 3 }
        return songs
    }

    @Test
    fun `the suggestions a Camp began with are no choice of its host's once it is over, but for one they added themselves`() {
        val (first, suggested, added) = hostedOnSuggestions(place = 2)
        val started = starts()
        runsOn()
        assertEquals("a suggestion", StartedBy.AUTO of camps, heard(started, suggested))
        runsOn()
        assertEquals("one they added", StartedBy.AUTO of listed, heard(started, added))
        for ((what, song) in listOf("a suggestion" to suggested, "the one that played as the Camp started" to first)) {
            controlled.seekToPreviousMediaItem()
            assertEquals("Back to $what", StartedBy.BACK of camps, heard(started, song))
        }
    }

    @Test
    fun `the suggestion that plays as a Camp starts is its host's own once it is over when they had added it themselves`() {
        val (added, suggested) = hostedOnSuggestions(place = 0)
        val started = starts()
        runsOn()
        assertEquals("a suggestion", StartedBy.AUTO of camps, heard(started, suggested))
        controlled.seekToPreviousMediaItem()
        assertEquals("Back to the one they added", StartedBy.BACK of listed, heard(started, added))
    }

    @Test
    fun `Autoplay gives a Camp songs it did not have yet, a friend's that played in it known as the host's own are`() {
        hostsWithKitsAndAutoplays()
        val fresh = tone("Long Field", 990, id = 7, LONG)
        onThePhone(ferry, tin, own, last, auto, kits, fresh)
        val told = Collections.synchronizedList(mutableListOf<List<SongRef>>())
        val player = campPart()
        camp.attach(object : CampPlayer by player {
            override suspend fun autoplay(songs: List<SongRef>) = player.autoplay(songs.also { told += it })
        })
        for (song in listOf(kits, own)) {
            asked("the Camp's next song") { camp.control(CampAction.NEXT) }
            waitUntil("${song.title} plays") { playing() == song.path && engine.isPlaying }
        }
        val fed = { camp.lines.value!!.entries.filter { it.fed }.map { it.card.title } }
        waitUntil("Autoplay gave more") { fed().size > 1 }
        assertTrue("told of Kit's song", kits.path in told.last().map { it.path })
        assertEquals("Autoplay's", setOf(auto.title, fresh.title), fed().toSet())
    }

    /** The Camp ends, its songs to come not here yet, and the song playing runs on into the one the player holds. */
    private fun endsAndRunsOn() {
        val slow = CompletableDeferred<Unit>()
        putBack += { slow.complete(Unit) }
        held = slow
        scope.async { camp.end() }
        waitUntil("the Camp lets the player go") { camp.view.value.phase == CampPhase.ENDED && !CampPart.following.value }
        runsOn()
    }

    /** The Camp that is over hands its songs to come to the player, Autoplay's the last of them. */
    private fun theRestComes() {
        held!!.complete(Unit)
        waitUntil("the songs to come are here") { core.book.value.current!!.items.any { it.theirs && it.song.path == auto.path } }
    }

    @Test
    fun `a friend's song that comes on as their host's Camp ends, before its songs to come are here, is the friend's choice`() {
        hostsWithKitsAndAutoplays()
        val started = starts()
        endsAndRunsOn()
        assertEquals(StartedBy.AUTO of camps, heard(started, kits))
        theRestComes()
        runsOn()
        assertEquals(StartedBy.AUTO of listed, heard(started, own))
    }

    @Test
    fun `a host's own song that comes on as their Camp ends is their own, and a friend's that played in it before stays the friend's`() {
        hostsWithKitsAndAutoplays()
        // One of the host's own between Kit's and the song that comes on, to go Back over.
        assertTrue(asked("one more of the host's") { camp.add(listOf(ferry.ref)) })
        for ((song, after) in listOf(kits to ferry, ferry to own)) {
            asked("the Camp's next song") { camp.control(CampAction.NEXT) }
            waitUntil("${song.title} plays") { playing() == song.path && engine.isPlaying && core.book.value.current!!.items.last().song.path == after.path }
        }
        val started = starts()
        endsAndRunsOn()
        assertEquals("their own", StartedBy.AUTO of listed, heard(started, own))
        theRestComes()
        for ((song, kind) in listOf(ferry to listed, kits to camps)) {
            controlled.seekToPreviousMediaItem()
            assertEquals("Back to ${song.title}", StartedBy.BACK of kind, heard(started, song))
        }
    }

    @Test
    fun `a friend's song that comes on once their phone hosts the Camp, this one's network gone meanwhile, is the friend's choice`() {
        hostsWithKitsAndAutoplays()
        val started = starts()
        // Kit's invite back, past every state this phone sent: the Camp went on without it.
        val invite = camp.view.value.run { Message.CampSignal("m-over", 3, campId, CampSignalType.INVITE, song = state!!.song, startedAt = System.currentTimeMillis(), seq = state!!.seq + 1_000) }
        asked("Kit's phone hosts") { camp.received(kit, invite) }
        waitUntil("the Camp lets the player go") { camp.view.value.phase == CampPhase.INVITED && !CampPart.following.value }
        runsOn()
        assertEquals(StartedBy.AUTO of camps, heard(started, kits))
    }

    @Test
    fun `a Camp handed over leaves its host the same, after the app starts again too, and what the host then picks is their own`() {
        hostsWithKitsAndAutoplays()
        assertTrue(asked("Kit hosts on") { camp.leave(handTo = "f-kit") })
        playsOnWithThem()
        // The app closed and started again: the queue as its file has it.
        service.destroy()
        core.change { QueuesJson.decode(QueuesJson.encode(it))!! }
        service = Robolectric.buildService(PlaybackService::class.java).create()
        val started = starts()
        waitUntil("the player has the queue") { engine.loaded.size == 6 }
        engine.setPlayWhenReady(true)
        waitUntil("the tin roof plays") { playing() == tin.path && engine.isPlaying }
        controlled.seekToNextMediaItem()
        assertEquals("Next to Kit's", StartedBy.NEXT of camps, heard(started, kits))
        controlled.seekToNextMediaItem()
        assertEquals("Next to an own one", StartedBy.NEXT of listed, heard(started, own))
        controlled.seekToPreviousMediaItem()
        assertEquals("Back to Kit's", StartedBy.BACK of camps, heard(started, kits))
        // Play next comes before the songs of the Camp; one of them added to the queue stays where it is, this person's own from then on.
        PlayerGraph.connection(app).addToQueue(listOf(auto.ref))
        PlayerGraph.connection(app).playNext(listOf(ferry.ref))
        assertEquals("Play next", listOf(tin, kits, ferry, own, last, auto).map { it.path }, core.book.value.current!!.items.map { it.song.path })
        runsOn()
        assertEquals("Play next", StartedBy.PICKED of chosen, heard(started, ferry))
        PlayerGraph.connection(app).playNext(listOf(kits.ref))
        runsOn()
        assertEquals("Play next on Kit's", StartedBy.PICKED of chosen, heard(started, kits))
        repeat(3) { controlled.seekToNextMediaItem() }
        assertEquals("added by the person", StartedBy.NEXT of listed, heard(started, auto))
        controlled.seekToPreviousMediaItem()
        began(started, last.ref)
        runsOn()
        assertEquals("added by the person, once more", StartedBy.AUTO of listed, heard(started, auto))
    }

    @Test
    fun `the songs of a Camp its host left on their own music wait in its queue as whose they are`() {
        hostsWithKitsAndAutoplays()
        core.switch { it.play(listOf(ferry.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), core.now()) }
        waitUntil("on their own music") { camp.view.value.away == StepOut.OWN && playing() == ferry.path }
        asked("the Camp is over") { camp.end() }
        waitUntil("its songs are kept") { core.book.value.queues.any { it.source.kind == SourceKind.CAMP && it.items.any { item -> item.song.path == auto.path } } }
        assertEquals("their own music plays on", ferry.path, playing())
        val started = starts()
        core.switch(Move.START) { it.resume(it.queues.last { queue -> queue.source.kind == SourceKind.CAMP }.id, core.now()) }
        began(started, tin.ref)
        for ((song, kind) in listOf(kits to camps, own to listed, last to listed, auto to camps)) {
            controlled.seekToNextMediaItem()
            assertEquals(song.title, StartedBy.NEXT of kind, heard(started, song))
        }
    }

    /** In Kit's Camp, whose ferry plays here, the tin roof after it. */
    private fun holdsKits() {
        val (now, next) = named(ferry) to named(tin)
        val began = System.currentTimeMillis()
        allClockReads()
        asked("Kit's invite comes") { camp.received(kit, Message.CampSignal("i-held", began, "c-held", CampSignalType.INVITE, song = now.song, startedAt = began, join = CampJoin.FREE)) }
        assertTrue(asked("joined") { camp.join("c-held") })
        asked("Kit's state comes") { camp.received(kit, Message.CampState("s-held", began, "c-held", 1, began, 0, true, now.song, now.hash, next = listOf(next), autoSend = false, members = listOf(CampMember("Wren", CampMemberState.LISTENING, "s-wren")))) }
        waitUntil("the Camp's queue here, its next song in it") { core.book.value.current!!.run { source.kind == SourceKind.CAMP && items.map { it.song.path } == listOf(ferry.path, tin.path) } }
        waitUntil("the ferry plays") { playing() == ferry.path && engine.isPlaying }
    }

    @Test
    fun `on their own while a friend's Camp goes on, a member's songs from it stay the friend's choice, till tapped, and the ones they add are theirs`() {
        onThePhone(ferry, tin, own)
        holdsKits()
        val started = starts()
        // As Listen on my own does.
        val connection = PlayerGraph.connection(app)
        assertTrue(asked("on their own") { camp.stepOut(StepOut.OWN) })
        connection.ownCopy()
        controlled.seekToNext()
        assertEquals("set-up: a queue of their own", SourceKind.PICKED, core.book.value.current!!.source.kind)
        assertEquals("the Camp's next", StartedBy.NEXT of camps, heard(started, tin))
        connection.addToQueue(listOf(own.ref))
        waitUntil("the player has it") { engine.loaded.size == 3 }
        controlled.seekToNextMediaItem()
        assertEquals("one they added", StartedBy.NEXT of listed, heard(started, own))
        core.switch { it.jump(it.currentId!!, 1, core.now()) }
        assertEquals("a tap", StartedBy.PICKED of chosen, heard(started, tin))
        assertEquals("set-up: the Camp goes on", CampPhase.STEPPED_OUT to StepOut.OWN, camp.view.value.run { phase to away })
    }

    @Test
    fun `the host's next song a member still holds as the Camp ends says nothing of them, unless they tap it`() {
        holdsKits()
        val started = starts()
        asked("Kit's Camp is over") { camp.received(kit, Message.CampSignal("e-held", System.currentTimeMillis(), "c-held", CampSignalType.END)) }
        waitUntil("it lets the player go") { !CampPart.following.value }
        engine.setPlayWhenReady(true)
        runsOn()
        assertEquals("it came on by itself", StartedBy.AUTO of camps, heard(started, tin))
        core.switch { it.jump(it.currentId!!, 0, core.now()) }
        assertEquals("a tap", StartedBy.PICKED of chosen, heard(started, ferry))
        core.switch { it.jump(it.currentId!!, 1, core.now()) }
        assertEquals("a tap", StartedBy.PICKED of chosen, heard(started, tin))
    }

    @Test
    fun `in a friend's queue the songs they sent stay theirs, one the person added and Autoplay's are their own`() {
        val (sent, along, third, added) = more(30)
        val started = starts()
        core.switch { it.play(listOf(ferry.ref, sent.ref), 0, QueueSource(SourceKind.HUDDLE, "card-1", "Kit"), core.now()) }
        assertEquals("the card's first", SourceKind.HUDDLE, began(started, ferry.ref).source)
        assertPicked(0.25, nine(started, ferry, SourceKind.HUDDLE))
        controlled.seekToNext()
        assertEquals("the card's next", SourceKind.HUDDLE, began(started, sent.ref).source)
        // Kit's own queue: three songs tapped at theirs, then one the person adds.
        val taps = { song: Song -> core.switch { it.playAlong(song.ref, 0, QueueSource(SourceKind.HUDDLE, "friend:f-kit", "Kit"), core.now()) } }
        for ((song, which) in listOf(ferry to "Kit's first", along to "Kit's second", third to "Kit's third")) {
            taps(song)
            assertEquals(which, SourceKind.HUDDLE, began(started, song.ref).source)
        }
        core.change { it.addTo(it.currentId!!, listOf(added.ref))!!.book }
        core.switch { it.jump(it.currentId!!, 3, core.now()) }
        assertEquals("the one added", SourceKind.PICKED, began(started, added.ref).source)
        assertPicked(2.0, nine(started, added, SourceKind.PICKED))
        // The same song, tapped at Kit's now.
        core.switch { it.jump(it.currentId!!, 2, core.now()) }
        began(started, third.ref)
        taps(added)
        assertEquals("added, then tapped at Kit's", SourceKind.HUDDLE, began(started, added.ref).source)
        assertEquals("Autoplay", StartedBy.SUGGESTED to SourceKind.PICKED, autoplayed(added.ref).run { by to source })
    }

    @Test
    fun `the songs a phone puts on by following a friend's Camp say nothing of what its user likes`() {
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
        assertEquals(0.0 to null, nine(started, tin, SourceKind.CAMP))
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
        putBack += { read.countDown() }
        val late = object : LibrarySource by source {
            override fun read(): SongsRead {
                read.await(60, TimeUnit.SECONDS)
                return source.read()
            }
        }
        LibraryGraph.putRepository(LibraryRepository(late, flowOf(Settings().let { it.copy(playback = it.playback.copy(skipShortClips = false)) }), scope))
        autoplays()
        waitUntil("suggestions wait for the first play") { controlled.heardBy("SuggestionsPart") }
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
        assertEquals("no song of Autoplay's", listOf(ferry.path, tin.path), core.book.value.current!!.items.map { it.song.path })
        asked("the Camp is left") { camp.leave() }
        plays(ferry, tin, at = 1)
        waitUntil("Autoplay's songs, out of the Camp") { core.book.value.current!!.items.size > 2 }
    }

    private companion object {
        const val RATE = 44_100
        const val SECONDS = 12
        const val LONG = 120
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
