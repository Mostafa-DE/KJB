@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.library.search.MatchKind
import app.lyrify.library.search.fold
import app.lyrify.library.search.match
import app.lyrify.settings.SettingsSection
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.connect_sheet
import app.lyrify.sharedui.crashes_sentence
import app.lyrify.sharedui.health_sentence
import app.lyrify.sharedui.import_row
import app.lyrify.sharedui.import_row_detail
import app.lyrify.sharedui.lib_hidden_sentence
import app.lyrify.sharedui.never_sentence
import app.lyrify.sharedui.set_adventure
import app.lyrify.sharedui.set_adventure_detail
import app.lyrify.sharedui.set_ai
import app.lyrify.sharedui.set_ai_download
import app.lyrify.sharedui.set_albums_gapless
import app.lyrify.sharedui.set_albums_gapless_detail
import app.lyrify.sharedui.set_artists
import app.lyrify.sharedui.set_artists_sentence
import app.lyrify.sharedui.set_auto_backup
import app.lyrify.sharedui.set_auto_backup_detail
import app.lyrify.sharedui.set_autoplay_detail
import app.lyrify.sharedui.set_autostart
import app.lyrify.sharedui.set_backup_now
import app.lyrify.sharedui.set_bar
import app.lyrify.sharedui.set_bar_hide
import app.lyrify.sharedui.set_bar_hide_detail
import app.lyrify.sharedui.set_bar_icons_sheet
import app.lyrify.sharedui.set_boost
import app.lyrify.sharedui.set_boost_sheet
import app.lyrify.sharedui.set_clips
import app.lyrify.sharedui.set_clips_detail
import app.lyrify.sharedui.set_crashes
import app.lyrify.sharedui.set_crossfade
import app.lyrify.sharedui.set_crossfade_sheet
import app.lyrify.sharedui.set_dl_audio_folder
import app.lyrify.sharedui.set_dl_audio_folder_sheet
import app.lyrify.sharedui.set_dl_clipboard
import app.lyrify.sharedui.set_dl_clipboard_detail
import app.lyrify.sharedui.set_dl_copies
import app.lyrify.sharedui.set_dl_copies_detail
import app.lyrify.sharedui.set_dl_language
import app.lyrify.sharedui.set_dl_language_detail
import app.lyrify.sharedui.set_dl_quality
import app.lyrify.sharedui.set_dl_quality_sheet
import app.lyrify.sharedui.set_dl_update
import app.lyrify.sharedui.set_dl_video_folder
import app.lyrify.sharedui.set_dl_video_folder_sheet
import app.lyrify.sharedui.set_filenames
import app.lyrify.sharedui.set_filenames_detail
import app.lyrify.sharedui.set_gapless
import app.lyrify.sharedui.set_gapless_detail
import app.lyrify.sharedui.set_headset
import app.lyrify.sharedui.set_headset_detail
import app.lyrify.sharedui.set_health
import app.lyrify.sharedui.set_hidden
import app.lyrify.sharedui.set_huddle_always_keep
import app.lyrify.sharedui.set_huddle_ask
import app.lyrify.sharedui.set_huddle_ask_download
import app.lyrify.sharedui.set_huddle_ask_sheet
import app.lyrify.sharedui.set_huddle_listen_first
import app.lyrify.sharedui.set_huddle_open_camps
import app.lyrify.sharedui.set_huddle_received
import app.lyrify.sharedui.set_huddle_received_sheet
import app.lyrify.sharedui.set_huddle_wifi
import app.lyrify.sharedui.set_levelling
import app.lyrify.sharedui.set_levelling_sheet
import app.lyrify.sharedui.set_licences
import app.lyrify.sharedui.set_lock
import app.lyrify.sharedui.set_nbtn
import app.lyrify.sharedui.set_nbtn_sheet
import app.lyrify.sharedui.set_never
import app.lyrify.sharedui.set_notifications_detail
import app.lyrify.sharedui.set_offload
import app.lyrify.sharedui.set_offload_detail
import app.lyrify.sharedui.set_playpct
import app.lyrify.sharedui.set_playpct_sheet
import app.lyrify.sharedui.set_pure_black
import app.lyrify.sharedui.set_pure_black_detail
import app.lyrify.sharedui.set_reasons
import app.lyrify.sharedui.set_reasons_detail
import app.lyrify.sharedui.set_remember
import app.lyrify.sharedui.set_remember_sheet
import app.lyrify.sharedui.set_restore
import app.lyrify.sharedui.set_search_none
import app.lyrify.sharedui.set_similar
import app.lyrify.sharedui.set_similar_detail
import app.lyrify.sharedui.set_skip
import app.lyrify.sharedui.set_skips
import app.lyrify.sharedui.set_skips_sheet
import app.lyrify.sharedui.set_smart_shuffle
import app.lyrify.sharedui.set_smart_shuffle_detail
import app.lyrify.sharedui.set_sound_pause
import app.lyrify.sharedui.set_tabs
import app.lyrify.sharedui.set_tabs_sheet
import app.lyrify.sharedui.set_theme
import app.lyrify.sharedui.set_theme_sheet
import app.lyrify.sharedui.set_updates_now
import app.lyrify.sharedui.set_weekly
import app.lyrify.sharedui.set_weekly_day
import app.lyrify.sharedui.set_weekly_detail
import app.lyrify.sharedui.set_weekly_notify
import app.lyrify.sharedui.set_weekly_notify_detail
import app.lyrify.sharedui.set_widget
import app.lyrify.sharedui.settings_advanced
import app.lyrify.sharedui.settings_battery
import app.lyrify.sharedui.settings_files
import app.lyrify.sharedui.setup_battery_title
import app.lyrify.sharedui.setup_files_title
import app.lyrify.sharedui.setup_notifications_title
import app.lyrify.sharedui.suggest_autoplay
import app.lyrify.sharedui.tour_show
import app.lyrify.sharedui.tour_show_line
import app.lyrify.sharedui.whats_new_show
import app.lyrify.sharedui.widget_cover
import app.lyrify.sharedui.widget_cover_detail
import app.lyrify.sharedui.widget_transparency
import app.lyrify.sharedui.widget_transparency_detail
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// Settings' search box (user feedback 2026-11-25, item 90): a setting found by the words of its title or its line, and a
// tap goes to it, its section opened and the row lit up for a moment. Search reads the rows' own definitions
// ([SettingItem]), the ones Settings draws its rows from, so a row added there is found where settingShown (SettingsScreen.kt) shows it.

