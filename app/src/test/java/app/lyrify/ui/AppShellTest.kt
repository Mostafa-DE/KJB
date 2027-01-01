package app.lyrify.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.media.MediaRouter2
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings as PhoneSettings
import android.view.ContextThemeWrapper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.lyrify.BuildConfig
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.SHARED_SOURCE_ROOTS
import app.lyrify.addon.KjbAddons
import app.lyrify.cast.GoogleTvTest
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.CampView
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FakeServer
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleSocket
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.JdbcHuddleLog
import app.lyrify.huddle.MemoryHuddle
import app.lyrify.huddle.NoSongFiles
import app.lyrify.huddle.Received
import app.lyrify.huddle.RecapSong
import app.lyrify.huddle.Sent
import app.lyrify.huddle.SocketLink
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SongFilesPort
import app.lyrify.huddle.campLink
import app.lyrify.huddle.tempPhotos
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.lyrics.Removal
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Transport
import app.lyrify.player.playerUi
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockItemSetting
import app.lyrify.settings.DockStyle
import app.lyrify.settings.DockTab
import app.lyrify.settings.HuddleSettings
import app.lyrify.settings.NavSettings
import app.lyrify.settings.PlayerUiSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import app.lyrify.settings.SettingsSection
import app.lyrify.settings.SettingsStore
import app.lyrify.stats.InsightsPage
import app.lyrify.stats.fakeInsightsPage
import java.lang.reflect.Proxy
import java.security.SecureRandom
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import java.io.File
import app.lyrify.player.PlayerGraph
import app.lyrify.audio.LiveEq
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.media.CurrentTrack
import app.lyrify.media.Player
import com.google.android.gms.common.ConnectionResult

