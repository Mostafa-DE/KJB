package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.ComposeUIViewController
import app.lyrify.huddle.Huddle
import platform.UIKit.UIViewController

@Suppress("FunctionName") // Swift calls it like a type, Compose Multiplatform's convention
fun HuddleDebugController(): UIViewController = ComposeUIViewController { }

@Composable
internal fun HuddleDebug(huddle: Huddle) {
}
