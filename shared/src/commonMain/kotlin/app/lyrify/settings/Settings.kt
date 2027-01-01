package app.lyrify.settings

import app.lyrify.audio.OutputKey
import app.lyrify.huddle.CAMP_HEART_EMOJIS
import app.lyrify.huddle.CAMP_REACTION_EMOJIS
import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampJoin
import app.lyrify.library.SongRef
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.YearMonth
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Everything the user sets in the app from 3.0 on, one section per feature, every field with its default (from
 * `player-spec.md`, `covers-tags-spec.md`, `v3-extras-spec.md` and the prototype). Stored by [SettingsJson] in
 * `settings.json`. Later milestones only read these; a field found missing is added here.
 *
 * Not here: the AI switch, which stays in its SharedPreferences (overnight/AiWorker.kt, read and written through
 * AiLyrics); the phone's grants (notification access, All files access, battery), which are never stored; the repeat
 * mode and the queues (`playback.json`, `queues.json`); speeds, places and bookmarks per song (`song-state.json`); the
 * equalizer's profiles (`eq-profiles.json`).
 */
data class Settings(
    val playback: PlaybackSettings = PlaybackSettings(),
    val audio: AudioSettings = AudioSettings(),
    val library: LibrarySettings = LibrarySettings(),
    val lyrics: LyricsSettings = LyricsSettings(),
    val playerUi: PlayerUiSettings = PlayerUiSettings(),
    val backup: BackupSettings = BackupSettings(),
    val advanced: AdvancedSettings = AdvancedSettings(),
    val nav: NavSettings = NavSettings(),
    val display: DisplaySettings = DisplaySettings(),
    val suggestions: SuggestionSettings = SuggestionSettings(),
    val widget: WidgetSettings = WidgetSettings(),
    val camp: CampSettings = CampSettings(),
    val huddle: HuddleSettings = HuddleSettings(),
)

/** Settings > Playback. */
data class PlaybackSettings(
    /** "Remember my place": which songs resume where the user left them; Long songs (user, 2026-11-12). */
    val rememberPlace: RememberPlace = RememberPlace.LONG_SONGS,
    /** "Headset buttons": one press plays or pauses, two skip, three go back. "Pause when disconnected" is always on. */
    val headsetButtons: Boolean = true,
    /** "Skip short clips": songs under 30 s leave the library. */
    val skipShortClips: Boolean = true,
    /** "Count a play after": the share of a song heard, in percent, before it counts as played. One of [PLAY_SHARES]. */
    val countPlayAfterPercent: Int = 50,
    /** "Skip amounts", Back: the jump back of the seek button beside Previous, in seconds. One of [SKIP_SECONDS]. */
    val skipBackSeconds: Int = 30,
    /** "Skip amounts", Forward: the jump of the seek button beside Next, in seconds. One of [SKIP_SECONDS]. */
    val skipForwardSeconds: Int = 10,
    /** "Start when connected": the Bluetooth devices picked for it, in the order added; Off with none. */
    val connectDevices: List<ConnectDevice> = emptyList(),
) {
    companion object {
        /** 10% to 100% in 10% steps. */
        val PLAY_SHARES: List<Int> = (10..100 step 10).toList()
        val SKIP_SECONDS: List<Int> = listOf(5, 10, 15, 30)
    }
}

/**
 * A device picked for "Start when connected": Android's association with KJB ([associationId], from the Companion
 * Device Manager) and the name Android's picker showed. Never its Bluetooth address.
 */
data class ConnectDevice(val associationId: Int, val name: String)

/**
 * "Remember my place": Long songs (10 minutes or longer, the default; All songs was in version 3, dev builds only), All
 * songs, or Off.
 */
enum class RememberPlace { LONG_SONGS, ALL_SONGS, OFF }

/** Playback > Volume levelling and Crossfade: what the audio chain does, shown under Playback. */
data class AudioSettings(
    /** "Volume levelling" (ReplayGain). */
    val levelling: Levelling = Levelling.AUTO,
    /** "Crossfade" in seconds: 0 is Off, else 1 to 12. One of [CROSSFADE_SECONDS]. */
    val crossfadeSeconds: Int = 0,
) {
    companion object {
        /** Off, then 1 to 12 s. */
        val CROSSFADE_SECONDS: IntRange = 0..12
    }
}

/** "Volume levelling": Auto uses album gain for an album played in track order, else song gain. */
enum class Levelling { OFF, AUTO, SONG, ALBUM }

/** Settings > Library, and the sort chips the lists remember. */
data class LibrarySettings(
    /** "Library tabs": every tab once, in the order shown, each shown or hidden; at least one is shown. */
    val tabs: List<LibraryTabSetting> = DEFAULT_TABS,
    /**
     * "Folders to skip": their songs stay on the phone but leave the library. Each is a folder relative to its volume, as
     * MediaStore's RELATIVE_PATH without the last slash ("WhatsApp/Media/WhatsApp Audio").
     */
    val foldersToSkip: List<String> = emptyList(),
    /** "Show file names": file names instead of titles everywhere. */
    val showFileNames: Boolean = false,
    /** Library > Songs: its sort, the other way round or not ([SortSongs]), and which songs it shows by their lyrics. */
    val songSort: SortSongs = SortSongs.TITLE,
    val songReversed: Boolean = false,
    val songFilter: LyricsFilter = LyricsFilter.ALL,
    val albumSort: SortAlbums = SortAlbums.TITLE,
    val albumReversed: Boolean = false,
    val artistSort: SortArtists = SortArtists.NAME,
    val artistReversed: Boolean = false,
    /** Each song page's order, remembered per kind of page; a page not here has its [SongList.default]. */
    val listSorts: Map<SongList, ListSort> = emptyMap(),
    /**
     * The period chip Recently added, Recently played, Most played and Not played were each left on (v4); a list not
     * here starts on its [SongList.period].
     */
    val listPeriods: Map<SongList, ListPeriod> = emptyMap(),
    /**
     * "Hidden songs": the paths of songs that leave every list, search, shuffle and stats view; their files stay on the
     * phone and their plays stay counted. In the order hidden, each once.
     */
    val hiddenSongs: List<SongRef> = emptyList(),
    /**
     * "Leave songs out of Insights" (the Insights page's menu, KJB v4.1): songs whose plays leave every Insights card and
     * story; they still play and count for Most played, Recently played and Suggestions. Each once, as [hiddenSongs].
     */
    val leftOutOfInsights: List<SongRef> = emptyList(),
    /** "Artists with several names": how the lists read a tag that names several artists. */
    val artistSplit: ArtistSplit = ArtistSplit(),
    /**
     * The tab Library opens on, chosen by holding it in Library ("Open here first"); null for the first tab shown in
     * [tabs]' order. A chosen tab that is hidden, or Books while the library holds no book, gives way to that first one.
     */
    val opensOn: LibraryTab? = null,
    /**
     * "Find similar artists online" (similar/): on by default (user, 2026-11-22), the artists the user plays are looked
     * up on MusicBrainz and ListenBrainz, slowly, in the background; off, nothing more is asked and what was found stays.
     */
    val findSimilarOnline: Boolean = true,
) {
    /** [list]'s order: as the user left it, else its default. */
    fun sortOf(list: SongList): ListSort = listSorts[list] ?: list.default

    /** [list]'s period: the chip the user left it on, else its first one; all time for a list without chips. */
    fun periodOf(list: SongList): ListPeriod = listPeriods[list] ?: list.period ?: ListPeriod.ALL_TIME

    companion object {
        /** Songs, Playlists, Albums, Artists, Folders and Books shown; Genres hidden. */
        val DEFAULT_TABS: List<LibraryTabSetting> = LibraryTab.entries.map { LibraryTabSetting(it, shown = it != LibraryTab.GENRES) }
    }
}

