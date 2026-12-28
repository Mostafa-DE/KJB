package app.lyrify.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.camp_getting_song
import app.lyrify.sharedui.camp_host
import app.lyrify.sharedui.camp_listening
import app.lyrify.sharedui.camp_member_old_social
import app.lyrify.sharedui.camp_you
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertEquals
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
        val (you, host, listening, gets) = runBlocking { listOf(Res.string.camp_you, Res.string.camp_host, Res.string.camp_listening, Res.string.camp_getting_song).map { getString(it) } }
        for ((value, words) in listOf(null to you, true to "$you · $gets", false to "$you · $listening")) {
            compose.runOnIdle { getting = value }
            compose.onNode(hasText("Wren") and hasText(words)).assertExists("getting $value")
            compose.onNode(hasText("Kit") and hasText("$host · $listening")).assertExists("getting $value")
        }
    }

    @Test
    fun theHostsListSaysAMemberOnAKjbBefore45NeedsAnUpdateForHeartsAndPhrases() {
        val people = listOf(
            CampFace("Wren", "s-wren", you = true, host = true, away = false),
            CampFace("Auk", "f-auk", you = false, host = false, away = false, oldSocial = true),
            CampFace("Kit", "f-kit", you = false, host = false, away = false),
        )
        compose.setContent { CompositionLocalProvider(LocalToasts provides ToastState()) { CampMembersSheet(people, getting = false, onDismiss = {}) } }
        val (listening, update) = runBlocking { listOf(Res.string.camp_listening, Res.string.camp_member_old_social).map { getString(it) } }
        // Their KJB shows every other reaction.
        assertEquals("Needs a KJB update for hearts and phrases", update)
        compose.onNode(hasText("Auk") and hasText("$listening · $update")).assertExists()
        compose.onNode(hasText("Kit") and hasText(listening)).assertExists()
    }
}
