@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalWithComputedDefaultOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import app.lyrify.audio.OutputKey
import app.lyrify.books.Book
import app.lyrify.books.BookStore
import app.lyrify.books.ChapterReader
import app.lyrify.books.noChapters
import app.lyrify.cast.Tv
import app.lyrify.cast.TvState
import app.lyrify.data.LedgerEntry
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.Deleted
import app.lyrify.library.FavouritesPort
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.search.LyricsSearch
import app.lyrify.library.search.RecentSearches
import app.lyrify.lyrics.LocalTrack
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.player.Undo
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.stats.InteractionsPort
import app.lyrify.stats.PlaysQuery
import kotlinx.coroutines.flow.StateFlow
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.Job
import kotlinx.datetime.YearMonth

/**
 * What a shared screen asks of the app, one member group per screen that needs it (lyrify-bench handoff/ios/u-plan.md,
 * D4): Android's AndroidUiGraph forwards to today's graphs; the iPhone's IosUiGraph answers for the screens it has and is idle for the rest.
 */
@HiddenFromObjC
interface UiGraph {
    /** The features this phone's KJB has of those a platform drops or leaves for later. */
    val features: UiFeatures

    /** The settings ([rememberSettings], [rememberSettingsStore], [rememberSettingsChange]). */
    val settings: SettingsStore

    /** The library as read, and the playlists and Favourites ([rememberLibraryUi], [rememberSongActions], [rememberDoubleTaps]). */
    val library: StateFlow<LibraryState>
    val playlists: PlaylistStore

    /** Each song's plays, and how many times the play log was written, for the lists sorted by plays ([rememberPlays]). */
    val plays: PlaysQuery
    val playsWritten: StateFlow<Int>

    /** Search: what was searched before, and the songs it finds by their lyrics. */
    val recentSearches: RecentSearches
    val lyricsSearch: LyricsSearch

    /** Has [lyricsSearch] read the lyrics that changed, soon: Search opened, or lyrics were written or removed. */
    fun refreshLyrics()

    /** What the user does besides playing, noted for Insights and Suggestions. */
    val interactions: InteractionsPort

    /** Favourites, for a song's heart ([rememberHeart]). */
    val favourites: FavouritesPort

    /** Huddle ([rememberHuddle]). */
    val huddle: Huddle

    /** The Camp ([rememberCamp]). */
    val camp: Camp

    /** The Camp log: whether a Camp's recap is here, and the recap (the Camp's ended card, CampRecap.kt). */
    val campLog: CampLog

    /** This library's matcher for friends' songs ([rememberCardMatcher]); null until the first is made. */
    val cardMatcher: StateFlow<CardMatcher?>

    /** Friends' song files ([FriendSongButton], the Camp's sheets, Huddle's sheets and Sent to you). */
    val songFiles: SongFilesPort

    /** Whether KJB on this phone plays a file with this [ending], without its dot: a friend's song that it can't play is not offered. */
    fun plays(ending: String): Boolean

    /** KJB's player (the Camp's sheets, Huddle's sheets and Sent to you). */
    val player: PlayerUiPort

    /** The player's extras: speeds, the part repeating, bookmarks and the sleep timer (PlayerChips.kt). */
    val extras: PlayerExtras

    /** The books: the Books tab, and the speed and the chapter of the one playing ([rememberBookSpeed], [rememberBookNow]). */
    val books: BookStore

    /** Reads [book]'s chapters into [books] when it is a single file whose own are not kept yet; asked by the Books tab, as the player asks for the one playing itself. */
    fun readChapters(book: Book)

    /** The books whose file could not be read for its chapters, by id, for the player's "No chapters" ([noChapters]). */
    val chaptersFailed: StateFlow<Set<String>>

    /** Whether a song's file has chapters, for its sheet's Mark as book. */
    val chapterReader: ChapterReader

    /** The output music plays on, for its own "My speaker is late" (Camp settings). */
    val output: StateFlow<OutputKey>

    /** What only the app of this phone does with a song; null where it does none of it (the iPhone), so no row of it is drawn ([offers]). */
    val songTools: SongTools?

    /**
     * Deletes songs from the phone for good, where it has no trash to move them to ([SongTools.rememberMoveToTrash]); null
     * where it has one. Its answer is null when a song changed since it was listed: then none is deleted.
     */
    val deleteSongs: (suspend (List<Song>) -> Deleted?)?

