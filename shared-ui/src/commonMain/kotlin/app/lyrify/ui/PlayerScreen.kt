@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.campSocial
import app.lyrify.books.BookNow
import app.lyrify.books.bookNow
import app.lyrify.books.knownBookPart
import app.lyrify.huddle.CampView
import app.lyrify.huddle.StepOut
import app.lyrify.library.SongRef
import app.lyrify.library.albumKey
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.onLiveCamp
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.book_no_lyrics
import app.lyrify.sharedui.player_finding_lyrics
import app.lyrify.sharedui.player_flip_hint
import app.lyrify.sharedui.player_from
import app.lyrify.sharedui.player_full_screen
import app.lyrify.sharedui.player_more
import app.lyrify.sharedui.player_no_lyrics
import app.lyrify.sharedui.player_recent_hint
import app.lyrify.sharedui.player_search_lyrics
import app.lyrify.sharedui.player_show_cover
import app.lyrify.sharedui.suggest_autoplay
import app.lyrify.sharedui.suggest_from_autoplay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.roundToInt
import kotlin.native.HiddenFromObjC

// The player (P1): the flip area (the cover, the lyrics panel on its back), the title and links, the chips, the
// progress bar, the main row and the secondary row near the thumb. P2 and P3 fill the routes declared in PlayerRoute
// and the chips slot; their sheets live in their own files.

// The Now bar's own player

/** KJB's own player for the Now bar; also keeps the screens connected to the player while the app is in view. */
@Composable
@HiddenFromObjC
fun rememberOwnNow(): OwnNowSource {
    val graph = LocalUiGraph.current
    val connection = remember(graph) { graph.player }
    LifecycleStartEffect(connection) {
        connection.attach()
        onStopOrDispose { connection.detach() }
    }
    val store = rememberSettingsStore()
    val settings by store.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val ui by connection.ui.collectAsStateWithLifecycle()
    // Read only where the ring is drawn: a tick redraws the ring, not the shell that holds this (PW1).
    val clock = rememberClockState(ui?.playing == true)
    ExtrasToasts()
    TvToasts(settings.library)
    if (graph.features.suggestions) graph.AutoplayMessage(ui)
    val toasts = LocalToasts.current
    val shown by rememberUpdatedState(settings.playerUi.recentQueueHintShown)
    // "Your last queue is in Recent", the first time a new queue pushes one there.
    LaunchedEffect(connection) {
        connection.toRecent.collect {
            if (shown) return@collect
            // Its words first: closed while they are read, it is not kept as said, and the next time says it.
            val hint = getString(Res.string.player_recent_hint)
            store.update { it.copy(playerUi = it.playerUi.copy(recentQueueHintShown = true)) }
            toasts.show(Toast(hint, glyph(Glyph.HISTORY)))
        }
    }
    // The covers of the song playing and of the songs a skip brings in, read ahead here, the player open or not (the
    // Now bar is not drawn under it), one at a time and the song's own first, so they never hold up its cover: after a
    // Next or a Previous each screen draws the new cover in its first frame, with no fade (PW3). The song's own at the
    // player's size is the cover that grows out of the Now bar (PW1's prewarm). The window's width, at most the
    // player's largest cover ([COVER_MAX]): the player never draws a larger one.
    val versions by coverPort.versions.collectAsState()
    val density = LocalDensity.current
    val playerPx = minOf(LocalWindowInfo.current.containerSize.width, with(density) { COVER_MAX.roundToPx() })
    val barPx = with(density) { ORB_COVER.roundToPx() }
    if (playerPx > 0) coverPort.ReadAhead(ui?.let { coversAhead(it, versions) }.orEmpty(), playerPx, barPx)
    return OwnPlayer(ownNow(ui, settings.library), connection) { ui?.let { ringShare(it.positionAt(clock.value), it.durationMs) } ?: 0f }
}

private class OwnPlayer(override val now: OwnNow?, private val connection: PlayerUiPort, private val share: () -> Float) : OwnNowSource {
    override val progress: Float get() = share()

    override fun playPause() = connection.playPause()
}

// The player

/**
 * The player, over everything; it closes itself when nothing is loaded, once the queues are read, but in a Camp stays,
 * with its people, what it waits for and Leave. The shell's [settings], already read: its first frame is the player, never
 * a blank page while they are read again (u2fix).
 */
