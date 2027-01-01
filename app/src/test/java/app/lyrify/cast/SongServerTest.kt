package app.lyrify.cast

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * The server a TV reads songs and covers from ([SongServer]), asked over real sockets on 127.0.0.1: what it answers, what
 * it refuses, its limits on a clock the test moves ([now]), and that nothing of it is left once closed. Made-up names only.
 */
class SongServerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val now = AtomicLong()
    private val logged = CopyOnWriteArrayList<String>()
    private val asked = CopyOnWriteArrayList<CastRequest>()
    private val open = CopyOnWriteArrayList<Closeable>()

    /** What hangs in a test hangs until this, or far longer than any wait. */
    private val over = CountDownLatch(1)
    private val bytes = ByteArray(200_000) { (it * 31 + it / 251).toByte() }

    @After
    fun close() {
        over.countDown()
        open.forEach(Closeable::close)
    }

    // What a TV gets

    @Test
    fun `a song is sent whole with its exact length and type and no other header`() {
        val server = server()
        val answer = client(server).ask("GET", server.song(songFile()))
        assertEquals(200, answer?.status)
        assertEquals(WHOLE, answer?.headers)
        assertArrayEquals(bytes, answer?.body)
    }

    @Test
    fun `a cover is sent as it was drawn anew, never as it came, and one that is no picture has no address`() {
        val server = server(draw = { image -> image.reversedArray().takeIf { it.size > 1 } })
        val answer = client(server).ask("GET", server.cover(byteArrayOf(1, 2, 3))?.let(server::song).orEmpty())
        assertEquals(200, answer?.status)
        assertEquals("image/jpeg", answer?.headers?.get("Content-Type"))
        assertArrayEquals(byteArrayOf(3, 2, 1), answer?.body)
        assertNull(server.cover(byteArrayOf(1)))
    }

    @Test
    fun `HEAD answers as GET does without the song, and the connection goes on`() {
        val server = server()
        val song = server.song(songFile())
        val client = client(server)
        val answer = client.ask("HEAD", song)
        assertEquals(200 to WHOLE, answer?.status to answer?.headers)
        // Bytes of the song after the HEAD would be read as the next answer's head.
        val next = client.ask("GET", song)
        assertEquals(200 to WHOLE, next?.status to next?.headers)
        assertArrayEquals(bytes, next?.body)
    }

    @Test
    fun `one range is sent as asked, with its place in the song`() {
        val server = server()
        val song = server.song(songFile())
        val client = client(server)
        val last = bytes.size - 1
        for ((range, part) in listOf(
            "bytes=0-" to 0..last,
            "bytes=0-0" to 0..0,
            "bytes=100-299" to 100..299,
            "bytes=199990-" to 199_990..last,
            "bytes=199990-999999" to 199_990..last,
            "bytes=5-99999999999999999999999" to 5..last,
            "bytes=-7" to last - 6..last,
            "bytes=-999999" to 0..last,
            "Bytes=3-4" to 3..4,
        )) {
            val answer = client.ask("GET", song, "Range: $range")
            assertEquals(range, 206, answer?.status)
            val headers = WHOLE + mapOf("Content-Length" to "${part.count()}", "Content-Range" to "bytes ${part.first}-${part.last}/${bytes.size}")
            assertEquals(range, headers, answer?.headers)
            assertArrayEquals(range, bytes.sliceArray(part), answer?.body)
        }
    }

    @Test
    fun `a range past the song's end is refused with the song's length`() {
        val server = server()
        val song = server.song(songFile())
        val client = client(server)
        for (range in listOf("bytes=200000-", "bytes=200000-200001", "bytes=99999999999999999999999-", "bytes=-0")) {
            val answer = client.ask("GET", song, "Range: $range")
            assertEquals(range, 416, answer?.status)
            assertEquals(range, "bytes */200000", answer?.headers?.get("Content-Range"))
            assertEquals(range, 0, answer?.body?.size)
        }
    }

    @Test
    fun `several ranges, a broken one, or one with HEAD get the whole song`() {
        val server = server()
        val song = server.song(songFile())
        val client = client(server)
        for (range in listOf("bytes=0-1,4-5", "bytes=5-4", "bytes=-", "bytes=a-b", "songs=0-1", "bytes 0-1", "", "bytes=0-1\r\nRange: bytes=4-5")) {
            val answer = client.ask("GET", song, "Range: $range")
            assertEquals(range, 200, answer?.status)
            assertArrayEquals(range, bytes, answer?.body)
        }
        assertEquals(200, client.ask("HEAD", song, "Range: bytes=0-1")?.status)
    }

    @Test
    fun `one connection carries many requests, also sent at once, until the TV says close`() {
        val server = server()
        val song = server.song(songFile())
        val client = client(server)
        val one = request("GET", song, "Range: bytes=1-3")
        client.send(one + one + request("GET", song, "Range: bytes=7-7", "Connection: close"))
        assertArrayEquals(bytes.sliceArray(1..3), client.answer()?.body)
        assertArrayEquals(bytes.sliceArray(1..3), client.answer()?.body)
        val last = client.answer()
        assertArrayEquals(bytes.sliceArray(7..7), last?.body)
        assertEquals("close", last?.headers?.get("Connection"))
        assertTrue("the server ends it", client.ended())
    }

    @Test
    fun `close is heard among other words, and a body of no bytes is none`() {
        val server = server()
        val song = server.song(songFile())
        val client = client(server)
        assertEquals(206, client.ask("GET", song, "Range: bytes=0-1", "Connection: TE, keep-alive", "Content-Length: 0")?.status)
        val last = client.ask("GET", song, "Range: bytes=0-1", "Connection: TE, Close")
        assertEquals(206 to "close", last?.status to last?.headers?.get("Connection"))
        assertTrue("the server ends it", client.ended())
    }

    @Test
    fun `a range past 2 GB is sent from its place`() {
        val file = File(folder.root, "long")
        RandomAccessFile(file, "rw").use {
            it.setLength(3L shl 30)
            it.seek((1L shl 31) + 5)
            it.write(byteArrayOf(7, 8, 9))
        }
        val server = server()
        val answer = client(server).ask("GET", server.song(file), "Range: bytes=2147483653-2147483656")
        assertEquals(206 to "bytes 2147483653-2147483656/3221225472", answer?.status to answer?.headers?.get("Content-Range"))
        assertArrayEquals(byteArrayOf(7, 8, 9, 0), answer?.body)
    }

    @Test
    fun `Java's own client reads a song and a part of it`() {
        val server = server()
        val song = server.song(songFile())
        assertArrayEquals(bytes, connection(song).inputStream.use(InputStream::readBytes))
        val part = connection(song).apply { setRequestProperty("Range", "bytes=10-19") }
        assertEquals(206, part.responseCode)
        assertArrayEquals(bytes.sliceArray(10..19), part.inputStream.use(InputStream::readBytes))
    }

    // What a DLNA TV gets

    @Test
    fun `a song for a DLNA TV is at an address that ends as its file does, and at no other`() {
        val server = server()
        val address = server.song(CastFile.of(songFile(), "audio/mpeg"), ".mp3")
        assertTrue("another form", Regex("http://127\\.0\\.0\\.1:[0-9]{4,5}/[A-Za-z0-9_-]{22}\\.mp3").matches(address))
        assertArrayEquals(bytes, client(server).ask("GET", address)?.body)
        assertEquals(404, client(server).ask("GET", address.removeSuffix(".mp3"))?.status)
        server.forget(address)
        assertEquals(404, client(server).ask("GET", address)?.status)
    }

    @Test
    fun `a DLNA TV is told what DLNA wants, of a song and of a cover, where it asks for it`() {
        val server = server()
        val song = server.song(CastFile.of(songFile(), "audio/mpeg"), ".mp3")
        val cover = server.song(checkNotNull(server.cover(byteArrayOf(1, 2))), ".jpg")
        val asks = arrayOf("getcontentFeatures.dlna.org: 1", "transferMode.dlna.org: Streaming")
        assertEquals(WHOLE + DLNA, client(server).ask("HEAD", song, *asks)?.headers)
        assertEquals(WHOLE + DLNA, client(server).ask("GET", song, *asks)?.headers)
        assertEquals("nothing it didn't ask for", WHOLE, client(server).ask("GET", song)?.headers)
        val drawn = client(server).ask("GET", cover, asks[0], "transferMode.dlna.org: Interactive")?.headers.orEmpty()
        assertEquals("image/jpeg" to "Interactive", drawn["Content-Type"] to drawn["transferMode.dlna.org"])
        assertEquals("DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00900000000000000000000000000000", drawn["contentFeatures.dlna.org"])
        for ((mode, said) in listOf("Streaming" to "Streaming", "Interactive" to "Interactive", "Background" to "Background", "Wren's" to "Streaming")) {
            assertEquals(mode, said, client(server).ask("HEAD", song, "transferMode.dlna.org: $mode")?.headers?.get("transferMode.dlna.org"))
        }
    }

    @Test
    fun `a DLNA TV may speak HTTP 1_0, with the host, without its port or without any, and the connection ends with the song`() {
        val server = server()
        val song = URI(server.song(CastFile.of(songFile(), "audio/mpeg"), ".mp3"))
        for (host in listOf("", "Host: ${song.authority}\r\n", "Host: 127.0.0.1\r\n")) {
            val client = client(server)
            client.send("GET ${song.path} HTTP/1.0\r\n$host\r\n")
            val answer = client.answer()
            assertEquals(host, 200 to "close", answer?.status to answer?.headers?.get("Connection"))
            assertArrayEquals(host, bytes, answer?.body)
            assertTrue("the server ends it", client.ended())
        }
        for (ask in listOf("HTTP/1.0\r\nHost: example.invalid", "HTTP/1.0\r\nHost: 127.0.0.1\r\nHost: 127.0.0.1", "HTTP/1.1", "HTTP/1.2\r\nHost: ${song.authority}")) {
            val client = client(server)
            client.send("GET ${song.path} $ask\r\n\r\n")
            assertEquals(ask, 404, client.head()?.status)
        }
    }

    @Test
    fun `a Google Cast TV gets the same bytes as ever, also when it asks for DLNA's headers`() {
        val server = server()
        val song = server.song(songFile())
        val client = client(server)
        client.send(request("HEAD", song, "getcontentFeatures.dlna.org: 1", "transferMode.dlna.org: Streaming", "Connection: close"))
        assertEquals(
            "HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: 200000\r\nAccept-Ranges: bytes\r\nCache-Control: no-store\r\n" +
                "Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n",
            client.rest(),
        )
    }

    // What a stranger gets

    @Test
    fun `everything else gets the same bare answer and is hung up on`() {
        val server = server()
        val song = server.song(songFile())
        val deleted = songFile("gone")
        val gone = server.song(deleted)
        deleted.delete()
        val cut = songFile("cut")
        val shorter = server.song(cut)
        cut.writeBytes(ByteArray(10))
        val broken = server.song(CastFile("audio/mpeg", 9, { 9 }) { throw IllegalStateException("made up") })
        val path = URI(song).path
        val host = "Host: ${URI(song).authority}"
        val asks = mapOf(
            "an unknown address" to "GET /${"A".repeat(path.length - 1)} HTTP/1.1\r\n$host\r\n\r\n",
            "the root" to "GET / HTTP/1.1\r\n$host\r\n\r\n",
            "more after the address" to "GET $path/ HTTP/1.1\r\n$host\r\n\r\n",
            "a question after it" to "GET $path?a=1 HTTP/1.1\r\n$host\r\n\r\n",
            "a way up" to "GET /../$path HTTP/1.1\r\n$host\r\n\r\n",
            "the whole address" to "GET $song HTTP/1.1\r\n$host\r\n\r\n",
            "POST" to "POST $path HTTP/1.1\r\n$host\r\n\r\n",
            "OPTIONS" to "OPTIONS $path HTTP/1.1\r\n$host\r\n\r\n",
            "small letters" to "get $path HTTP/1.1\r\n$host\r\n\r\n",
            "a body" to "GET $path HTTP/1.1\r\n$host\r\nContent-Length: 3\r\n\r\nabc",
            "a body in chunks" to "GET $path HTTP/1.1\r\n$host\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n",
            "another host" to "GET $path HTTP/1.1\r\nHost: example.invalid\r\n\r\n",
            "the host without its port" to "GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n",
            "no host" to "GET $path HTTP/1.1\r\n\r\n",
            "two hosts" to "GET $path HTTP/1.1\r\n$host\r\n$host\r\n\r\n",
            "HTTP 1.0" to "GET $path HTTP/1.0\r\n$host\r\n\r\n",
            "no HTTP" to "hello\r\n\r\n",
            "a header without a colon" to "GET $path HTTP/1.1\r\n$host\r\nhello\r\n\r\n",
            "a header with a space in its name" to "GET $path HTTP/1.1\r\n$host\r\nRange : bytes=0-1\r\n\r\n",
            "a header of blanks with a broken end" to "GET $path HTTP/1.1\r\n$host\r\nX:${" ".repeat(7_000)}\u0001\r\n\r\n",
            "a song deleted since" to request("GET", gone),
            "a song cut since" to request("GET", shorter),
            "a song that can't be opened" to request("GET", broken),
        )
        val answers = asks.mapValues { (_, text) ->
            val client = client(server)
            client.send(text)
            client.rest()
        }
        assertEquals(asks.mapValues { "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n" }, answers)
        assertEquals("the song is still there", 200, client(server).ask("GET", song)?.status)
    }

    @Test
    fun `an address says nothing of the song and is another for each thing and session`() {
        val server = server()
        val file = songFile("Wren")
        val addresses = List(200) { server.song(file) } + List(200) { server().song(file) }
        val form = Regex("http://127\\.0\\.0\\.1:[0-9]{4,5}/([A-Za-z0-9_-]{22,})")
        val random = addresses.map { form.matchEntire(it)?.groupValues?.get(1) }
        assertEquals("addresses of another form", emptyList<String>(), addresses.filterNot(form::matches))
        assertEquals(400, random.toSet().size)
        // 128 random bits: no place holds the same letter all the time, but for what the last letter can't say.
        assertEquals(emptyList<Int>(), (0 until 21).filter { place -> random.mapNotNull { it?.get(place) }.toSet().size < 20 })
    }

    @Test
    fun `only the TV may ask, anyone else is hung up on without a word`() {
        val server = server()
        val song = server.song(songFile())
        val stranger = client(server, from = "127.0.0.2")
        stranger.send(request("GET", song))
        assertEquals("", stranger.rest())
        assertEquals("nothing is told of a stranger", emptyList<CastRequest>(), asked)
        assertEquals(200, client(server).ask("GET", song)?.status)
    }

    @Test
    fun `it listens on the one address it was given, never on all`() {
        val server = server()
        assertThrows(IOException::class.java) { Socket().use { it.connect(InetSocketAddress("127.0.0.2", server.port), 1_000) } }
        assertThrows(IllegalArgumentException::class.java) { SongServer(address("0.0.0.0"), address("127.0.0.1"), log = {}) }
    }

    @Test
    fun `a type that would write headers of its own is refused`() {
        assertThrows(IllegalArgumentException::class.java) { CastFile("audio/mpeg\r\nX: 1", 1, { 1 }) { bytes.inputStream() } }
    }

    @Test
    fun `a song or cover taken back is gone, also while it is sent, and nothing else is`() {
        val server = server()
        val (sent, closed) = AtomicLong() to AtomicInteger()
        val long = server.song(endless(sent, closed))
        val song = server.song(songFile())
        val cover = server.cover(byteArrayOf(1, 2))?.let(server::song).orEmpty()
        val reading = client(server)
        reading.send(request("GET", long))
        assertEquals(200, reading.head()?.status)
        standsStill(sent)
        server.forget(long)
        assertTrue("what is sent of it ends", within { closed.get() > 0 })
        assertTrue(reading.count() >= 0)
        assertEquals(404, client(server).ask("GET", long)?.status)
        server.forget(cover)
        assertEquals(404, client(server).ask("GET", cover)?.status)
        server.forget("http://example.invalid/")
        assertEquals(200, client(server).ask("GET", song)?.status)
        // One that has read it and rests goes on; asked anew, as the server may not have come to rest yet.
        assertTrue(within {
            val read = server.song(songFile())
            val rests = client(server)
            rests.ask("HEAD", read)
            server.forget(read)
            rests.ask("GET", read)?.status == 404
        })
    }

    // Limits

    @Test
    fun `a request's head has room for 8 KB and no more`() {
        val server = server()
        val song = server.song(songFile())
        fun head(size: Int) = request("GET", song, "Range: bytes=0-1", "X: ").let { it.dropLast(4) + "a".repeat(size - it.length) + "\r\n\r\n" }
        val room = client(server)
        room.send(head(8 * 1024))
        assertEquals(206, room.answer()?.status)
        val over = client(server)
        over.send(head(8 * 1024 + 1))
        // Hung up on with bytes unread, the client may lose the answer to the reset.
        assertTrue(over.rest() in listOf("", "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"))
    }

    @Test
    fun `a request has 5 seconds to arrive in all, also byte by byte`() {
        val server = server()
        val text = request("GET", server.song(songFile()), "Range: bytes=0-1")
        val quick = client(server)
        quick.send(text.take(1))
        pass(4_900)
        assertFalse("open within the 5 seconds", quick.ended(PATIENCE_MS))
        quick.send(text.drop(1))
        assertEquals(206, quick.answer()?.status)

        val slow = client(server)
        var sent = 0
        while (sent < 12 && !slow.ended(QUIET_MS)) {
            slow.send(text.substring(sent, ++sent))
            pass(1_000)
        }
        assertTrue("ended while bytes still came, after $sent", sent in 5..8)
        // Nor may one that says nothing keep its place.
        assertTrue(endsAfter(5_100) { client(server) })
    }

    @Test
    fun `eight connections at once, a ninth takes the place of the one that stood still longest, and a place freed is given again`() {
        assertTrue("another test's threads", within { castThreads() == 0 })
        val server = server()
        val song = server.song(songFile())
        val sent = AtomicLong()
        val first = client(server)
        assertEquals(200, first.ask("HEAD", song)?.status)
        pass(1_000)
        val eight = listOf(first) + List(7) { client(server).also { client -> assertEquals(200, client.ask("HEAD", song)?.status) } }
        val paused = eight[1]
        paused.send(request("GET", server.song(endless(sent, AtomicInteger()))))
        assertEquals(200, paused.head()?.status)
        standsStill(sent)
        pass(1_000)
        val others = eight - paused
        others.forEach { assertEquals(200, it.ask("HEAD", song)?.status) }
        assertEquals("eight and the one that listens", 9, castThreads())
        // A request begun has 5 seconds, less than the paused one has left, but it got on just now.
        val begun = request("HEAD", song)
        others.last().send(begun.take(1))
        pass(0)
        val ninth = client(server)
        assertEquals(200, ninth.ask("HEAD", song)?.status)
        others.last().send(begun.drop(1))
        assertEquals("the one that had begun", 200, others.last().head()?.status)
        assertTrue("one went", within { castThreads() == 9 })
        (others + ninth).forEach { assertEquals("none but the paused one", 200, it.ask("HEAD", song)?.status) }
        assertTrue(paused.count() >= 0)

        ninth.close()
        assertTrue(within { castThreads() == 8 })
        assertEquals(200, client(server).ask("HEAD", song)?.status)
        others.forEach { assertEquals("there was a place", 200, it.ask("HEAD", song)?.status) }
    }

    @Test
    fun `a song that hangs keeps no place and no file`() {
        assertTrue("another test's threads", within { castThreads() == 0 })
        val server = server()
        val song = server.song(songFile())
        val closed = CountDownLatch(1)
        val one = server.hangs(until = closed, close = closed::countDown)
        pass(600_100)
        assertTrue("its file is let go of", closed.await(WAIT_MS / 2L, TimeUnit.MILLISECONDS))
        assertTrue(one.ended())
        assertTrue("and its thread", within(WAIT_MS / 2) { castThreads() == 1 })

        val stubborn = List(8) { server.hangs().also { pass(1_000) } }
        repeat(2) { assertEquals(200, client(server).ask("HEAD", song)?.status) }
        assertTrue(stubborn[0].ended())
        assertTrue("the second went for the tenth", stubborn[1].ended())
        assertFalse("and no more than that", stubborn[2].ended(QUIET_MS))
    }

    @Test
    fun `a song whose close hangs too holds up neither the next connection nor the server's end`() {
        val server = server()
        val one = server.hangs(close = ::awaitOver)
        pass(600_100)
        assertTrue(one.ended())
        assertEquals("the next is served", 200, client(server).ask("HEAD", server.song(songFile()))?.status)

        val others = List(2) { server.hangs(close = ::awaitOver) }
        val closing = thread { server.close() }
        closing.join(WAIT_MS / 2L)
        assertFalse("closed at once", closing.isAlive)
        others.forEach { assertTrue(it.ended()) }
        assertThrows(IOException::class.java) { client(server) }
    }

    @Test
    fun `songs that hang for ever hold 16 threads at most, and one that ends makes room`() {
        assertTrue("another test's threads", within { castThreads() == 0 })
        val server = server()
        val stuck = server.song(hanging())
        val answers = List(20) { client(server).run { send(request("GET", stuck)); head()?.status } }
        assertEquals("sixteen and no more are taken", List(16) { 200 } + List(4) { null }, answers)
        assertEquals(16, castThreads("cast connection"))
        assertTrue(within { logged.any { it.endsWith("threads: 1") } })
        pass(60_100)
        assertTrue("$logged", within { logged.any { it.endsWith("threads: 3") } })
        assertEquals("one line a minute", 2, logged.count { "threads" in it })
        over.countDown()
        assertTrue(within { castThreads("cast connection") == 0 })
        assertEquals(200, client(server).ask("HEAD", server.song(songFile()))?.status)
    }

    @Test
    fun `forty connections may wait while the server is busy`() {
        // The listening thread writes the log's line itself, so a log that hangs keeps it from taking anyone.
        val busy = CountDownLatch(1)
        val server = SongServer(address("127.0.0.1"), address("127.0.0.1")) {
            busy.countDown()
            awaitOver()
        }.also(open::add)
        client(server, from = "127.0.0.2")
        assertTrue(busy.await(WAIT_MS.toLong(), TimeUnit.MILLISECONDS))
        val waiting = (1..40).takeWhile {
            try {
                client(server)
                true
            } catch (_: IOException) {
                false
            }
        }
        over.countDown()
        assertEquals(40, waiting.size)
    }

    @Test
    fun `the end of a song still comes 10 minutes after the last of it was written`() {
        val server = server()
        val closed = AtomicInteger()
        val song = ByteArray(300_000) { (it * 7 + it / 253).toByte() }
        val file = CastFile("audio/mpeg", song.size.toLong(), { song.size.toLong() }) {
            object : ByteArrayInputStream(song) {
                override fun close() {
                    closed.incrementAndGet()
                }
            }
        }
        val client = client(server, takes = 32 * 1024)
        client.send(request("GET", server.song(file)))
        assertEquals("300000", client.head()?.headers?.get("Content-Length"))
        assertTrue("all of it is written", within { closed.get() > 0 })
        pass(595_000)
        Thread.sleep(PATIENCE_MS.toLong())
        assertArrayEquals(song, client.read(song.size))
        assertEquals("the connection goes on", 200, client.ask("HEAD", server.song(songFile()))?.status)
    }

    @Test
    fun `the end of a song after close can still be cut, taken back, closed or 10 minutes on`() {
        assertTrue("another test's threads", within { castThreads() == 0 })
        for ((how, cut) in mapOf<String, (SongServer, String) -> Unit>(
            "taken back" to { server, song -> server.forget(song) },
            "closed" to { server, _ -> server.close() },
            "10 minutes on" to { _, _ -> pass(600_100) },
        )) {
            val server = server()
            val (song, client) = server.lastAnswer()
            assertEquals("$how: the connection is held", 1, castThreads("cast connection"))
            cut(server, song)
            assertTrue("$how: it ends", within { castThreads("cast connection") == 0 })
            assertTrue("$how: what the TV had not taken is dropped", client.read(300_000).size < 300_000)
        }
    }

    @Test
    fun `the end of a song after close still comes 10 minutes later, then the connection goes with the TV`() {
        assertTrue("another test's threads", within { castThreads() == 0 })
        val (_, client) = server().lastAnswer()
        pass(595_000)
        Thread.sleep(PATIENCE_MS.toLong())
        assertEquals(300_000, client.read(300_000).size)
        assertTrue("and nothing after it", client.ended())
        client.close()
        assertTrue("its thread", within { castThreads("cast connection") == 0 })
    }

    @Test
    fun `a TV that talks on after close is not answered and gets no more than the 10 minutes`() {
        assertTrue("another test's threads", within { castThreads() == 0 })
        val server = server()
        val (_, client) = server.lastAnswer()
        val next = request("GET", server.song(songFile()))
        client.send(next)
        pass(595_000)
        assertEquals("the connection is still held", 1, castThreads("cast connection"))
        client.send(next)
        pass(5_100)
        assertTrue("its thread", within { castThreads("cast connection") == 0 })
        assertEquals("what was asked after close", 1, asked.size)
    }

    @Test
    fun `a connection that rests is kept 10 minutes`() {
        val server = server()
        val song = server.song(songFile())
        val client = client(server)
        assertEquals(200, client.ask("HEAD", song)?.status)
        pass(595_000)
        assertFalse("kept for 10 minutes", client.ended(PATIENCE_MS))
        assertEquals(200, client.ask("HEAD", song)?.status)
        fun rests() = client(server).also { assertEquals(200, it.ask("HEAD", song)?.status) }
        assertTrue(endsAfter(600_100) { rests() })
        // The rest over, the next request has its 5 seconds, not what is left of the 10 minutes.
        assertTrue(endsAfter(5_100) { rests().also { it.send("G") } })
    }

    @Test
    fun `a paused TV is kept 10 minutes, and goes on where it was once it reads again`() {
        val server = server()
        val sent = AtomicLong()
        val closed = AtomicInteger()
        val client = client(server)
        client.send(request("GET", server.song(endless(sent, closed))))
        assertEquals(200, client.head()?.status)
        repeat(2) {
            standsStill(sent)
            pass(595_000)
            assertFalse(within(PATIENCE_MS) { closed.get() > 0 })
            val before = sent.get()
            assertTrue("goes on once the TV reads again", within { client.skip(1_000_000) && sent.get() > before })
        }
        standsStill(sent)
        pass(595_000)
        val other = client(server)
        assertEquals(200, other.ask("HEAD", server.song(songFile()))?.status)
        assertFalse(within(PATIENCE_MS) { closed.get() > 0 })
        pass(5_100)
        assertTrue("the song is let go of", within { closed.get() > 0 })
        assertEquals("the others go on", 200, other.ask("HEAD", server.song(songFile()))?.status)
    }

    @Test
    fun `a TV that reads 8 KB a second is never cut, and what is sent stays close to what it read`() {
        val server = server()
        val (sent, closed) = AtomicLong() to AtomicInteger()
        val client = client(server, takes = 128 * 1024)
        client.send(request("GET", server.song(endless(sent, closed))))
        assertEquals(200, client.head()?.status)
        repeat(11) { minute ->
            standsStill(sent)
            val ahead = sent.get() - minute * 480_000L
            assertTrue("$ahead bytes ahead", ahead < 1_000_000)
            pass(61_000)
            assertTrue("cut after $minute minutes", client.skip(480_000))
        }
        assertFalse(within(PATIENCE_MS) { closed.get() > 0 })
    }

    @Test
    fun `a song deleted, cut or grown while it is sent ends that connection and nothing else`() {
        val server = server()
        val other = client(server)
        val whole = server.song(songFile())
        for (change in listOf<(File) -> Unit>({ it.delete() }, { it.writeBytes(ByteArray(10)) }, { it.appendBytes(ByteArray(1)) })) {
            val file = songFile("changes", BIG)
            val client = client(server)
            client.send(request("GET", server.song(file)))
            assertEquals("$BIG", client.head()?.headers?.get("Content-Length"))
            change(file)
            val got = client.count()
            assertTrue("$got of $BIG", got in 0 until BIG.toLong())
            assertEquals(200, other.ask("GET", whole)?.status)
        }
    }

    @Test
    fun `a song is closed after each answer, whichever it is`() {
        val (opened, closed) = AtomicInteger() to AtomicInteger()
        val length = AtomicLong(9)
        val server = server()
        val song = server.song(CastFile("audio/mpeg", 9, length::get) {
            opened.incrementAndGet()
            object : ByteArrayInputStream(ByteArray(9)) {
                override fun close() {
                    closed.incrementAndGet()
                }
            }
        })
        val client = client(server)
        val answers = listOf(client.ask("HEAD", song), client.ask("GET", song), client.ask("GET", song, "Range: bytes=0-1"), client.ask("GET", song, "Range: bytes=9-"))
        length.set(10)
        assertEquals(listOf(200, 200, 206, 416, 404), (answers + client.ask("GET", song)).map { it?.status })
        assertEquals(5, opened.get())
        assertTrue("${closed.get()} of 5 closed", within { closed.get() == 5 })
    }

    @Test
    fun `a song that fails while it is read ends its connection, never the app`() {
        val crashes = CopyOnWriteArrayList<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        try {
            val server = server()
            val client = client(server)
            val failing = object : InputStream() {
                override fun read(): Int = throw IllegalStateException("made up")
            }
            assertEquals(0, client.ask("GET", server.song(CastFile("audio/mpeg", 9, { 9 }) { failing }))?.body?.size)
            assertTrue(client.ended())
            assertEquals(200, client(server).ask("GET", server.song(songFile()))?.status)
            assertEquals(emptyList<Throwable>(), crashes)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    // Closed

    @Test
    fun `closed, nothing is left, no connection, thread, file or address, and twice is fine`() {
        assertTrue("another test's threads", within { castThreads() == 0 })
        val server = server()
        val file = songFile(size = BIG)
        val song = server.song(file)
        val resting = client(server)
        assertEquals(200, resting.ask("HEAD", song)?.status)
        val reading = client(server)
        reading.send(request("GET", song))
        assertEquals(200, reading.head()?.status)
        val half = client(server)
        half.send("GET /")
        assertTrue("the song is being read", within { file in filesOpen() })
        assertTrue(within { castThreads() == 4 })

        server.close()
        server.close()
        assertTrue(resting.ended())
        assertTrue(half.ended())
        assertTrue(reading.count() in 0 until BIG.toLong())
        assertTrue("threads", within { castThreads() == 0 })
        assertTrue("files", within { file !in filesOpen() })
        server.song(songFile("later"))
        assertThrows(IOException::class.java) { client(server) }
    }

    // What is written down

    @Test
    fun `the log says codes, kinds and sizes, and no address, path or name`() {
        val server = server()
        val auk = songFile("Auk")
        val songs = listOf(server.song(songFile("Wren")), server.song(auk), server.cover(byteArrayOf(1, 2))?.let(server::song).orEmpty())
        auk.delete()
        for (song in songs) client(server).ask("GET", song, "X-Kit: Rook")
        client(server).ask("GET", songs[0], "Range: bytes=2-5")
        client(server).ask("GET", songs[0] + "Rook")
        client(server, from = "127.0.0.2").rest()
        assertTrue("$logged", within { logged.any { "206" in it && "4" in it } && logged.any { "404" in it } && logged.any { "stranger" in it } })
        server.close()
        val secrets = songs.map { URI(it).path.drop(1) } + listOf("127.0.0", "${server.port}", folder.root.path, "Wren", "Auk", "Kit", "Rook", "http")
        assertEquals(emptyList<String>(), logged.filter { line -> secrets.any { it in line } })
    }

    @Test
    fun `strangers are logged as a number, at most once a minute`() {
        val server = server()
        fun strangers(count: Int) = repeat(count) { assertEquals("", client(server, from = "127.0.0.2").rest()) }
        fun lines() = logged.filter { "stranger" in it }
        strangers(1)
        assertTrue(within { lines().isNotEmpty() })
        strangers(4)
        pass(59_000)
        assertFalse("within the minute", within(PATIENCE_MS) { lines().size > 1 })
        pass(1_100)
        assertTrue(within { lines().size > 1 })
        assertEquals(listOf(1, 4).map { "cast: strangers hung up on: $it, connections beyond 16 threads: 0" }, lines())
    }

    @Test
    fun `the log says which answer was the last one asked for`() {
        val server = server()
        val song = server.song(songFile())
        val client = client(server)
        client.ask("HEAD", song)
        client.ask("GET", song, "Range: bytes=0-1", "Connection: close")
        assertEquals(listOf("cast: HEAD audio 200, 200000 bytes", "cast: GET audio 206, 2 bytes, last"), logged)
    }

    @Test
    fun `of a stranger the log says the network, whether it is the phone, and how long after a song, five at most between two counts`() {
        val server = SongServer(address("127.0.0.1"), address("127.0.0.3"), { it }, now::get, asked::add, log = logged::add).also(open::add)
        fun lines() = logged.filter { "hung up on IP" in it }
        assertEquals("", client(server).rest())
        assertTrue(within { lines().size == 1 })
        server.song(songFile())
        now.addAndGet(180_000_000)
        assertEquals("", client(server, from = "127.0.0.2").rest())
        assertTrue(within { lines().size == 2 })
        assertEquals(
            listOf(
                "cast: hung up on IPv4, same network, the phone's own address, nothing handed out yet",
                "cast: hung up on IPv4, same network, not the phone's own address, 180 ms after the last hand-out",
            ),
            lines(),
        )
        repeat(20) { assertEquals("", client(server, from = "127.0.0.2").rest()) }
        // The first of all was counted at once, so five more belong to the minute after it.
        assertTrue(within { lines().size == 6 })
        assertFalse(within(QUIET_MS) { lines().size > 6 })
        assertEquals("IPv4, another network, not the phone's own address, 180 ms after the last hand-out", server.told(address("192.0.2.7")))
    }

    @Test
    fun `a phone that doesn't tell its networks costs the log a word, never the TV its server`() {
        val networks = ArrayDeque<() -> NetworkInterface?>(listOf({ null }, { null }, { throw IllegalStateException("made up") }))
        val server = SongServer(address("127.0.0.1"), address("127.0.0.1"), networkOf = { networks.removeFirst()() }, log = logged::add).also(open::add)
        repeat(2) { assertEquals("", client(server, from = "127.0.0.2").rest()) }
        assertEquals(200, client(server).ask("HEAD", server.song(songFile()))?.status)
        assertEquals(
            listOf(
                "cast: hung up on IPv4, unknown network, not the phone's own address, nothing handed out yet",
                "cast: hung up on an unknown one, networks not read, IllegalStateException",
            ),
            logged.filter { "hung up on" in it && "strangers" !in it },
        )
    }

    @Test
    fun `each request is told with its method, kind, code, range and the names of its headers`() {
        val server = server()
        val song = server.song(songFile())
        val client = client(server)
        client.ask("HEAD", song)
        client.ask("GET", song, "Range: bytes=2-5", "User-Agent: Kit")
        client.ask("GET", song, "Range: bytes=${"1".repeat(100)}-")
        client.ask("GET", song + "a", "Range: bytes=${"1".repeat(100)}-")
        assertEquals(
            listOf(
                CastRequest("HEAD", "audio", 200, null, listOf("Host")),
                CastRequest("GET", "audio", 206, "bytes=2-5", listOf("Host", "Range", "User-Agent")),
                CastRequest("GET", "audio", 416, "bytes=" + "1".repeat(58), listOf("Host", "Range")),
                CastRequest("GET", null, 404, "bytes=" + "1".repeat(58), listOf("Host", "Range")),
            ),
            asked,
        )
    }

    private fun server(draw: (ByteArray) -> ByteArray? = { it }): SongServer =
        SongServer(address("127.0.0.1"), address("127.0.0.1"), draw, now::get, asked::add, log = logged::add).also(open::add)

    private fun client(server: SongServer, from: String = "127.0.0.1", takes: Int? = null): Client = Client(server.port, from, takes).also(open::add)

    private fun songFile(name: String = "song", size: Int = bytes.size): File = File(folder.root, name).also { file ->
        if (size == bytes.size) file.writeBytes(bytes) else RandomAccessFile(file, "rw").use { it.setLength(size.toLong()) }
    }

    private fun SongServer.song(file: File): String = song(CastFile.of(file, "audio/mpeg"))

    /** A song of 300,000 bytes asked for with "close" by one who reads none of it, once all of it is written. */
    private fun SongServer.lastAnswer(): Pair<String, Client> {
        val closed = AtomicInteger()
        val song = song(CastFile("audio/mpeg", 300_000, { 300_000 }) {
            object : ByteArrayInputStream(ByteArray(300_000)) {
                override fun close() {
                    closed.incrementAndGet()
                }
            }
        })
        val client = client(this, takes = 32 * 1024)
        client.send(request("GET", song, "Connection: close"))
        assertEquals(200, client.head()?.status)
        assertTrue("all of it is written", within { closed.get() > 0 })
        return song to client
    }

    /** A song without an end to speak of, that counts what was read of it and how often it was let go of. */
    private fun endless(sent: AtomicLong, closed: AtomicInteger): CastFile = CastFile("audio/flac", 1L shl 40, { 1L shl 40 }) {
        object : InputStream() {
            override fun read(): Int = 0

            override fun read(into: ByteArray, offset: Int, length: Int): Int = length.also { sent.addAndGet(it.toLong()) }

            override fun close() {
                closed.incrementAndGet()
            }
        }
    }

    private fun awaitOver() {
        over.await(10L * WAIT_MS, TimeUnit.MILLISECONDS)
    }

    /** A song whose read hangs [until] then, and that does [close] when it is closed. */
    private fun hanging(until: CountDownLatch = over, close: () -> Unit = {}) = CastFile("audio/flac", 9, { 9 }) {
        object : InputStream() {
            override fun read(): Int {
                until.await(10L * WAIT_MS, TimeUnit.MILLISECONDS)
                throw IOException("made up")
            }

            override fun close() = close()
        }
    }

    /** One who asks for a [hanging] song and has got its head. */
    private fun SongServer.hangs(until: CountDownLatch = over, close: () -> Unit = {}): Client = client(this).also { client ->
        client.send(request("GET", song(hanging(until, close))))
        assertEquals(200, client.head()?.status)
    }

    private fun address(literal: String) = InetAddress.getByName(literal) as Inet4Address

    private fun connection(address: String) = (URI(address).toURL().openConnection() as HttpURLConnection).apply { readTimeout = WAIT_MS }

    /** The server's clock moves on by [ms], once what was sent before has been taken in. */
    private fun pass(ms: Long) {
        Thread.sleep(100)
        now.addAndGet(ms * 1_000_000)
    }

    /** Whether the server ends a [made] connection [ms] on: made anew if not, as the server may take it in only after them. */
    private fun endsAfter(ms: Long, made: () -> Client): Boolean = within {
        val client = made()
        pass(ms)
        client.ended(PATIENCE_MS)
    }

    /** Waits until the server reads no more of the song: what it sends isn't taken. */
    private fun standsStill(sent: AtomicLong) {
        var before = 0L
        var still = 0
        assertTrue(within {
            Thread.sleep(200)
            val count = sent.get()
            still = if (count > 0 && count == before) still + 1 else 0
            before = count
            still == 3
        })
    }

    private fun within(ms: Int = WAIT_MS, met: () -> Boolean): Boolean {
        val end = System.nanoTime() + ms * 1_000_000L
        while (!met()) if (System.nanoTime() > end) return false else Thread.sleep(20)
        return true
    }

    private fun castThreads(kind: String = "cast"): Int = Thread.getAllStackTraces().keys.count { it.name.startsWith(kind) }

    private fun filesOpen(): List<File> = File("/proc/self/fd").listFiles().orEmpty().mapNotNull { runCatching { Files.readSymbolicLink(it.toPath()).toFile() }.getOrNull() }

    /** An answer of the server; its [status] is 0 when what came is none. */
    private class Answer(val status: Int, val headers: Map<String, String>, val body: ByteArray = ByteArray(0))

    /** A plain socket to the server on [port] from [from] that holds about [takes] bytes unread, every wait of it bounded. */
    private class Client(port: Int, from: String, takes: Int?) : Closeable {
        private val socket = Socket().apply {
            takes?.let { receiveBufferSize = it }
            bind(InetSocketAddress(from, 0))
            connect(InetSocketAddress("127.0.0.1", port), WAIT_MS)
            soTimeout = WAIT_MS
        }

        /** Sent as far as the server still takes it. */
        fun send(text: String) = quietly(Unit) { socket.getOutputStream().write(text.toByteArray(Charsets.ISO_8859_1)) }

        fun ask(method: String, address: String, vararg headers: String): Answer? {
            send(request(method, address, *headers))
            return if (method == "HEAD") head() else answer()
        }

        /** The next answer's head; null when the server ended the connection or said nothing. */
        fun head(): Answer? = quietly(null) {
            val text = StringBuilder()
            while (!text.endsWith("\r\n\r\n")) text.append(socket.getInputStream().read().also { if (it < 0) return null }.toChar())
            val lines = text.trim().lines()
            Answer(Regex("HTTP/1\\.1 (\\d{3}) .+").matchEntire(lines[0])?.run { groupValues[1].toInt() } ?: 0, lines.drop(1).associate { it.substringBefore(": ") to it.substringAfter(": ") })
        }

        /** The next answer with as much of its body as came, none where its length is no size of a test's song. */
        fun answer(): Answer? = head()?.let { head -> Answer(head.status, head.headers, quietly(ByteArray(0)) { socket.getInputStream().readNBytes(head.headers["Content-Length"]?.toIntOrNull()?.takeIf { it >= 0 } ?: 0) }) }

        /** The next [count] bytes, or as many as come. */
        fun read(count: Int): ByteArray = quietly(ByteArray(0)) { socket.getInputStream().readNBytes(count) }

        /** Reads [count] bytes away; false when they don't come. */
        fun skip(count: Int): Boolean = quietly(false) { socket.getInputStream().readNBytes(count).size == count }

        /** How many bytes still come before the server ends the connection; -1 when it never does. */
        fun count(): Long {
            var count = 0L
            val into = ByteArray(64 * 1024)
            while (true) count += try {
                socket.getInputStream().read(into).also { if (it < 0) return count }
            } catch (e: SocketTimeoutException) {
                return -1
            } catch (e: IOException) {
                return count
            }
        }

        /** All that still comes before the server ends the connection, as text, up to more than any answer to a stranger has. */
        fun rest(): String {
            val text = ByteArrayOutputStream()
            val open = quietly(false) {
                try {
                    val into = ByteArray(1024)
                    var count = 0
                    while (count >= 0 && text.size() < 64 * 1024) {
                        count = socket.getInputStream().read(into)
                        if (count > 0) text.write(into, 0, count)
                    }
                    count >= 0
                } catch (e: SocketTimeoutException) {
                    true
                }
            }
            return text.toString(Charsets.ISO_8859_1) + if (open) "(still open)" else ""
        }

        /** Whether the server ends the connection within [ms] without another byte. */
        fun ended(ms: Int = WAIT_MS): Boolean {
            socket.soTimeout = ms
            return try {
                socket.getInputStream().read() < 0
            } catch (e: SocketTimeoutException) {
                false
            } catch (e: IOException) {
                true
            } finally {
                socket.soTimeout = WAIT_MS
            }
        }

        override fun close() = socket.close()

        private inline fun <T> quietly(otherwise: T, act: () -> T): T = try {
            act()
        } catch (e: IOException) {
            otherwise
        }
    }

    private companion object {
        /** Longest wait for something that must happen. */
        const val WAIT_MS = 4_000

        /** Longer than the server takes to look at its limits: what is still open then was within them. */
        const val PATIENCE_MS = 1_200

        /** One look at the limits, and a little. */
        const val QUIET_MS = 650

        /** More than the sockets' own buffers take. */
        const val BIG = 64 * 1024 * 1024

        val WHOLE = mapOf(
            "Content-Type" to "audio/mpeg",
            "Content-Length" to "200000",
            "Accept-Ranges" to "bytes",
            "Cache-Control" to "no-store",
            "Access-Control-Allow-Origin" to "*",
        )

        val DLNA = mapOf(
            "transferMode.dlna.org" to "Streaming",
            "contentFeatures.dlna.org" to "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000",
        )

        fun request(method: String, address: String, vararg headers: String): String {
            val uri = URI(address)
            return (listOf("$method ${uri.rawPath} HTTP/1.1", "Host: ${uri.authority}") + headers).joinToString("\r\n", postfix = "\r\n\r\n")
        }
    }
}
