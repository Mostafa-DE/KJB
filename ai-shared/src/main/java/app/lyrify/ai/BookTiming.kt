package app.lyrify.ai

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.max
import kotlin.math.min

/** The numbers of book timing, as lyrify-bench R1 froze them (r1/FREEZE.json): [BookTiming.FROZEN] is the one in use. */
data class BookParams(
    /** Where the numbers come from. */
    val source: String,
    /** The skip states' costs ([Ctc.skipAlign]). */
    val skip: Ctc.SkipCosts,
    /** A part is aligned this much audio at a time. */
    val sliceSec: Double,
    /** A slice owns the words it placed before its last [overlapSec]; the next slice starts at the last one's end. */
    val overlapSec: Double,
    /** A slice's text: [wordsPerSec] words per second of slice, plus [extraWords], from the first word not yet owned. */
    val wordsPerSec: Double,
    val extraWords: Int,
)

/**
 * A book's text timed on its audio, one part (file) at a time: lyrify-bench R1's candidate B (r1lib/candidates.py
 * `run_b` and `output`), ported line by line. Slices of the part's emissions are aligned to the words after the last
 * owned one with [Ctc.skipAlign], so audio that is not in the text (an intro, music, a skipped passage) goes to a skip
 * state instead of moving the words. The confidence threshold is 0, so every timed sentence in the rising chain is sure;
 * E1 and E3 are off.
 */
object BookTiming {
    val FROZEN: BookParams = BookParams(
        source = "B-4-10-e1, lyrify-bench r1-freeze-1 (bench 372d6928)",
        skip = Ctc.SkipCosts(frame = -4.0, edge = -1.0, word = -10.0, freeEnd = true),
        sliceSec = 300.0,
        overlapSec = 5.0,
        wordsPerSec = 4.5,
        extraWords = 50,
    )

    /** Where a part's next slice starts: its first frame and first word. A checkpoint: [part] goes on from it. */
    data class Cursor(val frame: Int, val word: Int)

    /** A word's first frame and end frame in its part. */
    data class WordTime(val start: Int, val end: Int)

    /** The timed words a slice owns, by index in the part's words, and where the next slice starts; [final] when the part ends in it. */
    data class Slice(val words: Map<Int, WordTime>, val next: Cursor, val final: Boolean = false)

    /** A sentence's first word's start, its last timed word's end and each word's start (null: not timed), in frames. */
    data class SentenceTime(val start: Int, val end: Int, val wordStarts: List<Int?>)

    /** When a sentence lights, and whether it is sure (else rough). */
    data class Lit(val startMs: Long, val sure: Boolean)

    /** A part's emissions: frames [from] until [to], fewer at the part's end. Asked in rising order. */
    fun interface Frames {
        fun get(from: Int, to: Int): Emissions
    }

    /**
     * [Ctc.wholeSong]'s emissions of a part whose 16 kHz mono audio comes from [read] (up to count samples into the array
     * from offset; 0 once it has ended), made a window at a time by [model], so the part is never held whole. Windows
     * whose kept frames all lie before the first frame asked for are read but not run (a resume); a full window must give
     * at least [Ctc.SONG_TRIM_FRAMES] + [Ctc.SONG_HOP_FRAMES] frames (wav2vec2 gives 1499). After an exact seek to
     * [seekFrame], [read] starts at window [startWindow]'s first sample and the stream at that window.
     */
    class Stream(
        private val read: (FloatArray, Int, Int) -> Int,
        private val model: (FloatArray) -> Emissions,
        startWindow: Int = 0,
    ) : Frames {
        private val samples = Floats(Rates.SPEECH)
        private val chunk = FloatArray(Rates.SPEECH)
        private var samplesFrom = Math.rint(startWindow * Ctc.SONG_HOP_SEC * Rates.SPEECH).toLong()
        private var ended = false
        private var window = startWindow
        private var done = false
        private var kept = ArrayList<Emissions>()
        private var keptFrom = 0
        private var keptFrames = 0

        override fun get(from: Int, to: Int): Emissions {
            require(from >= keptFrom) { "frame $from asked after $keptFrom" }
            while (!done && keptFrom + keptFrames < to) next(from)
            val all = Emissions.concat(kept).slice(from - keptFrom, keptFrames)
            kept = arrayListOf(all)
            keptFrom = from
            keptFrames = all.frames
            return all.slice(0, to - from)
        }

        private fun next(firstAsked: Int) {
            val startSec = window * Ctc.SONG_HOP_SEC
            val w0 = Math.rint(startSec * Rates.SPEECH).toLong()
            val w1 = Math.rint((startSec + Ctc.SONG_WINDOW_SEC) * Rates.SPEECH).toLong()
            while (!ended && samplesFrom + samples.size <= w1) {
                val n = read(chunk, 0, chunk.size)
                if (n <= 0) ended = true else samples.addAll(chunk, 0, n)
            }
            val total = samplesFrom + samples.size
            val last = ended && Ctc.lastWindow(startSec, total.toDouble() / Rates.SPEECH)
            val nextKept = (window + 1) * Ctc.SONG_HOP_FRAMES + Ctc.SONG_TRIM_FRAMES
            if (kept.isEmpty() && !last && nextKept <= firstAsked) {
                keptFrom = nextKept
            } else if (total > w0) {
                if (kept.isEmpty()) keptFrom = if (window == 0) 0 else window * Ctc.SONG_HOP_FRAMES + Ctc.SONG_TRIM_FRAMES
                val x = samples.data.copyOfRange((w0 - samplesFrom).toInt(), (min(total, w1) - samplesFrom).toInt())
                val part = Ctc.keptFrames(model(x), window, last)
                kept += part
                keptFrames += part.frames
            }
            val drop = (Math.rint((startSec + Ctc.SONG_HOP_SEC) * Rates.SPEECH).toLong() - samplesFrom).coerceIn(0L, samples.size.toLong()).toInt()
            samples.drop(drop)
            samplesFrom += drop
            window++
            done = last
        }
    }