/** The row's icon, title and the line search reads besides the title. */
@HiddenFromObjC
val SettingItem.icon: Int
    get() = when (this) {
        SettingItem.REMEMBER -> glyph(Glyph.RESUME)
        SettingItem.HEADSET -> glyph(Glyph.HEADPHONES)
        SettingItem.AUTOSTART -> glyph(Glyph.BLUETOOTH)
        SettingItem.CLIPS -> glyph(Glyph.TIMER_OFF)
        SettingItem.PLAY_SHARE -> glyph(Glyph.BAR_CHART)
        SettingItem.SKIPS -> glyph(Glyph.FORWARD_10)
        SettingItem.LEVELLING -> glyph(Glyph.VOLUME_UP)
        SettingItem.CROSSFADE -> glyph(Glyph.SWAP_HORIZ)
        SettingItem.AUTOPLAY -> glyph(Glyph.EXPLORE)
        SettingItem.SMART_SHUFFLE -> glyph(Glyph.SHUFFLE)
        SettingItem.ADVENTURE -> glyph(Glyph.TUNE)
        SettingItem.REASONS -> glyph(Glyph.EXPLORE)
        SettingItem.WEEKLY_MIX -> glyph(Glyph.CALENDAR_MONTH)
        SettingItem.WEEKLY_DAY -> glyph(Glyph.SCHEDULE)
        SettingItem.WEEKLY_NOTIFY -> glyph(Glyph.NOTIFICATIONS)
        SettingItem.SOUND_PAUSE -> glyph(Glyph.GRAPHIC_EQ)
        SettingItem.NEVER -> glyph(Glyph.BLOCK)
        SettingItem.HEALTH -> glyph(Glyph.BAR_CHART)
        SettingItem.TABS -> glyph(Glyph.TAB)
        SettingItem.SKIP_FOLDERS -> glyph(Glyph.FOLDER_OFF)
        SettingItem.HIDDEN -> glyph(Glyph.VISIBILITY_OFF)
        SettingItem.SPLIT_ARTISTS -> glyph(Glyph.PERSON)
        SettingItem.FILE_NAMES -> glyph(Glyph.DESCRIPTION)
        SettingItem.SIMILAR -> glyph(Glyph.TRAVEL_EXPLORE)
        SettingItem.THEME -> glyph(Glyph.DARK_MODE)
        SettingItem.PURE_BLACK -> glyph(Glyph.CONTRAST)
        SettingItem.BAR -> glyph(Glyph.SMARTPHONE)
        SettingItem.WIDGET -> glyph(Glyph.WIDGETS)
        SettingItem.NOTIFICATIONS -> glyph(Glyph.NOTIFICATIONS)
        SettingItem.FILES -> glyph(Glyph.FOLDER_OPEN)
        SettingItem.BATTERY -> glyph(Glyph.BATTERY_FULL)
        SettingItem.LOCK -> glyph(Glyph.LOCK)
        SettingItem.AI -> glyph(Glyph.AUTO_AWESOME)
        SettingItem.AI_DOWNLOAD -> glyph(Glyph.DOWNLOAD)
        SettingItem.DL_QUALITY -> glyph(Glyph.MUSIC_NOTE)
        SettingItem.DL_LANGUAGE -> glyph(Glyph.LYRICS)
        SettingItem.DL_AUDIO_FOLDER -> glyph(Glyph.FOLDER_OPEN)
        SettingItem.DL_VIDEO_FOLDER -> glyph(Glyph.MOVIE)
        SettingItem.DL_COPIES -> glyph(Glyph.CONTENT_COPY)
        SettingItem.DL_CLIPBOARD -> glyph(Glyph.CONTENT_PASTE)
        SettingItem.DL_UPDATE -> glyph(Glyph.SYSTEM_UPDATE)
        SettingItem.HUDDLE_WIFI -> glyph(Glyph.WIFI)
        SettingItem.HUDDLE_RECEIVED -> glyph(Glyph.DOWNLOAD)
        SettingItem.HUDDLE_OPEN_CAMPS -> glyph(Glyph.LOCAL_FIRE_DEPARTMENT)
        SettingItem.HUDDLE_ASK -> glyph(Glyph.SEND)
        SettingItem.BACKUP_NOW -> glyph(Glyph.BACKUP)
        SettingItem.RESTORE -> glyph(Glyph.SETTINGS_BACKUP_RESTORE)
        SettingItem.IMPORT -> glyph(Glyph.DOWNLOAD)
        SettingItem.AUTO_BACKUP -> glyph(Glyph.SCHEDULE)
        SettingItem.TOUR -> glyph(Glyph.EXPLORE)
        SettingItem.WHATS_NEW -> glyph(Glyph.AUTO_AWESOME)
        SettingItem.UPDATES -> glyph(Glyph.REFRESH)
        SettingItem.CRASHES -> glyph(Glyph.ERROR)
        SettingItem.LICENCES -> glyph(Glyph.DESCRIPTION)
        SettingItem.GAPLESS -> glyph(Glyph.GRAPHIC_EQ)
        SettingItem.OFFLOAD -> glyph(Glyph.BATTERY_FULL)
        SettingItem.NOTIFICATION_BUTTONS -> glyph(Glyph.NOTIFICATIONS)
        SettingItem.BOOST -> glyph(Glyph.VOLUME_UP)
        SettingItem.ALBUMS_GAPLESS -> glyph(Glyph.ALBUM)
        SettingItem.BAR_HIDE -> glyph(Glyph.KEYBOARD_ARROW_DOWN)
        SettingItem.WIDGET_TRANSPARENCY -> glyph(Glyph.WIDGETS)
        SettingItem.WIDGET_COVER -> glyph(Glyph.PHOTO_LIBRARY)
    }

