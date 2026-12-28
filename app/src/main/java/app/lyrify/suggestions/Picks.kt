package app.lyrify.suggestions

import app.lyrify.library.Album
import app.lyrify.library.Artist
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.albumKey
import app.lyrify.settings.Adventure
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

// From the taste to the songs each surface suggests: the three buckets and their candidates, the mix and how it learns,
// the freshness rules (no song again within 50 songs or a day, no artist twice within 3 songs, at most 2 of one album in
// a row) with the freshest of several draws kept (Spotify's "Fewer Repeats"), and why each pick came. Pure.

/** Where a suggestion comes from: songs you love now, songs you loved that went quiet, songs new to you. */
enum class Bucket { FAMILIAR, REDISCOVER, DISCOVER }

/** A song played at most this often is new to you. */
private const val DISCOVER_MAX_PLAYS = 1

/** A song not played for this long has gone quiet. */
private const val QUIET_MS: Long = 60 * 86_400_000L

/** The bucket of a song with [counted] plays before [at], the last that was no early skip at [lastPlayedAt]. */
fun bucketAt(counted: Int, lastPlayedAt: Long?, at: Long): Bucket = when {
    counted <= DISCOVER_MAX_PLAYS -> Bucket.DISCOVER
    lastPlayedAt == null || at - lastPlayedAt >= QUIET_MS -> Bucket.REDISCOVER
    else -> Bucket.FAMILIAR
}

internal fun bucketOf(taste: Taste, path: String): Bucket = taste.songs[path].let { bucketAt(it?.counted ?: 0, it?.lastPlayedAt, taste.now) }

/**
 * Why a song is suggested, in plain words on screen (ui/SuggestionSheets.kt says them). Kept with the list or the queue it
 * was made for, so the names here are fixed; a song is its path, a month any moment in it.
 */
@Serializable
sealed interface Reason {
    /** "You picked this 9 times in October". */
    @Serializable @SerialName("picked")
    data class Picked(val times: Int, val month: Long) : Reason

    /** "You played this 9 times in October". */
    @Serializable @SerialName("played")
    data class Played(val times: Int, val month: Long) : Reason

    /** "Not played since March". */
    @Serializable @SerialName("quiet")
    data class NotSince(val lastPlayedAt: Long) : Reason

    /** "Often follows Copper Sky". */
    @Serializable @SerialName("follows")
    data class Follows(val song: String) : Reason

    /** "You played the two together" ([often]: "You often play the two together"). */
    @Serializable @SerialName("together")
    data class Together(val often: Boolean) : Reason

    /** "New from Kestrel, who you play a lot". */
    @Serializable @SerialName("new_from")
    data class NewFrom(val artist: String) : Reason

    /** "More from Kestrel, who you play a lot": a song played once. */
    @Serializable @SerialName("more_from")
    data class MoreFrom(val artist: String) : Reason

    /** "Like Kestrel" ([often]: "Like Kestrel, who you play a lot"): a similar artist's song. */
    @Serializable @SerialName("like_artist")
    data class LikeArtist(val artist: String, val often: Boolean) : Reason

    /** "Dream pop, which you play a lot". */
    @Serializable @SerialName("genre")
    data class LikedGenre(val genre: String) : Reason

    /** "More Mira Solen, like Copper Sky": an artist or a genre of the [song] that led; without one, "like your queue". */
    @Serializable @SerialName("queue")
    data class LikeQueue(val name: String, val song: String? = null) : Reason

    /** "2 friends love this". */
    @Serializable @SerialName("friends")
    data class Friends(val count: Int) : Reason

    /** "You hear it to the end every time". */
    @Serializable @SerialName("to_end")
    data object HeardToEnd : Reason

    /** "One of your favourites". */
    @Serializable @SerialName("favourite")
    data object Favourite : Reason

    /** "Same artist" ([sameAlbum]: "Same artist, same album"). */
    @Serializable @SerialName("same_artist")
    data class SameArtist(val sameAlbum: Boolean) : Reason

    /** "Indie folk" ([sameYears]: "Indie folk, from the same years"). */
    @Serializable @SerialName("same_genre")
    data class SameGenre(val genre: String, val sameYears: Boolean) : Reason

    /** "From the same years". */
    @Serializable @SerialName("same_years")
    data object SameYears : Reason
}

/** What gives a song its weight, the nearest to the moment first: of two that gave half each, the first is said. [OTHER] has no words. */
enum class Part { QUEUE_ARTIST, QUEUE_GENRE, TOGETHER, SAME_ARTIST, ARTIST, LIKE_ARTIST, GENRE, YEARS, FRIENDS, PLAYS, FAVOURITE, OTHER }

/**
 * A song's weight as it is worked out: [all] of it, what each [Part] gave, and what that part would say, put in words for
 * the few songs picked only. [otherwise]: what is said when no part stands out.
 */
class Weighed(private val otherwise: () -> Reason? = { null }) {
    private class Gave(val part: Part, val amount: Double, val words: ((ZoneId) -> Reason?)?, val before: Gave?)

    // Chained, and only the parts that gave something: a whole library is weighed for a few picks.
    private var last: Gave? = null

    var all: Double = 0.0
        private set

    /** What [part] gave. KJB itself reads only [all] and [reason]; by this the tests check that the parts add up to [all]. */
    operator fun get(part: Part): Double = given().filter { it.part == part }.sumOf { it.amount }

    /** Adds what [part] gave. Callers add a part with [words] once at most; nothing here checks it. */
    fun add(part: Part, amount: Double, words: ((ZoneId) -> Reason?)? = null): Weighed {
        all += amount
        if (amount > 0) last = Gave(part, amount, words, last)
        return this
    }

