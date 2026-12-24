package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.activity.compose.BackHandler
import app.lyrify.stats.StatsGraph
import kotlinx.coroutines.CoroutineScope
import androidx.compose.runtime.Stable
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.shadow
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
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.campSocial
import app.lyrify.books.BookNow
import app.lyrify.books.bookNow
import app.lyrify.books.knownBookPart
import app.lyrify.library.SongRef
import app.lyrify.library.albumKey
import app.lyrify.library.displayTitle
import app.lyrify.player.CampPart
import app.lyrify.player.PlayerConnection
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.onLiveCamp
import app.lyrify.player.sourceLabel
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.tags.CoverVersions
import coil3.imageLoader
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// The player (P1): the flip area (the cover, the lyrics panel on its back), the title and links, the chips, the
// progress bar, the main row and the secondary row near the thumb. P2 and P3 fill the routes declared in PlayerRoute
// and the chips slot; their sheets live in their own files.

/**
 * KJB's own song for the Now bar: as every surface names it ([displayTitle]), and its cover, by the library's MediaStore
 * id when it has one, so it is read with one MediaStore call (PW3). How far it is goes to the ring alone
 * ([OwnNowSource.progress]), so this stays one value while the song plays.
 */
fun ownNow(ui: PlayerUi?, settings: LibrarySettings): OwnNow? {
    if (ui == null) return null
    val path = ui.item.song.path
    return OwnNow(
        title = shownTitle(ui, settings),
        artist = ui.named?.artist,
        album = ui.named?.album,
        cover = SongArt(path, ui.song?.ref?.mediaStoreId),
        playing = ui.playing,
        path = path,
    )
}

/** Where the player's "⋯", its sleep chip and its lyrics panel lead: P2's extras ([PlayerExtrasUi]) and P3's lyrics. */
enum class PlayerRoute {
    ADD_TO,
    SPEED,
    REPEAT_PART,
    BOOKMARK,
    BOOKMARKS,
    PLAY_ON,
    MAKE_TONE,
    CUT,
    SHARE,
    SHARE_LYRICS,
    SEND,
    SONG_INFO,
    SLEEP,
    SEARCH_LYRICS,
    LYRICS_TEXT,
    MOVE_TO_TRASH,
}

// The Now bar's own player

/** KJB's own player for the Now bar; also keeps the screens connected to the player while the app is in view. */
@Composable
fun rememberOwnNow(): OwnNowSource {
    val context = LocalContext.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    LifecycleStartEffect(connection) {
        connection.attach()
        onStopOrDispose { connection.detach() }
    }
    val store = remember(context) { Lyrify.settings(context) }
    val settings by store.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val ui by connection.ui.collectAsStateWithLifecycle()
    // Read only where the ring is drawn: a tick redraws the ring, not the shell that holds this (PW1).
    val clock = rememberClockState(ui?.playing == true)
    ExtrasToasts()
    AutoplayMessage(ui)
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val shown by rememberUpdatedState(settings.playerUi.recentQueueHintShown)
    // "Your last queue is in Recent", the first time a new queue pushes one there.
    LaunchedEffect(connection) {
        connection.toRecent.collect {
            if (shown) return@collect
            store.update { it.copy(playerUi = it.playerUi.copy(recentQueueHintShown = true)) }
            toasts.show(Toast(resources.getString(R.string.player_recent_hint), R.drawable.ic_history))
        }
    }
    // The covers of the song playing and of the songs a skip brings in, read ahead here, the player open or not (the
    // Now bar is not drawn under it), one at a time and the song's own first, so they never hold up its cover: after a
    // Next or a Previous each screen draws the new cover in its first frame, with no fade (PW3). The song's own at the
    // player's size is the cover that grows out of the Now bar (PW1's prewarm). The window's width, at most the
    // player's largest cover ([COVER_MAX]): the player never draws a larger one.
    val versions by CoverVersions.versions.collectAsState()
    val density = LocalDensity.current
    val playerPx = minOf(LocalWindowInfo.current.containerSize.width, with(density) { COVER_MAX.roundToPx() })
    val barPx = with(density) { ORB_COVER.roundToPx() }
    val ahead = ui?.let { coversAhead(it, versions) }.orEmpty()
    LaunchedEffect(ahead, playerPx, barPx) {
        if (playerPx > 0) ahead.forEach { art -> coverAheadRequests(context, art, playerPx, barPx).forEach { context.imageLoader.execute(it) } }
    }
    return OwnPlayer(ownNow(ui, settings.library), connection) { ui?.let { ringShare(it.positionAt(clock.value), it.durationMs) } ?: 0f }
}

