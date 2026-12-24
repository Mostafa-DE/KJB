package app.lyrify.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Dp
import app.lyrify.Lyrify
import app.lyrify.audio.LiveEq
import app.lyrify.audio.OutputKey
import app.lyrify.books.BookStore
import app.lyrify.books.BooksGraph
import app.lyrify.data.LedgerState
import app.lyrify.downloads.Downloads
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.LibraryGraph
import app.lyrify.library.FavouritesPort
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistStore
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.settings.SettingsStore
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.Target
import app.lyrify.stats.TargetKind
import app.lyrify.suggestions.SuggestionsGraph
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/** [UiGraph] on Android: each member forwards to the graphs its screen read before it moved, so what they own stays. */
class AndroidUiGraph(
    private val context: Context,
    // Unread: other branches still pass it. It goes once the U3 and U4 lanes have landed.
    resources: Resources,
    private val toasts: ToastState,
) : UiGraph {
    override val features: UiFeatures = UiFeatures(
        ai = true, downloads = true, tones = true, companion = true, startWhenConnected = true, widgets = true,
        lockLyrics = true, crossfade = true, tagEditing = true, coversTags = true, updates = true, trash = true, insights = true,
        huddle = true, photos = true, suggestions = true,
    )

    override suspend fun addFavourite(target: FavouriteTarget) {
        val playlists = LibraryGraph.playlists(context)
        val now = playlists.state.first()
        val library = (LibraryGraph.repository(context).state.value as? LibraryState.Ready)?.library
        toasts.say(SongActions(Lyrify.playback(context), playlists).addFavourite(target, now, library))
    }

    // Read at each use, as the screens did: no store is made before a screen asks for it.
    override val settings: SettingsStore get() = Lyrify.settings(context)

    override val library: StateFlow<LibraryState> get() = LibraryGraph.repository(context).state

    override val playlists: PlaylistStore get() = LibraryGraph.playlists(context)

    override val favourites: FavouritesPort get() = LibraryGraph.favourites(context)

    override val huddle: Huddle get() = HuddleGraph.huddle(context)

    override val camp: Camp get() = HuddleGraph.camp(context)

    override val campLog: CampLog get() = HuddleGraph.campLog(context)

    override val cardMatcher: StateFlow<CardMatcher?> get() = HuddleGraph.matcher(context)

    override val songFiles: SongFilesPort get() = HuddleGraph.files(context)

    override val unmetered: StateFlow<Boolean> get() = HuddleGraph.unmetered

    override fun huddleInFront(): Job = HuddleGraph.push(context).inFront()

    override val player: PlayerUiPort get() = PlayerGraph.connection(context)

    override val extras: PlayerExtras get() = PlayerGraph.extras(context)

    override val books: BookStore get() = BooksGraph.store(context)

    override val output: StateFlow<OutputKey> get() = LiveEq.of(context.applicationContext).output

    @Composable
    override fun rememberTrashSheets(onActed: () -> Unit): TrashSheets {
        val sheets = rememberSongSheets()
        rememberLibraryUi()?.let { SongSheetsHost(sheets, it, onActed = onActed) }
        return remember(sheets) {
            object : TrashSheets {
                override val open: Boolean get() = sheets.open != null

                override fun show(songs: List<SongRef>) = sheets.show(OpenSheet.Trash(songs))
            }
        }
    }

    @Composable
    override fun SongPicker(ledger: LedgerState, onDismiss: () -> Unit, onPick: (path: String) -> Unit) = SongPickerScreen(ledger, onDismiss) { onPick(it.path) }

    @Composable
    override fun rememberOtherAppIcon(packageName: String, size: Dp): ImageBitmap? = rememberAppIcon(packageName, size)

    @Composable
    override fun rememberWhyThis(ui: PlayerUi): WhyThis = app.lyrify.ui.rememberWhyThis(ui)

    override suspend fun smartShuffleOneIn(): Int = SuggestionsGraph.suggestions(context).mix().oneIn

    @Composable
    override fun SongSheetsHost(sheets: SongSheets) = app.lyrify.ui.SongSheetsHost(sheets)

    override fun songOpened(path: String) = StatsGraph.interactions(context).opened(Target(TargetKind.SONG, path))

    override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String) = toasts.say(context.resources, shareSongs(context, songs, title))

    /** On Android 14 and later the system's switcher; before, the settings panel for media output, else Bluetooth settings. No Cast library. */
    override fun playOn(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && MediaRouter2.getInstance(context).showSystemOutputSwitcher()) return true
        val panel = Intent(MEDIA_OUTPUT_PANEL).putExtra(MEDIA_OUTPUT_PACKAGE, context.packageName)
        return listOf(panel, Intent(Settings.ACTION_BLUETOOTH_SETTINGS)).any { intent ->
            try {
                context.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
    }

    override fun answerDownload(song: CardSong, path: String, yes: Boolean) = Downloads.answer(context, song, path, yes)

    override val shareSheet: ShareSheet = object : ShareSheet {
        override fun shareText(text: String): Boolean = shareMessage(context, text) == Shared.Opened
    }

    override fun copyText(label: String, text: String): Boolean {
        copy(context.applicationContext, label, text)
        // Android 13 and later say so themselves.
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }
}

/** The settings panel for media output on Android 11 to 13 (what AndroidX's output switcher opens there). */
private const val MEDIA_OUTPUT_PANEL: String = "com.android.settings.panel.action.MEDIA_OUTPUT"
private const val MEDIA_OUTPUT_PACKAGE: String = "com.android.settings.panel.extra.PACKAGE_NAME"
