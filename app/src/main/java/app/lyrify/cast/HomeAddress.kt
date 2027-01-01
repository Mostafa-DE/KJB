package app.lyrify.cast

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/** Wi-Fi or a cable, never a VPN: one over the Wi-Fi counts as Wi-Fi too, but its address is no place a TV reaches. */
private val AT_HOME: NetworkRequest = NetworkRequest.Builder()
    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    .build()

/** The phone's own IPv4 [address] on a [network]: the same address on another network is another place. */
data class Home(val network: Network, val address: Inet4Address)

/**
 * Where the TV at [onlyFrom] reaches the phone: its own address on its Wi-Fi or cable network, of several the one whose
 * subnet the TV is on, and each change of it. Null at first and while there is none. With no TV yet ([onlyFrom] null) any.
 */
fun homeAddress(phone: ConnectivityManager, onlyFrom: Inet4Address?, log: (String) -> Unit): Flow<Home?> = callbackFlow {
    val callback = object : ConnectivityManager.NetworkCallback() {
        private var links: Map<Network, List<LinkAddress>> = emptyMap()

        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = tell(links + (network to link.linkAddresses))

        override fun onLost(network: Network) = tell(links - network)

        private fun tell(now: Map<Network, List<LinkAddress>>) {
            links = now
            val own = now.flatMap { (network, all) -> all.filter { it.address is Inet4Address }.map { network to it } }
            val best = own.firstOrNull { (_, link) -> onlyFrom != null && link.holds(onlyFrom) } ?: own.firstOrNull()
            trySend(best?.let { (network, link) -> Home(network, link.address as Inet4Address) })
        }
    }
    // The callback only tells of networks there are.
    trySend(null)
    var refused = false
    while (true) {
        try {
            phone.registerNetworkCallback(AT_HOME, callback)
            break
        } catch (_: SecurityException) {
            // Some phones on Android 11 now and then refuse one (HuddleGraph).
            if (!refused) log("cast: the phone refused the network callback, asked again each minute")
            refused = true
            delay(60_000)
        }
    }
    if (refused) log("cast: the phone took the network callback")
    awaitClose { phone.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()

/** Whether [other] is on this IPv4 address's subnet. */
private fun LinkAddress.holds(other: Inet4Address): Boolean = (address as Inet4Address).holds(prefixLength, other)

/**
 * A [SongServer] for the TV at [onlyFrom] on the [homeAddress], another for each address and network: closed as soon as its
 * address or network is gone, or nobody collects this any more. Null at first and while there is none.
 *
 * A network that went for a moment comes back with another server, so on another port and with nothing in it: every song
 * and cover is handed out again. The phone's own hotspot is no network to Android, so casting doesn't start there.
 *
 * None for a TV at an address of the phone itself, whichever: every app on the phone could ask then. Who collects it takes
 * [onlyFrom] from the TV anew for every session; collects it anew when the TV's address changes, as the TV is a stranger
 * from then on; and stops when the session ends, or a server opens on the next Wi-Fi too.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun songServer(phone: ConnectivityManager, onlyFrom: Inet4Address, asked: (CastRequest) -> Unit = {}, log: (String) -> Unit): Flow<SongServer?> =
    homeAddress(phone, onlyFrom, log).transformLatest { home ->
        val server = try {
            // Loopback is an address of the phone's too, but for a home that is loopback itself: a test's.
            if (home != null && (onlyFrom == home.address || !home.address.isLoopbackAddress && (onlyFrom.isLoopbackAddress || NetworkInterface.getByInetAddress(onlyFrom) != null))) {
                log("cast: no server, the TV has the phone's own address")
                null
            } else {
                home?.let { SongServer(it.address, onlyFrom, asked = asked, log = log) }
            }
        } catch (e: IOException) {
            log("cast: no server, ${e.javaClass.simpleName}")
            null
        }
        server.use {
            emit(it)
            awaitCancellation()
        }
    }.flowOn(Dispatchers.IO)

/** What a DLNA TV needs of this phone. [log] gets codes and counts, never an address. */
class PhoneSide(context: Context, private val log: (String) -> Unit) : DlnaSide {
    private val phone = context.getSystemService(ConnectivityManager::class.java)
    private val wifi: WifiManager? = context.applicationContext.getSystemService(WifiManager::class.java)

    /** Whether the phone is on Wi-Fi or a cable, and each change of it: searches for nothing. */
    override fun near(): Flow<Boolean> = homeAddress(phone, onlyFrom = null, log).map { it != null }

    @Suppress("DEPRECATION")
    override fun net(): DlnaNet? = try {
        phone.allNetworks.firstNotNullOfOrNull { network ->
            val link = phone.getLinkProperties(network)?.linkAddresses?.firstOrNull { it.address is Inet4Address }
            if (link == null || phone.getNetworkCapabilities(network)?.let(AT_HOME::canBeSatisfiedBy) != true) null else netOf(network, link)
        }
    } catch (e: SecurityException) {
        // The phones that now and then refuse a network callback (homeAddress).
        log("cast: the phone's network not read, ${e.javaClass.simpleName}")
        null
    }

    /** Whether the last socket could be tied. */
    private val tied = AtomicBoolean()

    /**
     * Whether [tie] ties a socket to the Wi-Fi, asked for each one: a VPN that lets no app around it has the phone
     * refuse that, and comes and goes in the middle of a song. A socket bound to the phone's own address there goes by the
     * Wi-Fi all the same where that VPN leaves the home network alone.
     */
    private fun ties(tie: () -> Unit): Boolean = try {
        tie()
        true
    } catch (_: IOException) {
        false
    }

    private fun tiesNow(tie: () -> Unit): Boolean = ties(tie).also { if (tied.getAndSet(it) != it) log("cast: sockets tied $it from now on") }

    private fun netOf(network: Network, link: LinkAddress): DlnaNet {
        val address = link.address as Inet4Address
        tied.set(ties { DatagramSocket().use(network::bindSocket) })
        val vpn = phone.getNetworkCapabilities(phone.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        log("cast: on a home network, sockets tied ${tied.get()}, VPN $vpn")
        return DlnaNet(
            address,
            link.prefixLength,
            vpn,
            {
                val socket = Socket()
                if (tiesNow { network.bindSocket(socket) }) {
                    socket
                } else {
                    socket.close()
                    Socket().apply { bind(InetSocketAddress(address, 0)) }
                }
            },
            // A search's socket is bound to the phone's address there already.
            { tiesNow { network.bindSocket(it) } },
        )
    }

    /** Android lets answers to a search through only while an app holds the lock. */
    override fun search(net: DlnaNet): Flow<List<DlnaDevice>> = flow {
        val lock = wifi?.createMulticastLock("KJB:tvs")?.apply { setReferenceCounted(false) }
        lock?.acquire()
        try {
            emitAll(dlnaDevices(net.address, net.prefix, DlnaHttp(net.socket), net.bind, log = log))
        } finally {
            lock?.release()
        }
    }
}
