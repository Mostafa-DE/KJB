package app.lyrify.ui

import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.window.ComposeUIViewController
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
    return kjbViewController {
        CompositionLocalProvider(LocalUiGraph provides IosUiGraph) { IosApp(DisplaySettings.DEFAULT_DOCK) }
    }
}

/**
 * Onboarding, then the shell: the bottom bar holding the tabs [dock] switches on that the graph's features offer, each
 * empty until its screens come (u-plan.md U2b).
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
            SharedTransitionLayout(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                Box(Modifier.fillMaxSize()) {
                    BottomChrome(
                        modifier = Modifier.align(Alignment.BottomCenter),
                        barTop = remember { Kept(Float.NaN) },
                        slot = BottomSlot.BAR_AND_DOCK,
                        still = false,
                        hidden = false,
                        selection = null,
                        bar = {},
                        dock = { Dock(items, nav.state.tab, DockStyle.STANDARD, dot = false, onSelect = nav::select, capsule = Modifier, itemTarget = { Modifier }) },
                    )
                }
            }
        }
    }
}
