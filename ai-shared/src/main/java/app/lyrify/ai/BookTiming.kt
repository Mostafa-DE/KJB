package app.lyrify.ai

/** The numbers of book timing, as lyrify-bench R1 froze them (r1/FREEZE.json): [BookTiming.FROZEN] is the one in use. */
data class BookParams(
    val source: String,
    val skip: Ctc.SkipCosts,
    val sliceSec: Double,
    val overlapSec: Double,
    val wordsPerSec: Double,
    val extraWords: Int,
)

object BookTiming {
    val FROZEN: BookParams = BookParams("", Ctc.SkipCosts(), 0.0, 0.0, 0.0, 0)

    data class Cursor(val frame: Int, val word: Int)

    data class WordTime(val start: Int, val end: Int)

    data class Slice(val words: Map<Int, WordTime>, val next: Cursor)

    data class SentenceTime(val start: Int, val end: Int, val wordStarts: List<Int?>)

    data class Lit(val startMs: Long, val sure: Boolean)

    fun interface Frames {
        fun get(from: Int, to: Int): Emissions
    }

    class Stream(private val read: (FloatArray, Int, Int) -> Int, private val model: (FloatArray) -> Emissions) : Frames {
        override fun get(from: Int, to: Int): Emissions = Emissions(0, Ctc.CLASSES, DoubleArray(0))
    }

    fun slice(
        emissions: Emissions,
        words: List<String>,
        at: Cursor,
        final: Boolean,
        params: BookParams = FROZEN,
        budget: Ctc.Budget = Ctc.Budget(),
        progress: Progress = Progress { _, _ -> },
    ): Slice = Slice(emptyMap(), at)

    fun part(
        words: List<String>,
        frames: Frames,
        from: Cursor = Cursor(0, 0),
        params: BookParams = FROZEN,
        budget: Ctc.Budget = Ctc.Budget(),
        progress: Progress = Progress { _, _ -> },
        checkpoint: (Slice) -> Unit = {},
    ): Map<Int, WordTime> = emptyMap()

    fun sentences(wordCounts: List<Int>, times: Map<Int, WordTime>): List<SentenceTime?> = wordCounts.map { null }

    fun lit(times: List<SentenceTime?>, textLengths: List<Int>): List<Lit> = emptyList()
}
