package app.lyrify.ui

import androidx.compose.ui.text.font.FontWeight
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.R
import app.lyrify.audio.EqSound
import app.lyrify.audio.LiveEq
import app.lyrify.models.ModelState
import app.lyrify.player.CampPart
import app.lyrify.player.StartWhenConnected
import app.lyrify.player.connectNames
import app.lyrify.reading.ShelfGraph
import app.lyrify.settings.AdvancedSettings
import app.lyrify.settings.AudioSettings
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.Levelling
import app.lyrify.settings.NotificationButtons
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.ReceivedSongs
import app.lyrify.settings.RememberPlace
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.settings.ThemeChoice
import app.lyrify.update.Updates

/**
 * Settings > Backup's actions; milestone B2 fills them ([rememberBackupActions] in BackupScreens.kt), lane IM1 Import from
 * app. [lost]: a store started over without the user's data (a started-over note), so Backup shows Restore and
 * [startFresh].
 */
@Immutable
data class BackupActions(
    val backUpNow: () -> Unit,
    val restore: () -> Unit,
    val setAutomatic: (Boolean) -> Unit,
    val importFromApp: () -> Unit,
    val lost: Boolean,
    val startFresh: () -> Unit,
)

/** The phone's grants Settings shows, and where each is switched on. */
@Immutable
data class Grants(
    val access: Access,
    val unrestricted: Boolean,
    val onOpenNotificationAccess: () -> Unit,
    val onOpenAllFilesAccess: () -> Unit,
    val onOpenAppInfo: () -> Unit,
)

/** The sheet open over Settings. */
private enum class SettingsSheet { REMEMBER, PLAY_SHARE, SKIPS, LEVELLING, CROSSFADE, NOTIFICATION_BUTTONS, BOOST, START_WHEN_CONNECTED, THEME, CRASHES, WHATS_NEW, SONG_REQUESTS, RECEIVED, START_FRESH }

/**
 * Tools > Settings: every option in its section (Playback, Library, Display, Lyrics, AI, Downloads, Backup, About), each
 * opened and closed by its title ([SettingsSection]), engine detail under a collapsed Advanced. Each row stores its value
 * in [settings] through [onChange], also for features still to come; the grants open the phone's own switches; AI lyrics
 * keeps its own switch ([ai], [aiActions]). A link into a [section] opens it and starts there. The search box under the
 * top bar (item 90) lists the rows its words find ([findSettings]); a tap goes to one, its section or Advanced opened,
 * and lights it up ([foundMark]), or opens the page of Settings it is on.
 */
