package app.lyrify.suggestions

import android.app.Application
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.test.core.app.ApplicationProvider
import app.lyrify.Lyrify
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.player.CampPart
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.settings.Adventure
import app.lyrify.settings.Settings
import app.lyrify.settings.SuggestionSettings
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayLogStore
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import app.lyrify.stats.StatsGraph
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random

/**
 * A skip on its way through the app's own objects: the play counter, plays.db, the app's Suggestions, and its part of the
 * playback service with the queue. Made-up names only.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SkipsAppTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val day = DAY_MS.toLong()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 45 artists of 4 songs, the genre by artist, for the queue's tests. */
    private val wide = (0 until 45).flatMap { a ->
        (0 until 4).map { n -> song("Music/Wide $a/Song $n.mp3", title = "Wide $a $n", artist = "Wide $a", album = "Wide $a", genre = "Genre ${a % 3}", id = 1_000L + a * 4 + n) }
    }

    /** Song [n] of genre [genre], each by an artist of its own. */
    private fun wideSong(genre: Int, n: Int): Song = wide[(genre + 3 * n) * 4]

    private val songs = listOf("Copper Sky", "Harbour Glass", "Ember Road", "Paper Lantern").mapIndexed { n, title ->
        song("Music/Made up/$title.mp3", title = title, artist = "Artist $n", album = "Album $n", genre = "Indie folk", id = n + 1L)
    }

    /** [work] off the main thread, whose looper runs on meanwhile. */
    private fun <T> done(work: suspend () -> T): T {
        val result = scope.async { work() }
        val end = System.nanoTime() + 30_000_000_000
        while (!result.isCompleted && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        check(result.isCompleted) { "nothing within 30 s" }
        return runBlocking { result.await() }
    }

    private fun until(what: String, met: suspend () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000
        while (!done(met)) check(System.nanoTime() < end) { "$what: not within 30 s" }
    }

    /** The app's objects made again for this test, then put back: an earlier test's hold its own library and plays. */
    private fun afresh(songs: List<Song> = this.songs, check: () -> Unit) {
        val held = (listOf("db", "store", "counter", "stats", "interactions", "share").map { StatsGraph to it } + (SuggestionsGraph to "suggestions"))
            .map { (owner, name) -> owner to owner.javaClass.getDeclaredField(name).apply { isAccessible = true } }
        val before = held.map { (owner, field) -> field.get(owner) }
        held.forEach { (owner, field) -> field.set(owner, null) }
        val library = LibraryGraph.putRepository(LibraryRepository(FakeLibrarySource(SongsRead.Songs(songs)), flowOf(Settings()), scope))
        try {
            check()
        } finally {
            LibraryGraph.putRepository(library)
            held.forEachIndexed { i, (owner, field) -> field.set(owner, before[i]) }
            scope.cancel()
        }
    }

    private fun skipped(id: Long, song: Song, at: Long) {
        val counter = StatsGraph.counter(app)
        counter.onEvent(PlayEvent.Started(id, song.ref, at, song.durationMs, PlayStart(StartedBy.NEXT, SourceKind.ALBUM, false, null)))
        counter.onEvent(PlayEvent.Position(id, song.ref, at, 0, playing = true))
        counter.onEvent(PlayEvent.Ended(id, song.ref, at + 5_000, 5_000, PlayEnd.NEXT))
    }

    @Test
    fun `a song skipped in the player half a day ago rests, and one whose rest is over is back`() = afresh {
        val now = System.currentTimeMillis()
        until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
        skipped(1, songs[2], now - Weights().skipRestMs - day)
        skipped(2, songs[1], now - day / 2)
        until("two plays kept") { StatsGraph.log(app).all()?.count { it.end?.how == PlayEnd.NEXT } == 2 }

        val more = done { SuggestionsGraph.suggestions(app).moreLike(Seed.OfSong(songs[0]), Basis.entries.toSet()) }

        assertEquals(setOf(songs[2].path, songs[3].path), more.picks.map { it.song.path }.toSet())
    }

    // The queue after a search

    private val core get() = PlayerGraph.core(app)
    private val queue get() = checkNotNull(core.book.value.current)
    private val waiting get() = queue.items.drop(queue.index + 1)

    /** A song of [genre] that is not in the queue: Autoplay's songs are drawn, so any other may be there already. */
    private fun unqueued(genre: Int): SongRef = (0 until 15).map { wideSong(genre, it).ref }.first { song -> queue.items.none { it.song == song } }

    private var clock = System.currentTimeMillis() - 10 * 60_000L
    private var playId = 100L

    /** The song playing and how far it is, until it is left. */
    private var playing: Pair<SongRef, Long>? = null

    /** What shows that the suggestions looked: the plays they read last, and how often they asked for the library. */
    @Volatile
    private var read = emptyList<LoggedPlay>()
    private val asks = AtomicInteger()

    /** Where the suggestions work, off the main thread: [given] each piece of work, and whether all of it is [done]. */
    private class Work(private val own: CoroutineDispatcher) : CoroutineDispatcher() {
        private val jobs = ConcurrentLinkedQueue<Job>()
        private val running = AtomicInteger()
        val given: Int get() = jobs.size
        val done: Boolean get() = running.get() == 0 && jobs.all { it.isCompleted }

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            running.incrementAndGet()
            jobs += context.job
            own.dispatch(context) { try { block.run() } finally { running.decrementAndGet() } }
        }
    }

    private lateinit var work: Work

    /** The log's writes before the play counter's own. */
    private var earlier = 0L

    /** The app's suggestions part over a queue of [queued], songs of [songs], whose last song plays, with Autoplay's songs waiting. */
    private fun withAutoplay(songs: List<Song> = wide, queued: List<Song> = (10..12).map { wideSong(2, it) }, check: () -> Unit) = afresh(songs) {
        val service = Robolectric.buildService(PlaybackService::class.java).get()
        val session = MediaLibrarySession.Builder(service, object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState(): State = State.Builder().build()
        }, object : MediaLibrarySession.Callback {}).setId("suggestions").build()
        val part = SuggestionsPart()
        try {
            until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
            until("the queues read") { core.ready.value }
            put("log") {
                val log = it as PlayLogStore
                object : PlayLogStore by log {
                    override suspend fun since(from: Long) = log.since(from).also { plays -> read = plays.orEmpty() }
                }
            }
            @Suppress("UNCHECKED_CAST")
            put("library") { library -> { asks.incrementAndGet(); (library as () -> Library?)() } }
            put("compute") { Work(it as CoroutineDispatcher).also { made -> work = made } }
            earlier = done { StatsGraph.log(app).writes()!! } - StatsGraph.counter(app).written.value
            core.setRepeat(Repeat.OFF)
            core.change { QueueBook().play(queued.map { it.ref }, queued.lastIndex, QueueSource(SourceKind.PLAYLIST, "trip", "Road trip"), clock).book }
            part.start(service, session)
            until("Autoplay's songs") { waiting.isNotEmpty() }
            check()
        } finally {
            part.stop()
            session.release()
            core.setRepeat(Repeat.OFF)
            core.change { QueueBook() }
            done { Lyrify.settings(app).update { it.copy(suggestions = SuggestionSettings()) } }
        }
    }

    /** The song at [index] of the queue plays for [seconds], told every 5 s as the player does, then is [left] or paused: a pause is in the log at once, a song playing only every 15 s. */
    private fun plays(index: Int, seconds: Int, left: Boolean = true) {
        core.change { it.jump(it.currentId!!, index, clock).book }
        val counter = StatsGraph.counter(app)
        playing?.let { (song, at) -> counter.onEvent(PlayEvent.Ended(playId, song, clock, at, PlayEnd.NEXT)) }
        val song = queue.current!!.song
        val id = ++playId
        counter.onEvent(PlayEvent.Started(id, song, clock, 200_000, PlayStart(StartedBy.NEXT, SourceKind.PLAYLIST, false, null)))
        (0..seconds step 5).forEach { counter.onEvent(PlayEvent.Position(id, song, clock + it * 1_000L, it * 1_000L, playing = left || it < seconds)) }
        clock += seconds * 1_000L
        if (left) counter.onEvent(PlayEvent.Ended(id, song, clock, seconds * 1_000L, PlayEnd.NEXT))
        playing = if (left) null else song to seconds * 1_000L
        until("${song.path} in the log") { StatsGraph.log(app).all()!!.any { it.song == song && it.heardMs == seconds * 1_000L && (it.end != null) == left } }
    }

    /** The song kept goes on from 25 s to 30 s, and is paused there. */
    private fun goesOn() {
        val (song, at) = playing!!
        val counter = StatsGraph.counter(app)
        counter.onEvent(PlayEvent.Position(playId, song, clock, at, playing = true))
        clock += 5_000
        counter.onEvent(PlayEvent.Position(playId, song, clock, 30_000, playing = false))
        playing = song to 30_000L
    }

    /** Three songs Next is pressed on at once: the search. */
    private fun search() = repeat(3) { plays(queue.index + 1, 5) }

    /** The part has looked at [song]'s play as it is in the log, up to the 30 s from which it leads. */
    private fun looked(song: SongRef = queue.current!!.song) = until("a look at ${song.path}") {
        val now = StatsGraph.log(app).all()!!.last { it.song == song }
        read.any { it.song == song && it.heardMs >= minOf(now.heardMs, LEADS_AFTER_MS) && (it.end == null) == (now.end == null) }
    }

    /**
     * The part is at rest: every play written has been told, all the suggestions were asked for is done, and so is what the
     * main thread had to do with it, which asked for nothing more. Seen ten times in a row, as word of a write comes right after it.
     */
    private fun settled() {
        until("the plays told") { StatsGraph.log(app).writes()!! - StatsGraph.counter(app).written.value == earlier }
        val end = System.nanoTime() + 30_000_000_000
        var seen = 0
        while (seen < 10) {
            check(System.nanoTime() < end) { "the part at rest: not within 30 s" }
            val given = work.given
            val done = work.done
            shadowOf(Looper.getMainLooper()).idle()
            seen = if (done && work.given == given) seen + 1 else 0
            Thread.sleep(5)
        }
    }

    /** The most suggestions that waited at any moment of [during]: those that came and went again count too. */
    private fun came(during: () -> Unit): Int {
        var most = 0
        val seen = CoroutineScope(Dispatchers.Unconfined).launch { core.book.collect { most = maxOf(most, waiting.count { it.suggested != null }) } }
        during()
        seen.cancel()
        return most
    }

    private fun genres(items: List<QueueItem>) = items.groupingBy { item -> wide.single { it.path == item.song.path }.genre }.eachCount()

    @Test
    fun `after a search the waiting suggestions are picked again 30 seconds into the song kept, the user's own songs stay`() = withAutoplay {
        search()
        val found = unqueued(1)
        val own = unqueued(0)
        core.change { it.addTo(it.currentId!!, listOf(own))!!.book.playNext(listOf(found), queue.source, clock)!!.book }
        val before = waiting.drop(1)
        assertEquals(own, before.last().song)
        plays(queue.index + 1, 25, left = false)
        looked()
        settled()
        assertEquals("25 s in, nothing changes", before, waiting)
        goesOn()
        until("picked again") { waiting.none { it.suggested != null && it in before } }
        assertEquals(found, queue.current!!.song)
        assertEquals("the user's own song stays, and the new ones come after it", before.last(), waiting.first())
        assertEquals(List(AUTOPLAY_SONGS) { Suggested.AUTOPLAY }, waiting.drop(1).map { it.suggested })
        assertTrue("${genres(waiting)}", genres(waiting.drop(1)).getValue("Genre 1") >= 15)
        // Once a search: the next song kept changes nothing.
        val after = waiting
        val counter = StatsGraph.counter(app)
        counter.onEvent(PlayEvent.Position(playId, found, clock, 30_000, playing = true))
        clock += 170_000
        counter.onEvent(PlayEvent.Ended(playId, found, clock, 200_000, PlayEnd.FINISHED))
        playing = null
        plays(queue.index + 1, 45, left = false)
        looked(found)
        settled()
        assertEquals(after.drop(1), waiting)
    }

    /** The app's suggestions with [value] in the place of what they were made with as [name], given that. */
    private fun put(name: String, value: (Any) -> Any) {
        val suggestions = SuggestionsGraph.suggestions(app)
        val field = suggestions.javaClass.getDeclaredField(name).apply { isAccessible = true }
        field.set(suggestions, value(field.get(suggestions)!!))
    }

    /** [change] on the main thread as each of the next [times] pickings draws its first song; how many pickings have drawn. */
    private fun asDrawn(times: Int = 1, change: () -> Unit): AtomicInteger {
        val own = Random(7)
        val picking = AtomicBoolean(false)
        val pickings = AtomicInteger()
        // Each picking asks for the zone right before it draws.
        put("zone") { { picking.set(true); ZoneId.systemDefault() } }
        put("random") {
            object : Random() {
                override fun nextBits(bitCount: Int): Int {
                    if (picking.getAndSet(false) && pickings.incrementAndGet() <= times) runBlocking(Dispatchers.Main) { change() }
                    return own.nextBits(bitCount)
                }
            }
        }
        return pickings
    }

    // Why this? of the songs picked again

    private val reasonsFile get() = File(app.filesDir, "queue-reasons.json")

    /** Why each of [items] came into queue [id], as Up next asks. */
    private fun said(items: List<QueueItem>, id: String = queue.id): List<Reason?> = items.map { item -> done { SuggestionsGraph.suggestions(app).queueReason(id, item.song.path) } }

    /** [change] on the main thread as the next picking has its reasons in the file, before its songs go in. */
    private fun asKept(change: () -> Unit) = put("queueReasonsFile") {
        val first = AtomicBoolean(true)
        object : File(reasonsFile.path) {
            override fun getParentFile(): File? {
                if (first.getAndSet(false)) runBlocking(Dispatchers.Main) { change() }
                return super.getParentFile()
            }
        }
    }

    @Test
    fun `a song picked again after a search says the song found, in the file before it comes in`() = withAutoplay {
        search()
        val found = unqueued(1)
        core.change { it.playNext(listOf(found), queue.source, clock)!!.book }
        val before = waiting
        assertTrue("set-up: they say the queue", said(before).any { it is Reason.LikeQueue && it.song == null })
        var asTheyCame = ""
        scope.launch(Dispatchers.Unconfined) {
            core.book.first { book -> book.current!!.run { items.drop(index + 1) }.let { now -> now.isNotEmpty() && now.none { it in before } } }
            asTheyCame = reasonsFile.readText()
        }
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.isNotEmpty() && waiting.none { it in before } }
        val close = waiting.filter { item -> wide.single { it.path == item.song.path }.genre == "Genre 1" }
        assertTrue("${close.size}", close.size >= 15)
        assertEquals(waiting.map { if (it in close) found.path else null }, said(waiting).map { (it as Reason.LikeQueue?)?.song })
        close.forEach { item ->
            assertTrue(asTheyCame, Regex("\\{\"path\":\"${Regex.escape(item.song.path)}\",\"id\":\\d+,\"why\":\\{\"type\":\"queue\",\"name\":\"[^\"]+\",\"song\":\"${Regex.escape(found.path)}\"").containsMatchIn(asTheyCame))
        }
    }

    @Test
    fun `suggestions the user moves as they are picked again keep their own reasons`() = withAutoplay {
        search()
        // Like the queue, so the same songs are picked again, for another reason.
        core.change { it.playNext(listOf(unqueued(2)), queue.source, clock)!!.book }
        val old = waiting.drop(1)
        val own = said(old)
        assertTrue("$own", own.any { it != null })
        asKept { old.forEach { item -> core.change { it.move(it.currentId!!, it.current!!.items.indexOfFirst { one -> one.uid == item.uid }, it.current!!.items.lastIndex) } } }
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.size == old.size + AUTOPLAY_SONGS }
        assertEquals(old.map { it.uid }, waiting.filter { it.placed }.map { it.uid })
        assertEquals(own, said(old))
    }

    @Test
    fun `the suggestions of a queue left as they are picked again keep their own reasons`() = withAutoplay {
        search()
        core.change { it.playNext(listOf(unqueued(2)), queue.source, clock)!!.book }
        val old = waiting.drop(1)
        val own = said(old)
        assertTrue("$own", own.any { it != null })
        val (left, other) = queue.id to unqueued(0)
        asKept { core.change { it.play(listOf(other), 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book } }
        plays(queue.index + 1, 45, left = false)
        until("Autoplay's songs in the other queue") { queue.id != left && waiting.size == AUTOPLAY_SONGS }
        assertEquals(old, core.book.value.queue(left)!!.run { items.drop(index + 1) })
        assertEquals(own, said(old, left))
        assertTrue(said(waiting).any { it != null })
    }

    @Test
    fun `a search is noticed even when the third skip is looked at only after the song kept`() = withAutoplay {
        repeat(2) { plays(queue.index + 1, 5) }
        looked()
        settled()
        val looks = CountDownLatch(1)
        put("library") { library ->
            {
                looks.await(20, TimeUnit.SECONDS)
                @Suppress("UNCHECKED_CAST")
                (library as () -> Library?)()
            }
        }
        plays(queue.index + 1, 5)
        plays(queue.index + 1, 45, left = false)
        val before = waiting
        looks.countDown()
        until("picked again") { waiting.none { it in before } }
        assertEquals(AUTOPLAY_SONGS, waiting.size)
    }

    @Test
    fun `suggestions the user moved, added or put back stay as the others are picked again`() = withAutoplay {
        val (moved, added, back) = waiting.takeLast(3)
        core.change { it.move(it.currentId!!, queue.items.indexOf(moved), queue.index + 5) }
        core.change { it.addTo(it.currentId!!, listOf(added.song))!!.book }
        val removed = core.edit { book -> book.remove(book.currentId!!, back.uid)!!.let { it.book to it } }!!
        core.change { it.putBack(removed.queueId, removed.item, removed.at, removed.order) }
        val before = waiting
        search()
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.none { it in before && !it.placed } }
        assertEquals(listOf(moved, added, back).map { it.uid }, waiting.take(3).map { it.uid })
        assertEquals(AUTOPLAY_SONGS, waiting.drop(3).count { !it.placed && it.suggested == Suggested.AUTOPLAY })
    }

    @Test
    fun `a move, a remove or a skip while the songs are picked again stands, and they are picked for the queue as it is then`() = withAutoplay {
        var old = emptyList<QueueItem>()
        /** A search ends on a song kept, and [change] comes as the new songs are drawn; then Up next is new but for [but]. */
        fun picks(said: String, but: Int = 0, change: (QueueBook) -> QueueBook) {
            search()
            asDrawn {
                old = waiting
                core.change(change)
            }
            plays(queue.index + 1, 45, left = false)
            until("$said, picked again") { old.isNotEmpty() && waiting.size == AUTOPLAY_SONGS + but && waiting.drop(but).none { it in old } }
        }
        picks("moved", but = 1) { it.move(it.currentId!!, it.current!!.items.lastIndex, it.current!!.index + 1) }
        assertEquals("the song moved is next", old.last().uid, waiting.first().uid)
        old = emptyList()
        picks("removed") { book -> book.removeUids(book.currentId!!, waiting.map { it.uid }) }
        assertEquals("none taken out comes back", emptySet<String>(), old.map { it.song.path }.toSet().intersect(waiting.map { it.song.path }.toSet()))
        old = emptyList()
        picks("skipped") { it.at(waiting.first().uid, clock) }
        assertEquals("the song skipped to plays", old.first().uid, queue.current!!.uid)
    }

    @Test
    fun `each change made while the songs are picked has them picked once more, and with the last one it ends`() = withAutoplay {
        search()
        val before = waiting
        val pickings = asDrawn(times = 6) { core.change { it.move(it.currentId!!, it.current!!.items.lastIndex, it.current!!.index + 1) } }
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.size == 6 + AUTOPLAY_SONGS && waiting.drop(6).none { it in before } }
        settled()
        assertEquals("six moves", 7, pickings.get())
        assertEquals(before.takeLast(6).map { it.uid }, waiting.take(6).map { it.uid })
    }

    @Test
    fun `with no new song found the waiting suggestions stay`() = withAutoplay {
        search()
        assertTrue(done { Lyrify.settings(app).update { now -> now.copy(suggestions = wide.fold(now.suggestions) { held, song -> held.never(song.ref, clock) }) } })
        val before = waiting.drop(1)
        val pickings = AtomicInteger()
        put("zone") { { pickings.incrementAndGet(); ZoneId.systemDefault() } }
        plays(queue.index + 1, 45, left = false)
        until("songs looked for") { pickings.get() > 0 }
        settled()
        assertEquals(before, waiting)
    }

    @Test
    fun `Undo of Not now after the suggestions were picked again puts the song back next, and it stays from then on`() = withAutoplay {
        val suggestions = SuggestionsGraph.suggestions(app)
        val song = waiting.last()
        val removed = core.edit { book -> book.remove(book.currentId!!, song.uid)!!.let { it.book to it } }!!
        assertTrue(done { suggestions.notNow(song.song) })
        fun found() {
            search()
            val before = waiting
            plays(queue.index + 1, 45, left = false)
            until("picked again") { waiting.none { it in before && !it.placed } }
        }
        found()
        assertTrue(done { suggestions.allow(song.song) })
        core.change { it.putBack(removed.queueId, removed.item, removed.at, removed.order) }
        assertEquals("put back next", song.uid, waiting.firstOrNull()?.uid)
        assertEquals(1, queue.items.count { it.song == song.song })
        core.change { it.move(it.currentId!!, queue.index + 1, queue.items.lastIndex) }
        found()
        assertEquals("still next, the others picked once more", song.uid, waiting.firstOrNull()?.uid)
    }

    @Test
    fun `Smart shuffle's waiting suggestions are picked again too, the queue's own songs in their order`() = withAutoplay {
        core.change { it.play((0 until 14).map { n -> wideSong(2, n).ref }, 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book.cycleShuffle(Random(7)).cycleShuffle(Random(7)) }
        until("Smart shuffle's songs") { waiting.any { it.suggested == Suggested.SMART_SHUFFLE } }
        search()
        val found = unqueued(1)
        core.change { it.playNext(listOf(found), queue.source, clock)!!.book }
        plays(queue.index + 1, 25, left = false)
        settled()
        val (mixed, own) = waiting.partition { it.suggested != null }
        assertTrue("set-up: suggestions wait", mixed.isNotEmpty())
        goesOn()
        until("picked again") { waiting.none { it in mixed } && waiting.any { it.suggested == Suggested.SMART_SHUFFLE } }
        assertEquals(own, waiting.filter { it.suggested == null })
    }

    /** Familiar, Mix or Discover chosen, as its sheet writes it. */
    private fun choose(adventure: Adventure) {
        val before = asks.get()
        assertTrue(done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(adventure = adventure)) } })
        until("$adventure looked at") { asks.get() > before }
    }

    @Test
    fun `Familiar, Mix or Discover chosen picks Autoplay's waiting songs again, twice in a row by the last one`() = withAutoplay {
        val playing = queue.current
        /** Up next is new and has as many of the queue's genre as the setting asks. */
        fun follows(said: String, others: Int, choice: () -> Unit) {
            val before = waiting
            choice()
            until("$said, picked again") { waiting.none { it in before } && genres(waiting)["Genre 2"] == AUTOPLAY_SONGS - others }
            val after = waiting
            settled()
            assertEquals("$said, once", after, waiting)
            assertEquals(AUTOPLAY_SONGS, after.size)
            assertEquals("the song playing", playing, queue.current)
        }
        follows("Familiar", others = 1) { choose(Adventure.FAMILIAR) }
        follows("Discover", others = 6) { choose(Adventure.DISCOVER) }
        follows("Mix", others = 3) { choose(Adventure.MIX) }
        follows("Familiar, then Discover", others = 6) {
            assertTrue(done { listOf(Adventure.FAMILIAR, Adventure.DISCOVER).all { chosen -> Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(adventure = chosen)) } } })
        }
        // What the user placed stays.
        core.change { it.move(it.currentId!!, it.current!!.items.lastIndex, it.current!!.index + 1) }
        val before = waiting
        choose(Adventure.MIX)
        until("Mix, picked again") { waiting.drop(1).none { it in before } }
        assertEquals(before.first(), waiting.firstOrNull())
    }

    @Test
    fun `20 songs wait at each setting also with no plays, no genres and many songs by the artist that leads`() {
        fun by(artist: String, n: Int, id: Long) = (0 until n).map { song("Music/$artist/Song $it.mp3", title = "$artist $it", artist = artist, id = id + it) }
        val kestrel = by("Kestrel", 26, 1)
        withAutoplay(kestrel + (0 until 150).flatMap { a -> by("Plain $a", 4, 100L + a * 4) }, queued = kestrel.take(1)) {
            val lengths = mutableListOf(Adventure.MIX to waiting.size)
            listOf(Adventure.FAMILIAR, Adventure.DISCOVER).forEach { chosen ->
                val before = waiting
                choose(chosen)
                until("$chosen, picked again") { waiting.none { it in before } }
                lengths += chosen to waiting.size
            }
            assertEquals(listOf(Adventure.MIX, Adventure.FAMILIAR, Adventure.DISCOVER).map { it to AUTOPLAY_SONGS }, lengths)
        }
    }

    @Test
    fun `Familiar, Mix or Discover chosen picks Smart shuffle's waiting songs again, and with nothing waiting none come`() = withAutoplay {
        core.change { it.play((0 until 14).map { n -> wideSong(2, n).ref }, 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book.cycleShuffle(Random(7)).cycleShuffle(Random(7)) }
        until("Smart shuffle's songs") { waiting.any { it.suggested == Suggested.SMART_SHUFFLE } }
        settled()
        val (mixed, own) = waiting.partition { it.suggested != null }
        // Autoplay off keeps no Smart shuffle song from being picked again.
        assertTrue(done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = false)) } })
        choose(Adventure.DISCOVER)
        until("picked again") { waiting.none { it in mixed } && waiting.any { it.suggested == Suggested.SMART_SHUFFLE } }
        assertEquals(own, waiting.filter { it.suggested == null })
        // At the queue's end with Autoplay off, and before its end with Autoplay on.
        listOf(2 to false, 0 to true).forEach { (at, autoplay) ->
            assertTrue(done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = autoplay)) } })
            core.change { it.play((10..12).map { n -> wideSong(2, n).ref }, at, QueueSource(SourceKind.PLAYLIST, "trip", "Road trip"), clock).book }
            settled()
            val none = queue.items
            val come = came {
                listOf(Adventure.FAMILIAR, Adventure.DISCOVER).forEach(::choose)
                settled()
            }
            assertEquals("Autoplay $autoplay", 0 to none, come to queue.items)
        }
    }

    @Test
    fun `nothing waiting is taken out in a live Camp, with Keep this mood on, or when the found song is skipped too`() = withAutoplay {
        @Suppress("UNCHECKED_CAST")
        val live = CampPart::class.java.getDeclaredField("_liveCamp").apply { isAccessible = true }.get(null) as MutableStateFlow<String?>
        /** A search and a song kept to 45 s leave what waited after that song. */
        fun stays(said: String) {
            search()
            val before = waiting.drop(1)
            plays(queue.index + 1, 45, left = false)
            looked()
            settled()
            assertEquals(said, before, waiting)
        }
        try {
            live.value = "made-up camp"
            stays("in a live Camp")
            val shared = waiting
            listOf(Adventure.DISCOVER, Adventure.MIX).forEach(::choose)
            settled()
            assertEquals("another setting in a live Camp", shared, waiting)
        } finally {
            live.value = null
        }
        core.change { it.moodOn() }
        stays("with Keep this mood on")
        core.change { it.moodOff() }
        search()
        val before = waiting.drop(1)
        plays(queue.index + 1, 20)
        looked()
        settled()
        assertEquals("when the found song is skipped too", before, waiting)
        // The search goes on, and the next song kept ends it.
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.none { it in before } && waiting.size == AUTOPLAY_SONGS }
    }

    @Test
    fun `Autoplay off or Repeat on during a search, and the waiting songs leave once and none come back`() = withAutoplay {
        val found = queue.index + 4
        search()
        assertTrue(done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = false)) } })
        until("Autoplay's songs gone") { waiting.isEmpty() }
        core.change { it.playNext(listOf(unqueued(1)), queue.source, clock)!!.book }
        assertEquals(found, queue.index + 1)
        val off = came {
            plays(found, 45, left = false)
            looked()
            settled()
        }
        assertEquals("Autoplay off", 0 to emptyList<QueueItem>(), off to waiting)

        assertTrue(done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = true)) } })
        until("Autoplay's songs again") { waiting.size == AUTOPLAY_SONGS }
        search()
        core.setRepeat(Repeat.ALL)
        until("Autoplay's songs gone again") { waiting.isEmpty() }
        core.change { it.playNext(listOf(unqueued(1)), queue.source, clock)!!.book }
        val repeating = came {
            plays(queue.index + 1, 45, left = false)
            looked()
            settled()
        }
        assertEquals("Repeat on", 0 to emptyList<QueueItem>(), repeating to waiting)
    }
}
