package app.lyrify.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The covers' shared half: a friend's cover and an opened copy's are decoded at [coverSample]'s halving on both phones. */
class SessionCoversTest {
    @Test
    fun aCoverIsDecodedAtTheLargestHalvingStillAtLeastTheSizeAskedAndNeverForNoSize() {
        assertEquals(8, coverSample(4_000, 3_000, 500))
        assertEquals(1, coverSample(300, 300, 500))
        assertNull(coverSample(300, 300, 0))
        assertNull(coverSample(300, 300, -1))
        assertNull(coverSample(-1, -1, 500), "not a picture")
        assertEquals(1 shl 30, coverSample(Int.MAX_VALUE, 1, 1))
    }
}