@Composable
fun SettingsScreen(
    settings: Settings,
    onChange: ((Settings) -> Settings) -> Unit,
    grants: Grants,
    ai: AiState,
    aiActions: AiActions,
    backup: BackupActions,
    versionName: String,
    onOpen: (Page) -> Unit,
    section: SettingsSection? = null,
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
    // Each section is one item, in SettingsSection's order: a link starts at its section.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = section?.ordinal ?: 0)
    // The link again while this page is on top: its section opens again (the user may have closed it) and the list goes there.
    val opened = LocalNavigator.current.opened
    LaunchedEffect(opened) {
        if (section != null && opened.page == Page.Settings(section)) {
            shownHere = shownHere + (section to true)
            list.scrollToItem(section.ordinal)
        }
    }
    val playback = settings.playback
    val library = settings.library
    val context = LocalContext.current
    val connect = remember(context) { StartWhenConnected.supported(context) }
    fun setPlayback(change: (PlaybackSettings) -> PlaybackSettings) = onChange { it.copy(playback = change(it.playback)) }
    fun setAudio(change: (AudioSettings) -> AudioSettings) = onChange { it.copy(audio = change(it.audio)) }
    fun setAdvanced(change: (AdvancedSettings) -> AdvancedSettings) = onChange { it.copy(advanced = change(it.advanced)) }
    val showWhenLocked = rememberLockSwitch(settings.lyrics.showWhenLocked, onChange)
    val updates by remember(context) { Updates.checker(context).state }.collectAsStateWithLifecycle()
    val checkNow = rememberCheckNow()
    val tour = LocalTour.current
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
            // The rows this phone shows, as they read.
            val shown = SettingItem.entries.filter {
                when (it) {
                    SettingItem.AUTOSTART -> connect
                    SettingItem.AI_DOWNLOAD -> ai.supported
                    SettingItem.TOUR -> tour != null
                    SettingItem.WEEKLY_DAY, SettingItem.WEEKLY_NOTIFY -> settings.suggestions.weeklyMix
                    SettingItem.BOOST -> settings.audio.levelling != Levelling.OFF
                    SettingItem.ALBUMS_GAPLESS -> settings.audio.crossfadeSeconds > 0
                    else -> true
                }
            }
            SettingsResults(words, shown, padding, ::go)
            return@Scaffold
        }
        // A row search went to: the list goes to its section (or Advanced, after the sections), and the row comes into
        // view and lights up once its section has opened round it.
        LaunchedEffect(found) { found?.let { list.scrollToItem(it.item.section?.ordinal ?: SettingsSection.entries.size) } }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            section(SettingsSection.PLAYBACK, sections, first = true) {
                ValueRow(SettingItem.REMEMBER, stringResource(playback.rememberPlace.label), first = true) { sheet = SettingsSheet.REMEMBER }
                SwitchRow(SettingItem.HEADSET, stringResource(R.string.set_headset_detail), playback.headsetButtons) { on -> setPlayback { it.copy(headsetButtons = on) } }
                if (connect) {
                    ValueRow(SettingItem.AUTOSTART, connectNames(playback.connectDevices) ?: stringResource(R.string.set_autostart_off)) {
                        sheet = SettingsSheet.START_WHEN_CONNECTED
                    }
                }
                SwitchRow(SettingItem.CLIPS, stringResource(R.string.set_clips_detail), playback.skipShortClips) { on -> setPlayback { it.copy(skipShortClips = on) } }
                ValueRow(SettingItem.PLAY_SHARE, stringResource(R.string.set_playpct_value, playback.countPlayAfterPercent)) { sheet = SettingsSheet.PLAY_SHARE }
                ValueRow(SettingItem.SKIPS, stringResource(R.string.set_skips_value, playback.skipBackSeconds, playback.skipForwardSeconds)) { sheet = SettingsSheet.SKIPS }
                ValueRow(SettingItem.LEVELLING, stringResource(settings.audio.levelling.label)) { sheet = SettingsSheet.LEVELLING }
                ValueRow(SettingItem.CROSSFADE, crossfadeText(settings.audio.crossfadeSeconds)) { sheet = SettingsSheet.CROSSFADE }
            }
            suggestionSettings(sections, onOpen)
            section(SettingsSection.LIBRARY, sections) {
                val shown = library.tabs.count { it.shown }
                ValueRow(SettingItem.TABS, pluralStringResource(R.plurals.set_tabs_value, shown, shown), first = true) { onOpen(Page.LibraryTabs) }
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
                SwitchRow(SettingItem.SIMILAR, stringResource(R.string.set_similar_detail), library.findSimilarOnline) { on ->
                    onChange { it.copy(library = it.library.copy(findSimilarOnline = on)) }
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
                // Every KJB widget's look (4.1.1): its theme, and how see-through it is.
                ValueRow(SettingItem.WIDGET, widgetValue(settings.widget)) { onOpen(Page.WidgetSettings()) }
            }
            section(SettingsSection.LYRICS, sections) {
                GrantRow(SettingItem.NOTIFICATIONS, R.string.set_notifications_detail, grants.access.notifications, R.string.setup_done, R.string.settings_turn_on, grants.onOpenNotificationAccess, first = true)
                GrantRow(SettingItem.FILES, R.string.settings_files, grants.access.allFiles, R.string.setup_done, R.string.settings_turn_on, grants.onOpenAllFilesAccess)
                GrantRow(SettingItem.BATTERY, R.string.settings_battery, grants.unrestricted, R.string.settings_unrestricted, R.string.open_app_info, grants.onOpenAppInfo)
                val locked = settings.lyrics.showWhenLocked
                SwitchRow(SettingItem.LOCK, stringResource(if (locked) R.string.set_lock_on else R.string.set_lock_off), locked, onSwitch = showWhenLocked)
            }
            section(SettingsSection.AI, sections) {
                SwitchRow(
                    SettingItem.AI,
                    if (ai.supported) null else stringResource(if (ai.chip == null) R.string.tools_ai_no_chip else R.string.tools_ai_update),
                    ai.enabled,
                    enabled = ai.supported && !ai.stopping,
                    first = true,
                    onSwitch = aiActions.onSwitch,
                )
                if (ai.supported) ValueRow(SettingItem.AI_DOWNLOAD, aiDownloadText(ai.models)) { onOpen(Page.Ai) }
            }
            downloadsSettings(sections, onOpen)
            section(SettingsSection.HUDDLE, sections) {
                // Huddle's song files follow the switch (huddle/HuddleGraph.kt): the downloads still to come move to it.
                val wifiOnly = settings.huddle.wifiOnly
                SwitchRow(SettingItem.HUDDLE_WIFI, stringResource(if (wifiOnly) R.string.set_huddle_wifi_on else R.string.set_huddle_wifi_off), wifiOnly, first = true) { on ->
                    onChange { it.copy(huddle = it.huddle.copy(wifiOnly = on)) }
                }
                // A friend's song file: Listen first, Always keep, or left on the server for its Download (fx13).
                ValueRow(
                    SettingItem.HUDDLE_RECEIVED,
                    stringResource(
                        when (settings.huddle.received) {
                            ReceivedSongs.LISTEN_FIRST -> R.string.set_huddle_listen_first
                            ReceivedSongs.ALWAYS_KEEP -> R.string.set_huddle_always_keep
                            ReceivedSongs.ASK_FIRST -> R.string.set_huddle_ask_download
                        },
                    ),
                ) { sheet = SettingsSheet.RECEIVED }
                // A friend's open Camp (cm1): a notification, or only its card in KJB (the default).
                val openCamps = settings.huddle.openCamps
                SwitchRow(SettingItem.HUDDLE_OPEN_CAMPS, stringResource(if (openCamps) R.string.set_huddle_open_camps_on else R.string.set_huddle_open_camps_off), openCamps) { on ->
                    onChange { it.copy(huddle = it.huddle.copy(openCamps = on)) }
                }
                // A friend's "Get <name>'s copy" (item 140): Ask me, a notification and an ask on the Huddle page first, or
                // Send automatically (fx13).
                ValueRow(SettingItem.HUDDLE_ASK, stringResource(if (settings.huddle.askFirst) R.string.set_huddle_ask_me else R.string.set_huddle_ask_auto)) { sheet = SettingsSheet.SONG_REQUESTS }
            }
            section(SettingsSection.BACKUP, sections) {
                // Data a store could not read: older backups are kept until a restore brings it back or the user starts fresh.
                if (backup.lost) {
                    GroupedRow(
                        R.drawable.ic_error,
                        stringResource(R.string.backup_lost_title),
                        tile = MaterialTheme.colorScheme.errorContainer,
                        onTile = MaterialTheme.colorScheme.onErrorContainer,
                        first = true,
                        supporting = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.backup_lost_line))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                                    LyrifyButton(stringResource(R.string.backup_start_fresh), onClick = { sheet = SettingsSheet.START_FRESH }, kind = ButtonKind.GHOST, compact = true, contentColor = MaterialTheme.colorScheme.onSurface)
                                    LyrifyButton(stringResource(R.string.restore_button), onClick = backup.restore, kind = ButtonKind.SECONDARY, compact = true)
                                }
                            }
                        },
                    )
                }
                ActionRow(SettingItem.BACKUP_NOW, first = !backup.lost, onClick = backup.backUpNow)
                ActionRow(SettingItem.RESTORE, onClick = backup.restore)
                ValueRow(SettingItem.IMPORT, stringResource(R.string.import_row_detail), onClick = backup.importFromApp)
                SwitchRow(SettingItem.AUTO_BACKUP, stringResource(R.string.set_auto_backup_detail), settings.backup.automatic, onSwitch = backup.setAutomatic)
            }
            section(SettingsSection.ABOUT, sections) {
                // Show tour: Settings closes and the tour starts from its first step; setup and the grants stay as they are.
                if (tour != null) {
                    val brand = LocalBrandColors.current
                    GroupedRow(
                        SettingItem.TOUR.icon,
                        stringResource(SettingItem.TOUR.title),
                        tile = brand.highlightContainer,
                        onTile = brand.onHighlightContainer,
                        modifier = Modifier.foundMark(SettingItem.TOUR),
                        first = true,
                        supporting = { Text(stringResource(R.string.tour_show_line)) },
                        onClick = {
                            onBack()
                            tour.start()
                        },
                        trailing = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.size(20.dp)) },
                    )
                }
                // What's new (WhatsNew.kt): every release's cards, the newest first, as after an update.
                ValueRow(SettingItem.WHATS_NEW, stringResource(R.string.whats_new_show_line, RELEASES.first().name), first = tour == null) { sheet = SettingsSheet.WHATS_NEW }
                // The version beside the app's own mark, the Note arm K on black.
                GroupedRow(R.drawable.ic_brand_k, stringResource(R.string.version_label, versionName), tile = BrandBlack, onTile = Color.Unspecified)
                // The update check and the crash reports (AboutSheets.kt): nothing leaves the phone but the hourly check's one request.
                ValueRow(SettingItem.UPDATES, updateLine(updates), onClick = checkNow)
                ValueRow(SettingItem.CRASHES, crashLine(sheet)) { sheet = SettingsSheet.CRASHES }
                ActionRow(SettingItem.LICENCES) { onOpen(Page.Licences) }
            }
            item(key = "advanced", contentType = "advanced") {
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
                        SwitchRow(SettingItem.GAPLESS, stringResource(R.string.set_gapless_detail), engine.gaplessPlayback) { on -> setAdvanced { it.copy(gaplessPlayback = on) } }
                        val eq by remember(context) { LiveEq.of(context.applicationContext).sound }.collectAsStateWithLifecycle()
                        val camp by CampPart.live.collectAsStateWithLifecycle()
                        val whyOff = offloadOff(settings, eq, camp)
                        SwitchRow(SettingItem.OFFLOAD, stringResource(whyOff ?: R.string.set_offload_detail), engine.audioOffload && whyOff == null, enabled = whyOff == null) { on ->
                            setAdvanced { it.copy(audioOffload = on) }
                        }
                        ValueRow(SettingItem.NOTIFICATION_BUTTONS, stringResource(engine.notificationButtons.label)) { sheet = SettingsSheet.NOTIFICATION_BUTTONS }
                        if (settings.audio.levelling != Levelling.OFF) ValueRow(SettingItem.BOOST, stringResource(R.string.set_boost_value, engine.levellingBoostDb)) { sheet = SettingsSheet.BOOST }
                        if (settings.audio.crossfadeSeconds > 0) SwitchRow(SettingItem.ALBUMS_GAPLESS, stringResource(R.string.set_albums_gapless_detail), engine.keepAlbumsGapless) { on ->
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
        SettingsSheet.START_WHEN_CONNECTED -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) StartWhenConnectedSheet(playback.connectDevices, close)
        SettingsSheet.CRASHES -> CrashReportsSheet(close)
        SettingsSheet.WHATS_NEW -> WhatsNewSheet(RELEASES, close)
        SettingsSheet.SONG_REQUESTS -> ChoiceSheet(
            R.string.set_huddle_ask,
            R.string.set_huddle_ask_sheet,
            listOf(true, false),
            settings.huddle.askFirst,
            { if (it) R.string.set_huddle_ask_me else R.string.set_huddle_ask_auto },
            { if (it) R.string.set_huddle_ask_on else R.string.set_huddle_ask_off },
            close,
        ) { choice -> onChange { it.copy(huddle = it.huddle.copy(askFirst = choice)) } }
        SettingsSheet.RECEIVED -> ChoiceSheet(
            R.string.set_huddle_received,
            R.string.set_huddle_received_sheet,
            ReceivedSongs.entries,
            settings.huddle.received,
            {
                when (it) {
                    ReceivedSongs.LISTEN_FIRST -> R.string.set_huddle_listen_first
                    ReceivedSongs.ALWAYS_KEEP -> R.string.set_huddle_always_keep
                    ReceivedSongs.ASK_FIRST -> R.string.set_huddle_ask_download
                }
            },
            {
                when (it) {
                    ReceivedSongs.LISTEN_FIRST -> R.string.set_huddle_listen_first_text
                    ReceivedSongs.ALWAYS_KEEP -> R.string.set_huddle_always_keep_text
                    ReceivedSongs.ASK_FIRST -> R.string.set_huddle_ask_download_text
                }
            },
            close,
        ) { choice -> onChange { it.copy(huddle = it.huddle.copy(received = choice)) } }
        // Start fresh lets rotation delete the backups that still hold the lost data, so it asks first.
        SettingsSheet.START_FRESH -> ConfirmDialog(
            title = stringResource(R.string.backup_fresh_title),
            confirm = stringResource(R.string.backup_start_fresh),
            dismiss = stringResource(R.string.restore_cancel),
            onConfirm = {
                close()
                backup.startFresh()
            },
            onDismiss = close,
            text = stringResource(R.string.backup_fresh_line),
            icon = R.drawable.ic_error,
        )
        null -> Unit
    }
}

