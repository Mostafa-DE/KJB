package app.lyrify.reading

import app.lyrify.NormalForm
import app.lyrify.normalize
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.abs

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

/**
 * A selection, or a highlight's spot on a PDF (2.2's `Spot.PageWords`): from word [startWord] of page [startPage] to
 * word [endWord] of page [endPage], both in it, each word by its place in its page's [words].
 */
data class PageWords(val startPage: Int, val startWord: Int, val endPage: Int, val endWord: Int) {
    /** Whether word [word] of page [page] is in it. */
    fun holds(page: Int, word: Int): Boolean =
        (page > startPage || page == startPage && word >= startWord) && (page < endPage || page == endPage && word <= endWord)

    fun toJson(): JsonObject = JsonObject(
        mapOf("type" to JsonPrimitive(SPOT_TYPE), "startPage" to JsonPrimitive(startPage), "startWord" to JsonPrimitive(startWord), "endPage" to JsonPrimitive(endPage), "endWord" to JsonPrimitive(endWord)),
    )

    companion object {
        /** The words from [a] to [b] (each a page and a word), whichever comes first in reading order. */
        fun between(a: Pair<Int, Int>, b: Pair<Int, Int>): PageWords =
            if (a.first < b.first || a.first == b.first && a.second <= b.second) PageWords(a.first, a.second, b.first, b.second) else PageWords(b.first, b.second, a.first, a.second)

        /** A stored spot of this kind; null for another kind, which stays as it came. */
        fun of(json: JsonObject): PageWords? {
            if ((json["type"] as? JsonPrimitive)?.contentOrNull != SPOT_TYPE) return null
            val n = listOf("startPage", "startWord", "endPage", "endWord").map { (json[it] as? JsonPrimitive)?.intOrNull ?: return null }
            return PageWords(n[0], n[1], n[2], n[3])
        }
    }
}

/** 2.2's quote, as shown (logical order, marks, case and punctuation kept): the words, and up to 32 chars either side. */
data class TextQuote(val exact: String, val prefix: String, val suffix: String) {
    fun toJson(): JsonObject = JsonObject(mapOf("exact" to JsonPrimitive(exact), "prefix" to JsonPrimitive(prefix), "suffix" to JsonPrimitive(suffix)))

