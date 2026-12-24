@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lyrify.books.BookNow
import app.lyrify.books.BookState
import app.lyrify.books.bookNow
import app.lyrify.books.bookNowAt
import app.lyrify.books.nextChapter
import app.lyrify.books.playingBook
import app.lyrify.books.previousChapter
import app.lyrify.books.toChapter
import app.lyrify.cut.CutFormats
import app.lyrify.library.Song
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.player.Repeat
import app.lyrify.settings.PlayerUiSettings
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.abs
import kotlin.native.HiddenFromObjC

// The player's rules, as pure functions: its screens are PlayerScreen.kt's.

// The cover's swipe (the prototype's coverSwipe) and the player's drag down, in dp

/** How far sideways a drag skips. */
@HiddenFromObjC
const val SWIPE_SKIP_DP: Float = 70f

/** The cover moves this share of the finger's way, and tilts a degree for each [TILT_DP] of it. */
@HiddenFromObjC
const val COVER_FOLLOW: Float = 0.6f
@HiddenFromObjC
const val TILT_DP: Float = 40f

/** A swipe to the left plays the next song, to the right the previous one. */
@HiddenFromObjC
enum class SkipWay { NEXT, PREVIOUS }

/** What a released swipe on the cover does: skip, or spring back. */
@HiddenFromObjC
sealed interface SwipeOutcome {
    data class Skip(val way: SkipWay) : SwipeOutcome

    data object Return : SwipeOutcome
}

// The queue's swipe up from the bottom of the player (user feedback 2026-11-25, items 87, 120 and 121)

/**
 * Where Android's own bottom gesture area starts in a window [height] px tall: above the larger of the navigation bar's
 * and the mandatory system gestures' bottom insets ([navigation], [gestures], px), with gestures or 3 buttons alike. A
 * finger landing below it is Android's Home or its buttons, never KJB's.
 */
@HiddenFromObjC
fun systemBottomTop(height: Float, navigation: Float, gestures: Float): Float = height - maxOf(navigation, gestures)

/**
 * What the queue's swipe makes of a finger [dx], [dy] dp from where it landed, [landedY] px down the window, on the
 * player's bottom part (from just above Previous and Play down to the queue's handle): one that landed at or below
 * [systemTop] ([systemBottomTop]) is Android's, never the queue's; up first past [SWIPE_LOCK_DP] it drags the queue up
 * ([SheetDrag.TAKE]); down or sideways it is left to the player's drag down and the buttons; until then, wait.
 */
@HiddenFromObjC
fun queueSwipe(dx: Float, dy: Float, landedY: Float, systemTop: Float): SheetDrag = when {
    landedY >= systemTop -> SheetDrag.LEAVE
    -dy > SWIPE_LOCK_DP && -dy > abs(dx) -> SheetDrag.TAKE
    swipeAxis(dx, dy) != null -> SheetDrag.LEAVE
    else -> SheetDrag.WAIT
}

/**
 * Where the queue's panel rests (`QueueDrag`), px down from where it shows whole: open (true) at 0, shut [closed] px
 * down, its top then at the window's foot.
 */
@HiddenFromObjC
fun queueAnchors(closed: Float): DraggableAnchors<Boolean> = DraggableAnchors {
    true at 0f
    false at closed
}

/**
 * How open the queue is, from 0 shut to 1 open, its panel [offset] px down out of [closed]; shut while nothing is laid
 * out (no anchors yet: NaN, or nothing to go).
 */
@HiddenFromObjC
fun queueShare(offset: Float, closed: Float): Float = if (offset.isNaN() || closed.isNaN() || closed <= 0f) 0f else (1f - offset / closed).coerceIn(0f, 1f)

/**
 * Whether the queue, let go [offset] px down out of [closed] at [velocity] px/s (down positive), settles open: flung up
 * faster than [fling] px/s it opens and flung down it shuts, from anywhere; else it opens past half way up.
 */