    /** The card of [month]'s recap, first on the tab Library opens on ([recapCard]): a slot till U4i, Android's `RecapStartCard`. */
    @Composable
    fun RecapCard(month: YearMonth, modifier: Modifier)

    /**
     * "2 may be the same" over the names of [tab] (Albums or Artists) while [UiFeatures.tagEditing] is on: Android's
     * NameEdits.kt, which stays in :app with Edit tags.
     */
    @Composable
    fun SameNamesLine(tab: LibraryTab, library: Library, modifier: Modifier)

    /**
     * Rename artist and Merge with… for artist [name]'s page, placed once on it: asked only while [UiFeatures.tagEditing] is
     * on, Android's NameEdits.kt as [SameNamesLine].
     */
    @Composable
    fun rememberArtistEdits(library: Library, name: String): ArtistEdits

    /** Covers & tags at the review of the album [song] is in: asked only while [UiFeatures.coversTags] is on. */
    fun openAlbumCoversTags(song: Song, nav: Navigator)

    /**
     * The icon of the app [packageName] at [size], for its song on the Now bar; null until it is drawn, and when the phone
     * does not show KJB that app. A slot (u-plan.md 8.1's Slots rule) asked only for another app's song: Android's is
     * CompanionNowScreen.kt's `rememberAppIcon`; the iPhone has none.
     */
    @Composable
    fun rememberOtherAppIcon(packageName: String, size: Dp): ImageBitmap?

    /**
     * Why this? of the song [ui] plays, with Keep this mood's drawer: placed where the player's chips are, asked only while
     * [UiFeatures.suggestions] is on. A slot (u-plan.md 8.1's Slots rule): Android's is SuggestionSheets.kt's, which stays
     * in :app with the suggestions.
     */
    @Composable
    fun rememberWhyThis(ui: PlayerUi): WhyThis

    /**
     * [lines] as one text to select words in, with Quote and Copy all lyrics ([StillLyrics], and [SyncedLyrics] once a line
     * is [held], only while [UiFeatures.selectLyrics] is on); [onDone] once a held line's text is done with. A slot (u-plan.md 8.1's Slots rule): Android's is
     * LyricsSelection.kt's SelectableLyrics, till U3f's f-4 moves it and drops this.
     */
    @Composable
    fun SelectableLyrics(
        lines: List<String>,
        style: TextStyle,
        align: TextAlign,
        gap: Dp,
        padding: PaddingValues,
        ui: PlayerUi,
        entry: LedgerEntry?,
        quote: MutableState<Quote?>,
        enabled: Boolean,
        fade: Boolean,
        held: HeldLine?,
        onDone: (() -> Unit)?,
    )

    /**
     * The lyrics of the song at [path] as the views show them ([songLyrics]), read when shown: null while they are read, and
     * while it is not known whether it is a [book]. [entries]: the ledger's. Android's is LyricsViews.kt's, with a Camp's
     * song files and the lyrics LRCLIB has.
     */
    @Composable
    fun rememberSongLyrics(path: String, entries: Map<String, LedgerEntry>, book: Boolean?): PanelLyrics?

    /**
     * What the song at [path] can share of its lyrics ([lyricsShare]), again as its ledger [entry] changes; null while read
     * and for a song without any. A slot (u-plan.md 8.1's Slots rule): Android's is Share.kt's; the iPhone shares none yet.
     */
    @Composable
    fun rememberLyricsShare(path: String, entry: LedgerEntry?): LyricsShare?

    /** Opens the phone's share sheet with [song]'s lyrics, as text or as their `.lrc` ([file]): asked only for what [rememberLyricsShare] gave. */
    suspend fun shareLyrics(song: Song, title: String, entry: LedgerEntry?, file: Boolean): Shared

    /**
     * "Search myself" for [track], a song without lyrics; asked only while [UiFeatures.lyricsLookup] is on. A slot
     * (u-plan.md 8.1's Slots rule): Android's is LyricsViews.kt's, which stays in :app with LRCLIB.
     */
    @Composable
    fun LyricsSearchSheet(track: LocalTrack, onDismiss: () -> Unit)

