package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.albumKey
import app.lyrify.library.song
import app.lyrify.player.SourceKind
import app.lyrify.settings.Settings
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlaySeek
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.pow
import kotlin.random.Random

/** Keep this mood's session learner: what each play says, how the session moves, and the picks it makes. Made-up names only. */
class MoodTest {
    private val amman = ZoneId.of("Asia/Amman")
    private val now = ZonedDateTime.parse("2026-11-26T21:00+03:00").toInstant().toEpochMilli()
    private val day = DAY_MS.toLong()

    /** Folk: 4 artists of 4 songs each (2 albums of 2), Latin titles. Techno: 2 artists of 4. Arabic folk: 2 artists of 4. */
    private val folkArtists = listOf("Halden", "Mira Solen", "The Lowlands", "Odile Marsh")
    private val technoArtists = listOf("Kestrel", "Volt Harbour")
    private val arabicArtists = listOf("فرقة البحر", "نجمة الليل")

    private fun group(artists: List<String>, genre: String, year: Int, arabic: Boolean = false): List<Song> = artists.flatMapIndexed { a, artist ->
        val folder = if (arabic) "Arabic" else genre
        (0 until 2).flatMap { b ->
            (0 until 2).map { n ->
                val title = if (arabic) "أغنية $a$b$n" else "$artist $b $n"
                song("Music/$folder/$a/$b/$n.mp3", title = title, artist = artist, album = "$artist $b", track = n + 1, genre = genre, year = year + a)
            }
        }
    }

    private val folk = group(folkArtists, "Folk", 2004)
    private val techno = group(technoArtists, "Techno", 2019)
    private val arabic = group(arabicArtists, "Folk", 2008, arabic = true)
    private val songs = folk + techno + arabic
    private val library = Library.of(songs, Settings())
    private val seed = folk[0]

    private fun taste(plays: List<LoggedPlay> = emptyList()) = Taste.of(plays, library, emptyMap(), now, amman)

    private fun context(
        taste: Taste = taste(),
        avoid: Set<String> = emptySet(),
        likeness: Likeness = Likeness(library, taste.follows, emptyMap(), taste.similar),
        sound: Similarity? = null,
    ) = MoodContext(library, likeness, taste, avoid, now, amman, sound)

    private fun play(song: Song, how: PlayEnd?, atMs: Long, by: StartedBy = StartedBy.SUGGESTED, seeks: List<PlaySeek> = emptyList(), replay: Boolean = false, at: Long = now) =
        LoggedPlay(song.ref, at, atMs, atMs >= song.durationMs / 2, PlayStart(by, SourceKind.PICKED, false, null), 180, how?.let { PlayEnded(it, atMs) }, seeks = seeks, replay = replay)

    // What a play says

    @Test
    fun `a play heard to its end is a keep, a Next early an early skip, late a late one, in between a mid one`() {
        val s = seed
        assertEquals(Heard.KEPT, heardOf(play(s, PlayEnd.FINISHED, s.durationMs), s.durationMs))
        assertEquals(Heard.KEPT, heardOf(play(s, PlayEnd.NEXT, s.durationMs * 9 / 10), s.durationMs))
        assertEquals(Heard.EARLY_SKIP, heardOf(play(s, PlayEnd.NEXT, 10_000), s.durationMs))
        assertEquals(Heard.EARLY_SKIP, heardOf(play(s, PlayEnd.JUMP, 10_000), s.durationMs))
        assertEquals("22 of 25 seconds", Heard.KEPT, heardOf(play(s, PlayEnd.NEXT, 22_000), 25_000))
        assertEquals("19 of 25 seconds", Heard.EARLY_SKIP, heardOf(play(s, PlayEnd.NEXT, 19_000), 25_000))
        assertEquals(Heard.LATE_SKIP, heardOf(play(s, PlayEnd.NEXT, s.durationMs * 3 / 4), s.durationMs))
        assertEquals(Heard.MID_SKIP, heardOf(play(s, PlayEnd.NEXT, s.durationMs * 2 / 5), s.durationMs))
    }