    private fun given(): Sequence<Gave> = generateSequence(last) { it.before }

    /** The real reason the song was picked: what gave [CLEARLY] of its weight, in words that are true; null when nothing stood out. */
    fun reason(zone: ZoneId): Reason? =
        given().filter { it.amount >= all * CLEARLY - ROUNDING }.sortedBy { it.part }.firstNotNullOfOrNull { it.words?.invoke(zone) } ?: otherwise()
}

/**
 * The share of a song's weight a part must have given to be said. A line says the real reason or there is none, and at half
 * it still tells most of why the song came; below it that isn't true any more.
 */
internal const val CLEARLY = 0.5

private const val ROUNDING = 1e-9

/** A suggested song, the bucket it came from, and why it came; null when nothing stood out. */
data class Pick(val song: Song, val bucket: Bucket, val reason: Reason?)

/** A candidate: [song] from [bucket], as it is [weighed] by now (more is likelier); [close] to the songs that lead ([likeQueue]). */
data class Scored(val song: Song, val weighed: Weighed, val bucket: Bucket, val close: Boolean = false) {
    val weight: Double = weighed.all
}

/** The candidates of each bucket, the heaviest first. */
class Pools(val familiar: List<Scored>, val rediscover: List<Scored>, val discover: List<Scored>) {
    fun of(bucket: Bucket): List<Scored> = when (bucket) {
        Bucket.FAMILIAR -> familiar
        Bucket.REDISCOVER -> rediscover
        Bucket.DISCOVER -> discover
    }
}

/** Whether the user's skips keep the song [taste] tells of out of suggestions at [at]: it rests, or is held out ([Weights]). */
internal fun heldBySkips(taste: SongTaste?, at: Long): Boolean = taste != null && (taste.heldOut || at < taste.restsUntil)

/** A song liked at least this much (or a favourite) is loved: a rediscovery once quiet, and never held out by skips. */
internal const val LOVED = 3.0

/** An artist or a genre liked at least this much (0 to 1) is one of yours. */
private const val LIKED = 0.3

/** Whether an artist or a genre with these [songs], liked this much ([liking]), is one "you play a lot": the most liked of a new phone may have one play. */
private fun aLot(liking: Double, songs: List<Song>?, taste: Taste): Boolean =
    liking >= LIKED && songs.orEmpty().sumOf { taste.songs[it.path]?.counted ?: 0 } >= MONTH_MIN

/** Every new song has this much weight, so a phone with no history still finds something. */
private const val DISCOVER_BASE = 0.05

/** Friends add at most this to a new song's weight (a liked artist adds up to 0.6): small, below your own taste. */
private const val FRIENDS_CAP = 0.15

/** Friends add at most this share to a song you play. */
private const val FRIENDS_SHARE_CAP = 0.1

/**
 * The candidates in [library]'s music for [taste], without the songs at [avoid] and those [heldBySkips]:
 * - familiar: played lately and liked, weighed by their score;
 * - rediscover: quiet for 60 days and loved before (or a favourite), weighed by how much;
 * - discover: never or once played, weighed by their artists', genre's and album's place in your taste, artists like
 *   the ones you play (similar artists), and friends' love (small, capped).
 */
fun pools(taste: Taste, library: Library, avoid: Set<String>): Pools {
    val familiar = ArrayList<Scored>()
    val rediscover = ArrayList<Scored>()
    val discover = ArrayList<Scored>()
    val likeness = similarLikeness(taste)
    library.songs.forEach { song ->
        if (song.path in avoid || !music(library, song) || heldBySkips(taste.songs[song.path], taste.now)) return@forEach
        val bucket = bucketOf(taste, song.path)
        val scored = Scored(song, weighed(song, bucket, taste, library, likeness) ?: return@forEach, bucket)
        when (bucket) {
            Bucket.FAMILIAR -> familiar += scored
            Bucket.REDISCOVER -> rediscover += scored
            Bucket.DISCOVER -> discover += scored
        }
    }
    val heaviest = compareByDescending<Scored> { it.weight }.thenBy { it.song.path }
    return Pools(familiar.sortedWith(heaviest), rediscover.sortedWith(heaviest), discover.sortedWith(heaviest))
}

