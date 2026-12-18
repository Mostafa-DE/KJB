package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.activity.compose.BackHandler
import app.lyrify.stats.StatsGraph
import kotlinx.coroutines.CoroutineScope
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.Crossfade
import android.os.Build
import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.text
import kotlin.math.ceil
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.layout.width
import android.text.TextDirectionHeuristics
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.StartOffsetType
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.border
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.coroutineScope
import androidx.lifecycle.repeatOnLifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.campSocial
import app.lyrify.books.BookNow
import app.lyrify.books.BookState
import app.lyrify.books.bookNow
import app.lyrify.books.bookNowAt
import app.lyrify.books.knownBookPart
import app.lyrify.books.nextChapter
import app.lyrify.books.playingBook
import app.lyrify.books.previousChapter
import app.lyrify.books.toChapter
import app.lyrify.cut.CutFormats
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.albumKey
import app.lyrify.library.displayTitle
import app.lyrify.lyrics.LrcFormat
import app.lyrify.lyrics.LrcLine
import app.lyrify.player.CampPart
import app.lyrify.player.PlayerConnection
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.onLiveCamp
import app.lyrify.player.sourceLabel
import app.lyrify.reading.ReadAlong
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.PlayerUiSettings
import app.lyrify.settings.Settings
import app.lyrify.tags.CoverVersions
import coil3.compose.AsyncImage
import coil3.imageLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

// The player (P1): the flip area (the cover, the lyrics panel on its back), the title and links, the chips, the
// progress bar, the main row and the secondary row near the thumb. P2 and P3 fill the routes declared in PlayerRoute
// and the chips slot; their sheets live in their own files.

// Rules, as pure functions

/** How long a seek button is held before the jump repeats, and how often it repeats then. */
const val HOLD_DELAY_MS: Long = 420
const val HOLD_EVERY_MS: Long = 260

/** The seek button's icon for a jump of [seconds] back or forward ("Skip amounts"); another amount shows the default's. */
@DrawableRes
fun seekIcon(back: Boolean, seconds: Int): Int = when (seconds) {
    5 -> if (back) R.drawable.ic_replay_5 else R.drawable.ic_forward_5
    10 -> if (back) R.drawable.ic_replay_10 else R.drawable.ic_forward_10
    15 -> if (back) R.drawable.ic_replay_15 else R.drawable.ic_forward_15
    30 -> if (back) R.drawable.ic_replay_30 else R.drawable.ic_forward_30
    else -> if (back) R.drawable.ic_replay_30 else R.drawable.ic_forward_10
}

/**
 * How many jumps a seek button pressed for [heldMs] has made: let go before [HOLD_DELAY_MS], one, at the lift; held, one
 * at [HOLD_DELAY_MS], then one every [HOLD_EVERY_MS] ([seekPress]).
 */
fun jumpsWhileHeld(heldMs: Long): Int = if (heldMs < HOLD_DELAY_MS) 1 else 1 + ((heldMs - HOLD_DELAY_MS) / HOLD_EVERY_MS).toInt()

/** What a finger pressed on a seek button is so far ([seekPress]). */
enum class SeekPress { WAIT, JUMP, NONE }

/**
 * A finger pressed on a seek button, [moved] dp from where it landed: once the player's drag would decide on it
 * ([playerSwipe], past its 12 dp lock), or has taken it first ([consumed]), no press at all ([SeekPress.NONE]: a drag
 * down that minimises, or a finger sliding off); lifted before that, a tap ([SeekPress.JUMP], one jump, a small drift
 * too); else still a press ([SeekPress.WAIT]), which held past [HOLD_DELAY_MS] starts the jumps. Never a jump at the
 * press itself: it may be a drag down's start.
 */
fun seekPress(moved: Offset, lifted: Boolean, consumed: Boolean): SeekPress = when {
    consumed || playerSwipe(moved.x, moved.y, inEdge = false) != SheetDrag.WAIT -> SeekPress.NONE
    lifted -> SeekPress.JUMP
    else -> SeekPress.WAIT
}

/**
 * A drag on the seek bar or an A-B handle, [moved] px from where it landed: past the touch [slop], mostly sideways (45
 * degrees too) it is theirs ([SheetDrag.TAKE]); mostly up or down it is left, unconsumed, to what is under it
 * ([SheetDrag.LEAVE]), so a drag down from the bar minimises the player ([playerSwipe]); until then, wait.
 */
fun sidewaysDrag(moved: Offset, slop: Float): SheetDrag = when {
    moved.getDistance() <= slop -> SheetDrag.WAIT
    abs(moved.x) >= abs(moved.y) -> SheetDrag.TAKE
    else -> SheetDrag.LEAVE
}

// The cover's swipe (the prototype's coverSwipe) and the player's drag down, in dp

/** How far a drag goes before it locks to an axis; how far sideways it skips. */
const val SWIPE_LOCK_DP: Float = 12f
const val SWIPE_SKIP_DP: Float = 70f

/** The cover moves this share of the finger's way, and tilts a degree for each [TILT_DP] of it. */
const val COVER_FOLLOW: Float = 0.6f
const val TILT_DP: Float = 40f

/** The axis a drag on the cover, or anywhere on the player, keeps once it is clear. */
enum class SwipeAxis { SIDEWAYS, DOWN }

/** A swipe to the left plays the next song, to the right the previous one. */
enum class SkipWay { NEXT, PREVIOUS }

/** What a released swipe on the cover does: skip, or spring back. */
sealed interface SwipeOutcome {
    data class Skip(val way: SkipWay) : SwipeOutcome

    data object Return : SwipeOutcome
}

/** The axis a drag of [dx], [dy] (dp) locks to: sideways past 12 dp and more than down, down past 12 dp and more than sideways; null until then. */
fun swipeAxis(dx: Float, dy: Float): SwipeAxis? = when {
    abs(dx) > SWIPE_LOCK_DP && abs(dx) > abs(dy) -> SwipeAxis.SIDEWAYS
    dy > SWIPE_LOCK_DP && dy > abs(dx) -> SwipeAxis.DOWN
    else -> null
}

/**
 * What the player makes of a finger [dx], [dy] dp from where it landed that nothing on it has taken (the seek bar, the
 * cover's sideways swipe, a list scrolling): down first ([swipeAxis]) it drags the player ([SheetDrag.TAKE]); sideways,
 * or up past [SWIPE_LOCK_DP], it is left to what is under it; until then, wait. One that landed in the system's gesture
 * edge ([inEdge]) is the system's back, never the player's.
 */
fun playerSwipe(dx: Float, dy: Float, inEdge: Boolean): SheetDrag {
    if (inEdge) return SheetDrag.LEAVE
    return when (swipeAxis(dx, dy)) {
        SwipeAxis.DOWN -> SheetDrag.TAKE
        SwipeAxis.SIDEWAYS -> SheetDrag.LEAVE
        null -> if (dy < -SWIPE_LOCK_DP) SheetDrag.LEAVE else SheetDrag.WAIT
    }
}

// The queue's swipe up from the bottom of the player (user feedback 2026-11-25, items 87, 120 and 121)

/**
 * Where Android's own bottom gesture area starts in a window [height] px tall: above the larger of the navigation bar's
 * and the mandatory system gestures' bottom insets ([navigation], [gestures], px), with gestures or 3 buttons alike. A
 * finger landing below it is Android's Home or its buttons, never KJB's.
 */
fun systemBottomTop(height: Float, navigation: Float, gestures: Float): Float = height - maxOf(navigation, gestures)

/**
 * What the queue's swipe makes of a finger [dx], [dy] dp from where it landed, [landedY] px down the window, on the
 * player's bottom part (from just above Previous and Play down to the queue's handle): one that landed at or below
 * [systemTop] ([systemBottomTop]) is Android's, never the queue's; up first past [SWIPE_LOCK_DP] it drags the queue up
 * ([SheetDrag.TAKE]); down or sideways it is left to the player's drag down and the buttons; until then, wait.
 */
fun queueSwipe(dx: Float, dy: Float, landedY: Float, systemTop: Float): SheetDrag = when {
    landedY >= systemTop -> SheetDrag.LEAVE
    -dy > SWIPE_LOCK_DP && -dy > abs(dx) -> SheetDrag.TAKE
    swipeAxis(dx, dy) != null -> SheetDrag.LEAVE
    else -> SheetDrag.WAIT
}

/**
 * Where the queue's panel rests ([QueueDrag]), px down from where it shows whole: open (true) at 0, shut [closed] px
 * down, its top then at the window's foot.
 */
fun queueAnchors(closed: Float): DraggableAnchors<Boolean> = DraggableAnchors {
    true at 0f
    false at closed
}

/**
 * How open the queue is, from 0 shut to 1 open, its panel [offset] px down out of [closed]; shut while nothing is laid
 * out (no anchors yet: NaN, or nothing to go).
 */
fun queueShare(offset: Float, closed: Float): Float = if (offset.isNaN() || closed.isNaN() || closed <= 0f) 0f else (1f - offset / closed).coerceIn(0f, 1f)

/**
 * Whether the queue, let go [offset] px down out of [closed] at [velocity] px/s (down positive), settles open: flung up
 * faster than [fling] px/s it opens and flung down it shuts, from anywhere; else it opens past half way up.
 */
fun queueSettlesOpen(offset: Float, closed: Float, velocity: Float, fling: Float): Boolean = when {
    velocity < -fling -> true
    velocity > fling -> false
    else -> offset < closed / 2f
}

/**
 * The song the queue's handle names to TalkBack: the one after the song playing in [queue], or with [Repeat.ALL] the
 * first again after the last; none at the end otherwise, nor in a queue of one song.
 */
fun upNext(queue: Queue, repeat: Repeat): QueueItem? =
    queue.items.getOrNull(queue.index + 1) ?: queue.items.firstOrNull()?.takeIf { repeat == Repeat.ALL && queue.items.size > 1 }

/**
 * How much of a list's scroll the player takes once the list has had it ([available] px left over, down positive): a
 * finger's pull down ([byFinger]; never a fling's) on a list already at its top, one that has not [scrolled] since the
 * finger landed, while that finger is [held] on the player (it landed outside the gesture edges). A list that scrolled
 * keeps the whole drag, as a sheet's content does ([sheetDrag]).
 */
fun listPull(available: Float, scrolled: Boolean, byFinger: Boolean, held: Boolean): Float =
    if (byFinger && held && !scrolled && available > 0f) available else 0f

/**
 * How much of a finger's push up on a list ([available] px, up negative) the player takes before the list does: while a
 * list's pull holds it [pulled] px down, it goes back up first, never past where it rests; the rest scrolls the list.
 */
fun listPush(available: Float, pulled: Float, byFinger: Boolean): Float =
    if (byFinger && available < 0f && pulled > 0f) maxOf(available, -pulled) else 0f

/**
 * Whether the player takes a list's fling, all of it, so the list never flings under it: the fling after a list's pull
 * the player let go of ([letGo], known at the lift), or one that comes before the player has seen that lift (the list
 * handles the same lift first) while the pull still holds it [pulled] px down ([pulling]).
 */
fun listFling(letGo: Boolean, pulling: Boolean, pulled: Float): Boolean = letGo || (pulling && pulled > 0f)

/** Where the cover is when the finger has moved [dx]: [COVER_FOLLOW] of the way. */
fun coverShift(dx: Float): Float = dx * COVER_FOLLOW

/** The cover's tilt, in degrees, when the finger has moved [dx] dp. */
fun coverTilt(dx: Float): Float = dx / TILT_DP

/** What letting go after a drag of [dx] dp on [axis] does to the cover; down is the player's own ([playerSwipe]). */
fun swipeOutcome(axis: SwipeAxis?, dx: Float): SwipeOutcome = when {
    axis == SwipeAxis.SIDEWAYS && dx < -SWIPE_SKIP_DP -> SwipeOutcome.Skip(SkipWay.NEXT)
    axis == SwipeAxis.SIDEWAYS && dx > SWIPE_SKIP_DP -> SwipeOutcome.Skip(SkipWay.PREVIOUS)
    else -> SwipeOutcome.Return
}

/**
 * The song whose cover slides in for a skip [way] on the player [ui]: the one Next or Previous plays, as the player
 * decides it (Next on the last song goes to the first whatever Repeat says, LyrifyPlayer's sessionSeek; Previous wraps
 * round only with Repeat all, and past 3 s starts this song over). Null when no other song comes: a queue of one, the
 * first song's Previous, or Previous starting the song over. In a [book] the swipe goes by chapter, as the player's
 * buttons do: the part the chapter plays in ([toChapter]), put back when it was taken out of the queue; none inside the
 * part playing.
 */
