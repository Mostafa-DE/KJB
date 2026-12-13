package app.lyrify.ai

import java.math.BigInteger
import kotlin.math.abs

/**
 * A book's text as the aligner reads it: lyrify-bench R0's spell-out normaliser (corpus.tokens and spell), written from
 * the bench's outputs (ai-shared's book_text.json.gz), not from num2words. Numbers past the decillions stay as they are
 * (their digits then drop out), where the bench would name larger scales.
 */
object BookText {
    /** [text]'s words as [Ctc.wordsOf] gives them, with digits and roman numerals spelled out as a narrator says them. */
    fun tokens(text: String): List<String> = text.split(PIECES).flatMap { Ctc.wordsOf(spell(it).replace(',', ' ')) }

    /** Words per anchor (Q2): a part's start is found by a run of this many of its greedy words. */
    const val ANCHOR_WORDS: Int = 4

    /** A part's audio its start is found on (Q2): its first two windows, kept and reused when the part is timed. */
    const val LOCATE_SEC: Double = Ctc.SONG_HOP_SEC + Ctc.SONG_WINDOW_SEC

    /** Anchors that must agree on a part's start (Q2's dev check: one alone took a LibriVox preamble's book title). */
    const val AGREEING_ANCHORS: Int = 3

    /** Text an earlier anchor may skip before the agreeing ones (a passage not narrated, a bumper). */
    const val SKIPPED_WORDS: Int = 100

    /**
     * Where a part starts in text[[from], [to]) (Q2): each run of [ANCHOR_WORDS] of its greedy words [heard]
     * ([Ctc.greedyWords] of its first [LOCATE_SEC]) found exactly once there is an anchor. The anchor the most later
     * ones agree with (as far on in the text as in the heard words, give or take a quarter), at least
     * [AGREEING_ANCHORS] with itself, is joined to the first anchor at most [SKIPPED_WORDS] more before it, then moved
     * back while the heard words before it are the text's, never before [from]. Null when too few agree.
     */
    fun locate(heard: List<String>, text: List<String>, from: Int, to: Int): Int? {
        val counts = HashMap<List<String>, Int>()
        val firstAt = HashMap<List<String>, Int>()
        for (i in from..to - ANCHOR_WORDS) {
            val run = text.subList(i, i + ANCHOR_WORDS)
            counts.merge(run, 1, Int::plus)
            firstAt.putIfAbsent(run, i)
        }
        val anchors = (0..heard.size - ANCHOR_WORDS).mapNotNull { h ->
            heard.subList(h, h + ANCHOR_WORDS).let { run -> if (counts[run] == 1) h to firstAt.getValue(run) else null }
        }
        val agreeing = anchors.mapIndexed { i, (h, at) ->
            1 + anchors.drop(i + 1).count { (h2, at2) -> at2 > at && abs(at2 - at - (h2 - h)).let { it <= 4 || 4 * it <= h2 - h } }
        }
        val best = agreeing.indices.filter { agreeing[it] >= AGREEING_ANCHORS }.maxByOrNull { agreeing[it] } ?: return null
        val (bestH, bestAt) = anchors[best]
        val (h, at) = anchors.first { (h2, at2) -> h2 <= bestH && bestAt - at2 in 0..bestH - h2 + SKIPPED_WORDS }
        var back = 0
        while (h - back > 0 && at - back > from && heard[h - back - 1] == text[at - back - 1]) back++
        return at - back
    }

    /**
     * The words part [part]'s start is searched in once another part's start is known (B4): after the nearest located
     * start before it (the book's start when there is none) and before the nearest located start after it ([read], the
     * text read so far, when there is none). [starts]: the located starts, by part.
     */
    fun gap(part: Int, starts: Map<Int, Int>, read: Int): IntRange {
        val from = starts.filterKeys { it < part }.maxByOrNull { it.key }?.let { it.value + 1 } ?: 0
        val to = starts.filterKeys { it > part }.minByOrNull { it.key }?.value ?: read
        return from until to
    }

