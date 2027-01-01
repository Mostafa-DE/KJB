package app.lyrify.suggestions

import app.lyrify.library.Album
import app.lyrify.library.Artist
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.albumKey
import app.lyrify.player.music
import app.lyrify.settings.Adventure
import app.lyrify.stats.Fact
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

// From the taste to the songs each surface suggests: the three buckets and their candidates, the mix,
// the freshness rules (no song again within 50 songs or a day, no artist twice within 3 songs, either sooner
// only where too few others are left, at most 2 of one album in a row while another fits) with the freshest of several draws kept
// (Spotify's "Fewer Repeats"), and why each pick came. Pure.

/** Where a suggestion comes from: songs you love now, songs you loved that went quiet, and the rest: new to you, or heard and not loved. */
enum class Bucket { FAMILIAR, REDISCOVER, DISCOVER }

/** A song whose plays counted at most this often is of the new ones' kind, unless it is loved. */
private const val DISCOVER_MAX_PLAYS = 1

/** A song not played for this long has gone quiet; a loved one waits as long after an early skip too ([SongTaste.quietFrom]). */
private const val QUIET_MS: Long = 60 * 86_400_000L

/**
 * The bucket of a song with [counted] plays before [at], the last that was no early skip at [lastPlayedAt], a favourite
 * ([heart]), [liked] or [loved] by then. Only a loved song or a favourite goes by [quietFrom]: a skip makes no other familiar.
 */
@Suppress("LongParameterList")
internal fun bucketAt(counted: Int, lastPlayedAt: Long?, quietFrom: Long?, at: Long, heart: Boolean, liked: Boolean, loved: Boolean): Bucket {
    val since = if (heart || loved) quietFrom else lastPlayedAt
    return when {
        counted <= DISCOVER_MAX_PLAYS && (heart || !loved) -> if (heart) Bucket.FAMILIAR else Bucket.DISCOVER
        since == null || at - since >= QUIET_MS -> if (heart || loved) Bucket.REDISCOVER else Bucket.DISCOVER
        else -> if (heart || liked) Bucket.FAMILIAR else Bucket.DISCOVER
    }
}

internal fun bucketOf(taste: Taste, path: String): Bucket = taste.songs[path].let {
    bucketAt(it?.counted ?: 0, it?.lastPlayedAt, it?.quietFrom, taste.now, it?.favourite == true, (taste.liking(path)?.plays ?: 0.0) > 0, it?.loved == true)
}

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

    /** "Often follows Copper Sky". No pick says it now; lists kept by an older KJB do. */
    @Serializable @SerialName("follows")
    data class Follows(val song: String) : Reason

    /** "You played the two together" ([often]: "You often play the two together"). No pick says it now either. */
    @Serializable @SerialName("together")
    data class Together(val often: Boolean) : Reason

    /** "New from Kestrel, who you play a lot": a song with no play of any kind. */
    @Serializable @SerialName("new_from")
    data class NewFrom(val artist: String) : Reason

    /** "More from Kestrel, who you play a lot": a song begun before, were it for a moment. */
    @Serializable @SerialName("more_from")
    data class MoreFrom(val artist: String) : Reason

    /** "Like Kestrel" ([often]: "Like Kestrel, who you play a lot"): a similar artist's song. */
    @Serializable @SerialName("like_artist")
    data class LikeArtist(val artist: String, val often: Boolean) : Reason

    /** "Dream pop, which you play a lot". */
    @Serializable @SerialName("genre")
    data class LikedGenre(val genre: String) : Reason

    /** "More Mira Solen, like Copper Sky" ([song] none: "like your queue"): what a close song said up to 4.7.0, still read from what it kept. */
    @Serializable @SerialName("queue")
    data class LikeQueue(val name: String, val song: String? = null) : Reason

    /** "Same artist as Copper Sky": the [song] that led. */
    @Serializable @SerialName("same_artist_as")
    data class SameArtistAs(val song: String) : Reason

    /** "Same genre as Copper Sky": the [song] that led. */
    @Serializable @SerialName("same_genre_as")
    data class SameGenreAs(val song: String) : Reason

    /** "Sounds like Copper Sky": the [song] that led, where their tags give nothing to say. */
    @Serializable @SerialName("sounds_like")
    data class SoundsLike(val song: String) : Reason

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
enum class Part { TOGETHER, SAME_ARTIST, ARTIST, LIKE_ARTIST, GENRE, YEARS, FRIENDS, PLAYS, FAVOURITE, OTHER }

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

/**
 * A suggested song, the bucket it came from, why it came (null when nothing stood out), and whether it was drawn as one
 * [close] to the songs that lead. For a queue also the paths of the songs that led its batch ([leaders], the strongest
 * first) and of the one it is close to ([led]; null when it is not, or came as the song that follows another). On a list's
 * page two may have a [fact] ([Suggestions.withFacts]).
 */
