package app.lyrify.cast

import android.Manifest
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Looper
import android.os.SystemClock
import java.lang.reflect.Proxy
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
import java.net.DatagramSocket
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
        net.socket().close()
        DatagramSocket().use(net.bind)
        assertEquals("tied to the Wi-Fi", 2, Tied.tied - before)
        assertEquals("cast: on a home network, sockets tied true, VPN false", logged.last())
    }

    @Test
    fun `where a VPN lets no socket by, they go untied from the phone's own address on the Wi-Fi`() {
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        networks.join(2, listOf(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI), "100.64.0.9", vpn = true)
        val active = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, 2, 0, true, NetworkInfo.State.CONNECTED)
        networks.addNetwork(ShadowNetwork.newInstance(2), active)
        networks.setActiveNetworkInfo(active)
        Tied.refuses = true
        val net = side.net()!!
        assertEquals(listOf("127.0.0.2", true), listOf(net.address.hostAddress, net.vpn))
        net.socket().use { assertEquals("127.0.0.2", it.localAddress.hostAddress) }
        DatagramSocket().use(net.bind)
        assertEquals("cast: on a home network, sockets tied false, VPN true", logged.last())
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
        val net = DlnaNet(LOOPBACK, 8, false, ::Socket) {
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
        assertEquals(2, logged.size)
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
