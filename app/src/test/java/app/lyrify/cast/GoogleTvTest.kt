package app.lyrify.cast

import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.activity.ComponentActivity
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
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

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
    private fun forget() = GoogleTv::class.java.getDeclaredField("made").apply { isAccessible = true }.set(null, null)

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

    @Test
    @Config(shadows = [Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `on a phone without Google Play services KJB can't cast, and asks for them only once a screen wants to know`() {
        for (services in listOf(ConnectionResult.SERVICE_DISABLED, ConnectionResult.SERVICE_INVALID, ConnectionResult.SERVICE_MISSING)) {
            Play.services = services
            assertEquals("a TV with $services", null, GoogleTv.of(app))
            assertEquals("parts with $services", null, tvParts(app))
        }
        val before = Play.asked
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.MINUTES)
        // As LyrifyApplication makes it when KJB starts.
        val graph = AndroidUiGraph(app, app.resources, ToastState.Detached)
        assertEquals("asked as KJB starts", before, Play.asked)
        assertEquals(false, graph.features.casting)
        assertEquals(before + 1, Play.asked)
    }

    @Test
    @Config(shadows = [Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `a phone whose Google Play services are updating or too old can cast all the same`() {
        for (services in listOf(ConnectionResult.SERVICE_UPDATING, ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED)) {
            forget()
            Play.services = services
            assertNotNull("no TV with $services", GoogleTv.of(app))
            assertEquals("with $services", true, AndroidUiGraph(app, app.resources, ToastState.Detached).features.casting)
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

    /** A connection of the library's, by its public side alone: it knows no TV and does nothing. */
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

        @Implementation
        fun getVolume(): Double = 0.0

        @Implementation
        fun isMute(): Boolean = false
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
