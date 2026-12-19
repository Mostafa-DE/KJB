package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** The iPhone app's first screen (iosApp/Sources/KJBApp.swift): onboarding's Welcome, then You're ready. */
@Suppress("FunctionName") // Swift calls it like a type, Compose Multiplatform's convention
fun MainViewController(): UIViewController = ComposeUIViewController {
    CompositionLocalProvider(LocalUiGraph provides IosUiGraph, LocalToasts provides rememberToastState(LocalAccessibilityManager.current)) {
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