    /**
     * Quote's card for the words selected in the lyrics ([SelectableLyrics]). A slot (u-plan.md 8.1's Slots rule): Android's
     * is LyricsSelection.kt's, till U3f's f-4 moves it and drops this.
     */
    @Composable
    fun QuoteSheet(quote: Quote, onDismiss: () -> Unit)

    /**
     * A queue's suggestions (QueueScreens.kt), asked only while [UiFeatures.suggestions] is on: why [item] came into
     * [queue], null while it is read, when nothing stood out or with reasons off, and the cards of Smart shuffle and Autoplay.
     * Slots (u-plan.md 8.1's Slots rule): Android's are SuggestionSheets.kt's, which stays in :app with the suggestions.
     */
    @Composable
    fun rememberReason(queue: Queue, item: QueueItem): String?

    @Composable
    fun SmartShuffleCard()

    @Composable
    fun AutoplayCard(queue: Queue)

    /** Autoplay's message as its first song comes on after the queue's end, kept by the shell ([rememberOwnNow]); a slot as [AutoplayCard]. */
    @Composable
    fun AutoplayMessage(ui: PlayerUi?)

    /**
     * About one song in how many Smart shuffle now makes a suggestion, for its message; asked only as Shuffle turns to it
     * ([PlayerUiPort.cycleShuffle]).
     */
    suspend fun smartShuffleOneIn(): Int

    /**
     * The recap the month owes, as the tabs lead with it, once read ([LibraryHead]): asked only while
     * [UiFeatures.insights] is on; a slot till U4i.
     */
    @Composable
    fun rememberRecapDue(settings: Settings): State<RecapDue?>

    /** Built for you, first on Songs: asked only while [UiFeatures.suggestions] is on, as the two lines; slots till U4j. */
    @Composable
    fun BuiltForYouShelf(ui: LibraryUi)

    /** The line under Weekly mix in Playlists: its songs and its day; "" while it is worked out. */
    @Composable
    fun rememberWeeklyLine(library: Library, settings: SuggestionSettings): String

    /** The line under On Repeat in Playlists; "" while it is worked out. */
    @Composable
    fun rememberOnRepeatLine(library: Library): String

    /**
     * Export all and Import, the rows of Playlists' "⋯", each closing the menu: placed on the page, not in the menu, so the
     * phone's dialogs find it once the menu has closed. Asked only while [UiFeatures.backupFiles] is on; a slot till U4k.
     */
    @Composable
    fun rememberPlaylistFileRows(): @Composable (close: () -> Unit) -> Unit

    /** Export, a row of a playlist's "⋯", closing the menu: placed and asked as [rememberPlaylistFileRows], a slot till U4k. */
    @Composable
    fun rememberPlaylistExportRow(): @Composable (playlist: Playlist, close: () -> Unit) -> Unit

    /** While the songs are read, nothing; when they cannot be, why, and what this phone's user can do about it. */
    @Composable
    fun LibraryUnavailable(state: LibraryState, modifier: Modifier)

    /** Song info of the song at [path] opened from the player, for what the user looks at. */
    fun songOpened(path: String)

    /** "Play on": the phone's own output picker (the phone, Bluetooth speakers and headphones); false when none opened. */
    fun playOn(): Boolean

    /**
     * The system's own button that opens its output picker, on a phone where nothing else opens it (the iPhone): the whole
     * "Play on" tile, in the tile's colour and with its name. Null where a tap on KJB's tile opens it ([playOn]).
     */
    val outputButton: (@Composable (Modifier, Color) -> Unit)?

    /** The music on a TV; null on a phone that plays on none, whose screens then show no trace of it. */
    val tv: StateFlow<Tv?>

    /** The picture of the sign for a TV as [state] has it, in [tint]: Google's own, which its terms ask for. */
    @Composable
    fun TvIcon(state: TvState, tint: Color)

    /** Opens the phone's own list of TVs, or on a TV its controls, with the way back; [onFailed] when that can't be shown for Google's side. */
    fun pickTv(onFailed: () -> Unit)

    /** "Is this the song?" answered for a friend's [song] and the copy at [path] here: kept for good (item 142). */
    fun answerDownload(song: CardSong, path: String, yes: Boolean)

    /** Whether the phone's network is Wi-Fi or another unmetered one. */
    val unmetered: StateFlow<Boolean>