fun incoming(ui: PlayerUi, way: SkipWay, positionMs: Long, book: BookNow? = null): QueueItem? {
    if (book != null) {
        val fresh = bookNowAt(book, positionMs)
        val chapter = (if (way == SkipWay.NEXT) nextChapter(fresh) else previousChapter(fresh)) ?: return null
        // Only a look at the part the step plays: the time is not kept.
        return ui.book.toChapter(fresh, chapter, ui.library, now = 0).book.current?.current?.takeIf { it.uid != ui.queue.current?.uid }
    }
    val items = ui.queue.items
    val at = when (way) {
        SkipWay.NEXT -> (ui.queue.index + 1).let { if (it < items.size) it else 0 }
        SkipWay.PREVIOUS -> if (positionMs > PREVIOUS_RESTARTS_MS) -1 else (ui.queue.index - 1).let { if (it >= 0) it else if (ui.repeat == Repeat.ALL) items.lastIndex else -1 }
    }
    return items.getOrNull(at)?.takeIf { it.uid != ui.queue.current?.uid }
}

/**
 * The covers read ahead while [ui]'s song plays ([rememberOwnNow]), in the order they are read: its own, then the songs
 * Next and Previous go to from its start, as the cover's swipe brings them in ([incoming]; past 3 s Previous starts the
 * song over, and a second one goes to the song before). In a book, the parts its chapter buttons go to, also one taken
 * out of the queue (BC1); a single file's chapters stay in its one part. Each file once, by the library's MediaStore id,
 * so its read skips the lookup by path, and at its version in [versions] ([CoverVersions]), the key the screens look it
 * up by (PW3).
 */
fun coversAhead(ui: PlayerUi, versions: Map<String, Int>): List<SongArt> {
    // At the part's start, a book's chapters are its parts: a single file's own chapters ([BookState]) never leave it.
    val book = ui.library?.let { library -> playingBook(ui.queue, library, ui.item.uid)?.let { bookNow(it.book, it.partIndex, 0, BookState(), library) } }
    // By path, not uid: each step puts a part taken out back as the queues' next new item, so two such parts share one.
    return (listOf(ui.item) + SkipWay.entries.mapNotNull { incoming(ui, it, positionMs = 0, book) })
        .distinctBy { it.song.path }
        .map { SongArt(it.song.path, ui.library?.resolver?.find(it.song)?.ref?.mediaStoreId, versions[it.song.path] ?: 0) }
}

/** Previous starts the song over once it has played this long (the player's own rule, LyrifyPlayer's MAX_SEEK_TO_PREVIOUS_MS). */
private const val PREVIOUS_RESTARTS_MS = 3_000L

/**
 * How far the cover travels to make way for the next one: the incoming cover waits with its near edge at the screen's
 * edge (half the flip [area], half the cover's [side], plus the player's side margin [edge]), so it slides in from there.
 */
fun coverTravel(area: Float, side: Float, edge: Float): Float = (area + side) / 2 + edge

/** Where the cover settles after [outcome]: a skip whose song [slides] in moves it a full [travel] aside; anything else springs back. */
fun settleShift(outcome: SwipeOutcome, slides: Boolean, travel: Float): Float = when {
    outcome is SwipeOutcome.Skip && slides -> if (outcome.way == SkipWay.NEXT) -travel else travel
    else -> 0f
}

/** What a finished swipe does once its cover has settled: skip, land on the song already playing, or spring back. */
enum class Settled { SKIP, LANDED, RETURN }

/**
 * A swipe that started on the queue item [startedOn] and has settled while [playingNow] plays: it skips only when
 * nothing moved meanwhile. A skip from elsewhere (a headset, the notification) that reached the song sliding in
 * ([coming]) lands it without a second skip; one that went anywhere else sends the cover back.
 */
fun settledSwipe(startedOn: Long, playingNow: Long, coming: Long?): Settled = when (playingNow) {
    startedOn -> Settled.SKIP
    coming -> Settled.LANDED
    else -> Settled.RETURN
}

/** Which song's cover shows beside the moving one: the next one when the cover moves left, the previous one when right. */
fun comingFrom(shift: Float): SkipWay? = when {
    shift < 0f -> SkipWay.NEXT
    shift > 0f -> SkipWay.PREVIOUS
    else -> null
}

/** One name on the line under a song's title: the tag's [text], or null for a missing tag, shown as its placeholder. */
data class MetaName(val text: String?) {
    /** A tag opens its page; a placeholder ("No artist", "No album") does nothing. */
    val tappable: Boolean get() = text != null
}

/** The line under a song's title: "Artist · Album", each as tagged (the same name twice included), or its placeholder. */
data class MetaLine(val artist: MetaName, val album: MetaName)

fun metaLine(artist: String?, album: String?): MetaLine = MetaLine(MetaName(artist?.trim()?.takeIf(String::isNotEmpty)), MetaName(album?.trim()?.takeIf(String::isNotEmpty)))

/** "Tap the cover for lyrics": once, when the player opens on a song's cover; a [book]'s cover never flips, so not there. */
fun flipHintOnOpen(ui: PlayerUiSettings, book: Boolean): Boolean = !book && !ui.flipHintShown && !ui.showLyrics

/**
 * Whether the flip area shows the lyrics: the side the user left songs on, the cover for a [book]'s part (books have no
 * lyrics), and the lyrics while the tour's lyrics step points at them ([touring]), for a book its calm state. The side
 * kept for songs is never changed by a book.
 */
fun showsLyrics(ui: PlayerUiSettings, book: Boolean, touring: Boolean): Boolean = touring || ui.showLyrics && !book

/**
 * The settings after a flip to the [lyrics] side or the cover. A [book]'s part flips only by the tour's cover chip, and
 * that keeps the side kept for songs.
 */
fun flipped(ui: PlayerUiSettings, lyrics: Boolean, book: Boolean): PlayerUiSettings = if (book) ui else ui.copy(showLyrics = lyrics)

/**
 * Whether the player's "⋯" offers Make a tone: for a song only. The tone editor reads the `.lrc` beside the file, and
 * nothing reads a book's part's, nor one's not known yet ([knownBookPart] null) while the library is read.
 */
fun makesTone(book: Boolean?): Boolean = book == false

/**
 * Whether the player's "⋯" offers Cut, under the song sheet's rule ([sheetRows]): for a [song] of the library (the
 * cutter takes only those) in a format every phone decodes ([CutFormats]), not a book's part, nor one not known yet
 * ([knownBookPart] null, [book]) while the library is read.
 */
fun cutsSong(song: Song?, book: Boolean?): Boolean = song != null && book == false && CutFormats.reads(song.path)

/** The links row and the progress bar each take a 48 dp touch area; this much clear space separates them, chips or not. */
private val LINKS_GAP = 16.dp
private val CHIPS_GAP = 16.dp
internal val TOUCH = 48.dp

/** The cover's and the lyrics' room, which the details under it take from, for the tests (PlayerExtrasRowTest). */
const val PLAYER_FLIP_TAG: String = "player flip"

fun linksToBarClearance(chips: Boolean): Dp = if (chips) minOf(LINKS_GAP, CHIPS_GAP) else LINKS_GAP

/** What the lyrics panel shows. */
sealed interface PanelLyrics {
    /** Timed lines with text, in time order. */
    data class Synced(val lines: List<LrcLine>) : PanelLyrics

    /** Lyrics without times, line by line. */
    data class Plain(val lines: List<String>) : PanelLyrics

    /** No lyrics yet, and a lookup is under way or due. */
    data object Finding : PanelLyrics

    /** "No lyrics yet", with Search. */
    data object None : PanelLyrics

    /** A book's part: books never have lyrics, so nothing is read or looked up for one, and nothing offered. */
    data object Book : PanelLyrics
}

/** The panel for a song whose `.lrc` holds [lrc] (null without one), and whose ledger entry has [status] (null without one). */
fun panelLyrics(lrc: String?, status: LyricsStatus?): PanelLyrics {
    if (lrc != null) {
        val timed = LrcFormat.parseLrclib(lrc).filter { it.text.isNotBlank() }
        if (timed.isNotEmpty()) return PanelLyrics.Synced(timed)
        val plain = lrc.removePrefix("\uFEFF").lines().map(String::trim).filter { it.isNotEmpty() && !HEADER_TAG.matches(it) }
        if (plain.isNotEmpty()) return PanelLyrics.Plain(plain)
        return PanelLyrics.None
    }
    return if (status == null || status == LyricsStatus.WRITING) PanelLyrics.Finding else PanelLyrics.None
}

private val HEADER_TAG = Regex("""^\[[a-zA-Z#]+:.*]$""")

/**
 * The line playing at [positionMs]: the last one that has started, or with others sharing its time the first of them
 * (they play together, [lineState]); -1 before the first.
 */
fun currentLine(lines: List<LrcLine>, positionMs: Long): Int {
    val last = lines.indexOfLast { it.timeMs <= positionMs }
    if (last < 0) return -1
    val time = lines[last].timeMs
    return lines.indexOfFirst { it.timeMs == time }
}

/** A time as the player shows it: "1:42", or "1:02:03" past an hour. */
fun clock(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    val hours = seconds / 3_600
    return if (hours > 0) String.format(Locale.ROOT, "%d:%02d:%02d", hours, seconds / 60 % 60, seconds % 60) else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

/**
 * The song's name on every player surface ([displayTitle]): the library's song's, else the tags of the file another app
 * opened ([PlayerUi.named]), else the file's name.
 */
fun shownTitle(ui: PlayerUi, settings: LibrarySettings): String = ui.named?.let { displayTitle(it, settings) } ?: ui.item.song.path.substringAfterLast('/')

/**
 * KJB's own song for the Now bar: as every surface names it ([displayTitle]), and its cover, by the library's MediaStore
 * id when it has one, so it is read with one MediaStore call (PW3). How far it is goes to the ring alone
 * ([OwnNowSource.progress]), so this stays one value while the song plays.
 */
fun ownNow(ui: PlayerUi?, settings: LibrarySettings): OwnNow? {
    if (ui == null) return null
    val path = ui.item.song.path
    return OwnNow(
        title = shownTitle(ui, settings),
        artist = ui.named?.artist,
        album = ui.named?.album,
        cover = SongArt(path, ui.song?.ref?.mediaStoreId),
        playing = ui.playing,
        path = path,
    )
}

/** Where the player's "⋯", its sleep chip and its lyrics panel lead: P2's extras ([PlayerExtrasUi]) and P3's lyrics. */
enum class PlayerRoute {
    ADD_TO,
    SPEED,
    REPEAT_PART,
    BOOKMARK,
    BOOKMARKS,
    PLAY_ON,
    MAKE_TONE,
    CUT,
    SHARE,
    SHARE_LYRICS,
    SEND,
    SONG_INFO,
    SLEEP,
    SEARCH_LYRICS,
    LYRICS_TEXT,
    MOVE_TO_TRASH,
}

// The Now bar's own player

/** KJB's own player for the Now bar; also keeps the screens connected to the player while the app is in view. */
@Composable
fun rememberOwnNow(): OwnNowSource {
    val context = LocalContext.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    LifecycleStartEffect(connection) {
        connection.attach()
        onStopOrDispose { connection.detach() }
    }
    val store = remember(context) { Lyrify.settings(context) }
    val settings by store.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val ui by connection.ui.collectAsStateWithLifecycle()
    // Read only where the ring is drawn: a tick redraws the ring, not the shell that holds this (PW1).
    val clock = rememberClockState(ui?.playing == true)
    ExtrasToasts()
    AutoplayMessage(ui)
    // Read-along times a paired book's part as it plays, only while KJB is visible (B3): a part change while stopped starts nothing.
    val playingPart = ui?.let { playingBook(it.queue, it.library, it.item.uid) }
    LifecycleStartEffect(playingPart?.book?.id, playingPart?.partIndex) {
        val played = playingPart?.let { lifecycle.coroutineScope.launch { ReadAlong.played(context, it.book.id, it.partIndex) } }
        onStopOrDispose { played?.cancel() }
    }
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val shown by rememberUpdatedState(settings.playerUi.recentQueueHintShown)
    // "Your last queue is in Recent", the first time a new queue pushes one there.
    LaunchedEffect(connection) {
        connection.toRecent.collect {
            if (shown) return@collect
            store.update { it.copy(playerUi = it.playerUi.copy(recentQueueHintShown = true)) }
            toasts.show(Toast(resources.getString(R.string.player_recent_hint), R.drawable.ic_history))
        }
    }
    // The covers of the song playing and of the songs a skip brings in, read ahead here, the player open or not (the
    // Now bar is not drawn under it), one at a time and the song's own first, so they never hold up its cover: after a
    // Next or a Previous each screen draws the new cover in its first frame, with no fade (PW3). The song's own at the
    // player's size is the cover that grows out of the Now bar (PW1's prewarm). The window's width, at most the
    // player's largest cover ([COVER_MAX]): the player never draws a larger one.
    val versions by CoverVersions.versions.collectAsState()
    val density = LocalDensity.current
    val playerPx = minOf(LocalWindowInfo.current.containerSize.width, with(density) { COVER_MAX.roundToPx() })
    val barPx = with(density) { ORB_COVER.roundToPx() }
    val ahead = ui?.let { coversAhead(it, versions) }.orEmpty()
    LaunchedEffect(ahead, playerPx, barPx) {
        if (playerPx > 0) ahead.forEach { art -> coverAheadRequests(context, art, playerPx, barPx).forEach { context.imageLoader.execute(it) } }
    }
    return OwnPlayer(ownNow(ui, settings.library), connection) { ui?.let { ringShare(it.positionAt(clock.value), it.durationMs) } ?: 0f }
}

private class OwnPlayer(override val now: OwnNow?, private val connection: PlayerConnection, private val share: () -> Float) : OwnNowSource {
    override val progress: Float get() = share()

    override fun playPause() = connection.playPause()
}

/** Elapsed realtime, ticking while [running], for positions that move on. */
@Composable
internal fun rememberClock(running: Boolean, everyMs: Long = 250): Long = rememberClockState(running, everyMs).value

/**
 * [rememberClock] as a state, for a reader that draws or derives: read in a draw lambda, a tick redraws without
 * recomposing; read in a derivedStateOf, only a change of what it derives recomposes. Each tick lands on the frame after
 * [everyMs], so a reader that draws moves as the screen draws.
 */
@Composable
internal fun rememberClockState(running: Boolean, everyMs: Long = 250): State<Long> {
    // Only while the app is started: with the screen off or the app in the background it never wakes the app, and it
    // catches up as the app comes back (council u2, round 3).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(SystemClock.elapsedRealtime(), running, everyMs, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = SystemClock.elapsedRealtime()
            while (running) {
                delay(everyMs)
                // A frame wait that never ends while it plays: a Compose or Espresso test lets it go, so the screen can
                // settle even on a short clip's 16 ms tick.
                withInfiniteAnimationFrameMillis {}
                value = SystemClock.elapsedRealtime()
            }
        }
    }
}