    /**
     * The window a resume from [frame] starts its [Stream] at: the hop one before the first window that keeps [frame], so
     * that window settles the resampler and is read but not run.
     */
    fun startWindow(frame: Int): Int = max(0, (frame - Ctc.SONG_TRIM_FRAMES) / Ctc.SONG_HOP_FRAMES - 1)

    /** Where in the part's 44.1 kHz audio ([MixDecoder.seek]) window [startWindow] starts. */
    fun seekFrame(startWindow: Int): Long = Math.rint(startWindow * Ctc.SONG_HOP_SEC * Rates.MIX).toLong()

    /**
     * One slice: [emissions] are the part's frames from [at] (the whole slice), [words] the part's words, each one word
     * as [Ctc.wordsOf] gives it; [final] when the part ends in this slice, which then owns every word left, or with [owns]
     * false (the part's end in the text is not known) only the words it reaches. No times when the trellis is past [budget].
     */
    fun slice(
        emissions: Emissions,
        words: List<String>,
        at: Cursor,
        final: Boolean,
        owns: Boolean = true,
        params: BookParams = FROZEN,
        budget: Ctc.Budget = Ctc.Budget(),
        progress: Progress = Progress { _, _ -> },
    ): Slice {
        val f0 = at.frame
        val f1 = f0 + emissions.frames
        val w0 = at.word
        val w1 = if (final && owns) words.size else min(words.size, w0 + (params.wordsPerSec * params.sliceSec).toInt() + params.extraWords)
        requireWords(words, w0, w1)
        val ws = words.subList(w0, w1)
        val target = Ctc.encode(ws)
        val first = target.firstTokenOfLine.map { checkNotNull(it) }
        val spans = Ctc.skipAlign(emissions, target.tokens, params.skip, budget, progress) ?: return Slice(emptyMap(), Cursor(f1, w0))
        val starts = IntArray(target.tokens.size) { -1 }
        val ends = IntArray(target.tokens.size) { -1 }
        for (span in spans) if (span.pos >= 0) {
            starts[span.pos] = f0 + span.start
            ends[span.pos] = f0 + span.end
        }
        val cut = if (final) f1 else f1 - (params.overlapSec / Ctc.FRAME_SEC).toInt()
        val own = ws.indices.filter { starts[first[it]] in 0 until cut }
        if (own.isEmpty()) return Slice(emptyMap(), Cursor(f1, w0))
        val lastOwn = if (final && owns) ws.lastIndex else own.last()
        val times = (0..lastOwn).filter { starts[first[it]] >= 0 }.associate { k ->
            val start = starts[first[k]]
            val end = ends[first[k] + ws[k].length - 1]
            w0 + k to WordTime(start, if (end >= 0) end else start + 1)
        }
        return Slice(times, Cursor(max(f0 + 1, times[w0 + own.last()]?.end ?: f1), w0 + lastOwn + 1), final && false)
    }

