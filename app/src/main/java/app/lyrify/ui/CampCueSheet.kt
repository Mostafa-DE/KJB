package app.lyrify.ui

import android.content.res.Resources
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.huddle.CampCue
import app.lyrify.huddle.Messages
import app.lyrify.lyrics.LrcLine
import app.lyrify.player.PlayerUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// Making a Camp cue and seeing one (4.5, cu1; what they are: CampCueParts.kt): Cue a part's and Highlight for everyone's
// sheet, and a cue's card from its face on the seek bar.

/**
 * Opens the cue sheet for [ask] in [cues]' song, or says why not ([cueAsked]): a song with its [Messages.CUE_SONG_MAX]
 * cues, a part another cued (its card opens, [onTaken]), a song under 2 s, or no room between two cues back to back.
 */
internal suspend fun askCue(ask: CueAsk, cues: SongCues, toasts: ToastState, resources: Resources, onTaken: (CampCue) -> Unit, onSheet: (CueAsk) -> Unit) {
    val words = when (val asked = cueAsked(ask, cues)) {
        is CueAsked.Open -> return onSheet(asked.ask)
        is CueAsked.Taken -> {
            onTaken(asked.cue)
            resources.getString(R.string.camp_cue_taken_already, cues.face(asked.cue).name)
        }
        is CueAsked.Full -> cueFullWords(cues, resources)
        is CueAsked.NoRoom -> resources.getString(if (asked.short) R.string.camp_cue_short else R.string.camp_cue_no_room)
    }
    words?.let { toasts.show(Toast(it, R.drawable.ic_flag)) }
}

/**
 * "Cue a part for everyone" (or, from the lyrics' text menu, "Highlight lines for everyone"): the song's bar with its
 * lyric lines' ticks and the cues there already (another's part is never yours: A and B stop at its edge, "Stops at
 * Sam's cue"), A and B as Repeat a part's (snapping to a lyric line within [CUE_SNAP_MS]), the one picked (a tap on it)
 * nudged a second by its ‹ ›, the lines in it, a note, and Send to Camp. [lines]: the song's synced lyrics here, if any.
 * Sending outlives the sheet in [scope] (the player's), its toast with it, and says so ([onSending]); the sheet stays
 * open until the Camp has it, so a send that fails can be tried again.
 */
