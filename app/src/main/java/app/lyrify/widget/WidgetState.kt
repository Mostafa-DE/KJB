package app.lyrify.widget

import androidx.annotation.DrawableRes
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.media3.common.Player
import app.lyrify.R
import app.lyrify.books.inBook
import app.lyrify.books.skipsFor
import app.lyrify.library.Library
import app.lyrify.library.SongRef
import app.lyrify.library.displayTitle
import app.lyrify.player.QueueBook
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.openedCoverKey
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.WidgetControl
import app.lyrify.settings.WidgetSettings
import app.lyrify.ui.seekIcon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/**
 * What the home-screen widgets show. The playback service pushes it while it runs ([WidgetPart]); without it (KJB closed,
 * killed, or the phone restarted) the widgets show the song the saved queue holds, paused ([onScreen]), and [Empty] only
 * when there is nothing to resume.
 */
sealed interface WidgetState {
    /** Nothing to resume (KJB never played, or the queue was cleared): "KJB" with Play, which resumes the last queue. */
    data object Empty : WidgetState

    /** The song the player holds, playing or paused. */
    data class Loaded(
        val song: SongRef,
        val title: String,
        /** Null when the song has none, or is not on the phone. */
        val artist: String?,
        /**
         * The path of its cover at KJB's cover provider ([app.lyrify.auto.coverPath]): its MediaStore id, or the key of a
         * file another app opened; null when it is neither (KJB's default cover is drawn, and nothing read).
         */
        val cover: String?,
        val playing: Boolean,
        val favourite: Boolean,
        /** Its cover's version in this process ([app.lyrify.tags.CoverVersions]): a cover Covers & tags changed is read again. */
        val coverVersion: Int = 0,
        /** Its album, for the large layout; null when the song has none, or is not on the phone. */
        val album: String? = null,
        /** The id of the queue playing, which the Queue button opens. */
        val queue: String? = null,
        /** The seek buttons' jumps back and forward, in seconds: the player's own ([skipsFor]). */
        val backSeconds: Int = 10,
        val forwardSeconds: Int = 10,
        /** Whether the queue is a book's, whose session takes no Previous or Next: the jumps stand in for them. */
        val book: Boolean = false,
        /**
         * Whether the queue is the live Camp's, which keeps the Camp's order and plays as Repeat off: no Shuffle or Repeat,
         * as in a book.
         */
        val camp: Boolean = false,
        /** Shuffle and Repeat as the player has them: the queue's Shuffle, the app's Repeat; a book never does either. */
        val shuffled: Boolean = false,
        val repeat: Repeat = Repeat.OFF,
        /** Large's list of the current queue ([QUEUE_ROWS] at most, from the song before the one playing). */
        val rows: List<QueueRow> = emptyList(),
        /** "Current queue (n/m)": the song playing's place in the queue, from 1, and how many songs it holds. */
        val queueAt: Int = 0,
        val queueSize: Int = 0,
    ) : WidgetState {
        /** What its cover is read for ([coverToRead]): its [cover], and its [coverVersion] once that is not 0. */
        val coverKey: String? get() = cover?.let { if (coverVersion == 0) it else "$it#$coverVersion" }
    }
}

/**
 * A song in Large's list of the current queue: its [uid] in the queue (a tap plays it, [rowIndex]), its place from 1, its
 * title, artist and length as the library has them (a song not on the phone: its file's name, no artist, length 0), and
 * whether it is the one playing.
 */
data class QueueRow(val uid: Long, val number: Int, val title: String, val artist: String?, val durationMs: Long, val playing: Boolean)

/**
 * How many songs Large lists: the one before the song playing, it, and those after. A widget's list is sent whole with
 * each update, so it stays short; the queue's page in KJB has them all.
 */
const val QUEUE_ROWS: Int = 50

/**
 * The widgets' state from the player's: the current song of the queue playing as the library has it ("Show file names"
 * applies; a song not on the phone shows its file's name, and a file another app opened its own cover), its cover's
 * version among the covers' [versions] by path, whether the player plays, whether that song is a favourite, the queue
 * and Large's list of it ([QUEUE_ROWS] songs from the one before the song playing), the seek buttons' jumps as the
 * player's ("Skip amounts" in [playback], 30 s in a book), the queue's Shuffle and the player's [repeat] (neither in a
 * book, nor on the queue of the Camp live now, [liveCamp]). Nothing is loaded without a queue, or before the library is
 * read (the player waits for it too).
 */
