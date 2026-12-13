package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.SourceKind
import app.lyrify.settings.Settings
import app.lyrify.stats.JdbcPlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayStart
import app.lyrify.stats.PlaysSchema
import app.lyrify.stats.SONG_KEY_LENGTH_STEP_MS
import app.lyrify.stats.StartedBy
import app.lyrify.stats.loggedPlayOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.sqlite.SQLiteConfig
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Keep this mood's offline replay: the play log's own sessions (a gap of 30 minutes or more starts a new one) replayed
 * through the session learner, each session seeded by its first song, each later play scored by the learner as it stood
 * just before it. It scores how well the learner tells the songs kept from the early skips (AUC: the chance a keep
 * outscores an early skip, a tie half) and how often a song kept was in its top 10 (hit@10). Made-up sessions only in
 * the build; the owner's log only on the laptop, from a copy, when [REPLAY_DB] names one:
 *
 * `KJB_MOOD_REPLAY_DB=/path/to/plays-copy.db ./gradlew --no-daemon :app:testDebugUnitTest --tests 'app.lyrify.suggestions.MoodReplayTest'`
 *
 * Add --rerun after refreshing the copy in place: only its path is a test input, so the old result is reused otherwise.
 *
 * writes app/build/reports/mood-replay.txt (numbers only: no titles, artists or paths). Its songs are rebuilt from each
 * play's song key (title, artist, album, length), so genres and years are unknown there and score as unknown.
 */
class MoodReplayTest {
    private val amman = ZoneId.of("Asia/Amman")
    private val t0 = ZonedDateTime.parse("2026-10-01T20:00+03:00").toInstant().toEpochMilli()

    @Test
    fun `AUC is the chance a keep outscores an early skip, a tie counting half`() {
        assertEquals(1.0, auc(listOf(0.9, 0.8), listOf(0.1, 0.2)), 1e-9)
        assertEquals(0.0, auc(listOf(0.1), listOf(0.9)), 1e-9)
        assertEquals(0.5, auc(listOf(0.5), listOf(0.5)), 1e-9)
        assertEquals(0.75, auc(listOf(0.9, 0.5), listOf(0.5)), 1e-9)
        assertEquals(0.5, auc(emptyList(), listOf(0.5)), 1e-9)
    }

    @Test
    fun `on made-up sessions the learner tells keeps from early skips and finds the keeps near its top`() {
        val folk = (0 until 6).flatMap { a -> (0 until 4).map { n -> song("Music/Folk/$a/$n.mp3", title = "Folk $a $n", artist = "Folk Band $a", album = "Folk $a", genre = "Folk", year = 2004 + a) } }
        val techno = (0 until 4).flatMap { a -> (0 until 4).map { n -> song("Music/Techno/$a/$n.mp3", title = "Volt $a $n", artist = "Volt Crew $a", album = "Volt $a", genre = "Techno", year = 2019) } }
        val library = Library.of(folk + techno, Settings())
        val plays = buildList {
            var at = t0
            repeat(8) { session ->
                // Each evening: a folk band's first song picked, then the rest of that band and the next one kept, and
                // techno skipped at once, in turns.
                val band = session % 6
                val seed = folk[band * 4]
                add(play(seed, at, StartedBy.PICKED, PlayEnd.FINISHED, seed.durationMs))
                at += seed.durationMs
                repeat(6) { n ->
                    val kept = if (n < 3) folk[band * 4 + n + 1] else folk[((band + 1) % 6) * 4 + n - 3]
                    add(play(kept, at, StartedBy.SUGGESTED, PlayEnd.FINISHED, kept.durationMs))
                    at += kept.durationMs
                    val skipped = techno[(session * 3 + n) % techno.size]
                    add(play(skipped, at, StartedBy.SUGGESTED, PlayEnd.NEXT, 8_000))
                    at += 8_000
                }
                at += 86_400_000L
            }
        }

        val score = replay(plays, library, amman)

        assertEquals(8, score.sessions)
        assertTrue("$score", score.keeps > 20 && score.skips > 20)
        assertTrue("$score", score.auc > 0.8)
        assertTrue("$score", score.hitAt10 > 0.5)
    }

    @Test
    fun `the owner's log, when a copy is named, is replayed and its numbers written to a report`() {
        val path = System.getenv(REPLAY_DB)
        assumeTrue("set $REPLAY_DB to a copy of plays.db to replay it", path != null)
        val plays = readOnly(File(path!!))
        val songs = plays.map { it.song.path to it.start?.songKey }.distinctBy { it.first }.map { (at, key) -> songOfKey(at, key) }
        val score = replay(plays, Library.of(songs, Settings()), ZoneId.systemDefault(), maxSessions = System.getenv(REPLAY_SESSIONS)?.toIntOrNull() ?: MAX_SESSIONS)
        File("build/reports").mkdirs()
        File("build/reports/mood-replay.txt").writeText("plays ${plays.size}\nsongs ${songs.size}\n$score\n")
        println("mood replay: $score")
    }

    private fun play(song: Song, at: Long, by: StartedBy, how: PlayEnd, leftAtMs: Long) =
        LoggedPlay(song.ref, at, leftAtMs, leftAtMs >= song.durationMs / 2, PlayStart(by, SourceKind.PICKED, false, null), 180, PlayEnded(how, leftAtMs))

