package app.lyrify.dupes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import app.lyrify.tags.PayloadHash
import app.lyrify.tags.TagFixtures
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

class ContentHasherTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** Bytes read from each file, and the files opened. */
    private val read = mutableMapOf<String, Long>()
    private val opened = mutableListOf<String>()

    /** 4-byte slices: the real 1 MiB rule, small enough for temp files. */
    private val hasher = ContentHasher(sliceBytes = 4, open = ::counting)

    private fun counting(path: Path): SeekableByteChannel {
        val channel = Files.newByteChannel(path, StandardOpenOption.READ)
        opened += path.fileName.toString()
        return object : SeekableByteChannel by channel {
            override fun read(dst: ByteBuffer): Int = channel.read(dst).also { if (it > 0) read.merge(path.fileName.toString(), it.toLong(), Long::plus) }
        }
    }

    private fun audio(name: String, bytes: ByteArray, id: Long = name.hashCode().toLong(), size: Long = bytes.size.toLong(), durationMs: Long = 200_000): AudioFile {
        val file = File(folder.root, name)
        file.writeBytes(bytes)
        return AudioFile(
            id = id, path = file.path, relativePath = "Music/", displayName = name, title = name, artist = null, album = null,
            durationMs = durationMs, size = size, mimeType = "audio/mpeg", bitrate = null, addedAt = 0,
        )
    }

    private fun bytes(text: String): ByteArray = text.encodeToByteArray()

    @Test
    fun `the first and last slices are the whole file up to two slices`() {
        assertTrue(hasher.partialIsWhole(8))
        assertTrue(!hasher.partialIsWhole(9))
        assertTrue(!hasher.needsFull(8))
        assertTrue(hasher.needsFull(9))
        assertTrue(hasher.needsFull(31))
        assertTrue(hasher.needsFull(32))
        assertTrue(ContentHasher().partialIsWhole(2L * 1024 * 1024))
        assertTrue(ContentHasher().needsFull(2L * 1024 * 1024 + 1))
        assertTrue(ContentHasher().needsFull(64L * 1024 * 1024))
    }

    @Test
    fun `the partial hash reads only the first and the last slice`() = runTest {
        val file = audio("a.mp3", bytes("HEAD-the middle part-TAIL"))
        assertNotNull(hasher.partial(file))
        assertEquals(8L, read["a.mp3"])
    }

    @Test
    fun `the partial hash sees a different start or end`() = runTest {
        val a = hasher.partial(audio("a.mp3", bytes("HEAD-middle-TAIL")))
        assertEquals(a, hasher.partial(audio("b.mp3", bytes("HEAD-MIDDLE-TAIL"))))
        assertNotEquals(a, hasher.partial(audio("c.mp3", bytes("HEAX-middle-TAIL"))))
        assertNotEquals(a, hasher.partial(audio("d.mp3", bytes("HEAD-middle-TAIX"))))
    }

    @Test
    fun `the full hash reads every byte`() = runTest {
        val file = audio("a.mp3", bytes("HEAD-middle-TAIL"))
        val full = hasher.full(file)
        assertEquals(16L, read["a.mp3"])
        assertNotEquals(full, hasher.full(audio("b.mp3", bytes("HEAD-MIDDLE-TAIL"))))
    }

    @Test
    fun `a full hash stops at the next 64 KB read once its coroutine is cancelled, not at the end of the audio (tl2b council 4 Grok P3, Opus P3-B, council 5 Grok P3)`() = runTest {
        val file = audio("a.mp3", TagFixtures.mp3(audio = TagFixtures.mp3Audio(frames = 2_000)))
        val path = File(file.path).toPath()
        var reads = 0
        PayloadHash.of(path) { reads++ }
        assertTrue("a whole hash reads in many steps: $reads", reads > 10)
        // Cancelled inside the audio, three 64 KB reads before its end, as a timeout cancels the hasher: the last two are not made.
        val job = Job()
        var checks = 0
        val stopped = runCatching { PayloadHash.of(path) { if (checks++ == reads - 3) job.cancel(); job.ensureActive() } }.exceptionOrNull()
        assertTrue("$stopped", stopped is CancellationException)
        assertEquals(reads - 2, checks)
        // ContentHasher.full gives that check its own coroutine: cancelled, it returns no hash.
        var full: String? = null
        val hashing = launch {
            cancel()
            full = hasher.full(file)
        }
        hashing.join()
        assertNull(full)
    }

    @Test
    fun `a file whose size is not what MediaStore says is not hashed`() = runTest {
        val file = audio("a.mp3", bytes("HEAD-middle-TAIL"), size = 15)
        assertNull(hasher.partial(file))
        assertNull(hasher.full(file))
    }

    @Test
    fun `a missing file is not hashed`() = runTest {
        val file = audio("a.mp3", bytes("HEAD-middle-TAIL"))
        File(file.path).delete()
        assertNull(hasher.partial(file))
    }

    @Test
    fun `hashing never changes the file`() = runTest {
        val content = bytes("HEAD-middle-TAIL")
        val file = audio("a.mp3", content)
        File(file.path).setLastModified(1_700_000_000_000)
        hasher.partial(file)
        hasher.full(file)
        assertArrayEquals(content, File(file.path).readBytes())
        assertEquals(1_700_000_000_000, File(file.path).lastModified())
    }

    // Content keys

    @Test
    fun `only files that share a length with another file are opened`() = runTest {
        val files = listOf(audio("a.mp3", bytes("HEAD-x-TAIL")), audio("b.mp3", bytes("HEAD-x-TAIL")), audio("c.mp3", bytes("HEAD-x-TAIL"), durationMs = 199_000))
        val keys = identicalKeys(files, hasher)
        assertEquals(setOf("a.mp3", "b.mp3"), opened.toSet())
        assertEquals(keys[files[0].id], keys[files[1].id])
        assertNull(keys[files[2].id])
    }

    // The audio payload: tags never count

    @Test
    fun `two copies of one song with different tags are identical, other audio of the same length is not`() = runTest {
        val song = TagFixtures.mp3Audio(frames = 40)
        val files = listOf(
            audio("a.mp3", TagFixtures.mp3(TagFixtures.id3v2("TIT2 Paper Lantern".encodeToByteArray()), song)),
            audio("b.mp3", TagFixtures.mp3(TagFixtures.id3v2(ByteArray(9_000) { 7 }, version = 4), song, v1 = TagFixtures.id3v1())),
            audio("c.mp3", TagFixtures.mp3(audio = TagFixtures.mp3Audio(frames = 40, seed = 2))),
        )
        assertNotEquals(files[0].size, files[1].size)

        val keys = identicalKeys(files, hasher)

        assertNotNull(keys[files[0].id])
        assertEquals(keys[files[0].id], keys[files[1].id])
        assertNotEquals(keys[files[0].id], keys[files[2].id])
        // The tag engine's payload hash, never the whole file.
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun `an Ogg copy whose bigger comment renumbered its pages is identical`() = runTest {
        val packets = TagFixtures.audioPackets()
        val files = listOf(
            audio("a.ogg", TagFixtures.ogg(TagFixtures.vorbisPackets(audio = packets), headers = 3)),
            audio("b.ogg", TagFixtures.ogg(TagFixtures.vorbisPackets(comment = ByteArray(150_000) { 3 }, audio = packets), headers = 3)),
        )
        val keys = identicalKeys(files, hasher)
        assertNotNull(keys[files[0].id])
        assertEquals(keys[files[0].id], keys[files[1].id])
    }

    @Test
    fun `small files read whole once are identical without a full hash`() = runTest {
        val files = listOf(audio("a.mp3", bytes("same")), audio("b.mp3", bytes("same")))
        val keys = identicalKeys(files, hasher)
        assertEquals(keys[files[0].id], keys[files[1].id])
        assertEquals(listOf("a.mp3", "b.mp3"), opened)
    }

    @Test
    fun `equal slices take the full hash, which tells a different middle`() = runTest {
        val files = listOf(audio("a.mp3", bytes("HEAD-middle-TAIL")), audio("b.mp3", bytes("HEAD-MIDDLE-TAIL")))
        val keys = identicalKeys(files, hasher)
        assertNotEquals(keys[files[0].id], keys[files[1].id])
        assertEquals(8L + 16L, read["a.mp3"])
    }

    @Test
    fun `equal slices with the same middle are identical`() = runTest {
        val files = listOf(audio("a.mp3", bytes("HEAD-middle-TAIL")), audio("b.mp3", bytes("HEAD-middle-TAIL")))
        val keys = identicalKeys(files, hasher)
        assertNotNull(keys[files[0].id])
        assertEquals(keys[files[0].id], keys[files[1].id])
    }

    @Test
    fun `different slices need no full hash`() = runTest {
        val files = listOf(audio("a.mp3", bytes("HEAD-middle-TAIL")), audio("b.mp3", bytes("HEAX-middle-TAIL")))
        val keys = identicalKeys(files, hasher)
        assertNotEquals(keys[files[0].id], keys[files[1].id])
        assertEquals(8L, read["a.mp3"])
        assertEquals(8L, read["b.mp3"])
    }

    @Test
    fun `a big file is never identical by its ends alone, its middle is read too`() = runTest {
        val middle = "m".repeat(30)
        val files = listOf(audio("a.mp3", bytes("HEAD${middle}TAIL")), audio("b.mp3", bytes("HEAD${middle.uppercase()}TAIL")))
        val keys = identicalKeys(files, hasher)
        assertNotEquals(keys[files[0].id], keys[files[1].id])
        assertEquals(8L + 38, read["a.mp3"])
        assertEquals(8L + 38, read["b.mp3"])

        val same = listOf(audio("c.mp3", bytes("HEAD${middle}TAIL")), audio("d.mp3", bytes("HEAD${middle}TAIL")))
        val sameKeys = identicalKeys(same, hasher)
        assertEquals(sameKeys[same[0].id], sameKeys[same[1].id])
    }

    @Test
    fun `a file that cannot be read gets no key, and its peers still do`() = runTest {
        val files = listOf(audio("a.mp3", bytes("same")), audio("b.mp3", bytes("same")), audio("c.mp3", bytes("same")))
        File(files[1].path).delete()
        val keys = identicalKeys(files, hasher)
        assertNull(keys[files[1].id])
        assertEquals(keys[files[0].id], keys[files[2].id])
    }

    @Test
    fun `empty files are never hashed`() = runTest {
        val files = listOf(audio("a.mp3", ByteArray(0)), audio("b.mp3", ByteArray(0)))
        assertTrue(identicalKeys(files, hasher).isEmpty())
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `progress counts every file once`() = runTest {
        val files = listOf(audio("a.mp3", bytes("same")), audio("b.mp3", bytes("same")), audio("c.mp3", bytes("lonely size")))
        val done = mutableListOf<Int>()
        identicalKeys(files, hasher) { done += it }
        assertEquals(listOf(1, 2, 3), done)
    }
}
