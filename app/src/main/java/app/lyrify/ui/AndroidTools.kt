package app.lyrify.ui

import android.text.format.Formatter
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.addon.AddonState
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.dupes.TrashedSong
import app.lyrify.overnight.NightStatus
import kotlinx.coroutines.launch

/**
 * The status of a row only Android has, in :app's words: a string, a plural with its count, a plural with its count and a
 * size ("3 songs · 24 MB"), or the AI tile's value and label.
 */
sealed interface ToolLine : RowLine {
    data class Text(@StringRes val res: Int) : ToolLine

    data class Count(@PluralsRes val res: Int, val count: Int) : ToolLine

    data class CountBytes(@PluralsRes val res: Int, val count: Int, val bytes: Long) : ToolLine

    data class Ai(val value: TileValue, @StringRes val label: Int) : ToolLine

    @Composable
    override fun text(): String = when (this) {
        is Text -> stringResource(res)
        is Count -> pluralStringResource(res, count, count)
        is CountBytes -> pluralStringResource(res, count, count, Formatter.formatShortFileSize(LocalContext.current, bytes))
        is Ai -> stringResource(R.string.tools_ai_line, tileText(value), stringResource(label))
    }
}

/**
 * The rows of Tools for what each feature says now: [checks] songs to check, Duplicates' [dupes] view and [dupesBadge]
 * groups not opened yet, the songs in the phone's [trash] ([trashSongs]; null until read), [tones] made, the
 * [bookmarks] kept (null until read), Covers & tags' line and badge ([coversTags], from its milestone), the AI's state
 * with [aiWaiting] songs waiting for it (null: not counted yet), and Huddle's line and badge ([huddle], [huddleEntry]). On a phone the AI does
 * not run on there is no AI row at all, no dead button (the AI add-on design).
 */
fun toolRows(
    checks: Int,
    dupes: DupesView,
    dupesBadge: Int,
    tones: Int,
    coversTags: EntryRow?,
    ai: AiState,
    aiWaiting: Int?,
    downloads: EntryRow? = null,
    trash: List<TrashedSong>? = null,
    bookmarks: Int? = null,
    huddle: EntryRow? = null,
): List<ToolRow> = listOfNotNull(
    ToolRow(Tool.CHECK, if (checks > 0) ToolLine.Count(R.plurals.tools_check, checks) else ToolLine.Text(R.string.tools_check_none), badge = checks.takeIf { it > 0 }),
    ToolRow(Tool.DUPLICATES, dupesLine(dupes), badge = dupesBadge.takeIf { it > 0 }),
    ToolRow(Tool.TRASH, trashLine(trash)),
    ToolRow(Tool.TONES, if (tones > 0) ToolLine.Count(R.plurals.tools_tones, tones) else ToolLine.Text(R.string.tools_tones_none)),
    ToolRow(Tool.BOOKMARKS, bookmarks?.let { if (it > 0) ToolLine.Count(R.plurals.tools_bookmarks, it) else ToolLine.Text(R.string.tools_bookmarks_none) }),
    ToolRow(Tool.COVERS_TAGS, coversTags?.line, badge = coversTags?.badge),
    ToolRow(Tool.DOWNLOADS, downloads?.line, badge = downloads?.badge),
    ToolRow(Tool.AI, aiLine(ai, aiWaiting), dot = aiAttention(ai, aiWaiting)).takeIf { ai.supported },
    ToolRow(Tool.INSIGHTS, ToolLine.Text(R.string.insights_tool_line)),
    ToolRow(Tool.HUDDLE, huddle?.line, badge = huddle?.badge),
    ToolRow(Tool.SETTINGS, null),
)

/** Nothing while Duplicates loads; else whether it was scanned, is scanning, or how many groups it found. */
private fun dupesLine(dupes: DupesView): ToolLine? = when (dupes) {
    DupesView.Loading -> null
    DupesView.FirstScan -> ToolLine.Text(R.string.tools_dupes_not_scanned)
    DupesView.Failed -> ToolLine.Text(R.string.tools_dupes_failed)
    is DupesView.Scanning -> ToolLine.Text(R.string.tools_dupes_scanning)
    is DupesView.Results -> dupes.results.groups.size.let { if (it > 0) ToolLine.Count(R.plurals.dupes_groups, it) else ToolLine.Text(R.string.tools_dupes_none) }
}

/**
 * Get AI or its update, off, all done, or what the Companion Now tile would say ("12/40 · AI tonight"); nothing until the
 * songs [waiting] are counted.
 */
