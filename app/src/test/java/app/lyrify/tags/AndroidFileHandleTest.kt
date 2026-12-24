package app.lyrify.tags

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Android reads song files through a FileChannel, never Okio's FileHandle, whose JVM one (3.18.2) spoils the bytes after a
 * short read. PayloadHash and EmbeddedLyrics open that handle for an okio.Path, so Android's sources give them none.
 */
class AndroidFileHandleTest {
    @Test
    fun `Android's sources never open Okio's file handle`() {
        val folders = listOf("src/main", "../shared/src/androidMain", "../shared-ui/src/androidMain").map(::File)
        assertTrue("run from the app module: $folders", folders.all(File::isDirectory))
        val sources = folders.flatMap { folder -> folder.walkTopDown().filter { it.extension == "kt" } }
        assertEquals(emptyList<String>(), sources.filter { opensHandle(it.readText()) }.map { it.name })
    }

    @Test
    fun `the scan finds what it bans`() {
        assertTrue(opensHandle("val handle = FileSystem.SYSTEM.openReadOnly(path)"))
        assertTrue(opensHandle("PayloadHash.handle(path).use { }"))
        assertTrue(opensHandle("import okio.Path.Companion.toOkioPath\nval lyrics = EmbeddedLyrics.read(file.toOkioPath())"))
        assertTrue(opensHandle("import okio.*\nfun hash(path: Path) = PayloadHash.of(path)"))
        assertTrue(opensHandle("fun gains(path: okio.Path) = EmbeddedLyrics.replayGain(path)"))
        assertTrue(opensHandle("val handle = FileSystem.SYSTEM.openReadWrite(path)"))
        assertEquals(false, opensHandle("/**\n * An okio.Path would do.\n */\n// okio.Path\nval hash = PayloadHash.of(file.toPath())"))
        assertEquals(false, opensHandle("import java.nio.file.Path\nval hash = PayloadHash.of(file.toPath())"))
    }

    private fun opensHandle(source: String): Boolean {
        val code = source.lines().filterNot { line -> listOf("//", "/*", "*").any(line.trimStart()::startsWith) }.joinToString("\n")
        return listOf("openReadOnly(", "openReadWrite(", "PayloadHash.handle(").any(code::contains) ||
            (("okio.Path" in code || "import okio.*" in code) && ("PayloadHash" in code || "EmbeddedLyrics" in code))
    }
}
