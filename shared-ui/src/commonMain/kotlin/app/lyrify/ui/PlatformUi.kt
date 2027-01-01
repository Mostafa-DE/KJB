@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

// What the shared screens need from each phone (lyrify-bench handoff/ios/u-plan.md 3): one expect per need, its Android
// and iPhone actuals in PlatformUi.android.kt and PlatformUi.ios.kt.

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lyrify.huddle.NowCover
import kotlinx.coroutines.flow.Flow
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** KJB's two variable fonts, one file each for both phones (androidMain/res/font). */
internal enum class FontFile { ROBOTO_FLEX, BRICOLAGE_GROTESQUE }

/** [file] as the font of [weight], its axes set by [settings]. */
internal expect fun font(file: FontFile, weight: FontWeight, settings: FontVariation.Settings): Font

/** Whether the phone has animations off ([LocalReducedMotion]). */
@Composable
internal expect fun reducedMotion(): Boolean

/** Whether glass chrome may blur what is under it ([LocalGlassBlur]). */
@Composable
internal expect fun glassBlur(): Boolean

/** Whether the phone draws a blur at all ([Backdrop]): Android 11 does not. */
internal expect val blurs: Boolean

/** A back swipe as the phone reports it: how far ([progress], 0 to 1) and whether it started at the left edge. */
@HiddenFromObjC
data class BackProgress(val progress: Float, val fromLeft: Boolean)

/**
 * Predictive back, as Android's [androidx.activity.compose.PredictiveBackHandler]: [onBack] collects the gesture and
 * runs to its end, or is cancelled when the gesture is given up. Android forwards to that handler.
 */
@Composable
@HiddenFromObjC
expect fun PredictiveBack(enabled: Boolean = true, onBack: suspend (Flow<BackProgress>) -> Unit)

/** Back as the phone reports it, with no swipe to follow: Android's [androidx.activity.compose.BackHandler]. */
@Composable
@HiddenFromObjC
expect fun BackHandler(enabled: Boolean = true, onBack: () -> Unit)

/** The icons the shared files draw or hand out; callers' own icons stay Android drawable ids ([painterOf]). */
internal enum class Glyph {
    CHEVRON_RIGHT, PAUSE_FILL, PLAY_ARROW_FILL, FAVORITE_FILL,
    LYRICS_FILL, LYRICS, AUTO_AWESOME_FILL, HEARING_FILL, HELP_FILL, HOURGLASS_TOP_FILL,
    SYNC_PROBLEM, REPLAY, SAVE, SEARCH_OFF, PIANO, VOICE_OVER_OFF, DO_NOT_DISTURB_ON,
    DIFFERENCE, PERSON_OFF, DELETE, SEARCH, CHECK, BRAND_K,
    FOLDER_OPEN, LIBRARY_MUSIC, HELP, ARROW_BACK, SMARTPHONE, LOCK, INFO,
    QUEUE_MUSIC, QUEUES, FAVORITE, DOWNLOAD, AUTO_STORIES, BAR_CHART, GROUP, HANDYMAN,
    LIBRARY_MUSIC_FILL, HANDYMAN_FILL, SHUFFLE, PLAYLIST_ADD, SORT, KEYBOARD_ARROW_DOWN,
    HUDDLE, ADD, CLOSE, CONTENT_PASTE, ERROR, MORE_HORIZ, MUSIC_NOTE, SEND, CONTENT_COPY, NOTES, SHARE, TUNE, VISIBILITY,
    PHOTO_LIBRARY, HIDE_IMAGE,
    BLUETOOTH, DRAG_INDICATOR, HEADPHONES, LOCAL_FIRE_DEPARTMENT, LOGOUT, PERSON, SKIP_NEXT_FILL, STOP_CIRCLE,
    ADD_REACTION, EXPAND_LESS, EXPAND_MORE, MAIL, SETTINGS,
    ALBUM, CHECK_CIRCLE, EDIT, HISTORY, SWAP_HORIZ, VISIBILITY_OFF, FOLDER_OFF,
    CHECKLIST, MERGE, PLAYLIST_REMOVE, QUEUE_PLAY_NEXT, GRAPHIC_EQ,
    FOLDER_FILL, SCHEDULE, TIMER_OFF,
    CATEGORY, CALENDAR_MONTH, FLAG,
    CHAPTER_NEXT, CHAPTER_PREVIOUS, EXPLORE, FORMAT_LIST_NUMBERED, FORWARD_5, FORWARD_10, FORWARD_15, FORWARD_30,
    REPEAT, REPEAT_ONE, REPLAY_5, REPLAY_10, REPLAY_15, REPLAY_30, SKIP_PREVIOUS_FILL,
    SNOOZE, SPEED,
    DESCRIPTION, BLOCK, BOOKMARK, BOOKMARK_ADD, CONTENT_CUT, EQUALIZER, RING_VOLUME, SELL, SPEAKER,
    REMOVE, RESUME,
    AUTO_AWESOME, BACKUP, BATTERY_FULL, CONTRAST, DARK_MODE, MOVIE,
    NOTIFICATIONS, REFRESH, SETTINGS_BACKUP_RESTORE, SYSTEM_UPDATE,
    TAB, TRAVEL_EXPLORE, VOLUME_UP, WIDGETS, WIFI,
    ARROW_DOWNWARD, ARROW_UPWARD,
    EMOJI_EVENTS, PAUSE_CIRCLE, TOUCH_APP,
    EDIT_NOTE,
    OPEN_IN_FULL,
    CLEAR_ALL, PUSH_PIN,
    TV,
}