data class Pick(val song: Song, val bucket: Bucket, val reason: Reason?, val close: Boolean = false, val leaders: List<String> = emptyList(), val led: String? = null, val fact: Fact? = null)

/** A candidate: [song] from [bucket], as it is [weighed] by now (more is likelier), of which it [keeps] a share; close to the song that [led] it here, if any ([closest]). */
data class Scored(val song: Song, val weighed: Weighed, val bucket: Bucket, val led: Song? = null, val keeps: Double = 1.0) {
    val weight: Double = weighed.all * keeps
    val close: Boolean get() = led != null
}

/** The candidates of each bucket, the heaviest first. */
class Pools(val familiar: List<Scored>, val rediscover: List<Scored>, val discover: List<Scored>) {
    fun of(bucket: Bucket): List<Scored> = when (bucket) {
        Bucket.FAMILIAR -> familiar
        Bucket.REDISCOVER -> rediscover
        Bucket.DISCOVER -> discover
    }
}

/** Whether the user's skips keep the song [taste] tells of out of suggestions at [at]: it rests ([Weights]). */
internal fun heldBySkips(taste: SongTaste?, at: Long): Boolean = taste != null && at < taste.restsUntil

/** Whether an artist or a genre with these [songs] is one "you play a lot", by the plays that say the user likes them ([Weights.aLotPlays]). */
private fun aLot(songs: List<Song>?, taste: Taste): Boolean {
    val plays = songs.orEmpty().mapNotNull { taste.songs[it.path] }.map { mine -> mine.days.filterIndexed { i, _ -> mine.values[i] > 0 } }.filter { it.isNotEmpty() }
    return plays.sumOf { it.size } > taste.weights.aLotPlays && plays.size >= taste.weights.aLotSongs &&
        plays.asSequence().flatten().distinct().take(taste.weights.aLotDays).count() >= taste.weights.aLotDays
}

/** Every new song has this much weight, so a phone with no history still finds something. */
private const val DISCOVER_BASE = 0.05

/** Friends add at most this to a new song's weight (a liked artist adds up to 0.5): small, below your own taste. */
private const val FRIENDS_CAP = 0.15

/** Friends add at most this share to a song you play. */
private const val FRIENDS_SHARE_CAP = 0.1

/**
 * The candidates in [library]'s music for [taste], without the songs at [avoid] and those [heldBySkips]:
 * - familiar: played lately and liked, loved and skipped lately, or a favourite hardly played, weighed by their score;
 * - rediscover: quiet for 60 days and loved before, weighed by how much;
 * - discover: never or once played, weighed by their artists', genre's and album's place in your taste, artists like
 *   the ones you play (similar artists), and friends' love (small, capped).
 *
 * A song the user gave more tries ([SongTaste.tries]) that is neither of the first two is set aside: it comes only where
 * fewer than [count] others of these [kinds] are left, as many as are missing: their artists in turn, those the others are
 * by last, and of each the one on longest ago first. Those without an artist take turns as one more, until the artists' next
 * songs could no longer stand apart: then they come first, as they can stand between them. An artist's
 * songs count as others only as far as they can stand [ARTIST_GAP] apart in such a list. Opened or searched for lately and
 * not gone quiet, a song set aside has a small place among the familiar.
 */
fun pools(taste: Taste, library: Library, avoid: Set<String>, count: Int = FOR_YOU_SONGS, kinds: List<Bucket> = Bucket.entries): Pools {
    val familiar = ArrayList<Scored>()
    val rediscover = ArrayList<Scored>()
    val discover = ArrayList<Scored>()
    val spare = ArrayList<Scored>()
    val likeness = similarLikeness(taste)
    library.songs.forEach { song ->
        val mine = taste.songs[song.path]
        if (song.path in avoid || !music(library, song) || heldBySkips(mine, taste.now)) return@forEach
        val kind = bucketOf(taste, song.path)
        val aside = kind == Bucket.DISCOVER && (mine?.tries ?: 0) > DISCOVER_MAX_PLAYS
        val looked = aside && taste.score(song.path) > 0 && taste.now - (mine?.lastPlayedAt ?: 0) < QUIET_MS
        val bucket = if (looked && Bucket.FAMILIAR in kinds) Bucket.FAMILIAR else kind
        if (bucket !in kinds) return@forEach
        val scored = Scored(song, weighed(song, bucket, taste, library, likeness) ?: return@forEach, bucket)
        when (bucket) {
            Bucket.FAMILIAR -> familiar += scored
            Bucket.REDISCOVER -> rediscover += scored
            Bucket.DISCOVER -> (if (aside) spare else discover) += scored
        }
    }
    if (spare.isNotEmpty()) {
        val byArtist = HashMap<String, Int>()
        val most = mostApart(count)
        val others = standApart(familiar + rediscover + discover, most, library, byArtist)
        // By age alone it would be album by album, as their songs were on one after the other.
        val turns = spare.sortedBy { taste.songs.getValue(it.song.path).times.last() }.map { scored ->
            val artists = names(scored.song, library)
            // Those without an artist take turns as one artist's, but come before more by an artist than can stand apart.
            val turn = if (artists.isEmpty()) min(byArtist[""] ?: 0, most - 1) else artists.maxOf { byArtist[it] ?: 0 }
            (scored to turn).also { artists.ifEmpty { setOf("") }.forEach { byArtist.merge(it, 1, Int::plus) } }
        }
        discover += turns.sortedBy { it.second }.map { it.first }.take((count - others).coerceAtLeast(0))
    }
    val heaviest = compareByDescending<Scored> { it.weight }.thenBy { it.song.path }
    return Pools(familiar.sortedWith(heaviest), rediscover.sortedWith(heaviest), discover.sortedWith(heaviest))
}

