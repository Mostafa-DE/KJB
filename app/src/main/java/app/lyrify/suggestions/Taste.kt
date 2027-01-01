package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.albumKey
import app.lyrify.lyrics.TrackNames
import app.lyrify.player.SourceKind
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.StartedBy
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

// The taste model: what each play says about its song, each song's score with its recency fading like a power law
// (ACT-R's base level: the sum over its plays of (time since)^-d, never zero), the artists, albums and genres rolled up
// from the songs, and the next-song table learned from the user's own sessions. Pure: built from the play log, the
// library and Favourites. Time of day is a soft hint learned from the user's own plays (each song's plays by part of the
// day, [SongTaste.byPart]; item 131, 2026-11-26, in place of 2026-11-22's "no part"): Keep this mood reads it.

/**
 * The starting weights (plan Q2.2, user 2026-11-22), in one place so the replay test can tune them: a song picked by hand
 * counts [picked] times one that came on in their own list, in order or shuffled; [heardShare] or more of it covered is
 * [heard], less is nothing; a Repeat one lap counts normally up to [lapsPerDay] plays of the song a day; a play from
 * before 3.1.1 (or an import's) that counted is a plain [heard]. A play a suggestion started counts
 * [suggested] of that, so suggestions never learn from their own picks. Where others chose, in a Camp or the Huddle, a play
 * says nothing of what the user likes, but for their tap on what a friend sent: [fromFriend]. A favourite adds
 * [favourite]; recency fades as (days since)^-[decay]. Keep this mood takes a skip after [lateSkipShare] for a late one.
 *
 * A song is loved, and comes back once it went quiet, by its heart, or by its plays' worth over all time ([SongTaste.love]):
 * [lovedFrom] or more, however many days it was heard on.
 *
 * A skip with less than [earlySkipMs] heard, and the song not heard through, never lowers its liking: it means "not now" (user, 2026-12-28).
 * The song rests [skipRestMs], twice as long for each further day it is skipped before it is heard, at most
 * [skipRestMostMs]; its skip days are forgotten together [skipsKeptMs] after the last one. [runSkips] or more in a row are a
 * search for a mood and say nothing against their songs, which rest [runRestMs]. The rests are first guesses.
 *
 * A song picked by hand after another ([follows]) counts half as much each [followHalfMs], and from [followMin] on it is
 * the first to come after it.
 *
 * How much an artist, an album or a genre is liked ([Taste.of]): its songs' plays, each at least [rollUpAgeMs] old there, so
 * one evening is no whole taste, put on a scale where [rollUpHalf], or [rollUpTopShare] of the most liked of its kind when
 * that is more, is half. One "you play a lot" has more than [aLotPlays] plays, of [aLotSongs] songs and on [aLotDays] days.
 * An artist is one of yours with [yoursShare] of the most liked one's plays there, and [yoursLeast] at least: more than one play.
 */
data class Weights(
    val picked: Double = 2.0,
    val heard: Double = 1.0,
    val heardShare: Double = 0.8,
    val lateSkipShare: Double = 0.7,
    val earlySkipMs: Long = 30_000,
    val suggested: Double = 0.25,
    val fromFriend: Double = 0.25,
    val lovedFrom: Double = 3.0,
    val favourite: Double = 1.5,
    val decay: Double = 0.5,
    val lapsPerDay: Int = 3,
    val skipRestMs: Long = 86_400_000L,
    val skipRestMostMs: Long = NOT_NOW_MS,
    val skipsKeptMs: Long = 60 * 86_400_000L,
    val runSkips: Int = 3,
    val runRestMs: Long = 86_400_000L,
    val followHalfMs: Long = 180 * 86_400_000L,
    val followMin: Double = 1.5,
    val rollUpAgeMs: Long = 7 * 86_400_000L,
    val rollUpHalf: Double = 3.0,
    val rollUpTopShare: Double = 0.25,
    val aLotPlays: Int = 3,
    val aLotSongs: Int = 2,
    val aLotDays: Int = 2,
    val yoursShare: Double = 0.3,
    val yoursLeast: Double = 2.0,
)

/**
 * What [play] of a song [durationMs] long says of the user's liking, under [weights]: plus for heard nearly to the end, by
 * who chose the song ([says]), else nothing, skipped or not.
 */
fun playValue(play: LoggedPlay, durationMs: Long, weights: Weights = Weights()): Double =
    if (heardThrough(play, durationMs, weights)) weights.heard * says(play, weights) else 0.0