@Composable
@HiddenFromObjC
fun PlayerView(settings: Settings) {
    val nav = LocalNavigator.current
    val graph = LocalUiGraph.current
    val connection = remember(graph) { graph.player }
    val store = rememberSettingsStore()
    val ui = connection.ui.collectAsStateWithLifecycle().value
    val camp = rememberCamp()
    // On a cold start the queues are read after the player opens: it waits for them, and closes only if nothing loads;
    // never while a Camp plays here, which may have begun during that wait. Each time it is opened: opened again while it
    // still slides away, it is this same player.
    LaunchedEffect(connection, camp) {
        while (true) {
            snapshotFlow { FullScreen.Player in nav.state.views }.first { it }
            camp.view.first { !campPlayer(it) }
            connection.awaitNothingLoaded()
            if (!campPlayer(camp.view.value)) nav.close(FullScreen.Player)
        }
    }
    // Opened over a field with the keyboard up (Search, as a Camp's join or a tap that plays opens it): the field lets
    // go, so the keyboard goes down and never covers the controls or the queue's handle (u2fix).
    val focus = LocalFocusManager.current
    val headed = LocalLayerHeaded.current
    LaunchedEffect(headed) { if (headed) focus.clearFocus(force = true) }
    val close = { nav.close(FullScreen.Player) }
    // A Camp (CampScreen.kt): the Campfire header and the Camp's row while it plays here; Next, Previous and seeks go
    // where the Camp says ([rememberCampSteer]).
    val campView = rememberCampView()
    val inCamp = campPlayer(campView)
    var campSheet by rememberSaveable(stateSaver = CampSheetSaver) { mutableStateOf<CampSheet?>(null) }
    // Here, so a sheet stays open as the Camp's first song loads under it.
    CampSheetsHost(campSheet) { campSheet = it }
    val scope = rememberCoroutineScope()
    // The last Camp here, still shown while the player slides away from it.
    val lastCamp = remember { Kept<CampView?>(null) }
    if (inCamp) lastCamp.value = campView else if (ui != null) lastCamp.value = null
    if (ui == null) {
        val shown = lastCamp.value
        if (shown != null) {
            PlayerFrame(onClose = close) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    CampHeader(shown, onClose = close, onSettings = { campSheet = CampSheet.Settings }, onMembers = { campSheet = CampSheet.Members })
                    CampBars()
                    Spacer(Modifier.weight(1f))
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) {
                        // While joining there is no song to skip, and nobody hears an ask.
                        MainRow(
                            ui = null, settings, connection, steer = rememberCampSteer(shown, ui = null) { campSheet = CampSheet.Next }.takeIf { shown.phase != CampPhase.JOINING },
                            onRejoin = if (shown.away == StepOut.PAUSED) ({ scope.launch { camp.rejoin() } }) else null,
                        )
                        CampRow(shown, ui = null, onQueue = { campSheet = CampSheet.Queue }, onLibrary = { nav.select(DockTab.LIBRARY) }, onMore = {}, onEnd = { campSheet = if (shown.phase == CampPhase.HOSTING) CampSheet.End else CampSheet.Leave })
                    }
                }
                ToastSlot(Modifier.statusBarsPadding().padding(top = PLAYER_BAR + 6.dp).padding(horizontal = 12.dp), float = ToastFloat.DOWN)
            }
        } else {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        }
        return
    }
    val toasts = LocalToasts.current
    var lyricsRoute by remember { mutableStateOf<PlayerRoute?>(null) }
    // The side songs show, turned at once by a tap: the settings keep it in the background, never holding the turn up on
    // the disk. While a turn's write runs they are not followed, so the older side of a quick turn and back never shows
    // again; once none runs they are read from the store as they are now, whoever wrote them (a failed write too), and
    // followed (u2fix, round 2).
    var lyricsSide by rememberSaveable { mutableStateOf(settings.playerUi.showLyrics) }
    var writing by remember { mutableIntStateOf(0) }
    LaunchedEffect(store) {
        snapshotFlow { writing == 0 }.collectLatest { idle -> if (idle) store.settings.collect { lyricsSide = it.playerUi.showLyrics } }
    }
    val extras = rememberPlayerExtras()
    // A book's part, however it plays: its cover only, never the lyrics (PanelLyrics.kt songLyrics), nor Share lyrics. Not
    // known yet while the library is read (null): no lyrics read, the flip as for a song.
    val book = knownBookPart(ui.item.song.path, ui.library)
    val bookPart = book == true
    val lyricsShare = if (book != false) null else graph.rememberLyricsShare(ui.item.song.path, LocalLedger.current.value.entries[ui.item.song.path])
    val route: (PlayerRoute) -> Unit = { route ->
        when (route) {
            // The lyrics panel's Search and "Aa" (FullLyrics.kt).
            PlayerRoute.SEARCH_LYRICS, PlayerRoute.LYRICS_TEXT -> lyricsRoute = route
            else -> extras.route(route, ui, settings.library, lyricsShare)
        }
    }
    val queue = remember(scope) { QueueDrag(scope) }
    // On top: no view over the player, its queue's panel down and no Camp's queue. Read in the slots that use it, so
    // the queue starting and ending recomposes those alone.
    val onTop by remember(nav, queue) { derivedStateOf { nav.state.views.lastOrNull() == FullScreen.Player && !queue.shown && campSheet != CampSheet.Queue } }
    val reduced = LocalReducedMotion.current
    // The Camp row's More: the player's "⋯" on this phone's own copy of what plays (fx5).
    var campMore by remember { mutableStateOf<SongRef?>(null) }
    // The Camp's reaction picker, open or not: its button ends the title row, the picker hangs from it (CampScreen.kt).
    // Closed again as each Camp starts.
    var reacting by rememberSaveable(inCamp) { mutableStateOf(false) }
    // The cover's scale, which a Camp's "Turn it up 🔊" thumps (CampReactions).
    val thump = remember { Animatable(1f) }
    // Where the picker hangs from and how far it may reach, in the box under the Camp's header: the title row's foot and
    // the Camp row's (design 5.1).
    val details = remember { Kept<LayoutCoordinates?>(null) }
    var pickerTop by remember { mutableIntStateOf(0) }
    var pickerFoot by remember { mutableIntStateOf(0) }
    fun footIn(row: LayoutCoordinates) = details.value?.localPositionOf(row, Offset(0f, row.size.height.toFloat()))?.y?.roundToInt() ?: 0
    val steer = rememberCampSteer(campView, ui) { campSheet = CampSheet.Next }
    val startsCamp = graph.features.camp && rememberHuddleState()?.friends?.isNotEmpty() == true && book == false && !inCamp && !campRejoin(campView)
    // Book mode: the chapter playing (PlayerControls.kt), and the chapter sheet (PlayerSheets.kt).
    val bookNow = rememberBookNow(ui)
    var chapterSheet by remember { mutableStateOf(false) }

    // "Tap the cover for lyrics", once, when the player first opens on the cover: once it has finished growing out of the
    // Now bar, so neither the write coming back nor the toast lands in the middle of the transform (u2fix).
    val container = LocalContainer.current
    // Whether it is a book's part as known once it has grown: a cold open reads the library meanwhile (round 2).
    val bookOnceGrown by rememberUpdatedState(book)
    LaunchedEffect(Unit) {
        if (container != null) snapshotFlow { container.visibility.transition.run { currentState == targetState } }.first { it }
        val first = store.settings.first().playerUi
        // Already turned to the lyrics by a tap while it grew: the write may not be back yet, and the hint is not needed.
        if (!lyricsSide && flipHintOnOpen(first, bookOnceGrown != false)) {
            // Its words first, as Recent's hint above.
            val hint = getString(Res.string.player_flip_hint)
            // Turned to the lyrics while they were read: not needed, as above.
            if (lyricsSide) return@LaunchedEffect
            store.update { it.copy(playerUi = it.playerUi.copy(flipHintShown = true)) }
            toasts.show(Toast(hint, glyph(Glyph.LYRICS)))
        }
    }

    Box(Modifier.fillMaxSize()) {
        PlayerFrame(onClose = close) {
            Backdrop(ui.item.song.path, ui.song?.ref?.mediaStoreId)
            UnderQueue(queue) {
                Column(
                    Modifier
                        .fillMaxSize()
                        // The queue over it (QueuePanel): the player shrinks back a little as it comes up.
                        .graphicsLayer {
                            if (reduced) return@graphicsLayer
                            val scale = 1f - QUEUE_BEHIND_SHRINK * queue.share
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        }
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    if (inCamp) CampHeader(campView, onClose = close, onSettings = { campSheet = CampSheet.Settings }, onMembers = { campSheet = CampSheet.Members }) else PlayerTopBar(ui, settings.library, lyricsShare, onClose = close, onRoute = { row, about, lyrics -> extras.route(row, ui, settings.library, lyrics, about) }, onCamp = if (startsCamp) ({ campSheet = CampSheet.Start() }) else null)
                    CampBars()
                    Box(Modifier.weight(1f).onGloballyPositioned { details.value = it }) {
                        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 4.dp)) {
                            // In a Camp, its reactions float up from the song's details over the cover (CampScreen.kt).
                            Box(Modifier.weight(1f).testTag(PLAYER_FLIP_TAG)) {
                                // The tour's Synced lyrics step turns the cover to the lyrics while it points at them; the side kept
                                // stays as the user left it.
                                val lyricsShown = showsLyrics(settings.playerUi.copy(showLyrics = lyricsSide), bookPart, touring = LocalTour.current?.state?.stop == TourStop.LYRICS)
                                FlipArea(
                                    ui = ui,
                                    showLyrics = lyricsShown,
                                    flips = !bookPart,
                                    onFlip = { lyrics ->
                                        if (lyrics) graph.interactions.lyrics(ui.item.song.path)
                                        if (!bookPart) lyricsSide = lyrics
                                        writing++
                                        scope.launch {
                                            store.update { it.copy(playerUi = flipped(it.playerUi, lyrics, bookPart)) }
                                            writing--
                                        }
                                    },
                                    onSeek = { at -> if (steer != null) steer(CampAction.SEEK, at) else connection.seekTo(at) },
                                    onPlay = connection::play,
                                    // In a book the swipe goes by chapter, as the buttons under it do.
                                    book = bookNow,
                                    onNext = {
                                        when {
                                            steer != null -> steer(CampAction.NEXT, null)
                                            bookNow != null -> chapterStep(connection, ui, bookNow, forward = true)
                                            else -> connection.next()
                                        }
                                    },
                                    onPrevious = {
                                        when {
                                            steer != null -> steer(CampAction.PREVIOUS, null)
                                            bookNow != null -> chapterStep(connection, ui, bookNow, forward = false)
                                            else -> connection.previous()
                                        }
                                    },
                                    onRoute = route,
                                    modifier = Modifier.fillMaxSize().graphicsLayer {
                                        scaleX = thump.value
                                        scaleY = thump.value
                                    },
                                )
                                if (inCamp) CampReactions(campView, Modifier.matchParentSize(), thump.takeUnless { lyricsShown })
                            }
                            CampDetails(
                                details = {
                                    TitleAndLinks(
                                        ui,
                                        settings.library,
                                        bookNow,
                                        react = if (inCamp) ({ CampReactButton(campView, reacting) { reacting = it } }) else null,
                                        face = if (inCamp) ({ rememberHuddleState()?.let { CampAddedFace(campView, it, Modifier.align(Alignment.CenterStart)) } }) else null,
                                        onTop = onTop,
                                        onTitleRow = { pickerTop = footIn(it) },
                                    ) { chapterSheet = true }
                                    if (inCamp) rememberHuddleState()?.let { CampDedicationChip(campView, it) }
                                    // A friend playing this song, or its artist, now (Huddle).
                                    ui.song?.takeIf { bookNow == null }?.let { PlayerFriendChip(it.title, it.artist) }
                                    PlayerChips(ui, extras, inCamp)
                                    Spacer(Modifier.height(LINKS_GAP))
                                },
                                // The part's handles go with the bar their stems reach into.
                                seek = {
                                    if (!inCamp) PartHandles(ui, extras.extras)
                                    ProgressBar(ui, onTop = onTop, onSeek = { at -> if (steer != null) steer(CampAction.SEEK, at) else connection.seekTo(at) }, marks = { BarMarks(ui, inCamp); ChapterTicks(ui) })
                                },
                            )
                            QueueSwipe(ui, settings.library, queue) {
                                MainRow(ui, settings, connection, bookNow, steer = steer)
                                if (inCamp) CampRow(campView, ui, onQueue = { campSheet = CampSheet.Queue }, onLibrary = { nav.select(DockTab.LIBRARY) }, onMore = { campMore = it }, onEnd = { campSheet = if (campView.phase == CampPhase.HOSTING) CampSheet.End else CampSheet.Leave }, modifier = Modifier.onGloballyPositioned { pickerFoot = footIn(it) }) else SecondaryRow(ui, connection, onQueue = queue::open, onLibrary = { nav.select(DockTab.LIBRARY) }, book = bookNow, onChapters = { chapterSheet = true })
                            }
                        }
                    // Drawn last, over the details and both rows under them.
                    if (inCamp) CampPickerLayer(campView, campSocial(campView, rememberHuddleState() ?: HuddleState()), reacting, { reacting = it }, pickerTop, pickerFoot)
                    }
                }
            }
            // A Camp's rain, and its closing line as it ends (CampScreen.kt).
            if (inCamp || campView.phase == CampPhase.ENDED) CampRainHost()
            // The message floats down from under the top bar, over the cover, as the prototype's does; the controls stay clear.
            ToastSlot(Modifier.statusBarsPadding().padding(top = PLAYER_BAR + 6.dp).padding(horizontal = 12.dp), float = ToastFloat.DOWN)
        }
        QueuePanel(queue) { QueueSheet(onClose = queue::close) }
    }
    if (chapterSheet) ChapterSheet(ui) { chapterSheet = false }
    lyricsRoute?.let { PlayerLyricsSheet(it, ui) { lyricsRoute = null } }
    PlayerExtrasHost(extras, ui)
    campMore?.let { own ->
        val mine = ui.copy(item = ui.item.copy(song = own), song = ui.library?.resolver?.find(own) ?: ui.song)
        PlayerMenuSheet(mine, shownTitle(ui, settings.library), lyricsShare, tone = false, cut = false, onDismiss = { campMore = null }, onRoute = { extras.route(it, mine, settings.library, lyricsShare) }, camp = true)
    }
}

