package app.lyrify.library.search

import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The car's search over Search's names and lyrics ([SearchSongs]). Made-up names only. */
class SearchGraphTest {
    private val lantern = song("Music/Harbour Glass/01 Paper Lantern.mp3", title = "Paper Lantern", album = "Harbour Glass")
    private val lanterns = song("Music/Harbour Glass/02 Lanterns at Dusk.mp3", title = "Lanterns at Dusk", album = "Harbour Glass")
    private val glow = song("Music/Night Ferry/Glowlantern.mp3", title = "Glowlantern", artist = "Mira Okafor", album = "Night Ferry")
    private val keeper = song("Music/Night Ferry/The Lantern Keeper.mp3", title = "The Lantern Keeper", artist = "Mira Okafor", album = "Night Ferry")
    private val cafe = song("Music/Loose/Café del Mar Azul.flac", title = "Café del Mar Azul", artist = "Søren Vale")

    @Test
    fun `the car's search is Search's, the songs by name as Search ranks them, then those found only by their lyrics`() = runBlocking {
        val library = Library.of(listOf(keeper, glow, lantern, lanterns, cafe), Settings())
        val search = SearchSongs { query, _, _ -> if (query == "lantern") listOf(glow, cafe) else emptyList() }
        // Word starts first, each by name, then inside a word; then the lyrics' songs not found by name.
        assertEquals(listOf(lanterns, lantern, keeper, glow, cafe), search.songs("lantern", library, LibrarySettings()))
        assertEquals(searchSource("Lantern"), search.source("Lantern"))
    }

    @Test
    fun `the name index is built without SearchGraph's lock, which Compose takes on the main thread`() {
        val library = Library.of(listOf(lantern, glow, cafe), Settings())
        val built = CountDownLatch(1)
        // What lyrics() and recent() wait on while the main thread asks for them.
        synchronized(SearchGraph) {
            thread { SearchIndex.kept(library, LibrarySettings()).also { built.countDown() } }
            assertTrue(built.await(5, TimeUnit.SECONDS))
        }
        assertEquals(listOf(lantern), SearchIndex.kept(library, LibrarySettings()).find("paper").songs.map { it.item })
    }
}
