package app.lyrify.cast

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A DLNA TV in the room, with the way to it: found and described as [PretendTv] is, but its songs play and end by [clock],
 * its remote and other phones reach it, and it goes out of reach and comes back. With [reads] it fetches each song and
 * cover from the phone, as an old TV asks.
 */
internal class RoomTv(
    private val clock: () -> Long,
    id: String = "uuid:made-up",
    jumps: Boolean = true,
    pauses: Boolean = true,
    volumes: Boolean = true,
    loudest: Int = 60,
    private val mute: Set<String>? = emptySet(),
    private val reads: Boolean = false,
) : DlnaSide, Closeable {
    private val listening = ServerSocket(0, 50, LOOPBACK)
    private val shown = PretendTv(id, pause = pauses, volumes = volumes, mute = mute, jumps = jumps, loudest = "$loudest", control = "http://127.0.0.1:${listening.localPort}/room")
    private val lock = Any()
    private var state = "NO_MEDIA_PRESENT"
    private var url = ""
    private var lengthMs = 0L
    private var placeMs = 0L
    private var since = 0L

    /** What it is told to do, but for the questions; the titles that began to sound, in their order; and those of them that played to their end. */
    val asked = CopyOnWriteArrayList<String>()
    val heard = CopyOnWriteArrayList<String>()
    val ended = CopyOnWriteArrayList<String>()

    /** What it read from the phone: the address's ending and the type. */
    val got = CopyOnWriteArrayList<Pair<String, String?>>()

    @Volatile
    var title = ""
        private set

    @Volatile
    var volume = 30

    /** Whether it is muted, the word it has for that, whether it says that its volume is 0 then, and how often it was asked. */
    @Volatile
    var muted = false

    @Volatile
    var mutedAs: (Boolean) -> String = { if (it) "1" else "0" }

    @Volatile
    var zeroes = false
    val muteLooks = AtomicInteger()

    /** How long it takes to follow a new volume. */
    @Volatile
    var volumeMs = 0L
    private val coming = CopyOnWriteArrayList<Pair<Long, Int>>()

    /** How often it was told or asked anything. */
    val calls = AtomicInteger()

    /** Where they came from, and the addresses of the songs and covers it was given. */
    val from = CopyOnWriteArraySet<InetAddress>()
    val given = CopyOnWriteArrayList<String>()
    val searchedAt get() = shown.searchedAt

    /** How often it was asked how it stands. */
    val looks = AtomicInteger()

    /** Out of reach: it plays on, but nobody gets a word from it. */
    @Volatile
    var off = false

    /** What it answers only once somebody at the TV said yes. */
    @Volatile
    var holds = emptySet<String>()

    /** Of what it held it does the oldest last. */
    @Volatile
    var stubborn = false
    private val held = AtomicInteger()

    /** The phone's connections, and how many of them wait because the TV has them wait. */
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val kept = AtomicInteger()

    /** A word is on its way between the phone and the TV: how long that takes is the machine's doing, not the TV's. */
    val busy: Boolean
        get() {
            sockets.removeIf(Socket::isClosed)
            return sockets.size > kept.get()
        }

    /** A question of the phone's still waits for its answer, held or not: the phone gives one up in real time, which the test's clock is ahead of. */
    val waitedFor: Boolean get() = sockets.any { !it.isClosed }

    /** How long it takes to answer anything. */
    @Volatile
    var answerMs = 0L

    /** What it does and answers only 3 s later, the next time. */
    @Volatile
    var slow: String? = null

    /** What it says it did and didn't. */
    @Volatile
    var ignores = emptySet<String>()

    /** It plays on by itself when it is moved while paused. */
    @Volatile
    var wakes = false

    /** What it says of itself in place of how it stands, and whether it speaks of an error. */
    @Volatile
    var says: String? = null

    @Volatile
    var errs = false

    /** Whether it tells where in a song it is, and which one that is. */
    @Volatile
    var tells = true

    @Volatile
    var names = true

    /** It plays a song again by itself once that is over. */
    @Volatile
    var repeats = false

    /** The error it answers a command with, by the song's title. */
    @Volatile
    var refuses: (action: String, title: String) -> Int? = { _, _ -> null }

    /** Whether the phone is on the TV's Wi-Fi. */
    val wifi = MutableStateFlow(true)

    init {
        thread(isDaemon = true, name = "room TV") {
            try {
                while (true) listening.accept().let { socket ->
                    from += socket.inetAddress
                    thread(isDaemon = true) { socket.use(::serve) }
                }
            } catch (_: IOException) {
                // Closed.
            }
        }
    }

    val aloud: Boolean get() = now { state == "PLAYING" }
    val stands: String get() = now { state }
    val positionMs: Long get() = now { placeMs }

    /** As the list of TVs has it. */
    val device: DlnaDevice by lazy { runBlocking { search(net()).first { it.isNotEmpty() }.single() } }

    override fun net() = DlnaNet(LOOPBACK, 8, vpn = false, socket = { Socket().also(sockets::add) }, bind = {})

    override fun search(net: DlnaNet): Flow<List<DlnaDevice>> =
        if (off) flowOf(emptyList()) else dlnaDevices(net.address, net.prefix, DlnaHttp(net.socket), net.bind, shown.searchedAt, collectMs = 500, log = {})

    override fun near(): Flow<Boolean> = wifi

    /** Somebody at the TV, with its remote. */
    fun remote(button: String) = now { press(button) }

    /** Somebody at the TV has the song go to [ms]. */
    fun skip(ms: Long) = now { placeMs = ms }

    /** Somebody else's music, from another phone. */
    fun take() = now {
        url = "http://10.0.0.9/kit.mp3"
        title = "Kit's"
        lengthMs = 600_000
        placeMs = 0
        press("Play")
    }

    /** What it had is gone, as after a long pause. */
    fun forget() = now {
        url = ""
        placeMs = 0
        state = "NO_MEDIA_PRESENT"
    }

    override fun close() {
        listening.close()
        shown.close()
    }

    private fun <T> now(run: () -> T): T = synchronized(lock) {
        val now = clock()
        if (state == "PLAYING") placeMs += now - since
        since = now
        if (state == "PLAYING" && placeMs >= lengthMs) {
            if (repeats) heard += title else state = "STOPPED"
            placeMs = 0
            ended += title
        }
        run()
    }

    private fun press(button: String) {
        when (button) {
            "Play" -> if (state != "PLAYING" && url.isNotEmpty()) {
                if (state != "PAUSED_PLAYBACK") heard += title
                state = "PLAYING"
            }
            "Pause" -> if (state == "PLAYING") state = "PAUSED_PLAYBACK"
            "Stop" -> if (state != "NO_MEDIA_PRESENT") {
                state = "STOPPED"
                placeMs = 0
            }
        }
    }

    private fun serve(socket: Socket) {
        try {
            if (off) return
            val head = socket.getInputStream().head()
            val body = String(socket.getInputStream().readNBytes(Regex("""(?i)content-length: (\d+)""").find(head)!!.groupValues[1].toInt()))
            val action = Regex("""(?i)soapaction: "[^"#]*#(\w+)"""").find(head)!!.groupValues[1]
            val said = DlnaXml.of(body).child("Body")!!.child(action)!!
            val meta = said.child("CurrentURIMetaData")?.text
            calls.incrementAndGet()
            if (action == "GetTransportInfo") looks.incrementAndGet()
            if (action == "GetMute") muteLooks.incrementAndGet()
            if (!action.startsWith("Get")) asked += action
            if (action in holds) {
                val number = held.incrementAndGet()
                keep { action in holds }
                Thread.sleep(50L * if (stubborn) held.get() - number else number - 1)
            }
            val lateMs = if (action == slow) 3_000 else answerMs
            if (action == slow) slow = null
            val from = clock()
            keep { clock() - from < lateMs }
            if (off) return
            val code = refuses(action, meta?.let(::titleOf) ?: title)
            if (code != null) return socket.fault(code)
            if (action in ignores) return socket.done(action)
            if ("Mute" in action && mute?.contains(action) != true) return socket.fault(401)
            when (action) {
                "SetAVTransportURI" -> {
                    val song = DlnaXml.of(checkNotNull(meta))
                    val files = listOf(song.all("res"), song.all("albumArtURI")).flatten().map { it.text }
                    given += files
                    val read = !reads || files.all(::fetch)
                    if (!read) return socket.fault(716)
                    now {
                        url = song.all("res").single().text
                        title = titleOf(meta)
                        lengthMs = DlnaPlayer.millis(Regex("""duration="([^"]+)"""").find(meta)!!.groupValues[1])!!
                        placeMs = 0
                        state = "STOPPED"
                    }
                    socket.done(action)
                }
                "Play", "Pause", "Stop" -> now { press(action) }.let { socket.done(action) }
                "Seek" -> now {
                    placeMs = DlnaPlayer.millis(said.child("Target")!!.text)!!
                    if (wakes) press("Play")
                }.let { socket.done(action) }
                "GetTransportInfo" -> socket.done(action, "CurrentTransportState" to (says ?: stands), "CurrentTransportStatus" to if (errs) "ERROR_OCCURRED" else "OK")
                "GetPositionInfo" -> now { url to DlnaPlayer.clock(placeMs) }.let { (song, place) -> socket.done(action, "TrackURI" to if (names) song else "NOT_IMPLEMENTED", "RelTime" to if (tells) place else "NOT_IMPLEMENTED") }
                "GetVolume" -> {
                    coming.filter { it.first <= clock() }.forEach {
                        volume = it.second
                        coming -= it
                    }
                    socket.done(action, "CurrentVolume" to "${if (muted && zeroes) 0 else volume}")
                }
                "SetVolume" -> {
                    val wanted = said.child("DesiredVolume")!!.text.toInt()
                    if (volumeMs == 0L) volume = wanted else coming += clock() + volumeMs to wanted
                    socket.done(action)
                }
                "GetMute" -> socket.done(action, "CurrentMute" to mutedAs(muted))
                "SetMute" -> {
                    muted = said.child("DesiredMute")!!.text != "0"
                    socket.done(action)
                }
                else -> socket.fault(401)
            }
        } catch (_: IOException) {
            // The phone hung up.
        }
    }

    private fun keep(waits: () -> Boolean) {
        kept.incrementAndGet()
        while (waits() && !off) Thread.sleep(2)
        kept.decrementAndGet()
    }

    private fun titleOf(meta: String) = DlnaXml.of(meta).all("title").single().text

    /** Whether the phone gives what is at [address], asked as an old TV asks. */
    private fun fetch(address: String): Boolean = Socket(URI(address).host, URI(address).port).use { socket ->
        socket.getOutputStream().write("GET ${URI(address).path} HTTP/1.0\r\nHost: ${URI(address).host}\r\n\r\n".toByteArray())
        val head = socket.getInputStream().head()
        got += address.substringAfterLast('.') to Regex("""Content-Type: (\S+)""").find(head)?.groupValues?.get(1)
        " 200 " in head.lines()[0] && socket.getInputStream().readBytes().isNotEmpty()
    }

    private fun InputStream.head(): String {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(read().also { if (it < 0) throw IOException("ended") }.toChar())
        return head.toString()
    }

    private fun Socket.done(action: String, vararg values: Pair<String, String>) =
        answer(200, "<${action}Response>${values.joinToString("") { (name, value) -> "<$name>$value</$name>" }}</${action}Response>")

    private fun Socket.fault(code: Int) = answer(500, "<Fault><detail><UPnPError><errorCode>$code</errorCode></UPnPError></detail></Fault>")

    private fun Socket.answer(status: Int, inside: String) {
        val body = "<Envelope><Body>$inside</Body></Envelope>".toByteArray()
        getOutputStream().write("HTTP/1.1 $status Said\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body)
    }
}