/**
 * The player under the queue ([content]), out of TalkBack's tree while the queue shows over it, so TalkBack stays in the
 * queue. Read here, in a scope of its own: the queue starting and ending recomposes this, never the whole player (u2fix).
 */
@Composable
private fun UnderQueue(queue: QueueDrag, content: @Composable () -> Unit) {
    Box(if (queue.shown) Modifier.clearAndSetSemantics { } else Modifier) { content() }
}

/**
 * The rows the player's "⋯" shows. A [song] of the library has Share (one button, Song or Lyrics asked from it when it
 * has lyrics), Send to a friend (Huddle), More like this, Keep this mood (or Stop keeping this mood, 4.2) and Move
 * to trash, as on its sheet (a file another app opened has none of them); Go to album and Go to artist when the song
 * has their pages ([album], [artist]); Make a tone when [tone] ([makesTone]), and Cut right after it when [cut]
 * ([cutsSong]); Bookmarks, the list, right after Bookmark while the menu's song has [bookmarks]. Keep this mood only where it
 * can keep one ([mood]): not on the live Camp's own queue, which keeps the Camp's order ([app.lyrify.player.QueueBook.moodOn]).
 * A Camp's More ([camp]) has Add to, Share, Send to a friend and Song info only.
 */
@HiddenFromObjC
fun playerMenuRows(song: Boolean, album: Boolean, artist: Boolean, tone: Boolean, cut: Boolean, bookmarks: Boolean = false, mood: Boolean = true, camp: Boolean = false): List<SheetRow> = SheetRow.entries.filter { row ->
    // In a Camp (fx5): only what leaves the Camp's playing as it is.
    if (camp && row !in CAMP_MENU) return@filter false
    when (row) {
        SheetRow.BOOKMARKS -> bookmarks
        SheetRow.ALBUM -> album
        SheetRow.ARTIST -> artist
        SheetRow.TONE -> tone
        SheetRow.CUT -> cut
        SheetRow.KEEP_MOOD -> song && mood
        SheetRow.SHARE, SheetRow.SEND, SheetRow.MOVE_TO_TRASH, SheetRow.MORE_LIKE -> song
        // The lists' own ([sheetRows]): the player has the heart, the lyrics and the queue on its face, and Song info holds Edit tags.
        SheetRow.NOT_NOW, SheetRow.NEVER, SheetRow.WHY, SheetRow.FAVOURITE, SheetRow.PLAY_NEXT, SheetRow.LYRICS, SheetRow.EDIT_TAGS,
        SheetRow.COVERS_TAGS, SheetRow.BOOK, SheetRow.REMOVE_FROM_QUEUE, SheetRow.REMOVE_FROM_PLAYLIST, SheetRow.HIDE,
        -> false
        else -> true
    }
}

