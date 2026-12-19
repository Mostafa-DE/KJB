package app.lyrify.stats

import androidx.sqlite.execSQL
import okio.FileSystem
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * DriverSql's second path to keep a plays.db aside (I2c-a): a valid header over damaged pages, found by SQLite's code at the
 * first statement. Here only: the code is in the bundled driver's error on the iPhone, and not on the JVM host.
 */
class SqlRowsIosTest {
    private val driver = testSqlDriver()
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-sql-ios-${Random.nextLong().toULong()}").also { FileSystem.SYSTEM.createDirectories(it) }

    @AfterTest
    fun deleteFolder() = FileSystem.SYSTEM.deleteRecursively(folder)

    @Test
    fun `a plays db with a valid header and damaged pages is kept aside at the first call and a new one opens`() {
        val file = folder / PlaysSchema.NAME
        driver.open(file.toString()).apply {
            execSQL("CREATE TABLE kept (song TEXT)")
            execSQL("INSERT INTO kept VALUES ('Paper Lantern')")
            close()
        }
        // SQLite's 100-byte header stays; the schema's page after it does not.
        val damaged = FileSystem.SYSTEM.read(file) { readByteArray() }.also { bytes -> for (at in 100 until bytes.size) bytes[at] = (at * 31 + 7).toByte() }
        FileSystem.SYSTEM.write(file) { write(damaged) }
        val logged = ArrayList<String>()
        val kept = DriverSql(driver, file.toString(), FileSystem.SYSTEM, { NOW }, folder, { logged += it })

        val thrown = runCatching { kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(NOW, InteractionKind.SEARCH, 180))) }.exceptionOrNull()
        assertEquals(null, thrown?.toString())
        assertContentEquals(damaged, FileSystem.SYSTEM.read(folder / "plays-unreadable-$NOW.db") { readByteArray() })
        assertEquals(listOf("plays: plays.db unreadable, kept aside"), logged)
        assertEquals(1, buildList { kept.query("SELECT at FROM interactions", emptyArray()) { add(it.number(0)) } }.size)
    }

    private companion object {
        const val NOW: Long = 1_762_800_000_000L
    }
}
