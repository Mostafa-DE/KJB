package app.lyrify.cast

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.RouteInfo
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URI
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Where the server listens ([homeAddress]) on a stand-in for the phone's networks that tells each callback only of those
 * its request asks for, as Android does; the server that comes and goes with it ([songServer]); and a cover as Android
 * draws it for the TV.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [HomeAddressTest.Networks::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeAddressTest {
    private val phone = RuntimeEnvironment.getApplication().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val networks = Shadow.extract<Networks>(phone)
    private val scope = CoroutineScope(Dispatchers.Default)
    private val logged = LinkedBlockingQueue<String>()

    @After
    fun stop() = runBlocking { scope.coroutineContext.job.cancelAndJoin() }

    @Test
    fun `the Wi-Fi's own address, never the VPN's over it nor the mobile network's`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_CELLULAR), "10.0.0.7")
        networks.join(2, listOf(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI), "100.64.0.9", vpn = true)
        val told = heard()
        assertEquals("neither is home", "none", told.next())
        networks.join(3, listOf(NetworkCapabilities.TRANSPORT_WIFI), "fe80::1", "192.168.1.20")
        assertEquals("192.168.1.20 on 3", told.next())
        assertNull(told.more())
    }

    @Test
    fun `a cable counts, and a network without an IPv4 address doesn't`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "fe80::1")
        val told = heard()
        assertEquals("none", told.next())
        networks.join(2, listOf(NetworkCapabilities.TRANSPORT_ETHERNET), "192.168.1.30")
        assertEquals("192.168.1.30 on 2", told.next())
    }

    @Test
    fun `one of two networks lost, the other's address is told, and the same address on another is another place`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        val told = heard()
        assertEquals("none", told.next())
        assertEquals("192.168.1.20 on 1", told.next())
        networks.join(2, listOf(NetworkCapabilities.TRANSPORT_ETHERNET), "192.168.1.30")
        networks.leave(1)
        assertEquals("192.168.1.30 on 2", told.next())
        networks.join(3, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.30")
        networks.join(4, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.40")
        networks.leave(4)
        assertNull("the one in use is still there", told.more())
        networks.leave(2)
        assertEquals("192.168.1.30 on 3", told.next())
    }

    @Test
    fun `of several networks the one the TV is on is taken`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.7.20")
        val told = heard()
        assertEquals("none", told.next())
        assertEquals("the only one there is", "192.168.7.20 on 1", told.next())
        networks.join(2, listOf(NetworkCapabilities.TRANSPORT_ETHERNET), "192.168.2.30/22")
        assertEquals("192.168.0.0 to 192.168.3.255 has the TV's", "192.168.2.30 on 2", told.next())
        networks.join(3, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.2.40")
        assertNull(told.more())
        networks.leave(2)
        assertEquals("192.168.7.20 on 1", told.next())
    }

    @Test
    fun `with no TV yet, any address at home is told`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_CELLULAR), "10.0.0.7")
        networks.join(2, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.7.20")
        val told = heard(tv = null)
        assertEquals("none", told.next())
        assertEquals("192.168.7.20 on 2", told.next())
        assertNull(told.more())
    }

    @Test
    fun `it says when the address changes and when the network has gone, each once`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        val told = heard()
        assertEquals("none before anything else", "none", told.next())
        assertEquals("192.168.1.20 on 1", told.next())
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.21")
        assertEquals("192.168.1.21 on 1", told.next())
        networks.leave(1)
        assertEquals("none", told.next())
        assertNull(told.more())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `a phone that refuses the callback is asked again each minute till it takes it, and nobody collecting leaves none`() = runTest {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        networks.refuses = true
        val told = mutableListOf<String>()
        val job = launch { places().collect { told += it } }
        runCurrent()
        assertEquals(listOf("none"), told)
        advanceTimeBy(60_001)
        assertEquals("refused again", listOf("none"), told)
        networks.refuses = false
        advanceTimeBy(59_000)
        assertEquals("not before its minute", listOf("none"), told)
        advanceTimeBy(1_000)
        assertEquals(listOf("none", "192.168.1.20 on 1"), told)
        assertEquals(listOf("cast: the phone refused the network callback, asked again each minute", "cast: the phone took the network callback"), logged.toList())
        assertEquals(1, networks.callbacks.size)
        job.cancelAndJoin()
        assertEquals(0, networks.callbacks.size)
    }

    @Test
    fun `a TV at an address of the phone itself gets no server`() {
        val another = NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress }
        for ((home, tv) in listOfNotNull("127.0.0.1" to address("127.0.0.1"), "192.0.2.1" to address("127.0.0.9"), another?.let { "192.0.2.1" to it })) {
            networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), home)
            val servers = LinkedBlockingQueue<List<SongServer?>>()
            val job = scope.launch { songServer(phone, tv, log = logged::add).collect { servers += listOf(it) } }
            assertEquals("cast: no server, the TV has the phone's own address", logged.poll(WAIT_S, TimeUnit.SECONDS))
            runBlocking { job.cancelAndJoin() }
            assertEquals("a server", emptyList<SongServer>(), servers.flatten().filterNotNull())
        }
    }

    @Test
    fun `the server closes when its address or network changes, its network goes or nobody wants it`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.4")
        val servers = LinkedBlockingQueue<List<SongServer?>>()
        val job = scope.launch { songServer(phone, address("127.0.0.1"), log = logged::add).collect { servers += listOf(it) } }
        fun next(): SongServer? = servers.poll(WAIT_S, TimeUnit.SECONDS).also { assertNotNull("nothing told", it) }?.first()
        assertNull("none at first", next())
        val first = next()
        assertTrue("a server on the Wi-Fi", answers("127.0.0.4", first))
        assertEquals("and only for the TV", false, answers("127.0.0.4", first, from = "127.0.0.9"))
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        val second = next()
        assertTrue("another on its new address", answers("127.0.0.2", second))
        assertEquals("the first is closed", false, answers("127.0.0.4", first))
        networks.join(2, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        networks.leave(1)
        val other = next()
        assertEquals("closed with its network, though another has the same address", false, answers("127.0.0.2", second))
        assertTrue(answers("127.0.0.2", other))
        networks.leave(2)
        assertNull(next())
        assertEquals("closed with the last network", false, answers("127.0.0.2", other))
        networks.join(3, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.3")
        val last = next()
        assertTrue(answers("127.0.0.3", last))
        runBlocking { job.cancelAndJoin() }
        assertEquals("closed once nobody wants it", false, answers("127.0.0.3", last))
    }

    @Test
    fun `a cover is drawn anew as a JPEG that fits a TV, and what isn't a picture is refused`() {
        val large = Bitmap.createBitmap(2_000, 1_000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val png = ByteArrayOutputStream().also { large.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        SongServer(address("127.0.0.1"), address("127.0.0.1"), log = logged::add).use { server ->
            val sent = URI(server.cover(png + "Wren was here".toByteArray())?.let(server::song).orEmpty()).toURL().openStream().use { it.readBytes() }
            assertArrayEquals(byteArrayOf(-1, -40, -1), sent.copyOf(3))
            assertEquals("nothing of the file goes along", false, "Wren" in String(sent, Charsets.ISO_8859_1))
            val drawn = BitmapFactory.decodeByteArray(sent, 0, sent.size)
            assertTrue("${drawn.width} x ${drawn.height}", drawn.width in 700..1280 && drawn.height in 350..720)
            assertNull(server.cover("no picture".toByteArray()))
        }
    }

    /** What [homeAddress] tells for a TV at 192.168.1.50: an address and its network's number, "none" for null. */
    private fun places(tv: Inet4Address? = address("192.168.1.50")): Flow<String> = homeAddress(phone, tv, logged::add)
        .map { home -> home?.let { "${it.address.hostAddress} on ${it.network}" } ?: "none" }
        .catch { emit("thrown ${it.javaClass.simpleName}") }

    private fun heard(tv: Inet4Address? = address("192.168.1.50")): LinkedBlockingQueue<String> = LinkedBlockingQueue<String>().also { told -> scope.launch { places(tv).collect { told += it } } }

    private fun LinkedBlockingQueue<String>.next(): String? = poll(WAIT_S, TimeUnit.SECONDS)

    /** What is told although nothing more should be, looked for a little longer than it takes. */
    private fun LinkedBlockingQueue<String>.more(): String? = poll(300, TimeUnit.MILLISECONDS)

    private fun address(literal: String) = InetAddress.getByName(literal) as Inet4Address

    /** Whether [server] says anything on [address] to one who asks [from] an address. */
    private fun answers(address: String, server: SongServer?, from: String = "127.0.0.1"): Boolean = server != null && try {
        Socket().use {
            it.bind(InetSocketAddress(from, 0))
            it.connect(InetSocketAddress(address, server.port), 1_000)
            it.soTimeout = 2_000
            it.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray())
            it.getInputStream().read() >= 0
        }
    } catch (_: IOException) {
        false
    }

    /** The phone's networks: each callback hears only of those its request can be satisfied by. */
    @Implements(ConnectivityManager::class)
    class Networks : ShadowConnectivityManager() {
        private class Joined(val network: Network, val can: NetworkCapabilities, val link: LinkProperties, val told: Boolean)

        private var joined = emptyMap<Int, Joined>()
        val callbacks = LinkedHashMap<ConnectivityManager.NetworkCallback, NetworkRequest>()

        @Volatile
        var refuses = false

        /** [routes]: its own, null where the phone doesn't tell them. */
        @Synchronized
        fun join(id: Int, transports: List<Int>, vararg addresses: String, vpn: Boolean = false, routes: List<RouteInfo>? = emptyList()) {
            val can = ShadowNetworkCapabilities.newInstance()
            transports.forEach { Shadows.shadowOf(can).addTransportType(it) }
            // Android 11 doesn't know them yet.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) EVERY_NETWORK.forEach { Shadows.shadowOf(can).addCapability(it) }
            if (vpn) Shadows.shadowOf(can).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            val link = LinkProperties().apply {
                addresses.forEach { literal ->
                    val address = ReflectionHelpers.callConstructor(LinkAddress::class.java, ClassParameter.from(InetAddress::class.java, InetAddress.getByName(literal.substringBefore('/'))), ClassParameter.from(Int::class.javaPrimitiveType, literal.substringAfter('/', "24").toInt()))
                    ReflectionHelpers.callInstanceMethod<Boolean>(this, "addLinkAddress", ClassParameter.from(LinkAddress::class.java, address))
                }
                routes?.forEach { ReflectionHelpers.callInstanceMethod<Boolean>(this, "addRoute", ClassParameter.from(RouteInfo::class.java, it)) }
            }
            val now = Joined(joined[id]?.network ?: ShadowNetwork.newInstance(id), can, link, told = routes != null)
            joined = joined + (id to now)
            callbacks.forEach { (callback, request) -> tell(callback, request, now) }
        }

        @Synchronized
        fun leave(id: Int) {
            val gone = joined.getValue(id)
            joined = joined - id
            callbacks.forEach { (callback, request) -> if (request.canBeSatisfiedBy(gone.can)) callback.onLost(gone.network) }
        }

        private fun tell(callback: ConnectivityManager.NetworkCallback, request: NetworkRequest, now: Joined) {
            if (!request.canBeSatisfiedBy(now.can)) return
            callback.onAvailable(now.network)
            callback.onCapabilitiesChanged(now.network, now.can)
            callback.onLinkPropertiesChanged(now.network, now.link)
        }

        @Implementation
        override fun getAllNetworks(): Array<Network> = joined.values.map { it.network }.toTypedArray()

        /** What it tells its callbacks of a network's addresses, it answers when asked too. */
        @Implementation
        override fun getLinkProperties(network: Network?): LinkProperties? = joined.values.firstOrNull { it.network == network && it.told }?.link

        /** The phones that refuse a callback refuse this for the same reason. */
        @Implementation
        override fun getNetworkCapabilities(network: Network?): NetworkCapabilities? =
            if (refuses) throw SecurityException("made up") else joined.values.firstOrNull { it.network == network }?.can

        @Implementation
        @Synchronized
        override fun registerNetworkCallback(request: NetworkRequest, callback: ConnectivityManager.NetworkCallback) {
            if (refuses) throw SecurityException("made up")
            callbacks[callback] = request
            joined.values.forEach { tell(callback, request, it) }
        }

        @Implementation
        @Synchronized
        override fun unregisterNetworkCallback(callback: ConnectivityManager.NetworkCallback) {
            callbacks -= callback
        }

        companion object {
            /** The route to [range], as "10.0.0.0/8" or "fd00::/8". */
            fun route(range: String, type: Int = RouteInfo.RTN_UNICAST): RouteInfo = ReflectionHelpers.callConstructor(
                RouteInfo::class.java,
                ClassParameter.from(IpPrefix::class.java, IpPrefix(InetAddress.getByName(range.substringBefore('/')), range.substringAfter('/').toInt())),
                ClassParameter.from(InetAddress::class.java, InetAddress.getByName(if (':' in range) "::" else "0.0.0.0")),
                ClassParameter.from(String::class.java, null),
                ClassParameter.from(Int::class.javaPrimitiveType, type),
            )
        }
    }

    private companion object {
        const val WAIT_S = 5L

        /** NOT_VCN_MANAGED and NOT_BANDWIDTH_CONSTRAINED, hidden: a phone's own networks have them, and a request asks for them unsaid. */
        val EVERY_NETWORK = listOf(28, 37)
    }
}