/** The player's "⋯" rows a Camp's More keeps ([playerMenuRows]): none that changes how the Camp plays here. */
private val CAMP_MENU = setOf(SheetRow.ADD_TO, SheetRow.SHARE, SheetRow.SEND, SheetRow.SONG_INFO)

/**
 * The chevron, "From Album · Name", and "⋯", which opens the player's menu as a sheet ([PlayerMenuSheet]). Before "⋯"
 * the sign for a TV ([TvSign]), and before it, outside a Camp, Start a Camp's campfire ([onCamp], button B). On a TV the line says
 * where, or that its song doesn't play there ([tvLine]). Dragged down, as anywhere on it, the player follows ([PlayerFrame]). The menu stays about the song it was opened on when the next one begins under it ([onRoute]'s `about`).
 */
@Composable
private fun PlayerTopBar(ui: PlayerUi, names: LibrarySettings, lyricsShare: LyricsShare?, onClose: () -> Unit, onRoute: (PlayerRoute, about: PlayerUi, lyrics: LyricsShare?) -> Unit, onCamp: (() -> Unit)?) {
    var menu by remember { mutableStateOf<PlayerUi?>(null) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = PLAYER_BAR)
            .padding(horizontal = 8.dp),
    ) {
        PlayerCloseButton(onClose)
        // Where it plays from, without the time the queue started that the queue lists add; "Autoplay · after Road trip"
        // once Autoplay keeps the music going after the queue's end. A friend's card names its sender as it is: "From Wren".
        val queueName = ui.queue.name ?: ui.queue.source.name.takeIf { ui.queue.source.kind == SourceKind.HUDDLE } ?: sourceLabel(ui.queue.source, ui.queue.items.size)
        val name = if (ui.item.suggested == Suggested.AUTOPLAY) stringResource(Res.string.suggest_from_autoplay, queueName) else queueName
        val bold = if (ui.item.suggested == Suggested.AUTOPLAY) stringResource(Res.string.suggest_autoplay) else name
        val (line, strong) = tvLine(rememberTvState()) ?: (stringResource(Res.string.player_from, name) to bold)
        Text(
            fromLine(line, strong, MaterialTheme.colorScheme.onSurface),
            style = SourceStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        onCamp?.let { CampfireButton(it) }
        TvSign()
        ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.player_more), { menu = ui })
    }
    menu?.let { opened ->
        val about = if (opened.item.uid == ui.item.uid) ui else ui.copy(item = opened.item, song = opened.song, opened = opened.opened)
        val path = about.item.song.path
        val book = knownBookPart(path, about.library)
        val lyrics = if (about === ui) lyricsShare else if (book != false) null else LocalUiGraph.current.rememberLyricsShare(path, LocalLedger.current.value.entries[path])
        PlayerMenuSheet(ui, shownTitle(about, names), lyrics, makesTone(book), cutsSong(about.song, book), onDismiss = { menu = null }, onRoute = { onRoute(it, about, lyrics) }, about = about)
    }
}

