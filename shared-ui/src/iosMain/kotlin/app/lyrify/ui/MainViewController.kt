package app.lyrify.ui

import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.material3.MaterialTheme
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
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Invites
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockItemSetting
import app.lyrify.settings.DockStyle
import app.lyrify.settings.DockTab
import app.lyrify.settings.IosSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    return kjbViewController { IosApp(DisplaySettings.DEFAULT_DOCK) }
}

/**
 * Onboarding, once (setupDone, kept in the settings as Android's shell keeps it), then the shell: the bottom bar holding
 * the tabs [dock] switches on that the graph's features offer, over their pages as Android's shell draws them. Library and
 * Playlists (U4b) and Huddle (U2h-a) have their screens; every other tab shows its header until its screens come
 * (u-plan.md U2b), Huddle at its end. The Camp's bars, messages, sheets and recap are in it too (U2h-b); without
 * [UiFeatures.camp] none of them shows.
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
            val barTop = remember { Kept(Float.NaN) }
            val ledger = remember { mutableStateOf(LedgerState()) }
            val doubleTaps = rememberDoubleTaps()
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
                                    when (val page = shown.stack.lastOrNull()) {
                                        null -> when (shown.tab) {
                                            DockTab.LIBRARY -> LibraryPage()
                                            DockTab.PLAYLISTS -> PlaylistsPage()
                                            DockTab.HUDDLE -> HuddlePage(onBack = null)
                                            else -> MainTopBar(shown.tab, under = false, backdrop = null)
                                        }
                                        is Page.Huddle -> HuddlePage { nav.back() }
                                        is Page.HuddlePages -> HuddleHistoryPage(page)
                                        // Empty until U4c and U3e bring the pages Library's and Playlists' rows open; Back leaves them.
                                        else -> Unit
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
                    HeartPops(doubleTaps)
                }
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
