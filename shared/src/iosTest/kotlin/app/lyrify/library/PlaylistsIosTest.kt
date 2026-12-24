package app.lyrify.library

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSHomeDirectory
import platform.posix.chmod
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The process's playlists ([IosPlaylists]) over a folder of their own. OkioPlaylistsTest holds the file itself. */
class PlaylistsIosTest {
    private val files = FileSystem.SYSTEM
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-playlists-${Random.nextLong().toULong()}"
    private val file = folder / "datastore" / "playlists.json"
    private val lantern = SongRef("kjb-docs:/Harbour Glass/01 Paper Lantern.mp3")

    /** KJB started, or started again: a new store over the same file. */
    private suspend fun start() {
        IosPlaylists.close()
        IosPlaylists.store { folder }
    }

    @BeforeTest
    fun open() = runBlocking { start() }

    @AfterTest
    fun close() = runBlocking {
        IosPlaylists.close()
        files.deleteRecursively(folder)
    }

    @Test
    fun playlistsAndHeartsAreStillThereWhenKjbStartsAgainEachPlaylistWithItsOwnId() = runBlocking {
        val drive = assertNotNull(IosPlaylists.store().create("Road trip", listOf(lantern)))
        val kitchen = assertNotNull(IosPlaylists.store().create("Kitchen"))
        assertNotEquals(drive.id, kitchen.id)
        assertTrue(drive.createdAt > 1_700_000_000_000)
        assertTrue(IosPlaylists.store().setSongs(listOf(lantern), favourite = true))
        start()
        val kept = IosPlaylists.store().state.first()
        assertEquals(listOf(drive, kitchen), kept.playlists)
        assertEquals(listOf(lantern), kept.favouriteSongs)
    }

    @Test
    fun everyoneHasTheOneStore() = assertSame(IosPlaylists.store(), IosPlaylists.store())

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun beforeTheFirstUnlockNothingIsStoredOverThePlaylistsAndTheyShowOnceTheFileCanBeRead() = runBlocking {
        val drive = assertNotNull(IosPlaylists.store().create("Road trip", listOf(lantern)))
        start()
        chmod(file.toString(), 0u)
        val shown = MutableStateFlow<PlaylistsState?>(null)
        val screen = launch(Dispatchers.Default) { IosPlaylists.store().state.collect { shown.value = it } }
        assertEquals(PlaylistsState.UNREADABLE, withTimeoutOrNull(5_000) { shown.first { it != null } })
        assertNull(IosPlaylists.store().create("Kitchen"))
        chmod(file.toString(), 0x180u) // 0600
        // A list opened now reads the file, and that wakes the one still waiting, however far off its own next try is.
        assertEquals(listOf(drive), IosPlaylists.store().state.first().playlists)
        assertEquals(listOf(drive), withTimeoutOrNull(20_000) { shown.first { it?.playlists?.isNotEmpty() == true } }?.playlists)
        screen.cancel()
    }

    @Test
    fun withNoFolderNamedTheyAreInApplicationSupportsKjbFolder() = runBlocking {
        IosPlaylists.close()
        val kept = NSHomeDirectory().toPath() / "Library" / "Application Support" / "KJB" / "datastore" / "playlists.json"
        files.delete(kept, mustExist = false)
        try {
            assertNotNull(IosPlaylists.store().create("Road trip"))
            assertTrue(files.exists(kept), "$kept")
        } finally {
            IosPlaylists.close()
            files.delete(kept, mustExist = false)
        }
    }
}
