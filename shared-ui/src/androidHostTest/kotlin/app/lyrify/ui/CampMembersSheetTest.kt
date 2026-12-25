package app.lyrify.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Who's in the Camp, drawn with no app behind it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi", application = Application::class)
class CampMembersSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun yourRowSaysYouGetTheSongOrListenAndOnlyYouWhereNeitherIsKnown() {
        var getting by mutableStateOf<Boolean?>(null)
        val people = listOf(CampFace("Kit", "f-kit", you = false, host = true, away = false), CampFace("Wren", "s-wren", you = true, host = false, away = false))
        compose.setContent { CompositionLocalProvider(LocalToasts provides ToastState()) { CampMembersSheet(people, getting, onDismiss = {}) } }
        for ((value, words) in listOf(null to "You", true to "You · Getting the song", false to "You · Listening")) {
            compose.runOnIdle { getting = value }
            compose.onNode(hasText("Wren") and hasText(words)).assertExists("getting $value")
            compose.onNode(hasText("Kit") and hasText("Host · Listening")).assertExists("getting $value")
        }
    }
}
