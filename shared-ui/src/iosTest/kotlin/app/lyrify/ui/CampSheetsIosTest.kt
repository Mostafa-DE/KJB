package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.huddle.KeepAnswer
import app.lyrify.huddle.NoSongFiles
import app.lyrify.huddle.SongFilesPort
import app.lyrify.library.SongRef
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Camp's sheets on the iPhone (U2g). */
@OptIn(ExperimentalTestApi::class)
class CampSheetsIosTest {
    @Test
    fun anotherVersionsSheetWithNoWayToDeleteOffersOnlyKeepBoth() = runComposeUiTest {
        var kept = 0
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                LyrifyTheme { CampCopiesSheet("Paper Lantern", "Kit", onDelete = null, onKeep = { kept++ }, onDismiss = {}) }
            }
        }
        onNodeWithText("You have another version").assertExists()
        onNodeWithText("Delete mine").assertDoesNotExist()
        onNodeWithText("Keep both").performClick()
        waitForIdle()
        assertEquals(1, kept)
    }

    @Test
    fun theHostsListSaysAMemberOnAnOlderKjbNeedsAnUpdateForHeartsAndPhrases() = runComposeUiTest {
        val people = listOf(CampFace("Wren", "s-wren", you = true, host = true, away = false), CampFace("Auk", "f-auk", you = false, host = false, away = false, oldSocial = true))
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                LyrifyTheme { CampMembersSheet(people, getting = false, onDismiss = {}) }
            }
        }
        onNodeWithText("Listening · Needs a KJB update for hearts and phrases").assertExists()
    }

    @Test
    fun aSaveOnATemporaryCopyAsksTheGraphsSongFilesAndClosesWhenNothingIsSaved() = runComposeUiTest {
        var closed = 0
        val asked = mutableListOf<Pair<String, Boolean>>()
        val graph = object : UiGraph by IosUiGraph {
            override val songFiles = object : SongFilesPort by NoSongFiles {
                override suspend fun keep(fileId: String, other: Boolean): KeepAnswer = NoSongFiles.keep(fileId, other).also { asked += fileId to other }
            }
        }
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                LyrifyTheme { CampSaveAsk(SongRef("kjbfile://file-9"), onDismiss = { closed++ }) {} }
            }
        }
        onNodeWithText("Save").performClick()
        waitUntil(timeoutMillis = 10_000) { closed == 1 }
        assertEquals(listOf("file-9" to false), asked)
        assertEquals(1, closed)
    }
}
