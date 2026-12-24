package app.lyrify.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.library.search.MatchKind
import app.lyrify.library.search.fold
import app.lyrify.library.search.match
import app.lyrify.settings.SettingsSection
import kotlinx.coroutines.delay

// Settings' search box (user feedback 2026-11-25, item 90): a setting found by the words of its title or its line, and a
// tap goes to it, its section opened and the row lit up for a moment. Search reads the rows' own definitions
// ([SettingItem]), the ones Settings draws its rows from, so a row added to Settings is found with nothing else to keep.

/** The row's icon, title and the line search reads besides the title. */
val SettingItem.icon: Int
    get() = when (this) {
        SettingItem.REMEMBER -> R.drawable.ic_resume
        SettingItem.HEADSET -> R.drawable.ic_headphones
        SettingItem.AUTOSTART -> R.drawable.ic_bluetooth
        SettingItem.CLIPS -> R.drawable.ic_timer_off
        SettingItem.PLAY_SHARE -> R.drawable.ic_bar_chart
        SettingItem.SKIPS -> R.drawable.ic_forward_10
        SettingItem.LEVELLING -> R.drawable.ic_volume_up
        SettingItem.CROSSFADE -> R.drawable.ic_swap_horiz
        SettingItem.AUTOPLAY -> R.drawable.ic_explore
        SettingItem.SMART_SHUFFLE -> R.drawable.ic_shuffle
        SettingItem.ADVENTURE -> R.drawable.ic_tune
        SettingItem.REASONS -> R.drawable.ic_explore
        SettingItem.WEEKLY_MIX -> R.drawable.ic_calendar_month
        SettingItem.WEEKLY_DAY -> R.drawable.ic_schedule
        SettingItem.WEEKLY_NOTIFY -> R.drawable.ic_notifications
        SettingItem.SOUND_PAUSE -> R.drawable.ic_graphic_eq
        SettingItem.NEVER -> R.drawable.ic_block
        SettingItem.HEALTH -> R.drawable.ic_bar_chart
        SettingItem.TABS -> R.drawable.ic_tab
        SettingItem.SKIP_FOLDERS -> R.drawable.ic_folder_off
        SettingItem.HIDDEN -> R.drawable.ic_visibility_off
        SettingItem.SPLIT_ARTISTS -> R.drawable.ic_person
        SettingItem.FILE_NAMES -> R.drawable.ic_description
        SettingItem.SIMILAR -> R.drawable.ic_travel_explore
        SettingItem.THEME -> R.drawable.ic_dark_mode
        SettingItem.PURE_BLACK -> R.drawable.ic_contrast
        SettingItem.BAR -> R.drawable.ic_smartphone
        SettingItem.WIDGET -> R.drawable.ic_widgets
        SettingItem.NOTIFICATIONS -> R.drawable.ic_notifications
        SettingItem.FILES -> R.drawable.ic_folder_open
        SettingItem.BATTERY -> R.drawable.ic_battery_full
        SettingItem.LOCK -> R.drawable.ic_lock
        SettingItem.AI -> R.drawable.ic_auto_awesome
        SettingItem.AI_DOWNLOAD -> R.drawable.ic_download
        SettingItem.DL_QUALITY -> R.drawable.ic_music_note
        SettingItem.DL_LANGUAGE -> R.drawable.ic_lyrics
        SettingItem.DL_AUDIO_FOLDER -> R.drawable.ic_folder_open
        SettingItem.DL_VIDEO_FOLDER -> R.drawable.ic_movie
        SettingItem.DL_COPIES -> R.drawable.ic_content_copy
        SettingItem.DL_CLIPBOARD -> R.drawable.ic_content_paste
        SettingItem.DL_UPDATE -> R.drawable.ic_system_update
        SettingItem.HUDDLE_WIFI -> R.drawable.ic_wifi
        SettingItem.HUDDLE_DOWNLOAD -> R.drawable.ic_download
        SettingItem.HUDDLE_OPEN_CAMPS -> R.drawable.ic_local_fire_department
        SettingItem.HUDDLE_ASK -> R.drawable.ic_send
        SettingItem.BACKUP_NOW -> R.drawable.ic_backup
        SettingItem.RESTORE -> R.drawable.ic_settings_backup_restore
        SettingItem.IMPORT -> R.drawable.ic_download
        SettingItem.AUTO_BACKUP -> R.drawable.ic_schedule
        SettingItem.TOUR -> R.drawable.ic_explore
        SettingItem.WHATS_NEW -> R.drawable.ic_auto_awesome
        SettingItem.UPDATES -> R.drawable.ic_refresh
        SettingItem.CRASHES -> R.drawable.ic_error
        SettingItem.LICENCES -> R.drawable.ic_description
        SettingItem.GAPLESS -> R.drawable.ic_graphic_eq
        SettingItem.OFFLOAD -> R.drawable.ic_battery_full
        SettingItem.NOTIFICATION_BUTTONS -> R.drawable.ic_notifications
        SettingItem.BOOST -> R.drawable.ic_volume_up
        SettingItem.ALBUMS_GAPLESS -> R.drawable.ic_album
        SettingItem.BAR_HIDE -> R.drawable.ic_keyboard_arrow_down
        SettingItem.WIDGET_TRANSPARENCY -> R.drawable.ic_widgets
        SettingItem.WIDGET_COVER -> R.drawable.ic_photo_library
    }

