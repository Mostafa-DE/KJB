package app.lyrify.cast

import app.lyrify.tags.lookup.AndroidImageCodec
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A song or cover to hand out: its MIME [type], its [length] as it is handed over, [lengthNow] as it is while it is sent
 * (0 for a file that is gone), and [open], which reads it from a byte on. Its stream may be closed by another thread while it
 * is read, which is to end a read that hangs.
 */
class CastFile(val type: String, val length: Long, val lengthNow: () -> Long, val open: (from: Long) -> InputStream) {
    init {
        require(isType(type)) { "not a type" }
    }

    companion object {
        /** Whether [type] can stand in a header. */
        fun isType(type: String): Boolean = type.isNotEmpty() && type.all { it in ' '..'~' }

        fun of(file: File, type: String): CastFile = CastFile(type, file.length(), file::length) { from -> FileInputStream(file).also { it.channel.position(from) } }
    }
}

/** Whether [other] is on this address's subnet of [prefix] bits. */
internal fun Inet4Address.holds(prefix: Int, other: InetAddress): Boolean =
    other is Inet4Address && BigInteger(1, address).xor(BigInteger(1, other.address)).shiftRight(32 - prefix).signum() == 0

/**
 * What was asked of a [SongServer] and its answer's [status]: the [kind] is the type's first word, image for a
 * cover and any other (audio, application) for a song, null for what it doesn't have; of the [headers] only the names, and of
 * the [range] asked for no more than a real one needs.
 */
data class CastRequest(val method: String, val kind: String?, val status: Int, val range: String?, val headers: List<String>)

/**
 * The small HTTP server a TV reads the phone's songs and covers from while KJB casts. It listens on [address] alone, on a
 * port Android picks, and gives out nothing but what [song] was handed, each at an address of 128 random bits
 * that dies with [forget] or the server. Anything else gets one and the same bare 404, and anyone but the TV, [onlyFrom], is
 * hung up on. Made off the main thread; [log] gets codes, kinds, sizes and counts, and what [told] says of who isn't the TV.
 *
 * What is handed out for a DLNA TV has an ending on its address, as some go by it; it is given to one that speaks HTTP/1.0 or
 * leaves the port out of its Host too, and with the headers of DLNA where it asks for them. Such an address is no secret, as
 * the TV tells it to whoever asks there: [onlyFrom] alone guards the song.
 */
