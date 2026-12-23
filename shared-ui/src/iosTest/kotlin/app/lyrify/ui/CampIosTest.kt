package app.lyrify.ui

import app.lyrify.huddle.Messages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The Camp on the iPhone (U2f): its reactions' Noto art, each on its first frame, as Skia decodes a WebP or a PNG. */
class CampIosTest {
    @Test
    fun eachReactionsArtIsItsFirstFrame128PxAcross() {
        assertEquals(Messages.CAMP_REACTIONS.size, REACTION_ART.size)
        REACTION_ART.forEachIndexed { at, art ->
            val picture = assertNotNull(reactionPicture(art), Messages.CAMP_REACTIONS[at])
            assertEquals(128 to 128, picture.width to picture.height, Messages.CAMP_REACTIONS[at])
        }
    }
}