    @Test
    fun `how much of its song a play covered decides, when it is known, not where it was left`() {
        val s = seed
        fun heard(how: PlayEnd, percent: Int, times: Int = 1) =
            heardOf(play(s, how, s.durationMs * 95 / 100).copy(heardMs = s.durationMs * percent / 100 * times, coveredMs = s.durationMs * percent / 100), s.durationMs)
        assertEquals(listOf(Heard.KEPT, null), listOf(80, 79).map { heard(PlayEnd.FINISHED, it) })
        assertEquals(listOf(Heard.KEPT, Heard.LATE_SKIP, Heard.LATE_SKIP, Heard.MID_SKIP, Heard.EARLY_SKIP), listOf(80, 79, 70, 69, 5).map { heard(PlayEnd.NEXT, it) })
        assertEquals("a small part of it, ten times", Heard.MID_SKIP, heard(PlayEnd.NEXT, 5, times = 10))
    }

    @Test
    fun `Previous, a stop or an unknown end say nothing`() {
        assertNull(heardOf(play(seed, PlayEnd.BACK, 10_000), seed.durationMs))
        assertNull(heardOf(play(seed, PlayEnd.STOPPED, 10_000), seed.durationMs))
        assertNull(heardOf(play(seed, PlayEnd.UNKNOWN, 10_000), seed.durationMs))
        assertNull(heardOf(play(seed, null, 10_000), seed.durationMs))
    }

    @Test
    fun `a replay is the strongest keep`() {
        assertEquals(Heard.REPLAYED, heardOf(play(seed, PlayEnd.FINISHED, seed.durationMs, replay = true), seed.durationMs))
        // A replay skipped at once is still a skip.
        assertEquals(Heard.EARLY_SKIP, heardOf(play(seed, PlayEnd.NEXT, 5_000, replay = true), seed.durationMs))
    }

    @Test
    fun `a seek back of 10 s or more that is listened on from is a small keep, a seek forward is nothing`() {
        assertTrue(seekedBack(play(seed, PlayEnd.NEXT, 120_000, seeks = listOf(PlaySeek(60_000, 40_000, 62_000)))))
        assertFalse(seekedBack(play(seed, PlayEnd.NEXT, 45_000, seeks = listOf(PlaySeek(60_000, 40_000, 62_000)))))
        assertFalse(seekedBack(play(seed, PlayEnd.NEXT, 120_000, seeks = listOf(PlaySeek(40_000, 60_000, 41_000)))))
        assertFalse(seekedBack(play(seed, PlayEnd.NEXT, 120_000, seeks = listOf(PlaySeek(45_000, 40_000, 46_000)))))
    }

    // How the session moves

    @Test
    fun `a session starts from its seed`() {
        val session = MoodSession.start(seed.path)
        assertEquals(mapOf(seed.path to 3.0), session.exemplars)
        assertTrue(session.rejected.isEmpty() && session.banned.isEmpty())
    }

    @Test
    fun `a keep joins the songs it learns from, and the older ones fade`() {
        val kept = MoodSession.start(seed.path).after(MoodEvent.Played(folk[5].path, Heard.KEPT))
        assertEquals(1.0, kept.exemplars.getValue(folk[5].path), 1e-9)
        assertEquals(3.0 * 0.85, kept.exemplars.getValue(seed.path), 1e-9)
        assertEquals(listOf(folk[5].path), kept.played)
        val replayed = kept.after(MoodEvent.Played(folk[6].path, Heard.REPLAYED))
        assertEquals(2.0, replayed.exemplars.getValue(folk[6].path), 1e-9)
    }

