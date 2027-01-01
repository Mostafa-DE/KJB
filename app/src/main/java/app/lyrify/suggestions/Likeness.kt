package app.lyrify.suggestions

import app.lyrify.library.ID3V1_GENRES
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.albumKey
import app.lyrify.lyrics.TrackNames
import app.lyrify.sound.SoundPoint
import app.lyrify.tags.lookup.Names
import java.util.IdentityHashMap
import java.util.Locale
import java.util.Optional
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

// How alike two songs are: what Keep this mood ranks by (KJB 4.2; council of 2026-11-26), and what Autoplay and Smart shuffle
// call close to the songs that lead ([Likeness.close]). Version A: from what KJB already
// has on the phone, block by block. The user's own co-listening and playlists (how strongly two songs are linked), the playlists
// and folders two songs share, genres (read in any case and form, the parent family, filled from MusicBrainz artist
// genres), artists (the same, or similar on ListenBrainz), years, the script of the words and ReplayGain loudness. And
// version B ([SoundLikeness], KJB 4.2 sa1): how alike two songs sound, from the sound analysis (sound/), with version A
// as a part of it. The sounds also tell what of its own family of genres is close to a song that leads ([CloseBySound]). Pure; not thread-safe: one caller at a time (Suggestions holds its lock).

/**
 * The blocks of [Likeness], each with its [weight] in the whole and what it counts as when it cannot tell ([unknown]):
 * below a match, so what is unknown never looks alike. Null leaves the block out for that pair: one most songs lack
 * (the script of a title without letters, loudness untagged).
 */
enum class Block(val weight: Double, val unknown: Double?) {
    /** The user's own co-listening and playlists: how strong the two songs' links are, more of them always nearer 1. */
    GRAPH(0.28, 0.1),

    /** In one playlist, a big one worth less, or in one folder that is not a big one. */
    LISTS(0.10, 0.0),

    /** The same genre, or the same family of genres. */
    GENRE(0.20, 0.3),

    /** The same artist, or one similar on ListenBrainz by how similar. */
    ARTIST(0.16, 0.0),

    /** Years close together. */
    ERA(0.08, 0.4),

    /** The script of the words: the lyrics' when known, else the title's and the artist's. */
    SCRIPT(0.10, null),

    /** ReplayGain track gain, when both songs are tagged. */
    LOUDNESS(0.08, null),
}

/** How alike two songs are, 0 to 1: the one question Keep this mood asks of songs, whatever answers it. [a] is the song known (the seed, one kept). */
fun interface Similarity {
    fun sim(a: Song, b: Song): Double
}

/** The writing system of a song's words, a hint at its language. */
enum class Script { LATIN, ARABIC, CYRILLIC, GREEK, HEBREW, DEVANAGARI, HAN, KANA, HANGUL, THAI, OTHER }

/** The script most of [text]'s letters are in; null without letters. */
fun scriptOf(text: String): Script? {
    val counts = IntArray(Script.entries.size)
    var i = 0
    while (i < text.length) {
        val point = text.codePointAt(i)
        if (Character.isLetter(point)) counts[scriptOfLetter(point).ordinal]++
        i += Character.charCount(point)
    }
    val best = counts.indices.maxBy { counts[it] }
    return if (counts[best] == 0) null else Script.entries[best]
}

private fun scriptOfLetter(point: Int): Script = when (Character.UnicodeScript.of(point)) {
    Character.UnicodeScript.LATIN -> Script.LATIN
    Character.UnicodeScript.ARABIC -> Script.ARABIC
    Character.UnicodeScript.CYRILLIC -> Script.CYRILLIC
    Character.UnicodeScript.GREEK -> Script.GREEK
    Character.UnicodeScript.HEBREW -> Script.HEBREW
    Character.UnicodeScript.DEVANAGARI -> Script.DEVANAGARI
    Character.UnicodeScript.HAN -> Script.HAN
    Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> Script.KANA
    Character.UnicodeScript.HANGUL -> Script.HANGUL
    Character.UnicodeScript.THAI -> Script.THAI
    else -> Script.OTHER
}