/**
 * "Artists with several names" (user feedback 2026-11-17, item 18): a tag such as "Kit Calloway feat. Mira Solen" puts
 * the song on both artists' pages, for the lists, pages and Search only; KJB never writes a tag for it. Each of the
 * [separators] splits a tag, a mark (";") wherever it is, a word ("feat.") only as a whole word (library/ArtistNames.kt).
 * The [exceptions] are names never split ("AC/DC"). Commas split by default and "&" does not (lead's default, 2026-11-18).
 */
data class ArtistSplit(
    val enabled: Boolean = true,
    val separators: List<String> = DEFAULT_SEPARATORS,
    val exceptions: List<String> = DEFAULT_EXCEPTIONS,
) {
    companion object {
        val DEFAULT_SEPARATORS: List<String> = listOf(";", "/", ",", "feat.", "ft.", "featuring")
        val DEFAULT_EXCEPTIONS: List<String> = listOf("AC/DC", "Tyler, The Creator")
    }
}

/** The Library tabs. [BOOKS] shows only while the library holds a book (books/), whatever this says. */
enum class LibraryTab { SONGS, PLAYLISTS, ALBUMS, ARTISTS, FOLDERS, BOOKS, GENRES }

data class LibraryTabSetting(val tab: LibraryTab, val shown: Boolean)

/**
 * What a list of songs is sorted by, each first in its own direction: title, artist, album and file name A to Z (in
 * natural number order, "Track 2" before "Track 10"); year, date added and last played the newest first; play count the
 * most first; length the longest first. Reversed, each goes the other way; songs without a value go last either way.
 */
enum class SortSongs { TITLE, ARTIST, ALBUM, YEAR, RECENTLY_ADDED, PLAY_COUNT, LAST_PLAYED, DURATION, FILE_NAME }

/** Songs with synced lyrics, plain lyrics, none, or all of them. */
enum class LyricsFilter { ALL, SYNCED, PLAIN, NONE }

/** What the Albums tab is sorted by, each first in its direction as [SortSongs]; an album was added when its last song was. */
enum class SortAlbums { TITLE, ARTIST, YEAR, RECENTLY_ADDED, PLAY_COUNT, LAST_PLAYED, DURATION }

/** What the Artists tab is sorted by, each first in its direction as [SortSongs]; the most songs first. */
enum class SortArtists { NAME, MOST_SONGS, RECENTLY_ADDED, PLAY_COUNT, LAST_PLAYED }

/**
 * A song page's order: its own while [key] is null (an album's track order, a playlist's custom order, which the handles
 * change), else by [key], [reversed] or not. The own order is never reversed.
 */
data class ListSort(val key: SortSongs? = null, val reversed: Boolean = false) {
    companion object {
        val OWN: ListSort = ListSort()
    }
}

/**
 * How far back Recently added, Recently played, Most played and Not played reach, by the chips on each (v4): the past
 * 15, 30, 60 or 365 [days], today one of them, or all time.
 */
enum class ListPeriod(val days: Int?) { DAYS_15(15), DAYS_30(30), DAYS_60(60), DAYS_365(365), ALL_TIME(null) }

/**
 * The song pages that remember their order, each kind once (every album shares one): those with an own order ([own])
 * open in it; the others by their [default] key. Every page offers every [SortSongs] key. The lists with period chips
 * start on their [period]: Most played on all time, as it always showed, and Not played on all time (the songs never
 * played).
 */
enum class SongList(val own: Boolean, val default: ListSort, val period: ListPeriod? = null) {
    ALBUM(true, ListSort.OWN),
    /** Its own order: the newest album first, each in track order, songs without an album last. */
    ARTIST(true, ListSort.OWN),
    FOLDER(false, ListSort(SortSongs.FILE_NAME)),
    GENRE(false, ListSort(SortSongs.TITLE)),
    UNKNOWN_ALBUM(false, ListSort(SortSongs.TITLE)),
    PLAYLIST(true, ListSort.OWN),
    FAVOURITES(true, ListSort.OWN),
    MOST_PLAYED(false, ListSort(SortSongs.PLAY_COUNT), ListPeriod.ALL_TIME),
    RECENTLY_PLAYED(false, ListSort(SortSongs.LAST_PLAYED), ListPeriod.DAYS_15),
    RECENTLY_ADDED(false, ListSort(SortSongs.RECENTLY_ADDED), ListPeriod.DAYS_30),
    /** Its own order: the songs never played first, the newest added first, then the longest since played. */
    NOT_PLAYED(true, ListSort.OWN, ListPeriod.ALL_TIME),
}

/** Settings > Lyrics, and the "Aa" choices of full lyrics. */
data class LyricsSettings(
    /**
     * "Show automatically when locked": the lock screen lyrics open by themselves while the app plays. Needs "Display
     * over other apps", asked only when this is switched on. Tapping the music notification works either way.
     */
    val showWhenLocked: Boolean = false,
    /** "Aa": the size, weight and alignment of the lyrics text, remembered. */
    val textSize: LyricsSize = LyricsSize.M,
    val textWeight: LyricsWeight = LyricsWeight.BOLD,
    val textAlign: LyricsAlign = LyricsAlign.LEFT,
)

enum class LyricsSize { S, M, L, XL }

enum class LyricsWeight { REGULAR, BOLD }

enum class LyricsAlign { LEFT, CENTRE }

/** What the player remembers about itself. */
data class PlayerUiSettings(
    /** The flip area shows the lyrics panel instead of the cover: the side last shown. */
    val showLyrics: Boolean = false,
    /** "Tap the cover for lyrics" was shown (once). */
    val flipHintShown: Boolean = false,
    /** "Your last queue is in Recent" was shown (once). */
    val recentQueueHintShown: Boolean = false,
)

/** Settings > Backup. "Back up now" and "Restore" are actions, not settings. */
data class BackupSettings(
    /** "Automatic backup": weekly while charging, the last 5 kept. */
    val automatic: Boolean = false,
    /** Its folder: a Storage Access Framework tree URI with a persisted permission; null until one is picked. */
    val folderUri: String? = null,
    /**
     * The document ids of the automatic backups this phone made in the folder and that are still there: the only ones
     * its rotation deletes, so another phone's backups in a shared folder stay.
     */
    val made: List<String> = emptyList(),
)

/** Settings > Advanced (collapsed): engine detail. */
data class AdvancedSettings(
    /** "Gapless playback": no pause between songs. */
    val gaplessPlayback: Boolean = true,
    /** "Audio offload": saves battery; forced off whenever any sound processing is on. */
    val audioOffload: Boolean = false,
    /** "Notification buttons": the extra buttons the phone's media player shows. */
    val notificationButtons: NotificationButtons = NotificationButtons.FAVOURITE,
    /** "Levelling boost" in dB, added to Volume levelling's gain. One of [LEVELLING_BOOST_DB]. */
    val levellingBoostDb: Int = 0,
    /** "Keep albums gapless": songs of one album in track order never crossfade. */
    val keepAlbumsGapless: Boolean = true,
) {
    companion object {
        val LEVELLING_BOOST_DB: IntRange = -6..6
    }
}

/** "Notification buttons": a heart beside Next, or Shuffle and Repeat. */
enum class NotificationButtons { FAVOURITE, SHUFFLE_REPEAT }

/**
 * How Settings' sections and the Favourites page were left, and what the first run and its asks have shown. The dock tab
 * KJB reopens on is not kept here (app.lyrify.ui.StartCopy), nor is Library's own tab: it opens on
 * [LibrarySettings.opensOn].
 */
