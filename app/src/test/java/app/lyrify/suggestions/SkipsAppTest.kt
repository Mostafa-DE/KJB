package app.lyrify.suggestions

import android.app.Application
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.test.core.app.ApplicationProvider
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.backup.BackupContents
import app.lyrify.backup.BackupSong
import app.lyrify.backup.Backups
import app.lyrify.backup.ImportBundle
import app.lyrify.backup.ImportKind
import app.lyrify.backup.ImportPlays
import app.lyrify.backup.ImportSong
import app.lyrify.backup.ImportUndo
import app.lyrify.backup.Imports
import app.lyrify.backup.Section
import app.lyrify.books.BooksGraph
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.overnight.AiLyrics
import app.lyrify.player.CampPart
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerConnection
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.Undo
import app.lyrify.settings.Adventure
import app.lyrify.settings.Settings
import app.lyrify.settings.SuggestionSettings
import app.lyrify.sound.Int8
import app.lyrify.sound.SongSound
import app.lyrify.sound.SoundData
import app.lyrify.sound.SoundStore
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.OfferBatch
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
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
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
 * A skip, and an import or a restore, on its way through the app's own objects: the play counter, plays.db, the app's
 * Suggestions, and its part of the playback service with the queue. Made-up names only.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SkipsAppTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val day = DAY_MS.toLong()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 150 artists of 4 songs, the genre by artist: more songs close to any one than a queue takes, whatever is drawn. */
    private val wider = (0 until 150).flatMap { a ->
        (0 until 4).map { n -> song("Music/Wide $a/Song $n.mp3", title = "Wide $a $n", artist = "Wide $a", album = "Wide $a", genre = "Genre ${a % 3}", id = 1_000L + a * 4 + n) }
    }

    /** The first 45 of them, for the queue's tests. */
    private val wide = wider.take(45 * 4)

    /** Song [n] of genre [genre], each by an artist of its own. */
    private fun wideSong(genre: Int, n: Int): Song = wide[(genre + 3 * n) * 4]

    private val songs = listOf("Copper Sky", "Harbour Glass", "Ember Road", "Paper Lantern").mapIndexed { n, title ->
        song("Music/Made up/$title.mp3", title = title, artist = "Artist $n", album = "Album $n", genre = "Indie folk", id = n + 1L)
    }

    private val tinBell = song("Music/Made up/Tin Bell.mp3", title = "Tin Bell", artist = "Artist 4", album = "Album 4", genre = "Indie folk", durationMs = 35_000, id = 5)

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
        val held = (listOf("db", "store", "counter", "stats", "interactions", "share").map { StatsGraph to it } + (SuggestionsGraph to "suggestions") + (AiLyrics to "runLog"))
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
    fun `a song skipped in the player half a day ago rests, and one whose rest is over is back, however many days it was skipped`() = afresh {
        val now = System.currentTimeMillis()
        until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
        // On four days, a month ago.
        for (n in 3L..6L) skipped(n, songs[3], now - (36 - n) * day)
        skipped(1, songs[2], now - Weights().skipRestMs - day)
        skipped(2, songs[1], now - day / 2)
        until("the plays kept") { StatsGraph.log(app).all()?.count { it.end?.how == PlayEnd.NEXT } == 6 }

        val more = done { SuggestionsGraph.suggestions(app).moreLike(Seed.OfSong(songs[0]), Basis.entries.toSet()) }

        assertEquals(setOf(songs[2].path, songs[3].path), more.picks.map { it.song.path }.toSet())
    }

    /** [song] played from [at] over [parts] of it one after the other, a seek between two, as the player tells it, then left as [how]. */
    private fun covered(id: Long, song: Song, at: Long, how: PlayEnd, vararg parts: LongRange, start: PlayStart = PlayStart(StartedBy.AUTO, SourceKind.ALBUM, false, null)) {
        val counter = StatsGraph.counter(app)
        var time = at
        counter.onEvent(PlayEvent.Started(id, song.ref, time, song.durationMs, start))
        counter.onEvent(PlayEvent.Position(id, song.ref, time, parts[0].first, playing = true))
        parts.forEachIndexed { i, part ->
            time += part.last - part.first
            val next = parts.getOrNull(i + 1)
            counter.onEvent(if (next == null) PlayEvent.Ended(id, song.ref, time, part.last, how) else PlayEvent.Seeked(id, song.ref, time, part.last, next.first))
        }
    }

    /** How many plays of [song] suggestions know when asked now. */
    private fun known(song: Song): Int = done { SuggestionsGraph.suggestions(app).taste()!!.songs[song.path]?.counted ?: 0 }

    /** The app with one play its suggestions have read, a day ago. */
    private fun oneRead() {
        until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
        covered(1, songs[0], System.currentTimeMillis() - day, PlayEnd.FINISHED, 0L..songs[0].durationMs)
        until("the play kept") { StatsGraph.log(app).all()?.count { it.end != null } == 1 }
        assertEquals("before", listOf(1, 0), listOf(known(songs[0]), known(songs[1])))
    }

    /** [count] plays of the second song up to 40 days ago, as another app's file has them. */
    private fun import(count: Int = 5): ImportUndo = done {
        val plays = ImportBundle(plays = listOf(ImportPlays(ImportSong(songs[1].path, songs[1].path), count, System.currentTimeMillis() - 40 * day)))
        Imports.apply(app, Imports.plan(app, plays), setOf(ImportKind.PLAYS), untitled = "", queueName = { "" }, reserved = emptySet())!!.undo
    }

    @Test
    fun `suggestions know the plays an import brought when they are asked next`() = afresh {
        oneRead()
        import()
        assertEquals(5, known(songs[1]))
    }

    @Test
    fun `the first Weekly mix after an import goes by the plays it brought, though For you was looked at just before`() = afresh {
        until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
        assertEquals("nothing played yet", emptySet<Bucket>(), done { SuggestionsGraph.suggestions(app).forYou() }.map { it.bucket }.toSet() - Bucket.DISCOVER)
        import(count = 25)
        val mix = done { SuggestionsGraph.suggestions(app).weekly() } as? WeeklyMix.Made
        assertEquals(listOf(songs[1].path to Bucket.FAMILIAR), mix?.picks?.map { it.song.path to it.bucket }?.filter { it.second != Bucket.DISCOVER })
    }

    @Test
    fun `suggestions know that an import was undone when they are asked next`() = afresh {
        oneRead()
        val undo = import()
        assertEquals("imported", 5, known(songs[1]))
        assertTrue(done { Imports.undo(app, undo) })
        assertEquals(0, known(songs[1]))
    }

    @Test
    fun `suggestions know the plays a restore brought when they are asked next`() = afresh {
        oneRead()
        val at = System.currentTimeMillis() - 40 * day
        val backup = BackupContents(at, "4.7.0", songs = listOf(songs[1].run { BackupSong(path, title, artist, album, durationMs) }), plays = List(5) { LoggedPlay(songs[1].ref, at - it * day, songs[1].durationMs, counted = true) })
        assertEquals(listOf(Section.PLAYS), done { Backups.restore(app, Backups.plan(app, backup), setOf(Section.PLAYS), huddleBack = false) }.restored)
        assertEquals(5, known(songs[1]))
    }

    @Test
    fun `how much of its song a play covered decides, alike in the whole log, in the plays read since and for Keep this mood`() = afresh(songs + tinBell) {
        val (half, sampled, most) = songs.drop(1)
        val suggestions = SuggestionsGraph.suggestions(app)
        until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
        for (time in 1..2) {
            val at = System.currentTimeMillis() - (3 - time) * 20 * 60_000L
            // Its first half, most of it once more, then its last second.
            covered(time * 10L, half, at, PlayEnd.FINISHED, 0L..100_000L, 20_000L..100_000L, 199_000L..200_000L)
            covered(time * 10L + 1, sampled, at + 300_000, PlayEnd.NEXT, 0L..10_000L, 180_000L..190_000L)
            covered(time * 10L + 2, most, at + 400_000, PlayEnd.NEXT, 35_000L..199_000L, 15_000L..23_000L)
            covered(time * 10L + 3, tinBell, at + 620_000, PlayEnd.NEXT, 1_500L..15_000L, 16_000L..31_000L)
            until("the plays kept") { StatsGraph.log(app).all()?.count { it.end != null } == 4 * time }

            // Worked out over the plays just read: the whole log the first time, those since then the second.
            done { suggestions.health(again = true) }
            val tastes = done { suggestions.taste()!!.songs }
            fun said(song: Song) = tastes.getValue(song.path).run { listOf(heardFully, earlySkips) }
            assertEquals("half of it twice is not heard through", listOf(0, 0), said(half))
            assertEquals("two samples of it are an early skip", listOf(0, time), said(sampled))
            assertEquals("most of it is heard through, wherever it was left", listOf(time, 0), said(most))
            assertEquals("most of 35 seconds is heard through and no skip", listOf(time, 0), said(tinBell))
            assertEquals(listOf(0.0, 0.0, time.toDouble(), time.toDouble()), listOf(half, sampled, most, tinBell).map { tastes.getValue(it.path).love })
        }
        val plays = done { StatsGraph.log(app).all()!! }.takeLast(4)
        assertEquals(listOf(null, Heard.EARLY_SKIP, Heard.KEPT, Heard.KEPT), plays.map { play -> done { suggestions.moodEvent(play, play.startedAt) }?.heard })
        val more = done { suggestions.moreLike(Seed.OfSong(songs[0]), Basis.entries.toSet()) }
        assertEquals("the song sampled rests", setOf(half.path, most.path, tinBell.path), more.picks.map { it.song.path }.toSet())
    }

    @Test
    fun `two months on every song has a kind by how it was heard, a favourite never played too, and none heard is called new`() {
        fun by(artist: String, n: Int) = song("Music/Made up/Heard $n.mp3", title = "Heard $n", artist = artist, id = 50L + n)
        val (camp, shuffled, lately, chosen, heart) = listOf("Kestrel", "Mira Solen", "Odile Marsh", "Bexley Rowe", "Halden").mapIndexed { n, artist -> by(artist, n) }
        val never = by("Mara Quinn", 5)
        val (often, again) = listOf(by("Kestrel", 6), by("Kestrel", 7))
        afresh(listOf(camp, shuffled, lately, chosen, heart, never, often, again)) {
            val now = System.currentTimeMillis()
            val lists = LibraryGraph.playlists(app)
            var id = 0L
            fun heard(song: Song, ago: Int, by: StartedBy, source: SourceKind, shuffle: Boolean = false, more: Long = 0) =
                covered(++id, song, now - ago * day + more, PlayEnd.FINISHED, 0L..song.durationMs, start = PlayStart(by, source, shuffle, null))
            until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
            try {
                done { lists.update { it.favourite(listOf(heart.ref), favourite = true) } }
                heard(shuffled, 63, StartedBy.AUTO, SourceKind.SONGS, shuffle = true)
                for (ago in listOf(62, 61)) {
                    heard(shuffled, ago, StartedBy.AUTO, SourceKind.SONGS, shuffle = true)
                    heard(shuffled, ago, StartedBy.NEXT, SourceKind.SONGS, shuffle = true, more = 1_000_000)
                    heard(camp, ago, StartedBy.PICKED, SourceKind.CAMP, more = 2_000_000)
                    heard(chosen, ago, StartedBy.PICKED, SourceKind.SONGS, more = 3_000_000)
                }
                repeat(2) { heard(lately, 2, StartedBy.AUTO, SourceKind.CAMP, more = it * 1_000_000L) }
                // Enough since that none of them was played lately.
                repeat(RECENT_PLAYS) { heard(if (it % 2 == 0) often else again, 1, StartedBy.PICKED, SourceKind.SONGS, more = it * 300_000L) }
                // On a second day too, so Kestrel is one played a lot.
                heard(again, 3, StartedBy.PICKED, SourceKind.SONGS)
                until("the plays kept") { StatsGraph.log(app).all()?.count { it.end != null } == id.toInt() }

                val picks = done { SuggestionsGraph.suggestions(app).forYou() }.associate { it.song.title to (it.bucket to it.reason) }

                // The last two, just heard, come too, as the others don't fill the list.
                val kinds = mapOf(
                    camp to Bucket.DISCOVER, shuffled to Bucket.REDISCOVER, lately to Bucket.DISCOVER, never to Bucket.DISCOVER, chosen to Bucket.REDISCOVER, heart to Bucket.FAMILIAR,
                    often to Bucket.FAMILIAR, again to Bucket.FAMILIAR,
                )
                assertEquals(kinds.mapKeys { it.key.title }, picks.mapValues { it.value.first })
                assertEquals(listOf(Reason.MoreFrom("Kestrel"), Reason.Favourite), listOf(camp, heart).map { picks.getValue(it.title).second })
                assertTrue("$picks", listOf(shuffled, chosen).all { picks.getValue(it.title).second is Reason.NotSince })
            } finally {
                done { lists.update { it.favourite(listOf(heart.ref), favourite = false) } }
            }
        }
    }

    @Test
    fun `a song begun before, were it for a moment, is never called new in For you, one never begun is`() {
        fun by(artist: String, n: Int) = song("Music/Made up/Begun $n.mp3", title = "Begun $n", artist = artist, id = 90L + n)
        // Of an artist each, as For you keeps an artist's songs apart.
        val artists = listOf("Kestrel", "Mira Solen", "Odile Marsh")
        val (left, skipped, never) = artists.mapIndexed { n, artist -> by(artist, n) }
        val other = by("Halden", 3)
        val often = artists.flatMapIndexed { n, artist -> List(2) { by(artist, 4 + 2 * n + it) } }
        afresh(listOf(left, skipped, never, other) + often) {
            val now = System.currentTimeMillis()
            var id = 0L
            fun begun(song: Song, at: Long, how: PlayEnd, until: Long) = covered(++id, song, at, how, 0L..until, start = PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null))
            until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
            begun(left, now - 62 * day, PlayEnd.NEXT, 40_000)
            begun(skipped, now - 61 * day, PlayEnd.NEXT, 3_000)
            begun(other, now - 60 * day, PlayEnd.NEXT, 40_000)
            // The three are played a lot, by two songs each that were just heard.
            often.forEachIndexed { i, song -> begun(song, now - 3 * day + i * 300_000L, PlayEnd.FINISHED, song.durationMs) }
            repeat(RECENT_PLAYS) { i -> often[i % often.size].let { begun(it, now - day + i * 300_000L, PlayEnd.FINISHED, it.durationMs) } }
            until("the plays kept") { StatsGraph.log(app).all()?.count { it.end != null } == id.toInt() }

            val said = done { SuggestionsGraph.suggestions(app).forYou() }.associate { it.song.title to it.reason }

            assertEquals(mapOf(left to Reason.MoreFrom("Kestrel"), skipped to Reason.MoreFrom("Mira Solen"), never to Reason.NewFrom("Odile Marsh"), other to null).mapKeys { it.key.title }, said - often.map { it.title }.toSet())
        }
    }

    @Test
    fun `a song tapped after one heard to the end comes with it, one after a song skipped or by itself does not, and nothing is said of it`() {
        val made = listOf("Kestrel", "Mira Solen", "Odile Marsh", "Bexley Rowe", "Halden", "Mara Quinn", "Auk Lane")
            .mapIndexed { n, artist -> song("Music/Made up/After $n.mp3", title = "After $n", artist = artist, id = 70L + n) }
        val (seed, tapped, cameOn, shuffled, camp) = made
        val (left, afterLeft) = made.drop(5)
        afresh(made) {
            val now = System.currentTimeMillis()
            var id = 0L
            until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
            for (ago in listOf(3, 2)) {
                val nexts = listOf(
                    Triple(seed, tapped, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null)),
                    Triple(seed, cameOn, PlayStart(StartedBy.AUTO, SourceKind.ALBUM, false, null)),
                    Triple(seed, shuffled, PlayStart(StartedBy.AUTO, SourceKind.SONGS, true, null)),
                    Triple(seed, camp, PlayStart(StartedBy.PICKED, SourceKind.CAMP, false, null)),
                    Triple(left, afterLeft, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null)),
                )
                nexts.forEachIndexed { i, (first, next, start) ->
                    val at = now - ago * day + i * 3 * 3_600_000L
                    val leftAt = if (first == left) 60_000L else first.durationMs
                    covered(++id, first, at, if (first == left) PlayEnd.JUMP else PlayEnd.FINISHED, 0L..leftAt)
                    covered(++id, next, at + leftAt, PlayEnd.FINISHED, 0L..next.durationMs, start = start)
                }
            }
            until("the plays kept") { StatsGraph.log(app).all()?.count { it.end != null } == id.toInt() }
            fun with(song: Song) = done { SuggestionsGraph.suggestions(app).moreLike(Seed.OfSong(song), setOf(Basis.TOGETHER)) }.picks.map { it.song.title to it.reason }
            assertEquals(listOf(tapped.title to null), with(seed))
            assertEquals(emptyList<Any>(), with(left))
        }
    }

    /** [wider], its genres of one family: sound keeps to one. */
    private val family = wider.map { it.copy(genre = "${it.genre} rock") }

    @Test
    fun `the sounds the analysis kept bring songs into the app's own queue, and without them or with their file broken Autoplay goes on`() = afresh(family) {
        until("the library read") { LibraryGraph.repository(app).state.value is LibraryState.Ready }
        val log = AiLyrics.runLog(app)
        File(app.filesDir, "ai-run.log").delete()
        val file = File(app.filesDir, "sound/sound.bin").apply { delete() }
        val queue = QueueBook().play(listOf(family[0].ref), 0, QueueSource(SourceKind.PLAYLIST, "trip", "Road trip"), 0).book.current!!
        fun reasons(times: Int = 30) = List(times) {
            val put = done { SuggestionsGraph.suggestions(app).feed(queue, Repeat.OFF, autoplay = true) }.single().songs
            assertEquals(AUTOPLAY_SONGS, put.size)
            said(put.mapIndexed { i, (_, song) -> QueueItem(100L + i, song) }, queue.id)
        }.flatten()
        fun again() = SuggestionsGraph.javaClass.getDeclaredField("suggestions").apply { isAccessible = true }.set(SuggestionsGraph, null)
        val soundsLike = Reason.SoundsLike(family[0].path)

        assertEquals("never analysed", 0, reasons(times = 3).count { it is Reason.SoundsLike })
        again()
        assertEquals("KJB started again", 0, reasons(times = 3).count { it is Reason.SoundsLike })

        val sounds = madeSounds(family, much = 2.0) { it.artist!!.substringAfter(' ').toInt() % 11 }
        val kept = SoundData(songs = family.associate { song ->
            val point = sounds.getValue(song.path)
            val mood = floatArrayOf(point.valence.toFloat(), point.arousal.toFloat())
            song.path to Int8.of(point.vector).let { SongSound(song.modifiedAt, song.sizeBytes, it.code, it.scale, av = mood + mood) }
        })
        assertTrue("set-up", SoundStore(file) {}.write(kept))
        // A write that was cut short lies beside it.
        File(file.path + ".part").writeText("made up")
        val heard = reasons().filterIsInstance<Reason.SoundsLike>()
        assertTrue("$heard", heard.isNotEmpty() && heard.all { it == soundsLike })
        again()
        reasons(times = 1)

        file.writeText("made up")
        file.setLastModified(System.currentTimeMillis() + 60_000)
        assertEquals("broken", 0, reasons(times = 3).count { it is Reason.SoundsLike })
        // One line each time the answer is another, none while nothing was analysed, and nothing in it but that.
        assertEquals(
            listOf("speaks, 900 pairs", "silent, 0 pairs").map { "Suggestions by sound: $it" },
            log.tail(100).map { it.substring("12-29 07:30:00 ".length) },
        )
        // The AI's log opens on few phones: the phone's own has a line each time it was worked out.
        assertEquals(
            listOf("speaks, 900 pairs", "speaks, 900 pairs", "silent, 0 pairs").map { "Suggestions by sound: $it" },
            ShadowLog.getLogsForTag(LOG_TAG).map { it.msg }.filter { "by sound" in it },
        )
    }

    // The queue after a search

    private val core get() = PlayerGraph.core(app)
    private val queue get() = checkNotNull(core.book.value.current)
    private val waiting get() = queue.items.drop(queue.index + 1)

    /** A song of [genre] that is not in the queue: Autoplay's songs are drawn, so any other may be there already. */
    private fun unqueued(genre: Int): SongRef = (0 until 15).map { wideSong(genre, it).ref }.first { song -> queue.items.none { it.song == song } }

    /** A song that at most 2 of the 5 waiting songs not close to the queue go with: none of the queue's genre, of the other two the one that fewer have. */
    private fun apart(): SongRef = unqueued((0..1).minBy { genre -> genres(waiting)["Genre $genre"] ?: 0 })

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
            // No song is chosen yet: the core outlives a test, and the uids begin anew.
            core.takeMove(0)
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
    private fun plays(index: Int, seconds: Int, left: Boolean = true, by: StartedBy = StartedBy.NEXT) {
        if (by == StartedBy.PICKED) core.switch { it.jump(it.currentId!!, index, clock) } else core.change { it.jump(it.currentId!!, index, clock).book }
        val counter = StatsGraph.counter(app)
        playing?.let { (song, at) -> counter.onEvent(PlayEvent.Ended(playId, song, clock, at, PlayEnd.NEXT)) }
        val song = queue.current!!.song
        val id = ++playId
        counter.onEvent(PlayEvent.Started(id, song, clock, 200_000, PlayStart(by, SourceKind.PLAYLIST, false, null, suggested = queue.current!!.suggested, queue = queue.id)))
        (0..seconds step 5).forEach { counter.onEvent(PlayEvent.Position(id, song, clock + it * 1_000L, it * 1_000L, playing = left || it < seconds)) }
        clock += seconds * 1_000L
        if (left) counter.onEvent(PlayEvent.Ended(id, song, clock, seconds * 1_000L, PlayEnd.NEXT))
        playing = if (left) null else song to seconds * 1_000L
        until("${song.path} in the log") { StatsGraph.log(app).all()!!.any { it.song == song && it.heardMs == seconds * 1_000L && (it.end != null) == left } }
    }

    /** The song kept goes on to [to], and is paused there. */
    private fun goesOn(to: Long = 30_000) {
        val (song, at) = playing!!
        val counter = StatsGraph.counter(app)
        counter.onEvent(PlayEvent.Position(playId, song, clock, at, playing = true))
        clock += to - at
        counter.onEvent(PlayEvent.Position(playId, song, clock, to, playing = false))
        playing = song to to
    }

    /** [songs] wait as Autoplay's in the place of what waited, so that how many of them go with a song is known. */
    private fun waits(songs: List<Song>) {
        core.change { book -> book.removeUids(book.currentId!!, waiting.map { it.uid }).let { it.suggest(it.currentId!!, songs.map { song -> queue.current!!.uid to song.ref }, Suggested.AUTOPLAY) } }
        assertEquals("set-up", songs.map { it.ref }, waiting.map { it.song })
    }

    /** The phone's clock two days ahead for [during], then right again. */
    private fun whileAhead(during: () -> Unit) {
        val ahead: () -> Long = { System.currentTimeMillis() + 2 * day }
        var right: Any = ahead
        put("clock") { own ->
            right = own
            ahead
        }
        clock += 2 * day
        during()
        // A look at For you, say, so that the log is read with these plays in it.
        done { SuggestionsGraph.suggestions(app).taste() }
        settled()
        clock -= 2 * day
        put("clock") { right }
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
    fun `with three artists on the phone Autoplay brings a whole batch, and the next as its last song plays`() {
        val few = List(60) { song("Music/Few ${it % 3}/Song $it.mp3", title = "Few $it", artist = "Few ${it % 3}", album = "Few ${it % 3}", id = 9_000L + it) }
        withAutoplay(few, few.take(1)) {
            assertEquals(AUTOPLAY_SONGS, waiting.size)
            core.change { it.jump(it.currentId!!, it.current!!.items.lastIndex, clock).book }
            until("the next batch") { waiting.isNotEmpty() }
            assertEquals(AUTOPLAY_SONGS, waiting.size)
        }
    }

    // A song the user swipes out

    /** The songs of a small phone, each by an artist of its own. */
    private fun small(n: Int) = List(n) { song("Music/Small/Song $it.mp3", title = "Small $it", artist = "Small $it", id = 8_000L + it) }

    private val page by lazy { PlayerConnection(app, core, LibraryGraph.repository(app), scope, BooksGraph.store(app)) }

    /** The queue page's rows of [items] swiped out, each with its Undo. */
    private fun swipe(items: List<QueueItem>): List<Undo> = items.map { page.remove(queue.id, it.uid)!! }

    private fun paths(items: List<QueueItem>) = items.map { it.song.path }.toSet()

    private fun autoplay(on: Boolean) {
        val before = asks.get()
        assertTrue(done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = on)) } })
        until("Autoplay on: $on") { if (on) asks.get() > before else waiting.isEmpty() }
        settled()
    }

    @Test
    fun `a suggestion the user swipes out stays out as the others are picked again, until its Undo`() {
        val few = small(AUTOPLAY_SONGS + 1)
        withAutoplay(few, few.take(1)) {
            val all = paths(waiting)
            assertEquals("set-up", AUTOPLAY_SONGS, all.size)
            val out = waiting.take(3)
            val undo = swipe(out).last()
            val left = all - paths(out)
            settled()
            assertEquals("swiped out", left, paths(waiting))
            choose(Adventure.DISCOVER)
            settled()
            assertEquals("another setting", left, paths(waiting))
            autoplay(false)
            autoplay(true)
            assertEquals("those Autoplay took along come again", left, paths(waiting))
            undo.undo()
            autoplay(false)
            autoplay(true)
            assertEquals("the one put back too", left + out.last().song.path, paths(waiting))
        }
    }

    @Test
    fun `a suggestion the user swipes out is not in the next batch either`() {
        val few = small(2 * AUTOPLAY_SONGS + 1)
        withAutoplay(few, few.take(1)) {
            val first = paths(waiting)
            swipe(waiting.take(3))
            core.change { it.jump(it.currentId!!, it.current!!.items.lastIndex, clock).book }
            until("the next batch") { waiting.isNotEmpty() }
            assertEquals(few.drop(1).map { it.path }.toSet() - first, paths(waiting))
        }
    }

    @Test
    fun `with every suggestion swiped out none comes, but in another queue they do`() {
        val few = small(4)
        withAutoplay(few, few.take(1)) {
            swipe(waiting)
            settled()
            assertEquals(emptySet<String>(), paths(waiting))
            core.switch { it.play(few.take(1).map { song -> song.ref }, 0, queue.source, clock) }
            settled()
            assertEquals(few.drop(1).map { it.path }.toSet(), paths(waiting))
        }
    }

    @Test
    fun `a suggestion of Smart shuffle's the user swipes out does not come straight back`() {
        val few = small(13)
        withAutoplay(few, few.take(12)) {
            autoplay(false)
            core.change { it.jump(it.currentId!!, 0, clock).book.cycleShuffle(Random(7)).cycleShuffle(Random(7)) }
            until("Smart shuffle's song") { waiting.any { it.suggested == Suggested.SMART_SHUFFLE } }
            swipe(waiting.filter { it.suggested != null })
            settled()
            assertEquals(few.take(12).map { it.path }.toSet(), paths(queue.items))
        }
    }

    @Test
    fun `a song picked again after a search says the song found, in the file before it comes in`() = withAutoplay {
        search()
        val found = unqueued(1)
        core.change { it.playNext(listOf(found), queue.source, clock)!!.book }
        val before = waiting
        assertTrue("set-up: they say the queue's last songs", said(before).any { it is Reason.SameGenreAs })
        var asTheyCame = ""
        scope.launch(Dispatchers.Unconfined) {
            core.book.first { book -> book.current!!.run { items.drop(index + 1) }.let { now -> now.isNotEmpty() && now.none { it in before } } }
            asTheyCame = reasonsFile.readText()
        }
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.isNotEmpty() && waiting.none { it in before } }
        val why = said(waiting)
        val close = waiting.filterIndexed { i, _ -> why[i] == Reason.SameGenreAs(found.path) || why[i] == Reason.SameArtistAs(found.path) }
        assertTrue("${close.size}", close.size >= 14)
        assertEquals("no other song is named", close.size, why.count { it is Reason.SameGenreAs || it is Reason.SameArtistAs })
        assertEquals(mapOf("Genre 1" to close.size), genres(close))
        close.forEach { item ->
            assertTrue(asTheyCame, Regex("\\{\"path\":\"${Regex.escape(item.song.path)}\",\"id\":\\d+,\"why\":\\{\"type\":\"same_(genre|artist)_as\",\"song\":\"${Regex.escape(found.path)}\"").containsMatchIn(asTheyCame))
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

    // What was offered, and what became of it

    /** The offers kept, by batch: each one's song, outcome and whether it is close; a played one is in the log at the time it names, once. */
    private fun offers(): List<List<Triple<String, String?, Boolean>>> {
        val sql = "SELECT o.batch, s.path, o.outcome, o.close, o.played_at, count(p.started_at) FROM offers AS o LEFT JOIN offer_songs AS s ON s.batch = o.batch AND s.n = o.n LEFT JOIN plays AS p ON p.path = s.path AND p.started_at = o.played_at GROUP BY o.batch, s.path"
        return StatsGraph.db(app).readableDatabase.rawQuery(sql, null).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    assertEquals(rows.getString(1), if (rows.getString(2) == "played") 1 else 0, rows.getInt(5))
                    add(rows.getLong(0) to Triple(rows.getString(1), rows.getString(2), rows.getInt(3) == 1))
                }
            }
        }.groupBy({ it.first }, { it.second }).toSortedMap().values.toList()
    }

    private fun batches(): List<String> =
        StatsGraph.db(app).readableDatabase.rawQuery("SELECT surface || ' ' || queue || ' ' || setting FROM offer_batches ORDER BY id", null).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    @Test
    fun `the songs Autoplay puts in are kept, the ones played marked with their play, tapped or come to, and the ones that made way as replaced`() = withAutoplay {
        until("the first ones kept") { offers().size == 1 }
        val first = waiting
        assertEquals(paths(first), offers()[0].map { it.first }.toSet())
        assertEquals(listOf("autoplay ${queue.id} mix"), batches())
        // As many as the setting says, all of the genre that leads: one not drawn as close may be of it too.
        assertEquals("drawn as close ones", 15, offers()[0].count { it.third })
        assertEquals(setOf("Genre 2"), offers()[0].filter { it.third }.map { offer -> wide.single { it.path == offer.first }.genre }.toSet())
        assertEquals(setOf(null), offers()[0].map { it.second }.toSet())
        // One come to, one tapped past the next, one come to: skips, so a search.
        val gone = listOf(waiting[0], waiting[3], waiting[4])
        gone.forEach { item -> plays(queue.items.indexOf(item), 5) }
        core.change { it.playNext(listOf(unqueued(1)), queue.source, clock)!!.book }
        val ahead = waiting.drop(1)
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.none { it in ahead } }
        settled()
        assertEquals("the batch picked again is kept", 2, offers().size)
        val left = first.subList(1, 3)
        assertEquals(paths(gone), offers()[0].filter { it.second == "played" }.map { it.first }.toSet())
        assertEquals(paths(ahead), offers()[0].filter { it.second == "replaced" }.map { it.first }.toSet())
        assertEquals("passed over: never reached", paths(left), offers()[0].filter { it.second == null }.map { it.first }.toSet())
        assertEquals(paths(waiting), offers()[1].map { it.first }.toSet())
        assertEquals(setOf(null), offers()[1].map { it.second }.toSet())
    }

    @Test
    fun `an offered song is kept with its kind, and the batch with its time`() = withAutoplay {
        until("the first ones kept") { offers().size == 1 }
        // A few heard to the end three times, 40 days ago, and often another since: they are not just heard.
        (0..9).forEach { n -> repeat(3) { covered(1_000L + n * 10 + it, wideSong(2, n), System.currentTimeMillis() - (40 + it) * day, PlayEnd.FINISHED, 0L..200_000L) } }
        repeat(60) { covered(2_000L + it, wideSong(2, 12), System.currentTimeMillis() - 2 * day - it * 600_000L, PlayEnd.FINISHED, 0L..200_000L) }
        until("the plays kept") { StatsGraph.log(app).all()?.count { it.end?.how == PlayEnd.FINISHED } == 90 }
        // As an import tells it: plays that old are read only with the whole log.
        SuggestionsGraph.changed(null)
        val before = System.currentTimeMillis()
        choose(Adventure.FAMILIAR)
        until("picked again and kept") { offers().size == 2 }
        settled()
        val taste = done { SuggestionsGraph.suggestions(app).taste()!! }
        val db = StatsGraph.db(app).readableDatabase
        val kinds = db.rawQuery("SELECT s.path, o.kind FROM offers AS o JOIN offer_songs AS s ON s.batch = o.batch AND s.n = o.n WHERE o.batch = (SELECT max(id) FROM offer_batches)", null).use { rows ->
            buildMap { while (rows.moveToNext()) put(rows.getString(0), rows.getString(1)) }
        }
        assertEquals(kinds.keys.associateWith { bucketOf(taste, it).name.lowercase() }, kinds)
        assertEquals("set-up", setOf("familiar", "discover"), kinds.values.toSet())
        val at = db.rawQuery("SELECT max(at) FROM offer_batches", null).use { it.moveToFirst(); it.getLong(0) }
        assertTrue("$at", at in before..System.currentTimeMillis())
    }

    @Test
    fun `Smart shuffle's songs are kept as its own, under the setting they were picked by`() = withAutoplay {
        until("Autoplay's kept") { offers().size == 1 }
        val before = waiting
        done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(adventure = Adventure.DISCOVER)) } }
        until("picked again under Discover") { waiting.none { it in before } }
        settled()
        assertEquals(listOf("autoplay ${queue.id} mix", "autoplay ${queue.id} discover"), batches())
        assertEquals("drawn as close ones, the setting's 10", 10, offers()[1].count { it.third })
        core.change { it.play((0 until 14).map { n -> wideSong(2, n).ref }, 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book.cycleShuffle(Random(7)).cycleShuffle(Random(7)) }
        until("Smart shuffle's kept") { batches().size == 3 }
        assertEquals("smart_shuffle ${queue.id} discover", batches()[2])
        assertEquals(paths(waiting.filter { it.suggested == Suggested.SMART_SHUFFLE }), offers()[2].map { it.first }.toSet())
    }

    @Test
    fun `Smart shuffle's and Autoplay's songs picked again in one go all go in, each kept once under the one that brought it`() {
        // None to spare: the one playing, 6 added, 5 among them, 20 after them.
        val made = List(32) { song("Music/Lone $it.mp3", artist = "Lone $it", id = it + 1L) }
        withAutoplay(made, queued = made.take(1)) {
            core.change { it.play(listOf(made[0].ref), 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book.cycleShuffle(Random(7)).cycleShuffle(Random(7)) }
            until("Autoplay's kept in both queues") { offers().size == 2 && waiting.size == AUTOPLAY_SONGS }
            val own = made.map { it.ref }.filter { song -> queue.items.none { it.song == song } }.take(6)
            core.change { it.addTo(it.currentId!!, own)!!.book }
            settled()
            assertEquals("set-up: Autoplay's wait before them", AUTOPLAY_SONGS, waiting.indexOfFirst { it.song == own[0] })
            choose(Adventure.DISCOVER)
            until("picked again and kept") { offers().size > 2 }
            settled()
            val (mixed, after) = listOf(Suggested.SMART_SHUFFLE, Suggested.AUTOPLAY).map { by -> waiting.filter { it.suggested == by } }
            assertEquals("Autoplay's", AUTOPLAY_SONGS, after.size)
            assertEquals("Smart shuffle's, one after each of the queue's own but the last", own.size - 1, mixed.size)
            assertEquals(own, waiting.filter { it.suggested == null }.map { it.song })
            assertEquals("picked in one go", listOf("smart_shuffle", "autoplay"), batches().drop(2).map { it.substringBefore(' ') })
            assertEquals(listOf(mixed, after).map { items -> items.map { it.song.path }.sorted() }, offers().drop(2).map { batch -> batch.map { it.first }.sorted() })
        }
    }

    @Test
    fun `a song of Smart shuffle's that waits goes in with Autoplay's when they are picked again and it is among them`() {
        // None to spare: the one playing, one of Smart shuffle's, the queue's last, and 19 of Autoplay's.
        val made = List(22) { song("Music/Lone $it.mp3", artist = "Lone $it", id = it + 1L) }
        withAutoplay(made, queued = made.take(1)) {
            until("the first ones kept") { offers().size == 1 }
            core.change { own ->
                val book = own.play(listOf(made[0].ref, made[21].ref), 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book.cycleShuffle(Random(7)).cycleShuffle(Random(7))
                val (first, last) = book.current!!.items.map { it.uid }
                book.suggest(book.currentId!!, listOf(first to made[1].ref), Suggested.SMART_SHUFFLE).suggest(book.currentId!!, made.subList(2, 21).map { last to it.ref }, Suggested.AUTOPLAY)
            }
            settled()
            assertEquals("set-up", listOf(Suggested.SMART_SHUFFLE, null) + List(19) { Suggested.AUTOPLAY }, waiting.map { it.suggested })
            choose(Adventure.DISCOVER)
            until("picked again and kept") { offers().size == 2 }
            settled()
            assertEquals("after the queue's own", listOf(null) + List(AUTOPLAY_SONGS) { Suggested.AUTOPLAY }, waiting.map { it.suggested })
            assertEquals(paths(waiting.drop(1)), offers()[1].map { it.first }.toSet())
        }
    }

    @Test
    fun `Autoplay's waiting songs go too when, picked again, Smart shuffle brings some and Autoplay none`() {
        // None to spare: the one playing, the queue's 6 to come, and 5 that Smart shuffle has places for among them.
        val made = List(12) { song("Music/Lone $it.mp3", artist = "Lone $it", id = it + 1L) }
        withAutoplay(made, queued = made.take(1)) {
            core.change { own ->
                val book = own.play(made.take(7).map { it.ref }, 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book.cycleShuffle(Random(7)).cycleShuffle(Random(7))
                val last = book.current!!.items.last().uid
                book.suggest(book.currentId!!, made.drop(7).map { last to it.ref }, Suggested.AUTOPLAY)
            }
            settled()
            val (before, own) = waiting.partition { it.suggested != null }
            assertEquals("set-up", List(6) { null } + List(5) { Suggested.AUTOPLAY }, waiting.map { it.suggested })
            choose(Adventure.DISCOVER)
            settled()
            assertEquals("picked again", listOf(Suggested.SMART_SHUFFLE to 5), waiting.mapNotNull { it.suggested }.groupingBy { it }.eachCount().toList())
            assertEquals("the same songs, there is no other", paths(before), paths(waiting.filter { it.suggested != null }))
            assertEquals("the queue's own", own, waiting.filter { it.suggested == null })
        }
    }

    @Test
    fun `songs drawn that never went in are not kept as offered`() = withAutoplay {
        until("the first ones kept") { offers().size == 1 }
        search()
        val before = waiting
        val pickings = asDrawn(times = 2) { core.change { it.move(it.currentId!!, it.current!!.items.lastIndex, it.current!!.index + 1) } }
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.size == 2 + AUTOPLAY_SONGS && waiting.drop(2).none { it in before } }
        settled()
        assertEquals(3, pickings.get())
        assertEquals(listOf(paths(waiting.drop(2))), offers().drop(1).map { batch -> batch.map { it.first }.toSet() })
    }

    @Test
    fun `a song Smart shuffle drew for a place that is gone by then is not kept as offered`() = withAutoplay {
        until("Autoplay's kept") { offers().size == 1 }
        // As they are drawn six songs leave the queue and six others come: as long as before, so they are not drawn anew.
        val pickings = asDrawn {
            core.change { book ->
                val ahead = book.current!!.run { items.drop(index + 1).take(6) }
                book.removeUids(book.currentId!!, ahead.map { it.uid }).addTo(book.currentId!!, (0 until 6).map { wideSong(0, it).ref })!!.book
            }
        }
        core.change { it.play((0 until 14).map { n -> wideSong(2, n).ref }, 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book.cycleShuffle(Random(7)).cycleShuffle(Random(7)) }
        until("Smart shuffle's kept") { offers().size >= 2 }
        settled()
        assertTrue(pickings.get() >= 1)
        assertEquals(waiting.filter { it.suggested == Suggested.SMART_SHUFFLE }.map { it.song.path }.sorted(), offers().drop(1).flatten().map { it.first }.sorted())
    }

    @Test
    fun `the songs come while the log still writes, and are kept in their order once it can`() = withAutoplay {
        until("the first ones kept") { offers().size == 1 }
        val slow = CountDownLatch(1)
        put("log") {
            val log = it as PlayLogStore
            object : PlayLogStore by log {
                override suspend fun offered(queue: String, batches: List<OfferBatch>, replaced: List<String>): Boolean {
                    withContext(Dispatchers.IO) { slow.await(60, TimeUnit.SECONDS) }
                    return log.offered(queue, batches, replaced)
                }
            }
        }
        search()
        val before = waiting
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.none { it in before } && waiting.size == AUTOPLAY_SONGS }
        core.change { it.play(listOf(unqueued(0)), 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book }
        until("the next queue's songs") { waiting.size == AUTOPLAY_SONGS }
        assertEquals("nothing written yet", 1, offers().size)
        slow.countDown()
        settled()
        assertEquals("all kept", 3, offers().size)
        assertEquals(paths(waiting), offers()[2].map { it.first }.toSet())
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

    // A song the user chose

    @Test
    fun `a song the user taps leads at once, before the log holds it`() = withAutoplay {
        plays(queue.index, 200)
        val tapped = wideSong(1, 14)
        core.switch { it.play(listOf(tapped.ref), 0, QueueSource(SourceKind.SONGS, "songs", "Songs"), clock) }
        until("Autoplay's songs in the new queue") { waiting.size == AUTOPLAY_SONGS }
        val why = said(waiting)
        val (its, others) = why.partition { it == Reason.SameGenreAs(tapped.path) || it == Reason.SameArtistAs(tapped.path) }
        // Leading with the one before it, it brings 12 of the 18 songs that may be close; behind it, it brought 6.
        assertTrue("$why", its.size > others.count { it is Reason.SameGenreAs || it is Reason.SameArtistAs })
    }

    @Test
    fun `30 seconds into a song the user chose that the waiting suggestions do not go with, they are picked again`() = withAutoplay {
        val chosen = apart()
        core.change { it.playNext(listOf(chosen), queue.source, clock)!!.book }
        val before = waiting.drop(1)
        plays(queue.index + 1, 25, left = false, by = StartedBy.PICKED)
        settled()
        assertEquals("25 s in, nothing changes", before, waiting)
        goesOn()
        settled()
        assertEquals("none of them waits any more", emptyList<QueueItem>(), waiting.filter { it in before })
        assertEquals(List(AUTOPLAY_SONGS) { Suggested.AUTOPLAY }, waiting.map { it.suggested })
        assertTrue("${said(waiting)}", said(waiting).count { it == Reason.SameGenreAs(chosen.path) || it == Reason.SameArtistAs(chosen.path) } >= 10)
    }

    @Test
    fun `30 seconds into a song the user chose what waits is picked again, a play logged while the clock was ahead or not`() = withAutoplay {
        whileAhead { plays(queue.index, 200) }
        val chosen = apart()
        core.change { it.playNext(listOf(chosen), queue.source, clock)!!.book }
        val before = waiting.drop(1)
        plays(queue.index + 1, 45, left = false, by = StartedBy.PICKED)
        settled()
        assertEquals("none of them waits any more", emptyList<QueueItem>(), waiting.filter { it in before })
    }

    @Test
    fun `with the clock right again after it ran ahead, what waits after a search goes with the song found alone`() = withAutoplay {
        whileAhead {
            plays(queue.items.lastIndex, 200)
            until("the next batch") { waiting.size == AUTOPLAY_SONGS }
            plays(queue.index + 1, 200)
        }
        // None that is skipped goes with the song found.
        waits(wide.filter { song -> song.genre != "Genre 1" && queue.items.none { it.song == song.ref } }.distinctBy { it.artist }.take(5))
        search()
        val found = unqueued(1)
        core.change { it.playNext(listOf(found), queue.source, clock)!!.book }
        val before = waiting.drop(1)
        plays(queue.index + 1, 45, left = false)
        until("picked again") { waiting.none { it in before } }
        settled()
        val led = said(waiting).mapNotNull { (it as? Reason.SameGenreAs)?.song ?: (it as? Reason.SameArtistAs)?.song }
        assertEquals("the songs they go with", setOf(found.path), led.toSet())
    }

    /** By an artist and of a genre of its own. */
    private val lone = song("Music/Made up/Lone.mp3", title = "Lone", artist = "Halden", genre = "Dream pop", id = 900)

    @Test
    fun `a song the user chose that nothing goes with has what waits picked again once, not as long as it plays`() = withAutoplay(wide + lone, (10..12).map { wideSong(2, it) } + lone) {
        val before = waiting
        plays(queue.index, 45, left = false, by = StartedBy.PICKED)
        settled()
        val after = waiting
        assertEquals("picked again", emptyList<QueueItem>(), after.filter { it in before })
        listOf(65_000L, 85_000L).forEach {
            goesOn(to = it)
            settled()
            assertEquals("${it / 1_000} s in, not once more", after, waiting)
        }
    }

    /** Up to a minute into the song playing, which the user chose and nothing goes with, what waits stays. */
    private fun staysForAMinute() {
        val picked = waiting
        listOf(30_000L, 45_000L, 60_000L).filter { it > playing!!.second }.forEach {
            goesOn(to = it)
            settled()
            assertEquals("${it / 1_000} s in", picked, waiting)
        }
    }

    @Test
    fun `what was picked as the user tapped a song is not picked again for it, though nothing goes with it`() = withAutoplay(wide + lone) {
        core.change { it.play(listOf(wideSong(2, 10).ref, lone.ref), 0, queue.source, clock).book }
        settled()
        assertEquals("set-up", listOf(lone.ref), waiting.map { it.song })
        plays(1, 25, left = false, by = StartedBy.PICKED)
        settled()
        assertEquals("Autoplay's songs", AUTOPLAY_SONGS, waiting.size)
        staysForAMinute()
    }

    @Test
    fun `what another setting picked during a song the user tapped is not picked again for it`() = withAutoplay(wide + lone, (10..12).map { wideSong(2, it) } + lone) {
        val before = waiting
        plays(queue.index, 25, left = false, by = StartedBy.PICKED)
        settled()
        choose(Adventure.DISCOVER)
        settled()
        assertEquals("picked again", emptyList<QueueItem>(), waiting.filter { it in before })
        staysForAMinute()
    }

    @Test
    fun `what was picked as a search ended with a song the user tapped is not picked again for it`() = withAutoplay(wide + lone) {
        search()
        core.change { it.playNext(listOf(lone.ref), queue.source, clock)!!.book }
        plays(queue.index + 1, 25, left = false, by = StartedBy.PICKED)
        settled()
        val before = waiting
        goesOn()
        settled()
        assertEquals("picked again", emptyList<QueueItem>(), waiting.filter { it in before })
        staysForAMinute()
    }

    @Test
    fun `what was picked for a song tapped right after a search stays as the search ends with it`() = withAutoplay(wide + lone) {
        search()
        core.switch { it.play(listOf(lone.ref), 0, queue.source, clock) }
        until("Autoplay's songs") { waiting.size == AUTOPLAY_SONGS }
        settled()
        plays(0, 25, left = false, by = StartedBy.PICKED)
        settled()
        staysForAMinute()
    }

    @Test
    fun `a search that ends back at the song the user tapped has what was picked for it picked again`() = withAutoplay(wide + lone) {
        core.switch { it.play(listOf(lone.ref), 0, queue.source, clock) }
        until("Autoplay's songs") { waiting.size == AUTOPLAY_SONGS }
        plays(0, 45, by = StartedBy.PICKED)
        settled()
        val before = waiting
        search()
        plays(0, 45, left = false, by = StartedBy.PICKED)
        settled()
        assertEquals("picked again", emptyList<QueueItem>(), waiting.filter { it in before })
        assertEquals(AUTOPLAY_SONGS, waiting.size)
    }

    @Test
    fun `a search that ends back at the song the user tapped has what was looked at for it and left picked again`() = withAutoplay {
        waits((1..9).map { wideSong(1, it) })
        core.change { it.playNext(listOf(wideSong(1, 0).ref), queue.source, clock)!!.book }
        val tapped = queue.index + 1
        plays(tapped, 25, left = false, by = StartedBy.PICKED)
        settled()
        val before = waiting
        goesOn(to = 45_000)
        settled()
        assertEquals("looked at and left", before, waiting)
        search()
        plays(tapped, 45, left = false, by = StartedBy.PICKED)
        settled()
        assertEquals("picked again", emptyList<QueueItem>(), waiting.filter { it in before })
        assertEquals(AUTOPLAY_SONGS, waiting.size)
    }

    @Test
    fun `one more suggestion picked for the song the user tapped does not keep the others that waited before it`() = withAutoplay(wide + lone) {
        core.change { it.play((0 until 14).map { n -> wideSong(2, n).ref }, 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book.cycleShuffle(Random(7)).cycleShuffle(Random(7)) }
        until("Smart shuffle's songs") { waiting.any { it.suggested == Suggested.SMART_SHUFFLE } }
        settled()
        core.change { it.playNext(listOf(lone.ref), queue.source, clock)!!.book }
        plays(queue.index + 1, 25, left = false, by = StartedBy.PICKED)
        settled()
        val before = waiting.filter { it.suggested != null }
        core.change { it.removeUids(it.currentId!!, listOf(before.first().uid)) }
        until("another in its place") { waiting.any { it.suggested != null && it !in before } }
        settled()
        assertTrue("set-up: others wait still", waiting.any { it in before })
        goesOn()
        settled()
        assertEquals(emptyList<QueueItem>(), waiting.filter { it in before })
    }

    @Test
    fun `a picking that found nothing leaves what waits to be looked at for the song the user tapped`() = withAutoplay(wide + lone, (10..12).map { wideSong(2, it) } + lone) {
        val before = waiting
        plays(queue.index, 25, left = false, by = StartedBy.PICKED)
        settled()
        assertTrue(done { Lyrify.settings(app).update { now -> now.copy(suggestions = wide.fold(now.suggestions) { held, song -> held.never(song.ref, clock) }) } })
        choose(Adventure.DISCOVER)
        settled()
        assertEquals("nothing else to pick", before, waiting)
        assertTrue(done { Lyrify.settings(app).update { it.copy(suggestions = SuggestionSettings(adventure = Adventure.DISCOVER)) } })
        goesOn()
        settled()
        assertEquals("picked again", emptyList<QueueItem>(), waiting.filter { it in before })
    }

    @Test
    fun `what waits is looked at once for a song the user tapped that it goes with`() = withAutoplay {
        waits((1..9).map { wideSong(1, it) })
        core.change { it.playNext(listOf(wideSong(1, 0).ref), queue.source, clock)!!.book }
        plays(queue.index + 1, 25, left = false, by = StartedBy.PICKED)
        settled()
        val looks = listOf(30_000L, 45_000L, 60_000L).map {
            val before = asks.get()
            goesOn(to = it)
            settled()
            asks.get() > before
        }
        assertEquals("30, 45 and 60 s in", listOf(true, false, false), looks)
    }

    @Test
    fun `another setting chosen as the song the user tapped has only begun picks again by that song`() = withAutoplay {
        plays(queue.index, 200)
        val tapped = unqueued(1)
        core.change { it.playNext(listOf(tapped), queue.source, clock)!!.book }
        plays(queue.index + 1, 5, left = false, by = StartedBy.PICKED)
        settled()
        val before = waiting
        choose(Adventure.DISCOVER)
        until("picked again") { waiting.none { it in before } }
        // It leads twice as much as the song before it, so some of the 10 close ones are its.
        assertTrue("${said(waiting)}", said(waiting).any { it == Reason.SameGenreAs(tapped.path) || it == Reason.SameArtistAs(tapped.path) })
    }

    @Test
    fun `a song the user chose has Smart shuffle's waiting songs picked again too, whether or not the queue's own go with it`() = withAutoplay {
        core.change { it.play((0 until 14).map { n -> wideSong(2, n).ref }, 0, QueueSource(SourceKind.PLAYLIST, "walk", "Long walk"), clock).book.cycleShuffle(Random(7)).cycleShuffle(Random(7)) }
        until("Smart shuffle's songs") { waiting.any { it.suggested == Suggested.SMART_SHUFFLE } }
        settled()
        // In their places songs of another genre than the queue's own.
        val (mixed, own) = waiting.partition { it.suggested != null }
        val others = mixed.mapIndexed { n, item -> queue.items[queue.items.indexOf(item) - 1].uid to wideSong(0, n).ref }
        core.change { book -> book.removeUids(book.currentId!!, mixed.map { it.uid }).suggest(book.currentId!!, others, Suggested.SMART_SHUFFLE) }
        val before = waiting.filter { it.suggested != null }
        assertEquals("set-up", others.map { it.second }, before.map { it.song })
        plays(queue.items.indexOf(own.first()), 45, left = false, by = StartedBy.PICKED)
        settled()
        assertEquals("the queue's own", own.drop(1), waiting.filter { it.suggested == null })
        assertTrue("suggestions wait", waiting.any { it.suggested == Suggested.SMART_SHUFFLE })
        assertEquals("none of those before", emptyList<QueueItem>(), waiting.filter { it in before })
    }

    @Test
    fun `what the user takes out while the waiting suggestions are looked at counts, and those left that go with the song stay`() = withAutoplay {
        // 13 of 17 are of another genre than the song chosen, then 3 of 7.
        waits((0..3).map { wideSong(1, it) } + (0..12).map { wideSong(0, it) })
        core.change { it.playNext(listOf(wideSong(1, 13).ref), queue.source, clock)!!.book }
        plays(queue.index + 1, 25, left = false, by = StartedBy.PICKED)
        settled()
        val (asked, looks) = CountDownLatch(1) to CountDownLatch(1)
        put("library") { library ->
            {
                asked.countDown()
                looks.await(20, TimeUnit.SECONDS)
                @Suppress("UNCHECKED_CAST")
                (library as () -> Library?)()
            }
        }
        goesOn()
        until("a look at what waits") { asked.count == 0L }
        core.change { book -> book.removeUids(book.currentId!!, waiting.takeLast(10).map { it.uid }) }
        val left = waiting
        looks.countDown()
        settled()
        goesOn(to = 45_000)
        settled()
        assertEquals(left, waiting)
    }

    @Test
    fun `word of the song the user chose that comes when the next one plays already changes nothing`() = withAutoplay {
        waits(listOf(wideSong(0, 0)) + (0..8).map { wideSong(2, it) })
        core.change { it.playNext(listOf(wideSong(1, 0).ref), queue.source, clock)!!.book }
        plays(queue.index + 1, 25, left = false, by = StartedBy.PICKED)
        settled()
        core.change { it.at(waiting.first().uid, clock) }
        val before = waiting
        goesOn()
        settled()
        assertEquals(before, waiting)
    }

    @Test
    fun `word of the song tapped before does not have what waits picked again for the one tapped after it`() = withAutoplay {
        waits((0..9).map { wideSong(2, it) })
        core.change { it.playNext(listOf(wideSong(1, 0).ref, wideSong(0, 0).ref), queue.source, clock)!!.book }
        plays(queue.index + 1, 25, left = false, by = StartedBy.PICKED)
        settled()
        core.switch { it.jump(it.currentId!!, queue.index + 1, clock) }
        assertEquals("set-up", queue.current!!.uid, core.chosen)
        val before = waiting
        goesOn()
        settled()
        assertEquals(before, waiting)
    }

    @Test
    fun `the waiting suggestions stay after a song Next came to, one of their own the user taps, and one that a quarter of them go with`() = withAutoplay {
        fun stays(said: String, song: () -> SongRef?, by: StartedBy) {
            song()?.let { next -> core.change { it.playNext(listOf(next), queue.source, clock)!!.book } }
            val before = waiting.drop(1)
            plays(queue.index + 1, 45, left = false, by = by)
            settled()
            assertEquals(said, before, waiting)
        }
        // None that waits after the second goes with it, and one of four with the third: just not too few.
        waits(listOf(wideSong(1, 1), wideSong(0, 0), wideSong(0, 1), wideSong(2, 0), wideSong(0, 2)))
        stays("Next came to it", { wideSong(1, 0).ref }, StartedBy.NEXT)
        stays("the user tapped one of them", { null }, StartedBy.PICKED)
        stays("one of four goes with it", { wideSong(2, 13).ref }, StartedBy.PICKED)
    }

    /** A podcast: suggestions neither pick it nor go by it. */
    private val talk = song("Podcasts/Talk.mp3", title = "Talk", artist = "Auk", genre = "Talk", id = 901, isPodcast = true)

    @Test
    fun `the waiting suggestions stay after a podcast the user taps`() = withAutoplay(wide + talk) {
        core.change { it.playNext(listOf(talk.ref), queue.source, clock)!!.book }
        val before = waiting.drop(1)
        plays(queue.index + 1, 45, left = false, by = StartedBy.PICKED)
        settled()
        assertEquals(before, waiting)
    }

    @Test
    fun `as songs play no taste is built, but for one the user chose that suggestions wait after, and only 30 seconds into it`() = withAutoplay {
        val built = AtomicInteger()
        put("interactions") { own ->
            object : InteractionSource {
                override suspend fun since(from: Long) = (own as InteractionSource).since(from).also { built.incrementAndGet() }
            }
        }
        // Later than the minute the taste there is would do for.
        put("clock") { { System.currentTimeMillis() + 5 * 60_000 } }
        val counts = ArrayList<Pair<String, Int>>()
        fun count(said: String, play: () -> Unit) {
            play()
            settled()
            counts += said to built.getAndSet(0)
        }
        count("Next came to it, suggestions wait") { plays(queue.index + 1, 45, left = false) }
        core.change { it.playNext(listOf(unqueued(1)), queue.source, clock)!!.book }
        settled()
        built.set(0)
        count("25 s into a song chosen") { plays(queue.index + 1, 25, left = false, by = StartedBy.PICKED) }
        goesOn()
        settled()
        assertTrue("30 s into it", built.getAndSet(0) > 0)
        put("clock") { { System.currentTimeMillis() + 10 * 60_000 } }
        done { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(autoplay = false)) } }
        until("Autoplay's songs gone") { waiting.none { it.suggested != null } }
        settled()
        built.set(0)
        for (kind in listOf(SourceKind.ALBUM, SourceKind.BOOK)) {
            core.change { it.play((0 until 6).map { n -> wideSong(0, n).ref }, 0, QueueSource(kind, "long", "A long one"), clock).book }
            count("$kind, a song chosen") { plays(2, 45, left = false, by = StartedBy.PICKED) }
            count("$kind, the next one") { plays(3, 45, left = false) }
        }
        assertEquals(counts.map { it.first to 0 }, counts)
        done { SuggestionsGraph.suggestions(app).taste() }
        assertEquals("set-up: a taste built is counted", 1, built.get())
    }

    @Test
    fun `a song the user chose leaves what waits in a live Camp, and has it picked again once the Camp is over`() = withAutoplay {
        @Suppress("UNCHECKED_CAST")
        val live = CampPart::class.java.getDeclaredField("_liveCamp").apply { isAccessible = true }.get(null) as MutableStateFlow<String?>
        waits((0..8).map { wideSong(2, it) })
        core.change { it.playNext(listOf(wideSong(1, 0).ref), queue.source, clock)!!.book }
        val before = waiting.drop(1)
        try {
            live.value = "made-up camp"
            plays(queue.index + 1, 45, left = false, by = StartedBy.PICKED)
            settled()
            assertEquals("in a live Camp", before, waiting)
        } finally {
            live.value = null
        }
        goesOn(to = 65_000)
        settled()
        assertEquals("the Camp over, none of them waits any more", emptyList<QueueItem>(), waiting.filter { it in before })
        assertEquals(AUTOPLAY_SONGS, waiting.size)
    }

    @Test
    fun `what the user placed stays, and does not count for the others that do not go with the song chosen`() = withAutoplay {
        // Of the ten the six that go with the song are the user's own by now.
        val (placed, others) = (0..5).map { wideSong(2, it) } to (0..3).map { wideSong(0, it) }
        waits(placed + others)
        core.change { it.addTo(it.currentId!!, placed.map { song -> song.ref })!!.book }
        core.change { it.playNext(listOf(wideSong(2, 8).ref), queue.source, clock)!!.book }
        val before = waiting.drop(1)
        plays(queue.index + 1, 45, left = false, by = StartedBy.PICKED)
        settled()
        assertEquals("the ones the user placed are next", before.take(6), waiting.take(6))
        assertEquals("the others are new", emptyList<QueueItem>(), waiting.drop(6).filter { it in before })
        assertEquals(AUTOPLAY_SONGS, waiting.drop(6).size)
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
    fun `Familiar, Mix or Discover chosen picks Autoplay's waiting songs again, twice in a row by the last one`() = withAutoplay(wider) {
        val playing = queue.current
        /** Up next is new and has as many songs close to the queue's last ones as the setting asks. */
        fun follows(said: String, others: Int, choice: () -> Unit) {
            val before = waiting
            choice()
            until("$said, picked again") { waiting.none { it in before } && waiting.count { item -> SuggestionsGraph.suggestions(app).queueReason(queue.id, item.song.path).let { it is Reason.SameGenreAs || it is Reason.SameArtistAs } } == AUTOPLAY_SONGS - others }
            val after = waiting
            settled()
            assertEquals("$said, once", after, waiting)
            assertEquals(AUTOPLAY_SONGS, after.size)
            assertEquals("the song playing", playing, queue.current)
        }
        follows("Familiar", others = 2) { choose(Adventure.FAMILIAR) }
        follows("Discover", others = 10) { choose(Adventure.DISCOVER) }
        follows("Mix", others = 5) { choose(Adventure.MIX) }
        follows("Familiar, then Discover", others = 10) {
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
    fun `a setting chosen while the songs are picked by the one before it is the one they are picked by`() = withAutoplay(wider) {
        val before = waiting
        val pickings = asDrawn { assertTrue(runBlocking { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(adventure = Adventure.DISCOVER)) } }) }
        choose(Adventure.FAMILIAR)
        // Ten seconds for the second to begin, then what waits tells.
        val end = System.nanoTime() + 10_000_000_000
        while (pickings.get() < 2 && System.nanoTime() < end) done { }
        settled()
        assertEquals("all new", emptyList<QueueItem>(), waiting.filter { it in before })
        assertEquals("close ones, 18 by Familiar and 10 by Discover", 10, said(waiting).count { it is Reason.SameGenreAs || it is Reason.SameArtistAs })
        assertEquals("picked once for each", 2, pickings.get())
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
