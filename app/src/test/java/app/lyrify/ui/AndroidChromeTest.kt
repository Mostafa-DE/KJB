package app.lyrify.ui

import android.app.Application
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.lyrify.R
import app.lyrify.huddle.HuddleState
import app.lyrify.library.SongRef
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.uiSources
import org.jetbrains.compose.resources.StringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment

class AndroidChromeTest {
    @Test
    fun `messages gain an icon and a tone where one fits, failures in the error tone`() {
        assertEquals(Toast("a", R.drawable.ic_lyrics, Tone.SYNCED), messageToast(R.string.check_done_synced, "a"))
        assertEquals(Toast("a", R.drawable.ic_delete, Tone.NONE), messageToast(R.string.removal_done, "a"))
        assertEquals(Toast("a", R.drawable.ic_delete, Tone.NONE), messageToast(R.plurals.dupes_moved, "a"))
        assertEquals(Toast("a", R.drawable.ic_restore_from_trash, Tone.SYNCED), messageToast(R.string.dupes_restored, "a"))
        assertEquals(Toast("a", R.drawable.ic_sync_problem, Tone.ERROR), messageToast(R.string.check_not_saved, "a"))
        listOf(R.string.removal_failed, R.string.dupes_trash_failed, R.string.tones_not_saved, R.string.tones_clock_not_opened).forEach {
            assertEquals(Toast("a", R.drawable.ic_error, Tone.ERROR), messageToast(it, "a"))
        }
        assertEquals(Toast("a"), messageToast(R.string.check_changed, "a"))
    }

    @Test
    fun `only the two root wrappers touch a raw Compose root, and both are there`() {
        // Every source set but the tests', in each module settings.gradle.kts includes; unit tests run in app/.
        val sources = modules(java.io.File("../settings.gradle.kts").readText())
            .flatMap { module ->
                java.io.File("../$module/src").listFiles().orEmpty().filterNot { it.name.contains("test", ignoreCase = true) }
            }
            .flatMap { set -> set.walkTopDown().filter { it.extension == "kt" } }
            .associate { it.invariantSeparatorsPath to it.readText() }
        assertEquals(emptyList<String>(), rootRuleBreaks(sources, rootWrappers))
        // No iPhone unit test can open kjbViewController (a11b-progress.log, U1e r8 fixes), so its one line is read here.
        assertTrue("kjbViewController shows KjbRoot", sources.getValue(rootWrappers.keys.last()).contains(" = ComposeUIViewController { KjbRoot(content) }\n"))
        // MainViewController goes through kjbViewController, so KjbRoot's is the iPhone's one ToastState (U2b r2 N2).
        assertEquals(1, Regex("""\bLocalToasts provides\b""").findAll(sources.getValue(rootWrappers.keys.last())).count())
    }

    @Test
    fun `the root rule fails a raw root named anywhere but the wrappers, however it is written, and a wrapper gone`() {
        val probe = mapOf(
            rootWrappers.keys.first() to
                "import androidx.activity.compose.setContent\nfun ComponentActivity.setKjbContent() = setContent { }\nopen class Host(c: Context) : AbstractComposeView(c)",
            rootWrappers.keys.last() to "import androidx.compose.ui.window.ComposeUIViewController\nfun kjbViewController() = ComposeUIViewController { }",
            "Main.kt" to "fun ComponentActivity.go() = setContent { Screen() }",
            "Aliased.kt" to "import androidx.activity.compose.setContent as show\nfun ComponentActivity.go() = show { Screen() }",
            "Referenced.kt" to "val host = ComponentActivity::setContent",
            "Qualified.kt" to "fun Context.view() =\n    androidx.compose.ui.platform.ComposeView(this)",
            "Viewed.kt" to "class Card(c: Context) : AbstractComposeView(c)",
            "Root.kt" to "fun root() = ComposeUIViewController { Screen() }",
            "Embedded.kt" to "fun card(): UIView = ComposeUIView { Screen() }",
            "Rendered.kt" to "val image = renderComposeScene(1, 1) { Screen() }\nval scene = ImageComposeScene(1, 1) { Screen() }",
            "Mentioned.kt" to "// setContent { Screen() }\nval s = \"\${ComposeView::class}\"",
            "Plain.kt" to "fun Activity.plain() { setContentView(view); builder.setContentTitle(\"ComposeViewer\") }",
            "Wrapped.kt" to "fun ComponentActivity.go() = setKjbContent { Screen() }",
        )
        assertEquals(
            listOf(
                "${rootWrappers.keys.first()} names [import setContent, setContent, AbstractComposeView], not its pinned [import setContent, setContent]",
                "Main.kt line 1 names setContent", "Aliased.kt line 1 names setContent", "Referenced.kt line 1 names setContent",
                "Qualified.kt line 2 names ComposeView", "Viewed.kt line 1 names AbstractComposeView",
                "Root.kt line 1 names ComposeUIViewController", "Embedded.kt line 1 names ComposeUIView",
                "Rendered.kt line 1 names renderComposeScene", "Rendered.kt line 2 names ImageComposeScene",
                "Mentioned.kt line 1 names setContent", "Mentioned.kt line 2 names ComposeView",
            ),
            rootRuleBreaks(probe, rootWrappers).map { it.substringBefore(":") },
        )
        assertEquals(
            listOf("${rootWrappers.keys.first()} is a root wrapper but is gone"),
            rootRuleBreaks(probe.filterKeys { it == rootWrappers.keys.last() }, rootWrappers).map { it.substringBefore(":") },
        )
        assertEquals(
            listOf("app", "ai-addon", "dl-addon", "feature/player"),
            modules("include(\":app\")\n// include(\":old\")\ninclude(\":ai-addon\", \":dl-addon\")\ninclude(\":feature:player\")"),
        )
    }

