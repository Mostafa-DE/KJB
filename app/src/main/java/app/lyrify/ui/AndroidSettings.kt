package app.lyrify.ui

import android.os.Build
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.R
import app.lyrify.audio.EqSound
import app.lyrify.audio.LiveEq
import app.lyrify.models.ModelState
import app.lyrify.player.CampPart
import app.lyrify.player.StartWhenConnected
import app.lyrify.player.connectNames
import app.lyrify.settings.Levelling
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.update.Updates
import org.jetbrains.compose.resources.stringResource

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

/** The sheet open over Settings from a row only Android has. */
private enum class AndroidSettingsSheet { START_WHEN_CONNECTED, CRASHES, WHATS_NEW, START_FRESH }

/**
 * [SettingsScreen] with the sections and rows only Android's KJB has: the [grants] open the phone's own switches, AI lyrics
 * keeps its own switch ([ai], [aiActions]), and [backup] has Backup's actions.
 */
@Composable
fun AndroidSettingsScreen(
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
    val context = LocalContext.current
    var sheet by rememberSaveable { mutableStateOf<AndroidSettingsSheet?>(null) }
    val connect = remember(context) { StartWhenConnected.supported(context) }
    val showWhenLocked = rememberLockSwitch(settings.lyrics.showWhenLocked, onChange)
    val updates by remember(context) { Updates.checker(context).state }.collectAsStateWithLifecycle()
    val checkNow = rememberCheckNow()
    val tour = LocalTour.current
    SettingsScreen(
        settings,
        onChange,
        versionName,
        missing = setOfNotNull(
            SettingItem.AUTOSTART.takeUnless { connect },
            SettingItem.AI_DOWNLOAD.takeUnless { ai.supported },
            SettingItem.TOUR.takeIf { tour == null },
        ),
        onOpen = onOpen,
        section = section,
        phoneSection = { at, sections ->
            when (at) {
                SettingsSection.SUGGESTIONS -> SuggestionsSection(sections, onOpen)
                SettingsSection.LYRICS -> SettingsSectionCard(at, sections) {
                    GroupedRows {
                        GrantRow(SettingItem.NOTIFICATIONS, R.string.set_notifications_detail, grants.access.notifications, R.string.setup_done, R.string.settings_turn_on, grants.onOpenNotificationAccess, first = true)
                        GrantRow(SettingItem.FILES, R.string.settings_files, grants.access.allFiles, R.string.setup_done, R.string.settings_turn_on, grants.onOpenAllFilesAccess)
                        GrantRow(SettingItem.BATTERY, R.string.settings_battery, grants.unrestricted, R.string.settings_unrestricted, R.string.open_app_info, grants.onOpenAppInfo)
                        val locked = settings.lyrics.showWhenLocked
                        SwitchRow(SettingItem.LOCK, stringResource(if (locked) R.string.set_lock_on else R.string.set_lock_off), locked, onSwitch = showWhenLocked)
                    }
                }
                SettingsSection.AI -> SettingsSectionCard(at, sections) {
                    GroupedRows {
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
                }
                SettingsSection.DOWNLOADS -> DownloadsSection(sections, onOpen)
                SettingsSection.BACKUP -> SettingsSectionCard(at, sections) {
                    GroupedRows {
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
                                            LyrifyButton(stringResource(R.string.backup_start_fresh), onClick = { sheet = AndroidSettingsSheet.START_FRESH }, kind = ButtonKind.GHOST, compact = true, contentColor = MaterialTheme.colorScheme.onSurface)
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
                }
                else -> error("Settings draws $at itself")
            }
        },
        phoneRow = { item, first ->
            when (item) {
                SettingItem.AUTOSTART -> ValueRow(item, connectNames(settings.playback.connectDevices) ?: stringResource(R.string.set_autostart_off), first = first) {
                    sheet = AndroidSettingsSheet.START_WHEN_CONNECTED
                }
                // Every KJB widget's look (4.1.1): its theme, and how see-through it is.
                SettingItem.WIDGET -> ValueRow(item, widgetValue(settings.widget)) { onOpen(Page.WidgetSettings()) }
                // Show tour: Settings closes and the tour starts from its first step; setup and the grants stay as they are.
                SettingItem.TOUR -> {
                    val brand = LocalBrandColors.current
                    GroupedRow(
                        SettingItem.TOUR.icon,
                        stringResource(SettingItem.TOUR.title),
                        tile = brand.highlightContainer,
                        onTile = brand.onHighlightContainer,
                        modifier = Modifier.foundMark(SettingItem.TOUR),
                        first = first,
                        supporting = { Text(stringResource(R.string.tour_show_line)) },
                        onClick = {
                            onBack()
                            tour?.start()
                        },
                        trailing = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.size(20.dp)) },
                    )
                }
                // What's new (WhatsNew.kt): every release's cards, the newest first, as after an update.
                SettingItem.WHATS_NEW -> ValueRow(item, stringResource(R.string.whats_new_show_line, RELEASES.first().name), first = first) { sheet = AndroidSettingsSheet.WHATS_NEW }
                // The update check and the crash reports (AboutSheets.kt): nothing leaves the phone but the hourly check's one request.
                SettingItem.UPDATES -> ValueRow(item, updateLine(updates), onClick = checkNow)
                SettingItem.CRASHES -> ValueRow(item, crashLine(sheet)) { sheet = AndroidSettingsSheet.CRASHES }
                SettingItem.OFFLOAD -> {
                    val eq by remember(context) { LiveEq.of(context.applicationContext).sound }.collectAsStateWithLifecycle()
                    val camp by CampPart.live.collectAsStateWithLifecycle()
                    val whyOff = offloadOff(settings, eq, camp)
                    SwitchRow(item, stringResource(whyOff ?: R.string.set_offload_detail), settings.advanced.audioOffload && whyOff == null, enabled = whyOff == null) { on ->
                        onChange { it.copy(advanced = it.advanced.copy(audioOffload = on)) }
                    }
                }
                else -> error("Settings draws $item itself")
            }
        },
        onBack = onBack,
    )

    val close = { sheet = null }
    when (sheet) {
        AndroidSettingsSheet.START_WHEN_CONNECTED -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) StartWhenConnectedSheet(settings.playback.connectDevices, close)
        AndroidSettingsSheet.CRASHES -> CrashReportsSheet(close)
        AndroidSettingsSheet.WHATS_NEW -> WhatsNewSheet(RELEASES, close)
        // Start fresh lets rotation delete the backups that still hold the lost data, so it asks first.
        AndroidSettingsSheet.START_FRESH -> ConfirmDialog(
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
