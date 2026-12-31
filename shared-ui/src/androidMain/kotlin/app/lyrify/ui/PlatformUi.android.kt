package app.lyrify.ui

import android.Manifest
import android.animation.ValueAnimator
import android.app.UiModeManager
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.os.PowerManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion as excludeSystemGesture
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import androidx.core.view.WindowCompat
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.findViewTreeNavigationEventDispatcherOwner
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowCover
import app.lyrify.player.coverSample
import app.lyrify.sharedui.R
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.AsyncImage
import coil3.compose.AsyncImageModelEqualityDelegate
import coil3.compose.LocalAsyncImageModelEqualityDelegate
import coil3.compose.useExistingImageAsPlaceholder
import coil3.gif.AnimatedImageDecoder
import coil3.gif.onAnimationEnd
import coil3.gif.repeatCount
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.WeakHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.BreakIterator

internal actual fun font(file: FontFile, weight: FontWeight, settings: FontVariation.Settings): Font = Font(
    when (file) {
        FontFile.ROBOTO_FLEX -> R.font.roboto_flex
        FontFile.BRICOLAGE_GROTESQUE -> R.font.bricolage_grotesque
    },
    weight,
    variationSettings = settings,
)

@Composable
internal actual fun reducedMotion(): Boolean = phoneSetting { !ValueAnimator.areAnimatorsEnabled() }

@Composable
internal actual fun glassBlur(): Boolean {
    val context = LocalContext.current
    return phoneSetting { glassOn(context) }
}

internal actual val blurs: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Blur needs Android 12; it is off in Battery Saver and when the user raised contrast (Android 14 and later). */
fun glassBlurs(sdk: Int, powerSave: Boolean, contrast: Float): Boolean = sdk >= Build.VERSION_CODES.S && !powerSave && contrast <= 0f

private fun glassOn(context: Context): Boolean {
    val powerSave = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    val contrast = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) context.getSystemService(UiModeManager::class.java)?.contrast ?: 0f else 0f
    return glassBlurs(Build.VERSION.SDK_INT, powerSave, contrast)
}

@Composable
actual fun PredictiveBack(enabled: Boolean, onBack: suspend (Flow<BackProgress>) -> Unit) {
    PredictiveBackHandler(enabled) { events ->
        onBack(flow { events.collect { emit(BackProgress(it.progress, it.swipeEdge == BackEventCompat.EDGE_LEFT)) } })
    }
}

@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(enabled, onBack)
}

