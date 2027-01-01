package app.lyrify.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.drawable.AnimationDrawable
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings as SystemSettings
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.mediarouter.R as MediaRouterR
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.audio.LiveEq
import app.lyrify.audio.OutputKey
import app.lyrify.books.Book
import app.lyrify.books.BookStore
import app.lyrify.books.BooksGraph
import app.lyrify.books.ChapterReader
import app.lyrify.books.Media3Chapters
import app.lyrify.cast.GoogleTv
import app.lyrify.cast.PhoneTvs
import app.lyrify.cast.Tv
import app.lyrify.cast.TvGraph
import app.lyrify.cast.TvState
import app.lyrify.cast.canCast
import app.lyrify.data.LedgerEntry
import app.lyrify.downloads.Downloads
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.Deleted
import app.lyrify.library.FavouritesPort
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.search.LyricsSearch
import app.lyrify.library.search.RecentSearches
import app.lyrify.library.search.SearchGraph
import app.lyrify.lyrics.LocalTrack
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.player.Undo
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.stats.InteractionsPort
import app.lyrify.stats.PlaysQuery
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.Target
import app.lyrify.stats.TargetKind
import app.lyrify.suggestions.SuggestionsGraph
import app.lyrify.tags.NameKind
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.YearMonth
import kotlinx.datetime.toJavaYearMonth