/**
 * The genres a tag names, each in one form: lower case, split on / ; , | and +, dashes and underscores as spaces, an
 * ID3v1 number ("17", "(17)", "(17)Rock") as its name, common spellings as one ("RnB" is "r&b", "Hip-Hop" "hip hop",
 * "Drum n Bass" "drum and bass"). ID3v1's "Other" names nothing, nor does "Unknown" or "None".
 */
fun genreNames(tag: String?): Set<String> = tag.orEmpty().split('/', ';', ',', '|', '+').mapNotNullTo(LinkedHashSet()) { part ->
    val numbered = ID3V1_NUMBER.matchEntire(part.trim())?.takeIf { match -> match.groupValues.drop(1).any { it.isNotEmpty() && it.all(Char::isDigit) && it.toIntOrNull() in ID3V1_GENRES.indices } }
    val named = numbered?.let { match -> match.groupValues[2].ifBlank { ID3V1_GENRES[(match.groupValues[1].ifEmpty { match.groupValues[3] }).toInt()] } } ?: part
    val words = named.lowercase(Locale.ROOT).replace('-', ' ').replace('_', ' ').replace(" & ", " and ").replace(" n ", " and ").replace(SPACES, " ").trim()
    (GENRE_SPELLINGS[words] ?: words).takeIf { it.isNotEmpty() && it !in NO_GENRES }
}

/** "(17)", "(17)Rock" or a bare "17"; a name that only starts with a number ("80s", "2 Tone") is none. */
private val ID3V1_NUMBER = Regex("""^(?:\((\d{1,3})\)(.*)|(\d{1,3}))$""")
private val SPACES = Regex("""\s+""")

private val NO_GENRES = setOf("other", "unknown", "unknown genre", "<unknown>", "none")

private val GENRE_SPELLINGS = mapOf(
    "rnb" to "r&b", "r and b" to "r&b", "hiphop" to "hip hop", "dnb" to "drum and bass", "d and b" to "drum and bass",
    "electronica" to "electronic", "alt rock" to "alternative rock", "alternrock" to "alternative rock", "lofi" to "lo fi",
    "synthpop" to "synth pop", "triphop" to "trip hop", "singer/songwriter" to "singer songwriter",
)

/**
 * The family [name] (a [genreNames] form) belongs to: its own name when it is one, else the family of its last word
 * that has one ("indie folk" is folk, "deep house" electronic, "post rock" rock); null when none is known.
 */
fun genreFamily(name: String): String? = FAMILIES[name] ?: name.split(' ').asReversed().firstNotNullOfOrNull { FAMILIES[it] }

/** The families of the kinds of music [tag] names, for [CloseBySound]: "arabic" alone names none, nor do "classical" and "arabic" in one name, the language; "arabic pop" does. */
internal fun soundFamilies(tag: String?): Set<String> = genreNames(tag).filter { name ->
    val words = name.split(' ').map { it.trim('(', ')', '[', ']') }
    genreFamily(words.filter { it !in PLACES && (it != "classical" || "arabic" !in words) }.joinToString(" ")) != null
}.mapNotNullTo(HashSet(), ::genreFamily)

/** Words of [FAMILIES] that name only a language, a people or a region: a recitation may be tagged so. */
private val PLACES = setOf("arabic", "world", "latin", "celtic", "ethnic", "tribal")