/** Whether [play] was heard nearly to the end so far; one from before 3.1.1 and an import's when it counted. */
private fun heardThrough(play: LoggedPlay, durationMs: Long, weights: Weights): Boolean =
    if (play.imported || play.start == null) play.counted else shareHeard(play, durationMs) >= weights.heardShare

/** How much [play] can say of the user's liking by how it began, next to a song that came on in their own list. */
private fun says(play: LoggedPlay, weights: Weights): Double {
    val start = play.start
    return when {
        play.imported || start == null -> 1.0
        othersChose(play) -> if (start.by == StartedBy.PICKED && start.source == SourceKind.HUDDLE) weights.fromFriend else 0.0
        start.by == StartedBy.PICKED -> weights.picked
        start.by == StartedBy.SUGGESTED -> weights.suggested
        else -> 1.0
    }
}

/**
 * How much of a song [durationMs] long [play] heard, 0 to 1: the part it covered. For a play from before that was kept, how
 * far into the song it was left, or the time heard while it goes on.
 */
internal fun shareHeard(play: LoggedPlay, durationMs: Long): Double {
    val covered = play.coveredMs
    return when {
        covered != null && durationMs > 0 -> covered.toDouble() / durationMs
        play.end?.how == PlayEnd.FINISHED -> 1.0
        durationMs <= 0 -> 0.0
        else -> (play.end?.atMs ?: play.heardMs).toDouble() / durationMs
    }.coerceIn(0.0, 1.0)
}

/**
 * Whether [play] of a song [durationMs] long was an early skip under [weights]: Next or a jump with less than
 * [Weights.earlySkipMs] heard, a part heard again each time (for a play from before, where it was left). A short song heard
 * through ([heardToEnd]) is none.
 */
fun earlySkip(play: LoggedPlay, durationMs: Long, weights: Weights = Weights()): Boolean = play.start != null && skippedEarly(play, durationMs, weights)

/** [earlySkip], also for a play that does not tell how it began. */
internal fun skippedEarly(play: LoggedPlay, durationMs: Long, weights: Weights): Boolean {
    val end = play.end ?: return false
    return (end.how == PlayEnd.NEXT || end.how == PlayEnd.JUMP) && (if (play.coveredMs != null) play.heardMs else end.atMs) < weights.earlySkipMs && !heardToEnd(play, durationMs, weights)
}

/**
 * How [play] began, as suggestions weigh it: a song in a Camp's queue came on by itself, as the log keeps this user's own
 * taps there just as it keeps the others'.
 */
internal fun startedBy(play: LoggedPlay): StartedBy? = play.start?.let { if (it.by == StartedBy.PICKED && it.source == SourceKind.CAMP) StartedBy.AUTO else it.by }

/** Whether [play] was where others choose the songs, in a Camp or a Huddle queue. */
internal fun othersChose(play: LoggedPlay): Boolean = play.start?.source == SourceKind.CAMP || play.start?.source == SourceKind.HUDDLE

/** Whether [play] was heard to its end or nearly ([Weights.heardShare] of [durationMs]). */
fun heardToEnd(play: LoggedPlay, durationMs: Long, weights: Weights = Weights()): Boolean = play.end != null && shareHeard(play, durationMs) >= weights.heardShare

/** The day [at] (wall-clock millis) fell on where the play was ([offsetMinutes] from UTC), else in [zone]. */
fun dayOf(at: Long, offsetMinutes: Int?, zone: ZoneId): LocalDate = timeOf(at, offsetMinutes, zone).toLocalDate()

/** The time [at] (wall-clock millis) was where the play was ([offsetMinutes] from UTC), else in [zone]. */
private fun timeOf(at: Long, offsetMinutes: Int?, zone: ZoneId): ZonedDateTime =
    Instant.ofEpochMilli(at).atZone(offsetMinutes?.let { ZoneOffset.ofTotalSeconds(it * SECONDS_PER_MINUTE) } ?: zone)

private const val SECONDS_PER_MINUTE = 60