val SettingItem.title: Int
    get() = when (this) {
        SettingItem.REMEMBER -> R.string.set_remember
        SettingItem.HEADSET -> R.string.set_headset
        SettingItem.AUTOSTART -> R.string.set_autostart
        SettingItem.CLIPS -> R.string.set_clips
        SettingItem.PLAY_SHARE -> R.string.set_playpct
        SettingItem.SKIPS -> R.string.set_skips
        SettingItem.LEVELLING -> R.string.set_levelling
        SettingItem.CROSSFADE -> R.string.set_crossfade
        SettingItem.AUTOPLAY -> R.string.suggest_autoplay
        SettingItem.SMART_SHUFFLE -> R.string.set_smart_shuffle
        SettingItem.ADVENTURE -> R.string.set_adventure
        SettingItem.REASONS -> R.string.set_reasons
        SettingItem.WEEKLY_MIX -> R.string.set_weekly
        SettingItem.WEEKLY_DAY -> R.string.set_weekly_day
        SettingItem.WEEKLY_NOTIFY -> R.string.set_weekly_notify
        SettingItem.SOUND_PAUSE -> R.string.set_sound_pause
        SettingItem.NEVER -> R.string.set_never
        SettingItem.HEALTH -> R.string.set_health
        SettingItem.TABS -> R.string.set_tabs
        SettingItem.SKIP_FOLDERS -> R.string.set_skip
        SettingItem.HIDDEN -> R.string.set_hidden
        SettingItem.SPLIT_ARTISTS -> R.string.set_artists
        SettingItem.FILE_NAMES -> R.string.set_filenames
        SettingItem.SIMILAR -> R.string.set_similar
        SettingItem.THEME -> R.string.set_theme
        SettingItem.PURE_BLACK -> R.string.set_pure_black
        SettingItem.BAR -> R.string.set_bar
        SettingItem.WIDGET -> R.string.set_widget
        SettingItem.NOTIFICATIONS -> R.string.setup_notifications_title
        SettingItem.FILES -> R.string.setup_files_title
        SettingItem.BATTERY -> R.string.setup_battery_title
        SettingItem.LOCK -> R.string.set_lock
        SettingItem.AI -> R.string.set_ai
        SettingItem.AI_DOWNLOAD -> R.string.set_ai_download
        SettingItem.DL_QUALITY -> R.string.set_dl_quality
        SettingItem.DL_LANGUAGE -> R.string.set_dl_language
        SettingItem.DL_AUDIO_FOLDER -> R.string.set_dl_audio_folder
        SettingItem.DL_VIDEO_FOLDER -> R.string.set_dl_video_folder
        SettingItem.DL_COPIES -> R.string.set_dl_copies
        SettingItem.DL_CLIPBOARD -> R.string.set_dl_clipboard
        SettingItem.DL_UPDATE -> R.string.set_dl_update
        SettingItem.HUDDLE_WIFI -> R.string.set_huddle_wifi
        SettingItem.HUDDLE_DOWNLOAD -> R.string.set_huddle_download
        SettingItem.HUDDLE_OPEN_CAMPS -> R.string.set_huddle_open_camps
        SettingItem.HUDDLE_ASK -> R.string.set_huddle_ask
        SettingItem.BACKUP_NOW -> R.string.set_backup_now
        SettingItem.RESTORE -> R.string.set_restore
        SettingItem.IMPORT -> R.string.import_row
        SettingItem.AUTO_BACKUP -> R.string.set_auto_backup
        SettingItem.TOUR -> R.string.tour_show
        SettingItem.WHATS_NEW -> R.string.whats_new_show
        SettingItem.UPDATES -> R.string.set_updates_now
        SettingItem.CRASHES -> R.string.set_crashes
        SettingItem.LICENCES -> R.string.set_licences
        SettingItem.GAPLESS -> R.string.set_gapless
        SettingItem.OFFLOAD -> R.string.set_offload
        SettingItem.NOTIFICATION_BUTTONS -> R.string.set_nbtn
        SettingItem.BOOST -> R.string.set_boost
        SettingItem.ALBUMS_GAPLESS -> R.string.set_albums_gapless
        SettingItem.BAR_HIDE -> R.string.set_bar_hide
        SettingItem.WIDGET_TRANSPARENCY -> R.string.widget_transparency
        SettingItem.WIDGET_COVER -> R.string.widget_cover
    }