/**
 * Inside a sheet's content: its window's exit (the SheetWindow style in androidMain res). A sheet its own button closes
 * leaves the composition at once, so the window slides a little and fades away with its scrim instead of vanishing.
 */
@Composable
internal expect fun SheetWindowExit()

/**
 * Inside a sheet's content: Back as the phone sends it to the sheet, as [PredictiveBack] hears the page's; Material's own
 * is off. On Android it comes to the sheet's own window, while Material listens at the page's under a shell that lends its
 * own dispatcher ([TourHost], a kept root). On the iPhone one place hears Back for every window, the newest listener first.
 */
@Composable
internal expect fun SheetWindowBack(enabled: Boolean, onBack: suspend (Flow<BackProgress>) -> Unit)

/**
 * Tracks [change]'s finger, now [at] by its own movement since it landed, on something that goes along with it: Compose
 * 1.13.0 reads it on the screen on Android, but on the iPhone inside that something, where it hardly moves.
 */
internal expect fun VelocityTracker.addFinger(change: PointerInputChange, at: Offset)

/** Whether Compose's own drags read their speed on the screen, not inside what goes along with the finger ([addFinger]). */
internal expect val dragsReadTheScreen: Boolean

/** A dialog window whose system bars' icons follow the theme; [platformDim] false for one that draws its own scrim. */
@Composable
@HiddenFromObjC
expect fun PlainDialogWindow(platformDim: Boolean = true)

/** ConfirmDialog's, FullScreen's and JoinedDialog's window: both actuals keep KJB's own scrim edge to edge. */
internal expect fun confirmDialogProperties(): DialogProperties

/** [which] as an Android drawable id; on the iPhone, 1 plus its place in [Glyph], 0 meaning no icon. */
internal expect fun glyph(which: Glyph): Int

/** [icon], an Android drawable id of :app's or :shared-ui's, painted; on the iPhone, the glyph [glyph] gave. */
@Composable
internal expect fun painterOf(icon: Int): Painter

/** [icon], as [painterOf] takes it, as its vector: for a glyph drawn path by path (HuddleButton's friends and note). */
@Composable
internal expect fun vectorOf(icon: Int): ImageVector

/**
 * Each of [app.lyrify.huddle.Messages.CAMP_REACTIONS]' art (Google's Noto Animated Emoji, credited in NOTICE): on Android
 * its raw WebP's id, or the pig face's still PNG's; on the iPhone, 1 plus its place.
 */
@HiddenFromObjC
expect val REACTION_ART: List<Int>

/** [art] of [REACTION_ART] still, as its image is (the pig face, which [ReactionEmoji] bounces); null when it does not decode. */
@Composable
internal expect fun reactionStill(art: Int): Painter?

