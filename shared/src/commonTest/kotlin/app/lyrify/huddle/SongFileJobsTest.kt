package app.lyrify.huddle

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

/** When the iPhone's uploads and downloads of song files run ([SongFileJobs]), by the test's clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class SongFileJobsTest {
    private val network = MutableStateFlow(FileNetwork.WIFI)
    private val open = MutableStateFlow(true)
    private val said = mutableListOf<String>()

    /** Each run, as it begins and as it ends, with the test's minute. */
    private val heard = mutableListOf<String>()

    private fun TestScope.jobs(run: suspend (between: suspend () -> Unit) -> FileStep) = SongFileJobs(backgroundScope, network, open, said::add) { fileId, sending, between ->
        val name = if (sending) "send $fileId" else "receive $fileId"
        heard += "$name at ${currentTime / 60_000}"
        var end = "stopped"
        try {
            run(between).also { end = it.name }
        } finally {
            heard += "$name $end"
        }
    }

    private fun TestScope.heardSoFar(): List<String> {
        runCurrent()
        return heard.toList().also { heard.clear() }
    }

    @Test
    fun `a file has one run at a time and its upload and its download are two`() = runTest {
        val ends = CompletableDeferred<FileStep>()
        val jobs = jobs { ends.await() }
        jobs.receive("F1", wifiOnly = false, follow = false)
        runCurrent()
        jobs.receive("F1", wifiOnly = false, follow = false)
        jobs.send("F1")
        jobs.send("F1")
        assertEquals(listOf("receive F1 at 0", "send F1 at 0"), heardSoFar())
        ends.complete(FileStep.DONE)
        assertEquals(listOf("receive F1 DONE", "send F1 DONE"), heardSoFar())
        jobs.receive("F1", wifiOnly = false, follow = false)
        assertEquals(listOf("receive F1 at 0", "receive F1 DONE"), heardSoFar(), "one done makes way for the next ask")
    }

    @Test
    fun `a run is tried again after a minute and then twice as long and at once when it is asked for`() = runTest {
        val jobs = jobs { FileStep.RETRY }
        jobs.send("F1")
        advanceTimeBy(4 * 60_000L)
        assertEquals(listOf(0, 1, 3).flatMap { listOf("send F1 at $it", "send F1 RETRY") }, heardSoFar())
        jobs.send("F1")
        assertEquals(listOf("send F1 at 4", "send F1 RETRY"), heardSoFar())
        advanceTimeBy(60_001)
        assertEquals(listOf("send F1 at 5", "send F1 RETRY"), heardSoFar(), "its waits begin again, and the one before has none left")
        advanceTimeBy(24 * 60 * 60_000L)
        val hours = heardSoFar().filter { " at " in it }.map { it.substringAfterLast(' ').toInt() }
        assertEquals(60, hours[hours.lastIndex] - hours[hours.lastIndex - 1], "never more than an hour apart")
    }

    @Test
    fun `a download on Wi-Fi only waits for Wi-Fi and stops as it goes and goes on as it is back`() = runTest {
        network.value = FileNetwork.METERED
        val jobs = jobs { awaitCancellation() }
        jobs.receive("F1", wifiOnly = true, follow = false)
        jobs.send("F2")
        assertEquals(listOf("send F2 at 0"), heardSoFar(), "an upload goes on any network")
        network.value = FileNetwork.WIFI
        assertEquals(listOf("receive F1 at 0"), heardSoFar())
        network.value = FileNetwork.METERED
        assertEquals(listOf("receive F1 stopped"), heardSoFar())
        network.value = FileNetwork.WIFI
        assertEquals(listOf("receive F1 at 0"), heardSoFar(), "with no wait: the run did not fail")
        network.value = FileNetwork.NONE
        assertEquals(setOf("receive F1 stopped", "send F2 stopped"), heardSoFar().toSet())
    }

    @Test
    fun `one waiting for Wi-Fi goes as soon as any network will do and one running then stays on mobile data`() = runTest {
        network.value = FileNetwork.METERED
        val jobs = jobs { awaitCancellation() }
        jobs.receive("F1", wifiOnly = true, follow = false)
        assertEquals(emptyList(), heardSoFar())
        jobs.receive("F1", wifiOnly = false, follow = false)
        assertEquals(listOf("receive F1 at 0"), heardSoFar())

        network.value = FileNetwork.WIFI
        jobs.receive("F2", wifiOnly = true, follow = false)
        assertEquals(listOf("receive F2 at 0"), heardSoFar())
        jobs.receive("F2", wifiOnly = false, follow = false)
        network.value = FileNetwork.METERED
        assertEquals(emptyList(), heardSoFar())
    }

    @Test
    fun `an ask to follow runs once more after the one running and so does Wi-Fi only after any network`() = runTest {
        network.value = FileNetwork.METERED
        var ends = CompletableDeferred<FileStep>()
        val jobs = jobs { ends.await() }
        jobs.receive("F1", wifiOnly = false, follow = false)
        runCurrent()
        repeat(2) { jobs.receive("F1", wifiOnly = false, follow = true) }
        assertEquals(listOf("receive F1 at 0"), heardSoFar())
        ends.complete(FileStep.FAILED)
        assertEquals(listOf("receive F1 FAILED", "receive F1 at 0", "receive F1 FAILED"), heardSoFar(), "after a run that failed too, and once")

        ends = CompletableDeferred()
        jobs.receive("F1", wifiOnly = false, follow = false)
        runCurrent()
        jobs.receive("F1", wifiOnly = true, follow = false)
        ends.complete(FileStep.DONE)
        assertEquals(listOf("receive F1 at 0", "receive F1 DONE"), heardSoFar(), "the file itself waits for Wi-Fi")
        network.value = FileNetwork.WIFI
        assertEquals(listOf("receive F1 at 0", "receive F1 DONE"), heardSoFar())
    }

    @Test
    fun `with KJB neither in front nor playing no run begins and one under way stops between two parts`() = runTest {
        val part = CompletableDeferred<Unit>()
        val jobs = jobs { between ->
            part.await()
            heard += "a part is here"
            between()
            FileStep.DONE
        }
        jobs.receive("F1", wifiOnly = false, follow = false)
        assertEquals(listOf("receive F1 at 0"), heardSoFar())
        open.value = false
        jobs.receive("F2", wifiOnly = false, follow = false)
        part.complete(Unit)
        assertEquals(listOf("a part is here"), heardSoFar(), "the part under way is finished")
        advanceTimeBy(60 * 60_000L)
        assertEquals(emptyList(), heardSoFar())
        open.value = true
        assertEquals(setOf("receive F1 DONE", "receive F2 at 60", "a part is here", "receive F2 DONE"), heardSoFar().toSet())
    }

    @Test
    fun `three files go at a time over both directions in the order they were asked for`() = runTest {
        val ends = mutableListOf<CompletableDeferred<FileStep>>()
        val jobs = jobs { CompletableDeferred<FileStep>().also(ends::add).await() }
        jobs.receive("F1", wifiOnly = false, follow = false)
        jobs.send("F2")
        jobs.receive("F3", wifiOnly = false, follow = false)
        jobs.receive("F4", wifiOnly = true, follow = false)
        jobs.send("F5")
        jobs.send("F6")
        assertEquals(listOf("receive F1 at 0", "send F2 at 0", "receive F3 at 0"), heardSoFar())
        jobs.receive("F4", wifiOnly = false, follow = false)
        ends[1].complete(FileStep.DONE)
        assertEquals(listOf("send F2 DONE", "receive F4 at 0"), heardSoFar(), "one asked for again keeps its place")
        network.value = FileNetwork.METERED
        assertEquals(emptyList(), heardSoFar(), "on the network of its last ask")
        ends[0].complete(FileStep.RETRY)
        assertEquals(listOf("receive F1 RETRY", "send F5 at 0"), heardSoFar(), "one waiting to be tried again holds up none")
        advanceTimeBy(60_001)
        assertEquals(emptyList(), heardSoFar())
        ends[2].complete(FileStep.DONE)
        ends[3].complete(FileStep.FAILED)
        assertEquals(listOf("receive F3 DONE", "receive F4 FAILED", "send F6 at 1", "receive F1 at 1"), heardSoFar(), "behind those asked for before it")
    }

    @Test
    fun `one in line whose Wi-Fi went does not begin and gives its turn to the next`() = runTest {
        val ends = mutableListOf<CompletableDeferred<FileStep>>()
        val jobs = jobs { CompletableDeferred<FileStep>().also(ends::add).await() }
        repeat(3) { jobs.send("F$it") }
        jobs.receive("F3", wifiOnly = true, follow = false)
        jobs.send("F4")
        assertEquals(List(3) { "send F$it at 0" }, heardSoFar())
        network.value = FileNetwork.METERED
        ends[0].complete(FileStep.DONE)
        assertEquals(listOf("send F0 DONE", "send F4 at 0"), heardSoFar())
        ends[1].complete(FileStep.DONE)
        assertEquals(listOf("send F1 DONE"), heardSoFar())
        network.value = FileNetwork.WIFI
        assertEquals(listOf("receive F3 at 0"), heardSoFar())
    }

    @Test
    fun `a run that throws is over and its file is asked for again as any other`() = runTest {
        val jobs = jobs { throw IOException("out of reach") }
        repeat(2) {
            jobs.receive("F1", wifiOnly = false, follow = false)
            assertEquals(listOf("receive F1 at 0", "receive F1 stopped"), heardSoFar())
        }
        assertEquals(List(2) { "song file: its run failed (IOException)" }, said)
    }
}