/**
 * One song as suggestions know it: its plays as times and values ([times], [values], the oldest first) for its score at
 * any time ([activation]), and the counts the reasons use.
 * - [counted]: its plays that counted (imports included); [tries] those of them until now that were no early skip and not where others chose; [picks] those picked by hand (not skipped at once);
 *   [heardFully] those heard to the end; [earlySkips] its early skips; [suggestedPlays] the plays a suggestion started;
 *   [ended] its plays that tell how they ended (3.1.1 on).
 * - [firstPlayedAt], [lastPlayedAt]: its first play of any kind and the last that was no early skip; [lastCountedAt] the
 *   last that counted; [quietFrom] when its quiet time began if it is loved: its last play, or a later early skip, but for one in a search, where others chose or dated after now.
 * - [love]: its values summed without fading: how much it was liked over all time; [loved]: whether it comes back once it
 *   went quiet ([Weights]).
 * - [picksByMonth]: its picks per month of the phone's calendar, for "You picked this 9 times in October"; [playsByMonth]
 *   its plays that counted, the same way, without those others chose, but for a friend's song tapped.
 * - [favouriteAt]: when it became a favourite (0 when the date is unknown); null when it is none.
 * - [restsUntil]: when its rest from early skips ends (wall-clock millis, long past without one; [Weights]).
 * - [byPart]: the plays of [playsByMonth] by part of the day where each was played ([partOfDay], [PARTS_OF_DAY] parts).
 * - [days]: the day of each of [times] where it was played (days since 1970).
 */
class SongTaste(
    val path: String,
    val times: LongArray,
    val values: DoubleArray,
    val counted: Int,
    val tries: Int,
    val picks: Int,
    val heardFully: Int,
    val earlySkips: Int,
    val suggestedPlays: Int,
    val ended: Int,
    val firstPlayedAt: Long?,
    val lastPlayedAt: Long?,
    val quietFrom: Long?,
    val lastCountedAt: Long?,
    val love: Double,
    val loved: Boolean,
    val picksByMonth: Map<YearMonth, Int>,
    val playsByMonth: Map<YearMonth, Int>,
    val lastSkipAt: Long?,
    val restsUntil: Long,
    val favouriteAt: Long?,
    val byPart: IntArray = IntArray(PARTS_OF_DAY),
    val days: LongArray = LongArray(times.size),
) {
    val favourite: Boolean get() = favouriteAt != null

    /** Its score at [at]: each play's value faded by (days since)^-decay, never to zero; plays after [at] left out. */
    fun activation(at: Long, decay: Double, youngestMs: Long = MIN_AGE_MS): Double {
        var sum = 0.0
        for (i in times.indices) {
            if (times[i] > at) break
            sum += values[i] * fade(at - times[i], decay, youngestMs)
        }
        return sum
    }
}

/**
 * How much a play [ageMs] old still weighs: its age in days (at least [youngestMs], so a play just now does not weigh
 * without bound) to the power -[decay]. The default 0.5 is a square root, several times quicker than pow on a phone, and the
 * replay test runs this millions of times.
 */
fun fade(ageMs: Long, decay: Double, youngestMs: Long = MIN_AGE_MS): Double {
    val days = max(ageMs, youngestMs).toDouble() / DAY_MS
    return if (decay == SQUARE_ROOT) 1 / sqrt(days) else days.pow(-decay)
}

private const val SQUARE_ROOT = 0.5

private const val MIN_AGE_MS: Long = 3_600_000
internal const val DAY_MS: Double = 86_400_000.0

/** A song picked after another: [path], and how strongly ([weight]: the days it was, the older ones less). */
data class Follow(val path: String, val weight: Double)

/** What a song's score is made of: its [plays] now, its [favourite] boost, and its boost from [looks] (opened, searched for). */
class Liking(val plays: Double, val favourite: Double, val looks: Double) {
    val all: Double = plays + favourite + looks
}

/**
 * Everything suggestions know about the user's taste at [now]: each song played ([songs], by its path in the library now),
 * each song's [score] (its activation now, its favourite boost and its interest boost), the artists, albums and genres
 * rolled up from the songs (0 to below 1, [artist], [album], [genre]; [Weights]), the next-song table ([follows]), friends' love, and the
 * songs played lately ([recentPaths], the last heard first: the last [RECENT_PLAYS] plays or the last day, whichever holds
 * more).
 */