// The player

/**
 * The player, over everything; it closes itself when nothing is loaded, once the queues are read. The shell's [settings],
 * already read: its first frame is the player, never a blank page while they are read again (u2fix).
 */
@Composable
fun PlayerView(settings: Settings) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    val store = remember(context) { Lyrify.settings(context) }
    val ui = connection.ui.collectAsStateWithLifecycle().value
    // On a cold start the queues are read after the player opens: it waits for them, and closes only if nothing loads.
    LaunchedEffect(connection) {
        connection.awaitNothingLoaded()
        nav.close(FullScreen.Player)
    }
    // Opened over a field with the keyboard up (Search, as a Camp's join or a tap that plays opens it): the field lets
    // go, so the keyboard goes down and never covers the controls or the queue's handle (u2fix).
    val focus = LocalFocusManager.current
    val headed = LocalLayerHeaded.current
    LaunchedEffect(headed) { if (headed) focus.clearFocus(force = true) }
    if (ui == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }
    val scope = rememberCoroutineScope()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val close = { nav.close(FullScreen.Player) }
    var lyricsRoute by remember { mutableStateOf<PlayerRoute?>(null) }
    // The side songs show, turned at once by a tap: the settings keep it in the background, never holding the turn up on
    // the disk. While a turn's write runs they are not followed, so the older side of a quick turn and back never shows
    // again; once none runs they are read from the store as they are now, whoever wrote them (a failed write too), and
    // followed (u2fix, round 2).
    var lyricsSide by rememberSaveable { mutableStateOf(settings.playerUi.showLyrics) }
    var writing by remember { mutableIntStateOf(0) }
    LaunchedEffect(store) {
        snapshotFlow { writing == 0 }.collectLatest { idle -> if (idle) store.settings.collect { lyricsSide = it.playerUi.showLyrics } }
    }
    val extras = rememberPlayerExtras()
    // A book's part, however it plays: its cover only, never the lyrics (LyricsViews.kt songLyrics), nor Share lyrics. Not
    // known yet while the library is read (null): no lyrics read, the flip as for a song.
    val book = knownBookPart(ui.item.song.path, ui.library)
    val bookPart = book == true
    val lyricsShare = if (book != false) null else rememberLyricsShare(ui.item.song.path, LocalLyrics.current.ledger.entries[ui.item.song.path])
    val route: (PlayerRoute) -> Unit = { route ->
        when (route) {
            // The lyrics panel's Search and "Aa" (LyricsViews.kt).
            PlayerRoute.SEARCH_LYRICS, PlayerRoute.LYRICS_TEXT -> lyricsRoute = route
            else -> extras.route(route, ui, settings.library, lyricsShare)
        }
    }
    val queue = remember(scope) { QueueDrag(scope) }
    // On top: no view over the player and its queue's panel down (council u2, round 3). Read in the slots that use it,
    // so the queue starting and ending recomposes those alone.
    val onTop by remember(nav, queue) { derivedStateOf { nav.state.views.lastOrNull() == FullScreen.Player && !queue.shown } }
    val reduced = LocalReducedMotion.current
    // A Camp (CampScreen.kt): the Campfire header and the Camp's row while it plays here; Next, Previous and seeks go
    // where the Camp says ([rememberCampSteer]).
    val campView = rememberCampView()
    val inCamp = campPlayer(campView)
    var campSheet by rememberSaveable(stateSaver = CampSheetSaver) { mutableStateOf<CampSheet?>(null) }
    // The Camp row's More: the player's "⋯" on this phone's own copy of what plays (fx5).
    var campMore by remember { mutableStateOf<SongRef?>(null) }
    // The Camp's reaction picker, open or not: its button ends the title row, the picker hangs from it (CampScreen.kt).
    // Closed again as each Camp starts.
    var reacting by rememberSaveable(inCamp) { mutableStateOf(false) }
    // The cover's scale, which a Camp's "Turn it up 🔊" thumps (CampReactions).
    val thump = remember { Animatable(1f) }
    // Where the picker hangs from and how far it may reach, in the box under the Camp's header: the title row's foot and
    // the Camp row's (design 5.1).
    val details = remember { Kept<LayoutCoordinates?>(null) }
    var pickerTop by remember { mutableIntStateOf(0) }
    var pickerFoot by remember { mutableIntStateOf(0) }
    fun footIn(row: LayoutCoordinates) = details.value?.localPositionOf(row, Offset(0f, row.size.height.toFloat()))?.y?.roundToInt() ?: 0
    val steer = rememberCampSteer(campView, ui) { campSheet = CampSheet.Next }
    val startsCamp = rememberHuddleState()?.friends?.isNotEmpty() == true && book == false && !inCamp && !campRejoin(campView)
    // Book mode (BooksScreen.kt): the chapter playing, and the chapter sheet.
    val bookNow = rememberBookNow(ui)
    var chapterSheet by remember { mutableStateOf(false) }

    // "Tap the cover for lyrics", once, when the player first opens on the cover: once it has finished growing out of the
    // Now bar, so neither the write coming back nor the toast lands in the middle of the transform (u2fix).
    val container = LocalContainer.current
    // Whether it is a book's part as known once it has grown: a cold open reads the library meanwhile (round 2).
    val bookOnceGrown by rememberUpdatedState(book)
    LaunchedEffect(Unit) {
        if (container != null) snapshotFlow { container.visibility.transition.run { currentState == targetState } }.first { it }
        val first = store.settings.first().playerUi
        // Already turned to the lyrics by a tap while it grew: the write may not be back yet, and the hint is not needed.
        if (!lyricsSide && flipHintOnOpen(first, bookOnceGrown != false)) {
            store.update { it.copy(playerUi = it.playerUi.copy(flipHintShown = true)) }
            toasts.show(Toast(resources.getString(R.string.player_flip_hint), R.drawable.ic_lyrics))
        }
    }

    Box(Modifier.fillMaxSize()) {
        PlayerFrame(onClose = close) {
            Backdrop(ui.item.song.path, ui.song?.ref?.mediaStoreId)
            UnderQueue(queue) {
                Column(
                    Modifier
                        .fillMaxSize()
                        // The queue over it (QueuePanel): the player shrinks back a little as it comes up.
                        .graphicsLayer {
                            if (reduced) return@graphicsLayer
                            val scale = 1f - QUEUE_BEHIND_SHRINK * queue.share
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        }
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    if (inCamp) CampHeader(campView, onClose = close, onSettings = { campSheet = CampSheet.Settings }, onMembers = { campSheet = CampSheet.Members }) else PlayerTopBar(ui, shownTitle(ui, settings.library), lyricsShare, tone = makesTone(book), cut = cutsSong(ui.song, book), onClose = close, onRoute = route, onCamp = if (startsCamp) ({ campSheet = CampSheet.Start() }) else null)
                    CampBars()
                    Box(Modifier.weight(1f).onGloballyPositioned { details.value = it }) {
                        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 4.dp)) {
                            // In a Camp, its reactions float up from the song's details over the cover (CampScreen.kt).
                            Box(Modifier.weight(1f).testTag(PLAYER_FLIP_TAG)) {
                                // The tour's Synced lyrics step turns the cover to the lyrics while it points at them; the side kept
                                // stays as the user left it.
                                val lyricsShown = showsLyrics(settings.playerUi.copy(showLyrics = lyricsSide), bookPart, touring = LocalTour.current?.state?.stop == TourStop.LYRICS)
                                FlipArea(
                                    ui = ui,
                                    showLyrics = lyricsShown,
                                    flips = !bookPart,
                                    onFlip = { lyrics ->
                                        if (lyrics) StatsGraph.interactions(context).lyrics(ui.item.song.path)
                                        if (!bookPart) lyricsSide = lyrics
                                        writing++
                                        scope.launch {
                                            store.update { it.copy(playerUi = flipped(it.playerUi, lyrics, bookPart)) }
                                            writing--
                                        }
                                    },
                                    onSeek = { at -> if (steer != null) steer(CampAction.SEEK, at) else connection.seekTo(at) },
                                    onPlay = connection::play,
                                    // In a book the swipe goes by chapter, as the buttons under it do.
                                    book = bookNow,
                                    onNext = {
                                        when {
                                            steer != null -> steer(CampAction.NEXT, null)
                                            bookNow != null -> chapterStep(connection, ui, bookNow, forward = true)
                                            else -> connection.next()
                                        }
                                    },
                                    onPrevious = {
                                        when {
                                            steer != null -> steer(CampAction.PREVIOUS, null)
                                            bookNow != null -> chapterStep(connection, ui, bookNow, forward = false)
                                            else -> connection.previous()
                                        }
                                    },
                                    onRoute = route,
                                    modifier = Modifier.fillMaxSize().graphicsLayer {
                                        scaleX = thump.value
                                        scaleY = thump.value
                                    },
                                )
                                if (inCamp) CampReactions(campView, Modifier.matchParentSize(), thump.takeUnless { lyricsShown })
                            }
                            CampDetails(
                                details = {
                                    TitleAndLinks(
                                        ui,
                                        settings.library,
                                        bookNow,
                                        react = if (inCamp) ({ CampReactButton(campView, reacting) { reacting = it } }) else null,
                                        face = if (inCamp) ({ rememberHuddleState()?.let { CampAddedFace(campView, it, Modifier.align(Alignment.CenterStart)) } }) else null,
                                        onTop = onTop,
                                        onTitleRow = { pickerTop = footIn(it) },
                                    ) { chapterSheet = true }
                                    if (inCamp) rememberHuddleState()?.let { CampDedicationChip(campView, it) }
                                    // A friend playing this song, or its artist, now (Huddle).
                                    ui.song?.takeIf { bookNow == null }?.let { PlayerFriendChip(it.title, it.artist) }
                                    PlayerChips(ui, extras, inCamp)
                                    Spacer(Modifier.height(LINKS_GAP))
                                },
                                // The part's handles go with the bar their stems reach into.
                                seek = {
                                    if (!inCamp) PartHandles(ui, extras)
                                    ProgressBar(ui, onTop = onTop, onSeek = { at -> if (steer != null) steer(CampAction.SEEK, at) else connection.seekTo(at) }, marks = { BarMarks(ui, inCamp); ChapterTicks(ui) })
                                },
                            )
                            QueueSwipe(ui, settings.library, queue) {
                                MainRow(ui, settings, connection, bookNow, steer = steer)
                                if (inCamp) CampRow(campView, ui, onQueue = { campSheet = CampSheet.Queue }, onLibrary = { nav.select(DockTab.LIBRARY) }, onMore = { campMore = it }, onEnd = { campSheet = if (campView.phase == CampPhase.HOSTING) CampSheet.End else CampSheet.Leave }, modifier = Modifier.onGloballyPositioned { pickerFoot = footIn(it) }) else SecondaryRow(ui, connection, onQueue = queue::open, onLibrary = { nav.select(DockTab.LIBRARY) }, book = bookNow, onChapters = { chapterSheet = true })
                            }
                        }
                    // Drawn last, over the details and both rows under them.
                    if (inCamp) CampPickerLayer(campView, campSocial(campView, rememberHuddleState() ?: HuddleState()), reacting, { reacting = it }, pickerTop, pickerFoot)
                    }
                }
            }
            // A Camp's rain, and its closing line as it ends (CampScreen.kt).
            if (inCamp || campView.phase == CampPhase.ENDED) CampRainHost()
            // The message floats down from under the top bar, over the cover, as the prototype's does; the controls stay clear.
            ToastSlot(Modifier.statusBarsPadding().padding(top = PLAYER_BAR + 6.dp).padding(horizontal = 12.dp), float = ToastFloat.DOWN)
        }
        QueuePanel(queue) { QueueSheet(onClose = queue::close) }
    }
    if (chapterSheet) ChapterSheet(ui) { chapterSheet = false }
    lyricsRoute?.let { PlayerLyricsSheet(it, ui) { lyricsRoute = null } }
    PlayerExtrasHost(extras, ui)
    CampSheetsHost(campSheet) { campSheet = it }
    campMore?.let { own ->
        val mine = ui.copy(item = ui.item.copy(song = own), song = ui.library?.resolver?.find(own) ?: ui.song)
        PlayerMenuSheet(mine, shownTitle(ui, settings.library), lyricsShare, tone = false, cut = false, onDismiss = { campMore = null }, onRoute = { extras.route(it, mine, settings.library, lyricsShare) }, camp = true)
    }
}