    /**
     * What breaks the root rule in [files] (path to source): any line outside the wrappers that names a public root API
     * of Compose 1.13 (setContent, ComposeView, AbstractComposeView; on the iPhone ComposeUIViewController, ComposeUIView,
     * renderComposeScene, ImageComposeScene), in code, a comment or a string alike; a wrapper whose names differ from its
     * pin in [wrapperPins] (its import and its one call); and a wrapper that is gone. Each wrapper provides LocalToasts, as
     * KjbRootTest and PlatformUiIosTest check, so a root that goes through one provides it too. Accepted limits: a root
     * hidden on purpose (a name built from pieces, reflection) is out of scope, and compositions with no screen (Glance's
     * provideContent in Widgets.kt, the runtime's Composition) cannot show a KJB screen.
     */
    private val rootWrappers = mapOf(
        "../app/src/main/java/app/lyrify/ui/AndroidChrome.kt" to listOf("import setContent", "setContent"),
        "../shared-ui/src/iosMain/kotlin/app/lyrify/ui/MainViewController.kt" to
            listOf("import ComposeUIViewController", "ComposeUIViewController"),
    )

    /** The modules [settings] (a settings.gradle.kts) includes, as folders: ":a:b" is a/b. */
    private fun modules(settings: String): List<String> =
        Regex("""^include\((.*)\)""", RegexOption.MULTILINE).findAll(settings)
            .flatMap { Regex("\":([^\"]+)\"").findAll(it.groupValues[1]) }
            .map { it.groupValues[1].replace(':', '/') }
            .toList()

    private fun rootRuleBreaks(files: Map<String, String>, wrapperPins: Map<String, List<String>>): List<String> {
        val token = Regex("""\b(setContent|ComposeUIViewController|ComposeUIView|ComposeView|AbstractComposeView|renderComposeScene|ImageComposeScene)\b""")
        return wrapperPins.keys.filterNot { it in files }.map { "$it is a root wrapper but is gone: put it back or change the list" } +
            files.flatMap { (path, source) ->
                val hits = source.lines().flatMapIndexed { index, line ->
                    token.findAll(line).map { index + 1 to if (line.trimStart().startsWith("import ")) "import ${it.value}" else it.value }
                }
                val pin = wrapperPins[path]
                when {
                    pin == null -> hits.map { (line, name) ->
                        "$path line $line names ${name.removePrefix("import ")}: set the root through setKjbContent or kjbViewController"
                    }
                    hits.map { it.second } != pin -> listOf("$path names ${hits.map { it.second }}, not its pinned $pin: a wrapper holds one root")
                    else -> emptyList()
                }
            }
    }

    // The dock

    @Test
    fun `the dock has four destinations, Library, Playlists, Search and Tools`() {
        assertEquals(listOf(DockTab.LIBRARY, DockTab.PLAYLISTS, DockTab.SEARCH, DockTab.TOOLS), DOCK_TABS)
        val shared = sharedResources<StringResource>("getAllStringResources")
        assertEquals(listOf("nav_library", "nav_playlists", "nav_search", "nav_tools").map { shared.getValue(it) }, DOCK_TABS.map { it.label })
        // Unit tests run in the module's folder.
        val strings = java.io.File("src/main/res/values/strings.xml").readText()
        assertTrue("""<string name="nav_playlists">Playlists</string>""" in strings)
    }

