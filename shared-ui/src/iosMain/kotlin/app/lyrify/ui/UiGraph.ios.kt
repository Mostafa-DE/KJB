package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.lyrify.audio.OutputKey
import app.lyrify.books.Book
import app.lyrify.books.BookNow
import app.lyrify.books.BookStore
import app.lyrify.data.LedgerEntry
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.huddle.NoSongFiles
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.FavouritesPort
import app.lyrify.library.FolderSource
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.IosPlaylists
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.search.IosSearch
import app.lyrify.library.search.LyricsSearch
import app.lyrify.library.search.NoLyricsSearch
import app.lyrify.library.search.RecentSearches
import app.lyrify.lyrics.EmbeddedLyrics
import app.lyrify.lyrics.LocalTrack
import app.lyrify.player.CampPicked
import app.lyrify.player.NoPlayback
import app.lyrify.player.PlaybackCommands
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.ShuffleStep
import app.lyrify.player.Undo
import app.lyrify.settings.IosSettings
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lib_unreadable_title
import app.lyrify.stats.InteractionsPort
import app.lyrify.stats.NoInteractions
import app.lyrify.stats.NoPlays
import app.lyrify.stats.PlaysQuery
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.datetime.YearMonth
import okio.Path
import org.jetbrains.compose.resources.stringResource
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIPasteboard
import platform.UIKit.UIViewController
import platform.UIKit.UIWindowScene
import platform.UIKit.popoverPresentationController
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatus
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_sync
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * Huddle from the process's graph ([IosHuddleGraph.graph]) with its idle Camp, the songs in KJB's folder
 * ([IosLibraryGraph.graph]), its settings kept ([IosSettings]) and its playlists and Favourites ([IosPlaylists]); the
 * rest idle until U3h.
 */
internal object IosUiGraph : UiGraph {
    /** None of the features design.md section 7 drops or leaves for later. */
    override val features: UiFeatures = UiFeatures(
        ai = false, downloads = false, tones = false, companion = false, startWhenConnected = false, widgets = false,
        lockLyrics = false, crossfade = false, tagEditing = false, coversTags = false, updates = false, trash = false,
        insights = false, huddle = true, photos = true, camp = false, sendSongs = false, songFiles = false, player = false, playCounts = false, lyricsSearch = false, otherPlayers = false, songSheets = false, suggestions = false,
        books = false, newPlaylists = false, backupFiles = false, mediaService = false, phoneAccess = false, crashReports = false,
        lyricsLookup = false, selectLyrics = false, equalizer = false, outputPicker = false, tools = false,
    )

    override val settings: SettingsStore
        get() = IosSettings.store()

    override val library: StateFlow<LibraryState> get() = IosLibraryGraph.graph().repository.state

    override val playlists: PlaylistStore
        get() = IosPlaylists.store()

    override val plays: PlaysQuery = NoPlays

    override val playsWritten: StateFlow<Int> = MutableStateFlow(0)

    override val recentSearches: RecentSearches get() = IosSearch.recent()

    override val lyricsSearch: LyricsSearch = NoLyricsSearch

    override fun refreshLyrics() = Unit

    override val interactions: InteractionsPort = NoInteractions

    override val favourites: FavouritesPort get() = playlists

    override val huddle: Huddle get() = IosHuddleGraph.graph().huddle

    override val camp: Camp get() = IosHuddleGraph.graph().camp

    override val campLog: CampLog get() = IosHuddleGraph.graph().history

    override val cardMatcher: StateFlow<CardMatcher?> get() = IosHuddleGraph.graph().matcher

    override val songFiles: SongFilesPort = NoSongFiles

    override val unmetered: StateFlow<Boolean> get() = IosHuddleGraph.graph().unmetered

    /** None till I5's notices: nothing to keep quiet. */
    override fun huddleInFront(): Job = Job()

