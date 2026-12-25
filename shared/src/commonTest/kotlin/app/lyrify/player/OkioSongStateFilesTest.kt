package app.lyrify.player

import app.lyrify.library.SongRef
import app.lyrify.syncFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The iPhone's `song-state.json` ([OkioSongStateFiles]), held to what SongStateFiles and SongStateSerializer do on Android. Made-up names only. */
class OkioSongStateFilesTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-song-state-${Random.nextLong().toULong()}").also { files.createDirectories(it) }
    private val file = folder / "datastore" / "song-state.json"
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    @AfterTest
    fun close() {
        scope.cancel()
        files.deleteRecursively(folder)
    }

    private fun store(at: Path = file, fileSystem: FileSystem = files, scope: CoroutineScope = this.scope) = OkioSongStateFiles(fileSystem, at, folder, scope, clock = { 1_800_000_000_000L }, ::syncFile) { }

    private fun write(text: String) {
        files.createDirectories(checkNotNull(file.parent))
        files.write(file) { writeUtf8(text) }
    }

    private val kept = SongState().withPlace(SongRef("/storage/emulated/0/Music/Paper Lantern.flac", 7), 61_000)

    @Test
    fun noneYetIsAnEmptyOneAndWhatIsSavedIsThereAfterARestartAsTheJsonAndroidWrites() = runBlocking {
        val store = store()
        assertEquals(SongState(), store.load())
        assertTrue(store.save(kept))
        val text = files.read(file) { readUtf8() }
        assertEquals(SongStateJson.encode(kept), text)
        // Another process: a file of its own, as one DataStore holds one path.
        files.copy(file, folder / "restarted.json")
        assertEquals(kept, store(folder / "restarted.json").load())
    }

    @Test
    fun aFileThatIsSomethingElseIsKeptAsideBeforeItStartsOver() = runBlocking {
        write("not song state")
        assertEquals(SongState(), store().load())
        assertEquals("not song state", files.read(folder / "song-state-corrupt-1800000000000.json") { readUtf8() })
    }

    @Test
    fun aWriteThePhoneRefusesSaysSoAndLeavesTheFileAsItWas() = runBlocking {
        write(SongStateJson.encode(kept))
        val full = object : ForwardingFileSystem(files) {
            override fun atomicMove(source: Path, target: Path) = throw IOException("no space")
        }
        assertFalse(store(fileSystem = full).save(SongState()))
        assertEquals(SongStateJson.encode(kept), files.read(file) { readUtf8() })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `what was set while the file could not be read is in it after though nothing kept is added to it`() = runTest {
        val talk = SongRef("/storage/emulated/0/Music/Night Ferry Talk.mp3", 7)
        val lost = mutableListOf<String>()
        fun late(name: String, before: SongState, meanwhile: PlayerExtras.() -> Unit) {
            val at = folder / "$name.json"
            files.write(at) { writeUtf8(SongStateJson.encode(before)) }
            var locked = true
            val refusing = object : ForwardingFileSystem(files) {
                override fun source(file: Path): Source = if (locked) throw IOException("not permitted") else super.source(file)
            }
            val extras = PlayerExtras(store(at, refusing, backgroundScope), backgroundScope)
            advanceTimeBy(1_000)
            extras.meanwhile()
            val set = extras.state.value
            assertEquals(SongStateJson.encode(before), files.read(at) { readUtf8() }, name)
            locked = false
            advanceTimeBy(31_000)
            assertTrue(extras.readable, name)
            assertEquals(set, extras.state.value, name)
            if (SongStateJson.decode(files.read(at) { readUtf8() }) != set) lost += name
        }
        late("place", SongState().withPlace(talk, 600_000)) { change { it.withPlace(talk, 20_000) } }
        late("usual", SongState(usual = Speed(1.25f))) { change { it.copy(usual = Speed(1.5f)) } }
        late("speed", SongState(speeds = mapOf(talk.path to Speed(1.25f)))) { change { it.copy(speeds = mapOf(talk.path to Speed(1.5f))) } }
        late("part", SongState(part = AbPart(talk.path, 0, 9_000))) { change { it.copy(part = AbPart(talk.path, 60_000, 90_000)) } }
        late("part let go", SongState(part = AbPart(talk.path, 0, 9_000))) { played = true }
        assertEquals(emptyList(), lost, "not in the file")
    }
}
