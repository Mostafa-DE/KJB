package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.settings.AdvancedSettings
import app.lyrify.settings.AudioSettings
import app.lyrify.settings.DockStyle
import app.lyrify.settings.Levelling
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.NotificationButtons
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.ReceivedSongs
import app.lyrify.settings.RememberPlace
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.settings.ThemeChoice
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.check_back
import app.lyrify.sharedui.search_clear
import app.lyrify.sharedui.set_albums_gapless_detail
import app.lyrify.sharedui.set_bar_slim
import app.lyrify.sharedui.set_bar_standard
import app.lyrify.sharedui.set_bar_value
import app.lyrify.sharedui.set_boost
import app.lyrify.sharedui.set_boost_sheet
import app.lyrify.sharedui.set_boost_value
import app.lyrify.sharedui.set_clips_detail
import app.lyrify.sharedui.set_crossfade
import app.lyrify.sharedui.set_crossfade_off
import app.lyrify.sharedui.set_crossfade_sheet
import app.lyrify.sharedui.set_filenames_detail
import app.lyrify.sharedui.set_gapless_detail
import app.lyrify.sharedui.set_headset_detail
import app.lyrify.sharedui.set_hidden_none
import app.lyrify.sharedui.set_hidden_value
import app.lyrify.sharedui.set_huddle_always_keep
import app.lyrify.sharedui.set_huddle_always_keep_text
import app.lyrify.sharedui.set_huddle_ask
import app.lyrify.sharedui.set_huddle_ask_auto
import app.lyrify.sharedui.set_huddle_ask_download
import app.lyrify.sharedui.set_huddle_ask_download_text
import app.lyrify.sharedui.set_huddle_ask_me
import app.lyrify.sharedui.set_huddle_ask_off
import app.lyrify.sharedui.set_huddle_ask_on
import app.lyrify.sharedui.set_huddle_ask_on_iphone
import app.lyrify.sharedui.set_huddle_ask_sheet
import app.lyrify.sharedui.set_huddle_listen_first
import app.lyrify.sharedui.set_huddle_listen_first_text
import app.lyrify.sharedui.set_huddle_open_camps_off
import app.lyrify.sharedui.set_huddle_open_camps_on
import app.lyrify.sharedui.set_huddle_received
import app.lyrify.sharedui.set_huddle_received_sheet
import app.lyrify.sharedui.set_huddle_wifi_off
import app.lyrify.sharedui.set_huddle_wifi_on
import app.lyrify.sharedui.set_levelling
import app.lyrify.sharedui.set_levelling_album
import app.lyrify.sharedui.set_levelling_album_detail
import app.lyrify.sharedui.set_levelling_auto
import app.lyrify.sharedui.set_levelling_auto_detail
import app.lyrify.sharedui.set_levelling_off
import app.lyrify.sharedui.set_levelling_off_detail
import app.lyrify.sharedui.set_levelling_sheet
import app.lyrify.sharedui.set_levelling_song
import app.lyrify.sharedui.set_levelling_song_detail
import app.lyrify.sharedui.set_nbtn
import app.lyrify.sharedui.set_nbtn_favourite
import app.lyrify.sharedui.set_nbtn_favourite_detail
import app.lyrify.sharedui.set_nbtn_sheet
import app.lyrify.sharedui.set_nbtn_shuffle
import app.lyrify.sharedui.set_nbtn_shuffle_detail
import app.lyrify.sharedui.set_playpct
import app.lyrify.sharedui.set_playpct_option
import app.lyrify.sharedui.set_playpct_sheet
import app.lyrify.sharedui.set_playpct_value
import app.lyrify.sharedui.set_pure_black_detail
import app.lyrify.sharedui.set_pure_black_light
import app.lyrify.sharedui.set_remember
import app.lyrify.sharedui.set_remember_all
import app.lyrify.sharedui.set_remember_all_detail
import app.lyrify.sharedui.set_remember_long
import app.lyrify.sharedui.set_remember_long_detail
import app.lyrify.sharedui.set_remember_off
import app.lyrify.sharedui.set_remember_off_detail
import app.lyrify.sharedui.set_remember_sheet
import app.lyrify.sharedui.set_search
import app.lyrify.sharedui.set_seconds
import app.lyrify.sharedui.set_section_collapse
import app.lyrify.sharedui.set_section_collapsed
import app.lyrify.sharedui.set_section_expand
import app.lyrify.sharedui.set_section_expanded
import app.lyrify.sharedui.set_similar_detail
import app.lyrify.sharedui.set_skip_none
import app.lyrify.sharedui.set_skip_value
import app.lyrify.sharedui.set_skips
import app.lyrify.sharedui.set_skips_back
import app.lyrify.sharedui.set_skips_forward
import app.lyrify.sharedui.set_skips_sheet
import app.lyrify.sharedui.set_skips_value
import app.lyrify.sharedui.set_tab_down
import app.lyrify.sharedui.set_tab_up
import app.lyrify.sharedui.set_tabs
import app.lyrify.sharedui.set_tabs_opens
import app.lyrify.sharedui.set_tabs_opens_chosen
import app.lyrify.sharedui.set_tabs_opens_first
import app.lyrify.sharedui.set_tabs_opens_here
import app.lyrify.sharedui.set_tabs_opens_reset
import app.lyrify.sharedui.set_tabs_sheet
import app.lyrify.sharedui.set_tabs_value
import app.lyrify.sharedui.set_theme
import app.lyrify.sharedui.set_theme_dark
import app.lyrify.sharedui.set_theme_dark_detail
import app.lyrify.sharedui.set_theme_light
import app.lyrify.sharedui.set_theme_light_detail
import app.lyrify.sharedui.set_theme_sheet
import app.lyrify.sharedui.set_theme_system
import app.lyrify.sharedui.set_theme_system_detail
import app.lyrify.sharedui.settings_advanced
import app.lyrify.sharedui.settings_done
import app.lyrify.sharedui.settings_title
import app.lyrify.sharedui.version_label
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** The sheet open over Settings. */
private enum class SettingsSheet { REMEMBER, PLAY_SHARE, SKIPS, LEVELLING, CROSSFADE, NOTIFICATION_BUTTONS, BOOST, THEME, SONG_REQUESTS, RECEIVED }