data class NavSettings(
    /** The Favourites page's tab last open. */
    val favouritesTab: FavouritesTab = FavouritesTab.SONGS,
    /** The first-run screen was finished with Continue, or skipped on a phone that already had both grants. */
    val setupDone: Boolean = false,
    /**
     * The tour was finished or skipped. Missing in older files, so it reads false: a phone updated from an earlier
     * version sees the tour once (user decision, 2026-11-13), and its [setupDone] stays as it was.
     */
    val tourSeen: Boolean = false,
    /**
     * The versionCode What's new was last shown at (ui/WhatsNew.kt), or a new install's own: its cards of later releases
     * show once. Missing in older files, so it reads 0: a phone updated from before 4.2 sees 4.2's cards.
     */
    val whatsNewSeen: Int = 0,
    /** Notifications (the AI's progress) were denied for good: Android asks no more, only the phone's settings can allow them. */
    val notificationsDenied: Boolean = false,
    /** How often a request for notifications came back no: the second no is for good. */
    val notificationDenials: Int = 0,
    /**
     * Android 13's question for notifications was asked for Huddle (KJB 4.2, huddle/HuddlePush.kt): once, when the first
     * friend joins, or at the first start of 4.2 with friends. Missing in older files, so it reads false.
     */
    val huddleNotificationsAsked: Boolean = false,
    /** Settings' sections the user opened (true) or closed (false) by tapping their titles; the others are as at first. */
    val settingsSections: Map<SettingsSection, Boolean> = emptyMap(),
    /** The month whose recap card the user opened or closed (Insights, KJB 3.2): the start screen shows it no more. */
    val recapSeen: YearMonth? = null,
    /**
     * The month whose recap Library last read the play log for, and whether that read found it due ([recapDue]): a
     * later cold start that month shows or leaves out the card at once, and the read, made again meanwhile, corrects it.
     */
    val recapRead: YearMonth? = null,
    val recapDue: Boolean = false,
) {
    /** Whether Settings shows [section]'s rows: as the user left it, else as [SettingsSection.openAtFirst] says. */
    fun opens(section: SettingsSection): Boolean = settingsSections[section] ?: section.openAtFirst
}

/**
 * Settings' sections, in the screen's order, each opened and closed by its title. Lyrics, AI, Downloads and Backup start
 * closed, the others open (user, 2026-11-21); Advanced, under About, is a row of its own that always starts closed.
 * Suggestions comes right after Playback (v4).
 */
enum class SettingsSection(val openAtFirst: Boolean) { PLAYBACK(true), SUGGESTIONS(true), LIBRARY(true), DISPLAY(true), LYRICS(false), AI(false), DOWNLOADS(false), HUDDLE(false), BACKUP(false), ABOUT(true) }

/**
 * What the bottom bar (the dock) can hold, each with its own page stack: Library, Playlists, Search and Tools by default,
 * and Queues, Favourites, Downloads (only with KJB Downloads installed), Books (only while the library holds a book) and
 * Insights (KJB 3.2) when the user puts them there (Settings > Display > Bottom bar).
 */
enum class DockTab { LIBRARY, PLAYLISTS, QUEUES, FAVOURITES, DOWNLOADS, BOOKS, INSIGHTS, HUDDLE, SEARCH, TOOLS }

/** Settings > Display. */
data class DisplaySettings(
    /** "Theme": as the phone is (the default), or always light, or always dark. */
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    /** "Pure black": the dark theme's pages on black, for OLED screens; nothing changes while the theme is light. */
    val pureBlack: Boolean = false,
    /**
     * "Bottom bar": every item once, in the order shown, each on the bar or not; Library always on. An item the phone
     * can't offer now (Downloads without its add-on, Books without a book) keeps its place here and comes back with it.
     */
    val dock: List<DockItemSetting> = DEFAULT_DOCK,
    /** "Bottom bar" style: Standard, each icon over its name, or Slim. */
    val dockStyle: DockStyle = DockStyle.STANDARD,
    /** "Hide while scrolling": scrolling a page down slides the bottom bar away (off by default, user 2026-11-18). */
    val hideDockOnScroll: Boolean = false,
) {
    companion object {
        // First: the default below reads it as it is made.
        private val DEFAULT_ON = setOf(DockTab.LIBRARY, DockTab.PLAYLISTS, DockTab.SEARCH, DockTab.TOOLS)

        /** Library, Playlists, Search and Tools on the bar, as before it could change; the others off, in their places. */
        val DEFAULT_DOCK: List<DockItemSetting> = DockTab.entries.map { DockItemSetting(it, shown = it in DEFAULT_ON) }

        /** The most items the bar holds (user 2026-11-18). */
        const val MAX_DOCK: Int = 6
    }
}

data class DockItemSetting(val tab: DockTab, val shown: Boolean)

/** The bottom bar's look: Standard (64 dp, each icon over its name) or Slim (48 dp, icons only; a hold shows the name). */
enum class DockStyle { STANDARD, SLIM }

enum class ThemeChoice { SYSTEM, LIGHT, DARK }

/** The Favourites page's tabs: the favourite songs, then the albums, artists, folders and playlists with a heart. */
enum class FavouritesTab { SONGS, ALBUMS, ARTISTS, FOLDERS, PLAYLISTS }

/** Settings > Suggestions, and what the user told suggestions about songs. */
data class SuggestionSettings(
    /** "Autoplay": when the queue ends, KJB keeps playing songs picked from your listening. */
    val autoplay: Boolean = true,
    /** "How adventurous": the mix of songs loved, rediscovered and new. */
    val adventure: Adventure = Adventure.MIX,
    /** "Show reasons": a line under each suggested song; the Suggested mark stays either way. */
    val showReasons: Boolean = true,
    /** The For you card at the top of Library; the For you page's menu turns it off and on. */
    val forYouCard: Boolean = true,
    /** The For you card's Hide: hidden until this moment (the next day), wall-clock millis; null while it shows. */
    val forYouHiddenUntil: Long? = null,
    /** "Never suggest this": songs left out of every suggestion and of Insights' From your plays, each with when it was said; they still play when picked. */
    val never: List<HeldSong> = emptyList(),
    /** "Not now": songs left out of suggestions until their [HeldSong.at]. */
    val notNow: List<HeldSong> = emptyList(),
    /** "Pause sound analysis" (KJB 4.2): the sound analysis neither downloads its models nor runs; what it did stays. */
    val soundPaused: Boolean = false,
    /** "Weekly mix" (KJB 4.2): a new mix of 30 songs once a week, on Library and in Playlists. */
    val weeklyMix: Boolean = true,
    /** "Mix day": the weekly mix is made on this day and stays all week. */
    val weeklyDay: DayOfWeek = DayOfWeek.MONDAY,
    /** "Tell me when it's ready": one quiet notification on the mix day; off unless the user turns it on. */
    val weeklyNotify: Boolean = false,
    /** The Weekly mix tile's Play and Hide: hidden until this moment (the next mix), wall-clock millis; null while it shows. */
    val weeklyHiddenUntil: Long? = null,
    /** Insights' From your plays; its Don't show again turns it off for good. */
    val fromPlaysCard: Boolean = true,
)

/**
 * A Camp's host defaults (spec 2.2), kept for the next Camp: who controls ([control]), whether members add songs
 * ([membersAdd]), "Send songs members don't have" ([autoSend]) and "Friends can keep the songs" ([membersKeep], fx14: off,
 * they get temporary copies). [lateMs]: "My speaker is late" per output (spec 2.4, by [app.lyrify.audio.OutputKey.id]), in
 * [LATE_MS]'s steps; an output not listed is 0. [keep]: this phone's last answer as a guest to "Keep this Camp's songs on
 * your phone?", the next join's default (fx14). [join]: who can join (cm1): Invite only, Ask to join or Free to join.
 * [reactionsSent]: how many times this phone sent each of [CAMP_REACTION_EMOJIS] (4.4, rx2), for the
 * picker's first row, and of [CAMP_HEART_EMOJIS] (4.5, social); never sent to anyone, kept in KJB's
 * backup like the other settings. [cleanWords]: "Clean words" (4.5, design 2.2), this phone's own: its picker offers the
 * clean lines, and a friend's swear line reads as its clean twin. [membersInvite]: "Friends can invite" (4.6, F1): a
 * member's ask for a friend of the host's sends the host's invite at once; off, the host chooses.
 */