    /** iOS's own answer: an iPhone restored from an iCloud backup brings KJB's asked mark without having been asked. */
    override suspend fun noticesUndecided(): Boolean = suspendCoroutine { done ->
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            done.resume(undecided(settings?.authorizationStatus))
        }
    }

    /** iOS asks only once of itself; later calls answer without a prompt. */
    @Composable
    override fun rememberNoticeAsk(): () -> Unit = {
        UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { _, _ -> }
    }

    /** Nothing plays until U3h brings I3's engine: no song, no queue, and nothing a Camp waits on. */
    override val player: PlayerUiPort = object : PlayerUiPort, PlaybackCommands by NoPlayback {
        override val ui: StateFlow<PlayerUi?> = MutableStateFlow(null)

        override val book: StateFlow<QueueBook> = MutableStateFlow(QueueBook())

        override val campPick: StateFlow<CampPicked?> = MutableStateFlow(null)

        override val liveCamp: StateFlow<String?> = MutableStateFlow(null)

        override fun picked(play: Boolean): CampPicked? = null

        override fun campPickAhead(note: String?, ahead: suspend (List<SongRef>) -> Unit) = Unit

        override fun ownCopy() = Unit

        override fun next() = Unit

        override fun playAlong(song: SongRef, positionMs: Long, source: QueueSource) = Unit

        override fun saveAsPlaylist(songs: List<SongRef>, name: String, done: (String?) -> Unit) = done(null)

        override val library: StateFlow<Library?> = MutableStateFlow(null)

        override val toRecent: SharedFlow<Unit> = MutableSharedFlow()

        override suspend fun awaitNothingLoaded() = Unit

        override fun attach() = Unit

        override fun detach() = Unit

        override fun playPause() = Unit

        override fun play() = Unit

        override fun previous() = Unit

        override fun seekTo(positionMs: Long) = Unit

        override fun seekBy(deltaMs: Long) = Unit

        override fun cycleRepeat(): Repeat = Repeat.OFF

        override fun cycleShuffle(): ShuffleStep = ShuffleStep.OFF

        override fun plainShuffle(): Boolean = false

        override fun keepMood(on: Boolean): Boolean = false

        override fun playFrom(songs: List<SongRef>, start: Int, positionMs: Long, source: QueueSource) = Unit

        override fun jumpTo(song: SongRef, positionMs: Long) = Unit

        override fun rename(queueId: String, name: String): Boolean = false

        override fun delete(queueId: String): Undo? = null

        override fun deleteAll(ids: Collection<String>): Undo? = null

        override fun pin(queueId: String, on: Boolean): Boolean = false

        override fun resume(queueId: String) = Unit

        override fun playFromStart(queueId: String) = Unit

        override fun jump(queueId: String, index: Int) = Unit

        override fun toChapter(book: BookNow, index: Int) = Unit

        override fun move(queueId: String, from: Int, to: Int): Boolean = false

        override fun remove(queueId: String, uid: Long): Undo? = null
    }

    override val extras: PlayerExtras
        get() = error("No player on the iPhone's screens yet: IosUiGraph gets its extras with I3's engine at U3h (u-plan.md D4).")

    override val books: BookStore
        get() = error("No player on the iPhone's screens yet: IosUiGraph gets the books with I3's engine at U3h (u-plan.md D4).")

    /** Never asked till U3h: no Books tab on the iPhone. */
    override fun readChapters(book: Book) = Unit

    override val output: StateFlow<OutputKey> = MutableStateFlow(OutputKey.SPEAKER)

    /** Never asked: no app trash on the iPhone (UiFeatures.trash off) till U4c, so it draws nothing. */
    @Composable
    override fun rememberTrashSheets(onActed: () -> Unit): TrashSheets = NoTrashSheets

    private object NoTrashSheets : TrashSheets {
        override val open: Boolean = false

        override fun show(songs: List<SongRef>) = Unit
    }

    /** None till U4c's c-3. */
    @Composable
    override fun SongSheetsSlot(sheets: SongSheets, ui: LibraryUi, onActed: () -> Unit) = Unit

    /** Never asked till U4i: Insights is off on the iPhone, so no month's recap is due. */
    @Composable
    override fun RecapCard(month: YearMonth, modifier: Modifier) = Unit

    /** Never asked: Edit tags is not on the iPhone. */
    @Composable
    override fun SameNamesLine(tab: LibraryTab, library: Library, modifier: Modifier) = Unit

    /** Never asked: Edit tags is not on the iPhone. */
    @Composable
    override fun rememberArtistEdits(library: Library, name: String): ArtistEdits = error("No Edit tags on the iPhone: ask only while UiFeatures.tagEditing is on.")

    /** Never asked: Covers & tags is not on the iPhone. */
    override fun openAlbumCoversTags(song: Song, nav: Navigator) = Unit

    /** Never asked: another app's song shows only in Android's Companion mode. */
    @Composable
    override fun rememberOtherAppIcon(packageName: String, size: Dp): ImageBitmap? = null

    /** Never asked: the iPhone has no suggestions (UiFeatures.suggestions off). */
    @Composable
    override fun rememberWhyThis(ui: PlayerUi): WhyThis = error("No suggestions on the iPhone: ask only while UiFeatures.suggestions is on.")

    /** Plain lyrics as still words, none to select: no line is held while UiFeatures.selectLyrics is off (U3f's f-4). */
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
        check(held == null) { "No words to select on the iPhone: hold a line only while UiFeatures.selectLyrics is on." }
        // Another song's lyrics start at their top.
        key(lines) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(gap), userScrollEnabled = enabled) {
                items(lines) { Text(it, Modifier.fillMaxWidth(), style = style, textAlign = align, color = MaterialTheme.colorScheme.onSurface) }
            }
        }
    }

    @Composable
    override fun rememberSongLyrics(path: String, entries: Map<String, LedgerEntry>, book: Boolean?): PanelLyrics? =
        rememberFileLyrics(IosLibraryGraph.graph().source, path, book)

    /** None yet: the iPhone's Share is the song's file alone. */
    @Composable
    override fun rememberLyricsShare(path: String, entry: LedgerEntry?): LyricsShare? = null

    /** Never asked: the iPhone looks no lyrics up (UiFeatures.lyricsLookup off). */
    @Composable
    override fun LyricsSearchSheet(track: LocalTrack, onDismiss: () -> Unit) = error("No Search myself on the iPhone: ask only while UiFeatures.lyricsLookup is on.")

    /** None till U3f's f-4 lets the lyrics' words be selected: nothing is quoted before. */
    @Composable
    override fun QuoteSheet(quote: Quote, onDismiss: () -> Unit) = Unit

    /** Never asked, as [rememberWhyThis]. */
    @Composable
    override fun rememberReason(song: Song, after: Song?): String? = error("No suggestions on the iPhone: ask only while UiFeatures.suggestions is on.")

    @Composable
    override fun SmartShuffleCard() = error("No suggestions on the iPhone: ask only while UiFeatures.suggestions is on.")

    @Composable
    override fun AutoplayCard(queue: Queue) = error("No suggestions on the iPhone: ask only while UiFeatures.suggestions is on.")

    @Composable
    override fun AutoplayMessage(ui: PlayerUi?) = error("No suggestions on the iPhone: ask only while UiFeatures.suggestions is on.")

    /** Never asked: the iPhone has no suggestions, so its Shuffle has no Smart shuffle ([PlayerUiPort.cycleShuffle]). */
    override suspend fun smartShuffleOneIn(): Int = error("No Smart shuffle on the iPhone: its player goes from Shuffle to Off.")

    /** Not kept: Insights and suggestions, which read it, are off on the iPhone. */
    override fun songOpened(path: String) = Unit

    /** None till AVRoutePickerView lies over the song sheet's Play on tile: the player says it could not open. */
    override fun playOn(): Boolean = false

    /** Never asked till U4i: Insights is off on the iPhone. */
    @Composable
    override fun rememberRecapDue(settings: Settings): State<RecapDue?> = error("No recap on the iPhone: ask only while UiFeatures.insights is on.")

    /** Never asked: the iPhone has no suggestions (UiFeatures.suggestions off). */
    @Composable
    override fun BuiltForYouShelf(ui: LibraryUi) = Unit

    @Composable
    override fun rememberWeeklyLine(library: Library, settings: SuggestionSettings): String = ""

    @Composable
    override fun rememberOnRepeatLine(library: Library): String = ""

    /** Never asked till U4k: no playlist files on the iPhone. */
    @Composable
    override fun rememberPlaylistFileRows(): @Composable (close: () -> Unit) -> Unit = {}

    /** Never asked: [UiFeatures.backupFiles] is off. */
    @Composable
    override fun rememberPlaylistExportRow(): @Composable (playlist: Playlist, close: () -> Unit) -> Unit = { _, _ -> }

    /** No way out to offer: KJB's own folder needs no access the user gives. */
    @Composable
    override fun LibraryUnavailable(state: LibraryState, modifier: Modifier) {
        if (state != LibraryState.Unreadable) return
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState(EmptyArt.Icon(glyph(Glyph.FOLDER_OFF)), stringResource(Res.string.lib_unreadable_title))
        }
    }

    override fun answerDownload(song: CardSong, path: String, yes: Boolean) = IosHuddleGraph.graph().answer(song, path, yes)

    override val shareSheet: ShareSheet = IosShareSheet(::keyRoot)

    /** The iPhone says nothing as it copies, so the screen says Link copied: UIPasteboard's setter reports no failure. */
    override fun copyText(label: String, text: String): Boolean {
        UIPasteboard.generalPasteboard.string = text
        return false
    }
}

