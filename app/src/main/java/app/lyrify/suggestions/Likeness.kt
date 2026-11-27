package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.sound.SoundPoint
import java.util.Locale
import java.util.Optional
import kotlin.math.E
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

// Keep this mood's similarity (KJB 4.2; council of 2026-11-26, version A): how alike two songs are from what KJB already
// has on the phone, block by block. The user's own co-listening and playlists (a personalised PageRank), the playlists
// and folders two songs share, genres (read in any case and form, the parent family, filled from MusicBrainz artist
// genres), artists (the same, or similar on ListenBrainz), years, the script of the words and ReplayGain loudness. And
// version B ([SoundLikeness], KJB 4.2 sa1): how alike two songs sound, from the sound analysis (sound/), with version A
// as a part of it. Pure; not thread-safe: one caller at a time (Suggestions holds its lock).

/**
 * The blocks of [Likeness], each with its [weight] in the whole and what it counts as when it cannot tell ([unknown]):
 * below a match, so what is unknown never looks alike. Null leaves the block out for that pair: one most songs lack
 * (the script of a title without letters, loudness untagged).
 */
enum class Block(val weight: Double, val unknown: Double?) {
    /** The user's own co-listening and playlists: a personalised PageRank from one song, scaled by its best. */
    GRAPH(0.28, 0.1),

    /** In one playlist, or in one folder that is not a big one. */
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

/**
 * How alike two songs are, 0 to 1: the one question Keep this mood asks of songs, whatever answers it. [a] is the song
 * known (the seed, one kept): a block may walk from it, and a walk from it is kept for the next songs asked about.
 */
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
 * "Drum n Bass" "drum and bass"). ID3v1's "Other" names nothing.
 */
fun genreNames(tag: String?): Set<String> = tag.orEmpty().split('/', ';', ',', '|', '+').mapNotNullTo(LinkedHashSet()) { part ->
    val numbered = ID3V1_NUMBER.matchEntire(part.trim())?.takeIf { match -> match.groupValues.drop(1).any { it.isNotEmpty() && it.all(Char::isDigit) && it.toInt() < ID3V1.size } }
    val named = numbered?.let { match -> match.groupValues[2].ifBlank { ID3V1[(match.groupValues[1].ifEmpty { match.groupValues[3] }).toInt()] } } ?: part
    val words = named.lowercase(Locale.ROOT).replace('-', ' ').replace('_', ' ').replace(" & ", " and ").replace(" n ", " and ").replace(SPACES, " ").trim()
    (GENRE_SPELLINGS[words] ?: words).takeIf { it.isNotEmpty() && it != "other" }
}

/** "(17)", "(17)Rock" or a bare "17"; a name that only starts with a number ("80s", "2 Tone") is none. */
private val ID3V1_NUMBER = Regex("""^(?:\((\d{1,3})\)(.*)|(\d{1,3}))$""")
private val SPACES = Regex("""\s+""")