/**
 * The player's "⋯": the song sheet ([SongMenuSheet], user feedback 2026-11-25 item 86; every list's since 4.3) with
 * [playerMenuRows]'s rows, each closing the sheet and doing what it did in the old menu; Play on leaves it open where the
 * system's own button is its tile ([UiGraph.outputButton]). "Song info and tags" opens Song info, which has Edit tags at its
 * foot. A file another app opened has no head, as it is not in the library. No row whose feature is off ([UiGraph.offers]),
 * nor Share's Lyrics, a song sheet too. Its head and the rows that take the song are [about]'s, the rest what plays ([ui]);
 * Bookmark, Repeat a part and Keep this mood need its song to be the one playing.
 */
@Composable
private fun PlayerMenuSheet(
    ui: PlayerUi,
    title: String,
    lyricsShare: LyricsShare?,
    tone: Boolean,
    cut: Boolean,
    onDismiss: () -> Unit,
    onRoute: (PlayerRoute) -> Unit,
    camp: Boolean = false,
    about: PlayerUi = ui,
) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val connection = remember(graph) { graph.player }
    val song = about.song
    val album = song?.let(::albumKey)
    val pages = song?.let { ui.library?.artistsOf(it) }.orEmpty().map { it.name }
    val liveCamp by connection.liveCamp.collectAsStateWithLifecycle()
    val rows = playerMenuRows(
        song != null,
        album != null,
        pages.isNotEmpty(),
        tone,
        cut,
        bookmarks = rememberPlayingMarks(about).isNotEmpty(),
        mood = !onLiveCamp(ui.queue, liveCamp),
        camp = camp,
    ).filter(graph::offers)
    SongMenuSheet(
        song = song,
        title = title,
        artists = pages,
        rows = rows,
        onArtist = { name -> onDismiss(); nav.open(Page.Artist(name)) },
        onAlbum = album?.let { at -> { onDismiss(); nav.open(Page.Album(at)) } },
        onShareLyrics = lyricsShare?.takeIf { graph.features.songSheets }?.let { { onDismiss(); onRoute(PlayerRoute.SHARE_LYRICS) } },
        onDismiss = onDismiss,
        player = ui,
        playing = about.item.uid == ui.item.uid,
    ) { row ->
        onDismiss()
        // The next song can begin after the rows were last drawn: asked again at the tap.
        if (row in listOf(SheetRow.KEEP_MOOD, SheetRow.REPEAT_PART, SheetRow.BOOKMARK) && about.item.uid != connection.ui.value?.item?.uid) return@SongMenuSheet
        when (row) {
            SheetRow.ADD_TO -> onRoute(PlayerRoute.ADD_TO)
            SheetRow.SHARE -> onRoute(PlayerRoute.SHARE)
            SheetRow.SEND -> onRoute(PlayerRoute.SEND)
            SheetRow.MORE_LIKE -> song?.let { nav.open(Page.MoreLike(SeedKind.SONG, it.path)) }
            SheetRow.KEEP_MOOD -> connection.keepMood(ui.queue.mood == null)
            SheetRow.SPEED -> onRoute(PlayerRoute.SPEED)
            SheetRow.SLEEP -> onRoute(PlayerRoute.SLEEP)
            SheetRow.REPEAT_PART -> onRoute(PlayerRoute.REPEAT_PART)
            SheetRow.BOOKMARK -> onRoute(PlayerRoute.BOOKMARK)
            SheetRow.BOOKMARKS -> onRoute(PlayerRoute.BOOKMARKS)
            SheetRow.PLAY_ON -> onRoute(PlayerRoute.PLAY_ON)
            // KJB's equalizer (AudioScreens.kt); the phone's own sound effects open from inside it.
            SheetRow.EQUALIZER -> nav.show(FullScreen.Equalizer)
            SheetRow.TONE -> onRoute(PlayerRoute.MAKE_TONE)
            // The song sheet's cutter, over the player.
            SheetRow.CUT -> onRoute(PlayerRoute.CUT)
            // Song info, with Edit tags at its foot (the tag editor over the player; Back comes back here).
            SheetRow.SONG_INFO -> onRoute(PlayerRoute.SONG_INFO)
            SheetRow.MOVE_TO_TRASH -> onRoute(PlayerRoute.MOVE_TO_TRASH)
            else -> Unit
        }
    }
}

