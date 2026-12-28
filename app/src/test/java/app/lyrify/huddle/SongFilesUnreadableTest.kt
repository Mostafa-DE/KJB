package app.lyrify.huddle

import app.lyrify.library.Song
import app.lyrify.settings.ReceivedSongs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

        wren.queued.clear()
        var reads = 0
        val files = SongFiles(
            wren, server, server, wren, File(wren.root, "received").toOkioPath(), wren.book().toOkioPath(), GoldenServer.HOST, listOf(GoldenServer.HOST),
            { GoldenServer.END + 1 }, SecureRandom(), backgroundScope, retryMs = listOf(1),
            readBook = { book -> if (reads++ == 0) throw IOException("out of reach") else book.toFile().readBytes() },
        )
        files.start()
        assertTrue("its part stays", part.isFile)
        files.start()
        assertTrue("its part stays", part.isFile)
        // Receiving, as the run that stopped left it, till the job queued saves it.
        assertEquals(setOf(FILE), wren.queued.toSet())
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

    /** [found] within a few seconds of the clock on the wall, as the disk takes them; false when it never is. */
    private suspend fun soon(found: () -> Boolean): Boolean = withContext(Dispatchers.Default) {
        withTimeoutOrNull(5_000) {
            while (!found()) delay(5)
            true
        } ?: false
    }

    private fun SongFilesGoldenPhone.book() = File(root, SongFilesGoldenPhone.BOOK)

    @Test
    fun `a song and an ask that come once while the book is out of reach are taken in once it is back, in their order`() = runTest {
        val kit = phone("kit", "Wren")
        val sending = kit.files(backgroundScope)
        assertEquals(SendAnswer.SENT, sending.send(kit.song(bytes), listOf("f-Wren")))
        assertEquals(FileStep.DONE, sending.upload(FILE))
        val card = kit.cards.single().first
        val wren = phone("wren", "Kit")
        wren.book().writeText(checkNotNull(javaClass.getResource("/song-files/earlier-book.json")).readText())
        val friend = wren.friends().single()
        fun signal(id: String, type: CampSignalType, fileId: String?) = Message.CampSignal(id, SongFilesGoldenPhone.NOW, campId = null, type = type, song = TIN, hash = "test:tin", fileId = fileId)

        val files = wren.files(backgroundScope)
        wren.closed {
            files.received(friend, Message.Share("m1", SongFilesGoldenPhone.NOW, card))
            // The newer ask for a song stands for the older one.
            files.received(friend, signal("m2", CampSignalType.RESEND, "older"))
            files.received(friend, signal("m3", CampSignalType.RESEND, "newer"))
        }
        assertTrue("the song is on its way", soon { FILE in wren.queued })
        assertTrue("the asks are kept", soon { files.asks.value.any { it.fileId == "newer" } })
        assertEquals(listOf("newer"), files.asks.value.filter { it.song == TIN }.map { it.fileId })
        val book = wren.book().readText()
        assertTrue("on the disk: $book", FILE in book && "newer" in book)
        assertTrue("what was in it too: $book", "Brass Bell" in book)
        assertEquals(FileStep.DONE, files.receive(FILE))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(FILE).stage)
    }

    @Test
    fun `what is under way is queued once the book is back, with no new start`() = runTest {
        val wren = received()
        wren.queued.clear()
        val files = wren.files(backgroundScope)
        wren.closed {
            files.start()
            files.resume()
            assertTrue(wren.queued.isEmpty())
        }
        assertTrue(soon { FILE in wren.queued })
    }

    @Test
    fun `No thanks and Get their copy say they did not work while the book is out of reach, and work after`() = runTest {
        val wren = received()
        wren.book().writeText(wren.book().readText().replace("\"stage\":\"WAITING\"", "\"stage\":\"OTHER_COPY\""))
        val files = wren.files(backgroundScope)
        wren.closed {
            assertFalse(files.decline(FILE))
            assertFalse(files.getCopy("f-Kit", BRASS))
            assertTrue("nobody is woken for it", wren.posts.isEmpty())
        }
        assertTrue(files.decline(FILE))
        assertTrue(files.incoming.value.isEmpty())
        assertTrue(files.getCopy("f-Kit", BRASS))
        assertEquals(BRASS, files.wants.value.single().song)
    }

    @Test
    fun `Get their copy says it did not work when the ask could not be written`() = runTest {
        val wren = phone("wren", "Kit")
        val aside = File(wren.root, SongFilesGoldenPhone.BOOK + ".new/full").apply { mkdirs() }
        assertFalse(wren.files(backgroundScope).getCopy("f-Kit", BRASS))
        assertTrue(aside.parentFile!!.deleteRecursively())
        assertTrue(wren.files(backgroundScope).getCopy("f-Kit", BRASS))
    }

    @Test
    fun `a song sent, an ask answered and an ask to send again wait while the book cannot be read, and nobody hears of them`() = runTest {
        val kit = phone("kit", "Wren")
        val book = kit.book()
        val ask = ResendAsk("f-Wren", TIN, "test:tin", "older", SongFilesGoldenPhone.NOW)
        kit.files(backgroundScope).received(kit.friends().single(), Message.CampSignal("m1", SongFilesGoldenPhone.NOW, campId = null, type = CampSignalType.RESEND, song = TIN, hash = "test:tin", fileId = "older"))
        val before = book.readText()
        assertTrue("older" in before)

        val files = kit.files(backgroundScope)
        assertTrue(book.setReadable(false))
        assertEquals(SendAnswer.NO_ANSWER, files.send(kit.song(bytes), listOf("f-Wren")))
        assertEquals("a Camp's too", SendAnswer.NO_ANSWER, files.send(kit.song(bytes), listOf("f-Wren"), campId = "k".repeat(22)))
        assertNull(files.canSend(ask))
        assertEquals(false, files.sendAgain(ask))
        assertFalse(files.dismiss(ask))
        assertFalse(files.askAgain(FILE))
        assertTrue(book.setReadable(true))
        assertTrue(kit.posts.isEmpty() && kit.cards.isEmpty())
        assertEquals(before, book.readText())
        // The server was asked for no file meanwhile: this one is its first.
        assertEquals(SendAnswer.SENT, files.send(kit.song(bytes), listOf("f-Wren")))
        assertTrue(FILE in book.readText())
    }

    /** [wren]'s KJB, its book read by [readBook] and again after a second; its work in [scope]. */
    private fun started(wren: SongFilesGoldenPhone, scope: CoroutineScope, phone: FilePhone = wren, fileSystem: FileSystem = FileSystem.SYSTEM, readBook: (File) -> ByteArray?) = SongFiles(
        wren, server, server, phone, File(wren.root, "received").toOkioPath(), wren.book().toOkioPath(), GoldenServer.HOST, listOf(GoldenServer.HOST),
        { SongFilesGoldenPhone.NOW }, SecureRandom(), scope, retryMs = listOf(1_000), readBook = { readBook(it.toFile()) }, fileSystem = fileSystem,
    )

    private fun ask(number: Int) = Message.CampSignal(
        "a$number", SongFilesGoldenPhone.NOW, campId = null, type = CampSignalType.RESEND, song = TIN.copy(title = "Tin Whistle $number"), hash = "test:$number", fileId = "file-$number",
    )

    @Test
    fun `the book is read again by one reader however many messages wait, which ends once it is read`() = runTest {
        val wren = received()
        wren.queued.clear()
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext.job))
        var away = true
        val reads = CopyOnWriteArrayList<Long>()
        val files = started(wren, scope) { book ->
            reads += testScheduler.currentTime
            if (away) throw IOException("out of reach") else book.readBytes()
        }
        val before = scope.coroutineContext.job.children.count()
        repeat(5) { files.received(wren.friends().single(), ask(it)) }
        val from = reads.size
        assertTrue("read again", soon { reads.size >= from + 6 })
        val gaps = reads.drop(from).zipWithNext { one, next -> next - one }
        assertTrue("once a second: $gaps", gaps.all { it == 1_000L })
        away = false
        assertTrue("the reader ends", soon { files.asks.value.size == 5 && scope.coroutineContext.job.children.count() == before })
        assertEquals(listOf(FILE), wren.queued)
    }

    @Test
    fun `a hundred messages of each friend's wait for the book, the first ones`() = runTest {
        val wren = received()
        val kit = wren.friends().single()
        val auk = kit.copy(id = "f-Auk", name = "Auk")
        var away = true
        val files = started(wren, backgroundScope) { book -> if (away) throw IOException("out of reach") else book.readBytes() }
        repeat(101) { files.received(kit, ask(it)) }
        files.received(auk, ask(0))
        away = false
        assertTrue("Auk's too", soon { files.asks.value.any { it.friendId == auk.id } })
        assertEquals((0 until 100).map { "file-$it" }, files.asks.value.filter { it.friendId == kit.id }.map { it.fileId })
    }

    @Test
    fun `a new install with no book yet takes a song at once`() = runTest {
        val wren = received()
        assertEquals(listOf(FILE), wren.queued)
        assertTrue(FILE in wren.book().readText())

        val auk = phone("auk", "Kit").files(backgroundScope)
        auk.start()
        auk.resume()
        assertTrue("nothing to say no to", auk.decline(FILE))
    }

    @Test
    fun `a start that could not read the book ends with it, before a Camp's song that came meanwhile`() = runTest {
        val kit = phone("kit", "Wren")
        val sending = kit.files(backgroundScope)
        assertEquals(SendAnswer.SENT, sending.send(kit.song(bytes), listOf("f-Wren")))
        assertEquals(SendAnswer.SENT, sending.send(kit.song(bytes.reversedArray()), listOf("f-Wren"), campId = "k".repeat(22)))
        val camps = "F2".padEnd(22, 'x')
        for (file in listOf(FILE, camps)) assertEquals(FileStep.DONE, sending.upload(file))
        val cards = kit.cards.map { it.first }.associateBy { checkNotNull(it.file).fileId }
        val wren = phone("wren", "Kit")
        wren.files(backgroundScope).received(wren.friends().single(), Message.Share("m1", SongFilesGoldenPhone.NOW, cards.getValue(FILE)))
        wren.book().writeText(wren.book().readText().replace("\"expiresAt\":${GoldenServer.END}", "\"expiresAt\":1"))
        val left = listOf("received/older.mp3", "camp/older.mp3").map { File(wren.root, it).apply { parentFile!!.mkdirs() }.apply { writeText("left") } }

        val files = wren.files(backgroundScope)
        wren.closed {
            files.start()
            files.fetch(checkNotNull(cards.getValue(camps).file), CampFetch.TEMPORARY)
        }
        assertTrue("what is left over goes", soon { left.none(File::exists) })
        assertEquals(FileStage.EXPIRED, files.incoming.value.getValue(FILE).stage)
        assertTrue("the Camp's song lands", soon { files.incoming.value[camps]?.stage == FileStage.SAVED })
        assertTrue(File(wren.root, "camp/$camps.mp3").isFile)
    }

    @Test
    fun `a book that is none and cannot be kept aside leaves no cut copy at each try`() = runTest {
        val wren = phone("wren", "Kit")
        wren.book().writeText("no book")
        fun copies() = wren.root.listFiles().orEmpty().filter { "corrupt" in it.name }
        val full = AtomicBoolean(true)
        val left = CopyOnWriteArrayList<Int>()
        // A full disk: the file is made, and its bytes don't fit.
        val disk = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
                val handle = super.openReadWrite(file, mustCreate, mustExist)
                if ("corrupt" !in file.name || !full.get()) return handle
                handle.close()
                throw IOException("full")
            }
        }
        val files = started(wren, backgroundScope, fileSystem = disk) { book ->
            left += copies().size
            book.readBytes()
        }
        files.start()
        assertTrue("tried again", soon { left.size >= 3 })
        assertEquals("no book", wren.book().readText())
        assertEquals(setOf(0), left.toSet())

        full.set(false)
        assertTrue("started over", soon { wren.book().readText() != "no book" })
        assertEquals("no book", copies().single().readText())
    }

    @Test
    fun `a friend's cards with no file take no place among the messages waiting`() = runTest {
        val wren = phone("wren", "Kit")
        val kit = wren.friends().single()
        val away = AtomicBoolean(true)
        val files = started(wren, backgroundScope) { if (away.get()) throw IOException("out of reach") else "{}".toByteArray() }
        repeat(100) { files.received(kit, Message.Share("c$it", SongFilesGoldenPhone.NOW, Card(CardKind.SONG, listOf(TIN)))) }
        files.received(kit, ask(0))
        away.set(false)
        assertTrue("the ask is kept", soon { files.asks.value.any { it.fileId == "file-0" } })
    }

    /** [wren]'s phone, [first] run as the first message waiting is taken in. */
    private fun asTaken(wren: SongFilesGoldenPhone, first: suspend () -> Unit): FilePhone = object : FilePhone by wren {
        private val taken = AtomicBoolean()

        override suspend fun receivedSongs(): ReceivedSongs {
            if (taken.compareAndSet(false, true)) first()
            return ReceivedSongs.ALWAYS_KEEP
        }
    }

    @Test
    fun `an ask that comes as the waiting ones are taken in stays behind them`() = runTest {
        val wren = received()
        val card = Message.Share("m1", SongFilesGoldenPhone.NOW, Card(CardKind.SONG, listOf(TIN), file = WAITING))
        val kit = wren.friends().single()
        val taking = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val away = AtomicBoolean(true)
        val files = started(wren, backgroundScope, asTaken(wren) { taking.complete(Unit); go.await() }) { book -> if (away.get()) throw IOException("out of reach") else book.readBytes() }
        files.received(kit, card)
        files.received(kit, ask(0).copy(fileId = "older"))
        files.received(kit, ask(1))
        away.set(false)
        taking.await()
        // The newer ask for a song stands for the older one.
        files.received(kit, ask(0).copy(id = "a1", fileId = "newer"))
        go.complete(Unit)
        assertTrue("the last one stands, behind those that waited", soon { files.asks.value.map { it.fileId } == listOf("file-1", "newer") })
        files.received(kit, ask(2))
        assertEquals("with none waiting, taken at once", listOf("file-1", "newer", "file-2"), files.asks.value.map { it.fileId })
    }

    @Test
    fun `an error in one message waiting does not hold up the next ones`() = runTest {
        val wren = received()
        val card = Message.Share("m1", SongFilesGoldenPhone.NOW, Card(CardKind.SONG, listOf(TIN), file = WAITING))
        val kit = wren.friends().single()
        // An error not caught is told below, by what is missing.
        val scope = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext.job) + CoroutineExceptionHandler { _, _ -> })
        val away = AtomicBoolean(true)
        val files = started(wren, scope, asTaken(wren) { throw OutOfMemoryError("test") }) { book -> if (away.get()) throw IOException("out of reach") else book.readBytes() }
        files.received(kit, card)
        repeat(2) { files.received(kit, ask(it)) }
        away.set(false)
        assertTrue("both are taken in", soon { files.asks.value.size == 2 })
        assertEquals(listOf("file-0", "file-1"), files.asks.value.map { it.fileId })
    }

    @Test
    fun `a Camp's song waits with the messages for the library, and is not fetched once its Camp was left`() = runTest {
        val kit = phone("kit", "Wren")
        val sending = kit.files(backgroundScope)
        assertEquals(SendAnswer.SENT, sending.send(kit.song(bytes), listOf("f-Wren"), campId = "k".repeat(22)))
        assertEquals(SendAnswer.SENT, sending.send(kit.song(bytes.reversedArray()), listOf("f-Wren"), campId = "l".repeat(22)))
        val next = "F2".padEnd(22, 'x')
        for (file in listOf(FILE, next)) assertEquals(FileStep.DONE, sending.upload(file))
        val songs = kit.cards.map { checkNotNull(it.first.file) }.associateBy { it.fileId }

        val wren = phone("wren", "Kit")
        val asked = CompletableDeferred<Unit>()
        val library = CompletableDeferred<List<Song>>()
        val away = AtomicBoolean(true)
        val slow = object : FilePhone by wren {
            override suspend fun songs(): List<Song> {
                asked.complete(Unit)
                return library.await()
            }
        }
        val files = started(wren, backgroundScope, slow) { if (away.get()) throw IOException("out of reach") else null }
        files.received(wren.friends().single(), Message.CampSignal("m1", SongFilesGoldenPhone.NOW, campId = null, type = CampSignalType.WANT, song = TIN))
        away.set(false)
        asked.await()

        files.fetch(songs.getValue(FILE), CampFetch.TEMPORARY)
        // Long enough for a fetch that does not wait.
        withContext(Dispatchers.Default) { withTimeoutOrNull(500) { while (FILE !in files.incoming.value) delay(5) } }
        assertNull("it waits", files.incoming.value[FILE])
        files.ended()
        files.fetch(songs.getValue(next), CampFetch.TEMPORARY)
        library.complete(emptyList())
        assertTrue("the next Camp's song lands", soon { files.incoming.value[next]?.stage == FileStage.SAVED })
        assertNull("the Camp left: nothing of its song", files.incoming.value[FILE])
        assertEquals(listOf(next), wren.queued)
    }

    @Test
    fun `a song whose friend's ask cannot be read does not go, and answers it after`() = runTest {
        val kit = phone("kit", "Wren")
        val song = kit.song(bytes)
        // A library not read keeps the ask for the page.
        val unread = object : FilePhone by kit {
            override suspend fun songs(): List<Song>? = null
        }
        started(kit, backgroundScope, unread) { null }.received(kit.friends().single(), Message.CampSignal("m1", SongFilesGoldenPhone.NOW, campId = null, type = CampSignalType.WANT, song = Messages.song(song)))
        assertTrue("Paper Lantern" in kit.book().readText())

        val reads = AtomicInteger()
        val files = started(kit, backgroundScope) { book -> if (reads.getAndIncrement() == 0) throw IOException("out of reach") else book.readBytes() }
        assertEquals(SendAnswer.NO_ANSWER, files.send(song, listOf("f-Wren")))
        assertTrue(kit.cards.isEmpty())
        assertEquals(SendAnswer.SENT, files.send(song, listOf("f-Wren")))
        assertTrue("the ask is answered", files.asks.value.isEmpty())
    }

    private companion object {
        val TIN = CardSong("Tin Whistle", null, null, 95_000)
        val FILE = "F1".padEnd(22, 'x')
        val WAITING = SongFile("test:tin", "mp3", "F9".padEnd(22, 'x'), GoldenServer.HOST, 200_000, 1, GoldenServer.END, key = "k", token = "t")
        val BRASS = CardSong("Brass Bell", null, null, 187_500)
    }
}