@HiddenFromObjC
fun queueSettlesOpen(offset: Float, closed: Float, velocity: Float, fling: Float): Boolean = when {
    velocity < -fling -> true
    velocity > fling -> false
    else -> offset < closed / 2f
}

/**
 * The song the queue's handle names to TalkBack: the one after the song playing in [queue], or with [Repeat.ALL] the
 * first again after the last; none at the end otherwise, nor in a queue of one song.
 */
@HiddenFromObjC
fun upNext(queue: Queue, repeat: Repeat): QueueItem? =
    queue.items.getOrNull(queue.index + 1) ?: queue.items.firstOrNull()?.takeIf { repeat == Repeat.ALL && queue.items.size > 1 }

/**
 * How much of a list's scroll the player takes once the list has had it ([available] px left over, down positive): a
 * finger's pull down ([byFinger]; never a fling's) on a list already at its top, one that has not [scrolled] since the
 * finger landed, while that finger is [held] on the player (it landed outside the gesture edges). A list that scrolled
 * keeps the whole drag, as a sheet's content does ([sheetDrag]).
 */
@HiddenFromObjC
fun listPull(available: Float, scrolled: Boolean, byFinger: Boolean, held: Boolean): Float =
    if (byFinger && held && !scrolled && available > 0f) available else 0f

/**
 * How much of a finger's push up on a list ([available] px, up negative) the player takes before the list does: while a
 * list's pull holds it [pulled] px down, it goes back up first, never past where it rests; the rest scrolls the list.
 */
@HiddenFromObjC
fun listPush(available: Float, pulled: Float, byFinger: Boolean): Float =
    if (byFinger && available < 0f && pulled > 0f) maxOf(available, -pulled) else 0f

/**
 * Whether the player takes a list's fling, all of it, so the list never flings under it: the fling after a list's pull
 * the player let go of ([letGo], known at the lift), or one that comes before the player has seen that lift (the list
 * handles the same lift first) while the pull still holds it [pulled] px down ([pulling]).
 */
@HiddenFromObjC
fun listFling(letGo: Boolean, pulling: Boolean, pulled: Float): Boolean = letGo || (pulling && pulled > 0f)

/** Where the cover is when the finger has moved [dx]: [COVER_FOLLOW] of the way. */
@HiddenFromObjC
fun coverShift(dx: Float): Float = dx * COVER_FOLLOW

/** The cover's tilt, in degrees, when the finger has moved [dx] dp. */
@HiddenFromObjC
fun coverTilt(dx: Float): Float = dx / TILT_DP

/** What letting go after a drag of [dx] dp on [axis] does to the cover; down is the player's own ([playerSwipe]). */
@HiddenFromObjC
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
@HiddenFromObjC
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
 * The covers read ahead while [ui]'s song plays (`rememberOwnNow`), in the order they are read: its own, then the songs
 * Next and Previous go to from its start, as the cover's swipe brings them in ([incoming]; past 3 s Previous starts the
 * song over, and a second one goes to the song before). In a book, the parts its chapter buttons go to, also one taken
 * out of the queue (BC1); a single file's chapters stay in its one part. Each file once, by the library's MediaStore id,
 * so its read skips the lookup by path, and at its version in [versions] (`CoverVersions`), the key the screens look it
 * up by (PW3).
 */
