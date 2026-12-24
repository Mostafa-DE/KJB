package app.lyrify.ui

import app.lyrify.R
import app.lyrify.audio.EqSound
import app.lyrify.player.offloadWanted
import app.lyrify.settings.AdvancedSettings
import app.lyrify.settings.AudioSettings
import app.lyrify.settings.Levelling
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import org.jetbrains.compose.resources.StringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Settings' sections on the screen: one each, in their order, and the one link into a section. */
class SettingsSectionsTest {
    private val screen = File("src/main/java/app/lyrify/ui/SettingsScreen.kt").readText()

    @Test
    fun `Settings shows every section once, in their order, so a link starts at its place in the list`() {
        val shown = Regex("""\bsection\(SettingsSection\.(\w+)|(downloads|suggestion)Settings\(""").findAll(screen)
            .map { it.groupValues[1].ifEmpty { if (it.groupValues[2] == "downloads") SettingsSection.DOWNLOADS.name else SettingsSection.SUGGESTIONS.name } }.toList()
        assertEquals(SettingsSection.entries.map { it.name }, shown)
    }

    @Test
    fun `Can't read your songs opens Settings at Lyrics, where All files access is, closed at first`() {
        val library = File("src/main/java/app/lyrify/ui/AndroidChrome.kt").readText()
        assertTrue(library.contains("nav.open(Page.Settings(SettingsSection.LYRICS))"))
        val lyrics = screen.substring(screen.indexOf("section(SettingsSection.LYRICS"), screen.indexOf("section(SettingsSection.AI"))
        // The row is drawn from its item (SettingsSearch.kt), whose title is All files access.
        assertTrue(lyrics.contains("SettingItem.FILES"))
        assertEquals(sharedResources<StringResource>("getAllStringResources")["setup_files_title"], SettingItem.FILES.title)
        assertEquals("Turn on All files access in Settings.", strings("strings_library.xml").getValue("lib_unreadable"))
    }

    @Test
    fun `Settings asked for again at its section while on top opens that section again and goes to it`() {
        assertTrue(screen.contains("val opened = LocalNavigator.current.opened"))
        val again = screen.substring(screen.indexOf("val opened = LocalNavigator.current.opened"))
        assertTrue(again.contains("if (section != null && opened.page == Page.Settings(section))"))
        assertTrue(again.contains("shownHere = shownHere + (section to true)"))
        assertTrue(again.contains("list.scrollToItem(section.ordinal)"))
    }

    @Test
    fun `closing Downloads leaves a yt-dlp update running, and one at a time`() {
        val downloads = File("src/main/java/app/lyrify/ui/DownloadsScreen.kt").readText()
        val item = downloads.substring(downloads.indexOf("internal fun LazyListScope.downloadsSettings("), downloads.indexOf("private enum class DownloadsSheet"))
        val rows = downloads.substring(downloads.indexOf("private fun DownloadsSettings("), downloads.indexOf("/** A Settings row that opens a sheet"))
        assertTrue(item.contains("rememberCoroutineScope()") && item.contains("var updating by remember"))
        assertFalse(rows.contains("rememberCoroutineScope()") || rows.contains("var updating by remember"))
    }

    @Test
    fun `a section's title tells TalkBack whether it is expanded or collapsed`() {
        val words = strings("strings_settings.xml")
        assertEquals(listOf("Expanded", "Collapsed", "Expand", "Collapse"), listOf("set_section_expanded", "set_section_collapsed", "set_section_expand", "set_section_collapse").map { words[it] })
    }

    /** Council u7 (2026-12-02): Advanced spoke as an on and off toggle while each section says Expanded or Collapsed. */
    @Test
    fun `Advanced tells TalkBack whether it is expanded or collapsed, as a section's title does`() {
        val advanced = screen.substring(screen.indexOf("item(key = \"advanced\""), screen.indexOf("if (advanced) CompositionLocalProvider"))
        assertFalse(advanced.contains("toggleable("))
        listOf("R.string.set_section_expanded", "R.string.set_section_collapse", "stateDescription = ", "collapse(", "expand(").forEach { assertTrue(it, advanced.contains(it)) }
    }