data class CampSettings(
    val control: CampControl = CampControl.HOST,
    val membersAdd: Boolean = false,
    val autoSend: Boolean = true,
    val membersKeep: Boolean = true,
    val lateMs: Map<String, Int> = emptyMap(),
    val keep: Boolean = true,
    val join: CampJoin = CampJoin.INVITE,
    val reactionsSent: Map<String, Int> = emptyMap(),
    val cleanWords: Boolean = false,
    val membersInvite: Boolean = false,
) {
    companion object {
        /** "My speaker is late": 0 to 500 ms in 10 ms steps. */
        val LATE_MS: IntProgression = 0..500 step 10
    }
}

/** Settings > Huddle, and what Huddle's song files remember (4.2, spec 3.3 and 3.6). */
data class HuddleSettings(
    /** "Download received songs on Wi-Fi only" (item 111): off, so they come on any network. */
    val wifiOnly: Boolean = false,
    /** "Send only songs you are allowed to share." was shown, at the first song file sent (item 113). */
    val sendNoteSeen: Boolean = false,
    /**
     * Send to a friend's "Send the song file too", as last chosen: on at first, so a song sent is one the friend can play
     * (lead, 2026-11-28, after the owner's r5; spec 3.6 had it off).
     */
    val sendFile: Boolean = true,
    /**
     * "Song requests from friends" (item 140): Ask me (true) or Send automatically. Ask me at first, so a friend's "Get
     * <name>'s copy" waits for your Send (the owner, fx13; it was sent at once before).
     */
    val askFirst: Boolean = true,
    /**
     * "Songs friends send me": Listen first (the default), a song's file comes into the app's own folder, plays from its card
     * and goes 7 days after it came unless kept; Always keep, saved into the kjb folder at once; Ask before downloading, it
     * waits on the server for Download (fx13).
     */
    val received: ReceivedSongs = ReceivedSongs.LISTEN_FIRST,
    /** "Friends' open Camps" (cm1): a notification when a friend opens a Camp anyone can join; off, it shows in KJB only. */
    val openCamps: Boolean = false,
)

/** A song held out of suggestions: [song] by its path with its id hint, and [at] (since when, or until when). */
data class HeldSong(val song: SongRef, val at: Long)

/**
 * Suggestions' "How adventurous": the mix, which only you change. Familiar: mostly songs you love, a few rediscoveries,
 * rarely a new one; Mix (the default): about 1 suggestion in 3 a rediscovery or a new song; Discover: more of both.
 */
enum class Adventure { FAMILIAR, MIX, DISCOVER }

/** Settings > Huddle > "Songs friends send me" ([HuddleSettings.received]). */
enum class ReceivedSongs { LISTEN_FIRST, ALWAYS_KEEP, ASK_FIRST }

/**
 * Settings > Display > Widget (4.1.1, items 93, 116 and 119; the mockup the user chose, handoff/widget/preview-widget-v1.html,
 * style A): one look for every KJB widget on the home screen.
 */
data class WidgetSettings(
    /** "Theme": the cover's glow behind white words (the default, the owner's style A), as the phone is, or always light or dark. */
    val theme: WidgetTheme = WidgetTheme.ART,
    /** "Transparency" of the background, in percent: 0 is solid, 100 words and buttons only. */
    val transparency: Int = 0,
    /** "Show the cover": off gives the title more room. */
    val cover: Boolean = true,
    /** "Buttons": the optional ones shown on Advanced and Large ([WidgetControl.optional]); Simple keeps to its own. */
    val controls: Set<WidgetControl> = DEFAULT_CONTROLS,
) {
    companion object {
        val DEFAULT_CONTROLS: Set<WidgetControl> = setOf(WidgetControl.LOVE, WidgetControl.QUEUE, WidgetControl.ADD, WidgetControl.REWIND, WidgetControl.FORWARD)
    }
}

/** The widget's theme: Light and Dark are KJB's own colours with the cover's tint, From album art its glow behind white words. */
enum class WidgetTheme { LIGHT, DARK, SYSTEM, ART }

/**
 * The widget's buttons. Previous, Play (or Pause) and Next always show; the [optional] ones show when the user turns
 * them on ([WidgetSettings.controls]). Rewind and Forward jump by "Skip amounts".
 */
enum class WidgetControl(val optional: Boolean = true) { LOVE, QUEUE, ADD, SHUFFLE, REPEAT, REWIND, FORWARD, PREVIOUS(false), PLAY(false), NEXT(false) }

/**
 * The stored form of [Settings]: a JSON object with a version and one object per section, enums by name. Read leniently,
 * field by field: a key this version does not know is ignored, and a field missing, of another type, out of range or
 * naming an unknown choice reads as its default while the fields around it are read as stored. A section that is
 * missing or not an object reads as its defaults. Only text that is not a JSON object at all is not settings.
 * Version 2 put Playlists right after Songs in the Library tabs. Remember my place was written into every file, so a
 * value that was its version's default is no choice: Long songs before version 3, and All songs in version 3 (the
 * default in dev builds only, user feedback 2026-11-11, until Long songs came back: user, 2026-11-12). Such a value reads
 * as a missing one does (the default, Long songs), while the other values are kept; from version 4 every value is kept.
 * A file without a version reads as this version. A backup's settings are read the same way over the
 * phone's own ([decode]'s base), so what the backup does not carry stays as the phone has it. The sort keys, the song
 * pages' orders, the hidden songs and Display came later as new keys (features 2026-11-15), and "Artists with several
 * names" (3.1): a file without them reads as the defaults, a page order this version cannot use as that page's default.
 * The bottom bar, its style, Hide while scrolling and the tab Library opens on came in 3.1 as new keys too: a file
 * without them reads today's bar, Standard, never hiding, and Library on the first tab in its order. So did Settings'
 * open and closed sections, after 3.1.0: a file without them reads each section as at first. So did "Find similar
 * artists online" (3.2): a file without it reads it on. So did the period chips of Recently added, Recently played and
 * Most played (v4): a file without them opens each list as it was, Recently played on all time (a backup's on the
 * phone's chip, where it has one). So did a Camp's host defaults and "My speaker is late" (4.2): a file without them reads
 * the defaults. So did Huddle's song files (4.2): a file without them reads any network, the note unseen and the song
 * file sent. Version 5 made "Send the song file too" on by default: every file before wrote off, its default then, so off
 * there is no choice and reads as a missing one does (on for `settings.json`, the phone's own for a backup); from version
 * 5 off is kept. Version 6 made "Song requests from friends" Ask me by default (fx13) the same way: every file before wrote
 * Send automatically, so it reads as a missing one does; from version 6 Send automatically is kept. "Download songs friends
 * send me" came with it as a new key: a file without it reads on. Version 7 made it "Songs friends send me", Listen first by
 * default: before it, off reads as Ask before downloading and on, its default then and so no choice, as a missing one does.
 */
object SettingsJson {
    const val VERSION: Int = 7

