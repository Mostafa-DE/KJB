package app.lyrify

import okio.FileSystem
import okio.IOException
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ReadIfThereTest {
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-read-${Random.nextLong().toULong()}").also { FileSystem.SYSTEM.createDirectories(it) }

    @AfterTest
    fun close() = FileSystem.SYSTEM.deleteRecursively(folder)

    @Test
    fun `a file is read whole and only nothing there is null`() {
        FileSystem.SYSTEM.write(folder / "book") { writeUtf8("a book") }
        assertContentEquals("a book".encodeToByteArray(), readIfThere(folder / "book"))
        assertNull(readIfThere(folder / "other"))
        assertNull(readIfThere(folder / "no folder" / "book"))
        // There, and no file to be read.
        assertFailsWith<IOException> { readIfThere(folder) }
    }
}
