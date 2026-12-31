package app.lyrify.ui

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.BuildConfig
import app.lyrify.R
import app.lyrify.addon.AddonInstalls
import app.lyrify.addon.InstallFailure
import app.lyrify.addon.InstallState
import app.lyrify.addon.KjbAddons
import app.lyrify.cast.TvLog
import app.lyrify.crash.CrashEntry
import app.lyrify.crash.CrashLog
import app.lyrify.update.AddonUpdate
import app.lyrify.update.INSTALL_TRIES
import app.lyrify.update.UpdateState
import app.lyrify.update.Updates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Settings > About's update check and crash reports (lane F1): the update sheet, which shows over any screen (MainActivity
// hosts it), the lines of the About rows, and the crash reports sheet. update/Updates.kt and crash/CrashLog.kt do the work.

/** The update sheet whenever the update check has something to show ([UpdateState.Checked.ask]); placed once, over the app. */
@Composable
fun UpdateHost() {
    val context = LocalContext.current
    val checker = remember(context) { Updates.checker(context) }
    val state by checker.state.collectAsStateWithLifecycle()
    val shown = (state as? UpdateState.Checked)?.takeIf { it.ask } ?: return
    UpdateSheet(shown, onDismiss = checker::dismiss, onTryLater = checker::tryLater)
}

/**
 * "Update KJB", a newer KJB with its file: Update downloads, checks and installs it (its progress, the phone's install
 * switch, Android's dialog, or why it failed), and nothing else puts the sheet away (4.3, owner: everyone runs the latest
 * KJB; music plays on under it). After a failed install it says so, and after [INSTALL_TRIES] Try later puts it off for
 * the day ([onTryLater]). "KJB <ver> is out", a release without a file KJB can check, and each add-on's update (the AI,
 * Downloads) when this KJB brings a newer one: Not now, or putting the sheet away, keeps it for Check for updates.
 */
