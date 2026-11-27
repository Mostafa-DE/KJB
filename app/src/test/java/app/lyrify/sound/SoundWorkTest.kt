package app.lyrify.sound

import androidx.work.NetworkType
import app.lyrify.library.Song
import app.lyrify.library.song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * The sound analysis's runs (KJB 4.2, item 137): each song once, then new ones; it stops when the phone is unplugged
 * or its time is up and goes on from there next time; it times itself and keeps to MusiCNN on a slow phone; it fits
 * its basis once and keeps every song in 64 dimensions. Made-up songs; the analysis itself is a stand-in.
 */
class SoundWorkTest {
    private val songs: List<Song> = (0 until 12).map { song("Music/Harbour Glass/${"%02d".format(it)} Lantern.mp3", addedAt = 1_700_000_000_000 + it) }

    /** A clock that the stand-in analysis moves on by [msPerSong] per song. */
    private class Clock(var now: Long = 0)

    private inner class Run(
        val clock: Clock = Clock(),
        val msPerSong: Long = 2_000,
        val pluggedFor: Int = Int.MAX_VALUE,
        val budgetMs: Long = Long.MAX_VALUE,
        val failing: Set<String> = emptySet(),
        val outOfMemory: Set<String> = emptySet(),
        val short: Set<String> = emptySet(),
        val list: List<Song> = songs,
        /** The time of the song analysed [n]th (from 0). */
        val msAt: (n: Int) -> Long = { msPerSong },
    ) {
        val analysed = mutableListOf<Pair<String, SoundModel>>()
        val saved = mutableListOf<SoundData>()
        val logged = mutableListOf<String>()
        private var checks = 0

        val runner = SoundRunner(
            songs = list,
            analyse = { song, model ->
                val ms = msAt(analysed.size)
                analysed += song.path to model
                clock.now += ms
                when (song.path) {
                    in failing -> throw IOException("not readable")
                    in outOfMemory -> throw OutOfMemoryError("a song held whole")
                    in short -> null
                    else -> SongAnalysis(FloatArray(model.dim) { d -> (song.path.hashCode() % 97 + d % 7).toFloat() }, floatArrayOf(1f, 2f, 3f, 4f), 300, 100, ms - 400)
                }
            },
            save = { saved += it; true },
            pluggedIn = { checks++ < pluggedFor },
            clock = { clock.now },
            budgetMs = budgetMs,
            log = { logged += it },
        )
    }

    @Test
    fun `every song is analysed once, then only new ones and ones whose file changed`() = runBlocking {
        val first = Run()
        val done = first.runner.run(SoundData())
        assertEquals(SoundEnd.DONE, done.end)
        assertEquals(12, done.analysed)
        assertEquals(songs.map { it.path }.toSet(), first.analysed.map { it.first }.toSet())
        assertEquals(12, soundDone(done.data, songs))
        assertEquals(done.data, first.saved.last())

        val changed = songs[3].copy(modifiedAt = 1_800_000_000_000)
        val added = song("Music/Kit Calloway/Tide.flac")
        val later = Run(list = songs.take(3) + changed + songs.drop(4) + added)
        val again = later.runner.run(done.data)
        assertEquals(listOf(changed.path, added.path).sorted(), later.analysed.map { it.first }.sorted())
        assertEquals(13, soundDone(again.data, later.list))
    }

    @Test
    fun `unplugged, it stops after the song it is on, keeps what it did, and goes on from there next time`() = runBlocking {
        val first = Run(pluggedFor = 5)
        val stopped = first.runner.run(SoundData())
        assertEquals(SoundEnd.UNPLUGGED, stopped.end)
        assertEquals(5, first.analysed.size)
        assertEquals(5, soundDone(first.saved.last(), songs))

        val next = Run()
        val done = next.runner.run(first.saved.last())
        assertEquals(SoundEnd.DONE, done.end)
        assertEquals(7, next.analysed.size)
        assertTrue(next.analysed.none { (path, _) -> path in first.analysed.map { it.first } })
    }

