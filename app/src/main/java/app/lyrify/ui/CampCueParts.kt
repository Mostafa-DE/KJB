package app.lyrify.ui

import android.content.res.Resources
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import app.lyrify.R
import app.lyrify.huddle.CampCue
import app.lyrify.huddle.CampView
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SongFiles
import app.lyrify.huddle.campCueRoom
import app.lyrify.huddle.clip
import app.lyrify.library.SongRef
import app.lyrify.lyrics.LrcLine
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

// Camp cues (4.5, cu1): a part of the song marked for everyone, a span on the seek bar with the face of who marked it, a
// heads-up 10 s before it plays and "Now" while it does, the cover glowing in their colour; its lines lit on everyone's
// lyrics; and a lyric line flashed for everyone as it is sung. Cues are made from "Cue a part" under the seek bar or
// "Highlight for everyone" in the lyrics' text menu, in one sheet (CampCueSheet.kt), never two overlapping (campCueRoom).
// Camp.kt carries them, CampCues.kt shows them; here, what they are and the reckoning behind both, unit-tested.

/** How long before a cue its heads-up shows, in ms. */
const val CUE_LEAD_MS: Long = 10_000

/** A cue seeked into with less than this left shows no "Now" (it would flash and go). */
const val CUE_LATE_MS: Long = 2_000

/** A flashed line stays lit this long, in ms. */
const val FLASH_MS: Long = 2_000

/** A cue's handle snaps to a lyric line this near, in ms: lines 3 s apart still leave room between them. */
const val CUE_SNAP_MS: Long = 500

/** How far a cue's nudge (‹ ›) moves its end, in ms. */
const val CUE_NUDGE_MS: Long = 1_000

/** Who marked a cue, as the Camp shows them: their [name] ("You" for yours), [color] and face's [id] (their photo). */
@Immutable
data class CueFace(val name: String, val color: Color, val id: String?, val you: Boolean)

/** Who [by] (their [HuddleState.self]) is in [view]'s Camp, or among this phone's friends if they left; null else. */
fun cueFace(view: CampView, huddle: HuddleState, by: String?, resources: Resources): CueFace? = campReactor(view, huddle, by)?.let { face ->
    CueFace(if (face.you) resources.getString(R.string.camp_cue_you) else face.name, if (face.you) OwnFaceColor else friendColor(face.key), if (face.you) HuddlePhotos.OWN else face.key, face.you)
} ?: by?.let { self -> huddle.friends.firstOrNull { it.self == self } }?.let { friend ->
    CueFace(friend.shownName, friendColor(friend.id), friend.id, you = false)
}

/** One no longer in the Camp or friends: a generic [name], a colour of their own still. */
fun unknownCueFace(by: String?, name: String = "?"): CueFace = CueFace(name, friendColor(by.orEmpty()), null, you = false)

/**
 * The Camp's cues of the song this phone plays now (cu1): the song's [hash] and length ([lengthMs], 0 unknown), its
 * [cues] by their start, who marked each ([faces], by [CampCue.by]), whether this phone may cue and flash ([cueing],
 * [app.lyrify.huddle.campCueing]) and take any cue away ([hosting]), this phone's own [self] (its [HuddleState.self]),
 * and whether the Camp's state carries all the cues it may ([full], [Messages.CAMP_CUES_MAX]).
 */
@Immutable
data class SongCues(val hash: String, val lengthMs: Long, val cues: List<CampCue>, val faces: Map<String?, CueFace>, val cueing: Boolean, val hosting: Boolean, val self: String?, val full: Boolean = false) {
    fun face(cue: CampCue): CueFace = faces[cue.by] ?: unknownCueFace(cue.by)

    /** Whether this phone takes [cue] away: its own, or any as the host. */
    fun removes(cue: CampCue): Boolean = cueing && (hosting || cue.by != null && cue.by == self)
}

/** Where the song is against its cues: a cue [stage]d SOON (its heads-up) or NOW. */
enum class CueStage { SOON, NOW }

@Immutable
data class CueAt(val cue: CampCue, val stage: CueStage)

/**
 * The player's cues ([cues]) as they cross the cover and the lyrics panel: the cue the song is at ([at]), and the cue
 * sheet ([onCue], none where this phone may not cue or the song's length is not known yet).
 */
data class PlayerCues(val cues: SongCues, val at: CueAt?, val onCue: ((CueAsk) -> Unit)?) {
    /** The colour the cover and the lyrics glow in ([cueGlow]). */
    val glow: Color? get() = cueGlow(at, cues)

    /** The id of the cue playing now, if one is. */
    val playing: String? get() = at?.takeIf { it.stage == CueStage.NOW }?.cue?.id
}