/**
 * The cover, and the lyrics panel on its back, in the free space: a tap flips it (a short 3D turn; a crossfade under
 * reduced motion), the "Lyrics" chip and the round cover chip are its visible twins; a book's part never [flips], so its
 * cover has neither tap nor chip ([showsLyrics]). A sideways swipe on the cover skips (twins: Previous and Next; in a
 * [book], by chapter); a drag down closes the player, as anywhere on it ([PlayerFrame]; twin: the chevron).
 */
@Composable
private fun FlipArea(
    ui: PlayerUi,
    showLyrics: Boolean,
    flips: Boolean,
    onFlip: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    onPlay: () -> Unit,
    book: BookNow?,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onRoute: (PlayerRoute) -> Unit,
    modifier: Modifier,
) {
    val reduced = LocalReducedMotion.current
    val turn = remember { Animatable(if (showLyrics) 180f else 0f) }
    LaunchedEffect(showLyrics, reduced) {
        val target = if (showLyrics) 180f else 0f
        if (reduced) turn.snapTo(target) else turn.animateTo(target, tween(Motion.FLIP_MS, easing = Motion.Flip))
    }
    val fade = remember { Animatable(if (showLyrics) 1f else 0f) }
    LaunchedEffect(showLyrics, reduced) { fade.animateTo(if (showLyrics) 1f else 0f, tween(if (reduced) FADE_MS else 0)) }
    val density = LocalDensity.current.density
    // Which faces are composed changes only at the turn's middle (and as the fade starts and ends): the angle and the fade
    // themselves are read where they are drawn, so the turn recomposes nothing on its other frames (u2fix).
    val lyricsShown by remember(reduced) { derivedStateOf { if (reduced) fade.value > 0.5f else turn.value > 90f } }
    val backComposed by remember(reduced) { derivedStateOf { lyricsShown || reduced && fade.value > 0f } }
    BoxWithConstraints(modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth - 8.dp, maxHeight - 8.dp, COVER_MAX).coerceAtLeast(72.dp)
        val area = maxWidth
        if (!lyricsShown || reduced) {
            Box(
                Modifier.size(side).graphicsLayer {
                    rotationY = if (reduced) 0f else turn.value
                    cameraDistance = CAMERA * density
                    alpha = if (reduced) 1f - fade.value else 1f
                },
            ) {
                CoverFace(ui, side, area, enabled = !lyricsShown, onFlip = if (flips) { { onFlip(true) } } else null, onNext, onPrevious, book, onFlipBack = { onFlip(false) })
                // Friends playing this very song now, stuck on the cover's corner away from the flip chip (Huddle).
                ui.song?.takeIf { book == null }?.let { CoverFriends(it.title, it.artist, Modifier.align(Alignment.BottomStart).offset((-12).dp, 12.dp)) }
            }
        }
        if (backComposed) {
            Box(
                Modifier.fillMaxSize().tourTarget(TourStop.LYRICS).graphicsLayer {
                    rotationY = if (reduced) 0f else turn.value - 180f
                    cameraDistance = CAMERA * density
                    alpha = if (reduced) fade.value else 1f
                },
            ) { LyricsPanel(ui, enabled = lyricsShown, onFlipBack = { onFlip(false) }, onSeek = onSeek, onPlay = onPlay, onRoute = onRoute) }
        }
    }
}

