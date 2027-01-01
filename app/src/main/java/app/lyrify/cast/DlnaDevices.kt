package app.lyrify.cast

import app.lyrify.backup.ImportFormats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * A service of a player: its [type], the place it is told what to do at ([control]), and the [actions] it says it knows,
 * null where it doesn't say.
 */
class DlnaService(val type: String, val control: DlnaPlace, private val actions: Set<String>?) {
    /** False only when the service says so: one that says nothing is asked. */
    fun can(action: String): Boolean = actions?.contains(action) != false

    /** True only when the service says so. */
    fun offers(action: String): Boolean = actions?.contains(action) == true
}

/**
 * A TV or speaker at [address] that plays a song it is given the address of. Its [name], [maker] and [model] are its own
 * words, cleaned and shortened for the screen, null where it has none; none of them goes to a log, nor its [id].
 */
class DlnaDevice(
    val address: Inet4Address,
    /** Some change it at each start, and some made alike all have the same. */
    val id: String?,
    val name: String?,
    val maker: String?,
    val model: String?,
    val transport: DlnaService,
    val rendering: DlnaService?,
    val connections: DlnaService?,
    private val seekModes: Set<String>?,
    /** Its loudest volume; the quietest is 0. */
    val loudest: Int,
) {
    val pauses: Boolean get() = transport.can("Pause")

    /** Whether a song can be moved to a time in it. */
    val jumps: Boolean get() = transport.can("Seek") && seekModes?.contains("REL_TIME") != false
    val hasVolume: Boolean get() = rendering?.can("SetVolume") == true
    val tellsMute: Boolean get() = rendering?.offers("GetMute") == true
    val unmutes: Boolean get() = rendering?.offers("SetMute") == true

    /** Whether [other] is this very player, answering once more from another place of its own. One address may have several players. */
    fun isAlso(other: DlnaDevice): Boolean =
        address == other.address && if (id != null && other.id != null) id == other.id else isLike(other) && name == other.name

    /** Whether [other] is at this address and of this make. */
    fun isLike(other: DlnaDevice): Boolean = address == other.address && maker == other.maker && model == other.model
}

/** The one of these that [was] is by now, by its address and model; of several, the one that still has its id or its name. */
fun List<DlnaDevice>.again(was: DlnaDevice): DlnaDevice? =
    filter(was::isLike).maxByOrNull { (if (it.id != null && it.id == was.id) 2 else 0) + (if (it.name == was.name) 1 else 0) }

/** Where devices at home listen for a search. */
private val SSDP = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(239.toByte(), 255.toByte(), 255.toByte(), 250.toByte())), 1900)

/**
 * The players on the subnet of [prefix] bits of the phone's address [own], each time another is found; none at first. It
 * is over after [collectMs] and the last description, or with whoever collects it. One that answers nonsense is left out
 * alone. [bind] ties the search to the phone's network, as [http]'s sockets are; [log] gets counts and codes.
 */
fun dlnaDevices(
    own: Inet4Address,
    prefix: Int,
    http: DlnaHttp,
    bind: (DatagramSocket) -> Unit,
    to: InetSocketAddress = SSDP,
    collectMs: Long = 8_000,
    log: (String) -> Unit,
): Flow<List<DlnaDevice>> = channelFlow {
    require(prefix in 1..32) { "no subnet" }
    try {
        search(own, prefix, bind, to, collectMs, log) { place ->
            launch {
                try {
                    val device = describe(http, place)
                    log("cast: a player found, pause ${device.pauses}, jumps ${device.jumps}, volume ${device.hasVolume}")
                    send(device)
                } catch (e: IOException) {
                    log("cast: a player not read, ${e.inShort}")
                }
            }
        }
    } catch (e: IOException) {
        log("cast: the search broke off, ${e.inShort}")
    }
}.runningFold(emptyList<DlnaDevice>()) { all, one -> if (all.any(one::isAlso)) all else all + one }.distinctUntilChanged().flowOn(Dispatchers.IO)

/**
 * Asks for players three times and once for everything, as some answer only to that, and tells each place where a player
 * describes itself once. Only an address at home may answer, and only for itself. Blocking, but for never long.
 */