/**
 * The hashes a song file at [path] was sent as (cu1): a `kjbfile://<fileId>` its row's ([incoming]) or its stream's
 * ([streaming]); else every row saved at that path (one deleted and its name used again leaves two).
 */
fun cueSentHashes(path: String, incoming: Map<String, IncomingFile>, streaming: Map<String, String>): Set<String> =
    if (path.startsWith("${SongFiles.SCHEME}://")) {
        path.substringAfter("://").let { id -> setOfNotNull(incoming[id]?.file?.hash ?: streaming[id]) }
    } else {
        incoming.values.filter { it.saved == path }.mapTo(HashSet()) { it.file.hash }
    }

/**
 * The song of [state] (playing or next) the file at [path] is (cu1): the one whose copy here it is ([copies]), else the
 * one it was sent as ([sent]), if just one. Only that: a phone still on the song before, paused just for itself, or on
 * a path two of the Camp's songs were saved at, is never taken for the song the Camp is at.
 */
fun cueSongHash(state: Message.CampState, copies: Map<String, SongRef>, path: String, sent: Set<String>): String? {
    val hashes = listOfNotNull(state.hash) + state.next.map { it.hash }
    return hashes.firstOrNull { copies[it]?.path == path } ?: hashes.filter { it in sent }.distinct().singleOrNull()
}

/**
 * The cue to show at [positionMs] among [cues] (cu1): one playing, unless it was never [shown] and has under
 * [CUE_LATE_MS] (or half of it, for a short one) left (a seek into its end: no "Now" that flashes and goes), else the
 * next one within [CUE_LEAD_MS].
 */
fun cueAt(cues: List<CampCue>, positionMs: Long, shown: Set<String>): CueAt? {
    val now = cues.firstOrNull { positionMs >= it.startMs && positionMs < it.endMs && (it.id in shown || it.endMs - positionMs >= minOf(CUE_LATE_MS, (it.endMs - it.startMs) / 2)) }
    if (now != null) return CueAt(now, CueStage.NOW)
    val soon = cues.filter { positionMs >= it.startMs - CUE_LEAD_MS && positionMs < it.startMs }.minByOrNull { it.startMs } ?: return null
    return CueAt(soon, CueStage.SOON)
}

/** Whether the heads-up of [cue] may show at [positionMs]: from [CUE_LEAD_MS] before it to its end ([cueAt]). */
fun cueNear(cue: CampCue, positionMs: Long): Boolean = positionMs >= cue.startMs - CUE_LEAD_MS && positionMs < cue.endMs

/** The colour the cover glows in while a cue plays ([CueStage.NOW]); null else. */
fun cueGlow(at: CueAt?, cues: SongCues?): Color? = at?.takeIf { it.stage == CueStage.NOW }?.let { cues?.face(it.cue)?.color }

/**
 * Where a new cue starts from [positionMs] among [cues] of a song [lengthMs] long (0 unknown), for the menu's Cue a part
 * for everyone (cu1): the first room of [Messages.CUE_MIN_MS] or more there or after it, else from the song's start; else
 * [positionMs] itself (no room: its toast says so).
 */
fun cueFrom(cues: List<CampCue>, positionMs: Long, lengthMs: Long): Long {
    val end = lengthMs.takeIf { it > 0 } ?: Long.MAX_VALUE
    fun from(start: Long): Long? {
        var at = start
        while (at + Messages.CUE_MIN_MS <= end) {
            cues.firstOrNull { at >= it.startMs && at < it.endMs }?.let { at = it.endMs; continue }
            val next = cues.filter { it.startMs > at }.minOfOrNull { it.startMs } ?: end
            if (next - at >= Messages.CUE_MIN_MS) return at
            at = next
        }
        return null
    }
    val here = maxOf(0, positionMs)
    return from(here) ?: from(0) ?: here
}

/** A part being picked in the cue sheet: from [a] to [b], in the free [room] between other cues, stopped at [edge]'s if it was. */
@Immutable
data class CuePart(val a: Long, val b: Long, val room: LongRange, val edge: CampCue?)

/**
 * The free room around [ms] among one song's [cues] ([campCueRoom]: all of theirs is any one's hash), within the song's
 * [lengthMs]; null inside a cue, or for a song of no known length.
 */
private fun cueRoomAt(cues: List<CampCue>, ms: Long, lengthMs: Long): LongRange? {
    if (lengthMs <= 0) return null
    return campCueRoom(cues, cues.firstOrNull()?.hash.orEmpty(), ms, lengthMs)?.let { maxOf(it.first, 0)..minOf(it.last, lengthMs) }
}