/**
 * The player's bottom part, from just above Previous and Play down to the queue's handle under the second row (user
 * feedback 2026-11-25, items 87, 120 and 121; the dash alone since fx10, the next song said to TalkBack only): a finger
 * landing on it that goes up first ([queueSwipe]) brings the queue up with it pixel for pixel ([QueueDrag.follow], user
 * feedback 2026-11-26 item 134), and let go it settles open or shut ([QueueDrag.lift]), as YouTube Music's does; a tap
 * on the handle opens it too, and the Queue button stays its twin.
 * Android's Home gesture is never KJB's: the handle sits above both the navigation bar and the system gestures' bottom
 * insets, nothing is excluded from Android's gestures, and a finger landing in that area ([systemBottomTop]) is left
 * alone, with gestures or 3 buttons alike. A drag down, or sideways, stays the player's drag ([PlayerFrame]) and the
 * buttons'.
 */
@Composable
internal fun QueueSwipe(ui: PlayerUi, names: LibrarySettings, queue: QueueDrag, controls: @Composable ColumnScope.() -> Unit) {
    val window = LocalWindowInfo.current
    val navigation = WindowInsets.navigationBars
    val gestures = WindowInsets.mandatorySystemGestures
    val place = remember { Kept<LayoutCoordinates?>(null) }
    Column(
        Modifier
            .onGloballyPositioned { place.value = it }
            .pointerInput(queue) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val systemTop = systemBottomTop(window.containerSize.height.toFloat(), navigation.getBottom(this).toFloat(), gestures.getBottom(this).toFloat())
                    // The finger read in the window, where the panel is drawn: the player under it shrinks back as the
                    // queue comes up, so a move read here would run ahead of the finger (review 2026-11-26).
                    val landedY = place.value?.localToWindow(down.position)?.y ?: down.position.y
                    var lastY = landedY
                    queue.land(down, inEdge = false)
                    var moved = Offset.Zero
                    var mine = SheetDrag.WAIT
                    while (mine != SheetDrag.LEAVE) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        queue.track(change)
                        if (!change.pressed) break
                        val y = place.value?.localToWindow(change.position)?.y ?: change.position.y
                        if (mine == SheetDrag.WAIT) {
                            // Taken first by something under it (a seek button held): theirs to the lift.
                            if (change.isConsumed) {
                                mine = SheetDrag.LEAVE
                            } else {
                                moved += change.positionChange()
                                mine = queueSwipe(moved.x / density, moved.y / density, landedY, systemTop)
                                // Taken: the queue comes up from where the finger is, the lock's 12 dp included.
                                if (mine == SheetDrag.TAKE) queue.follow(y - landedY)
                            }
                        } else {
                            queue.follow(y - lastY)
                        }
                        lastY = y
                        if (mine == SheetDrag.TAKE) change.consume()
                    }
                    if (mine == SheetDrag.TAKE) queue.lift(DRAG_FLING_DP.dp.toPx())
                }
            },
    ) {
        controls()
        val title = upNext(ui.queue, ui.repeat)?.let { playingTitle(it, live = null, ui.library, names) }
        val label = if (title != null) stringResource(R.string.player_next_open, title) else stringResource(R.string.player_queue_open)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                // Above Android's gesture area where it is taller than the navigation bar the player already keeps clear of.
                .windowInsetsPadding(WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom))
                .padding(bottom = 6.dp)
                .clip(RoundedCornerShape(12.dp))
                // Slimmer than 48 dp to see; Compose still takes a touch 48 dp tall around it, the buttons above keeping theirs.
                .clickable(role = Role.Button, onClick = queue::open)
                .semantics { contentDescription = label }
                .height(QUEUE_HANDLE),
        ) {
            Box(Modifier.size(32.dp, 3.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.55f), CircleShape))
        }
    }
}

/**
 * The player under the queue ([content]), out of TalkBack's tree while the queue shows over it, so TalkBack stays in the
 * queue. Read here, in a scope of its own: the queue starting and ending recomposes this, never the whole player (u2fix).
 */
@Composable
private fun UnderQueue(queue: QueueDrag, content: @Composable () -> Unit) {
    Box(if (queue.shown) Modifier.clearAndSetSemantics { } else Modifier) { content() }
}

/**
 * The queue over the player ([QueueDrag], user feedback 2026-11-26 item 134; mockup player/preview-player-queue-v1.html,
 * .qpanel): a panel from under the status bar to above the navigation bar, 8 dp in, that follows the finger up from the
 * player's bottom part ([QueueSwipe]) and down from its top or its list at its top, over the player dimmed behind it.
 * Drawn beside the player's frame ([PlayerFrame]), never in it, so the player's own drag down and its lists never see a
 * finger on the queue. Shut, nothing of it is drawn or composed but the room it measures ([QueueDrag.anchor]); shown, the
 * dim takes every touch off the panel and a tap on it shuts it (.qdim), as back does; a finger landing in Android's
 * bottom gesture area ([systemBottomTop]) never moves it (items 120 and 121), and TalkBack goes to its handle in a pane
 * named Queue with a dismiss. [content] fills it under its handle.
 */
@Composable
internal fun QueuePanel(queue: QueueDrag, content: @Composable () -> Unit) {
    // Open, it shows whole from under the status bar: from there to the window's foot is the way it goes shut.
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top)).padding(top = QUEUE_GAP).onSizeChanged { queue.anchor(it.height.toFloat()) })
    if (!queue.shown) return
    BackHandler(onBack = queue::close)
    // Its sheet comes the frame after it shows: the frame a drag starts in moves the panel alone, never held up building
    // the whole list (u2fix).
    var filled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { filled = true }
    val chrome = LocalChromeColors.current
    val colors = MaterialTheme.colorScheme
    val pane = stringResource(R.string.queue_title)
    val window = LocalWindowInfo.current
    val navigation = WindowInsets.navigationBars
    val gestures = WindowInsets.mandatorySystemGestures
    val place = remember { Kept<LayoutCoordinates?>(null) }
    // What TalkBack had on the player (the queue's handle, the Queue button) leaves its tree as the queue shows.
    val handle = remember { FocusRequester() }
    LaunchedEffect(Unit) { handle.requestFocus() }
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(chrome.scrim, alpha = queue.share) }
            .clickable(interactionSource = null, indication = null, onClickLabel = stringResource(R.string.queue_close), onClick = queue::close),
    )
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
            .padding(top = QUEUE_GAP)
            .padding(horizontal = QUEUE_GAP)
            .navigationBarsPadding()
            .padding(bottom = QUEUE_GAP)
            .graphicsLayer { translationY = queue.state.offset.takeUnless { it.isNaN() } ?: size.height }
            .onGloballyPositioned { place.value = it }
            .nestedScroll(queue.lists)
            .pointerInput(queue) {
                dragsDown(
                    queue,
                    edge = { at ->
                        val y = place.value?.localToWindow(at)?.y ?: at.y
                        y >= systemBottomTop(window.containerSize.height.toFloat(), navigation.getBottom(this).toFloat(), gestures.getBottom(this).toFloat())
                    },
                    letGo = { queue.lift(DRAG_FLING_DP.dp.toPx()) },
                )
            }
            .shadow(16.dp, RoundedCornerShape(32.dp), ambientColor = chrome.shadow, spotColor = chrome.shadow)
            .background(chrome.sheet, RoundedCornerShape(32.dp))
            .semantics {
                paneTitle = pane
                dismiss {
                    queue.close()
                    true
                }
            },
    ) {
        Box(
            Modifier
                .align(Alignment.CenterHorizontally)
                .focusRequester(handle)
                .focusable()
                .semantics { contentDescription = pane }
                .padding(vertical = 12.dp)
                .size(36.dp, 4.dp)
                .background(colors.onSurfaceVariant.copy(alpha = 0.4f), CircleShape),
        )
        if (filled) CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}

/**
 * The player's frame, around all of it: dragged down from anywhere on it, it follows the finger, shrinking and rounding
 * as it goes ([dragPeek]; with reduced motion it stays put and fades instead, so a drag never closes it unseen), and let
 * go it closes ([onClose]) or springs back ([PlayerDrag]). Closing into the Now bar, the drag is held where the finger
 * left it and goes as the card closes ([closeHeld]), so the player carries on from there into the bar. Whatever on the
 * player takes a drag first keeps it: the seek bar, the A-B handles, the cover's sideways swipe, a list scrolling; a list
 * already at its top hands a pull down over. A finger landing in the system's gesture edge is the system's back. For
 * TalkBack it is a pane named Player; its dismiss is on the chevron ([PlayerCloseButton]), the node TalkBack focuses.
 */
@Composable
internal fun PlayerFrame(onClose: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    val drag = remember(scope) { PlayerDrag(scope) }
    val density = LocalDensity.current
    val fling = with(density) { DRAG_FLING_DP.dp.toPx() }
    val momentum = with(density) { CLOSE_MOMENTUM_DP.dp.toPx() }
    val container = LocalContainer.current
    val close by rememberUpdatedState(onClose)
    val letGo = rememberUpdatedState { drag.lift(fling, momentum, container, reduced, close) }
    // Shown again while it was leaving (opened again at once), the player comes back whole.
    val headed = LocalLayerHeaded.current
    LaunchedEffect(headed) {
        if (!headed) return@LaunchedEffect
        container?.rest(scope)
        drag.reset()
    }
    // The cover, drawn above everything while the transform runs, takes the frame's drag shrink from here (containerCover).
    DisposableEffect(container, drag) {
        if (container != null) container.frameScale = { drag.peek(container).scale }
        onDispose { container?.frameScale = { 1f } }
    }
    // The system's gesture edges (back), in the window, and where the player sits in it: a finger landing there is the system's.
    val direction = LocalLayoutDirection.current
    val gestures = WindowInsets.systemGestures
    val window = LocalWindowInfo.current
    val origin = remember { Kept(Offset.Zero) }
    val edge = rememberUpdatedState { at: Offset ->
        inGestureEdge(origin.value.x + at.x, window.containerSize.width.toFloat(), gestures.getLeft(density, direction).toFloat(), gestures.getRight(density, direction).toFloat())
    }
    val pane = stringResource(R.string.player_pane)
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { drag.height = it.height.toFloat() }
            .onGloballyPositioned { origin.value = it.positionInWindow() }
            .graphicsLayer {
                if (reduced) {
                    alpha = reducedDragAlpha(drag.offset.value, size.height)
                    return@graphicsLayer
                }
                val peek = drag.peek(container)
                translationY = peek.shiftY
                scaleX = peek.scale
                scaleY = peek.scale
                shape = RoundedCornerShape(PEEK_CORNER * peek.corner)
                clip = peek.corner > 0f
            }
            .nestedScroll(drag.lists)
            .pointerInput(drag) { dragsDown(drag, edge = { edge.value(it) }, letGo = { letGo.value() }) }
            .semantics { paneTitle = pane }
            .background(MaterialTheme.colorScheme.background),
        content = content,
    )
}