private class OwnPlayer(override val now: OwnNow?, private val connection: PlayerConnection, private val share: () -> Float) : OwnNowSource {
    override val progress: Float get() = share()

    override fun playPause() = connection.playPause()
}

// The player

/**
 * The player, over everything; it closes itself when nothing is loaded, once the queues are read. The shell's [settings],
 * already read: its first frame is the player, never a blank page while they are read again (u2fix).
 */
@Composable
fun PlayerView(settings: Settings) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    val store = remember(context) { Lyrify.settings(context) }
    val ui = connection.ui.collectAsStateWithLifecycle().value
    // On a cold start the queues are read after the player opens: it waits for them, and closes only if nothing loads.
    LaunchedEffect(connection) {
        connection.awaitNothingLoaded()
        nav.close(FullScreen.Player)
    }
    // Opened over a field with the keyboard up (Search, as a Camp's join or a tap that plays opens it): the field lets
    // go, so the keyboard goes down and never covers the controls or the queue's handle (u2fix).
    val focus = LocalFocusManager.current
    val headed = LocalLayerHeaded.current
    LaunchedEffect(headed) { if (headed) focus.clearFocus(force = true) }
    if (ui == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }
    val scope = rememberCoroutineScope()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val close = { nav.close(FullScreen.Player) }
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
    // A book's part, however it plays: its cover only, never the lyrics (LyricsViews.kt songLyrics), nor Share lyrics. Not
    // known yet while the library is read (null): no lyrics read, the flip as for a song.
    val book = knownBookPart(ui.item.song.path, ui.library)
    val bookPart = book == true
    val lyricsShare = if (book != false) null else rememberLyricsShare(ui.item.song.path, LocalLyrics.current.ledger.entries[ui.item.song.path])
    val route: (PlayerRoute) -> Unit = { route ->
        when (route) {
            // The lyrics panel's Search and "Aa" (LyricsViews.kt).
            PlayerRoute.SEARCH_LYRICS, PlayerRoute.LYRICS_TEXT -> lyricsRoute = route
            else -> extras.route(route, ui, settings.library, lyricsShare)
        }
    }
    val queue = remember(scope) { QueueDrag(scope) }
    val reduced = LocalReducedMotion.current
    // A Camp (CampScreen.kt): the Campfire header and the Camp's row while it plays here; Next, Previous and seeks go
    // where the Camp says ([rememberCampSteer]).
    val campView = rememberCampView()
    val inCamp = campPlayer(campView)
    var campSheet by rememberSaveable(stateSaver = CampSheetSaver) { mutableStateOf<CampSheet?>(null) }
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
    val startsCamp = rememberHuddleState()?.friends?.isNotEmpty() == true && book == false && !inCamp && !campRejoin(campView)
    // Book mode (BooksScreen.kt): the chapter playing, and the chapter sheet.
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
            store.update { it.copy(playerUi = it.playerUi.copy(flipHintShown = true)) }
            toasts.show(Toast(resources.getString(R.string.player_flip_hint), R.drawable.ic_lyrics))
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
                    if (inCamp) CampHeader(campView, onClose = close, onSettings = { campSheet = CampSheet.Settings }, onMembers = { campSheet = CampSheet.Members }) else PlayerTopBar(ui, shownTitle(ui, settings.library), lyricsShare, tone = makesTone(book), cut = cutsSong(ui.song, book), onClose = close, onRoute = route, onCamp = if (startsCamp) ({ campSheet = CampSheet.Start() }) else null)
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
                                        if (lyrics) StatsGraph.interactions(context).lyrics(ui.item.song.path)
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
                                        onTitleRow = { pickerTop = footIn(it) },
                                    ) { chapterSheet = true }
                                    if (inCamp) rememberHuddleState()?.let { CampDedicationChip(campView, it) }
                                    // A friend playing this song, or its artist, now (Huddle).
                                    ui.song?.takeIf { bookNow == null }?.let { PlayerFriendChip(it.title, it.artist) }
                                    PlayerChips(ui, extras, inCamp)
                                    Spacer(Modifier.height(LINKS_GAP))
                                },
                                // The part's handles go with the bar their stems reach into. The bar is not on top under another view,
                                // nor under the queue's panel, which covers it whole (council u2, round 3); read here, the queue
                                // starting and ending recomposes this slot alone.
                                seek = {
                                    if (!inCamp) PartHandles(ui, extras.extras)
                                    ProgressBar(ui, onTop = nav.state.views.lastOrNull() == FullScreen.Player && !queue.shown, onSeek = { at -> if (steer != null) steer(CampAction.SEEK, at) else connection.seekTo(at) }, marks = { BarMarks(ui, inCamp); ChapterTicks(ui) })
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
    CampSheetsHost(campSheet) { campSheet = it }
    campMore?.let { own ->
        val mine = ui.copy(item = ui.item.copy(song = own), song = ui.library?.resolver?.find(own) ?: ui.song)
        PlayerMenuSheet(mine, shownTitle(ui, settings.library), lyricsShare, tone = false, cut = false, onDismiss = { campMore = null }, onRoute = { extras.route(it, mine, settings.library, lyricsShare) }, camp = true)
    }
}