fun widgetState(
    book: QueueBook,
    library: Library?,
    playing: Boolean,
    favourites: List<SongRef>,
    settings: LibrarySettings,
    versions: Map<String, Int> = emptyMap(),
    playback: PlaybackSettings = PlaybackSettings(),
    repeat: Repeat = Repeat.OFF,
    liveCamp: String? = null,
): WidgetState {
    val queue = book.current
    val ref = queue?.current?.song ?: return WidgetState.Empty
    library ?: return WidgetState.Empty
    val song = library.resolver.find(ref)
    val skips = skipsFor(queue, playback)
    // Large's list starts a song before the one playing.
    val from = (queue.index - 1).coerceAtLeast(0)
    return WidgetState.Loaded(
        song = ref,
        title = song?.let { displayTitle(it, settings) } ?: ref.path.substringAfterLast('/'),
        artist = song?.artist,
        cover = song?.ref?.mediaStoreId?.toString() ?: openedCoverKey(ref.path),
        playing = playing,
        favourite = favourites.any { it.path == ref.path },
        coverVersion = song?.let { versions[it.path] } ?: 0,
        album = song?.album?.takeIf { it.isNotBlank() },
        queue = queue.id,
        backSeconds = (skips.backMs / 1_000).toInt(),
        forwardSeconds = (skips.forwardMs / 1_000).toInt(),
        book = inBook(queue),
        camp = queue.source.kind == SourceKind.CAMP && queue.source.key == liveCamp,
        shuffled = !inBook(queue) && queue.shuffled,
        repeat = if (inBook(queue)) Repeat.OFF else repeat,
        rows = queue.items.subList(from, min(queue.items.size, from + QUEUE_ROWS)).mapIndexed { i, item ->
            val listed = library.resolver.find(item.song)
            QueueRow(item.uid, from + i + 1, listed?.let { displayTitle(it, settings) } ?: item.song.path.substringAfterLast('/'), listed?.artist, listed?.durationMs ?: 0, playing = from + i == queue.index)
        },
        queueAt = queue.index + 1,
        queueSize = queue.items.size,
    )
}

/**
 * The states to push to the widgets: one each time the song, the play state or the favourite changes (or what the song
 * shows, after a tag edit, "Show file names" or a new cover from Covers & tags, or the seek buttons' jumps), the songs
 * Large lists from the queue playing, Shuffle or Repeat; never for the place moving, other queues, another song's
 * cover, other settings, or a library read that changes nothing here. There is no progress bar, so the widgets are not
 * updated while a song plays on.
 */
fun widgetStates(
    book: Flow<QueueBook>,
    library: Flow<Library?>,
    playing: Flow<Boolean>,
    favourites: Flow<List<SongRef>>,
    settings: Flow<LibrarySettings>,
    versions: Flow<Map<String, Int>> = flowOf(emptyMap()),
    playback: Flow<PlaybackSettings> = flowOf(PlaybackSettings()),
    repeat: Flow<Repeat> = flowOf(Repeat.OFF),
    liveCamp: Flow<String?> = flowOf(null),
): Flow<WidgetState> = combine(book, library, playing, favourites, combine(settings, versions, combine(playback, repeat, liveCamp, ::Triple), ::Triple)) { queues, songs, on, hearts, (shown, covers, player) ->
    widgetState(queues, songs, on, hearts, shown, covers, player.first, player.second, player.third)
}.distinctUntilChanged()

/**
 * The widget's sizes (the mockup the user chose, handoff/widget/preview-widget-v1.html, style A): "KJB simple" at 3 by 1
 * draws [SIMPLE] whatever its size; "KJB" and "KJB large" draw [ADVANCED] on one row ([SIMPLE] on a row too short
 * for it) and [LARGE] from [LARGE]'s [fromHeightDp] on ([glowLayout]). [coverDp] and [coverCornerDp] are the sharp cover's slot, [gapDp] the room after it,
 * [paddingDp] the margin around it all, and [shapeWidthDp] by [shapeHeightDp] the shape its background is made for: a
 * widget of that size on a 390 dp phone.
 */