/**
 * Each finger on the player, seen after everything on it has had it (the Main pass, children first): one that nothing
 * took and that goes down first ([playerSwipe]) drags [drag] (the player, or the queue over it), every move of it the
 * drag's from then on; its lift, or that of a finger whose list handed its pull over ([DownDrag.lists]), lets go
 * ([letGo]). A finger landing in the system's gesture [edge] is left alone.
 */
private suspend fun PointerInputScope.dragsDown(drag: DownDrag, edge: (Offset) -> Boolean, letGo: () -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val inEdge = edge(down.position)
        drag.land(down, inEdge)
        var moved = Offset.Zero
        var mine = SheetDrag.WAIT
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            drag.track(change)
            if (!change.pressed) break
            if (mine == SheetDrag.WAIT) {
                // Taken first by something on it (the seek bar, the cover's skip, a list): it is theirs to the lift.
                if (change.isConsumed) {
                    mine = SheetDrag.LEAVE
                } else {
                    moved += change.positionChange()
                    mine = playerSwipe(moved.x / density, moved.y / density, inEdge)
                }
            }
            if (mine == SheetDrag.TAKE) {
                drag.follow(change.positionChangeIgnoreConsumed().y)
                change.consume()
            }
        }
        letGo()
    }
}

/**
 * Something a finger drags down on the player ([dragsDown]) or a list at its top pulls down ([lists]): the player itself
 * ([PlayerDrag]) or the queue over it ([QueueDrag]). It follows the finger from where it is drawn ([drawn]), never above
 * where it rests (0) nor below [most], and [letGo] tells the speed the finger left it at.
 */
@Stable
internal abstract class DownDrag {
    private val tracker = VelocityTracker()

    // The finger on it: whether it landed outside the gesture edges (only then may a list hand its pull over), whether
    // the list under it has scrolled since, whether it follows the finger and by a list's pull, and how far down it has
    // taken it (ahead of the frame drawn).
    private var held = false
    private var scrolled = false
    protected var dragging = false
    protected var byList = false
    protected var at = 0f

    // A list's pull let go at the lift: the list's fling, before the lift is seen here or after, is the drag's ([listFling]).
    private var flingTaken = false

    /** Where it is drawn now, px down from where it rests. */
    protected abstract val drawn: Float

    /** The furthest down it goes, px. */
    protected open val most: Float get() = Float.POSITIVE_INFINITY

    /** Draws it [to] px down. */
    protected abstract fun moveTo(to: Float)

    /** A finger lands, in the system's gesture edge ([inEdge]) or not: nothing is taken yet. */
    fun land(down: PointerInputChange, inEdge: Boolean) {
        held = !inEdge
        scrolled = false
        flingTaken = false
        tracker.resetTracking()
        tracker.addPointerInputChange(down)
    }

    /** Each move of that finger, whoever takes it: the speed it lets go at. */
    fun track(change: PointerInputChange) = tracker.addPointerInputChange(change)

    /** [dy] px further down (up when negative), between where it rests and [most]; returns how far it went. */
    fun follow(dy: Float): Float {
        val from = if (dragging) at else drawn
        dragging = true
        at = (from + dy).coerceIn(0f, most)
        moveTo(at)
        return at - from
    }

    /** The finger lifts: the speed (px/s, down positive) a drag, its own or a list's pull, let go at; null with none. */
    protected fun letGo(): Float? {
        held = false
        if (!dragging) return null
        val velocity = tracker.calculateVelocity().y
        tracker.resetTracking()
        flingTaken = byList && at > 0f
        dragging = false
        byList = false
        return velocity
    }

    /** A list on it: pulled down at its top, it moves the drag ([listPull]); pushed back up, the drag goes home first ([listPush]). */
    val lists = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            val push = listPush(available.y, if (byList) at else 0f, byFinger = source == NestedScrollSource.UserInput)
            return if (push == 0f) Offset.Zero else Offset(0f, follow(push))
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed.y != 0f) scrolled = true
            val pull = listPull(available.y, scrolled, byFinger = source == NestedScrollSource.UserInput, held = held)
            if (pull == 0f) return Offset.Zero
            byList = true
            return Offset(0f, follow(pull))
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (!listFling(flingTaken, byList, at)) return Velocity.Zero
            flingTaken = false
            return available
        }
    }
}

/**
 * The player dragged down ([PlayerFrame]): by a finger nothing on it took ([follow]), or by a list at its top pulled
 * further down ([lists]). It follows the finger ([dragPeek]); let go, it closes past a quarter of its [height] or on a
 * fling down ([dragCloses]), else springs back on [Motion.close] at the finger's speed. Closing into the Now bar, it is
 * held where the finger left it and the container transform takes it on with the finger's speed ([Container.letGo]);
 * falling away, it leaves from where the finger left it ([dragLetGo]).
 */
@Stable
private class PlayerDrag(private val scope: CoroutineScope) : DownDrag() {
    val offset = Animatable(0f)
    var height = 0f

    override val drawn: Float get() = offset.value

    override fun moveTo(to: Float) {
        scope.launch { offset.snapTo(to) }
    }

    /** How the frame draws the drag closing into the bar with [container] ([Container.held]), or as it is with none. */
    fun peek(container: Container?): Peek = container?.held(offset.value, height) ?: dragPeek(offset.value, height)

    /**
     * The finger lifts: a drag, its own or a list's pull, lets go ([dragLetGo]), handing its speed to the [container]
     * transform when it closes into the Now bar, at most [momentum] px/s.
     */
    fun lift(fling: Float, momentum: Float, container: Container?, reduced: Boolean, close: () -> Unit) {
        val velocity = letGo() ?: return
        when (dragLetGo(dragCloses(at, velocity, height, fling), intoBar = container != null, reduced = reduced)) {
            DragLetGo.BACK -> scope.launch { offset.animateTo(0f, Motion.close(), initialVelocity = velocity) }
            DragLetGo.INTO_BAR -> {
                container?.letGo(closeVelocity(velocity, momentum), scope)
                close()
            }
            DragLetGo.AWAY -> close()
        }
    }

    /** Back to where it rests, as the player shows again. */
    suspend fun reset() {
        dragging = false
        byList = false
        if (offset.value != 0f) offset.animateTo(0f, Motion.close())
    }
}

/**
 * The queue over the player (PQ2, user feedback 2026-11-26 item 134, as YouTube Music's): its panel ([QueuePanel]) rises
 * with a finger swiping up from the player's bottom part ([QueueSwipe]) and goes down with one dragging it down, from
 * its top or from its list at its top ([dragsDown], [lists]), pixel for pixel; let go, it settles open or shut by where
 * it is and the finger's speed ([queueSettlesOpen]) on a spring that carries that speed on. Its [state] rests on two
 * anchors ([queueAnchors]) set from where the panel shows ([anchor]).
 */
@Stable
internal class QueueDrag(private val scope: CoroutineScope) : DownDrag() {
    val state = AnchoredDraggableState(initialValue = false)

    override val most: Float get() = state.anchors.positionOf(false).takeUnless { it.isNaN() } ?: 0f

    override val drawn: Float get() = state.offset.takeUnless { it.isNaN() } ?: most

    /** How open it is, 0 to 1 ([queueShare]); read where it is drawn, as it changes every frame of a drag. */
    val share: Float get() = queueShare(state.offset, most)

    /** Whether the panel shows: open, opening, or on its way, up or down; changes only as it starts and ends. */
    val shown: Boolean by derivedStateOf { state.targetValue || share > 0f }

    override fun moveTo(to: Float) {
        // Before the panel is laid out there is nowhere to go.
        if (state.anchors.size == 0) return
        scope.launch { state.anchoredDrag { dragTo(to) } }
    }

    /** The panel's room, [closed] px from where it shows whole to the window's foot: the way it goes shut. */
    fun anchor(closed: Float) = state.updateAnchors(queueAnchors(closed), state.targetValue)

    /** The finger lifts: a drag lets go, open past half way or flung up, else shut ([queueSettlesOpen]); [fling] px/s. */
    fun lift(fling: Float) {
        val velocity = letGo() ?: return
        settle(queueSettlesOpen(at, most, velocity, fling), velocity)
    }

    /** Opens it (the queue's handle tapped, the Queue button). */
    fun open() = settle(open = true, velocity = 0f)

    /** Shuts it (back, a tap on the dim around it, a song's page opened from it). */
    fun close() = settle(open = false, velocity = 0f)

    /**
     * Settles open or shut from where it is, at [velocity] px/s (down positive), on [Motion.close]. Flung hard at an
     * anchor the spring would run past it and back; the panel stops there instead, never above open nor below shut.
     */
    fun settle(open: Boolean, velocity: Float) {
        scope.launch {
            state.anchoredDrag(open) { anchors, target ->
                animate(state.requireOffset(), anchors.positionOf(target), velocity, Motion.close()) { value, speed -> dragTo(value.coerceIn(0f, most), speed) }
            }
        }
    }
}

/**
 * Behind the top of the player: the cover blurred into a glow that fades into the page by 60% of the height, one
 * seamless gradient with no edge anywhere (the glow and its tint are masked to nothing, never cut at a box's edge), light
 * or dark. It cross-fades from song to song (a song read ahead shows at once) and to a cover Covers & tags changed; it
 * is drawn from a small image (the blur hides it) kept apart from the cover's own sizes ([backdropRequest]), and only
 * once the player has finished growing out of the Now bar, so the transform never re-blurs on every frame. By the
 * library's [mediaStoreId] when it has one. Android 11 has no blur: there it is a soft gradient from the primary
 * container, as Companion Now's ([CoverBackdrop]), never the small cover sharp at the screen's width (u2fix).
 */
@Composable
internal fun Backdrop(path: String, mediaStoreId: Long?) {
    val context = LocalContext.current
    val surface = MaterialTheme.colorScheme.background
    val reduced = LocalReducedMotion.current
    val container = LocalContainer.current
    val arriving = container != null && container.visibility.transition.run { currentState != targetState }
    val shown by animateFloatAsState(if (arriving) 0f else 1f, motion(tween(Motion.FADE_IN_MS * 2), reduced), label = "backdrop")
    // Keyed by the cover's version too: a cover Covers & tags changed cross-fades in, never the old glow from memory. A
    // song whose small cover is in memory (read ahead before a skip, PW3) shows at once, as the player's cover does.
    val art = backdropArt(path, mediaStoreId)
    val colors = MaterialTheme.colorScheme
    Crossfade(art.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }, Modifier.fillMaxWidth().fillMaxHeight(BACKDROP_SHARE).graphicsLayer { alpha = shown }, animationSpec = if (context.imageLoader.memoryCache?.get(backdropCoverKey(art)) != null) snap() else tween(if (reduced) Motion.REDUCED_MS else Motion.OPEN_MS), label = "backdrop") { cover ->
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    // The prototype's tint keeps the top bar readable over any cover.
                    drawRect(Brush.verticalGradient(0f to surface.copy(alpha = 0.72f), 0.3f to surface.copy(alpha = 0.24f), 0.66f to surface.copy(alpha = 0.34f), 1f to surface.copy(alpha = 0.6f)))
                    // Then all of it fades to nothing, smoothly, so the page shows through with no line.
                    drawRect(Brush.verticalGradient(0f to Color.Black, 0.4f to Color.Black, 0.7f to Color.Black.copy(alpha = 0.55f), 0.88f to Color.Black.copy(alpha = 0.15f), 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                },
        ) {
            if (cover != null) {
                val request = remember(cover, context) { backdropRequest(context, cover) }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.5f
                            scaleY = 1.5f
                        }
                        .blur(46.dp, BlurredEdgeTreatment.Unbounded)
                        .alpha(0.7f),
                )
            } else {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(colors.primaryContainer, colors.surface))))
            }
        }
    }
}

/**
 * The rows the player's "⋯" shows. A [song] of the library has Share (one button, Song or Lyrics asked from it when it
 * has lyrics), Send to a friend (Huddle), More like this, Keep this mood (or Stop keeping this mood, 4.2) and Move
 * to trash, as on its sheet (a file another app opened has none of them); Go to album and Go to artist when the song
 * has their pages ([album], [artist]); Make a tone when [tone] ([makesTone]), and Cut right after it when [cut]
 * ([cutsSong]); Bookmarks, the list, right after Bookmark while what plays has [bookmarks]. Keep this mood only where it
 * can keep one ([mood]): not on the live Camp's own queue, which keeps the Camp's order ([app.lyrify.player.QueueBook.moodOn]).
 * A Camp's More ([camp]) has Add to, Share, Send to a friend and Song info only.
 */