    /** Every play in the file at [file], opened read-only, as plays.db's own reading has them. */
    private fun readOnly(file: File): List<LoggedPlay> = SQLiteConfig().apply { setReadOnly(true) }.createConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
        connection.prepareStatement(PlaysSchema.ALL).use { statement ->
            statement.executeQuery().use { rows ->
                val row = JdbcPlayLog.ResultRow(rows)
                buildList { while (rows.next()) loggedPlayOf(row)?.let(::add) }
            }
        }
    }

    /** A song rebuilt from its path and its play's song key ("title|artist|album|length in 2 s"); the file's name without a key. */
    private fun songOfKey(path: String, key: String?): Song {
        val parts = key?.split('|')?.takeIf { it.size == 4 }
        return Song(
            ref = SongRef(path),
            title = parts?.get(0)?.takeIf(String::isNotEmpty) ?: path.substringAfterLast('/').substringBeforeLast('.'),
            artist = parts?.get(1)?.takeIf(String::isNotEmpty),
            album = parts?.get(2)?.takeIf(String::isNotEmpty),
            albumArtist = null,
            durationMs = (parts?.get(3)?.toLongOrNull() ?: 0) * SONG_KEY_LENGTH_STEP_MS,
            track = null,
            disc = null,
            year = null,
            genre = null,
            folder = path.substringBeforeLast('/') + "/",
            addedAt = null,
            modifiedAt = null,
            sizeBytes = 0,
            mimeType = null,
        )
    }

    private companion object {
        const val REPLAY_DB: String = "KJB_MOOD_REPLAY_DB"
        const val REPLAY_SESSIONS: String = "KJB_MOOD_REPLAY_SESSIONS"
        const val MAX_SESSIONS: Int = 100
    }
}

/** What a replay found: over [sessions], [keeps] songs kept and [skips] skipped early, scored as [auc] and [hitAt10]. */
internal data class ReplayScore(val sessions: Int, val keeps: Int, val skips: Int, val auc: Double, val hitAt10: Double)

/** The chance a score of [keeps] beats one of [skips], a tie half; 0.5 when either is empty. */
internal fun auc(keeps: List<Double>, skips: List<Double>): Double {
    if (keeps.isEmpty() || skips.isEmpty()) return 0.5
    val wins = keeps.sumOf { keep -> skips.sumOf { skip -> if (keep > skip) 1.0 else if (keep == skip) 0.5 else 0.0 } }
    return wins / (keeps.size * skips.size)
}

/** A play log's sessions start after this long without one. */
private const val SESSION_GAP_MS: Long = 30 * 60_000L

/**
 * [plays] (the oldest first) replayed through the session learner over [library], at most the last [maxSessions] sessions
 * of three plays or more: the taste as it stood at each session's start (built again once a day of plays has passed),
 * the session seeded by its first song, each later play scored before it is learned from.
 */
internal fun replay(plays: List<LoggedPlay>, library: Library, zone: ZoneId, maxSessions: Int = Int.MAX_VALUE): ReplayScore {
    val sessions = ArrayList<List<LoggedPlay>>()
    var current = ArrayList<LoggedPlay>()
    var endedAt = Long.MIN_VALUE
    plays.sortedBy { it.startedAt }.forEach { play ->
        if (play.startedAt - endedAt > SESSION_GAP_MS && current.isNotEmpty()) {
            sessions += current
            current = ArrayList()
        }
        current += play
        endedAt = maxOf(endedAt, play.startedAt + play.heardMs)
    }
    if (current.isNotEmpty()) sessions += current
    val kept = sessions.filter { session -> session.count { library.song(it.song.path) != null } >= MIN_SESSION_PLAYS }.takeLast(maxSessions)
    val keeps = ArrayList<Double>()
    val skips = ArrayList<Double>()
    var hits = 0
    var taste: Taste? = null
    kept.forEach { session ->
        val start = session.first().startedAt
        val built = taste?.takeIf { start - it.now < DAY_MS } ?: Taste.of(plays.filter { it.startedAt < start }, library, emptyMap(), start, zone).also { taste = it }
        val context = MoodContext(library, Likeness(library, built.follows, emptyMap(), built.similar), built, emptySet(), start, zone)
        val songs = session.mapNotNull { play -> library.song(play.song.path)?.let { it to play } }
        var learner = MoodSession.start(songs.first().first.path)
        songs.drop(1).forEach { (song, play) ->
            val heard = heardOf(play, song.durationMs) ?: return@forEach
            if (heard == Heard.KEPT || heard == Heard.REPLAYED || heard == Heard.EARLY_SKIP) {
                val ranked = moodScores(learner, context)
                val at = ranked.indexOfFirst { it.first.path == song.path }
                val score = ranked.getOrNull(at)?.second ?: 0.0
                if (heard == Heard.EARLY_SKIP) {
                    skips += score
                } else {
                    keeps += score
                    if (at in 0 until TOP) hits++
                }
            }
            learner = learner.after(MoodEvent.Played(song.path, heard, seekBack = seekedBack(play)))
        }
    }
    return ReplayScore(kept.size, keeps.size, skips.size, auc(keeps, skips), if (keeps.isEmpty()) 0.0 else hits.toDouble() / keeps.size)
}

private const val MIN_SESSION_PLAYS = 3
private const val TOP = 10
