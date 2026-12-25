package app.lyrify.downloads

import kotlin.test.Test
import kotlin.test.assertEquals

/** The one rule for saved names, on both phones: DownloadsModelTest has more of [safeName] on Android. */
class SafeNameTest {
    @Test
    fun `a folder keeps an ending that a song's name loses to its extension`() {
        assertEquals("Vol.2", safeStem("Vol.2", "Music"))
        assertEquals("Vol.mp3", safeName("Vol.2", "mp3"))
        assertEquals("_Harbour_Glass_", safeStem(" ../Harbour\u0007Glass?. ", "Music"))
        assertEquals("Music", safeStem(" .. ", "Music"))

        assertEquals("Wren - Paper Lantern.mp3", safeName("Wren - Paper Lantern.mp3", "mp3"))
        assertEquals("Cafe\u0301 Lantern.mp3", safeName("Cafe\u0301 Lantern.mp3", "mp3"))
        assertEquals("AC_DC - Live_ Paper.mp3", safeName("AC/DC - Live: Paper.mp3", "mp3"))
        assertEquals("_.hidden.mp4", safeName("../.hidden.mp4", "mp4"))
        assertEquals("download.m4a", safeName("   .m4a", "m4a"))
        assertEquals("\uD83C\uDFB5".repeat(50) + ".mp3", safeName("\uD83C\uDFB5".repeat(100) + ".mp3", "mp3"))
    }

    /** As KJB 4.6.0 names them. U+20007 ends in a control's 16 bits, U+2003F in a question mark's. */
    @Test
    fun `a rare character and a mark and another script's digit stay in a name`() {
        assertEquals("\uD840\uDC07 \uD840\uDC3F \uD83C\uDFB5.mp3", safeName("\uD840\uDC07 \uD840\uDC3F \uD83C\uDFB5.mp3", "mp3"))
        assertEquals("\uD83C\uDFB5_\uD840\uDC07___A.mp3", safeName("\uD83C\uDFB5/\uD840\uDC07\u0007?\u007FA", "mp3"))
        assertEquals("e\u0301 \u0651\uD834\uDD67_.mp3", safeName("e\u0301 \u0651\uD834\uDD67:.mp3", "mp3"))
        assertEquals("Vol.\u0663.mp3", safeName("Vol.\u0663", "mp3"))
        assertEquals("Vol.\uD835\uDFD9.mp3", safeName("Vol.\uD835\uDFD9", "mp3"))
    }
}
