package app.lyrify.ui

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.huddle.HuddleGraph
import app.lyrify.lyrics.Removal
import app.lyrify.media.CurrentTrack
import app.lyrify.media.NowPlaying
import app.lyrify.overnight.AiHold
import app.lyrify.overnight.AiQueue
import app.lyrify.overnight.audioWithoutLyrics
import app.lyrify.player.PlayerExtras
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.TargetKind
import app.lyrify.tones.ToneListStore
import app.lyrify.tones.TonesState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

/**
 * Lyrics as every page sees them (2.0's state, gathered by the shell): the ledger, how plain lyrics get timed, Remove
 * lyrics, and Retry failed ([connected]: the listener runs the retries). [notWatching]: notification access is on but
 * KJB can't see the music app.
 */
@Stable
data class LyricsUi(
    val ledger: LedgerState,
    val timing: PlainTiming,
    val removal: RemovalState,
    val connected: Boolean,
    val retrying: Boolean,
    val onRetryFailed: () -> Unit,
    val notWatching: Boolean,
    val onOpenNotificationAccess: () -> Unit,
)

/** The shell's [LyricsUi]. */
val LocalLyrics = compositionLocalOf<LyricsUi> { error("No LyricsUi: AppShell provides it") }

/**
 * The app once set up: each dock tab with its own page stack ([Navigator], kept across a turn of the phone), the Now bar
 * and the dock over Library, Playlists, Search and Tools' root, Tools pages as full screens, and the full-screen views
 * over everything. Every page and view is drawn by its entry composable in its owner's file; this file only routes. Back
 * closes a sheet, dialog or menu first (their own windows), then a view, then a page, then walks back through the tab
 * history. The app reopens on the last tab ([Settings.nav]) while the bar holds it, on the page a notification names
 * ([destination]), or on the tab a launcher shortcut names ([tab]). What [checkAnswers] say shows here, also once Check
 * these has closed or the phone has turned. The bar holds what the user chose (Settings > Display > Bottom bar, KJB 3.1),
 * each item with its own stack, and can hide while a page scrolls ([DockHide]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppShell(
    settings: Settings,
    onSettings: ((Settings) -> Settings) -> Unit,
    ledger: LedgerState,
    counts: Map<LyricsStatus, Int>,
    checks: Int,
    ledgerRead: Boolean,
    track: CurrentTrack?,
    connected: Boolean,
    ai: AiState,
    aiActions: AiActions,
    grants: Grants,
    versionName: String,
    checkActions: CheckActions,
    checkAnswers: CheckAnswers,
    onRetryFailed: () -> Unit,
    onRemove: suspend (String) -> Removal,
    destination: Page?,
    onDestinationOpened: () -> Unit,
    view: FullScreen? = null,
    onViewOpened: () -> Unit = {},
    tab: DockTab? = null,
    onTabOpened: () -> Unit = {},
) {
    val display = settings.display
    val offers = rememberDockOffers()
    // Downloads and Books stay on until the phone says it can't offer them; Search and Tools are always in reach.
    val items = remember(display.dock, offers) { dockItems(display.dock, offers::offers) }
    val reachable = remember(items) { items.toSet() + DockTab.SEARCH + DockTab.TOOLS }
    val context = LocalContext.current
    val lastTab = dockStart(remember(context) { StartCopy.tab(context) }, items)
    val nav = rememberNavigator(lastTab) { NavState.start(lastTab) }
    val state = nav.state
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val density = LocalDensity.current
    val holder = rememberSaveableStateHolder()
    val reduced = LocalReducedMotion.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var bottom by remember { mutableStateOf(0.dp) }
    // Where the Now bar's end of the container transform sits in the window, its top in px: the player's card ends there.
    val barTop = remember { Kept(Float.NaN) }
    // The page layer moves as its stack changes; a back swipe seeks it toward the page it goes back to.
    val pages = remember { SeekableTransitionState(pageLayerOf(state)) }
    val swipe = remember { BackSwipe() }

    val timing = PlainTiming.of(ai.supported, ai.enabled)
    val removal = rememberRemoval(ledger, track?.player, onRemove, toasts)
    // The queue sweep's progress changes once per song it looks up: the shell reads only whether it retries (Companion
    // Now reads the rest), so a step redraws nothing here (area council u1).
    val sweep = NowPlaying.sweep.collectAsStateWithLifecycle()
    val retrying by remember { derivedStateOf { sweep.value?.retrying == true } }
    val lyrics = LyricsUi(
        ledger = ledger,
        timing = timing,
        removal = removal,
        connected = connected,
        retrying = retrying,
        onRetryFailed = onRetryFailed,
        notWatching = grants.access.notifications && !connected,
        onOpenNotificationAccess = grants.onOpenNotificationAccess,
    )
    // Songs waiting for the AI need a look at their files: off the main thread, while the AI is on, and only where they
    // show (Tools' AI row, the AI page, Companion Now's tile) or the dock's dot needs them (the AI held as not allowed).
    // They are counted once at the start too, once the ledger is read, and nothing is said of them until then, never
    // "All done" first. A ledger write during a sweep looks at no file meanwhile; the last counts stay until a new count
    // as they show again (area council u1).
    val aiCounted = state.aiWaitingShows || ai.hold == AiHold.NOT_ALLOWED
    val aiCounts = produceState<Pair<Int, Int>?>(null, ledger, ledgerRead, ai.enabled, aiCounted) {
        if (ledgerRead && ai.enabled && (aiCounted || value == null)) {
            value = withContext(Dispatchers.IO) {
                val at = System.currentTimeMillis()
                AiQueue.of(ledger, at, ::audioWithoutLyrics).size to AiQueue.doneSince(ledger, at - DAY_MS)
            }
        }
    }.value
    val dupes by rememberDuplicates().state.collectAsStateWithLifecycle()
    val tones by remember(context) { ToneListStore.of(context).state }.collectAsStateWithLifecycle(TonesState())
    // Bookmarks' count once they are read: a place kept as music plays changes no count, so it redraws nothing here.
    val bookmarks by remember(context) {
        PlayerExtras.of(context).state.combine(PlayerExtras.of(context).ready) { state, read -> state.bookmarks.values.sumOf { it.size }.takeIf { read } }
    }.collectAsStateWithLifecycle(null)
    val rows = toolRows(checks, dupesView(dupes), dupes.badge, tones.tones.size, coversTagsRow(), ai, aiCounts?.first, downloadsRow(), rememberTrashSongs(), bookmarks, huddleRow())
    val own = rememberOwnNow()
    val followed by NowPlaying.followed.collectAsStateWithLifecycle()
    val other = rememberOtherSession(followed?.takeIf { grants.access.notifications })
    val otherPlayback = other?.playback
    val bar = nowBarShows(own.now, track, otherPlayback?.playing == true)
    val backup = rememberBackupActions { on -> onSettings { it.copy(backup = it.backup.copy(automatic = on)) } }
    val ime = WindowInsets.isImeVisible
    val slot = bottomSlot(nav.selectionBar != null, state.chrome, ime, fullScreen = state.views.isNotEmpty())
    val barOnScreen = slot == BottomSlot.BAR_AND_DOCK && bar != NowBarShows.Hidden
    val chromeStill = rememberChromeStill(slot != BottomSlot.NONE, state.views, barOnScreen, reduced)
    val dot = toolsDot(checks, dupes.badge, aiAttention(ai, aiCounts?.first))
    // The bar's Huddle item pings while a friend plays now, and every header's Huddle shows it too (LocalDockBar); read
    // only where they show, so nothing else redraws.
    val huddleLive = rememberHuddleLive()
    // Hide while scrolling: never during the tour or for TalkBack; back on another item, page or Library tab, on a
    // selection or the keyboard (a full-screen view over it leaves it as it is, so the player closes into the bar where it is).
    val hide = rememberDockHide()
    val exploring = rememberTouchExploring()
    // Double-tap to favourite over the pages and the views (DoubleTap.kt).
    val doubleTaps = rememberDoubleTaps()
    val hides = display.hideDockOnScroll && LocalTour.current?.state == null && !exploring
    SideEffect { hide.on = hides }
    LaunchedEffect(state.tab, state.pages, state.libraryTab, nav.selectionBar != null, ime, hides) { hide.show() }

    // First: what opens below goes by the bar.
    LaunchedEffect(items, reachable) { nav.dock(items, reachable) }

    // The tab KJB opens on next time: written as KJB leaves the screen, not at each dock switch (area council u1).
    LastTabAtStop(nav)
    // A notification's tap (the AI's: Tools > AI lyrics), also on a cold start.
    LaunchedEffect(destination) {
        destination?.let {
            nav.open(it)
            onDestinationOpened()
        }
    }
    // The widget's cover: the player, also on a cold start.
    LaunchedEffect(view) {
        view?.let {
            nav.show(it)
            onViewOpened()
        }
    }
    // A launcher shortcut's tab (Search, its field focused), also on a cold start.
    LaunchedEffect(tab) {
        tab?.let {
            nav.select(it)
            onTabOpened()
        }
    }
    LaunchedEffect(checkAnswers) {
        checkAnswers.messages.collect { toasts.say(resources, it) }
    }
    // The interaction log: each album, artist and playlist page asked for, once (a song's Song info is noted where it opens).
    LaunchedEffect(nav) {
        val interactions = StatsGraph.interactions(context)
        snapshotFlow { nav.opened }.collect { opened -> opened.page?.let(::targetOf)?.takeIf { it.kind != TargetKind.FOLDER }?.let(interactions::opened) }
    }
    // The page layer follows every move, and Back over it (pages and the tab history).
    PagesBack(nav, pages, swipe, reduced)
    // The tour walks round the shell with its navigator once its pages rest, and points at what it has (the Now bar, a
    // song in KJB's player).
    TourShell(nav, bar) { pages.currentState.takeIf { it == pages.targetState } }

    // Huddle's photos on every face (4.3, av1), read off the main thread.
    val photos by remember(context) { HuddleGraph.photos(context).shown }.collectAsStateWithLifecycle()
    // The song KJB plays shows as playing in the lists, while the Now bar shows KJB's own song (not another app's).
    CompositionLocalProvider(
        LocalNavigator provides nav,
        LocalLyrics provides lyrics,
        // Told apart by which ledger it is: comparing entries would walk every song's on each write.
        LocalLedger provides remember { mutableStateOf(lyrics.ledger, referentialEqualityPolicy()) }.apply { value = lyrics.ledger },
        LocalPlayingPath provides (bar as? NowBarShows.Own)?.now?.path,
        LocalDockBar provides DockBar(items, dot, offers, huddleLive),
        LocalDoubleTaps provides doubleTaps,
        LocalPhotos provides photos,
    ) {
        SharedTransitionLayout(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).doubleTapHost(doubleTaps)) {
            // The page layer with its Now bar and dock: under the views, but over the views a back swipe from a page
            // goes back to (the player it was opened from), shrinking to show them.
            val overViews = swipe.taking is BackTaking.Pages
            Box(Modifier.fillMaxSize().zIndex(if (overViews) 2f else 0f).backPeek(swipe) { swipe.taking is BackTaking.Pages }) {
                CompositionLocalProvider(LocalShellChrome provides ShellChrome(bottom)) {
                    // Every page's scrolls pass here on their way up, for Hide while scrolling; nothing is taken from them.
                    Box(Modifier.fillMaxSize().nestedScroll(hide)) {
                        PageLayers(pages, swipe, rtl, reduced, order = items, reachable = reachable) { shown ->
                            // Each page keeps its scroll and its fields while pages are pushed over it, and across a turn of the phone.
                            holder.SaveableStateProvider(shown.key) {
                                when (val page = shown.stack.lastOrNull()) {
                                    null -> when (shown.tab) {
                                        DockTab.LIBRARY -> LibraryPage()
                                        DockTab.PLAYLISTS -> PlaylistsPage()
                                        DockTab.QUEUES -> QueuePage(Page.Queues, root = true)
                                        DockTab.FAVOURITES -> CollectionPage(Page.BuiltIn(BuiltInList.FAVOURITES), root = true)
                                        DockTab.DOWNLOADS -> DownloadsPage(onBack = null)
                                        DockTab.BOOKS -> BooksPage()
                                        DockTab.INSIGHTS -> ListeningPage(Page.Listening, root = true)
                                        DockTab.HUDDLE -> HuddlePage(onBack = null)
                                        DockTab.SEARCH -> SearchPage()
                                        DockTab.TOOLS -> ToolsScreen(rows, nav::open)
                                    }
                                    else -> PageContent(page, settings, onSettings, grants, ai, aiActions, aiCounts?.first, aiCounts?.second ?: 0, counts, backup, versionName, checkActions, checkAnswers)
                                }
                            }
                        }
                    }
                }
                BottomChrome(
                    modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { bottom = with(density) { it.height.toDp() } },
                    barTop = barTop,
                    slot = slot,
                    still = chromeStill,
                    hidden = hides && hide.hidden,
                    selection = nav.selectionBar,
                    bar = {
                        // A Camp's Rejoin and Filling in bars sit on the Now bar (CampScreen.kt).
                        Column {
                            CampBars()
                            NowBar(
                                shows = bar,
                                ledger = ledger,
                                other = otherPlayback,
                                onOpen = { nav.show(if (bar is NowBarShows.Own) FullScreen.Player else FullScreen.CompanionNow) },
                                onPlayPause = barPlayPause(bar, own::playPause, otherPlayback, other?.let { session -> session::playPause }),
                                progress = { own.progress },
                                friend = { NowBarFriend(it.title, it.artist) },
                            )
                        }
                    },
                    dock = { Dock(items, state.tab, display.dockStyle, dot = dot, onSelect = nav::select, capsule = Modifier.tourChrome(), itemTarget = { Modifier.tourTarget(dockStop(it)) }, live = huddleLive.value.playing.isNotEmpty()) },
                )
            }
            // The views a back swipe from a page goes back to dim under it as the page does over a view.
            if (overViews) Box(Modifier.fillMaxSize().zIndex(1.5f).drawBehind { drawRect(Color.Black, alpha = backPeek(swipe.progress, swipe.fromLeft, size.width).dim) })

            ViewsBack(nav, swipe, reduced)
            val preview = (swipe.taking as? BackTaking.Pages)?.views.orEmpty()
            ViewLayers(state.views, preview, barOnScreen, swipe, reduced, barTop) { view ->
                when (view) {
                    FullScreen.Player -> PlayerView(settings)
                    FullScreen.FullLyrics -> FullLyricsView()
                    is FullScreen.SyncEditor -> SyncEditorView(view)
                    is FullScreen.EditTags -> EditTagsView(view)
                    is FullScreen.EditAlbum -> EditAlbumView(view)
                    FullScreen.Equalizer -> EqualizerView()
                    is FullScreen.Story -> StoryView(view)
                    is FullScreen.CampRecap -> CampRecapView(view)
                    FullScreen.CompanionNow -> CompanionNowScreen(
                        ledger = ledger,
                        track = track,
                        connected = connected,
                        timing = timing,
                        checks = checks,
                        aiTile = aiTile(ai, aiCounts?.first),
                        removal = removal,
                        banner = { LyricsBanners(lyrics, Modifier) },
                        onRetryFailed = onRetryFailed,
                        onOpenChecks = { nav.open(Page.Check(it)) },
                        onOpenAi = { nav.open(Page.Ai) },
                        onClose = { nav.close(FullScreen.CompanionNow) },
                    )
                }
            }
            HeartPops(doubleTaps, Modifier.zIndex(HEARTS_Z))
        }
        RemoveLyricsDialog(removal)
        // The sync editor's "Synced lyrics saved" and its Undo (P3).
        LyricsUndoOffers()
        // A Camp: what it says once, the host's answer to Ask to skip, a song tapped in a Camp, another version of its song.
        CampHost()
        // What's new after an update, once, at a calm moment (WhatsNew.kt).
        WhatsNewHost(settings.nav.whatsNewSeen, settings.nav.tourSeen, rememberCampView().phase, onSettings)
    }
    // A page that left its stack forgets its saved scroll and fields.
    var kept by remember { mutableStateOf(state) }
    LaunchedEffect(state.stacks) {
        (pageKeys(kept) - pageKeys(state)).forEach(holder::removeState)
        kept = state
    }
}

/** A page above a tab's root, drawn by its owner's entry composable. */
@Composable
private fun PageContent(
    page: Page,
    settings: Settings,
    onSettings: ((Settings) -> Settings) -> Unit,
    grants: Grants,
    ai: AiState,
    aiActions: AiActions,
    aiWaiting: Int?,
    aiDoneToday: Int,
    counts: Map<LyricsStatus, Int>,
    backup: BackupActions,
    versionName: String,
    checkActions: CheckActions,
    checkAnswers: CheckAnswers,
) {
    val nav = LocalNavigator.current
    val lyrics = LocalLyrics.current
    val back = { nav.back() }
    when (page) {
        is Page.Songs -> SongsPage(page)
        Page.FoldersToSkip -> FoldersToSkipPage()
        Page.HiddenSongs -> HiddenSongsPage()
        Page.SplitArtists -> SplitArtistsPage()
        is Page.CollectionPages -> CollectionPage(page)
        is Page.QueuePages -> QueuePage(page)
        is Page.ListeningPages -> ListeningPage(page)
        is Page.SuggestionPages -> SuggestionPage(page)
        Page.NeverSuggest -> NeverSuggestPage()
        Page.SuggestionsHealth -> SuggestionsHealthPage()
        is Page.SearchAll -> SearchAllPage(page)
        is Page.Check -> CheckScreen(lyrics.ledger, lyrics.timing, checkActions, checkAnswers, page.path) { back() }
        Page.Duplicates -> DuplicatesPage { back() }
        Page.Trash -> TrashPage { back() }
        Page.Tones -> TonesPage(lyrics.ledger) { back() }
        Page.Bookmarks -> BookmarksPage { back() }
        Page.Ai -> AiPage(ai, counts, aiWaiting, aiDoneToday, aiActions, onOpenStatus = { nav.open(Page.Songs(it.group, it)) }) { back() }
        Page.Downloads -> DownloadsPage { back() }
        is Page.Huddle -> HuddlePage { back() }
        is Page.HuddlePages -> HuddleHistoryPage(page)
        Page.CoversTags -> CoversTagsPage()
        Page.TagHistory -> TagHistoryPage()
        is Page.Settings -> SettingsScreen(settings, onSettings, grants, ai, aiActions, backup, versionName, onOpen = nav::open, section = page.section) { back() }
        Page.LibraryTabs -> LibraryTabsScreen(settings, onSettings) { back() }
        is Page.BottomBar -> BottomBarScreen(settings, onSettings, page.found) { back() }
        is Page.WidgetSettings -> WidgetSettingsScreen(settings, onSettings, onOpen = nav::open, found = page.found) { back() }
        Page.Licences -> LicencesPage()
        is Page.Licence -> LicencePage(page)
    }
}

