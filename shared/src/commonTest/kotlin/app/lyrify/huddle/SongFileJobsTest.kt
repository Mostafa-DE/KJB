package app.lyrify.huddle

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** When the iPhone's uploads and downloads of song files run ([SongFileJobs]), by the test's clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class SongFileJobsTest {
    private val network = MutableStateFlow(FileNetwork.WIFI)
    private val open = MutableStateFlow(true)
    private val said = mutableListOf<String>()

    /** Each run, as it begins and as it ends, with the test's minute. */
    private val heard = mutableListOf<String>()

    private fun TestScope.jobs(run: suspend FileTurn.(between: suspend () -> Unit) -> FileStep) = SongFileJobs(backgroundScope, network, open, said::add) { fileId, sending, turn, between ->
        val name = if (sending) "send $fileId" else "receive $fileId"
        heard += "$name at ${currentTime / 60_000}"
        var end = "stopped"
        try {
            turn.run(between).also { end = it.name }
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
    fun `a run that answers its stop with try again goes on as Wi-Fi is back with no wait`() = runTest {
        val jobs = jobs {
            try {
                awaitCancellation()
            } catch (_: CancellationException) {
                FileStep.RETRY
            }
        }
        jobs.receive("F1", wifiOnly = true, follow = false)
        assertEquals(listOf("receive F1 at 0"), heardSoFar())
        network.value = FileNetwork.METERED
        assertEquals(listOf("receive F1 RETRY"), heardSoFar())
        network.value = FileNetwork.WIFI
        assertEquals(listOf("receive F1 at 0"), heardSoFar())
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
    fun `Wi-Fi only switched off and on again during a download stops it on mobile data`() = runTest {
        val jobs = jobs { awaitCancellation() }
        jobs.receive("F1", wifiOnly = true, follow = false)
        assertEquals(listOf("receive F1 at 0"), heardSoFar())
        jobs.receive("F1", wifiOnly = false, follow = false)
        jobs.receive("F1", wifiOnly = true, follow = false)
        network.value = FileNetwork.METERED
        assertEquals(listOf("receive F1 stopped"), heardSoFar())

        network.value = FileNetwork.WIFI
        assertEquals(listOf("receive F1 at 0"), heardSoFar())
        jobs.receive("F1", wifiOnly = false, follow = false)
        network.value = FileNetwork.METERED
        assertEquals(emptyList(), heardSoFar(), "off: it goes on")
        jobs.receive("F1", wifiOnly = true, follow = true)
        assertEquals(listOf("receive F1 stopped"), heardSoFar(), "on again with mobile data in use")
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
    fun `the run asked for after one under way still comes when that one is tried again or loses its network`() = runTest {
        network.value = FileNetwork.METERED
        val ends = mutableListOf<CompletableDeferred<FileStep>>()
        val jobs = jobs { CompletableDeferred<FileStep>().also(ends::add).await() }
        jobs.receive("F1", wifiOnly = false, follow = false)
        runCurrent()
        jobs.receive("F1", wifiOnly = true, follow = false)
        ends[0].complete(FileStep.RETRY)
        advanceTimeBy(60_001)
        assertEquals(listOf("receive F1 at 0", "receive F1 RETRY", "receive F1 at 1"), heardSoFar())
        network.value = FileNetwork.NONE
        runCurrent()
        network.value = FileNetwork.METERED
        assertEquals(listOf("receive F1 stopped", "receive F1 at 1"), heardSoFar(), "still on any network")
        ends[2].complete(FileStep.DONE)
        assertEquals(listOf("receive F1 DONE"), heardSoFar(), "the one asked for waits for Wi-Fi")
        network.value = FileNetwork.WIFI
        assertEquals(listOf("receive F1 at 1"), heardSoFar())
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
    fun `an upload a Camp needs takes one of the Camp's own places and none of the three`() = runTest {
        val ends = HashMap<String, CompletableDeferred<FileStep>>()
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, _, _ ->
            heard += fileId
            CompletableDeferred<FileStep>().also { ends[fileId] = it }.await()
        }
        for (file in 1..6) jobs.send("F$file")
        assertEquals(listOf("F1", "F2", "F3"), heardSoFar())
        jobs.send("F5", first = true)
        assertEquals(listOf("F5"), heardSoFar(), "one in line already")
        jobs.send("F7", first = true)
        assertEquals(listOf("F7"), heardSoFar(), "one new")
        ends.getValue("F5").complete(FileStep.DONE)
        ends.getValue("F7").complete(FileStep.DONE)
        assertEquals(emptyList(), heardSoFar(), "none of the three was theirs to give back")
        ends.getValue("F1").complete(FileStep.DONE)
        assertEquals(listOf("F4"), heardSoFar())
        ends.getValue("F2").complete(FileStep.DONE)
        assertEquals(listOf("F6"), heardSoFar())
    }

    @Test
    fun `an upload that had a place gives it back as a Camp comes to need it`() = runTest {
        val ends = HashMap<String, CompletableDeferred<FileStep>>()
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, _, _ ->
            heard += fileId
            CompletableDeferred<FileStep>().also { ends[fileId] = it }.await()
        }
        // As SongFiles asks for a Camp's new upload: as any other's first, then for the Camp.
        jobs.send("camp")
        assertEquals(listOf("camp"), heardSoFar())
        jobs.send("camp", first = true)
        for (file in 1..5) jobs.send("F$file")
        assertEquals(listOf("F1", "F2", "F3"), heardSoFar(), "three beside it")
        ends.getValue("camp").complete(FileStep.DONE)
        assertEquals(emptyList(), heardSoFar(), "given back once")
        ends.getValue("F1").complete(FileStep.DONE)
        assertEquals(listOf("F4"), heardSoFar())
    }

    @Test
    fun `three uploads for a Camp begun on an empty line leave the three places to a friend's songs`() = runTest {
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, _, _ ->
            heard += fileId
            awaitCancellation()
        }
        for (file in 1..3) {
            jobs.send("camp$file")
            runCurrent()
            jobs.send("camp$file", first = true)
        }
        assertEquals(listOf("camp1", "camp2", "camp3"), heardSoFar())
        for (file in 1..4) jobs.receive("F$file", wifiOnly = false, follow = false)
        assertEquals(listOf("F1", "F2", "F3"), heardSoFar())
    }

    @Test
    fun `ten uploads for a Camp go three at a time beside the three others`() = runTest {
        val ends = HashMap<String, CompletableDeferred<FileStep>>()
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, _, _ ->
            heard += fileId
            CompletableDeferred<FileStep>().also { ends[fileId] = it }.await()
        }
        // As SongFiles asks for them all again once KJB was killed.
        for (file in 1..10) {
            jobs.send("camp$file")
            jobs.send("camp$file", first = true)
        }
        for (file in 1..4) jobs.send("F$file")
        assertEquals(listOf("camp1", "camp2", "camp3", "F1", "F2", "F3"), heardSoFar(), "three and three")
        ends.getValue("camp1").complete(FileStep.DONE)
        assertEquals(listOf("camp4"), heardSoFar(), "the next of the Camp's")
        ends.getValue("F1").complete(FileStep.DONE)
        assertEquals(listOf("F4"), heardSoFar(), "the next of the others")
    }

    @Test
    fun `a Camp's next song goes up first as a place is free also when its queue changed or a song was asked for meanwhile`() = runTest {
        val ends = HashMap<String, CompletableDeferred<FileStep>>()
        var order = emptyList<String>()
        val jobs = SongFileJobs(backgroundScope, network, open, said::add, order = { order }) { fileId, _, _, _ ->
            heard += fileId
            CompletableDeferred<FileStep>().also { ends[fileId] = it }.await()
        }
        for (file in 1..6) jobs.send("camp$file", first = true)
        assertEquals(listOf("camp1", "camp2", "camp3"), heardSoFar(), "as they were asked for")
        order = listOf("camp6", "camp5")
        ends.getValue("camp1").complete(FileStep.DONE)
        assertEquals(listOf("camp6"), heardSoFar(), "the queue changed")
        jobs.send("now", first = true)
        order = listOf("now", "camp5")
        assertEquals(emptyList(), heardSoFar(), "asked for with the places taken")
        ends.getValue("camp2").complete(FileStep.DONE)
        assertEquals(listOf("now"), heardSoFar(), "before those that waited longer")
        ends.getValue("camp3").complete(FileStep.DONE)
        assertEquals(listOf("camp5"), heardSoFar(), "the next in the queue")
        ends.getValue("now").complete(FileStep.DONE)
        assertEquals(listOf("camp4"), heardSoFar(), "one the queue does not name comes last")
    }

    @Test
    fun `ten uploads each begun before the Camp needs it are never more than six at a time`() = runTest {
        val ends = LinkedHashMap<String, CompletableDeferred<FileStep>>()
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, _, _ ->
            heard += fileId
            CompletableDeferred<FileStep>().also { ends[fileId] = it }.await()
        }
        for (file in 1..10) {
            jobs.send("camp$file")
            runCurrent()
            jobs.send("camp$file", first = true)
            runCurrent()
        }
        assertEquals(6, heardSoFar().size, "three of the Camp's and the three places")
        val over = HashSet<String>()
        while (over.size < 10) {
            val next = ends.keys.first { it !in over }
            over += next
            ends.getValue(next).complete(FileStep.DONE)
            runCurrent()
            assertTrue(ends.size - over.size <= 6, "${ends.size - over.size} at a time")
        }
        assertEquals((1..10).map { "camp$it" }.toSet(), ends.keys.toSet(), "each went")
    }

    @Test
    fun `an upload that waits for its place again as a Camp comes to need it takes one of the Camp's own`() = runTest {
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, turn, _ ->
            heard += fileId
            if (fileId == "camp") {
                turn.leave()
                delay(1_000)
                turn.take()
                heard += "goes on"
            }
            awaitCancellation()
        }
        jobs.send("camp")
        for (file in 1..2) jobs.send("F$file")
        assertEquals(listOf("camp", "F1", "F2"), heardSoFar())
        jobs.send("camp", first = true)
        advanceTimeBy(1_001)
        assertEquals(listOf("goes on"), heardSoFar())
        for (file in 3..4) jobs.send("F$file")
        assertEquals(listOf("F3"), heardSoFar())
    }

    @Test
    fun `an upload a Camp needs keeps to the Camp's places as it is tried again and as KJB asks for all of them`() = runTest {
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, _, _ ->
            heard += fileId
            if (fileId == "camp") FileStep.RETRY else awaitCancellation()
        }
        jobs.send("camp", first = true)
        for (file in 1..4) jobs.send("F$file")
        assertEquals(listOf("camp", "F1", "F2", "F3"), heardSoFar())
        advanceTimeBy(60_001)
        assertEquals(listOf("camp"), heardSoFar())
        jobs.send("camp")
        assertEquals(listOf("camp"), heardSoFar())
    }

    @Test
    fun `songs whose upload never began hold up neither a song that is ready nor a send`() = runTest {
        // As SongFiles.receive asks for a part not uploaded yet: every 2 s, for 2 min.
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, turn, _ ->
            if (fileId.startsWith("Wren")) {
                repeat(60) {
                    turn.leave()
                    delay(2_000)
                    turn.take()
                }
                FileStep.RETRY
            } else {
                heard += "$fileId at ${currentTime / 1_000}"
                FileStep.DONE
            }
        }
        // Wren's phone was put away right after their six cards went; Auk's song is whole on the server.
        repeat(6) { jobs.receive("Wren$it", wifiOnly = true, follow = false) }
        jobs.receive("Auk0", wifiOnly = true, follow = false)
        jobs.send("Own0")
        assertEquals(listOf("Auk0 at 0", "Own0 at 0"), heardSoFar())
        // KJB comes back to the front while Wren's wait to be tried again, and all are asked for once more.
        advanceTimeBy(150_000)
        repeat(6) { jobs.receive("Wren$it", wifiOnly = true, follow = false) }
        jobs.receive("Auk1", wifiOnly = true, follow = false)
        assertEquals(listOf("Auk1 at 150"), heardSoFar())
    }

    @Test
    fun `runs that waited move bytes three at a time again and each gets its turn`() = runTest {
        var waiting = 0
        var together = 0
        var moving = 0
        var most = 0
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, turn, _ ->
            repeat(3) {
                turn.leave()
                together = maxOf(together, ++waiting)
                delay(2_000)
                waiting--
                turn.take()
                most = maxOf(most, ++moving)
                delay(10_000)
                moving--
            }
            heard += fileId
            FileStep.DONE
        }
        repeat(8) { jobs.receive("F$it", wifiOnly = false, follow = false) }
        advanceTimeBy(5 * 60_000L)
        assertEquals(8, together, "a wait holds no place")
        assertEquals(3, most, "at one instant")
        assertEquals(List(8) { "F$it" }, heardSoFar().sorted())
    }

    @Test
    fun `a run stopped in its wait gave its place back once`() = runTest {
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, turn, _ ->
            heard += fileId
            if (fileId == "waits") turn.leave()
            awaitCancellation()
        }
        jobs.send("F0")
        jobs.receive("waits", wifiOnly = true, follow = false)
        assertEquals(listOf("F0", "waits"), heardSoFar())
        network.value = FileNetwork.METERED
        runCurrent()
        for (next in 1..4) jobs.send("F$next")
        assertEquals(listOf("F1", "F2"), heardSoFar(), "three at a time with F0")
    }

    @Test
    fun `a run stopped in line for its place again gives none back`() = runTest {
        val end = CompletableDeferred<FileStep>()
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, turn, _ ->
            heard += fileId
            if (fileId == "waits") {
                turn.leave()
                delay(1_000)
                turn.take()
                heard += "goes on"
            }
            if (fileId == "F0") end.await() else awaitCancellation()
        }
        jobs.receive("waits", wifiOnly = true, follow = false)
        repeat(3) { jobs.send("F$it") }
        advanceTimeBy(2_000)
        assertEquals(listOf("waits", "F0", "F1", "F2"), heardSoFar())
        network.value = FileNetwork.METERED
        runCurrent()
        jobs.send("F3")
        jobs.send("F4")
        assertEquals(emptyList(), heardSoFar())
        end.complete(FileStep.DONE)
        assertEquals(listOf("F3"), heardSoFar())
    }

    @Test
    fun `a run whose wait ends with KJB neither in front nor playing goes on once it is`() = runTest {
        val jobs = jobs {
            leave()
            delay(1_000)
            take()
            FileStep.DONE
        }
        jobs.receive("F1", wifiOnly = false, follow = false)
        assertEquals(listOf("receive F1 at 0"), heardSoFar())
        open.value = false
        advanceTimeBy(60_000)
        assertEquals(emptyList(), heardSoFar())
        open.value = true
        assertEquals(listOf("receive F1 DONE"), heardSoFar())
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
        val jobs = jobs { error("a fault") }
        repeat(2) {
            jobs.receive("F1", wifiOnly = false, follow = false)
            assertEquals(listOf("receive F1 at 0", "receive F1 stopped"), heardSoFar())
        }
        assertEquals(List(2) { "song file: its run failed (IllegalStateException)" }, said)
    }

    @Test
    fun `a run the disk stopped is tried again after a minute`() = runTest {
        val jobs = jobs { throw IOException("no space left") }
        jobs.receive("F1", wifiOnly = false, follow = false)
        advanceTimeBy(60_001)
        assertEquals(List(2) { listOf("receive F1 at $it", "receive F1 stopped") }.flatten(), heardSoFar())
        assertEquals(List(2) { "song file: its run stopped (IOException)" }, said)
    }

    @Test
    fun `runs a full disk stops each time wait longer and longer and hold no place`() = runTest {
        val jobs = SongFileJobs(backgroundScope, network, open, said::add) { fileId, _, _, _ ->
            heard += "$fileId at ${currentTime / 60_000}"
            if (fileId.startsWith("full")) throw IOException("no space left")
            FileStep.DONE
        }
        repeat(4) { jobs.receive("full$it", wifiOnly = false, follow = false) }
        jobs.receive("F1", wifiOnly = false, follow = false)
        assertEquals(List(4) { "full$it at 0" } + "F1 at 0", heardSoFar())
        advanceTimeBy(200 * 60_000L)
        assertEquals(listOf(1, 3, 7, 15, 31, 63, 123, 183).map { "full0 at $it" }, heardSoFar().filter { it.startsWith("full0") })
    }
}