/**
 * The player's bottom part, from just above Previous and Play down to the queue's handle under the second row (user
 * feedback 2026-11-25, items 87, 120 and 121; the dash alone since fx10, the next song said to TalkBack only): a finger
 * landing on it that goes up first ([queueSwipe]) brings the queue up with it pixel for pixel ([QueueDrag.follow], user
 * feedback 2026-11-26 item 134), and let go it settles open or shut ([QueueDrag.lift]), as YouTube Music's does; a tap
 * on the handle opens it too, and the Queue button stays its twin.
 * Android's Home gesture is never KJB's: the handle sits above both the navigation bar and the system gestures' bottom
 * insets, nothing is excluded from Android's gestures, and a finger landing in that area ([systemBottomTop]) is left
 * alone, with gestures or 3 buttons alike. A drag down, or sideways, stays the player's drag ([PlayerFrame]) and the
 * buttons'.
 */
@Composable
internal fun QueueSwipe(ui: PlayerUi, names: LibrarySettings, queue: QueueDrag, controls: @Composable ColumnScope.() -> Unit) {
    val window = LocalWindowInfo.current
    val navigation = WindowInsets.navigationBars
    val gestures = WindowInsets.mandatorySystemGestures
    val place = remember { Kept<LayoutCoordinates?>(null) }
    Column(
        Modifier
            .onGloballyPositioned { place.value = it }
            .pointerInput(queue) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val systemTop = systemBottomTop(window.containerSize.height.toFloat(), navigation.getBottom(this).toFloat(), gestures.getBottom(this).toFloat())
                    // The finger read in the window, where the panel is drawn: the player under it shrinks back as the
                    // queue comes up, so a move read here would run ahead of the finger (review 2026-11-26).
                    val landedY = place.value?.localToWindow(down.position)?.y ?: down.position.y
                    var lastY = landedY
                    queue.land(down, inEdge = false)
                    var moved = Offset.Zero
                    var mine = SheetDrag.WAIT
                    while (mine != SheetDrag.LEAVE) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        queue.track(change)
                        if (!change.pressed) break
                        val y = place.value?.localToWindow(change.position)?.y ?: change.position.y
                        if (mine == SheetDrag.WAIT) {
                            // Taken first by something under it (a seek button held): theirs to the lift.
                            if (change.isConsumed) {
                                mine = SheetDrag.LEAVE
                            } else {
                                moved += change.positionChange()
                                mine = queueSwipe(moved.x / density, moved.y / density, landedY, systemTop)
                                // Taken: the queue comes up from where the finger is, the lock's 12 dp included.
                                if (mine == SheetDrag.TAKE) queue.follow(y - landedY)
                            }
                        } else {
                            queue.follow(y - lastY)
                        }
                        lastY = y
                        if (mine == SheetDrag.TAKE) change.consume()
                    }
                    if (mine == SheetDrag.TAKE) queue.lift(DRAG_FLING_DP.dp.toPx())
                }
            },
    ) {
        controls()
        val title = upNext(ui.queue, ui.repeat)?.let { playingTitle(it, live = null, ui.library, names) }
        val label = if (title != null) stringResource(R.string.player_next_open, title) else stringResource(R.string.player_queue_open)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                // Above Android's gesture area where it is taller than the navigation bar the player already keeps clear of.
                .windowInsetsPadding(WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom))
                .padding(bottom = 6.dp)
                .clip(RoundedCornerShape(12.dp))
                // Slimmer than 48 dp to see; Compose still takes a touch 48 dp tall around it, the buttons above keeping theirs.
                .clickable(role = Role.Button, onClick = queue::open)
                .semantics { contentDescription = label }
                .height(QUEUE_HANDLE),
        ) {
            Box(Modifier.size(32.dp, 3.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.55f), CircleShape))
        }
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
 * The queue over the player ([QueueDrag], user feedback 2026-11-26 item 134; mockup player/preview-player-queue-v1.html,
 * .qpanel): a panel from under the status bar to above the navigation bar, 8 dp in, that follows the finger up from the
 * player's bottom part ([QueueSwipe]) and down from its top or its list at its top, over the player dimmed behind it.
 * Drawn beside the player's frame ([PlayerFrame]), never in it, so the player's own drag down and its lists never see a
 * finger on the queue. Shut, nothing of it is drawn or composed but the room it measures ([QueueDrag.anchor]); shown, the
 * dim takes every touch off the panel and a tap on it shuts it (.qdim), as back does; a finger landing in Android's
 * bottom gesture area ([systemBottomTop]) never moves it (items 120 and 121), and TalkBack goes to its handle in a pane
 * named Queue with a dismiss. [content] fills it under its handle.
 */