/** [UiGraph] on Android: each member forwards to the graphs its screen read before it moved, so what they own stays. */
class AndroidUiGraph(
    private val context: Context,
    // Both unread: other branches still pass them. They go once the U3 and U4 lanes have landed.
    resources: Resources,
    toasts: ToastState,
) : UiGraph {
    // Made at its first use: Google Play services are not asked for as the app starts.
    override val features: UiFeatures by lazy {
        UiFeatures(
            ai = true, downloads = true, tones = true, companion = true, startWhenConnected = true, widgets = true,
            lockLyrics = true, crossfade = true, tagEditing = true, coversTags = true, updates = true, trash = true, insights = true,
            huddle = true, photos = true, camp = true, sendSongs = true, songFiles = true, player = true, playCounts = true, lyricsSearch = true, otherPlayers = true, songSheets = true, suggestions = true,
            books = true, newPlaylists = true, backupFiles = true, playerSound = true, mediaService = true, phoneAccess = true, crashReports = true,
            lyricsLookup = true, selectLyrics = true, equalizer = true, outputPicker = true, wakesItself = true, tools = true, casting = true, googleTvs = canCast(context),
        )
    }

    // Read at each use, as the screens did: no store is made before a screen asks for it.
    override val settings: SettingsStore get() = Lyrify.settings(context)

    override val library: StateFlow<LibraryState> get() = LibraryGraph.repository(context).state

    override val playlists: PlaylistStore get() = LibraryGraph.playlists(context)

    override val plays: PlaysQuery get() = Lyrify.plays(context)

    override val playsWritten: StateFlow<Int> get() = StatsGraph.counter(context).written

    override val recentSearches: RecentSearches get() = SearchGraph.recent(context)

    override val lyricsSearch: LyricsSearch get() = SearchGraph.lyrics(context)

    override fun refreshLyrics() = SearchGraph.refreshLyrics()

    override val interactions: InteractionsPort get() = StatsGraph.interactions(context)

    override val favourites: FavouritesPort get() = LibraryGraph.favourites(context)

    override val huddle: Huddle get() = HuddleGraph.huddle(context)

    override val camp: Camp get() = HuddleGraph.camp(context)

    override val campLog: CampLog get() = HuddleGraph.campLog(context)

    override val cardMatcher: StateFlow<CardMatcher?> get() = HuddleGraph.matcher(context)

    override val songFiles: SongFilesPort get() = HuddleGraph.files(context)

    override fun plays(ending: String): Boolean = true

    override val unmetered: StateFlow<Boolean> get() = HuddleGraph.unmetered

    override fun huddleInFront(): Job = HuddleGraph.push(context).inFront()

    override suspend fun noticesUndecided(): Boolean = false

    override suspend fun noticesRefused(): Boolean = false

    @Composable
    override fun rememberNoticeAsk(): () -> Unit = app.lyrify.ui.rememberNoticeAsk()

    override val player: PlayerUiPort get() = PlayerGraph.connection(context)

    override val extras: PlayerExtras get() = PlayerGraph.extras(context)

    override val books: BookStore get() = BooksGraph.store(context)

    override fun readChapters(book: Book) = BooksGraph.chapters(context).ensure(book)

    override val chaptersFailed: StateFlow<Set<String>> get() = BooksGraph.chapters(context).failed

    override val chapterReader: ChapterReader get() = Media3Chapters(context)

    override val output: StateFlow<OutputKey> get() = LiveEq.of(context.applicationContext).output

    /** None: Move to trash ([SongTools.rememberMoveToTrash]). */
    override val deleteSongs: (suspend (List<Song>) -> Deleted?)? = null

    override val songTools: SongTools = object : SongTools {
        @Composable
        override fun rememberMoveToTrash(): (songs: List<Song>?, onActed: () -> Unit) -> Unit = app.lyrify.ui.rememberMoveToTrash()

        @Composable
        override fun rememberSongPlays(song: SongRef): PlaysInfo? = songPlaysInfo(song)

        @Composable
        override fun LyricsSheet(entry: LedgerEntry?, song: Song?, onPickLyrics: () -> Unit, onDismiss: () -> Unit) = app.lyrify.ui.LyricsSheet(entry, song, onPickLyrics, onDismiss)

        @Composable
        override fun ToneEditorFor(song: Song, entry: LedgerEntry?, onSaved: (Toast) -> Unit, onClose: () -> Unit) {
            val resources = LocalResources.current
            app.lyrify.ui.ToneEditorFor(song, entry, onSaved = { onSaved(messageToast(R.string.tones_saved_as, resources.getString(R.string.tones_saved_as, it.name))) }, onClose)
        }

        @Composable
        override fun CutEditorFor(song: Song, onSaved: (Toast) -> Unit, onClose: () -> Unit) {
            val resources = LocalResources.current
            app.lyrify.ui.CutEditorFor(song, onSaved = { saved ->
                val words = if (saved.tagged) R.string.cut_saved else R.string.cut_saved_untagged
                onSaved(messageToast(words, resources.getString(words, saved.file.name, saved.file.parentFile?.name.orEmpty())))
            }, onClose)
        }

        @Composable
        override fun WhySheet(song: Song, place: SheetPlace.Suggestion?, queue: Queue?, item: QueueItem?, onDismiss: () -> Unit, onHold: (never: Boolean) -> Unit) = app.lyrify.ui.WhySheet(song, place, queue, item, onDismiss, onHold = onHold)

        override suspend fun hold(toasts: ToastState, song: SongRef, never: Boolean, taken: Undo?) = toasts.hold(context, SuggestionsGraph.suggestions(context), song, never, taken)

        override fun openSongCoversTags(song: Song, nav: Navigator) = openCoversTags(song, nav)
    }

    @Composable
    override fun RecapCard(month: YearMonth, modifier: Modifier) = RecapStartCard(month.toJavaYearMonth(), modifier)

    @Composable
    override fun SameNamesLine(tab: LibraryTab, library: Library, modifier: Modifier) =
        app.lyrify.ui.SameNamesLine(if (tab == LibraryTab.ALBUMS) NameKind.ALBUM else NameKind.ARTIST, library, modifier)

    @Composable
    override fun rememberArtistEdits(library: Library, name: String): ArtistEdits {
        ArtistEditHost(library, name)
        return remember(name) {
            object : ArtistEdits {
                override fun rename() = openRename(name)

                override fun merge() = openMerge(name)
            }
        }
    }

    override fun openAlbumCoversTags(song: Song, nav: Navigator) = openCoversTagsForAlbum(song, nav)

    @Composable
    override fun rememberOtherAppIcon(packageName: String, size: Dp): ImageBitmap? = rememberAppIcon(packageName, size)

    @Composable
    override fun rememberWhyThis(ui: PlayerUi): WhyThis = app.lyrify.ui.rememberWhyThis(ui)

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
    ) = app.lyrify.ui.SelectableLyrics(lines, style, align, gap, padding, ui, entry, quote, enabled, fade, held, onDone)

    @Composable
    override fun rememberSongLyrics(path: String, entries: Map<String, LedgerEntry>, book: Boolean?): PanelLyrics? = app.lyrify.ui.rememberSongLyrics(path, entries, book)

    @Composable
    override fun rememberLyricsShare(path: String, entry: LedgerEntry?): LyricsShare? = app.lyrify.ui.rememberLyricsShare(path, entry)

    override suspend fun shareLyrics(song: Song, title: String, entry: LedgerEntry?, file: Boolean): Shared =
        if (file) shareLyricsFile(context, song, title) else shareLyricsText(context, song, title, entry)

    @Composable
    override fun LyricsSearchSheet(track: LocalTrack, onDismiss: () -> Unit) = app.lyrify.ui.LyricsSearchSheet(track, onDismiss)

    @Composable
    override fun QuoteSheet(quote: Quote, onDismiss: () -> Unit) = app.lyrify.ui.QuoteSheet(quote, onDismiss)

    @Composable
    override fun rememberReason(queue: Queue, item: QueueItem): String? = app.lyrify.ui.rememberReason(queue, item)

    @Composable
    override fun SmartShuffleCard() = app.lyrify.ui.SmartShuffleCard()

    @Composable
    override fun AutoplayCard(queue: Queue) = app.lyrify.ui.AutoplayCard(queue)

    @Composable
    override fun AutoplayMessage(ui: PlayerUi?) = app.lyrify.ui.AutoplayMessage(ui)

    override suspend fun smartShuffleOneIn(): Int = SuggestionsGraph.suggestions(context).mix().oneIn

    override fun songOpened(path: String) = StatsGraph.interactions(context).opened(Target(TargetKind.SONG, path))

    /** On Android 14 and later the system's switcher; before, the settings panel for media output, else Bluetooth settings. No Cast library. */
    override fun playOn(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && MediaRouter2.getInstance(context).showSystemOutputSwitcher()) return true
        val panel = Intent(MEDIA_OUTPUT_PANEL).putExtra(MEDIA_OUTPUT_PACKAGE, context.packageName)
        return listOf(panel, Intent(SystemSettings.ACTION_BLUETOOTH_SETTINGS)).any { intent ->
            try {
                context.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
    }

    override val outputButton: (@Composable (Modifier, Color) -> Unit)? = null

    override val tv: StateFlow<Tv?> get() = TvGraph.tv

    @Composable
    override fun TvIcon(state: TvState, tint: Color) {
        val reduced = LocalReducedMotion.current
        AndroidView(::ImageView, Modifier.size(24.dp)) { view ->
            // Google's own, for its sign may look no other way; the connecting one moves by itself once started.
            view.setImageResource(
                when (state) {
                    is TvState.Phone -> MediaRouterR.drawable.ic_mr_button_disconnected_dark
                    is TvState.Connecting -> MediaRouterR.drawable.mr_button_connecting_dark
                    is TvState.On, is TvState.Lost -> MediaRouterR.drawable.ic_mr_button_connected_30_dark
                },
            )
            view.imageTintList = ColorStateList.valueOf(tint.toArgb())
            if (!reduced) (view.drawable as? AnimationDrawable)?.start()
        }
    }

    override fun pickTv(onFailed: () -> Unit) {
        // Only MainActivity's screens have the sign.
        val activity = context as? ComponentActivity ?: return
        val dark = themeVariant(StartCopy.read(activity), activity.resources.configuration.isNightModeActive).dark
        activity.lifecycleScope.launch {
            val tvs = PhoneTvs.of(activity)
            if (tvs.open(activity, dark) || GoogleTv.of(activity)?.pick(activity, dark) == true) return@launch
            // KJB's own list has no Stop for the Cast TV that the music is on.
            if (TvGraph.tv.value?.state?.value?.onPhone == false) onFailed() else tvs.open(activity, dark, alone = true)
        }
    }

    @Composable
    override fun rememberRecapDue(settings: Settings): State<RecapDue?> = app.lyrify.ui.rememberRecapDue(settings)

    @Composable
    override fun BuiltForYouShelf(ui: LibraryUi) = app.lyrify.ui.BuiltForYouShelf(ui)

    @Composable
    override fun rememberWeeklyLine(library: Library, settings: SuggestionSettings): String = weeklyLine(rememberWeekly(library, settings))

    @Composable
    override fun rememberOnRepeatLine(library: Library): String = onRepeatLine(rememberOnRepeat(library))

    @Composable
    override fun rememberPlaylistFileRows(): @Composable (close: () -> Unit) -> Unit {
        val m3u = rememberM3uActions()
        return { close -> PlaylistsM3uRows(m3u, close) }
    }

    @Composable
    override fun rememberPlaylistExportRow(): @Composable (playlist: Playlist, close: () -> Unit) -> Unit {
        val m3u = rememberM3uActions()
        return { playlist, close -> PlaylistExportRow(m3u, playlist, close) }
    }

    @Composable
    override fun LibraryUnavailable(state: LibraryState, modifier: Modifier) = app.lyrify.ui.LibraryUnavailable(state, modifier)

    override fun answerDownload(song: CardSong, path: String, yes: Boolean) = Downloads.answer(context, song, path, yes)

    override val shareSheet: ShareSheet = object : ShareSheet {
        override fun shareText(text: String): Boolean = shareMessage(context, text) == Shared.Opened

        override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String): Shared = shareSongs(context, songs, title)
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