/** "From [name]" with the name in semibold on-surface, as the prototype's .src b. */
private fun fromLine(text: String, name: String, nameColor: Color): AnnotatedString = buildAnnotatedString {
    append(text)
    val at = text.lastIndexOf(name)
    if (at >= 0) addStyle(SpanStyle(color = nameColor, fontWeight = FontWeight.SemiBold), at, at + name.length)
}

/**
 * The back of the cover: synced lines that scroll with the current one lit (a tap jumps there), plain lyrics as still
 * text, or the state ("Finding lyrics", "No lyrics yet" with Search). Its header holds the status pill, "Aa" and
 * "Full screen"; the round cover chip flips back. The `.lrc` next to the song is read off the main thread, again
 * whenever its ledger entry changes. A book's part (shown only by the tour's lyrics step) has a calm "No lyrics for
 * books", with no pill, "Aa", "Full screen" or Search.
 */
@Composable
@HiddenFromObjC
fun LyricsPanel(ui: PlayerUi, enabled: Boolean, onFlipBack: () -> Unit, onSeek: (Long) -> Unit, onPlay: () -> Unit, onRoute: (PlayerRoute) -> Unit) {
    val nav = LocalNavigator.current
    val graph = LocalUiGraph.current
    val path = ui.item.song.path
    val ledger = LocalLedger.current.value
    val entry = ledger.entries[path]
    val book = knownBookPart(path, ui.library)
    val lyrics = graph.rememberSongLyrics(path, ledger.entries, book)
    // Quote's card, above the lyrics' kinds: it stays open with its song when the next one's lyrics are another kind.
    val quote = remember { mutableStateOf<Quote?>(null) }
    Column(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 14.dp, end = 4.dp)) {
            // The room left by Aa and Full screen, which keep theirs whatever the text size: a long status ends in "…".
            Box(Modifier.weight(1f)) {
                when {
                    book != false -> Unit
                    lyrics == PanelLyrics.Finding -> StatusPill(stringResource(Res.string.player_finding_lyrics), tone = null, leading = { BrandGlyph(width = 12.dp, sweeping = true) })
                    entry != null -> StatusPill(entry.status)
                }
            }
            if (book == false) {
                AaButton(enabled) { onRoute(PlayerRoute.LYRICS_TEXT) }
                LyrifyButton(stringResource(Res.string.player_full_screen), {
                    graph.interactions.lyrics(path)
                    nav.show(FullScreen.FullLyrics)
                }, kind = ButtonKind.GHOST, icon = glyph(Glyph.OPEN_IN_FULL), compact = true, enabled = enabled)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (val shown = lyrics) {
                // Each song's own lines, follow and place: never the old song's laid against the next one's clock.
                is PanelLyrics.Synced -> key(path) {
                    SyncedLyrics(shown.lines, ui::positionAt, ui.playing, enabled, PanelLine, PanelFrame, ui = ui, entry = entry, quote = quote) { line ->
                        val tap = lineTap(line, ui.playing)
                        onSeek(tap.seekMs)
                        if (tap.play) onPlay()
                    }
                }
                is PanelLyrics.Plain -> StillLyrics(shown.lines, PanelStill, PaddingValues(start = 22.dp, end = 22.dp, bottom = 64.dp), ui, entry, quote, enabled)
                PanelLyrics.Finding -> PanelState(stringResource(Res.string.player_finding_lyrics), sweeping = true, action = null)
                // Search myself needs the library's song, and lyrics looked up, as on full screen.
                PanelLyrics.None -> PanelState(stringResource(Res.string.player_no_lyrics), action = if (ui.song != null && graph.features.lyricsLookup) ({ onRoute(PlayerRoute.SEARCH_LYRICS) }) else null)
                PanelLyrics.Book -> PanelState(stringResource(Res.string.book_no_lyrics), action = null)
                null -> Unit
            }
            CoverChip(ui, Modifier.align(Alignment.BottomEnd).padding(10.dp), enabled, onFlipBack)
        }
    }
    quote.value?.let { graph.QuoteSheet(it) { quote.value = null } }
}