@Composable
internal fun QueuePanel(queue: QueueDrag, content: @Composable () -> Unit) {
    // Open, it shows whole from under the status bar: from there to the window's foot is the way it goes shut.
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top)).padding(top = QUEUE_GAP).onSizeChanged { queue.anchor(it.height.toFloat()) })
    if (!queue.shown) return
    BackHandler(onBack = queue::close)
    // Its sheet comes the frame after it shows: the frame a drag starts in moves the panel alone, never held up building
    // the whole list (u2fix).
    var filled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { filled = true }
    val chrome = LocalChromeColors.current
    val colors = MaterialTheme.colorScheme
    val pane = stringResource(R.string.queue_title)
    val window = LocalWindowInfo.current
    val navigation = WindowInsets.navigationBars
    val gestures = WindowInsets.mandatorySystemGestures
    val place = remember { Kept<LayoutCoordinates?>(null) }
    // What TalkBack had on the player (the queue's handle, the Queue button) leaves its tree as the queue shows.
    val handle = remember { FocusRequester() }
    LaunchedEffect(Unit) { handle.requestFocus() }
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind { drawRect(chrome.scrim, alpha = queue.share) }
            .clickable(interactionSource = null, indication = null, onClickLabel = stringResource(R.string.queue_close), onClick = queue::close),
    )
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
            .padding(top = QUEUE_GAP)
            .padding(horizontal = QUEUE_GAP)
            .navigationBarsPadding()
            .padding(bottom = QUEUE_GAP)
            .graphicsLayer { translationY = queue.state.offset.takeUnless { it.isNaN() } ?: size.height }
            .onGloballyPositioned { place.value = it }
            .nestedScroll(queue.lists)
            .pointerInput(queue) {
                dragsDown(
                    queue,
                    edge = { at ->
                        val y = place.value?.localToWindow(at)?.y ?: at.y
                        y >= systemBottomTop(window.containerSize.height.toFloat(), navigation.getBottom(this).toFloat(), gestures.getBottom(this).toFloat())
                    },
                    letGo = { queue.lift(DRAG_FLING_DP.dp.toPx()) },
                )
            }
            .shadow(16.dp, RoundedCornerShape(32.dp), ambientColor = chrome.shadow, spotColor = chrome.shadow)
            .background(chrome.sheet, RoundedCornerShape(32.dp))
            .semantics {
                paneTitle = pane
                dismiss {
                    queue.close()
                    true
                }
            },
    ) {
        Box(
            Modifier
                .align(Alignment.CenterHorizontally)
                .focusRequester(handle)
                .focusable()
                .semantics { contentDescription = pane }
                .padding(vertical = 12.dp)
                .size(36.dp, 4.dp)
                .background(colors.onSurfaceVariant.copy(alpha = 0.4f), CircleShape),
        )
        if (filled) CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}

/**
 * The player's frame, around all of it: dragged down from anywhere on it, it follows the finger, shrinking and rounding
 * as it goes ([dragPeek]; with reduced motion it stays put and fades instead, so a drag never closes it unseen), and let
 * go it closes ([onClose]) or springs back ([PlayerDrag]). Closing into the Now bar, the drag is held where the finger
 * left it and goes as the card closes ([closeHeld]), so the player carries on from there into the bar. Whatever on the
 * player takes a drag first keeps it: the seek bar, the A-B handles, the cover's sideways swipe, a list scrolling; a list
 * already at its top hands a pull down over. A finger landing in the system's gesture edge is the system's back. For
 * TalkBack it is a pane named Player; its dismiss is on the chevron ([PlayerCloseButton]), the node TalkBack focuses.
 */
