@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.staticCompositionLocalWithComputedDefaultOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import app.lyrify.audio.OutputKey
import app.lyrify.books.BookStore
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.FavouritesPort
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistStore
import app.lyrify.library.SongRef
import app.lyrify.lyrics.LocalTrack
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.settings.DockTab
import app.lyrify.settings.SettingsStore
import kotlinx.coroutines.flow.StateFlow
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.Job

/**
 * What a shared screen asks of the app, one member group per screen that needs it (lyrify-bench handoff/ios/u-plan.md,
 * D4): Android's AndroidUiGraph forwards to today's graphs; the iPhone's IosUiGraph is idle until its screens come.
 */
@HiddenFromObjC
interface UiGraph {
    /** A double tap's favourite ([rememberDoubleTaps]): adds it and says so, Undo included. */
    suspend fun addFavourite(target: FavouriteTarget)

    /** The features this phone's KJB has of those a platform drops or leaves for later. */
    val features: UiFeatures

    /** The settings ([rememberSettings], [rememberSettingsStore], [rememberSettingsChange]). */
    val settings: SettingsStore

    /** The library as read, and the playlists and Favourites ([rememberLibraryUi], [rememberSongActions]). */
    val library: StateFlow<LibraryState>
    val playlists: PlaylistStore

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

    /** KJB's player (the Camp's sheets, Huddle's sheets and Sent to you). */
    val player: PlayerUiPort

    /** The player's extras: speeds, the part repeating, bookmarks and the sleep timer (PlayerChips.kt). */
    val extras: PlayerExtras

    /** The books, for the speed of the one playing ([rememberBookSpeed]). */
    val books: BookStore

    /** The output music plays on, for its own "My speaker is late" (Camp settings). */
    val output: StateFlow<OutputKey>

    /**
     * Move to trash's sheets, placed once where a screen asks for them (the Camp's Delete mine); [onActed] once one went
     * ahead. Asked only while [UiFeatures.trash] is on (u-plan.md 8.1's Slots rule): Android's are SongSheetsHost.kt's, till
     * U4c moves them and drops this.
     */
    @Composable
    fun rememberTrashSheets(onActed: () -> Unit): TrashSheets

    /**
     * The song picker, full screen, for a song to send a friend (Huddle's Send <name> a song); [onPick] gets the song's
     * path. A slot (u-plan.md 8.1's Slots rule): Android's is TonesScreen.kt's SongPickerScreen, till U4b moves it and
     * drops this; the iPhone draws none.
     */
    @Composable
    fun SongPicker(ledger: LedgerState, onDismiss: () -> Unit, onPick: (path: String) -> Unit)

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
     * is [held]); [onDone] once a held line's text is done with. A slot (u-plan.md 8.1's Slots rule): Android's is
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
     * About one song in how many Smart shuffle now makes a suggestion, for its message; asked only as Shuffle turns to it
     * ([PlayerUiPort.cycleShuffle]).
     */
    suspend fun smartShuffleOneIn(): Int

    /** "Is this the song?" answered for a friend's [song] and the copy at [path] here: kept for good (item 142). */
    fun answerDownload(song: CardSong, path: String, yes: Boolean)

    /** Whether the phone's network is Wi-Fi or another unmetered one. */
    val unmetered: StateFlow<Boolean>

    /**
     * KJB in front for Huddle's notifications ([HuddleHost], from start to stop): friends' cards and invites show in KJB,
     * not as notifications, until the job is cancelled.
     */
    fun huddleInFront(): Job

    /** The phone's share sheet ([InviteTicketSheet]'s Share link). */
    val shareSheet: ShareSheet

    /**
     * [text] on the clipboard under [label] ([InviteTicketSheet]'s Copy link); true when the phone itself says it copied,
     * so the screen says nothing more.
     */
    fun copyText(label: String, text: String): Boolean
}

/** The phone's share sheet (u-plan.md section 3): it grows a member per screen that shares. */
@HiddenFromObjC
interface ShareSheet {
    /** Opens the sheet with [text] for any chat app; false when it could not open. */
    fun shareText(text: String): Boolean
}

/** The trash sheets [UiGraph.rememberTrashSheets] placed: [open] while one shows; [show] asks to move [songs] to the trash. */
@HiddenFromObjC
interface TrashSheets {
    val open: Boolean

    fun show(songs: List<SongRef>)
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
    val suggestions: Boolean,
    /** LRCLIB asked for lyrics, and KJB writing them: Search myself, Make synced and Edit timing. */
    val lyricsLookup: Boolean,
) {
    /** Whether the bottom bar may hold [tab] at all: Downloads and Insights only where their features are. */
    fun offers(tab: DockTab): Boolean = when (tab) {
        DockTab.DOWNLOADS -> downloads
        DockTab.INSIGHTS -> insights
        else -> true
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
