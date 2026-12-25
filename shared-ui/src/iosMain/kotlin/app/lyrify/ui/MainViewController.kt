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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import androidx.compose.ui.zIndex
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Invites
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.IosLibraryGraph
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockItemSetting
import app.lyrify.settings.DockStyle
import app.lyrify.settings.DockTab
import app.lyrify.settings.IosSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import platform.Foundation.NSLog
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
    return kjbViewController { IosApp(DisplaySettings.DEFAULT_DOCK) }
}

/**
 * Onboarding, once (setupDone, kept in the settings as Android's shell keeps it), then the shell: the bottom bar holding
 * the tabs [dock] switches on that the graph's features offer, over their pages as Android's shell draws them. Library and
 * Playlists (U4b), Search (U4d) and Huddle (U2h-a) have their screens; any other tab offered shows its header until its
 * screens come (u-plan.md U2b), Huddle at its end. Tools is not offered until its rows come ([UiFeatures.tools]). The
 * Camp's bars, messages, sheets and recap are in it too (U2h-b); without [UiFeatures.camp] none of them shows.
 */
@Composable
internal fun IosApp(dock: List<DockItemSetting>) {
    LyrifyTheme {
        val store = IosSettings.store()
        // Neither Welcome nor the shell until settings.json is read: the defaults standing in while the phone is still
        // locked would show Welcome to someone who finished it.
        val done = remember { IosSettings.read().map { it.nav.setupDone }.distinctUntilChanged() }.collectAsState(null).value
        var finished by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(finished) {
            if (finished) store.update { it.copy(nav = it.nav.copy(setupDone = true)) }
        }
        if (done == null) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        } else if (!done && !finished) {
            OnboardingScreen(
                access = Access(notifications = false, allFiles = true),
                setupDone = false,
                grants = false,
                appName = "KJB",
                onOpenAllFilesAccess = {},
                onOpenNotificationAccess = {},
                onOpenAppInfo = {},
                onLeave = null,
                onFinish = { finished = true },
            )
        } else {
            val features = LocalUiGraph.current.features
            val nav = rememberNavigator(DockTab.LIBRARY, has = ::hasScreen, offers = features::offers) { NavState.start(DockTab.LIBRARY) }
            val items = remember(dock, features) { dockItems(dock, features::offers) }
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
            LaunchedEffect(items, reachable) { nav.dock(items, reachable) }
            PagesBack(nav, pages, swipe, reduced)
            CompositionLocalProvider(
                LocalNavigator provides nav,
                LocalLedger provides ledger,
                LocalDockBar provides DockBar(items, huddleLive = rememberHuddleLive()),
                LocalDoubleTaps provides doubleTaps,
                LocalPhotos provides rememberHuddle().photos.shown.collectAsState().value,
            ) {
                SharedTransitionLayout(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).doubleTapHost(doubleTaps)) {
                    Box(Modifier.fillMaxSize()) {
                        CompositionLocalProvider(LocalShellChrome provides ShellChrome(bottom)) {
                            PageLayers(pages, swipe, LocalLayoutDirection.current == LayoutDirection.Rtl, reduced, order = items, reachable = reachable) { shown ->
                                holder.SaveableStateProvider(shown.key) {
                                    // Nothing tells KJB of a song copied in while it is in front. A tab stays composed behind the others,
                                    // so each page looks each time it comes to the front, not once. Library also looks when it is pulled down.
                                    val shows = LocalLayerHeaded.current
                                    LaunchedEffect(shows) { if (shows && !(scratchFault == 1 && shown.stack.isNotEmpty()) && !(scratchFault == 2 && shown.tab != DockTab.LIBRARY)) IosLibraryGraph.graph().repository.look() }
                                    val page = shown.stack.lastOrNull()
                                    if (page != null) screenOf(page)?.invoke() else when (shown.tab) {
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
                                            ) { LibraryPage(onAddMusic = { addMusic = true }) }
                                        }
                                        DockTab.PLAYLISTS -> PlaylistsPage()
                                        DockTab.SEARCH -> SearchPage()
                                        DockTab.HUDDLE -> HuddlePage(onBack = null)
                                        else -> MainTopBar(shown.tab, under = false, backdrop = null)
                                    }
                                }
                            }
                        }
                        BottomChrome(
                            modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { bottom = with(density) { it.height.toDp() } },
                            barTop = barTop,
                            slot = bottomSlot(selecting = false, chrome = true, ime = WindowInsets.ime.getBottom(density) > 0, fullScreen = nav.state.views.isNotEmpty()),
                            still = false,
                            hidden = false,
                            selection = null,
                            bar = { Column { CampBars() } },
                            // Tagged for LaunchTest: Library's own tabs share a name with one of the bar's.
                            dock = { Dock(items, nav.state.tab, DockStyle.STANDARD, dot = false, onSelect = nav::select, capsule = Modifier, itemTarget = { Modifier.testTag("bar ${it.name}") }) },
                        )
                    }
                    ViewsBack(nav, swipe, reduced)
                    // No Now bar until U3h, and no page opens from a view, so no back swipe goes to one.
                    ViewLayers(nav.state.views, preview = emptyList(), barOnScreen = false, swipe, reduced, barTop) { view ->
                        when (view) {
                            is FullScreen.CampRecap -> CampRecapView(view)
                            // Nothing on the iPhone opens another view yet.
                            else -> Unit
                        }
                    }
                    HeartPops(doubleTaps, Modifier.zIndex(HEARTS_Z))
                }
                AddMusic(addMusic) { addMusic = false }
                // No player on the iPhone until U3h, and no card it could play: nothing here shows one.
                HuddleHost(openedInvite.collectAsState().value, onInviteTaken = { openedInvite.value = null }, onPlayer = {}, ledger = ledger.value)
                CampHost()
            }
            // A page that left its stack forgets its saved state.
            var kept by remember { mutableStateOf(nav.state) }
            LaunchedEffect(nav.state.stacks) {
                (pageKeys(kept) - pageKeys(nav.state)).forEach(holder::removeState)
                kept = nav.state
            }
        }
    }
}

