package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.albumKey
import app.lyrify.library.song
import app.lyrify.player.SourceKind
import app.lyrify.settings.Adventure
import app.lyrify.settings.Settings
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

/** Buckets, the mix, reasons and the four surfaces, over a made-up library. Made-up names only. */
class PicksTest {
    private val amman = ZoneId.of("Asia/Amman")
    private val now = ZonedDateTime.parse("2026-11-22T12:00+03:00").toInstant().toEpochMilli()
    private val day = DAY_MS.toLong()

    private val artists = listOf("Halden", "The Lowlands", "Mira Solen", "Mara Quinn", "Kestrel", "Bexley Rowe", "The Quiet Fathoms", "Odile Marsh")
    private val genres = listOf("Indie folk", "Dream pop", "Post rock")

    /** 8 artists, 2 albums each of 5 songs: 80 songs, the genre by artist, added a year ago. */
    private val songs: List<Song> = artists.flatMapIndexed { a, artist ->
        (0 until 2).flatMap { b ->
            (0 until 5).map { n ->
                song(
                    "Music/$artist/Album $b/Song $n.mp3", title = "$artist $b $n", artist = artist, album = "$artist Album $b", track = n + 1,
                    genre = genres[a % 3], year = 2000 + a * 3, addedAt = now - 365 * day, id = (a * 100 + b * 10 + n).toLong() + 1,
                )
            }
        }
    }
    private val library = Library.of(songs, Settings())

    private fun of(artist: Int, album: Int, n: Int): Song = songs[artist * 10 + album * 5 + n]

    private fun play(song: Song, at: Long, by: StartedBy = StartedBy.PICKED, how: PlayEnd = PlayEnd.FINISHED, leftAtMs: Long = song.durationMs, shuffled: Boolean = false, source: SourceKind = SourceKind.SONGS) =
        LoggedPlay(song.ref, at, leftAtMs, leftAtMs >= song.durationMs / 2, PlayStart(by, source, shuffled, null), 180, PlayEnded(how, leftAtMs))

    /** Familiar: artists 0 to 3, album 0, each song picked 3 times this month. Rediscover: artists 4 and 5, album 0, 5 plays 200 days ago. */
    private val history: List<LoggedPlay> = buildList {
        for (a in 0..3) for (n in 0 until 5) for (k in 0 until 3) add(play(of(a, 0, n), now - (2 + k * 5 + n) * day - a * 3_600_000L))
        for (a in 4..5) for (n in 0 until 5) for (k in 0 until 5) add(play(of(a, 0, n), now - (200 + k) * day - n * 3_600_000L))
    }.sortedBy { it.startedAt }

    private val taste = Taste.of(history, library, emptyMap(), now, amman)

    // Buckets

    private val target = of(6, 0, 0)

    /** The pools that hold [target], the only song left, after a play of it as [play] makes one, this many [days] ago each, a favourite or not. */
    private fun kinds(vararg days: Int, heart: Boolean = false, play: (Long) -> LoggedPlay = { play(target, it) }): List<Bucket> {
        val plays = days.mapIndexed { i, ago -> play(now - ago * day + i * 600_000L) }.sortedBy { it.startedAt }
        val pools = pools(Taste.of(plays, library, if (heart) mapOf(target.path to 0L) else emptyMap(), now, amman), library, (songs - target).mapTo(HashSet()) { it.path })
        return Bucket.entries.filter { bucket -> pools.of(bucket).any { it.song == target } }
    }

    private fun others(source: SourceKind, by: StartedBy): (Long) -> LoggedPlay = { play(target, it, by = by, source = source) }

    private val shuffled = { at: Long -> play(target, at, by = StartedBy.AUTO, shuffled = true) }
    private val suggested = { at: Long -> play(target, at, by = StartedBy.SUGGESTED) }
    private val half = { at: Long -> play(target, at, how = PlayEnd.NEXT, leftAtMs = target.durationMs / 2) }
    private val import = { at: Long -> LoggedPlay(target.ref, at, 0, counted = true, imported = true) }

    @Test
    fun `a song quiet for 60 days is a rediscovery by its heart or a liking of 3, else one of the rest`() {
        val inOrder = { at: Long -> play(target, at, by = StartedBy.AUTO) }
        val loved = mapOf(
            "picked twice in one day" to kinds(61, 61),
            "in its list in order on three days" to kinds(63, 62, 61, play = inOrder),
            "picked one day and in order the next" to kinds(62, 61) { play(target, it, by = if (it < now - 61 * day) StartedBy.PICKED else StartedBy.NEXT) },
            "shuffled on three days" to kinds(63, 62, 61, play = shuffled),
            "KJB's on twelve days" to kinds(*IntArray(12) { 72 - it }, play = suggested),
            "two plays of an import and one of its own" to kinds(63, 63, 61) { if (it < now - 62 * day) import(it) else play(target, it) },
            "three plays of an import" to kinds(61, 61, 61, play = import),
            "a favourite two Camps put on" to kinds(62, 61, heart = true, play = others(SourceKind.CAMP, StartedBy.AUTO)),
            "60 days to the hour" to kinds(61, 60) { play(target, it - 600_000L) },
        )
        assertEquals(loved.mapValues { listOf(Bucket.REDISCOVER) }, loved)
        val rest = mapOf(
            "in its list in order on two days" to kinds(62, 61, play = inOrder),
            "shuffled on two days" to kinds(62, 61, play = shuffled),
            "KJB's on eleven days" to kinds(*IntArray(11) { 71 - it }, play = suggested),
            "two Camp plays" to kinds(62, 61, play = others(SourceKind.CAMP, StartedBy.AUTO)),
            "tapped in a Camp on nine days" to kinds(69, 68, 67, 66, 65, 64, 63, 62, 61, play = others(SourceKind.CAMP, StartedBy.PICKED)),
            "tapped in the Huddle on nine days" to kinds(69, 68, 67, 66, 65, 64, 63, 62, 61, play = others(SourceKind.HUDDLE, StartedBy.PICKED)),
            "half of it on five days" to kinds(65, 64, 63, 62, 61, play = half),
            "two plays of an import" to kinds(61, 61, play = import),
            "picked once" to kinds(300),
        )
        assertEquals(rest.mapValues { listOf(Bucket.DISCOVER) }, rest)
    }

    @Test
    fun `a song heard lately is familiar when it is liked, a favourite hardly played too, else one of the rest`() {
        val familiar = mapOf(
            "picked on two days" to kinds(3, 2),
            "picked twice 59 days ago" to kinds(59, 59),
            "KJB's twice" to kinds(3, 2, play = suggested),
            "tapped twice in the Huddle" to kinds(3, 2, play = others(SourceKind.HUDDLE, StartedBy.PICKED)),
            "a favourite never played" to kinds(heart = true),
            "a favourite played once, long ago" to kinds(300, heart = true),
            "a favourite two Camps put on" to kinds(3, 2, heart = true, play = others(SourceKind.CAMP, StartedBy.AUTO)),
        )
        assertEquals(familiar.mapValues { listOf(Bucket.FAMILIAR) }, familiar)
        val rest = mapOf(
            "in a Camp only" to kinds(3, 2, play = others(SourceKind.CAMP, StartedBy.AUTO)),
            "in the Huddle only, none tapped" to kinds(3, 2, play = others(SourceKind.HUDDLE, StartedBy.AUTO)),
            "half of it on five days" to kinds(6, 5, 4, 3, 2, play = half),
            "never" to kinds(),
            "once" to kinds(2),
        )
        assertEquals(rest.mapValues { listOf(Bucket.DISCOVER) }, rest)
    }

    @Test
    fun `a loved song none of whose plays counted is familiar, and a rediscovery once it went quiet`() {
        val uncounted = { at: Long -> play(target, at, how = PlayEnd.NEXT, leftAtMs = target.durationMs * 9 / 10).copy(counted = false) }
        assertEquals("lately", listOf(Bucket.FAMILIAR), kinds(3, 2, play = uncounted))
        assertEquals("long ago", listOf(Bucket.REDISCOVER), kinds(62, 61, play = uncounted))
        assertEquals("twice on one day", listOf(Bucket.FAMILIAR), kinds(2, 2, play = uncounted))
        assertEquals("once, not loved", listOf(Bucket.DISCOVER), kinds(2, play = uncounted))
        assertEquals("a favourite, long ago", listOf(Bucket.FAMILIAR), kinds(62, 61, heart = true, play = uncounted))
    }

    @Test
    fun `a song of 35 seconds left at 29 on two days is familiar, and rests no more for a skip before`() {
        val chime = song("Music/Kestrel/Chime.mp3", artist = "Kestrel", durationMs = 35_000, id = 999)
        for (coveredMs in listOf(null, 29_000L)) {
            val heard = listOf(2 * day, day / 4).map { play(chime, now - it, how = PlayEnd.NEXT, leftAtMs = 29_000).copy(counted = false, coveredMs = coveredMs) }
            val skip = play(chime, now - day / 2, by = StartedBy.NEXT, how = PlayEnd.NEXT, leftAtMs = 3_000)
            assertTrue("set-up: it rests", heldBySkips(Taste.of(listOf(heard[0], skip), Library.of(songs + chime, Settings()), emptyMap(), now, amman).songs.getValue(chime.path), now))
            val taste = Taste.of(listOf(heard[0], skip, heard[1]), Library.of(songs + chime, Settings()), emptyMap(), now, amman)
            val mine = taste.songs.getValue(chime.path)
            assertEquals(
                "covered $coveredMs: its kind, picks, early skips, a rest", listOf(Bucket.FAMILIAR, 2, 1, false),
                listOf(bucketOf(taste, chime.path), mine.picks, mine.earlySkips, heldBySkips(mine, now)),
            )
        }
    }