@Composable
internal fun PlayerFrame(onClose: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    val drag = remember(scope) { PlayerDrag(scope) }
    val density = LocalDensity.current
    val fling = with(density) { DRAG_FLING_DP.dp.toPx() }
    val momentum = with(density) { CLOSE_MOMENTUM_DP.dp.toPx() }
    val container = LocalContainer.current
    val close by rememberUpdatedState(onClose)
    val letGo = rememberUpdatedState { drag.lift(fling, momentum, container, reduced, close) }
    // Shown again while it was leaving (opened again at once), the player comes back whole.
    val headed = LocalLayerHeaded.current
    LaunchedEffect(headed) {
        if (!headed) return@LaunchedEffect
        container?.rest(scope)
        drag.reset()
    }
    // The cover, drawn above everything while the transform runs, takes the frame's drag shrink from here (containerCover).
    DisposableEffect(container, drag) {
        if (container != null) container.frameScale = { drag.peek(container).scale }
        onDispose { container?.frameScale = { 1f } }
    }
    // The system's gesture edges (back), in the window, and where the player sits in it: a finger landing there is the system's.
    val direction = LocalLayoutDirection.current
    val gestures = WindowInsets.systemGestures
    val window = LocalWindowInfo.current
    val origin = remember { Kept(Offset.Zero) }
    val edge = rememberUpdatedState { at: Offset ->
        inGestureEdge(origin.value.x + at.x, window.containerSize.width.toFloat(), gestures.getLeft(density, direction).toFloat(), gestures.getRight(density, direction).toFloat())
    }
    val pane = stringResource(R.string.player_pane)
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { drag.height = it.height.toFloat() }
            .onGloballyPositioned { origin.value = it.positionInWindow() }
            .graphicsLayer {
                if (reduced) {
                    alpha = reducedDragAlpha(drag.offset.value, size.height)
                    return@graphicsLayer
                }
                val peek = drag.peek(container)
                translationY = peek.shiftY
                scaleX = peek.scale
                scaleY = peek.scale
                shape = RoundedCornerShape(PEEK_CORNER * peek.corner)
                clip = peek.corner > 0f
            }
            .nestedScroll(drag.lists)
            .pointerInput(drag) { dragsDown(drag, edge = { edge.value(it) }, letGo = { letGo.value() }) }
            .semantics { paneTitle = pane }
            .background(MaterialTheme.colorScheme.background),
        content = content,
    )
}

/**
 * Each finger on the player, seen after everything on it has had it (the Main pass, children first): one that nothing
 * took and that goes down first ([playerSwipe]) drags [drag] (the player, or the queue over it), every move of it the
 * drag's from then on; its lift, or that of a finger whose list handed its pull over ([DownDrag.lists]), lets go
 * ([letGo]). A finger landing in the system's gesture [edge] is left alone.
 */
private suspend fun PointerInputScope.dragsDown(drag: DownDrag, edge: (Offset) -> Boolean, letGo: () -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val inEdge = edge(down.position)
        drag.land(down, inEdge)
        var moved = Offset.Zero
        var mine = SheetDrag.WAIT
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            drag.track(change)
            if (!change.pressed) break
            if (mine == SheetDrag.WAIT) {
                // Taken first by something on it (the seek bar, the cover's skip, a list): it is theirs to the lift.
                if (change.isConsumed) {
                    mine = SheetDrag.LEAVE
                } else {
                    moved += change.positionChange()
                    mine = playerSwipe(moved.x / density, moved.y / density, inEdge)
                }
            }
            if (mine == SheetDrag.TAKE) {
                drag.follow(change.positionChangeIgnoreConsumed().y)
                change.consume()
            }
        }
        letGo()
    }
}

/**
 * Something a finger drags down on the player ([dragsDown]) or a list at its top pulls down ([lists]): the player itself
 * ([PlayerDrag]) or the queue over it ([QueueDrag]). It follows the finger from where it is drawn ([drawn]), never above
 * where it rests (0) nor below [most], and [letGo] tells the speed the finger left it at.
 */
@Stable
internal abstract class DownDrag {
    private val tracker = VelocityTracker()

    // The finger on it: whether it landed outside the gesture edges (only then may a list hand its pull over), whether
    // the list under it has scrolled since, whether it follows the finger and by a list's pull, and how far down it has
    // taken it (ahead of the frame drawn).
    private var held = false
    private var scrolled = false
    protected var dragging = false
    protected var byList = false
    protected var at = 0f

    // A list's pull let go at the lift: the list's fling, before the lift is seen here or after, is the drag's ([listFling]).
    private var flingTaken = false

    /** Where it is drawn now, px down from where it rests. */
    protected abstract val drawn: Float

    /** The furthest down it goes, px. */
    protected open val most: Float get() = Float.POSITIVE_INFINITY

