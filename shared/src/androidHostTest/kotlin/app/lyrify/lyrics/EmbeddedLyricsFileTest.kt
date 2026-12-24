package app.lyrify.lyrics

import app.lyrify.lyrics.LyricsTagFixtures.frame
import app.lyrify.lyrics.LyricsTagFixtures.sylt
import app.lyrify.lyrics.LyricsTagFixtures.uslt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException

/** The java.io.File forms Android reads lyrics through (EmbeddedLyrics.android.kt), which open a FileChannel as before. */
class EmbeddedLyricsFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val plain = "Made-up harbour line\nMade-up second line"
    private val bytes = LyricsTagFixtures.mp3(frame("USLT", uslt(plain)), frame("SYLT", sylt(listOf(10_000L to "Made-up dawn"))))

    @Test
    fun `reading never changes the file`() {
        val file = File(folder.root, "a.mp3").apply { writeBytes(bytes) }
        file.setLastModified(1_700_000_000_000L)

        EmbeddedLyrics.read(file)

        assertArrayEquals(bytes, file.readBytes())
        assertEquals(1_700_000_000_000L, file.lastModified())
    }

    @Test
    fun `a song whose file name holds a backslash is read at its own path`() {
        val file = File(folder.root, "AC\\DC - Made-up.mp3").apply { writeBytes(bytes) }
        assertEquals(TagLyrics.Synced("[00:10.000]Made-up dawn\n"), EmbeddedLyrics.read(file))
        assertEquals(TagLyrics.Synced("[00:10.000]Made-up dawn\n"), EmbeddedLyrics.readOrThrow(file))
    }

    @Test
    fun `a missing file is nothing to read, and readOrThrow throws for it`() {
        val missing = File(folder.root, "missing.mp3")
        assertNull(EmbeddedLyrics.read(missing))
        assertThrows(FileNotFoundException::class.java) { EmbeddedLyrics.readOrThrow(missing) }
    }
}