private fun CoroutineScope.search(
    own: Inet4Address,
    prefix: Int,
    bind: (DatagramSocket) -> Unit,
    to: InetSocketAddress,
    collectMs: Long,
    log: (String) -> Unit,
    found: (DlnaPlace) -> Unit,
) = MulticastSocket(InetSocketAddress(own, 0)).use { socket ->
    bind(socket)
    NetworkInterface.getByInetAddress(own)?.let { socket.networkInterface = it }
    socket.timeToLive = 2
    socket.soTimeout = 100
    val asks = ArrayDeque(listOf(0 to ASKED, 12 to "ssdp:all", 25 to ASKED, 60 to ASKED))
    val packet = DatagramPacket(ByteArray(8 * 1024), 8 * 1024)
    val places = HashSet<DlnaPlace>()
    var refused = 0
    val began = System.nanoTime()
    while (true) {
        ensureActive()
        val percent = (System.nanoTime() - began) / 10_000 / collectMs
        if (percent >= 100) break
        if (asks.isNotEmpty() && percent >= asks.first().first) {
            val text = "M-SEARCH * HTTP/1.1\r\nHOST: ${to.address.hostAddress}:${to.port}\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: ${asks.removeFirst().second}\r\n\r\n".toByteArray()
            socket.send(DatagramPacket(text, text.size, to))
        }
        packet.length = packet.data.size
        try {
            socket.receive(packet)
        } catch (_: SocketTimeoutException) {
            continue
        }
        val lines = String(packet.data, 0, packet.length, Charsets.ISO_8859_1).split("\r\n", "\n")
        fun field(name: String) = lines.firstOrNull { it.substringBefore(':').trim().equals(name, ignoreCase = true) }?.substringAfter(':')?.trim().orEmpty()
        // Everything at home answers the ask for everything: what is no player is left alone. Some say it in the USN only.
        if (!lines[0].startsWith("HTTP/1.") || PLAYERS.none { it in field("ST") || it in field("USN") }) continue
        val place = (packet.address as? Inet4Address)?.takeIf { isAtHome(own, prefix, it) }?.let { placeOf(field("LOCATION"), it) }
        if (place == null) {
            refused++
        } else if (place !in places && places.size < MAX_PLACES && places.count { it.host == place.host } < MAX_PLACES_OF_ONE) {
            places += place
            found(place)
        }
    }
    log("cast: searched, ${places.size} answers of players, $refused refused")
}

/** Whether [other] can be a device at home for a phone at [own]: a private address on its subnet of [prefix] bits that isn't the phone's. A loopback [own] is a test's. */
internal fun isAtHome(own: Inet4Address, prefix: Int, other: Inet4Address): Boolean =
    own.holds(prefix, other) && (own.isLoopbackAddress || other != own && (other.isSiteLocalAddress || other.isLinkLocalAddress))

/** The player described at [place], with what its services can do; throws [IOException]. */
private suspend fun describe(http: DlnaHttp, place: DlnaPlace): DlnaDevice {
    val root = read(http, place)
    val base = root.child("URLBase")?.let { placeOf(it.text, place.host) } ?: place
    val top = root.child("device") ?: throw DlnaFailure(DlnaWhy.NO_PLAYER)
    fun DlnaXml.service(kind: String) = child("serviceList")?.children?.firstOrNull { it.child("serviceType")?.text?.let(SERVICE::matchEntire)?.groupValues?.get(1) == kind }
    // The player may be a part of a bigger device.
    val device = (listOf(top) + top.all("device")).firstOrNull { it.service("AVTransport") != null } ?: throw DlnaFailure(DlnaWhy.NO_PLAYER)
    suspend fun abilities(kind: String): DlnaXml? = device.service(kind)?.child("SCPDURL")?.let { placeOf(it.text, place.host, base) }?.let { own ->
        try {
            read(http, own)
        } catch (_: IOException) {
            // It is asked then, and says no itself.
            null
        }
    }
    fun service(kind: String, abilities: DlnaXml?): DlnaService? = device.service(kind)?.let { service ->
        DlnaService(
            service.child("serviceType")?.text.orEmpty(),
            service.child("controlURL")?.let { placeOf(it.text, place.host, base) } ?: return null,
            abilities?.all("action")?.mapNotNull { it.child("name")?.text }?.toSet()?.ifEmpty { null },
        )
    }
    fun DlnaXml?.variable(name: String) = this?.all("stateVariable")?.firstOrNull { it.child("name")?.text == name }
    fun words(name: String) = ImportFormats.clean(device.child(name)?.text?.replace(INVISIBLE, ""), MAX_NAME_CHARS)
    val transport = abilities("AVTransport")
    val rendering = abilities("RenderingControl")
    return DlnaDevice(
        place.host,
        words("UDN"),
        words("friendlyName"),
        words("manufacturer"),
        words("modelName"),
        service("AVTransport", transport)?.takeIf { it.can("SetAVTransportURI") } ?: throw DlnaFailure(DlnaWhy.NO_PLAYER),
        service("RenderingControl", rendering),
        service("ConnectionManager", null),
        transport.variable("A_ARG_TYPE_SeekMode")?.all("allowedValue")?.map { it.text }?.toSet()?.ifEmpty { null },
        rendering.variable("Volume")?.child("allowedValueRange")?.child("maximum")?.text?.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(MAX_LOUDEST) ?: 100,
    )
}

private suspend fun read(http: DlnaHttp, place: DlnaPlace): DlnaXml {
    val answer = http.ask(place)
    if (answer.status != 200) throw DlnaFailure(DlnaWhy.STATUS, answer.status)
    return DlnaXml.of(String(answer.body))
}

private const val ASKED = "urn:schemas-upnp-org:device:MediaRenderer:1"

/** What a player says it is, in any version. */
private val PLAYERS = listOf(":device:MediaRenderer:", ":service:AVTransport:")

/** Whole, as it goes into a header. */
private val SERVICE = Regex("""urn:schemas-upnp-org:service:(AVTransport|RenderingControl|ConnectionManager):\d{1,2}""")
private const val MAX_PLACES = 32
private const val MAX_PLACES_OF_ONE = 8


/** UPnP asks for fewer than 64 characters. */
private const val MAX_NAME_CHARS = 64

/** With them two names could look the same, or one like none. */
private val INVISIBLE = Regex("""[\p{Cf}\u115F\u2800\u3164]""")
private const val MAX_LOUDEST = 1_000