/** How many songs of one artist can stand [ARTIST_GAP] apart in a list of [count]. */
private fun mostApart(count: Int): Int = (count + ARTIST_GAP) / (ARTIST_GAP + 1)

/** How many of [songs] count when an artist's do only up to [most]; [byArtist] gets how many of each did. */
private fun standApart(songs: List<Scored>, most: Int, library: Library, byArtist: HashMap<String, Int> = HashMap()): Int =
    // A song can name several artists, so those that name the fewest first, as in [leftOut].
    songs.map { names(it.song, library) }.sortedBy { it.size }.count { artists ->
        artists.none { (byArtist[it] ?: 0) >= most }.also { yes -> if (yes) artists.forEach { byArtist.merge(it, 1, Int::plus) } }
    }

/**
 * What a list of [count] songs leaves out: the songs at [out], and those just heard ([Taste.recentPaths]). When too few
 * others are left to fill it, as many just heard as are missing may come, the one heard longest ago first: none that rests
 * ([heldBySkips]), and in a list that goes on [after] a queue none of the last songs heard, as many as can stand between two
 * songs of one artist on this phone. The queue's last song counts as the newest of them: the log may not hold it yet.
 * The songs [pools] keeps for last count as others, so they come before the just heard.
 */
internal fun leftOut(taste: Taste, library: Library, out: Set<String>, count: Int, after: List<Song>? = null): Set<String> {
    val all = out + taste.recentPaths
    val missing = count - library.songs.asSequence().filter { it.path !in all && music(library, it) && !heldBySkips(taste.songs[it.path], taste.now) }.take(count).count()
    if (missing <= 0) return all
    val songs = library.songs.asSequence().filter { music(library, it) }
    // How many songs no two of which share an artist, one less: a song can name several, so those that name the fewest first.
    val taken = HashSet<String>()
    val apart = songs.map { names(it, library) }.sortedBy { it.size }.filter { its -> its.isNotEmpty() && its.none(taken::contains) && taken.addAll(its) }.take(ARTIST_GAP + 1).count() - 1
    val heard = (listOfNotNull(after?.lastOrNull()?.let { library.resolver.find(it.ref)?.path }) + taste.recentPaths).distinct()
    val back = heard.drop(if (after != null) apart.coerceAtLeast(0) else 0).filter { it !in out && !heldBySkips(taste.songs[it], taste.now) }
    return all - back.takeLast(missing).toSet()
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
            if (mine?.loved != true) return null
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
                .add(Part.ARTIST, ARTIST_PART * liked) { artist?.takeIf { aLot(it.songs, taste) }?.let { if (mine?.firstPlayedAt == null) Reason.NewFrom(it.name) else Reason.MoreFrom(it.name) } }
                .add(Part.GENRE, GENRE_PART * often) { genre?.takeIf { aLot(library.genre(it)?.songs, taste) }?.let { Reason.LikedGenre(it) } }
                .add(Part.OTHER, ALBUM_PART * (albumKey(song)?.let(taste::album) ?: 0.0))
                .add(Part.LIKE_ARTIST, SIMILAR_PART * (like?.second ?: 0.0)) { like?.let { Reason.LikeArtist(it.first, often = aLot(library.artist(it.first)?.songs, taste)) } }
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
        if (liked !in taste.yours) return@forEach
        likes.forEach { like ->
            val strength = like.score * taste.artist(liked)
            if (strength > (out[like.name]?.second ?: 0.0) && like.name !in taste.yours) out[like.name] = liked to strength
        }
    }
    return out
}

/**
 * The mix: the share of suggestions that are rediscoveries or new songs ([explore]), and of new songs among
 * those ([discover]). The rest are songs you love.
 */