/** ID3v1's genres 0 to 79, by number. */
private val ID3V1 = listOf(
    "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop", "Jazz", "Metal", "New Age", "Oldies", "Other", "Pop", "R&B",
    "Rap", "Reggae", "Rock", "Techno", "Industrial", "Alternative", "Ska", "Death Metal", "Pranks", "Soundtrack", "Euro-Techno", "Ambient",
    "Trip-Hop", "Vocal", "Jazz+Funk", "Fusion", "Trance", "Classical", "Instrumental", "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise",
    "Alternative Rock", "Bass", "Soul", "Punk", "Space", "Meditative", "Instrumental Pop", "Instrumental Rock", "Ethnic", "Gothic", "Darkwave",
    "Techno-Industrial", "Electronic", "Pop-Folk", "Eurodance", "Dream", "Southern Rock", "Comedy", "Cult", "Gangsta", "Top 40", "Christian Rap",
    "Pop/Funk", "Jungle", "Native American", "Cabaret", "New Wave", "Psychedelic", "Rave", "Showtunes", "Trailer", "Lo-Fi", "Tribal", "Acid Punk",
    "Acid Jazz", "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock",
)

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
    private val graph = Graph(follows, playlists)
    private val listsOf: Map<String, List<Int>> = buildMap<String, MutableList<Int>> {
        playlists.values.forEachIndexed { at, paths -> paths.distinct().forEach { getOrPut(it) { ArrayList() } += at } }
    }
    private val listSizes: List<Int> = playlists.values.map { it.distinct().size }
    private val folderSizes: Map<String, Int> by lazy { library.songs.groupingBy { it.folder }.eachCount() }
    private val familySizes: Map<String, Int> by lazy {
        HashMap<String, Int>().apply { library.songs.forEach { song -> features(song).families.forEach { merge(it, 1, Int::plus) } } }
    }
    private val features = HashMap<String, Features>()
    private val scripts = HashMap<String, Optional<Script>>()
    private val ranks = object : LinkedHashMap<String, Map<String, Double>?>(RANKS_KEPT, LOAD, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, Double>?>?): Boolean = size > RANKS_KEPT
    }

    private class Features(val genres: Set<String>, val families: Set<String>, val artists: Set<String>)

    private fun features(song: Song): Features = features.getOrPut(song.path) {
        val artists = library.artistsOf(song).map { it.name }.ifEmpty { listOfNotNull(song.artist) }
        val genres = genreNames(song.genre).ifEmpty { artists.flatMapTo(LinkedHashSet()) { name -> artistGenres[name].orEmpty().flatMap(::genreNames) } }
        Features(genres, genres.mapNotNullTo(HashSet(), ::genreFamily), artists.toSet())
    }

    /** [song]'s script, asked only when a pair needs it: the lyrics' (which may mean reading a file), else the tags'. */
    private fun script(song: Song): Script? = scripts.getOrPut(song.path) { Optional.ofNullable(lyrics(song) ?: scriptOf(song.title + " " + song.artist.orEmpty())) }.orElse(null)

    /** [song]'s genres: its tag's, else its artists' on MusicBrainz. */
    fun genres(song: Song): Set<String> = features(song).genres

    /** How many of the library's songs share a family of genres with [song]: whether its genre is big enough to hold to. */
    fun familySongs(song: Song): Int = features(song).families.maxOfOrNull { familySizes[it] ?: 0 } ?: 0

    /** Each block's say on how alike [a] and [b] are, 0 to 1; null where it cannot tell. */
    fun blocks(a: Song, b: Song): Map<Block, Double?> = Block.entries.associateWith { block(it, a, b) }

    /** The blocks' weighted mean: an unknown block counts as its [Block.unknown], one left out (null there) not at all. */
    override fun sim(a: Song, b: Song): Double {
        var sum = 0.0
        var weights = 0.0
        Block.entries.forEach { block ->
            val value = block(block, a, b) ?: block.unknown ?: return@forEach
            sum += block.weight * value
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
        Block.GRAPH -> rank(a.path)?.let { from -> if (graph.has(b.path)) from[b.path] ?: 0.0 else null }
        Block.LISTS -> lists(a, b)
        Block.GENRE -> genre(a, b)
        Block.ARTIST -> artist(a, b)
        Block.ERA -> if (a.year != null && b.year != null) max(0.0, 1 - abs(a.year - b.year).toDouble() / ERA_YEARS) else null
        Block.SCRIPT -> script(a)?.let { one -> script(b)?.let { if (it == one) 1.0 else 0.0 } }
        Block.LOUDNESS -> loudnessDb(a)?.let { one -> loudnessDb(b)?.let { max(0.0, 1 - abs(one - it) / LOUDNESS_DB) } }
    }

    private fun lists(a: Song, b: Song): Double {
        val shared = listsOf[a.path].orEmpty().filter { it in listsOf[b.path].orEmpty() }
        val list = if (shared.isEmpty()) 0.0 else if (shared.any { listSizes[it] <= SMALL_LIST }) 1.0 else BIG_LIST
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

    /** The personalised rank from [path], each song's scaled by the best of the others and spread (square root); null off the graph. */
    private fun rank(path: String): Map<String, Double>? = if (path in ranks) {
        ranks[path]
    } else {
        graph.rank(path)?.let { raw ->
            val best = raw.filterKeys { it != path }.values.maxOrNull() ?: 0.0
            if (best <= 0.0) emptyMap() else raw.mapValues { sqrt(it.value / best).coerceAtMost(1.0) }
        }.also { ranks[path] = it }
    }

    private companion object {
        const val SAME_FAMILY = 0.6
        const val SIMILAR_ARTIST = 0.8
        const val ERA_YEARS = 12.0
        const val LOUDNESS_DB = 8.0
        const val SMALL_LIST = 100
        const val BIG_LIST = 0.6
        const val SMALL_FOLDER = 300
        const val SAME_FOLDER = 0.7
        const val RANKS_KEPT = 64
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
        val valence = one.valence - other.valence
        val arousal = one.arousal - other.arousal
        return SOUND * (cosine(one.vector, other.vector) ?: 0.0) + MOOD * exp(-(valence * valence + arousal * arousal) / 2) + METADATA * metadata
    }

    private companion object {
        const val SOUND = 0.45
        const val MOOD = 0.20
        const val METADATA = 0.35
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

/**
 * The user's own graph: songs linked by the next-song table (both ways, by its weights) and through each playlist they
 * share (a node of its own, a big playlist weighing less), for a personalised PageRank from one song.
 */
private class Graph(follows: Map<String, List<Follow>>, playlists: Map<String, List<String>>) {
    private val ids = HashMap<String, Int>()
    private val edges: List<IntArray>
    private val weights: List<DoubleArray>
    private val totals: DoubleArray

    init {
        val links = ArrayList<HashMap<Int, Double>>()
        fun id(key: String) = ids.getOrPut(key) { links.add(HashMap()); links.size - 1 }
        fun link(a: Int, b: Int, weight: Double) {
            links[a].merge(b, weight, Double::plus)
            links[b].merge(a, weight, Double::plus)
        }
        follows.forEach { (from, next) -> next.forEach { if (it.path != from && it.weight > 0) link(id(from), id(it.path), it.weight) } }
        playlists.entries.forEachIndexed { at, (_, paths) ->
            val songs = paths.distinct()
            if (songs.size < 2) return@forEachIndexed
            val list = id("$LIST$at")
            val weight = 1 / ln(E + songs.size)
            songs.forEach { link(id(it), list, weight) }
        }
        edges = links.map { it.keys.toIntArray() }
        weights = links.map { link -> link.values.toDoubleArray() }
        totals = DoubleArray(links.size) { weights[it].sum() }
    }

    fun has(path: String): Boolean = path in ids

    /**
     * The personalised PageRank from [path] (teleport [ALPHA]), by the push method: only the nodes near it are touched, to
     * a residue of [EPSILON] per link; songs only, by path. Null when [path] is off the graph.
     */
    fun rank(path: String): Map<String, Double>? {
        val from = ids[path] ?: return null
        val rank = HashMap<Int, Double>()
        val left = HashMap<Int, Double>()
        left[from] = 1.0
        val queue = ArrayDeque<Int>().apply { add(from) }
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val residue = left[node] ?: continue
            if (residue < EPSILON * edges[node].size) continue
            left.remove(node)
            rank.merge(node, ALPHA * residue, Double::plus)
            val spread = (1 - ALPHA) * residue / totals[node]
            edges[node].forEachIndexed { k, next ->
                val before = left[next] ?: 0.0
                val after = before + spread * weights[node][k]
                left[next] = after
                val bar = EPSILON * edges[next].size
                if (before < bar && after >= bar) queue.add(next)
            }
        }
        val paths = ids.entries.filterNot { it.key.startsWith(LIST) }.associate { it.value to it.key }
        return rank.entries.mapNotNull { (node, value) -> paths[node]?.let { it to value } }.toMap()
    }

    private companion object {
        const val ALPHA = 0.15
        const val EPSILON = 1e-5
        const val LIST = "\u0000list:"
    }
}
