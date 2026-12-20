package app.lyrify.stats

import androidx.sqlite.execSQL
import app.lyrify.library.SongRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * DriverSql's other paths to keep a plays.db aside (I2c-a): a valid header over damaged pages, found by SQLite's code at the
 * open or at a statement after it. Here only: the code is in the bundled driver's error on the iPhone, and not on the JVM host.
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

    @Test
    fun `a plays db SQLite finds corrupt after a good open is kept aside at that statement which then runs on a new one`() = runBlocking {
        val made = DriverSql(driver, (folder / "made.db").toString())
        made.execute(PlaysSchema.PUT, PlaysSchema.putArgs(LoggedPlay(SongRef("/music/Kit Calloway/Brass Bell.mp3"), NOW - 1, 6_000, counted = false)))
        val file = folder / PlaysSchema.NAME
        made.execute("VACUUM INTO ?", arrayOf(file.toString()))
        // In WAL mode, as every plays.db is, so opening it writes nothing to it.
        driver.open(file.toString()).apply {
            execSQL("PRAGMA journal_mode=WAL")
            close()
        }
        val page = checkNotNull(buildList { made.query("SELECT rootpage FROM sqlite_master WHERE name = 'plays'", emptyArray()) { add(it.number(0)) } }.single())
        val size = checkNotNull(buildList { made.query("PRAGMA page_size", emptyArray()) { add(it.number(0)) } }.single())
        // Its header and first page stay good, so it opens; the plays table's first page does not.
        val damaged = FileSystem.SYSTEM.read(file) { readByteArray() }.also { bytes ->
            for (at in ((page - 1) * size).toInt() until (page * size).toInt()) bytes[at] = (at * 31 + 7).toByte()
        }
        FileSystem.SYSTEM.write(file) { write(damaged) }
        val notes = (folder / "support").also(FileSystem.SYSTEM::createDirectories)
        val logged = ArrayList<String>()
        val kept = DriverSql(driver, file.toString(), FileSystem.SYSTEM, { NOW }, notes, { logged += it })

        val put = SqlPlayLog(kept, Dispatchers.Unconfined).put(LoggedPlay(SongRef("/music/Kit Calloway/Paper Lantern.mp3"), NOW, 190_000, counted = true), null)
        assertEquals(listOf("plays: plays.db unreadable, kept aside"), logged)
        assertEquals(true, put)
        assertEquals(listOf("plays.db-started-over"), FileSystem.SYSTEM.list(notes).map { it.name })
        assertContentEquals(damaged, FileSystem.SYSTEM.read(folder / "plays-unreadable-$NOW.db") { readByteArray() })
        assertEquals(listOf("/music/Kit Calloway/Paper Lantern.mp3"), buildList<String?> { kept.query("SELECT path FROM plays", emptyArray()) { add(it.text(0)) } })
    }

    @Test
    fun `a plays db SQLite finds corrupt after a read handed over some rows is kept aside and the read fails as on Android`() = runBlocking {
        val made = DriverSql(driver, (folder / "made.db").toString())
        made.transaction {
            for (at in 0 until 200) {
                val number = at.toString().padStart(3, '0')
                made.execute(
                    "INSERT INTO plays (path, started_at, heard_ms, counted, song_key) VALUES (?, ?, 190000, 1, ?)",
                    arrayOf<Any?>("/music/Rook/Song $number.mp3", NOW + at, "rook-$number-" + "x".repeat(80)),
                )
            }
        }
        val file = folder / PlaysSchema.NAME
        made.execute("VACUUM INTO ?", arrayOf(file.toString()))
        driver.open(file.toString()).apply {
            execSQL("PRAGMA journal_mode=WAL")
            close()
        }
        val size = checkNotNull(buildList { made.query("PRAGMA page_size", emptyArray()) { add(it.number(0)) } }.single()).toInt()
        // The plays leaf with song 150: the read hands over the songs before it first.
        val damaged = FileSystem.SYSTEM.read(file) { readByteArray() }.also { bytes ->
            val page = bytes.toByteString().indexOf("rook-150-".encodeUtf8()) / size
            for (at in page * size until (page + 1) * size) bytes[at] = (at * 31 + 7).toByte()
        }
        FileSystem.SYSTEM.write(file) { write(damaged) }
        val notes = (folder / "support").also(FileSystem.SYSTEM::createDirectories)
        val logged = ArrayList<String>()
        val plays = SqlPlayLog(DriverSql(driver, file.toString(), FileSystem.SYSTEM, { NOW }, notes, { logged += it }), Dispatchers.Unconfined)

        assertEquals(null, plays.all()?.size)
        assertEquals(listOf("plays: plays.db unreadable, kept aside"), logged)
        assertContentEquals(damaged, FileSystem.SYSTEM.read(folder / "plays-unreadable-$NOW.db") { readByteArray() })
        assertEquals(emptyList(), plays.all())
    }

    private companion object {
        const val NOW: Long = 1_762_800_000_000L
    }
}