    /** Draws it [to] px down. */
    protected abstract fun moveTo(to: Float)

    /** A finger lands, in the system's gesture edge ([inEdge]) or not: nothing is taken yet. */
    fun land(down: PointerInputChange, inEdge: Boolean) {
        held = !inEdge
        scrolled = false
        flingTaken = false
        tracker.resetTracking()
        tracker.addPointerInputChange(down)
    }

    /** Each move of that finger, whoever takes it: the speed it lets go at. */
    fun track(change: PointerInputChange) = tracker.addPointerInputChange(change)

    /** [dy] px further down (up when negative), between where it rests and [most]; returns how far it went. */
    fun follow(dy: Float): Float {
        val from = if (dragging) at else drawn
        dragging = true
        at = (from + dy).coerceIn(0f, most)
        moveTo(at)
        return at - from
    }

    /** The finger lifts: the speed (px/s, down positive) a drag, its own or a list's pull, let go at; null with none. */
    protected fun letGo(): Float? {
        held = false
        if (!dragging) return null
        val velocity = tracker.calculateVelocity().y
        tracker.resetTracking()
        flingTaken = byList && at > 0f
        dragging = false
        byList = false
        return velocity
    }

    /** A list on it: pulled down at its top, it moves the drag ([listPull]); pushed back up, the drag goes home first ([listPush]). */
    val lists = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            val push = listPush(available.y, if (byList) at else 0f, byFinger = source == NestedScrollSource.UserInput)
            return if (push == 0f) Offset.Zero else Offset(0f, follow(push))
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed.y != 0f) scrolled = true
            val pull = listPull(available.y, scrolled, byFinger = source == NestedScrollSource.UserInput, held = held)
            if (pull == 0f) return Offset.Zero
            byList = true
            return Offset(0f, follow(pull))
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (!listFling(flingTaken, byList, at)) return Velocity.Zero
            flingTaken = false
            return available
        }
    }
}

/**
 * The player dragged down ([PlayerFrame]): by a finger nothing on it took ([follow]), or by a list at its top pulled
 * further down ([lists]). It follows the finger ([dragPeek]); let go, it closes past a quarter of its [height] or on a
 * fling down ([dragCloses]), else springs back on [Motion.close] at the finger's speed. Closing into the Now bar, it is
 * held where the finger left it and the container transform takes it on with the finger's speed ([Container.letGo]);
 * falling away, it leaves from where the finger left it ([dragLetGo]).
 */
@Stable
private class PlayerDrag(private val scope: CoroutineScope) : DownDrag() {
    val offset = Animatable(0f)
    var height = 0f

    override val drawn: Float get() = offset.value

    override fun moveTo(to: Float) {
        scope.launch { offset.snapTo(to) }
    }

    /** How the frame draws the drag closing into the bar with [container] ([Container.held]), or as it is with none. */
    fun peek(container: Container?): Peek = container?.held(offset.value, height) ?: dragPeek(offset.value, height)

    /**
     * The finger lifts: a drag, its own or a list's pull, lets go ([dragLetGo]), handing its speed to the [container]
     * transform when it closes into the Now bar, at most [momentum] px/s.
     */
    fun lift(fling: Float, momentum: Float, container: Container?, reduced: Boolean, close: () -> Unit) {
        val velocity = letGo() ?: return
        when (dragLetGo(dragCloses(at, velocity, height, fling), intoBar = container != null, reduced = reduced)) {
            DragLetGo.BACK -> scope.launch { offset.animateTo(0f, Motion.close(), initialVelocity = velocity) }
            DragLetGo.INTO_BAR -> {
                container?.letGo(closeVelocity(velocity, momentum), scope)
                close()
            }
            DragLetGo.AWAY -> close()
        }
    }

    /** Back to where it rests, as the player shows again. */
    suspend fun reset() {
        dragging = false
        byList = false
        if (offset.value != 0f) offset.animateTo(0f, Motion.close())
    }
}

/**
 * The queue over the player (PQ2, user feedback 2026-11-26 item 134, as YouTube Music's): its panel ([QueuePanel]) rises
 * with a finger swiping up from the player's bottom part ([QueueSwipe]) and goes down with one dragging it down, from
 * its top or from its list at its top ([dragsDown], [lists]), pixel for pixel; let go, it settles open or shut by where
 * it is and the finger's speed ([queueSettlesOpen]) on a spring that carries that speed on. Its [state] rests on two
 * anchors ([queueAnchors]) set from where the panel shows ([anchor]).
 */
@Stable
internal class QueueDrag(private val scope: CoroutineScope) : DownDrag() {
    val state = AnchoredDraggableState(initialValue = false)

