package app.lyrify.reading

import android.icu.text.BreakIterator
import android.icu.util.ULocale
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Read-along (1b): a PDF part's sentences, the bench's way (lyrify-bench R0's SentSplit.java and booktext.sentences_icu):
 * ICU's sentence breaks for en@ss=standard over the words joined by single spaces, a break after a known abbreviation,
 * a lone letter or initials undone. Each sentence is the words that start in it.
 */
object ReadAlongText {
    fun sentences(pages: List<PageText>): List<PageWords> {
        val places = pages.flatMap { page -> page.words.indices.map { page.page to it } }
        val texts = pages.flatMap { page -> page.words.map { it.text } }
        val text = texts.joinToString(" ")
        val starts = texts.runningFold(0) { at, word -> at + word.length + 1 }
        val breaks = BreakIterator.getSentenceInstance(ULocale("en@ss=standard")).apply { setText(text) }
        val spans = ArrayList<IntArray>()
        var from = 0
        for (end in generateSequence { breaks.next().takeIf { it != BreakIterator.DONE } }) {
            val last = spans.lastOrNull()
            if (last != null && abbreviation(text.substring(last[0], last[1]))) last[1] = end else spans += intArrayOf(from, end)
            from = end
        }
        var word = 0
        return spans.mapNotNull { (_, end) ->
            val first = word
            while (word < places.size && starts[word] < end) word++
            if (word == first) null else PageWords.between(places[first], places[word - 1])
        }
    }

    private fun abbreviation(sentence: String): Boolean {
        val token = ENDS_WITH_DOT.find(sentence.trimEnd())?.groupValues?.get(1)?.lowercase() ?: return false
        return token in ABBREVIATIONS || token.length == 1 && token[0] in 'a'..'z' || INITIALS.matches(token)
    }

    private val ENDS_WITH_DOT = Regex("""([A-Za-z.]+)\.$""")
    private val INITIALS = Regex("""([a-z]\.)+[a-z]""")
    private val ABBREVIATIONS = setOf(
        "mr", "mrs", "ms", "dr", "st", "mt", "jr", "sr", "prof", "rev", "capt", "col", "gen", "lt", "sgt", "hon", "vs",
        "etc", "cf", "no", "vol", "ch", "fig", "messrs", "esq", "e.g", "i.e", "viz", "p", "pp", "ed",
    )
}

/** Read-along's state in the main process. */
object ReadAlong {
    /** Up while a user-started run waits for the models: a running AI night stops after its current step (AiRunEnd.READ_ALONG). */
    val wantsModels = MutableStateFlow(false)
}
