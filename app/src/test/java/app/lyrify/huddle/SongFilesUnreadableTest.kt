package app.lyrify.huddle

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import kotlin.random.Random

/** huddle-files.json that cannot be read now, over the files [SongFilesGoldenTest] holds: never an empty book, only one not there is. */
@OptIn(ExperimentalCoroutinesApi::class)
class SongFilesUnreadableTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = GoldenServer()
    private val bytes = Random(82).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 70_000)

    private fun phone(name: String, friend: String) =
        SongFilesGoldenPhone(folder.newFolder(name), server, Friend("f-$friend", friend, "o-$friend", "i-$friend", "ok", "ik", "j-$friend", addedAt = 1, level = 2))

    /** [body] with no file of this phone's to be reached, nor even looked for. */
    private suspend fun SongFilesGoldenPhone.closed(body: suspend () -> Unit) {
        assertTrue(root.setExecutable(false))
        try {
            body()
        } finally {
            assertTrue(root.setExecutable(true))
        }
    }

    /** Kit's song uploaded, and Wren's phone with its card: nothing of it fetched yet. */
    private suspend fun TestScope.received(): SongFilesGoldenPhone {
        val kit = phone("kit", "Wren")
        val sending = kit.files(backgroundScope)
        assertEquals(SendAnswer.SENT, sending.send(kit.song(bytes), listOf("f-Wren")))
        assertEquals(FileStep.DONE, sending.upload(FILE))
        val wren = phone("wren", "Kit")
        wren.files(backgroundScope).received(wren.friends().single(), Message.Share("m1", SongFilesGoldenPhone.NOW, kit.cards.single().first))
        return wren
    }

    @Test
    fun `the first change after the book was out of reach leaves every entry in it on the disk`() = runTest {
        val wren = received()
        val files = wren.files(backgroundScope)
        wren.closed { files.start() }
        assertTrue(files.getCopy("f-Kit", BRASS))

        val book = File(wren.root, SongFilesGoldenPhone.BOOK).readText()
        assertTrue("the change is written: $book", "Brass Bell" in book)
        assertTrue("the song on its way is still in it: $book", FILE in book)
    }

    @Test
    fun `a song on its way is still there once the book can be reached again, and lands`() = runTest {
        val wren = received()
        server.getsLeft = 1
        assertEquals(FileStep.RETRY, wren.files(backgroundScope).receive(FILE))
        server.getsLeft = Int.MAX_VALUE
        val before = wren.snapshot()

        val files = wren.files(backgroundScope)
        wren.closed {
            files.start()
            assertEquals("its job tries again", FileStep.RETRY, files.receive(FILE))
        }
        assertEquals(before, wren.snapshot())
        assertEquals(FileStep.DONE, files.receive(FILE))
        assertEquals(FileStage.SAVED, wren.files(backgroundScope).also { it.start() }.incoming.value.getValue(FILE).stage)
    }

    @Test
    fun `a song just sent goes up once the book can be reached again`() = runTest {
        val kit = phone("kit", "Wren")
        assertEquals(SendAnswer.SENT, kit.files(backgroundScope).send(kit.song(bytes), listOf("f-Wren")))

        val files = kit.files(backgroundScope)
        kit.closed {
            files.start()
            assertEquals("its job tries again", FileStep.RETRY, files.upload(FILE))
        }
        assertEquals(FileStep.DONE, files.upload(FILE))
        assertEquals(1, kit.cards.size)
    }

    @Test
    fun `a song all here whose file has expired is kept when the book is read only at the start's second look`() = runTest {
        val wren = received()
        wren.afterCopy = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { wren.files(backgroundScope).receive(FILE) }.exceptionOrNull() is IllegalStateException)
        val part = File(wren.root, "received/$FILE.mp3")
        assertTrue(part.isFile)

        val book = File(wren.root, SongFilesGoldenPhone.BOOK)
        assertTrue(book.setReadable(false))
        val queued = ArrayList<String>()
        val jobs = object : FilePhone by wren {
            override fun receiveLater(fileId: String, wifiOnly: Boolean, follow: Boolean) {
                queued += fileId
            }
        }
        val files = SongFiles(
            wren, server, server, jobs, File(wren.root, "received"), book, GoldenServer.HOST, listOf(GoldenServer.HOST),
            { GoldenServer.END + 1 }, SecureRandom(), backgroundScope, log = { book.setReadable(true) },
        )
        files.start()
        assertTrue("read again meanwhile", book.canRead())
        assertTrue("its part stays", part.isFile)
        files.start()
        assertTrue("its part stays", part.isFile)
        // Receiving, as the run that stopped left it, till the job this start queued saves it.
        assertEquals(listOf(FILE), queued)
        assertEquals(FileStep.DONE, files.receive(FILE))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(FILE).stage)
    }

    @Test
    fun `an ask's notification stays while the book cannot be read, and is answered after`() = runTest {
        val wren = phone("wren", "Kit")
        val book = File(wren.root, SongFilesGoldenPhone.BOOK)
        book.writeText(checkNotNull(javaClass.getResource("/song-files/earlier-book.json")).readText())
        val files = wren.files(backgroundScope)
        val answered = ArrayList<Boolean>()

        assertTrue(book.setReadable(false))
        files.reply("f-Kit", BRASS, send = false, done = answered::add).join()
        assertTrue(book.setReadable(true))
        assertEquals("not answered", listOf(false), answered)

        files.reply("f-Kit", BRASS, send = false, done = answered::add).join()
        assertEquals(listOf(false, true), answered)
        assertTrue(files.asks.value.none { it.song == BRASS })
    }

    private companion object {
        val FILE = "F1".padEnd(22, 'x')
        val BRASS = CardSong("Brass Bell", null, null, 187_500)
    }
}
