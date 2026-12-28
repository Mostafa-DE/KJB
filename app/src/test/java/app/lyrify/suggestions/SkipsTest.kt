package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.albumKey
import app.lyrify.library.search.SearchIndex
import app.lyrify.library.search.searchSource
import app.lyrify.library.song
import app.lyrify.player.Move
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.playTurn
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayLogStore
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

/**
 * What a skip does to suggestions, asked of the app's own service over a made-up play log: it never lowers a song's liking;
 * the song rests, or is held out after skips on enough days ([Weights]), on every surface. Made-up names only.
 */
class SkipsTest {
    private val amman = ZoneId.of("Asia/Amman")
    private val evening = ZonedDateTime.parse("2026-11-01T20:00+03:00").toInstant().toEpochMilli()
    private val day = DAY_MS.toLong()
    private val hour = 3_600_000L
    private val minute = 60_000L
    private val weights = Weights()

    /** Twelve songs, each of an artist and album of its own and all of one genre: every surface has room for all of them. */
    private val songs: List<Song> = (0 until 12).map { n ->
        song("Music/Artist $n/Song $n.mp3", title = "Song $n", artist = "Artist $n", album = "Album $n", genre = "Indie folk", id = n + 1L, addedAt = 1L)
    }
    private val library = Library.of(songs, Settings())

    /** A song that has left the phone: its plays stay in the log. */
    private val gone = song("Music/Gone/Old song.mp3", artist = "Gone", id = 99)

    @Suppress("LongParameterList")
    private fun play(song: Song, at: Long, by: StartedBy, how: PlayEnd, leftAtMs: Long, source: SourceKind = SourceKind.ALBUM) =
        LoggedPlay(song.ref, at, leftAtMs, leftAtMs >= song.durationMs / 2, PlayStart(by, source, false, null), 180, PlayEnded(how, leftAtMs))

    private fun heard(n: Int, at: Long) = play(songs[n], at, StartedBy.AUTO, PlayEnd.FINISHED, songs[n].durationMs)

    private fun skip(n: Int, at: Long, by: StartedBy = StartedBy.NEXT, how: PlayEnd = PlayEnd.NEXT, source: SourceKind = SourceKind.ALBUM, leftAtMs: Long = 5_000) =
        play(songs[n], at, by, how, leftAtMs, source)

    private fun goneHeard(count: Int, last: Long) = List(count) { play(gone, last - it * gone.durationMs, StartedBy.AUTO, PlayEnd.FINISHED, gone.durationMs) }

    /**
     * Before the skips: every song but [TARGET] picked once, and [TARGET] picked three times after songs 1, 2 and 3 and
     * stopped after a minute, so it often follows them, is not loved and is new to the user.
     */
    private val before: List<LoggedPlay> = buildList {
        songs.indices.filter { it != TARGET }.forEach { add(play(songs[it], evening - (50 + it) * day, StartedBy.PICKED, PlayEnd.FINISHED, songs[it].durationMs)) }
        for (n in 1..3) repeat(3) { k ->
            val at = evening - (90 + n * 3 + k) * day
            add(heard(n, at))
            add(play(songs[TARGET], at + songs[n].durationMs, StartedBy.PICKED, PlayEnd.STOPPED, 60_000))
        }
        addAll(goneHeard(30, evening - 120 * day))
    }

    private fun settingsOf(suggestions: SuggestionSettings) = object : SettingsStore {
        override val settings: Flow<Settings> = flowOf(Settings(suggestions = suggestions))

        override suspend fun update(change: (Settings) -> Settings): Boolean = false
    }