/** [song]'s weight among [bucket]'s candidates ([pools]), part by part; null when it has no place there. */
private fun weighed(song: Song, bucket: Bucket, taste: Taste, library: Library, likeness: Map<String, Pair<String, Double>>): Weighed? {
    val mine = taste.songs[song.path]
    val friends = taste.friends[song.path]
    val own = when (bucket) {
        Bucket.FAMILIAR -> {
            val liking = taste.liking(song.path)?.takeIf { it.all > 0 } ?: return null
            Weighed().add(Part.PLAYS, liking.plays) { zone -> ownPlays(mine, taste.now, zone) }
                .add(Part.FAVOURITE, liking.favourite) { Reason.Favourite }
                .add(Part.OTHER, liking.looks)
        }
        // Its place is kept for a song gone quiet: that is why it comes, however it was loved.
        Bucket.REDISCOVER -> {
            if (mine == null || (mine.love < LOVED && !mine.favourite)) return null
            Weighed { mine.lastPlayedAt?.takeIf { taste.now - it >= QUIET_MS }?.let { Reason.NotSince(it) } }
                .add(Part.PLAYS, mine.love)
                .add(Part.FAVOURITE, if (mine.favourite) taste.weights.favourite else 0.0)
        }
        Bucket.DISCOVER -> {
            val artists = library.artistsOf(song)
            val artist = artists.maxByOrNull { taste.artist(it.name) }
            val liked = artist?.let { taste.artist(it.name) } ?: 0.0
            val genre = genreOf(song)
            val often = genre?.let(taste::genre) ?: 0.0
            val like = artists.mapNotNull { likeness[it.name] }.maxByOrNull { it.second }
            val loved = min(FRIENDS_CAP, FRIENDS_EACH * (friends?.friends ?: 0))
            return Weighed().add(Part.OTHER, DISCOVER_BASE)
                .add(Part.ARTIST, ARTIST_PART * liked) { artist?.takeIf { aLot(liked, it.songs, taste) }?.let { if ((mine?.counted ?: 0) == 0) Reason.NewFrom(it.name) else Reason.MoreFrom(it.name) } }
                .add(Part.GENRE, GENRE_PART * often) { genre?.takeIf { aLot(often, library.genre(it)?.songs, taste) }?.let { Reason.LikedGenre(it) } }
                .add(Part.OTHER, ALBUM_PART * (albumKey(song)?.let(taste::album) ?: 0.0))
                .add(Part.LIKE_ARTIST, SIMILAR_PART * (like?.second ?: 0.0)) { like?.let { Reason.LikeArtist(it.first, often = aLot(taste.artist(it.first), library.artist(it.first)?.songs, taste)) } }
                .add(Part.FRIENDS, loved) { friends?.let { Reason.Friends(it.friends) } }
                // Their plays of the week weigh a little and are never told.
                .add(Part.OTHER, min(FRIENDS_CAP - loved, FRIENDS_WEEK_EACH * (friends?.playsThisWeek ?: 0)))
        }
    }
    return own.add(Part.OTHER, own.all * min(FRIENDS_SHARE_CAP, FRIENDS_EACH * (friends?.friends ?: 0)))
}

/**
 * Why [song] would come by the taste now, for a list made in [bucket] by a KJB that did not keep its reasons (4.7.0); null
 * when nothing stands out.
 */
internal fun reasonNow(song: Song, bucket: Bucket, taste: Taste, library: Library, zone: ZoneId): Reason? =
    weighed(song, bucket, taste, library, similarLikeness(taste))?.reason(zone)

private const val FRIENDS_EACH = 0.05
private const val FRIENDS_WEEK_EACH = 0.02

private const val ARTIST_PART = 0.6
private const val GENRE_PART = 0.3
private const val ALBUM_PART = 0.1
private const val SIMILAR_PART = 0.5

/** For each artist like one you play: the liked artist it is most like, and how much (closeness times your liking). */
private fun similarLikeness(taste: Taste): Map<String, Pair<String, Double>> {
    val out = HashMap<String, Pair<String, Double>>()
    taste.similar.forEach { (liked, likes) ->
        val mine = taste.artist(liked)
        if (mine < LIKED) return@forEach
        likes.forEach { like ->
            val strength = like.score * mine
            if (strength > (out[like.name]?.second ?: 0.0) && taste.artist(like.name) < LIKED) out[like.name] = liked to strength
        }
    }
    return out
}

/**
 * The mix right now: the share of suggestions that are rediscoveries or new songs ([explore]), and of new songs among
 * those ([discover]). The rest are songs you love.
 */
data class Mix(val explore: Double, val discover: Double) {
    val familiarShare: Double get() = 1 - explore
    val rediscoverShare: Double get() = explore * (1 - discover)
    val discoverShare: Double get() = explore * discover

    /** Smart shuffle puts in about 1 suggestion in this many songs ("about 1 song in 3"). */
    val oneIn: Int get() = (1 / explore.coerceAtLeast(MIN_EXPLORE)).roundToInt().coerceIn(MIN_GAP, MAX_GAP)
}

/** Where the mix starts for [adventure]: about 1 suggestion in 3 a rediscovery or a new song for Mix (user, 2026-11-22). */
fun startOf(adventure: Adventure): Mix = when (adventure) {
    Adventure.FAMILIAR -> Mix(0.2, 0.35)
    Adventure.MIX -> Mix(1.0 / 3, 0.5)
    Adventure.DISCOVER -> Mix(0.5, 0.6)
}

/**
 * First guesses, in one place: how many of 20 Autoplay songs are close to the ones that lead (Smart shuffle takes the same
 * share), and how long a song plays before it leads.
 */
private val CLOSE_OF_20 = mapOf(Adventure.FAMILIAR to 18, Adventure.MIX to 15, Adventure.DISCOVER to 10)
internal const val LEADS_AFTER_MS: Long = 30_000

/** The share of close songs for [adventure]: its start, less what [mix] has moved toward rediscoveries and new songs. */
fun closeShare(adventure: Adventure, mix: Mix): Double = CLOSE_OF_20.getValue(adventure) / 20.0 - (mix.explore - startOf(adventure).explore)

/** Each outcome moves the mix this much: slowly. */
private const val MIX_STEP = 0.01

/** The mix moves at most this far from its start, the rediscover/new split [SPLIT_RANGE]. */
private const val MIX_RANGE = 0.15
private const val SPLIT_RANGE = 0.2

/** The mix learns from the last this many outcomes. */
private const val MIX_MEMORY = 200

/**
 * The mix now: [adventure]'s start, moved a step by each of the last [MIX_MEMORY] [outcomes] of rediscoveries and new
 * songs (a bandit, slow and bounded): heard to the end, toward more of that kind; skipped early, toward less. Familiar
 * picks and plays neither heard through nor skipped early do not move it.
 */
