package app.lyrify.huddle

import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocketRaw
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readReason
import io.ktor.websocket.readText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * T-A7-1 for the iPhone's [SocketPort], [KtorSockets], against a stand-in huddle-server `/ws` in the test process (design
 * row I2): HuddleSocketTest's port tests in :app, and P4 and P5's drop at once at the port, with NSURLSession's close of
 * no code (D6). An upgrade that fails comes without its status (D3, design 5.4). They run on CI only, on the simulator.
 */
class HuddleSocketIosTest {
    @Test
    fun `the socket port opens with the headers and subprotocol asked and tells each event with its link`() = standIn { port ->
        val events = Events()
        // Past NSURLSession's own 1 MiB message limit, as a replay of msgs can be.
        val replay = """{"t":"msgs","data":"${"a".repeat(2 * 1024 * 1024)}"}"""
        val closing = """closing 4429 {"retryAfter":1}"""
        val told = mutableListOf<String>()
        // D14: a server close the connection's end follows at once may be told as failed, so up to three sockets each open,
        // take both texts and the close, until one tells the close's code and reason.
        while (closing !in told && told.size < 3) {
            val link = KtorSockets(0).open("ws://127.0.0.1:$port/ws", mapOf("User-Agent" to "KJB/test"), PROTOCOL, events)
            val peer = withTimeout(5_000) { peers.receive() }
            assertEquals(PROTOCOL, peer.headers[HttpHeaders.SecWebSocketProtocol])
            assertEquals("KJB/test", peer.headers[HttpHeaders.UserAgent])
            // huddle-server refuses an upgrade with an Origin (API.md, Opening), and NSURLSession adds none.
            assertNull(peer.headers[HttpHeaders.Origin])
            assertEquals("opened", events.next(link))
            peer.session.outgoing.send(Frame.Text("""{"t":"ready"}"""))
            assertEquals("""text {"t":"ready"}""", events.next(link))
            peer.session.outgoing.send(Frame.Text(replay))
            assertEquals("text $replay", events.next(link))
            peer.session.outgoing.send(Frame.Close(CloseReason(4429, """{"retryAfter":1}""")))
            told += events.next(link)
            assertContains(setOf(closing, "failed null null"), told.last())
        }
        // CI's log shows how many sockets D14 took, as it shows no assertion message.
        println("D14 told $told")
        assertEquals(closing, told.last(), "told $told")
        assertNull(peers.tryReceive().getOrNull())

        // D3: Darwin's failed upgrade carries no status, so neither the 503 nor the 429's Retry-After reaches HuddleSocket.
        assertEquals("failed null null", events.next(KtorSockets(0).open("ws://127.0.0.1:$port/refused", emptyMap(), PROTOCOL, events)))
        assertEquals("failed null null", events.next(KtorSockets(0).open("ws://127.0.0.1:$port/limited", emptyMap(), PROTOCOL, events)))
    }

    @Test
    fun `the socket port does not tell Huddle's server the phone's languages`() = standIn { port ->
        val events = Events()
        val link = KtorSockets(0).open("ws://127.0.0.1:$port/ws", mapOf("User-Agent" to "KJB/test"), PROTOCOL, events)
        val peer = withTimeout(5_000) { peers.receive() }
        assertEquals("opened", events.next(link))
        // CI's log shows what else it carries, as it shows no assertion message.
        println("sent /ws ${peer.headers.entries()}")
        assertEquals("*", peer.headers[HttpHeaders.AcceptLanguage])
        link.cancel()
    }

    @Test
    fun `the socket port takes a burst of sends under 16 MiB at once and what reaches the peer comes in order with a close of 1000 or none and nothing once closed`() = standIn { port ->
        val events = Events()
        val link = KtorSockets(0).open("ws://127.0.0.1:$port/ws", emptyMap(), PROTOCOL, events)
        val peer = withTimeout(5_000) { peers.receive() }
        assertEquals("opened", events.next(link))
        val frames = List(64) { """{"t":"send","n":$it,"data":"${"a".repeat(128 * 1024)}"}""" }
        val read = mutableListOf<Frame>()
        val ended = coroutineScope {
            // The peer reads on a thread of its own from before the first send.
            val reading = async(Dispatchers.Default) { runCatching { withTimeout(30_000) { framesTo(peer.session, read) } } }
            // 64 frames of 128 KiB: 8 MiB, taken without waiting for one to go.
            assertTrue(frames.all { link.send(it) })
            link.close(1000)
            assertFalse(link.send(frames[0]))
            reading.await()
        }
        ended.getOrThrow()
        assertKept(frames, read, peer.session, 1000)
        assertOwnClose(1000, events, link)
    }

