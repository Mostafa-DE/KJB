package app.lyrify.reading

import app.lyrify.NormalForm
import app.lyrify.normalize
import kotlinx.serialization.Serializable

/** Folded text (3.2) and, for each of its chars, the offset in the source text of the char it came from. */
data class Folded(val text: String, val sources: List<Int>)

/** A code point's class in KJB's own table (3.2): a letter (L*), a combining mark (Mn, Me), punctuation or a symbol (P*, S*), or other. */
enum class CharClass { LETTER, MARK, PUNCTUATION, OTHER }

/**
 * 3.2's `foldText`, one function for hashes, sketches, search and anchor comparison: NFKD by the platform, then marks,
 * format characters, the Arabic maps, lowercase and punctuation by KJB's tables, and runs of space as one space. Each
 * source code point is normalized on its own so every folded char keeps its source offset; joining could only reorder
 * marks, which are dropped, except the few spacing marks with a combining class (Mc, such as viramas), which keep their
 * source order.
 */
fun foldText(text: String): Folded {
    val out = StringBuilder()
    var sources = IntArray(text.length)
    var size = 0
    fun add(cp: Int, source: Int) {
        val folded = folded(cp) ?: return
        if (folded == SPACE && out.lastOrNull() == ' ') return
        Utf16.append(out, folded)
        repeat(Utf16.size(folded)) {
            if (size == sources.size) sources = sources.copyOf(size * 2 + 2)
            sources[size++] = source
        }
    }
    var offset = 0
    while (offset < text.length) {
        val cp = Utf16.codePointAt(text, offset)
        val next = offset + Utf16.charCount(text, offset)
        // NFKD leaves everything below U+00A0 as it is, so most text never crosses to the platform.
        if (cp < 0xA0) {
            add(cp, offset)
        } else {
            val decomposed = normalize(text.substring(offset, next), NormalForm.NFKD)
            var i = 0
            while (i < decomposed.length) {
                add(Utf16.codePointAt(decomposed, i), offset)
                i += Utf16.charCount(decomposed, i)
            }
        }
        offset = next
    }
    return Folded(out.toString(), sources.copyOf(size).asList())
}

/** The code points of [text] that are letters (L*) in KJB's table (3.2): surrogate pairs count once. */
fun letters(text: String): Int {
    var count = 0
    var i = 0
    while (i < text.length) {
        if (classOf(Utf16.codePointAt(text, i)) == CharClass.LETTER) count++
        i += Utf16.charCount(text, i)
    }
    return count
}

/** [cp]'s class in KJB's table. */
fun classOf(cp: Int): CharClass {
    val ranges = UNICODE.ranges
    var low = 0
    var high = ranges.size - 1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val range = ranges[mid]
        when {
            cp < range.first -> high = mid - 1
            cp > range.last -> low = mid + 1
            else -> return UNICODE.classes[mid]
        }
    }
    return CharClass.OTHER
}

/**
 * 3.2's `sketch`: 64 MinHash values of the folded text's 5-word shingles, each the least of one seeded 64-bit hash over
 * every shingle; null with fewer than 5 words. Local and only for the "Probably the same" ask, so the hash is KJB's own.
 */
fun sketch(folded: String): List<Long>? {
    val words = folded.split(' ').filter(String::isNotEmpty)
    if (words.size < SHINGLE) return null
    val shingles = words.windowed(SHINGLE) { it.joinToString(" ") }.distinct()
    return SEEDS.map { seed -> shingles.minOf { shingle -> mixed(shingle.fold(seed xor FNV_OFFSET) { hash, char -> (hash xor char.code.toLong()) * FNV_PRIME }) } }
}

/** The share of [a]'s and [b]'s 64 values that are equal: the estimated overlap of their shingles. */
fun likeness(a: List<Long>, b: List<Long>): Double = a.indices.count { a[it] == b[it] }.toDouble() / a.size

/** A page's text (2.3): its lines in reading order (5.3, 6.4). Boxes are shares of the page as shown, after its /Rotate. */
@Serializable
data class PageText(
    val page: Int,
    val width: Float,
    val height: Float,
    val rotation: Int,
    val source: PageSource,
    val layer: String,
    val confidence: Float? = null,
    val lines: List<TextLine>,
)

/** Where a page's text comes from (5.3). */
enum class PageSource { TEXT, OCR, SCAN_LAYER }

enum class TextDir { LTR, RTL }

/** A line (2.3): its column's direction (6.4), its box and its words in logical order. */
@Serializable
data class TextLine(val paragraphDir: TextDir, val box: TextBox, val words: List<Word>)

