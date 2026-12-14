package app.lyrify.reading

import app.lyrify.ai.BookText
import app.lyrify.ai.BookTiming
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min

/**
 * Main's side of a job on a synthetic book whose parts start at known words: the order of locates and slices, the
 * gap each part is searched in, the first part's window, the user run's quota of decoded audio (its own, never earlier
 * runs'), each step cut at what is left, the checkpoint a resume starts from. Council r2: a part is timed only when its
 * audio ends, the quota counts what was decoded, a user run's last step takes a minute at least, a refused save stops the
 * run, a failed step counts toward the job and a busy model does not, a later part with no start is skipped. Council r3:
 * the part before a part with no start times only its own words and only those its audio reaches, a last slice with no
 * times leaves its part untimed, the failures' reset is saved with the slice, a silence and a refused save count toward
 * the job (the save ends the step at once), a model that fails every book counts none, a missing greedy file fails the step.
 */
class ReadAlongStepsTest {
    private val words = MutableList(600) { "W" + ('A' + it % 26) + ('A' + it / 26 % 26) }
    private val truth = listOf(0, 100, 200, 300, 400, 500)
    private val handed = mutableListOf<JobStep>()
    private val saved = mutableListOf<ReadAlongJob>()
    private var heard = emptyList<String>()

    private val logged = mutableListOf<String>()

    /**
     * Steps whose `:readalong` hears each part's start, and times one slice per step, its decode reaching [until], the
     * first slice's end, or the end of the part's audio ([audioMs], the shelf's lengths unless given), where it ends.
     */
    private fun steps(quota: Int = Int.MAX_VALUE, sliceFrame: Int = 15_000, audioMs: List<Long>? = null) = ReadAlongSteps(
        quota,
        hand = { job, slice ->
            val step = checkNotNull(job.step)
            handed += step
            if (step.kind == BookText.Step.Kind.LOCATE) {
                heard = words.subList(truth[step.part], truth[step.part] + 8)
                Handed(ReadAlongService.DONE)
            } else {
                val from = job.cursors[step.part]?.word ?: 0
                slice(BookTiming.Slice(mapOf(from to BookTiming.WordTime(0, 1)), BookTiming.Cursor(sliceFrame, from + 1)))
                val audio = ((audioMs ?: job.lengthsMs)[step.part] / 20).toInt()
                val limit = if (step.kind == BookText.Step.Kind.FIRST_SLICE) min(step.until, 15_000) else step.until
                Handed(ReadAlongService.DONE, min(limit, audio), audio <= limit)
            }
        },
        greedy = { heard },
        save = { job, _ -> saved += job; true },
        log = { logged += it },
    )

    private fun job(lengthsMs: List<Long>, playing: Int) =
        ReadAlongJob("book", "hash", lengthsMs.indices.map { "part$it" }, lengthsMs, playing, words, listOf(words.size))

    private fun step(kind: BookText.Step.Kind, part: Int, from: Int = 0, to: Int = 0, until: Int = Int.MAX_VALUE) = JobStep(kind, part, from, to, until)

    @Test
    fun `short parts are timed each after the next one is located, the long one takes the exception, until the user run's quota`() = runTest {
        val (end, job) = steps(ReadAlongSteps.USER_QUOTA).run(job(listOf(60_000, 100_000, 30_000, 900_000, 100_000), 0), 0 until 10)

        assertEquals(ReadAlongSteps.End.ENOUGH, end)
        assertEquals(
            listOf(
                step(BookText.Step.Kind.LOCATE, 0), step(BookText.Step.Kind.LOCATE, 1), step(BookText.Step.Kind.TIME, 0, 0, 100, 15_000),
                step(BookText.Step.Kind.LOCATE, 2), step(BookText.Step.Kind.TIME, 1, 100, 200, 12_000),
                step(BookText.Step.Kind.LOCATE, 3), step(BookText.Step.Kind.TIME, 2, 200, 300, 7_000),
                step(BookText.Step.Kind.FIRST_SLICE, 3, 300, 600, 5_500),
            ),
            handed,
        )
        assertEquals(mapOf(0 to 0, 1 to 100, 2 to 200, 3 to 300), job.starts)
        assertEquals(setOf(0, 1, 2), job.timed)
        assertEquals(mapOf(3 to JobCursor(15_000, 1)), job.cursors)
    }