    /**
     * KJB in front for Huddle's notifications ([HuddleHost], from start to stop): friends' cards, invites and asks to join
     * your Camp show in KJB, not as notifications, until the job is cancelled. Does nothing on the iPhone, whose Huddle graph
     * follows the front itself.
     */
    fun huddleInFront(): Job

    /**
     * Whether the phone itself has not yet asked to let KJB notify, whatever KJB's asked mark says ([HuddleHost]): the
     * iPhone's settings come back from an iCloud backup with the mark of a phone that asked. Android keeps its mark alone.
     */
    suspend fun noticesUndecided(): Boolean

    /** Whether the phone's settings keep KJB from notifying, which the iPhone's Settings say; Android does not ask. */
    suspend fun noticesRefused(): Boolean

    /** Asks the phone, once called, to let KJB notify ([HuddleHost]'s first friend) when it does not yet; nothing when it does. */
    @Composable
    fun rememberNoticeAsk(): () -> Unit

    /** The phone's share sheet ([InviteTicketSheet]'s Share link). */
    val shareSheet: ShareSheet

    /**
     * [text] on the clipboard under [label] ([InviteTicketSheet]'s Copy link); true when the phone itself says it copied,
     * so the screen says nothing more.
     */
    fun copyText(label: String, text: String): Boolean
}

/** A read of the month's recap ([UiGraph.rememberRecapDue]): the [month] whose card is due, null for none. */
@HiddenFromObjC
data class RecapDue(val month: YearMonth?)

/** The phone's share sheet (u-plan.md section 3): it grows a member per screen that shares. */
@HiddenFromObjC
interface ShareSheet {
    /** Opens the sheet with [text] for any chat app; false when it could not open. */
    fun shareText(text: String): Boolean

    /**
     * Opens the sheet with [songs]' files, each found again now; [title]: a song's name, where the phone's sheet shows one
     * beside the file's. How it went is the caller's to say ([say]).
     */
    suspend fun shareSongs(songs: List<Song>, title: (Song) -> String): Shared
}

/** What [UiGraph.rememberArtistEdits] placed: [rename] opens the dialog, [merge] the sheet. */
@HiddenFromObjC
interface ArtistEdits {
    fun rename()

    fun merge()
}

/** The sheet [UiGraph.rememberWhyThis] placed: [open] opens it, only while the song is known; [lost]: "Not feeling it?", after early skips. */
@HiddenFromObjC
interface WhyThis {
    val lost: Boolean

    fun open()
}

/**
 * The features one platform drops or leaves for later (handoff/ios/design.md section 7, u-plan.md D5 and 8.1), all on for
 * Android; no defaults, so each graph chooses every new one. A row of a feature that is off is not drawn, never greyed.
 */