    /**
     * Every slice of one part from [from]: [words] as [slice] takes them, [frames] the part's emissions. [checkpoint]
     * hears each slice as it ends; [progress] hears the aligner and may throw to stop it. No slice goes past [until] (a
     * run's quota): the one that reaches it is the run's last, cut there, not the part's. Its last slice owns every word
     * left, or with [owns] false only those it reaches. The words timed from [from].
     */
    fun part(
        words: List<String>,
        frames: Frames,
        from: Cursor = Cursor(0, 0),
        params: BookParams = FROZEN,
        budget: Ctc.Budget = Ctc.Budget(),
        progress: Progress = Progress { _, _ -> },
        until: Int = Int.MAX_VALUE,
        owns: Boolean = true,
        checkpoint: (Slice) -> Unit = {},
    ): Map<Int, WordTime> {
        requireWords(words, 0, words.size)
        val sliceFrames = (params.sliceSec / Ctc.FRAME_SEC).toInt()
        val times = HashMap<Int, WordTime>()
        var at = from
        while (at.word < words.size && at.frame < until) {
            val n = min(sliceFrames, until - at.frame)
            // One frame more than a slice: the slice is the part's last when it is not there.
            val got = frames.get(at.frame, at.frame + n + 1)
            if (got.frames == 0) break
            val final = got.frames <= n
            val slice = slice(if (final) got else got.slice(0, n), words, at, final, owns, params, budget, progress)
            times += slice.words
            checkpoint(slice)
            if (final || at.frame + n >= until) break
            at = slice.next
        }
        return times
    }

    private fun requireWords(words: List<String>, from: Int, to: Int) {
        for (i in from until to) require(Ctc.wordsOf(words[i]) == listOf(words[i])) { "word $i is not one encoder word" }
    }

    /** Each sentence's times from its words' ([wordCounts]: words per sentence, in order); null when its first word has no time. */
    fun sentences(wordCounts: List<Int>, times: Map<Int, WordTime>): List<SentenceTime?> {
        var at = 0
        return wordCounts.map { count ->
            val words = at until at + count
            at += count
            val first = words.firstOrNull()?.let { times[it] } ?: return@map null
            SentenceTime(first.start, words.mapNotNull { times[it]?.end }.max(), words.map { times[it]?.start })
        }
    }

    /**
     * When each sentence lights ([textLengths]: its text's length in code points): timed starts that break the order
     * (not in the longest rising chain) lose their time, untimed sentences light between their timed neighbours by text
     * length (before the first one at its time, after the last one at its time), and a light never moves back. Sure when
     * timed and in the chain. Empty when no sentence is timed.
     */
    fun lit(times: List<SentenceTime?>, textLengths: List<Int>): List<Lit> {
        require(times.size == textLengths.size) { "${times.size} sentences, ${textLengths.size} lengths" }
        val n = textLengths.size
        val sec = times.map { it?.let { t -> t.start * Ctc.FRAME_SEC } }
        // The longest chain rising in both sentence and ms, as candidates.lis_pairs finds it.
        val cands = (0 until n).mapNotNull { i -> sec[i]?.let { i to Math.rint(it * 1000).toLong() } }
            .sortedWith(compareBy<Pair<Int, Long>>({ it.second }, { -it.first }))
        val tails = ArrayList<Int>()
        val tailsAt = ArrayList<Int>()
        val prev = IntArray(cands.size)
        cands.forEachIndexed { k, (i, _) ->
            val p = tails.binarySearch(i).let { if (it < 0) -(it + 1) else it }
            if (p == tails.size) {
                tails += i
                tailsAt += k
            } else {
                tails[p] = i
                tailsAt[p] = k
            }
            prev[k] = if (p > 0) tailsAt[p - 1] else -1
        }
        val keep = HashSet<Int>()
        var k = tailsAt.lastOrNull() ?: -1
        while (k >= 0) {
            keep += cands[k].first
            k = prev[k]
        }
        val known = keep.sorted()
        if (known.isEmpty()) return emptyList()
        val pos = LongArray(n + 1).also { p -> for (i in 0 until n) p[i + 1] = p[i] + textLengths[i] + 1 }
        var lit = 0.0
        return (0 until n).map { i ->
            val b = known.binarySearch(i)
            val t = when {
                b >= 0 -> sec[i]!!
                -(b + 1) == 0 -> sec[known.first()]!!
                -(b + 1) == known.size -> sec[known.last()]!!
                else -> {
                    val a = known[-(b + 1) - 1]
                    val c = known[-(b + 1)]
                    sec[a]!! + (pos[i] - pos[a]).toDouble() / (pos[c] - pos[a]).toDouble() * (sec[c]!! - sec[a]!!)
                }
            }
            val rounded = BigDecimal(max(t, lit)).setScale(3, RoundingMode.HALF_EVEN)
            lit = rounded.toDouble()
            Lit(rounded.movePointRight(3).toLong(), i in keep)
        }
    }
}
