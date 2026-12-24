@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.settings.AdvancedSettings
import app.lyrify.settings.AudioSettings
import app.lyrify.settings.Levelling
import app.lyrify.settings.NotificationButtons
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.RememberPlace
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.settings.ThemeChoice
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import org.jetbrains.compose.resources.stringResource

/** The sheet open over Settings. */
private enum class SettingsSheet { REMEMBER, PLAY_SHARE, SKIPS, LEVELLING, CROSSFADE, NOTIFICATION_BUTTONS, BOOST, THEME, SONG_REQUESTS }

/**
 * Tools > Settings: every option in its section (Playback, Library, Display, Lyrics, AI, Downloads, Backup, About), each
 * opened and closed by its title ([SettingsSection]), engine detail under a collapsed Advanced. Each row stores its value
 * in [settings] through [onChange]. A row this phone's KJB doesn't have ([settingShown]) or can't offer now ([missing]) is
 * neither drawn nor found, and a section without rows isn't drawn. The phone draws the sections and rows only it has
 * ([phoneSection], [phoneRow]). A link into a [section] opens it and starts there. The search box under the top bar
 * (item 90) lists the rows its words find ([findSettings]); a tap goes to one, its section or Advanced opened, and lights it up ([foundMark]), or opens the page of Settings it is on.
 */