    @Test
    fun `every item the bar can hold has a name of its own, Queues, Favourites, Downloads and Books among them`() {
        assertEquals(
            listOf("nav_queues", "nav_favourites", "nav_downloads", "nav_books").map { sharedResources<StringResource>("getAllStringResources").getValue(it) },
            listOf(DockTab.QUEUES, DockTab.FAVOURITES, DockTab.DOWNLOADS, DockTab.BOOKS).map { it.label },
        )
        assertEquals(DockTab.entries.size, DockTab.entries.map { it.label }.distinct().size)
        val strings = java.io.File("../shared-ui/src/commonMain/composeResources/values/strings_bar.xml").readText()
        listOf("Queues", "Favourites", "Downloads", "Books").forEach { assertTrue(it, ">$it</string>" in strings) }
    }

    // The main pages' header (user decision 2026-11-11, changed the same day): the KJB logo, then the page's title

    @Test
    fun `each dock destination's header is the KJB logo then its own name, the logo silent, the heading only the title`() {
        assertEquals(DOCK_TABS.map { it.label }, DOCK_TABS.map { headerPage(it) })
        val chrome = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Chrome.kt").readText()
        val logo = chrome.substringAfter("private fun HeaderLogo(").substringBefore("\n}\n")
        // The launcher's black tile with the Note arm K, default cover A, decorative.
        assertTrue(logo, "Res.drawable.kjb_default_cover" in logo && "contentDescription = null" in logo)
        val strings = java.io.File("src/main/res/values/strings.xml").readText()
        // No brand words in the header any more, and the visible app name stays KJB.
        assertFalse("header_brand" in strings)
        assertTrue("""<string name="app_name">KJB</string>""" in strings)
        assertTrue(HEADER_LOGO.value in 28f..32f)
    }

    @Test
    fun `the default cover is one drawing in the app and in its shared screens`() {
        // Two copies: :app's for the widget, the notification and Android Auto, shared-ui's for the screens (U2c).
        val app = java.io.File("src/main/res/drawable/kjb_default_cover.xml").readText()
        assertEquals(app, java.io.File("../shared-ui/src/commonMain/composeResources/drawable/kjb_default_cover.xml").readText())
    }

    @Test
    fun `only the bar's pages carry the logo, every inner page keeps Back and its own title`() {
        val ui = uiSources().associate { it.name to it.readText() }
        val uses = ui.mapValues { (_, text) -> Regex("MainTopBar\\(").findAll(text).count() }.filterValues { it > 0 } - "Chrome.kt"
        // KJB 3.1: Queues, Favourites, Downloads and Books are roots too when the user puts them on the bar; Insights in
        // 3.2 (changed on purpose, IN1). Changed on purpose (U2h-a): the iPhone's roots show their header until their screens come.
        assertEquals(
            mapOf(
                "LibraryScreen.kt" to 2, "SearchScreen.kt" to 1, "ToolsScreen.kt" to 1, "QueuesPage.kt" to 1, "CollectionPages.kt" to 1, "DownloadsScreen.kt" to 1, "BooksScreen.kt" to 1,
                "ListeningScreen.kt" to 1, "HuddleScreen.kt" to 1, "MainViewController.kt" to 1,
            ),
            uses,
        )
        // Each from its root: Library, Playlists, Search and Tools, then the new ones.
        listOf(
            "LibraryScreen.kt" to "DockTab.LIBRARY", "LibraryScreen.kt" to "DockTab.PLAYLISTS", "SearchScreen.kt" to "DockTab.SEARCH", "ToolsScreen.kt" to "DockTab.TOOLS",
            "QueuesPage.kt" to "DockTab.QUEUES", "DownloadsScreen.kt" to "DockTab.DOWNLOADS", "BooksScreen.kt" to "DockTab.BOOKS", "ListeningScreen.kt" to "DockTab.INSIGHTS",
            "HuddleScreen.kt" to "DockTab.HUDDLE",
        ).forEach { (file, tab) -> assertTrue("$file $tab", "MainTopBar($tab" in ui.getValue(file)) }
        // The inner pages' bars keep their Back.
        assertTrue(Regex("LyrifyTopBar\\(").findAll(ui.getValue("CollectionPages.kt") + ui.getValue("SettingsScreen.kt") + ui.getValue("CoversTagsScreen.kt")).count() >= 4)
        assertTrue("navigation = { ChromeIconButton(R.drawable.ic_arrow_back" in ui.getValue("CoversTagsScreen.kt"))
    }

    // Huddle in every main page's header (user 2026-11-23, r4: "reachable everywhere"), HH1; at the end of the line as a
    // pill with its word (user 2026-11-24, item 68), HH2