enum class GlowLayout(val fromHeightDp: Int, val coverDp: Int, val coverCornerDp: Int, val gapDp: Int, val paddingDp: Int, val shapeWidthDp: Int, val shapeHeightDp: Int) {
    /** 3 by 1: the cover, title and artist, Play and Next, and Previous where there is room; no other buttons. */
    SIMPLE(fromHeightDp = 40, coverDp = 64, coverCornerDp = 14, gapDp = 10, paddingDp = 12, shapeWidthDp = 272, shapeHeightDp = 100),

    /** 4 by 1: the cover, then the title with Love, Queue and Add to playlist beside it, and the transport row under it. */
    ADVANCED(fromHeightDp = 40, coverDp = 80, coverCornerDp = 16, gapDp = 12, paddingDp = 12, shapeWidthDp = 366, shapeHeightDp = 100),

    /** 4 by 3: one compact bar (cover, title, one row of icons), then the current queue in its own panel. */
    LARGE(fromHeightDp = 170, coverDp = 64, coverCornerDp = 14, gapDp = 10, paddingDp = 12, shapeWidthDp = 366, shapeHeightDp = 316),
}

/**
 * The layout a widget [heightDp] tall draws at the phone's text size ([fontScale]): Simple for "KJB simple" ([simple]),
 * else Large from its least height, Advanced below it while its title and a row of buttons at least
 * [ROW_BUTTON_MIN_DP] tall fit under one another ([rowButtonDp]), and Simple's one row on a shorter widget (item 135:
 * Android's own 4 by 1 is about 51 dp tall turned sideways).
 */
fun glowLayout(simple: Boolean, heightDp: Float, fontScale: Float): GlowLayout = when {
    simple -> GlowLayout.SIMPLE
    heightDp >= GlowLayout.LARGE.fromHeightDp -> GlowLayout.LARGE
    rowButtonDp(GlowLayout.ADVANCED, heightDp, fontScale) >= ROW_BUTTON_MIN_DP -> GlowLayout.ADVANCED
    else -> GlowLayout.SIMPLE
}

/**
 * [layout]'s sharp cover in dp on a widget [heightDp] tall: the mockup's size, smaller on a one-row widget shorter than
 * it with [ROW_MARGIN_DP] above and below, at least [MIN_COVER_DP], and never more than the widget less
 * [ROW_MARGIN_MIN_DP] above and below. Large's bar never changes.
 */
fun glowCoverDp(layout: GlowLayout, heightDp: Float): Int =
    if (layout == GlowLayout.LARGE) layout.coverDp else (heightDp.toInt() - 2 * ROW_MARGIN_DP).coerceIn(MIN_COVER_DP, layout.coverDp).coerceAtMost(heightDp.toInt() - 2 * ROW_MARGIN_MIN_DP)

/** The margin above and below a one-row widget's cover. */
const val ROW_MARGIN_DP: Int = 10

/** The least room a one-row widget keeps above and below its cover, its title and its buttons on a short row. */
const val ROW_MARGIN_MIN_DP: Int = 4

/** Advanced's title and artist, one line each at 15 and 13 sp: about 38 dp at the usual text size, with room for a phone's own font. */
const val WORDS_DP: Int = 40

/** The least a short Advanced row shrinks its buttons to, the size of the buttons other than Play, Previous and Next. */
const val ROW_BUTTON_MIN_DP: Int = 32

/**
 * Advanced's column beside its cover, its title over its row of buttons, in dp on a widget [heightDp] tall at the
 * phone's text size ([fontScale]): as tall as the cover, or as the title and a full-size Play need when that is more,
 * never more than the widget less [ROW_MARGIN_MIN_DP] above and below (item 135).
 */
fun advancedColumnDp(heightDp: Float, fontScale: Float): Int =
    maxOf(glowCoverDp(GlowLayout.ADVANCED, heightDp), ceil(WORDS_DP * fontScale).toInt() + controlDp(WidgetControl.PLAY, GlowLayout.ADVANCED))
        .coerceAtMost(heightDp.toInt() - 2 * ROW_MARGIN_MIN_DP)