private fun aiLine(ai: AiState, waiting: Int?): ToolLine? {
    val tile = aiTile(ai, waiting)
    val night = ai.night(waiting)
    return when {
        ai.addon == AddonState.Missing || ai.addon == AddonState.Untrusted -> ToolLine.Text(R.string.ai_addon_get)
        ai.addon is AddonState.Outdated -> ToolLine.Text(R.string.tools_ai_update)
        night == NightStatus.Counting -> null
        tile == null -> ToolLine.Text(R.string.tools_ai_off)
        night == NightStatus.AllDone -> ToolLine.Text(R.string.ai_all_done)
        else -> ToolLine.Ai(tile.value, tile.label)
    }
}

// The screens

/**
 * Tools on Android: over the rows, the banners say when the song list can't be read or KJB can't see the music app, and
 * while lookups failed, "Retry" is here too, whatever plays (2.0 had it on its Now tab).
 */
@Composable
fun AndroidToolsScreen(rows: List<ToolRow>, onOpen: (Page) -> Unit) {
    val lyrics = LocalLyrics.current
    val failed = remember(lyrics.ledger) { lyrics.ledger.counts()[LyricsStatus.ERROR] ?: 0 }
    val dupes = rememberDuplicates()
    // Trash's line: what the phone's trash holds now, whichever app moved songs there.
    LaunchedEffect(dupes) { dupes.refreshTrashed() }
    val reduced = LocalReducedMotion.current
    ToolsScreen(rows, onOpen) {
        item(key = "banners", contentType = "banners") { LyricsBanners(lyrics, Modifier.padding(start = ScreenPadding, end = ScreenPadding, bottom = 12.dp)) }
        if (failed > 0) {
            item(key = "retry", contentType = "retry") {
                LyrifyCard(rowMotion(reduced).fillMaxWidth().padding(start = ScreenPadding, end = ScreenPadding, bottom = 16.dp)) {
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { RetryRow(failed, lyrics.retrying, canRetry = lyrics.connected, lyrics.onRetryFailed) }
                }
            }
        }
    }
}

/** Tools > Duplicates: its own top bar with a back arrow over the 2.0 screen. */
@Composable
fun DuplicatesPage(onBack: () -> Unit) {
    PageFrame(topBar = { under, backdrop -> DuplicatesTopBar(under, backdrop, onBack) }) { padding ->
        DuplicatesScreen(contentPadding = padding, toasts = LocalToasts.current)
    }
}

/** Tools > Tones: its own top bar with a back arrow over the 2.0 screen. */
@Composable
fun TonesPage(ledger: LedgerState, onBack: () -> Unit) {
    PageFrame(topBar = { under, backdrop -> TonesTopBar(under, backdrop, onBack) }) { padding ->
        TonesScreen(ledger = ledger, contentPadding = padding, toasts = LocalToasts.current)
    }
}

/**
 * Tools > AI lyrics: the 2.0 screen under its top bar (back, How it works, and More options with the Run log). A result
 * opens Library > Songs filtered to it ([onOpenStatus]).
 */
@Composable
fun AiPage(
    state: AiState,
    counts: Map<LyricsStatus, Int>,
    waiting: Int?,
    doneToday: Int,
    actions: AiActions,
    onOpenStatus: (LyricsStatus) -> Unit,
    onBack: () -> Unit,
) {
    val lyrics = LocalLyrics.current
    val scope = rememberCoroutineScope()
    var runLog by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    PageFrame(
        topBar = { under, backdrop ->
            LyrifyTopBar(
                title = { Text(stringResource(R.string.ai_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                under = under,
                backdrop = backdrop,
                navigation = { ChromeIconButton(R.drawable.ic_arrow_back, stringResource(R.string.check_back), onBack) },
                actions = {
                    ChromeIconButton(R.drawable.ic_info, stringResource(R.string.ai_info_cd), { info = true })
                    if (state.supported) Box {
                        ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.menu_more), { menu = true })
                        LyrifyMenu(expanded = menu, onDismiss = { menu = false }) {
                            MenuRow(
                                stringResource(R.string.menu_run_log),
                                R.drawable.ic_notes,
                                onClick = {
                                    menu = false
                                    scope.launch { runLog = actions.readLog() }
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        AiScreen(
            state = state,
            counts = counts,
            waiting = waiting,
            doneToday = doneToday,
            actions = actions,
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
            onOpenStatus = onOpenStatus,
            banner = { LyricsBanners(lyrics, Modifier.padding(start = ScreenPadding, end = ScreenPadding, bottom = 12.dp), listener = false) },
        )
    }
    runLog?.let { RunLogSheet(it) { runLog = null } }
    if (info) AiInfoSheet { info = false }
}
