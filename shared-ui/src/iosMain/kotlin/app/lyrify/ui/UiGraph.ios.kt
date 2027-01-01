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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.lyrify.audio.OutputKey
import app.lyrify.books.Book
import app.lyrify.books.BookStore
import app.lyrify.books.ChapterReader
import app.lyrify.books.IosBooks
import app.lyrify.cast.Tv
import app.lyrify.cast.TvState
import app.lyrify.data.LedgerEntry
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.huddle.OwnNotices
import app.lyrify.huddle.PushNotice
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.FavouritesPort
import app.lyrify.library.Deleted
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
import app.lyrify.player.IosPlayerGraph
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.settings.IosSettings
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lib_unreadable_title
import app.lyrify.sharedui.player_menu_play_on
import app.lyrify.stats.InteractionsPort
import app.lyrify.stats.NoInteractions
import app.lyrify.stats.NoPlays
import app.lyrify.stats.PlaysQuery
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.datetime.YearMonth
import okio.Path
import org.jetbrains.compose.resources.stringResource
import platform.AVKit.AVRoutePickerView
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSLog
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.UIKit.UIAccessibilityTraitButton
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIColor
import platform.UIKit.UIPasteboard
import platform.UIKit.UIViewController
import platform.UIKit.UIWindowScene
import platform.UIKit.accessibilityLabel
import platform.UIKit.accessibilityTraits
import platform.UIKit.isAccessibilityElement
import platform.UIKit.popoverPresentationController
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatus
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_sync
import kotlin.coroutines.resume

/**
 * Huddle from the process's graph ([IosHuddleGraph.graph]) with its Camp and friends' song files, the songs in KJB's folder
 * ([IosLibraryGraph.graph]), the settings kept ([IosSettings]), the playlists and Favourites ([IosPlaylists]), and KJB's
 * own player ([IosPlayerGraph.graph]) with its books and their files' chapters ([IosBooks]).
 */
internal object IosUiGraph : UiGraph {
    /** None of the features design.md section 7 drops or leaves for later. */
    override val features: UiFeatures = UiFeatures(
        ai = false, downloads = false, tones = false, companion = false, startWhenConnected = false, widgets = false,
        lockLyrics = false, crossfade = false, tagEditing = false, coversTags = false, updates = false, trash = false,
        insights = false, huddle = true, photos = true, camp = true, sendSongs = true, songFiles = true, player = true, playCounts = false, lyricsSearch = false, otherPlayers = false, songSheets = true, suggestions = false,
        books = true, newPlaylists = true, backupFiles = false, playerSound = false, mediaService = false, phoneAccess = false, crashReports = false,
        lyricsLookup = false, selectLyrics = false, equalizer = false, outputPicker = true, wakesItself = false, tools = true, casting = false, googleTvs = false,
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

    override val songFiles: SongFilesPort get() = IosHuddleGraph.graph().files

    override fun plays(ending: String): Boolean = FolderSource.plays(ending)

    override val unmetered: StateFlow<Boolean> get() = IosHuddleGraph.graph().unmetered

    /** Nothing to do: KJB's own notifications ask the graph's own front ([IosHuddleGraph.show]). */
    override fun huddleInFront(): Job = Job()

    /** iOS's own answer: an iPhone restored from an iCloud backup brings KJB's asked mark without having been asked. */
    override suspend fun noticesUndecided(): Boolean = undecided(noticesStatus())

    override suspend fun noticesRefused(): Boolean = refused(noticesStatus())

    private suspend fun noticesStatus(): UNAuthorizationStatus? = suspendCancellableCoroutine { done ->
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings -> done.resume(settings?.authorizationStatus) }
    }

    /** iOS asks only once of itself; later calls answer without a prompt. */
    @Composable
    override fun rememberNoticeAsk(): () -> Unit = {
        UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { _, _ -> }
    }