class Taste(
    val now: Long,
    val weights: Weights,
    val songs: Map<String, SongTaste>,
    private val likings: Map<String, Liking>,
    private val artists: Map<String, Double>,
    private val albums: Map<String, Double>,
    private val genres: Map<String, Double>,
    val follows: Map<String, List<Follow>>,
    val friends: Map<String, FriendLove>,
    val recentPaths: Set<String>,
    /** Similar artists in the library to each liked artist, by the liked artist's name. */
    val similar: Map<String, List<SimilarArtist>>,
    /** The plays a suggestion started, the oldest first (Suggestions health). */
    val outcomes: List<Outcome> = emptyList(),
    /** The artists liked enough to be the user's own ([Weights.yoursShare]): what is like them may come for that. */
    val yours: Set<String> = emptySet(),
) {
    /** The song at [path]'s score now; 0 for a song never played and no favourite. */
    fun score(path: String): Double = likings[path]?.all ?: 0.0

    /** What [score] is made of. */
    fun liking(path: String): Liking? = likings[path]

    fun artist(name: String): Double = artists[name] ?: 0.0

    fun album(key: String): Double = albums[key] ?: 0.0

    fun genre(name: String): Double = genres[name] ?: 0.0

    /** The liked artists, the most liked first. */
    val likedArtists: List<Pair<String, Double>> by lazy { artists.entries.filter { it.value > 0 }.sortedByDescending { it.value }.map { it.key to it.value } }

    companion object {
        /**
         * The taste in [plays] (the play log, the oldest first) for [library]'s music, as of [now] in [zone]: each play
         * found again in the library (moved files keep their plays), books and podcasts left out. [favourites]: the
         * favourite songs' paths with the date each became one (0 unknown). [interactions], [friendPlays] and [similar]
         * add small, capped boosts.
         */
        @Suppress("LongParameterList")
        fun of(
            plays: List<LoggedPlay>,
            library: Library,
            favourites: Map<String, Long>,
            now: Long,
            zone: ZoneId,
            weights: Weights = Weights(),
            interactions: List<Interaction> = emptyList(),
            friendPlays: List<FriendPlay> = emptyList(),
            similar: Map<String, List<SimilarArtist>> = emptyMap(),
        ): Taste {
            val found = HashMap<String, Song?>()
            val songOf: (LoggedPlay) -> Song? = { play -> found.getOrPut(play.song.path) { library.resolver.find(play.song)?.takeIf { music(library, it) } } }
            val outcomes = ArrayList<Outcome>()
            val songs = songTastes(plays, songOf, favourites, library, now, zone, weights, outcomes)
            val interest = interest(interactions, library, now)
            val likings = HashMap<String, Liking>(songs.size)
            songs.values.forEach { taste ->
                likings[taste.path] = Liking(taste.activation(now, weights.decay), if (taste.favourite) weights.favourite else 0.0, interest.songs[taste.path] ?: 0.0)
            }
            // A song with no play but a favourite or an interest still says something.
            favourites.keys.forEach { path -> if (path !in likings && library.song(path)?.let { music(library, it) } == true) likings[path] = Liking(0.0, weights.favourite, 0.0) }
            interest.songs.forEach { (path, boost) -> likings.putIfAbsent(path, Liking(0.0, 0.0, boost)) }
            val artistRaw = HashMap<String, Double>()
            val albumRaw = HashMap<String, Double>()
            val genreRaw = HashMap<String, Double>()
            likings.forEach { (path, liking) ->
                val song = library.song(path) ?: return@forEach
                val liked = (songs[path]?.activation(now, weights.decay, weights.rollUpAgeMs) ?: 0.0) + liking.favourite + liking.looks
                library.artistsOf(song).forEach { artistRaw.merge(it.name, liked, Double::plus) }
                albumKey(song)?.let { albumRaw.merge(it, liked, Double::plus) }
                genreOf(song)?.let { genreRaw.merge(it, liked, Double::plus) }
            }
            interest.artists.forEach { (name, boost) -> artistRaw.merge(name, boost, Double::plus) }
            interest.albums.forEach { (key, boost) -> albumRaw.merge(key, boost, Double::plus) }
            val enough = max(weights.yoursLeast, (artistRaw.values.maxOrNull() ?: 0.0) * weights.yoursShare)
            return Taste(
                now = now,
                weights = weights,
                songs = songs,
                likings = likings,
                artists = scaled(artistRaw, weights),
                albums = scaled(albumRaw, weights),
                genres = scaled(genreRaw.filterKeys { genreNames(it).isNotEmpty() }, weights),
                follows = follows(plays, songOf, now, weights),
                friends = friendLove(friendPlays, library, now),
                recentPaths = lately(plays, songOf, now),
                similar = inLibrary(similar, library),
                outcomes = outcomes,
                yours = artistRaw.filterValues { it >= enough }.keys,
            )
        }

        /** The songs played lately, the last heard first: the last [RECENT_PLAYS] plays, or all of the last [RECENT_MS], whichever holds more. */
        private fun lately(plays: List<LoggedPlay>, songOf: (LoggedPlay) -> Song?, now: Long): Set<String> {
            val since = now - RECENT_MS
            val out = LinkedHashSet<String>()
            // A play after now was logged while the clock was ahead, and keeps no song out.
            val last = plays.indexOfLast { it.startedAt <= now }
            for (i in last downTo 0) {
                val play = plays[i]
                if (last - i >= RECENT_PLAYS && play.startedAt < since) break
                songOf(play)?.let { out += it.path }
            }
            return out
        }
    }
}