    @Test
    fun `a user run's last step ends at what is left of its quota, not on a 300 s slice`() = runTest {
        val (end, _) = steps(ReadAlongSteps.USER_QUOTA).run(job(listOf(60_000, 900_000), 0), 0 until 10)

        assertEquals(ReadAlongSteps.End.ENOUGH, end)
        assertEquals(step(BookText.Step.Kind.FIRST_SLICE, 1, 100, 600, 12_000), handed.last())
    }

    @Test
    fun `a user run counts only the audio it decodes, parts timed by earlier runs do not stop it`() = runTest {
        val earlier = job(listOf(900_000, 900_000, 900_000), 2).copy(starts = mapOf(0 to 0, 1 to 100, 2 to 200), timed = setOf(0, 1))
        val (end, job) = steps(ReadAlongSteps.USER_QUOTA).run(earlier, null)

        assertEquals(ReadAlongSteps.End.ENOUGH, end)
        assertEquals(listOf(step(BookText.Step.Kind.FIRST_SLICE, 2, 200, 600, 15_000)), handed)
        assertEquals(mapOf(2 to JobCursor(15_000, 1)), job.cursors)
    }

    @Test
    fun `a part cut short by the quota keeps its checkpoint, untimed, for the next run`() = runTest {
        val resumed = job(listOf(900_000, 900_000), 0).copy(starts = mapOf(0 to 0, 1 to 100), cursors = mapOf(0 to JobCursor(14_750, 40)))
        val (end, job) = steps(ReadAlongSteps.USER_QUOTA, sliceFrame = 29_750).run(resumed, null)

        assertEquals(ReadAlongSteps.End.ENOUGH, end)
        assertEquals(listOf(step(BookText.Step.Kind.TIME, 0, 0, 100, 29_750)), handed)
        assertEquals(emptySet<Int>(), job.timed)
        assertEquals(mapOf(0 to JobCursor(29_750, 41)), job.cursors)
    }

    @Test
    fun `from part 4 of 6 the parts after are found after the start before them, then the parts before in their gaps`() = runTest {
        for (i in 0 until 4) words[550 + i] = words[100 + i]
        val (end, job) = steps().run(job(List(6) { 900_000L }, 3), 250 until 350)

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
        val (end, job) = steps().run(job(listOf(900_000, 900_000), 1), 0 until 10)

        assertEquals(ReadAlongSteps.End.WIDER, end)
        assertEquals(listOf(step(BookText.Step.Kind.LOCATE, 1)), handed)
        assertEquals(emptyMap<Int, Int>(), job.starts)
    }

    @Test
    fun `a resume keeps its located starts and goes on from the checkpoint, its first slice not run again`() = runTest {
        val resumed = job(listOf(900_000, 900_000), 0).copy(starts = mapOf(0 to 0, 1 to 100), cursors = mapOf(0 to JobCursor(15_000, 40)))
        val (end, job) = steps(sliceFrame = 45_000).run(resumed, null)

        assertEquals(ReadAlongSteps.End.DONE, end)
        assertEquals(listOf(step(BookText.Step.Kind.TIME, 0, 0, 100), step(BookText.Step.Kind.TIME, 1, 100, 600)), handed)
        assertEquals(setOf(0, 1), job.timed)
        assertEquals(JobCursor(45_000, 41), saved.first { it.step?.kind == BookText.Step.Kind.TIME }.cursors[0])
    }