    fun encode(settings: Settings): String = Json.encodeToString(
        JsonObject.serializer(),
        JsonObject(
            mapOf(
                "version" to JsonPrimitive(VERSION),
                "playback" to settings.playback.let {
                    obj(
                        "rememberPlace" to it.rememberPlace.name,
                        "headsetButtons" to it.headsetButtons,
                        "skipShortClips" to it.skipShortClips,
                        "countPlayAfterPercent" to it.countPlayAfterPercent,
                        "skipBackSeconds" to it.skipBackSeconds,
                        "skipForwardSeconds" to it.skipForwardSeconds,
                        "connectDevices" to JsonArray(it.connectDevices.map { device -> obj("id" to device.associationId, "name" to device.name) }),
                    )
                },
                "audio" to settings.audio.let { obj("levelling" to it.levelling.name, "crossfadeSeconds" to it.crossfadeSeconds) },
                "library" to settings.library.let {
                    JsonObject(
                        mapOf(
                            "tabs" to JsonArray(it.tabs.map { tab -> obj("tab" to tab.tab.name, "shown" to tab.shown) }),
                            "foldersToSkip" to JsonArray(it.foldersToSkip.map(::JsonPrimitive)),
                            "showFileNames" to JsonPrimitive(it.showFileNames),
                            "songSort" to JsonPrimitive(it.songSort.name),
                            "songReversed" to JsonPrimitive(it.songReversed),
                            "songFilter" to JsonPrimitive(it.songFilter.name),
                            "albumSort" to JsonPrimitive(it.albumSort.name),
                            "albumReversed" to JsonPrimitive(it.albumReversed),
                            "artistSort" to JsonPrimitive(it.artistSort.name),
                            "artistReversed" to JsonPrimitive(it.artistReversed),
                            "listSorts" to JsonObject(
                                it.listSorts.entries.associate { (list, sort) -> list.name to obj("key" to (sort.key?.name ?: OWN_ORDER), "reversed" to sort.reversed) },
                            ),
                            "listPeriods" to JsonObject(it.listPeriods.entries.associate { (list, period) -> list.name to JsonPrimitive(period.name) }),
                            "hiddenSongs" to JsonArray(it.hiddenSongs.map { song -> obj("path" to song.path, "id" to song.mediaStoreId?.let(::JsonPrimitive)).withoutNulls() }),
                            "leftOutOfInsights" to JsonArray(it.leftOutOfInsights.map { song -> obj("path" to song.path, "id" to song.mediaStoreId?.let(::JsonPrimitive)).withoutNulls() }),
                            "artistSplit" to it.artistSplit.let { split ->
                                obj("enabled" to split.enabled, "separators" to JsonArray(split.separators.map(::JsonPrimitive)), "exceptions" to JsonArray(split.exceptions.map(::JsonPrimitive)))
                            },
                            "opensOn" to (it.opensOn?.name?.let(::JsonPrimitive) ?: JsonNull),
                            "findSimilarOnline" to JsonPrimitive(it.findSimilarOnline),
                        ),
                    )
                },
                "lyrics" to settings.lyrics.let {
                    obj(
                        "showWhenLocked" to it.showWhenLocked,
                        "textSize" to it.textSize.name,
                        "textWeight" to it.textWeight.name,
                        "textAlign" to it.textAlign.name,
                    )
                },
                "playerUi" to settings.playerUi.let {
                    obj("showLyrics" to it.showLyrics, "flipHintShown" to it.flipHintShown, "recentQueueHintShown" to it.recentQueueHintShown)
                },
                "backup" to settings.backup.let { obj("automatic" to it.automatic, "folderUri" to it.folderUri, "made" to JsonArray(it.made.map(::JsonPrimitive))) },
                "advanced" to settings.advanced.let {
                    obj(
                        "gaplessPlayback" to it.gaplessPlayback,
                        "audioOffload" to it.audioOffload,
                        "notificationButtons" to it.notificationButtons.name,
                        "levellingBoostDb" to it.levellingBoostDb,
                        "keepAlbumsGapless" to it.keepAlbumsGapless,
                    )
                },
                "nav" to settings.nav.let {
                    obj(
                        "favouritesTab" to it.favouritesTab.name,
                        "setupDone" to it.setupDone,
                        "tourSeen" to it.tourSeen,
                        "whatsNewSeen" to it.whatsNewSeen,
                        "notificationsDenied" to it.notificationsDenied,
                        "notificationDenials" to it.notificationDenials,
                        "huddleNotificationsAsked" to it.huddleNotificationsAsked,
                        "settingsSections" to JsonObject(it.settingsSections.entries.associate { (section, open) -> section.name to JsonPrimitive(open) }),
                        "recapSeen" to it.recapSeen?.toString(),
                        "recapRead" to it.recapRead?.toString(),
                        "recapDue" to it.recapDue,
                    )
                },
                "display" to settings.display.let {
                    obj(
                        "theme" to it.theme.name,
                        "pureBlack" to it.pureBlack,
                        "dock" to JsonArray(it.dock.map { item -> obj("tab" to item.tab.name, "shown" to item.shown) }),
                        "dockStyle" to it.dockStyle.name,
                        "hideDockOnScroll" to it.hideDockOnScroll,
                    )
                },
                "widget" to settings.widget.let {
                    obj(
                        "theme" to it.theme.name,
                        "transparency" to it.transparency,
                        "cover" to it.cover,
                        "controls" to JsonArray(WidgetControl.entries.filter { control -> control in it.controls }.map { control -> JsonPrimitive(control.name) }),
                    )
                },
                "suggestions" to settings.suggestions.let {
                    obj(
                        "autoplay" to it.autoplay,
                        "adventure" to it.adventure.name,
                        "showReasons" to it.showReasons,
                        "forYouCard" to it.forYouCard,
                        "fromPlaysCard" to it.fromPlaysCard,
                        "soundPaused" to it.soundPaused,
                        "forYouHiddenUntil" to it.forYouHiddenUntil?.let(::JsonPrimitive),
                        "never" to JsonArray(it.never.map(::heldSong)),
                        "notNow" to JsonArray(it.notNow.map(::heldSong)),
                        "weeklyMix" to it.weeklyMix,
                        "weeklyDay" to it.weeklyDay.name,
                        "weeklyNotify" to it.weeklyNotify,
                        "weeklyHiddenUntil" to it.weeklyHiddenUntil?.let(::JsonPrimitive),
                    )
                },
                "camp" to settings.camp.let {
                    obj(
                        "control" to it.control.name,
                        "membersAdd" to it.membersAdd,
                        "autoSend" to it.autoSend,
                        "membersKeep" to it.membersKeep,
                        "lateMs" to JsonObject(it.lateMs.mapValues { (_, late) -> JsonPrimitive(late) }),
                        "keep" to it.keep,
                        "join" to it.join.name,
                        "reactionsSent" to JsonObject(it.reactionsSent.mapValues { (_, sent) -> JsonPrimitive(sent) }),
                        "cleanWords" to it.cleanWords,
                        "membersInvite" to it.membersInvite,
                    )
                },
                "huddle" to settings.huddle.let { obj("wifiOnly" to it.wifiOnly, "sendNoteSeen" to it.sendNoteSeen, "sendFile" to it.sendFile, "askFirst" to it.askFirst, "autoDownload" to (it.received != ReceivedSongs.ASK_FIRST), "received" to it.received.name, "openCamps" to it.openCamps) },
            ),
        ),
    )