    @Test
    fun `every song of a made-up library that does not rest has a weight above zero and can come in For you`() {
        val made = (0 until 200).map { n -> song("Music/Made/$n.mp3", title = "Made $n", artist = "Made ${n % 40}", album = "Made ${n % 60}", genre = genres[n % 3], id = 5_000L + n) }
        val phone = Library.of(made, Settings())
        repeat(5) { seed ->
            val random = Random(seed)
            val plays = made.flatMap { song ->
                // Each song's plays begin on a day of its own, so some went quiet and some of those were skipped since.
                val from = random.nextInt(1, 300)
                List(random.nextInt(8)) { k ->
                    val at = now - (from + k) * day - random.nextLong(day)
                    when (random.nextInt(5)) {
                        0 -> play(song, now - random.nextInt(1, 90) * day, by = StartedBy.NEXT, how = PlayEnd.NEXT, leftAtMs = 5_000)
                        1 -> play(song, at, by = StartedBy.AUTO, shuffled = true)
                        2 -> play(song, at, by = StartedBy.SUGGESTED)
                        3 -> play(song, at, by = StartedBy.AUTO, source = if (random.nextBoolean()) SourceKind.CAMP else SourceKind.SONGS)
                        else -> play(song, at)
                    }
                }
            }.sortedBy { it.startedAt }
            val taste = Taste.of(plays, phone, made.filter { random.nextInt(20) == 0 }.associate { it.path to 0L }, now, amman)
            val awake = made.filterNot { heldBySkips(taste.songs[it.path], now) }
            val pools = pools(taste, phone, emptySet(), awake.size)
            val placed = Bucket.entries.flatMap(pools::of)
            assertEquals("$seed", awake.map { it.path }.sorted(), placed.map { it.song.path }.sorted())
            assertTrue("$seed: each has a weight", placed.all { it.weight > 0 })
            assertEquals("$seed: For you", awake.map { it.path }.sorted(), forYou(taste, phone, startOf(Adventure.MIX), emptySet(), Random(seed), amman, count = awake.size).map { it.song.path }.sorted())
            // The set-up has the songs this is about: not heard for 60 days, and skipped since or liked less than 3.
            val old = taste.songs.values.filter { it.counted > 1 && !it.favourite && !heldBySkips(it, now) && it.lastPlayedAt!! < now - 60 * day }
            assertTrue("$seed: skipped since", old.count { it.love >= 3 && (it.lastSkipAt ?: 0) > now - 60 * day } >= 3)
            assertTrue("$seed: liked less", old.count { it.love < 3 } >= 3)
        }
    }

    @Test
    fun `opened lyrics or a search alone do not make a song familiar`() {
        val camp = listOf(3, 2).map { others(SourceKind.CAMP, StartedBy.AUTO)(now - it * day) }
        for (kind in listOf(InteractionKind.LYRICS_OPENED, InteractionKind.SEARCH_PICK)) {
            val looked = List(5) { Interaction(now - day, kind, song = target.ref) }
            assertEquals("$kind", Bucket.DISCOVER, bucketOf(Taste.of(camp, library, emptyMap(), now, amman, interactions = looked), target.path))
        }
    }

    @Test
    fun `a song heard before is never called new, whatever brings it`() {
        val heard = mapOf(
            of(0, 1, 0) to { at: Long -> play(of(0, 1, 0), at, by = StartedBy.AUTO, source = SourceKind.CAMP) },
            of(0, 1, 1) to { at: Long -> play(of(0, 1, 1), at, how = PlayEnd.NEXT, leftAtMs = 100_000) },
            of(0, 1, 3) to { at: Long -> play(of(0, 1, 3), at, how = PlayEnd.NEXT, leftAtMs = 40_000) },
            of(0, 1, 4) to { at: Long -> play(of(0, 1, 4), at, how = PlayEnd.NEXT, leftAtMs = 3_000) },
        )
        for (ago in listOf(3, 100)) for ((song, play) in heard) {
            val taste = Taste.of((history + listOf(play(now - ago * day), play(now - (ago + 1) * day))).sortedBy { it.startedAt }, library, emptyMap(), now, amman)
            assertEquals("${song.title}, $ago days ago", Reason.MoreFrom("Halden"), forYouSays(song, taste, library))
        }
        assertEquals(Reason.NewFrom("Halden"), forYouSays(of(0, 1, 2), taste, library))
    }

    @Test
    fun `the pools hold familiar, quiet loved and new songs, without the songs to avoid`() {
        val avoid = setOf(of(0, 0, 0).path, of(4, 0, 0).path, of(6, 1, 4).path)
        val pools = pools(taste, library, avoid)
        assertEquals((0..3).flatMap { a -> (0 until 5).map { of(a, 0, it).path } }.toSet() - avoid, pools.familiar.map { it.song.path }.toSet())
        assertEquals((4..5).flatMap { a -> (0 until 5).map { of(a, 0, it).path } }.toSet() - avoid, pools.rediscover.map { it.song.path }.toSet())
        assertEquals(80 - 30 - 1, pools.discover.size)
        assertTrue(pools.discover.none { it.song.path in avoid })
        assertTrue(pools.familiar.all { it.bucket == Bucket.FAMILIAR } && pools.rediscover.all { it.bucket == Bucket.REDISCOVER } && pools.discover.all { it.bucket == Bucket.DISCOVER })
    }

    @Test
    fun `a new song of a liked artist weighs more than one of an artist never played`() {
        val discover = pools(taste, library, emptySet()).discover.associate { it.song.path to it.weight }
        assertTrue((discover[of(0, 1, 0).path] ?: 0.0) > (discover[of(6, 0, 0).path] ?: 0.0))
        assertTrue((discover[of(6, 0, 0).path] ?: 0.0) > 0)
    }

    @Test
    fun `a song that rests from its skips is in no pool, and friends never rescue it`() {
        val skipped = of(6, 0, 0)
        val skips = List(4) { play(skipped, now - (3 + it) * day, how = PlayEnd.NEXT, leftAtMs = 3_000) }
        val friends = List(5) { FriendPlay("f$it", skipped.title, skipped.artist, null, null, now - day, favourite = true) }
        val withSkips = Taste.of((history + skips).sortedBy { it.startedAt }, library, emptyMap(), now, amman, friendPlays = friends)
        val pools = pools(withSkips, library, emptySet())
        assertFalse((pools.familiar + pools.rediscover + pools.discover).any { it.song.path == skipped.path })
    }

    @Test
    fun `friends add a small, capped boost to a new song, below a liked artist's song`() {
        val friendSong = of(7, 0, 0)
        val friends = List(6) { FriendPlay("f$it", friendSong.title, friendSong.artist, null, null, now - day, favourite = true) }
        val withFriends = Taste.of(history, library, emptyMap(), now, amman, friendPlays = friends)
        val discover = pools(withFriends, library, emptySet()).discover.associate { it.song.path to it.weight }
        assertTrue((discover[friendSong.path] ?: 0.0) > (discover[of(7, 0, 1).path] ?: 0.0))
        assertTrue((discover[friendSong.path] ?: 0.0) < (discover[of(0, 1, 0).path] ?: 0.0))
    }

    // The mix

    @Test
    fun `the mix starts about 1 suggestion in 3 for Mix, fewer for Familiar, more for Discover`() {
        assertEquals(Mix(1.0 / 3, 0.5), startOf(Adventure.MIX))
        assertEquals(Mix(0.2, 0.35), startOf(Adventure.FAMILIAR))
        assertEquals(Mix(0.5, 0.6), startOf(Adventure.DISCOVER))
        // What Smart shuffle's message and card say: about 1 song in 3 for Mix, 1 in 5 for Familiar, 1 in 2 for Discover.
        assertEquals(listOf(5, 3, 2), Adventure.entries.map { startOf(it).oneIn })
        assertEquals(6, Mix(0.01, 0.5).oneIn)
    }

    @Test
    fun `a play a suggestion started is an outcome, in the bucket its song was in then`() {
        val newSong = of(6, 0, 0)
        val plays = (history + play(newSong, now - day, by = StartedBy.SUGGESTED) + play(of(4, 0, 0), now - 2 * day, by = StartedBy.SUGGESTED, how = PlayEnd.NEXT, leftAtMs = 2_000))
            .sortedBy { it.startedAt }
        val outcomes = Taste.of(plays, library, emptyMap(), now, amman).outcomes
        assertEquals(listOf(Outcome(now - 2 * day, Bucket.REDISCOVER), Outcome(now - day, Bucket.DISCOVER)), outcomes)
        // Loved, or a favourite, only since: neither was so then.
        fun then(heartAt: Long?) = Taste.of(
            listOf(shuffled(now - 100 * day), shuffled(now - 99 * day), suggested(now - 20 * day), play(target, now - 10 * day), play(target, now - 9 * day)),
            library, heartAt?.let { mapOf(target.path to it) }.orEmpty(), now, amman,
        ).outcomes.single().bucket
        assertEquals(listOf(Bucket.DISCOVER, Bucket.DISCOVER, Bucket.REDISCOVER), listOf(null, now - 5 * day, now - 50 * day).map(::then))
    }

    // Reasons

    private fun moment(text: String): Long = ZonedDateTime.parse(text).toInstant().toEpochMilli()

    /** Why For you brings [song], the only one of [library] it may take. */
    private fun forYouSays(song: Song, taste: Taste, library: Library): Reason? =
        forYou(taste, library, startOf(Adventure.MIX), library.songs.mapTo(HashSet()) { it.path } - song.path, Random(1), amman).single().also { assertEquals(song, it.song) }.reason

    private fun known(songs: Map<String, SongTaste> = emptyMap(), likings: Map<String, Liking> = emptyMap(), artists: Map<String, Double> = emptyMap(), albums: Map<String, Double> = emptyMap(), genres: Map<String, Double> = emptyMap(), friends: Map<String, FriendLove> = emptyMap(), similar: Map<String, List<SimilarArtist>> = emptyMap()) =
        Taste(now, Weights(), songs, likings, artists, albums, genres, emptyMap(), friends, emptySet(), similar, yours = similar.keys)

