package app.lyrify.cast

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

internal const val PLAYER = "urn:schemas-upnp-org:device:MediaRenderer:1"

internal val LOOPBACK = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) as Inet4Address

/**
 * A DLNA TV of the tests' own on 127.0.0.1 and nowhere else: it answers a search, describes itself, takes commands and reads
 * its songs over real sockets. What it lacks or does in its own way is set by the rest.
 */
internal class PretendTv(
    private val id: String = "uuid:made-up",
    private val name: String = "Wren's room",
    private val pause: Boolean = true,
    private val volumes: Boolean = true,
    /** What it says it knows of GetMute and SetMute; null where it doesn't say what it knows of its sound at all. */
    private val mute: Set<String>? = emptySet(),
    private val jumps: Boolean = true,
    private val loudest: String = "60",
    private val chunked: Boolean = false,
    /** Answers with HTTP/1.0, whose end is the connection's. */
    private val old: Boolean = false,
    private val urlBase: ((own: String) -> String)? = null,
    /** Types it answers with error 716. */
    private val refuses: Set<String> = emptySet(),
    /** How long somebody takes to say yes on the screen. */
    private val yesAfterMs: Long = 0,
    /** How long it still says that it plays once stopped, and how long it loads once told to play and refuses a jump. */
    private val stopsAfterMs: Long = 0,
    private val stopsAs: String = "STOPPED",
    private val loadsMs: Long = 0,
    /** How long it takes for a command, by its name, and how many looks it refuses first. */
    private val slow: Map<String, Long> = emptyMap(),
    private var refusesLooks: Int = 0,
    /** Commands it does only once told to, and whether it drops one when the phone has hung up meanwhile. */
    private val held: Map<String, CountDownLatch> = emptyMap(),
    /** Commands it says no to. */
    private val noTo: Set<String> = emptySet(),
    private val drops: Boolean = false,
    /** What it does, but hangs up without an answer. */
    private val hangsUp: Set<String> = emptySet(),
    /** What it answers a search with before its own answers, and where those say that it is described. */
    private val noise: List<ByteArray> = emptyList(),
    private val locations: (own: String) -> List<String> = { listOf(it) },
    /** What it is by its answers to a search for something: the ST and what the USN has after its id. */
    private val kinds: (asked: String) -> List<Pair<String, String>> = { asked -> (if (asked == "ssdp:all") listOf("upnp:rootdevice", PLAYER) else listOf(asked)).map { it to "::$it" } },
    /** In place of all it answers over HTTP, to a command, and to the question where the song is. */
    private val page: ((Socket) -> Unit)? = null,
    private val answer: ((Socket) -> Unit)? = null,
    private val place: ((Socket) -> Unit)? = null,
    /** More words in its description. */
    private val more: String = "",
    private val control: String? = null,
    private val transport: String = "urn:schemas-upnp-org:service:AVTransport:1",
    /** False for one that never reads what it is told. */
    private val readsHead: Boolean = true,
) : Closeable {
    private val search = DatagramSocket(InetSocketAddress(LOOPBACK, 0))
    private val listening = ServerSocket(0, 50, LOOPBACK)
    val searchedAt = InetSocketAddress(LOOPBACK, search.localPort)
    val base = "http://127.0.0.1:${listening.localPort}"
    val searches = CopyOnWriteArrayList<String>()

    /** How many bytes it read of each song, and what it was told to show. */
    val read = CopyOnWriteArrayList<Int>()
    val shown = CopyOnWriteArrayList<DlnaXml>()

    /** The commands in turn, a question whether it plays as its answer, and "jumped" when a jump is done. */
    val told = CopyOnWriteArrayList<String>()

    private val lock = Any()
    private var state = "NO_MEDIA_PRESENT"
    private var uri = ""
    private var placeMs = 0L
    private var since = 0L
    private var saysPlayingUntil = 0L
    private var loadsUntil = 0L

    /** What it says that it does. */
    val says: String
        get() = synchronized(lock) {
            val now = System.nanoTime() / 1_000_000
            if (now < saysPlayingUntil) "PLAYING" else if (state == "PLAYING" && now < loadsUntil) "TRANSITIONING" else state
        }
    var volume = 30
        private set

    init {
        thread(isDaemon = true, name = "pretend search") { answerSearches() }
        thread(isDaemon = true, name = "pretend TV") {
            try {
                while (true) listening.accept().let { socket -> thread(isDaemon = true) { socket.use(::serve) } }
            } catch (_: IOException) {
                // Closed.
            }
        }
    }

    /** The song comes to its end, or somebody stops it there. */
    fun ends() = synchronized(lock) { settle("STOPPED") }

    /** Somebody has it play with the remote. */
    fun plays() = synchronized(lock) { settle("PLAYING") }

    override fun close() {
        search.close()
        listening.close()
    }

    private fun answerSearches() {
        val packet = DatagramPacket(ByteArray(2_000), 2_000)
        try {
            while (true) {
                packet.length = packet.data.size
                search.receive(packet)
                val text = String(packet.data, 0, packet.length)
                searches += text
                val kind = text.lines().first { it.startsWith("ST: ") }.removePrefix("ST: ")
                val answers = noise + locations("$base/description.xml").flatMap { location ->
                    kinds(kind).map { (st, usn) -> "HTTP/1.1 200 OK\r\nCache-Control: max-age=1800\r\nLocation: $location\r\nSERVER: Made/1 UPnP/1.0 Up/1\r\nST: $st\r\nUSN: $id$usn\r\n\r\n".toByteArray() }
                }
                answers.forEach { search.send(DatagramPacket(it, it.size, packet.socketAddress)) }
            }
        } catch (_: IOException) {
            // Closed.
        }
    }

    private fun serve(socket: Socket) {
        try {
            if (!readsHead) return page!!.invoke(socket)
            val head = socket.getInputStream().head()
            val length = Regex("""(?i)content-length: (\d+)""").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            val body = String(socket.getInputStream().readNBytes(length))
            val action = Regex("""(?i)soapaction: "[^"#]*#(\w+)"""").find(head)?.groupValues?.get(1)
            val path = head.lines()[0].split(' ')[1].substringBefore('?')
            when {
                page != null -> page.invoke(socket)
                path == "/description.xml" -> socket.answer(200, description())
                path == "/dir/av.xml" -> socket.answer(200, abilities(listOf("SetAVTransportURI", "Play", "Stop", "Seek") + listOfNotNull(if (pause) "Pause" else null)))
                path == "/dir/rc.xml" -> socket.answer(200, abilities(if (mute == null) emptyList() else (if (volumes) listOf("GetVolume", "SetVolume") else listOf("GetMute")) + mute))
                action != null && answer != null -> answer.invoke(socket)
                action == "GetPositionInfo" && place != null -> place.invoke(socket)
                action != null -> command(socket, action, DlnaXml.of(body).child("Body")!!.child(action)!!)
                else -> socket.answer(404, "")
            }
        } catch (_: IOException) {
            // The phone hung up.
        }
    }

    private fun command(socket: Socket, action: String, said: DlnaXml) {
        fun value(name: String) = said.child(name)?.text.orEmpty()
        if (!action.startsWith("Get")) told += action
        slow[action]?.let(Thread::sleep)
        held[action]?.await()
        if (drops && socket.hungUp()) {
            told += "dropped"
            return
        }
        if (action in noTo) return socket.fault(701)
        when (action) {
            "GetProtocolInfo" -> socket.done(action, "Source" to "", "Sink" to "http-get:*:audio/mpeg:DLNA.ORG_PN=MP3,http-get:*:audio/x-flac:*, http-get:*:audio/L16;rate=44100:*,broken")
            "SetAVTransportURI" -> {
                Thread.sleep(yesAfterMs)
                val song = DlnaXml.of(value("CurrentURIMetaData"))
                shown += song
                val res = song.all("res").single().text
                if (refuses.any { it in value("CurrentURIMetaData") } || res != value("CurrentURI")) return socket.fault(716)
                read += fetch(res) ?: return socket.fault(716)
                synchronized(lock) {
                    uri = res
                    placeMs = 0
                    settle("STOPPED")
                }
                socket.done(action)
            }
            "Play" -> synchronized(lock) {
                settle("PLAYING")
                loadsUntil = System.nanoTime() / 1_000_000 + loadsMs
            }.let { socket.done(action) }
            "Pause" -> if (pause) synchronized(lock) { settle("PAUSED_PLAYBACK") }.let { socket.done(action) } else socket.fault(401)
            "Stop" -> synchronized(lock) {
                if (state == "PLAYING") saysPlayingUntil = System.nanoTime() / 1_000_000 + stopsAfterMs
                settle(stopsAs)
            }.let { socket.done(action) }
            "Seek" -> if (says == "TRANSITIONING") {
                socket.fault(701)
            } else if (jumps && value("Unit") == "REL_TIME") {
                told += "jumped"
                synchronized(lock) {
                    settle(state)
                    placeMs = DlnaPlayer.millis(value("Target"))!!
                }
                socket.done(action)
            } else {
                socket.fault(710)
            }
            "GetTransportInfo" -> if (refusesLooks-- > 0) socket.fault(701) else socket.done(action, "CurrentTransportState" to says.also(told::add), "CurrentTransportStatus" to "OK", "CurrentSpeed" to "1")
            "GetPositionInfo" -> synchronized(lock) {
                settle(state)
                uri to DlnaPlayer.clock(placeMs)
            }.let { (song, place) -> socket.done(action, "Track" to "1", "TrackURI" to song, "RelTime" to place, "TrackDuration" to "0:00:44", raw = "<TrackMetaData><broken & unescaped></TrackMetaData>") }
            "GetVolume" -> if (volumes) socket.done(action, "CurrentVolume" to "$volume") else socket.fault(401)
            "SetVolume" -> {
                volume = value("DesiredVolume").toInt()
                socket.done(action)
            }
            else -> socket.fault(401)
        }
    }

    /** Lets the time since the last call pass, then stands at [next]. */
    private fun settle(next: String) {
        val now = System.nanoTime() / 1_000_000
        if (state == "PLAYING") placeMs += now - since
        since = now
        state = next
    }

    /** The bytes of the song at [url], read as a TV does; null when the phone doesn't give it. */
    private fun fetch(url: String): Int? = Socket(LOOPBACK, URI(url).port).use { socket ->
        socket.getOutputStream().write("GET ${URI(url).path} HTTP/1.1\r\nHost: ${URI(url).authority}\r\nConnection: close\r\n\r\n".toByteArray())
        val head = socket.getInputStream().head()
        socket.getInputStream().readBytes().size.takeIf { " 200 " in head.lines()[0] }
    }

    private fun InputStream.head(): String {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(read().also { if (it < 0) throw IOException("ended") }.toChar())
        return head.toString()
    }

    private fun Socket.done(action: String, vararg values: Pair<String, String>, raw: String = "") = if (action in hangsUp) Unit else answer(
        200,
        """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:${action}Response xmlns:u="urn:x">""" +
            values.joinToString("") { (name, value) -> "<$name>${DlnaPlayer.escaped(value)}</$name>" } + raw + "</u:${action}Response></s:Body></s:Envelope>",
    )

    private fun Socket.hungUp() = try {
        soTimeout = 50
        getInputStream().read() < 0
    } catch (_: SocketTimeoutException) {
        false
    }

    private fun Socket.fault(code: Int) = answer(
        500,
        """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>""" +
            """<UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>$code</errorCode><errorDescription>not Paper Lantern</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>""",
    )

    private fun Socket.answer(status: Int, text: String) {
        val body = text.toByteArray()
        val out = getOutputStream()
        out.write("HTTP/1.${if (old) 0 else 1} $status Said\r\nContent-Type: text/xml\r\n".toByteArray())
        if (old) {
            out.write("\r\n".toByteArray() + body)
        } else if (chunked) {
            out.write("Transfer-Encoding: chunked\r\n\r\n".toByteArray())
            for (part in body.toList().chunked(100)) out.write("${part.size.toString(16)};x=1\r\n".toByteArray() + part.toByteArray() + "\r\n".toByteArray())
            out.write("0\r\n\r\n".toByteArray())
        } else {
            out.write("Content-Length: ${body.size}\r\n\r\n".toByteArray() + body)
        }
    }

    /** The TV as part of a bigger device, and a zero byte at the end, as some have it. */
    fun description() = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0">${urlBase?.let { "<URLBase>${it(base)}</URLBase>" }.orEmpty()}<device>
        <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType><friendlyName>The box around it</friendlyName><deviceList><device>
        <deviceType>$PLAYER</deviceType><friendlyName>$name</friendlyName><manufacturer>Made &amp; Up</manufacturer>
        <modelName>Lantern</modelName><UDN>$id</UDN>$more<dlna:X_DLNADOC>DMR-1.50</dlna:X_DLNADOC><serviceList>
        ${service(transport, "av")}${service("urn:schemas-upnp-org:service:RenderingControl:1", "rc")}${service("urn:schemas-upnp-org:service:ConnectionManager:1", "cm")}
        </serviceList></device></deviceList></device></root>${'\u0000'}"""

    private fun service(type: String, short: String): String {
        val dir = if (urlBase == null) "/dir/" else ""
        return "<service><serviceType>$type</serviceType><SCPDURL>$dir$short.xml</SCPDURL><controlURL>${control ?: "$dir$short"}</controlURL><eventSubURL>$dir$short-event</eventSubURL></service>"
    }

    private fun abilities(actions: List<String>) = """<scpd xmlns="urn:schemas-upnp-org:service-1-0"><actionList>${actions.joinToString("") { "<action><name>$it</name></action>" }}</actionList><serviceStateTable>
        <stateVariable><name>A_ARG_TYPE_SeekMode</name><allowedValueList><allowedValue>TRACK_NR</allowedValue>${if (jumps) "<allowedValue>REL_TIME</allowedValue>" else ""}</allowedValueList></stateVariable>
        <stateVariable><name>Volume</name><allowedValueRange><minimum>0</minimum><maximum>$loudest</maximum></allowedValueRange></stateVariable></serviceStateTable></scpd>"""
}