/**
 * [fileLyrics] of the song at [path], from [files]: null till they are read, never the song's before. Read again each time
 * KJB comes to the front, as the Files app may have changed them and a locked phone reads none.
 */
@Composable
internal fun rememberFileLyrics(files: FolderSource, path: String, book: Boolean?): PanelLyrics? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val read by produceState<Pair<String, PanelLyrics?>?>(null, files, path, book, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = path to withContext(Dispatchers.IO) {
                fileLyrics(path, book, lrc = { files.readLrc(SongRef(it)) }, tags = { files.fileOf(SongRef(it))?.let(EmbeddedLyrics::read) })
            }
        }
    }
    return read?.takeIf { it.first == path }?.second
}

/** Whether iOS has not asked yet ([status] from its notification settings; null when it gave none). */
internal fun undecided(status: UNAuthorizationStatus?): Boolean = status == UNAuthorizationStatusNotDetermined

/** UIActivityViewController over the top screen from [root], the key window's; false without a window, and Share link says so. */
internal class IosShareSheet(private val root: () -> UIViewController?) : ShareSheet {
    override fun shareText(text: String): Boolean = shareFrom(root, listOf(text))

    /** The files KJB's library reads, under their own names: iOS names no song by [title]. */
    override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String): Shared =
        shareSongFiles(songs, IosLibraryGraph.graph().source::fileOf) { shareFrom(root, it) }
}

