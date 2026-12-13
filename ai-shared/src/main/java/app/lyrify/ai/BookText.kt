package app.lyrify.ai

/** A book's text as the aligner reads it (red stub). */
object BookText {
    fun tokens(text: String): List<String> = Ctc.wordsOf(text)

    const val ANCHOR_WORDS: Int = 4
    const val LOCATE_SEC: Double = Ctc.SONG_HOP_SEC + Ctc.SONG_WINDOW_SEC
    const val WINDOW_PAGES: Int = 10

    fun locate(heard: List<String>, text: List<String>, from: Int, to: Int): Int? = null

    fun gap(part: Int, starts: Map<Int, Int>, read: Int): IntRange = 0 until 0

    data class Step(val kind: Kind, val part: Int) {
        enum class Kind { LOCATE, FIRST_SLICE, TIME }
    }

    fun steps(lengthsMs: List<Long>, playing: Int, located: Set<Int>, timed: Set<Int>, sliceMs: Long): List<Step> = emptyList()

    fun firstPage(pages: Int, lengthsMs: List<Long>, playing: Int): Int = 0

    fun heapFits(maxHeapBytes: Long, params: BookParams = BookTiming.FROZEN): Boolean = true
}