/** The panel's state: the brand glyph (sweeping while lyrics are being found), [title], and Search when there is an [action]. */
@Composable
@HiddenFromObjC
fun PanelState(title: String, sweeping: Boolean = false, action: (() -> Unit)?) {
    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
        BrandGlyph(width = 28.dp, sweeping = sweeping)
        Text(title, style = LyricsStateTitle, textAlign = TextAlign.Center)
        if (action != null) LyrifyButton(stringResource(Res.string.player_search_lyrics), action, kind = ButtonKind.SECONDARY, icon = glyph(Glyph.SEARCH), compact = true)
    }
}

/** The round cover chip in the panel's corner: the visible twin of the flip back. */
@Composable
private fun CoverChip(ui: PlayerUi, modifier: Modifier, enabled: Boolean, onFlipBack: () -> Unit) {
    val chrome = LocalChromeColors.current
    val label = stringResource(Res.string.player_show_cover, ui.named?.title ?: ui.item.song.path.substringAfterLast('/'))
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(TOUCH)
            .clip(CircleShape)
            .background(chrome.glassSolid, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onFlipBack)
            .semantics { contentDescription = label },
    ) { SongCover(SongArt(ui.item.song.path), size = 36.dp, shape = CircleShape) }
}

/** The chips row (speed, A-B) while one is active (P2); it keeps `CHIPS_GAP` above the progress bar's touch area. */
@Composable
private fun PlayerChips(ui: PlayerUi, extras: PlayerExtrasUi, camp: Boolean) =
    ExtrasChips(ui, extras.extras, camp, onSpeed = { extras.open = ExtrasSheet.SPEED }, onSleep = { extras.open = ExtrasSheet.SLEEP }, onStopPart = extras::stopPart)

private const val FADE_MS = 220
private const val CAMERA = 16f

/** The source line (.src, 13/18). */
private val SourceStyle = body(13f, 18)