@HiddenFromObjC
val SettingItem.title: StringResource
    get() = when (this) {
        SettingItem.REMEMBER -> Res.string.set_remember
        SettingItem.HEADSET -> Res.string.set_headset
        SettingItem.AUTOSTART -> Res.string.set_autostart
        SettingItem.CLIPS -> Res.string.set_clips
        SettingItem.PLAY_SHARE -> Res.string.set_playpct
        SettingItem.SKIPS -> Res.string.set_skips
        SettingItem.LEVELLING -> Res.string.set_levelling
        SettingItem.CROSSFADE -> Res.string.set_crossfade
        SettingItem.AUTOPLAY -> Res.string.suggest_autoplay
        SettingItem.SMART_SHUFFLE -> Res.string.set_smart_shuffle
        SettingItem.ADVENTURE -> Res.string.set_adventure
        SettingItem.REASONS -> Res.string.set_reasons
        SettingItem.WEEKLY_MIX -> Res.string.set_weekly
        SettingItem.WEEKLY_DAY -> Res.string.set_weekly_day
        SettingItem.WEEKLY_NOTIFY -> Res.string.set_weekly_notify
        SettingItem.SOUND_PAUSE -> Res.string.set_sound_pause
        SettingItem.NEVER -> Res.string.set_never
        SettingItem.HEALTH -> Res.string.set_health
        SettingItem.TABS -> Res.string.set_tabs
        SettingItem.SKIP_FOLDERS -> Res.string.set_skip
        SettingItem.HIDDEN -> Res.string.set_hidden
        SettingItem.SPLIT_ARTISTS -> Res.string.set_artists
        SettingItem.FILE_NAMES -> Res.string.set_filenames
        SettingItem.SIMILAR -> Res.string.set_similar
        SettingItem.THEME -> Res.string.set_theme
        SettingItem.PURE_BLACK -> Res.string.set_pure_black
        SettingItem.BAR -> Res.string.set_bar
        SettingItem.WIDGET -> Res.string.set_widget
        SettingItem.NOTIFICATIONS -> Res.string.setup_notifications_title
        SettingItem.FILES -> Res.string.setup_files_title
        SettingItem.BATTERY -> Res.string.setup_battery_title
        SettingItem.LOCK -> Res.string.set_lock
        SettingItem.AI -> Res.string.set_ai
        SettingItem.AI_DOWNLOAD -> Res.string.set_ai_download
        SettingItem.DL_QUALITY -> Res.string.set_dl_quality
        SettingItem.DL_LANGUAGE -> Res.string.set_dl_language
        SettingItem.DL_AUDIO_FOLDER -> Res.string.set_dl_audio_folder
        SettingItem.DL_VIDEO_FOLDER -> Res.string.set_dl_video_folder
        SettingItem.DL_COPIES -> Res.string.set_dl_copies
        SettingItem.DL_CLIPBOARD -> Res.string.set_dl_clipboard
        SettingItem.DL_UPDATE -> Res.string.set_dl_update
        SettingItem.HUDDLE_WIFI -> Res.string.set_huddle_wifi
        SettingItem.HUDDLE_RECEIVED -> Res.string.set_huddle_received
        SettingItem.HUDDLE_OPEN_CAMPS -> Res.string.set_huddle_open_camps
        SettingItem.HUDDLE_ASK -> Res.string.set_huddle_ask
        SettingItem.BACKUP_NOW -> Res.string.set_backup_now
        SettingItem.RESTORE -> Res.string.set_restore
        SettingItem.IMPORT -> Res.string.import_row
        SettingItem.AUTO_BACKUP -> Res.string.set_auto_backup
        SettingItem.TOUR -> Res.string.tour_show
        SettingItem.WHATS_NEW -> Res.string.whats_new_show
        SettingItem.UPDATES -> Res.string.set_updates_now
        SettingItem.CRASHES -> Res.string.set_crashes
        SettingItem.LICENCES -> Res.string.set_licences
        SettingItem.GAPLESS -> Res.string.set_gapless
        SettingItem.OFFLOAD -> Res.string.set_offload
        SettingItem.NOTIFICATION_BUTTONS -> Res.string.set_nbtn
        SettingItem.BOOST -> Res.string.set_boost
        SettingItem.ALBUMS_GAPLESS -> Res.string.set_albums_gapless
        SettingItem.BAR_HIDE -> Res.string.set_bar_hide
        SettingItem.WIDGET_TRANSPARENCY -> Res.string.widget_transparency
        SettingItem.WIDGET_COVER -> Res.string.widget_cover
    }

