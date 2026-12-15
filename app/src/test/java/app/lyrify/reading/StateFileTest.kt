package app.lyrify.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.lyrify.LOG_TAG
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.IOException

/**
 * Design F's state files beside a book's text file: each written whole through `<file>.part` and a rename, so a death
 * leaves the old file or the new one; a leftover part swept at the next start; an unreadable file read as none, logged
 * and kept; a Nuqta read left in flight on a page no longer unread cleared at the next start, with no count.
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
    fun `the main process's files read back what was written, the app-wide ones in the text folder`() {
        val book = BookState("/books/b.pdf", "0123", "Kitab", "record", 312, 1_000_000L, 1_700_000_000_000L, PdfText.Refusal.LOCKED, emptyRuns = 2)
        assertTrue(StateFiles.write(StateFiles.book(out), BookState.serializer(), book))
        assertEquals(book, StateFiles.read(StateFiles.book(out), BookState.serializer()))
        assertTrue(StateFiles.write(StateFiles.stopped(out), Long.serializer(), 1_800_000_000_000L))
        assertEquals(1_800_000_000_000L, StateFiles.read(StateFiles.stopped(out), Long.serializer()))
        val filesDir = ApplicationProvider.getApplicationContext<Context>().filesDir
        val window = ForegroundWindow(1_800_000_000_001L, spent = true)
        assertTrue(StateFiles.write(StateFiles.window(filesDir), ForegroundWindow.serializer(), window))
        assertEquals(window, StateFiles.read(StateFiles.window(filesDir), ForegroundWindow.serializer()))
        assertTrue(StateFiles.write(StateFiles.readingBook(filesDir), String.serializer(), "0123"))
        assertEquals("0123", StateFiles.read(StateFiles.readingBook(filesDir), String.serializer()))
        val text = ReadingService.textFile(filesDir, "book:0123").parentFile
        assertEquals(listOf(text, text), listOf(StateFiles.window(filesDir).parentFile, StateFiles.readingBook(filesDir).parentFile))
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
    fun `a write that cannot be renamed into place deletes its part`() {
        val file = StateFiles.nuqta(out)
        // The file's name is taken by a folder that is not empty.
        File(file, "x").apply { parentFile?.mkdirs(); writeText("") }
        assertFalse(StateFiles.write(file, NuqtaState.serializer(), NuqtaState(readTries = 1)))
        assertFalse(File(file.path + ".part").exists())
    }

    @Test
    fun `a state file is synced before it is renamed into place`() {
        // A death after the rename must find the new bytes on disk; the JVM cannot show the order, so the source pins it.
        val write = File("src/main/java/app/lyrify/reading/ReadingService.kt").readText().substringAfter("object StateFiles").substringBefore("fun <T> read(")
        assertTrue(write.indexOf("fd.sync()") in 0 until write.indexOf("Files.move("))
    }

    @Test
    fun `the start sweep deletes the parts of this book's reading files and nothing else`() {
        val folder = checkNotNull(out.parentFile)
        val parts = listOf(".nuqta.part", ".layercheck.part").map { File(out.path + it) }
        val kept = listOf(out, File(out.path + ".nuqta"), File(out.path + ".page"), File(folder, out.name + "123.new"), File(folder, "4567-${PdfText.LAYER}.json.gz.nuqta.part"),
            // The main process writes these, maybe while `:reading` starts the same book.
            File(out.path + ".book.part"), File(out.path + ".stopped.part"),
        )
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

    @Test
    fun `an entry in flight is cleared with no count when its page is no longer unread, and kept while it is`() {
        val state = NuqtaState(NuqtaState.InFlight(2, 1L), readTries = 1, pages = mapOf(2 to NuqtaState.PageCounts(stops = 1)))
        assertEquals(state, state.atStart { it == 2 })
        assertEquals(state.copy(inFlight = null), state.atStart { false })
        assertEquals(NuqtaState(readTries = 1), NuqtaState(readTries = 1).atStart { false })
    }

    @Test
    fun `a read's start clears the entry by the pages on disk, and the marker's delete leaves the state file`() {
        val filesDir = ApplicationProvider.getApplicationContext<Context>().filesDir
        val state = NuqtaState(NuqtaState.InFlight(2, 1L), readTries = 1, pages = mapOf(2 to NuqtaState.PageCounts(stops = 1)))
        val fresh = File(filesDir, "shelf/text/5a01-${PdfText.LAYER}.json.gz").also { it.parentFile?.mkdirs() }
        StateFiles.write(StateFiles.nuqta(fresh), NuqtaState.serializer(), state)
        readPdf("kinds", fresh, 0)
        // No page was on disk at the start, so page 2 was unread then.
        assertEquals(state, StateFiles.read(StateFiles.nuqta(fresh), NuqtaState.serializer()))
        File(fresh.path + ".page").writeText("1 ocr")
        // No write makes or moves this part in a read without the models: only the start's sweep deletes it.
        File(fresh.path + ".layercheck.part").writeText("{")
        readPdf("kinds", fresh, 0)
        assertFalse(File(fresh.path + ".page").exists())
        assertFalse(File(fresh.path + ".layercheck.part").exists())
        assertEquals(state.copy(inFlight = null), StateFiles.read(StateFiles.nuqta(fresh), NuqtaState.serializer()))
    }

    @Test
    fun `an entry on a page that still waits survives a start whose OCR did not load, with no count`() {
        val filesDir = ApplicationProvider.getApplicationContext<Context>().filesDir
        val fresh = File(filesDir, "shelf/text/5a02-${PdfText.LAYER}.json.gz").also { it.parentFile?.mkdirs() }
        // Without the models, kinds.pdf's picture page is stored waiting for OCR.
        readPdf("kinds", fresh, 0)
        assertTrue(Ocr.waits(ReadingService.cached(fresh).single { it.page == 1 }, models = true))
        val state = NuqtaState(NuqtaState.InFlight(1, 1L), readTries = 1, pages = mapOf(1 to NuqtaState.PageCounts(kills = 1)))
        StateFiles.write(StateFiles.nuqta(fresh), NuqtaState.serializer(), state)
        readPdf("kinds", fresh, 0)
        assertEquals(state, StateFiles.read(StateFiles.nuqta(fresh), NuqtaState.serializer()))
        val failing = Robolectric.buildService(ReadingService::class.java).create().get().apply { nets = { throw IOException("no nets") } }
        readPdf("kinds", fresh, 0, service = failing, models = File(filesDir, "shelf/ocr-models"))
        assertEquals(state, StateFiles.read(StateFiles.nuqta(fresh), NuqtaState.serializer()))
    }
}
