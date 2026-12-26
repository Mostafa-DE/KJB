package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.lyrify.library.CollectionKind
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lib_create
import app.lyrify.sharedui.lib_favourite_album
import app.lyrify.sharedui.lib_favourite_artist
import app.lyrify.sharedui.lib_favourite_folder
import app.lyrify.sharedui.lib_favourite_playlist
import app.lyrify.sharedui.lib_favourite_song
import app.lyrify.sharedui.lib_name
import app.lyrify.sharedui.lib_unfavourite
import app.lyrify.sharedui.remove_cancel
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * A row of a sheet: its icon, its words (and a [supporting] line under them), maybe a value and a chevron; 52 dp tall;
 * [danger] in red; dimmed and fixed when not [enabled], as CheckRow is; no button without an [onClick].
 */
@Composable
fun ActionRow(
    icon: Int,
    text: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    danger: Boolean = false,
    chevron: Boolean = false,
    iconTint: Color = Color.Unspecified,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val content = if (danger) colors.error else colors.onSurface
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .padding(horizontal = 8.dp),
    ) {
        Icon(painterOf(icon), contentDescription = null, tint = iconTint.takeOrElse { if (danger) colors.error else colors.onSurfaceVariant }, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = content)
            supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        }
        // The tail (.tail): its value and the chevron 6 dp apart.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            trailing?.invoke()
            if (chevron) Icon(painterOf(glyph(Glyph.CHEVRON_RIGHT)), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * A row of the player's "⋯" sheet in its part, half a row wide (left alone, the whole row): the sheet's row ([ActionRow])
 * on a card of its own, as tall as the other in its row. [description] is what TalkBack says instead of its words. With a
 * [button] of the system's ([UiGraph.outputButton]), that is the whole tile, takes the tap in [onClick]'s place and says
 * its name; KJB's icon and words are only drawn on it. Dimmed and fixed when not [enabled].
 */
@Composable
fun RowScope.MenuTile(icon: Int, text: String, onClick: () -> Unit, supporting: String? = null, description: String? = null, enabled: Boolean = true, button: (@Composable (Modifier, Color) -> Unit)? = null) {
    val shape = RoundedCornerShape(14.dp)
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    if (button != null) {
        Box(Modifier.weight(1f).fillMaxHeight().clip(shape)) {
            button(Modifier.matchParentSize(), color)
            ActionRow(icon, text, Modifier.fillMaxHeight().clearAndSetSemantics {}, onClick = null)
        }
        return
    }
    ActionRow(
        icon,
        text,
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .background(color, shape)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        supporting = supporting,
        enabled = enabled,
        onClick = onClick,
    )
}

/** A switch row inside a sheet: one TalkBack stop with its name, its line and its state. */
@Composable
fun SheetSwitch(icon: Int, title: String, detail: String, checked: Boolean, onSwitch: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .toggleable(checked, role = Role.Switch, onValueChange = onSwitch)
            .heightIn(min = 64.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(colors.surfaceContainerHighest)) {
            Icon(painterOf(icon), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        LyrifySwitch(checked)
    }
}

@Composable
fun sliderColors() = LocalBrandColors.current.let { brand ->
    SliderDefaults.colors(thumbColor = brand.highlight, activeTrackColor = brand.highlight, inactiveTrackColor = brand.highlight.copy(alpha = 0.16f))
}

/**
 * A name for something new or renamed: a field that starts at [start] ([NameField]), maybe a [text] saying why; Create
 * (or [confirm]) waits for a name.
 */
@Composable
fun NameDialog(
    title: String,
    start: String,
    icon: Int,
    onDismiss: () -> Unit,
    confirm: String = stringResource(Res.string.lib_create),
    text: String? = null,
    onName: (String) -> Unit,
) {
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(nameField(start)) }
    ConfirmDialog(
        title = title,
        confirm = confirm,
        dismiss = stringResource(Res.string.remove_cancel),
        onConfirm = { onName(name.text.trim()) },
        onDismiss = onDismiss,
        text = text,
        icon = icon,
        destructive = false,
        confirmEnabled = name.text.isNotBlank(),
    ) {
        NameField(name, { name = it.copy(text = it.text.take(MAX_NAME)) }, stringResource(Res.string.lib_name))
    }
}

/**
 * A dialog's name field: focused with the keyboard up when the dialog opens, not again after a turn of the phone
 * ([FocusOnOpen]), so a name is typed at once; a rename's text starts selected ([nameField]).
 */
@Composable
fun NameField(name: TextFieldValue, onName: (TextFieldValue) -> Unit, label: String) {
    val focus = remember { FocusRequester() }
    FocusOnOpen(focus, opens = 1)
    LyrifyField(name, onName, Modifier.fillMaxWidth().focusRequester(focus), label = label)
}

/** A name field's start, and Search's words at each Search tap: [start] all selected, so typing replaces it; empty for a new name. */
fun nameField(start: String): TextFieldValue = TextFieldValue(start, TextRange(0, start.length))

/** The longest playlist or queue name. */
private const val MAX_NAME = 80

/**
 * Each time [opens] grows (each Search tap; 1 for a dialog's field), [onOpen] runs (Search selects its words) and the
 * field of [focus] takes the focus with the keyboard shown ([openAndFocus]). The count already handled is kept across a
 * turn of the phone, so the keyboard never pops up again then.
 */
@Composable
fun FocusOnOpen(focus: FocusRequester, opens: Int, onOpen: () -> Unit = {}) {
    val keyboard = LocalSoftwareKeyboardController.current
    val window = LocalWindowInfo.current
    var handled by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(opens) {
        if (!focusDue(opens, handled)) return@LaunchedEffect
        handled = opens
        onOpen()
        // The keyboard comes up only in a window that has the focus: a dialog's gets it a few frames after it shows.
        snapshotFlow { window.isWindowFocused }.first { it }
        val taken = openAndFocus(frame = { withFrameNanos { } }) {
            try {
                focus.requestFocus(FocusDirection.Enter)
            } catch (e: IllegalStateException) {
                // Not attached yet: try on the next frame.
                false
            }
        }
        if (taken) keyboard?.show()
    }
}

/**
 * What opening asks of the field: the focus, asked for on each [frame] until [request] takes it, for at most
 * [FOCUS_TRIES] frames, as the field attaches while the tab slides in. Whether it took.
 */
internal suspend fun openAndFocus(frame: suspend () -> Unit, request: () -> Boolean): Boolean {
    repeat(FOCUS_TRIES) {
        frame()
        if (request()) return true
    }
    return false
}

/** Whether the field takes the focus: the tab was opened or tapped again since the count last [handled]. */
internal fun focusDue(opens: Int, handled: Int): Boolean = opens != handled

/** Half a second of frames at 120 Hz. */
private const val FOCUS_TRIES = 60

/**
 * A full screen over the tabs and the navigation bar, as a dialog window drawn edge to edge ([PlainDialogWindow]: on
 * Android the theme's dim behind it as it fades in and out, on the iPhone no scrim); back or [onDismiss] closes it. The
 * system bars' icons follow the theme.
 */
@Composable
fun FullScreen(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = confirmDialogProperties()) {
        PlainDialogWindow()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            CompositionLocalProvider(LocalLayerPlace provides LayerPlace.WINDOW, content = content)
        }
    }
}

/** A song's heart for TalkBack (the song sheet's, the player's, the Camp's): what a tap does now. */
fun heartLabel(on: Boolean): StringResource = if (on) Res.string.lib_unfavourite else Res.string.lib_favourite_song

/** A collection page's heart for TalkBack: "Favourite this album", or "Remove from Favourites" while it is on. */
fun heartLabel(kind: CollectionKind, on: Boolean): StringResource = if (on) {
    Res.string.lib_unfavourite
} else {
    when (kind) {
        CollectionKind.ALBUM -> Res.string.lib_favourite_album
        CollectionKind.ARTIST -> Res.string.lib_favourite_artist
        CollectionKind.FOLDER -> Res.string.lib_favourite_folder
        CollectionKind.PLAYLIST -> Res.string.lib_favourite_playlist
    }
}
