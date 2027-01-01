package app.lyrify.cast

import android.content.Context
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.children
import androidx.mediarouter.app.MediaRouteChooserDialog
import androidx.mediarouter.media.MediaControlIntent
import androidx.mediarouter.media.MediaRouteDescriptor
import androidx.mediarouter.media.MediaRouteDiscoveryRequest
import androidx.mediarouter.media.MediaRouteProvider
import androidx.mediarouter.media.MediaRouteProviderDescriptor
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import app.lyrify.R
import com.google.android.gms.cast.CastMediaControlIntent
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * AndroidX's one list with Google's TVs and DLNA ones ([DlnaRoutes]). Google's session side is stood in for by what its
 * reference says of it (SessionManager): a callback at the MediaRouter with a selector of the Cast category alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OneListTest {
    private val app = RuntimeEnvironment.getApplication()
    private val castCategory = CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
    private val failed = mutableListOf<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> failed += e })
    private val told = mutableListOf<String>()
    private val dlna = FakeTv(scope, { 0 })
    private val connected = mutableListOf<DlnaDevice>()

    /** A TV picked is told as ended before the pick is through. */
    private var refuses = false
    private val tvs = BothTvs({ null }, {
        DlnaPort(dlna, flowOf(false)) {
            connected += it
            dlna.picked()
            if (refuses) dlna.events.run {
                onConnecting("Den")
                onEnded(asked = false)
            }
        }
    }, MutableStateFlow(true), scope)
    private val router = MediaRouter.getInstance(app)
    private val cast = CastTvs(app)
    private lateinit var routes: DlnaRoutes
    private lateinit var activity: ComponentActivity

    /** What each search of the phone finds; it goes on till [over]. */
    private var there = emptyList<DlnaDevice>()
    private var over = false
    private var vpn = false
    private var breaks = false
    private var searches = 0
    private var nets = 0
    private var looking = 0
    private val side = object : DlnaSide {
        override fun net() = DlnaNet(HOME, 24, vpn, { Socket() }) {}.also { nets++ }

        override fun search(net: DlnaNet): Flow<List<DlnaDevice>> = flow {
            searches++
            looking++
            try {
                if (breaks) error("made up")
                emit(emptyList())
                emit(there)
                if (!over) awaitCancellation()
            } finally {
                looking--
            }
        }
    }

    @Before
    fun open() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_Lyrify_Main)
        router.addProvider(cast)
        routes = DlnaRoutes(app, side, tvs, { TvGraph.vpnHides.value = it }, scope)
        router.addProvider(routes)
        router.addCallback(
            MediaRouteSelector.Builder().addControlCategory(castCategory).build(),
            object : MediaRouter.Callback() {
                override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
                    told += "session side: ${route.name} added"
                }

                override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
                    told += "session side: ${route.name} selected"
                }

                override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
                    told += "session side: ${route.name} unselected"
                }
            },
            0,
        )
        idle()
    }

    @After
    fun close() {
        scope.cancel()
        TvGraph.vpnHides.value = false
        MediaRouter.resetGlobalRouter()
        assertEquals("a search that failed", emptyList<Throwable>(), failed)
    }

    /** Google's TVs, by their public side alone. */
    private inner class CastTvs(context: Context) : MediaRouteProvider(context) {
        var asked: MediaRouteDiscoveryRequest? = null

        /** Whether each request was for an active search; null for none any more. */
        val requests = mutableListOf<Boolean?>()

        override fun onDiscoveryRequestChanged(request: MediaRouteDiscoveryRequest?) {
            asked = request
            requests += request?.isActiveScan
        }

        override fun onCreateRouteController(routeId: String) = object : RouteController() {
            override fun onSelect() {
                told += "$routeId select"
            }

            override fun onUnselect(reason: Int) {
                told += "$routeId unselect"
            }
        }

        fun has(vararg tvs: String) {
            val fits = IntentFilter().apply { addCategory(castCategory) }
            descriptor = MediaRouteProviderDescriptor.Builder().addRoutes(tvs.map { MediaRouteDescriptor.Builder(it, it).addControlFilter(fits).build() }).build()
        }
    }

    private fun views(view: View): List<View> = listOf(view) + (view as? ViewGroup)?.children.orEmpty().flatMap(::views)

    /** A second on the phone's clock, after the search that a list wants has begun: the phone's network is asked for off the main thread. */
    private fun idle() {
        val main = shadowOf(Looper.getMainLooper())
        val before = searches
        val began = System.nanoTime()
        main.idle()
        while (routes.discoveryRequest?.selector?.hasControlCategory(DLNA_CATEGORY) == true && if (over) searches == before else looking == 0) {
            assertTrue("no search begun", System.nanoTime() - began < 30_000_000_000)
            main.idleFor(50, TimeUnit.MILLISECONDS)
            Thread.sleep(1)
        }
        repeat(20) { main.idleFor(50, TimeUnit.MILLISECONDS) }
    }

    private fun list(castAt: Map<String, String> = emptyMap()) =
        tvDialog(activity, dark = true, MediaRouteSelector.Builder().addControlCategory(castCategory).addControlCategory(DLNA_CATEGORY).build()) { tv -> castAt[tv.name].takeUnless { tv.supportsControlCategory(DLNA_CATEGORY) } }.also {
            it.show()
            idle()
        }

    private fun rows(list: android.app.Dialog) = views(list.window!!.decorView).filterIsInstance<ListView>().single()

    private fun names(list: android.app.Dialog) = rows(list).adapter.let { rows -> (0 until rows.count).map { (rows.getItem(it) as MediaRouter.RouteInfo).name } }

    private fun pick(tv: String) {
        val list = list()
        val rows = rows(list)
        val at = names(list).indexOf(tv)
        assertTrue("$tv in ${names(list)}", at >= 0)
        told.clear()
        rows.performItemClick(rows.adapter.getView(at, null, rows), at, 0)
        idle()
        assertEquals("open after the pick", false, list.isShowing)
    }

    private fun selected() = router.selectedRoute.takeUnless { it.isDefault }?.name

    /** How much of [view]'s height is in sight. */
    private fun seen(view: View) = Rect().let { if (view.isShown && view.getGlobalVisibleRect(it)) it.height() else 0 }

    private fun smallPhone(size: String) {
        RuntimeEnvironment.setQualifiers(size)
        RuntimeEnvironment.setFontScale(2f)
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    }

    @Test
    fun `both kinds stand in the one list, and Google's side hears nothing of a DLNA TV but that its own was left`() {
        cast.has("Hall")
        there = listOf(device("Den"))
        assertEquals("looked for before the list", null to 0, cast.asked to nets + searches)
        val list = list()
        assertEquals(listOf("Den", "Hall"), names(list))
        assertEquals("looking", true to 1, (cast.asked?.isActiveScan == true) to looking)
        list.dismiss()
        idle()
        assertEquals("looking on after the list", null to 0, cast.asked to looking)
        val done = nets to searches
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.MINUTES)
        assertEquals("the phone asked of its network again", done, nets to searches)
        assertEquals(listOf("session side: Hall added"), told)

        pick("Den")
        assertEquals(emptyList<String>(), told)
        assertEquals(listOf("Den"), connected.map { it.name })
        assertEquals("looking on after a pick", 0, looking)
        assertEquals("Den", selected())
        pick("Hall")
        assertEquals(listOf("Hall select", "session side: Hall selected"), told)
        assertEquals("the DLNA TV left", listOf("leave true"), dlna.calls)
        pick("Den")
        assertEquals(setOf("Hall unselect", "session side: Hall unselected"), told.toSet())
        assertEquals(2, connected.size)
    }

    @Test
    fun `a search that is wanted for Google's TVs alone looks for no DLNA TV`() {
        val callback = object : MediaRouter.Callback() {}
        router.addCallback(MediaRouteSelector.Builder().addControlCategory(castCategory).build(), callback, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        idle()
        assertEquals(true to 0, (cast.asked?.isActiveScan == true) to nets + searches)
    }

    @Test
    fun `a TV that is there both ways stands once, as a Cast TV, and one at another address stays`() {
        cast.has("Hall")
        there = listOf(device("Hall by DLNA", "192.168.1.5"), device("Den", "192.168.1.6"), device("Hall", "192.168.1.7"))
        val list = list(mapOf("Hall" to "192.168.1.5"))
        assertEquals("another one of the same name is another TV", listOf("Den", "Hall", "Hall"), names(list))
        cast.has()
        idle()
        assertEquals("Cast gone, it is there as it was", listOf("Den", "Hall", "Hall by DLNA"), names(list))
    }

    @Test
    fun `a TV without a name stands by its model, its maker or as a TV`() {
        there = listOf(device(null, "192.168.1.5", model = "Lantern"), device(null, "192.168.1.6", maker = "Made"), device(null, "192.168.1.7"))
        assertEquals(listOf("Lantern", "Made", "TV"), names(list()))
    }

    @Test
    fun `the card has the DLNA TV's name, its volume where it has one, and Stop`() {
        there = listOf(device("Den"))
        pick("Den")
        dlna.events.onConnecting("Den")
        dlna.events.onConnected("Den", HOME, back = false)
        dlna.events.onVolume(0.25f)
        idle()
        val card = tvDialog(activity, dark = true, selector = null)
        card.show()
        idle()
        val shown = views(card.window!!.decorView)
        assertEquals("its name", 1, shown.filterIsInstance<TextView>().count { it.text.toString() == "Den" })
        assertEquals(listOf(5 to 20), shown.filterIsInstance<SeekBar>().filter { it.isShown }.map { it.progress to it.max })
        router.selectedRoute.requestSetVolume(10)
        assertEquals("volume 0.5", dlna.calls.last())
        router.selectedRoute.requestUpdateVolume(1)
        assertEquals("volume 0.55", dlna.calls.last())
        dlna.events.onVolume(0f)
        idle()
        router.selectedRoute.requestUpdateVolume(-1)
        router.selectedRoute.requestSetVolume(0)
        assertEquals("nothing more sent at 0, as a muted TV counts", "volume 0.55", dlna.calls.last())
        dlna.events.onVolume(null)
        idle()
        assertEquals("a fixed volume", MediaRouter.RouteInfo.PLAYBACK_VOLUME_FIXED, router.selectedRoute.volumeHandling)
        tvs.setVolume(0.9f)
        assertEquals("a fixed volume after a key", null, tvs.card.value?.volume)
        dlna.calls.clear()
        shown.filterIsInstance<TextView>().single { it.text.toString().equals("Stop casting", ignoreCase = true) }.performClick()
        idle()
        assertEquals(listOf("leave true"), dlna.calls)
        assertEquals(null, selected())
    }

    @Test
    fun `another DLNA TV picked while one is connected is the one picked, and is not left with the first`() {
        there = listOf(device("Den"), device("Loft", "192.168.1.6"))
        pick("Den")
        dlna.events.onConnecting("Den")
        dlna.events.onConnected("Den", HOME, back = false)
        idle()
        pick("Loft")
        assertEquals(listOf("Den", "Loft"), connected.map { it.name })
        assertEquals("Loft" to DlnaCard(), selected() to tvs.card.value)
        assertEquals("left, the new one with it", emptyList<String>(), dlna.calls)
    }

    @Test
    fun `a DLNA TV that ended or was left by KJB is no longer the one picked, and can be picked again`() {
        there = listOf(device("Den"))
        for (end in listOf({ dlna.events.onEnded(asked = false) }, { tvs.leave(stop = false) })) {
            pick("Den")
            dlna.events.onConnecting("Den")
            dlna.events.onConnected("Den", HOME, back = false)
            idle()
            assertEquals("Den", selected())
            dlna.calls.clear()
            end()
            idle()
            assertEquals(null, selected())
            assertEquals("stopped though it is somebody else's", false, "leave true" in dlna.calls)
        }
        pick("Den")
        assertEquals(3, connected.size)
    }

    @Test
    fun `a DLNA TV that ended, refused or was left is no longer the one picked while the search still finds it`() {
        there = listOf(device("Den"))
        // As a list that is still open.
        router.addCallback(MediaRouteSelector.Builder().addControlCategory(DLNA_CATEGORY).build(), object : MediaRouter.Callback() {}, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        idle()
        fun connects() = dlna.events.run {
            onConnecting("Den")
            onConnected("Den", HOME, back = false)
        }
        val ends = mapOf(
            "refused at once" to {},
            "refused" to { dlna.events.run { onConnecting("Den").also { onEnded(asked = false) } } },
            "ended" to { connects().also { dlna.events.onEnded(asked = false) } },
            "left" to { connects().also { tvs.leave(stop = false) } },
            "stopped" to { connects().also { tvs.leaveDlna() } },
        )
        ends.entries.forEachIndexed { before, (how, end) ->
            refuses = before == 0
            pick("Den")
            assertEquals(how, before + 1, connected.size)
            if (!refuses) assertEquals(how, "Den", selected())
            end()
            idle()
            assertEquals(how, null, selected())
            assertEquals("$how: still found, as one to pick", listOf(MediaRouter.RouteInfo.CONNECTION_STATE_DISCONNECTED), router.routes.filter { it.name == "Den" }.map { it.connectionState })
            assertEquals(how, null, tvs.card.value)
        }
    }

    @Test
    fun `the card's slider and its volume keys set the TV's volume as the phone's keys do, each step from the one before`() {
        there = listOf(device("Den"))
        pick("Den")
        dlna.events.onConnecting("Den")
        dlna.events.onConnected("Den", HOME, back = false)
        dlna.events.onVolume(0.25f)
        idle()
        val card = tvDialog(activity, dark = true, selector = null)
        card.show()
        idle()
        val slider = views(card.window!!.decorView).filterIsInstance<SeekBar>().single { it.isShown }
        dlna.calls.clear()
        shadowOf(slider).onSeekBarChangeListener.run {
            onStartTrackingTouch(slider)
            slider.progress = 10
            onProgressChanged(slider, 10, true)
            onStopTrackingTouch(slider)
        }
        idle()
        repeat(2) { card.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)) }
        // What the TV says comes later.
        assertEquals(listOf("volume 0.5", "volume 0.55", "volume 0.6"), dlna.calls)
        tvs.setVolume(0.3f)
        idle()
        assertEquals("the phone's keys on the slider", 6, slider.progress)
        dlna.events.onVolume(0.4f)
        idle()
        assertEquals("what the TV says", 8, slider.progress)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `while a TV's volume can't be moved its card says so in place of the slider, on a small phone with large text too, for both kinds`() {
        cast.has("Hall")
        there = listOf(device("Den"))
        val state = MutableStateFlow<TvState>(TvState.Phone())
        TvGraph.put(object : Tv {
            override val state = state

            override fun leave() = Unit
        })
        fun words(card: android.app.Dialog) = views(card.window!!.decorView).filterIsInstance<TextView>().filter { it.text.startsWith("This TV's volume") && it.isShown }
        fun slider(card: android.app.Dialog) = card.findViewById<View>(androidx.mediarouter.R.id.mr_volume_slider).isShown
        fun says(at: String, card: android.app.Dialog): Int {
            assertEquals("$at: the line", 1, words(card).size)
            val line = words(card).single()
            assertEquals("$at: told by TalkBack as it comes", View.ACCESSIBILITY_LIVE_REGION_POLITE, line.accessibilityLiveRegion)
            val part = line.parent as View
            // On its side the phone is too low for all of it with the button: it scrolls there, as the list's lines do.
            val scrolls = part.canScrollVertically(1)
            assertFalse("$at: cut off upright", scrolls && "port" in at)
            val least = if (scrolls) line.totalPaddingTop + line.layout.getLineBottom(0) else line.height
            assertTrue("$at: the line in sight, ${seen(line)} of $least", least > 0 && seen(line) >= least)
            val shown = seen(line)
            part.scrollTo(0, line.height)
            assertFalse("$at: its end, scrolled to", part.canScrollVertically(1))
            assertEquals("$at: the slider", false, slider(card))
            val stop = card.findViewById<View>(android.R.id.button1)
            assertTrue("$at: the button", stop.height > 0 && seen(stop) == stop.height)
            return shown
        }
        try {
            for (size in listOf("w320dp-h480dp-port-xhdpi", "w480dp-h320dp-land-xhdpi")) {
                smallPhone(size)
                pick("Den")
                dlna.events.onConnecting("Den")
                dlna.events.onConnected("Den", HOME, back = false)
                dlna.events.onVolume(0.25f)
                state.value = TvState.On("Den")
                idle()
                val den = tvDialog(activity, dark = true, selector = null)
                den.show()
                idle()
                assertEquals("$size: it moves", 0 to true, words(den).size to slider(den))
                dlna.events.onVolume(null)
                state.value = TvState.On("Den", fixed = TvFixed.FOUND)
                idle()
                val shown = says("$size, Den", den)
                dlna.events.onVolume(0.3f)
                state.value = TvState.On("Den")
                idle()
                assertEquals("$size: it moves again", 0 to true, words(den).size to slider(den))
                den.dismiss()
                idle()

                pick("Hall")
                state.value = TvState.On("Hall", fixed = TvFixed.SAID)
                val hall = tvDialog(activity, dark = true, selector = null)
                hall.show()
                idle()
                assertEquals("$size: as much of it from the start", shown, says("$size, Hall", hall))
                hall.dismiss()
                idle()
            }
        } finally {
            TvGraph.put(null)
        }
    }

    @Test
    fun `with no DLNA TV and no VPN the list is AndroidX's own, and Google's TVs are looked for as they were with that`() {
        cast.has("Hall")
        val category = MediaRouteSelector.Builder().addControlCategory(castCategory).build()
        val own = MediaRouteChooserDialog(ContextThemeWrapper(activity, androidx.appcompat.R.style.Theme_AppCompat)).also { it.routeSelector = category }
        val both = tvDialog(activity, dark = true, MediaRouteSelector.Builder(category).addControlCategory(DLNA_CATEGORY).build())
        val seen = listOf(own, both).map { list ->
            cast.requests.clear()
            assertEquals("asked for before the list", null, cast.asked)
            list.show()
            val at = cast.requests.toList()
            idle()
            val views = views(list.window!!.decorView).filter { it.isShown }
            val looks = views.map { view -> listOf(view.javaClass.simpleName, view.id, view.left, view.top, view.width, view.height, (view as? TextView)?.text?.toString()) }
            val rows = names(list)
            list.dismiss()
            idle()
            listOf(at, cast.requests.toList(), rows, looks)
        }
        assertEquals(listOf("Hall"), seen[0][2])
        assertTrue("${seen[0][1]}", listOf(true) == seen[0][1].take(1) && seen[0][1].last() == null)
        seen[0].zip(seen[1]).forEach { (was, now) -> assertEquals(was, now) }
    }

    @Test
    fun `with a VPN on and no DLNA TV found the list says that it may hide some, and not once one is there`() {
        over = true
        val without = list()
        assertEquals("no VPN", false, line(without))
        without.dismiss()
        idle()
        vpn = true
        val list = list()
        assertEquals(true, line(list))
        assertEquals("told by TalkBack as it comes", View.ACCESSIBILITY_LIVE_REGION_POLITE, views(list.window!!.decorView).filterIsInstance<TextView>().single { it.text.startsWith("A VPN is on.") }.accessibilityLiveRegion)
        there = listOf(device("Den"))
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        idle()
        assertEquals(listOf("Den"), names(list))
        assertEquals("one found", false, line(list))
    }

    @Test
    fun `the line about the VPN stays as long as the list is open, also once AndroidX has given its search up, and goes with the list`() {
        over = true
        vpn = true
        val list = list()
        assertEquals(true, line(list))
        repeat(25) { idle() }
        assertEquals("still looking", null, cast.asked)
        assertEquals("only AndroidX's own advice is left", true, line(list))
        list.dismiss()
        idle()
        assertEquals("kept for the next list", false, TvGraph.vpnHides.value)
        vpn = false
        assertEquals("the next list, the VPN off", false, line(list()))
    }

    @Test
    fun `the list says that Google Cast TVs can't be shown, above the line about the VPN, as long as it is open, and the next one doesn't`() {
        over = true
        val words = listOf("Google Cast TVs can't be shown right now. Check that Google Play services is up to date.", "A VPN is on. It may hide some TVs.")
        fun lines(list: android.app.Dialog) = views(list.window!!.decorView).filterIsInstance<TextView>().filter { it.isShown && it.text.toString() in words }.sortedBy { line -> IntArray(2).also(line::getLocationInWindow)[1] }.map { it.text.toString() }
        fun open(notStarted: Boolean) = tvDialog(activity, dark = true, MediaRouteSelector.Builder().addControlCategory(DLNA_CATEGORY).build(), notStarted) { null }.also {
            it.show()
            idle()
        }
        val alone = open(notStarted = true)
        assertEquals("no VPN", words.take(1), lines(alone))
        there = listOf(device("Den"))
        repeat(3) { idle() }
        assertEquals("a TV found", listOf("Den") to words.take(1), names(alone) to lines(alone))
        alone.dismiss()
        idle()
        there = emptyList()
        vpn = true
        val both = open(notStarted = true)
        assertEquals(words, lines(both))
        repeat(25) { idle() }
        assertEquals("AndroidX has given its search up", words, lines(both))
        both.dismiss()
        idle()
        assertEquals("the next list", words.drop(1), lines(open(notStarted = false)))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `on a small phone with large text both lines leave room for a TV, upright and on its side, and for the OK of a search that found none`() {
        vpn = true
        fun open(size: String): android.app.Dialog {
            smallPhone(size)
            return tvDialog(activity, dark = true, MediaRouteSelector.Builder().addControlCategory(DLNA_CATEGORY).build(), notStarted = true) { null }.also { it.show() }
        }
        fun bothLines(list: android.app.Dialog) {
            val (cast, vpn) = listOf("Google Cast TVs can't be shown", "A VPN is on.").map { words -> views(list.window!!.decorView).filterIsInstance<TextView>().single { it.text.startsWith(words) } }
            val part = views(list.window!!.decorView).filterIsInstance<ScrollView>().single()
            val least = if (part.canScrollVertically(1)) cast.totalPaddingTop + cast.layout.getLineBottom(0) else cast.height
            assertTrue("${activity.resources.configuration.orientation}: the first line, ${seen(cast)} of $least", least > 0 && seen(cast) >= least)
            part.scrollTo(0, cast.height + vpn.height)
            assertEquals("${activity.resources.configuration.orientation}: the last line, scrolled to", vpn.height, seen(vpn))
        }
        for (size in listOf("w320dp-h480dp-port-xhdpi", "w480dp-h320dp-land-xhdpi")) {
            there = listOf(device("Den"), device("Loft", "192.168.1.6"))
            val list = open(size)
            idle()
            TvGraph.vpnHides.value = true
            idle()
            val row = rows(list).getChildAt(0)
            assertTrue("$size: a row", row != null && row.height > 0)
            assertEquals("$size: the first TV", row.height, seen(row))
            bothLines(list)
            assertEquals("$size: the first TV, the lines scrolled", row.height, seen(row))
            list.dismiss()
            idle()
        }
        there = emptyList()
        over = true
        val none = open("w320dp-h480dp-port-xhdpi")
        repeat(25) { idle() }
        val ok = none.findViewById<View>(androidx.mediarouter.R.id.mr_chooser_ok_button)
        assertTrue("no OK", ok.isShown && ok.height > 0)
        assertEquals("the OK", ok.height, seen(ok))
        bothLines(none)
    }

    @Test
    fun `the lines ask for no layout once they are out of the list, and are measured without it`() {
        over = true
        val list = tvDialog(activity, dark = true, MediaRouteSelector.Builder().addControlCategory(DLNA_CATEGORY).build(), notStarted = true) { null }.also { it.show() }
        idle()
        val part = views(list.window!!.decorView).filterIsInstance<ScrollView>().single()
        val column = part.parent as ViewGroup
        column.removeView(part)
        assertEquals("a layout of the list", null, runCatching { idle() }.exceptionOrNull())
        assertEquals("asked for a layout", false, part.isLayoutRequested)
        assertEquals("measured alone", null, runCatching { part.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.AT_MOST)) }.exceptionOrNull())
    }

    @Test
    fun `after a search that failed the open list searches again once it is asked to`() {
        over = true
        breaks = true
        there = listOf(device("Den"))
        val list = list()
        assertEquals(listOf("made up"), failed.map { it.message })
        failed.clear()
        assertEquals(emptyList<String>(), names(list))
        breaks = false
        router.addCallback(MediaRouteSelector.Builder().addControlCategory(MediaControlIntent.CATEGORY_LIVE_AUDIO).build(), object : MediaRouter.Callback() {}, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        idle()
        assertEquals(listOf("Den"), names(list))
    }

    @Test
    fun `devices that are new at each search don't make the list grow without end, and the real TV stays in it`() {
        over = true
        val list = list()
        val rows = List(6) { search ->
            there = listOf(device("Den")) + List(32) { device("Stray $search.$it", "192.168.1.9") }
            repeat(3) { idle() }
            router.routes.singleOrNull { it.name == "Den" }?.id
        }
        assertEquals("gone in between, and another row since", 1, rows.toSet().size)
        val names = names(list)
        assertEquals("the TV, the newest one", listOf(true, true), listOf("Den" in names, "Stray 5.31" in names))
        assertEquals(64, names.size)
    }

    private fun line(list: android.app.Dialog) = views(list.window!!.decorView).filterIsInstance<TextView>().single { it.text.toString() == "A VPN is on. It may hide some TVs." }.isShown

    private fun device(name: String?, at: String = "192.168.1.5", model: String? = null, maker: String? = null): DlnaDevice {
        val address = InetAddress.getByName(at) as Inet4Address
        return DlnaDevice(address, null, name, maker, model, DlnaService("t", placeOf("http://$at/a", address)!!, null), null, null, null, 100)
    }

    private companion object {
        val HOME = InetAddress.getByName("192.168.1.20") as Inet4Address
    }
}