    @Test
    fun `an early skip is a rejection for this session, smaller for a song heard in the last 7 days`() {
        val skipped = MoodSession.start(seed.path).after(MoodEvent.Played(techno[0].path, Heard.EARLY_SKIP))
        assertEquals(1.0, skipped.rejected.getValue(techno[0].path), 1e-9)
        assertTrue(techno[0].path in skipped.banned)
        assertEquals(1, skipped.skipStreak)
        val familiar = MoodSession.start(seed.path).after(MoodEvent.Played(techno[0].path, Heard.EARLY_SKIP, heardLately = true))
        assertEquals(0.3, familiar.rejected.getValue(techno[0].path), 1e-9)
    }

    @Test
    fun `rejections fade with each song after them`() {
        val session = MoodSession.start(seed.path).after(MoodEvent.Played(techno[0].path, Heard.EARLY_SKIP)).after(MoodEvent.Played(folk[5].path, Heard.KEPT))
        assertEquals(Math.pow(2.0, -1.0 / 3), session.rejected.getValue(techno[0].path), 1e-9)
    }

    @Test
    fun `it learns from at most 12 songs, the strongest kept`() {
        val session = folk.drop(1).fold(MoodSession.start(seed.path)) { s, song -> s.after(MoodEvent.Played(song.path, Heard.KEPT)) }
        assertEquals(12, session.exemplars.size)
        assertTrue(folk.last().path in session.exemplars)
    }

    @Test
    fun `Not now is a rejection and a ban, Never a ban only, a favourite a keep and a half`() {
        val start = MoodSession.start(seed.path)
        val notNow = start.after(MoodEvent.NotNow(folk[5].path))
        assertEquals(1.0, notNow.rejected.getValue(folk[5].path), 1e-9)
        assertTrue(folk[5].path in notNow.banned)
        val never = start.after(MoodEvent.Never(folk[5].path))
        assertTrue(folk[5].path in never.banned && folk[5].path !in never.rejected)
        val loved = start.after(MoodEvent.Loved(folk[5].path))
        assertEquals(1.5, loved.exemplars.getValue(folk[5].path), 1e-9)
    }

    @Test
    fun `a song picked by hand and kept takes most of the session over, one picked and skipped takes nothing`() {
        val picked = MoodSession.start(seed.path).after(MoodEvent.Played(arabic[0].path, Heard.KEPT, picked = true))
        assertEquals(2.0, picked.exemplars.getValue(arabic[0].path), 1e-9)
        assertEquals(3.0 * 0.85 * 0.3, picked.exemplars.getValue(seed.path), 1e-9)
        val skipped = MoodSession.start(seed.path).after(MoodEvent.Played(arabic[0].path, Heard.EARLY_SKIP, picked = true))
        assertEquals(mapOf(seed.path to 3.0 * 0.85), skipped.exemplars)
    }

    @Test
    fun `two early skips in a row unsettle it, three offer the chips and loosen the seed, a keep calms it again`() {
        val two = listOf(techno[0], techno[4]).fold(MoodSession.start(seed.path).after(MoodEvent.Played(folk[5].path, Heard.KEPT))) { s, song ->
            s.after(MoodEvent.Played(song.path, Heard.EARLY_SKIP))
        }
        assertEquals(0, two.keeps)
        assertFalse(two.chips)
        val three = two.after(MoodEvent.Played(techno[1].path, Heard.EARLY_SKIP))
        assertTrue(three.chips)
        assertEquals(0.05, three.anchor, 1e-9)
        val calm = three.after(MoodEvent.Played(folk[6].path, Heard.KEPT))
        assertEquals(0, calm.skipStreak)
        assertFalse(calm.chips)
    }

