package app.lyrify.huddle

import app.lyrify.data.LyricsStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

/**
 * What song files leave on the disk, byte for byte, as KJB 4.6 on Android does: the names, the bytes and huddle-files.json
 * after a send, a receive, a cut, a restart and a Camp (test resources, song-files/). I2d moves SongFiles to Okio and then to
 * :shared, and none of this may change: an update opens what the KJB before it left. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SongFilesGoldenTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = GoldenServer()
    private val bytes = Random(81).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 70_000)

    private fun phone(name: String, friend: String) =
        SongFilesGoldenPhone(folder.newFolder(name), server, Friend("f-$friend", friend, "o-$friend", "i-$friend", "ok", "ik", "j-$friend", addedAt = 1, level = 2))

    private fun resource(name: String): String = checkNotNull(javaClass.getResource("/song-files/$name")) { name }.readText()

    private fun SongFilesGoldenPhone.assertAs(name: String) = assertEquals(name, resource("$name.txt"), snapshot() + "\n")

    /** Kit's song sent to Wren, uploaded: Kit's phone, and the card Wren gets. */
    private suspend fun TestScope.sent(): Pair<SongFilesGoldenPhone, Card> {
        val kit = phone("kit", "Wren")
        val files = kit.files(backgroundScope)
        assertEquals(SendAnswer.SENT, files.send(kit.song(bytes), listOf("f-Wren"), note = "for the drive"))
        assertEquals(FileStep.DONE, files.upload(FILE))
        return kit to kit.cards.single().first
    }

    @Test
    fun `a song sent, its upload cut, KJB started again, and sent whole`() = runTest {
        val kit = phone("kit", "Wren")
        val files = kit.files(backgroundScope)
        assertEquals(SendAnswer.SENT, files.send(kit.song(bytes), listOf("f-Wren"), note = "for the drive"))
        kit.assertAs("send")

        // What each part was sealed from is on the disk before the part goes: its nonces never take other bytes.
        server.onPut = { part ->
            val plain = bytes.toList().chunked(Messages.FILE_PART_BYTES.toInt())[part].toByteArray()
            val digest = HuddleCrypto.encode(MessageDigest.getInstance("SHA-256").digest(plain))
            assertTrue("part $part", digest in File(kit.root, SongFilesGoldenPhone.BOOK).readText())
        }
        server.putsLeft = 0
        assertEquals(FileStep.RETRY, files.upload(FILE))
        kit.assertAs("send-cut")

        val again = kit.files(backgroundScope)
        again.start()
        kit.assertAs("send-cut")
        server.putsLeft = Int.MAX_VALUE
        assertEquals(FileStep.DONE, again.upload(FILE))
        kit.assertAs("send-done")
        assertEquals(resource("bucket.txt"), server.objects.entries.joinToString("") { (name, part) -> "$name ${part.size} ${SongFilesGoldenPhone.sha(part)}\n" })
    }

    @Test
    fun `a song received, its download cut, KJB started again, stopped as it was saved, and saved`() = runTest {
        val (_, card) = sent()
        val wren = phone("wren", "Kit")
        val files = wren.files(backgroundScope)
        files.received(wren.friends().single(), Message.Share("m1", SongFilesGoldenPhone.NOW, card))
        wren.assertAs("receive")

        server.getsLeft = 1
        assertEquals(FileStep.RETRY, files.receive(FILE))
        wren.assertAs("receive-cut")

        val again = wren.files(backgroundScope)
        again.start()
        wren.assertAs("receive-cut")
        server.getsLeft = Int.MAX_VALUE
        wren.afterCopy = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { again.receive(FILE) }.exceptionOrNull() is IllegalStateException)
        wren.assertAs("receive-saving")

        val last = wren.files(backgroundScope)
        last.start()
        server.acks = false
        assertEquals(FileStep.RETRY, last.receive(FILE))
        wren.assertAs("receive-saved")
        server.acks = true
        assertEquals(FileStep.DONE, last.receive(FILE))
        wren.assertAs("receive-done")
    }

    @Test
    fun `a Camp's song kept beside the library with its lyrics till the Camp is over`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val kit = phone("kit", "Wren")
            val sending = kit.files(scope)
            assertEquals(SendAnswer.SENT, sending.send(kit.song(bytes), listOf("f-Wren"), campId = "camp-1"))
            assertEquals(FileStep.DONE, sending.upload(FILE))
            val card = kit.cards.single().first
            val wren = phone("wren", "Kit")
            val files = wren.files(scope)
            files.received(wren.friends().single(), Message.Share("m1", SongFilesGoldenPhone.NOW, card, CardLyrics("[00:01.00]A paper lantern", LyricsStatus.SYNCED)))
            files.fetch(card.file!!, CampFetch.TEMPORARY)
            // The part's map is the last to go.
            withTimeout(10_000) {
                while (files.incoming.value[FILE]?.stage != FileStage.SAVED || File(wren.root, "received/$FILE.mp3.got").exists()) delay(10)
            }
            wren.assertAs("camp")
            files.ended()
            withTimeout(10_000) {
                while (files.incoming.value.isNotEmpty() || File(wren.root, "camp").list()!!.isNotEmpty()) delay(10)
            }
            wren.assertAs("camp-over")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a book an earlier KJB left is read whole and written on, and parts no row holds go`() = runTest {
        server.acks = false
        val wren = phone("wren", "Kit")
        File(wren.root, SongFilesGoldenPhone.BOOK).writeText(resource("earlier-book.json"))
        for (name in listOf("received/F2.mp3", "received/F2.mp3.got", "received/F9.mp3", "received/F9.mp3.got", "camp/F8.mp3", "camp/F8.lrc")) {
            File(wren.root, name).apply { parentFile!!.mkdirs() }.writeText("left")
        }
        wren.files(backgroundScope).start()
        wren.assertAs("earlier-book")
    }

    @Test
    fun `a book that is no book is kept beside it, the newest copy only, and started over`() = runTest {
        val wren = phone("wren", "Kit")
        File(wren.root, SongFilesGoldenPhone.BOOK).writeText("not a book")
        File(wren.root, "huddle-files-corrupt-1600000000000.json").writeText("an older one")
        wren.files(backgroundScope).start()
        wren.assertAs("not-a-book")
    }

    private companion object {
        val FILE = "F1".padEnd(22, 'x')
    }
}
