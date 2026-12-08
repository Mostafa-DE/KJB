package app.lyrify.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.R
import app.lyrify.huddle.CampCue
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Messages
import app.lyrify.huddle.campCueing
import app.lyrify.lyrics.LrcLine
import app.lyrify.player.PlayerUi
import kotlin.math.ceil
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Camp cues on the player (4.5, cu1; what they are: CampCueParts.kt): the Camp's cues of the song playing and the lines
// flashed, as Compose state; the heads-up over the cover or the lyrics, the glow, Cue a part and the marks on the seek
// bar, and the lines' bands. The sheets to make one and to see one: CampCueSheet.kt.

/**
 * The Camp's cues of the song this phone's player plays ([ui]) in [view]'s Camp, while the Camp's player shows
 * ([campPlayer]) and its song is the Camp's, not other music filling in. The song is the Camp's whose copy here plays
 * from [ui]'s file (or arrives to it); none other.
 */
@Composable
internal fun rememberSongCues(view: CampView, ui: PlayerUi): SongCues? {
    val huddle = rememberHuddleState() ?: HuddleState()
    val resources = LocalResources.current
    val context = LocalContext.current
    val files = remember(context) { HuddleGraph.files(context) }
    val incoming = files.incoming.collectAsStateWithLifecycle()
    val streaming = files.streaming.collectAsStateWithLifecycle()
    val path = ui.item.song.path
    // A song sent plays from `kjbfile://<fileId>` as it arrives, and on from there once saved (campOwnSong), or only
    // streams on a full disk; or from its saved copy, played again: its row, or its stream, says which. Read as it
    // changes only, never at each block of a song arriving.
    val sent by remember(path) { derivedStateOf { cueSentHashes(path, incoming.value, streaming.value) } }
    val state = view.state?.takeIf { campPlayer(view) && !view.filling } ?: return null
    val hash = remember(state, path, view.copies, sent) { cueSongHash(state, view.copies, path, sent) } ?: return null
    val length = ui.durationMs.takeIf { it > 0 } ?: (if (hash == state.hash) state.song else state.next.firstOrNull { it.hash == hash }?.song)?.durationMs ?: 0
    val cues = state.cues.filter { it.hash == hash }.sortedBy { it.startMs }
    val someone = resources.getString(R.string.camp_cue_someone)
    val faces = remember(cues, view, huddle, someone) { cues.map { it.by }.distinct().associateWith { by -> cueFace(view, huddle, by, resources) ?: unknownCueFace(by, someone) } }
    return SongCues(hash, length, cues, faces, campCueing(view, huddle), view.phase == CampPhase.HOSTING, huddle.self, full = state.cues.size >= Messages.CAMP_CUES_MAX)
}

/**
 * The cue [cues] are at as [ui] plays, read a few times a second; it changes only as a cue's stage does, so its readers
 * recompose then, not at each tick. A cue counts as shown once it was ([cueAt]), till the song is far from it ([cueNear]:
 * Previous to this song, a seek back, and it shows again).
 */
@Composable
internal fun rememberCueAt(cues: SongCues?, ui: PlayerUi): CueAt? {
    val ticks = rememberClockState(ui.playing && cues?.cues?.isNotEmpty() == true, everyMs = 250)
    val shown = remember(cues?.hash) { mutableStateOf(emptySet<String>()) }
    val at = remember(cues, ui) { derivedStateOf { cueAt(cues?.cues.orEmpty(), ui.positionAt(ticks.value), shown.value) } }
    // The cues whose heads-up may show where the song is: changes only as one comes near or goes.
    val near = remember(cues, ui) { derivedStateOf { ui.positionAt(ticks.value).let { position -> cues?.cues.orEmpty().filter { cueNear(it, position) }.mapTo(HashSet()) { it.id } } } }
    LaunchedEffect(shown, at, near) {
        snapshotFlow { at.value?.cue?.id to near.value }.collect { (id, here) -> shown.value = shown.value.filterTo(HashSet()) { it in here } + listOfNotNull(id) }
    }
    return at.value
}

/** The cover or the lyrics glowing in [color] while a cue plays: a ring that breathes, still with reduced motion. */
@Composable
internal fun Modifier.cueRing(color: Color?, shape: Shape): Modifier {
    if (color == null) return this
    val reduced = LocalReducedMotion.current
    val breath = if (reduced) {
        remember { mutableStateOf(1f) }
    } else {
        rememberInfiniteTransition(label = "cue glow").animateFloat(0.45f, 1f, infiniteRepeatable(tween(GLOW_MS), RepeatMode.Reverse), label = "cue breath")
    }
    return drawWithContent {
        drawContent()
        val outline = shape.createOutline(size, layoutDirection, this)
        val ring = 3.dp.toPx()
        drawOutline(outline, color.copy(alpha = breath.value), style = Stroke(ring))
    }
}