@HiddenFromObjC
data class UiFeatures(
    val ai: Boolean,
    val downloads: Boolean,
    val tones: Boolean,
    val companion: Boolean,
    val startWhenConnected: Boolean,
    val widgets: Boolean,
    val lockLyrics: Boolean,
    val crossfade: Boolean,
    val tagEditing: Boolean,
    val coversTags: Boolean,
    val updates: Boolean,
    val trash: Boolean,
    val insights: Boolean,
    val huddle: Boolean,
    val photos: Boolean,
    /** A Camp to start or join. */
    val camp: Boolean,
    /** Send a friend a song, an album or a playlist from its own sheet, or a song picked from the library. */
    val sendSongs: Boolean,
    /** Get a friend's copy of a song not here, and Settings' Wi-Fi only, Download songs and Song requests: on where [UiGraph.songFiles] is the process's own. */
    val songFiles: Boolean,
    /** Play a friend's song or card and the player it opens, and Playlists' Queues row. */
    val player: Boolean,
    /** KJB keeps each song's plays: the sorts by Play count and Last played, and Playlists' Most played, Recently played and Not played. */
    val playCounts: Boolean,
    /** Search finds songs by their lyrics; off, it asks [UiGraph.lyricsSearch] nothing: off on the iPhone till its lyrics index (I4f). */
    val lyricsSearch: Boolean,
    /** The song sheet, Add to (a header's Add all with it) and a selection's verbs. */
    val songSheets: Boolean,
    /** KJB hears what other music apps play; without it, its songs are the KJB folder's, and the song picker lists the library. */
    val otherPlayers: Boolean,
    val suggestions: Boolean,
    /** Books: Library's tab and the bar's, and Mark as book in a folder's menu. */
    val books: Boolean,
    /** New playlist, whose dialog is the song sheets' ([songSheets]): the two go on together. */
    val newPlaylists: Boolean,
    /** Playlists written to files and read from them, and KJB's backups with the Huddle page's Backup passphrase: off on the iPhone till U4k. */
    val backupFiles: Boolean,
    /** What only Android's player does to the sound: Volume levelling, its boost and the Gapless playback switch. Off on the iPhone in release 1. */
    val playerSound: Boolean,
    /** Android's media service: what a headset's presses do, the notification's buttons and audio offload; iOS does its own. */
    val mediaService: Boolean,
    /** What Android asks the user to turn on in the phone's settings: notification access, All files access, no battery limits. */
    val phoneAccess: Boolean,
    /** Crash reports kept on the phone: off on the iPhone in release 1, where nothing writes them (u-plan.md). */
    val crashReports: Boolean,
    /** LRCLIB asked for lyrics, and KJB writing them: Search myself, Make synced and Edit timing, the Songs tab's Show, and Welcome's sentence on it. */
    val lyricsLookup: Boolean,
    /** A hold on the lyrics selects their words, with Quote and Copy all lyrics ([UiGraph.SelectableLyrics]): off on the iPhone till U3f's f-4. */
    val selectLyrics: Boolean,
    /** KJB's equalizer, a row of the player's "⋯". */
    val equalizer: Boolean,
    /** "Play on" in the player's "⋯" ([UiGraph.playOn], [UiGraph.outputButton]). */
    val outputPicker: Boolean,
    /** A friend's message wakes KJB, which fetches it by itself; off, the phone shows every wake-up, whatever Settings says of friends' open Camps, and KJB's notification extension says what came. */
    val wakesItself: Boolean,
    /** The Tools tab with Settings in it, and Hide and Hide folder, whose way back is there. */
    val tools: Boolean,
    /** This phone can play on a TV at all, whatever [UiGraph.tv] is now: Welcome's sentence on it, and What's new's card. */
    val casting: Boolean,
    /** Google Cast TVs are among those: Welcome says what Google's library tells Google, and What's new names them. */
    val googleTvs: Boolean,
) {
    /** Whether the bottom bar may hold [tab] at all: Downloads, Insights, Books and Tools only where their features are. */
    fun offers(tab: DockTab): Boolean = when (tab) {
        DockTab.DOWNLOADS -> downloads
        DockTab.INSIGHTS -> insights
        DockTab.BOOKS -> books
        DockTab.TOOLS -> tools
        else -> true
    }

    /** Whether Library may have [tab] at all: Books only where its feature is. */
    fun offers(tab: LibraryTab): Boolean = tab != LibraryTab.BOOKS || books

    /** Whether the player's "⋯" ([playerMenuRows]) or a song's sheet ([sheetRows], which asks for [coversTags] itself) may have [row] at all: only where its feature is, and for a row the song sheets open, where they are ([songSheets]). */
    fun offers(row: SheetRow): Boolean = when (row) {
        SheetRow.ADD_TO, SheetRow.SONG_INFO -> songSheets
        SheetRow.SEND -> songSheets && sendSongs
        SheetRow.MORE_LIKE, SheetRow.KEEP_MOOD, SheetRow.NOT_NOW, SheetRow.NEVER, SheetRow.WHY -> suggestions
        SheetRow.PLAY_ON -> outputPicker
        SheetRow.EQUALIZER -> equalizer
        SheetRow.TONE, SheetRow.CUT -> songSheets && tones
        SheetRow.MOVE_TO_TRASH -> songSheets && trash
        SheetRow.LYRICS -> lyricsLookup
        SheetRow.EDIT_TAGS -> tagEditing
        SheetRow.BOOK -> books
        SheetRow.HIDE -> tools
        SheetRow.SHARE, SheetRow.ALBUM, SheetRow.ARTIST, SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.BOOKMARKS,
        SheetRow.FAVOURITE, SheetRow.PLAY_NEXT, SheetRow.COVERS_TAGS, SheetRow.REMOVE_FROM_QUEUE, SheetRow.REMOVE_FROM_PLAYLIST,
        -> true
    }
}

