package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Design F's layer name `ocr:<models>:<extractor>:<rule>:<fold>`: Nuqta's model and projector short SHA-256s when its
 * set reads the page, PP's name otherwise (DEVICE, NO_SET), so a newly pinned set names its pages apart.
 */
class LayerNameTest {
    private val arabic = OcrModels.arabic("https://github.com/someone/kjb/releases/download/v4.7.0")

    @Test
    fun `with the Arabic set the name holds both files' short SHA-256s`() {
        assertEquals("ocr:pp5+nq-e68f6da1-ca24aaf3:pdfbox-2.0.27.0:r2:f1", Ocr.layer(arabic))
    }

    @Test
    fun `without the set, pages keep PP's name`() {
        assertEquals(Ocr.LAYER, Ocr.layer(null))
    }

    @Test
    fun `a newly pinned model or projector changes the name`() {
        val model = arabic.copy(model = arabic.model.copy(sha256 = "0".repeat(64)))
        val projector = arabic.copy(projector = arabic.projector.copy(sha256 = "1".repeat(64)))
        assertEquals(3, listOf(arabic, model, projector).map(Ocr::layer).toSet().size)
    }
}