    @Test
    fun `the first song kept after a run of early skips leads from then on, until More like the first song or Change it up`() {
        val lost = listOf(folk[4], folk[8], folk[12]).fold(MoodSession.start(seed.path)) { s, song -> s.after(MoodEvent.Played(song.path, Heard.EARLY_SKIP)) }
        assertEquals("not while it skips on", seed.path, lost.after(MoodEvent.Played(techno[4].path, Heard.MID_SKIP)).lead)
        for (heard in listOf(Heard.KEPT, Heard.REPLAYED, Heard.LATE_SKIP)) {
            val found = lost.after(MoodEvent.Played(techno[0].path, heard))
            assertEquals("$heard", techno[0].path, found.lead)
            assertEquals("$heard", 2.0, found.exemplars.getValue(techno[0].path), 1e-9)
            assertEquals("$heard", 3.0 * 0.85.pow(4) * 0.3, found.exemplars.getValue(seed.path), 1e-9)
        }
        val found = lost.after(MoodEvent.Played(techno[0].path, Heard.KEPT))
        assertEquals("the next one kept is one of the songs learned from", techno[0].path, found.after(MoodEvent.Played(folk[5].path, Heard.KEPT)).lead)
        assertEquals("nor does a pause bring the seed back", techno[0].path, found.rested().lead)
        assertEquals(seed.path, found.firstSong(library, playing = null)!!.lead)
        val changed = found.changeItUp(context(), playing = null)!!
        assertEquals(changed.seed, changed.lead)
        assertFalse("away from the one that led", library.song(changed.seed) in techno)
        val again = folk.filter { it.path !in changed.banned }.take(3).fold(changed) { s, song -> s.after(MoodEvent.Played(song.path, Heard.EARLY_SKIP)) }
        assertFalse("found after Change it up", again.after(MoodEvent.Played(techno[4].path, Heard.LATE_SKIP)).changed)
        assertEquals("without a run of skips the seed leads", seed.path, MoodSession.start(seed.path).after(MoodEvent.Played(techno[0].path, Heard.KEPT)).lead)
    }

    @Test
    fun `the song found keeps its pull once it is no longer among the songs learned from, the first song has none`() {
        val found = listOf(folk[4], folk[8], folk[12]).fold(MoodSession.start(seed.path)) { s, song -> s.after(MoodEvent.Played(song.path, Heard.EARLY_SKIP)) }
            .after(MoodEvent.Played(techno[0].path, Heard.KEPT))
        val later = (folk.drop(1).filter { it.path !in found.banned } + arabic.take(4)).fold(found) { s, song -> s.after(MoodEvent.Played(song.path, Heard.KEPT)) }
        assertTrue("set-up", techno[0].path !in later.exemplars && seed.path !in later.exemplars)
        // One song like the one found alone, one like the first song alone.
        val sound = Similarity { a, b -> if ((a == techno[0] && b == techno[1]) || (a == seed && b == arabic[4])) 1.0 else 0.0 }
        val ctx = context(sound = sound)
        assertEquals(List(5) { techno[1] }, List(5) { moodPicks(later.copy(soundFirst = true), ctx, listOf(arabic[3]), 1, Random(it), firstSlot = 0).single().song })
        val scores = moodScores(later, ctx, SimKind.SOUND).toMap()
        assertEquals(0.0, scores.getValue(arabic[4]) - scores.getValue(arabic[5]), 1e-9)
    }

    @Test
    fun `after a long pause the rejections and the skips in a row are let go, the songs it learns from kept`() {
        val lost = listOf(techno[0], techno[4], techno[1]).fold(MoodSession.start(seed.path).after(MoodEvent.Played(folk[5].path, Heard.KEPT))) { s, song ->
            s.after(MoodEvent.Played(song.path, Heard.EARLY_SKIP))
        }
        val rested = lost.rested()
        assertTrue(rested.rejected.isEmpty())
        assertEquals(0, rested.skipStreak)
        assertFalse(rested.chips)
        assertEquals(0.15, rested.anchor, 1e-9)
        assertEquals(lost.exemplars, rested.exemplars)
        assertEquals(lost.banned, rested.banned)
    }

    @Test
    fun `More like the first song goes back to the seed alone`() {
        val wandered = MoodSession.start(seed.path).after(MoodEvent.Played(arabic[0].path, Heard.KEPT)).after(MoodEvent.Played(techno[0].path, Heard.EARLY_SKIP))
        val back = wandered.firstSong(library, playing = null)!!
        assertEquals(mapOf(seed.path to 3.0), back.exemplars)
        assertEquals(0.15, back.anchor, 1e-9)
        assertTrue(techno[0].path in back.banned)
    }