    companion object {
        fun of(json: JsonObject): TextQuote? = (json["exact"] as? JsonPrimitive)?.contentOrNull?.let { exact ->
            TextQuote(exact, (json["prefix"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (json["suffix"] as? JsonPrimitive)?.contentOrNull.orEmpty())
        }
    }
}

/** [range]'s words on [pages] (by page number) as shown, in logical order, a space between: 4.4's Copy and Share. */
fun selectedText(pages: Map<Int, PageText>, range: PageWords): String =
    (range.startPage..range.endPage).flatMap { n -> pages[n]?.words.orEmpty().filterIndexed { i, _ -> range.holds(n, i) } }.joinToString(" ") { it.text }

/** 2.2's quote of [range] on [pages]: its words as shown, at most [QUOTE_CHARS], and up to 32 chars of the words before and after. */
fun textQuote(pages: Map<Int, PageText>, range: PageWords): TextQuote {
    val near = (range.startPage - 1..range.endPage + 1).flatMap { n -> pages[n]?.words.orEmpty().mapIndexed { i, word -> Triple(n, i, word.text) } }
    val before = near.filter { (n, i) -> n < range.startPage || n == range.startPage && i < range.startWord }
    val after = near.filter { (n, i) -> n > range.endPage || n == range.endPage && i > range.endWord }
    return TextQuote(selectedText(pages, range).take(QUOTE_CHARS), before.joinToString(" ") { it.third }.takeLast(CONTEXT_CHARS), after.joinToString(" ") { it.third }.take(CONTEXT_CHARS))
}

/** 4.4's paint of [range] on [page]: per line, one box over each visual run of its selected words. */
fun selectionBoxes(page: PageText, range: PageWords): List<TextBox> {
    var first = 0
    return page.lines.flatMap { line ->
        val at = first.also { first += line.words.size }
        visualRuns(line) { range.holds(page.page, at + it) }.map { run -> run.map { line.words[it].box }.reduce(::joined) }
    }
}

/** A selection handle (4.4): on page [page] at [x], beside its run from [top] to [bottom], shares of the page. */
data class Handle(val page: Int, val x: Float, val top: Float, val bottom: Float)

/**
 * [range]'s two handles on [pages] (4.4): each at the outer edge of its word's visual run of selected words on its line,
 * the start on the line's leading side and the end on its trailing side, so "Hello مرحبا" and "مرحبا Hello" put both on
 * the run's ends. Null for a word not read.
 */
fun handlesOf(pages: Map<Int, PageText>, range: PageWords): Pair<Handle?, Handle?> {
    fun handle(page: Int, word: Int, start: Boolean): Handle? {
        val text = pages[page] ?: return null
        var first = 0
        for (line in text.lines) {
            val at = first.also { first += line.words.size }
            if (word - at !in line.words.indices) continue
            val box = visualRuns(line) { range.holds(page, at + it) }.firstOrNull { word - at in it }?.map { line.words[it].box }?.reduce(::joined) ?: return null
            val left = start == (line.paragraphDir == TextDir.LTR)
            return Handle(page, if (left) box.left else box.right, box.top, box.bottom)
        }
        return null
    }
    return handle(range.startPage, range.startWord, true) to handle(range.endPage, range.endWord, false)
}

/** The word at ([x], [y]), shares of [page]: on the line nearest the point (a column's own first), the nearest word; null with no words. */
fun wordAt(page: PageText, x: Float, y: Float): Int? {
    var first = 0
    val starts = page.lines.map { line -> first.also { first += line.words.size } }
    val line = page.lines.indices.filter { page.lines[it].words.isNotEmpty() }
        .minByOrNull { page.lines[it].box.let { box -> gap(y, box.top, box.bottom) + gap(x, box.left, box.right) } } ?: return null
    val words = page.lines[line].words
    return starts[line] + words.indices.minBy { gap(x, words[it].box.left, words[it].box.right) }
}

/** A search hit (4.5): words [startWord] to [endWord] of page [page]. */
data class SearchHit(val page: Int, val startWord: Int, val endWord: Int)

/** 4.5: each place [query] is on [pages], folded both sides, so "اسلام" finds "إسلام" and its vocalized forms; in page order. */
fun searched(pages: Collection<PageText>, query: String): List<SearchHit> {
    val wanted = foldText(query).text.trim()
    if (wanted.isEmpty()) return emptyList()
    return pages.sortedBy { it.page }.flatMap { page ->
        val book = BookIndex(listOf(page))
        book.hits(wanted).map { book.spot(it, it + wanted.length - 1).let { spot -> SearchHit(page.page, spot.startWord, spot.endWord) } }
    }
}

/** 3.3's outcome: where the highlight is in this text and by which step, 1 (kept), 2 (found) or 3 (fuzzy). */
data class ReAnchored(val spot: PageWords, val step: Int)

/**
 * 3.3 on [pages], compared on folded text both sides: 1. the words at [spot] fold to [quote]'s; 2. its exact text is in
 * the text once, or several times and the best folded prefix and suffix match wins, then the nearest to [spot]; 3. within
 * 3 pages of [spot], its first and last 32 folded chars each match with at most 8 edits (Sellers' approximate match, the
 * DP Bitap computes in bits, which also gives where a match starts) and the whole by banded edit distance with at most
 * one edit in 4 chars. Null is step 4: not found, kept and readable as shown.
 */
fun reanchored(quote: TextQuote, spot: PageWords, pages: Map<Int, PageText>): ReAnchored? {
    val exact = foldText(quote.exact).text.trim()
    if (exact.isEmpty()) return null
    if (foldText(selectedText(pages, spot)).text.trim() == exact) return ReAnchored(spot, 1)
    val book = BookIndex(pages.values.sortedBy { it.page })
    val hits = book.hits(exact)
    if (hits.isNotEmpty()) {
        val prefix = foldText(quote.prefix).text.trim()
        val suffix = foldText(quote.suffix).text.trim()
        val text = book.folded.text
        // How many folded chars of the prefix end just before a hit, and of the suffix start just after it.
        val before = { at: Int ->
            var i = at - 1
            while (i >= 0 && text[i] == ' ') i--
            var n = 0
            while (n < prefix.length && i - n >= 0 && text[i - n] == prefix[prefix.length - 1 - n]) n++
            n
        }
        val after = { at: Int ->
            var i = at + exact.length
            while (i < text.length && text[i] == ' ') i++
            var n = 0
            while (n < suffix.length && i + n < text.length && text[i + n] == suffix[n]) n++
            n
        }
        val best = hits.maxWith(compareBy<Int> { before(it) + after(it) }.thenByDescending { distance(book.spot(it, it), spot) })
        return ReAnchored(book.spot(best, best + exact.length - 1), 2)
    }
    val from = book.at(spot.startPage - FUZZY_PAGES)
    val to = book.at(spot.endPage + FUZZY_PAGES + 1)
    val near = book.at(spot.startPage)
    val head = exact.take(FUZZY_CHARS)
    val tail = exact.takeLast(FUZZY_CHARS)
    val start = approx(head, book.folded.text, from, to, FUZZY_EDITS, near) ?: return null
    val end = if (exact.length <= FUZZY_CHARS) start else approx(tail, book.folded.text, start.first, minOf(to, start.first + exact.length + exact.length / 4 + FUZZY_EDITS), FUZZY_EDITS, start.first + exact.length - tail.length) ?: return null
    if (banded(exact, book.folded.text.substring(start.first, end.last + 1), exact.length / 4) > exact.length / 4) return null
    return ReAnchored(book.spot(start.first, end.last), 3)
}

/** How far apart two spots' starts are, pages first, for 3.3's "the nearest". */
private fun distance(a: PageWords, b: PageWords): Long = abs(a.startPage - b.startPage) * 1_000_000L + abs(a.startWord - b.startWord)

/** [pages]' words joined by spaces and folded once, each folded char traced back to its page and word. */
private class BookIndex(private val pages: List<PageText>) {
    private val owners = ArrayList<Pair<Int, Int>>()
    private val pageStarts = HashMap<Int, Int>()
    val folded: Folded
    private val sourceWords: List<Int>

    init {
        val text = StringBuilder()
        // Each source char's word: its own, or for the space after it, the same word.
        val wordOf = ArrayList<Int>()
        pages.forEach { page ->
            pageStarts[page.page] = text.length
            page.words.forEachIndexed { i, word ->
                if (text.isNotEmpty()) {
                    text.append(' ')
                    wordOf += owners.size - 1
                }
                owners += page.page to i
                text.append(word.text)
                repeat(word.text.length) { wordOf += owners.size - 1 }
            }
        }
        folded = foldText(text.toString())
        sourceWords = folded.sources.map { wordOf[it] }
    }

    /** Every start of [wanted] in the folded text, not overlapping. */
    fun hits(wanted: String): List<Int> = buildList {
        var at = folded.text.indexOf(wanted)
        while (at >= 0) {
            add(at)
            at = folded.text.indexOf(wanted, at + wanted.length)
        }
    }

    /** The words from folded char [from] to [to], both in, past any space at either end. */
    fun spot(from: Int, to: Int): PageWords {
        var a = from
        var b = to
        while (a < b && folded.text[a] == ' ') a++
        while (b > a && folded.text[b] == ' ') b--
        val first = owners[sourceWords[a]]
        val last = owners[sourceWords[b]]
        return PageWords(first.first, first.second, last.first, last.second)
    }

    /** The first folded char of the first page numbered [page] or later; the end when none is. */
    fun at(page: Int): Int {
        val source = pages.firstOrNull { it.page >= page }?.let { pageStarts.getValue(it.page) } ?: return folded.text.length
        return folded.sources.indexOfFirst { it >= source }.let { if (it < 0) folded.text.length else it }
    }
}

/**
 * Sellers' approximate match of [pattern] in [text] from [from] until [to]: the span (both ends in) matching with the
 * fewest edits, at most [k], ties nearest [near]; null with none.
 */
private fun approx(pattern: String, text: String, from: Int, to: Int, k: Int, near: Int): IntRange? {
    val m = pattern.length
    var cost = IntArray(m + 1) { it }
    var start = IntArray(m + 1) { from }
    var best: IntRange? = null
    var bestCost = k + 1
    for (j in from until to) {
        val nextCost = IntArray(m + 1)
        val nextStart = IntArray(m + 1)
        nextStart[0] = j + 1
        for (i in 1..m) {
            val sub = cost[i - 1] + if (pattern[i - 1] == text[j]) 0 else 1
            val skip = nextCost[i - 1] + 1
            val extra = cost[i] + 1
            when {
                sub <= skip && sub <= extra -> { nextCost[i] = sub; nextStart[i] = start[i - 1] }
                skip <= extra -> { nextCost[i] = skip; nextStart[i] = nextStart[i - 1] }
                else -> { nextCost[i] = extra; nextStart[i] = start[i] }
            }
        }
        cost = nextCost
        start = nextStart
        val found = start[m]..j
        if (cost[m] < bestCost || cost[m] == bestCost && best != null && abs(found.first - near) < abs(best.first - near)) {
            best = found
            bestCost = cost[m]
        }
    }
    return best
}

/** The edit distance of [a] and [b] when it is at most [band], else [band] + 1: only the cells within [band] of the diagonal. */
private fun banded(a: String, b: String, band: Int): Int {
    if (abs(a.length - b.length) > band) return band + 1
    val far = band + 1
    var row = IntArray(b.length + 1) { if (it <= band) it else far }
    for (i in 1..a.length) {
        val next = IntArray(b.length + 1) { far }
        if (i <= band) next[0] = i
        for (j in maxOf(1, i - band)..minOf(b.length, i + band)) {
            next[j] = minOf(row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1, row[j] + 1, next[j - 1] + 1).coerceAtMost(far)
        }
        row = next
    }
    return row[b.length]
}

/** The visual runs of [line]'s words that [selected] holds (by index in the line), each run's indexes in visual order. */
private fun visualRuns(line: TextLine, selected: (Int) -> Boolean): List<List<Int>> {
    val runs = ArrayList<MutableList<Int>>()
    var open = false
    for (i in visualOrder(IntArray(line.words.size) { line.words[it].level })) {
        if (!selected(i)) {
            open = false
            continue
        }
        if (!open) runs += ArrayList<Int>()
        runs.last() += i
        open = true
    }
    return runs
}

private fun joined(a: TextBox, b: TextBox): TextBox = TextBox(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))

/** How far [value] is outside [low] to [high]. */
private fun gap(value: Float, low: Float, high: Float): Float = if (value < low) low - value else if (value > high) value - high else 0f

/** 2.2's caps on a quote: the words, and the context either side. */
const val QUOTE_CHARS: Int = 2_000
private const val CONTEXT_CHARS = 32
private const val SPOT_TYPE = "pageWords"

/** 3.3 step 3: within this many pages of the old spot, the first and last this many folded chars, at most this many edits each. */
private const val FUZZY_PAGES = 3
private const val FUZZY_CHARS = 32
private const val FUZZY_EDITS = 8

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