/**
 * Why Audio offload's switch would do nothing now, the first that applies: what keeps
 * [app.lyrify.player.offloadWanted] off besides the switch itself, from the same inputs (Volume levelling, the equalizer
 * [eq] of the output playing, a live [camp]); null when nothing does.
 */
@StringRes
internal fun offloadOff(settings: Settings, eq: EqSound, camp: Boolean): Int? = when {
    settings.audio.levelling != Levelling.OFF -> R.string.set_offload_levelling
    eq.enabled -> R.string.set_offload_eq
    camp -> R.string.set_offload_camp
    else -> null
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
    val shown = shownLibraryTabs(settings.library, rememberLibraryUi()?.library, ShelfGraph.view.collectAsStateWithLifecycle().value)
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
                        stringResource(R.string.set_tabs_opens, stringResource(opensOn.label)),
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
                        val name = stringResource(setting.tab.label)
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

/** Settings' sections on this visit: whether each shows its rows ([open]), the row search went to ([found]), and [toggle] for a tap on its title. */
@Stable
internal class SettingsSections(val open: (SettingsSection) -> Boolean, val found: FoundSetting? = null, private val onToggle: (section: SettingsSection, open: Boolean) -> Unit) {
    /** Shows [section]'s rows when they are hidden, else hides them. */
    fun toggle(section: SettingsSection) = onToggle(section, !open(section))
}

/**
 * A section of Settings: its title, which shows or hides [rows] when tapped, its chevron turned up while they show. One
 * TalkBack stop, a heading that says Expanded or Collapsed, with Expand or Collapse as its action. The rows grow in and
 * out, or only fade with reduced motion. The list gives its items no motion of their own, so those below follow the card
 * as it grows instead of easing after it.
 */
@Composable
internal fun SettingsSectionCard(section: SettingsSection, sections: SettingsSections, first: Boolean = false, rows: @Composable () -> Unit) {
    val open = sections.open(section)
    val reduced = LocalReducedMotion.current
    val colors = MaterialTheme.colorScheme
    val turn by animateFloatAsState(if (open) 180f else 0f, motion(tween(Motion.SETTLE_MS, easing = Motion.Standard), reduced), label = "section chevron")
    val state = stringResource(if (open) R.string.set_section_expanded else R.string.set_section_collapsed)
    val action = stringResource(if (open) R.string.set_section_collapse else R.string.set_section_expand)
    val toggle = { sections.toggle(section) }
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(start = ScreenPadding, end = ScreenPadding, top = if (first) 0.dp else 6.dp)
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(SectionTitleShape)
                .clickable(onClickLabel = action, role = Role.Button, onClick = toggle)
                .semantics {
                    heading()
                    stateDescription = state
                    if (open) collapse(action) { toggle(); true } else expand(action) { toggle(); true }
                }
                // The title nearer its card than the one above, as a section's title sat before; the chevron in line
                // with the rows' own.
                .padding(start = 4.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
        ) {
            Text(stringResource(section.title), style = SectionLabel, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = turn })
        }
        AnimatedVisibility(open, enter = expandIn(reduced), exit = shrinkOut(reduced)) { CompositionLocalProvider(LocalFoundSetting provides sections.found) { rows() } }
    }
}

