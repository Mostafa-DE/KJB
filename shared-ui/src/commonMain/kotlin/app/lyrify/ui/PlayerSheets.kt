@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.books.BookKind
import app.lyrify.books.sleepToChapterEnd
import app.lyrify.huddle.CardKind
import app.lyrify.library.SongRef
import app.lyrify.library.displayTitle
import app.lyrify.player.Bookmark
import app.lyrify.player.ExtrasSaid
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.SEMITONES
import app.lyrify.player.SLEEP_CUSTOM_MINUTES
import app.lyrify.player.SLEEP_CUSTOM_SONGS
import app.lyrify.player.SLEEP_MINUTES
import app.lyrify.player.SLEEP_SONGS
import app.lyrify.player.SPEEDS
import app.lyrify.player.SPEED_STEPS_PER_X
import app.lyrify.player.SleepTimer
import app.lyrify.player.SongMark
import app.lyrify.player.Speed
import app.lyrify.player.abPart
import app.lyrify.player.sleepAfter
import app.lyrify.player.sleepFor
import app.lyrify.player.sleepLeftMs
import app.lyrify.settings.LibrarySettings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.book_chapters_left_out
import app.lyrify.sharedui.book_heard
import app.lyrify.sharedui.bookmark_add_note
import app.lyrify.sharedui.bookmark_added
import app.lyrify.sharedui.bookmark_full
import app.lyrify.sharedui.bookmark_not_saved
import app.lyrify.sharedui.books_chapters
import app.lyrify.sharedui.part_started
import app.lyrify.sharedui.part_stopped
import app.lyrify.sharedui.part_too_short
import app.lyrify.sharedui.place_resumed
import app.lyrify.sharedui.place_start_over
import app.lyrify.sharedui.play_on_none
import app.lyrify.sharedui.play_refused
import app.lyrify.sharedui.sleep_after_songs
import app.lyrify.sharedui.sleep_after_time
import app.lyrify.sharedui.sleep_chapter_left
import app.lyrify.sharedui.sleep_custom
import app.lyrify.sharedui.sleep_custom_songs
import app.lyrify.sharedui.sleep_custom_songs_sentence
import app.lyrify.sharedui.sleep_custom_time
import app.lyrify.sharedui.sleep_custom_time_sentence
import app.lyrify.sharedui.sleep_end_of_chapter
import app.lyrify.sharedui.sleep_end_of_song
import app.lyrify.sharedui.sleep_ended
import app.lyrify.sharedui.sleep_hour
import app.lyrify.sharedui.sleep_less
import app.lyrify.sharedui.sleep_minutes_chip
import app.lyrify.sharedui.sleep_more
import app.lyrify.sharedui.sleep_sentence
import app.lyrify.sharedui.sleep_song_left
import app.lyrify.sharedui.sleep_songs_chip
import app.lyrify.sharedui.sleep_songs_left
import app.lyrify.sharedui.sleep_start
import app.lyrify.sharedui.sleep_this_book
import app.lyrify.sharedui.sleep_time_left
import app.lyrify.sharedui.sleep_title
import app.lyrify.sharedui.sleep_turn_off
import app.lyrify.sharedui.sleep_turned_off
import app.lyrify.sharedui.sleep_unit_minutes
import app.lyrify.sharedui.sleep_unit_songs
import app.lyrify.sharedui.speed_book_sentence
import app.lyrify.sharedui.speed_done
import app.lyrify.sharedui.speed_fine
import app.lyrify.sharedui.speed_keep_pitch
import app.lyrify.sharedui.speed_keep_pitch_off
import app.lyrify.sharedui.speed_keep_pitch_on
import app.lyrify.sharedui.speed_own_sentence
import app.lyrify.sharedui.speed_pitch
import app.lyrify.sharedui.speed_pitch_follows
import app.lyrify.sharedui.speed_pitch_kept
import app.lyrify.sharedui.speed_pitch_moved
import app.lyrify.sharedui.speed_reset
import app.lyrify.sharedui.speed_semitones
import app.lyrify.sharedui.speed_this_song
import app.lyrify.sharedui.speed_this_song_off
import app.lyrify.sharedui.speed_this_song_on
import app.lyrify.sharedui.speed_title
import app.lyrify.sharedui.speed_usual_sentence
import app.lyrify.sharedui.speed_value
import app.lyrify.sinceBootNanos
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.roundToInt
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// The player's extras (milestone P2), their sheets and actions: the sleep timer's sheets, the Speed sheet, Repeat a
// part on and off, a bookmark made and its note (their lists: BookmarksScreen.kt), a book's chapters, Play on, the
// player's Add to, Song info and Make a tone (the library's sheets), and the toasts the service sends. What shows on the
// player itself is in PlayerChips.kt; player/PlaybackExtras.kt and player/Sleep.kt hold the rules and the state.

