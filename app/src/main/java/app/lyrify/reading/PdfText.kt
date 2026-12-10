package app.lyrify.reading

import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.InputStream

internal object PdfText {
    const val LAYER: String = "text:pdfbox-2.0.27.0:f1"

    fun read(document: PDDocument, index: Int, layerOk: () -> Boolean, override: Override = Override.NONE): PageText =
        PageText(index, 0f, 0f, 0, PageSource.TEXT, LAYER, lines = emptyList())

    fun scanText(document: PDDocument, index: Int): String? = null

    fun open(input: InputStream, size: Long): PDDocument = PDDocument.load(input)

    enum class Refusal { LOCKED, DRM, TOO_BIG, UNREADABLE }

    class Refused(val reason: Refusal) : Exception(reason.name)

    enum class Override { NONE, SCANS, FILE }

    fun layerOk(pages: List<String>): Boolean = true
}
