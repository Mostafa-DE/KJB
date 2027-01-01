package app.lyrify.cast

import app.lyrify.backup.XmlReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Why a device's answer is no use. */
enum class DlnaWhy {
    /** What came is no HTTP. */
    NO_HTTP,

    /** It ended before all of it was there. */
    CUT_SHORT,
    TOO_LONG,

    /** Another HTTP status than the one asked for; one that sends elsewhere (3xx) too. */
    STATUS,

    /** Its XML could name other files. */
    DOCTYPE,
    NO_XML,

    /** It has nothing that plays songs, or not at its own address. */
    NO_PLAYER,

    /** It has no service for what was asked. */
    NO_SERVICE,

    /** The device said no, with a UPnP error. */
    REFUSED,

    /** No fault of the device: KJB itself stopped, paused or started another song meanwhile. */
    GIVEN_UP,
}

/** An answer that is no use, with its HTTP status or UPnP error as [code]; never the device's own words, which could be anything. */
class DlnaFailure(val why: DlnaWhy, val code: Int? = null) : IOException(listOfNotNull(why, code).joinToString(" "))

/** What a log may say of it. */
internal val IOException.inShort: String get() = if (this is DlnaFailure) "$message" else javaClass.simpleName

/** Where something of a device is read or told: [host] is the device itself, written out as an address, never a name. */
data class DlnaPlace(val host: Inet4Address, val port: Int, val path: String) {
    val url: String get() = "http://${host.hostAddress}:$port$path"

    /** Never the address: a log or a test failure shows none. */
    override fun toString(): String = "DlnaPlace"
}

/** The address [text] writes out; null for a name or anything else, and nobody is asked for it. */
private fun ipv4(text: String): Inet4Address? {
    val parts = text.split('.').map { part -> part.toIntOrNull()?.takeIf { it in 0..255 && "$it" == part } ?: return null }
    return if (parts.size == 4) InetAddress.getByAddress(ByteArray(4) { parts[it].toByte() }) as Inet4Address else null
}

/** The place [url] names, seen from [base] when it is only a part of one; null unless it is plain http on [host] itself. */
internal fun placeOf(url: String, host: Inet4Address, base: DlnaPlace? = null): DlnaPlace? {
    val uri = try {
        URI(url.trim().ifEmpty { return null }).let { if (base == null) it else URI(base.url).resolve(it) }
    } catch (_: Exception) {
        return null
    }
    if (!uri.scheme.equals("http", ignoreCase = true) || uri.rawUserInfo != null || ipv4(uri.host ?: return null) != host) return null
    val port = if (uri.port == -1) 80 else uri.port
    if (port !in 1..65_535) return null
    return DlnaPlace(host, port, uri.rawPath.orEmpty().ifEmpty { "/" } + uri.rawQuery?.let { "?$it" }.orEmpty())
}

class DlnaAnswer(val status: Int, val body: ByteArray)

/**
 * HTTP to a device at home, each request over a socket of its own that [socket] makes for the device's address: the phone's network decides where it goes.
 * An answer may be counted, in chunks or end with the connection; it is held to a size, and one that sends elsewhere is not
 * followed. Plain sockets, as the app allows no cleartext to anything else.
 */
class DlnaHttp(private val socket: (Inet4Address) -> Socket) {
    /** Throws [IOException]: a [ConnectException] when the device can't be reached within [CONNECT_MS], and after [limitMs] for the answer in all; its connection is closed at once then, and when the coroutine ends. */
    suspend fun ask(place: DlnaPlace, headers: Map<String, String> = emptyMap(), post: String? = null, limitMs: Long = LIMIT_MS): DlnaAnswer =
        // On a dispatcher of its own, so the limit is one of real time.
        withContext(Dispatchers.IO) {
            socket(place.host).use { socket ->
                closing(socket) {
                    try {
                        socket.connect(InetSocketAddress(place.host, place.port), CONNECT_MS)
                    } catch (e: IOException) {
                        throw ConnectException().apply { initCause(e) }
                    }
                }
                withTimeoutOrNull(limitMs) { closing(socket) { Exchange(socket).ask(place, headers, post) } } ?: throw SocketTimeoutException()
            }
        }

    /** What [work] gives, which waits on [socket] and ends with it when the coroutine does. */
    private suspend fun <T> closing(socket: Socket, work: () -> T): T =
        suspendCancellableCoroutine { waiting ->
            waiting.invokeOnCancellation { runCatching(socket::close) }
            Dispatchers.IO.asExecutor().execute {
                val answer = try {
                    work()
                } catch (e: Exception) {
                    return@execute waiting.resumeWithException(e as? IOException ?: IOException(e))
                }
                waiting.resume(answer)
            }
        }

    private class Exchange(private val socket: Socket) {
        private val buffer = ByteArray(8 * 1024)
        private var at = 0
        private var held = 0
        private var headLeft = HEAD_BYTES

