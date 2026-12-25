package app.lyrify.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.settings.DockItemSetting
import app.lyrify.settings.DockStyle
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.check_back
import app.lyrify.sharedui.set_bar
import app.lyrify.sharedui.set_bar_full
import app.lyrify.sharedui.set_bar_hide_detail
import app.lyrify.sharedui.set_bar_icons
import app.lyrify.sharedui.set_bar_icons_sheet
import app.lyrify.sharedui.set_bar_left_off
import app.lyrify.sharedui.set_bar_library
import app.lyrify.sharedui.set_bar_look
import app.lyrify.sharedui.set_bar_slim_detail
import app.lyrify.sharedui.set_bar_standard_detail
import app.lyrify.sharedui.set_tab_down
import app.lyrify.sharedui.set_tab_up
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Settings > Display > Bottom bar (KJB 3.1, user 2026-11-18): its look, Standard or Slim; which items it holds and in
 * what order, up to six, Library always, only those this phone's KJB has ([UiFeatures.offers]) and Downloads and Books
 * only while the phone has them ([LocalDockBar]), each moved with arrows and switched on or off as Settings > Library
 * tabs does; and Hide while scrolling. An item the phone can't offer now is not listed and keeps its place and switch for
 * when it can. Settings' search opens it at Hide while scrolling ([found]), the row brought into view and lit up once
 * ([foundMark]).
 */
@Composable
fun BottomBarScreen(settings: Settings, onChange: ((Settings) -> Settings) -> Unit, found: SettingItem? = null, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    // Once: not again after a turn of the phone.
    var going by rememberSaveable { mutableStateOf(found) }
    val lit = remember(going) { going?.let { FoundSetting(it) { going = null } } }
    val list = rememberLazyListState()
    // Hide while scrolling is the list's third item.
    LaunchedEffect(lit) { if (lit != null) list.scrollToItem(2) }
    val bar = LocalDockBar.current
    val features = LocalUiGraph.current.features
    val offered = { tab: DockTab -> features.offers(tab) && bar.offers(tab) }
    val display = settings.display
    val listed = display.dock.filter { offered(it.tab) }
    val room = dockHasRoom(display.dock, offered)
    fun setDock(change: (List<DockItemSetting>) -> List<DockItemSetting>) = onChange { it.copy(display = it.display.copy(dock = change(it.display.dock))) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LyrifyTopBar(
                title = { Text(stringResource(Res.string.set_bar), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigation = { ChromeIconButton(glyph(Glyph.ARROW_BACK), stringResource(Res.string.check_back), onBack) },
            )
        },
    ) { padding ->
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            item(contentType = "look") {
                Column {
                    BarSectionTitle(Res.string.set_bar_look, first = true)
                    Column(Modifier.padding(horizontal = ScreenPadding).selectableGroup()) {
                        DockStyle.entries.forEach { style ->
                            ChoiceRow(stringResource(style.label), stringResource(style.detail), display.dockStyle == style) {
                                onChange { it.copy(display = it.display.copy(dockStyle = style)) }
                            }
                        }
                    }
                }
            }
            item(contentType = "items") {
                Column {
                    BarSectionTitle(Res.string.set_bar_icons)
                    Text(
                        stringResource(Res.string.set_bar_icons_sheet) + if (room) "" else " " + stringResource(Res.string.set_bar_full),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = ScreenPadding + 4.dp, end = ScreenPadding, bottom = 12.dp),
                    )
                    val leftOff = dockLeftOff(display.dock, offered)
                    GroupedRows {
                        listed.forEachIndexed { index, item -> ItemRow(item, index, listed.lastIndex, room, item.tab in leftOff, ::setDock, offered) }
                    }
                }
            }
            item(contentType = "hide") {
                CompositionLocalProvider(LocalFoundSetting provides lit) {
                    GroupedRows(Modifier.padding(top = 18.dp)) {
                        SwitchRow(SettingItem.BAR_HIDE, stringResource(Res.string.set_bar_hide_detail), display.hideDockOnScroll, first = true) { on ->
                            onChange { it.copy(display = it.display.copy(hideDockOnScroll = on)) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * One item of the bar: its icon and name, the arrows that move it among the items listed (the first can't go up, the
 * last can't go down), and its switch: Library's always on, the others' off only while the bar is full ([room]). An item
 * switched on that the full bar has no room for ([leftOff]) says so.
 */
@Composable
private fun ItemRow(
    item: DockItemSetting,
    index: Int,
    last: Int,
    room: Boolean,
    leftOff: Boolean,
    setDock: ((List<DockItemSetting>) -> List<DockItemSetting>) -> Unit,
    offered: (DockTab) -> Boolean,
) {
    val name = stringResource(item.tab.label)
    val library = item.tab == DockTab.LIBRARY
    val on = item.shown || library
    val enabled = !library && (on || room)
    GroupedRow(
        item.tab.icon,
        name,
        tile = MaterialTheme.colorScheme.surfaceContainerHighest,
        onTile = MaterialTheme.colorScheme.onSurfaceVariant,
        first = index == 0,
        modifier = Modifier.toggleable(on, enabled = enabled, role = Role.Switch) { switched -> setDock { dockSwitched(it, item.tab, switched, offered) } },
        supporting = when {
            library -> ({ Text(stringResource(Res.string.set_bar_library)) })
            leftOff -> ({ Text(stringResource(Res.string.set_bar_left_off)) })
            else -> null
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChromeIconButton(glyph(Glyph.ARROW_UPWARD), stringResource(Res.string.set_tab_up, name), { setDock { dockMoved(it, item.tab, up = true, offered) } }, enabled = index > 0, glass = false, size = 36.dp)
                ChromeIconButton(glyph(Glyph.ARROW_DOWNWARD), stringResource(Res.string.set_tab_down, name), { setDock { dockMoved(it, item.tab, up = false, offered) } }, enabled = index < last, glass = false, size = 36.dp)
                LyrifySwitch(on, Modifier.padding(start = 4.dp), enabled = enabled)
            }
        },
    )
}

/** A part's title, as Settings' sections have theirs. */
@Composable
private fun BarSectionTitle(title: StringResource, first: Boolean = false) {
    SectionTitle(stringResource(title), Modifier.padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = if (first) 4.dp else 18.dp, bottom = 8.dp))
}

private val DockStyle.detail: StringResource
    get() = when (this) {
        DockStyle.STANDARD -> Res.string.set_bar_standard_detail
        DockStyle.SLIM -> Res.string.set_bar_slim_detail
    }
