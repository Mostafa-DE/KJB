package app.lyrify

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** The iPhone's [sinceBootNanos] (design.md state table F-23, I2c-a): on the simulator, as Android's SystemClock in PlatformTest. */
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
}