/**
 * [part] after its A ([start]) or B is dragged to [ms], among its song's [cues] (cu1). In its room, the handle stops at
 * the cue next to it ([edge]) and keeps the part 2 to 60 s long. Dragged past that cue into another room long enough,
 * the part moves there, as long as it was, with the dragged handle where it was let go.
 */
fun cueMove(part: CuePart, start: Boolean, ms: Long, cues: List<CampCue>, lengthMs: Long): CuePart {
    val min = Messages.CUE_MIN_MS
    val max = Messages.CUE_MAX_MS
    val there = cueRoomAt(cues, ms, lengthMs)
    if (there != null && there != part.room && there.last - there.first >= min) {
        val span = part.b - part.a
        return if (start) {
            val a = ms.coerceIn(there.first, there.last - min)
            CuePart(a, (a + span).coerceIn(a + min, minOf(there.last, a + max)), there, null)
        } else {
            val b = ms.coerceIn(there.first + min, there.last)
            CuePart((b - span).coerceIn(maxOf(there.first, b - max), b - min), b, there, null)
        }
    }
    val room = part.room
    return if (start) {
        val a = ms.coerceIn(room.first, part.b - min)
        val edge = cues.filter { it.endMs <= room.first }.maxByOrNull { it.endMs }?.takeIf { ms <= room.first && room.first > 0 }
        CuePart(a, if (part.b - a > max) a + max else part.b, room, edge)
    } else {
        val b = ms.coerceIn(part.a + min, room.last)
        val edge = cues.filter { it.startMs >= room.last }.minByOrNull { it.startMs }?.takeIf { ms >= room.last && room.last < lengthMs }
        CuePart(if (b - part.a > max) b - max else part.a, b, room, edge)
    }
}

/**
 * [part] with its A ([start]) or B nudged to [ms] (‹ ›, TalkBack's Earlier and Later, its slider; cu1): that end only,
 * as far as the other leaves it (2 to 60 s) and within its room. Null where it can go no further (at a cue or the song's
 * end): never the part whole, nor across another's cue.
 */
fun cueNudge(part: CuePart, start: Boolean, ms: Long, cues: List<CampCue>, lengthMs: Long): CuePart? {
    val to = if (start) ms.coerceIn(part.b - Messages.CUE_MAX_MS, part.b - Messages.CUE_MIN_MS) else ms.coerceIn(part.a + Messages.CUE_MIN_MS, part.a + Messages.CUE_MAX_MS)
    return cueMove(part, start, to, cues, lengthMs).takeIf { if (start) it.a != part.a && it.b == part.b else it.b != part.b && it.a == part.a }
}

/**
 * [part] moved whole to [ms], a tap on the sheet's bar, among its song's [cues] (cu1): A there, B as far on as it was,
 * both in the free room there. On another's cue, or in a room under 2 s, it stays where it is.
 */
fun cuePlace(part: CuePart, ms: Long, cues: List<CampCue>, lengthMs: Long): CuePart {
    val min = Messages.CUE_MIN_MS
    val room = cueRoomAt(cues, ms, lengthMs) ?: return part
    if (room.last - room.first < min) return part
    val a = ms.coerceIn(room.first, room.last - min)
    return CuePart(a, (a + part.b - part.a).coerceIn(a + min, minOf(room.last, a + Messages.CUE_MAX_MS)), room, null)
}

/** The cue of [cues] (a song [lengthMs] long, on a bar [width] wide) whose face is nearest [x], within [reach] of it. */
fun cueFaceAt(cues: List<CampCue>, lengthMs: Long, width: Float, x: Float, reach: Float): CampCue? =
    cues.map { it to abs(width * it.startMs / lengthMs - x) }.filter { it.second <= reach }.minByOrNull { it.second }?.first

/** The lyric line time of [lines] nearest [ms] [within] [CUE_SNAP_MS] (or as asked), if any: a cue's handle sits on it. */
fun cueSnap(lines: List<LrcLine>, ms: Long, within: Long = CUE_SNAP_MS): Long? = lines.map { it.timeMs }.filter { abs(it - ms) <= within }.minByOrNull { abs(it - ms) }

/**
 * The cue sheet's part at first (cu1), in the free room at [startMs] among its song's [cues], the song [lengthMs] long:
 * A on a line near it, B at [endMs], else on a line about 15 s on. Null with no room of [Messages.CUE_MIN_MS] there.
 */