private val FAMILIES: Map<String, String> = buildMap {
    fun family(of: String, vararg names: String) = (names.toList() + of).forEach { put(it, of) }
    family("rock", "alternative", "alternative rock", "indie", "indie rock", "punk", "grunge", "shoegaze", "emo", "garage", "new wave", "gothic")
    family("pop", "synth pop", "dream pop", "indie pop", "k pop", "j pop", "dance pop", "electropop", "top 40", "disco", "dance")
    family("electronic", "techno", "house", "trance", "dubstep", "drum and bass", "edm", "electro", "idm", "breakbeat", "synthwave", "downtempo", "trip hop", "chillout", "lo fi", "jungle", "rave", "eurodance", "industrial", "darkwave")
    family("ambient", "new age", "meditative", "space")
    family("hip hop", "rap", "trap", "grime", "gangsta")
    family("r&b", "soul", "funk", "neo soul", "gospel")
    family("jazz", "bebop", "swing", "bossa nova", "acid jazz")
    family("classical", "baroque", "opera", "orchestral", "symphony", "chamber")
    family("metal", "heavy metal", "death metal", "black metal", "metalcore")
    family("folk", "acoustic", "singer songwriter", "americana", "bluegrass", "celtic")
    family("country")
    family("blues")
    family("reggae", "ska", "dub", "dancehall")
    family("latin", "salsa", "reggaeton", "bachata", "cumbia", "flamenco")
    family("arabic", "arabic pop", "tarab", "khaleeji", "shaabi", "mahraganat", "dabke", "rai")
    family("soundtrack", "score", "film score", "ost", "showtunes", "musical")
    family("world", "afrobeat", "afrobeats", "ethnic", "tribal")
}

/**
 * Version A's similarity over [library]'s songs ([Block] has the blocks): [follows] (the next-song table) and
 * [playlists] (each playlist's song paths, by its id) make the graph; [similar] (similar artists in the library, by
 * the liked artist's name) and [artistGenres] (MusicBrainz genres, by the library's artist name) fill in; [lyrics]
 * gives a song's lyrics' script when known, [loudnessDb] its ReplayGain track gain when tagged.
 */