    override val most: Float get() = state.anchors.positionOf(false).takeUnless { it.isNaN() } ?: 0f

    override val drawn: Float get() = state.offset.takeUnless { it.isNaN() } ?: most

    /** How open it is, 0 to 1 ([queueShare]); read where it is drawn, as it changes every frame of a drag. */
    val share: Float get() = queueShare(state.offset, most)

    /** Whether the panel shows: open, opening, or on its way, up or down; changes only as it starts and ends. */
    val shown: Boolean by derivedStateOf { state.targetValue || share > 0f }

    override fun moveTo(to: Float) {
        // Before the panel is laid out there is nowhere to go.
        if (state.anchors.size == 0) return
        scope.launch { state.anchoredDrag { dragTo(to) } }
    }

    /** The panel's room, [closed] px from where it shows whole to the window's foot: the way it goes shut. */
    fun anchor(closed: Float) = state.updateAnchors(queueAnchors(closed), state.targetValue)

    /** The finger lifts: a drag lets go, open past half way or flung up, else shut ([queueSettlesOpen]); [fling] px/s. */
    fun lift(fling: Float) {
        val velocity = letGo() ?: return
        settle(queueSettlesOpen(at, most, velocity, fling), velocity)
    }

    /** Opens it (the queue's handle tapped, the Queue button). */
    fun open() = settle(open = true, velocity = 0f)

    /** Shuts it (back, a tap on the dim around it, a song's page opened from it). */
    fun close() = settle(open = false, velocity = 0f)

    /**
     * Settles open or shut from where it is, at [velocity] px/s (down positive), on [Motion.close]. Flung hard at an
     * anchor the spring would run past it and back; the panel stops there instead, never above open nor below shut.
     */
    fun settle(open: Boolean, velocity: Float) {
        scope.launch {
            state.anchoredDrag(open) { anchors, target ->
                animate(state.requireOffset(), anchors.positionOf(target), velocity, Motion.close()) { value, speed -> dragTo(value.coerceIn(0f, most), speed) }
            }
        }
    }
}

/**
 * The rows the player's "⋯" shows. A [song] of the library has Share (one button, Song or Lyrics asked from it when it
 * has lyrics), Send to a friend (Huddle), More like this, Keep this mood (or Stop keeping this mood, 4.2) and Move
 * to trash, as on its sheet (a file another app opened has none of them); Go to album and Go to artist when the song
 * has their pages ([album], [artist]); Make a tone when [tone] ([makesTone]), and Cut right after it when [cut]
 * ([cutsSong]); Bookmarks, the list, right after Bookmark while what plays has [bookmarks]. Keep this mood only where it
 * can keep one ([mood]): not on the live Camp's own queue, which keeps the Camp's order ([app.lyrify.player.QueueBook.moodOn]).
 * A Camp's More ([camp]) has Add to, Share, Send to a friend and Song info only.
 */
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
 * The chevron, "From Album · Name", and "⋯", which opens the player's menu as a sheet ([PlayerMenuSheet]). Outside a
 * Camp, Start a Camp's campfire before "⋯" ([onCamp], button B). Dragged down, as anywhere on it, the player follows
 * ([PlayerFrame]).
 */
@Composable
private fun PlayerTopBar(ui: PlayerUi, title: String, lyricsShare: LyricsShare?, tone: Boolean, cut: Boolean, onClose: () -> Unit, onRoute: (PlayerRoute) -> Unit, onCamp: (() -> Unit)?) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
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
        val queueName = ui.queue.name ?: ui.queue.source.name.takeIf { ui.queue.source.kind == SourceKind.HUDDLE } ?: sourceLabel(context, ui.queue.source, ui.queue.items.size)
        val name = if (ui.item.suggested == Suggested.AUTOPLAY) stringResource(R.string.suggest_from_autoplay, queueName) else queueName
        val bold = if (ui.item.suggested == Suggested.AUTOPLAY) stringResource(R.string.suggest_autoplay) else name
        Text(
            fromLine(stringResource(R.string.player_from, name), bold, MaterialTheme.colorScheme.onSurface),
            style = SourceStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        onCamp?.let { CampfireButton(it) }
        ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.player_more), { menu = true })
    }
    if (menu) PlayerMenuSheet(ui, title, lyricsShare, tone, cut, onDismiss = { menu = false }, onRoute = onRoute)
}

