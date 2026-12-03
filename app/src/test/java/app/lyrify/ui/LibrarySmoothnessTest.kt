package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.lyrify.stats.SongPlays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections

/**
 * Library at 7,000 songs (area council u4, 2026-12-03): its lists sort off the main thread, once per change the user
 * made, and a ledger write rebuilds no list it does not change. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class LibrarySmoothnessTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun albumsAndArtistsSortOnceOffTheMainThreadAndShowNothingBeforeTheirPlaysAreRead() {
        val sorts = Collections.synchronizedList(mutableListOf<Thread>())
        val byName = Collections.synchronizedList(mutableListOf<Thread>())
        var plays by mutableStateOf<Map<String, SongPlays>?>(null)
        var shown: List<String>? = listOf("never composed")
        var named: List<String>? = null
        compose.setContent {
            shown = rememberSorted(plays, "made-up key") {
                sorts += Thread.currentThread()
                listOf("Kit Calloway", "Juniper Vale")
            }
            // A sort that needs no plays has them at once (empty): it sorts once too.
            named = rememberSorted(emptyMap(), "made-up name key") {
                byName += Thread.currentThread()
                listOf("Rook Ashby")
            }
            Text(shown.orEmpty().joinToString())
        }
        compose.waitForIdle()
        // A sort by plays waits for them: nothing yet, and nothing sorted.
        assertNull(shown)
        assertEquals(0, sorts.size)
        compose.runOnUiThread { plays = emptyMap() }
        compose.waitForIdle()
        compose.waitUntil(5_000) { shown != null }
        compose.waitForIdle()
        assertEquals(listOf("Kit Calloway", "Juniper Vale"), shown)
        assertEquals("sorts", 1, sorts.size)
        assertNotSame(Looper.getMainLooper().thread, sorts.single())
        assertEquals(listOf("Rook Ashby"), named)
        assertEquals("sorts by name", 1, byName.size)
        assertNotSame(Looper.getMainLooper().thread, byName.single())
    }
}
