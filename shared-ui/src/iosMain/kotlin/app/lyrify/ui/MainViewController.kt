package app.lyrify.ui

import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.uikit.LocalUIViewController
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import androidx.compose.ui.zIndex
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Invites
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockTab
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.ThemeChoice
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.camp_notice_knock
import app.lyrify.sharedui.huddle_notice_sent
import app.lyrify.sharedui.tools_bookmarks
import app.lyrify.sharedui.tools_bookmarks_none
import app.lyrify.sharedui.tour_open_player
import app.lyrify.sharedui.tour_play_song
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import platform.Foundation.NSLog
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIViewController

/**
 * KJB's one Compose root on the iPhone: [content] under a live LocalToasts ([KjbRoot]), as setKjbContent on Android.
 * AndroidChromeTest's root rule keeps the raw root APIs to this file and Android's.
 */
internal fun kjbViewController(content: @Composable () -> Unit): UIViewController = ComposeUIViewController { KjbRoot(content) }

/** What [kjbViewController] shows; PlatformUiIosTest composes it alone, as an iPhone test cannot draw a controller. */
@Composable
internal fun KjbRoot(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalToasts provides rememberToastState(LocalAccessibilityManager.current)) { content() }
}

/** A Huddle invite link that opened KJB, until the shell has shown it, as Android's MainActivity keeps it. */
internal val openedInvite = MutableStateFlow<String?>(null)

/** A [link] iOS opened KJB with (KJBApp.swift): an invite is kept until the shell shows it, anything else opens nothing. */
fun openLink(link: String) {
    if (Invites.opens(link, IosHuddleGraph.graph().hosts)) openedInvite.value = link
}

/** The iPhone app (iosApp/Sources/KJBApp.swift): onboarding's Welcome, then You're ready, then the shell ([IosApp]). */
@Suppress("FunctionName") // Swift calls it like a type, Compose Multiplatform's convention
fun MainViewController(): UIViewController {
    coverPort = IosCovers
    uiGraph = IosUiGraph
    // The songs are read while onboarding shows, and KJB's folder is in the Files app from the first launch.
    IosLibraryGraph.graph()
    return kjbViewController {
        IosApp()
        WindowTheme()
        // Here, not in [IosApp], which tests show: an iPhone test has no app to notify for.
        LaunchedEffect(Unit) { IosHuddleGraph.graph().show(IosNotices(sent = getString(Res.string.huddle_notice_sent), knock = getString(Res.string.camp_notice_knock))) }
    }.apply { overrideUserInterfaceStyle = interfaceStyleOf(IosSettings.now()?.display?.theme ?: ThemeChoice.SYSTEM) }
}

/**
 * Onboarding, once (setupDone, kept in the settings as Android's shell keeps it), then the shell ([IosShell]) with the
 * tour over it: once, by itself after Take the tour, and again from Settings. All of it in the theme Settings has.
 */
@Composable
internal fun IosApp() {
    // From the file itself for the first frame. Neither Welcome nor the shell until it can be read: the defaults standing
    // in while the phone is still locked would show Welcome to someone who finished it.
    val settings = remember { IosSettings.read() }.collectAsState(remember { IosSettings.now() }).value
    LyrifyTheme(settings?.display ?: DisplaySettings()) {
        val store = IosSettings.store()
        var finished by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(finished) {
            if (finished) store.update { it.copy(nav = it.nav.copy(setupDone = true)) }
        }
        val tour = rememberSaveable(saver = Tour.Saver) { Tour() }
        LaunchedEffect(tour.ended) {
            if (tour.ended) store.update { it.copy(nav = it.nav.copy(tourSeen = true)) }
        }
        if (settings == null) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        } else if (!settings.nav.setupDone && !finished) {
            OnboardingScreen(
                access = Access(notifications = false, allFiles = true),
                setupDone = false,
                grants = false,
                appName = "KJB",
                onOpenAllFilesAccess = {},
                onOpenNotificationAccess = {},
                onOpenAppInfo = {},
                onLeave = null,
                onFinish = { declinesTour ->
                    if (declinesTour) tour.decline()
                    finished = true
                },
            )
        } else {
            // It opens by itself once the library has been read, so it points at real songs.
            val libraryRead = LocalUiGraph.current.library.collectAsState().value !is LibraryState.Loading
            LaunchedEffect(settings.nav.tourSeen, tour.ended, libraryRead) {
                if (tourStarts(settings.nav.tourSeen, tour.ended, tour.state != null, libraryRead)) tour.start()
            }
            CompositionLocalProvider(LocalTour provides tour) { IosShell(settings) }
        }
    }
}