    /** MainTopBar's body, which every bar root's header is (the test above) and no inner page's. */
    private fun mainHeader(): String = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Chrome.kt").readText().substringAfter("fun MainTopBar(").substringBefore("\n}\n")

    @Test
    fun `every bar root's header ends with Huddle, after the page's own buttons, the title in what is left, Huddle's own root none`() {
        val header = mainHeader()
        // One measured line, as the list header's: the title (logo and words), the page's own buttons, then Huddle.
        assertTrue(header, "SubcomposeLayout(Modifier.heightIn(min = BAR_HEIGHT).padding(start = 20.dp, end = 12.dp))" in header)
        assertTrue(header, "subcompose(\"actions\") { Row(verticalAlignment = Alignment.CenterVertically, content = actions) }" in header)
        assertTrue(header, "val huddle = if (tab == DockTab.HUDDLE || !hasHuddle) emptyList() else {" in header)
        // The page's buttons, then Huddle at the very end; the title from the start in what they leave, shortened if it must.
        assertTrue(header, "val end = buttons + huddle.sumOf { it.width }" in header)
        assertTrue(header, "Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)" in header)
        assertTrue(header, "titlePart.map { it.measure(loose.copy(maxWidth = (constraints.maxWidth - end).coerceAtLeast(0))) }" in header)
        val placed = header.substringAfter("layout(constraints.maxWidth, height) {")
        listOf(
            "shownTitle.forEach { it.placeRelative(0, (height - it.height) / 2) }",
            "own.forEach { it.placeRelative(constraints.maxWidth - end, (height - it.height) / 2) }",
            "huddle.forEach { it.placeRelative(constraints.maxWidth - it.width, (height - it.height) / 2) }",
        ).forEach { assertTrue(placed, it in placed) }
        // TalkBack: one heading, the title alone (the logo is silent), then the page's buttons, then Huddle.
        assertTrue(header, "Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) { heading() })" in header)
        // Only there: an inner page's bar (Back and its own title, Settings among them) and the player have none. Huddle's
        // history pages (Page.HuddleCards and the others) are other pages, opened from Huddle's own.
        val ui = uiSources().associate { it.name to it.readText() }
        assertEquals(setOf("Chrome.kt"), ui.filterValues { Regex("(?<!fun )HuddleButton[ ({]").containsMatchIn(it) }.keys)
        // Besides the headers, only What's new's Try it opens Huddle's page (a Camp starts there, fx9).
        assertEquals(setOf("Chrome.kt", "WhatsNew.kt"), ui.filterValues { Regex("nav\\.open\\(Page\\.Huddle\\b").containsMatchIn(it) }.keys)
        assertFalse("MainTopBar(" in ui.getValue("PlayerScreen.kt") || "MainTopBar(" in ui.getValue("SettingsScreen.kt"))
    }

