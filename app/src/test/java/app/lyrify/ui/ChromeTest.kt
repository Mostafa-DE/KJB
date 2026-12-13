package app.lyrify.ui

import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.lyrify.R
import app.lyrify.huddle.HuddleState
import app.lyrify.settings.DockTab
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChromeTest {
    // Toasts: the newest replaces the one on screen

    @Test
    fun `a newer message replaces the one on screen at once, never waiting behind it`() = runTest {
        val toasts = ToastState()
        val first = async { toasts.show(Toast("Added to a made-up list", action = "Undo")) }
        runCurrent()
        assertEquals("Added to a made-up list", toasts.current?.toast?.text)
        val second = async { toasts.show(Toast("Shuffle on")) }
        runCurrent()
        assertEquals("Shuffle on", toasts.current?.toast?.text)
        // Its Undo went away untapped; its caller hears so at the message's own time (the tests below).
        assertFalse(first.await())
        toasts.current?.dismiss()
        runCurrent()
        assertNull(toasts.current)
        assertFalse(second.isActive)
    }

    @Test
    fun `a replaced message ends once, and its late timer or tap does not touch the newer one`() = runTest {
        val toasts = ToastState()
        var ended = 0
        var acted: Boolean? = null
        launch {
            acted = toasts.show(Toast("Removed from a made-up list", action = "Undo"))
            ended++
        }
        runCurrent()
        val replaced = toasts.current!!
        val newer = async { toasts.show(Toast("Lyrics saved")) }
        runCurrent()
        // The replaced pill's own timer, or a tap on its Undo while it fades, arrives late: nothing changes.
        replaced.dismiss(acted = true)
        replaced.dismiss()
        advanceUntilIdle()
        assertEquals(1, ended)
        assertEquals(false, acted)
        assertEquals("Lyrics saved", toasts.current?.toast?.text)
        assertTrue(newer.isActive)
        toasts.current?.dismiss()
        assertFalse(newer.await())
    }

    @Test
    fun `three quick messages leave only the last on screen, each earlier caller ended once`() = runTest {
        val toasts = ToastState()
        val calls = (1..3).map { n -> async { toasts.show(Toast("Message $n")) } }
        runCurrent()
        assertEquals("Message 3", toasts.current?.toast?.text)
        // Without an action there is nothing to keep: the replaced callers are done at once.
        assertFalse(calls[0].isActive)
        assertFalse(calls[1].isActive)
        assertTrue(calls[2].isActive)
        toasts.current?.dismiss()
        runCurrent()
        assertNull(toasts.current)
    }

    // Toasts: a compact pill just above the Now bar or the dock (phone test 2026-11-11)

    @Test
    fun `a message is a one-line pill 40 dp high, centred, floating 10 dp above the bar and never over it`() {
        assertEquals(40f, TOAST_HEIGHT.value, 0f)
        assertEquals(10f, TOAST_GAP.value, 0f)
        // Up from its slot (the top of the Now bar, or of the dock when nothing plays): centred, its bottom edge the gap above.
        assertEquals(IntOffset(300, -(120 + 30)), toastPlace(ToastFloat.UP, slotWidth = 1000, size = IntSize(400, 120), gap = 30))
        // Down from its slot (under the player's top bar): centred, its top edge the gap below.
        assertEquals(IntOffset(300, 30), toastPlace(ToastFloat.DOWN, slotWidth = 1000, size = IntSize(400, 120), gap = 30))
        // As wide as its slot at most, never off its start.
        assertEquals(0, toastPlace(ToastFloat.UP, slotWidth = 1000, size = IntSize(1000, 120), gap = 30).x)
    }

    // Toasts: what an Undo needs is never let go sooner than its message's own time

    @Test
    fun `a replaced Undo message lets go of what its Undo needs no sooner than its own time`() = runTest {
        val toasts = ToastState()
        var letGo = false
        var undone = false
        // As the sync editor's Save: Undo tapped, it is undone; else its backup is deleted.
        launch {
            val acted = toasts.show(Toast("Synced lyrics saved", action = "Undo"))
            undone = acted
            letGo = !acted
        }
        runCurrent()
        val newer = async { toasts.show(Toast("Shuffle on")) }
        runCurrent()
        // Its Undo went away at once, as Snackbar's does; the backup stays until its 6 s are up.
        assertEquals("Shuffle on", toasts.current?.toast?.text)
        advanceTimeBy(5_999)
        assertFalse(letGo)
        advanceTimeBy(2)
        assertTrue(letGo)
        assertFalse(undone)
        toasts.current?.dismiss()
        assertFalse(newer.await())
    }

    @Test
    fun `an Undo tapped still undoes at once, and one whose time ran out or was swiped away still lets go at once`() = runTest {
        val toasts = ToastState()
        val tapped = async { toasts.show(Toast("Synced lyrics saved", action = "Undo")) }
        runCurrent()
        toasts.current?.dismiss(acted = true)
        runCurrent()
        assertFalse(tapped.isActive)
        assertTrue(tapped.await())
        val gone = async { toasts.show(Toast("Synced lyrics saved", action = "Undo")) }
        runCurrent()
        toasts.current?.dismiss()
        runCurrent()
        assertFalse(gone.isActive)
        assertFalse(gone.await())
    }

    @Test
    fun `with a longer accessibility timeout a replaced Undo message keeps what its Undo needs that long`() = runTest {
        val toasts = ToastState(phone { own, controls -> if (controls) 30_000L else own })
        var letGo = false
        launch { letGo = !toasts.show(Toast("Synced lyrics saved", action = "Undo")) }
        runCurrent()
        // The pill on screen waits the same time.
        assertEquals(30_000L, toasts.current?.millis)
        val newer = async { toasts.show(Toast("Shuffle on")) }
        runCurrent()
        assertEquals(3_000L, toasts.current?.millis)
        advanceTimeBy(29_999)
        assertFalse(letGo)
        advanceTimeBy(2)
        assertTrue(letGo)
        toasts.current?.dismiss()
        assertFalse(newer.await())
    }

    @Test
    fun `a message replaced after its own time was up ends for its caller at once`() = runTest {
        val toasts = ToastState()
        val held = async { toasts.show(Toast("Synced lyrics saved", action = "Undo")) }
        runCurrent()
        // Held under a finger past its 6 s, then replaced.
        advanceTimeBy(7_000)
        val newer = async { toasts.show("Shuffle on") }
        runCurrent()
        assertFalse(held.isActive)
        assertFalse(held.await())
        toasts.current?.dismiss()
        assertFalse(newer.await())
    }

    @Test
    fun `the caller hears whether the message's action was tapped`() = runTest {
        val toasts = ToastState()
        val acted = async { toasts.show(Toast("Song moved to trash", action = "Undo")) }
        runCurrent()
        toasts.current?.dismiss(acted = true)
        assertTrue(acted.await())
        val timedOut = async { toasts.show("Tone deleted") }
        runCurrent()
        toasts.current?.dismiss()
        assertFalse(timedOut.await())
    }

    @Test
    fun `a message whose caller went away leaves the screen`() = runTest {
        val toasts = ToastState()
        val shown = async { toasts.show("Tone deleted") }
        runCurrent()
        shown.cancel()
        runCurrent()
        assertNull(toasts.current)
    }

    @Test
    fun `the newest slot on screen shows the message, and the one under it takes over when it leaves`() {
        val toasts = ToastState()
        val shell = Any()
        val sheet = Any()
        toasts.register(shell)
        assertTrue(toasts.showsIn(shell))
        toasts.register(sheet)
        assertFalse(toasts.showsIn(shell))
        assertTrue(toasts.showsIn(sheet))
        toasts.unregister(sheet)
        assertTrue(toasts.showsIn(shell))
        toasts.unregister(shell)
        assertFalse(toasts.showsIn(shell))
    }

    /** Council u7 r2 (Grok P3): a turn of the phone left a message's caller waiting for ever on a state no screen had. */
    @Test
    fun `a ToastState that ended lets its message's caller go, and drops any message shown after`() = runTest {
        val toasts = ToastState()
        val shown = async { toasts.show(Toast("Saved", action = "Undo")) }
        runCurrent()

        toasts.end()

        assertFalse(shown.await())
        assertTrue(toasts.ended)
        assertEquals(false, withTimeoutOrNull(1_000) { toasts.show(Toast("Lyrics saved")) })
        assertNull(toasts.current)
    }

    @Test
    fun `without the app's ToastState a debug build fails loud`() {
        assertThrows(IllegalStateException::class.java) { missingToasts(debug = true) }
    }

    @Test
    fun `without it a release build drops a message at once instead of waiting for ever`() = runTest {
        val toasts = missingToasts(debug = false)
        assertEquals(false, withTimeoutOrNull(1_000) { toasts.show("Tone deleted") })
        assertNull(toasts.current)
    }

    @Test
    fun `a message stays 3 seconds, 6 with an action or two lines`() {
        assertEquals(3_000L, toastMillis(Toast("Tone deleted"), a11y = null))
        assertEquals(6_000L, toastMillis(Toast("Tone deleted", action = "Undo"), a11y = null))
        assertEquals(6_000L, toastMillis(Toast("Couldn't open your Clock app. Open it from your home screen."), a11y = null))
    }

    @Test
    fun `the phone's accessibility timeout stretches a message, an action asked as controls, and never shortens it`() {
        val asked = mutableListOf<Boolean>()
        // As Android's: one time for controls, another for text alone.
        val slow = phone { own, controls ->
            asked += controls
            if (controls) 30_000L else maxOf(own, 10_000L)
        }
        assertEquals(30_000L, toastMillis(Toast("Song moved to trash", action = "Undo"), slow))
        assertEquals(10_000L, toastMillis(Toast("Tone deleted"), slow))
        assertEquals(listOf(true, false), asked)
        // A phone that answers less than the message's own time never cuts it short.
        val hasty = phone { _, _ -> 1_000L }
        assertEquals(6_000L, toastMillis(Toast("Song moved to trash", action = "Undo"), hasty))
        assertEquals(3_000L, toastMillis(Toast("Tone deleted"), hasty))
    }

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

    // The dock

    @Test
    fun `the dock has four destinations, Library, Playlists, Search and Tools`() {
        assertEquals(listOf(DockTab.LIBRARY, DockTab.PLAYLISTS, DockTab.SEARCH, DockTab.TOOLS), DOCK_TABS)
        assertEquals(listOf(R.string.nav_library, R.string.nav_playlists, R.string.nav_search, R.string.nav_tools), DOCK_TABS.map { it.label })
        // Unit tests run in the module's folder.
        val strings = java.io.File("src/main/res/values/strings.xml").readText()
        assertTrue("""<string name="nav_playlists">Playlists</string>""" in strings)
    }

    @Test
    fun `every item the bar can hold has a name of its own, Queues, Favourites, Downloads and Books among them`() {
        assertEquals(
            listOf(R.string.nav_queues, R.string.nav_favourites, R.string.nav_downloads, R.string.nav_books),
            listOf(DockTab.QUEUES, DockTab.FAVOURITES, DockTab.DOWNLOADS, DockTab.BOOKS).map { it.label },
        )
        assertEquals(DockTab.entries.size, DockTab.entries.map { it.label }.distinct().size)
        val strings = java.io.File("src/main/res/values/strings_bar.xml").readText()
        listOf("Queues", "Favourites", "Downloads", "Books").forEach { assertTrue(it, ">$it</string>" in strings) }
    }

    // The main pages' header (user decision 2026-11-11, changed the same day): the KJB logo, then the page's title

    @Test
    fun `each dock destination's header is the KJB logo then its own name, the logo silent, the heading only the title`() {
        assertEquals(DOCK_TABS.map { it.label }, DOCK_TABS.map { headerPage(it) })
        val chrome = java.io.File("src/main/java/app/lyrify/ui/Chrome.kt").readText()
        val logo = chrome.substringAfter("private fun HeaderLogo(").substringBefore("\n}\n")
        // The launcher's black tile with the Note arm K, default cover A, decorative.
        assertTrue(logo, "R.drawable.kjb_default_cover" in logo && "contentDescription = null" in logo)
        val strings = java.io.File("src/main/res/values/strings.xml").readText()
        // No brand words in the header any more, and the visible app name stays KJB.
        assertFalse("header_brand" in strings)
        assertTrue("""<string name="app_name">KJB</string>""" in strings)
        assertTrue(HEADER_LOGO.value in 28f..32f)
    }

    @Test
    fun `only the bar's pages carry the logo, every inner page keeps Back and its own title`() {
        val ui = java.io.File("src/main/java/app/lyrify/ui").listFiles { f -> f.extension == "kt" }!!.associate { it.name to it.readText() }
        val uses = ui.mapValues { (_, text) -> Regex("MainTopBar\\(").findAll(text).count() }.filterValues { it > 0 } - "Chrome.kt"
        // KJB 3.1: Queues, Favourites, Downloads and Books are roots too when the user puts them on the bar; Insights in
        // 3.2 (changed on purpose, IN1).
        assertEquals(
            mapOf(
                "LibraryScreen.kt" to 2, "SearchScreen.kt" to 1, "ToolsScreen.kt" to 1, "QueueScreens.kt" to 1, "CollectionScreens.kt" to 1, "DownloadsScreen.kt" to 1, "BooksScreen.kt" to 1,
                "ListeningScreen.kt" to 1, "HuddleScreen.kt" to 1,
            ),
            uses,
        )
        // Each from its root: Library, Playlists, Search and Tools, then the new ones.
        listOf(
            "LibraryScreen.kt" to "DockTab.LIBRARY", "LibraryScreen.kt" to "DockTab.PLAYLISTS", "SearchScreen.kt" to "DockTab.SEARCH", "ToolsScreen.kt" to "DockTab.TOOLS",
            "QueueScreens.kt" to "DockTab.QUEUES", "DownloadsScreen.kt" to "DockTab.DOWNLOADS", "BooksScreen.kt" to "DockTab.BOOKS", "ListeningScreen.kt" to "DockTab.INSIGHTS",
            "HuddleScreen.kt" to "DockTab.HUDDLE",
        ).forEach { (file, tab) -> assertTrue("$file $tab", "MainTopBar($tab" in ui.getValue(file)) }
        // The inner pages' bars keep their Back.
        assertTrue(Regex("LyrifyTopBar\\(").findAll(ui.getValue("CollectionScreens.kt") + ui.getValue("SettingsScreen.kt") + ui.getValue("CoversTagsScreen.kt")).count() >= 4)
        assertTrue("navigation = { ChromeIconButton(R.drawable.ic_arrow_back" in ui.getValue("CoversTagsScreen.kt"))
    }

    // Huddle in every main page's header (user 2026-11-23, r4: "reachable everywhere"), HH1; at the end of the line as a
    // pill with its word (user 2026-11-24, item 68), HH2

    /** MainTopBar's body, which every bar root's header is (the test above) and no inner page's. */
    private fun mainHeader(): String = java.io.File("src/main/java/app/lyrify/ui/Chrome.kt").readText().substringAfter("fun MainTopBar(").substringBefore("\n}\n")

    @Test
    fun `every bar root's header ends with Insights then Huddle, after the page's own buttons, the title in what is left, each one's own root without it`() {
        val header = mainHeader()
        // One measured line, as the list header's: the title (logo and words), the page's own buttons, Insights, then Huddle
        // (user 2026-12-13: Insights in reach from anywhere, beside Huddle).
        assertTrue(header, "SubcomposeLayout(Modifier.heightIn(min = BAR_HEIGHT).padding(start = 20.dp, end = 12.dp))" in header)
        assertTrue(header, "subcompose(\"actions\") { Row(verticalAlignment = Alignment.CenterVertically, content = actions) }" in header)
        assertTrue(header, "val insights = if (tab == DockTab.INSIGHTS || giveWay == GiveWay.INSIGHTS) emptyList() else subcompose(\"insights\") {" in header)
        assertTrue(header, "val huddle = if (tab == DockTab.HUDDLE) emptyList() else subcompose(\"huddle\") {" in header)
        // The page's buttons, Insights, then Huddle at the very end; the title from the start in what they leave, shortened if it must.
        assertTrue(header, "val end = buttons + insights.sumOf { it.width + gap } + huddle.sumOf { it.width }" in header)
        assertTrue(header, "Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)" in header)
        assertTrue(header, "titlePart.map { it.measure(loose.copy(maxWidth = (constraints.maxWidth - end).coerceAtLeast(0))) }" in header)
        val placed = header.substringAfter("layout(constraints.maxWidth, height) {")
        listOf(
            "shownTitle.forEach { it.placeRelative(0, (height - it.height) / 2) }",
            "own.forEach { it.placeRelative(constraints.maxWidth - end, (height - it.height) / 2) }",
            "insights.forEach { it.placeRelative(constraints.maxWidth - end + buttons, (height - it.height) / 2) }",
            "huddle.forEach { it.placeRelative(constraints.maxWidth - it.width, (height - it.height) / 2) }",
        ).forEach { assertTrue(placed, it in placed) }
        // TalkBack: one heading, the title alone (the logo is silent), then the page's buttons, then Insights, then Huddle,
        // composed and placed in that order, mirrored right to left.
        assertTrue(header, "Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) { heading() })" in header)
        val order = listOf("subcompose(\"title\")", "subcompose(\"actions\")", "subcompose(\"insights\")", "subcompose(\"huddle\")").map { header.indexOf(it) }
        assertTrue(header, order.all { it >= 0 } && order == order.sorted())
        assertFalse(placed, ".place(" in placed)
        // Only there: an inner page's bar (Back and its own title, Settings and Insights' own pages among them) and the player
        // have none. Huddle's history pages (Page.HuddleCards and the others) are other pages, opened from Huddle's own.
        val ui = java.io.File("src/main/java/app/lyrify/ui").listFiles { f -> f.extension == "kt" }!!.associate { it.name to it.readText() }
        assertEquals(setOf("Chrome.kt"), ui.filterValues { Regex("(?<!fun )HuddleButton[ ({]").containsMatchIn(it) }.keys)
        assertEquals(setOf("Chrome.kt"), ui.filterValues { Regex("(?<!fun )InsightsButton[ ({]").containsMatchIn(it) }.keys)
        // Besides the headers, only What's new's Try it opens Huddle's page (a Camp starts there, fx9); Insights' page besides
        // the headers only from Most played's chart button (and Tools' row, by its Tool).
        assertEquals(setOf("Chrome.kt", "WhatsNew.kt"), ui.filterValues { Regex("nav\\.open\\(Page\\.Huddle\\b").containsMatchIn(it) }.keys)
        assertEquals(setOf("Chrome.kt", "CollectionScreens.kt"), ui.filterValues { Regex("nav\\.open\\(Page\\.Listening\\b").containsMatchIn(it) }.keys)
        assertFalse("MainTopBar(" in ui.getValue("PlayerScreen.kt") || "MainTopBar(" in ui.getValue("SettingsScreen.kt"))
    }

    @Test
    fun `the header gives way in order, Insights' word, then Huddle's word, then the Insights chip, and only then a letter of the title`() {
        // Measured from the app's fonts at the largest font (Android 14's 200%) on a 360 dp phone: 328 dp between the
        // header's paddings, Huddle's pill with its word 137 dp; a title is the logo, its gap and the words whole. A pill
        // with its glyph alone is the chip's 48 dp tap. Insights' pill with its word is not measured yet (no device): 152 dp
        // at 200% and 102 at 100%, Huddle's 97 at 100%, are estimates from Huddle's; the rule is what is pinned here.
        // Before Huddle, Insights keeps the top bar's 4 dp item gap, so its live ring never draws over it: the header gives
        // Insights' widths with that gap in them.
        val line = 328
        val glyph = 48
        val huddle = 137
        val insights = 152
        val gap = 4
        // On Insights' own root there is no Insights chip, and Huddle keeps its word exactly as before (HH2).
        fun onInsights(title: Int, buttons: Int = 0, width: Int = line) = headerGiveWay(width, title, buttons, 0, 0, huddle, glyph)
        assertEquals("Insights", GiveWay.NOTHING, onInsights(title = 176))
        assertEquals(GiveWay.NOTHING, onInsights(title = 191))
        assertEquals(GiveWay.HUDDLE_WORD, onInsights(title = 192))
        assertEquals(GiveWay.HUDDLE_WORD, onInsights(title = 161, buttons = 48))
        // On Huddle's own root, Insights alone: its word, then its glyph, then it leaves (still in Tools).
        fun onHuddle(title: Int, buttons: Int) = headerGiveWay(line, title, buttons, insights, glyph, 0, 0)
        assertEquals(GiveWay.NOTHING, onHuddle(title = 128, buttons = 48))
        assertEquals(GiveWay.INSIGHTS_WORD, onHuddle(title = 129, buttons = 48))
        assertEquals(GiveWay.INSIGHTS_WORD, onHuddle(title = 232, buttons = 48))
        assertEquals(GiveWay.INSIGHTS, onHuddle(title = 233, buttons = 48))
        // Both, at the phone's own size: Library keeps both words, Favourites' long title takes Insights' word first.
        assertEquals("Library", GiveWay.NOTHING, headerGiveWay(line, title = 122, buttons = 0, insights = 102 + gap, insightsGlyph = glyph + gap, huddle = 97, huddleGlyph = glyph))
        assertEquals("Favourites", GiveWay.INSIGHTS_WORD, headerGiveWay(line, title = 157, buttons = 0, insights = 102 + gap, insightsGlyph = glyph + gap, huddle = 97, huddleGlyph = glyph))
        // Both at 200%: Library is down to the two glyphs; Favourites with a button of its own loses the Insights chip, and
        // Huddle's glyph stays.
        fun both(title: Int, buttons: Int, width: Int = line) = headerGiveWay(width, title, buttons, insights + gap, glyph + gap, huddle, glyph)
        assertEquals("Library", GiveWay.HUDDLE_WORD, both(title = 161, buttons = 0))
        assertEquals("Favourites", GiveWay.HUDDLE_WORD, both(title = 220, buttons = 0))
        assertEquals("Favourites with a button", GiveWay.INSIGHTS, both(title = 220, buttons = 48))
        // At the edges: each step while all of it fits, not a dp more.
        assertEquals(GiveWay.NOTHING, both(title = 35, buttons = 0))
        assertEquals(GiveWay.INSIGHTS_WORD, both(title = 36, buttons = 0))
        assertEquals(GiveWay.INSIGHTS_WORD, both(title = 139, buttons = 0))
        assertEquals(GiveWay.HUDDLE_WORD, both(title = 140, buttons = 0))
        assertEquals(GiveWay.HUDDLE_WORD, both(title = 228, buttons = 0))
        assertEquals(GiveWay.INSIGHTS, both(title = 229, buttons = 0))
        // The same font and title on a 412 dp phone keep Huddle's word: measured width decides, never the font scale.
        assertEquals("Library, 412 dp", GiveWay.INSIGHTS_WORD, both(title = 161, buttons = 0, width = 380))
        assertEquals("Library with Search off the bar, 412 dp", GiveWay.HUDDLE_WORD, both(title = 161, buttons = 48, width = 380))
        // Four steps, none of which takes Huddle's glyph.
        assertEquals(listOf("NOTHING", "INSIGHTS_WORD", "HUDDLE_WORD", "INSIGHTS"), GiveWay.entries.map { it.name })
        // The header asks with the title whole (its widest), the page's buttons as measured and each pill with its word and
        // without, then draws the one form that fits. The pills are measured from copies never shown, each Huddle copy inside
        // its own LocalLayerHeaded false, so its bars and ring loop no clocks while a friend plays (Grok, hh2): only the
        // Huddle on screen moves. Each copy is its own slot read with single(), so a second root fails loudly, never a
        // wrong width; Insights' take in the gap before Huddle, none on Huddle's own root where Insights is last.
        val header = mainHeader()
        assertTrue(header, "val gap = if (tab == DockTab.HUDDLE) 0 else 4.dp.roundToPx()" in header)
        listOf(
            "val insightsWide = if (tab == DockTab.INSIGHTS) 0 else subcompose(\"insights wide\") { InsightsButton(word = true) {} }.single().measure(loose).width + gap",
            "val insightsNarrow = if (tab == DockTab.INSIGHTS) 0 else subcompose(\"insights narrow\") { InsightsButton(word = false) {} }.single().measure(loose).width + gap",
            "val huddleWide = if (tab == DockTab.HUDDLE) 0 else subcompose(\"huddle wide\") { CompositionLocalProvider(LocalLayerHeaded provides false) { HuddleButton(word = true) {} } }.single().measure(loose).width",
            "val huddleNarrow = if (tab == DockTab.HUDDLE) 0 else subcompose(\"huddle narrow\") { CompositionLocalProvider(LocalLayerHeaded provides false) { HuddleButton(word = false) {} } }.single().measure(loose).width",
        ).forEach { assertTrue(header, it in header) }
        // Every Huddle copy is inside that provider: a copy moved out of it fails here.
        val copies = Regex("HuddleButton\\(word = (true|false)\\) \\{\\}").findAll(header).toList()
        assertEquals(2, copies.size)
        copies.forEach { copy -> assertTrue(header, header.substring(0, copy.range.first).endsWith("{ CompositionLocalProvider(LocalLayerHeaded provides false) { ")) }
        assertEquals(2, Regex("InsightsButton\\(word = (true|false)\\) \\{\\}").findAll(header).count())
        assertTrue(header, "val giveWay = headerGiveWay(constraints.maxWidth, titlePart.sumOf { it.maxIntrinsicWidth(constraints.maxHeight) }, buttons, insightsWide, insightsNarrow, huddleWide, huddleNarrow)" in header)
        assertTrue(header, header.indexOf("headerGiveWay(") < header.indexOf("subcompose(\"insights\") {"))
        assertTrue(header, "InsightsButton(giveWay == GiveWay.NOTHING) { nav.open(Page.Listening, keepOrigin = true) }" in header)
        assertTrue(header, "HuddleButton(giveWay < GiveWay.HUDDLE_WORD) { nav.open(Page.Huddle(), keepOrigin = true) }" in header)
        assertEquals(1, Regex("InsightsButton\\(giveWay").findAll(header).count())
        assertEquals(1, Regex("HuddleButton\\(giveWay").findAll(header).count())
        val ui = java.io.File("src/main/java/app/lyrify/ui").listFiles { f -> f.extension == "kt" }!!.associate { it.name to it.readText() }
        assertEquals(emptySet<String>(), ui.filterValues { "huddleWord" in it }.keys)
        assertTrue("internal fun huddleMoves(): Boolean = !LocalReducedMotion.current && LocalLayerHeaded.current" in java.io.File("src/main/java/app/lyrify/ui/HuddleParts.kt").readText())
        assertFalse(header, "fontScale" in header)
        // The glyph alone keeps the chip's tap of at least 48 dp.
        val chip = java.io.File("src/main/java/app/lyrify/ui/Controls.kt").readText().substringAfter("fun LyrifyChip(").substringBefore("\n}\n")
        assertTrue(chip, ".minimumInteractiveComponentSize()" in chip)
    }

    @Test
    fun `the title is never cut while the Insights chip is shown, and nothing gives way that the line has room for`() {
        listOf(328, 358, 380).forEach { line ->
            listOf(0, 48, 96).forEach { buttons ->
                // Insights' widths with the 4 dp gap before Huddle, both sizes; then Huddle's root (Insights last, no gap) and
                // Insights' root (no Insights).
                listOf(listOf(106, 52, 97, 48), listOf(156, 52, 137, 48), listOf(152, 48, 0, 0), listOf(0, 0, 137, 48)).forEach { (insights, insightsGlyph, huddle, huddleGlyph) ->
                    var before = GiveWay.NOTHING
                    (0..400).forEach { title ->
                        val at = "line $line, buttons $buttons, pills $insights/$huddle, title $title"
                        val giveWay = headerGiveWay(line, title, buttons, insights, insightsGlyph, huddle, huddleGlyph)
                        // A longer title never brings back what a shorter one gave up.
                        assertTrue(at, giveWay >= before)
                        before = giveWay
                        val insightsShown = when (giveWay) {
                            GiveWay.NOTHING -> insights
                            GiveWay.INSIGHTS -> 0
                            else -> insightsGlyph
                        }
                        val huddleShown = if (giveWay < GiveWay.HUDDLE_WORD) huddle else huddleGlyph
                        if (giveWay < GiveWay.INSIGHTS) assertTrue(at, title + buttons + insightsShown + huddleShown <= line)
                        // Each step only once the form before it does not fit.
                        when (giveWay) {
                            GiveWay.NOTHING -> Unit
                            GiveWay.INSIGHTS_WORD -> assertTrue(at, title + buttons + insights + huddle > line)
                            GiveWay.HUDDLE_WORD -> assertTrue(at, title + buttons + insightsGlyph + huddle > line)
                            GiveWay.INSIGHTS -> assertTrue(at, title + buttons + insightsGlyph + huddleGlyph > line)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `the header's Huddle opens the page Tools' Huddle row opens, from every bar root, so it asks for a name there first`() {
        // Back from it comes back to the header's page (NavTest); Tools' row keeps going back to Tools.
        assertTrue(mainHeader(), "HuddleButton(giveWay < GiveWay.HUDDLE_WORD) { nav.open(Page.Huddle(), keepOrigin = true) }" in mainHeader())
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

    @Test
    fun `the header's Insights opens Insights' page from every bar root but its own, and Back comes back to that root`() {
        assertTrue(mainHeader(), "InsightsButton(giveWay == GiveWay.NOTHING) { nav.open(Page.Listening, keepOrigin = true) }" in mainHeader())
        // When the header has no room for it, it is still Tools' row.
        assertEquals(Page.Listening, Tool.INSIGHTS.page)
        val bar = listOf(DockTab.LIBRARY, DockTab.INSIGHTS, DockTab.HUDDLE, DockTab.TOOLS)
        val noPlaylists = listOf(DockTab.LIBRARY, DockTab.SEARCH, DockTab.HUDDLE, DockTab.TOOLS)
        // Every root but Insights' own on each of the three bars, and the tab Insights' page opens on: inside the root, but
        // from Search on Playlists while it is on the bar (Insights' place, as Most played's).
        val table = listOf(DOCK_TABS, bar, noPlaylists).flatMap { docked ->
            (DockTab.entries - DockTab.INSIGHTS - DockTab.SEARCH).map { Triple(it, docked, it) }
        } + listOf(
            Triple(DockTab.SEARCH, DOCK_TABS, DockTab.PLAYLISTS),
            Triple(DockTab.SEARCH, bar, DockTab.SEARCH),
            Triple(DockTab.SEARCH, noPlaylists, DockTab.SEARCH),
        )
        assertEquals((DockTab.entries.size - 1) * 3, table.size)
        table.forEach { (root, docked, opensOn) ->
            // With a page left open on Library, so Back must give the root back as it was, not only its tab.
            val here = NavState.start(DockTab.LIBRARY).open(Page.Settings(), docked = docked).select(root)
            val opened = here.open(Page.Listening, docked = docked, keepOrigin = true)
            assertEquals("$root $docked", opensOn, opened.tab)
            assertEquals("$root $docked", Page.Listening, opened.pages.last())
            assertEquals("$root $docked", here, opened.back())
            // Kept across a turn of the phone and process death.
            assertEquals("$root $docked", here, NavState.decode(opened.encode())!!.back())
        }
    }

    /** The headers' Huddle's body (HuddleParts.kt): its whole look, in one place so another can take its place. */
    private fun huddleButton(): String = java.io.File("src/main/java/app/lyrify/ui/HuddleParts.kt").readText().substringAfter("internal fun HuddleButton(").substringBefore("\n}\n")

    @Test
    fun `the header's Huddle is the sort chip's tonal pill with the Huddle glyph and its word, live with the bars and a ring round the pill`() {
        val button = huddleButton()
        val parts = java.io.File("src/main/java/app/lyrify/ui/HuddleParts.kt").readText()
        val chrome = java.io.File("src/main/java/app/lyrify/ui/Chrome.kt").readText()
        val chip = java.io.File("src/main/java/app/lyrify/ui/Controls.kt").readText().substringAfter("fun LyrifyChip(").substringBefore("\n}\n")
        val sort = java.io.File("src/main/java/app/lyrify/ui/LibraryParts.kt").readText().substringAfter("private fun SortChip(").substringBefore("\n}\n")
        // The user's pick (2026-11-24): a tonal pill like Library's "Title" sort chip, the same LyrifyChip at rest, the glyph
        // (idea B: two friends round a note) where its icon goes, padded as one, the sort icon's ink, and the word Huddle
        // unless the line is too narrow; the glass circle's own form went with it.
        assertTrue(parts, "internal fun HuddleButton(word: Boolean, onClick: () -> Unit)" in parts)
        assertTrue(sort, "LyrifyChip(selected = false, onClick = onClick, role = Role.Button, icon = R.drawable.ic_sort, iconTint = MaterialTheme.colorScheme.onSurfaceVariant" in sort)
        listOf("LyrifyChip(", "selected = false,", "onClick = onClick,", "role = Role.Button,", "leading = {", "val ink = colors.onSurfaceVariant").forEach { assertTrue(button, it in button) }
        assertTrue(button, "if (word) Text(stringResource(R.string.huddle_title), maxLines = 1, modifier = Modifier.clearAndSetSemantics {})" in button)
        assertTrue(chip, "start = if (icon != null || leading != null) 11.dp else 14.dp" in chip && "leading?.invoke()" in chip)
        assertTrue(button, "ImageVector.vectorResource(R.drawable.ic_huddle)" in button && "ChromeIconButton(" !in button)
        // The glass circle's drawing form stays for Insights' Play your story (in2u), not for Huddle.
        assertEquals(2, Regex("fun ChromeIconButton\\(").findAll(chrome).count())
        val story = java.io.File("src/main/java/app/lyrify/ui/ListeningScreen.kt").readText().substringAfter("private fun StoryButton(").substringBefore("\n}\n")
        assertTrue(story, "ChromeIconButton(stringResource(R.string.insights_story_play_yours), onClick) {" in story)
        val glyph = java.io.File("src/main/res/drawable/ic_huddle.xml").readText()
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
        assertTrue(button, "AnimatedVisibility(!live.joined" in button && "R.drawable.ic_add" in button && "chrome.action" in button)
        // The count is cut out of the pill as the plus is (Grok, hh2); the bar's and Tools' counts keep the glass round them.
        val badge = chrome.substringAfter("fun CountBadge(").substringBefore("\n}\n")
        assertTrue(badge, badge.startsWith("count: Int, modifier: Modifier = Modifier, ring: Color = MaterialTheme.colorScheme.surfaceContainer)") && ".background(ring, CircleShape)" in badge)
        assertFalse(parts, "CubicBezierEasing(" in parts)
        assertTrue("internal fun Equaliser(color: Color, modifier: Modifier = Modifier, count: Int = EQ_MS.size, gap: Color? = null)" in parts)
        // One state for the bar's dot and every header: the shell's, never a second clock that could disagree with the bar.
        assertTrue(button, "val live = LocalDockBar.current.huddleLive?.value ?: HuddleLive()" in button)
        val ui = java.io.File("src/main/java/app/lyrify/ui").listFiles { f -> f.extension == "kt" }!!.map { it.readText() }
        assertEquals(1, ui.sumOf { text -> Regex("(?<!fun )rememberHuddleLive\\(\\)").findAll(text).count() })
        val shell = java.io.File("src/main/java/app/lyrify/ui/AppShell.kt").readText()
        assertTrue("LocalDockBar provides DockBar(items, dot, offers, huddleLive)" in shell && "live = huddleLive.value.playing.isNotEmpty()" in shell)
        assertNull(DockBar().huddleLive)
    }

    @Test
    fun `the header's Insights is Huddle's tonal pill with Insights' bar chart and its word, named Insights for TalkBack`() {
        val parts = java.io.File("src/main/java/app/lyrify/ui/HuddleParts.kt").readText()
        val button = parts.substringAfter("internal fun InsightsButton(").substringBefore("\n}\n")
        // Beside HuddleButton, sharing its glyph size: the same LyrifyChip at rest, the glyph where Huddle's goes, the sort
        // icon's ink, the bar chart Tools' Insights row shows, and the bar's word for it.
        assertTrue(parts, "internal fun InsightsButton(word: Boolean, onClick: () -> Unit)" in parts)
        listOf("LyrifyChip(", "selected = false,", "onClick = onClick,", "role = Role.Button,").forEach { assertTrue(button, it in button) }
        assertTrue(button, "leading = { Icon(painterResource(R.drawable.ic_bar_chart), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(GLYPH)) }," in button)
        assertEquals(R.drawable.ic_bar_chart, Tool.INSIGHTS.icon)
        // One Button named Insights; its word is shown, not read a second time.
        assertTrue(button, "val name = stringResource(R.string.nav_insights)" in button)
        assertTrue(button, "modifier = Modifier.semantics { contentDescription = name }," in button)
        assertTrue(button, "if (word) Text(name, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})" in button)
        assertTrue(""">Insights</string>""" in java.io.File("src/main/res/values/strings_bar.xml").readText())
    }

    @Test
    fun `TalkBack hears Huddle, then not joined yet, who is playing now or how many, once, with or without the word`() {
        assertEquals("Huddle, Wren is playing now", dockItemName("Huddle", null, "Wren is playing now"))
        val strings = java.io.File("src/main/res/values/strings_huddle.xml").readText()
        listOf(
            """<string name="huddle_title">Huddle</string>""",
            """<string name="huddle_header_not_joined">not joined yet</string>""",
            """<string name="huddle_header_playing">%1${'$'}s is playing now</string>""",
            """<item quantity="other">%d friends playing now</item>""",
        ).forEach { assertTrue(it, it in strings) }
        val button = huddleButton()
        assertTrue(button, "if (!live.joined) stringResource(R.string.huddle_header_not_joined) else null" in button)
        assertTrue(button, "1 -> stringResource(R.string.huddle_header_playing, live.playing.single())" in button)
        assertTrue(button, "else -> pluralStringResource(R.plurals.huddle_header_playing_count, live.playing.size, live.playing.size)" in button)
        // The pill is one Button named so; its word is shown, not read a second time.
        assertTrue(button, "modifier = Modifier.semantics { contentDescription = name }," in button)
        assertTrue(button, "modifier = Modifier.clearAndSetSemantics {})" in button)
    }

    @Test
    fun `every device test that draws a bar root's page gives it the navigator its header's Huddle opens with`() {
        // AppShell provides it to every real page; a device test drawing a root without it would crash in its header.
        val roots = Regex("""\b(LibraryPage|PlaylistsPage|SearchPage|BooksPage|ToolsScreen)\(|\b(QueuePage|CollectionPage|ListeningPage)\([^\n]*root = true|\b(DownloadsPage|HuddlePage)\(onBack = null""")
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

    @Test
    fun `a new tab slides in from the side of the tab tapped`() {
        assertEquals(1, tabSlide(DockTab.LIBRARY, DockTab.SEARCH))
        assertEquals(-1, tabSlide(DockTab.TOOLS, DockTab.LIBRARY))
        assertEquals(0, tabSlide(DockTab.SEARCH, DockTab.SEARCH))
        // Playlists sits between Library and Search.
        assertEquals(1, tabSlide(DockTab.LIBRARY, DockTab.PLAYLISTS))
        assertEquals(-1, tabSlide(DockTab.SEARCH, DockTab.PLAYLISTS))
        assertEquals(1, tabSlide(DockTab.PLAYLISTS, DockTab.TOOLS))
    }

    @Test
    fun `on the user's own bar a new tab slides in from its side there, and one off the bar from the end`() {
        val bar = listOf(DockTab.FAVOURITES, DockTab.LIBRARY, DockTab.TOOLS)
        assertEquals(-1, tabSlide(DockTab.LIBRARY, DockTab.FAVOURITES, bar))
        assertEquals(1, tabSlide(DockTab.FAVOURITES, DockTab.TOOLS, bar))
        // Search, off this bar (Library's top bar opens it): from the end, and back from it from the start.
        assertEquals(1, tabSlide(DockTab.TOOLS, DockTab.SEARCH, bar))
        assertEquals(-1, tabSlide(DockTab.SEARCH, DockTab.TOOLS, bar))
    }

    // Dialogs

    @Test
    fun `a dialog's buttons read Cancel first, then the confirm, stacked or side by side`() {
        assertEquals(listOf(DialogButton.DISMISS, DialogButton.CONFIRM), DIALOG_BUTTONS)
    }

    // Foundations

    @Test
    fun `contrast is the WCAG ratio`() {
        assertEquals(21f, contrast(Color.Black, Color.White), 0.01f)
        assertEquals(21f, contrast(Color.White, Color.Black), 0.01f)
        assertEquals(1f, contrast(Color.White, Color.White), 0.001f)
    }

    @Test
    fun `glass keeps text at 4_5 to 1 and the coral at 3 to 1 over the brightest or the darkest content, light and dark`() {
        listOf(Triple(LightColors, LightBrandColors, false), Triple(DarkColors, DarkBrandColors, true)).forEach { (scheme, brand, dark) ->
            val chrome = chromeColors(scheme, brand, dark)
            // The worst content for the glass: white under dark glass, black under light glass.
            val worst = if (dark) Color.White else Color.Black
            listOf(chrome.glass, chrome.glassSolid).forEach { glass ->
                val tint = glass.compositeOver(worst)
                val name = "dark $dark, glass ${glass.alpha}"
                assertTrue("$name: muted text ${contrast(scheme.onSurfaceVariant, tint)}", contrast(scheme.onSurfaceVariant, tint) >= 4.5f)
                assertTrue("$name: text ${contrast(scheme.onSurface, tint)}", contrast(scheme.onSurface, tint) >= 4.5f)
                assertTrue("$name: coral ${contrast(brand.highlight, tint)}", contrast(brand.highlight, tint) >= 3f)
            }
            assertTrue(chrome.glass.alpha >= 0.72f)
        }
    }

    @Test
    fun `glass is no more opaque than it needs to be`() {
        assertEquals(0.72f, glassAlpha(Color.White, text = Color.Black, mark = Color.Black, behind = Color.Black), 0.001f)
        assertEquals(1f, glassAlpha(Color.Gray, text = Color.Gray, mark = Color.Gray, behind = Color.White), 0.001f)
    }

    @Test
    fun `glass blurs on Android 12 and later, not in Battery Saver or with raised contrast`() {
        assertTrue(glassBlurs(Build.VERSION_CODES.S, powerSave = false, contrast = 0f))
        assertFalse(glassBlurs(Build.VERSION_CODES.R, powerSave = false, contrast = 0f))
        assertFalse(glassBlurs(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, powerSave = true, contrast = 0f))
        assertFalse(glassBlurs(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, powerSave = false, contrast = 0.5f))
    }

    @Test
    fun `with reduced motion every motion snaps and nothing squashes`() {
        assertTrue(motion(Motion.indicator, reduced = true) is SnapSpec)
        assertTrue(motion(tween<Float>(180), reduced = true) is SnapSpec)
        assertSame(Motion.indicator, motion(Motion.indicator, reduced = false))
        assertEquals(1f, pressScale(0.92f, reduced = true))
        assertEquals(0.92f, pressScale(0.92f, reduced = false))
    }

    /** A phone whose accessibility timeout is [answer], given a message's own time and whether it has controls; it always has text. */
    private fun phone(answer: (own: Long, controls: Boolean) -> Long) = object : AccessibilityManager {
        override fun calculateRecommendedTimeoutMillis(originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean): Long {
            assertTrue(containsText)
            return answer(originalTimeoutMillis, containsControls)
        }
    }
}