    /**
     * The settings in [text]; null when it is not a JSON object at all. A field or section [text] does not carry, or
     * carries in a form this version can't use, reads as [base] has it: the defaults for `settings.json`, the phone's
     * own settings for a backup's.
     */
    fun decode(text: String, base: Settings = Settings()): Settings? {
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        val version = (root["version"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: VERSION
        val d = base
        return Settings(
            playback = root.section("playback")?.let {
                PlaybackSettings(
                    rememberPlace = rememberPlace(it, version, d.playback.rememberPlace),
                    headsetButtons = it.flag("headsetButtons", d.playback.headsetButtons),
                    skipShortClips = it.flag("skipShortClips", d.playback.skipShortClips),
                    countPlayAfterPercent = it.number("countPlayAfterPercent", d.playback.countPlayAfterPercent, PlaybackSettings.PLAY_SHARES::contains),
                    skipBackSeconds = it.number("skipBackSeconds", d.playback.skipBackSeconds, PlaybackSettings.SKIP_SECONDS::contains),
                    skipForwardSeconds = it.number("skipForwardSeconds", d.playback.skipForwardSeconds, PlaybackSettings.SKIP_SECONDS::contains),
                    connectDevices = (it["connectDevices"] as? JsonArray)?.let(::connectDevices) ?: d.playback.connectDevices,
                )
            } ?: d.playback,
            audio = root.section("audio")?.let {
                AudioSettings(
                    levelling = it.choice("levelling", d.audio.levelling),
                    crossfadeSeconds = it.number("crossfadeSeconds", d.audio.crossfadeSeconds, AudioSettings.CROSSFADE_SECONDS::contains),
                )
            } ?: d.audio,
            library = root.section("library")?.let {
                LibrarySettings(
                    tabs = (it["tabs"] as? JsonArray)?.let { stored -> tabs(stored, version) } ?: d.library.tabs,
                    foldersToSkip = (it["foldersToSkip"] as? JsonArray)?.mapNotNull { folder -> folder.text()?.takeIf(String::isNotBlank) }?.distinct() ?: d.library.foldersToSkip,
                    showFileNames = it.flag("showFileNames", d.library.showFileNames),
                    songSort = it.choice("songSort", d.library.songSort),
                    songReversed = it.flag("songReversed", d.library.songReversed),
                    songFilter = it.choice("songFilter", d.library.songFilter),
                    albumSort = it.choice("albumSort", d.library.albumSort),
                    albumReversed = it.flag("albumReversed", d.library.albumReversed),
                    artistSort = it.choice("artistSort", d.library.artistSort),
                    artistReversed = it.flag("artistReversed", d.library.artistReversed),
                    listSorts = (it["listSorts"] as? JsonObject)?.let(::listSorts) ?: d.library.listSorts,
                    // Before the chips Recently played showed all time: so it opens there, unless the phone has a chip.
                    listPeriods = (it["listPeriods"] as? JsonObject)?.let(::listPeriods) ?: (mapOf(SongList.RECENTLY_PLAYED to ListPeriod.ALL_TIME) + d.library.listPeriods),
                    hiddenSongs = (it["hiddenSongs"] as? JsonArray)?.let(::songs) ?: d.library.hiddenSongs,
                    leftOutOfInsights = (it["leftOutOfInsights"] as? JsonArray)?.let(::songs) ?: d.library.leftOutOfInsights,
                    artistSplit = (it["artistSplit"] as? JsonObject)?.let { split -> artistSplit(split, d.library.artistSplit) } ?: d.library.artistSplit,
                    opensOn = if ("opensOn" in it) it.choiceOrNull<LibraryTab>("opensOn") else d.library.opensOn,
                    findSimilarOnline = it.flag("findSimilarOnline", d.library.findSimilarOnline),
                )
            } ?: d.library,
            lyrics = root.section("lyrics")?.let {
                LyricsSettings(
                    showWhenLocked = it.flag("showWhenLocked", d.lyrics.showWhenLocked),
                    textSize = it.choice("textSize", d.lyrics.textSize),
                    textWeight = it.choice("textWeight", d.lyrics.textWeight),
                    textAlign = it.choice("textAlign", d.lyrics.textAlign),
                )
            } ?: d.lyrics,
            playerUi = root.section("playerUi")?.let {
                PlayerUiSettings(
                    showLyrics = it.flag("showLyrics", d.playerUi.showLyrics),
                    flipHintShown = it.flag("flipHintShown", d.playerUi.flipHintShown),
                    recentQueueHintShown = it.flag("recentQueueHintShown", d.playerUi.recentQueueHintShown),
                )
            } ?: d.playerUi,
            backup = root.section("backup")?.let {
                BackupSettings(
                    automatic = it.flag("automatic", d.backup.automatic),
                    folderUri = if ("folderUri" in it) it["folderUri"]?.text() else d.backup.folderUri,
                    made = (it["made"] as? JsonArray)?.mapNotNull { id -> id.text() }?.distinct() ?: d.backup.made,
                )
            } ?: d.backup,
            advanced = root.section("advanced")?.let {
                AdvancedSettings(
                    gaplessPlayback = it.flag("gaplessPlayback", d.advanced.gaplessPlayback),
                    audioOffload = it.flag("audioOffload", d.advanced.audioOffload),
                    notificationButtons = it.choice("notificationButtons", d.advanced.notificationButtons),
                    levellingBoostDb = it.number("levellingBoostDb", d.advanced.levellingBoostDb, AdvancedSettings.LEVELLING_BOOST_DB::contains),
                    keepAlbumsGapless = it.flag("keepAlbumsGapless", d.advanced.keepAlbumsGapless),
                )
            } ?: d.advanced,
            nav = root.section("nav")?.let {
                NavSettings(
                    favouritesTab = it.choice("favouritesTab", d.nav.favouritesTab),
                    setupDone = it.flag("setupDone", d.nav.setupDone),
                    tourSeen = it.flag("tourSeen", d.nav.tourSeen),
                    whatsNewSeen = it.number("whatsNewSeen", d.nav.whatsNewSeen) { code -> code >= 0 },
                    notificationsDenied = it.flag("notificationsDenied", d.nav.notificationsDenied),
                    notificationDenials = it.number("notificationDenials", d.nav.notificationDenials) { count -> count >= 0 },
                    huddleNotificationsAsked = it.flag("huddleNotificationsAsked", d.nav.huddleNotificationsAsked),
                    settingsSections = (it["settingsSections"] as? JsonObject)?.let(::settingsSections) ?: d.nav.settingsSections,
                    recapSeen = it["recapSeen"]?.text()?.let { month -> runCatching { YearMonth.parse(month) }.getOrNull() } ?: d.nav.recapSeen,
                    recapRead = it["recapRead"]?.text()?.let { month -> runCatching { YearMonth.parse(month) }.getOrNull() } ?: d.nav.recapRead,
                    recapDue = it.flag("recapDue", d.nav.recapDue),
                )
            } ?: d.nav,
            display = root.section("display")?.let {
                DisplaySettings(
                    theme = it.choice("theme", d.display.theme),
                    pureBlack = it.flag("pureBlack", d.display.pureBlack),
                    dock = (it["dock"] as? JsonArray)?.let(::dock) ?: d.display.dock,
                    dockStyle = it.choice("dockStyle", d.display.dockStyle),
                    hideDockOnScroll = it.flag("hideDockOnScroll", d.display.hideDockOnScroll),
                )
            } ?: d.display,
            suggestions = root.section("suggestions")?.let {
                SuggestionSettings(
                    autoplay = it.flag("autoplay", d.suggestions.autoplay),
                    adventure = it.choice("adventure", d.suggestions.adventure),
                    showReasons = it.flag("showReasons", d.suggestions.showReasons),
                    forYouCard = it.flag("forYouCard", d.suggestions.forYouCard),
                    fromPlaysCard = it.flag("fromPlaysCard", d.suggestions.fromPlaysCard),
                    soundPaused = it.flag("soundPaused", d.suggestions.soundPaused),
                    forYouHiddenUntil = (it["forYouHiddenUntil"] as? JsonPrimitive)?.takeUnless { at -> at.isString }?.longOrNull,
                    never = (it["never"] as? JsonArray)?.let(::heldSongs) ?: d.suggestions.never,
                    notNow = (it["notNow"] as? JsonArray)?.let(::heldSongs) ?: d.suggestions.notNow,
                    weeklyMix = it.flag("weeklyMix", d.suggestions.weeklyMix),
                    weeklyDay = it.choice("weeklyDay", d.suggestions.weeklyDay),
                    weeklyNotify = it.flag("weeklyNotify", d.suggestions.weeklyNotify),
                    weeklyHiddenUntil = (it["weeklyHiddenUntil"] as? JsonPrimitive)?.takeUnless { at -> at.isString }?.longOrNull,
                )
            } ?: d.suggestions,
            widget = root.section("widget")?.let {
                WidgetSettings(
                    theme = it.choice("theme", d.widget.theme),
                    transparency = it.number("transparency", d.widget.transparency) { percent -> percent in 0..100 },
                    cover = it.flag("cover", d.widget.cover),
                    controls = (it["controls"] as? JsonArray)?.let(::controls) ?: d.widget.controls,
                )
            } ?: d.widget,
            camp = root.section("camp")?.let {
                CampSettings(
                    control = it.choice("control", d.camp.control),
                    membersAdd = it.flag("membersAdd", d.camp.membersAdd),
                    autoSend = it.flag("autoSend", d.camp.autoSend),
                    membersKeep = it.flag("membersKeep", d.camp.membersKeep),
                    lateMs = (it["lateMs"] as? JsonObject)?.let(::lateMs) ?: d.camp.lateMs,
                    keep = it.flag("keep", d.camp.keep),
                    join = it.choice("join", d.camp.join),
                    reactionsSent = (it["reactionsSent"] as? JsonObject)?.let(::reactionsSent) ?: d.camp.reactionsSent,
                    cleanWords = it.flag("cleanWords", d.camp.cleanWords),
                    membersInvite = it.flag("membersInvite", d.camp.membersInvite),
                )
            } ?: d.camp,
            huddle = root.section("huddle")?.let {
                HuddleSettings(
                    wifiOnly = it.flag("wifiOnly", d.huddle.wifiOnly),
                    sendNoteSeen = it.flag("sendNoteSeen", d.huddle.sendNoteSeen),
                    sendFile = sendFile(it, version, d.huddle.sendFile),
                    askFirst = askFirst(it, version, d.huddle.askFirst),
                    received = received(it, d.huddle.received),
                    openCamps = it.flag("openCamps", d.huddle.openCamps),
                )
            } ?: d.huddle,
        )
    }

    /** The widget's buttons as stored: the optional ones this version knows, each once; the others are left out. */
    private fun controls(stored: JsonArray): Set<WidgetControl> =
        stored.mapNotNull { name -> WidgetControl.entries.firstOrNull { it.optional && it.name == name.text() } }.toSet()

    /** "My speaker is late" per output as stored: an output this version does not know, or a time off the slider's steps, is left out. */
    private fun lateMs(stored: JsonObject): Map<String, Int> = stored.entries.mapNotNull { (output, late) ->
        if (OutputKey.parse(output) == null) return@mapNotNull null
        output to ((late as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in CampSettings.LATE_MS } ?: return@mapNotNull null)
    }.toMap()

    /** How often each reaction or heart was sent as stored: an emoji this version does not have, or a count that is not one, is left out. */
    private fun reactionsSent(stored: JsonObject): Map<String, Int> = stored.entries.mapNotNull { (emoji, sent) ->
        if (emoji !in CAMP_REACTION_EMOJIS && emoji !in CAMP_HEART_EMOJIS) return@mapNotNull null
        emoji to ((sent as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 } ?: return@mapNotNull null)
    }.toMap()

    /**
     * The song pages' orders as stored, each page once: a page this version does not know, a key it does not know, an own
     * order on a page without one, or an entry without a key is left out, so the page opens in its default. The own order
     * is never reversed.
     */
    private fun listSorts(stored: JsonObject): Map<SongList, ListSort> = stored.entries.mapNotNull { (name, value) ->
        val list = SongList.entries.firstOrNull { it.name == name } ?: return@mapNotNull null
        val sort = value as? JsonObject ?: return@mapNotNull null
        val key = sort["key"]?.text() ?: return@mapNotNull null
        list to when (key) {
            OWN_ORDER -> ListSort.OWN.takeIf { list.own } ?: return@mapNotNull null
            else -> ListSort(SortSongs.entries.firstOrNull { it.name == key } ?: return@mapNotNull null, sort.flag("reversed", false))
        }
    }.toMap()

    /** The period chips as left, each list once: a list this version does not know or that has no chips, or a period it does not know, is left out. */
    private fun listPeriods(stored: JsonObject): Map<SongList, ListPeriod> = stored.entries.mapNotNull { (name, value) ->
        val list = SongList.entries.firstOrNull { it.name == name && it.period != null } ?: return@mapNotNull null
        list to (ListPeriod.entries.firstOrNull { it.name == value.text() } ?: return@mapNotNull null)
    }.toMap()

    /** Settings' sections as the user left them: a section this version does not know, or a choice not true or false, is left out. */
    private fun settingsSections(stored: JsonObject): Map<SettingsSection, Boolean> = stored.entries.mapNotNull { (name, open) ->
        val section = SettingsSection.entries.firstOrNull { it.name == name } ?: return@mapNotNull null
        section to ((open as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return@mapNotNull null)
    }.toMap()

    /**
     * Songs a setting keeps (Hidden songs, those left out of Insights) as stored, each by its path with MediaStore's id as
     * a hint (the library finds a song renamed or moved by it, as it finds a playlist's), the first entry of each path; a
     * bare path reads as one without an id.
     */
    private fun songs(stored: JsonArray): List<SongRef> = stored.mapNotNull { item ->
        val song = item as? JsonObject ?: return@mapNotNull item.text()?.takeIf(String::isNotBlank)?.let(::SongRef)
        val path = song["path"]?.text()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        SongRef(path, (song["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull)
    }.distinctBy { it.path }

    /** A song held out of suggestions as stored: its path, its id hint when known, and its time. */
    private fun heldSong(held: HeldSong): JsonObject = obj("path" to held.song.path, "id" to held.song.mediaStoreId?.let(::JsonPrimitive), "at" to JsonPrimitive(held.at)).withoutNulls()

    /** Songs held out of suggestions as stored, as [songs] reads them, and each with its time: one without is left out. */
    private fun heldSongs(stored: JsonArray): List<HeldSong> = stored.mapNotNull { item ->
        val held = item as? JsonObject ?: return@mapNotNull null
        val path = held["path"]?.text()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val at = (held["at"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return@mapNotNull null
        HeldSong(SongRef(path, (held["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull), at)
    }.distinctBy { it.song.path }

    /**
     * "Artists with several names" as stored: a list missing or not a list reads as [base]'s, an empty one is the user's
     * (nothing splits); its entries trimmed, each once in any case, only text.
     */
    private fun artistSplit(stored: JsonObject, base: ArtistSplit): ArtistSplit {
        fun names(key: String, default: List<String>): List<String> =
            (stored[key] as? JsonArray)?.mapNotNull { it.text()?.trim()?.takeIf(String::isNotEmpty) }?.distinctBy { it.lowercase() } ?: default
        return ArtistSplit(stored.flag("enabled", base.enabled), names("separators", base.separators), names("exceptions", base.exceptions))
    }

    /** A page's own order (an album's tracks, a playlist's custom order) as stored. */
    private const val OWN_ORDER: String = "OWN"

    /**
     * The stored tabs in their order: unknown and repeated ones dropped, a missing "shown" read as the tab's default, and
     * the tabs not stored (new in a later version) after them in their default order. A file of [version] 1 had Playlists
     * last by default: it moves right after Songs, shown or hidden as stored, the others in their stored order. The
     * defaults when none is shown.
     */
    private fun tabs(stored: JsonArray, version: Int): List<LibraryTabSetting> {
        val read = stored.mapNotNull { item ->
            val tab = item as? JsonObject ?: return@mapNotNull null
            val name = tab.choiceOrNull<LibraryTab>("tab") ?: return@mapNotNull null
            LibraryTabSetting(name, tab.flag("shown", LibrarySettings.DEFAULT_TABS.first { it.tab == name }.shown))
        }.distinctBy { it.tab }
        val all = (read + LibrarySettings.DEFAULT_TABS.filter { default -> read.none { it.tab == default.tab } })
            .let { if (read.none { it.tab == LibraryTab.BOOKS }) booksAfterFolders(it) else it }
            .let { if (version < PLAYLISTS_AFTER_SONGS) playlistsAfterSongs(it) else it }
        return if (all.any { it.shown }) all else LibrarySettings.DEFAULT_TABS
    }

    /**
     * The bottom bar as stored, every item once in its order: unknown and repeated ones dropped, a missing "shown" read as
     * the item's default, Library always on, and the items not stored (new in a later version) after them in their
     * default order. How many fit on the bar is the bar's own rule (ui/BottomBar.kt), so an item the phone can't offer
     * for a while keeps its place here.
     */
    private fun dock(stored: JsonArray): List<DockItemSetting> {
        val read = stored.mapNotNull { item ->
            val entry = item as? JsonObject ?: return@mapNotNull null
            val tab = entry.choiceOrNull<DockTab>("tab") ?: return@mapNotNull null
            DockItemSetting(tab, tab == DockTab.LIBRARY || entry.flag("shown", DisplaySettings.DEFAULT_DOCK.first { it.tab == tab }.shown))
        }.distinctBy { it.tab }
        return read + DisplaySettings.DEFAULT_DOCK.filter { default -> read.none { it.tab == default.tab } }
    }

    /** [tabs], every tab once, with Playlists moved right after Songs. */
    private fun playlistsAfterSongs(tabs: List<LibraryTabSetting>): List<LibraryTabSetting> {
        val playlists = tabs.first { it.tab == LibraryTab.PLAYLISTS }
        val others = tabs - playlists
        val at = others.indexOfFirst { it.tab == LibraryTab.SONGS } + 1
        return others.take(at) + playlists + others.drop(at)
    }

    /** [tabs], every tab once, with Books moved right after Folders: where a file from before Books had it comes. */
    private fun booksAfterFolders(tabs: List<LibraryTabSetting>): List<LibraryTabSetting> {
        val books = tabs.first { it.tab == LibraryTab.BOOKS }
        val others = tabs - books
        val at = others.indexOfFirst { it.tab == LibraryTab.FOLDERS } + 1
        return others.take(at) + books + others.drop(at)
    }

    /** The version from which Playlists follows Songs in the Library tabs. */
    private const val PLAYLISTS_AFTER_SONGS: Int = 2

    /** The version that made All songs the default of Remember my place, in dev builds only. */
    private const val ALL_SONGS_DEFAULT: Int = 3

    /** The version from which every value of Remember my place is the user's choice, Long songs the default again. */
    private const val LONG_SONGS_AGAIN: Int = 4

    /**
     * Remember my place as stored: the default of the file's [version] (Long songs before [ALL_SONGS_DEFAULT], All songs
     * until [LONG_SONGS_AGAIN]) was no choice, so it reads as [base] (today's default, Long songs, for `settings.json`;
     * the phone's own for a backup), as a missing one does.
     */
    private fun rememberPlace(playback: JsonObject, version: Int, base: RememberPlace): RememberPlace {
        val stored = playback.choice("rememberPlace", base)
        val written = when {
            version < ALL_SONGS_DEFAULT -> RememberPlace.LONG_SONGS
            version < LONG_SONGS_AGAIN -> RememberPlace.ALL_SONGS
            else -> null
        }
        return if (stored == written) base else stored
    }

    /** The version from which "Send the song file too" off is the user's choice, on the default. */
    private const val SEND_FILE_ON: Int = 5

    /**
     * "Send the song file too" as stored: before [SEND_FILE_ON] every file wrote off, its default then, so off there was no
     * choice and reads as [base] (today's default, on, for `settings.json`; the phone's own for a backup), as a missing one does.
     */
    private fun sendFile(huddle: JsonObject, version: Int, base: Boolean): Boolean {
        val stored = huddle.flag("sendFile", base)
        return if (version < SEND_FILE_ON && !stored) base else stored
    }

    /** The version from which "Song requests from friends" on Send automatically is the user's choice, Ask me the default. */
    private const val ASK_FIRST_ON: Int = 6

    /**
     * "Song requests from friends" as stored: before [ASK_FIRST_ON] every file wrote Send automatically (false), its default
     * then, so it was no choice and reads as [base] (today's default, Ask me, for `settings.json`; the phone's own for a
     * backup), as a missing one does.
     */
    private fun askFirst(huddle: JsonObject, version: Int, base: Boolean): Boolean {
        val stored = huddle.flag("askFirst", base)
        return if (version < ASK_FIRST_ON && !stored) base else stored
    }

    /**
     * "Songs friends send me" as stored; before version 7 it was "Download songs friends send me", whose off is Ask before
     * downloading, and whose on was its default, written into every file, so no choice: it reads as [base]. That one is
     * still written, for a KJB 4.6.0 put back or given a backup.
     */
    private fun received(huddle: JsonObject, base: ReceivedSongs): ReceivedSongs =
        huddle.choiceOrNull<ReceivedSongs>("received") ?: if (huddle.flag("autoDownload", true)) base else ReceivedSongs.ASK_FIRST

    /** The picked devices: entries with a whole positive id and a name, the first one of each id. */
    private fun connectDevices(stored: JsonArray): List<ConnectDevice> = stored.mapNotNull { item ->
        val device = item as? JsonObject ?: return@mapNotNull null
        val id = device.number("id", 0) { it > 0 }.takeIf { it > 0 } ?: return@mapNotNull null
        val name = device["name"]?.text()?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        ConnectDevice(id, name)
    }.distinctBy { it.associationId }

    private fun JsonObject.section(key: String): JsonObject? = this[key] as? JsonObject

    /** [this] without its null values: a hidden song without an id hint has no "id". */
    private fun JsonObject.withoutNulls(): JsonObject = JsonObject(filterValues { it !is JsonNull })

    private fun JsonObject.flag(key: String, default: Boolean): Boolean = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: default

    /** A whole number that [valid] accepts; [default] for anything else (a string, a fraction, out of range). */
    private fun JsonObject.number(key: String, default: Int, valid: (Int) -> Boolean): Int =
        (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf(valid) ?: default

    private inline fun <reified E : Enum<E>> JsonObject.choice(key: String, default: E): E = choiceOrNull<E>(key) ?: default

    /** The choice named at [key]; null without one this version knows. */
    private inline fun <reified E : Enum<E>> JsonObject.choiceOrNull(key: String): E? {
        val name = this[key]?.text() ?: return null
        return enumValues<E>().firstOrNull { it.name == name }
    }

    private fun JsonElement.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun obj(vararg fields: Pair<String, Any?>): JsonObject = JsonObject(
        fields.associate { (key, value) ->
            key to when (value) {
                null -> JsonNull
                is Boolean -> JsonPrimitive(value)
                is Int -> JsonPrimitive(value)
                is String -> JsonPrimitive(value)
                is JsonElement -> value
                else -> throw IllegalArgumentException("unsupported value for $key")
            }
        },
    )
}

/** Where the settings are kept: a DataStore file, `SettingsRepository` in :app and [OkioSettingsFiles] on the iPhone, in memory in tests. */
interface SettingsStore {
    /** The settings now and after every change; the defaults while the file cannot be read. */
    val settings: Flow<Settings>

    /** Stores [change] applied to the settings; false when it could not be written, and the settings stay as they were. */
    suspend fun update(change: (Settings) -> Settings): Boolean
}