    // The picks

    @Test
    fun `from a folk seed the best songs are folk, never techno while the genre holds`() {
        val ranked = moodScores(MoodSession.start(seed.path), context())
        assertTrue(ranked.isNotEmpty())
        assertTrue(ranked.none { it.first.genre == "Techno" })
        assertTrue(ranked.none { it.first == seed })
    }

    @Test
    fun `the songs it learns from pull the picks toward them`() {
        val ctx = context()
        val start = moodScores(MoodSession.start(seed.path), ctx).map { it.first }
        val learned = listOf(arabic[0], arabic[5]).fold(MoodSession.start(seed.path)) { s, song -> s.after(MoodEvent.Played(song.path, Heard.KEPT)) }
        val after = moodScores(learned, ctx).map { it.first }
        val share = { list: List<Song> -> list.take(6).count { it in arabic } }
        assertTrue("before ${share(start)}, after ${share(after)}", share(after) > share(start))
    }

    @Test
    fun `an early skip lowers the songs most like it`() {
        val ctx = context()
        val neighbour = folk[3]
        val before = moodScores(MoodSession.start(seed.path), ctx).first { it.first == neighbour }.second
        val skipped = MoodSession.start(seed.path).after(MoodEvent.Played(folk[2].path, Heard.EARLY_SKIP))
        val after = moodScores(skipped, ctx).first { it.first == neighbour }.second
        assertTrue("before $before, after $after", after < before)
        assertTrue(moodScores(skipped, ctx).none { it.first == folk[2] })
    }

    @Test
    fun `a song played more often around the seed ranks higher, whatever else it is played with`() {
        val others = folk.drop(12)
        val near = folk[5]
        val far = folk[9]
        val follows = mapOf(seed.path to listOf(Follow(near.path, 4.0), Follow(far.path, 1.0)), near.path to others.map { Follow(it.path, 10.0) })
        val taste = taste()
        val alike = Likeness(library, follows, emptyMap(), taste.similar)
        val scores = moodScores(MoodSession.start(seed.path), context(taste, likeness = alike)).toMap()
        assertTrue("${scores[near]} ${scores[far]}", scores.getValue(near) > scores.getValue(far))
    }

    @Test
    fun `picks keep the artist and album rules, and never hold a song to avoid or one banned`() {
        val banned = MoodSession.start(seed.path).after(MoodEvent.Never(folk[4].path))
        val picks = moodPicks(banned, context(avoid = setOf(folk[8].path)), before = listOf(seed), count = 8, random = Random(7), firstSlot = 0)
        val songs = listOf(seed) + picks.map { it.song }
        songs.windowed(4).forEach { w -> assertTrue(w.drop(1).none { it.artist == w[0].artist }) }
        songs.windowed(3).forEach { w -> assertFalse(w.all { albumKey(it) == albumKey(w[0]) }) }
        assertTrue(picks.none { it.song == folk[4] || it.song == folk[8] })
        assertTrue(picks.all { it.chance > 0.0 && it.chance <= 1.0 })
    }

    @Test
    fun `it never explores in the first two songs, then about one in six, and stops after two explore skips`() {
        val ctx = context()
        val first = moodPicks(MoodSession.start(seed.path), ctx, listOf(seed), count = 12, random = Random(3), firstSlot = 0)
        assertFalse(first[0].explore || first[1].explore)
        assertEquals(listOf(5, 11), first.withIndex().filter { it.value.explore }.map { it.index })
        assertTrue(first.filter { it.explore }.all { it.reason.kind == ReasonKind.EXPLORE })
        var session = MoodSession.start(seed.path).offered(first)
        first.filter { it.explore }.forEach { session = session.after(MoodEvent.Played(it.song.path, Heard.EARLY_SKIP)).after(MoodEvent.Played(folk[5].path, Heard.KEPT)) }
        val later = moodPicks(session, ctx, listOf(seed), count = 12, random = Random(3), firstSlot = 12)
        assertTrue(later.none { it.explore })
    }

