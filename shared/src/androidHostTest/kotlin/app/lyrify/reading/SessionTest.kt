package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Test

/** `ReadSession`s (2.2) and `readMs` (13.7). */
class SessionTest {
    @Test
    fun `an audiobook play run writes a ReadSession saved at its start and as it goes, and readMs is the sum of the runs`() {
        var now = T0
        val phone = ShelfClock(PHONE, T0, { now })
        val tablet = ShelfClock(TABLET, T0, { now })
        val started = Shelf().ran(RUN, LOW, T0, T0, 0, 0, 0, phone)
        now += 600_000
        val played = started.ran(RUN, LOW, T0, now, 590_000, 0, 590_000, phone)
        val other = Shelf().ran(OTHER_RUN, HIGH, now, now + 300_000, 300_000, 590_000, 890_000, tablet)

        assertEquals(ReadSession(RUN, LOW, PHONE, T0, T0 + 600_000, 590_000, 0, 590_000, Stamp(T0 + 600_000, PHONE)), played.sessions.getValue(RUN))
        listOf(started.mergedWith(other).mergedWith(played), other.mergedWith(played).mergedWith(started)).forEach { merged ->
            assertEquals(played.sessions.getValue(RUN), merged.sessions.getValue(RUN))
            assertEquals(890_000L, merged.readMs(listOf(LOW, HIGH)))
            assertEquals(590_000L, merged.readMs(listOf(LOW)))
        }
    }

    @Test
    fun `an e-book run keeps the pages shown in it when a later save names none`() {
        val phone = ShelfClock(PHONE, T0, { T0 })
        val read = Shelf().ran(RUN, LOW, T0, T0 + 60_000, 60_000, null, null, phone, listOf(4, 5))
        assertEquals(listOf(4, 5), read.ran(RUN, LOW, T0, T0 + 90_000, 90_000, null, null, phone).sessions.getValue(RUN).pages)
        assertEquals(listOf(4, 5, 6), read.ran(RUN, LOW, T0, T0 + 90_000, 90_000, null, null, phone, listOf(4, 5, 6)).sessions.getValue(RUN).pages)
    }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        val PHONE = ShelfId("a1".repeat(16))
        val TABLET = ShelfId("a3".repeat(16))
        val LOW = ShelfId("01".repeat(16))
        val HIGH = ShelfId("02".repeat(16))
        val RUN = ShelfId("30".repeat(16))
        val OTHER_RUN = ShelfId("31".repeat(16))
    }
}
