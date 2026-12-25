package app.lyrify.data

import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.IOException
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The started-over notes: made, found beside other files, and taken away by Start fresh. */
class StartedOverTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-notes-${Random.nextLong().toULong()}").also { files.createDirectories(it) }

    @AfterTest
    fun clear() = files.deleteRecursively(folder)

    private fun note(store: String) = StartedOver(files, folder, store)

    @Test
    fun `a note waits from its mark to its clear under the name Android gave it`() {
        assertFalse(note("playlists").pending)

        note("playlists").mark()
        note("playlists").mark()

        assertEquals(listOf("playlists-started-over"), files.list(folder).map { it.name })
        assertTrue(note("playlists").pending)
        assertFalse(note("plays.db").pending)

        note("playlists").clear()
        note("playlists").clear()

        assertEquals(emptyList(), files.list(folder))
    }

    @Test
    fun `the notes are found by their names and the other files and folders are not notes`() {
        keepAside(files, folder, "queues", "not queues".encodeToByteArray(), { 5L }, log = {})
        note("plays.db").mark()
        files.createDirectories(folder / "a-folder-started-over")

        assertEquals(setOf("queues", "plays.db"), StartedOver.all(files, folder).map { it.store }.toSet())
        assertEquals(emptyList(), StartedOver.all(files, folder / "missing"))
    }

    @Test
    fun `a note that cannot be made fails the read`() {
        assertFailsWith<IOException> { StartedOver(files, folder / "missing", "playlists").mark() }
    }

    @Test
    fun `start fresh takes the notes but of a store that still cannot be read and leaves the copies`() = runTest {
        keepAside(files, folder, "queues", "not queues".encodeToByteArray(), { 5L }, log = {})
        note("settings").mark()

        assertEquals(listOf("settings"), StartedOver.startFresh(files, folder) { it.store != "settings" }.map { it.store })

        assertEquals(listOf("queues-corrupt-5.json", "settings-started-over"), files.list(folder).map { it.name }.sorted())
    }
}
