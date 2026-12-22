package app.lyrify.ui

import android.content.ComponentName
import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import app.lyrify.R
import app.lyrify.SHARED_SOURCE_ROOTS
import app.lyrify.data.LedgerState
import app.lyrify.lyrics.Removal
import app.lyrify.player.PlaybackService
import app.lyrify.settings.DockStyle
import app.lyrify.settings.DockTab
import app.lyrify.settings.NavSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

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

    @Test
    fun androidsFeaturesAreAllOnSoItsAppHidesNothing() {
        // The graph MainActivity builds; read by its text, so a flag added later is checked too (IosShellTest's mirror).
        val features = AndroidUiGraph(compose.activity, compose.activity.resources, ToastState()).features
        assertFalse(features.toString(), "=false" in features.toString())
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
        val resources = compose.activity.resources
        val names = tabs.associateBy { dockItemName(runBlocking { getString(it.label) }, resources.getString(R.string.nav_attention).takeIf { _ -> it == DockTab.TOOLS }) }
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
    fun theFirstRunTourFindsSearchToolsAndTheDocksCapsuleOnTheRealShell() {
        // The marks are the shell's to pass (Dock has no defaults for them): without them the tour skips Search and Tools,
        // and a song it points at may sit under the bar (Tour.kt dockStop, TourTargets.chrome).
        val tour = Tour()
        // The shell's player connects to the session's controller: here the service binds to nothing (ReorderHandleTest).
        Shadows.shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        compose.setContent {
            val toasts = remember { ToastState() }
            val scope = rememberCoroutineScope()
            LyrifyTheme {
                CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides rememberAndroidUiGraph(toasts), LocalTour provides tour) {
                    TourHost {
                        AppShell(
                            settings = Settings(nav = NavSettings(setupDone = true)),
                            onSettings = {},
                            ledger = LedgerState(),
                            counts = emptyMap(),
                            checks = 0,
                            ledgerRead = true,
                            track = null,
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
        compose.waitForIdle()
        assertEquals(1, tour.targets.of(TourStop.SEARCH).size)
        assertEquals(1, tour.targets.of(TourStop.TOOLS).size)
        assertEquals(1, tour.targets.chrome().size)
    }

    @Test
    fun anotherAppsNameNeverShowsTheLastAppsIcon() {
        // Companion Now's "in <app>" line (area council u1): the icon drawn is always the app named beside it.
        val own = compose.activity.packageName
        val other = "app.example.notinstalled"
        Shadows.shadowOf(compose.activity.packageManager).setApplicationIcon(own, ColorDrawable(android.graphics.Color.RED))
        var player by mutableStateOf(own)
        val drawn = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            val name = player
            val icon = rememberAppIcon(name)
            SideEffect { drawn += name to (icon != null) }
        }
        // The icon is drawn on another thread: the main looper runs until it is back.
        fun until(done: () -> Boolean) {
            repeat(500) {
                if (done()) return
                Thread.sleep(10)
                compose.waitForIdle()
            }
        }
        until { (own to true) in drawn }
        assertTrue("$drawn", (own to true) in drawn)
        compose.runOnUiThread { player = other }
        until { drawn.last() == other to false }
        assertEquals("$drawn", other to false, drawn.last())
        assertEquals(emptyList<Pair<String, Boolean>>(), drawn.filter { (name, shown) -> name == other && shown })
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
        val collections = File("src/main/java/app/lyrify/ui/CollectionScreens.kt").readText()
        assertTrue(Regex("""ic_arrow_back[^\n]*\{ nav\.back\(\) }""").containsMatchIn(collections))
        val library = File("src/main/java/app/lyrify/ui/LibraryScreen.kt").readText()
        assertTrue(Regex("""ic_arrow_back[^\n]*onBack\)""").containsMatchIn(library))
        assertTrue("BackTopBar(title, under, backdrop) { nav.back() }" in library)
    }

    /** Council u7 (2026-12-02): Back during a playlist's delete, then the delete's own Back, left a second page. */
    @Test
    fun `a deleted playlist goes back only from its own page on top`() {
        val collections = File("src/main/java/app/lyrify/ui/CollectionScreens.kt").readText()
        val delete = collections.substringAfter("val deleted = actions.delete(playlist)").substringBefore("toasts.say(resources, deleted)")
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