fun mixOf(adventure: Adventure, outcomes: List<Outcome>): Mix {
    val start = startOf(adventure)
    val exploreRange = max(MIN_EXPLORE, start.explore - MIX_RANGE)..min(MAX_EXPLORE, start.explore + MIX_RANGE)
    val splitRange = (start.discover - SPLIT_RANGE)..(start.discover + SPLIT_RANGE)
    var explore = start.explore
    var discover = start.discover
    outcomes.takeLast(MIX_MEMORY).forEach { outcome ->
        val good = outcome.good ?: return@forEach
        if (outcome.bucket == Bucket.FAMILIAR) return@forEach
        val step = if (good) MIX_STEP else -MIX_STEP
        explore = (explore + step).coerceIn(exploreRange)
        discover = (discover + if (outcome.bucket == Bucket.DISCOVER) step else -step).coerceIn(splitRange)
    }
    return Mix(explore, discover)
}

private const val MIN_EXPLORE = 0.1
private const val MAX_EXPLORE = 0.6

/** A month with at least this many picks (or plays) is worth saying, and an artist or a genre with this many plays. */
private const val MONTH_MIN = 3

/** The months a "this month" reason looks back over. */
private const val MONTHS_BACK = 3L

/** Heard to the end this share of its plays, at least [MONTH_MIN] times: "every time". */
private const val EVERY_TIME = 0.9

/** What a song's own plays say of it, the strongest first: [mine] as of [now]; null when none of it is true lately. */
private fun ownPlays(mine: SongTaste?, now: Long, zone: ZoneId): Reason? {
    if (mine == null) return null
    val since = YearMonth.from(Instant.ofEpochMilli(now).atZone(zone)).minusMonths(MONTHS_BACK - 1)
    fun best(byMonth: Map<YearMonth, Int>) = byMonth.filterKeys { it >= since }.maxWithOrNull(compareBy<Map.Entry<YearMonth, Int>> { it.value }.thenBy { it.key })
    fun Map.Entry<YearMonth, Int>.month() = key.atDay(MID_MONTH).atStartOfDay(zone).toInstant().toEpochMilli()
    val picked = best(mine.picksByMonth)
    val played = best(mine.playsByMonth)
    return when {
        picked != null && picked.value >= MONTH_MIN -> Reason.Picked(picked.value, picked.month())
        played != null && played.value >= MONTH_MIN -> Reason.Played(played.value, played.month())
        everyTime(mine.heardFully, mine.earlySkips, mine.ended) -> Reason.HeardToEnd
        else -> played?.let { Reason.Played(it.value, it.month()) }
    }
}

/** Whether a song with these plays ([SongTaste] has the same counts) is heard to the end every time. */
internal fun everyTime(heardFully: Int, earlySkips: Int, ended: Int): Boolean = heardFully >= MONTH_MIN && earlySkips == 0 && heardFully >= ended * EVERY_TIME

/** A month is kept as its middle, the same month wherever the phone travels. */
private const val MID_MONTH = 15

// Freshness

/** No artist again within this many songs. */
private const val ARTIST_GAP = 3

/** At most this many songs of one album in a row, unless the user started that album. */
private const val ALBUM_RUN = 2

/** Draws tried; the freshest kept. */
private const val TRIES = 8

/**
 * Whether [song] may come between [before] (the songs before it, the latest last) and [after] (the songs after it, when it
 * goes in among a queue's songs): no artist of it within [ARTIST_GAP] either side ([sameArtist]), and no more than
 * [ALBUM_RUN] songs of its album in a row with it, unless the user started that album.
 */
internal fun fits(song: Song, before: List<Song>, startedAlbum: String?, library: Library, after: List<Song> = emptyList()): Boolean {
    if ((before.takeLast(ARTIST_GAP) + after.take(ARTIST_GAP)).any { sameArtist(it, song, library) }) return false
    val album = albumKey(song) ?: return true
    return album == startedAlbum || before.takeLastWhile { albumKey(it) == album }.size + 1 + after.takeWhile { albumKey(it) == album }.size <= ALBUM_RUN
}

/** A weighted draw of up to [n] of [pool] without putting back (each kept with a key u^(1/w), the largest first). */
private fun draw(pool: List<Scored>, n: Int, random: Random): List<Scored> {
    if (n <= 0 || pool.isEmpty()) return emptyList()
    return pool.map { it to ln(random.nextDouble().coerceAtLeast(Double.MIN_VALUE)) / max(it.weight, MIN_WEIGHT) }
        .sortedByDescending { it.second }
        .take(n)
        .map { it.first }
}

private const val MIN_WEIGHT = 1e-6

/** How many of [count] songs each bucket gets under [mix]: rounded, the rest familiar. */
private fun shares(mix: Mix, count: Int): Map<Bucket, Int> {
    val rediscover = (count * mix.rediscoverShare).roundToInt()
    val discover = (count * mix.discoverShare).roundToInt()
    return mapOf(Bucket.FAMILIAR to count - rediscover - discover, Bucket.REDISCOVER to rediscover, Bucket.DISCOVER to discover)
}

/** Where Autoplay's songs come from: [CLOSE] to the ones that lead, or not close and loved, quiet or new. */
private enum class Place { LOVED, CLOSE, QUIET, NEW }

/** The candidates in these pools by [Place]. */
private fun Pools.places(): Map<Place, List<Scored>> {
    val (close, others) = Bucket.entries.flatMap(::of).partition { it.close }
    val kinds = others.groupBy { it.bucket }
    return mapOf(
        Place.LOVED to kinds[Bucket.FAMILIAR].orEmpty(),
        Place.CLOSE to close,
        Place.QUIET to kinds[Bucket.REDISCOVER].orEmpty(),
        Place.NEW to kinds[Bucket.DISCOVER].orEmpty(),
    )
}

/**
 * Up to [count] songs from [drawn] (per bucket or [Place], in their drawn order), as many of each as [wanted] says, the
 * kinds interleaved by share, each song fitting the freshness rules after [before] and the songs placed so far. Past what
 * is wanted, [reserve] comes first.
 */