internal actual fun glyph(which: Glyph): Int = when (which) {
    Glyph.CHEVRON_RIGHT -> R.drawable.ic_chevron_right
    Glyph.PAUSE_FILL -> R.drawable.ic_pause_fill
    Glyph.PLAY_ARROW_FILL -> R.drawable.ic_play_arrow_fill
    Glyph.FAVORITE_FILL -> R.drawable.ic_favorite_fill
    Glyph.LYRICS_FILL -> R.drawable.ic_lyrics_fill
    Glyph.LYRICS -> R.drawable.ic_lyrics
    Glyph.AUTO_AWESOME_FILL -> R.drawable.ic_auto_awesome_fill
    Glyph.HEARING_FILL -> R.drawable.ic_hearing_fill
    Glyph.HELP_FILL -> R.drawable.ic_help_fill
    Glyph.HOURGLASS_TOP_FILL -> R.drawable.ic_hourglass_top_fill
    Glyph.SYNC_PROBLEM -> R.drawable.ic_sync_problem
    Glyph.REPLAY -> R.drawable.ic_replay
    Glyph.SAVE -> R.drawable.ic_save
    Glyph.SEARCH_OFF -> R.drawable.ic_search_off
    Glyph.PIANO -> R.drawable.ic_piano
    Glyph.VOICE_OVER_OFF -> R.drawable.ic_voice_over_off
    Glyph.DO_NOT_DISTURB_ON -> R.drawable.ic_do_not_disturb_on
    Glyph.DIFFERENCE -> R.drawable.ic_difference
    Glyph.PERSON_OFF -> R.drawable.ic_person_off
    Glyph.DELETE -> R.drawable.ic_delete
    Glyph.SEARCH -> R.drawable.ic_search
    Glyph.CHECK -> R.drawable.ic_check
    Glyph.BRAND_K -> R.drawable.ic_brand_k
    Glyph.FOLDER_OPEN -> R.drawable.ic_folder_open
    Glyph.LIBRARY_MUSIC -> R.drawable.ic_library_music
    Glyph.HELP -> R.drawable.ic_help
    Glyph.ARROW_BACK -> R.drawable.ic_arrow_back
    Glyph.SMARTPHONE -> R.drawable.ic_smartphone
    Glyph.LOCK -> R.drawable.ic_lock
    Glyph.INFO -> R.drawable.ic_info
    Glyph.QUEUE_MUSIC -> R.drawable.ic_queue_music
    Glyph.QUEUES -> R.drawable.ic_queues
    Glyph.FAVORITE -> R.drawable.ic_favorite
    Glyph.DOWNLOAD -> R.drawable.ic_download
    Glyph.AUTO_STORIES -> R.drawable.ic_auto_stories
    Glyph.BAR_CHART -> R.drawable.ic_bar_chart
    Glyph.GROUP -> R.drawable.ic_group
    Glyph.HANDYMAN -> R.drawable.ic_handyman
    Glyph.LIBRARY_MUSIC_FILL -> R.drawable.ic_library_music_fill
    Glyph.HANDYMAN_FILL -> R.drawable.ic_handyman_fill
    Glyph.SHUFFLE -> R.drawable.ic_shuffle
    Glyph.PLAYLIST_ADD -> R.drawable.ic_playlist_add
    Glyph.SORT -> R.drawable.ic_sort
    Glyph.KEYBOARD_ARROW_DOWN -> R.drawable.ic_keyboard_arrow_down
    Glyph.HUDDLE -> R.drawable.ic_huddle
    Glyph.ADD -> R.drawable.ic_add
    Glyph.CLOSE -> R.drawable.ic_close
    Glyph.CONTENT_PASTE -> R.drawable.ic_content_paste
    Glyph.ERROR -> R.drawable.ic_error
    Glyph.MORE_HORIZ -> R.drawable.ic_more_horiz
    Glyph.MUSIC_NOTE -> R.drawable.ic_music_note
    Glyph.SEND -> R.drawable.ic_send
    Glyph.CONTENT_COPY -> R.drawable.ic_content_copy
    Glyph.NOTES -> R.drawable.ic_notes
    Glyph.SHARE -> R.drawable.ic_share
    Glyph.TUNE -> R.drawable.ic_tune
    Glyph.VISIBILITY -> R.drawable.ic_visibility
    Glyph.PHOTO_LIBRARY -> R.drawable.ic_photo_library
    Glyph.HIDE_IMAGE -> R.drawable.ic_hide_image
    Glyph.BLUETOOTH -> R.drawable.ic_bluetooth
    Glyph.DRAG_INDICATOR -> R.drawable.ic_drag_indicator
    Glyph.HEADPHONES -> R.drawable.ic_headphones
    Glyph.LOCAL_FIRE_DEPARTMENT -> R.drawable.ic_local_fire_department
    Glyph.LOGOUT -> R.drawable.ic_logout
    Glyph.PERSON -> R.drawable.ic_person
    Glyph.SKIP_NEXT_FILL -> R.drawable.ic_skip_next_fill
    Glyph.STOP_CIRCLE -> R.drawable.ic_stop_circle
    Glyph.ADD_REACTION -> R.drawable.ic_add_reaction
    Glyph.EXPAND_LESS -> R.drawable.ic_expand_less
    Glyph.EXPAND_MORE -> R.drawable.ic_expand_more
    Glyph.MAIL -> R.drawable.ic_mail
    Glyph.SETTINGS -> R.drawable.ic_settings
    Glyph.ALBUM -> R.drawable.ic_album
    Glyph.CHECK_CIRCLE -> R.drawable.ic_check_circle
    Glyph.EDIT -> R.drawable.ic_edit
    Glyph.HISTORY -> R.drawable.ic_history
    Glyph.SWAP_HORIZ -> R.drawable.ic_swap_horiz
    Glyph.VISIBILITY_OFF -> R.drawable.ic_visibility_off
    Glyph.FOLDER_OFF -> R.drawable.ic_folder_off
    Glyph.CHECKLIST -> R.drawable.ic_checklist
    Glyph.MERGE -> R.drawable.ic_merge
    Glyph.PLAYLIST_REMOVE -> R.drawable.ic_playlist_remove
    Glyph.QUEUE_PLAY_NEXT -> R.drawable.ic_queue_play_next
    Glyph.GRAPHIC_EQ -> R.drawable.ic_graphic_eq
    Glyph.FOLDER_FILL -> R.drawable.ic_folder_fill
    Glyph.SCHEDULE -> R.drawable.ic_schedule
    Glyph.TIMER_OFF -> R.drawable.ic_timer_off
    Glyph.CATEGORY -> R.drawable.ic_category
    Glyph.CALENDAR_MONTH -> R.drawable.ic_calendar_month
    Glyph.FLAG -> R.drawable.ic_flag
    Glyph.CHAPTER_NEXT -> R.drawable.ic_chapter_next
    Glyph.CHAPTER_PREVIOUS -> R.drawable.ic_chapter_previous
    Glyph.EXPLORE -> R.drawable.ic_explore
    Glyph.FORMAT_LIST_NUMBERED -> R.drawable.ic_format_list_numbered
    Glyph.FORWARD_5 -> R.drawable.ic_forward_5
    Glyph.FORWARD_10 -> R.drawable.ic_forward_10
    Glyph.FORWARD_15 -> R.drawable.ic_forward_15
    Glyph.FORWARD_30 -> R.drawable.ic_forward_30
    Glyph.REPEAT -> R.drawable.ic_repeat
    Glyph.REPEAT_ONE -> R.drawable.ic_repeat_one
    Glyph.REPLAY_5 -> R.drawable.ic_replay_5
    Glyph.REPLAY_10 -> R.drawable.ic_replay_10
    Glyph.REPLAY_15 -> R.drawable.ic_replay_15
    Glyph.REPLAY_30 -> R.drawable.ic_replay_30
    Glyph.SKIP_PREVIOUS_FILL -> R.drawable.ic_skip_previous_fill
    Glyph.SNOOZE -> R.drawable.ic_snooze
    Glyph.SPEED -> R.drawable.ic_speed
    Glyph.DESCRIPTION -> R.drawable.ic_description
    Glyph.BLOCK -> R.drawable.ic_block
    Glyph.BOOKMARK -> R.drawable.ic_bookmark
    Glyph.BOOKMARK_ADD -> R.drawable.ic_bookmark_add
    Glyph.CONTENT_CUT -> R.drawable.ic_content_cut
    Glyph.EQUALIZER -> R.drawable.ic_equalizer
    Glyph.RING_VOLUME -> R.drawable.ic_ring_volume
    Glyph.SELL -> R.drawable.ic_sell
    Glyph.SPEAKER -> R.drawable.ic_speaker
    Glyph.REMOVE -> R.drawable.ic_remove
    Glyph.RESUME -> R.drawable.ic_resume
    Glyph.AUTO_AWESOME -> R.drawable.ic_auto_awesome
    Glyph.BACKUP -> R.drawable.ic_backup
    Glyph.BATTERY_FULL -> R.drawable.ic_battery_full
    Glyph.CONTRAST -> R.drawable.ic_contrast
    Glyph.DARK_MODE -> R.drawable.ic_dark_mode
    Glyph.MOVIE -> R.drawable.ic_movie
    Glyph.NOTIFICATIONS -> R.drawable.ic_notifications
    Glyph.REFRESH -> R.drawable.ic_refresh
    Glyph.SETTINGS_BACKUP_RESTORE -> R.drawable.ic_settings_backup_restore
    Glyph.SYSTEM_UPDATE -> R.drawable.ic_system_update
    Glyph.TAB -> R.drawable.ic_tab
    Glyph.TRAVEL_EXPLORE -> R.drawable.ic_travel_explore
    Glyph.VOLUME_UP -> R.drawable.ic_volume_up
    Glyph.WIDGETS -> R.drawable.ic_widgets
    Glyph.WIFI -> R.drawable.ic_wifi
    Glyph.ARROW_DOWNWARD -> R.drawable.ic_arrow_downward
    Glyph.ARROW_UPWARD -> R.drawable.ic_arrow_upward
    Glyph.EMOJI_EVENTS -> R.drawable.ic_emoji_events
    Glyph.PAUSE_CIRCLE -> R.drawable.ic_pause_circle
    Glyph.TOUCH_APP -> R.drawable.ic_touch_app
    Glyph.EDIT_NOTE -> R.drawable.ic_edit_note
    Glyph.OPEN_IN_FULL -> R.drawable.ic_open_in_full
    Glyph.CLEAR_ALL -> R.drawable.ic_clear_all
    Glyph.PUSH_PIN -> R.drawable.ic_push_pin
    Glyph.TV -> R.drawable.ic_tv
}