    @Test
    fun `a song of your own says what gave half of its place, its picks, its heart or the months it was gone, and one its looks brought says nothing`() {
        val copper = song("Music/Copper Sky.mp3", artist = "Halden", id = 1)
        val harbour = song("Music/Harbour Glass.mp3", artist = "Mara Quinn", id = 2)
        val lantern = song("Music/Paper Lantern.mp3", artist = "Bexley Rowe", id = 3)
        val ember = song("Music/Ember Road.mp3", artist = "Odile Marsh", id = 4)
        val small = Library.of(listOf(copper, harbour, lantern, ember), Settings())
        val plays = listOf(2, 7, 12).map { play(copper, now - it * day) } +
            listOf(9, 16).map { play(harbour, now - it * day, by = StartedBy.AUTO) } +
            listOf(36, 49).map { play(lantern, now - it * day, by = StartedBy.AUTO) } +
            (0 until 5).map { play(ember, now - (80 + it) * day) }
        val opened = List(5) { Interaction(now - (it + 1) * day, InteractionKind.LYRICS_OPENED, song = lantern.ref) }
        val taste = Taste.of(plays.sortedBy { it.startedAt }, small, mapOf(harbour.path to 0L), now, amman, interactions = opened)

        assertEquals(Reason.Picked(3, moment("2026-11-15T00:00+03:00")), forYouSays(copper, taste, small))
        assertEquals(Reason.Favourite, forYouSays(harbour, taste, small))
        assertNull(forYouSays(lantern, taste, small))
        assertEquals(Reason.NotSince(now - 80 * day), forYouSays(ember, taste, small))
    }

    @Test
    fun `a new song says the artist, the genre or the friends that gave half of its place, and nothing when two gave a little less each`() {
        val low = song("Music/Low Sun.mp3", artist = "Kestrel", album = "Low Sun", genre = "Dream pop", id = 1)
        val tide = song("Music/Tide Lines.mp3", artist = "Nobody Yet", genre = "Dream pop", id = 2)
        val slow = song("Music/Slow Ferry.mp3", artist = "Kestrel", genre = "Dream pop", id = 3)
        val bus = song("Music/Night Bus.mp3", artist = "Nobody Yet", id = 4)
        val cousin = song("Music/Second Shore.mp3", artist = "Odile Marsh", id = 5)
        val copper = song("Music/Copper Sky.mp3", artist = "Kestrel", genre = "Dream pop", id = 6)
        val drift = song("Music/Far Drift.mp3", artist = "Kestrel", genre = "Dream pop", id = 7)
        val small = Library.of(listOf(low, tide, slow, bus, cousin, copper, drift), Settings())
        val played = Taste.of((heard(copper, 3) + heard(drift, 2)).sortedBy { it.startedAt }, small, emptyMap(), now, amman).songs
        val oneSong = Taste.of(heard(copper, 5), small, emptyMap(), now, amman).songs

        assertEquals(Reason.NewFrom("Kestrel"), forYouSays(low, known(played, artists = mapOf("Kestrel" to 0.9), genres = mapOf("Dream pop" to 0.4), albums = mapOf(albumKey(low)!! to 0.2)), small))
        assertEquals(Reason.LikedGenre("Dream pop"), forYouSays(tide, known(played, genres = mapOf("Dream pop" to 1.0)), small))
        // Most of its place, but not one "you play a lot": the words would not be true.
        assertNull(forYouSays(low, known(oneSong, artists = mapOf("Kestrel" to 0.9)), small))
        assertNull(forYouSays(tide, known(oneSong, genres = mapOf("Dream pop" to 1.0)), small))
        assertNull(forYouSays(slow, known(played, artists = mapOf("Kestrel" to 0.4), genres = mapOf("Dream pop" to 0.8)), small))
        assertEquals(Reason.Friends(2), forYouSays(bus, known(friends = mapOf(bus.path to FriendLove(2, 1))), small))
        // What friends only played this week brings a song a little, and is told nowhere, as in 4.7.0.
        assertNull(forYouSays(bus, known(friends = mapOf(bus.path to FriendLove(0, 7))), small))
        val alike = mapOf("Kestrel" to listOf(SimilarArtist("Odile Marsh", 0.9f)))
        assertEquals(Reason.LikeArtist("Kestrel", often = true), forYouSays(cousin, known(played, artists = mapOf("Kestrel" to 0.9), similar = alike), small))
        // Nobody known yet: every song comes by chance alone.
        assertNull(forYouSays(low, known(), small))
    }

    /** [song] come on and heard to its end on [times] days this month. */
    private fun heard(song: Song, times: Int): List<LoggedPlay> = List(times) { play(song, now - (times + 1 - it) * day, by = StartedBy.AUTO) }

    @Test
    fun `an artist or a genre is one you play a lot from 4 plays on of 2 songs on 2 days`() {
        val copper = song("Music/Copper Sky.mp3", artist = "Kestrel", genre = "Dream pop", id = 1)
        val low = song("Music/Low Sun.mp3", artist = "Kestrel", id = 2)
        val tide = song("Music/Tide Lines.mp3", artist = "Nobody Yet", genre = "Dream pop", id = 3)
        val cousin = song("Music/Second Shore.mp3", artist = "Odile Marsh", id = 4)
        val drift = song("Music/Far Drift.mp3", artist = "Kestrel", genre = "Dream pop", id = 5)
        val small = Library.of(listOf(copper, low, tide, cousin, drift), Settings())
        val alike = mapOf("Kestrel" to listOf(SimilarArtist("Odile Marsh", 0.9f)))
        fun tasteOf(vararg plays: LoggedPlay, hearts: Map<String, Long> = emptyMap()) = Taste.of(plays.sortedBy { it.startedAt }, small, hearts, now, amman, similar = alike)
        fun on(song: Song, vararg days: Int, source: SourceKind = SourceKind.SONGS) = Array(days.size) { play(song, now - days[it] * day + it * 300_000L, by = StartedBy.AUTO, source = source) }
        fun says(taste: Taste) = listOf(low, tide, cousin).map { forYouSays(it, taste, small) } + moreLike(taste, small, Seed.OfSong(low), setOf(Basis.ARTIST), emptySet(), amman).picks.single { it.song == cousin }.reason

        val little = listOf(null, null, null, Reason.LikeArtist("Kestrel", often = false))
        val aLot = listOf(Reason.NewFrom("Kestrel"), Reason.LikedGenre("Dream pop"), null, Reason.LikeArtist("Kestrel", often = true))
        assertEquals("one play", little, says(tasteOf(*on(copper, 2))))
        assertEquals("a heart and no play", little, says(tasteOf(hearts = mapOf(copper.path to 0L))))
        assertEquals("3 plays of 2 songs on 2 days", little, says(tasteOf(*on(copper, 3, 2), *on(drift, 2))))
        assertEquals("6 plays of one song", little.toMutableList().also { it[2] = Reason.LikeArtist("Kestrel", often = false) }, says(tasteOf(*on(copper, 7, 6, 5, 4, 3, 2))))
        assertEquals("6 plays of 2 songs on one day", little.toMutableList().also { it[2] = Reason.LikeArtist("Kestrel", often = false) }, says(tasteOf(*on(copper, 2, 2, 2), *on(drift, 2, 2, 2))))
        assertEquals("4 of 6 plays in a Camp", little, says(tasteOf(*on(copper, 5, 4, 3, 2, source = SourceKind.CAMP), *on(drift, 3, 2))))
        assertEquals("4 plays of 2 songs on 2 days", aLot, says(tasteOf(*on(copper, 3, 2), *on(drift, 3, 2))))
        assertEquals("14 plays", aLot.toMutableList().also { it[2] = Reason.LikeArtist("Kestrel", often = true) }, says(tasteOf(*on(copper, 8, 7, 6, 5, 4, 3, 2), *on(drift, 8, 7, 6, 5, 4, 3, 2))))
    }

    @Test
    fun `the days an artist was played on are those where each play was`() {
        val (copper, drift, low) = listOf("Copper Sky", "Far Drift", "Low Sun").mapIndexed { n, title -> song("Music/$title.mp3", artist = "Kestrel", id = n + 1L) }
        val small = Library.of(listOf(copper, drift, low), Settings())
        val midnight = ZonedDateTime.parse("2026-11-20T00:00+03:00").toInstant().toEpochMilli()
        // Two songs at each of the hours from midnight on the phone's clock, played three hours west of it.
        fun says(vararg hours: Int) = hours.flatMap { hour -> listOf(copper, drift).mapIndexed { n, song -> play(song, midnight + hour * 3_600_000L + n * 300_000L, by = StartedBy.AUTO).copy(zoneOffsetMinutes = 0) } }
            .let { forYouSays(low, Taste.of(it, small, emptyMap(), now, amman), small) }
        assertEquals("one evening there, two days on the phone", null, says(-1, 1))
        assertEquals("two days there, one on the phone", Reason.NewFrom("Kestrel"), says(2, 4))
    }

    @Test
    fun `a tag that says the genre is unknown is no genre you play a lot`() {
        fun liked(tag: String): Pair<Boolean, Reason?> {
            val played = listOf("Copper Sky", "Far Drift").mapIndexed { i, title -> song("Music/$title.mp3", artist = "Kestrel", genre = tag, id = i + 1L) }
            val tide = song("Music/Tide Lines.mp3", artist = "Nobody Yet", genre = tag, id = 3)
            val small = Library.of(played + tide, Settings())
            val taste = Taste.of(played.flatMap { heard(it, times = 6) }.sortedBy { it.startedAt }, small, emptyMap(), now, amman)
            return (taste.genre(tag) > 0) to forYouSays(tide, taste, small)
        }
        assertEquals(true to Reason.LikedGenre("Dream pop"), liked("Dream pop"))
        val unnamed = listOf("Other", "Unknown", "Unknown genre", "<unknown>", "None")
        assertEquals(unnamed.associateWith { false to null }, unnamed.associateWith(::liked))
    }

    @Test
    fun `More like this brings a song picked after another or before it, and says nothing of that`() {
        val copper = song("Music/Copper Sky.mp3", artist = "Halden", id = 1)
        val pier = song("Music/Far Pier.mp3", artist = "Odile Marsh", id = 2)
        val small = Library.of(listOf(copper, pier), Settings())
        fun one(first: Song, next: Song, days: Int, by: StartedBy = StartedBy.PICKED, shuffled: Boolean = false) =
            listOf(play(first, now - days * day, by = StartedBy.AUTO), play(next, now - days * day + first.durationMs, by = by, shuffled = shuffled))
        fun brought(vararg plays: List<LoggedPlay>) =
            moreLike(Taste.of(plays.toList().flatten().sortedBy { it.startedAt }, small, emptyMap(), now, amman), small, Seed.OfSong(copper), Basis.entries.toSet(), emptySet(), amman).picks.map { it.song to it.reason }

        assertEquals("one shuffled neighbour", emptyList<Any>(), brought(one(copper, pier, 5, StartedBy.AUTO, shuffled = true)))
        assertEquals("in a list in order on three days", emptyList<Any>(), brought(one(copper, pier, 5, StartedBy.AUTO), one(copper, pier, 6, StartedBy.AUTO), one(copper, pier, 7, StartedBy.AUTO)))
        assertEquals("picked before it once", listOf(pier to null), brought(one(pier, copper, 9)))
        assertEquals("picked after it on three days", listOf(pier to null), brought(one(copper, pier, 5), one(copper, pier, 9), one(copper, pier, 12)))
    }

