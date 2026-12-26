@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.PinnableContainer
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Received
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.displayTitle
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.player.Suggested
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.camp_selected_cap
import app.lyrify.sharedui.check_back
import app.lyrify.sharedui.lib_add_all
import app.lyrify.sharedui.lib_all
import app.lyrify.sharedui.lib_leave_selection
import app.lyrify.sharedui.lib_play
import app.lyrify.sharedui.lib_selected
import app.lyrify.sharedui.lib_shuffle
import app.lyrify.sharedui.lib_sort_by
import app.lyrify.sharedui.queue_move
import app.lyrify.sharedui.settings_not_saved
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.roundToInt
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.YearMonth
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * What every Library page reads: the library, the settings, playlists and Favourites, and the ledger's lyrics
 * ([ledgerState], the shell's [LocalLedger]: a ledger write makes no new one, so no page that lists songs is drawn again
 * for it, area council u4). Not the queues: the tap that plays a song makes a new one, and would draw every tab again.
 */
@Stable
class LibraryUi(val state: LibraryState, val settings: Settings, val playlists: PlaylistsState, private val ledgerState: State<LedgerState>) {
    /** Null while the songs are read, or cannot be. */
    val library: Library? get() = (state as? LibraryState.Ready)?.library

    /** The ledger now: what reads it in a composition is drawn again on each write. */
    val ledger: LedgerState get() = ledgerState.value

    private val favourites: Set<String> by lazy { playlists.favouriteSongs.mapTo(HashSet()) { it.path } }

    fun status(song: Song): LyricsStatus? = ledger.entries[song.path]?.status

    /** What the row shows: the title, or the file name under "Show file names". */
    fun title(song: Song): String = displayTitle(song, settings.library)

    fun isFavourite(song: Song): Boolean = song.path in favourites
}

/** The [LibraryUi] of the app's stores; null until the settings are read. */
@Composable
fun rememberLibraryUi(): LibraryUi? {
    val graph = LocalUiGraph.current
    val state by remember(graph) { graph.library }.collectAsStateWithLifecycle()
    val settings by remember(graph) { graph.settings.settings }.collectAsStateWithLifecycle(null)
    val playlists by remember(graph) { graph.playlists.state }.collectAsStateWithLifecycle(PlaylistsState())
    val ledger = LocalLedger.current
    val stored = settings ?: return null
    val read = remember(graph, stored) { stored.copy(library = stored.library.shownWith(graph.features)) }
    return remember(state, read, playlists, ledger) { LibraryUi(state, read, playlists, ledger) }
}

/** The settings now; the defaults while they are read (Insights, Huddle, Suggestions' screens and sheets, full lyrics and "Aa"). */
@Composable
fun rememberSettings(): Settings {
    val graph = LocalUiGraph.current
    val settings by remember(graph) { graph.settings.settings }.collectAsState(Settings())
    return settings
}

/** The app's settings store, for the actions that change settings (Hide, Hide folder, Unhide). */
@Composable
fun rememberSettingsStore(): SettingsStore {
    val graph = LocalUiGraph.current
    return remember(graph) { graph.settings }
}

/** Changes the settings in the background; a change that could not be stored says so. */
@Composable
fun rememberSettingsChange(): ((Settings) -> Settings) -> Unit {
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    return remember(graph, scope) {
        { change -> scope.launch { if (!graph.settings.update(change)) toasts.say(Res.string.settings_not_saved) } }
    }
}

/**
 * The ledger as the shell has it, as a state whose reads are followed: a row reads its own status through it, so a write
 * (one per song a sweep looks up) redraws the rows whose status it changed, never every page that lists songs (area
 * council u4).
 */
val LocalLedger = compositionLocalOf<State<LedgerState>> { error("No ledger: AppShell provides it") }

/**
 * What leads the tab Library opens on ([opensOn]): the month's recap card while it is due ([recap]), and the friends row
 * once there is a friend ([friends]), with Huddle's state and the cards friends sent for the row to draw as they change.
 * Equal while what shows is, so a friend starting a song redraws the row, never the tabs.
 */
@Stable
data class LibraryHead(val opensOn: LibraryTab, val recap: YearMonth?, val friends: Boolean, val huddle: State<HuddleState?>, val inbox: State<List<Received>?>)