data class Mix(val explore: Double, val discover: Double) {
    val familiarShare: Double get() = 1 - explore
    val rediscoverShare: Double get() = explore * (1 - discover)
    val discoverShare: Double get() = explore * discover

    /** Smart shuffle puts in about 1 suggestion in this many songs ("about 1 song in 3"). */
    val oneIn: Int get() = (1 / explore).roundToInt().coerceIn(MIN_GAP, MAX_GAP)
}

/** The mix [adventure] gives: about 1 suggestion in 3 a rediscovery or a new song for Mix (user, 2026-11-22). */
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

/** The share of close songs for [adventure]. */
fun closeShare(adventure: Adventure): Double = CLOSE_OF_20.getValue(adventure) / 20.0

/** A month with at least this many picks (or plays) is worth saying. */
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
internal const val ARTIST_GAP = 3

/** At most this many songs of one album in a row, unless the user started that album. */
private const val ALBUM_RUN = 2

/** For you and the weekly mix have at most this many songs of an artist among any [ARTIST_AMONG] in a row: first guesses. */
private const val ARTIST_MOST = 2
private const val ARTIST_AMONG = 20

/** Draws tried; the freshest kept. */
private const val TRIES = 8

/**
 * Whether [song] may come between [before] (the songs before it, the latest last) and [after] (the songs after it, when it
 * goes in among a queue's songs): no artist of it within [gap] either side ([sameArtist]), and no more than
 * [ALBUM_RUN] songs of its album in a row with it, unless the user started that album.
 */