@Composable
internal fun CampCueSheet(ask: CueAsk, cues: SongCues, ui: PlayerUi, lines: List<LrcLine>, scope: CoroutineScope, onSending: (Boolean) -> Unit = {}, onDismiss: () -> Unit) {
    val camp = rememberCamp()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    val length = cues.lengthMs.takeIf { it > 0 } ?: ui.durationMs.takeIf { it > 0 } ?: 0
    // The part picked, kept as the Camp's cues change (cueKeep); at first, as asked (cueStart).
    var picked by remember(ask, cues.hash) { mutableStateOf<CuePart?>(null) }
    // The part as it opened (on its lines once they are read, in the song's length once known), kept too: another's cue
    // over it moves it (cueKeep), the note typed with it.
    val first = remember(ask, cues.hash, lines, length) { if (length <= 0) null else cueStart(ask.startMs, ask.endMs, lines, cues.cues, length) }
    // Sending, the part as sent stays put: the host's own cue, placed at once, never moves it as the sheet goes.
    var sent by remember(ask) { mutableStateOf<CuePart?>(null) }
    val part = if (length <= 0) {
        null
    } else {
        sent ?: (picked ?: first)?.let { cueKeep(it, cues.cues, length) } ?: cueStart(ask.startMs, ask.endMs, lines, cues.cues, length)
    }
    if (part == null) {
        // Another's cue took the last room as it was open: it says why, and goes.
        LaunchedEffect(Unit) {
            onDismiss()
            if (length > 0) scope.launch { toasts.show(Toast(cueFullWords(cues, resources) ?: resources.getString(R.string.camp_cue_no_room), R.drawable.ic_flag)) }
        }
        return
    }
    val a = part.a
    val b = part.b
    val edge = part.edge
    var note by remember(ask) { mutableStateOf("") }
    // Sending, Send waits; [open]: whether this sheet is still up when the Camp answers (a send outlives it).
    var sending by remember(ask) { mutableStateOf(false) }
    val open = remember { Kept(true) }
    DisposableEffect(Unit) { onDispose { open.value = false } }
    // The end ‹ › fine-tunes: A at first; a tap or a drag on a handle, or on its time, picks the other.
    var startPicked by remember(ask) { mutableStateOf(true) }
    val snapped = lines.any { it.timeMs == a } || lines.any { it.timeMs == b }
    val words = cueWords(lines, a, b)
    val nudge = { start: Boolean, ms: Long -> cueNudge(part, start, ms, cues.cues, length) }
    // A drag snaps to a line near; a nudge, TalkBack's Earlier and Later, and its slider land just where they say.
    val moveA = { ms: Long -> picked = cueMove(part, true, cueSnap(lines, ms) ?: ms, cues.cues, length) }
    val moveB = { ms: Long -> picked = cueMove(part, false, cueSnap(lines, ms) ?: ms, cues.cues, length) }
    val setA = { ms: Long -> picked = nudge(true, ms) ?: picked }
    val setB = { ms: Long -> picked = nudge(false, ms) ?: picked }
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 12.dp,
        footer = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                LyrifyButton(stringResource(R.string.remove_cancel), onClick = onDismiss, kind = ButtonKind.SECONDARY)
                LyrifyButton(
                    stringResource(R.string.camp_cue_send),
                    onClick = {
                        // Full since it opened (another's cue came): it says why, and goes.
                        cueFullWords(cues, resources)?.let { full ->
                            onDismiss()
                            scope.launch { toasts.show(Toast(full, R.drawable.ic_flag)) }
                            return@LyrifyButton
                        }
                        val text = if (ask.ofLines) cueLinesText(words) else null
                        val said = note.trim().ifEmpty { null }
                        sending = true
                        sent = part
                        onSending(true)
                        scope.launch {
                            var done = false
                            try {
                                done = camp.cue(cues.hash, a, b, said, text)
                                // Sent, the sheet goes (if still open); not, it stays as it was, to try again.
                                if (done && open.value) onDismiss()
                            } finally {
                                // However it ended, a cancel too: never left sending.
                                sending = false
                                onSending(false)
                                if (!done) sent = null
                            }
                            toasts.show(Toast(resources.getString(if (done) R.string.camp_cue_sent else R.string.camp_cue_not_sent), R.drawable.ic_flag, if (done) null else Tone.ERROR))
                        }
                    },
                    icon = R.drawable.ic_send,
                    enabled = !sending,
                )
            }
        },
    ) {
        Text(stringResource(if (ask.ofLines) R.string.camp_cue_lines_title else R.string.camp_cue_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(stringResource(if (ask.ofLines) R.string.camp_cue_lines_sub else R.string.camp_cue_sub), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        // Left to right, as the bar is, its A and B under their handles.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    BoxWithConstraints(Modifier.fillMaxWidth().height(PART_HANDLES)) {
                        val width = constraints.maxWidth.toFloat()
                        PartHandle(true, a, length, width, onDrag = moveA, onDone = {}, onSet = setA, picked = startPicked, onPick = { startPicked = true })
                        PartHandle(false, b, length, width, onDrag = moveB, onDone = {}, onSet = setB, picked = !startPicked, onPick = { startPicked = false })
                    }
                    CueTrack(cues, lines, length, a, b, ui) { ms -> picked = cuePlace(part, cueSnap(lines, ms) ?: ms, cues.cues, length) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    val style = MaterialTheme.typography.bodySmall.tabular()
                    CueEnd(true, "A ${clock(a)}", startPicked, onPick = { startPicked = true }, earlier = nudge(true, a - CUE_NUDGE_MS)?.let { { picked = it } }, later = nudge(true, a + CUE_NUDGE_MS)?.let { { picked = it } })
                    val status = when {
                        edge != null -> cues.face(edge).let { if (it.you) stringResource(R.string.camp_cue_stops_yours) else stringResource(R.string.camp_cue_stops, it.name) }
                        snapped -> stringResource(R.string.camp_cue_snapped)
                        else -> stringResource(R.string.camp_cue_length, ((b - a) / 1_000).toInt())
                    }
                    val tint = when {
                        edge != null -> LocalBrandColors.current.highlight
                        snapped -> colors.primary
                        else -> colors.onSurfaceVariant
                    }
                    Text(status, style = style, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.weight(1f).padding(horizontal = 4.dp))
                    CueEnd(false, "B ${clock(b)}", !startPicked, onPick = { startPicked = false }, earlier = nudge(false, b - CUE_NUDGE_MS)?.let { { picked = it } }, later = nudge(false, b + CUE_NUDGE_MS)?.let { { picked = it } })
                }
            }
        }
        if (lines.isNotEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .background(colors.surfaceContainerHigh, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                if (words.isEmpty()) {
                    Text(stringResource(R.string.camp_cue_instrumental), style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic), color = colors.onSurfaceVariant)
                } else {
                    Text(words.take(SHEET_LINES).joinToString("\n") + if (words.size > SHEET_LINES) "\n…" else "", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        LyrifyField(note, { note = it.take(Messages.CUE_NOTE_MAX) }, Modifier.fillMaxWidth(), placeholder = stringResource(R.string.camp_cue_note))
        Text("${note.length}/${Messages.CUE_NOTE_MAX}", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.align(Alignment.End))
    }
}

/** The cue sheet's handles' row, as Repeat a part's over the player's bar. */
private val PART_HANDLES = 44.dp

/** The lines of the part the sheet shows, at most. */
private const val SHEET_LINES = 3

/**
 * A cue's end as the sheet shows it, "A 0:03", under its side of the bar. The end [picked] is a small stepper: ‹ a second
 * [earlier], › a second [later], each null where that end can go no further (another's cue, the song's ends, the part's 2
 * to 60 s). The other is its time alone, a tap picking it ([onPick]); one stepper at a time, by the end it moves.
 */
@Composable
private fun CueEnd(start: Boolean, text: String, picked: Boolean, onPick: () -> Unit, earlier: (() -> Unit)?, later: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val end = stringResource(if (start) R.string.part_start else R.string.part_end)
    val style = MaterialTheme.typography.bodySmall.tabular()
    if (picked) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.background(colors.surfaceContainerHigh, PILL_SHAPE)) {
            CueNudge(back = true, "$end, ${stringResource(R.string.part_earlier)}", earlier)
            Text(text, style = style.copy(fontWeight = FontWeight.SemiBold), color = colors.onSurface, maxLines = 1)
            CueNudge(back = false, "$end, ${stringResource(R.string.part_later)}", later)
        }
    } else {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .heightIn(min = NUDGE)
                .clip(PILL_SHAPE)
                .clickable(role = Role.Button, onClickLabel = end, onClick = onPick)
                .padding(horizontal = 10.dp),
        ) { Text(text, style = style, color = colors.onSurfaceVariant, maxLines = 1) }
    }
}

