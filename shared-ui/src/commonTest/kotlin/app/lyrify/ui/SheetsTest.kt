package app.lyrify.ui

import androidx.compose.ui.text.TextRange
import app.lyrify.library.CollectionKind
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lib_favourite_album
import app.lyrify.sharedui.lib_favourite_artist
import app.lyrify.sharedui.lib_favourite_folder
import app.lyrify.sharedui.lib_favourite_playlist
import app.lyrify.sharedui.lib_favourite_song
import app.lyrify.sharedui.lib_unfavourite
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

/**
 * The sheets' and dialogs' logic that runs on the iPhone: a field's focus on opening, a name field's selection and the
 * hearts' words (u-plan.md U2d0, moved from SearchScreenTest and SongActionsTest).
 */
class SheetsTest {
    @Test
    fun theFieldTakesTheFocusWhenSearchOpensOrIsTappedAgainNotWhenTheCountIsAlreadyHandled() {
        assertTrue(focusDue(opens = 1, handled = 0))
        assertTrue(focusDue(opens = 2, handled = 1))
        // A turn of the phone restores the handled count: no keyboard then.
        assertFalse(focusDue(opens = 1, handled = 1))
        assertFalse(focusDue(opens = 0, handled = 0))
    }

    @Test
    fun theFieldTakesTheFocusOnTheFrameItAttaches() = runTest {
        var tries = 0
        assertTrue(openAndFocus(frame = { yield() }) { ++tries == 3 })
        assertEquals(3, tries)
    }

    @Test
    fun aFieldThatNeverAttachesStopsBeingAskedAfterTheTries() = runTest {
        var tries = 0
        assertFalse(openAndFocus(frame = { yield() }) { tries++; false })
        assertEquals(60, tries)
    }

    @Test
    fun aRenameStartsWithTheWholeNameSelectedSoTypingReplacesItAndANewNameStartsEmpty() {
        assertEquals("Road trip", nameField("Road trip").text)
        assertEquals(TextRange(0, "Road trip".length), nameField("Road trip").selection)
        assertEquals(TextRange(0), nameField("").selection)
    }

    @Test
    fun everyHeartTellsTalkBackWhatATapDoesRemoveFromFavouritesWhileItIsOn() {
        assertEquals(Res.string.lib_favourite_song, heartLabel(on = false))
        assertEquals(Res.string.lib_unfavourite, heartLabel(on = true))
        assertEquals(Res.string.lib_favourite_album, heartLabel(CollectionKind.ALBUM, on = false))
        assertEquals(Res.string.lib_favourite_artist, heartLabel(CollectionKind.ARTIST, on = false))
        assertEquals(Res.string.lib_favourite_folder, heartLabel(CollectionKind.FOLDER, on = false))
        assertEquals(Res.string.lib_favourite_playlist, heartLabel(CollectionKind.PLAYLIST, on = false))
        CollectionKind.entries.forEach { assertEquals(Res.string.lib_unfavourite, heartLabel(it, on = true)) }
    }
}