fun playerMenuRows(song: Boolean, album: Boolean, artist: Boolean, tone: Boolean, cut: Boolean, bookmarks: Boolean = false, mood: Boolean = true, camp: Boolean = false): List<SheetRow> = SheetRow.entries.filter { row ->
    // In a Camp (fx5): only what leaves the Camp's playing as it is.
    if (camp && row !in CAMP_MENU) return@filter false
    when (row) {
        SheetRow.BOOKMARKS -> bookmarks
        SheetRow.ALBUM -> album
        SheetRow.ARTIST -> artist
        SheetRow.TONE -> tone
        SheetRow.CUT -> cut
        SheetRow.KEEP_MOOD -> song && mood
        SheetRow.SHARE, SheetRow.SEND, SheetRow.MOVE_TO_TRASH, SheetRow.MORE_LIKE -> song
        // The lists' own ([sheetRows]): the player has the heart, the lyrics and the queue on its face, and Song info holds Edit tags.
        SheetRow.NOT_NOW, SheetRow.NEVER, SheetRow.WHY, SheetRow.FAVOURITE, SheetRow.PLAY_NEXT, SheetRow.LYRICS, SheetRow.EDIT_TAGS,
        SheetRow.COVERS_TAGS, SheetRow.BOOK, SheetRow.REMOVE_FROM_QUEUE, SheetRow.REMOVE_FROM_PLAYLIST, SheetRow.HIDE,
        -> false
        else -> true
    }
}

/** The player's "⋯" rows a Camp's More keeps ([playerMenuRows]): none that changes how the Camp plays here. */
private val CAMP_MENU = setOf(SheetRow.ADD_TO, SheetRow.SHARE, SheetRow.SEND, SheetRow.SONG_INFO)

/**
 * The chevron, "From Album · Name", and "⋯", which opens the player's menu as a sheet ([PlayerMenuSheet]). Outside a
 * Camp, Start a Camp's campfire before "⋯" ([onCamp], button B). Dragged down, as anywhere on it, the player follows
 * ([PlayerFrame]).
 */
@Composable
private fun PlayerTopBar(ui: PlayerUi, title: String, lyricsShare: LyricsShare?, tone: Boolean, cut: Boolean, onClose: () -> Unit, onRoute: (PlayerRoute) -> Unit, onCamp: (() -> Unit)?) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = PLAYER_BAR)
            .padding(horizontal = 8.dp),
    ) {
        PlayerCloseButton(onClose)
        // Where it plays from, without the time the queue started that the queue lists add; "Autoplay · after Road trip"
        // once Autoplay keeps the music going after the queue's end. A friend's card names its sender as it is: "From Wren".
        val queueName = ui.queue.name ?: ui.queue.source.name.takeIf { ui.queue.source.kind == SourceKind.HUDDLE } ?: sourceLabel(context, ui.queue.source, ui.queue.items.size)
        val name = if (ui.item.suggested == Suggested.AUTOPLAY) stringResource(R.string.suggest_from_autoplay, queueName) else queueName
        val bold = if (ui.item.suggested == Suggested.AUTOPLAY) stringResource(R.string.suggest_autoplay) else name
        Text(
            fromLine(stringResource(R.string.player_from, name), bold, MaterialTheme.colorScheme.onSurface),
            style = SourceStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        onCamp?.let { CampfireButton(it) }
        ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.player_more), { menu = true })
    }
    if (menu) PlayerMenuSheet(ui, title, lyricsShare, tone, cut, onDismiss = { menu = false }, onRoute = onRoute)
}

/**
 * The player's "⋯": the song sheet ([SongMenuSheet], user feedback 2026-11-25 item 86; every list's since 4.3) with
 * [playerMenuRows]'s rows, each closing the sheet and doing what it did in the old menu. "Song info and tags" opens Song
 * info, which has Edit tags at its foot. A file another app opened has no head, as it is not in the library.
 */
@Composable
private fun PlayerMenuSheet(
    ui: PlayerUi,
    title: String,
    lyricsShare: LyricsShare?,
    tone: Boolean,
    cut: Boolean,
    onDismiss: () -> Unit,
    onRoute: (PlayerRoute) -> Unit,
    camp: Boolean = false,
) {
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    val song = ui.song
    val album = song?.let(::albumKey)
    val pages = song?.let { ui.library?.artistsOf(it) }.orEmpty().map { it.name }
    val liveCamp by CampPart.liveCamp.collectAsStateWithLifecycle()
    val rows = playerMenuRows(
        song != null,
        album != null,
        pages.isNotEmpty(),
        tone,
        cut,
        bookmarks = rememberPlayingMarks(ui).isNotEmpty(),
        mood = !onLiveCamp(ui.queue, liveCamp),
        camp = camp,
    )
    SongMenuSheet(
        song = song,
        title = title,
        artists = pages,
        rows = rows,
        onArtist = { name -> onDismiss(); nav.open(Page.Artist(name)) },
        onAlbum = album?.let { at -> { onDismiss(); nav.open(Page.Album(at)) } },
        onShareLyrics = lyricsShare?.let { { onDismiss(); onRoute(PlayerRoute.SHARE_LYRICS) } },
        onDismiss = onDismiss,
        player = ui,
    ) { row ->
        onDismiss()
        when (row) {
            SheetRow.ADD_TO -> onRoute(PlayerRoute.ADD_TO)
            SheetRow.SHARE -> onRoute(PlayerRoute.SHARE)
            SheetRow.SEND -> onRoute(PlayerRoute.SEND)
            SheetRow.MORE_LIKE -> song?.let { nav.open(Page.MoreLike(SeedKind.SONG, it.path)) }
            SheetRow.KEEP_MOOD -> connection.keepMood(ui.queue.mood == null)
            SheetRow.SPEED -> onRoute(PlayerRoute.SPEED)
            SheetRow.SLEEP -> onRoute(PlayerRoute.SLEEP)
            SheetRow.REPEAT_PART -> onRoute(PlayerRoute.REPEAT_PART)
            SheetRow.BOOKMARK -> onRoute(PlayerRoute.BOOKMARK)
            SheetRow.BOOKMARKS -> onRoute(PlayerRoute.BOOKMARKS)
            SheetRow.PLAY_ON -> onRoute(PlayerRoute.PLAY_ON)
            // KJB's equalizer (AudioScreens.kt); the phone's own sound effects open from inside it.
            SheetRow.EQUALIZER -> nav.show(FullScreen.Equalizer)
            SheetRow.TONE -> onRoute(PlayerRoute.MAKE_TONE)
            // The song sheet's cutter, over the player.
            SheetRow.CUT -> onRoute(PlayerRoute.CUT)
            // Song info, with Edit tags at its foot (the tag editor over the player; Back comes back here).
            SheetRow.SONG_INFO -> onRoute(PlayerRoute.SONG_INFO)
            SheetRow.MOVE_TO_TRASH -> onRoute(PlayerRoute.MOVE_TO_TRASH)
            else -> Unit
        }
    }
}

/**
 * A row of the player's "⋯" sheet in its part, half a row wide (left alone, the whole row): the sheet's row ([ActionRow])
 * on a card of its own, as tall as the other in its row. [description] is what TalkBack says instead of its words.
 */
@Composable
internal fun RowScope.MenuTile(@DrawableRes icon: Int, text: String, onClick: () -> Unit, supporting: String? = null, description: String? = null) {
    ActionRow(
        icon,
        text,
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(14.dp))
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        supporting = supporting,
        onClick = onClick,
    )
}

/**
 * The cover, and the lyrics panel on its back, in the free space: a tap flips it (a short 3D turn; a crossfade under
 * reduced motion), the "Lyrics" chip and the round cover chip are its visible twins; a book's part never [flips], so its
 * cover has neither tap nor chip ([showsLyrics]). A sideways swipe on the cover skips (twins: Previous and Next; in a
 * [book], by chapter); a drag down closes the player, as anywhere on it ([PlayerFrame]; twin: the chevron).
 */
@Composable
private fun FlipArea(
    ui: PlayerUi,
    showLyrics: Boolean,
    flips: Boolean,
    onFlip: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    onPlay: () -> Unit,
    book: BookNow?,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onRoute: (PlayerRoute) -> Unit,
    modifier: Modifier,
) {
    val reduced = LocalReducedMotion.current
    val turn = remember { Animatable(if (showLyrics) 180f else 0f) }
    LaunchedEffect(showLyrics, reduced) {
        val target = if (showLyrics) 180f else 0f
        if (reduced) turn.snapTo(target) else turn.animateTo(target, tween(Motion.FLIP_MS, easing = Motion.Flip))
    }
    val fade = remember { Animatable(if (showLyrics) 1f else 0f) }
    LaunchedEffect(showLyrics, reduced) { fade.animateTo(if (showLyrics) 1f else 0f, tween(if (reduced) FADE_MS else 0)) }
    val density = LocalDensity.current.density
    // Which faces are composed changes only at the turn's middle (and as the fade starts and ends): the angle and the fade
    // themselves are read where they are drawn, so the turn recomposes nothing on its other frames (u2fix).
    val lyricsShown by remember(reduced) { derivedStateOf { if (reduced) fade.value > 0.5f else turn.value > 90f } }
    val backComposed by remember(reduced) { derivedStateOf { lyricsShown || reduced && fade.value > 0f } }
    BoxWithConstraints(modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth - 8.dp, maxHeight - 8.dp, COVER_MAX).coerceAtLeast(72.dp)
        val area = maxWidth
        if (!lyricsShown || reduced) {
            Box(
                Modifier.size(side).graphicsLayer {
                    rotationY = if (reduced) 0f else turn.value
                    cameraDistance = CAMERA * density
                    alpha = if (reduced) 1f - fade.value else 1f
                },
            ) {
                CoverFace(ui, side, area, enabled = !lyricsShown, onFlip = if (flips) { { onFlip(true) } } else null, onNext, onPrevious, book, onFlipBack = { onFlip(false) })
                // Friends playing this very song now, stuck on the cover's corner away from the flip chip (Huddle).
                ui.song?.takeIf { book == null }?.let { CoverFriends(it.title, it.artist, Modifier.align(Alignment.BottomStart).offset((-12).dp, 12.dp)) }
            }
        }
        if (backComposed) {
            Box(
                Modifier.fillMaxSize().tourTarget(TourStop.LYRICS).graphicsLayer {
                    rotationY = if (reduced) 0f else turn.value - 180f
                    cameraDistance = CAMERA * density
                    alpha = if (reduced) fade.value else 1f
                },
            ) { LyricsPanel(ui, enabled = lyricsShown, onFlipBack = { onFlip(false) }, onSeek = onSeek, onPlay = onPlay, onRoute = onRoute) }
        }
    }
}

/** The song sliding in after a completed skip: the cover stays aside until the player plays it. */
private data class Landing(val way: SkipWay, val item: QueueItem)

/**
 * The cover and its swipe ([swipeAxis] to [settleShift]): it follows the finger and tilts; the next or previous song's
 * cover rides in beside it from the screen's edge; past [SWIPE_SKIP_DP] it finishes the way (the prototype's 0.2 s ease)
 * and only then plays that song, with the incoming cover already in place, so nothing jumps. Short of it, or with no
 * song to slide in (Previous starting the song over, the end of the queue), it springs back. In a [book] it goes by
 * chapter, as [onNext] and [onPrevious] do there: the part they go to slides in, and for a chapter in the same file the
 * cover springs back. A tap flips to the lyrics
 * ([onFlip]; null for a book: no tap, no chip). The turn starts at once, never waiting for a second tap: one soon after
 * turns it back ([onFlipBack]) and makes the song a favourite ([doubleTapFavourite]; a book's part too, as its heart
 * does). A drag down is the player's own ([PlayerFrame]): the cover lets it go, and settles back if it was still moving.
 */
