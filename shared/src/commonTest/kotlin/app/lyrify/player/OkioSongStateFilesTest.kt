package app.lyrify.player

import app.lyrify.library.SongRef
import app.lyrify.syncFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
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

    private fun store(at: Path = file, fileSystem: FileSystem = files) = OkioSongStateFiles(fileSystem, at, folder, scope, clock = { 1_800_000_000_000L }, ::syncFile) { }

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
}
