package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Design F's layer name `ocr:<models>:<extractor>:<rule>:<fold>`: Nuqta's model and projector short SHA-256s when its
 * set reads the page, PP's name otherwise (DEVICE, NO_SET), so a newly pinned set names its pages apart.
 */
class LayerNameTest {
    private val arabic = OcrModels.arabicSpecs("https://github.com/someone/kjb/releases/download/v4.7.0")

    @Test
    fun `with the Arabic set the name holds both files' short SHA-256s`() {
        assertEquals("ocr:pp5+nq-e68f6da1-ca24aaf3:pdfbox-2.0.27.0:r2:f1", Ocr.layer(arabic))
    }

    @Test
    fun `without the set, or where Nuqta cannot run, pages keep PP's name`() {
        assertEquals(Ocr.LAYER, Ocr.layer(null))
        assertEquals(Ocr.LAYER, Ocr.layer(arabic.takeIf { OcrModels.canRun(supported = false, totalMem = OcrModels.RAM_FLOOR) }))
        assertEquals(Ocr.LAYER, Ocr.layer(arabic.takeIf { OcrModels.canRun(supported = true, totalMem = OcrModels.RAM_FLOOR - 1) }))
    }

    @Test
    fun `a newly pinned model or projector changes the name`() {
        val model = listOf(arabic[0].copy(sha256 = "0".repeat(64)), arabic[1])
        val projector = listOf(arabic[0], arabic[1].copy(sha256 = "1".repeat(64)))
        assertEquals(3, listOf(arabic, model, projector).map(Ocr::layer).toSet().size)
    }
}
