@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.runtime.staticCompositionLocalWithComputedDefaultOf
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.FavouritesPort
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.settings.DockTab
import app.lyrify.settings.SettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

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

    /** The library as read, and the playlists and Favourites ([rememberLibraryUi]). */
    val library: StateFlow<LibraryState>
    val playlists: Flow<PlaylistsState>

    /** Favourites, for a song's heart ([rememberHeart]). */
    val favourites: FavouritesPort

    /** Huddle ([rememberHuddle]). */
    val huddle: Huddle

    /** The Camp ([rememberCamp]). */
    val camp: Camp

    /** This library's matcher for friends' songs ([rememberCardMatcher]); null until the first is made. */
    val cardMatcher: StateFlow<CardMatcher?>

    /** Friends' song files ([FriendSongButton]). */
    val songFiles: SongFilesPort

    /** Whether the phone's network is Wi-Fi or another unmetered one. */
    val unmetered: StateFlow<Boolean>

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