internal fun fits(song: Song, before: List<Song>, startedAlbum: String?, library: Library, after: List<Song> = emptyList(), gap: Int = ARTIST_GAP): Boolean {
    if ((before.takeLast(gap) + after.take(gap)).any { sameArtist(it, song, library) }) return false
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

/** One of Autoplay's places: the kind of its song, and whether that is [close] to the ones that lead. */
private data class Place(val bucket: Bucket, val close: Boolean) {
    /** Where its song comes from: its own kind first, close or not as asked, else the other way, then the kinds next to it. */
    fun orElse(): List<Place> = Bucket.entries.sortedBy { abs(it.ordinal - bucket.ordinal) }.flatMap { listOf(Place(it, close), Place(it, !close)) }
}

/**
 * As many songs from [drawn] (per bucket or [Place], in their drawn order) as [wanted] says of each, the kinds
 * interleaved by share, each song fitting the freshness rules after [before] and the songs placed so far. A kind that has
 * none left is filled in for by the others, as [orElse] orders them for it when given. With [spread], no artist has more
 * than [ARTIST_MOST] of any [ARTIST_AMONG] songs in a row, as long as another song of the same kind is left: the setting's
 * kinds come before that limit. And where no song fits any more, an artist comes again sooner, as late as can be, rather
 * than leave the list short.
 */
@Suppress("LongParameterList")
private fun <K> arrange(drawn: Map<K, List<Scored>>, wanted: Map<K, Int>, before: List<Song>, startedAlbum: String?, library: Library, random: Random, orElse: ((K) -> List<K>)?, spread: Boolean): List<Scored> {
    val total = wanted.values.sum()
    val left = drawn.mapValues { it.value.toMutableList() }
    val taken = HashMap<K, Int>()
    val placed = ArrayList<Scored>()
    val songs = before.toMutableList()
    while (placed.size < total) {
        val step = placed.size + 1
        val due = (if (orElse != null) wanted.keys else left.keys.filter { left.getValue(it).isNotEmpty() })
            .sortedByDescending { (wanted[it] ?: 0).toDouble() * step / total - (taken[it] ?: 0) + random.nextDouble() * TIE }
            .sortedBy { if ((taken[it] ?: 0) < (wanted[it] ?: 0)) 0 else 1 }
        val order = orElse?.invoke(due.first()) ?: due
        val often = if (!spread) emptySet() else placed.takeLast(ARTIST_AMONG - 1).flatMap { names(it.song, library) }.groupingBy { it }.eachCount().filterValues { it >= ARTIST_MOST }.keys
        // Asked once for an artist and once for an album, not for each of the thousands of songs a few artists may have.
        val seldom = HashMap<String?, Boolean>()
        val (kind, next) = (ARTIST_GAP downTo 0).firstNotNullOfOrNull { gap ->
            val apart = HashMap<String?, Boolean>()
            val fitting = HashMap<Any, Boolean>()
            val fit = { (song): Scored ->
                apart.getOrPut(song.artist) { songs.takeLast(gap).none { sameArtist(it, song, library) } } &&
                    fitting.getOrPut(Triple(song.artist, song.albumArtist, song.album)) { fits(song, songs, startedAlbum, library, gap = gap) }
            }
            order.firstNotNullOfOrNull { kind ->
                val pool = left[kind].orEmpty()
                pool.firstOrNull(fit)?.let { first -> kind to (pool.firstOrNull { seldom.getOrPut(it.song.artist) { names(it.song, library).none(often::contains) } && fit(it) } ?: first) }
            }
        } ?: order.firstNotNullOfOrNull { kind -> left[kind]?.firstOrNull()?.let { kind to it } } ?: break
        left.getValue(kind).remove(next)
        taken.merge(if (orElse != null) due.first() else kind, 1, Int::plus)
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

/** The freshest of [TRIES] arrangements of [count] songs drawn from [pools] by [wanted], as [arrange] orders them; each kind is drawn to its end, so no few artists use it up. */
@Suppress("LongParameterList")
private fun <K> freshest(pools: Map<K, List<Scored>>, wanted: Map<K, Int>, count: Int, before: List<Song>, startedAlbum: String?, taste: Taste, library: Library, random: Random, orElse: ((K) -> List<K>)? = null, spread: Boolean = false, shares: Boolean = false): List<Scored> {
    var best: List<Scored> = emptyList()
    var bestScore = Double.MAX_VALUE
    repeat(TRIES) {
        val drawn = pools.mapValues { (_, pool) -> draw(pool, pool.size, random) }
        val arranged = arrange(drawn, wanted, before, startedAlbum, library, random, orElse, spread)
        val songs = arranged.map { it.song }
        // A song that came too soon counts as a missing one.
        val soon = songs.indices.count { !fits(songs[it], before + songs.take(it), startedAlbum, library) }
        // So does, with [shares], each place a kind has fewer than [wanted].
        val missed = if (!shares) 0 else wanted.entries.sumOf { (kind, n) -> max(0, n - arranged.count { it in pools.getValue(kind) }) }
        val score = staleness(songs, taste, count) + SHORT * (soon + missed)
        if (score < bestScore) {
            best = arranged
            bestScore = score
        }
    }
    return best
}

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

/** What a song keeps of its weight in For you and the weekly mix for each day it was [shown] and not played, and the least it keeps: first guesses. */
private const val SHOWN_KEEPS = 0.7
private const val SHOWN_LEAST = 0.5

/**
 * For you: [count] songs, mostly loved, some rediscovered, a few new, kept fresh, each with why it came; those [shown] on
 * so many days lately and not played, by their paths, are a little less likely, and artists are spread ([ARTIST_MOST]), but
 * not where some songs have no artist and hardly more can stand apart than there are places: those would go before an artist's
 * third song, and leave the rest of that artist's together at the end. There the draws are told apart by [mix] too.
 * When every song left only rests from a skip, those come back, the longest rested first, so it is never empty for that.
 */
@Suppress("LongParameterList")
fun forYou(taste: Taste, library: Library, mix: Mix, avoid: Set<String>, random: Random, zone: ZoneId, count: Int = FOR_YOU_SONGS, shown: Map<String, Int> = emptyMap()): List<Pick> {
    val pools = pools(taste, library, avoid, count).let { pools ->
        Bucket.entries.associateWith { bucket -> pools.of(bucket).map { scored -> shown[scored.song.path]?.let { scored.copy(keeps = max(SHOWN_LEAST, SHOWN_KEEPS.pow(it))) } ?: scored } }
    }
    val spread = pools.values.none { pool -> pool.any { names(it.song, library).isEmpty() } } || standApart(pools.values.flatten(), mostApart(count), library) > count + ARTIST_GAP
    return freshest(pools, filled(shares(mix, count), pools), count, emptyList(), null, taste, library, random, spread = spread, shares = !spread).map { it.pick(zone) }.ifEmpty {
        library.songs.filter { it.path !in avoid && music(library, it) && heldBySkips(taste.songs[it.path], taste.now) }
            .sortedBy { taste.songs[it.path]?.lastSkipAt }
            .take(count)
            .map { Pick(it, bucketOf(taste, it.path), reason = null) }
    }
}

private fun Scored.pick(zone: ZoneId): Pick = Pick(song, bucket, weighed.reason(zone), close, led = led?.path)

const val FOR_YOU_SONGS: Int = 20

/** The weekly mix's songs (KJB 4.2). */
const val WEEKLY_SONGS: Int = 30

/** The first weekly mix comes once this many plays counted before its day. */
const val WEEKLY_FIRST_PLAYS: Int = 20

/** A week with fewer plays than this is quiet: the next mix leans on the songs loved before. */
const val QUIET_WEEK_PLAYS: Int = 5

/** A song the picks stay close to, and how much it leads. */
class Leader(val song: Song, val weight: Double = 1.0)

/** Who leads: the songs of [lead] with an artist, album or genre, else the last ones of [queue], the last first, no podcast or book, as [library] has them now; each half as much as the one before. */
internal fun leaders(lead: List<Leader>, queue: List<Song>, library: Library): List<Leader> =
    lead.filter { library.artistsOf(it.song).isNotEmpty() || albumKey(it.song) != null || genreNames(it.song.genre).isNotEmpty() }
        // A song hidden, moved or gone leads.
        .ifEmpty { queue.asReversed().filter { song -> library.resolver.find(song.ref)?.let { music(it) && library.bookOf(it.path) == null } != false }.distinctBy { it.path }.take(LEAD_SONGS).map { Leader(library.resolver.find(it.ref) ?: it) } }
        .mapIndexed { i, leader -> Leader(leader.song, leader.weight / (1 shl i)) }

/** First guesses: of each kind this share of the songs, at least [CLOSE_LEAST], may be close to the ones that lead. */
private const val CLOSE_PART = 0.1
private const val CLOSE_LEAST = 15.0

/** What sound adds to a leader's close songs weighs at most this share of those that took a place and the analysis has heard. */
private const val SOUND_PART = 0.2

/**
 * [pools] with the songs close to [leaders]: of each kind the nearest of those [Likeness.close] calls close, as many as
 * [CLOSE_PART] of the whole kind, shared out by how much each song leads; what one leaves goes to the next, and what the
 * last one leaves to the first. An artist's songs past the [ARTIST_PLACES]th take no place, so they keep none from
 * the others, and are close all the same.
 * Such a song is the likelier the more it is like the one that led it (of several that bring it the one it is most like), and says what
 * it has in common with that one. What is close by its [sounds] comes on top of these, below that floor too, the nearest first
 * and as far as [SOUND_PART] goes: here it takes no place from them, though a list has only so many places for close songs of either.
 */
internal fun closest(pools: Pools, likeness: Likeness, leaders: List<Leader>, random: Random, sounds: CloseBySound? = null): Pools {
    val all = leaders.sumOf { it.weight }
    fun near(kind: List<Scored>): List<Scored> {
        // Of songs as like it as each other any may be among the nearest.
        val songs = kind.map { it.song }.shuffled(random)
        val places = max(kind.size * CLOSE_PART, CLOSE_LEAST)
        val best = HashMap<String, Pair<Song, Double>>()
        val byArtist = HashMap<String, Int>()
        val placed = HashSet<String>()
        (leaders.map { it.song to (places * it.weight / all).roundToInt().coerceAtLeast(1) } + leaders.map { it.song to 0 }).fold(0) { spare, (leader, own) ->
            var left = own + spare
            if (left == 0) return@fold 0
            val sim = likeness.from(leader)
            for ((song, alike) in songs.map { it to sim(it) }.sortedByDescending { it.second }) {
                if (left == 0) break
                if (song.path == leader.path) continue
                val before = best[song.path]
                if (alike <= (before?.second ?: 0.0) || !likeness.close(leader, song)) continue
                best[song.path] = leader to alike
                // One a leader before it brought takes no place of its own.
                if (before != null) continue
                val artists = likeness.artists(song)
                if (artists.none { (byArtist[it] ?: 0) >= ARTIST_PLACES }) {
                    left--
                    placed += song.path
                }
                artists.forEach { byArtist.merge(it, 1, Int::plus) }
            }
            left
        }
        if (sounds != null) {
            val scored = kind.associateBy { it.song.path }
            val byTags = best.toMap()
            for (leader in leaders.map { it.song }) {
                var left = SOUND_PART * byTags.entries.sumOf { (path, by) -> if (by.first == leader && path in placed && path in sounds.points) scored.getValue(path).weight * by.second else 0.0 }
                if (left <= 0) continue
                val sim = likeness.from(leader)
                for ((path, near) in sounds.to(leader)) {
                    val one = scored[path] ?: continue
                    val before = best[path]
                    val alike = sim(one.song).let { max(it, near + METADATA * it) }
                    val more = one.weight * (alike - (before?.second ?: 0.0))
                    if (more <= 0 || more > left) continue
                    left -= more
                    // One close by its tags stays with the song it goes with by them.
                    best[path] = (byTags[path]?.first ?: leader) to alike
                }
            }
        }
        return kind.map { scored ->
            val (led, alike) = best[scored.song.path] ?: return@map scored
            scored.copy(weighed = Weighed { closeBy(led, scored.song, likeness, sounds) }.add(Part.OTHER, scored.weight * alike), led = led)
        }
    }
    return Pools(near(pools.familiar), near(pools.rediscover), near(pools.discover))
}

/** Why [song] is close to [led]: what they have in common where their tags make it close, else that it sounds like it; null when neither can be said. */
internal fun closeBy(led: Song, song: Song, likeness: Likeness, sounds: CloseBySound?): Reason? =
    (if (likeness.close(led, song)) inCommon(led, song, likeness) else null)
        ?: if (sounds != null && song.path in sounds.to(led)) Reason.SoundsLike(led.path) else null

/** What [song] has in common with [led] that can be said. */
internal fun inCommon(led: Song, song: Song, likeness: Likeness): Reason? = when {
    likeness.sameArtist(led, song) -> Reason.SameArtistAs(led.path)
    likeness.genre(led, song) == 1.0 -> Reason.SameGenreAs(led.path)
    else -> null
}

/** Autoplay's songs keep their distance to the artists and albums of this many of the queue's last songs; of these only the last [LEAD_SONGS] can lead. */
private const val QUEUE_TAIL = 20

/**
 * Autoplay: [count] songs to play after [queue], loved, quiet and new ones as [mix] shares them out, [close] of them, of
 * whatever kind, close by [likeness] or their [sounds] to the songs that [lead] (with none, to the queue's last ones but
 * for a podcast or a book). The first is a song the user picked after the queue's last song on enough days, the strongest that
 * fits, and takes a close one's place. Each with why it came, but for that first one.
 */
@Suppress("LongParameterList")
fun autoplay(
    taste: Taste, library: Library, mix: Mix, queue: List<Song>, avoid: Set<String>, random: Random, zone: ZoneId, count: Int = AUTOPLAY_SONGS,
    lead: List<Leader> = emptyList(), close: Double = closeShare(Adventure.MIX), likeness: Likeness = Likeness(library, taste.follows, emptyMap(), taste.similar), sounds: CloseBySound? = null,
): List<Pick> {
    val tail = queue.takeLast(QUEUE_TAIL)
    val last = queue.lastOrNull()
    val follow = last?.let { taste.follows[it.path] }.orEmpty()
        .filter { it.weight >= taste.weights.followMin && it.path !in avoid }
        .mapNotNull { library.song(it.path) }
        .firstOrNull { music(library, it) && !heldBySkips(taste.songs[it.path], taste.now) && fits(it, tail, null, library) }
    val leaders = leaders(lead, tail, library)
    val first = follow?.let { Pick(it, bucketOf(taste, it.path), reason = null, close = true) }
    val rest = count - (if (first != null) 1 else 0)
    val pools = closest(pools(taste, library, avoid + listOfNotNull(follow?.path) + leaders.map { it.song.path }.filter { it !in taste.recentPaths }, rest), likeness, leaders, random, sounds)
    val kinds = shares(mix, count).flatMap { (bucket, n) -> List(n) { bucket } }.let { if (first == null) it else (it - first.bucket).takeLast(rest) }
    // Which places are close is drawn over all the kinds together, a part of a place too, so the close ones are as many as set.
    val near = (count * close + random.nextDouble()).toInt() - (count - rest)
    val wanted = kinds.shuffled(random).mapIndexed { i, bucket -> Place(bucket, close = i < near) }.groupingBy { it }.eachCount()
    val before = tail + listOfNotNull(first?.song)
    val places = Bucket.entries.flatMap(pools::of).groupBy { Place(it.bucket, it.close) }
    val picks = listOfNotNull(first) + freshest(places, wanted, rest, before, null, taste, library, random, Place::orElse).map { it.pick(zone) }
    return picks.map { pick -> pick.copy(leaders = leaders.map { it.song.path }) }
}

/** Autoplay's batch: this many songs once the queue's own end, the next batch only when its last song plays (user 2026-11-22). */
const val AUTOPLAY_SONGS: Int = 20

/** An artist's songs that take a place among the close ones: as many as [ARTIST_GAP] lets into one of Autoplay's batches. */
private const val ARTIST_PLACES = AUTOPLAY_SONGS / (ARTIST_GAP + 1)

/** A song of the queue after the one playing, and whether a suggestion put it there. */
data class Upcoming(val song: Song, val suggested: Boolean)

/** A suggestion Smart shuffle puts right after [after] (a place in the songs after the one playing; -1: right after it). */
data class Insert(val after: Int, val pick: Pick)

/** After which of [upcoming] Smart shuffle has a place to fill now ([smartInserts]). */
internal fun slots(mix: Mix, playing: Song?, upcoming: List<Upcoming>): List<Int> {
    val gap = mix.oneIn - 1
    val slots = ArrayList<Int>()
    var run = if (playing != null) 1 else 0
    upcoming.take(SMART_WINDOW).forEachIndexed { i, item ->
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
    return slots
}

/**
 * Smart shuffle: suggestions to put among [upcoming] (the queue's songs after [playing], in order), so about
 * [Mix.explore] of the next [SMART_WINDOW] songs are suggestions, never two in a row: one after every so many of the
 * queue's own songs, unless one already waits close ahead. Each is a rediscovery or a new song (a song the user
 * picked after the one before it first), as [mix] splits the two, [close] of them close by [likeness] or their [sounds] to the songs that
 * [lead] (with none, to the one playing and the next ones), fitting the freshness rules with the songs around it; [startedAlbum] is the
 * album the user started, whose songs may run.
 */
@Suppress("LongParameterList", "CyclomaticComplexMethod")
fun smartInserts(
    taste: Taste, library: Library, mix: Mix, playing: Song?, upcoming: List<Upcoming>, avoid: Set<String>, random: Random, zone: ZoneId, startedAlbum: String? = null,
    lead: List<Leader> = emptyList(), close: Double = closeShare(Adventure.MIX), likeness: Likeness = Likeness(library, taste.follows, emptyMap(), taste.similar), sounds: CloseBySound? = null,
): List<Insert> {
    val slots = slots(mix, playing, upcoming)
    if (slots.isEmpty()) return emptyList()
    val around = listOfNotNull(playing) + upcoming.take(SMART_WINDOW).filterNot { it.suggested }.map { it.song }
    // The song playing leads most, then the nearest to come: the other way round, as [leaders] takes the last ones first.
    val leaders = leaders(lead, around.asReversed(), library)
    // None of the loved ones comes from here. Mostly one place is asked for at a time, so there is a window's choice for it.
    val pools = closest(pools(taste, library, avoid + leaders.map { it.song.path }, SMART_WINDOW, listOf(Bucket.REDISCOVER, Bucket.DISCOVER)), likeness, leaders, random, sounds)
    val drawn = (pools.rediscover + pools.discover).groupBy { Place(it.bucket, it.close) }.mapValues { (_, songs) -> draw(songs, songs.size, random).toMutableList() }
    // Mostly one song is asked for at a time, so a part of a place is drawn, not rounded.
    var closeLeft = (slots.size * close + random.nextDouble()).toInt()
    var quietLeft = (slots.size * (1 - mix.discover) + random.nextDouble()).toInt()
    val sequence = listOfNotNull(playing) + upcoming.map { it.song }
    val offset = if (playing != null) 1 else 0
    val used = HashSet<String>()
    val out = ArrayList<Insert>()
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
        val follow = taste.follows[prev.path].orEmpty().filter { it.weight >= taste.weights.followMin && it.path !in avoid }
            .mapNotNull { library.song(it.path) }.firstOrNull { music(library, it) && !heldBySkips(taste.songs[it.path], taste.now) && fitsHere(it) }
        val pick = if (follow != null) {
            closeLeft--
            Pick(follow, bucketOf(taste, follow.path), reason = null, close = true)
        } else {
            val place = Place(if (random.nextInt(slots.size - n) < quietLeft) Bucket.REDISCOVER else Bucket.DISCOVER, close = random.nextInt(slots.size - n) < closeLeft)
            val chosen = place.orElse().firstNotNullOfOrNull { drawn[it]?.firstOrNull { one -> fitsHere(one.song) } } ?: continue
            drawn.getValue(Place(chosen.bucket, chosen.close)).remove(chosen)
            if (chosen.close) closeLeft--
            chosen.pick(zone)
        }
        if (pick.bucket == Bucket.REDISCOVER) quietLeft--
        used += pick.song.path
        out += Insert(slot, pick.copy(leaders = leaders.map { it.song.path }))
    }
    return out
}

/** Whether [a] and [b] share an artist, by the names [library] reads their artist tags as: a split credit ("Kestrel, Mira Solen") names each. */
private fun sameArtist(a: Song, b: Song, library: Library): Boolean = names(a, library).let { names -> names(b, library).any(names::contains) }

private fun names(song: Song, library: Library): Set<String> = library.artistNames(song.artist).mapTo(HashSet()) { it.lowercase() }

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
 * songs picked around the seed's (both ways in the next-song table), its artist's (or for an artist, the artists like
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
    val together = HashMap<String, Double>()
    seedPaths.forEach { path -> taste.follows[path].orEmpty().forEach { together.merge(it.path, it.weight, Double::plus) } }
    taste.follows.forEach { (from, next) -> next.forEach { if (it.path in seedPaths) together.merge(from, it.weight, Double::plus) } }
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
            weighed.add(Part.LIKE_ARTIST, LIKE_ARTIST_PART * like.second.score) { Reason.LikeArtist(like.first, often = aLot(library.artist(like.first)?.songs, taste)) }
        }
        if (Basis.ARTIST in bases && sameArtist) {
            val sameAlbum = albumKey(song) in seedAlbums
            weighed.add(Part.SAME_ARTIST, SAME_ARTIST_PART + if (sameAlbum) SAME_ALBUM_PART else 0.0) { Reason.SameArtist(sameAlbum) }
        }
        if (Basis.TOGETHER in bases && withSeed != null) weighed.add(Part.TOGETHER, TOGETHER_PART + withSeed)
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
