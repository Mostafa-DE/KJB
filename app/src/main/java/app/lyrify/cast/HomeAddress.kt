package app.lyrify.cast

import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest
import java.io.IOException
import java.math.BigInteger
import java.net.Inet4Address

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
private fun LinkAddress.holds(other: Inet4Address): Boolean =
    BigInteger(1, address.address).xor(BigInteger(1, other.address)).shiftRight(32 - prefixLength).signum() == 0

/**
 * A [SongServer] for the TV at [onlyFrom] on the [homeAddress], another for each address and network: closed as soon as its
 * address or network is gone, or nobody collects this any more. Null at first and while there is none.
 *
 * A network that went for a moment comes back with another server, so on another port and with nothing in it: every song
 * and cover is handed out again. The phone's own hotspot is no network to Android, so casting doesn't start there.
 *
 * Who collects it takes [onlyFrom] from the TV anew for every session, never loopback nor the phone's own address, which
 * would let every app on the phone ask; collects it anew when the TV's address changes, as the TV is a stranger from then
 * on; and stops when the session ends, or a server opens on the next Wi-Fi too.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun songServer(phone: ConnectivityManager, onlyFrom: Inet4Address, asked: (CastRequest) -> Unit = {}, log: (String) -> Unit): Flow<SongServer?> =
    homeAddress(phone, onlyFrom, log).transformLatest { home ->
        val server = try {
            home?.let { SongServer(it.address, onlyFrom, asked = asked, log = log) }
        } catch (e: IOException) {
            log("cast: no server, ${e.javaClass.simpleName}")
            null
        }
        server.use {
            emit(it)
            awaitCancellation()
        }
    }.flowOn(Dispatchers.IO)