    /** A book job's step (P6): find a part's start, time only its first slice, or time it (the rest of it). */
    data class Step(val kind: Kind, val part: Int) {
        enum class Kind { LOCATE, FIRST_SLICE, TIME }
    }

    /**
     * A job's steps (P6, B4): the parts from [playing] to the last, then back to the first. A part is located before it
     * is timed, and its next part too, since its final slice ends at that start; the first part in that order longer
     * than one slice ([sliceMs]) times its first slice before its next part is located, so the first minutes are not
     * held up. A part whose length is 0 (not measured) counts as short. Parts in [located] are not located again and
     * parts in [timed] not timed again (a resume).
     */
    fun steps(lengthsMs: List<Long>, playing: Int, located: Set<Int>, timed: Set<Int>, sliceMs: Long): List<Step> {
        val found = located.toHashSet()
        var exception = true
        return buildList {
            fun locate(k: Int) {
                if (k < lengthsMs.size && found.add(k)) add(Step(Step.Kind.LOCATE, k))
            }
            for (k in (playing until lengthsMs.size) + (playing - 1 downTo 0)) {
                locate(k)
                val long = lengthsMs[k] > sliceMs
                val first = exception && long
                if (long) exception = false
                if (k in timed) continue
                if (first) add(Step(Step.Kind.FIRST_SLICE, k))
                locate(k + 1)
                add(Step(Step.Kind.TIME, k))
            }
        }
    }

    /** Pages a PDF part's first read covers when its start is searched by the estimate (B3). */
    const val WINDOW_PAGES: Int = 10

    /**
     * The first page of the read that holds part [playing]'s start (B3): the estimate p = floor(N x a / T) for a book of
     * [pages] pages (N), the parts' lengths [lengthsMs] (a, the parts before it; T, all of them), clamped to the book, and
     * two pages before it. 0 when the estimate is unusable: no page count, or a part not measured yet (length 0).
     */
    fun firstPage(pages: Int, lengthsMs: List<Long>, playing: Int): Int {
        if (pages <= 0 || lengthsMs.any { it <= 0 }) return 0
        val p = (pages.toLong() * lengthsMs.take(playing).sum() / lengthsMs.sum()).toInt().coerceIn(0, pages - 1)
        return maxOf(0, p - 2)
    }

    /**
     * S5's heap check with B's numbers (section 6), AiMemory's formula in the add-on: the app's own share (its 32 MiB), a
     * 30 s window of 16 kHz audio and the locate window beside it, three copies of a slice's emissions, the next part's
     * kept emissions and the trellis's byte budget, within [HEAP_SHARE] of [maxHeapBytes] (`Runtime.maxMemory()`). It
     * counts the budget, not a slice's own trellis, so a part that passes never runs out of bytes part way.
     */
    fun heapFits(maxHeapBytes: Long, params: BookParams = BookTiming.FROZEN): Boolean {
        val window = (Ctc.SONG_WINDOW_SEC * Rates.SPEECH).toLong() * Float.SIZE_BYTES
        fun emissions(sec: Double) = Math.round(sec / Ctc.FRAME_SEC) * Ctc.CLASSES * Double.SIZE_BYTES
        val peak = APP_BYTES + 2 * window + 3 * emissions(params.sliceSec) + emissions(LOCATE_SEC) + Ctc.MAX_TRELLIS_BYTES
        return peak <= maxHeapBytes * HEAP_SHARE
    }

    private const val APP_BYTES: Long = 32L shl 20
    private const val HEAP_SHARE: Double = 0.8