class SongServer(
    private val address: Inet4Address,
    private val onlyFrom: Inet4Address,
    private val draw: (image: ByteArray) -> ByteArray? = { AndroidImageCodec.jpeg(it, COVER_SIDE, COVER_QUALITY) },
    private val clock: () -> Long = System::nanoTime,
    private val asked: (CastRequest) -> Unit = {},
    private val networkOf: (InetAddress) -> NetworkInterface? = NetworkInterface::getByInetAddress,
    private val log: (String) -> Unit,
) : Closeable {
    private val listening: ServerSocket
    private val host: String
    private val files = ConcurrentHashMap<String, Served>()
    private val random = SecureRandom()

    /** Guarded by itself, as is [closed]. */
    private val connections = HashSet<Connection>()
    private var closed = false

    /** Threads that serve, with those a song that hangs still holds after its connection was cut. */
    private val serving = AtomicInteger()

    /** Strangers hung up on, and connections beyond [MAX_THREADS], since [countedAt], when they were last logged: the listening thread's own. */
    private var strangers = 0
    private var beyond = 0
    private var countedAt = clock() - nanos(COUNT_MS)

    /** When a song or cover was last handed out, on [clock]: which of them the TV plays isn't known here. */
    @Volatile
    private var handedAt: Long? = null

    internal val port: Int get() = listening.localPort

    init {
        require(!address.isAnyLocalAddress) { "one address, never all" }
        listening = ServerSocket(0, BACKLOG, address).apply { soTimeout = LOOK_MS }
        host = "${address.hostAddress}:$port"
        thread(isDaemon = true, name = "cast server") { listen() }
    }

    private class Served(val file: CastFile, val dlna: Boolean)

    /** The address [file], a song or a [cover], is read at from now on; for a DLNA TV it ends in [ending], ".mp3" say, or in nothing where that is "". */
    fun song(file: CastFile, ending: String? = null): String {
        val path = "/" + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(RANDOM_BYTES).also(random::nextBytes)) + ending.orEmpty()
        synchronized(connections) { if (!closed) files[path] = Served(file, dlna = ending != null) }
        handedAt = clock()
        return "http://$host$path"
    }

    /** The cover [image] for [song] to hand out, drawn anew so nothing else its file holds goes along; null when it is no picture. Blocking. */
    fun cover(image: ByteArray): CastFile? = draw(image)?.let { jpeg ->
        CastFile("image/jpeg", jpeg.size.toLong(), { jpeg.size.toLong() }) { from -> ByteArrayInputStream(jpeg, from.toInt(), jpeg.size - from.toInt()) }
    }

    /**
     * Takes back what [song] gave this [url] for: it is no longer there, and what is being sent of it ends. Only the last bytes
     * of an answer already written whole, on a connection that goes on, still reach the TV.
     */
    fun forget(url: String) {
        val path = url.removePrefix("http://$host")
        files.remove(path)
        // One that goes on to its next song between the two is cut there, and the TV asks again: microseconds, so no lock for it.
        cut(synchronized(connections) { connections.filter { it.path == path } })
    }

    /** Ends every connection at once; no address works any more. */
    override fun close() {
        val left = synchronized(connections) {
            closed = true
            files.clear()
            connections.toList()
        }
        listening.close()
        cut(left)
    }

    /**
     * Ends [some] at once, dropping what the TV has not taken yet. Their places and songs go here, not with their threads,
     * which a song that hangs may keep; the sockets go first, so nothing read after that is sent.
     */
    private fun cut(some: List<Connection>) {
        synchronized(connections) { connections -= some.toSet() }
        some.forEach(Connection::hangUp)
        some.mapNotNull { it.body }.forEach { song ->
            // A thread for each: a close may hang too, and is to hold up nobody.
            thread(isDaemon = true, name = "cast close") {
                try {
                    song.close()
                } catch (_: Exception) {
                    // Whatever a content provider throws: the thread that reads it lets go of it as well.
                }
            }
        }
    }

    private fun listen() {
        while (!listening.isClosed) {
            try {
                take(listening.accept())
            } catch (_: SocketTimeoutException) {
                // Nobody new: time to look at the limits.
            } catch (e: IOException) {
                if (listening.isClosed) return
                log("cast: no connection taken, ${e.javaClass.simpleName}")
                Thread.sleep(LOOK_MS.toLong())
            }
            cut(synchronized(connections) { connections.filter { clock() - it.deadline > 0 } })
            if (strangers + beyond > 0 && clock() - countedAt >= nanos(COUNT_MS)) {
                log("cast: strangers hung up on: $strangers, connections beyond $MAX_THREADS threads: $beyond")
                strangers = 0
                beyond = 0
                countedAt = clock()
            }
        }
    }

    private fun take(socket: Socket) {
        if (socket.inetAddress != onlyFrom) {
            socket.close()
            // The listening thread's own time: no more of it than a few a minute.
            if (strangers++ < STRANGERS_TOLD) log("cast: hung up on ${told(socket.inetAddress)}")
            return
        }
        if (serving.get() >= MAX_THREADS) {
            beyond++
            return socket.close()
        }
        val connection = Connection(socket)
        val stillest = synchronized(connections) {
            if (closed) return socket.close()
            val now = clock()
            val one = if (connections.size < MAX_CONNECTIONS) null else connections.maxByOrNull { now - it.movedAt }
            connections += connection
            one
        }
        if (stillest != null) {
            cut(listOf(stillest))
            log("cast: the connection that stood still longest made room")
        }
        serving.incrementAndGet()
        thread(isDaemon = true, name = "cast connection") { connection.serve() }
    }

    /** What the log may know of the one at [from], who isn't the TV: never the address. */
    internal fun told(from: InetAddress): String {
        val (own, near) = try {
            (networkOf(from) != null) to
                networkOf(address)?.interfaceAddresses?.firstOrNull { it.address == address }?.let { address.holds(it.networkPrefixLength.toInt(), from) }
        } catch (e: Exception) {
            // Whatever the phone's list of networks throws: this is for the log alone, and the thread that listens goes on.
            return "an unknown one, networks not read, ${e.javaClass.simpleName}"
        }
        return listOf(
            "IPv4",
            when (near) {
                true -> "same network"
                false -> "another network"
                null -> "unknown network"
            },
            if (own) "the phone's own address" else "not the phone's own address",
            handedAt?.let { "${TimeUnit.NANOSECONDS.toMillis(clock() - it)} ms after the last hand-out" } ?: "nothing handed out yet",
        ).joinToString()
    }

    private fun nanos(ms: Long): Long = TimeUnit.MILLISECONDS.toNanos(ms)

    private inner class Connection(private val socket: Socket) {
        /** When this connection last got on, on [clock]. */
        @Volatile
        var movedAt = clock()
            private set

        /** When it is cut unless it gets on: java.net has no limit of its own for a write. */
        @Volatile
        var deadline = movedAt + nanos(HEAD_MS)
            private set

        /** What is being answered, for [forget], and the song read for it, for [cut]. */
        @Volatile
        var path: String? = null
            private set

        @Volatile
        var body: InputStream? = null
            private set

        /** What came of the next request, [held] bytes of it. */
        private val head = ByteArray(HEAD_BYTES)
        private var held = 0

        /** Between two requests, none of the next one here yet. */
        private var resting = false

        fun serve() {
            try {
                socket.use {
                    it.tcpNoDelay = true
                    // Left to itself it grows to megabytes, and a TV that reads slowly looks like one that stands still.
                    it.sendBufferSize = SEND_BYTES
                    var next = request()
                    while (next != null && answer(next)) {
                        path = null
                        body = null
                        resting = held == 0
                        moved(if (resting) STILL_MS else HEAD_MS)
                        next = request()
                    }
                }
            } catch (e: Exception) {
                // The TV left, a limit cut it, or the song can't be read any more: this connection's end, not the app's.
                log("cast: connection ended, ${e.javaClass.simpleName}")
            } finally {
                synchronized(connections) { connections -= this }
                serving.decrementAndGet()
            }
        }

        fun hangUp() = try {
            socket.setSoLinger(true, 0)
            socket.close()
        } catch (_: IOException) {
            // It has ended by itself.
        }

        /** It got on, and has [ms] to do so again. */
        private fun moved(ms: Long) {
            movedAt = clock()
            deadline = movedAt + nanos(ms)
        }

        /** The next request's head, empty when it is longer than a head may be; null when the TV hung up. */
        private fun request(): String? {
            while (true) {
                val text = String(head, 0, held, Charsets.ISO_8859_1)
                val end = text.indexOf(END)
                if (end >= 0) {
                    head.copyInto(head, 0, end + END.length, held)
                    held -= end + END.length
                    return text.substring(0, end)
                }
                if (held == head.size) return ""
                val count = socket.getInputStream().read(head, held, head.size - held)
                if (count < 0) return null
                if (resting) moved(HEAD_MS)
                resting = false
                held += count
            }
        }

        /** Answers the request with this [head]; false when the connection ends with it: refused, or the last one asked for, its [end] waited for. */
        private fun answer(head: String): Boolean {
            moved(STILL_MS)
            val lines = head.split("\r\n")
            val (method, path, version) = REQUEST.matchEntire(lines[0])?.destructured ?: return refuse("other", emptyList())
            val old = version == "1.0"
            val headers = lines.drop(1).map { line ->
                val (name, value) = HEADER.matchEntire(line)?.destructured ?: return refuse(method, emptyList())
                name to value.trim(' ', '\t')
            }
            fun values(name: String) = headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }

            // Said before it is looked up: forget either has it gone from the files or finds it here.
            this.path = path
            val served = files[path] ?: return refuse(method, headers)
            val file = served.file
            // The Host as handed out: a page in someone's browser that gives its own name the phone's address gets nothing.
            val hosts = values("Host")
            if (hosts != listOf(host) && !(served.dlna && (hosts == listOf(address.hostAddress) || old && hosts.isEmpty()))) return refuse(method, headers)
            if (old && !served.dlna) return refuse(method, headers)
            if (values("Content-Length").any { it != "0" } || values("Transfer-Encoding").isNotEmpty()) return refuse(method, headers)
            val ranges = values("Range")
            val range = if (method == "GET") ranges.singleOrNull()?.let { rangeOf(it, file.length) } else null
            val song = try {
                file.open(range?.first?.takeIf { it < file.length } ?: 0)
            } catch (e: Exception) {
                // A song deleted since, or whatever a content provider throws.
                log("cast: not opened, ${e.javaClass.simpleName}")
                return refuse(method, headers)
            }
            body = song
            // HTTP/1.0 reads to the end of the connection.
            val last = old || values("Connection").any { words -> words.split(',').any { it.trim().equals("close", ignoreCase = true) } }
            song.use {
                if (file.lengthNow() != file.length) return refuse(method, headers)
                val status = if (range == null) 200 else if (range.isEmpty()) 416 else 206
                val size = if (range == null) file.length else if (range.isEmpty()) 0 else range.last - range.first + 1
                val kind = file.type.substringBefore('/')
                tell(method, kind, status, headers)
                log("cast: $method $kind $status, $size bytes${if (last) ", last" else ""}")
                write(
                    listOfNotNull(
                        "HTTP/1.1 " + when (status) {
                            200 -> "200 OK"
                            206 -> "206 Partial Content"
                            else -> "416 Range Not Satisfiable"
                        },
                        "Content-Type: ${file.type}",
                        "Content-Length: $size",
                        range?.let { "Content-Range: bytes ${if (it.isEmpty()) "*" else "${it.first}-${it.last}"}/${file.length}" },
                        "Accept-Ranges: bytes",
                        "Cache-Control: no-store",
                        "Access-Control-Allow-Origin: *",
                        values("transferMode.dlna.org").firstOrNull()?.takeIf { served.dlna }?.let { asked ->
                            "transferMode.dlna.org: ${asked.takeIf(DLNA_MODES::contains) ?: if (kind == "image") "Interactive" else "Streaming"}"
                        },
                        if (served.dlna && values("getcontentFeatures.dlna.org") == listOf("1")) "contentFeatures.dlna.org: ${if (kind == "image") DLNA_COVER else DLNA_SONG}" else null,
                        if (last) "Connection: close" else null,
                    ).joinToString("\r\n", postfix = END),
                )
                if (method == "GET") send(file, song, size)
            }
            if (last) end()
            return !last
        }

        /** Waits, after the last answer, till the TV hangs up: its end may still be in the send buffer, where only a connection held here can be cut. */
        private fun end() {
            socket.shutdownOutput()
            moved(STILL_MS)
            while (socket.getInputStream().read(head) >= 0) {
                // Whatever is still asked gets no answer.
            }
        }

        private fun send(file: CastFile, song: InputStream, size: Long) {
            val chunk = ByteArray(CHUNK_BYTES)
            var left = size
            while (left > 0) {
                // Another length is another song: its bytes don't belong behind the ones sent.
                if (file.lengthNow() != file.length) throw IOException("the song changed")
                val count = song.read(chunk, 0, minOf(left, chunk.size.toLong()).toInt())
                if (count < 0) throw IOException("the song ended early")
                moved(STILL_MS)
                socket.getOutputStream().write(chunk, 0, count)
                left -= count
            }
        }

        private fun write(text: String) = socket.getOutputStream().write(text.toByteArray(Charsets.ISO_8859_1))

        private fun refuse(method: String, headers: List<Pair<String, String>>): Boolean {
            tell(method, null, 404, headers)
            log("cast: 404")
            write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close$END")
            return false
        }

        private fun tell(method: String, kind: String?, status: Int, headers: List<Pair<String, String>>) =
            asked(CastRequest(method, kind, status, headers.firstOrNull { it.first.equals("Range", ignoreCase = true) }?.second?.take(RANGE_CHARS), headers.map { it.first }))
    }

    private companion object {
        const val MAX_CONNECTIONS = 8
        const val MAX_THREADS = 2 * MAX_CONNECTIONS

        /** Connections that may wait to be taken: more than a stranger fills in passing. */
        const val BACKLOG = 50
        const val RANDOM_BYTES = 16
        const val CHUNK_BYTES = 64 * 1024
        const val SEND_BYTES = 256 * 1024
        const val RANGE_CHARS = 64

        /** A request's head: its most bytes, and the time it has to arrive in all. */
        const val HEAD_BYTES = 8 * 1024
        const val HEAD_MS = 5_000L

        /**
         * How long a connection may stand still, as a paused TV's does. The same between two requests: a song's end is still in
         * the phone's send buffer when its last byte is written, and a cut drops it.
         */
        const val STILL_MS = 600_000L

        /** How often the limits are looked at, and the strangers' number logged at most. */
        const val LOOK_MS = 500
        const val COUNT_MS = 60_000L

        /** Of how many strangers the log says more than their number, between two counts. */
        const val STRANGERS_TOLD = 5

        /** A TV shows pictures up to 1280 x 720 (Google's Cast docs), so no side is longer than 720. */
        const val COVER_SIDE = 720
        const val COVER_QUALITY = 90

        const val END = "\r\n\r\n"

        /** What the DLNA rules want said: jumps by bytes work (OP=01), sent as it is (CI=0), and a song is streamed, a cover fetched while somebody waits (the flags). */
        const val DLNA_SONG = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        const val DLNA_COVER = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=00900000000000000000000000000000"
        val DLNA_MODES = setOf("Streaming", "Interactive", "Background")

        /** Only what the server answers; every other method is refused like an unknown address. */
        val REQUEST = Regex("""(GET|HEAD) (\S+) HTTP/(1\.[01])""")

        /** RFC 9110: a name is a token right before its colon, a value has no control characters. */
        val HEADER = Regex("""([!#$%&'*+.^_`|~0-9A-Za-z-]+):([\t -~\u0080-\u00FF]*)""")

        val RANGE = Regex("""bytes=(\d*)-(\d*)""", RegexOption.IGNORE_CASE)

        /**
         * The bytes [range] asks for of a song of [length]: empty when it has none of them, null when the header is broken
         * or asks for several ranges, which RFC 9110 lets a server answer with the whole song.
         */
        fun rangeOf(range: String, length: Long): LongRange? {
            val (from, to) = RANGE.matchEntire(range)?.destructured ?: return null
            // More digits than a Long has: past any song's end.
            fun number(digits: String) = digits.toLongOrNull() ?: Long.MAX_VALUE
            return when {
                from.isEmpty() && to.isEmpty() -> null
                from.isEmpty() -> maxOf(0, length - number(to)) until length
                to.isNotEmpty() && number(to) < number(from) -> null
                else -> number(from)..minOf(number(to), length - 1)
            }
        }
    }
}
