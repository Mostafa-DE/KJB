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
import app.lyrify.stats.codeOf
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
 * the song rests, longer for each day it was skipped ([Weights]), on every surface. Made-up names only.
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
     * Before the skips: every song but [TARGET] picked once, and [TARGET] picked on six days after each of songs 1, 2 and 3
     * and stopped after a minute, so it comes after them and is not loved.
     */
    private val before: List<LoggedPlay> = buildList {
        songs.indices.filter { it != TARGET }.forEach { add(play(songs[it], evening - (50 + it) * day, StartedBy.PICKED, PlayEnd.FINISHED, songs[it].durationMs)) }
        for (n in 1..3) repeat(6) { k ->
            val at = evening - (90 + n * 6 + k) * day
            add(heard(n, at))
            add(play(songs[TARGET], at + songs[n].durationMs, StartedBy.PICKED, PlayEnd.STOPPED, 60_000))
        }
        addAll(goneHeard(30, evening - 120 * day))
    }

    private fun settingsOf(suggestions: SuggestionSettings) = object : SettingsStore {
        override val settings: Flow<Settings> = flowOf(Settings(suggestions = suggestions))

        override suspend fun update(change: (Settings) -> Settings): Boolean = false
    }

    private fun service(log: PlayLogStore, clock: () -> Long, hearts: Map<Int, Long> = emptyMap(), library: Library = this.library, held: SuggestionSettings = SuggestionSettings(), random: Random = Random(7)) =
        Suggestions(log, { library }, { hearts.mapKeys { songs[it.key].ref } }, settingsOf(held), null, clock = clock, zone = { amman }, compute = Dispatchers.Unconfined, random = random)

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

    /** The rest after skips on [days] days. */
    private fun rest(days: Int) = minOf(weights.skipRestMs shl (days - 1), weights.skipRestMostMs)

    /** From its last skip in [plays] on, song [n] rests on every surface as one skipped on [days] days, then comes back by itself. */
    private fun assertRests(n: Int, plays: List<LoggedPlay>, days: Int = 3, said: String = "Song $n") {
        val last = plays.last { it.song == songs[n].ref }.startedAt
        assertGone(n, plays, last + rest(days) - hour, said = said)
        assertOffered(n, plays, last + rest(days) + hour, said = said)
    }

    /** One evening's plays a minute apart, from [at] on. */
    private fun oneEvening(at: Long, vararg plays: (Long) -> LoggedPlay) = plays.mapIndexed { i, play -> play(at + i * minute) }

    /** The same evening on three days. */
    private fun evenings(vararg plays: (Long) -> LoggedPlay) = (0 until 3).flatMap { oneEvening(evening + it * day, *plays) }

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

    /** With 12 songs a list needs those just heard too: here others would fill it. */
    @Test
    fun `once its rest is over a skipped song is not held as just heard, in For you nor in the weekly mix`() = runBlocking {
        val many = Library.of(songs + (0 until 60).map { n -> song("Music/More $n/More $n.mp3", title = "More $n", artist = "More $n", genre = "Indie folk", id = 200L + n, addedAt = 1L) }, Settings())
        /** In how many of 40 For yous and of 40 weekly mixes, each drawn anew, song 1 is, at [at]. */
        suspend fun came(at: Long): Pair<Int, Int> {
            val log = logOf(listOf(skip(1, evening)), at)
            val lists = List(40) { seed -> service(log, { at }, library = many, random = Random(seed)).let { it.forYou() to (it.weekly() as WeeklyMix.Made).picks } }
            fun List<Pick>.has() = any { it.song == songs[1] }
            return lists.count { it.first.has() } to lists.count { it.second.has() }
        }
        assertEquals("while it rests", 0 to 0, came(evening + rest(1) - hour))
        val (forYou, weekly) = came(evening + rest(1) + hour)
        assertTrue("$forYou For yous and $weekly weekly mixes of 40", forYou > 0 && weekly > 0)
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
    fun `however often and by whom it was put on and skipped, a song rests no longer than Not now and comes back by itself`() {
        assertEquals(NOT_NOW_MS, rest(10))
        for (by in listOf(StartedBy.NEXT, StartedBy.PICKED, StartedBy.SUGGESTED)) {
            assertRests(TARGET, List(10) { skip(TARGET, evening + it * 8 * day, by = by) }, days = 10, said = "$by")
        }
    }

    @Test
    fun `the days it was skipped are forgotten together 60 days after the last one, never one by one`() {
        val four = List(4) { skip(TARGET, evening + it * day) }
        val last = four.last().startedAt
        assertRests(TARGET, four + skip(TARGET, last + 60 * day - hour), days = 5, said = "an hour before")
        assertRests(TARGET, four + skip(TARGET, last + 60 * day), days = 1, said = "60 days after")
        assertRests(TARGET, listOf(0, 50, 100).map { skip(TARGET, evening + it * day) }, days = 3, said = "the first 100 days old")
        // A search that skipped it meanwhile is no day of it.
        val searched = four + oneEvening(last + 40 * day, next(TARGET), next(4), next(6)) + skip(TARGET, last + 60 * day)
        assertRests(TARGET, searched, days = 1, said = "a search between")
    }

    @Test
    fun `skips on one evening are one day`() {
        val skips = (0 until 3).flatMap { listOf(skip(TARGET, evening + it * 10 * minute), heard(8, evening + it * 10 * minute + minute)) }
        assertOffered(TARGET, skips, evening + rest(1) + hour)
    }

    /** The kind song [n] comes as at [at] after [plays], on each surface that has kinds; Smart shuffle only for [TARGET], the one song it is sure to take. */
    private suspend fun kinds(n: Int, plays: List<LoggedPlay>, at: Long, hearts: Map<Int, Long> = emptyMap()): Map<String, Bucket?> {
        val service = service(logOf(plays, at), { at }, hearts)
        val source = QueueSource(SourceKind.PLAYLIST, "trip", "Road trip")
        fun queue(vararg of: Int, start: Int) = QueueBook().play(of.map { songs[it].ref }, start, source, at).book
        fun List<Feed>.kind(by: Suggested) = filter { it.by == by }.flatMap { it.batch.offers }.find { it.song == songs[n].path }?.let { offer -> Bucket.entries.single { codeOf(it) == offer.kind } }
        val out = mapOf(
            FOR_YOU to service.forYou().find { it.song == songs[n] }?.bucket,
            WEEKLY to (service.weekly() as WeeklyMix.Made).picks.find { it.song == songs[n] }?.bucket,
            AUTOPLAY to service.feed(queue(1, 2, start = 1).current!!, Repeat.OFF, autoplay = true).kind(Suggested.AUTOPLAY),
            SMART to service.feed(queue(0, 1, 2, 3, start = 0).cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!, Repeat.OFF, autoplay = false).kind(Suggested.SMART_SHUFFLE),
            MORE_LIKE to service.moreLike(Seed.OfSong(songs[0]), Basis.entries.toSet()).picks.find { it.song == songs[n] }?.bucket,
        )
        return if (n == TARGET) out else out - SMART
    }

    /** The kind [TARGET] had when a suggestion started it an hour before [at], after [plays], as Suggestions health counts it. */
    private suspend fun kindThen(plays: List<LoggedPlay>, at: Long, hearts: Map<Int, Long> = emptyMap()): Bucket =
        service(logOf(plays + play(songs[TARGET], at - hour, StartedBy.SUGGESTED, PlayEnd.FINISHED, songs[TARGET].durationMs), at), { at }, hearts).taste()!!.outcomes.single().bucket

    @Test
    fun `a quiet loved song skipped early goes quiet anew, one skipped in a search stays quiet, and both were last played when they were`() = runBlocking {
        val loved = List(5) { heard(TARGET, evening - (70 + it) * day) }
        val all = { bucket: Bucket -> (ALL - MOOD).associateWith { bucket } }
        val alone = loved + skip(TARGET, evening)
        val searched = loved + oneEvening(evening, next(TARGET), next(4), next(6))
        assertEquals("not skipped", all(Bucket.REDISCOVER), kinds(TARGET, loved, evening + 20 * day))
        assertEquals("skipped alone, 20 days on", all(Bucket.FAMILIAR), kinds(TARGET, alone, evening + 20 * day))
        assertEquals("an hour before 60 days", Bucket.FAMILIAR, kinds(TARGET, alone, evening + 60 * day - hour)[FOR_YOU])
        assertEquals("60 days on", all(Bucket.REDISCOVER), kinds(TARGET, alone, evening + 60 * day))
        assertEquals("skipped in a search", all(Bucket.REDISCOVER), kinds(TARGET, searched, evening + 20 * day))
        val liking = service(logOf(loved, evening), { evening }).taste()!!.songs.getValue(songs[TARGET].path).love
        for ((said, plays) in mapOf("alone" to alone, "in a search" to searched)) {
            val at = evening + 60 * day
            val service = service(logOf(plays, at), { at })
            assertEquals(said, Reason.NotSince(evening - 70 * day), service.forYou().single { it.song == songs[TARGET] }.reason)
            val mine = service.taste()!!.songs.getValue(songs[TARGET].path)
            assertEquals(said, evening - 70 * day, mine.lastPlayedAt)
            assertEquals("$said: its liking", liking, mine.love, 1e-12)
        }
        assertEquals("then", listOf(Bucket.REDISCOVER, Bucket.FAMILIAR, Bucket.REDISCOVER), listOf(loved, alone, searched).map { kindThen(it, evening + 20 * day) })
    }

    @Test
    fun `a quiet song not loved stays among the new ones when it is skipped, a favourite waits its 60 days whenever it got its heart`() = runBlocking {
        val twice = List(2) { heard(TARGET, evening - (70 + it) * day) }
        val skipped = twice + skip(TARGET, evening)
        val at = evening + 20 * day
        val all = { bucket: Bucket -> (ALL - MOOD).associateWith { bucket } }
        assertEquals("a liking of 2, not skipped", all(Bucket.DISCOVER), kinds(TARGET, twice, at))
        assertEquals("a liking of 2", all(Bucket.DISCOVER), kinds(TARGET, skipped, at))
        assertEquals("then", Bucket.DISCOVER, kindThen(skipped, at))
        for ((said, heart) in mapOf("a heart before the skip" to 0L, "a heart after it" to evening + 10 * day)) {
            val hearts = mapOf(TARGET to heart)
            assertEquals("$said, not skipped", all(Bucket.REDISCOVER), kinds(TARGET, twice, at, hearts))
            assertEquals(said, all(Bucket.FAMILIAR), kinds(TARGET, skipped, at, hearts))
            assertEquals("$said, then", Bucket.FAMILIAR, kindThen(skipped, at, hearts))
            assertEquals("$said, 60 days on", all(Bucket.REDISCOVER), kinds(TARGET, skipped, evening + 60 * day, hearts))
        }
    }

    @Test
    fun `a quiet song skipped where others chose stays quiet, one played there is heard lately`() = runBlocking {
        val loved = List(5) { heard(TARGET, evening - (70 + it) * day) }
        for (source in listOf(SourceKind.CAMP, SourceKind.HUDDLE)) for (how in listOf(PlayEnd.NEXT, PlayEnd.JUMP)) {
            assertEquals("skipped, $source $how", (ALL - MOOD).associateWith { Bucket.REDISCOVER }, kinds(TARGET, loved + skip(TARGET, evening, how = how, source = source), evening + 20 * day))
            val played = play(songs[TARGET], evening, StartedBy.AUTO, PlayEnd.FINISHED, songs[TARGET].durationMs, source)
            assertEquals("played, $source", (ALL - MOOD).associateWith { Bucket.FAMILIAR }, kinds(TARGET, loved + played, evening + 20 * day))
        }
    }

    @Test
    fun `on every surface a quiet song is a rediscovery by its heart or a liking of 3, not by the days it was heard on`() = runBlocking {
        val at = evening + 20 * day
        // Each of these songs was picked once, 50 days before the evening and more: a liking of 2.
        fun more(n: Int, count: Int, by: StartedBy, source: SourceKind = SourceKind.ALBUM, apart: Long = day) = List(count) { play(songs[n], evening - 100 * day - it * apart, by, PlayEnd.FINISHED, songs[n].durationMs, source) }
        val all = { bucket: Bucket -> (ALL - MOOD - SMART).associateWith { bucket } }
        assertEquals("KJB's on three days more, 2.75", all(Bucket.DISCOVER), kinds(4, more(4, 3, StartedBy.SUGGESTED), at))
        assertEquals("KJB's four times on one day more, 3", all(Bucket.REDISCOVER), kinds(6, more(6, 4, StartedBy.SUGGESTED, apart = minute), at))
        assertEquals("in a Camp on a day more, 2", all(Bucket.DISCOVER), kinds(7, more(7, 1, StartedBy.AUTO, SourceKind.CAMP), at))
        assertEquals("the same, a favourite", all(Bucket.REDISCOVER), kinds(7, more(7, 1, StartedBy.AUTO, SourceKind.CAMP), at, mapOf(7 to 0L)))
    }

    @Test
    fun `skips logged while the phone's clock was ahead keep no song away before their time`() {
        val ahead = evening + 2 * day
        val skips = mapOf(
            "one skip" to listOf(skip(TARGET, ahead)),
            "skips on three days" to List(3) { skip(TARGET, ahead + it * day) },
            "a run" to oneEvening(ahead, next(TARGET), next(4), next(6)),
        )
        skips.forEach { (said, plays) -> assertOffered(TARGET, plays, evening + hour, said = said) }
    }

    @Test
    fun `a skip logged while the phone's clock was ahead leaves a quiet loved song quiet`() = runBlocking {
        val loved = List(5) { heard(TARGET, evening - (70 + it) * day) }
        assertEquals(Bucket.REDISCOVER, kinds(TARGET, loved + skip(TARGET, evening + 365 * day), evening + 20 * day)[MORE_LIKE])
    }

    // Heard again

    @Test
    fun `heard through, a song skipped on many days rests no more, and its skip days start again`() {
        val out = List(4) { skip(TARGET, evening + it * day) }
        assertRests(TARGET, out, days = 4)
        assertOffered(TARGET, out + heard(TARGET, evening + 5 * day), evening + 7 * day)
        // Three fifths of it is no listen, four fifths one.
        fun partly(share: Double) = out + play(songs[TARGET], evening + 5 * day, StartedBy.PICKED, PlayEnd.NEXT, (songs[TARGET].durationMs * share).toLong())
        assertGone(TARGET, partly(0.6), evening + 7 * day)
        assertOffered(TARGET, partly(weights.heardShare), evening + 7 * day)
        assertRests(TARGET, out + heard(TARGET, evening + 5 * day) + skip(TARGET, evening + 6 * day), days = 1)
    }

    @Test
    fun `a loved song or a favourite rests as any other`() {
        val out = List(3) { skip(TARGET, evening + it * day) }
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
        val out = List(3) { skip(TARGET, evening + it * day) }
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
    fun `a jump away rests the song as Next does`() {
        assertRests(TARGET, List(3) { skip(TARGET, evening + it * day, how = PlayEnd.JUMP) })
    }

    @Test
    fun `a skip in a Camp or a Huddle queue, where others chose, says nothing about the song`() {
        for (source in listOf(SourceKind.CAMP, SourceKind.HUDDLE)) for (how in listOf(PlayEnd.NEXT, PlayEnd.JUMP)) {
            val skips = List(3) { skip(TARGET, evening + it * day, how = how, source = source) }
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

    /** [TARGET] skipped on three days, in a queue of [source], [added] there by the user or not, each time brought by [move]. */
    private fun skippedIn(source: SourceKind, move: Move, added: Boolean = false): List<LoggedPlay> {
        val place = QueueSource(source, "made up", "Made up")
        val alone = QueueBook().play(listOf(songs[1].ref), 0, place, evening).book
        val queue = (if (added) alone.addToCurrent(listOf(songs[TARGET].ref), place, evening)!!.book else QueueBook().play(listOf(songs[1].ref, songs[TARGET].ref), 0, place, evening).book).current!!
        val item = queue.items.single { it.song == songs[TARGET].ref }
        val by = playTurn(natural = false, move, item.playNext, queue.suggests(item)).second
        return List(3) { skip(TARGET, evening + it * day, by = by, source = source) }
    }

    @Test
    fun `a song rests the same after skips in a list KJB made, tapped there or added to it, and in the user's own`() {
        val places = mapOf(
            "in For you" to skippedIn(SourceKind.SUGGESTIONS, Move.NEXT),
            "in an album" to skippedIn(SourceKind.ALBUM, Move.NEXT),
            "tapped in For you" to skippedIn(SourceKind.SUGGESTIONS, Move.PICK),
            "added to For you's queue" to skippedIn(SourceKind.SUGGESTIONS, Move.NEXT, added = true),
        )
        places.forEach { (where, plays) -> assertRests(TARGET, plays, said = where) }
    }

    // A run of skips: a search for a mood

    @Test
    fun `two skips in a row are no search, and each evening is a skip day of both songs`() {
        val plays = evenings(next(TARGET), next(4))
        for (n in listOf(TARGET, 4)) assertRests(n, plays)
    }

    @Test
    fun `a run of skips says nothing against its songs, the first ones too, which rest that evening only`() {
        for (run in listOf(listOf(TARGET, 4, 6), listOf(TARGET, 4, 6, 7))) {
            val plays = evenings(*run.map(::next).toTypedArray())
            val ended = plays.last().startedAt
            for (n in run) {
                assertGone(n, plays, evening + 2 * day + weights.runRestMs - hour, said = "Song $n of ${run.size}")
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
        for (n in listOf(TARGET, 4, 6, 7)) assertRests(n, plays)
    }

    @Test
    fun `skips up to half an hour apart are a run, and later ones are not`() {
        fun plays(last: Long) = (0 until 3).flatMap { listOf(skip(TARGET, evening + it * day), skip(4, evening + it * day + minute), skip(6, evening + it * day + minute + last)) }
        val near = plays(30 * minute)
        for (n in listOf(TARGET, 4, 6)) assertOffered(n, near, near.last().startedAt + weights.runRestMs + hour)
        val far = plays(31 * minute)
        for (n in listOf(TARGET, 4, 6)) assertRests(n, far)
    }

    @Test
    fun `the same pause between skips makes them a run for the rests and a search for what leads, or neither`() = runBlocking {
        for ((apart, together) in listOf(30 * minute + 3_000 to true, 31 * minute to false)) {
            val plays = (0 until 3).flatMap { listOf(TARGET, 4, 6).mapIndexed { i, n -> skip(n, evening + it * day + i * apart) } }
            val service = service(FakePlayLog((before + plays).sortedBy { it.startedAt }), { plays.last().startedAt + minute })
            val taste = service.taste()!!
            val rests = listOf(TARGET, 4, 6).map { n -> taste.songs.getValue(songs[n].path).let { it.restsUntil - it.lastSkipAt!! } }
            assertEquals("skips ${apart / 1_000} s apart", List(3) { if (together) weights.runRestMs else rest(3) } to together, rests to service.lead()!!.searching)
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
        for (n in listOf(TARGET, 4, 6, 7)) assertRests(n, plays)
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
            }
        }
    }

    // What a rest is not

    @Test
    fun `For you is never empty for rests alone, the longest rested first, and what the user said never to suggest stays out`() = runBlocking {
        val few = Library.of(songs.take(9), Settings())
        val at = evening + 4 * day
        val rested = listOf(6, 1, 0, 7, 2, 5)
        val skips = (0 until 3).flatMap { d ->
            (rested + 4).mapIndexed { i, n -> skip(n, evening + d * day + i * hour, by = StartedBy.SUGGESTED) } + skip(3, evening + d * day + 7 * hour)
        }
        // Song 8 was played lately, which is no rest.
        val log = FakePlayLog((skips + skip(8, at - hour) + goneHeard(60, at - minute)).sortedBy { it.startedAt })
        val service = service(log, { at }, library = few, held = SuggestionSettings().never(songs[4].ref, at))
        assertEquals((rested + 3).map { songs[it].title }, service.forYou().map { it.song.title })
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
        /** The song whose skips the tests follow: it was picked after songs 1, 2 and 3, so Autoplay and Smart shuffle take it first. */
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