/**
 * A row that opens something (a folder, an artist, a playlist, a queue): its tile, title, line and a chevron. One
 * TalkBack stop. With [favourite] a second tap soon after the one that opened it makes that a favourite
 * ([doubleTapFavourite]). A song's row (a friend's play) ends its line with the song's length, [lengthMs]. An empty
 * [sub] keeps the line's room and says nothing (a count still read). No button without [onClick].
 */
@Composable
fun NavRow(
    title: String,
    sub: String?,
    modifier: Modifier = Modifier,
    titleColor: Color = Color.Unspecified,
    description: String? = null,
    lengthMs: Long = 0,
    favourite: FavouriteTarget? = null,
    lead: @Composable () -> Unit,
    trailing: (@Composable () -> Unit)? = { RowChevron() },
    onClick: (() -> Unit)?,
) {
    val words = description ?: listOfNotNull(title, sub?.ifEmpty { null }, lengthWords(lengthMs).ifEmpty { null }).joinToString(", ")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .doubleTapFavourite(favourite)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = words }
            .heightIn(min = 64.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Box(Modifier.clearAndSetSemantics {}) { lead() }
        Column(Modifier.weight(1f).clearAndSetSemantics {}) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor, fontWeight = if (titleColor.isSpecified) FontWeight.SemiBold else null, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    SongLength(lengthMs, Modifier.padding(start = 8.dp))
                }
            }
        }
        trailing?.invoke()
    }
}

/** The chevron at the end of a row that opens something ([NavRow]). */
@Composable
internal fun RowChevron() = Icon(painterOf(glyph(Glyph.CHEVRON_RIGHT)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))

/** An icon on a tinted rounded square, in place of a cover. */
@Composable
fun Tile(
    icon: Int,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    size: Dp = 48.dp,
    corner: Dp = if (size > 64.dp) 28.dp else 14.dp,
) {
    // The prototype's .tile48 (14 dp corners, a 24 dp icon) and its 200 dp hero (28 dp corners, a 72 dp icon), unless a smaller tile says.
    val hero = size > 64.dp
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size).clip(RoundedCornerShape(corner)).background(container)) {
        Icon(painterOf(icon), contentDescription = null, tint = content, modifier = Modifier.size(if (hero) size * 9 / 25 else size / 2))
    }
}

/**
 * Every list's header: the count, Shuffle and Play, then Add all on collection pages ([onAddAll], on a phone with song
 * sheets) and the sort chip ([sort], the order shown), with [besideSort] before it (Most played's Insights button). On a
 * narrow screen the chip drops its word first, then Shuffle, then Play, then the chip goes ([headerFit]), so nothing
 * overlaps or scrolls sideways; [besideSort] always stays.
 */
@Composable
fun ListHeader(
    count: Int,
    noun: String,
    onShuffle: () -> Unit,
    onPlay: () -> Unit,
    songs: Int = count,
    onAddAll: (() -> Unit)? = null,
    sort: String? = null,
    onSort: () -> Unit = {},
    gutter: Dp = ScreenPadding,
    besideSort: @Composable () -> Unit = {},
) {
    val any = songs > 0
    val adds = LocalUiGraph.current.features.songSheets
    SubcomposeLayout(Modifier.fillMaxWidth().padding(horizontal = gutter).heightIn(min = LIST_HEADER_HEIGHT)) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        fun measure(slot: String, content: @Composable () -> Unit) = subcompose(slot, content).map { it.measure(loose) }
        val gap = 8.dp.roundToPx()
        val countPart = measure("count") { CountLabel(count, noun) }
        val plays = listOf(true, false).associateWith { label ->
            measure("play $label") { HeaderButton(glyph(Glyph.PLAY_ARROW_FILL), stringResource(Res.string.lib_play), any, primary = true, label = label, onPlay) }
        }
        val shuffles = listOf(true, false).associateWith { label ->
            measure("shuffle $label") { HeaderButton(glyph(Glyph.SHUFFLE), stringResource(Res.string.lib_shuffle), any, primary = false, label = label, onShuffle) }
        }
        // Nothing to add from an empty list: no "Add all 0 songs".
        val add = onAddAll?.takeIf { any && adds }?.let { onClick -> measure("add") { AddAllButton(songs, onClick) } }.orEmpty()
        val chips = sort?.let { order -> listOf(true, false).associateWith { label -> measure("sort $label") { SortChip(order, label, onSort) } } }
        val beside = measure("beside sort", besideSort)
        fun width(parts: List<androidx.compose.ui.layout.Placeable>) = parts.sumOf { it.width }
        fun widths(parts: Map<Boolean, List<androidx.compose.ui.layout.Placeable>>, before: Int = 0) =
            PartWidth(width(parts.getValue(true)) + before, width(parts.getValue(false)) + before)
        val fixed = width(countPart) + width(add) + gap * (2 + (if (add.isEmpty()) 0 else 1)) + (if (beside.isEmpty()) 0 else width(beside) + gap)
        val fit = headerFit(constraints.maxWidth, fixed, widths(shuffles), widths(plays), chips?.let { widths(it, before = gap) })
        val shuffle = shuffles.getValue(fit.shuffleLabel)
        val play = plays.getValue(fit.playLabel)
        val chip = chips?.takeIf { fit.chip != ChipFit.NONE }?.getValue(fit.chip == ChipFit.LABEL).orEmpty()
        val start = listOf(countPart, shuffle, play, add).filter { it.isNotEmpty() }
        val height = (start + listOf(chip, beside)).flatten().maxOfOrNull { it.height } ?: 0
        val rowHeight = maxOf(height, constraints.minHeight)
        layout(constraints.maxWidth, rowHeight) {
            var x = 0
            start.forEach { parts ->
                parts.forEach { it.placeRelative(x, (rowHeight - it.height) / 2) }
                x += width(parts) + gap
            }
            chip.forEach { it.placeRelative(constraints.maxWidth - it.width, (rowHeight - it.height) / 2) }
            beside.forEach { it.placeRelative(constraints.maxWidth - width(chip) - (if (chip.isEmpty()) 0 else gap) - it.width, (rowHeight - it.height) / 2) }
        }
    }
}