/**
 * [open]s the share sheet with [songs]' files, each found again now ([fileOf]): as on Android, one gone meanwhile stops
 * them all, and so do more than one share carries ([fitsOneShare]).
 */
internal suspend fun shareSongFiles(songs: List<Song>, fileOf: (SongRef) -> Path?, open: (List<NSURL>) -> Boolean): Shared {
    if (!fitsOneShare(songs.size)) return if (songs.isEmpty()) Shared.Failed(0) else Shared.TooMany
    val files = withContext(Dispatchers.IO) { songs.mapNotNull { fileOf(it.ref) } }
    if (files.size < songs.size) return Shared.NotFound(songs.size - files.size)
    return if (open(files.map { NSURL.fileURLWithPath(it.toString()) })) Shared.Opened else Shared.Failed(songs.size)
}

/**
 * iOS's share sheet for [items] (a text, or files' URLs) over the top controller from [root]; false where iOS would show
 * nothing: no window, a controller out of one, one on its way in or out, or a share sheet already up. [root] is asked and
 * the sheet shown on the main queue, whoever calls.
 */
internal fun shareFrom(root: () -> UIViewController?, items: List<Any>): Boolean {
    if (!NSThread.isMainThread) {
        var shown = false
        dispatch_sync(dispatch_get_main_queue()) { shown = shareFrom(root, items) }
        return shown
    }
    val top = topController(root())?.takeIf { it !is UIActivityViewController } ?: return false
    top.presentViewController(shareSheetOn(top, UIActivityViewController(items, null)), animated = true, completion = null)
    return true
}

/** The key window's root controller; null without a window. */
internal fun keyRoot(): UIViewController? = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>().firstNotNullOfOrNull { it.keyWindow }?.rootViewController

/** The controller shown on top from [root], to present over; null where iOS would show nothing: no window, a controller out of one, one on its way in or out. */
internal fun topController(root: UIViewController?): UIViewController? {
    var top = root ?: return null
    while (true) top = top.presentedViewController ?: break
    return top.takeIf { it.viewIfLoaded?.window != null && !it.beingPresented && !it.beingDismissed }
}

/**
 * [sheet], ready to show from [top]. Where iOS shows it as a popover (an iPad), it stands in the middle of
 * [top]'s screen: iOS stops an app that names no place for one.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun shareSheetOn(top: UIViewController, sheet: UIViewController): UIViewController = sheet.also {
    it.popoverPresentationController?.let { popover ->
        popover.sourceView = top.view
        popover.sourceRect = top.view.bounds.useContents { CGRectMake(origin.x + size.width / 2, origin.y + size.height / 2, 0.0, 0.0) }
        popover.permittedArrowDirections = 0u
    }
}

/** The iPhone's covers until I4's artwork loader: none, so every song shows the default cover. */
internal object IosCovers : CoverPort {
    override val versions: StateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())

    @Composable
    override fun Cover(model: Any, at: CoverAt, modifier: Modifier) = Unit

    @Composable
    override fun backdropReady(art: SongArt): Boolean = false

    @Composable
    override fun ReadAhead(covers: List<SongArt>, playerPx: Int, barPx: Int) = Unit
}