/** 1: an opened page does not look. 2: only the Library tab looks. */
internal var scratchFault = 0

/** How long the ring of a pulled-down Library turns. */
private const val LOOK_SHOWS_MS = 600L

/** The screen of [page] on the iPhone; null while it has none, no `else`, so a new page has to be placed here. */
private fun screenOf(page: Page): (@Composable () -> Unit)? = when (page) {
    is Page.CollectionPages -> { { CollectionPage(page) } }
    is Page.SearchAll -> { { SearchAllPage(page) } }
    is Page.Huddle -> {
        {
            val nav = LocalNavigator.current
            HuddlePage { nav.back() }
        }
    }
    is Page.HuddlePages -> { { HuddleHistoryPage(page) } }
    is Page.QueuePages, is Page.ListeningPages, is Page.SuggestionPages,
    is Page.Songs, Page.Bookmarks, Page.Tones, Page.Downloads, Page.Trash, Page.Duplicates,
    is Page.Check, Page.Ai, Page.CoversTags, Page.TagHistory,
    is Page.Settings, Page.LibraryTabs, Page.FoldersToSkip, Page.HiddenSongs, Page.SplitArtists, Page.NeverSuggest, Page.SuggestionsHealth,
    is Page.BottomBar, is Page.WidgetSettings, Page.Licences, is Page.Licence,
    -> null
}

/** Whether [page] can be opened. No row the iPhone shows leads to one without a screen (IosShellTest), so the log says so; only the kind, no names. */
private fun hasScreen(page: Page): Boolean {
    if (screenOf(page) != null) return true
    NSLog("KJB: no screen for ${page::class.simpleName} on the iPhone yet, not opened")
    return false
}
