package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources

/** The graph MainActivity provides, for the test shells that compose its screens; its messages go to [toasts]. */
@Composable
internal fun rememberAndroidUiGraph(toasts: ToastState): UiGraph {
    val context = LocalContext.current
    val resources = LocalResources.current
    return remember(context, resources, toasts) { AndroidUiGraph(context, resources, toasts) }
}