/**
 * The tallest a button of [layout]'s row may be on a widget [heightDp] tall at the phone's text size ([fontScale]), so
 * that none is cut off at the widget's edge (item 135): Simple's one row the widget less [ROW_MARGIN_MIN_DP] above and
 * below; Advanced's row what its column ([advancedColumnDp]) leaves under the title; Large's bar never changes. A button
 * is drawn at its own size ([controlDp]) or this, whichever is less.
 */
fun rowButtonDp(layout: GlowLayout, heightDp: Float, fontScale: Float): Int = when (layout) {
    GlowLayout.SIMPLE -> heightDp.toInt() - 2 * ROW_MARGIN_MIN_DP
    GlowLayout.ADVANCED -> advancedColumnDp(heightDp, fontScale) - ceil(WORDS_DP * fontScale).toInt()
    GlowLayout.LARGE -> controlDp(WidgetControl.PLAY, layout)
}

/** The smallest cover a short row shrinks it to. */
const val MIN_COVER_DP: Int = 40

/** Simple shows Previous too from this width on (the mockup's 280 dp): narrower, the title keeps the room. */
const val SIMPLE_ROOMY_DP: Int = 280

/** The least room a title keeps beside Advanced's top buttons before Shuffle or Repeat may move up beside it. */
const val TITLE_MIN_DP: Int = 96

/** The room between two buttons in a row. */
const val CONTROL_GAP_DP: Int = 2

/** A one-row widget's room after its buttons, at its right edge. */
const val ROW_END_DP: Int = 8

/**
 * [control]'s size in dp on [layout], as in the mockup: Play 44 on Simple, 42 on Advanced and 38 on Large; Previous and
 * Next 36, or 34 on Large; every other button 32.
 */
fun controlDp(control: WidgetControl, layout: GlowLayout): Int = when (control) {
    WidgetControl.PLAY -> when (layout) {
        GlowLayout.SIMPLE -> 44
        GlowLayout.ADVANCED -> 42
        GlowLayout.LARGE -> 38
    }
    WidgetControl.PREVIOUS, WidgetControl.NEXT -> if (layout == GlowLayout.LARGE) 34 else 36
    else -> 32
}

/**
 * What a widget shows: [top], the buttons beside Advanced's title; [row], its transport row (Simple's buttons, and
 * Large's one row of icons); and [aside], the buttons turned on that have no room on this widget and step aside.
 */
data class WidgetControls(val top: List<WidgetControl>, val row: List<WidgetControl>, val aside: Set<WidgetControl>)

/**
 * The buttons [layout] shows for [state] on a widget [widthDp] wide with [settings] (the mockup's "what fits on any
 * phone"), [heightDp] tall (a short row's cover is smaller, [glowCoverDp]). Simple: Play and Next, and Previous from
 * [SIMPLE_ROOMY_DP]. Advanced: Love, Queue and Add to playlist beside the title as turned on; under it Previous, the
 * jump back, Play, the jump forward and Next, with Shuffle and Repeat at the ends; without room, Shuffle and Repeat
 * step aside first (up beside the title while it keeps [TITLE_MIN_DP]), then the jumps. Large: one row of Love,
 * Shuffle, Previous, the jumps either side of Play, Next, Repeat, Add to playlist and Queue; without room Repeat steps
 * aside first, then Shuffle, then the jumps together, then (narrower than four cells) Add to playlist, Queue and Love.
 * The cover turned off gives its room to the buttons. In a book the jumps stand where Previous and Next are, as on the
 * notification (a book's session takes neither), and it never shuffles or repeats; on a narrow Simple the jump back
 * stays. Queue needs a queue. Only Play when nothing is loaded.
 */
fun widgetControls(state: WidgetState, layout: GlowLayout, widthDp: Float, heightDp: Float, settings: WidgetSettings): WidgetControls {
    val loaded = state as? WidgetState.Loaded ?: return WidgetControls(emptyList(), listOf(WidgetControl.PLAY), emptySet())
    return fitted(layout, widthDp, heightDp, settings, book = loaded.book, camp = loaded.camp, queue = loaded.queue != null)
}

/**
 * The buttons turned on in [settings] that have no room on [layout] [widthDp] wide while a song plays (not a book), as
 * [widgetControls] lets them step aside: Settings says so beside each.
 */