    @Test
    fun `a pick says why, started with the seed at first, kept once it learned`() {
        val ctx = context()
        assertEquals(MoodReason(ReasonKind.STARTED, seed.path), moodPicks(MoodSession.start(seed.path), ctx, listOf(seed), 1, Random(1), firstSlot = 0)[0].reason)
        val kept = (0 until 3).fold(MoodSession.start(seed.path)) { s, _ -> s.after(MoodEvent.Played(arabic[0].path, Heard.REPLAYED)) }
        val reason = moodPicks(kept, ctx, listOf(seed), 1, Random(1), firstSlot = 0)[0].reason
        assertEquals(ReasonKind.KEPT, reason.kind)
        assertEquals(arabic[0].path, reason.path)
    }

    @Test
    fun `a pick is like the songs kept when they brought it together and none alone, and says nothing when no song did`() {
        val ctx = context()
        // Three songs kept as much as each other, the first song long left behind.
        val kept = MoodSession.start(seed.path).copy(exemplars = arabic.take(3).associate { it.path to 1.0 }, anchor = 0.0)
        assertEquals(MoodReason(ReasonKind.KEPT_SONGS, null), moodPicks(kept, ctx, listOf(seed), 1, Random(1), firstSlot = 0)[0].reason)
        // Like nothing the session knows: the time of day and a little liking brought it.
        val lost = MoodSession.start(seed.path).copy(anchor = 0.0, exemplars = mapOf(seed.path to 1.0))
        val unlike = MoodContext(library, ctx.likeness, ctx.taste, emptySet(), now, amman, sound = Similarity { _, _ -> 0.0 })
        assertEquals(MoodReason(ReasonKind.NONE, null), moodPicks(lost.copy(soundFirst = true), unlike, listOf(seed), 1, Random(1), firstSlot = 0)[0].reason)
    }

    /** [count] songs of [genre] by [artists] artists, the n-th from the year [year] makes of it. */
    private fun shelf(genre: String, count: Int, artists: Int, year: (Int) -> Int): List<Song> = (0 until count).map { n ->
        song("Music/$genre/$n.mp3", title = "$genre $n", artist = "$genre ${n % artists}", album = "$genre ${n % artists}", genre = genre, year = year(n))
    }

    private fun on(songs: List<Song>, avoid: List<Song> = emptyList()): MoodContext {
        val library = Library.of(songs, Settings())
        val taste = Taste.of(emptyList(), library, emptyMap(), now, amman)
        return MoodContext(library, Likeness(library, taste.follows, emptyMap(), taste.similar), taste, avoid.mapTo(HashSet()) { it.path }, now, amman)
    }

    @Test
    fun `with too few songs of its genre left, the closest others fill the missing places, those alone and without a reason`() {
        val rock = shelf("Rock", 24, 12) { 2004 }
        val ctx = on(rock + shelf("Disco", 60, 20) { 1975 } + shelf("Jazz", 12, 12) { 2004 }, avoid = rock.drop(2))
        repeat(20) { n ->
            val picks = moodPicks(MoodSession.start(rock[0].path), ctx, listOf(rock[0]), count = 3, random = Random(n), firstSlot = 0)
            assertEquals("$n", listOf("Rock", "Jazz", "Jazz"), picks.map { it.song.genre })
            assertEquals("$n", rock[1], picks[0].song)
            assertEquals("$n", MoodReason(ReasonKind.STARTED, rock[0].path), picks[0].reason)
            assertEquals("$n", List(2) { MoodReason(ReasonKind.NONE, null) }, picks.drop(1).map { it.reason })
        }
    }

