package app.lyrify.stats

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** T-I2-2 runs the app's own statements: SqlRowsTest's copy of them is every table LyricsIndex.kt makes its index with. */
class LyricsIndexStatementsTest {
    @Test
    fun `the lyrics index statements SqlRowsTest runs are LyricsIndex_kt's own and all of them`() {
        val source = File("../app/src/main/java/app/lyrify/library/search/LyricsIndex.kt").readText()
        val made = Regex("""db\.execSQL\("(CREATE (?:[^"\\]|\\.)*)"\)""").findAll(source).map { it.groupValues[1].replace("\\\"", "\"") }.toList()
        assertEquals(LYRICS_INDEX, made)
    }
}
