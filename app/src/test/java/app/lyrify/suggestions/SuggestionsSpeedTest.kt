package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.player.SourceKind
import app.lyrify.settings.Adventure
import app.lyrify.settings.Settings
import app.lyrify.sound.Int8
import app.lyrify.sound.SongSound
import app.lyrify.sound.SoundData
import app.lyrify.sound.SoundStore
import app.lyrify.sound.soundPoints
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import app.lyrify.stats.facts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.management.ManagementFactory
import java.time.ZoneId
import kotlin.math.pow
import kotlin.random.Random

/**
 * The engine on a big phone's history: 7,500 songs and 100,000 plays over three years, made up. Each step's time goes to
 * the test's output (sg1-report.md has the numbers); the bound is loose, to catch a step gone quadratic, not to time a phone.
 */
class SuggestionsSpeedTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val amman = ZoneId.of("Asia/Amman")
    private val now = 1_795_000_000_000L
    private val random = Random(42)

    private val songs = (0 until 750).flatMap { a ->
        (0 until 10).map { n ->
            song(
                "Music/Artist $a/Album ${n / 5}/Song $n.mp3", title = "Song $a $n", artist = "Artist $a", album = "Album $a ${n / 5}", track = n % 5 + 1,
                genre = "Genre ${a % 20} rock", year = 1970 + a % 50, addedAt = now - 1_000L * 86_400_000L, id = a * 10L + n + 1,
            )
        }
    }
    private val library = Library.of(songs, Settings())

    /** 100,000 plays over three years, a few songs played far more than most (a power law), sessions of a few songs. */
    private val plays: List<LoggedPlay> = run {
        val span = 3 * 365 * 86_400_000L
        var at = now - span
        val step = span / 100_000
        List(100_000) {
            at += (step * random.nextDouble() * 2).toLong()
            val index = (songs.size * random.nextDouble().pow(3)).toInt().coerceAtMost(songs.size - 1)
            val song = songs[index]
            val by = StartedBy.entries[random.nextInt(StartedBy.entries.size)]
            val skipped = random.nextDouble() < 0.25
            val left = if (skipped) (song.durationMs * random.nextDouble()).toLong() else song.durationMs
            LoggedPlay(song.ref, at, left, left >= song.durationMs / 2, PlayStart(by, SourceKind.SONGS, random.nextBoolean(), null), 180, PlayEnded(if (skipped) PlayEnd.NEXT else PlayEnd.FINISHED, left))
        }
    }

    /** [work]'s CPU time on this thread, in ms: the engine runs here, and the wall clock counts the wait for a core on CI. */
    private inline fun <T> timed(times: MutableMap<String, Long>, name: String, work: () -> T): T {
        val threads = ManagementFactory.getThreadMXBean()
        val start = threads.currentThreadCpuTime
        assertTrue("no thread CPU time on this JVM", start >= 0)
        return work().also { times[name] = (threads.currentThreadCpuTime - start) / 1_000_000 }
    }

    @Test
    fun `7,500 songs and 100,000 plays take well under a few seconds per step on the laptop`() {
        val times = LinkedHashMap<String, Long>()
        val favourites = songs.take(200).associate { it.path to 0L }
        val taste = timed(times, "taste") { Taste.of(plays, library, favourites, now, amman) }
        val mix = startOf(Adventure.MIX)
        val avoid = taste.recentPaths
        val forYou = timed(times, "forYou") { forYou(taste, library, mix, avoid, Random(1), amman) }
        val queue = songs.subList(100, 150)
        val autoplay = timed(times, "autoplay") { autoplay(taste, library, mix, queue, avoid + queue.map { it.path }, Random(2), amman) }
        val leaders = listOf(0, 1_000, 2_000, 3_000).map { Leader(songs[it]) }
        val likeness = Likeness(library, taste.follows, emptyMap(), taste.similar)
        fun led() = autoplay(taste, library, mix, queue, avoid + queue.map { it.path }, Random(2), amman, lead = leaders, likeness = likeness)
        // The first asks what each song is; the ones after it know.
        timed(times, "autoplay, four songs lead") { led() }
        repeat(20) { led() }
        timed(times, "autoplay, four songs lead, 10 more") { repeat(10) { led() } }
        timed(times, "autoplay, four other songs lead, 10 times") {
            repeat(10) { n -> autoplay(taste, library, mix, queue, avoid + queue.map { it.path }, Random(2), amman, lead = leaders.map { Leader(songs[songs.indexOf(it.song) + (n + 1) * 10]) }, likeness = likeness) }
        }
        val sounds = madeSounds(songs) { song -> song.album!!.split(' ').let { (_, artist, n) -> (artist.toInt() * 2 + n.toInt()) * 7 % 24 } }
        val file = SoundStore(folder.newFile("sound.bin")) {}
        file.write(SoundData(songs = songs.associate { song ->
            val point = sounds.getValue(song.path)
            val mood = floatArrayOf(point.valence.toFloat(), point.arousal.toFloat())
            song.path to Int8.of(point.vector).let { SongSound(song.modifiedAt, song.sizeBytes, it.code, it.scale, av = mood + mood) }
        }))
        val points = timed(times, "the sounds' file, read once") { soundPoints(file.read()) }
        val bySound = timed(times, "what sound says, worked out once") { CloseBySound(library, points, likeness) }
        timed(times, "autoplay with sound, first") { autoplay(taste, library, mix, queue, avoid + queue.map { it.path }, Random(2), amman, lead = leaders, likeness = likeness, sounds = bySound) }
        timed(times, "autoplay with sound, four songs lead, 10 more") {
            repeat(10) { autoplay(taste, library, mix, queue, avoid + queue.map { it.path }, Random(2), amman, lead = leaders, likeness = likeness, sounds = bySound) }
        }
        val others = timed(times, "autoplay with sound, four other songs lead, 10 times") {
            List(10) { n -> autoplay(taste, library, mix, queue, avoid + queue.map { it.path }, Random(2), amman, lead = leaders.map { Leader(songs[songs.indexOf(it.song) + (n + 1) * 10]) }, likeness = likeness, sounds = bySound) }
        }
        val upcoming = songs.subList(200, 260).map { Upcoming(it, suggested = false) }
        val inserts = timed(times, "smartShuffle") { smartInserts(taste, library, mix, songs[199], upcoming, avoid + upcoming.map { it.song.path }, Random(3), amman) }
        val more = timed(times, "moreLike") { moreLike(taste, library, Seed.OfSong(songs[5]), Basis.entries.toSet(), emptySet(), amman) }
        val health = timed(times, "health") { health(plays, taste, library) }
        timed(times, "the facts of a list's 20 songs") { facts(plays, library, amman, now, songs.take(20).mapTo(HashSet()) { it.path }) }
        System.out.println("sg1 speed (CPU ms, laptop JVM): $times; steps=${health.steps}")

        assertEquals(FOR_YOU_SONGS, forYou.size)
        assertEquals(AUTOPLAY_SONGS, autoplay.size)
        assertTrue(inserts.isNotEmpty() && more.picks.isNotEmpty() && health.steps > 0)
        assertTrue("set-up: sound has a say", bySound.speaks)
        assertTrue("set-up: sound brings some", others.flatten().any { it.reason is Reason.SoundsLike })
        assertTrue("too slow: $times", times.values.all { it < 5_000 })
    }
}
