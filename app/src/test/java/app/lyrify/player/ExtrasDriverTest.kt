package app.lyrify.player

import androidx.datastore.core.DataStore
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.settings.RememberPlace
import app.lyrify.settings.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * The shared extras ([PlayerExtras], stored on change) and their driver on a fake player: each song at its speed, the
 * part looping, and Remember my place. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ExtrasDriverTest {
    private val long = Playing(1, SongRef("/storage/emulated/0/Music/Talks/Night Ferry Talk.mp3", 101), 1_800_000)
    private val short = Playing(2, SongRef("/storage/emulated/0/Music/Harbour Glass/02 Paper Lantern.flac", 102), 200_000)
    private val other = Playing(3, SongRef("/storage/emulated/0/Music/Rips/Loose Thread.mp3", 103), 240_000)
    private val songs = listOf(long, short, other).associateBy { it.uid }

    private class MemoryStorage(var stored: SongState = SongState()) : SongStateStorage {
        var saves = 0
        var reads = true

        /** False: every write fails, as on a full disk. */
        var writes = true
        val landed = mutableListOf<SongState>()

        /** A write under way waits for it, as one in its retry wait does. */
        var hold: CompletableDeferred<Unit>? = null

        /** What happens as the file is read, before the reader goes on. */
        var asRead: () -> Unit = {}

        override suspend fun load(): SongState = if (reads) stored.also { asRead() } else throw IOException("not now")

        override suspend fun save(state: SongState): Boolean {
            hold?.await()
            if (!writes) return false
            landed += state
            stored = state
            saves++
            return true
        }
    }

    private class Run(val port: FakeExtrasPort, val storage: MemoryStorage, val extras: PlayerExtras, val driver: ExtrasDriver, val said: MutableList<ExtrasSaid>)

    private fun TestScope.driving(stored: SongState = SongState(), mode: RememberPlace = RememberPlace.LONG_SONGS): Run {
        val port = FakeExtrasPort()
        val storage = MemoryStorage(stored)
        val extras = PlayerExtras(storage, backgroundScope)
        val driver = ExtrasDriver(port, extras, songs::get) { mode }
        val said = mutableListOf<ExtrasSaid>()
        backgroundScope.launch { driver.run() }
        backgroundScope.launch { extras.said.collect { said += it } }
        runCurrent()
        return Run(port, storage, extras, driver, said)
    }

    /** The player moves to [song] at [atMs], as the engine says it. */
    private fun Run.start(song: Playing, atMs: Long = 0, lap: Boolean = false, natural: Boolean = false) {
        port.index = song.uid.toInt() - 1
        port.positionMs = atMs
        port.durationMs = song.durationMs
        driver.songStarted(song.uid, lap, natural)
    }

    // The shared extras

    @Test
    fun `a restore's song state waits for a write already under way, so the older state never lands after it`() = runTest {
        val storage = MemoryStorage()
        val extras = PlayerExtras(storage, backgroundScope)
        runCurrent()
        val held = CompletableDeferred<Unit>()
        storage.hold = held
        extras.edit { it.copy(places = mapOf(long.song.path to 60_000L)) to Unit }
        runCurrent()
        val before = extras.state.value
        storage.hold = null
        extras.edit { it.copy(places = mapOf(long.song.path to 90_000L)) to Unit }
        val written = async { extras.writeNow() }
        runCurrent()
        held.complete(Unit)
        runCurrent()

        assertTrue(written.await())
        assertEquals(listOf(before, extras.state.value), storage.landed.take(2))
    }

    @Test
    fun `song state changed while its write waits for the lock is written as it is by then`() = runTest {
        val storage = MemoryStorage()
        val extras = PlayerExtras(storage, backgroundScope)
        runCurrent()
        val start = extras.state.value
        val held = CompletableDeferred<Unit>()
        storage.hold = held
        val written = async { extras.writeNow() }
        runCurrent()
        extras.edit { it.copy(places = mapOf(long.song.path to 60_000L)) to Unit }
        runCurrent()
        extras.edit { it.copy(places = mapOf(long.song.path to 90_000L)) to Unit }
        storage.hold = null
        held.complete(Unit)
        runCurrent()

        assertTrue(written.await())
        // The first change's write takes the state as it is by then; the second change's writes it again.
        assertEquals(listOf(start, extras.state.value, extras.state.value), storage.landed)
    }

    @Test
    fun `a restore's song state that could not be written is taken back, so a later write never stores it unreported`() = runTest {
        val storage = MemoryStorage().apply { writes = false }
        val extras = PlayerExtras(storage, backgroundScope)
        runCurrent()

        assertFalse(extras.changeNow(3, StandardTestDispatcher(testScheduler)) { it.copy(places = mapOf(long.song.path to 60_000L)) })
        assertEquals(SongState(), extras.state.value)
        storage.writes = true
        extras.edit { it.copy(places = it.places + (short.song.path to 30_000L)) to Unit }
        runCurrent()
        assertEquals(mapOf(short.song.path to 30_000L), storage.stored.places)
    }

    @Test
    fun `a restore's song state is written at once, and says when every write fails, so its note stays`() = runTest {
        val storage = MemoryStorage().apply { writes = false }
        val extras = PlayerExtras(storage, backgroundScope)
        runCurrent()
        extras.edit { it.copy(places = mapOf(long.song.path to 60_000L)) to Unit }

        assertFalse(extras.writeNow())
        assertEquals(SongState(), storage.stored)
        storage.writes = true
        assertTrue(extras.writeNow())
        assertEquals(extras.state.value, storage.stored)
    }

    @Test
    fun `the extras are read once, then every change is stored, and a change asked for early waits for the read`() = runTest {
        val storage = MemoryStorage(SongState(usual = Speed(1.5f)))
        val extras = PlayerExtras(storage, backgroundScope)
        extras.change { it.withSpeed(null) { speed -> speed.copy(semitones = 2, keepPitch = false) } }
        assertNull(extras.edit { it to 1 })
        runCurrent()
        assertTrue(extras.ready.value)
        assertTrue(extras.readable)
        assertEquals(Speed(1.5f, keepPitch = false, semitones = 2), extras.state.value.usual)
        assertEquals(extras.state.value, storage.stored)
        val mark = extras.edit { it.withBookmark(short.song, 61_000, "Bridge") }
        runCurrent()
        assertEquals(Bookmark(1, 61_000, "Bridge"), mark)
        assertEquals(listOf(mark), storage.stored.bookmarksOf(short.path))
    }

    /** `song-state.json` whose reads fail while [fails], as a busy or failing disk's do: nothing may be written after such a read. */
    private class FailingRead(var stored: SongState = SongState()) : DataStore<SongState> {
        var fails = true
        var writes = 0
        override val data: Flow<SongState> = flow {
            if (fails) throw IOException("read failed")
            emit(stored)
        }

        override suspend fun updateData(transform: suspend (t: SongState) -> SongState): SongState {
            writes++
            return transform(stored).also { stored = it }
        }
    }

    @Test
    fun `song state that fails to read is never written over, nor read for a backup, and the player still gets its extras`() = runTest {
        val disk = FailingRead()
        val logs = mutableListOf<String>()
        val extras = PlayerExtras(SongStateFiles(disk, StandardTestDispatcher(testScheduler)) { logs += it }, backgroundScope) { logs += it }
        runCurrent()
        extras.change { it.withSpeed(null) { speed -> speed.copy(speed = 1.5f) } }
        val mark = extras.edit { it.withBookmark(short.song, 61_000, "Bridge") }
        runCurrent()

        assertTrue(extras.ready.value)
        assertEquals(1.5f, extras.state.value.usual.speed, 0f)
        assertEquals(Bookmark(1, 61_000, "Bridge"), mark)
        assertEquals(0, disk.writes)
        assertFalse(extras.readable)
        assertEquals(listOf("song state not read: IOException"), logs)
    }

    @Test
    fun `song state that can be read only after the start is read by itself then, with what was set meanwhile over it`() = runTest {
        val mark = Bookmark(1, 61_000, "Bridge", 5)
        val kept = SongState(
            usual = Speed(1.25f), speeds = mapOf(short.path to Speed(0.75f), long.path to Speed(1.1f)), places = mapOf(long.path to 60_000L, other.path to 10_000L),
            bookmarks = mapOf(short.path to listOf(mark)), part = AbPart(long.path, 0, 9_000), nextBookmarkId = 2, ids = mapOf(short.path to 102L),
        )
        val disk = FailingRead(kept)
        val extras = PlayerExtras(SongStateFiles(disk, StandardTestDispatcher(testScheduler)) {}, backgroundScope)
        runCurrent()
        extras.change { it.withPlace(other.song, 30_000).copy(speeds = mapOf(long.path to Speed(1.5f))) }
        extras.edit { it.withBookmark(short.song, 90_000, "Outro", 6) }

        disk.fails = false
        advanceTimeBy(2_000)

        val state = extras.state.value
        assertEquals(mapOf(long.path to 60_000L, other.path to 30_000L), state.places)
        assertEquals(mapOf(short.path to Speed(0.75f), long.path to Speed(1.5f)), state.speeds)
        assertEquals(listOf(mark, Bookmark(2, 90_000, "Outro", 6)), state.bookmarksOf(short.path))
        assertEquals(kept.usual to kept.part, state.usual to state.part)
        assertEquals(103L, state.ids[other.path])
        assertTrue(extras.readable)
        assertEquals(state, disk.stored)

        extras.change { it.withPlace(long.song, 90_000) }
        runCurrent()
        assertEquals(90_000L, disk.stored.places[long.path])
    }

    @Test
    fun `song state read only later is back as it was kept when nothing was set meanwhile, and a speed set meanwhile stays`() = runTest {
        val kept = SongState(usual = Speed(1.25f), places = mapOf(long.path to 60_000L), part = AbPart(long.path, 0, 9_000))
        listOf<Pair<SongState, (SongState) -> SongState>>(
            kept to { it },
            kept.copy(usual = Speed(1.5f), part = AbPart(short.path, 1_000, 5_000)) to { it.copy(usual = Speed(1.5f), part = AbPart(short.path, 1_000, 5_000)) },
        ).forEach { (expected, change) ->
            val disk = FailingRead(kept)
            val extras = PlayerExtras(SongStateFiles(disk, StandardTestDispatcher(testScheduler)) {}, backgroundScope)
            advanceTimeBy(100_000)
            extras.change(change)
            disk.fails = false
            advanceTimeBy(31_000)
            assertEquals(expected, extras.state.value)
            assertEquals(expected, disk.stored)
        }
    }

    @Test
    fun `a part read only after a song played is let go, so nothing jumps nor loops by itself, and with its own or none loaded it is back`() = runTest {
        val part = AbPart(long.path, 60_000, 90_000)
        listOf(long to true, short to true, null to false, long to false, short to false).forEach { (loaded, plays) ->
            val disk = FailingRead(SongState(places = mapOf(other.path to 10_000L), part = part))
            val port = FakeExtrasPort()
            val extras = PlayerExtras(SongStateFiles(disk, StandardTestDispatcher(testScheduler)) {}, backgroundScope)
            val run = Run(port, MemoryStorage(), extras, ExtrasDriver(port, extras, songs::get) { RememberPlace.LONG_SONGS }, mutableListOf())
            backgroundScope.launch { run.driver.run() }
            runCurrent()
            // As the service tells of a queue it put in paused.
            loaded?.let { run.start(it, atMs = if (plays) 0 else 70_000) }
            run.driver.playingChanged(plays)
            disk.fails = false
            advanceTimeBy(31_000)

            assertTrue(extras.readable)
            val back = part.takeIf { !plays && loaded != short }
            assertEquals("${loaded?.path}, plays: $plays", emptyList<Pair<Int, Long>>(), port.seeks)
            assertEquals("${loaded?.path}, plays: $plays", back, extras.state.value.part)
            assertEquals("${loaded?.path}, plays: $plays", back, disk.stored.part)
        }
    }

    @Test
    fun `a place a full disk refused is written once the song is paused there again, read at the start or only later`() = runTest {
        val after = listOf(true, false).map { reads ->
            val storage = MemoryStorage(SongState(places = mapOf(other.path to 10_000L))).apply {
                this.reads = reads
                writes = false
            }
            val port = FakeExtrasPort()
            val extras = PlayerExtras(storage, backgroundScope)
            val run = Run(port, storage, extras, ExtrasDriver(port, extras, songs::get) { RememberPlace.LONG_SONGS }, mutableListOf())
            runCurrent()
            run.start(long)
            run.driver.playingChanged(true)
            port.positionMs = 300_000
            run.driver.playingChanged(false)
            storage.reads = true
            advanceTimeBy(31_000)
            assertEquals(mapOf(other.path to 10_000L, long.path to 300_000L), extras.state.value.places)

            storage.writes = true
            advanceTimeBy(3_600_000)
            assertEquals("tried with nothing said, read at the start: $reads", 0, storage.saves)
            run.driver.playingChanged(false)
            runCurrent()
            run.driver.playingChanged(false)
            runCurrent()
            Triple(reads, storage.stored == extras.state.value, storage.saves)
        }
        assertEquals("read at the start, in the file, writes", listOf(Triple(true, true, 1), Triple(false, true, 1)), after)
    }

    @Test
    fun `a song's own speed set before song state is read only later goes with the song when its file moves`() = runTest {
        val disk = FailingRead(SongState(places = mapOf(long.path to 60_000L), ids = mapOf(long.path to 101L)))
        val extras = PlayerExtras(SongStateFiles(disk, StandardTestDispatcher(testScheduler)) {}, backgroundScope)
        runCurrent()
        extras.change { it.copy(usual = Speed(1.5f)).thisSongOnly(other.song, on = true, usualBefore = Speed()) }
        disk.fails = false
        advanceTimeBy(2_000)

        val moved = other.song.copy(path = "/storage/emulated/0/Music/Harbour Glass/Loose Thread.mp3")
        extras.change { state -> state.refresh { song -> if (song.mediaStoreId == moved.mediaStoreId) moved else song.takeIf { it.path == long.path } } }
        runCurrent()
        assertEquals(mapOf(moved.path to Speed(1.5f)), extras.state.value.speeds)
        assertEquals(extras.state.value, disk.stored)
    }

    // Remember my place, read only after the song started

    /** A driver on song state that cannot be read yet, with [stored] in its file. */
    private fun TestScope.drivingUnread(stored: SongState, campSpeed: MutableStateFlow<Speed?> = MutableStateFlow(null), songOf: (Long) -> Playing? = songs::get): Pair<Run, FailingRead> {
        val disk = FailingRead(stored)
        val port = FakeExtrasPort()
        val extras = PlayerExtras(SongStateFiles(disk, StandardTestDispatcher(testScheduler)) {}, backgroundScope)
        val driver = ExtrasDriver(port, extras, songOf, campSpeed = campSpeed) { RememberPlace.ALL_SONGS }
        val said = mutableListOf<ExtrasSaid>()
        backgroundScope.launch { driver.run() }
        backgroundScope.launch { extras.said.collect { said += it } }
        runCurrent()
        assertFalse(extras.readable)
        return Run(port, MemoryStorage(), extras, driver, said) to disk
    }

    /** The file can be read again, and is. */
    private fun TestScope.read(run: Run, disk: FailingRead) {
        disk.fails = false
        advanceTimeBy(31_000)
        runCurrent()
        assertTrue(run.extras.readable)
    }

    private fun Run.pausedAt(ms: Long) {
        port.positionMs = ms
        driver.playingChanged(false)
    }

    private val halfWay = SongState(places = mapOf(long.path to 1_390_000L))

    @Test
    fun `a song started before its place could be read goes on from the kept place once it can`() = runTest {
        val (run, disk) = drivingUnread(halfWay)
        run.start(long)
        run.driver.playingChanged(true)
        run.port.positionMs = 20_000
        read(run, disk)
        assertEquals(listOf(0 to 1_390_000L), run.port.seeks)
        assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Resumed(long.path, 1_390_000)), run.said)
        // From there on its place is kept as ever.
        run.pausedAt(1_400_000)
        runCurrent()
        assertEquals(1_400_000L, disk.stored.places[long.path])
    }

    @Test
    fun `a song whose length is known only after it started goes on from the kept place too, and keeps its place from there`() = runTest {
        var length = 0L
        val (run, disk) = drivingUnread(halfWay) { uid -> songs[uid]?.copy(durationMs = length) }
        run.start(long)
        run.pausedAt(20_000)
        length = long.durationMs
        read(run, disk)
        assertEquals(listOf(0 to 1_390_000L), run.port.seeks)
        run.pausedAt(1_400_000)
        runCurrent()
        assertEquals(1_400_000L, disk.stored.places[long.path])
    }

    @Test
    fun `a place read as the player moves on to the next song is not taken there`() = runTest {
        val (run, disk) = drivingUnread(halfWay)
        run.start(long)
        // The player is in the next song, and has not said so yet.
        run.port.index = 1
        read(run, disk)
        assertEquals(emptyList<Pair<Int, Long>>(), run.port.seeks)
    }

    @Test
    fun `a song paused before its place is read waits at the kept place once it is, never written over by the pause`() = runTest {
        val (run, disk) = drivingUnread(halfWay)
        run.start(long)
        run.pausedAt(20_000)
        read(run, disk)
        assertEquals(listOf(0 to 1_390_000L), run.port.seeks)
        assertEquals(1_390_000L, disk.stored.places[long.path])
    }

    @Test
    fun `a song left before its place is read keeps the kept one, and resumes there at its next start`() = runTest {
        val (run, disk) = drivingUnread(halfWay)
        run.start(long)
        run.driver.playingChanged(true)
        run.port.positionMs = 20_000
        advanceTimeBy(1_100)
        run.start(short)
        read(run, disk)
        assertEquals(emptyList<Pair<Int, Long>>(), run.port.seeks)
        assertEquals(1_390_000L, disk.stored.places[long.path])
        run.start(long)
        assertEquals(listOf(0 to 1_390_000L), run.port.seeks)
        run.pausedAt(1_400_000)
        runCurrent()
        assertEquals(1_400_000L, disk.stored.places[long.path])
    }

    @Test
    fun `a song started while its place is still being read goes there too, and a pause meanwhile keeps nothing`() = runTest {
        val storage = object : SongStateStorage {
            val read = CompletableDeferred<SongState>()
            var stored: SongState? = null

            override suspend fun load(): SongState = read.await()

            override suspend fun save(state: SongState): Boolean = true.also { stored = state }
        }
        val port = FakeExtrasPort()
        val extras = PlayerExtras(storage, backgroundScope)
        val run = Run(port, MemoryStorage(), extras, ExtrasDriver(port, extras, songs::get) { RememberPlace.LONG_SONGS }, mutableListOf())
        backgroundScope.launch { run.driver.run() }
        runCurrent()
        run.start(long)
        run.pausedAt(20_000)
        runCurrent()
        storage.read.complete(halfWay)
        runCurrent()
        assertEquals(listOf(0 to 1_390_000L), port.seeks)
        assertEquals(halfWay.places, extras.state.value.places)
        assertEquals(halfWay.places, (storage.stored ?: halfWay).places)
    }

    @Test
    fun `a place the person went to before the kept one is read stays - a seek, a bookmark, a part`() = runTest {
        listOf<Run.() -> Unit>(
            {
                start(long)
                port.positionMs = 300_000
                driver.seeked(300_000)
            },
            {
                extras.jumpingTo = long.path
                start(long, atMs = 300_000)
            },
            {
                start(long)
                port.positionMs = 300_000
                extras.change { it.copy(part = AbPart(long.path, 295_000, 305_000)) }
            },
        ).forEachIndexed { at, goes ->
            val (run, disk) = drivingUnread(halfWay)
            run.goes()
            read(run, disk)
            assertEquals("$at", emptyList<Pair<Int, Long>>(), run.port.seeks)
            run.pausedAt(301_000)
            runCurrent()
            assertEquals("$at", 301_000L, disk.stored.places[long.path])
        }
    }

    @Test
    fun `a seek kept before the read wins over the kept place, also when the song starts again before it`() = runTest {
        val (run, disk) = drivingUnread(halfWay)
        run.start(long)
        run.port.positionMs = 300_000
        run.driver.seeked(300_000)
        run.pausedAt(301_000)
        run.start(short)
        run.start(long)
        assertEquals(listOf(0 to 301_000L), run.port.seeks)
        read(run, disk)
        assertEquals(1, run.port.seeks.size)
        assertEquals(301_000L, disk.stored.places[long.path])
    }

    @Test
    fun `the place a song resumed at before the read is no choice of the person's, so the kept one still takes it from there`() = runTest {
        // Tapped again, and come in there by itself, as Crossfade loads it.
        for (natural in listOf(false, true)) {
            val (run, disk) = drivingUnread(halfWay)
            // The player tells the driver's own seeks as any other.
            run.port.onSeek = run.driver::seeked
            run.start(long)
            run.pausedAt(20_000)
            run.start(short)
            run.start(long, atMs = if (natural) 20_000 else 0, natural = natural)
            read(run, disk)
            assertEquals("natural $natural", 0 to 1_390_000L, run.port.seeks.lastOrNull())
        }
    }

    @Test
    fun `a song the queue brought back at its own place goes on there, and that place is kept`() = runTest {
        val (run, disk) = drivingUnread(halfWay)
        run.start(long, atMs = 1_395_000)
        run.pausedAt(1_500_000)
        run.start(short)
        read(run, disk)
        assertEquals(emptyList<Pair<Int, Long>>(), run.port.seeks)
        assertEquals(1_500_000L, disk.stored.places[long.path])
    }

    @Test
    fun `a song with no kept place plays on when the places are read, and keeps the one it has since`() = runTest {
        val (run, disk) = drivingUnread(halfWay)
        run.start(other)
        run.pausedAt(20_000)
        run.pausedAt(40_000)
        run.driver.playingChanged(true)
        run.port.positionMs = 60_000
        read(run, disk)
        assertEquals(emptyList<Pair<Int, Long>>(), run.port.seeks)
        assertEquals(40_000L, disk.stored.places[other.path])
        run.pausedAt(90_000)
        runCurrent()
        assertEquals(mapOf(long.path to 1_390_000L, other.path to 90_000L), disk.stored.places)
    }

    @Test
    fun `a lap or a park before the places are read goes to no kept place, and leaves it kept`() = runTest {
        listOf<Run.() -> Unit>({
            start(long)
            start(long, lap = true, natural = true)
        }, {
            extras.parked = long.uid
            start(long)
        }).forEachIndexed { at, starts ->
            val (run, disk) = drivingUnread(halfWay)
            run.starts()
            run.pausedAt(20_000)
            read(run, disk)
            run.pausedAt(30_000)
            runCurrent()
            assertEquals("$at", emptyList<Pair<Int, Long>>(), run.port.seeks)
            assertEquals("$at", 1_390_000L, disk.stored.places[long.path])
        }
    }

    @Test
    fun `a song heard to its end before its place is read has no kept place any more, started again before that or after`() = runTest {
        listOf<Run.() -> Unit>(
            { start(short, natural = true) },
            // The queue's end: paused there, then KJB waits at the first song.
            {
                pausedAt(long.durationMs)
                start(short)
            },
            { pausedAt(long.durationMs - 5_000) },
            // A lap of Repeat one leaves it kept, the end after it does not.
            {
                start(long, lap = true, natural = true)
                start(short, natural = true)
            },
        ).forEachIndexed { at, ends ->
            for (again in listOf(false, true)) {
                val (run, disk) = drivingUnread(halfWay)
                run.start(long)
                run.driver.playingChanged(true)
                run.ends()
                if (again) {
                    run.start(long)
                    run.pausedAt(20_000)
                    run.driver.playingChanged(true)
                    run.port.positionMs = 60_000
                }
                read(run, disk)
                assertEquals("$at, again $again", if (again) 20_000L else null, disk.stored.places[long.path])
                if (!again) run.start(long)
                assertEquals("$at, again $again", emptyList<Pair<Int, Long>>(), run.port.seeks)
            }
        }
    }

    @Test
    fun `a song heard to its end while its place is still being read has none once it is`() = runTest {
        val storage = object : SongStateStorage {
            val read = CompletableDeferred<SongState>()
            var stored: SongState? = null

            override suspend fun load(): SongState = read.await()

            override suspend fun save(state: SongState): Boolean = true.also { stored = state }
        }
        val port = FakeExtrasPort()
        val extras = PlayerExtras(storage, backgroundScope)
        val run = Run(port, MemoryStorage(), extras, ExtrasDriver(port, extras, songs::get) { RememberPlace.LONG_SONGS }, mutableListOf())
        backgroundScope.launch { run.driver.run() }
        runCurrent()
        run.start(long)
        run.start(short, natural = true)
        storage.read.complete(halfWay)
        runCurrent()
        assertEquals(emptyMap<String, Long>(), extras.state.value.places)
        assertEquals(emptyMap<String, Long>(), storage.stored?.places)
    }

    @Test
    fun `a song a Camp took over before its place is read is not moved, and its kept place stays`() = runTest {
        val camp = MutableStateFlow<Speed?>(null)
        val (run, disk) = drivingUnread(halfWay, camp)
        run.start(long)
        run.pausedAt(20_000)
        camp.value = Speed(1f)
        run.port.positionMs = 300_000
        run.driver.seeked(300_000)
        read(run, disk)
        run.pausedAt(310_000)
        runCurrent()
        assertEquals(emptyList<Pair<Int, Long>>(), run.port.seeks)
        assertEquals(1_390_000L, disk.stored.places[long.path])
    }

    /** [long]'s file moved, its place is kept under the old path, and the library finds it before that can be read; the song started as [first]. */
    private fun TestScope.movedUnread(first: Playing) {
        val moved = long.copy(song = movedFile.ref)
        var now = first
        val (run, disk) = drivingUnread(halfWay.copy(ids = mapOf(long.path to 101L))) { now }
        val library = MutableStateFlow<LibraryState>(LibraryState.Loading)
        val found = LibraryState.Ready(Library.of(listOf(movedFile), Settings()))
        backgroundScope.launch { run.extras.followLibrary(library) }
        if (first == moved) library.value = found
        runCurrent()
        run.start(first)
        run.pausedAt(20_000)
        library.value = found
        now = moved
        read(run, disk)
        assertEquals(listOf(0 to 1_390_000L), run.port.seeks)
        assertEquals(mapOf(moved.path to 1_390_000L), disk.stored.places)
        run.pausedAt(1_400_000)
        runCurrent()
        assertEquals(mapOf(moved.path to 1_400_000L), disk.stored.places)
    }

    private val movedFile = song("Music/Archive/Night Ferry Talk.mp3", id = 101)

    @Test
    fun `a moved song started at its new path before its place could be read goes on from the kept place`() = runTest { movedUnread(long.copy(song = movedFile.ref)) }

    @Test
    fun `a song started at its old path before the library found it moved goes on from the kept place too`() = runTest { movedUnread(long) }

    @Test
    fun `a song heard to its end by its old path or its new one has no place kept under the old one any more`() = runTest {
        val moved = long.copy(song = movedFile.ref)
        for (first in listOf(long, moved)) {
            var now = first
            val (run, disk) = drivingUnread(halfWay.copy(ids = mapOf(long.path to 101L))) { uid -> if (uid == long.uid) now else songs[uid] }
            val library = MutableStateFlow<LibraryState>(LibraryState.Loading)
            backgroundScope.launch { run.extras.followLibrary(library) }
            run.start(first)
            run.start(short, natural = true)
            library.value = LibraryState.Ready(Library.of(listOf(movedFile), Settings()))
            now = moved
            read(run, disk)
            assertEquals(first.path, emptyMap<String, Long>(), disk.stored.places)
            run.start(moved)
            assertEquals(first.path, emptyList<Pair<Int, Long>>(), run.port.seeks)
        }
    }

    /**
     * [kept] under [long]'s old path is read late, the library after it; the service hears of the library first, and its queue
     * starts the song by the new path at [atMs].
     */
    private fun TestScope.startedAsTheLibraryIsRead(kept: SongState, atMs: Long): Pair<Run, FailingRead> {
        val moved = long.copy(song = movedFile.ref)
        val (run, disk) = drivingUnread(kept.copy(ids = mapOf(long.path to 101L))) { moved }
        val library = MutableStateFlow<LibraryState>(LibraryState.Loading)
        backgroundScope.launch { run.extras.followLibrary(library) }
        read(run, disk)
        library.value = LibraryState.Ready(Library.of(listOf(movedFile), Settings()))
        run.start(moved, atMs)
        runCurrent()
        return run to disk
    }

    @Test
    fun `a moved song started as the library is read goes on from the place kept under its old path`() = runTest {
        val (run, disk) = startedAsTheLibraryIsRead(halfWay, atMs = 0)
        assertEquals(listOf(0 to 1_390_000L), run.port.seeks)
        run.pausedAt(1_400_000)
        runCurrent()
        assertEquals(mapOf(movedFile.path to 1_400_000L), disk.stored.places)
    }

    @Test
    fun `a moved song loaded as the library is read keeps the part kept under its old path`() = runTest {
        val part = AbPart(long.path, 60_000, 90_000)
        val (run, disk) = startedAsTheLibraryIsRead(SongState(part = part), atMs = 70_000)
        assertEquals(part.copy(path = movedFile.path), run.extras.state.value.part)
        assertEquals(part.copy(path = movedFile.path), disk.stored.part)
        assertEquals(emptyList<Pair<Int, Long>>(), run.port.seeks)
    }

    @Test
    fun `a place the person went to wins over the kept one also when the song's file is found moved as that is read`() = runTest {
        val port = FakeExtrasPort()
        val storage = MemoryStorage(SongState(places = mapOf(long.path to 600_000L), ids = mapOf(long.path to 101L))).apply { reads = false }
        val extras = PlayerExtras(storage, backgroundScope)
        val run = Run(port, storage, extras, ExtrasDriver(port, extras, songs::get) { RememberPlace.ALL_SONGS }, mutableListOf())
        val library = MutableStateFlow<LibraryState>(LibraryState.Loading)
        backgroundScope.launch { run.driver.run() }
        backgroundScope.launch { extras.followLibrary(library) }
        runCurrent()
        run.start(long)
        run.driver.seeked(1_390_000)
        run.pausedAt(1_390_000)
        // The library's new state is there, and followLibrary's collector has not run yet.
        storage.asRead = { library.value = LibraryState.Ready(Library.of(listOf(movedFile), Settings())) }
        storage.reads = true
        advanceTimeBy(31_000)
        runCurrent()
        assertTrue(extras.readable)
        assertEquals(mapOf(movedFile.path to 1_390_000L), extras.state.value.places)
        assertEquals(mapOf(movedFile.path to 1_390_000L), storage.stored.places)
    }

    @Test
    fun `a place the person went to before the read stays theirs as the song starts anew by its new path, before that or after`() = runTest {
        for (before in listOf(true, false)) {
            var now = long
            val (run, disk) = drivingUnread(halfWay.copy(ids = mapOf(long.path to 101L))) { now }
            val library = MutableStateFlow<LibraryState>(LibraryState.Loading)
            backgroundScope.launch { run.extras.followLibrary(library) }
            val goes = {
                run.port.positionMs = 300_000
                run.driver.seeked(300_000)
                run.pausedAt(300_000)
            }
            run.start(long)
            if (before) goes()
            // The queue's song is replaced by the one at the new path, and taken back to where it was.
            library.value = LibraryState.Ready(Library.of(listOf(movedFile), Settings()))
            now = long.copy(song = movedFile.ref)
            run.start(now)
            goes()
            // Read once more, with another song.
            library.value = LibraryState.Ready(Library.of(listOf(movedFile, song("Music/Rips/Paper Kite.mp3", id = 104)), Settings()))
            runCurrent()
            read(run, disk)
            assertEquals("before $before", 300_000L, run.port.positionMs)
            assertEquals("before $before", mapOf(movedFile.path to 300_000L), disk.stored.places)
        }
    }

    @Test
    fun `a song started for want of its place keeps the kept one also when its file is found moved again as that is read`() = runTest {
        val port = FakeExtrasPort()
        val storage = MemoryStorage(SongState(places = mapOf(long.path to 600_000L), ids = mapOf(long.path to 101L))).apply { reads = false }
        val extras = PlayerExtras(storage, backgroundScope)
        val run = Run(port, storage, extras, ExtrasDriver(port, extras, { long.copy(song = movedFile.ref) }) { RememberPlace.ALL_SONGS }, mutableListOf())
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(movedFile), Settings())))
        backgroundScope.launch { run.driver.run() }
        backgroundScope.launch { extras.followLibrary(library) }
        runCurrent()
        run.start(long)
        run.pausedAt(20_000)
        val again = song("Music/Rips/Night Ferry Talk.mp3", id = 101)
        storage.asRead = { library.value = LibraryState.Ready(Library.of(listOf(again), Settings())) }
        storage.reads = true
        advanceTimeBy(31_000)
        runCurrent()
        assertTrue(extras.readable)
        assertEquals(mapOf(again.path to 600_000L), extras.state.value.places)
        assertEquals(mapOf(again.path to 600_000L), storage.stored.places)
    }

    @Test
    fun `a song the library lacks keeps its place as others start`() = runTest {
        val (run, disk) = drivingUnread(SongState())
        backgroundScope.launch { run.extras.followLibrary(MutableStateFlow(LibraryState.Ready(Library.of(listOf(movedFile), Settings())))) }
        read(run, disk)
        run.start(other)
        run.pausedAt(40_000)
        run.start(short)
        runCurrent()
        assertEquals(mapOf(other.path to 40_000L), disk.stored.places)
    }

    @Test
    fun `a part read late stays with its moved song loaded paused by either path, and is let go beside another song or once it played`() = runTest {
        val moved = long.copy(song = movedFile.ref)
        val part = AbPart(long.path, 60_000, 90_000)
        listOf(moved to false, long to false, short to false, moved to true, long to true).forEach { (loaded, plays) ->
            val (run, disk) = drivingUnread(SongState(part = part, ids = mapOf(long.path to 101L))) { loaded }
            backgroundScope.launch { run.extras.followLibrary(MutableStateFlow(LibraryState.Ready(Library.of(listOf(movedFile), Settings())))) }
            runCurrent()
            run.start(loaded, atMs = 70_000)
            run.driver.playingChanged(plays)
            read(run, disk)
            val back = part.copy(path = moved.path).takeIf { loaded != short && !plays }
            assertEquals("${loaded.path}, plays: $plays", emptyList<Pair<Int, Long>>(), run.port.seeks)
            assertEquals("${loaded.path}, plays: $plays", back, run.extras.state.value.part)
            assertEquals("${loaded.path}, plays: $plays", back, disk.stored.part)
        }
    }

    // Books (books/BookPlayback.kt)

    @Test
    fun `a song in a book plays at the book's speed, and neither keeps nor resumes a place of its own`() = runTest {
        val inBook = Playing(4, SongRef("/storage/emulated/0/Audiobooks/Lantern Keeper/01.mp3", 104), 1_800_000, inBook = true)
        val storage = MemoryStorage(SongState(usual = Speed(1.25f), places = mapOf(inBook.path to 300_000)))
        val extras = PlayerExtras(storage, backgroundScope)
        val port = FakeExtrasPort()
        val bookSpeed = kotlinx.coroutines.flow.MutableStateFlow<Speed?>(null)
        val driver = ExtrasDriver(port, extras, (songs + (inBook.uid to inBook))::get, bookSpeed) { RememberPlace.ALL_SONGS }
        backgroundScope.launch { driver.run() }
        runCurrent()
        bookSpeed.value = Speed(1.5f)
        port.index = 3
        port.positionMs = 0
        port.durationMs = inBook.durationMs
        driver.songStarted(inBook.uid, lap = false, natural = false)
        runCurrent()
        assertEquals(1.5f, port.speed, 0f)
        assertTrue(port.seeks.isEmpty())
        port.positionMs = 600_000
        driver.playingChanged(false)
        runCurrent()
        assertEquals(300_000L, extras.state.value.places[inBook.path])
        // Music again: the usual speed.
        bookSpeed.value = null
        runCurrent()
        assertEquals(1.25f, port.speed, 0f)
    }

    @Test
    fun `in a Camp the song plays at the Camp's speed, keeps no place and resumes none, and after it the song's own again`() = runTest {
        val storage = MemoryStorage(SongState(usual = Speed(1.25f), places = mapOf(long.path to 300_000)))
        val extras = PlayerExtras(storage, backgroundScope)
        val port = FakeExtrasPort()
        val campSpeed = kotlinx.coroutines.flow.MutableStateFlow<Speed?>(Speed(0.98f))
        val driver = ExtrasDriver(port, extras, songs::get, campSpeed = campSpeed) { RememberPlace.ALL_SONGS }
        backgroundScope.launch { driver.run() }
        runCurrent()
        port.index = 0
        port.positionMs = 0
        port.durationMs = long.durationMs
        driver.songStarted(long.uid, lap = false, natural = false)
        runCurrent()
        assertEquals(0.98f, port.speed, 0f)
        assertTrue("the Camp's place, not the song's own", port.seeks.isEmpty())
        port.positionMs = 600_000
        driver.playingChanged(false)
        runCurrent()
        assertEquals(300_000L, extras.state.value.places[long.path])
        // The drift loop's speed applies at once; the Camp over, the usual speed.
        campSpeed.value = Speed(1.04f)
        runCurrent()
        assertEquals(1.04f, port.speed, 0f)
        campSpeed.value = null
        runCurrent()
        assertEquals(1.25f, port.speed, 0f)
    }

    // Speeds

    @Test
    fun `each song plays at its own speed or the usual one, and a change applies at once`() = runTest {
        val run = driving(SongState(usual = Speed(1.25f), speeds = mapOf(short.path to Speed(0.75f, keepPitch = false, semitones = 12))))
        run.start(long)
        runCurrent()
        assertEquals(1.25f, run.port.speed, 0f)
        assertEquals(1f, run.port.pitch, 0f)
        run.start(short)
        runCurrent()
        assertEquals(0.75f, run.port.speed, 0f)
        assertEquals(1.5f, run.port.pitch, 0.0001f)
        run.extras.change { it.withSpeed(short.song) { speed -> speed.copy(speed = 1f, keepPitch = true) } }
        runCurrent()
        assertEquals(1f, run.port.speed, 0f)
        assertEquals(1f, run.port.pitch, 0f)
    }

    // Repeat a part

    @Test
    fun `the part loops from B back to A while its song plays`() = runTest {
        val run = driving()
        run.start(short, atMs = 30_000)
        run.driver.playingChanged(true)
        run.extras.change { it.copy(part = AbPart(short.path, 30_000, 40_000)) }
        runCurrent()
        assertTrue(run.port.seeks.isEmpty())
        run.port.positionMs = 39_000
        advanceTimeBy(600)
        runCurrent()
        assertTrue(run.port.seeks.isEmpty())
        run.port.positionMs = 40_010
        advanceTimeBy(600)
        runCurrent()
        assertEquals(1 to 30_000L, run.port.seeks.lastOrNull())
    }

    @Test
    fun `a part moved past the player takes it to A, and another song ends the part`() = runTest {
        val run = driving()
        run.start(short, atMs = 50_000)
        run.extras.change { it.copy(part = AbPart(short.path, 30_000, 40_000)) }
        runCurrent()
        assertEquals(1 to 30_000L, run.port.seeks.lastOrNull())
        run.start(other)
        runCurrent()
        assertNull(run.extras.state.value.part)
        assertNull(run.storage.stored.part)
    }

    @Test
    fun `a part stored for the song playing loops again after the app comes back`() = runTest {
        val run = driving(SongState(part = AbPart(short.path, 30_000, 40_000)))
        run.start(short, atMs = 35_000)
        run.driver.playingChanged(true)
        run.port.positionMs = 41_000
        advanceTimeBy(600)
        runCurrent()
        assertEquals(1 to 30_000L, run.port.seeks.lastOrNull())
        assertEquals(AbPart(short.path, 30_000, 40_000), run.extras.state.value.part)
    }

    // Remember my place

    @Test
    fun `a long song left half way keeps its place, and resumes there when it starts from its start`() = runTest {
        val run = driving()
        run.start(long)
        run.driver.playingChanged(true)
        run.port.positionMs = 1_390_000
        advanceTimeBy(1_100)
        runCurrent()
        // Next: the place where it was left.
        run.start(short)
        runCurrent()
        assertEquals(1_390_000L, run.extras.state.value.places[long.path])
        // Kept as the play log and Favourites know the song: by path, with its MediaStore id as a hint.
        assertEquals(101L, run.extras.state.value.ids[long.path])
        // A short song is no long song: nothing kept.
        run.port.positionMs = 60_000
        advanceTimeBy(1_100)
        run.start(long)
        runCurrent()
        assertNull(run.extras.state.value.places[short.path])
        assertEquals(0 to 1_390_000L, run.port.seeks.lastOrNull())
        assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Resumed(long.path, 1_390_000)), run.said)
    }

    @Test
    fun `a pause keeps the place, the end of the song forgets it, and so does a lap of Repeat one`() = runTest {
        val run = driving()
        run.start(long)
        run.driver.playingChanged(true)
        run.port.positionMs = 600_000
        run.driver.playingChanged(false)
        runCurrent()
        assertEquals(600_000L, run.extras.state.value.places[long.path])
        // It played to its end: the next one starts by itself.
        run.driver.playingChanged(true)
        run.start(short, natural = true)
        runCurrent()
        assertNull(run.extras.state.value.places[long.path])
        // Repeat one: each lap starts from the start.
        run.start(long, atMs = 0)
        run.port.positionMs = 700_000
        run.driver.playingChanged(false)
        run.driver.playingChanged(true)
        run.start(long, atMs = 0, lap = true, natural = true)
        runCurrent()
        assertNull(run.extras.state.value.places[long.path])
    }

    @Test
    fun `a song the queue put at its own place, or a bookmark's jump, does not resume, and Off keeps nothing`() = runTest {
        val run = driving(SongState(places = mapOf(long.path to 1_390_000L)))
        run.start(long, atMs = 300_000)
        runCurrent()
        assertTrue(run.port.seeks.isEmpty())
        run.start(short)
        run.extras.jumpingTo = long.path
        run.start(long, atMs = 0)
        runCurrent()
        assertTrue(run.port.seeks.isEmpty())
        assertNull(run.extras.jumpingTo)
        assertEquals(emptyList<ExtrasSaid>(), run.said)

        val off = driving(SongState(places = mapOf(long.path to 1_390_000L)), mode = RememberPlace.OFF)
        off.start(long)
        runCurrent()
        assertTrue(off.port.seeks.isEmpty())
        off.port.positionMs = 600_000
        off.driver.stopped()
        runCurrent()
        assertNull(off.extras.state.value.places[long.path])
    }

    // A park at the start, and the part through seeks and song ends

    @Test
    fun `a song parked at its start by the queue's end or the sleep timer does not resume there, and the next start does`() = runTest {
        val run = driving(SongState(places = mapOf(long.path to 1_390_000L)))
        run.start(short)
        run.driver.playingChanged(true)
        // The queue played to its end: the player waits at its first song, the long one, paused at its start.
        run.driver.playingChanged(false)
        run.port.index = 0
        run.port.positionMs = 0
        run.driver.ended()
        run.start(long, atMs = 0)
        runCurrent()
        assertEquals(emptyList<Pair<Int, Long>>(), run.port.seeks)
        assertEquals(emptyList<ExtrasSaid>(), run.said)
        // The sleep timer's park after its last song, said on the shared extras. (Leaving a song at its start forgets its place.)
        run.start(short)
        run.extras.change { it.withPlace(long.song, 1_390_000) }
        run.extras.parked = long.uid
        run.start(long, atMs = 0)
        runCurrent()
        assertEquals(emptyList<Pair<Int, Long>>(), run.port.seeks)
        // A park is one start only: Next later resumes as ever.
        run.start(short)
        run.extras.change { it.withPlace(long.song, 1_390_000) }
        run.start(long, atMs = 0)
        runCurrent()
        assertEquals(0 to 1_390_000L, run.port.seeks.lastOrNull())
    }

    @Test
    fun `a seek past B goes back to A at once, and a seek before A plays on into the part`() = runTest {
        val run = driving()
        run.start(short, atMs = 30_000)
        run.extras.change { it.copy(part = AbPart(short.path, 30_000, 40_000)) }
        run.driver.playingChanged(true)
        runCurrent()
        run.port.positionMs = 199_500
        run.driver.seeked(199_500)
        assertEquals(1 to 30_000L, run.port.seeks.lastOrNull())
        val seeks = run.port.seeks.size
        run.port.positionMs = 5_000
        run.driver.seeked(5_000)
        runCurrent()
        assertEquals(seeks, run.port.seeks.size)
    }

    @Test
    fun `a Camp song that starts as the Camp's speed is set resumes no place of its own, before that speed's collector ran`() = runTest {
        // Grok review (cs1): back from a step-out (no Camp speed while away), the Camp's song can start inside the queue's
        // change, before the driver collected the Camp's speed, and Remember my place moved it.
        val extras = PlayerExtras(MemoryStorage(SongState(places = mapOf(long.path to 300_000))), backgroundScope)
        val port = FakeExtrasPort()
        val campSpeed = kotlinx.coroutines.flow.MutableStateFlow<Speed?>(null)
        val driver = ExtrasDriver(port, extras, songs::get, campSpeed = campSpeed) { RememberPlace.ALL_SONGS }
        backgroundScope.launch { driver.run() }
        runCurrent()
        campSpeed.value = Speed()
        port.index = 0
        port.positionMs = 0
        port.durationMs = long.durationMs
        driver.songStarted(long.uid, lap = false, natural = false)
        assertEquals(emptyList<Pair<Int, Long>>(), port.seeks)
    }

    @Test
    fun `in a Camp a part on its song never takes the player back to A, at the song's end, after a seek, or as it is set`() = runTest {
        // cs1 item 10 (Codex #8): the part's loop was off in a Camp, but a song's end and a seek past B still went to A.
        val port = FakeExtrasPort()
        val extras = PlayerExtras(MemoryStorage(), backgroundScope)
        val driver = ExtrasDriver(port, extras, songs::get, campSpeed = kotlinx.coroutines.flow.MutableStateFlow<Speed?>(Speed())) { RememberPlace.OFF }
        backgroundScope.launch { driver.run() }
        runCurrent()
        val run = Run(port, MemoryStorage(), extras, driver, mutableListOf())
        run.start(short, atMs = 150_000)
        extras.change { it.copy(part = AbPart(short.path, 189_000, 199_000)) }
        driver.playingChanged(true)
        runCurrent()
        port.positionMs = 199_500
        driver.seeked(199_500)
        run.start(other, natural = true)
        runCurrent()
        assertEquals(emptyList<Pair<Int, Long>>(), port.seeks)
    }

    @Test
    fun `with a part on its song never runs on into the next one, and another song chosen ends the part`() = runTest {
        val run = driving(SongState(places = mapOf(short.path to 120_000L)), mode = RememberPlace.ALL_SONGS)
        run.start(short, atMs = 190_000)
        run.extras.change { it.copy(part = AbPart(short.path, 189_000, 199_000)) }
        run.driver.playingChanged(true)
        runCurrent()
        // The song ended before the loop caught it, and the next one started by itself: back to A.
        run.start(other, natural = true)
        assertEquals(1 to 189_000L, run.port.seeks.lastOrNull())
        run.start(short, atMs = 189_000)
        runCurrent()
        assertEquals(AbPart(short.path, 189_000, 199_000), run.extras.state.value.part)
        // Repeat one's lap goes back to A too, not to the start, and the part keeps the song from resuming elsewhere.
        run.start(short, atMs = 0, lap = true, natural = true)
        assertEquals(1 to 189_000L, run.port.seeks.lastOrNull())
        // Another song chosen: the part ends.
        run.start(other)
        runCurrent()
        assertNull(run.extras.state.value.part)
    }
}