fun cueStart(startMs: Long, endMs: Long?, lines: List<LrcLine>, cues: List<CampCue>, lengthMs: Long): CuePart? {
    val min = Messages.CUE_MIN_MS
    val room = cueRoomAt(cues, startMs, lengthMs) ?: return null
    if (room.last - room.first < min) return null
    val a = (cueSnap(lines, startMs) ?: startMs).coerceIn(room.first, room.last - min)
    val want = endMs ?: (a + DEFAULT_CUE_MS).let { cueSnap(lines, it, DEFAULT_SNAP_MS)?.takeIf { s -> s - a >= min } ?: it }
    return CuePart(a, want.coerceIn(a + min, minOf(room.last, a + Messages.CUE_MAX_MS)), room, null)
}

/** A cue's part at first from the seek bar, about this long, in ms, its B on a line this near that ([cueStart]). */
private const val DEFAULT_CUE_MS: Long = 15_000
private const val DEFAULT_SNAP_MS: Long = 2_000

/**
 * [part] as its song's [cues] change under the open sheet: kept, in its room as it is now, while no cue took any of it;
 * else, as long as it was, in the first room from its start on ([cueFrom]). Null with no room left.
 */
fun cueKeep(part: CuePart, cues: List<CampCue>, lengthMs: Long): CuePart? {
    val room = cueRoomAt(cues, part.a, lengthMs)
    if (room != null && part.b <= room.last) return part.copy(room = room, edge = part.edge?.takeIf { e -> cues.any { it.id == e.id } })
    val from = cueFrom(cues, part.a, lengthMs)
    return cueStart(from, from + (part.b - part.a), emptyList(), cues, lengthMs)
}

// Asking for one

/**
 * A cue asked for (cu1): from [startMs] to [endMs] (null: as long as there is room, about 15 s), of lyric lines
 * ([ofLines]) or not, in the song of [hash] (set as its sheet opens: another song playing closes it). Each its own [id],
 * so the sheet a send is on its way from is told from another opened on the same part.
 */
@Immutable
data class CueAsk(val startMs: Long, val endMs: Long?, val ofLines: Boolean, val hash: String? = null, val id: Long = asks.incrementAndGet())

private val asks = AtomicLong()

/** The cue of lines [from] to [to] of [lines] (indexes; Highlight for everyone), in a song [lengthMs] long: to the end of the last. */
fun cueAskOfLines(lines: List<LrcLine>, from: Int, to: Int, lengthMs: Long): CueAsk? =
    lines.getOrNull(from)?.let { CueAsk(it.timeMs, lineEnd(lines, to.coerceIn(from, lines.lastIndex), lengthMs), ofLines = true) }

/** What a cue asked for meets in its song ([cueAsked]). */
sealed interface CueAsked {
    /** A part [cue]d already: its card opens. */
    data class Taken(val cue: CampCue) : CueAsked

    /** No more cues: its song has [Messages.CUE_SONG_MAX] ([song]), else the Camp all its state carries. */
    data class Full(val song: Boolean) : CueAsked

    /** No room of [Messages.CUE_MIN_MS]: between two cues back to back, or a song that [short] with none. */
    data class NoRoom(val short: Boolean) : CueAsked

    /** Its sheet opens, for [ask] in its song. */
    data class Open(val ask: CueAsk) : CueAsked
}

/** Whether [cues]' song takes no more cues ([CueAsked.Full]), null while it does. */
fun cueFull(cues: SongCues): CueAsked.Full? = when {
    cues.cues.size >= Messages.CUE_SONG_MAX -> CueAsked.Full(song = true)
    cues.full -> CueAsked.Full(song = false)
    else -> null
}

/**
 * What [ask] in [cues]' song meets (cu1): a part cued already opens its card, whatever else is full; then a full song or
 * Camp; then no room around its start ([campCueRoom]); else its sheet, of the song's hash.
 */
fun cueAsked(ask: CueAsk, cues: SongCues): CueAsked {
    cues.cues.firstOrNull { ask.startMs >= it.startMs && ask.startMs < it.endMs }?.let { return CueAsked.Taken(it) }
    cueFull(cues)?.let { return it }
    val room = cueRoomAt(cues.cues, ask.startMs, cues.lengthMs)
    if (room == null || room.last - room.first < Messages.CUE_MIN_MS) return CueAsked.NoRoom(short = cues.cues.isEmpty())
    return CueAsked.Open(ask.copy(hash = cues.hash))
}

/** Why [cues]' song takes no more cues, if it does not: its own [Messages.CUE_SONG_MAX], or the Camp's to come (all a state carries). */
internal fun cueFullWords(cues: SongCues, resources: Resources): String? = cueFull(cues)?.let { full ->
    if (full.song) resources.getString(R.string.camp_cue_full, Messages.CUE_SONG_MAX) else resources.getString(R.string.camp_cue_camp_full, Messages.CAMP_CUES_MAX)
}

