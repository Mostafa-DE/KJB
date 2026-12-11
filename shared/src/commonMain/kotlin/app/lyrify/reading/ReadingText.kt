package app.lyrify.reading

import app.lyrify.NormalForm
import app.lyrify.normalize
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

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

/**
 * A word's or a glyph's class (2.3): its first strong letter's (Arabic AL, Hebrew R, any other letter L), else EN or AN
 * for its digits, else NSM when it is only marks, WS when only space, a lone character's own class, or ON.
 */
fun bidiClass(text: String): BidiClass {
    val classes = buildList {
        var i = 0
        while (i < text.length) {
            add(charBidiClass(Utf16.codePointAt(text, i)))
            i += Utf16.charCount(text, i)
        }
    }
    return classes.firstOrNull { it == BidiClass.L || it == BidiClass.R || it == BidiClass.AL }
        ?: classes.firstOrNull { it == BidiClass.EN || it == BidiClass.AN }
        ?: when {
            classes.isEmpty() -> BidiClass.ON
            classes.all { it == BidiClass.NSM } -> BidiClass.NSM
            classes.all { it == BidiClass.WS } -> BidiClass.WS
            classes.size == 1 -> classes[0]
            else -> BidiClass.ON
        }
}

/**
 * UAX #9 over a line's words or glyphs, each one class (2.3): W1 to W7, N1, N2, I1 and I2, the paragraph [rtl] or not,
 * with no explicit embeddings, so the whole line is one isolating run sequence.
 */
fun bidiLevels(classes: List<BidiClass>, rtl: Boolean): IntArray {
    val sos = if (rtl) BidiClass.R else BidiClass.L
    val t = classes.toMutableList()
    var previous = sos
    for (i in t.indices) {
        if (t[i] == BidiClass.NSM) t[i] = previous
        previous = t[i]
    }
    var strong = sos
    for (i in t.indices) {
        when (t[i]) {
            BidiClass.L, BidiClass.R, BidiClass.AL -> strong = t[i]
            BidiClass.EN -> if (strong == BidiClass.AL) t[i] = BidiClass.AN
            else -> Unit
        }
    }
    for (i in t.indices) if (t[i] == BidiClass.AL) t[i] = BidiClass.R
    for (i in 1 until t.size - 1) {
        if (t[i] == BidiClass.ES && t[i - 1] == BidiClass.EN && t[i + 1] == BidiClass.EN) {
            t[i] = BidiClass.EN
        } else if (t[i] == BidiClass.CS && t[i - 1] == t[i + 1] && (t[i - 1] == BidiClass.EN || t[i - 1] == BidiClass.AN)) {
            t[i] = t[i - 1]
        }
    }
    var i = 0
    while (i < t.size) {
        if (t[i] != BidiClass.ET) {
            i++
            continue
        }
        var j = i
        while (j < t.size && t[j] == BidiClass.ET) j++
        if ((i > 0 && t[i - 1] == BidiClass.EN) || (j < t.size && t[j] == BidiClass.EN)) for (k in i until j) t[k] = BidiClass.EN
        i = j
    }
    for (k in t.indices) if (t[k] == BidiClass.ES || t[k] == BidiClass.ET || t[k] == BidiClass.CS) t[k] = BidiClass.ON
    strong = sos
    for (k in t.indices) {
        when (t[k]) {
            BidiClass.L, BidiClass.R -> strong = t[k]
            BidiClass.EN -> if (strong == BidiClass.L) t[k] = BidiClass.L
            else -> Unit
        }
    }
    i = 0
    while (i < t.size) {
        if (t[i] != BidiClass.WS && t[i] != BidiClass.ON) {
            i++
            continue
        }
        var j = i
        while (j < t.size && (t[j] == BidiClass.WS || t[j] == BidiClass.ON)) j++
        // EN and AN count as R here (N1); with no match, the paragraph's direction (N2).
        val before = if (i == 0) sos else if (t[i - 1] == BidiClass.L) BidiClass.L else BidiClass.R
        val after = if (j == t.size) sos else if (t[j] == BidiClass.L) BidiClass.L else BidiClass.R
        for (k in i until j) t[k] = if (before == after) before else sos
        i = j
    }
    return IntArray(t.size) {
        when {
            !rtl && t[it] == BidiClass.R -> 1
            !rtl -> if (t[it] == BidiClass.EN || t[it] == BidiClass.AN) 2 else 0
            else -> if (t[it] == BidiClass.R) 1 else 2
        }
    }
}