    @Test
    fun `a song played once is more from its artist, not new`() {
        val low = song("Music/Low Sun.mp3", artist = "Kestrel", id = 1)
        val loved = song("Music/Copper Sky.mp3", artist = "Kestrel", id = 2)
        val small = Library.of(listOf(low, loved), Settings())
        val plays = (listOf(play(low, now - 40 * day)) + List(5) { play(loved, now - (it + 2) * day) }).sortedBy { it.startedAt }
        assertEquals(Reason.MoreFrom("Kestrel"), forYouSays(low, Taste.of(plays, small, emptyMap(), now, amman), small))
    }

    @Test
    fun `Autoplay says which of the queue's songs one is by the same artist as`() {
        val glass = song("Music/Glass Road.mp3", artist = "Mira Solen", id = 1)
        val queue = listOf(song("Music/Q/First.mp3", artist = "Mira Solen", id = 2)) + (0 until 3).map { song("Music/Q/Other $it.mp3", artist = "Other $it", id = 10L + it) }
        val small = Library.of(queue + glass, Settings())
        val picks = autoplay(known(), small, startOf(Adventure.MIX), queue, queue.mapTo(HashSet()) { it.path }, Random(1), amman)
        assertEquals(listOf(Pick(glass, Bucket.DISCOVER, Reason.SameArtistAs(queue[0].path), close = true, leaders = queue.reversed().map { it.path }, led = queue[0].path)), picks)
    }

    @Test
    fun `More like this says nothing for a song its genre, a similar artist and your liking brought together`() {
        val copper = song("Music/Copper Sky.mp3", artist = "Halden", genre = "Indie folk", year = 2010, id = 1)
        val pier = song("Music/Far Pier.mp3", artist = "Odile Marsh", genre = "Indie folk", year = 2011, id = 2)
        val small = Library.of(listOf(copper, pier), Settings())
        val alike = mapOf("Halden" to listOf(SimilarArtist("Odile Marsh", 0.5f)))
        fun says(liking: Double, bases: Set<Basis> = Basis.entries.toSet()) =
            moreLike(known(likings = mapOf(pier.path to Liking(liking, 0.0, 0.0)), similar = alike), small, Seed.OfSong(copper), bases, emptySet(), amman).picks.single().reason
        assertNull(says(3.0))
        assertEquals(Reason.SameGenre("Indie folk", sameYears = true), says(0.0))
        assertEquals(Reason.LikeArtist("Halden", often = false), says(0.0, setOf(Basis.ARTIST)))
        assertEquals(Reason.SameYears, says(0.0, setOf(Basis.YEARS)))
    }

    @Test
    fun `of two parts with half each the one nearest to the moment is said, and one with no true words is passed over`() {
        val both = Weighed().add(Part.PLAYS, 1.0) { Reason.HeardToEnd }.add(Part.GENRE, 1.0) { Reason.LikedGenre("Dream pop") }
        assertEquals(Reason.LikedGenre("Dream pop"), both.reason(amman))
        val untrue = Weighed().add(Part.PLAYS, 1.0) { Reason.HeardToEnd }.add(Part.GENRE, 1.0) { null }
        assertEquals(Reason.HeardToEnd, untrue.reason(amman))
        val less = Weighed().add(Part.PLAYS, 0.98) { Reason.HeardToEnd }.add(Part.OTHER, 1.0)
        assertNull(less.reason(amman))
    }

    // The parts and the weight

    /** A taste with something in every part: hearts, looks, friends who love a song or only played it, artists alike. */
    private val full = Taste.of(
        (history + listOf(play(of(6, 1, 3), now - 20 * day), play(of(0, 0, 0), now - 45 * day), play(of(5, 1, 2), now - 45 * day + 200_000), play(of(0, 0, 0), now - 46 * day), play(of(5, 1, 2), now - 46 * day + 200_000))).sortedBy { it.startedAt },
        library,
        mapOf(of(0, 0, 1).path to 0L, of(4, 0, 2).path to 0L),
        now,
        amman,
        interactions = List(3) { Interaction(now - day, InteractionKind.SONG_OPENED, song = of(1, 0, 1).ref) },
        friendPlays = listOf(of(0, 0, 2), of(4, 0, 1), of(6, 0, 1), of(0, 1, 1)).flatMap { song -> listOf("Wren", "Auk").map { FriendPlay(it, song.title, song.artist, null, null, now - day, favourite = true) } } +
            FriendPlay("Rook", of(6, 0, 2).title, of(6, 0, 2).artist, null, null, now - day, favourite = false),
        similar = mapOf("Halden" to listOf(SimilarArtist("Odile Marsh", 0.9f))),
    )

    /** 4.7.0's own weight of [song] in its pool, put down here a second time on purpose. */
    private fun expected(song: Song, bucket: Bucket): Double {
        val friends = full.friends[song.path]
        val share = 1 + minOf(0.1, 0.05 * (friends?.friends ?: 0))
        return when (bucket) {
            Bucket.FAMILIAR -> full.score(song.path) * share
            Bucket.REDISCOVER -> full.songs.getValue(song.path).let { it.love + if (it.favourite) full.weights.favourite else 0.0 } * share
            Bucket.DISCOVER -> 0.05 + 0.6 * full.artist(song.artist!!) + 0.3 * full.genre(song.genre!!) + 0.1 * full.album(albumKey(song)!!) +
                (if (song.artist == "Odile Marsh") 0.5 * 0.9f * full.artist("Halden") else 0.0) + minOf(0.15, 0.05 * (friends?.friends ?: 0) + 0.02 * (friends?.playsThisWeek ?: 0))
        }
    }

    private fun assertAddsUp(name: String, expected: Double, weighed: Weighed) {
        assertEquals(name, expected, weighed.all, 1e-9)
        assertEquals("$name, part by part", weighed.all, Part.entries.sumOf { weighed[it] }, 1e-9)
    }

    @Test
    fun `the parts add up to the weight every surface draws by, for each candidate`() {
        // For you, the weekly mix and Smart shuffle draw from the pools as they are.
        val pools = pools(full, library, emptySet())
        Bucket.entries.forEach { bucket -> assertTrue("$bucket", pools.of(bucket).size >= 5) }
        Bucket.entries.flatMap(pools::of).forEach { assertAddsUp("${it.bucket} ${it.song.title}", expected(it.song, it.bucket), it.weighed) }
        // Every part of a song's own weight was there to be counted.
        val seen = Bucket.entries.flatMap(pools::of).flatMap { scored -> Part.entries.filter { scored.weighed[it] > 0 } }.toSet()
        assertEquals(setOf(Part.PLAYS, Part.FAVOURITE, Part.ARTIST, Part.GENRE, Part.LIKE_ARTIST, Part.FRIENDS, Part.OTHER), seen)

        // Autoplay weighs the close ones again, by how alike they are to the song that led them, not by how much that one leads.
        val leaders = listOf("Halden" to "Dream pop", "Kestrel" to null).mapIndexed { i, (artist, genre) -> Leader(song("Music/Q/$artist.mp3", artist = artist, genre = genre), 1.0 / (i + 1)) }
        val likeness = Likeness(library, full.follows, emptyMap(), full.similar)
        val near = closest(pools, likeness, leaders, Random(1))
        val (close, others) = Bucket.entries.flatMap(near::of).partition { it.close }
        assertTrue("${close.size} close", close.size >= 15 && others.isNotEmpty())
        others.forEach { assertAddsUp("not close, ${it.song.title}", expected(it.song, it.bucket), it.weighed) }
        close.forEach {
            val alike = leaders.filter { leader -> likeness.close(leader.song, it.song) }.map { leader -> likeness.sim(leader.song, it.song) }
            assertTrue("close, ${it.song.title}", alike.any { one -> kotlin.math.abs(expected(it.song, it.bucket) * one - it.weighed.all) < 1e-9 })
        }

        // More like this, by each of its chips alone and by all of them.
        val seed = of(0, 0, 0)
        val after = full.follows[seed.path].orEmpty().associate { it.path to it.weight }
        (Basis.entries.map { setOf(it) } + listOf(Basis.entries.toSet())).forEach { bases ->
            val alike = alike(full, library, Seed.OfSong(seed), bases, emptySet())
            assertTrue("$bases", alike.weighed.isNotEmpty())
            alike.weighed.forEach { (song, weighed) ->
                val together = (after[song.path] ?: 0.0) + (full.follows[song.path].orEmpty().firstOrNull { it.path == seed.path }?.weight ?: 0.0)
                val same = song.artist == seed.artist
                val sum = (if (Basis.TOGETHER in bases && together > 0) 3 + together else 0.0) +
                    (if (Basis.ARTIST in bases && same) 2 + (if (song.album == seed.album) 0.5 else 0.0) else 0.0) +
                    (if (Basis.ARTIST in bases && song.artist == "Odile Marsh") 2.0 * 0.9f else 0.0) +
                    (if (Basis.GENRE in bases && song.genre == seed.genre && !same) 1.0 else 0.0) +
                    (if (Basis.YEARS in bases && kotlin.math.abs(song.year!! - seed.year!!) <= 3) 0.5 else 0.0) +
                    if ((full.friends[song.path]?.playsThisWeek ?: 0) > 0) 0.3 else 0.0
                assertAddsUp("More like this by $bases, ${song.title}", sum * (1 + 0.1 * full.score(song.path).coerceIn(0.0, 5.0)), weighed)
            }
        }
    }