    private fun service(log: PlayLogStore, clock: () -> Long, hearts: Map<Int, Long> = emptyMap(), library: Library = this.library, held: SuggestionSettings = SuggestionSettings()) =
        Suggestions(log, { library }, { hearts.mapKeys { songs[it.key].ref } }, settingsOf(held), null, clock = clock, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7))

    /** [before] and [plays], then 60 plays of another song up to [at], so none of [plays] older than a day is "played lately". */
    private fun logOf(plays: List<LoggedPlay>, at: Long) = FakePlayLog((before + plays + goneHeard(60, at - minute)).sortedBy { it.startedAt })

    /** The surfaces that offer song [n] at [at] after [plays], with [hearts] given (a song's number to when). */
    private fun offering(n: Int, plays: List<LoggedPlay>, at: Long, hearts: Map<Int, Long> = emptyMap()): Set<String> = runBlocking {
        val service = service(logOf(plays, at), { at }, hearts)
        val source = QueueSource(SourceKind.PLAYLIST, "trip", "Road trip")
        fun queue(vararg of: Int, start: Int) = QueueBook().play(of.map { songs[it].ref }, start, source, at).book
        val ended = queue(1, 2, start = 1).current!!
        val smart = queue(0, 1, 2, 3, start = 0).cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
        val offered = mapOf(
            FOR_YOU to service.forYou().map { it.song.path },
            WEEKLY to ((service.weekly() as? WeeklyMix.Made)?.picks ?: throw AssertionError("no weekly mix")).map { it.song.path },
            AUTOPLAY to service.feed(ended, Repeat.OFF, autoplay = true).filter { it.by == Suggested.AUTOPLAY }.flatMap { feed -> feed.songs.map { it.second.path } },
            SMART to service.feed(smart, Repeat.OFF, autoplay = false).filter { it.by == Suggested.SMART_SHUFFLE }.flatMap { feed -> feed.songs.map { it.second.path } },
            MORE_LIKE to service.moreLike(Seed.OfSong(songs[0]), Basis.entries.toSet()).picks.map { it.song.path },
            MOOD to service.moodPicks(MoodSession.start(songs[0].path), listOf(songs[0].ref), setOf(songs[0].path), songs.size, firstSlot = 0).map { it.song.path },
        )
        offered.filterValues { songs[n].path in it }.keys
    }

    /** Every surface offers song [n] again; Smart shuffle has one place, which only [TARGET] is sure of. */
    private fun assertOffered(n: Int, plays: List<LoggedPlay>, at: Long, hearts: Map<Int, Long> = emptyMap(), said: String = "Song $n") =
        assertEquals("$said is offered", if (n == TARGET) ALL else ALL - SMART, offering(n, plays, at, hearts).let { if (n == TARGET) it else it - SMART })

    private fun assertGone(n: Int, plays: List<LoggedPlay>, at: Long, hearts: Map<Int, Long> = emptyMap(), said: String = "Song $n") =
        assertEquals("$said is offered nowhere", emptySet<String>(), offering(n, plays, at, hearts))

    /** Long after the last of [plays], when every rest is over. */
    private fun muchLater(plays: List<LoggedPlay>) = plays.maxOf { it.startedAt } + 2 * weights.skipRestMostMs

    /** The rest after skips on [days] days. */
    private fun rest(days: Int) = minOf(weights.skipRestMs shl (days - 1), weights.skipRestMostMs)

    /** One evening's plays a minute apart, from [at] on. */
    private fun oneEvening(at: Long, vararg plays: (Long) -> LoggedPlay) = plays.mapIndexed { i, play -> play(at + i * minute) }

    /** The same evening on as many days as hold a song out. */
    private fun evenings(vararg plays: (Long) -> LoggedPlay) = (0 until weights.skipDaysOut).flatMap { oneEvening(evening + it * day, *plays) }

    private fun next(n: Int): (Long) -> LoggedPlay = { skip(n, it) }

    @Test
    fun `without a skip every surface offers the song`() {
        assertOffered(TARGET, emptyList(), evening + day)
        assertOffered(4, emptyList(), evening + day)
    }

    // The liking

    @Test
    fun `a skip leaves the liking of the song, its artist, its album and its genre as they were`() = runBlocking {
        val at = evening + 5 * day
        val skips = listOf(skip(4, evening), skip(4, evening + day, leftAtMs = 80_000), skip(4, evening + 2 * day, how = PlayEnd.JUMP), skip(4, evening + 3 * day, by = StartedBy.SUGGESTED))
        val without = service(logOf(emptyList(), at), { at }).taste()!!
        val with = service(logOf(skips, at), { at }).taste()!!
        assertEquals(without.score(songs[4].path), with.score(songs[4].path), 1e-12)
        assertEquals(without.likedArtists, with.likedArtists)
        assertEquals(without.album(albumKey(songs[4])!!), with.album(albumKey(songs[4])!!), 1e-12)
        assertEquals(without.genre("Indie folk"), with.genre("Indie folk"), 1e-12)
    }

    // The rest

    @Test
    fun `a skipped song rests on every surface and then comes back by itself`() {
        val skipped = listOf(skip(TARGET, evening))
        assertGone(TARGET, skipped, evening + rest(1) - hour)
        assertOffered(TARGET, skipped, evening + rest(1) + hour)
    }

    @Test
    fun `each day it is skipped again makes the rest longer`() {
        val twice = listOf(skip(TARGET, evening), skip(TARGET, evening + 9 * day))
        assertGone(TARGET, twice, evening + 9 * day + rest(2) - hour)
        assertOffered(TARGET, twice, evening + 9 * day + rest(2) + hour)
    }

    @Test
    fun `a song skipped on six days rests 1, 2, 4, 8, 16 and then 30 days`() {
        val rests = listOf(1, 2, 4, 8, 16, 30)
        val skips = rests.indices.map { n -> skip(TARGET, evening + rests.take(n).sumOf { it + 1 } * day, by = StartedBy.SUGGESTED) }
        for ((n, days) in rests.withIndex()) {
            val so = skips.take(n + 1)
            assertGone(TARGET, so, so.last().startedAt + days * day - hour, said = "after ${n + 1} days")
            assertOffered(TARGET, so, so.last().startedAt + days * day + hour, said = "after ${n + 1} days")
        }
    }

    @Test
    fun `a song KJB put on is never held out however often it is skipped, and rests no longer than Not now`() {
        val skips = List(10) { skip(TARGET, evening + it * 8 * day, by = StartedBy.SUGGESTED) }
        val last = skips.last().startedAt
        assertEquals(NOT_NOW_MS, rest(10))
        assertGone(TARGET, skips, last + rest(10) - hour)
        assertOffered(TARGET, skips, last + rest(10) + hour)
    }

    @Test
    fun `skips on one evening, as many as hold a song out on days of their own, are one day and long over`() {
        val skips = (0 until weights.skipDaysOut).flatMap { listOf(skip(TARGET, evening + it * 10 * minute), heard(8, evening + it * 10 * minute + minute)) }
        assertOffered(TARGET, skips, evening + rest(1) + hour)
    }

    @Test
    fun `a quiet loved song that is skipped comes back as a rediscovery, last heard when it was`() = runBlocking {
        val loved = List(5) { heard(TARGET, evening - (200 + it) * day) }
        val at = evening + rest(1) + hour
        val service = service(logOf(loved + skip(TARGET, evening), at), { at })
        assertEquals(Bucket.REDISCOVER, service.forYou().singleOrNull { it.song == songs[TARGET] }?.bucket)
        assertTrue(service.taste()!!.songs.getValue(songs[TARGET].path).lastPlayedAt!! < evening - 60 * day)
    }

    @Test
    fun `skips logged while the phone's clock was ahead keep no song away before their time`() {
        val ahead = evening + 2 * day
        val skips = mapOf(
            "one skip" to listOf(skip(TARGET, ahead)),
            "skips on enough days" to List(weights.skipDaysOut) { skip(TARGET, ahead + it * day) },
            "a run" to oneEvening(ahead, next(TARGET), next(4), next(6)),
        )
        // The other lists leave it out as played lately, as they do any song the log has last.
        skips.forEach { (said, plays) -> assertEquals(said, setOf(MORE_LIKE, MOOD), offering(TARGET, plays, evening + hour).intersect(setOf(MORE_LIKE, MOOD))) }
    }

    // Held out

    @Test
    fun `skipped by the user's own choice on enough days, a song is held out until it is heard again`() {
        val almost = (1 until weights.skipDaysOut).map { skip(TARGET, evening + it * day) }
        assertOffered(TARGET, almost, muchLater(almost))
        val out = almost + skip(TARGET, evening + weights.skipDaysOut * day)
        assertGone(TARGET, out, muchLater(out))
        val again = out + heard(TARGET, evening + 5 * day)
        assertOffered(TARGET, again, evening + 7 * day)
        // Three fifths of it is no listen, four fifths one: what the sheet's words promise.
        fun partly(share: Double) = out + play(songs[TARGET], evening + 5 * day, StartedBy.PICKED, PlayEnd.NEXT, (songs[TARGET].durationMs * share).toLong())
        assertGone(TARGET, partly(0.6), evening + 7 * day)
        assertOffered(TARGET, partly(weights.heardShare), evening + 7 * day)
        // Heard in between, the days start again.
        val between = almost + heard(TARGET, evening + 5 * day) + skip(TARGET, evening + 6 * day)
        assertOffered(TARGET, between, evening + 6 * day + rest(1) + hour)
    }

    @Test
    fun `a loved song or a favourite only rests`() {
        val out = List(weights.skipDaysOut) { skip(TARGET, evening + it * day) }
        val last = out.last().startedAt
        val loved = List(3) { heard(TARGET, evening - (30 - it) * day) } + out
        assertGone(TARGET, loved, last + rest(out.size) - hour, said = "a loved song")
        assertOffered(TARGET, loved, last + rest(out.size) + hour, said = "a loved song")
        val heart = mapOf(TARGET to evening - 30 * day)
        assertGone(TARGET, out, last + rest(out.size) - hour, heart, said = "a favourite")
        assertOffered(TARGET, out, last + rest(out.size) + hour, heart, said = "a favourite")
    }

    @Test
    fun `a heart given after the last skip brings the song back as a listen does`() {
        val out = List(weights.skipDaysOut) { skip(TARGET, evening + it * day) }
        val last = out.last().startedAt
        assertOffered(TARGET, out, last + 2 * day, mapOf(TARGET to last + hour))
    }

    @Test
    fun `a song heard after it was skipped rests no more, the same evening`() = runBlocking {
        val plays = oneEvening(evening, next(TARGET), next(4), next(6), next(7)) + heard(TARGET, evening + 10 * minute) + skip(9, evening + 20 * minute) + heard(9, evening + 30 * minute)
        val at = evening + 2 * hour
        val service = service(FakePlayLog((before + plays).sortedBy { it.startedAt }), { at })
        val more = service.moreLike(Seed.OfSong(songs[0]), Basis.entries.toSet()).picks.map { it.song }
        assertEquals(songs.toSet() - listOf(0, 4, 6, 7).map { songs[it] }.toSet(), more.toSet())
    }

    // Who chose

    @Test
    fun `a jump away rests the song but never holds it out`() {
        val jumps = List(weights.skipDaysOut) { skip(TARGET, evening + it * day, how = PlayEnd.JUMP) }
        val last = jumps.last().startedAt
        assertGone(TARGET, jumps, last + rest(jumps.size) - hour)
        assertOffered(TARGET, jumps, last + rest(jumps.size) + hour)
    }

    @Test
    fun `a skip in a Camp or a Huddle queue, where others chose, says nothing about the song`() {
        for (source in listOf(SourceKind.CAMP, SourceKind.HUDDLE)) for (how in listOf(PlayEnd.NEXT, PlayEnd.JUMP)) {
            val skips = List(weights.skipDaysOut) { skip(TARGET, evening + it * day, how = how, source = source) }
            assertOffered(TARGET, skips, skips.last().startedAt + day + hour, said = "$source $how")
        }
    }

    @Test
    fun `only a skip in the first 30 seconds is one`() {
        // Two days of them, as one day's rest is over when a song played may come again.
        fun twice(leftAtMs: Long = 5_000, how: PlayEnd = PlayEnd.NEXT) = List(2) { skip(TARGET, evening + it * day, how = how, leftAtMs = leftAtMs) }
        val at = evening + 2 * day + hour
        assertGone(TARGET, twice(leftAtMs = weights.earlySkipMs - 1), at)
        assertOffered(TARGET, twice(leftAtMs = weights.earlySkipMs), at)
        assertOffered(TARGET, twice(how = PlayEnd.BACK), at)
        assertOffered(TARGET, twice(how = PlayEnd.STOPPED), at)
    }

    /** [TARGET] skipped on as many days as hold a song out, in a queue of [source], [added] there by the user or not, each time brought by [move]. */
    private fun skippedIn(source: SourceKind, move: Move, added: Boolean = false): List<LoggedPlay> {
        val place = QueueSource(source, "made up", "Made up")
        val alone = QueueBook().play(listOf(songs[1].ref), 0, place, evening).book
        val queue = (if (added) alone.addToCurrent(listOf(songs[TARGET].ref), place, evening)!!.book else QueueBook().play(listOf(songs[1].ref, songs[TARGET].ref), 0, place, evening).book).current!!
        val item = queue.items.single { it.song == songs[TARGET].ref }
        val by = playTurn(natural = false, move, item.playNext, queue.suggests(item)).second
        return List(weights.skipDaysOut) { skip(TARGET, evening + it * day, by = by, source = source) }
    }

    @Test
    fun `a song of a list KJB made only rests, and one the user tapped there or added to it is their own`() {
        val listed = skippedIn(SourceKind.SUGGESTIONS, Move.NEXT)
        assertGone(TARGET, listed, listed.last().startedAt + rest(listed.size) - hour)
        assertOffered(TARGET, listed, listed.last().startedAt + rest(listed.size) + hour)
        val own = mapOf(
            "in an album" to skippedIn(SourceKind.ALBUM, Move.NEXT),
            "tapped in For you" to skippedIn(SourceKind.SUGGESTIONS, Move.PICK),
            "added to For you's queue" to skippedIn(SourceKind.SUGGESTIONS, Move.NEXT, added = true),
        )
        own.forEach { (where, plays) -> assertGone(TARGET, plays, muchLater(plays), said = where) }
    }

    // A run of skips: a search for a mood

    @Test
    fun `two skips in a row on enough evenings hold both songs out`() {
        val plays = evenings(next(TARGET), next(4))
        for (n in listOf(TARGET, 4)) assertGone(n, plays, muchLater(plays))
    }

    @Test
    fun `a run of skips says nothing against its songs, the first ones too, which rest that evening only`() {
        for (run in listOf(listOf(TARGET, 4, 6), listOf(TARGET, 4, 6, 7))) {
            val plays = evenings(*run.map(::next).toTypedArray())
            val ended = plays.last().startedAt
            for (n in run) {
                assertGone(n, plays, evening + (weights.skipDaysOut - 1) * day + weights.runRestMs - hour, said = "Song $n of ${run.size}")
                assertOffered(n, plays, ended + weights.runRestMs + hour, said = "Song $n of ${run.size}")
            }
        }
    }

    @Test
    fun `a run neither shortens nor lengthens the rest of a song skipped alone before it`() {
        val alone = List(3) { skip(TARGET, evening + it * day, by = StartedBy.SUGGESTED) }
        val plays = alone + oneEvening(evening + 3 * day, next(TARGET), next(4), next(6))
        assertGone(TARGET, plays, alone.last().startedAt + rest(3) - hour)
        assertOffered(TARGET, plays, alone.last().startedAt + rest(3) + hour)
    }

    @Test
    fun `a song heard between the skips ends the run`() {
        val plays = evenings(next(TARGET), next(4), { heard(8, it) }, { skip(6, it + 5 * minute) }, { skip(7, it + 5 * minute) })
        for (n in listOf(TARGET, 4, 6, 7)) assertGone(n, plays, muchLater(plays))
    }

    @Test
    fun `skips up to half an hour apart are a run, and later ones are not`() {
        fun plays(last: Long) = (0 until weights.skipDaysOut).flatMap { listOf(skip(TARGET, evening + it * day), skip(4, evening + it * day + minute), skip(6, evening + it * day + minute + last)) }
        val near = plays(30 * minute)
        for (n in listOf(TARGET, 4, 6)) assertOffered(n, near, near.last().startedAt + weights.runRestMs + hour)
        val far = plays(31 * minute)
        for (n in listOf(TARGET, 4, 6)) assertGone(n, far, muchLater(far))
    }

    @Test
    fun `the same pause between skips makes them a run for the rests and a search for what leads, or neither`() = runBlocking {
        for ((apart, together) in listOf(30 * minute + 3_000 to true, 31 * minute to false)) {
            val plays = (0 until weights.skipDaysOut).flatMap { listOf(TARGET, 4, 6).mapIndexed { i, n -> skip(n, evening + it * day + i * apart) } }
            val service = service(FakePlayLog((before + plays).sortedBy { it.startedAt }), { plays.last().startedAt + minute })
            val taste = service.taste()!!
            val run = listOf(TARGET, 4, 6).map { !taste.songs.getValue(songs[it].path).heldOut }
            assertEquals("skips ${apart / 1_000} s apart", List(3) { together } to together, run to service.lead()!!.searching)
        }
    }

    @Test
    fun `a song KJB put on or a jump carries a run as the user's own skips do`() {
        val others = mapOf("KJB's" to { at: Long -> skip(8, at, by = StartedBy.SUGGESTED) }, "a jump" to { at: Long -> skip(8, at, how = PlayEnd.JUMP) })
        for ((name, other) in others) {
            val plays = evenings(next(TARGET), next(4), other, next(6), next(7))
            for (n in listOf(TARGET, 4, 8, 6, 7)) assertOffered(n, plays, plays.last().startedAt + weights.runRestMs + hour, said = "$name: Song $n")
        }
    }

    @Test
    fun `a Camp's skip ends a run and never rests its own song`() {
        val plays = evenings(next(TARGET), next(4), { skip(8, it, source = SourceKind.CAMP) }, next(6), next(7))
        for (n in listOf(TARGET, 4, 6, 7)) assertGone(n, plays, muchLater(plays))
        assertOffered(8, plays, plays.last().startedAt + day + hour)
    }

    @Test
    fun `a skipped song that has left the phone still holds its run together`() {
        val plays = evenings(next(TARGET), { play(gone, it, StartedBy.NEXT, PlayEnd.NEXT, 5_000) }, next(4))
        for (n in listOf(TARGET, 4)) assertOffered(n, plays, plays.last().startedAt + weights.runRestMs + hour)
    }

    @Test
    fun `a run read in two parts, the last skips from the log's tail, is the run read whole`() = runBlocking {
        val skipped = listOf(TARGET, 4, 6, 7, 8, 9, 10, 11)
        for (count in listOf(3, 3 * skipped.size)) {
            // The longer one begins before the part of the log that is read again.
            val run = List(count) { skip(skipped[it % skipped.size], evening + it * 25 * minute) }
            val log = FakePlayLog((before + run.dropLast(1)).sortedBy { it.startedAt })
            var whole = 0
            val counting = object : PlayLogStore by log {
                override suspend fun all(): List<LoggedPlay>? = log.all().also { whole++ }
            }
            var now = run[count - 2].startedAt + minute
            val service = service(counting, { now })
            service.taste()
            log.plays += run.last()
            now = run.last().startedAt + minute
            val tail = service.taste()!!
            val fresh = service(log, { now }).taste()!!
            assertEquals("read whole once", 1, whole)
            for (n in skipped.take(count)) {
                val last = run.last { it.song == songs[n].ref }.startedAt
                assertEquals("Song $n of $count", last + weights.runRestMs, tail.songs.getValue(songs[n].path).restsUntil)
                assertEquals(fresh.songs.getValue(songs[n].path).restsUntil, tail.songs.getValue(songs[n].path).restsUntil)
                assertFalse(tail.songs.getValue(songs[n].path).heldOut)
            }
        }
    }

    // What a rest is not

    @Test
    fun `For you is never empty for rests alone, the longest rested first, and what is held out stays out`() = runBlocking {
        val few = Library.of(songs.take(9), Settings())
        val at = evening + 4 * day
        val rested = listOf(6, 1, 0, 7, 2, 5)
        val skips = (0 until weights.skipDaysOut).flatMap { d ->
            (rested + 4).mapIndexed { i, n -> skip(n, evening + d * day + i * hour, by = StartedBy.SUGGESTED) } + skip(3, evening + d * day + 7 * hour)
        }
        // Song 8 was played lately, which is no rest.
        val log = FakePlayLog((skips + skip(8, at - hour) + goneHeard(60, at - minute)).sortedBy { it.startedAt })
        val service = service(log, { at }, library = few, held = SuggestionSettings().never(songs[4].ref, at))
        assertEquals(rested.map { songs[it].title }, service.forYou().map { it.song.title })
    }

    @Test
    fun `a resting song still plays from its album, a playlist, a search and plain Shuffle`() = runBlocking {
        val at = evening + hour
        val service = service(logOf(listOf(skip(TARGET, evening)), at), { at })
        val target = songs[TARGET]
        assertFalse(service.moreLike(Seed.OfSong(songs[0]), Basis.entries.toSet()).picks.any { it.song == target })
        val album = library.albums.single { target in it.songs }.songs
        val found = SearchIndex.of(library, Settings().library).find("Song $TARGET").songs.map { it.item }
        val books = mapOf(
            "album" to QueueBook().play(album.map { it.ref }, 0, QueueSource(SourceKind.ALBUM, "album", "Album"), at).book,
            "playlist" to QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.PLAYLIST, "trip", "Road trip"), at).book,
            "search" to QueueBook().play(found.map { it.ref }, 0, searchSource("Song $TARGET"), at).book,
            "Shuffle" to QueueBook().shuffle(songs.map { it.ref }, QueueSource(SourceKind.SONGS, "songs", ""), Random(3), at).book,
        )
        books.forEach { (name, book) ->
            val fed = service.feed(book.current!!, Repeat.OFF, autoplay = true).fold(book) { b, feed -> b.suggest(feed.queueId, feed.songs, feed.by) }
            assertEquals(name, 1, fed.current!!.items.count { it.song.path == target.path })
        }
    }

    private companion object {
        /** The song whose skips the tests follow: it often follows songs 1, 2 and 3, so Autoplay and Smart shuffle take it first. */
        const val TARGET = 5

        const val FOR_YOU = "For you"
        const val WEEKLY = "Weekly mix"
        const val AUTOPLAY = "Autoplay"
        const val SMART = "Smart shuffle"
        const val MORE_LIKE = "More like this"
        const val MOOD = "Keep this mood"
        val ALL = setOf(FOR_YOU, WEEKLY, AUTOPLAY, SMART, MORE_LIKE, MOOD)
    }
}