/**
 * [art] of [REACTION_ART] at [size], playing as [ReactionEmoji] says ([taps]): Coil's animated decoder on Android; on the
 * iPhone its first frame, still, which Skia decodes (u-plan.md 3). [onError] once it cannot be drawn.
 */
@Composable
internal expect fun ReactionPlay(art: Int, taps: Int?, size: Dp, onError: () -> Unit)

/** A friend's cover or photo to draw, decoded; null when it does not decode. */
@HiddenFromObjC
expect val NowCover.picture: ImageBitmap?

/**
 * The phone's photo picker, which needs no permission to the photos (ProfileSheet's Add photo): the function opens it,
 * and [onPicked] gets the photo picked, turned as the camera held it, about [px] across (Android: its largest halving
 * still that; the iPhone: its shorter side at [px], never scaled up, its longer at most 4096), or null when it could not
 * be read; nothing when none was picked. [onReading] as the iPhone starts to read one, which may first come from iCloud:
 * of several picked meanwhile only the last is given. Android never says so.
 */
@Composable
internal expect fun rememberPhotoPicker(px: Int, onReading: () -> Unit, onPicked: suspend (ImageBitmap?) -> Unit): () -> Unit

/** What the clipboard holds as text, if anything: read only on a tap that asks for it (Paste invite), as Android 12 and later tell the user. */
@HiddenFromObjC
expect fun clipText(): String?

/**
 * This square picture as a JPEG at [quality], scaled down to [px] across when wider ([app.lyrify.huddle.photoOf]'s
 * encoder); empty when the phone cannot encode it, which photoOf takes as no fit.
 */
internal expect fun ImageBitmap.jpeg(px: Int, quality: Int): ByteArray

/**
 * [text] cut to at most [max] characters where a grapheme ends, so an emoji of several (a ZWJ family, a flag) is never
 * split: BreakIterator on Android, NSString's composed character sequences on the iPhone.
 */
internal expect fun graphemeCut(text: String, max: Int): String

/** The scripts the index strip has a stop for, and every other. */
internal enum class NameScript { GREEK, CYRILLIC, ARABIC, HANGUL, HIRAGANA, KATAKANA, HAN, OTHER }

/** The script of [letter]'s first code point: Character.UnicodeScript on Android, [nameScriptOf] on the iPhone. */
internal expect fun nameScript(letter: String): NameScript

/**
 * The script of [letter]'s first code point by [NAME_SCRIPTS], for the iPhone's [nameScript]: neither Foundation nor
 * common Kotlin looks a script up. PlatformUiTest holds it to Android's for every code point.
 */
internal fun nameScriptOf(letter: String): NameScript {
    val first = letter[0]
    val codePoint = if (first.isHighSurrogate() && letter.length > 1 && letter[1].isLowSurrogate()) {
        0x10000 + ((first.code - 0xD800) shl 10) + (letter[1].code - 0xDC00)
    } else {
        first.code
    }
    var low = 0
    var high = NAME_SCRIPTS.size / 3 - 1
    while (low <= high) {
        val middle = (low + high) / 2
        when {
            codePoint < NAME_SCRIPTS[3 * middle] -> high = middle - 1
            codePoint > NAME_SCRIPTS[3 * middle + 1] -> low = middle + 1
            else -> return NameScript.entries[NAME_SCRIPTS[3 * middle + 2]]
        }
    }
    return NameScript.OTHER
}

/** Whether TalkBack (or another touch exploration service) is on, as it changes: the bar never hides from it. */
@Composable
@HiddenFromObjC
expect fun rememberTouchExploring(): Boolean

/** Test tags under this node are resource ids too, as UiAutomator finds them on Android; nothing on the iPhone. */
internal expect fun SemanticsPropertyReceiver.tagsAsResourceIds()

/** Keeps the system's back gesture off this area, as Android's systemGestureExclusion; nothing on the iPhone. */
internal expect fun Modifier.systemGestureExclusion(): Modifier

/**
 * A setting of the phone's, as [read] gives it: read again each time the app comes back, and whenever [changes] says the
 * phone changed it while KJB stayed open (it is handed the re-read and gives back how to stop listening).
 */