    @Test
    fun `a reason is kept under names that stay, and one this KJB does not know is no reason`() {
        val kept = mapOf(
            Reason.Picked(9, 5L) to """{"type":"picked","times":9,"month":5}""",
            Reason.Played(9, 5L) to """{"type":"played","times":9,"month":5}""",
            Reason.NotSince(5L) to """{"type":"quiet","lastPlayedAt":5}""",
            Reason.Follows("a.mp3") to """{"type":"follows","song":"a.mp3"}""",
            Reason.Together(true) to """{"type":"together","often":true}""",
            Reason.NewFrom("Kestrel") to """{"type":"new_from","artist":"Kestrel"}""",
            Reason.MoreFrom("Kestrel") to """{"type":"more_from","artist":"Kestrel"}""",
            Reason.LikeArtist("Kestrel", true) to """{"type":"like_artist","artist":"Kestrel","often":true}""",
            Reason.LikedGenre("Dream pop") to """{"type":"genre","genre":"Dream pop"}""",
            Reason.LikeQueue("Kestrel") to """{"type":"queue","name":"Kestrel"}""",
            Reason.LikeQueue("Kestrel", "a.mp3") to """{"type":"queue","name":"Kestrel","song":"a.mp3"}""",
            Reason.SameArtistAs("a.mp3") to """{"type":"same_artist_as","song":"a.mp3"}""",
            Reason.SameGenreAs("a.mp3") to """{"type":"same_genre_as","song":"a.mp3"}""",
            Reason.SoundsLike("a.mp3") to """{"type":"sounds_like","song":"a.mp3"}""",
            Reason.Friends(2) to """{"type":"friends","count":2}""",
            Reason.HeardToEnd to """{"type":"to_end"}""",
            Reason.Favourite to """{"type":"favourite"}""",
            Reason.SameArtist(true) to """{"type":"same_artist","sameAlbum":true}""",
            Reason.SameGenre("Dream pop", false) to """{"type":"same_genre","genre":"Dream pop","sameYears":false}""",
            Reason.SameYears to """{"type":"same_years"}""",
        )
        kept.forEach { (reason, text) ->
            assertEquals(text, reason.kept().toString())
            assertEquals(reason, reasonIn(Json.parseToJsonElement(text)))
        }
        listOf("""{"type":"moon"}""", """{"type":"picked"}""", """{}""", """3""", """[]""").forEach { assertNull(it, reasonIn(Json.parseToJsonElement(it))) }
        assertNull(reasonIn(null))
    }

    // For you

    private fun artistOf(pick: Pick) = pick.song.artist

    private fun assertFresh(picks: List<Pick>, before: List<Song> = emptyList()) {
        val all = before.map { it.artist } + picks.map(::artistOf)
        all.indices.drop(before.size).forEach { i -> assertTrue("artist again at $i", (maxOf(0, i - 3) until i).none { all[it] == all[i] }) }
        val albums = picks.map { albumKey(it.song) }
        albums.indices.drop(2).forEach { i -> assertFalse("3 of an album in a row at $i", albums[i] != null && albums[i] == albums[i - 1] && albums[i] == albums[i - 2]) }
    }

    @Test
    fun `For you is 20 songs, mostly loved, some rediscovered, a few new, none twice`() {
        val picks = forYou(taste, library, startOf(Adventure.MIX), emptySet(), Random(7), amman)
        assertEquals(20, picks.size)
        assertEquals(20, picks.map { it.song.path }.distinct().size)
        val counts = picks.groupingBy { it.bucket }.eachCount()
        assertEquals(mapOf(Bucket.FAMILIAR to 14, Bucket.REDISCOVER to 3, Bucket.DISCOVER to 3), counts)
        assertFresh(picks)
    }

    @Test
    fun `For you leaves out the songs to avoid, and is the same for the same day's draw`() {
        val avoid = (0..3).map { of(it, 0, 0).path }.toSet()
        val picks = forYou(taste, library, startOf(Adventure.MIX), avoid, Random(7), amman)
        assertTrue(picks.none { it.song.path in avoid })
        assertEquals(picks, forYou(taste, library, startOf(Adventure.MIX), avoid, Random(7), amman))
    }

    @Test
    fun `Discover leans For you toward new songs and rediscoveries`() {
        val picks = forYou(taste, library, startOf(Adventure.DISCOVER), emptySet(), Random(7), amman)
        assertEquals(10, picks.count { it.bucket == Bucket.FAMILIAR })
    }

    @Test
    fun `For you draws the same songs as before from the same seed`() {
        // Each song by its place in the library, as drawn since an artist, an album and a genre are liked by how much was played.
        val drawn = listOf(taste, full).flatMap { of ->
            Adventure.entries.map { forYou(of, library, startOf(it), emptySet(), Random(7), amman) } +
                listOf(
                    forYou(of, library, startOf(Adventure.MIX), emptySet(), Random(11), amman, WEEKLY_SONGS),
                    // Fewer songs than asked for, so one kind fills in for the others.
                    forYou(of, library, startOf(Adventure.MIX), songs.drop(25).mapTo(HashSet()) { it.path }, Random(3), amman),
                )
        }
        assertEquals(
            """
            22F 13F 40R 3F 31F 21F 14F 56D 2F 32F 23F 51R 0F 10F 24F 30F 1F 43R 20F 12F
            4F 12F 38D 21F 43R 1F 34F 24F 46D 14F 30F 53R 20F 10F 32F 77D 22F 50R 33F 13F
            4F 19D 44R 34F 55D 2F 12F 40R 36D 22F 0F 75D 50R 24F 69D 32F 3F 41R 73D 31F
            24F 51R 30F 6D 22F 11F 33F 55D 3F 44R 14F 34F 0F 40R 12F 74D 2F 20F 13F 77D 1F 50R 10F 32F 23F 4F 68D 54R 31F 21F
            13F 24F 9D 10F 21F 6D 11F 23F 1F 12F 22F 5D 14F 20F 7D 18D 4F 19D 0F 17D
            22F 13F 52R 3F 21F 31F 14F 70D 1F 32F 57F 42R 2F 23F 11F 33F 0F 40R 24F 10F
            4F 12F 37D 24F 40R 2F 11F 34F 45D 20F 57F 14F 44R 32F 0F 60D 10F 50R 22F 1F
            4F 59D 43R 31F 18D 1F 21F 52R 47D 34F 12F 68D 53R 22F 71D 32F 3F 51R 66D 30F
            57F 21F 17D 33F 53R 22F 0F 15D 32F 44R 1F 23F 14F 71D 2F 42R 20F 30F 4F 11F 76D 24F 54R 13F 31F 3F 58D 12F 43R 34F
            2F 19D 24F 4F 13F 20F 9D 12F 23F 6D 10F 22F 1F 11F 21F 7D 14F 5D 17D 3F
            """.trimIndent(),
            drawn.joinToString("\n") { picks -> picks.joinToString(" ") { "${songs.indexOf(it.song)}${it.bucket.name.first()}" } },
        )
    }

    @Test
    fun `with few artists For you draws the same songs as before from the same seed, and asks who sings a song a few times, not at every place`() {
        val few = listOf(1 to 1, 1 to 4, 2 to 4, 3 to 4, 100 to 4).map { (artists, albums) ->
            List(600) { n -> song("Music/Few/Song $n.mp3", title = "Song $n", artist = "Few ${n % artists}", album = "Few ${n % artists} ${n / artists % albums}", id = n + 1L, addedAt = now - 365 * day) }
        }
        // Two albums of one title, told apart by their album artist, with songs of either artist and of both.
        val shared = List(600) { n ->
            song("Music/Few/Song $n.mp3", title = "Song $n", artist = listOf("Few 0", "Few 1", "Few 0, Few 1")[n % 3], album = "Few", albumArtist = "Few ${n / 3 % 2}", id = n + 1L, addedAt = now - 365 * day)
        }
        val drawn = (few + listOf(shared)).flatMap { made ->
            // A hundred loved, a hundred gone quiet, a hundred never played, and again.
            val plays = made.flatMapIndexed { n, song -> listOf(listOf(20, 30, 40), listOf(300, 310, 320), emptyList())[n / 100 % 3].map { play(song, now - it * day + n * 1_000L) } }.sortedBy { it.startedAt }
            val library = Library.of(made, Settings())
            val taste = Taste.of(plays, library, emptyMap(), now, amman)
            var asked = 0
            Library::class.java.getDeclaredField("namesByTag").apply { isAccessible = true }.let { field ->
                @Suppress("UNCHECKED_CAST")
                val names = field.get(library) as Map<String, List<String>>
                field.set(library, object : Map<String, List<String>> by names {
                    override fun get(key: String) = names[key].also { asked++ }
                })
            }
            val lists = listOf(FOR_YOU_SONGS, WEEKLY_SONGS).map { count -> forYou(taste, library, startOf(Adventure.MIX), emptySet(), Random(7), amman, count).joinToString(" ") { "${made.indexOf(it.song)}${it.bucket.name.first()}" } }
            lists.map { it to asked }
        }
        assertEquals(
            """
            30F 313F 539D 32F 469R 323F 335F 43F 596D 300F 48F 105R 74F 27F 328F 205D 317F 439R 385F 47F
            361F 540D 17F 104R 57F 39F 85F 564D 80F 92F 127R 96F 1F 300F 504D 440R 374F 48F 382F 546D 88F 84F 165R 70F 20F 301F 116R 335F 533D 71F
            30F 313F 557D 32F 469R 323F 335F 300F 584D 43F 48F 105R 74F 27F 328F 223D 317F 439R 385F 47F
            361F 561D 39F 104R 17F 57F 80F 256D 85F 92F 127R 96F 1F 300F 217D 440R 374F 48F 382F 585D 88F 84F 165R 70F 20F 301F 116R 335F 533D 71F
            30F 313F 568D 323F 120R 335F 32F 43F 220D 27F 300F 469R 48F 317F 74F 513D 328F 105R 342F 385F
            361F 514D 17F 104R 57F 80F 39F 252D 85F 92F 127R 96F 1F 300F 521D 440R 301F 374F 335F 586D 71F 48F 165R 382F 347F 88F 477R 84F 235D 70F
            30F 313F 560D 300F 469R 32F 48F 43F 251D 27F 328F 455R 342F 385F 323F 267D 19F 155R 3F 49F
            361F 203D 57F 127R 17F 39F 85F 503D 96F 1F 104R 300F 382F 80F 519D 424R 92F 48F 88F 596D 84F 70F 440R 99F 301F 374F 165R 307F 572D 339F
            30F 313F 260D 32F 469R 323F 335F 43F 203D 300F 48F 105R 74F 27F 328F 594D 317F 439R 385F 47F
            361F 259D 17F 104R 57F 39F 85F 235D 80F 92F 127R 96F 1F 300F 295D 440R 374F 48F 382F 253D 88F 84F 165R 70F 20F 301F 116R 335F 266D 71F
            30F 313F 501D 43F 105R 328F 300F 385F 561D 19F 48F 178R 27F 49F 342F 580D 3F 469R 372F 310F
            361F 513D 85F 165R 1F 57F 382F 228D 88F 39F 127R 96F 70F 300F 241D 477R 301F 48F 82F 534D 307F 99F 424R 84F 364F 339F 187R 384F 244D 330F
            """.trimIndent(),
            drawn.joinToString("\n") { it.first },
        )
        assertTrue("asked ${drawn.map { it.second }} times", drawn.all { it.second in 600 until 50_000 })
    }

