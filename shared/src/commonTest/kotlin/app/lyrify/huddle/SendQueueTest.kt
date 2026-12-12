package app.lyrify.huddle

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** T-A7-1's 16 MiB rule for the iPhone's socket port (KtorSockets), whose session keeps no queue of its own: [SendQueue]. */
class SendQueueTest {
    @Test
    fun `a burst up to 16 MiB is taken at once and goes in order and what went makes room again`() = runBlocking {
        val burst = SendQueue()
        val small = "s".repeat(128 * KIB)
        assertTrue((1..64).all { burst.offer(small) })

        val queue = SendQueue()
        val half = "a".repeat(8 * MIB)
        assertTrue(queue.offer(half))
        assertTrue(queue.offer(half.replace('a', 'b')))
        val sent = mutableListOf<Char>()
        var refilled: Boolean? = null
        val code = withTimeout(5_000) {
            queue.drain { text ->
                sent += text.first()
                if (sent.size == 2) {
                    refilled = queue.offer(half.replace('a', 'c'))
                    queue.close(1000)
                }
            }
        }
        assertEquals(listOf('a', 'b', 'c'), sent)
        assertEquals(true, refilled)
        assertEquals(1000, code)
    }

    @Test
    fun `a frame that would put more than 16 MiB in the queue is refused and closes it with 1001 once the frames before went`() = runBlocking {
        val queue = SendQueue()
        assertTrue(queue.offer("hello"))
        assertFalse(queue.offer("a".repeat(16 * MIB - 4)))
        assertFalse(queue.offer("x"))
        val sent = mutableListOf<String>()
        assertEquals(1001, withTimeout(5_000) { queue.drain { sent += it } })
        assertEquals(listOf("hello"), sent)
    }

    @Test
    fun `the queue counts a frame's UTF-8 bytes as OkHttp does`() = runBlocking {
        val queue = SendQueue()
        // 8 Mi characters of two bytes each: 16 MiB, so not one byte more fits.
        assertTrue(queue.offer("é".repeat(8 * MIB)))
        assertFalse(queue.offer("a"))
        assertEquals(1001, withTimeout(5_000) { queue.drain { } })
    }

    @Test
    fun `a closed queue refuses frames and keeps its first close's code and sends what came before`() = runBlocking {
        val queue = SendQueue()
        assertTrue(queue.offer("a"))
        queue.close(1000)
        assertFalse(queue.offer("b"))
        queue.close(4000)
        val sent = mutableListOf<String>()
        assertEquals(1000, withTimeout(5_000) { queue.drain { sent += it } })
        assertEquals(listOf("a"), sent)
    }

    @Test
    fun `a cancelled queue refuses frames and drops what it held with no close`() = runBlocking {
        val queue = SendQueue()
        assertTrue(queue.offer("a"))
        queue.cancel()
        assertFalse(queue.offer("b"))
        val sent = mutableListOf<String>()
        assertEquals(null, withTimeout(5_000) { queue.drain { sent += it } })
        assertEquals(emptyList(), sent)
    }

    private companion object {
        const val KIB = 1024
        const val MIB = 1024 * KIB
    }
}