/** The glow's breath, one way. */
private const val GLOW_MS = 800

// The heads-up

/**
 * The heads-up over the cover or the lyrics: one small line, ten seconds before a cue a ring counting down in the colour
 * of who marked it, their face and their note (or, for lines, the first of them); while it plays, the same without the
 * ring, its part filling under it. TalkBack hears it once as it comes up. As it goes it shows what it showed, even with
 * the song's cues gone.
 */
@Composable
internal fun CampCuePill(at: CueAt?, cues: SongCues?, ui: PlayerUi, modifier: Modifier) {
    val reduced = LocalReducedMotion.current
    val kept = remember { Kept<Pair<CueAt, SongCues>?>(null) }
    if (at != null && cues != null) kept.value = at to cues
    AnimatedVisibility(at != null && cues != null, modifier = modifier, enter = chipIn(reduced), exit = chipOut(reduced)) {
        val (shown, all) = kept.value ?: return@AnimatedVisibility
        CuePillBody(shown, all, ui)
    }
}

@Composable
private fun CuePillBody(at: CueAt, cues: SongCues, ui: PlayerUi) {
    val cue = at.cue
    val face = cues.face(cue)
    val ticks = rememberClockState(ui.playing, everyMs = 250)
    val colors = MaterialTheme.colorScheme
    // Said once as it comes up, in the seconds left then (a seek may leave fewer than 10), and again as it plays.
    val lead = remember(cue.id) { ceil((cue.startMs - ui.positionAt(SystemClock.elapsedRealtime())).coerceIn(1_000, CUE_LEAD_MS) / 1_000.0).toInt() }
    val spoken = when {
        at.stage == CueStage.NOW -> (if (face.you) stringResource(R.string.camp_cue_spoken_now_yours) else stringResource(R.string.camp_cue_spoken_now, face.name)).let { if (cue.note != null) "$it: ${cue.note}" else it }
        cue.note != null -> pluralStringResource(R.plurals.camp_cue_spoken_note, lead, lead, face.name, cue.note)
        else -> pluralStringResource(R.plurals.camp_cue_spoken, lead, lead, face.name)
    }
    // One line, as small as its words: who, then their note or first lines, else "Sam's cue · listen".
    val words = cue.note?.let { "“$it”" } ?: cue.lines?.let { "♫ $it" }
    val who = when {
        words != null -> face.name
        face.you -> stringResource(R.string.camp_cue_now_yours)
        else -> stringResource(R.string.camp_cue_now, face.name)
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .background(colors.surfaceContainerHigh, PILL_SHAPE)
                .border(1.5.dp, face.color, PILL_SHAPE)
                // One node, said once: its countdown, name and note are this, never read again one by one.
                .clearAndSetSemantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = spoken
                },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.heightIn(min = PILL_HEIGHT).padding(start = if (at.stage == CueStage.SOON) 4.dp else 10.dp, end = 12.dp)) {
                if (at.stage == CueStage.SOON) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(PILL_BADGE)) {
                        val track = colors.onSurface.copy(alpha = 0.14f)
                        Canvas(Modifier.matchParentSize()) {
                            val left = (cue.startMs - ui.positionAt(ticks.value)).coerceIn(0, CUE_LEAD_MS)
                            val stroke = 2.5.dp.toPx()
                            drawCircle(track, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
                            drawArc(face.color, -90f, 360f * (1f - left.toFloat() / CUE_LEAD_MS), false, topLeft = Offset(stroke / 2, stroke / 2), size = Size(size.width - stroke, size.height - stroke), style = Stroke(stroke, cap = StrokeCap.Round))
                        }
                        val left by remember(cue.id, ui) { derivedStateOf { ceil((cue.startMs - ui.positionAt(ticks.value)).coerceAtLeast(0) / 1_000.0).toInt() } }
                        Text("$left", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold).tabular(), color = colors.onSurface)
                    }
                }
                FriendFace(face.name, face.color, 16.dp, gap = Color.Transparent, id = face.id)
                Text(who, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = if (words == null) Modifier.weight(1f, fill = false) else Modifier)
                // The note takes what room is left: the name is short.
                words?.let {
                    Text(it, style = MaterialTheme.typography.labelLarge.copy(fontStyle = FontStyle.Italic), color = LocalBrandColors.current.highlight, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
            }
            if (at.stage == CueStage.NOW) {
                val track = colors.onSurface.copy(alpha = 0.12f)
                // Its part filling along the chip's foot, as wide as the chip (never widening it).
                Canvas(Modifier.matchParentSize()) {
                    val share = ((ui.positionAt(ticks.value) - cue.startMs).toFloat() / (cue.endMs - cue.startMs)).coerceIn(0f, 1f)
                    val inset = 14.dp.toPx()
                    val line = 2.dp.toPx()
                    val top = size.height - 3.dp.toPx() - line
                    val width = size.width - 2 * inset
                    drawRoundRect(track, Offset(inset, top), Size(width, line), CornerRadius(line / 2))
                    drawRoundRect(face.color, Offset(inset, top), Size(width * share, line), CornerRadius(line / 2))
                }
            }
        }
    }
}