/** UAX #9's L2: the order to show items with these levels in, reversing runs from the highest level down to the lowest odd one. */
fun visualOrder(levels: IntArray): IntArray {
    val order = IntArray(levels.size) { it }
    if (levels.isEmpty()) return order
    val lowest = levels.min().let { if (it % 2 == 0) it + 1 else it }
    for (level in levels.max() downTo lowest) {
        var i = 0
        while (i < order.size) {
            if (levels[order[i]] < level) {
                i++
                continue
            }
            var j = i
            while (j < order.size && levels[order[j]] >= level) j++
            order.reverse(i, j)
            i = j
        }
    }
    return order
}

/** A page's words in reading order, the order [PageWords] counts them in. */
val PageText.words: List<Word> get() = lines.flatMap { it.words }

/** A selection, or a highlight's spot on a PDF (2.2's `Spot.PageWords`). Stub (S2b red). */
data class PageWords(val startPage: Int, val startWord: Int, val endPage: Int, val endWord: Int) {
    fun holds(page: Int, word: Int): Boolean = false

    fun toJson(): JsonObject = JsonObject(emptyMap())

    companion object {
        fun between(a: Pair<Int, Int>, b: Pair<Int, Int>): PageWords = PageWords(a.first, a.second, b.first, b.second)

        fun of(json: JsonObject): PageWords? = null
    }
}

/** 2.2's quote, as shown. Stub (S2b red). */
data class TextQuote(val exact: String, val prefix: String, val suffix: String) {
    fun toJson(): JsonObject = JsonObject(emptyMap())

    companion object {
        fun of(json: JsonObject): TextQuote? = null
    }
}

fun selectedText(pages: Map<Int, PageText>, range: PageWords): String = ""

fun textQuote(pages: Map<Int, PageText>, range: PageWords): TextQuote = TextQuote("", "", "")

fun selectionBoxes(page: PageText, range: PageWords): List<TextBox> = emptyList()

data class Handle(val page: Int, val x: Float, val top: Float, val bottom: Float)

fun handlesOf(pages: Map<Int, PageText>, range: PageWords): Pair<Handle?, Handle?> = null to null

fun wordAt(page: PageText, x: Float, y: Float): Int? = null

data class SearchHit(val page: Int, val startWord: Int, val endWord: Int)

fun searched(pages: Collection<PageText>, query: String): List<SearchHit> = emptyList()

data class ReAnchored(val spot: PageWords, val step: Int)

fun reanchored(quote: TextQuote, spot: PageWords, pages: Map<Int, PageText>): ReAnchored? = null

const val QUOTE_CHARS: Int = 2_000

/** One code point's bidi class: UnicodeData's for the Arabic block's exceptions, KJB's table for marks and letters. */
private fun charBidiClass(cp: Int): BidiClass = when {
    classOf(cp) == CharClass.MARK -> BidiClass.NSM
    cp in 0x0660..0x0669 || cp == 0x066B || cp == 0x066C || cp in 0x0600..0x0605 || cp == 0x06DD -> BidiClass.AN
    cp in '0'.code..'9'.code || cp in 0x06F0..0x06F9 || cp == 0x00B2 || cp == 0x00B3 || cp == 0x00B9 || cp == 0x2070 || cp in 0x2074..0x2079 || cp in 0x2080..0x2089 -> BidiClass.EN
    cp == 0x060C -> BidiClass.CS
    cp == 0x066A || cp == 0x0609 || cp == 0x060A -> BidiClass.ET
    cp == 0x0606 || cp == 0x0607 || cp == 0x060E || cp == 0x060F || cp == 0x06DE || cp == 0x06E9 -> BidiClass.ON
    cp in 0x0600..0x07BF || cp in 0x0860..0x08FF || cp in 0xFB50..0xFDFF || cp in 0xFE70..0xFEFF -> BidiClass.AL
    cp in 0x0590..0x05FF || cp in 0x07C0..0x085F || cp in 0xFB1D..0xFB4F || cp in 0x10800..0x10FFF || cp in 0x1E800..0x1EFFF -> BidiClass.R
    classOf(cp) == CharClass.LETTER -> BidiClass.L
    cp == '+'.code || cp == '-'.code || cp == 0x2212 -> BidiClass.ES
    cp == '#'.code || cp == '$'.code || cp == '%'.code || cp in 0x00A2..0x00A5 || cp == 0x00B0 || cp == 0x00B1 || cp in 0x2030..0x2034 || cp in 0x20A0..0x20CF -> BidiClass.ET
    cp == ','.code || cp == '.'.code || cp == '/'.code || cp == ':'.code || cp == 0x00A0 || cp == 0x202F || cp == 0x2044 -> BidiClass.CS
    cp == ' '.code || cp == 0x09 || cp in 0x2000..0x200A || cp == 0x3000 || cp == 0x2028 -> BidiClass.WS
    else -> BidiClass.ON
}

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
