package app.lyrify.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals

class TrackNamesIosTest {
    /** Not in TrackNamesTextTest: the host's `\b` sees no word in Arabic digits, the iPhone's and Android's do. */
    @Test
    fun aVideosHeightInArabicDigitsIsNoPartOfTheTitle() {
        assertEquals("Paper Lantern", TrackNames.cleanTitle("Paper Lantern (\u0661\u0660\u0668\u0660p)"))
    }
}
