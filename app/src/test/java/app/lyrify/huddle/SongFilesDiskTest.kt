package app.lyrify.huddle

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** How [SongFiles] uses the disk: what reaches storage before what, and a song's size and time only as the phone says them. */
@OptIn(ExperimentalCoroutinesApi::class)
class SongFilesDiskTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = GoldenServer()

    /** One part of the bucket, so what comes before it has one order. */
    private val bytes = Random(83).nextBytes(200_000)

    private fun kit() =
        SongFilesGoldenPhone(folder.newFolder("kit"), server, Friend("f-Wren", "Wren", "o-Wren", "i-Wren", "ok", "ik", "j-Wren", addedAt = 1, level = 2))

    /** Kit's phone as Android 11 to 13 has it: File.lastModified in whole seconds, the disk's own time finer. */
    private class WholeSeconds(private val kit: SongFilesGoldenPhone) : FilePhone by kit {
        var reached = true

        override fun stored(path: String): StoredSong? = kit.stored(path)?.takeIf { reached }?.let { song ->
            object : StoredSong by song {
                override val modifiedAt: Long = song.modifiedAt / 1_000 * 1_000
            }
        }
    }

    /** Kit's song sent and waiting for its upload, its time on the disk [FINER] past a whole second. */
    private suspend fun TestScope.waiting(kit: SongFilesGoldenPhone, phone: FilePhone) {
        val song = kit.song(bytes)
        assertTrue(File(song.path).setLastModified(SongFilesGoldenPhone.NOW + FINER))
        assertEquals(SendAnswer.SENT, kit.files(backgroundScope, phone).send(song, listOf("f-Wren")))
        assertTrue("\"modifiedAt\":${SongFilesGoldenPhone.NOW}," in File(kit.root, SongFilesGoldenPhone.BOOK).readText())
    }

    @Test
    fun `a song waiting since a KJB that kept its time in whole seconds goes up whole, and can be sent again`() = runTest {
        val kit = kit()
        val phone = WholeSeconds(kit)
        waiting(kit, phone)

        val files = kit.files(backgroundScope, phone)
        files.start()
        assertEquals(FileStep.DONE, files.upload(FILE))
        assertEquals(1, server.objects.size)
        val sent = kit.cards.single().first
        assertEquals(true, files.canSend(ResendAsk("f-Wren", sent.songs.single(), sent.file!!.hash, FILE, SongFilesGoldenPhone.NOW)))
    }

    @Test
    fun `a song that cannot be reached now is no changed one, its upload waits for it`() = runTest {
        val kit = kit()
        val phone = WholeSeconds(kit)
        waiting(kit, phone)

        val files = kit.files(backgroundScope, phone)
        phone.reached = false
        assertEquals(FileStep.RETRY, files.upload(FILE))
        assertTrue(server.objects.isEmpty())
        phone.reached = true
        assertEquals(FileStep.DONE, files.upload(FILE))
        assertEquals(1, server.objects.size)
    }

    @Test
    fun `what a part was sealed from is on storage, and in the book, before the part goes`() = runTest {
        val kit = kit()
        waiting(kit, WholeSeconds(kit))
        val calls = CopyOnWriteArrayList<String>()
        server.onPut = { part -> calls += "put $part" }

        assertEquals(FileStep.DONE, kit.files(backgroundScope, WholeSeconds(kit), Recorded(calls)).upload(FILE))
        assertEquals(listOf("sync huddle-files.json.new", "move huddle-files.json", "put 0"), calls.take(3))
    }

    /** The disk, each sync and move there told to [calls]. */
    private class Recorded(private val calls: MutableList<String>) : ForwardingFileSystem(FileSystem.SYSTEM) {
        override fun atomicMove(source: Path, target: Path) {
            super.atomicMove(source, target)
            calls += "move ${target.name}"
        }

        override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
            val handle = super.openReadWrite(file, mustCreate, mustExist)
            return object : FileHandle(readWrite = true) {
                override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int = handle.read(fileOffset, array, arrayOffset, byteCount)
                override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) = handle.write(fileOffset, array, arrayOffset, byteCount)
                override fun protectedFlush() {
                    handle.flush()
                    calls += "sync ${file.name}"
                }
                override fun protectedResize(size: Long) = handle.resize(size)
                override fun protectedSize(): Long = handle.size()
                override fun protectedClose() = handle.close()
            }
        }
    }

    private companion object {
        val FILE = "F1".padEnd(22, 'x')
        const val FINER = 437L
    }
}
