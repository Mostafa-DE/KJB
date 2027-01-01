package app.lyrify.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.PhoneNotices
import app.lyrify.huddle.PushNotice
import app.lyrify.uiSources
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/**
 * Every string of :shared-ui has words in each language KJB ships, and one that :app keeps a copy of reads through
 * compose resources as :app's own does through Android's getString, numbers and all, so a screen that moves says the
 * same words (lyrify-bench handoff/ios/u-plan.md, U1b). :app keeps the copies its own screens still read and
 * index_row_state, whose %d is the oracle for the phone's digits; a shared string or plural :app does not keep may
 * still take a %s.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StringsParityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `in English every shared string reads as KJB's own`() = assertSame("en-rUS", "1234", "-5")

    @Test
    fun `in Arabic the numbers keep the phone's own digits`() = assertSame("ar-rEG", "\u0661\u0662\u0663\u0664", "-\u0665")

    @Test
    fun `in Swedish, whose own minus and grouping are others, the numbers stay plain`() = assertSame("sv-rSE", "1234", "-5")

    @Test
    fun `an iPhone's own notification says what Android's does`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        val harbour = CardSong("Harbour Lights", "Auk", null, 200_000)
        val nameless = harbour.copy(artist = null)
        val notices = listOf(
            PushNotice.CampStarted("f-kit", "Kit", "camp", harbour),
            PushNotice.CardSent("f-kit", "Kit", "m1", Card(CardKind.SONG, listOf(harbour))),
            PushNotice.CardSent("f-kit", "Kit", "m2", Card(CardKind.SONG, listOf(harbour), note = "for the drive")),
            PushNotice.CardSent("f-kit", "Kit", "m3", Card(CardKind.ALBUM, listOf(harbour, nameless), name = "Low Tide")),
            PushNotice.CardSent("f-kit", "Kit", "m4", Card(CardKind.PLAYLIST, listOf(harbour), name = "Coast", note = "all of it")),
            PushNotice.SongAsked("f-kit", "Kit", harbour),
            PushNotice.SongAsked("f-kit", "Kit", harbour, copy = true),
            PushNotice.SongAsked("f-kit", "Kit", nameless, copy = true),
        )
        val android = notices.map { notice ->
            manager.cancelAll()
            PhoneNotices(context).show(notice)
            // Beside a friend's own notification stands their group's, which holds no words.
            val extras = shadowOf(manager).allNotifications.single { it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }.extras
            extras.getCharSequence(Notification.EXTRA_TITLE).toString() to (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT) ?: "").toString()
        }
        assertEquals("Kit started a Camp. Join?" to "Harbour Lights", android.first())
        assertEquals(android, notices.map { runBlocking { noticeWords(it) } })
    }

    @Test
    fun `each language with words of its own in KJB is one these tests read`() {
        val folders = File("src/main/res").list().orEmpty().toList() + File("../shared-ui/src/commonMain/composeResources").list().orEmpty()
        assertEquals(2, folders.count { it == "values" })
        assertEquals(listOf("ar", "sr", "ar"), listOf("values-ar-v31", "values-b+sr+Latn", "values-ar-dark", "values-night", "values-v31", "values-sw600dp").mapNotNull { LANGUAGE.matchEntire(it)?.groupValues?.get(1) })
        assertEquals(emptyList<String>(), folders.mapNotNull { LANGUAGE.matchEntire(it)?.groupValues?.get(1) }.filterNot { it in setOf("en", "ar", "sv") })
    }

    @Test
    fun `no shared string holds what only Android's resources take out, quotation marks around it and backslashes before a mark`() {
        val files = File("../shared-ui/src/commonMain/composeResources").walk().filter { it.extension == "xml" && it.parentFile.name.startsWith("values") }.toList()
        val values = files.flatMap { file ->
            val all = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("*")
            (0 until all.length).map { all.item(it) as Element }.filter { it.tagName == "string" || it.tagName == "item" }.map { "${file.name}: ${it.textContent}" to it.textContent }
        }
        assertTrue(values.size > 724)
        assertEquals(emptyList<String>(), values.filter { (_, value) -> value.trim(' ', '"') != value || BACKSLASH in value }.map { it.first })
    }

    /** The whole set in [language], where getString writes 1234 as [digits] and -5 as [minusFive] (ThemeIosTest asks the iPhone the same). */
    @SuppressLint("DiscouragedApi")
    private fun assertSame(language: String, digits: String, minusFive: String) {
        RuntimeEnvironment.setQualifiers(language)
        val resources = context.resources
        assertEquals(digits, String.format(resources.configuration.locales[0], "%d", 1234))
        assertEquals(minusFive, String.format(resources.configuration.locales[0], "%d", -5))
        val strings = sharedResources<StringResource>("getAllStringResources")
        // The strings Status.kt, IndexStrip.kt, OnboardingScreen.kt, BottomBar.kt, Lists.kt, Sheets.kt, Controls.kt, Huddle.kt, Camp.kt, HuddleParts.kt, HuddleInvite.kt, HuddleProfile.kt, CampSheets.kt, CampScreen.kt, CampRecap.kt, InsightsParts.kt, HuddleSheets.kt, SentToYou.kt, HuddleScreen.kt, HuddleHistory.kt, HuddleEverywhere.kt, SongFilter.kt, ArtistNames.kt, SongActions.kt, LibraryHiding.kt, SongsScreen.kt, CustomOrder.kt, LibraryParts.kt, LibraryPages.kt, NowBar.kt, PlayerControls.kt, PlayerChips.kt, LibraryLists.kt, LibraryTabs.kt, LibraryScreen.kt, ShareSheets.kt, SongSheets.kt, PlayerCover.kt, PlayerFrame.kt, BookmarksScreen.kt, BooksScreen.kt, PlayerSheets.kt, UiGraph.ios.kt, CollectionPages.kt, SearchScreen.kt, SettingsParts.kt, SettingsSearch.kt, SettingsScreen.kt, BottomBarScreen.kt, ToolsScreen.kt, LicencesScreen.kt, Tour.kt, WhatsNew.kt, FullLyrics.kt, LyricsLines.kt, QueueScreens.kt, PlayerScreen.kt, AddMusic.ios.kt, CollectionScreens.kt, SongSheetsHost.kt, AddToSheet.kt, QueuesPage.kt, MainViewController.kt, IosTools.kt and TvScreens.kt read.
        val read = uiSources().filter { it.name in setOf("Status.kt", "IndexStrip.kt", "OnboardingScreen.kt", "BottomBar.kt", "Lists.kt", "Sheets.kt", "Controls.kt", "Huddle.kt", "Camp.kt", "HuddleParts.kt", "HuddleInvite.kt", "HuddleProfile.kt", "CampSheets.kt", "CampScreen.kt", "CampRecap.kt", "InsightsParts.kt", "HuddleSheets.kt", "SentToYou.kt", "HuddleScreen.kt", "HuddleHistory.kt", "HuddleEverywhere.kt", "SongFilter.kt", "ArtistNames.kt", "SongActions.kt", "LibraryHiding.kt", "SongsScreen.kt", "CustomOrder.kt", "LibraryParts.kt", "LibraryPages.kt", "NowBar.kt", "PlayerControls.kt", "PlayerChips.kt", "LibraryLists.kt", "LibraryTabs.kt", "LibraryScreen.kt", "ShareSheets.kt", "SongSheets.kt", "PlayerCover.kt", "PlayerFrame.kt", "BookmarksScreen.kt", "BooksScreen.kt", "PlayerSheets.kt", "UiGraph.ios.kt", "CollectionPages.kt", "SearchScreen.kt", "SettingsParts.kt", "SettingsSearch.kt", "SettingsScreen.kt", "BottomBarScreen.kt", "ToolsScreen.kt", "LicencesScreen.kt", "Tour.kt", "WhatsNew.kt", "FullLyrics.kt", "LyricsLines.kt", "QueueScreens.kt", "PlayerScreen.kt", "AddMusic.ios.kt", "CollectionScreens.kt", "SongSheetsHost.kt", "AddToSheet.kt", "QueuesPage.kt", "MainViewController.kt", "IosTools.kt", "TvScreens.kt") }
            .flatMap { file -> Regex("""\bR(?:es)?\.string\.(\w+)""").findAll(file.readText()).map { it.groupValues[1] } }.toSortedSet()
        assertEquals(1600, read.size)
        assertEquals(read, strings.keys.toSortedSet())
        assertEquals(emptyList<String>(), strings.filter { runBlocking { getString(it.value) }.isBlank() }.map { it.key })
        val (kept, onlyShared) = strings.entries.partition { resources.getIdentifier(it.key, "string", context.packageName) != 0 }
        assertEquals(setOf("ai_title", "backup_lost_title", "backup_start_fresh", "book_no_lyrics", "bookmarks_title", "camp_add_song", "camp_added_by", "camp_added_by_you", "camp_away", "camp_host", "camp_leave", "camp_left", "camp_not_now", "camp_notice_knock", "camp_queue", "camp_request_ended", "camp_request_left", "camp_save_ask", "camp_start", "camp_you", "cast_not_started", "cast_volume_fixed", "check_back", "check_no_artist", "check_title", "connect_sheet", "crashes_sentence", "dl_title", "dupes_title", "edit_photo_failed", "edit_rename_artist", "filter_count", "group_to_check", "health_sentence", "huddle_camp_started", "huddle_file_asks", "huddle_file_not_now", "huddle_file_not_sent", "huddle_file_send_again", "huddle_file_wants", "huddle_from", "huddle_invite", "huddle_join", "huddle_joined", "huddle_no_answer", "huddle_not_found", "huddle_not_now", "huddle_paste", "huddle_profile_title", "huddle_restore_row", "huddle_save", "huddle_send", "huddle_sent_album", "huddle_sent_playlist", "huddle_sent_song", "huddle_you", "import_row_detail", "index_row_state", "insights_close", "insights_open", "insights_plus", "launch_unreadable", "lib_built_for_you", "lib_done", "lib_edit_album", "lib_edit_tags", "lib_favourite_song", "lib_favourites", "lib_most_played", "lib_new_playlist", "lib_not_played", "lib_play_next", "lib_recently_added", "lib_recently_played", "lib_shuffle", "lib_tab_count", "lib_trash_changed", "lib_undo", "lib_unfavourite", "lib_unreadable_title", "lib_view_all", "lib_your_playlists", "library_tab_albums", "library_tab_artists", "library_tab_books", "library_tab_genres", "library_tab_songs", "lyrics_edit_timing", "lyrics_make_synced", "menu_more", "nav_library", "nav_playlists", "never_sentence", "open_app_info", "open_queue", "player_next", "player_no_lyrics", "player_not_on_phone", "player_pause", "player_play", "player_position", "player_previous", "player_repeat_all", "player_repeat_off", "player_repeat_one", "player_shuffle_off", "player_shuffle_on", "player_undo", "queue_name_made", "queue_title", "remove_cancel", "retry_failed", "set_adventure_detail", "set_auto_backup_detail", "set_autoplay_detail", "set_autostart", "set_crashes", "set_dl_audio_folder", "set_dl_audio_folder_sheet", "set_dl_clipboard_detail", "set_dl_copies_detail", "set_dl_language_detail", "set_dl_quality", "set_dl_quality_sheet", "set_dl_video_folder", "set_dl_video_folder_sheet", "set_health", "set_hidden_none", "set_notifications_detail", "set_offload_detail", "set_reasons_detail", "set_skips_value", "set_smart_shuffle", "set_smart_shuffle_detail", "set_theme", "set_weekly_detail", "set_weekly_notify_detail", "set_widget", "settings_battery", "settings_files", "settings_not_saved", "settings_title", "setup_battery_title", "setup_done", "setup_not_now", "stats_all_time", "stats_title", "suggest_autoplay", "suggest_keep_mood", "suggest_keep_mood_stop", "suggest_more_like", "suggest_never", "suggest_not_now", "suggest_on_repeat", "suggest_weekly", "suggest_why", "sweep_count", "tones_title", "tools_bookmarks_none", "tools_covers", "tour_open_player", "tour_play_song", "trash_title", "widget_cover_detail", "widget_transparency", "widget_transparency_detail"), kept.map { it.key }.toSet())
        val (keptPlurals, onlySharedPlurals) = sharedResources<PluralStringResource>("getAllPluralStringResources").entries.partition { resources.getIdentifier(it.key, "plurals", context.packageName) != 0 }
        assertEquals(setOf("lib_minutes", "lib_noun_songs", "lib_songs", "player_back_seconds", "player_forward_seconds", "tones_seconds", "tools_bookmarks"), keptPlurals.map { it.key }.toSet())
        // A leftover %d would show as written; a %s is filled by the screen (ob_files_hint).
        assertEquals(emptyList<String>(), onlyShared.filter { Regex("""%(?:\d+\$)?[+,]?d""").containsMatchIn(runBlocking { getString(it.value) }) }.map { it.key })
        assertEquals(emptyList<String>(), onlySharedPlurals.filter { (_, plural) -> NUMBERS.any { Regex("""%(?:\d+\$)?[+,]?d""").containsMatchIn(runBlocking { getPluralString(plural, it.toInt()) }) } }.map { it.key })
        val wrong = NUMBERS.flatMap { number ->
            kept.mapNotNull { (name, shared) ->
                val id = resources.getIdentifier(name, "string", context.packageName)
                val text = resources.getString(id)
                val (own, args) = arguments(text, number)
                // With nothing to fill in, a screen asks for the text as it is, where a lone % is fine.
                difference(name, if (own.isEmpty()) text else resources.getString(id, *own), runBlocking { getString(shared, *args) })
            } + keptPlurals.mapNotNull { (name, shared) ->
                val id = resources.getIdentifier(name, "plurals", context.packageName)
                val count = number.toInt()
                // A screen passes the same arguments whichever form the count takes, so the form with the most places names them.
                val (own, args) = arguments(NUMBERS.map { resources.getQuantityString(id, it.toInt()) }.maxBy { PLACE.findAll(it).count() }, number)
                difference("$name for $count", if (own.isEmpty()) resources.getQuantityString(id, count) else resources.getQuantityString(id, count, *own), runBlocking { getPluralString(shared, count, *args) })
            }
        }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    /**
     * What :app's [text] takes, and the same as a shared string takes it. Each place gets its own value, so a swapped or
     * repeated place reads differently: [number] in the first %d, [number] with the place's own digit after it in the
     * others, and a name of its own in each %s.
     */
    private fun arguments(text: String, number: Long): Pair<Array<Any>, Array<Any>> {
        var next = 0
        val places = PLACE.findAll(text).associate { (it.groupValues[1].toIntOrNull() ?: ++next) to it.groupValues[2] }
        val own: List<Any> = places.toSortedMap().map { (place, kind) ->
            if (kind == "s") NAMES.getOrElse(place - 1) { "Wren$place" } else if (place == 1) number else number * 10 + place
        }
        return own.toTypedArray() to own.map { if (it is Long) plainNumber(it) else it }.toTypedArray()
    }

    private fun difference(name: String, own: String, shared: String): String? = "$name: $own / $shared".takeIf { own != shared }

    private companion object {
        /** Every plural form of English and Arabic, a grouped number and one below zero. */
        val NUMBERS = listOf(0L, 1L, 2L, 3L, 11L, 100L, 1_234L, -5L)
        val PLACE = Regex("""%(?:(\d+)\$)?[+,]?([ds])""")
        /** A backslash compose resources would show: only a character's code and a new line are read as Android reads them. */
        val BACKSLASH = Regex("""\\(?!u[0-9a-fA-F]{4}|n)""")
        val NAMES = listOf("Wren", "Auk", "Kit", "Rook")
        /**
         * A resource folder of one language, with any qualifiers after it: values-ar, values-sv-rSE, values-ar-v31,
         * values-b+sr+Latn. A folder with a qualifier before the language (values-mcc310-ar) is not read; KJB has none.
         */
        val LANGUAGE = Regex("""values-(?:b\+)?([a-z]{2,3})(?:[-+].*)?""")
    }
}
