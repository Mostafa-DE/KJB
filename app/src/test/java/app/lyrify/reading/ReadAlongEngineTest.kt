package app.lyrify.reading

import app.lyrify.ai.BookTiming
import app.lyrify.ai.Ctc
import app.lyrify.ai.Emissions
import app.lyrify.ai.MixSource
import app.lyrify.ai.Progress
import app.lyrify.ai.Rates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin

/**
 * `:readalong`'s engine on fake audio and a fake model: a part's kept locate frames are its first, and the stream after
 * them (sought to the window before) gives the times a plain decode from the start gives; a resume sought exactly gives
 * the times one read from the start gives; each step opens the part once and closes it.
 */
class ReadAlongEngineTest {
    private val words = List(2_000) { "W" + ('A' + it % 26) + ('A' + it / 26 % 26) }
    private val opened = mutableListOf<Part>()

    /** [sec] seconds at 44.1 kHz whose samples depend only on their place; [seeks] each seek it took. */
    private inner class Part(sec: Int, private val exact: Boolean) : MixSource {
        private val frames = sec.toLong() * Rates.MIX
        private var at = 0L
        private var read = false
        val seeks = mutableListOf<Long>()
        var closed = false

        override val expectedFrames: Int get() = frames.toInt()

        override fun read(left: FloatArray, right: FloatArray, offset: Int, count: Int): Int {
            read = true
            val n = min(count.toLong(), frames - at).toInt()
            for (i in 0 until n) {
                val t = at + i
                left[offset + i] = (0.5 * sin(t * 0.0021) + (t * 2_654_435_761L % 1_000) / 4_000.0).toFloat()
                right[offset + i] = left[offset + i]
            }
            at += n
            return n
        }

        override fun seek(frame: Long): Boolean {
            if (!exact || read) return false
            seeks += frame
            at = frame
            return true
        }

        override fun close() {
            closed = true
        }
    }

    private fun engine(sec: Int, exact: Boolean = true) = ReadAlongEngine(::model, { Part(sec, exact).also(opened::add) }) {}

    private fun model(x: FloatArray): Emissions {
        val frames = if (x.size < 400) 0 else (x.size - 400) / 320 + 1
        return Emissions(frames, Ctc.CLASSES, DoubleArray(frames * Ctc.CLASSES) { ln(1.5 + x[it / Ctc.CLASSES * 320 + it % Ctc.CLASSES]) - x.size * 1e-7 })
    }

    private val quiet = Progress { _, _ -> }

    @Test
    fun `a part's first slice after its locate equals one decoded from the start, the rest sought to the window before`() {
        val located = engine(320)
        located.locate("part")
        val slices = mutableListOf<BookTiming.Slice>()
        val after = located.time("part", words, BookTiming.Cursor(0, 0), firstOnly = true, Int.MAX_VALUE, quiet) { slices += it }
        val plain = engine(320).time("part", words, BookTiming.Cursor(0, 0), firstOnly = true, Int.MAX_VALUE, quiet) {}

        assertEquals(plain, after)
        assertTrue(after.isNotEmpty())
        assertEquals(1, slices.size)
        assertEquals(listOf(BookTiming.seekFrame(1)), opened[1].seeks)
        assertEquals(emptyList<Long>(), opened[2].seeks)
        assertTrue(opened.all { it.closed })
    }

    @Test
    fun `a locate between two of a part's slices runs on the job's one model, one part's audio open at a time`() {
        var most = 0
        val engine = ReadAlongEngine({ x ->
            most = maxOf(most, opened.count { !it.closed })
            model(x)
        }, { Part(320, exact = true).also(opened::add) }) {}
        var next: BookTiming.Cursor? = null
        engine.time("this", words, BookTiming.Cursor(0, 0), firstOnly = true, Int.MAX_VALUE, quiet) { next = it.next }
        engine.locate("next")
        engine.time("this", words, checkNotNull(next), firstOnly = false, Int.MAX_VALUE, quiet) {}

        assertEquals(1, most)
        assertEquals(3, opened.size)
        assertTrue(opened.all { it.closed })
    }

    @Test
    fun `the stream beats with the part's frame at each window decoded, never going back`() {
        val beats = mutableListOf<Int>()
        ReadAlongEngine(::model, { Part(320, exact = true) }) { beats += it }.time("part", words, BookTiming.Cursor(0, 0), firstOnly = false, Int.MAX_VALUE, quiet) {}

        assertTrue(beats.toString(), beats.size >= 10 && beats.first() > 0 && beats.last() >= 15_000)
        assertEquals(beats.sorted(), beats)
    }

    @Test
    fun `a first slice stops at the step's quota, not at 300 s`() {
        val slices = mutableListOf<BookTiming.Slice>()
        engine(320).time("part", words, BookTiming.Cursor(0, 0), firstOnly = true, 12_000, quiet) { slices += it }

        assertTrue(slices.toString(), slices.single().next.frame <= 12_000)
    }

    @Test
    fun `a resume sought exactly gives the times one read from the start gives`() {
        var from: BookTiming.Cursor? = null
        engine(320).time("part", words, BookTiming.Cursor(0, 0), firstOnly = true, Int.MAX_VALUE, quiet) { from = it.next }
        val at = checkNotNull(from)
        val sought = engine(320).time("part", words, at, firstOnly = false, Int.MAX_VALUE, quiet) {}
        val read = engine(320, exact = false).time("part", words, at, firstOnly = false, Int.MAX_VALUE, quiet) {}

        assertEquals(read, sought)
        assertTrue(sought.isNotEmpty())
        assertEquals(listOf(BookTiming.seekFrame(BookTiming.startWindow(at.frame))), opened[1].seeks)
        assertEquals(emptyList<Long>(), opened[2].seeks)
    }
}