@Composable
internal fun UpdateSheet(checked: UpdateState.Checked, onDismiss: () -> Unit, onTryLater: () -> Unit) {
    val context = LocalContext.current
    val toasts = LocalToasts.current
    val release = checked.release
    val apk = release?.apk
    val installer = apk?.let { remember(context, release.version, it) { Updates.installer(context, release.version, it) } }
    val idle = remember { MutableStateFlow<InstallState>(InstallState.Idle) }
    val install by (installer?.state ?: idle).collectAsStateWithLifecycle()
    // Back from the phone's "Install unknown apps" switch: the installs go on.
    LifecycleResumeEffect(installer, checked.addons) {
        installer?.resume()
        checked.addons.forEach { AddonInstalls.installer(context, it.addon).resume() }
        onPauseOrDispose { }
    }
    val openInstallSettings = { context.startFirst(listOf(AddonInstalls.installSettings(context)), toasts) }
    LyrifySheet(
        onDismiss = onDismiss,
        dismissible = installer == null,
        footer = {
            if (installer == null) {
                LyrifyButton(stringResource(R.string.update_not_now), onClick = onDismiss, kind = ButtonKind.GHOST, modifier = Modifier.fillMaxWidth())
            } else {
                val toSwitch = {
                    installer.toSwitch()
                    openInstallSettings()
                }
                InstallButtons(install, installer::start, installer::cancel, toSwitch, Modifier.fillMaxWidth())
                if (checked.failures >= INSTALL_TRIES && install !is InstallState.Downloading && install !is InstallState.Installing) {
                    LyrifyButton(stringResource(R.string.update_try_later), onClick = onTryLater, kind = ButtonKind.GHOST, modifier = Modifier.fillMaxWidth())
                }
            }
        },
    ) {
        if (release != null) {
            Text(
                if (apk != null) stringResource(R.string.update_forced_title) else stringResource(R.string.update_title, release.version),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                if (apk != null) stringResource(R.string.update_forced_detail, release.version) else stringResource(R.string.update_no_file),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // An install that failed before (another try, or before KJB started again); this try's own failure says why.
            if (checked.failures > 0 && install !is InstallState.Failed) {
                Text(stringResource(R.string.update_failed_before), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            InstallLine(install)
            if (release.notes.isNotBlank()) {
                SectionTitle(stringResource(R.string.update_notes))
                Text(release.notes, style = MaterialTheme.typography.bodyMedium)
            }
        }
        checked.addons.forEachIndexed { i, update -> AddonUpdateSection(update, asHeading = release == null && i == 0, openInstallSettings) }
    }
}

/** One add-on's update in the update sheet: its title (the sheet's heading when it comes first), what happens, and Update. */
@Composable
private fun AddonUpdateSection(update: AddonUpdate, asHeading: Boolean, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val installer = remember(context, update.addon) { AddonInstalls.installer(context, update.addon) }
    val install by installer.state.collectAsStateWithLifecycle()
    val title = addonUpdateTitle(update)
    if (asHeading) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    } else {
        SectionTitle(title)
    }
    val detail = if (update.addon == KjbAddons.DOWNLOADS) R.string.update_dl_detail else R.string.update_addon_detail
    Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    InstallLine(install)
    InstallButtons(install, installer::start, installer::cancel, onOpenSettings, compact = true)
}

/** "AI add-on 3.0.1" or "Downloads add-on 3.0.1". */
@Composable
private fun addonUpdateTitle(update: AddonUpdate): String =
    stringResource(if (update.addon == KjbAddons.DOWNLOADS) R.string.update_dl_title else R.string.update_addon_title, update.version)

/** What an install is doing, under its title; nothing while it waits for a tap. */
@Composable
internal fun InstallLine(install: InstallState) {
    val context = LocalContext.current
    val line = when (install) {
        InstallState.Idle -> return
        is InstallState.Downloading -> stringResource(
            R.string.update_downloading,
            Formatter.formatShortFileSize(context, install.doneBytes),
            Formatter.formatShortFileSize(context, install.totalBytes),
        )
        InstallState.NeedsPermission -> stringResource(R.string.update_allow_detail)
        is InstallState.Installing -> stringResource(R.string.update_confirm)
        is InstallState.Failed -> stringResource(
            when (install.reason) {
                InstallFailure.NOT_PUBLISHED -> R.string.update_failed_not_published
                InstallFailure.NETWORK -> R.string.update_failed_network
                InstallFailure.NO_ROOM -> R.string.tags_no_space
                InstallFailure.DOWNLOAD -> R.string.update_failed_download
                InstallFailure.NOT_KJBS -> R.string.update_failed_not_kjbs
                InstallFailure.INSTALL -> R.string.update_failed_install
            },
        )
    }
    val failed = install is InstallState.Failed
    Text(line, style = MaterialTheme.typography.bodyMedium, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
}

/** An install's button: Update ([onStart]; Try again after a failure), Cancel it while it downloads, or open the phone's install switch. */
@Composable
private fun InstallButtons(
    install: InstallState,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    when (install) {
        InstallState.Idle -> LyrifyButton(stringResource(R.string.update_action), onClick = onStart, modifier = modifier, compact = compact)
        is InstallState.Failed -> LyrifyButton(stringResource(R.string.update_try_again), onClick = onStart, modifier = modifier, compact = compact)
        InstallState.NeedsPermission -> {
            LyrifyButton(stringResource(R.string.update_open_settings), onClick = onOpenSettings, modifier = modifier, compact = compact)
            LyrifyButton(stringResource(R.string.update_cancel), onClick = onCancel, kind = ButtonKind.GHOST, modifier = modifier, compact = compact)
        }
        is InstallState.Downloading ->
            LyrifyButton(stringResource(R.string.update_cancel), onClick = onCancel, kind = ButtonKind.SECONDARY, modifier = modifier, compact = compact)
        // Android's own dialog is the one way to stop a committed install; Try again asks for it again, KJB back in front.
        is InstallState.Installing ->
            if (install.unanswered) LyrifyButton(stringResource(R.string.update_try_again), onClick = onStart, modifier = modifier, compact = compact)
    }
}

/** Settings > About > Check for updates' line: where the update check stands. */
@Composable
fun updateLine(state: UpdateState): String = when (state) {
    UpdateState.Idle -> stringResource(R.string.update_line_idle)
    UpdateState.Checking -> stringResource(R.string.update_line_checking)
    UpdateState.Failed -> stringResource(R.string.update_line_failed)
    is UpdateState.Checked -> when {
        state.release != null -> stringResource(R.string.update_title, state.release.version)
        state.addons.isNotEmpty() -> addonUpdateTitle(state.addons.first())
        else -> stringResource(R.string.update_line_latest, BuildConfig.VERSION_NAME)
    }
}

/** Check for updates: asks GitHub at once; an offer shows in the update sheet, else a toast says KJB is up to date, or no answer came. */
@Composable
fun rememberCheckNow(): () -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    return remember(context, toasts) {
        {
            scope.launch {
                when (val checked = Updates.checker(context).checkNow()) {
                    UpdateState.Failed -> toasts.say(resources, R.string.update_check_failed)
                    is UpdateState.Checked -> if (!checked.ask) toasts.say(resources, R.string.update_up_to_date)
                    else -> Unit
                }
            }
        }
    }
}

/** How often Clear was done: what shows the reports reads them again, though their sheet has closed meanwhile. */
private var clears by mutableIntStateOf(0)

/** Settings > About > Crash reports' line: how many are kept, or that only the log of a TV is, read again whenever [refresh] changes and after Clear. */
@Composable
fun crashLine(refresh: Any?): String {
    val context = LocalContext.current
    val kept by produceState(0 to false, refresh, clears) { value = withContext(Dispatchers.IO) { CrashLog.store(context).list().size to TvLog.of(context).text().isNotEmpty() } }
    val (count, tv) = kept
    return if (count > 0) pluralStringResource(R.plurals.crashes_kept, count, count) else stringResource(if (tv) R.string.crashes_none_tv else R.string.crashes_none)
}

/** The crash reports sheet's steps: the list, one crash, and the log of a TV session. */
private sealed interface CrashStep {
    data object List : CrashStep

    data class One(val entry: CrashEntry) : CrashStep

    data object Tv : CrashStep
}

/**
 * Settings > About > Crash reports: the crashes kept on the phone (when, the KJB version, the exception), one crash's
 * whole report with Share (only then does it leave the phone, where the user sends it), and Clear. Once music played on a
 * TV, what is kept of that ([TvLog]) too, shown and shared the same way.
 */
@Composable
fun CrashReportsSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { CrashLog.store(context) }
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<CrashStep>(CrashStep.List) }
    var clearing by remember { mutableStateOf(false) }
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val tvLog = remember(context) { TvLog.of(context) }
    // Read together, so what is shown is all there is.
    val kept by produceState<Pair<List<CrashEntry>, String>?>(null, clears) { value = withContext(Dispatchers.IO) { store.list() to tvLog.text() } }
    val entries = kept?.first
    val tv = kept?.second.orEmpty()
    SheetFlow(step, onDismiss) { at ->
        when (at) {
            CrashStep.List -> CrashList(entries, tv.isNotEmpty(), onOpen = { step = CrashStep.One(it) }, onTv = { step = CrashStep.Tv }, onClear = { clearing = true }, onDismiss = onDismiss)
            is CrashStep.One -> {
                val text by produceState<String?>(null, at.entry) { value = withContext(Dispatchers.IO) { store.read(at.entry.id) } }
                CrashOne(at.entry.headline.substringAfterLast('.'), stringResource(R.string.crashes_row, crashTime(context, at.entry.at), at.entry.app), text, CRASH_SUBJECT, onBack = { step = CrashStep.List }, onDismiss = onDismiss)
            }
            CrashStep.Tv -> CrashOne(stringResource(R.string.crashes_tv), stringResource(R.string.crashes_tv_line), tv, TV_LOG_SUBJECT, onBack = { step = CrashStep.List }, onDismiss = onDismiss)
        }
    }
    if (clearing) {
        ConfirmDialog(
            title = stringResource(if (tv.isEmpty()) R.string.crashes_clear_title else R.string.crashes_clear_title_tv),
            confirm = stringResource(R.string.crashes_clear),
            dismiss = stringResource(R.string.update_cancel),
            onConfirm = {
                clearing = false
                scope.launch {
                    // Both, though the sheet is closed meanwhile.
                    withContext(NonCancellable) {
                        withContext(Dispatchers.IO) { store.clear() }
                        val cleared = tvLog.clear()
                        clears++
                        if (!cleared) toasts.show(Toast(resources.getString(R.string.crashes_clear_failed), R.drawable.ic_error, Tone.ERROR))
                    }
                }
            },
            onDismiss = { clearing = false },
        )
    }
}

