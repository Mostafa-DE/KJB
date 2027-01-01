package app.lyrify.cast

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.children
import androidx.mediarouter.app.MediaRouteChooserDialog
import androidx.mediarouter.media.MediaRouteDescriptor
import androidx.mediarouter.media.MediaRouteDiscoveryRequest
import androidx.mediarouter.media.MediaRouteProvider
import androidx.mediarouter.media.MediaRouteProviderDescriptor
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import app.lyrify.R
import app.lyrify.ui.AndroidUiGraph
import app.lyrify.ui.ToastState
import app.lyrify.SHARED_SOURCE_ROOTS
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastReasonCodes
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.robolectric.shadows.ShadowDialog

/**
 * Google's Cast library in KJB: what its merged manifest brings, KJB's options for it, and that it starts only when KJB
 * asks, never on a phone without Google Play services.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GoogleTvTest {
    private val app = RuntimeEnvironment.getApplication()
    private val packages = app.packageManager

    /** The process's one router stands on Android's, which Robolectric makes anew for each test. */
    @After
    fun close() {
        MediaRouter.resetGlobalRouter()
        forget()
    }

    /** The process's one is each test's own. */
    private fun forget() = listOf(GoogleTv::class.java, PhoneTvs::class.java).forEach { it.getDeclaredField("made").apply { isAccessible = true }.set(null, null) }

    @Test
    fun `the manifest names KJB's options, with Google's own player on the TV and no session or notification of Google's`() {
        val name = packages.getApplicationInfo(app.packageName, PackageManager.GET_META_DATA).metaData.getString(CastContext.OPTIONS_PROVIDER_CLASS_NAME_KEY)
        assertEquals(GoogleTvOptions::class.java.name, name)
        // Made as the library makes it.
        val options = (GoogleTvOptions::class.java.getDeclaredConstructor().newInstance() as OptionsProvider).getCastOptions(app)
        assertEquals("CC1AD845", options.receiverApplicationId)
        assertEquals("a media session of Google's", false, options.castMediaOptions?.mediaSessionEnabled)
        assertEquals("a notification of Google's", null, options.castMediaOptions?.notificationOptions)
        assertEquals("a connection of an earlier run taken up", false, options.resumeSavedSession)
        assertEquals("Stop casting stops the TV's music", true, options.stopReceiverApplicationWhenEndingSession)
        assertEquals("a connection lost is left to Google's ReconnectionService", true, options.enableReconnectionService)
    }

    @Test
    fun `nothing of Google's starts with KJB`() {
        val providers = packages.getPackageInfo(app.packageName, PackageManager.GET_PROVIDERS or PackageManager.GET_META_DATA).providers.orEmpty().associateBy { it.name }
        assertEquals(
            setOf(STARTUP, "app.lyrify.auto.CarCovers", "app.lyrify.ui.ShareProvider", "org.jetbrains.compose.resources.AndroidContextProvider"),
            providers.keys,
        )
        assertEquals(
            setOf(
                "androidx.emoji2.text.EmojiCompatInitializer", "androidx.lifecycle.ProcessLifecycleInitializer",
                "androidx.profileinstaller.ProfileInstallerInitializer", "okhttp3.internal.platform.PlatformInitializer",
            ),
            providers.getValue(STARTUP).metaData.keySet(),
        )
    }

    @Test
    fun `the Cast library brings two parts, neither open to other apps, and no permission`() {
        val merged = packages.getPackageInfo(
            app.packageName,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PERMISSIONS,
        )
        val parts = merged.activities.orEmpty().toList() + merged.services.orEmpty() + merged.receivers.orEmpty()
        assertEquals(
            mapOf("com.google.android.gms.cast.framework.ReconnectionService" to false, "com.google.android.gms.cast.framework.media.MediaIntentReceiver" to false),
            parts.filter { it.name.startsWith("com.google.android.gms.cast.") || it.name.startsWith("androidx.mediarouter.") }.associate { it.name to it.exported },
        )
        val own = Regex("""<uses-permission android:name="([^"]+)"""").findAll(File("src/main/AndroidManifest.xml").readText()).map { it.groupValues[1] }.toSet()
        assertEquals(
            "what KJB's own manifest doesn't ask for: WorkManager's and Firebase's",
            setOf("android.permission.RECEIVE_BOOT_COMPLETED", "com.google.android.c2dm.permission.RECEIVE"),
            merged.requestedPermissions.orEmpty().filterNot { it.startsWith("app.lyrify.") }.toSet() - own,
        )
    }

    @Test
    @Config(shadows = [Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `on a phone without Google Play services, or with old or disabled ones, Google's library is not asked to start`() {
        for (services in listOf(
            ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED, ConnectionResult.SERVICE_DISABLED,
            ConnectionResult.SERVICE_INVALID, ConnectionResult.SERVICE_UPDATING,
        )) {
            Play.services = services
            var starts = 0
            assertEquals("Google Play services: $services", asked { googleCast(app) { starts++; TaskCompletionSource<CastContext>().task } })
            assertEquals("starts with $services", 0, starts)
        }
    }

    @Test
    @Config(shadows = [Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `with Google Play services it is started, and a start that throws, fails or never ends is told in the log and gives none`() {
        Play.services = ConnectionResult.SUCCESS
        // Without the options' name in the manifest Google's own start throws (CastContext's reference), so one tried shows.
        shadowOf(packages).getInternalMutablePackageInfo(app.packageName).applicationInfo!!.metaData.remove(CastContext.OPTIONS_PROVIDER_CLASS_NAME_KEY)
        assertEquals("IllegalStateException", asked { googleCast(app) })
        assertEquals("IOException", asked { googleCast(app) { Tasks.forException(IOException("made up")) } })
        assertEquals("off the main thread", IllegalStateException::class.java, runBlocking(Dispatchers.IO) { runCatching { googleCast(app) } }.exceptionOrNull()?.javaClass)
        assertEquals("no answer in 10000 ms", asked(afterS = 10) { googleCast(app) { TaskCompletionSource<CastContext>().task } })
        val told = runBlocking { withTimeoutOrNull(10_000) { while ("did not start (no answer in 10000 ms)" !in TvLog.of(app).text()) delay(10) } }
        assertEquals("why, in the log that Settings shows", Unit, told)
    }

    // TEST CHANGED (4.7.1): such a phone plays on DLNA TVs now, so it has the sign and the parts. What was said of Google's side stays.
    @Test
    @Config(shadows = [Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a phone without Google Play services has no Cast TV but can play on others, and nobody asks for them as KJB starts`() {
        for (services in listOf(ConnectionResult.SERVICE_DISABLED, ConnectionResult.SERVICE_INVALID, ConnectionResult.SERVICE_MISSING)) {
            Play.services = services
            assertEquals("a TV with $services", null, GoogleTv.of(app))
            assertNotNull("no parts with $services", tvParts(app))
            assertEquals("made for the parts", null, GoogleTv.of(app))
        }
        val before = Play.asked
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.MINUTES)
        // As LyrifyApplication makes it when KJB starts.
        val graph = AndroidUiGraph(app, app.resources, ToastState.Detached)
        assertEquals("asked as KJB starts", before, Play.asked)
        assertEquals("can play on a TV, on Google's", true to false, graph.features.run { casting to googleTvs })
    }

    @Test
    @Config(shadows = [Play::class, NoLibrary::class], instrumentedPackages = ["com.google.android.gms.common", "com.google.android.gms.cast.framework"])
    fun `on a phone without Google Play services a tap, a pick, a break and a leave touch nothing of Google's`() {
        Play.services = ConnectionResult.SERVICE_MISSING
        NoLibrary.asked = 0
        val main = shadowOf(Looper.getMainLooper())
        fun idle() = repeat(20) {
            main.idleFor(50, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val address = InetAddress.getByName("192.168.1.5") as Inet4Address
        val tv = FakeTv(scope, SystemClock::elapsedRealtime)
        val tvs = PhoneTvs(app, oneTv(), flowOf(true), scope) { DlnaPort(tv, flowOf(false)) { tv.picked() } }
        val told = mutableListOf<String>()
        tvs.port.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TvEvents::class.java)) { _, call, _ -> told += call.name } as TvEvents)
        val router = MediaRouter.getInstance(app)
        fun tap(): Dialog {
            assertEquals("left to Google's side", true, tvs.open(activity, dark = true))
            idle()
            return ShadowDialog.getLatestDialog()
        }
        try {
            val list = tap()
            assertEquals("a second tap opens a second one", list, tap())
            router.routes.single { it.name == "Den" }.select()
            idle()
            assertEquals("Den" to false, router.selectedRoute.name to list.isShowing)
            tv.events.onConnecting("Den")
            tv.events.onConnected("Den", address, back = false)
            tv.events.onBroken()
            tv.events.onConnected("Den", address, back = true)
            val card = tap()
            assertEquals("the card, not the list", true, card !== list && card.isShowing)
            card.dismiss()
            tvs.port.leave(stop = true)
            idle()
            assertEquals(true, router.selectedRoute.isDefault)
            val again = tap()
            assertEquals("listed once, however many taps", 1, router.routes.count { it.name == "Den" })
            activity.finish()
            again.dismiss()
            assertEquals(listOf("onConnecting", "onConnected", "onBroken", "onConnected", "onEnded"), told.filter { it != "onNear" })
            assertEquals("Google's library asked for", 0, NoLibrary.asked)
            assertEquals("a Cast TV made", null, GoogleTv::class.java.getDeclaredField("made").apply { isAccessible = true }.get(null))
        } finally {
            scope.cancel()
        }
    }

    /** The phone at home, with one DLNA TV there, "Den". */
    private fun oneTv() = object : DlnaSide {
        private val address = InetAddress.getByName("192.168.1.5") as Inet4Address

        override fun net() = DlnaNet(InetAddress.getByName("192.168.1.20") as Inet4Address, 24, false, { Socket() }) {}
        override fun search(net: DlnaNet) = flowOf(listOf(DlnaDevice(address, null, "Den", null, null, DlnaService("t", placeOf("http://192.168.1.5/a", address)!!, null), null, null, null, 100)))
    }

    // TEST CHANGED (4.7.1): Google's side is one that the player listens to.
    @Test
    @Config(shadows = [Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `with Google Play services the tap is left to Google's side, whose list has the DLNA TVs too`() {
        Play.services = ConnectionResult.SUCCESS
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val home = Home(app)
        val router = MediaRouter.getInstance(app)
        try {
            router.addProvider(home)
            home.has("Hall")
            val tvs = PhoneTvs(app, oneTv(), flowOf(true), scope) { error("made before a pick") }
            tvs.port.listen(nobody())
            assertEquals("a list of KJB's own", false, tvs.open(activity, dark = true))
            GoogleCast(app) {}.choose(activity, dark = true)
            repeat(20) {
                shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
                Thread.sleep(5)
            }
            val list = ShadowDialog.getLatestDialog().findViewById<ListView>(androidx.mediarouter.R.id.mr_chooser_list).adapter
            assertEquals(listOf("Den", "Hall"), List(list.count) { (list.getItem(it) as MediaRouter.RouteInfo).name })
        } finally {
            scope.cancel()
            router.removeProvider(home)
        }
    }

    private var told = 0

    /** A player that keeps nothing of what a TV says. */
    private fun nobody() = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TvEvents::class.java)) { _, _, _ -> null } as TvEvents

    /**
     * The sign tapped as the screens have it, with Google Play services as [now] and the player listening since they were as
     * [then]. At once, just before the library's time is up and after it: how often the list open says that Google Cast TVs
     * can't be shown, and which kinds of TV it has, null without one. [told] counts how often it is left to KJB's screens.
     */
    private fun tapped(then: Int, now: Int = then, answer: Task<CastContext> = Tasks.forException(IOException("made up")), meanwhile: (ActivityController<ComponentActivity>) -> Unit = {}): List<Pair<Int, List<String>?>> {
        NoLibrary.asked = 0
        NoLibrary.answer = answer
        Play.services = then
        PhoneTvs.of(app).port.listen(nobody())
        Play.services = now
        val screen = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        told = 0
        AndroidUiGraph(screen.get(), app.resources, ToastState.Detached).pickTv { told++ }
        fun words(view: View): List<String> = if (view is ViewGroup) view.children.flatMap(::words).toList() else listOfNotNull((view as? TextView)?.takeIf { it.isShown }?.text?.toString())
        return listOf(0L, 9_900L, 200L).mapIndexed { at, ms ->
            if (at == 1) meanwhile(screen)
            shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
            val list = (ShadowDialog.getLatestDialog() as? MediaRouteChooserDialog)?.takeIf { it.isShowing }
            list?.window?.decorView?.let(::words).orEmpty().count { it == "Google Cast TVs can't be shown right now. Check that Google Play services is up to date." } to list?.routeSelector?.controlCategories
        }
    }

    @Test
    @Config(shadows = [Play::class, NoLibrary::class], instrumentedPackages = ["com.google.android.gms.common", "com.google.android.gms.cast.framework"])
    fun `with Google Play services too old a tap opens KJB's own list at once, and says what is missing`() {
        assertEquals(List(3) { 1 to listOf(DLNA_CATEGORY) }, tapped(ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED))
        assertEquals("Google's library asked for", 0, NoLibrary.asked)
    }

    @Test
    @Config(shadows = [Play::class, NoLibrary::class], instrumentedPackages = ["com.google.android.gms.common", "com.google.android.gms.cast.framework"])
    fun `with Google Play services missing a tap opens KJB's own list at once, and nothing is said of them`() {
        assertEquals(List(3) { 0 to listOf(DLNA_CATEGORY) }, tapped(ConnectionResult.SERVICE_MISSING))
        assertEquals("Google's library asked for", 0, NoLibrary.asked)
    }

    @Test
    @Config(shadows = [Play::class, NoLibrary::class], instrumentedPackages = ["com.google.android.gms.common", "com.google.android.gms.cast.framework"])
    fun `Google Play services that came while the player runs open no list of Cast TVs that nobody listens to`() {
        assertEquals(List(3) { 0 to listOf(DLNA_CATEGORY) }, tapped(ConnectionResult.SERVICE_MISSING, now = ConnectionResult.SUCCESS))
        assertEquals("Google's library asked for", 0, NoLibrary.asked)
    }

    @Test
    @Config(shadows = [Play::class, NoLibrary::class], instrumentedPackages = ["com.google.android.gms.common", "com.google.android.gms.cast.framework"])
    fun `Google's library that refuses to start has KJB's own list open at once, and one that gives no answer once its time is up`() {
        assertEquals("refused", List(3) { 1 to listOf(DLNA_CATEGORY) }, tapped(ConnectionResult.SUCCESS))
        assertEquals("asked once", 1, NoLibrary.asked)
        ShadowDialog.getLatestDialog().dismiss()
        forget()
        val seen = tapped(ConnectionResult.SUCCESS, answer = TaskCompletionSource<CastContext>().task) { screen ->
            AndroidUiGraph(screen.get(), app.resources, ToastState.Detached).pickTv { told++ }
        }
        assertEquals("no answer", listOf(0 to null, 0 to null, 1 to listOf(DLNA_CATEGORY)), seen)
        assertEquals("a tap meanwhile, asked again", 1, NoLibrary.asked)
    }

    @Test
    @Config(shadows = [Play::class, NoLibrary::class], instrumentedPackages = ["com.google.android.gms.common", "com.google.android.gms.cast.framework"])
    fun `with the music on a Cast TV whose card can't open the screens say so, and no list opens that has no Stop for it`() {
        try {
            for (state in listOf(TvState.On("Hall"), TvState.Lost("Hall"), TvState.Phone(near = true), TvState.Connecting("Hall"))) {
                TvGraph.put(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Tv::class.java)) { _, call, _ -> if (call.name == "getState") MutableStateFlow(state) else false } as Tv)
                assertEquals("$state", List(3) { if (state.onPhone) 1 to listOf(DLNA_CATEGORY) else 0 to null }, tapped(ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED))
                assertEquals("$state, told", if (state.onPhone) 0 else 1, told)
                ShadowDialog.getLatestDialog()?.dismiss()
                forget()
            }
        } finally {
            TvGraph.put(null)
        }
    }

    @Test
    @Config(shadows = [Play::class, NoLibrary::class], instrumentedPackages = ["com.google.android.gms.common", "com.google.android.gms.cast.framework"])
    fun `a screen left while Google's library gives no answer gets no list`() {
        val seen = tapped(ConnectionResult.SUCCESS, answer = TaskCompletionSource<CastContext>().task) { it.pause().stop() }
        assertEquals(List(3) { 0 to null }, seen)
    }

    @Test
    @Config(shadows = [Play::class, HomeAddressTest.Networks::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `with working Google Play services the sign comes and goes as it did by Google's side alone`() {
        Play.services = ConnectionResult.SUCCESS
        val networks = Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        fun google() = GoogleTv(GoogleCast(app) {}, SystemClock::elapsedRealtime) {}
        try {
            val (alone, both) = listOf(google(), BothTvs(::google, { error("made before a pick") }, PhoneSide(app) {}.near(), scope)).map { port ->
                mutableListOf<Any?>().also { near ->
                    port.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TvEvents::class.java)) { _, call, with -> near.addAll(with.orEmpty().filter { call.name == "onNear" }) } as TvEvents)
                }
            }
            for (change in listOf(
                { networks.join(1, listOf(NetworkCapabilities.TRANSPORT_CELLULAR), "10.0.0.7") },
                { networks.join(2, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20") },
                { networks.join(3, listOf(NetworkCapabilities.TRANSPORT_ETHERNET), "192.168.1.21") },
                { networks.leave(2) },
                { networks.leave(3) },
                { networks.join(2, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20") },
            )) {
                change()
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(alone, both)
            }
            assertEquals(listOf<Any?>(false, true, false, true), both)
        } finally {
            scope.cancel()
        }
    }

    /** Google's library, which counts who asks for it. */
    @Implements(CastContext::class)
    class NoLibrary {
        companion object {
            var asked = 0
            var answer: Task<CastContext> = Tasks.forException(IOException("made up"))

            @JvmStatic
            @Implementation
            fun getSharedInstance(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") executor: Executor): Task<CastContext> {
                asked++
                return answer
            }

            @JvmStatic
            @Implementation
            fun getSharedInstance(): CastContext? = null.also { asked++ }
        }
    }

    @Test
    @Config(shadows = [NoSession::class], instrumentedPackages = ["com.google.android.gms.cast.framework"])
    fun `a Cast TV let go of while it was still connecting does not take the DLNA TV picked since with it`() {
        val router = MediaRouter.getInstance(app)
        val home = Home(app)
        val dlna = object : MediaRouteProvider(app) {}
        val ended = mutableListOf<String>()
        val google = GoogleCast(app) {}
        try {
            router.addProvider(home)
            router.addProvider(dlna)
            home.has("Hall")
            dlna.descriptor = MediaRouteProviderDescriptor.Builder().addRoute(MediaRouteDescriptor.Builder("Den", "Den").addControlFilter(IntentFilter().apply { addCategory(DLNA_CATEGORY) }).build()).build()
            shadowOf(Looper.getMainLooper()).idle()
            google.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CastTold::class.java)) { _, call, _ -> if (call.name == "onEnded") ended += call.name } as CastTold)
            fun pick(tv: String) = router.routes.single { it.name == tv }.select()
            pick("Hall")
            google.sessions.onSessionStarting(Shadow.newInstanceOf(CastSession::class.java))
            pick("Den")
            google.leave(stop = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Den", router.selectedRoute.name)

            pick("Hall")
            google.leave(stop = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("a Cast TV is let go of as before", true, router.selectedRoute.isDefault)
        } finally {
            router.removeProvider(home)
            router.removeProvider(dlna)
        }
    }

    @Test
    fun `KJB's TVs stay in KJB, nothing hands them to the phone's own picker`() {
        // What AndroidX's router looks for before it passes routes on (MediaTransferReceiver.isDeclared), and how other apps would ask for them.
        val merged = packages.getPackageInfo(app.packageName, PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS)
        assertEquals(emptyList<String>(), (merged.services.orEmpty().toList() + merged.receivers.orEmpty()).map { it.name }.filter { "mediarouter" in it })
        val asks = listOf("android.media.MediaRouteProviderService", "android.media.MediaRoute2ProviderService")
        assertEquals(emptyList<String>(), asks.filter { packages.queryIntentServices(Intent(it).setPackage(app.packageName), 0).isNotEmpty() })
        assertEquals(null, MediaRouter.getInstance(app).routerParams)
    }

    @Test
    @Config(shadows = [Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a phone whose Google Play services are updating or too old can cast all the same`() {
        for (services in listOf(ConnectionResult.SERVICE_UPDATING, ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED)) {
            forget()
            Play.services = services
            assertNotNull("no TV with $services", GoogleTv.of(app))
            assertEquals("with $services", true to true, AndroidUiGraph(app, app.resources, ToastState.Detached).features.run { casting to googleTvs })
        }
    }

    @Test
    @Config(shadows = [Play::class, HomeAddressTest.Networks::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a TV can be picked by itself once Google Play services have updated`() = comes(ConnectionResult.SERVICE_UPDATING)

    @Test
    @Config(shadows = [Play::class, HomeAddressTest.Networks::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a TV can be picked by itself once Google Play services are no longer too old`() = comes(ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED)

    private fun comes(services: Int) {
        forget()
        Play.services = services
        val near = mutableListOf<Any?>()
        Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java)).join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        val tv = GoogleTv.of(app)
        assertNotNull("no TV with $services", tv)
        tv!!.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TvEvents::class.java)) { _, call, with -> near.addAll(with.orEmpty().filter { call.name == "onNear" }) } as TvEvents)
        shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.SECONDS)
        assertEquals("near though not ready", listOf<Any?>(false), near)
        Play.services = ConnectionResult.SUCCESS
        shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS)
        assertEquals("near after the next ask", listOf<Any?>(false, true), near)
        assertSame("one for the process", tv, GoogleTv.of(app))
        val before = Play.asked
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.MINUTES)
        assertEquals("asked on though ready", before, Play.asked)
    }

    @Test
    @Config(shadows = [Play::class, HomeAddressTest.Networks::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `Google Play services ready while the phone is off its Wi-Fi bring no TV, the Wi-Fi's return does`() {
        Play.services = ConnectionResult.SERVICE_UPDATING
        val near = mutableListOf<Any?>()
        val lines = mutableListOf<String>()
        val networks = Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java))
        GoogleCast(app, lines::add).listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CastTold::class.java)) { _, _, with -> near += with.single() } as CastTold)
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.SECONDS)
        networks.leave(1)
        Play.services = ConnectionResult.SUCCESS
        shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS)
        assertEquals("near before both", setOf<Any?>(false), near.toSet())
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("near with both", true, near.last())
        assertEquals(listOf("cast: Google Play services aren't ready, 18", "cast: Google Play services are ready"), lines)
    }

    @Test
    @Config(shadows = [Play::class, HomeAddressTest.Networks::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a TV can be picked while the phone is on Wi-Fi, without a search for one`() {
        Play.services = ConnectionResult.SUCCESS
        val before = Play.asked
        val near = mutableListOf<Any?>()
        val told = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CastTold::class.java)) { _, _, with -> near += with.single() } as CastTold
        val networks = Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java))
        GoogleCast(app) {}.listen(told)
        networks.join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "192.168.1.20")
        shadowOf(Looper.getMainLooper()).idle()
        networks.leave(1)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf<Any?>(false, true, false), near)
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.MINUTES)
        assertEquals("Google Play services asked for once", before + 1, Play.asked)
        val flags = Regex("CALLBACK_FLAG_\\w+").findAll(File("src/main/java/app/lyrify/cast/GoogleTv.kt").readText()).map { it.value }.toList()
        assertEquals("the one search of KJB's own, for a TV that was missed", listOf("CALLBACK_FLAG_PERFORM_ACTIVE_SCAN"), flags)
    }

    /** The TVs the phone sees at home. */
    private class Home(context: Context) : MediaRouteProvider(context) {
        var asked: MediaRouteDiscoveryRequest? = null
        var picks = 0

        override fun onDiscoveryRequestChanged(request: MediaRouteDiscoveryRequest?) {
            asked = request
        }

        override fun onCreateRouteController(routeId: String): RouteController {
            picks++
            return object : RouteController() {}
        }

        fun has(vararg tvs: String) {
            val fits = IntentFilter().apply { addCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)) }
            descriptor = MediaRouteProviderDescriptor.Builder().addRoutes(tvs.map { MediaRouteDescriptor.Builder(it, it).addControlFilter(fits).build() }).build()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** A connection of the library's, by its public side alone: it knows no TV and does nothing but keep its volume. */
    @Implements(CastSession::class)
    class NoSession {
        @Implementation
        fun getCastDevice(): CastDevice? = null

        @Implementation
        fun getRemoteMediaClient(): RemoteMediaClient? = null

        var heard = false

        @Implementation
        fun addCastListener(listener: Cast.Listener) {
            heard = true
        }

        @Implementation
        fun removeCastListener(listener: Cast.Listener) = Unit

        @get:Implementation
        @set:Implementation
        var volume = 0.0

        @get:Implementation
        @set:Implementation
        var isMute = false
    }

    /** The session the library makes for the TV picked, from its start to its end. */
    private fun GoogleCast.session(on: () -> Unit = {}) {
        val session = Shadow.newInstanceOf(CastSession::class.java)
        sessions.onSessionStarting(session)
        sessions.onSessionStarted(session, "")
        on()
        sessions.onSessionEnded(session, CastStatusCodes.NETWORK_ERROR)
    }

    @Test
    @Config(shadows = [NoSession::class], instrumentedPackages = ["com.google.android.gms.cast.framework"])
    fun `the TV connected last is known again as it is picked, and one that got no connection is let go of`() {
        val router = MediaRouter.getInstance(app)
        val home = Home(app)
        val told = mutableListOf<String>()
        val google = GoogleCast(app) {}
        fun pick(tv: String) = router.routes.single { it.name == tv }.select()
        fun same() = told.last { it.startsWith("onStarting") }.substringBefore(",")
        try {
            router.addProvider(home)
            home.has("Den", "Hall")
            google.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CastTold::class.java)) { _, call, with -> told += call.name + with.orEmpty().drop(1).joinToString(prefix = " ") } as CastTold)
            pick("Hall")
            google.session()
            pick("Den")
            google.session()
            assertEquals("another TV", "onStarting false", same())
            google.session()
            assertEquals("the same TV", "onStarting true", same())

            router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
            google.search(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Den", router.selectedRoute.name)
            google.session()
            assertEquals("KJB's own pick", "onStarting true, true", told.last { it.startsWith("onStarting") })
            google.session()
            assertEquals("the person's", "onStarting true, false", told.last { it.startsWith("onStarting") })

            router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
            google.search(true)
            shadowOf(Looper.getMainLooper()).idle()
            told.clear()
            google.leave(stop = false)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("a tap on it would do nothing", true, router.selectedRoute.isDefault)
            assertEquals("its end", 1, told.count { it.startsWith("onEnded") })

            google.session()
            assertFalse("the library began it too late", told.any { it.startsWith("onStarting") })
            pick("Den")
            google.session()
            assertEquals("the person's own pick after it, not KJB's", listOf("false"), told.filter { it.startsWith("onStarting") }.map { it.substringAfter(", ") })
        } finally {
            google.search(false)
            router.removeProvider(home)
        }
    }

    @Test
    @Config(shadows = [NoSession::class], instrumentedPackages = ["com.google.android.gms.cast.framework"])
    fun `a connection given up that comes about only after the person's next pick is dropped, and theirs is told`() {
        val router = MediaRouter.getInstance(app)
        val home = Home(app)
        val told = mutableListOf<String>()
        val google = GoogleCast(app) {}
        fun pick(tv: String) = router.routes.single { it.name == tv }.select()
        try {
            router.addProvider(home)
            home.has("Den", "Hall")
            google.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CastTold::class.java)) { _, call, with -> told += call.name + with.orEmpty().drop(1).joinToString(prefix = " ") } as CastTold)
            pick("Den")
            google.session()
            router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
            google.search(true)
            google.leave(stop = false)
            shadowOf(Looper.getMainLooper()).idle()
            val late = Shadow.newInstanceOf(CastSession::class.java)
            val hall = Shadow.newInstanceOf(CastSession::class.java)
            val den = Shadow.newInstanceOf(CastSession::class.java)
            google.sessions.onSessionStarting(late)
            pick("Hall")
            google.sessions.onSessionStarting(hall)
            told.clear()

            google.sessions.onSessionStarted(late, "")
            assertEquals("told of the one given up", emptyList<String>(), told)
            assertFalse("attached", Shadow.extract<NoSession>(late).heard)
            google.sessions.onSessionStartFailed(late, CastStatusCodes.CANCELED)
            assertEquals("its failure", emptyList<String>(), told)

            // Hall was never connected: Den is still the TV connected last.
            pick("Den")
            google.sessions.onSessionStarting(den)
            assertEquals("onStarting true, false", told.single())
            google.sessions.onSessionStarted(hall, "")
            assertEquals("told of Hall", 1, told.size)
            assertFalse("Hall attached", Shadow.extract<NoSession>(hall).heard)
            google.sessions.onSessionStarted(den, "")
            assertTrue("theirs", Shadow.extract<NoSession>(den).heard && told.count { it.startsWith("onStarted") } == 1)
        } finally {
            google.search(false)
            router.removeProvider(home)
        }
    }

    @Test
    @Config(shadows = [NoSession::class], instrumentedPackages = ["com.google.android.gms.cast.framework"])
    fun `a connection given up that comes about with no pick after it is no pick, and is let go of`() {
        val router = MediaRouter.getInstance(app)
        val home = Home(app)
        val told = mutableListOf<String>()
        val left = mutableListOf<Boolean>()
        val google = GoogleCast(app) {}
        val port = GoogleTv(object : CastSide by google {
            override fun leave(stop: Boolean) {
                left += stop
                google.leave(stop)
            }
        }, { 0 }) {}
        try {
            router.addProvider(home)
            home.has("Den")
            port.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TvEvents::class.java)) { _, call, _ -> told += call.name } as TvEvents)
            router.routes.single { it.name == "Den" }.select()
            google.session()
            assertTrue("$told", "onConnecting" in told && "onConnected" in told)
            router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
            google.search(true)
            google.leave(stop = false)
            shadowOf(Looper.getMainLooper()).idle()
            told.clear()

            val late = Shadow.newInstanceOf(CastSession::class.java)
            google.sessions.onSessionStarting(late)
            assertEquals("let go of before it has come about", emptyList<Boolean>(), left)
            google.sessions.onSessionStarted(late, "")
            assertEquals("told", emptyList<String>(), told)
            assertEquals("let go of", listOf(false), left)
        } finally {
            google.search(false)
            router.removeProvider(home)
        }
    }

    @Test
    @Config(shadows = [NoSession::class], instrumentedPackages = ["com.google.android.gms.cast.framework"])
    fun `the TV connected last is searched for actively, found among others and picked, and the search is over then`() {
        val router = MediaRouter.getInstance(app)
        val home = Home(app)
        val told = mutableListOf<String>()
        val google = GoogleCast(app) {}
        fun picked() = router.selectedRoute.name.takeUnless { router.selectedRoute.isDefault }
        fun active() = home.asked?.isActiveScan == true
        try {
            router.addProvider(home)
            home.has("Den", "Hall")
            router.routes.single { it.name == "Den" }.select()
            google.session()
            router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
            home.picks = 0
            home.has()
            google.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CastTold::class.java)) { _, call, _ -> told += call.name } as CastTold)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("a search nobody asked for", false, active())

            google.search(true)
            home.has("Hall")
            assertEquals(true, active())
            assertEquals("another TV", null to false, picked() to ("onFound" in told))
            home.has("Hall", "Den")
            assertEquals("Den" to 1, picked() to told.count { it == "onFound" })
            assertEquals("searched for on", false, active())

            // There already, and still picked: only a new pick connects it.
            google.search(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Den" to 2, picked() to told.count { it == "onFound" })
            assertEquals("picked anew", 2, home.picks)

            router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
            home.has("Hall")
            google.search(true)
            google.search(false)
            home.has("Hall", "Den")
            assertEquals("found after the search was over", null to 2, picked() to told.count { it == "onFound" })
            assertEquals(false, active())
        } finally {
            google.search(false)
            router.removeProvider(home)
        }
    }

    @Test
    fun `songs go to the TV with their address, type and words, as one queue that ends with its last`() {
        val songs = listOf(
            TvSong(1, "http://192.0.2.1:9/a", "audio/flac", "One", "Wren", "Songs", "http://192.0.2.1:9/c", 1_000),
            TvSong(2, "http://192.0.2.1:9/b", "audio/mpeg", "Two", null, null, null, null),
        )
        val load = loadOf(songs, 42_000, play = false)
        assertEquals(listOf(42_000L, false, 0), listOf(load.currentTime, load.autoplay, load.queueData?.startIndex))
        assertEquals(listOf(42_000L, MediaStatus.REPEAT_MODE_REPEAT_OFF), listOf(load.queueData?.startTime, load.queueData?.repeatMode))
        val media = load.queueData?.items.orEmpty().map { it.media }
        assertEquals(songs.map { it.url to it.type }, media.map { it?.contentId to it?.contentType })
        assertEquals(
            listOf(listOf("One", "Wren", "Songs", "http://192.0.2.1:9/c"), listOf("Two", null, null, null)),
            media.map { it?.metadata }.map { shown ->
                listOf(MediaMetadata.KEY_TITLE, MediaMetadata.KEY_ARTIST, MediaMetadata.KEY_ALBUM_TITLE).map { shown?.getString(it) } + shown?.images?.firstOrNull()?.url?.toString()
            },
        )
        assertEquals("each plays by itself once it is its turn", listOf(true, true), load.queueData?.items?.map { it.autoplay })
    }

    @Test
    fun `Google's list of TVs and its card open over KJB's own theme, light and dark`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_Lyrify_Main)
        val selector = MediaRouteSelector.Builder().addControlCategory("a category").build()
        for (dark in listOf(true, false)) {
            for (fits in listOf(selector, null)) {
                // Made, never shown: only a dialog shown looks for TVs.
                assertEquals("dark $dark, ${if (fits == null) "card" else "list"}", null, runCatching { tvDialog(activity, dark, fits).create() }.exceptionOrNull())
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Config(shadows = [Play::class], instrumentedPackages = ["com.google.android.gms.common", "com.google.android.gms.cast.framework"])
    fun `a library that starts is given to who asked, and the log says nothing of a failure`() {
        Play.services = ConnectionResult.SUCCESS
        ShadowLog.clear()
        val made = Shadow.newInstanceOf(CastContext::class.java)
        val got = CoroutineScope(Dispatchers.Main.immediate).async { googleCast(app) { Tasks.forResult(made) } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("answered", true, got.isCompleted)
        assertSame(made, got.getCompleted())
        assertEquals(emptyList<String>(), ShadowLog.getLogs().map { it.msg }.filter { it.startsWith("cast: ") })
    }

    @Test
    fun `Google's list closes as its screen goes out of sight`() {
        val screen = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val google = GoogleCast(app) {}
        val told = mutableListOf<String>()
        google.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CastTold::class.java)) { _, call, _ -> told += call.name } as CastTold)
        google.choose(screen.get(), dark = true)
        assertEquals(true, google.choosing)
        assertEquals(false, "onClosed" in told)
        screen.pause().stop()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(false, google.choosing)
        assertEquals("told as closed", 1, told.count { it == "onClosed" })
    }

    @Test
    @Config(shadows = [NoSession::class], instrumentedPackages = ["com.google.android.gms.cast.framework"])
    fun `volume down on a muted Cast TV leaves it the volume it had, and a key above 0 ends its mute`() {
        val told = mutableListOf<Any?>()
        val google = GoogleCast(app) {}
        val port = GoogleTv(google, { 0 }) {}
        port.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TvEvents::class.java)) { _, call, with -> if (call.name == "onVolume") told += with[0] } as TvEvents)
        val session = Shadow.newInstanceOf(CastSession::class.java)
        val tv = Shadow.extract<NoSession>(session)
        tv.volume = 0.5
        tv.isMute = true
        google.sessions.onSessionStarting(session)
        google.sessions.onSessionStarted(session, "")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("as the phone shows it", 0f, told.last())
        port.setVolume(0f)
        assertEquals("down", 0.5 to true, tv.volume to tv.isMute)
        port.setVolume(0.25f)
        assertEquals("up", 0.25 to false, tv.volume to tv.isMute)
        port.setVolume(0f)
        assertEquals("down with the sound on", 0.0 to false, tv.volume to tv.isMute)
        google.sessions.onSessionEnded(session, CastStatusCodes.NETWORK_ERROR)
    }

    @Test
    @Config(shadows = [NoSession::class], instrumentedPackages = ["com.google.android.gms.cast.framework"])
    fun `a list opened while the TV is still connecting stays open once it is, and only the card counts as a place with a Stop`() {
        val router = MediaRouter.getInstance(app)
        val home = Home(app)
        val told = mutableListOf<String>()
        var now = 0L
        val google = GoogleCast(app) {}
        val port = GoogleTv(google, { now }) {}
        val screen = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        fun idle() = shadowOf(Looper.getMainLooper()).idle()
        try {
            router.addProvider(home)
            home.has("Den")
            port.listen(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TvEvents::class.java)) { _, call, with -> told += call.name + with.orEmpty().joinToString(prefix = " ") } as TvEvents)
            for (card in listOf(false, true)) {
                for (closed in listOf(false, true)) {
                    router.routes.single { it.name == "Den" }.select()
                    val session = Shadow.newInstanceOf(CastSession::class.java)
                    google.sessions.onSessionStarting(session)
                    if (!card) google.choose(screen, dark = true)
                    google.sessions.onSessionStarted(session, "")
                    if (card) google.choose(screen, dark = true)
                    idle()
                    assertEquals("card $card: open", true to card, google.choosing to google.card)
                    if (closed) ShadowDialog.getLatestDialog().dismiss()
                    idle()
                    now += 4_000
                    google.sessions.onSessionSuspended(session, 1)
                    port.onEnded(2156, CastReasonCodes.CASTING_STOPPED)
                    assertEquals("card $card, closed $closed", listOf("onBroken ", "onEnded $card"), told.takeLast(2))
                    google.sessions.onSessionEnded(session, CastStatusCodes.NETWORK_ERROR)
                    ShadowDialog.getLatestDialog().dismiss()
                    idle()
                    router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
                    idle()
                }
            }
        } finally {
            router.removeProvider(home)
        }
    }

    @Test
    fun `what the TV says went wrong is told in Google's own words, and no others`() {
        fun said(type: String?, reason: String?, code: Int?) = codeOf(MediaError.Builder().setType(type).setReason(reason).setDetailedErrorCode(code).build())
        assertEquals("LOAD_FAILED null 104", said(MediaError.ERROR_TYPE_LOAD_FAILED, null, 104))
        assertEquals("INVALID_REQUEST INVALID_MEDIA_SESSION_ID null", said(MediaError.ERROR_TYPE_INVALID_REQUEST, MediaError.ERROR_REASON_INVALID_MEDIA_SESSION_ID, null))
        assertEquals("ERROR OTHER_WORD 905", said(MediaError.ERROR_TYPE_ERROR, "PAPER_LANTERN", 905))
    }

    @Test
    fun `one file of KJB's names Google's library`() {
        val naming = (listOf("src/main/java", "src/debug/java") + SHARED_SOURCE_ROOTS).flatMap { root ->
            File(root).walkTopDown().filter { it.extension == "kt" && "com.google.android.gms.cast" in it.readText() }.map { it.name }
        }
        assertEquals(listOf("GoogleTv.kt"), naming)
    }

    @Test
    fun `Google's library is started from one place, GoogleTv's, and never as KJB starts`() {
        val calls = (listOf("src/main/java", "src/debug/java") + SHARED_SOURCE_ROOTS).flatMap { root ->
            File(root).walkTopDown().filter { it.extension == "kt" }.flatMap { file -> Regex("(?<!fun )(?<!\\[)\\bgoogleCast\\b").findAll(file.readText()).map { file.name } }
        }
        assertEquals(listOf("GoogleTv.kt"), calls)
        val taps = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.flatMap { file -> Regex("GoogleTv\\.of\\(\\w+\\)\\?\\.pick\\(").findAll(file.readText()).map { file.name } }
        assertEquals("the tap on the sign alone", listOf("AndroidUiGraph.kt"), taps.toList())
        for (start in listOf("Lyrify.kt", "ui/MainActivity.kt")) {
            assertEquals("$start names casting", false, "app.lyrify.cast" in File("src/main/java/app/lyrify/$start").readText())
        }
    }

    /** Why [ask] gave none, as its one line in the log says it, [afterS] seconds later. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun asked(afterS: Long = 0, ask: suspend () -> CastContext?): String {
        ShadowLog.clear()
        val answer = CoroutineScope(Dispatchers.Main.immediate).async { ask() }
        shadowOf(Looper.getMainLooper()).idleFor(afterS, TimeUnit.SECONDS)
        assertEquals("answered", true, answer.isCompleted)
        assertEquals("thrown", null, answer.getCompletionExceptionOrNull())
        assertEquals(null, answer.getCompleted())
        val lines = ShadowLog.getLogs().map { it.msg }.filter { it.startsWith("cast: ") }
        assertEquals("lines in the log: $lines", 1, lines.size)
        return lines.single().substringAfter("cast: Google's library did not start (").removeSuffix(")")
    }

    /** Google Play services on the phone, as [services] says. */
    @Implements(GoogleApiAvailability::class)
    class Play {
        @Implementation
        fun isGooglePlayServicesAvailable(@Suppress("UNUSED_PARAMETER") context: Context): Int = services.also { asked++ }

        companion object {
            var services = ConnectionResult.SUCCESS
            var asked = 0
        }
    }

    private companion object {
        const val STARTUP = "androidx.startup.InitializationProvider"
    }
}
