package app.lyrify.player

import app.lyrify.library.SongRef
import app.lyrify.settings.RememberPlace
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

        override suspend fun load(): SongState = stored

        override suspend fun save(state: SongState) {
            stored = state
            saves++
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
    fun `the extras are read once, then every change is stored, and a change asked for early waits for the read`() = runTest {
        val storage = MemoryStorage(SongState(usual = Speed(1.5f)))
        val extras = PlayerExtras(storage, backgroundScope)
        extras.change { it.withSpeed(null) { speed -> speed.copy(semitones = 2, keepPitch = false) } }
        assertNull(extras.edit { it to 1 })
        runCurrent()
        assertTrue(extras.ready.value)
        assertEquals(Speed(1.5f, keepPitch = false, semitones = 2), extras.state.value.usual)
        assertEquals(extras.state.value, storage.stored)
        val mark = extras.edit { it.withBookmark(short.song, 61_000, "Bridge") }
        runCurrent()
        assertEquals(Bookmark(1, 61_000, "Bridge"), mark)
        assertEquals(listOf(mark), storage.stored.bookmarksOf(short.path))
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