@HiddenFromObjC
val SettingItem.words: StringResource?
    get() = when (this) {
        SettingItem.REMEMBER -> Res.string.set_remember_sheet
        SettingItem.HEADSET -> Res.string.set_headset_detail
        SettingItem.AUTOSTART -> Res.string.connect_sheet
        SettingItem.CLIPS -> Res.string.set_clips_detail
        SettingItem.PLAY_SHARE -> Res.string.set_playpct_sheet
        SettingItem.SKIPS -> Res.string.set_skips_sheet
        SettingItem.LEVELLING -> Res.string.set_levelling_sheet
        SettingItem.CROSSFADE -> Res.string.set_crossfade_sheet
        SettingItem.AUTOPLAY -> Res.string.set_autoplay_detail
        SettingItem.SMART_SHUFFLE -> Res.string.set_smart_shuffle_detail
        SettingItem.ADVENTURE -> Res.string.set_adventure_detail
        SettingItem.REASONS -> Res.string.set_reasons_detail
        SettingItem.WEEKLY_MIX -> Res.string.set_weekly_detail
        SettingItem.WEEKLY_NOTIFY -> Res.string.set_weekly_notify_detail
        SettingItem.NEVER -> Res.string.never_sentence
        SettingItem.HEALTH -> Res.string.health_sentence
        SettingItem.TABS -> Res.string.set_tabs_sheet
        SettingItem.HIDDEN -> Res.string.lib_hidden_sentence
        SettingItem.SPLIT_ARTISTS -> Res.string.set_artists_sentence
        SettingItem.FILE_NAMES -> Res.string.set_filenames_detail
        SettingItem.SIMILAR -> Res.string.set_similar_detail
        SettingItem.THEME -> Res.string.set_theme_sheet
        SettingItem.PURE_BLACK -> Res.string.set_pure_black_detail
        SettingItem.BAR -> Res.string.set_bar_icons_sheet
        SettingItem.WIDGET -> Res.string.widget_transparency_detail
        SettingItem.NOTIFICATIONS -> Res.string.set_notifications_detail
        SettingItem.FILES -> Res.string.settings_files
        SettingItem.BATTERY -> Res.string.settings_battery
        SettingItem.DL_QUALITY -> Res.string.set_dl_quality_sheet
        SettingItem.DL_LANGUAGE -> Res.string.set_dl_language_detail
        SettingItem.DL_AUDIO_FOLDER -> Res.string.set_dl_audio_folder_sheet
        SettingItem.DL_VIDEO_FOLDER -> Res.string.set_dl_video_folder_sheet
        SettingItem.DL_COPIES -> Res.string.set_dl_copies_detail
        SettingItem.DL_CLIPBOARD -> Res.string.set_dl_clipboard_detail
        SettingItem.HUDDLE_RECEIVED -> Res.string.set_huddle_received_sheet
        SettingItem.HUDDLE_ASK -> Res.string.set_huddle_ask_sheet
        SettingItem.IMPORT -> Res.string.import_row_detail
        SettingItem.AUTO_BACKUP -> Res.string.set_auto_backup_detail
        SettingItem.TOUR -> Res.string.tour_show_line
        SettingItem.CRASHES -> Res.string.crashes_sentence
        SettingItem.GAPLESS -> Res.string.set_gapless_detail
        SettingItem.OFFLOAD -> Res.string.set_offload_detail
        SettingItem.NOTIFICATION_BUTTONS -> Res.string.set_nbtn_sheet
        SettingItem.BOOST -> Res.string.set_boost_sheet
        SettingItem.ALBUMS_GAPLESS -> Res.string.set_albums_gapless_detail
        SettingItem.BAR_HIDE -> Res.string.set_bar_hide_detail
        SettingItem.WIDGET_TRANSPARENCY -> Res.string.widget_transparency_detail
        SettingItem.WIDGET_COVER -> Res.string.widget_cover_detail
        else -> null
    }

