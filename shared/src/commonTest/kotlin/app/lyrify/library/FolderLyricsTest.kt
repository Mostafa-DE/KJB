package app.lyrify.library

import app.lyrify.lyrics.LrcFormat
import app.lyrify.lyrics.sidecarBytes
import kotlinx.coroutines.flow.emptyFlow
import okio.Buffer
import okio.FileMetadata
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.SYSTEM
import okio.Source
import okio.Timeout
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The `.lrc` beside a song in KJB's folder on the iPhone: the answers Android gives (SidecarReadTest, u-plan.md U3f-2),
 * wrong ones included, and nothing from outside the folder. Made-up lines only.
 */
class FolderLyricsTest {
    private val files = FileSystem.SYSTEM
    private val home = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-lyrics-${Random.nextLong().toULong()}").also { files.createDirectories(it / "Documents/Music") }
    private val root = home / "Documents"
    private val lrc = root / "Music/01 Paper Lantern.lrc"
    private val song = SongRef("kjb-docs:/Music/01 Paper Lantern.mp3")

    @AfterTest
    fun deleteHome() = files.deleteRecursively(home)

    private fun source(files: FileSystem = this.files) = FolderSource(files, root, { _, song, _ -> TagsRead.Read(song) }, emptyFlow())

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun write(path: Path, content: ByteArray) = files.write(path) { write(content) }

    /** What the views read when the song's `.lrc` holds [content]. */
    private fun read(content: ByteArray): String? {
        write(lrc, content)
        return source().readLrc(song)
    }

    // What is read at all

    @Test
    fun aFileOfExactlyOneMebibyteIsReadWholeAndAnEmptyOneAsEmptyNotAsNone() {
        val largest = ByteArray(1024 * 1024) { 'a'.code.toByte() }
        assertEquals(1024 * 1024, read(largest)?.length)
        assertNull(read(largest + 'a'.code.toByte()))
        assertEquals("", read(ByteArray(0)))
    }

    @Test
    fun aFileWithItsTypeInCapitalsIsRead() {
        for (type in listOf("LRC", "Lrc")) {
            val path = root / "Music/01 Paper Lantern.$type"
            write(path, type.encodeToByteArray())
            assertEquals(type, source().readLrc(song))
            files.delete(path)
        }
    }

    @Test
    fun aFileThatHoldsMoreThanWhenItWasSeenIsNotRead() {
        assertNull(sidecarBytes(3) { Buffer().writeUtf8("four") })
        assertContentEquals("four".encodeToByteArray(), sidecarBytes(4) { Buffer().writeUtf8("four") })
    }

    /** Gives [reads] in turn, null for the end; past them it fails. */
    private class Reads(vararg reads: String?) : Source {
        private val left = ArrayDeque(reads.toList())
        var closed = false

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (left.isEmpty()) throw IOException("cannot be read")
            val text = left.removeFirst() ?: return -1
            sink.writeUtf8(text)
            return text.length.toLong()
        }

        override fun timeout() = Timeout.NONE

