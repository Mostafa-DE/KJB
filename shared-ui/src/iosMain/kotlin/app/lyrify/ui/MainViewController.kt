package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** The iPhone app (iosApp/Sources/KJBApp.swift): onboarding's Welcome, then You're ready, then the shell ([IosApp]). */
@Suppress("FunctionName") // Swift calls it like a type, Compose Multiplatform's convention
fun MainViewController(): UIViewController = ComposeUIViewController { IosApp() }

/** Onboarding, then the shell with its bottom bar (u-plan.md U2b). */
@Composable
internal fun IosApp() {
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