/** The heads-up's one line, and its countdown ring. */
private val PILL_HEIGHT = 34.dp
private val PILL_BADGE = 26.dp

/** The heads-up's and Cue a part's pill, and the sheet's picked end's. */
internal val PILL_SHAPE = RoundedCornerShape(20.dp)

// On the seek bar

/** Cue a part, small between the bar's times: the cue sheet from where the song is ([onClick]). */
@Composable
internal fun CueChip(onClick: () -> Unit) {
    val brand = LocalBrandColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .heightIn(min = 28.dp)
            .clip(PILL_SHAPE)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 9.dp, end = 12.dp),
    ) {
        Icon(painterResource(R.drawable.ic_flag), contentDescription = null, tint = brand.highlight, modifier = Modifier.size(14.dp))
        Text(stringResource(R.string.camp_cue_chip), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

/**
 * The cues on the seek bar (the progress bar's marks, under its knob): each a span in the colour of who marked it,
 * filling as it plays and dimmed once played, their face over its start; a tap on the face opens the cue ([onOpen]).
 */
@Composable
internal fun CampCueMarks(cues: SongCues, ui: PlayerUi, onOpen: (CampCue) -> Unit) {
    val length = cues.lengthMs.takeIf { it > 0 } ?: return
    // Those starting within the bar: one past a shorter copy's end has nowhere to show.
    val marked = cues.cues.filter { it.startMs < length }
    if (marked.isEmpty()) return
    val ticks = rememberClockState(ui.playing, everyMs = 500)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        val shown by rememberUpdatedState(marked)
        val open by rememberUpdatedState(onOpen)
        BoxWithConstraints(
            Modifier.fillMaxWidth().height(TOUCH).pointerInput(length) {
                // A tap on a face opens its cue; anything else (a tap or a drag on the bar, even at a cue's start) is the bar's.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // Only the face's own row, above the track: any touch on the track is the bar's.
                    if (down.position.y > (FACE_TOP * 2 + CUE_FACE).toPx()) return@awaitEachGesture
                    val reach = (CUE_FACE / 2 + FACE_REACH).toPx()
                    val hit = cueFaceAt(shown, length, size.width.toFloat(), down.position.x, reach) ?: return@awaitEachGesture
                    val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                    up.consume()
                    open(hit)
                }
            },
        ) {
            Canvas(Modifier.matchParentSize()) {
                val position = ui.positionAt(ticks.value)
                val band = 10.dp.toPx()
                val mid = size.height / 2
                marked.forEach { cue ->
                    val color = cues.face(cue).color
                    val a = size.width * cue.startMs / length
                    val b = size.width * cue.endMs.coerceAtMost(length) / length
                    val done = position >= cue.endMs
                    val share = ((position - cue.startMs).toFloat() / (cue.endMs - cue.startMs)).coerceIn(0f, 1f)
                    val radius = CornerRadius(band / 2)
                    drawRoundRect(color.copy(alpha = if (done) 0.3f else 0.5f), Offset(a, mid - band / 2), Size(b - a, band), radius)
                    if (share > 0f && !done) drawRoundRect(color, Offset(a, mid - band / 2), Size((b - a) * share, band), radius)
                    // The stem from the face down to the span.
                    drawLine(color.copy(alpha = if (done) 0.45f else 1f), Offset(a, FACE_TOP.toPx() + CUE_FACE.toPx()), Offset(a, mid - band / 2), strokeWidth = 1.5.dp.toPx())
                }
            }
            marked.forEach { cue ->
                val face = cues.face(cue)
                val label = stringResource(R.string.camp_cue_mark, face.name, clock(cue.startMs), clock(cue.endMs))
                // TalkBack opens it as a button; a finger only on the face itself ([cueFaceAt]), so the bar under it still seeks.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .offset { IntOffset((maxWidth * (cue.startMs.toFloat() / length) - CUE_FACE / 2 - FACE_TOP).roundToPx(), 0) }
                        .size(CUE_FACE + FACE_TOP * 2)
                        .semantics {
                            role = Role.Button
                            contentDescription = label
                            onClick(label) {
                                onOpen(cue)
                                true
                            }
                        },
                ) { FriendFace(face.name, face.color, CUE_FACE, gap = MaterialTheme.colorScheme.background, id = face.id) }
            }
        }
    }
}