/**
 * The player's "⋯": the song sheet ([SongMenuSheet], user feedback 2026-11-25 item 86; every list's since 4.3) with
 * [playerMenuRows]'s rows, each closing the sheet and doing what it did in the old menu. "Song info and tags" opens Song
 * info, which has Edit tags at its foot. A file another app opened has no head, as it is not in the library.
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
) {
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    val song = ui.song
    val album = song?.let(::albumKey)
    val pages = song?.let { ui.library?.artistsOf(it) }.orEmpty().map { it.name }
    val liveCamp by CampPart.liveCamp.collectAsStateWithLifecycle()
    val rows = playerMenuRows(
        song != null,
        album != null,
        pages.isNotEmpty(),
        tone,
        cut,
        bookmarks = rememberPlayingMarks(ui).isNotEmpty(),
        mood = !onLiveCamp(ui.queue, liveCamp),
        camp = camp,
    )
    SongMenuSheet(
        song = song,
        title = title,
        artists = pages,
        rows = rows,
        onArtist = { name -> onDismiss(); nav.open(Page.Artist(name)) },
        onAlbum = album?.let { at -> { onDismiss(); nav.open(Page.Album(at)) } },
        onShareLyrics = lyricsShare?.let { { onDismiss(); onRoute(PlayerRoute.SHARE_LYRICS) } },
        onDismiss = onDismiss,
        player = ui,
    ) { row ->
        onDismiss()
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
internal fun LyricsPanel(ui: PlayerUi, enabled: Boolean, onFlipBack: () -> Unit, onSeek: (Long) -> Unit, onPlay: () -> Unit, onRoute: (PlayerRoute) -> Unit) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val path = ui.item.song.path
    val entry = LocalLyrics.current.ledger.entries[path]
    val book = knownBookPart(path, ui.library)
    val lyrics = rememberSongLyrics(path, LocalLyrics.current.ledger.entries, book)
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
                    lyrics == PanelLyrics.Finding -> StatusPill(stringResource(R.string.player_finding_lyrics), tone = null, leading = { BrandGlyph(width = 12.dp, sweeping = true) })
                    entry != null -> StatusPill(entry.status)
                }
            }
            if (book == false) {
                AaButton(enabled) { onRoute(PlayerRoute.LYRICS_TEXT) }
                LyrifyButton(stringResource(R.string.player_full_screen), {
                    StatsGraph.interactions(context).lyrics(path)
                    nav.show(FullScreen.FullLyrics)
                }, kind = ButtonKind.GHOST, icon = R.drawable.ic_open_in_full, compact = true, enabled = enabled)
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
                PanelLyrics.Finding -> PanelState(stringResource(R.string.player_finding_lyrics), sweeping = true, action = null)
                // Search myself needs the library's song, as on full screen.
                PanelLyrics.None -> PanelState(stringResource(R.string.player_no_lyrics), action = if (ui.song != null) ({ onRoute(PlayerRoute.SEARCH_LYRICS) }) else null)
                PanelLyrics.Book -> PanelState(stringResource(R.string.book_no_lyrics), action = null)
                null -> Unit
            }
            CoverChip(ui, Modifier.align(Alignment.BottomEnd).padding(10.dp), enabled, onFlipBack)
        }
    }
    quote.value?.let { QuoteSheet(it) { quote.value = null } }
}

/** The panel's state: the brand glyph (sweeping while lyrics are being found), [title], and Search when there is an [action]. */
@Composable
internal fun PanelState(title: String, sweeping: Boolean = false, action: (() -> Unit)?) {
    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
        BrandGlyph(width = 28.dp, sweeping = sweeping)
        Text(title, style = LyricsStateTitle, textAlign = TextAlign.Center)
        if (action != null) LyrifyButton(stringResource(R.string.player_search_lyrics), action, kind = ButtonKind.SECONDARY, icon = R.drawable.ic_search, compact = true)
    }
}

/** The round cover chip in the panel's corner: the visible twin of the flip back. */
@Composable
private fun CoverChip(ui: PlayerUi, modifier: Modifier, enabled: Boolean, onFlipBack: () -> Unit) {
    val chrome = LocalChromeColors.current
    val label = stringResource(R.string.player_show_cover, ui.named?.title ?: ui.item.song.path.substringAfterLast('/'))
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

/** The queue's handle at the player's foot: the dash alone (fx10, the owner's 4.2 r7), the next song for TalkBack only. */
private val QUEUE_HANDLE = 16.dp

/** How much the player shrinks back behind the queue open (.pbody, 6%). */
internal const val QUEUE_BEHIND_SHRINK = 0.06f

/** The queue's panel's room from the status bar, the screen's sides and the navigation bar (.qpanel, 8 px). */
private val QUEUE_GAP = 8.dp