@Suppress("LongParameterList")
private fun <K> arrange(drawn: Map<K, List<Scored>>, wanted: Map<K, Int>, before: List<Song>, startedAlbum: String?, library: Library, random: Random, reserve: K?): List<Scored> {
    val total = wanted.values.sum()
    val left = drawn.mapValues { it.value.toMutableList() }
    val taken = HashMap<K, Int>()
    val placed = ArrayList<Scored>()
    val songs = before.toMutableList()
    while (placed.size < total) {
        val step = placed.size + 1
        val order = left.keys.filter { left.getValue(it).isNotEmpty() }
            .sortedByDescending { (wanted[it] ?: 0).toDouble() * step / total - (taken[it] ?: 0) + random.nextDouble() * TIE }
            .sortedBy { if ((taken[it] ?: 0) < (wanted[it] ?: 0)) 0 else if (it == reserve) 1 else 2 }
        val (kind, next) = order.firstNotNullOfOrNull { kind -> left.getValue(kind).firstOrNull { fits(it.song, songs, startedAlbum, library) }?.let { kind to it } } ?: break
        left.getValue(kind).remove(next)
        taken.merge(kind, 1, Int::plus)
        placed += next
        songs += next.song
    }
    return placed
}

private const val TIE = 1e-3

/**
 * How stale [songs] are: each song played lately loses points, the more the earlier it comes and the more recently it
 * was played (Spotify's "Fewer Repeats"); a short list loses [SHORT] per missing song.
 */
private fun staleness(songs: List<Song>, taste: Taste, count: Int): Double =
    songs.withIndex().sumOf { (i, song) ->
        val last = taste.songs[song.path]?.lastPlayedAt ?: return@sumOf 0.0
        fade(taste.now - last, taste.weights.decay) / (1 + i)
    } + SHORT * (count - songs.size)

private const val SHORT = 100.0

/** The freshest of [TRIES] arrangements of [count] songs drawn from [pools] by [wanted]; with a [reserve], each kind is drawn to its end, so no few artists use it up. */
@Suppress("LongParameterList")
private fun <K> freshest(pools: Map<K, List<Scored>>, wanted: Map<K, Int>, count: Int, before: List<Song>, startedAlbum: String?, taste: Taste, library: Library, random: Random, reserve: K? = null): List<Scored> {
    var best: List<Scored> = emptyList()
    var bestScore = Double.MAX_VALUE
    repeat(TRIES) {
        val drawn = pools.mapValues { (kind, pool) -> draw(pool, if (reserve != null) pool.size else (wanted[kind] ?: 0) * 2 + EXTRA, random) }
        val arranged = arrange(drawn, wanted, before, startedAlbum, library, random, reserve)
        val score = staleness(arranged.map { it.song }, taste, count)
        if (score < bestScore) {
            best = arranged
            bestScore = score
        }
    }
    return best
}

/** Each draw takes this many more than wanted, so the rules have room. */
private const val EXTRA = 4

/** [wanted] with the shortfall of kinds whose pool is too small given to the others, in [pools]' order: the loved first. */
private fun <K> filled(wanted: Map<K, Int>, pools: Map<K, List<Scored>>): Map<K, Int> {
    val out = wanted.mapValues { (kind, n) -> min(n, pools.getValue(kind).size) }.toMutableMap()
    var missing = wanted.values.sum() - out.values.sum()
    for ((kind, pool) in pools) {
        val room = pool.size - out.getValue(kind)
        val add = min(room, missing)
        out[kind] = out.getValue(kind) + add
        missing -= add
    }
    return out
}

/**
 * For you: [count] songs for today, mostly loved, some rediscovered, a few new, kept fresh, each with why it came. When
 * every song left only rests from a skip, those come back, the longest rested first, so it is never empty for that.
 */
@Suppress("LongParameterList")
fun forYou(taste: Taste, library: Library, mix: Mix, avoid: Set<String>, random: Random, zone: ZoneId, count: Int = FOR_YOU_SONGS): List<Pick> {
    val pools = pools(taste, library, avoid).let { Bucket.entries.associateWith(it::of) }
    return freshest(pools, filled(shares(mix, count), pools), count, emptyList(), null, taste, library, random).map { it.pick(zone) }.ifEmpty {
        library.songs.filter { it.path !in avoid && music(library, it) && taste.songs[it.path]?.let { mine -> !mine.heldOut && taste.now < mine.restsUntil } == true }
            .sortedBy { taste.songs[it.path]?.lastSkipAt }
            .take(count)
            .map { Pick(it, bucketOf(taste, it.path), reason = null) }
    }
}

private fun Scored.pick(zone: ZoneId): Pick = Pick(song, bucket, weighed.reason(zone))

const val FOR_YOU_SONGS: Int = 20

/** The weekly mix's songs (KJB 4.2). */
const val WEEKLY_SONGS: Int = 30

/** The first weekly mix comes once this many plays counted before its day. */
const val WEEKLY_FIRST_PLAYS: Int = 20

/** A week with fewer plays than this is quiet: the next mix leans on the songs loved before. */
const val QUIET_WEEK_PLAYS: Int = 5

/**
 * Autoplay leans this much more toward a song by an artist of the songs that lead, and [LIKE_GENRE] toward one of their
 * genres, or of an album of theirs by other artists.
 */
private const val LIKE_ARTIST = 2.0
private const val LIKE_GENRE = 1.0

/** A song the picks stay close to, how much it leads, and the path a reason names; null when the queue leads. */
internal class Leader(val song: Song, val weight: Double, val said: String?)

