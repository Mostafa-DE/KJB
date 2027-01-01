package app.lyrify.huddle

import android.content.ContextWrapper
import app.lyrify.data.LyricsStatus
import app.lyrify.data.SharedWrites
import app.lyrify.downloads.DownloadFolders
import app.lyrify.library.FolderSource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistsRepository
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.playlistsStore
import app.lyrify.lyrics.LrcFormat
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.CampSettings
import app.lyrify.settings.ReceivedSongs
import app.lyrify.settings.Settings
import app.lyrify.ui.CopyState
import app.lyrify.ui.PanelLyrics
import app.lyrify.ui.campGetting
import app.lyrify.ui.copyState
import app.lyrify.ui.picture
import app.lyrify.ui.readLrc
import app.lyrify.ui.shown
import app.lyrify.ui.songLyrics
import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Sending and receiving song files (spec 3, lane A2): the sealed records, the upload in parts, the download by record
 * into a sparse file, resumed, checked, saved and acknowledged; expiry and Ask again; Wi-Fi only; the full disk's small
 * cache; the player reading a file still arriving. A fake server and bucket, made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SongFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val host = "kjb-huddle.up.railway.app"
    private val key = ByteArray(32) { it.toByte() }
    private val wren = friend("f-wren", "Wren")
    private val juniper = friend("f-juniper", "Juniper")
    private val rook = friend("f-rook", "Rook", level = 1)
    private val robbet = friend("f-robbet", "Robbet")
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)

    /** The song of a Camp's end-to-end test, not over however long its looks take. */
    private val dayLong = lantern.copy(durationMs = DAY_MS)

    // The sealed format

    @Test
    fun `a record opens only with its key, at its own place, as the last or not, untouched`() {
        val plain = Random(1).nextBytes(FileSeal.RECORD_BYTES)
        val sealed = FileSeal.seal(key, 3, last = false, plain)
        assertEquals(FileSeal.SEALED_RECORD_BYTES, sealed.size)
        assertArrayEquals(plain, FileSeal.open(key, 3, last = false, sealed))
        // Tampered: one bit.
        assertNull(FileSeal.open(key, 3, last = false, sealed.copyOf().also { it[100] = (it[100].toInt() xor 1).toByte() }))
        // Reordered: record 3 read as record 4.
        assertNull(FileSeal.open(key, 4, last = false, sealed))
        // Truncated: a record that was not the last read as the last one.
        assertNull(FileSeal.open(key, 3, last = true, sealed))
        assertNull(FileSeal.open(key, 3, last = false, sealed.copyOf(sealed.size - 1)))
        assertNull(FileSeal.open(ByteArray(32), 3, last = false, sealed))
        // The last record is shorter.
        val tail = Random(2).nextBytes(100)
        assertEquals(116, FileSeal.seal(key, 7, last = true, tail).size)
        assertArrayEquals(tail, FileSeal.open(key, 7, last = true, FileSeal.seal(key, 7, last = true, tail)))
        assertEquals(1, FileSeal.records(1))
        assertEquals(16, FileSeal.records(Messages.FILE_PART_BYTES))
        assertEquals(17, FileSeal.records(Messages.FILE_PART_BYTES + 1))
    }

    @Test
    fun `records and parts seal byte for byte as before the move to shared (T-A6b-1)`() = runTest {
        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        fun sha(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val bytes = Random(61).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 70_000)
        fun record(index: Int) = bytes.copyOfRange(index * FileSeal.RECORD_BYTES, minOf(bytes.size, (index + 1) * FileSeal.RECORD_BYTES))
        assertEquals(34, FileSeal.records(bytes.size.toLong()))
        assertEquals(4_464, FileSeal.length(bytes.size.toLong(), 33))
        assertEquals(FileSeal.SEALED_RECORD_BYTES.toLong(), FileSeal.offset(17))
        assertEquals("c2ea9bbc429a394d3635fd21d3f207beffe8ddd68c45fa373e8a22ac22ffc221", sha(FileSeal.seal(key, 0, last = false, record(0))))
        assertEquals("12c4460693e432b1817a61864c7f680e95c45bed9fe38e65f778b446f02ba73c", sha(FileSeal.seal(key, 17, last = false, record(17))))
        assertEquals("387f6e89df839e76ffb493aba892ea7a8496fa9ea12aabdcd1e4db8f4e05272c", sha(FileSeal.seal(key, 33, last = true, record(33))))
        assertEquals("f9c3a148c86daff5c180761e6509eda2fea981", hex(FileSeal.seal(key, 5, last = true, "abc".encodeToByteArray())))

        // Sent: each part is kept by the SHA-256 of its plain bytes before it goes (no answer here), and its records open
        // with the card's key.
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        assertEquals(SendAnswer.SENT, sender.files(backgroundScope).send(sender.song(bytes), listOf(wren.id)))
        val fileId = server.files.keys.single()
        server.putsLeft = 0
        assertEquals(FileStep.RETRY, sender.files(backgroundScope).upload(fileId))
        val book = File(sender.root, "huddle-files.json").readText()
        for (digest in listOf("HAOPDlMbGrJUGxvcxaPa1dQFDnisrX3LvF2MlJzAhKA", "V7JSyv0ygw7dV3Xe3ahXagPeGMIjaIMSsp9hgg1usCs", "hqBveny7p5nWRjzUbB1KYbokG7HngMSiDvI4OKhRkN8")) {
            assertTrue(digest, digest in book)
        }
        server.putsLeft = Int.MAX_VALUE
        assertEquals(FileStep.DONE, sender.files(backgroundScope).upload(fileId))
        val cardKey = HuddleCrypto.decode(sender.friends.cards.last().second.file!!.key!!)!!
        val parts = (0..2).map { server.objects.getValue("f/$fileId/${"%04d".format(it)}") }
        assertEquals(listOf(1_048_832, 1_048_832, 70_032), parts.map { it.size })
        val opened = (0 until 34).map { index ->
            val part = parts[index / FileSeal.PART_RECORDS]
            val at = FileSeal.offset(index).toInt()
            FileSeal.open(cardKey, index, index == 33, part.copyOfRange(at, minOf(part.size, at + FileSeal.SEALED_RECORD_BYTES)))!!
        }
        assertArrayEquals(bytes, opened.fold(ByteArray(0)) { all, record -> all + record })
    }

    @Test
    fun `a received song goes into the kjb folder there is, any case, else a new Music_kjb`() {
        val root = folder.newFolder("storage")
        // None yet: Music/kjb, made when the song is saved.
        assertEquals(File(root, "Music/kjb"), SongFiles.kjbFolder(root))
        // One inside Music, in any case.
        File(root, "Music/KJB").mkdirs()
        assertEquals(File(root, "Music/KJB"), SongFiles.kjbFolder(root))
        // A top folder holding the library comes first; a file named kjb is no folder.
        File(root, "Kjb").writeText("not a folder")
        assertEquals(File(root, "Music/KJB"), SongFiles.kjbFolder(root))
        File(root, "Kjb").delete()
        File(root, "kjb").mkdirs()
        assertEquals(File(root, "kjb"), SongFiles.kjbFolder(root))
    }

    // Sending and receiving

    @Test
    fun `a song goes up in sealed parts and comes down whole, saved, acknowledged and gone from the server`() = runTest {
        val bytes = Random(3).nextBytes((2.5 * Messages.FILE_PART_BYTES).toInt())
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren, rook))
        val receiver = Side("receiver", server, listOf(juniper))
        val song = sender.song(bytes)

        assertEquals(SendAnswer.SENT, sender.files(backgroundScope).send(song, listOf(wren.id, rook.id), note = "for you"))
        val fileId = server.files.keys.single()
        assertEquals(listOf(fileId), sender.phone.uploads)
        // Rook's KJB is older: the song's card alone, at once; Wren's waits for the upload.
        assertEquals(listOf(rook.id), sender.friends.cards.map { it.first })
        assertNull(sender.friends.cards.single().second.file)

        assertEquals(FileStep.DONE, sender.files(backgroundScope).upload(fileId))
        assertEquals(3, server.puts.size)
        assertTrue(server.files.getValue(fileId).complete)
        val (to, card) = sender.friends.cards.last()
        assertEquals(wren.id, to)
        assertEquals("for you", card.note)
        val file = card.file!!
        assertEquals(fileId, file.fileId)
        assertEquals(host, file.host)
        assertEquals(bytes.size.toLong(), file.size)
        assertEquals(3, file.parts)
        assertEquals("mp3", file.ext)
        assertEquals(sender.phone.hashOf(bytes), file.hash)
        assertNotNull(file.key)
        assertNotNull(file.token)
        // The server holds no song: every part is sealed.
        server.objects.values.forEach { part -> assertFalse(part.asList().windowed(64, 4096).any { it in bytes.asList().windowed(64, 4096) }) }

        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(listOf(fileId to false), receiver.phone.receives)
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        assertEquals(FileStep.DONE, files.receive(fileId))
        val saved = files.incoming.value.getValue(fileId)
        assertEquals(FileStage.SAVED, saved.stage)
        assertArrayEquals(bytes, File(saved.saved!!).readBytes())
        assertEquals("scanned into the library as PhoneFiles.save does", listOf(saved.saved), receiver.phone.scans)
        assertEquals(listOf("ack $fileId"), server.calls.filter { it.startsWith("ack") })
        assertTrue("every recipient has it: the file ends", fileId !in server.files)
        assertEquals("no partial file left behind", emptyList<String>(), receiver.dir.list().orEmpty().toList())
    }

    @Test
    fun `a download stopped half way goes on from the records it has`() = runTest {
        val bytes = Random(4).nextBytes(3 * Messages.FILE_PART_BYTES.toInt() - 1_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val first = receiver.files(backgroundScope)
        first.received(juniper, Message.Share("m1", 2_000, card))
        // The network goes after 2 of the 3 parts.
        server.getsLeft = 2
        assertEquals(FileStep.RETRY, first.receive(fileId))
        assertEquals(FileStage.RECEIVING, first.incoming.value.getValue(fileId).stage)
        assertEquals(setOf(0, 1), server.gets.map { it.part }.toSet())
        server.getsLeft = Int.MAX_VALUE
        server.gets.clear()

        // KJB started again: the next run reads what is here and asks only for the rest.
        val again = receiver.files(backgroundScope)
        assertEquals(FileStep.DONE, again.receive(fileId))
        assertEquals("only the third part's records", setOf(2), server.gets.map { it.part }.toSet())
        assertArrayEquals(bytes, File(again.incoming.value.getValue(fileId).saved!!).readBytes())
    }


    @Test
    fun `a download the disk stops part way keeps the records it has, and goes on from them`() = runTest {
        val bytes = Random(120).nextBytes(3 * Messages.FILE_PART_BYTES.toInt() - 1_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val first = receiver.files(backgroundScope)
        first.received(juniper, Message.Share("m1", 2_000, card))
        server.getsLeft = 2
        assertEquals(FileStep.RETRY, first.receive(fileId))
        server.getsLeft = Int.MAX_VALUE
        // The disk takes no more of it: each write to the part throws, as on a full one.
        val part = File(receiver.dir, "$fileId.${card.file!!.ext}")
        assertTrue(part.setWritable(false) && !part.canWrite())
        assertEquals("the job is tried again", FileStep.RETRY, runCatching { receiver.files(backgroundScope).receive(fileId) }.getOrElse { it })
        assertTrue(part.setWritable(true))
        server.gets.clear()

        val again = receiver.files(backgroundScope)
        assertEquals(FileStep.DONE, again.receive(fileId))
        assertEquals("only the third part's records", setOf(2), server.gets.map { it.part }.toSet())
        assertArrayEquals(bytes, File(again.incoming.value.getValue(fileId).saved!!).readBytes())
    }

    @Test
    fun `a download stopped half way needs room only for the records it lacks`() = runTest {
        val bytes = Random(17).nextBytes(3 * Messages.FILE_PART_BYTES.toInt() - 1_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        server.getsLeft = 2
        assertEquals(FileStep.RETRY, files.receive(fileId))
        server.getsLeft = Int.MAX_VALUE
        // Two thirds of it are on the disk already: room for the third is enough.
        receiver.phone.free = bytes.size.toLong() / 2

        assertEquals(FileStep.DONE, files.receive(fileId))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
    }

    @Test
    fun `a download the disk stops stays under way, and by the next run goes on or finds no room`() = runTest {
        val server = FakeFiles { 1_000L }
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        val songs = listOf(118, 119).map { seed ->
            val (fileId, card) = sent(server, Random(seed).nextBytes(200_000), backgroundScope)
            files.received(juniper, Message.Share("m$seed", 2_000, card))
            // A folder where its part goes: writing it throws, as on a full disk.
            File(receiver.dir, "$fileId.${card.file!!.ext}").mkdirs()
            fileId
        }
        for (fileId in songs) {
            assertEquals("the job is tried again", FileStep.RETRY, runCatching { files.receive(fileId) }.getOrElse { it })
            assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        }

        receiver.dir.listFiles()!!.single { it.name.startsWith(songs[0]) }.delete()
        assertEquals(FileStep.DONE, files.receive(songs[0]))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(songs[0]).stage)

        receiver.phone.room = false
        assertEquals(FileStep.FAILED, files.receive(songs[1]))
        assertEquals(FileStage.NO_ROOM, files.incoming.value.getValue(songs[1]).stage)
        // In the app the next run is WorkManager's.
        assertTrue(File("src/main/java/app/lyrify/huddle/PhoneFiles.kt").readText().substringAfter("override suspend fun doWork()").substringBefore("override suspend fun getForegroundInfo").let { it.contains("files.receive(fileId, null)") && it.contains("FileStep.RETRY -> Result.retry()") })
    }

    @Test
    fun `a whole song whose library cannot be read is tried again before its part is read for the hash (c5 r2 P3-7)`() = runTest {
        val bytes = Random(37).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        receiver.phone.unreadable = true
        assertEquals(FileStep.RETRY, files.receive(fileId))
        assertEquals(0, receiver.phone.hashes)
        receiver.phone.unreadable = false
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
    }

    @Test
    fun `a card that comes while KJB starts keeps its part through the start's clean-up (c5 P3-6)`() = runTest {
        val server = FakeFiles { 1_000L }
        val (heldId, heldCard) = sent(server, Random(38).nextBytes(100_000), backgroundScope)
        val (fileId, card) = sent(server, Random(39).nextBytes(100_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        // A friend's card a Camp held: the start gives the Camp's token back before it cleans up.
        val held = heldCard.file!!
        files.putIncoming(listOf(IncomingFile(heldId, null, lantern, held.copy(token = "t-camp"), FileStage.SAVED, at = 900, temporary = true, card = IncomingFile(heldId, juniper.id, lantern, held, FileStage.HELD, at = 900))))
        val part = File(receiver.dir, "$fileId.${card.file!!.ext}")
        var first = true
        server.beforeAck = {
            if (first) {
                first = false
                files.received(juniper, Message.Share("m2", 2_000, card))
                part.apply { parentFile!!.mkdirs() }.writeText("records")
            }
        }
        files.start()
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        assertTrue(part.isFile)
    }

    @Test
    fun `a friend's card whose file a Camp's copy downloads shows that download's progress (c5 r10 P3-1)`() = runTest {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(40).nextBytes(100_000), backgroundScope)
        val files = Side("receiver", server, listOf(juniper)).files(backgroundScope)
        val file = card.file!!
        val waiting = IncomingFile(fileId, juniper.id, lantern, file, FileStage.WAITING, at = 900)
        files.putIncoming(listOf(IncomingFile(fileId, null, lantern, file.copy(token = "t-camp"), FileStage.RECEIVING, got = 3, at = 900, temporary = true, card = waiting)))
        val shown = files.cards.first { fileId in it }.getValue(fileId)
        assertEquals(waiting.copy(stage = FileStage.RECEIVING, got = 3), shown)
    }

    @Test
    fun `a saved song deleted since is on no friend's card once the library is read again, and is again once saved anew`() = runTest {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(41).nextBytes(100_000), backgroundScope)
        val files = Side("receiver", server, listOf(juniper)).files(backgroundScope)
        val saved = File(folder.root, "Kit Calloway - Paper Lantern.mp3").apply { writeText("audio") }
        val row = IncomingFile(fileId, juniper.id, lantern, card.file!!, FileStage.SAVED, saved = saved.path, at = 900)
        suspend fun shows(rows: Map<String, IncomingFile>, at: String) {
            withContext(Dispatchers.IO) { withTimeoutOrNull(5_000) { files.cards.first { it == rows } } }
            assertEquals(at, rows, files.cards.value)
        }
        files.putIncoming(listOf(row))
        files.lookAgain()
        shows(mapOf(fileId to row), "on the disk, the library still to list it")
        assertTrue(saved.delete())
        files.lookAgain()
        shows(emptyMap(), "deleted")
        assertEquals("a Camp and an ask still know of it", mapOf(fileId to row), files.incoming.value)
        saved.writeText("audio")
        files.putIncoming(listOf(row.copy(at = 901)))
        shows(mapOf(fileId to row.copy(at = 901)), "saved anew")
    }

    @Test
    fun `a song fetched again after its file was deleted is on its card the moment it is saved, before any look at the disk`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val looks = LinkedBlockingQueue<Runnable>()
        val held = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = looks.put(block)
        }
        fun look() = generateSequence { looks.poll() }.forEach(Runnable::run)
        try {
            withTimeout(60_000) {
                var now = 1_000L
                val server = FakeFiles { now }
                val (fileId, card) = sent(server, Random(43).nextBytes(100_000), scope)
                server.files.getValue(fileId).tokens += "t-again"
                val files = Side("receiver", server, listOf(juniper), clock = { now }).files(scope, io = held)
                suspend fun says(stage: FileStage?, at: String) {
                    withTimeoutOrNull(5_000) { files.cards.first { it[fileId]?.stage == stage } }
                    assertEquals(at, stage, files.cards.value[fileId]?.stage)
                }
                suspend fun deleted(at: String) {
                    assertTrue(File(files.incoming.value.getValue(fileId).saved!!).delete())
                    files.lookAgain()
                    look()
                    says(null, "deleted, $at")
                }
                files.received(juniper, Message.Share("m1", now, card))
                assertEquals(FileStep.DONE, files.receive(fileId))
                look()
                says(FileStage.SAVED, "saved")
                deleted("before it is asked for again")
                now = 3_000
                assertTrue(files.getCopy(juniper.id, card.songs.single()))
                now = 4_000
                files.received(juniper, Message.Share("m2", now, card.copy(file = card.file!!.copy(token = "t-again"))))
                says(FileStage.WAITING, "on its way")
                assertEquals(FileStep.DONE, files.receive(fileId))
                says(FileStage.SAVED, "saved again")
                look()
                val row = files.incoming.value.getValue(fileId)
                deleted("before its row left the book")
                files.putIncoming(emptyList())
                File(row.saved!!).writeText("audio")
                files.putIncoming(listOf(row))
                says(FileStage.SAVED, "back in the book")
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a friend's card a Camp holds says it as it was but for a song deleted since, the Camp's own copy no file of the library's`() = runTest {
        val server = FakeFiles { 1_000L }
        val (_, sent) = sent(server, Random(42).nextBytes(100_000), backgroundScope)
        // One look at a time, in the book's order.
        val files = Side("receiver", server, listOf(juniper)).files(backgroundScope, io = Dispatchers.IO.limitedParallelism(1))
        fun card(fileId: String, stage: FileStage, had: Boolean = false) = IncomingFile(fileId, juniper.id, lantern, sent.file!!.copy(fileId = fileId), stage, at = 900, had = had)
        val other = card("file-other", FileStage.OTHER_COPY)
        val had = card("file-had", FileStage.SAVED, had = true)
        val camps = listOf(other, had, card("file-deleted", FileStage.SAVED)).map { IncomingFile(it.fileId, null, lantern, it.file, FileStage.SAVED, at = 900, temporary = true, card = it) }
        val own = IncomingFile("file-own", null, lantern, sent.file!!.copy(fileId = "file-own"), FileStage.SAVED, at = 900, temporary = true)
        val last = card("file-last", FileStage.SAVED)
        files.putIncoming(camps + own + last)
        // [SongFiles.cards] is empty till its first round.
        withContext(Dispatchers.IO) { withTimeoutOrNull(5_000) { files.cards.first { other.fileId in it && last.fileId !in it } } }
        assertEquals(listOf(other, had, own).associateBy { it.fileId }, files.cards.value)
    }

    @Test
    fun `a song still uploading whose links do not come once is tried again, never called expired`() = runTest {
        val bytes = Random(18).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99)
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(bytes)
        sender.phone.library += song
        sender.files(backgroundScope).send(song.ref, listOf(wren.id), campId = "k".repeat(22))
        val file = sender.friends.cards.single().second.file!!
        // Only the first part is up when the friend starts.
        server.putsLeft = 1
        sender.files(backgroundScope).upload(file.fileId)

        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(Messages.song(song)), file = file.copy(campId = null))))
        // The first links come; the ones asked for after the missing part's 404 do not.
        server.downloadsLeft = 1

        assertEquals(FileStep.RETRY, files.receive(file.fileId))
        assertEquals(FileStage.RECEIVING, files.incoming.value.getValue(file.fileId).stage)
    }

    @Test
    fun `an ack that did not go keeps its token and goes at the next run`() = runTest {
        val bytes = Random(19).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        server.acksLeft = 0

        assertEquals("saved, the ack still to go", FileStep.RETRY, files.receive(fileId))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
        assertNotNull(files.incoming.value.getValue(fileId).file.token)
        assertTrue(fileId in server.files)

        server.acksLeft = Int.MAX_VALUE
        val again = receiver.files(backgroundScope)
        assertEquals(FileStep.DONE, again.receive(fileId))
        assertTrue("every recipient has it: the file ends", fileId !in server.files)
        assertNull(again.incoming.value.getValue(fileId).file.token)
        assertEquals(1, receiver.phone.saves.size)
    }

    @Test
    fun `a song whose records are all here finishes from them, even once the server let it go`() = runTest {
        val bytes = Random(15).nextBytes(300_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        // Every record came, but the KJB folder could not be written.
        receiver.phone.saveFails = true
        assertEquals(FileStep.RETRY, files.receive(fileId))
        server.expire()
        server.calls.clear()
        receiver.phone.saveFails = false

        assertEquals(FileStep.DONE, receiver.files(backgroundScope).receive(fileId))
        assertTrue("nothing asked of the server but the ack", server.calls.none { it == "download" })
        assertArrayEquals(bytes, File(receiver.phone.saves.single()).readBytes())
    }

    @Test
    fun `a song all here whose save did not go is never expired as KJB starts again, its part kept for the save`() = runTest {
        val bytes = Random(52).nextBytes(300_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        var now = 2_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        receiver.phone.saveFails = true
        assertEquals(FileStep.RETRY, files.receive(fileId))
        receiver.phone.saveFails = false
        server.expire()
        now = card.file!!.expiresAt + 1

        val again = receiver.files(backgroundScope)
        again.start()
        assertEquals(FileStage.RECEIVING, again.incoming.value.getValue(fileId).stage)
        assertEquals(FileStep.DONE, again.receive(fileId))
        assertArrayEquals(bytes, File(receiver.phone.saves.single()).readBytes())
    }

    @Test
    fun `a save that keeps failing stops as failed, or as no room on a full disk, while one waiting for All files access waits on`() = runTest {
        val server = FakeFiles { 1_000L }
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        // Without All files access it waits for it, however long.
        val (waiting, waitingCard) = sent(server, Random(53).nextBytes(200_000), backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, waitingCard))
        receiver.phone.access = false
        repeat(SongFiles.SAVE_TRIES + 2) { assertEquals(FileStep.RETRY, files.receive(waiting)) }
        assertEquals(FileStage.RECEIVING, files.incoming.value.getValue(waiting).stage)
        receiver.phone.access = true

        // A save that cannot be made: failed after its last try, its part gone.
        receiver.phone.saveFails = true
        val (failing, failingCard) = sent(server, Random(54).nextBytes(200_000), backgroundScope)
        files.received(juniper, Message.Share("m2", 3_000, failingCard))
        repeat(SongFiles.SAVE_TRIES - 1) { assertEquals(FileStep.RETRY, files.receive(failing)) }
        assertEquals(FileStep.FAILED, files.receive(failing))
        assertEquals(FileStage.FAILED, files.incoming.value.getValue(failing).stage)
        assertTrue(receiver.dir.listFiles().orEmpty().none { it.name.startsWith(failing) })

        // The disk full by then: no room.
        val (full, fullCard) = sent(server, Random(55).nextBytes(200_000), backgroundScope)
        files.received(juniper, Message.Share("m3", 4_000, fullCard))
        assertEquals(FileStep.RETRY, files.receive(full))
        receiver.phone.room = false
        repeat(SongFiles.SAVE_TRIES - 2) { assertEquals(FileStep.RETRY, files.receive(full)) }
        assertEquals(FileStep.FAILED, files.receive(full))
        assertEquals(FileStage.NO_ROOM, files.incoming.value.getValue(full).stage)
    }

    @Test
    fun `back in KJB, a song file still under way is queued again at once, so a save that waited for All files access goes on`() = runTest {
        // fx8, the trace's cause 4: without All files access the save is retried, at WorkManager's backoff of up to 5 h.
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(16).nextBytes(300_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        receiver.phone.saveFails = true
        assertEquals(FileStep.RETRY, files.receive(fileId))
        receiver.phone.receives.clear()
        receiver.phone.wifiOnly = true

        files.resume()
        // Changed on purpose (council): all here, it is only saved, so it never waits for Wi-Fi.
        assertEquals(listOf(fileId to false), receiver.phone.receives)
        // Saved: nothing left to queue.
        receiver.phone.saveFails = false
        assertEquals(FileStep.DONE, files.receive(fileId))
        receiver.phone.receives.clear()
        files.resume()
        assertTrue(receiver.phone.receives.isEmpty())
        // KJB asks on every return to the app, as it does for Downloads.
        assertTrue(File("src/main/java/app/lyrify/ui/MainActivity.kt").readText().contains("scope.launch(Dispatchers.IO) { HuddleGraph.files(context).resume() }"))
    }

    @Test
    fun `an upload stopped half way sends only the parts the server lacks`() = runTest {
        val bytes = Random(5).nextBytes(4 * Messages.FILE_PART_BYTES.toInt())
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        sender.files(backgroundScope).send(sender.song(bytes), listOf(wren.id))
        val fileId = server.files.keys.single()
        server.putsLeft = 2
        assertEquals(FileStep.RETRY, sender.files(backgroundScope).upload(fileId))
        assertEquals(2, server.objects.size)
        assertTrue(sender.friends.cards.isEmpty())
        server.putsLeft = Int.MAX_VALUE
        server.puts.clear()

        // KJB started again: the server says which parts it lacks.
        assertEquals(FileStep.DONE, sender.files(backgroundScope).upload(fileId))
        assertEquals(listOf(2, 3), server.puts.sorted())
        assertEquals(listOf(wren.id), sender.friends.cards.map { it.first })
    }

    @Test
    fun `a tampered, reordered or truncated part is never saved`() = runTest {
        val bytes = Random(6).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 5_000)
        val tampers: List<(String, ByteArray) -> ByteArray> = listOf(
            { name, part -> if (name.endsWith("0001")) part.copyOf().also { it[70_000] = (it[70_000].toInt() xor 1).toByte() } else part },
            { name, part ->
                if (!name.endsWith("0000")) part else {
                    val size = FileSeal.SEALED_RECORD_BYTES
                    part.copyOfRange(size, 2 * size) + part.copyOfRange(0, size) + part.copyOfRange(2 * size, part.size)
                }
            },
            { name, part -> if (name.endsWith("0002")) part.copyOf(part.size - 20) else part },
        )
        tampers.forEach { tamper ->
            val server = FakeFiles { 1_000L }
            val (fileId, card) = sent(server, bytes, backgroundScope)
            server.tamper = tamper
            val receiver = Side("receiver-${server.hashCode()}", server, listOf(juniper))
            val files = receiver.files(backgroundScope)
            files.received(juniper, Message.Share("m1", 2_000, card))
            assertEquals(FileStep.FAILED, files.receive(fileId))
            assertEquals(FileStage.FAILED, files.incoming.value.getValue(fileId).stage)
            assertTrue(receiver.phone.saves.isEmpty())
            assertTrue(server.calls.none { it.startsWith("ack") })
            assertEquals(emptyList<String>(), receiver.dir.list().orEmpty().toList())
        }
    }

    @Test
    fun `a song whose hash is not the card's is deleted, never saved`() = runTest {
        val bytes = Random(7).nextBytes(300_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.wrongHash = true
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStep.FAILED, files.receive(fileId))
        assertEquals(FileStage.FAILED, files.incoming.value.getValue(fileId).stage)
        assertTrue(receiver.phone.saves.isEmpty())
        assertTrue(server.calls.none { it.startsWith("ack") })
        assertEquals(emptyList<String>(), receiver.dir.list().orEmpty().toList())
    }

    @Test
    fun `a song that arrived but could not be read to check is tried again, its part kept, then saved once`() = runTest {
        val bytes = Random(43).nextBytes(300_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.hashFails = true
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStep.RETRY, files.receive(fileId))
        assertTrue(files.incoming.value.getValue(fileId).stage != FileStage.FAILED)
        assertTrue("the part kept", "$fileId.mp3" in receiver.dir.list().orEmpty())
        assertTrue(receiver.phone.saves.isEmpty())
        assertTrue(server.calls.none { it.startsWith("ack") })

        receiver.phone.hashFails = false
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
        assertEquals(1, receiver.phone.saves.size)
    }

    @Test
    fun `a file over 150 MB is not sent, and a card naming another server is never fetched`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val big = sender.song(ByteArray(10)).let { it.copy(sizeBytes = Messages.FILE_MAX_BYTES + 1) }
        assertEquals(SendAnswer.TOO_BIG, sender.files(backgroundScope).send(big, listOf(wren.id)))
        assertTrue(server.calls.isEmpty())

        val (fileId, card) = sent(server, Random(8).nextBytes(1_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        server.calls.clear()
        files.received(juniper, Message.Share("m1", 2_000, card.copy(file = card.file!!.copy(host = "files.example.org"))))
        assertEquals(FileStage.FAILED, files.incoming.value.getValue(fileId).stage)
        assertEquals(FileStep.FAILED, files.receive(fileId))
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun `a Camp's NEED reuses the file sent before, a grant, not a second upload`() = runTest {
        val bytes = Random(9).nextBytes(500_000)
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren, juniper))
        val song = sender.song(bytes)
        sender.phone.library += song
        val files = sender.files(backgroundScope)
        files.send(song, listOf(wren.id))
        val fileId = server.files.keys.single()
        files.upload(fileId)

        assertTrue(files.send(song.ref, listOf(juniper.id), campId = "c".repeat(22)))
        assertEquals(1, server.files.size)
        assertEquals(listOf("create", "done", "grant"), server.calls.filter { it in setOf("create", "done", "grant") })
        val (to, card) = sender.friends.cards.last()
        assertEquals(juniper.id, to)
        val file = card.file!!
        assertEquals(fileId, file.fileId)
        assertEquals("c".repeat(22), file.campId)
        assertTrue(file.token != sender.friends.cards.first().second.file?.token)
    }

    @Test
    fun `a Camp's song sent again to a member who left and joined comes to them, every other member done with it meanwhile`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                val camp = "c".repeat(22)
                val server = FakeFiles { 1_000L }
                val sender = Side("sender", server, listOf(wren, juniper))
                val song = sender.song(Random(130).nextBytes(200_000))
                sender.phone.library += song
                val host = sender.files(scope)
                for (member in listOf(wren, juniper)) assertTrue(host.send(song.ref, listOf(member.id), camp))
                val fileId = server.files.keys.single()
                assertEquals(FileStep.DONE, host.upload(fileId))
                val card = { friend: Friend -> sender.friends.cards.last { it.first == friend.id }.second.file!! }
                val first = card(wren)
                val files = Side("receiver", server, listOf(juniper)).files(scope)
                files.fetch(first, CampFetch.TEMPORARY)
                files.incoming.first { it[fileId]?.stage == FileStage.SAVED }
                files.ended()
                files.incoming.first { fileId !in it }
                assertEquals(listOf(first.token), server.ackTokens)

                assertTrue(host.send(song.ref, listOf(wren.id), camp))
                assertTrue("a token not given back yet", card(wren).token != first.token)
                assertTrue(server.ackFile(fileId, card(juniper).token!!))
                files.fetch(card(wren), CampFetch.TEMPORARY)
                val stage = files.incoming.first { it[fileId]?.stage in setOf(FileStage.SAVED, FileStage.EXPIRED, FileStage.FAILED) }.getValue(fileId).stage
                assertEquals(FileStage.SAVED, stage)
                assertEquals("granted, not uploaded again", 1, server.calls.count { it == "create" })
                assertTrue("over on the server once each token is given back", server.files.isEmpty())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp's song sent again while a member's card still waits comes to them once, and leaves the server`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                val camp = "c".repeat(22)
                val server = FakeFiles { 1_000L }
                val sender = Side("sender", server, listOf(wren))
                val song = sender.song(Random(134).nextBytes(200_000))
                sender.phone.library += song
                val host = sender.files(scope)
                // Their card cannot go: it waits with the upload. They left and joined, so the song is sent again.
                sender.friends.delivers = false
                assertTrue(host.send(song.ref, listOf(wren.id), camp))
                sender.friends.delivers = true
                assertTrue(host.send(song.ref, listOf(wren.id), camp))
                assertEquals(FileStep.DONE, host.upload(server.files.keys.single()))
                val (first, second) = sender.friends.cards.map { it.second.file!! }
                assertEquals("both cards by one token", first.token, second.token)

                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope)
                files.fetch(first, CampFetch.TEMPORARY)
                files.incoming.first { it[first.fileId]?.stage == FileStage.SAVED }
                assertTrue("nothing of it left on the server", server.files.isEmpty())
                files.fetch(second, CampFetch.TEMPORARY)
                // Its job queued: the book has said by then whether the second card's song is fetched.
                while (receiver.phone.receives.size < 2) delay(10)
                assertEquals("still here", FileStage.SAVED, files.incoming.value.getValue(first.fileId).stage)
                // The job, run: a download the second card began is over once this is.
                files.receive(first.fileId)
                assertEquals("came once", 1, server.gets.map { it.part to it.from }.groupingBy { it }.eachCount().values.max())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a member who comes back once a file's nine places are used gets the song from a file of its own`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                val camp = "c".repeat(22)
                val server = FakeFiles { 1_000L }
                val sender = Side("sender", server, listOf(wren))
                val song = sender.song(Random(135).nextBytes(200_000))
                sender.phone.library += song
                val host = sender.files(scope)
                repeat(9) { assertTrue(host.send(song.ref, listOf(wren.id), camp)) }
                val full = server.files.keys.single()
                assertEquals(9, server.files.getValue(full).tokens.size)
                assertEquals(FileStep.DONE, host.upload(full))

                assertTrue(host.send(song.ref, listOf(wren.id), camp))
                val file = sender.friends.cards.last().second.file!!
                assertEquals("one more upload", listOf(full, file.fileId), server.files.keys.toList())
                assertEquals(FileStep.DONE, host.upload(file.fileId))
                val files = Side("receiver", server, listOf(juniper)).files(scope)
                files.fetch(file, CampFetch.TEMPORARY)
                val stage = files.incoming.first { it[file.fileId]?.stage in setOf(FileStage.SAVED, FileStage.EXPIRED, FileStage.FAILED) }.getValue(file.fileId).stage
                assertEquals(FileStage.SAVED, stage)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp's song a member asks for again while its first send still runs goes after it, and they have the song once`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                val camp = "c".repeat(22)
                val server = FakeFiles { 1_000L }
                val sender = Side("sender", server, listOf(wren))
                val song = sender.song(Random(136).nextBytes(200_000))
                sender.phone.library += song
                val host = sender.files(scope)
                val creating = CompletableDeferred<Unit>()
                val go = CompletableDeferred<Unit>()
                server.beforeCreate = { if (creating.complete(Unit)) go.await() }
                val first = scope.async { host.send(song.ref, listOf(wren.id), camp) }
                creating.await()
                val second = scope.async { host.send(song.ref, listOf(wren.id), camp) }
                // The second's audio read, the last thing seen of it before it waits for the first. Nothing tells of the wait
                // itself: the time after is for a send that doesn't wait to reach files/create. Too little can let such a one
                // pass and fails no right one.
                while (sender.phone.hashes < 2) delay(10)
                delay(500)
                go.complete(Unit)
                assertTrue("the first went", first.await())
                assertTrue("the second went", second.await())
                assertEquals("one file, granted to the second", listOf("create", "grant"), server.calls.toList())
                val fileId = server.files.keys.single()
                assertEquals(FileStep.DONE, host.upload(fileId))
                val cards = sender.friends.cards.map { it.second.file!! }
                assertEquals("a card each, a token each", 2, cards.map { it.token }.toSet().size)

                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope)
                cards.forEach { files.fetch(it, CampFetch.TEMPORARY) }
                // Both jobs queued, then the song here: whatever the second card changes in the book is in it.
                while (receiver.phone.receives.size < 2) delay(10)
                files.incoming.first { it[fileId]?.stage == FileStage.SAVED }
                assertEquals("one row, here", listOf(FileStage.SAVED), files.incoming.value.values.map { it.stage })
                // The job, run: a download the second card began is over once this is.
                files.receive(fileId)
                assertEquals("came once", 1, server.gets.map { it.part to it.from }.groupingBy { it }.eachCount().values.max())
                // The token not used stays open: the file goes at its end, not with this one.
                assertEquals("one token given back of two", 1 to 2, server.files.getValue(fileId).let { it.acked.size to it.tokens.size })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a second Camp member granted the file while it still uploads gets its card at once, as the first did (council)`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren, juniper))
        val song = sender.song(Random(97).nextBytes(500_000))
        sender.phone.library += song
        val files = sender.files(backgroundScope)
        assertTrue(files.send(song.ref, listOf(wren.id), "c".repeat(22)))
        assertTrue(files.send(song.ref, listOf(juniper.id), "c".repeat(22)))
        assertEquals(1, server.files.size)
        assertEquals("both streaming while the host uploads", listOf(wren.id, juniper.id), sender.friends.cards.map { it.first })
        // The upload sends neither again.
        assertEquals(FileStep.DONE, files.upload(server.files.keys.single()))
        assertEquals(listOf(wren.id, juniper.id), sender.friends.cards.map { it.first })
    }

    @Test
    fun `a Camp song this phone sends is uploading till it is done, or till none of it went up for half an hour`() = runTest {
        val server = FakeFiles { 1_000L }
        var now = 1_000L
        val sender = Side("sender", server, listOf(wren), clock = { now })
        val song = sender.song(Random(107).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99))
        sender.phone.library += song
        val files = sender.files(backgroundScope)
        assertTrue(files.send(song.ref, listOf(wren.id), "c".repeat(22)))
        val file = sender.friends.cards.single().second.file!!
        now += 29 * 60_000
        assertTrue("its job not run yet", files.uploading(file.hash))
        // A run cut short: a part went up, so its half hour again.
        server.putsLeft = 1
        assertEquals(FileStep.RETRY, files.upload(file.fileId))
        now += 29 * 60_000
        assertTrue(files.uploading(file.hash))
        now += 2 * 60_000
        assertFalse("stalled", files.uploading(file.hash))
        server.putsLeft = Int.MAX_VALUE
        assertEquals(FileStep.DONE, files.upload(file.fileId))
        assertFalse("done", files.uploading(file.hash))
    }

    @Test
    fun `a member granted a file already uploaded whose card could not go gets a file of their own, never none (Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren, juniper))
        val song = sender.song(Random(104).nextBytes(500_000))
        sender.phone.library += song
        val files = sender.files(backgroundScope)
        assertTrue(files.send(song.ref, listOf(wren.id), "c".repeat(22)))
        assertEquals(FileStep.DONE, files.upload(server.files.keys.single()))
        sender.friends.delivers = false
        assertTrue(files.send(song.ref, listOf(juniper.id), "c".repeat(22)))
        assertEquals("theirs, its card waiting with its upload", 2, server.files.size)
    }


    @Test
    fun `a Camp's card that goes again keeps its file and token, the server full or silent, the song never uploaded twice`() = runTest {
        for (full in listOf(true, false)) for (uploaded in listOf(true, false)) {
            val server = FakeFiles { 1_000L }
            val sender = Side("sender-$full-$uploaded", server, listOf(wren))
            val song = sender.song(Random(140).nextBytes(200_000))
            sender.phone.library += song
            val files = sender.files(backgroundScope)
            assertTrue(files.send(song.ref, listOf(wren.id), "c".repeat(22)))
            val fileId = server.files.keys.single()
            if (uploaded) assertEquals(FileStep.DONE, files.upload(fileId))
            if (full) repeat(8) { server.files.getValue(fileId).tokens += "t-other$it" } else server.grants = false

            assertTrue(files.cardAgain(song.ref, wren.id, "c".repeat(22)))
            assertEquals("files made, full $full, uploaded $uploaded", 1, server.calls.count { it == "create" })
            val (first, again) = sender.friends.cards.map { it.second }
            assertEquals(first, again)
        }
    }

    @Test
    fun `A Camp's host asked again for a song uploads it once and sends the same card, one asked in another stay a card that works, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        // On real time, as the test's own clock runs on by itself while this waits for the disk.
        val live = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        fun boot() = System.nanoTime() / 1_000_000
        try {
            val (hostPhone, _) = huddles(logs)
            val friend = hostPhone.state.first().friends.single()
            val server = FakeFiles { 1_000L }
            val host = Side("host", server, listOf(friend))
            val song = host.song(Random(141).nextBytes(200_000)).copy(durationMs = DAY_MS)
            host.phone.library += song
            val files = host.files(backgroundScope)
            hostPhone.plug(files)
            val camp = Camp(campLink(hostPhone), files, live, ticks = System::nanoTime, bootMs = ::boot).also(hostPhone::plug)
            val mine = song.ref
            camp.attach(object : CampPlayer {
                override suspend fun playing(): CampNow = CampNow(dayLong, "h-lantern", 60_000, true, emptyList(), readMs = boot(), queue = listOf(dayLong to song.ref))
                override suspend fun copy(song: CardSong, hash: String): CampCopy = CampCopy(mine, null)
                override suspend fun campSong(song: SongRef): CampSong? = null
                override fun control(action: CampAction, positionMs: Long?) = Unit
                override fun playNext(songs: List<SongRef>, play: Boolean) = Unit
                override fun endWith(songs: List<SongRef>, theirs: Set<String>) = Unit
                override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) = Unit
                override fun waitingMove(): Pair<Long, Long?>? = null
                override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit
                override fun pick(hash: String, nth: Int) = Unit
                override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()
            })
            assertTrue(camp.start(listOf(friend.id), CampSettings()))
            val campId = checkNotNull(camp.view.value.campId)
            camp.received(friend, Message.CampSignal("m-join", 1, campId, CampSignalType.JOIN))
            fun files() = host.friends.cards.map { it.second.file!! }
            // One ask, its card waited for: one that came before the last send was over goes [Camp.NEED_AGAIN_MS] after it.
            suspend fun ask(stay: Long, done: () -> Boolean) {
                camp.received(friend, Message.CampSignal("m-need", 1, campId, CampSignalType.NEED, hash = "h-lantern", startedAt = stay))
                lookTill({ "a card asked for in stay $stay, after ${files()}" }) { done() }
            }
            ask(stay = 1) { files().isNotEmpty() && host.phone.uploads.isNotEmpty() }
            server.grants = false
            ask(stay = 1) { files().size > 1 }
            server.grants = true
            val first = files().first()
            ask(stay = 2) { files().any { it.token != first.token } }
            assertEquals("files made", 1, server.calls.count { it == "create" })
            assertEquals("a card for each stay, the old token was given back", 2, files().distinct().size)
            assertEquals("one file", 1, files().distinctBy { it.fileId }.size)
        } finally {
            // Both stopped first: a sync still under way would write to a log that is closed. Also when the test ran out of time.
            withContext(NonCancellable) { listOf(live, backgroundScope).forEach { it.coroutineContext.job.cancelAndJoin() } }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A Camp's host whose first card got lost sends it once more by itself for the asks that came in its slow send, and the song is there to play, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        val answered = CompletableDeferred<Unit>()
        try {
            val two = TwoCamps("lost", this, huddles(logs)).also(rooms::add)
            // Counted once Juniper's Camp, plugged before this, has heard them. All three, so that no ask after the send makes the second card.
            val asks = AtomicInteger()
            two.juniperPhone.plug { _, message -> if ((message as? Message.CampSignal)?.type == CampSignalType.NEED) asks.incrementAndGet() }
            two.server.beforeCreate = { answered.await() }
            two.joined()
            two.till("all its asks made in the send", stepMs = 250) { asks.get() == 3 }
            val cards = two.host.friends.cards
            assertEquals("no card yet", 0, cards.size)
            answered.complete(Unit)
            // This one never reaches Wren.
            two.till("the first card") { cards.isNotEmpty() && two.host.phone.uploads.isNotEmpty() }
            assertEquals(FileStep.DONE, two.hostFiles.upload(two.server.files.keys.single()))
            two.till("the card once more", stepMs = 250) { cards.size > 1 }
            assertEquals("the same card", 1, cards.map { it.second }.distinct().size)
            assertEquals("one file", 1, two.server.calls.count { it == "create" })
            assertNull(two.files.playable(two.hash))

            two.hand(cards.last().second)
            two.till("the song to play") { two.files.playable(two.hash) != null }
            two.till("listening") { two.camp.view.value.phase == CampPhase.LISTENING }
        } finally {
            // A send still held would never end, nor a close that waits for it.
            answered.complete(Unit)
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A Camp's card that comes once more to a member who has its song, saved or streaming, downloads nothing and tells nothing, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        try {
            for (room in listOf(true, false)) {
                val two = TwoCamps("$room", this, huddles(logs)).also(rooms::add)
                val server = two.server
                val phone = two.member.phone
                val files = two.files
                val cards = two.host.friends.cards
                phone.room = room
                val campId = two.joined()
                // Asked for by itself, and sent: its card goes to Wren as Huddle sends it.
                two.till("the host's card") { cards.isNotEmpty() && two.host.phone.uploads.isNotEmpty() }
                val fileId = server.files.keys.single()
                assertEquals(FileStep.DONE, two.hostFiles.upload(fileId))
                two.hand(cards.first().second)
                two.till("the song here") { if (room) files.incoming.value[fileId]?.stage == FileStage.SAVED else (files.source(fileId) as? Arrival)?.complete == true }
                // Its clock read a few times first.
                two.till("listening") { two.camp.view.value.phase == CampPhase.LISTENING }
                val here = files.playable(two.hash) to files.incoming.value
                val stream = if (room) null else files.source(fileId)
                val got = server.gets.size
                val jobs = phone.receives.size

                assertTrue(two.hostFiles.cardAgain(two.song.ref, two.wrenThere.id, campId))
                assertEquals("the same card", 1, cards.map { it.second }.distinct().size)
                val before = two.wrenPhone.state.first().friends.single().seen.size
                two.hand(cards.last().second)
                two.till("the second card read") { two.wrenPhone.state.first().friends.single().seen.size > before }
                // A saved one's job is queued, which finds the song here; a stream's fetch has said by its return that it runs.
                if (room) {
                    two.till("its job") { phone.receives.size > jobs }
                    assertEquals(FileStep.DONE, files.receive(fileId))
                }
                assertEquals("as it was", here, files.playable(two.hash) to files.incoming.value)
                if (!room) assertSame("the same stream", stream, files.source(fileId))
                assertEquals("nothing fetched again", got, server.gets.size)
                assertEquals("one file", 1, server.calls.count { it == "create" })
                assertEquals("copies saved", if (room) 1 else 0, phone.saves.size)
                assertEquals("no message of it", emptyList<Received>(), two.wrenPhone.received(0, 10))
                assertEquals(CampPhase.LISTENING, two.camp.view.value.phase)
            }
        } finally {
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `a file that ends on the server during its grants goes anew to every friend asked`() = runTest {
        val bytes = Random(20).nextBytes(300_000)
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren, juniper, robbet))
        val song = sender.song(bytes)
        val files = sender.files(backgroundScope)
        files.send(song, listOf(wren.id))
        files.upload(server.files.keys.single())
        // Juniper's grant goes; the file ends before Robbet's.
        server.grantsLeft = 1

        assertEquals(SendAnswer.SENT, files.send(song, listOf(juniper.id, robbet.id)))
        assertEquals(2, server.calls.count { it == "create" })
        val fresh = server.files.keys.last()
        assertEquals("both friends on the new file", 2, server.files.getValue(fresh).tokens.size)
        assertEquals(FileStep.DONE, files.upload(fresh))
        assertEquals(setOf(juniper.id, robbet.id), sender.friends.cards.filter { it.second.file?.fileId == fresh }.map { it.first }.toSet())
    }

    @Test
    fun `a file that ends during its grants takes out only the cards this send put with it, never an equal one from before (c5)`() = runTest {
        val bytes = Random(21).nextBytes(300_000)
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren, juniper))
        val song = sender.song(bytes)
        val files = sender.files(backgroundScope)
        // Not uploaded yet: Wren's card waits with it.
        assertEquals(SendAnswer.SENT, files.send(song, listOf(wren.id), note = "for you"))
        val first = server.files.keys.single()
        server.grantsLeft = 1

        assertEquals(SendAnswer.SENT, files.send(song, listOf(wren.id, juniper.id), note = "for you"))
        // The cards still waiting go first: Wren's from before, never taken out with this send's own.
        assertEquals(1, sender.friends.cards.count { it.first == wren.id && it.second.file?.fileId == first })
    }

    // Expiry

    @Test
    fun `an expired file says so, and Ask again sends a RESEND that wakes the friend, who can send it anew`() = runTest {
        val bytes = Random(10).nextBytes(200_000)
        var now = 1_000L
        val server = FakeFiles { now }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(bytes)
        sender.files(backgroundScope).send(song, listOf(wren.id))
        val fileId = server.files.keys.single()
        sender.files(backgroundScope).upload(fileId)
        val card = sender.friends.cards.single().second

        // Three days on: the server let it go before the friend's phone came online.
        now += 3 * DAY_MS + 1
        server.expire()
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", now, card))
        assertEquals(FileStage.EXPIRED, files.incoming.value.getValue(fileId).stage)
        assertTrue("not fetched at all", receiver.phone.receives.isEmpty())

        // One whose card is still in date, but the server says gone.
        val other = Side("other", server, listOf(juniper), clock = { 1_000L }).files(backgroundScope)
        other.received(juniper, Message.Share("m2", 1_000, card))
        assertEquals(FileStep.FAILED, other.receive(fileId))
        assertEquals(FileStage.EXPIRED, other.incoming.value.getValue(fileId).stage)

        assertTrue(files.askAgain(fileId))
        val (to, wake, signal) = receiver.friends.posts.single()
        assertEquals(juniper.id, to)
        assertTrue("a RESEND wakes the friend's phone", wake)
        signal as Message.CampSignal
        assertEquals(CampSignalType.RESEND, signal.type)
        assertNull(signal.campId)
        assertEquals(fileId, signal.fileId)
        assertEquals(card.file!!.hash, signal.hash)
        assertEquals(card.songs.single(), signal.song)

        val asked = sender.files(backgroundScope)
        asked.received(wren, signal)
        val ask = asked.asks.value.single()
        assertEquals(wren.id, ask.friendId)
        assertEquals(true, asked.canSend(ask))
        assertEquals(true, asked.sendAgain(ask))
        assertTrue(asked.asks.value.isEmpty())
        assertEquals("a new file, as the old one ended", 2, server.calls.count { it == "create" })
    }

    @Test
    fun `a friend's asks to send one song again are one, the newest, and one older than 30 days goes as KJB starts`() = runTest {
        var now = 1_000L
        val owner = Side("owner", FakeFiles { 1_000L }, listOf(wren), clock = { now })
        val files = owner.files(backgroundScope)
        val song = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
        val (first, second) = "a".repeat(22) to "b".repeat(22)
        fun resend(id: String, fileId: String) = Message.CampSignal(id, now, campId = null, type = CampSignalType.RESEND, song = song, hash = "test:x", fileId = fileId)
        files.received(wren, resend("m1", first))
        now = 2_000
        files.received(wren, resend("m2", second))
        assertEquals(listOf(second), files.asks.value.map { it.fileId })
        // The same ask again is the same ask.
        now = 3_000
        files.received(wren, resend("m3", second))
        assertEquals(2_000L, files.asks.value.single().at)

        now = 2_000 + SongFiles.KEEP_MS
        val again = owner.files(backgroundScope)
        again.start()
        assertTrue(again.asks.value.isEmpty())
    }

    // Get <name>'s copy (item 140)

    @Test
    fun `Get a friend's copy wakes their phone, which sends its copy at once, the kjb folder's of two, and the card follows it`() = runTest {
        val server = FakeFiles { 1_000L }
        val asker = Side("asker", server, listOf(juniper))
        val owner = Side("owner", server, listOf(wren))
        val mine = Random(20).nextBytes(150_000)
        val theirs = Random(21).nextBytes(160_000)
        // Two copies that fit the card alike: the one in a folder named kjb, any case, is the one that goes (items 105, 139).
        owner.phone.library += owner.song(mine, at = "Music/Rips/Paper Lantern.mp3")
        owner.phone.library += owner.song(theirs, at = "Music/KJB/Kit Calloway - Paper Lantern.mp3")
        val files = asker.files(backgroundScope)

        assertTrue(files.getCopy(juniper.id, lantern))
        val (to, wake, want) = asker.friends.posts.single()
        assertEquals(juniper.id, to)
        assertTrue("the ask wakes the friend's phone", wake)
        assertEquals(Message.CampSignal(want.id, want.at, null, CampSignalType.WANT, song = lantern), want)
        assertEquals(listOf(Want(juniper.id, lantern, 1_000)), files.wants.value)

        // Their phone answers by itself: "Ask me before sending" is off.
        val answering = owner.files(backgroundScope)
        answering.received(wren, want)
        assertTrue("nothing to ask the owner", answering.asks.value.isEmpty())
        val fileId = server.files.keys.single()
        assertEquals(FileStep.DONE, answering.upload(fileId))
        val (sentTo, card) = owner.friends.cards.single()
        assertEquals(wren.id, sentTo)
        assertEquals("the song as the card asked for it", listOf(lantern), card.songs)
        assertEquals(owner.phone.hashOf(theirs), card.file!!.hash)
        assertTrue("no not here", owner.friends.posts.isEmpty())

        // The song's file comes: the ask is answered, and the card shows the file on its way, then saved.
        files.received(juniper, Message.Share("m9", 2_000, card))
        assertTrue(files.wants.value.isEmpty())
        assertEquals(listOf(fileId to false), asker.phone.receives)
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertArrayEquals(theirs, File(files.incoming.value.getValue(fileId).saved!!).readBytes())
    }

    @Test
    fun `a copy sent before is granted for the ask, and its card still names the song as the asker's card does`() = runTest {
        val server = FakeFiles { 1_000L }
        val owner = Side("owner", server, listOf(wren, robbet))
        val song = owner.song(Random(25).nextBytes(110_000))
        owner.phone.library += song
        val answering = owner.files(backgroundScope)
        // Sent to another friend before, under its own tags: the same file is granted, not uploaded again.
        assertEquals(SendAnswer.SENT, answering.send(song, listOf(robbet.id)))
        val fileId = server.files.keys.single()
        assertEquals(FileStep.DONE, answering.upload(fileId))
        // The asker's card names a remaster of it: the same song for sure.
        val remaster = lantern.copy(album = "Harbour Glass (2015 Remaster)")
        answering.received(wren, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = remaster))
        assertEquals("granted, not a new file", listOf(fileId), server.files.keys.toList())
        val (to, card) = owner.friends.cards.last()
        assertEquals(wren.id, to)
        assertEquals(fileId, card.file!!.fileId)
        assertEquals(listOf(remaster), card.songs)
    }

    @Test
    fun `an ask from a friend this phone still takes for an older KJB gets the file, as only KJB 4_2 or later asks (Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        // Their profile with KJB 4.2's level has not come yet: their ask says it.
        val older = wren.copy(level = 1)
        val owner = Side("owner", server, listOf(older))
        owner.phone.library += owner.song(Random(26).nextBytes(100_000))
        val files = owner.files(backgroundScope)
        files.received(older, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern))
        assertEquals("a file, not the song's card alone", 1, server.files.size)
        val fileId = server.files.keys.single()
        assertEquals(FileStep.DONE, files.upload(fileId))
        assertEquals(fileId, owner.friends.cards.single().second.file!!.fileId)

        // Ask me before sending: Send is the same, the file sent a moment ago granted again.
        owner.phone.askFirst = true
        files.received(older, Message.CampSignal("w2", 1_000, null, CampSignalType.WANT, song = lantern))
        assertEquals(true, files.sendAgain(files.asks.value.single()))
        assertEquals(listOf(fileId, fileId), owner.friends.cards.map { it.second.file?.fileId })
    }

    @Test
    fun `a library that could not be read keeps a friend's ask for the owner, never answers not here (Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        val owner = Side("owner", server, listOf(wren))
        owner.phone.library += owner.song(Random(27).nextBytes(100_000))
        owner.phone.unreadable = true
        val files = owner.files(backgroundScope)
        files.received(wren, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern))
        assertTrue("no not here", owner.friends.posts.isEmpty())
        assertTrue(server.calls.isEmpty())
        val ask = files.asks.value.single()
        assertEquals(ResendAsk(wren.id, lantern, null, null, 1_000), ask)
        // Nor does the Huddle page say the song is gone from this phone (fx16): it cannot tell yet.
        assertNull(files.canSend(ask))
        // Read again: Send sends it.
        owner.phone.unreadable = false
        assertEquals(true, files.canSend(ask))
        assertEquals(true, files.sendAgain(ask))
        assertEquals(listOf("create"), server.calls)
    }

    @Test
    fun `the phone's library that could not be read has no songs, so a friend's ask waits, and one read with none is empty (fx16)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var read: SongsRead = SongsRead.Unavailable("made up: no All files access")
        val source = object : LibrarySource {
            override fun read() = read
            override fun stamp(): String? = null
            override val changes = emptyFlow<Unit>()
        }
        // The library comes from LibraryGraph, set here, so the context is never asked for anything.
        val phone = PhoneFiles(object : ContextWrapper(null) {})
        val before = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        try {
            assertNull(withTimeout(10_000) { phone.songs() })
            read = SongsRead.Songs(emptyList())
            LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
            assertEquals(emptyList<Song>(), withTimeout(10_000) { phone.songs() })
        } finally {
            LibraryGraph.putRepository(before)
            scope.cancel()
        }
    }

    @Test
    fun `the same file granted again for a newer ask answers it, and one that found no room is fetched again (Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        var now = 1_000L
        val asker = Side("asker", server, listOf(wren), clock = { now })
        val (fileId, card) = sent(server, Random(28).nextBytes(90_000), backgroundScope)
        val files = asker.files(backgroundScope)
        assertTrue(files.getCopy(wren.id, lantern))
        files.received(wren, Message.Share("m1", 1_000, card))
        asker.phone.room = false
        assertEquals(FileStep.FAILED, files.receive(fileId))
        assertEquals(FileStage.NO_ROOM, files.incoming.value.getValue(fileId).stage)

        // The same card again, not asked for: nothing changes.
        now = 2_000
        files.received(wren, Message.Share("m2", 2_000, card))
        assertEquals(FileStage.NO_ROOM, files.incoming.value.getValue(fileId).stage)
        assertEquals(1, asker.phone.receives.size)

        // Asked again, their phone grants the same file: the ask is answered and the file fetched again.
        now = 3_000
        assertTrue(files.getCopy(wren.id, lantern))
        files.received(wren, Message.Share("m3", 3_000, card))
        assertTrue(files.wants.value.isEmpty())
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        assertEquals(listOf(fileId to false, fileId to false), asker.phone.receives)
        asker.phone.room = true
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)

        // Asked again once saved: the ask is answered, the saved copy kept.
        now = 4_000
        assertTrue(files.getCopy(wren.id, lantern))
        files.received(wren, Message.Share("m4", 4_000, card))
        assertTrue(files.wants.value.isEmpty())
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
        assertEquals(2, asker.phone.receives.size)
    }

    @Test
    fun `with Ask me before sending a friend's ask waits on the Huddle page, Send sends it and Not now lets it go`() = runTest {
        val server = FakeFiles { 1_000L }
        val owner = Side("owner", server, listOf(wren))
        owner.phone.askFirst = true
        owner.phone.library += owner.song(Random(22).nextBytes(120_000))
        val files = owner.files(backgroundScope)
        val want = Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern)

        files.received(wren, want)
        assertTrue("nothing sent before the owner says so", server.calls.isEmpty())
        assertTrue(owner.friends.posts.isEmpty())
        val ask = files.asks.value.single()
        assertEquals(ResendAsk(wren.id, lantern, null, null, 1_000), ask)
        // The same ask again is one ask.
        files.received(wren, want.copy(id = "w2"))
        assertEquals(1, files.asks.value.size)
        assertEquals(true, files.canSend(ask))
        assertEquals(true, files.sendAgain(ask))
        assertTrue(files.asks.value.isEmpty())
        assertEquals(listOf("create"), server.calls)

        files.received(wren, want.copy(id = "w3", song = lantern.copy(title = "Copper Moon")))
        assertTrue("a song this phone does not have is never an ask", files.asks.value.isEmpty())
        files.received(wren, want.copy(id = "w4"))
        files.dismiss(files.asks.value.single())
        assertTrue(files.asks.value.isEmpty())
        // Changed on purpose (fx13): Not now tells the friend, whose button says so; it waits for their next look.
        assertEquals(listOf(CampSignalType.NOT_HERE, CampSignalType.NOT_NOW), owner.friends.posts.map { (it.third as Message.CampSignal).type })
        val (to, wake, notNow) = owner.friends.posts.last()
        assertEquals(wren.id, to)
        assertFalse(wake)
        assertEquals(Message.CampSignal(notNow.id, notNow.at, null, CampSignalType.NOT_NOW, song = lantern), notNow)
    }

    @Test
    fun `a friend's Not now comes back to the asker's card, and asking again waits for them again`() = runTest {
        val server = FakeFiles { 1_000L }
        val asker = Side("asker", server, listOf(juniper))
        val files = asker.files(backgroundScope)
        assertTrue(files.getCopy(juniper.id, lantern))
        files.received(juniper, Message.CampSignal("n1", 1_000, null, CampSignalType.NOT_NOW, song = lantern))
        assertEquals(listOf(Want(juniper.id, lantern, 1_000, notNow = true)), files.wants.value)
        // Another friend's, or another song's, changes nothing.
        files.received(robbet, Message.CampSignal("n2", 1_000, null, CampSignalType.NOT_NOW, song = lantern))
        files.received(juniper, Message.CampSignal("n3", 1_000, null, CampSignalType.NOT_NOW, song = lantern.copy(title = "Copper Moon")))
        assertEquals(listOf(Want(juniper.id, lantern, 1_000, notNow = true)), files.wants.value)
        assertTrue(files.getCopy(juniper.id, lantern))
        assertEquals(listOf(Want(juniper.id, lantern, 1_000)), files.wants.value)
    }

    @Test
    fun `the notification's Send sends the friend's ask and its Not now tells them, as the Huddle page's do`() = runTest {
        val server = FakeFiles { 1_000L }
        val owner = Side("owner", server, listOf(wren))
        owner.phone.askFirst = true
        owner.phone.library += owner.song(Random(29).nextBytes(110_000))
        val files = owner.files(backgroundScope)
        val want = Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern)

        val answered = ArrayList<Boolean>()
        files.received(wren, want)
        files.reply(wren.id, lantern, send = true, done = answered::add).join()
        assertTrue(files.asks.value.isEmpty())
        assertEquals(listOf("create"), server.calls)

        files.received(wren, want.copy(id = "w2"))
        files.reply(wren.id, lantern, send = false, done = answered::add).join()
        assertTrue(files.asks.value.isEmpty())
        assertEquals(listOf("create"), server.calls)
        assertEquals(listOf(CampSignalType.NOT_NOW), owner.friends.posts.map { (it.third as Message.CampSignal).type })
        // An ask already answered in KJB: nothing more, and its notification may go.
        files.reply(wren.id, lantern, send = false, done = answered::add).join()
        assertEquals(1, owner.friends.posts.size)
        // A Not now that could not reach the friend keeps the ask, and its notification (Grok review).
        files.received(wren, want.copy(id = "w3"))
        owner.friends.answer = PostAnswer.NO_ANSWER
        files.reply(wren.id, lantern, send = false, done = answered::add).join()
        assertEquals(1, files.asks.value.size)
        assertFalse(files.dismiss(files.asks.value.single()))
        assertEquals(1, files.asks.value.size)
        assertEquals(listOf(true, true, true, false), answered)
    }

    @Test
    fun `a phone without the song, or with only a loose match, answers not here, and the asker's card says so`() = runTest {
        val server = FakeFiles { 1_000L }
        val owner = Side("owner", server, listOf(wren))
        // Same title, another artist: "Is this the song?" on a card, never a song sent by itself.
        owner.phone.library += owner.song(Random(23).nextBytes(90_000)).copy(artist = "Ida Moss")
        val answering = owner.files(backgroundScope)
        answering.received(wren, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern))
        assertTrue("nothing sent", server.calls.isEmpty())
        val (to, wake, answer) = owner.friends.posts.single()
        assertEquals(wren.id, to)
        assertFalse("the answer waits for the asker's next look", wake)
        assertEquals(Message.CampSignal(answer.id, answer.at, null, CampSignalType.NOT_HERE, song = lantern), answer)

        val asker = Side("asker", server, listOf(juniper))
        val files = asker.files(backgroundScope)
        assertTrue(files.getCopy(juniper.id, lantern))
        files.received(juniper, answer)
        assertEquals(listOf(Want(juniper.id, lantern, 1_000, notHere = true)), files.wants.value)
        // Asked again: waiting for their phone again.
        assertTrue(files.getCopy(juniper.id, lantern))
        assertEquals(listOf(Want(juniper.id, lantern, 1_000)), files.wants.value)
        // An answer of another friend, or for another song, changes nothing.
        files.received(robbet, answer)
        files.received(juniper, Message.CampSignal("n2", 1_000, null, CampSignalType.NOT_HERE, song = lantern.copy(title = "Copper Moon")))
        assertEquals(listOf(Want(juniper.id, lantern, 1_000)), files.wants.value)
    }

    @Test
    fun `a friend's copy waits for Wi-Fi with Wi-Fi only on, and a friend on an older KJB is never asked`() = runTest {
        val server = FakeFiles { 1_000L }
        val asker = Side("asker", server, listOf(juniper, rook))
        asker.phone.wifiOnly = true
        val files = asker.files(backgroundScope)
        assertFalse("their KJB cannot answer", files.getCopy(rook.id, lantern))
        assertTrue(asker.friends.posts.isEmpty())
        assertTrue(files.getCopy(juniper.id, lantern))
        val (fileId, card) = sent(server, Random(24).nextBytes(10_000), backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card.copy(songs = listOf(lantern))))
        assertEquals(listOf(fileId to true), asker.phone.receives)
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        assertTrue(files.wants.value.isEmpty())
    }

    // Wi-Fi only

    @Test
    fun `with Wi-Fi only a received song waits for Wi-Fi, and the switch moves the songs still waiting`() = runTest {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(11).nextBytes(10_000), backgroundScope)
        val (otherId, other) = sent(server, Random(12).nextBytes(10_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.wifiOnly = true
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        files.received(juniper, Message.Share("m2", 2_000, other))
        assertEquals(listOf(fileId to true, otherId to true), receiver.phone.receives)
        assertEquals(FileStep.DONE, files.receive(otherId))
        receiver.phone.receives.clear()

        files.wifiOnlyChanged(false)
        assertEquals("only the song still waiting", listOf(fileId to false), receiver.phone.receives)
    }

    // Download songs friends send me (fx13)

    @Test
    fun `with Download songs friends send me off a song's file waits on the server, Download fetches it, and one asked for comes at once`() = runTest {
        var now = 2_000L
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(30).nextBytes(10_000), backgroundScope)
        val (otherId, other) = sent(server, Random(31).nextBytes(10_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
        receiver.phone.wifiOnly = true
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStage.HELD, files.incoming.value.getValue(fileId).stage)
        assertTrue("not fetched", receiver.phone.receives.isEmpty())
        // Download: fetched as any song, Wi-Fi only as set.
        files.download(fileId)
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        assertEquals(listOf(fileId to true), receiver.phone.receives)
        // Get <name>'s copy asked for it: it comes at once.
        assertTrue(files.getCopy(juniper.id, other.songs.single()))
        files.received(juniper, Message.Share("m2", 2_000, other))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(otherId).stage)
        assertEquals(listOf(fileId to true, otherId to true), receiver.phone.receives)
        // Left on the server, then asked for with Get <name>'s copy: the same file granted again comes at once (Grok review).
        val (askedId, asked) = sent(server, Random(33).nextBytes(10_000), backgroundScope)
        files.received(juniper, Message.Share("m4", 2_000, asked))
        assertEquals(FileStage.HELD, files.incoming.value.getValue(askedId).stage)
        now = 2_500
        assertTrue(files.getCopy(juniper.id, asked.songs.single()))
        files.received(juniper, Message.Share("m5", 2_500, asked))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(askedId).stage)
        assertTrue(files.wants.value.isEmpty())
        assertEquals(askedId to true, receiver.phone.receives.last())
        receiver.phone.receives.removeAt(receiver.phone.receives.lastIndex)

        // One left on the server past its end: expired once KJB starts again.
        val (heldId, held) = sent(server, Random(32).nextBytes(10_000), backgroundScope)
        files.received(juniper, Message.Share("m3", 2_000, held))
        assertEquals(FileStage.HELD, files.incoming.value.getValue(heldId).stage)
        now = held.file!!.expiresAt + 1
        val again = receiver.files(backgroundScope)
        again.start()
        assertEquals(FileStage.EXPIRED, again.incoming.value.getValue(heldId).stage)
        assertFalse("never fetched by itself", receiver.phone.receives.any { it.first == heldId })
    }

    // Songs friends send me: Listen first

    @Test
    fun `on Listen first a friend's song comes into the app's own folder and plays from its card, the library and All files access untouched`() = runTest {
        val bytes = Random(34).nextBytes(10_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        // Neither All files access nor a library read is needed: nothing goes into the library.
        receiver.phone.access = false
        receiver.phone.unreadable = true
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertTrue(files.incoming.value.getValue(fileId).listen)
        assertEquals("fetched at once", listOf(fileId to false), receiver.phone.receives)

        assertEquals(FileStep.DONE, files.receive(fileId))
        val here = files.incoming.value.getValue(fileId)
        assertEquals(FileStage.SAVED, here.stage)
        assertTrue(here.listen)
        assertEquals(File(receiver.root, "listen"), File(here.saved!!).parentFile)
        assertArrayEquals(bytes, File(here.saved!!).readBytes())
        assertTrue("nothing saved into the library", receiver.phone.saves.isEmpty())
        assertTrue("no lyrics lookup for it", receiver.phone.pipeline.isEmpty())
        assertTrue("acked as any song", fileId !in server.files)
        // It plays from its card, never as a song of the library.
        val playing = files.playable(card.file!!.hash)!!
        assertEquals("${SongFiles.SCHEME}://$fileId", playing.path)
        assertEquals("Paper Lantern", files.arriving.value.getValue(playing.path).title)
        val first = ByteArray(1_000)
        assertEquals(first.size, files.source(fileId)!!.read(0, first, 0, first.size))
        assertArrayEquals(bytes.copyOf(first.size), first)
        // A Camp's end leaves it.
        files.ended()
        assertEquals(playing, files.playable(card.file!!.hash))

        // Keep: saved into the kjb folder as Always keep saves it, its listen copy gone.
        receiver.phone.access = true
        receiver.phone.unreadable = false
        assertEquals(KeepAnswer.SAVED, files.keep(fileId))
        val kept = files.incoming.value.getValue(fileId)
        assertFalse(kept.listen)
        assertEquals(listOf(kept.saved), receiver.phone.saves)
        assertArrayEquals(bytes, File(kept.saved!!).readBytes())
        assertFalse("the listen copy goes", File(here.saved!!).exists())
        assertEquals(SongRef(kept.saved!!), files.playable(card.file!!.hash))
        assertEquals("nothing to keep twice", KeepAnswer.HAD, files.keep(fileId))
        assertEquals(listOf(kept.saved), receiver.phone.saves)
    }

    @Test
    fun `on Listen first a song asked for goes straight to the library, and Always keep saves at once`() = runTest {
        val server = FakeFiles { 1_000L }
        val (askedId, asked) = sent(server, Random(35).nextBytes(10_000), backgroundScope)
        val (keptId, kept) = sent(server, Random(36).nextBytes(10_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        assertTrue(files.getCopy(juniper.id, asked.songs.single()))
        files.received(juniper, Message.Share("m1", 2_000, asked))
        assertFalse(files.incoming.value.getValue(askedId).listen)
        assertEquals(FileStep.DONE, files.receive(askedId))
        assertEquals(listOf(files.incoming.value.getValue(askedId).saved), receiver.phone.saves)

        receiver.phone.receivedSongs = ReceivedSongs.ALWAYS_KEEP
        files.received(juniper, Message.Share("m2", 2_000, kept))
        assertFalse(files.incoming.value.getValue(keptId).listen)
        assertEquals(FileStep.DONE, files.receive(keptId))
        assertEquals(2, receiver.phone.saves.size)
        assertEquals(emptyList<String>(), File(receiver.root, "listen").list().orEmpty().toList())

        // The same audio only as a Listen first copy is no copy here: Always keep still saves it.
        val (listenId, listen) = sent(server, Random(42).nextBytes(10_000), backgroundScope)
        val (againId, again) = sent(server, Random(42).nextBytes(10_000), backgroundScope)
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        files.received(juniper, Message.Share("m3", 2_000, listen))
        assertEquals(FileStep.DONE, files.receive(listenId))
        receiver.phone.receivedSongs = ReceivedSongs.ALWAYS_KEEP
        files.received(juniper, Message.Share("m4", 2_000, again))
        assertEquals(FileStep.DONE, files.receive(againId))
        assertFalse(files.incoming.value.getValue(againId).had)
        assertEquals(3, receiver.phone.saves.size)
        assertEquals(receiver.phone.saves.last(), files.incoming.value.getValue(againId).saved)
    }

    @Test
    fun `Keep on a Listen first copy whose audio came here since saves nothing and lets the copy go, and another version asks first`() = runTest {
        val theirs = Random(37).nextBytes(10_000)
        val server = FakeFiles { 1_000L }
        val (sameId, same) = sent(server, theirs, backgroundScope)
        val (otherId, other) = sent(server, Random(38).nextBytes(10_000), backgroundScope)
        val (ownId, owned) = sent(server, Random(41).nextBytes(10_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, same))
        files.received(juniper, Message.Share("m2", 2_000, other))
        assertEquals(FileStep.DONE, files.receive(sameId))
        assertEquals(FileStep.DONE, files.receive(otherId))
        val listenPath = files.incoming.value.getValue(sameId).saved!!
        // This phone's own copy of the first since, under its own tags, and so another version of the second (u6).
        val own = receiver.song("TAG|Track 07|".toByteArray() + theirs, at = "Music/Rips/Paper Lantern.mp3")
        receiver.phone.library += own

        assertEquals(KeepAnswer.HAD, files.keep(sameId))
        val had = files.incoming.value.getValue(sameId)
        assertEquals(own.path, had.saved)
        assertTrue(had.had)
        assertFalse(had.listen)
        assertTrue("nothing saved", receiver.phone.saves.isEmpty())
        assertFalse("the listen copy goes", File(listenPath).exists())
        assertTrue("this phone's song stays", File(own.path).exists())

        assertEquals(KeepAnswer.OTHER_COPY, files.keep(otherId))
        assertTrue("still a Listen first copy", files.incoming.value.getValue(otherId).listen)
        assertEquals(KeepAnswer.SAVED, files.keep(otherId, other = true))
        assertEquals(1, receiver.phone.saves.size)
        assertFalse(files.incoming.value.getValue(otherId).listen)

        // Its audio here as it comes: this phone's copy plays, nothing to download.
        receiver.phone.library += receiver.song(Random(41).nextBytes(10_000), at = "Music/Rips/Own.mp3")
        files.received(juniper, Message.Share("m3", 2_000, owned))
        val found = files.incoming.value.getValue(ownId)
        assertEquals(FileStage.SAVED, found.stage)
        assertTrue(found.had)
        assertFalse(found.listen)
    }

    @Test
    fun `a Listen first copy not kept goes 7 days after it came, and never a song kept nor a file of its folder that no record names`() = runTest {
        var now = 2_000L
        val server = FakeFiles { 1_000L }
        val (goneId, gone) = sent(server, Random(39).nextBytes(10_000), backgroundScope)
        val (keptId, kept) = sent(server, Random(40).nextBytes(10_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, gone))
        files.received(juniper, Message.Share("m2", 2_000, kept))
        assertEquals(FileStep.DONE, files.receive(goneId))
        assertEquals(FileStep.DONE, files.receive(keptId))
        val listenPath = files.incoming.value.getValue(goneId).saved!!
        assertEquals(KeepAnswer.SAVED, files.keep(keptId))
        val keptPath = files.incoming.value.getValue(keptId).saved!!
        val stray = File(receiver.root, "listen/${"s".repeat(22)}.mp3").apply { writeText("left by a stop part way") }

        // A moment short: still here.
        now = 2_000 + SongFiles.LISTEN_MS - 1
        val before = receiver.files(backgroundScope)
        before.start()
        assertEquals(FileStage.SAVED, before.incoming.value.getValue(goneId).stage)
        assertTrue(File(listenPath).exists())

        // 7 days on: gone at the next start or return to the front, the row saying so.
        now = 2_000 + SongFiles.LISTEN_MS
        before.resume()
        val after = before.incoming.value.getValue(goneId)
        assertEquals(FileStage.EXPIRED, after.stage)
        assertTrue(after.listen)
        assertNull(after.saved)
        assertFalse(File(listenPath).exists())
        assertNull(before.playable(gone.file!!.hash))
        assertTrue("a song kept stays", File(keptPath).exists())
        assertEquals(FileStage.SAVED, before.incoming.value.getValue(keptId).stage)
        assertEquals("KJB's own record names no stray file: it stays", listOf(stray.name), File(receiver.root, "listen").list().orEmpty().toList())
    }

    @Test
    fun `a Keep that fails or stops part way leaves the Listen first copy, and Keep again takes the name it took, once`() = runTest {
        val bytes = Random(43).nextBytes(10_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStep.DONE, files.receive(fileId))
        val listenPath = files.incoming.value.getValue(fileId).saved!!
        val kjb = File(receiver.root, "saved")

        // Not saved: still the Listen first copy.
        receiver.phone.saveFails = true
        assertEquals(KeepAnswer.NOT_SAVED, files.keep(fileId))
        assertEquals(listenPath, files.incoming.value.getValue(fileId).saved)
        receiver.phone.saveFails = false
        // KJB stopped with the name taken, the copy not there yet.
        receiver.phone.beforeMove = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { files.keep(fileId) }.isFailure)
        receiver.phone.beforeMove = {}
        val taken = kjb.listFiles()!!.single()
        assertEquals(0L, taken.length())
        // Without access the start can't go on with it.
        receiver.phone.access = false
        val half = receiver.files(backgroundScope)
        half.start()
        receiver.phone.access = true
        val row = half.incoming.value.getValue(fileId)
        assertTrue("still a Listen first copy", row.listen)
        assertEquals(listenPath, row.saved)
        assertTrue("the sweep keeps it", File(listenPath).exists())
        assertEquals(KeepAnswer.SAVED, half.keep(fileId))
        assertEquals("the name it took, never a second", taken.path, half.incoming.value.getValue(fileId).saved)
        assertEquals(listOf(taken), kjb.listFiles()!!.toList())
        assertArrayEquals(bytes, taken.readBytes())
        assertFalse(File(listenPath).exists())
    }

    @Test
    fun `a Keep stopped after its copy landed in the library is that copy, never a second, at the next start`() = runTest {
        val bytes = Random(44).nextBytes(10_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStep.DONE, files.receive(fileId))
        val listenPath = files.incoming.value.getValue(fileId).saved!!
        receiver.phone.afterMove = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { files.keep(fileId) }.isFailure)
        receiver.phone.afterMove = {}
        val landed = File(receiver.root, "saved").listFiles()!!.single()
        assertArrayEquals(bytes, landed.readBytes())
        assertTrue(files.incoming.value.getValue(fileId).listen)

        val again = receiver.files(backgroundScope)
        again.start()
        assertEquals("a tap since", KeepAnswer.HAD, again.keep(fileId))
        assertEquals(landed.path, again.incoming.value.getValue(fileId).saved)
        assertFalse(again.incoming.value.getValue(fileId).listen)
        assertEquals(listOf(landed), File(receiver.root, "saved").listFiles()!!.toList())
        assertFalse(File(listenPath).exists())
    }

    @Test
    fun `a second Keep that waited for the first says the song is in the library, saved once, and not once its file is gone`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        val fileId = listening(huddle, receiver, files, 105, backgroundScope).first
        val saving = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        receiver.phone.onSave = {
            saving.complete(Unit)
            gate.await()
        }
        try {
            val first = async { files.keep(fileId) }
            saving.await()
            val second = async(start = CoroutineStart.UNDISPATCHED) { files.keep(fileId) }
            assertTrue("both wait", first.isActive && second.isActive)
            gate.complete(Unit)
            assertEquals(KeepAnswer.SAVED to KeepAnswer.HAD, first.await() to second.await())
        } finally {
            gate.complete(Unit)
        }
        val saved = files.incoming.value.getValue(fileId).saved!!
        assertEquals(listOf(saved), receiver.phone.saves.toList())
        assertTrue(File(saved).delete())
        assertEquals(KeepAnswer.NOT_SAVED, files.keep(fileId))
    }

    @Test
    fun `Keep on a Listen first copy that went, or whose file is gone, answers not saved and copies nothing`() = runTest {
        var now = 2_000L
        val server = FakeFiles { 1_000L }
        val (goneId, gone) = sent(server, Random(45).nextBytes(10_000), backgroundScope)
        val (lostId, lost) = sent(server, Random(46).nextBytes(10_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, gone))
        files.received(juniper, Message.Share("m2", 2_000, lost))
        assertEquals(FileStep.DONE, files.receive(goneId))
        assertEquals(FileStep.DONE, files.receive(lostId))
        val lostPath = files.incoming.value.getValue(lostId).saved!!
        File(lostPath).delete()
        assertEquals(KeepAnswer.NOT_SAVED, files.keep(lostId))
        assertTrue(files.incoming.value.getValue(lostId).listen)
        assertEquals(lostPath, files.incoming.value.getValue(lostId).saved)

        now = 2_000 + SongFiles.LISTEN_MS
        files.resume()
        assertEquals(KeepAnswer.NOT_SAVED, files.keep(goneId))
        val expired = files.incoming.value.getValue(goneId)
        assertEquals(FileStage.EXPIRED, expired.stage)
        assertTrue(expired.listen)
        assertTrue("nothing copied", receiver.phone.saves.isEmpty())
    }

    @Test
    fun `two cards with the same song on Listen first each play their own copy`() = runTest {
        val bytes = Random(47).nextBytes(10_000)
        val server = FakeFiles { 1_000L }
        val (firstId, first) = sent(server, bytes, backgroundScope)
        val (secondId, second) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, first))
        files.received(juniper, Message.Share("m2", 2_000, second))
        assertEquals(FileStep.DONE, files.receive(firstId))
        assertEquals(FileStep.DONE, files.receive(secondId))
        val hash = first.file!!.hash
        assertEquals(hash, second.file!!.hash)
        assertEquals("${SongFiles.SCHEME}://$firstId", files.listen(files.incoming.value.getValue(firstId))!!.path)
        assertEquals("${SongFiles.SCHEME}://$secondId", files.listen(files.incoming.value.getValue(secondId))!!.path)
        assertEquals("Paper Lantern", files.arriving.value.getValue("${SongFiles.SCHEME}://$secondId").title)
    }

    @Test
    fun `the 7 day sweep leaves every Listen first copy in the queue playing, one played before too, and lets the rest go, one left in Recent too`() = runTest {
        var now = 2_000L
        val server = FakeFiles { 1_000L }
        val sends = (0 until 4).map { sent(server, Random(60 + it).nextBytes(10_000), backgroundScope) }
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        sends.forEachIndexed { at, (fileId, card) ->
            files.received(juniper, Message.Share("m$at", 2_000, card))
            assertEquals(FileStep.DONE, files.receive(fileId))
        }
        val (played, playing, next, recent) = sends.map { it.first }
        val listenPaths = sends.map { files.incoming.value.getValue(it.first).saved!! }
        fun queue(id: String, songs: List<String>, index: Int) = Queue(id, QueueSource(SourceKind.HUDDLE, id, "Kit"), songs.mapIndexed { at, song -> QueueItem(at.toLong(), SongRef("${SongFiles.SCHEME}://$song")) }, index)
        receiver.phone.queues = QueueBook(listOf(queue("q1", listOf(played, playing, next), 1), queue("q2", listOf(recent), 0)), currentId = "q1", recent = listOf("q2"))
        now = 2_000 + SongFiles.LISTEN_MS
        files.resume()
        // Repeat, going back or the queue's end coming round play the one before again.
        assertEquals(listOf(FileStage.SAVED, FileStage.SAVED, FileStage.SAVED, FileStage.EXPIRED), listOf(played, playing, next, recent).map { files.incoming.value.getValue(it).stage })
        assertEquals(listOf(true, true, true, false), listenPaths.map { File(it).exists() })
        receiver.phone.queues = QueueBook()
        files.resume()
        assertTrue(listOf(played, playing, next).all { files.incoming.value.getValue(it).stage == FileStage.EXPIRED })
        assertTrue(listenPaths.none { File(it).exists() })
    }

    @Test
    fun `the 7 day sweep lets nothing go while the player's queues cannot be read`() = runTest {
        var now = 2_000L
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(66).nextBytes(10_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStep.DONE, files.receive(fileId))
        val listenPath = files.incoming.value.getValue(fileId).saved!!
        val stray = File(File(listenPath).parentFile, "stray.mp3").apply { writeText("left by a stop") }
        now = 2_000 + SongFiles.LISTEN_MS
        receiver.phone.queues = null
        files.resume()
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
        assertTrue(File(listenPath).exists() && stray.exists())
        receiver.phone.queues = QueueBook()
        files.resume()
        assertEquals(FileStage.EXPIRED, files.incoming.value.getValue(fileId).stage)
        assertFalse(File(listenPath).exists())
        assertTrue(stray.exists())
    }

    @Test
    fun `as KJB starts no Listen first copy past its days goes while the player's queues are not read yet, and then only the one in no kept or pinned queue`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val before = receiver.anew(backgroundScope)
        val copies = listOf(130, 131, 132).map { listening(huddle, receiver, before, it, backgroundScope) }
        val (kept, pinned, none) = copies.map { it.first }
        fun queue(id: String, song: String) = Queue(id, QueueSource(SourceKind.HUDDLE, id, "Kit"), listOf(QueueItem(0, SongRef("${SongFiles.SCHEME}://$song"))), 0)
        receiver.phone.queues = QueueBook(listOf(queue("q1", kept), queue("q2", pinned)), saved = listOf("q1", "q2"), pinned = listOf("q2"))
        now += 8 * DAY_MS
        val asked = CompletableDeferred<Unit>()
        val read = CompletableDeferred<Unit>()
        receiver.phone.beforeQueues = {
            asked.complete(Unit)
            read.await()
        }
        val files = receiver.anew(backgroundScope)
        val starting = backgroundScope.launch { files.start() }
        fun here() = copies.map { (fileId, _, copy) -> files.incoming.value.getValue(fileId).stage to copy.exists() }
        val stays = FileStage.SAVED to true
        try {
            assertEquals("the server's clock, past their days", now, receiver.friends.time.now())
            lookTill({ "the queues asked for" }) { asked.isCompleted }
            var looks = 0
            lookTill({ "more looks" }) { ++looks > 20 }
            assertEquals("the queues not read yet", listOf(stays, stays, stays), here())
            read.complete(Unit)
            lookTill({ "$none gone: ${here()}" }) { here()[2] == FileStage.EXPIRED to false }
            lookTill({ "the start" }) { starting.isCompleted }
            files.resume()
            assertEquals("kept, pinned and in no queue", listOf(stays, stays, FileStage.EXPIRED to false), here())
        } finally {
            read.complete(Unit)
        }
    }

    @Test
    fun `adopting a copy that landed, its book write failing, keeps the Listen first copy, and the next Keep adopts it and has the library scan it`() = runTest {
        val bytes = Random(64).nextBytes(10_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStep.DONE, files.receive(fileId))
        val listenPath = files.incoming.value.getValue(fileId).saved!!
        receiver.phone.afterMove = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { files.keep(fileId) }.isFailure)
        receiver.phone.afterMove = {}
        val landed = File(receiver.root, "saved").listFiles()!!.single()

        // Without access the start can't go on with it.
        receiver.phone.access = false
        val again = receiver.files(backgroundScope)
        again.start()
        receiver.phone.access = true
        receiver.full(true)
        assertEquals("the heart then loves nothing", KeepAnswer.NOT_SAVED, again.keep(fileId))
        assertTrue(File(listenPath).exists())
        assertEquals(listenPath, again.incoming.value.getValue(fileId).saved)
        assertTrue(again.incoming.value.getValue(fileId).listen)
        receiver.full(false)
        assertEquals(KeepAnswer.SAVED, again.keep(fileId))
        assertEquals(listOf(landed.path), receiver.phone.scans)
        assertFalse(File(listenPath).exists())
    }

    @Test
    fun `another song at the name a stopped Keep took is never taken for its copy`() = runTest {
        val bytes = Random(65).nextBytes(10_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStep.DONE, files.receive(fileId))
        receiver.phone.beforeMove = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { files.keep(fileId) }.isFailure)
        receiver.phone.beforeMove = {}
        val taken = File(receiver.root, "saved").listFiles()!!.single()
        val other = Random(66).nextBytes(10_000)
        taken.writeBytes(other)

        assertEquals(KeepAnswer.SAVED, files.keep(fileId))
        val kept = File(files.incoming.value.getValue(fileId).saved!!)
        assertFalse(kept == taken)
        assertArrayEquals(bytes, kept.readBytes())
        assertArrayEquals(other, taken.readBytes())
    }

    @Test
    fun `the empty name a stopped Keep left goes once Keep finds your own copy, and is the song's at the next start, its days over or not`() = runTest {
        var now = 2_000L
        val bytes = Random(67).nextBytes(10_000)
        val server = FakeFiles { 1_000L }
        val (ownId, own) = sent(server, bytes, backgroundScope)
        val (goneId, gone) = sent(server, Random(68).nextBytes(10_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, own))
        files.received(juniper, Message.Share("m2", 2_000, gone))
        assertEquals(FileStep.DONE, files.receive(ownId))
        assertEquals(FileStep.DONE, files.receive(goneId))
        receiver.phone.beforeMove = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { files.keep(ownId) }.isFailure)
        assertTrue(runCatching { files.keep(goneId) }.isFailure)
        receiver.phone.beforeMove = {}
        val ownName = File(files.incoming.value.getValue(ownId).keeping!!)
        val goneName = File(files.incoming.value.getValue(goneId).keeping!!)
        assertEquals(listOf(0L, 0L), listOf(ownName.length(), goneName.length()))

        receiver.phone.library += receiver.song(bytes, "Mine.mp3")
        assertEquals(KeepAnswer.HAD, files.keep(ownId))
        assertFalse(ownName.exists())
        assertNull(files.incoming.value.getValue(ownId).keeping)

        now = 2_000 + SongFiles.LISTEN_MS
        val next = receiver.files(backgroundScope)
        next.start()
        val row = next.incoming.value.getValue(goneId)
        assertEquals("in the library, by the name it took", Triple(FileStage.SAVED, false, goneName.path), Triple(row.stage, row.listen, row.saved))
        assertArrayEquals(Random(68).nextBytes(10_000), goneName.readBytes())
        assertEquals("once", listOf(goneName), File(receiver.root, "saved").listFiles()!!.toList())
        assertNull(row.keeping)
    }

    @Test
    fun `a Listen first copy to be kept has its name in the library still after its days, and one that is not lets it go`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val logged = CopyOnWriteArrayList<String>()
        val files = receiver.files(backgroundScope, log = { logged += it })
        val rows = listOf(107, 108).map { listening(huddle, receiver, files, it, backgroundScope).first }.map { files.incoming.value.getValue(it) }
        val names = rows.map { File(receiver.root, "${it.fileId}.mp3").apply { createNewFile() } }
        now += 8 * DAY_MS
        // No access to save it with: what goes is the days' doing alone.
        receiver.phone.access = false
        files.putIncoming(listOf(rows[0].copy(yes = true, keeping = names[0].path)))
        files.resume()
        assertEquals("to be kept: its name, its copy, its row", Triple(true, true, FileStage.SAVED), Triple(names[0].exists(), File(rows[0].saved!!).exists(), files.incoming.value.getValue(rows[0].fileId).stage))
        assertEquals("said of it", emptyList<String>(), logged.toList())
        assertFalse("waiting to be deleted", "${rows[0].fileId}.mp3" in Regex("\"leaving\":\\[[^]]*]").find(File(receiver.root, "huddle-files.json").readText())?.value.orEmpty())

        files.putIncoming(listOf(rows[1].copy(keeping = names[1].path)))
        files.resume()
        assertEquals("not to be kept", Triple(false, false, FileStage.EXPIRED), Triple(names[1].exists(), File(rows[1].saved!!).exists(), files.incoming.value.getValue(rows[1].fileId).stage))
    }

    @Test
    fun `a Keep tapped while KJB saves another song counts from the tap, KJB closed before its turn and its days over since`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val run = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext.job))
        val before = receiver.files(run)
        before.start()
        val first = listening(huddle, receiver, before, 109, backgroundScope).first
        val (second, _, copy) = listening(huddle, receiver, before, 110, backgroundScope)
        val bytes = copy.readBytes()
        val saving = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        receiver.phone.onSave = {
            saving.complete(Unit)
            gate.await()
        }
        try {
            run.launch { before.keep(first) }
            saving.await()
            run.launch { before.keep(second) }
            withContext(Dispatchers.IO) { withTimeoutOrNull(40_000) { while (!before.incoming.value.getValue(second).yes) delay(20) } }
        } finally {
            run.cancel()
            gate.complete(Unit)
        }
        run.coroutineContext.job.join()
        assertTrue("not saved before KJB closed", before.incoming.value.getValue(second).listen)

        now += 8 * DAY_MS
        val next = receiver.files(backgroundScope)
        next.start()
        val row = next.incoming.value.getValue(second)
        assertEquals("its stage, on Listen first, its audio", Triple(FileStage.SAVED, false, true), Triple(row.stage, row.listen, row.saved?.let { File(it).readBytes().contentEquals(bytes) }))
        assertEquals("each once", 2, File(receiver.root, "saved").list()!!.size)
    }

    @Test
    fun `a Keep that asks about another version here is no yes, a list's save under way or not`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.start()
        val (first, tapped, listed) = listOf(111, 112, 113).map { listening(huddle, receiver, files, it, backgroundScope).first }
        val saving = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        receiver.phone.onSave = {
            saving.complete(Unit)
            gate.await()
        }
        try {
            backgroundScope.launch { files.keep(first) }
            saving.await()
            // The first's own copy is another version of the others by the time it is saved.
            receiver.phone.library += receiver.song(Random(114).nextBytes(10_000), at = "Music/Rips/Paper Lantern.mp3")
            val answer = backgroundScope.async { files.keep(tapped) }
            lookTill({ "the tap's mark" }) { files.incoming.value.getValue(tapped).yes }
            receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$listed")))
            lookTill({ "the list's mark" }) { files.incoming.value.getValue(listed).yes }
            gate.complete(Unit)
            assertEquals(KeepAnswer.OTHER_COPY, answer.await())
        } finally {
            gate.complete(Unit)
        }
        lookTill({ "the list's song" }) { !files.incoming.value.getValue(listed).listen }
        files.resume()
        assertEquals("the one asked about: on Listen first, to be kept", true to false, files.incoming.value.getValue(tapped).let { it.listen to it.yes })
        assertEquals(KeepAnswer.SAVED, files.keep(tapped, other = true))
        assertFalse(files.incoming.value.getValue(tapped).listen)
    }

    /** [receiver] on Listen first with [seed]'s song come whole to it: its file id, its card, and where its copy is. */
    private suspend fun listening(server: FakeFiles, receiver: Side, files: SongFiles, seed: Int, scope: CoroutineScope, lyrics: CardLyrics? = null): Triple<String, Card, File> {
        val (fileId, card) = sent(server, Random(seed).nextBytes(10_000), scope)
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        files.received(juniper, Message.Share("m-$fileId", 2_000, card, lyrics))
        assertEquals(FileStep.DONE, files.receive(fileId))
        return Triple(fileId, card, File(files.incoming.value.getValue(fileId).saved!!))
    }

    @Test
    fun `no wrong clock on this phone takes a Listen first copy early, nor a server that gives no answer`() = runTest {
        var now = 1_800_000_000_000L
        var server = now
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        receiver.friends.serverMs = { server }
        val (fileId, _, copy) = listening(huddle, receiver, receiver.files(backgroundScope), 70, backgroundScope)
        val came = now

        suspend fun startedAt(phone: Long, says: Long?): IncomingFile {
            now = phone
            server = says ?: server
            receiver.friends.answered = says != null
            return receiver.anew(backgroundScope).also { it.start() }.incoming.value.getValue(fileId)
        }
        // This phone's clock 40 days ahead, over a row's 30 days too, then a year back; the server's is a day on.
        for (phone in listOf(came + 40 * DAY_MS, came - 365 * DAY_MS)) {
            assertEquals("$phone", FileStage.SAVED, startedAt(phone, came + DAY_MS).stage)
            assertTrue("$phone", copy.exists())
        }
        assertEquals("no answer", FileStage.SAVED, startedAt(came + 40 * DAY_MS, null).stage)
        assertTrue(copy.exists())
        assertEquals("a moment short of 7 days", FileStage.SAVED, startedAt(came - 365 * DAY_MS, came + 7 * DAY_MS - 1).stage)
        assertEquals(FileStage.EXPIRED, startedAt(came - 365 * DAY_MS, came + 7 * DAY_MS).stage)
        assertFalse(copy.exists())
    }

    @Test
    fun `a Listen first copy that came with no answer of the server's clock is counted from its first answer`() = runTest {
        val start = 1_800_000_000_000L
        var server = start
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { start + 100 * DAY_MS })
        receiver.friends.serverMs = { server }
        receiver.friends.answered = false
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 71, backgroundScope)
        assertEquals("all its days while not counted", 7, files.daysLeft(files.incoming.value.getValue(fileId)))
        files.resume()
        assertEquals("not counted by this phone's clock", 0L, files.incoming.value.getValue(fileId).landed)
        receiver.friends.time.heard(server)
        files.resume()
        assertTrue(copy.exists())
        server = start + 7 * DAY_MS - 1
        files.resume()
        assertTrue(copy.exists())
        server = start + 7 * DAY_MS
        files.resume()
        assertFalse(copy.exists())
        assertEquals(FileStage.EXPIRED, files.incoming.value.getValue(fileId).stage)
    }

    @Test
    fun `after a restart no Listen first copy goes till an answer says the server's clock, and one whose days are over goes with it`() = runTest {
        var server = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { server })
        val (fileId, _, copy) = listening(huddle, receiver, receiver.anew(backgroundScope), 81, backgroundScope)
        server += 8 * DAY_MS
        receiver.friends.answered = false
        val files = receiver.anew(backgroundScope)
        files.start()
        files.resume()
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
        assertTrue(copy.exists())
        assertEquals("this phone's clock only draws the words", 1, files.daysLeft(files.incoming.value.getValue(fileId)))

        receiver.friends.time.heard(server)
        withContext(Dispatchers.IO) { withTimeoutOrNull(40_000) { while (copy.exists()) delay(10) } }
        assertFalse("the first answer lets it go, KJB still in front", copy.exists())
        assertEquals(FileStage.EXPIRED, files.incoming.value.getValue(fileId).stage)
    }

    @Test
    fun `what went after its days is one line of the log with the count, naming no song and no friend`() = runTest {
        var now = 1_800_000_000_000L
        val logged = CopyOnWriteArrayList<String>()
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope, log = { logged += it })
        val copies = listOf(82, 83).map { listening(huddle, receiver, files, it, backgroundScope) }
        files.resume()
        assertEquals("nothing went", emptyList<String>(), logged.toList())
        now += 7 * DAY_MS
        files.resume()
        files.resume()
        assertEquals(listOf("song files: 2 not kept are past their days"), logged.toList())
        assertTrue(copies.none { it.third.exists() })
    }

    @Test
    fun `the songs of the queue playing, kept and pinned queues are told as staying, Recent's are not, and none while the queues cannot be read`() = runTest {
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        fun queue(id: String) = Queue(id, QueueSource(SourceKind.HUDDLE, id, "Kit"), listOf(QueueItem(0, SongRef("${SongFiles.SCHEME}://$id"))), 0)
        receiver.phone.queues = null
        val files = receiver.files(backgroundScope)
        val told = files.queued.stateIn(backgroundScope)
        suspend fun told(want: Set<String>?): Set<String>? = withContext(Dispatchers.IO) { withTimeoutOrNull(5_000) { told.first { it == want } } } ?: told.value
        assertNull(told(null))
        receiver.phone.queues = QueueBook(listOf("playing", "kept", "pinned", "recent").map(::queue), currentId = "playing", recent = listOf("recent"), saved = listOf("kept", "pinned"), pinned = listOf("pinned"))
        val staying = setOf("playing", "kept", "pinned").map { "${SongFiles.SCHEME}://$it" }.toSet()
        assertEquals(staying, told(staying))
        receiver.phone.queues = QueueBook()
        assertEquals(emptySet<String>(), told(emptySet()))
    }

    @Test
    fun `an answer without the server's own time lets no Listen first copy go, whatever date it came with`() = runTest {
        var server = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { server })
        val (fileId, _, copy) = listening(huddle, receiver, receiver.files(backgroundScope), 100, backgroundScope)
        server += 8 * DAY_MS
        receiver.friends.answered = false
        val files = receiver.files(backgroundScope)
        files.start()
        var said = ""
        // As a hotel's Wi-Fi may answer in the server's place: a date in its headers, and none of the server's own words.
        val http = HttpPort { HttpAnswer.Answered(200, mapOf("date" to "Sun, 01 Jan 2040 00:00:00 GMT"), """{$said"mailboxes":[{"mailbox":"box","messages":[],"more":false}]}""".encodeToByteArray()) }
        val client = HuddleClient(host, "KJB/test", http, clock = { server }, ticks = { server * 1_000_000 }, time = receiver.friends.time)
        assertNotNull(client.inbox(listOf("box")))
        files.resume()
        assertNull(receiver.friends.time.now())
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
        assertTrue(copy.exists())

        said = "\"now\":$server,"
        client.inbox(listOf("box"))
        files.resume()
        assertEquals(FileStage.EXPIRED, files.incoming.value.getValue(fileId).stage)
        assertFalse(copy.exists())
    }

    @Test
    fun `the days a Listen first copy has left follow the server's clock, 7 as it comes and 1 at its last`() = runTest {
        val start = 1_800_000_000_000L
        var server = start
        val huddle = FakeFiles { 1_900_000_000_000L }
        // This phone's clock two days ahead all along.
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { server + 2 * DAY_MS })
        receiver.friends.serverMs = { server }
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 72, backgroundScope)
        suspend fun left(at: Long): Int {
            server = start + at
            files.resume()
            return files.daysLeft(files.incoming.value.getValue(fileId))
        }
        assertEquals(listOf(7, 6, 1, 1), listOf(left(0), left(DAY_MS), left(6 * DAY_MS), left(7 * DAY_MS - 1)))
        assertTrue(copy.exists())
    }

    @Test
    fun `a record gone or cut short takes no Listen first copy with it`() = runTest {
        for ((name, change) in listOf<Pair<String, (String) -> String?>>(
            "gone" to { null },
            "cut short" to { it.take(it.length / 2) },
        )) {
            var now = 1_800_000_000_000L
            val huddle = FakeFiles { 1_900_000_000_000L }
            val receiver = Side("receiver-$name", huddle, listOf(juniper), clock = { now })
            val (fileId, _, copy) = listening(huddle, receiver, receiver.files(backgroundScope), 73, backgroundScope)
            val book = File(receiver.root, "huddle-files.json")
            val text = book.readText()
            assertTrue(name, "\"listen\":true" in text && "\"landed\":$now" in text)
            change(text)?.let(book::writeText) ?: book.delete()
            now += 20 * DAY_MS
            val files = receiver.files(backgroundScope)
            files.start()
            assertTrue(name, copy.exists())
            assertNull(name, files.incoming.value[fileId])
            now += 20 * DAY_MS
            files.resume()
            assertTrue("$name: no record of it, so it stays", copy.exists())
        }
    }

    @Test
    fun `a Listen first copy whose mark 4_6_0 dropped goes into the library at the next start, and never goes by days while it cannot`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val (fileId, _, copy) = listening(huddle, receiver, receiver.files(backgroundScope), 73, backgroundScope)
        val bytes = copy.readBytes()
        val book = File(receiver.root, "huddle-files.json")
        // KJB 4.6.0 reads past what it does not know and writes the book without it.
        val without = book.readText().also { assertTrue("\"listen\":true" in it) }.replace(Regex(""","(listen|landed|keeping|leaving)":(true|false|null|\d+|\[[^]]*])"""), "")
        assertFalse("\"listen\"" in without || "\"landed\"" in without)
        book.writeText(without)
        // Another version of the song here since: theirs is saved beside it all the same.
        receiver.phone.library += receiver.song(Random(84).nextBytes(10_000), at = "Music/Rips/Paper Lantern.mp3")
        for (day in listOf(20, 8, 30)) {
            now += day * DAY_MS
            // No access to the music, then no room for the song.
            receiver.phone.access = day == 30
            receiver.phone.saveFails = day == 30
            val files = receiver.anew(backgroundScope)
            files.start()
            files.resume()
            val row = files.incoming.value.getValue(fileId)
            assertEquals(FileStage.SAVED, row.stage)
            assertNotNull("still plays from its card", files.listen(row))
            assertTrue(copy.exists())
        }
        receiver.phone.saveFails = false
        val files = receiver.anew(backgroundScope)
        files.start()
        val kept = files.incoming.value.getValue(fileId)
        assertFalse(kept.listen)
        assertEquals("saved once", listOf(kept.saved), receiver.phone.saves.toList())
        assertArrayEquals(bytes, File(kept.saved!!).readBytes())
        assertFalse(copy.exists())
    }

    @Test
    fun `a song 4_6_0 saved stays on Listen first, whatever its row says and however old it is`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val (fileId, card) = sent(huddle, Random(74).nextBytes(10_000), backgroundScope)
        val saved = File(receiver.root, "saved/Kit Calloway - Paper Lantern.mp3").apply { parentFile?.mkdirs() }.apply { writeBytes(Random(74).nextBytes(10_000)) }
        receiver.anew(backgroundScope).putIncoming(listOf(IncomingFile(fileId, juniper.id, lantern, card.file!!.copy(key = null, token = null), FileStage.SAVED, got = 1, saved = saved.path, at = now)))
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        for (day in listOf(8, 20, 40)) {
            now = 1_800_000_000_000L + day * DAY_MS
            val files = receiver.anew(backgroundScope)
            files.start()
            assertFalse("day $day", files.incoming.value[fileId]?.listen == true)
            assertTrue("day $day", saved.exists())
        }
    }

    @Test
    fun `a Listen first copy landed before its record says so comes whole from there, nothing fetched again`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val bytes = Random(75).nextBytes(10_000)
        val (fileId, card) = sent(huddle, bytes, backgroundScope)
        val receiver = Side("receiver", huddle, listOf(juniper))
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        // KJB stopped between the move and the record: the ack goes there.
        huddle.beforeAck = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { files.receive(fileId) }.isFailure)
        huddle.beforeAck = {}
        val copy = File(receiver.root, "listen/$fileId.mp3")
        assertTrue(copy.exists() && files.incoming.value.getValue(fileId).stage != FileStage.SAVED)

        huddle.getsLeft = 0
        val again = receiver.files(backgroundScope)
        again.start()
        assertEquals(FileStep.DONE, again.receive(fileId))
        assertEquals(FileStage.SAVED, again.incoming.value.getValue(fileId).stage)
        assertArrayEquals(bytes, copy.readBytes())
        assertEquals("one copy", listOf(copy), File(receiver.root, "listen").listFiles()!!.toList())
        assertEquals("no part left", emptyList<String>(), receiver.dir.list().orEmpty().toList())
    }

    @Test
    fun `a Listen first copy whose days are over but could not be deleted then is at the next start`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 76, backgroundScope)
        now += 7 * DAY_MS
        // Its record written, the file still there: where KJB may be stopped.
        assertTrue(copy.parentFile!!.setWritable(false))
        files.resume()
        assertTrue(copy.parentFile!!.setWritable(true))
        assertEquals(FileStage.EXPIRED, files.incoming.value.getValue(fileId).stage)
        assertNull("its row says it went: nothing plays it", files.listen(files.incoming.value.getValue(fileId)))
        assertTrue(copy.exists())
        receiver.files(backgroundScope).start()
        assertFalse(copy.exists())
    }

    @Test
    fun `a Listen first copy in a kept or pinned queue stays till it is in none, all stay while the playlists cannot be read, and one in a playlist or Favourites is kept`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.start()
        val (fileId, _, copy) = listening(huddle, receiver, files, 77, backgroundScope)
        val ref = SongRef("${SongFiles.SCHEME}://$fileId")
        val queue = Queue("q1", QueueSource(SourceKind.HUDDLE, "q1", "Kit"), listOf(QueueItem(0, ref)), 0)
        receiver.phone.queues = QueueBook(listOf(queue), saved = listOf("q1"))
        now += 10 * DAY_MS
        for ((name, lists, queues) in listOf(
            Triple("a kept queue", PlaylistsState(), QueueBook(listOf(queue), saved = listOf("q1"))),
            Triple("a pinned queue", PlaylistsState(), QueueBook(listOf(queue), saved = listOf("q1"), pinned = listOf("q1"))),
            Triple("not read", null, QueueBook()),
        )) {
            receiver.phone.playlists = lists
            receiver.phone.queues = queues
            files.resume()
            assertEquals(name, Triple(FileStage.SAVED, true, false), files.incoming.value.getValue(fileId).let { Triple(it.stage, it.listen, it.yes) })
            assertTrue(name, copy.exists())
        }
        receiver.phone.playlists = PlaylistsState()
        files.resume()
        assertFalse(copy.exists())

        for ((seed, list) in listOf<Pair<Int, (SongRef) -> PlaylistsState>>(123 to { PlaylistsState(playlists = listOf(Playlist("p1", "Road trip", listOf(it), 1))) }, 124 to { PlaylistsState(favouriteSongs = listOf(it)) })) {
            val listed = listening(huddle, receiver, files, seed, backgroundScope).first
            receiver.phone.playlists = list(SongRef("${SongFiles.SCHEME}://$listed"))
            lookTill({ "$seed in the library" }) { !files.incoming.value.getValue(listed).listen }
            receiver.phone.playlists = PlaylistsState()
            now += 10 * DAY_MS
            files.resume()
            assertTrue("$seed, taken out again", files.incoming.value.getValue(listed).let { it.stage == FileStage.SAVED && File(it.saved!!).exists() })
        }
    }

    @Test
    fun `a queue has a friend's song by its card's address till it is kept, then by its library address, and none of a Camp's temporary copy once the book is read`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val before = receiver.files(backgroundScope)
        val fileId = listening(huddle, receiver, before, 106, backgroundScope).first
        val row = before.incoming.value.getValue(fileId)
        before.putIncoming(listOf(row, row.copy(fileId = "camp", friendId = null, temporary = true, listen = false)))
        val (card, camp, unknown) = listOf(fileId, "camp", "none").map { SongRef("${SongFiles.SCHEME}://$it") }

        val files = receiver.files(backgroundScope)
        assertEquals("not read", listOf(card, camp, unknown), listOf(card, camp, unknown).map(files::queuedAs))
        files.saved()
        assertEquals("read", listOf(card, null, null), listOf(card, camp, unknown).map(files::queuedAs))
        assertEquals(KeepAnswer.SAVED, files.keep(fileId))
        assertEquals("kept", SongRef(receiver.phone.saves.single()), files.queuedAs(card))
    }

    @Test
    fun `a Listen first copy put into Favourites and a playlist is kept, and both have it once by its address in the library, in its place with its date, after a second tap too`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.start()
        val (fileId, _, copy) = listening(huddle, receiver, files, 90, backgroundScope)
        val bytes = copy.readBytes()
        val card = SongRef("${SongFiles.SCHEME}://$fileId")
        val (first, last) = SongRef("/music/a.mp3", 1) to SongRef("/music/b.mp3", 2)
        receiver.phone.playlists = PlaylistsState(
            playlists = listOf(Playlist("p1", "Road trip", listOf(first, card, last), 1)), favouriteSongs = listOf(first, card, last), favouriteAdded = mapOf(first.path to 5L, card.path to 7L),
        )
        lookTill({ "the lists: ${receiver.phone.playlists}" }) { receiver.phone.playlists!!.favouriteSongs[1] != card }
        val saved = SongRef(files.incoming.value.getValue(fileId).saved!!)
        assertFalse(files.incoming.value.getValue(fileId).listen)
        assertArrayEquals(bytes, File(saved.path).readBytes())
        val kept = PlaylistsState(playlists = listOf(Playlist("p1", "Road trip", listOf(first, saved, last), 1)), favouriteSongs = listOf(first, saved, last), favouriteAdded = mapOf(first.path to 5L, saved.path to 7L))
        assertEquals(kept, receiver.phone.playlists)

        // The heart tapped again where it still shows the card's song.
        receiver.phone.playlists = kept.favourite(listOf(card), favourite = true, at = 9)
        lookTill({ "the lists after a second tap: ${receiver.phone.playlists}" }) { receiver.phone.playlists!!.favouriteSongs.none { it == card } }
        assertEquals("there once, with the date it had", kept.copy(favouriteSongs = listOf(saved, first, last)).favouriteSongs.toSet() to kept.favouriteAdded, receiver.phone.playlists!!.let { it.favouriteSongs.toSet() to it.favouriteAdded })
        assertEquals(3, receiver.phone.playlists!!.favouriteSongs.size)
        assertEquals("saved once", listOf(saved.path), receiver.phone.saves.toList())
    }

    @Test
    fun `a friend's song hearted again where its card still shows, before the lists it was moved in are looked at, is in Favourites once, by its address in the library`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.start()
        val fileId = listening(huddle, receiver, files, 140, backgroundScope).first
        val card = SongRef("${SongFiles.SCHEME}://$fileId")
        val gate = CompletableDeferred<Unit>()
        var given: PlaylistsState? = null
        // Given the lists with the card, KJB is slow to look at the next.
        receiver.phone.listsGiven = { lists ->
            if (lists?.favouriteSongs == listOf(card)) gate.await()
            given = lists
        }
        try {
            receiver.phone.updatePlaylists { it.favourite(listOf(card), favourite = true, at = 7) }
            lookTill({ "the list: ${receiver.phone.playlists}" }) { receiver.phone.playlists!!.favouriteSongs != listOf(card) }
            val saved = SongRef(files.incoming.value.getValue(fileId).saved!!)
            assertEquals(PlaylistsState(favouriteSongs = listOf(saved), favouriteAdded = mapOf(saved.path to 7L)), receiver.phone.playlists)
            receiver.phone.updatePlaylists { it.favourite(listOf(card), favourite = true, at = 9) }
            assertEquals("the second tap", listOf(card, saved), receiver.phone.playlists!!.favouriteSongs)
            gate.complete(Unit)
            lookTill({ "the lists looked at again: $given" }) { given?.favouriteSongs?.contains(saved) == true }
            // All that look does is on the test's own thread.
            runCurrent()
            assertEquals("there once, with the date it had", PlaylistsState(favouriteSongs = listOf(saved), favouriteAdded = mapOf(saved.path to 7L)), receiver.phone.playlists)
            assertEquals("saved once", listOf(saved.path), receiver.phone.saves.toList())
        } finally {
            gate.complete(Unit)
        }
    }

    @Test
    fun `changes of the lists that put no friend's song in them write nothing, scan nothing and save nothing, one kept and one on Listen first here`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.start()
        val (kept, _) = listOf(141, 142).map { listening(huddle, receiver, files, it, backgroundScope).first }
        receiver.phone.updatePlaylists { it.favourite(listOf(SongRef("${SongFiles.SCHEME}://$kept")), favourite = true, at = 7) }
        lookTill({ "the list: ${receiver.phone.playlists}" }) { receiver.phone.playlists!!.favouriteSongs.none { it.path.startsWith(SongFiles.SCHEME) } }
        // What the Keep still had to do is over.
        files.resume()
        val book = File(receiver.root, "huddle-files.json").apply { assertTrue(setLastModified(1_000)) }
        fun done() = listOf(receiver.phone.scans.toList(), receiver.phone.saves.toList(), files.incoming.value, book.lastModified())
        val (before, writes) = done() to receiver.phone.listWrites
        var given: PlaylistsState? = null
        receiver.phone.listsGiven = { given = it }
        for (n in 1..3) {
            receiver.phone.updatePlaylists { it.favourite(listOf(SongRef("/music/$n.mp3", n.toLong())), favourite = true, at = 10L + n) }
            lookTill({ "the lists looked at: $given" }) { given == receiver.phone.playlists }
        }
        // What that look asks for is asked for by then, and a Keep of a song not here waits for the book and for any song being kept.
        runCurrent()
        assertEquals(KeepAnswer.NOT_SAVED, files.keep("none"))
        assertEquals(before, done())
        assertEquals("the lists changed by these three alone", writes + 3, receiver.phone.listWrites)
    }

    @Test
    fun `a Listen first copy put in a list after its days, before KJB has marked it, does not go with them, and is kept`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.start()
        val (fileId, _, copy) = listening(huddle, receiver, files, 143, backgroundScope)
        val bytes = copy.readBytes()
        now += 8 * DAY_MS
        val held = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        receiver.phone.listsGiven = {
            held.complete(Unit)
            gate.await()
        }
        try {
            receiver.phone.updatePlaylists { it.favourite(listOf(SongRef("/music/a.mp3", 1)), favourite = true, at = 5) }
            lookTill({ "the lists looked at" }) { held.isCompleted }
            receiver.phone.updatePlaylists { it.favourite(listOf(SongRef("${SongFiles.SCHEME}://$fileId")), favourite = true, at = 7) }
            files.resume()
            assertEquals("here, not marked yet", Triple(FileStage.SAVED, true, false), files.incoming.value.getValue(fileId).let { Triple(it.stage, it.listen, it.yes) })
            assertArrayEquals(bytes, copy.readBytes())
            gate.complete(Unit)
            lookTill({ "it kept: ${files.incoming.value[fileId]}" }) { !files.incoming.value.getValue(fileId).listen }
            assertArrayEquals(bytes, File(files.incoming.value.getValue(fileId).saved!!).readBytes())
        } finally {
            gate.complete(Unit)
        }
    }

    @Test
    fun `a Listen first copy put in Favourites, a playlist or a queue at any step of the look at its days stays, and one nobody holds goes`() = runTest {
        // Each read of the queues and then the lists: once before a row says its copy went, once before the file goes. The lists
        // are looked at once more as it goes.
        fun nth(n: Int, tap: () -> Unit): () -> Unit {
            var read = 0
            return { if (++read == n) tap() }
        }
        val moments = listOf<Pair<String, (FakePhone, () -> Unit) -> Unit>>(
            "before the lists are read" to { phone, tap -> nth(1, tap).let { heard -> phone.beforeQueues = { heard() } } },
            "after they are, before its row is written" to { phone, tap -> phone.listsLeft = nth(1, tap) },
            "after its row is written" to { phone, tap -> nth(2, tap).let { heard -> phone.beforeQueues = { heard() } } },
            "as its file is about to go" to { phone, tap -> phone.listsLeft = nth(2, tap) },
        )
        val holders = listOf<Pair<String, (FakePhone, SongRef) -> Unit>>(
            "Favourites" to { phone, card -> phone.playlists = PlaylistsState(favouriteSongs = listOf(card)) },
            "a playlist" to { phone, card -> phone.playlists = PlaylistsState(playlists = listOf(Playlist("p1", "Road trip", listOf(card), 1))) },
            "a kept queue" to { phone, card -> phone.queues = QueueBook(listOf(Queue("q1", QueueSource(SourceKind.HUDDLE, "q1", "Kit"), listOf(QueueItem(0, card)), 0)), saved = listOf("q1")) },
        )
        // Not covered by the app: the queues are read before the lists have their turn, so one played only then goes.
        val cases = moments.flatMap { moment -> holders.map { moment to it } }.filterNot { (moment, holder) -> moment == moments.last() && holder == holders.last() }
        val here = LinkedHashMap<String, Boolean>()
        val after = ArrayList<suspend () -> Unit>()
        for ((n, case) in cases.withIndex()) {
            val (moment, holder) = case
            val name = "${holder.first}, ${moment.first}"
            var now = 1_800_000_000_000L
            val huddle = FakeFiles { 1_900_000_000_000L }
            val receiver = Side("receiver-$n", huddle, listOf(juniper), clock = { now })
            val files = receiver.files(backgroundScope)
            files.start()
            val (fileId, _, copy) = listening(huddle, receiver, files, 150 + 2 * n, backgroundScope)
            val (other, _, otherCopy) = listening(huddle, receiver, files, 151 + 2 * n, backgroundScope)
            val bytes = copy.readBytes()
            files.resume()
            now += 8 * DAY_MS
            moment.second(receiver.phone) { holder.second(receiver.phone, SongRef("${SongFiles.SCHEME}://$fileId")) }
            files.resume()
            fun row() = files.incoming.value.getValue(fileId)
            here[name] = row().let { row -> row.stage == FileStage.SAVED && row.saved?.let(::File)?.takeIf { it.exists() }?.readBytes()?.contentEquals(bytes) == true }
            assertEquals("$name: the one nobody holds", FileStage.EXPIRED to false, files.incoming.value.getValue(other).stage to otherCopy.exists())
            after.add {
                if (holder == holders.last()) {
                    assertTrue(name, row().let { it.listen && !it.yes })
                    receiver.phone.queues = QueueBook()
                    files.resume()
                    assertEquals("$name, then in none", FileStage.EXPIRED to false, row().stage to copy.exists())
                } else {
                    lookTill({ "$name, kept: ${row()}" }) { !row().listen }
                    assertArrayEquals(name, bytes, File(row().saved!!).readBytes())
                    lookTill({ "$name, by its address: ${receiver.phone.playlists}" }) { receiver.phone.playlists!!.let { lists -> lists.favouriteSongs + lists.playlists.flatMap { it.songs } } == listOf(SongRef(row().saved!!)) }
                }
            }
        }
        assertEquals(here.mapValues { true }, here)
        after.forEach { it() }
    }

    @Test
    fun `a Listen first copy put in a list and taken out again as its file was about to go is kept`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val (fileId, _, copy) = listening(huddle, receiver, receiver.anew(backgroundScope), 180, backgroundScope)
        val bytes = copy.readBytes()
        now += 8 * DAY_MS
        receiver.friends.answered = false
        val files = receiver.anew(backgroundScope)
        files.start()
        var read = 0
        receiver.phone.listsLeft = { if (++read == 2) receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$fileId"))) }
        val asked = CompletableDeferred<Unit>()
        receiver.phone.listsChanged = {
            receiver.phone.playlists = PlaylistsState()
            asked.complete(Unit)
        }
        // Its days are looked at with the first answer that says the server's clock, no opening of KJB after it.
        receiver.friends.time.heard(now)
        lookTill({ "its file's turn" }) { asked.isCompleted }
        // A Keep of a song not here has its turn once that look is over, a second one once what the look asked for is.
        files.keep("none")
        // The copy looked for first: it goes only once the row names the library's.
        val there = copy.exists()
        assertEquals("here, to be kept or kept, and its file there", Triple(FileStage.SAVED, true, true), files.incoming.value.getValue(fileId).let { Triple(it.stage, it.yes || !it.listen, there || it.saved?.let(::File)?.exists() == true) })
        runCurrent()
        files.keep("none")
        assertFalse("kept at once, not at the next opening", files.incoming.value.getValue(fileId).listen)
        assertArrayEquals(bytes, File(files.incoming.value.getValue(fileId).saved!!).readBytes())
        assertEquals("not put back in the list", PlaylistsState(), receiver.phone.playlists)
    }

    @Test
    fun `a Listen first copy put in a list as its days ran out stays, KJB stopped before its file went and started a month on`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val before = receiver.anew(backgroundScope)
        before.start()
        val (fileId, _, copy) = listening(huddle, receiver, before, 181, backgroundScope)
        val bytes = copy.readBytes()
        now += 8 * DAY_MS
        var read = 0
        receiver.phone.beforeQueues = {
            if (++read == 2) throw IllegalStateException("stopped")
        }
        assertEquals("stopped", runCatching { before.resume() }.exceptionOrNull()?.message)
        receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$fileId")))
        assertEquals(FileStage.EXPIRED, before.incoming.value.getValue(fileId).stage)
        receiver.phone.beforeQueues = {}

        now += 30 * DAY_MS
        val files = receiver.anew(backgroundScope)
        // Its own look at the files to go is over with it.
        files.start()
        val there = copy.exists()
        assertEquals("here, to be kept or kept, and its file there", Triple(FileStage.SAVED, true, true), files.incoming.value[fileId]?.let { Triple(it.stage, it.yes || !it.listen, there || File(it.saved!!).exists()) })
        lookTill({ "it kept: ${files.incoming.value[fileId]}" }) { files.incoming.value[fileId]?.let { it.stage == FileStage.SAVED && !it.listen } == true }
        assertArrayEquals(bytes, File(files.incoming.value.getValue(fileId).saved!!).readBytes())
    }

    @Test
    fun `no other song is kept between a Listen first copy's row saying it went and its file going`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 182, backgroundScope)
        files.resume()
        now += 8 * DAY_MS
        val other = listening(huddle, receiver, files, 183, backgroundScope).first
        val seen = CopyOnWriteArrayList<Pair<FileStage, Boolean>>()
        receiver.phone.beforeSongs = { seen += files.incoming.value.getValue(fileId).stage to copy.exists() }
        var keeping: Job? = null
        receiver.phone.beforeQueues = {
            if (keeping == null) {
                keeping = backgroundScope.launch { files.keep(other) }
                lookTill({ "its Keep waiting for the look to be over" }) { files.incoming.value.getValue(other).yes }
            }
        }
        files.resume()
        keeping!!.join()
        assertEquals("as the other is kept", FileStage.EXPIRED to false, seen.first())
        assertFalse(files.incoming.value.getValue(other).listen)
    }

    @Test
    fun `KJB's screen closed as Listen first copies' days ran out, one nobody holds goes with its row, and one put in Favourites then is kept`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 195, backgroundScope)
        val (other, _, otherCopy) = listening(huddle, receiver, files, 196, backgroundScope)
        files.resume()
        now += 8 * DAY_MS
        val screen = Job(backgroundScope.coroutineContext.job)
        var read = 0
        receiver.phone.beforeQueues = {
            if (++read == 2) {
                receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$fileId")))
                screen.cancel()
            }
        }
        CoroutineScope(backgroundScope.coroutineContext + screen).launch { files.resume() }.join()
        assertEquals("nobody's", FileStage.EXPIRED to false, files.incoming.value.getValue(other).stage to otherCopy.exists())
        val row = files.incoming.value.getValue(fileId)
        assertEquals("in Favourites, to be kept or kept", Triple(FileStage.SAVED, true, true), Triple(row.stage, row.yes || !row.listen, copy.exists() || row.saved?.let(::File)?.exists() == true))
    }

    @Test
    fun `no Listen first copy goes while the queues or the lists cannot be read as its file is to go, after a new start too, and the next look that can read them does it`() = runTest {
        val after = LinkedHashMap<String, Any>()
        for ((n, unread) in listOf("queues", "lists").withIndex()) {
            var now = 1_800_000_000_000L
            val huddle = FakeFiles { 1_900_000_000_000L }
            val receiver = Side("receiver-$n", huddle, listOf(juniper), clock = { now })
            var files = receiver.anew(backgroundScope)
            val (fileId, _, copy) = listening(huddle, receiver, files, 197 + 2 * n, backgroundScope)
            val (other, _, otherCopy) = listening(huddle, receiver, files, 198 + 2 * n, backgroundScope)
            fun here() = listOf(fileId to copy, other to otherCopy).map { (id, file) -> file.exists().let { there -> files.incoming.value.getValue(id).let { it.stage to (there || it.saved?.let(::File)?.exists() == true) } } }
            files.resume()
            now += 8 * DAY_MS
            var read = 0
            receiver.phone.beforeQueues = {
                if (++read >= 2) {
                    if (unread == "queues") receiver.phone.queues = null else receiver.phone.playlists = null
                }
            }
            // The lists can be read again by their turn, the first song in them.
            if (unread == "lists") receiver.phone.listsLeft = { receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$fileId"))) }
            files.resume()
            after["$unread not read"] = here()
            files = receiver.anew(backgroundScope)
            files.start()
            after["$unread not read, a new start"] = here()
            receiver.phone.beforeQueues = {}
            receiver.phone.listsLeft = {}
            if (unread == "queues") receiver.phone.queues = queueOf(fileId)
            files.resume()
            after["$unread read"] = here()
        }
        val waiting = listOf(FileStage.EXPIRED to true, FileStage.EXPIRED to true)
        val done = listOf(FileStage.SAVED to true, FileStage.EXPIRED to false)
        assertEquals(
            "each look",
            mapOf<String, Any>(
                "queues not read" to waiting, "queues not read, a new start" to waiting, "queues read" to done,
                "lists not read" to waiting, "lists not read, a new start" to waiting, "lists read" to done,
            ),
            after,
        )
    }

    @Test
    fun `a Listen first copy in a list as its days ran out, out of it before its file's turn, is kept, a change of the lists refused or not, and none goes while it is refused`() = runTest {
        val after = LinkedHashMap<String, Any>()
        for ((n, refused) in listOf(false, true).withIndex()) {
            var now = 1_800_000_000_000L
            val huddle = FakeFiles { 1_900_000_000_000L }
            val receiver = Side("receiver-$n", huddle, listOf(juniper), clock = { now })
            val files = receiver.files(backgroundScope)
            val (fileId, _, _) = listening(huddle, receiver, files, 184 + 2 * n, backgroundScope)
            val (other, _, otherCopy) = listening(huddle, receiver, files, 185 + 2 * n, backgroundScope)
            files.resume()
            now += 8 * DAY_MS
            var queuesRead = 0
            receiver.phone.beforeQueues = { if (++queuesRead == 2) receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$fileId"))) }
            var listsRead = 0
            receiver.phone.listsLeft = { if (++listsRead == 2) receiver.phone.playlists = PlaylistsState() }
            receiver.phone.listsRefused = refused
            files.resume()
            after["refused $refused, in the list"] = files.incoming.value.getValue(fileId).let { it.stage to (it.yes || !it.listen) }
            after["refused $refused, in none, its file there"] = files.incoming.value.getValue(other).stage to otherCopy.exists()
            receiver.phone.listsRefused = false
            files.resume()
            after["refused $refused, in none, its file there at the next look"] = files.incoming.value.getValue(other).stage to otherCopy.exists()
        }
        assertEquals(
            "each look",
            mapOf<String, Any>(
                "refused false, in the list" to (FileStage.SAVED to true),
                "refused false, in none, its file there" to (FileStage.EXPIRED to false),
                "refused false, in none, its file there at the next look" to (FileStage.EXPIRED to false),
                "refused true, in the list" to (FileStage.SAVED to true),
                "refused true, in none, its file there" to (FileStage.EXPIRED to true),
                "refused true, in none, its file there at the next look" to (FileStage.EXPIRED to false),
            ),
            after,
        )
    }

    @Test
    fun `a Listen first copy stays while KJB cannot write down that its days are over, and one put in a queue as it could not is here again once it can`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 188, backgroundScope)
        fun here() = files.incoming.value.getValue(fileId).stage to copy.exists()
        files.resume()
        now += 8 * DAY_MS
        receiver.full(true)
        files.resume()
        assertEquals("nothing written", FileStage.SAVED to true, here())
        receiver.full(false)
        var read = 0
        receiver.phone.beforeQueues = {
            if (++read == 2) {
                receiver.phone.queues = queueOf(fileId)
                receiver.full(true)
            }
        }
        files.resume()
        assertEquals("its row written, not that it is here again", FileStage.EXPIRED to true, here())
        receiver.full(false)
        files.resume()
        assertEquals("here again", FileStage.SAVED to true, here())
    }

    @Test
    fun `a Listen first copy put in a queue as its days ran out is here again with its lyrics, and the book keeps none of one that went`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 189, backgroundScope, lyrics)
        val (other, _, otherCopy) = listening(huddle, receiver, files, 190, backgroundScope, lyrics)
        val came = files.incoming.value.getValue(fileId).lyrics
        assertNotNull(came)
        files.resume()
        now += 8 * DAY_MS
        var read = 0
        receiver.phone.beforeQueues = { if (++read == 2) receiver.phone.queues = queueOf(fileId) }
        files.resume()
        assertEquals("here with its lyrics, gone with none", listOf(FileStage.SAVED to came, FileStage.EXPIRED to null), listOf(fileId, other).map { id -> files.incoming.value.getValue(id).let { it.stage to it.lyrics } })
        assertEquals("their files, the lyrics beside them", listOf(true, true, false, false), listOf(copy, otherCopy).flatMap { listOf(it, File(LrcFormat.sidecarPath(it.path)!!)) }.map(File::exists))
    }

    @Test
    fun `a Listen first copy put in a queue as its days ran out, its file not found at that look, is here again at the next`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 191, backgroundScope)
        files.resume()
        now += 8 * DAY_MS
        var read = 0
        receiver.phone.beforeQueues = {
            if (++read == 2) {
                receiver.phone.queues = queueOf(fileId)
                receiver.phone.onDisk = { it != copy && it.isFile }
            }
        }
        files.resume()
        assertEquals("not found", FileStage.EXPIRED to true, files.incoming.value.getValue(fileId).stage to copy.exists())
        receiver.phone.onDisk = File::isFile
        files.resume()
        assertEquals("found", FileStage.SAVED to true, files.incoming.value.getValue(fileId).stage to copy.exists())
    }

    @Test
    fun `while a queue has a kept song by its card KJB asks for no change of the lists as it comes back, and the copy goes once none has it`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 192, backgroundScope)
        receiver.phone.queues = queueOf(fileId)
        assertEquals(KeepAnswer.SAVED, files.keep(fileId))
        val asked = receiver.phone.listWrites
        files.resume()
        files.resume()
        assertEquals("no change of the lists, its copy there", asked to true, receiver.phone.listWrites to copy.exists())
        receiver.phone.queues = QueueBook()
        files.resume()
        assertFalse(copy.exists())
    }

    @Test
    fun `a Listen first copy goes within the turn of the app's own store of the lists, and one added to a playlist there as its days ran out is kept`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val store = PlaylistsRepository(playlistsStore(File(receiver.root, "playlists.json"), receiver.root, backgroundScope, clock = { now }) {}, clock = { now }, newId = { "p1" }) {}
        receiver.phone.store = store
        val files = receiver.files(backgroundScope)
        files.start()
        val fileId = listening(huddle, receiver, files, 193, backgroundScope).first
        val (other, _, otherCopy) = listening(huddle, receiver, files, 194, backgroundScope)
        assertNotNull(store.create("Road trip"))
        files.resume()
        now += 8 * DAY_MS
        var read = 0
        receiver.phone.beforeQueues = { if (++read == 2) assertTrue(store.add("p1", listOf(SongRef("${SongFiles.SCHEME}://$fileId")))) }
        val there = CopyOnWriteArrayList<Boolean>()
        receiver.phone.inTurn = { there += otherCopy.exists() }
        files.resume()
        assertEquals("the file as the lists' turn ends", false, there.first())
        assertEquals(FileStage.EXPIRED, files.incoming.value.getValue(other).stage)
        val row = files.incoming.value.getValue(fileId)
        assertEquals("here, to be kept or kept", FileStage.SAVED to true, row.stage to (row.yes || !row.listen))
        lookTill({ "the playlist: $row" }) { store.state.first().playlists.single().songs == listOfNotNull(files.incoming.value.getValue(fileId).takeUnless { it.listen }?.saved?.let(::SongRef)) }
    }

    /** A kept queue of [fileId]'s song by its card. */
    private fun queueOf(fileId: String) = QueueBook(listOf(Queue("q1", QueueSource(SourceKind.HUDDLE, "q1", "Kit"), listOf(QueueItem(0, SongRef("${SongFiles.SCHEME}://$fileId"))), 0)), saved = listOf("q1"))

    @Test
    fun `a Listen first copy put in a list that could not be saved is to be kept for good, taken out of the list or not, and is saved at a later opening`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.anew(backgroundScope)
        files.start()
        val (fileId, _, copy) = listening(huddle, receiver, files, 91, backgroundScope)
        receiver.phone.access = false
        receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$fileId")))
        lookTill({ "its mark" }) { files.incoming.value.getValue(fileId).yes }
        receiver.phone.playlists = PlaylistsState()
        for ((day, stopped) in listOf(8 to "no access", 30 to "a full disk")) {
            now += day * DAY_MS
            receiver.phone.access = stopped != "no access"
            receiver.phone.saveFails = stopped == "a full disk"
            files.resume()
            assertEquals(stopped, FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
            assertTrue(stopped, copy.exists())
        }
        receiver.phone.saveFails = false
        val next = receiver.anew(backgroundScope)
        next.start()
        assertFalse(next.incoming.value.getValue(fileId).listen)
        assertEquals(listOf(next.incoming.value.getValue(fileId).saved), receiver.phone.saves.toList())
        assertEquals("not put back in the list it was taken out of", PlaylistsState(), receiver.phone.playlists)
    }

    @Test
    fun `a Listen first copy put in a list and taken out again while its days are being counted out stays, and is kept`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.start()
        val (fileId, _, copy) = listening(huddle, receiver, files, 99, backgroundScope)
        val bytes = copy.readBytes()
        now += 8 * DAY_MS
        receiver.phone.saveFails = true
        receiver.phone.beforeQueues = {
            receiver.phone.beforeQueues = {}
            receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$fileId")))
            lookTill({ "its mark" }) { files.incoming.value.getValue(fileId).yes }
            receiver.phone.playlists = PlaylistsState()
        }
        files.resume()
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
        assertTrue(copy.exists())
        receiver.phone.saveFails = false
        files.resume()
        assertArrayEquals(bytes, File(files.incoming.value.getValue(fileId).saved!!).readBytes())
        assertFalse(files.incoming.value.getValue(fileId).listen)
    }

    @Test
    fun `a Listen first copy put in a list and taken out again while KJB's start still saves another is kept, and here after its days`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val run = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext.job))
        val before = receiver.files(run)
        before.start()
        val first = listening(huddle, receiver, before, 101, backgroundScope).first
        val (second, _, copy) = listening(huddle, receiver, before, 102, backgroundScope)
        val bytes = copy.readBytes()
        // The first is to be kept, but not saved yet as KJB stops.
        receiver.phone.access = false
        receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$first")))
        lookTill({ "the first's mark" }) { before.incoming.value.getValue(first).yes }
        receiver.phone.playlists = PlaylistsState()
        run.coroutineContext.job.cancelAndJoin()

        receiver.phone.access = true
        val saving = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        receiver.phone.onSave = {
            saving.complete(Unit)
            gate.await()
        }
        val next = receiver.files(backgroundScope)
        try {
            val starting = backgroundScope.launch { next.start() }
            saving.await()
            assertTrue("the start still saves the first", starting.isActive && next.incoming.value.getValue(first).listen)
            receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$second")))
            val marked = withContext(Dispatchers.IO) {
                withTimeoutOrNull(40_000) { while (!next.incoming.value.getValue(second).yes) delay(20) } != null
            }
            receiver.phone.playlists = PlaylistsState()
            gate.complete(Unit)
            starting.join()
            now += 8 * DAY_MS
            next.resume()
            val row = next.incoming.value.getValue(second)
            assertEquals("marked, then after its days: its stage, and its audio", Triple(true, FileStage.SAVED, true), Triple(marked, row.stage, row.saved?.let { File(it).readBytes().contentEquals(bytes) }))
            assertFalse(row.listen)
        } finally {
            gate.complete(Unit)
        }
    }

    @Test
    fun `a Listen first copy put in a list is kept though KJB's start could not write its book`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val before = receiver.files(backgroundScope)
        val fileId = listening(huddle, receiver, before, 115, backgroundScope).first
        // One over 30 days old: the start has something to write.
        before.putIncoming(before.saved()!!.let { rows -> rows + rows.single().copy(fileId = "old", stage = FileStage.FAILED, saved = null, listen = false, at = -40 * DAY_MS) })

        val files = receiver.files(backgroundScope)
        receiver.full(true)
        files.start()
        assertTrue("the start's write failed", "old" in files.incoming.value)
        receiver.full(false)
        receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$fileId")))
        lookTill({ "the list: ${receiver.phone.playlists}" }) { receiver.phone.playlists!!.favouriteSongs.none { it.path.startsWith(SongFiles.SCHEME) } }
        assertFalse(files.incoming.value.getValue(fileId).listen)
    }

    @Test
    fun `a Camp's song here on Listen first is kept where the Camp's songs are, and stays as it is where they are not`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.start()
        val (left, kept) = listOf(116, 117).map { listening(huddle, receiver, files, it, backgroundScope) }
        files.fetch(left.second.file!!.copy(campId = "c1", token = "t-camp"), CampFetch.TEMPORARY)
        files.fetch(kept.second.file!!.copy(campId = "c1", token = "t-camp"), CampFetch.KEEP)
        lookTill({ "the Camp's song: ${files.incoming.value[kept.first]}" }) { !files.incoming.value.getValue(kept.first).listen }
        assertEquals(listOf(files.incoming.value.getValue(kept.first).saved), receiver.phone.saves.toList())
        assertEquals("the other: on Listen first, to be kept", true to false, files.incoming.value.getValue(left.first).let { it.listen to it.yes })
    }

    @Test
    fun `a Camp hears that a friend's copy here is to be kept, marked by it or before, and not of one on its way, marked once, with nothing written then`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        receiver.phone.access = false
        val files = receiver.files(backgroundScope)
        files.start()
        val (fileId, card, copy) = listening(huddle, receiver, files, 136, backgroundScope)
        val book = File(receiver.root, "huddle-files.json")
        assertTrue(book.setLastModified(1_000))
        assertEquals("of another song", false, files.keepHere("test:other"))
        assertEquals("not written", 1_000, book.lastModified())
        assertEquals("marked now", true, files.keepHere(card.file!!.hash))
        assertEquals("marked before", true, files.keepHere(card.file!!.hash))
        assertTrue(files.incoming.value.getValue(fileId).yes)
        assertTrue(copy.delete())
        assertEquals("marked before, its file gone", false, files.keepHere(card.file!!.hash))
        val gone = listening(huddle, receiver, files, 137, backgroundScope)
        assertTrue(gone.third.delete())
        assertEquals("its file gone", false, files.keepHere(gone.second.file!!.hash))
        val (coming, comingCard) = sent(huddle, Random(139).nextBytes(10_000), backgroundScope)
        files.received(juniper, Message.Share("m-$coming", 2_000, comingCard))
        assertEquals("on its way", false, files.keepHere(comingCard.file!!.hash))
        assertTrue("marked", files.incoming.value.getValue(coming).yes)
        assertTrue(book.setLastModified(1_000))
        repeat(3) { assertEquals("still on its way", false, files.keepHere(comingCard.file!!.hash)) }
        assertEquals("written once", 1_000, book.lastModified())
        assertEquals(FileStep.DONE, files.receive(coming))
        assertEquals("here", true, files.keepHere(comingCard.file!!.hash))
    }

    @Test
    fun `a friend's copy marked to be kept that never came is none to a Camp later, and the one sent again is marked`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { now }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        receiver.phone.access = false
        val before = receiver.files(backgroundScope)
        val (first, card) = sent(huddle, Random(138).nextBytes(10_000), backgroundScope)
        before.received(juniper, Message.Share("m-$first", 2_000, card))
        val hash = card.file!!.hash
        assertEquals("on its way", false, before.keepHere(hash))
        now = card.file!!.expiresAt + 1
        val files = receiver.anew(backgroundScope)
        files.start()
        assertEquals("never came", FileStage.EXPIRED to true, files.incoming.value.getValue(first).let { it.stage to it.yes })
        assertEquals("none", false, files.keepHere(hash))
        val again = listening(huddle, receiver, files, 138, backgroundScope)
        assertEquals("the same song", hash, again.second.file!!.hash)
        assertEquals("sent again", true, files.keepHere(hash))
        assertTrue(files.incoming.value.getValue(again.first).yes)
    }

    /** This phone's book as it is written has its one song to be kept. */
    private fun Side.marked(): Boolean = "\"yes\":true" in File(root, "huddle-files.json").readText()

    /** The one song of this phone's written book: its stage, whether on Listen first, its audio where the book has it, and the songs in the library's folder. */
    private suspend fun Side.landed(scope: CoroutineScope): List<Any?> = files(scope).saved()!!.singleOrNull().let { row -> listOf(row?.stage, row?.listen, row?.saved?.startsWith("$root/saved/"), row?.saved?.let { File(it).length().toInt() }, File(root, "saved").list().orEmpty().size) }

    @Test
    fun `a friend's song on its way on Listen first is kept where a Camp keeps its songs, its days over or not`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val files = receiver.files(backgroundScope)
        files.start()
        val (fileId, card) = sent(huddle, Random(118).nextBytes(10_000), backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStage.WAITING to true, files.incoming.value.getValue(fileId).let { it.stage to it.listen })
        files.fetch(card.file!!.copy(campId = "c1", token = "t-camp"), CampFetch.KEEP)
        lookTill({ "the song: ${files.incoming.value[fileId]}" }) { files.incoming.value.getValue(fileId).stage == FileStage.SAVED }
        now += 8 * DAY_MS
        assertEquals("the server's clock, past its days", now, receiver.friends.time.now())
        files.resume()
        assertEquals("in the library, once", listOf(FileStage.SAVED, false, true, 10_000, 1), receiver.landed(backgroundScope))
    }

    @Test
    fun `a friend's song a Camp keeps is kept though KJB closes while it is on its way, and is opened again without the Camp`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        receiver.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
        val run = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext.job))
        val before = receiver.anew(run)
        before.start()
        val (fileId, card) = sent(huddle, Random(119).nextBytes(10_000), backgroundScope)
        before.received(juniper, Message.Share("m1", 2_000, card))
        val coming = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        huddle.holdGet = {
            coming.complete(Unit)
            gate.await()
        }
        try {
            // Its own download under way first.
            run.launch { before.receive(fileId, null) }
            coming.await()
            before.fetch(card.file!!.copy(campId = "c1", token = "t-camp"), CampFetch.KEEP)
            lookTill({ "the song marked to be kept" }) { receiver.marked() }
            val next = receiver.anew(backgroundScope)
            huddle.holdGet = {}
            next.start()
            assertEquals("on its way still", FileStage.WAITING to true, next.incoming.value.getValue(fileId).let { row -> (if (row.stage == FileStage.RECEIVING) FileStage.WAITING else row.stage) to row.listen })
            assertEquals(FileStep.DONE, next.receive(fileId))
            assertEquals("in the library as it arrives, once", listOf(FileStage.SAVED, false, true, 10_000, 1), receiver.landed(backgroundScope))
            now += 8 * DAY_MS
            assertEquals("the server's clock, past its days", now, receiver.friends.time.now())
            next.resume()
            assertEquals("still there", listOf(FileStage.SAVED, false, true, 10_000, 1), receiver.landed(backgroundScope))
        } finally {
            gate.complete(Unit)
        }
    }

    @Test
    fun `A friend's song here on Listen first before a Camp plays it is kept by a member who keeps the Camp's songs, and as it was by one who does not, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        try {
            for (keeps in listOf(true, false)) {
                var now = 1_000L
                val two = TwoCamps("keeps-$keeps", this, huddles(logs), { now }, keeps).also(rooms::add)
                two.member.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
                val fileId = two.friendsCard()
                assertEquals(FileStep.DONE, two.files.receive(fileId))
                two.joined()
                two.till("listening") { two.camp.view.value.phase == CampPhase.LISTENING && two.hash in two.camp.view.value.lookedUp }
                if (keeps) two.till("kept") { !two.files.incoming.value.getValue(fileId).listen }
                var looks = 0
                two.till("more looks", stepMs = 250) { ++looks > 20 }
                assertEquals("$keeps: no card for the Camp", 1, two.host.friends.cards.size)
                assertEquals("$keeps: marked", keeps, two.member.marked())
                now += 8 * DAY_MS
                two.files.resume()
                val row = two.files.incoming.value.getValue(fileId)
                assertEquals("$keeps: past its days", if (keeps) FileStage.SAVED to false else FileStage.EXPIRED to true, row.stage to row.listen)
                if (keeps) assertEquals("in the library, once", listOf(FileStage.SAVED, false, true, 200_000, 1), two.member.landed(backgroundScope))
            }
        } finally {
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A friend's song on Listen first is kept by a member who keeps the Camp's songs though its host sends none, and as it was where they are not kept, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        try {
            val off = CampSettings(autoSend = false)
            // The host's rules as the Camp starts, this member's setting, and whether its host stops sending after a tapped Keep.
            for ((case, rules, keeps, stops) in listOf(
                Sendless("none sent", off, keeps = true, stops = false),
                Sendless("none sent any more", CampSettings(), keeps = false, stops = true),
                Sendless("Not kept", off, keeps = false, stops = false),
                Sendless("a host whose songs are not kept", off.copy(membersKeep = false), keeps = true, stops = false),
            )) {
                var now = 1_000L
                val two = TwoCamps(case, this, huddles(logs), { now }, keeps, rules).also(rooms::add)
                two.member.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
                val song = if (stops) two.host.song(Random(127).nextBytes(200_000), at = "Music/Paper Lantern.mp3").also { two.host.phone.library += it } else two.song
                val fileId = two.friendsCard(song)
                val hash = two.files.incoming.value.getValue(fileId).file.hash
                assertEquals(FileStep.DONE, two.files.receive(fileId))
                two.joined()
                two.till("$case: listening") { two.camp.view.value.phase == CampPhase.LISTENING }
                if (stops) {
                    two.camp.keep(true)
                    two.hostCamp.changeRules(off)
                    two.till("$case: heard") { two.camp.view.value.state?.autoSend == false }
                    assertTrue(two.hostCamp.add(listOf(song.ref)))
                }
                two.till("$case: looked for") { hash in two.camp.view.value.lookedUp }
                var looks = 0
                two.till("$case: more looks", stepMs = 250) { ++looks > 20 }
                val kept = keeps && rules.membersKeep || stops
                assertEquals("$case: marked", kept, two.member.marked())
                if (kept) two.till("$case: kept") { !two.files.incoming.value.getValue(fileId).listen }
                now += 8 * DAY_MS
                two.files.resume()
                val row = two.files.incoming.value.getValue(fileId)
                assertEquals("$case: past its days", if (kept) FileStage.SAVED to false else FileStage.EXPIRED to true, row.stage to row.listen)
                if (kept) assertEquals("$case: in the library, once", listOf(FileStage.SAVED, false, true, 200_000, 1), two.member.landed(backgroundScope))
            }
        } finally {
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    private data class Sendless(val case: String, val rules: CampSettings, val keeps: Boolean, val stops: Boolean)

    @Test
    fun `A friend's song sent while a Camp that sends none plays it is kept by a member who keeps the Camp's songs, and once a Not kept turns to Keep, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        try {
            for (keeps in listOf(true, false)) {
                var now = 1_000L
                val two = TwoCamps("sent-$keeps", this, huddles(logs), { now }, keeps, CampSettings(autoSend = false)).also(rooms::add)
                two.member.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
                two.joined()
                two.till("$keeps: looked for") { two.camp.view.value.let { it.phase == CampPhase.LISTENING && two.hash in it.lookedUp } }
                var looks = 0
                two.till("$keeps: more looks", stepMs = 250) { ++looks > 20 }
                val fileId = two.friendsCard()
                assertEquals(FileStep.DONE, two.files.receive(fileId))
                if (!keeps) {
                    looks = 0
                    two.till("more looks", stepMs = 250) { ++looks > 20 }
                    assertEquals("Not kept: to be kept", false, two.member.marked())
                    assertTrue(two.files.incoming.value.getValue(fileId).listen)
                    two.camp.keep(true)
                }
                two.till("$keeps: kept", stepMs = 250) { !two.files.incoming.value.getValue(fileId).listen }
                now += 8 * DAY_MS
                two.files.resume()
                assertEquals("$keeps: in the library, once", listOf(FileStage.SAVED, false, true, 200_000, 1), two.member.landed(backgroundScope))
            }
        } finally {
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A friend's song on its way as a Camp plays it is kept though the host stops sending before its own went, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        val go = CompletableDeferred<Unit>()
        try {
            var now = 1_000L
            val two = TwoCamps("stops", this, huddles(logs), { now }).also(rooms::add)
            two.member.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
            val fileId = two.friendsCard()
            val coming = CompletableDeferred<Unit>()
            two.server.holdGet = {
                coming.complete(Unit)
                go.await()
            }
            backgroundScope.launch { two.files.receive(fileId, null) }
            coming.await()
            two.joined()
            // The Camp's own card never comes to Wren.
            two.till("asked for") { two.host.friends.cards.size > 1 }
            two.hostCamp.changeRules(CampSettings(autoSend = false))
            two.till("sending off") { two.camp.view.value.state?.autoSend == false }
            assertEquals("on its way, to be kept", listOf(true, true, true), two.files.incoming.value.getValue(fileId).let { listOf(it.listen, it.stage != FileStage.SAVED, it.yes) })
            go.complete(Unit)
            two.till("here") { two.files.incoming.value.getValue(fileId).stage == FileStage.SAVED }
            two.till("kept", stepMs = 250) { !two.files.incoming.value.getValue(fileId).listen }
            now += 8 * DAY_MS
            two.files.resume()
            assertEquals("in the library, once", listOf(FileStage.SAVED, false, true, 200_000, 1), two.member.landed(backgroundScope))
        } finally {
            go.complete(Unit)
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A friend's song a Camp marked to be kept stays unmarked once the question about another version took the mark off, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        try {
            for (rules in listOf(CampSettings(autoSend = false), CampSettings())) {
                val two = TwoCamps("question-${rules.autoSend}", this, huddles(logs), rules = rules).also(rooms::add)
                val phone = two.member.phone
                phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
                // Marked, and not saved yet.
                phone.access = false
                val fileId = two.friendsCard()
                assertEquals(FileStep.DONE, two.files.receive(fileId))
                two.joined()
                two.till("${rules.autoSend}: marked", stepMs = 250) { two.member.marked() }
                two.looked()
                phone.library += two.member.song(Random(133).nextBytes(10_000), at = "Music/Rips/Paper Lantern.mp3").copy(durationMs = DAY_MS)
                phone.access = true
                assertEquals("${rules.autoSend}: the question", KeepAnswer.OTHER_COPY, two.files.keep(fileId))
                assertTrue("${rules.autoSend}: No thanks", two.files.decline(fileId))
                two.looked()
                assertEquals("${rules.autoSend}: marked again", false, two.member.marked())
                assertEquals("${rules.autoSend}: saved", emptyList<String>(), phone.saves.toList())
                assertTrue(two.files.incoming.value.getValue(fileId).listen)
            }
        } finally {
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A friend's song marked by the Camp's own card or by a look is marked by neither again once the question about another version took the mark off, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        try {
            for (cardFirst in listOf(true, false)) {
                val two = TwoCamps("card-$cardFirst", this, huddles(logs)).also(rooms::add)
                val phone = two.member.phone
                phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
                // Marked, and not saved yet.
                phone.access = false
                val refused = CompletableDeferred<Unit>()
                phone.onCanSave = { refused.complete(Unit) }
                val fileId = two.friendsCard()
                assertEquals(FileStep.DONE, two.files.receive(fileId))
                two.libraryRead = !cardFirst
                val campId = two.joined()
                two.till("$cardFirst: listening") { two.camp.view.value.let { it.phase == CampPhase.LISTENING && it.state?.hash == two.hash } }
                if (cardFirst) two.campsCard(campId)
                two.till("$cardFirst: marked") { two.member.marked() }
                assertEquals("$cardFirst: looked for", !cardFirst, two.hash in two.camp.view.value.lookedUp)
                // KJB's own Keep after the mark, over before there is access: later it would save the song first.
                two.till("$cardFirst: refused") { refused.isCompleted }
                if (!cardFirst) two.looked()
                phone.library += two.member.song(Random(133).nextBytes(10_000), at = "Music/Rips/Paper Lantern.mp3").copy(durationMs = DAY_MS)
                phone.access = true
                assertEquals("$cardFirst: the question", KeepAnswer.OTHER_COPY, two.files.keep(fileId))
                assertEquals("$cardFirst: the mark off", false, two.member.marked())
                two.libraryRead = true
                if (!cardFirst) two.campsCard(campId)
                two.till("$cardFirst: looked for") { two.hash in two.camp.view.value.lookedUp }
                two.looked()
                val row = two.files.incoming.value.getValue(fileId)
                assertEquals("$cardFirst: marked again", Triple(FileStage.SAVED, true, false), Triple(row.stage, row.listen, row.yes))
                assertEquals("$cardFirst: saved", emptyList<String>(), phone.saves.toList())
            }
        } finally {
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A friend's song marked on its way that fails or is let go by the server is kept once sent again in the same stay, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        try {
            for (ends in listOf(FileStage.FAILED, FileStage.EXPIRED)) {
                var now = 1_000L
                val two = TwoCamps("again-$ends", this, huddles(logs), { now }, rules = CampSettings(autoSend = false)).also(rooms::add)
                two.member.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
                two.joined()
                val first = two.friendsCard()
                two.till("$ends: marked on its way", stepMs = 250) { two.files.incoming.value.getValue(first).let { it.yes && it.stage != FileStage.SAVED } }
                two.looked()
                if (ends == FileStage.FAILED) two.server.tamper = { _, part -> part.copyOf(part.size - 20) } else two.server.expire()
                assertEquals(FileStep.FAILED, two.files.receive(first))
                assertEquals("it never came", ends, two.files.incoming.value.getValue(first).stage)
                two.server.tamper = { _, part -> part }
                val (again, card) = sent(two.server, Random(142).nextBytes(200_000), backgroundScope)
                assertEquals(two.hash, card.file!!.hash)
                two.hand(card)
                two.till("$ends: sent again") { again in two.files.incoming.value }
                assertEquals(FileStep.DONE, two.files.receive(again))
                two.till("$ends: kept", stepMs = 250) { !two.files.incoming.value.getValue(again).listen }
                now += 8 * DAY_MS
                two.files.resume()
                assertEquals("$ends: in the library, once", listOf(FileStage.SAVED, false, true, 200_000, 1), two.member.landed(backgroundScope))
            }
        } finally {
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A friend's song that comes after a member who keeps the Camp's songs took the Camp over is kept, and stays as it was where they are not kept, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        try {
            for (keeps in listOf(true, false)) {
                var now = 1_000L
                val two = TwoCamps("over-$keeps", this, huddles(logs), { now }, keeps, CampSettings(autoSend = false)).also(rooms::add)
                two.member.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
                two.joined()
                two.till("$keeps: looked for") { two.camp.view.value.let { it.phase == CampPhase.LISTENING && two.hash in it.lookedUp } }
                assertTrue(two.hostCamp.leave(handTo = two.wrenThere.id))
                two.till("$keeps: hosts") { two.camp.view.value.phase == CampPhase.HOSTING }
                val fileId = two.friendsCard()
                assertEquals(FileStep.DONE, two.files.receive(fileId))
                if (keeps) two.till("kept", stepMs = 250) { !two.files.incoming.value.getValue(fileId).listen } else two.looked()
                assertEquals("$keeps: still its host", CampPhase.HOSTING, two.camp.view.value.phase)
                assertEquals("$keeps: on Listen first", !keeps, two.files.incoming.value.getValue(fileId).listen)
                now += 8 * DAY_MS
                two.files.resume()
                assertEquals("$keeps: past its days", if (keeps) FileStage.SAVED else FileStage.EXPIRED, two.files.incoming.value.getValue(fileId).stage)
            }
        } finally {
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A friend's song that comes while the Camp's own copy never arrives is kept by a member who keeps the Camp's songs, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        try {
            val two = TwoCamps("never", this, huddles(logs)).also(rooms::add)
            two.member.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
            val campId = two.joined()
            two.till("listening") { two.camp.view.value.let { it.phase == CampPhase.LISTENING && two.hash in it.lookedUp } }
            val camps = two.campsCard(campId)
            // The same song from another library, a file of its own.
            val (fileId, card) = sent(two.server, Random(142).nextBytes(200_000), backgroundScope)
            assertEquals(two.hash, card.file!!.hash)
            two.hand(card)
            two.till("the friend's card") { fileId in two.files.incoming.value }
            assertEquals(FileStep.DONE, two.files.receive(fileId))
            two.till("kept", stepMs = 250) { !two.files.incoming.value.getValue(fileId).listen }
            assertTrue("the Camp's own never came", two.files.incoming.value[camps]?.stage != FileStage.SAVED)
        } finally {
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A song a member adds that the host has only on Listen first, here or on its way, is kept by the host, and one its library has marks nothing, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        val gate = CompletableDeferred<Unit>()
        try {
            for (case in listOf("here", "on its way", "in its library")) {
                var now = 1_000L
                val two = TwoCamps(case, this, huddles(logs), { now }, rules = CampSettings(membersAdd = true)).also(rooms::add)
                val go = CompletableDeferred<Unit>(gate)
                val bytes = Random(128).nextBytes(200_000)
                val song = two.member.song(bytes, at = "Music/Paper Lantern.mp3").also { two.member.phone.library += it }
                two.host.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
                // Wren's song to Juniper as a friend, before any Camp.
                assertEquals(SendAnswer.SENT, two.files.send(song, listOf(juniper.id)))
                val fileId = two.server.files.keys.single()
                assertEquals(FileStep.DONE, two.files.upload(fileId))
                assertNotNull(two.wrenPhone.send(two.wrenPhone.state.first().friends.single().id, two.member.friends.cards.single().second))
                advanceTimeBy(Huddle.UNDO_MS + 1)
                two.till("$case: the friend's card") { fileId in two.hostFiles.incoming.value }
                if (case == "on its way") {
                    val coming = CompletableDeferred<Unit>()
                    two.server.holdGet = {
                        coming.complete(Unit)
                        go.await()
                    }
                    backgroundScope.launch { two.hostFiles.receive(fileId, null) }
                    coming.await()
                } else {
                    assertEquals(FileStep.DONE, two.hostFiles.receive(fileId))
                }
                if (case == "in its library") two.host.phone.library += two.host.song(bytes, at = "Music/Rips/Paper Lantern.mp3")
                val hash = two.hostFiles.incoming.value.getValue(fileId).file.hash

                two.joined()
                two.till("$case: listening") { two.camp.view.value.phase == CampPhase.LISTENING }
                assertTrue(two.camp.add(listOf(song.ref)))
                if (case == "in its library") {
                    two.till("$case: in the Camp") { two.hostCamp.view.value.state?.next.orEmpty().any { it.hash == hash } }
                    var looks = 0
                    two.till("$case: more looks", stepMs = 250) { ++looks > 20 }
                    assertEquals("$case: marked", false, two.host.marked())
                } else {
                    two.till("$case: the song marked to be kept, or kept") { two.host.marked() || !two.hostFiles.incoming.value.getValue(fileId).listen }
                    go.complete(Unit)
                    two.till("$case: kept") { two.hostFiles.incoming.value.getValue(fileId).let { it.stage == FileStage.SAVED && !it.listen } }
                }
                now += 8 * DAY_MS
                two.hostFiles.resume()
                assertEquals("$case: past its days", if (case == "in its library") FileStage.EXPIRED to true else FileStage.SAVED to false, two.hostFiles.incoming.value.getValue(fileId).let { it.stage to it.listen })
                if (case != "in its library") assertEquals("$case: in the library, once", listOf(FileStage.SAVED, false, true, 200_000, 1), two.host.landed(backgroundScope))
            }
        } finally {
            gate.complete(Unit)
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A friend's song on its way as a Camp that keeps its songs ends, or is left, lands in the library once, end to end`() = runTest(timeout = END_TO_END_MAX) {
        val logs = ArrayList<JdbcHuddleLog>()
        val rooms = ArrayList<TwoCamps>()
        val gate = CompletableDeferred<Unit>()
        val ends = ArrayList<List<Any?>>()
        try {
            for (left in listOf(false, true)) {
                var now = 1_000L
                val two = TwoCamps("left-$left", this, huddles(logs), { now }).also(rooms::add)
                val go = CompletableDeferred<Unit>(gate)
                two.member.phone.receivedSongs = ReceivedSongs.LISTEN_FIRST
                val fileId = two.friendsCard()
                val coming = CompletableDeferred<Unit>()
                two.server.holdGet = {
                    coming.complete(Unit)
                    go.await()
                }
                backgroundScope.launch { two.files.receive(fileId, null) }
                coming.await()
                two.joined()
                two.till("the Camp's card") { two.host.friends.cards.size > 1 }
                two.hand(two.host.friends.cards.last().second)
                two.till("listening") { two.camp.view.value.phase == CampPhase.LISTENING }
                two.till("the song marked to be kept") { two.member.marked() }
                assertEquals("$left: on its way", true, two.files.incoming.value.getValue(fileId).let { it.listen && it.stage != FileStage.SAVED })

                if (left) two.camp.leave() else two.hostCamp.end()
                two.till("the Camp over") { two.camp.view.value.phase !in Camp.LIVE }
                go.complete(Unit)
                two.till("here") { two.files.incoming.value.getValue(fileId).stage == FileStage.SAVED }
                now += 8 * DAY_MS
                two.files.resume()
                ends += two.member.landed(backgroundScope)
            }
            assertEquals("past its days in the library, once: the Camp ended, and left", List(2) { listOf(FileStage.SAVED, false, true, 200_000, 1) }, ends)
        } finally {
            gate.complete(Unit)
            withContext(NonCancellable) {
                rooms.forEach { it.close() }
                backgroundScope.coroutineContext.job.cancelAndJoin()
            }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `a Keep that could not read the library and then asks about another version saves nothing after No thanks`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 120, backgroundScope)
        receiver.phone.library += receiver.song(Random(121).nextBytes(10_000), at = "Music/Rips/Paper Lantern.mp3")
        receiver.phone.unreadable = true
        assertEquals(KeepAnswer.NOT_READ, files.keep(fileId))
        receiver.phone.unreadable = false
        assertEquals(KeepAnswer.OTHER_COPY, files.keep(fileId))
        files.resume()
        assertEquals("nothing saved", emptyList<String>(), receiver.phone.saves.toList())
        assertEquals("on Listen first, to be kept", true to false, files.incoming.value.getValue(fileId).let { it.listen to it.yes })
        assertTrue(copy.exists())
    }

    @Test
    fun `a kept song's row stays while a queue has the song by its card's address, a month on, and goes once none does`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val before = receiver.anew(backgroundScope)
        val fileId = listening(huddle, receiver, before, 122, backgroundScope).first
        assertEquals(KeepAnswer.SAVED, before.keep(fileId))
        val saved = before.incoming.value.getValue(fileId).saved!!
        val card = SongRef("${SongFiles.SCHEME}://$fileId")
        val queue = Queue("q1", QueueSource(SourceKind.HUDDLE, "q1", "Kit"), listOf(QueueItem(0, card)), 0)
        now += 40 * DAY_MS
        for ((name, queues) in listOf("pinned" to QueueBook(listOf(queue), saved = listOf("q1"), pinned = listOf("q1")), "not read" to null)) {
            receiver.phone.queues = queues
            val files = receiver.anew(backgroundScope)
            val read = CompletableDeferred<Unit>()
            receiver.phone.beforeQueues = { read.complete(Unit) }
            files.start()
            read.await()
            // The queues' change is asked for in one go with their read: another friend's card is written in a change behind it.
            val (later, laterCard) = sent(huddle, Random(name.length).nextBytes(10_000), backgroundScope)
            files.received(juniper, Message.Share("m-$later", now, laterCard))
            assertTrue("$name: written", later in files.incoming.value)
            assertEquals("$name: its library path", SongRef(saved), files.queuedAs(card))
            assertNotNull("$name: it plays", files.source(fileId))
        }
        receiver.phone.queues = QueueBook()
        val files = receiver.anew(backgroundScope)
        files.start()
        lookTill({ "its row gone, in no queue: ${files.incoming.value}" }) { fileId !in files.incoming.value }
        assertTrue("the song stays", File(saved).exists())
    }

    @Test
    fun `KJB starts without the queues, and once they are read an old row of a kept song goes, not a Camp's copy come meanwhile nor a row changed since`() = runTest {
        var now = 1_800_000_000_000L
        val huddle = FakeFiles { 1_900_000_000_000L }
        val receiver = Side("receiver", huddle, listOf(juniper), clock = { now })
        val before = receiver.anew(backgroundScope)
        val old = listening(huddle, receiver, before, 125, backgroundScope).first
        assertEquals(KeepAnswer.SAVED, before.keep(old))
        // One not kept, whose days no answer of the server has counted.
        val left = listening(huddle, receiver, before, 129, backgroundScope).first
        val late = listening(huddle, receiver, before, 134, backgroundScope).first
        val (taken, takenCard) = listening(huddle, receiver, before, 135, backgroundScope)
        assertEquals(KeepAnswer.SAVED, before.keep(taken))
        receiver.friends.answered = false
        now += 40 * DAY_MS
        val read = CompletableDeferred<Unit>()
        receiver.phone.beforeQueues = { read.await() }
        val files = receiver.anew(backgroundScope)
        val starting = backgroundScope.launch { files.start() }
        try {
            lookTill({ "the start, no queue read yet" }) { starting.isCompleted }
            val (camps, card) = sent(huddle, Random(126).nextBytes(10_000), backgroundScope)
            files.fetch(card.file!!.copy(campId = "c1"), CampFetch.TEMPORARY)
            lookTill({ "the Camp's copy: ${files.incoming.value[camps]}" }) { files.incoming.value[camps]?.stage == FileStage.SAVED }
            // One kept only now, and one whose file was deleted, fetched again for the Camp.
            backgroundScope.launch { files.keep(late) }
            lookTill({ "kept meanwhile" }) { !files.incoming.value.getValue(late).listen }
            assertTrue(File(files.incoming.value.getValue(taken).saved!!).delete())
            files.fetch(takenCard.file!!.copy(campId = "c1"), CampFetch.TEMPORARY)
            lookTill({ "taken by the Camp" }) { files.incoming.value.getValue(taken).temporary }
            assertEquals("all, no queue read yet", setOf(old, left, late, taken, camps), files.incoming.value.keys)
            read.complete(Unit)
            lookTill({ "the old row gone: ${files.incoming.value}" }) { old !in files.incoming.value }
            assertEquals("all but the old one", setOf(left, late, taken, camps), files.incoming.value.keys)
            assertEquals("the Camp's copy", FileStage.SAVED to true, files.incoming.value.getValue(camps).let { it.stage to it.temporary })
            assertNotNull("it plays", files.playableNow(card.file!!.hash))
            assertEquals("the one not kept", FileStage.SAVED to true, files.incoming.value.getValue(left).let { it.stage to it.listen })
        } finally {
            read.complete(Unit)
        }
    }

    @Test
    fun `a Listen first copy a list has as KJB starts is kept once, marked before or not`() = runTest {
        for ((n, marked) in listOf(true, false).withIndex()) {
            val huddle = FakeFiles { 1_000L }
            val receiver = Side("receiver-$n", huddle, listOf(juniper))
            val run = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext.job))
            val before = receiver.files(run)
            if (marked) before.start()
            val fileId = listening(huddle, receiver, before, 103 + n, backgroundScope).first
            receiver.phone.access = false
            receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(SongRef("${SongFiles.SCHEME}://$fileId")))
            if (marked) lookTill({ "its mark" }) { before.incoming.value.getValue(fileId).yes }
            run.coroutineContext.job.cancelAndJoin()

            receiver.phone.access = true
            val next = receiver.files(backgroundScope)
            assertEquals("$marked", marked, next.saved()!!.single().yes)
            val starting = backgroundScope.launch { next.start() }
            next.resume()
            starting.join()
            lookTill({ "the list: ${receiver.phone.playlists}" }) { receiver.phone.playlists!!.favouriteSongs.none { it.path.startsWith(SongFiles.SCHEME) } }
            next.resume()
            assertEquals("$marked", listOf(next.incoming.value.getValue(fileId).saved), receiver.phone.saves.toList())
            assertEquals("$marked", receiver.phone.saves.toList(), receiver.phone.playlists!!.favouriteSongs.map { it.path })
            assertEquals("$marked", 1, File(receiver.root, "saved").list()!!.size)
        }
    }

    @Test
    fun `a playlist made of many Listen first copies marks them all in one write before the first is copied`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.start()
        val ids = listOf(92, 93, 94).map { listening(huddle, receiver, files, it, backgroundScope).first }
        val left = listening(huddle, receiver, files, 95, backgroundScope).first
        val book = File(receiver.root, "huddle-files.json")
        val marked = CopyOnWriteArrayList<Int>()
        receiver.phone.beforeMove = { marked += Regex("\"yes\":true").findAll(book.readText()).count() }
        receiver.phone.playlists = PlaylistsState(playlists = listOf(Playlist("p1", "Road trip", ids.map { SongRef("${SongFiles.SCHEME}://$it") }, 1)))
        lookTill({ "the list: ${receiver.phone.playlists}" }) { receiver.phone.playlists!!.playlists.single().songs.none { it.path.startsWith(SongFiles.SCHEME) } }
        assertEquals("marked as the first is copied", 3, marked.first())
        assertEquals(ids.map { files.incoming.value.getValue(it).saved }, receiver.phone.playlists!!.playlists.single().songs.map { it.path })
        assertEquals(3, receiver.phone.saves.size)
        assertTrue("one in no list is left as it is", files.incoming.value.getValue(left).let { it.listen && !it.yes })
    }

    @Test
    fun `a Listen first copy put in a list is theirs beside another version here, and your own copy of the same song when that is here`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.start()
        val (other, same) = listOf(96, 97).map { listening(huddle, receiver, files, it, backgroundScope).first }
        val version = receiver.song(Random(98).nextBytes(10_000), at = "Music/Rips/Paper Lantern.mp3")
        receiver.phone.library += version
        suspend fun heart(fileId: String): SongRef {
            val card = SongRef("${SongFiles.SCHEME}://$fileId")
            receiver.phone.playlists = PlaylistsState(favouriteSongs = listOf(card))
            lookTill({ "the heart of $fileId" }) { receiver.phone.playlists!!.favouriteSongs != listOf(card) }
            return receiver.phone.playlists!!.favouriteSongs.single()
        }
        assertArrayEquals("theirs, asked for by name", Random(96).nextBytes(10_000), File(heart(other).path).readBytes())
        assertArrayEquals("yours stays", Random(98).nextBytes(10_000), File(version.path).readBytes())

        val own = receiver.song("TAG|Track 07|".toByteArray() + Random(97).nextBytes(10_000), at = "Music/Rips/07.mp3")
        receiver.phone.library += own
        assertEquals(own.path, heart(same).path)
        assertEquals("only the first was copied", 1, receiver.phone.saves.size)
    }

    @Test
    fun `Keep with your own copy here while theirs plays leaves theirs till no queue has it`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("receiver", huddle, listOf(juniper))
        val files = receiver.files(backgroundScope)
        val (fileId, _, copy) = listening(huddle, receiver, files, 78, backgroundScope)
        val own = receiver.song("TAG|Track 07|".toByteArray() + Random(78).nextBytes(10_000), at = "Music/Rips/Paper Lantern.mp3")
        receiver.phone.library += own
        receiver.phone.queues = QueueBook(listOf(Queue("q1", QueueSource(SourceKind.HUDDLE, "q1", "Kit"), listOf(QueueItem(0, SongRef("${SongFiles.SCHEME}://$fileId"))), 0)), currentId = "q1")
        assertEquals(KeepAnswer.HAD, files.keep(fileId))
        assertEquals("the player reads on at their bytes", copy.path, files.file("${SongFiles.SCHEME}://$fileId"))
        receiver.phone.queues = QueueBook()
        val next = receiver.files(backgroundScope)
        next.start()
        assertFalse(copy.exists())
        assertTrue(File(own.path).exists())
    }

    @Test
    fun `a song left on the server is saved for good once a Camp that held it ends, on Listen first too`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val (fileId, card) = sent(huddle, Random(79).nextBytes(10_000), backgroundScope)
        val receiver = Side("receiver", huddle, listOf(juniper))
        val held = IncomingFile(fileId, juniper.id, lantern, card.file!!, FileStage.HELD, at = 900)
        for (how in listOf(ReceivedSongs.LISTEN_FIRST, ReceivedSongs.ALWAYS_KEEP)) {
            receiver.phone.receivedSongs = how
            receiver.files(backgroundScope).putIncoming(listOf(IncomingFile(fileId, null, lantern, card.file!!.copy(campId = "camp-1"), FileStage.SAVED, at = 900, temporary = true, card = held)))
            val next = receiver.files(backgroundScope)
            next.start()
            val row = next.incoming.value.getValue(fileId)
            assertEquals("$how", FileStage.WAITING to false, row.stage to row.listen)
        }
    }

    @Test
    fun `a queue's Listen first copy has its title and file after KJB starts again, its folder moved meanwhile`() = runTest {
        val huddle = FakeFiles { 1_000L }
        val receiver = Side("before", huddle, listOf(juniper))
        val (fileId, _, copy) = listening(huddle, receiver, receiver.files(backgroundScope), 80, backgroundScope)
        // iOS gives an updated app another folder with the same files in it.
        val moved = Side("after", huddle, listOf(juniper))
        assertTrue(receiver.root.copyRecursively(moved.root, overwrite = true) && receiver.root.deleteRecursively())
        val files = moved.files(backgroundScope)
        files.start()
        assertEquals("Paper Lantern", files.arriving.value["${SongFiles.SCHEME}://$fileId"]?.title)
        assertEquals(File(moved.root, "listen/${copy.name}").path, files.file("${SongFiles.SCHEME}://$fileId"))
        assertNotNull(files.listen(files.incoming.value.getValue(fileId)))
    }

    // A song file this phone can't play ([FilePhone.plays])

    @Test
    fun `a friend's song an iPhone can't play stays on the server with Download songs on, its sender told nothing, and any other comes`() = runTest(timeout = 30.seconds) {
        for (iphone in listOf(true, false)) {
            val server = FakeFiles { 1_000L }
            val receiver = Side("receiver-$iphone", server, listOf(juniper)).apply { if (iphone) iphone() }
            val files = receiver.files(backgroundScope)
            val held = ArrayList<String>()
            for ((at, ending) in listOf("opus", "OPUS", "mp3", "MP3").withIndex()) for (onRequest in listOf(false, true)) {
                val (fileId, card) = sent(server, Random(1_000 + 10 * at + (if (onRequest) 1 else 0) + if (iphone) 100 else 0).nextBytes(10_000), backgroundScope)
                receiver.phone.receives.clear()
                receiver.friends.posts.clear()
                files.received(juniper, Message.Share("m-$fileId", 2_000, card.copy(file = card.file!!.copy(ext = ending, onRequest = onRequest))))
                val said = "$ending, an iPhone: $iphone, on request: $onRequest"
                val comes = !iphone || ending.lowercase() == "mp3"
                if (!comes) held += fileId
                assertEquals(said, if (comes) FileStage.WAITING else FileStage.HELD, files.incoming.value.getValue(fileId).stage)
                assertEquals(said, if (comes) listOf(fileId to false) else emptyList<Any>(), receiver.phone.receives.toList())
                assertEquals(said, if (comes && onRequest) listOf(CampSignalType.WANT to fileId) else emptyList(), receiver.friends.posts.map { (_, _, message) -> (message as Message.CampSignal).let { it.type to it.fileId } })
            }
            assertEquals("an iPhone: $iphone", if (iphone) 4 else 0, held.size)

            // KJB started again.
            receiver.phone.receives.clear()
            val again = receiver.files(backgroundScope)
            again.start()
            assertEquals(held.associateWith { FileStage.HELD }, held.associateWith { again.incoming.value.getValue(it).stage })
            assertFalse(receiver.phone.receives.any { it.first in held })
        }
    }

    @Test
    fun `Get their copy answered with a song an iPhone can't play leaves it on the server and says so at once, and one it plays comes`() = runTest(timeout = 30.seconds) {
        for (iphone in listOf(true, false)) for (auto in listOf(true, false)) {
            var now = 1_000L
            val server = FakeFiles { 1_000L }
            val receiver = Side("asker-$iphone-$auto", server, listOf(juniper), clock = { now }).apply { if (iphone) iphone() }
            receiver.phone.receivedSongs = if (auto) ReceivedSongs.ALWAYS_KEEP else ReceivedSongs.ASK_FIRST
            val files = receiver.files(backgroundScope)
            for ((at, ending) in listOf("opus", "mp3").withIndex()) {
                val said = "$ending, an iPhone: $iphone, Download songs on: $auto"
                val song = lantern.copy(title = "Copper Moon $ending")
                val (fileId, card) = sent(server, Random(1_300 + at + (if (iphone) 10 else 0) + if (auto) 20 else 0).nextBytes(10_000), backgroundScope)
                now += 100
                assertTrue(files.getCopy(juniper.id, song))
                assertEquals(said, CopyState.Asked, copyState(juniper, song, files.wants.value, files.incoming.value.values))
                files.received(juniper, Message.Share("m-$fileId", now, card.copy(songs = listOf(song), file = card.file!!.copy(ext = ending))))

                val comes = !iphone || ending == "mp3"
                assertTrue("$said: answered", files.wants.value.isEmpty())
                val copy = copyState(juniper, song, files.wants.value, files.incoming.value.values) as CopyState.File
                assertEquals(said, if (comes) FileStage.WAITING else FileStage.HELD, copy.file.stage)
                assertEquals("$said: as the row draws it", if (comes) FileStage.WAITING else FileStage.FAILED, copy.file.shown(receiver.phone.playable))
                assertEquals("$said: offered again had it failed", comes, CopyState.File(copy.file.copy(stage = FileStage.FAILED)).offered(receiver.phone.playable))
                assertEquals(said, comes, receiver.phone.receives.any { it.first == fileId })
            }
        }
    }

    @Test
    fun `a friend's song an iPhone can't play stays on the server as the Camp that holds its card ends or KJB starts again, its sender told nothing`() = runBlocking { withTimeout(60.seconds) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            var seed = 1_500
            // Left on the server with Download songs on, or by Get their copy with it off, or asked about first.
            for ((stage, yes) in listOf(FileStage.HELD to false, FileStage.HELD to true, FileStage.OTHER_COPY to false)) for (how in CampFetch.entries) for (killed in listOf(false, true)) {
                val said = "$stage, asked for: $yes, $how, KJB killed: $killed"
                val server = FakeFiles { 1_000L }
                val (fileId, card) = sent(server, Random(seed).nextBytes(10_000), scope)
                val receiver = Side("receiver-${seed++}", server, listOf(juniper)).iphone()
                receiver.phone.receivedSongs = if (yes) ReceivedSongs.ASK_FIRST else ReceivedSongs.ALWAYS_KEEP
                val files = receiver.files(scope)
                val held = IncomingFile(fileId, juniper.id, lantern, card.file!!.copy(ext = "opus", onRequest = true), stage, at = 900, yes = yes)
                files.putIncoming(listOf(held))
                server.files.getValue(fileId).tokens += "t-camp"
                val before = scope.coroutineContext.job.children.toSet()
                files.fetch(held.file.copy(campId = "k".repeat(22), token = "t-camp", onRequest = false), how)
                // To its end: what it would tell the sender comes after its row.
                withTimeout(5_000) { (scope.coroutineContext.job.children.toSet() - before).joinAll() }
                assertEquals("$said: the Camp's", FileStage.FAILED to held, files.incoming.value.getValue(fileId).let { it.stage to it.card })

                val after = if (killed) receiver.files(scope).also { it.start() } else files.also { it.ended() }
                withTimeoutOrNull(5_000) { after.incoming.first { it[fileId]?.friendId == juniper.id } }
                assertEquals(said, held, after.incoming.value[fileId])
                assertTrue(said, receiver.phone.receives.isEmpty() && "download" !in server.calls && receiver.friends.posts.isEmpty())
            }
        } finally {
            scope.cancel()
        }
    } }

    @Test
    fun `a Camp's song an iPhone can't play is never fetched, so the Camp says its own music plays, and the Camp's next song comes`() = runBlocking { withTimeout(60.seconds) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            for (how in CampFetch.entries) {
                val server = FakeFiles { 1_000L }
                val (opusId, opus) = sent(server, Random(1_700 + how.ordinal).nextBytes(10_000), scope)
                val (nextId, next) = sent(server, Random(1_710 + how.ordinal).nextBytes(10_000), scope)
                val receiver = Side("receiver-$how", server, listOf(juniper)).iphone()
                val files = receiver.files(scope)
                fun getting(hash: String) = campGetting(CampView(CampPhase.LISTENING, hostName = "Juniper", filling = true), lantern, hash, files.incoming.value, files.streaming.value)
                val song = opus.file!!.copy(ext = "opus", campId = "k".repeat(22))
                files.fetch(song, how)
                withTimeoutOrNull(5_000) { files.incoming.first { it[opusId]?.stage == FileStage.FAILED } }
                assertEquals("$how", FileStage.FAILED to (how != CampFetch.KEEP), files.incoming.value.getValue(opusId).let { it.stage to it.temporary })
                assertNull("$how: not Getting", getting(song.hash))
                assertNull("$how", files.playable(song.hash))
                if (how == CampFetch.STREAM) {
                    val arriving = Side("arriving", server, listOf(juniper)).iphone().apply { phone.playsArriving = true }.files(scope)
                    arriving.fetch(song, how)
                    assertNotNull("with a player that reads songs still arriving: not failed within 30 s", withTimeoutOrNull(30_000) { arriving.incoming.first { it[opusId]?.stage == FileStage.FAILED } })
                    assertEquals("with a player that reads songs still arriving", FileStage.FAILED to emptyMap<String, String>(), arriving.incoming.value[opusId]?.stage to arriving.streaming.value)
                }

                val comes = next.file!!.copy(campId = "k".repeat(22))
                files.fetch(comes, how)
                withTimeoutOrNull(5_000) { while (files.playable(comes.hash) == null) delay(10) }
                assertNotNull("$how: the next one", files.playable(comes.hash))
                assertEquals("$how: that one's job alone", listOf(nextId to false), receiver.phone.receives.toList())
                assertEquals("$how: asked for once", 1, server.calls.count { it == "download" })
            }
        } finally {
            scope.cancel()
        }
    } }

    // The full disk, and the player reading a file still arriving

    @Test
    fun `a full disk streams a Camp song through a small cache in memory and saves nothing`() = runBlocking {
        val bytes = Random(13).nextBytes(3 * Messages.FILE_PART_BYTES.toInt() + 777)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val sender = Side("sender", server, listOf(wren))
            val song = sender.song(bytes)
            sender.phone.library += song
            val camp = "k".repeat(22)
            sender.files(scope).send(song.ref, listOf(wren.id), campId = camp)
            // A Camp's card goes before the upload is done, so the member streams while the host uploads.
            val file = sender.friends.cards.single().second.file!!
            sender.files(scope).upload(file.fileId)

            val receiver = Side("receiver", server, listOf(juniper))
            receiver.phone.room = false
            val files = receiver.files(scope, windowRecords = 8)
            assertFalse(files.room(file.size))
            files.fetch(file, CampFetch.STREAM)
            val ref = withTimeout(5_000) {
                var found: SongRef? = null
                while (found == null) {
                    found = files.playable(file.hash)
                    if (found == null) kotlinx.coroutines.delay(10)
                }
                found
            }
            assertEquals("kjbfile://${file.fileId}", ref.path)
            val source = files.source(file.fileId)!!
            assertEquals(bytes.size.toLong(), source.size)
            val read = ByteArray(bytes.size)
            var at = 0
            while (at < read.size) at += source.read(at.toLong(), read, at, minOf(10_000, read.size - at)).also { assertTrue(it > 0) }
            assertArrayEquals(bytes, read)
            // Every record came once; a seek back to records the window let go fetches them again.
            val again = ByteArray(1_000)
            val back = try {
                source.read(0, again, 0, again.size)
            } catch (_: IOException) {
                -1
            }
            assertEquals("a seek back reads again", again.size, back)
            assertArrayEquals(bytes.copyOfRange(0, again.size), again)
            assertTrue("never more than the window in memory", (source as Arrival).mostHeld <= 8)
            assertEquals(emptyList<String>(), receiver.dir.list().orEmpty().toList())
            assertTrue(receiver.phone.saves.isEmpty())
            assertNull("nothing in the book: a stream is never kept", files.incoming.value[file.fileId])
            assertTrue("no ack while the Camp may still seek in it", server.calls.none { it.startsWith("ack") })

            files.played(file.hash)
            assertNull(files.playable(file.hash))
            assertNull(files.source(file.fileId))
            withTimeout(5_000) {
                while (server.calls.none { it == "ack ${file.fileId}" }) kotlinx.coroutines.delay(10)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a streamed song the Camp moved past is let go off the caller's thread, once no reader can find it (cs2 item 3)`() = runBlocking {
        // Council round 2: the follower's step, on the main thread, closed the stream itself.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val sender = Side("sender", server, listOf(wren))
            val song = sender.song(Random(23).nextBytes(Messages.FILE_PART_BYTES.toInt() + 99))
            sender.phone.library += song
            sender.files(scope).send(song.ref, listOf(wren.id), campId = "k".repeat(22))
            val file = sender.friends.cards.single().second.file!!
            sender.files(scope).upload(file.fileId)

            val receiver = Side("receiver", server, listOf(juniper))
            receiver.phone.room = false
            val io = StandardTestDispatcher()
            val files = receiver.files(scope, windowRecords = 8, io = io)
            files.fetch(file, CampFetch.STREAM)
            withTimeout(5_000) {
                while (files.playable(file.hash) == null) kotlinx.coroutines.delay(10)
            }
            val source = files.source(file.fileId) as Arrival
            val read = ByteArray(1_000)
            fun first() = try {
                source.read(0, read, 0, read.size)
            } catch (_: IOException) {
                -1
            }
            assertEquals(read.size, first())

            files.played(file.hash)
            assertNull("no reader finds it from now", files.playable(file.hash))
            assertNull(files.source(file.fileId))
            assertTrue("its fetch and its readers stop at once", source.failed)
            assertEquals("not closed on the caller's thread", read.size, first())
            io.scheduler.advanceUntilIdle()
            assertEquals("closed off it: nothing read after", -1, first())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp song streamed through the cache goes on after the network was gone a while`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val sender = Side("sender", server, listOf(wren))
            val song = sender.song(Random(22).nextBytes(Messages.FILE_PART_BYTES.toInt() + 99))
            sender.phone.library += song
            sender.files(scope).send(song.ref, listOf(wren.id), campId = "k".repeat(22))
            val file = sender.friends.cards.single().second.file!!
            sender.files(scope).upload(file.fileId)

            val receiver = Side("receiver", server, listOf(juniper))
            receiver.phone.room = false
            val files = receiver.files(scope, windowRecords = 8)
            // No network: the range and its 3 tries again go unanswered.
            server.getsLeft = 0
            files.fetch(file, CampFetch.STREAM)
            withTimeout(5_000) {
                while (server.getsLeft > -4) kotlinx.coroutines.delay(5)
            }
            server.getsLeft = Int.MAX_VALUE

            var ref: SongRef? = null
            val until = System.currentTimeMillis() + 3_000
            while (ref == null && System.currentTimeMillis() < until) {
                ref = files.playable(file.hash)
                kotlinx.coroutines.delay(10)
            }
            assertNotNull("the stream tried again once the network came back", ref)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp that ends lets go of every song streamed into the temporary cache`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val camp = "k".repeat(22)
            val cards = listOf(15, 16).map { seed ->
                val sender = Side("sender-$seed", server, listOf(wren))
                val song = sender.song(Random(seed).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99))
                sender.phone.library += song
                sender.files(scope).send(song.ref, listOf(wren.id), campId = camp)
                sender.friends.cards.single().second.file!!.also { sender.files(scope).upload(it.fileId) }
            }

            val receiver = Side("receiver", server, listOf(juniper))
            receiver.phone.room = false
            val files = receiver.files(scope, windowRecords = 8)
            cards.forEach { files.fetch(it, CampFetch.STREAM) }
            withTimeout(5_000) {
                while (cards.any { files.playable(it.hash) == null }) kotlinx.coroutines.delay(10)
            }
            val sources = cards.map { files.source(it.fileId) as Arrival }

            files.ended()
            cards.forEach {
                assertNull(files.playable(it.hash))
                assertNull(files.source(it.fileId))
            }
            assertTrue("their fetches stop", sources.all { it.failed })
            assertTrue(files.arriving.value.isEmpty())
            assertEquals("the pill says nothing of them any more (fx12)", emptyMap<String, String>(), files.streaming.value)
            assertEquals(emptyList<String>(), receiver.dir.list().orEmpty().toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp song that only streams is told apart till the Camp moves past it, and a later one with room downloads as usual`() = runBlocking {
        // fx12: a full disk's stream had no entry anywhere the player could see, so it said the song was downloading.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val camp = "k".repeat(22)
            val (streamed, kept) = listOf(17, 18).map { seed ->
                val sender = Side("sender-$seed", server, listOf(wren))
                val song = sender.song(Random(seed).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99))
                sender.phone.library += song
                sender.files(scope).send(song.ref, listOf(wren.id), campId = camp)
                sender.friends.cards.single().second.file!!.also { sender.files(scope).upload(it.fileId) }
            }

            val receiver = Side("receiver", server, listOf(juniper))
            receiver.phone.room = false
            val files = receiver.files(scope, windowRecords = 8)
            files.fetch(streamed, if (files.room(streamed.size)) CampFetch.KEEP else CampFetch.STREAM)
            assertEquals(mapOf(streamed.fileId to streamed.hash), files.streaming.value)
            assertNull("never in the book", files.incoming.value[streamed.fileId])

            // Room again: the next song downloads and is saved as any Camp song; the one streaming is not saved after all.
            receiver.phone.room = true
            files.fetch(kept, if (files.room(kept.size)) CampFetch.KEEP else CampFetch.STREAM)
            withTimeout(5_000) {
                while (files.incoming.value[kept.fileId]?.stage != FileStage.SAVED) kotlinx.coroutines.delay(10)
            }
            assertEquals(mapOf(streamed.fileId to streamed.hash), files.streaming.value)
            assertEquals(1, receiver.phone.saves.size)
            assertNull(files.incoming.value[streamed.fileId])

            files.played(streamed.hash)
            assertEquals(emptyMap<String, String>(), files.streaming.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a full disk's stream plays through the window to its end, goes when its fetch fails, and is never on the disk, in the book or after a restart`() = runBlocking {
        // fx14: once the player read past the window's first record the stream named no copy any more, and the Camp filled
        // in for the rest of the song.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val sender = Side("sender", server, listOf(wren))
            val bytes = Random(31).nextBytes(3 * Messages.FILE_PART_BYTES.toInt() + 99)
            val song = sender.song(bytes)
            sender.phone.library += song
            sender.files(scope).send(song.ref, listOf(wren.id), campId = "k".repeat(22))
            val file = sender.friends.cards.single().second.file!!
            sender.files(scope).upload(file.fileId)

            val receiver = Side("receiver", server, listOf(juniper))
            val files = receiver.files(scope, windowRecords = 8)
            files.fetch(file, CampFetch.STREAM)
            withTimeout(5_000) {
                while (files.playable(file.hash) == null) kotlinx.coroutines.delay(10)
            }
            val source = files.source(file.fileId)!!
            val read = ByteArray(bytes.size)
            var at = 0
            while (at < read.size) at += source.read(at.toLong(), read, at, minOf(10_000, read.size - at))
            assertEquals("still this phone's copy at its end", SongRef("kjbfile://${file.fileId}"), files.playable(file.hash))
            assertEquals(emptyList<String>(), receiver.dir.list().orEmpty().toList())
            assertNull(files.incoming.value[file.fileId])
            assertTrue(receiver.phone.saves.isEmpty())

            // A KJB started again (after a crash too) has nothing of it: it was only ever in memory.
            val again = receiver.files(scope, windowRecords = 8)
            again.start()
            assertNull(again.playable(file.hash))
            assertEquals(emptyMap<String, String>(), again.streaming.value)

            // Its fetch failed: no copy, so the Camp fills in (Camp.kt CampFollower).
            (source as Arrival).failed = true
            assertNull(files.playable(file.hash))
        } finally {
            scope.cancel()
        }
    }

    /** A song of each of [seeds]' made-up bytes, sent to this phone for a Camp and uploaded: their files. */
    private fun campFiles(server: FakeFiles, scope: CoroutineScope, vararg seeds: Int): List<SongFile> = seeds.map { seed ->
        val sender = Side("sender-$seed", server, listOf(wren))
        val song = sender.song(Random(seed).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99))
        sender.phone.library += song
        runBlocking {
            sender.files(scope).send(song.ref, listOf(wren.id), campId = "k".repeat(22))
            sender.friends.cards.single().second.file!!.also { sender.files(scope).upload(it.fileId) }
        }
    }

    /**
     * A Camp's file whose friend's card waits here held (token "t-card"), its grants the card's and the Camp's ([campToken])
     * alone: the server lets it go once both are acked. The same token when the friend who sent the card grants it again.
     */
    private suspend fun heldCard(server: FakeFiles, scope: CoroutineScope, seed: Int, files: SongFiles, campToken: String = "t-camp"): SongFile = campFiles(server, scope, seed).single().also { camp ->
        server.files.getValue(camp.fileId).tokens.run {
            clear()
            addAll(listOf("t-card", campToken))
        }
        files.putIncoming(listOf(IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)))
    }

    @Test
    fun `a temporary copy comes the way a kept one does, whole and ahead of the player, and only lands elsewhere`() = runBlocking {
        // fx14 (lead): temporary copies download in full like kept ones, so the next song has a whole song of head start;
        // not the full disk's window in memory.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (kept, temporary) = campFiles(server, scope, 41, 42)
            val receiver = Side("receiver", server, listOf(juniper))
            val files = receiver.files(scope, windowRecords = 8)
            files.fetch(kept, CampFetch.KEEP)
            files.fetch(temporary, CampFetch.TEMPORARY)
            // Nothing reads them: both come whole.
            withTimeout(5_000) {
                while (listOf(kept, temporary).any { files.incoming.value[it.fileId]?.stage != FileStage.SAVED }) kotlinx.coroutines.delay(10)
            }
            assertEquals("no window in memory", emptyMap<String, String>(), files.streaming.value)
            for (file in listOf(kept, temporary)) {
                // The same download and the same end: every record here, the key and the token let go once acknowledged.
                val entry = files.incoming.value.getValue(file.fileId)
                assertEquals(FileSeal.records(file.size), entry.got)
                assertNull(entry.file.key)
                assertNull(entry.file.token)
                assertEquals("acked once each", 1, server.calls.count { it == "ack ${file.fileId}" })
            }
            // Kept: into the kjb folder, the library's. Temporary: the app's own folder, never the library or the kjb folder.
            val keptEntry = files.incoming.value.getValue(kept.fileId)
            val tempEntry = files.incoming.value.getValue(temporary.fileId)
            assertEquals(listOf(keptEntry.saved), receiver.phone.saves)
            assertFalse(keptEntry.temporary)
            assertTrue(tempEntry.temporary)
            assertEquals(File(receiver.root, "camp"), File(tempEntry.saved!!).parentFile)
            assertEquals(SongRef(keptEntry.saved!!), files.playable(kept.hash))
            assertEquals("played through its file id, never as a song of the library", SongRef("kjbfile://${temporary.fileId}"), files.playable(temporary.hash))
            val source = files.source(temporary.fileId)!!
            assertEquals(temporary.size, source.size)
            withTimeoutOrNull(5_000) { while (receiver.dir.list().orEmpty().isNotEmpty()) kotlinx.coroutines.delay(10) }
            assertEquals(emptyList<String>(), receiver.dir.list().orEmpty().toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a player that opens whole files alone gets a Camp's song once it is all here, with its file and its tags (c3)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            for ((plays, how, seed) in listOf(Triple(false, CampFetch.KEEP, 151), Triple(false, CampFetch.TEMPORARY, 152), Triple(true, CampFetch.KEEP, 153), Triple(true, CampFetch.TEMPORARY, 154))) {
                val case = "$how, plays while it arrives: $plays"
                val server = FakeFiles { 1_000L }
                val (file) = campFiles(server, scope, seed)
                // The first part comes, the rest waits.
                val rest = CompletableDeferred<Unit>()
                val gets = AtomicInteger()
                server.holdGet = { if (gets.incrementAndGet() > 1) rest.await() }
                val receiver = Side("receiver-$seed", server, listOf(juniper))
                receiver.phone.playsArriving = plays
                receiver.phone.hashFails = true
                val files = receiver.files(scope)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = file)))
                files.fetch(file, how)
                withTimeout(5_000) {
                    while (gets.get() < 2) delay(10)
                }
                val address = SongRef("kjbfile://${file.fileId}")
                var early: String? = null
                receiver.phone.beforeMove = { early = files.file(address.path) }
                assertEquals(case, address.takeIf { plays }, files.playable(file.hash))
                assertEquals(case, address.takeIf { plays }, files.playableNow(file.hash))
                assertEquals(case, plays, files.ready(file.hash, 0, lantern.durationMs))
                assertNull(case, files.file(address.path))

                // All of it here, its hash not looked at yet.
                rest.complete(Unit)
                withTimeout(5_000) {
                    while (files.incoming.value[file.fileId]?.got != FileSeal.records(file.size)) delay(10)
                }
                assertEquals(case, address.takeIf { plays }, files.playable(file.hash))
                assertEquals(case, plays, files.ready(file.hash, 0, lantern.durationMs))
                assertNull(case, files.file(address.path))

                receiver.phone.hashFails = false
                files.receive(file.fileId)
                withTimeout(5_000) {
                    while (files.incoming.value[file.fileId]?.stage != FileStage.SAVED) delay(10)
                }
                val ref = if (how == CampFetch.TEMPORARY) address else SongRef(files.incoming.value.getValue(file.fileId).saved!!)
                withTimeout(5_000) {
                    while (files.playable(file.hash) != ref) delay(10)
                }
                assertTrue(case, files.ready(file.hash, 0, lantern.durationMs))
                assertArrayEquals(case, Random(seed).nextBytes(file.size.toInt()), files.file(address.path)?.let { File(it).readBytes() })
                assertNull("$case: none while the song moves there", early)
                // Android's library has a saved song's tags.
                assertEquals(case, listOf(ref, lantern.title, lantern.durationMs).takeUnless { plays && how == CampFetch.KEEP }, files.arriving.value[ref.path]?.let { listOf(it.ref, it.title, it.durationMs) })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a full disk is no room for a player that opens whole files alone, and the host's next card brings the song once there is some (c3)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (file) = campFiles(server, scope, 155)
            val receiver = Side("receiver", server, listOf(juniper))
            receiver.phone.playsArriving = false
            receiver.phone.room = false
            val files = receiver.files(scope)
            assertFalse("the Camp queue's words ask it", files.playsArriving)
            files.fetch(file, CampFetch.STREAM)
            assertEquals("nothing streams", emptyMap<String, String>(), files.streaming.value)
            withTimeout(5_000) {
                while (files.incoming.value[file.fileId]?.stage != FileStage.NO_ROOM) delay(10)
            }
            assertTrue("the app's own copy, gone with the Camp", files.incoming.value.getValue(file.fileId).temporary)
            assertNull(files.playable(file.hash))
            assertFalse(files.ready(file.hash, 0, lantern.durationMs))
            assertTrue("nothing fetched", "download" !in server.calls && server.gets.isEmpty())

            // Room again right after the Camp looked.
            receiver.phone.room = true
            files.fetch(file, CampFetch.STREAM)
            withTimeout(5_000) {
                while (files.playable(file.hash) == null) delay(10)
            }
            assertEquals(SongRef("kjbfile://${file.fileId}"), files.playable(file.hash))
            assertTrue(files.incoming.value.getValue(file.fileId).temporary)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp song's file is where Save put it, and none once its copy went with the Camp (c3)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (saved, left) = campFiles(server, scope, 156, 157)
            val receiver = Side("receiver", server, listOf(juniper))
            receiver.phone.playsArriving = false
            val files = receiver.files(scope)
            listOf(saved, left).forEach { files.fetch(it, CampFetch.TEMPORARY) }
            withTimeout(5_000) {
                while (listOf(saved, left).any { files.incoming.value[it.fileId]?.stage != FileStage.SAVED }) delay(10)
            }
            val (one, other) = listOf(saved, left).map { "kjbfile://${it.fileId}" }
            assertEquals(File(receiver.root, "camp"), files.file(one)?.let { File(it).parentFile })

            assertEquals(KeepAnswer.SAVED, files.keep(saved.fileId))
            assertEquals(receiver.phone.saves.single(), files.file(one))
            assertNull("no Camp song's address", files.file(receiver.phone.saves.single()))
            files.ended()
            withTimeout(5_000) {
                while (files.file(other) != null) delay(10)
            }
            assertEquals(receiver.phone.saves.single(), files.file(one))
            assertTrue(File(receiver.phone.saves.single()).delete())
            assertNull("the saved one deleted since", files.file(one))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a saved song whose file was deleted is not here for a Camp, and the Camp's fetch fetches it again (Opus)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (kept, temporary) = campFiles(server, scope, 47, 48)
            // Another member still to fetch them: the files stay on the server.
            listOf(kept, temporary).forEach { server.files.getValue(it.fileId).tokens += "t-other" }
            val receiver = Side("receiver", server, listOf(juniper))
            val files = receiver.files(scope, windowRecords = 8)
            for ((file, how) in listOf(kept to CampFetch.KEEP, temporary to CampFetch.TEMPORARY)) {
                // Its ack got no answer, so its row keeps its token for a later one.
                server.acksLeft = 0
                files.fetch(file, how)
                withTimeout(5_000) {
                    while (files.incoming.value[file.fileId]?.stage != FileStage.SAVED) kotlinx.coroutines.delay(10)
                }
                assertNotNull(files.playable(file.hash))
                assertTrue(File(files.incoming.value.getValue(file.fileId).saved!!).delete())
                // Looked for off the caller's thread: not here once that look came back (council).
                withTimeout(5_000) {
                    while (files.playable(file.hash) != null) kotlinx.coroutines.delay(10)
                }
                server.acksLeft = Int.MAX_VALUE
                // The host's new card for it, with another token: the old one is given back (Grok review).
                server.files.getValue(file.fileId).tokens += "t-again-$how"
                files.fetch(file.copy(token = "t-again-$how"), how)
                withTimeout(5_000) {
                    while (files.incoming.value[file.fileId]?.let { it.stage == FileStage.SAVED && File(it.saved!!).isFile } != true) kotlinx.coroutines.delay(10)
                }
                val entry = files.incoming.value.getValue(file.fileId)
                assertEquals("$how", how == CampFetch.TEMPORARY, entry.temporary)
                val ref = if (entry.temporary) SongRef("kjbfile://${file.fileId}") else SongRef(entry.saved!!)
                withTimeout(5_000) {
                    while (files.playable(file.hash) != ref) kotlinx.coroutines.delay(10)
                }
                assertTrue("$how", file.token in server.files.getValue(file.fileId).acked)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `whether a saved song's file is still there is looked at off playable's caller's thread, its last answer kept till then (council)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (kept) = campFiles(server, scope, 49)
            server.files.getValue(kept.fileId).tokens += "t-other"
            val receiver = Side("receiver", server, listOf(juniper))
            val io = StandardTestDispatcher()
            // Each ask looks again here, as no look holds (c5 holds one a few seconds).
            val files = receiver.files(scope, windowRecords = 8, io = io, lookMs = 0)
            files.fetch(kept, CampFetch.KEEP)
            withTimeout(5_000) {
                // The lyrics' look-up comes last: SAVED shows while the download still has its part, which plays too.
                while (receiver.phone.pipeline.isEmpty()) kotlinx.coroutines.delay(10)
            }
            io.scheduler.advanceUntilIdle()
            val saved = files.incoming.value.getValue(kept.fileId).saved!!
            assertEquals(SongRef(saved), files.playable(kept.hash))
            assertTrue(File(saved).delete())
            // The follower's step on the main thread, and Camp's lock, never wait on the disk: the last answer.
            assertEquals(SongRef(saved), files.playable(kept.hash))
            io.scheduler.advanceUntilIdle()
            assertNull(files.playable(kept.hash))
            // Its row written again (its token let go, say): still not here, never back to here till a look says so (Grok review).
            files.putIncoming(files.incoming.value.values.map { it.copy(file = it.file.copy(token = null), at = it.at + 1) })
            assertNull(files.playable(kept.hash))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a look at a saved song's file that looked before its delete never stands over one that looked after (c5 look order)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                // The held look stops after its check (the file deleted then) or before it (the file deleted first), while another
                // look starts on another thread and runs as far as it can.
                for (checkFirst in listOf(true, false)) {
                    val server = FakeFiles { 1_000L }
                    val (kept) = campFiles(server, scope, 90)
                    val receiver = Side("receiver-$checkFirst", server, listOf(juniper))
                    val saved = File(receiver.root, "saved/Kit Calloway - Paper Lantern.mp3").apply { parentFile!!.mkdirs() }.apply { writeText("audio") }
                    lateinit var files: SongFiles
                    var hold = false
                    var other: Thread? = null
                    files = receiver.files(scope, windowRecords = 8, io = Dispatchers.Unconfined, onDisk = { file ->
                        if (hold && file.path == saved.path) {
                            hold = false
                            val before = if (checkFirst) file.isFile.also { assertTrue(file.delete()) } else null
                            val next = thread { runBlocking { files.playableNow(kept.hash) } }.also { other = it }
                            val until = System.nanoTime() + 30.seconds.inWholeNanoseconds
                            while (next.isAlive && next.state != Thread.State.BLOCKED) check(System.nanoTime() < until).also { Thread.onSpinWait() }
                            before ?: run {
                                assertTrue(file.delete())
                                file.isFile
                            }
                        } else {
                            file.isFile
                        }
                    })
                    files.putIncoming(listOf(IncomingFile(kept.fileId, null, lantern, kept.copy(token = null, key = null), FileStage.SAVED, saved = saved.path, at = 900)))
                    assertEquals(SongRef(saved.path), files.playable(kept.hash))
                    hold = true
                    files.playableNow(kept.hash)
                    assertFalse(hold)
                    other!!.join()
                    assertNull("checkFirst=$checkFirst", files.playable(kept.hash))
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a saved song's file saved again while a look at it runs is looked at again once that look is done (c5 look order)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val io = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (kept) = campFiles(server, scope, 91)
                val receiver = Side("receiver", server, listOf(juniper))
                val saved = File(receiver.root, "saved/Kit Calloway - Paper Lantern.mp3").apply { parentFile!!.mkdirs() }
                val row = IncomingFile(kept.fileId, null, lantern, kept.copy(token = null, key = null), FileStage.SAVED, saved = saved.path, at = 900)
                lateinit var files: SongFiles
                var hold = false
                // The held look, on io, has found the file gone; before it is kept, the file is saved again and its row written,
                // which asks for a look of its own.
                files = receiver.files(scope, windowRecords = 8, io = io, onDisk = { file ->
                    file.isFile.also {
                        if (hold && file.path == saved.path) {
                            hold = false
                            saved.writeText("audio")
                            runBlocking { files.putIncoming(listOf(row.copy(at = 902))) }
                        }
                    }
                })
                files.putIncoming(listOf(row))
                withContext(io) {}
                hold = true
                files.putIncoming(listOf(row.copy(at = 901)))
                // io runs one task at a time: the held look, then what it queued as it ended.
                withContext(io) {}
                withContext(io) {}
                assertFalse(hold)
                assertEquals(SongRef(saved.path), files.playable(kept.hash))
            }
        } finally {
            scope.cancel()
            io.close()
        }
    }

    @Test
    fun `a look that ends after its row left the book is not kept for that row coming back (c5 look order)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (kept) = campFiles(server, scope, 92)
                val receiver = Side("receiver", server, listOf(juniper))
                val saved = File(receiver.root, "saved/Kit Calloway - Paper Lantern.mp3").apply { parentFile!!.mkdirs() }.apply { writeText("audio") }
                val row = IncomingFile(kept.fileId, null, lantern, kept.copy(token = null, key = null), FileStage.SAVED, saved = saved.path, at = 900)
                lateinit var files: SongFiles
                var hold = false
                // Every look on this thread. The held look has found the file; before it is kept, its row leaves the book.
                files = receiver.files(scope, windowRecords = 8, io = Dispatchers.Unconfined, onDisk = { file ->
                    file.isFile.also {
                        if (hold && file.path == saved.path) {
                            hold = false
                            runBlocking { files.putIncoming(emptyList()) }
                        }
                    }
                })
                files.putIncoming(listOf(row))
                hold = true
                assertNull(files.playableNow(kept.hash))
                assertFalse(hold)
                // The row back at that path, its file gone meanwhile: looked at afresh, never the look from before.
                assertTrue(saved.delete())
                files.putIncoming(listOf(row.copy(at = 901)))
                assertNull(files.playable(kept.hash))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a look at a saved song's old path never stands for its new one (c5 look order)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (kept) = campFiles(server, scope, 93)
                val receiver = Side("receiver", server, listOf(juniper))
                val old = File(receiver.root, "saved/Kit Calloway - Paper Lantern.mp3").apply { parentFile!!.mkdirs() }.apply { writeText("audio") }
                val moved = File(receiver.root, "saved/Kit Calloway - Paper Lantern (2).mp3")
                val row = IncomingFile(kept.fileId, null, lantern, kept.copy(token = null, key = null), FileStage.SAVED, saved = old.path, at = 900)
                lateinit var files: SongFiles
                var hold = false
                // Every look on this thread. The held look is at the old path; before it is kept, the row moves to a path whose
                // file is gone, and that path is looked at.
                files = receiver.files(scope, windowRecords = 8, io = Dispatchers.Unconfined, onDisk = { file ->
                    file.isFile.also {
                        if (hold && file.path == old.path) {
                            hold = false
                            runBlocking {
                                files.putIncoming(listOf(row.copy(saved = moved.path, at = 901)))
                                assertNull(files.playableNow(kept.hash))
                            }
                        }
                    }
                })
                files.putIncoming(listOf(row))
                hold = true
                assertNull(files.playableNow(kept.hash))
                assertFalse(hold)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a book write never waits on a look at the disk, however long that look takes (c5 look order)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CountDownLatch(1)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (kept) = campFiles(server, scope, 94)
                val receiver = Side("receiver", server, listOf(juniper))
                val saved = File(receiver.root, "saved/Kit Calloway - Paper Lantern.mp3").apply { parentFile!!.mkdirs() }.apply { writeText("audio") }
                val row = IncomingFile(kept.fileId, null, lantern, kept.copy(token = null, key = null), FileStage.SAVED, saved = saved.path, at = 900)
                val stuck = CompletableDeferred<Thread>()
                // A look stuck on the disk (a slow card) till the end of the test.
                val files = receiver.files(scope, windowRecords = 8, onDisk = { file ->
                    if (file.path == saved.path && stuck.complete(Thread.currentThread())) go.await()
                    file.isFile
                })
                files.putIncoming(listOf(row))
                val asked = scope.async { files.playableNow(kept.hash) }
                val looking = stuck.await()
                // A book write as a tap on a screen makes it, on its own thread: done, or waiting on the stuck look's thread.
                val written = AtomicBoolean(false)
                val writer = thread {
                    runBlocking { files.putIncoming(listOf(row.copy(at = 901))) }
                    written.set(true)
                }
                val threads = ManagementFactory.getThreadMXBean()
                val until = System.nanoTime() + 30.seconds.inWholeNanoseconds
                while (!written.get() && threads.getThreadInfo(writer.id)?.lockOwnerId != looking.id) check(System.nanoTime() < until).also { Thread.onSpinWait() }
                assertTrue("the book write waited on the look", written.get())
                go.countDown()
                writer.join()
                assertEquals(SongRef(saved.path), asked.await())
            }
        } finally {
            go.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `a Camp song this phone holds as a friend's card left on the server, asked first, failed or without room is fetched for the Camp, the card keeping its row (Opus)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val stages = listOf(FileStage.HELD, FileStage.OTHER_COPY, FileStage.FAILED, FileStage.NO_ROOM)
            val camp = campFiles(server, scope, 50, 51, 52, 53)
            camp.forEach { server.files.getValue(it.fileId).tokens += "t-other" }
            val receiver = Side("receiver", server, listOf(juniper))
            val files = receiver.files(scope, windowRecords = 8)
            // The same file a friend's card brought before (the host's send reuses it), on request for the one asked first.
            // The one left on the server holds another token than the Camp's card: given back, once its download is queued (Grok review).
            files.putIncoming(stages.zip(camp).map { (stage, file) -> IncomingFile(file.fileId, juniper.id, lantern, file.copy(campId = null, onRequest = stage == FileStage.OTHER_COPY, token = if (stage == FileStage.HELD) "t-friend" else file.token), stage, at = 1_000) })
            server.files.getValue(camp[0].fileId).tokens += "t-friend"
            val queuedAtAck = CopyOnWriteArrayList<Set<String>>()
            server.beforeAck = { queuedAtAck += receiver.phone.receives.map { it.first }.toSet() }
            camp.forEach { files.fetch(it, CampFetch.KEEP) }
            for ((stage, file) in stages.zip(camp)) {
                withTimeout(5_000) {
                    while (files.incoming.value[file.fileId]?.stage != FileStage.SAVED) kotlinx.coroutines.delay(10)
                }
                val entry = files.incoming.value.getValue(file.fileId)
                assertEquals("$stage", juniper.id, entry.friendId)
                assertEquals("$stage", lantern, entry.song)
                assertTrue("$stage", File(entry.saved!!).isFile)
            }
            assertTrue("t-friend" in server.files.getValue(camp[0].fileId).acked)
            assertTrue(camp[0].fileId in queuedAtAck.first())
            // The one asked first: its sender hears this phone needs it, as Get it says.
            val (to, _, need) = receiver.friends.posts.single()
            assertEquals(juniper.id, to)
            assertEquals(Message.CampSignal(need.id, need.at, null, CampSignalType.WANT, song = lantern, fileId = camp[1].fileId), need)
        } finally {
            scope.cancel()
        }
    }

    /** A Camp song's row in the book before the Camp fetches it (c5 presence design's table): a friend's card, a Camp's, or none. */
    private enum class Before { NONE, FRIEND_WAITING, FRIEND_SAVED, FRIEND_SAVED_GONE, FRIEND_OTHER_COPY, FRIEND_HELD, FRIEND_FAILED, FRIEND_NO_ROOM, FRIEND_EXPIRED, CAMP_WAITING, CAMP_KEPT, CAMP_GONE, CAMP_TEMPORARY, CAMP_FAILED, PARKED }

    /** The song's row once the Camp is over: as it was, none, or kept in the library as the friend's or as the Camp's. */
    private enum class After { AS_BEFORE, GONE, FRIENDS, CAMPS }

    @Test
    fun `every row a Camp may find for its song plays, keeps or gives back the friend's card as the design's table says (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(240_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 60)
                server.files.getValue(camp.fileId).tokens += "t-other"
                var case = 0
                for (row in Before.entries) for (keep in listOf(true, false)) for (ask in listOf(false, true)) for (same in listOf(false, true)) {
                    val name = "$row ${if (keep) "KEEP" else "TEMPORARY"}${if (ask) " ask" else ""}${if (same) " same token" else ""}"
                    val n = case++
                    var now = 1_000L
                    val receiver = Side("table-$n", server, listOf(juniper), clock = { now })
                    // A friend's card left on the server: auto download off, so a Camp end leaves it so.
                    receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                    val files = receiver.files(scope, windowRecords = 8)
                    val tokens = listOf("t-camp-$n", "t-card-$n", "t-old-$n", "t-ask-$n")
                    server.files.getValue(camp.fileId).tokens += tokens
                    // The same token as the card's: the owner's grant reuses each friend's own (Opus P3-7).
                    val campCard = camp.copy(token = if (same) "t-card-$n" else "t-camp-$n")
                    val friendFile = camp.copy(campId = null, token = "t-card-$n")
                    val saved = File(receiver.root, "saved/Kit Calloway - Paper Lantern.mp3").apply { parentFile!!.mkdirs() }
                    val temporary = File(receiver.root, "camp/${camp.fileId}.${camp.ext}").apply { parentFile!!.mkdirs() }
                    // Another version of the song here: the one a card asked first about.
                    if (row == Before.FRIEND_OTHER_COPY) receiver.phone.library += receiver.song(Random(61).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                    val friend = { stage: FileStage -> IncomingFile(camp.fileId, juniper.id, lantern, friendFile, stage, at = 900) }
                    val campRow = { stage: FileStage -> IncomingFile(camp.fileId, null, lantern, campCard.copy(token = "t-old-$n"), stage, at = 900, temporary = !keep) }
                    val before = when (row) {
                        Before.NONE -> null
                        Before.FRIEND_WAITING -> friend(FileStage.WAITING)
                        // A saved one whose ack never went keeps its token: the Camp's, too, in the same-token cases (Grok r11).
                        Before.FRIEND_SAVED, Before.FRIEND_SAVED_GONE -> friend(FileStage.SAVED).copy(file = friendFile.copy(token = friendFile.token.takeIf { same && row == Before.FRIEND_SAVED_GONE }, key = null), saved = saved.path.also { saved.writeText("audio") })
                        Before.FRIEND_OTHER_COPY -> friend(FileStage.OTHER_COPY)
                        Before.FRIEND_HELD -> friend(FileStage.HELD)
                        Before.FRIEND_FAILED -> friend(FileStage.FAILED)
                        Before.FRIEND_NO_ROOM -> friend(FileStage.NO_ROOM)
                        Before.FRIEND_EXPIRED -> friend(FileStage.EXPIRED)
                        Before.CAMP_WAITING -> campRow(FileStage.WAITING)
                        Before.CAMP_KEPT, Before.CAMP_GONE -> campRow(FileStage.SAVED).copy(file = campCard.copy(token = null, key = null), saved = saved.path.also { saved.writeText("audio") }, temporary = false)
                        Before.CAMP_TEMPORARY -> campRow(FileStage.SAVED).copy(file = campCard.copy(token = null, key = null), saved = temporary.path.also { temporary.writeText("audio") }, temporary = true)
                        Before.CAMP_FAILED -> campRow(FileStage.FAILED)
                        Before.PARKED -> campRow(FileStage.FAILED).copy(card = friend(FileStage.HELD))
                    }
                    before?.let { files.putIncoming(listOf(it)) }
                    // The friend's card as it says it, before the Camp: what it must say again after (a parked one's own card).
                    val card = before?.card ?: before?.takeIf { it.friendId != null }
                    // Requirement 1: a file deleted since reads as not here when the Camp asks, however long ago it was looked at.
                    if (row == Before.FRIEND_SAVED_GONE || row == Before.CAMP_GONE) {
                        assertEquals(name, SongRef(saved.path), files.playableNow(camp.hash))
                        assertTrue(saved.delete())
                    }
                    val here = when (row) {
                        Before.FRIEND_SAVED, Before.CAMP_KEPT -> SongRef(saved.path)
                        Before.CAMP_TEMPORARY -> SongRef("kjbfile://${camp.fileId}")
                        else -> null
                    }
                    assertEquals(name, here, files.playableNow(camp.hash))

                    now = 2_000
                    files.fetch(campCard, if (keep) CampFetch.KEEP else CampFetch.TEMPORARY)
                    while (receiver.phone.receives.none { it.first == camp.fileId }) delay(10)
                    while (files.incoming.value[camp.fileId]?.stage in setOf(FileStage.WAITING, FileStage.RECEIVING)) delay(10)

                    val (after, saves) = when (row) {
                        Before.NONE, Before.CAMP_WAITING, Before.CAMP_GONE, Before.CAMP_FAILED -> if (keep) After.CAMPS to 1 else After.GONE to 0
                        Before.FRIEND_WAITING -> After.FRIENDS to 1
                        Before.FRIEND_SAVED, Before.FRIEND_EXPIRED, Before.CAMP_KEPT -> After.AS_BEFORE to 0
                        Before.CAMP_TEMPORARY -> After.GONE to 0
                        Before.FRIEND_OTHER_COPY -> if (ask) After.FRIENDS to 1 else After.AS_BEFORE to 0
                        Before.FRIEND_SAVED_GONE, Before.FRIEND_HELD, Before.FRIEND_FAILED, Before.FRIEND_NO_ROOM, Before.PARKED -> if (keep || ask) After.FRIENDS to 1 else After.AS_BEFORE to 0
                    }
                    // During the Camp: a friend's card a Camp holds says what it said, none for a song deleted since, and no card says a copy that goes is saved.
                    val deleted = row == Before.FRIEND_SAVED_GONE && !keep
                    if (card != null && row != Before.FRIEND_WAITING && (after == After.AS_BEFORE || ask && (!keep || row == Before.FRIEND_OTHER_COPY))) {
                        val says = card.takeUnless { deleted }
                        withTimeoutOrNull(5_000) { while (files.cards.value[camp.fileId] != says) delay(10) }
                        assertEquals(name, says, files.cards.value[camp.fileId])
                    }
                    // [SongFiles.cards] follows the book a dispatch later.
                    withTimeoutOrNull(5_000) { while (files.cards.value != files.incoming.value.filterValues { !deleted }.mapValues { (_, it) -> it.card ?: it }) delay(10) }
                    assertTrue(name, files.cards.value.values.none { it.friendId != null && it.temporary })
                    // A fresh look: [SongFiles.playable] keeps the look that found this path gone until its next look on io returns, and a KEEP saves at that same path.
                    if (row != Before.FRIEND_EXPIRED) assertNotNull(name, files.playableNow(camp.hash))

                    // Get <name>'s copy during the Camp, answered with the same file.
                    if (ask) {
                        now = 3_000
                        assertTrue(name, files.getCopy(juniper.id, lantern))
                        now = 4_000
                        files.received(juniper, Message.Share("m-ask-$n", 4_000, Card(CardKind.SONG, listOf(lantern), file = friendFile.copy(token = "t-ask-$n"))))
                        while (files.incoming.value[camp.fileId]?.stage in setOf(FileStage.WAITING, FileStage.RECEIVING)) delay(10)
                    }

                    files.ended()
                    while (files.incoming.value.values.any { it.temporary || it.card != null }) delay(10)
                    val end = files.incoming.value[camp.fileId]
                    when (after) {
                        After.AS_BEFORE -> assertEquals(name, card ?: before, end)
                        After.GONE -> assertNull(name, end)
                        After.FRIENDS, After.CAMPS -> {
                            assertEquals(name, FileStage.SAVED, end?.stage)
                            assertEquals(name, if (after == After.FRIENDS) juniper.id else null, end?.friendId)
                            assertFalse(name, end!!.temporary)
                            assertTrue(name, File(end.saved!!).isFile)
                        }
                    }
                    assertEquals(name, saves, receiver.phone.saves.size)
                    // The friend's token is given back once the card no longer needs it, never while it does.
                    if (card?.file?.token != null) {
                        if (after == After.FRIENDS) withTimeoutOrNull(5_000) { while (synchronized(server) { "t-card-$n" !in server.files.getValue(camp.fileId).acked }) delay(10) }
                        assertEquals(name, after == After.FRIENDS, synchronized(server) { "t-card-$n" in server.files.getValue(camp.fileId).acked })
                    }
                    if (ask) {
                        withTimeoutOrNull(5_000) { while (synchronized(server) { "t-ask-$n" !in server.files.getValue(camp.fileId).acked }) delay(10) }
                        assertTrue(name, synchronized(server) { "t-ask-$n" in server.files.getValue(camp.fileId).acked })
                    }
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a friend's card a Camp holds comes back as it was when KJB is stopped mid-Camp and starts again (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 62)
                server.files.getValue(camp.fileId).tokens += listOf("t-other", "t-card", "t-camp")
                val receiver = Side("restart", server, listOf(juniper))
                // A friend's card left on the server: auto download off, so a Camp end leaves it so.
                receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                val held = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(listOf(held))
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                withTimeoutOrNull(5_000) { while (files.cards.value[camp.fileId] != held) delay(10) }
                assertEquals(held, files.cards.value[camp.fileId])
                // KJB stopped before the Camp ended: the next start puts the card back, its token still the card's.
                val again = receiver.files(scope, windowRecords = 8)
                again.start()
                assertEquals(held, again.incoming.value[camp.fileId])
                assertFalse("t-card" in server.files.getValue(camp.fileId).acked)
                assertEquals(emptyList<String>(), File(receiver.root, "camp").list().orEmpty().toList())
                assertEquals(emptyList<String>(), receiver.phone.saves)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a saved song's file is looked at once every few seconds however often the follower asks, and at once when Camp decides (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (kept) = campFiles(server, scope, 67)
                server.files.getValue(kept.fileId).tokens += "t-other"
                val receiver = Side("receiver", server, listOf(juniper))
                val io = StandardTestDispatcher()
                val files = receiver.files(scope, windowRecords = 8, io = io, lookMs = 60_000)
                files.fetch(kept, CampFetch.KEEP)
                while (files.incoming.value[kept.fileId]?.stage != FileStage.SAVED) delay(10)
                // The book's lock: after the write that showed it saved, and the look that write queued.
                files.putIncoming(files.incoming.value.values.toList())
                io.scheduler.advanceUntilIdle()
                val saved = files.incoming.value.getValue(kept.fileId).saved!!
                assertEquals(SongRef(saved), files.playable(kept.hash))
                assertTrue(File(saved).delete())
                // The follower's step, every 500 ms: its last look is fresh, so none is queued (Opus P3-3).
                repeat(20) { assertEquals(SongRef(saved), files.playable(kept.hash)) }
                io.scheduler.advanceUntilIdle()
                assertEquals(SongRef(saved), files.playable(kept.hash))
                // What Camp decides once on looks now, off the caller's thread.
                val now = async { files.playableNow(kept.hash) }
                while (!now.isCompleted) {
                    io.scheduler.advanceUntilIdle()
                    delay(1)
                }
                assertNull(now.await())
                assertNull(files.playable(kept.hash))
                // Saved again at that path: seen once its look is old, never looked at again on each book write (Grok review).
                File(saved).writeText("audio")
                val other = "F-other".padEnd(22, 'x')
                files.putIncoming(files.incoming.value.values.toList() + IncomingFile(other, juniper.id, lantern, kept.copy(fileId = other, campId = null), FileStage.EXPIRED, at = 900))
                io.scheduler.advanceUntilIdle()
                assertNull(files.playable(kept.hash))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks tapped as a Camp takes that card's file never stops the Camp's download (c5, Opus P3-2)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 63)
                server.files.getValue(camp.fileId).tokens += listOf("t-other", "t-card", "t-camp")
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(listOf(IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.OTHER_COPY, at = 900)))
                // The Camp's card comes while No thanks waits on the server.
                server.beforeAck = {
                    if (server.calls.none { it.startsWith("ack") }) {
                        files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                        delay(300)
                    }
                }
                assertTrue(files.decline(camp.fileId))
                while (files.incoming.value[camp.fileId]?.stage != FileStage.SAVED) delay(10)
                val entry = files.incoming.value.getValue(camp.fileId)
                assertTrue(entry.temporary)
                assertNull("No thanks came first: no card to come back", entry.card)
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                files.ended()
                while (files.incoming.value[camp.fileId] != null) delay(10)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks or Download on a friend's card a Camp holds answers that card, and the Camp's copy plays on (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (asked, held) = campFiles(server, scope, 64, 65)
                listOf(asked, held).forEach { server.files.getValue(it.fileId).tokens += listOf("t-other", "t-card", "t-camp") }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(
                    listOf(
                        IncomingFile(asked.fileId, juniper.id, lantern, asked.copy(campId = null, token = "t-card"), FileStage.OTHER_COPY, at = 900),
                        IncomingFile(held.fileId, juniper.id, lantern, held.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900),
                    ),
                )
                listOf(asked, held).forEach { files.fetch(it.copy(token = "t-camp"), CampFetch.TEMPORARY) }
                while (listOf(asked, held).any { files.incoming.value[it.fileId]?.let { row -> row.stage == FileStage.SAVED && row.temporary } != true }) delay(10)
                withTimeoutOrNull(5_000) { while (files.cards.value[asked.fileId]?.stage != FileStage.OTHER_COPY) delay(10) }
                assertEquals(FileStage.OTHER_COPY, files.cards.value[asked.fileId]?.stage)
                assertFalse("t-card" in server.files.getValue(asked.fileId).acked)

                // No thanks: the card goes and gives back its token; the Camp's copy still plays.
                assertTrue(files.decline(asked.fileId))
                assertNull(files.incoming.value.getValue(asked.fileId).card)
                assertTrue("t-card" in server.files.getValue(asked.fileId).acked)
                assertEquals(SongRef("kjbfile://${asked.fileId}"), files.playable(asked.hash))
                // Download: the Camp's copy is the card's own, in the library, its token given back.
                files.download(held.fileId)
                val kept = files.incoming.value.getValue(held.fileId)
                assertEquals(juniper.id, kept.friendId)
                assertFalse(kept.temporary)
                assertNull(kept.card)
                assertEquals(listOf(kept.saved), receiver.phone.saves)
                assertTrue("t-card" in server.files.getValue(held.fileId).acked)

                files.ended()
                while (files.incoming.value[asked.fileId] != null) delay(10)
                assertEquals(kept, files.incoming.value[held.fileId])
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks on a card whose part a Camp plays keeps that part for it till the Camp ends (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 68)
                server.files.getValue(camp.fileId).tokens += listOf("t-other", "t-card")
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card"))))
                // Another version of the song came meanwhile: theirs is asked about, all of it here.
                receiver.phone.library += receiver.song(Random(69).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertEquals(FileStep.FAILED, files.receive(camp.fileId))
                assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(camp.fileId).stage)
                // A Camp plays it from that part.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                withTimeoutOrNull(5_000) { while (files.cards.value[camp.fileId]?.stage != FileStage.OTHER_COPY) delay(10) }
                assertEquals("the card asks", FileStage.OTHER_COPY, files.cards.value[camp.fileId]?.stage)

                assertTrue(files.decline(camp.fileId))
                assertTrue("t-card" in server.files.getValue(camp.fileId).acked)
                withTimeoutOrNull(5_000) { while (files.cards.value.values.any { it.friendId == juniper.id }) delay(10) }
                assertNull("the card goes", files.cards.value.values.firstOrNull { it.friendId == juniper.id })
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                assertNotNull(files.source(camp.fileId))

                files.ended()
                while (files.incoming.value[camp.fileId] != null) delay(10)
                assertNull(files.playable(camp.hash))
                // Its part goes once the Camp end's change is written.
                withTimeoutOrNull(10_000) { while (receiver.dir.list().orEmpty().any { it.startsWith(camp.fileId) }) delay(10) }
                assertEquals(emptyList<String>(), receiver.dir.list().orEmpty().filter { it.startsWith(camp.fileId) })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp song streamed on a full disk never gives back the token a friend's card still needs (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 66)
                server.files.getValue(camp.fileId).tokens += "t-same"
                val receiver = Side("receiver", server, listOf(juniper))
                receiver.phone.room = false
                val files = receiver.files(scope, windowRecords = 8)
                val held = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-same"), FileStage.HELD, at = 900)
                files.putIncoming(listOf(held))
                files.fetch(camp.copy(token = "t-same"), CampFetch.STREAM)
                while (files.playable(camp.hash) == null) delay(10)
                val source = files.source(camp.fileId)!!
                val read = ByteArray(camp.size.toInt())
                var at = 0
                while (at < read.size) at += source.read(at.toLong(), read, at, minOf(10_000, read.size - at))
                files.played(camp.hash)
                // The stream's close and ack run off the caller's thread: given that time.
                delay(500)
                assertFalse("t-same" in server.files.getValue(camp.fileId).acked)
                assertEquals(held, files.incoming.value[camp.fileId])
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp ending while it downloads a friend's card's file puts that card back as it was, never failed (c5, Grok review)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 70)
                server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-camp")
                val receiver = Side("receiver", server, listOf(juniper))
                // A friend's card left on the server: auto download off, so a Camp end leaves it so.
                receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                val files = receiver.files(scope, windowRecords = 8)
                val held = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)
                files.putIncoming(listOf(held))
                // The Camp's download held in its first GET till the Camp is over.
                server.holdGet = { if (server.gets.isEmpty()) go.await() }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (server.calls.none { it == "download" }) delay(10)
                files.ended()
                while (files.incoming.value[camp.fileId] != held) delay(10)
                go.complete(Unit)
                // Its download stops there: the card stays as it was.
                delay(500)
                assertEquals(held, files.incoming.value[camp.fileId])
                assertFalse("t-card" in server.files.getValue(camp.fileId).acked)
            }
        } finally {
            go.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `their file come again for Get a copy, then the Camp ending before the Camp's copy lands, lands it as theirs and gives back every token (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 75)
                server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-camp", "t-ask")
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(listOf(IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)))
                server.holdGet = { if (server.gets.isEmpty()) go.await() }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (server.calls.none { it == "download" }) delay(10)
                assertTrue(files.getCopy(juniper.id, lantern))
                files.received(juniper, Message.Share("m-ask", 1_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-ask"))))
                files.ended()
                while (files.incoming.value[camp.fileId]?.friendId != juniper.id) delay(10)
                go.complete(Unit)
                while (files.incoming.value[camp.fileId]?.stage != FileStage.SAVED) delay(10)
                val row = files.incoming.value.getValue(camp.fileId)
                assertFalse(row.temporary)
                assertNull(row.card)
                assertNull(row.file.token)
                assertEquals(listOf(row.saved), receiver.phone.saves)
                assertTrue(server.files.getValue(camp.fileId).acked.containsAll(listOf("t-card", "t-camp", "t-ask")))
            }
        } finally {
            go.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `KJB stopped as a Camp's copy of a friend's card is saved finds that copy as the card's own at the next start (c5, critique 3)`() = runBlocking {
        // KJB stopped there: the landing's run ends with it, never reported to the next test.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 76)
                server.files.getValue(camp.fileId).tokens += listOf("t-other", "t-card", "t-camp")
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(listOf(IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)))
                receiver.phone.afterSave = { throw IllegalStateException("stopped") }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                while (receiver.phone.saves.isEmpty()) delay(10)
                delay(200)
                receiver.phone.afterSave = {}

                val again = receiver.files(scope, windowRecords = 8)
                again.start()
                val row = again.incoming.value.getValue(camp.fileId)
                assertEquals(juniper.id, row.friendId)
                assertNull(row.card)
                assertEquals(receiver.phone.saves.single(), row.saved)
                assertTrue("t-camp" in server.files.getValue(camp.fileId).acked)
                assertEquals(FileStep.DONE, again.receive(camp.fileId))
                val saved = again.incoming.value.getValue(camp.fileId)
                assertEquals(FileStage.SAVED, saved.stage)
                assertEquals("one copy", 1, receiver.phone.saves.size)
                assertTrue("t-card" in server.files.getValue(camp.fileId).acked)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `KJB stopped, or the answer lost, at the card's ack as a Camp's copy of a friend's card lands kept, had or shared too, gives that token back at the next start (c5)`() = runBlocking {
        // KJB stopped there: the landing's run ends with it, never reported to the next test.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                listOf("kept", "had", "kept, shared", "had, shared").flatMap { kind -> listOf("stopped", "lost").map { kind to it } }.forEachIndexed { n, (kind, how) ->
                    val case = "$kind, $how"
                    val server = FakeFiles { 1_000L }
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    // This run's own scope, over at the next start.
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
                    val files = receiver.files(run, windowRecords = 8)
                    // The friend who sent the card granted the Camp's copy too: one token for both.
                    val campToken = if ("shared" in kind) "t-card" else "t-camp"
                    val camp = heldCard(server, scope, 77 + n, files, campToken)
                    // The same audio here under its own tags: nothing saved, this phone's copy is the card's.
                    val own = if (kind.startsWith("had")) receiver.song("TAG|Track 07|".toByteArray() + Random(77 + n).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99), at = "Music/Rips/Paper Lantern.mp3").also { receiver.phone.library += it } else null
                    val atAck = CompletableDeferred<IncomingFile?>()
                    server.afterAck = { token ->
                        if (token != "t-card" || atAck.isCompleted) true else {
                            atAck.complete(files.incoming.value[camp.fileId])
                            if (how == "stopped") throw IllegalStateException("stopped")
                            false
                        }
                    }
                    files.fetch(camp.copy(token = campToken), CampFetch.KEEP)
                    withTimeoutOrNull(10_000) { atAck.await() }
                    // Download waits for the file's lock, which the landing holds: over once it returns.
                    files.download(camp.fileId)
                    server.afterAck = { true }
                    // At the card's ack the book already says kept, the card gone and its token in the row's slot.
                    val row = if (atAck.isCompleted) atAck.await() else null
                    assertEquals(case, FileStage.SAVED, row?.stage)
                    assertEquals(case, false, row?.temporary)
                    assertNull(case, row?.card)
                    assertEquals(case, "t-card", row?.file?.token)
                    assertEquals(case, own?.path ?: receiver.phone.saves.single(), row?.saved)

                    // The next start: the job that gives that token back (on any network), as the job runs it.
                    run.coroutineContext.job.cancelAndJoin()
                    receiver.phone.receives.clear()
                    val next = receiver.files(scope, windowRecords = 8).also { it.start() }
                    assertTrue(case, camp.fileId to false in receiver.phone.receives)
                    assertEquals(case, FileStep.DONE, next.receive(camp.fileId))
                    val after = next.incoming.value.getValue(camp.fileId)
                    assertEquals(case, FileStage.SAVED, after.stage)
                    assertNull("$case: the slot cleared once acked", after.file.token)
                    assertEquals(case, juniper.id, after.friendId)
                    assertEquals("$case: one copy", if (own != null) 0 else 1, receiver.phone.saves.size)
                    assertEquals(case, listOf(campToken, "t-card").distinct(), server.ackTokens.toList())
                    assertFalse("$case: the server let the file go", camp.fileId in server.files)
                    assertTrue("$case: never expired", next.incoming.value.values.none { it.stage == FileStage.EXPIRED })
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `KJB stopped, or the answer lost, at the card's ack as Save keeps a Camp's copy of a friend's card, had or shared too, gives that token back at the next start (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                listOf("saved", "had", "saved, shared", "had, shared").flatMap { kind -> listOf("stopped", "lost").map { kind to it } }.forEachIndexed { n, (kind, how) ->
                    val case = "$kind, $how"
                    val server = FakeFiles { 1_000L }
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
                    val files = receiver.files(run, windowRecords = 8)
                    // The friend who sent the card granted the Camp's copy too: one token for both.
                    val campToken = if ("shared" in kind) "t-card" else "t-camp"
                    val camp = heldCard(server, scope, 81 + n, files, campToken)
                    val own = if (kind.startsWith("had")) receiver.song("TAG|Track 07|".toByteArray() + Random(81 + n).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99), at = "Music/Rips/Paper Lantern.mp3").also { receiver.phone.library += it } else null
                    files.fetch(camp.copy(token = campToken), CampFetch.TEMPORARY)
                    while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                    val atAck = CompletableDeferred<IncomingFile?>()
                    server.afterAck = { token ->
                        if (token != "t-card" || atAck.isCompleted) true else {
                            atAck.complete(files.incoming.value[camp.fileId])
                            if (how == "stopped") throw IllegalStateException("stopped")
                            false
                        }
                    }
                    val answer = runCatching { files.keep(camp.fileId) }
                    server.afterAck = { true }
                    if (how == "stopped") assertTrue(case, answer.isFailure) else assertEquals(case, if (own != null) KeepAnswer.HAD else KeepAnswer.SAVED, answer.getOrNull())
                    val row = if (atAck.isCompleted) atAck.await() else null
                    assertEquals(case, FileStage.SAVED, row?.stage)
                    assertEquals(case, false, row?.temporary)
                    assertNull(case, row?.card)
                    assertEquals(case, "t-card", row?.file?.token)
                    assertEquals(case, own?.path ?: receiver.phone.saves.single(), row?.saved)

                    run.coroutineContext.job.cancelAndJoin()
                    receiver.phone.receives.clear()
                    val next = receiver.files(scope, windowRecords = 8).also { it.start() }
                    assertTrue(case, camp.fileId to false in receiver.phone.receives)
                    assertEquals(case, FileStep.DONE, next.receive(camp.fileId))
                    val after = next.incoming.value.getValue(camp.fileId)
                    assertEquals(case, FileStage.SAVED, after.stage)
                    assertNull("$case: the slot cleared once acked", after.file.token)
                    assertEquals(case, juniper.id, after.friendId)
                    assertEquals("$case: one copy", if (own != null) 0 else 1, receiver.phone.saves.size)
                    assertEquals(case, listOf(campToken, "t-card").distinct(), server.ackTokens.toList())
                    assertFalse("$case: the server let the file go", camp.fileId in server.files)
                    assertTrue("$case: never expired", next.incoming.value.values.none { it.stage == FileStage.EXPIRED })
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Save of a Camp's copy of a friend's card still coming leaves the card its token, and with the Camp over the card's own download lands it once (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val camp = heldCard(server, scope, 85, files)
                val reached = CompletableDeferred<Unit>()
                val go = CompletableDeferred<Unit>()
                server.holdGet = {
                    reached.complete(Unit)
                    go.await()
                }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                reached.await()
                assertEquals(KeepAnswer.SAVED, files.keep(camp.fileId))
                val kept = files.incoming.value.getValue(camp.fileId)
                assertFalse(kept.temporary)
                assertEquals("the card still held, to be landed", FileStage.WAITING, kept.card?.stage)
                assertTrue("nothing acked yet", server.ackTokens.isEmpty())

                // The Camp ends mid-download: the card's own download goes on.
                files.ended()
                while (files.incoming.value[camp.fileId]?.file?.campId != null) delay(10)
                go.complete(Unit)
                while (files.incoming.value[camp.fileId]?.stage != FileStage.SAVED) delay(10)
                val row = files.incoming.value.getValue(camp.fileId)
                assertEquals(juniper.id, row.friendId)
                assertNull(row.file.token)
                assertEquals("one copy", listOf(row.saved), receiver.phone.saves.toList())
                assertEquals(listOf("t-camp", "t-card"), server.ackTokens.toList())
                assertFalse("the server let the file go", camp.fileId in server.files)
                assertTrue("never expired", files.incoming.value.values.none { it.stage == FileStage.EXPIRED })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Download of a friend's card a Camp holds, not saved, puts the card back as it was, and Download again saves it (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val camp = heldCard(server, scope, 86, files)
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                receiver.phone.saveFails = true
                files.download(camp.fileId)
                val held = files.incoming.value.getValue(camp.fileId)
                assertEquals("the card as it was", FileStage.HELD, held.card?.stage)
                assertTrue(held.temporary)
                assertFalse("t-card" in server.ackTokens)

                receiver.phone.saveFails = false
                files.download(camp.fileId)
                assertEquals(listOf("t-camp", "t-card"), server.ackTokens.toList())
                receiver.phone.receives.clear()
                val next = receiver.files(scope, windowRecords = 8).also { it.start() }
                val row = next.incoming.value.getValue(camp.fileId)
                assertEquals(FileStage.SAVED, row.stage)
                assertNull(row.card)
                assertNull("the slot cleared once acked", row.file.token)
                assertEquals("one copy", listOf(row.saved), receiver.phone.saves.toList())
                assertTrue("nothing left to give back", receiver.phone.receives.isEmpty())
                assertFalse(camp.fileId in server.files)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `The job waiting on a landing whose card's ack got no answer tries again in the same run, a Camp end between too, and gives that token back (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val camp = heldCard(server, scope, 91, files)
                val reached = CompletableDeferred<Unit>()
                val go = CompletableDeferred<Unit>()
                server.holdGet = {
                    reached.complete(Unit)
                    go.await()
                }
                // The card's first ack: put down, its answer lost.
                val lost = AtomicBoolean(false)
                server.afterAck = { token -> token != "t-card" || !lost.compareAndSet(false, true) }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                reached.await()
                // The job queued for it, run while the landing's download holds the file: it waits for that landing. UNDISPATCHED
                // puts it at that wait before go lets the download on, with no hook in SongFiles for it.
                val job = scope.async(start = CoroutineStart.UNDISPATCHED) { files.receive(camp.fileId) }
                go.complete(Unit)
                assertEquals("tried again, its slot still filled", FileStep.RETRY, job.await())
                assertEquals("t-card", files.incoming.value.getValue(camp.fileId).file.token)

                // A Camp end meanwhile leaves the kept row and its slot alone: KJB coming to the front queues it too. Its pass is
                // over once it cleared the Camp's folder.
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                files.ended()
                while (mark.exists()) delay(10)
                assertEquals("t-card", files.incoming.value.getValue(camp.fileId).file.token)
                receiver.phone.receives.clear()
                files.resume()
                assertTrue(camp.fileId to false in receiver.phone.receives)
                assertEquals("the job tried again", FileStep.DONE, files.receive(camp.fileId))
                val row = files.incoming.value.getValue(camp.fileId)
                assertEquals(FileStage.SAVED, row.stage)
                assertNull("the slot cleared once acked", row.file.token)
                assertEquals("one copy", listOf(row.saved), receiver.phone.saves.toList())
                assertEquals(listOf("t-camp", "t-card"), server.ackTokens.toList())
                assertFalse(camp.fileId in server.files)
                assertTrue(files.incoming.value.values.none { it.stage == FileStage.EXPIRED })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks stands once tapped, its token given back at the next start when its ack was stopped or got no answer (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                listOf("stopped after it", "answer lost", "stopped", "no answer").forEachIndexed { n, how ->
                    val server = FakeFiles { 1_000L }
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    receiver.phone.library += receiver.song(Random(130 + n).nextBytes(180_000), at = "Music/Rips/Paper Lantern.mp3")
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
                    val files = receiver.files(run)
                    val (fileId, card) = sent(server, Random(140 + n).nextBytes(200_000), scope)
                    files.received(juniper, Message.Share("m1", 2_000, card))
                    assertEquals(how, FileStage.OTHER_COPY, files.incoming.value.getValue(fileId).stage)
                    val token = checkNotNull(card.file?.token)
                    when (how) {
                        "stopped after it" -> server.afterAck = { throw IllegalStateException("stopped") }
                        "answer lost" -> server.afterAck = { false }
                        else -> server.missAck(token, stopped = how == "stopped")
                    }
                    runCatching { files.decline(fileId) }
                    server.afterAck = { true }
                    run.coroutineContext.job.cancelAndJoin()

                    val next = receiver.files(scope).also { it.start() }
                    assertNull("$how: No thanks stands", next.incoming.value[fileId])
                    assertTrue(how, token in server.ackTokens)
                    assertFalse("$how: the server let it go", fileId in server.files)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks on a card a Camp holds gives its token back at the next start when that ack never went (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                listOf("stopped", "no answer").forEachIndexed { n, how ->
                    val server = FakeFiles { 1_000L }
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
                    val files = receiver.files(run, windowRecords = 8)
                    val camp = campFiles(server, scope, 150 + n).single()
                    server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-camp")
                    files.putIncoming(listOf(IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.OTHER_COPY, at = 900)))
                    files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                    while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                    val missed = server.missAck("t-card", stopped = how == "stopped")
                    runCatching { files.decline(camp.fileId) }
                    withTimeoutOrNull(10_000) { missed.await() }
                    assertNull(how, files.incoming.value.getValue(camp.fileId).card)
                    run.coroutineContext.job.cancelAndJoin()

                    receiver.files(scope, windowRecords = 8).start()
                    assertTrue(how, "t-card" in server.ackTokens)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `The Camp's own token a start or a Camp end lets go is given back at the next start when that ack never went (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                listOf("start", "Camp end").flatMap { at -> listOf("stopped", "no answer").map { at to it } }.forEachIndexed { n, (at, how) ->
                    val case = "$at, $how"
                    val server = FakeFiles { 1_000L }
                    val camp = campFiles(server, scope, 160 + n).single()
                    server.files.getValue(camp.fileId).tokens.run {
                        clear()
                        addAll(listOf("t-card", "t-camp"))
                    }
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    // Left on the server till Download: the Camp's end leaves it held.
                    receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
                    val files = receiver.files(run, windowRecords = 8)
                    val card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)
                    files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), at = 900, temporary = true, card = card)))
                    val missed = server.missAck("t-camp", stopped = how == "stopped")
                    if (at == "start") {
                        run.coroutineContext.job.cancelAndJoin()
                        runCatching { receiver.files(scope, windowRecords = 8).start() }
                    } else {
                        files.ended()
                    }
                    withTimeoutOrNull(10_000) { missed.await() }
                    run.coroutineContext.job.cancelAndJoin()

                    val next = receiver.files(scope, windowRecords = 8).also { it.start() }
                    assertEquals(case, FileStage.HELD, next.incoming.value.getValue(camp.fileId).stage)
                    assertEquals(case, listOf("t-camp"), server.ackTokens.toList())
                    assertTrue("$case: the card's token still owed", camp.fileId in server.files)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A Camp taking over a row gives its old token back at the next start when that ack never went (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                listOf("stopped", "no answer").forEachIndexed { n, how ->
                    val server = FakeFiles { 1_000L }
                    val camp = campFiles(server, scope, 170 + n).single()
                    server.files.getValue(camp.fileId).tokens += listOf("t-old", "t-new")
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
                    val files = receiver.files(run, windowRecords = 8)
                    // An earlier Camp's copy kept that found no room.
                    files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-old"), FileStage.NO_ROOM, at = 900)))
                    val missed = server.missAck("t-old", stopped = how == "stopped")
                    files.fetch(camp.copy(token = "t-new"), CampFetch.KEEP)
                    withTimeoutOrNull(10_000) { missed.await() }
                    run.coroutineContext.job.cancelAndJoin()

                    receiver.files(scope, windowRecords = 8).start()
                    assertTrue(how, "t-old" in server.ackTokens)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A card sent again, taken or not, gives the token let go back at the next start when that ack never went (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                listOf("taken", "not taken").flatMap { kind -> listOf("stopped", "no answer").map { kind to it } }.forEachIndexed { n, (kind, how) ->
                    val case = "$kind, $how"
                    val server = FakeFiles { 1_000L }
                    var now = 1_000L
                    val receiver = Side("receiver-$n", server, listOf(juniper), clock = { now })
                    receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
                    val files = receiver.files(run)
                    val (fileId, card) = sent(server, Random(175 + n).nextBytes(200_000), scope)
                    server.files.getValue(fileId).tokens += "t-again"
                    files.received(juniper, Message.Share("m1", 2_000, card))
                    assertEquals(case, FileStage.HELD, files.incoming.value.getValue(fileId).stage)
                    now = 2_000L
                    if (kind == "taken") assertTrue(files.getCopy(juniper.id, lantern))
                    val dropped = if (kind == "taken") checkNotNull(card.file?.token) else "t-again"
                    val missed = server.missAck(dropped, stopped = how == "stopped")
                    runCatching { files.received(juniper, Message.Share("m2", 3_000, card.copy(file = card.file?.copy(token = "t-again")))) }
                    withTimeoutOrNull(10_000) { missed.await() }
                    run.coroutineContext.job.cancelAndJoin()

                    receiver.files(scope).start()
                    assertTrue(case, dropped in server.ackTokens)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A song streamed through a window gives its token back at the next start when that ack never went (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                listOf("stopped", "no answer").forEachIndexed { n, how ->
                    val server = FakeFiles { 1_000L }
                    val file = campFiles(server, scope, 180 + n).single()
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
                    val files = receiver.files(run, windowRecords = 8)
                    files.fetch(file, CampFetch.STREAM)
                    while (files.playable(file.hash) == null) delay(10)
                    val source = checkNotNull(files.source(file.fileId))
                    val read = ByteArray(source.size.toInt())
                    var at = 0
                    while (at < read.size) at += source.read(at.toLong(), read, at, minOf(10_000, read.size - at)).also { assertTrue(it > 0) }
                    val missed = server.missAck(checkNotNull(file.token), stopped = how == "stopped")
                    files.played(file.hash)
                    withTimeoutOrNull(10_000) { missed.await() }
                    run.coroutineContext.job.cancelAndJoin()

                    receiver.files(scope, windowRecords = 8).start()
                    assertTrue(how, file.token in server.ackTokens)
                    assertFalse("$how: the server let it go", file.fileId in server.files)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A card sent again as a Camp's copy of it lands kept puts its own token in the slot (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                listOf("download", "save").forEachIndexed { n, where ->
                    val server = FakeFiles { 1_000L }
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
                    val files = receiver.files(run, windowRecords = 8)
                    val camp = heldCard(server, scope, 185 + n, files)
                    server.files.getValue(camp.fileId).tokens += "t-card2"
                    assertTrue(files.getCopy(juniper.id, lantern))
                    // Sent again with another token (received() takes no landing lock): in the book before this goes on.
                    val again = AtomicBoolean(true)
                    val sendAgain: suspend () -> Unit = {
                        if (again.compareAndSet(true, false)) {
                            run.launch { files.received(juniper, Message.Share("m2", 3_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2")))) }
                            while (files.incoming.value[camp.fileId]?.card?.file?.token != "t-card2") delay(10)
                        }
                    }
                    if (where == "download") server.holdGet = { sendAgain() } else receiver.phone.beforeMove = { runBlocking { sendAgain() } }
                    val missed = server.missAck("t-card2", stopped = true)
                    files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                    withTimeoutOrNull(10_000) { missed.await() }
                    run.coroutineContext.job.cancelAndJoin()

                    val next = receiver.files(scope, windowRecords = 8).also { it.start() }
                    assertEquals(where, "t-card2", next.incoming.value.getValue(camp.fileId).file.token)
                    assertEquals(where, FileStep.DONE, next.receive(camp.fileId))
                    assertTrue(where, "t-card2" in server.ackTokens)
                    assertFalse("$where: the server let it go", camp.fileId in server.files)
                    assertEquals("$where: one copy", 1, receiver.phone.saves.size)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A card sent again as Save keeps a Camp's copy of it puts its own token in the slot (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val camp = heldCard(server, scope, 188, files)
                server.files.getValue(camp.fileId).tokens += "t-card2"
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                assertTrue(files.getCopy(juniper.id, lantern))
                val again = AtomicBoolean(true)
                receiver.phone.beforeMove = {
                    if (again.compareAndSet(true, false)) runBlocking {
                        scope.launch { files.received(juniper, Message.Share("m2", 3_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2")))) }
                        while (files.incoming.value[camp.fileId]?.card?.file?.token != "t-card2") delay(10)
                    }
                }
                assertEquals(KeepAnswer.SAVED, files.keep(camp.fileId))
                val row = files.incoming.value.getValue(camp.fileId)
                assertNull("the slot cleared once acked", row.file.token)
                assertTrue("t-card2" in server.ackTokens)
                assertFalse("the server let it go", camp.fileId in server.files)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Download on a card a Camp holds with the library not read is left for Download, which saves it later (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val camp = heldCard(server, scope, 190, files)
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                receiver.phone.unreadable = true
                files.download(camp.fileId)
                assertEquals("left for Download", FileStage.HELD, files.incoming.value.getValue(camp.fileId).card?.stage)

                receiver.phone.unreadable = false
                files.download(camp.fileId)
                val row = files.incoming.value.getValue(camp.fileId)
                assertEquals(FileStage.SAVED, row.stage)
                assertFalse(row.temporary)
                assertNull(row.card)
                assertEquals("one copy", listOf(row.saved), receiver.phone.saves.toList())
                assertFalse("the server let it go", camp.fileId in server.files)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A card a Camp held, asked for or with auto download on, is fetched as the Camp ends or at the next start (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                listOf("asked for", "auto download", "neither").flatMap { kind -> listOf("Camp end", "start").map { kind to it } }.forEachIndexed { n, (kind, at) ->
                    val case = "$kind, $at"
                    val server = FakeFiles { 1_000L }
                    val camp = campFiles(server, scope, 192 + n).single()
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    receiver.phone.receivedSongs = if (kind == "auto download") ReceivedSongs.ALWAYS_KEEP else ReceivedSongs.ASK_FIRST
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                    val files = receiver.files(run, windowRecords = 8)
                    // Held as it came with auto download off and not asked for, or put back so by a Download not saved.
                    val card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900, yes = kind == "asked for")
                    files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), at = 900, temporary = true, card = card)))
                    val after = if (at == "Camp end") {
                        val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                        files.ended()
                        while (mark.exists()) delay(10)
                        files
                    } else {
                        run.coroutineContext.job.cancelAndJoin()
                        receiver.files(scope, windowRecords = 8).also { it.start() }
                    }
                    val fetched = kind != "neither"
                    assertEquals(case, if (fetched) FileStage.WAITING else FileStage.HELD, after.incoming.value.getValue(camp.fileId).stage)
                    assertEquals(case, fetched, receiver.phone.receives.any { it.first == camp.fileId })
                    run.cancel()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `An owed token for an ended file counts as given back, an expired one goes unasked, an old book reads (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                listOf("ended on the server", "past its end").forEachIndexed { n, kind ->
                    val server = FakeFiles { 1_000L }
                    var now = 1_000L
                    val receiver = Side("receiver-$n", server, listOf(juniper), clock = { now })
                    receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
                    val files = receiver.files(run)
                    val (fileId, card) = sent(server, Random(200 + n).nextBytes(200_000), scope)
                    server.files.getValue(fileId).tokens += "t-again"
                    files.received(juniper, Message.Share("m1", 2_000, card))
                    // The card sent again, not taken: its token owed, its ack with no answer.
                    val missed = server.missAck("t-again", stopped = false)
                    files.received(juniper, Message.Share("m2", 3_000, card.copy(file = card.file?.copy(token = "t-again"))))
                    withTimeoutOrNull(10_000) { missed.await() }
                    run.coroutineContext.job.cancelAndJoin()
                    if (kind == "ended on the server") server.expire() else now = checkNotNull(card.file).expiresAt + 1
                    val acks = { server.calls.count { it == "ack $fileId" } }
                    val before = acks()
                    assertEquals("$kind: on the book", 1, receiver.owed().size)

                    receiver.files(scope).start()
                    assertEquals(kind, if (kind == "ended on the server") before + 1 else before, acks())
                    assertEquals("$kind: off the book", 0, receiver.owed().size)
                    receiver.files(scope).start()
                    assertEquals("$kind: never asked again", if (kind == "ended on the server") before + 1 else before, acks())
                }

                // A book written before owed acks were: read as it was.
                val server = FakeFiles { 1_000L }
                val receiver = Side("receiver-old", server, listOf(juniper))
                val (fileId, card) = sent(server, Random(210).nextBytes(200_000), scope)
                receiver.files(scope).received(juniper, Message.Share("m1", 2_000, card))
                val book = File(receiver.root, "huddle-files.json")
                val json = Json.parseToJsonElement(book.readText()).jsonObject
                book.writeText(JsonObject(json - "owed").toString())
                assertEquals(FileStage.WAITING, receiver.files(scope).also { it.start() }.incoming.value.getValue(fileId).stage)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks on a card Huddle handed on stands with no answer, its token given back at the next start (c5, end to end)`() = runTest {
        val logs = ArrayList<JdbcHuddleLog>()
        try {
            val (wrenPhone, juniperPhone) = huddles(logs)
            val server = FakeFiles { 1_000L }
            val wren = Side("wren", server, listOf(juniper))
            wren.phone.library += wren.song(Random(220).nextBytes(180_000), at = "Music/Rips/Paper Lantern.mp3")
            val files = wren.files(backgroundScope)
            wrenPhone.plug(files)
            val (fileId, card) = sent(server, Random(221).nextBytes(200_000), backgroundScope)
            assertNotNull(juniperPhone.send(juniperPhone.state.first().friends.single().id, card))
            advanceTimeBy(Huddle.UNDO_MS + 1)
            assertTrue(wrenPhone.sync())
            assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(fileId).stage)

            server.missAck(checkNotNull(card.file?.token), stopped = false)
            assertTrue(files.decline(fileId))
            assertNull("No thanks stands", files.incoming.value[fileId])
            assertTrue("still on the server", fileId in server.files)
            wren.files(backgroundScope).start()
            assertFalse("the server let it go", fileId in server.files)
        } finally {
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A card Huddle handed on that a real Camp held is fetched as it ends with auto download turned on meanwhile, the Camp's token owed till answered (c5, end to end)`() = runTest {
        val logs = ArrayList<JdbcHuddleLog>()
        try {
            val (wrenPhone, juniperPhone) = huddles(logs)
            val server = FakeFiles { 1_000L }
            val wren = Side("wren", server, listOf(juniper))
            wren.phone.receivedSongs = ReceivedSongs.ASK_FIRST
            val files = wren.files(backgroundScope)
            wrenPhone.plug(files)
            val camp = Camp(campLink(wrenPhone), files, backgroundScope, ticks = { testScheduler.currentTime * 1_000_000 }, bootMs = { testScheduler.currentTime }).also(wrenPhone::plug)
            val (fileId, card) = sent(server, Random(222).nextBytes(200_000), backgroundScope)
            server.files.getValue(fileId).tokens += "t-camp"
            assertNotNull(juniperPhone.send(juniperPhone.state.first().friends.single().id, card))
            advanceTimeBy(Huddle.UNDO_MS + 1)
            assertTrue(wrenPhone.sync())
            assertEquals("left on the server", FileStage.HELD, files.incoming.value.getValue(fileId).stage)

            // Paper Lantern playing here: what a Camp starts from.
            camp.attach(object : CampPlayer {
                override suspend fun playing(): CampNow = CampNow(lantern, "h-lantern", 60_000, true, emptyList(), readMs = testScheduler.currentTime, queue = listOf(lantern to SongRef("Music/HG/Paper Lantern.mp3")))
                override suspend fun copy(song: CardSong, hash: String): CampCopy? = null
                override suspend fun campSong(song: SongRef): CampSong? = null
                override fun control(action: CampAction, positionMs: Long?) = Unit
                override fun playNext(songs: List<SongRef>, play: Boolean) = Unit
                override fun endWith(songs: List<SongRef>, theirs: Set<String>) = Unit
                override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) = Unit
                override fun waitingMove(): Pair<Long, Long?>? = null
                override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit
                override fun pick(hash: String, nth: Int) = Unit
                override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()
            })
            assertTrue(camp.start(wrenPhone.state.first().friends.map { it.id }, CampSettings()))
            val campId = checkNotNull(camp.view.value.campId)
            // The Camp's copy part way down as the Camp ends.
            val go = CompletableDeferred<Unit>()
            server.holdGet = { go.await() }
            files.fetch(checkNotNull(card.file).copy(campId = campId, token = "t-camp"), CampFetch.TEMPORARY)
            withContext(Dispatchers.IO) { withTimeoutOrNull(10_000) { while (files.incoming.value[fileId]?.card == null) delay(5) } }
            assertNotNull("the Camp holds the card", files.incoming.value[fileId]?.card)
            val missed = server.missAck("t-camp", stopped = false)
            wren.phone.receivedSongs = ReceivedSongs.ALWAYS_KEEP
            camp.end()
            withContext(Dispatchers.IO) { withTimeoutOrNull(10_000) { missed.await() } }
            withContext(Dispatchers.IO) { withTimeoutOrNull(10_000) { while (wren.phone.receives.none { it.first == fileId }) delay(5) } }
            assertEquals("fetched now", FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
            assertFalse("t-camp" in server.ackTokens)
            // That download goes on as the card's own, from the records here.
            go.complete(Unit)
            withContext(Dispatchers.IO) { withTimeoutOrNull(10_000) { while (files.incoming.value.getValue(fileId).stage != FileStage.SAVED) delay(5) } }
            assertEquals("landed as the card's own", FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
            assertEquals("one copy", 1, wren.phone.saves.size)

            wren.files(backgroundScope).start()
            assertTrue("given back at the next start", "t-camp" in server.ackTokens)
        } finally {
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `A Camp's song that comes while the book cannot be read lands once it can be, end to end`() = runTest {
        val logs = ArrayList<JdbcHuddleLog>()
        // On real time: while this waits for the disk, the test's own clock runs past the 15 minutes an empty Camp lasts.
        val live = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        fun boot() = System.nanoTime() / 1_000_000
        try {
            val (wrenPhone, juniperPhone) = huddles(logs)
            val server = FakeFiles { 1_000L }
            val wren = Side("wren", server, listOf(juniper))
            val book = File(wren.root, "huddle-files.json").apply { writeText("{}") }
            val unread = CompletableDeferred<Unit>()
            val files = wren.files(backgroundScope, log = { if ("unreadable" in it) unread.complete(Unit) })
            wrenPhone.plug(files)
            val camp = Camp(campLink(wrenPhone), files, live, ticks = System::nanoTime, bootMs = ::boot).also(wrenPhone::plug)
            val (fileId, card) = sent(server, Random(223).nextBytes(200_000), backgroundScope)
            camp.attach(object : CampPlayer {
                override suspend fun playing(): CampNow = CampNow(lantern, "h-lantern", 60_000, true, emptyList(), readMs = boot(), queue = listOf(lantern to SongRef("Music/HG/Paper Lantern.mp3")))
                override suspend fun copy(song: CardSong, hash: String): CampCopy? = null
                override suspend fun campSong(song: SongRef): CampSong? = null
                override fun control(action: CampAction, positionMs: Long?) = Unit
                override fun playNext(songs: List<SongRef>, play: Boolean) = Unit
                override fun endWith(songs: List<SongRef>, theirs: Set<String>) = Unit
                override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) = Unit
                override fun waitingMove(): Pair<Long, Long?>? = null
                override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit
                override fun pick(hash: String, nth: Int) = Unit
                override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()
            })
            assertTrue(camp.start(wrenPhone.state.first().friends.map { it.id }, CampSettings()))
            val campId = checkNotNull(camp.view.value.campId)

            assertTrue(book.setReadable(false))
            assertNotNull(juniperPhone.send(juniperPhone.state.first().friends.single().id, card.copy(file = checkNotNull(card.file).copy(campId = campId))))
            advanceTimeBy(Huddle.UNDO_MS + 1)
            assertTrue(wrenPhone.sync())
            assertNotNull("the fetch asked for the book", withContext(Dispatchers.IO) { withTimeoutOrNull(10_000) { unread.await() } })
            assertTrue("nothing here yet", files.incoming.value.isEmpty())
            assertTrue(book.setReadable(true))
            withContext(Dispatchers.IO) { withTimeoutOrNull(10_000) { while (files.incoming.value[fileId]?.stage != FileStage.SAVED) delay(5) } }
            assertEquals("the Camp goes on", CampPhase.HOSTING, camp.view.value.phase)
            assertEquals("the Camp's song landed", FileStage.SAVED, files.incoming.value[fileId]?.stage)
            assertEquals("one copy", 1, wren.phone.saves.size)
        } finally {
            // Both ended first: a sync still under way would write to a log that is closed.
            listOf(live, backgroundScope).forEach { it.coroutineContext.job.cancelAndJoin() }
            logs.forEach(JdbcHuddleLog::close)
        }
    }

    @Test
    fun `An owed token a Camp's fetch takes again, on a new row or one taken over, goes off the book unsent and its download lands (c5, council r1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                listOf("new row", "taken over").forEachIndexed { n, kind ->
                    val server = FakeFiles { 1_000L }
                    val file = campFiles(server, scope, 230 + n).single()
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    val files = receiver.files(scope, windowRecords = 8)
                    // Streamed on a full disk, its ack with no answer: its token owed.
                    files.fetch(file, CampFetch.STREAM)
                    withTimeoutOrNull(10_000) { while (files.playable(file.hash) == null) delay(10) }
                    val source = checkNotNull(files.source(file.fileId))
                    val read = ByteArray(source.size.toInt())
                    var at = 0
                    while (at < read.size) at += source.read(at.toLong(), read, at, minOf(10_000, read.size - at)).also { assertTrue(it > 0) }
                    val missed = server.missAck(checkNotNull(file.token), stopped = false)
                    files.played(file.hash)
                    withTimeoutOrNull(10_000) { missed.await() }
                    assertEquals("$kind: owed", listOf(file.token), receiver.owed())
                    // An earlier Camp's copy kept that found no room, with its own token.
                    if (kind == "taken over") {
                        server.files.getValue(file.fileId).tokens += "t-old"
                        files.putIncoming(listOf(IncomingFile(file.fileId, null, lantern, file.copy(token = "t-old"), FileStage.NO_ROOM, at = 900)))
                    }

                    // The host grants the same token again for a replay: kept this time, its download held part way.
                    val go = CompletableDeferred<Unit>()
                    server.holdGet = { go.await() }
                    files.fetch(file, CampFetch.KEEP)
                    withTimeoutOrNull(10_000) { while (files.incoming.value[file.fileId]?.let { it.stage in setOf(FileStage.WAITING, FileStage.RECEIVING) && it.file.token == file.token } != true) delay(10) }
                    assertEquals("$kind: a row holds it again", file.token, files.incoming.value[file.fileId]?.file?.token)
                    assertFalse("$kind: no longer owed", file.token in receiver.owed())
                    files.resume()
                    assertFalse("$kind: never acked", server.ackTokens.contains(file.token))
                    assertTrue("$kind: the file stays for the download", file.fileId in server.files)
                    go.complete(Unit)
                    withTimeoutOrNull(10_000) { while (files.incoming.value[file.fileId]?.stage != FileStage.SAVED) delay(10) }
                    assertEquals(kind, FileStage.SAVED, files.incoming.value[file.fileId]?.stage)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `An owed token a Camp streams again is never acked under that stream (c5, council r1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val file = campFiles(server, scope, 233).single()
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val readAll = suspend {
                    withTimeoutOrNull(10_000) { while (files.playable(file.hash) == null) delay(10) }
                    val source = checkNotNull(files.source(file.fileId))
                    val read = ByteArray(source.size.toInt())
                    var at = 0
                    while (at < read.size) at += source.read(at.toLong(), read, at, minOf(10_000, read.size - at)).also { assertTrue(it > 0) }
                }
                files.fetch(file, CampFetch.STREAM)
                readAll()
                val missed = server.missAck(checkNotNull(file.token), stopped = false)
                files.played(file.hash)
                withTimeoutOrNull(10_000) { missed.await() }

                // Streamed again with the same token, then KJB comes to the front.
                files.fetch(file, CampFetch.STREAM)
                files.resume()
                assertFalse("never acked under the stream", server.ackTokens.contains(file.token))
                assertTrue("the file stays for the stream", file.fileId in server.files)
                readAll()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `An owed token a card a Camp holds takes back while the owed acks go is never acked (c5, council r1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 248).single()
                server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-camp", "t1", "t2")
                val receiver = Side("receiver", server, listOf(juniper))
                receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                val files = receiver.files(scope, windowRecords = 8)
                val again = { id: String, token: String -> Message.Share(id, 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = token))) }
                files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), at = 900, temporary = true, card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900))))
                // The card sent again twice, not asked for: each token owed, their acks lost on the way.
                server.lose = { it == "t1" || it == "t2" }
                files.received(juniper, again("m2", "t1"))
                files.received(juniper, again("m3", "t2"))
                assertEquals(listOf("t1", "t2"), receiver.owed())
                server.lose = { false }
                assertTrue(files.getCopy(juniper.id, lantern))

                // As the first owed ack goes, their file comes again under t2 for that ask.
                server.beforeAck = { token -> if (token == "t1") files.received(juniper, again("m4", "t2")) }
                files.resume()
                assertEquals("the card holds it", "t2", files.incoming.value[camp.fileId]?.card?.file?.token)
                assertTrue("t1 given back", "t1" in server.ackTokens)
                assertFalse("t2 never acked while the card holds it", "t2" in server.ackTokens)
                assertFalse("nor owed", "t2" in receiver.owed())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A token No thanks owes that a card sent again takes back is never acked, and Get it still fetches it (c5, council r1)`() = runTest {
        val server = FakeFiles { 1_000L }
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.library += receiver.song(Random(234).nextBytes(180_000), at = "Music/Rips/Paper Lantern.mp3")
        val files = receiver.files(backgroundScope)
        val (fileId, card) = sent(server, Random(235).nextBytes(200_000), backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        server.missAck(checkNotNull(card.file?.token), stopped = false)
        assertTrue(files.decline(fileId))
        assertEquals("owed", 1, receiver.owed().size)

        // The same card again (their phone grants this file again with the same token).
        files.received(juniper, Message.Share("m2", 3_000, card))
        assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(fileId).stage)
        assertEquals("no longer owed", 0, receiver.owed().size)
        files.resume()
        assertTrue("still on the server", fileId in server.files)
        files.download(fileId)
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertEquals("one copy", 1, receiver.phone.saves.size)
    }

    @Test
    fun `A card sent again during the save of a Camp's copy that shared its token, landed kept or by Save, gives that shared token back too (c5, council r1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                listOf("landed kept", "Save").forEachIndexed { n, how ->
                    val server = FakeFiles { 1_000L }
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    val files = receiver.files(scope, windowRecords = 8)
                    // The friend who sent the card granted the Camp's copy too: one token for both.
                    val camp = heldCard(server, scope, 236 + n, files, campToken = "t-card")
                    server.files.getValue(camp.fileId).tokens += "t-card2"
                    assertTrue(files.getCopy(juniper.id, lantern))
                    val again = AtomicBoolean(true)
                    receiver.phone.beforeMove = {
                        if (again.compareAndSet(true, false)) runBlocking {
                            scope.launch { files.received(juniper, Message.Share("m2", 3_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2")))) }
                            withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId]?.card?.file?.token != "t-card2") delay(10) }
                        }
                    }
                    if (how == "landed kept") {
                        files.fetch(camp.copy(token = "t-card"), CampFetch.KEEP)
                    } else {
                        files.fetch(camp.copy(token = "t-card"), CampFetch.TEMPORARY)
                        withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10) }
                        assertEquals(how, KeepAnswer.SAVED, files.keep(camp.fileId))
                    }
                    withTimeoutOrNull(10_000) { while (camp.fileId in server.files) delay(10) }
                    assertTrue("$how: the shared token given back", "t-card" in server.ackTokens)
                    assertTrue("$how: the new one too", "t-card2" in server.ackTokens)
                    assertFalse("$how: the server let it go", camp.fileId in server.files)
                    assertEquals("$how: one copy", 1, receiver.phone.saves.size)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Save on a Camp's copy whose token its card shares gives that token back as the card is sent again meanwhile (c5, council r1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                listOf("saved now", "the same audio here").forEachIndexed { n, how ->
                    val server = FakeFiles { 1_000L }
                    val camp = campFiles(server, scope, 242 + n).single()
                    server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-card2")
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    val files = receiver.files(scope, windowRecords = 8)
                    if (how == "the same audio here") receiver.phone.library += receiver.song(Random(242 + n).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99), at = "Music/HG/Paper Lantern.mp3")
                    // The Camp's copy here, its card with the same token (the host reuses a friend's token).
                    val part = File(receiver.dir.parentFile, "camp/${camp.fileId}.${camp.ext}").apply { parentFile?.mkdirs() }.apply { writeBytes(Random(242 + n).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99)) }
                    files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-card"), FileStage.SAVED, saved = part.path, at = 900, temporary = true, card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900))))
                    assertTrue(files.getCopy(juniper.id, lantern))
                    val resend: suspend () -> Unit = {
                        scope.launch { files.received(juniper, Message.Share("m2", 3_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2")))) }
                        withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId]?.card?.file?.token != "t-card2") delay(10) }
                    }
                    if (how == "saved now") {
                        val again = AtomicBoolean(true)
                        receiver.phone.beforeMove = { if (again.compareAndSet(true, false)) runBlocking { resend() } }
                    } else {
                        // Between Save's look and its write: the library read is its last step before. Its ack gets no
                        // answer as it comes, so the card keeps its token for Save's slot.
                        server.missAck("t-card2", stopped = false)
                        val again = AtomicBoolean(true)
                        receiver.phone.beforeSongs = { if (again.compareAndSet(true, false)) runBlocking { resend() } }
                    }
                    assertEquals(how, if (how == "saved now") KeepAnswer.SAVED else KeepAnswer.HAD, files.keep(camp.fileId))
                    withTimeoutOrNull(10_000) { while (listOf("t-card", "t-card2").any { it !in server.ackTokens }) delay(10) }
                    assertTrue("$how: the shared token given back", "t-card" in server.ackTokens)
                    assertTrue("$how: the new one too", "t-card2" in server.ackTokens)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks on a part a Camp plays leaves the row a newer card took meanwhile as it is (c5, council r1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 238).single()
                server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-card2")
                var now = 1_000L
                // The clock's next read after this is set: the card comes again with a new token at that moment.
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); now })
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 1_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card"))))
                receiver.phone.library += receiver.song(Random(239).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertEquals(FileStep.FAILED, files.receive(camp.fileId))
                assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(camp.fileId).stage)
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                now = 2_000L
                assertTrue(files.getCopy(juniper.id, lantern))

                var resent: Job? = null
                hook = {
                    resent = scope.launch { files.received(juniper, Message.Share("m2", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2")))) }
                    // Under the book's lock this waits out its deadline, and the card comes after the write.
                    val until = System.nanoTime() + 500_000_000L
                    while (files.incoming.value[camp.fileId]?.file?.token != "t-card2" && System.nanoTime() < until) Thread.sleep(5)
                }
                armed.set(true)
                assertTrue(files.decline(camp.fileId))
                withTimeoutOrNull(10_000) { resent?.join() }
                val row = files.incoming.value[camp.fileId]
                assertTrue("t-card2 kept", row?.file?.token == "t-card2" || row?.card?.file?.token == "t-card2")
                assertFalse("t-card2 never given back", "t-card2" in server.ackTokens)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A Camp end never gives back the Camp's token of a kept download whose card No thanks took meanwhile (c5, council r1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp, other) = campFiles(server, scope, 240, 241)
                listOf(camp, other).forEach { server.files.getValue(it.fileId).tokens += listOf("t-card", "t-camp") }
                // The clock's next read after this is set: No thanks on the card at that moment.
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); 1_000L })
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(
                    listOf(
                        IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.OTHER_COPY, at = 900),
                        // Another Camp copy holding a card left on the server: the Camp end reads the clock for it.
                        IncomingFile(other.fileId, null, lantern, other.copy(token = "t-camp"), at = 900, temporary = true, card = IncomingFile(other.fileId, juniper.id, lantern, other.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)),
                    ),
                )
                // Kept by the Camp, the card asked about beside it; its download stopped once, so No thanks need not wait for it.
                val tried = CompletableDeferred<Unit>()
                server.holdGet = { if (tried.complete(Unit)) throw IllegalStateException("stopped") }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                withTimeoutOrNull(10_000) { tried.await() }
                assertEquals("t-camp", files.incoming.value[camp.fileId]?.file?.token)
                assertEquals(FileStage.OTHER_COPY, files.incoming.value[camp.fileId]?.card?.stage)

                // Before the Camp end's write when it reads the clock outside the book's lock; under it, this waits out its deadline
                // and No thanks comes after the write. Either order is the book's.
                hook = {
                    scope.launch { files.decline(camp.fileId) }
                    val until = System.nanoTime() + 500_000_000L
                    while (files.incoming.value[camp.fileId]?.card != null && System.nanoTime() < until) Thread.sleep(5)
                }
                armed.set(true)
                files.ended()
                withTimeoutOrNull(10_000) { while ("t-card" !in server.files.getValue(camp.fileId).acked) delay(10) }
                assertTrue("No thanks gave the card's token back", "t-card" in server.files.getValue(camp.fileId).acked)
                if (files.incoming.value[camp.fileId] != null) {
                    // No thanks first: the kept download goes on.
                    assertEquals("the kept download goes on", "t-camp", files.incoming.value[camp.fileId]?.file?.token)
                    files.resume()
                    assertFalse("the kept download's token never given back", "t-camp" in server.files.getValue(camp.fileId).acked)
                    assertEquals(FileStep.DONE, files.receive(camp.fileId))
                } else {
                    // The Camp end first: its copy went with it, and the card it held was the row No thanks took.
                    withTimeoutOrNull(10_000) { while ("t-camp" !in server.files.getValue(camp.fileId).acked) delay(10) }
                    assertTrue("the Camp's token given back with its Camp", "t-camp" in server.files.getValue(camp.fileId).acked)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A Camp end gives back the Camp's token a card sent again meanwhile no longer shares (c5, council r1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 246).single()
                server.files.getValue(camp.fileId).tokens += listOf("t-same", "t-card2")
                // The clock's next read after this is set: the card comes again with a new token at that moment.
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); 1_000L })
                val files = receiver.files(scope, windowRecords = 8)
                // The Camp's copy still coming with the token of the friend's card it holds (a friend's grant reuses its token).
                files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-same"), at = 900, temporary = true, card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-same"), FileStage.HELD, at = 900))))
                assertTrue(files.getCopy(juniper.id, lantern))

                // Before the Camp end's write when it reads the clock outside the book's lock; under it, this waits out its deadline
                // and the card comes after the write. Either order is the book's.
                hook = {
                    scope.launch { files.received(juniper, Message.Share("m2", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2")))) }
                    val until = System.nanoTime() + 500_000_000L
                    while (files.incoming.value[camp.fileId]?.card?.file?.token != "t-card2" && System.nanoTime() < until) Thread.sleep(5)
                }
                armed.set(true)
                files.ended()
                withTimeoutOrNull(10_000) { while (listOf("t-same", "t-card2").none { it in server.ackTokens }) delay(10) }
                if (files.incoming.value[camp.fileId]?.file?.token == "t-card2") {
                    // The card sent again first: the row now, and the Camp's token given back.
                    assertTrue("the Camp's token given back", "t-same" in server.ackTokens)
                } else {
                    // The card the Camp held is the row with the token it shares; the card sent again, not taken, gives its own back.
                    withTimeoutOrNull(10_000) { while ("t-card2" !in server.ackTokens) delay(10) }
                    assertEquals("the card the Camp held is the row", "t-same", files.incoming.value[camp.fileId]?.file?.token)
                    assertTrue("the card sent again gave its token back", "t-card2" in server.ackTokens)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks on the card a kept download holds, then the Camp end, and the download goes on with its token kept (c5, council r3)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 242).single()
                server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-camp")
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(listOf(IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.OTHER_COPY, at = 900)))
                // Kept by the Camp, the card asked about beside it; its download stopped once.
                val tried = CompletableDeferred<Unit>()
                server.holdGet = { if (tried.complete(Unit)) throw IllegalStateException("stopped") }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                withTimeoutOrNull(10_000) { tried.await() }
                assertEquals("t-camp", files.incoming.value[camp.fileId]?.file?.token)
                assertEquals(FileStage.OTHER_COPY, files.incoming.value[camp.fileId]?.card?.stage)

                assertTrue(files.decline(camp.fileId))
                assertTrue("No thanks gave the card's token back", "t-card" in server.files.getValue(camp.fileId).acked)
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())
                assertEquals("the kept download goes on", "t-camp", files.incoming.value[camp.fileId]?.file?.token)
                files.resume()
                assertFalse("the kept download's token never given back", "t-camp" in server.files.getValue(camp.fileId).acked)
                assertEquals(FileStep.DONE, files.receive(camp.fileId))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A card sent again before the Camp ends is the row after it, and the Camp's token goes back only with its Camp (c5, council r3)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 249).single()
                server.files.getValue(camp.fileId).tokens += listOf("t-same", "t-card2")
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                // The Camp's copy still coming with the token of the friend's card it holds (a friend's grant reuses its token).
                files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-same"), at = 900, temporary = true, card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-same"), FileStage.HELD, at = 900))))
                assertTrue(files.getCopy(juniper.id, lantern))

                files.received(juniper, Message.Share("m2", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2"))))
                assertEquals("the card sent again", "t-card2", files.incoming.value[camp.fileId]?.card?.file?.token)
                assertFalse("the Camp's copy still downloads with the token the card shared", "t-same" in server.ackTokens)
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                withTimeoutOrNull(10_000) { while ("t-same" !in server.ackTokens) delay(10) }
                assertEquals("the card sent again is the row", "t-card2", files.incoming.value[camp.fileId]?.file?.token)
                assertTrue("the Camp's token given back with its Camp", "t-same" in server.ackTokens)
                assertFalse("the card's own token kept", "t-card2" in server.ackTokens)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A Camp end fetching a held card that shares the Camp's token gives it back only once that card's download lands (c5, council r1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 247).single()
                // Its one grant: an ack ends the file.
                server.files.getValue(camp.fileId).tokens.run {
                    clear()
                    add("t-same")
                }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-same"), at = 900, temporary = true, card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-same"), FileStage.HELD, at = 900))))
                files.ended()
                withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId]?.friendId != juniper.id) delay(10) }
                assertEquals("fetched now, auto download on", FileStage.WAITING, files.incoming.value[camp.fileId]?.stage)
                assertEquals("t-same", files.incoming.value[camp.fileId]?.file?.token)
                files.resume()
                assertFalse("never given back before it lands", "t-same" in server.ackTokens)
                assertEquals(FileStep.DONE, files.receive(camp.fileId))
                assertEquals(FileStage.SAVED, files.incoming.value[camp.fileId]?.stage)
                assertEquals("given back once landed", listOf("t-same"), server.ackTokens.toList())
                assertEquals("one copy", 1, receiver.phone.saves.size)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A Camp's copy landing as a temporary one beside another version gives back the token it shared with a card sent again meanwhile (c5, council r2)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val receiver = Side("receiver", server, listOf(juniper))
                receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                val files = receiver.files(scope, windowRecords = 8)
                // The friend who sent the card granted the Camp's copy too: one token for both. Another version of the song here.
                val camp = heldCard(server, scope, 250, files, campToken = "t-card")
                server.files.getValue(camp.fileId).tokens += "t-card2"
                receiver.phone.library += receiver.song(Random(251).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertTrue(files.getCopy(juniper.id, lantern))
                // The landing's second look at the library comes after it read the row: the card sent again with a new token then.
                val looks = AtomicInteger()
                var again: Job? = null
                receiver.phone.beforeSongs = {
                    if (looks.incrementAndGet() == 2) runBlocking {
                        again = scope.launch { files.received(juniper, Message.Share("m2", 3_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2")))) }
                        withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId]?.card?.file?.token != "t-card2") delay(10) }
                    }
                }
                val missed = server.missAck("t-card", stopped = false)
                files.fetch(camp.copy(token = "t-card"), CampFetch.KEEP)
                withTimeoutOrNull(10_000) { missed.await() }
                assertEquals("the shared token owed", listOf("t-card"), receiver.owed())
                files.resume()
                assertTrue("given back at the next resume", "t-card" in server.ackTokens)
                assertEquals("off the book", emptyList<String>(), receiver.owed())
                // It saves the Camp's copy as theirs: over before the folder goes.
                withTimeout(10_000) { again!!.join() }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `An owed token a Camp streams again stays owed under that stream, and goes once it ends or at the next start (c5, council r2)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                listOf("the stream ends", "KJB stopped").forEachIndexed { n, kind ->
                    val server = FakeFiles { 1_000L }
                    val file = campFiles(server, scope, 252 + n).single()
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    val run = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                    val files = receiver.files(run, windowRecords = 8)
                    files.fetch(file, CampFetch.STREAM)
                    withTimeoutOrNull(10_000) { while (files.playable(file.hash) == null) delay(10) }
                    val source = checkNotNull(files.source(file.fileId))
                    val read = ByteArray(source.size.toInt())
                    var at = 0
                    while (at < read.size) at += source.read(at.toLong(), read, at, minOf(10_000, read.size - at)).also { assertTrue(it > 0) }
                    val missed = server.missAck(checkNotNull(file.token), stopped = false)
                    files.played(file.hash)
                    withTimeoutOrNull(10_000) { missed.await() }
                    assertEquals("$kind: owed", listOf(file.token), receiver.owed())

                    // Streamed again with the same token, then KJB comes to the front.
                    files.fetch(file, CampFetch.STREAM)
                    files.resume()
                    assertEquals("$kind: still owed under the stream", listOf(file.token), receiver.owed())
                    assertFalse("$kind: never acked under it", file.token in server.ackTokens)
                    if (kind == "the stream ends") {
                        // Read whole: its end gives the entry back itself, with no resume after.
                        val again = checkNotNull(files.source(file.fileId))
                        at = 0
                        while (at < read.size) at += again.read(at.toLong(), read, at, minOf(10_000, read.size - at)).also { assertTrue(it > 0) }
                        files.played(file.hash)
                        withTimeoutOrNull(10_000) { while (receiver.owed().isNotEmpty()) delay(10) }
                    } else {
                        run.coroutineContext.job.cancelAndJoin()
                        receiver.files(scope, windowRecords = 8).start()
                    }
                    assertTrue("$kind: given back", file.token in server.ackTokens)
                    assertEquals("$kind: off the book", emptyList<String>(), receiver.owed())
                    run.cancel()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks on a card a Camp holds leaves the card sent again meanwhile as it is (c5, council r2)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pool = Executors.newSingleThreadExecutor()
        val one = pool.asCoroutineDispatcher()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp, other) = campFiles(server, scope, 254, 255)
                server.files.getValue(camp.fileId).tokens += listOf("t-camp", "t-card", "t-card2")
                server.files.getValue(other.fileId).tokens += "t-other"
                // The clock's next read after this is set: another No thanks holding the book's lock.
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); 1_000L })
                receiver.phone.library += receiver.song(Random(256).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(
                    listOf(
                        // A Camp's copy kept that found no room, holding the friend's card on request asked about beside another
                        // version here.
                        IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), FileStage.NO_ROOM, at = 900, card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card", onRequest = true), FileStage.OTHER_COPY, at = 900)),
                        IncomingFile(other.fileId, juniper.id, lantern, other.copy(campId = null, token = "t-other"), FileStage.OTHER_COPY, at = 900),
                    ),
                )
                assertTrue(files.getCopy(juniper.id, lantern))

                // The card sent again for that ask, held on one's thread with the library read, right before its change.
                val atSame = CountDownLatch(1)
                val go = CountDownLatch(1)
                val once = AtomicBoolean(true)
                receiver.phone.beforeSame = {
                    if (once.compareAndSet(true, false)) {
                        atSame.countDown()
                        go.await(10, TimeUnit.SECONDS)
                    }
                }
                val resent = scope.launch(one) { files.received(juniper, Message.Share("m2", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2")))) }
                assertTrue("the card sent again held", atSame.await(10, TimeUnit.SECONDS))

                // Behind that lock (first come, first served): the card's No thanks reads the book, then the card sent again writes,
                // and only then does No thanks' change run. Each waits on the lock once this hook returns: No thanks started on this
                // thread, the card sent again once one's thread is free.
                var declined: Deferred<Boolean>? = null
                hook = {
                    declined = scope.async(start = CoroutineStart.UNDISPATCHED) { files.decline(camp.fileId) }
                    go.countDown()
                    pool.submit {}.get(10, TimeUnit.SECONDS)
                }
                armed.set(true)
                assertTrue(files.decline(other.fileId))
                withTimeoutOrNull(10_000) { resent.join() }
                assertNotNull("No thanks ran between", declined)
                assertEquals("No thanks answered", true, withTimeoutOrNull(10_000) { declined?.await() })
                val row = files.incoming.value[camp.fileId]
                assertEquals("the card sent again stays parked on the Camp's copy", "t-card2", row?.card?.file?.token)
                assertFalse("its token never given back", "t-card2" in server.ackTokens)
                assertFalse("no have for a card not declined", receiver.friends.posts.any { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE })
            }
        } finally {
            scope.cancel()
            one.close()
        }
    }

    @Test
    fun `No thanks on a card a Camp holds as the Camp ends declines that card in its row's place (c5, council r3)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pool = Executors.newSingleThreadExecutor()
        val one = pool.asCoroutineDispatcher()
        // The Camp end's own work runs on one's thread, so the hook knows when it waits on the book's lock.
        val run = CoroutineScope(SupervisorJob() + one)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp, other) = campFiles(server, scope, 259, 260)
                server.files.getValue(camp.fileId).tokens += listOf("t-camp", "t-card")
                server.files.getValue(other.fileId).tokens += "t-other"
                // The clock's next read after this is set: another No thanks holding the book's lock.
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); 1_000L })
                val files = receiver.files(run, windowRecords = 8)
                files.putIncoming(
                    listOf(
                        // A Camp's copy kept that found no room, holding the friend's card on request asked about beside another
                        // version here.
                        IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), FileStage.NO_ROOM, at = 900, card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card", onRequest = true), FileStage.OTHER_COPY, at = 900)),
                        IncomingFile(other.fileId, juniper.id, lantern, other.copy(campId = null, token = "t-other"), FileStage.OTHER_COPY, at = 900),
                    ),
                )

                // Behind that lock (first come, first served): No thanks on the card reads the book, then the Camp end writes the
                // card in its row's place, and only then does No thanks' change run. Each waits on the lock once this hook returns:
                // No thanks started on this thread, the Camp end once one's thread is free.
                var declined: Deferred<Boolean>? = null
                hook = {
                    declined = scope.async(start = CoroutineStart.UNDISPATCHED) { files.decline(camp.fileId) }
                    files.ended()
                    pool.submit {}.get(10, TimeUnit.SECONDS)
                }
                armed.set(true)
                assertTrue(files.decline(other.fileId))
                assertNotNull("No thanks ran between", declined)
                assertEquals("No thanks answered", true, withTimeoutOrNull(10_000) { declined?.await() })
                assertNull("the song declined", files.incoming.value[camp.fileId])
                assertTrue("its token given back as the row's", "t-card" in server.files.getValue(camp.fileId).acked)
                assertEquals("its sender hears this phone has it", 1, receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE })
                withTimeoutOrNull(10_000) { while ("t-camp" !in server.files.getValue(camp.fileId).acked) delay(10) }
                assertTrue("the Camp's token given back with its Camp", "t-camp" in server.files.getValue(camp.fileId).acked)
            }
        } finally {
            run.cancel()
            scope.cancel()
            one.close()
        }
    }

    @Test
    fun `No thanks on a card a Camp played as the Camp ends declines that card in its row's place, no copy kept (c5, council r4)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pool = Executors.newSingleThreadExecutor()
        val one = pool.asCoroutineDispatcher()
        // The Camp end's own work runs on one's thread, so the hook knows when it waits on the book's lock.
        val run = CoroutineScope(SupervisorJob() + one)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp, other) = campFiles(server, scope, 261, 262)
                server.files.getValue(camp.fileId).tokens += listOf("t-camp", "t-card")
                server.files.getValue(other.fileId).tokens += "t-other"
                // The clock's next read after this is set: another No thanks holding the book's lock.
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); 1_000L })
                val files = receiver.files(run, windowRecords = 8)
                val part = File(receiver.root, "camp/${camp.fileId}.${camp.ext}").apply { parentFile?.mkdirs() }.apply { writeText("audio") }
                files.putIncoming(
                    listOf(
                        // A Camp's temporary copy here, holding the friend's card on request asked about beside another version here.
                        IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), FileStage.SAVED, saved = part.path, at = 900, temporary = true, card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card", onRequest = true), FileStage.OTHER_COPY, at = 900)),
                        IncomingFile(other.fileId, juniper.id, lantern, other.copy(campId = null, token = "t-other"), FileStage.OTHER_COPY, at = 900),
                    ),
                )
                // The Camp plays it.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))

                // Behind that lock (first come, first served): No thanks on the card reads the book, then the Camp end writes the
                // card in its row's place, and only then does No thanks' change run.
                var declined: Deferred<Boolean>? = null
                hook = {
                    declined = scope.async(start = CoroutineStart.UNDISPATCHED) { files.decline(camp.fileId) }
                    files.ended()
                    pool.submit {}.get(10, TimeUnit.SECONDS)
                }
                armed.set(true)
                assertTrue(files.decline(other.fileId))
                assertNotNull("No thanks ran between", declined)
                assertEquals("No thanks answered", true, withTimeoutOrNull(10_000) { declined?.await() })
                assertNull("the song declined, no copy kept for a Camp that is over", files.incoming.value[camp.fileId])
                assertTrue("its token given back as the row's", "t-card" in server.files.getValue(camp.fileId).acked)
                assertEquals("its sender hears this phone has it", 1, receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE })
                withTimeoutOrNull(10_000) { while ("t-camp" !in server.files.getValue(camp.fileId).acked) delay(10) }
                assertTrue("the Camp's token given back with its Camp", "t-camp" in server.files.getValue(camp.fileId).acked)
            }
        } finally {
            run.cancel()
            scope.cancel()
            one.close()
        }
    }

    @Test
    fun `No thanks after a Camp that played the song ended and put the card back declines it, no copy kept (c5, council r4)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 263).single()
                server.files.getValue(camp.fileId).tokens += listOf("t-camp", "t-card")
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val part = File(receiver.root, "camp/${camp.fileId}.${camp.ext}").apply { parentFile?.mkdirs() }.apply { writeText("audio") }
                // A Camp's temporary copy here, holding the friend's card on request asked about beside another version here.
                files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), FileStage.SAVED, saved = part.path, at = 900, temporary = true, card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card", onRequest = true), FileStage.OTHER_COPY, at = 900))))
                // The Camp plays it, then ends: the card is the row again.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                // The temporary folder's wipe is the Camp end's last step: once this mark goes, the end is done.
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())
                assertEquals("the card is the row", "t-card", files.incoming.value[camp.fileId]?.file?.token)
                assertFalse("the Camp's copy no longer arriving", "kjbfile://${camp.fileId}" in files.arriving.value)

                assertTrue(files.decline(camp.fileId))
                assertNull("the song declined, no copy kept for a Camp that is over", files.incoming.value[camp.fileId])
                assertTrue("its token given back", "t-card" in server.files.getValue(camp.fileId).acked)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks on a song a Camp played from its part, once that Camp ended, keeps no copy (c5, council r5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 264).single()
                server.files.getValue(camp.fileId).tokens += "t-card"
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card", onRequest = true))))
                // Another version of the song came meanwhile: theirs is asked about, all of it here.
                receiver.phone.library += receiver.song(Random(265).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertEquals(FileStep.FAILED, files.receive(camp.fileId))
                assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(camp.fileId).stage)
                // A Camp plays it from that part, then ends. The temporary folder's wipe is the Camp end's last step: once this
                // mark goes, the end is done.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())
                assertEquals("still asked about", FileStage.OTHER_COPY, files.incoming.value[camp.fileId]?.stage)
                val haves = receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE }

                assertTrue(files.decline(camp.fileId))
                assertNull("the song declined, no copy kept for a Camp that is over", files.incoming.value[camp.fileId])
                assertTrue("its token given back", "t-card" in server.files.getValue(camp.fileId).acked)
                assertEquals("its sender hears this phone has it", haves + 1, receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE })
                assertEquals("its part goes", emptyList<String>(), receiver.dir.list().orEmpty().filter { it.startsWith(camp.fileId) })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `No thanks while a Camp end waits keeps no copy, even as a new Camp streams the song (c5, council r5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CountDownLatch(1)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 266).single()
                server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-new")
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card"))))
                receiver.phone.library += receiver.song(Random(267).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertEquals(FileStep.FAILED, files.receive(camp.fileId))
                // A Camp plays it from that part, and No thanks keeps that part for it as a temporary copy.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                assertTrue(files.decline(camp.fileId))
                assertEquals("kept for the Camp", true, files.incoming.value[camp.fileId]?.temporary)

                // A Save holds the landing, so the Camp end waits with the copy taken back.
                val atSongs = CountDownLatch(1)
                val once = AtomicBoolean(true)
                receiver.phone.beforeSongs = {
                    if (once.compareAndSet(true, false)) {
                        atSongs.countDown()
                        go.await(10, TimeUnit.SECONDS)
                    }
                }
                val kept = scope.async { files.keep(camp.fileId) }
                assertTrue("the Save holds the landing", atSongs.await(10, TimeUnit.SECONDS))
                files.ended()
                // A new Camp streams the same song meanwhile.
                files.fetch(camp.copy(token = "t-new"), CampFetch.STREAM)
                withTimeoutOrNull(10_000) { while (files.playable(camp.hash) == null) delay(10) }
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))

                assertTrue(files.decline(camp.fileId))
                assertNull("no copy kept for the Camp that is ending", files.incoming.value[camp.fileId])
                go.countDown()
                assertNotNull("the Save answered", withTimeoutOrNull(10_000) { kept.await() })
            }
        } finally {
            go.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `No thanks on a song a Camp plays as the Camp ends keeps no copy, the Camp end read in its change (c5, council r5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pool = Executors.newSingleThreadExecutor()
        val one = pool.asCoroutineDispatcher()
        val oneThread = pool.submit<Thread> { Thread.currentThread() }.get()
        // The files' own work runs on one's thread, so the hook knows when a Camp fetch waits on the book's lock.
        val run = CoroutineScope(SupervisorJob() + one)
        val go = CountDownLatch(1)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp, other, saving, next) = campFiles(server, scope, 268, 269, 270, 271)
                server.files.getValue(camp.fileId).tokens += "t-card"
                server.files.getValue(other.fileId).tokens += "t-other"
                server.files.getValue(next.fileId).tokens += "t-next"
                // The clock's next read after armed is set: another No thanks holding the book's lock. After onOne is set, the next
                // read on one's thread: the Camp fetch's change, holding it.
                val armed = AtomicBoolean(false)
                val onOne = AtomicBoolean(false)
                var hook: () -> Unit = {}
                var hookOne: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = {
                    if (armed.compareAndSet(true, false)) hook()
                    if (Thread.currentThread() === oneThread && onOne.compareAndSet(true, false)) hookOne()
                    1_000L
                })
                val files = receiver.files(run, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card", onRequest = true))))
                receiver.phone.library += receiver.song(Random(272).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertEquals(FileStep.FAILED, files.receive(camp.fileId))
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                val part = File(receiver.root, "camp/${saving.fileId}.${saving.ext}").apply { parentFile?.mkdirs() }.apply { writeText("audio") }
                files.putIncoming(
                    files.incoming.value.values.toList() + listOf(
                        IncomingFile(other.fileId, juniper.id, lantern, other.copy(campId = null, token = "t-other"), FileStage.OTHER_COPY, at = 900),
                        IncomingFile(saving.fileId, null, lantern, saving.copy(token = "t-saving"), FileStage.SAVED, saved = part.path, at = 900, temporary = true),
                    ),
                )
                // A Save holds the landing, so the Camp end's change waits till the end of the test.
                val atSongs = CountDownLatch(1)
                val once = AtomicBoolean(true)
                receiver.phone.beforeSongs = {
                    if (once.compareAndSet(true, false)) {
                        atSongs.countDown()
                        go.await(10, TimeUnit.SECONDS)
                    }
                }
                scope.launch { files.keep(saving.fileId) }
                assertTrue("the Save holds the landing", atSongs.await(10, TimeUnit.SECONDS))
                val haves = receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE }

                // Behind that lock (first come, first served): No thanks reads the book, then a Camp fetch's change runs, in which the
                // Camp ends, and only then does No thanks' change run.
                var declined: Deferred<Boolean>? = null
                hook = {
                    declined = scope.async(start = CoroutineStart.UNDISPATCHED) { files.decline(camp.fileId) }
                    onOne.set(true)
                    files.fetch(next.copy(token = "t-next"), CampFetch.TEMPORARY)
                    pool.submit {}.get(10, TimeUnit.SECONDS)
                }
                hookOne = { files.ended() }
                armed.set(true)
                assertTrue(files.decline(other.fileId))
                assertNotNull("No thanks ran between", declined)
                assertEquals("No thanks answered", true, withTimeoutOrNull(10_000) { declined?.await() })
                assertFalse("the Camp ended between", onOne.get())
                assertNull("the song declined, no copy kept for a Camp that is over", files.incoming.value[camp.fileId])
                assertTrue("its token given back", "t-card" in server.files.getValue(camp.fileId).acked)
                assertEquals("its sender hears this phone has it", haves + 1, receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE })
            }
        } finally {
            go.countDown()
            run.cancel()
            scope.cancel()
            one.close()
        }
    }

    @Test
    fun `No thanks for the next Camp while the last one's end waits keeps that copy past that end (c5, council r6)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CountDownLatch(1)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp, saving) = campFiles(server, scope, 273, 274)
                server.files.getValue(camp.fileId).tokens += "t-card"
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card", onRequest = true))))
                // Another version of the song came meanwhile: theirs is asked about, all of it here.
                receiver.phone.library += receiver.song(Random(275).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertEquals(FileStep.FAILED, files.receive(camp.fileId))
                assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(camp.fileId).stage)
                val part = File(receiver.root, "camp/${saving.fileId}.${saving.ext}").apply { parentFile?.mkdirs() }.apply { writeText("audio") }
                files.putIncoming(files.incoming.value.values.toList() + IncomingFile(saving.fileId, null, lantern, saving.copy(token = "t-saving"), FileStage.SAVED, saved = part.path, at = 900, temporary = true))
                // The first Camp plays it from that part.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))

                // A Save holds the landing, so the first Camp's end waits.
                val atSongs = CountDownLatch(1)
                val once = AtomicBoolean(true)
                receiver.phone.beforeSongs = {
                    if (once.compareAndSet(true, false)) {
                        atSongs.countDown()
                        go.await(10, TimeUnit.SECONDS)
                    }
                }
                val kept = scope.async { files.keep(saving.fileId) }
                assertTrue("the Save holds the landing", atSongs.await(10, TimeUnit.SECONDS))
                files.ended()
                // The next Camp plays it meanwhile, and No thanks keeps that part for it.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                val haves = receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE }
                assertTrue(files.decline(camp.fileId))
                assertEquals("kept for the next Camp", true, files.incoming.value[camp.fileId]?.temporary)

                // The temporary folder's wipe is the Camp end's last step: once this mark goes, the first end is done.
                val mark = File(receiver.root, "camp/mark").apply { writeText("") }
                go.countDown()
                assertNotNull("the Save answered", withTimeoutOrNull(10_000) { kept.await() })
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the first Camp's end ran", mark.exists())
                assertEquals("the copy stays for the next Camp", true, files.incoming.value[camp.fileId]?.temporary)
                assertTrue("its part stays", receiver.dir.list().orEmpty().any { it.startsWith(camp.fileId) })
                assertEquals("the next Camp still plays it", SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                assertEquals("its token given back once", listOf("t-card"), server.ackTokens.filter { it == "t-card" })
                assertEquals("its sender hears this phone has it once", haves + 1, receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE })

                // The next Camp's end takes it back.
                mark.writeText("")
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the next Camp's end ran", mark.exists())
                assertNull("the copy goes with the next Camp", files.incoming.value[camp.fileId])
                assertEquals("its part goes", emptyList<String>(), receiver.dir.list().orEmpty().filter { it.startsWith(camp.fileId) })
            }
        } finally {
            go.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `A Camp end takes back a temporary copy its fetch wrote down just after the end was called (c5, council r6)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 276).single()
                server.files.getValue(camp.fileId).tokens += "t-camp"
                // The clock's next read after armed is set: the Camp fetch's change, before the book shows its row.
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); 1_000L })
                val files = receiver.files(scope, windowRecords = 8)
                // Its download held, so the copy is still coming as the Camp end writes.
                server.holdGet = { go.await() }
                // The temporary folder's wipe is the Camp end's last step: once this mark goes, the end is done.
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                hook = { files.ended() }
                armed.set(true)
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp ended in the fetch's change", armed.get())
                assertFalse("the Camp end ran", mark.exists())
                assertNull("the copy goes with its Camp", files.incoming.value[camp.fileId])
            }
        } finally {
            go.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `A Camp's copy that lands as a temporary one while its Camp ends, played by the next Camp meanwhile, goes with the Camp that played it (c5, council r6, r9)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CountDownLatch(1)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 277).single()
                server.files.getValue(camp.fileId).tokens += "t-camp"
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                // The Camp's card names its song; another version of it is here, so its copy lands as a temporary one.
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(token = "t-camp"))))
                receiver.phone.library += receiver.song(Random(278).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                // Its landing held right at its look for the same audio, holding the landing.
                val atSame = CountDownLatch(1)
                val once = AtomicBoolean(true)
                receiver.phone.beforeSame = {
                    if (once.compareAndSet(true, false)) {
                        atSame.countDown()
                        go.await(10, TimeUnit.SECONDS)
                    }
                }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                assertTrue("the copy lands", atSame.await(10, TimeUnit.SECONDS))
                files.ended()
                // A Camp plays it meanwhile, from the part here.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))

                // The temporary folder's wipe is the Camp end's last step: once this mark goes, the end is done.
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                go.countDown()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())
                // The Camp playing it now holds it (council r8f): that Camp's end takes it back.
                val copy = File(receiver.root, "camp/${camp.fileId}.${camp.ext}")
                assertEquals("the copy stays for the Camp playing it", true, files.incoming.value[camp.fileId]?.temporary)
                assertTrue("its copy stays", copy.isFile)
                mark.writeText("")
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the next Camp end ran", mark.exists())
                assertNull("the copy goes with the Camp playing it", files.incoming.value[camp.fileId])
                assertFalse("its copy goes", copy.exists())
            }
        } finally {
            go.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `A Camp end takes back a copy No thanks kept for it as the end was called (c5, council r6)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 279).single()
                server.files.getValue(camp.fileId).tokens += "t-card"
                // The clock's next read after armed is set: No thanks' change, its copy kept for the Camp, before the book shows it.
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); 1_000L })
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card", onRequest = true))))
                receiver.phone.library += receiver.song(Random(280).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertEquals(FileStep.FAILED, files.receive(camp.fileId))
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                val haves = receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE }

                hook = { files.ended() }
                armed.set(true)
                assertTrue(files.decline(camp.fileId))
                assertFalse("the Camp ended in No thanks' change", armed.get())
                withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId] != null) delay(10) }
                assertNull("the copy goes with its Camp", files.incoming.value[camp.fileId])
                withTimeoutOrNull(10_000) { while (receiver.dir.list().orEmpty().any { it.startsWith(camp.fileId) }) delay(10) }
                assertEquals("its part goes", emptyList<String>(), receiver.dir.list().orEmpty().filter { it.startsWith(camp.fileId) })
                assertTrue("its token given back", "t-card" in server.files.getValue(camp.fileId).acked)
                assertEquals("its sender hears this phone has it", haves + 1, receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A Camp end takes back the copy it held at its call, though a new Camp streams the song meanwhile (c5, council r6)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CountDownLatch(1)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 281).single()
                server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-new")
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card"))))
                receiver.phone.library += receiver.song(Random(282).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertEquals(FileStep.FAILED, files.receive(camp.fileId))
                // A Camp plays it from that part, and No thanks keeps that part for it as a temporary copy.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                assertTrue(files.decline(camp.fileId))
                assertEquals("kept for the Camp", true, files.incoming.value[camp.fileId]?.temporary)

                // A Save holds the landing, so the Camp end waits with the copy taken back.
                val atSongs = CountDownLatch(1)
                val once = AtomicBoolean(true)
                receiver.phone.beforeSongs = {
                    if (once.compareAndSet(true, false)) {
                        atSongs.countDown()
                        go.await(10, TimeUnit.SECONDS)
                    }
                }
                val kept = scope.async { files.keep(camp.fileId) }
                assertTrue("the Save holds the landing", atSongs.await(10, TimeUnit.SECONDS))
                files.ended()
                // A new Camp streams the same song meanwhile.
                files.fetch(camp.copy(token = "t-new"), CampFetch.STREAM)
                withTimeoutOrNull(10_000) { while (files.playable(camp.hash) == null) delay(10) }
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))

                // The temporary folder's wipe is the Camp end's last step: once this mark goes, the end is done.
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                go.countDown()
                assertNotNull("the Save answered", withTimeoutOrNull(10_000) { kept.await() })
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())
                assertNull("the copy goes with the Camp that held it", files.incoming.value[camp.fileId])
            }
        } finally {
            go.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `A Camp's temporary copy its fetch would write down after the Camp's end was called is never the next Camp's (c5, council r8f)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CountDownLatch(1)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp, saving) = campFiles(server, scope, 701, 702)
                server.files.getValue(camp.fileId).tokens += listOf("t-camp", "t-next")
                // The clock's next read after armed is set: the Camp fetch's change, before the book shows its row.
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); 1_000L })
                val files = receiver.files(scope, windowRecords = 8)
                // A Save holds the landing, so the Camp end's write waits.
                val part = File(receiver.root, "camp/${saving.fileId}.${saving.ext}").apply { parentFile?.mkdirs() }.apply { writeText("audio") }
                files.putIncoming(listOf(IncomingFile(saving.fileId, null, lantern, saving.copy(token = "t-saving"), FileStage.SAVED, saved = part.path, at = 900, temporary = true)))
                val atSongs = CountDownLatch(1)
                val once = AtomicBoolean(true)
                receiver.phone.beforeSongs = {
                    if (once.compareAndSet(true, false)) {
                        atSongs.countDown()
                        go.await(10, TimeUnit.SECONDS)
                    }
                }
                val kept = scope.async { files.keep(saving.fileId) }
                assertTrue("the Save holds the landing", atSongs.await(10, TimeUnit.SECONDS))
                // The temporary folder's wipe is the Camp end's last step: once this mark goes, the end is done.
                val mark = File(receiver.root, "camp/mark").apply { writeText("") }
                hook = { files.ended() }
                armed.set(true)
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                withTimeoutOrNull(10_000) { while (armed.get()) delay(10) }
                assertFalse("the Camp ended in the fetch's change", armed.get())
                assertTrue("the end has not written yet", mark.exists())
                // The next Camp never plays it, though its records come meanwhile.
                withTimeoutOrNull(2_000) { while (files.playable(camp.hash) == null) delay(10) }
                assertNull("not the next Camp's", files.playable(camp.hash))
                assertFalse("nor ready for it", files.ready(camp.hash, 0, 1_000))

                go.countDown()
                assertNotNull("the Save answered", withTimeoutOrNull(10_000) { kept.await() })
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())
                assertNull("nothing of it left", files.incoming.value[camp.fileId])
                // The next Camp's own fetch brings it.
                files.fetch(camp.copy(token = "t-next"), CampFetch.TEMPORARY)
                withTimeoutOrNull(10_000) { while (files.playable(camp.hash) == null) delay(10) }
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                // On its row till it lands, then acked as the landing gives it back (S:1342): t-next either way.
                val row = files.incoming.value[camp.fileId]
                assertTrue("brought with t-next: $row", row?.file?.token == "t-next" || row?.stage == FileStage.SAVED && row.file.token == null && synchronized(server) { "t-next" in server.files.getValue(camp.fileId).acked })
            }
        } finally {
            go.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `A Camp's kept copy of another version landing after its Camp's end waits for Get it, and the next Camp plays it from its part (c5, council r8f)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 703).single()
                server.files.getValue(camp.fileId).tokens += "t-camp"
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(token = "t-camp"))))
                receiver.phone.library += receiver.song(Random(704).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                // Its download held till its Camp is over.
                server.holdGet = { go.await() }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId] == null) delay(10) }
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())

                go.complete(Unit)
                withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId]?.stage.let { it == FileStage.WAITING || it == FileStage.RECEIVING }) delay(10) }
                val row = files.incoming.value.getValue(camp.fileId)
                assertEquals("asked about, as a friend's card is", FileStage.OTHER_COPY, row.stage)
                assertFalse(row.temporary)
                assertEquals("its token kept for Get it or No thanks", "t-camp", row.file.token)
                assertEquals("nothing kept for a Camp", emptyList<String>(), File(receiver.root, "camp").list().orEmpty().toList())
                // The next Camp plays it from its part.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                assertNotNull(files.source(camp.fileId))
            }
        } finally {
            go.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `A Camp's kept copy of a song here landing after its Camp's end keeps nothing for a Camp (c5, council r8f)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 705).single()
                server.files.getValue(camp.fileId).tokens += "t-camp"
                val theirs = Random(705).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99)
                val receiver = Side("receiver", server, listOf(juniper))
                // The same audio under this phone's own tags.
                val own = receiver.song("TAG|Track 07|".toByteArray() + theirs, at = "Music/Rips/Track 07.mp3")
                receiver.phone.library += own
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(token = "t-camp"))))
                server.holdGet = { go.await() }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId] == null) delay(10) }
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())

                go.complete(Unit)
                withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId]?.stage != FileStage.SAVED) delay(10) }
                val row = files.incoming.value.getValue(camp.fileId)
                assertEquals(own.path, row.saved)
                assertTrue(row.had)
                assertEquals("nothing kept for a Camp", emptyList<String>(), File(receiver.root, "camp").list().orEmpty().toList())
            }
        } finally {
            go.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `A kept Camp song whose download stopped, fetched again by the next Camp, lands as that Camp's copy of another version (c5, council r8f)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 706).single()
                server.files.getValue(camp.fileId).tokens += "t-camp"
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(token = "t-camp"))))
                receiver.phone.library += receiver.song(Random(707).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                // Its download stopped once, so it waits with no run.
                val tried = CompletableDeferred<Unit>()
                server.holdGet = { if (tried.complete(Unit)) throw IllegalStateException("stopped") }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                withTimeoutOrNull(10_000) { tried.await() }
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())

                // The next Camp fetches it again with the same token: it lands as that Camp's.
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId]?.stage.let { it == FileStage.WAITING || it == FileStage.RECEIVING }) delay(10) }
                assertEquals(FileStage.SAVED, files.incoming.value[camp.fileId]?.stage)
                assertEquals(true, files.incoming.value[camp.fileId]?.temporary)
                assertTrue("its copy kept for that Camp", File(receiver.root, "camp/${camp.fileId}.${camp.ext}").isFile)
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A Camp's kept copy of a song here, landing as the next Camp plays it, stays for that Camp till it ends (c5, council r8f)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CompletableDeferred<Unit>()
        val acked = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 708).single()
                server.files.getValue(camp.fileId).tokens += "t-camp"
                val theirs = Random(708).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99)
                val receiver = Side("receiver", server, listOf(juniper))
                receiver.phone.library += receiver.song("TAG|Track 07|".toByteArray() + theirs, at = "Music/Rips/Track 07.mp3")
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(token = "t-camp"))))
                server.holdGet = { go.await() }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId] == null) delay(10) }
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())

                // Its landing held at its ack, past its look at the Camp that held it; the next Camp plays it meanwhile.
                val atAck = CompletableDeferred<Unit>()
                server.beforeAck = { if (it == "t-camp" && atAck.complete(Unit)) acked.await() }
                go.complete(Unit)
                assertNotNull("the landing acks", withTimeoutOrNull(10_000) { atAck.await() })
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playableNow(camp.hash))
                acked.complete(Unit)
                // The move into camp/ comes after the write that saves it.
                val copy = File(receiver.root, "camp/${camp.fileId}.${camp.ext}")
                withTimeoutOrNull(10_000) { while (files.incoming.value[camp.fileId]?.stage != FileStage.SAVED || !copy.isFile) delay(10) }
                assertEquals(FileStage.SAVED, files.incoming.value[camp.fileId]?.stage)
                assertTrue("theirs kept for the Camp playing it", copy.isFile)
                assertNotNull("that Camp reads theirs", files.source(camp.fileId))

                mark.writeText("")
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("that Camp's end ran", mark.exists())
                assertFalse("theirs goes with it", copy.exists())
            }
        } finally {
            go.complete(Unit)
            acked.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `A Camp's fetch that comes after its Camp's end writes nothing down and queues no download (c5, council r8f)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CountDownLatch(1)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 709).single()
                server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-camp")
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); 1_000L })
                val files = receiver.files(scope, windowRecords = 8)
                // The book's flow runs for as long as the scope: what runs past it is the fetch's and the end's work.
                val idle = scope.coroutineContext[Job]!!.children.count { it.isActive }
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card"))))
                receiver.phone.library += receiver.song(Random(710).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertEquals(FileStep.FAILED, files.receive(camp.fileId))
                assertEquals(FileStage.OTHER_COPY, files.incoming.value[camp.fileId]?.stage)

                // No thanks held in its change, so the Camp's fetch of the file waits for it.
                val held = CountDownLatch(1)
                hook = {
                    held.countDown()
                    go.await(10, TimeUnit.SECONDS)
                }
                armed.set(true)
                val declined = scope.async { files.decline(camp.fileId) }
                assertTrue("No thanks holds the file", held.await(10, TimeUnit.SECONDS))
                val queued = receiver.phone.receives.size
                val fetched = server.gets.size
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                files.ended()
                go.countDown()
                assertEquals(true, withTimeoutOrNull(10_000) { declined.await() })
                withTimeoutOrNull(10_000) { while (scope.coroutineContext[Job]!!.children.count { it.isActive } > idle) delay(10) }
                assertNull("nothing written down", files.incoming.value[camp.fileId])
                assertEquals("no download queued", queued, receiver.phone.receives.size)
                assertEquals("nothing fetched", fetched, server.gets.size)
            }
        } finally {
            go.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `A Camp's temporary copy whose look ends the Camp goes with that Camp (c5, council r8f)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 711).single()
                val receiver = Side("receiver", server, listOf(juniper))
                val copy = File(receiver.root, "camp/${camp.fileId}.${camp.ext}").apply { parentFile?.mkdirs() }.apply { writeText("audio") }
                lateinit var files: SongFiles
                // The Camp ends in the look at its copy that the Camp's play asks for.
                val ending = AtomicBoolean(false)
                files = receiver.files(scope, windowRecords = 8, io = Dispatchers.Unconfined, lookMs = 0, onDisk = { file ->
                    if (ending.compareAndSet(true, false)) files.ended()
                    file.isFile
                })
                files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), FileStage.SAVED, saved = copy.path, at = 900, temporary = true)))
                val mark = File(receiver.root, "camp/mark").apply { writeText("") }
                ending.set(true)
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                assertFalse("the Camp ended in its play's look", ending.get())
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                assertFalse("the Camp end ran", mark.exists())
                assertNull("the copy goes with that Camp", files.incoming.value[camp.fileId])
                assertFalse("its file too", copy.exists())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A Camp's play that began before the Camp ended never lowers the next Camp's hold on the song (c5, council r8f)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CountDownLatch(1)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 712).single()
                server.files.getValue(camp.fileId).tokens += "t-card"
                val receiver = Side("receiver", server, listOf(juniper))
                // A saved copy of the song whose file went since: the first Camp's play waits in its look at it, once.
                val gone = File(receiver.root, "saved/Paper Lantern.mp3")
                val holding = AtomicBoolean(false)
                val held = CountDownLatch(1)
                val files = receiver.files(scope, windowRecords = 8, io = Dispatchers.Unconfined, lookMs = 50, onDisk = { file ->
                    if (file.path == gone.path && holding.compareAndSet(true, false)) {
                        held.countDown()
                        go.await(10, TimeUnit.SECONDS)
                    }
                    file.isFile
                })
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card"))))
                receiver.phone.library += receiver.song(Random(713).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
                assertEquals(FileStep.FAILED, files.receive(camp.fileId))
                val saved = "G".padEnd(22, 'g')
                files.putIncoming(files.incoming.value.values.toList() + IncomingFile(saved, null, lantern, camp.copy(fileId = saved, token = null), FileStage.SAVED, saved = gone.path, at = 900))
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playableNow(camp.hash))
                delay(60)

                holding.set(true)
                var first: SongRef? = null
                val earlier = thread { first = files.playable(camp.hash) }
                assertTrue("the first Camp's play looks", held.await(10, TimeUnit.SECONDS))
                files.ended()
                // The next Camp plays it meanwhile; the first Camp's play then ends.
                assertEquals(SongRef("kjbfile://${camp.fileId}"), files.playable(camp.hash))
                go.countDown()
                earlier.join(10_000)
                assertEquals(SongRef("kjbfile://${camp.fileId}"), first)
                // No thanks keeps it for the Camp playing it.
                assertTrue(files.decline(camp.fileId))
                assertEquals("kept for the next Camp", true, files.incoming.value[camp.fileId]?.temporary)
            }
        } finally {
            go.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `A Camp end gives back no token of a song the next Camp holds, though that Camp's landing acks it meanwhile (c5, council r8f)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
        val go = CountDownLatch(1)
        val first = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (one, two, saving) = campFiles(server, scope, 714, 715, 716)
                server.files.getValue(one.fileId).tokens.run {
                    clear()
                    addAll(listOf("t-card1", "t-camp1"))
                }
                server.files.getValue(two.fileId).tokens.run {
                    clear()
                    addAll(listOf("t-card2", "t-camp2"))
                }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                // The book's flow runs for as long as the scope: what runs past it is the end's and the landings' work.
                val idle = scope.coroutineContext[Job]!!.children.count { it.isActive }
                // Two friends' cards the Camp takes: the first one's download stops each time, the second's after its first run.
                files.putIncoming(
                    listOf(
                        IncomingFile(one.fileId, juniper.id, lantern, one.copy(campId = null, token = "t-card1"), FileStage.HELD, at = 900),
                        IncomingFile(two.fileId, juniper.id, lantern, two.copy(campId = null, token = "t-card2"), FileStage.HELD, at = 901),
                    ),
                )
                val runs = AtomicInteger()
                val stopped = CompletableDeferred<Unit>()
                server.holdGet = { file ->
                    if (file == one.fileId) throw IllegalStateException("stopped")
                    if (runs.incrementAndGet() == 2 && stopped.complete(Unit)) throw IllegalStateException("stopped")
                }
                files.fetch(one.copy(token = "t-camp1"), CampFetch.TEMPORARY)
                files.fetch(two.copy(token = "t-camp2"), CampFetch.TEMPORARY)
                // Both cards the Camp's before it ends: a fetch still to write its row then writes none, and has no token to give back.
                assertNotNull("the Camp took both cards", withTimeoutOrNull(10_000) { files.incoming.first { rows -> listOf(one, two).all { rows[it.fileId]?.card != null } } })
                withTimeoutOrNull(10_000) { stopped.await() }
                // Get it on the second during the Camp: that card's own download from now on.
                files.download(two.fileId)
                assertEquals(FileStage.WAITING, files.incoming.value[two.fileId]?.card?.stage)
                assertEquals(false, files.incoming.value[two.fileId]?.temporary)

                // A Save holds the landing, so the Camp end's write waits.
                val part = File(receiver.root, "camp/${saving.fileId}.${saving.ext}").apply { parentFile?.mkdirs() }.apply { writeText("audio") }
                files.putIncoming(files.incoming.value.values.toList() + IncomingFile(saving.fileId, null, lantern, saving.copy(token = "t-saving"), FileStage.SAVED, saved = part.path, at = 902, temporary = true))
                val atSongs = CountDownLatch(1)
                val once = AtomicBoolean(true)
                receiver.phone.beforeSongs = {
                    if (once.compareAndSet(true, false)) {
                        atSongs.countDown()
                        go.await(10, TimeUnit.SECONDS)
                    }
                }
                val kept = scope.async { files.keep(saving.fileId) }
                assertTrue("the Save holds the landing", atSongs.await(10, TimeUnit.SECONDS))
                val mark = File(receiver.root, "camp/mark").apply { writeText("") }
                files.ended()
                assertTrue("the end has not written yet", mark.exists())
                // The next Camp plays the second from its part.
                assertEquals(SongRef("kjbfile://${two.fileId}"), files.playable(two.hash))

                // The end gives back the first one's Camp token, held at that ack.
                val acks = CopyOnWriteArrayList<String>()
                val atFirst = CompletableDeferred<Unit>()
                server.beforeAck = { token ->
                    acks += token
                    if (token == "t-camp1" && atFirst.complete(Unit)) first.await()
                }
                go.countDown()
                assertNotNull("the Save answered", withTimeoutOrNull(10_000) { kept.await() })
                assertNotNull("the end gives the first one's back", withTimeoutOrNull(10_000) { atFirst.await() })
                // The next Camp's landing of the second meanwhile, its Camp token acked there.
                assertEquals(FileStep.DONE, files.receive(two.fileId))
                assertEquals(FileStage.SAVED, files.incoming.value[two.fileId]?.stage)
                first.complete(Unit)
                withTimeoutOrNull(10_000) { while (scope.coroutineContext[Job]!!.children.count { it.isActive } > idle) delay(10) }
                assertTrue("t-camp1" in server.ackTokens)
                assertEquals("the second's Camp token acked once", 1, acks.count { it == "t-camp2" })
            }
        } finally {
            go.countDown()
            first.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `Camp ownership holds over random runs (c5, council r8f)`() {
        // A local soak runs more, or one run alone: KJB_WORLD_SEEDS=1-1000, KJB_WORLD_SEEDS=19.
        val seeds = System.getenv("KJB_WORLD_SEEDS")?.split('-')?.map(String::toInt)?.let { it.first()..it.last() } ?: 1..WORLD_SEEDS
        val failures = seeds.mapNotNull { seed ->
            try {
                CampWorld(seed).run(WORLD_STEPS)
                null
            } catch (e: AssertionError) {
                e.message
            }
        }
        assertTrue("${failures.size} of ${seeds.count()} runs broke:\n" + failures.joinToString("\n") { it.lineSequence().first() } + "\n\n" + failures.joinToString("\n\n"), failures.isEmpty())
    }

    /**
     * One phone's random run of Camps over three Camp songs (another version here, the same audio here, neither) and two
     * friends' cards, through the real entry points, each step waited out till the run is quiet: the ownership invariants of
     * songfiles-2-ownership.md (1, 4 and 5 after each step; 2 and 3 once every gate is open and every Camp ended). One op ends a
     * Camp while a landing holds the landing lock and begins the next before that end's write (council r9).
     */
    private inner class CampWorld(private val seed: Int) {
        private val random = Random(seed)
        private val steps = ArrayList<String>()
        private val time = java.util.concurrent.atomic.AtomicLong(1_000)
        private val server = FakeFiles { time.get() }
        private val auk = friend("f-auk", "Auk")
        private val kit = friend("f-kit", "Kit")

        /** Run at the clock's next read, inside whatever change reads it then: an op of the live Camp's. */
        private val inline = AtomicReference<(() -> Unit)?>(null)
        private val receiver = Side("world-$seed", server, listOf(auk, kit), clock = { inline.getAndSet(null)?.invoke(); time.incrementAndGet() })
        private val sending = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var scope = runScope()
        private lateinit var files: SongFiles
        private lateinit var other: SongFile
        private lateinit var same: SongFile
        private lateinit var plain: SongFile
        private val songs = HashMap<String, CardSong>()

        /** Each file's download gate, open or not, and the GETs held at one. */
        private val open: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val gets = java.util.concurrent.ConcurrentLinkedQueue<String>()

        /** The landing gate: armed, the next ack, library look or look for the same audio waits there till it opens. */
        private val landingArmed = AtomicBoolean(false)
        private val landingOpen = AtomicBoolean(true)
        private val landings = AtomicInteger()

        /** The pending end's song: its landing is held at its finish ack, inside the landing lock (S:1340), and nowhere else. */
        @Volatile private var landingFor: String? = null

        /** What runs in the scope for as long as it lives (the book's flow): not the run's work. */
        private var idle = 0

        /** The one job [SongFiles.start] leaves running, which reads the lists on: not the run's work either. */
        private var standing: Job? = null

        @Volatile private var live = false

        /** A Camp ended and the next not begun: rows that turn temporary meanwhile are an ended Camp's too (inv 5). */
        @Volatile private var between = false

        /** Set by a restart from its kill till the new run: a landing held at the gate stops there. */
        @Volatile private var killed = false
        private val handed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        /** The token the live Camp's host gave for each song: a second fetch of the song in that Camp carries it. */
        private val campGrants = java.util.concurrent.ConcurrentHashMap<String, String>()

        /** The live Camp's fetches by file, their tokens: its own once a Camp row with that token is in the book. */
        private val fetching = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val ledger: MutableSet<Pair<String, Long>> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val acks = CopyOnWriteArrayList<String>()
        private val granted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val unaccounted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val cards = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

        /** Cards sent again by token, as received runs them: one a restart kills mid-way never reached the book. */
        private val sent = java.util.concurrent.ConcurrentHashMap<String, Job>()
        private val haves = java.util.concurrent.ConcurrentHashMap<String, Int>()
        private var tokens = 0

        /** An invariant broken inside a change, where a throw would only stop that change: failed at the step's probe. */
        private val broken = AtomicReference<String?>(null)

        fun run(count: Int) {
            try {
                setUp()
                repeat(count) { step ->
                    val op = op()
                    steps += "$step: $op"
                    quiet()
                    snapshot()
                    probe()
                }
                if (live) end()
                steps += "close: every gate open"
                open += listOf(other.fileId, same.fileId, plain.fileId)
                landingOpen.set(true)
                landingArmed.set(false)
                inline.set(null)
                quiet()
                snapshot()
                probe()
                settled()
            } finally {
                landingOpen.set(true)
                open += listOf(other.fileId, same.fileId, plain.fileId)
                scope.cancel()
                sending.cancel()
            }
        }

        /** The run's scope, as KJB's: a throw in it fails the run at its next probe. */
        private fun runScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> broken.compareAndSet(null, "uncaught $e") })

        private fun fail(what: String): Nothing = throw AssertionError("seed $seed: $what\n" + steps.joinToString("\n"))

        private fun setUp() {
            val (a, b, c) = campFiles(server, sending, 900 + 3 * seed, 901 + 3 * seed, 902 + 3 * seed)
            other = a
            same = b
            plain = c
            songs[a.fileId] = lantern
            songs[b.fileId] = lantern
            songs[c.fileId] = CardSong("Harbour Bells", "Rook Ames", "Low Tide", 333_000)
            val theirs = Random(901 + 3 * seed).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99)
            receiver.phone.library += receiver.song(Random(seed).nextBytes(4_000), at = "Music/HG/Paper Lantern (Live).mp3")
            receiver.phone.library += receiver.song("TAG|Track 07|".toByteArray() + theirs, at = "Music/Rips/Track 07.mp3")
            receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
            server.holdGet = { file ->
                if (file !in open) {
                    gets += file
                    try {
                        while (file !in open) delay(5)
                    } finally {
                        gets.remove(file)
                    }
                }
            }
            server.beforeAck = { token ->
                if (landingFor.let { it == null || campGrants[it] == token } && landingArmed.compareAndSet(true, false)) {
                    landings.incrementAndGet()
                    try {
                        val until = System.nanoTime() + 10_000_000_000
                        while (!landingOpen.get() && !killed && System.nanoTime() < until) delay(5)
                    } finally {
                        landings.decrementAndGet()
                    }
                    if (killed) throw kotlinx.coroutines.CancellationException("killed")
                }
                // Counted once it goes: one a restart stopped at the gate never reached the server.
                acks += token
            }
            receiver.phone.beforeSongs = ::atLanding
            receiver.phone.beforeSame = ::atLanding
            files = receiver.files(scope, windowRecords = 8, io = Dispatchers.Unconfined, lookMs = 5)
            idle = scope.coroutineContext[Job]!!.children.count { it.isActive }
            runBlocking {
                tellTags()
                // Half the runs without Auk's card, so a Camp's copy of the other version is no card's (writer-b, council r9).
                if (random.nextBoolean()) files.received(auk, Message.Share("c-auk", time.get(), Card(CardKind.SONG, listOf(lantern), file = grant(other).copy(campId = null))))
                files.received(kit, Message.Share("c-kit", time.get(), Card(CardKind.SONG, listOf(songs.getValue(plain.fileId)), file = grant(plain).copy(campId = null, onRequest = true))))
            }
            files.incoming.value.values.forEach { cards[it.fileId] = it.file.token!! to it.at }
        }

        /** The Camp songs' cards, as each Camp's member hears them: their tags for the name each is saved under. */
        private suspend fun tellTags() = listOf(other, same, plain).forEach { file ->
            files.received(wren, Message.Share("t-${file.fileId}", time.get(), Card(CardKind.SONG, listOf(songs.getValue(file.fileId)), file = file.copy(token = null))))
        }

        private fun atLanding() {
            if (landingFor != null || !landingArmed.compareAndSet(true, false)) return
            landings.incrementAndGet()
            val until = System.nanoTime() + 10_000_000_000
            while (!landingOpen.get() && !killed && System.nanoTime() < until) Thread.sleep(5)
            landings.decrementAndGet()
            if (killed) throw kotlinx.coroutines.CancellationException("killed")
        }

        /** A new token for [file], granted on the server. */
        private fun grant(file: SongFile): SongFile {
            val token = "w${tokens++}"
            synchronized(server) { server.files.getValue(file.fileId).tokens += token }
            granted += token
            return file.copy(token = token)
        }

        private fun pick() = listOf(other, same, plain)[random.nextInt(3)]

        private fun name(file: SongFile) = listOf("other", "same", "plain")[listOf(other, same, plain).indexOf(file)]

        private fun begin() {
            live = true
            between = false
        }

        private fun op(): String {
            val file = pick()
            val name = name(file)
            return when (random.nextInt(100)) {
                in 0 until 40, in 90 until 98 -> if (live) campOp(random.nextInt(100), file, name) else "begin".also { begin() }
                in 40 until 52 -> "open $name".also { open += file.fileId }
                in 52 until 56 -> "job $name".also { scope.launch { files.receive(file.fileId) } }
                in 56 until 62 -> "hold landing".also {
                    landingOpen.set(false)
                    landingArmed.set(true)
                }
                in 62 until 70 -> "release landing".also {
                    landingArmed.set(false)
                    landingOpen.set(true)
                }
                in 70 until 75 -> "No thanks $name".also {
                    exempt(file.fileId)
                    scope.launch { files.decline(file.fileId) }
                }
                in 75 until 80 -> "Save $name".also {
                    exempt(file.fileId)
                    scope.launch { files.keep(file.fileId) }
                }
                in 80 until 85 -> "Get it $name".also {
                    cards.remove(file.fileId)
                    scope.launch { files.download(file.fileId) }
                }
                in 85 until 90 -> {
                    val friend = if (file == plain) kit else auk
                    exempt(file.fileId)
                    haves[file.fileId] = told(file.fileId)
                    val card = grant(file).copy(campId = null, onRequest = file == plain)
                    sent[card.token!!] = scope.launch { files.received(friend, Message.Share("again-${tokens}", time.get(), Card(CardKind.SONG, listOf(songs.getValue(file.fileId)), file = card))) }
                    "card again $name ${card.token}"
                }
                else -> "restart".also { restart() }
            }
        }

        /** The live Camp's ops: its end, one under a held landing, a fetch, a play, a readiness check, a song let go, or one of them inside the next change. */
        private fun campOp(roll: Int, file: SongFile, name: String): String = when (roll) {
            in 0 until 10 -> "end".also { synchronized(this) { end() } }
            in 10 until 22 -> pendingEnd()
            else -> synchronized(this) {
                when (roll) {
                    in 22 until 40 -> "fetch $name ${fetch(file, CampFetch.entries[random.nextInt(CampFetch.entries.size)])}"
                    in 40 until 52 -> "play $name ${play(file)}"
                    in 52 until 58 -> "playableNow $name ${play(file, now = true)}"
                    in 58 until 66 -> "ready $name ${ready(file)}"
                    in 66 until 76 -> "played $name".also {
                        files.played(file.hash)
                        handed.remove(file.fileId)
                    }
                    else -> {
                        val what = random.nextInt(5)
                        inline.set {
                            synchronized(this) {
                                if (live) {
                                    when (what) {
                                        0 -> end()
                                        1 -> play(file)
                                        2 -> ready(file)
                                        3 -> play(file, now = true)
                                        else -> files.played(file.hash).also { handed.remove(file.fileId) }
                                    }
                                }
                            }
                        }
                        "inline ${listOf("end", "play", "ready", "playableNow", "played")[what]} $name"
                    }
                }
            }
        }

        /** The live Camp's fetch of [file]: the song is that Camp's from then, whatever an earlier end left of it. */
        private fun fetch(file: SongFile, how: CampFetch): String {
            // A second fetch of the song in the same Camp carries its row's token, as the host's grant does (S:812); a later Camp's
            // host grants its own.
            val token = files.incoming.value[file.fileId]?.takeIf { it.file.campId != null }?.file?.token?.takeIf { it == campGrants[file.fileId] }
            val fetched = token?.let { file.copy(token = it) } ?: grant(file)
            campGrants[file.fileId] = fetched.token!!
            // A fetch not yet seen in the book that a second one takes over: K1 or K2 unless its row shows, listed as either.
            if (how == CampFetch.STREAM) unaccounted += fetched.token!! else fetching.put(file.fileId, fetched.token!!)?.takeIf { it != fetched.token }?.let(unaccounted::add)
            files.fetch(fetched, how)
            return "$how ${fetched.token}"
        }

        /**
         * A Camp ends while a landing holds the landing lock, so its write waits; the next Camp begins and plays, readies, looks
         * at and fetches the songs before that write (r6 Grok B1, r7 Grok B1). Its first fetch lands into the held gate; the
         * end comes inside a second fetch's change when the clock is read there.
         */
        private fun pendingEnd(): String {
            val log = ArrayList<String>()
            // The other version most often: a KEEP copy of it lands temporary once the next Camp plays it (writer-b's order).
            val first = if (random.nextBoolean()) other else pick()
            open += first.fileId
            landingFor = first.fileId
            landingOpen.set(false)
            landingArmed.set(true)
            log += "hold landing"
            log += "fetch ${name(first)} " + synchronized(this) { fetch(first, if (random.nextBoolean()) CampFetch.TEMPORARY else CampFetch.KEEP) }
            // Held once its ack takes the gate; a fetch whose row is not under way with its token (K2, a dead one, landed) holds nothing.
            val until = System.nanoTime() + 1_000_000_000
            val shown = System.nanoTime() + 100_000_000
            while (landingArmed.get() && live && System.nanoTime() < until && !still() && (System.nanoTime() < shown || files.incoming.value[first.fileId]?.let { it.file.token == campGrants[first.fileId] && it.stage in setOf(FileStage.WAITING, FileStage.RECEIVING) } == true)) Thread.sleep(5)
            log += "held ${landings.get()}"
            // A Camp fetches only while it lives: once an end came (an earlier inline one, in the first fetch's change), a fetch is
            // the next Camp's.
            if (live) {
                val late = pick()
                if (random.nextBoolean()) open += late.fileId
                val inlineEnd: () -> Unit = { synchronized(this) { if (live) end() } }
                inline.getAndSet(inlineEnd)?.let { log += "replaced a pending inline op" }
                log += "inline end, fetch ${name(late)} " + synchronized(this) { fetch(late, if (random.nextBoolean()) CampFetch.TEMPORARY else CampFetch.KEEP) }
                // A change that reads no clock (`else -> book`) or waits on `pulling` never fires it: the end below comes instead.
                val ended = System.nanoTime() + 100_000_000
                while (live && System.nanoTime() < ended && !still()) Thread.sleep(5)
                inline.compareAndSet(inlineEnd, null)
            }
            if (live) synchronized(this) { end() }
            quiet()
            snapshot()
            begin()
            log += "begin"
            log += "play ${name(first)} ${playSoon(first, now = random.nextBoolean())}"
            repeat(2 + random.nextInt(3)) {
                val file = pick()
                log += when (random.nextInt(4)) {
                    0 -> "play ${name(file)} ${playSoon(file, now = false)}"
                    1 -> "playableNow ${name(file)} ${playSoon(file, now = true)}"
                    2 -> "ready ${name(file)} " + synchronized(this) { ready(file) }
                    else -> if (!live) "no Camp to fetch ${name(file)}" else {
                        "fetch ${name(file)} " + synchronized(this) { fetch(file, CampFetch.entries[random.nextInt(CampFetch.entries.size)]) } + ", play ${playSoon(file, now = false)}"
                    }
                }
            }
            landingArmed.set(false)
            landingOpen.set(true)
            landingFor = null
            log += "release landing"
            return "pending end: " + log.joinToString("; ")
        }

        /** A play that waits a little for the song's first record while its row is there. */
        private fun playSoon(file: SongFile, now: Boolean): SongRef? {
            val until = System.nanoTime() + 100_000_000
            while (true) {
                synchronized(this) { play(file, now) }?.let { return it }
                if (files.incoming.value[file.fileId] == null || System.nanoTime() > until || still()) return null
                Thread.sleep(10)
            }
        }

        private fun play(file: SongFile, now: Boolean = false): SongRef? {
            val before = files.incoming.value[file.fileId]
            val streamed = file.fileId in files.streaming.value
            val ref = (if (now) runBlocking { files.playableNow(file.hash) } else files.playable(file.hash)) ?: return null
            if (ref.path == "kjbfile://${file.fileId}") {
                // One streaming throughout plays from its window ([SongFiles.source] reads it first), never the ended Camp's copy: as in ready.
                if (before?.temporary == true && (file.fileId to before.at) in ledger && !(streamed && file.fileId in files.streaming.value)) broken.compareAndSet(null, "5: an ended Camp's temporary copy of ${file.fileId} handed to a later Camp")
                handed += file.fileId
            }
            return ref
        }

        private fun ready(file: SongFile): Boolean {
            val rows = files.incoming.value.values.filter { it.file.hash == file.hash }
            val ready = files.ready(file.hash, 0, 1_000)
            if (ready && file.fileId !in files.streaming.value && rows.isNotEmpty() && rows.all { it.temporary && (it.fileId to it.at) in ledger }) broken.compareAndSet(null, "5: an ended Camp's temporary copy of ${file.fileId} ready for a later Camp")
            // A saved row is ready through playable, which claims it when it hands out its part: the same answer again here.
            if (ready && file.fileId !in files.streaming.value && rows.any { it.stage == FileStage.SAVED } && files.playable(file.hash)?.path == "kjbfile://${file.fileId}") handed += file.fileId
            return ready
        }

        private fun end() {
            files.incoming.value.values.filter { it.temporary }.forEach { row ->
                ledger += row.fileId to row.at
                if (row.card == null) row.file.token?.let(unaccounted::add)
            }
            live = false
            between = true
            handed.clear()
            fetching.values.filterNot(::inBook).forEach(unaccounted::add)
            fetching.clear()
            campGrants.clear()
            files.ended()
        }

        /** Held by a row or the card it holds: a token exempt from invariant 3 only when not. */
        private fun inBook(token: String) = files.incoming.value.values.any { it.file.token == token || it.card?.file?.token == token }

        /** The user's own Save, No thanks or a card sent again on [fileId]: their part and card are theirs to change. */
        private fun exempt(fileId: String) {
            handed.remove(fileId)
            fetching.remove(fileId)?.takeUnless(::inBook)?.let(unaccounted::add)
            cards.remove(fileId)
        }

        private fun restart() {
            inline.set(null)
            files.incoming.value.values.filter { it.temporary && it.card == null }.forEach { row -> row.file.token?.let(unaccounted::add) }
            val stopped = scope.coroutineContext[Job]!!
            // A kill: what waits at a gate goes no further, and the gates open after it so nothing holds up the join.
            sent.filterValues { it.isActive }.keys.filterNot(::inBook).forEach(unaccounted::add)
            killed = true
            scope.cancel()
            open += listOf(other.fileId, same.fileId, plain.fileId)
            landingOpen.set(true)
            landingArmed.set(false)
            runBlocking { withTimeoutOrNull(10_000) { stopped.children.forEach { it.join() } } }
            killed = false
            live = false
            between = false
            handed.clear()
            fetching.values.forEach(unaccounted::add)
            fetching.clear()
            campGrants.clear()
            open.clear()
            scope = runScope()
            files = receiver.files(scope, windowRecords = 8, io = Dispatchers.Unconfined, lookMs = 5)
            idle = scope.coroutineContext[Job]!!.children.count { it.isActive }
            runBlocking {
                files.start()
                tellTags()
            }
            val until = System.nanoTime() + 10_000_000_000
            // The one still reading them at the next look: a look at what holds a song reads them for a moment too.
            var reading = emptyList<Job>()
            while (true) {
                val before = reading
                reading = scope.coroutineContext[Job]!!.children.filter { job -> receiver.phone.listing.any { job.holds(it) } }.toList()
                if (reading.size == 1 && reading == before) break
                if (System.nanoTime() > until) fail("the lists are not read on") else Thread.sleep(5)
            }
            standing = reading.single()
        }

        private fun Job.holds(other: Job): Boolean = this === other || children.any { it.holds(other) }

        /** The run's jobs going, and those of them held at a gate still shut. */
        private fun busy() = scope.coroutineContext[Job]!!.children.count { it.isActive && it !== standing } - idle

        // One let through, though not woken yet, runs on till done (soak seed 132, council r10).
        private fun gated() = gets.count { it !in open } + if (landingOpen.get()) 0 else landings.get()

        /** Every job done or held at a shut gate, on two looks 5 ms apart: nothing changes till the next op. */
        private fun still(): Boolean = busy() <= gated() && Thread.sleep(5).let { busy() <= gated() }

        /** Waits till every child of the run is done, held at a gate, or still with a gate held and nothing changing. */
        private fun quiet() {
            val until = System.nanoTime() + 10_000_000_000
            var last: Any? = null
            var same = 0
            var calm = 0
            while (true) {
                val busy = busy()
                val gated = gated()
                if (busy == 0) return
                // Held only when two polls agree.
                if (busy <= gated && calm++ > 0) return
                if (busy > gated) calm = 0
                val held = gated + files.streaming.value.size
                val now = listOf(File(receiver.root, "huddle-files.json").takeIf { it.isFile }?.readText(), files.incoming.value, gated, files.streaming.value)
                if (held > 0 && now == last) {
                    // 10 polls 5 ms apart: 50 ms with nothing changing (council r10).
                    if (++same >= 10) return
                } else {
                    same = 0
                }
                last = now
                if (System.nanoTime() > until) fail("never quiet: $busy running, $held held")
                Thread.sleep(5)
            }
        }

        private fun snapshot() {
            synchronized(this) {
                // A live Camp's fetch claims its song once its row shows with the fetch's token (S:1768): out of the ledger from then.
                fetching.entries.removeIf { (fileId, token) ->
                    val shown = files.incoming.value[fileId]?.takeIf { it.file.campId != null && it.file.token == token } != null
                    if (shown) ledger.removeIf { it.first == fileId }
                    shown && handed.add(fileId)
                }
                if (between) files.incoming.value.values.filter { it.temporary }.forEach { row -> ledger += row.fileId to row.at }
            }
        }

        /** Invariants 1 and 4 after each step, and the HAVEs (3) told so far. */
        private fun probe() {
            broken.get()?.let(::fail)
            val dir = receiver.dir.list().orEmpty().toList()
            val camp = File(receiver.root, "camp")
            handed.takeIf { live }.orEmpty().forEach { fileId ->
                if (fileId in files.streaming.value) return@forEach
                val row = files.incoming.value[fileId] ?: fail("1: the live Camp's $fileId left the book")
                val here = when (row.stage) {
                    FileStage.WAITING, FileStage.RECEIVING -> row.got == 0 || dir.any { it.startsWith(fileId) }
                    FileStage.SAVED -> File(camp, "$fileId.${row.file.ext}").isFile || !row.had && row.saved?.let { File(it).isFile } == true
                    FileStage.OTHER_COPY -> dir.any { it.startsWith(fileId) }
                    else -> false
                }
                if (!here) fail("1: the live Camp's $fileId has no part: $row")
            }
            cards.forEach { (fileId, card) ->
                val (token, at) = card
                // Or answered by the Camp's own copy kept, which takes the card's token (c5).
                if (files.incoming.value.values.none { it.fileId == fileId && (it.stage == FileStage.SAVED && !it.temporary || it.card?.let { held -> held.file.token == token && held.at == at } ?: (it.friendId != null && it.file.token == token && it.at == at)) }) {
                    fail("4: the friend's card of $fileId ($token) is gone")
                }
            }
            listOf(other, same, plain).forEach { file ->
                if (told(file.fileId) > (haves[file.fileId] ?: 0) + 1) fail("3: HAVE told ${told(file.fileId)} times for ${file.fileId}")
            }
        }

        private fun told(fileId: String) = receiver.friends.posts.count { (it.third as? Message.CampSignal)?.let { signal -> signal.type == CampSignalType.HAVE && signal.fileId == fileId } == true }

        /** Invariants 2 and 3 with every Camp ended and every gate open. */
        private fun settled() {
            val rows = files.incoming.value
            rows.values.firstOrNull { it.temporary }?.let { fail("2: a temporary copy of ${it.fileId} left") }
            File(receiver.root, "camp").list().orEmpty().takeIf { it.isNotEmpty() }?.let { fail("2: ${it.toList()} left in camp/") }
            receiver.dir.list().orEmpty().filter { it.substringBefore('.') !in rows }.takeIf { it.isNotEmpty() }?.let { fail("2: parts $it left") }
            acks.groupingBy { it }.eachCount().filter { it.value > 1 }.takeIf { it.isNotEmpty() }?.let { fail("3: acked twice: $it") }
            val owed = receiver.owed()
            val held = rows.values.flatMap { listOfNotNull(it.file.token, it.card?.file?.token) }
            (granted - acks.toSet() - owed.toSet() - held.toSet() - unaccounted).takeIf { it.isNotEmpty() }?.let { fail("3: tokens $it neither acked, owed nor held") }
        }
    }

    @Test
    fun `A Camp end stops a Camp's copy only as the book says then, and one a card wants keeps its part (c5, council r2)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp, other) = campFiles(server, scope, 257, 258)
                server.files.getValue(camp.fileId).tokens += listOf("t-camp", "t-card", "t-card2")
                server.files.getValue(other.fileId).tokens += listOf("t-camp", "t-card")
                // The clock's next read after this is set: the card comes again with a new token at that moment.
                val armed = AtomicBoolean(false)
                var hook: () -> Unit = {}
                val receiver = Side("receiver", server, listOf(juniper), clock = { if (armed.compareAndSet(true, false)) hook(); 1_000L })
                receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(
                    listOf(
                        // A card asked for that another Camp copy holds: the Camp end reads the clock for it.
                        IncomingFile(other.fileId, null, lantern, other.copy(token = "t-camp"), at = 900, temporary = true, card = IncomingFile(other.fileId, juniper.id, lantern, other.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900, yes = true)),
                        // The Camp's copy coming part way, holding a card left on the server.
                        IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), at = 900, temporary = true, card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)),
                    ),
                )
                val part = File(receiver.dir, "${camp.fileId}.${camp.ext}")
                val go = CompletableDeferred<Unit>()
                server.holdGet = { if (server.gets.isNotEmpty()) go.await() }
                assertNotNull(files.source(camp.fileId))
                withTimeoutOrNull(10_000) { while (server.gets.isEmpty() || !part.isFile) delay(10) }
                assertTrue(files.getCopy(juniper.id, lantern))

                // Before the Camp end's write when it reads the clock outside the book's lock; under it, this waits out its deadline
                // and the card comes after the write.
                val raced = AtomicBoolean(false)
                var resent: Job? = null
                hook = {
                    resent = scope.launch { files.received(juniper, Message.Share("m2", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2")))) }
                    val until = System.nanoTime() + 500_000_000L
                    while (files.incoming.value[camp.fileId]?.card?.file?.token != "t-card2" && System.nanoTime() < until) Thread.sleep(5)
                    raced.set(files.incoming.value[camp.fileId]?.card?.file?.token == "t-card2")
                }
                val mark = File(receiver.root, "camp/mark").apply { parentFile?.mkdirs() }.apply { writeText("") }
                armed.set(true)
                files.ended()
                withTimeoutOrNull(10_000) { while (mark.exists()) delay(10) }
                withTimeoutOrNull(10_000) { resent?.join() }
                val row = files.incoming.value.getValue(camp.fileId)
                if (raced.get()) {
                    // The card wanted it as the Camp ended: its download goes on from the part here.
                    assertEquals("goes on as the card's", FileStage.WAITING, row.stage)
                    assertTrue("its part kept", part.isFile)
                } else {
                    // Not yet: the Camp's copy stopped with its Camp, and the card sent again comes as a download of its own.
                    assertFalse("the Camp's part gone", part.isFile)
                    assertEquals("t-card2", row.file.token)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A friend's card sent again onto a Camp's copy and not saved is left for Download, and Download saves it (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val camp = heldCard(server, scope, 92, files)
                server.files.getValue(camp.fileId).tokens += "t-card2"
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                // Asked for juniper's copy since: the card sent again takes the held one's place and is kept at once, not saved.
                assertTrue(files.getCopy(juniper.id, lantern))
                receiver.phone.saveFails = true
                files.received(juniper, Message.Share("m2", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2"))))
                val parked = files.incoming.value.getValue(camp.fileId)
                assertEquals("left for Download", FileStage.HELD, parked.card?.stage)
                assertEquals("t-card2", parked.card?.file?.token)
                assertTrue(parked.temporary)

                receiver.phone.saveFails = false
                files.download(camp.fileId)
                val row = files.incoming.value.getValue(camp.fileId)
                assertEquals(FileStage.SAVED, row.stage)
                assertNull(row.card)
                assertNull("the slot cleared once acked", row.file.token)
                assertEquals("one copy", listOf(row.saved), receiver.phone.saves.toList())
                assertTrue("t-card2" in server.ackTokens)
                assertFalse(camp.fileId in server.files)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A Camp's copy of a friend's card whose own token is still owed is neither landed kept nor kept by Save till that ack goes (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                listOf(CampFetch.KEEP, CampFetch.TEMPORARY).forEachIndexed { n, how ->
                    val server = FakeFiles { 1_000L }
                    val receiver = Side("receiver-$n", server, listOf(juniper))
                    val files = receiver.files(scope, windowRecords = 8)
                    val camp = heldCard(server, scope, 87 + n, files)
                    // No answer to the Camp's own token's ack.
                    server.acksLeft = 0
                    files.fetch(camp.copy(token = "t-camp"), how)
                    while (server.calls.none { it.startsWith("ack") }) delay(10)
                    if (how == CampFetch.TEMPORARY) {
                        while (files.incoming.value[camp.fileId]?.stage != FileStage.SAVED) delay(10)
                        assertEquals("$how", KeepAnswer.NOT_SAVED, files.keep(camp.fileId))
                    } else {
                        assertEquals("$how", FileStep.RETRY, files.receive(camp.fileId))
                    }
                    val row = files.incoming.value.getValue(camp.fileId)
                    assertEquals("$how: not kept", if (how == CampFetch.TEMPORARY) FileStage.SAVED else FileStage.WAITING, if (row.stage == FileStage.RECEIVING) FileStage.WAITING else row.stage)
                    assertEquals("$how", how == CampFetch.TEMPORARY, row.temporary)
                    assertEquals("$how: the card still held", "t-card", row.card?.file?.token)
                    assertEquals("$how: its own token kept", "t-camp", row.file.token)
                    assertTrue("$how: the file still on the server", camp.fileId in server.files)
                    if (how == CampFetch.TEMPORARY) assertTrue("$how: nothing saved", receiver.phone.saves.isEmpty())

                    // The answers come again: the next try keeps it, both tokens given back.
                    server.acksLeft = Int.MAX_VALUE
                    if (how == CampFetch.TEMPORARY) assertEquals("$how", KeepAnswer.SAVED, files.keep(camp.fileId)) else assertEquals("$how", FileStep.DONE, files.receive(camp.fileId))
                    receiver.phone.receives.clear()
                    val next = receiver.files(scope, windowRecords = 8).also { it.start() }
                    val after = next.incoming.value.getValue(camp.fileId)
                    assertEquals("$how", FileStage.SAVED, after.stage)
                    assertNull("$how", after.card)
                    assertNull("$how: the slot cleared once acked", after.file.token)
                    assertEquals("$how: one copy", listOf(after.saved), receiver.phone.saves.toList())
                    assertEquals("$how", listOf("t-camp", "t-card"), server.ackTokens.toList())
                    assertFalse("$how", camp.fileId in server.files)
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A friend's song kept whose token is still on its row, a Camp's copy kept too, gives it back at the next start, and nothing else runs again (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (fileId, card) = sent(server, Random(89).nextBytes(200_000), scope)
            val receiver = Side("receiver", server, listOf(juniper))
            // A friend's card left on the server: auto download off, so a Camp end leaves it so.
            receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
            val file = card.file!!
            val saved = File(receiver.root, "saved/Kit Calloway - Paper Lantern.mp3").apply { parentFile?.mkdirs() }.apply { writeBytes(byteArrayOf(1)) }
            val files = receiver.files(scope)
            val camp = "T".repeat(22)
            val kept = "K".repeat(22)
            files.putIncoming(
                listOf(
                    IncomingFile(fileId, juniper.id, lantern, file, FileStage.SAVED, at = 900, saved = saved.path),
                    // A Camp's copy kept as a friend's card's own, that card's token still in its slot.
                    IncomingFile(kept, juniper.id, lantern, file.copy(fileId = kept, campId = "k".repeat(22), token = "t-card"), FileStage.SAVED, at = 900, saved = saved.path),
                    // Not given back: a kept one whose ack went, and a Camp's temporary copy whose token its friend's card still needs.
                    IncomingFile("D".repeat(22), juniper.id, lantern, file.copy(fileId = "D".repeat(22), token = null), FileStage.SAVED, at = 900, saved = saved.path),
                    IncomingFile(camp, null, lantern, file.copy(fileId = camp, campId = "k".repeat(22)), FileStage.SAVED, at = 900, saved = saved.path, temporary = true, card = IncomingFile(camp, juniper.id, lantern, file.copy(fileId = camp), FileStage.HELD, at = 900)),
                ),
            )
            files.resume()
            assertEquals("only the kept ones with a token, on any network", listOf(fileId to false, kept to false), receiver.phone.receives.toList())
            receiver.phone.receives.clear()
            val again = receiver.files(scope).also { it.start() }
            assertEquals("at the next start too", listOf(fileId to false, kept to false), receiver.phone.receives.toList())
            server.calls.clear()
            assertEquals(FileStep.DONE, again.receive(fileId))
            assertEquals("an ack, nothing fetched again", listOf("ack $fileId"), server.calls.toList())
            val row = again.incoming.value.getValue(fileId)
            assertEquals(FileStage.SAVED, row.stage)
            assertNull(row.file.token)
            assertEquals(saved.path, row.saved)
            server.calls.clear()
            assertEquals(FileStep.DONE, again.receive(kept))
            assertEquals("the Camp's kept copy: an ack, nothing fetched again", listOf("ack $kept"), server.calls.toList())
            assertNull(again.incoming.value.getValue(kept).file.token)
            assertTrue(receiver.phone.saves.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A friend's card sent again while a Camp's copy of it lands kept has its new token given back too (c5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val camp = heldCard(server, scope, 90, files)
                server.files.getValue(camp.fileId).tokens += "t-card2"
                // Asked for juniper's copy since, so the card sent again takes the held one's place.
                assertTrue(files.getCopy(juniper.id, lantern))
                val resent = CompletableDeferred<Unit>()
                // At the landing's first ack, under its lock: the card comes again with another token, in place before it goes on.
                server.beforeAck = { token ->
                    if (token == "t-camp" && !resent.isCompleted) {
                        resent.complete(Unit)
                        scope.launch { files.received(juniper, Message.Share("m2", 2_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-card2")))) }
                        while (files.incoming.value[camp.fileId]?.card?.file?.token != "t-card2") delay(10)
                    }
                }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                while (camp.fileId in server.files) delay(10)
                assertTrue(resent.isCompleted)
                assertNull(files.incoming.value.getValue(camp.fileId).card)
                assertEquals("the card sent again: its token given back", setOf("t-camp", "t-card", "t-card2"), server.ackTokens.toSet())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `KJB stopped while a Camp downloads a friend's card's file puts the card back, its part gone and the Camp's token given back (c5, Grok review)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 77)
                server.files.getValue(camp.fileId).tokens += listOf("t-other", "t-card", "t-camp")
                val receiver = Side("receiver", server, listOf(juniper))
                // A friend's card left on the server: auto download off, so a Camp end leaves it so.
                receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                val files = receiver.files(scope, windowRecords = 8)
                val held = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)
                files.putIncoming(listOf(held))
                // Some of it here, the rest held back: KJB stops there.
                server.holdGet = { if (server.gets.size == 1) go.await() }
                files.fetch(camp.copy(token = "t-camp"), CampFetch.KEEP)
                while ((files.incoming.value[camp.fileId]?.got ?: 0) == 0) delay(10)

                val again = receiver.files(scope, windowRecords = 8)
                again.start()
                assertEquals(held, again.incoming.value[camp.fileId])
                assertNull(again.playable(camp.hash))
                assertEquals(emptyList<String>(), receiver.dir.list().orEmpty().filter { it.startsWith(camp.fileId) })
                assertTrue("t-camp" in server.files.getValue(camp.fileId).acked)
                assertFalse("t-card" in server.files.getValue(camp.fileId).acked)
            }
        } finally {
            go.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `a Camp started as the last one ends gets its song though the last one held a friend's card for it (c5, critique 6)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (song, other) = campFiles(server, scope, 71, 72)
                server.files.getValue(song.fileId).tokens += listOf("t-card", "t-camp", "t-camp2")
                server.files.getValue(other.fileId).tokens += "t-b"
                val receiver = Side("receiver", server, listOf(juniper))
                // A friend's card left on the server: auto download off, so a Camp end leaves it so.
                receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                val files = receiver.files(scope, windowRecords = 8)
                val held = IncomingFile(song.fileId, juniper.id, lantern, song.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)
                files.putIncoming(listOf(held))
                files.fetch(song.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (files.incoming.value[song.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                // Another song lands as the Camp ends: the end waits for it.
                val landing = CompletableDeferred<Unit>()
                server.beforeAck = {
                    if (!landing.isCompleted) {
                        landing.complete(Unit)
                        delay(500)
                    }
                }
                files.fetch(other.copy(token = "t-b"), CampFetch.TEMPORARY)
                landing.await()
                files.ended()
                val next = song.copy(campId = "n".repeat(22), token = "t-camp2")
                files.fetch(next, CampFetch.TEMPORARY)

                withTimeoutOrNull(10_000) { while (files.incoming.value[song.fileId]?.let { it.stage == FileStage.SAVED && it.file.campId == next.campId } != true) delay(10) }
                val row = files.incoming.value.getValue(song.fileId)
                assertEquals(FileStage.SAVED, row.stage)
                assertEquals(next.campId, row.file.campId)
                assertEquals(held, row.card)
                assertNotNull(files.playable(song.hash))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a friend's card whose file ended while a Camp held it comes back expired (c5, critique 7)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                var now = 1_000L
                val server = FakeFiles { now }
                val (camp) = campFiles(server, scope, 78)
                server.files.getValue(camp.fileId).tokens += listOf("t-other", "t-card", "t-camp")
                val receiver = Side("receiver", server, listOf(juniper), clock = { now })
                val files = receiver.files(scope, windowRecords = 8)
                val held = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)
                files.putIncoming(listOf(held))
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                now = camp.expiresAt + 1
                files.ended()
                while (files.incoming.value[camp.fileId]?.friendId != juniper.id) delay(10)
                assertEquals(held.copy(stage = FileStage.EXPIRED), files.incoming.value[camp.fileId])
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Save on the Camp's copy of a friend's card keeps it as that card's own, landed or still coming (c5, critique 2)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CompletableDeferred<Unit>()
        val hold = java.util.concurrent.atomic.AtomicBoolean(false)
        val entered = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (landed, coming) = campFiles(server, scope, 73, 74)
                listOf(landed, coming).forEach { server.files.getValue(it.fileId).tokens += listOf("t-other", "t-card", "t-camp") }
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(listOf(landed, coming).map { IncomingFile(it.fileId, juniper.id, lantern, it.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900) })
                files.fetch(landed.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (files.incoming.value[landed.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                assertEquals(KeepAnswer.SAVED, files.keep(landed.fileId))
                val kept = files.incoming.value.getValue(landed.fileId)
                assertEquals(juniper.id, kept.friendId)
                assertNull(kept.card)
                assertFalse(kept.temporary)
                assertEquals(listOf(kept.saved), receiver.phone.saves)
                assertTrue("t-card" in server.files.getValue(landed.fileId).acked)

                // Still coming: Save makes it land kept, as theirs.
                server.holdGet = {
                    if (hold.get()) {
                        entered.complete(Unit)
                        go.await()
                    }
                }
                hold.set(true)
                files.fetch(coming.copy(token = "t-camp"), CampFetch.TEMPORARY)
                entered.await()
                assertEquals(KeepAnswer.SAVED, files.keep(coming.fileId))
                go.complete(Unit)
                // Changed on purpose (r2 slot): landed kept with the card's token in its slot, then that token acked and cleared.
                while (files.incoming.value[coming.fileId]?.let { it.stage == FileStage.SAVED && it.file.token == null } != true) delay(10)
                val came = files.incoming.value.getValue(coming.fileId)
                assertEquals(juniper.id, came.friendId)
                assertNull(came.card)
                assertFalse(came.temporary)
                assertEquals(2, receiver.phone.saves.size)
                assertTrue(server.files.getValue(coming.fileId).acked.containsAll(listOf("t-card", "t-camp")))

                files.ended()
                delay(300)
                assertEquals(kept, files.incoming.value[landed.fileId])
                assertEquals(came, files.incoming.value[coming.fileId])
            }
        } finally {
            go.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `Get a copy asked before a Camp takes that card's file is answered as a newer ask when their file comes (c5, critique 5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                var now = 1_000L
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 79)
                server.files.getValue(camp.fileId).tokens += listOf("t-other", "t-card", "t-camp", "t-ask")
                val receiver = Side("receiver", server, listOf(juniper), clock = { now })
                val files = receiver.files(scope, windowRecords = 8)
                files.putIncoming(listOf(IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)))
                now = 1_500
                assertTrue(files.getCopy(juniper.id, lantern))
                now = 2_000
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                now = 3_000
                files.received(juniper, Message.Share("m-ask", 3_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-ask"))))
                while (files.incoming.value[camp.fileId]?.temporary != false) delay(10)
                val row = files.incoming.value.getValue(camp.fileId)
                assertEquals(FileStage.SAVED, row.stage)
                assertEquals(juniper.id, row.friendId)
                assertEquals(listOf(row.saved), receiver.phone.saves)
                assertTrue("t-ask" in server.files.getValue(camp.fileId).acked)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp's copy granted with the very token of the friend's card it holds never gives that token back, however many runs land it (c5, critique 1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 80)
                server.files.getValue(camp.fileId).tokens += listOf("t-other", "t-same")
                val receiver = Side("receiver", server, listOf(juniper))
                // A friend's card left on the server: auto download off, so a Camp end leaves it so.
                receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                val files = receiver.files(scope, windowRecords = 8)
                val held = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-same"), FileStage.HELD, at = 900)
                files.putIncoming(listOf(held))
                files.fetch(camp.copy(token = "t-same"), CampFetch.TEMPORARY)
                while (files.incoming.value[camp.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                assertNull(files.incoming.value.getValue(camp.fileId).file.token)
                // The queued job's run, after the fetch's own.
                assertEquals(FileStep.DONE, files.receive(camp.fileId))
                assertFalse("t-same" in server.files.getValue(camp.fileId).acked)
                files.ended()
                while (files.incoming.value[camp.fileId] != held) delay(10)
                assertFalse("t-same" in server.files.getValue(camp.fileId).acked)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `their file come again under a new token while a Camp downloads it with the card's never ends that file on the server (c5 r11, Grok P2-1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val gos = ArrayList<CompletableDeferred<Unit>>()
        try {
            withTimeout(30_000) {
                for (sameAudio in listOf(false, true)) {
                    val go = CompletableDeferred<Unit>().also { gos += it }
                    val seed = if (sameAudio) 85 else 84
                    val server = FakeFiles { 1_000L }
                    val (camp) = campFiles(server, scope, seed)
                    val stored = server.files.getValue(camp.fileId)
                    // This phone is the file's last recipient: every other one gave its token back.
                    val others = stored.tokens.toList()
                    stored.tokens += listOf("t-same", "t-ask")
                    others.forEach { server.ackFile(camp.fileId, it) }
                    val receiver = Side("receiver-$seed", server, listOf(juniper))
                    val files = receiver.files(scope, windowRecords = 8)
                    files.putIncoming(listOf(IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-same"), FileStage.HELD, at = 900)))
                    server.holdGet = { if (server.gets.isEmpty()) go.await() }
                    // The Camp's grant reuses the card's own token.
                    files.fetch(camp.copy(token = "t-same"), CampFetch.TEMPORARY)
                    while (server.calls.none { it == "download" }) delay(10)
                    // The same audio here by now, or not: theirs, asked for, comes under a new token.
                    if (sameAudio) receiver.phone.library += receiver.song(Random(seed).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99), at = "Music/HG/Paper Lantern.mp3")
                    assertTrue(files.getCopy(juniper.id, lantern))
                    files.received(juniper, Message.Share("m-ask", 1_000, Card(CardKind.SONG, listOf(lantern), file = camp.copy(campId = null, token = "t-ask"))))
                    assertNotNull("sameAudio=$sameAudio: the file lives while the Camp downloads it", server.files[camp.fileId])
                    go.complete(Unit)
                    while (files.incoming.value[camp.fileId]?.stage.let { it == FileStage.WAITING || it == FileStage.RECEIVING }) delay(10)
                    val row = files.incoming.value.getValue(camp.fileId)
                    assertEquals("sameAudio=$sameAudio", FileStage.SAVED, row.stage)
                    assertNotNull("sameAudio=$sameAudio", files.playable(camp.hash))
                    // Taken as theirs, never dropped: kept as theirs, or had as the same audio here.
                    assertEquals("sameAudio=$sameAudio", juniper.id, (row.card ?: row).friendId)
                }
            }
        } finally {
            gos.forEach { it.complete(Unit) }
            scope.cancel()
        }
    }

    @Test
    fun `once the Camp is told it ended its temporary copies are not here, though the end waits for a landing (c5 r11, Grok P2-2)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (song, other) = campFiles(server, scope, 86, 87)
                server.files.getValue(other.fileId).tokens += "t-b"
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val copy = File(receiver.root, "camp/${song.fileId}.${song.ext}").apply { parentFile!!.mkdirs() }.apply { writeText("audio") }
                files.putIncoming(listOf(IncomingFile(song.fileId, null, lantern, song.copy(token = null, key = null), FileStage.SAVED, saved = copy.path, at = 900, temporary = true)))
                assertEquals(SongRef("kjbfile://${song.fileId}"), files.playableNow(song.hash))
                // Another song lands as the Camp ends: the end waits for it.
                val landing = CompletableDeferred<Unit>()
                server.beforeAck = {
                    landing.complete(Unit)
                    go.await()
                }
                files.fetch(other.copy(token = "t-b"), CampFetch.TEMPORARY)
                landing.await()
                files.ended()
                assertNull(files.playable(song.hash))
                assertNull(files.playableNow(song.hash))
                go.complete(Unit)
                while (files.incoming.value[song.fileId] != null) delay(10)
                assertNull(files.playable(song.hash))
            }
        } finally {
            go.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `a song whose Camp ended is not ready for the next Camp, though its records are here and the end waits (c5 r11 P3-3)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val go = CompletableDeferred<Unit>()
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val song = campFiles(server, scope, 88).single()
                val files = Side("receiver", server, listOf(juniper)).files(scope, windowRecords = 8)
                // Every record came; it lands as the Camp ends, so the end waits for it.
                val landing = CompletableDeferred<Unit>()
                server.beforeAck = {
                    landing.complete(Unit)
                    go.await()
                }
                files.fetch(song, CampFetch.TEMPORARY)
                landing.await()
                assertTrue(files.ready(song.hash, 0, 0))
                files.ended()
                assertFalse(files.ready(song.hash, 0, 0))
            }
        } finally {
            go.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `a claimed card's file the Camp fetches again after its copy failed lands as the card's own, never another version (c5 r10 P3-3)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val camp = campFiles(server, scope, 89).single()
                server.files.getValue(camp.fileId).tokens += listOf("t-card", "t-camp")
                val files = Side("receiver", server, listOf(juniper)).files(scope, windowRecords = 8)
                // Get it on Juniper's card while the Camp's copy downloaded (claim): the copy is the card's now, then it failed.
                val claimed = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.WAITING, at = 900, yes = true)
                files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), FileStage.FAILED, at = 900, yes = true, card = claimed)))
                files.fetch(camp.copy(token = "t-camp"), CampFetch.TEMPORARY)
                while (files.incoming.value[camp.fileId]?.stage != FileStage.SAVED) delay(10)
                val landed = files.incoming.value.getValue(camp.fileId)
                assertFalse(landed.temporary)
                assertNull(landed.card)
                assertEquals(juniper.id, landed.friendId)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Ask to send it again on a friend's card a Camp holds asks that friend (c5 r11, Opus P3-5)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (camp) = campFiles(server, scope, 88)
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                val card = IncomingFile(camp.fileId, juniper.id, lantern, camp.copy(campId = null, token = "t-card"), FileStage.EXPIRED, at = 900)
                files.putIncoming(listOf(IncomingFile(camp.fileId, null, lantern, camp.copy(token = "t-camp"), FileStage.RECEIVING, at = 950, temporary = true, card = card)))
                assertTrue(files.askAgain(camp.fileId))
                val asked = receiver.friends.posts.single()
                assertEquals(juniper.id, asked.first)
                assertEquals(CampSignalType.RESEND, (asked.third as Message.CampSignal).type)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a second Camp end while the first waits never puts a card back over the next Camp's copy (c5 r11, Grok review)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val gos = ArrayList<CompletableDeferred<Unit>>()
        try {
            withTimeout(60_000) {
                repeat(10) { round ->
                    val go = CompletableDeferred<Unit>().also { gos += it }
                    val server = FakeFiles { 1_000L }
                    val (song, other) = campFiles(server, scope, 90 + 2 * round, 91 + 2 * round)
                    server.files.getValue(song.fileId).tokens += listOf("t-card", "t-camp", "t-camp2")
                    server.files.getValue(other.fileId).tokens += "t-b"
                    val receiver = Side("receiver-$round", server, listOf(juniper))
                    // A friend's card left on the server: auto download off, so a Camp end leaves it so.
                    receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
                    val files = receiver.files(scope, windowRecords = 8)
                    val held = IncomingFile(song.fileId, juniper.id, lantern, song.copy(campId = null, token = "t-card"), FileStage.HELD, at = 900)
                    files.putIncoming(listOf(held))
                    files.fetch(song.copy(token = "t-camp"), CampFetch.TEMPORARY)
                    while (files.incoming.value[song.fileId]?.let { it.stage == FileStage.SAVED && it.temporary } != true) delay(10)
                    val landing = CompletableDeferred<Unit>()
                    server.beforeAck = {
                        landing.complete(Unit)
                        go.await()
                    }
                    files.fetch(other.copy(token = "t-b"), CampFetch.TEMPORARY)
                    landing.await()
                    // This phone left, then the Camp's end came too.
                    files.ended()
                    files.ended()
                    val next = song.copy(campId = "n".repeat(22), token = "t-camp2")
                    files.fetch(next, CampFetch.TEMPORARY)
                    go.complete(Unit)
                    withTimeoutOrNull(5_000) { while (files.incoming.value[song.fileId]?.let { it.stage == FileStage.SAVED && it.file.campId == next.campId } != true) delay(10) }
                    // Both ends done by now: the next Camp's copy stays, its card held.
                    delay(200)
                    val row = files.incoming.value[song.fileId]
                    assertEquals("round $round", next.campId, row?.file?.campId)
                    assertEquals("round $round", held, row?.card)
                }
            }
        } finally {
            gos.forEach { it.complete(Unit) }
            scope.cancel()
        }
    }

    @Test
    fun `temporary copies go when the Camp ends or this phone leaves, one under way too, and with the next start`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (landed, coming, kept, next) = campFiles(server, scope, 43, 44, 45, 46)
            val receiver = Side("receiver", server, listOf(juniper))
            val files = receiver.files(scope, windowRecords = 8)
            files.fetch(landed, CampFetch.TEMPORARY)
            files.fetch(kept, CampFetch.KEEP)
            withTimeout(5_000) {
                while (listOf(landed, kept).any { files.incoming.value[it.fileId]?.stage != FileStage.SAVED }) kotlinx.coroutines.delay(10)
            }
            // One still coming: no network for it.
            server.getsLeft = 0
            files.fetch(coming, CampFetch.TEMPORARY)
            withTimeout(5_000) {
                while (files.incoming.value[coming.fileId] == null) kotlinx.coroutines.delay(10)
            }
            files.ended()
            withTimeout(5_000) {
                while (files.incoming.value.values.any { it.temporary }) kotlinx.coroutines.delay(10)
            }
            assertNull(files.playable(landed.hash))
            assertNull(files.playable(coming.hash))
            assertEquals("the kept one stays", FileStage.SAVED, files.incoming.value.getValue(kept.fileId).stage)
            withTimeout(5_000) {
                while (File(receiver.root, "camp").list().orEmpty().isNotEmpty() || receiver.dir.list().orEmpty().isNotEmpty()) kotlinx.coroutines.delay(10)
            }

            // A crash with one here: the next start has none of it.
            server.getsLeft = Int.MAX_VALUE
            files.fetch(next, CampFetch.TEMPORARY)
            withTimeout(5_000) {
                while (files.incoming.value[next.fileId]?.stage != FileStage.SAVED) kotlinx.coroutines.delay(10)
            }
            val again = receiver.files(scope, windowRecords = 8)
            again.start()
            assertNull(again.incoming.value[next.fileId])
            assertNull(again.playable(next.hash))
            assertEquals(emptyList<String>(), File(receiver.root, "camp").list().orEmpty().toList())
            assertEquals(FileStage.SAVED, again.incoming.value.getValue(kept.fileId).stage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Save keeps a temporary copy, into the kjb folder at once when it is here, else as its download lands`() = runBlocking {
        // fx14: the heart, Add to or the cover's double tap on a temporary copy the host lets this phone keep.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (landed, coming) = campFiles(server, scope, 47, 48)
            val receiver = Side("receiver", server, listOf(juniper))
            val files = receiver.files(scope, windowRecords = 8)
            files.fetch(landed, CampFetch.TEMPORARY)
            withTimeout(5_000) {
                while (files.incoming.value[landed.fileId]?.stage != FileStage.SAVED) kotlinx.coroutines.delay(10)
            }
            val temporaryPath = files.incoming.value.getValue(landed.fileId).saved!!
            assertEquals(KeepAnswer.SAVED, files.keep(landed.fileId))
            val saved = files.incoming.value.getValue(landed.fileId)
            assertFalse(saved.temporary)
            assertEquals(listOf(saved.saved), receiver.phone.saves)
            assertEquals(SongRef(saved.saved!!), files.playable(landed.hash))
            assertFalse("the temporary file goes", File(temporaryPath).exists())

            server.getsLeft = 0
            files.fetch(coming, CampFetch.TEMPORARY)
            withTimeout(5_000) {
                while (files.incoming.value[coming.fileId] == null) kotlinx.coroutines.delay(10)
            }
            assertEquals(KeepAnswer.SAVED, files.keep(coming.fileId))
            assertFalse(files.incoming.value.getValue(coming.fileId).temporary)
            // Its download goes on (the job tries again) and lands as a kept song.
            server.getsLeft = Int.MAX_VALUE
            assertEquals(FileStep.DONE, files.receive(coming.fileId))
            assertEquals(2, receiver.phone.saves.size)
            assertEquals(SongRef(receiver.phone.saves.last()), files.playable(coming.hash))
            assertEquals("nothing to save twice", KeepAnswer.HAD, files.keep(coming.fileId))
            assertEquals("unknown", KeepAnswer.NOT_SAVED, files.keep("x".repeat(22)))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Save of a Camp song already here saves nothing and plays this phone's copy, and one here in another version asks first`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (same, other) = campFiles(server, scope, 52, 53)
            val receiver = Side("receiver", server, listOf(juniper))
            // This phone's own copy of the first song, the same audio under its own tags, and so another version of the second (u6).
            val theirs = Random(52).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99)
            val own = receiver.song("TAG|Track 07|".toByteArray() + theirs, at = "Music/Rips/Paper Lantern.mp3")
            receiver.phone.library += own
            val files = receiver.files(scope, windowRecords = 8)
            for (file in listOf(same, other)) {
                files.received(juniper, Message.Share("m-${file.fileId}", 2_000, Card(CardKind.SONG, listOf(lantern), file = file)))
                files.fetch(file, CampFetch.TEMPORARY)
            }
            withTimeout(5_000) {
                while (listOf(same, other).any { files.incoming.value[it.fileId]?.stage != FileStage.SAVED }) kotlinx.coroutines.delay(10)
            }
            val temporaryPath = files.incoming.value.getValue(same.fileId).saved!!
            assertEquals(KeepAnswer.HAD, files.keep(same.fileId))
            val had = files.incoming.value.getValue(same.fileId)
            assertEquals(own.path, had.saved)
            assertTrue(had.had)
            assertFalse(had.temporary)
            assertTrue("nothing saved", receiver.phone.saves.isEmpty())
            // Changed on purpose (council P1): theirs stays till the Camp ends, as it may still read it at kjbfile://.
            assertTrue("their file stays for the Camp", File(temporaryPath).exists())
            assertEquals("a Save acts on this phone's copy", SongRef(own.path), files.playable(same.hash))
            val first = ByteArray(1_000)
            assertEquals(first.size, files.source(same.fileId)!!.read(0, first, 0, first.size))
            assertArrayEquals("the Camp reads theirs, never this phone's file", theirs.copyOf(first.size), first)

            assertEquals(KeepAnswer.OTHER_COPY, files.keep(other.fileId))
            assertTrue("still the temporary copy", files.incoming.value.getValue(other.fileId).temporary)
            assertTrue(receiver.phone.saves.isEmpty())
            // Get it: theirs is saved too.
            assertEquals(KeepAnswer.SAVED, files.keep(other.fileId, other = true))
            assertEquals(1, receiver.phone.saves.size)
            assertFalse(files.incoming.value.getValue(other.fileId).temporary)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp song kept whose audio is here under other tags plays theirs to its end and after a seek, till the Camp ends (council P1)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (file) = campFiles(server, scope, 90)
                val theirs = Random(90).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99)
                val receiver = Side("receiver", server, listOf(juniper))
                // The same audio under this phone's own tags: a file of another length.
                val own = receiver.song("TAG|Track 07|".toByteArray() + theirs, at = "Music/Rips/Track 07.mp3")
                receiver.phone.library += own
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = file)))
                files.fetch(file, CampFetch.KEEP)
                while (files.incoming.value[file.fileId]?.stage != FileStage.SAVED) delay(10)
                // Its landing over: the download's part let go, its record map last (Media3 opens again on a part let go meanwhile).
                while (File(receiver.dir, "${file.fileId}.${file.ext}.got").exists()) delay(10)
                assertTrue("nothing saved", receiver.phone.saves.isEmpty())
                assertEquals(own.path, files.incoming.value.getValue(file.fileId).saved)

                // The Camp plays on at kjbfile://, opened again for each seek: theirs to its end, and from the middle.
                val source = files.source(file.fileId)!!
                assertEquals(file.size, source.size)
                val read = ByteArray(theirs.size)
                var at = 0
                while (at < read.size) at += source.read(at.toLong(), read, at, minOf(10_000, read.size - at)).also { assertTrue(it > 0) }
                assertArrayEquals(theirs, read)
                val middle = ByteArray(1_000)
                val from = Messages.FILE_PART_BYTES.toInt() + 7
                val got = files.source(file.fileId)!!.read(from.toLong(), middle, 0, middle.size)
                assertArrayEquals(theirs.copyOfRange(from, from + got), middle.copyOf(got))

                files.ended()
                while (File(receiver.root, "camp").list().orEmpty().isNotEmpty()) delay(10)
                assertEquals("this phone's copy once the Camp is over", FileStage.SAVED, files.incoming.value.getValue(file.fileId).stage)
                assertEquals(own.path, files.incoming.value.getValue(file.fileId).saved)
                assertNull("theirs gone with the Camp: this phone's file never read at their offsets (Grok review)", files.source(file.fileId))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp song kept whose audio is here waits while theirs cannot be kept for the Camp, never reading this phone's file (Grok review)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (file) = campFiles(server, scope, 103)
                val theirs = Random(103).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99)
                val receiver = Side("receiver", server, listOf(juniper))
                receiver.phone.library += receiver.song("TAG|Track 07|".toByteArray() + theirs, at = "Music/Rips/Track 07.mp3")
                // No camp folder can be made: a file stands at its name.
                val blocker = File(receiver.root, "camp").apply { writeText("x") }
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = file)))
                files.fetch(file, CampFetch.KEEP)
                withTimeoutOrNull(3_000) {
                    while (files.incoming.value[file.fileId]?.stage != FileStage.SAVED) delay(10)
                }
                assertEquals(FileStage.RECEIVING, files.incoming.value[file.fileId]?.stage)

                blocker.delete()
                assertEquals(FileStep.DONE, files.receive(file.fileId))
                val first = ByteArray(1_000)
                assertEquals(first.size, files.source(file.fileId)!!.read(0, first, 0, first.size))
                assertArrayEquals(theirs.copyOf(first.size), first)
            }
        } finally {
            scope.cancel()
        }
    }

    // A song file's synced lyrics (4.3). Made-up lines only.

    private val lyrics = CardLyrics("[00:10.000]Paper boats at dawn\n[00:20.500]Harbour lights below\n[00:31.250]Rowing home again\n", LyricsStatus.AI_ALIGNED)

    @Test
    fun `a song's synced lyrics go with its file to a KJB that reads them, a 4_2 one gets the file as before, an older one the card alone`() = runTest {
        val server = FakeFiles { 1_000L }
        val kit = friend("f-kit", "Kit", level = Messages.LYRICS_LEVEL)
        val sender = Side("sender", server, listOf(wren, kit, rook))
        sender.phone.ownLyrics = lyrics
        val song = sender.song(Random(51).nextBytes(Messages.FILE_PART_BYTES.toInt() + 7))

        // Only a friend at 4.2: nothing of the song's lyrics is read.
        assertEquals(SendAnswer.SENT, sender.files(backgroundScope).send(song, listOf(wren.id)))
        assertTrue(sender.phone.lyricsAsked.isEmpty())

        assertEquals(SendAnswer.SENT, sender.files(backgroundScope).send(song, listOf(wren.id, kit.id, rook.id)))
        assertEquals(listOf(song.path), sender.phone.lyricsAsked)
        for (fileId in server.files.keys.toList()) assertEquals(FileStep.DONE, sender.files(backgroundScope).upload(fileId))
        val cards = sender.friends.cards.zip(sender.friends.lyrics).map { (card, lyrics) -> Triple(card.first, card.second, lyrics.second) }
        // Rook's KJB is older than 4.2: the song's card alone, as before.
        assertEquals(listOf(rook.id), cards.filter { it.second.file == null }.map { it.first })
        assertNull(cards.single { it.first == rook.id }.third)
        // Wren's is 4.2: the song's file as before, never its lyrics.
        assertEquals(2, cards.count { it.first == wren.id && it.second.file != null })
        assertTrue(cards.filter { it.first == wren.id }.all { it.third == null })
        // Kit's reads them: beside the song's file.
        val forKit = cards.single { it.first == kit.id }
        assertNotNull(forKit.second.file)
        assertEquals(lyrics, forKit.third)
        // This KJB tells friends it reads them: a 4.2 phone sends a song's file to it as before.
        assertTrue(Messages.LEVEL >= Messages.LYRICS_LEVEL)
        assertEquals(2, Messages.FILE_LEVEL)
    }

    @Test
    fun `a received song's synced lyrics go to the lyrics pipeline with it once saved, and a song without any, a 4_2 sender's, goes to the usual lookup`() = runTest {
        val server = FakeFiles { 1_000L }
        val (withLyrics, card) = sent(server, Random(52).nextBytes(Messages.FILE_PART_BYTES.toInt() + 3), backgroundScope)
        val (without, plain) = sent(server, Random(53).nextBytes(Messages.FILE_PART_BYTES.toInt() + 5), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)

        files.received(juniper, Message.Share("m1", 2_000, card, lyrics))
        assertEquals("kept till the song is saved", lyrics, files.incoming.value.getValue(withLyrics).lyrics)
        // Written before the book says the song is here: the player then plays it, and its lookup must not get in first (Grok review).
        val stages = CopyOnWriteArrayList<FileStage?>()
        receiver.phone.onLyrics = { stages += files.incoming.value[withLyrics]?.stage }
        assertEquals(FileStep.DONE, files.receive(withLyrics))
        assertEquals(listOf<FileStage?>(FileStage.RECEIVING), stages)
        val saved = files.incoming.value.getValue(withLyrics)
        assertEquals(listOf(Triple(saved.saved!!, lantern, lyrics)), receiver.phone.pipeline.toList())
        assertNull("handed on, not kept in the book", saved.lyrics)

        files.received(juniper, Message.Share("m2", 2_000, plain))
        assertEquals(FileStep.DONE, files.receive(without))
        assertEquals(Triple(files.incoming.value.getValue(without).saved!!, lantern, null), receiver.phone.pipeline.last())
    }

    @Test
    fun `a friend's lyrics too long or not lyrics at all are dropped as they arrive, and the song still comes, saved and looked up as usual`() = runTest {
        val server = FakeFiles { 1_000L }
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        for ((seed, bad) in listOf(54 to "Paper boats at dawn\nHarbour lights below\nRowing home again", 55 to lyrics.lrc.repeat(Messages.LYRICS_MAX_BYTES / lyrics.lrc.length + 1))) {
            val (fileId, card) = sent(server, Random(seed).nextBytes(Messages.FILE_PART_BYTES.toInt() + seed), backgroundScope)
            // As it comes from the friend's phone: through the message's own reading.
            val share = Messages.decode(Messages.encode(Message.Share("m$seed", 2_000, card, CardLyrics(bad, LyricsStatus.SYNCED)))) as Message.Share
            assertNull(share.lyrics)
            files.received(juniper, share)
            assertEquals(FileStep.DONE, files.receive(fileId))
            val saved = files.incoming.value.getValue(fileId)
            assertEquals(FileStage.SAVED, saved.stage)
            assertEquals(Triple(saved.saved!!, lantern, null), receiver.phone.pipeline.last())
        }
        assertEquals(2, receiver.phone.pipeline.size)
    }

    @Test
    fun `a temporary copy's lyrics lie beside it for the player and go with it, one without any shows none, and Save carries them to the kept song`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (synced, bare, ending) = campFiles(server, scope, 56, 57, 58)
            val receiver = Side("receiver", server, listOf(juniper))
            val files = receiver.files(scope, windowRecords = 8)
            // A Camp's cards: the Camp fetches their files.
            for (file in listOf(synced, ending)) files.received(juniper, Message.Share("m-${file.fileId}", 2_000, Card(CardKind.SONG, listOf(lantern), file = file), lyrics))
            files.received(juniper, Message.Share("m-bare", 2_000, Card(CardKind.SONG, listOf(lantern), file = bare)))
            for (file in listOf(synced, bare, ending)) files.fetch(file, CampFetch.TEMPORARY)
            withTimeout(5_000) {
                while (listOf(synced, bare, ending).any { files.incoming.value[it.fileId]?.stage != FileStage.SAVED }) kotlinx.coroutines.delay(10)
            }
            val copy = files.incoming.value.getValue(synced.fileId).saved!!
            val lrc = File(LrcFormat.sidecarPath(copy)!!)
            assertEquals(lyrics.lrc, lrc.readText())
            // The lyrics panel reads it: synced lines, as the sender's phone shows them.
            assertEquals(PanelLyrics.Synced(LrcFormat.parseLrclib(lyrics.lrc)), songLyrics(copy, null, false, lrc = { readLrc(it) }, plain = { null }, tags = { null }, looked = false))
            // One without lyrics, or a song file not here: none, never still to find, as no lookup is made for them.
            val bareCopy = files.incoming.value.getValue(bare.fileId).saved!!
            assertFalse(File(LrcFormat.sidecarPath(bareCopy)!!).exists())
            assertEquals(PanelLyrics.None, songLyrics(bareCopy, null, false, lrc = { readLrc(it) }, plain = { null }, tags = { null }, looked = false))
            assertEquals(PanelLyrics.None, songLyrics("kjbfile://${bare.fileId}", null, false, lrc = { readLrc(it) }, plain = { null }, tags = { null }, looked = false))
            assertTrue("a temporary copy is no song of the library", receiver.phone.pipeline.isEmpty())

            // Save: the song kept, its lyrics handed on once the book says it is kept (changed on purpose, council: none beside
            // a copy that went); the temporary file and its .lrc gone.
            val temporary = java.util.Collections.synchronizedList(ArrayList<Boolean?>())
            receiver.phone.onLyrics = { temporary += files.incoming.value[synced.fileId]?.temporary }
            assertEquals(KeepAnswer.SAVED, files.keep(synced.fileId))
            val kept = files.incoming.value.getValue(synced.fileId)
            withTimeout(5_000) {
                while (receiver.phone.pipeline.isEmpty()) kotlinx.coroutines.delay(10)
            }
            assertEquals(listOf<Boolean?>(false), temporary.toList())
            assertEquals(listOf(Triple(kept.saved!!, lantern, lyrics)), receiver.phone.pipeline.toList())
            assertNull(kept.lyrics)
            assertFalse(File(copy).exists())
            assertFalse(lrc.exists())

            // The Camp ends: the others go, their .lrc with them.
            val endingLrc = File(LrcFormat.sidecarPath(files.incoming.value.getValue(ending.fileId).saved!!)!!)
            assertTrue(endingLrc.exists())
            files.ended()
            withTimeout(5_000) {
                while (File(receiver.root, "camp").list().orEmpty().isNotEmpty()) kotlinx.coroutines.delay(10)
            }
            assertFalse(endingLrc.exists())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `the player reads a partial file, waiting for a record it lacks and asking for it first`() {
        val bytes = Random(14).nextBytes(4 * FileSeal.RECORD_BYTES + 10)
        val part = File(folder.newFolder("arrival"), "x.mp3")
        val arrival = Arrival(part, bytes.size.toLong(), keep = true, waitMs = 5_000)
        fun put(record: Int) = arrival.put(record, bytes.copyOfRange(record * FileSeal.RECORD_BYTES, minOf(bytes.size, (record + 1) * FileSeal.RECORD_BYTES)))
        put(0)
        put(2)
        val into = ByteArray(100)
        assertEquals(100, arrival.read(10, into, 0, 100))
        assertArrayEquals(bytes.copyOfRange(10, 110), into)
        // A read never crosses into a record not here.
        val edge = ByteArray(200)
        assertEquals(50, arrival.read(FileSeal.RECORD_BYTES - 50L, edge, 0, 200))

        val got = AtomicReference<ByteArray?>()
        val reader = thread { got.set(ByteArray(64).also { arrival.read(FileSeal.RECORD_BYTES + 5L, it, 0, 64) }) }
        Thread.sleep(200)
        assertNull("waits for record 1", got.get())
        assertEquals("record 1 is fetched first", 1, arrival.next())
        put(1)
        reader.join(5_000)
        assertArrayEquals(bytes.copyOfRange(FileSeal.RECORD_BYTES + 5, FileSeal.RECORD_BYTES + 69), got.get())

        // A record that never comes: an IOException after the wait, so Media3 tries again.
        val short = Arrival(File(part.parentFile, "y.mp3"), bytes.size.toLong(), keep = true, waitMs = 100)
        try {
            short.read(0, into, 0, 10)
            throw AssertionError("no IOException")
        } catch (_: IOException) {
        }
        assertEquals(-1, arrival.read(bytes.size.toLong(), into, 0, 10))
    }

    @Test
    fun `a Camp song plays from a place without waiting once its records from just before it to 10 s on are here`() {
        assertEquals(31..35, campRecords(fromMs = 100_000, lengthMs = 200_000, records = 64))
        assertEquals(0..3, campRecords(fromMs = 0, lengthMs = 200_000, records = 64))
        assertEquals(62..63, campRecords(fromMs = 199_000, lengthMs = 200_000, records = 64))
        assertEquals("a length not known: all of it", 0 until 64, campRecords(fromMs = 100_000, lengthMs = 0, records = 64))
    }

    @Test
    fun `a Camp song not playing yet is fetched from the live place on, its first record first, and is ready once those are here`() {
        // Owner, 2026-11-30: the Camp's song comes in at the live place the moment it can play there.
        val bytes = Random(31).nextBytes(64 * FileSeal.RECORD_BYTES)
        val arrival = Arrival(File(folder.newFolder("aimed"), "x.mp3"), bytes.size.toLong(), keep = true, waitMs = 1_000)
        fun put(record: Int) = arrival.put(record, bytes.copyOfRange(record * FileSeal.RECORD_BYTES, (record + 1) * FileSeal.RECORD_BYTES))
        assertFalse(arrival.readyAt(31..35))
        assertEquals("its first record first: the player reads its header there", 0, arrival.next())
        put(0)
        assertEquals("then from the live place on", 31, arrival.next())
        (31..34).forEach(::put)
        assertFalse(arrival.readyAt(31..35))
        put(35)
        assertTrue(arrival.readyAt(31..35))
        // Read by the player, the fetch goes where it reads, not where a later look aims.
        arrival.hold()
        arrival.readyAt(50..54)
        assertEquals(36, arrival.next())
    }

    @Test
    fun `a window let go takes no record a fetch still under way brings, so nothing reads it after (cs2 item 3, Grok review)`() {
        // Grok review: a pull still under way put a record back into a window closed off the caller's thread.
        val bytes = Random(33).nextBytes(4 * FileSeal.RECORD_BYTES)
        val arrival = Arrival(File(folder.newFolder("let-go"), "x.mp3"), bytes.size.toLong(), keep = false, waitMs = 100)
        arrival.failed = true
        arrival.close()
        arrival.put(0, bytes.copyOfRange(0, FileSeal.RECORD_BYTES))
        assertFalse(arrival.has(0))
        val read = try {
            arrival.read(0, ByteArray(10), 0, 10)
        } catch (_: IOException) {
            -1
        }
        assertEquals(-1, read)
    }

    @Test
    fun `while the player reads a song still arriving a fetch takes 4 records at most, so a record it waits for never waits behind a part`() {
        // Camp sync audit, issue 1: a record the player waited for came only after a whole 1 MiB GET under way.
        val arrival = Arrival(File(folder.newFolder("runs"), "x.mp3"), 40L * FileSeal.RECORD_BYTES, keep = true, waitMs = 1_000)
        assertEquals("nothing reads it: to its part's end", FileSeal.PART_RECORDS - 1, arrival.runEnd(0))
        arrival.hold()
        assertEquals(3, arrival.runEnd(0))
        assertEquals(19, arrival.runEnd(16))
        arrival.release()
        assertEquals(31, arrival.runEnd(16))
    }

    @Test
    fun `a part deleted while the player reads it goes once the player lets go, and a saved song's reader closes its file`() {
        val bytes = Random(21).nextBytes(2 * FileSeal.RECORD_BYTES + 10)
        val part = File(folder.newFolder("held"), "x.mp3")
        val arrival = Arrival(part, bytes.size.toLong(), keep = true, waitMs = 1_000)
        (0 until arrival.records).forEach { arrival.put(it, bytes.copyOfRange(it * FileSeal.RECORD_BYTES, minOf(bytes.size, (it + 1) * FileSeal.RECORD_BYTES))) }
        arrival.keepMap()
        arrival.hold()
        // Saved meanwhile: the part goes, but not under the player.
        arrival.delete()
        assertTrue("kept while it is read", part.exists())
        val into = ByteArray(100)
        assertEquals(100, arrival.read(FileSeal.RECORD_BYTES + 1L, into, 0, 100))
        assertArrayEquals(bytes.copyOfRange(FileSeal.RECORD_BYTES + 1, FileSeal.RECORD_BYTES + 101), into)
        arrival.release()
        assertFalse(part.exists())
        assertFalse(File(part.path + ".got").exists())

        // A saved song, opened and let go again and again (each seek): its file is closed each time.
        val saved = File(part.parentFile, "saved.mp3").apply { writeBytes(bytes) }
        fun open() = File("/proc/self/fd").list().orEmpty().size
        val before = open()
        repeat(20) {
            Arrival(saved, bytes.size.toLong(), keep = true, waitMs = 1_000, whole = true).apply {
                hold()
                read(0, into, 0, 10)
                release()
            }
        }
        assertTrue("no file left open", open() < before + 5)
    }

    @Test
    fun `a part that could not be put on storage leaves its map as it was`() {
        val part = File(folder.newFolder("unsynced"), "x.mp3")
        val arrival = Arrival(part, 2L * FileSeal.RECORD_BYTES, keep = true, waitMs = 1_000)
        arrival.put(0, ByteArray(FileSeal.RECORD_BYTES))
        arrival.keepMap()
        arrival.put(1, ByteArray(FileSeal.RECORD_BYTES))
        // An interrupted thread can't sync a file.
        Thread.currentThread().interrupt()
        arrival.keepMap()
        assertTrue(Thread.interrupted())
        assertArrayEquals(byteArrayOf(1, 0), File(part.path + ".got").readBytes())
    }

    // The 4.2 release review (fx17)

    @Test
    fun `a book that is not one is kept aside before it starts over, and one that could not be read is never written over nor its parts deleted`() = runTest {
        // Finding 4: an unreadable huddle-files.json read as an empty book, start() deleted every part and the next change
        // wrote the empty book over it, every key and token gone. HuddleStore keeps its own unreadable file aside the same way.
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(31).nextBytes(300_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.files(backgroundScope).received(juniper, Message.Share("m1", 2_000, card))
        val book = File(receiver.root, "huddle-files.json")
        val bytes = book.readBytes()
        val part = File(receiver.dir.apply { mkdirs() }, "$fileId.mp3").apply { writeBytes(ByteArray(10)) }

        // Not readable now (an I/O error): left as it is, its part too, and a change meanwhile writes nothing over it.
        assertTrue("the book made unreadable", book.setReadable(false))
        val run = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext.job))
        val unread = receiver.files(run)
        unread.start()
        assertFalse("no ask kept over it", unread.getCopy(juniper.id, lantern))
        // KJB has one SongFiles: this one reads the book again till it can, so it ends before the next.
        run.coroutineContext.job.cancelAndJoin()
        assertTrue("the book made readable again", book.setReadable(true))
        assertTrue("its part stays", part.isFile)
        assertArrayEquals("nothing written over it", bytes, book.readBytes())
        assertEquals("readable again: the song is there as it was", FileStage.WAITING, receiver.files(backgroundScope).also { it.start() }.incoming.value.getValue(fileId).stage)

        // Not a book at all: its bytes kept aside as they were, then a new book, so song files work again.
        book.writeText("{ not a book")
        receiver.files(backgroundScope).start()
        assertEquals("its bytes kept aside", "{ not a book", receiver.root.listFiles().orEmpty().single { it.name.startsWith("huddle-files-corrupt-") }.readText())
        // Grok's review: the new book is on the disk at once, not only in memory over a file still unreadable.
        assertFalse("a new book on the disk", book.readText().contains("not a book"))
        assertTrue("an ask kept in the new book", receiver.files(backgroundScope).getCopy(juniper.id, lantern))
        assertEquals("and there at the next start", juniper.id, receiver.files(backgroundScope).also { it.start() }.wants.value.single().friendId)
    }

    @Test
    fun `a book write that fails leaves the state as the disk has it, the song saved meanwhile tried again, and a send not sent`() = runTest {
        // Finding 5: change() logged the failed write, then showed the new book anyway: memory said SAVED while the disk
        // said under way, and the part was gone, so the next start called a song in the kjb folder expired.
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(32).nextBytes(300_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        receiver.full(true)

        assertEquals(FileStep.RETRY, files.receive(fileId))
        val entry = files.incoming.value.getValue(fileId)
        assertEquals("as the disk has it", FileStage.WAITING, entry.stage)
        assertNotNull("its token kept", entry.file.token)
        receiver.full(false)
        assertEquals("room again: the next run finishes it", FileStep.DONE, files.receive(fileId))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)

        // A song sent while the book cannot be written: not sent, and its file goes from the server, as nothing would upload it.
        val sender = Side("sender-full", server, listOf(wren))
        sender.full(true)
        assertEquals(SendAnswer.NO_ANSWER, sender.files(backgroundScope).send(sender.song(Random(33).nextBytes(200_000)), listOf(wren.id)))
        assertTrue(server.files.isEmpty())
        assertTrue(sender.phone.uploads.isEmpty())
    }

    @Test
    fun `a book write that fails sends no card for an upload not marked done, and queues no download for a card not kept (Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val files = sender.files(backgroundScope)
        files.send(sender.song(Random(36).nextBytes(2 * Messages.FILE_PART_BYTES.toInt())), listOf(wren.id))
        val fileId = server.files.keys.single()
        // Every part in, then the disk is full: done cannot be kept, so the cards wait and the job tries again.
        server.afterPut = { if (server.objects.size == 2) sender.full(true) }
        assertEquals(FileStep.RETRY, files.upload(fileId))
        assertTrue(sender.friends.cards.isEmpty())
        sender.full(false)
        assertEquals(FileStep.DONE, files.upload(fileId))
        assertEquals("each card once", listOf(wren.id), sender.friends.cards.map { it.first })

        val receiver = Side("receiver", server, listOf(juniper))
        receiver.full(true)
        receiver.files(backgroundScope).received(juniper, Message.Share("m1", 2_000, sender.friends.cards.single().second))
        assertTrue("nothing in the book to fetch", receiver.phone.receives.isEmpty())
    }

    @Test
    fun `while the book cannot be read an upload's and a download's job try again, never fail for good (Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        sender.files(backgroundScope).send(sender.song(Random(37).nextBytes(300_000)), listOf(wren.id))
        val fileId = server.files.keys.single()
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.files(backgroundScope).received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = SongFile("h-lantern", "mp3", fileId, host, 300_000, 1, 9_999_999, "key", "token"))))
        for (side in listOf(sender, receiver)) assertTrue("the book made unreadable", File(side.root, "huddle-files.json").setReadable(false))
        assertEquals("the upload", FileStep.RETRY, sender.files(backgroundScope).upload(fileId))
        assertEquals("the download", FileStep.RETRY, receiver.files(backgroundScope).receive(fileId))
        for (side in listOf(sender, receiver)) assertTrue("the book made readable again", File(side.root, "huddle-files.json").setReadable(true))
    }

    @Test
    fun `a temporary copy whose book write fails lands again from its part, and a Save that cannot be kept keeps the copy (Grok review)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (file) = campFiles(server, scope, 49)
            val receiver = Side("receiver", server, listOf(juniper))
            val files = receiver.files(scope, windowRecords = 8)
            server.getsLeft = 0
            files.fetch(file, CampFetch.TEMPORARY)
            withTimeout(5_000) {
                while (files.incoming.value[file.fileId] == null) kotlinx.coroutines.delay(10)
            }
            // The fetch's own run, with no network, is over.
            kotlinx.coroutines.delay(300)
            server.getsLeft = Int.MAX_VALUE
            receiver.full(true)
            assertEquals(FileStep.RETRY, files.receive(file.fileId))
            receiver.full(false)
            assertEquals(FileStep.DONE, files.receive(file.fileId))
            val landed = files.incoming.value.getValue(file.fileId)
            assertEquals(FileStage.SAVED, landed.stage)
            assertTrue(File(landed.saved!!).isFile)

            receiver.full(true)
            assertEquals(KeepAnswer.NOT_SAVED, files.keep(file.fileId))
            assertTrue("still the temporary copy", files.incoming.value.getValue(file.fileId).temporary)
            assertTrue("its file stays", File(landed.saved!!).isFile)
            // Its save not written down: none left in the kjb folder, so Save again is one copy (Grok review, u6).
            assertTrue(receiver.phone.saves.isEmpty())
            receiver.full(false)
            assertEquals(KeepAnswer.SAVED, files.keep(file.fileId))
            assertEquals(1, receiver.phone.saves.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `WorkManager's look-up behind a download's job runs off the thread that asks, KJB's main thread on its return and on Download`() = runTest {
        // Finding 8: SongFileWorker.receive waits on WorkManager's database (.get()); resume() and download() ran it on the
        // main thread, once per song file under way, each time KJB came to the front.
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(34).nextBytes(300_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.receivedSongs = ReceivedSongs.ASK_FIRST
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertTrue("held: no job yet", receiver.phone.queuedOn.isEmpty())

        files.download(fileId)
        files.resume()
        assertEquals(2, receiver.phone.queuedOn.size)
        assertTrue(receiver.phone.queuedOn.none { it == Thread.currentThread() })
    }

    @Test
    fun `a song the upload cannot read any more (its permission lost mid-run) is tried again, never a crash of the job (c5 P3-3)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(Random(36).nextBytes(2 * Messages.FILE_PART_BYTES.toInt()))
        sender.files(backgroundScope).send(song, listOf(wren.id))
        val fileId = server.files.keys.single()
        val file = File(song.path)
        assertTrue(file.setReadable(false))
        try {
            assertEquals(FileStep.RETRY, sender.files(backgroundScope).upload(fileId))
            assertTrue(server.puts.isEmpty())
        } finally {
            file.setReadable(true)
        }
        assertEquals(FileStep.DONE, sender.files(backgroundScope).upload(fileId))
    }

    @Test
    fun `a song whose All files access was taken back before its upload ran is tried again, kept on the server, and goes once access is back (P-124)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(Random(37).nextBytes(2 * Messages.FILE_PART_BYTES.toInt()))
        sender.files(backgroundScope).send(song, listOf(wren.id))
        val fileId = server.files.keys.single()
        // Without access the song's length reads 0, as for a file not there.
        val file = File(song.path)
        val away = File(file.parentFile, "away")
        assertTrue(file.renameTo(away))
        sender.phone.access = false
        assertEquals(FileStep.RETRY, sender.files(backgroundScope).upload(fileId))
        assertTrue(fileId in server.files)
        assertTrue(server.puts.isEmpty())

        assertTrue(away.renameTo(file))
        sender.phone.access = true
        assertEquals(FileStep.DONE, sender.files(backgroundScope).upload(fileId))
        assertEquals(listOf(wren.id), sender.friends.cards.map { it.first })
    }

    @Test
    fun `All files access taken back right after the upload's check never deletes the upload as a changed song (P-124, council r3)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(Random(38).nextBytes(2 * Messages.FILE_PART_BYTES.toInt()))
        sender.files(backgroundScope).send(song, listOf(wren.id))
        val fileId = server.files.keys.single()
        // Taken back as the upload asks: from then on the song's length reads 0, as for a file not there.
        val file = File(song.path)
        val away = File(file.parentFile, "away")
        sender.phone.onCanSave = {
            if (sender.phone.access) {
                assertTrue(file.renameTo(away))
                sender.phone.access = false
            }
        }
        assertEquals(FileStep.RETRY, sender.files(backgroundScope).upload(fileId))
        assertTrue(fileId in server.files)
        assertTrue(server.puts.isEmpty())

        sender.phone.onCanSave = {}
        assertTrue(away.renameTo(file))
        sender.phone.access = true
        assertEquals(FileStep.DONE, sender.files(backgroundScope).upload(fileId))
        assertEquals(listOf(wren.id), sender.friends.cards.map { it.first })
    }

    @Test
    fun `back in KJB, an upload that waited for All files access is queued again at once, not at the job's backoff (P-124, council r3)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val files = sender.files(backgroundScope)
        files.send(sender.song(Random(39).nextBytes(2 * Messages.FILE_PART_BYTES.toInt())), listOf(wren.id))
        val fileId = server.files.keys.single()
        sender.phone.access = false
        assertEquals(FileStep.RETRY, files.upload(fileId))
        sender.phone.uploads.clear()
        sender.phone.access = true

        files.resume()
        assertEquals(listOf(fileId), sender.phone.uploads)
        // Sent: nothing left to queue.
        assertEquals(FileStep.DONE, files.upload(fileId))
        sender.phone.uploads.clear()
        files.resume()
        assertTrue(sender.phone.uploads.isEmpty())
        // In the app a job not running is replaced, so its backoff starts over, as a download's is.
        assertTrue(File("src/main/java/app/lyrify/huddle/PhoneFiles.kt").readText().substringAfter("fun send(context: Context").substringBefore("private fun request(").let { it.contains("none { it.state == WorkInfo.State.RUNNING }") && it.contains("ExistingWorkPolicy.REPLACE") })
    }

    @Test
    fun `a part to be sealed again from other bytes, the song changed in place with its size and time kept, is never sent and the upload fails`() = runTest(timeout = 30.seconds) {
        // Finding 10: each record's nonce is its index under the file's one key, so a part sealed again from other bytes
        // reuses those nonces. A part whose answer was lost is sealed again at the next run, from the disk.
        val bytes = Random(35).nextBytes(4 * Messages.FILE_PART_BYTES.toInt())
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(bytes)
        sender.files(backgroundScope).send(song, listOf(wren.id))
        val fileId = server.files.keys.single()
        // Parts 2 and 3 sealed and sent, no answer.
        server.putsLeft = 2
        assertEquals(FileStep.RETRY, sender.files(backgroundScope).upload(fileId))
        server.putsLeft = Int.MAX_VALUE
        server.puts.clear()
        // Another app rewrites a byte of part 2 in place and keeps the size and the time.
        val file = File(song.path)
        val at = file.lastModified()
        file.writeBytes(bytes.copyOf().also { it[2 * Messages.FILE_PART_BYTES.toInt() + 10] = (it[2 * Messages.FILE_PART_BYTES.toInt() + 10] + 1).toByte() })
        assertTrue(file.setLastModified(at))

        // Its delete got no answer: the file is kept, so a later run deletes it (council).
        server.deletesLeft = 0
        assertEquals(FileStep.RETRY, sender.files(backgroundScope).upload(fileId))
        assertTrue(fileId in server.files)
        server.deletesLeft = Int.MAX_VALUE
        assertEquals(FileStep.FAILED, sender.files(backgroundScope).upload(fileId))
        assertFalse("part 2 never goes sealed from other bytes", 2 in server.puts)
        assertTrue("the file goes from the server", fileId !in server.files)
        assertTrue(sender.friends.cards.isEmpty())
    }

    @Test
    fun `a save whose last move fails lets go of the name it took, so no empty song stays in the kjb folder`() = runBlocking {
        // Finding 11: the save takes its name by creating the file, then moves the copy over it; a move that failed left a
        // 0-byte "<Artist> - <Title>.<ext>" in the kjb folder.
        val part = File(folder.root, "F1.mp3").apply { writeBytes(Random(102).nextBytes(300_000)) }
        var taken = ""
        // Its hidden copy gone right before the move.
        val phone = savingPhone { synced -> synced.listFiles().orEmpty().forEach { assertTrue(it.delete()) } }
        assertNull(withTimeout(10_000) { phone.save(part.toOkioPath(), lantern, "mp3", chosen = { path -> true.also { taken = path } }) })
        assertEquals(File(folder.root, "Music/kjb/Kit Calloway - Paper Lantern.mp3").path, taken)
        assertEquals(emptyList<String>(), File(folder.root, "Music/kjb").list().orEmpty().toList())
    }

    // KJB or the battery going during a save. Made-up names only.

    @Test
    fun `the name a stopped Keep left goes only while its file is empty, never a song that is there`() = runBlocking {
        val empty = folder.newFile("empty.mp3")
        val song = folder.newFile("song.mp3").apply { writeText("a song") }
        listOf(empty, song).forEach { savingPhone().letGo(it.path) }
        assertEquals(listOf(false, true), listOf(empty.exists(), song.exists()))
    }

    /** The phone's own save into the kjb folder of a volume in [folder], [syncDir] in place of the storage's, [scan] of the library's. */
    private fun savingPhone(writes: SharedWrites = SharedWrites.ANYWHERE, scan: suspend (File) -> Unit = {}, syncDir: (File) -> Unit = {}) = PhoneFiles(object : ContextWrapper(null) {}, volume = folder::getRoot, writes = writes, canWrite = { true }, syncDir = syncDir, scan = { scan(it) }, log = {})

    /** KJB's process gone in the middle of a save: nothing after it runs. */
    private class Killed : Error("killed")

    @Test
    fun `a received song is on the storage, whole and under its name, before the save says it is there, so a flat battery cuts nothing`() = runBlocking {
        val part = File(folder.root, "F1.mp3").apply { writeBytes(Random(103).nextBytes(300_000)) }
        val kjb = File(folder.root, "Music/kjb")
        // What the storage was told to keep, each time it was: a flat battery leaves the last of it.
        val kept = CopyOnWriteArrayList<Map<String, Long>>()
        var said: List<Map<String, Long>>? = null
        val phone = savingPhone { synced ->
            assertEquals(kjb, synced)
            kept += synced.listFiles().orEmpty().associate { it.name to it.length() }
        }

        assertNull("taken back, as the book was not written", withTimeout(10_000) { phone.save(part.toOkioPath(), lantern, "mp3", moved = { false.also { said = kept.toList() } }) })
        assertEquals(listOf(mapOf(".Kit Calloway - Paper Lantern.mp3.received.part" to 300_000L), mapOf("Kit Calloway - Paper Lantern.mp3" to 300_000L)), said)
        assertEquals(emptyList<String>(), kjb.list().orEmpty().toList())
    }

    @Test
    fun `a received song's own bytes are told to stay on the storage, not only its folder`() = runBlocking {
        val part = File(folder.root, "F1.mp3").apply { writeBytes(Random(106).nextBytes(300_000)) }
        val seen = File(folder.root, "seen.jfr")
        // The JVM's own record of each fsync of a file.
        Recording().use { jvm ->
            jvm.enable("jdk.FileForce").withThreshold(java.time.Duration.ZERO)
            jvm.start()
            assertNotNull(withTimeout(10_000) { savingPhone().save(part.toOkioPath(), lantern, "mp3") })
            jvm.stop()
            jvm.dump(seen.toPath())
        }
        assertEquals(listOf(File(folder.root, "Music/kjb/.Kit Calloway - Paper Lantern.mp3.received.part").path), RecordingFile.readAllEvents(seen.toPath()).filter { it.eventType.name == "jdk.FileForce" }.map { it.getString("path") }.filter { "/kjb/" in it })
    }

    @Test
    fun `a saved song whose last move a flat battery undid is there again as KJB starts, on storage that refuses the folder's sync`() = runTest {
        val server = FakeFiles { 1_000L }
        val refusing = savingPhone { throw IOException("refused") }
        val receiver = Side("receiver", server, listOf(juniper), FakePhone().apply { real = refusing })
        val files = receiver.files(backgroundScope)
        val songs = listOf(107, 108).associate { seed ->
            val bytes = Random(seed).nextBytes(200_000)
            val (fileId, card) = sent(server, bytes, backgroundScope, FakePhone().apply { real = refusing })
            files.received(juniper, Message.Share("m$seed", 2_000, card))
            assertEquals("saved all the same", FileStep.DONE, files.receive(fileId))
            assertTrue("the server let it go", fileId !in server.files)
            files.incoming.value.getValue(fileId).saved!! to bytes
        }
        val ids = files.incoming.value.keys
        assertEquals("their parts are gone", emptyList<String>(), receiver.dir.list().orEmpty().toList())
        // The battery dies before the moves are on the storage; of the second its name taken is.
        val (first, second) = songs.keys.map(::File)
        for (song in listOf(first, second)) assertTrue(song.renameTo(File(song.parentFile, ".${song.name}.received.part")))
        assertTrue(second.createNewFile())

        val scanned = CopyOnWriteArrayList<String>()
        // Each look at the disk at once, the one of the book's first read too: before the songs are back.
        val found = ConcurrentHashMap<String, Boolean>()
        // The start asks the clock first, and nothing before it does.
        var asStarted: Map<String, Boolean>? = null
        val again = Side("receiver", server, listOf(juniper), receiver.phone) { 1_000L.also { if (asStarted == null) asStarted = found.toMap() } }
            .files(backgroundScope, io = Dispatchers.Unconfined, onDisk = { file -> file.isFile.also { found[file.path] = it } })
        // No row's: gone once the song files have started.
        val leftOver = File(receiver.dir, "F0.mp3").apply { writeText("x") }
        savingPhone(scan = {
            assertFalse("the phone's scan comes after the start", leftOver.exists())
            withTimeoutOrNull(5_000) { again.cards.first { it.keys == ids } }
            assertEquals("on their cards, the scan still to come", ids, again.cards.value.keys)
            scanned += it.path
        }) { throw IOException("refused") }.start(again)
        assertEquals("found again before the start", songs.keys.associateWith { true }, asStarted?.filterKeys { it in songs })
        assertEquals(songs.keys.map { File(it).name }.sorted(), first.parentFile!!.list().orEmpty().sorted())
        songs.forEach { (path, bytes) -> assertArrayEquals(bytes, File(path).readBytes()) }
        assertEquals("the library hears of them", songs.keys.sorted(), scanned.sorted())
    }

    @Test
    fun `a hidden copy goes over no song there, never as another song, and stays while the book cannot be read`() = runBlocking {
        val bytes = Random(109).nextBytes(100_000)
        val kjb = File(folder.root, "Music/kjb").apply { mkdirs() }
        val song = File(kjb, "Quiet Pier.mp3")
        val hidden = File(kjb, ".Quiet Pier.mp3.received.part").apply { writeBytes(bytes) }
        val phone = savingPhone()
        // As its sender hashed it, under a song's name.
        val sent = File(folder.root, "F1.mp3").apply { writeBytes(bytes) }
        val file = SongFile(phone.hash(sent.path, 100_000)!!, "mp3", "F1", host, 100_000, parts = 1, expiresAt = Long.MAX_VALUE)
        val row = IncomingFile("F1", juniper.id, lantern, file, FileStage.SAVED, saved = song.path)

        phone.clearCutShort(null)
        assertTrue("the book not read", hidden.isFile)

        phone.clearCutShort(listOf(row.copy(file = file.copy(hash = "another"))))
        assertFalse("not the song the book has", song.exists())
        assertTrue("left for the next start", hidden.isFile)

        song.writeText("mine")
        phone.clearCutShort(listOf(row))
        assertEquals("mine", song.readText())
        assertFalse("nothing needs it", hidden.exists())

        // Cut short, under the name of a song deleted since.
        assertTrue(song.delete())
        hidden.writeBytes(bytes.copyOf(60_000))
        phone.clearCutShort(listOf(row))
        assertEquals(emptyList<String>(), kjb.list().orEmpty().toList())
    }

    @Test
    fun `what a save cut short left in the kjb folder goes as KJB starts, and nothing else there does`() = runBlocking {
        val part = File(folder.root, "F1.mp3").apply { writeBytes(Random(104).nextBytes(300_000)) }
        val kjb = File(folder.root, "Music/kjb")
        val stopped = savingPhone { synced ->
            synced.listFiles().orEmpty().single().let { hidden -> RandomAccessFile(hidden, "rw").use { it.setLength(100_000) } }
            throw Killed()
        }
        val end = try {
            stopped.save(part.toOkioPath(), lantern, "mp3")
        } catch (e: Killed) {
            e
        }
        assertTrue("$end", end is Killed)
        val left = kjb.list().orEmpty().toList()
        assertEquals("a cut copy is left", listOf(100_000L), left.map { File(kjb, it).length() })
        // A download's and a cut's own copies on their way, one that is not hidden, and a song.
        val others = listOf(".Tide Bell.mp3.part", ".Tide Bell (cut).m4a.part", "Harbour.received.part", "Quiet Pier.mp3").onEach { File(kjb, it).writeText("x") }

        savingPhone().clearCutShort(emptyList())
        assertEquals(others.sorted(), kjb.list().orEmpty().sorted())

        // A build that changes only its test folder deletes none outside it.
        val fenced = File(folder.root, "${SharedWrites.TEST_FOLDER}Music/kjb/${left.single()}").apply { parentFile!!.mkdirs() }.apply { writeText("x") }
        savingPhone(SharedWrites(testFolderOnly = true)).clearCutShort(emptyList())
        assertTrue("in the test folder alone", fenced.isFile)
        // In the app, as the song files are made.
        assertEquals(
            "nothing else starts, clears or scans",
            listOf("filesStart = scope.launch { phone.start(songs) }"),
            File("src/main/java/app/lyrify/huddle/HuddleGraph.kt").readLines().map(String::trim).filter { line -> listOf(".start(", ".scan(", "clearCutShort").any { it in line } },
        )
    }

    @Test
    fun `a save under way as KJB starts keeps its hidden copy, and the clearing waits from its choice of a name`() = runBlocking {
        val part = File(folder.root, "F1.mp3").apply { writeBytes(Random(105).nextBytes(300_000)) }
        // Gone once the clearing was let past the save.
        val scrap = File(folder.root, "Music/kjb/.Quiet Pier.mp3.received.part").apply { parentFile!!.mkdirs() }.apply { writeText("x") }
        var clearing: Job? = null
        fun waits(at: String) = assertTrue("the clearing waits for the save, $at", clearing!!.isActive && clearing!!.children.none() && scrap.isFile)
        val phone = savingPhone { waits("at its copy and after its move") }
        val saved = withTimeout(10_000) {
            phone.save(part.toOkioPath(), lantern, "mp3", chosen = {
                // Run here till it first waits: at the save's lock, or, let past it, for its work on another thread, a child of its own.
                clearing = launch(start = CoroutineStart.UNDISPATCHED) { phone.clearCutShort(emptyList()) }
                waits("as it has its name")
                true
            })
        }
        withTimeout(10_000) { clearing!!.join() }
        assertEquals(300_000L, File(saved!!).length())
        assertFalse(scrap.exists())
    }

    @Test
    fun `a save chooses its name only once it has the lock, so it never goes over a song that came to that name meanwhile`() = runBlocking {
        val (one, two) = listOf(113, 114).map { seed -> File(folder.root, "F$seed.mp3").apply { writeBytes(Random(seed).nextBytes(100_000)) } }
        val phone = savingPhone()
        var second: Deferred<String?>? = null
        val first = withTimeout(10_000) {
            phone.save(one.toOkioPath(), lantern, "mp3", chosen = { path ->
                // The same name written down for it before, nothing there yet. Run here, on this thread, till it waits for the lock.
                second = async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { phone.save(two.toOkioPath(), lantern, "mp3", at = path) }
                second!!.isActive
            })
        }
        val other = withTimeout(10_000) { second!!.await() }
        assertEquals(listOf("Kit Calloway - Paper Lantern.mp3", "Kit Calloway - Paper Lantern (2).mp3"), listOf(first, other).map { File(it!!).name })
        assertArrayEquals(one.readBytes(), File(first!!).readBytes())
        assertArrayEquals(two.readBytes(), File(other!!).readBytes())
    }

    /**
     * A song saved, its last move undone by a flat battery, and another of the same artist and title saved by a job as KJB
     * starts, before the clearing: both are there. With [stopped] a save of the other failed before, its name written down.
     */
    private suspend fun TestScope.savedBeforeTheClearing(stopped: Boolean) {
        val refusing = savingPhone { throw IOException("refused") }
        val server = FakeFiles { 1_000L }
        val receiver = Side("receiver", server, listOf(juniper), FakePhone().apply { real = refusing })
        val files = receiver.files(backgroundScope)
        val (undone, other) = listOf(110, 111).map { seed ->
            val bytes = Random(seed).nextBytes(200_000)
            val (fileId, card) = sent(server, bytes, backgroundScope, FakePhone().apply { real = refusing })
            files.received(juniper, Message.Share("m$seed", 2_000, card))
            fileId to bytes
        }
        val song = File(folder.root, "Music/kjb/Kit Calloway - Paper Lantern.mp3")
        if (stopped) {
            // Its hidden copy gone right before the move.
            receiver.phone.real = savingPhone { synced -> synced.listFiles().orEmpty().forEach { assertTrue(it.delete()) } }
            assertEquals(FileStep.RETRY, files.receive(other.first))
            receiver.phone.real = refusing
        }
        assertEquals(FileStep.DONE, files.receive(undone.first))
        assertEquals(listOf(song.path, song.path.takeIf { stopped }), listOf(undone, other).map { files.incoming.value.getValue(it.first).saved })
        assertTrue("the server let it go", undone.first !in server.files)
        assertTrue(song.renameTo(File(song.parentFile, ".${song.name}.received.part")))

        val again = receiver.files(backgroundScope)
        assertEquals(FileStep.DONE, again.receive(other.first))
        refusing.clearCutShort(again.saved())
        val second = File(song.parentFile, "Kit Calloway - Paper Lantern (2).mp3")
        assertEquals(listOf(second.name, song.name), song.parentFile!!.list().orEmpty().sorted())
        assertArrayEquals("the first, under its name", undone.second, song.readBytes())
        assertArrayEquals("the other beside it", other.second, second.readBytes())
    }

    @Test
    fun `a song saved before KJB has cleared its folder leaves the only copy of one whose last move was undone`() = runTest { savedBeforeTheClearing(stopped = false) }

    @Test
    fun `a song saved again at the name it had written down leaves the only copy of one saved there since`() = runTest { savedBeforeTheClearing(stopped = true) }

    @Test
    fun `a hidden copy that cannot be moved back now stays, and is at the next start`() = runBlocking {
        val bytes = Random(112).nextBytes(100_000)
        val synced = CopyOnWriteArrayList<File>()
        val phone = savingPhone { synced += it }
        val sent = File(folder.root, "F1.mp3").apply { writeBytes(bytes) }
        val file = SongFile(phone.hash(sent.path, 100_000)!!, "mp3", "F1", host, 100_000, parts = 1, expiresAt = Long.MAX_VALUE)
        fun left(kjb: File): Pair<File, List<IncomingFile>> {
            kjb.mkdirs()
            File(kjb, ".Quiet Pier.mp3.received.part").writeBytes(bytes)
            return File(kjb, "Quiet Pier.mp3").let { it to listOf(IncomingFile("F1", juniper.id, lantern, file, FileStage.SAVED, saved = it.path)) }
        }

        val (fenced, itsRow) = left(File(folder.root, "${SharedWrites.TEST_FOLDER}Music/kjb"))
        assertEquals(emptyList<File>(), savingPhone(SharedWrites(testFolderOnly = true)).clearCutShort(itsRow))
        assertEquals("a write this build may not make", listOf(".Quiet Pier.mp3.received.part"), fenced.parentFile!!.list().orEmpty().toList())

        val (song, row) = left(File(folder.root, "Music/kjb"))
        // The folder takes no change: the move throws.
        assertTrue(song.parentFile!!.setWritable(false) && !song.parentFile!!.canWrite())
        val refused = runCatching { phone.clearCutShort(row) }
        assertTrue(song.parentFile!!.setWritable(true))
        assertEquals(emptyList<File>(), refused.getOrThrow())
        assertEquals(listOf(".Quiet Pier.mp3.received.part"), song.parentFile!!.list().orEmpty().toList())
        assertEquals(emptyList<File>(), synced.toList())

        assertEquals(listOf(song), phone.clearCutShort(row))
        assertArrayEquals(bytes, song.readBytes())
        assertEquals("told to stay there", listOf(song.parentFile), synced.toList())
    }

    @Test
    fun `a saved song whose last move a flat battery undid is there again though a Camp held its card as KJB stopped once more`() = runBlocking {
        for (came in listOf(false, true)) {
            val at = if (came) "the Camp's copy here" else "the Camp's copy still to come"
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            // Each KJB stopped before the next opens the book.
            val first = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val second = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                withTimeout(60_000) {
                    val bytes = Random(if (came) 114 else 113).nextBytes(200_000)
                    val server = FakeFiles { 1_000L }
                    val (fileId, card) = sent(server, bytes, scope, FakePhone().apply { real = savingPhone() })
                    val sent = card.file!!
                    server.files.getValue(fileId).tokens += "t-camp"
                    val receiver = Side("receiver-$came", server, listOf(juniper), FakePhone().apply { real = savingPhone() })
                    val files = receiver.files(first)
                    files.received(juniper, Message.Share("m1", 2_000, card))
                    assertEquals(at, FileStep.DONE, files.receive(fileId))
                    val saved = files.incoming.value.getValue(fileId)
                    first.coroutineContext.job.cancelAndJoin()
                    val song = File(saved.saved!!)
                    val hidden = File(song.parentFile, ".${song.name}.received.part")
                    assertTrue(song.renameTo(hidden))

                    // KJB starts, and a Camp plays the song before it is back. KJB stops again.
                    if (!came) server.downloadsLeft = 0
                    val camp = receiver.files(second)
                    camp.fetch(sent.copy(campId = "k".repeat(22), token = "t-camp"), CampFetch.TEMPORARY)
                    val row = camp.incoming.first { rows -> rows[fileId]?.let { it.card != null && (it.stage == FileStage.SAVED) == came } == true }.getValue(fileId)
                    second.coroutineContext.job.cancelAndJoin()
                    assertEquals("$at, the saved card held aside", saved, row.card)
                    assertTrue("$at, the song still to be moved back", hidden.isFile)

                    // No row's and no held card's.
                    File(song.parentFile, ".Nobody.mp3.received.part").writeText("x")
                    val again = receiver.files(scope, io = Dispatchers.Unconfined)
                    savingPhone().start(again)
                    assertEquals("$at, the song alone", listOf(song.name), song.parentFile!!.list().orEmpty().toList())
                    assertArrayEquals(at, bytes, song.readBytes())
                    assertEquals("$at, the Camp's row its card again", saved, again.incoming.value[fileId])
                    assertEquals("$at, played from there", SongRef(song.path), again.playableNow(sent.hash))
                    assertEquals("$at, on its card", saved, withTimeoutOrNull(5_000) { again.cards.first { it[fileId] == saved } }?.get(fileId))
                    assertEquals("$at, the Camp's own copy gone", emptyList<String>(), listOf(receiver.dir, File(receiver.root, "camp")).flatMap { it.list().orEmpty().toList() })
                    assertTrue("$at, its token given back", "t-camp" in server.ackTokens)
                    assertTrue(song.delete())
                }
            } finally {
                listOf(first, second, scope).forEach { it.cancel() }
            }
        }
    }

    // A song this phone has already (u6). Made-up names only.

    @Test
    fun `a song already here, the same audio, is neither fetched nor saved, and the server lets its file go`() = runTest {
        val bytes = Random(40).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val own = receiver.song(bytes, at = "Music/Rips/Paper Lantern.mp3")
        receiver.phone.library += own
        // Another song of the same length: never read.
        receiver.phone.library += receiver.song(Random(41).nextBytes(1_000), at = "Music/Other/Ember Gate.mp3").copy(title = "Ember Gate", artist = "Rook Vale")
        val files = receiver.files(backgroundScope)

        files.received(juniper, Message.Share("m1", 2_000, card))
        val entry = files.incoming.value.getValue(fileId)
        assertEquals(FileStage.SAVED, entry.stage)
        assertEquals(own.path, entry.saved)
        assertTrue(entry.had)
        assertEquals("only the songs that may be it are hashed", listOf(own.path), receiver.phone.hashed.distinct())
        // Acknowledged at once (c5): no job, so no wait for Wi-Fi and no download's notification; nothing fetched, nothing saved.
        assertTrue(receiver.phone.receives.isEmpty())
        assertTrue(server.gets.isEmpty())
        assertTrue(receiver.phone.saves.isEmpty())
        assertNull("its ack went", files.incoming.value.getValue(fileId).file.token)
        assertTrue("every recipient has it: the file ends", fileId !in server.files)
        assertEquals("Play plays this phone's own copy", SongRef(own.path), files.playable(card.file!!.hash))
    }

    @Test
    fun `the same audio under other tags, a rip named Track 07 with no artist, is found by its hash and never saved again`() = runTest {
        val bytes = Random(48).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        // Same extension and length within 250 ms, nearest first: the rip, then songs that are not it.
        val rip = receiver.song(bytes, at = "Music/Rips/Track 07.mp3").copy(title = "Track 07", artist = null, album = null, durationMs = lantern.durationMs + 120)
        val other = receiver.song(Random(49).nextBytes(200_000), at = "Music/Rips/Track 08.mp3").copy(title = "Track 08", artist = null, album = null, durationMs = lantern.durationMs + 40)
        // Another format, or a length further off: never read.
        val flac = receiver.song(bytes, at = "Music/Rips/Track 07.flac").copy(title = "Track 07", artist = null, durationMs = lantern.durationMs)
        val longer = receiver.song(bytes, at = "Music/Rips/Track 09.mp3").copy(title = "Track 09", artist = null, durationMs = lantern.durationMs + 400)
        receiver.phone.library += listOf(rip, other, flac, longer)
        val files = receiver.files(backgroundScope)

        files.received(juniper, Message.Share("m1", 2_000, card))
        val entry = files.incoming.value.getValue(fileId)
        assertEquals(FileStage.SAVED, entry.stage)
        assertEquals(rip.path, entry.saved)
        assertTrue(entry.had)
        assertEquals(listOf(other.path, rip.path), receiver.phone.hashed.distinct())
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertTrue(receiver.phone.saves.isEmpty())
    }

    @Test
    fun `the same song sent again once it arrived, or by a second friend, is not saved twice`() = runTest {
        val bytes = Random(42).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val receiver = Side("receiver", server, listOf(juniper, robbet))
        val files = receiver.files(backgroundScope)
        val (first, card) = sent(server, bytes, backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStep.DONE, files.receive(first))
        val saved = files.incoming.value.getValue(first).saved!!
        // Sent again after the first one arrived and its file ended: a new file, the song here already.
        val (again, cardAgain) = sent(server, bytes, backgroundScope)
        files.received(juniper, Message.Share("m2", 3_000, cardAgain))
        assertEquals(saved, files.incoming.value.getValue(again).saved)
        assertEquals(FileStep.DONE, files.receive(again))
        assertEquals(listOf(saved), receiver.phone.saves)

        // Two friends' copies of another song, both on their way before either lands: the second lands as the first.
        val other = Random(43).nextBytes(150_000)
        val (one, cardOne) = sent(server, other, backgroundScope)
        val (two, cardTwo) = sent(server, other, backgroundScope)
        files.received(juniper, Message.Share("m3", 4_000, cardOne))
        files.received(robbet, Message.Share("m4", 4_000, cardTwo))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(two).stage)
        assertEquals(FileStep.DONE, files.receive(one))
        assertEquals(FileStep.DONE, files.receive(two))
        assertEquals(2, receiver.phone.saves.size)
        val landed = files.incoming.value.getValue(two)
        assertEquals(files.incoming.value.getValue(one).saved, landed.saved)
        assertTrue(landed.had)
        assertTrue("both files end on the server", one !in server.files && two !in server.files)
    }

    @Test
    fun `a song here in another version is asked about first, Get it fetches theirs, No thanks lets their file go, and one asked for comes at once`() = runTest {
        val server = FakeFiles { 1_000L }
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.library += receiver.song(Random(44).nextBytes(180_000), at = "Music/Rips/Paper Lantern.mp3")
        val files = receiver.files(backgroundScope)

        val (fileId, card) = sent(server, Random(45).nextBytes(200_000), backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(fileId).stage)
        assertTrue("nothing fetched till asked", receiver.phone.receives.isEmpty())
        assertEquals(FileStep.FAILED, files.receive(fileId))
        // Get it: theirs comes as any song file does.
        files.download(fileId)
        assertEquals(listOf(fileId to false), receiver.phone.receives)
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertEquals(1, receiver.phone.saves.size)
        assertFalse(files.incoming.value.getValue(fileId).had)

        // No thanks: the card asks no more at once; with no answer its token is owed, and the server lets their file go once
        // [SongFiles.resume] sends it again (c5).
        val (declined, other) = sent(server, Random(46).nextBytes(190_000), backgroundScope)
        files.received(juniper, Message.Share("m2", 3_000, other))
        assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(declined).stage)
        server.acksLeft = 0
        assertTrue(files.decline(declined))
        assertNull(files.incoming.value[declined])
        assertTrue("still on the server", declined in server.files)
        server.acksLeft = Int.MAX_VALUE
        files.resume()
        assertTrue("the server lets it go", declined !in server.files)
        assertEquals(1, receiver.phone.saves.size)

        // Get <name>'s copy asked for theirs: it comes without the question.
        assertTrue(files.getCopy(juniper.id, lantern))
        val (wanted, theirs) = sent(server, Random(47).nextBytes(170_000), backgroundScope)
        files.received(juniper, Message.Share("m3", 4_000, theirs))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(wanted).stage)
    }

    @Test
    fun `a song saved whose book write then failed, or whose run was stopped right after, is never saved a second time`() = runTest {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(48).nextBytes(250_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        // The book cannot be written once the song is saved: the run tries again.
        receiver.phone.afterSave = { receiver.full(true) }
        assertEquals(FileStep.RETRY, files.receive(fileId))
        receiver.phone.afterSave = {}
        receiver.full(false)
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertEquals("one copy", 1, receiver.phone.saves.size)
        val saved = files.incoming.value.getValue(fileId)
        assertEquals(FileStage.SAVED, saved.stage)
        assertEquals(receiver.phone.saves.single(), saved.saved)
        assertFalse(saved.had)

        // KJB stopped right after the save, before the book said so: the next start finds that copy.
        val (other, otherCard) = sent(server, Random(49).nextBytes(250_000), backgroundScope)
        files.received(juniper, Message.Share("m2", 3_000, otherCard))
        receiver.phone.afterSave = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { files.receive(other) }.isFailure)
        receiver.phone.afterSave = {}
        val again = receiver.files(backgroundScope)
        assertEquals(FileStep.DONE, again.receive(other))
        assertEquals("one copy each", 2, receiver.phone.saves.size)
        assertEquals(receiver.phone.saves.last(), again.incoming.value.getValue(other).saved)
        assertEquals(FileStage.SAVED, again.incoming.value.getValue(other).stage)
    }

    @Test
    fun `KJB stopped as a song is moved into the kjb folder leaves neither a second copy nor an empty one`() = runTest {
        val server = FakeFiles { 1_000L }
        val receiver = Side("receiver", server, listOf(juniper))
        val saved = File(receiver.root, "saved")
        val files = receiver.files(backgroundScope)

        // Stopped with the song moved there, before the book was written once more: the next start keeps that copy.
        val (moved, movedCard) = sent(server, Random(50).nextBytes(250_000), backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, movedCard))
        receiver.phone.afterMove = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { files.receive(moved) }.isFailure)
        receiver.phone.afterMove = {}
        val again = receiver.files(backgroundScope)
        assertEquals(FileStep.DONE, again.receive(moved))
        assertEquals("one copy", 1, saved.listFiles().orEmpty().size)
        assertEquals(saved.listFiles()!!.single().path, again.incoming.value.getValue(moved).saved)

        // Stopped with its name taken, the song not there yet: that name is the song's, no empty file stays.
        saved.deleteRecursively()
        val (named, namedCard) = sent(server, Random(51).nextBytes(250_000), backgroundScope)
        again.received(juniper, Message.Share("m2", 3_000, namedCard))
        receiver.phone.beforeMove = { throw IllegalStateException("stopped") }
        assertTrue(runCatching { again.receive(named) }.isFailure)
        receiver.phone.beforeMove = {}
        val third = receiver.files(backgroundScope)
        assertEquals(FileStep.DONE, third.receive(named))
        val left = saved.listFiles().orEmpty()
        assertEquals("one copy, none empty", listOf(250_000L), left.map { it.length() })
        assertEquals(left.single().path, third.incoming.value.getValue(named).saved)
    }

    @Test
    fun `a kept Camp song whose upload stalls stops asking after a while, so its job backs off and its notification ends`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(Random(56).nextBytes(200_000))
        sender.phone.library += song
        assertTrue(sender.files(backgroundScope).send(song.ref, listOf(wren.id), "k".repeat(22)))
        // Never uploaded: the host's phone stopped.
        val file = sender.friends.cards.single().second.file!!
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.putIncoming(listOf(IncomingFile(file.fileId, null, CardSong("Paper Lantern", "Kit Calloway", null, 201_000), file, at = 1_000)))

        // The server answers 1,000 times at most here: asked till then, the job never ended.
        server.getsLeft = 1_000
        assertEquals(FileStep.RETRY, files.receive(file.fileId))
        assertTrue("it stopped by itself, not at the server's last answer", server.gets.size < 1_000)
        assertEquals("none of it here yet", FileStage.WAITING, files.incoming.value.getValue(file.fileId).stage)
    }

    @Test
    fun `a kept Camp song whose upload brings none of it for half an hour ends, its part gone, however often it was tried (council, Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(Random(95).nextBytes(200_000))
        sender.phone.library += song
        assertTrue(sender.files(backgroundScope).send(song.ref, listOf(wren.id), "k".repeat(22)))
        val file = sender.friends.cards.single().second.file!!
        var now = 1_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.putIncoming(listOf(IncomingFile(file.fileId, null, lantern, file, at = 1_000)))
        server.getsLeft = 10_000

        // Its job, the Camp's fetch and the player's reads, one after the other: none ends it early.
        repeat(5) { assertEquals(FileStep.RETRY, files.receive(file.fileId)) }
        now += 29 * 60_000
        assertEquals(FileStep.RETRY, files.receive(file.fileId))
        now += 2 * 60_000
        assertEquals(FileStep.FAILED, files.receive(file.fileId))
        assertEquals(FileStage.FAILED, files.incoming.value.getValue(file.fileId).stage)
        assertEquals(emptyList<String>(), receiver.dir.list().orEmpty().toList())
    }

    @Test
    fun `a kept Camp song whose upload stalled, then brought some in a run cut short, gets its half hour again (Grok review)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(Random(97).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99))
        sender.phone.library += song
        assertTrue(sender.files(backgroundScope).send(song.ref, listOf(wren.id), "k".repeat(22)))
        val file = sender.friends.cards.single().second.file!!
        var now = 1_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.putIncoming(listOf(IncomingFile(file.fileId, null, lantern, file, at = 1_000)))
        assertEquals(FileStep.RETRY, files.receive(file.fileId))

        // Twenty minutes on its first part is up, and the run that brings it is cut short: its links come once.
        now += 20 * 60_000
        server.putsLeft = 1
        sender.files(backgroundScope).upload(file.fileId)
        server.downloadsLeft = 1
        server.gets.clear()
        assertEquals(FileStep.RETRY, files.receive(file.fileId))
        assertTrue("some of it came", server.gets.any { it.part == server.puts.single() })

        server.downloadsLeft = Int.MAX_VALUE
        now += 15 * 60_000
        assertEquals("a quarter of an hour since some came", FileStep.RETRY, files.receive(file.fileId))
        now += 31 * 60_000
        assertEquals(FileStep.FAILED, files.receive(file.fileId))
    }

    @Test
    fun `a friend's song on request whose upload starts after 40 minutes still arrives, as only a Camp's stall ends it (council)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
        val sender = Side("sender", server, listOf(kit))
        val sending = sender.files(backgroundScope, askMs = 0)
        assertEquals(SendAnswer.SENT, sending.send(sender.song(Random(98).nextBytes(200_000)), listOf(kit.id)))
        val card = sender.friends.cards.single().second
        val fileId = card.file!!.fileId
        var now = 1_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))

        // The sender's phone off a while: its upload not begun, the card here already.
        repeat(3) { assertEquals(FileStep.RETRY, files.receive(fileId)) }
        now += 20 * 60_000
        assertEquals(FileStep.RETRY, files.receive(fileId))
        now += 21 * 60_000
        assertEquals("forty minutes on, still waited for", FileStep.RETRY, files.receive(fileId))
        assertEquals(FileStep.DONE, sending.upload(fileId))
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
    }

    @Test
    fun `a friend's song whose upload has not begun says waiting, and asks for its links once a run, as the server takes 600 an hour (council)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
        val sender = Side("sender", server, listOf(kit))
        val sending = sender.files(backgroundScope, askMs = 0)
        assertEquals(SendAnswer.SENT, sending.send(sender.song(Random(99).nextBytes(200_000)), listOf(kit.id)))
        val card = sender.friends.cards.single().second
        val fileId = card.file!!.fileId
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))

        server.calls.clear()
        assertEquals(FileStep.RETRY, files.receive(fileId))
        assertEquals("its 2 min run: one files/download", 1, server.calls.count { it == "download" })
        assertTrue("its parts asked for all along", server.gets.size > 10)
        assertEquals("none of it here: waiting, never 0%", FileStage.WAITING, files.incoming.value.getValue(fileId).stage)

        // Up while it is asked for, after five asks: the links it has bring it, and it says receiving once some of it came.
        assertEquals(FileStep.DONE, sending.upload(fileId))
        val stored = server.files.getValue(fileId)
        val parts = server.objects.filterKeys { it.startsWith("f/$fileId/") }
        stored.complete = false
        server.objects.keys.removeAll(parts.keys)
        server.calls.clear()
        server.gets.clear()
        server.beforeGet = {
            if (server.gets.size == 5) {
                server.objects += parts
                stored.complete = true
            }
        }
        val shown = ArrayList<Triple<FileStage, Int, Int>>()
        assertEquals(FileStep.DONE, files.receive(fileId) { got, _ -> files.incoming.value.getValue(fileId).let { shown += Triple(it.stage, it.got, got) } })
        assertEquals(1, server.calls.count { it == "download" })
        val (stage, said, got) = shown.first()
        assertEquals(FileStage.RECEIVING, stage)
        assertEquals("what came, never 0% (Grok review)", got, said)
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
    }

    @Test
    fun `a download gives its job's turn back between two asks for a part not uploaded yet, and asks in its turn`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(Random(112).nextBytes(200_000))
        sender.phone.library += song
        assertTrue(sender.files(backgroundScope).send(song.ref, listOf(wren.id), "k".repeat(22)))
        val file = sender.friends.cards.single().second.file!!
        val files = Side("receiver", server, listOf(juniper)).files(backgroundScope)
        files.putIncoming(listOf(IncomingFile(file.fileId, null, lantern, file, at = 1_000)))
        val turn = FakeTurn()
        val asked = CopyOnWriteArrayList<Boolean>()
        server.beforeGet = { asked += turn.held }
        assertEquals(FileStep.RETRY, files.receive(file.fileId, turn))
        assertTrue("its 2 min run asked ${asked.size} times", asked.size > 10)
        assertTrue("each in its turn", asked.all { it })
        assertEquals("left after each, and not taken for nothing at the end", asked.indices.flatMap { listOf("left", "taken") }.dropLast(1), turn.heard)
    }

    @Test
    fun `a Camp that needs a song whose job waits for its turn gets it without one`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                val server = FakeFiles { 1_000L }
                val (asked, played) = campFiles(server, scope, 113, 114)
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, waitMs = 60_000)
                files.putIncoming(listOf(asked, played).map { IncomingFile(it.fileId, null, lantern, it, at = 1_000) })
                val uploads = listOf(notUploaded(asked, server), notUploaded(played, server, from = 1))
                val inLine = List(2) { CompletableDeferred<Unit>() }
                val runs = listOf(asked, played).mapIndexed { at, file ->
                    async(Dispatchers.Default) {
                        files.receive(file.fileId, FakeTurn {
                            inLine[at].complete(Unit)
                            awaitCancellation()
                        })
                    }
                }
                inLine.forEach { it.await() }
                uploads.forEach { it() }
                assertTrue("no turn comes", runs.all { it.isActive })

                files.fetch(asked, CampFetch.KEEP)
                assertEquals("fetched for the Camp", FileStep.DONE, runs[0].await())

                assertNotNull(files.playable(played.hash))
                val source = files.source(played.fileId)!!
                source.hold()
                val read = async(Dispatchers.IO) { source.read(Messages.FILE_PART_BYTES, ByteArray(100), 0, 100) }
                assertEquals("read by the Camp's player", FileStep.DONE, runs[1].await())
                assertEquals(100, read.await())
                source.release()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a job in line for its turn stays there once the Camp that fetched its song is over`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                val server = FakeFiles { 1_000L }
                val file = campFiles(server, scope, 122).single()
                val upload = notUploaded(file, server)
                val files = Side("receiver", server, listOf(juniper)).files(scope)
                // The Camp's own fetch gets no answer at any of its four tries, and the Camp is left.
                server.getsLeft = 0
                files.fetch(file, CampFetch.KEEP)
                while (server.getsLeft > -4) delay(10)
                files.ended()
                server.getsLeft = Int.MAX_VALUE

                val (inLine, comes) = List(2) { CompletableDeferred<Unit>() }
                var waits = false
                val turn = FakeTurn {
                    inLine.complete(Unit)
                    waits = true
                    try {
                        comes.await()
                    } finally {
                        waits = false
                    }
                }
                // The run goes on only as the test lets it, so its look for a Camp is over once it has nothing left to do. In [scope], as the
                // test would wait for a child of its own for ever once it fails.
                val line = StandardTestDispatcher()
                val run = scope.async(line) { files.receive(file.fileId, turn) }
                while (!inLine.isCompleted) {
                    line.scheduler.advanceUntilIdle()
                    delay(10)
                }
                assertTrue("it stays in line", waits)
                upload()
                comes.complete(Unit)
                while (run.isActive) {
                    line.scheduler.advanceUntilIdle()
                    delay(10)
                }
                assertEquals(FileStep.DONE, run.await())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a job gives its place back again when another run has its file's lock as the place comes`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                val server = FakeFiles { 1_000L }
                val file = campFiles(server, scope, 128).single()
                val files = Side("receiver", server, listOf(juniper)).files(scope)
                files.putIncoming(listOf(IncomingFile(file.fileId, null, lantern, file, at = 1_000)))
                // Two runs without a turn, one after the other: each has the lock from its first read till the test lets it go on.
                val (reads, goesOn) = List(2) { List(2) { CompletableDeferred<Unit>() } }
                fun holds(run: Int): suspend (String) -> Unit = {
                    reads[run].complete(Unit)
                    goesOn[run].await()
                }
                server.holdGet = holds(0)
                server.getsLeft = 0
                val first = async(Dispatchers.Default) { files.receive(file.fileId) }
                reads[0].await()
                val turn = FakeTurn {
                    if (!reads[1].isCompleted) {
                        server.holdGet = holds(1)
                        server.getsLeft = Int.MAX_VALUE
                        scope.launch { files.receive(file.fileId) }
                        reads[1].await()
                    }
                }
                // The run goes on only as the test lets it: with its place back, its next look at the lock is one step.
                val line = StandardTestDispatcher()
                val run = scope.async(line) { files.receive(file.fileId, turn) }
                while (turn.heard.isEmpty()) {
                    line.scheduler.advanceUntilIdle()
                    delay(10)
                }
                goesOn[0].complete(Unit)
                assertEquals(FileStep.RETRY, first.await())
                while ("taken" !in turn.heard) {
                    line.scheduler.advanceUntilIdle()
                    delay(10)
                }
                assertEquals(listOf("left", "taken", "left"), turn.heard)
                goesOn[1].complete(Unit)
                while (run.isActive) {
                    line.scheduler.advanceUntilIdle()
                    delay(10)
                }
                assertEquals(FileStep.DONE, run.await())
                assertEquals(listOf("left", "taken", "left", "taken"), turn.heard)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a job in line for its turn ends as the Camp's end takes its song away`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                val server = FakeFiles { 1_000L }
                val file = campFiles(server, scope, 123).single()
                notUploaded(file, server)
                val files = Side("receiver", server, listOf(juniper)).files(scope)
                files.putIncoming(listOf(IncomingFile(file.fileId, null, lantern, file, at = 1_000, temporary = true)))
                val inLine = CompletableDeferred<Unit>()
                val run = async(Dispatchers.Default) {
                    files.receive(file.fileId, FakeTurn {
                        inLine.complete(Unit)
                        awaitCancellation()
                    })
                }
                inLine.await()
                files.ended()
                assertEquals(FileStep.FAILED, run.await())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp's song goes up by the Camp's places, one a friend was sent before too, and not once it is up`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren, juniper))
        val files = sender.files(backgroundScope)
        val camp = "k".repeat(22)
        val (first, second) = listOf(126, 127).map { sender.song(Random(it).nextBytes(200_000), at = "Music/$it.mp3").also(sender.phone.library::add) }
        assertTrue(files.send(first.ref, listOf(wren.id), campId = camp))
        assertEquals(sender.phone.uploads.toList(), sender.phone.firsts.toList())

        assertEquals(SendAnswer.SENT, files.send(second, listOf(wren.id)))
        assertEquals("a friend's stands in line", 1, sender.phone.firsts.size)
        val fileId = sender.phone.uploads.last()
        assertTrue(files.send(second.ref, listOf(juniper.id), campId = camp))
        assertEquals("the same file", 2, sender.phone.uploads.size)
        assertEquals(fileId, sender.phone.firsts.last())

        assertEquals(FileStep.DONE, files.upload(fileId))
        assertTrue(files.send(second.ref, listOf(wren.id), campId = camp))
        assertEquals(2, sender.phone.firsts.size)
    }

    @Test
    fun `a Camp's song not up yet goes by the Camp's places again after KJB was killed, one a friend was sent before too`() = runTest(timeout = 30.seconds) {
        val sender = Side("sender", FakeFiles { 1_000L }, listOf(wren, juniper))
        val files = sender.files(backgroundScope)
        val camp = "k".repeat(22)
        val (first, second, third) = listOf(128, 129, 130).map { sender.song(Random(it).nextBytes(200_000), at = "Music/$it.mp3").also(sender.phone.library::add) }
        assertTrue(files.send(first.ref, listOf(wren.id), campId = camp))
        assertEquals(SendAnswer.SENT, files.send(second, listOf(wren.id)))
        assertTrue(files.send(second.ref, listOf(juniper.id), campId = camp))
        assertEquals(SendAnswer.SENT, files.send(third, listOf(wren.id)))
        val (one, two, three) = sender.phone.uploads.toList()

        sender.phone.uploads.clear()
        sender.phone.firsts.clear()
        val again = sender.files(backgroundScope)
        again.start()
        assertEquals(listOf(one, two, three), sender.phone.uploads.toList())
        assertEquals(listOf(one, two), sender.phone.firsts.toList())

        assertEquals(FileStep.DONE, again.upload(one))
        sender.phone.firsts.clear()
        again.resume()
        assertEquals("one that is up is asked for no more", listOf(two), sender.phone.firsts.toList())
    }

    @Test
    fun `songs sent and not up yet are in the order their Camp plays them, then as they were sent`() = runTest(timeout = 30.seconds) {
        val sender = Side("sender", FakeFiles { 1_000L }, listOf(wren))
        val files = sender.files(backgroundScope)
        val songs = listOf(141, 142, 143, 144).map { sender.song(Random(it).nextBytes(200_000), at = "Music/$it.mp3").also(sender.phone.library::add) }
        for (song in songs) assertTrue(files.send(song.ref, listOf(wren.id), campId = "k".repeat(22)))
        val (one, two, three, four) = sender.phone.uploads.toList()
        assertEquals("no Camp known", listOf(one, two, three, four), files.sendOrder(null))
        val hashes = songs.map { sender.phone.hash(it.path, File(it.path).length())!! }
        val state = Message.CampState("m1", 1_000, "k".repeat(22), 1, 1_000, 0, true, lantern, hashes[2], next = listOf(CampSong(lantern, "test:not-sent"), CampSong(lantern, hashes[1])))
        assertEquals("the song playing, the next, then the others", listOf(three, two, one, four), files.sendOrder(state))
        assertEquals(FileStep.DONE, files.upload(three))
        assertEquals("one that is up is no more", listOf(two, one, four), files.sendOrder(state))
    }

    @Test
    fun `after KJB was killed a song stands in line once its Camp is over, and one for the Camp after it goes by the Camp's places`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        // What a Camp's end starts goes on only when the test says so.
        val ends = SupervisorJob()
        val later = TestCoroutineScheduler()
        val files = sender.files(CoroutineScope(ends + StandardTestDispatcher(later)))
        // Not the flow it keeps for as long as it lives. Bounded here: a send cannot be cancelled there, by runTest neither.
        val own = ends.children.toList()
        suspend fun overNow() = assertNotNull("what the Camp's end started is over", withContext(Dispatchers.Default) {
            withTimeoutOrNull(10_000) {
                while (ends.children.any { it !in own }) {
                    later.runCurrent()
                    delay(5)
                }
            }
        })
        val camp = "k".repeat(22)
        val (first, second, third, fourth) = listOf(131, 132, 133, 134).map { sender.song(Random(it).nextBytes(200_000), at = "Music/$it.mp3").also(sender.phone.library::add) }
        assertTrue(files.send(first.ref, listOf(wren.id), campId = camp))
        // Of the first Camp only.
        assertTrue(files.send(fourth.ref, listOf(wren.id), campId = camp))
        // The Camp is over while the second's file is made on the server.
        server.beforeCreate = {
            files.ended()
            overNow()
        }
        assertTrue(files.send(second.ref, listOf(wren.id), campId = camp))
        server.beforeCreate = {}
        // A Camp's end still under way as the next Camp sends its first song.
        files.ended()
        assertTrue(files.send(third.ref, listOf(wren.id), campId = "m".repeat(22)))
        // The last Camp's first song plays in this one too, not up yet: the late end leaves it its place.
        assertTrue(files.send(first.ref, listOf(wren.id), campId = "m".repeat(22)))
        overNow()
        val sent = sender.phone.uploads.toList()

        sender.phone.uploads.clear()
        sender.phone.firsts.clear()
        sender.files(backgroundScope).start()
        assertEquals("all four go on", sent, sender.phone.uploads.toList())
        assertEquals("the next Camp's two go by the Camp's places", listOf(sent.first(), sent.last()), sender.phone.firsts.toList())
    }

    @Test
    fun `after KJB was killed a song whose Camp ended while its file was made does not go ahead of a friend's`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val files = sender.files(backgroundScope)
        val (friendsSong, campsSong) = listOf(135, 136).map { sender.song(Random(it).nextBytes(200_000), at = "Music/$it.mp3").also(sender.phone.library::add) }
        assertEquals(SendAnswer.SENT, files.send(friendsSong, listOf(wren.id)))
        // The only end of a Camp here, and all it started is over before the file is there.
        server.beforeCreate = {
            val before = backgroundScope.coroutineContext.job.children.toSet()
            files.ended()
            val end = backgroundScope.coroutineContext.job.children.toSet() - before
            assertTrue("the end started something", end.isNotEmpty())
            withContext(Dispatchers.Default) { withTimeout(10_000) { end.joinAll() } }
        }
        assertTrue(files.send(campsSong.ref, listOf(wren.id), campId = "k".repeat(22)))
        val sent = sender.phone.uploads.toList()
        assertEquals(2, sent.size)

        sender.phone.uploads.clear()
        sender.phone.firsts.clear()
        sender.files(backgroundScope).start()
        assertEquals("both go on, the friend's song first", sent, sender.phone.uploads.toList())
        assertEquals("the finished Camp's song is not put ahead", emptyList<String>(), sender.phone.firsts.toList())
    }

    @Test
    fun `a job whose song a Camp is fetching waits for that without its turn`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(60_000) {
                val server = FakeFiles { 1_000L }
                val file = campFiles(server, scope, 115).single()
                val files = Side("receiver", server, listOf(juniper)).files(scope)
                val (fetching, on) = List(2) { CompletableDeferred<Unit>() }
                server.holdGet = {
                    fetching.complete(Unit)
                    on.await()
                }
                files.fetch(file, CampFetch.KEEP)
                fetching.await()
                val turn = FakeTurn()
                val run = async(Dispatchers.Default) { files.receive(file.fileId, turn) }
                while (turn.heard.isEmpty()) delay(10)
                assertTrue("the Camp's goes on", run.isActive)
                assertEquals(listOf("left"), turn.heard)
                on.complete(Unit)
                assertEquals(FileStep.DONE, run.await())
                assertEquals(listOf("left", "taken"), turn.heard)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a song part way here keeps what came on every book write, a stall's too, so it never reads 0% again (Grok review)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(Random(79).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99))
        sender.phone.library += song
        val sending = sender.files(backgroundScope)
        assertTrue(sending.send(song.ref, listOf(wren.id), "k".repeat(22)))
        val file = sender.friends.cards.single().second.file!!
        assertEquals(FileStep.DONE, sending.upload(file.fileId))
        // Only its first part up so far.
        server.files.getValue(file.fileId).complete = false
        server.objects.keys.removeAll { it.startsWith("f/${file.fileId}/") && !it.endsWith("/0000") }
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.putIncoming(listOf(IncomingFile(file.fileId, null, lantern, file, at = 1_000)))

        assertEquals(FileStep.RETRY, files.receive(file.fileId))
        val entry = files.incoming.value.getValue(file.fileId)
        assertEquals(FileStage.RECEIVING, entry.stage)
        assertEquals("its first part, after the stall's book write", FileSeal.PART_RECORDS, entry.got)
    }

    @Test
    fun `a song part way here says what came after KJB starts again, before its job runs and as it runs (council)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(Random(90).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 99))
        sender.phone.library += song
        val sending = sender.files(backgroundScope)
        assertTrue(sending.send(song.ref, listOf(wren.id), "k".repeat(22)))
        val file = sender.friends.cards.single().second.file!!
        assertEquals(FileStep.DONE, sending.upload(file.fileId))
        server.files.getValue(file.fileId).complete = false
        server.objects.keys.removeAll { it.startsWith("f/${file.fileId}/") && !it.endsWith("/0000") }
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.files(backgroundScope).apply {
            putIncoming(listOf(IncomingFile(file.fileId, null, lantern, file, at = 1_000)))
            assertEquals(FileStep.RETRY, receive(file.fileId))
        }

        // KJB killed, then started again.
        val again = receiver.files(backgroundScope)
        again.start()
        assertEquals("after a start", FileSeal.PART_RECORDS, again.incoming.value.getValue(file.fileId).got)
        // Its job, in a process whose start has not read the parts yet.
        val job = receiver.files(backgroundScope)
        assertEquals(FileStep.RETRY, job.receive(file.fileId))
        assertEquals("as its job runs", FileSeal.PART_RECORDS, job.incoming.value.getValue(file.fileId).got)
    }

    @Test
    fun `a kept Camp song whose run stopped goes on as the Camp reads it, not at its job's backoff (council)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (file) = campFiles(server, scope, 96)
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                server.getsLeft = 0
                files.fetch(file, CampFetch.KEEP)
                // Its run began (none of it here: still waiting, council).
                while (synchronized(server) { "download" !in server.calls }) delay(10)
                delay(300)
                server.getsLeft = Int.MAX_VALUE

                assertNotNull(files.source(file.fileId))
                withTimeoutOrNull(5_000) {
                    while (files.incoming.value.getValue(file.fileId).stage != FileStage.SAVED) delay(10)
                }
                assertEquals(FileStage.SAVED, files.incoming.value.getValue(file.fileId).stage)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a song already here whose ack got no answer is acknowledged by a job that never waits for Wi-Fi`() = runTest {
        val bytes = Random(57).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.library += receiver.song(bytes, at = "Music/Rips/Paper Lantern.mp3")
        receiver.phone.wifiOnly = true
        server.acksLeft = 0
        val files = receiver.files(backgroundScope)

        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(listOf(fileId to false), receiver.phone.receives)
        server.acksLeft = Int.MAX_VALUE
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertNull(files.incoming.value.getValue(fileId).file.token)
    }

    @Test
    fun `a song in a format KJB cannot play goes as its card alone, never uploaded`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        assertEquals(SendAnswer.SENT, sender.files(backgroundScope).send(sender.song(Random(58).nextBytes(100_000), at = "Paper Lantern.wma"), listOf(wren.id)))
        assertEquals(listOf<SongFile?>(null), sender.friends.cards.map { it.second.file })
        assertTrue(server.files.isEmpty())
    }

    @Test
    fun `a card that could not go to a friend still here waits for the next run, a Camp's too`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val files = sender.files(backgroundScope)
        assertEquals(SendAnswer.SENT, files.send(sender.song(Random(59).nextBytes(100_000)), listOf(wren.id)))
        val fileId = server.files.keys.single()
        sender.friends.delivers = false
        assertEquals(FileStep.RETRY, files.upload(fileId))
        sender.friends.delivers = true
        assertEquals(FileStep.DONE, files.upload(fileId))
        assertEquals(fileId, sender.friends.cards.single().second.file?.fileId)

        // A Camp's card goes at once; one that could not goes with the upload.
        val song = sender.song(Random(60).nextBytes(100_000), at = "Ember Gate.mp3")
        sender.phone.library += song
        sender.friends.delivers = false
        assertTrue(files.send(song.ref, listOf(wren.id), "k".repeat(22)))
        sender.friends.delivers = true
        val campFile = server.files.keys.last()
        assertEquals(FileStep.DONE, files.upload(campFile))
        assertEquals("k".repeat(22), sender.friends.cards.last().second.file?.campId)
    }

    @Test
    fun `a download's links asked again are checked as the first ones, never read past their end`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val song = sender.song(Random(61).nextBytes(200_000))
        sender.phone.library += song
        assertTrue(sender.files(backgroundScope).send(song.ref, listOf(wren.id), "k".repeat(22)))
        // Not uploaded yet, so the links are asked again, at its next run (council); the second answer is one link short.
        val file = sender.friends.cards.single().second.file!!
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.putIncoming(listOf(IncomingFile(file.fileId, null, lantern, file, at = 1_000)))
        server.wholeLinks = 1

        assertEquals(FileStep.RETRY, files.receive(file.fileId))
        assertEquals(FileStep.FAILED, runCatching { files.receive(file.fileId) }.getOrNull())
        assertEquals(FileStage.FAILED, files.incoming.value.getValue(file.fileId).stage)
    }

    @Test
    fun `another version landing while a friend's song comes is asked about first, and Get it then saves theirs`() = runTest {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(62).nextBytes(300_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        // Another version of the song lands meanwhile: nothing saved without a yes (c5, rule B).
        receiver.phone.library += receiver.song(Random(63).nextBytes(290_000), at = "Music/Rips/Paper Lantern.mp3")

        assertEquals(FileStep.FAILED, files.receive(fileId))
        assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(fileId).stage)
        assertTrue(receiver.phone.saves.isEmpty())
        assertTrue("the server keeps it for Get it", server.calls.none { it == "ack $fileId" })
        files.download(fileId)
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertEquals(1, receiver.phone.saves.size)
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
    }

    @Test
    fun `No thanks lets their song go from this phone at once, and a month-old part all here goes at that start (council)`() = runTest {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(100).nextBytes(300_000), backgroundScope)
        val (oldId, oldCard) = sent(server, Random(102).nextBytes(300_000), backgroundScope)
        var now = 2_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        files.received(juniper, Message.Share("m2", 2_000, oldCard))
        receiver.phone.library += receiver.song(Random(101).nextBytes(290_000), at = "Music/Rips/Paper Lantern.mp3")
        assertEquals(FileStep.FAILED, files.receive(fileId))
        assertEquals(FileStep.FAILED, files.receive(oldId))

        assertTrue(files.decline(fileId))
        assertEquals("only the one still asked about", listOf(oldId), receiver.dir.list().orEmpty().map { it.substringBefore('.') }.distinct())
        now = 2_000L + SongFiles.KEEP_MS + 1
        receiver.files(backgroundScope).start()
        assertEquals(emptyList<String>(), receiver.dir.list().orEmpty().toList())
    }

    @Test
    fun `No thanks to a card on request not written down tells its sender nothing yet (Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(105).nextBytes(300_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card.copy(file = card.file!!.copy(onRequest = true))))
        receiver.phone.library += receiver.song(Random(106).nextBytes(290_000), at = "Music/Rips/Paper Lantern.mp3")
        assertEquals(FileStep.FAILED, files.receive(fileId))
        val have = { receiver.friends.posts.count { (it.third as? Message.CampSignal)?.type == CampSignalType.HAVE } }

        receiver.full(true)
        assertFalse(files.decline(fileId))
        assertEquals("still asked: no have it", 0, have())
        receiver.full(false)
        assertTrue(files.decline(fileId))
        assertEquals(1, have())
    }

    @Test
    fun `Get it on a song all here saves it on any network with Wi-Fi only on, as KJB comes to the front or the switch moves (council)`() = runTest {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(91).nextBytes(300_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        receiver.phone.library += receiver.song(Random(92).nextBytes(290_000), at = "Music/Rips/Paper Lantern.mp3")
        assertEquals(FileStep.FAILED, files.receive(fileId))
        assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(fileId).stage)
        receiver.phone.wifiOnly = true

        files.download(fileId)
        assertEquals("nothing to fetch, so no wait for Wi-Fi", fileId to false, receiver.phone.receives.last())
        files.resume()
        assertEquals(fileId to false, receiver.phone.receives.last())
        files.wifiOnlyChanged(true)
        assertEquals(fileId to false, receiver.phone.receives.last())
        assertEquals(FileStep.DONE, files.receive(fileId))
    }

    @Test
    fun `a Camp song kept on its own with another version here lands as its temporary copy, and Save asks first`() = runBlocking {
        // c5, rule B (lead): the Camp keeps playing it, nothing goes into the kjb folder without a yes.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (kept) = campFiles(server, scope, 64)
            val receiver = Side("receiver", server, listOf(juniper))
            receiver.phone.library += receiver.song(Random(65).nextBytes(290_000), at = "Music/Rips/Paper Lantern.mp3")
            val files = receiver.files(scope, windowRecords = 8)
            files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = kept)))
            files.fetch(kept, CampFetch.KEEP)
            withTimeout(5_000) {
                while (files.incoming.value[kept.fileId]?.stage != FileStage.SAVED) kotlinx.coroutines.delay(10)
            }
            assertTrue("kept for the Camp only", files.incoming.value.getValue(kept.fileId).temporary)
            assertTrue("nothing in the kjb folder", receiver.phone.saves.isEmpty())
            assertNotNull("the Camp still plays it", files.playable(kept.hash))

            assertEquals(KeepAnswer.OTHER_COPY, files.keep(kept.fileId))
            assertEquals(KeepAnswer.SAVED, files.keep(kept.fileId, other = true))
            assertEquals(1, receiver.phone.saves.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Get it to a Camp song's question while it still comes saves theirs once it lands, never as its temporary copy (Grok review)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (file) = campFiles(server, scope, 66)
            val receiver = Side("receiver", server, listOf(juniper))
            receiver.phone.library += receiver.song(Random(67).nextBytes(290_000), at = "Music/Rips/Paper Lantern.mp3")
            val files = receiver.files(scope, windowRecords = 8)
            files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = file)))
            server.getsLeft = 0
            files.fetch(file, CampFetch.TEMPORARY)
            withTimeout(5_000) {
                while (files.incoming.value[file.fileId] == null) kotlinx.coroutines.delay(10)
            }
            kotlinx.coroutines.delay(300)
            assertEquals(KeepAnswer.OTHER_COPY, files.keep(file.fileId))
            assertEquals(KeepAnswer.SAVED, files.keep(file.fileId, other = true))
            server.getsLeft = Int.MAX_VALUE

            assertEquals(FileStep.DONE, files.receive(file.fileId))
            assertFalse(files.incoming.value.getValue(file.fileId).temporary)
            assertEquals(1, receiver.phone.saves.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Save on a Camp song while the library cannot be read saves nothing yet, and asks once it can be (council)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (file) = campFiles(server, scope, 98)
                val receiver = Side("receiver", server, listOf(juniper))
                receiver.phone.library += receiver.song(Random(99).nextBytes(290_000), at = "Music/Rips/Paper Lantern.mp3")
                val files = receiver.files(scope, windowRecords = 8)
                files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = file)))
                server.getsLeft = 0
                files.fetch(file, CampFetch.TEMPORARY)
                while (files.incoming.value[file.fileId] == null) delay(10)
                delay(300)

                receiver.phone.unreadable = true
                assertEquals("said, not a silent close (Grok review)", KeepAnswer.NOT_READ, files.keep(file.fileId))
                assertTrue("still the temporary copy", files.incoming.value.getValue(file.fileId).temporary)
                receiver.phone.unreadable = false
                assertEquals(KeepAnswer.OTHER_COPY, files.keep(file.fileId))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp copy neither written down nor put back is logged and stays under way`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (file) = campFiles(server, scope, 69)
            val receiver = Side("receiver", server, listOf(juniper))
            val logs = CopyOnWriteArrayList<String>()
            val files = receiver.files(scope, windowRecords = 8, log = { logs += it })
            // Its part is with the Camp's copies by now: the disk is full, and a folder has the part's old place.
            server.beforeAck = {
                receiver.full(true)
                File(receiver.dir, "${file.fileId}.${file.ext}/x").mkdirs()
            }
            files.fetch(file, CampFetch.TEMPORARY)
            withTimeout(60_000) {
                while (logs.none { it.startsWith("song file: a part not put back (") }) delay(10)
            }
            assertEquals(FileStage.RECEIVING, files.incoming.value.getValue(file.fileId).stage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp Save whose last book write fails once the song is kept still says saved (Grok review)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val server = FakeFiles { 1_000L }
            val (file) = campFiles(server, scope, 68)
            val receiver = Side("receiver", server, listOf(juniper))
            val files = receiver.files(scope, windowRecords = 8)
            // With the friend's lyrics, which the Save hands on and lets go.
            files.received(juniper, Message.Share("m1", 2_000, Card(CardKind.SONG, listOf(lantern), file = file), lyrics))
            files.fetch(file, CampFetch.TEMPORARY)
            withTimeout(5_000) {
                while (files.incoming.value[file.fileId]?.stage != FileStage.SAVED) kotlinx.coroutines.delay(10)
            }
            // Written down as kept, then the disk is full.
            receiver.phone.afterSave = { receiver.full(true) }
            assertEquals(KeepAnswer.SAVED, files.keep(file.fileId))
            receiver.phone.afterSave = {}
            receiver.full(false)
            assertFalse(files.incoming.value.getValue(file.fileId).temporary)
            assertEquals(receiver.phone.saves.single(), files.incoming.value.getValue(file.fileId).saved)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp Save stopped as its lyrics are written leaves no second copy, and one not written down leaves no lyrics (council)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val (first, second) = campFiles(server, scope, 93, 94)
                val receiver = Side("receiver", server, listOf(juniper))
                val files = receiver.files(scope, windowRecords = 8)
                for (file in listOf(first, second)) {
                    files.received(juniper, Message.Share("m-${file.fileId}", 2_000, Card(CardKind.SONG, listOf(lantern), file = file), lyrics))
                    files.fetch(file, CampFetch.TEMPORARY)
                }
                while (listOf(first, second).any { files.incoming.value[it.fileId]?.stage != FileStage.SAVED }) delay(10)
                // The phone turns as the friend's lyrics are written: the activity's Save is stopped there.
                val save = scope.async(start = CoroutineStart.LAZY) { files.keep(first.fileId) }
                receiver.phone.onLyrics = { save.cancel() }
                save.start()
                save.join()
                receiver.phone.onLyrics = {}
                assertEquals("kept already: Save again saves nothing", KeepAnswer.HAD, files.keep(first.fileId))
                assertEquals(1, File(receiver.root, "saved").list().orEmpty().size)
                while (receiver.phone.pipeline.isEmpty()) delay(10)

                // Not written down: no copy, and none of their lyrics.
                val handedOn = receiver.phone.pipeline.size
                receiver.full(true)
                assertEquals(KeepAnswer.NOT_SAVED, files.keep(second.fileId))
                receiver.full(false)
                assertEquals(handedOn, receiver.phone.pipeline.size)
                assertTrue(files.incoming.value.getValue(second.fileId).temporary)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a Camp send cancelled while its card goes still queues its upload, so its file in the book never waits with nothing uploading it (b2 council r5)`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val files = sender.files(backgroundScope)
        val song = sender.song(Random(71).nextBytes(100_000))
        sender.phone.library += song
        val posting = CompletableDeferred<Unit>()
        sender.friends.onSend = { posting.complete(Unit) }
        sender.friends.sendMs = 5_000
        val send = backgroundScope.launch { files.send(song.ref, listOf(wren.id), "k".repeat(22)) }
        posting.await()
        send.cancel()
        send.join()
        assertEquals(server.files.keys.toList(), sender.phone.uploads)
    }

    @Test
    fun `a Camp send cancelled while the server makes its file still books it and queues its upload, so no server file is left with no book row (b2 council r6)`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val files = sender.files(backgroundScope)
        val song = sender.song(Random(72).nextBytes(100_000))
        sender.phone.library += song
        val making = CompletableDeferred<Unit>()
        server.beforeCreate = { making.complete(Unit) }
        server.answerMs = 5_000
        val send = backgroundScope.launch { files.send(song.ref, listOf(wren.id), "k".repeat(22)) }
        making.await()
        send.cancel()
        send.join()
        assertEquals(server.files.keys.toList(), sender.phone.uploads)
    }

    @Test
    fun `a Camp card that could not go and could not be kept for the upload is no send (Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val files = sender.files(backgroundScope)
        val song = sender.song(Random(69).nextBytes(100_000))
        sender.phone.library += song
        sender.friends.delivers = false
        sender.friends.onSend = { sender.full(true) }
        assertFalse(files.send(song.ref, listOf(wren.id), "k".repeat(22)))
        sender.full(false)
    }

    @Test
    fun `a song that lands while the library cannot be read waits for it, so the same audio is never saved twice (Grok review)`() = runTest {
        val bytes = Random(70).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        receiver.phone.library += receiver.song(bytes, at = "Music/Rips/Paper Lantern.mp3")
        receiver.phone.unreadable = true
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))

        assertEquals(FileStep.RETRY, files.receive(fileId))
        assertTrue(receiver.phone.saves.isEmpty())
        receiver.phone.unreadable = false
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertTrue(receiver.phone.saves.isEmpty())
        assertTrue(files.incoming.value.getValue(fileId).had)
    }

    @Test
    fun `a song all here asked about first keeps its part past a restart and the server's end, so Get it lands it (Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(71).nextBytes(300_000), backgroundScope)
        var now = 2_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        receiver.phone.library += receiver.song(Random(72).nextBytes(290_000), at = "Music/Rips/Paper Lantern.mp3")
        assertEquals(FileStep.FAILED, files.receive(fileId))
        server.expire()
        now = card.file!!.expiresAt + 1

        val again = receiver.files(backgroundScope)
        again.start()
        assertEquals(FileStage.OTHER_COPY, again.incoming.value.getValue(fileId).stage)
        again.download(fileId)
        assertEquals(FileStep.DONE, again.receive(fileId))
        assertEquals(1, receiver.phone.saves.size)
    }

    @Test
    fun `songs of the card's title and artist are read at most so many, nearest first (Grok review)`() = runTest {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(73).nextBytes(200_000), backgroundScope)
        val receiver = Side("receiver", server, listOf(juniper))
        // Ten other versions of the song, each a second or more off: none of the same length.
        receiver.phone.library += (0 until 10).map { receiver.song(Random(80 + it).nextBytes(1_000), at = "Music/Live/Paper Lantern $it.mp3").copy(durationMs = lantern.durationMs + 1_000 + it * 100) }
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(fileId).stage)
        assertTrue(receiver.phone.hashed.distinct().size <= 8)
        assertTrue("the nearest read", "Music/Live/Paper Lantern 0.mp3" in receiver.phone.hashed.joinToString())
    }

    @Test
    fun `two sends of one song at once make one file on the server, the second granted it`() = runBlocking {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren, juniper))
        val song = sender.song(Random(41).nextBytes(300_000))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val files = sender.files(scope)
        val creating = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        server.beforeCreate = { if (creating.complete(Unit)) go.await() }
        val first = scope.async { files.send(song, listOf(wren.id)) }
        creating.await()
        val second = scope.async { files.send(song, listOf(juniper.id)) }
        // Time for the second to reach files/create, or to wait for the first.
        delay(500)
        go.complete(Unit)

        assertEquals(SendAnswer.SENT, first.await())
        assertEquals(SendAnswer.SENT, second.await())
        assertEquals(listOf("create", "grant"), server.calls)
        assertEquals(1, server.files.size)
        scope.cancel()
    }

    @Test
    fun `Send again tapped twice, or the notification's Send with it, sends the friend's ask once`() = runBlocking {
        val server = FakeFiles { 1_000L }
        val owner = Side("owner", server, listOf(wren))
        owner.phone.askFirst = true
        owner.phone.library += owner.song(Random(42).nextBytes(110_000))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val files = owner.files(scope)
        files.received(wren, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern))
        val ask = files.asks.value.single()
        val creating = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        server.beforeCreate = { if (creating.complete(Unit)) go.await() }
        val answered = java.util.Collections.synchronizedList(ArrayList<Boolean>())
        val tap = scope.async { files.sendAgain(ask) }
        creating.await()
        val again = scope.async { files.sendAgain(ask) }
        val notification = files.reply(wren.id, lantern, send = true, done = answered::add)
        delay(500)
        go.complete(Unit)

        assertEquals(true, tap.await())
        assertNull("the second tap: answered already, so nothing is said", again.await())
        notification.join()
        assertEquals(listOf("create"), server.calls)
        assertEquals(listOf(true), answered)
        assertTrue(files.asks.value.isEmpty())
        scope.cancel()
    }

    @Test
    fun `No thanks after Get it leaves their file coming, and Get it while No thanks goes waits for it`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val server = FakeFiles { 1_000L }
            val receiver = Side("receiver", server, listOf(juniper))
            receiver.phone.library += receiver.song(Random(45).nextBytes(290_000), at = "Music/Rips/Paper Lantern.mp3")
            val files = receiver.files(scope)
            val (first, firstCard) = sent(server, Random(44).nextBytes(300_000), scope)
            files.received(juniper, Message.Share("m1", 2_000, firstCard))
            assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(first).stage)
            files.download(first)
            assertTrue(files.decline(first))
            assertEquals(FileStage.WAITING, files.incoming.value[first]?.stage)
            assertTrue("nothing told the server", server.calls.none { it == "ack $first" })

            // Get it tapped as No thanks reaches the server (c5): No thanks went first, so nothing comes.
            receiver.phone.receives.clear()
            val (second, secondCard) = sent(server, Random(43).nextBytes(300_000), scope)
            files.received(juniper, Message.Share("m2", 3_000, secondCard))
            var getting: kotlinx.coroutines.Deferred<Unit>? = null
            server.beforeAck = {
                getting = scope.async { files.download(second) }
                withTimeoutOrNull(500) { getting?.await() }
            }
            assertTrue(files.decline(second))
            server.beforeAck = {}
            getting!!.await()
            assertNull(files.incoming.value[second])
            assertTrue("never fetched", receiver.phone.receives.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Not now while Send again goes waits for it, and tells the friend nothing once it sent`() = runBlocking {
        val server = FakeFiles { 1_000L }
        val owner = Side("owner", server, listOf(wren))
        owner.phone.askFirst = true
        owner.phone.library += owner.song(Random(46).nextBytes(110_000))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val files = owner.files(scope)
        files.received(wren, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern))
        val ask = files.asks.value.single()
        val creating = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        server.beforeCreate = { if (creating.complete(Unit)) go.await() }
        val send = scope.async { files.sendAgain(ask) }
        creating.await()
        val notNow = scope.async { files.dismiss(ask) }
        delay(500)
        go.complete(Unit)

        assertEquals(true, send.await())
        assertTrue(notNow.await())
        assertTrue("no Not now after the song went", owner.friends.posts.isEmpty())
        assertTrue(files.asks.value.isEmpty())
        scope.cancel()
    }

    @Test
    fun `Send in KJB after the notification's Not now answered the ask sends nothing and says nothing (u6fix r1)`() = runTest {
        val server = FakeFiles { 1_000L }
        val owner = Side("owner", server, listOf(wren))
        owner.phone.askFirst = true
        owner.phone.library += owner.song(Random(47).nextBytes(110_000))
        val files = owner.files(backgroundScope)
        files.received(wren, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern))
        val ask = files.asks.value.single()
        assertTrue(files.dismiss(ask))
        assertNull(files.sendAgain(ask))
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun `isFile of the phone counts a link to a song, and no folder, link to nothing or nothing`() {
        val phone = PhoneFiles(object : ContextWrapper(null) {})
        val song = File(folder.root, "Paper Lantern.mp3").apply { writeBytes(byteArrayOf(1)) }
        val link = Files.createSymbolicLink(File(folder.root, "link.mp3").toPath(), song.toPath())
        assertTrue(phone.isFile(song.path))
        assertTrue(phone.isFile(link.toString()))
        assertFalse(phone.isFile(folder.root.path))
        assertTrue(song.delete())
        assertFalse(phone.isFile(link.toString()))
        assertFalse(phone.isFile(song.path))
    }

    @Test
    fun `this phone's audio is the same only with its start and then its whole hash the card's`() = runBlocking {
        val phone = PhoneFiles(object : ContextWrapper(null) {})
        val bytes = Random(47).nextBytes(300_000)
        val mine = File(folder.root, "Paper Lantern.mp3").apply { writeBytes(bytes) }
        val hash = phone.hash(mine.path, mine.length())!!
        val other = File(folder.root, "Paper Lantern (live).mp3").apply { writeBytes(bytes.copyOf().also { it[150_000] = (it[150_000] + 1).toByte() }) }
        val longer = File(folder.root, "Paper Lantern (long).mp3").apply { writeBytes(bytes + 1) }

        assertEquals(mine.path, phone.sameAudio(listOf(other.path, longer.path, File(folder.root, "gone.mp3").path, mine.path), hash))
        assertNull("the same start, another middle", phone.sameAudio(listOf(other.path), hash))
        assertNull(phone.sameAudio(listOf(longer.path), hash))
        assertNull(phone.sameAudio(listOf(mine.path), hash.substringBeforeLast(':') + ":" + "0".repeat(64)))
    }

    // Helpers

    /** A song file sent and uploaded by a sender: its id and the card a friend gets. */
    // A song's file on request (u6 round 3): never uploaded to a friend who has the song. Made-up names only.

    @Test
    fun `a song to a friend on 4_4 goes as its card at once, its file up once they need it, never once they have it, else after a while`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
                val sender = Side("sender", server, listOf(kit, wren))
                val files = sender.files(scope, askMs = 60_000)

                // Have it: the card went at once, its file on request; nothing goes up, and the file goes from the server.
                assertEquals(SendAnswer.SENT, files.send(sender.song(Random(60).nextBytes(200_000)), listOf(kit.id)))
                assertEquals("the card went at once", listOf(kit.id), sender.friends.cards.map { it.first })
                val card = sender.friends.cards.single().second
                assertTrue(card.file!!.onRequest)
                val had = card.file!!.fileId
                files.received(kit, Message.CampSignal("a1", 2_000, null, CampSignalType.HAVE, fileId = had))
                assertEquals(FileStep.DONE, files.upload(had))
                assertTrue(server.puts.isEmpty())
                assertTrue("the server lets it go", had !in server.files)

                // Need it: the upload waiting for the answer goes at once, and no second card follows it.
                assertEquals(SendAnswer.SENT, files.send(sender.song(Random(61).nextBytes(200_000), at = "Ember Gate.mp3"), listOf(kit.id)))
                val needed = sender.friends.cards.last().second.file!!.fileId
                val up = async(Dispatchers.Default) { files.upload(needed) }
                assertNull("it waits for the answer", withTimeoutOrNull(300) { up.await() })
                assertTrue(server.puts.isEmpty())
                files.received(kit, Message.CampSignal("a2", 3_000, null, CampSignalType.WANT, song = lantern, fileId = needed))
                assertEquals(FileStep.DONE, up.await())
                assertTrue(server.files.getValue(needed).complete)
                assertEquals("one card a send", 2, sender.friends.cards.size)
                assertTrue("a want naming the file asks nothing of the owner", files.asks.value.isEmpty())

                // With a friend before 4.4 too: no wait, theirs after the upload as ever, Kit's at once on request.
                assertEquals(SendAnswer.SENT, files.send(sender.song(Random(62).nextBytes(200_000), at = "Harbour Bell.mp3"), listOf(kit.id, wren.id)))
                val both = sender.friends.cards.last().second.file!!
                assertEquals(kit.id, sender.friends.cards.last().first)
                assertTrue(both.onRequest)
                assertEquals(FileStep.DONE, files.upload(both.fileId))
                assertEquals(wren.id, sender.friends.cards.last().first)
                assertFalse(sender.friends.cards.last().second.file!!.onRequest)
                assertEquals(4, sender.friends.cards.size)

                // A Camp's card is never on request: the member streams while the host uploads.
                assertEquals(SendAnswer.SENT, files.send(sender.song(Random(63).nextBytes(200_000), at = "Glass Rooms.mp3"), listOf(kit.id), campId = "Y2FtcC1vbmUtMTIzNDU2Nw"))
                assertFalse(sender.friends.cards.last().second.file!!.onRequest)

                // No answer: after a while it goes up as today, its card already there.
                val later = sender.files(scope, askMs = 200)
                assertEquals(SendAnswer.SENT, later.send(sender.song(Random(64).nextBytes(200_000), at = "Quiet Pier.mp3"), listOf(kit.id)))
                val quiet = sender.friends.cards.last().second.file!!
                assertTrue(quiet.onRequest)
                assertEquals(FileStep.DONE, later.upload(quiet.fileId))
                assertTrue(server.files.getValue(quiet.fileId).complete)
                assertEquals(6, sender.friends.cards.size)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `an upload on request gives its job's turn back while it waits for the answer, one on nobody's request never does`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
                val sender = Side("sender", server, listOf(kit, wren))
                val files = sender.files(scope, askMs = 60_000)
                assertEquals(SendAnswer.SENT, files.send(sender.song(Random(110).nextBytes(200_000)), listOf(kit.id)))
                val asked = sender.friends.cards.single().second.file!!.fileId
                val turn = FakeTurn()
                val put = CopyOnWriteArrayList<Boolean>()
                server.afterPut = { put += turn.held }
                val up = async(Dispatchers.Default) { files.upload(asked, turn) }
                assertNull("it waits for the answer", withTimeoutOrNull(300) { up.await() })
                assertEquals(listOf("left"), turn.heard)
                files.received(kit, Message.CampSignal("a1", 3_000, null, CampSignalType.WANT, song = lantern, fileId = asked))
                assertEquals(FileStep.DONE, up.await())
                assertEquals(listOf("left", "taken"), turn.heard)
                assertEquals("its part goes up in its turn", listOf(true), put)

                assertEquals(SendAnswer.SENT, files.send(sender.song(Random(111).nextBytes(200_000), at = "Harbour Bell.mp3"), listOf(wren.id)))
                val own = FakeTurn()
                assertEquals(FileStep.DONE, files.upload(server.files.keys.last(), own))
                assertEquals(emptyList<String>(), own.heard)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `each part of an upload goes up as one part of its turn, its second try too`() = runTest {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren))
        val files = sender.files(backgroundScope)
        assertEquals(SendAnswer.SENT, files.send(sender.song(Random(120).nextBytes(2 * Messages.FILE_PART_BYTES.toInt())), listOf(wren.id)))
        val turn = FakeTurn()
        val inPart = CopyOnWriteArrayList<Boolean>()
        server.afterPut = { inPart += turn.parts > 0 }
        server.putErrors = 1
        assertEquals(FileStep.DONE, files.upload(server.files.keys.single(), turn))
        assertEquals(listOf(true, true), inPart)
        assertEquals(2 to 0, turn.begun to turn.parts)
    }

    @Test
    fun `an upload on request whose wait is over keeps its job's turn`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
        val sender = Side("sender", server, listOf(kit))
        val files = sender.files(backgroundScope, askMs = 0)
        assertEquals(SendAnswer.SENT, files.send(sender.song(Random(124).nextBytes(200_000)), listOf(kit.id)))
        val turn = FakeTurn()
        assertEquals(FileStep.DONE, files.upload(server.files.keys.single(), turn))
        assertEquals(emptyList<String>(), turn.heard)
    }

    @Test
    fun `a file every asked friend has goes from the server, also after a restart, and a friend sent it meanwhile still gets theirs (Grok review)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
                val sender = Side("sender", server, listOf(kit, wren))
                val song = sender.song(Random(74).nextBytes(200_000))
                assertEquals(SendAnswer.SENT, sender.files(scope).send(song, listOf(kit.id)))
                val fileId = sender.friends.cards.single().second.file!!.fileId
                // KJB started again: its upload waits for the answer once more.
                val files = sender.files(scope, askMs = 60_000)
                val up = async(Dispatchers.Default) { files.upload(fileId) }
                assertNull("it waits for the answer", withTimeoutOrNull(300) { up.await() })
                // Wren is sent the song just as the file goes: granted it only if it stays, else a file of their own.
                val meanwhile = AtomicReference<Deferred<SendAnswer>>()
                server.beforeDelete = {
                    meanwhile.set(scope.async { files.send(song, listOf(wren.id)) })
                    delay(300)
                }
                files.received(kit, Message.CampSignal("a1", 2_000, null, CampSignalType.HAVE, fileId = fileId))
                assertEquals(FileStep.DONE, up.await())
                assertEquals(SendAnswer.SENT, meanwhile.get().await())
                assertTrue(server.puts.isEmpty())
                assertEquals("Wren's own file", 1, server.files.size)
                val theirs = server.files.keys.single()
                assertEquals(FileStep.DONE, files.upload(theirs))
                assertEquals(wren.id to theirs, sender.friends.cards.last().let { (to, card) -> to to card.file!!.fileId })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a send whose wait for answers ran out asks files_done first, so nothing goes up into a file its friend ended (council)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
                val sender = Side("sender", server, listOf(kit))
                val files = sender.files(scope, askMs = 200)
                assertEquals(SendAnswer.SENT, files.send(sender.song(Random(75).nextBytes(200_000)), listOf(kit.id)))
                val file = sender.friends.cards.single().second.file!!
                // Kit's phone had the song and acknowledged it; its have it never came.
                assertTrue(server.ackFile(file.fileId, file.token!!))
                assertEquals(FileStep.FAILED, files.upload(file.fileId))
                assertTrue("nothing went up", server.puts.isEmpty())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a send's wait for answers is its 3 min at most, even with the phone's clock set back (council)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
                var now = 10 * 60 * 60_000L
                val sender = Side("sender", server, listOf(kit), clock = { now })
                val files = sender.files(scope, askMs = 200)
                assertEquals(SendAnswer.SENT, files.send(sender.song(Random(76).nextBytes(200_000)), listOf(kit.id)))
                val fileId = sender.friends.cards.single().second.file!!.fileId
                now -= 5 * 60 * 60_000L
                assertEquals("up after its wait, not 5 h on", FileStep.DONE, withTimeoutOrNull(10_000) { files.upload(fileId) })
                assertTrue(server.files.getValue(fileId).complete)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `the same song sent again to a friend still asked goes as its card at once, so a have it loses neither card nor note (council)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
                val sender = Side("sender", server, listOf(kit))
                val files = sender.files(scope, askMs = 60_000)
                val song = sender.song(Random(77).nextBytes(200_000))
                assertEquals(SendAnswer.SENT, files.send(song, listOf(kit.id)))
                assertEquals(SendAnswer.SENT, files.send(song, listOf(kit.id), note = "The live one, track two"))
                assertEquals("the second card at once", 2, sender.friends.cards.size)
                val again = sender.friends.cards.last().second
                assertEquals("The live one, track two", again.note)
                assertTrue(again.file!!.onRequest)
                val fileId = again.file!!.fileId
                assertEquals(sender.friends.cards.first().second.file!!.fileId, fileId)

                files.received(kit, Message.CampSignal("a1", 2_000, null, CampSignalType.HAVE, fileId = fileId))
                assertEquals(FileStep.DONE, files.upload(fileId))
                assertTrue(server.puts.isEmpty())
                assertEquals(2, sender.friends.cards.size)

                // A third that could not go waits with the upload, its friend no longer waited for: a have it then loses it not (Grok review).
                val other = sender.song(Random(78).nextBytes(200_000), at = "Ember Gate.mp3")
                assertEquals(SendAnswer.SENT, files.send(other, listOf(kit.id)))
                sender.friends.delivers = false
                assertEquals(SendAnswer.SENT, files.send(other, listOf(kit.id), note = "This one too"))
                sender.friends.delivers = true
                val later = sender.friends.cards.last().second.file!!.fileId
                files.received(kit, Message.CampSignal("a2", 3_000, null, CampSignalType.HAVE, fileId = later))
                assertEquals(FileStep.DONE, files.upload(later))
                assertEquals("This one too", sender.friends.cards.last().second.note)
                assertEquals(4, sender.friends.cards.size)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a second card that could not go still goes when its file ends, by a have it or the server, never dropped with its note (Grok review)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
                val sender = Side("sender", server, listOf(kit))
                val files = sender.files(scope, askMs = 60_000)

                // The server lets the file go, every token acknowledged: the upload hears Gone. Changed on purpose (council): the
                // second card's token is a new one, as their phone may have acknowledged the first.
                val song = sender.song(Random(80).nextBytes(200_000))
                assertEquals(SendAnswer.SENT, files.send(song, listOf(kit.id)))
                val first = sender.friends.cards.single().second.file!!
                sender.friends.delivers = false
                assertEquals(SendAnswer.SENT, files.send(song, listOf(kit.id), note = "The live one, track two"))
                sender.friends.delivers = true
                server.files.getValue(first.fileId).tokens.toList().forEach { assertTrue(server.ackFile(first.fileId, it)) }
                assertEquals(FileStep.FAILED, files.upload(first.fileId))
                assertEquals("The live one, track two", sender.friends.cards.last().second.note)
                assertEquals(2, sender.friends.cards.size)

                // Their have it heard while the second card was being handed over: no token left, the file goes.
                val other = sender.song(Random(81).nextBytes(200_000), at = "Ember Gate.mp3")
                assertEquals(SendAnswer.SENT, files.send(other, listOf(kit.id)))
                val later = sender.friends.cards.last().second.file!!.fileId
                server.puts.clear()
                sender.friends.delivers = false
                sender.friends.onSend = { runBlocking { files.received(kit, Message.CampSignal("a1", 2_000, null, CampSignalType.HAVE, fileId = later)) } }
                assertEquals(SendAnswer.SENT, files.send(other, listOf(kit.id), note = "This one too"))
                sender.friends.onSend = {}
                sender.friends.delivers = true
                assertEquals(FileStep.DONE, files.upload(later))
                assertTrue(server.puts.isEmpty())
                assertEquals("This one too", sender.friends.cards.last().second.note)
                assertEquals(4, sender.friends.cards.size)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a song whose own copy was deleted after a have it is fetched again on Get their copy, even as the same file (council)`() = runTest(timeout = 30.seconds) {
        val bytes = Random(82).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        // Another friend still on it: the file stays after this phone's ack.
        server.files.getValue(fileId).tokens += "t-rook"
        var now = 1_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val own = receiver.song(bytes, at = "Music/Rips/Paper Lantern.mp3")
        receiver.phone.library += own
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertTrue(files.incoming.value.getValue(fileId).had)

        now += 60_000
        receiver.phone.library.clear()
        assertTrue(File(own.path).delete())
        assertTrue(files.getCopy(juniper.id, card.songs.single()))
        // Their phone grants the same file again.
        files.received(juniper, Message.Share("m2", 3_000, card))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        assertEquals(FileStep.DONE, files.receive(fileId))
        val entry = files.incoming.value.getValue(fileId)
        assertEquals(FileStage.SAVED, entry.stage)
        assertFalse(entry.had)
        assertTrue(File(entry.saved!!).isFile)
    }

    @Test
    fun `a had song asked for again while its late ack is under way keeps the grant's token, the same one too, and is fetched by the Wi-Fi only job, not that one (Grok review, council)`() = runTest(timeout = 30.seconds) {
        for ((same, wifiOnly) in listOf(false to true, true to true, false to false)) {
            val bytes = Random(if (same) 84 else if (wifiOnly) 83 else 82).nextBytes(200_000)
            val server = FakeFiles { 1_000L }
            val (fileId, card) = sent(server, bytes, backgroundScope)
            // Their phone gave the same token again (an older KJB, or their have it never came), or a new one.
            val token = if (same) card.file!!.token!! else "t-wren2"
            server.files.getValue(fileId).tokens += setOf("t-rook", token)
            var now = 1_000L
            val receiver = Side("receiver-$same-$wifiOnly", server, listOf(juniper), clock = { now })
            receiver.phone.wifiOnly = wifiOnly
            val own = receiver.song(bytes, at = "Music/Rips/Paper Lantern.mp3")
            receiver.phone.library += own
            val files = receiver.files(backgroundScope)
            // Its ack got no answer: a job, on any network, acks it later.
            server.acksLeft = 0
            files.received(juniper, Message.Share("m1", 2_000, card))
            assertTrue(files.incoming.value.getValue(fileId).had)
            server.acksLeft = Int.MAX_VALUE

            now += 60_000
            receiver.phone.library.clear()
            assertTrue(File(own.path).delete())
            assertTrue(files.getCopy(juniper.id, card.songs.single()))
            var regranted = false
            server.beforeAck = {
                if (!regranted) {
                    regranted = true
                    files.received(juniper, Message.Share("m2", 3_000, card.copy(file = card.file!!.copy(token = token))))
                }
            }
            assertEquals("same token $same", FileStep.DONE, files.receive(fileId))
            assertTrue(regranted)
            // Its job is queued after the ack's, never dropped as that one ends (Opus).
            assertEquals("same token $same", listOf(fileId), receiver.phone.follows)
            if (wifiOnly) {
                // Changed on purpose (council): the ack's job, on any network, fetches nothing; the one asked for on Wi-Fi only does.
                val waiting = files.incoming.value.getValue(fileId)
                assertEquals("same token $same", FileStage.WAITING, waiting.stage)
                assertEquals("same token $same", token, waiting.file.token)
                assertEquals(fileId to true, receiver.phone.receives.last())
                server.beforeAck = {}
                assertEquals(FileStep.DONE, files.receive(fileId))
            }
            val entry = files.incoming.value.getValue(fileId)
            assertEquals(FileStage.SAVED, entry.stage)
            assertFalse(entry.had)
            assertTrue(File(entry.saved!!).isFile)
        }
        // In the app that job is queued after the ack's job while it runs, on either network, never dropped, and only once;
        // never a Wi-Fi only job's follower on any network (council, Grok review, Opus).
        assertTrue(File("src/main/java/app/lyrify/huddle/PhoneFiles.kt").readText().substringAfter("fun receive(context: Context").substringBefore("fun send(").let { it.contains("follow || wifiOnly -> ExistingWorkPolicy.APPEND_OR_REPLACE") && it.contains("!it.state.isFinished && it.constraints.requiredNetworkType == network && !(follow && it.state == WorkInfo.State.RUNNING)") })
    }

    @Test
    fun `a had song asked for again as its late ack goes is waited for with its job's turn given back`() = runTest(timeout = 30.seconds) {
        val bytes = Random(121).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        server.files.getValue(fileId).tokens += setOf("t-rook", "t-wren2")
        var now = 1_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val own = receiver.song(bytes, at = "Music/Rips/Paper Lantern.mp3")
        receiver.phone.library += own
        val files = receiver.files(backgroundScope)
        server.acksLeft = 0
        files.received(juniper, Message.Share("m1", 2_000, card))
        server.acksLeft = Int.MAX_VALUE

        now += 60_000
        receiver.phone.library.clear()
        assertTrue(File(own.path).delete())
        assertTrue(files.getCopy(juniper.id, card.songs.single()))
        var regranted = false
        server.beforeAck = {
            if (!regranted) {
                regranted = true
                files.received(juniper, Message.Share("m2", 3_000, card.copy(file = card.file!!.copy(token = "t-wren2"))))
                notUploaded(card.file!!, server)
            }
        }
        val turn = FakeTurn()
        assertEquals(FileStep.RETRY, files.receive(fileId, turn))
        assertTrue(regranted)
        assertEquals(listOf("left", "taken"), turn.heard.take(2))
    }

    @Test
    fun `a had song whose copy moved plays from its new place on Get their copy, the new grant acknowledged, never asked again and again (council)`() = runTest(timeout = 30.seconds) {
        val bytes = Random(85).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        server.files.getValue(fileId).tokens += setOf("t-rook", "t-wren2")
        var now = 1_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val own = receiver.song(bytes, at = "Music/Rips/Paper Lantern.mp3")
        receiver.phone.library += own
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertTrue(files.incoming.value.getValue(fileId).had)

        now += 60_000
        // Moved to another folder: the same audio at another place.
        val moved = receiver.song(bytes, at = "Music/Kept/Paper Lantern.mp3")
        assertTrue(File(own.path).delete())
        receiver.phone.library.clear()
        receiver.phone.library += moved
        assertTrue(files.getCopy(juniper.id, card.songs.single()))
        files.received(juniper, Message.Share("m2", 3_000, card.copy(file = card.file!!.copy(token = "t-wren2"))))
        val entry = files.incoming.value.getValue(fileId)
        assertEquals(FileStage.SAVED, entry.stage)
        assertTrue(entry.had)
        assertEquals(moved.path, entry.saved)
        assertTrue("t-wren2" in server.files.getValue(fileId).acked)
        assertTrue(files.wants.value.isEmpty())
    }

    @Test
    fun `a song received, saved and deleted since is fetched again on Get their copy (council)`() = runTest(timeout = 30.seconds) {
        val bytes = Random(89).nextBytes(200_000)
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, bytes, backgroundScope)
        server.files.getValue(fileId).tokens += setOf("t-rook", "t-wren2")
        var now = 1_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStep.DONE, files.receive(fileId))
        val saved = files.incoming.value.getValue(fileId)
        assertEquals(FileStage.SAVED, saved.stage)
        assertFalse(saved.had)

        now += 60_000
        assertTrue(File(saved.saved!!).delete())
        assertTrue(files.getCopy(juniper.id, card.songs.single()))
        files.received(juniper, Message.Share("m2", 3_000, card.copy(file = card.file!!.copy(token = "t-wren2"))))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        assertEquals(FileStep.DONE, files.receive(fileId))
        val again = files.incoming.value.getValue(fileId)
        assertEquals(FileStage.SAVED, again.stage)
        assertTrue(File(again.saved!!).isFile)
    }

    @Test
    fun `the same song sent again keeps each friend's token, a new one only for a friend on 4_4 who asked for it once their card went (council, c5)`() = runTest(timeout = 30.seconds) {
        val lark = friend("f-lark", "Lark", level = Messages.LYRICS_LEVEL)
        val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(lark, kit))
        val files = sender.files(backgroundScope)
        val song = sender.song(Random(86).nextBytes(200_000))
        sender.phone.library += song
        assertEquals(SendAnswer.SENT, files.send(song, listOf(lark.id, kit.id)))
        val fileId = server.files.keys.single()
        assertEquals(FileStep.DONE, files.upload(fileId))
        fun last(friend: Friend) = sender.friends.cards.last { it.first == friend.id }.second.file!!
        val first = listOf(lark, kit).associate { it.id to last(it).token }
        val tokens = server.files.getValue(fileId).tokens.toSet()
        // Sent again once their cards went: their phones set it aside, so their own tokens, no new place on the server (c5).
        assertEquals(SendAnswer.SENT, files.send(song, listOf(lark.id, kit.id), note = "Once more"))
        assertEquals(first, listOf(lark, kit).associate { it.id to last(it).token })
        // Asked for by a phone on 4.3, which never gives back a token it does not use: its own too.
        files.received(lark, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern))
        assertEquals(3, sender.friends.cards.count { it.first == lark.id })
        assertEquals(first.getValue(lark.id), last(lark).token)
        assertEquals(tokens, server.files.getValue(fileId).tokens)
        // Asked for by a phone on 4.4, its token maybe acknowledged: a new one, which no other ack ends (council).
        files.received(kit, Message.CampSignal("w2", 1_000, null, CampSignalType.WANT, song = lantern))
        val asked = last(kit)
        assertEquals(fileId, asked.fileId)
        assertFalse(asked.token == first.getValue(kit.id))
        assertTrue(asked.token in server.files.getValue(fileId).tokens)
        assertEquals(1, server.calls.count { it == "create" })
    }

    @Test
    fun `a song sent from the library to a friend whose ask for it waits gives them a new token, as Send on their ask (Grok review)`() = runTest(timeout = 30.seconds) {
        val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(kit, robbet, rook))
        val files = sender.files(backgroundScope)
        val song = sender.song(Random(89).nextBytes(200_000))
        sender.phone.library += song
        assertEquals(SendAnswer.SENT, files.send(song, listOf(kit.id, robbet.id)))
        val fileId = server.files.keys.single()
        assertEquals(FileStep.DONE, files.upload(fileId))
        fun last(friend: Friend) = sender.friends.cards.last { it.first == friend.id }.second.file!!
        val first = listOf(kit, robbet).associate { it.id to last(it).token }
        // Their Get <name>'s copy waits on the Huddle page; the owner sends the song from the library instead.
        sender.phone.askFirst = true
        // Their card names it otherwise (a remaster): the card that answers it names it so, or their phone does not take it (Grok review).
        // Of two of their asks it matches, the newest is answered; the other waits.
        val remaster = lantern.copy(album = "Harbour Glass (2015 Remaster)")
        files.received(kit, Message.CampSignal("w0", 1_000, null, CampSignalType.WANT, song = lantern))
        files.received(kit, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = remaster))
        // One listed here below 4.2 asked too: its ask says it reads files (Opus).
        files.received(rook, Message.CampSignal("w2", 1_000, null, CampSignalType.WANT, song = lantern))
        assertEquals(listOf(kit.id, kit.id, rook.id), files.asks.value.map { it.friendId })
        assertEquals(SendAnswer.SENT, files.send(song, listOf(kit.id, robbet.id, rook.id), note = "Here"))
        assertEquals(remaster, sender.friends.cards.last { it.first == kit.id }.second.songs.single())
        assertEquals(fileId, last(rook).fileId)
        assertEquals(fileId, last(kit).fileId)
        assertFalse(last(kit).token == first.getValue(kit.id))
        assertTrue(last(kit).token in server.files.getValue(fileId).tokens)
        assertEquals(first.getValue(robbet.id), last(robbet).token)
        // Answered, the ask goes; their other one goes with the next send, and a send after keeps that new token (Grok review).
        assertEquals(listOf(kit.id to lantern), files.asks.value.map { it.friendId to it.song })
        assertEquals(SendAnswer.SENT, files.send(song, listOf(kit.id), note = "Again"))
        assertEquals(lantern, sender.friends.cards.last { it.first == kit.id }.second.songs.single())
        assertEquals(emptyList<ResendAsk>(), files.asks.value)
        val asked = last(kit).token
        assertEquals(SendAnswer.SENT, files.send(song, listOf(kit.id), note = "Once more"))
        assertEquals(asked, last(kit).token)
    }

    @Test
    fun `a friend's ask for a song no KJB plays, or one over 150 MB, is answered not here and not kept, whatever Song requests from friends says`() = runTest(timeout = 30.seconds) {
        for (askFirst in listOf(true, false)) for (ext in listOf("wma", "aif", "aiff", "M4B", "mp3")) {
            val sender = Side("sender-$askFirst-$ext", FakeFiles { 1_000L }, listOf(wren))
            sender.phone.library += sender.song(Random(92).nextBytes(100_000), at = "Paper Lantern.$ext").let { if (ext == "mp3") tooBig(it) else it }
            sender.phone.askFirst = askFirst
            val files = sender.files(backgroundScope)
            files.received(wren, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern))
            assertEquals("$ext, Ask me $askFirst", emptyList<ResendAsk>(), files.asks.value)
            assertEquals("$ext, Ask me $askFirst", listOf(wren.id to CampSignalType.NOT_HERE), sender.friends.posts.map { it.first to (it.third as Message.CampSignal).type })
            assertEquals("$ext, Ask me $askFirst", emptyList<String>(), sender.friends.cards.map { it.first })
        }
    }

    @Test
    fun `a friend's ask kept before the library could be read, for a song no KJB plays, or one over 150 MB, offers no Send and is never answered by its card alone`() = runTest(timeout = 30.seconds) {
        val kit = friend("f-kit", "Kit", level = Messages.CAMP_LEVEL)
        for (answer in listOf(SendAnswer.NOT_READ, SendAnswer.TOO_BIG)) {
            val sender = Side("sender-$answer", FakeFiles { 1_000L }, listOf(kit))
            val files = sender.files(backgroundScope)
            val song = if (answer == SendAnswer.TOO_BIG) tooBig(sender.song(Random(90).nextBytes(100_000))) else sender.song(Random(90).nextBytes(100_000), at = "Paper Lantern.wma")
            sender.phone.library += song
            sender.phone.unreadable = true
            val remaster = lantern.copy(album = "Harbour Glass (2015 Remaster)")
            files.received(kit, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = remaster))
            val ask = files.asks.value.single()
            assertEquals(kit.id to remaster, ask.friendId to ask.song)
            sender.phone.unreadable = false
            assertNull("no Send, nor a word that the song is gone", files.canSend(ask))
            assertEquals("the ask's own Send", false, files.sendAgain(ask))
            assertEquals("sent from the library", answer, files.send(song, listOf(kit.id)))
            assertEquals(emptyList<String>(), sender.friends.cards.map { it.first })
            assertEquals(listOf(ask), files.asks.value)
            val answered = ArrayList<Boolean>()
            files.reply(kit.id, remaster, send = true, done = answered::add).join()
            assertEquals("its notification's Send", listOf(false), answered)
        }
    }

    @Test
    fun `a friend's ask for a song over 150 MB in the library whose file is smaller by now sends nothing nobody was asked about`() = runTest(timeout = 30.seconds) {
        for (askFirst in listOf(true, false)) {
            val server = FakeFiles { 1_000L }
            val sender = Side("sender-$askFirst", server, listOf(wren))
            sender.phone.library += sender.song(Random(93).nextBytes(100_000)).copy(sizeBytes = Messages.FILE_MAX_BYTES + 1)
            sender.phone.askFirst = askFirst
            val files = sender.files(backgroundScope)
            files.received(wren, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern))
            assertEquals("Ask me $askFirst", emptyList<String>(), server.calls)
            assertEquals("Ask me $askFirst", emptyList<String>(), sender.friends.cards.map { it.first })
            assertEquals("Ask me $askFirst", emptyList<ResendAsk>(), files.asks.value)
            assertEquals("Ask me $askFirst", listOf(CampSignalType.NOT_HERE), sender.friends.posts.map { (it.third as Message.CampSignal).type })
        }
    }

    @Test
    fun `a friend's ask is for the copy that can go, though the kjb folder has one that can't, and a song of 150 MB can`() = runTest(timeout = 30.seconds) {
        for (askFirst in listOf(true, false)) {
            val server = FakeFiles { 1_000L }
            val sender = Side("sender-$askFirst", server, listOf(wren))
            sender.phone.library += sender.song(Random(94).nextBytes(100_000), at = "kjb/Paper Lantern.wma")
            sender.phone.library += sender.song(Random(95).nextBytes(100_000)).copy(sizeBytes = Messages.FILE_MAX_BYTES)
            sender.phone.askFirst = askFirst
            val files = sender.files(backgroundScope)
            files.received(wren, Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern))
            if (askFirst) {
                val ask = files.asks.value.single()
                assertEquals(emptyList<String>(), server.calls)
                assertEquals(true, files.canSend(ask))
                assertEquals(true, files.sendAgain(ask))
            }
            assertEquals("Ask me $askFirst", listOf("create"), server.calls)
            assertEquals("Ask me $askFirst", emptyList<ResendAsk>(), files.asks.value)
            assertEquals("Ask me $askFirst", 0, sender.friends.posts.size)
        }
    }

    @Test
    fun `a not here that doesn't reach the friend keeps their ask, and one that does takes an older ask for the song away`() = runTest(timeout = 30.seconds) {
        val moon = lantern.copy(title = "Copper Moon")
        // Another recording of the same title.
        val live = lantern.copy(album = "Live at the Harbour", durationMs = 260_000)
        val sentBefore = "F".padEnd(22, 'x')
        for (lost in listOf(PostAnswer.NO_ANSWER, PostAnswer.REFUSED)) {
            val sender = Side("sender-$lost", FakeFiles { 1_000L }, listOf(wren, juniper))
            sender.phone.library += sender.song(Random(96).nextBytes(100_000), at = "Paper Lantern.wma")
            sender.phone.askFirst = true
            val files = sender.files(backgroundScope)
            fun asks() = files.asks.value.map { Triple(it.friendId, it.song, it.fileId) }
            val want = Message.CampSignal("w1", 1_000, null, CampSignalType.WANT, song = lantern)
            sender.friends.answer = lost
            files.received(wren, want)
            files.received(juniper, want.copy(id = "w2"))
            files.received(wren, want.copy(id = "w3", song = moon))
            files.received(wren, want.copy(id = "w4", song = live))
            // Their ask for the song's file again is another ask.
            files.received(wren, Message.CampSignal("r1", 1_000, null, CampSignalType.RESEND, song = lantern, hash = "test:x", fileId = sentBefore))
            val others = listOf(Triple(juniper.id, lantern, null), Triple(wren.id, moon, null), Triple(wren.id, live, null), Triple(wren.id, lantern, sentBefore))
            assertEquals("$lost", listOf(Triple(wren.id, lantern, null)) + others, asks())
            sender.friends.answer = PostAnswer.POSTED
            files.received(wren, want.copy(id = "w5"))
            assertEquals("$lost, the others wait", others, asks())
            assertEquals("$lost", List(5) { CampSignalType.NOT_HERE }, sender.friends.posts.map { (it.third as Message.CampSignal).type })
        }
    }

    @Test
    fun `a Camp's NEED for a song no KJB plays sends no card, and is no send`() = runTest {
        val server = FakeFiles { 1_000L }
        val host = Side("host", server, listOf(wren))
        val song = host.song(Random(91).nextBytes(100_000), at = "Paper Lantern.aiff")
        host.phone.library += song
        assertFalse(host.files(backgroundScope).send(song.ref, listOf(wren.id), campId = "c".repeat(22)))
        assertEquals(emptyList<String>(), host.friends.cards.map { it.first })
        assertTrue(server.files.isEmpty())
    }

    @Test
    fun `a song sent again to 5 or 9 friends is granted to them all on its file, never uploaded again (c5)`() = runTest(timeout = 30.seconds) {
        for (count in listOf(5, 9)) {
            val group = (1..count).map { friend("f-$count-$it", "Friend $it", level = if (it % 2 == 0) Messages.LYRICS_LEVEL else Messages.CAMP_LEVEL) }
            val server = FakeFiles { 1_000L }
            val sender = Side("sender-$count", server, group)
            val files = sender.files(backgroundScope)
            val song = sender.song(Random(count).nextBytes(200_000))
            assertEquals(SendAnswer.SENT, files.send(song, group.map { it.id }))
            val fileId = server.files.keys.single()
            assertEquals(FileStep.DONE, files.upload(fileId))
            assertEquals(SendAnswer.SENT, files.send(song, group.map { it.id }, note = "Again"))
            assertEquals("$count friends", 1, server.calls.count { it == "create" })
            assertEquals("$count friends", count, server.files.getValue(fileId).tokens.size)
            for (friend in group) {
                val cards = sender.friends.cards.filter { it.first == friend.id }.map { it.second.file!! }
                assertEquals("${friend.id} ${friend.level}", 2, cards.size)
                assertEquals("${friend.id} ${friend.level}", 1, cards.map { it.fileId to it.token }.distinct().size)
            }
        }
    }

    @Test
    fun `a send that hears its file ended partway gives the friend granted a moment before one card, the new file's (Opus, Grok review)`() = runTest(timeout = 30.seconds) {
        // Its card waits for the upload, or would go at once as the file is up.
        for (uploaded in listOf(false, true)) {
            val server = FakeFiles { 1_000L }
            val sender = Side("sender-$uploaded", server, listOf(wren, juniper, robbet))
            val files = sender.files(backgroundScope)
            val song = sender.song(Random(88).nextBytes(200_000))
            assertEquals(SendAnswer.SENT, files.send(song, listOf(wren.id)))
            val old = server.files.keys.single()
            if (uploaded) assertEquals(FileStep.DONE, files.upload(old))
            // Juniper granted, then the file ended before Robbet's grant.
            server.grantsLeft = 1
            assertEquals(SendAnswer.SENT, files.send(song, listOf(juniper.id, robbet.id), note = "For you"))
            val new = server.files.keys.single { it != old }
            assertEquals(FileStep.DONE, files.upload(new))
            for (friend in listOf(juniper, robbet)) {
                val cards = sender.friends.cards.filter { it.first == friend.id }.map { it.second }
                assertEquals("${friend.id} uploaded $uploaded", listOf(new to "For you"), cards.map { it.file!!.fileId to it.note })
            }
        }
        // In the app a job that failed for good is an end too, so a download queued after it still runs (Grok review).
        assertTrue(File("src/main/java/app/lyrify/huddle/PhoneFiles.kt").readText().substringAfter("override suspend fun doWork()").substringBefore("override suspend fun getForegroundInfo").contains("FileStep.DONE, FileStep.FAILED -> Result.success()"))
    }

    @Test
    fun `a card for a file already here with another token is acknowledged and set aside, the same card again never (council)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(87).nextBytes(200_000), backgroundScope)
        server.files.getValue(fileId).tokens += "t-wren2"
        val receiver = Side("receiver", server, listOf(juniper))
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        // The same card twice: its token is still the one to fetch with.
        files.received(juniper, Message.Share("m1", 2_000, card))
        assertTrue(server.files.getValue(fileId).acked.isEmpty())
        // Sent again with a new token: not fetched twice, and that token goes, so the server can let the file go.
        files.received(juniper, Message.Share("m2", 3_000, card.copy(file = card.file!!.copy(token = "t-wren2"))))
        assertEquals(setOf("t-wren2"), server.files.getValue(fileId).acked)
        assertEquals(card.file!!.token, files.incoming.value.getValue(fileId).file.token)
        assertEquals(FileStep.DONE, files.receive(fileId))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(fileId).stage)
    }

    @Test
    fun `a send that finds the file ended while a waiting card cannot go keeps it for the upload, and the next send is granted the new file (Grok review)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren, juniper, robbet))
        val files = sender.files(backgroundScope)
        val song = sender.song(Random(91).nextBytes(200_000))
        assertEquals(SendAnswer.SENT, files.send(song, listOf(wren.id), note = "Kept for its upload"))
        server.grantsLeft = 0
        sender.friends.delivers = false
        assertEquals(SendAnswer.SENT, files.send(song, listOf(juniper.id)))
        sender.friends.delivers = true
        server.grantsLeft = Int.MAX_VALUE
        assertEquals(SendAnswer.SENT, files.send(song, listOf(robbet.id)))
        assertEquals(2, server.calls.count { it == "create" })
    }

    @Test
    fun `a send that hears Gone while the upload hands the same waiting card on sends that card once (Grok review)`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(30_000) {
                val server = FakeFiles { 1_000L }
                val sender = Side("sender", server, listOf(wren, juniper))
                val files = sender.files(scope)
                val song = sender.song(Random(92).nextBytes(200_000))
                assertEquals(SendAnswer.SENT, files.send(song, listOf(wren.id), note = "Just once"))
                val ended = server.files.keys.single()
                server.expire()
                // A send of the same song while the upload hands Wren's card on.
                var racing: Deferred<SendAnswer>? = null
                sender.friends.onSend = {
                    val send = racing ?: scope.async { files.send(song, listOf(juniper.id)) }.also { racing = it }
                    runBlocking { withTimeoutOrNull(1_000) { send.join() } }
                }
                assertEquals(FileStep.FAILED, files.upload(ended))
                assertEquals(SendAnswer.SENT, racing!!.await())
                sender.friends.onSend = {}
                assertEquals(listOf("Just once"), sender.friends.cards.filter { it.first == wren.id }.map { it.second.note })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a row taken again for a newer ask gives back the token it held, so the server can let the file go (Grok review)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val (fileId, card) = sent(server, Random(93).nextBytes(90_000), backgroundScope)
        server.files.getValue(fileId).tokens += "t-wren2"
        var now = 1_000L
        val receiver = Side("receiver", server, listOf(juniper), clock = { now })
        val files = receiver.files(backgroundScope)
        files.received(juniper, Message.Share("m1", 1_000, card))
        receiver.phone.room = false
        assertEquals(FileStep.FAILED, files.receive(fileId))
        assertEquals(FileStage.NO_ROOM, files.incoming.value.getValue(fileId).stage)

        now = 2_000
        assertTrue(files.getCopy(juniper.id, card.songs.single()))
        files.received(juniper, Message.Share("m2", 2_000, card.copy(file = card.file!!.copy(token = "t-wren2"))))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(fileId).stage)
        assertEquals("t-wren2", files.incoming.value.getValue(fileId).file.token)
        assertEquals(setOf(card.file!!.token), server.files.getValue(fileId).acked)
    }

    @Test
    fun `a send that finds the file ended hands on the cards still waiting with their notes before it forgets the file (council)`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val sender = Side("sender", server, listOf(wren, juniper))
        val files = sender.files(backgroundScope)
        val song = sender.song(Random(88).nextBytes(200_000))
        assertEquals(SendAnswer.SENT, files.send(song, listOf(wren.id), note = "This one too"))
        assertTrue(sender.friends.cards.isEmpty())
        val ended = server.files.keys.single()
        // The server ends it before its upload: the next send hears Gone.
        server.grantsLeft = 0
        assertEquals(SendAnswer.SENT, files.send(song, listOf(juniper.id)))
        val handed = sender.friends.cards.filter { it.first == wren.id }
        assertEquals(listOf("This one too"), handed.map { it.second.note })
        assertEquals(ended, handed.single().second.file!!.fileId)
    }

    @Test
    fun `a card whose file comes on request is answered for that file alone, have it, need it at once, or as Get it or No thanks is tapped`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val receiver = Side("receiver", server, listOf(juniper))
        val own = Random(65).nextBytes(200_000)
        receiver.phone.library += receiver.song(own, at = "Music/Rips/Track 07.mp3").copy(title = "Track 07", artist = null, album = null)
        val files = receiver.files(backgroundScope)
        fun Card.onRequest() = copy(file = file!!.copy(onRequest = true))
        fun answers() = receiver.friends.posts.map { (to, wake, message) -> Triple(to, wake, (message as Message.CampSignal).type to message.fileId) }

        // A card of before (no "r"): nothing to answer.
        val (old, oldCard) = sent(server, Random(70).nextBytes(120_000), backgroundScope)
        files.received(juniper, Message.Share("m0", 1_500, oldCard))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(old).stage)
        assertTrue(receiver.friends.posts.isEmpty())

        // Have it, the same audio under other tags: their card on this phone's own copy, no download, their phone told.
        val (had, card) = sent(server, own, backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card.onRequest()))
        assertEquals(FileStage.SAVED, files.incoming.value.getValue(had).stage)
        assertTrue(files.incoming.value.getValue(had).had)
        assertEquals(listOf(old to false), receiver.phone.receives)
        assertEquals(listOf(Triple(juniper.id, true, CampSignalType.HAVE to had)), answers())

        // None here: need it at once, and theirs comes as today.
        val (needed, other) = sent(server, Random(66).nextBytes(150_000), backgroundScope)
        files.received(juniper, Message.Share("m2", 3_000, other.onRequest()))
        assertEquals(FileStage.WAITING, files.incoming.value.getValue(needed).stage)
        assertEquals(needed to false, receiver.phone.receives.last())
        assertEquals(Triple(juniper.id, true, CampSignalType.WANT to needed), answers().last())
        assertEquals(other.songs.single(), (receiver.friends.posts.last().third as Message.CampSignal).song)

        // Another version here: asked first, nothing told; Get it is need it, No thanks is have it (their own copy plays).
        receiver.phone.library += receiver.song(Random(67).nextBytes(180_000), at = "Music/Rips/Paper Lantern.mp3")
        val (wanted, theirs) = sent(server, Random(68).nextBytes(190_000), backgroundScope)
        files.received(juniper, Message.Share("m3", 4_000, theirs.onRequest()))
        assertEquals(FileStage.OTHER_COPY, files.incoming.value.getValue(wanted).stage)
        assertEquals(2, receiver.friends.posts.size)
        files.download(wanted)
        assertEquals(Triple(juniper.id, true, CampSignalType.WANT to wanted), answers().last())
        val (declined, rather) = sent(server, Random(69).nextBytes(170_000), backgroundScope)
        files.received(juniper, Message.Share("m4", 5_000, rather.onRequest()))
        assertTrue(files.decline(declined))
        assertEquals(Triple(juniper.id, true, CampSignalType.HAVE to declined), answers().last())
        assertEquals(4, receiver.friends.posts.size)
    }

    @Test
    fun `an answer to a card on request names that file alone, to that friend, never another song, path or hash of this phone`() = runTest(timeout = 30.seconds) {
        val server = FakeFiles { 1_000L }
        val receiver = Side("receiver", server, listOf(juniper, robbet))
        val own = Random(71).nextBytes(200_000)
        val rip = receiver.song(own, at = "Music/Rips/Track 07.mp3").copy(title = "Track 07", artist = "Wren Hollow", album = "Night Ferry")
        val others = listOf(receiver.song(Random(72).nextBytes(90_000), at = "Music/Other/Ember Gate.mp3").copy(title = "Ember Gate", artist = "Rook Vale", album = "Cinder"))
        receiver.phone.library += listOf(rip) + others
        val files = receiver.files(backgroundScope)
        val (had, card) = sent(server, own, backgroundScope)
        val (needed, other) = sent(server, Random(73).nextBytes(150_000), backgroundScope)
        files.received(juniper, Message.Share("m1", 2_000, card.copy(file = card.file!!.copy(onRequest = true))))
        files.received(juniper, Message.Share("m2", 3_000, other.copy(file = other.file!!.copy(onRequest = true))))

        assertEquals(listOf(juniper.id, juniper.id), receiver.friends.posts.map { it.first })
        val (have, need) = receiver.friends.posts.map { (_, _, message) ->
            val box = Messages.encode(message)
            val text = box.decodeToString(0, box.indexOf(0x80.toByte()))
            for (secret in listOf(rip.path, rip.title, rip.artist!!, rip.album!!, receiver.phone.hashOf(own), card.file!!.hash, other.file!!.hash) + others.flatMap { listOf(it.path, it.title, it.artist!!, it.album!!) }) {
                assertFalse("$secret in $text", text.contains(secret))
            }
            Json.parseToJsonElement(text).jsonObject.getValue("q").jsonObject
        }
        assertEquals(mapOf("y" to JsonPrimitive("have"), "g" to JsonPrimitive(had)), have)
        assertEquals(setOf("y", "s", "g"), need.keys)
        assertEquals(JsonPrimitive(needed), need["g"])
        assertEquals(other.songs.single(), (receiver.friends.posts.last().third as Message.CampSignal).song)
    }

    private suspend fun sent(server: FakeFiles, bytes: ByteArray, scope: CoroutineScope, phone: FakePhone = FakePhone()): Pair<String, Card> {
        val sender = Side("sender-${server.files.size}", server, listOf(wren), phone)
        val files = sender.files(scope)
        assertEquals(SendAnswer.SENT, files.send(sender.song(bytes), listOf(wren.id)))
        val fileId = server.files.keys.last()
        assertEquals(FileStep.DONE, files.upload(fileId))
        return fileId to sender.friends.cards.last().second
    }

    /** [file]'s parts from [from] on not uploaded yet, till what this gives back is called. */
    private fun notUploaded(file: SongFile, server: FakeFiles, from: Int = 0): () -> Unit {
        val parts = synchronized(server) {
            server.files.getValue(file.fileId).complete = false
            server.objects.filterKeys { it.startsWith("f/${file.fileId}/") && it.takeLast(4).toInt() >= from }.also { server.objects.keys.removeAll(it.keys) }
        }
        return {
            synchronized(server) {
                server.objects += parts
                server.files.getValue(file.fileId).complete = true
            }
        }
    }

    /** A job's place as a run gives it back and takes it again: [comes] is how long the next takes to come. */
    private class FakeTurn(private val comes: suspend () -> Unit = {}) : FileTurn {
        @Volatile var held = true
        val heard = CopyOnWriteArrayList<String>()

        /** Parts begun and under way ([part]). */
        @Volatile var begun = 0
            private set
        @Volatile var parts = 0
            private set

        override fun leave() {
            if (held) heard += "left"
            held = false
        }

        override suspend fun take() {
            if (held) return
            comes()
            held = true
            heard += "taken"
        }

        override suspend fun <T> part(work: suspend () -> T): T {
            synchronized(this) {
                begun++
                parts++
            }
            try {
                return work()
            } finally {
                synchronized(this) { parts-- }
            }
        }
    }

    /** One phone: its folders, friends and phone parts, the same after KJB starts again ([files] makes a new SongFiles). */
    private inner class Side(
        name: String,
        private val server: FakeFiles,
        friends: List<Friend>,
        val phone: FakePhone = FakePhone(),
        private val clock: () -> Long = { 1_000L },
    ) {
        val root: File = File(folder.root, name).apply { mkdirs() }
        val dir = File(root, "received")
        val friends = FakeFriends(friends, clock)

        fun files(scope: CoroutineScope, windowRecords: Int = 64, io: CoroutineDispatcher = Dispatchers.IO, askMs: Long = 60_000, lookMs: Long = 2_000, waitMs: Long = 2_000, log: (String) -> Unit = {}, onDisk: (File) -> Boolean = File::isFile) = SongFiles(
            this.friends.apply { started() },
            server,
            server,
            phone.also { it.savedIn = File(root, "saved") }.also { it.onDisk = onDisk },
            dir.toOkioPath(),
            File(root, "huddle-files.json").toOkioPath(),
            host,
            listOf(host),
            clock,
            SecureRandom(),
            scope,
            retryMs = listOf(1, 1, 1),
            waitMs = waitMs,
            windowRecords = windowRecords,
            io = io,
            askMs = askMs,
            lookMs = lookMs,
            log = log,
        )

        private var running = Job()

        /** [files] as a phone has them, one KJB at a time: the one before is over first, as its own jobs would write the same book beside this one. */
        suspend fun anew(scope: CoroutineScope): SongFiles {
            running.cancelAndJoin()
            running = Job(scope.coroutineContext.job)
            return files(CoroutineScope(scope.coroutineContext + running))
        }

        /** A full disk for the book ([on]): its next copy cannot be written beside it. */
        fun full(on: Boolean) {
            val aside = File(root, "huddle-files.json.new")
            if (on) File(aside.apply { mkdirs() }, "full").writeText("x") else aside.deleteRecursively()
        }

        /** [bytes] as the song Paper Lantern at [at] below this phone's folder. */
        fun song(bytes: ByteArray, at: String = "Paper Lantern.mp3"): Song {
            val file = File(root, at).apply { parentFile?.mkdirs() }.apply { writeBytes(bytes) }
            return Song(SongRef(file.path, 7), "Paper Lantern", "Kit Calloway", "Harbour Glass", null, 201_000, 1, null, null, null, "Music/HG/", null, null, bytes.size.toLong(), "audio/mpeg")
        }
    }

    /** [song] with its file, sparse, a byte over what a friend's KJB takes. */
    private fun tooBig(song: Song): Song = song.copy(sizeBytes = Messages.FILE_MAX_BYTES + 1).also { big -> RandomAccessFile(big.path, "rw").use { it.setLength(big.sizeBytes) } }

    /** This phone as an iPhone: what [FolderSource] plays, and whole files alone. */
    private fun Side.iphone(): Side = apply {
        phone.playable = { FolderSource.plays(it) }
        phone.playsArriving = false
    }

    /** The tokens this side's book owes acks for (c5): none while the book was never written. */
    private fun Side.owed(): List<String> = File(root, "huddle-files.json").takeIf { it.isFile }?.let { book -> Json.parseToJsonElement(book.readText()).jsonObject["owed"]?.jsonArray?.map { it.jsonObject.getValue("token").jsonPrimitive.content } }.orEmpty()

    private class FakeFriends(private val list: List<Friend>, clock: () -> Long) : FileFriends {
        /** The server's clock, this phone's unless a test sets one; [answered] false: no answer said it since KJB started. */
        var serverMs: () -> Long = clock
        var answered = true

        private var made = lazy { ServerTime { 0 } }
        override val time get() = made.value

        /** KJB starts anew: the server's clock is known from an answer on. Asked for only once [time] is, never before the start. */
        fun started() {
            made = lazy { ServerTime { serverMs() * 1_000_000 }.apply { if (answered) heard(serverMs()) } }
        }

        val cards = CopyOnWriteArrayList<Pair<String, Card>>()

        /** The synced lyrics beside each card in [cards], by friend (4.3). */
        val lyrics = CopyOnWriteArrayList<Pair<String, CardLyrics?>>()
        val posts = CopyOnWriteArrayList<Triple<String, Boolean, Message>>()
        var answer = PostAnswer.POSTED

        override suspend fun friends(): List<Friend> = list

        /** False: no card goes, as when the outbox could not be written (c5). */
        var delivers = true

        /** Heard as each card is handed over, before it goes or not; how long each then takes to go. */
        var onSend: () -> Unit = {}
        var sendMs = 0L

        override suspend fun send(friendId: String, card: Card, lyrics: CardLyrics?): Boolean {
            onSend()
            delay(sendMs)
            if (!delivers) return false
            cards += friendId to card
            this.lyrics += friendId to lyrics
            return true
        }

        override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer {
            posts += Triple(friendId, wake, make("p${posts.size}", 1_000))
            return answer
        }
    }

    private class FakePhone : FilePhone {
        var savedIn: File? = null

        /** The phone's own hash and save in place of these ([savingPhone]). */
        var real: FilePhone? = null

        /** Whether a file is there ([isFile]): a look held, or its file gone under it (c5). */
        @Volatile var onDisk: (File) -> Boolean = File::isFile
        var wrongHash = false
        var hashFails = false
        @Volatile var hashes = 0
        @Volatile var saveFails = false
        var room = true
        override var playsArriving = true

        /** The endings it plays: all, as Android, or an iPhone's ([iphone]). */
        var playable: (String) -> Boolean = { true }

        override fun plays(ending: String): Boolean = playable(ending)

        /** All files access ([canSave]): without it no save goes. */
        var access = true

        /** Heard after each [canSave] has read [access]: access taken back right after a check. */
        var onCanSave: () -> Unit = {}
        var free = Long.MAX_VALUE
        var wifiOnly = false
        var askFirst = false
        var receivedSongs = ReceivedSongs.ALWAYS_KEEP
        var unreadable = false
        val library = ArrayList<Song>()
        val saves = CopyOnWriteArrayList<String>()

        /** Each song whose audio was hashed to be compared with a friend's ([sameAudio], u6). */
        val hashed = CopyOnWriteArrayList<String>()
        val uploads = CopyOnWriteArrayList<String>()

        /** Each upload a Camp asked for by the Camp's places ([FilePhone.sendFirst]). */
        val firsts = CopyOnWriteArrayList<String>()
        val receives = CopyOnWriteArrayList<Pair<String, Boolean>>()

        /** Each job queued after the one running for its file ([FilePhone.receiveLater]'s follow). */
        val follows = CopyOnWriteArrayList<String>()

        /** This phone's `.lrc` for each song sent ([lyricsOf]), and the songs whose was asked for. */
        var ownLyrics: CardLyrics? = null
        val lyricsAsked = CopyOnWriteArrayList<String>()

        /** Each received song handed to the lyrics pipeline: where it was saved, as what, with the lyrics that came with it. */
        val pipeline = java.util.Collections.synchronizedList(ArrayList<Triple<String, CardSong, CardLyrics?>>())

        /** Heard as each song is saved, its path written down: a full disk, or KJB stopped there (u6). */
        var afterSave: () -> Unit = {}

        /** Heard in each save with its name taken: one that takes its time. */
        var onSave: suspend () -> Unit = {}

        /** Heard in each save with its name taken, the song not moved there yet, then with it moved: KJB stopped there (c5). */
        var beforeMove: () -> Unit = {}
        var afterMove: () -> Unit = {}

        /** Heard as each look at the library starts: a card sent again meanwhile (c5). */
        @Volatile var beforeSongs: () -> Unit = {}

        /** Heard as each look for the same audio starts, the library read: a card's change held right before it writes (c5). */
        @Volatile var beforeSame: () -> Unit = {}

        /** Heard as each song goes to the pipeline: what the book says of it then. */
        var onLyrics: () -> Unit = {}

        /** The thread each download's job was queued on: WorkManager's look-up waits for its database. */
        val queuedOn = CopyOnWriteArrayList<Thread>()

        fun hashOf(bytes: ByteArray): String = "test:" + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /** [bytes]' audio: a made-up tag block ("TAG|...|") before it left out, as KJB's hash leaves out tags. */
        private fun audioOf(bytes: ByteArray): ByteArray = if (bytes.size > 4 && String(bytes, 0, 4) == "TAG|") bytes.copyOfRange((4 until bytes.size).first { bytes[it] == '|'.code.toByte() } + 1, bytes.size) else bytes

        override suspend fun hash(path: String, size: Long): String? = if (real != null) real!!.hash(path, size) else if (hashFails.also { hashes++ }) null else if (wrongHash) "test:other" else File(path).takeIf { it.length() == size }?.readBytes()?.let { hashOf(audioOf(it)) }

        override suspend fun save(part: Path, song: CardSong, ext: String, at: String?, chosen: suspend (String) -> Boolean, moved: suspend (String) -> Boolean): String? {
            if (saveFails || !access) return null
            real?.let { return it.save(part, song, ext, at, chosen, moved) }
            val folder = savedIn!!.apply { mkdirs() }
            // As PhoneFiles does: a path written down holding no song taken again, else the first free name, taken by creating it.
            val to = at?.let(::File)?.takeIf { it.parentFile == folder && it.length() == 0L } ?: DownloadFolders.free(folder, "${song.artist} - ${song.title}.$ext")
            if (!chosen(to.path)) return null
            to.createNewFile()
            onSave()
            beforeMove()
            part.toFile().copyTo(to, overwrite = true)
            afterMove()
            if (!moved(to.path)) return null.also { to.delete() }
            saves += to.path
            scan(to.path)
            afterSave()
            return to.path
        }

        override fun stored(path: String): StoredSong? = StoredFile(File(path))

        override fun isFile(path: String): Boolean = onDisk(File(path))

        override fun arrival(part: String, size: Long, keep: Boolean, waitMs: Long, window: Int, whole: Boolean): SongArrival = Arrival(File(part), size, keep, waitMs, window, whole)

        override fun room(size: Long): Boolean = room && size <= free

        override fun canSave(): Boolean = access.also { onCanSave() }

        override fun receiveLater(fileId: String, wifiOnly: Boolean, follow: Boolean) {
            receives += fileId to wifiOnly
            if (follow) follows += fileId
            queuedOn += Thread.currentThread()
        }

        override fun sendLater(fileId: String) {
            uploads += fileId
        }

        override fun sendFirst(fileId: String) {
            firsts += fileId
        }

        override suspend fun wifiOnly(): Boolean = wifiOnly

        override suspend fun askFirst(): Boolean = askFirst

        override suspend fun receivedSongs(): ReceivedSongs = receivedSongs

        private val books = MutableStateFlow<QueueBook?>(QueueBook())
        private val lists = MutableStateFlow<PlaylistsState?>(PlaylistsState())

        /** The player's queues ([FilePhone.queues]). */
        var queues: QueueBook? by books::value

        override fun queues(): Flow<QueueBook?> = books.onStart { beforeQueues() }

        /** Heard as the queues are read, before the playlists are: what changes while songs whose days are over are looked at. */
        var beforeQueues: suspend () -> Unit = {}

        /** The playlists and Favourites ([FilePhone.playlists]). */
        var playlists: PlaylistsState? by lists::value

        /** The app's own store of the lists in place of [playlists]. */
        var store: PlaylistsRepository? = null

        override fun playlists(): Flow<PlaylistsState?> = store?.state?.map { it.takeIf(PlaylistsState::readable) } ?: flow {
            val job = currentCoroutineContext().job
            listing += job
            try {
                lists.collect {
                    emit(it)
                    listsGiven(it)
                }
            } finally {
                listing -= job
                listsLeft()
            }
        }

        /** Heard as a job is done reading [playlists]: what changes in them right after. */
        var listsLeft: () -> Unit = {}

        /** Heard as a job that follows [playlists] has been given one and goes on for the next: where a slow one is held. */
        var listsGiven: suspend (PlaylistsState?) -> Unit = {}

        /** The jobs reading [playlists] now. */
        val listing: MutableSet<Job> = ConcurrentHashMap.newKeySet()

        /** How often a change of [playlists] was asked for ([updatePlaylists]), one that changes nothing too. */
        var listWrites = 0

        override suspend fun updatePlaylists(change: (PlaylistsState) -> PlaylistsState): Boolean {
            listWrites++
            if (listsRefused) return false
            val heard = { lists: PlaylistsState -> change(lists).also { inTurn() } }
            store?.let { return it.update(heard) }
            return (lists.value?.let { lists.compareAndSet(it, heard(it)) } == true).also { listsChanged() }
        }

        /** The lists' store cannot be written, only read: no change of them is made. */
        var listsRefused = false

        /** Heard as a change of the lists is made, its turn not over yet. */
        var inTurn: () -> Unit = {}

        /** Heard as [updatePlaylists] is done. */
        var listsChanged: () -> Unit = {}

        /** Each song a library scan was asked for ([FilePhone.scan]). */
        val scans = ArrayList<String>()

        override suspend fun scan(path: String) {
            scans += path
        }

        override suspend fun letGo(path: String) {
            File(path).takeIf { it.isFile && it.length() == 0L }?.delete()
        }

        override suspend fun songs(): List<Song>? = beforeSongs().let { library.takeUnless { unreadable } }

        override suspend fun sameAudio(paths: List<String>, hash: String): String? {
            beforeSame()
            return paths.firstOrNull { path ->
                hashed += path
                // A file gone while it is read is no match, as the phone's hasher answers (a test's folder deleted under a late look).
                File(path).takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }?.let { hashOf(audioOf(it)) } == hash
            }
        }

        override suspend fun song(ref: SongRef): Song? = library.firstOrNull { it.ref == ref }

        override suspend fun lyricsOf(path: String, durationMs: Long): CardLyrics? {
            lyricsAsked += path
            return ownLyrics
        }

        override suspend fun lyrics(path: String, song: CardSong, lyrics: CardLyrics?) {
            onLyrics()
            // Writing the .lrc suspends as PhoneFiles' does: a cancel lands here.
            currentCoroutineContext().ensureActive()
            pipeline += Triple(path, song, lyrics)
        }
    }

    /**
     * Huddle's server's song files and its bucket, as huddle-server/API.md has them: links name `f/<file>/<nnnn>`, a PUT
     * stores a part, a GET reads a range of one (404 until it is there), `done` lists the parts missing with new links,
     * an ack by every recipient ends the file. [getsLeft], [putsLeft], [downloadsLeft] and [acksLeft] answer nothing past
     * them (no network); past [grantsLeft] the file ended in between; [tamper] changes what a GET reads. One call at a time,
     * as songs fetched together call it from several threads at once (fx7: two GETs adding to [gets] together threw).
     */
    private class FakeFiles(private val clock: () -> Long) : FileServer, Bucket {
        class Stored(val owner: String, val size: Long, val parts: Int, val expiresAt: Long, val tokens: MutableSet<String>, val acked: MutableSet<String> = HashSet(), var complete: Boolean = false)

        class Get(val part: Int, val from: Long, val to: Long)

        val files = LinkedHashMap<String, Stored>()
        val objects = HashMap<String, ByteArray>()
        val calls = CopyOnWriteArrayList<String>()
        val puts = CopyOnWriteArrayList<Int>()
        val gets = CopyOnWriteArrayList<Get>()
        var getsLeft = Int.MAX_VALUE
        var putsLeft = Int.MAX_VALUE

        /** How many PUTs from here on answer with an error. */
        var putErrors = 0
        var downloadsLeft = Int.MAX_VALUE
        @Volatile var acksLeft = Int.MAX_VALUE
        var deletesLeft = Int.MAX_VALUE

        /** Download answers given whole; the ones after come one link short (c5). */
        var wholeLinks = Int.MAX_VALUE
        var grantsLeft = Int.MAX_VALUE

        /** False: no grant is answered, a made file still is. */
        var grants = true
        var tamper: (String, ByteArray) -> ByteArray = { _, part -> part }
        var afterPut: () -> Unit = {}
        var beforeCreate: suspend () -> Unit = {}

        /** How long a made file's answer takes back to the phone. */
        var answerMs = 0L
        @Volatile var beforeAck: suspend (token: String) -> Unit = {}

        /** Heard once the server put an ack down: its answer is the one the phone hears (false: lost on the way), a throw stops KJB there. */
        @Volatile var afterAck: suspend (token: String) -> Boolean = { true }

        /** True: that ack never reaches the server, and the phone hears no answer (c5). */
        @Volatile var lose: (token: String) -> Boolean = { false }

        /** Each token whose ack the server put down, in order: still here once its file went. */
        val ackTokens = CopyOnWriteArrayList<String>()
        var beforeDelete: suspend () -> Unit = {}

        /** Heard before each range's GET, with the GETs so far in [gets]. */
        var beforeGet: () -> Unit = {}

        /** Heard before each range's GET outside the server's lock, with its file: one held back while the other calls go on. */
        var holdGet: suspend (fileId: String) -> Unit = {}

        fun expire() {
            synchronized(this) {
                files.keys.toList().forEach { file -> objects.keys.removeAll { it.startsWith("f/$file/") } }
                files.clear()
            }
        }

        private fun links(file: String, parts: List<Int>, how: String) = parts.map { "https://songs-1a2b.storage.test/f/$file/${"%04d".format(it)}?X-Amz-$how" }

        override suspend fun createFile(owner: String, size: Long, recipients: List<FileRecipient>): FileMade {
            beforeCreate()
            val answer = synchronized(this) {
                calls += "create"
                // Random on the real server: never the same id twice, here across servers too.
                val file = "F${made.getAndIncrement()}".padEnd(22, 'x')
                val parts = ((size + Messages.FILE_PART_BYTES - 1) / Messages.FILE_PART_BYTES).toInt()
                files[file] = Stored(owner, size, parts, clock() + 3 * DAY_MS, recipients.mapTo(HashSet()) { it.token })
                FileMade.Made(file, parts, clock() + 3 * DAY_MS, links(file, (0 until parts).toList(), "put"))
            }
            delay(answerMs)
            return answer
        }

        override suspend fun grantFile(owner: String, file: String, recipient: FileRecipient): FileGrant {
            synchronized(this) {
                calls += "grant"
                if (!grants) return FileGrant.NO_ANSWER
                if (grantsLeft-- <= 0) expireOne(file)
                val stored = files[file]?.takeIf { it.owner == owner } ?: return FileGrant.GONE
                // 9 at most, acknowledged ones too (huddle-server limits.ts); a token it has is a retry.
                if (recipient.token !in stored.tokens && stored.tokens.size >= 9) return FileGrant.FULL
                stored.tokens += recipient.token
                return FileGrant.GRANTED
            }
        }

        override suspend fun doneFile(owner: String, file: String): FileDone {
            synchronized(this) {
                calls += "done"
                val stored = files[file]?.takeIf { it.owner == owner } ?: return FileDone.Gone
                val missing = (0 until stored.parts).filter { "f/$file/${"%04d".format(it)}" !in objects }
                if (missing.isNotEmpty()) return FileDone.Missing(missing, links(file, missing, "put"))
                stored.complete = true
                return FileDone.Complete
            }
        }

        override suspend fun downloadFile(file: String, token: String): FileLinks {
            synchronized(this) {
                calls += "download"
                if (downloadsLeft-- <= 0) return FileLinks.NoAnswer
                val stored = files[file]?.takeIf { token in it.tokens && clock() < it.expiresAt } ?: return FileLinks.Gone
                return FileLinks.Ready(stored.size, stored.parts, stored.expiresAt, stored.complete, links(file, (0 until stored.parts).toList(), "get").let { if (wholeLinks-- <= 0) it.dropLast(1) else it })
            }
        }

        override suspend fun ackFile(file: String, token: String): Boolean {
            beforeAck(token)
            synchronized(this) {
                calls += "ack $file"
                if (acksLeft-- <= 0 || lose(token)) return false
                files[file]?.let { stored ->
                    if (token in stored.tokens && stored.acked.add(token)) ackTokens += token
                    if (stored.acked == stored.tokens) expireOne(file)
                }
            }
            return afterAck(token)
        }

        override suspend fun deleteFile(owner: String, file: String): Boolean {
            beforeDelete()
            synchronized(this) {
                calls += "delete"
                if (deletesLeft-- <= 0) return false
                if (files[file]?.owner == owner) expireOne(file)
                return true
            }
        }

        private fun expireOne(file: String) {
            files.remove(file)
            objects.keys.removeAll { it.startsWith("f/$file/") }
        }

        private fun name(url: String) = url.substringAfter(".storage.test/").substringBefore('?')

        override suspend fun put(url: String, body: ByteArray): Int? {
            synchronized(this) {
                if (putsLeft-- <= 0) return null
                if (putErrors-- > 0) return 500
                objects[name(url)] = body
                puts += name(url).takeLast(4).toInt()
                afterPut()
                return 200
            }
        }

        override suspend fun get(url: String, from: Long, to: Long): Got? {
            holdGet(name(url).substringAfter("f/").substringBefore('/'))
            synchronized(this) {
                if (getsLeft-- <= 0) return null
                beforeGet()
                val name = name(url)
                gets += Get(name.takeLast(4).toInt(), from, to)
                val part = tamper(name, objects[name] ?: return Got(404, ByteArray(0)))
                if (from >= part.size) return Got(416, ByteArray(0))
                return Got(206, part.copyOfRange(from.toInt(), minOf(part.size.toLong(), to + 1).toInt()))
            }
        }
    }

    /** Wren's and Juniper's KJB on one Huddle server, friends: what Juniper sends reaches the parts Wren's Huddle has plugged. */
    private suspend fun TestScope.huddles(logs: MutableList<JdbcHuddleLog>): Pair<Huddle, Huddle> {
        val hub = FakeServer().also { it.clock = { HUDDLE_NOW + testScheduler.currentTime } }
        val (wren, juniper) = listOf("Wren", "Juniper").map { name ->
            Huddle(MemoryHuddle(HuddleState(name = name)), hub, host, listOf(host), { HUDDLE_NOW + testScheduler.currentTime }, SecureRandom(), backgroundScope, JdbcHuddleLog().also(logs::add), photos = tempPhotos(), opens = { it.picture != null })
        }
        val link = (wren.invite(null) as Invited.Link).text
        assertTrue(juniper.accept(checkNotNull(juniper.parse(link))) is Accepted.Joined)
        assertTrue(wren.sync())
        return wren to juniper
    }

    /**
     * Juniper's phone hosting a Camp that Wren's joins ([phones], as [huddles] gives them), each its own Huddle, Camp and song
     * files, the song on Juniper's alone. The Camps' time goes on by [till]'s looks, a step at each, never by the time they take.
     */
    private inner class TwoCamps(name: String, private val scope: TestScope, phones: Pair<Huddle, Huddle>, now: () -> Long = { 1_000L }, private val keeps: Boolean = true, private val rules: CampSettings = CampSettings()) {
        val wrenPhone = phones.first
        val juniperPhone = phones.second
        val wrenThere = runBlocking { juniperPhone.state.first().friends.single() }
        val server = FakeFiles { 1_000L }
        val host = Side("host-$name", server, listOf(wrenThere), clock = now)
        val member = Side("member-$name", server, listOf(juniper), clock = now)
        val song = host.song(Random(142).nextBytes(200_000)).copy(durationMs = DAY_MS).also { host.phone.library += it }
        val hash = runBlocking { checkNotNull(host.phone.hash(song.path, song.sizeBytes)) }
        val hostFiles = host.files(scope.backgroundScope).also(juniperPhone::plug)
        val files = member.files(scope.backgroundScope).also(wrenPhone::plug)
        private val clock = TestCoroutineScheduler()
        private val live = CoroutineScope(SupervisorJob() + StandardTestDispatcher(clock))

        /** How often Wren's Camp asked whether its songs are kept: at each look, before it marks, for a song its library lacks. */
        private val looks = AtomicInteger()

        /** Five looks of Wren's Camp over. */
        suspend fun looked() {
            val from = looks.get()
            till("five looks", stepMs = 250) { looks.get() > from + 5 }
        }

        /** Whether the players' library answers a Camp's look; till then each look is no answer. */
        var libraryRead = true

        /** What comes back from the disk's threads goes on at once, also while no look is made. */
        private val runs = CoroutineScope(Dispatchers.Default).launch {
            while (true) {
                clock.runCurrent()
                delay(5)
            }
        }
        val hostCamp = camp(juniperPhone, hostFiles, host)
        val camp = camp(wrenPhone, files, member)

        private fun camp(phone: Huddle, files: SongFiles, side: Side): Camp {
            val link = object : CampLink by campLink(phone) {
                override suspend fun serverClock(): ClockSample = clock.currentTime.let { ClockSample(it * 1_000_000, HUDDLE_NOW + it.toDouble(), it * 1_000_000) }
            }
            return Camp(link, files, live, ticks = { clock.currentTime * 1_000_000 }, bootMs = { clock.currentTime }, keeps = { if (side === member) looks.incrementAndGet(); keeps }).also(phone::plug).also { camp ->
                camp.attach(object : CampPlayer {
                    override suspend fun playing(): CampNow = CampNow(dayLong, hash, 60_000, true, emptyList(), readMs = clock.currentTime, queue = listOf(dayLong to song.ref))
                    override suspend fun copy(song: CardSong, hash: String): CampCopy? = CampCopy(side.phone.library.firstOrNull { side.phone.hash(it.path, it.sizeBytes) == hash }?.ref, null).takeIf { libraryRead }
                    override suspend fun campSong(song: SongRef): CampSong? = side.phone.library.firstOrNull { it.ref == song }?.let { found -> side.phone.hash(found.path, found.sizeBytes)?.let { CampSong(dayLong, it) } }
                    override fun control(action: CampAction, positionMs: Long?) = Unit
                    override fun playNext(songs: List<SongRef>, play: Boolean) = Unit
                    override fun endWith(songs: List<SongRef>, theirs: Set<String>) = Unit
                    override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) = Unit
                    override fun waitingMove(): Pair<Long, Long?>? = null
                    override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit
                    override fun pick(hash: String, nth: Int) = Unit
                    override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()
                })
            }
        }

        /** Juniper sends [song] to Wren as a friend, whole on the server; its file id. */
        suspend fun friendsCard(song: Song = this.song): String {
            assertEquals(SendAnswer.SENT, hostFiles.send(song, listOf(wrenThere.id)))
            val fileId = server.files.keys.last()
            assertEquals(FileStep.DONE, hostFiles.upload(fileId))
            hand(host.friends.cards.last().second)
            till("the friend's card") { fileId in files.incoming.value }
            return fileId
        }

        /** The host's own card of its song for the Camp [campId], its file still to go up; its file id. */
        suspend fun campsCard(campId: String): String {
            assertTrue(hostFiles.send(song.ref, listOf(wrenThere.id), campId))
            val card = host.friends.cards.last().second
            hand(card)
            till("the Camp's card") { card.file!!.fileId in files.incoming.value }
            return card.file!!.fileId
        }

        /** Wren joining, whose Camp then asks for the song by itself; the Camp's id. */
        suspend fun joined(): String {
            assertTrue(hostCamp.start(listOf(wrenThere.id), rules))
            val campId = checkNotNull(hostCamp.view.value.campId)
            till("invited") { camp.view.value.invites.any { it.campId == campId } }
            live.launch { camp.join(campId) }
            return campId
        }

        /** Looks for [what] till it is [done], the Camps [stepMs] on and both phones synced after each look in vain. */
        suspend fun till(what: String, stepMs: Long = 20, done: suspend () -> Boolean) = lookTill({ "$what: ${host.friends.cards}, ${camp.view.value}" }, {
            clock.advanceTimeBy(stepMs)
            juniperPhone.sync()
            wrenPhone.sync()
        }, done)

        /** [card] from Juniper to Wren as Huddle sends it. */
        suspend fun hand(card: Card) {
            assertNotNull(juniperPhone.send(wrenThere.id, card))
            scope.advanceTimeBy(Huddle.UNDO_MS + 1)
        }

        /** Both Camps' jobs stopped, before the phones' logs are closed: a sync still under way would write to a closed one. */
        suspend fun close() {
            live.coroutineContext.job.cancelAndJoin()
            runs.cancelAndJoin()
        }
    }

    /** Looks till [done], for 40 s at most, with [inVain] and 20 ms after each look that isn't. No count of looks ends it, a cancel does too, and the failure says [what] it waited for. */
    private suspend fun lookTill(what: () -> String, inVain: suspend () -> Unit = {}, done: suspend () -> Boolean) {
        val till = System.nanoTime() + 40_000_000_000
        try {
            while (!done()) {
                assertTrue("waited 40 s for ${what()}", System.nanoTime() < till)
                inVain()
                withContext(Dispatchers.IO) { delay(20) }
            }
        } catch (e: CancellationException) {
            throw AssertionError("Cancelled while it waited for ${what()}", e)
        }
    }

    /** The next ack of [token] never reaching the server: KJB stopped before it ([stopped]), else no answer. Done once tried. */
    private fun FakeFiles.missAck(token: String, stopped: Boolean): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { tried ->
        if (stopped) beforeAck = { if (it == token && tried.complete(Unit)) throw IllegalStateException("stopped") } else lose = { it == token && tried.complete(Unit) }
    }

    private fun friend(id: String, name: String, level: Int = 2) =
        Friend(id, name, outBox = "o-$id".padEnd(43, 'o'), inBox = "i-$id".padEnd(43, 'i'), outKey = "ok", inKey = "ik", joinId = "j-$id", addedAt = 1, level = level)

    private companion object {
        const val DAY_MS: Long = 24 * 60 * 60_000L
        const val HUDDLE_NOW = 1_700_000_000_000L

        /** The time limit of a Camp's end-to-end test, the only one its looks have ([lookTill]). */
        val END_TO_END_MAX = 10.minutes
        const val WORLD_SEEDS = 25
        const val WORLD_STEPS = 25
        val made = java.util.concurrent.atomic.AtomicInteger()
    }
}