    @Test
    fun `the header's Huddle keeps its word only while the title fits whole beside it and the page's buttons, else its glyph alone`() {
        // Measured from the app's fonts at the largest font (Android 14's 200%) on a 360 dp phone: 328 dp between the
        // header's paddings, the pill with its word 137 dp; a title is the logo, its gap and the words whole.
        val line = 328
        val pill = 137
        assertTrue("Tools", huddleWord(line, title = 130, buttons = 0, huddle = pill))
        assertTrue("Library", huddleWord(line, title = 161, buttons = 0, huddle = pill))
        assertTrue("Insights", huddleWord(line, title = 176, buttons = 0, huddle = pill))
        // Favourites' long title, or Library with a button of its own: the word goes before a letter of the title does.
        assertFalse("Favourites", huddleWord(line, title = 220, buttons = 0, huddle = pill))
        assertFalse("Library with Search off the bar", huddleWord(line, title = 161, buttons = 48, huddle = pill))
        // At the edge: the word while all of it fits, not a dp more.
        assertTrue(huddleWord(line, title = 191, buttons = 0, huddle = pill))
        assertFalse(huddleWord(line, title = 192, buttons = 0, huddle = pill))
        // The same font, title and buttons on a 412 dp phone keep the word: measured width decides, never the font scale.
        assertTrue("Library with Search off the bar, 412 dp", huddleWord(380, title = 161, buttons = 48, huddle = pill))
        // The header asks with the title whole (its widest), the page's buttons as measured and the pill with its word, then
        // draws the one form that fits. The pill with its word is measured from a copy never shown, so it runs no clocks of
        // its own while a friend plays (Grok, hh2): only the Huddle on screen moves.
        val header = mainHeader()
        assertTrue(header, "subcompose(\"huddle width\") { CompositionLocalProvider(LocalLayerHeaded provides false) { HuddleButton(word = true) {} } }" in header)
        assertTrue(header, "huddleWord(constraints.maxWidth, titlePart.sumOf { it.maxIntrinsicWidth(constraints.maxHeight) }, buttons, withWord)" in header)
        assertTrue(header, header.indexOf("huddleWord(") < header.indexOf("subcompose(\"huddle\") {"))
        assertEquals(1, Regex("HuddleButton\\(word\\)").findAll(header).count())
        assertTrue("fun huddleMoves(): Boolean = !LocalReducedMotion.current && LocalLayerHeaded.current" in java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleParts.kt").readText())
        assertFalse(header, "fontScale" in header)
        // The glyph alone keeps the chip's tap of at least 48 dp.
        val chip = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Controls.kt").readText().substringAfter("fun LyrifyChip(").substringBefore("\n}\n")
        assertTrue(chip, ".minimumInteractiveComponentSize()" in chip)
    }

    @Test
    fun `the iPhone's bar leaves the keyboard to the screen and gives way to a view and to Tools' pages but Huddle's, by the shared bottomSlot`() {
        // U2h-a council r1 C: on the name step the bar rode up on the keyboard over Save. The simulator's LaunchTest checks
        // Save stays hittable with the keyboard up; iOS has no isImeVisible, so the keyboard's inset says it. A Camp's recap
        // covers the bar, as every view does (U2h-b slice 2).
        val shell = java.io.File("../shared-ui/src/iosMain/kotlin/app/lyrify/ui/MainViewController.kt").readText()
        assertTrue("val slot = bottomSlot(nav.selectionBar != null, state.chrome, ime, fullScreen = state.views.isNotEmpty())" in java.io.File("src/main/java/app/lyrify/ui/AndroidShell.kt").readText())
        assertTrue(shell, "val ime = WindowInsets.ime.getBottom(density) > 0\n" in shell)
        assertTrue(shell, "val slot = bottomSlot(nav.selectionBar != null, nav.state.chrome || top is Page.Huddle || top is Page.HuddlePages, ime, fullScreen = nav.state.views.isNotEmpty())" in shell)
        assertTrue(shell, "slot = slot," in shell)
        assertFalse(shell, "slot = BottomSlot." in shell)
    }

    @Test
    fun `the iPhone's bar and Settings' page of it go by the same offers, its Books by the library`() {
        // No iPhone unit test sees what the shell gives the page (LocalDockBar); PlayerShellIosTest has the bar itself.
        val shell = java.io.File("../shared-ui/src/iosMain/kotlin/app/lyrify/ui/MainViewController.kt").readText()
        assertTrue(shell, "val offers = DockOffers(features.downloads, booksOffered(LocalUiGraph.current.library.collectAsState().value))" in shell)
        assertTrue(shell, "dockItems(display.dock) { features.offers(it) && offers.offers(it) }" in shell)
        assertTrue(shell, "LocalDockBar provides DockBar(items, offered = offers, " in shell)
    }

    @Test
    fun `the iPhone's screen is light or dark as the stored theme says before its first frame, and its window with it`() {
        // Dead button 7. No iPhone unit test can open kjbViewController, so what it is made with is read here.
        val shell = java.io.File("../shared-ui/src/iosMain/kotlin/app/lyrify/ui/MainViewController.kt").readText()
        assertTrue(shell, "}.apply { overrideUserInterfaceStyle = interfaceStyleOf(IosSettings.now()?.display?.theme ?: ThemeChoice.SYSTEM) }" in shell)
        val changed = shell.substringAfter("private fun WindowTheme(").substringBefore("\n}\n")
        // The controller too, or it would keep the theme KJB opened with.
        assertTrue(changed, "controller.overrideUserInterfaceStyle = style\n        window.overrideUserInterfaceStyle = style" in changed)
    }

    @Test
    fun `the iPhone's Play on tile is Apple's route button, as large as the tile and in its colour, and a slow drag on it scrolls`() {
        // Compose's tests have no place for a UIView, so what the tile is made of is read here.
        val source = java.io.File("../shared-ui/src/iosMain/kotlin/app/lyrify/ui/UiGraph.ios.kt").readText()
        val tile = source.substringAfter("override val outputButton: @Composable (Modifier, Color) -> Unit = { modifier, tile ->", "").substringBefore("\n    }\n")
        listOf(
            "UIKitView(",
            "factory = ::routeButton,",
            "modifier = modifier,",
            "it.backgroundColor = UIColor(red = tile.red.toDouble(), green = tile.green.toDouble(), blue = tile.blue.toDouble(), alpha = tile.alpha.toDouble())",
            "UIKitInteropInteractionMode.Cooperative(delayMillis = 500)",
        ).forEach { assertTrue("$it is not in: $tile", it in tile) }
        assertTrue("fun routeButton(): AVRoutePickerView = AVRoutePickerView()" in source)
    }

    @Test
    fun `the header's Huddle opens the page Tools' Huddle row opens, from every bar root, so it asks for a name there first`() {
        // Back from it comes back to the header's page (NavTest); Tools' row keeps going back to Tools.
        assertTrue(mainHeader(), "HuddleButton(word) { nav.open(Page.Huddle(), keepOrigin = true) }" in mainHeader())
        assertEquals(Page.Huddle(), Tool.HUDDLE.page)
        // Huddle on the bar too (its optional item) changes nothing: the header still opens Tools' Huddle page.
        val bar = listOf(DockTab.LIBRARY, DockTab.HUDDLE, DockTab.SEARCH, DockTab.TOOLS)
        DockTab.entries.filter { it != DockTab.HUDDLE }.forEach { root ->
            listOf(DOCK_TABS, bar).forEach { docked ->
                val opened = NavState.start(root).open(Page.Huddle(), docked = docked, keepOrigin = true)
                assertEquals("$root", DockTab.TOOLS, opened.tab)
                assertEquals("$root", listOf<Page>(Page.Huddle()), opened.pages)
            }
        }
        // That page asks for a name before anything else until one is picked, then shows Huddle.
        assertEquals(NameGate.NAME, nameGate(HuddleState()))
        assertNull(nameGate(HuddleState(name = "Juniper")))
    }

    /** The headers' Huddle's body (HuddleParts.kt): its whole look, in one place so another can take its place. */
    private fun huddleButton(): String = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleParts.kt").readText().substringAfter("internal fun HuddleButton(").substringBefore("\n}\n")

    @Test
    fun `the header's Huddle is the sort chip's tonal pill with the Huddle glyph and its word, live with the bars and a ring round the pill`() {
        val button = huddleButton()
        val parts = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleParts.kt").readText()
        val chrome = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Chrome.kt").readText()
        val chip = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Controls.kt").readText().substringAfter("fun LyrifyChip(").substringBefore("\n}\n")
        val sort = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Lists.kt").readText().substringAfter("private fun SortChip(").substringBefore("\n}\n")
        // The user's pick (2026-11-24): a tonal pill like Library's "Title" sort chip, the same LyrifyChip at rest, the glyph
        // (idea B: two friends round a note) where its icon goes, padded as one, the sort icon's ink, and the word Huddle
        // unless the line is too narrow; the glass circle's own form went with it.
        assertTrue(parts, "internal fun HuddleButton(word: Boolean, onClick: () -> Unit)" in parts)
        assertTrue(sort, "LyrifyChip(selected = false, onClick = onClick, role = Role.Button, icon = glyph(Glyph.SORT), iconTint = MaterialTheme.colorScheme.onSurfaceVariant" in sort)
        listOf("LyrifyChip(", "selected = false,", "onClick = onClick,", "role = Role.Button,", "leading = {", "val ink = colors.onSurfaceVariant").forEach { assertTrue(button, it in button) }
        assertTrue(button, "if (word) Text(stringResource(Res.string.huddle_title), maxLines = 1, modifier = Modifier.clearAndSetSemantics {})" in button)
        assertTrue(chip, "start = if (icon != null || leading != null) 11.dp else 14.dp" in chip && "leading?.invoke()" in chip)
        assertTrue(button, "vectorOf(glyph(Glyph.HUDDLE))" in button && "ChromeIconButton(" !in button)
        // The glass circle's drawing form stays for Insights' Play your story (in2u), not for Huddle.
        assertEquals(2, Regex("fun ChromeIconButton\\(").findAll(chrome).count())
        val story = java.io.File("src/main/java/app/lyrify/ui/ListeningScreen.kt").readText().substringAfter("private fun StoryButton(").substringBefore("\n}\n")
        assertTrue(story, "ChromeIconButton(stringResource(R.string.insights_story_play_yours), onClick) {" in story)
        val glyph = java.io.File("../shared-ui/src/androidMain/res/drawable/ic_huddle.xml").readText()
        assertTrue(glyph, """android:viewportWidth="24"""" in glyph && """android:name="friends"""" in glyph && """android:name="note"""" in glyph)
        // The note, the bars and the plus are cut out of the pill's own colour, a chip's at rest.
        assertTrue(button, "val ground = colors.surfaceContainerHigh" in button && "!selected -> colors.surfaceContainerHigh" in chip)
        // A friend playing: the note gives way to Huddle's three coral bars, cut out of the friends, and a ring pulses out
        // round the pill (drawn on the capsule itself, under it), resting with Remove animations and on a hidden root;
        // several playing, their count; no name yet, an ink plus.
        val bars = button.substringAfter("Equaliser(").substringBefore("\n                        )")
        assertTrue(bars, bars.trimStart().startsWith("brand.highlight,") && "count = 3," in bars && "gap = ground," in bars)
        assertTrue(button, "val pulse = if (lit <= 0f) null else if (huddleMoves()) rememberInfiniteTransition(label = \"huddle ring\")" in button)
        // The ring pulses on the mockup's curve, a Motion token as every screen's motion is (Grok round 2, reuse).
        assertTrue(button, "tween(RING_PULSE_MS, easing = Motion.Pulse)" in button)
        assertEquals(CubicBezierEasing(0.2f, 0.6f, 0.4f, 1f), Motion.Pulse)
        val ring = button.substringAfter("capsule = if (lit > 0f) Modifier.drawBehind {").substringBefore("} else Modifier,")
        assertTrue(ring, "drawRoundRect(" in ring && "CornerRadius(size.height / 2 + out)" in ring && "?: 0.6f" in ring)
        assertTrue(chip, ".minimumInteractiveComponentSize()\n            .then(capsule)\n            .indication(" in chip)
        // The glyph's two paths, parsed once and drawn by name: the friends, then the note in front of them.
        assertTrue(button, "drawPath(friends, ink)" in button && "drawPath(note, ink, shown)" in button && "getValue(" !in button)
        assertTrue(button, "AnimatedVisibility(live.joined && live.playing.size > 1" in button && "CountBadge(count.value, ring = ground)" in button)
        assertTrue(button, "AnimatedVisibility(!live.joined" in button && "glyph(Glyph.ADD)" in button && "chrome.action" in button)
        // The count is cut out of the pill as the plus is (Grok, hh2); the bar's and Tools' counts keep the glass round them.
        val badge = chrome.substringAfter("fun CountBadge(").substringBefore("\n}\n")
        assertTrue(badge, badge.startsWith("count: Int, modifier: Modifier = Modifier, ring: Color = MaterialTheme.colorScheme.surfaceContainer)") && ".background(ring, CircleShape)" in badge)
        assertFalse(parts, "CubicBezierEasing(" in parts)
        assertTrue("fun Equaliser(color: Color, modifier: Modifier = Modifier, count: Int = EQ_MS.size, gap: Color? = null)" in parts)
        // One state for the bar's dot and every header: the shell's, never a second clock that could disagree with the bar.
        assertTrue(button, "val live = LocalDockBar.current.huddleLive?.value ?: HuddleLive()" in button)
        // Changed on purpose (U2h-a): once in each shell, Android's and the iPhone's.
        val reads = uiSources().associate { it.name to Regex("(?<!fun )rememberHuddleLive\\(\\)").findAll(it.readText()).count() }.filterValues { it > 0 }
        assertEquals(mapOf("AndroidShell.kt" to 1, "MainViewController.kt" to 1), reads)
        val shell = java.io.File("src/main/java/app/lyrify/ui/AndroidShell.kt").readText()
        assertTrue("LocalDockBar provides DockBar(items, dot, offers, huddleLive)" in shell && "live = huddleLive.value.playing.isNotEmpty()" in shell)
        assertNull(DockBar().huddleLive)
    }

    @Test
    fun `TalkBack hears Huddle, then not joined yet, who is playing now or how many, once, with or without the word`() {
        assertEquals("Huddle, Wren is playing now", dockItemName("Huddle", null, "Wren is playing now"))
        val strings = java.io.File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        listOf(
            """<string name="huddle_title">Huddle</string>""",
            """<string name="huddle_header_not_joined">not joined yet</string>""",
            """<string name="huddle_header_playing">%1${'$'}s is playing now</string>""",
            """<item quantity="other">%1${'$'}s friends playing now</item>""",
        ).forEach { assertTrue(it, it in strings) }
        val button = huddleButton()
        assertTrue(button, "if (!live.joined) stringResource(Res.string.huddle_header_not_joined) else null" in button)
        assertTrue(button, "1 -> stringResource(Res.string.huddle_header_playing, live.playing.single())" in button)
        assertTrue(button, "else -> pluralStringResource(Res.plurals.huddle_header_playing_count, live.playing.size, plainNumber(live.playing.size.toLong()))" in button)
        // The pill is one Button named so; its word is shown, not read a second time.
        assertTrue(button, "modifier = Modifier.semantics { contentDescription = name }," in button)
        assertTrue(button, "modifier = Modifier.clearAndSetSemantics {})" in button)
    }

    @Test
    fun `every device test that draws a bar root's page gives it the navigator its header's Huddle opens with`() {
        // AppShell provides it to every real page; a device test drawing a root without it would crash in its header.
        val roots = Regex("""\b(LibraryPage|PlaylistsPage|SearchPage|BooksPage|AndroidToolsScreen)\(|\b(QueuePage|CollectionPage|ListeningPage)\([^\n]*root = true|\b(DownloadsPage|HuddlePage)\(onBack = null""")
        val tests = java.io.File("src/androidTest/java/app/lyrify").walk().filter { it.extension == "kt" }.associate { it.name to it.readText() }.filterValues { roots.containsMatchIn(it) }
        assertTrue(tests.keys.toString(), "ToolsScreenDeviceTest.kt" in tests && "M3uScreensDeviceTest.kt" in tests)
        tests.forEach { (name, text) -> assertTrue(name, "LocalNavigator provides" in text) }
    }

    @Test
    fun `Tools gets a dot when Check these, Duplicates or the AI need the user`() {
        assertFalse(toolsDot(checks = 0, duplicates = 0, aiAttention = false))
        assertTrue(toolsDot(checks = 3, duplicates = 0, aiAttention = false))
        assertTrue(toolsDot(checks = 0, duplicates = 4, aiAttention = false))
        assertTrue(toolsDot(checks = 0, duplicates = 0, aiAttention = true))
    }

    @Test
    fun `a dock item's name folds in its dot`() {
        assertEquals("Tools, Something needs you", dockItemName("Tools", "Something needs you"))
        assertEquals("Library", dockItemName("Library", null))
    }
}

/** The Android root wrapper run for real: it provides LocalToasts, and each activity's first frame goes through it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KjbRootTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `setKjbContent provides a live LocalToasts, so a message shows, and Detached where it is given`() {
        val failure = runCatching {
            compose.runOnUiThread {
                compose.activity.setKjbContent {
                    val toasts = LocalToasts.current
                    LaunchedEffect(toasts) { toasts.show("Rock on") }
                    ToastSlot()
                }
            }
            compose.waitForIdle()
        }.exceptionOrNull()
        assertNull(failure?.toString(), failure)
        compose.onNodeWithText("Rock on").assertExists()
        var detached: ToastState? = null
        compose.runOnUiThread { compose.activity.setKjbContent(ToastState.Detached) { detached = LocalToasts.current } }
        compose.waitForIdle()
        assertTrue(detached === ToastState.Detached)
    }

    @Test
    fun `each activity's first frame composes through the wrapper without failing`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        ShadowEnvironment.addExternalDir("music")
        // Checked a moment ago: the shell's update check does not ask GitHub from a test.
        app.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().putLong("lastCheck", System.currentTimeMillis()).commit()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), null)
        // The lock screen's lyrics open only over a locked phone with a song loaded. PlayerGraph lives as long as the JVM,
        // so an earlier test class may leave the queues read with nothing loaded (CI's single fork): they would close at once.
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        val core = PlayerGraph.core(app)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        val before = core.book.value
        val song = SongRef("/storage/emulated/0/Music/song.mp3")
        compose.runOnUiThread { core.change { QueueBook().play(listOf(song), 0, QueueSource(SourceKind.FOLDER, "music", "Music"), now = 1).book } }
        val opened = listOf(
            Intent(app, MainActivity::class.java),
            Intent(app, LockLyricsActivity::class.java),
            Intent(app, SaveToKjbActivity::class.java).setAction(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_TEXT, "https://example.invalid/song"),
            Intent(app, WidgetAddActivity::class.java).putExtra(WidgetAddActivity.EXTRA_PATH, "/storage/emulated/0/Music/song.mp3"),
        ).map { intent ->
            intent.component?.className?.substringAfterLast('.') to runCatching {
                ActivityScenario.launch<ComponentActivity>(intent).use { scenario ->
                    shadowOf(Looper.getMainLooper()).idle()
                    var children = 0
                    scenario.onActivity { children = it.findViewById<ViewGroup>(android.R.id.content).childCount }
                    children
                }
            }.fold({ "root views $it" }, { it.toString() })
        }
        compose.runOnUiThread { core.change { before } }
        val activities = listOf("MainActivity", "LockLyricsActivity", "SaveToKjbActivity", "WidgetAddActivity")
        assertEquals(activities.map { it to "root views 1" }, opened)
    }
}