/** A suggested song does not come back within this many plays, unless its list would stay short without it ... */
const val RECENT_PLAYS: Int = 50

/** ... or this long, whichever is longer (user, 2026-11-22). */
const val RECENT_MS: Long = 24 * 3_600_000L

/** Whether [song] is music suggestions may use: in the library's music (not hidden, not a book) and no podcast. */
fun music(library: Library, song: Song): Boolean = library.shows(song) && library.bookOf(song.path) == null && !song.isPodcast && !song.isAudiobook

/** [song]'s genre as the library groups it: its tag trimmed; null without one. */
fun genreOf(song: Song): String? = song.genre?.trim()?.takeIf(String::isNotEmpty)

/** [raw] scaled to 0 to below 1 ([Weights.rollUpHalf]); those at or below 0 left out. */
private fun scaled(raw: Map<String, Double>, weights: Weights): Map<String, Double> {
    val half = max(weights.rollUpHalf, (raw.values.maxOrNull() ?: 0.0) * weights.rollUpTopShare)
    return raw.filterValues { it > 0 }.mapValues { it.value / (it.value + half) }
}

/** Whether the session of [play] is over at [at]: more than [SESSION_GAP_MS] since it was last heard. */
internal fun sessionOver(play: LoggedPlay, at: Long): Boolean = at - (play.startedAt + play.heardMs) > SESSION_GAP_MS

/**
 * Which of [plays] (the oldest first) are part of a run: [Weights.runSkips] or more early skips one after the other, whoever
 * chose the songs, in one session ([sessionOver]). Marked beforehand, as only a later play tells
 * whether an early skip began one.
 */
internal fun searching(plays: List<LoggedPlay>, songOf: (LoggedPlay) -> Song?, library: Library, weights: Weights): BooleanArray {
    val out = BooleanArray(plays.size)
    var run = 0
    for (i in plays.indices) {
        run = when {
            !earlySkip(plays[i], (songOf(plays[i]) ?: library.resolver.find(plays[i].song))?.durationMs ?: 0, weights) || othersChose(plays[i]) -> 0
            run > 0 && sessionOver(plays[i - 1], plays[i].startedAt) -> 1
            else -> run + 1
        }
        if (run >= weights.runSkips) out.fill(true, i + 1 - weights.runSkips, i + 1)
    }
    return out
}

/**
 * What this session's plays say of the moment: the [songs] kept in it that lead, the last kept first, as [leaders] with how
 * much each does; and whether the user is [searching], a run of early skips with nothing kept since.
 */
class Lead(val leaders: List<Leader>, val searching: Boolean) {
    val songs: List<Song> get() = leaders.map { it.song }
}

/**
 * The songs that lead at [now] after [plays] (the oldest first): kept since the last run of early skips, or still playing
 * for [LEADS_AFTER_MS]; one that only came on as a suggestion leads less. A long pause ([sessionOver]) or a song others chose ends the session. A play after now was
 * logged while the clock was ahead, and says nothing.
 */
fun leading(plays: List<LoggedPlay>, library: Library, now: Long, weights: Weights = Weights()): Lead {
    val kept = ArrayList<Leader>()
    var skips = 0
    var next = now
    val last = plays.indexOfLast { it.startedAt <= now }
    for (i in last downTo 0) {
        val play = plays[i]
        if (kept.size == LEAD_SONGS || othersChose(play) || sessionOver(play, next)) break
        next = play.startedAt
        val found = library.resolver.find(play.song)
        skips = if (earlySkip(play, found?.durationMs ?: 0, weights)) skips + 1 else 0
        if (skips >= weights.runSkips) return Lead(kept, searching = kept.isEmpty())
        val song = found?.takeIf { music(library, it) && kept.none { one -> one.song == it } } ?: continue
        val playing = i == last && play.start != null && play.end == null && play.heardMs >= LEADS_AFTER_MS
        if (playing || (heardOf(play, song.durationMs, weights)?.weight ?: 0.0) > 0) kept += Leader(song, if (play.start?.by == StartedBy.SUGGESTED) SUGGESTED_LEADS else 1.0)
    }
    return Lead(kept, searching = false)
}

