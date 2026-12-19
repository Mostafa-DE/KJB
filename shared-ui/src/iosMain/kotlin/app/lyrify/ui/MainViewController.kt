package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/**
 * The screen the iPhone app shows (iosApp/Sources/KJBApp.swift) until the shared screens arrive with :shared-ui
 * (lyrify-bench handoff/ios/design.md 4.3, rows I1 and U1). LaunchTest finds it by its tag.
 */
@Suppress("FunctionName") // Swift calls it like a type, Compose Multiplatform's convention
fun MainViewController(): UIViewController = ComposeUIViewController {
    CompositionLocalProvider(LocalUiGraph provides IosUiGraph, LocalToasts provides rememberToastState(LocalAccessibilityManager.current)) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            BasicText("KJB is coming to iPhone.", Modifier.testTag("placeholder"), style = TextStyle(color = Color.White, fontSize = 20.sp))
        }
    }
}
