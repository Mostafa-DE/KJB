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
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.huddle.NoSongFiles
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.FavouritesPort
import app.lyrify.library.LibraryState
import app.lyrify.library.NoFavourites
import app.lyrify.library.PlaylistsState
import app.lyrify.library.SongRef
import app.lyrify.player.CampPicked
import app.lyrify.player.NoPlayback
import app.lyrify.player.PlaybackCommands
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIPasteboard
import platform.UIKit.UIWindowScene
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** Huddle from the process's graph ([IosHuddleGraph.graph]) with its idle Camp; the rest idle until U2h-b, U3h, U4m. */
internal object IosUiGraph : UiGraph {
    /** None of the features design.md section 7 drops or leaves for later. */
    override val features: UiFeatures = UiFeatures(
        ai = false, downloads = false, tones = false, companion = false, startWhenConnected = false, widgets = false,
        lockLyrics = false, crossfade = false, tagEditing = false, coversTags = false, updates = false, trash = false,
        insights = false, huddle = true, photos = false, camp = false, sendSongs = false,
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

    override val huddle: Huddle get() = IosHuddleGraph.graph().huddle

    override val camp: Camp get() = IosHuddleGraph.graph().camp

    override val campLog: CampLog get() = IosHuddleGraph.graph().history

    override val cardMatcher: StateFlow<CardMatcher?> = MutableStateFlow(null)

    override val songFiles: SongFilesPort = NoSongFiles

    override val unmetered: StateFlow<Boolean> = MutableStateFlow(false)

    /** None till I5's notices: nothing to keep quiet. */
    override fun huddleInFront(): Job = Job()

    /** iOS's own answer: an iPhone restored from an iCloud backup brings KJB's asked mark without having been asked. */
    override suspend fun noticesUndecided(): Boolean = suspendCoroutine { done ->
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            done.resume(settings?.authorizationStatus == UNAuthorizationStatusNotDetermined)
        }
    }

    /** Nothing plays until U3h brings I3's engine: no song, no queue, and nothing a Camp waits on. */
    override val player: PlayerUiPort = object : PlayerUiPort, PlaybackCommands by NoPlayback {
        override val ui: StateFlow<PlayerUi?> = MutableStateFlow(null)

        override val book: StateFlow<QueueBook> = MutableStateFlow(QueueBook())

        override val campPick: StateFlow<CampPicked?> = MutableStateFlow(null)

        override fun picked(play: Boolean): CampPicked? = null

        override fun campPickAhead(note: String?, ahead: suspend (List<SongRef>) -> Unit) = Unit

        override fun ownCopy() = Unit

        override fun next() = Unit

        override fun playAlong(song: SongRef, positionMs: Long, source: QueueSource) = Unit

        override fun saveAsPlaylist(songs: List<SongRef>, name: String, done: (String?) -> Unit) = done(null)
    }

    override val output: StateFlow<OutputKey> = MutableStateFlow(OutputKey.SPEAKER)

    /** Never asked: no app trash on the iPhone (UiFeatures.trash off) till U4c, so it draws nothing. */
    @Composable
    override fun rememberTrashSheets(onActed: () -> Unit): TrashSheets = NoTrashSheets

    private object NoTrashSheets : TrashSheets {
        override val open: Boolean = false

        override fun show(songs: List<SongRef>) = Unit
    }

    /** None till U4b moves the song picker: UiFeatures.sendSongs keeps every way to it off the iPhone. */
    @Composable
    override fun SongPicker(ledger: LedgerState, onDismiss: () -> Unit, onPick: (path: String) -> Unit) = Unit

    /** None till U2h-b: no card matcher on the iPhone, so no download is asked about; U2h-b keeps the answer. */
    override fun answerDownload(song: CardSong, path: String, yes: Boolean) = Unit

    /** UIActivityViewController over the key window's top screen; false without a window, and Share link says so. */
    override val shareSheet: ShareSheet = object : ShareSheet {
        override fun shareText(text: String): Boolean {
            val window = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>().firstNotNullOfOrNull { it.keyWindow } ?: return false
            var top = window.rootViewController ?: return false
            while (true) top = top.presentedViewController ?: break
            top.presentViewController(UIActivityViewController(listOf(text), null), animated = true, completion = null)
            return true
        }
    }

    /** The iPhone says nothing as it copies, so the screen says Link copied: UIPasteboard's setter reports no failure. */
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