// Rules, as pure functions

/** The Custom stepper: minutes by 1 up to 10 and by 5 above, songs by 1, within their ranges. */
@HiddenFromObjC
fun nextCustom(value: Int, up: Boolean, songs: Boolean): Int {
    if (songs) return (value + if (up) 1 else -1).coerceIn(SLEEP_CUSTOM_SONGS)
    val step = if (value < CUSTOM_FINE_UNTIL || (value == CUSTOM_FINE_UNTIL && !up)) 1 else CUSTOM_STEP
    return (value + if (up) step else -step).coerceIn(SLEEP_CUSTOM_MINUTES)
}

private const val CUSTOM_FINE_UNTIL: Int = 10
private const val CUSTOM_STEP: Int = 5

/** The song playing as the library knows it, its id hint too. */
@HiddenFromObjC
fun PlayerUi.ref(): SongRef = song?.ref ?: item.song

// What the player opens

/** The extras' sheets and dialogs: one at a time. [BOOKMARK] is the note of the bookmark just added, [BOOKMARKS] the list. */
@HiddenFromObjC
enum class ExtrasSheet { SLEEP, SLEEP_MINUTES, SLEEP_SONGS, SPEED, BOOKMARK, BOOKMARKS }

/**
 * The player's extras on screen: which sheet is open, and the actions of P2's routes ([route]). Add to, Song info, Make a
 * tone, Cut and Move to trash open the library's sheets ([songSheets], L1's one door, drawn over the player by
 * [PlayerExtrasHost]). The state lives in [PlayerExtras]; the service applies it. Main thread.
 */