/** The list header's least height. */
@HiddenFromObjC
val LIST_HEADER_HEIGHT = 60.dp

/** A list header part's width in pixels: with its word, and as its icon alone. */
data class PartWidth(val label: Int, val icon: Int) {
    fun of(withLabel: Boolean): Int = if (withLabel) label else icon
}

/** How the sort chip fits: with its word, as its icon, or left out. */
enum class ChipFit { LABEL, ICON, NONE }

/** How the list header fits its width: Shuffle's and Play's words, and the sort chip. */
data class HeaderFit(val shuffleLabel: Boolean, val playLabel: Boolean, val chip: ChipFit)

/**
 * The first way the list header fits [maxWidth]: the sort chip drops its word, then Shuffle, then Play, then the chip
 * goes, so nothing overlaps at 360 dp. [fixed] is what never shrinks (the count, Add all, a button beside the sort, the
 * gaps between the parts); [chip] holds the gap before it, null when the header has no chip.
 */
fun headerFit(maxWidth: Int, fixed: Int, shuffle: PartWidth, play: PartWidth, chip: PartWidth?): HeaderFit {
    val fits = listOf(
        HeaderFit(shuffleLabel = true, playLabel = true, ChipFit.LABEL),
        HeaderFit(shuffleLabel = true, playLabel = true, ChipFit.ICON),
        HeaderFit(shuffleLabel = false, playLabel = true, ChipFit.ICON),
        HeaderFit(shuffleLabel = false, playLabel = false, ChipFit.ICON),
        HeaderFit(shuffleLabel = false, playLabel = false, ChipFit.NONE),
    ).map { if (chip == null) it.copy(chip = ChipFit.NONE) else it }
    fun width(fit: HeaderFit) = fixed + shuffle.of(fit.shuffleLabel) + play.of(fit.playLabel) + when (fit.chip) {
        ChipFit.LABEL -> chip?.label ?: 0
        ChipFit.ICON -> chip?.icon ?: 0
        ChipFit.NONE -> 0
    }
    return fits.firstOrNull { width(it) <= maxWidth } ?: fits.last()
}

