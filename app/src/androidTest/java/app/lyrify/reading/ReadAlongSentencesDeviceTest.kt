package app.lyrify.reading

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.zip.GZIPInputStream

/**
 * ReadAlongSentencesTest on the phone's own `android.icu`, which may differ from Robolectric's android-all: the same
 * bench fixture (book_sentences.json.gz), each paragraph one page.
 */
@RunWith(AndroidJUnit4::class)
class ReadAlongSentencesDeviceTest {
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets

    @Test
    fun everyFixtureParagraphSplitsIntoTheBenchSentences() {
        val paragraphs = assets.open("reading/book_sentences.json.gz").use { stream ->
            Json.parseToJsonElement(GZIPInputStream(stream).reader().readText()).jsonObject.getValue("paragraphs").jsonArray
        }
        val misses = ArrayList<String>()
        paragraphs.forEachIndexed { n, item ->
            val words = item.jsonArray[0].jsonPrimitive.content.split(' ')
            val ends = item.jsonArray[1].jsonArray.map { it.jsonPrimitive.int }
            val starts = words.runningFold(0) { at, word -> at + word.length + 1 }
            val expected = ends.zip(listOf(0) + ends).mapNotNull { (end, from) ->
                val inside = words.indices.filter { starts[it] in from until end }
                if (inside.isEmpty()) null else PageWords(n, inside.first(), n, inside.last())
            }
            val page = PageText(
                n, 1f, 1f, 0, PageSource.TEXT, "pdf",
                lines = listOf(TextLine(TextDir.LTR, TextBox(0f, 0f, 1f, 1f), words.map { Word(it, TextBox(0f, 0f, 1f, 1f), 0) })),
            )
            val got = ReadAlongText.sentences(listOf(page))
            if (got != expected) misses += "paragraph $n: $expected, got $got"
        }
        assertEquals(emptyList<String>(), misses.take(5))
    }
}
