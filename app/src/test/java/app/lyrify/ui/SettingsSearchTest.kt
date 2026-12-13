package app.lyrify.ui

import app.lyrify.R
import app.lyrify.settings.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Settings' search box (item 90): what it finds and in which order, and that its index is the rows Settings draws. */
class SettingsSearchTest {
    private fun text(item: SettingItem, title: String, line: String? = null, section: String = "Playback") = SettingText(item, title, line, section)

    private val rows = listOf(
        text(SettingItem.REMEMBER, "Remember my place", "Songs pick up where you left them"),
        text(SettingItem.HEADSET, "Headset buttons", "Play, skip, back"),
        text(SettingItem.CLIPS, "Skip short clips", "Under 30 seconds"),
        text(SettingItem.SKIPS, "Skip amounts", "The jump buttons beside Previous and Next"),
        text(SettingItem.CROSSFADE, "Crossfade", "Fades one song into the next"),
        text(SettingItem.THEME, "Theme", "Light or dark", section = "Display"),
        text(SettingItem.PURE_BLACK, "Pure black", "Black pages when dark", section = "Display"),
    )

    @Test
    fun `a title starting with the words comes first, then one holding them, then a line, then the section, each in Settings' order`() {
        assertEquals(listOf(SettingItem.CLIPS, SettingItem.SKIPS, SettingItem.HEADSET), findSettings("skip", rows))
        assertEquals(listOf(SettingItem.CROSSFADE), findSettings("fade", rows))
        assertEquals(listOf(SettingItem.THEME, SettingItem.PURE_BLACK), findSettings("dark", rows))
        assertEquals(listOf(SettingItem.PURE_BLACK, SettingItem.HEADSET), findSettings("ack", rows))
        assertEquals(listOf(SettingItem.THEME, SettingItem.PURE_BLACK), findSettings("display", rows))
        assertEquals(listOf(SettingItem.CLIPS), findSettings("skip short", rows))
    }

    @Test
    fun `case, accents and extra spaces don't matter, and nothing typed finds nothing`() {
        assertEquals(listOf(SettingItem.THEME), findSettings("  THÉME ", rows))
        assertEquals(emptyList<SettingItem>(), findSettings("", rows))
        assertEquals(emptyList<SettingItem>(), findSettings("   ", rows))
        assertEquals(emptyList<SettingItem>(), findSettings("zebra", rows))
    }

    @Test
    fun `the items are Settings' rows in the order Settings draws them, each drawn once, and every row is one`() {
        val files = listOf("SettingsScreen.kt", "SuggestionScreens.kt", "DownloadsScreen.kt").map { File("src/main/java/app/lyrify/ui/$it").readText() }
        val screen = files[0]
        // The sections' rows in Settings' order: Suggestions and Downloads are drawn by their own files at their places.
        val drawn = screen.substring(screen.indexOf("section(SettingsSection.PLAYBACK"), screen.indexOf("val close = { sheet = null }"))
            .replace("suggestionSettings(sections, onOpen)", files[1].substring(files[1].indexOf("private fun SuggestionSettingsRows("), files[1].indexOf("fun NeverSuggestPage(")))
            .replace("downloadsSettings(sections, onOpen)", files[2].substring(files[2].indexOf("private fun DownloadsSettings("), files[2].indexOf("/** A Settings row that opens a sheet")))
        // A row drawn by hand names its item for its icon, title and mark in a row: one row each.
        val used = Regex("""SettingItem\.([A-Z_]+)""").findAll(drawn).map { it.groupValues[1] }.toList().fold(emptyList<String>()) { rows, name -> if (rows.lastOrNull() == name) rows else rows + name }
        assertEquals(SettingItem.entries.filter { it.page == null }.map { it.name }, used)
        // No row in Settings names its title or icon on its own.
        assertTrue(Regex("""(ValueRow|SwitchRow|ActionRow|GrantRow|SettingValueRow|SettingSwitchRow)\(\s*R\.""").findAll(drawn).none())
        // Each item belongs to its section's rows, and Advanced's to none.
        SettingItem.entries.filter { it.page == null }.forEach { item ->
            val section = item.section
            val start = if (section == null) drawn.indexOf("item(key = \"advanced\"") else drawn.indexOf(if (section == SettingsSection.SUGGESTIONS) "private fun SuggestionSettingsRows(" else if (section == SettingsSection.DOWNLOADS) "private fun DownloadsSettings(" else "section(SettingsSection.${section.name}")
            assertTrue(item.name, start >= 0 && drawn.indexOf("SettingItem.${item.name}", start) >= 0)
        }
    }