@Composable
internal actual fun painterOf(icon: Int): Painter = painterResource(icon)

@Composable
internal actual fun vectorOf(icon: Int): ImageVector = ImageVector.vectorResource(icon)

/** Each cover's [picture], decoded once; an entry goes with its cover ([NowCover] keeps no equals of its own). */
private val pictures = WeakHashMap<NowCover, Lazy<ImageBitmap?>>()

/**
 * The cover to draw, decoded at its first read and then kept; null when it does not decode. At the largest halving
 * still at least [Messages.COVER_PX] on its longer side ([coverSample]), whatever size its header claims. Read on IO and
 * on main, so the cache takes a lock.
 */
actual val NowCover.picture: ImageBitmap?
    get() {
        // The decode holds the bytes, never the cover, so the weak key can go.
        val jpeg = jpeg
        return synchronized(pictures) {
            pictures.getOrPut(this) {
                lazy {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
                    val sample = coverSample(bounds.outWidth, bounds.outHeight, Messages.COVER_PX) ?: return@lazy null
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
                }
            }
        }.value
    }

actual fun clipText(): String? {
    val context = application()
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return null
    return (0 until clip.itemCount).firstNotNullOfOrNull { clip.getItemAt(it).coerceToText(context)?.toString()?.takeIf(String::isNotBlank) }
}