@Composable
private fun CrashList(entries: List<CrashEntry>?, tv: Boolean, onOpen: (CrashEntry) -> Unit, onTv: () -> Unit, onClear: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    LyrifySheet(
        onDismiss = onDismiss,
        footer = if (entries.isNullOrEmpty() && !tv) {
            null
        } else {
            { LyrifyButton(stringResource(R.string.crashes_clear), onClick = onClear, kind = ButtonKind.DESTRUCTIVE, modifier = Modifier.fillMaxWidth()) }
        },
    ) {
        Text(stringResource(R.string.set_crashes), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.crashes_sentence), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        when {
            entries == null -> Unit
            entries.isEmpty() -> Text(stringResource(R.string.crashes_empty), style = MaterialTheme.typography.bodyLarge)
            else -> GroupedRows {
                entries.forEachIndexed { index, entry ->
                    GroupedRow(
                        R.drawable.ic_error,
                        entry.headline.substringAfterLast('.').ifEmpty { stringResource(R.string.set_crashes) },
                        tile = MaterialTheme.colorScheme.surfaceContainerHighest,
                        onTile = MaterialTheme.colorScheme.onSurfaceVariant,
                        first = index == 0,
                        supporting = { Text(stringResource(R.string.crashes_row, crashTime(context, entry.at), entry.app)) },
                        onClick = { onOpen(entry) },
                        trailing = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.size(20.dp)) },
                    )
                }
            }
        }
        if (tv) GroupedRows {
            GroupedRow(
                R.drawable.ic_tv,
                stringResource(R.string.crashes_tv),
                tile = MaterialTheme.colorScheme.surfaceContainerHighest,
                onTile = MaterialTheme.colorScheme.onSurfaceVariant,
                first = true,
                supporting = { Text(stringResource(R.string.crashes_tv_line)) },
                onClick = onTv,
                trailing = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.size(20.dp)) },
            )
        }
    }
}

/** One crash, or the log of a TV session: its [title] and [line], its whole [text] once read, and Share with [subject]. */
@Composable
private fun CrashOne(title: String, line: String, text: String?, subject: String, onBack: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val share = { report: String ->
        if (shareCrashReport(context, report, subject) != Shared.Opened) {
            scope.launch { toasts.show(Toast(resources.getString(R.string.crashes_share_failed), R.drawable.ic_error, Tone.ERROR)) }
        }
    }
    LyrifySheet(
        onDismiss = onDismiss,
        room = false,
        footer = {
            LyrifyButton(stringResource(R.string.crashes_share), onClick = { text?.let(share) }, enabled = text != null, modifier = Modifier.fillMaxWidth())
            LyrifyButton(stringResource(R.string.crashes_back), onClick = onBack, kind = ButtonKind.GHOST, modifier = Modifier.fillMaxWidth())
        },
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer {
            Text(text.orEmpty(), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
        }
    }
}

/** When a crash happened, in the phone's own date and time format. */
private fun crashTime(context: Context, at: Long): String =
    DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