/** At most this many songs lead, each half as much as the one kept after it. */
internal const val LEAD_SONGS = 4

/** First guess: a suggestion heard through leads this much of what a song the user chose does. */
private const val SUGGESTED_LEADS = 0.5

/**
 * Each song's [SongTaste] from [plays] (the oldest first), Repeat one laps past [Weights.lapsPerDay] a day counting
 * nothing; each play a suggestion started goes into [outcomes], with the bucket its song was in then.
 */
@Suppress("LongParameterList", "CyclomaticComplexMethod", "LongMethod")
private fun songTastes(
    plays: List<LoggedPlay>,
    songOf: (LoggedPlay) -> Song?,
    favourites: Map<String, Long>,
    library: Library,
    now: Long,
    zone: ZoneId,
    weights: Weights,
    outcomes: MutableList<Outcome>,
): Map<String, SongTaste> {
    class Builder(val path: String) {
        val times = ArrayList<Long>()
        val values = ArrayList<Double>()
        val days = ArrayList<Long>()
        var counted = 0
        var tries = 0
        var picks = 0
        var heardFully = 0
        var earlySkips = 0
        var suggested = 0
        var ended = 0
        var first: Long? = null
        var last: Long? = null
        var quietFrom: Long? = null
        var lastCounted: Long? = null
        var lastSkip: Long? = null
        var restedAt = 0L
        var restDay: LocalDate? = null
        var restDays = 0
        var searchedAt = 0L
        var love = 0.0
        val loved: Boolean get() = love >= weights.lovedFrom
        val byMonth = HashMap<YearMonth, Int>()
        val playedByMonth = HashMap<YearMonth, Int>()
        val byPart = IntArray(PARTS_OF_DAY)
        var day: LocalDate? = null
        var playsThatDay = 0

        /** The song was heard, or became a favourite: its skips until then are settled. */
        fun heard() {
            restedAt = 0
            restDay = null
            restDays = 0
            searchedAt = 0
        }
    }
    val builders = LinkedHashMap<String, Builder>()
    var before: LoggedPlay? = null
    var beforePath: String? = null
    val searching = searching(plays, songOf, library, weights)
    for ((i, play) in plays.withIndex()) {
        val song = songOf(play)
        if (song == null) {
            before = play
            beforePath = null
            continue
        }
        val b = builders.getOrPut(song.path) { Builder(song.path) }
        val day = dayOf(play.startedAt, play.zoneOffsetMinutes, zone)
        if (day != b.day) {
            b.day = day
            b.playsThatDay = 0
        }
        b.playsThatDay++
        val lap = beforePath == song.path && before?.end?.how == PlayEnd.FINISHED && play.start?.by == StartedBy.AUTO
        val through = heardThrough(play, song.durationMs, weights)
        val value = if (lap && b.playsThatDay > weights.lapsPerDay) 0.0 else playValue(play, song.durationMs, weights)
        b.times += play.startedAt
        b.values += value
        b.days += day.toEpochDay()
        if (play.start?.by == StartedBy.SUGGESTED) {
            val heart = favourites[song.path]?.let { it <= play.startedAt } == true
            outcomes += Outcome(play.startedAt, bucketAt(b.counted, b.last, b.quietFrom, play.startedAt, heart, liked = b.love > 0, b.loved))
        }
        b.love += value
        if (play.counted) {
            b.counted++
            b.lastCounted = play.startedAt
            if (says(play, weights) > 0) {
                b.playedByMonth.merge(YearMonth.from(day), 1, Int::plus)
                b.byPart[partOfDay(timeOf(play.startedAt, play.zoneOffsetMinutes, zone).hour)]++
            }
        }
        if (b.first == null) b.first = play.startedAt
        val skipped = earlySkip(play, song.durationMs, weights)
        if (!skipped) {
            b.last = play.startedAt
            b.quietFrom = play.startedAt
            if (play.counted && play.startedAt <= now && says(play, weights) > 0) b.tries++
        }
        when (startedBy(play)) {
            // A pick skipped at once was a mistap, not a choice.
            StartedBy.PICKED -> if (!skipped) {
                b.picks++
                b.byMonth.merge(YearMonth.from(day), 1, Int::plus)
            }
            StartedBy.SUGGESTED -> b.suggested++
            else -> Unit
        }
        if (play.end != null) b.ended++
        if (heardToEnd(play, song.durationMs, weights)) b.heardFully++
        if (skipped) {
            b.earlySkips++
            b.lastSkip = play.startedAt
        }
        when {
            through -> b.heard()
            // A skip after now was logged while the clock was ahead.
            !skipped || othersChose(play) || play.startedAt > now -> Unit
            searching[i] -> b.searchedAt = play.startedAt
            else -> {
                if (play.startedAt - b.restedAt >= weights.skipsKeptMs) b.restDays = 0
                b.restedAt = play.startedAt
                b.quietFrom = play.startedAt
                if (day != b.restDay) b.restDays++
                b.restDay = day
            }
        }
        before = play
        beforePath = song.path
    }
    val out = HashMap<String, SongTaste>(builders.size + favourites.size)
    builders.values.forEach { b ->
        val heart = favourites[b.path]
        if (heart != null && heart > max(b.restedAt, b.searchedAt)) b.heard()
        out[b.path] = SongTaste(
            b.path, b.times.toLongArray(), b.values.toDoubleArray(), b.counted, b.tries, b.picks, b.heardFully, b.earlySkips, b.suggested, b.ended, b.first, b.last, b.quietFrom, b.lastCounted,
            b.love, b.loved || heart != null, b.byMonth, b.playedByMonth, b.lastSkip,
            restsUntil = max(b.restedAt + min(weights.skipRestMs * 2.0.pow(b.restDays - 1), weights.skipRestMostMs.toDouble()).toLong(), b.searchedAt + weights.runRestMs),
            heart, b.byPart, b.days.toLongArray(),
        )
    }
    favourites.forEach { (path, at) ->
        if (path !in out && library.song(path)?.let { music(library, it) } == true) {
            out[path] = SongTaste(path, LongArray(0), DoubleArray(0), 0, 0, 0, 0, 0, 0, 0, null, null, null, null, 0.0, true, emptyMap(), emptyMap(), null, 0, at)
        }
    }
    return out
}

