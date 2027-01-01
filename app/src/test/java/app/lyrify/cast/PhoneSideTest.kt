package app.lyrify.cast

import android.Manifest
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.net.NetworkRequest
import android.net.RouteInfo
import android.net.wifi.WifiManager
import android.os.Looper
import android.os.SystemClock
import app.lyrify.cast.HomeAddressTest.Networks.Companion.route
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkInfo
import java.io.IOException
import java.net.ConnectException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket

/** The phone's own side of a DLNA TV ([PhoneSide]): which network it is searched on, by which sockets, and who may hear the answers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [HomeAddressTest.Networks::class, PhoneSideTest.Tied::class])
class PhoneSideTest {
    private val app = RuntimeEnvironment.getApplication()
    private val phone = app.getSystemService(ConnectivityManager::class.java)
    private val networks = Shadow.extract<HomeAddressTest.Networks>(phone).also { networks ->
        // What it tells its callbacks of a network's addresses, it answers when asked too.
        phone.registerNetworkCallback(
            NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),
            object : ConnectivityManager.NetworkCallback() {
                override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = networks.setLinkProperties(network, link)
            },
        )
    }
    private val logged = mutableListOf<String>()
    private val side = PhoneSide(app, logged::add)

    @After
    fun close() {
        Tied.refuses = false
        Tied.tied = 0
        Tied.refused.clear()
    }

    @Test
    fun `the Wi-Fi's own address and subnet, by sockets tied to it, never the VPN's nor the mobile network's`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_CELLULAR), "10.0.0.7")
        networks.join(2, listOf(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI), "100.64.0.9", vpn = true)
        assertNull("neither is home", side.net())
        networks.join(3, listOf(NetworkCapabilities.TRANSPORT_WIFI), "fe80::1", "127.0.0.2/22")
        val net = side.net()!!
        assertEquals(listOf("127.0.0.2", 22, false), listOf(net.address.hostAddress, net.prefix, net.vpn))
        val before = Tied.tied
        net.socket(LOOPBACK).close()
        DatagramSocket().use(net.bind)
        assertEquals("tied to the Wi-Fi", 2, Tied.tied - before)
        assertEquals("cast: on a home network, sockets tied true, VPN false", logged.last())
    }

    @Test
    @Config(sdk = [30, 35])
    fun `where a VPN with routes to its own network alone lets no socket by, they go untied from the phone's own address on the Wi-Fi`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        vpn(route("100.64.0.0/10"), route("100.100.100.100/32"))
        val net = side.net()!!
        assertEquals(listOf("127.0.0.2", true), listOf(net.address.hostAddress, net.vpn))
        net.socket(LOOPBACK).use { assertEquals("127.0.0.2", it.localAddress.hostAddress) }
        DatagramSocket().use(net.bind)
        assertEquals("cast: on a home network, sockets tied false, VPN true", logged.last())
    }

    /** A VPN that lets no app around it, with these [routes] of its own, and [by] what it says it goes. */
    private fun vpn(vararg routes: RouteInfo, told: Boolean = true, by: List<Int> = listOf(NetworkCapabilities.TRANSPORT_WIFI)) {
        networks.join(2, by + NetworkCapabilities.TRANSPORT_VPN, "100.64.0.9", vpn = true, routes = routes.toList().takeIf { told })
        val active = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, 2, 0, true, NetworkInfo.State.CONNECTED)
        networks.addNetwork(ShadowNetwork.newInstance(2), active)
        networks.setActiveNetworkInfo(active)
        Tied.refuses = true
    }

    private fun made(net: DlnaNet, to: Inet4Address = LOOPBACK) = try {
        net.socket(to).use { "from ${it.localAddress.hostAddress}" }
    } catch (e: IOException) {
        e.javaClass.simpleName
    }

    private fun searches(net: DlnaNet) = try {
        DatagramSocket().use(net.bind)
        "searches"
    } catch (e: IOException) {
        e.javaClass.simpleName
    }

    @Test
    @Config(sdk = [30, 35])
    fun `where the VPN takes the TV's address there is no socket for it, and no search where it takes the phone's own network`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        val all = mapOf(
            "all of it" to listOf("0.0.0.0/0"),
            "in two halves" to listOf("0.0.0.0/1", "128.0.0.0/1"),
            "its own network, and the one at home that it shares" to listOf("100.64.0.0/10", "100.100.100.100/32", "127.0.0.0/24"),
        )
        for ((what, routes) in all) {
            vpn(*routes.map(::route).toTypedArray())
            val net = side.net()!!
            assertEquals(what, "ConnectException" to "ConnectException", made(net) to searches(net))
        }
        assertTrue("a refused socket left open", Tied.refused.size >= 3 && Tied.refused.all { it.isClosed })
        assertEquals("said once", 1, logged.count { it == "cast: held back, a VPN's route covers the TV" })

        vpn(route("100.64.0.0/10"))
        assertEquals("from 127.0.0.2" to "searches", side.net()!!.let { made(it) to searches(it) })
        vpn(route("127.0.0.8/29"))
        val net = side.net()!!
        assertEquals("each TV by its own address", listOf("searches", "from 127.0.0.2", "ConnectException"), listOf(searches(net), made(net), made(net, InetAddress.getByName("127.0.0.9") as Inet4Address)))
        assertEquals("said again", 2, logged.count { it == "cast: held back, a VPN's route covers the TV" })
    }

    @Test
    @Config(sdk = [30, 35])
    fun `a VPN that carries no IPv4, which the phone writes down as a route that leads nowhere, isn't what KJB holds back for`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        vpn(route("fd00::/8"), route("::/0"), route("0.0.0.0/0", RouteInfo.RTN_UNREACHABLE))
        assertEquals("from 127.0.0.2" to "searches", side.net()!!.let { made(it) to searches(it) })
    }

    @Test
    fun `of a VPN's routes the closest one counts, and one that leaves a range out takes nothing`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        vpn(route("0.0.0.0/0"), route("127.0.0.0/24", RouteInfo.RTN_THROW))
        assertEquals("the home network left out", "from 127.0.0.2" to "searches", side.net()!!.let { made(it) to searches(it) })
        vpn(route("127.0.0.0/8", RouteInfo.RTN_THROW), route("127.0.0.0/24"))
        assertEquals("taken out of what is left out", "ConnectException" to "ConnectException", side.net()!!.let { made(it) to searches(it) })
        vpn(route("0.0.0.0/0"), route("127.0.0.0/24", RouteInfo.RTN_UNREACHABLE))
        assertEquals("no way there", "from 127.0.0.2", made(side.net()!!))
    }

    @Test
    fun `a VPN whose routes the phone doesn't tell takes the way too`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        vpn(told = false)
        val net = side.net()!!
        assertEquals("not told", "ConnectException" to "ConnectException", made(net) to searches(net))
        vpn(route("100.64.0.0/10"))
        assertEquals("from 127.0.0.2", made(net))
        networks.refuses = true
        assertEquals("refused", "ConnectException" to "ConnectException", made(net) to searches(net))
        assertEquals("said each time it is so again", 2, logged.count { it == "cast: held back, the VPN's routes not told" })
        assertTrue("a refused socket left open", Tied.refused.size == 3 && Tied.refused.all { it.isClosed })
    }

    @Test
    fun `a socket refused with no VPN on is closed, and none goes untied in its place`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        val net = side.net()!!
        Tied.refuses = true
        assertEquals("ConnectException" to "ConnectException", made(net) to searches(net))
        assertTrue("a refused socket left open", Tied.refused.size == 1 && Tied.refused.all { it.isClosed })
        assertEquals(listOf("cast: on a home network, sockets tied true, VPN false", "cast: sockets tied false from now on", "cast: held back, sockets not tied and no VPN on"), logged)
    }

    @Test
    @Config(sdk = [30, 35])
    fun `with a VPN on no socket goes out once the Wi-Fi it was made for has gone, also where the next one gave the phone the same address`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        vpn(route("100.64.0.0/10"))
        val net = side.net()!!
        assertEquals("from 127.0.0.2" to "searches", made(net) to searches(net))
        networks.join(3, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        networks.leave(1)
        assertEquals("another Wi-Fi", "ConnectException" to "ConnectException", made(net) to searches(net))
        val now = side.net()!!
        assertEquals("by the one it is on now", "from 127.0.0.2" to "searches", made(now) to searches(now))
        networks.join(3, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.3")
        assertEquals("another address on the same one", "ConnectException" to "ConnectException", made(now) to searches(now))
        assertEquals("said each time it is so again", 2, logged.count { it == "cast: held back, the Wi-Fi has gone" })
        assertTrue("a refused socket left open", Tied.refused.all { it.isClosed })
    }

    @Test
    @Config(sdk = [30, 35])
    fun `a VPN that says it goes by mobile data alone holds back, and one that says more, or nothing, doesn't`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        fun goes(vararg by: Int): Pair<String, String> {
            vpn(route("100.64.0.0/10"), by = by.toList())
            return side.net()!!.let { made(it) to searches(it) }
        }
        val out = "from 127.0.0.2" to "searches"
        assertEquals("nothing said", out, goes())
        assertEquals("mobile data", "ConnectException" to "ConnectException", goes(NetworkCapabilities.TRANSPORT_CELLULAR))
        assertEquals("the Wi-Fi too", out, goes(NetworkCapabilities.TRANSPORT_CELLULAR, NetworkCapabilities.TRANSPORT_WIFI))
        assertEquals("a cable too", out, goes(NetworkCapabilities.TRANSPORT_CELLULAR, NetworkCapabilities.TRANSPORT_ETHERNET))
        assertEquals("said once", 1, logged.count { it == "cast: held back, the VPN goes by mobile data" })
    }

    @Test
    fun `where the phone's address on the Wi-Fi has gone no socket is left open`() {
        // An address no machine has: nothing can be bound to it.
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.0.2.7")
        vpn(route("100.64.0.0/10"))
        val net = side.net()!!
        fun open() = Files.list(Path.of("/proc/self/fd")).use { all -> all.filter { runCatching { "socket:" in "${Files.readSymbolicLink(it)}" }.getOrDefault(false) }.count() }
        val before = open()
        val said = List(50) { made(net) }.toSet()
        assertEquals("left open by each", 0, (open() - before) / 50)
        assertEquals("what each says", setOf("ConnectException"), said)
    }

    @Test
    fun `a phone that refuses to tell its networks has none`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        networks.refuses = true
        assertNull(side.net())
    }

    @Test
    fun `answers are let through only while a search is on, and KJB asks for that permission`() = runBlocking {
        val wifi = shadowOf(app.getSystemService(WifiManager::class.java))
        val held = mutableListOf<Boolean>()
        // The search ends before it has asked anybody.
        val net = DlnaNet(LOOPBACK, 8, false, { Socket() }) {
            held += wifi.activeLockCount > 0
            throw IOException("made up")
        }
        side.search(net).toList()
        assertEquals("while searching", listOf(true), held)
        assertEquals("after it", 0, wifi.activeLockCount)
        val asked = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertTrue(Manifest.permission.CHANGE_WIFI_MULTICAST_STATE in asked)
    }

    @Test
    fun `the log takes what the phone's side tells`() {
        val log = tvLog { 0 }
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        side.net()
        networks.refuses = true
        side.net()
        networks.refuses = false
        vpn(route("0.0.0.0/0"))
        made(side.net()!!)
        assertEquals("the log: $logged", "cast: held back, a VPN's route covers the TV", logged.last())
        logged.forEach(log::dlna)
        assertTrue(log.text(), logged.all { it.removePrefix("cast: ") in log.text() })
    }

    @Test
    fun `what fails while a DLNA TV is connected is logged and ends nothing, by the app's own parts`() {
        val made = Class.forName("app.lyrify.cast.PhoneTvs").getDeclaredField("made").apply { isAccessible = true }
        made.set(null, null)
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        val tvs = PhoneTvs.of(app).port
        var connected = 0
        tvs.listen(
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TvEvents::class.java)) { _, call, _ ->
                if (call.name == "onConnected" && ++connected == 1) error("made up")
                null
            } as TvEvents,
        )
        fun until(done: () -> Boolean) {
            val until = System.nanoTime() + 20_000_000_000
            while (!done() && System.nanoTime() < until) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                Thread.sleep(5)
            }
        }
        RoomTv(SystemClock::elapsedRealtime).use { room ->
            tvs.connect(room.device)
            until { connected == 1 }
            assertEquals(listOf("background work failed: IllegalStateException"), ShadowLog.getLogs().map { it.msg }.filter { it.startsWith("background work failed") })
            tvs.leaveDlna()
            tvs.connect(room.device)
            until { connected == 2 }
            assertEquals("connected again after it", 2, connected)
            tvs.listen(null)
        }
        made.set(null, null)
    }

    /** A network that counts the sockets tied to it, or refuses them. */
    @Implements(Network::class)
    class Tied : ShadowNetwork() {
        @Implementation
        override fun bindSocket(socket: DatagramSocket) = tie()

        @Implementation
        override fun bindSocket(socket: Socket) {
            if (refuses) refused += socket
            tie()
        }

        private fun tie() {
            if (refuses) throw IOException("made up")
            tied++
        }

        companion object {
            var refuses = false
            var tied = 0

            /** The ones it was refused. */
            val refused = CopyOnWriteArrayList<Socket>()
        }
    }
}
