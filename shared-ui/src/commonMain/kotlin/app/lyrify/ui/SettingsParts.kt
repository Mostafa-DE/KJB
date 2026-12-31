@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.settings.SettingsSection
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.set_huddle
import app.lyrify.sharedui.set_section_collapse
import app.lyrify.sharedui.set_section_collapsed
import app.lyrify.sharedui.set_section_expand
import app.lyrify.sharedui.set_section_expanded
import app.lyrify.sharedui.settings_about
import app.lyrify.sharedui.settings_ai
import app.lyrify.sharedui.settings_backup
import app.lyrify.sharedui.settings_display
import app.lyrify.sharedui.settings_downloads
import app.lyrify.sharedui.settings_library
import app.lyrify.sharedui.settings_lyrics
import app.lyrify.sharedui.settings_playback
import app.lyrify.sharedui.settings_suggestions
import app.lyrify.sharedui.tour_show_line
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// What Settings' own page and its other pages share: the sections, the rows and a choice.

/** Settings' sections on this visit: whether each shows its rows ([open]), the row search went to ([found]), and [toggle] for a tap on its title. */
@HiddenFromObjC
@Stable
class SettingsSections(val open: (SettingsSection) -> Boolean, val found: FoundSetting? = null, private val onToggle: (section: SettingsSection, open: Boolean) -> Unit) {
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
fun SettingsSectionCard(section: SettingsSection, sections: SettingsSections, first: Boolean = false, rows: @Composable () -> Unit) {
    val open = sections.open(section)
    val reduced = LocalReducedMotion.current
    val colors = MaterialTheme.colorScheme
    val turn by animateFloatAsState(if (open) 180f else 0f, motion(tween(Motion.SETTLE_MS, easing = Motion.Standard), reduced), label = "section chevron")
    val state = stringResource(if (open) Res.string.set_section_expanded else Res.string.set_section_collapsed)
    val action = stringResource(if (open) Res.string.set_section_collapse else Res.string.set_section_expand)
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
            Icon(painterOf(glyph(Glyph.EXPAND_MORE)), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = turn })
        }
        AnimatedVisibility(open, enter = expandIn(reduced), exit = shrinkOut(reduced)) { CompositionLocalProvider(LocalFoundSetting provides sections.found) { rows() } }
    }
}

private val SectionTitleShape = RoundedCornerShape(12.dp)

@Composable
fun neutralTile(): Pair<Color, Color> = MaterialTheme.colorScheme.let { it.surfaceContainerHighest to it.onSurfaceVariant }

/** A row that opens a sheet or a page, with its value under its title; dimmed and fixed while [off] says why it does nothing. */
@Composable
fun ValueRow(item: SettingItem, value: String, first: Boolean = false, off: String? = null, onClick: () -> Unit) {
    val (tile, onTile) = neutralTile()
    GroupedRow(
        item.icon,
        stringResource(item.title),
        tile = tile,
        onTile = onTile,
        modifier = if (off == null) Modifier.foundMark(item) else Modifier.foundMark(item).alpha(DISABLED_ALPHA).semantics(mergeDescendants = true) { disabled() },
        first = first,
        supporting = { Text(off ?: value, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        onClick = onClick.takeIf { off == null },
        trailing = { Icon(painterOf(glyph(Glyph.CHEVRON_RIGHT)), contentDescription = null, modifier = Modifier.size(20.dp)) },
    )
}

/** A row that does one thing when tapped. */
@Composable
fun ActionRow(item: SettingItem, first: Boolean = false, onClick: () -> Unit) {
    val (tile, onTile) = neutralTile()
    GroupedRow(item.icon, stringResource(item.title), tile = tile, onTile = onTile, modifier = Modifier.foundMark(item), first = first, onClick = onClick)
}

/** Show tour, in the brand's tile. */
@Composable
fun TourRow(first: Boolean, onClick: () -> Unit) {
    val brand = LocalBrandColors.current
    GroupedRow(
        SettingItem.TOUR.icon,
        stringResource(SettingItem.TOUR.title),
        tile = brand.highlightContainer,
        onTile = brand.onHighlightContainer,
        modifier = Modifier.foundMark(SettingItem.TOUR),
        first = first,
        supporting = { Text(stringResource(Res.string.tour_show_line)) },
        onClick = onClick,
        trailing = { Icon(painterOf(glyph(Glyph.CHEVRON_RIGHT)), contentDescription = null, modifier = Modifier.size(20.dp)) },
    )
}

/** A row with a switch: one TalkBack stop with its name, its line and its state; dimmed and fixed while [off] says why it does nothing. */
@Composable
fun SwitchRow(
    item: SettingItem,
    detail: String?,
    checked: Boolean,
    enabled: Boolean = true,
    first: Boolean = false,
    off: String? = null,
    onSwitch: (Boolean) -> Unit,
) {
    val (tile, onTile) = neutralTile()
    GroupedRow(
        item.icon,
        stringResource(item.title),
        tile = tile,
        onTile = onTile,
        first = first,
        modifier = Modifier.foundMark(item).alpha(if (off == null) 1f else DISABLED_ALPHA).toggleable(checked, enabled = enabled && off == null, role = Role.Switch, onValueChange = onSwitch),
        supporting = (off ?: detail)?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        // The row dims it with the rest while off.
        trailing = { LyrifySwitch(checked, enabled = enabled) },
    )
}

/** One choice: its label and line; the chosen one on the brand's container with a check. */
@Composable
fun ChoiceRow(label: String, detail: String, selected: Boolean, onClick: () -> Unit) {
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
        if (selected) Icon(painterOf(glyph(Glyph.CHECK)), contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
    }
}

@HiddenFromObjC
val SettingsSection.title: StringResource
    get() = when (this) {
        SettingsSection.PLAYBACK -> Res.string.settings_playback
        SettingsSection.SUGGESTIONS -> Res.string.settings_suggestions
        SettingsSection.LIBRARY -> Res.string.settings_library
        SettingsSection.DISPLAY -> Res.string.settings_display
        SettingsSection.LYRICS -> Res.string.settings_lyrics
        SettingsSection.AI -> Res.string.settings_ai
        SettingsSection.DOWNLOADS -> Res.string.settings_downloads
        SettingsSection.HUDDLE -> Res.string.set_huddle
        SettingsSection.BACKUP -> Res.string.settings_backup
        SettingsSection.ABOUT -> Res.string.settings_about
    }