    // Autoplay

    @Test
    fun `Autoplay goes on with songs like the queue, the first one picked after its last song on three days, which says nothing of that`() {
        val last = of(2, 0, 4)
        val next = of(3, 0, 2)
        val plays = (history + List(3) { listOf(play(last, now - (40 + it) * day), play(next, now - (40 + it) * day + last.durationMs)) }.flatten()).sortedBy { it.startedAt }
        val withFollows = Taste.of(plays, library, emptyMap(), now, amman)
        val queue = (0 until 5).map { of(2, 0, it) }
        val picks = autoplay(withFollows, library, startOf(Adventure.MIX), queue, queue.map { it.path }.toSet(), Random(3), amman)
        // A whole batch (user 2026-11-22: 20, was 5).
        assertEquals(AUTOPLAY_SONGS, picks.size)
        assertEquals(Pick(next, Bucket.FAMILIAR, reason = null, close = true, leaders = (4 downTo 1).map { of(2, 0, it).path }), picks.firstOrNull())
        assertTrue(picks.none { it.song in queue })
        assertFresh(picks, before = queue)
    }

    @Test
    fun `of the songs picked after another the first that fits comes, in Autoplay and in Smart shuffle, and one picked on one day only is none`() {
        val last = of(2, 0, 4)
        // Of the same artist, one that rests, one that was said to avoid, then the one that may come.
        val (same, rests, avoided, next) = listOf(of(2, 1, 0), of(5, 0, 1), of(1, 0, 3), of(3, 0, 2))
        fun picked(days: Map<Song, Int>): Taste {
            val after = days.entries.flatMapIndexed { i, (song, times) -> List(times) { listOf(play(last, now - (40 + it) * day + i * 3_600_000L), play(song, now - (40 + it) * day + i * 3_600_000L + last.durationMs)) }.flatten() }
            return Taste.of((history + after + play(rests, now - day / 2, how = PlayEnd.NEXT, leftAtMs = 3_000)).sortedBy { it.startedAt }, library, emptyMap(), now, amman)
        }
        val taste = picked(mapOf(same to 6, rests to 5, avoided to 4, next to 3))
        assertEquals(listOf(same, rests, avoided, next).map { it.path }, taste.follows[last.path]?.map { it.path })
        val queue = (0 until 5).map { of(2, 0, it) }
        for (seed in 1..5) assertEquals(next, autoplay(taste, library, startOf(Adventure.MIX), queue, queue.mapTo(hashSetOf(avoided.path)) { it.path }, Random(seed), amman).first().song)
        val upcoming = listOf(last, of(1, 0, 0), of(0, 0, 1), of(1, 0, 1), of(0, 0, 2))
        fun smart(taste: Taste, seed: Int) = smartInserts(
            taste, library, startOf(Adventure.MIX), of(0, 0, 0), upcoming.map { Upcoming(it, suggested = false) }, (upcoming + of(0, 0, 0)).mapTo(hashSetOf(avoided.path)) { it.path }, Random(seed), amman,
        ).first { it.after == 0 }.pick
        // With nothing kept the song playing leads most, then the next ones, the nearest first.
        for (seed in 1..5) assertEquals("Smart shuffle's", Pick(next, Bucket.FAMILIAR, reason = null, close = true, leaders = (listOf(of(0, 0, 0)) + upcoming.take(3)).map { it.path }), smart(taste, seed))
        // Smart shuffle draws no song that is familiar, so only a follow brings it.
        val once = picked(mapOf(next to 1))
        for (seed in 1..5) assertTrue(smart(once, seed).song != next)
        // Autoplay may draw it, but one that follows is first every time.
        assertTrue((1..5).any { seed -> autoplay(once, library, startOf(Adventure.MIX), queue, queue.mapTo(HashSet()) { it.path }, Random(seed), amman).first().song != next })
    }

    // The song that leads

    /** 60 artists of 3 songs, half of them [genres]' first and half its second: each artist's first loved, second gone quiet, third new. */
    private val wide = Library.of(
        (0 until 60).flatMap { a -> (0 until 3).map { n -> song("Music/Wide $a/Song $n.mp3", title = "Wide $a $n", artist = "Wide $a", album = "Wide $a", genre = genres[a % 2], id = 5_000L + a * 3 + n) } },
        Settings(),
    )
    private val wideTaste = Taste.of(
        (0 until 60).flatMap { a ->
            val hours = a * 3_600_000L
            List(3) { play(wide.songs[a * 3], now - (4 + it * 5) * day - hours) } + List(5) { play(wide.songs[a * 3 + 1], now - (200 + it * 4) * day - hours) }
        }.sortedBy { it.startedAt },
        wide, emptyMap(), now, amman,
    )
    private val copperSky = song("Music/Lead/Copper Sky.mp3", title = "Copper Sky", artist = "Odile Marsh", genre = genres[0], id = 4_000)

    /** Autoplay's 20 songs with [copperSky] leading, for each of a few draws: how many say what they share with it, and all their buckets. */
    private fun batches(adventure: Adventure): List<Pair<Int, Map<Bucket, Int>>> = (1..5).map { seed ->
        val picks = autoplay(wideTaste, wide, startOf(adventure), listOf(copperSky), emptySet(), Random(seed), amman, lead = listOf(Leader(copperSky)), close = closeShare(adventure))
        assertEquals(AUTOPLAY_SONGS, picks.size)
        assertFresh(picks)
        picks.count { it.reason == Reason.SameGenreAs(copperSky.path) } to picks.groupingBy { it.bucket }.eachCount()
    }

    @Test
    fun `of 20 Autoplay songs 18, 15 or 10 are close by the setting, and it says how many are loved, quiet and new`() {
        fun kinds(loved: Int, quiet: Int, new: Int) = mapOf(Bucket.FAMILIAR to loved, Bucket.REDISCOVER to quiet, Bucket.DISCOVER to new)
        assertEquals(List(5) { 18 to kinds(16, 3, 1) }, batches(Adventure.FAMILIAR))
        assertEquals(List(5) { 15 to kinds(14, 3, 3) }, batches(Adventure.MIX))
        assertEquals(List(5) { 10 to kinds(10, 4, 6) }, batches(Adventure.DISCOVER))
    }

    @Test
    fun `Autoplay is a whole batch, or all there is, with few songs, without genres, and with one artist only`() {
        fun length(songs: List<Song>, plays: List<LoggedPlay>): List<Int> {
            val small = Library.of(songs, Settings())
            val queue = songs.take(1)
            return (1..5).map { seed -> autoplay(Taste.of(plays, small, emptyMap(), now, amman), small, startOf(Adventure.MIX), queue, setOf(queue[0].path), Random(seed), amman).size }
        }
        assertEquals("ten songs", List(5) { 9 }, length((0 until 10).map { of(it % 8, it / 8, 0) }, emptyList()))
        assertEquals("no genres", List(5) { 20 }, length(songs.map { it.copy(genre = null) }, history))
        assertEquals("one artist", List(5) { 9 }, length((0 until 10).map { of(0, it / 5, it % 5) }, emptyList()))
    }

    @Test
    fun `a song that leads alone in its genre still leaves a whole batch, loved songs first`() {
        // Nothing but its artist is close, and an artist comes at most every fourth song.
        val lead = of(0, 0, 0).copy(genre = null)
        val picks = autoplay(taste, library, startOf(Adventure.MIX), listOf(lead), setOf(lead.path), Random(3), amman, lead = listOf(Leader(lead)))
        assertEquals(AUTOPLAY_SONGS, picks.size)
        assertFresh(picks, before = listOf(lead))
        val others = picks.filter { it.song.artist != lead.artist }.groupingBy { it.bucket }.eachCount()
        assertTrue(others.toString(), others.getValue(Bucket.FAMILIAR) >= 10)
    }

    @Test
    fun `Autoplay is a whole batch when only the leader's artist is close and hardly a song is loved`() {
        val lead = copperSky.copy(genre = null)
        val others = (0 until 150).flatMap { a -> (0 until 4).map { n -> song("Music/Plain $a/Song $n.mp3", title = "Plain $a $n", artist = "Plain $a", id = 6_000L + a * 4 + n) } }
        val large = Library.of(listOf(lead) + (1..25).map { song("Music/Lead/Song $it.mp3", artist = lead.artist, id = 4_000L + it) } + others, Settings())
        val lengths = listOf(0, 2).flatMap { loved ->
            val plays = (0 until loved).flatMap { a -> List(3) { play(others[a * 4], now - (4 + it * 5) * day - a * 3_600_000L) } }.sortedBy { it.startedAt }
            val light = Taste.of(plays, large, emptyMap(), now, amman)
            Adventure.entries.map { adventure ->
                "$adventure, $loved loved" to (1..5).map { seed -> autoplay(light, large, startOf(adventure), listOf(lead), setOf(lead.path), Random(seed), amman, lead = listOf(Leader(lead)), close = closeShare(adventure)).size }
            }
        }
        assertEquals(lengths.map { it.first to List(5) { AUTOPLAY_SONGS } }, lengths)
    }