    @Test
    fun `a part not measured yet is timed until the quota and keeps its checkpoint, never marked timed by its length`() = runTest {
        val (end, job) = steps(ReadAlongSteps.USER_QUOTA, audioMs = listOf(600_000, 900_000)).run(job(listOf(0, 900_000), 0), 0 until 10)

        assertEquals(ReadAlongSteps.End.ENOUGH, end)
        assertEquals(listOf(step(BookText.Step.Kind.LOCATE, 0), step(BookText.Step.Kind.LOCATE, 1), step(BookText.Step.Kind.TIME, 0, 0, 100, 15_000)), handed)
        assertEquals(emptySet<Int>(), job.timed)
        assertEquals(mapOf(0 to JobCursor(15_000, 1)), job.cursors)
    }

    @Test
    fun `a part longer than its length on the shelf is timed past that length, and marked timed only where its audio ends`() = runTest {
        val (end, job) = steps(audioMs = listOf(400_000, 900_000)).run(job(listOf(60_000, 900_000), 0), 0 until 10)

        assertEquals(ReadAlongSteps.End.DONE, end)
        assertEquals(setOf(0, 1), job.timed)
        val (_, cut) = ReadAlongSteps(ReadAlongSteps.USER_QUOTA, { at, slice ->
            if (at.step?.kind == BookText.Step.Kind.LOCATE) heard = words.subList(truth[at.step!!.part], truth[at.step!!.part] + 8)
            else slice(BookTiming.Slice(mapOf(0 to BookTiming.WordTime(0, 1)), BookTiming.Cursor(15_000, 1)))
            Handed(ReadAlongService.DONE, if (at.step?.kind == BookText.Step.Kind.LOCATE) 0 else 15_000, false)
        }, { heard }, { _, _ -> true }, {}).run(job(listOf(60_000, 900_000), 0), 0 until 10)
        assertEquals(emptySet<Int>(), cut.timed)
        assertEquals(mapOf(0 to JobCursor(15_000, 1)), cut.cursors)
    }

    @Test
    fun `a user run with less than a minute of its quota left still takes a last step of a minute`() = runTest {
        val (end, _) = steps(ReadAlongSteps.USER_QUOTA).run(job(listOf(270_000, 900_000), 0), 0 until 10)

        assertEquals(ReadAlongSteps.End.ENOUGH, end)
        assertEquals(step(BookText.Step.Kind.FIRST_SLICE, 1, 100, 600, ReadAlongSteps.MIN_FRAMES), handed.last())
    }

    @Test
    fun `a refused save ends the step at once and counts toward the job, its checkpoint at the last slice saved`() = runTest {
        val sent = mutableListOf<BookTiming.Slice>()
        val resumed = job(listOf(900_000, 900_000), 0).copy(starts = mapOf(0 to 0, 1 to 100))
        val (end, job) = ReadAlongSteps(Int.MAX_VALUE, { _, slice ->
            // As the port: the step's replies stop being taken at the first slice refused.
            val all = listOf(
                BookTiming.Slice(mapOf(0 to BookTiming.WordTime(0, 1)), BookTiming.Cursor(14_000, 1)),
                BookTiming.Slice(mapOf(1 to BookTiming.WordTime(2, 3)), BookTiming.Cursor(28_000, 2)),
                BookTiming.Slice(mapOf(2 to BookTiming.WordTime(4, 5)), BookTiming.Cursor(42_000, 3)),
            )
            if (all.all { sent += it; slice(it) }) Handed(ReadAlongService.DONE, 45_000, true) else null
        }, { heard }, { _, times -> times.isEmpty() || 2 !in times.keys && 1 !in times.keys }, {}).run(resumed, null)

        assertEquals(ReadAlongSteps.End.STOPPED, end)
        assertEquals(2, sent.size)
        assertEquals(mapOf(0 to JobCursor(14_000, 1)), job.cursors)
        assertEquals(emptySet<Int>(), job.timed)
        assertEquals(1, job.failures)
    }

