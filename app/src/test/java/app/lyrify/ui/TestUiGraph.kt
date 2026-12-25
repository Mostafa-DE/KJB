package app.lyrify.ui

import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import org.robolectric.Shadows.shadowOf

/** The graph MainActivity provides, for the test shells that compose its screens; its messages go to [toasts]. */
@Composable
internal fun rememberAndroidUiGraph(toasts: ToastState): UiGraph {
    val context = LocalContext.current
    val resources = LocalResources.current
    return remember(context, resources, toasts) { AndroidUiGraph(context, resources, toasts) }
}

/**
 * waitForIdle, for a helper that also runs with no content set: there it blocks Robolectric's main thread 2 s for a root only
 * that thread could make (ui-test's ComposeRootRegistry, b/356129837), and runOnIdle with it, so only the looper's work is
 * run. Once the activity's first view is the ComposeView that setContent adds, it is waitForIdle.
 */
internal fun AndroidComposeTestRule<*, out ComponentActivity>.waitForIdleAnyTime() {
    if (activity.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0) is ComposeView) waitForIdle() else shadowOf(Looper.getMainLooper()).idle()
}