@HiddenFromObjC
fun coversAhead(ui: PlayerUi, versions: Map<String, Int>): List<SongArt> {
    // At the part's start, a book's chapters are its parts: a single file's own chapters ([BookState]) never leave it.
    val book = playingBook(ui.queue, ui.library, ui.item.uid)?.let { bookNow(it.book, it.partIndex, 0, BookState()) }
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
@HiddenFromObjC
fun coverTravel(area: Float, side: Float, edge: Float): Float = (area + side) / 2 + edge

/** Where the cover settles after [outcome]: a skip whose song [slides] in moves it a full [travel] aside; anything else springs back. */
@HiddenFromObjC
fun settleShift(outcome: SwipeOutcome, slides: Boolean, travel: Float): Float = when {
    outcome is SwipeOutcome.Skip && slides -> if (outcome.way == SkipWay.NEXT) -travel else travel
    else -> 0f
}

/** What a finished swipe does once its cover has settled: skip, land on the song already playing, or spring back. */
@HiddenFromObjC
enum class Settled { SKIP, LANDED, RETURN }

/**
 * A swipe that started on the queue item [startedOn] and has settled while [playingNow] plays: it skips only when
 * nothing moved meanwhile. A skip from elsewhere (a headset, the notification) that reached the song sliding in
 * ([coming]) lands it without a second skip; one that went anywhere else sends the cover back.
 */
@HiddenFromObjC
fun settledSwipe(startedOn: Long, playingNow: Long, coming: Long?): Settled = when (playingNow) {
    startedOn -> Settled.SKIP
    coming -> Settled.LANDED
    else -> Settled.RETURN
}

/** Which song's cover shows beside the moving one: the next one when the cover moves left, the previous one when right. */
@HiddenFromObjC
fun comingFrom(shift: Float): SkipWay? = when {
    shift < 0f -> SkipWay.NEXT
    shift > 0f -> SkipWay.PREVIOUS
    else -> null
}

/** "Tap the cover for lyrics": once, when the player opens on a song's cover; a [book]'s cover never flips, so not there. */
@HiddenFromObjC
fun flipHintOnOpen(ui: PlayerUiSettings, book: Boolean): Boolean = !book && !ui.flipHintShown && !ui.showLyrics

/**
 * Whether the flip area shows the lyrics: the side the user left songs on, the cover for a [book]'s part (books have no
 * lyrics), and the lyrics while the tour's lyrics step points at them ([touring]), for a book its calm state. The side
 * kept for songs is never changed by a book.
 */
@HiddenFromObjC
fun showsLyrics(ui: PlayerUiSettings, book: Boolean, touring: Boolean): Boolean = touring || ui.showLyrics && !book

/**
 * The settings after a flip to the [lyrics] side or the cover. A [book]'s part flips only by the tour's cover chip, and
 * that keeps the side kept for songs.
 */
@HiddenFromObjC
fun flipped(ui: PlayerUiSettings, lyrics: Boolean, book: Boolean): PlayerUiSettings = if (book) ui else ui.copy(showLyrics = lyrics)

/**
 * Whether the player's "⋯" offers Make a tone: for a song only. The tone editor reads the `.lrc` beside the file, and
 * nothing reads a book's part's, nor one's not known yet ([knownBookPart] null) while the library is read.
 */
@HiddenFromObjC
fun makesTone(book: Boolean?): Boolean = book == false

/**
 * Whether the player's "⋯" offers Cut, under the song sheet's rule (`sheetRows`): for a [song] of the library (the
 * cutter takes only those) in a format every phone decodes ([CutFormats]), not a book's part, nor one not known yet
 * ([knownBookPart] null, [book]) while the library is read.
 */
@HiddenFromObjC
fun cutsSong(song: Song?, book: Boolean?): Boolean = song != null && book == false && CutFormats.reads(song.path)

/** The links row and the progress bar each take a 48 dp touch area; this much clear space separates them, chips or not. */
@HiddenFromObjC
val LINKS_GAP: Dp = 16.dp
private val CHIPS_GAP = 16.dp

/** The cover's and the lyrics' room, which the details under it take from, for the tests (PlayerExtrasRowTest). */
@HiddenFromObjC
const val PLAYER_FLIP_TAG: String = "player flip"

@HiddenFromObjC
fun linksToBarClearance(chips: Boolean): Dp = if (chips) minOf(LINKS_GAP, CHIPS_GAP) else LINKS_GAP

/** Where the player's "⋯", its sleep chip and its lyrics panel lead: P2's extras (`PlayerExtrasUi`) and P3's lyrics. */
@HiddenFromObjC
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