/** Who leads: the songs of [lead] with an artist, album or genre, each half as much as the one before; else all of [queue]. */
internal fun leaders(lead: List<Song>, queue: List<Song>, library: Library): List<Leader> =
    lead.filter { library.artistsOf(it).isNotEmpty() || albumKey(it) != null || genreNames(it.genre).isNotEmpty() }
        .mapIndexed { i, song -> Leader(song, 1.0 / (1 shl i), song.path) }
        .ifEmpty { queue.map { Leader(it, 1.0, null) } }

/**
 * [library]'s candidates in [pools] weighed again by the songs that lead: more, and close, with an artist, an album or a
 * genre of theirs, by the strongest of [leaders] that has it.
 */
internal fun likeQueue(pools: Pools, library: Library, leaders: List<Leader>): Pools {
    // The strongest leader last: of each name toMap keeps the last.
    fun <K> by(keys: (Song) -> Iterable<K>) = leaders.asReversed().flatMap { leader -> keys(leader.song).map { it to leader } }.toMap()
    val artists = by { song -> library.artistsOf(song).map(Artist::name) }
    val albums = by { listOfNotNull(albumKey(it)) }
    val genres = by { genreNames(it.genre) }
    val names = HashMap<String?, Set<String>>()
    val like = { scored: Scored ->
        val (song, weighed) = scored
        val artist = library.artistsOf(song).filter { it.name in artists }.maxByOrNull { artists.getValue(it.name).weight }
        val album = albumKey(song)?.let(albums::get)
        val genre = names.getOrPut(song.genre) { genreNames(song.genre) }.mapNotNull(genres::get).maxByOrNull { it.weight }
        if (artist != null) {
            val leader = artists.getValue(artist.name)
            weighed.add(Part.QUEUE_ARTIST, scored.weight * LIKE_ARTIST * leader.weight) { Reason.LikeQueue(artist.name, leader.said) }
        } else if (album != null) {
            weighed.add(Part.OTHER, scored.weight * LIKE_GENRE * album.weight)
        }
        if (genre != null) {
            // Of two tags that share a genre, the one that names it alone.
            val said = listOf(song, genre.song).firstOrNull { genreNames(it.genre).size == 1 } ?: song
            weighed.add(Part.QUEUE_GENRE, scored.weight * LIKE_GENRE * genre.weight) { genreOf(said)?.let { Reason.LikeQueue(it, genre.said) } }
        }
        scored.copy(close = artist != null || album != null || genre != null)
    }
    return Pools(pools.familiar.map(like), pools.rediscover.map(like), pools.discover.map(like))
}

/** Autoplay looks at this many of the queue's last songs for what it is like. */
private const val QUEUE_TAIL = 20

/**
 * Autoplay: [count] songs to play after [queue], [close] of them close to the songs that [lead] (with none, to the queue's
 * last ones), the others quiet or new ones that are not. The first is a song that often follows the queue's last song, when
 * there is one and it fits, and takes a close one's place; loved songs fill in for what is missing. Each with why it came.
 */
@Suppress("LongParameterList")
fun autoplay(
    taste: Taste, library: Library, mix: Mix, queue: List<Song>, avoid: Set<String>, random: Random, zone: ZoneId, count: Int = AUTOPLAY_SONGS,
    lead: List<Song> = emptyList(), close: Double = closeShare(Adventure.MIX, mix),
): List<Pick> {
    val tail = queue.takeLast(QUEUE_TAIL)
    val last = queue.lastOrNull()
    val follow = last?.let { taste.follows[it.path] }.orEmpty()
        .firstOrNull { it.weight >= FOLLOW_MIN && it.path !in avoid }
        ?.let { library.song(it.path) }
        ?.takeIf { music(library, it) && !heldBySkips(taste.songs[it.path], taste.now) && fits(it, tail, null, library) }
    val pools = likeQueue(pools(taste, library, avoid + listOfNotNull(follow?.path)), library, leaders(lead, tail, library)).places()
    val first = if (follow != null && last != null) Pick(follow, bucketOf(taste, follow.path), Reason.Follows(last.path)) else null
    val rest = count - (if (first != null) 1 else 0)
    val others = (count * (1 - close)).roundToInt().coerceAtMost(rest)
    val new = (others * mix.discover).roundToInt()
    val wanted = mapOf(Place.LOVED to 0, Place.CLOSE to rest - others, Place.QUIET to others - new, Place.NEW to new)
    val before = tail + listOfNotNull(first?.song)
    return listOfNotNull(first) + freshest(pools, filled(wanted, pools), rest, before, null, taste, library, random, reserve = Place.LOVED).map { it.pick(zone) }
}

/** Autoplay's batch: this many songs once the queue's own end, the next batch only when its last song plays (user 2026-11-22). */
const val AUTOPLAY_SONGS: Int = 20

/** A song of the queue after the one playing, and whether a suggestion put it there. */
data class Upcoming(val song: Song, val suggested: Boolean)

/** A suggestion Smart shuffle puts right after [after] (a place in the songs after the one playing; -1: right after it). */
data class Insert(val after: Int, val pick: Pick)

/**
 * Smart shuffle: suggestions to put among [upcoming] (the queue's songs after [playing], in order), so about
 * [Mix.explore] of the next [SMART_WINDOW] songs are suggestions, never two in a row: one after every so many of the
 * queue's own songs, unless one already waits close ahead. Each is a rediscovery or a new song (a song that often
 * follows the one before it first), [close] of them close to the songs that [lead] (with none, to the queue's around),
 * fitting the freshness rules with the songs around it; [startedAlbum] is the album the user started, whose songs may run.
 */