private val SectionTitleShape = RoundedCornerShape(12.dp)

@Composable
internal fun neutralTile(): Pair<Color, Color> = MaterialTheme.colorScheme.let { it.surfaceContainerHighest to it.onSurfaceVariant }

/** A row that opens a sheet or a page, with its value under its title. */
@Composable
internal fun ValueRow(item: SettingItem, value: String, first: Boolean = false, onClick: () -> Unit) {
    val (tile, onTile) = neutralTile()
    GroupedRow(
        item.icon,
        stringResource(item.title),
        tile = tile,
        onTile = onTile,
        modifier = Modifier.foundMark(item),
        first = first,
        supporting = { Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        onClick = onClick,
        trailing = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.size(20.dp)) },
    )
}

/** A row with a switch: one TalkBack stop with its name, its line and its state. */
@Composable
internal fun SwitchRow(
    item: SettingItem,
    detail: String?,
    checked: Boolean,
    enabled: Boolean = true,
    first: Boolean = false,
    onSwitch: (Boolean) -> Unit,
) {
    val (tile, onTile) = neutralTile()
    GroupedRow(
        item.icon,
        stringResource(item.title),
        tile = tile,
        onTile = onTile,
        first = first,
        modifier = Modifier.foundMark(item).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onSwitch),
        supporting = detail?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        trailing = { LyrifySwitch(checked, enabled = enabled) },
    )
}

