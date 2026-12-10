package app.lyrify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.7's map shim (lyrify-bench handoff/ios/design.md 13, T-A6-5): its two atomic members, and a pass a removal does not break. */
class ConcurrentMapTest {
    @Test
    fun `getOrPutAtomic keeps the first value and makes none when the key is there`() {
        val map = ConcurrentMap<String, Int>()
        assertEquals(1, map.getOrPutAtomic("wren") { 1 })
        assertEquals(1, map.getOrPutAtomic("wren") { error("made again") })
        assertEquals(mapOf("wren" to 1), map.toMap())
    }

    @Test
    fun `mergeAtomic keeps the value when the key is absent, else the merge of the old and the new, and returns what it kept`() {
        val map = ConcurrentMap<String, String>()
        assertEquals("a", map.mergeAtomic("auk", "a") { _, _ -> error("merged with none") })
        assertEquals("ab", map.mergeAtomic("auk", "b") { old, new -> old + new })
        assertEquals("ab", map["auk"])
        assertNull(map["wren"])
    }

    @Test
    fun `a key removed during a pass over the values does not throw`() {
        val map = ConcurrentMap<Int, String>()
        (1..100).forEach { map[it] = "song $it" }
        var passed = 0
        for (value in map.values) {
            map.remove(50)
            map.remove(100)
            passed++
        }
        assertEquals(98, map.size)
        assertTrue("$passed passed", passed in 98..100)
    }
}
