package app.lyrify.ui

import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import app.lyrify.data.LedgerState
import app.lyrify.library.IosLibraryGraph
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockItemSetting
import app.lyrify.settings.DockStyle
import app.lyrify.settings.DockTab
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
 * Onboarding, then the shell: the bottom bar holding the tabs [dock] switches on that the graph's features offer, over
 * their pages as Android's shell draws them. Library and Playlists (U4b), Search (U4d) and Huddle (U2h-a) have their
 * screens; every other tab shows its header until its screens come (u-plan.md U2b), Huddle at its end.
 */
@Composable
internal fun IosApp(dock: List<DockItemSetting>) {
    LyrifyTheme {
        var setUp by rememberSaveable { mutableStateOf(false) }
        if (!setUp) {
            OnboardingScreen(
                access = Access(notifications = false, allFiles = true),
                setupDone = false,
                grants = false,
                appName = "KJB",
                onOpenAllFilesAccess = {},
                onOpenNotificationAccess = {},
                onOpenAppInfo = {},
                onLeave = null,
                onFinish = { setUp = true },
            )
        } else {
            val nav = rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) }
            val features = LocalUiGraph.current.features
            val items = remember(dock, features) { dockItems(dock, features::offers) }
            val reachable = remember(items) { items.toSet() + DockTab.SEARCH + DockTab.TOOLS }
            val pages = remember { SeekableTransitionState(pageLayerOf(nav.state)) }
            val swipe = remember { BackSwipe() }
            val holder = rememberSaveableStateHolder()
            val reduced = LocalReducedMotion.current
            val density = LocalDensity.current
            var bottom by remember { mutableStateOf(0.dp) }
            val ledger = remember { mutableStateOf(LedgerState()) }
            val doubleTaps = rememberDoubleTaps()
            var addMusic by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(items, reachable) { nav.dock(items, reachable) }
            PagesBack(nav, pages, swipe, reduced)
            CompositionLocalProvider(LocalNavigator provides nav, LocalLedger provides ledger, LocalDockBar provides DockBar(items, huddleLive = rememberHuddleLive()), LocalDoubleTaps provides doubleTaps) {
                SharedTransitionLayout(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).doubleTapHost(doubleTaps)) {
                    Box(Modifier.fillMaxSize()) {
                        CompositionLocalProvider(LocalShellChrome provides ShellChrome(bottom)) {
                            PageLayers(pages, swipe, LocalLayoutDirection.current == LayoutDirection.Rtl, reduced, order = items, reachable = reachable) { shown ->
                                holder.SaveableStateProvider(shown.key) {
                                    when (val page = shown.stack.lastOrNull()) {
                                        null -> when (shown.tab) {
                                            DockTab.LIBRARY -> {
                                                // Nothing tells KJB of a song copied in while it is in front. Library stays composed behind
                                                // the other tabs, so it looks each time it comes to the front, not once.
                                                val shows = LocalLayerHeaded.current
                                                LaunchedEffect(shows) { if (shows) IosLibraryGraph.graph().repository.look() }
                                                LibraryPage(onAddMusic = { addMusic = true })
                                            }
                                            DockTab.PLAYLISTS -> PlaylistsPage()
                                            DockTab.SEARCH -> SearchPage()
                                            DockTab.HUDDLE -> HuddlePage(onBack = null)
                                            else -> MainTopBar(shown.tab, under = false, backdrop = null)
                                        }
                                        is Page.CollectionPages -> CollectionPage(page)
                                        is Page.SearchAll -> SearchAllPage(page)
                                        is Page.Huddle -> HuddlePage { nav.back() }
                                        is Page.HuddlePages -> HuddleHistoryPage(page)
                                        // The pages the iPhone lacks yet: no row it shows opens one (IosShellTest).
                                        else -> PageFrame(topBar = { under, backdrop -> BackTopBar("", under, backdrop) { nav.back() } }) {}
                                    }
                                }
                            }
                        }
                        BottomChrome(
                            modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { bottom = with(density) { it.height.toDp() } },
                            barTop = remember { Kept(Float.NaN) },
                            slot = bottomSlot(selecting = false, chrome = true, ime = WindowInsets.ime.getBottom(density) > 0),
                            still = false,
                            hidden = false,
                            selection = null,
                            bar = {},
                            dock = { Dock(items, nav.state.tab, DockStyle.STANDARD, dot = false, onSelect = nav::select, capsule = Modifier, itemTarget = { Modifier }) },
                        )
                    }
                    HeartPops(doubleTaps)
                }
                AddMusic(addMusic) { addMusic = false }
                // No player on the iPhone until U3h, and no card it could play: nothing here shows one.
                HuddleHost(invite = null, onInviteTaken = {}, onPlayer = {}, ledger = ledger.value)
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