/**
 * The next-song table as of [now]: for each song the user kept, the songs they then picked by hand in the same session
 * (started within [SESSION_GAP_MS] of it) and did not skip early. What came on by itself says nothing: its list or chance
 * put it there. A day counts once, half as much each [Weights.followHalfMs]. The [FOLLOWS_KEPT] strongest per song.
 */
internal fun follows(plays: List<LoggedPlay>, songOf: (LoggedPlay) -> Song?, now: Long, weights: Weights): Map<String, List<Follow>> {
    class Picked(var day: LocalDate? = null, var weight: Double = 0.0)
    val table = HashMap<String, HashMap<String, Picked>>()
    var before: Song? = null
    var beforeAt = Long.MIN_VALUE
    for (play in plays) {
        val song = songOf(play)
        val previous = before
        if (song != null && previous != null && song.path != previous.path && play.startedAt - beforeAt <= SESSION_GAP_MS && startedBy(play) == StartedBy.PICKED && !earlySkip(play, song.durationMs, weights)) {
            val picked = table.getOrPut(previous.path) { HashMap() }.getOrPut(song.path) { Picked() }
            // A play that tells how it began also keeps how far the phone's clock was from UTC.
            val day = dayOf(play.startedAt, play.zoneOffsetMinutes, ZoneOffset.UTC)
            if (day != picked.day) picked.weight += 2.0.pow(-(now - play.startedAt).coerceAtLeast(0) / weights.followHalfMs.toDouble())
            picked.day = day
        }
        before = song?.takeIf { (heardOf(play, it.durationMs, weights)?.weight ?: 0.0) > 0 }
        beforeAt = play.startedAt + play.heardMs
    }
    return table.mapValues { (_, next) -> next.map { (path, picked) -> Follow(path, picked.weight) }.sortedByDescending { it.weight }.take(FOLLOWS_KEPT) }
}

