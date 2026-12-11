package app.lyrify.reading

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 4.7's reading settings: each record's PDF view (fit, crop, night, page order, rotations) in `reader.json`, the BookStore pattern. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReaderSettingsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `each record's view is written to reader json and read back`() = runBlocking {
        val file = File(folder.root, "reader.json")
        val store = ReaderSettingsStore(readerStore(file, CoroutineScope(Dispatchers.IO + SupervisorJob()))) {}
        val salt = ReaderLook(wholePage = true, crop = true, turns = mapOf(3 to 1), pageOrder = "RTL")
        val brass = ReaderLook(night = true, pageOrder = "LTR")
        assertTrue(store.put(SALT, salt))
        assertTrue(store.put(BRASS, brass))
        assertTrue(store.put(SALT, salt.copy(turns = mapOf(3 to 2))))
        val written = mapOf(SALT to salt.copy(turns = mapOf(3 to 2)), BRASS to brass)
        assertEquals(written, store.state.first().records)
        assertEquals(written, Json.decodeFromString(ReaderSettings.serializer(), file.readText()).records)
    }

    @Test
    fun `an unreadable reader json is kept aside, and the views start over`() = runBlocking {
        val file = File(folder.root, "reader.json").apply { writeText("Kit's notes, not settings") }
        val store = ReaderSettingsStore(readerStore(file, CoroutineScope(Dispatchers.IO + SupervisorJob()))) {}
        assertEquals(ReaderSettings(), store.state.first())
        assertEquals("Kit's notes, not settings", File(folder.root, "reader-corrupt.json").readText())
        assertTrue(store.put(SALT, ReaderLook(night = true)))
        assertEquals(mapOf(SALT to ReaderLook(night = true)), store.state.first().records)
    }

    @Test
    fun `the app's reading settings are files datastore reader json`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        // The store is made once per process, maybe by an earlier test over its own app's folder: made again over this one.
        ReaderSettingsStore::class.java.getDeclaredField("shared").apply { isAccessible = true }.set(null, null)
        assertTrue(ReaderSettingsStore.of(app).put(SALT, ReaderLook(crop = true)))
        assertTrue(File(app.filesDir, "datastore/reader.json").readText().contains(SALT))
    }

    private companion object {
        val SALT = "0a".repeat(16)
        val BRASS = "0b".repeat(16)
    }
}
