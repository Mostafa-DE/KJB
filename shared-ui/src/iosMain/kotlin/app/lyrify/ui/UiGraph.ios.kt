package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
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
import app.lyrify.huddle.NoSongFiles
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.FavouritesPort
import app.lyrify.library.LibraryState
import app.lyrify.library.NoFavourites
import app.lyrify.library.NoPlaylists
import app.lyrify.library.PlaylistStore
import app.lyrify.library.SongRef
import app.lyrify.lyrics.LocalTrack
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.settings.IosSettings
import app.lyrify.settings.SettingsStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import platform.UIKit.UIPasteboard

/** Its settings are kept ([IosSettings]); the rest is idle until the screens that ask the graph arrive (U2h, U3h, U4m). */
internal object IosUiGraph : UiGraph {
    /** None of the features design.md section 7 drops or leaves for later. */
    override val features: UiFeatures = UiFeatures(
        ai = false, downloads = false, tones = false, companion = false, startWhenConnected = false, widgets = false,
        lockLyrics = false, crossfade = false, tagEditing = false, coversTags = false, updates = false, trash = false,
        insights = false, huddle = false, photos = false, suggestions = false, lyricsLookup = false,
    )

    override suspend fun addFavourite(target: FavouriteTarget) = Unit

    override val settings: SettingsStore
        get() = IosSettings.store()

    override val library: StateFlow<LibraryState> = MutableStateFlow(LibraryState.Loading)

    override val playlists: PlaylistStore = NoPlaylists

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

    override val player: PlayerUiPort
        get() = error("No player on the iPhone's screens yet: IosUiGraph gets I3's engine at U3h (u-plan.md D4).")

    override val extras: PlayerExtras
        get() = error("No player on the iPhone's screens yet: IosUiGraph gets its extras with I3's engine at U3h (u-plan.md D4).")

    override val books: BookStore
        get() = error("No player on the iPhone's screens yet: IosUiGraph gets the books with I3's engine at U3h (u-plan.md D4).")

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

    /** Never asked: another app's song shows only in Android's Companion mode. */
    @Composable
    override fun rememberOtherAppIcon(packageName: String, size: Dp): ImageBitmap? = null

    /** Never asked: the iPhone has no suggestions (UiFeatures.suggestions off). */
    @Composable
    override fun rememberWhyThis(ui: PlayerUi): WhyThis = error("No suggestions on the iPhone: ask only while UiFeatures.suggestions is on.")

    /** Still words till U3f's f-4 lets them be selected: a line held goes straight back to the lines that follow the song. */
    @Composable
    override fun SelectableLyrics(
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
    ) {
        LaunchedEffect(held) { if (held != null) onDone?.invoke() }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding), verticalArrangement = Arrangement.spacedBy(gap)) {
            lines.forEach { Text(it, Modifier.fillMaxWidth(), style = style, textAlign = align, color = MaterialTheme.colorScheme.onSurface) }
        }
    }

    @Composable
    override fun rememberSongLyrics(path: String, entries: Map<String, LedgerEntry>, book: Boolean?): PanelLyrics? =
        error("No player on the iPhone's screens yet: IosUiGraph reads a song's lyrics from its files at U3h (u-plan.md D4).")

    /** Never asked: the iPhone looks no lyrics up (UiFeatures.lyricsLookup off). */
    @Composable
    override fun LyricsSearchSheet(track: LocalTrack, onDismiss: () -> Unit) = error("No Search myself on the iPhone: ask only while UiFeatures.lyricsLookup is on.")

    /** None till U3f's f-4 lets the lyrics' words be selected: nothing is quoted before. */
    @Composable
    override fun QuoteSheet(quote: Quote, onDismiss: () -> Unit) = Unit

    /** Never asked: the iPhone has no suggestions, so its Shuffle has no Smart shuffle ([PlayerUiPort.cycleShuffle]). */
    override suspend fun smartShuffleOneIn(): Int = error("No Smart shuffle on the iPhone: its player goes from Shuffle to Off.")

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

    @Composable
    override fun backdropReady(art: SongArt): Boolean = false
}