/** "1,234" over "songs" ([noun], the caller's plural for [count]), one TalkBack stop. */
@Composable
fun CountLabel(count: Int, noun: String) {
    val number = formatCount(count)
    Column(Modifier.clearAndSetSemantics { contentDescription = "$number $noun" }) {
        Text(number, style = CountNumber.tabular(), maxLines = 1)
        Text(noun, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** Shuffle or Play: a 40 dp capsule with its icon and word ([label]), or the icon alone in a circle; a 48 dp tap. */
@Composable
fun HeaderButton(icon: Int, text: String, enabled: Boolean, primary: Boolean, label: Boolean, onClick: () -> Unit) {
    val chrome = LocalChromeColors.current
    val colors = MaterialTheme.colorScheme
    val fill = when {
        !enabled -> colors.onSurface.copy(alpha = 0.08f)
        primary -> chrome.action
        else -> colors.surfaceContainerHigh
    }
    val content = when {
        !enabled -> colors.onSurface.copy(alpha = 0.38f)
        primary -> chrome.onAction
        else -> colors.onSurface
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = null, onClick = onClick)
            .semantics { contentDescription = text }
            .minimumInteractiveComponentSize()
            .background(fill, CircleShape)
            .heightIn(min = 40.dp)
            .padding(horizontal = if (label) 16.dp else 11.dp),
    ) {
        Icon(painterOf(icon), contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
        if (label) {
            Text(
                text,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                color = content,
                maxLines = 1,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

/** Add all: an icon button that opens Add to for every song; TalkBack hears "Add all 7 songs". */
@Composable
private fun AddAllButton(songs: Int, onClick: () -> Unit) {
    ChromeIconButton(glyph(Glyph.PLAYLIST_ADD), pluralStringResource(Res.plurals.lib_add_all, songs, plainNumber(songs.toLong())), onClick, glass = false, iconSize = 22.dp)
}

/** The order shown, as a chip that opens the sort sheet; with [label] false only its icon. */
@Composable
private fun SortChip(order: String, label: Boolean, onClick: () -> Unit) {
    val name = stringResource(Res.string.lib_sort_by, order)
    LyrifyChip(selected = false, onClick = onClick, role = Role.Button, icon = glyph(Glyph.SORT), iconTint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.semantics { contentDescription = name }) {
        if (label) Text(order, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
    }
}

/** A list header's count (.cnt b): Bricolage 19/22. */
private val CountNumber = display(19, 22, -0.01)

/** A heading over the rows as they scroll under it: a small capsule at the start (Library's lists, a friend's plays by day). */
@Composable
fun SectionChip(text: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 6.dp)) {
        SectionTitle(
            text,
            Modifier
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                .heightIn(min = 28.dp)
                .wrapContentHeight()
                .padding(horizontal = 12.dp),
        )
    }
}

/** The suggestion mark: the compass, and [text] ("Suggested") in suggestions' teal, before a suggested song's artist. */
@Composable
fun SuggestedMark(text: String, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = modifier) {
        Icon(painterOf(glyph(Glyph.EXPLORE)), contentDescription = null, tint = LocalBrandColors.current.suggestion, modifier = Modifier.size(14.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = LocalBrandColors.current.suggestion, maxLines = 1)
    }
}

/** A suggestion's reason, the short grey line under it. */
@Composable
fun ReasonLine(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(top = 2.dp),
    )
}

/**
 * Scrolls [state] to the top whenever Library is tapped again at its root ([reselect] grows), on the tab shown only
 * ([LocalTabCurrent]: the others are kept, not shown); coming back keeps the place.
 */
@Composable
fun ReselectToTop(reselect: Int, top: suspend () -> Unit) {
    var handled by rememberSaveable { mutableIntStateOf(reselect) }
    val shown by rememberUpdatedState(LocalTabCurrent.current)
    LaunchedEffect(reselect) {
        if (reselect != handled) {
            handled = reselect
            if (shown) top()
        }
    }
}

/** A top bar with Back and [title]. */
@Composable
fun BackTopBar(title: String, under: Boolean, backdrop: GlassBackdrop, actions: @Composable RowScope.() -> Unit = {}, onBack: () -> Unit) {
    LyrifyTopBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        under = under,
        backdrop = backdrop,
        navigation = { ChromeIconButton(glyph(Glyph.ARROW_BACK), stringResource(Res.string.check_back), onBack) },
        actions = actions,
    )
}

/** A list's selection, by song path: started by a long press, kept across a turn of the phone. */
@Immutable
@HiddenFromObjC
data class SongSelection(val paths: Set<String> = emptySet()) {
    /** Something is selected: the list shows its checkboxes and the selection bar. */
    val active: Boolean get() = paths.isNotEmpty()

    fun toggle(song: Song): SongSelection = copy(paths = if (song.path in paths) paths - song.path else paths + song.path)

    /** Whether every song of [list] is selected: the "All" checkbox. */
    fun allOf(list: List<Song>): Boolean = list.isNotEmpty() && list.all { it.path in paths }

    /** "All": every song of [list], or none when every one already is. */
    fun all(list: List<Song>): SongSelection = if (allOf(list)) SongSelection() else SongSelection(list.mapTo(HashSet()) { it.path })

    /** The selected songs in [list]'s order, each once: what the four verbs act on. */
    fun picked(list: List<Song>): List<Song> = list.filter { it.path in paths }.distinctBy { it.path }

    /** Songs that left [list] (trashed, the list changed) leave the selection; a list still loading (null) keeps it as it is. */
    fun within(list: List<Song>?): SongSelection =
        list?.mapTo(HashSet()) { it.path }?.let { listed -> if (paths.all(listed::contains)) this else SongSelection(paths intersect listed) } ?: this

    companion object {
        private val large = InMemory<SongSelection>()

        /** Its paths in the saved state, up to [SAVED_SONGS_MAX]; a larger one (a select-all) stays in memory only. */
        val Saver: Saver<SongSelection, Any> = Saver(
            save = { if (it.paths.size <= SAVED_SONGS_MAX) ArrayList(it.paths) else large.keep(it) },
            restore = { saved -> if (saved is Long) large.find(saved) ?: SongSelection() else SongSelection((saved as List<*>).filterIsInstance<String>().toSet()) },
        )
    }
}

/**
 * Songs a page keeps in its saved state, in a selection or an open sheet: that state has a size limit (about 1 MB for
 * the whole app), so a select-all or Add all of a large library stays in memory ([InMemory]).
 */
@HiddenFromObjC
const val SAVED_SONGS_MAX: Int = 500

/**
 * A page's state too large for the saved state, held in memory under a key the saved state keeps instead, so a turn of
 * the phone finds it again. Only the latest one of each kind is held, and none after the process dies. Main thread only.
 */
@HiddenFromObjC
class InMemory<T : Any> {
    private var held: Pair<Long, T>? = null
    private var keys = 0L

    fun keep(value: T): Long = (++keys).also { held = it to value }

    fun find(key: Long): T? = held?.takeIf { it.first == key }?.second
}

/**
 * A page's top bar while it selects songs: Leave selection, "3 selected", and the All checkbox; in a Camp this phone may
 * add to, past what it takes at once, "Camp takes 10" under "12 selected" (ma1).
 */
@Composable
fun SelectionTopBar(selection: SongSelection, list: List<Song>, under: Boolean, backdrop: GlassBackdrop?, onChange: (SongSelection) -> Unit) {
    val count = selection.picked(list).size
    val cap = campSelectedCap(count, campAdds(rememberCampView(), rememberHuddleState()?.self))
    SelectionTopBar(count, selection.allOf(list), under, backdrop, cap, onLeave = { onChange(SongSelection()) }) { onChange(selection.all(list)) }
}

/**
 * A page's top bar while it selects (songs, or queues on Queues): Leave selection, "[count] selected", with what a Camp
 * takes at once ([cap]) when given, and the All checkbox, ticked when [all].
 */
@Composable
fun SelectionTopBar(count: Int, all: Boolean, under: Boolean, backdrop: GlassBackdrop?, cap: Int? = null, onLeave: () -> Unit, onAll: () -> Unit) {
    LyrifyTopBar(
        title = {
            // What a Camp takes at once on a line of its own, so the count is never cut to show it.
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(pluralStringResource(Res.plurals.lib_selected, count, plainNumber(count.toLong())), maxLines = 1, overflow = TextOverflow.Ellipsis)
                cap?.let { Text(stringResource(Res.string.camp_selected_cap, plainNumber(it.toLong())), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        },
        under = under,
        backdrop = backdrop,
        navigation = { ChromeIconButton(glyph(Glyph.CLOSE), stringResource(Res.string.lib_leave_selection), onLeave) },
        actions = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(CircleShape)
                    .toggleable(all, role = Role.Checkbox) { onAll() }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 8.dp),
            ) {
                LyrifyCheckbox(all)
                Text(stringResource(Res.string.lib_all), style = MaterialTheme.typography.labelLarge)
            }
        },
    )
}

/** A held row is lifted: a little larger, with a shadow (the queue's rows too). */
const val LIFT_SCALE: Float = 0.03f
val LIFT = 8.dp

/**
 * Where a row held [offset] px from its place at [index] (of [size] rows), itself [row] px tall, belongs: it takes each
 * place it has come within half a row of (half the other row, for a shorter one), as often as it has passed one; the
 * offset left is from its new place, which is so never far from the row and stays among those the list lays out. [pitch]:
 * the px from each place to the next, the height of the row passed there and of what goes with it (Autoplay's card); null
 * where it is not known, and the row stays on its side. At either end it stays, the finger's offset with it.
 */
@HiddenFromObjC
fun reorderStep(index: Int, size: Int, offset: Float, row: Float, pitch: (from: Int) -> Float? = { row }): Pair<Int, Float> {
    var at = index
    var left = offset
    while (at < size - 1) {
        val step = pitch(at) ?: break
        if (left <= step - minOf(step, row) / 2) break
        at++
        left -= step
    }
    while (at > 0) {
        val step = pitch(at - 1) ?: break
        if (left >= minOf(step, row) / 2 - step) break
        at--
        left += step
    }
    return at to left
}

/**
 * A queue being reordered by a row's handle: while a row is [held] (by its uid) the list shows [order], in which the row
 * takes its neighbours' places as it passes them ([reorderStep]) while they slide out of its way (their placement
 * animates), within the places the queue as it is now gives it (the Camp queue's: under the song playing, even once
 * another song plays); the held row follows the [finger], [offset] px from its place, lifted, while its [list] scrolls
 * under it near the edges ([EdgeScroll], the top one under the header keyed [pinned]). It passes each row by the height that
 * one is laid out at (a suggestion's reason makes it taller), and Autoplay's card with the song under it.
 * Let go, it settles into its place and the queue as it is then moves it after the song it was let go under, so a song
 * added or taken out meanwhile (a friend's in a Camp, another row's Take out) moves no other; the order shown stays until
 * the queue's own order is the same, or a moment has passed.
 */
@Stable
@HiddenFromObjC
class Reorder(private val list: LazyListState, private val pinned: Any? = null) {
    var order: List<QueueItem>? by mutableStateOf(null)
        private set

    var held: Long? by mutableStateOf(null)
        private set

    /** The finger is on the [held] row: false once let go, as it settles, so the list stops scrolling under it. */
    var holding: Boolean by mutableStateOf(false)
        private set

    var offset: Float by mutableFloatStateOf(0f)
        private set

    internal val finger = FingerTravel()

    /** Rows of the list wait to grow till the row is let go (a suggestion's reason, come meanwhile). */
    internal var grows = false

    /** Where the held row is drawn in the list, in px; null once another finger has scrolled it away. */
    private var drawn: Float? = null

    /** The held row's item in the list, in the order shown. */
    private var item = 0

    /** Its item in the layout an order changed under: while it is still there, the list hasn't laid the new order out. */
    private var was: Int? = null

    /** The first item that order may have changed. */
    private var top = 0

    private var places: (Queue) -> IntRange = { it.items.indices }

    fun shown(queue: Queue): List<QueueItem> = order ?: queue.items

    fun start(queue: Queue, uid: Long, places: (Queue) -> IntRange) {
        order = queue.items
        this.places = places
        held = uid
        holding = true
        offset = 0f
        grows = false
        was = null
        drawn = null
        finger.lift(list.layoutInfo.travel(uid, pinned))
    }

    /** The finger moved [dy] px: the held row goes with it as far as the list keeps it laid out ([FingerTravel]). */
    fun follow(queue: Queue, dy: Float, row: Float) {
        val moved = finger.follow(dy)
        drawn = drawn?.takeIf { was != null || list.layoutInfo.visibleItemsInfo.any { it.key == held } }?.plus(moved)
        drag(queue, moved, row)
    }

    /** The held row, [row] px tall, moved [dy] px from its place, by the finger or the list under it, in [queue] as it is now. */
    fun drag(queue: Queue, dy: Float, row: Float) {
        val rows = order ?: return
        val at = rows.indexOfFirst { it.uid == held }
        // To the last row shown: a song that has left the queue meanwhile still shows, and one added joins at the next layout.
        val within = places(queue).first..rows.lastIndex
        if (at !in within) return
        val shown = list.layoutInfo.visibleItemsInfo
        val laid = shown.firstOrNull { it.key == held }
        if (laid != null && laid.index != was) {
            was = null
            item = laid.index
            drawn = laid.offset + offset + dy
        }
        val own = rows[at].suggested != Suggested.AUTOPLAY
        fun passed(from: Int) = rows[(from + within.first).let { if (it < at) it else it + 1 }]
        // Autoplay's card sits over the first Autoplay song: a song of the queue's own passes it with that song. No card
        // while that song and the row before it are laid out without one; with neither laid out, its height is not known.
        val first = if (own) rows.firstOrNull { it.suggested == Suggested.AUTOPLAY }?.uid else null
        val autoplay = shown.firstOrNull { it.key == "autoplay" }
        val (to, left) = reorderStep(at - within.first, within.last - within.first + 1, offset + dy, row) { from ->
            val song = shown.firstOrNull { it.key == passed(from).uid }
            val card = when {
                passed(from).uid != first -> 0
                else -> autoplay?.size ?: 0.takeIf { song != null && shown.any { it.index == song.index - 1 } }
            }
            card?.let { it + (song?.let { it.size + list.layoutInfo.mainAxisItemSpacing.toFloat() } ?: row) }
        }
        val into = to + within.first
        if (into != at) {
            // Autoplay's card goes over the held row, or back under it, as that passes the first Autoplay song.
            val under = if (first == null || autoplay == null) null else rows.indexOfFirst { it.uid == first }.let { if (it < at) it else it - 1 }
            val card = if (under == null) 0 else (if (into > under) 1 else 0) - (if (at > under) 1 else 0)
            val moved = rows.toMutableList().apply { add(into, removeAt(at)) }
            // A held Autoplay song takes the card along past the queue's own songs, from the item over it or to there.
            val along = !own && moved.indexOfFirst { it.suggested == Suggested.AUTOPLAY } != rows.indexOfFirst { it.suggested == Suggested.AUTOPLAY }
            val upper = minOf(item, item + into - at + card) - if (along) 1 else 0
            top = if (was == null) upper else minOf(top, upper)
            was = was ?: item
            item += into - at + card
            order = moved
        }
        offset = left
        place()
    }

    /**
     * Keeps the held row where it is drawn as the list lays out its new [order]. Asked at each move till then, and as that
     * order is composed ([SettleReorder]): the old one laid out or scrolled meanwhile puts the list by its first row again.
     */
    fun place() {
        val from = was ?: return
        if (held == null) return
        // With the first row in view at or over the change, that row's place kept moves the held one by just the rows it
        // passed, and the others slide. Else the list is asked for the held row itself.
        val drawn = drawn
        if (drawn == null || list.firstVisibleItemIndex <= top) list.keepPlace() else list.requestScrollToItem(item, (offset - drawn).roundToInt())
        if (item == from) was = null
    }

    /** The list has laid [shown] out: from here on it stands where a finger scrolls it. */
    fun laid(shown: List<QueueItem>?) {
        if (order === shown) was = null
    }

    /**
     * The held row let go in the queue as it is [now]: it eases into its place and lands ([move], from and to), unless
     * another row was taken meanwhile, which it then leaves held.
     */
    suspend fun drop(now: Queue, move: (Int, Int) -> Unit) {
        holding = false
        val uid = held ?: return
        // The rows over it that grow now would push it down, out of sight from the list's foot: the list stays by it instead.
        if (grows) list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == uid }?.let { list.requestScrollToItem(it.index, -it.offset) }
        val from = now.items.indexOfFirst { it.uid == uid }
        val here = now.items.mapTo(HashSet()) { it.uid }
        val shown = order.orEmpty().filter { it.uid in here }
        val under = shown.getOrNull(shown.indexOfFirst { it.uid == uid } - 1)?.let { above -> now.items.indexOfFirst { it.uid == above.uid } } ?: -1
        val within = places(now)
        // A song the queue has come to meanwhile (the Camp's song playing) stays where it is, and none goes above it.
        if (from in within) {
            order = shown
            move(from, (if (from > under) under + 1 else under).coerceIn(within))
        } else {
            order = null
        }
        try {
            animate(offset, 0f, animationSpec = tween(Motion.SHORT_MS, easing = Motion.Standard)) { value, _ -> if (held == uid && !holding) offset = value }
        } finally {
            // The same row may be in hand again.
            if (held == uid && !holding) held = null
        }
    }

    /** The queue has caught up with the order shown, or will not: its own order shows again. */
    fun settle() {
        if (held == null) order = null
    }

    /** The held song has left the queue, and its row the list: nothing is held, and no finger's lift will say so. */
    fun gone() {
        holding = false
        held = null
        order = null
    }
}

/**
 * After a drop, the queue's own order shows again once it says the same, or after a moment if the move did not take; and
 * at once when the held song leaves the queue.
 */
@Composable
fun SettleReorder(items: List<QueueItem>?, reorder: Reorder) {
    // Once for each order, as it is composed; by the next frame it is laid out.
    DisposableEffect(reorder.order) {
        reorder.place()
        onDispose {}
    }
    LaunchedEffect(reorder.order) {
        val shown = reorder.order
        withFrameNanos {}
        reorder.laid(shown)
    }
    LaunchedEffect(items, reorder.held) {
        val shown = reorder.order ?: return@LaunchedEffect
        if (reorder.held != null) {
            if (items.orEmpty().none { it.uid == reorder.held }) reorder.gone()
            return@LaunchedEffect
        }
        if (items?.map { it.uid } != shown.map { it.uid }) delay(CATCH_UP_MS)
        reorder.settle()
    }
}

/**
 * A queue row's handle (fx15), a 48 dp target at the row's start that TalkBack calls "Move [title]": dragged any way, it
 * lifts the song of [uid] at once with a tick and moves it through [reorder] within the [places] of [queue] it may take
 * (read as the queue is at each move), [row] px its height and the gap to the next; let go, it is moved ([move], from and
 * to) in the queue as it is then ([now], [player]'s by default).
 */
@Composable
fun QueueHandle(
    queue: Queue,
    uid: Long,
    title: String,
    reorder: Reorder,
    player: PlayerUiPort,
    tint: Color,
    places: (Queue) -> IntRange,
    // The queue as it is now, not as the list last drew it: a row taken out a moment ago is gone from it.
    now: (Queue) -> Queue = { player.book.value.queue(it.id) ?: it },
    move: (Queue, Int, Int) -> Unit,
    row: () -> Float,
) {
    val label = stringResource(Res.string.queue_move, title)
    val latest by rememberUpdatedState(queue)
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val fingers = LocalSheetFingers.current
    val item = LocalPinnableContainer.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = label }
            // In a sheet (the Camp queue) a finger on the handle is the handle's, never the sheet's drag down.
            .pointerInput(fingers) {
                if (fingers != null) awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { if (it.changedToDownIgnoreConsumed()) fingers += it.id } }
            }
            .pointerInput(queue.id, uid) {
                // The gesture also ends when the row leaves the list, so it drops only a song it lifted. The list keeps a held
                // row, wherever another finger scrolls it, till it has landed: the hold ends as this finger lifts.
                var lifted = false
                var kept: PinnableContainer.PinnedHandle? = null
                val drop = {
                    if (lifted) {
                        lifted = false
                        val pin = kept
                        scope.launch {
                            try {
                                now(latest).let { queue -> reorder.drop(queue) { from, to -> move(queue, from, to) } }
                            } finally {
                                pin?.release()
                            }
                        }
                    }
                }
                detectDragGestures(
                    onDragStart = {
                        lifted = true
                        kept = item?.pin()
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        reorder.start(latest, uid, places)
                    },
                    onDragEnd = { drop() },
                    onDragCancel = { drop() },
                ) { _, amount -> reorder.follow(latest, amount.y, row()) }
            },
    ) { Icon(painterOf(glyph(Glyph.DRAG_INDICATOR)), contentDescription = null, tint = tint, modifier = Modifier.size(20.dp)) }
}

