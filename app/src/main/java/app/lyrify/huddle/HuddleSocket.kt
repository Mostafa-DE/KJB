package app.lyrify.huddle

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/** [SocketPort] over OkHttp, pinging every [pingMs] (0: never); OkHttp's own queue is the 16 MiB [SocketLink.send] keeps to. */
class OkHttpSockets(pingMs: Long = SocketTimes().pingMs) : SocketPort {
    private val client = OkHttpClient.Builder().pingInterval(pingMs, TimeUnit.MILLISECONDS).build()

    override fun open(url: String, headers: Map<String, String>, subprotocol: String, events: SocketEvents): SocketLink {
        val request = Request.Builder().url(url).apply { headers.forEach { (name, value) -> header(name, value) } }.header(PROTOCOL_HEADER, subprotocol).build()
        val link = Link()
        // Each event binds the link to its socket first, so a handler finds it bound however soon OkHttp calls it.
        link.socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) = events.opened(link.bound(webSocket))

                override fun onMessage(webSocket: WebSocket, text: String) = events.text(link.bound(webSocket), text)

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = events.closing(link.bound(webSocket), code, reason)

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                    events.failed(link.bound(webSocket), response?.code, response?.header(RETRY_AFTER))
            },
        )
        return link
    }

    private class Link : SocketLink {
        @Volatile
        lateinit var socket: WebSocket

        fun bound(webSocket: WebSocket): Link = also { socket = webSocket }

        override fun send(text: String): Boolean = socket.send(text)

        override fun close(code: Int) {
            socket.close(code, null)
        }

        override fun cancel() = socket.cancel()
    }

    private companion object {
        const val PROTOCOL_HEADER = "Sec-WebSocket-Protocol"
        const val RETRY_AFTER = "Retry-After"
    }
}