/** A row as search reads it: its [title] and [line] as shown, its choices after the line, and the name of its [section]. */
@HiddenFromObjC
data class SettingText(val item: SettingItem, val title: String, val line: String?, val section: String)

/**
 * The rows of [rows] that [query] finds, as Search compares words ([fold]): those whose title starts a word with it
 * first, then those whose title holds it, then their line the same two ways, then those of a section whose name starts
 * a word with it ("ack" is in no section's name, though Playback holds it); each group in Settings' order. Nothing for
 * nothing typed.
 */
@HiddenFromObjC
fun findSettings(query: String, rows: List<SettingText>): List<SettingItem> {
    val folded = fold(query)
    if (folded.isEmpty()) return emptyList()
    fun rank(text: String?, start: Int): Int? = text?.let { match(it, folded) }?.let { if (it.kind == MatchKind.WORD_START) start else start + 1 }
    return rows.mapNotNull { row -> (rank(row.title, 0) ?: rank(row.line, 2) ?: rank(row.section, 4)?.takeIf { it == 4 })?.let { row to it } }
        .sortedWith(compareBy({ it.second }, { it.first.item.ordinal }))
        .map { it.first.item }
}

/**
 * What Settings' search box finds for [words] among the [shown] rows, in place of the sections while words are typed:
 * each with its icon, title and section, a tap going to it ([onGo]); a line when none matches.
 */