@Composable
private fun CueNudge(back: Boolean, label: String, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(NUDGE)
            .clip(CircleShape)
            .clickable(enabled = onClick != null, role = Role.Button, onClickLabel = label) { onClick?.invoke() }
            .semantics { contentDescription = label },
    ) {
        Icon(
            painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = if (onClick != null) colors.onSurface else colors.onSurface.copy(alpha = DISABLED_CONTENT),
            modifier = Modifier.size(18.dp).then(if (back) Modifier.rotate(180f) else Modifier),
        )
    }
}

/** A nudge's tap, small beside its time. */
private val NUDGE = 32.dp

/**
 * The cue sheet's bar: the song, its lyric lines' ticks, the cues there already (each its colour, with its face), where it
 * plays now, and the part picked; a tap on it moves the part there ([onTap], at its time in the song). A cue past the
 * song's end as this phone reads it (another's copy a little longer) shows to its end, or not at all.
 */
@Composable
private fun CueTrack(cues: SongCues, lines: List<LrcLine>, length: Long, a: Long, b: Long, ui: PlayerUi, onTap: (Long) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val highlight = LocalBrandColors.current.highlight
    val ticks = rememberClockState(ui.playing, everyMs = 500)
    val tap by rememberUpdatedState(onTap)
    val shown = cues.cues.filter { it.startMs < length }
    BoxWithConstraints(Modifier.fillMaxWidth().height(TOUCH).pointerInput(length) { detectTapGestures { tap((it.x / size.width).coerceIn(0f, 1f).times(length).toLong()) } }) {
        Canvas(Modifier.matchParentSize().clearAndSetSemantics {}) {
            val mid = size.height / 2
            fun x(ms: Long) = size.width * (ms.toFloat() / length).coerceIn(0f, 1f)
            drawRoundRect(colors.onSurface.copy(alpha = 0.14f), Offset(0f, mid - 2.dp.toPx()), Size(size.width, 4.dp.toPx()), CornerRadius(2.dp.toPx()))
            val tick = Size(1.dp.toPx(), 14.dp.toPx())
            lines.forEach { drawRect(colors.onSurface.copy(alpha = 0.22f), Offset(x(it.timeMs), mid - tick.height / 2), tick) }
            val zone = 12.dp.toPx()
            shown.forEach { cue ->
                val color = cues.face(cue).color
                drawRoundRect(color.copy(alpha = 0.35f), Offset(x(cue.startMs), mid - zone / 2), Size(x(cue.endMs.coerceAtMost(length)) - x(cue.startMs), zone), CornerRadius(zone / 2))
            }
            drawRect(colors.onSurface.copy(alpha = 0.6f), Offset(x(ui.positionAt(ticks.value)) - 1.dp.toPx(), mid - 12.dp.toPx()), Size(2.dp.toPx(), 24.dp.toPx()))
            drawRoundRect(highlight.copy(alpha = 0.3f), Offset(x(a), mid - zone / 2), Size(x(b) - x(a), zone), CornerRadius(5.dp.toPx()))
            drawRoundRect(highlight, Offset(x(a), mid - zone / 2), Size(x(b) - x(a), zone), CornerRadius(5.dp.toPx()), style = Stroke(1.5.dp.toPx()))
        }
        shown.forEach { cue ->
            val face = cues.face(cue)
            val middle = ((cue.startMs + cue.endMs.coerceAtMost(length)) / 2f / length).coerceIn(0f, 1f)
            Box(Modifier.offset { IntOffset((maxWidth * middle - CUE_FACE / 2).roundToPx(), 0) }) {
                FriendFace(face.name, face.color, CUE_FACE, gap = colors.surfaceContainerLow, id = face.id)
            }
        }
    }
}