/** A cue's face on the seek bar and the cue sheet's, and its room above it on the seek bar. */
internal val CUE_FACE = 16.dp
private val FACE_TOP = 1.dp

/** How far to either side of a face a tap still opens it. */
private val FACE_REACH = 4.dp

// On the lyrics

/**
 * The lines flashed in the Camp as they come ([app.lyrify.huddle.Camp.flashes]), each lit [FLASH_MS] in the colour of who
 * flashed it: by the time of the line flashed in the song, with who. Only while [cues] shows the Camp's song, and only
 * that song's: a flash of another's times lights nothing here.
 */
@Composable
internal fun rememberFlashes(cues: SongCues?): Map<Long, LineFlash> {
    val camp = rememberCamp()
    val view = rememberCampView()
    val huddle = rememberHuddleState() ?: HuddleState()
    val resources = LocalResources.current
    val lit = remember { mutableStateMapOf<Long, LineFlash>() }
    val reading by rememberUpdatedState(view to huddle)
    LaunchedEffect(camp, cues?.hash) {
        lit.clear()
        val hash = cues?.hash ?: return@LaunchedEffect
        camp.flashes.collect { flash ->
            val line = flash.line?.takeIf { flash.hash == hash } ?: return@collect
            val (v, h) = reading
            val face = cueFace(v, h, flash.self, resources) ?: return@collect
            lit[line] = LineFlash(flash.id, face)
            launch {
                delay(FLASH_MS)
                // Not a later flash of the same line: that one keeps its own time.
                if (lit[line]?.id == flash.id) lit.remove(line)
            }
        }
    }
    return lit
}

/**
 * The Camp's lyrics for [cues]' song (cu1): the lines flashed ([rememberFlashes]), a tap on the line sung flashing it
 * where this phone may, Highlight for everyone opening the cue sheet ([onCue], where it may cue), and the cue [playing]
 * (its id) lit. None outside a Camp's song.
 */
@Composable
internal fun rememberLyricsCamp(cues: SongCues?, onCue: ((CueAsk) -> Unit)?, playing: String?): LyricsCamp? {
    val camp = rememberCamp()
    val scope = rememberCoroutineScope()
    val flashes = rememberFlashes(cues)
    val hash = cues?.hash
    val cueing = cues?.cueing == true
    val onFlash = remember(camp, hash, cueing) {
        if (hash != null && cueing) {
            { line: LrcLine ->
                scope.launch { camp.flash(hash, line.timeMs) }
                Unit
            }
        } else {
            null
        }
    }
    return cues?.let { LyricsCamp(it, flashes, onFlash, onCue.takeIf { cueing }, playing) }
}

/**
 * A line's ground in a Camp: its cue's band in the colour of who cued it, brighter while the cue plays, with a bar at
 * its start, rounded at the cue's first and last lines; over it, a flash in [flash]'s colour at [lit] strength. Its
 * shape is made once for the line's size, not at each frame of a flash fading.
 */
internal fun Modifier.cueBand(band: LineBand?, flash: Color?, lit: () -> Float): Modifier {
    if (band == null && flash == null) return this
    return drawWithCache {
        val round = CornerRadius(12.dp.toPx())
        val top = if (band?.first != false) round else CornerRadius.Zero
        val bottom = if (band?.last != false) round else CornerRadius.Zero
        val shape = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), topLeft = top, topRight = top, bottomLeft = bottom, bottomRight = bottom)) }
        val bar = 3.dp.toPx()
        val barTop = if (band?.first == true) 8.dp.toPx() else 0f
        val barBottom = if (band?.last == true) size.height - 8.dp.toPx() else size.height
        // At the line's start: its right in a right-to-left language.
        val barStart = if (layoutDirection == LayoutDirection.Rtl) size.width - bar else 0f
        onDrawBehind {
            band?.let {
                drawPath(shape, it.color.copy(alpha = if (it.on) 0.34f else 0.16f))
                drawRect(it.color, Offset(barStart, barTop), Size(bar, barBottom - barTop))
            }
            flash?.let { color -> lit().takeIf { it > 0f }?.let { strength -> drawPath(shape, color.copy(alpha = strength)) } }
        }
    }
}

/** A flash's strength at its start, and its strength held still with reduced motion. */
internal const val FLASH_PEAK = 0.7f
internal const val FLASH_STILL = 0.45f