@Suppress("LongParameterList")
class Likeness(
    private val library: Library,
    follows: Map<String, List<Follow>>,
    playlists: Map<String, List<String>>,
    private val similar: Map<String, List<SimilarArtist>>,
    private val artistGenres: Map<String, List<String>> = emptyMap(),
    private val lyrics: (Song) -> Script? = { null },
    private val loudnessDb: (Song) -> Float? = { null },
) : Similarity {
    /** What the next-song table links, both ways, by its weights. */
    private val links: Map<String, Map<String, Double>> = HashMap<String, HashMap<String, Double>>().apply {
        follows.forEach { (from, next) ->
            next.filter { it.path != from && it.weight > 0 }.forEach { (path, weight) ->
                getOrPut(from) { HashMap() }.merge(path, weight, Double::plus)
                getOrPut(path) { HashMap() }.merge(from, weight, Double::plus)
            }
        }
    }
    private val listsOf: Map<String, List<Int>> = buildMap<String, MutableList<Int>> {
        playlists.values.forEachIndexed { at, paths -> paths.distinct().takeIf { it.size > 1 }?.forEach { getOrPut(it) { ArrayList() } += at } }
    }

    /** What being in each list together is worth: a list of everything says next to nothing of two of its songs. */
    private val listWorth: List<Double> = playlists.values.map { min(1.0, FULL_LIST / it.distinct().size) }
    private val folderSizes: Map<String, Int> by lazy { library.songs.groupingBy { it.folder }.eachCount() }
    private val familySizes: Map<String, Int> by lazy {
        HashMap<String, Int>().apply { library.songs.forEach { song -> features(song).families.forEach { merge(it, 1, Int::plus) } } }
    }

    // By the song itself, never its path: one gone from the library may still lead.
    private val features = IdentityHashMap<Song, Features>()
    private val scripts = IdentityHashMap<Song, Optional<Script>>()
    private val tags = HashMap<String?, Set<String>>()

    /** What [from] worked out for the songs that led last. */
    private val led = Led<Song, HashMap<String, Double>>()

    private class Features(val genres: Set<String>, val families: Set<String>, val artists: Set<String>)

    private fun features(song: Song): Features = features.getOrPut(song) {
        val artists = library.artistsOf(song).map { it.name }.ifEmpty { listOfNotNull(song.artist) }
        val genres = tags.getOrPut(song.genre) { genreNames(song.genre) }.ifEmpty { artists.flatMapTo(LinkedHashSet()) { name -> artistGenres[name].orEmpty().flatMap(::genreNames) } }
        Features(genres, genres.mapNotNullTo(HashSet(), ::genreFamily), artists.toSet())
    }

    /** [song]'s script, asked only when a pair needs it: the lyrics' (which may mean reading a file), else the tags'. */
    private fun script(song: Song): Script? = scripts.getOrPut(song) { Optional.ofNullable(lyrics(song) ?: scriptOf(song.title + " " + song.artist.orEmpty())) }.orElse(null)

    /** [song]'s genres: its tag's, else its artists' on MusicBrainz. */
    fun genres(song: Song): Set<String> = features(song).genres

    /** [song]'s artists: its tag's, as the library reads them. */
    fun artists(song: Song): Set<String> = features(song).artists

    /** How many of the library's songs share a family of genres with [song]: whether its genre is big enough to hold to. */
    fun familySongs(song: Song): Int = features(song).families.maxOfOrNull { familySizes[it] ?: 0 } ?: 0

    /** Each block's say on how alike [a] and [b] are, 0 to 1; null where it cannot tell. */
    fun blocks(a: Song, b: Song): Map<Block, Double?> = Block.entries.associateWith { block(it, a, b) }

    /** The blocks' weighted mean: an unknown block counts as its [Block.unknown], one left out (null there) not at all. */
    override fun sim(a: Song, b: Song): Double = mean { block -> block(block, a, b) }

    /** Whether [a] and [b] have an artist in common; "Unknown artist" and "Various Artists" are nobody. */
    fun sameArtist(a: Song, b: Song): Boolean =
        features(a).artists.any { it in features(b).artists && somebody(it) }

    /**
     * Whether [a] and [b] are close at all: by one artist, or alike by [CLOSE_FROM]. Here having been played apart or years
     * apart counts no less than not knowing, so no play and no year in a tag takes a song farther away.
     */
    fun close(a: Song, b: Song): Boolean = sameArtist(a, b) || mean { block ->
        val value = block(block, a, b)
        when (block) {
            Block.GRAPH, Block.ERA -> max(value ?: 0.0, block.unknown ?: 0.0)
            // Both are by nobody's name ([sameArtist]).
            Block.ARTIST -> value.takeIf { it != 1.0 }
            else -> value
        }
    } >= CLOSE_FROM

    /** [sim] to [song], a song that leads, kept for the next picking. */
    fun from(song: Song): (Song) -> Double {
        val kept = led.getOrPut(song) { HashMap() }
        return { other -> kept.getOrPut(other.path) { sim(song, other) } }
    }

    private inline fun mean(value: (Block) -> Double?): Double {
        var sum = 0.0
        var weights = 0.0
        Block.entries.forEach { block ->
            val counts = value(block) ?: block.unknown ?: return@forEach
            sum += block.weight * counts
            weights += block.weight
        }
        return if (weights == 0.0) 0.0 else sum / weights
    }

    /** The genre block for [a] and [b]: 1 for a genre in common, [SAME_FAMILY] for a family, 0 for none; null when either has none. */
    fun genre(a: Song, b: Song): Double? {
        val one = features(a)
        val other = features(b)
        return when {
            one.genres.isEmpty() || other.genres.isEmpty() -> null
            one.genres.any { it in other.genres } -> 1.0
            one.families.any { it in other.families } -> SAME_FAMILY
            else -> 0.0
        }
    }

    private fun block(block: Block, a: Song, b: Song): Double? = when (block) {
        Block.GRAPH -> linked(a, b)
        Block.LISTS -> lists(a, b)
        Block.GENRE -> genre(a, b)
        Block.ARTIST -> artist(a, b)
        Block.ERA -> a.year?.let { one -> b.year?.let { max(0.0, 1 - abs(one - it).toDouble() / ERA_YEARS) } }
        Block.SCRIPT -> script(a)?.let { one -> script(b)?.let { if (it == one) 1.0 else 0.0 } }
        Block.LOUDNESS -> loudnessDb(a)?.let { one -> loudnessDb(b)?.let { max(0.0, 1 - abs(one - it) / LOUDNESS_DB) } }
    }

    /** What each list both [a] and [b] are in is worth. */
    private fun shared(a: Song, b: Song): List<Double> {
        val one = listsOf[a.path] ?: return emptyList()
        val other = listsOf[b.path] ?: return emptyList()
        return one.filter { it in other }.map(listWorth::get)
    }

    /** The links of [a] and [b] added up, w, as w / (w + 1); null when one of them has no link to any song. */
    private fun linked(a: Song, b: Song): Double? {
        if ((a.path !in links && a.path !in listsOf) || (b.path !in links && b.path !in listsOf)) return null
        val all = (links[a.path]?.get(b.path) ?: 0.0) + shared(a, b).sum()
        return all / (all + 1)
    }

    private fun lists(a: Song, b: Song): Double {
        val list = shared(a, b).maxOrNull() ?: 0.0
        val folder = if (a.folder.isNotEmpty() && a.folder == b.folder && (folderSizes[a.folder] ?: 0) <= SMALL_FOLDER) SAME_FOLDER else 0.0
        return max(list, folder)
    }

    private fun artist(a: Song, b: Song): Double {
        val one = features(a).artists
        val other = features(b).artists
        if (one.any { it in other }) return 1.0
        val score = (one.flatMap { name -> similar[name].orEmpty().filter { it.name in other } } + other.flatMap { name -> similar[name].orEmpty().filter { it.name in one } })
            .maxOfOrNull { it.score.toDouble() } ?: return 0.0
        return SIMILAR_ARTIST * score
    }

    private companion object {
        const val SAME_FAMILY = 0.6
        const val SIMILAR_ARTIST = 0.8
        const val ERA_YEARS = 12.0
        const val LOUDNESS_DB = 8.0

        /** First guesses: songs at least this alike are close, and a list of up to this many songs says all a list can. */
        const val CLOSE_FROM = 0.38
        const val FULL_LIST = 20.0
        const val SMALL_FOLDER = 300
        const val SAME_FOLDER = 0.7
    }
}