    @Test
    fun `a failed step counts toward the job's failures and ends the run, a done step clears them, a busy model counts none`() = runTest {
        val resumed = job(listOf(900_000, 900_000), 0).copy(starts = mapOf(0 to 0, 1 to 100), failures = 1)
        fun answering(what: Int) = ReadAlongSteps(Int.MAX_VALUE, { _, _ -> Handed(what) }, { heard }, { job, _ -> saved += job; true }, {})

        val (failed, counted) = answering(ReadAlongService.FAILED).run(resumed, null)
        assertEquals(ReadAlongSteps.End.FAILED to 2, failed to counted.failures)
        assertEquals(2, saved.last().failures)
        val (busy, waited) = answering(ReadAlongService.BUSY).run(resumed, null)
        assertEquals(ReadAlongSteps.End.BUSY to 1, busy to waited.failures)
        assertEquals(0, steps().run(resumed, null).second.failures)
    }

    @Test
    fun `a silence or a dead process counts toward the job's failures, a model that fails every book counts none`() = runTest {
        val resumed = job(listOf(900_000, 900_000), 0).copy(starts = mapOf(0 to 0, 1 to 100), failures = 1)

        val (silent, counted) = ReadAlongSteps(Int.MAX_VALUE, { _, _ -> null }, { heard }, { job, _ -> saved += job; true }, {}).run(resumed, null)
        assertEquals(ReadAlongSteps.End.STOPPED to 2, silent to counted.failures)
        assertEquals(2, saved.last().failures)
        val (model, waited) = ReadAlongSteps(Int.MAX_VALUE, { _, _ -> Handed(ReadAlongService.MODEL) }, { heard }, { _, _ -> true }, {}).run(resumed, null)
        assertEquals(ReadAlongSteps.End.MODEL to 1, model to waited.failures)
    }

    @Test
    fun `a locate whose greedy words are gone fails that step and counts toward the job`() = runTest {
        val (end, job) = ReadAlongSteps(Int.MAX_VALUE, { _, _ -> Handed(ReadAlongService.DONE) }, { null }, { _, _ -> true }, {}).run(job(listOf(60_000, 60_000), 0), 0 until 10)

        assertEquals(ReadAlongSteps.End.FAILED to 1, end to job.failures)
        assertEquals(emptyMap<Int, Int>(), job.starts)
    }

    @Test
    fun `the failures' reset is saved with each slice, so a user run that ends on its quota leaves the count at 0 on file`() = runTest {
        val resumed = job(listOf(900_000, 900_000), 0).copy(starts = mapOf(0 to 0, 1 to 100), failures = 2)
        val (end, _) = ReadAlongSteps(ReadAlongSteps.USER_QUOTA, { _, slice ->
            slice(BookTiming.Slice(mapOf(0 to BookTiming.WordTime(0, 1)), BookTiming.Cursor(15_000, 1)))
            Handed(ReadAlongService.DONE, 15_000, false)
        }, { heard }, { job, _ -> saved += job; true }, {}).run(resumed, null)
        val onFile = saved.last()
        val (_, failed) = ReadAlongSteps(Int.MAX_VALUE, { _, _ -> Handed(ReadAlongService.FAILED) }, { heard }, { _, _ -> true }, {}).run(onFile, null)

        assertEquals(ReadAlongSteps.End.ENOUGH, end)
        assertEquals(0, onFile.failures)
        assertEquals(1, failed.failures)
    }