/** A row that does one thing when tapped. */
@Composable
private fun ActionRow(item: SettingItem, first: Boolean = false, onClick: () -> Unit) {
    val (tile, onTile) = neutralTile()
    GroupedRow(item.icon, stringResource(item.title), tile = tile, onTile = onTile, modifier = Modifier.foundMark(item), first = first, onClick = onClick)
}

/** A grant: its icon, title and setting, then [onLabel] with a check while it is on, else a button that opens it. */
@Composable
private fun GrantRow(
    item: SettingItem,
    @StringRes setting: Int,
    on: Boolean,
    @StringRes onLabel: Int,
    @StringRes action: Int,
    onAction: () -> Unit,
    first: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val highlight = LocalBrandColors.current.highlight
    GroupedRow(
        item.icon,
        stringResource(item.title),
        tile = if (on) colors.surfaceContainerHighest else colors.errorContainer,
        onTile = if (on) colors.onSurfaceVariant else colors.onErrorContainer,
        modifier = Modifier.foundMark(item),
        first = first,
        supporting = { Text(stringResource(setting)) },
        trailing = {
            if (on) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = highlight, modifier = Modifier.size(18.dp))
                    Text(stringResource(onLabel), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                }
            } else {
                LyrifyButton(stringResource(action), onClick = onAction, kind = ButtonKind.GHOST, compact = true)
            }
        },
    )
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