/** What the titles of two recordings of one song have in common. */
private fun sharedTitle(title: String): String = TrackNames.normalize(TrackNames.withoutVersionTags(TrackNames.withoutFeat(title)))

/**
 * The titles [song] shares with another file of the same song in [library]: its own without what a video, a version, a guest
 * or a track number adds, an untagged file's as its name gives it; and with its artist before or after it, as an untagged
 * file has it.
 */
internal fun copyTitles(song: Song, library: Library): Set<String> {
    val artists = (library.artistNames(song.artist) + listOfNotNull(song.artist)).mapNotNullTo(LinkedHashSet()) { TrackNames.cleanArtist(it)?.let(TrackNames::normalize) }
    val untagged = artists.isEmpty() && TrackNames.normalize(song.title) == TrackNames.normalize(song.fileName.substringBeforeLast('.'))
    val name = (if (untagged) TrackNames.fileTitle(song.fileName) else null) ?: TrackNames.cleanTitle(song.title)
    val (first, last) = TrackNames.names(name, null).drop(1).takeIf { it.size == 2 } ?: listOf(null, null)
    val title = when {
        first == null || last == null -> sharedTitle(name)
        // "Harrow - 2015 Remaster" is a song called Harrow, whoever is called that too.
        TrackNames.isVersion(last) -> sharedTitle(first)
        TrackNames.normalize(first) in artists -> sharedTitle(last)
        TrackNames.normalize(last) in artists -> sharedTitle(first)
        // "Kestrel - Live Forever" is no version of a song called Kestrel.
        library.artist(first) != null -> return setOf("${TrackNames.normalize(first)} ${sharedTitle(last)}")
        else -> return setOf(sharedTitle("${TrackNames.withoutFeat(first)} - $last"), "${sharedTitle(first)} ${sharedTitle(last)}")
    }
    // The whole name too: "Kestrel - Stereo" may be Kestrel's song called Stereo.
    return artists.flatMapTo(hashSetOf(title, TrackNames.normalize(name))) { listOf("$it $title", "$title $it") }
}

