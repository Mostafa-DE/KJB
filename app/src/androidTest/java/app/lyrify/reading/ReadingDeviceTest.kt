package app.lyrify.reading

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lyrify.LOG_TAG
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 5.2's device line (reader S2a): a 300-page PDF read in at most 60 s and 200 MB peak. The book is ar-amiri.pdf's three
 * pages a hundred times over, built on the phone, read the way the `:reading` service reads it.
 */
@RunWith(AndroidJUnit4::class)
class ReadingDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val book = File(context.cacheDir, "reading-device-test.pdf")

    @After
    fun cleanUp() {
        book.delete()
    }

    @Test
    fun aThreeHundredPagePdfReadsInAMinuteUnder200Mb() {
        PDFBoxResourceLoader.init(context)
        assets.open("reading/ar-amiri.pdf").use { input ->
            PDDocument.load(input).use { source ->
                PDDocument().use { pages ->
                    repeat(300) { pages.importPage(source.getPage(it % source.numberOfPages)) }
                    pages.save(book)
                }
            }
        }
        val started = SystemClock.elapsedRealtime()
        var peakKb = Debug.getPss()
        var words = 0
        book.inputStream().use { PdfText.open(it, book.length()) }.use { document ->
            for (page in 0 until document.numberOfPages) {
                words += PdfText.read(document, page, { true }).lines.sumOf { it.words.size }
                peakKb = maxOf(peakKb, Debug.getPss())
            }
        }
        val ms = SystemClock.elapsedRealtime() - started
        Log.i(LOG_TAG, "reading device test: 300 pages, $words words in $ms ms, peak ${peakKb / 1024} MB")
        assertTrue("$ms ms", ms <= 60_000)
        assertTrue("${peakKb / 1024} MB", peakKb <= 200 * 1024)
        assertTrue(words > 300 * 30)
    }
}