/**
 * Keeps the tab [nav] shows for the next start ([StartCopy]) each time KJB leaves the screen: a dock switch writes
 * nothing. A turn of the phone keeps the tab anyway (the navigator is saved), and Android ends KJB's process only after
 * it has left the screen.
 */
@Composable
internal fun LastTabAtStop(nav: Navigator) {
    val context = LocalContext.current
    LifecycleStartEffect(nav, context) {
        onStopOrDispose { StartCopy.write(context, nav.state.tab) }
    }
}

/**
 * The one-line banners a page shows under its top bar, each with a button that opens its sheet: the song list
 * unreadable, and (with [listener]) KJB not seeing the music app while notification access is on.
 */
@Composable
fun LyricsBanners(lyrics: LyricsUi, modifier: Modifier = Modifier, listener: Boolean = true) {
    var sheet by remember { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme
    val brand = LocalBrandColors.current
    val reduced = LocalReducedMotion.current
    val readable = lyrics.ledger.readable
    val watching = !listener || !lyrics.notWatching
    // Each banner opens and closes its own room, so the page under it moves smoothly, never at once.
    AnimatedVisibility(!readable || !watching, enter = expandIn(reduced), exit = shrinkOut(reduced)) {
        Column(modifier) {
            AnimatedVisibility(!readable, enter = expandIn(reduced), exit = shrinkOut(reduced)) {
                Banner(R.drawable.ic_warning, stringResource(R.string.ledger_unreadable_title), stringResource(R.string.banner_why), colors.errorContainer, colors.onErrorContainer, onAction = { sheet = WHY })
            }
            AnimatedVisibility(!watching, enter = expandIn(reduced), exit = shrinkOut(reduced)) {
                Banner(
                    R.drawable.ic_link_off,
                    stringResource(R.string.listener_not_connected_title),
                    stringResource(R.string.banner_fix),
                    brand.highlightContainer,
                    brand.onHighlightContainer,
                    onAction = { sheet = FIX },
                    modifier = Modifier.padding(top = if (!readable) 8.dp else 0.dp),
                )
            }
        }
    }
    when (sheet) {
        WHY -> HelpSheet(stringResource(R.string.ledger_unreadable_title), stringResource(R.string.ledger_unreadable)) { sheet = null }
        FIX -> HelpSheet(
            stringResource(R.string.listener_not_connected_title),
            stringResource(R.string.listener_not_connected),
            action = stringResource(R.string.setup_notifications_action),
            onAction = lyrics.onOpenNotificationAccess,
        ) { sheet = null }
    }
}

/** Double-tap to favourite's hearts draw over the page layer (at most 2) and the views. */
private const val HEARTS_Z = 3f
private const val DAY_MS: Long = 24 * 60 * 60_000L

private const val WHY = "why"
private const val FIX = "fix"