    @Test
    fun `the rows on Settings' own pages are found too, and open their page at the row, lit up`() {
        assertEquals(
            listOf(Page.BottomBar(SettingItem.BAR_HIDE), Page.WidgetSettings(SettingItem.WIDGET_TRANSPARENCY), Page.WidgetSettings(SettingItem.WIDGET_COVER)),
            SettingItem.entries.mapNotNull { item -> item.page?.invoke(item) },
        )
        val bar = File("src/main/java/app/lyrify/ui/BottomBarScreen.kt").readText()
        val widget = File("src/main/java/app/lyrify/ui/WidgetSettingsScreen.kt").readText()
        assertTrue(bar.contains("SettingItem.BAR_HIDE"))
        assertTrue(widget.contains("SettingItem.WIDGET_COVER"))
        assertTrue(widget.contains(".foundMark(SettingItem.WIDGET_TRANSPARENCY)"))
        // Each page lights up the row it was opened at, after bringing its item into view.
        listOf(bar, widget).forEach { page ->
            assertTrue(page.contains("CompositionLocalProvider(LocalFoundSetting provides"))
            assertTrue(page.contains("list.scrollToItem("))
        }
        assertTrue(File("src/main/java/app/lyrify/ui/SettingsScreen.kt").readText().contains("item.page?.let { return onOpen(it(item)) }"))
    }

    @Test
    fun `a row whose line follows its switch is found by its title, never by a line it isn't showing`() {
        assertNull(SettingItem.LOCK.words)
        assertNull(SettingItem.HUDDLE_WIFI.words)
    }

    @Test
    fun `Huddle's Song requests from friends and Pause sound analysis are rows search finds, by their titles, as their lines change`() {
        assertEquals(SettingsSection.HUDDLE, SettingItem.HUDDLE_ASK.section)
        assertEquals(R.string.set_huddle_ask, SettingItem.HUDDLE_ASK.title)
        // Changed on purpose (fx13): a choice of two, found by its sheet's line too, as Remember my place is.
        assertEquals(R.string.set_huddle_ask_sheet, SettingItem.HUDDLE_ASK.words)
        assertEquals(SettingsSection.SUGGESTIONS, SettingItem.SOUND_PAUSE.section)
        assertEquals(R.string.set_sound_pause, SettingItem.SOUND_PAUSE.title)
        assertNull(SettingItem.SOUND_PAUSE.words)
        val rows = listOf(text(SettingItem.SOUND_PAUSE, "Pause sound analysis", section = "Suggestions"), text(SettingItem.HUDDLE_ASK, "Song requests from friends", section = "Huddle"))
        assertEquals(listOf(SettingItem.SOUND_PAUSE), findSettings("sound", rows))
        assertEquals(listOf(SettingItem.HUDDLE_ASK), findSettings("requests", rows))
    }

    @Test
    fun `Songs friends send me is a choice of three that search finds by its title and its sheet's line`() {
        assertEquals(SettingsSection.HUDDLE, SettingItem.HUDDLE_RECEIVED.section)
        assertEquals(R.string.set_huddle_received, SettingItem.HUDDLE_RECEIVED.title)
        assertEquals(R.string.set_huddle_received_sheet, SettingItem.HUDDLE_RECEIVED.words)
        val rows = listOf(text(SettingItem.HUDDLE_RECEIVED, "Songs friends send me", "When a friend sends you a song", section = "Huddle"), text(SettingItem.HUDDLE_WIFI, "Wi-Fi only", section = "Huddle"))
        assertEquals(listOf(SettingItem.HUDDLE_RECEIVED), findSettings("friends send", rows))
        assertEquals(listOf(SettingItem.HUDDLE_RECEIVED), findSettings("when a friend", rows))
    }

    @Test
    fun `the Weekly mix's rows are found by their titles and lines, its day by its title, and its day and note only while the mix is on`() {
        val weekly = listOf(SettingItem.WEEKLY_MIX, SettingItem.WEEKLY_DAY, SettingItem.WEEKLY_NOTIFY)
        weekly.forEach { assertEquals(it.name, SettingsSection.SUGGESTIONS, it.section) }
        assertEquals(listOf(R.string.set_weekly, R.string.set_weekly_day, R.string.set_weekly_notify), weekly.map { it.title })
        assertEquals(listOf(R.string.set_weekly_detail, null, R.string.set_weekly_notify_detail), weekly.map { it.words })
        val rows = listOf(
            text(SettingItem.WEEKLY_MIX, "Weekly mix", "A new mix of 30 songs each week", section = "Suggestions"),
            text(SettingItem.WEEKLY_DAY, "Mix day", section = "Suggestions"),
            text(SettingItem.WEEKLY_NOTIFY, "Tell me when it's ready", "One quiet notification on the mix day", section = "Suggestions"),
        )
        assertEquals(weekly, findSettings("mix", rows))
        assertEquals(listOf(SettingItem.WEEKLY_NOTIFY), findSettings("notification", rows))
        // Mix day and Tell me when it's ready are drawn only while the Weekly mix is on, so search lists them only then.
        assertTrue(File("src/main/java/app/lyrify/ui/SettingsScreen.kt").readText().contains("SettingItem.WEEKLY_DAY, SettingItem.WEEKLY_NOTIFY -> settings.suggestions.weeklyMix"))
    }
}
