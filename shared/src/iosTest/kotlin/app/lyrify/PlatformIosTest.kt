package app.lyrify

import okio.FileSystem
import okio.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** The iPhone's [sinceBootNanos] (design.md state table F-23, I2c-a), on the simulator, as Android's SystemClock in PlatformTest, and its [moveWithoutReplacing]. */
class PlatformIosTest {
    @Test
    fun `sinceBootNanos only goes up at the pace of the monotonic clock`() {
        val outer = TimeSource.Monotonic.markNow()
        val first = sinceBootNanos()
        val inner = TimeSource.Monotonic.markNow()
        while (inner.elapsedNow() < 50.milliseconds) continue
        val between = inner.elapsedNow().inWholeNanoseconds
        val second = sinceBootNanos()
        val around = outer.elapsedNow().inWholeNanoseconds
        assertTrue(first > 0, "since boot $first")
        // A millisecond either way for the two clocks' own reads.
        assertTrue(second - first in between - 1_000_000..around + 1_000_000, "${second - first} ns, between $between and $around ns")
    }

    @Test
    fun `a file is moved whole to a free name and to no other`() {
        val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-move-${Random.nextLong().toULong()}"
        val hidden = folder / ".Tide Bell.mp3.part"
        val taken = folder / "Paper Lantern.mp3"
        FileSystem.SYSTEM.createDirectory(folder)
        try {
            FileSystem.SYSTEM.write(hidden) { writeUtf8("tide") }
            FileSystem.SYSTEM.write(taken) {}
            fun held() = FileSystem.SYSTEM.list(folder).associate { path -> path.name to FileSystem.SYSTEM.read(path) { readUtf8() } }

            // Refused by a file with nothing in it too.
            assertFalse(moveWithoutReplacing(hidden, taken))
            FileSystem.SYSTEM.write(taken) { writeUtf8("lantern") }
            assertFalse(moveWithoutReplacing(hidden, taken))
            assertFailsWith<IOException> { moveWithoutReplacing(hidden, folder / "none/Tide Bell.mp3") }
            assertEquals(mapOf(hidden.name to "tide", taken.name to "lantern"), held())

            assertTrue(moveWithoutReplacing(hidden, folder / "Tide Bell.mp3"))
            assertEquals(mapOf("Tide Bell.mp3" to "tide", taken.name to "lantern"), held())
        } finally {
            FileSystem.SYSTEM.deleteRecursively(folder)
        }
    }
}
