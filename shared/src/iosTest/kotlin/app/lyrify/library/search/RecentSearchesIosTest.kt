package app.lyrify.library.search

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import platform.Foundation.NSThread
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The iPhone's recent searches ([IosSearch]) in a folder of the test's own, not the simulator's KJB folder. */
class RecentSearchesIosTest {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-searches-${Random.nextLong().toULong()}"

    @BeforeTest
    fun start() = runBlocking { IosSearch.close() }

    @AfterTest
    fun clear() = runBlocking {
        IosSearch.close()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    @Test
    fun `the searches are one per process and are there when KJB starts again`() = runBlocking {
        var onMain: Boolean? = null
        val recent = IosSearch.recent {
            onMain = NSThread.isMainThread
            folder
        }
        assertSame(recent, IosSearch.recent { error("made twice") })
        assertTrue(recent.addAll(listOf("ferry", "lantern")))
        assertEquals(false, onMain, "the folder is asked for off the main thread")

        IosSearch.close()
        assertEquals(listOf("ferry", "lantern"), IosSearch.recent { folder }.state.first { it != null })
        assertTrue(FileSystem.SYSTEM.exists(folder / "search-history.json"))
    }
}