/**
 * Tools > Settings: every option in its section (Playback, Library, Display, Lyrics, AI, Downloads, Backup, About), each
 * opened and closed by its title ([SettingsSection]), engine detail under a collapsed Advanced. Each row stores its value
 * in [settings] through [onChange]. A row this phone's KJB doesn't have ([settingShown]) or can't offer now ([missing]) is
 * neither drawn nor found, and a section without rows isn't drawn. The phone draws the sections and rows only it has
 * ([phoneSection], [phoneRow]), and puts what it has to say first over Playback ([above]). A link into a [section] opens
 * it and starts there. The search box under the top bar (item 90) lists the rows its words find ([findSettings]); a tap
 * goes to one, its section or Advanced opened, and lights it up ([foundMark]), or opens the page of Settings it is on.
 */
@Composable
fun SettingsScreen(
    settings: Settings,
    onChange: ((Settings) -> Settings) -> Unit,
    versionName: String,
    missing: Set<SettingItem>,
    onOpen: (Page) -> Unit,
    section: SettingsSection? = null,
    above: @Composable () -> Unit = {},
    phoneSection: @Composable (section: SettingsSection, sections: SettingsSections) -> Unit,
    phoneRow: @Composable (item: SettingItem, first: Boolean) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    var words by rememberSaveable { mutableStateOf("") }
    // Back clears the search first.
    BackHandler(enabled = words.isNotEmpty()) { words = "" }
    var found by remember { mutableStateOf<FoundSetting?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    var sheet by rememberSaveable { mutableStateOf<SettingsSheet?>(null) }
    val onTv = rememberTvState().onTv()
    LaunchedEffect(onTv, sheet) { if (onTv && sheet in setOf(SettingsSheet.LEVELLING, SettingsSheet.CROSSFADE, SettingsSheet.BOOST)) sheet = null }
    var advanced by rememberSaveable { mutableStateOf(false) }
    // A tap on a title shows at once, and the stored choice follows; the section a link names opens on this visit only.
    var shownHere by rememberSaveable { mutableStateOf(section?.let { mapOf(it to true) }.orEmpty()) }
    val sections = SettingsSections({ shownHere[it] ?: settings.nav.opens(it) }, found) { tapped, open ->
        shownHere = shownHere + (tapped to open)
        onChange { it.copy(nav = it.nav.copy(settingsSections = it.nav.settingsSections + (tapped to open))) }
    }
    val features = LocalUiGraph.current.features
    // The rows this phone shows now, which are the ones search finds.
    val shown = SettingItem.entries.filter { it !in missing && settingShown(it, features, settings) }
    // About always has the version, which is no setting.
    val drawn = SettingsSection.entries.filter { at -> at == SettingsSection.ABOUT || shown.any { it.section == at && it.page == null } }
    fun first(item: SettingItem) = item == shown.first { it.section == item.section }
    // Each section is one item, in SettingsSection's order: a link starts at its section.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = drawn.indexOf(section).coerceAtLeast(0))
    // The link again while this page is on top: its section opens again (the user may have closed it) and the list goes there.
    val opened = LocalNavigator.current.opened
    LaunchedEffect(opened) {
        if (section != null && opened.page == Page.Settings(section)) {
            shownHere = shownHere + (section to true)
            list.scrollToItem(drawn.indexOf(section).coerceAtLeast(0))
        }
    }
    val playback = settings.playback
    val library = settings.library
    fun setPlayback(change: (PlaybackSettings) -> PlaybackSettings) = onChange { it.copy(playback = change(it.playback)) }
    fun setAudio(change: (AudioSettings) -> AudioSettings) = onChange { it.copy(audio = change(it.audio)) }
    fun setAdvanced(change: (AdvancedSettings) -> AdvancedSettings) = onChange { it.copy(advanced = change(it.advanced)) }
    fun go(item: SettingItem) {
        words = ""
        keyboard?.hide()
        item.page?.let { return onOpen(it(item)) }
        val section = item.section
        if (section == null) advanced = true else shownHere = shownHere + (section to true)
        found = FoundSetting(item) { found = null }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column(Modifier.background(LocalChromeColors.current.topBar)) {
                LyrifyTopBar(
                    title = { Text(stringResource(Res.string.settings_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigation = { ChromeIconButton(glyph(Glyph.ARROW_BACK), stringResource(Res.string.check_back), onBack) },
                )
                LyrifySearchField(
                    words,
                    { words = it },
                    stringResource(Res.string.set_search),
                    Modifier.fillMaxWidth().padding(start = ScreenPadding, end = ScreenPadding, bottom = 8.dp),
                    onSearch = { keyboard?.hide() },
                ) {
                    if (words.isNotEmpty()) ChromeIconButton(glyph(Glyph.CLOSE), stringResource(Res.string.search_clear), { words = "" }, glass = false, size = 36.dp)
                }
            }
        },
        // Messages dock at the bottom, above the gesture area.
        bottomBar = { ToastSlot(Modifier.navigationBarsPadding().padding(horizontal = ScreenPadding), padding = PaddingValues(bottom = 12.dp)) },
    ) { padding ->
        if (words.isNotBlank()) {
            SettingsResults(words, shown, padding, ::go)
            return@Scaffold
        }
        // A row search went to: the list goes to its section (or Advanced, after the sections), and the row comes into
        // view and lights up once its section has opened round it.
        LaunchedEffect(found) { found?.let { list.scrollToItem(it.item.section?.let(drawn::indexOf) ?: drawn.size) } }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            fun phone(at: SettingsSection) {
                if (at in drawn) item(key = at.name, contentType = "section") { phoneSection(at, sections) }
            }
            if (SettingsSection.PLAYBACK in drawn) section(SettingsSection.PLAYBACK, sections, first = true, above = above) {
                if (SettingItem.REMEMBER in shown) ValueRow(SettingItem.REMEMBER, stringResource(playback.rememberPlace.label), first = true) { sheet = SettingsSheet.REMEMBER }
                if (SettingItem.HEADSET in shown) SwitchRow(SettingItem.HEADSET, stringResource(Res.string.set_headset_detail), playback.headsetButtons) { on -> setPlayback { it.copy(headsetButtons = on) } }
                if (SettingItem.AUTOSTART in shown) phoneRow(SettingItem.AUTOSTART, first(SettingItem.AUTOSTART))
                if (SettingItem.CLIPS in shown) SwitchRow(SettingItem.CLIPS, stringResource(Res.string.set_clips_detail), playback.skipShortClips, first = first(SettingItem.CLIPS)) { on -> setPlayback { it.copy(skipShortClips = on) } }
                if (SettingItem.PLAY_SHARE in shown) ValueRow(SettingItem.PLAY_SHARE, stringResource(Res.string.set_playpct_value, plainNumber(playback.countPlayAfterPercent.toLong()))) { sheet = SettingsSheet.PLAY_SHARE }
                if (SettingItem.SKIPS in shown) ValueRow(SettingItem.SKIPS, stringResource(Res.string.set_skips_value, plainNumber(playback.skipBackSeconds.toLong()), plainNumber(playback.skipForwardSeconds.toLong()))) { sheet = SettingsSheet.SKIPS }
                if (SettingItem.LEVELLING in shown) ValueRow(SettingItem.LEVELLING, stringResource(settings.audio.levelling.label), off = tvOff()) { sheet = SettingsSheet.LEVELLING }
                if (SettingItem.CROSSFADE in shown) ValueRow(SettingItem.CROSSFADE, crossfadeText(settings.audio.crossfadeSeconds), off = tvOff()) { sheet = SettingsSheet.CROSSFADE }
            }
            phone(SettingsSection.SUGGESTIONS)
            if (SettingsSection.LIBRARY in drawn) section(SettingsSection.LIBRARY, sections) {
                val tabs = library.tabs.count { it.shown && features.offers(it.tab) }
                ValueRow(SettingItem.TABS, pluralStringResource(Res.plurals.set_tabs_value, tabs, plainNumber(tabs.toLong())), first = true) { onOpen(Page.LibraryTabs) }
                val skipped = library.foldersToSkip.size
                ValueRow(SettingItem.SKIP_FOLDERS, if (skipped > 0) pluralStringResource(Res.plurals.set_skip_value, skipped, plainNumber(skipped.toLong())) else stringResource(Res.string.set_skip_none)) {
                    onOpen(Page.FoldersToSkip)
                }
                if (SettingItem.HIDDEN in shown) {
                    val hidden = library.hiddenSongs.size
                    ValueRow(SettingItem.HIDDEN, if (hidden > 0) pluralStringResource(Res.plurals.set_hidden_value, hidden, plainNumber(hidden.toLong())) else stringResource(Res.string.set_hidden_none)) {
                        onOpen(Page.HiddenSongs)
                    }
                }
                ValueRow(SettingItem.SPLIT_ARTISTS, splitArtistsValue(library.artistSplit)) { onOpen(Page.SplitArtists) }
                SwitchRow(SettingItem.FILE_NAMES, stringResource(Res.string.set_filenames_detail), library.showFileNames) { on ->
                    onChange { it.copy(library = it.library.copy(showFileNames = on)) }
                }
                // Its background lookups follow the switch (similar/SimilarWork.kt).
                if (SettingItem.SIMILAR in shown) {
                    SwitchRow(SettingItem.SIMILAR, stringResource(Res.string.set_similar_detail), library.findSimilarOnline) { on ->
                        onChange { it.copy(library = it.library.copy(findSimilarOnline = on)) }
                    }
                }
            }
            if (SettingsSection.DISPLAY in drawn) section(SettingsSection.DISPLAY, sections) {
                val display = settings.display
                ValueRow(SettingItem.THEME, stringResource(display.theme.label), first = true) { sheet = SettingsSheet.THEME }
                // Pure black darkens a dark theme only: with Light chosen it waits, switched off.
                val light = display.theme == ThemeChoice.LIGHT
                SwitchRow(
                    SettingItem.PURE_BLACK,
                    stringResource(if (light) Res.string.set_pure_black_light else Res.string.set_pure_black_detail),
                    display.pureBlack && !light,
                    enabled = !light,
                ) { on -> onChange { it.copy(display = it.display.copy(pureBlack = on)) } }
                // The bar the user makes (KJB 3.1): its look and how many icons it holds now.
                val icons = LocalDockBar.current.items.size
                ValueRow(SettingItem.BAR, pluralStringResource(Res.plurals.set_bar_value, icons, stringResource(display.dockStyle.label), plainNumber(icons.toLong()))) { onOpen(Page.BottomBar()) }
                if (SettingItem.WIDGET in shown) phoneRow(SettingItem.WIDGET, false)
            }
            phone(SettingsSection.LYRICS)
            phone(SettingsSection.AI)
            phone(SettingsSection.DOWNLOADS)
            if (SettingsSection.HUDDLE in drawn) section(SettingsSection.HUDDLE, sections) {
                // Huddle's song files follow the switch (huddle/HuddleGraph.kt): the downloads still to come move to it.
                if (SettingItem.HUDDLE_WIFI in shown) {
                    val wifiOnly = settings.huddle.wifiOnly
                    SwitchRow(SettingItem.HUDDLE_WIFI, stringResource(if (wifiOnly) Res.string.set_huddle_wifi_on else Res.string.set_huddle_wifi_off), wifiOnly, first = true) { on ->
                        onChange { it.copy(huddle = it.huddle.copy(wifiOnly = on)) }
                    }
                }
                // A friend's song file: Listen first, Always keep, or left on the server for its Download (fx13).
                if (SettingItem.HUDDLE_RECEIVED in shown) ValueRow(
                    SettingItem.HUDDLE_RECEIVED,
                    stringResource(
                        when (settings.huddle.received) {
                            ReceivedSongs.LISTEN_FIRST -> Res.string.set_huddle_listen_first
                            ReceivedSongs.ALWAYS_KEEP -> Res.string.set_huddle_always_keep
                            ReceivedSongs.ASK_FIRST -> Res.string.set_huddle_ask_download
                        },
                    ),
                ) { sheet = SettingsSheet.RECEIVED }
                // A friend's open Camp (cm1): a notification, or only its card in KJB (the default).
                if (SettingItem.HUDDLE_OPEN_CAMPS in shown) {
                    val openCamps = settings.huddle.openCamps
                    SwitchRow(SettingItem.HUDDLE_OPEN_CAMPS, stringResource(if (openCamps) Res.string.set_huddle_open_camps_on else Res.string.set_huddle_open_camps_off), openCamps, first = first(SettingItem.HUDDLE_OPEN_CAMPS)) { on ->
                        onChange { it.copy(huddle = it.huddle.copy(openCamps = on)) }
                    }
                }
                // A friend's "Get <name>'s copy" (item 140): Ask me, a notification and an ask on the Huddle page first, or
                // Send automatically (fx13).
                if (SettingItem.HUDDLE_ASK in shown) ValueRow(SettingItem.HUDDLE_ASK, stringResource(if (settings.huddle.askFirst) Res.string.set_huddle_ask_me else Res.string.set_huddle_ask_auto)) { sheet = SettingsSheet.SONG_REQUESTS }
            }
            phone(SettingsSection.BACKUP)
            section(SettingsSection.ABOUT, sections) {
                if (SettingItem.TOUR in shown) phoneRow(SettingItem.TOUR, first(SettingItem.TOUR))
                if (SettingItem.WHATS_NEW in shown) phoneRow(SettingItem.WHATS_NEW, first(SettingItem.WHATS_NEW))
                // The version beside the app's own mark, the Note arm K on black.
                GroupedRow(glyph(Glyph.BRAND_K), stringResource(Res.string.version_label, versionName), tile = BrandBlack, onTile = Color.Unspecified, first = SettingItem.TOUR !in shown && SettingItem.WHATS_NEW !in shown)
                if (SettingItem.UPDATES in shown) phoneRow(SettingItem.UPDATES, false)
                if (SettingItem.CRASHES in shown) phoneRow(SettingItem.CRASHES, false)
                if (SettingItem.LICENCES in shown) ActionRow(SettingItem.LICENCES) { onOpen(Page.Licences) }
            }
            if (shown.any { it.section == null }) item(key = "advanced", contentType = "advanced") {
                // Spoken as a section's title is: Expanded or Collapsed, with Expand or Collapse.
                val state = stringResource(if (advanced) Res.string.set_section_expanded else Res.string.set_section_collapsed)
                val action = stringResource(if (advanced) Res.string.set_section_collapse else Res.string.set_section_expand)
                // No motion of its own: it follows a section above as that opens or closes.
                GroupedRows(Modifier.padding(top = 16.dp)) {
                    GroupedRow(
                        glyph(Glyph.TUNE),
                        stringResource(Res.string.settings_advanced),
                        tile = MaterialTheme.colorScheme.surfaceContainerHighest,
                        onTile = MaterialTheme.colorScheme.onSurfaceVariant,
                        first = true,
                        modifier = Modifier.clickable(onClickLabel = action, role = Role.Button) { advanced = !advanced }.semantics {
                            stateDescription = state
                            if (advanced) collapse(action) { advanced = false; true } else expand(action) { advanced = true; true }
                        },
                        trailing = { Icon(painterOf(if (advanced) glyph(Glyph.EXPAND_LESS) else glyph(Glyph.EXPAND_MORE)), contentDescription = null, modifier = Modifier.size(20.dp)) },
                    )
                    if (advanced) CompositionLocalProvider(LocalFoundSetting provides found) {
                        val engine = settings.advanced
                        if (SettingItem.GAPLESS in shown) SwitchRow(SettingItem.GAPLESS, stringResource(Res.string.set_gapless_detail), engine.gaplessPlayback, off = tvOff()) { on -> setAdvanced { it.copy(gaplessPlayback = on) } }
                        if (SettingItem.OFFLOAD in shown) phoneRow(SettingItem.OFFLOAD, false)
                        if (SettingItem.NOTIFICATION_BUTTONS in shown) ValueRow(SettingItem.NOTIFICATION_BUTTONS, stringResource(engine.notificationButtons.label)) { sheet = SettingsSheet.NOTIFICATION_BUTTONS }
                        if (SettingItem.BOOST in shown) ValueRow(SettingItem.BOOST, stringResource(Res.string.set_boost_value, signedNumber(engine.levellingBoostDb)), off = tvOff()) { sheet = SettingsSheet.BOOST }
                        if (SettingItem.ALBUMS_GAPLESS in shown) SwitchRow(SettingItem.ALBUMS_GAPLESS, stringResource(Res.string.set_albums_gapless_detail), engine.keepAlbumsGapless, off = tvOff()) { on ->
                            setAdvanced { it.copy(keepAlbumsGapless = on) }
                        }
                    }
                }
            }
        }
    }

    val close = { sheet = null }
    when (sheet) {
        SettingsSheet.REMEMBER -> ChoiceSheet(Res.string.set_remember, Res.string.set_remember_sheet, RememberPlace.entries, playback.rememberPlace, { it.label }, { it.detail }, close) { choice ->
            setPlayback { it.copy(rememberPlace = choice) }
        }
        SettingsSheet.PLAY_SHARE -> OptionsSheet(Res.string.set_playpct, Res.string.set_playpct_sheet, close) {
            Options(PlaybackSettings.PLAY_SHARES, playback.countPlayAfterPercent, { stringResource(Res.string.set_playpct_option, plainNumber(it.toLong())) }) { share -> setPlayback { it.copy(countPlayAfterPercent = share) } }
        }
        SettingsSheet.SKIPS -> OptionsSheet(Res.string.set_skips, Res.string.set_skips_sheet, close) {
            SectionTitle(stringResource(Res.string.set_skips_back))
            Options(PlaybackSettings.SKIP_SECONDS, playback.skipBackSeconds, { stringResource(Res.string.set_seconds, plainNumber(it.toLong())) }) { seconds -> setPlayback { it.copy(skipBackSeconds = seconds) } }
            SectionTitle(stringResource(Res.string.set_skips_forward))
            Options(PlaybackSettings.SKIP_SECONDS, playback.skipForwardSeconds, { stringResource(Res.string.set_seconds, plainNumber(it.toLong())) }) { seconds -> setPlayback { it.copy(skipForwardSeconds = seconds) } }
        }
        SettingsSheet.LEVELLING -> ChoiceSheet(Res.string.set_levelling, Res.string.set_levelling_sheet, Levelling.entries, settings.audio.levelling, { it.label }, { it.detail }, close) { choice ->
            setAudio { it.copy(levelling = choice) }
        }
        SettingsSheet.CROSSFADE -> OptionsSheet(Res.string.set_crossfade, Res.string.set_crossfade_sheet, close) {
            Options(AudioSettings.CROSSFADE_SECONDS.toList(), settings.audio.crossfadeSeconds, { crossfadeText(it) }) { seconds -> setAudio { it.copy(crossfadeSeconds = seconds) } }
        }
        SettingsSheet.NOTIFICATION_BUTTONS -> ChoiceSheet(
            Res.string.set_nbtn,
            Res.string.set_nbtn_sheet,
            NotificationButtons.entries,
            settings.advanced.notificationButtons,
            { it.label },
            { it.detail },
            close,
        ) { choice -> setAdvanced { it.copy(notificationButtons = choice) } }
        SettingsSheet.BOOST -> OptionsSheet(Res.string.set_boost, Res.string.set_boost_sheet, close) {
            Options(AdvancedSettings.LEVELLING_BOOST_DB.toList(), settings.advanced.levellingBoostDb, { stringResource(Res.string.set_boost_value, signedNumber(it)) }) { db -> setAdvanced { it.copy(levellingBoostDb = db) } }
        }
        SettingsSheet.THEME -> ChoiceSheet(Res.string.set_theme, Res.string.set_theme_sheet, ThemeChoice.entries, settings.display.theme, { it.label }, { it.detail }, close) { choice ->
            onChange { it.copy(display = it.display.copy(theme = choice)) }
        }
        SettingsSheet.SONG_REQUESTS -> ChoiceSheet(
            Res.string.set_huddle_ask,
            Res.string.set_huddle_ask_sheet,
            listOf(true, false),
            settings.huddle.askFirst,
            { if (it) Res.string.set_huddle_ask_me else Res.string.set_huddle_ask_auto },
            { if (!it) Res.string.set_huddle_ask_off else if (features.wakesItself) Res.string.set_huddle_ask_on else Res.string.set_huddle_ask_on_iphone },
            close,
        ) { choice -> onChange { it.copy(huddle = it.huddle.copy(askFirst = choice)) } }
        SettingsSheet.RECEIVED -> ChoiceSheet(
            Res.string.set_huddle_received,
            Res.string.set_huddle_received_sheet,
            ReceivedSongs.entries,
            settings.huddle.received,
            {
                when (it) {
                    ReceivedSongs.LISTEN_FIRST -> Res.string.set_huddle_listen_first
                    ReceivedSongs.ALWAYS_KEEP -> Res.string.set_huddle_always_keep
                    ReceivedSongs.ASK_FIRST -> Res.string.set_huddle_ask_download
                }
            },
            {
                when (it) {
                    ReceivedSongs.LISTEN_FIRST -> Res.string.set_huddle_listen_first_text
                    ReceivedSongs.ALWAYS_KEEP -> Res.string.set_huddle_always_keep_text
                    ReceivedSongs.ASK_FIRST -> Res.string.set_huddle_ask_download_text
                }
            },
            close,
        ) { choice -> onChange { it.copy(huddle = it.huddle.copy(received = choice)) } }
        null -> Unit
    }
}

/**
 * Whether this phone's KJB has [item]'s row in Settings, by its [features], and the row sets something now: Levelling boost
 * with Volume levelling off sets nothing. Every row is named, so a new one chooses.
 */
private fun settingShown(item: SettingItem, features: UiFeatures, settings: Settings): Boolean = when (item) {
    SettingItem.CLIPS, SettingItem.TABS, SettingItem.SKIP_FOLDERS, SettingItem.SPLIT_ARTISTS, SettingItem.FILE_NAMES,
    SettingItem.THEME, SettingItem.PURE_BLACK, SettingItem.BAR, SettingItem.BAR_HIDE,
    SettingItem.TOUR, SettingItem.WHATS_NEW, SettingItem.LICENCES,
    -> true
    SettingItem.REMEMBER, SettingItem.SKIPS -> features.player
    SettingItem.LEVELLING, SettingItem.GAPLESS -> features.playerSound
    SettingItem.BOOST -> features.playerSound && settings.audio.levelling != Levelling.OFF
    SettingItem.HEADSET, SettingItem.OFFLOAD, SettingItem.NOTIFICATION_BUTTONS -> features.mediaService
    SettingItem.AUTOSTART -> features.startWhenConnected
    SettingItem.PLAY_SHARE -> features.playCounts
    // A song is hidden from its sheet.
    SettingItem.HIDDEN -> features.songSheets && features.offers(SheetRow.HIDE)
    SettingItem.CROSSFADE -> features.crossfade
    SettingItem.ALBUMS_GAPLESS -> features.crossfade && settings.audio.crossfadeSeconds > 0
    SettingItem.AUTOPLAY, SettingItem.SMART_SHUFFLE, SettingItem.ADVENTURE, SettingItem.REASONS, SettingItem.WEEKLY_MIX,
    SettingItem.SOUND_PAUSE, SettingItem.NEVER, SettingItem.HEALTH, SettingItem.SIMILAR,
    -> features.suggestions
    SettingItem.WEEKLY_DAY, SettingItem.WEEKLY_NOTIFY -> features.suggestions && settings.suggestions.weeklyMix
    SettingItem.WIDGET, SettingItem.WIDGET_TRANSPARENCY, SettingItem.WIDGET_COVER -> features.widgets
    SettingItem.NOTIFICATIONS, SettingItem.FILES, SettingItem.BATTERY -> features.phoneAccess
    SettingItem.LOCK -> features.lockLyrics
    SettingItem.AI, SettingItem.AI_DOWNLOAD -> features.ai
    SettingItem.DL_QUALITY, SettingItem.DL_LANGUAGE, SettingItem.DL_AUDIO_FOLDER, SettingItem.DL_VIDEO_FOLDER, SettingItem.DL_COPIES,
    SettingItem.DL_CLIPBOARD, SettingItem.DL_UPDATE,
    -> features.downloads
    // What becomes of the song files friends send and ask for.
    SettingItem.HUDDLE_WIFI, SettingItem.HUDDLE_RECEIVED, SettingItem.HUDDLE_ASK -> features.huddle && features.songFiles
    // The iPhone's notification extension says who opened a Camp whatever this is set to.
    SettingItem.HUDDLE_OPEN_CAMPS -> features.huddle && features.camp && features.wakesItself
    SettingItem.BACKUP_NOW, SettingItem.RESTORE, SettingItem.IMPORT, SettingItem.AUTO_BACKUP -> features.backupFiles
    SettingItem.UPDATES -> features.updates
    SettingItem.CRASHES -> features.crashReports
}

/**
 * Settings > Library tabs: the tab Library opens on (KJB 3.1: the first in the order, or the one chosen by holding it in
 * Library, with a way back to the first), then every tab this phone's KJB has ([UiFeatures.offers]) once, in its order,
 * each with a switch and arrows to move it among them. The last tab shown can't be switched off.
 */
@Composable
fun LibraryTabsScreen(settings: Settings, onChange: ((Settings) -> Settings) -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val features = LocalUiGraph.current.features
    val tabs = settings.library.tabs.filter { features.offers(it.tab) }
    val shown = shownLibraryTabs(settings.library, rememberLibraryUi()?.library, features.books)
    val opensOn = libraryOpensOn(shown, settings.library.opensOn)
    val chosen = settings.library.opensOn in shown
    fun move(tab: LibraryTab, up: Boolean) = onChange { current ->
        val all = current.library.tabs
        current.copy(library = current.library.copy(tabs = all.moved(all.indexOfFirst { it.tab == tab }, up) { features.offers(it.tab) }))
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LyrifyTopBar(
                title = { Text(stringResource(Res.string.set_tabs), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigation = { ChromeIconButton(glyph(Glyph.ARROW_BACK), stringResource(Res.string.check_back), onBack) },
            )
        },
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            item(contentType = "sentence") {
                Text(
                    stringResource(Res.string.set_tabs_sheet),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 4.dp, bottom = 12.dp),
                )
            }
            item(contentType = "opens") {
                val (tile, onTile) = neutralTile()
                GroupedRows(Modifier.padding(bottom = 16.dp)) {
                    GroupedRow(
                        glyph(Glyph.FLAG),
                        stringResource(Res.string.set_tabs_opens, stringResource(opensOn.words)),
                        tile = tile,
                        onTile = onTile,
                        first = true,
                        supporting = { Text(stringResource(if (chosen) Res.string.set_tabs_opens_chosen else Res.string.set_tabs_opens_first)) },
                        trailing = if (chosen) {
                            {
                                LyrifyButton(stringResource(Res.string.set_tabs_opens_reset), onClick = { onChange { it.copy(library = it.library.copy(opensOn = null)) } }, kind = ButtonKind.GHOST, compact = true)
                            }
                        } else {
                            null
                        },
                    )
                }
            }
            item(contentType = "group") {
                GroupedRows {
                    tabs.forEachIndexed { index, setting ->
                        val name = stringResource(setting.tab.words)
                        val last = setting.shown && tabs.count { it.shown } == 1
                        GroupedRow(
                            glyph(Glyph.TAB),
                            name,
                            tile = MaterialTheme.colorScheme.surfaceContainerHighest,
                            onTile = MaterialTheme.colorScheme.onSurfaceVariant,
                            first = index == 0,
                            supporting = if (setting.tab == opensOn) ({ Text(stringResource(Res.string.set_tabs_opens_here)) }) else null,
                            modifier = Modifier.toggleable(setting.shown, enabled = !last, role = Role.Switch) { on ->
                                onChange { current ->
                                    current.copy(library = current.library.copy(tabs = current.library.tabs.map { if (it.tab == setting.tab) it.copy(shown = on) else it }))
                                }
                            },
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ChromeIconButton(glyph(Glyph.ARROW_UPWARD), stringResource(Res.string.set_tab_up, name), { move(setting.tab, up = true) }, enabled = index > 0, glass = false, size = 36.dp)
                                    ChromeIconButton(glyph(Glyph.ARROW_DOWNWARD), stringResource(Res.string.set_tab_down, name), { move(setting.tab, up = false) }, enabled = index < tabs.lastIndex, glass = false, size = 36.dp)
                                    LyrifySwitch(setting.shown, Modifier.padding(start = 4.dp), enabled = !last)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

// Rows

/** A section of Settings ([SettingsSectionCard]): its title, and its rows on one card, under what comes [above] it. */
private fun LazyListScope.section(section: SettingsSection, sections: SettingsSections, first: Boolean = false, above: @Composable () -> Unit = {}, rows: @Composable () -> Unit) {
    item(key = section.name, contentType = "section") {
        above()
        SettingsSectionCard(section, sections, first) { GroupedRows { rows() } }
    }
}

// Sheets

/** A sheet with a few choices, each with a line under it; a choice closes the sheet. */
@Composable
private fun <T> ChoiceSheet(
    title: StringResource,
    sentence: StringResource,
    choices: List<T>,
    selected: T,
    label: (T) -> StringResource,
    detail: (T) -> StringResource,
    onDismiss: () -> Unit,
    onChoose: (T) -> Unit,
) {
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp) {
        SheetHead(title, sentence)
        Column(Modifier.selectableGroup()) {
            choices.forEach { choice ->
                ChoiceRow(stringResource(label(choice)), stringResource(detail(choice)), choice == selected) {
                    onChoose(choice)
                    onDismiss()
                }
            }
        }
    }
}

/** A sheet with option chips; it stays open to try them and closes with Done. */
@Composable
private fun OptionsSheet(title: StringResource, sentence: StringResource, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    LyrifySheet(
        onDismiss = onDismiss,
        footer = { LyrifyButton(stringResource(Res.string.settings_done), onClick = onDismiss, kind = ButtonKind.SECONDARY, modifier = Modifier.fillMaxWidth()) },
    ) {
        SheetHead(title, sentence)
        content()
    }
}

@Composable
private fun SheetHead(title: StringResource, sentence: StringResource) {
    Text(stringResource(title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    Text(stringResource(sentence), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Options(values: List<Int>, selected: Int, label: @Composable (Int) -> String, onPick: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
        values.forEach { value -> LyrifyChip(selected = value == selected, onClick = { onPick(value) }, role = Role.RadioButton) { Text(label(value)) } }
    }
}

// Values as words

private val ThemeChoice.label: StringResource
    get() = when (this) {
        ThemeChoice.SYSTEM -> Res.string.set_theme_system
        ThemeChoice.LIGHT -> Res.string.set_theme_light
        ThemeChoice.DARK -> Res.string.set_theme_dark
    }

private val ThemeChoice.detail: StringResource
    get() = when (this) {
        ThemeChoice.SYSTEM -> Res.string.set_theme_system_detail
        ThemeChoice.LIGHT -> Res.string.set_theme_light_detail
        ThemeChoice.DARK -> Res.string.set_theme_dark_detail
    }

/** The bar's look in words: Standard or Slim. */
internal val DockStyle.label: StringResource
    get() = when (this) {
        DockStyle.STANDARD -> Res.string.set_bar_standard
        DockStyle.SLIM -> Res.string.set_bar_slim
    }

private val RememberPlace.label: StringResource
    get() = when (this) {
        RememberPlace.LONG_SONGS -> Res.string.set_remember_long
        RememberPlace.ALL_SONGS -> Res.string.set_remember_all
        RememberPlace.OFF -> Res.string.set_remember_off
    }

private val RememberPlace.detail: StringResource
    get() = when (this) {
        RememberPlace.LONG_SONGS -> Res.string.set_remember_long_detail
        RememberPlace.ALL_SONGS -> Res.string.set_remember_all_detail
        RememberPlace.OFF -> Res.string.set_remember_off_detail
    }

private val Levelling.label: StringResource
    get() = when (this) {
        Levelling.OFF -> Res.string.set_levelling_off
        Levelling.AUTO -> Res.string.set_levelling_auto
        Levelling.SONG -> Res.string.set_levelling_song
        Levelling.ALBUM -> Res.string.set_levelling_album
    }

private val Levelling.detail: StringResource
    get() = when (this) {
        Levelling.OFF -> Res.string.set_levelling_off_detail
        Levelling.AUTO -> Res.string.set_levelling_auto_detail
        Levelling.SONG -> Res.string.set_levelling_song_detail
        Levelling.ALBUM -> Res.string.set_levelling_album_detail
    }

private val NotificationButtons.label: StringResource
    get() = when (this) {
        NotificationButtons.FAVOURITE -> Res.string.set_nbtn_favourite
        NotificationButtons.SHUFFLE_REPEAT -> Res.string.set_nbtn_shuffle
    }

private val NotificationButtons.detail: StringResource
    get() = when (this) {
        NotificationButtons.FAVOURITE -> Res.string.set_nbtn_favourite_detail
        NotificationButtons.SHUFFLE_REPEAT -> Res.string.set_nbtn_shuffle_detail
    }

@Composable
private fun crossfadeText(seconds: Int): String = if (seconds == 0) stringResource(Res.string.set_crossfade_off) else stringResource(Res.string.set_seconds, plainNumber(seconds.toLong()))