    @Test
    fun `the socket port refuses a send that would put its queue past 16 MiB and closes with 1001`() = standIn { port ->
        val events = Events()
        val link = KtorSockets(0).open("ws://127.0.0.1:$port/ws", emptyMap(), PROTOCOL, events)
        val peer = withTimeout(5_000) { peers.receive() }
        assertEquals("opened", events.next(link))
        assertFalse(link.send("a".repeat(16 * 1024 * 1024 + 1)))
        // D11: the close may never reach the peer.
        assertTrue(closeOf(peer.session) in setOf(1001, null))
        assertOwnClose(1001, events, link)
    }

    @Test
    fun `the socket port refuses sends once a peer that stopped reading leaves 16 MiB queued and closes with 1001 after them`() = standIn { port ->
        val events = Events()
        val link = KtorSockets(0).open("ws://127.0.0.1:$port/ws", emptyMap(), PROTOCOL, events)
        val peer = withTimeout(5_000) { peers.receive() }
        assertEquals("opened", events.next(link))
        val frame = { n: Int -> """{"t":"send","n":$n,"data":"${"a".repeat(128 * 1024)}"}""" }
        // The peer reads nothing, so the frames wait in the queue; a pause after each lets it drain if the socket takes them.
        var taken = 0
        while (taken < 512 && link.send(frame(taken))) {
            taken++
            delay(5)
        }
        assertTrue(taken < 512, "64 MiB taken by a peer that reads nothing")
        val read = mutableListOf<Frame>()
        withTimeout(30_000) { framesTo(peer.session, read) }
        assertKept(List(taken, frame), read, peer.session, 1001)
        assertOwnClose(1001, events, link)
    }

    @Test
    fun `the socket port tells failed once when its own 1001 waits behind what is queued and the peer drops the connection`() = standIn { port ->
        val events = Events()
        // KJB's own 20 s ping, whose send timer is 40 s: only the drop can end the socket here.
        val link = KtorSockets().open("ws://127.0.0.1:$port/ws", emptyMap(), PROTOCOL, events)
        val peer = withTimeout(5_000) { peers.receive() }
        assertEquals("opened", events.next(link))
        val frame = """{"t":"send","data":"${"a".repeat(128 * 1024)}"}"""
        var taken = 0
        while (taken < 512 && link.send(frame)) {
            taken++
            delay(5)
        }
        assertTrue(taken < 512, "64 MiB taken by a peer that reads nothing")
        peer.session.cancel()
        // As OkHttp tells it (HuddleSocketTest).
        assertEquals("failed null null", events.next(link, waitMs = 10_000))
        assertNull(withTimeoutOrNull(500) { events.next(link) })
    }

    @Test
    fun `the socket port pings every pingMs and fails a socket whose pongs stop coming and never pings at 0`() = standIn { port ->
        val quietEvents = Events("quiet")
        val quiet = KtorSockets(0).open("ws://127.0.0.1:$port/ws", emptyMap(), PROTOCOL, quietEvents)
        val quietPeer = withTimeout(5_000) { peers.receive() }
        assertEquals("opened", quietEvents.next(quiet))
        val events = Events("pinged")
        // The stand-in is raw, so it never pongs: Ktor gives up 2 x pingMs after its ping (D7).
        val pinging = KtorSockets(200).open("ws://127.0.0.1:$port/ws", emptyMap(), PROTOCOL, events)
        val peer = withTimeout(5_000) { peers.receive() }
        assertEquals("opened", events.next(pinging))
        assertIs<Frame.Ping>(withTimeout(1_000) { peer.session.incoming.receive() })
        assertEquals("failed null null", events.next(pinging))
        assertNull(withTimeoutOrNull(500) { quietPeer.session.incoming.receive() })
        assertNull(withTimeoutOrNull(1) { quietEvents.next(quiet) })
    }

