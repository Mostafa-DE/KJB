package app.lyrify.huddle

import app.lyrify.backup.JsonFields.int
import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.backup.JsonFields.long
import app.lyrify.backup.JsonFields.text
import app.lyrify.ui.picture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Huddle's live link (KJB 4.2 spec 1) against a stand-in for huddle-server's `/ws` (MockWebServer): the hello inside the
 * socket, the frames both ways, resuming from the cursors, backing off, falling back to the held HTTP read, pings, and
 * Huddle reading through it while in front. Real time, with short waits ([times]).
 */
class HuddleSocketTest {
    private val server = MockWebServer().apply { start() }
    /** What fails in a job launched in [scope], Huddle's own included, fails that test at its end, not the next test's runTest. */
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> failures += e })
    private val box = "b".repeat(43)
    private val other = "c".repeat(43)
    private val now = 1_700_000_000_000L
    private val ticks = AtomicLong()
    private val histories = ArrayList<JdbcHuddleLog>()
    private val logged = CopyOnWriteArrayList<String>()

    private val took = LinkedBlockingQueue<String>()
    private val times = SocketTimes(pingMs = 0, stepMs = 50, maxStepMs = 400, steadyMs = 60_000, failWindowMs = 5_000, fallbackMs = 1_500, lingerMs = 300, answerMs = 1_000, readyMs = 2_000)
    private val push = "cXk1:APA91b" + "Qx_7-z".repeat(25)
    private val ready = """{"t":"ready","v":1,"now":$now,"pingMs":25000}"""

    @After
    fun close() {
        // Every job ends before the histories close: the linger keep may still be writing to one (int gate 85c06edd).
        runBlocking { withTimeout(10_000) { scope.coroutineContext.job.cancelAndJoin() } }
        server.close()
        histories.forEach(JdbcHuddleLog::close)
        assertEquals(emptyList<String>(), failures.map { it.stackTraceToString() })
    }

    private fun socket(
        times: SocketTimes = this.times,
        url: String = server.url("/ws").toString().replaceFirst("http", "ws"),
        clock: () -> Long = { now },
        sockets: SocketPort = OkHttpSockets(times.pingMs),
    ): HuddleSocket =
        HuddleSocket(url, "KJB/test", scope, SocketPort { at, headers, protocol, events ->
            sockets.open(at, headers, protocol, object : SocketEvents by events {
                override fun text(link: SocketLink, text: String) {
                    events.text(link, text)
                    took += text
                }
            })
        }, clock = clock, ticks = { ticks.addAndGet(1_000_000) }, log = { logged += it }, jitter = { 1.0 }, times = times)

    /**
     * huddle-server's side of one socket: the frames the phone sent, in order, and what it says back; with [drops], a close
     * from the phone gets no answer but a dropped connection; [greeting] is said as it opens; [lastWords] it pushes when the
     * phone's close comes, before it answers it, as a server whose push crossed the close.
     */
    private class Peer(private val drops: Boolean = false, private val greeting: String? = null, private val lastWords: String? = null) : WebSocketListener() {
        val frames = LinkedBlockingQueue<JsonObject>()
        val closes = LinkedBlockingQueue<Int>()
        val failures = LinkedBlockingQueue<Throwable>()
        private val opened = CountDownLatch(1)

        @Volatile
        lateinit var socket: WebSocket

        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket = webSocket
            greeting?.let(webSocket::send)
            opened.countDown()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            frames += checkNotNull(jsonObject(text)) { "not JSON: $text" }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            closes += code
            lastWords?.let { webSocket.send(it) }
            if (drops) webSocket.cancel() else webSocket.close(code, null)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            failures += t
        }

        fun next(): JsonObject = checkNotNull(frames.poll(30, TimeUnit.SECONDS)) { "no frame" }

        fun say(text: String) {
            check(opened.await(30, TimeUnit.SECONDS))
            check(socket.send(text))
        }
    }

    /**
     * [port]'s sockets, whose frames sent once [hold] is set are taken and never handed to the socket, as NSURLSession may
     * drop frames it reported sent when a close follows them (design.md D11).
     */
    private class DroppingSockets(private val port: SocketPort) : SocketPort {
        @Volatile
        var hold = false
        val dropped = CopyOnWriteArrayList<String>()

        override fun open(url: String, headers: Map<String, String>, subprotocol: String, events: SocketEvents): SocketLink {
            lateinit var inner: SocketLink
            val held = object : SocketLink {
                override fun send(text: String): Boolean = if (hold) dropped.add(text) else inner.send(text)

                override fun close(code: Int) = inner.close(code)

                override fun cancel() = inner.cancel()
            }
            inner = port.open(url, headers, subprotocol, object : SocketEvents {
                override fun opened(link: SocketLink) = events.opened(held)

                override fun text(link: SocketLink, text: String) = events.text(held, text)

                override fun closing(link: SocketLink, code: Int, reason: String) = events.closing(held, code, reason)

                override fun failed(link: SocketLink, status: Int?, retryAfter: String?) = events.failed(held, status, retryAfter)
            })
            return held
        }
    }

    /** The next socket the server takes. */
    private fun peer(drops: Boolean = false, greeting: String? = null, lastWords: String? = null): Peer =
        Peer(drops, greeting, lastWords).also { server.enqueue(MockResponse.Builder().webSocketUpgrade(it).build()) }

    private fun refuse(code: Int) = server.enqueue(MockResponse.Builder().code(code).build())

    /** The next request the server took, waited for a few seconds, so a phone that asks nothing fails the test rather than hangs it. */
    private fun nextRequest(): RecordedRequest = checkNotNull(server.takeRequest(30, TimeUnit.SECONDS)) { "no request" }

    private fun taken(text: String) {
        while (checkNotNull(took.poll(30, TimeUnit.SECONDS)) { "not taken: $text" } != text) continue
    }

    /** A `msgs` frame of [box]'s messages [seqs], each a card sent 500 ms before the server's now. */
    private fun msgs(box: String, vararg seqs: Long, more: Boolean = false): String =
        """{"t":"msgs","mailbox":"$box","messages":[${seqs.joinToString(",") { """{"id":"$it","kind":"card","data":"ZGF0YQ","sentAt":${now - 500}}""" }}],"more":$more,"now":$now}"""

    /** The socket open and ready, through a first read of [box]. */
    private suspend fun opened(socket: HuddleSocket, peer: Peer): JsonObject {
        took.clear()
        socket.open()
        val read = scope.async { socket.inbox(listOf(box), emptyMap(), 200) }
        val hello = peer.next()
        peer.say(ready)
        read.await()
        taken(ready)
        return hello
    }

    private fun elapsedMs(since: Long): Long = (System.nanoTime() - since) / 1_000_000

    private fun mailbox(box: String, after: String? = null) = JsonObject(listOfNotNull("mailbox" to JsonPrimitive(box), after?.let { "after" to JsonPrimitive(it) }).toMap())

    @Test
    fun `the hello goes inside the socket, never in its address, and asks each box after its cursor`() = runBlocking {
        val peer = peer()
        val socket = socket()
        socket.open()
        val read = scope.async { socket.inbox(listOf(box, other, box), mapOf(box to 7L), 3_000) }
        val hello = peer.next()
        val request = nextRequest()
        assertEquals("/ws", request.url.encodedPath)
        assertNull("no id in the address", request.url.query)
        assertEquals("kjb.huddle.v1", request.headers["Sec-WebSocket-Protocol"])
        assertNull("a phone sends no Origin", request.headers["Origin"])
        assertEquals("KJB/test", request.headers["User-Agent"])
        assertEquals("hello", hello.text("t"))
        assertEquals(1, hello.int("v"))
        assertEquals("KJB/test", hello.text("app"))
        assertEquals(JsonArray(listOf(mailbox(box, "7"), mailbox(other))), hello["boxes"])
        assertEquals("it acknowledges plays, so the server keeps each until then (D12)", JsonArray(listOf(JsonPrimitive("plays"))), hello["acks"])
        peer.say(ready)
        peer.say(msgs(box, 8))
        peer.say("""{"t":"synced"}""")
        assertEquals("dated by the server's clock", mapOf(box to listOf(Posted(8, "ZGF0YQ", now - 500))), read.await())
    }

    @Test
    fun `a message pushed while a read is held answers it at once, and more or a wake asks with a read`() = runBlocking {
        val peer = peer()
        val socket = socket()
        socket.open()
        val held = scope.async { socket.inbox(listOf(box, other), emptyMap(), 30_000) }
        peer.next()
        peer.say(ready)
        taken(ready)
        assertFalse("nothing yet: held", held.isCompleted)
        peer.say(msgs(box, 8, more = true))
        assertEquals(listOf(8L), held.await()?.get(box)?.map { it.seq })
        val more = peer.next()
        assertEquals("read", more.text("t"))
        assertEquals(box, more.text("mailbox"))
        assertEquals("8", more.text("after"))
        peer.say(msgs(box, 9))
        peer.say("""{"t":"wake","mailboxes":["$other"]}""")
        val woken = peer.next()
        assertEquals("read", woken.text("t"))
        assertEquals(other, woken.text("mailbox"))
        assertNull("nothing of it read yet", woken.text("after"))
        assertEquals("the next read starts after what Huddle kept", mapOf(box to listOf(9L)), socket.inbox(listOf(box, other), mapOf(box to 8L), 3_000)?.mapValues { (_, it) -> it.map(Posted::seq) })
    }

    @Test
    fun `a send, an acknowledgement and a clock go as frames, and their answers read as HTTP's`() = runBlocking {
        val peer = peer()
        val socket = socket()
        opened(socket, peer)
        val posted = scope.async { socket.send(box, Kind.CARD, "ZGF0YQ", wake = push) }
        val send = peer.next()
        assertEquals("send", send.text("t"))
        assertEquals(box, send.text("mailbox"))
        assertEquals("card", send.text("kind"))
        assertEquals("ZGF0YQ", send.text("data"))
        assertEquals(push, send.text("wake"))
        peer.say("""{"t":"sent","r":${send.long("r")},"id":"17","sentAt":1,"expiresAt":2,"wake":"sent"}""")
        assertEquals(PostAnswer.POSTED, posted.await())
        for ((answer, expected) in listOf(
            """"t":"error","error":"mailbox_full"""" to PostAnswer.REFUSED,
            """"t":"error","error":"too_large"""" to PostAnswer.REFUSED,
            """"t":"sent","id":"18","sentAt":1,"expiresAt":2,"wake":"gone"""" to PostAnswer.WAKE_GONE,
            """"t":"error","error":"rate_limited","retryAfter":30""" to PostAnswer.NO_ANSWER,
        )) {
            val sending = scope.async { socket.send(box, Kind.SIGNAL, "ZGF0YQ", wake = push) }
            peer.say("""{"r":${peer.next().long("r")},$answer}""")
            assertEquals(answer, expected, sending.await())
        }
        val began = System.nanoTime()
        val unanswered = scope.async { socket.send(box, Kind.NOW, "ZGF0YQ", wake = null) }
        assertFalse("no wake field without an address", "wake" in peer.next())
        assertEquals(PostAnswer.NO_ANSWER, unanswered.await())
        assertTrue(elapsedMs(began) >= times.answerMs - 50)

        val acking = scope.async { socket.ack(mapOf(box to 9L)) }
        val ack = peer.next()
        assertEquals("ack", ack.text("t"))
        assertEquals(JsonArray(listOf(JsonObject(mapOf("mailbox" to JsonPrimitive(box), "upTo" to JsonPrimitive("9"))))), ack["acks"])
        peer.say("""{"t":"acked","r":${ack.long("r")},"deleted":1}""")
        assertEquals(true, acking.await())
        val refused = scope.async { socket.ack(mapOf(box to 9L)) }
        peer.say("""{"t":"error","r":${peer.next().long("r")},"error":"bad_request"}""")
        assertEquals(false, refused.await())

        val reading = scope.async { socket.serverClock() }
        val clock = peer.next()
        assertEquals("clock", clock.text("t"))
        peer.say("""{"t":"clock","r":${clock.long("r")},"now":1700000000123.5}""")
        val sample = reading.await()!!
        assertEquals(1_700_000_000_123.5, sample.serverMs, 0.0)
        assertTrue("asked before, back after", sample.sentNanos < sample.backNanos)
    }

    @Test
    fun `a box added after the hello went, before the server said ready, is told to the server`() = runBlocking {
        val peer = peer()
        val socket = socket()
        socket.open()
        scope.launch { socket.inbox(listOf(box), emptyMap(), 3_000) }
        assertEquals(JsonArray(listOf(mailbox(box))), peer.next()["boxes"])
        // A new friend while the server has not answered the hello yet.
        scope.launch { socket.inbox(listOf(box, other), emptyMap(), 3_000) }
        val told = peer.next()
        assertEquals("boxes", told.text("t"))
        assertEquals(JsonArray(listOf(mailbox(box), mailbox(other))), told["boxes"])
    }

    @Test
    fun `a send the server rate limits is not asked again before its retryAfter, while other kinds still go`() = runBlocking {
        val peer = peer()
        val socket = socket()
        opened(socket, peer)
        val first = scope.async { socket.send(box, Kind.NOW, "ZGF0YQ", wake = null) }
        peer.say("""{"t":"error","r":${peer.next().long("r")},"error":"rate_limited","retryAfter":30}""")
        assertEquals(PostAnswer.NO_ANSWER, first.await())
        val began = System.nanoTime()
        assertEquals(PostAnswer.NO_ANSWER, socket.send(box, Kind.NOW, "ZGF0YQ", wake = null))
        assertTrue("answered at once, nothing asked: ${elapsedMs(began)}", elapsedMs(began) < times.answerMs / 2)
        val card = scope.async { socket.send(box, Kind.CARD, "ZGF0YQ", wake = null) }
        val frame = peer.next()
        assertEquals("card", frame.text("kind"))
        peer.say("""{"t":"sent","r":${frame.long("r")},"id":"19","sentAt":1,"expiresAt":2}""")
        assertEquals(PostAnswer.POSTED, card.await())
    }

    @Test
    fun `a held read whose socket drops answers none at once, so Huddle reads by HTTP while it comes back`() = runBlocking {
        val peer = peer()
        val socket = socket()
        opened(socket, peer)
        val held = scope.async { socket.inbox(listOf(box), emptyMap(), 30_000) }
        delay(100)
        val at = System.nanoTime()
        peer.socket.close(4429, """{"retryAfter":30}""")
        assertNull(held.await())
        assertTrue("${elapsedMs(at)}", elapsedMs(at) < 5_000)
    }

    @Test
    fun `a network change moves an open socket to the new network at once`() = runBlocking {
        val peer = peer()
        val moved = peer()
        val socket = socket(times.copy(stepMs = 5_000, maxStepMs = 30_000))
        opened(socket, peer)
        val at = System.nanoTime()
        socket.networkChanged()
        assertEquals("hello", moved.next().text("t"))
        assertTrue("${elapsedMs(at)}", elapsedMs(at) < 4_000)
    }

    @Test
    fun `back from a freeze the network change drops the ready socket's stale news so a read that does not wait goes by HTTP till the new replay T-A11-20`() = runBlocking {
        // The iPhone's resumed() hook (state table F-10): networkChanged() before the Camp's own sync, with no linger.
        val peer = peer()
        val moved = peer()
        val socket = socket(times.copy(lingerMs = 0))
        opened(socket, peer)
        peer.say("""{"t":"synced"}""")
        peer.say(msgs(box, 5))
        taken(msgs(box, 5))
        assertEquals("the old socket's buffer, there before the change", listOf(5L), socket.inbox(listOf(box), emptyMap(), 0)?.get(box)?.map { it.seq })
        socket.networkChanged()
        assertNull("not the old socket's buffer", socket.inbox(listOf(box), emptyMap(), 0))
        assertEquals("hello", moved.next().text("t"))
        moved.say(ready)
        moved.say(msgs(box, 5, 6))
        taken(msgs(box, 5, 6))
        assertNull("its replay not through", socket.inbox(listOf(box), emptyMap(), 0))
        moved.say("""{"t":"synced"}""")
        taken("""{"t":"synced"}""")
        assertEquals("the new socket's replay", listOf(5L, 6L), socket.inbox(listOf(box), emptyMap(), 0)?.get(box)?.map { it.seq })
        val at = System.nanoTime()
        socket.close()
        assertEquals(1000, moved.closes.poll(5, TimeUnit.SECONDS))
        assertTrue("${elapsedMs(at)}", elapsedMs(at) < 4_000)
    }

    @Test
    fun `a deploy's close comes back at once, and one again before the socket stayed open a while is a drop as any`() = runBlocking {
        // Changed on purpose (council c2, Claude): a server that said ready and closed 1001 again and again was asked again at once each time.
        val first = peer()
        val second = peer()
        val third = peer()
        val fourth = peer()
        val socket = socket(times.copy(stepMs = 2_000, maxStepMs = 2_000, steadyMs = 3_000))
        opened(socket, first)
        first.socket.close(1001, null)
        var at = System.nanoTime()
        second.next()
        assertTrue("${elapsedMs(at)}", elapsedMs(at) < 1_500)
        second.say(ready)
        taken(ready)
        second.socket.close(1001, null)
        at = System.nanoTime()
        third.next()
        assertTrue("a step, as for any drop: ${elapsedMs(at)}", elapsedMs(at) >= 1_900)
        third.say(ready)
        taken(ready)
        delay(4_000)
        third.socket.close(1001, null)
        at = System.nanoTime()
        fourth.next()
        assertTrue("open a while: at once again, ${elapsedMs(at)}", elapsedMs(at) < 1_500)
    }

    @Test
    fun `a socket that closed itself past 16 MiB comes back once, at once when the server answered the close and after its step when the connection dropped`() = runBlocking {
        // Why a port may tell its own close as failed: all HuddleSocket does differently is wait a first drop's step.
        for (drops in listOf(false, true)) {
            val first = peer(drops)
            val second = peer()
            val before = server.requestCount
            val socket = socket(times.copy(stepMs = 2_000, maxStepMs = 30_000))
            opened(socket, first)
            assertEquals(PostAnswer.NO_ANSWER, socket.send(box, Kind.CARD, "a".repeat(16 * 1024 * 1024), null))
            assertEquals(1001, first.closes.poll(5, TimeUnit.SECONDS))
            val at = System.nanoTime()
            assertEquals("hello", second.next().text("t"))
            val waited = elapsedMs(at)
            assertTrue("dropped $drops: $waited", if (drops) waited >= 1_000 else waited < 1_500)
            second.say(ready)
            taken(ready)
            delay(1_000)
            assertEquals("dropped $drops", before + 2, server.requestCount)
        }
    }

    @Test
    fun `a box let go while it is read on leaves nothing waiting, so a read that does not wait goes on the socket`() = runBlocking {
        val peer = peer()
        val socket = socket()
        socket.open()
        val first = scope.async { socket.inbox(listOf(box, other), emptyMap(), 200) }
        peer.next()
        peer.say(ready)
        peer.say("""{"t":"synced"}""")
        peer.say(msgs(box, 8, more = true))
        first.await()
        assertEquals("read", peer.next().text("t"))
        // The friend is removed before the rest of their box comes.
        socket.inbox(listOf(other), emptyMap(), 100)
        assertEquals("boxes", peer.next().text("t"))
        peer.say(msgs(box, 9))
        taken(msgs(box, 9))
        assertNotNull(socket.inbox(listOf(other), emptyMap(), 0))
    }

    @Test
    fun `a socket the server never says ready on is dropped under the lock its wait holds, and comes back`() = runBlocking {
        // T-A7-2: the ready wait calls dropped, which takes the socket's lock again on the same thread.
        val silent = peer()
        val later = peer(greeting = ready)
        val socket = socket(times.copy(readyMs = 1_000))
        socket.open()
        val read = scope.async { socket.inbox(listOf(box), emptyMap(), 30_000) }
        silent.next()
        assertEquals("hello", later.next().text("t"))
        assertTrue(logged.toString(), "huddle: socket dropped (no_answer), next try in 0 s" in logged)
        later.say(msgs(box, 1))
        assertEquals(listOf(1L), read.await()?.get(box)?.map { it.seq })
    }

    @Test
    fun `a socket not open leaves every call to HTTP, and asks nothing`() = runBlocking {
        val socket = socket()
        assertNull(socket.inbox(listOf(box), emptyMap(), 100))
        assertNull(socket.send(box, Kind.CARD, "ZGF0YQ", wake = null))
        assertNull(socket.ack(mapOf(box to 1L)))
        assertNull(socket.serverClock())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a dropped socket comes back by itself, its hello resuming after what it already got`() = runBlocking {
        val first = peer()
        val second = peer()
        val socket = socket()
        socket.open()
        val read = scope.async { socket.inbox(listOf(box), mapOf(box to 7L), 3_000) }
        first.next()
        first.say(ready)
        first.say(msgs(box, 8))
        read.await()
        // A deploy.
        first.socket.close(1001, null)
        val hello = second.next()
        assertEquals(JsonArray(listOf(mailbox(box, "8"))), hello["boxes"])
        second.say(ready)
        second.say(msgs(box, 9))
        assertEquals(listOf(9L), socket.inbox(listOf(box), mapOf(box to 8L), 3_000)?.get(box)?.map { it.seq })
    }

    @Test
    fun `reconnects wait half to all of 1 s doubled per try, at most 30 s`() {
        val times = SocketTimes()
        assertEquals(500L, HuddleSocket.backoffMs(0, 0.0, times))
        assertEquals(1_000L, HuddleSocket.backoffMs(0, 1.0, times))
        assertEquals(1_000L, HuddleSocket.backoffMs(1, 0.0, times))
        assertEquals(2_000L, HuddleSocket.backoffMs(1, 1.0, times))
        assertEquals(12_000L, HuddleSocket.backoffMs(4, 0.5, times))
        assertEquals(30_000L, HuddleSocket.backoffMs(5, 1.0, times))
        assertEquals(15_000L, HuddleSocket.backoffMs(5, 0.0, times))
        assertEquals("never past 30 s, however many tries", 30_000L, HuddleSocket.backoffMs(70, 1.0, times))
    }

    @Test
    fun `tries in a row wait longer each time, and a socket open a minute starts again from the first wait`() = runBlocking {
        // Failed opens far apart, so none falls back.
        val spaced = times.copy(stepMs = 250, maxStepMs = 30_000, failWindowMs = 1, steadyMs = 300)
        repeat(3) { refuse(500) }
        val peer = peer()
        val later = peer()
        val socket = socket(spaced)
        socket.open()
        scope.launch { socket.inbox(listOf(box), emptyMap(), 100) }
        nextRequest()
        var at = System.nanoTime()
        for (wait in listOf(250L, 500L, 1_000L)) {
            nextRequest()
            assertTrue("$wait", elapsedMs(at) >= wait - 20)
            at = System.nanoTime()
        }
        peer.next()
        peer.say(ready)
        taken(ready)
        delay(spaced.steadyMs + 1_000)
        // Not a deploy's close (1001), which comes back at once anyway: one too slow.
        peer.socket.close(4408, null)
        at = System.nanoTime()
        later.next()
        assertTrue("from the first wait (250 ms), not the fourth (2000 ms): ${elapsedMs(at)}", elapsedMs(at) < 1_500)
    }

    @Test
    fun `three failed opens in two minutes fall back to the held HTTP read, and the socket is tried again after five`() = runBlocking {
        val quick = times.copy(stepMs = 20)
        repeat(3) { refuse(500) }
        val peer = peer()
        val socket = socket(quick)
        socket.open()
        val began = System.nanoTime()
        assertNull(socket.inbox(listOf(box), emptyMap(), 3_000))
        assertTrue("at once, not after its wait: ${elapsedMs(began)}", elapsedMs(began) < quick.readyMs)
        assertEquals(3, server.requestCount)
        assertNull(socket.inbox(listOf(box), emptyMap(), 3_000))
        val fellBack = System.nanoTime()
        peer.next()
        assertTrue(elapsedMs(fellBack) >= quick.fallbackMs - 300)
        peer.say(ready)
        assertNotNull("back on the socket", socket.inbox(listOf(box), emptyMap(), 100))
    }

    @Test
    fun `an upgrade answered 404, 403 or 426 falls back at once`() = runBlocking {
        refuse(404)
        refuse(426)
        refuse(403)
        val peer = peer()
        val socket = socket()
        socket.open()
        assertNull(socket.inbox(listOf(box), emptyMap(), 3_000))
        assertEquals(1, server.requestCount)
        nextRequest()
        var at = System.nanoTime()
        repeat(2) {
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertTrue(elapsedMs(at) >= times.fallbackMs - 300)
            at = System.nanoTime()
        }
        peer.next()
        assertTrue(elapsedMs(at) >= times.fallbackMs - 300)
    }

    @Test
    fun `a close for too many asks waits its retryAfter before coming back`() = runBlocking {
        val peer = peer()
        val later = peer()
        val socket = socket()
        opened(socket, peer)
        peer.socket.close(4429, """{"retryAfter":1}""")
        val at = System.nanoTime()
        later.next()
        assertTrue("${elapsedMs(at)}", elapsedMs(at) >= 900)
    }

    @Test
    fun `a socket whose pongs stop coming is dropped and opened again`() = runBlocking {
        ServerSocket(0).use { raw ->
            val accepted = LinkedBlockingQueue<Socket>()
            thread(isDaemon = true) {
                repeat(2) { accepted += upgraded(raw.accept()) }
            }
            val socket = socket(times.copy(pingMs = 200), url = "ws://127.0.0.1:${raw.localPort}/ws")
            socket.open()
            scope.launch { socket.inbox(listOf(box), emptyMap(), 100) }
            val first = checkNotNull(accepted.poll(5, TimeUnit.SECONDS))
            val at = System.nanoTime()
            val second = checkNotNull(accepted.poll(5, TimeUnit.SECONDS)) { "opened again once a ping went unanswered" }
            assertTrue(elapsedMs(at) >= 200)
            first.close()
            second.close()
        }
    }

    @Test
    fun `KJB leaving keeps the socket a minute, back within it the same socket, then it closes`() = runBlocking {
        val peer = peer()
        val lingering = times.copy(lingerMs = 3_000)
        val socket = socket(lingering)
        opened(socket, peer)
        socket.close()
        delay(lingering.lingerMs / 2)
        socket.open()
        delay(lingering.lingerMs * 2)
        assertTrue(peer.closes.isEmpty())
        assertEquals(1, server.requestCount)
        socket.close()
        assertEquals(1000, peer.closes.poll(30, TimeUnit.SECONDS))
        assertNull("closed: HTTP reads", socket.inbox(listOf(box), emptyMap(), 100))
    }

    @Test
    fun `a network change while the socket waits to come back opens it at once`() = runBlocking {
        val socket = socket(times.copy(stepMs = 5_000, maxStepMs = 30_000, failWindowMs = 1))
        refuse(500)
        val peer = peer()
        socket.open()
        scope.launch { socket.inbox(listOf(box), emptyMap(), 100) }
        nextRequest()
        delay(100)
        val at = System.nanoTime()
        socket.networkChanged()
        peer.next()
        assertTrue(elapsedMs(at) < 4_000)
    }

    @Test
    fun `a frame of a kind this KJB does not know, or no JSON, is passed over`() = runBlocking {
        val peer = peer()
        val socket = socket()
        opened(socket, peer)
        peer.say("""{"t":"later","x":1}""")
        peer.say("not json")
        peer.say(msgs(box, 4))
        assertEquals(listOf(4L), socket.inbox(listOf(box), emptyMap(), 3_000)?.get(box)?.map { it.seq })
    }

    /** A phone of its own on [http], its live link [socket]. */
    private fun huddle(
        http: FakeServer,
        name: String,
        socket: HuddleSocket?,
        storage: MemoryHuddle = MemoryHuddle(HuddleState(name = name)),
        history: HuddleLog = JdbcHuddleLog().also(histories::add),
    ): Pair<Huddle, MemoryHuddle> {
        val host = "kjb-huddle.up.railway.app"
        return Huddle(storage, http, host, listOf(host), System::currentTimeMillis, SecureRandom(), scope, history, socket = socket, photos = tempPhotos(), opens = { it.picture != null }) to storage
    }

    @Test
    fun `in front, Huddle reads and acknowledges through the socket, never HTTP, and back on HTTP once it falls back`() = runBlocking {
        val http = FakeServer()
        val peer = peer()
        val (wren, wrenState) = huddle(http, "Wren", socket())
        val (juniper, _) = huddle(http, "Juniper", null)
        val joined = juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text))) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        val fetches = http.fetches
        val front = wren.syncWhileInFront()
        val hello = peer.next()
        assertEquals(JsonArray(listOf(mailbox(juniperOnWren.inBox))), hello["boxes"])
        peer.say(ready)
        val card = Card(CardKind.SONG, listOf(lantern), note = "for the drive")
        val sealed = HuddleCrypto.seal(HuddleCrypto.decode(joined.friend.outKey)!!, Messages.encode(Message.Share("m1", now, card)), joined.friend.outBox.encodeToByteArray(), SecureRandom())
        peer.say("""{"t":"msgs","mailbox":"${juniperOnWren.inBox}","messages":[{"id":"5","kind":"card","data":"${HuddleCrypto.encode(sealed)}","sentAt":$now}],"more":false,"now":$now}""")
        val ack = peer.next()
        assertEquals("ack", ack.text("t"))
        peer.say("""{"t":"acked","r":${ack.long("r")},"deleted":1}""")
        withTimeout(5_000) {
            while (wren.received(0, 10).isNullOrEmpty()) delay(20)
        }
        assertEquals(listOf(card), wren.received(0, 10)!!.map { it.card })
        assertEquals("no HTTP read while the socket is open", fetches, http.fetches)
        front.cancel()
    }

    @Test
    fun `in front with a socket refused, Huddle holds today's HTTP read`() = runBlocking {
        val http = FakeServer()
        refuse(404)
        val (wren, _) = huddle(http, "Wren", socket())
        val (juniper, _) = huddle(http, "Juniper", null)
        juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text)))
        assertTrue(wren.sync())
        val fetches = http.fetches
        val front = wren.syncWhileInFront()
        withTimeout(5_000) {
            while (http.fetches == fetches) delay(20)
        }
        front.cancel()
    }

    /** A `msgs` frame of [box]'s message [seq]: [message] sealed by the friend [from] (their record of the one it goes to). */
    private fun sealed(box: String, seq: Long, from: Friend, message: Message): String {
        val data = HuddleCrypto.encode(HuddleCrypto.seal(HuddleCrypto.decode(from.outKey)!!, Messages.encode(message), from.outBox.encodeToByteArray(), SecureRandom()))
        return """{"t":"msgs","mailbox":"$box","messages":[{"id":"$seq","kind":"play","data":"$data","sentAt":$now}],"more":false,"now":$now}"""
    }

    @Test
    fun `a play the socket took after KJB left is kept at the next sync, though that read does not bring it`() = runBlocking {
        // Council c2 (Grok): KJB gone, the socket stays a minute and takes friends' news, and a sync then read by HTTP only.
        val http = FakeServer()
        val peer = peer()
        val (wren, wrenState) = huddle(http, "Wren", socket(times.copy(lingerMs = 3_000), clock = System::currentTimeMillis))
        val (juniper, _) = huddle(http, "Juniper", null)
        val joined = juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text))) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        val front = wren.syncWhileInFront()
        peer.next()
        peer.say(ready)
        peer.say("""{"t":"synced"}""")
        taken("""{"t":"synced"}""")
        front.cancel()
        delay(100)
        // The read held when KJB left answers with Juniper's now; no sync reads after it.
        peer.say(sealed(juniperOnWren.inBox, 5, joined.friend, Message.Now("n1", now, bell, NowState.PLAYING, 0)))
        withTimeout(5_000) {
            while (wren.state.first().live.isEmpty()) delay(20)
        }
        peer.say(sealed(juniperOnWren.inBox, 6, joined.friend, Message.Play("p1", System.currentTimeMillis(), lantern)))
        assertEquals("closed a while after KJB left", 1000, peer.closes.poll(30, TimeUnit.SECONDS))
        assertTrue(wren.sync())
        assertEquals(listOf(lantern), wren.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
    }

    @Test
    fun `a card the linger close dropped in front of the socket is answered none and goes by HTTP at the next sync D11`() = runBlocking {
        val http = FakeServer()
        val peer = peer()
        val sockets = DroppingSockets(OkHttpSockets(times.pingMs))
        // No answer would end the card's post within the test, so only the close's own answer can.
        val (wren, wrenState) = huddle(http, "Wren", socket(times.copy(answerMs = 60_000), sockets = sockets))
        val (juniper, _) = huddle(http, "Juniper", null)
        juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text)))
        wren.sync()
        val juniperOnWren = wrenState.now.friends.single()
        val front = wren.syncWhileInFront()
        peer.next()
        peer.say(ready)
        taken(ready)
        sockets.hold = true
        val card = Card(CardKind.SONG, listOf(lantern), note = "for the drive")
        wren.send(juniperOnWren.id, card)
        withTimeout(10_000) {
            while (sockets.dropped.none { jsonObject(it)?.text("t") == "send" }) delay(20)
        }
        front.cancel()
        assertEquals(1000, peer.closes.poll(5, TimeUnit.SECONDS))
        assertTrue("dropped at the close", peer.frames.none { it.text("t") == "send" })
        // The post answered at the close lets the sync's flush go at once, by HTTP.
        withTimeout(5_000) { wren.sync() }
        juniper.sync()
        assertEquals(listOf(card), juniper.received(0, 10)?.map { it.card })
    }

    @Test
    fun `a play pushed while the socket lingers after KJB left is kept at once, so a process that dies then loses nothing`() = runBlocking {
        // Council c2 round 2 (Grok P2): it waited in memory for the next sync, and Android may end KJB in that minute.
        val http = FakeServer()
        val peer = peer()
        val (wren, wrenState) = huddle(http, "Wren", socket(times.copy(lingerMs = 20_000), clock = System::currentTimeMillis))
        val history = histories.last()
        val (juniper, _) = huddle(http, "Juniper", null)
        val joined = juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text))) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        val front = wren.syncWhileInFront()
        peer.next()
        peer.say(ready)
        peer.say("""{"t":"synced"}""")
        taken("""{"t":"synced"}""")
        front.cancel()
        delay(100)
        // The read held when KJB left answers with Juniper's now; no sync reads after it.
        peer.say(sealed(juniperOnWren.inBox, 5, joined.friend, Message.Now("n1", now, bell, NowState.PLAYING, 0)))
        withTimeout(5_000) {
            while (wren.state.first().live.isEmpty()) delay(20)
        }
        peer.say(sealed(juniperOnWren.inBox, 6, joined.friend, Message.Play("p1", System.currentTimeMillis(), lantern)))
        withTimeoutOrNull(3_000) {
            while (history.plays(juniperOnWren.id, 0, 10).isNullOrEmpty()) delay(20)
        }
        // KJB's process ends: a new Huddle over the same files.
        val (restarted, _) = huddle(http, "Wren", null, wrenState, history)
        assertEquals(listOf(lantern), restarted.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
    }

    @Test
    fun `a play pushed while the socket lingers is kept at once, even while a sync that read after KJB left is under way`() = runBlocking {
        // Grok review (c2fix round 3): one read at a time, and the front's sync still in its invites or outbox when KJB left
        // then held an HTTP read 25 s that never sees what the socket took, so the linger keep waited behind it.
        val http = FakeServer()
        val peer = peer()
        val (wren, wrenState) = huddle(http, "Wren", socket(times.copy(lingerMs = 20_000), clock = System::currentTimeMillis))
        val history = histories.last()
        val (juniper, _) = huddle(http, "Juniper", null)
        val joined = juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text))) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        val front = wren.syncWhileInFront()
        peer.next()
        peer.say(ready)
        peer.say("""{"t":"synced"}""")
        taken("""{"t":"synced"}""")
        front.cancel()
        delay(100)
        // The read held when KJB left answers with Juniper's now, then the sync that was not reading yet reads.
        peer.say(sealed(juniperOnWren.inBox, 5, joined.friend, Message.Now("n1", now, bell, NowState.PLAYING, 0)))
        withTimeout(5_000) {
            while (wren.state.first().live.isEmpty()) delay(20)
        }
        scope.launch { wren.sync(Huddle.WAIT_MS) }
        delay(200)
        peer.say(sealed(juniperOnWren.inBox, 6, joined.friend, Message.Play("p1", System.currentTimeMillis(), lantern)))
        withTimeoutOrNull(3_000) {
            while (history.plays(juniperOnWren.id, 0, 10).isNullOrEmpty()) delay(20)
        }
        val (restarted, _) = huddle(http, "Wren", null, wrenState, history)
        assertEquals(listOf(lantern), restarted.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
    }

    @Test
    fun `a play pushed while the socket lingers is kept from what the socket took when the HTTP read gets no answer`() = runBlocking {
        // Council c2 round 2 review (Grok): the read that keeps it went by HTTP only, and one without an answer kept nothing.
        val http = FakeServer()
        val peer = peer()
        val (wren, wrenState) = huddle(http, "Wren", socket(times.copy(lingerMs = 20_000), clock = System::currentTimeMillis))
        val history = histories.last()
        val (juniper, _) = huddle(http, "Juniper", null)
        val joined = juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text))) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        val front = wren.syncWhileInFront()
        peer.next()
        peer.say(ready)
        peer.say("""{"t":"synced"}""")
        taken("""{"t":"synced"}""")
        front.cancel()
        delay(100)
        peer.say(sealed(juniperOnWren.inBox, 5, joined.friend, Message.Now("n1", now, bell, NowState.PLAYING, 0)))
        withTimeout(5_000) {
            while (wren.state.first().live.isEmpty()) delay(20)
        }
        http.online = false
        peer.say(sealed(juniperOnWren.inBox, 6, joined.friend, Message.Play("p1", System.currentTimeMillis(), lantern)))
        withTimeoutOrNull(3_000) {
            while (history.plays(juniperOnWren.id, 0, 10).isNullOrEmpty()) delay(20)
        }
        val (restarted, _) = huddle(http, "Wren", null, wrenState, history)
        assertEquals(listOf(lantern), restarted.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
    }

    @Test(timeout = 60_000)
    fun `a play the server pushed as the lingering socket closed is kept, though the phone had let the socket go`() = runBlocking {
        // D12: a server before it let the play go as it pushed it; now it stays until the ack. No later read brings it here.
        val http = FakeServer()
        val (wren, wrenState) = huddle(http, "Wren", socket(clock = System::currentTimeMillis))
        val history = histories.last()
        val (juniper, _) = huddle(http, "Juniper", null)
        val joined = juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text))) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        val peer = peer(lastWords = sealed(juniperOnWren.inBox, 6, joined.friend, Message.Play("p1", System.currentTimeMillis(), lantern)))
        val front = wren.syncWhileInFront()
        peer.next()
        peer.say(ready)
        peer.say("""{"t":"synced"}""")
        front.cancel()
        assertEquals("closed a while after KJB left", 1000, peer.closes.poll(5, TimeUnit.SECONDS))
        withTimeoutOrNull(3_000) {
            while (history.plays(juniperOnWren.id, 0, 10).isNullOrEmpty()) delay(20)
        }
        assertEquals(listOf(lantern), history.plays(juniperOnWren.id, 0, 10)?.map { it.song })
    }

    @Test(timeout = 60_000)
    fun `a play the server hands again after a restart is kept once, though a clock ahead dates it anew`() = runBlocking {
        // D12: the server keeps a play until its ack, and a restart reads from the oldest.
        val http = FakeServer()
        val peer = peer()
        val (wren, wrenState) = huddle(http, "Wren", socket(clock = System::currentTimeMillis))
        val history = histories.last()
        val (juniper, _) = huddle(http, "Juniper", null)
        val joined = juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text))) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        val play = sealed(juniperOnWren.inBox, 7, joined.friend, Message.Play("p1", System.currentTimeMillis() + 3_600_000, lantern))
        val front = wren.syncWhileInFront()
        peer.next()
        peer.say(ready)
        peer.say(play)
        peer.say("""{"t":"synced"}""")
        withTimeoutOrNull(3_000) {
            while (wrenState.now.plays.isEmpty()) delay(20)
        }
        front.cancel()
        val again = peer()
        val (restarted, _) = huddle(http, "Wren", socket(clock = System::currentTimeMillis), wrenState, history)
        val back = restarted.syncWhileInFront()
        again.next()
        again.say(ready)
        again.say(play)
        again.say("""{"t":"synced"}""")
        // Read once Huddle acks the box: the play it dropped by its id.
        val acked = generateSequence { again.frames.poll(15, TimeUnit.SECONDS) }.firstOrNull { it.text("t") == "ack" }
        back.cancel()
        assertNotNull("the play handed again was read", acked)
        assertEquals(listOf(lantern), history.plays(juniperOnWren.id, 0, 10)?.map { it.song })
    }

    @Test(timeout = 60_000)
    fun `a play read through the socket is acknowledged, so the server lets it go`() = runBlocking {
        // D12: the server keeps a play until this ack; one before D12, which let it go at the push, answers all the same.
        val http = FakeServer()
        val peer = peer()
        val (wren, wrenState) = huddle(http, "Wren", socket(clock = System::currentTimeMillis))
        val (juniper, _) = huddle(http, "Juniper", null)
        val joined = juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text))) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        val front = wren.syncWhileInFront()
        peer.next()
        peer.say(ready)
        peer.say("""{"t":"synced"}""")
        peer.say(sealed(juniperOnWren.inBox, 5, joined.friend, Message.Play("p1", System.currentTimeMillis(), lantern)))
        val ack = peer.frames.poll(5, TimeUnit.SECONDS)
        assertEquals("ack", ack?.text("t"))
        assertEquals(JsonArray(listOf(JsonObject(mapOf("mailbox" to JsonPrimitive(juniperOnWren.inBox), "upTo" to JsonPrimitive("5"))))), ack?.get("acks"))
        peer.say("""{"t":"acked","r":${ack?.long("r")},"deleted":0}""")
        front.cancel()
    }

    @Test
    fun `a play the socket handed that the history could not keep is handed again, never lost`() = runBlocking {
        // Council c2 (Grok): the socket counted it handed, and read the box again from the server, which then let a play go at the push.
        val http = FakeServer()
        val peer = peer()
        val socket = socket(times.copy(answerMs = 10_000), clock = System::currentTimeMillis)
        val history = JdbcHuddleLog().also(histories::add)
        val writing = CompletableDeferred<Unit>()
        val write = CompletableDeferred<Unit>()
        val held = object : HuddleLog by history {
            override suspend fun keep(cards: List<KeptCard>, plays: List<FriendPlay>, playsFrom: Long, camps: List<CampRecap>): Boolean {
                if (plays.isNotEmpty() && !history.failing) {
                    writing.complete(Unit)
                    write.await()
                }
                return history.keep(cards, plays, playsFrom, camps)
            }
        }
        val (wren, wrenState) = huddle(http, "Wren", socket, history = held)
        val (juniper, _) = huddle(http, "Juniper", null)
        val joined = juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text))) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        socket.open()
        val first = scope.async { socket.inbox(listOf(juniperOnWren.inBox), emptyMap(), 200) }
        peer.next()
        peer.say(ready)
        peer.say("""{"t":"synced"}""")
        first.await()
        val play = sealed(juniperOnWren.inBox, 7, joined.friend, Message.Play("p1", System.currentTimeMillis(), lantern))
        peer.say(play)
        taken(play)
        // The server answers each acknowledgement, a box of plays now asking one (D12), and its clock.
        val acks = CopyOnWriteArrayList<JsonObject>()
        scope.launch {
            while (true) {
                val frame = peer.frames.poll()
                if (frame?.text("t") == "ack") {
                    acks += frame
                    peer.say("""{"t":"acked","r":${frame.long("r")},"deleted":1}""")
                }
                if (frame?.text("t") == "clock") peer.say("""{"t":"clock","r":${frame.long("r")},"now":$now}""")
                delay(20)
            }
        }
        history.failing = true
        assertFalse(wren.sync())
        history.failing = false
        val sync = scope.async { wren.sync() }
        withTimeout(5_000) { writing.await() }
        // Frames keep their order: an acknowledgement that went before this answer is in [acks].
        assertNotNull("the server's clock answered", socket.serverClock())
        assertTrue("a play not kept is not acknowledged, so the server keeps it (D12)", acks.isEmpty())
        write.complete(Unit)
        assertTrue(sync.await())
        assertEquals(listOf(lantern), wren.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
        assertEquals("acknowledged once kept", 1, acks.size)
    }

    @Test
    fun `a play from a clock ahead handed again after huddle json could not be written is kept once`() = runBlocking {
        // Grok review (c2fix): dated by this read's time, the play handed again went in the history a second time.
        val http = FakeServer()
        val peer = peer()
        val socket = socket(clock = System::currentTimeMillis)
        val (wren, wrenState) = huddle(http, "Wren", socket)
        val (juniper, _) = huddle(http, "Juniper", null)
        val joined = juniper.accept(checkNotNull(juniper.parse((wren.invite(null) as Invited.Link).text))) as Accepted.Joined
        assertTrue(wren.sync())
        val juniperOnWren = wrenState.now.friends.single()
        socket.open()
        val first = scope.async { socket.inbox(listOf(juniperOnWren.inBox), emptyMap(), 200) }
        peer.next()
        peer.say(ready)
        peer.say("""{"t":"synced"}""")
        first.await()
        val play = sealed(juniperOnWren.inBox, 7, joined.friend, Message.Play("p1", System.currentTimeMillis() + 3_600_000, lantern))
        peer.say(play)
        taken(play)
        // The server answers each acknowledgement, a box of plays now asking one (D12).
        scope.launch {
            while (true) {
                peer.frames.poll()?.takeIf { it.text("t") == "ack" }?.let { peer.say("""{"t":"acked","r":${it.long("r")},"deleted":1}""") }
                delay(20)
            }
        }
        wrenState.writable = false
        assertFalse(wren.sync())
        wrenState.writable = true
        delay(20)
        assertTrue(wren.sync())
        assertEquals(listOf(lantern), wren.friendPlays(juniperOnWren.id, 0, 10).map { it.song })
    }

    /** [socket] after a WebSocket upgrade answered by hand, a server that then reads nothing and answers no ping. */
    private fun upgraded(socket: Socket): Socket {
        val input = socket.getInputStream()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
        val key = head.lines().first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }.substringAfter(':').trim()
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        socket.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
        return socket
    }

    /** What sockets the port opened told, in order, each with the link it came with. */
    private class Events : SocketEvents {
        val told = LinkedBlockingQueue<Pair<String, SocketLink>>()

        override fun opened(link: SocketLink) {
            told += "opened" to link
        }

        override fun text(link: SocketLink, text: String) {
            told += "text $text" to link
        }

        override fun closing(link: SocketLink, code: Int, reason: String) {
            told += "closing $code $reason" to link
        }

        override fun failed(link: SocketLink, status: Int?, retryAfter: String?) {
            told += "failed $status $retryAfter" to link
        }

        /** The next event, checked to come with [link]. */
        fun next(link: SocketLink): String {
            val (event, from) = checkNotNull(told.poll(5, TimeUnit.SECONDS)) { "no event" }
            assertTrue(event, from === link)
            return event
        }
    }

    @Test
    fun `the socket port opens with the headers and subprotocol asked, and tells each event with its link`() {
        // T-A7-1: OkHttpSockets against the stand-in server.
        val peer = peer()
        val events = Events()
        val url = server.url("/ws").toString().replaceFirst("http", "ws")
        val link = OkHttpSockets(0).open(url, mapOf("User-Agent" to "KJB/test"), "kjb.huddle.v1", events)
        val request = nextRequest()
        assertEquals("kjb.huddle.v1", request.headers["Sec-WebSocket-Protocol"])
        assertEquals("KJB/test", request.headers["User-Agent"])
        assertNull("the phone's languages", request.headers["Accept-Language"])
        assertEquals("opened", events.next(link))
        peer.say(ready)
        assertEquals("text $ready", events.next(link))
        peer.socket.close(4429, """{"retryAfter":1}""")
        assertEquals("""closing 4429 {"retryAfter":1}""", events.next(link))

        refuse(503)
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "30").build())
        assertEquals("failed 503 null", events.next(OkHttpSockets(0).open(url, emptyMap(), "kjb.huddle.v1", events)))
        assertEquals("failed 429 30", events.next(OkHttpSockets(0).open(url, emptyMap(), "kjb.huddle.v1", events)))
    }

    @Test(timeout = 30_000)
    fun `the socket port answers a ping only once the text before it was handled, and none once its own Close went out`() {
        // D12: huddle-server lets a play pushed to a KJB 4.6.0 phone go at its pong to a ping sent after the push.
        ServerSocket(0).use { raw ->
            val accepted = LinkedBlockingQueue<Socket>()
            thread(isDaemon = true) { accepted += upgraded(raw.accept()) }
            val order = CopyOnWriteArrayList<String>()
            val events = object : SocketEvents {
                override fun opened(link: SocketLink) {}

                override fun text(link: SocketLink, text: String) {
                    Thread.sleep(500)
                    order += "handled $text"
                }

                override fun closing(link: SocketLink, code: Int, reason: String) {}

                override fun failed(link: SocketLink, status: Int?, retryAfter: String?) {}
            }
            val link = OkHttpSockets(0).open("ws://127.0.0.1:${raw.localPort}/ws", emptyMap(), "kjb.huddle.v1", events)
            val peer = checkNotNull(accepted.poll(5, TimeUnit.SECONDS))
            val input = peer.getInputStream()
            val ping = byteArrayOf(0x89.toByte(), 1, 'p'.code.toByte())
            // A frame from the phone, masked as a client's are: its opcode, -1 at the stream's end.
            fun opcode(): Int {
                val head = input.read().takeIf { it >= 0 } ?: return -1
                repeat(4 + (input.read() and 0x7F)) { input.read() }
                return head and 0x0F
            }
            peer.getOutputStream().apply {
                write(byteArrayOf(0x81.toByte(), 4) + "play".toByteArray() + ping)
                flush()
            }
            assertEquals("a pong", 0xA, opcode())
            order += "pong"
            assertEquals(listOf("handled play", "pong"), order)
            link.close(1000)
            assertEquals("its close", 0x8, opcode())
            peer.soTimeout = 1_000
            peer.getOutputStream().apply {
                write(ping)
                flush()
            }
            assertEquals("no pong once it closed", null, runCatching { opcode() }.getOrNull())
            peer.close()
        }
    }

    @Test
    fun `the socket port takes a burst of sends under 16 MiB at once, and none once closed`() {
        val peer = peer()
        val events = Events()
        val link = OkHttpSockets(0).open(server.url("/ws").toString().replaceFirst("http", "ws"), emptyMap(), "kjb.huddle.v1", events)
        assertEquals("opened", events.next(link))
        val frame = """{"t":"send","data":"${"a".repeat(128 * 1024)}"}"""
        // 64 frames of 128 KiB: 8 MiB, sent without waiting for one to go.
        assertTrue((1..64).all { link.send(frame) })
        repeat(64) { assertEquals("send", peer.next().text("t")) }
        link.close(1000)
        assertFalse(link.send(frame))
    }

    @Test
    fun `the socket port refuses a send that would put its queue past 16 MiB`() {
        peer()
        val events = Events()
        val link = OkHttpSockets(0).open(server.url("/ws").toString().replaceFirst("http", "ws"), emptyMap(), "kjb.huddle.v1", events)
        assertEquals("opened", events.next(link))
        // One frame past the bound: the queue cannot drain in between, as a burst of smaller frames might.
        assertFalse(link.send("a".repeat(16 * 1024 * 1024 + 1)))
    }

    @Test
    fun `the socket port tells failed when the connection drops after its own close`() {
        // As the iPhone's (HuddleSocketIosTest): OkHttp tells closing only once the server's close came.
        ServerSocket(0).use { raw ->
            val events = Events()
            val link = OkHttpSockets(0).open("ws://127.0.0.1:${raw.localPort}/ws", emptyMap(), "kjb.huddle.v1", events)
            upgraded(raw.accept()).use { peer ->
                assertEquals("opened", events.next(link))
                assertFalse(link.send("a".repeat(16 * 1024 * 1024 + 1)))
                // The close is all that went: 2 bytes of header, 4 of mask and 2 of code.
                assertEquals(8, peer.getInputStream().readNBytes(8).size)
            }
            assertEquals("failed null null", events.next(link))
        }
    }

    @Test
    fun `a network change drops the socket it leaves at once, with no close`() = runBlocking {
        // Pinned before A7 moved the socket (lead): cancelled, so nothing waits on the network it left.
        val left = peer()
        val moved = peer()
        val socket = socket()
        opened(socket, left)
        socket.networkChanged()
        assertEquals("hello", moved.next().text("t"))
        assertNotNull(left.failures.poll(5, TimeUnit.SECONDS))
        assertNull(left.closes.poll(500, TimeUnit.MILLISECONDS))
    }

    /** Links whose events the test tells itself, in an order of its own; each opened one with the events it reports to. */
    private class Links : SocketPort {
        val opened = LinkedBlockingQueue<Pair<SocketLink, SocketEvents>>()

        override fun open(url: String, headers: Map<String, String>, subprotocol: String, events: SocketEvents): SocketLink = object : SocketLink {
            override fun send(text: String) = true

            override fun close(code: Int) {}

            override fun cancel() {}
        }.also { opened += it to events }

        fun next(): Pair<SocketLink, SocketEvents> = checkNotNull(opened.poll(5, TimeUnit.SECONDS)) { "no socket opened" }
    }

    @Test(timeout = 30_000)
    fun `a network change still takes what the socket it left hands until that one fails, and nothing from an older one`() = runBlocking {
        // D12: a frame on its way when the network changed is the server's only copy of a play.
        val links = Links()
        val socket = HuddleSocket("wss://huddle.test/ws", "KJB/test", scope, links, clock = { now }, ticks = { ticks.addAndGet(1_000_000) }, jitter = { 1.0 }, times = times)
        socket.open()
        scope.launch { socket.inbox(listOf(box), emptyMap(), 200) }
        val (first, firstEvents) = links.next()
        firstEvents.opened(first)
        firstEvents.text(first, ready)
        socket.networkChanged()
        val (second, secondEvents) = links.next()
        firstEvents.text(first, msgs(box, 8))
        secondEvents.opened(second)
        secondEvents.text(second, ready)
        socket.networkChanged()
        links.next()
        firstEvents.text(first, msgs(box, 9))
        secondEvents.text(second, msgs(box, 10))
        secondEvents.failed(second, null, null)
        secondEvents.text(second, msgs(box, 11))
        assertEquals(listOf(8L, 10L), socket.waiting(listOf(box), emptyMap())[box]?.map { it.seq })
    }

    @Test(timeout = 30_000)
    fun `the live link's ready and each msgs say the server's clock, which runs on by the time since boot`() = runBlocking {
        val links = Links()
        val boot = AtomicLong(5_000_000_000)
        val time = ServerTime(boot::get)
        val socket = HuddleSocket("wss://huddle.test/ws", "KJB/test", scope, links, clock = { now }, ticks = { ticks.addAndGet(1_000_000) }, jitter = { 1.0 }, times = times, time = time)
        socket.open()
        scope.launch { socket.inbox(listOf(box), emptyMap(), 200) }
        val (link, events) = links.next()
        events.opened(link)
        assertNull(time.now())
        events.text(link, ready)
        assertEquals(now, time.now())
        boot.addAndGet(7_000_000_000)
        assertEquals(now + 7_000, time.now())
        events.text(link, """{"t":"msgs","mailbox":"$box","messages":[],"more":false,"now":${now + 60_000}}""")
        assertEquals(now + 60_000, time.now())
    }

    @Test
    fun `a socket the server never says ready on is dropped at once, with no close`() = runBlocking {
        // Pinned before A7 moved the socket (lead): cancelled, as a server that said nothing would not answer a close.
        val silent = peer()
        val later = peer()
        val socket = socket(times.copy(readyMs = 200))
        socket.open()
        scope.launch { socket.inbox(listOf(box), emptyMap(), 3_000) }
        silent.next()
        assertEquals("hello", later.next().text("t"))
        assertNotNull(silent.failures.poll(5, TimeUnit.SECONDS))
        assertNull(silent.closes.poll(500, TimeUnit.MILLISECONDS))
    }
}
