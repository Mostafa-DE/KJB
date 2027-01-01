package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.albumKey
import app.lyrify.library.song
import app.lyrify.player.SourceKind
import app.lyrify.settings.Settings
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.pow
import kotlin.math.sqrt

/** The taste model: what each play says, the power-law score, the roll-ups, the next-song table. Made-up names only. */
class TasteTest {
    private val amman = ZoneId.of("Asia/Amman")
    private val now = at("2026-11-22T12:00+03:00")

    private val copper = song("Music/Low Sun/Copper Sky.mp3", artist = "Kestrel", album = "Low Sun", genre = "Indie folk", id = 1)
    private val ember = song("Music/Low Sun/Ember Road.mp3", artist = "Kestrel", album = "Low Sun", genre = "Indie folk", id = 2)
    private val paper = song("Music/Tidelines/Paper Harbour.mp3", artist = "Mira Solen", album = "Tidelines", genre = "Dream pop", id = 3)
    private val fog = song("Music/Undertow/Fog on the Viaduct.mp3", artist = "The Quiet Fathoms", album = "Undertow Radio", id = 4)
    private val chapter = song("Audiobooks/Long Road/Part 1.mp3", artist = "Narrator", album = "Long Road", durationMs = 3_600_000, id = 5, isAudiobook = true)
    private val episode = song("Podcasts/Show/Episode 9.mp3", artist = "Host", durationMs = 1_800_000, id = 6, isPodcast = true)
    private val library = Library.of(listOf(copper, ember, paper, fog, chapter, episode), Settings())

    private fun at(text: String): Long = ZonedDateTime.parse(text).toInstant().toEpochMilli()

    private fun daysAgo(days: Double): Long = now - (days * DAY_MS).toLong()

    @Suppress("LongParameterList")
    private fun play(
        song: Song,
        startedAt: Long,
        by: StartedBy? = StartedBy.AUTO,
        how: PlayEnd? = PlayEnd.FINISHED,
        leftAtMs: Long = song.durationMs,
        shuffled: Boolean = false,
        heardMs: Long = leftAtMs,
        counted: Boolean = heardMs >= song.durationMs / 2,
        imported: Boolean = false,
        path: String = song.path,
        source: SourceKind = SourceKind.ALBUM,
        coveredMs: Long? = null,
    ) = LoggedPlay(
        SongRef(path, song.ref.mediaStoreId), startedAt, heardMs, counted,
        start = by?.let { PlayStart(it, source, shuffled, null) }, zoneOffsetMinutes = if (by == null) null else 180,
        end = how?.let { PlayEnded(it, leftAtMs) }, imported = imported, coveredMs = coveredMs,
    )

    // What one play says

    @Test
    fun `a song picked by hand and heard to its end counts twice one that came on, and a suggested one a quarter`() {
        assertEquals(2.0, playValue(play(copper, now, by = StartedBy.PICKED), copper.durationMs), 1e-9)
        assertEquals(1.0, playValue(play(copper, now, by = StartedBy.AUTO), copper.durationMs), 1e-9)
        assertEquals(1.0, playValue(play(copper, now, by = StartedBy.NEXT), copper.durationMs), 1e-9)
        assertEquals(0.25, playValue(play(copper, now, by = StartedBy.SUGGESTED), copper.durationMs), 1e-9)
    }

    @Test
    fun `a song Shuffle brought counts as much as one in order, a tap on it as any tap`() {
        for (by in listOf(StartedBy.AUTO, StartedBy.NEXT, StartedBy.BACK, StartedBy.UNKNOWN)) {
            assertEquals("$by", 1.0, playValue(play(copper, now, by = by, shuffled = true), copper.durationMs), 1e-9)
            assertEquals("$by", 1.0, playValue(play(copper, now, by = by), copper.durationMs), 1e-9)
        }
        assertEquals(2.0, playValue(play(copper, now, by = StartedBy.PICKED, shuffled = true), copper.durationMs), 1e-9)
        assertEquals(0.25, playValue(play(copper, now, by = StartedBy.SUGGESTED, shuffled = true), copper.durationMs), 1e-9)
    }