    @Test
    fun `the socket port fails a socket whose sends stop going within 2 x pingMs`() = standIn { port ->
        val events = Events()
        val link = KtorSockets(200).open("ws://127.0.0.1:$port/ws", emptyMap(), PROTOCOL, events)
        withTimeout(5_000) { peers.receive() }
        assertEquals("opened", events.next(link))
        val frame = """{"t":"send","data":"${"a".repeat(128 * 1024)}"}"""
        // The peer reads nothing, so a send waits, and Ktor's own ping close waits behind it.
        var taken = 0
        while (taken < 512 && link.send(frame)) {
            taken++
            delay(5)
        }
        assertEquals("failed null null", events.next(link, waitMs = 3_000))
    }

    @Test
    fun `the socket port with no ping fails a socket whose sends stop going within 10 s`() = standIn { port ->
        val events = Events()
        val link = KtorSockets(0).open("ws://127.0.0.1:$port/ws", emptyMap(), PROTOCOL, events)
        withTimeout(5_000) { peers.receive() }
        assertEquals("opened", events.next(link))
        val frame = """{"t":"send","data":"${"a".repeat(128 * 1024)}"}"""
        // With no ping only the send timer can end it: 10 s after the first send that waits, which is never before the loop.
        val from = TimeSource.Monotonic.markNow()
        var taken = 0
        while (taken < 512 && link.send(frame)) {
            taken++
            delay(5)
        }
        assertEquals("failed null null", events.next(link, waitMs = 22_000 - from.elapsedNow().inWholeMilliseconds))
        assertTrue(from.elapsedNow().inWholeMilliseconds >= 9_000, "failed at ${from.elapsedNow()}")
    }

    @Test
    fun `a server close that comes while frames wait in Ktor is told without its code`() = standIn { port ->
        val events = Events()
        val link = KtorSockets(0).open("ws://127.0.0.1:$port/ws", emptyMap(), PROTOCOL, events)
        val peer = withTimeout(5_000) { peers.receive() }
        assertEquals("opened", events.next(link))
        val frame = """{"t":"send","data":"${"a".repeat(128 * 1024)}"}"""
        var taken = 0
        while (taken < 512 && link.send(frame)) {
            taken++
            delay(5)
        }
        // D10: Ktor's sender, cancelled while it waits, closes with 1000 before the 4429 is seen.
        peer.session.outgoing.send(Frame.Close(CloseReason(4429, """{"retryAfter":1}""")))
        assertContains(setOf("closing 1000 ", "failed null null"), events.next(link, waitMs = 12_000))
    }

    @Test
    fun `the socket port gives up an upgrade not answered in 10 s`() = standIn { port ->
        val events = Events()
        val from = TimeSource.Monotonic.markNow()
        val link = KtorSockets(0).open("ws://127.0.0.1:$port/hang", emptyMap(), PROTOCOL, events)
        assertEquals("failed null null", events.next(link, waitMs = 12_000))
        assertTrue(from.elapsedNow().inWholeMilliseconds >= 9_000, "gave up at ${from.elapsedNow()}")
    }

    @Test
    fun `a cancelled socket is dropped at once with only NSURLSession's close of no code`() = standIn { port ->
        // P4 and P5 at the port: a network change and a ready timeout cancel, so nothing waits on a dead network.
        val events = Events()
        val link = KtorSockets(0).open("ws://127.0.0.1:$port/ws", emptyMap(), PROTOCOL, events)
        val peer = withTimeout(5_000) { peers.receive() }
        assertEquals("opened", events.next(link))
        link.cancel()
        val frames = mutableListOf<Frame>()
        withTimeout(5_000) {
            while (true) frames += peer.session.incoming.receiveCatching().getOrNull() ?: break
        }
        // D6: the task's cancel sends a close with no code; Ktor's own close (1000) never goes.
        assertEquals(listOf(null), frames.filterIsInstance<Frame.Close>().map { it.readReason() })
    }

    /** One socket the stand-in server took, with its upgrade's [headers]. */
    private class Peer(val session: WebSocketServerSession, val headers: Headers)

