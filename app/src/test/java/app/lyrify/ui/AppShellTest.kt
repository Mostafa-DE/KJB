package app.lyrify.ui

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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import app.lyrify.R
import app.lyrify.settings.DockStyle
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue("remember(context) { StartCopy.tab(context) }" in File("src/main/java/app/lyrify/ui/AppShell.kt").readText())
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
        val shell = File("src/main/java/app/lyrify/ui/AppShell.kt").readText()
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
        compose.setContent { LyrifyTheme { Dock(tabs, DockTab.SEARCH, style, dot = true, onSelect = {}) } }
        val resources = compose.activity.resources
        val names = tabs.associateBy { dockItemName(resources.getString(it.label), resources.getString(R.string.nav_attention).takeIf { _ -> it == DockTab.TOOLS }) }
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
}