fun stepsAside(layout: GlowLayout, widthDp: Float, settings: WidgetSettings): Set<WidgetControl> =
    fitted(layout, widthDp, layout.shapeHeightDp.toFloat(), settings, book = false, camp = false, queue = true).aside

/**
 * [widgetControls] for a song playing, in a [book] or not, on the live Camp's queue ([camp]) or not, with a [queue] to
 * open or not.
 */
private fun fitted(layout: GlowLayout, widthDp: Float, heightDp: Float, settings: WidgetSettings, book: Boolean, camp: Boolean, queue: Boolean): WidgetControls {
    val main = if (book) listOf(WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD) else listOf(WidgetControl.PREVIOUS, WidgetControl.PLAY, WidgetControl.NEXT)
    if (layout == GlowLayout.SIMPLE) {
        val row = when {
            widthDp >= SIMPLE_ROOMY_DP -> main
            // Going back to hear a part again is what a book's listener needs most.
            book -> main.dropLast(1)
            else -> main.drop(1)
        }
        return WidgetControls(emptyList(), row, emptySet())
    }
    // A book never shuffles or repeats, nor does the live Camp's queue; a book's jumps are its Previous and Next ([main]).
    fun on(control: WidgetControl) = control.optional && control in settings.controls && control !in main &&
        (control != WidgetControl.QUEUE || queue) && !((book || camp) && (control == WidgetControl.SHUFFLE || control == WidgetControl.REPEAT))
    fun width(controls: List<WidgetControl>) = controls.sumOf { controlDp(it, layout) } + CONTROL_GAP_DP * (controls.size - 1).coerceAtLeast(0)
    val cover = if (settings.cover) glowCoverDp(layout, heightDp) + layout.gapDp else 0
    val ends = listOf(WidgetControl.SHUFFLE, WidgetControl.REPEAT).filter(::on)
    val aside = mutableSetOf<WidgetControl>()
    if (layout == GlowLayout.ADVANCED) {
        val room = widthDp - layout.paddingDp - cover - ROW_END_DP
        val top = listOf(WidgetControl.LOVE, WidgetControl.QUEUE, WidgetControl.ADD).filter(::on)
        val seeks = listOf(WidgetControl.REWIND, WidgetControl.FORWARD).filter(::on)
        fun row(extra: List<WidgetControl>) = ADVANCED_ROW.filter { it in main || it in extra }
        var extra = ends + seeks
        val up = mutableListOf<WidgetControl>()
        if (width(row(extra)) > room) {
            // Up beside the title while it keeps its room, else aside.
            val spare = floor((room - TITLE_MIN_DP - top.sumOf { controlDp(it, layout) }) / controlDp(WidgetControl.SHUFFLE, layout)).toInt()
            ends.forEachIndexed { n, control -> if (n < spare) up += control else aside += control }
            extra = seeks
        }
        if (width(row(extra)) > room) {
            aside += seeks
            extra = emptyList()
        }
        return WidgetControls(top + up, row(extra), aside)
    }
    val room = widthDp - 2 * layout.paddingDp - cover
    var row = LARGE_ROW.filter { it in main || on(it) }
    for (group in LARGE_STEP_ASIDE) {
        if (width(row) <= room) break
        val leaving = group.filter { it in row && it !in main }
        aside += leaving
        row = row - leaving.toSet()
    }
    return WidgetControls(emptyList(), row, aside)
}

/** Advanced's row under the title, in its order: Shuffle and Repeat at the ends, the jumps either side of Play. */
private val ADVANCED_ROW = listOf(WidgetControl.SHUFFLE, WidgetControl.PREVIOUS, WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD, WidgetControl.NEXT, WidgetControl.REPEAT)

/** Large's one row of icons, in its order. */
private val LARGE_ROW = listOf(
    WidgetControl.LOVE, WidgetControl.SHUFFLE, WidgetControl.PREVIOUS, WidgetControl.REWIND, WidgetControl.PLAY,
    WidgetControl.FORWARD, WidgetControl.NEXT, WidgetControl.REPEAT, WidgetControl.ADD, WidgetControl.QUEUE,
)

/**
 * What steps aside from Large's row while it has no room, in turn: Repeat, then Shuffle, then the jumps together (the
 * mockup's), then on a widget narrower than four cells Add to playlist, Queue and Love.
 */
