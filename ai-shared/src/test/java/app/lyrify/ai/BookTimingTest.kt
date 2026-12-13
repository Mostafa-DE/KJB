package app.lyrify.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.double
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.ln
import kotlin.math.sin

/**
 * Book timing against lyrify-bench R1's frozen candidate B. The golden (book_slice.*, made by the bench's own run_b and
 * finish through the sealed harness) is the first 300 s slice of a T2 dev chapter: its float32 log-probabilities, byte j
 * of value i at j x n + i, and the chapter's text as letter ids, from a public-domain book (Lost Man's Lane). The output
 * rule's expectations come from candidates.output. The bench's `scripts/export_readalong_golden.py` makes the golden
 * and `scripts/add_readalong_freeze.py` adds its open sentence and frozen numbers.
 */
class BookTimingTest {
    private fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream("/ai/$name")) { "missing $name" }

    private val golden: JsonObject by lazy { Json.parseToJsonElement(resource("book_slice.json").reader().readText()).jsonObject }

    private val goldenEmissions: Emissions by lazy {
        val shuffled = GZIPInputStream(resource("book_slice.f32.gz")).use { it.readBytes() }
        val n = shuffled.size / 4
        val bytes = ByteArray(shuffled.size) { shuffled[(it % 4) * n + it / 4] }
        val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        Emissions(golden.getValue("frames").jsonPrimitive.int, Ctc.CLASSES, DoubleArray(n) { floats.get(it).toDouble() })
    }

    private val goldenWords: List<String> by lazy {
        golden.getValue("words").jsonArray.map { w -> w.jsonArray.joinToString("") { "ETAONIHSRDLUMWCFGYPBVK'XJQZ"[it.jsonPrimitive.int - 5].toString() } }
    }

    private fun JsonObject.ints(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.int }

    @Test
    fun `the frozen numbers are r1-freeze-1's B-4-10-e1, as the golden copied them from FREEZE_json and candidates_py`() {
        val freeze = golden.getValue("freeze").jsonObject
        val costs = freeze.getValue("costs").jsonObject
        fun JsonObject.num(key: String) = getValue(key).jsonPrimitive.double
        assertEquals(
            Ctc.SkipCosts(costs.num("frame"), costs.num("edge"), costs.num("word"), costs.getValue("free_end").jsonPrimitive.boolean),
            BookTiming.FROZEN.skip,
        )
        assertEquals(freeze.num("slice_sec"), BookTiming.FROZEN.sliceSec, 0.0)
        assertEquals(freeze.num("overlap_sec"), BookTiming.FROZEN.overlapSec, 0.0)
        assertEquals(freeze.num("words_per_sec"), BookTiming.FROZEN.wordsPerSec, 0.0)
        assertEquals(freeze.getValue("extra_words").jsonPrimitive.int, BookTiming.FROZEN.extraWords)
        // BookTiming has no confidence, E1 or E3: the freeze must have them at 0 and off.
        assertEquals(listOf(0.0, false, false), listOf(freeze.num("theta"), freeze.getValue("e1").jsonPrimitive.boolean, freeze.getValue("e3").jsonPrimitive.boolean))
        assertEquals("B-4-10-e1, lyrify-bench r1-freeze-1 (bench ${freeze.getValue("bench").jsonPrimitive.content.take(8)})", BookTiming.FROZEN.source)
        assertEquals("B-4-10-e1", freeze.getValue("config").jsonPrimitive.content)
    }

    @Test
    fun `the first slice of a dev chapter is the bench's, every time to the millisecond`() {
        val slice = BookTiming.slice(goldenEmissions, goldenWords, BookTiming.Cursor(0, 0), final = false)
        val (frame, word) = golden.ints("next")
        assertEquals(BookTiming.Cursor(frame, word), slice.next)

        val counts = golden.ints("sentence_words")
        val lengths = golden.ints("text_lengths")
        val times = BookTiming.sentences(counts, slice.words).take(lengths.size)
        val expected = golden.getValue("sentences").jsonArray.map { it.jsonArray }
        assertEquals(lengths.size, expected.size)
        assertEquals(
            expected.map { s -> listOf(s[1].jsonPrimitive.int, s[2].jsonPrimitive.int, s[3].jsonArray.map { it.jsonPrimitive.intOrNull }) },
            expected.map { s ->
                val t = requireNotNull(times[s[0].jsonPrimitive.int])
                listOf(t.start * 20, t.end * 20, t.wordStarts.map { it?.times(20) })
            },
        )

        // The sentence the cursor cuts: the words this slice owns have the bench's starts.
        val (open, firstWord, openStarts) = golden.getValue("open_sentence").jsonArray
        assertEquals(lengths.size, open.jsonPrimitive.int)
        assertEquals(counts.take(lengths.size).sum(), firstWord.jsonPrimitive.int)
        assertEquals(word - firstWord.jsonPrimitive.int, openStarts.jsonArray.size)
        assertEquals(
            openStarts.jsonArray.map { it.jsonPrimitive.intOrNull },
            (firstWord.jsonPrimitive.int until word).map { slice.words[it]?.start?.times(20) },
        )
        assertEquals((0 until word).filter { it in slice.words }, slice.words.keys.sorted())

        val lit = golden.getValue("lit").jsonArray.map { it.jsonArray }
        val sure = golden.getValue("sure").jsonArray.map { it.jsonPrimitive.boolean }
        assertEquals(lit.indices.toList(), lit.map { it[1].jsonPrimitive.int })
        assertEquals(lit.indices.map { BookTiming.Lit(lit[it][0].jsonPrimitive.int.toLong(), sure[it]) }, BookTiming.lit(times, lengths))
    }

    @Test
    fun `a slice whose trellis is past the byte budget gets no times and moves on, never a crash`() {
        val slice = BookTiming.slice(goldenEmissions, goldenWords, BookTiming.Cursor(0, 0), final = true, budget = Ctc.Budget(maxBytes = 1_000_000))
        assertEquals(BookTiming.Slice(emptyMap(), BookTiming.Cursor(goldenEmissions.frames, 0)), slice)
    }

    @Test
    fun `words not in the encoder's form fail the part at entry, before any audio is read`() {
        for (bad in listOf("", "BOYS'", "TWO-WAY", "Two", "1820", "A B")) {
            val words = listOf("A", "TALE", bad, "OF")
            val asked = mutableListOf<Int>()
            val frames = BookTiming.Frames { from, to -> asked += from; goldenEmissions.slice(from, to) }
            val error = assertThrows(IllegalArgumentException::class.java) { BookTiming.part(words, frames) }
            assertEquals("word 2 is not one encoder word", error.message)
            assertEquals(emptyList<Int>(), asked)
            assertThrows(IllegalArgumentException::class.java) { BookTiming.slice(goldenEmissions, words, BookTiming.Cursor(0, 0), final = true) }
        }
    }

    @Test
    fun `lit takes one text length per sentence`() {
        assertThrows(IllegalArgumentException::class.java) { BookTiming.lit(listOf(null, null), listOf(4)) }
    }

    @Test
    fun `a part checkpoints after each slice, the last saying it is the part's last, and a resume from a checkpoint gives the same slices`() {
        // One frame past the golden: its first slice is not the part's last, as in the chapter.
        val em = Emissions.concat(listOf(goldenEmissions, goldenEmissions.slice(0, 1)))
        val frames = BookTiming.Frames { from, to -> em.slice(from, to) }
        val heard = mutableListOf<BookTiming.Slice>()
        val all = BookTiming.part(goldenWords, frames, checkpoint = { heard += it })

        assertEquals(2, heard.size)
        assertEquals(listOf(false, true), heard.map { it.final })
        assertEquals(BookTiming.slice(goldenEmissions, goldenWords, BookTiming.Cursor(0, 0), final = false), heard[0])
        // The last slice owns every word left.
        assertEquals(goldenWords.size, heard[1].next.word)
        assertEquals(heard[0].words + heard[1].words, all)

        val resumed = mutableListOf<BookTiming.Slice>()
        val rest = BookTiming.part(goldenWords, BookTiming.Frames { from, to -> em.slice(from, to) }, heard[0].next, checkpoint = { resumed += it })
        assertEquals(listOf(heard[1]), resumed)
        assertEquals(heard[1].words, rest)
    }

    @Test
    fun `a part's last slice that does not own the words left times only those its audio reaches`() {
        // Text past the audio: the words of a part with no start, after the golden's own.
        val words = goldenWords + List(2_000) { "THE" }
        val heard = mutableListOf<BookTiming.Slice>()
        val times = BookTiming.part(words, BookTiming.Frames { from, to -> goldenEmissions.slice(from, to) }, owns = false, checkpoint = { heard += it })

        assertEquals(1, heard.size)
        assertTrue(times.isNotEmpty())
        assertTrue("${heard[0].next.word} of ${words.size}", heard[0].next.word < words.size)
        assertEquals(emptyList<Int>(), times.keys.filter { it >= goldenWords.size })
    }

    @Test
    fun `a run's quota that does not land on a slice ends the slice there, not as the part's last, and stops`() {
        val em = Emissions.concat(listOf(goldenEmissions, goldenEmissions.slice(0, 1)))
        val asked = mutableListOf<Pair<Int, Int>>()
        val heard = mutableListOf<BookTiming.Slice>()
        BookTiming.part(goldenWords, BookTiming.Frames { from, to -> asked += from to to; em.slice(from, to) }, until = 12_000, checkpoint = { heard += it })

        assertEquals(listOf(0 to 12_001), asked)
        assertEquals(listOf(BookTiming.slice(goldenEmissions.slice(0, 12_000), goldenWords, BookTiming.Cursor(0, 0), final = false)), heard)
    }

    @Test
    fun `streamed emissions are the whole song's, window by window, for short and long parts`() {
        for (seconds in listOf(0.01, 10.0, 30.0, 30.0 + 1.0 / 16_000, 55.0, 61.3, 330.7)) {
            val stem = stem(seconds)
            val whole = Ctc.wholeSong(stem, emissions = ::model)
            val stream = BookTiming.Stream(reader(stem), ::model)
            var from = 0
            while (from <= whole.frames) {
                assertEmissionsEqual("$seconds s from $from", whole.slice(from, from + 15_001), stream.get(from, from + 15_001))
                from += 4_321
            }
        }
    }

    @Test
    fun `a resumed stream reads the windows before its first frame but runs only the windows it keeps`() {
        val stem = stem(200.0)
        val whole = Ctc.wholeSong(stem, emissions = ::model)
        val runs = mutableListOf<Int>()
        val stream = BookTiming.Stream(reader(stem), { x -> runs += x.size; model(x) })
        assertEmissionsEqual("resume", whole.slice(7_000, 8_000), stream.get(7_000, 8_000))
        // Window 4's kept frames end at 6375 and window 5's at 7625: windows 5 and 6 run.
        assertEquals(listOf(480_000, 480_000), runs)
    }

    @Test
    fun `a stream started at the window before the first kept one, on audio from that window, gives the same emissions`() {
        val stem = stem(200.0)
        val whole = Ctc.wholeSong(stem, emissions = ::model)
        for (frame in listOf(1_400, 3_000, 7_000, 9_000)) {
            val k = BookTiming.startWindow(frame)
            val runs = mutableListOf<Int>()
            val audio = stem.copyOfRange(Math.rint(k * Ctc.SONG_HOP_SEC * 16_000).toInt(), stem.size)
            val stream = BookTiming.Stream(reader(audio), { x -> runs += x.size; model(x) }, startWindow = k)
            assertEmissionsEqual("from window $k", whole.slice(frame, frame + 1_000), stream.get(frame, frame + 1_000))
            if (frame == 7_000) assertEquals(listOf(480_000, 480_000), runs)
        }
    }

    @Test
    fun `a resume seeks to the hop one before the first window that keeps its frame`() {
        // Window 1 keeps frames 1375 to 2624, window 2 from 2625.
        assertEquals(0, BookTiming.startWindow(1_374))
        assertEquals(0, BookTiming.startWindow(2_624))
        assertEquals(1, BookTiming.startWindow(2_625))
        assertEquals(4, BookTiming.startWindow(7_000))
        assertEquals(4 * 25 * 44_100L, BookTiming.seekFrame(4))
        assertEquals(0L, BookTiming.seekFrame(0))
    }

    @Test
    fun `a sentence starts at its first word, ends at its last timed word's end, and has no time when its first word has none`() {
        val times = mapOf(0 to BookTiming.WordTime(10, 14), 1 to BookTiming.WordTime(15, 30), 3 to BookTiming.WordTime(40, 41), 4 to BookTiming.WordTime(50, 52))
        assertEquals(
            listOf(BookTiming.SentenceTime(10, 30, listOf(10, 15)), null, BookTiming.SentenceTime(50, 52, listOf(50, null)), null, BookTiming.SentenceTime(60, 61, listOf(60))),
            BookTiming.sentences(listOf(2, 2, 2, 0, 1), times + (6 to BookTiming.WordTime(60, 61))),
        )
    }

    @Test
    fun `sentences light in order, untimed ones between their neighbours by text length, as the bench's output`() {
        fun lit(starts: List<Int?>, lengths: List<Int>) = BookTiming.lit(starts.map { it?.let { s -> BookTiming.SentenceTime(s, s + 1, listOf(s)) } }, lengths)
        fun expected(vararg ms: Pair<Long, Boolean>) = ms.map { (t, sure) -> BookTiming.Lit(t, sure) }
        // A start that breaks the order loses its time and is rough.
        assertEquals(expected(1000L to true, 1333L to false, 1667L to false, 2000L to true), lit(listOf(50, null, 25, 100), listOf(9, 9, 9, 9)))
        // Two at the same time: the later one loses it; before the first timed one, its time.
        assertEquals(expected(1000L to false, 1000L to true, 1840L to false, 2080L to false, 2400L to true), lit(listOf(null, 50, 50, null, 120), listOf(3, 20, 5, 7, 1)))
        assertEquals(expected(1540L to true, 2149L to false, 2236L to false, 4020L to true), lit(listOf(77, null, null, 201), listOf(13, 1, 40, 2)))
        assertEquals(emptyList<BookTiming.Lit>(), lit(listOf(null, null), listOf(4, 4)))
    }

    private fun assertEmissionsEqual(message: String, expected: Emissions, actual: Emissions) {
        assertEquals("$message frames", expected.frames, actual.frames)
        for (t in 0 until expected.frames) for (c in 0 until Ctc.CLASSES) assertEquals("$message $t $c", expected[t, c], actual[t, c], 0.0)
    }

    private fun stem(seconds: Double) = FloatArray((seconds * 16_000).toInt()) { (0.3 * sin(it * 0.0123) + 0.05 * sin(it * 0.7)).toFloat() }

    /** The stem in uneven pieces, as a decoder gives it. */
    private fun reader(stem: FloatArray): (FloatArray, Int, Int) -> Int {
        var at = 0
        return { out, offset, count ->
            val n = minOf(count, 7_777, stem.size - at)
            stem.copyInto(out, offset, at, at + n)
            at += n
            n
        }
    }

    /** wav2vec2's frame count, and values that depend on the window's own samples and length. */
    private fun model(x: FloatArray): Emissions {
        val frames = if (x.size < 400) 0 else (x.size - 400) / 320 + 1
        return Emissions(frames, Ctc.CLASSES, DoubleArray(frames * Ctc.CLASSES) { ln(1.5 + x[it / Ctc.CLASSES * 320 + it % Ctc.CLASSES]) - x.size * 1e-7 })
    }
}