        fun ask(place: DlnaPlace, headers: Map<String, String>, post: String?): DlnaAnswer {
            val body = post?.toByteArray()
            val head = listOf(
                "${if (body == null) "GET" else "POST"} ${place.path} HTTP/1.1",
                "Host: ${place.host.hostAddress}:${place.port}",
                "User-Agent: KJB UPnP/1.1 DLNADOC/1.50",
                "Connection: close",
            ) + listOfNotNull(body?.let { "Content-Length: ${it.size}" }) + headers.map { (name, value) -> "$name: $value" }
            // In one piece: some TVs don't wait for a body that comes in a second packet.
            socket.getOutputStream().write(head.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray() + (body ?: ByteArray(0)))
            var status: Int
            var fields: List<Pair<String, String>>
            do {
                status = STATUS.find(line())?.groupValues?.get(1)?.toInt() ?: throw DlnaFailure(DlnaWhy.NO_HTTP)
                fields = generateSequence { line().ifEmpty { null } }.map { it.substringBefore(':').trim().lowercase() to it.substringAfter(':', "").trim() }.toList()
            } while (status in 100..199)
            fun field(name: String) = fields.firstOrNull { it.first == name }?.second
            val length = field("content-length")
            return DlnaAnswer(
                status,
                when {
                    status == 204 || status == 304 -> ByteArray(0)
                    field("transfer-encoding")?.contains("chunked", ignoreCase = true) == true -> chunks()
                    length != null -> ByteArrayOutputStream().apply { take(length.toLongOrNull()?.takeIf { it >= 0 } ?: throw DlnaFailure(DlnaWhy.NO_HTTP)) }.toByteArray()
                    else -> rest()
                },
            )
        }

        /** Whether there is more to read. */
        private fun more(): Boolean {
            if (at < held) return true
            at = 0
            held = socket.getInputStream().read(buffer)
            return held > 0
        }

        private fun line(): String {
            val line = ByteArrayOutputStream()
            while (true) {
                if (!more()) throw DlnaFailure(DlnaWhy.CUT_SHORT)
                if (headLeft-- == 0) throw DlnaFailure(DlnaWhy.TOO_LONG)
                val byte = buffer[at++].toInt()
                if (byte == '\n'.code) return line.toString("ISO-8859-1").trimEnd('\r')
                line.write(byte)
            }
        }

        private fun ByteArrayOutputStream.take(count: Long) {
            if (count > BODY_BYTES - size()) throw DlnaFailure(DlnaWhy.TOO_LONG)
            var left = count.toInt()
            while (left > 0) {
                if (!more()) throw DlnaFailure(DlnaWhy.CUT_SHORT)
                val some = minOf(left, held - at)
                write(buffer, at, some)
                at += some
                left -= some
            }
        }

        private fun chunks(): ByteArray {
            val body = ByteArrayOutputStream()
            while (true) {
                headLeft = HEAD_BYTES
                val size = line().substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw DlnaFailure(DlnaWhy.NO_HTTP)
                if (size == 0L) return body.toByteArray()
                body.take(size)
                line()
            }
        }

        private fun rest(): ByteArray {
            val body = ByteArrayOutputStream()
            while (more()) body.take((held - at).toLong())
            return body.toByteArray()
        }
    }

    private companion object {
        const val CONNECT_MS = 5_000
        const val LIMIT_MS = 5_000L
        const val HEAD_BYTES = 16 * 1024
        const val BODY_BYTES = 256 * 1024
        val STATUS = Regex("""^HTTP/1\.[01] (\d{3})""")
    }
}

/** An element of a device's answer: its [name] without the prefix, as devices use prefixes they never explain, and its own [text]. */
class DlnaXml(val name: String, val children: List<DlnaXml>, val text: String) {
    fun child(name: String): DlnaXml? = children.firstOrNull { it.name == name }

    /** Every element [name] at any depth below this one. */
    fun all(name: String): List<DlnaXml> = children.flatMap { (if (it.name == name) listOf(it) else emptyList()) + it.all(name) }

    companion object {
        private const val MAX_DEPTH = 32

        /** Far more than any TV needs, and few enough for the memory of a phone that reads 32 at a time. */
        private const val MAX_ELEMENTS = 5_000

        /** As each of them grows fivefold. */
        private const val MAX_RAW_ANDS = 1_000

        /** An & that begins no reference, as some TVs leave it in their names and addresses. */
        private val RAW_AND = Regex("""&(?!(?:amp|lt|gt|quot|apos|#\d{1,7}|#x[0-9a-fA-F]{1,6});)""")

        /** The root of what a device sent; whatever follows it doesn't count, as some end with a zero byte. Throws [DlnaFailure]. */
        fun of(sent: String): DlnaXml {
            if (sent.contains("<!DOCTYPE", ignoreCase = true)) throw DlnaFailure(DlnaWhy.DOCTYPE)
            read(sent)?.let { return it }
            if (RAW_AND.findAll(sent).take(MAX_RAW_ANDS + 1).count() > MAX_RAW_ANDS) throw DlnaFailure(DlnaWhy.NO_XML)
            return read(sent.replace(RAW_AND, "&amp;")) ?: throw DlnaFailure(DlnaWhy.NO_XML)
        }

        /** Null when it is damaged, too deep or too much. */
        private fun read(sent: String): DlnaXml? {
            class Open(val name: String) {
                val children = mutableListOf<DlnaXml>()
                val text = StringBuilder()
            }
            val xml = XmlReader(sent.trimStart('\uFEFF'))
            val open = ArrayDeque<Open>()
            var elements = 0
            while (true) {
                val event = xml.next() ?: return null
                when (event) {
                    XmlReader.Event.Done -> return null
                    is XmlReader.Event.Text -> open.lastOrNull()?.text?.append(event.text)
                    is XmlReader.Event.Start -> {
                        if (open.size == MAX_DEPTH || ++elements > MAX_ELEMENTS) return null
                        open.addLast(Open(event.name))
                    }
                    is XmlReader.Event.End -> if (open.lastOrNull()?.name != event.name) return null
                }
                if (event is XmlReader.Event.End || event is XmlReader.Event.Start && event.empty) {
                    val done = open.removeLast().let { DlnaXml(it.name.substringAfter(':'), it.children, it.text.toString().trim()) }
                    (open.lastOrNull() ?: return done).children += done
                }
            }
        }
    }
}
