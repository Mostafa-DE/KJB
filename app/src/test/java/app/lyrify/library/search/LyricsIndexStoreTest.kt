package app.lyrify.library.search

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The lyrics index's database from one version of KJB to the next. Its searches on a phone: LyricsIndexDeviceTest. Made-up lyrics only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LyricsIndexStoreTest {
    @Test
    fun `an index marked with the version before is emptied and filled again`() = runBlocking {
        fun songs(lrc: String) = listOf(IndexedSong("/storage/emulated/0/Music/Tide Bell.mp3", 100, lrcLines(lrc)))
        SqliteLyricsIndexStore(RuntimeEnvironment.getApplication()).run {
            put(songs("Harbour lights"))
            writableDatabase.version = 2
            close()
        }

        val store = SqliteLyricsIndexStore(RuntimeEnvironment.getApplication())
        try {
            assertEquals(emptyMap<String, Long>(), store.indexed())
            store.put(songs("[00:12.00]Harbour lights"))
            assertEquals(listOf(12_000L), store.find(listOf("harbour")).map { it.timeMs })
        } finally {
            store.close()
        }
    }
}