    /** Sense audit M-5: levellingGain is 1 while levelling is Off, before the boost is added (LevellingTags.kt). */
    @Test
    fun `Wren sees Levelling boost in Advanced, and finds it in search, only while Volume levelling is on`() {
        val advanced = screen.substringAfter("if (advanced) CompositionLocalProvider").substringBefore("SettingsSheet.BOOST }")
        assertTrue(advanced.contains("if (settings.audio.levelling != Levelling.OFF) ValueRow(SettingItem.BOOST"))
        assertTrue(screen.contains("SettingItem.BOOST -> settings.audio.levelling != Levelling.OFF"))
    }

    /** Sense audit M-6: the switch is read only when a song may crossfade (CrossfadeEngine.mayCrossfade). */
    @Test
    fun `Auk sees Keep albums gapless in Advanced, and finds it in search, only while Crossfade is on`() {
        val advanced = screen.substringAfter("if (advanced) CompositionLocalProvider").substringBefore("keepAlbumsGapless = on")
        assertTrue(advanced.contains("if (settings.audio.crossfadeSeconds > 0) SwitchRow(SettingItem.ALBUMS_GAPLESS"))
        assertTrue(screen.contains("SettingItem.ALBUMS_GAPLESS -> settings.audio.crossfadeSeconds > 0"))
    }

    /** Sense audit M-12: offload never runs while a stage processes the sound or a Camp is live (offloadWanted). */
    @Test
    fun `Wren's Audio offload is greyed out with its reason while Volume levelling, the equalizer or a live Camp keeps it off`() {
        // A reason shows exactly when the engine would keep offload off with the switch on.
        for (levelling in Levelling.entries) for (eqOn in listOf(false, true)) for (camp in listOf(false, true)) {
            val settings = Settings(audio = AudioSettings(levelling = levelling), advanced = AdvancedSettings(audioOffload = true))
            val eq = EqSound(enabled = eqOn)
            assertEquals("$levelling $eqOn $camp", offloadWanted(settings, eq, camp), offloadOff(settings, eq, camp) == null)
        }
        // The first that applies, levelling (on by default) before the equalizer before the Camp.
        assertEquals(R.string.set_offload_levelling, offloadOff(Settings(), EqSound(enabled = true), camp = true))
        assertEquals(R.string.set_offload_eq, offloadOff(Settings(audio = AudioSettings(levelling = Levelling.OFF)), EqSound(enabled = true), camp = true))
        assertEquals(R.string.set_offload_camp, offloadOff(Settings(audio = AudioSettings(levelling = Levelling.OFF)), EqSound(), camp = true))
        // The row reads the equalizer and the Camp the engine reads (PlaybackService), greyed and off while a reason holds.
        val advanced = screen.substringAfter("if (advanced) CompositionLocalProvider").substringBefore("SettingItem.NOTIFICATION_BUTTONS")
        listOf(
            "val eq by remember(context) { LiveEq.of(context.applicationContext).sound }.collectAsStateWithLifecycle()",
            "val camp by CampPart.live.collectAsStateWithLifecycle()",
            "val whyOff = offloadOff(settings, eq, camp)",
            "SwitchRow(SettingItem.OFFLOAD, stringResource(whyOff ?: R.string.set_offload_detail), engine.audioOffload && whyOff == null, enabled = whyOff == null)",
        ).forEach { assertTrue(it, advanced.contains(it)) }
        val words = strings("strings_settings.xml")
        assertEquals(
            listOf("Only with Volume levelling off", "Only with the equalizer off", "Not during a Camp"),
            listOf("set_offload_levelling", "set_offload_eq", "set_offload_camp").map { words[it] },
        )
    }

    private fun strings(file: String): Map<String, String> =
        Regex("""<string name="(\w+)">([^<]*)</string>""").findAll(File("src/main/res/values/$file").readText()).associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'") }
}