/** Android's [UiGraph.rememberNoticeAsk]. */
@Composable
fun rememberNoticeAsk(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsAllowed(context)) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
}

/** True when KJB may post notifications: allowed on Android 13 and later, always on 11 and 12. */
fun notificationsAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

@Composable
internal actual fun rememberPhotoPicker(px: Int, onReading: () -> Unit, onPicked: suspend (ImageBitmap?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                // Turned as the camera held it (ImageDecoder reads its orientation), at the largest halving still px across.
                val picture = withContext(Dispatchers.IO) {
                    try {
                        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            coverSample(info.size.width, info.size.height, px)?.let(decoder::setTargetSampleSize)
                        }
                    } catch (_: IOException) {
                        null
                    } catch (_: SecurityException) {
                        null
                    }
                }
                onPicked(picture?.asImageBitmap())
            }
        }
    }
    return { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}

internal actual fun ImageBitmap.jpeg(px: Int, quality: Int): ByteArray {
    val square = asAndroidBitmap()
    val scaled = if (square.width > px) square.scale(px, px) else square
    return ByteArrayOutputStream().also { out -> scaled.compress(Bitmap.CompressFormat.JPEG, quality, out) }.toByteArray()
}

internal actual fun graphemeCut(text: String, max: Int): String {
    if (text.length <= max) return text
    val graphemes = BreakIterator.getCharacterInstance().apply { setText(text) }
    return text.substring(0, graphemes.preceding(max + 1))
}

internal actual fun nameScript(letter: String): NameScript = when (Character.UnicodeScript.of(letter.codePointAt(0))) {
    Character.UnicodeScript.GREEK -> NameScript.GREEK
    Character.UnicodeScript.CYRILLIC -> NameScript.CYRILLIC
    Character.UnicodeScript.ARABIC -> NameScript.ARABIC
    Character.UnicodeScript.HANGUL -> NameScript.HANGUL
    Character.UnicodeScript.HIRAGANA -> NameScript.HIRAGANA
    Character.UnicodeScript.KATAKANA -> NameScript.KATAKANA
    Character.UnicodeScript.HAN -> NameScript.HAN
    else -> NameScript.OTHER
}

