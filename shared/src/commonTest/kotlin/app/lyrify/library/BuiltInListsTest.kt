package app.lyrify.library

import app.lyrify.settings.Settings
import app.lyrify.stats.NoPlays
import app.lyrify.stats.PlaysQuery
import app.lyrify.stats.SongPlays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

private const val NOW: Long = 1_800_000_000_000L
private const val DAY: Long = 86_400_000L

/** The built-in lists on every platform: Recently added, Most played, Recently played and Not played. Made-up names only. */
class BuiltInListsTest {
    @Test
    fun recentlyAddedIsTheSongsAddedFromItsPeriodsStartTheNewestFirstAndEverySongForAllTime() {
        val library = Library.of(
            listOf(
                song("Music/a.mp3", addedAt = NOW - 2 * DAY),
                song("Music/b.mp3", addedAt = NOW - 31 * DAY),
                song("Music/c.mp3", addedAt = NOW - 1 * DAY),
                song("Music/d.mp3", addedAt = null),
                song("Music/e.mp3", addedAt = NOW - DAY, durationMs = 2_000),
                song("Music/f.mp3", addedAt = NOW - 30 * DAY),
            ),
            Settings(),
        )

        assertEquals(listOf("c", "a", "f"), recentlyAdded(library, NOW - 30 * DAY).map { it.title })
        // All time: every song, those MediaStore gave no date last.
        assertEquals(listOf("c", "a", "f", "b", "d"), recentlyAdded(library, null).map { it.title })
    }

    @Test
    fun mostPlayedIsTheTopFiftyAndRecentlyPlayedTheLatestFiveHundredInThePlayCountersOrder() = runBlocking {
        val a = song("Music/a.mp3", id = 1)
        val b = song("Music/b.mp3", id = 2)
        val clip = song("Music/clip.mp3", id = 3, durationMs = 1_000)
        val library = Library.of(listOf(a, b, clip), Settings())
        val asked = mutableListOf<Pair<Int, Long?>>()
        val plays = object : PlaysQuery {
            override suspend fun mostPlayed(limit: Int, since: Long?): List<SongPlays> =
                listOf(b.ref, clip.ref, SongRef(VOLUME + "Music/Gone/x.mp3"), a.ref).map { SongPlays(it, 3, null, 0) }.also { asked += limit to since }

            override suspend fun recentlyPlayed(limit: Int, since: Long?): List<SongPlays> = listOf(a.ref, b.ref).map { SongPlays(it, 1, NOW, 0) }.also { asked += limit to since }

            override suspend fun plays(song: SongRef): SongPlays? = null
        }

        assertEquals(listOf(b, a), mostPlayed(plays, library, NOW - 1_000))
        assertEquals(listOf(a, b), recentlyPlayed(plays, library, null))
        assertEquals(listOf(50 to NOW - 1_000, 500 to null), asked)
    }

    @Test
    fun notPlayedIsTheNeverPlayedTheNewestAddedFirstThenTheLongestSincePlayed() = runBlocking {
        val old = song("Music/Old Pier.mp3", id = 1, addedAt = NOW - 300 * DAY)
        val fresh = song("Music/Fresh Paint.mp3", id = 2, addedAt = NOW - DAY)
        val undated = song("Music/No Date.mp3", id = 3)
        val longAgo = song("Music/Long Ago.mp3", id = 4, addedAt = NOW - 200 * DAY)
        val lately = song("Music/Lately.mp3", id = 5, addedAt = NOW - 100 * DAY)
        val loved = song("Music/Loved.mp3", id = 6, addedAt = NOW - 50 * DAY)
        val episode = song("Music/Talks/Episode 3.mp3", id = 7, addedAt = NOW - DAY, isPodcast = true)
        val library = Library.of(listOf(old, fresh, undated, longAgo, lately, loved, episode), Settings())
        val since = NOW - 15 * DAY
        val asked = mutableListOf<Pair<Int, Long?>>()
        val plays = object : PlaysQuery {
            // What Most played counts: over all time three songs, in the period one of them.
            override suspend fun mostPlayed(limit: Int, since: Long?): List<SongPlays> {
                asked += limit to since
                val ever = listOf(SongPlays(loved.ref, 9, NOW - DAY, 0), SongPlays(lately.ref, 4, NOW - 40 * DAY, 0), SongPlays(longAgo.ref, 1, NOW - 90 * DAY, 0))
                return if (since == null) ever else ever.take(1)
            }

            override suspend fun recentlyPlayed(limit: Int, since: Long?): List<SongPlays> = emptyList()

            override suspend fun plays(song: SongRef): SongPlays? = null
        }

        val period = notPlayed(plays, library, since)
        assertEquals(listOf(fresh, old, undated, longAgo, lately), period.map { it.first })
        // Each with its plays of all time, for the note of when it was played last; none for a song never played.
        assertEquals(listOf(null, null, null, NOW - 90 * DAY, NOW - 40 * DAY), period.map { it.second?.lastPlayedAt })
        // All time: the songs never played. The podcast episode is out in both, as Most played leaves it out.
        assertEquals(listOf(fresh, old, undated), notPlayed(plays, library, null).map { it.first })
        // Every song Most played counts, never only its top 50, over the period asked and over all time.
        assertEquals(setOf(Int.MAX_VALUE to since, Int.MAX_VALUE to null), asked.toSet())
    }

    @Test
    fun songsThatTieKeepTheLibrarysOrder() = runBlocking {
        val songs = listOf("Ash", "Birch", "Cedar", "Dune").map { song("Music/$it.mp3", addedAt = NOW - DAY) }
        val undated = listOf("Elm", "Fir").map { song("Music/$it.mp3") }
        val library = Library.of((songs + undated).reversed(), Settings())
        val plays = object : PlaysQuery by NoPlays {
            override suspend fun mostPlayed(limit: Int, since: Long?): List<SongPlays> = listOf("Dune", "Birch").map { SongPlays(SongRef("${VOLUME}Music/$it.mp3"), 1, NOW - DAY, 0) }
        }

        assertEquals(songs + undated, recentlyAdded(library, null))
        assertEquals(songs, recentlyAdded(library, NOW - DAY))
        assertEquals(songs + undated, notPlayed(NoPlays, library, null).map { it.first })
        // Played last at the same moment, on the day before the period's.
        val earlier = object : PlaysQuery by NoPlays {
            override suspend fun mostPlayed(limit: Int, since: Long?): List<SongPlays> = if (since == null) plays.mostPlayed(limit) else emptyList()
        }
        assertEquals(listOf("Ash", "Cedar", "Elm", "Fir", "Birch", "Dune"), notPlayed(earlier, library, NOW).map { it.first.title })
        assertEquals(listOf("Dune", "Birch"), mostPlayed(plays, library, null).map { it.title })
    }
}