/**
 * The shell's kept roots and the tab it opens on next time (area council u1, 2026-12-02): a dock destination's root
 * taken off the bar is let go of, the others stay kept; a dock switch writes nothing to settings.json, KJB leaving the
 * screen writes the tab it shows. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class AppShellTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val built = mutableMapOf<DockTab, Int>()
    private val disposed = mutableMapOf<DockTab, Int>()

    @Test
    fun aRootTakenOffTheBarIsLetGoOfAndTheOthersStayKept() {
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        var reachable by mutableStateOf(setOf(DockTab.LIBRARY, DockTab.PLAYLISTS, DockTab.SEARCH, DockTab.TOOLS))
        compose.setContent { Roots(nav, reachable) }
        compose.waitForIdle()
        listOf(DockTab.PLAYLISTS, DockTab.SEARCH, DockTab.LIBRARY).forEach { tab ->
            compose.runOnUiThread { nav.select(tab) }
            compose.waitForIdle()
        }
        assertEquals(emptyMap<DockTab, Int>(), disposed)
        // Playlists off the bar (Settings > Display > Bottom bar), as the shell tells the navigator and the page layer.
        compose.runOnUiThread {
            reachable = setOf(DockTab.LIBRARY, DockTab.SEARCH, DockTab.TOOLS)
            nav.dock(listOf(DockTab.LIBRARY), reachable)
        }
        compose.waitForIdle()
        assertEquals(mapOf(DockTab.PLAYLISTS to 1), disposed)
        assertEquals(mapOf(DockTab.LIBRARY to 1, DockTab.PLAYLISTS to 1, DockTab.SEARCH to 1), built)
        // Back on the bar, it is built again only once it shows.
        compose.runOnUiThread {
            reachable = setOf(DockTab.LIBRARY, DockTab.PLAYLISTS, DockTab.SEARCH, DockTab.TOOLS)
            nav.dock(listOf(DockTab.LIBRARY, DockTab.PLAYLISTS), reachable)
        }
        compose.waitForIdle()
        assertEquals(1, built[DockTab.PLAYLISTS])
        compose.runOnUiThread { nav.select(DockTab.PLAYLISTS) }
        compose.waitForIdle()
        assertEquals(2, built[DockTab.PLAYLISTS])
    }

    /** U2b council r1 N10: what is left of a swipe begun on a leaf that left mid-swipe is a back for no one under it. */
    @Test
    fun aSwipeBegunOnALeafThatLeavesMidSwipeCommitsNoBackOnTheViewsOrThePagesUnderIt() {
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        var leaf by mutableStateOf(false)
        compose.setContent {
            val pages = remember { SeekableTransitionState(pageLayerOf(nav.state)) }
            val swipe = remember { BackSwipe() }
            CompositionLocalProvider(LocalNavigator provides nav) {
                PagesBack(nav, pages, swipe, reduced = true)
                PageLayers(pages, swipe, rtl = false, reduced = true) { Box(Modifier.fillMaxSize()) }
                ViewsBack(nav, swipe, reduced = true)
                if (leaf) PredictiveBack { events -> events.collect {} }
            }
        }
        compose.runOnUiThread {
            nav.open(Page.Huddle())
            nav.show(FullScreen.FullLyrics)
        }
        compose.waitForIdle()
        val back = compose.activity.onBackPressedDispatcher
        // The leaf comes over the view's Back, as a view's own sheet does, and leaves as the swipe on it is under way.
        fun leftMidSwipe() {
            compose.runOnUiThread { leaf = true }
            compose.waitForIdle()
            compose.runOnUiThread {
                back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
                back.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 0.5f, BackEventCompat.EDGE_LEFT))
            }
            compose.waitForIdle()
            compose.runOnUiThread { leaf = false }
            compose.waitForIdle()
            compose.runOnUiThread { back.onBackPressed() }
            compose.waitForIdle()
        }
        fun pressBack() {
            compose.runOnUiThread { back.onBackPressed() }
            compose.waitForIdle()
        }

        leftMidSwipe()
        assertEquals(listOf<FullScreen>(FullScreen.FullLyrics), nav.state.views)
        pressBack()
        assertEquals(emptyList<FullScreen>(), nav.state.views)
        leftMidSwipe()
        assertEquals(listOf<Page>(Page.Huddle()), nav.state.pages)
        pressBack()
        assertEquals(emptyList<Page>(), nav.state.pages)
    }

    @Test
    fun aBackSwipePassesOverATabThePhoneDoesNotOfferAndIsNoneWhenOnlyThatIsLeft() {
        // Opened with no way back kept, so only the tabs before Huddle say where Back goes: Tools' root, but for the rule.
        val nav = Navigator(NavState.start(DockTab.PLAYLISTS).open(Page.Huddle()), offers = { it != DockTab.TOOLS })
        lateinit var pages: SeekableTransitionState<PageLayer>
        compose.setContent {
            pages = remember { SeekableTransitionState(pageLayerOf(nav.state)) }
            val swipe = remember { BackSwipe() }
            CompositionLocalProvider(LocalNavigator provides nav) {
                PagesBack(nav, pages, swipe, reduced = false)
                PageLayers(pages, swipe, rtl = false, reduced = false) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.waitForIdle()
        val back = compose.activity.onBackPressedDispatcher
        compose.runOnUiThread {
            back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 0.5f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
        assertEquals("under the finger", DockTab.PLAYLISTS, pages.targetState.tab)
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitForIdle()
        assertEquals(NavState.start(DockTab.PLAYLISTS), nav.state)
        assertFalse("nothing is left: the phone's back leaves the app", back.hasEnabledCallbacks())
        compose.runOnUiThread {
            nav.open(Page.Huddle(), keepOrigin = true)
            nav.select(DockTab.PLAYLISTS)
            nav.open(Page.Huddle(), keepOrigin = true)
            nav.back()
        }
        compose.waitForIdle()
        assertEquals(DockTab.PLAYLISTS, nav.state.tab)
        assertFalse("Tools, empty, is not left behind", back.hasEnabledCallbacks())
    }

    @Test
    @Config(shadows = [GoogleTvTest.Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun androidsFeaturesAreAllOnSoItsAppHidesNothing() {
        // The graph MainActivity builds; read by its text, so a flag added later is checked too (IosShellTest's mirror).
        val graph = AndroidUiGraph(compose.activity, compose.activity.resources, ToastState())
        // Casting is the phone's: Google Play services are there.
        GoogleTvTest.Play.services = ConnectionResult.SUCCESS
        val features = graph.features.toString()
        assertFalse(features, "=false" in features)
        // The song files every other reader of HuddleGraph has, so KeptPostcard and they never disagree.
        assertSame(HuddleGraph.files(compose.activity), graph.songFiles)
        assertEquals("Settings' rows for song files, and the song files", graph.songFiles !== NoSongFiles, graph.features.songFiles)
        // The Camp's sheets play and read "My speaker is late" through the app's own player and output (U2g).
        assertSame(PlayerGraph.connection(compose.activity), graph.player)
        assertSame(LiveEq.of(compose.activity).output, graph.output)
    }

    @Test
    fun aDockSwitchWritesNothingAndLeavingTheScreenKeepsTheTabShownOutsideTheSettings() {
        val context = compose.activity
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        compose.setContent { LastTabAtStop(nav) }
        compose.waitForIdle()
        listOf(DockTab.SEARCH, DockTab.TOOLS, DockTab.PLAYLISTS).forEach { tab ->
            compose.runOnUiThread { nav.select(tab) }
            compose.waitForIdle()
        }
        assertEquals(DockTab.LIBRARY, StartCopy.tab(context))
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        // The next start opens on it; settings.json does not hold it, so coming back sends the screens no new settings.
        assertEquals(DockTab.PLAYLISTS, StartCopy.tab(context))
        assertFalse("lastTab" in SettingsJson.encode(Settings()))
        assertTrue("remember(context) { StartCopy.tab(context) }" in File("src/main/java/app/lyrify/ui/AndroidShell.kt").readText())
    }

    @Test
    fun aSettingsWriteAskedForAsKjbLeavesTheScreenIsNotDroppedWithTheActivity() {
        // A Back press ends the activity right after a change: its composition's scope is cancelled before a dispatched
        // launch would run, and DataStore runs the change in the caller's job (u1fix review).
        val app = File("src/main/java/app/lyrify/ui/MainActivity.kt").readText()
        val write = "onSettings = { change -> scope.launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) {"
        assertTrue(write, write in app)
    }

    @Test
    fun theAiCountsAreCountedOnceAtTheStartThenOnlyWhereTheyShow() {
        // Counted once at the start as before (no "All done" the first time Tools or the AI page opens), then only where
        // they show or the dock's dot needs them, never in MainActivity (area council u1, item 9). The first count waits
        // for the ledger's first read: an empty ledger before it would count 0 and stay "All done" (Grok on w1fix).
        val shell = File("src/main/java/app/lyrify/ui/AndroidShell.kt").readText()
        listOf(
            "val aiCounted = state.aiWaitingShows || ai.hold == AiHold.NOT_ALLOWED",
            "produceState<Pair<Int, Int>?>(null, ledger, ledgerRead, ai.enabled, aiCounted) {",
            "if (ledgerRead && ai.enabled && (aiCounted || value == null)) {",
        ).forEach { assertTrue(it, it in shell) }
        val app = File("src/main/java/app/lyrify/ui/MainActivity.kt").readText()
        assertFalse("AiQueue.of" in app)
        listOf(
            "val stored by ledger.ledger.collectAsStateWithLifecycle(initialValue = null)",
            "val read = stored ?: return@produceState",
            "ledgerRead = withoutBooks != null,",
        ).forEach { assertTrue(it, it in app) }
    }

    @Test
    fun eachDockItemIsOneTalkBackStopThatIsClickableAndCarriesItsNameAndSelection() {
        // bp1's dump on the phone (2026-12-02): an item's click and its name on two nodes. Both looks, both trees.
        val tabs = listOf(DockTab.LIBRARY, DockTab.PLAYLISTS, DockTab.SEARCH, DockTab.TOOLS)
        var style by mutableStateOf(DockStyle.STANDARD)
        compose.setContent { LyrifyTheme { Dock(tabs, DockTab.SEARCH, style, dot = true, onSelect = {}, capsule = Modifier, itemTarget = { Modifier }) } }
        val names = tabs.associateBy { dockItemName(runBlocking { getString(it.label) }, sharedWords("nav_attention").takeIf { _ -> it == DockTab.TOOLS }) }
        DockStyle.entries.forEach { shown ->
            compose.runOnUiThread { style = shown }
            compose.waitForIdle()
            listOf(false, true).forEach { unmerged ->
                val where = "$shown, ${if (unmerged) "unmerged" else "merged"}"
                val clickable = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick), useUnmergedTree = unmerged).fetchSemanticsNodes()
                val labelled = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription), useUnmergedTree = unmerged).fetchSemanticsNodes()
                assertEquals(where, clickable.map { it.id }, labelled.map { it.id })
                assertEquals(where, names.keys.toList(), clickable.map { it.config[SemanticsProperties.ContentDescription].single() })
                clickable.forEach { node ->
                    val tab = names.getValue(node.config[SemanticsProperties.ContentDescription].single())
                    assertEquals(where, Role.Tab, node.config[SemanticsProperties.Role])
                    assertEquals("$where, $tab", tab == DockTab.SEARCH, node.config[SemanticsProperties.Selected])
                    // Its name is said once: no text of its own under it.
                    assertFalse(where, SemanticsProperties.Text in node.config)
                }
            }
        }
    }

    @Test
    fun theAppSetsItsCoversAtStartBeforeAnyScreenIsDrawn() {
        // u-plan.md D4: the Application's onCreate sets coverPort; SongCover and backdropArt read it, and fail unset.
        assertSame(AndroidCovers, runCatching { coverPort }.getOrNull())
        // Read from the source too: the port lives the whole sandbox, so an earlier class's MainActivity could have set it.
        val start = File("src/main/java/app/lyrify/Lyrify.kt").readText().substringAfter("class LyrifyApplication : Application()").substringAfter("override fun onCreate() {", "")
        assertTrue(start.substringBefore("\n    }\n").contains("\n        coverPort = AndroidCovers\n"))
    }

    @Test
    fun theAppSetsItsGraphAtStartAndAScreenWithNoGraphProvidedReadsIt() {
        // u-plan.md D4: the Application's onCreate sets uiGraph, LocalUiGraph's default; a provider still overrides it.
        val graph = runCatching { uiGraph }.getOrNull()
        assertTrue("$graph", graph is AndroidUiGraph)
        var read: UiGraph? = null
        compose.setContent { read = LocalUiGraph.current }
        compose.waitForIdle()
        assertSame(graph, read)
    }

    @Test
    fun aFullScreenKeepsTheDialogThemesDimBehindItAndAConfirmDialogDrawsItsOwnScrim() {
        // FullScreen (Tones' song picker) is the dialog window it was before U2d0a, the theme's dim behind it as it fades
        // in and out; ConfirmDialog's window has no dim, as it draws its own scrim.
        var confirming by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalLedger provides rememberUpdatedState(LedgerState()), LocalToasts provides remember { ToastState() }) {
                LyrifyTheme {
                    SongPickerScreen(LedgerState(), onDismiss = {}, onPick = {})
                    if (confirming) ConfirmDialog("Delete Rook's tone?", "Delete", "Cancel", onConfirm = {}, onDismiss = {})
                }
            }
        }
        compose.waitForIdle()
        val picker = checkNotNull(ShadowDialog.getLatestDialog().window).attributes
        val themeDim = ShadowDialog.getLatestDialog().context.obtainStyledAttributes(intArrayOf(android.R.attr.backgroundDimAmount))
            .run { getFloat(0, 0f).also { recycle() } }
        assertTrue("$themeDim", themeDim > 0f)
        assertTrue(picker.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0)
        assertEquals(themeDim, picker.dimAmount, 0f)
        confirming = true
        compose.waitForIdle()
        val confirm = checkNotNull(ShadowDialog.getLatestDialog().window).attributes
        assertTrue(confirm !== picker)
        assertEquals(0f, confirm.dimAmount, 0f)
    }

    @Test
    fun theSharedHelpersWithNoGraphProvidedReadAndChangeTheAppsOwnStores() {
        // Call sites of uiGraph's members: the settings, the library, the playlists and Favourites the app keeps are
        // what the shared helpers show, and a change through them is the app's. Each wait ends in an assertion.
        val app = compose.activity.application
        val rook = song("Music/Rook/Lantern.mp3")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val library = LibraryGraph.putRepository(LibraryRepository(FakeLibrarySource(SongsRead.Songs(listOf(rook))), flowOf(Settings()), scope))
        val playlists = LibraryGraph.playlists(app)
        val before = runBlocking { Lyrify.settings(app).settings.first() }.library
        val made = runBlocking { playlists.create("Rook's", listOf(rook.ref)) }
        try {
            runBlocking { assertTrue(Lyrify.settings(app).update { it.copy(library = it.library.copy(showFileNames = !before.showFileNames)) }) }
            runBlocking { assertTrue(playlists.setSongs(listOf(rook.ref), true)) }
            var ui: LibraryUi? = null
            var settings: Settings? = null
            var store: SettingsStore? = null
            var change: (((Settings) -> Settings) -> Unit)? = null
            var favourite = false
            compose.setContent {
                CompositionLocalProvider(LocalLedger provides rememberUpdatedState(LedgerState()), LocalToasts provides remember { ToastState() }) {
                    ui = rememberLibraryUi()
                    settings = rememberSettings()
                    store = rememberSettingsStore()
                    change = rememberSettingsChange()
                    favourite = rememberHeart(rook.ref).first
                }
            }
            runCatching { compose.waitUntil(5_000) { ui?.library != null && favourite && ui?.playlists?.playlists.orEmpty().any { it.id == made?.id } && settings?.library?.showFileNames != before.showFileNames } }
            assertEquals(listOf(rook.ref), ui?.library?.songs?.map { it.ref })
            assertTrue(ui?.playlists?.playlists.orEmpty().any { it.id == made?.id })
            assertTrue(favourite)
            assertEquals(!before.showFileNames, settings?.library?.showFileNames)
            assertEquals(!before.showFileNames, ui?.settings?.library?.showFileNames)
            assertEquals(!before.showFileNames, runBlocking { store?.settings?.first() }?.library?.showFileNames)
            compose.runOnIdle { change?.invoke { it.copy(library = it.library.copy(showFileNames = before.showFileNames)) } }
            runCatching { compose.waitUntil(5_000) { runBlocking { Lyrify.settings(app).settings.first() }.library.showFileNames == before.showFileNames } }
            assertEquals(before.showFileNames, runBlocking { Lyrify.settings(app).settings.first() }.library.showFileNames)
        } finally {
            runBlocking {
                Lyrify.settings(app).update { it.copy(library = before) }
                playlists.setSongs(listOf(rook.ref), false)
                made?.let { playlists.delete(it.id) }
            }
            LibraryGraph.putRepository(library)
            scope.cancel()
        }
    }

    @Test
    fun theHuddleHelpersWithNoGraphProvidedReadTheAppsHuddleCampAndTheMatcherItHasNow() {
        // The app graph reads HuddleGraph at each use: a matcher put in place after the app started is the one shown.
        val app = compose.activity.application
        val matcher = CardMatcher(listOf(song("Music/Rook/Lantern.mp3")))
        val before = HuddleGraph.putMatcher(MutableStateFlow(matcher))
        try {
            var huddle: Huddle? = null
            var camp: Camp? = null
            var read: CardMatcher? = null
            var graph: UiGraph? = null
            compose.setContent {
                huddle = rememberHuddle()
                camp = rememberCamp()
                read = rememberCardMatcher()
                graph = LocalUiGraph.current
            }
            compose.waitForIdle()
            assertSame(HuddleGraph.huddle(app), huddle)
            assertSame(HuddleGraph.camp(app), camp)
            assertSame(matcher, read)
            assertSame(HuddleGraph.files(app), graph?.songFiles)
            assertSame(HuddleGraph.unmetered, graph?.unmetered)
        } finally {
            HuddleGraph.putMatcher(before)
        }
    }

    @Test
    fun theHuddleHelpersReadTheProvidedGraphsHuddleCampSongFilesAndNetwork() {
        // A provider's Huddle, Camp, matcher, song files and network are what Huddle's state, the Camp's view and a friend's
        // song button use, never the app's. Each wait ends in an assertion.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val huddle = Huddle(MemoryHuddle(HuddleState(name = "Kit")), FakeServer(), "kjb-huddle.up.railway.app", listOf("kjb-huddle.up.railway.app"), { 0L }, SecureRandom(), scope, JdbcHuddleLog(), photos = tempPhotos(), opens = { true })
        val asked = mutableListOf<Pair<String, CardSong>>()
        val files = object : SongFilesPort by NoSongFiles {
            override suspend fun getCopy(friendId: String, song: CardSong): Boolean = false.also { asked += friendId to song }
        }
        val unmetered = MutableStateFlow(false)
        val matcher = CardMatcher(listOf(song("Music/Kit/Harbour.mp3")))
        var read: CardMatcher? = null
        val camp = Camp(campLink(huddle), HuddleGraph.files(compose.activity.application), scope, ticks = { 0L }, bootMs = { 0L })
        var campView: CampView? = null
        val wren = Friend("f1", "Wren", "out-f1", "in-f1", "ok", "ik", "join-f1", addedAt = 1, level = 2)
        val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
        val waiting = IncomingFile("Zm9vYmFyYmF6cXV4MTIzNA", "f1", lantern, SongFile("audio:mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 1_000, 1, 9_000_000), FileStage.WAITING, at = 6)
        val toasts = ToastState()
        var copy by mutableStateOf<CopyState>(CopyState.Offer)
        var name: String? = null
        try {
            compose.setContent {
                val app = rememberAndroidUiGraph(toasts)
                val graph = remember(app) {
                    object : UiGraph by app {
                        override val settings = object : SettingsStore {
                            override val settings = flowOf(Settings(huddle = HuddleSettings(wifiOnly = true)))

                            override suspend fun update(change: (Settings) -> Settings): Boolean = true
                        }
                        override val huddle = huddle
                        override val camp = camp
                        override val cardMatcher = MutableStateFlow(matcher)
                        override val songFiles = files
                        override val unmetered = unmetered
                    }
                }
                CompositionLocalProvider(LocalUiGraph provides graph, LocalToasts provides toasts) {
                    LyrifyTheme {
                        name = rememberHuddleState()?.name
                        read = rememberCardMatcher()
                        campView = rememberCampView()
                        FriendSongButton(wren, lantern, PeekOffer.Missing, copy, onPlay = {})
                    }
                }
            }
            runCatching { compose.waitUntil(5_000) { name != null } }
            assertEquals("Kit", name)
            assertSame(matcher, read)
            camp.putView(CampView(CampPhase.INVITED))
            runCatching { compose.waitUntil(5_000) { campView?.phase == CampPhase.INVITED } }
            assertEquals(CampPhase.INVITED, campView?.phase)
            compose.onNodeWithText("Get Wren's copy").performClick()
            runCatching { compose.waitUntil(5_000) { toasts.current != null } }
            assertEquals(listOf("f1" to lantern), asked)
            assertEquals("Couldn't reach Huddle. Check your connection and try again.", toasts.current?.toast?.text)
            copy = CopyState.File(waiting)
            compose.waitForIdle()
            compose.onNodeWithText("Waiting for Wi-Fi to get the song file").assertExists()
            unmetered.value = true
            compose.waitForIdle()
            compose.onNodeWithText("Getting the song…").assertExists()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aKeptPostcardSaysWhereItsFileIsFromTheProvidedGraphsSongFilesAndNetwork() {
        // A postcard's file words come from the provider's song files and network, never the app's.
        val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
        val file = SongFile("audio:mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 1_000, 1, 9_000_000)
        val waiting = IncomingFile("Zm9vYmFyYmF6cXV4MTIzNA", "f1", lantern, file, FileStage.WAITING, at = 6)
        val files = object : SongFilesPort by NoSongFiles {
            override val cards = MutableStateFlow(mapOf(waiting.fileId to waiting))
        }
        val unmetered = MutableStateFlow(false)
        val kept = Received("m1", "f1", 5, Card(CardKind.SONG, listOf(lantern), file = file), opened = true)
        val toasts = ToastState()
        compose.setContent {
            val app = rememberAndroidUiGraph(toasts)
            val graph = remember(app) {
                object : UiGraph by app {
                    override val settings = object : SettingsStore {
                        override val settings = flowOf(Settings(huddle = HuddleSettings(wifiOnly = true)))

                        override suspend fun update(change: (Settings) -> Settings): Boolean = true
                    }
                    override val songFiles = files
                    override val unmetered = unmetered
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph, LocalToasts provides toasts) {
                LyrifyTheme { KeptPostcard(kept, "Wren", Color(0xFF884422), matcher = null, tilt = 0f, onOpen = {}, onPlay = {}) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("From Wren").assertExists()
        compose.onNodeWithText("Waiting for Wi-Fi to get the song file").assertExists()
        unmetered.value = true
        compose.waitForIdle()
        compose.onNodeWithText("Waiting for the song file").assertExists()
    }

    @Test
    fun anInviteSharesAndCopiesItsLinkThroughTheProvidedGraphAndSaysCopiedOnlyWhenThePhoneDoesNot() {
        // Share link and Copy link go to the graph's share sheet and clipboard: a phone that says it copied (Android 13 and
        // later) gets no second word, one that does not gets Link copied, and only a share sheet that could not open is
        // said, as ShareSheets.kt's say(Shared) says it. Each wait ends in an assertion; a message that must not come is
        // watched for until the button is enabled again, which the sheet does only after its message has gone.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val huddle = Huddle(MemoryHuddle(HuddleState(name = "Kit")), FakeServer(), "kjb-huddle.up.railway.app", listOf("kjb-huddle.up.railway.app"), { 0L }, SecureRandom(), scope, JdbcHuddleLog(), photos = tempPhotos(), opens = { true })
        val copied = mutableListOf<Pair<String, String>>()
        val shared = mutableListOf<String>()
        var saysItself = true
        var opens = true
        val toasts = ToastState()
        val saved = SaveableStateRegistry(null) { true }
        try {
            compose.setContent {
                val app = rememberAndroidUiGraph(toasts)
                val graph = remember(app) {
                    object : UiGraph by app {
                        override val huddle = huddle
                        override val shareSheet = object : ShareSheet {
                            override fun shareText(text: String): Boolean = opens.also { shared += text }

                            override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String): Shared = error("Share link shares no song")
                        }

                        override fun copyText(label: String, text: String): Boolean = saysItself.also { copied += label to text }
                    }
                }
                CompositionLocalProvider(LocalUiGraph provides graph, LocalToasts provides toasts, LocalSaveableStateRegistry provides saved) {
                    LyrifyTheme { InviteTicketSheet(null, onDismiss = {}) }
                }
            }
            // The sheet shows once Huddle's state is read, after its first frame.
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("Copy link")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Copy link").performClick()
            runCatching { compose.waitUntil(5_000) { copied.isNotEmpty() } }
            runCatching { compose.waitUntil(5_000) { toasts.current != null || compose.onAllNodes(hasText("Copy link") and isEnabled()).fetchSemanticsNodes().isNotEmpty() } }
            assertEquals(listOf("Huddle"), copied.map { it.first })
            assertEquals(null, toasts.current)
            saysItself = false
            compose.onNodeWithText("Copy link").performClick()
            runCatching { compose.waitUntil(5_000) { toasts.current != null } }
            assertEquals("Link copied", toasts.current?.toast?.text)
            // One ticket, one link: the second Copy hands over the link the first made.
            val link = copied.first().second
            assertEquals(listOf(link, link), copied.map { it.second })
            // The message sits over the sheet's buttons until it goes.
            toasts.current?.dismiss()
            runCatching { compose.waitUntil(5_000) { toasts.current == null } }
            val message = "Join me on KJB, so we can send each other songs. This link is for one person: $link"
            compose.onNodeWithText("Share link").performClick()
            runCatching { compose.waitUntil(5_000) { shared.isNotEmpty() } }
            runCatching { compose.waitUntil(5_000) { toasts.current != null || compose.onAllNodes(hasText("Share link") and isEnabled()).fetchSemanticsNodes().isNotEmpty() } }
            assertEquals(listOf(message), shared)
            assertEquals(null, toasts.current)
            opens = false
            compose.onNodeWithText("Share link").performClick()
            runCatching { compose.waitUntil(5_000) { toasts.current != null } }
            assertEquals(listOf(message, message), shared)
            assertEquals(Toast(sharedPlural("share_failed", 1), R.drawable.ic_error, Tone.ERROR), toasts.current?.toast)
            // The ticket kept across a turn of the phone is a random UUID: 36 characters, version 4.
            val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
            assertEquals(1, saved.performSave().values.flatten().filterIsInstance<String>().count(uuid::matches))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun theAppsGraphCopiesToTheClipboardSayingItselfOnAndroid13AndLaterAndSharesTextInTheShareSheet() {
        val app = compose.activity
        val graph = AndroidUiGraph(app, app.resources, ToastState())
        assertTrue(graph.copyText("Huddle", "https://kjb-huddle.up.railway.app/i/abc"))
        val clip = app.getSystemService(ClipboardManager::class.java)?.primaryClip
        assertEquals("Huddle", clip?.description?.label)
        assertEquals("https://kjb-huddle.up.railway.app/i/abc", clip?.getItemAt(0)?.text)
        assertTrue(graph.shareSheet.shareText("Join me"))
        val chooser = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser?.action)
        // From an Activity (MainActivity's graph): in its task, no new one.
        assertEquals(0, (chooser?.flags ?: -1) and Intent.FLAG_ACTIVITY_NEW_TASK)
        val send = chooser?.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        assertEquals(Intent.ACTION_SEND, send?.action)
        assertEquals("Join me", send?.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun aGraphOnAWrappedActivitySharesInTheActivitysTask() {
        // A themed or localized context around the Activity (a dialog's, a sheet's) still starts the chooser in its task.
        val app = compose.activity
        assertTrue(AndroidUiGraph(ContextThemeWrapper(app, app.theme), app.resources, ToastState()).shareSheet.shareText("Join me"))
        val chooser = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser?.action)
        assertEquals(0, (chooser?.flags ?: -1) and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test
    fun theComposedGraphSharesInItsActivitysTask() {
        lateinit var graph: UiGraph
        compose.setContent { graph = rememberAndroidUiGraph(ToastState()) }
        compose.waitForIdle()
        assertTrue(graph.shareSheet.shareText("Join me"))
        val chooser = Shadows.shadowOf(compose.activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser?.action)
        assertEquals(0, (chooser?.flags ?: -1) and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test
    fun theAppStartGraphSharesFromTheApplicationAndCopies() {
        // The graph Lyrify.onCreate makes holds the Application, not an Activity: a screen with no graph provided shares
        // through it, and Android 9+ refuses an Activity start from there without a new task.
        val app = ApplicationProvider.getApplicationContext<Application>()
        val graph = uiGraph
        assertTrue(runCatching { graph.shareSheet.shareText("Join me") }.getOrElse { throw AssertionError("share threw $it") })
        val chooser = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser?.action)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, (chooser?.flags ?: 0) and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals("Join me", chooser?.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue(graph.copyText("Huddle", "https://kjb-huddle.up.railway.app/i/abc"))
        assertEquals("Huddle", app.getSystemService(ClipboardManager::class.java)?.primaryClip?.description?.label)
    }

    // Android 11, as beforeAndroid13TheAppsGraphCopiesAndLeavesTheWordToTheScreen.
    @Test
    @Config(sdk = [30])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun playOnOpensTheOutputPanelElseBluetoothsSettingsElseSaysNoneOpened() {
        val app = compose.activity
        val graph = AndroidUiGraph(app, app.resources, ToastState())
        // So the row takes the tap.
        assertNull(graph.outputButton)
        assertTrue(graph.playOn())
        val panel = Shadows.shadowOf(app).nextStartedActivity
        assertEquals("com.android.settings.panel.action.MEDIA_OUTPUT", panel?.action)
        assertEquals(app.packageName, panel?.getStringExtra("com.android.settings.panel.extra.PACKAGE_NAME"))
        // A phone without the panel, then one without either.
        Shadows.shadowOf(app.application).checkActivities(true)
        assertFalse(graph.playOn())
        val settings = ComponentName("com.android.settings", "com.android.settings.Bluetooth")
        Shadows.shadowOf(app.packageManager).run {
            addActivityIfNotPresent(settings)
            addIntentFilterForActivity(settings, IntentFilter(PhoneSettings.ACTION_BLUETOOTH_SETTINGS).apply { addCategory(Intent.CATEGORY_DEFAULT) })
        }
        assertTrue(graph.playOn())
        assertEquals(PhoneSettings.ACTION_BLUETOOTH_SETTINGS, Shadows.shadowOf(app).nextStartedActivity?.action)
    }

    // Android 15, this class's own, takes 14's branch too: another SDK would keep a sandbox of its own (see below).
    @Test
    fun playOnFromAndroid14OpensTheSystemsSwitcherAndThePanelOnlyWhenItSaysNo() {
        val app = compose.activity
        val graph = AndroidUiGraph(app, app.resources, ToastState())
        var opens = true
        // Robolectric's switcher always says no, so the phone's service behind it is stood in for.
        val service = Class.forName("android.media.IMediaRouterService")
        val answers = Proxy.newProxyInstance(service.classLoader, arrayOf(service)) { _, method, _ -> if (method.name == "showMediaOutputSwitcherWithRouter2") opens else null }
        val router = MediaRouter2.getInstance(app)
        val before = ReflectionHelpers.getField<Any?>(router, "mMediaRouterService")
        ReflectionHelpers.setField(router, "mMediaRouterService", answers)
        try {
            assertTrue(graph.playOn())
            assertEquals("the switcher opened, so no panel", null, Shadows.shadowOf(app).nextStartedActivity)
            opens = false
            assertTrue(graph.playOn())
            assertEquals("com.android.settings.panel.action.MEDIA_OUTPUT", Shadows.shadowOf(app).nextStartedActivity?.action)
        } finally {
            ReflectionHelpers.setField(router, "mMediaRouterService", before)
        }
    }

    // As PlayerViewTest's Android 11 test, so CI's one test JVM reuses that sandbox: each new SDK and graphics pair keeps
    // another ~100 MB there (UpdatesTest ran out of memory).
    @Test
    @Config(sdk = [30])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun beforeAndroid13TheAppsGraphCopiesAndLeavesTheWordToTheScreen() {
        val app = compose.activity
        assertFalse(AndroidUiGraph(app, app.resources, ToastState()).copyText("Huddle", "https://kjb-huddle.up.railway.app/i/abc"))
        val clip = app.getSystemService(ClipboardManager::class.java)?.primaryClip
        assertEquals("Huddle", clip?.description?.label)
        assertEquals("https://kjb-huddle.up.railway.app/i/abc", clip?.getItemAt(0)?.text)
    }

    @Test
    fun aSentPostcardSaysFromYouAndNotDeliveredUntilItIs() {
        val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
        var kept by mutableStateOf(Sent("m2", "f1", 5, Card(CardKind.SONG, listOf(lantern)), delivered = false))
        compose.setContent {
            val toasts = remember { ToastState() }
            CompositionLocalProvider(LocalUiGraph provides rememberAndroidUiGraph(toasts), LocalToasts provides toasts) {
                LyrifyTheme { KeptPostcard(kept, "Wren", Color(0xFF884422), matcher = null, tilt = 0f, onOpen = {}, onPlay = {}) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("From you").assertExists()
        compose.onNodeWithText("From Wren").assertDoesNotExist()
        compose.onNodeWithText("Not delivered").assertExists()
        kept = kept.copy(delivered = true)
        compose.waitForIdle()
        compose.onNodeWithText("Not delivered").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [30, 31, 32])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun beforeAndroid13TheRealShellOpensAndHearsOfTheDownloadsAddon() {
        val app = compose.activity.application
        grantAsAtInstall(app)
        val downloads = hasContentDescription("Downloads") and isSelectable()
        showShell(Tour(), track = null, settings = Settings(nav = NavSettings(setupDone = true), display = DisplaySettings(dock = listOf(DockTab.LIBRARY, DockTab.DOWNLOADS, DockTab.TOOLS).map { DockItemSetting(it, shown = true) })))
        compose.waitUntil("the bar without the add-on", 10_000) { said(hasContentDescription("Library") and isSelectable()) && !said(downloads) }
        val addon = KjbAddons.DOWNLOADS.packageName
        Shadows.shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = addon; applicationInfo = ApplicationInfo().apply { packageName = addon } })
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:$addon")))
        compose.waitUntil("the add-on, just installed, on the bar", 10_000) { said(downloads) }
    }

    @Test
    @Config(sdk = [30], shadows = [RefusesNetworkCallback::class])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theRealShellOpensOnAPhoneThatRefusesTheNetworkCallback() = withRefusedNetworkCallback(times = Int.MAX_VALUE) {
        grantAsAtInstall(compose.activity.application)
        val closed = runCatching {
            showShell(Tour(), track = null)
            compose.waitUntil("the shell shows", 10_000) { said(hasContentDescription("Library") and isSelectable()) }
        }.exceptionOrNull()
        assertNull("KJB closed as it opened", closed)
    }

    @Test
    @Config(sdk = [30], shadows = [RefusesNetworkCallback::class])
    fun aNetworkCallbackThePhoneRefusesIsAskedForAgainEachMinuteTillItIsTakenAndTellsTheSocket() = withRefusedNetworkCallback(times = 2) {
        val main = Shadows.shadowOf(Looper.getMainLooper())
        main.idleFor(Duration.ofSeconds(59))
        assertEquals("not before its minute", 1, RefusesNetworkCallback.refusals)
        main.idleFor(Duration.ofSeconds(1))
        assertEquals("refused again", 0 to 0, RefusesNetworkCallback.refusals to RefusesNetworkCallback.taken.size)
        main.idleFor(Duration.ofMinutes(1))
        assertEquals("taken", 1, RefusesNetworkCallback.taken.size)
        assertEquals(
            "the log's lines: one refusal, not one each minute, and that it was taken",
            listOf("huddle: the phone refused the network callback, asked again each minute", "huddle: the phone took the network callback"),
            ShadowLog.getLogsForTag(LOG_TAG).map { it.msg }.filter { "network callback" in it },
        )
        val socket = Huddle::class.java.getDeclaredField("socket").apply { isAccessible = true }.get(HuddleGraph.huddle(compose.activity)) as HuddleSocket
        var left = false
        socket.open()
        HuddleSocket::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(
            socket,
            object : SocketLink {
                override fun send(text: String): Boolean = true
                override fun close(code: Int) = Unit
                override fun cancel() {
                    left = true
                }
            },
        )
        // The phone tells every callback it holds, so one it was never given hears nothing.
        val phone = Shadows.shadowOf(compose.activity.getSystemService(ConnectivityManager::class.java))
        val network = ShadowNetwork.newInstance(1)
        try {
            phone.networkCallbacks.forEach { it.onAvailable(network) }
            assertTrue("the socket moves to the new network", left)
            val wifi = ShadowNetworkCapabilities.newInstance().also { Shadows.shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
            phone.networkCallbacks.forEach { it.onCapabilitiesChanged(network, wifi) }
            assertTrue("Wi-Fi", HuddleGraph.unmetered.value)
        } finally {
            socket.close()
        }
    }

    /**
     * [block] with Huddle's graph made anew as MainActivity makes it, on a phone that refuses its network callback the first
     * [times]. Then the phone takes it, so no retry is left waiting for a later test, and the graph is put back.
     */
    private fun withRefusedNetworkCallback(times: Int, block: () -> Unit) {
        RefusesNetworkCallback.refusals = times
        RefusesNetworkCallback.taken.clear()
        val made = listOf("huddle", "camp", "files", "filesStart", "push", "matcher", "photos", "campLog").map { HuddleGraph::class.java.getDeclaredField(it).apply { isAccessible = true } }
        val before = made.map { it.get(HuddleGraph) }
        val unmetered = HuddleGraph.unmetered.value
        val app = compose.activity.application
        val main = Shadows.shadowOf(Looper.getMainLooper())
        made.forEach { it.set(HuddleGraph, null) }
        try {
            runBlocking { Lyrify.background.launch { HuddleGraph.huddle(app) }.join() }
            assertEquals("refused as KJB opened", times - 1, RefusesNetworkCallback.refusals)
            block()
        } finally {
            RefusesNetworkCallback.refusals = 0
            main.idleFor(Duration.ofMinutes(1))
            // One more refusal is ready for whoever still asks.
            RefusesNetworkCallback.refusals = 1
            main.idleFor(Duration.ofMinutes(1))
            RefusesNetworkCallback.taken.forEach(app.getSystemService(ConnectivityManager::class.java)::unregisterNetworkCallback)
            made.zip(before).forEach { (field, value) -> field.set(HuddleGraph, value) }
            HuddleGraph.unmetered.value = unmetered
        }
        assertEquals("taken once, and no retry left", 1 to 1, RefusesNetworkCallback.taken.size to RefusesNetworkCallback.refusals)
    }

    @Test
    fun theFirstRunTourFindsSearchToolsAndTheDocksCapsuleOnTheRealShell() {
        // The marks are the shell's to pass (Dock has no defaults for them): without them the tour skips Search and Tools,
        // and a song it points at may sit under the bar (Tour.kt dockStop, TourTargets.chrome).
        val tour = Tour()
        showShell(tour, track = null)
        compose.waitForIdle()
        assertEquals(1, tour.targets.of(TourStop.SEARCH).size)
        assertEquals(1, tour.targets.of(TourStop.TOOLS).size)
        assertEquals(1, tour.targets.chrome().size)
        assertEquals(1, tour.targets.of(TourStop.TABS).size)
        // Library's Songs marks its rows, for the tour's Play a song: a late song times out here, a missing mark fails below.
        compose.waitUntil("Library's song shows", 5_000) { compose.onAllNodesWithContentDescription("Paper Lantern", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, tour.targets.of(TourStop.SONG).size)
        // Nothing is loaded, so there is no bar to point at.
        assertEquals(0, tour.targets.of(TourStop.NOW_BAR).size)
        // What the shell says it has: a song in the library, none in KJB's player.
        val plan = compose.runOnUiThread { tour.start().let { tour.state?.plan }.also { tour.skip() } }
        assertEquals(listOf(TourStop.TABS, TourStop.SONG, TourStop.NOW_BAR, TourStop.SEARCH, TourStop.TOOLS), plan)
    }

    @Test
    fun theTourOnTheRealShellNamesOnlyWhatThisPhonesKjbHas() {
        val stops = mapOf(TourStop.TABS to "tour_tabs_body_folder", TourStop.SEARCH to "tour_search_body_names", TourStop.TOOLS to "tour_tools_body_few")
        val tour = Tour(TourState(plan = stops.keys.toList()))
        // Held: the tour asks for a frame for as long as it shows, so nothing here is ever idle.
        compose.mainClock.autoAdvance = false
        showShell(tour, track = null) { it.copy(phoneAccess = false, lyricsSearch = false, coversTags = false, tones = false, ai = false) }
        for ((stop, words) in stops) {
            compose.waitUntil("the tour's $stop says $words", 10_000) {
                compose.mainClock.advanceTimeByFrame()
                compose.onAllNodes(hasText(sharedWords(words))).fetchSemanticsNodes().isNotEmpty()
            }
            compose.runOnUiThread { tour.next() }
        }
    }

    @Test
    fun backOverTheRealShellEndsTheTourAndKjbStaysOpen() {
        val tour = Tour(TourState())
        compose.mainClock.autoAdvance = false
        showShell(tour, track = null)
        compose.waitUntil("the tour shows", 10_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodes(hasText(sharedWords("tour_skip"))).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertNull(tour.state)
        assertTrue("told as seen", tour.ended)
        assertFalse(compose.activity.isFinishing)
    }

    @Test
    @Config(sdk = [30, 31, 34, 36])
    fun thePhonesBackClosesWhatsNewOverTheRealShell() {
        grantAsAtInstall(compose.activity.application)
        showShell(Tour(), track = null, settings = Settings(nav = NavSettings(setupDone = true, tourSeen = true, whatsNewSeen = 1)))
        val skip = hasContentDescription(sharedWords("whats_new_skip"))
        compose.waitUntil("What's new shows", 30_000) { said(skip) }
        compose.settle()
        compose.phonesBack()
        compose.settle()
        assertFalse("What's new is still there", said(skip))
        assertTrue("Back was the page's too", said(hasContentDescription("Paper Lantern, Wren", substring = true)))
        assertFalse(compose.activity.isFinishing)
    }

    private fun frames(count: Int) = repeat(count) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        compose.mainClock.advanceTimeByFrame()
    }

    @Test
    @Config(sdk = [30, 31, 34, 36])
    fun aBackSwipeThatBeginsOnTheCardsClosesWhatsNew() {
        grantAsAtInstall(compose.activity.application)
        showShell(Tour(), track = null, settings = Settings(nav = NavSettings(setupDone = true, tourSeen = true, whatsNewSeen = 1)))
        val skip = hasContentDescription(sharedWords("whats_new_skip"))
        val cards = hasAnyAncestor(isDialog()) and SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        val density = compose.density.density
        fun top() = compose.onNode(skip).getUnclippedBoundsInRoot().top.value
        fun card() = compose.onNode(cards).fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value()
        var down = 0L
        // As Android sends it to the window on top.
        fun finger(action: Int, x: Float, y: Float) = compose.runOnUiThread {
            if (action == MotionEvent.ACTION_DOWN) down = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x * density, y * density, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            WindowInspector.getGlobalWindowViews().last().dispatchTouchEvent(event)
            event.recycle()
            if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE) down = 0
        }
        val lost = mutableListOf<String>()
        // Frames from the finger's end to Back: around the same frame, and around the cards' own end (19).
        val gaps = (0..3) + (16..22)
        // Before Android 16 Back is a key, which follows no finger.
        val swipes = if (Build.VERSION.SDK_INT >= 36) listOf(false, true) else listOf(false)
        for (swipe in swipes) for (number in 1..2) for (way in listOf(null, 36f, -36f)) for (gap in gaps) {
            compose.mainClock.autoAdvance = true
            compose.waitUntil("What's new shows", 30_000) { said(skip) }
            compose.settle()
            if (number == 2) compose.onNodeWithText(sharedWords("tour_next")).performClick()
            compose.settle()
            val rest = top()
            val place = compose.onNode(cards).getUnclippedBoundsInRoot()
            // In Android's zone for Back (30 dp from the edge, config_backGestureInset), on the cards.
            val x = if (way == null || way > 0) 20f else 412f - 20f
            val y = (place.top + place.bottom).value / 2
            assertTrue("the finger misses the cards at $place", x > place.left.value && x < place.right.value)
            compose.mainClock.autoAdvance = false
            val at = card()
            var moved = 0f
            try {
                if (way != null) {
                    finger(MotionEvent.ACTION_DOWN, x, y)
                    frames(1)
                    repeat(3) {
                        finger(MotionEvent.ACTION_MOVE, x + way * (it + 1) / 3, y)
                        frames(1)
                    }
                    moved = card() - at
                }
            } finally {
                if (down != 0L) finger(MotionEvent.ACTION_CANCEL, x + (way ?: 0f), y)
            }
            frames(gap)
            compose.phonesBack(swipe)
            var lowest = rest
            repeat(40) {
                frames(1)
                if (said(skip)) lowest = maxOf(lowest, top())
            }
            val case = "sdk ${Build.VERSION.SDK_INT}, card $number, finger ${way ?: "none"} dp, swipe $swipe, gap ${gap * 16} ms: cards moved $moved, sheet from $rest to at most $lowest, ${if (said(skip)) "there at ${top()}" else "gone"}"
            // On the first card only a finger to the left has a card to turn.
            if (way != null && (number == 2 || way < 0)) assertTrue("the finger wasn't on the cards: $case", moved != 0f)
            if (said(skip)) {
                lost += case
                compose.mainClock.autoAdvance = true
                compose.settle()
                compose.phonesBack()
            }
            compose.mainClock.autoAdvance = true
            compose.waitUntil("What's new is gone", 10_000) { !said(skip) }
            assertFalse(compose.activity.isFinishing)
        }
        assertEquals("Back lost", "", lost.joinToString("\n"))
        assertTrue("Back was the page's too", said(hasContentDescription("Paper Lantern, Wren", substring = true)))
    }

    @Test
    @Config(sdk = [30, 31, 34, 36])
    fun fromItsFirstSightOnThePhonesBackClosesWhatsNewAsItRises() {
        grantAsAtInstall(compose.activity.application)
        showShell(Tour(), track = null, settings = Settings(nav = NavSettings(setupDone = true, tourSeen = true, whatsNewSeen = 1)))
        val handle = hasTestTag(SHEET_HANDLE_TAG)
        val after = (0..30).associateWith { stage ->
            compose.mainClock.autoAdvance = true
            compose.waitUntil("What's new is gone", 10_000) { drawn(handle) == 0 }
            compose.mainClock.autoAdvance = false
            var waited = 0
            while (drawn(handle) == 0 && waited++ < 400) frames(1)
            frames(stage)
            val seen = compose.onNode(handle, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y < compose.onNode(isDialog()).fetchSemanticsNode().size.height
            compose.phonesBack()
            frames(40)
            val there = drawn(handle) == 1
            compose.mainClock.autoAdvance = true
            compose.settle()
            if (drawn(handle) == 1) compose.phonesBack()
            seen to there
        }
        // Before anyone saw it, Back doesn't answer it: it comes up.
        assertEquals(after.mapValues { (_, back) -> back.first to !back.first }, after)
        assertTrue("both were asked", after.values.map { it.first }.toSet() == setOf(true, false))
    }

    @Test
    fun aFingerOnTheCardsStillTurnsThemPullsWhatsNewDownAndCatchesItAsBackSlidesItAway() {
        showShell(Tour(), track = null, settings = Settings(nav = NavSettings(setupDone = true, tourSeen = true, whatsNewSeen = 1)))
        val skip = hasContentDescription(sharedWords("whats_new_skip"))
        val cards = compose.onNode(hasAnyAncestor(isDialog()) and SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
        fun card() = cards.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value()
        fun top() = compose.onNode(skip).getUnclippedBoundsInRoot().top
        compose.waitUntil("What's new shows", 30_000) { said(skip) }
        compose.settle()
        val (rest, first) = top() to card()
        cards.performTouchInput { swipeLeft() }
        compose.settle()
        assertTrue("the cards didn't turn", card() > first)

        compose.mainClock.autoAdvance = false
        compose.phonesBack()
        var waited = 0
        while (top() < rest + 40.dp && waited++ < 200) frames(1)
        assertTrue("Back didn't slide it: ${top()}, from $rest", top() >= rest + 40.dp)
        cards.performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(0f, -60f)) }
            up()
        }
        compose.mainClock.autoAdvance = true
        compose.settle()
        assertTrue("caught, it went away", said(skip))
        assertEquals("caught, it isn't back up", rest, top())

        cards.performTouchInput { swipeDown(startY = centerY, endY = centerY + 1_500f, durationMillis = 150) }
        compose.settle()
        assertFalse("pulled down, it stays", said(skip))
    }

    @Test
    @Config(qualifiers = "w375dp-h667dp-xhdpi")
    fun backClosesASongsSheetWheneverItsListsFlingEnds() {
        openASongsSheet()
        fun at() = compose.onNode(sheetContent).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val lost = (0..150).filter { gap ->
            compose.mainClock.autoAdvance = true
            if (!said(sheetContent)) openTheSheet(songsMore)
            compose.settle()
            compose.mainClock.autoAdvance = false
            compose.onNode(sheetContent).performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f, durationMillis = 100) }
            assertTrue("the list didn't move", at() > 0f)
            frames(gap)
            compose.phonesBack()
            frames(40)
            said(sheetContent).also {
                compose.mainClock.autoAdvance = true
                compose.settle()
                if (said(sheetContent)) compose.phonesBack()
                compose.settle()
            }
        }
        assertEquals("Back lost, in frames after the lift", emptyList<Int>(), lost)
    }

    @Test
    @Config(sdk = [34, 36])
    fun thePhonesBackClosesASongsSheetOverAKeptRootAndABackSwipeShrinksItFirst() {
        showShell(Tour(), track = null)
        val row = hasContentDescription("Paper Lantern, Wren", substring = true)
        compose.waitUntil("Library's song shows", 10_000) { said(row) }
        compose.onNodeWithContentDescription("More for Paper Lantern").performClick()
        val handle = hasTestTag(SHEET_HANDLE_TAG)
        compose.waitUntil("the song's sheet shows", 10_000) { drawn(handle) == 1 }
        compose.settle()
        fun width() = compose.onNode(handle, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
        val whole = width()
        val sheet = ShadowDialog.getLatestDialog() as ComponentDialog
        compose.runOnUiThread {
            sheet.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            sheet.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 1f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
        assertEquals("under the finger", whole * BACK_SCALE, width(), 0.5f)
        compose.runOnUiThread { sheet.onBackPressedDispatcher.dispatchOnBackCancelled() }
        compose.settle()
        assertEquals("a swipe let go", whole, width(), 0.5f)
        compose.phonesBack()
        compose.settle()
        assertEquals("the song's sheet is still there", 0, drawn(handle))
        assertTrue("Back was the page's too", said(row))
        assertFalse(compose.activity.isFinishing)
    }

    @Test
    @Config(sdk = [34, 36])
    fun thePhonesBackIsAnsweredByTheWindowOnTopAndByNothingUnderIt() {
        // Under the shell's own dispatcher (TourHost), over a page that takes every Back it gets.
        var surface by mutableStateOf("")
        val open = mutableStateListOf<String>()
        val told = mutableListOf<String>()
        fun close(layer: String) {
            told += layer
            open -= layer
        }
        val field = FocusRequester()
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalTour provides Tour(), LocalToasts provides remember { ToastState() }) {
                    TourHost {
                        BackHandler { told += "page" }
                        if ("under" in open) LyrifySheet(onDismiss = { close("under") }) { Text("Wren") }
                        if ("top" in open) when (surface) {
                            "a sheet", "two sheets" -> LyrifySheet(onDismiss = { close("top") }) { Text("Auk") }
                            "a sheet of steps" -> SheetFlow("step", onDismiss = { close("top") }) { LyrifySheet(onDismiss = {}) { Text(it) } }
                            "a sheet typed in" -> LyrifySheet(onDismiss = { close("top") }) {
                                LyrifyField("Auk", {}, Modifier.focusRequester(field))
                                LaunchedEffect(Unit) { field.requestFocus() }
                            }
                            "a dialog", "a dialog over a sheet" -> ConfirmDialog("Auk", "Yes", "No", onConfirm = {}, onDismiss = { close("top") })
                            "a menu" -> LyrifyMenu(expanded = true, onDismiss = { close("top") }) { Text("Auk") }
                        }
                    }
                }
            }
        }
        // Who answers one Back after another.
        val expected = mapOf(
            "a page" to listOf("page"),
            "a sheet" to listOf("top", "page"),
            "a sheet of steps" to listOf("top", "page"),
            "a sheet typed in" to listOf("top", "page"),
            "two sheets" to listOf("top", "under", "page"),
            "a dialog" to listOf("top", "page"),
            "a dialog over a sheet" to listOf("top", "under", "page"),
            "a menu" to listOf("top", "page"),
        )
        fun answers(swipe: Boolean) = expected.mapValues { (name, backs) ->
            surface = name
            open += backs - "page"
            compose.settle()
            told.clear()
            backs.flatMap {
                compose.phonesBack(swipe)
                compose.settle()
                told.toList().also { told.clear() }.ifEmpty { listOf("nobody") }
            }.also {
                open.clear()
                compose.settle()
            }
        }
        assertEquals("the button", expected, answers(swipe = false))
        if (Build.VERSION.SDK_INT >= 36) assertEquals("a swipe", expected, answers(swipe = true))
    }

    @Test
    @Config(sdk = [34, 36])
    fun thePhonesBackOnASheetAtWorkIsNobodysAndClosesItOnceItIsDone() {
        var works by mutableStateOf(true)
        var open by mutableStateOf(true)
        val told = mutableListOf<String>()
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalTour provides Tour(), LocalToasts provides remember { ToastState() }) {
                    TourHost {
                        BackHandler { told += "page" }
                        if (open) {
                            LyrifySheet(
                                onDismiss = {
                                    told += "sheet"
                                    open = false
                                },
                                dismissible = !works,
                            ) { Text("Auk") }
                        }
                    }
                }
            }
        }
        compose.settle()
        compose.phonesBack()
        compose.settle()
        assertEquals("at work", emptyList<String>() to true, told to compose.sheetShows("Auk"))
        assertFalse(compose.activity.isFinishing)
        works = false
        compose.settle()
        compose.phonesBack()
        compose.settle()
        assertEquals("done", listOf("sheet") to false, told to compose.sheetShows("Auk"))
    }

    @Test
    fun backOverTheTourClosesASheetOfTheShellsFirstAsItsWindowIsOnTop() {
        val tour = Tour()
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        var sheet by mutableStateOf(true)
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalTour provides tour, LocalToasts provides remember { ToastState() }) {
                    TourHost {
                        TourShell(nav, songs = true, bar = false, ownSong = false)
                        if (sheet) LyrifySheet(onDismiss = { sheet = false }) { Text("Wren") }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        fun waits(what: String, done: () -> Boolean) = compose.waitUntil(what, 10_000) {
            compose.mainClock.advanceTimeByFrame()
            done()
        }
        compose.runOnUiThread { tour.start() }
        waits("the tour shows") { said(hasText(sharedWords("tour_skip"))) }
        compose.phonesBack()
        waits("the sheet stays") { !sheet }
        assertNotNull("Back skipped the tour under the sheet", tour.state)
        waits("the sheet's window stays") { WindowInspector.getGlobalWindowViews().size == 1 }
        compose.phonesBack()
        assertNull(tour.state)
    }

    @Test
    fun backOverTheTourIsFirstForWhatOpenedBesideTheShellAndNeverForTheShell() {
        val tour = Tour()
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        var beside by mutableStateOf(true)
        var shell = 0
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalTour provides tour) {
                    TourHost {
                        BackHandler { shell++ }
                        TourShell(nav, songs = true, bar = false, ownSong = false)
                    }
                    BackHandler(enabled = beside) { beside = false }
                    if (beside) Text("Beside")
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        fun drawn(words: String) = compose.onAllNodes(hasText(words)).fetchSemanticsNodes().isNotEmpty()
        fun waits(what: String, done: () -> Boolean) = compose.waitUntil(what, 10_000) {
            compose.mainClock.advanceTimeByFrame()
            done()
        }
        // It was there before the tour began.
        compose.runOnUiThread { tour.start() }
        waits("the tour shows") { drawn(sharedWords("tour_skip")) }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waits("Back is its own") { !drawn("Beside") }
        assertNotNull("Back skipped the tour under it", tour.state)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertNull(tour.state)
        assertEquals("the shell took Back under the tour", 0, shell)
    }

    @Test
    fun aDoubleTapOnASongInTheRealShellMakesItAFavouriteAndSaysSo() {
        val playlists = LibraryGraph.playlists(compose.activity.application)
        val lantern = song("Music/Paper Lantern.mp3").ref
        fun kept() = runBlocking { playlists.state.first() }.favouriteSongs.any { it.path == lantern.path }
        assertFalse(kept())
        try {
            showShell(Tour(), track = null)
            val row = hasContentDescription("Paper Lantern, Wren", substring = true)
            compose.waitUntil("the song shows", 5_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(row).performTouchInput { doubleClick() }
            val said = hasText("Added to Favourites")
            compose.waitUntil("the favourite is said", 5_000) { compose.onAllNodes(said).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(said).assertExists()
            assertTrue(kept())
        } finally {
            runBlocking { playlists.setSongs(listOf(lantern), favourite = false) }
        }
    }

    @Test
    fun aDoubleTapWhilePlaylistsCannotBeReadSavesTheHeartWithNoUndo() {
        val playlists = LibraryGraph.playlists(compose.activity.application)
        val lantern = song("Music/Paper Lantern.mp3").ref
        fun kept() = runBlocking { playlists.state.first() }.favouriteSongs.count { it.path == lantern.path }
        // As PlaylistsRepository answers while it can't read the file; a write reads it again itself, and works.
        val unread = object : PlaylistStore by playlists {
            override val state = flowOf(PlaylistsState.UNREADABLE)
            override suspend fun stored(): PlaylistsState? = null
        }
        assertEquals(0, kept())
        try {
            showShell(Tour(), track = null, playlistStore = unread)
            val row = hasContentDescription("Paper Lantern, Wren", substring = true)
            compose.waitUntil("the song shows", 5_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
            val said = hasText("Added to Favourites")
            val notSaved = hasText("Couldn't save. Try again.")
            // The second one is on a favourite, whose old heart an Undo would take off.
            repeat(2) {
                compose.onNode(row).performTouchInput { doubleClick() }
                compose.waitUntil("the double tap is answered", 5_000) { compose.onAllNodes(said or notSaved).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(notSaved).assertDoesNotExist()
                compose.onNode(hasText("Undo")).assertDoesNotExist()
                assertEquals(1, kept())
                compose.onNode(said).performSemanticsAction(SemanticsActions.Dismiss)
                compose.waitUntil("the message goes", 5_000) { compose.onAllNodes(said).fetchSemanticsNodes().isEmpty() }
            }
        } finally {
            runBlocking { playlists.setSongs(listOf(lantern), favourite = false) }
        }
    }

    @Test
    fun aSongThatStartsDrawsNoLibraryTabAgain() {
        // The shell reads the song KJB plays, and passes Library the tour's marks each time it draws.
        val core = PlayerGraph.core(compose.activity)
        compose.waitUntil("the queues are read", 30_000) { Shadows.shadowOf(Looper.getMainLooper()).idle().let { core.ready.value } }
        val before = core.book.value
        val lantern = song("Music/Paper Lantern.mp3").path
        val row = SemanticsMatcher("Paper Lantern's row") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("Paper Lantern, Wren") } == true }
        val names = arrayOf("app.lyrify.ui.AppShell", "app.lyrify.ui.LibraryPage", "app.lyrify.ui.SongsTab")
        val first = composed(*names) {
            showShell(Tour(), track = null)
            compose.waitUntil("Library's song shows", 10_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
        }
        assertTrue("each name is a composable's: $first", names.all { first.getValue(it) > 0 })
        try {
            val drawn = composed(*names) {
                compose.onNode(row).performClick()
                compose.waitUntil("KJB plays it", 10_000) { Shadows.shadowOf(Looper.getMainLooper()).idle().let { PlayerGraph.connection(compose.activity).ui.value?.item?.song?.path == lantern } }
                compose.waitForIdle()
            }
            assertTrue("$drawn", drawn.getValue("app.lyrify.ui.AppShell") > 0)
            assertEquals("$drawn", listOf(0, 0), listOf(drawn["app.lyrify.ui.LibraryPage"], drawn["app.lyrify.ui.SongsTab"]))
        } finally {
            compose.runOnUiThread { core.change { before } }
        }
    }

    @Test
    fun whatsNewOpensByItselfOnTheRealShellWithThisVersionsCards() = whatsNewOpens(casting = true)

    @Test
    fun whatsNewOpensOnTheRealShellWithoutATvsCardOnAPhoneThatPlaysOnNone() = whatsNewOpens(casting = false)

    private fun whatsNewOpens(casting: Boolean) {
        showShell(Tour(ended = true), track = null, has = { it.copy(casting = casting) })
        val eyebrow = sharedWords("whats_new_eyebrow", "4.7.1").uppercase()
        runCatching { compose.waitUntil(30_000) { compose.onAllNodes(hasText(eyebrow)).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(eyebrow).assertExists()
        // TEST CHANGED: with or without a TV the release is 4.7.1, so its first card tells the two apart.
        compose.onNodeWithText(if (casting) "Take the stage on your TV" else "Skip till it fits").assertExists()
    }

    /** The real shell with [tour] over it, while another app's [track] is the one followed; KJB's own player has nothing loaded. */
    private fun showShell(tour: Tour, track: CurrentTrack?, huddle: Huddle? = null, ledger: LedgerState = LedgerState(), playlistStore: PlaylistStore? = null, toasts: ToastState = ToastState(), settings: Settings = Settings(nav = NavSettings(setupDone = true)), setContent: (@Composable () -> Unit) -> Unit = compose::setContent, change: (UiGraph) -> UiGraph = { it }, has: (UiFeatures) -> UiFeatures = { it }) {
        // The shell's player connects to the session's controller: here the service binds to nothing (ReorderHandleTest).
        Shadows.shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        val lantern = song("Music/Paper Lantern.mp3", title = "Paper Lantern", artist = "Wren")
        setContent {
            val app = rememberAndroidUiGraph(toasts)
            val graph = remember(app) {
                change(
                    object : UiGraph by app {
                        override val library = MutableStateFlow(LibraryState.Ready(Library.of(listOf(lantern), Settings())))
                        override val features = has(app.features)
                        override val huddle get() = huddle ?: app.huddle
                        override val playlists = playlistStore ?: app.playlists
                    },
                )
            }
            val scope = rememberCoroutineScope()
            LyrifyTheme {
                CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides graph, LocalTour provides tour) {
                    TourHost {
                        AppShell(
                            settings = settings,
                            onSettings = {},
                            ledger = ledger,
                            counts = emptyMap(),
                            checks = 0,
                            ledgerRead = true,
                            track = track,
                            connected = false,
                            ai = AiState(null, newEnough = true, models = null, enabled = false, progress = null, hold = null, pluggedIn = true, unrestricted = true, stopping = false),
                            aiActions = AiActions({}, {}, {}, {}, { "" }),
                            grants = Grants(Access(notifications = true, allFiles = true), unrestricted = true, {}, {}, {}),
                            versionName = "4.6",
                            checkActions = CheckActions({ _, _ -> error("not asked") }, { error("not asked") }, { error("not asked") }, { _, _ -> error("not asked") }),
                            checkAnswers = remember(scope) { CheckAnswers(scope) },
                            onRetryFailed = {},
                            onRemove = { Removal.REMOVED },
                            destination = null,
                            onDestinationOpened = {},
                        )
                    }
                }
            }
        }
    }

    /** The real shell with a song loaded in KJB's own player. */
    private fun showShellPlaying(toasts: ToastState = ToastState(), setContent: (@Composable () -> Unit) -> Unit = compose::setContent) {
        showShell(Tour(), track = null, toasts = toasts, setContent = setContent, change = { app ->
            object : UiGraph by app {
                override val settings = object : SettingsStore by app.settings {
                    // The player's hint said before: it would take the message's place.
                    override val settings = flowOf(Settings(playerUi = PlayerUiSettings(flipHintShown = true)))
                }
                override val player = object : PlayerUiPort by app.player {
                    override val ui = MutableStateFlow(loaded())

                    override suspend fun awaitNothingLoaded() = awaitCancellation()

                    override fun playPause() {
                        playPauses++
                    }
                }
            }
        })
        compose.waitUntil("the shell shows", 10_000) { said(hasContentDescription("Library") and isSelectable()) }
    }

    /** How often [showShellPlaying]'s player was asked to play or pause. */
    private var playPauses = 0

    private fun loaded(): PlayerUi? {
        val lantern = song("Music/Paper Lantern.mp3", title = "Paper Lantern", artist = "Wren")
        return playerUi(QueueBook().play(listOf(lantern.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book, Repeat.OFF, place = null, Transport(), Library.of(listOf(lantern), Settings()), now = 0)
    }

    @Test
    fun theTourPointsAtTheNowBarOnTheRealShellAndATapThereOpensWhatTheBarDoes() {
        // The mark is the shell's to pass (NowBar has none of its own): without it the tour passes the bar's stop.
        val tour = Tour()
        val cover = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val track = CurrentTrack("Harbour Glass", "Rook", player = Player("app.example.player", "Example Player"), art = cover)
        assertSame(cover, track.forBar().cover)
        showShell(tour, track)
        compose.onNodeWithContentDescription("Open what plays in Example Player, Harbour Glass").assertExists()
        val mark = tour.targets.of(TourStop.NOW_BAR).single()
        assertEquals(compose.activity.getString(R.string.tour_open_player), mark.label)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.companion_close)).assertDoesNotExist()
        compose.runOnUiThread { mark.onTap!!() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.companion_close)).assertExists()
    }

    private fun said(what: SemanticsMatcher) = compose.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()

    /** How many of [what] are drawn, said or not. */
    private fun drawn(what: SemanticsMatcher) = compose.onAllNodes(what, useUnmergedTree = true).fetchSemanticsNodes().size

    /** A back swipe from the left edge, moved halfway. */
    private fun halfABackSwipe() {
        compose.runOnUiThread {
            val back = compose.activity.onBackPressedDispatcher
            back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 0.5f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
    }

    /** Opens the artist's page; frame by frame, till it lists its songs: they may be put in order off the main thread. */
    private fun openTheArtist() {
        compose.runOnUiThread { checkNotNull(newestNavigator).open(Page.Artist("Wren")) }
        compose.waitUntil("the artist's page lists its songs", 10_000) {
            compose.mainClock.advanceTimeByFrame()
            said(hasText(sharedWords("suggest_more_like")))
        }
    }

    private fun picture(): List<Color> = compose.onRoot().captureToImage().toPixelMap().let { frame -> List(60 * 120) { frame[(it % 60) * (frame.width - 1) / 59, (it / 60) * (frame.height - 1) / 119] } }

    /** How far this picture is from [other], all colours of its points together. */
    private fun List<Color>.awayFrom(other: List<Color>): Double = zip(other).sumOf { (one, two) -> (abs(one.red - two.red) + abs(one.green - two.green) + abs(one.blue - two.blue)).toDouble() }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun aPageOfTheRealShellSwipedRightAfterItWasOpenedIsNeverCoveredByThePlayer() {
        showShellPlaying()
        val nav = checkNotNull(newestNavigator)
        val back = compose.activity.onBackPressedDispatcher
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        compose.waitForIdle()
        val player = picture()
        openTheArtist()
        compose.waitForIdle()
        val page = picture()
        assertNull("held, it comes to rest", runCatching { halfABackSwipe() }.exceptionOrNull())
        val held = picture()
        compose.runOnUiThread { back.dispatchOnBackCancelled() }
        compose.waitForIdle()
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        openTheArtist()
        val opening = List(20) {
            compose.mainClock.advanceTimeByFrame()
            picture().awayFrom(page)
        }
        compose.runOnUiThread {
            back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 0.5f, BackEventCompat.EDGE_LEFT))
        }
        val away = List(45) {
            compose.mainClock.advanceTimeByFrame()
            picture().awayFrom(held)
        }
        val whole = player.awayFrom(held)
        assertTrue("the page is whole as the swipe begins, of $opening", opening.last() < whole / 20)
        assertEquals("frames that show the player over the page, of $away, the player alone at $whole", emptyList<Double>(), away.filter { it > whole / 5 })
        assertTrue("the last frame is the held page, of $away", away.last() < whole / 100)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun aPageSwipedOffThePlayerOfTheRealShellRestsWhileHeldAndFadesNeverToBeDrawnAgain() {
        showShellPlaying()
        compose.runOnUiThread { checkNotNull(newestNavigator).show(FullScreen.Player) }
        compose.waitForIdle()
        val player = picture()
        openTheArtist()
        compose.waitForIdle()
        assertNull("held, it comes to rest", runCatching { halfABackSwipe() }.exceptionOrNull())
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        val frames = List(45) {
            compose.mainClock.advanceTimeByFrame()
            picture()
        }
        assertEquals(listOf(FullScreen.Player), checkNotNull(newestNavigator).state.views)
        // How far each frame is from the player alone, as it was before the page.
        val away = frames.map { it.awayFrom(player) }
        assertTrue("the last frame is the player alone, of $away", away.last() < away.first() / 20)
        assertEquals("frames that draw more of the page again, of $away", emptyList<Int>(), away.indices.drop(1).filter { away[it] - away[it - 1] > away.first() / 20 })
        assertEquals("frames that cut the page, of $away", emptyList<Int>(), away.indices.drop(1).filter { away[it - 1] - away[it] > away.first() / 5 })
    }

    @Test
    fun aPageOfTheRealShellLetGoOfOverThePlayerTakesNoTapAndSaysNothing() {
        val back = hasContentDescription(sharedWords("check_back"))
        val close = hasContentDescription("Close the player")
        showShellPlaying()
        compose.runOnUiThread { checkNotNull(newestNavigator).show(FullScreen.Player) }
        compose.waitForIdle()
        val play = compose.onNode(hasContentDescription("Play")).fetchSemanticsNode().boundsInRoot.center
        openTheArtist()
        compose.waitForIdle()
        val arrow = compose.onNode(back).fetchSemanticsNode().boundsInRoot.center
        val tab = compose.onNode(hasContentDescription("Library") and isSelectable()).fetchSemanticsNode().boundsInRoot.center
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        assertEquals("the page still fades: it and the player are drawn", listOf(1, 1), listOf(drawn(back), drawn(close)))
        assertEquals("the player is said, the page is not", listOf(false, true), listOf(said(back), said(close)))
        for ((what, at) in listOf("place over the player's Play" to play, "Back" to arrow, "dock" to tab)) {
            compose.onRoot().performTouchInput { click(at) }
            compose.mainClock.advanceTimeByFrame()
            assertEquals("a tap on the page's $what: the views, and what the player was asked", listOf(FullScreen.Player) to 0, checkNotNull(newestNavigator).state.views to playPauses)
        }
        assertEquals("the page still fades after the taps", 1, drawn(back))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("the page is gone", listOf(0, 1), listOf(drawn(back), drawn(close)))
        compose.onRoot().performTouchInput { click(play) }
        compose.waitForIdle()
        assertEquals("with the page gone a tap there is the player's", 1, playPauses)
    }

    @Test
    fun whatIsUnderAnOpenViewOfTheRealShellSaysNothingAndIsBackAsTheViewCloses() {
        val track = CurrentTrack("Harbour Glass", "Rook", player = Player("app.example.player", "Example Player"))
        showShell(Tour(), track)
        val bar = hasContentDescription("Open what plays in Example Player, Harbour Glass")
        val close = hasContentDescription(compose.activity.getString(R.string.companion_close))
        /** Library's song, its tab on the dock and the Now bar, then the view. */
        fun said() = listOf(hasContentDescription("Paper Lantern, Wren", substring = true), hasContentDescription("Library") and isSelectable(), bar, close).map(::said)
        val pages = listOf(true, true, true, false)
        val view = listOf(false, false, false, true)
        fun place() = compose.onNode(close).fetchSemanticsNode().boundsInRoot
        fun open() {
            compose.onNode(bar).performClick()
            compose.waitUntil("the view shows", 10_000) { drawn(close) > 0 }
            compose.waitForIdle()
        }
        fun gone() {
            compose.waitUntil("the view has left", 10_000) { drawn(close) == 0 }
            compose.waitForIdle()
        }
        compose.waitUntil("the shell shows", 10_000) { said() == pages }
        open()
        assertEquals("under the view", view, said())
        val still = place()
        halfABackSwipe()
        compose.waitUntil("the swipe moves the view", 10_000) { place() != still }
        assertEquals("under a back swipe", view, said())
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
        compose.waitForIdle()
        assertEquals("after a back swipe given up", view, said())
        halfABackSwipe()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        gone()
        assertEquals("after a back swipe", pages, said())
        open()
        assertEquals("under the view again", view, said())
        compose.mainClock.autoAdvance = false
        compose.onNode(close).performClick()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        assertEquals("while the view still leaves", listOf(true, true, true, true), said())
        compose.mainClock.autoAdvance = true
        gone()
        assertEquals("closed", pages, said())
    }

    @Test
    fun aViewUnderAnotherOrUnderAPageABackSwipeTakesSaysNothing() {
        val nav = Navigator(NavState.start(DockTab.LIBRARY).show(FullScreen.Player).show(FullScreen.FullLyrics))
        var preview by mutableStateOf(emptyList<FullScreen>())
        val drawn = mutableSetOf<FullScreen>()
        compose.setContent {
            LyrifyTheme {
                SharedTransitionLayout {
                    ViewLayers(nav.state.views, preview, barOnScreen = false, remember { BackSwipe() }, reduced = false, remember { Kept(0f) }) { view ->
                        DisposableEffect(view) {
                            drawn += view
                            onDispose { drawn -= view }
                        }
                        Text(if (view == FullScreen.Player) "The player" else "The lyrics")
                    }
                }
            }
        }
        /** Once [views] and no other are drawn: whether the player and the lyrics are said. */
        fun saidOf(vararg views: FullScreen): List<Boolean> {
            compose.waitUntil("${views.toList()} drawn", 10_000) {
                compose.waitForIdle()
                drawn == views.toSet()
            }
            return listOf(said(hasText("The player")), said(hasText("The lyrics")))
        }
        assertEquals("under the lyrics", listOf(false, true), saidOf(FullScreen.Player, FullScreen.FullLyrics))
        // As its notification does. It keeps its place, under the lyrics.
        compose.runOnUiThread { nav.show(FullScreen.Player) }
        assertEquals("the player asked for again", listOf(false, true), saidOf(FullScreen.Player, FullScreen.FullLyrics))
        compose.runOnUiThread { nav.back() }
        assertEquals("the lyrics again", listOf(false, true), saidOf(FullScreen.Player, FullScreen.FullLyrics))
        compose.runOnUiThread { nav.close(FullScreen.FullLyrics) }
        assertEquals("the lyrics closed", listOf(true, false), saidOf(FullScreen.Player))
        compose.runOnUiThread { nav.close(FullScreen.Player) }
        assertEquals("both closed", listOf(false, false), saidOf())
        compose.runOnUiThread { preview = listOf(FullScreen.Player) }
        assertEquals("under the page a swipe takes", listOf(false, false), saidOf(FullScreen.Player))
        compose.runOnUiThread {
            nav.show(FullScreen.Player)
            preview = emptyList()
        }
        assertEquals("back on the player", listOf(true, false), saidOf(FullScreen.Player))
    }

    /** Settings over the shell, at its Theme row. */
    private fun openSettings() {
        compose.runOnUiThread { checkNotNull(newestNavigator).open(Page.Settings(SettingsSection.DISPLAY)) }
        compose.waitUntil("Settings shows", 10_000) { said(hasText("Theme")) }
        compose.waitForIdle()
    }

    @Test
    fun aPlayerAskedForAgainUnderTheLyricsIsOneAndSaysNothingAsAndroidBringsThemBack() = askedForAgainAndBack { it.emulateSavedInstanceStateRestore() }

    @Test
    fun aPlayerAskedForAgainUnderTheLyricsIsOneAndSaysNothingAsBackGoesToThemFromAPage() = askedForAgainAndBack {
        openSettings()
        compose.waitUntil("the player and the lyrics have left", 10_000) { drawn(hasContentDescription("Close the player")) == 0 && drawn(hasContentDescription("Back to the player")) == 0 }
        compose.runOnUiThread { checkNotNull(newestNavigator).back() }
    }

    /** The player, the lyrics and the player again on the real shell, as its notification asks for it; then gone and back by [goAndComeBack]. */
    private fun askedForAgainAndBack(goAndComeBack: (StateRestorationTester) -> Unit) {
        val restoration = StateRestorationTester(compose)
        showShellPlaying(setContent = restoration::setContent)
        val player = hasContentDescription("Close the player")
        val lyrics = hasContentDescription("Back to the player")
        /** How many players are drawn, and whether the player and the lyrics are said. */
        fun views(): Pair<Int, List<Boolean>> {
            compose.waitForIdle()
            return drawn(player) to listOf(said(player), said(lyrics))
        }
        val asked = listOf(FullScreen.Player, FullScreen.FullLyrics, FullScreen.Player)
        asked.forEach { view ->
            compose.runOnUiThread { checkNotNull(newestNavigator).show(view) }
            compose.waitUntil("$view shows", 10_000) { drawn(if (view == FullScreen.Player) player else lyrics) > 0 }
        }
        assertEquals("the player asked for again", 1 to listOf(false, true), views())
        goAndComeBack(restoration)
        compose.waitUntil("the player and the lyrics are drawn again", 10_000) { drawn(player) > 0 && drawn(lyrics) > 0 }
        assertEquals("the views back", 1 to listOf(false, true), views())
        assertEquals(asked, checkNotNull(newestNavigator).state.views)
        compose.runOnUiThread { checkNotNull(newestNavigator).close(FullScreen.FullLyrics) }
        compose.waitUntil("the lyrics have left", 10_000) { drawn(lyrics) == 0 }
        assertEquals("the lyrics closed", 1 to listOf(true, false), views())
    }

    private val closeSheet = hasContentDescription("Close sheet")

    /** What scrolls in a song's sheet and in the player's menu, and in it the head with the song's title and a tile. */
    private val sheetContent = hasScrollAction() and hasAnyDescendant(hasText("Add to…"))
    private val sheetHead = hasText("Paper Lantern") and hasAnyAncestor(sheetContent)
    private val sheetTile = hasText("Add to…") and hasAnyAncestor(sheetContent)
    private val songsMore = hasContentDescription("More for Paper Lantern")
    private val playersMore = hasContentDescription("More options")

    private fun openASongsSheet() {
        showShell(Tour(), track = null)
        openTheSheet(songsMore)
    }

    private fun openThePlayersMenu() {
        showShellPlaying()
        compose.runOnUiThread { checkNotNull(newestNavigator).show(FullScreen.Player) }
        openTheSheet(playersMore)
    }

    private fun openTheSheet(more: SemanticsMatcher) {
        compose.waitUntil("its button shows", 10_000) { said(more) }
        compose.onNode(more).performClick()
        compose.waitUntil("the sheet shows", 10_000) { said(sheetContent) }
        compose.waitForIdle()
    }

    /**
     * A finger's drag down by [px] from [at] on [from], in [moves] [step] ms apart, what it drags laid out after each; then
     * [turn] px up and half of that down again, [pause] ms still, [back] px up in [backs] moves, and the lift after [rest]
     * ms; [held] runs before the lift and [lifted] before a frame is drawn after it.
     */
    private fun dragDown(from: SemanticsMatcher, px: Float, moves: Int = 31, turn: Float = 0f, back: Float = 0f, backs: Int = 5, pause: Long = 0, rest: Long = 0, step: Long = 16, held: () -> Unit = {}, lifted: () -> Unit = {}, at: TouchInjectionScope.() -> Offset = { center }) {
        compose.mainClock.autoAdvance = false
        try {
            compose.onNode(from).performTouchInput { down(at()) }
            val way = List(moves) { px / moves } + if (turn > 0f) List(5) { -turn / 5 } + List(5) { turn / 10 } else emptyList()
            (way + if (back > 0f) List(backs) { -back / backs } else emptyList()).forEachIndexed { n, by ->
                compose.onNode(from).performTouchInput {
                    // In the move's own block: a wait alone in one is lost.
                    if (n == way.size) advanceEventTime(pause)
                    moveBy(Offset(0f, by), step)
                }
                compose.waitForIdle()
            }
            held()
            compose.onNode(from).performTouchInput {
                advanceEventTime(rest)
                up()
            }
            lifted()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
    }

    /** The open sheet closes by a drag down over half the screen, begun at [at] on [from], and what it lay over, with [under], stays. */
    private fun closesByADrag(from: SemanticsMatcher, under: SemanticsMatcher, moves: Int = 31, at: TouchInjectionScope.() -> Offset = { center }) {
        val before = checkNotNull(newestNavigator).state
        dragDown(from, compose.onNode(closeSheet).fetchSemanticsNode().boundsInRoot.height / 2, moves, at = at)
        compose.waitUntil("the sheet stays", 10_000) { !said(closeSheet) }
        assertEquals(before, checkNotNull(newestNavigator).state)
        assertTrue(said(under))
    }

    /** The open sheet, scrolled to its end, scrolls back by a drag down over a third of that, and stays where it is. */
    private fun scrollsBeforeItCloses() {
        fun at() = compose.onNode(sheetContent).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        fun top() = compose.onNode(hasTestTag(SHEET_HANDLE_TAG)).getUnclippedBoundsInRoot().top
        val end = at().maxValue()
        assertTrue("only $end px to scroll", end > 120)
        compose.onNode(sheetContent).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, end) }
        compose.waitForIdle()
        assertEquals("at its end", end, at().value(), 1f)
        val before = top()
        dragDown(sheetContent, end / 3)
        assertTrue("it did not scroll: ${at().value()} of $end", at().value() < end - 20)
        assertTrue(said(closeSheet))
        assertEquals(before, top())
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w375dp-h667dp-xhdpi")
    fun aDragDownFromItsHandleClosesASongsSheet() {
        openASongsSheet()
        closesByADrag(hasTestTag(SHEET_HANDLE_TAG), songsMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w375dp-h667dp-xhdpi")
    fun aDragDownFromItsHeadClosesASongsSheet() {
        openASongsSheet()
        closesByADrag(sheetHead, songsMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w375dp-h667dp-xhdpi")
    fun aDragDownFromATileClosesASongsSheetAtItsTop() {
        openASongsSheet()
        closesByADrag(sheetTile, songsMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w375dp-h667dp-xhdpi")
    fun aDragDownScrollsASongsSheetThatIsScrolledDownAndClosesNothing() {
        openASongsSheet()
        scrollsBeforeItCloses()
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w375dp-h667dp-xhdpi")
    fun aDragDownFromItsHandleClosesThePlayersMenu() {
        openThePlayersMenu()
        closesByADrag(hasTestTag(SHEET_HANDLE_TAG), playersMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w375dp-h667dp-xhdpi")
    fun aDragDownFromItsHeadClosesThePlayersMenu() {
        openThePlayersMenu()
        closesByADrag(sheetHead, playersMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w375dp-h667dp-xhdpi")
    fun aDragDownFromATileClosesThePlayersMenuAtItsTop() {
        openThePlayersMenu()
        closesByADrag(sheetTile, playersMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w375dp-h667dp-xhdpi")
    fun aDragDownScrollsThePlayersMenuThatIsScrolledDownAndClosesNothing() {
        openThePlayersMenu()
        scrollsBeforeItCloses()
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h914dp-420dpi")
    fun aDragDownTheMiddleOfAPhonesScreenClosesASongsSheet() {
        openASongsSheet()
        closesByADrag(closeSheet, songsMore, moves = 25) { Offset(centerX, height * 0.4f) }
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h914dp-420dpi")
    fun aDragDownFromAboveItClosesASongsSheet() {
        openASongsSheet()
        // Its card's top edge is 9 dp over its handle.
        val handle = compose.onNode(hasTestTag(SHEET_HANDLE_TAG)).fetchSemanticsNode().boundsInRoot.top
        closesByADrag(closeSheet, songsMore) { Offset(centerX, (handle - 9.dp.toPx()) / 2) }
    }

    /**
     * The open sheet itself pulled [down] px, [turn] up and half of that down again, then after [pause] ms [back] up in
     * [backs] moves, by a finger that rests for [rest] ms before the lift, with what happens while it is [held] and [on] px
     * more down after that; its content [scrolled] by so many px before. By its content, by the strip around its handle, [strip] dp below the card's top edge
     * and [beside] dp from its middle, or by [what] doesn't scroll: its footer, a message.
     */
    private data class Pull(val down: Float, val turn: Float = 0f, val back: Float = 0f, val backs: Int = 5, val pause: Long = 0, val rest: Long = 300, val scrolled: Float = 0f, val step: Long = 16, val strip: Float? = null, val beside: Float = 0f, val what: SemanticsMatcher? = null, val held: () -> Unit = {}, val on: Float = 0f)

    /** Which of [pulls] close the open sheet, never drawn higher on its way than it was let go; one that doesn't leaves it where it was. [open] opens it again, [content] is what scrolls in it, and [ready] runs before each. */
    private fun closing(pulls: Map<String, Pull>, content: SemanticsMatcher = sheetContent, ready: () -> Unit = {}, open: () -> Unit): List<String> {
        val slop = ViewConfiguration.get(compose.activity).scaledTouchSlop
        // Null once it has left, which can be before the scrim has.
        fun top() = compose.onAllNodes(hasTestTag(SHEET_HANDLE_TAG)).fetchSemanticsNodes().firstOrNull()?.positionInRoot?.y
        return pulls.filter { (what, pull) ->
            if (!said(closeSheet)) open()
            fun at() = compose.onNode(content).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            compose.onNode(content).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, pull.scrolled - at()) }
            compose.waitForIdle()
            assertEquals("$what: scrolled", pull.scrolled, at(), 1f)
            ready()
            val rest = checkNotNull(top())
            fun goneOrBack() = !said(closeSheet) || top()?.let { abs(it - rest) <= 1f } == true
            val still = pull.what?.let { compose.onNode(it).fetchSemanticsNode().boundsInRoot.center.y }
            val tops = mutableListOf<Float>()
            dragDown(closeSheet, (if (still == null) pull.scrolled else 0f) + pull.down + slop, turn = pull.turn, back = pull.back, backs = pull.backs, pause = pull.pause, rest = pull.rest, step = pull.step, held = {
                val at = checkNotNull(top())
                pull.held()
                assertEquals("$what: under the finger till it lifts", at, top())
                if (pull.on > 0f) {
                    compose.onNode(closeSheet).performTouchInput { moveBy(Offset(0f, pull.on)) }
                    compose.waitForIdle()
                    assertEquals("$what: follows it on", at + pull.on, checkNotNull(top()), 1f)
                }
            }, lifted = {
                do {
                    top()?.let { tops += it }
                    compose.mainClock.advanceTimeByFrame()
                } while (tops.size < 600 && !goneOrBack())
            }) {
                // The card begins 9 dp over its handle.
                Offset(centerX + pull.beside.dp.toPx(), still ?: pull.strip?.let { rest + (it - 9).dp.toPx() } ?: (height * 0.4f))
            }
            compose.waitUntil("$what: gone or back, not ${top()?.minus(rest)} px under its place", 10_000) { goneOrBack() }
            compose.waitForIdle()
            val open = said(closeSheet)
            if (open) assertEquals("$what: back in its place", rest, checkNotNull(top()), 1f) else assertEquals("$what: up before it left, of $tops", tops.first(), tops.min(), 1f)
            !open
        }.keys.toList()
    }

    /** [px] of this screen for [dp]. */
    private fun px(dp: Float) = with(compose.density) { dp.dp.toPx() }

    /** About a third of the sheet, well short of half. */
    private val third get() = compose.onNode(closeSheet).fetchSemanticsNode().boundsInRoot.height * 0.3f

    private fun closesByPullsThatRest(more: SemanticsMatcher) {
        val pulls = mapOf(
            "a third, still for 41 ms" to Pull(third, rest = 41),
            "a third, still for 300 ms" to Pull(third),
            "a third left of a slow finger that scrolled first" to Pull(third, scrolled = 144f, rest = 150, step = 150),
            "57 dp" to Pull(px(57f)),
            "a third, a tremble of 1.9 dp up" to Pull(third, back = px(1.9f)),
        )
        assertEquals(pulls.keys.toList(), closing(pulls) { openTheSheet(more) })
    }

    private fun staysByPullsThatDoNotCount(more: SemanticsMatcher) {
        val pulls = mapOf(
            "55 dp" to Pull(px(55f)),
            "a third, 20 px up, lifted at once" to Pull(third, back = 20f, rest = 0),
            "a third, 20 px up, still" to Pull(third, back = 20f),
            "a third, 2.1 dp up, still" to Pull(third, back = px(2.1f)),
            "a third, all of it up again, still" to Pull(third, back = third),
            "a third left of a scroll, 20 px up, still" to Pull(third, back = 20f, scrolled = 144f),
            // The scroll's own fling: Material has the sheet back up before anything of KJB's is asked.
            "a third left of a scroll, 1 dp up as it lifts" to Pull(third, back = px(1f), pause = 300, rest = 0, scrolled = 144f),
        )
        assertEquals(emptyList<String>(), closing(pulls) { openTheSheet(more) })
    }

    private fun closesByItsHandle(more: SemanticsMatcher) {
        val pulls = mapOf(
            "a third, still for 41 ms" to Pull(third, rest = 41, strip = 11f),
            "a third, still for 300 ms" to Pull(third, strip = 11f),
            "57 dp" to Pull(px(57f), strip = 11f),
            "the strip's top edge" to Pull(third, strip = 1f),
            "the strip's bottom edge" to Pull(third, strip = 21f),
            "beside the handle" to Pull(third, strip = 11f, beside = -100f),
            "a third, a tremble of 1.9 dp up" to Pull(third, back = px(1.9f), strip = 11f),
        )
        assertEquals(pulls.keys.toList(), closing(pulls) { openTheSheet(more) })
    }

    private fun staysByItsHandle(more: SemanticsMatcher) {
        val pulls = mapOf(
            "55 dp" to Pull(px(55f), strip = 11f),
            "a third, 20 px up, lifted at once" to Pull(third, back = 20f, rest = 0, strip = 11f),
            "a third, 20 px up, still" to Pull(third, back = 20f, strip = 11f),
            "a third, 2.1 dp up, still" to Pull(third, back = px(2.1f), strip = 11f),
        )
        assertEquals(emptyList<String>(), closing(pulls) { openTheSheet(more) })
    }

    /**
     * A finger that goes up as it lifts: the open sheet closes while that is less than 2 dp, in however many moves, and goes
     * back up from there on. By each of [grips]; the rest as [closing] has it.
     */
    private fun closesByALiftThatGoesUpLessThan2Dp(grips: Map<String, Pull>, content: SemanticsMatcher = sheetContent, ready: () -> Unit = {}, open: () -> Unit) {
        val closes = grips.flatMap { (by, grip) ->
            listOf(0L, 300L).flatMap { pause ->
                listOf(0.5f, 1f, 1.9f).flatMap { up ->
                    listOf(1, 2, 5).map { backs -> "$by, still for $pause ms, $up dp up in $backs" to grip.copy(back = px(up), backs = backs, pause = pause, rest = 0) }
                }
            } + listOf(
                "$by, a flick of 40 dp down" to grip.copy(down = px(40f), step = 4, rest = 0),
                "$by, 10 dp up and 5 down again, 1 dp up" to grip.copy(turn = px(10f), back = px(1f), pause = 300, rest = 0),
            )
        }
        val deep = compose.onNode(closeSheet).fetchSemanticsNode().boundsInRoot.height * 0.55f
        val stays = grips.flatMap { (by, grip) ->
            listOf(
                "$by, 2.1 dp up in 1" to grip.copy(back = px(2.1f), backs = 1, pause = 300, rest = 0),
                "$by, 2.1 dp up in 5" to grip.copy(back = px(2.1f), pause = 300, rest = 0),
                "$by, 10 dp up and 5 down again, 2.1 dp up" to grip.copy(turn = px(10f), back = px(2.1f), pause = 300, rest = 0),
                "$by, 6 dp up" to grip.copy(back = px(6f), backs = 3, pause = 300, rest = 0),
                "$by, 12 dp up with no rest" to grip.copy(back = px(12f), rest = 0),
                "$by, over half its way down, 6 dp up" to grip.copy(down = deep, back = px(6f), backs = 3, pause = 300, rest = 0),
                "$by, 54 dp left, 1 dp up" to grip.copy(down = px(55f), back = px(1f), pause = 300, rest = 0),
            )
        }
        assertEquals(closes.map { it.first }, closing((closes + stays).toMap(), content, ready, open))
    }

    /** The open sheet's handle: nothing for TalkBack to read or do, its strip 22 dp high and no reach above the card, and a tap anywhere on it does nothing. */
    private fun theHandleOnlyDrags() {
        val handle = compose.onNode(hasTestTag(SHEET_HANDLE_TAG), useUnmergedTree = true)
        assertEquals(listOf("BackgroundColor", "Shape", "TestTag"), handle.fetchSemanticsNode().config.map { it.key.name }.sorted())
        val bounds = handle.fetchSemanticsNode().boundsInRoot
        assertEquals("36 dp wide", px(36f), bounds.width, 1f)
        assertEquals("4 dp high", px(4f), bounds.height, 1f)
        assertEquals("to the content", px(13f), compose.onNode(sheetContent).fetchSemanticsNode().positionInRoot.y - bounds.top, 1f)
        val before = checkNotNull(newestNavigator).state
        for (strip in listOf(1f, 11f, 21f)) {
            compose.onNode(closeSheet).performTouchInput { click(Offset(centerX, bounds.top + (strip - 9).dp.toPx())) }
            // Time for what it might have begun.
            compose.mainClock.advanceTimeBy(2_000)
            compose.waitUntil("a tap $strip dp down: open and in its place", 10_000) { said(closeSheet) && handle.fetchSemanticsNode().boundsInRoot == bounds }
            assertEquals(before, checkNotNull(newestNavigator).state)
        }
        // Compose widens a small touch area to 48 dp, where nothing else is hit.
        for (above in listOf(1f, 6f, 12f)) {
            compose.onNode(closeSheet).performTouchInput { down(Offset(centerX, bounds.top - (9 + above).dp.toPx())) }
            repeat(10) {
                compose.onNode(closeSheet).performTouchInput { moveBy(Offset(0f, 10.dp.toPx())) }
                compose.waitForIdle()
            }
            assertEquals("a finger from $above dp above the card", bounds, handle.fetchSemanticsNode().boundsInRoot)
            compose.onNode(closeSheet).performTouchInput { cancel() }
            compose.waitForIdle()
        }
        // TalkBack's way to close it.
        assertNotNull(compose.onNode(closeSheet).fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick))
    }

    /** The content of the open sheet, scrolled down, flung to its top by a quick short finger: the sheet stays where it is. */
    private fun staysByAFlingToItsTop() {
        fun at() = compose.onNode(sheetContent).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        fun top() = compose.onNode(hasTestTag(SHEET_HANDLE_TAG)).getUnclippedBoundsInRoot().top
        val before = top()
        compose.onNode(sheetContent).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 144f) }
        compose.waitForIdle()
        assertEquals("scrolled", 144f, at(), 1f)
        dragDown(sheetContent, ViewConfiguration.get(compose.activity).scaledTouchSlop + 60f, moves = 3)
        compose.waitUntil("flung to its top", 10_000) { at() == 0f }
        // Time for what is left of the fling.
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertTrue(said(closeSheet))
        assertEquals(before, top())
    }

    // Large text on a short screen, so both sheets have enough to scroll.

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h800dp-420dpi")
    fun aPullThatRestsBeforeTheLiftClosesASongsSheetFrom56Dp() {
        RuntimeEnvironment.setFontScale(2f)
        openASongsSheet()
        closesByPullsThatRest(songsMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h800dp-420dpi")
    fun aPullThatRestsBeforeTheLiftClosesThePlayersMenuFrom56Dp() {
        RuntimeEnvironment.setFontScale(2f)
        openThePlayersMenu()
        closesByPullsThatRest(playersMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h800dp-420dpi")
    fun aSongsSheetPulledLessThan56DpOrMovedUpAgainGoesBack() {
        RuntimeEnvironment.setFontScale(2f)
        openASongsSheet()
        staysByPullsThatDoNotCount(songsMore)
        staysByAFlingToItsTop()
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h800dp-420dpi")
    fun thePlayersMenuPulledLessThan56DpOrMovedUpAgainGoesBack() {
        RuntimeEnvironment.setFontScale(2f)
        openThePlayersMenu()
        staysByPullsThatDoNotCount(playersMore)
        staysByAFlingToItsTop()
    }

    private val infoContent = hasScrollAction() and hasAnyDescendant(isHeading() and hasText("Song info"))

    /** From a song's open sheet to its info, which has a footer. */
    private fun toItsInfo() {
        compose.onNode(hasText("Song info")).performScrollTo().performClick()
        compose.waitUntil("its info shows", 10_000) { said(hasText("Edit tags")) && !said(sheetContent) }
        // Read from the play log on another thread, which waitForIdle doesn't wait for; without them there is too little to scroll.
        compose.waitUntil("its plays show", 10_000) { said(hasText("Not played yet")) }
        compose.waitForIdle()
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h914dp-420dpi")
    fun aLiftThatGoesUpLessThan2DpClosesASongsSheet() {
        openASongsSheet()
        closesByALiftThatGoesUpLessThan2Dp(mapOf("content" to Pull(third), "handle" to Pull(third, strip = 11f))) { openTheSheet(songsMore) }
    }

    /** A song's info open in the shell, for [pulls] that get what says a message, what readies each with "Kept" on it, and what opens it again. */
    private fun onASongsInfoWithAMessage(pulls: (say: (String) -> Unit, ready: () -> Unit, open: () -> Unit) -> Unit) {
        RuntimeEnvironment.setFontScale(2f)
        val toasts = ToastState()
        showShell(Tour(), track = null, toasts = toasts)
        val scope = CoroutineScope(Dispatchers.Main)
        val say: (String) -> Unit = { words -> compose.runOnUiThread { scope.launch { toasts.show(words) } } }
        val open = {
            openTheSheet(songsMore)
            toItsInfo()
        }
        open()
        pulls(say, {
            say("Kept")
            compose.waitUntil("the message shows", 10_000) { said(hasText("Kept")) }
            compose.waitForIdle()
        }, open)
        scope.cancel()
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h800dp-420dpi")
    fun aLiftThatGoesUpLessThan2DpClosesASongsInfoByItsFooterAndAMessage() = onASongsInfoWithAMessage { _, ready, open ->
        val grips = mapOf("footer" to Pull(third, scrolled = 144f, what = hasText("Edit tags")), "message" to Pull(third, scrolled = 144f, what = hasText("Kept")))
        closesByALiftThatGoesUpLessThan2Dp(grips, infoContent, ready, open)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h800dp-420dpi")
    fun aPullOfAMessageThatLeavesUnderTheFingerClosesASongsInfo() = onASongsInfoWithAMessage { _, ready, open ->
        val pull = Pull(third, scrolled = 144f, what = hasText("Kept"), on = px(40f), held = {
            compose.mainClock.advanceTimeBy(3_300)
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(200)
            assertFalse("the message has left", said(hasText("Kept")))
        })
        assertEquals(listOf("still for 3.5 s"), closing(mapOf("still for 3.5 s" to pull), infoContent, ready, open))
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h800dp-420dpi")
    fun aPullOfAMessageThatANewerOneReplacesClosesASongsInfo() = onASongsInfoWithAMessage { say, ready, open ->
        val pull = Pull(third, scrolled = 144f, what = hasText("Kept"), held = {
            say("Newer")
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(300)
            assertEquals("the newer one alone", true to false, said(hasText("Newer")) to said(hasText("Kept")))
        })
        assertEquals(listOf("a newer message"), closing(mapOf("a newer message" to pull), infoContent, ready, open))
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h800dp-420dpi")
    fun aPullOfItsFooterCountsWhereverItsContentIsScrolledTo() {
        RuntimeEnvironment.setFontScale(2f)
        openASongsSheet()
        toItsInfo()
        val button = hasText("Edit tags")
        val pulls = listOf(0f, 144f).flatMap { scrolled ->
            listOf(
                "$scrolled px, a third, still" to Pull(third, scrolled = scrolled, what = button),
                "$scrolled px, 57 dp, still" to Pull(px(57f), scrolled = scrolled, what = button),
                "$scrolled px, 55 dp, still" to Pull(px(55f), scrolled = scrolled, what = button),
                "$scrolled px, a third, 20 px up, still" to Pull(third, back = 20f, scrolled = scrolled, what = button),
            )
        }.toMap()
        val closed = closing(pulls, infoContent) {
            openTheSheet(songsMore)
            toItsInfo()
        }
        assertEquals(listOf("0.0 px, a third, still", "0.0 px, 57 dp, still", "144.0 px, a third, still", "144.0 px, 57 dp, still"), closed)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h914dp-420dpi")
    fun aPullOfItsHandleThatRestsBeforeTheLiftClosesASongsSheetFrom56Dp() {
        openASongsSheet()
        closesByItsHandle(songsMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h914dp-420dpi")
    fun aPullOfItsHandleThatRestsBeforeTheLiftClosesThePlayersMenuFrom56Dp() {
        openThePlayersMenu()
        closesByItsHandle(playersMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h914dp-420dpi")
    fun aSongsSheetsHandleOnlyDragsItAndLessThan56DpOrAMoveUpGoesBack() {
        openASongsSheet()
        theHandleOnlyDrags()
        staysByItsHandle(songsMore)
    }

    @Test
    @Config(sdk = [34, 36], qualifiers = "w411dp-h914dp-420dpi")
    fun thePlayersMenusHandleOnlyDragsItAndLessThan56DpOrAMoveUpGoesBack() {
        openThePlayersMenu()
        theHandleOnlyDrags()
        staysByItsHandle(playersMore)
    }

    /** Once the message [text] is drawn: whether it is said, in the window that shows [what]. */
    private fun saidBeside(text: String, what: SemanticsMatcher): Boolean {
        compose.waitUntil("\"$text\" shows", 10_000) { drawn(hasText(text)) > 0 }
        compose.waitForIdle()
        return said(hasText(text)) && compose.onNode(hasText(text)).fetchSemanticsNode().root === compose.onNode(what).fetchSemanticsNode().root
    }

    @Test
    fun aMessageInAPagesSheetStaysThereAsTheRealShellOpensThePlayerUnderIt() {
        val toasts = ToastState()
        showShellPlaying(toasts)
        openSettings()
        compose.onNodeWithText("Theme").performScrollTo().performClick()
        val sheet = hasText("Light or dark, or as your phone is set.")
        compose.waitUntil("the sheet shows", 10_000) { said(sheet) }
        val scope = MainScope()
        scope.launch { toasts.show("Kit ended the Camp") }
        assertTrue("the message is said in the sheet", saidBeside("Kit ended the Camp", sheet))
        compose.runOnUiThread { checkNotNull(newestNavigator).show(FullScreen.Player) }
        compose.waitUntil("the player shows under the sheet", 10_000) { said(hasContentDescription("Close the player")) }
        assertTrue("the message is still said in the sheet", saidBeside("Kit ended the Camp", sheet))
        scope.cancel()
    }

    @Test
    fun aMessageInAFullScreenWindowStaysThereAsAnotherViewOpensUnderIt() {
        val toasts = ToastState()
        var views by mutableStateOf(listOf<FullScreen>(FullScreen.Player))
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides uiGraph) {
                    SharedTransitionLayout {
                        ViewLayers(views, emptyList(), barOnScreen = false, remember { BackSwipe() }, reduced = false, remember { Kept(0f) }) { view ->
                            if (view == FullScreen.Player) {
                                SongPickerScreen(LedgerState(), onDismiss = {}) {}
                            } else {
                                Text("The lyrics")
                                ToastSlot()
                            }
                        }
                    }
                }
            }
        }
        val picker = hasText("Search songs or artists")
        compose.waitUntil("the song picker shows", 10_000) { said(picker) }
        val scope = MainScope()
        scope.launch { toasts.show("Kit ended the Camp") }
        assertTrue("the message is said in the window", saidBeside("Kit ended the Camp", picker))
        compose.runOnUiThread { views = views + FullScreen.FullLyrics }
        compose.waitUntil("the lyrics show under the window", 10_000) { said(hasText("The lyrics")) }
        assertTrue("the message is still said in the window", saidBeside("Kit ended the Camp", picker))
        scope.cancel()
    }

    @Test
    fun aRecapOverThePlayerSaysThatItsSetlistIsSaved() = recapSaysItsSave(FullScreen.Player, FullScreen.CampRecap("c-1"))

    @Test
    fun aRecapFromInsightsSaysThatItsSetlistIsSaved() = recapSaysItsSave(FullScreen.CampRecap("c-1", fromInsights = true))

    @Test
    fun aMessageThatHoldsItsPlaceEndsUnderAViewWithNoPlaceOfItsOwnAndTheNextOneHasItsTurn() {
        val toasts = ToastState()
        showShell(Tour(), track = null, toasts = toasts, change = { app ->
            object : UiGraph by app {
                override val player = object : PlayerUiPort by app.player {
                    // The queues are never read: the player stays bare, with no place for messages.
                    override val ui = MutableStateFlow<PlayerUi?>(null)

                    override suspend fun awaitNothingLoaded() = awaitCancellation()
                }
            }
        })
        val tab = hasContentDescription("Library") and isSelectable()
        compose.waitUntil("the shell shows", 10_000) { said(tab) }
        compose.runOnUiThread { checkNotNull(newestNavigator).open(Page.Settings()) }
        compose.waitForIdle()
        val scope = MainScope()
        scope.launch { toasts.show(Toast("Can't play now.", holds = true)) }
        compose.waitForIdle()
        assertTrue("the refusal is said on Settings", said(hasText("Can't play now.")))
        compose.runOnUiThread { checkNotNull(newestNavigator).show(FullScreen.Player) }
        scope.launch { toasts.show("Wren joined the Camp") }
        compose.waitForIdle()
        assertFalse("the page under the player", said(hasText("Can't play now.")))
        assertEquals("Can't play now.", toasts.current?.toast?.text)
        compose.waitUntil("the refusal stays up under the player", 30_000) {
            // The one who shows it hears of its end on the main thread.
            compose.waitForIdle()
            toasts.current?.toast?.text == "Wren joined the Camp"
        }
        compose.waitUntil("the next message stays up under the player", 30_000) {
            compose.waitForIdle()
            toasts.current == null
        }
        scope.cancel()
    }

    @Test
    fun aRecapRestoredOverThePlayerSaysThatItsSetlistIsSaved() = recapSaysItsSave(FullScreen.Player, FullScreen.CampRecap("c-1"), restored = true)

    @Test
    fun aRecapRestoredOverSettingsSaysThatItsSetlistIsSaved() = recapSaysItsSave(FullScreen.CampRecap("c-1"), overSettings = true, restored = true)

    /**
     * [views] opened one over the other on the real shell, [overSettings] too, the last a Camp's recap: a message up as it opens is
     * said while it is still read, and then its Save the setlist is tapped; [restored]: once Android ended KJB and it is back.
     * The recap closed, the next message is said on what was under it.
     */
    private fun recapSaysItsSave(vararg views: FullScreen, overSettings: Boolean = false, restored: Boolean = false) {
        val recap = CampRecap("c-1", 1_764_000_000_000, 1_764_000_600_000, hosted = false, songs = listOf(RecapSong("h-lantern", CardSong("Paper Lantern", "Wren", null, 200_000), 1_764_000_000_000, 200_000)))
        val read = CompletableDeferred<CampRecap>()
        val playing = MutableStateFlow(loaded())
        val toasts = ToastState()
        val restoration = StateRestorationTester(compose)
        showShell(Tour(), track = null, toasts = toasts, setContent = restoration::setContent, change = { app ->
            object : UiGraph by app {
                override val settings = object : SettingsStore by app.settings {
                    // The player's hint said before: it would take the message's place.
                    override val settings = flowOf(Settings(playerUi = PlayerUiSettings(flipHintShown = true)))
                }
                override val campLog = object : CampLog by app.campLog {
                    override suspend fun recapOf(campId: String): CampRecap? = read.await()
                }
                override val player = object : PlayerUiPort by app.player {
                    override val ui = playing

                    override suspend fun awaitNothingLoaded() = awaitCancellation()

                    override fun saveAsPlaylist(songs: List<SongRef>, name: String, done: (String?) -> Unit) = done(name)
                }
            }
        })
        val tab = hasContentDescription("Library") and isSelectable()
        val player = hasContentDescription("Close the player")
        val save = hasText("Save the setlist 🎸")
        compose.waitUntil("the shell shows", 10_000) { said(tab) }
        if (overSettings) openSettings()
        views.dropLast(1).forEach { view ->
            compose.runOnUiThread { checkNotNull(newestNavigator).show(view) }
            compose.waitUntil("$view shows", 10_000) { said(player) }
            compose.waitForIdle()
            assertFalse("the bar under $view", said(tab))
        }
        val scope = MainScope()
        scope.launch { toasts.show("Kit ended the Camp") }
        compose.runOnUiThread { checkNotNull(newestNavigator).show(views.last()) }
        // While it is read the recap draws no words but the message.
        compose.waitUntil("a message up as the recap is read shows", 10_000) { drawn(hasText("Kit ended the Camp")) > 0 }
        compose.waitForIdle()
        assertFalse("the bar under the recap", said(tab))
        assertFalse("the player under the recap", said(player))
        assertTrue("a message up as the recap is read is said", said(hasText("Kit ended the Camp")))
        read.complete(recap)
        compose.waitUntil("the recap shows", 10_000) { said(save) }
        if (restored) {
            // The player is back before its queues are read.
            playing.value = null
            restoration.emulateSavedInstanceStateRestore()
            compose.waitUntil("the recap is back", 10_000) { said(save) }
            playing.value = loaded()
            val under = if (overSettings) hasText("Theme") else player
            compose.waitUntil("what lies under the recap is back", 10_000) { drawn(under) > 0 }
        }
        compose.waitForIdle()
        compose.onNode(save).performScrollTo().performClick()
        val saved = hasText("Saved as a playlist", substring = true)
        compose.waitUntil("the message shows", 10_000) { drawn(saved) > 0 }
        compose.waitForIdle()
        assertTrue("the message is said", said(saved))
        compose.runOnUiThread { checkNotNull(newestNavigator).close(views.last()) }
        compose.waitUntil("the recap has left", 10_000) { drawn(save) == 0 }
        scope.launch { toasts.show("Wren joined the Camp") }
        compose.waitUntil("the next message shows", 10_000) { drawn(hasText("Wren joined the Camp")) > 0 }
        compose.waitForIdle()
        assertTrue("the next message is said on what was under the recap", said(hasText("Wren joined the Camp")))
        scope.cancel()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aStorySaysThatItsPictureCouldNotBeMade() {
        // As on a full phone: the picture's copy for the share can't be written.
        File(compose.activity.cacheDir, "share").apply { deleteRecursively() }.writeText("")
        val toasts = ToastState()
        val scope = MainScope()
        var page by mutableStateOf<InsightsPage?>(null)
        compose.setContent {
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides rememberAndroidUiGraph(toasts)) {
                LyrifyTheme {
                    CompositionLocalProvider(LocalReducedMotion provides true) {
                        SharedTransitionLayout {
                            ViewLayers(listOf(FullScreen.Player, FullScreen.Story()), emptyList(), barOnScreen = false, remember { BackSwipe() }, reduced = true, remember { Kept(0f) }) { view ->
                                if (view is FullScreen.Story) {
                                    StoryOf(page, Settings(), onClose = {})
                                } else {
                                    Text("The player")
                                    ToastSlot()
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitUntil("the player is drawn under the story", 10_000) { drawn(hasText("The player")) > 0 }
        scope.launch { toasts.show("Kit ended the Camp") }
        compose.waitUntil("a message up as the story is read shows", 10_000) { drawn(hasText("Kit ended the Camp")) > 0 }
        compose.waitForIdle()
        assertTrue("a message up as the story is read is said", said(hasText("Kit ended the Camp")))
        val read = fakeInsightsPage()
        page = read
        compose.waitUntil("the story shows", 10_000) { said(hasContentDescription(compose.activity.getString(R.string.insights_story_next))) }
        repeat(storySlides(read.cards).lastIndex) { compose.onNodeWithContentDescription(compose.activity.getString(R.string.insights_story_next)).performSemanticsAction(SemanticsActions.OnClick) }
        compose.waitUntil("the last slide shows", 10_000) { said(hasText(compose.activity.getString(R.string.insights_share))) }
        // The slide is drawn, and with it the picture to share, which Robolectric does only when asked.
        compose.onRoot().captureToImage()
        compose.onNodeWithText(compose.activity.getString(R.string.insights_share)).performClick()
        val told = hasText("Couldn't make the picture")
        compose.waitUntil("the message shows", 10_000) { drawn(told) > 0 }
        compose.waitForIdle()
        assertTrue("the message is said", said(told))
        assertTrue("the player is still drawn under the story", drawn(hasText("The player")) > 0)
        assertFalse("the player under the story", said(hasText("The player")))
        scope.cancel()
    }

    /** An icon is drawn on another thread: the main looper runs until it is back. */
    private fun until(done: () -> Boolean) {
        repeat(500) {
            if (done()) return
            Thread.sleep(10)
            compose.waitForIdle()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theRealBarDrawsTheOtherAppsIconBesideItsName() {
        val own = compose.activity.packageName
        Shadows.shadowOf(compose.activity.packageManager).setApplicationIcon(own, ColorDrawable(android.graphics.Color.RED))
        // The bar alone: with the whole shell here, PlayerViewTest after it waited for the settings store and failed.
        val track = CurrentTrack("Harbour Glass", "Rook", player = Player(own, "Example Player"))
        compose.setContent {
            val toasts = remember { ToastState() }
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides rememberAndroidUiGraph(toasts)) {
                LyrifyTheme { NowBar(NowBarShows.Companion(track.forBar(), playing = false), LedgerState(), other = null, onOpen = {}, onPlayPause = null, tour = Modifier) }
            }
        }
        val bar = compose.onNodeWithContentDescription("Open what plays in Example Player, Harbour Glass")
        fun redColumns(): Int {
            val shot = bar.captureToImage().asAndroidBitmap()
            return (0 until shot.width).count { x -> (0 until shot.height).any { y -> shot.getPixel(x, y) == android.graphics.Color.RED } }
        }
        until { redColumns() > 0 }
        assertEquals(with(compose.density) { 14.dp.roundToPx() }, redColumns())
    }

    /** u-plan.md A17: the row's badge comes from the cards friends sent, not from an empty list. */
    @Test
    @Config(qualifiers = "w412dp-h1600dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun toolsHuddleRowHasItsBadgeWhileACardAFriendSentIsNotOpened() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val wren = Friend("f1", "Wren", "out-f1", "in-f1", "ok", "ik", "join-f1", addedAt = 1)
        val huddle = Huddle(MemoryHuddle(HuddleState(name = "Kit", friends = listOf(wren))), FakeServer(), "kjb-huddle.up.railway.app", listOf("kjb-huddle.up.railway.app"), { 0L }, SecureRandom(), scope, JdbcHuddleLog().also { log ->
            runBlocking { assertTrue(log.keep(listOf(Received("m1", "f1", 5, Card(CardKind.SONG, listOf(CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000))))), emptyList(), playsFrom = 0)) }
        }, photos = tempPhotos(), opens = { true })
        /** The badge's own colour in Huddle's row. */
        fun badge() = compose.onNode(hasText("Huddle") and hasText("1 friend")).captureToImage().asAndroidBitmap().let { row ->
            (0 until row.width).sumOf { x -> (0 until row.height).count { y -> row.getPixel(x, y) == LightBrandColors.highlight.toArgb() } }
        }
        try {
            showShell(Tour(), track = null, huddle)
            compose.onNodeWithContentDescription("Tools").performClick()
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText("1 friend")).fetchSemanticsNodes().isNotEmpty() && badge() > 0 } }
            assertTrue(badge() > 0)
            runBlocking { assertTrue(huddle.opened("m1")) }
            runCatching { compose.waitUntil(5_000) { badge() == 0 } }
            assertEquals(0, badge())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun toolsHasRetryOverItsRowsWhileLookupsFailed() {
        val failed = LedgerState().put(LedgerEntry(path = "Music/Paper Lantern.mp3", title = "Paper Lantern", durationMs = 200_000, status = LyricsStatus.ERROR, attempts = 1, updatedAt = 1_000))
        showShell(Tour(), track = null, ledger = failed)
        compose.onNodeWithContentDescription("Tools").performClick()
        compose.waitForIdle()
        val retry = compose.onNodeWithText(compose.activity.resources.getQuantityString(R.plurals.retry_title, 1, 1)).fetchSemanticsNode()
        val rows = compose.onNodeWithText(sharedWords("check_title")).fetchSemanticsNode()
        assertTrue(retry.boundsInRoot.bottom <= rows.boundsInRoot.top)
    }

    @Test
    fun anotherAppsNameNeverShowsTheLastAppsIcon() {
        // The Now bar's "in <app>" line (14 dp, through the graph) and Companion Now's chip (its own size): the icon drawn is
        // always the app named beside it (area council u1).
        val own = compose.activity.packageName
        val other = "app.example.notinstalled"
        Shadows.shadowOf(compose.activity.packageManager).setApplicationIcon(own, ColorDrawable(android.graphics.Color.RED))
        var player by mutableStateOf(own)
        val inBar = mutableListOf<Pair<String, Boolean>>()
        val inChip = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            val name = player
            val bar = rememberAndroidUiGraph(remember { ToastState() }).rememberOtherAppIcon(name, 14.dp)
            val chip = rememberAppIcon(name)
            SideEffect {
                inBar += name to (bar != null)
                inChip += name to (chip != null)
            }
        }
        until { (own to true) in inBar && (own to true) in inChip }
        for (drawn in listOf(inBar, inChip)) assertTrue("$drawn", (own to true) in drawn)
        compose.runOnUiThread { player = other }
        until { inBar.last() == other to false && inChip.last() == other to false }
        for (drawn in listOf(inBar, inChip)) {
            assertEquals("$drawn", other to false, drawn.last())
            assertEquals(emptyList<Pair<String, Boolean>>(), drawn.filter { (name, shown) -> name == other && shown })
        }
    }

    /** The shell's page layer and its Back, each root counting each time it is built and let go of. */
    @Composable
    private fun Roots(nav: Navigator, reachable: Set<DockTab>) {
        val pages = remember { SeekableTransitionState(pageLayerOf(nav.state)) }
        val swipe = remember { BackSwipe() }
        CompositionLocalProvider(LocalNavigator provides nav) {
            PagesBack(nav, pages, swipe, reduced = false)
            PageLayers(pages, swipe, rtl = false, reduced = false, reachable = reachable) { layer ->
                Box(Modifier.fillMaxSize()) {
                    if (layer.stack.isEmpty()) {
                        DisposableEffect(layer.tab) {
                            built.merge(layer.tab, 1, Int::plus)
                            onDispose { disposed.merge(layer.tab, 1, Int::plus) }
                        }
                    }
                    Text(layer.tab.name)
                }
            }
        }
    }

    @Test
    fun `a page's own Back button is the phone's Back`() {
        // Unit tests run in the module's folder.
        val shell = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/AppShell.kt").readText()
        // The shell's back for pages follows the finger (predictive back) and ends in nav.back().
        assertTrue(Regex("""PredictiveBack\(enabled = .*state\.pages\.isNotEmpty\(\).*\{ events ->[\s\S]{0,300}?val back = backFromPages\(nav""").containsMatchIn(shell))
        assertTrue(shell.substringAfter("private class PlainBack(").substringBefore("\n}\n").contains("nav.back()"))
        assertTrue(shell.substringAfter("private fun backFromPages(").substringBefore("\n}\n").contains("nav.back()"))
        assertTrue(Regex("""glyph\(Glyph\.ARROW_BACK\)[^\n]*\{ nav\.back\(\) }""").containsMatchIn(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CollectionPages.kt").readText()))
        val library = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/LibraryScreen.kt").readText()
        assertTrue(Regex("""glyph\(Glyph\.ARROW_BACK\)[^\n]*onBack\)""").containsMatchIn(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Lists.kt").readText()))
        assertTrue("BackTopBar(title, under, backdrop) { nav.back() }" in library)
    }

    /** Council u7 (2026-12-02): Back during a playlist's delete, then the delete's own Back, left a second page. */
    @Test
    fun `a deleted playlist goes back only from its own page on top`() {
        val collections = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CollectionScreens.kt").readText()
        val delete = collections.substringAfter("val deleted = actions.delete(playlist)").substringBefore("toasts.say(deleted)")
        assertTrue(delete.contains("nav.state.views.isEmpty() && nav.state.pages.lastOrNull() == Page.Playlist(id)"))
    }

    @Test
    fun `the player's notification carries the player as its destination, apart from the AI's notifications`() {
        val service = File("src/main/java/app/lyrify/player/PlaybackService.kt").readText()
        assertTrue(service.contains(".putExtra(EXTRA_DESTINATION, DESTINATION_PLAYER)"))
        // The AI's notifications use request code 0 for MainActivity: the session's must differ, or one replaces the other.
        assertFalse(Regex("""PendingIntent\.getActivity\(\s*this,\s*0,""").containsMatchIn(service))
    }

    @Test
    fun `the AI run's and the model download's notifications carry the AI as their destination`() {
        // Unit tests run in the module's folder.
        // The download runs in the AI add-on, but KJB shows its notification.
        listOf("src/main/java/app/lyrify/overnight/AiWorker.kt", "src/main/java/app/lyrify/addon/AddonDownload.kt").forEach { path ->
            assertTrue(path, File(path).readText().contains(".putExtra(EXTRA_DESTINATION, DESTINATION_AI)"))
        }
    }

    @Test
    fun `a notification's tap, and Save to KJB's Open KJB, open their page also while KJB is open`() {
        // MainActivity is launched as standard: NEW_TASK alone brings KJB's task forward as it was and the page never
        // opens. With SINGLE_TOP the open MainActivity gets the destination in onNewIntent, as the player's notification
        // and Covers & tags' check do (CT1).
        val opens = mapOf(
            "downloads/DownloadService.kt" to "DESTINATION_DOWNLOADS",
            "overnight/AiWorker.kt" to "DESTINATION_AI",
            "addon/AddonDownload.kt" to "DESTINATION_AI",
            "ui/DownloadsScreen.kt" to "DESTINATION_DOWNLOADS",
            "tags/CheckService.kt" to "DESTINATION_COVERS_TAGS",
        )
        opens.forEach { (path, destination) ->
            val source = File("src/main/java/app/lyrify/$path").readText()
            assertTrue(path, source.contains("MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_DESTINATION, $destination)"))
        }
        // Nowhere does KJB open MainActivity from outside its screens with NEW_TASK alone.
        val loose = (listOf("src/main/java") + SHARED_SOURCE_ROOTS).flatMap { root -> File(root).walkTopDown().filter { it.extension == "kt" } }
            .filter { it.readText().contains("MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)") }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), loose)
    }

    @Test
    fun `the night run never starts the models' download from its own foreground service`() {
        // A second foreground type on WorkManager's one service could take mediaProcessing from the run: a model that did
        // not load is fetched again at the next hourly look, which starts the download before it goes into the foreground.
        val worker = File("src/main/java/app/lyrify/overnight/AiWorker.kt").readText()
        val discard = worker.substringAfter("private fun discard(").substringBefore("\n    }")
        assertFalse(discard, "AddonDownloads.start" in discard)
        val beforeForeground = worker.substringAfter("private suspend fun night(session: AddonSession)").substringBefore("if (!foreground(null))")
        assertTrue("AddonDownloads.startIfIdle" in beforeForeground)
    }
}

/** Robolectric starts the app again for each test, in one JVM: each start's screens read its own graph. A default kept
 * for the process (staticCompositionLocalOf) would give every start the first one's graph (u-plan.md D4). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35])
class AppGraphStartsTest(@Suppress("unused") private val start: Int) {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun eachAppStartGivesTheScreensWithNoGraphProvidedItsOwnGraph() {
        val graph = uiGraph
        assertTrue("each start makes its own graph", started.none { it === graph })
        started += graph
        var read: UiGraph? = null
        compose.setContent { read = LocalUiGraph.current }
        compose.waitForIdle()
        assertSame(graph, read)
    }

    companion object {
        private val started = mutableListOf<UiGraph>()

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "start {0}")
        fun starts() = listOf(1, 2)
    }
}

/** MainActivity's own graph is remember(toasts, LocalResources.current), and LocalResources is LocalContext's Resources
 * (Compose 1.13): a dark-mode switch made in place (configChanges uiMode) keeps the activity and that Resources, so the
 * graph and the shared helpers' collects stay. Driven by its controller, not a compose rule, which waits for an idle app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainActivityGraphTest {
    @Test
    fun aDarkModeSwitchKeepsTheActivityAndItsResourcesSoItsGraphStays() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        // As InstallDialogReturnTest: a shared storage to ask about, no update check from a test; the player's service
        // binds to nothing (CampPlayerLayoutTest), else media3 gets a null name.
        ShadowEnvironment.addExternalDir("music")
        app.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().putLong("lastCheck", System.currentTimeMillis()).commit()
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), null)
        val kjb = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = kjb.get()
            val resources = activity.resources
            assertFalse(resources.configuration.isNightModeActive)
            RuntimeEnvironment.setQualifiers("+night")
            // Android's change, as the manifest takes it: in place for uiMode, else the activity made again.
            kjb.configurationChange()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(kjb.get().resources.configuration.isNightModeActive)
            assertSame(activity, kjb.get())
            assertSame(resources, kjb.get().resources)
        } finally {
            kjb.pause().stop().destroy()
        }
    }
}

/** A phone that refuses KJB's network callback the first [refusals] times, as some on Android 11 now and then do. */
@Implements(ConnectivityManager::class)
class RefusesNetworkCallback : ShadowConnectivityManager() {
    @Implementation
    public override fun registerDefaultNetworkCallback(networkCallback: ConnectivityManager.NetworkCallback) {
        if (networkCallback.javaClass.name.startsWith("app.lyrify.")) {
            if (refusals > 0) {
                refusals--
                throw SecurityException("Package android does not belong to 10123")
            }
            taken += networkCallback
        }
        super.registerDefaultNetworkCallback(networkCallback)
    }

    companion object {
        var refusals = 0
        val taken = mutableListOf<ConnectivityManager.NetworkCallback>()
    }
}