private fun somebody(artist: String): Boolean = TrackNames.cleanArtist(artist) != null && !Names.isVariousName(artist)

/** What was worked out for the last [KEPT] songs that led. */
private class Led<K, V> : LinkedHashMap<K, V>(KEPT, LOAD, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > KEPT

    private companion object {
        const val KEPT = 8
        const val LOAD = 0.75f
    }
}

/** Which similarity a mood's pick came from, as its offer is logged: version A ([Likeness]) or B ([SoundLikeness]). */
enum class SimKind { METADATA, SOUND }

/**
 * Version B: how alike two songs sound (lyrify-bench handoff/sg-research/council-mood.md), 0.45 their sound's cosine
 * (the sound analysis's 64 dimensions; opposite counts as not alike, never below), 0.20 how close their valence and
 * arousal are (exp(-d^2/2) over the z-scores, as the md0 mood test's sim B), and 0.35 version A ([likeness]) for what
 * sound cannot tell (the user's own co-listening, the script of the words). A song the analysis has not reached
 * ([sound] none) is as alike as version A says, as an unknown block drops out of A.
 */
class SoundLikeness(private val likeness: Likeness, private val sound: (Song) -> SoundPoint?) : Similarity {
    override fun sim(a: Song, b: Song): Double {
        val metadata = likeness.sim(a, b)
        val one = sound(a) ?: return metadata
        val other = sound(b) ?: return metadata
        return nearness(one, other) + METADATA * metadata
    }
}

private const val SOUND = 0.45
private const val MOOD = 0.20
internal const val METADATA = 0.35

/** [SoundLikeness]'s part that is the sound's alone. */
private fun nearness(one: SoundPoint, other: SoundPoint): Double {
    val valence = one.valence - other.valence
    val arousal = one.arousal - other.arousal
    return SOUND * (cosine(one.vector, other.vector) ?: 0.0) + MOOD * exp(-(valence * valence + arousal * arousal) / 2)
}

/**
 * Which songs of [library] are close by sound, by their [points]. Sound has a say ([speaks]) only where it tells
 * something: of the songs of one album with an artist in common there are at least [LEAST_PAIRS] pairs, two recordings of one
 * title apart, and the middle one is nearer than [NEARER_THAN] of any two songs. Then two songs are close when they are as near
 * as that middle pair, and as the nearest two once each number is dealt out anew among the songs. By sound a recitation
 * and a song with only a voice are alike, so the files' own tags must name music of one family too ([soundFamilies]).
 */
class CloseBySound(val library: Library, val points: Map<String, SoundPoint>, likeness: Likeness) {
    private val songs = library.songs.filter { it.path in points && music(library, it) }
    private val heard = songs.map { points.getValue(it.path) }
    private val bar: Double?
    private val led = Led<String, Map<String, Double>>()
    private val titles = HashMap<String, Set<String>>()
    private val families = HashMap<String?, Set<String>>()

    /** How many pairs of one album were asked, [PAIRS] at most. */
    val pairs: Int
    val speaks: Boolean get() = bar != null

    init {
        // Dice of its own: where sound has no say, the picks are drawn as if it were not there.
        val random = Random(0)
        val alike = ofOneAlbum(likeness, random).map { (a, b) -> nearness(heard[a], heard[b]) }.sorted()
        pairs = alike.size
        bar = if (pairs < LEAST_PAIRS) null else alike[pairs / 2].takeIf { it > anyTwo(heard, random)[(PAIRS * NEARER_THAN).toInt()] }?.let { max(it, anyTwo(dealt(random), random).last()) }
    }