        override fun close() {
            closed = true
        }
    }

    @Test
    fun whatIsWrittenPastTheFirstEndIsNotRead() =
        assertContentEquals("abc".encodeToByteArray(), sidecarBytes(3) { Reads("abc", null, "def", null) })

    @Test
    fun theFileIsClosedWhetherItIsReadHoldsMoreOrFails() {
        val whole = Reads("abc", null)
        assertContentEquals("abc".encodeToByteArray(), sidecarBytes(3) { whole })
        val grown = Reads("four")
        assertNull(sidecarBytes(3) { grown })
        val failing = Reads("ab")
        assertFailsWith<IOException> { sidecarBytes(3) { failing } }
        assertEquals(listOf(true, true, true), listOf(whole, grown, failing).map { it.closed })
    }

    @Test
    fun aLinkIsNeverFollowedButASongInALinkedFolderOfKjbsHasItsLyrics() {
        files.createDirectories(root / "Real")
        write(root / "Real/01 Paper Lantern.lrc", "First made-up line".encodeToByteArray())
        for (target in listOf(root / "Real/01 Paper Lantern.lrc", root / "Real", root / "Real/gone.lrc")) {
            files.createSymlink(lrc, target)
            assertNull(source().readLrc(song), target.name)
            files.delete(lrc)
        }
        files.createSymlink(root / "Linked", root / "Real")
        assertEquals("First made-up line", source().readLrc(SongRef("kjb-docs:/Linked/01 Paper Lantern.mp3")))
    }

    @Test
    fun nothingOutsideKjbsFolderIsRead() {
        files.createDirectories(home / "Other")
        val outside = home / "Other/Tide Bell.lrc"
        write(outside, "Not KJB's".encodeToByteArray())
        assertNull(source().readLrc(SongRef("kjb-docs:/../Other/Tide Bell.mp3")))
        assertNull(source().readLrc(SongRef("${home / "Other"}/Tide Bell.mp3")))
        files.createSymlink(root / "Away", home / "Other")
        assertNull(source().readLrc(SongRef("kjb-docs:/Away/Tide Bell.mp3")))
        write(root / "Music/Tide Bell.lrc", "KJB's".encodeToByteArray())
        assertEquals("KJB's", source().readLrc(SongRef("kjb-docs:/Music/Tide Bell.mp3")))
    }

    @Test
    fun aFolderAMissingFileOneThatCannotBeReadAndASongWithoutAnExtensionHaveNone() {
        assertNull(source().readLrc(song), "missing")
        files.createDirectory(lrc)
        assertNull(source().readLrc(song), "a folder")
        files.delete(lrc)
        assertEquals("First made-up line", read("First made-up line".encodeToByteArray()))
        assertNull(source().readLrc(SongRef("kjb-docs:/Music/01 Paper Lantern")), "no extension")
        val locked = object : ForwardingFileSystem(files) {
            override fun metadataOrNull(path: Path): FileMetadata? = if (path.name == lrc.name) throw IOException("no access") else super.metadataOrNull(path)
        }
        assertNull(source(locked).readLrc(song), "not even seen")
        val closedToKjb = object : ForwardingFileSystem(files) {
            override fun source(file: Path): Source = if (file.name == lrc.name) throw IOException("locked") else super.source(file)
        }
        assertNull(source(closedToKjb).readLrc(song), "seen, not opened")
    }

    // Encodings

    @Test
    fun utf8IsReadAsItIsItsBomAndLineEndsKept() {
        val arabic = "[00:01.00]\u0645\u0631\u062D\u0628\u0627\r\n[00:04.00]caf\u00E9 \uD83C\uDF8F\r\n"
        assertEquals(arabic, read(arabic.encodeToByteArray()))
        assertEquals("\uFEFF" + arabic, read(bytes(0xEF, 0xBB, 0xBF) + arabic.encodeToByteArray()))
        assertTrue(LrcFormat.timed("\uFEFF" + arabic))
    }

    @Test
    fun utf16IsReadAsUtf8TooSoItsTimesAreNotFound() {
        // "[00:01.00]" and an Arabic meem (U+0645), after the BOM.
        val stamp = "[00:01.00]"
        val little = read(bytes(0xFF, 0xFE) + stamp.flatMap { listOf(it.code, 0) }.map(Int::toByte) + bytes(0x45, 0x06)).orEmpty()
        assertEquals("\uFFFD\uFFFD" + stamp.map { "$it\u0000" }.joinToString("") + "E\u0006", little)
        assertFalse(LrcFormat.timed(little))
        val big = read(bytes(0xFE, 0xFF) + stamp.flatMap { listOf(0, it.code) }.map(Int::toByte) + bytes(0x06, 0x45)).orEmpty()
        assertEquals("\uFFFD\uFFFD" + stamp.map { "\u0000$it" }.joinToString("") + "\u0006E", big)
        assertFalse(LrcFormat.timed(big))
    }

    @Test
    fun anOldCodePageKeepsItsTimesAndShowsAMarkForEachLetterThatIsNotAscii() {
        // Windows-1256 for an Arabic word of five letters, then windows-1252 for "caf\u00E9 au".
        assertEquals("[00:01.00]" + "\uFFFD".repeat(5), read("[00:01.00]".encodeToByteArray() + bytes(0xE3, 0xD1, 0xCD, 0xC8, 0xC7)))
        assertEquals("[00:01.00]caf\uFFFD au", read("[00:01.00]caf".encodeToByteArray() + bytes(0xE9) + " au".encodeToByteArray()))
    }

    @Test
    fun aLetterCutOffAtTheEndIsOneMark() {
        for (cut in listOf(bytes(0xC3), bytes(0xE4, 0xBD), bytes(0xF0, 0x9F, 0x8E))) assertEquals("a\uFFFD", read("a".encodeToByteArray() + cut))
    }
}