    @Test
    fun `where others chose a play counts nothing, but for the user's tap on what a friend sent`() {
        for (by in StartedBy.entries) for (shuffled in listOf(false, true)) {
            assertEquals("Camp $by", 0.0, playValue(play(copper, now, by = by, shuffled = shuffled, source = SourceKind.CAMP), copper.durationMs), 0.0)
            val tapped = if (by == StartedBy.PICKED) 0.25 else 0.0
            assertEquals("Huddle $by", tapped, playValue(play(copper, now, by = by, shuffled = shuffled, source = SourceKind.HUDDLE), copper.durationMs), 1e-9)
        }
    }

    @Test
    fun `a song a Camp put on is one heard that says nothing of the user's liking, and one tapped in a friend's list is a pick that says a little`() {
        val october = at("2026-10-10T20:00+03:00")
        fun nine(source: SourceKind) = Taste.of(List(9) { play(copper, october + it * DAY_MS.toLong(), by = StartedBy.PICKED, source = source) }, library, emptyMap(), now, amman)
        val camp = nine(SourceKind.CAMP)
        val mine = camp.songs.getValue(copper.path)
        assertEquals("heard", listOf(9, 9), listOf(mine.counted, mine.heardFully))
        assertEquals("heard", october + 8 * DAY_MS.toLong(), mine.lastPlayedAt)
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0), listOf(mine.love, camp.score(copper.path), camp.artist("Kestrel"), camp.genre("Indie folk")))
        assertEquals(0, mine.picks)
        assertEquals(listOf(emptyMap<YearMonth, Int>(), emptyMap()), listOf(mine.picksByMonth, mine.playsByMonth))
        assertEquals("no part of the day", 0, mine.byPart.sum())
        assertNull(reasonNow(copper, Bucket.FAMILIAR, camp, library, amman))
        for ((source, love) in listOf(SourceKind.HUDDLE to 2.25, SourceKind.ALBUM to 18.0)) {
            val taste = nine(source)
            assertEquals("$source", love, taste.songs.getValue(copper.path).love, 1e-9)
            assertEquals("$source", 9, taste.songs.getValue(copper.path).byPart.sum())
            assertEquals("$source", 9, taste.songs.getValue(copper.path).picks)
            val picked = reasonNow(copper, Bucket.FAMILIAR, taste, library, amman)
            assertTrue("$source: $picked", picked is Reason.Picked && picked.times == 9)
        }
    }

    @Test
    fun `heard 80 percent is a plus however it ended, and about half is neutral`() {
        assertEquals(1.0, playValue(play(copper, now, how = PlayEnd.NEXT, leftAtMs = 160_000), copper.durationMs), 1e-9)
        assertEquals(1.0, playValue(play(copper, now, how = PlayEnd.STOPPED, leftAtMs = 170_000), copper.durationMs), 1e-9)
        assertEquals(0.0, playValue(play(copper, now, how = PlayEnd.NEXT, leftAtMs = 100_000), copper.durationMs), 1e-9)
        assertEquals(0.0, playValue(play(copper, now, how = PlayEnd.STOPPED, leftAtMs = 60_000), copper.durationMs), 1e-9)
    }

    @Test
    fun `a song left before its last part says nothing of how it is liked, wherever and however it was left`() {
        for (how in PlayEnd.entries - PlayEnd.FINISHED) for (leftAtMs in listOf(5_000L, 29_999L, 80_000L, 150_000L)) {
            assertEquals("$how at $leftAtMs", 0.0, playValue(play(copper, now, how = how, leftAtMs = leftAtMs), copper.durationMs), 0.0)
        }
    }

    @Test
    fun `80 percent of the song covered is heard through and else under 30 seconds heard an early skip, wherever and however the play ended`() {
        fun said(how: PlayEnd?, coveredMs: Long, durationMs: Long = copper.durationMs, heardMs: Long = coveredMs) =
            play(copper, now, how = how, leftAtMs = 190_000, heardMs = heardMs, counted = false, coveredMs = coveredMs)
            .let { listOf(playValue(it, durationMs) > 0, heardToEnd(it, durationMs), earlySkip(it, durationMs)) }
        for (how in listOf(PlayEnd.FINISHED, PlayEnd.STOPPED, PlayEnd.BACK)) {
            assertEquals("$how", listOf(true, true, false), said(how, 160_000))
            assertEquals("$how", listOf(false, false, false), said(how, 159_999))
            assertEquals("$how", listOf(false, false, false), said(how, 10_000))
        }
        for (how in listOf(PlayEnd.NEXT, PlayEnd.JUMP)) {
            assertEquals("$how", listOf(true, true, false), said(how, 160_000))
            assertEquals("$how", listOf(false, false, false), said(how, 30_000))
            assertEquals("$how", listOf(false, false, true), said(how, 29_999))
            assertEquals("$how after a part heard again and again", listOf(false, false, false), said(how, 10_000, heardMs = 30_000))
            assertEquals("$how after a part heard again", listOf(false, false, true), said(how, 10_000, heardMs = 29_999))
            assertEquals("$how, 20 of 25 seconds", listOf(true, true, false), said(how, 20_000, durationMs = 25_000))
            assertEquals("$how, less of 25 seconds", listOf(false, false, true), said(how, 19_999, durationMs = 25_000))
        }
        assertEquals("still going", listOf(true, false, false), said(null, 160_000))
        assertEquals("still going", listOf(false, false, false), said(null, 159_999))
        // The library does not know how long the song is: finished is all there is to go by.
        assertEquals(listOf(true, true, false), said(PlayEnd.FINISHED, 10_000, durationMs = 0))
    }

    @Test
    fun `a song left with Next after a part of it was repeated for minutes was picked and does not rest`() {
        val repeated = play(copper, now - 3_600_000, by = StartedBy.PICKED, how = PlayEnd.NEXT, leftAtMs = 12_000, heardMs = 180_000, coveredMs = 10_000)
        val taste = Taste.of(listOf(repeated), library, emptyMap(), now, amman).songs.getValue(copper.path)
        assertEquals("early skips, picks, rests", listOf(0, 1, false), listOf(taste.earlySkips, taste.picks, heldBySkips(taste, now)))
    }

    @Test
    fun `a play from before 3_1_1 or an import counts as a plain play when it counted`() {
        assertEquals(1.0, playValue(play(copper, now, by = null, how = null, heardMs = 150_000, counted = true), copper.durationMs), 1e-9)
        assertEquals(0.0, playValue(play(copper, now, by = null, how = null, heardMs = 20_000, counted = false), copper.durationMs), 1e-9)
        assertEquals(1.0, playValue(play(copper, now, by = null, how = null, heardMs = 0, counted = true, imported = true), copper.durationMs), 1e-9)
    }

    // A song's score

    @Test
    fun `a play fades as a power law of the days since, never to zero`() {
        val taste = Taste.of(listOf(play(copper, daysAgo(4.0))), library, emptyMap(), now, amman)
        assertEquals(0.5, taste.score(copper.path), 1e-6)
        val old = Taste.of(listOf(play(copper, daysAgo(1_000.0))), library, emptyMap(), now, amman)
        assertTrue(old.score(copper.path) > 0.03)
        assertEquals(0.0, old.score(paper.path), 1e-9)
    }

    @Test
    fun `a song played once yesterday outranks one played twice a year ago, and a favourite is a strong boost`() {
        val plays = listOf(play(paper, daysAgo(365.0)), play(paper, daysAgo(364.0)), play(copper, daysAgo(1.0)))
        val taste = Taste.of(plays, library, emptyMap(), now, amman)
        assertTrue(taste.score(copper.path) > taste.score(paper.path))
        val loved = Taste.of(plays, library, mapOf(paper.path to daysAgo(30.0)), now, amman)
        assertTrue(loved.score(paper.path) > loved.score(copper.path))
        assertEquals(taste.score(paper.path) + Weights().favourite, loved.score(paper.path), 1e-9)
    }

    @Test
    fun `Repeat one laps count normally up to 3 plays of the song a day`() {
        val day = at("2026-11-20T10:00+03:00")
        val laps = (0 until 5).map { play(copper, day + it * copper.durationMs) }
        val nextDay = play(copper, at("2026-11-21T10:00+03:00"))
        val taste = Taste.of(laps + nextDay, library, emptyMap(), now, amman)
        assertEquals(listOf(1.0, 1.0, 1.0, 0.0, 0.0, 1.0), taste.songs[copper.path]?.values?.toList())
    }

    @Test
    fun `the same song picked again the same day is no lap and counts`() {
        val day = at("2026-11-20T10:00+03:00")
        val plays = (0 until 5).map { play(copper, day + it * copper.durationMs, by = StartedBy.PICKED) }
        assertEquals(List(5) { 2.0 }, Taste.of(plays, library, emptyMap(), now, amman).songs[copper.path]?.values?.toList())
    }

    @Test
    fun `books and podcasts never count, and a moved file keeps its plays`() {
        val plays = listOf(play(chapter, daysAgo(1.0)), play(episode, daysAgo(1.0)), play(paper, daysAgo(1.0), path = VOLUME + "Old/Paper Harbour.mp3"))
        val taste = Taste.of(plays, library, emptyMap(), now, amman)
        assertEquals(setOf(paper.path), taste.songs.keys)
        assertTrue(taste.score(paper.path) > 0)
    }

    @Test
    fun `a song's counts say what the reasons need`() {
        val october = at("2026-10-10T20:00+03:00")
        val plays = List(3) { play(copper, october + it * DAY_MS.toLong(), by = StartedBy.PICKED) } +
            play(copper, daysAgo(3.0), how = PlayEnd.NEXT, leftAtMs = 5_000) +
            play(copper, daysAgo(2.0), by = StartedBy.SUGGESTED)
        val song = Taste.of(plays, library, emptyMap(), now, amman).songs[copper.path]
        assertEquals(3, song?.picks)
        assertEquals(mapOf(YearMonth.of(2026, 10) to 3), song?.picksByMonth)
        assertEquals(1, song?.earlySkips)
        assertEquals(1, song?.suggestedPlays)
        assertEquals(4, song?.heardFully)
        assertEquals(daysAgo(3.0), song?.lastSkipAt)
        assertEquals(daysAgo(2.0), song?.lastPlayedAt)
        assertEquals(october, song?.firstPlayedAt)
        assertNull(song?.favouriteAt)
    }

    // Roll-ups

    @Test
    fun `artists, albums and genres roll up from their songs`() {
        val plays = listOf(play(copper, daysAgo(1.0)), play(ember, daysAgo(2.0)), play(paper, daysAgo(2.0)))
        val taste = Taste.of(plays, library, emptyMap(), now, amman)
        // Each play a week old at least, on a scale where 3 is half.
        val one = 1 / sqrt(7.0)
        assertEquals(2 * one / (2 * one + 3), taste.artist("Kestrel"), 1e-9)
        assertEquals(one / (one + 3), taste.artist("Mira Solen"), 1e-9)
        assertEquals(0.0, taste.artist("The Quiet Fathoms"), 1e-9)
        assertEquals(taste.artist("Kestrel"), taste.album(albumKey(copper)!!), 1e-9)
        assertEquals(taste.artist("Kestrel"), taste.genre("Indie folk"), 1e-9)
        assertEquals(listOf("Kestrel", "Mira Solen"), taste.likedArtists.map { it.first })
    }

    @Test
    fun `how much an artist, an album and a genre are liked, by what was played of them and when`() {
        // Each of an artist, an album and a genre of its own; the first is the most liked. Ages in days, evenly from the one to the other.
        fun ages(n: Int, from: Double, to: Double) = List(n) { from + (to - from) * it / (n - 1) }
        class Row(val what: String, val now: Double, val halfAYearOn: Double, val ages: List<Double>, val songs: Int = 5, val by: StartedBy = StartedBy.PICKED, val shuffled: Boolean = false)
        val rows = listOf(
            Row("60 taps over a year", 0.798, 0.685, ages(60, 1.0, 365.0)),
            Row("12 taps yesterday", 0.752, 0.372, List(12) { 1.0 }),
            Row("40 songs heard once each over a year", 0.570, 0.420, ages(40, 1.0, 365.0), songs = 40, by = StartedBy.AUTO),
            Row("one song tapped 10 times over a year", 0.426, 0.267, ages(10, 1.0, 365.0), songs = 1),
            Row("one tap an hour ago", 0.201, 0.047, listOf(1.0 / 24), songs = 1),
            Row("one Shuffle play an hour ago", 0.112, 0.024, listOf(1.0 / 24), songs = 1, by = StartedBy.AUTO, shuffled = true),
            Row("one tap 180 days ago", 0.047, 0.034, listOf(180.0), songs = 1),
            Row("60 taps in the third year back", 0.571, 0.548, ages(60, 731.0, 1095.0)),
        )
        val songs = rows.indices.map { a -> (0 until 40).map { song("Music/Liked $a/$it.mp3", title = "Liked $a $it", artist = "Artist $a", album = "Album $a", genre = "Genre $a", id = 1_000L * (a + 1) + it) } }
        fun liked(later: Double) = Taste.of(
            rows.flatMapIndexed { a, row -> row.ages.mapIndexed { i, age -> play(songs[a][i % row.songs], daysAgo(age + later), by = row.by, shuffled = row.shuffled) } }.sortedBy { it.startedAt },
            Library.of(songs.flatten(), Settings()), emptyMap(), now, amman,
        )
        val today = liked(later = 0.0)
        val halfAYearOn = liked(later = 182.0)
        rows.forEachIndexed { a, row ->
            assertEquals(row.what, row.now, today.artist("Artist $a"), 0.01)
            assertEquals("${row.what}, half a year on", row.halfAYearOn, halfAYearOn.artist("Artist $a"), 0.01)
            assertEquals("${row.what}, its album and its genre", List(2) { today.artist("Artist $a") }, listOf(today.album(albumKey(songs[a][0])!!), today.genre("Genre $a")))
        }
        val order = rows.indices.take(5).map { today.artist("Artist $it") }
        assertEquals("a year's love, a day's binge, 40 songs once, one hit, one tap", order.sortedDescending().distinct(), order)
        val newPhone = Taste.of(listOf(play(songs[4][0], now - 3_600_000, by = StartedBy.PICKED)), Library.of(songs.flatten(), Settings()), emptyMap(), now, amman)
        for (taste in listOf(today, newPhone)) assertTrue("${taste.artist("Artist 4")}", taste.artist("Artist 4") < 0.25)
        // The most liked by far: the others beside it are less.
        val more = Taste.of(List(400) { play(songs[0][it % 40], daysAgo(it * 0.5), by = StartedBy.PICKED) }.reversed() + play(songs[4][0], now - 3_600_000, by = StartedBy.PICKED), Library.of(songs.flatten(), Settings()), emptyMap(), now, amman)
        assertEquals(0.80, more.artist("Artist 0"), 1e-9)
        assertTrue("${more.artist("Artist 4")}", more.artist("Artist 4") < 0.05)
        // A song's own score keeps its hour.
        assertEquals(2 * sqrt(24.0), newPhone.score(songs[4][0].path), 1e-6)
    }

    @Test
    fun `a song skipped on 10 days leaves its artist as it was`() {
        val skips = List(10) { play(ember, daysAgo(1.0 + it), how = PlayEnd.NEXT, leftAtMs = 3_000) }
        val heard = listOf(play(copper, daysAgo(12.0)), play(paper, daysAgo(11.0)))
        val taste = Taste.of(heard + skips.reversed(), library, emptyMap(), now, amman)
        assertEquals(0.0, taste.score(ember.path), 0.0)
        assertEquals(Taste.of(heard, library, emptyMap(), now, amman).likedArtists, taste.likedArtists)
    }

    // The next-song table

    /** What the next-song table has after [copper] once it was left as [how] at [leftAtMs] this many [days] ago each, and [next] began right then. */
    private fun after(vararg days: Double, how: PlayEnd = PlayEnd.FINISHED, leftAtMs: Long = copper.durationMs, next: (Long) -> LoggedPlay): List<Follow>? {
        val plays = days.flatMap { ago -> listOf(play(copper, daysAgo(ago), how = how, leftAtMs = leftAtMs), next(daysAgo(ago) + leftAtMs)) }
        return Taste.of(plays, library, emptyMap(), now, amman).follows[copper.path]
    }

    /** One day's weight in that table. */
    private fun day(ago: Double) = 2.0.pow(-(now - daysAgo(ago) - copper.durationMs) / (180 * DAY_MS))

    @Test
    fun `only a song picked by hand after one that was kept follows it`() {
        val picked = { at: Long -> play(paper, at, by = StartedBy.PICKED) }
        assertEquals(day(5.0), after(5.0, next = picked)!!.single().also { assertEquals(paper.path, it.path) }.weight, 1e-9)
        assertEquals("tapped before its very end", 1, after(5.0, how = PlayEnd.JUMP, leftAtMs = 170_000, next = picked)?.size)
        assertEquals("a friend's song tapped", 1, after(5.0) { play(paper, it, by = StartedBy.PICKED, source = SourceKind.HUDDLE) }?.size)
        for (how in listOf(PlayEnd.JUMP, PlayEnd.NEXT)) for (leftAtMs in listOf(5_000L, 100_000L)) assertNull("after one skipped, $how at $leftAtMs", after(5.0, how = how, leftAtMs = leftAtMs, next = picked))
        for (by in StartedBy.entries - StartedBy.PICKED) for (shuffled in listOf(false, true)) assertNull("$by, shuffled $shuffled", after(5.0) { play(paper, it, by = by, shuffled = shuffled) })
        assertNull("tapped in a Camp", after(5.0) { play(paper, it, by = StartedBy.PICKED, source = SourceKind.CAMP) })
    }

    @Test
    fun `a day counts once in the next-song table, half as much 180 days on`() {
        val picked = { at: Long -> play(paper, at, by = StartedBy.PICKED) }
        assertEquals("three times in a day", day(5.0), after(5.0, 4.98, 4.96, next = picked)!!.single().weight, 1e-3)
        assertEquals("on three days", day(200.0) + day(20.0) + day(2.0), after(200.0, 20.0, 2.0, next = picked)!!.single().weight, 1e-9)
        assertEquals("180 days on", 0.5, after(180.0, next = picked)!!.single().weight, 1e-3)
    }

    @Test
    fun `a song after a long pause, or skipped early, is no follow`() {
        val start = daysAgo(5.0)
        val plays = listOf(
            play(copper, start), play(paper, start + copper.durationMs + 31 * 60_000, by = StartedBy.PICKED),
            play(copper, start + DAY_MS.toLong()), play(ember, start + DAY_MS.toLong() + copper.durationMs, by = StartedBy.PICKED, how = PlayEnd.NEXT, leftAtMs = 4_000),
        )
        assertNull(Taste.of(plays, library, emptyMap(), now, amman).follows[copper.path])
    }

    @Test
    fun `a short song heard through ends a run of skips, leads and follows, a clip the library leaves out only ends the run`() {
        val chime = song("Music/Low Sun/Chime.mp3", artist = "Kestrel", album = "Low Sun", durationMs = 35_000, id = 7)
        val clip = song("Music/Low Sun/Clip.mp3", artist = "Kestrel", album = "Low Sun", durationMs = 25_000, id = 8)
        val library = Library.of(listOf(copper, ember, paper, chime, clip), Settings())
        fun skip(song: Song, at: Long) = play(song, at, by = StartedBy.NEXT, how = PlayEnd.NEXT, leftAtMs = 3_000)
        fun through(song: Song, at: Long, by: StartedBy) = play(song, at, by = by, how = PlayEnd.NEXT, leftAtMs = song.durationMs * 5 / 6, counted = false)
        for ((short, used) in listOf(chime to listOf(chime.path), clip to emptyList())) {
            val evenings = (2 downTo 0).flatMap { ago ->
                val at = daysAgo(ago.toDouble()) - 100_000
                listOf(skip(copper, at), through(short, at + 10_000, StartedBy.NEXT), skip(ember, at + 40_000))
            }
            val taste = Taste.of(evenings, library, emptyMap(), now, amman)
            val lead = leading(evenings, library, now)
            val picked = listOf(play(copper, daysAgo(5.0)), through(short, daysAgo(5.0) + copper.durationMs, StartedBy.PICKED))
            assertEquals(
                "${short.title}: rests of the two skipped on three days, what leads, a search, what follows",
                listOf(List(2) { 4 * Weights().skipRestMs }, used, false, used),
                listOf(
                    listOf(copper, ember).map { song -> taste.songs.getValue(song.path).let { it.restsUntil - it.lastSkipAt!! } }, lead.songs.map { it.path }, lead.searching,
                    Taste.of(picked, library, emptyMap(), now, amman).follows[copper.path].orEmpty().map { it.path },
                ),
            )
        }
    }

    // Friends, interactions, recent plays

    @Test
    fun `friends love a song they favourite or play 3 times, matched by title and artist`() {
        val friendPlays = listOf(
            FriendPlay("f1", "Paper Harbour", "Mira Solen", null, paper.durationMs, daysAgo(2.0), favourite = true),
            FriendPlay("f2", "paper harbour", "MIRA SOLEN", "Other", null, daysAgo(10.0)),
            FriendPlay("f2", "Paper Harbour", "Mira Solen", null, null, daysAgo(11.0)),
            FriendPlay("f2", "Paper Harbour", "Mira Solen", null, null, daysAgo(12.0)),
            FriendPlay("f3", "Fog on the Viaduct", "The Quiet Fathoms", null, fog.durationMs + 9_000, daysAgo(1.0), favourite = true),
            FriendPlay("f3", "Unknown Song", "Nobody", null, null, daysAgo(1.0), favourite = true),
        )
        val friends = Taste.of(emptyList(), library, emptyMap(), now, amman, friendPlays = friendPlays).friends
        assertEquals(mapOf(paper.path to FriendLove(friends = 2, playsThisWeek = 1)), friends)
    }

    @Test
    fun `looking at a song, its lyrics or its artist adds a little, capped`() {
        val seen = List(20) { Interaction(daysAgo(1.0), InteractionKind.LYRICS_OPENED, song = fog.ref) } +
            Interaction(daysAgo(1.0), InteractionKind.ARTIST_OPENED, artist = "Mira Solen") +
            Interaction(daysAgo(200.0), InteractionKind.SONG_OPENED, song = copper.ref)
        val taste = Taste.of(emptyList(), library, emptyMap(), now, amman, interactions = seen)
        assertEquals(0.5, taste.score(fog.path), 1e-9)
        assertEquals(0.0, taste.score(copper.path), 1e-9)
        assertTrue(taste.artist("Mira Solen") > 0)
    }

    @Test
    fun `songs played lately are the last 50 plays or the last day, whichever holds more`() {
        val old = List(60) { play(if (it == 0) fog else copper, daysAgo(10.0) + it * 1_000L) }
        val recent = listOf(play(paper, daysAgo(0.5)))
        assertEquals(setOf(copper.path, paper.path), Taste.of(old + recent, library, emptyMap(), now, amman).recentPaths)
        val few = listOf(play(fog, daysAgo(10.0)), play(paper, daysAgo(0.5)))
        assertEquals(setOf(fog.path, paper.path), Taste.of(few, library, emptyMap(), now, amman).recentPaths)
        assertFalse(Taste.of(few, library, emptyMap(), now, amman).recentPaths.contains(copper.path))
    }

    @Test
    fun `similar artists are kept to those the library has, by the library's name`() {
        val similar = mapOf("Kestrel" to listOf(SimilarArtist("MIRA SOLEN", 0.9f), SimilarArtist("Nobody Here", 0.8f)))
        val taste = Taste.of(emptyList(), library, emptyMap(), now, amman, similar = similar)
        assertEquals(mapOf("Kestrel" to listOf(SimilarArtist("Mira Solen", 0.9f))), taste.similar)
    }
}