    /** How near each song close to [leader], music of [library] or gone from it, by sound is to it, the nearest first: [CLOSE_PART] of the songs at most, none of them a copy of it. */
    fun to(leader: Song): Map<String, Double> = led.getOrPut(leader.path) {
        val from = points[leader.path]
        if (bar == null || from == null || library.resolver.find(leader.ref)?.let { music(library, it) } == false) return emptyMap()
        songs.zip(heard) { song, its -> song to nearness(from, its) }.filter { it.second >= bar }.sortedByDescending { it.second }.asSequence()
            .filter { (song) -> families(song).any { it in families(leader) } && !copies(song, leader) }.take((songs.size * CLOSE_PART).toInt()).associate { (song, near) -> song.path to near }
    }

    private fun families(song: Song): Set<String> = families.getOrPut(song.genre) { soundFamilies(song.genre) }

    private fun copies(one: Song, other: Song): Boolean = titles(one).let { titles -> titles(other).any(titles::contains) }

    private fun titles(song: Song): Set<String> = titles.getOrPut(song.path) { copyTitles(song, library) }

    private fun ofOneAlbum(likeness: Likeness, random: Random): List<Pair<Int, Int>> {
        val albums = songs.indices.flatMap { i -> albumKey(songs[i])?.let { album -> likeness.artists(songs[i]).filter(::somebody).map { (album to it) to i } }.orEmpty() }
            .groupBy({ it.first }, { it.second }).values.toList()
        // The pairs are numbered, album after album: one of thousands of songs has too many to go through.
        val from = albums.runningFold(0L) { sum, its -> sum + its.size * (its.size - 1L) / 2 }
        val numbers = if (from.last() <= DRAWN) (0 until from.last()).shuffled(random) else List(DRAWN) { random.nextLong(from.last()) }
        return numbers.asSequence().map { number ->
            val album = -from.binarySearch { if (it <= number) -1 else 1 } - 2
            val at = number - from[album]
            val second = ((1 + sqrt(1.0 + 8 * at)) / 2).toInt()
            albums[album][(at - second * (second - 1L) / 2).toInt()] to albums[album][second]
        }.distinct().filter { (a, b) -> !copies(songs[a], songs[b]) }.take(PAIRS).toList()
    }

    /** How near [PAIRS] pairs of any two of [sounds] are, the nearest last. */
    private fun anyTwo(sounds: List<SoundPoint>, random: Random): List<Double> = List(PAIRS) {
        val one = random.nextInt(sounds.size)
        nearness(sounds[one], sounds[(one + 1 + random.nextInt(sounds.size - 1)) % sounds.size])
    }.sorted()

    private fun dealt(random: Random): List<SoundPoint> {
        fun order() = IntArray(heard.size) { it }.apply { shuffle(random) }
        val vector = List(heard.first().vector.size) { order() }
        val valence = order()
        val arousal = order()
        return heard.indices.map { i -> SoundPoint(FloatArray(vector.size) { heard[vector[it][i]].vector[it] }, heard[valence[i]].valence, heard[arousal[i]].arousal) }
    }

    private companion object {
        const val LEAST_PAIRS = 30
        const val PAIRS = 2_000
        const val DRAWN = 20_000
        const val NEARER_THAN = 0.9
        const val CLOSE_PART = 0.03
    }
}

private fun cosine(a: FloatArray, b: FloatArray): Double? {
    if (a.size != b.size || a.isEmpty()) return null
    var dot = 0.0
    var one = 0.0
    var other = 0.0
    for (i in a.indices) {
        dot += a[i] * b[i]
        one += a[i] * a[i]
        other += b[i] * b[i]
    }
    return if (one == 0.0 || other == 0.0) null else (dot / sqrt(one * other)).coerceIn(0.0, 1.0)
}