@Stable
@HiddenFromObjC
class PlayerExtrasUi internal constructor(
    val extras: PlayerExtras,
    val songSheets: SongSheets,
    private val graph: UiGraph,
    private val toasts: ToastState,
    private val scope: CoroutineScope,
) {
    var open: ExtrasSheet? by mutableStateOf(null)

    /** The bookmark just added whose note the dialog writes. */
    var noting: SongMark? by mutableStateOf(null)
        private set

    /** Whose bookmarks [ExtrasSheet.BOOKMARKS] lists, though the next song plays by now. */
    var marksOf: PlayerUi? by mutableStateOf(null)
        private set

    /**
     * P2's routes of the player's "⋯" and the sleep chip, Share's, and Move to trash (the song sheet's own dialogs, then
     * the phone's where it has a trash: the song playing gives way to the next once it is gone); false for a route it does not fill.
     * [names]: "Show file names"; [lyrics]: what the song's lyrics can be shared as; [about]: whose song the rows that take
     * one mean, the one the "⋯" was opened on though the next plays by now ([ui]).
     */
    fun route(route: PlayerRoute, ui: PlayerUi, names: LibrarySettings, lyrics: LyricsShare?, about: PlayerUi = ui): Boolean {
        val song = about.ref()
        when (route) {
            PlayerRoute.ADD_TO -> songSheets.show(OpenSheet.AddTo(listOf(song), null, about.song?.let { displayTitle(it, names) } ?: song.path.substringAfterLast('/')))
            PlayerRoute.SONG_INFO -> {
                graph.songOpened(song.path)
                songSheets.show(OpenSheet.Info(song))
            }
            PlayerRoute.MAKE_TONE -> songSheets.show(OpenSheet.MakeTone(song))
            PlayerRoute.CUT -> songSheets.show(OpenSheet.Cut(song))
            PlayerRoute.SHARE -> scope.launch { toasts.say(graph.shareSheet.shareSongs(listOfNotNull(about.song)) { displayTitle(it, names) }) }
            PlayerRoute.SHARE_LYRICS -> lyrics?.let { songSheets.show(OpenSheet.ShareLyrics(song, it == LyricsShare.SYNCED)) }
            PlayerRoute.SEND -> songSheets.show(OpenSheet.SendTo(listOf(song), CardKind.SONG))
            PlayerRoute.MOVE_TO_TRASH -> about.song?.let { songSheets.show(OpenSheet.Trash(listOf(it.ref))) }
            PlayerRoute.SPEED -> open = ExtrasSheet.SPEED
            PlayerRoute.SLEEP -> open = ExtrasSheet.SLEEP
            PlayerRoute.REPEAT_PART -> togglePart(ui)
            PlayerRoute.PLAY_ON -> if (!graph.playOn()) say(Res.string.play_on_none, glyph(Glyph.SPEAKER))
            PlayerRoute.BOOKMARK -> addBookmark(ui)
            PlayerRoute.BOOKMARKS -> {
                marksOf = about
                open = ExtrasSheet.BOOKMARKS
            }
            else -> return false
        }
        return true
    }

    fun close() {
        open = null
    }

    /** A sleep timer set: the music plays (the timer is for music playing), and the sheet closes. */
    fun setSleep(timer: SleepTimer, ui: PlayerUi) {
        extras.sleep.value = timer
        open = null
        if (!ui.playing) graph.player.play()
    }

    fun sleepOff() {
        extras.sleep.value = null
        open = null
        say(Res.string.sleep_turned_off, glyph(Glyph.TIMER_OFF))
    }

    /** "Repeat a part": on at the spot playing, or off when the song's part repeats. */
    fun togglePart(ui: PlayerUi) {
        val path = ui.path()
        if (partShown(extras.state.value.part, path)) return stopPart()
        val part = abPart(path, ui.positionAt(sinceBootNanos() / 1_000_000), ui.durationMs)
            ?: return say(Res.string.part_too_short, glyph(Glyph.REPEAT))
        extras.change { it.copy(part = part) }
        say(Res.string.part_started, glyph(Glyph.REPEAT))
    }

    fun stopPart() {
        extras.change { it.copy(part = null) }
        say(Res.string.part_stopped, glyph(Glyph.REPEAT))
    }

    /**
     * A bookmark at the spot playing, kept at once: two taps from the player (its "⋯", Bookmark). Its toast's Add note
     * opens the note dialog for it ([noting]); the bookmarks list removes one added by mistake.
     */
    fun addBookmark(ui: PlayerUi) {
        val song = ui.ref()
        val mark = extras.edit { it.withBookmark(song, ui.positionAt(sinceBootNanos() / 1_000_000), "", Clock.System.now().toEpochMilliseconds()) }
            ?: return say(if (extras.ready.value) Res.string.bookmark_full else Res.string.bookmark_not_saved, glyph(Glyph.ERROR), Tone.ERROR)
        scope.launch {
            val note = toasts.show(Toast(getString(Res.string.bookmark_added, clock(mark.positionMs)), glyph(Glyph.BOOKMARK_ADD), action = getString(Res.string.bookmark_add_note)))
            if (note) {
                noting = SongMark(song, mark)
                open = ExtrasSheet.BOOKMARK
            }
        }
    }

    private fun say(message: StringResource, icon: Int, tone: Tone? = null) {
        scope.launch { toasts.show(Toast(getString(message), icon, tone)) }
    }
}

