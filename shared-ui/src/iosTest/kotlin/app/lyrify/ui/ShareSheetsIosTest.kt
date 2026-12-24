package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A song's Share on the iPhone (U3f): Song or Lyrics asked first, then Share lyrics with the file for synced lyrics only. */
@OptIn(ExperimentalTestApi::class)
class ShareSheetsIosTest {
    @Test
    fun aSongWithLyricsAsksSongOrLyricsFirstAndOneWithoutIsSharedAtOnce() = runComposeUiTest {
        val shared = mutableListOf<String>()
        var lyrics by mutableStateOf(true)
        setContent {
            LyrifyTheme { ShareChoice(lyrics, onSong = { shared += "song" }, onLyrics = { shared += "lyrics" }) { tap -> LyrifyButton("Share", tap) } }
        }
        onNodeWithText("Share").performClick()
        waitForIdle()
        assertEquals(emptyList(), shared)
        onNodeWithContentDescription("Share song").assertExists()
        onNodeWithContentDescription("Share lyrics").performClick()
        waitForIdle()
        assertEquals(listOf("lyrics"), shared)
        onNodeWithContentDescription("Share lyrics").assertDoesNotExist()
        onNodeWithText("Share").performClick()
        waitForIdle()
        onNodeWithContentDescription("Share song").performClick()
        waitForIdle()
        assertEquals(listOf("lyrics", "song"), shared)
        onNodeWithContentDescription("Share song").assertDoesNotExist()
        lyrics = false
        waitForIdle()
        onNodeWithText("Share").performClick()
        waitForIdle()
        assertEquals(listOf("lyrics", "song", "song"), shared)
    }

    @Test
    fun shareLyricsOffersTheFileForSyncedLyricsOnly() = runComposeUiTest {
        val shared = mutableListOf<String>()
        var synced by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme { ShareLyricsSheet("Paper Lantern", synced, onText = { shared += "text" }, onFile = { shared += "file" }, onDismiss = {}) }
            }
        }
        onNodeWithText("Paper Lantern").assertExists()
        onNodeWithContentDescription("As text, The words, without times").performClick()
        onNodeWithContentDescription("Lyrics file, The synced .lrc, as it is").performClick()
        waitForIdle()
        assertEquals(listOf("text", "file"), shared)
        synced = false
        waitForIdle()
        onNodeWithContentDescription("As text, The words, without times").assertExists()
        onNodeWithContentDescription("Lyrics file, The synced .lrc, as it is").assertDoesNotExist()
    }

    @Test
    fun theLyricsFileGlyphDrawsItsPath() = runComposeUiTest {
        var icon: ImageVector? = null
        setContent { icon = vectorOf(glyph(Glyph.DESCRIPTION)) }
        waitForIdle()
        assertEquals(960f, icon?.viewportWidth)
        assertTrue(icon!!.root.filterIsInstance<VectorPath>().single().pathData.isNotEmpty())
    }
}
