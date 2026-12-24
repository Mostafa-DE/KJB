package app.lyrify.huddle

import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Sink
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The map of a song's records ([keepRecords]), never ahead of the part it is about. */
class KeepRecordsTest {
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-records-${Random.nextLong().toULong()}").also { FileSystem.SYSTEM.createDirectories(it) }
    private val map = folder / "F1.mp3.got"
    private val calls = ArrayList<String>()

    private val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
        override fun sink(file: Path, mustCreate: Boolean): Sink {
            calls += "write ${file.name}"
            return super.sink(file, mustCreate)
        }
    }

    @AfterTest
    fun close() = FileSystem.SYSTEM.deleteRecursively(folder)

    @Test
    fun `the part is on storage before its map promises a record of it`() {
        keepRecords(files, map, booleanArrayOf(true, false, true)) { calls += "sync part" }
        assertEquals(listOf("sync part", "write F1.mp3.got"), calls)
        assertContentEquals(byteArrayOf(1, 0, 1), FileSystem.SYSTEM.read(map) { readByteArray() })
    }

    @Test
    fun `a part that cannot be synced leaves the map as it was`() {
        keepRecords(files, map, booleanArrayOf(true, false)) {}
        assertFailsWith<IOException> { keepRecords(files, map, booleanArrayOf(true, true)) { throw IOException("full") } }
        assertContentEquals(byteArrayOf(1, 0), FileSystem.SYSTEM.read(map) { readByteArray() })
    }
}