/** The player's extras for the player screen. */
@Composable
fun rememberPlayerExtras(): PlayerExtrasUi {
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val songSheets = rememberSongSheets()
    return remember(graph, toasts, scope, songSheets) { PlayerExtrasUi(graph.extras, songSheets, graph, toasts, scope) }
}

/** The sheet or dialog [extras] has open over the player, P2's or the library's; Speed goes once the music is on a TV. */
@Composable
fun PlayerExtrasHost(extras: PlayerExtrasUi, ui: PlayerUi) {
    val onTv = rememberTvState().onTv()
    LaunchedEffect(onTv, extras.open) { if (onTv && extras.open == ExtrasSheet.SPEED) extras.close() }
    when (extras.open) {
        ExtrasSheet.SLEEP -> SleepSheet(extras, ui)
        ExtrasSheet.SLEEP_MINUTES -> CustomSleepSheet(extras, ui, songs = false)
        ExtrasSheet.SLEEP_SONGS -> CustomSleepSheet(extras, ui, songs = true)
        ExtrasSheet.SPEED -> SpeedSheet(extras, ui)
        ExtrasSheet.BOOKMARK -> extras.noting?.let { at ->
            BookmarkNoteDialog(at.mark, onDismiss = extras::close) { note ->
                extras.close()
                extras.extras.change { it.withNote(at.song.path, at.mark, note) }
            }
        }
        ExtrasSheet.BOOKMARKS -> extras.marksOf?.let { BookmarksSheet(it.copy(library = ui.library), extras::close) }
        null -> Unit
    }
    SongSheetsHost(extras.songSheets)
}

// The sleep timer

/**
 * After a time (15 min to 1 hour, Custom) or after songs (End of song, 3, 5, Custom), and a book's End of chapter, in place
 * of End of song in a folder book; the readout and Turn off while one runs.
 */