/**
 * The bottom bar holding the tabs [settings] switch on that the graph's features offer, Books only while the library holds
 * a book ([booksOffered]), over their pages as Android's shell draws them: Library, Playlists and Favourites (U4b), Search
 * (U4d), Huddle (U2h-a), Queues and Books (U3h). Over the bar is the Now bar, which opens the player (U3h). Tools has a row
 * for each of its pages the iPhone has (U4e). The Camp's bars, messages, sheets and recap are in it too (U2h-b); without
 * [UiFeatures.camp] none of them shows.
 */
@Composable
private fun IosShell(settings: Settings) {
    val features = LocalUiGraph.current.features
    val display = settings.display
    val offers = DockOffers(features.downloads, booksOffered(LocalUiGraph.current.library.collectAsState().value))
    val nav = rememberNavigator(DockTab.LIBRARY, has = ::hasScreen, offers = features::offers) { NavState.start(DockTab.LIBRARY) }
    val items = remember(display.dock, features, offers) { dockItems(display.dock) { features.offers(it) && offers.offers(it) } }
    val reachable = remember(items) { items.toSet() + DockTab.SEARCH + DockTab.TOOLS }
    val pages = remember { SeekableTransitionState(pageLayerOf(nav.state)) }
    val swipe = remember { BackSwipe() }
    val holder = rememberSaveableStateHolder()
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    var bottom by remember { mutableStateOf(0.dp) }
    val barTop = remember { Kept(Float.NaN) }
    val ledger = remember { mutableStateOf(LedgerState()) }
    val doubleTaps = rememberDoubleTaps()
    var addMusic by rememberSaveable { mutableStateOf(false) }
    val own = rememberOwnNow()
    val bar = nowBarShows(own.now, other = null, otherPlaying = false)
    val ime = WindowInsets.ime.getBottom(density) > 0
    // Tools' pages are full screens, as on Android, but Huddle and its pages: a friend's song plays there, and needs the Now bar.
    val top = nav.state.pages.lastOrNull()
    val slot = bottomSlot(nav.selectionBar != null, nav.state.chrome || top is Page.Huddle || top is Page.HuddlePages, ime, fullScreen = nav.state.views.isNotEmpty())
    val barOnScreen = slot == BottomSlot.BAR_AND_DOCK && bar != NowBarShows.Hidden
    val chromeStill = rememberChromeStill(slot != BottomSlot.NONE, nav.state.views, barOnScreen, reduced)
    val huddleLive = rememberHuddleLive()
    // Hide while scrolling, as on Android: never during the tour or for VoiceOver.
    val hide = rememberDockHide()
    val hides = display.hideDockOnScroll && LocalTour.current?.state == null && !rememberTouchExploring()
    SideEffect { hide.on = hides }
    LaunchedEffect(nav.state.tab, nav.state.pages, nav.state.libraryTab, nav.selectionBar != null, ime, hides) { hide.show() }
    LaunchedEffect(items, reachable) { nav.dock(items, reachable) }
    // The tour walks round the shell once its pages rest.
    TourShell(nav, bar) { pages.currentState.takeIf { it == pages.targetState } }
    CompositionLocalProvider(
        LocalNavigator provides nav,
        LocalLedger provides ledger,
        LocalPlayingPath provides (bar as? NowBarShows.Own)?.now?.path,
        LocalDockBar provides DockBar(items, offered = offers, huddleLive = huddleLive),
        LocalDoubleTaps provides doubleTaps,
        LocalPhotos provides rememberHuddle().photos.shown.collectAsState().value,
    ) {
        TourHost {
            PagesBack(nav, pages, swipe, reduced)
            SharedTransitionLayout(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).doubleTapHost(doubleTaps)) {
                // Under the views, but over the views a back swipe from a page goes back to, as on Android.
                val overViews = swipe.taking is BackTaking.Pages
                // Under an open view it says nothing: VoiceOver reaches what is covered too.
                Box(
                    Modifier
                        .fillMaxSize()
                        .zIndex(if (overViews) 2f else 0f)
                        .backPeek(swipe) { overViews }
                        .inertUnless { swipe.pagesTakeTouches(nav.state) }
                        .then(if (nav.state.views.isEmpty()) Modifier else Modifier.clearAndSetSemantics {}),
                ) {
                    CompositionLocalProvider(LocalShellChrome provides ShellChrome(bottom), LocalLayerPlace provides if (nav.state.views.isEmpty()) LayerPlace.TOP else LayerPlace.COVERED) {
                        Box(Modifier.fillMaxSize().nestedScroll(hide)) {
                            PageLayers(pages, swipe, LocalLayoutDirection.current == LayoutDirection.Rtl, reduced, order = items, reachable = reachable) { shown ->
                                holder.SaveableStateProvider(shown.key) {
                                    // Nothing tells KJB of a song copied in while it is in front. A tab stays composed behind the others,
                                    // so each page looks each time it comes to the front, not once. Library also looks when it is pulled down.
                                    val shows = LocalLayerHeaded.current
                                    LaunchedEffect(shows) { if (shows) IosLibraryGraph.graph().repository.look() }
                                    val page = shown.stack.lastOrNull()
                                    if (page != null) screenOf(page)?.invoke(settings) else when (shown.tab) {
                                        DockTab.LIBRARY -> {
                                            // For the person already on it. A look gives no answer: the ring stays long enough to be seen.
                                            var looking by remember { mutableStateOf(false) }
                                            LaunchedEffect(looking) {
                                                if (!looking) return@LaunchedEffect
                                                IosLibraryGraph.graph().repository.look()
                                                delay(LOOK_SHOWS_MS)
                                                looking = false
                                            }
                                            val pulled = rememberPullToRefreshState()
                                            PullToRefreshBox(
                                                isRefreshing = looking,
                                                onRefresh = { looking = true },
                                                state = pulled,
                                                indicator = { PullToRefreshDefaults.Indicator(pulled, looking, Modifier.align(Alignment.TopCenter).statusBarsPadding()) },
                                            ) {
                                                LibraryPage(
                                                    tabsMark = Modifier.tourTarget(TourStop.TABS),
                                                    barMark = { tab -> Modifier.tourTarget(dockStop(tab)) },
                                                    songMark = { title, tap -> Modifier.tourTarget(TourStop.SONG, stringResource(Res.string.tour_play_song, title), tap) },
                                                    onAddMusic = { addMusic = true },
                                                )
                                            }
                                        }
                                        DockTab.PLAYLISTS -> PlaylistsPage()
                                        DockTab.QUEUES -> QueuePage(Page.Queues, root = true)
                                        DockTab.BOOKS -> BooksPage()
                                        DockTab.FAVOURITES -> CollectionPage(Page.BuiltIn(BuiltInList.FAVOURITES), root = true)
                                        DockTab.SEARCH -> SearchPage()
                                        DockTab.HUDDLE -> HuddlePage(onBack = null)
                                        DockTab.TOOLS -> {
                                            val bookmarks = rememberBookmarkCount()?.let { if (it > 0) EntryLine.Count(Res.plurals.tools_bookmarks, it) else EntryLine.Text(Res.string.tools_bookmarks_none) }
                                            val huddle = huddleRow()
                                            ToolsScreen(listOf(ToolRow(Tool.BOOKMARKS, bookmarks), ToolRow(Tool.HUDDLE, huddle?.line, badge = huddle?.badge), ToolRow(Tool.SETTINGS, null)), nav::open)
                                        }
                                        else -> MainTopBar(shown.tab, under = false, backdrop = null)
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
                        previewed = overViews,
                        hidden = hides && hide.hidden,
                        selection = nav.selectionBar,
                        bar = {
                            val openBar = { nav.show(FullScreen.Player) }
                            Column {
                                CampBars()
                                NowBar(
                                    shows = bar,
                                    ledger = ledger.value,
                                    other = null,
                                    onOpen = openBar,
                                    onPlayPause = barPlayPause(bar, own::playPause, otherPlayback = null, otherToggle = null),
                                    progress = { own.progress },
                                    friend = { NowBarFriend(it.title, it.artist) },
                                    tour = Modifier.tourTarget(TourStop.NOW_BAR, stringResource(Res.string.tour_open_player), openBar),
                                )
                            }
                        },
                        // Tagged for LaunchTest: Library's own tabs share a name with one of the bar's.
                        dock = { Dock(items, nav.state.tab, display.dockStyle, dot = false, onSelect = nav::select, capsule = Modifier.tourChrome(), itemTarget = { Modifier.testTag("bar ${it.name}").tourTarget(dockStop(it)) }, live = huddleLive.value.playing.isNotEmpty()) },
                    )
                }
                if (overViews) Box(Modifier.fillMaxSize().zIndex(1.5f).drawBehind { drawRect(Color.Black, alpha = backPeek(swipe.progress, swipe.fromLeft, size.width).dim) })
                ViewsBack(nav, swipe, reduced)
                ViewLayers(nav.state.views, preview = (swipe.taking as? BackTaking.Pages)?.views.orEmpty(), barOnScreen, swipe, reduced, barTop) { view ->
                    when (view) {
                        FullScreen.Player -> PlayerView(settings)
                        FullScreen.FullLyrics -> FullLyricsView()
                        is FullScreen.CampRecap -> CampRecapView(view)
                        // Nothing on the iPhone opens another view yet.
                        else -> Unit
                    }
                }
                HeartPops(doubleTaps, Modifier.zIndex(HEARTS_Z))
            }
        }
        // Beside the tour, which must not take their Back: a sheet on the iPhone has no window of its own as on Android.
        AddMusic(addMusic) { addMusic = false }
        HuddleHost(openedInvite.collectAsState().value, onInviteTaken = { openedInvite.value = null }, onPlayer = { nav.show(FullScreen.Player) }, ledger = ledger.value)
        CampHost()
    }
    // A page that left its stack forgets its saved state.
    var kept by remember { mutableStateOf(nav.state) }
    LaunchedEffect(nav.state.stacks) {
        (pageKeys(kept) - pageKeys(nav.state)).forEach(holder::removeState)
        kept = nav.state
    }
}

/** How long the ring of a pulled-down Library turns. */
private const val LOOK_SHOWS_MS = 600L

/**
 * The phone's own parts over KJB (the clock, the keyboard, the share sheet and the pickers) light or dark as KJB's theme
 * is. Beside [IosApp], not in it: an iPhone test has no app to ask for its window.
 */
@Composable
private fun WindowTheme() {
    val theme = remember { IosSettings.read().map { it.display.theme }.distinctUntilChanged() }.collectAsState(null).value ?: return
    val controller = LocalUIViewController.current
    LaunchedEffect(theme) {
        var window = controller.view.window
        // KJB may draw before iOS puts it in its window.
        while (window == null) {
            withFrameNanos {}
            window = controller.view.window
        }
        val style = interfaceStyleOf(theme)
        controller.overrideUserInterfaceStyle = style
        window.overrideUserInterfaceStyle = style
    }
}

internal fun interfaceStyleOf(theme: ThemeChoice): UIUserInterfaceStyle = when (theme) {
    ThemeChoice.SYSTEM -> UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified
    ThemeChoice.LIGHT -> UIUserInterfaceStyle.UIUserInterfaceStyleLight
    ThemeChoice.DARK -> UIUserInterfaceStyle.UIUserInterfaceStyleDark
}

/** The screen of [page] on the iPhone, given the settings; null while it has none, no `else`, so a new page has to be placed here. */
private fun screenOf(page: Page): (@Composable (Settings) -> Unit)? = when (page) {
    is Page.CollectionPages -> { { CollectionPage(page) } }
    is Page.SearchAll -> { { SearchAllPage(page) } }
    is Page.Huddle -> {
        {
            val nav = LocalNavigator.current
            HuddlePage { nav.back() }
        }
    }
    is Page.HuddlePages -> { { HuddleHistoryPage(page) } }
    is Page.QueuePages -> { { QueuePage(page) } }
    Page.Bookmarks -> {
        {
            val nav = LocalNavigator.current
            BookmarksPage { nav.back() }
        }
    }
    is Page.Settings -> { { IosSettingsScreen(it, page.section) } }
    Page.LibraryTabs -> {
        {
            val nav = LocalNavigator.current
            LibraryTabsScreen(it, rememberSettingsChange()) { nav.back() }
        }
    }
    is Page.BottomBar -> {
        {
            val nav = LocalNavigator.current
            BottomBarScreen(it, rememberSettingsChange(), page.found) { nav.back() }
        }
    }
    Page.FoldersToSkip -> { { FoldersToSkipPage() } }
    Page.HiddenSongs -> { { HiddenSongsPage() } }
    Page.SplitArtists -> { { SplitArtistsPage() } }
    Page.Licences -> { { LicencesPage(IOS_LICENCE_ROWS) } }
    is Page.Licence -> { { IosLicencePage(page) } }
    is Page.ListeningPages, is Page.SuggestionPages,
    is Page.Songs, Page.Tones, Page.Downloads, Page.Trash, Page.Duplicates,
    is Page.Check, Page.Ai, Page.CoversTags, Page.TagHistory,
    Page.NeverSuggest, Page.SuggestionsHealth, is Page.WidgetSettings,
    -> null
}

/** Whether [page] can be opened. No row the iPhone shows leads to one without a screen (IosShellTest), so the log says so; only the kind, no names. */
private fun hasScreen(page: Page): Boolean {
    if (screenOf(page) != null) return true
    NSLog("KJB: no screen for ${page::class.simpleName} on the iPhone yet, not opened")
    return false
}