val SettingItem.words: Int?
    get() = when (this) {
        SettingItem.REMEMBER -> R.string.set_remember_sheet
        SettingItem.HEADSET -> R.string.set_headset_detail
        SettingItem.AUTOSTART -> R.string.connect_sheet
        SettingItem.CLIPS -> R.string.set_clips_detail
        SettingItem.PLAY_SHARE -> R.string.set_playpct_sheet
        SettingItem.SKIPS -> R.string.set_skips_sheet
        SettingItem.LEVELLING -> R.string.set_levelling_sheet
        SettingItem.CROSSFADE -> R.string.set_crossfade_sheet
        SettingItem.AUTOPLAY -> R.string.set_autoplay_detail
        SettingItem.SMART_SHUFFLE -> R.string.set_smart_shuffle_detail
        SettingItem.ADVENTURE -> R.string.set_adventure_detail
        SettingItem.REASONS -> R.string.set_reasons_detail
        SettingItem.WEEKLY_MIX -> R.string.set_weekly_detail
        SettingItem.WEEKLY_NOTIFY -> R.string.set_weekly_notify_detail
        SettingItem.NEVER -> R.string.never_sentence
        SettingItem.HEALTH -> R.string.health_sentence
        SettingItem.TABS -> R.string.set_tabs_sheet
        SettingItem.HIDDEN -> R.string.lib_hidden_sentence
        SettingItem.SPLIT_ARTISTS -> R.string.set_artists_sentence
        SettingItem.FILE_NAMES -> R.string.set_filenames_detail
        SettingItem.SIMILAR -> R.string.set_similar_detail
        SettingItem.THEME -> R.string.set_theme_sheet
        SettingItem.PURE_BLACK -> R.string.set_pure_black_detail
        SettingItem.BAR -> R.string.set_bar_icons_sheet
        SettingItem.WIDGET -> R.string.widget_transparency_detail
        SettingItem.NOTIFICATIONS -> R.string.set_notifications_detail
        SettingItem.FILES -> R.string.settings_files
        SettingItem.BATTERY -> R.string.settings_battery
        SettingItem.DL_QUALITY -> R.string.set_dl_quality_sheet
        SettingItem.DL_LANGUAGE -> R.string.set_dl_language_detail
        SettingItem.DL_AUDIO_FOLDER -> R.string.set_dl_audio_folder_sheet
        SettingItem.DL_VIDEO_FOLDER -> R.string.set_dl_video_folder_sheet
        SettingItem.DL_COPIES -> R.string.set_dl_copies_detail
        SettingItem.DL_CLIPBOARD -> R.string.set_dl_clipboard_detail
        SettingItem.HUDDLE_ASK -> R.string.set_huddle_ask_sheet
        SettingItem.IMPORT -> R.string.import_row_detail
        SettingItem.AUTO_BACKUP -> R.string.set_auto_backup_detail
        SettingItem.TOUR -> R.string.tour_show_line
        SettingItem.CRASHES -> R.string.crashes_sentence
        SettingItem.GAPLESS -> R.string.set_gapless_detail
        SettingItem.OFFLOAD -> R.string.set_offload_detail
        SettingItem.NOTIFICATION_BUTTONS -> R.string.set_nbtn_sheet
        SettingItem.BOOST -> R.string.set_boost_sheet
        SettingItem.ALBUMS_GAPLESS -> R.string.set_albums_gapless_detail
        SettingItem.BAR_HIDE -> R.string.set_bar_hide_detail
        SettingItem.WIDGET_TRANSPARENCY -> R.string.widget_transparency_detail
        SettingItem.WIDGET_COVER -> R.string.widget_cover_detail
        else -> null
    }

/** A row as search reads it: its [title] and [line] as shown, and the name of its [section]. */
data class SettingText(val item: SettingItem, val title: String, val line: String?, val section: String)

/**
 * The rows of [rows] that [query] finds, as Search compares words ([fold]): those whose title starts a word with it
 * first, then those whose title holds it, then their line the same two ways, then those of a section whose name starts
 * a word with it ("ack" is in no section's name, though Playback holds it); each group in Settings' order. Nothing for
 * nothing typed.
 */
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
internal fun SettingsResults(words: String, shown: List<SettingItem>, padding: PaddingValues, onGo: (SettingItem) -> Unit) {
    val results = findSettings(words, shown.map { SettingText(it, stringResource(it.title), it.words?.let { line -> stringResource(line) }, stringResource(it.section?.title ?: R.string.settings_advanced)) })
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp)) {
        if (results.isEmpty()) {
            item(key = "none", contentType = "empty") { EmptyState(EmptyArt.Icon(R.drawable.ic_search_off), stringResource(R.string.set_search_none)) }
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
                            supporting = { Text(stringResource(item.section?.title ?: R.string.settings_advanced), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            onClick = { onGo(item) },
                            trailing = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.size(20.dp)) },
                        )
                    }
                }
            }
        }
    }
}

/** The row Settings' search went to, lit up until it is [done]. */
@Immutable
internal data class FoundSetting(val item: SettingItem, val done: () -> Unit)

internal val LocalFoundSetting = compositionLocalOf<FoundSetting?> { null }

/**
 * [item]'s row brought into view and lit up for a moment once its section has opened round it, when it is the one
 * Settings' search went to ([LocalFoundSetting]); nothing otherwise.
 */
@Composable
internal fun Modifier.foundMark(item: SettingItem): Modifier {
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