@Composable
internal fun CoverFace(
    ui: PlayerUi,
    side: Dp,
    area: Dp,
    enabled: Boolean,
    onFlip: (() -> Unit)?,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    book: BookNow? = null,
    onFlipBack: () -> Unit = {},
) {
    val density = LocalDensity.current
    val reduced = LocalReducedMotion.current
    val chrome = LocalChromeColors.current
    val scope = rememberCoroutineScope()
    val travel = with(density) { coverTravel(area.toPx(), side.toPx(), PLAYER_EDGE.toPx()) }
    val shape = RoundedCornerShape(COVER_CORNER)
    val shadow = with(density) { COVER_SHADOW.toPx() }
    val settle = motion(tween<Float>(Motion.SETTLE_MS, easing = Motion.Ease), reduced)
    // The cover's place in px: the finger's while it drags, then the settling animation's.
    val shift = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var landing by remember { mutableStateOf<Landing?>(null) }
    val arrived = landing?.item?.uid == ui.item.uid
    LaunchedEffect(arrived) {
        if (arrived) {
            shift.snapTo(0f)
            landing = null
        }
    }
    // A song the player did not move to (one it could not play): the cover comes back after a moment.
    LaunchedEffect(landing) {
        if (landing == null) return@LaunchedEffect
        delay(LANDING_WAIT_MS)
        landing = null
        shift.animateTo(0f, settle)
    }
    val latest by rememberUpdatedState(ui)
    val actions by rememberUpdatedState(listOf(onNext, onPrevious))
    val latestBook by rememberUpdatedState(book)
    val place = { if (arrived) 0f else dragging ?: shift.value }
    // Which side the cover is moving to changes rarely; reading it so does not recompose on every pixel.
    val moving by remember { derivedStateOf { comingFrom(dragging ?: shift.value) } }
    val way = if (arrived) null else landing?.way ?: moving
    val beside = remember(moving, ui.item.uid, ui.queue, ui.repeat, book) {
        moving?.let { incoming(ui, it, ui.positionAt(SystemClock.elapsedRealtime()), book) }
    }
    val neighbour = if (arrived) null else landing?.item ?: beside
    val label = stringResource(if (onFlip != null) R.string.player_cover else R.string.book_cover, ui.named?.title ?: ui.item.song.path.substringAfterLast('/'))
    val context = LocalContext.current
    val incoming by remember(context) { HuddleGraph.files(context).incoming }.collectAsStateWithLifecycle()
    val streaming by remember(context) { HuddleGraph.files(context).streaming }.collectAsStateWithLifecycle()
    val reason = campWaitWords(ui.item.song, incoming, streaming, rememberCampView())
    val wait = stringResource(reason)
    // A double tap on a temporary copy the host lets this phone keep asks to save it, then loves the saved song (fx14); asked
    // of this song only.
    var saving by remember(ui.item.song) { mutableStateOf(false) }
    val taps = LocalDoubleTaps.current
    Box(Modifier.fillMaxSize()) {
        if (neighbour != null && way != null) {
            val from = if (way == SkipWay.NEXT) travel else -travel
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = place() + from
                        shadowElevation = shadow
                        this.shape = shape
                        ambientShadowColor = chrome.shadowStrong
                        spotShadowColor = chrome.shadowStrong
                    },
            ) { SongCover(SongArt(neighbour.song.path, ui.library?.resolver?.find(neighbour.song)?.ref?.mediaStoreId), size = side, shape = shape) }
        }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val x = place()
                    translationX = x
                    rotationZ = coverTilt(x / COVER_FOLLOW / density.density)
                    shadowElevation = shadow
                    this.shape = shape
                    ambientShadowColor = chrome.shadowStrong
                    spotShadowColor = chrome.shadowStrong
                }
                .clip(shape)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startedOn = latest.item.uid
                        val start = shift.value
                        scope.launch { shift.stop() }
                        var axis: SwipeAxis? = null
                        var moved = Offset.Zero
                        var lifted = false
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.changedToUp()) {
                                lifted = true
                                break
                            }
                            moved += change.positionChange()
                            if (axis == null) axis = swipeAxis(moved.x / density.density, moved.y / density.density)
                            if (axis == SwipeAxis.SIDEWAYS) {
                                change.consume()
                                dragging = start + coverShift(moved.x)
                                continue
                            }
                            if (axis == null) {
                                // Not clear yet: wait and see, unless the player's drag down took this move first.
                                awaitPointerEvent(PointerEventPass.Final)
                                if (!change.isConsumed) continue
                            }
                            // Down: the player's drag ([PlayerFrame]), never a skip. A cover the finger caught on its way
                            // goes back, as after a tap.
                            if (landing == null && shift.value != 0f) scope.launch { shift.animateTo(0f, settle) }
                            return@awaitEachGesture
                        }
                        val outcome = if (lifted) swipeOutcome(axis, moved.x / density.density) else SwipeOutcome.Return
                        val from = dragging ?: shift.value
                        val now = latest
                        val coming = (outcome as? SwipeOutcome.Skip)?.let { incoming(now, it.way, now.positionAt(SystemClock.elapsedRealtime()), latestBook) }
                        val (next, previous) = actions
                        scope.launch {
                            shift.snapTo(from)
                            dragging = null
                            shift.animateTo(settleShift(outcome, slides = coming != null, travel = travel), settle)
                            if (outcome !is SwipeOutcome.Skip) return@launch
                            // The song changes only now, with its cover in place, and only if nothing else moved it meanwhile.
                            when (settledSwipe(startedOn, latest.item.uid, coming?.uid)) {
                                Settled.SKIP -> {
                                    if (coming != null) landing = Landing(outcome.way, coming)
                                    if (outcome.way == SkipWay.NEXT) next() else previous()
                                }
                                Settled.LANDED -> landing = coming?.let { Landing(outcome.way, it) }
                                Settled.RETURN -> shift.animateTo(0f, settle)
                            }
                        }
                    }
                }
                // This phone's own copy (a Camp song still arriving has none yet: no heart, the reason said; fx5).
                .doubleTapFavourite((campOwnSong(ui.item.song, incoming)?.let(FavouriteTarget::Song) ?: FavouriteTarget.Unavailable(wait, if (reason == R.string.camp_wait_download) R.drawable.ic_download else R.drawable.ic_info, ask = { saving = true }.takeIf { reason == R.string.camp_save_ask || reason == R.string.huddle_keep_ask })).takeIf { enabled }, onSecond = onFlipBack.takeIf { onFlip != null })
                .then(if (onFlip != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onFlip) else Modifier)
                .semantics { contentDescription = label },
        ) {
            // Its corners follow its size, so growing out of the Now bar's orb or shrinking into it, it rounds smoothly.
            SongCover(SongArt(ui.item.song.path, ui.song?.ref?.mediaStoreId), containerCover(LocalContainer.current), size = side, shape = remember(side) { CoverShape(COVER_CORNER, side) }, at = CoverAt.PLAYER)
        }
        if (onFlip != null) FlipChip(Modifier.align(Alignment.BottomEnd).padding(12.dp), enabled, onFlip)
    }
    if (saving) CampSaveAsk(ui.item.song, onDismiss = { saving = false }) { saved -> taps?.favourite(FavouriteTarget.Song(saved)) }
}

/**
 * The chevron that closes the player ([onClose]), with TalkBack's dismiss on it: the labelled, clickable node TalkBack
 * focuses, so the dismiss reaches it (review 2026-11-17: on the player's unnamed frame it never did).
 */
@Composable
internal fun PlayerCloseButton(onClose: () -> Unit) {
    val label = stringResource(R.string.player_close)
    ChromeIconButton(
        R.drawable.ic_keyboard_arrow_down,
        label,
        onClose,
        modifier = Modifier.semantics {
            dismiss(label) {
                onClose()
                true
            }
        },
    )
}

/** "From [name]" with the name in semibold on-surface, as the prototype's .src b. */
private fun fromLine(text: String, name: String, nameColor: Color): AnnotatedString = buildAnnotatedString {
    append(text)
    val at = text.lastIndexOf(name)
    if (at >= 0) addStyle(SpanStyle(color = nameColor, fontWeight = FontWeight.SemiBold), at, at + name.length)
}

/**
 * The "Lyrics" chip on the cover's corner: the visible twin of a tap on the cover. One line, as wide as its word, even on
 * a cover too small for it (fx5: over the Camp's small cover on 4.2 r4 it broke into "Lyri / cs").
 */
@Composable
private fun FlipChip(modifier: Modifier, enabled: Boolean, onFlip: () -> Unit) {
    val chrome = LocalChromeColors.current
    val label = stringResource(R.string.player_show_lyrics)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .wrapContentWidth(Alignment.End, unbounded = true)
            .minimumInteractiveComponentSize()
            .heightIn(min = 36.dp)
            .shadow(6.dp, CircleShape, ambientColor = chrome.shadow, spotColor = chrome.shadow)
            .clip(CircleShape)
            .background(chrome.glassSolid, CircleShape)
            .border(1.dp, chrome.glassEdge, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onFlip)
            .semantics { contentDescription = label }
            .padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Icon(painterResource(R.drawable.ic_lyrics), contentDescription = null, tint = LocalBrandColors.current.highlight, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.player_lyrics_chip), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/**
 * The back of the cover: synced lines that scroll with the current one lit (a tap jumps there), plain lyrics as still
 * text, or the state ("Finding lyrics", "No lyrics yet" with Search). Its header holds the status pill, "Aa" and
 * "Full screen"; the round cover chip flips back. The `.lrc` next to the song is read off the main thread, again
 * whenever its ledger entry changes. A book's part (shown only by the tour's lyrics step) has a calm "No lyrics for
 * books", with no pill, "Aa", "Full screen" or Search.
 */
@Composable
internal fun LyricsPanel(ui: PlayerUi, enabled: Boolean, onFlipBack: () -> Unit, onSeek: (Long) -> Unit, onPlay: () -> Unit, onRoute: (PlayerRoute) -> Unit) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val path = ui.item.song.path
    val entry = LocalLyrics.current.ledger.entries[path]
    val book = knownBookPart(path, ui.library)
    val lyrics = rememberSongLyrics(path, LocalLyrics.current.ledger.entries, book)
    // Quote's card, above the lyrics' kinds: it stays open with its song when the next one's lyrics are another kind.
    val quote = remember { mutableStateOf<Quote?>(null) }
    Column(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 14.dp, end = 4.dp)) {
            // The room left by Aa and Full screen, which keep theirs whatever the text size: a long status ends in "…".
            Box(Modifier.weight(1f)) {
                when {
                    book != false -> Unit
                    lyrics == PanelLyrics.Finding -> StatusPill(stringResource(R.string.player_finding_lyrics), tone = null, leading = { BrandGlyph(width = 12.dp, sweeping = true) })
                    entry != null -> StatusPill(entry.status)
                }
            }
            if (book == false) {
                AaButton(enabled) { onRoute(PlayerRoute.LYRICS_TEXT) }
                LyrifyButton(stringResource(R.string.player_full_screen), {
                    StatsGraph.interactions(context).lyrics(path)
                    nav.show(FullScreen.FullLyrics)
                }, kind = ButtonKind.GHOST, icon = R.drawable.ic_open_in_full, compact = true, enabled = enabled)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (val shown = lyrics) {
                // Each song's own lines, follow and place: never the old song's laid against the next one's clock.
                is PanelLyrics.Synced -> key(path) {
                    SyncedLyrics(shown.lines, ui::positionAt, ui.playing, enabled, PanelLine, PanelFrame, ui = ui, entry = entry, quote = quote) { line ->
                        val tap = lineTap(line, ui.playing)
                        onSeek(tap.seekMs)
                        if (tap.play) onPlay()
                    }
                }
                is PanelLyrics.Plain -> StillLyrics(shown.lines, PanelStill, PaddingValues(start = 22.dp, end = 22.dp, bottom = 64.dp), ui, entry, quote, enabled)
                PanelLyrics.Finding -> PanelState(stringResource(R.string.player_finding_lyrics), sweeping = true, action = null)
                // Search myself needs the library's song, as on full screen.
                PanelLyrics.None -> PanelState(stringResource(R.string.player_no_lyrics), action = if (ui.song != null) ({ onRoute(PlayerRoute.SEARCH_LYRICS) }) else null)
                PanelLyrics.Book -> PanelState(stringResource(R.string.book_no_lyrics), action = null)
                null -> Unit
            }
            CoverChip(ui, Modifier.align(Alignment.BottomEnd).padding(10.dp), enabled, onFlipBack)
        }
    }
    quote.value?.let { QuoteSheet(it) { quote.value = null } }
}

/** The panel's state: the brand glyph (sweeping while lyrics are being found), [title], and Search when there is an [action]. */
@Composable
internal fun PanelState(title: String, sweeping: Boolean = false, action: (() -> Unit)?) {
    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
        BrandGlyph(width = 28.dp, sweeping = sweeping)
        Text(title, style = LyricsStateTitle, textAlign = TextAlign.Center)
        if (action != null) LyrifyButton(stringResource(R.string.player_search_lyrics), action, kind = ButtonKind.SECONDARY, icon = R.drawable.ic_search, compact = true)
    }
}

