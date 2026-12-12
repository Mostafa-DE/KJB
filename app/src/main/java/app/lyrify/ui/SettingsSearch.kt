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

/**
 * Every row of Settings, in the order Settings draws them: its [section] (none: Advanced), its [icon] and [title], the
 * line search reads besides the title ([words]: the row's own line, or its sheet's sentence, when it has one that never
 * changes), and for a row on one of Settings' own pages, that [page], which the search opens at the row.
 */
enum class SettingItem(val section: SettingsSection?, @DrawableRes val icon: Int, @StringRes val title: Int, @StringRes val words: Int? = null, val page: ((SettingItem) -> Page)? = null) {
    REMEMBER(SettingsSection.PLAYBACK, R.drawable.ic_resume, R.string.set_remember, R.string.set_remember_sheet),
    HEADSET(SettingsSection.PLAYBACK, R.drawable.ic_headphones, R.string.set_headset, R.string.set_headset_detail),
    AUTOSTART(SettingsSection.PLAYBACK, R.drawable.ic_bluetooth, R.string.set_autostart, R.string.connect_sheet),
    CLIPS(SettingsSection.PLAYBACK, R.drawable.ic_timer_off, R.string.set_clips, R.string.set_clips_detail),
    PLAY_SHARE(SettingsSection.PLAYBACK, R.drawable.ic_bar_chart, R.string.set_playpct, R.string.set_playpct_sheet),
    SKIPS(SettingsSection.PLAYBACK, R.drawable.ic_forward_10, R.string.set_skips, R.string.set_skips_sheet),
    LEVELLING(SettingsSection.PLAYBACK, R.drawable.ic_volume_up, R.string.set_levelling, R.string.set_levelling_sheet),
    CROSSFADE(SettingsSection.PLAYBACK, R.drawable.ic_swap_horiz, R.string.set_crossfade, R.string.set_crossfade_sheet),
    AUTOPLAY(SettingsSection.SUGGESTIONS, R.drawable.ic_explore, R.string.suggest_autoplay, R.string.set_autoplay_detail),
    SMART_SHUFFLE(SettingsSection.SUGGESTIONS, R.drawable.ic_shuffle, R.string.set_smart_shuffle, R.string.set_smart_shuffle_detail),
    ADVENTURE(SettingsSection.SUGGESTIONS, R.drawable.ic_tune, R.string.set_adventure, R.string.set_adventure_detail),
    REASONS(SettingsSection.SUGGESTIONS, R.drawable.ic_explore, R.string.set_reasons, R.string.set_reasons_detail),
    WEEKLY_MIX(SettingsSection.SUGGESTIONS, R.drawable.ic_calendar_month, R.string.set_weekly, R.string.set_weekly_detail),
    WEEKLY_DAY(SettingsSection.SUGGESTIONS, R.drawable.ic_schedule, R.string.set_weekly_day),
    WEEKLY_NOTIFY(SettingsSection.SUGGESTIONS, R.drawable.ic_notifications, R.string.set_weekly_notify, R.string.set_weekly_notify_detail),
    SOUND_PAUSE(SettingsSection.SUGGESTIONS, R.drawable.ic_graphic_eq, R.string.set_sound_pause),
    NEVER(SettingsSection.SUGGESTIONS, R.drawable.ic_block, R.string.set_never, R.string.never_sentence),
    HEALTH(SettingsSection.SUGGESTIONS, R.drawable.ic_bar_chart, R.string.set_health, R.string.health_sentence),
    TABS(SettingsSection.LIBRARY, R.drawable.ic_tab, R.string.set_tabs, R.string.set_tabs_sheet),
    SKIP_FOLDERS(SettingsSection.LIBRARY, R.drawable.ic_folder_off, R.string.set_skip),
    HIDDEN(SettingsSection.LIBRARY, R.drawable.ic_visibility_off, R.string.set_hidden, R.string.lib_hidden_sentence),
    SPLIT_ARTISTS(SettingsSection.LIBRARY, R.drawable.ic_person, R.string.set_artists, R.string.set_artists_sentence),
    FILE_NAMES(SettingsSection.LIBRARY, R.drawable.ic_description, R.string.set_filenames, R.string.set_filenames_detail),
    SIMILAR(SettingsSection.LIBRARY, R.drawable.ic_travel_explore, R.string.set_similar, R.string.set_similar_detail),
    THEME(SettingsSection.DISPLAY, R.drawable.ic_dark_mode, R.string.set_theme, R.string.set_theme_sheet),
    PURE_BLACK(SettingsSection.DISPLAY, R.drawable.ic_contrast, R.string.set_pure_black, R.string.set_pure_black_detail),
    BAR(SettingsSection.DISPLAY, R.drawable.ic_smartphone, R.string.set_bar, R.string.set_bar_icons_sheet),
    WIDGET(SettingsSection.DISPLAY, R.drawable.ic_widgets, R.string.set_widget, R.string.widget_transparency_detail),
    NOTIFICATIONS(SettingsSection.LYRICS, R.drawable.ic_notifications, R.string.setup_notifications_title, R.string.set_notifications_detail),
    FILES(SettingsSection.LYRICS, R.drawable.ic_folder_open, R.string.setup_files_title, R.string.settings_files),
    BATTERY(SettingsSection.LYRICS, R.drawable.ic_battery_full, R.string.setup_battery_title, R.string.settings_battery),
    LOCK(SettingsSection.LYRICS, R.drawable.ic_lock, R.string.set_lock),
    AI(SettingsSection.AI, R.drawable.ic_auto_awesome, R.string.set_ai),
    AI_DOWNLOAD(SettingsSection.AI, R.drawable.ic_download, R.string.set_ai_download),
    DL_QUALITY(SettingsSection.DOWNLOADS, R.drawable.ic_music_note, R.string.set_dl_quality, R.string.set_dl_quality_sheet),
    DL_LANGUAGE(SettingsSection.DOWNLOADS, R.drawable.ic_lyrics, R.string.set_dl_language, R.string.set_dl_language_detail),
    DL_AUDIO_FOLDER(SettingsSection.DOWNLOADS, R.drawable.ic_folder_open, R.string.set_dl_audio_folder, R.string.set_dl_audio_folder_sheet),
    DL_VIDEO_FOLDER(SettingsSection.DOWNLOADS, R.drawable.ic_movie, R.string.set_dl_video_folder, R.string.set_dl_video_folder_sheet),
    DL_COPIES(SettingsSection.DOWNLOADS, R.drawable.ic_content_copy, R.string.set_dl_copies, R.string.set_dl_copies_detail),
    DL_CLIPBOARD(SettingsSection.DOWNLOADS, R.drawable.ic_content_paste, R.string.set_dl_clipboard, R.string.set_dl_clipboard_detail),
    DL_UPDATE(SettingsSection.DOWNLOADS, R.drawable.ic_system_update, R.string.set_dl_update),
    HUDDLE_WIFI(SettingsSection.HUDDLE, R.drawable.ic_wifi, R.string.set_huddle_wifi),
    HUDDLE_RECEIVED(SettingsSection.HUDDLE, R.drawable.ic_download, R.string.set_huddle_received, R.string.set_huddle_received_sheet),
    HUDDLE_OPEN_CAMPS(SettingsSection.HUDDLE, R.drawable.ic_local_fire_department, R.string.set_huddle_open_camps),
    HUDDLE_ASK(SettingsSection.HUDDLE, R.drawable.ic_send, R.string.set_huddle_ask, R.string.set_huddle_ask_sheet),
    BACKUP_NOW(SettingsSection.BACKUP, R.drawable.ic_backup, R.string.set_backup_now),
    RESTORE(SettingsSection.BACKUP, R.drawable.ic_settings_backup_restore, R.string.set_restore),
    IMPORT(SettingsSection.BACKUP, R.drawable.ic_download, R.string.import_row, R.string.import_row_detail),
    AUTO_BACKUP(SettingsSection.BACKUP, R.drawable.ic_schedule, R.string.set_auto_backup, R.string.set_auto_backup_detail),
    TOUR(SettingsSection.ABOUT, R.drawable.ic_explore, R.string.tour_show, R.string.tour_show_line),
    WHATS_NEW(SettingsSection.ABOUT, R.drawable.ic_auto_awesome, R.string.whats_new_show),
    UPDATES(SettingsSection.ABOUT, R.drawable.ic_refresh, R.string.set_updates_now),
    CRASHES(SettingsSection.ABOUT, R.drawable.ic_error, R.string.set_crashes, R.string.crashes_sentence),
    LICENCES(SettingsSection.ABOUT, R.drawable.ic_description, R.string.set_licences),
    GAPLESS(null, R.drawable.ic_graphic_eq, R.string.set_gapless, R.string.set_gapless_detail),
    OFFLOAD(null, R.drawable.ic_battery_full, R.string.set_offload, R.string.set_offload_detail),
    NOTIFICATION_BUTTONS(null, R.drawable.ic_notifications, R.string.set_nbtn, R.string.set_nbtn_sheet),
    BOOST(null, R.drawable.ic_volume_up, R.string.set_boost, R.string.set_boost_sheet),
    ALBUMS_GAPLESS(null, R.drawable.ic_album, R.string.set_albums_gapless, R.string.set_albums_gapless_detail),
    BAR_HIDE(SettingsSection.DISPLAY, R.drawable.ic_keyboard_arrow_down, R.string.set_bar_hide, R.string.set_bar_hide_detail, Page::BottomBar),
    WIDGET_TRANSPARENCY(SettingsSection.DISPLAY, R.drawable.ic_widgets, R.string.widget_transparency, R.string.widget_transparency_detail, Page::WidgetSettings),
    WIDGET_COVER(SettingsSection.DISPLAY, R.drawable.ic_photo_library, R.string.widget_cover, R.string.widget_cover_detail, Page::WidgetSettings),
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