@Composable
fun SettingsResults(words: String, shown: List<SettingItem>, padding: PaddingValues, onGo: (SettingItem) -> Unit) {
    val results = findSettings(
        words,
        shown.map { item ->
            val lines = listOfNotNull(item.words) + if (item == SettingItem.HUDDLE_RECEIVED) listOf(Res.string.set_huddle_listen_first, Res.string.set_huddle_always_keep, Res.string.set_huddle_ask_download) else emptyList()
            SettingText(item, stringResource(item.title), lines.map { stringResource(it) }.joinToString("\n").ifEmpty { null }, stringResource(item.section?.title ?: Res.string.settings_advanced))
        },
    )
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp)) {
        if (results.isEmpty()) {
            item(key = "none", contentType = "empty") { EmptyState(EmptyArt.Icon(glyph(Glyph.SEARCH_OFF)), stringResource(Res.string.set_search_none)) }
        } else {
            item(key = "found", contentType = "found") {
                GroupedRows {
                    results.forEachIndexed { at, item ->
                        val (tile, onTile) = neutralTile()
                        GroupedRow(
                            item.icon,
                            stringResource(item.title),
                            tile = tile,
                            onTile = onTile,
                            first = at == 0,
                            supporting = { Text(stringResource(item.section?.title ?: Res.string.settings_advanced), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            onClick = { onGo(item) },
                            trailing = { Icon(painterOf(glyph(Glyph.CHEVRON_RIGHT)), contentDescription = null, modifier = Modifier.size(20.dp)) },
                        )
                    }
                }
            }
        }
    }
}

/** The row Settings' search went to, lit up until it is [done]. */
@HiddenFromObjC
@Immutable
data class FoundSetting(val item: SettingItem, val done: () -> Unit)

@HiddenFromObjC
val LocalFoundSetting = compositionLocalOf<FoundSetting?> { null }

/**
 * [item]'s row brought into view and lit up for a moment once its section has opened round it, when it is the one
 * Settings' search went to ([LocalFoundSetting]); nothing otherwise.
 */
@Composable
fun Modifier.foundMark(item: SettingItem): Modifier {
    val found = LocalFoundSetting.current?.takeIf { it.item == item } ?: return this
    val requester = remember { BringIntoViewRequester() }
    val glow = remember(found) { Animatable(0f) }
    val tint = LocalBrandColors.current.highlightContainer
    val reduced = LocalReducedMotion.current
    LaunchedEffect(found) {
        delay(Motion.OPEN_MS.toLong())
        requester.bringIntoView()
        glow.animateTo(1f, motion(tween(Motion.SHORT_MS), reduced))
        delay(FOUND_HOLD_MS)
        glow.animateTo(0f, motion(tween(FOUND_FADE_MS), reduced))
        found.done()
    }
    return bringIntoViewRequester(requester).drawBehind { drawRect(tint.copy(alpha = glow.value)) }
}

/** How long a found row stays lit, and how long it fades. */
private const val FOUND_HOLD_MS = 900L
private const val FOUND_FADE_MS = 600
