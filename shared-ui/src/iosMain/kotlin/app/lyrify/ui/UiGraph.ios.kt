package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.lyrify.audio.OutputKey
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.NoSongFiles
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.FavouritesPort
import app.lyrify.library.LibraryState
import app.lyrify.library.NoFavourites
import app.lyrify.library.PlaylistsState
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerUiPort
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import platform.UIKit.UIPasteboard
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** Idle until the screens that ask the graph arrive (U2h, U3h, U4m). */
internal object IosUiGraph : UiGraph {
    /** None of the features design.md section 7 drops or leaves for later. */
    override val features: UiFeatures = UiFeatures(
        ai = false, downloads = false, tones = false, companion = false, startWhenConnected = false, widgets = false,
        lockLyrics = false, crossfade = false, tagEditing = false, coversTags = false, updates = false, trash = false,
        insights = false, huddle = false, photos = false, camp = false, sendSongs = false,
    )

    override suspend fun addFavourite(target: FavouriteTarget) = Unit

    /** The defaults, and nothing stored until U2h: a change is taken quietly, so no "Couldn't save" is said for it. */
    override val settings: SettingsStore = object : SettingsStore {
        override val settings: Flow<Settings> = flowOf(Settings())

        override suspend fun update(change: (Settings) -> Settings): Boolean = true
    }

    override val library: StateFlow<LibraryState> = MutableStateFlow(LibraryState.Loading)

    override val playlists: Flow<PlaylistsState> = flowOf(PlaylistsState())

    override val favourites: FavouritesPort = NoFavourites

    override val huddle: Huddle
        get() = error("No Huddle on the iPhone's screens yet: IosUiGraph gets I2c's Huddle at U2h (u-plan.md D4).")

    override val camp: Camp
        get() = error("No Camp on the iPhone's screens yet: IosUiGraph gets I2c's Camp at U2h (u-plan.md D4).")

    override val campLog: CampLog
        get() = error("No Camp log on the iPhone's screens yet: IosUiGraph gets I2c's at U2h (u-plan.md D4).")

    override val cardMatcher: StateFlow<CardMatcher?> = MutableStateFlow(null)

    override val songFiles: SongFilesPort = NoSongFiles

    override val unmetered: StateFlow<Boolean> = MutableStateFlow(false)

    /** None till U2h: Huddle is off on the iPhone, so nothing to keep quiet. */
    override fun huddleInFront(): Job = Job()

    /** iOS's own answer: an iPhone restored from an iCloud backup brings KJB's asked mark without having been asked. */
    override suspend fun noticesUndecided(): Boolean = suspendCoroutine { done ->
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            done.resume(settings?.authorizationStatus == UNAuthorizationStatusNotDetermined)
        }
    }

    override val player: PlayerUiPort
        get() = error("No player on the iPhone's screens yet: IosUiGraph gets I3's engine at U3h (u-plan.md D4).")

    override val output: StateFlow<OutputKey> = MutableStateFlow(OutputKey.SPEAKER)

    /** Never asked: no app trash on the iPhone (UiFeatures.trash off) till U4c, so it draws nothing. */
    @Composable
    override fun rememberTrashSheets(onActed: () -> Unit): TrashSheets = NoTrashSheets

    private object NoTrashSheets : TrashSheets {
        override val open: Boolean = false

        override fun show(songs: List<SongRef>) = Unit
    }

    /** None till U4b moves the song picker: Huddle is off on the iPhone. */
    @Composable
    override fun SongPicker(ledger: LedgerState, onDismiss: () -> Unit, onPick: (path: String) -> Unit) = Unit

    /** None till U2h: Huddle is off on the iPhone; U2h keeps the answer for the iPhone's matcher. */
    override fun answerDownload(song: CardSong, path: String, yes: Boolean) = Unit

    /** None until U2h/I2d brings UIActivityViewController (u-plan.md D4): Share link says it could not share. */
    override val shareSheet: ShareSheet = object : ShareSheet {
        override fun shareText(text: String): Boolean = false
    }

    /**
     * The iPhone says nothing as it copies, so the screen does. UIPasteboard's setter reports no failure, so the screen
     * says Link copied after any write; Huddle is off on the iPhone, and U2h owns the iPhone's copy feedback.
     */
    override fun copyText(label: String, text: String): Boolean {
        UIPasteboard.generalPasteboard.string = text
        return false
    }
}

/** The iPhone's covers until I4's artwork loader: none, so every song shows the default cover. */
internal object IosCovers : CoverPort {
    override val versions: StateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())

    @Composable
    override fun Cover(model: Any, at: CoverAt, modifier: Modifier) = Unit
}