@Composable
private fun SleepSheet(extras: PlayerExtrasUi, ui: PlayerUi) {
    val timer = extras.extras.sleep.collectAsStateWithLifecycle().value
    val footer: (@Composable ColumnScope.() -> Unit)? = timer?.let {
        { LyrifyButton(stringResource(Res.string.sleep_turn_off), extras::sleepOff, Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = glyph(Glyph.TIMER_OFF)) }
    }
    LyrifySheet(onDismiss = extras::close, footer = footer) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(painterOf(glyph(Glyph.SNOOZE)), contentDescription = null, tint = LocalBrandColors.current.highlight, modifier = Modifier.size(26.dp))
            Text(stringResource(Res.string.sleep_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        }
        // A book with chapters: End of chapter. A folder book's chapter is a whole file, so there it is End of song, offered once.
        val book = rememberBookNow(ui)?.takeIf { it.chapters.isNotEmpty() }
        val folder = book?.book?.kind == BookKind.FOLDER
        if (timer != null) SleepReadout(timer, ui, chapter = sleepToChapter(timer, folder))
        Text(stringResource(Res.string.sleep_sentence), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SectionTitle(stringResource(Res.string.sleep_after_time))
        val byTime = timer as? SleepTimer.ByTime
        // The prototype's .srow2.t5: the times and Custom in five equal capsules.
        OptionRow(
            count = SLEEP_MINUTES.size + 1,
            chosen = { at -> if (at == SLEEP_MINUTES.size) byTime?.custom == true else byTime?.let { !it.custom && it.minutes == SLEEP_MINUTES[at] } == true },
            onPick = { at -> if (at == SLEEP_MINUTES.size) extras.open = ExtrasSheet.SLEEP_MINUTES else extras.setSleep(sleepFor(SLEEP_MINUTES[at], sinceBootNanos() / 1_000_000), ui) },
        ) { at ->
            val minutes = SLEEP_MINUTES.getOrNull(at)
            Text(
                when (minutes) {
                    null -> stringResource(Res.string.sleep_custom)
                    60 -> stringResource(Res.string.sleep_hour)
                    else -> stringResource(Res.string.sleep_minutes_chip, plainNumber(minutes.toLong()))
                },
            )
        }
        SectionTitle(stringResource(Res.string.sleep_after_songs))
        val bySongs = timer as? SleepTimer.BySongs
        val songs = if (folder) SLEEP_SONGS - 1 else SLEEP_SONGS
        // The prototype's .srow2.s4: "End of song" wider (1.55 to 1), then the counts and Custom.
        OptionRow(
            count = songs.size + 1,
            weights = songs.map { if (it == 1) END_OF_SONG_SHARE else 1f } + 1f,
            chosen = { at -> if (at == songs.size) bySongs?.custom == true else bySongs?.let { !it.custom && it.songs == songs[at] } == true },
            onPick = { at -> if (at == songs.size) extras.open = ExtrasSheet.SLEEP_SONGS else extras.setSleep(sleepAfter(songs[at]), ui) },
        ) { at ->
            val count = songs.getOrNull(at)
            Text(
                when (count) {
                    null -> stringResource(Res.string.sleep_custom)
                    1 -> stringResource(Res.string.sleep_end_of_song)
                    else -> pluralStringResource(Res.plurals.sleep_songs_chip, count, plainNumber(count.toLong()))
                },
            )
        }
        book?.let { now ->
            SectionTitle(stringResource(Res.string.sleep_this_book))
            OptionRow(
                count = 1,
                chosen = { timer is SleepTimer.ByChapter || sleepToChapter(timer, folder) },
                onPick = { extras.setSleep(if (folder) sleepAfter(1) else sleepToChapterEnd(now.chapters, ui.positionAt(sinceBootNanos() / 1_000_000)) ?: sleepAfter(1), ui) },
            ) { Text(stringResource(Res.string.sleep_end_of_chapter)) }
        }
    }
}

/** What is left: the time, the songs to go (this one too), or the time to the end of the last song, or of the [chapter]. */
@Composable
private fun SleepReadout(timer: SleepTimer, ui: PlayerUi, chapter: Boolean) {
    val now = rememberClockState(true, everyMs = 500)
    // To the second, as [clock] shows it: the readout recomposes once a second, never on the half-second ticks (u2fix).
    val left by remember(timer, ui) { derivedStateOf { sleepLeftMs(timer, now.value, ui.positionAt(now.value), ui.durationMs, ui.speed)?.let { it / 1_000 * 1_000 } } }
    val (value, words) = when {
        timer is SleepTimer.BySongs && timer.left > 1 -> timer.left.toString() to stringResource(Res.string.sleep_songs_left)
        timer is SleepTimer.BySongs -> clock(left ?: 0) to stringResource(if (chapter) Res.string.sleep_chapter_left else Res.string.sleep_song_left)
        else -> clock(left ?: 0) to stringResource(Res.string.sleep_time_left)
    }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(value, style = MaterialTheme.typography.displaySmall.tabular().copy(fontWeight = FontWeight.SemiBold))
        Text(words, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
    }
}

/** Custom: a number of minutes or of songs, with Less and More, then Start timer. */
@Composable
private fun CustomSleepSheet(extras: PlayerExtrasUi, ui: PlayerUi, songs: Boolean) {
    val running = extras.extras.sleep.collectAsStateWithLifecycle().value
    var value by rememberSaveable(songs) {
        mutableIntStateOf(
            when {
                songs && running is SleepTimer.BySongs && running.custom -> running.songs
                !songs && running is SleepTimer.ByTime && running.custom -> running.minutes
                songs -> 2
                else -> 20
            },
        )
    }
    val start = {
        extras.setSleep(if (songs) sleepAfter(value, custom = true) else sleepFor(value, sinceBootNanos() / 1_000_000, custom = true), ui)
    }
    LyrifySheet(
        onDismiss = extras::close,
        footer = { LyrifyButton(stringResource(Res.string.sleep_start), start, Modifier.fillMaxWidth(), icon = glyph(Glyph.SNOOZE)) },
    ) {
        Text(stringResource(if (songs) Res.string.sleep_custom_songs else Res.string.sleep_custom_time), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(
            stringResource(if (songs) Res.string.sleep_custom_songs_sentence else Res.string.sleep_custom_time_sentence),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            val range = if (songs) SLEEP_CUSTOM_SONGS else SLEEP_CUSTOM_MINUTES
            StepButton(glyph(Glyph.REMOVE), stringResource(Res.string.sleep_less), enabled = value > range.first) { value = nextCustom(value, up = false, songs) }
            val unit = if (songs) pluralStringResource(Res.plurals.sleep_unit_songs, value) else stringResource(Res.string.sleep_unit_minutes)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Text(value.toString(), style = MaterialTheme.typography.displayMedium.tabular().copy(fontWeight = FontWeight.SemiBold))
                Text(unit, style = body(15f, 20, 500), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
            }
            StepButton(glyph(Glyph.ADD), stringResource(Res.string.sleep_more), enabled = value < range.last) { value = nextCustom(value, up = true, songs) }
        }
    }
}

@Composable
private fun StepButton(icon: Int, label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(colors.surfaceContainerHigh, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
    ) { Icon(painterOf(icon), contentDescription = null, tint = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.38f), modifier = Modifier.size(26.dp)) }
}

// Speed and pitch

/**
 * Speed: the chips and a fine slider (0.5× to 2×), "Keep pitch" (on) with a pitch slider in semitones when off, and
 * "This song only": what is set moves to the song, and the usual speed goes back to what it was when the sheet opened.
 * Sliders store their value when let go.
 */
@Composable
private fun SpeedSheet(extras: PlayerExtrasUi, ui: PlayerUi) {
    val store = extras.extras
    val state = store.state.collectAsStateWithLifecycle().value
    val path = ui.path()
    val usualAtOpen = remember { store.state.value.usual }
    val readAtOpen = remember { store.readable }
    // A book plays at its own speed, kept with the book (PlayerChips.kt).
    val book = rememberBookSpeed(ui)
    val speed = book?.speed ?: state.speedOf(path)
    val own = path in state.speeds
    var sliding by remember { mutableStateOf<Float?>(null) }
    var pitching by remember { mutableStateOf<Int?>(null) }
    val shown = speed.copy(speed = sliding ?: speed.speed, semitones = pitching ?: speed.semitones)
    val set: ((Speed) -> Speed) -> Unit = book?.set ?: { change -> store.change { it.withSpeed(ui.ref(), change) } }
    LyrifySheet(
        onDismiss = extras::close,
        footer = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                LyrifyButton(stringResource(Res.string.speed_reset), { set { Speed() } }, Modifier.weight(1f), kind = ButtonKind.SECONDARY, enabled = speed != Speed())
                LyrifyButton(stringResource(Res.string.speed_done), extras::close, Modifier.weight(1f))
            }
        },
    ) {
        Text(stringResource(Res.string.speed_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(Res.string.speed_value, speedNumber(shown.speed)), style = MaterialTheme.typography.displaySmall.tabular().copy(fontWeight = FontWeight.SemiBold))
            val pitch = when {
                shown.keepPitch -> stringResource(Res.string.speed_pitch_kept)
                shown.semitones != 0 -> stringResource(Res.string.speed_pitch_moved, semitonesText(shown.semitones))
                else -> stringResource(Res.string.speed_pitch_follows)
            }
            Text(pitch, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
        }
        // The prototype's .spdchips: six equal 44 dp capsules.
        OptionRow(count = SPEEDS.size, height = 44.dp, chosen = { at -> shown.speed == SPEEDS[at] }, onPick = { at -> set { it.copy(speed = SPEEDS[at]) } }) { at ->
            Text(stringResource(Res.string.speed_value, speedNumber(SPEEDS[at])), style = OptionText.tabular())
        }
        val fine = stringResource(Res.string.speed_fine)
        val fineValue = stringResource(Res.string.speed_value, speedNumber(shown.speed))
        Slider(
            value = shown.speed,
            onValueChange = { sliding = it },
            onValueChangeFinished = {
                sliding?.let { value -> set { it.copy(speed = value) } }
                sliding = null
            },
            valueRange = SPEEDS.first()..SPEEDS.last(),
            steps = ((SPEEDS.last() - SPEEDS.first()) * SPEED_STEPS_PER_X).roundToInt() - 1,
            colors = sliderColors(),
            modifier = Modifier.semantics {
                contentDescription = fine
                stateDescription = fineValue
            },
        )
        SheetSwitch(glyph(Glyph.GRAPHIC_EQ), stringResource(Res.string.speed_keep_pitch), stringResource(if (shown.keepPitch) Res.string.speed_keep_pitch_on else Res.string.speed_keep_pitch_off), shown.keepPitch) { on ->
            set { it.copy(keepPitch = on) }
        }
        if (!shown.keepPitch) {
            val title = stringResource(Res.string.speed_pitch, semitonesText(shown.semitones))
            Column {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(Res.string.speed_semitones), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Slider(
                    value = shown.semitones.toFloat(),
                    onValueChange = { pitching = it.roundToInt() },
                    onValueChangeFinished = {
                        pitching?.let { value -> set { it.copy(semitones = value) } }
                        pitching = null
                    },
                    valueRange = SEMITONES.first.toFloat()..SEMITONES.last.toFloat(),
                    steps = SEMITONES.last - SEMITONES.first - 1,
                    colors = sliderColors(),
                    modifier = Modifier.semantics { contentDescription = title },
                )
            }
        }
        if (book != null) {
            Text(stringResource(Res.string.speed_book_sentence), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@LyrifySheet
        }
        SheetSwitch(glyph(Glyph.MUSIC_NOTE), stringResource(Res.string.speed_this_song), stringResource(if (own) Res.string.speed_this_song_on else Res.string.speed_this_song_off), own) { on ->
            // Opened before the usual speed was read, and none set by then: back to the one kept.
            store.change { it.thisSongOnly(ui.ref(), on, store.usualKept?.takeIf { !readAtOpen && usualAtOpen == Speed() } ?: usualAtOpen) }
        }
        Text(stringResource(if (own) Res.string.speed_own_sentence else Res.string.speed_usual_sentence), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// A book's chapters

/**
 * "Chapters", from the player: a row per chapter with its number, title and start, a check on those heard, the one
 * playing highlighted and in view. A tap plays it. Past the cap, the last row says how many more there are.
 */
@Composable
fun ChapterSheet(ui: PlayerUi, onDismiss: () -> Unit) {
    val graph = LocalUiGraph.current
    val connection = remember(graph) { graph.player }
    val now = rememberBookNow(ui) ?: return onDismiss()
    val leftOut = remember(graph) { graph.books }.state.collectAsStateWithLifecycle().value.entryOf(now.book)?.chaptersLeftOut ?: 0
    val scroll = rememberScrollState()
    val row = with(LocalDensity.current) { CHAPTER_ROW.toPx() }
    // The chapter playing in view when the sheet opens.
    LaunchedEffect(Unit) { if (now.chapter > 2) scroll.scrollTo(((now.chapter - 2) * row).toInt()) }
    LyrifySheet(onDismiss = onDismiss, spacing = 0.dp, padding = 12.dp, scroll = scroll) {
        Text(stringResource(Res.string.books_chapters), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).semantics { heading() })
        now.chapters.forEachIndexed { index, chapter ->
            val heard = index < now.chapter
            val shown = chapterTitle(now.chapters, index)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = CHAPTER_ROW)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (index == now.chapter) LocalBrandColors.current.highlightContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0f))
                    .combinedClickable(role = Role.Button) {
                        goToChapter(connection, now, index)
                        onDismiss()
                    }
                    .semantics(mergeDescendants = true) { if (index == now.chapter) selected = true }
                    .padding(horizontal = 8.dp),
            ) {
                val ink = if (index == now.chapter) LocalBrandColors.current.onHighlightContainer else MaterialTheme.colorScheme.onSurface
                Text("${index + 1}", style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 28.dp))
                Text(shown, style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(clock(chapter.startMs), style = MaterialTheme.typography.bodySmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (heard) {
                    Icon(painterOf(glyph(Glyph.CHECK)), contentDescription = stringResource(Res.string.book_heard), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                } else {
                    Box(Modifier.size(18.dp))
                }
            }
        }
        if (leftOut > 0) {
            Text(pluralStringResource(Res.plurals.book_chapters_left_out, leftOut, plainNumber(leftOut.toLong())), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp))
        }
    }
}