@Composable
actual fun rememberTouchExploring(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var exploring by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { exploring = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return exploring
}

internal actual fun Modifier.systemGestureExclusion(): Modifier = excludeSystemGesture()

internal actual fun SemanticsPropertyReceiver.tagsAsResourceIds() {
    testTagsAsResourceId = true
}

@Composable
internal actual fun SheetWindowExit() {
    val view = LocalView.current
    SideEffect { (view.parent as? DialogWindowProvider)?.window?.setWindowAnimations(R.style.SheetWindow) }
}

@Composable
internal actual fun SheetWindowBack(enabled: Boolean, onBack: suspend (Flow<BackProgress>) -> Unit) {
    val window = LocalView.current.findViewTreeNavigationEventDispatcherOwner() ?: return PredictiveBack(enabled, onBack)
    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides window) { PredictiveBack(enabled, onBack) }
}

internal actual fun VelocityTracker.addFinger(change: PointerInputChange, at: Offset) = addPointerInputChange(change)

internal actual val dragsReadTheScreen: Boolean = true

@Composable
actual fun PlainDialogWindow(platformDim: Boolean) {
    val view = LocalView.current
    val dark = LocalDarkTheme.current
    SideEffect {
        (view.parent as? DialogWindowProvider)?.window?.let { window ->
            if (!platformDim) window.setDimAmount(0f)
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
}

internal actual fun confirmDialogProperties(): DialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)

@OptIn(ExperimentalCoilApi::class)
@Composable
internal actual fun ReactionPlay(art: Int, taps: Int?, size: Dp, onError: () -> Unit) {
    val context = LocalContext.current
    // The last of [taps] whose play came to its end, the one before stopped as a newer took its place included.
    var played by remember(art) { mutableIntStateOf(0) }
    val playing = taps == null || taps > played
    // Coil's default asks again only when the art or its size changes, never for a play or the still frame.
    CompositionLocalProvider(LocalAsyncImageModelEqualityDelegate provides AsyncImageModelEqualityDelegate.AllProperties) {
        AsyncImage(
            remember(art, context, taps, playing) {
                when {
                    taps == null -> reactionArtRequest(context, art)
                    // Until each is drawn the one before stays: the still frame into the play, which starts on it, and back.
                    // A cut, not the loader's fade, which would blend the still frame into the play's first ones.
                    playing -> reactionArtRequest(context, art).newBuilder().repeatCount(0).onAnimationEnd { played = maxOf(played, taps) }.useExistingImageAsPlaceholder(true).crossfade(false).build()
                    // Not animated, the app's loader draws a WebP's first frame.
                    else -> ImageRequest.Builder(context).data(art).useExistingImageAsPlaceholder(true).build()
                }
            },
            contentDescription = null,
            modifier = Modifier.size(size),
            onError = { onError() },
        )
    }
}

@Composable
internal actual fun reactionStill(art: Int): Painter? = painterResource(art)

/**
 * A Camp reaction's animated [art] (4.4, rx2): the one request the app's image loader plays an animated image for. Never
 * from memory: an animation is never kept there, and a still copy of the same art kept by another request would show.
 */
fun reactionArtRequest(context: Context, art: Int): ImageRequest =
    ImageRequest.Builder(context).data(art).decoderFactory(AnimatedImageDecoder.Factory()).memoryCachePolicy(CachePolicy.DISABLED).build()

/**
 * Each of [Messages.CAMP_REACTIONS] as Google's Noto Animated Emoji (CC BY 4.0, credited in NOTICE): its animated WebP
 * from googlefonts.github.io/noto-emoji-animation, cut to 128 px (sharp at 32 dp on the densest screens) and 15 frames a
 * second, so all together stay under 2.2 MB. Noto animates no pig face: it is Noto Emoji's still image (Apache 2.0, a
 * 128 px PNG), which [ReactionEmoji] bounces.
 */
actual val REACTION_ART: List<Int> = listOf(
    R.raw.reaction_love, R.raw.reaction_fire, R.raw.reaction_laugh, R.raw.reaction_wow, R.raw.reaction_clap, R.raw.reaction_rock,
    R.drawable.reaction_pig_face, R.raw.reaction_pig, R.raw.reaction_angry, R.raw.reaction_guitar, R.raw.reaction_dance, R.raw.reaction_cry, R.raw.reaction_tear, R.raw.reaction_drum,
    R.raw.reaction_mindblown, R.raw.reaction_hearthands, R.raw.reaction_sleepy, R.raw.reaction_cool,
)

@Composable
internal actual fun ReportDrawn() = androidx.activity.compose.ReportDrawn()
