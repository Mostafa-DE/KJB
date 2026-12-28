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

    private fun play(song: Song, at: Long, by: StartedBy = StartedBy.PICKED, how: PlayEnd = PlayEnd.FINISHED, leftAtMs: Long = song.durationMs, shuffled: Boolean = false) =
        LoggedPlay(song.ref, at, leftAtMs, leftAtMs >= song.durationMs / 2, PlayStart(by, SourceKind.SONGS, shuffled, null), 180, PlayEnded(how, leftAtMs))

    /** Familiar: artists 0 to 3, album 0, each song picked 3 times this month. Rediscover: artists 4 and 5, album 0, 5 plays 200 days ago. */
    private val history: List<LoggedPlay> = buildList {
        for (a in 0..3) for (n in 0 until 5) for (k in 0 until 3) add(play(of(a, 0, n), now - (2 + k * 5 + n) * day - a * 3_600_000L))
        for (a in 4..5) for (n in 0 until 5) for (k in 0 until 5) add(play(of(a, 0, n), now - (200 + k) * day - n * 3_600_000L))
    }.sortedBy { it.startedAt }

    private val taste = Taste.of(history, library, emptyMap(), now, amman)

    // Buckets

    @Test
    fun `a song never or once played is new to you, one quiet for 60 days a rediscovery, else familiar`() {
        assertEquals(Bucket.DISCOVER, bucketAt(0, null, now))
        assertEquals(Bucket.DISCOVER, bucketAt(1, now - 300 * day, now))
        assertEquals(Bucket.FAMILIAR, bucketAt(5, now - 10 * day, now))
        assertEquals(Bucket.REDISCOVER, bucketAt(5, now - 61 * day, now))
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
    fun `a song skipped with Next on 4 days is in no pool, and friends never rescue it`() {
        val skipped = of(6, 0, 0)
        val skips = List(4) { play(skipped, now - (10 + it) * day, how = PlayEnd.NEXT, leftAtMs = 3_000) }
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
    fun `full plays of new picks move the mix toward new songs slowly, and only within bounds`() {
        val good = List(5) { Outcome(now - it, Bucket.DISCOVER, good = true) }
        val five = mixOf(Adventure.MIX, good)
        assertEquals(1.0 / 3 + 0.05, five.explore, 1e-9)
        assertEquals(0.55, five.discover, 1e-9)
        val many = mixOf(Adventure.MIX, List(100) { Outcome(now - it, Bucket.DISCOVER, good = true) })
        assertEquals(1.0 / 3 + 0.15, many.explore, 1e-9)
        assertEquals(0.7, many.discover, 1e-9)
    }

    @Test
    fun `early skips of rediscoveries move the mix back toward songs you love, and familiar picks do not move it`() {
        val skipped = mixOf(Adventure.MIX, List(100) { Outcome(now - it, Bucket.REDISCOVER, good = false) })
        assertEquals(1.0 / 3 - 0.15, skipped.explore, 1e-9)
        assertEquals(0.7, skipped.discover, 1e-9)
        assertEquals(startOf(Adventure.MIX), mixOf(Adventure.MIX, List(10) { Outcome(now - it, Bucket.FAMILIAR, good = false) }))
        assertEquals(startOf(Adventure.MIX), mixOf(Adventure.MIX, List(10) { Outcome(now - it, Bucket.DISCOVER, good = null) }))
    }

    @Test
    fun `a play a suggestion started is an outcome, in the bucket its song was in then`() {
        val newSong = of(6, 0, 0)
        val plays = (history + play(newSong, now - day, by = StartedBy.SUGGESTED) + play(of(4, 0, 0), now - 2 * day, by = StartedBy.SUGGESTED, how = PlayEnd.NEXT, leftAtMs = 2_000))
            .sortedBy { it.startedAt }
        val outcomes = Taste.of(plays, library, emptyMap(), now, amman).outcomes
        assertEquals(listOf(Outcome(now - 2 * day, Bucket.REDISCOVER, false), Outcome(now - day, Bucket.DISCOVER, true)), outcomes)
    }

    // Reasons

    private fun moment(text: String): Long = ZonedDateTime.parse(text).toInstant().toEpochMilli()

    /** Why For you brings [song], the only one of [library] it may take. */
    private fun forYouSays(song: Song, taste: Taste, library: Library): Reason? =
        forYou(taste, library, startOf(Adventure.MIX), library.songs.mapTo(HashSet()) { it.path } - song.path, Random(1), amman).single().also { assertEquals(song, it.song) }.reason

    private fun known(songs: Map<String, SongTaste> = emptyMap(), likings: Map<String, Liking> = emptyMap(), artists: Map<String, Double> = emptyMap(), albums: Map<String, Double> = emptyMap(), genres: Map<String, Double> = emptyMap(), friends: Map<String, FriendLove> = emptyMap(), similar: Map<String, List<SimilarArtist>> = emptyMap()) =
        Taste(now, Weights(), songs, likings, artists, albums, genres, emptyMap(), friends, emptySet(), similar)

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
        val small = Library.of(listOf(low, tide, slow, bus, cousin, copper), Settings())
        val played = Taste.of(heard(copper, 5), small, emptyMap(), now, amman).songs

        assertEquals(Reason.NewFrom("Kestrel"), forYouSays(low, known(played, artists = mapOf("Kestrel" to 0.9), genres = mapOf("Dream pop" to 0.4), albums = mapOf(albumKey(low)!! to 0.2)), small))
        assertEquals(Reason.LikedGenre("Dream pop"), forYouSays(tide, known(played, genres = mapOf("Dream pop" to 1.0)), small))
        // Most of its place, but not one "you play a lot": the words would not be true.
        assertNull(forYouSays(low, known(played, artists = mapOf("Kestrel" to 0.25)), small))
        assertNull(forYouSays(tide, known(played, genres = mapOf("Dream pop" to 0.25)), small))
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
    fun `an artist or a genre is one you play a lot from 3 plays on, whatever its share of your liking`() {
        val copper = song("Music/Copper Sky.mp3", artist = "Kestrel", genre = "Dream pop", id = 1)
        val low = song("Music/Low Sun.mp3", artist = "Kestrel", id = 2)
        val tide = song("Music/Tide Lines.mp3", artist = "Nobody Yet", genre = "Dream pop", id = 3)
        val cousin = song("Music/Second Shore.mp3", artist = "Odile Marsh", id = 4)
        val small = Library.of(listOf(copper, low, tide, cousin), Settings())
        val alike = mapOf("Kestrel" to listOf(SimilarArtist("Odile Marsh", 0.9f)))
        fun tasteOf(times: Int, hearts: Map<String, Long> = emptyMap()) = Taste.of(heard(copper, times), small, hearts, now, amman, similar = alike)
        fun says(taste: Taste) = listOf(low, tide, cousin).map { forYouSays(it, taste, small) } + moreLike(taste, small, Seed.OfSong(low), setOf(Basis.ARTIST), emptySet(), amman).picks.single { it.song == cousin }.reason

        val little = listOf(null, null, Reason.LikeArtist("Kestrel", often = false), Reason.LikeArtist("Kestrel", often = false))
        assertEquals("one play", little, says(tasteOf(1)))
        assertEquals("two plays", little, says(tasteOf(2)))
        assertEquals("a heart and no play", little, says(tasteOf(0, hearts = mapOf(copper.path to 0L))))
        assertEquals("three plays", listOf(Reason.NewFrom("Kestrel"), Reason.LikedGenre("Dream pop"), Reason.LikeArtist("Kestrel", often = true), Reason.LikeArtist("Kestrel", often = true)), says(tasteOf(3)))
    }

    @Test
    fun `More like this says you often play two together only once you do, counted both ways`() {
        val copper = song("Music/Copper Sky.mp3", artist = "Halden", id = 1)
        val pier = song("Music/Far Pier.mp3", artist = "Odile Marsh", id = 2)
        val small = Library.of(listOf(copper, pier), Settings())
        fun one(first: Song, next: Song, days: Int, by: StartedBy = StartedBy.PICKED, shuffled: Boolean = false) =
            listOf(play(first, now - days * day, by = StartedBy.AUTO), play(next, now - days * day + first.durationMs, by = by, shuffled = shuffled))
        fun says(vararg plays: List<LoggedPlay>) =
            moreLike(Taste.of(plays.toList().flatten().sortedBy { it.startedAt }, small, emptyMap(), now, amman), small, Seed.OfSong(copper), Basis.entries.toSet(), emptySet(), amman).picks.single().reason

        assertEquals("one shuffled neighbour", Reason.Together(often = false), says(one(copper, pier, 5, StartedBy.AUTO, shuffled = true)))
        assertEquals("picked once and came on once", Reason.Together(often = false), says(one(copper, pier, 5), one(pier, copper, 9, StartedBy.AUTO)))
        assertEquals("picked once each way", Reason.Together(often = true), says(one(copper, pier, 5), one(pier, copper, 9)))
        assertEquals("picked after it twice", Reason.Follows(copper.path), says(one(copper, pier, 5), one(copper, pier, 9)))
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
    fun `Autoplay says the queue's artist when that gave half of the song's place`() {
        val glass = song("Music/Glass Road.mp3", artist = "Mira Solen", id = 1)
        val queue = listOf(song("Music/Q/First.mp3", artist = "Mira Solen", id = 2)) + (0 until 3).map { song("Music/Q/Other $it.mp3", artist = "Other $it", id = 10L + it) }
        val small = Library.of(queue + glass, Settings())
        val picks = autoplay(known(), small, startOf(Adventure.MIX), queue, queue.mapTo(HashSet()) { it.path }, Random(1), amman)
        assertEquals(listOf(Pick(glass, Bucket.DISCOVER, Reason.LikeQueue("Mira Solen"))), picks)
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
        val both = Weighed().add(Part.PLAYS, 1.0) { Reason.HeardToEnd }.add(Part.QUEUE_ARTIST, 1.0) { Reason.LikeQueue("Kestrel") }
        assertEquals(Reason.LikeQueue("Kestrel"), both.reason(amman))
        val untrue = Weighed().add(Part.PLAYS, 1.0) { Reason.HeardToEnd }.add(Part.QUEUE_ARTIST, 1.0) { null }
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

        // Autoplay weighs them again by the queue.
        val leaders = listOf("Halden" to "Dream pop", "Kestrel" to null).map { (artist, genre) -> Leader(song("Music/Q/$artist.mp3", artist = artist, genre = genre), 1.0, null) }
        val liked = likeQueue(pools, library, leaders)
        Bucket.entries.flatMap(liked::of).forEach {
            assertEquals(it.weighed.all, it.weight, 0.0)
            val times = 1 + (if (it.song.artist in setOf("Halden", "Kestrel")) 2 else 0) + if (it.song.genre == "Dream pop") 1 else 0
            assertAddsUp("Autoplay ${it.song.title}", expected(it.song, it.bucket) * times, it.weighed)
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
        albums.indices.drop(2).forEach { i -> assertFalse("3 of an album in a row at $i", albums[i] == albums[i - 1] && albums[i] == albums[i - 2]) }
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
        // Each song by its place in the library, as drawn before Autoplay's places came (4.7.1).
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
            22F 13F 40R 3F 31F 21F 14F 56D 2F 23F 10F 51R 0F 24F 12F 32F 1F 54R 20F 30F
            4F 12F 38D 21F 43R 1F 34F 24F 46D 14F 30F 53R 20F 10F 32F 9D 22F 50R 33F 13F
            4F 19D 44R 34F 69D 2F 12F 40R 36D 0F 22F 17D 41R 32F 75D 3F 11F 50R 48D 31F
            24F 51R 30F 6D 22F 11F 33F 9D 20F 44R 34F 3F 14F 50R 32F 26D 0F 12F 31F 28D 2F 54R 13F 23F 1F 55D 10F 40R 4F 21F
            13F 5D 24F
            22F 13F 52R 3F 21F 31F 14F 75D 1F 23F 11F 42R 2F 24F 10F 32F 0F 51R 12F 20F
            22F 14F 5D 30F 41R 20F 1F 13F 62D 23F 3F 40R 32F 24F 11F 9D 33F 51R 21F 4F
            4F 18D 43R 31F 72D 1F 12F 52R 35D 3F 21F 74D 53R 34F 68D 22F 57F 44R 16D 32F
            57F 21F 17D 33F 53R 22F 0F 15D 32F 54R 1F 23F 14F 37D 2F 44R 20F 30F 4F 11F 29D 31F 42R 13F 24F 34F 76D 12F 43R 3F
            13F 6D 24F
            """.trimIndent(),
            drawn.joinToString("\n") { picks -> picks.joinToString(" ") { "${songs.indexOf(it.song)}${it.bucket.name.first()}" } },
        )
    }

    // Autoplay

    @Test
    fun `Autoplay goes on with songs like the queue, the first one that often follows its last song`() {
        val last = of(2, 0, 4)
        val next = of(3, 0, 2)
        val plays = (history + List(3) { listOf(play(last, now - (40 + it) * day), play(next, now - (40 + it) * day + last.durationMs)) }.flatten()).sortedBy { it.startedAt }
        val withFollows = Taste.of(plays, library, emptyMap(), now, amman)
        val queue = (0 until 5).map { of(2, 0, it) }
        val picks = autoplay(withFollows, library, startOf(Adventure.MIX), queue, queue.map { it.path }.toSet(), Random(3), amman)
        // A whole batch (user 2026-11-22: 20, was 5).
        assertEquals(AUTOPLAY_SONGS, picks.size)
        assertEquals(Pick(next, Bucket.FAMILIAR, Reason.Follows(last.path)), picks.firstOrNull())
        assertTrue(picks.none { it.song in queue })
        assertFresh(picks, before = queue)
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

    /** Autoplay's 20 songs with [copperSky] leading, for each of a few draws: how many are close to it, and the others' buckets. */
    private fun batches(adventure: Adventure, mix: Mix = startOf(adventure)): List<Pair<Int, Map<Bucket, Int>>> = (1..5).map { seed ->
        val picks = autoplay(wideTaste, wide, mix, listOf(copperSky), emptySet(), Random(seed), amman, lead = listOf(copperSky), close = closeShare(adventure, mix))
        assertEquals(AUTOPLAY_SONGS, picks.size)
        assertFresh(picks)
        val (close, others) = picks.partition { it.song.genre == genres[0] }
        close.size to others.groupingBy { it.bucket }.eachCount()
    }

    @Test
    fun `of 20 Autoplay songs 18, 15 or 10 are close by the setting, the others quiet or new`() {
        assertEquals(List(5) { 18 to mapOf(Bucket.REDISCOVER to 1, Bucket.DISCOVER to 1) }, batches(Adventure.FAMILIAR))
        assertEquals(List(5) { 15 to mapOf(Bucket.REDISCOVER to 2, Bucket.DISCOVER to 3) }, batches(Adventure.MIX))
        assertEquals(List(5) { 10 to mapOf(Bucket.REDISCOVER to 4, Bucket.DISCOVER to 6) }, batches(Adventure.DISCOVER))
    }

    @Test
    fun `what the mix has learned moves the close places by as much`() {
        fun learned(good: Boolean) = mixOf(Adventure.MIX, List(10) { Outcome(now - it, if (it % 2 == 0) Bucket.DISCOVER else Bucket.REDISCOVER, good) })
        assertEquals(List(5) { 13 }, batches(Adventure.MIX, learned(good = true)).map { it.first })
        assertEquals(List(5) { 17 }, batches(Adventure.MIX, learned(good = false)).map { it.first })
    }

    @Test
    fun `Autoplay is as long as before with few songs, without genres, and with one artist only`() {
        fun length(songs: List<Song>, plays: List<LoggedPlay>): List<Int> {
            val small = Library.of(songs, Settings())
            val queue = songs.take(1)
            return (1..5).map { seed -> autoplay(Taste.of(plays, small, emptyMap(), now, amman), small, startOf(Adventure.MIX), queue, setOf(queue[0].path), Random(seed), amman).size }
        }
        // 4.7.0's lengths.
        assertEquals("ten songs", List(5) { 9 }, length((0 until 10).map { of(it % 8, it / 8, 0) }, emptyList()))
        assertEquals("no genres", List(5) { 20 }, length(songs.map { it.copy(genre = null) }, history))
        assertEquals("one artist", List(5) { 0 }, length((0 until 10).map { of(0, it / 5, it % 5) }, emptyList()))
    }

    @Test
    fun `a song that leads alone in its genre still leaves a whole batch, loved songs first`() {
        // Nothing but its artist is close, and an artist comes at most every fourth song.
        val lead = of(0, 0, 0).copy(genre = null)
        val picks = autoplay(taste, library, startOf(Adventure.MIX), listOf(lead), setOf(lead.path), Random(3), amman, lead = listOf(lead))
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
                "$adventure, $loved loved" to (1..5).map { seed -> autoplay(light, large, startOf(adventure), listOf(lead), setOf(lead.path), Random(seed), amman, lead = listOf(lead), close = closeShare(adventure, startOf(adventure))).size }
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
            adventure to (1..5).map { seed -> autoplay(devoted, large, startOf(adventure), listOf(lead), setOf(lead.path), Random(seed), amman, lead = listOf(lead), close = closeShare(adventure, startOf(adventure))).size }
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

    /** The lengths of a few Autoplay batches in the library of [artists], the first one's first song leading. */
    private fun lengths(artists: String, adventure: Adventure): List<Int> {
        val (library, taste) = made(artists)
        val lead = library.songs.first { it.artist == "Made 0" }
        return (1..10).map { autoplay(taste, library, startOf(adventure), listOf(lead), setOf(lead.path), Random(it), amman, lead = listOf(lead), close = closeShare(adventure, startOf(adventure))).size }
    }

    @Test
    fun `in these libraries of 3 to 6 artists a batch may be up to 3 songs shorter than 4_7_0's, never more`() {
        // 4.7.0's lengths at Familiar, Mix and Discover.
        val before = mapOf(
            "10N0 10N0 10N0" to listOf(2, 2, 2),
            "8N1 7L0 4Q1 19N0" to listOf(18, 18, 18),
            "12L2 12Q0 9Q1 1N3 1N2" to listOf(9, 9, 9),
            "6M1 2L1 13L1 8L3 2N0 1N0" to listOf(20, 19, 19),
        )
        before.forEach { (artists, lengths) ->
            Adventure.entries.zip(lengths).forEach { (adventure, length) ->
                val now = lengths(artists, adventure)
                assertTrue("$artists at $adventure: $now, $length before", now.min() >= length - 3)
            }
        }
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
        return autoplay(fresh, small, startOf(Adventure.MIX), lead.take(1), lead.mapTo(HashSet()) { it.path }, Random(1), amman, lead = lead).associate { it.song.title to it.reason }
    }

    @Test
    fun `a genre in common is close, also of two in one tag, and Other is none`() {
        fun tagged(title: String, genre: String?) = song("Music/Tags/$title.mp3", title = title, artist = "By $title", genre = genre)
        val lead = tagged("Lead", "Post rock; Hip-Hop")
        val said = saidAfter(listOf(lead), listOf(tagged("One", "Post Rock"), tagged("Two", "hip hop/Jazz"), tagged("Three", "Jazz"), tagged("Four", null)))
        assertEquals(mapOf("One" to Reason.LikeQueue("Post Rock", lead.path), "Two" to Reason.LikeQueue("hip hop/Jazz", lead.path), "Three" to null, "Four" to null), said)
        val other = tagged("Other lead", "Other")
        assertEquals(mapOf("Five" to null), saidAfter(listOf(other), listOf(tagged("Five", "Other"))))
    }

    @Test
    fun `a close song says the song that led, and one the lead gave less than half says nothing`() {
        fun made(title: String, artist: String, genre: String?, album: String? = null) = song("Music/Made/$title.mp3", title = title, artist = artist, genre = genre, album = album, albumArtist = album?.let { "Various" })
        val leads = listOf(made("Copper Sky", "Halden", "Post rock", album = "Night Mix"), made("Ember Road", "Kestrel", "Dream pop"))
        val said = saidAfter(
            leads,
            listOf(made("By genre", "One", "Post rock"), made("By artist", "Halden", null), made("By album", "Two", null, album = "Night Mix"), made("By the older's genre", "Three", "Dream pop"), made("By the older's artist", "Kestrel", null)),
        )
        val expected = mapOf(
            "By genre" to Reason.LikeQueue("Post rock", leads[0].path),
            "By artist" to Reason.LikeQueue("Halden", leads[0].path),
            "By album" to null,
            "By the older's genre" to null,
            "By the older's artist" to Reason.LikeQueue("Kestrel", leads[1].path),
        )
        assertEquals(expected, said)
    }

    @Test
    fun `a song without artist, album or genre hands the lead to the one kept before it`() {
        val bare = song("Music/Untagged.mp3", title = "Untagged", artist = null)
        val before = song("Music/Before.mp3", title = "Before", artist = "Halden", genre = "Post rock")
        val next = song("Music/Next.mp3", title = "Next", artist = "Kestrel", genre = "Post rock")
        assertEquals(mapOf("Next" to Reason.LikeQueue("Post rock", before.path)), saidAfter(listOf(bare, before), listOf(next)))
    }

    /** Smart shuffle's suggestions among [count] of the queue's own songs, none of them of either genre, with [copperSky] leading. */
    private fun mixedIn(count: Int, seed: Int, adventure: Adventure = Adventure.MIX): List<Pick> {
        val own = (0 until count).map { Upcoming(song("Music/Own $it.mp3", artist = "Own $it", id = 4_100L + it), suggested = false) }
        return smartInserts(wideTaste, wide, startOf(adventure), copperSky, own, emptySet(), Random(seed), amman, lead = listOf(copperSky), close = closeShare(adventure, startOf(adventure))).map { it.pick }
    }

    @Test
    fun `three of four Smart shuffle suggestions are close at Mix, and none is a song loved now`() {
        (1..10).forEach { seed ->
            val picks = mixedIn(8, seed)
            assertEquals(4, picks.size)
            assertEquals("draw $seed", 3, picks.count { it.song.genre == genres[0] })
            // Quiet ones and new ones come as often as before.
            assertEquals(mapOf(Bucket.REDISCOVER to 2, Bucket.DISCOVER to 2), picks.groupingBy { it.bucket }.eachCount())
        }
    }

    @Test
    fun `asked for one song at a time, Smart shuffle keeps the same share of close ones`() {
        listOf(Adventure.FAMILIAR to 0.9, Adventure.MIX to 0.75, Adventure.DISCOVER to 0.5).forEach { (adventure, share) ->
            val picks = (1..400).map { mixedIn(startOf(adventure).oneIn, it, adventure).single() }
            assertEquals("$adventure", share, picks.count { it.song.genre == genres[0] } / 400.0, 0.07)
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
                (1..10).map { smartInserts(taste, library, startOf(adventure), by[0], by.drop(1).map { song -> Upcoming(song, suggested = false) }, by.mapTo(HashSet()) { song -> song.path }, Random(it), amman, lead = by.take(1), close = closeShare(adventure, startOf(adventure))).size }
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
    fun `More like a song puts the songs played with it first, then its artist, its genre and its years`() {
        val seed = of(0, 0, 0)
        val together = of(5, 1, 2)
        val plays = (history + List(3) { listOf(play(seed, now - (50 + it) * day), play(together, now - (50 + it) * day + seed.durationMs)) }.flatten()).sortedBy { it.startedAt }
        val withFollows = Taste.of(plays, library, emptyMap(), now, amman)
        val more = moreLike(withFollows, library, Seed.OfSong(seed), Basis.entries.toSet(), emptySet(), amman)
        assertEquals(Pick(together, Bucket.FAMILIAR, Reason.Follows(seed.path)), more.picks.firstOrNull())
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
