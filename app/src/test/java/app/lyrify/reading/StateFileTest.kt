package app.lyrify.reading

import app.lyrify.LOG_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

/**
 * Design F's state files beside a book's text file: each written whole through `<file>.part` and a rename, so a death
 * leaves the old file or the new one; a leftover part swept at the next start; an unreadable file read as none, logged
 * and kept.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StateFileTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val out by lazy { File(tmp.newFolder("text"), "0123-${PdfText.LAYER}.json.gz") }

    @Test
    fun `each state file reads back what was written`() {
        val state = NuqtaState(
            inFlight = NuqtaState.InFlight(4, 1_800_000_000_000L),
            readTries = 2,
            startTries = 3,
            firstStartTry = 1_799_000_000_000L,
            pages = mapOf(4 to NuqtaState.PageCounts(stops = 1, kills = 1)),
        )
        assertTrue(StateFiles.write(StateFiles.nuqta(out), NuqtaState.serializer(), state))
        assertEquals(state, StateFiles.read(StateFiles.nuqta(out), NuqtaState.serializer()))
        val check = LayerCheck(kept = false, layer = Ocr.LAYER)
        assertTrue(StateFiles.write(StateFiles.layerCheck(out), LayerCheck.serializer(), check))
        assertEquals(check, StateFiles.read(StateFiles.layerCheck(out), LayerCheck.serializer()))
        assertNull(StateFiles.read(File(out.path + ".missing"), LayerCheck.serializer()))
    }

    @Test
    fun `a write that fails leaves the old file whole, never half written`() {
        val file = StateFiles.nuqta(out)
        assertTrue(StateFiles.write(file, NuqtaState.serializer(), NuqtaState(readTries = 1)))
        // The part cannot be opened, so the write stops before the rename.
        File(file.path + ".part").mkdirs()
        assertFalse(StateFiles.write(file, NuqtaState.serializer(), NuqtaState(readTries = 2)))
        assertEquals(NuqtaState(readTries = 1), StateFiles.read(file, NuqtaState.serializer()))
    }

    @Test
    fun `the start sweep deletes this book's leftover parts and nothing else`() {
        val folder = checkNotNull(out.parentFile)
        val parts = listOf(".nuqta.part", ".layercheck.part").map { File(out.path + it) }
        val kept = listOf(out, File(out.path + ".nuqta"), File(out.path + ".page"), File(folder, out.name + "123.new"), File(folder, "4567-${PdfText.LAYER}.json.gz.nuqta.part"))
        (parts + kept).forEach { it.writeText("x") }
        StateFiles.sweep(out)
        assertEquals(emptyList<File>(), parts.filter { it.exists() })
        assertEquals(kept, kept.filter { it.exists() })
    }

    @Test
    fun `an unreadable file reads as none, is logged and is kept`() {
        val file = StateFiles.nuqta(out)
        file.writeText("{not json")
        ShadowLog.clear()
        assertNull(StateFiles.read(file, NuqtaState.serializer()))
        assertEquals("{not json", file.readText())
        assertTrue(ShadowLog.getLogsForTag(LOG_TAG).any { file.name in it.msg })
    }
}