    @Test
    fun `with only artists just played left, each comes again as late as it can, after the other genres' songs`() {
        fun picks(songs: List<Song>, before: List<Song>, n: Int) = moodPicks(MoodSession.start(songs[0].path), on(songs), before, count = 6, random = Random(n), firstSlot = 0)
        val three = shelf("Rock", 24, 3) { 2004 }
        val two = shelf("Rock", 24, 2) { 2004 }
        val one = shelf("Rock", 24, 1) { 2004 }
        repeat(20) { n ->
            assertEquals("$n", List(2) { listOf("Rock 0", "Rock 1", "Rock 2") }.flatten(), picks(three, three.take(3), n).map { it.song.artist })
            val mixed = picks(two + shelf("Jazz", 3, 3) { 2004 }, two.take(2), n)
            assertEquals("$n", listOf("Jazz", "Jazz", "Rock", "Rock", "Jazz", "Rock"), mixed.map { it.song.genre })
            assertEquals("$n", listOf("Rock 0", "Rock 1", "Rock 0"), mixed.map { it.song }.filter { it.genre == "Rock" }.map { it.artist })
            assertEquals("$n", mixed.map { it.song.genre == "Jazz" }, mixed.map { it.reason.kind == ReasonKind.NONE })
            assertEquals("$n, one album", 6, picks(one, one.take(3), n).map { it.song.path }.distinct().size)
        }
    }

    @Test
    fun `with songs enough of its genre the picks are the genre's, the same as ever`() {
        val rock = shelf("Rock", 60, 20) { 1990 + it % 20 }
        val jazz = shelf("Jazz", 60, 20) { 1990 + it % 20 }
        val session = MoodSession.start(rock[0].path).after(MoodEvent.Played(rock[5].path, Heard.KEPT))
        val picks = moodPicks(session, on(rock + jazz), listOf(rock[0], rock[5]), count = 12, random = Random(11), firstSlot = 1)
        assertEquals("Rock 3 STARTED, Rock 2 STARTED, Rock 20 STARTED, Rock 48 STARTED, Rock 31 EXPLORE, Rock 12 STARTED, Rock 4 STARTED, Rock 40 STARTED, Rock 45 STARTED, Rock 49 STARTED, Rock 41 EXPLORE, Rock 23 STARTED", picks.joinToString { "${it.song.title} ${it.reason.kind}" })
        // Also when it has learned from so many of the other genre that those songs score higher.
        val learned = jazz.take(8).fold(session) { s, song -> s.after(MoodEvent.Played(song.path, Heard.KEPT)) }
        assertEquals(List(12) { "Rock" }, moodPicks(learned, on(rock + jazz), listOf(rock[0], rock[5]), count = 12, random = Random(11), firstSlot = 1).map { it.song.genre })
    }

    @Test
    fun `Change it up starts again from a song unlike the one it left`() {
        val ctx = context()
        val stuck = listOf(folk[4], folk[8], folk[12]).fold(MoodSession.start(seed.path)) { s, song -> s.after(MoodEvent.Played(song.path, Heard.EARLY_SKIP)) }
        val changed = stuck.changeItUp(ctx, playing = null)!!
        assertTrue(changed.seed != seed.path)
        assertTrue(changed.changed)
        assertTrue(ctx.likeness.sim(seed, library.song(changed.seed)!!) < ctx.likeness.sim(seed, folk[1]))
        assertEquals(ReasonKind.CHANGED, moodPicks(changed, ctx, listOf(seed), 1, Random(1), firstSlot = 3)[0].reason.kind)
        assertTrue(stuck.banned.all { it in changed.banned })
        // A song kept since ends the new start, and the song KJB changed to is still none the user started with.
        val on = changed.after(MoodEvent.Played(library.songs.first { it.path != changed.seed && it.genre == library.song(changed.seed)!!.genre }.path, Heard.KEPT))
        assertFalse(on.changed)
        val kinds = moodPicks(on, ctx, listOf(seed), 12, Random(1), firstSlot = 3).map { it.reason.kind }
        assertFalse("$kinds", ReasonKind.STARTED in kinds)
        val first = moodPicks(stuck.firstSong(library, playing = null)!!, ctx, listOf(seed), 1, Random(1), firstSlot = 3)[0].reason
        assertEquals("More like the first song, still there", MoodReason(ReasonKind.STARTED, seed.path), first)
    }