// On the lyrics

/**
 * The indexes of [lines]' lines in a part from [startMs] to [endMs]: those starting in it, else the line sung at its
 * start (a part within one line), with any sharing its time (a translation under it).
 */
fun cueLines(lines: List<LrcLine>, startMs: Long, endMs: Long): List<Int> =
    lines.indices.filter { lines[it].timeMs in startMs until endMs }.ifEmpty { lineGroup(lines, lineAt(lines, startMs)) }

/** The line flashed at [ms] on [lines]: the nearest within [CUE_SNAP_MS] (another's copy may time it a little off), else the one sung then. */
fun flashLine(lines: List<LrcLine>, ms: Long): Int =
    lines.indices.filter { abs(lines[it].timeMs - ms) <= CUE_SNAP_MS }.minByOrNull { abs(lines[it].timeMs - ms) } ?: lineAt(lines, ms)

/** The line [index] of [lines] with any others at its time; none for -1. */
fun lineGroup(lines: List<LrcLine>, index: Int): List<Int> =
    lines.getOrNull(index)?.timeMs?.let { ms -> lines.indices.filter { lines[it].timeMs == ms } }.orEmpty()

/** The words of [lines] sung from [startMs] to [endMs] ([cueLines]), blank lines left out. */
fun cueWords(lines: List<LrcLine>, startMs: Long, endMs: Long): List<String> =
    cueLines(lines, startMs, endMs).map { shownLine(lines[it].text) }.filter(String::isNotBlank)

/** The index of [lines]' line sung at [ms] (the last starting by then), -1 before the first. */
fun lineAt(lines: List<LrcLine>, ms: Long): Int = lines.indexOfLast { it.timeMs <= ms }

/** The end of the line [index] of [lines]: the next later line's start, else [lengthMs] or [LAST_LINE_MS] on. */
fun lineEnd(lines: List<LrcLine>, index: Int, lengthMs: Long): Long =
    lines.drop(index + 1).firstOrNull { it.timeMs > lines[index].timeMs }?.timeMs ?: if (lengthMs > lines[index].timeMs) lengthMs else lines[index].timeMs + LAST_LINE_MS

/** The last line's length when the song's is not known, in ms ([lineEnd]). */
private const val LAST_LINE_MS: Long = 5_000

/** A cue's first [CUE_TEXT_LINES] [lines] of lyrics as it carries them (cu1): "first / second…", within [Messages.CUE_LINES_MAX]. */
fun cueLinesText(lines: List<String>): String? =
    clip(lines.take(CUE_TEXT_LINES).joinToString(" / ").let { if (lines.size > CUE_TEXT_LINES) "$it…" else it }, Messages.CUE_LINES_MAX)

private const val CUE_TEXT_LINES = 2

/** A line in a cue (cu1): the colour of who cued it, whether it is the cue's [first] or [last] line, the cue playing ([on]), and on its first line who and their [note] ([tag]). */
@Immutable
data class LineBand(val color: Color, val first: Boolean, val last: Boolean, val on: Boolean, val tag: CueFace?, val note: String?)

/** A line flashed (cu1): the flash's [id] (each its own, so a second of the same line lights it again) and who flashed it. */
@Immutable
data class LineFlash(val id: String, val face: CueFace)

/**
 * A Camp's lyrics (cu1): its [cues] of the song, the lines [flashes]ed now (by their time in the song), a tap on the line
 * sung flashing it ([onFlash], none where this phone may not), "Highlight for everyone" in the text menu opening the cue
 * sheet ([onCue], where this phone may cue), and the cue [playing] now (its id), whose lines are lit.
 */
data class LyricsCamp(val cues: SongCues, val flashes: Map<Long, LineFlash>, val onFlash: ((LrcLine) -> Unit)?, val onCue: ((CueAsk) -> Unit)?, val playing: String? = null)

/** Each of [lines]' lines in one of [cues]' cues, by index; those of the cue [playing] (its id) lit. */
fun lineBands(lines: List<LrcLine>, cues: SongCues, playing: String?): Map<Int, LineBand> = buildMap {
    cues.cues.forEach { cue ->
        val inside = cueLines(lines, cue.startMs, cue.endMs)
        val face = cues.face(cue)
        val on = cue.id == playing
        // Two cues within one line: the earlier keeps it (the pill says the other as it plays).
        inside.forEachIndexed { n, i -> if (i !in this) put(i, LineBand(face.color, n == 0, n == inside.lastIndex, on, face.takeIf { n == 0 }, cue.note.takeIf { n == 0 })) }
    }
}