/** A row of the chapter sheet. */
private val CHAPTER_ROW = 52.dp

// The toasts the service sends

/** "Resumed at 23:10" with Start over, the sleep timer's end, and a tapped Play that iOS refused: shown while the app is in view. */
@Composable
fun ExtrasToasts() {
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    val extras = remember(graph) { graph.extras }
    LaunchedEffect(extras, toasts) {
        var resumed: Job? = null
        extras.said.collect { said ->
            // Its words are read here, in turn: what was said last is shown last.
            val toast = when (said) {
                is ExtrasSaid.Resumed -> Toast(getString(Res.string.place_resumed, clock(said.positionMs)), glyph(Glyph.RESUME), action = getString(Res.string.place_start_over))
                ExtrasSaid.SleepEnded -> Toast(getString(Res.string.sleep_ended), glyph(Glyph.SNOOZE))
                ExtrasSaid.Refused -> Toast(getString(Res.string.play_refused), glyph(Glyph.INFO), holds = true)
            }
            // The song doesn't play: where it would have gone on from is not told after the refusal.
            if (said == ExtrasSaid.Refused) resumed?.cancel()
            val shown = launch { if (toasts.show(toast) && said is ExtrasSaid.Resumed) startOver(graph, said.path) }
            if (said is ExtrasSaid.Resumed) resumed = shown
        }
    }
}