/** A word as shown, in logical order, with its UAX #9 embedding [level]: selection paints by visual runs of it (4.4). */
@Serializable
data class Word(val text: String, val box: TextBox, val level: Int, val conf: Float? = null)

/** Shares of the shown page's width and height, from its top left. */
@Serializable
data class TextBox(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** UAX #9's bidi classes that KJB's word-granular algorithm (2.3) uses: no explicit embeddings, isolates or brackets. */
enum class BidiClass { L, R, AL, EN, AN, ES, ET, CS, NSM, WS, ON }

fun bidiClass(text: String): BidiClass = BidiClass.ON

fun bidiLevels(classes: List<BidiClass>, rtl: Boolean): IntArray = IntArray(classes.size)

fun visualOrder(levels: IntArray): IntArray = IntArray(levels.size)

/** The decoded table: sorted ranges with their classes, and the simple lowercase mapping. */
internal class UnicodeTables(text: String) {
    val ranges: List<IntRange>
    val classes: List<CharClass>
    val lower: Map<Int, Int>

    init {
        val lines = text.lineSequence().filter(String::isNotEmpty).toList()
        val split = lines.indexOf("C")
        val rows = lines.subList(1, split).map { it.split(' ') }
        ranges = rows.map { it[0].toInt(16)..it[1].toInt(16) }
        classes = rows.map { if (it[2] == "L") CharClass.LETTER else if (it[2] == "M") CharClass.MARK else CharClass.PUNCTUATION }
        lower = lines.subList(split + 1, lines.size).associate { line -> line.split(' ').let { it[0].toInt(16) to it[1].toInt(16) } }
    }
}

/** Decoded once, on first use. */
internal val UNICODE: UnicodeTables by lazy { UnicodeTables(UNICODE_16_0_0.joinToString("")) }

/** Steps 2 to 5 for one code point of the NFKD text: null when dropped, [SPACE] for any space. */
private fun folded(cp: Int): Int? = when {
    cp in DROPPED -> null
    cp in SPACES -> SPACE
    cp in 0x0671..0x0673 -> 0x0627
    cp == 0x0649 || cp == 0x06CC -> 0x064A
    cp == 0x0629 -> 0x0647
    cp == 0x06A9 -> 0x0643
    cp in 0x0660..0x0669 -> '0'.code + cp - 0x0660
    cp in 0x06F0..0x06F9 -> '0'.code + cp - 0x06F0
    else -> when (classOf(cp)) {
        CharClass.MARK, CharClass.PUNCTUATION -> null
        else -> UNICODE.lower[cp] ?: cp
    }
}

/** UTF-16 helpers without `java.lang.Character`, which commonMain cannot use. */
private object Utf16 {
    fun charCount(text: String, at: Int): Int = if (text[at].isHighSurrogate() && at + 1 < text.length && text[at + 1].isLowSurrogate()) 2 else 1

    fun codePointAt(text: String, at: Int): Int =
        if (charCount(text, at) == 2) 0x10000 + ((text[at].code - 0xD800) shl 10) + (text[at + 1].code - 0xDC00) else text[at].code

    fun size(cp: Int): Int = if (cp >= 0x10000) 2 else 1

    fun append(out: StringBuilder, cp: Int) {
        if (cp < 0x10000) {
            out.append(cp.toChar())
        } else {
            out.append((0xD800 + ((cp - 0x10000) shr 10)).toChar())
            out.append((0xDC00 + ((cp - 0x10000) and 0x3FF)).toChar())
        }
    }
}

private const val SPACE = 0x20
private const val SHINGLE = 5
private const val FNV_OFFSET = -0x340d631b7bdddcdbL
private const val FNV_PRIME = 0x100000001b3L

/** Step 3: tatweel, ZWNJ and ZWJ, soft hyphen, BOM and the bidi controls. */
private val DROPPED = setOf(0x0640, 0x200C, 0x200D, 0x00AD, 0xFEFF, 0x061C, 0x200E, 0x200F) + (0x202A..0x202E) + (0x2066..0x2069)

/** Spaces left after NFKD: ASCII white space, the Ogham space mark, the line and paragraph separators and NEL. */
private val SPACES = setOf(0x20, 0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x85, 0x1680, 0x2028, 0x2029)

/** 64 fixed seeds, one per MinHash value. */
private val SEEDS = generateSequence(0x2545F4914F6CDD1DL) { it + -0x61c8864680b583ebL }.take(64).map(::mixed).toList()

/** splitmix64's finalizer, so seeded FNV values spread over all 64 bits. */
private fun mixed(value: Long): Long {
    var z = value
    z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
    z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
    return z xor (z ushr 31)
}