    @Test
    fun `Autoplay is a whole batch when every song is close and those loved are by two artists only`() {
        fun by(artist: String, n: Int, id: Long) = (0 until n).map { song("Music/$artist/Song $it.mp3", title = "$artist $it", artist = artist, genre = genres[0], id = id + it) }
        val loved = by("Halden", 200, 10_000) + by("Kestrel", 200, 11_000)
        val large = Library.of(loved + (0 until 60).flatMap { a -> by("Plain $a", 4, 12_000L + a * 4) }, Settings())
        val plays = loved.flatMapIndexed { i, song -> List(8) { play(song, now - (4 + it * 2) * day - i * 240_000L) } }.sortedBy { it.startedAt }
        val devoted = Taste.of(plays, large, emptyMap(), now, amman)
        val lead = loved.first()
        val lengths = Adventure.entries.map { adventure ->
            adventure to (1..5).map { seed -> autoplay(devoted, large, startOf(adventure), listOf(lead), setOf(lead.path), Random(seed), amman, lead = listOf(Leader(lead)), close = closeShare(adventure)).size }
        }
        assertEquals(Adventure.entries.map { it to List(5) { AUTOPLAY_SONGS } }, lengths)
    }

    /**
     * A library and the taste to it, by its artists: each one's number of songs, whether they are loved, quiet, new or mixed
     * (L, Q, N, M), and their genre (0 for none).
     */
    private fun made(artists: String): Pair<Library, Taste> {
        val plays = ArrayList<LoggedPlay>()
        val songs = artists.split(' ').flatMapIndexed { a, of ->
            val (kind, genre) = of.takeLast(2).toList()
            List(of.dropLast(2).toInt()) { n ->
                val song = song("Music/Made $a/Song $n.mp3", title = "Made $a $n", artist = "Made $a", genre = genres.getOrNull(genre.digitToInt() - 1), id = 20_000L + a * 1_000 + n)
                when (if (kind == 'M') "LQN"[n % 3] else kind) {
                    'L' -> repeat(3) { plays += play(song, now - (4 + it * 2) * day - (a * 100 + n) * 60_000L) }
                    'Q' -> repeat(5) { plays += play(song, now - (200 + it * 2) * day - (a * 100 + n) * 60_000L) }
                }
                song
            }
        }
        val library = Library.of(songs, Settings())
        return library to Taste.of(plays.sortedBy { it.startedAt }, library, emptyMap(), now, amman)
    }

    /** How many loved, quiet and new songs a few Autoplay batches have in the library of [artists], the first one's first song leading. */
    private fun kinds(artists: String, adventure: Adventure): List<List<Int>> {
        val (library, taste) = made(artists)
        val lead = library.songs.first { it.artist == "Made 0" }
        return (1..5).map { seed ->
            val picks = autoplay(taste, library, startOf(adventure), listOf(lead), setOf(lead.path), Random(seed), amman, lead = listOf(Leader(lead)), close = closeShare(adventure))
            Bucket.entries.map { bucket -> picks.count { it.bucket == bucket } }
        }
    }

    @Test
    fun `where only loved songs are close, quiet and new ones that are not still get their places`() {
        val artists = List(40) { "4L1 2Q0 2N0" }.joinToString(" ")
        assertEquals(List(5) { listOf(16, 3, 1) }, kinds(artists, Adventure.FAMILIAR))
        assertEquals(List(5) { listOf(14, 3, 3) }, kinds(artists, Adventure.MIX))
        assertEquals(List(5) { listOf(10, 4, 6) }, kinds(artists, Adventure.DISCOVER))
    }

    @Test
    fun `with no new song in the library quiet ones take their places, not loved ones`() {
        assertEquals(List(5) { listOf(10, 10, 0) }, kinds(List(40) { "4L1 4Q1" }.joinToString(" "), Adventure.DISCOVER))
    }

    /** The lengths of a few Autoplay batches in the library of [artists], the first one's first song leading. */
    private fun lengths(artists: String, adventure: Adventure): List<Int> {
        val (library, taste) = made(artists)
        val lead = library.songs.first { it.artist == "Made 0" }
        return (1..10).map { autoplay(taste, library, startOf(adventure), listOf(lead), setOf(lead.path), Random(it), amman, lead = listOf(Leader(lead)), close = closeShare(adventure)).size }
    }

    @Test
    fun `with 1 to 6 artists a batch is whole too`() {
        for (artists in listOf("30N0", "12L1 12N0", "10N0 10N0 10N0", "8N1 7L0 4Q1 19N0", "12L2 12Q0 9Q1 1N3 1N2", "6M1 2L1 13L1 8L3 2N0 1N0")) {
            for (adventure in Adventure.entries) assertEquals("$artists at $adventure", List(10) { AUTOPLAY_SONGS }, lengths(artists, adventure))
        }
    }

    @Test
    fun `where a batch can keep 3 songs between two of an artist it does, though many a draw can not`() {
        // Of draws one in seven to one in four has to give way here, so all 8 of a batch about once in 100,000.
        val (library, taste) = made("7N0 7N0 7N0 3N0 3N0")
        val lead = library.songs.first { it.artist == "Made 0" }
        for (adventure in listOf(Adventure.FAMILIAR, Adventure.MIX)) for (seed in 1..20) {
            val picks = autoplay(taste, library, startOf(adventure), listOf(lead), setOf(lead.path), Random(seed), amman, lead = listOf(Leader(lead)), close = closeShare(adventure))
            assertEquals(AUTOPLAY_SONGS, picks.size)
            assertFresh(picks, before = listOf(lead))
        }
    }

    @Test
    fun `Autoplay may bring an artist more than twice in a batch, For you does not`() {
        // More than enough others are close too, so only the rule can keep the first artist to two.
        val (library, taste) = made("40L1 " + List(60) { "5L1" }.joinToString(" "))
        fun most(picks: (Random) -> List<Pick>): List<Int> = (1..10).map { seed -> picks(Random(seed)).groupingBy { it.song.artist }.eachCount().values.max() }
        val lead = library.songs.first()
        val after = most { autoplay(taste, library, startOf(Adventure.MIX), listOf(lead), setOf(lead.path), it, amman, lead = listOf(Leader(lead))) }
        assertTrue("Autoplay: $after", after.all { it > 2 })
        assertEquals("For you", List(10) { 2 }, most { forYou(taste, library, startOf(Adventure.MIX), emptySet(), it, amman) })
    }

    @Test
    fun `from 8 artists and 40 songs on a batch is no shorter than 4_7_0's`() {
        for (artists in listOf("5N0 5N0 5N0 5N0 5N0 5N0 5N0 5N0", "7L1 9M1 12N1 6Q2 14N0 1Q1 14L0 2L2", "7M2 2L1 2Q2 11Q1 8N3 3L1 8M1 2Q3", "5N1 7N0 12Q0 2L0 9L0 8Q1 3M1 1Q1 1L1 8N1")) {
            for (adventure in Adventure.entries) assertEquals("$artists at $adventure", List(10) { AUTOPLAY_SONGS }, lengths(artists, adventure))
        }
    }

    /** What Autoplay says of each of [songs], none ever played, after [lead]. */
    private fun saidAfter(lead: List<Song>, songs: List<Song>): Map<String, Reason?> {
        val small = Library.of(lead + songs, Settings())
        val fresh = Taste.of(emptyList(), small, emptyMap(), now, amman)
        return autoplay(fresh, small, startOf(Adventure.MIX), lead.take(1), lead.mapTo(HashSet()) { it.path }, Random(1), amman, lead = lead.map { Leader(it) }).associate { it.song.title to it.reason }
    }

    @Test
    fun `a genre in common is close, also of two in one tag, and Other is none`() {
        fun tagged(title: String, genre: String?) = song("Music/Tags/$title.mp3", title = title, artist = "By $title", genre = genre)
        val lead = tagged("Lead", "Post rock; Hip-Hop")
        val said = saidAfter(listOf(lead), listOf(tagged("One", "Post Rock"), tagged("Two", "hip hop/Jazz"), tagged("Three", "Jazz"), tagged("Four", null)))
        assertEquals(mapOf("One" to Reason.SameGenreAs(lead.path), "Two" to Reason.SameGenreAs(lead.path), "Three" to null, "Four" to null), said)
        val other = tagged("Other lead", "Other")
        assertEquals(mapOf("Five" to null), saidAfter(listOf(other), listOf(tagged("Five", "Other"))))
    }

    @Test
    fun `a close song says what it shares with the song that led it, one that is not close nothing of it`() {
        fun made(title: String, artist: String, genre: String?, album: String? = null) = song("Music/Made/$title.mp3", title = title, artist = artist, genre = genre, album = album, albumArtist = album?.let { "Various" })
        val leads = listOf(made("Copper Sky", "Halden", "Post rock", album = "Night Mix"), made("Ember Road", "Kestrel", "Dream pop"))
        val said = saidAfter(
            leads,
            listOf(made("By genre", "One", "Post rock"), made("By artist", "Halden", null), made("By album", "Two", null, album = "Night Mix"), made("By the older's genre", "Three", "Dream pop"), made("By the older's artist", "Kestrel", null)),
        )
        val expected = mapOf(
            "By genre" to Reason.SameGenreAs(leads[0].path),
            "By artist" to Reason.SameArtistAs(leads[0].path),
            "By album" to null,
            "By the older's genre" to Reason.SameGenreAs(leads[1].path),
            "By the older's artist" to Reason.SameArtistAs(leads[1].path),
        )
        assertEquals(expected, said)
    }

    @Test
    fun `a song without artist, album or genre hands the lead to the one kept before it`() {
        val bare = song("Music/Untagged.mp3", title = "Untagged", artist = null)
        val before = song("Music/Before.mp3", title = "Before", artist = "Halden", genre = "Post rock")
        val next = song("Music/Next.mp3", title = "Next", artist = "Kestrel", genre = "Post rock")
        assertEquals(mapOf("Next" to Reason.SameGenreAs(before.path)), saidAfter(listOf(bare, before), listOf(next)))
    }

