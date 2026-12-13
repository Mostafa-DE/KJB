package app.lyrify.ui

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Test

/** 4.8's time read: on screen with a touch, scroll or turn in the last 2 minutes; idle beyond it counts 2 minutes, then stops. */
class TimeReadTest {
    @Test
    fun `reading with a touch inside every 2 minutes counts all of it`() {
        val time = ReadTime()
        time.shown(0)
        time.touch(0)
        time.touch(60_000)
        time.touch(150_000)
        assertEquals(200_000L, time.activeMs(200_000))
    }

    @Test
    fun `idle beyond 2 minutes counts 2 minutes, then stops, and a touch starts it again`() {
        val time = ReadTime()
        time.shown(0)
        time.touch(0)
        assertEquals(ReadTime.IDLE_MS, time.activeMs(600_000))
        time.touch(600_000)
        assertEquals(ReadTime.IDLE_MS + 60_000, time.activeMs(660_000))
    }

    @Test
    fun `nothing counts while the reader is off screen, and shown again it counts from then`() {
        val time = ReadTime()
        time.shown(0)
        time.touch(0)
        time.hidden(30_000)
        assertEquals(30_000L, time.activeMs(100_000))
        time.shown(500_000)
        time.touch(500_000)
        assertEquals(40_000L, time.activeMs(510_000))
    }

    @Test
    fun `a turn of the phone keeps the time already read, and the reader goes on counting from it`() {
        val time = ReadTime()
        time.shown(0)
        time.touch(0)
        time.hidden(30_000)
        val saved = with(ReadTime.Saver) { SaverScope { true }.save(time) }!!
        val back = ReadTime.Saver.restore(saved)!!
        assertEquals(30_000L, back.activeMs(100_000))
        back.shown(100_000)
        back.touch(100_000)
        assertEquals(40_000L, back.activeMs(110_000))
    }

    @Test
    fun `shown with no touch yet counts nothing`() {
        val time = ReadTime()
        time.shown(0)
        assertEquals(0L, time.activeMs(60_000))
    }
}
