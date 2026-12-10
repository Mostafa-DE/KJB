package app.lyrify

import org.junit.Assert.assertEquals
import org.junit.Test

/** 5.7's list shim (lyrify-bench handoff/ios/design.md 13, T-A7-3): each pass sees the list as it was when the pass began. */
class SnapshotListTest {
    @Test
    fun `a pass that began before an add does not see the new element, and the next pass does`() {
        val parts = SnapshotList<String>()
        parts += "wren"
        parts += "auk"
        val seen = ArrayList<String>()
        for (part in parts) {
            seen += part
            parts += "$part again"
        }
        assertEquals(listOf("wren", "auk"), seen)
        assertEquals(listOf("wren", "auk", "wren again", "auk again"), parts.toList())
    }

    @Test
    fun `a pass taken before an add and read after it holds the elements it began with`() {
        val parts = SnapshotList<String>()
        parts += "wren"
        val pass = parts.iterator()
        parts += "auk"
        assertEquals(listOf("wren"), pass.asSequence().toList())
    }
}
