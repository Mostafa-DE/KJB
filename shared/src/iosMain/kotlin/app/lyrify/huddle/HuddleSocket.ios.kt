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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * [SocketPort] over Ktor's Darwin engine (NSURLSessionWebSocketTask), pinging every [pingMs] (0: never). Each socket's
 * events come in order from one coroutine: opened and text on Ktor's Dispatchers.IO, closing and failed on
 * Dispatchers.Default. Ktor's frame channels hold one frame each, so a send waits for NSURLSession to take the one before,
 * and the [SendQueue] in front is the 16 MiB [SocketLink.send] keeps to, plus the few frames Ktor holds. A cancel cancels
 * the call before Ktor's own close can go (design 5.4, F-K19). Named deviations (design 5.4): Darwin's failed upgrade
 * carries no status, so [SocketEvents.failed] never has one (D3); a socket whose pongs stop is failed 2 x [pingMs] after
 * its ping (D7); the upgrade waits NSURLRequest's own 60 s (D8).
 */
internal class KtorSockets(pingMs: Long = SocketTimes().pingMs) : SocketPort {
    private val client = HttpClient(Darwin) {
        install(WebSockets) {
            pingIntervalMillis = pingMs
            channels { outgoing = bounded(1) }
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun open(url: String, headers: Map<String, String>, subprotocol: String, events: SocketEvents): SocketLink {
        val link = Link()
        // Started once the link holds it, so a cancel from the first event finds it.
        link.job = scope.launch(start = CoroutineStart.LAZY) {
            var closed: CloseReason? = null
            try {
                client.webSocket({
                    url(url)
                    headers.forEach { (name, value) -> header(name, value) }
                    header(HttpHeaders.SecWebSocketProtocol, subprotocol)
                }) {
                    events.opened(link)
                    launch { link.queue.drain { send(Frame.Text(it)) }?.let { code -> close(CloseReason(code.toShort(), "")) } }
                    for (frame in incoming) if (frame is Frame.Text) events.text(link, frame.readText())
                    closed = closeReason.await()
                }
            } catch (_: Exception) {
                // A cancel ends here with no event, as the link was let go.
                ensureActive()
            }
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
}
