package app.lyrify.spike

import platform.Foundation.NSTemporaryDirectory
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlatformTest {
    /** A-9: LyricsIndex.kt's fts4 statement and WAL on the bundled SQLite, Arabic included. */
    @Test
    fun lyricsIndexRunsOnTheBundledSqlite() {
        val (mode, found) = lyricsIndexCheck(NSTemporaryDirectory() + "lyrics-test.db")
        assertEquals("wal", mode)
        assertEquals(listOf("Wren sings at dawn", "يا ليل"), found)
    }

    /** F-23's two clocks read and move together while awake; the lock itself is a phone check (A-24). */
    @Test
    fun bothClocksMoveWhileAwake() {
        val awake = Clocks.awakeMs()
        val boot = Clocks.bootMs()
        assertTrue(awake in 1..boot, "awake $awake, boot $boot")
        usleep(200_000u)
        val awakeStep = Clocks.awakeMs() - awake
        val bootStep = Clocks.bootMs() - boot
        println("clocks: awake +$awakeStep ms, boot +$bootStep ms over 200 ms")
        assertTrue(awakeStep in 190..400 && bootStep in 190..400, "awake +$awakeStep, boot +$bootStep")
    }
}
