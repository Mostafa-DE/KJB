package app.lyrify.huddle

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.request.url
import io.ktor.http.HttpHeaders
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [SocketPort] over Ktor's Darwin engine (NSURLSessionWebSocketTask), pinging every [pingMs] (0: never). Each socket's
 * events come in order from one coroutine: opened and text on Ktor's Dispatchers.IO, closing and failed on
 * Dispatchers.Default. Ktor's outgoing frame channels hold one frame each (incoming stays unlimited), so a send waits
 * for NSURLSession to take the one before, as its completion waits for the socket (CI's stalled-peer tests), and the
 * [SendQueue] in front is the 16 MiB [SocketLink.send] keeps to, plus the few frames Ktor holds. Ktor's ping close
 * waits behind a stuck send, so a send not taken in 2 x [pingMs] (10 s with no ping) gives the socket up, as does an
 * upgrade not answered in 10 s, each told as failed. A cancel cancels the call before Ktor's own close can go (design
 * 5.4, F-K19). Named deviations (design 5.4): the task's cancel sends a close with no code (D6); Darwin's failed upgrade
 * carries no status, so [SocketEvents.failed] never has one (D3); a socket whose pongs stop is failed 2 x [pingMs] after
 * its ping (D7); a server close that comes while frames wait in Ktor is told without its code (D10); NSURLSession may drop
 * the last frames it reported sent, and the close, when the close follows them (D11). Its own close is told as failed
 * when the connection drops before NSURLSession told the close, as OkHttp's is (D13), and a server close that the
 * connection's end follows at once may be too (D14).
 */
internal class KtorSockets(pingMs: Long = SocketTimes().pingMs) : SocketPort {
    private val client = HttpClient(Darwin) {
        install(WebSockets) {
            pingIntervalMillis = pingMs
            channels { outgoing = bounded(1) }
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** A send's wait for NSURLSession: Ktor's wait for a pong, or with no ping, reusing OkHttp's write-timeout value. */
    private val sendMs = if (pingMs > 0) 2 * pingMs else TIMEOUT_MS

    override fun open(url: String, headers: Map<String, String>, subprotocol: String, events: SocketEvents): SocketLink {
        val link = Link()
        // Started once the link holds it, so a cancel from the first event finds it.
        link.job = scope.launch(start = CoroutineStart.LAZY) {
            var closed: CloseReason? = null
            val upgraded = Job()
            // The socket runs as a child, so the upgrade's timer and a stuck send can end it and still tell failed.
            val attempt = launch attempt@{
                try {
                    client.webSocket({
                        url(url)
                        headers.forEach { (name, value) -> header(name, value) }
                        header(HttpHeaders.SecWebSocketProtocol, subprotocol)
                        header(HttpHeaders.AcceptLanguage, ANY_LANGUAGE)
                    }) {
                        upgraded.complete()
                        events.opened(link)
                        launch {
                            link.queue.drain { text ->
                                withTimeoutOrNull(sendMs) { send(Frame.Text(text)) } ?: this@attempt.cancel()
                            }?.let { code -> withTimeoutOrNull(sendMs) { close(CloseReason(code.toShort(), "")) } ?: this@attempt.cancel() }
                        }
                        for (frame in incoming) if (frame is Frame.Text) events.text(link, frame.readText())
                        closed = closeReason.await()?.takeUnless { it == PING_TIMEOUT }
                    }
                } catch (_: Exception) {
                    // Told below, once the socket ended.
                } finally {
                    upgraded.complete()
                }
            }
            // NSURLRequest waits 60 s for the upgrade's answer, OkHttp 10 s.
            withTimeoutOrNull(TIMEOUT_MS) { upgraded.join() } ?: attempt.cancel()
            // A cancel ends here with no event, as the link was let go.
            attempt.join()
            link.queue.cancel()
            closed?.let { events.closing(link, it.code.toInt(), it.message) } ?: events.failed(link, null, null)
        }
        link.job.start()
        return link
    }

    private class Link : SocketLink {
        val queue = SendQueue()
        lateinit var job: Job

        override fun send(text: String): Boolean = queue.offer(text)

        override fun close(code: Int) = queue.close(code)

        override fun cancel() {
            queue.cancel()
            job.cancel()
        }
    }

    private companion object {
        /** OkHttp's default connect, read and write timeout. */
        const val TIMEOUT_MS = 10_000L

        /**
         * Ktor's pinger closes with this (PingPong.kt:99); a server close frame reaching Darwin's `didClose` in that
         * moment ends `incoming` with no cause, so it is told as failed, as OkHttp tells a ping that failed (D7).
         */
        val PING_TIMEOUT = CloseReason(CloseReason.Codes.INTERNAL_ERROR, "Ping timeout")
    }
}
