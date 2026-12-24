package app.lyrify.lyrics

import app.lyrify.ui.readLrc
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * What KJB reads of the `.lrc` beside a song on Android, wrong answers included: a file that is not UTF-8 shows
 * replacement marks (u-plan.md 8.3). FolderLyricsTest holds the iPhone to the same answers. Made-up lines only.
 */
class SidecarReadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val song get() = File(folder.root, "01 Paper Lantern.mp3").path

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** What the views and Share read when the song's `.lrc` holds [content]. */
    private fun read(content: ByteArray): String? {
        File(folder.root, "01 Paper Lantern.lrc").writeBytes(content)
        return readLrc(song)
    }

    // What is read at all

    @Test
    fun `a file of exactly 1 MiB is read whole, and an empty one as empty, not as none`() {
        val largest = ByteArray(1024 * 1024) { 'a'.code.toByte() }
        assertEquals(1024 * 1024, read(largest)?.length)
        assertNull(read(largest + 'a'.code.toByte()))
        assertEquals("", read(ByteArray(0)))
        assertArrayEquals(ByteArray(0), readSidecar(File(folder.root, "01 Paper Lantern.lrc").toPath()))
    }

    @Test
    fun `a link is never followed, to a file, a folder or nothing, but a song in a linked folder has its lyrics`() {
        val real = folder.newFolder("real")
        File(real, "01 Paper Lantern.lrc").writeText("First made-up line")
        val lrc = File(folder.root, "01 Paper Lantern.lrc").toPath()
        for (target in listOf(File(real, "01 Paper Lantern.lrc"), real, File(real, "gone.lrc"))) {
            Files.createSymbolicLink(lrc, target.toPath())
            assertNull(target.name, readSidecar(lrc))
            assertNull(target.name, readLrc(song))
            Files.delete(lrc)
        }
        val linked = File(folder.root, "linked")
        Files.createSymbolicLink(linked.toPath(), real.toPath())
        assertEquals("First made-up line", readLrc(File(linked, "01 Paper Lantern.mp3").path))
    }

    @Test
    fun `a file that cannot be read throws, and the views show none`() {
        folder.newFile("not a folder")
        assertThrows(IOException::class.java) { readSidecar(File(folder.root, "not a folder/01 Paper Lantern.lrc").toPath()) }
        assertNull(readLrc(File(folder.root, "not a folder/01 Paper Lantern.mp3").path))
        assertNull("no folder", readLrc(File(folder.root, "gone/01 Paper Lantern.mp3").path))
        // Without an extension there is no name to look for (LrcFormat.sidecarPath).
        File(folder.root, "01 Paper Lantern.lrc").writeText("First made-up line")
        assertNull(readLrc(File(folder.root, "01 Paper Lantern").path))
    }

    /** Linux's own files stand for one that changes between the look and the read: /proc's say 0 bytes, /sys's 4096. */
    @Test
    fun `a file that grew since the look has none, one that shrank has what is there now`() {
        val grown = File("/proc/self/status")
        assertTrue("$grown is not on this machine: use another file that says 0 bytes and holds more", grown.canRead())
        assertEquals(0, grown.length())
        assertNull(readSidecar(grown.toPath()))
        val shrunk = File("/sys/devices/system/cpu/online")
        assertTrue("$shrunk is not on this machine: use another file that holds less than it says", shrunk.canRead())
        assertTrue(shrunk.length() > shrunk.readBytes().size)
        assertArrayEquals(shrunk.readBytes(), readSidecar(shrunk.toPath()))
    }

    @Test
    fun `a file that is there but cannot be opened throws, and the views show none`() {
        val lrc = File(folder.root, "01 Paper Lantern.lrc").apply { writeText("First made-up line") }
        assertTrue(lrc.setReadable(false))
        assertThrows(IOException::class.java) { readSidecar(lrc.toPath()) }
        assertNull(readLrc(song))
    }

    // Encodings

    @Test
    fun `UTF-8 is read as it is, its BOM and line ends kept`() {
        val arabic = "[00:01.00]\u0645\u0631\u062D\u0628\u0627\r\n[00:04.00]caf\u00E9 \uD83C\uDF8F\r\n"
        assertEquals(arabic, read(arabic.encodeToByteArray()))
        val marked = checkNotNull(read(bytes(0xEF, 0xBB, 0xBF) + arabic.encodeToByteArray()))
        assertEquals("\uFEFF" + arabic, marked)
        assertEquals(listOf(LrcLine(1_000, "\u0645\u0631\u062D\u0628\u0627"), LrcLine(4_000, "caf\u00E9 \uD83C\uDF8F")), LrcFormat.parseLrclib(marked))
    }

    @Test
    fun `UTF-16 is read as UTF-8 too, so its times are not found`() {
        // "[00:01.00]" and an Arabic meem (U+0645), after the BOM.
        val stamp = "[00:01.00]"
        val little = checkNotNull(read(bytes(0xFF, 0xFE) + stamp.flatMap { listOf(it.code, 0) }.map(Int::toByte) + bytes(0x45, 0x06)))
        assertEquals("\uFFFD\uFFFD" + stamp.map { "$it\u0000" }.joinToString("") + "E\u0006", little)
        assertFalse(LrcFormat.timed(little))
        val big = checkNotNull(read(bytes(0xFE, 0xFF) + stamp.flatMap { listOf(0, it.code) }.map(Int::toByte) + bytes(0x06, 0x45)))
        assertEquals("\uFFFD\uFFFD" + stamp.map { "\u0000$it" }.joinToString("") + "\u0006E", big)
        assertFalse(LrcFormat.timed(big))
    }

    @Test
    fun `an old code page keeps its times and shows a mark for each letter that is not ASCII`() {
        // Windows-1256 for an Arabic word of five letters, then windows-1252 for "caf\u00E9 au".
        val arabic = checkNotNull(read("[00:01.00]".encodeToByteArray() + bytes(0xE3, 0xD1, 0xCD, 0xC8, 0xC7)))
        assertEquals("[00:01.00]" + "\uFFFD".repeat(5), arabic)
        assertTrue(LrcFormat.timed(arabic))
        assertEquals("[00:01.00]caf\uFFFD au", read("[00:01.00]caf".encodeToByteArray() + bytes(0xE9) + " au".encodeToByteArray()))
    }

    @Test
    fun `a letter cut off at the end is one mark`() {
        for (cut in listOf(bytes(0xC3), bytes(0xE4, 0xBD), bytes(0xF0, 0x9F, 0x8E))) assertEquals("a\uFFFD", read("a".encodeToByteArray() + cut))
    }
}