/** "Start over": the song at [path] plays from its start, and its place is forgotten. */
private fun startOver(graph: UiGraph, path: String) {
    if (graph.player.ui.value?.path() == path) graph.player.seekTo(0)
    graph.extras.change { it.withPlace(SongRef(path, it.ids[path]), null) }
}

/**
 * One choice of a few as equal capsules in a row (the prototype's .opt grid): [height] tall, 6 dp apart, shared by
 * [weights]; the chosen one ([chosen]) on the brand's container with a coral ring and semibold words, changing over 0.12 s.
 */
@Composable
private fun OptionRow(
    count: Int,
    chosen: (Int) -> Boolean,
    onPick: (Int) -> Unit,
    height: Dp = 48.dp,
    weights: List<Float> = List(count) { 1f },
    label: @Composable (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val brand = LocalBrandColors.current
    val reduced = LocalReducedMotion.current
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
        repeat(count) { at ->
            val on = chosen(at)
            val fill by animateColorAsState(if (on) brand.highlightContainer else colors.surfaceContainerHigh, motion(tween(Motion.QUICK_MS), reduced), label = "option")
            val ring by animateColorAsState(if (on) brand.highlight else Color.Transparent, motion(tween(Motion.QUICK_MS), reduced), label = "option ring")
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(weights[at])
                    .height(height)
                    .clip(CircleShape)
                    .selectable(on, role = Role.RadioButton) { onPick(at) }
                    .background(fill, CircleShape)
                    .border(1.5.dp, ring, CircleShape)
                    .padding(horizontal = 2.dp),
            ) {
                CompositionLocalProvider(
                    LocalContentColor provides if (on) brand.onHighlightContainer else colors.onSurface,
                    LocalTextStyle provides OptionText.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium),
                ) { label(at) }
            }
        }
    }
}

/** An option's words (.opt): 14/20 medium. */
private val OptionText = body(14f, 20, 500)

/** "End of song" takes this much of the row against 1 for each count (.srow2.s4). */
private const val END_OF_SONG_SHARE = 1.55f