    private fun spell(raw: String): String {
        roman(raw)?.let { return cardinal(BigInteger.valueOf(it.toLong())) ?: raw }
        val m = NUMBER.matchEntire(raw) ?: return raw
        val (head, digits, suffix, tail) = m.destructured
        val n = BigInteger(digits.replace(",", ""))
        val words = when {
            suffix in ORDINAL -> ordinal(n)
            n >= YEARS_FROM && n <= YEARS_TO && ',' !in digits -> year(n.toInt())
            else -> cardinal(n)
        } ?: return raw
        // "1820s": eighteen twenties.
        val plural = if (suffix == "s") (if (words.endsWith('y')) words.dropLast(1) + "ie" else words) + "s" else words
        return "$head $plural $tail"
    }

    /** An upper-case roman numeral of 2 or more letters ("IV", "XII."), else null: "I" stays a pronoun. */
    private fun roman(token: String): Int? {
        val core = token.trimEnd('.', ',', ';', ':')
        if (core.length < 2 || !ROMAN.matches(core)) return null
        val values = core.map { ROMAN_VALUES.getValue(it) }
        return values.indices.sumOf { i -> if (i + 1 < values.size && values[i] < values[i + 1]) -values[i] else values[i] }
    }

    private fun cardinal(n: BigInteger): String? {
        if (n.signum() == 0) return "zero"
        val groups = generateSequence(n) { it / THOUSAND }.takeWhile { it.signum() > 0 }.map { (it % THOUSAND).toInt() }.toList()
        if (groups.size > SCALES.size) return null
        val named = groups.withIndex().filter { it.value > 0 }.reversed()
            .map { (scale, value) -> under1000(value) + if (scale > 0) " ${SCALES[scale]}" else "" }
        return if (named.size > 1 && groups[0] in 1..99) named.dropLast(1).joinToString(", ") + " and " + named.last()
        else named.joinToString(", ")
    }

    private fun ordinal(n: BigInteger): String? {
        val words = cardinal(n) ?: return null
        val cut = maxOf(words.lastIndexOf(' '), words.lastIndexOf('-')) + 1
        val last = words.substring(cut)
        return words.substring(0, cut) + (ORDINALS[last] ?: if (last.endsWith('y')) last.dropLast(1) + "ieth" else last + "th")
    }

    /** As a narrator reads a year: "eighteen twenty", "nineteen oh-five", "nineteen hundred", "two thousand and five". */
    private fun year(n: Int): String? {
        if (n in 2000..2009) return cardinal(BigInteger.valueOf(n.toLong()))
        val high = under100(n / 100)
        val low = n % 100
        return when {
            low == 0 -> "$high hundred"
            low < 10 -> "$high oh-${ONES[low]}"
            else -> "$high ${under100(low)}"
        }
    }

    private fun under1000(n: Int): String = when {
        n < 100 -> under100(n)
        n % 100 == 0 -> "${ONES[n / 100]} hundred"
        else -> "${ONES[n / 100]} hundred and ${under100(n % 100)}"
    }

    private fun under100(n: Int): String = when {
        n < 20 -> ONES[n]
        n % 10 == 0 -> TENS[n / 10]
        else -> "${TENS[n / 10]}-${ONES[n % 10]}"
    }

    // Python's \s and \d are Unicode's, as the bench's re module reads them.
    private val PIECES = Regex("""(?U)[\s/–—]+|(?<=\d)-(?=\d)""")
    private val NUMBER = Regex("""(?U)(\D*?)(\d+(?:,\d{3})*)(st|nd|rd|th|s)?(\D*)""")
    private val ROMAN = Regex("M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})")
    private val ROMAN_VALUES = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)
    private val ORDINAL = setOf("st", "nd", "rd", "th")
    private val YEARS_FROM = BigInteger.valueOf(1100)
    private val YEARS_TO = BigInteger.valueOf(2099)
    private val THOUSAND = BigInteger.valueOf(1000)
    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val SCALES = listOf(
        "", "thousand", "million", "billion", "trillion", "quadrillion", "quintillion", "sextillion", "septillion",
        "octillion", "nonillion", "decillion",
    )
    private val ORDINALS = mapOf(
        "one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth",
        "nine" to "ninth", "twelve" to "twelfth",
    )
}