/** One choice: its label and line; the chosen one on the brand's container with a check. */
@Composable
internal fun ChoiceRow(label: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val brand = LocalBrandColors.current
    val content = if (selected) brand.onHighlightContainer else colors.onSurface
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) brand.highlightContainer else Color.Transparent)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = content)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = if (selected) content else colors.onSurfaceVariant)
        }
        if (selected) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
    }
}

// Values as words

@get:StringRes
internal val SettingsSection.title: Int
    get() = when (this) {
        SettingsSection.PLAYBACK -> R.string.settings_playback
        SettingsSection.SUGGESTIONS -> R.string.settings_suggestions
        SettingsSection.LIBRARY -> R.string.settings_library
        SettingsSection.DISPLAY -> R.string.settings_display
        SettingsSection.LYRICS -> R.string.settings_lyrics
        SettingsSection.AI -> R.string.settings_ai
        SettingsSection.DOWNLOADS -> R.string.settings_downloads
        SettingsSection.HUDDLE -> R.string.set_huddle
        SettingsSection.BACKUP -> R.string.settings_backup
        SettingsSection.ABOUT -> R.string.settings_about
    }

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

/** A Library tab's name, for Settings and for the Library itself. */
@get:StringRes
val LibraryTab.label: Int
    get() = when (this) {
        LibraryTab.SONGS -> R.string.library_tab_songs
        LibraryTab.ALBUMS -> R.string.library_tab_albums
        LibraryTab.ARTISTS -> R.string.library_tab_artists
        LibraryTab.FOLDERS -> R.string.library_tab_folders
        LibraryTab.PLAYLISTS -> R.string.library_tab_playlists
        LibraryTab.GENRES -> R.string.library_tab_genres
        LibraryTab.BOOKS -> R.string.library_tab_books
    }

@Composable
private fun crossfadeText(seconds: Int): String = if (seconds == 0) stringResource(R.string.set_crossfade_off) else stringResource(R.string.set_seconds, seconds)

/** The AI download's size and state; null states read as not downloaded yet. */
@Composable
private fun aiDownloadText(models: ModelState?): String {
    val context = LocalContext.current
    return when (models) {
        is ModelState.Ready -> stringResource(R.string.ai_models_ready, Formatter.formatShortFileSize(context, models.totalBytes))
        is ModelState.Downloading -> stringResource(R.string.ai_downloading, Formatter.formatShortFileSize(context, models.doneBytes), Formatter.formatShortFileSize(context, models.totalBytes))
        else -> stringResource(R.string.set_ai_not_downloaded)
    }
}