/**
 * The screens' graph: the app's ([uiGraph]) unless a provider gives another (a test's fake, a shell's own). Computed at
 * each read: staticCompositionLocalOf keeps its first default for the process, which would pin the first app start's
 * graph (each Robolectric test starts the app again) and hide a setter gone missing.
 */
@HiddenFromObjC
val LocalUiGraph = staticCompositionLocalWithComputedDefaultOf<UiGraph> { uiGraph }

/**
 * The app's [UiGraph], set once at start before anything is drawn: Android's Lyrify.onCreate, the iPhone's
 * MainViewController (u-plan.md D4). Read before that, it fails, so a missing setter never shows an idle screen.
 */
@HiddenFromObjC
var uiGraph: UiGraph
    get() = appGraph ?: error("No UiGraph: set uiGraph at app start, before the first composition (the Application's onCreate, MainViewController).")
    set(value) {
        appGraph = value
    }

internal var appGraph: UiGraph? = null

/**
 * What the song sheets ([SongSheetsHost]) open that is still in :app (u-plan.md 8.1's Slots rule). A member leaves this
 * once both phones have it.
 */
@HiddenFromObjC
interface SongTools {
    /**
     * Move to trash once the user said yes to KJB's own dialog ([SongTrashDialog]): asks the phone for its songs, null when
     * one left the library meanwhile, `onActed` as it asks, and says what stopped it.
     */
    @Composable
    fun rememberMoveToTrash(): (songs: List<Song>?, onActed: () -> Unit) -> Unit

    /** [song]'s plays as Song info shows them; null while they load. */
    @Composable
    fun rememberSongPlays(song: SongRef): PlaysInfo?

    /** A song's lyrics, their status and what to do about them. */
    @Composable
    fun LyricsSheet(entry: LedgerEntry?, song: Song?, onPickLyrics: () -> Unit, onDismiss: () -> Unit)

    /** The Tone editor for [song], and the cutter; [onSaved] with the message to show. */
    @Composable
    fun ToneEditorFor(song: Song, entry: LedgerEntry?, onSaved: (Toast) -> Unit, onClose: () -> Unit)

    @Composable
    fun CutEditorFor(song: Song, onSaved: (Toast) -> Unit, onClose: () -> Unit)

    /** Why this? for [song], from a list of suggestions ([place]) or as [item] of [queue]; [onHold] with Not now or Never. */
    @Composable
    fun WhySheet(song: Song, place: SheetPlace.Suggestion?, queue: Queue?, item: QueueItem?, onDismiss: () -> Unit, onHold: (never: Boolean) -> Unit)

    /** Not now or [never] on [song], said in [toasts] with an Undo that takes back [taken] too (the song taken out of its queue). */
    suspend fun hold(toasts: ToastState, song: SongRef, never: Boolean, taken: Undo?)

    /** Covers & tags from [song]'s own sheet: as [UiGraph.openAlbumCoversTags], with [song] ticked. */
    fun openSongCoversTags(song: Song, nav: Navigator)
}

/**
 * Whether a song's sheets and the player's "⋯" have [row]: its feature is on and, for a row the app's own tools answer, they
 * are here ([UiGraph.songTools]). Without a trash, Move to trash's row deletes ([UiGraph.deleteSongs]).
 */
fun UiGraph.offers(row: SheetRow): Boolean = if (row == SheetRow.MOVE_TO_TRASH && deleteSongs != null) features.songSheets else features.offers(row) && when (row) {
    SheetRow.LYRICS, SheetRow.TONE, SheetRow.CUT, SheetRow.COVERS_TAGS, SheetRow.MOVE_TO_TRASH, SheetRow.NOT_NOW, SheetRow.NEVER, SheetRow.WHY -> songTools != null
    SheetRow.ADD_TO, SheetRow.SHARE, SheetRow.SEND, SheetRow.FAVOURITE, SheetRow.ALBUM, SheetRow.ARTIST, SheetRow.MORE_LIKE, SheetRow.PLAY_NEXT, SheetRow.KEEP_MOOD,
    SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.BOOKMARKS, SheetRow.PLAY_ON, SheetRow.EQUALIZER,
    SheetRow.SONG_INFO, SheetRow.EDIT_TAGS, SheetRow.BOOK, SheetRow.REMOVE_FROM_QUEUE, SheetRow.REMOVE_FROM_PLAYLIST, SheetRow.HIDE,
    -> true
}