/**
 * A cue's card, from its face on the seek bar: who cued what part, their note and lines, and Remove for one this phone
 * may take away ([SongCues.removes]: its own, or any as the host), in [scope] (the player's: it outlives the card), with Undo for its own.
 */
@Composable
internal fun CampCueCard(cue: CampCue, cues: SongCues, scope: CoroutineScope, onDismiss: () -> Unit) {
    val camp = rememberCamp()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    val face = cues.face(cue)
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 10.dp,
        footer = if (cues.removes(cue)) {
            {
                LyrifyButton(
                    stringResource(R.string.camp_cue_remove),
                    onClick = {
                        onDismiss()
                        scope.launch {
                            val gone = camp.uncue(cue.id)
                            if (!gone) {
                                toasts.show(Toast(resources.getString(R.string.camp_cue_not_removed), R.drawable.ic_flag, Tone.ERROR))
                                return@launch
                            }
                            // Undo cues the part again, as it was: only for this phone's own (another's would come back as its).
                            val own = cue.by != null && cue.by == cues.self
                            val undo = toasts.show(Toast(resources.getString(R.string.camp_cue_removed), R.drawable.ic_flag, action = if (own) resources.getString(R.string.player_undo) else null))
                            if (undo && !camp.cue(cue.hash, cue.startMs, cue.endMs, cue.note, cue.lines)) {
                                toasts.show(Toast(resources.getString(R.string.camp_cue_not_sent), R.drawable.ic_flag, Tone.ERROR))
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    kind = ButtonKind.SECONDARY,
                    icon = R.drawable.ic_delete,
                )
            }
        } else {
            null
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FriendFace(face.name, face.color, 32.dp, gap = Color.Transparent, id = face.id)
            Text(stringResource(R.string.camp_cue_by, face.name, clock(cue.startMs), clock(cue.endMs)), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        }
        cue.note?.let { Text("“$it”", style = MaterialTheme.typography.bodyLarge.copy(fontStyle = FontStyle.Italic), color = LocalBrandColors.current.highlight) }
        cue.lines?.let { Text("♫ $it", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
    }
}