private val LARGE_STEP_ASIDE = listOf(
    listOf(WidgetControl.REPEAT), listOf(WidgetControl.SHUFFLE), listOf(WidgetControl.REWIND, WidgetControl.FORWARD),
    listOf(WidgetControl.ADD), listOf(WidgetControl.QUEUE), listOf(WidgetControl.LOVE),
)

/**
 * What a widget button asks of the session, sent through a MediaController (never a broadcast), once the session offers
 * its player command ([offered], Player.COMMAND_*): a tap that starts KJB waits for the queue to be loaded, as a
 * controller drops a command the session does not offer yet.
 */
enum class WidgetCommand(val offered: Int) {
    PLAY(Player.COMMAND_PLAY_PAUSE),
    PAUSE(Player.COMMAND_PLAY_PAUSE),
    NEXT(Player.COMMAND_SEEK_TO_NEXT),
    PREVIOUS(Player.COMMAND_SEEK_TO_PREVIOUS),

    /** The jump back of the player's seek button: the session's seek back, by "Skip amounts" (30 s in a book). */
    REWIND(Player.COMMAND_SEEK_BACK),

    /** The jump forward, the same way. */
    FORWARD(Player.COMMAND_SEEK_FORWARD),

    /** Shuffle on or off: the queue playing's plain Shuffle (the session's shuffle mode). */
    SHUFFLE(Player.COMMAND_SET_SHUFFLE_MODE),

    /** Repeat's next step: off, all, one, and round again, as the player's own button. */
    REPEAT(Player.COMMAND_SET_REPEAT_MODE);