    @Test
    fun `the time of day is a soft hint, a song played at this hour ranks a little higher, and none is left out for it`() {
        val night = now - 7 * day
        val morning = ZonedDateTime.parse("2026-11-19T09:00+03:00").toInstant().toEpochMilli()
        val plays = buildList {
            // 30 keeps at this hour make the hint count; then one song is a night song, its twin a morning one.
            repeat(30) { add(play(techno[it % 8], PlayEnd.FINISHED, techno[0].durationMs, StartedBy.PICKED, at = night - it * day)) }
            repeat(4) { add(play(folk[5], PlayEnd.FINISHED, folk[5].durationMs, StartedBy.PICKED, at = night - 100 * day - it * day)) }
            repeat(4) { add(play(folk[9], PlayEnd.FINISHED, folk[9].durationMs, StartedBy.PICKED, at = morning - 100 * day - it * day)) }
        }.sortedBy { it.startedAt }
        val ctx = context(taste(plays))
        val scores = moodScores(MoodSession.start(seed.path), ctx).toMap()
        val atNight = scores.getValue(folk[5]) - scores.getValue(folk[9])
        val inTheMorning = moodScores(MoodSession.start(seed.path), MoodContext(library, ctx.likeness, ctx.taste, emptySet(), morning + 7 * day, amman)).toMap()
        assertTrue(atNight > inTheMorning.getValue(folk[5]) - inTheMorning.getValue(folk[9]))
        assertTrue(folk[9] in scores)
    }

    // Metadata and sound, interleaved (KJB 4.2 sa1, item 136)

    /** A sound similarity that hears only the Arabic songs as like anything: its picks are easy to tell from metadata's. */
    private val arabicSound = Similarity { _, b -> if (b in arabic) 1.0 else 0.0 }

    @Test
    fun `with a sound similarity the picks take turns, from the side the session starts with, each from its own ranking`() {
        val ctx = context(sound = arabicSound)
        val soundFirst = moodPicks(MoodSession.start(seed.path).copy(soundFirst = true), ctx, listOf(seed), count = 4, random = Random(2), firstSlot = 0)
        assertEquals(listOf(SimKind.SOUND, SimKind.METADATA, SimKind.SOUND, SimKind.METADATA), soundFirst.map { it.sim })
        assertTrue(soundFirst.filter { it.sim == SimKind.SOUND }.all { it.song in arabic })
        val metadataFirst = moodPicks(MoodSession.start(seed.path), ctx, listOf(seed), count = 4, random = Random(2), firstSlot = 0)
        assertEquals(listOf(SimKind.METADATA, SimKind.SOUND, SimKind.METADATA, SimKind.SOUND), metadataFirst.map { it.sim })
        // The turns follow the slot in the session, not the call: slot 3 of a session that starts with sound is metadata's.
        assertEquals(listOf(SimKind.METADATA, SimKind.SOUND), moodPicks(MoodSession.start(seed.path).copy(soundFirst = true), ctx, listOf(seed), 2, Random(2), firstSlot = 3).map { it.sim })
        // An exploration takes its slot's turn too (slot 5 explores).
        val explored = moodPicks(MoodSession.start(seed.path), ctx, listOf(seed), 1, Random(2), firstSlot = 5).single()
        assertTrue(explored.explore)
        assertEquals(SimKind.SOUND, explored.sim)
    }

    @Test
    fun `without a sound similarity every pick is metadata's`() {
        val picks = moodPicks(MoodSession.start(seed.path).copy(soundFirst = true), context(), listOf(seed), count = 6, random = Random(2), firstSlot = 0)
        assertTrue(picks.all { it.sim == SimKind.METADATA })
    }
}