@Suppress("LongParameterList", "CyclomaticComplexMethod")
fun smartInserts(
    taste: Taste, library: Library, mix: Mix, playing: Song?, upcoming: List<Upcoming>, avoid: Set<String>, random: Random, zone: ZoneId, startedAlbum: String? = null,
    lead: List<Song> = emptyList(), close: Double = closeShare(Adventure.MIX, mix),
): List<Insert> {
    val gap = mix.oneIn - 1
    val window = upcoming.take(SMART_WINDOW)
    val slots = ArrayList<Int>()
    var run = if (playing != null) 1 else 0
    window.forEachIndexed { i, item ->
        if (item.suggested) {
            run = 0
            return@forEachIndexed
        }
        run++
        // A suggestion waiting just past the window counts too: the window moves on a song at a time. And one goes only
        // between the queue's songs, never after its last: there Autoplay takes over, or the music ends as the user set.
        val waiting = upcoming.subList(i + 1, min(upcoming.size, i + 1 + gap)).any { it.suggested }
        if (run >= gap && !waiting && i < upcoming.lastIndex) {
            slots += i
            run = 0
        }
    }
    if (slots.isEmpty()) return emptyList()
    val around = listOfNotNull(playing) + window.filterNot { it.suggested }.map { it.song }
    val pools = likeQueue(pools(taste, library, avoid), library, leaders(lead, around, library))
    val rediscover = (slots.size * (1 - mix.discover)).roundToInt()
    val wanted = mapOf(Bucket.REDISCOVER to rediscover, Bucket.DISCOVER to slots.size - rediscover)
    fun drawn(close: Boolean) = wanted.mapValues { (bucket, n) -> draw(pools.of(bucket).filter { it.close == close }, n * 2 + EXTRA, random).toMutableList() }
    val near = drawn(close = true)
    val far = drawn(close = false)
    // Mostly one song is asked for at a time, so a part of a place is drawn, not rounded.
    var closeLeft = (slots.size * close + random.nextDouble()).toInt()
    val sequence = listOfNotNull(playing) + upcoming.map { it.song }
    val offset = if (playing != null) 1 else 0
    val used = HashSet<String>()
    val out = ArrayList<Insert>()
    val taken = HashMap<Bucket, Int>()
    for ((n, slot) in slots.withIndex()) {
        val prev = sequence[slot + offset]
        val before = buildList {
            addAll(sequence.subList(0, offset))
            for (i in 0..slot) {
                add(upcoming[i].song)
                out.filter { it.after == i }.forEach { add(it.pick.song) }
            }
        }
        val after = sequence.subList(slot + offset + 1, min(sequence.size, slot + offset + 1 + ARTIST_GAP))
        val fitsHere = { song: Song -> song.path !in used && fits(song, before, startedAlbum, library, after) }
        val follow = taste.follows[prev.path].orEmpty().firstOrNull { it.weight >= FOLLOW_MIN && it.path !in avoid }
            ?.let { library.song(it.path) }?.takeIf { music(library, it) && !heldBySkips(taste.songs[it.path], taste.now) && fitsHere(it) }
        val pick = if (follow != null) {
            closeLeft--
            Pick(follow, bucketOf(taste, follow.path), Reason.Follows(prev.path))
        } else {
            val order = listOf(Bucket.REDISCOVER, Bucket.DISCOVER).sortedByDescending { (wanted[it] ?: 0) - (taken[it] ?: 0) + random.nextDouble() * TIE }
            val from = if (random.nextInt(slots.size - n) < closeLeft) listOf(near, far) else listOf(far, near)
            val chosen = from.firstNotNullOfOrNull { drawn -> order.firstNotNullOfOrNull { bucket -> drawn.getValue(bucket).firstOrNull { fitsHere(it.song) } } } ?: continue
            (if (chosen.close) near else far).getValue(chosen.bucket).remove(chosen)
            if (chosen.close) closeLeft--
            chosen.pick(zone)
        }
        taken.merge(pick.bucket, 1, Int::plus)
        used += pick.song.path
        out += Insert(slot, pick)
    }
    return out
}

/** Whether [a] and [b] share an artist, by the names [library] reads their artist tags as: a split credit ("Kestrel, Mira Solen") names each. */
private fun sameArtist(a: Song, b: Song, library: Library): Boolean {
    val names = library.artistNames(a.artist).mapTo(HashSet()) { it.lowercase() }
    return library.artistNames(b.artist).any { it.lowercase() in names }
}

private const val MIN_GAP = 2
private const val MAX_GAP = 6

const val SMART_WINDOW: Int = 12

/** What More like this starts from. */
sealed interface Seed {
    data class OfSong(val song: Song) : Seed

    data class OfAlbum(val album: Album) : Seed

    data class OfArtist(val artist: Artist) : Seed
}

/** What More like this is built from: the chips on its page. */
enum class Basis { TOGETHER, ARTIST, GENRE, YEARS }

/** More like this: [picks], the [bases] that gave any (the chips to show, in order), and the seed's [genre]. */
data class MoreLike(val picks: List<Pick>, val bases: List<Basis>, val genre: String?)

/** Songs within this many years of the seed's are "from the same years". */
private const val SAME_YEARS = 3

private const val TOGETHER_PART = 3.0
private const val SAME_ARTIST_PART = 2.0
private const val SAME_ALBUM_PART = 0.5
private const val LIKE_ARTIST_PART = 2.0
private const val GENRE_ONLY_PART = 1.0
private const val YEARS_PART = 0.5
private const val FRIENDS_WEEK_PART = 0.3
private const val TASTE_PART = 0.1
private const val TASTE_CAP = 5.0

/** The songs that go with a seed as they are [weighed] (none of the songs left out), the [bases] any song has, and the seed's [genre]. */
internal class Alike(val weighed: List<Pair<Song, Weighed>>, val bases: List<Basis>, val genre: String?)