    /** This command on [player], the session's player through a MediaController; Play on nothing loaded resumes the last queue. */
    fun sendTo(player: Player) = when (this) {
        PLAY -> player.play()
        PAUSE -> player.pause()
        NEXT -> player.seekToNext()
        PREVIOUS -> player.seekToPrevious()
        REWIND -> player.seekBack()
        FORWARD -> player.seekForward()
        SHUFFLE -> player.shuffleModeEnabled = !player.shuffleModeEnabled
        REPEAT -> player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /**
     * Whether the session's player shows it took this command: Play once it plays (the service is in the foreground by
     * then), Pause by its play-when-ready change, Next and Previous by a new song or a jump, the seek jumps by a jump.
     * [happened] tells whether an event of the player's (Player.EVENT_*) just happened.
     */
    fun took(playing: Boolean, happened: (Int) -> Boolean): Boolean = when (this) {
        PLAY -> playing
        PAUSE -> happened(Player.EVENT_PLAY_WHEN_READY_CHANGED)
        NEXT, PREVIOUS -> happened(Player.EVENT_MEDIA_ITEM_TRANSITION) || happened(Player.EVENT_POSITION_DISCONTINUITY)
        REWIND, FORWARD -> happened(Player.EVENT_POSITION_DISCONTINUITY)
        SHUFFLE -> happened(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
        REPEAT -> happened(Player.EVENT_REPEAT_MODE_CHANGED)
    }

    companion object {
        /** The command a button's action carries, by its name; null for none this version knows. */
        fun of(name: String?): WidgetCommand? = entries.firstOrNull { it.name == name }
    }
}

/**
 * A button of the session's on a widget: what it sends, its icon and its label for TalkBack, and for Shuffle and Repeat
 * whether it is [on]. The jumps' [label] is a plurals resource read with their [seconds], as the player's seek buttons
 * say it ("Back 30 seconds"), the seconds drawn in their icon; null for the others.
 */
data class WidgetButton(val command: WidgetCommand, @DrawableRes val icon: Int, @StringRes @PluralsRes val label: Int, val seconds: Int? = null, val on: Boolean = false)

/**
 * [control]'s button for [state]: Play or Pause as it plays (Play when nothing is loaded), the jumps by its seconds,
 * Shuffle and Repeat as they are. Null for Love, Queue and Add to playlist, which are the widget's own, not the session's.
 */
fun widgetButton(control: WidgetControl, state: WidgetState): WidgetButton? {
    val play = WidgetButton(WidgetCommand.PLAY, R.drawable.ic_play_arrow_fill, R.string.player_play)
    val loaded = state as? WidgetState.Loaded ?: return play.takeIf { control == WidgetControl.PLAY }
    return when (control) {
        WidgetControl.PLAY -> if (loaded.playing) WidgetButton(WidgetCommand.PAUSE, R.drawable.ic_pause_fill, R.string.player_pause) else play
        WidgetControl.PREVIOUS -> WidgetButton(WidgetCommand.PREVIOUS, R.drawable.ic_skip_previous_fill, R.string.player_previous)
        WidgetControl.NEXT -> WidgetButton(WidgetCommand.NEXT, R.drawable.ic_skip_next_fill, R.string.player_next)
        WidgetControl.REWIND -> WidgetButton(WidgetCommand.REWIND, seekIcon(back = true, loaded.backSeconds), R.plurals.player_back_seconds, loaded.backSeconds)
        WidgetControl.FORWARD -> WidgetButton(WidgetCommand.FORWARD, seekIcon(back = false, loaded.forwardSeconds), R.plurals.player_forward_seconds, loaded.forwardSeconds)
        WidgetControl.SHUFFLE -> WidgetButton(WidgetCommand.SHUFFLE, R.drawable.ic_shuffle, if (loaded.shuffled) R.string.player_shuffle_on else R.string.player_shuffle_off, on = loaded.shuffled)
        WidgetControl.REPEAT -> WidgetButton(
            WidgetCommand.REPEAT,
            if (loaded.repeat == Repeat.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat,
            when (loaded.repeat) {
                Repeat.OFF -> R.string.player_repeat_off
                Repeat.ALL -> R.string.player_repeat_all
                Repeat.ONE -> R.string.player_repeat_one
            },
            on = loaded.repeat != Repeat.OFF,
        )
        WidgetControl.LOVE, WidgetControl.QUEUE, WidgetControl.ADD -> null
    }
}

/**
 * The index in queue [queueId] of the song a row of Large's list was drawn for ([QueueRow.uid]), found where it is now in
 * the [book] once the queues are [ready] (the home screen keeps the list after KJB was killed, and the tap starts KJB,
 * whose queues are read in the background): null when that queue or song is gone since.
 */
suspend fun rowIndex(ready: Flow<Boolean>, book: StateFlow<QueueBook>, queueId: String, uid: Long): Int? {
    ready.first { it }
    return book.value.queue(queueId)?.items?.indexOfFirst { it.uid == uid }?.takeIf { it >= 0 }
}

/**
 * How long the widgets keep "no art" for a song before they read its cover once more ([coverToRead]). MediaStore says
 * "no art" (FileNotFoundException) for a song without embedded art, but also for some failures of a moment, so a song
 * with art may be given the default cover: one read a minute on mends that, while a song that has none is read twice in
 * all, never at every update. No timer: the read comes with the first update from then on (Play, Pause, the heart, the
 * widget drawn again), and a new process reads every cover afresh, as the widgets' state is in memory only.
 */
const val NO_ART_RECHECK_MS: Long = 60_000

/**
 * The path of [state]'s cover to read now, given the cover one was last read for ([readFor]: its
 * [WidgetState.Loaded.coverKey], so a cover Covers & tags changed is read again) and, when that read found no art, when
 * it did ([noArtAt], on [now]'s clock); null when there is nothing to read. A read that failed records no cover, so the
 * next update tries again; no art is read once more from [NO_ART_RECHECK_MS] after.
 */
fun coverToRead(state: WidgetState, readFor: String?, noArtAt: Long?, now: Long): String? {
    val loaded = state as? WidgetState.Loaded ?: return null
    val path = loaded.cover ?: return null
    val recheck = noArtAt != null && now - noArtAt >= NO_ART_RECHECK_MS
    return path.takeIf { loaded.coverKey != readFor || recheck }
}

/**
 * What the widgets draw: [state] while the player's session lives in this process. Without it, the song the saved queue
 * holds, paused ([saved]: [Empty][WidgetState.Empty] when there is nothing to resume), with Play to resume it where it
 * stopped; before that is read ([saved] null), the song [state] holds, paused. A process started again for a widget
 * update has no player and nothing shown yet.
 */
fun onScreen(state: WidgetState, playerAlive: Boolean, saved: WidgetState? = null): WidgetState = when {
    playerAlive -> state
    saved != null -> saved
    else -> (state as? WidgetState.Loaded)?.copy(playing = false) ?: WidgetState.Empty
}
