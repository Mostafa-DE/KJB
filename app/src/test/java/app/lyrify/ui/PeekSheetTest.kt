package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.lyrify.R
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Message
import app.lyrify.huddle.NowState
import app.lyrify.library.song
import app.lyrify.settings.DockTab
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A friend's song's sheet opens as it ends up (fx5, item 16; the owner's two shots 7 s apart: "Send back" alone over a
 * note tile, then the cover, Play along, Play it and Send back, the sheet 120 px taller): the app keeps one matcher for
 * friends' songs, ready before a sheet opens, and a match not known yet is never shown as a song you lack. Made-up names.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class PeekSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val tide = song("Music/Made up/Made-up Tide.mp3", title = "Made-up Tide", artist = "Made-up Band", album = "Made-up Album", durationMs = 300_000)
    private val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = 2)

    private fun state(playing: Boolean = true): HuddleState {
        val now = System.currentTimeMillis()
        val told = Message.Now("n-1", now - 10_000, CardSong("Made-up Tide", "Made-up Band", "Made-up Album", 300_000), if (playing) NowState.PLAYING else NowState.PAUSED, 120_000)
        return HuddleState(name = "Me", self = "s-me", friends = listOf(wren), live = mapOf(wren.id to told))
    }

    @Test
    fun anOwnedSongOpensWithPlayAlongPlayItAndSendBackOnItsFirstFrameWhenTheMatchIsKnown() {
        compose.setContent { Shell { PeekSheet(wren, state(), CardMatcher(listOf(tide)), onPlayer = {}, onPage = {}, onSheet = {}, onYouTube = {}) } }
        val activity = compose.activity
        for (words in listOf(activity.getString(R.string.huddle_play_along), activity.getString(R.string.huddle_play_it), activity.getString(R.string.huddle_send_back))) {
            compose.onNodeWithText(words).assertExists()
        }
    }

    @Test
    fun aMatchNotKnownYetNeverShowsTheNotOwnedActionsAndTheSheetKeepsItsHeightOnceKnown() {
        var matcher by mutableStateOf<CardMatcher?>(null)
        compose.setContent { Shell { PeekSheet(wren, state(), matcher, onPlayer = {}, onPage = {}, onSheet = {}, onYouTube = {}) } }
        val activity = compose.activity
        compose.waitForIdle()
        // Not known: neither Ask, Search on YouTube nor Get <name>'s copy, as if the song were missing.
        for (words in listOf(activity.getString(R.string.huddle_ask, "Wren"), activity.getString(R.string.huddle_find_youtube), activity.getString(R.string.huddle_get_copy, "Wren"))) {
            assertEquals(words, 0, compose.onAllNodes(hasText(words)).fetchSemanticsNodes().size)
        }
        compose.onNodeWithText(activity.getString(R.string.huddle_send_back)).assertExists()
        val before = compose.onNodeWithText("Wren").getBoundsInRoot().top
        matcher = CardMatcher(listOf(tide))
        compose.waitForIdle()
        compose.onNodeWithText(activity.getString(R.string.huddle_play_along)).assertExists()
        // The owner's 4.2 r4 sheet grew by some 120 px once the match came.
        assertEquals(before.value, compose.onNodeWithText("Wren").getBoundsInRoot().top.value, 1f)
    }

    @Test
    fun oneMatcherServesEverySheetAndTheFirstFrameHasItOnceItIsReady() {
        val activity = compose.activity
        assertSame(HuddleGraph.matcher(activity), HuddleGraph.matcher(activity))
        // The app's one matcher, ready before the sheet: a state of the test's own, put in its place for this test only,
        // as Robolectric's library may never be read (and its readiness raced the check before). The first frame holds
        // that very matcher, with no build of its own. Before it is ready a sheet shows blank tiles:
        // aMatchNotKnownYetNeverShowsTheNotOwnedActions..., on its own state.
        val ready = CardMatcher(listOf(tide))
        val field = HuddleGraph::class.java.getDeclaredField("matcher").apply { isAccessible = true }
        val kept = field.get(HuddleGraph)
        field.set(HuddleGraph, MutableStateFlow<CardMatcher?>(ready))
        try {
            val first = mutableListOf<CardMatcher?>()
            compose.setContent {
                val got = rememberCardMatcher()
                if (first.isEmpty()) first += got
            }
            compose.waitForIdle()
            assertSame(ready, first.single())
        } finally {
            field.set(HuddleGraph, kept)
        }
    }

    @Composable
    private fun Shell(content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme(content = content) }
    }
}