@Composable
fun SettingsScreen(
    settings: Settings,
    onChange: ((Settings) -> Settings) -> Unit,
    versionName: String,
    missing: Set<SettingItem>,
    onOpen: (Page) -> Unit,
    section: SettingsSection? = null,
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
    val drawn = SettingsSection.entries.filter { at -> shown.any { it.section == at && it.page == null } }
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
                    title = { Text(stringResource(R.string.settings_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigation = { ChromeIconButton(R.drawable.ic_arrow_back, stringResource(R.string.check_back), onBack) },
                )
                LyrifySearchField(
                    words,
                    { words = it },
                    stringResource(R.string.set_search),
                    Modifier.fillMaxWidth().padding(start = ScreenPadding, end = ScreenPadding, bottom = 8.dp),
                    onSearch = { keyboard?.hide() },
                ) {
                    if (words.isNotEmpty()) ChromeIconButton(R.drawable.ic_close, stringResource(R.string.search_clear), { words = "" }, glass = false, size = 36.dp)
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
            section(SettingsSection.PLAYBACK, sections, first = true) {
                if (SettingItem.REMEMBER in shown) ValueRow(SettingItem.REMEMBER, stringResource(playback.rememberPlace.label), first = true) { sheet = SettingsSheet.REMEMBER }
                if (SettingItem.HEADSET in shown) SwitchRow(SettingItem.HEADSET, stringResource(R.string.set_headset_detail), playback.headsetButtons) { on -> setPlayback { it.copy(headsetButtons = on) } }
                if (SettingItem.AUTOSTART in shown) phoneRow(SettingItem.AUTOSTART, first(SettingItem.AUTOSTART))
                SwitchRow(SettingItem.CLIPS, stringResource(R.string.set_clips_detail), playback.skipShortClips, first = first(SettingItem.CLIPS)) { on -> setPlayback { it.copy(skipShortClips = on) } }
                if (SettingItem.PLAY_SHARE in shown) ValueRow(SettingItem.PLAY_SHARE, stringResource(R.string.set_playpct_value, playback.countPlayAfterPercent)) { sheet = SettingsSheet.PLAY_SHARE }
                if (SettingItem.SKIPS in shown) ValueRow(SettingItem.SKIPS, stringResource(R.string.set_skips_value, playback.skipBackSeconds, playback.skipForwardSeconds)) { sheet = SettingsSheet.SKIPS }
                if (SettingItem.LEVELLING in shown) ValueRow(SettingItem.LEVELLING, stringResource(settings.audio.levelling.label)) { sheet = SettingsSheet.LEVELLING }
                if (SettingItem.CROSSFADE in shown) ValueRow(SettingItem.CROSSFADE, crossfadeText(settings.audio.crossfadeSeconds)) { sheet = SettingsSheet.CROSSFADE }
            }
            phone(SettingsSection.SUGGESTIONS)
            section(SettingsSection.LIBRARY, sections) {
                val tabs = library.tabs.count { it.shown }
                ValueRow(SettingItem.TABS, pluralStringResource(R.plurals.set_tabs_value, tabs, tabs), first = true) { onOpen(Page.LibraryTabs) }
                val skipped = library.foldersToSkip.size
                ValueRow(SettingItem.SKIP_FOLDERS, if (skipped > 0) pluralStringResource(R.plurals.set_skip_value, skipped, skipped) else stringResource(R.string.set_skip_none)) {
                    onOpen(Page.FoldersToSkip)
                }
                val hidden = library.hiddenSongs.size
                ValueRow(SettingItem.HIDDEN, if (hidden > 0) pluralStringResource(R.plurals.set_hidden_value, hidden, hidden) else stringResource(R.string.set_hidden_none)) {
                    onOpen(Page.HiddenSongs)
                }
                ValueRow(SettingItem.SPLIT_ARTISTS, splitArtistsValue(library.artistSplit)) { onOpen(Page.SplitArtists) }
                SwitchRow(SettingItem.FILE_NAMES, stringResource(R.string.set_filenames_detail), library.showFileNames) { on ->
                    onChange { it.copy(library = it.library.copy(showFileNames = on)) }
                }
                // Its background lookups follow the switch (similar/SimilarWork.kt).
                if (SettingItem.SIMILAR in shown) {
                    SwitchRow(SettingItem.SIMILAR, stringResource(R.string.set_similar_detail), library.findSimilarOnline) { on ->
                        onChange { it.copy(library = it.library.copy(findSimilarOnline = on)) }
                    }
                }
            }
            section(SettingsSection.DISPLAY, sections) {
                val display = settings.display
                ValueRow(SettingItem.THEME, stringResource(display.theme.label), first = true) { sheet = SettingsSheet.THEME }
                // Pure black darkens a dark theme only: with Light chosen it waits, switched off.
                val light = display.theme == ThemeChoice.LIGHT
                SwitchRow(
                    SettingItem.PURE_BLACK,
                    stringResource(if (light) R.string.set_pure_black_light else R.string.set_pure_black_detail),
                    display.pureBlack && !light,
                    enabled = !light,
                ) { on -> onChange { it.copy(display = it.display.copy(pureBlack = on)) } }
                // The bar the user makes (KJB 3.1): its look and how many icons it holds now.
                val icons = LocalDockBar.current.items.size
                ValueRow(SettingItem.BAR, pluralStringResource(R.plurals.set_bar_value, icons, stringResource(display.dockStyle.label), icons)) { onOpen(Page.BottomBar()) }
                if (SettingItem.WIDGET in shown) phoneRow(SettingItem.WIDGET, false)
            }
            phone(SettingsSection.LYRICS)
            phone(SettingsSection.AI)
            phone(SettingsSection.DOWNLOADS)
            if (SettingsSection.HUDDLE in drawn) section(SettingsSection.HUDDLE, sections) {
                // Huddle's song files follow the switch (huddle/HuddleGraph.kt): the downloads still to come move to it.
                val wifiOnly = settings.huddle.wifiOnly
                SwitchRow(SettingItem.HUDDLE_WIFI, stringResource(if (wifiOnly) R.string.set_huddle_wifi_on else R.string.set_huddle_wifi_off), wifiOnly, first = true) { on ->
                    onChange { it.copy(huddle = it.huddle.copy(wifiOnly = on)) }
                }
                // A friend's song file is fetched at once, or waits on the server for its Download (fx13).
                val download = settings.huddle.autoDownload
                SwitchRow(SettingItem.HUDDLE_DOWNLOAD, stringResource(if (download) R.string.set_huddle_download_on else R.string.set_huddle_download_off), download) { on ->
                    onChange { it.copy(huddle = it.huddle.copy(autoDownload = on)) }
                }
                // A friend's open Camp (cm1): a notification, or only its card in KJB (the default).
                if (SettingItem.HUDDLE_OPEN_CAMPS in shown) {
                    val openCamps = settings.huddle.openCamps
                    SwitchRow(SettingItem.HUDDLE_OPEN_CAMPS, stringResource(if (openCamps) R.string.set_huddle_open_camps_on else R.string.set_huddle_open_camps_off), openCamps) { on ->
                        onChange { it.copy(huddle = it.huddle.copy(openCamps = on)) }
                    }
                }
                // A friend's "Get <name>'s copy" (item 140): Ask me, a notification and an ask on the Huddle page first, or
                // Send automatically (fx13).
                ValueRow(SettingItem.HUDDLE_ASK, stringResource(if (settings.huddle.askFirst) R.string.set_huddle_ask_me else R.string.set_huddle_ask_auto)) { sheet = SettingsSheet.SONG_REQUESTS }
            }
            phone(SettingsSection.BACKUP)
            section(SettingsSection.ABOUT, sections) {
                if (SettingItem.TOUR in shown) phoneRow(SettingItem.TOUR, first(SettingItem.TOUR))
                if (SettingItem.WHATS_NEW in shown) phoneRow(SettingItem.WHATS_NEW, first(SettingItem.WHATS_NEW))
                // The version beside the app's own mark, the Note arm K on black.
                GroupedRow(R.drawable.ic_brand_k, stringResource(R.string.version_label, versionName), tile = BrandBlack, onTile = Color.Unspecified, first = SettingItem.TOUR !in shown && SettingItem.WHATS_NEW !in shown)
                if (SettingItem.UPDATES in shown) phoneRow(SettingItem.UPDATES, false)
                if (SettingItem.CRASHES in shown) phoneRow(SettingItem.CRASHES, false)
                if (SettingItem.LICENCES in shown) ActionRow(SettingItem.LICENCES) { onOpen(Page.Licences) }
            }
            if (shown.any { it.section == null }) item(key = "advanced", contentType = "advanced") {
                // Spoken as a section's title is: Expanded or Collapsed, with Expand or Collapse.
                val state = stringResource(if (advanced) R.string.set_section_expanded else R.string.set_section_collapsed)
                val action = stringResource(if (advanced) R.string.set_section_collapse else R.string.set_section_expand)
                // No motion of its own: it follows a section above as that opens or closes.
                GroupedRows(Modifier.padding(top = 16.dp)) {
                    GroupedRow(
                        R.drawable.ic_tune,
                        stringResource(R.string.settings_advanced),
                        tile = MaterialTheme.colorScheme.surfaceContainerHighest,
                        onTile = MaterialTheme.colorScheme.onSurfaceVariant,
                        first = true,
                        modifier = Modifier.clickable(onClickLabel = action, role = Role.Button) { advanced = !advanced }.semantics {
                            stateDescription = state
                            if (advanced) collapse(action) { advanced = false; true } else expand(action) { advanced = true; true }
                        },
                        trailing = { Icon(painterResource(if (advanced) R.drawable.ic_expand_less else R.drawable.ic_expand_more), contentDescription = null, modifier = Modifier.size(20.dp)) },
                    )
                    if (advanced) CompositionLocalProvider(LocalFoundSetting provides found) {
                        val engine = settings.advanced
                        if (SettingItem.GAPLESS in shown) SwitchRow(SettingItem.GAPLESS, stringResource(R.string.set_gapless_detail), engine.gaplessPlayback) { on -> setAdvanced { it.copy(gaplessPlayback = on) } }
                        if (SettingItem.OFFLOAD in shown) phoneRow(SettingItem.OFFLOAD, false)
                        if (SettingItem.NOTIFICATION_BUTTONS in shown) ValueRow(SettingItem.NOTIFICATION_BUTTONS, stringResource(engine.notificationButtons.label)) { sheet = SettingsSheet.NOTIFICATION_BUTTONS }
                        if (SettingItem.BOOST in shown) ValueRow(SettingItem.BOOST, stringResource(R.string.set_boost_value, engine.levellingBoostDb)) { sheet = SettingsSheet.BOOST }
                        if (SettingItem.ALBUMS_GAPLESS in shown) SwitchRow(SettingItem.ALBUMS_GAPLESS, stringResource(R.string.set_albums_gapless_detail), engine.keepAlbumsGapless) { on ->
                            setAdvanced { it.copy(keepAlbumsGapless = on) }
                        }
                    }
                }
            }
        }
    }

    val close = { sheet = null }
    when (sheet) {
        SettingsSheet.REMEMBER -> ChoiceSheet(R.string.set_remember, R.string.set_remember_sheet, RememberPlace.entries, playback.rememberPlace, { it.label }, { it.detail }, close) { choice ->
            setPlayback { it.copy(rememberPlace = choice) }
        }
        SettingsSheet.PLAY_SHARE -> OptionsSheet(R.string.set_playpct, R.string.set_playpct_sheet, close) {
            Options(PlaybackSettings.PLAY_SHARES, playback.countPlayAfterPercent, { stringResource(R.string.set_playpct_option, it) }) { share -> setPlayback { it.copy(countPlayAfterPercent = share) } }
        }
        SettingsSheet.SKIPS -> OptionsSheet(R.string.set_skips, R.string.set_skips_sheet, close) {
            SectionTitle(stringResource(R.string.set_skips_back))
            Options(PlaybackSettings.SKIP_SECONDS, playback.skipBackSeconds, { stringResource(R.string.set_seconds, it) }) { seconds -> setPlayback { it.copy(skipBackSeconds = seconds) } }
            SectionTitle(stringResource(R.string.set_skips_forward))
            Options(PlaybackSettings.SKIP_SECONDS, playback.skipForwardSeconds, { stringResource(R.string.set_seconds, it) }) { seconds -> setPlayback { it.copy(skipForwardSeconds = seconds) } }
        }
        SettingsSheet.LEVELLING -> ChoiceSheet(R.string.set_levelling, R.string.set_levelling_sheet, Levelling.entries, settings.audio.levelling, { it.label }, { it.detail }, close) { choice ->
            setAudio { it.copy(levelling = choice) }
        }
        SettingsSheet.CROSSFADE -> OptionsSheet(R.string.set_crossfade, R.string.set_crossfade_sheet, close) {
            Options(AudioSettings.CROSSFADE_SECONDS.toList(), settings.audio.crossfadeSeconds, { crossfadeText(it) }) { seconds -> setAudio { it.copy(crossfadeSeconds = seconds) } }
        }
        SettingsSheet.NOTIFICATION_BUTTONS -> ChoiceSheet(
            R.string.set_nbtn,
            R.string.set_nbtn_sheet,
            NotificationButtons.entries,
            settings.advanced.notificationButtons,
            { it.label },
            { it.detail },
            close,
        ) { choice -> setAdvanced { it.copy(notificationButtons = choice) } }
        SettingsSheet.BOOST -> OptionsSheet(R.string.set_boost, R.string.set_boost_sheet, close) {
            Options(AdvancedSettings.LEVELLING_BOOST_DB.toList(), settings.advanced.levellingBoostDb, { stringResource(R.string.set_boost_value, it) }) { db -> setAdvanced { it.copy(levellingBoostDb = db) } }
        }
        SettingsSheet.THEME -> ChoiceSheet(R.string.set_theme, R.string.set_theme_sheet, ThemeChoice.entries, settings.display.theme, { it.label }, { it.detail }, close) { choice ->
            onChange { it.copy(display = it.display.copy(theme = choice)) }
        }
        SettingsSheet.SONG_REQUESTS -> ChoiceSheet(
            R.string.set_huddle_ask,
            R.string.set_huddle_ask_sheet,
            listOf(true, false),
            settings.huddle.askFirst,
            { if (it) R.string.set_huddle_ask_me else R.string.set_huddle_ask_auto },
            { if (it) R.string.set_huddle_ask_on else R.string.set_huddle_ask_off },
            close,
        ) { choice -> onChange { it.copy(huddle = it.huddle.copy(askFirst = choice)) } }
        null -> Unit
    }
}

/**
 * Whether this phone's KJB has [item]'s row in Settings, by its [features], and the row sets something now: Levelling boost
 * with Volume levelling off sets nothing. Every row is named, so a new one chooses.
 */
@HiddenFromObjC
fun settingShown(item: SettingItem, features: UiFeatures, settings: Settings): Boolean = when (item) {
    SettingItem.CLIPS, SettingItem.TABS, SettingItem.SKIP_FOLDERS, SettingItem.HIDDEN, SettingItem.SPLIT_ARTISTS, SettingItem.FILE_NAMES,
    SettingItem.THEME, SettingItem.PURE_BLACK, SettingItem.BAR, SettingItem.BAR_HIDE,
    SettingItem.TOUR, SettingItem.WHATS_NEW, SettingItem.LICENCES,
    -> true
    SettingItem.REMEMBER, SettingItem.SKIPS, SettingItem.LEVELLING, SettingItem.GAPLESS -> features.player
    SettingItem.BOOST -> features.player && settings.audio.levelling != Levelling.OFF
    SettingItem.HEADSET, SettingItem.OFFLOAD, SettingItem.NOTIFICATION_BUTTONS -> features.mediaService
    SettingItem.AUTOSTART -> features.startWhenConnected
    SettingItem.PLAY_SHARE -> features.playCounts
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
    SettingItem.HUDDLE_WIFI, SettingItem.HUDDLE_DOWNLOAD, SettingItem.HUDDLE_ASK -> features.huddle
    SettingItem.HUDDLE_OPEN_CAMPS -> features.huddle && features.camp
    SettingItem.BACKUP_NOW, SettingItem.RESTORE, SettingItem.IMPORT, SettingItem.AUTO_BACKUP -> features.backupFiles
    SettingItem.UPDATES -> features.updates
    SettingItem.CRASHES -> features.crashReports
}

/**
 * Settings > Library tabs: the tab Library opens on (KJB 3.1: the first in the order, or the one chosen by holding it in
 * Library, with a way back to the first), then every tab once, in its order, each with a switch and arrows to move it.
 * The last tab shown can't be switched off.
 */
@Composable
fun LibraryTabsScreen(settings: Settings, onChange: ((Settings) -> Settings) -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val tabs = settings.library.tabs
    val shown = shownLibraryTabs(settings.library, rememberLibraryUi()?.library, LocalUiGraph.current.features.books)
    val opensOn = libraryOpensOn(shown, settings.library.opensOn)
    val chosen = settings.library.opensOn in shown
    fun move(from: Int, to: Int) = onChange { current ->
        val list = current.library.tabs.toMutableList().apply { add(to, removeAt(from)) }
        current.copy(library = current.library.copy(tabs = list))
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LyrifyTopBar(
                title = { Text(stringResource(R.string.set_tabs), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigation = { ChromeIconButton(R.drawable.ic_arrow_back, stringResource(R.string.check_back), onBack) },
            )
        },
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            item(contentType = "sentence") {
                Text(
                    stringResource(R.string.set_tabs_sheet),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 4.dp, bottom = 12.dp),
                )
            }
            item(contentType = "opens") {
                val (tile, onTile) = neutralTile()
                GroupedRows(Modifier.padding(bottom = 16.dp)) {
                    GroupedRow(
                        R.drawable.ic_flag,
                        stringResource(R.string.set_tabs_opens, stringResource(opensOn.words)),
                        tile = tile,
                        onTile = onTile,
                        first = true,
                        supporting = { Text(stringResource(if (chosen) R.string.set_tabs_opens_chosen else R.string.set_tabs_opens_first)) },
                        trailing = if (chosen) {
                            {
                                LyrifyButton(stringResource(R.string.set_tabs_opens_reset), onClick = { onChange { it.copy(library = it.library.copy(opensOn = null)) } }, kind = ButtonKind.GHOST, compact = true)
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
                            R.drawable.ic_tab,
                            name,
                            tile = MaterialTheme.colorScheme.surfaceContainerHighest,
                            onTile = MaterialTheme.colorScheme.onSurfaceVariant,
                            first = index == 0,
                            supporting = if (setting.tab == opensOn) ({ Text(stringResource(R.string.set_tabs_opens_here)) }) else null,
                            modifier = Modifier.toggleable(setting.shown, enabled = !last, role = Role.Switch) { on ->
                                onChange { current ->
                                    current.copy(library = current.library.copy(tabs = current.library.tabs.map { if (it.tab == setting.tab) it.copy(shown = on) else it }))
                                }
                            },
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ChromeIconButton(R.drawable.ic_arrow_upward, stringResource(R.string.set_tab_up, name), { move(index, index - 1) }, enabled = index > 0, glass = false, size = 36.dp)
                                    ChromeIconButton(R.drawable.ic_arrow_downward, stringResource(R.string.set_tab_down, name), { move(index, index + 1) }, enabled = index < tabs.lastIndex, glass = false, size = 36.dp)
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

/** A section of Settings ([SettingsSectionCard]): its title, and its rows on one card. */
private fun LazyListScope.section(section: SettingsSection, sections: SettingsSections, first: Boolean = false, rows: @Composable () -> Unit) {
    item(key = section.name, contentType = "section") {
        SettingsSectionCard(section, sections, first) { GroupedRows { rows() } }
    }
}

// Sheets

/** A sheet with a few choices, each with a line under it; a choice closes the sheet. */
@Composable
private fun <T> ChoiceSheet(
    @StringRes title: Int,
    @StringRes sentence: Int,
    choices: List<T>,
    selected: T,
    label: (T) -> Int,
    detail: (T) -> Int,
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
private fun OptionsSheet(@StringRes title: Int, @StringRes sentence: Int, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    LyrifySheet(
        onDismiss = onDismiss,
        footer = { LyrifyButton(stringResource(R.string.settings_done), onClick = onDismiss, kind = ButtonKind.SECONDARY, modifier = Modifier.fillMaxWidth()) },
    ) {
        SheetHead(title, sentence)
        content()
    }
}

@Composable
private fun SheetHead(@StringRes title: Int, @StringRes sentence: Int) {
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

@get:StringRes
private val ThemeChoice.label: Int
    get() = when (this) {
        ThemeChoice.SYSTEM -> R.string.set_theme_system
        ThemeChoice.LIGHT -> R.string.set_theme_light
        ThemeChoice.DARK -> R.string.set_theme_dark
    }

@get:StringRes
private val ThemeChoice.detail: Int
    get() = when (this) {
        ThemeChoice.SYSTEM -> R.string.set_theme_system_detail
        ThemeChoice.LIGHT -> R.string.set_theme_light_detail
        ThemeChoice.DARK -> R.string.set_theme_dark_detail
    }

private val RememberPlace.label: Int
    get() = when (this) {
        RememberPlace.LONG_SONGS -> R.string.set_remember_long
        RememberPlace.ALL_SONGS -> R.string.set_remember_all
        RememberPlace.OFF -> R.string.set_remember_off
    }

private val RememberPlace.detail: Int
    get() = when (this) {
        RememberPlace.LONG_SONGS -> R.string.set_remember_long_detail
        RememberPlace.ALL_SONGS -> R.string.set_remember_all_detail
        RememberPlace.OFF -> R.string.set_remember_off_detail
    }

private val Levelling.label: Int
    get() = when (this) {
        Levelling.OFF -> R.string.set_levelling_off
        Levelling.AUTO -> R.string.set_levelling_auto
        Levelling.SONG -> R.string.set_levelling_song
        Levelling.ALBUM -> R.string.set_levelling_album
    }

private val Levelling.detail: Int
    get() = when (this) {
        Levelling.OFF -> R.string.set_levelling_off_detail
        Levelling.AUTO -> R.string.set_levelling_auto_detail
        Levelling.SONG -> R.string.set_levelling_song_detail
        Levelling.ALBUM -> R.string.set_levelling_album_detail
    }

private val NotificationButtons.label: Int
    get() = when (this) {
        NotificationButtons.FAVOURITE -> R.string.set_nbtn_favourite
        NotificationButtons.SHUFFLE_REPEAT -> R.string.set_nbtn_shuffle
    }

private val NotificationButtons.detail: Int
    get() = when (this) {
        NotificationButtons.FAVOURITE -> R.string.set_nbtn_favourite_detail
        NotificationButtons.SHUFFLE_REPEAT -> R.string.set_nbtn_shuffle_detail
    }

@Composable
private fun crossfadeText(seconds: Int): String = if (seconds == 0) stringResource(R.string.set_crossfade_off) else stringResource(R.string.set_seconds, seconds)