@Composable
internal fun phoneSetting(changes: (changed: () -> Unit) -> () -> Unit = { { } }, read: () -> Boolean): Boolean {
    val reading by rememberUpdatedState(read)
    var on by remember { mutableStateOf(read()) }
    LifecycleResumeEffect(Unit) {
        on = reading()
        onPauseOrDispose { }
    }
    DisposableEffect(Unit) {
        val stop = changes { on = reading() }
        onDispose { stop() }
    }
    return on
}

/**
 * Each run of one of the strip's scripts in order: its first and last code point and its [NameScript] ordinal, as
 * JDK 21 (Unicode 15.0) has them. Generated by lyrify-bench scripts/ios/NameScriptRanges.java, sha256
 * 380283f72aa6f5ceeb67044cb4ece84f51e253a02bae3bb492bb0a71ca415dec (NameScriptRanges.sha256 beside it).
 */
private val NAME_SCRIPTS = intArrayOf(
    0x0370, 0x0373, 0, 0x0375, 0x0377, 0, 0x037A, 0x037D, 0, 0x037F, 0x037F, 0,
    0x0384, 0x0384, 0, 0x0386, 0x0386, 0, 0x0388, 0x038A, 0, 0x038C, 0x038C, 0,
    0x038E, 0x03A1, 0, 0x03A3, 0x03E1, 0, 0x03F0, 0x03FF, 0, 0x0400, 0x0484, 1,
    0x0487, 0x052F, 1, 0x0600, 0x0604, 2, 0x0606, 0x060B, 2, 0x060D, 0x061A, 2,
    0x061C, 0x061E, 2, 0x0620, 0x063F, 2, 0x0641, 0x064A, 2, 0x0656, 0x066F, 2,
    0x0671, 0x06DC, 2, 0x06DE, 0x06FF, 2, 0x0750, 0x077F, 2, 0x0870, 0x088E, 2,
    0x0890, 0x0891, 2, 0x0898, 0x08E1, 2, 0x08E3, 0x08FF, 2, 0x1100, 0x11FF, 3,
    0x1C80, 0x1C88, 1, 0x1D26, 0x1D2A, 0, 0x1D2B, 0x1D2B, 1, 0x1D5D, 0x1D61, 0,
    0x1D66, 0x1D6A, 0, 0x1D78, 0x1D78, 1, 0x1DBF, 0x1DBF, 0, 0x1F00, 0x1F15, 0,
    0x1F18, 0x1F1D, 0, 0x1F20, 0x1F45, 0, 0x1F48, 0x1F4D, 0, 0x1F50, 0x1F57, 0,
    0x1F59, 0x1F59, 0, 0x1F5B, 0x1F5B, 0, 0x1F5D, 0x1F5D, 0, 0x1F5F, 0x1F7D, 0,
    0x1F80, 0x1FB4, 0, 0x1FB6, 0x1FC4, 0, 0x1FC6, 0x1FD3, 0, 0x1FD6, 0x1FDB, 0,
    0x1FDD, 0x1FEF, 0, 0x1FF2, 0x1FF4, 0, 0x1FF6, 0x1FFE, 0, 0x2126, 0x2126, 0,
    0x2DE0, 0x2DFF, 1, 0x2E80, 0x2E99, 6, 0x2E9B, 0x2EF3, 6, 0x2F00, 0x2FD5, 6,
    0x3005, 0x3005, 6, 0x3007, 0x3007, 6, 0x3021, 0x3029, 6, 0x302E, 0x302F, 3,
    0x3038, 0x303B, 6, 0x3041, 0x3096, 4, 0x309D, 0x309F, 4, 0x30A1, 0x30FA, 5,
    0x30FD, 0x30FF, 5, 0x3131, 0x318E, 3, 0x31F0, 0x31FF, 5, 0x3200, 0x321E, 3,
    0x3260, 0x327E, 3, 0x32D0, 0x32FE, 5, 0x3300, 0x3357, 5, 0x3400, 0x4DBF, 6,
    0x4E00, 0x9FFF, 6, 0xA640, 0xA69F, 1, 0xA960, 0xA97C, 3, 0xAB65, 0xAB65, 0,
    0xAC00, 0xD7A3, 3, 0xD7B0, 0xD7C6, 3, 0xD7CB, 0xD7FB, 3, 0xF900, 0xFA6D, 6,
    0xFA70, 0xFAD9, 6, 0xFB50, 0xFBC2, 2, 0xFBD3, 0xFD3D, 2, 0xFD40, 0xFD8F, 2,
    0xFD92, 0xFDC7, 2, 0xFDCF, 0xFDCF, 2, 0xFDF0, 0xFDFF, 2, 0xFE2E, 0xFE2F, 1,
    0xFE70, 0xFE74, 2, 0xFE76, 0xFEFC, 2, 0xFF66, 0xFF6F, 5, 0xFF71, 0xFF9D, 5,
    0xFFA0, 0xFFBE, 3, 0xFFC2, 0xFFC7, 3, 0xFFCA, 0xFFCF, 3, 0xFFD2, 0xFFD7, 3,
    0xFFDA, 0xFFDC, 3, 0x10140, 0x1018E, 0, 0x101A0, 0x101A0, 0, 0x10E60, 0x10E7E, 2,
    0x10EFD, 0x10EFF, 2, 0x16FE2, 0x16FE3, 6, 0x16FF0, 0x16FF1, 6, 0x1AFF0, 0x1AFF3, 5,
    0x1AFF5, 0x1AFFB, 5, 0x1AFFD, 0x1AFFE, 5, 0x1B000, 0x1B000, 5, 0x1B001, 0x1B11F, 4,
    0x1B120, 0x1B122, 5, 0x1B132, 0x1B132, 4, 0x1B150, 0x1B152, 4, 0x1B155, 0x1B155, 5,
    0x1B164, 0x1B167, 5, 0x1D200, 0x1D245, 0, 0x1E030, 0x1E06D, 1, 0x1E08F, 0x1E08F, 1,
    0x1EE00, 0x1EE03, 2, 0x1EE05, 0x1EE1F, 2, 0x1EE21, 0x1EE22, 2, 0x1EE24, 0x1EE24, 2,
    0x1EE27, 0x1EE27, 2, 0x1EE29, 0x1EE32, 2, 0x1EE34, 0x1EE37, 2, 0x1EE39, 0x1EE39, 2,
    0x1EE3B, 0x1EE3B, 2, 0x1EE42, 0x1EE42, 2, 0x1EE47, 0x1EE47, 2, 0x1EE49, 0x1EE49, 2,
    0x1EE4B, 0x1EE4B, 2, 0x1EE4D, 0x1EE4F, 2, 0x1EE51, 0x1EE52, 2, 0x1EE54, 0x1EE54, 2,
    0x1EE57, 0x1EE57, 2, 0x1EE59, 0x1EE59, 2, 0x1EE5B, 0x1EE5B, 2, 0x1EE5D, 0x1EE5D, 2,
    0x1EE5F, 0x1EE5F, 2, 0x1EE61, 0x1EE62, 2, 0x1EE64, 0x1EE64, 2, 0x1EE67, 0x1EE6A, 2,
    0x1EE6C, 0x1EE72, 2, 0x1EE74, 0x1EE77, 2, 0x1EE79, 0x1EE7C, 2, 0x1EE7E, 0x1EE7E, 2,
    0x1EE80, 0x1EE89, 2, 0x1EE8B, 0x1EE9B, 2, 0x1EEA1, 0x1EEA3, 2, 0x1EEA5, 0x1EEA9, 2,
    0x1EEAB, 0x1EEBB, 2, 0x1EEF0, 0x1EEF1, 2, 0x1F200, 0x1F200, 4, 0x20000, 0x2A6DF, 6,
    0x2A700, 0x2B739, 6, 0x2B740, 0x2B81D, 6, 0x2B820, 0x2CEA1, 6, 0x2CEB0, 0x2EBE0, 6,
    0x2F800, 0x2FA1D, 6, 0x30000, 0x3134A, 6, 0x31350, 0x323AF, 6,
)

/** Tells the phone a start is done, what it opened on in view: Android's "fully drawn"; nothing on the iPhone. */
@Composable
internal expect fun ReportDrawn()