    /** KJB's own player ([IosPlayerGraph.graph], made as KJB launches), for the screens. */
    override val player: PlayerUiPort by lazy {
        IosPlayerPort(
            IosPlayerGraph.graph,
            library,
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> NSLog("KJB: the player's screens: background work failed: ${e::class.simpleName}") }),
            books,
        )
    }

    override val extras: PlayerExtras get() = IosPlayerGraph.graph.extras

    override val books: BookStore get() = IosBooks.store()

    override fun readChapters(book: Book) = IosBooks.chapters().ensure(book)

    override val chaptersFailed: StateFlow<Set<String>> get() = IosBooks.chapters().failed

    override val chapterReader: ChapterReader get() = IosBooks.reader

    override val output: StateFlow<OutputKey> get() = IosPlayerGraph.graph.output

    /** No trash, plays, lyrics lookup, tones, cutter, suggestions or Covers & tags here yet. */
    override val songTools: SongTools? = null

    override val deleteSongs: suspend (List<Song>) -> Deleted? = { IosLibraryGraph.graph().delete(it, IosPlayerGraph.graph.core, playlists) }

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

    /** Never asked: [rememberLyricsShare] gives none. */
    override suspend fun shareLyrics(song: Song, title: String, entry: LedgerEntry?, file: Boolean): Shared = Shared.NoLyrics

    /** Never asked: the iPhone looks no lyrics up (UiFeatures.lyricsLookup off). */
    @Composable
    override fun LyricsSearchSheet(track: LocalTrack, onDismiss: () -> Unit) = error("No Search myself on the iPhone: ask only while UiFeatures.lyricsLookup is on.")

    /** None till U3f's f-4 lets the lyrics' words be selected: nothing is quoted before. */
    @Composable
    override fun QuoteSheet(quote: Quote, onDismiss: () -> Unit) = Unit

    /** Never asked, as [rememberWhyThis]. */
    @Composable
    override fun rememberReason(queue: Queue, item: QueueItem): String? = error("No suggestions on the iPhone: ask only while UiFeatures.suggestions is on.")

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

    /** No screen asks it: [outputButton] opens the picker. */
    override fun playOn(): Boolean = false

    override val tv: StateFlow<Tv?> = MutableStateFlow(null)

    @Composable
    override fun TvIcon(state: TvState, tint: Color) = Unit

    override fun pickTv(onFailed: () -> Unit) = Unit

    /** [routeButton] on the tile's colour, as Compose cuts a hole for a UIView and draws the tile's words over it. */
    override val outputButton: @Composable (Modifier, Color) -> Unit = { modifier, tile ->
        val name = stringResource(Res.string.player_menu_play_on)
        UIKitView(
            factory = ::routeButton,
            modifier = modifier,
            update = {
                it.backgroundColor = UIColor(red = tile.red.toDouble(), green = tile.green.toDouble(), blue = tile.blue.toDouble(), alpha = tile.alpha.toDouble())
                it.accessibilityLabel = name
            },
            // Half a second, not the 150 ms it starts with: a slow drag from here scrolls the menu, and a tap is given over as the finger lifts.
            properties = UIKitInteropProperties(UIKitInteropInteractionMode.Cooperative(delayMillis = 500), isNativeAccessibilityEnabled = true),
        )
    }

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

    /** No way out to offer: KJB's own folder needs no access the user gives. It scrolls, so Library can be pulled down here too. */
    @Composable
    override fun LibraryUnavailable(state: LibraryState, modifier: Modifier) {
        if (state != LibraryState.Unreadable) return
        Box(modifier) {
            CenteredState(PaddingValues()) { EmptyState(EmptyArt.Icon(glyph(Glyph.FOLDER_OFF)), stringResource(Res.string.lib_unreadable_title)) }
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

/**
 * Apple's AirPlay button, which alone opens iOS's picker: its own icon clear, as KJB draws its own, and one button to
 * VoiceOver. Its size, colour and name are [IosUiGraph.outputButton]'s.
 */
private fun routeButton(): AVRoutePickerView = AVRoutePickerView().apply {
    tintColor = UIColor.clearColor
    activeTintColor = UIColor.clearColor
    isAccessibilityElement = true
    accessibilityTraits = UIAccessibilityTraitButton
}

/** Whether iOS has not asked yet ([status] from its notification settings; null when it gave none). */
internal fun undecided(status: UNAuthorizationStatus?): Boolean = status == UNAuthorizationStatusNotDetermined

/** Whether KJB may not notify, as the person told iOS ([status] as for [undecided]). */
internal fun refused(status: UNAuthorizationStatus?): Boolean = status == UNAuthorizationStatusDenied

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

/** KJB's own notifications in iOS's Notification Center, a friend's asking to join saying [knock]; iOS shows none without its permission. */
internal class IosNotices(private val knock: String) : OwnNotices {
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    /** The ids that may show now. Main thread only. */
    private val wanted = mutableSetOf<String>()

    override suspend fun words(notice: PushNotice) = noticeWords(notice)

    override fun sent(title: String, body: String) = add(SENT, title, body)

    override fun inviteOver() = remove(SENT)

    override fun knocked() = add(KNOCK, "KJB", knock)

    override fun knockOver() = remove(KNOCK)

    override fun opened() = remove(SENT, KNOCK)

    private fun add(id: String, title: String, body: String) {
        wanted += id
        val content = UNMutableNotificationContent().apply {
            setTitle(title)
            setBody(body)
            setSound(UNNotificationSound.defaultSound)
        }
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(id, content, null)) { error ->
            if (error != null) NSLog("KJB: a notification not shown: ${error.code}")
            // iOS may have added it only after its remove.
            dispatch_async(dispatch_get_main_queue()) { if (id !in wanted) remove(id) }
        }
    }

    private fun remove(vararg ids: String) {
        wanted -= ids.toSet()
        center.removePendingNotificationRequestsWithIdentifiers(ids.toList())
        center.removeDeliveredNotificationsWithIdentifiers(ids.toList())
    }

    private companion object {
        /** The server's `apns-collapse-id` (huddle-server/src/lib/push.ts): iOS keeps one notification of an id, the newest. */
        const val SENT = "kjb"
        const val KNOCK = "kjb-knock"
    }
}
