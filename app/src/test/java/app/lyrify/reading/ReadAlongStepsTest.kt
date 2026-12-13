package app.lyrify.reading

import app.lyrify.ai.BookText
import app.lyrify.ai.BookTiming
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Main's side of a job on a synthetic book whose parts start at known words: the order of locates and slices, the
 * gap each part is searched in, the first part's window, the run's 300 s, the checkpoint a resume starts from.
 */
class ReadAlongStepsTest {
    private val words = MutableList(600) { "W" + ('A' + it % 26) + ('A' + it / 26 % 26) }
    private val truth = listOf(0, 100, 200, 300, 400, 500)
    private val handed = mutableListOf<JobStep>()
    private val saved = mutableListOf<ReadAlongJob>()
    private var heard = emptyList<String>()

    private fun steps(sliceFrame: Int = 15_000) = ReadAlongSteps(
        hand = { job, slice ->
            val step = checkNotNull(job.step)
            handed += step
            if (step.kind == BookText.Step.Kind.LOCATE) {
                heard = words.subList(truth[step.part], truth[step.part] + 8)
            } else {
                val from = job.cursors[step.part]?.word ?: 0
                slice(BookTiming.Slice(mapOf(from to BookTiming.WordTime(0, 1)), BookTiming.Cursor(sliceFrame, from + 1)))
            }
            true
        },
        greedy = { heard },
        save = { job, _ -> saved += job },
        log = {},
    )

    private fun job(lengthsMs: List<Long>, playing: Int) =
        ReadAlongJob("book", "hash", lengthsMs.indices.map { "part$it" }, lengthsMs, playing, words, listOf(words.size))

    private fun step(kind: BookText.Step.Kind, part: Int, from: Int = 0, to: Int = 0) = JobStep(kind, part, from, to)

    @Test
    fun `short parts are timed each after the next one is located, until the run's 300 s, and the long one takes the exception`() = runTest {
        val (end, job) = steps().run(job(listOf(60_000, 200_000, 30_000, 900_000, 100_000), 0), 0 until 10) { ReadAlongSteps.timedMs(it) >= 300_000 }

        assertEquals(ReadAlongSteps.End.ENOUGH, end)
        assertEquals(
            listOf(
                step(BookText.Step.Kind.LOCATE, 0), step(BookText.Step.Kind.LOCATE, 1), step(BookText.Step.Kind.TIME, 0, 0, 100),
                step(BookText.Step.Kind.LOCATE, 2), step(BookText.Step.Kind.TIME, 1, 100, 200),
                step(BookText.Step.Kind.LOCATE, 3), step(BookText.Step.Kind.TIME, 2, 200, 300),
                step(BookText.Step.Kind.FIRST_SLICE, 3, 300, 600),
            ),
            handed,
        )
        assertEquals(mapOf(0 to 0, 1 to 100, 2 to 200, 3 to 300), job.starts)
        assertEquals(setOf(0, 1, 2), job.timed)
        assertEquals(mapOf(3 to JobCursor(15_000, 1)), job.cursors)
    }

    @Test
    fun `from part 4 of 6 the parts after are found after the start before them, then the parts before in their gaps`() = runTest {
        for (i in 0 until 4) words[550 + i] = words[100 + i]
        val (end, job) = steps().run(job(List(6) { 900_000L }, 3), 250 until 350) { false }

        assertEquals(ReadAlongSteps.End.DONE, end)
        assertEquals(mapOf(0 to 0, 1 to 100, 2 to 200, 3 to 300, 4 to 400, 5 to 500), job.starts)
        assertEquals((0..5).toSet(), job.timed)
        assertEquals(
            listOf(
                BookText.Step.Kind.LOCATE to 3, BookText.Step.Kind.FIRST_SLICE to 3, BookText.Step.Kind.LOCATE to 4, BookText.Step.Kind.TIME to 3,
                BookText.Step.Kind.LOCATE to 5, BookText.Step.Kind.TIME to 4, BookText.Step.Kind.TIME to 5,
                BookText.Step.Kind.LOCATE to 2, BookText.Step.Kind.TIME to 2, BookText.Step.Kind.LOCATE to 1, BookText.Step.Kind.TIME to 1,
                BookText.Step.Kind.LOCATE to 0, BookText.Step.Kind.TIME to 0,
            ),
            handed.map { it.kind to it.part },
        )
    }

    @Test
    fun `a first part whose start is not in the window asks for the whole text, and timed nothing`() = runTest {
        val (end, job) = steps().run(job(listOf(900_000, 900_000), 1), 0 until 10) { false }

        assertEquals(ReadAlongSteps.End.WIDER, end)
        assertEquals(listOf(step(BookText.Step.Kind.LOCATE, 1)), handed)
        assertEquals(emptyMap<Int, Int>(), job.starts)
    }

    @Test
    fun `a resume keeps its located starts and goes on from the checkpoint, its first slice not run again`() = runTest {
        val resumed = job(listOf(900_000, 900_000), 0).copy(starts = mapOf(0 to 0, 1 to 100), cursors = mapOf(0 to JobCursor(15_000, 40)))
        val (end, job) = steps(sliceFrame = 45_000).run(resumed, null) { false }

        assertEquals(ReadAlongSteps.End.DONE, end)
        assertEquals(listOf(step(BookText.Step.Kind.TIME, 0, 0, 100), step(BookText.Step.Kind.TIME, 1, 100, 600)), handed)
        assertEquals(setOf(0, 1), job.timed)
        assertEquals(JobCursor(45_000, 41), saved.first { it.step?.kind == BookText.Step.Kind.TIME }.cursors[0])
    }
}