/** The round cover chip in the panel's corner: the visible twin of the flip back. */
@Composable
private fun CoverChip(ui: PlayerUi, modifier: Modifier, enabled: Boolean, onFlipBack: () -> Unit) {
    val chrome = LocalChromeColors.current
    val label = stringResource(R.string.player_show_cover, ui.named?.title ?: ui.item.song.path.substringAfterLast('/'))
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(TOUCH)
            .clip(CircleShape)
            .background(chrome.glassSolid, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onFlipBack)
            .semantics { contentDescription = label },
    ) { SongCover(SongArt(ui.item.song.path), size = 36.dp, shape = CircleShape) }
}

/**
 * The title, across the player's whole width, centred on up to two lines (fx5, the owner's 4.2 r4 test: Share and Send
 * squeezed it; they are the "⋯" sheet's first tiles, and a Camp's More), then "Artist · Album" as one line of words, cut
 * at its end so the artist comes whole first: each tag opens its page (a tag of several artists asks which first), in the
 * secondary ink and without an underline; a missing tag shows its placeholder ("No artist", "No album") in the quieter
 * ink and does nothing ([metaLine]). A song that is not on the phone says so. In a Camp (4.5, the owner's mockup) the
 * [react] button ends the title's row (laid out at [onTitleRow]), as much room kept at its start, so the title keeps the middle, on one
 * line, and with it the [face] of who added the song starts the row in that room (design 1B); both reach past the row's
 * top and foot, so the row is no taller than the title and the cover keeps its size. A title or line too long for its
 * width is one line that scrolls the way its words read while the player is [onTop], each song from its start; with
 * Reduce motion it ends in dots as above.
 */
@Composable
internal fun TitleAndLinks(ui: PlayerUi, settings: LibrarySettings, book: BookNow?, react: (@Composable () -> Unit)? = null, face: (@Composable BoxScope.() -> Unit)? = null, onTop: Boolean = true, onTitleRow: (LayoutCoordinates) -> Unit = {}, onChapters: () -> Unit) {
    val nav = LocalNavigator.current
    val colors = MaterialTheme.colorScheme
    val song = ui.song
    // A long title and artist line are one line that scrolls, as in other players (the owner, 2026-12-13); with Reduce
    // motion they end in dots. Covered or closing, they hold still at their start, laid out the same.
    val moves = !LocalReducedMotion.current
    val scrolls = huddleMoves() && onTop
    Box(Modifier.onGloballyPositioned(onTitleRow).fillMaxWidth().padding(top = 12.dp)) {
        // A book: the chapter playing, else the book's title (BooksScreen.kt).
        val title = book?.let { now -> if (now.chapter >= 0) chapterTitle(now.chapters, now.chapter) else now.book.title } ?: shownTitle(ui, settings)
        // A new marquee for each song, so it waits from its start again.
        key(ui.item.uid, title) {
            CompositionLocalProvider(LocalLayoutDirection provides wordsDirection(title, LocalLayoutDirection.current)) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    // One line in a Camp, as the mockup draws it: two in the narrower row would shrink the cover (fx10).
                    maxLines = if (react != null || moves) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (react != null) TOUCH else 0.dp)
                        // Clipped as the marquee draws, so its bounds (TalkBack's box) are the room it shows in, not its whole words.
                        // Not on top it waits for focus, which a title never takes, so it rests at its start.
                        .then(if (moves) Modifier.clipToBounds().basicMarquee(iterations = Int.MAX_VALUE, animationMode = if (scrolls) MarqueeAnimationMode.Immediately else MarqueeAnimationMode.WhileFocused, repeatDelayMillis = MARQUEE_PAUSE_MS, initialDelayMillis = MARQUEE_START_MS, velocity = MARQUEE_SPEED) else Modifier),
                )
            }
        }
        if (react != null) {
            Box(Modifier.matchParentSize().wrapContentHeight(unbounded = true), contentAlignment = Alignment.CenterEnd) {
                react()
                face?.invoke(this)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = TOUCH)) {
        val opened = ui.opened
        if (song == null && opened != null && (opened.artist != null || opened.album != null)) {
            // A file another app opened that the library lacks (player/OpenedFiles.kt): its own tags, which open no page.
            val meta = metaLine(opened.artist, opened.album)
            val words = "${meta.artist.text ?: stringResource(R.string.player_no_artist)} · ${meta.album.text ?: stringResource(R.string.player_no_album)}"
            key(ui.item.uid, words) {
                CompositionLocalProvider(LocalLayoutDirection provides wordsDirection(words, LocalLayoutDirection.current)) {
                    Text(
                        words,
                        style = MetaStyle,
                        color = colors.outline,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (moves) Modifier.clipToBounds().basicMarquee(iterations = Int.MAX_VALUE, animationMode = if (scrolls) MarqueeAnimationMode.Immediately else MarqueeAnimationMode.WhileFocused, repeatDelayMillis = MARQUEE_PAUSE_MS, initialDelayMillis = MARQUEE_START_MS, velocity = MARQUEE_SPEED) else Modifier,
                    )
                }
            }
            return@Row
        }
        if (song == null) {
            // Without tags of its own, it says where it came from.
            PlayerLink(stringResource(if (ui.queue.source.kind == SourceKind.OPENED) R.string.open_queue else R.string.player_not_on_phone), onClick = null, Modifier)
            return@Row
        }
        if (book != null) {
            // "Chapter 7 of 22" opens the chapter sheet; a book without chapters shows its title.
            PlayerLink(chapterOf(book) ?: book.book.title, onChapters.takeIf { book.chapters.isNotEmpty() }, Modifier.weight(1f, fill = false))
            book.book.author?.let { author ->
                Text("·", style = MetaStyle, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
                PlayerLink(author, onClick = null, Modifier.weight(1f, fill = false))
            }
            return@Row
        }
        val meta = metaLine(song.artist, song.album)
        // A tag of several artists asks which one first (ArtistNames.kt).
        val artists = remember(ui.library, song) { ui.library?.artistsOf(song)?.map { it.name }.orEmpty() }
        val album = albumKey(song)?.takeIf { meta.album.tappable }
        ArtistLink(artists, { nav.open(Page.Artist(it)) }) { go ->
            val tapped = TextLinkStyles(SpanStyle(color = colors.onSurfaceVariant, fontWeight = FontWeight.Medium), pressedStyle = SpanStyle(background = colors.onSurface.copy(alpha = 0.12f)))
            val line = buildAnnotatedString {
                val artist = meta.artist.text ?: stringResource(R.string.player_no_artist)
                val onArtist = go?.takeIf { meta.artist.tappable }
                if (onArtist != null) withLink(LinkAnnotation.Clickable("artist", tapped) { onArtist() }) { append(artist) } else withStyle(SpanStyle(color = colors.outline)) { append(artist) }
                withStyle(SpanStyle(color = colors.onSurfaceVariant)) { append(" · ") }
                val name = meta.album.text ?: stringResource(R.string.player_no_album)
                if (album != null) withLink(LinkAnnotation.Clickable("album", tapped) { nav.open(Page.Album(album)) }) { append(name) } else withStyle(SpanStyle(color = colors.outline)) { append(name) }
            }
            if (!moves) {
                Text(line, style = MetaStyle, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
                return@ArtistLink
            }
            // basicMarquee moves only the drawing, so a tap would open the name drawn there before: this line moves its
            // layout at the title's pace instead, and comes again a third of its room after its end to loop on.
            key(ui.item.uid, line.text) {
                val density = LocalDensity.current
                var room by remember { mutableIntStateOf(0) }
                var wide by remember { mutableIntStateOf(0) }
                var at by remember { mutableFloatStateOf(0f) }
                val gap = (room / 3f).roundToInt()
                LaunchedEffect(room, wide, scrolls) {
                    at = 0f
                    if (wide <= room || !scrolls) return@LaunchedEffect
                    val loop = wide + gap
                    // As basicMarquee's: endless, at the same pace whatever Android's animation scale, the pause leading each
                    // loop and fast-forwarded to 1.5 s on the first.
                    withContext(object : MotionDurationScale { override val scaleFactor = 1f }) {
                        animate(
                            0f,
                            loop.toFloat(),
                            animationSpec = infiniteRepeatable(
                                tween(ceil(loop / with(density) { MARQUEE_SPEED.toPx() } * 1_000).toInt(), MARQUEE_PAUSE_MS, LinearEasing),
                                initialStartOffset = StartOffset(MARQUEE_PAUSE_MS - MARQUEE_START_MS, StartOffsetType.FastForward),
                            ),
                        ) { value, _ -> at = value }
                    }
                }
                CompositionLocalProvider(LocalLayoutDirection provides wordsDirection(line.text, LocalLayoutDirection.current)) {
                    // TalkBack has the line here, in the room it shows in, each name opening its page; the moving words say nothing.
                    Box(
                        Modifier.padding(horizontal = 4.dp).onSizeChanged { room = it.width }.clipToBounds().clearAndSetSemantics {
                            text = line
                            customActions = line.getLinkAnnotations(0, line.length).map { link -> CustomAccessibilityAction(line.substring(link.start, link.end)) { (link.item as LinkAnnotation.Clickable).linkInteractionListener?.onClick(link.item); true } }
                        },
                    ) {
                        Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).offset { IntOffset(-at.roundToInt(), 0) }) {
                            Text(line, style = MetaStyle, maxLines = 1, onTextLayout = { wide = it.size.width })
                            if (wide > room) {
                                Spacer(Modifier.width(with(density) { gap.toDp() }))
                                Text(line, style = MetaStyle, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One name of the line under the title: a tappable tag in the secondary ink, or a placeholder in the quieter one. */
@Composable
private fun PlayerLink(text: String, onClick: (() -> Unit)?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        contentAlignment = Alignment.Center,
        // At least 48 dp to touch whatever room the line is given; the words look the same.
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = TOUCH)
            .clip(RoundedCornerShape(12.dp))
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp),
    ) {
        Text(
            text,
            style = if (onClick != null) MetaStyle.copy(fontWeight = FontWeight.Medium) else MetaStyle,
            color = if (onClick != null) colors.onSurfaceVariant else colors.outline,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The way [words] read, by their first strong letter, else the phone's ([layout]), as their text lays them out. A marquee
 * scrolls the layout's way, so an Arabic title on an English phone is given its own to start at its first word.
 */
internal fun wordsDirection(words: String, layout: LayoutDirection): LayoutDirection =
    if ((if (layout == LayoutDirection.Rtl) TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR).isRtl(words, 0, words.length)) LayoutDirection.Rtl else LayoutDirection.Ltr

/** The chips row (speed, A-B) while one is active (P2); it keeps [CHIPS_GAP] above the progress bar's touch area. */
@Composable
private fun PlayerChips(ui: PlayerUi, extras: PlayerExtrasUi, camp: Boolean) = ExtrasChips(ui, extras, camp)

private const val FADE_MS = 220
private const val CAMERA = 16f

/** A long title or artist line: still 1.5 s after the song starts, 2 s again at each loop's start, 30 dp a second. */
private const val MARQUEE_START_MS = 1_500
private const val MARQUEE_PAUSE_MS = 2_000
private val MARQUEE_SPEED = 30.dp

/** The source line (.src, 13/18) and the artist and album line (.pmeta, 15/22). */
private val SourceStyle = body(13f, 18)
private val MetaStyle = body(15f, 22)

/** The player's top bar: the chevron, "From ...", and "⋯". */
internal val PLAYER_BAR = 64.dp

/** The queue's handle at the player's foot: the dash alone (fx10, the owner's 4.2 r7), the next song for TalkBack only. */
private val QUEUE_HANDLE = 16.dp

/** How much the player shrinks back behind the queue open (.pbody, 6%). */
internal const val QUEUE_BEHIND_SHRINK = 0.06f

/** The queue's panel's room from the status bar, the screen's sides and the navigation bar (.qpanel, 8 px). */
private val QUEUE_GAP = 8.dp

/** The backdrop's height, as a share of the player's: by there the glow has faded into the page. */
private const val BACKDROP_SHARE = 0.6f

/** A blurred backdrop's cover, in px: blurred some 50 dp, a larger one would only cost decoding and upload time. */
internal const val BACKDROP_PX = 192

/** The player's cover at its largest, on a wide screen; covers read ahead load at most this size ([rememberOwnNow]). */
internal val COVER_MAX = 360.dp

/** The player's side margin, past which the next cover waits. */
private val PLAYER_EDGE = 24.dp
private val COVER_CORNER = 28.dp

/** The prototype's cover shadow (0 10px 18px -10px, the strong shadow). */
private val COVER_SHADOW = 10.dp

/** How long a completed skip waits for the player to play the song before the cover comes back. */
private const val LANDING_WAIT_MS = 1_500L