    @Test
    fun `from part 3 of 4 with part 2's start not found, part 1 times only its own words its audio reaches, never part 3's or 4's`() = runTest {
        val file = HashMap<Int, BookTiming.WordTime>()
        // A part's audio reaches 80 words: its last slice owns every word to the step's end, or only those 80.
        val (end, job) = ReadAlongSteps(Int.MAX_VALUE, { at, slice ->
            val step = checkNotNull(at.step)
            if (step.kind == BookText.Step.Kind.LOCATE) {
                heard = if (step.part == 1) List(8) { "QQ$it" } else words.subList(truth[step.part], truth[step.part] + 8)
            } else {
                val owned = if (step.owns) step.to - step.from else min(80, step.to - step.from)
                slice(BookTiming.Slice((0 until owned).associateWith { BookTiming.WordTime(step.part, step.part) }, BookTiming.Cursor(1, owned)))
            }
            Handed(ReadAlongService.DONE, 1, true)
        }, { heard }, { _, times -> file += times; true }, { logged += it }).run(job(List(4) { 200_000L }, 2), null)

        assertEquals(ReadAlongSteps.End.DONE, end)
        assertEquals(setOf(1), job.noStart)
        assertEquals(setOf(0, 2, 3), job.timed)
        assertEquals((0 until 80).associateWith { BookTiming.WordTime(0, 0) }, file.filterKeys { it < 200 })
        assertEquals((200 until 300).associateWith { BookTiming.WordTime(2, 2) } + (300 until 600).associateWith { BookTiming.WordTime(3, 3) }, file.filterKeys { it >= 200 })
    }

    @Test
    fun `a part's last slice with times marks the part timed in the same write as its times, so a kill between can't lose it`() = runTest {
        val writes = mutableListOf<Pair<ReadAlongJob, Map<Int, BookTiming.WordTime>>>()
        val resumed = job(listOf(60_000, 60_000), 0).copy(starts = mapOf(0 to 0, 1 to 100))
        ReadAlongSteps(Int.MAX_VALUE, { _, slice ->
            slice(BookTiming.Slice(mapOf(0 to BookTiming.WordTime(0, 1)), BookTiming.Cursor(3_000, 1), final = true))
            Handed(ReadAlongService.DONE, 3_000, true)
        }, { heard }, { job, times -> writes += job to times; true }, {}).run(resumed, null)

        val (job, times) = writes.first { it.second.isNotEmpty() }
        assertEquals(mapOf(0 to BookTiming.WordTime(0, 1)), times)
        assertTrue(0 in job.timed)
        assertFalse(0 in job.cursors)
    }

    @Test
    fun `a part whose last slice got no times, past the budget, is left untimed and logged`() = runTest {
        val resumed = job(listOf(60_000, 60_000), 0).copy(starts = mapOf(0 to 0, 1 to 100))
        val (end, job) = ReadAlongSteps(Int.MAX_VALUE, { _, slice ->
            slice(BookTiming.Slice(emptyMap(), BookTiming.Cursor(3_000, 0)))
            Handed(ReadAlongService.DONE, 3_000, true)
        }, { heard }, { _, _ -> true }, { logged += it }).run(resumed, null)

        assertEquals(ReadAlongSteps.End.DONE, end)
        assertEquals(emptySet<Int>(), job.timed)
        assertTrue(logged.toString(), logged.any { it.endsWith("part 1: its last slice got no times, left untimed") })
    }

    @Test
    fun `a later part with no start in its gap is skipped, logged, and the parts after it are still timed`() = runTest {
        for (i in 0 until 8) words[200 + i] = "XX$i"
        val (end, job) = ReadAlongSteps(Int.MAX_VALUE, { at, slice ->
            val step = checkNotNull(at.step)
            if (step.kind == BookText.Step.Kind.LOCATE) heard = if (step.part == 2) List(8) { "QQ$it" } else words.subList(truth[step.part], truth[step.part] + 8)
            else slice(BookTiming.Slice(mapOf(0 to BookTiming.WordTime(0, 1)), BookTiming.Cursor(1, 1)))
            Handed(ReadAlongService.DONE, 0, true)
        }, { heard }, { _, _ -> true }, { logged += it }).run(job(List(4) { 200_000L }, 0), 0 until 10)

        assertEquals(ReadAlongSteps.End.DONE, end)
        assertEquals(setOf(2), job.noStart)
        assertEquals(setOf(0, 1, 3), job.timed)
        assertTrue(logged.toString(), logged.any { it.endsWith("part 3: no start found, skipped") })
    }
}