/** How long the order a drag left waits for the queue to say the same before the queue's own order shows. */
private const val CATCH_UP_MS = 1_500L

// Row fills: a highlighted row's, and a held row's lift

/**
 * Where a highlighted row's fill (a selected song, the queue's song here) goes in a row of [size]: its own rounded
 * rectangle, [ROW_FILL_INSET] in from the sides and [ROW_FILL_GAP] from the top and the bottom, corners [ROW_FILL_CORNER],
 * so two highlighted neighbours read as separate rows (user feedback 2026-11-13). The row and its touch target keep their size.
 */
fun rowFill(size: Size, density: Density): RoundRect = with(density) {
    val inset = ROW_FILL_INSET.toPx()
    val gap = ROW_FILL_GAP.toPx()
    RoundRect(inset, gap, size.width - inset, size.height - gap, CornerRadius(ROW_FILL_CORNER.toPx()))
}

/** [rowFill] as a shape: the queue's song here, and a held row's lift and shadow. */
val RowFillShape: Shape = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = Outline.Rounded(rowFill(size, density))
}

/** Draws a highlighted row's fill ([rowFill]); a clear [color] draws nothing. */
fun DrawScope.drawRowFill(color: Color) {
    if (color.alpha > 0f) drawOutline(Outline.Rounded(rowFill(size, this)), color)
}

val ROW_FILL_INSET = 8.dp
val ROW_FILL_GAP = 2.dp
val ROW_FILL_CORNER = 12.dp
