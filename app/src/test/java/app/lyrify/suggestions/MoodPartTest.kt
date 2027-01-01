package app.lyrify.suggestions

import android.os.Looper
import androidx.annotation.OptIn
import androidx.datastore.core.DataStore
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.test.core.app.ApplicationProvider
import app.lyrify.Lyrify
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.HuddleGraph
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.PlaylistsJson
import app.lyrify.library.PlaylistsRepository
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.playlistsStore
import app.lyrify.library.song
import app.lyrify.player.CampPart
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.sound.SoundPoint
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.MoodOffer
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayLogStore
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import app.lyrify.stats.StatsGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import java.util.concurrent.atomic.AtomicInteger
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

    /** What the impression log is told, each time it is, up to [MOST]. */
    private val told = mutableListOf<MoodOffer>()
    private val played = FakePlayLog(
        songs.take(30).mapIndexed { n, song ->
            LoggedPlay(song.ref, NOW - (n % 20 + 2) * DAY_MS.toLong(), song.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, song.durationMs))
        },
    )
    private val log = object : PlayLogStore by played {
        override suspend fun offer(offer: MoodOffer): Boolean {
            if (told.size == MOST) awaitCancellation()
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

    /** The part started, the mood kept in a queue of [queued], whose first song plays. */
    private fun keeping(suggestions: Suggestions, queued: List<Song>): PlayerCore {
        put(MoodGraph, "keeper", MoodKeeper(suggestions, log, clock = { at.also { clockAsked.incrementAndGet() } }, random = Random(1)))
        val service = Robolectric.buildService(PlaybackService::class.java).get()
        val core = PlayerGraph.core(service)
        waitUntil("the queues are read") { core.ready.value }
        core.change { QueueBook().play(queued.map { it.ref }, 0, QueueSource(SourceKind.PLAYLIST, "trip", "Road trip"), NOW).book.moodOn() }
        putBack += { core.change { it.moodOff() } }
        val player = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState(): State = State.Builder().build()
        }
        val session = MediaLibrarySession.Builder(service, player, object : MediaLibrarySession.Callback {}).setId("mood").build()
        putBack += { session.release() }
        val part = MoodPart()
        part.start(service, session)
        putBack += { part.stop() }
        return core
    }

    /** 40 songs of Rock, then 40 of Jazz: what is on the phone, till a test takes some away. */
    private val made = listOf("Rock", "Jazz").flatMapIndexed { g, genre ->
        (0 until 40).map { n -> song("Music/$genre/Song $n.mp3", title = "$genre $n", artist = "$genre ${n % 20}", album = "$genre ${n % 20}", genre = genre, id = 100L * g + n + 1, addedAt = 1L) }
    }
    private var phone = Library.of(made, Settings())
    private var at = NOW
    private val clockAsked = AtomicInteger()

    /** The mood kept from the first song of [made]; the sound analysis has heard the songs [heard]. */
    private fun keepingFirst(heard: List<Song> = emptyList()): PlayerCore =
        keeping(Suggestions(log, { phone }, { emptyMap() }, defaults, null, clock = { NOW }, compute = Dispatchers.Unconfined, random = Random(7), sound = { heard.associate { it.path to SoundPoint(floatArrayOf(1f), 0.0, 0.0) } }), made.take(1))
            .also { waitUntil("the mood's first songs") { told.size == 3 } }

    private fun PlayerCore.queue() = checkNotNull(book.value.current)

    private fun genre(path: String?) = made.single { it.path == path }.genre

    /** The song playing is left after [ms], which took [tookMs], with a pause of [pausedMs] in its third second, and the next one comes on, as the player tells the queue and the counter; the mood learns from it, unless it says [nothing]. */
    private fun PlayerCore.leave(ms: Long, how: PlayEnd, nothing: Boolean = false, tookMs: Long = ms, pausedMs: Long = 0) {
        val counter = StatsGraph.counter(ApplicationProvider.getApplicationContext())
        val song = queue().current!!.song
        val id = at
        counter.onEvent(PlayEvent.Started(id, song, at, made[0].durationMs, PlayStart(StartedBy.NEXT, SourceKind.PLAYLIST, false, null)))
        counter.onEvent(PlayEvent.Position(id, song, at, 0, playing = true))
        if (pausedMs > 0) {
            counter.onEvent(PlayEvent.Position(id, song, at + 2_000, 2_000, playing = false))
            at += pausedMs
            counter.onEvent(PlayEvent.Position(id, song, at + 2_000, 2_000, playing = true))
        }
        at += tookMs
        change { it.jump(it.currentId!!, queue().index + 1, at).book }
        val before = told.size
        val asked = clockAsked.get()
        counter.onEvent(PlayEvent.Ended(id, song, at, ms, how))
        if (nothing) {
            // The mood asks the time once the play has come to it.
            waitUntil("${song.path} comes to the mood") { clockAsked.get() > asked }
            rest()
        } else {
            waitUntil("${song.path} is learned from") { told.size > before }
        }
    }

    /** The first song played through, five skipped at once, and a Jazz song put next on now. */
    private fun PlayerCore.toJazz() {
        leave(made[0].durationMs, PlayEnd.FINISHED)
        repeat(4) { leave(5_000, PlayEnd.NEXT) }
        change { it.playNext(listOf(made[40].ref), queue().source, at)!!.book }
        leave(5_000, PlayEnd.NEXT)
        assertEquals("the skips", 5, told.count { it.outcome == "early_skip" })
        assertEquals(made[40].path, queue().current!!.song.path)
    }

    /** The Jazz song leads, and three more are skipped, so another Jazz song is on now. */
    private fun PlayerCore.lostInJazz() {
        toJazz()
        leave(made[40].durationMs, PlayEnd.FINISHED)
        repeat(3) { leave(5_000, PlayEnd.NEXT) }
        assertEquals("set-up: the song on now", "Jazz", genre(queue().current!!.song.path))
    }

    /** After three quick skips [chip] is tapped with the queue's songs and [others] others on the phone: the queue before, and after. */
    private fun PlayerCore.tapWithFew(chip: MoodChip, others: Int): Pair<List<QueueItem>, List<QueueItem>> {
        leave(made[0].durationMs, PlayEnd.FINISHED)
        repeat(3) { leave(5_000, PlayEnd.NEXT) }
        val keeper = MoodGraph.keeper(ApplicationProvider.getApplicationContext())
        assertTrue("set-up: the mood is lost", keeper.now.value!!.chips)
        val before = queue().items
        val (inQueue, outside) = made.partition { song -> before.any { it.song.path == song.path } }
        phone = Library.of(inQueue + outside.filter { song -> inQueue.none { it.artist == song.artist } }.take(others), Settings())
        MoodGraph.chip(chip)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertFalse("$chip was heard", keeper.now.value!!.chips)
        return before to queue().items
    }

    /** [chip] tapped on the player, then why each of the mood's songs to come is there. */
    private fun PlayerCore.tap(chip: MoodChip): List<MoodReason?> {
        val before = told.size
        MoodGraph.chip(chip)
        waitUntil("$chip picks again") { told.size > before }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        val reasons = MoodGraph.keeper(ApplicationProvider.getApplicationContext()).now.value!!.reasons
        return queue().items.drop(queue().index + 1).map { reasons[it.song.path] }
    }

    @Test
    fun `after five quick skips the first song kept leads, and what comes next keeps to its genre`() {
        val core = keepingFirst()
        core.toJazz()
        repeat(2) {
            core.leave(made[40].durationMs, PlayEnd.FINISHED)
            assertEquals("after keep ${it + 1}", List(3) { "Jazz" }, core.queue().items.drop(core.queue().index + 1).map { item -> genre(item.song.path) })
        }
    }

    private fun PlayerCore.genresToCome() = queue().items.drop(queue().index + 1).map { genre(it.song.path) }

    @Test
    fun `a song of more than half an hour kept after five quick skips leads too`() {
        val core = keepingFirst()
        core.toJazz()
        core.leave(40 * 60_000L, PlayEnd.FINISHED)
        assertEquals(List(3) { "Jazz" }, core.genresToCome())
    }

    @Test
    fun `a song of 40 minutes played at half speed and kept after five quick skips leads too`() {
        val core = keepingFirst()
        core.toJazz()
        core.leave(40 * 60_000L, PlayEnd.FINISHED, tookMs = 80 * 60_000L)
        assertEquals(List(3) { "Jazz" }, core.genresToCome())
    }

    /** The genres to come once a Jazz song, on after five quick skips of Rock, was paused for [minutes] and then heard to its end. */
    private fun afterPause(minutes: Int): List<String?> {
        val core = keepingFirst()
        core.toJazz()
        core.leave(made[40].durationMs, PlayEnd.FINISHED, pausedMs = minutes * 60_000L)
        return core.genresToCome()
    }

    @Test
    fun `a song paused for two hours after quick skips and then heard to its end does not lead`() = assertEquals(List(3) { "Rock" }, afterPause(120))

    @Test
    fun `a song paused for 20 minutes after quick skips and then heard to its end leads`() = assertEquals(List(3) { "Jazz" }, afterPause(20))

    @Test
    fun `a song paused for two hours after quick skips and then skipped is the first of a new run, one paused for 20 minutes is not`() {
        val core = keepingFirst()
        core.leave(made[0].durationMs, PlayEnd.FINISHED)
        repeat(3) { core.leave(5_000, PlayEnd.NEXT) }
        core.leave(5_000, PlayEnd.NEXT, pausedMs = 20 * 60_000L)
        assertTrue("after 20 minutes", shownMood()!!.chips)
        core.leave(5_000, PlayEnd.NEXT, pausedMs = 120 * 60_000L)
        assertFalse("after two hours", shownMood()!!.chips)
        core.leave(5_000, PlayEnd.NEXT)
        assertFalse("the second of the new run", shownMood()!!.chips)
        core.leave(5_000, PlayEnd.NEXT)
        assertTrue("the third", shownMood()!!.chips)
    }

    @Test
    fun `half an hour without music lets go of the skips before it, less does not, and a play that says nothing is music too`() {
        val core = keepingFirst()
        core.leave(made[0].durationMs, PlayEnd.FINISHED)
        repeat(3) { core.leave(5_000, PlayEnd.NEXT) }
        at += 20 * 60_000L
        core.leave(60_000, PlayEnd.BACK, nothing = true)
        at += 20 * 60_000L
        core.leave(5_000, PlayEnd.NEXT)
        assertTrue("after twice 20 minutes", shownMood()!!.chips)
        at += 31 * 60_000L
        core.leave(5_000, PlayEnd.NEXT)
        assertFalse("after 31 minutes", shownMood()!!.chips)
    }

    @Test
    fun `a hidden song and a short clip kept after quick skips do not end the search, the next song kept leads`() {
        phone = Library.of(made.map { if (it == made[41]) it.copy(durationMs = 20_000) else it }, Settings(library = LibrarySettings(hiddenSongs = listOf(made[40].ref))))
        val core = keepingFirst()
        core.toJazz()
        for (next in listOf(made[41], made[42])) {
            core.change { it.playNext(listOf(next.ref), core.queue().source, at)!!.book }
            core.leave(if (next == made[41]) made[0].durationMs else 20_000, PlayEnd.FINISHED, nothing = true)
            assertTrue("still searching before ${next.path}", shownMood()!!.chips)
        }
        core.leave(made[42].durationMs, PlayEnd.FINISHED)
        assertFalse(shownMood()!!.chips)
        assertEquals(List(3) { "Jazz" }, core.genresToCome())
    }

    /** The sides the three songs to come were picked by, once the Jazz song leads and the analysis has heard the songs [heard]. */
    private fun sidesInJazz(heard: List<Song>): Set<String?> {
        val core = keepingFirst(heard)
        core.toJazz()
        core.leave(made[40].durationMs, PlayEnd.FINISHED)
        assertEquals("set-up: it leads", List(3) { "Jazz" }, core.genresToCome())
        return told.takeLast(3).map { it.sim }.toSet()
    }

    @Test
    fun `a song that leads the mood and was not analysed has none picked by sound, though the first song was`() = assertEquals(setOf("metadata"), sidesInJazz(made - made[40]))

    @Test
    fun `a song that leads the mood and was analysed has songs picked by sound too, though the first song was not`() = assertEquals(setOf("metadata", "sound"), sidesInJazz(made.drop(1)))

    @Test
    fun `with the song that led gone from the phone, Change it up goes away from the song on now`() {
        val core = keepingFirst()
        core.lostInJazz()
        phone = Library.of(made - made[40], Settings())
        val reasons = core.tap(MoodChip.CHANGE_IT_UP)
        assertEquals(List(3) { ReasonKind.CHANGED }, reasons.map { it?.kind })
        assertEquals("away from Jazz", listOf("Rock"), reasons.map { genre(it?.path) }.distinct())
    }

    @Test
    fun `with the song that led and the one on now gone from the phone, Change it up goes away from the first song`() {
        val core = keepingFirst()
        core.lostInJazz()
        phone = Library.of(made.filter { it != made[40] && it.path != core.queue().current!!.song.path }, Settings())
        val reasons = core.tap(MoodChip.CHANGE_IT_UP)
        assertEquals(List(3) { ReasonKind.CHANGED }, reasons.map { it?.kind })
        assertEquals("away from Rock", listOf("Jazz"), reasons.map { genre(it?.path) }.distinct())
    }

    @Test
    fun `with one artist on the phone 3 of the mood's songs wait all the same`() {
        val phone = Library.of(songs.filter { it.artist == "Artist 0" }, Settings())
        val core = keeping(Suggestions(log, { phone }, { emptyMap() }, defaults, null, clock = { NOW }, compute = Dispatchers.Unconfined, random = Random(7)), songs.take(1))
        waitUntil("3 songs wait") { core.queue().items.size == 4 }
    }

    @Test
    fun `with no other song on the phone, More like the first song leaves the waiting songs where they are`() {
        val core = keepingFirst()
        val (before, after) = core.tapWithFew(MoodChip.FIRST_SONG, others = 0)
        assertEquals("the queue", before, after)
        assertEquals("their offers still wait", List(3) { null }, before.takeLast(3).map { item -> told.last { it.song == item.song.path }.outcome })
    }

    @Test
    fun `with one other song on the phone, Change it up starts from it and leaves the waiting songs where they are`() {
        val core = keepingFirst()
        val (before, after) = core.tapWithFew(MoodChip.CHANGE_IT_UP, others = 1)
        assertEquals("the queue", before, after)
    }

    @Test
    fun `with two other songs on the phone, More like the first song picks among them and the waiting ones, and as many wait as before`() {
        val core = keepingFirst()
        val (before, after) = core.tapWithFew(MoodChip.FIRST_SONG, others = 2)
        val waiting = after.drop(core.queue().index + 1).map { it.song.path }
        assertEquals("the songs to come", 3, waiting.size)
        assertTrue("one of the others came", waiting.any { path -> before.none { it.song.path == path } })
    }

    @Test
    fun `a song of the mood's the user took out stays out as More like the first song picks again`() {
        val core = keepingFirst()
        val out = core.queue().items.last()
        core.change { it.remove(it.currentId!!, out.uid)!!.book }
        val before = core.queue().items
        phone = Library.of(made.filter { song -> song.path == out.song.path || before.any { it.song.path == song.path } }, Settings())
        MoodGraph.chip(MoodChip.FIRST_SONG)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertEquals("the queue", before, core.queue().items)
        phone = Library.of(made, Settings())
        assertEquals("set-up: the chip is heard", 3, core.tap(MoodChip.FIRST_SONG).size)
        assertTrue("out all the same", core.queue().items.none { it.song == out.song })
    }

    @Test
    fun `Change it up does not start from a song the user took out`() {
        val core = keepingFirst()
        // The one Jazz song on the phone, and so the one least like the mood's.
        phone = Library.of(made.take(41), Settings())
        core.change { it.playNext(listOf(made[40].ref), core.queue().source, at)!!.book }
        core.change { book -> book.remove(book.currentId!!, book.current!!.items.single { it.song.path == made[40].path }.uid)!!.book }
        val reasons = core.tap(MoodChip.CHANGE_IT_UP)
        assertEquals(List(3) { ReasonKind.CHANGED }, reasons.map { it?.kind })
        assertEquals(listOf("Rock"), reasons.map { genre(it?.path) }.distinct())
    }

    @Test
    fun `while the play log was never read, neither chip changes the waiting songs`() {
        var read = false
        val unread = object : PlayLogStore by log {
            override suspend fun all(): List<LoggedPlay>? = if (read) log.all() else null
        }
        val core = keeping(Suggestions(unread, { phone }, { emptyMap() }, defaults, null, clock = { NOW }, compute = Dispatchers.Unconfined, random = Random(7)), made.take(1))
        core.change { it.moodAhead(it.currentId!!, made.slice(1..3).map { song -> song.ref }, keep = 0) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        val before = core.queue().items
        assertEquals("set-up: the queue", made.take(4).map { it.path }, before.map { it.song.path })
        for (chip in MoodChip.entries) {
            MoodGraph.chip(chip)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            assertEquals("$chip", before, core.queue().items)
        }
        read = true
        // Change it up began nothing: the mood goes on from its first song.
        core.leave(made[0].durationMs, PlayEnd.FINISHED)
        assertEquals("once the log is read", List(3) { "Rock" }, core.genresToCome())
        assertEquals("set-up: the chip is heard", 3, core.tap(MoodChip.FIRST_SONG).size)
    }

    @Test
    fun `with the first song gone from the phone, both chips start from the song on now`() {
        val core = keepingFirst()
        core.change { it.playNext(listOf(made[40].ref), core.queue().source, at)!!.book }
        core.change { it.jump(it.currentId!!, core.queue().index + 1, at).book }
        assertEquals("set-up: the song on now", made[40].path, core.queue().current!!.song.path)
        phone = Library.of(made.drop(1), Settings())
        val changed = core.tap(MoodChip.CHANGE_IT_UP)
        assertEquals(List(3) { ReasonKind.CHANGED }, changed.map { it?.kind })
        assertEquals("away from Jazz", listOf("Rock"), changed.map { genre(it?.path) }.distinct())
        val first = changed.first()!!.path
        val none = List(3) { MoodReason(ReasonKind.NONE, null) }
        assertEquals("from the song it changed to, still there, which the user didn't start with", none, core.tap(MoodChip.FIRST_SONG))
        assertEquals("like that one", listOf("Rock"), core.waiting().map { genre(it.song.path) }.distinct())
        phone = Library.of(made.drop(1).filter { it.path != first }, Settings())
        assertEquals("from the song on now, nor with that", none, core.tap(MoodChip.FIRST_SONG))
        assertEquals("like the song on now", "Jazz", genre(core.waiting().first().song.path))
    }

    @Test
    fun `with the first song gone from the phone, More like the first song never says the user started with the song on now`() {
        val core = keepingFirst()
        core.change { it.playNext(listOf(made[40].ref), core.queue().source, at)!!.book }
        core.change { it.jump(it.currentId!!, core.queue().index + 1, at).book }
        phone = Library.of(made.drop(1), Settings())
        assertEquals(List(3) { MoodReason(ReasonKind.NONE, null) }, core.tap(MoodChip.FIRST_SONG))
        assertEquals("like the song on now", "Jazz", genre(core.waiting().first().song.path))
    }

    @Test
    fun `with neither the first song nor the one on now on the phone, the chips change nothing`() {
        val core = keepingFirst()
        phone = Library.of(made.drop(1), Settings())
        val before = core.queue().items
        for (chip in MoodChip.entries) {
            MoodGraph.chip(chip)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            assertEquals("$chip", before, core.queue().items)
        }
        phone = Library.of(made.filter { it.path in before.map { item -> item.song.path } }, Settings())
        MoodGraph.chip(MoodChip.CHANGE_IT_UP)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertEquals("no other song on the phone", before, core.queue().items)
        assertEquals("the offers", 3, told.size)
        phone = Library.of(made, Settings())
        assertEquals("set-up: the chips are heard", 3, core.tap(MoodChip.FIRST_SONG).size)
    }

    /** The queue from [SHARED] keeps the mood of the first song of [made], 3 of its songs waiting. */
    private fun keepingShared(): PlayerCore {
        val core = keepingFirst()
        putBack += { shared(null) }
        core.change { it.play(listOf(made[0].ref), 0, SHARED, NOW).book.moodOn() }
        waitUntil("the mood's first songs there") { told.size == 6 }
        return core
    }

    /** The queue from [SHARED] is this phone's to change only with [phase] null. */
    private fun shared(phase: CampPhase?) {
        HuddleGraph.camp(ApplicationProvider.getApplicationContext()).putView(phase?.let { CampView(phase = it, campId = SHARED.key) } ?: CampView())
        @Suppress("UNCHECKED_CAST")
        (CampPart::class.java.getDeclaredField("_liveCamp").apply { isAccessible = true }.get(null) as MutableStateFlow<String?>).value = SHARED.key.takeIf { phase != null }
    }

    private fun shownMood() = MoodGraph.keeper(ApplicationProvider.getApplicationContext()).now.value

    private fun aWhile() = repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }

    @Test
    fun `a queue that takes no changes gets no songs and none is offered for it, and its mood is off from then on`() {
        val core = keepingShared()
        shared(CampPhase.LISTENING)
        core.campWrite { book -> book.playAlong(made[0].ref, 0, SHARED, NOW).let { it.copy(book = it.book.campNext(it.book.currentId!!, made[41].ref) { false } ?: it.book) } }
        val before = core.book.value
        aWhile()
        assertEquals("songs offered", 6, told.size)
        assertEquals("the queues", before, core.book.value)
        assertEquals("its songs", listOf(made[0].path, made[41].path), core.queue().items.map { it.song.path })
        assertNull("the mood", core.queue().mood)
        assertNull("the mood shown", shownMood())
        shared(null)
        aWhile()
        assertEquals("songs offered once it takes changes", 6, told.size)
        core.change { it.moodOn() }
        waitUntil("the mood kept anew") { told.size == 9 }
    }

    @Test
    fun `while a queue takes no changes its mood rests, and goes on by itself once it does`() {
        val core = keepingShared()
        shared(CampPhase.JOINING)
        core.change { it.at(it.current!!.items.last().uid, NOW) }
        val before = core.book.value
        aWhile()
        assertEquals("songs offered", 6, told.size)
        assertEquals("the queues", before, core.book.value)
        assertNull("the mood shown", shownMood())
        shared(null)
        waitUntil("the mood goes on") { told.size == 9 }
        aWhile()
        assertEquals("songs offered in all", 9, told.size)
        assertEquals("the songs to come", 3, core.queue().items.size - 1 - core.queue().index)
        assertEquals("the mood shown", core.queue().id, shownMood()?.queueId)
    }

    @Test
    fun `favourites read after a failed read are not told as just loved, and a heart made after that is`() {
        val file = File(folder.root, "playlists.json")
        file.writeText(PlaylistsJson.encode(PlaylistsState(favouriteSongs = songs.slice(40..42).map { it.ref })))
        val unreadable = mutableListOf<String>()
        val stored = playlistsStore(file, folder.newFolder("files"), scope, clock = { NOW }) {}
        var locked = true
        // How many states the part has taken in full. It reads on the main thread; the Huddle's files, which the queue or the
        // first player core of a JVM may bring, read them too, on another.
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
        put(LibraryGraph, "playlists", playlists)
        keeping(suggestions, songs.slice(1..3))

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

    /** The settings the part has heard of, of the app's own ([onAPhoneOf]); it hears of them on the main thread. */
    private var heardOf: SuggestionSettings? = null

    /** What the part was asked for is done, seen twenty times in a row: some of it waits for the settings, off the main thread. */
    private fun rest() {
        val keeper = MoodGraph.keeper(ApplicationProvider.getApplicationContext())
        val busy = MoodKeeper::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(keeper) as Mutex
        var seen = 0
        waitUntil("the part at rest") {
            val before = told.size to PlayerGraph.core(ApplicationProvider.getApplicationContext()).book.value
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            seen = if (!busy.isLocked && before == told.size to PlayerGraph.core(ApplicationProvider.getApplicationContext()).book.value) seen + 1 else 0
            seen >= 20
        }
    }

    /** Not now said of [song], and the part has heard of it. */
    private fun Suggestions.saysNotNow(song: SongRef) {
        assertTrue(done("Not now is saved") { notNow(song) })
        waitUntil("the part hears of it") { heardOf?.notNow.orEmpty().any { it.song == song } }
        rest()
    }

    private fun <T> done(what: String, work: suspend () -> T): T {
        val result = scope.async { work() }
        waitUntil(what) { result.isCompleted }
        return runBlocking { result.await() }
    }

    /** A phone of [size] songs, each by an artist of its own, the mood kept from the first one and 3 of its songs waiting; the app's own settings. */
    private fun onAPhoneOf(size: Int): Pair<PlayerCore, Suggestions> {
        val settings = Lyrify.settings(ApplicationProvider.getApplicationContext())
        putBack += { done("the settings are put back") { settings.update { it.copy(suggestions = SuggestionSettings()) } } }
        val few = Library.of(songs.take(size), Settings())
        val suggestions = Suggestions(log, { few }, { emptyMap() }, settings, null, clock = { NOW }, compute = Dispatchers.Unconfined, random = Random(7))
        val core = keeping(suggestions, songs.take(1))
        waitUntil("the mood's first songs") { core.waiting().size == 3 }
        // Begun after the part's own, so it hears of each change after it.
        val listens = CoroutineScope(Dispatchers.Main)
        listens.launch { settings.settings.collect { heardOf = it.suggestions } }
        putBack += { listens.cancel() }
        waitUntil("the settings are read") { heardOf != null }
        return core to suggestions
    }

    private fun PlayerCore.waiting() = queue().items.drop(queue().index + 1).filter { it.suggested == Suggested.MOOD }

    @Test
    fun `with 5 songs on the phone as many of the mood's songs wait after a play and after Not now as it can give`() {
        val (core, suggestions) = onAPhoneOf(5)
        core.leave(songs[0].durationMs, PlayEnd.FINISHED)
        rest()
        assertEquals("after a song played through", 3, core.waiting().size)

        // As the row's sheet does it.
        val next = core.waiting().first()
        core.change { it.remove(it.currentId!!, next.uid)!!.book }
        suggestions.saysNotNow(next.song)
        assertTrue("Not now is heard", told.any { it.song == next.song.path && it.outcome == "not_now" })
        assertEquals("after Not now", 2, core.waiting().size)
        assertTrue("the one turned down stays away", core.waiting().none { it.song == next.song })
    }

    /** The next of the mood's songs is turned down in a list, so its row still waits. */
    @Test
    fun `with one song too few to pick, the next of the mood's songs stays in its place, once, and the one turned down goes`() {
        val (core, suggestions) = onAPhoneOf(7)
        core.leave(songs[0].durationMs, PlayEnd.FINISHED)
        rest()
        val on = core.queue().current!!
        assertEquals("set-up: a song of the mood is on now", Suggested.MOOD, on.suggested)
        val before = core.waiting()
        assertEquals("set-up: the songs to come", 3, before.size)
        suggestions.saysNotNow(before[0].song)
        assertTrue("the one turned down goes", core.queue().items.none { it.uid == before[0].uid })
        val after = core.waiting()
        assertEquals("the songs to come", 3, after.size)
        assertEquals("the next one stays, no more than are missing", listOf(before[1]), after.filter { it in before })
        assertEquals("and comes first", before[1], after[0])
        assertEquals("the one on now", on.uid, core.queue().current!!.uid)
        assertTrue("the one on now does not wait", after.none { it.song == on.song })
        assertEquals("each song once", core.queue().items.map { it.song.path }.distinct(), core.queue().items.map { it.song.path })
        assertTrue("the one turned down is not in the queue", core.queue().items.none { it.song == before[0].song })
    }

    /** The second of the mood's songs waiting, turned down while another queue plays; the mood's queue is on again after it, and it still waits. */
    private fun downElsewhere(core: PlayerCore, suggestions: Suggestions): QueueItem {
        val mood = core.queue().id
        val down = core.waiting()[1]
        core.change { it.play(listOf(songs[0].ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), NOW).book }
        rest()
        suggestions.saysNotNow(down.song)
        core.change { it.resume(mood, NOW).book }
        rest()
        assertTrue("set-up: it still waits", core.waiting().any { it.uid == down.uid })
        return down
    }

    @Test
    fun `a song turned down while another queue played goes at the mood's next picking, however few songs there are`() {
        val (core, suggestions) = onAPhoneOf(5)
        val down = downElsewhere(core, suggestions)
        core.leave(songs[0].durationMs, PlayEnd.FINISHED)
        rest()
        assertTrue("the one turned down is not in the queue", core.queue().items.none { it.song == down.song })
        assertEquals("the songs to come", 2, core.waiting().size)
    }

    @Test
    fun `with no other song to pick, a chip takes out the one turned down while another queue played and leaves the others`() {
        val (core, suggestions) = onAPhoneOf(4)
        val down = downElsewhere(core, suggestions)
        val others = core.waiting().filter { it.uid != down.uid }
        assertEquals("set-up: the others", 2, others.size)
        MoodGraph.chip(MoodChip.FIRST_SONG)
        rest()
        assertEquals("the songs to come", others, core.waiting())
    }

    @Test
    fun `a song hidden while it waits goes at the mood's next picking, however few songs there are`() {
        phone = Library.of(made.take(5), Settings())
        val core = keepingFirst()
        val hidden = core.waiting()[1]
        phone = Library.of(made.take(5), Settings(library = LibrarySettings(hiddenSongs = listOf(hidden.song))))
        core.leave(made[0].durationMs, PlayEnd.FINISHED)
        rest()
        assertTrue("the hidden one is not in the queue", core.queue().items.none { it.song == hidden.song })
        assertEquals("the songs to come", 2, core.waiting().size)
    }

    private companion object {
        /** 22 November 2026, 09:00 UTC. */
        const val NOW: Long = 1_795_338_000_000L

        /** More offers than any test here asks for: a round without end stops there. */
        const val MOST = 300

        val SHARED = QueueSource(SourceKind.CAMP, "made-up", "Wren")
    }
}
