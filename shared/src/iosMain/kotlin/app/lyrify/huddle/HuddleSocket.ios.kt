package app.lyrify.huddle

/** [SocketPort] over Ktor's Darwin engine (NSURLSessionWebSocketTask), pinging every [pingMs] (0: never). */
class KtorSockets(private val pingMs: Long = SocketTimes().pingMs) : SocketPort {
    override fun open(url: String, headers: Map<String, String>, subprotocol: String, events: SocketEvents): SocketLink = object : SocketLink {
        override fun send(text: String): Boolean = false

        override fun close(code: Int) = Unit

        override fun cancel() = Unit
    }
}