    @Test
    fun `a run stops when its time is up, and saves`() = runBlocking {
        val run = Run(msPerSong = 4 * 60_000, budgetMs = 9 * 60_000)
        val stopped = run.runner.run(SoundData())
        assertEquals(SoundEnd.TIME, stopped.end)
        assertEquals(3, run.analysed.size)
        assertEquals(3, soundDone(run.saved.last(), songs))
    }

    @Test
    fun `a run the system stops keeps the songs it finished`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val saved = mutableListOf<SoundData>()
        var count = 0
        val runner = SoundRunner(
            songs = songs,
            analyse = { _, model ->
                if (++count == 4) {
                    gate.complete(Unit)
                    // Stopped by the system while the fourth song runs.
                    while (true) yield()
                }
                SongAnalysis(FloatArray(model.dim) { 1f }, FloatArray(4), 0, 0, 0)
            },
            save = { saved += it; true },
            pluggedIn = { true },
            clock = { 0 },
            budgetMs = Long.MAX_VALUE,
            log = {},
        )
        val job = async { runner.run(SoundData()) }
        withTimeout(TIMEOUT_MS) { gate.await() }
        job.cancel()
        assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
        assertEquals(3, soundDone(saved.last(), songs))
    }

    @Test
    fun `a song that cannot be read, or is too short, is kept as one without a sound and not tried again`() = runBlocking {
        val run = Run(failing = setOf(songs[1].path), short = setOf(songs[2].path))
        val done = run.runner.run(SoundData())
        assertEquals(12, soundDone(done.data, songs))
        assertNull(done.data.songs.getValue(songs[1].path).av)
        assertNull(done.data.songs.getValue(songs[2].path).av)
        assertNotNull(done.data.songs.getValue(songs[0].path).av)
        val again = Run()
        again.runner.run(done.data)
        assertEquals(emptyList<Pair<String, SoundModel>>(), again.analysed)
        // The log says why, never which song.
        assertTrue(run.logged.any { "IOException" in it })
        run.logged.forEach { line -> songs.forEach { assertFalse(line, it.path in line || it.title in line) } }
    }

    @Test
    fun `a song too big to hold is kept as one without a sound, and the run goes on`() = runBlocking {
        val run = Run(outOfMemory = setOf(songs[4].path))
        val done = run.runner.run(SoundData())
        assertEquals(SoundEnd.DONE, done.end)
        assertEquals(12, soundDone(done.data, songs))
        assertNull(done.data.songs.getValue(songs[4].path).av)
        assertTrue(run.logged.any { "OutOfMemoryError" in it })
    }

    @Test
    fun `five songs failing in a row stop the run, and a song that only gave no sound breaks the row`() = runBlocking {
        val order = songs.sortedWith(compareBy<Song>({ it.path.hashCode() }, { it.path })).map { it.path }
        val five = Run(failing = order.take(SoundRunner.FAIL_STREAK).toSet())
        assertEquals(SoundEnd.FAILING, five.runner.run(SoundData()).end)
        assertEquals(SoundRunner.FAIL_STREAK, five.analysed.size)

        // Two fail, one is too short, three fail: never five in a row.
        val broken = Run(failing = (order.take(2) + order.subList(3, 6)).toSet(), short = setOf(order[2]))
        assertEquals(SoundEnd.DONE, broken.runner.run(SoundData()).end)
        assertEquals(12, broken.analysed.size)
    }

    @Test
    fun `a phone that takes over 3 s a song with EffNet keeps to MusiCNN from then on`() = runBlocking {
        val slow = Run(msPerSong = 4_000)
        val done = slow.runner.run(SoundData())
        assertEquals(SoundModel.MUSICNN, done.data.model)
        assertTrue(done.data.speedChecked)
        // The first 8 ran with EffNet; then every song again with MusiCNN.
        assertEquals(List(SoundRunner.SPEED_SONGS) { SoundModel.EFFNET } + List(12) { SoundModel.MUSICNN }, slow.analysed.map { it.second })
        assertEquals(12, soundDone(done.data, songs))
        assertTrue(slow.logged.any { "MusiCNN" in it })
        // Settled: a later run does not time it again.
        val later = Run(msPerSong = 9_000, list = songs + song("Music/Kit Calloway/Tide.flac"))
        assertEquals(SoundModel.MUSICNN, later.runner.run(done.data).data.model)
        assertEquals(listOf(SoundModel.MUSICNN), later.analysed.map { it.second })
    }

    @Test
    fun `a phone at 3 s a song or less keeps EffNet`() = runBlocking {
        val fast = Run(msPerSong = 2_500)
        val done = fast.runner.run(SoundData())
        assertEquals(SoundModel.EFFNET, done.data.model)
        assertTrue(done.data.speedChecked)
        assertTrue(fast.analysed.all { it.second == SoundModel.EFFNET })
        assertEquals(12, fast.analysed.size)
    }

    @Test
    fun `the speed is the middle of the first 8 songs, so half at 2,5 s and half at 3,5 s is 3 s and EffNet stays`() = runBlocking {
        val split = Run(msAt = { n -> if (n % 2 == 0) 2_500 else 3_500 })
        val done = split.runner.run(SoundData())
        assertTrue(done.data.speedChecked)
        assertEquals(SoundModel.EFFNET, done.data.model)
    }

    @Test
    fun `the basis is fitted once enough songs are in, and every song is kept in 64 dimensions after`() = runBlocking {
        val many = (0 until SoundRunner.FIT_SONGS + 5).map { song("Music/Many/$it.mp3") }
        val run = Run(list = many)
        val done = run.runner.run(SoundData())
        val basis = checkNotNull(done.data.basis)
        assertEquals(Pca.DIMS, basis.components.size)
        assertTrue(done.data.songs.values.all { it.raw == null && it.code?.size == Pca.DIMS })
        assertEquals(many.size, soundPoints(done.data).size)
        // A smaller library is fitted once it is all in; a tiny one keeps its songs whole until it grows.
        val small = Run(list = (0 until 40).map { song("Music/Small/$it.mp3") }).runner.run(SoundData())
        assertNotNull(small.data.basis)
        assertTrue(small.data.songs.values.all { it.code != null })
        val tiny = Run(list = songs.take(5)).runner.run(SoundData())
        assertNull(tiny.data.basis)
        assertTrue(tiny.data.songs.values.all { it.raw != null })
    }

    @Test
    fun `before the basis, the songs keep their whole embedding`() = runBlocking {
        val run = Run(pluggedFor = 3)
        val stopped = run.runner.run(SoundData())
        assertNull(stopped.data.basis)
        assertEquals(3, stopped.data.songs.values.count { it.raw?.size == SoundModel.EFFNET.dim })
    }

    @Test
    fun `it says how long a song takes, without naming any`() = runBlocking {
        val run = Run()
        run.runner.run(SoundData())
        assertTrue(run.logged.joinToString("\n"), run.logged.any { "2.0 s a song" in it })
        run.logged.forEach { line -> songs.forEach { assertFalse(line, it.path in line || it.title in line) } }
    }

    @Test
    fun `the models download on Wi-Fi only, with storage not low`() {
        val constraints = SoundAnalysis.modelsRequest().workSpec.constraints
        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
        assertTrue(constraints.requiresStorageNotLow())
    }

    @Test
    fun `the analysis runs only while the phone is idle, with the battery and storage not low`() {
        val constraints = SoundAnalysis.runRequest().workSpec.constraints
        assertTrue(constraints.requiresDeviceIdle())
        assertTrue(constraints.requiresBatteryNotLow())
        assertTrue(constraints.requiresStorageNotLow())
        assertEquals(NetworkType.NOT_REQUIRED, constraints.requiredNetworkType)
    }

    private companion object {
        const val TIMEOUT_MS: Long = 30_000
    }
}
