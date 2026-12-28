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
        assertEquals(Heard.LATE_SKIP, heardOf(play(s, PlayEnd.NEXT, s.durationMs * 3 / 4), s.durationMs))
        assertEquals(Heard.MID_SKIP, heardOf(play(s, PlayEnd.NEXT, s.durationMs * 2 / 5), s.durationMs))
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
        val back = wandered.firstSong()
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
    fun `a song is scored by the walk from the songs the session knows, never from each candidate`() {
        // From the seed, near is its strongest link and far a weak one; from each of them the seed reads the other way round:
        // near has stronger links of its own, far has only the seed.
        val others = folk.drop(12)
        val near = folk[5]
        val far = folk[9]
        val follows = mapOf(seed.path to listOf(Follow(near.path, 4.0), Follow(far.path, 1.0)), near.path to others.map { Follow(it.path, 10.0) })
        val taste = taste()
        val alike = Likeness(library, follows, emptyMap(), taste.similar)
        val walks = listOf(alike.sim(seed, near), alike.sim(seed, far), alike.sim(near, seed), alike.sim(far, seed))
        assertTrue("$walks", walks[0] > walks[1] && walks[2] < walks[3])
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

    @Test
    fun `Change it up starts again from a song unlike the one it left`() {
        val ctx = context()
        val stuck = listOf(folk[4], folk[8], folk[12]).fold(MoodSession.start(seed.path)) { s, song -> s.after(MoodEvent.Played(song.path, Heard.EARLY_SKIP)) }
        val changed = stuck.changeItUp(ctx)
        assertTrue(changed.seed != seed.path)
        assertTrue(changed.changed)
        assertTrue(ctx.likeness.sim(seed, library.song(changed.seed)!!) < ctx.likeness.sim(seed, folk[1]))
        assertEquals(ReasonKind.CHANGED, moodPicks(changed, ctx, listOf(seed), 1, Random(1), firstSlot = 3)[0].reason.kind)
        assertTrue(stuck.banned.all { it in changed.banned })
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
