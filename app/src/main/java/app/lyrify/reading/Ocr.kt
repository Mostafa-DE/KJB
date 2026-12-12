package app.lyrify.reading

import app.lyrify.models.Download
import app.lyrify.models.ModelSpec
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/** Design 6: KJB's OCR of one page (S3 red: the steps are not written yet). */
internal object Ocr {
    const val LAYER: String = "ocr:pp5:pdfbox-2.0.27.0:r1:f1"
    const val PAGE_NANOS: Long = 20_000_000_000L
    const val RENDER_SIDE = 1920
    const val IMPERFECT = 0.85f

    interface Nets {
        val chars: List<List<String>>

        fun detect(x: FloatArray, height: Int, width: Int): FloatArray

        fun recognize(which: Int, x: FloatArray, width: Int): Pair<IntArray, FloatArray>
    }

    class Rgb(val width: Int, val height: Int, val data: FloatArray)

    data class Ch(val text: String, val prob: Double, val first: Int, val last: Int)

    fun rgb(width: Int, height: Int, argb: IntArray): Rgb = Rgb(width, height, FloatArray(width * height * 3))

    fun page(nets: Nets, image: Rgb, index: Int, width: Float, height: Float, quarter: Int? = null, deadline: Long = Long.MAX_VALUE): PageText =
        PageText(index, width, height, 0, PageSource.OCR, LAYER, lines = emptyList())

    fun agrees(layer: PageText, ocr: PageText): Boolean = true

    fun detSize(h: Int, w: Int): Pair<Int, Int> = h to w

    fun decode(index: IntArray, prob: FloatArray, chars: List<String>): List<Ch> = emptyList()

    fun logical(chars: List<Ch>, rtl: Boolean): List<Ch> = chars

    fun turn(img: Rgb, quarter: Int): Rgb = img

    fun unturned(b: DoubleArray, quarter: Int, w: Double, h: Double): DoubleArray = b

    fun order(lines: List<DoubleArray>, rtl: Boolean): List<Int> = lines.indices.toList()
}

/** The ONNX nets (S3 red). */
internal class OcrNets(folder: File) : Ocr.Nets, AutoCloseable {
    override val chars: List<List<String>> = emptyList()

    override fun detect(x: FloatArray, height: Int, width: Int): FloatArray = FloatArray(0)

    override fun recognize(which: Int, x: FloatArray, width: Int): Pair<IntArray, FloatArray> = IntArray(0) to FloatArray(0)

    override fun close() = Unit

    companion object {
        fun classes(dictionary: String): List<String> = emptyList()
    }
}

/** The OCR files (S3 red). */
internal object OcrModels {
    const val DETECTOR = "PP-OCRv5_mobile_det"
    val RECOGNIZERS = listOf("arabic_PP-OCRv5_mobile_rec", "latin_PP-OCRv5_mobile_rec")
    val BYTES: Long = 0

    fun specs(base: String): List<ModelSpec> = emptyList()

    fun folder(filesDir: File): File = File(filesDir, "shelf/ocr-models")

    fun ready(folder: File, specs: List<ModelSpec>): Boolean = true

    @Suppress("UNUSED_PARAMETER")
    suspend fun download(
        folder: File,
        specs: List<ModelSpec>,
        open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
        progress: suspend (Long, Long) -> Unit = { _, _ -> },
    ): Download = Download.Done
}
