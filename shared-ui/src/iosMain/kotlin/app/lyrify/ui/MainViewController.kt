package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.window.ComposeUIViewController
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

/** The iPhone app's first screen (iosApp/Sources/KJBApp.swift): onboarding's Welcome, then You're ready. */
@Suppress("FunctionName") // Swift calls it like a type, Compose Multiplatform's convention
fun MainViewController(): UIViewController = kjbViewController {
    CompositionLocalProvider(LocalUiGraph provides IosUiGraph) {
        LyrifyTheme {
            OnboardingScreen(
                access = Access(notifications = false, allFiles = true),
                setupDone = false,
                grants = false,
                appName = "KJB",
                onOpenAllFilesAccess = {},
                onOpenNotificationAccess = {},
                onOpenAppInfo = {},
                onLeave = null,
                onFinish = {},
            )
        }
    }
}
