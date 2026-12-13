package app.lyrify.llama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Design D's yields, on libnuqta.so built for this machine (gate h only). The image encoder yields once per encoder
 * layer, at `layer_out-<il>`, so 12 times for Nuqta's mmproj; the progress count moves at each yield, so an encode
 * slowed to 30 s or more never goes the hang stop's 20 s without progress; and a stop between two yields lands at the next.
 */
class NativeYieldTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(600)

    @Test
    fun `an encode yields exactly once per encoder layer`() = withModel(4) { handle ->
        val page = HostFiles.page()
        val read = Nuqta.read(handle, page.rgb, page.width, page.height) { Nuqta.stop(handle) } ?: error(Nuqta.lastError())
        assertEquals(Nuqta.End.STOPPED, read.end)
        assertEquals(LAYERS, Nuqta.counts(handle)[YIELDS])
    }

    @Test
    fun `an encode slowed to 30 s or more never goes 20 s without progress`() = withModel(1) { handle ->
        val page = HostFiles.page()
        val done = AtomicBoolean(false)
        var longest = 0L
        var encodeMs = 0L
        val watch = thread {
            var last = Nuqta.progress(handle)
            var moved = System.nanoTime()
            // The encode starts after the prompt's first text chunk, whose decode is the last tick before the first yield.
            var encodeStart = moved
            while (!done.get()) {
                val now = System.nanoTime()
                val progress = Nuqta.progress(handle)
                val yields = Nuqta.counts(handle)[YIELDS]
                if (progress != last) {
                    longest = maxOf(longest, (now - moved) / 1_000_000)
                    if (yields == 0L) encodeStart = now
                    last = progress
                    moved = now
                }
                if (encodeMs == 0L && yields == LAYERS) encodeMs = (now - encodeStart) / 1_000_000
                Thread.sleep(5)
            }
        }
        val read = try {
            Nuqta.read(handle, page.rgb, page.width, page.height) { Nuqta.stop(handle) } ?: error(Nuqta.lastError())
        } finally {
            done.set(true)
            watch.join()
        }
        assertEquals(Nuqta.End.STOPPED, read.end)
        assertEquals(LAYERS, Nuqta.counts(handle)[YIELDS])
        assertTrue("the encode took $encodeMs ms, too fast to stand for a slow phone", encodeMs >= 30_000)
        assertTrue("$longest ms without progress", longest < 20_000)
    }

    @Test
    fun `a stop between two yields lands at the next one`() = withModel(4) { handle ->
        val page = HostFiles.page()
        val stopper = thread {
            while (Nuqta.counts(handle)[YIELDS] < 5) Thread.sleep(1)
            Nuqta.stop(handle)
        }
        val read = Nuqta.read(handle, page.rgb, page.width, page.height) { } ?: error(Nuqta.lastError())
        stopper.join()
        assertEquals(Nuqta.End.STOPPED, read.end)
        assertEquals("", read.text)
        assertTrue("ended at yield ${Nuqta.counts(handle)[YIELDS]}", Nuqta.counts(handle)[YIELDS] <= 6)
    }

    private fun withModel(threads: Int, test: (Long) -> Unit) {
        val handle = HostFiles.loaded(threads)
        try {
            test(handle)
        } finally {
            Nuqta.free(handle)
        }
    }
}
