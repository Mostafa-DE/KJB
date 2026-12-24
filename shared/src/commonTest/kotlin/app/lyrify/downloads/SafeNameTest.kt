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
}