    /** Each event the port told, with its link. */
    private class Events(private val name: String = "link") : SocketEvents {
        private val told = Channel<Pair<String, SocketLink>>(Channel.UNLIMITED)

        override fun opened(link: SocketLink) = tell("opened", link)

        override fun text(link: SocketLink, text: String) = tell("text ${text.take(40)}", link, "text $text")

        override fun closing(link: SocketLink, code: Int, reason: String) = tell("closing $code $reason", link)

        override fun failed(link: SocketLink, status: Int?, retryAfter: String?) = tell("failed $status $retryAfter", link)

        /** CI's log shows a test's output but not its assertion messages, so each event is printed too. */
        private fun tell(printed: String, link: SocketLink, event: String = printed) {
            println("told $name ${link.hashCode()}: $printed")
            told.trySend(event to link)
        }

        /** The next event within [waitMs], checked to come with [link]. */
        suspend fun next(link: SocketLink, waitMs: Long = 5_000): String {
            val (event, from) = withTimeout(waitMs) { told.receive() }
            assertSame(link, from, event)
            return event
        }
    }

    private val peers = Channel<Peer>(Channel.UNLIMITED)

    /** The frames [session]'s client sent, up to its close, added to [read] as they come. */
    private suspend fun framesTo(session: WebSocketServerSession, read: MutableList<Frame>) {
        for (next in session.incoming) {
            read += next
            if (next is Frame.Close) break
        }
    }

    /**
     * What D11 leaves sure of [frames] sent then closed with [code]: [read] up to its close holds the first of them in order,
     * at least one and none twice, then a close of [code] or none, and no text is queued at [session] after that close.
     * NSURLSession may drop the last frames it reported sent, and the close (developer.apple.com/forums/thread/679446).
     */
    private fun assertKept(frames: List<String>, read: List<Frame>, session: WebSocketServerSession, code: Int) {
        val close = read.lastOrNull() as? Frame.Close
        val texts = if (close == null) read else read.dropLast(1)
        assertTrue(texts.isNotEmpty(), "no frame came")
        assertEquals(frames.take(texts.size), texts.map { (it as Frame.Text).readText() })
        assertTrue(close == null || close.readReason()?.code?.toInt() == code, "close ${close?.readReason()}")
        val late = generateSequence { session.incoming.tryReceive().getOrNull() }.toList()
        assertTrue(late.none { it is Frame.Text }, "${late.size} frames after the close")
    }

    /**
     * [link]'s next event tells the port's own close of [code], or failed when the connection dropped before NSURLSession told
     * the close, as OkHttp tells it; then nothing more for 500 ms, and no second socket.
     */
    private suspend fun assertOwnClose(code: Int, events: Events, link: SocketLink) {
        assertContains(setOf("closing $code ", "failed null null"), events.next(link))
        assertNull(withTimeoutOrNull(500) { events.next(link) })
        assertNull(peers.tryReceive().getOrNull())
    }

    /** The close code [session]'s client sent, the frames before it passed over. */
    private suspend fun closeOf(session: WebSocketServerSession): Int? = withTimeout(5_000) {
        var code: Int? = null
        for (frame in session.incoming) {
            if (frame is Frame.Close) {
                code = frame.readReason()?.code?.toInt()
                break
            }
        }
        code
    }

    /**
     * [use] with a stand-in huddle-server: `/ws` takes the subprotocol, `/refused` answers 503, `/limited` 429 and `/hang`
     * never. Its sockets hold one frame the test has not read, so a peer that stops reading stops taking frames.
     */
    private fun standIn(use: suspend (port: Int) -> Unit) = serve({
        install(WebSockets) { channels { incoming = bounded(1) } }
        routing {
            webSocketRaw("/ws", protocol = PROTOCOL) {
                peers.send(Peer(this, call.request.headers))
                awaitCancellation()
            }
            route("/refused") { handle { call.respond(HttpStatusCode.ServiceUnavailable) } }
            route("/limited") { handle { call.response.header(HttpHeaders.RetryAfter, "30"); call.respond(HttpStatusCode.TooManyRequests) } }
            route("/hang") { handle { awaitCancellation() } }
        }
    }, use)

    private companion object {
        const val PROTOCOL = "kjb.huddle.v1"
    }
}