/** A song comes after another in the same session when it starts within this long of the other's end. */
private const val SESSION_GAP_MS: Long = 30 * 60_000L
private const val FOLLOWS_KEPT = 10

/** What the interaction log adds: small boosts per song, artist and album, each capped. */
private class Interest(val songs: Map<String, Double>, val artists: Map<String, Double>, val albums: Map<String, Double>)

/** The interactions of the last [INTEREST_MS], each worth [INTEREST_EACH], at most [INTEREST_CAP] per song, artist or album. */
private fun interest(interactions: List<Interaction>, library: Library, now: Long): Interest {
    val songs = HashMap<String, Double>()
    val artists = HashMap<String, Double>()
    val albums = HashMap<String, Double>()
    interactions.filter { it.at in (now - INTEREST_MS)..now }.forEach { seen ->
        when (seen.kind) {
            InteractionKind.SEARCH_PICK, InteractionKind.SONG_OPENED, InteractionKind.LYRICS_OPENED ->
                seen.song?.let(library.resolver::find)?.takeIf { music(library, it) }?.let { songs.merge(it.path, INTEREST_EACH, Double::plus) }
            InteractionKind.ARTIST_OPENED -> seen.artist?.takeIf { library.artist(it) != null }?.let { artists.merge(it, INTEREST_EACH, Double::plus) }
            InteractionKind.ALBUM_OPENED -> seen.album?.takeIf { library.album(it) != null }?.let { albums.merge(it, INTEREST_EACH, Double::plus) }
        }
    }
    val capped = { map: Map<String, Double> -> map.mapValues { min(it.value, INTEREST_CAP) } }
    return Interest(capped(songs), capped(artists), capped(albums))
}

internal const val INTEREST_MS: Long = 90 * 86_400_000L
private const val INTEREST_EACH = 0.1
private const val INTEREST_CAP = 0.5

/** Friends' love of one of the user's songs: the friends who love it, and their plays of it this week. */
data class FriendLove(val friends: Int, val playsThisWeek: Int)

/**
 * Friends' plays matched to the library's music by title and artist ([TrackNames.normalize]) and, when both are known,
 * a length close enough ([friendSong]): a friend loves a song that is a favourite on their phone or that they played
 * [FRIEND_LOVES_AT] times or more in the last [FRIENDS_MS].
 */
private fun friendLove(plays: List<FriendPlay>, library: Library, now: Long): Map<String, FriendLove> {
    if (plays.isEmpty()) return emptyMap()
    val byName = HashMap<String, MutableList<Song>>()
    library.songs.forEach { song -> if (music(library, song)) byName.getOrPut(nameKey(song.title, song.artist)) { ArrayList() } += song }
    val perSong = HashMap<String, HashMap<String, Pair<Int, Boolean>>>()
    val week = HashMap<String, Int>()
    plays.filter { it.at in (now - FRIENDS_MS)..now }.forEach { play ->
        val song = friendSong(byName, play.title, play.artist, play.durationMs) ?: return@forEach
        perSong.getOrPut(song.path) { HashMap() }.merge(play.friend, 1 to play.favourite) { a, b -> (a.first + b.first) to (a.second || b.second) }
        if (play.at >= now - WEEK_MS) week.merge(song.path, 1, Int::plus)
    }
    return perSong.mapValues { (path, byFriend) ->
        FriendLove(byFriend.values.count { (count, favourite) -> favourite || count >= FRIEND_LOVES_AT }, week[path] ?: 0)
    }.filterValues { it.friends > 0 || it.playsThisWeek > 0 }
}

internal const val FRIENDS_MS: Long = 30 * 86_400_000L
private const val WEEK_MS: Long = 7 * 86_400_000L
private const val FRIEND_LOVES_AT = 3

/** [similar] with each list kept to the artists the library has, by the library's own name for them. */
private fun inLibrary(similar: Map<String, List<SimilarArtist>>, library: Library): Map<String, List<SimilarArtist>> {
    if (similar.isEmpty()) return emptyMap()
    val names = library.artists.associateBy { TrackNames.normalize(it.name) }
    return similar.mapValues { (_, list) -> list.mapNotNull { like -> names[TrackNames.normalize(like.name)]?.let { SimilarArtist(it.name, like.score) } }.distinctBy { it.name } }
        .filterValues { it.isNotEmpty() }
}

/** A play a suggestion started: at [at], of a song in [bucket] then. */
data class Outcome(val at: Long, val bucket: Bucket)