    /** Smart shuffle's suggestions among [count] of the queue's own songs, none of them of either genre, with [copperSky] leading. */
    private fun mixedIn(count: Int, seed: Int, adventure: Adventure = Adventure.MIX): List<Pick> {
        val own = (0 until count).map { Upcoming(song("Music/Own $it.mp3", artist = "Own $it", id = 4_100L + it), suggested = false) }
        return smartInserts(wideTaste, wide, startOf(adventure), copperSky, own, emptySet(), Random(seed), amman, lead = listOf(Leader(copperSky)), close = closeShare(adventure)).map { it.pick }
    }

    @Test
    fun `three of four Smart shuffle suggestions are close at Mix, and none is a song loved now`() {
        (1..10).forEach { seed ->
            val picks = mixedIn(8, seed)
            assertEquals(4, picks.size)
            assertEquals("draw $seed", 3, picks.count { it.reason == Reason.SameGenreAs(copperSky.path) })
            assertEquals("draw $seed", 3, picks.count { it.led == copperSky.path })
            assertEquals(List(4) { listOf(copperSky.path) }, picks.map { it.leaders })
            // Quiet ones and new ones come as often as each other.
            assertEquals(mapOf(Bucket.REDISCOVER to 2, Bucket.DISCOVER to 2), picks.groupingBy { it.bucket }.eachCount())
        }
    }

    @Test
    fun `asked for one song at a time, Smart shuffle keeps the same share of close ones`() {
        listOf(Adventure.FAMILIAR to 0.9, Adventure.MIX to 0.75, Adventure.DISCOVER to 0.5).forEach { (adventure, share) ->
            val picks = (1..400).map { mixedIn(startOf(adventure).oneIn, it, adventure).single() }
            assertEquals("$adventure", share, picks.count { it.reason == Reason.SameGenreAs(copperSky.path) } / 400.0, 0.07)
        }
    }

    // Smart shuffle

    @Test
    fun `Smart shuffle puts about 1 suggestion after every 2 of the queue's songs, never two together`() {
        val upcoming = (0 until 12).map { Upcoming(of(it % 4, 0, it / 4), suggested = false) }
        val playing = of(0, 0, 4)
        val avoid = upcoming.map { it.song.path }.toSet() + playing.path
        val inserts = smartInserts(taste, library, startOf(Adventure.MIX), playing, upcoming, avoid, Random(5), amman)
        assertEquals(listOf(0, 2, 4, 6, 8, 10), inserts.map { it.after })
        assertTrue(inserts.all { it.pick.bucket != Bucket.FAMILIAR && it.pick.song.path !in avoid })
        val played = buildList {
            add(playing)
            upcoming.forEachIndexed { i, item ->
                add(item.song)
                inserts.filter { it.after == i }.forEach { add(it.pick.song) }
            }
        }
        played.indices.forEach { i -> assertTrue("artist again at $i", (maxOf(0, i - 3) until i).none { played[it].artist == played[i].artist } || inserts.none { it.pick.song == played[i] }) }
    }

    /** [inserts] put among [upcoming] after [playing], in play order. */
    private fun played(playing: Song, upcoming: List<Song>, inserts: List<Insert>): List<Song> = buildList {
        add(playing)
        upcoming.forEachIndexed { i, song ->
            add(song)
            inserts.filter { it.after == i }.forEach { add(it.pick.song) }
        }
    }

    @Test
    fun `Smart shuffle never makes a third song of one album in a row, counting the queue's songs after its place too`() {
        val night = (0 until 6).map { n -> song("Music/Mix/Night $n.mp3", artist = "Guest $n", album = "Night Mix", albumArtist = "Various", id = 900L + n) }
        val solo = (0 until 6).map { n -> song("Music/Solo $n/Song.mp3", artist = "Solo $n", album = "Solo $n", id = 950L + n) }
        val small = Library.of(night + solo, Settings())
        val fresh = Taste.of(emptyList(), small, emptyMap(), now, amman)
        val upcoming = listOf(night[0], night[1]) + solo.drop(1)
        // Only the album's other songs are left to suggest.
        val avoid = (upcoming + solo[0]).mapTo(HashSet()) { it.path }
        val inserts = smartInserts(fresh, small, startOf(Adventure.MIX), solo[0], upcoming.map { Upcoming(it, suggested = false) }, avoid, Random(1), amman)
        assertTrue(inserts.isNotEmpty())
        played(solo[0], upcoming, inserts).windowed(3).forEach { three -> assertFalse(three.map { it.path }.toString(), three.all { albumKey(it) == albumKey(night[0]) }) }
    }

    @Test
    fun `Smart shuffle keeps an artist 3 songs apart by the names the library splits a credit into`() {
        val kestrel = song("Music/Kestrel/Low Sun.mp3", artist = "Kestrel", album = "Low Sun", id = 800L)
        val duets = (0 until 4).map { n -> song("Music/Duets/Duet $n.mp3", artist = "Kestrel, Mira Solen", album = "Duets $n", id = 810L + n) }
        val solo = (0 until 6).map { n -> song("Music/Solo $n/Song.mp3", artist = "Solo $n", album = "Solo $n", id = 950L + n) }
        val small = Library.of(listOf(kestrel) + duets + solo, Settings())
        val fresh = Taste.of(emptyList(), small, emptyMap(), now, amman)
        val upcoming = listOf(kestrel) + solo.drop(1)
        val avoid = (upcoming + solo[0]).mapTo(HashSet()) { it.path }
        val inserts = smartInserts(fresh, small, startOf(Adventure.MIX), solo[0], upcoming.map { Upcoming(it, suggested = false) }, avoid, Random(1), amman)
        assertTrue(inserts.isNotEmpty())
        val order = played(solo[0], upcoming, inserts)
        val names = { s: Song -> small.artistsOf(s).map { it.name }.toSet() }
        inserts.map { it.pick.song }.forEach { pick ->
            val at = order.indexOf(pick)
            val near = order.subList(maxOf(0, at - 3), at) + order.subList(at + 1, minOf(order.size, at + 4))
            assertTrue(pick.title, near.none { (names(it) intersect names(pick)).isNotEmpty() })
        }
    }

    @Test
    fun `Smart shuffle puts in as many as 4_7_0 also where one artist has most songs, all are quiet, or there are few`() {
        // 4.7.0's counts at Familiar, Mix and Discover, among 14 songs of the leader's artist or all it has.
        val before = mapOf(
            "26N0" + " 4N0".repeat(150) to listOf(3, 6, 12),
            "26Q0" + " 4Q0".repeat(150) to listOf(3, 6, 12),
            "10N0 10N0 10N0" to listOf(2, 4, 8),
        )
        before.forEach { (artists, counts) ->
            val (library, taste) = made(artists)
            val by = library.songs.filter { it.artist == "Made 0" }.take(15)
            val counted = Adventure.entries.map { adventure ->
                (1..10).map { smartInserts(taste, library, startOf(adventure), by[0], by.drop(1).map { song -> Upcoming(song, suggested = false) }, by.mapTo(HashSet()) { song -> song.path }, Random(it), amman, lead = by.take(1).map { Leader(it) }, close = closeShare(adventure)).size }
            }
            assertEquals(artists.take(20), counts.map { count -> List(10) { count } }, counted)
        }
    }

    @Test
    fun `Smart shuffle counts the suggestions already waiting, and adds only what is missing`() {
        val own = (0 until 12).map { Upcoming(of(it % 4, 0, it / 4), suggested = false) }
        val waiting = own.take(2) + Upcoming(of(4, 0, 0), suggested = true) + own.drop(2)
        val inserts = smartInserts(taste, library, startOf(Adventure.MIX), of(0, 0, 4), waiting, waiting.map { it.song.path }.toSet(), Random(5), amman)
        assertEquals(listOf(4, 6, 8, 10), inserts.map { it.after })
    }

    // More like this

    @Test
    fun `More like a song puts the songs picked after it first, then its artist, its genre and its years`() {
        val seed = of(0, 0, 0)
        val together = of(5, 1, 2)
        val plays = (history + List(3) { listOf(play(seed, now - (50 + it) * day), play(together, now - (50 + it) * day + seed.durationMs)) }.flatten()).sortedBy { it.startedAt }
        val withFollows = Taste.of(plays, library, emptyMap(), now, amman)
        val more = moreLike(withFollows, library, Seed.OfSong(seed), Basis.entries.toSet(), emptySet(), amman)
        assertEquals(Pick(together, Bucket.FAMILIAR, reason = null), more.picks.firstOrNull())
        assertTrue(more.picks.none { it.song == seed })
        assertTrue(more.picks.any { it.reason == Reason.SameArtist(sameAlbum = true) })
        assertEquals(listOf(Basis.TOGETHER, Basis.ARTIST, Basis.GENRE, Basis.YEARS), more.bases)
        assertEquals("Indie folk", more.genre)
    }

    @Test
    fun `More like this uses only the chips left on, and never a song said never to suggest`() {
        val seed = of(0, 0, 0)
        val avoid = setOf(of(0, 0, 1).path)
        val onlyArtist = moreLike(taste, library, Seed.OfSong(seed), setOf(Basis.ARTIST), avoid, amman)
        assertTrue(onlyArtist.picks.isNotEmpty())
        assertTrue(onlyArtist.picks.all { it.song.artist == "Halden" && it.song.path !in avoid })
        val onlyGenre = moreLike(taste, library, Seed.OfSong(seed), setOf(Basis.GENRE), emptySet(), amman)
        assertTrue(onlyGenre.picks.isNotEmpty())
        assertTrue(onlyGenre.picks.all { it.song.genre == "Indie folk" && it.song.artist != "Halden" })
    }

    @Test
    fun `More like an artist is songs of the artists like it and of its genre, never its own`() {
        val artist = library.artist("Halden")!!
        val similar = Taste.of(history, library, emptyMap(), now, amman, similar = mapOf("Halden" to listOf(SimilarArtist("Odile Marsh", 0.9f))))
        val more = moreLike(similar, library, Seed.OfArtist(artist), Basis.entries.toSet(), emptySet(), amman)
        assertTrue(more.picks.none { it.song.artist == "Halden" })
        assertEquals("Odile Marsh", more.picks.firstOrNull()?.song?.artist)
        assertEquals(Reason.LikeArtist("Halden", often = true), more.picks.firstOrNull()?.reason)
    }
}
