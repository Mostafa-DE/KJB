package app.lyrify.stats

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The bundled SQLite built for the laptop: SqlRowsTest runs the iPhone's DriverSql on it here. */
internal actual fun testSqlDriver(): SQLiteDriver = BundledSQLiteDriver()

/** T-I2-2 runs the app's own statements: SqlRowsTest's copy of them is what LyricsIndex.kt makes its index with. */
class LyricsIndexStatementsTest {
    @Test
    fun `the lyrics index statements SqlRowsTest runs are LyricsIndex_kt's own`() {
        val source = File("../app/src/main/java/app/lyrify/library/search/LyricsIndex.kt").readText()
        LYRICS_INDEX.forEach { statement -> assertTrue(statement, source.contains("db.execSQL(\"" + statement.replace("\"", "\\\"") + "\")")) }
    }
}
