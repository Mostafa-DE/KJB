package app.lyrify.spike

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlin.io.encoding.Base64
import kotlin.random.Random

/**
 * Huddle's live link on Ktor's Darwin engine (A-20, F-K9): huddle-server's `wss://<host>/ws` with subprotocol
 * `kjb.huddle.v1` (huddle-server/API.md "Sockets"), a `hello` for one random mailbox nobody writes to (an empty box
 * never errors), then a `clock` frame every 15 s as a host state's stand-in. The report shows whether the socket
 * stays open while audio plays and when iOS closes it after a pause; it names frame types and close codes only.
 */
class SpikeSocket {
    private val client = HttpClient(Darwin) {
        install(WebSockets) {
            pingIntervalMillis = 20_000
        }
    }
    private val scope = MainScope()
    private var session: DefaultClientWebSocketSession? = null
    private var request = 0

    fun open(host: String) {
        scope.launch {
            runCatching {
                client.webSocket("wss://$host/ws", request = { header(HttpHeaders.SecWebSocketProtocol, PROTOCOL) }) {
                    session = this
                    val agreed = call.response.headers[HttpHeaders.SecWebSocketProtocol]
                    Report.add("socket", "open, subprotocol ${agreed ?: "none"}")
                    send(Frame.Text("""{"t":"hello","v":1,"boxes":[{"mailbox":"${mailbox()}"}],"app":"kjb-ios-spike"}"""))
                    for (frame in incoming) {
                        if (frame is Frame.Text) Report.add("socket", "frame ${TYPE.find(frame.readText())?.groupValues?.get(1)} at boot ${Clocks.bootMs()}")
                    }
                    Report.add("socket", "closed: ${closeReason.await()} at boot ${Clocks.bootMs()}")
                }
            }.onFailure { Report.add("socket", "failed: ${it::class.simpleName} ${it.message} at boot ${Clocks.bootMs()}") }
            session = null
        }
    }

    /** One `clock` frame, as often as a host state goes (the session's tick). */
    fun clockSample() {
        val open = session ?: return
        scope.launch {
            runCatching { open.send(Frame.Text("""{"t":"clock","r":${request++}}""")) }
                .onFailure { Report.add("socket", "send failed: ${it.message}") }
        }
    }

    fun close() {
        scope.launch { session?.close() }
    }

    /** 32 random bytes as base64url, a mailbox id's shape (API.md: Id). */
    private fun mailbox(): String = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(Random.nextBytes(32))

    private companion object {
        const val PROTOCOL = "kjb.huddle.v1"
        val TYPE = Regex(""""t"\s*:\s*"(\w+)"""")
    }
}