/**
 * Songs that go with [seed], from [bases] only, without the seed's songs, the songs at [avoid] and those [heldBySkips]:
 * songs played around the seed's (both ways in the next-song table), its artist's (or for an artist, the artists like
 * it), its genre's (other artists), its years'; songs you like weigh a little more, and friends' songs of the week a
 * little.
 */
@Suppress("CyclomaticComplexMethod", "LongMethod")
internal fun alike(taste: Taste, library: Library, seed: Seed, bases: Set<Basis>, avoid: Set<String>): Alike {
    val seeds = when (seed) {
        is Seed.OfSong -> listOf(seed.song)
        is Seed.OfAlbum -> seed.album.songs
        is Seed.OfArtist -> seed.artist.songs
    }
    val seedPaths = seeds.mapTo(HashSet()) { it.path }
    val seedArtists = seeds.flatMap { library.artistsOf(it).map(Artist::name) }.toSet()
    val seedAlbums = seeds.mapNotNull(::albumKey).toSet()
    val genre = seeds.mapNotNull(::genreOf).groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
    val years = seeds.mapNotNull { it.year }.let { if (it.isEmpty()) null else (it.min() - SAME_YEARS)..(it.max() + SAME_YEARS) }
    val likes = seedArtists.flatMap { name -> taste.similar[name].orEmpty().map { name to it } }
    // The next-song table both ways: after a seed song, and before one.
    val together = HashMap<String, Pair<Song, Double>>()
    seeds.forEach { s ->
        taste.follows[s.path].orEmpty().forEach { together.merge(it.path, s to it.weight) { a, b -> a.first to a.second + b.second } }
    }
    taste.follows.forEach { (from, next) ->
        next.forEach { follow -> if (follow.path in seedPaths) library.song(follow.path)?.let { s -> together.merge(from, s to follow.weight) { a, b -> a.first to a.second + b.second } } }
    }
    val available = LinkedHashSet<Basis>()
    val scored = ArrayList<Pair<Song, Weighed>>()
    library.songs.forEach { song ->
        if (song.path in seedPaths || !music(library, song) || heldBySkips(taste.songs[song.path], taste.now)) return@forEach
        val artistsHere = library.artistsOf(song).map(Artist::name)
        val withSeed = together[song.path]
        val sameArtist = seed !is Seed.OfArtist && artistsHere.any { it in seedArtists }
        val like = likes.filter { (_, similar) -> similar.name in artistsHere }.maxByOrNull { it.second.score }
        val sameGenre = genre != null && genreOf(song) == genre && artistsHere.none { it in seedArtists }
        val sameYears = years != null && song.year != null && song.year in years
        if (withSeed != null) available += Basis.TOGETHER
        if (sameArtist || like != null) available += Basis.ARTIST
        if (sameGenre) available += Basis.GENRE
        if (sameYears) available += Basis.YEARS
        if (song.path in avoid) return@forEach
        val weighed = Weighed()
        // Its genre and the seed's years are said in one line, so they count as one.
        val yearsToo = Basis.YEARS in bases && sameYears
        if (Basis.GENRE in bases && sameGenre) {
            weighed.add(Part.GENRE, GENRE_ONLY_PART + if (yearsToo) YEARS_PART else 0.0) { Reason.SameGenre(genre, yearsToo) }
        } else if (yearsToo) {
            weighed.add(Part.YEARS, YEARS_PART) { Reason.SameYears }
        }
        if (Basis.ARTIST in bases && like != null) {
            weighed.add(Part.LIKE_ARTIST, LIKE_ARTIST_PART * like.second.score) { Reason.LikeArtist(like.first, often = aLot(taste.artist(like.first), library.artist(like.first)?.songs, taste)) }
        }
        if (Basis.ARTIST in bases && sameArtist) {
            val sameAlbum = albumKey(song) in seedAlbums
            weighed.add(Part.SAME_ARTIST, SAME_ARTIST_PART + if (sameAlbum) SAME_ALBUM_PART else 0.0) { Reason.SameArtist(sameAlbum) }
        }
        if (Basis.TOGETHER in bases && withSeed != null) {
            val (other, weight) = withSeed
            weighed.add(Part.TOGETHER, TOGETHER_PART + weight) {
                if (taste.follows[other.path]?.any { it.path == song.path && it.weight >= FOLLOW_MIN } == true) Reason.Follows(other.path) else Reason.Together(often = weight >= FOLLOW_MIN)
            }
        }
        if (weighed.all <= 0) return@forEach
        if ((taste.friends[song.path]?.playsThisWeek ?: 0) > 0) weighed.add(Part.OTHER, FRIENDS_WEEK_PART)
        weighed.add(Part.OTHER, weighed.all * TASTE_PART * taste.score(song.path).coerceIn(0.0, TASTE_CAP))
        scored += song to weighed
    }
    return Alike(scored, Basis.entries.filter { it in available }, genre)
}

/** More like this for [seed]: the best [limit] of the songs [alike], each with why it came. */
@Suppress("LongParameterList")
fun moreLike(taste: Taste, library: Library, seed: Seed, bases: Set<Basis>, avoid: Set<String>, zone: ZoneId, limit: Int = MORE_LIKE_SONGS): MoreLike {
    val alike = alike(taste, library, seed, bases, avoid)
    val picks = alike.weighed.sortedWith(compareByDescending<Pair<Song, Weighed>> { it.second.all }.thenBy { it.first.path })
        .take(limit)
        .map { (song, weighed) -> Pick(song, bucketOf(taste, song.path), weighed.reason(zone)) }
    return MoreLike(picks, alike.bases, alike.genre)
}

const val MORE_LIKE_SONGS: Int = 30
