package app.lyrify.reading

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.lyrify.BuildConfig
import app.lyrify.LOG_TAG
import app.lyrify.USER_AGENT
import app.lyrify.addon.GitHubReleases
import app.lyrify.models.Download
import app.lyrify.models.ModelDownloader
import app.lyrify.models.ModelSpec
import app.lyrify.models.ModelStore
import app.lyrify.sound.Ort
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.FloatBuffer
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.withSign

/**
 * Design 6: KJB's OCR of one page, in the `:reading` process only. The port of lyrify-bench's frozen
 * scripts/ocr/ocr.py, step for step (its docstring has the steps; OcrParityTest replays its recorded nets and must give
 * the same page): PP-OCRv5 mobile's detector, DB's boxes, orientation, the Arabic and Latin recognizers with greedy CTC,
 * each character's frames kept so its box follows it into logical order, and 6.4's reading order.
 */
internal object Ocr {
    /** 3.2's layer of a book with any page from OCR: these models and rules, PdfText's extractor, 5.3's rule r1, fold f1. */
    const val LAYER: String = "ocr:pp5:pdfbox-2.0.27.0:r1:f1"

    /**
     * The layer a page is stored under (design F): with the [nuqta] set that reads it, its model and projector short
     * SHA-256s in `<models>`; [LAYER] otherwise (DEVICE, NO_SET). S5's model holder is the first to pass a set.
     */
    fun layer(nuqta: OcrModels.NuqtaSet?): String =
        nuqta?.let { "ocr:pp5+nq-${it.model.sha256.take(8)}-${it.projector.sha256.take(8)}:pdfbox-2.0.27.0:r2:f1" } ?: LAYER

    /**
     * Design F's one copy per book: an OCR page waits only while it is stored under the text layer and the current
     * [models] are ready, never because another OCR layer read it; a [turned] page is read again where turns are taken.
     */
    fun waits(page: PageText, models: Boolean, turned: Boolean = false): Boolean =
        models && page.source == PageSource.OCR && (page.layer == PdfText.LAYER || turned)

    /** 5.4: a page that takes longer is left with no text. */
    const val PAGE_NANOS: Long = 20_000_000_000L

    /** The page as rendered for the detector (6.2 step 1: twice its 960). */
    const val RENDER_SIDE = 1920

    /** 4.4: an OCR page under this confidence shows "Text may be imperfect". */
    const val IMPERFECT = 0.85f

    private const val DET_LIMIT = 960
    private const val DET_MULTIPLE = 32
    private val DET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val DET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
    private const val THRESH = 0.3f
    private const val BOX_THRESH = 0.6
    private const val UNCLIP = 1.5
    private const val MIN_SIDE = 3.0
    private const val MAX_CANDIDATES = 1000
    private const val REC_H = 48
    private const val REC_MIN_W = 320
    private const val REC_MAX_W = 3200
    private const val SECOND_READ = 0.75
    private const val SAMPLE_LINES = 6
    private const val FLIP_MARGIN = 0.1
    private const val HOLE_FRAMES = 3
    private const val HOLE_MIN_CONF = 0.5
    private const val LAYER_CER = 0.15
    private val CONTROLS = Regex("[\u061C\u200E\u200F\u202A-\u202E\u2066-\u2069\u0640]")
    private val SPACES = Regex("\\s+")

    /** The detector and the two recognizers (Arabic 0, Latin 1), each output reduced to what the steps read. */
    interface Nets {
        /** Each recognizer's CTC classes: blank, its dictionary, a space. */
        val chars: List<List<String>>

        /** The probability map, [height] by [width], of a (1, 3, [height], [width]) input. */
        fun detect(x: FloatArray, height: Int, width: Int): FloatArray

        /** Recognizer [which]'s best class and its probability per frame, for a (1, 3, 48, [width]) input. */
        fun recognize(which: Int, x: FloatArray, width: Int): Pair<IntArray, FloatArray>
    }

    /** A page's pixels, rows of red, green and blue values 0 to 255. */
    class Rgb(val width: Int, val height: Int, val data: FloatArray)

    /** [argb] (Bitmap.getPixels' or BufferedImage.getRGB's order) as [Rgb]. */
    fun rgb(width: Int, height: Int, argb: IntArray): Rgb = Rgb(width, height, FloatArray(width * height * 3) { i -> (argb[i / 3] shr (16 - 8 * (i % 3)) and 0xFF).toFloat() })

    /**
     * Page [index], [image] as rendered, [width] by [height] points as shown: its rotation, lines in reading order and
     * their words, boxes as shares of the page shown; [quarter] turns it that many quarters clockwise before it is
     * read, with no orientation step (the reader's Rotate page, 6.2). Past [deadline] (System.nanoTime) it throws
     * TimeoutException between net runs.
     */
    fun page(nets: Nets, image: Rgb, index: Int, width: Float, height: Float, quarter: Int? = null, deadline: Long = Long.MAX_VALUE): PageText {
        var img = if (quarter != null) turn(image, quarter) else image
        var turns = quarter ?: 0
        fun recognize(nets: Nets, img: Rgb, box: Box, which: Int, flipped: Boolean): Read {
            if (System.nanoTime() > deadline) throw TimeoutException("page ${index + 1}")
            return this@Ocr.recognize(nets, img, box, which, flipped)
        }
        fun detected() = detSize(img.height, img.width).let { (rh, rw) -> boxes(nets.detect(detInput(img), rh, rw), img.height, img.width) }
        var found = detected()
        if (quarter == null && found.count { abs(it.angle) > Math.PI / 4 } * 2 > found.size) {
            turns = 1
            img = turn(img, 1)
            found = detected()
        }
        found = found.map(::upright)
        val largest = found.indices.sortedBy { -found[it].w * found[it].h }.take(SAMPLE_LINES)
        var reads = HashMap<Triple<Int, Boolean, Int>, Read>()
        // The page turned by the person is read as turned: no flip.
        for (i in largest) for (flipped in if (quarter == null) listOf(false, true) else listOf(false)) for (which in 0..1) reads[Triple(i, flipped, which)] = recognize(nets, img, found[i], which, flipped)
        fun meanBest(flipped: Boolean): Double = sum(largest.map { i -> max(reads.getValue(Triple(i, flipped, 0)).conf, reads.getValue(Triple(i, flipped, 1)).conf) }) / max(largest.size, 1)
        // Upside down only when clearly surer: a hard upright page (dense vowel marks) reads about as badly both ways.
        if (quarter == null && largest.isNotEmpty() && meanBest(true) > meanBest(false) + FLIP_MARGIN) {
            turns += 2
            val (w, h) = img.width to img.height
            img = turn(img, 2)
            found = found.map { it.turned(w.toDouble(), h.toDouble()) }
            reads = HashMap(reads.mapKeys { (key, _) -> Triple(key.first, !key.second, key.third) })
        }
        val first = if (largest.isEmpty() || sum(largest.map { reads.getValue(Triple(it, false, 0)).conf }) >= sum(largest.map { reads.getValue(Triple(it, false, 1)).conf })) 0 else 1
        val lines = found.mapIndexedNotNull { i, box ->
            var read = reads[Triple(i, false, first)] ?: recognize(nets, img, box, first, false)
            if (read.conf < SECOND_READ) {
                val other = reads[Triple(i, false, 1 - first)] ?: recognize(nets, img, box, 1 - first, false)
                if (other.conf > read.conf) read = other
            }
            if (read.which == 0) read = filled(nets, img, box, read)
            if (read.chars.isNotEmpty()) box to read else null
        }
        val (r, l) = lines.fold(0 to 0) { (r, l), (_, read) -> strong(read.chars.joinToString("") { it.text }).let { (rr, ll) -> r + rr to l + ll } }
        val rtl = r > 0 && r >= l
        val w = img.width.toDouble()
        val h = img.height.toDouble()
        val shown = { b: DoubleArray -> unturned(b, turns % 4, w, h).let { TextBox((it[0] / image.width).toFloat(), (it[1] / image.height).toFloat(), (it[2] / image.width).toFloat(), (it[3] / image.height).toFloat()) } }
        val confs = mutableListOf<Double>()
        val out = order(lines.map { it.first.bounds() }, rtl).mapNotNull { k ->
            val (box, read) = lines[k]
            val (lr, ll) = strong(read.chars.joinToString("") { it.text })
            val lineRtl = if ((if (rtl) lr else ll) > 0 || lr + ll == 0) rtl else !rtl
            val stride = read.width.toDouble() / read.frames
            val words = mutableListOf<Word>()
            var current = mutableListOf<Ch>()
            for (c in logical(read.chars, lineRtl) + Ch(" ", 0.0, 0, 0)) {
                if (c.text != " ") {
                    current += c
                    continue
                }
                if (current.isNotEmpty()) {
                    val u0 = current.minOf { it.first } * stride * box.w / read.used
                    val u1 = (current.maxOf { it.last } + 1) * stride * box.w / read.used
                    val conf = sum(current.map { it.prob }) / current.size
                    confs += conf
                    words += Word(PdfText.folded(current.joinToString("") { it.text }), shown(box.bounds(max(u0, 0.0), min(u1, box.w))), 0, conf.toFloat())
                }
                current = mutableListOf()
            }
            if (words.isEmpty()) return@mapNotNull null
            val levels = bidiLevels(words.map { bidiClass(it.text) }, lineRtl)
            TextLine(if (lineRtl) TextDir.RTL else TextDir.LTR, shown(box.bounds()), words.mapIndexed { i, word -> word.copy(level = levels[i]) })
        }
        confs.sort()
        return PageText(index, width, height, turns % 4 * 90, PageSource.OCR, LAYER, confs.getOrNull(confs.size / 2)?.toFloat(), out)
    }

    /**
     * 5.3's OCR half of the layer check on one page: the file's [layer] agrees with KJB's [ocr] within CER 15% (6.5's
     * normalised text), and none of its lines is reversed (its CER to the nearest OCR line falls by more than half when
     * reversed), as lyrify-bench's score.py measures them.
     */
    fun agrees(layer: PageText, ocr: PageText): Boolean {
        fun texts(page: PageText) = page.lines.map { line -> normal(line.words.joinToString(" ") { it.text }) }
        fun cer(text: String, truth: String) = distance(text, truth).toDouble() / max(truth.length, 1)
        val read = texts(ocr)
        val file = texts(layer)
        if (cer(normal(file.joinToString("\n")), normal(read.joinToString("\n"))) > LAYER_CER) return false
        return read.isEmpty() || file.none { text ->
            val near = read.minOf { cer(text, it) }
            near > 0 && read.minOf { cer(text.reversed(), it) } < near / 2
        }
    }

    /** 6.5's text for CER: NFKC, bidi controls and tatweel removed, spaces collapsed. */
    private fun normal(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).replace(CONTROLS, "").replace(SPACES, " ").trim()

    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val current = IntArray(b.length + 1).also { it[0] = i + 1 }
            for (j in b.indices) current[j + 1] = minOf(previous[j + 1] + 1, current[j] + 1, previous[j] + if (a[i] == b[j]) 0 else 1)
            previous = current
        }
        return previous[b.length]
    }

    /** Paddle's rule for this detector (PaddleX 3.8.0 DetResizeForTest, limit_type max, longer side at most 960): height and width of its input. */
    fun detSize(h: Int, w: Int): Pair<Int, Int> {
        val ratio = if (max(h, w) > DET_LIMIT) DET_LIMIT.toDouble() / max(h, w) else 1.0
        fun side(n: Int) = max((Math.rint((n * ratio).toInt().toDouble() / DET_MULTIPLE) * DET_MULTIPLE).toInt(), DET_MULTIPLE)
        return side(h) to side(w)
    }

    /** The detector's input: [img] resized by [detSize], BGR, ImageNet's mean and deviation, channels first. */
    fun detInput(img: Rgb): FloatArray {
        val (rh, rw) = detSize(img.height, img.width)
        val x = FloatArray(3 * rh * rw)
        val pixel = FloatArray(3)
        for (y in 0 until rh) {
            val sy = (y + 0.5) * (img.height.toDouble() / rh) - 0.5
            for (xx in 0 until rw) {
                sample(img, (xx + 0.5) * (img.width.toDouble() / rw) - 0.5, sy, pixel)
                for (c in 0..2) x[c * rh * rw + y * rw + xx] = (pixel[2 - c] / 255f - DET_MEAN[c]) / DET_STD[c]
            }
        }
        return x
    }

    /** A bilinear sample of [img] at pixel-index coordinates, edges repeated, into [into] (as ocr.py's sample: float64, then float32). */
    private fun sample(img: Rgb, sx: Double, sy: Double, into: FloatArray) {
        val xs = sx.coerceIn(0.0, img.width - 1.0)
        val ys = sy.coerceIn(0.0, img.height - 1.0)
        val x0 = floor(xs).toInt()
        val y0 = floor(ys).toInt()
        val x1 = min(x0 + 1, img.width - 1)
        val y1 = min(y0 + 1, img.height - 1)
        val fx = xs - x0
        val fy = ys - y0
        for (c in 0..2) {
            val p00 = img.data[(y0 * img.width + x0) * 3 + c].toDouble()
            val p01 = img.data[(y0 * img.width + x1) * 3 + c].toDouble()
            val p10 = img.data[(y1 * img.width + x0) * 3 + c].toDouble()
            val p11 = img.data[(y1 * img.width + x1) * 3 + c].toDouble()
            into[c] = ((p00 * (1 - fx) + p01 * fx) * (1 - fy) + (p10 * (1 - fx) + p11 * fx) * fy).toFloat()
        }
    }

    /** 8-connected components of the map above [THRESH], each its runs (row, first, last), in raster order of their first pixel. */
    private fun components(map: FloatArray, h: Int, w: Int): List<List<IntArray>> {
        var parent = IntArray(1024)
        var labels = 0
        fun find(start: Int): Int {
            var a = start
            while (parent[a] != a) {
                parent[a] = parent[parent[a]]
                a = parent[a]
            }
            return a
        }
        val runs = mutableListOf<IntArray>()
        var previous = listOf<IntArray>()
        for (y in 0 until h) {
            val current = mutableListOf<IntArray>()
            var x = 0
            while (x < w) {
                if (map[y * w + x] <= THRESH) {
                    x++
                    continue
                }
                val a = x
                while (x < w && map[y * w + x] > THRESH) x++
                val b = x - 1
                if (labels == parent.size) parent = parent.copyOf(labels * 2)
                val label = labels++
                parent[label] = label
                for (p in previous) {
                    if (p[0] <= b + 1 && p[1] >= a - 1) {
                        val ra = find(label)
                        val rb = find(p[2])
                        if (ra != rb) parent[max(ra, rb)] = min(ra, rb)
                    }
                }
                current += intArrayOf(a, b, label)
                runs += intArrayOf(y, a, b, label)
            }
            previous = current
        }
        val groups = sortedMapOf<Int, MutableList<IntArray>>()
        for (run in runs) groups.getOrPut(find(run[3])) { mutableListOf() } += intArrayOf(run[0], run[1], run[2])
        return groups.values.toList()
    }

    /** A rotated rectangle in page pixels: centre, width along [angle], height across it. */
    class Box(val cx: Double, val cy: Double, val w: Double, val h: Double, val angle: Double) {
        /** Its corners, or those of the part from [u0] to [u1] along its width. */
        fun corners(u0: Double = 0.0, u1: Double = w): List<Pair<Double, Double>> {
            val c = cos(angle)
            val s = sin(angle)
            val a = u0 - w / 2
            val b = u1 - w / 2
            return listOf(a to -h / 2, b to -h / 2, b to h / 2, a to h / 2).map { (u, v) -> cx + u * c - v * s to cy + u * s + v * c }
        }

        /** Left, top, right and bottom of [corners]. */
        fun bounds(u0: Double = 0.0, u1: Double = w): DoubleArray = corners(u0, u1).let { p ->
            doubleArrayOf(p.minOf { it.first }, p.minOf { it.second }, p.maxOf { it.first }, p.maxOf { it.second })
        }

        fun turned(pageW: Double, pageH: Double): Box = Box(pageW - cx, pageH - cy, w, h, angle)
    }

    /** DB's boxes on the probability [map] ([map]'s size is [detSize]'s), in the pixels of a page [pageH] by [pageW]. */
    fun boxes(map: FloatArray, pageH: Int, pageW: Int): List<Box> {
        val (mh, mw) = detSize(pageH, pageW)
        val sx = pageW.toDouble() / mw
        val sy = pageH.toDouble() / mh
        return components(map, mh, mw).take(MAX_CANDIDATES).mapNotNull { runs ->
            var n = 0L
            var sumX = 0L
            var sumY = 0L
            var sxx = 0L
            var syy = 0L
            var sxy = 0L
            for ((y, a, b) in runs) {
                val k = (b - a + 1).toLong()
                val s1 = (a + b).toLong() * k / 2
                val s2 = (b.toLong() * (b + 1) * (2L * b + 1) - (a - 1L) * a * (2L * a - 1)) / 6
                n += k
                sumX += s1
                sumY += y * k
                sxx += s2
                syy += y.toLong() * y * k
                sxy += y * s1
            }
            val mx = sumX.toDouble() / n
            val my = sumY.toDouble() / n
            val cxx = sxx.toDouble() / n - mx * mx
            val cyy = syy.toDouble() / n - my * my
            val cxy = sxy.toDouble() / n - mx * my
            val angle = 0.5 * atan2(2 * cxy, cxx - cyy)
            val c = cos(angle)
            val s = sin(angle)
            var u0 = Double.POSITIVE_INFINITY
            var u1 = Double.NEGATIVE_INFINITY
            var v0 = Double.POSITIVE_INFINITY
            var v1 = Double.NEGATIVE_INFINITY
            for ((y, a, b) in runs) {
                for (x in intArrayOf(a, b)) {
                    val u = (x + 0.5) * c + (y + 0.5) * s
                    val v = -(x + 0.5) * s + (y + 0.5) * c
                    u0 = min(u0, u)
                    u1 = max(u1, u)
                    v0 = min(v0, v)
                    v1 = max(v1, v)
                }
            }
            u0 -= 0.5
            u1 += 0.5
            v0 -= 0.5
            v1 += 0.5
            var w = u1 - u0
            var h = v1 - v0
            if (min(w, h) < MIN_SIDE) return@mapNotNull null
            val cu = (u0 + u1) / 2
            val cv = (v0 + v1) / 2
            val cx = cu * c - cv * s
            val cy = cu * s + cv * c
            if (score(map, mh, mw, cx, cy, w, h, c, s) < BOX_THRESH) return@mapNotNull null
            val d = w * h * UNCLIP / (2 * (w + h))
            w += 2 * d
            h += 2 * d
            if (min(w, h) < MIN_SIDE + 2) return@mapNotNull null
            // The map's pixels to the page's: the axes scale apart, so the rectangle's sides are scaled as vectors.
            Box(cx * sx, cy * sy, w * hypot(c * sx, s * sy), h * hypot(s * sx, c * sy), atan2(s * sy, c * sx))
        }
    }

    /** The mean probability of the map's pixels whose centres lie inside the rectangle. */
    private fun score(map: FloatArray, mh: Int, mw: Int, cx: Double, cy: Double, w: Double, h: Double, c: Double, s: Double): Double {
        val hw = (abs(w * c) + abs(h * s)) / 2
        val hh = (abs(w * s) + abs(h * c)) / 2
        val x0 = max(floor(cx - hw).toInt(), 0)
        val x1 = min(ceil(cx + hw).toInt(), mw - 1)
        val y0 = max(floor(cy - hh).toInt(), 0)
        val y1 = min(ceil(cy + hh).toInt(), mh - 1)
        var sum = 0.0
        var count = 0
        for (y in y0..y1) {
            for (x in x0..x1) {
                val px = x + 0.5 - cx
                val py = y + 0.5 - cy
                if (abs(px * c + py * s) <= w / 2 && abs(-px * s + py * c) <= h / 2) {
                    sum += map[y * mw + x]
                    count++
                }
            }
        }
        return if (count > 0) sum / count else 0.0
    }

    /** A box read along its longer side, left to right: a component nearer upright is read turned a quarter. */
    private fun upright(box: Box): Box =
        if (abs(box.angle) > Math.PI / 4) Box(box.cx, box.cy, box.h, box.w, box.angle - (Math.PI / 2).withSign(box.angle)) else box

    /** The recognizer's input width and the part of it the crop fills (Paddle's resize rule, at most [REC_MAX_W]). */
    private fun recWidths(box: Box): Pair<Int, Int> {
        val ratio = box.w / box.h
        val width = (REC_H * max(REC_MIN_W.toDouble() / REC_H, ratio)).toInt()
        if (width > REC_MAX_W) return REC_MAX_W to REC_MAX_W
        return width to min(width, ceil(REC_H * ratio).toInt())
    }

    /** The box sampled straight into the recognizer's input: 48 rows, the crop's own width, zeros after it; BGR, (v/255 - 0.5)/0.5. */
    fun recInput(img: Rgb, box: Box, flipped: Boolean): Triple<FloatArray, Int, Int> {
        val (width, used) = recWidths(box)
        val angle = box.angle + if (flipped) Math.PI else 0.0
        val c = cos(angle)
        val s = sin(angle)
        val x = FloatArray(3 * REC_H * width)
        val pixel = FloatArray(3)
        for (row in 0 until REC_H) {
            val v = (row + 0.5) * (box.h / REC_H) - box.h / 2
            for (col in 0 until used) {
                val u = (col + 0.5) * (box.w / used) - box.w / 2
                sample(img, box.cx + u * c - v * s - 0.5, box.cy + u * s + v * c - 0.5, pixel)
                for (ch in 0..2) x[ch * REC_H * width + row * width + col] = (pixel[2 - ch] / 255f - 0.5f) / 0.5f
            }
        }
        return Triple(x, width, used)
    }

    /** A recognized character in visual order: its text, probability, and first and last frames. */
    data class Ch(val text: String, val prob: Double, val first: Int, val last: Int)

    /** A line read by recognizer [which]: its characters in visual order, its input's [width], the part [used], and its frames. */
    class Read(val which: Int, val chars: List<Ch>, val width: Int, val used: Int, val frames: Int) {
        /** The mean probability of its characters other than spaces: a recognizer reading another script often gives spaces alone, and surely. */
        val conf: Double get() = chars.filter { it.text != " " }.let { kept -> if (kept.isEmpty()) 0.0 else sum(kept.map { it.prob }) / kept.size }
    }

    /** Greedy CTC: each run of one class but the blank is a character, with its first frame's probability. */
    fun decode(index: IntArray, prob: FloatArray, chars: List<String>): List<Ch> {
        val out = mutableListOf<Ch>()
        var t = 0
        while (t < index.size) {
            var e = t
            while (e + 1 < index.size && index[e + 1] == index[t]) e++
            if (index[t] != 0) out += Ch(chars[index[t]], prob[t].toDouble(), t, e)
            t = e + 1
        }
        return out
    }

    private fun recognize(nets: Nets, img: Rgb, box: Box, which: Int, flipped: Boolean): Read {
        val (x, width, used) = recInput(img, box, flipped)
        val (index, prob) = nets.recognize(which, x, width)
        return Read(which, decode(index, prob, nets.chars[which]), width, used, index.size)
    }

    private fun arabic(text: String): Boolean = bidiClass(text) == BidiClass.AL

    /**
     * 6.3's mixed lines: the Arabic recognizer drops most Latin words and digits although its dictionary holds them, so
     * each run of at least [HOLE_FRAMES] frames between Arabic letters (or the line's ends) is read again with the Latin
     * recognizer, whose reading replaces the run's when it holds a letter or digit and is surer.
     */
    private fun filled(nets: Nets, img: Rgb, box: Box, read: Read): Read {
        val stride = read.width.toDouble() / read.frames
        val last = ceil(read.used / stride).toInt() - 1
        val edges = listOf(-1) + read.chars.filter { arabic(it.text) }.flatMap { listOf(it.first, it.last) } + (last + 1)
        var out = read.chars
        for (k in edges.indices step 2) {
            val f0 = edges[k] + 1
            val f1 = edges[k + 1] - 1
            if (f1 - f0 + 1 < HOLE_FRAMES) continue
            val unit = stride * box.w / read.used
            val u0 = f0 * unit
            val u1 = min((f1 + 1) * unit, box.w)
            // A run past the line's last frame (marks in the padding) has nothing of the page to read.
            if (u1 <= u0) continue
            val c = cos(box.angle)
            val s = sin(box.angle)
            val mid = (u0 + u1) / 2 - box.w / 2
            val part = Box(box.cx + mid * c, box.cy + mid * s, u1 - u0, box.h, box.angle)
            val other = recognize(nets, img, part, 1, false)
            val kept = out.filter { f0 <= it.first && it.last <= f1 }
            val mean = if (kept.isEmpty()) 0.0 else sum(kept.map { it.prob }) / kept.size
            if (other.conf < HOLE_MIN_CONF || other.conf <= mean || other.chars.none { ch -> ch.text.any(Char::isLetterOrDigit) }) continue
            val subUnit = (other.width.toDouble() / other.frames) * part.w / other.used
            val moved = other.chars.map { Ch(it.text, it.prob, f0 + (it.first * subUnit / unit).toInt(), f0 + ((it.last + 1) * subUnit / unit).toInt() - 1) }
            out = (out.filterNot { f0 <= it.first && it.last <= f1 } + Ch(" ", 1.0, f0, f0) + moved + Ch(" ", 1.0, f1, f1)).sortedWith(compareBy({ it.first }, { it.last }))
        }
        return Read(read.which, out, read.width, read.used, read.frames)
    }

    /**
     * The recognizer's visual characters in logical order (6.2 step 4): levels from the approximate logical order (the
     * visual one reversed on an RTL line), then, the inverse of UAX #9's L2, runs at each level and above reversed from
     * the lowest odd level up. Each character keeps its frames.
     */
    fun logical(chars: List<Ch>, rtl: Boolean): List<Ch> {
        val approx = if (rtl) chars.reversed() else chars
        val levels = bidiLevels(approx.map { bidiClass(it.text) }, rtl)
        val items = approx.indices.map { levels[it] to approx[it] }.let { if (rtl) it.reversed() else it }.toMutableList()
        for (level in 1..(levels.maxOrNull() ?: 0)) {
            var i = 0
            while (i < items.size) {
                if (items[i].first < level) {
                    i++
                    continue
                }
                var j = i
                while (j < items.size && items[j].first >= level) j++
                items.subList(i, j).reverse()
                i = j
            }
        }
        return items.map { it.second }
    }

    /** Python's sum of floats (3.12 and later, Neumaier's compensated sum), so ocr.py's near ties fall the same way. */
    private fun sum(values: List<Double>): Double {
        var total = 0.0
        var c = 0.0
        for (x in values) {
            val t = total + x
            c += if (abs(total) >= abs(x)) total - t + x else x - t + total
            total = t
        }
        return if (c != 0.0 && c.isFinite()) total + c else total
    }

    /** Right-to-left and left-to-right strong letters of [text]. */
    private fun strong(text: String): Pair<Int, Int> {
        val classes = text.map { bidiClass(it.toString()) }
        return classes.count { it == BidiClass.R || it == BidiClass.AL } to classes.count { it == BidiClass.L }
    }

    /** [img] turned clockwise by [quarter] quarters. */
    fun turn(img: Rgb, quarter: Int): Rgb {
        val (w, h) = img.width to img.height
        val sideways = quarter % 2 == 1
        val out = Rgb(if (sideways) h else w, if (sideways) w else h, FloatArray(img.data.size))
        for (y in 0 until out.height) {
            for (x in 0 until out.width) {
                val from = when (quarter % 4) {
                    1 -> (h - 1 - x) * w + y
                    2 -> (h - 1 - y) * w + (w - 1 - x)
                    3 -> x * w + (w - 1 - y)
                    else -> y * w + x
                }
                System.arraycopy(img.data, from * 3, out.data, (y * out.width + x) * 3, 3)
            }
        }
        return out
    }

    /** A box (left, top, right, bottom) in the page turned clockwise by [quarter] quarters ([w] by [h], as turned) back in the page as stored. */
    fun unturned(b: DoubleArray, quarter: Int, w: Double, h: Double): DoubleArray = when (quarter) {
        1 -> doubleArrayOf(b[1], w - b[2], b[3], w - b[0])
        2 -> doubleArrayOf(w - b[2], h - b[3], w - b[0], h - b[1])
        3 -> doubleArrayOf(h - b[3], b[0], h - b[1], b[2])
        else -> b
    }

    /**
     * 6.4 over line boxes (left, top, right, bottom): rows, gutters, columns right to left on an RTL page, a line across
     * a gutter ends the block above. The lines' indices in reading order.
     */
    fun order(lines: List<DoubleArray>, rtl: Boolean): List<Int> {
        if (lines.isEmpty()) return emptyList()
        fun middle(i: Int) = (lines[i][1] + lines[i][3]) / 2
        val grouped = mutableListOf<MutableList<Int>>()
        for (i in lines.indices.sortedWith(compareBy({ middle(it) }, { lines[it][0] }))) {
            val row = grouped.lastOrNull()
            if (row != null) {
                val first = lines[row[0]]
                if (abs(middle(i) - (first[1] + first[3]) / 2) <= 0.5 * max(lines[i][3] - lines[i][1], first[3] - first[1])) {
                    row += i
                    continue
                }
            }
            grouped += mutableListOf(i)
        }
        val rows = grouped.map { row -> row.sortedBy { if (rtl) -lines[it][0] else lines[it][0] } }
        val gutters = mutableListOf<Pair<Int, Int>>()
        if (rows.size >= 3) {
            val size = rows.map { lines[it[0]][3] - lines[it[0]][1] }.sorted()[rows.size / 2]
            val left = floor(lines.minOf { it[0] }).toInt()
            val cover = IntArray(ceil(lines.maxOf { it[2] }).toInt() - left + 2)
            for (row in rows) {
                val seen = BooleanArray(cover.size)
                for (i in row) for (x in floor(lines[i][0]).toInt() - left..min(ceil(lines[i][2]).toInt() - left, cover.size - 1)) seen[x] = true
                for (x in cover.indices) if (seen[x]) cover[x]++
            }
            val top = middle(rows.first()[0])
            val bottom = middle(rows.last()[0])
            var b = 0
            while (b < cover.size) {
                if (cover[b] > rows.size / 10) {
                    b++
                    continue
                }
                var c = b
                while (c < cover.size && cover[c] <= rows.size / 10) c++
                val low = left + b
                val high = left + c
                val split = rows.filter { row -> row.any { lines[it][2] <= low + 1 } && row.any { lines[it][0] >= high - 1 } }
                if (high - low >= size && b > 0 && c < cover.size && split.size >= 3 && middle(split.last()[0]) - middle(split.first()[0]) >= 0.6 * (bottom - top)) {
                    gutters += low to high
                }
                b = c
            }
        }
        val ordered = mutableListOf<Int>()
        val block = mutableListOf<Pair<Int, Int>>()
        fun flush() {
            block.map { it.first }.distinct().sorted().let { if (rtl) it.reversed() else it }.forEach { column -> ordered += block.filter { it.first == column }.map { it.second } }
            block.clear()
        }
        for (row in rows) {
            if (gutters.isEmpty() || row.any { i -> gutters.any { g -> lines[i][0] < g.first && lines[i][2] > g.second } }) {
                flush()
                ordered += row
                continue
            }
            for (i in row) {
                val centre = (lines[i][0] + lines[i][2]) / 2
                block += gutters.count { centre > it.second } to i
            }
        }
        flush()
        return ordered
    }
}

/** The three ONNX files and both recognizers' dictionaries through KJB's ONNX Runtime ([Ort]), on the CPU, in `:reading`. */
internal class OcrNets(folder: File) : Ocr.Nets, AutoCloseable {
    private val det: OrtSession
    private val recs: List<OrtSession>
    override val chars: List<List<String>> = OcrModels.RECOGNIZERS.map { classes(File(folder, "$it.txt").readText()) }

    init {
        val opened = mutableListOf<OrtSession>()
        try {
            Ort.cpuSessionOptions(THREADS).use { options ->
                opened += Ort.env.createSession(File(folder, "${OcrModels.DETECTOR}.onnx").path, options)
                OcrModels.RECOGNIZERS.forEach { opened += Ort.env.createSession(File(folder, "$it.onnx").path, options) }
            }
        } catch (e: Exception) {
            opened.forEach { runCatching { it.close() } }
            throw e
        }
        det = opened[0]
        recs = opened.drop(1)
    }

    override fun detect(x: FloatArray, height: Int, width: Int): FloatArray =
        OnnxTensor.createTensor(Ort.env, FloatBuffer.wrap(x), longArrayOf(1, 3, height.toLong(), width.toLong())).use { input ->
            det.run(mapOf(det.inputNames.first() to input)).use { (it[0].value as Array<Array<Array<FloatArray>>>)[0][0].let { rows -> FloatArray(height * width) { i -> rows[i / width][i % width] } } }
        }

    override fun recognize(which: Int, x: FloatArray, width: Int): Pair<IntArray, FloatArray> {
        val session = recs[which]
        return OnnxTensor.createTensor(Ort.env, FloatBuffer.wrap(x), longArrayOf(1, 3, 48, width.toLong())).use { input ->
            session.run(mapOf(session.inputNames.first() to input)).use { result ->
                val frames = (result[0].value as Array<Array<FloatArray>>)[0]
                val index = IntArray(frames.size)
                val prob = FloatArray(frames.size)
                frames.forEachIndexed { t, p ->
                    var best = 0
                    for (k in p.indices) if (p[k] > p[best]) best = k
                    index[t] = best
                    prob[t] = p[best]
                }
                index to prob
            }
        }
    }

    override fun close() {
        det.close()
        recs.forEach { it.close() }
    }

    companion object {
        /** `:reading` runs one page at a time beside the reader: two threads, as ocr.py's. */
        private const val THREADS = 2

        /** CTC's classes from a dictionary file (one character a line): blank, the dictionary, then a space (Paddle's use_space_char). */
        fun classes(dictionary: String): List<String> = listOf("<blank>") + dictionary.removeSuffix("\n").split('\n') + " "
    }
}

/**
 * The OCR files KJB downloads on first need (6.1), about 21 MB: PP-OCRv5 mobile's detector and its Arabic and Latin
 * recognizers (PaddlePaddle, Apache-2.0) converted to ONNX by lyrify-bench's scripts/ocr/convert.sh, and each
 * recognizer's dictionary from its inference.yml, attached to KJB's GitHub release; as [app.lyrify.sound.SoundModels].
 */
internal object OcrModels {
    const val DETECTOR = "PP-OCRv5_mobile_det"
    val RECOGNIZERS = listOf("arabic_PP-OCRv5_mobile_rec", "latin_PP-OCRv5_mobile_rec")

    /** Each file, its size and SHA-256. */
    private val FILES: List<Triple<String, Long, String>> = listOf(
        Triple("$DETECTOR.onnx", 4_766_440, "6bdf743af375b13fbbeeb47a91a40063af5bfb7a7f197f6df8cb990dc827e5d6"),
        Triple("${RECOGNIZERS[0]}.onnx", 8_001_229, "f31fc20d7437a026e389a264324f344a7ffc677beccb5947f133fe6bf4544d64"),
        Triple("${RECOGNIZERS[0]}.txt", 2_369, "7f92f7dbb9b75a4787a83bfb4f6d14a8ab515525130c9d40a9036f61cf6999e9"),
        Triple("${RECOGNIZERS[1]}.onnx", 8_044_305, "46449fd0606cd07d856744703211ea6826e4642d4c803d91167c53cde01d3b94"),
        Triple("${RECOGNIZERS[1]}.txt", 2_616, "ccbcc45730b3fbbd9050c5bc74db6a99067141ef1035e3d14889a84a6b9b1aff"),
    )

    /** Their total, for "Download 21 MB to read scanned pages?". */
    val BYTES: Long = FILES.sumOf { it.second }

    /** Nuqta's Arabic set (design C, MEASURED in models-eval/SHA256SUMS): the model and its vision projector, about 765 MB. */
    private val ARABIC: List<Triple<String, Long, String>> = listOf(
        Triple("nuqta-ocr-0.8b-Q4_K_M.gguf", 559_595_520, "e68f6da1531330fa499e30f4b8d240936299ee6e1e2865dd01aa8ec482960f07"),
        Triple("nuqta-ocr-0.8b-mmproj-f16.gguf", 204_986_688, "ca24aaf3a572147676411ba661f754eeadb66aa1daf8d133dc001e556370ed41"),
    )

    /** Its total, for "Download 765 MB to read Arabic scans?". */
    val ARABIC_BYTES: Long = ARABIC.sumOf { it.second }

    /** The files in the release folder [base] (BuildConfig.OCR_MODELS_URL, app/build.gradle.kts). */
    fun specs(base: String): List<ModelSpec> = FILES.map { (name, bytes, sha256) -> ModelSpec(name, "${base.trimEnd('/')}/$name", sha256, bytes) }

    /** Design C's Arabic set: Nuqta's [model] and its [projector] (mmproj), downloaded and removed as [specs]. */
    data class NuqtaSet(val model: ModelSpec, val projector: ModelSpec) {
        val specs: List<ModelSpec> get() = listOf(model, projector)
    }

    /** The Arabic set's files in the same release folder, attached under their own names as the PP files are. */
    fun arabic(base: String): NuqtaSet =
        ARABIC.map { (name, bytes, sha256) -> ModelSpec(name, "${base.trimEnd('/')}/$name", sha256, bytes) }.let { (model, projector) -> NuqtaSet(model, projector) }

    // D9's proposed floor, UNVERIFIED until the device run.
    const val RAM_FLOOR: Long = 5_500_000_000L

    /** Who can run Nuqta (design D): llama.cpp's build for this CPU (`Nuqta.supported()`) and `MemoryInfo.totalMem` at the floor or more. */
    fun canRun(supported: Boolean, totalMem: Long): Boolean = supported && totalMem >= RAM_FLOOR

    /** The first Arabic scan's question (design C): only where Nuqta can run, and never after a no; the Books settings go by [canRun] alone. */
    fun asks(supported: Boolean, totalMem: Long, declined: Boolean): Boolean = canRun(supported, totalMem) && !declined

    /**
     * Removes the set [specs] with their parts (design F, "The Arabic set changes"): [stopAndFree] first ends any read
     * and frees the model (S5 passes its holder's), so no file goes while it is open. True when none is left.
     */
    fun remove(folder: File, specs: List<ModelSpec>, stopAndFree: () -> Unit): Boolean {
        stopAndFree()
        return ModelStore(folder, specs, folder).delete()
    }

    /**
     * A newly pinned set [new] in place of [old]: downloaded and verified first, so one that fails leaves the old set;
     * then [old] is removed, and old files that will not delete are logged. Done only once [new] is in place. A new set
     * that reuses a name of the installed files, [old]'s or [kept]'s (PP's, in the same folder), is refused, as its
     * download would overwrite a file a model may hold open before [stopAndFree].
     */
    suspend fun replace(
        folder: File,
        old: List<ModelSpec>,
        new: List<ModelSpec>,
        stopAndFree: () -> Unit,
        kept: List<ModelSpec> = release,
        log: (String) -> Unit = { Log.w(LOG_TAG, "OCR models: $it") },
        download: suspend () -> Download = { download(folder, new) },
    ): Download {
        val reused = new.map { it.name }.filter { name -> (old + kept).any { it.name == name } }
        if (reused.isNotEmpty()) return Download.Failed("a new set reuses ${reused.joinToString()}, not replaced").also { log(it.reason) }
        val end = download()
        if (end != Download.Done) return end
        if (!ready(folder, new)) return Download.Failed("the new set is not in place after its download, the old one kept").also { log(it.reason) }
        if (!remove(folder, old, stopAndFree)) log("the old set's files did not all delete")
        return end
    }

    fun folder(filesDir: File): File = File(filesDir, "shelf/ocr-models")

    fun ready(folder: File, specs: List<ModelSpec>): Boolean = ModelStore(folder, specs, folder).isReady()

    /** As SoundModels.download: each file resumed, checked against its size and SHA-256 before it is moved into place, from GitHub's releases only. */
    suspend fun download(
        folder: File,
        specs: List<ModelSpec>,
        open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
        progress: suspend (Long, Long) -> Unit = { _, _ -> },
    ): Download = ModelDownloader(ModelStore(folder, specs, folder), USER_AGENT, GitHubReleases, open = open).downloadAll(progress)

    /** This build's files (app/build.gradle.kts, ocrModelsUrl). */
    val release: List<ModelSpec> by lazy { specs(BuildConfig.OCR_MODELS_URL) }

    /** The download's one run ([OcrModelsWorker]), which the reader watches. */
    const val WORK = "ocr-models"

    /** Downloads the models once, on any network: the person said yes to the size (design Q5), with storage not low. */
    fun download(context: Context) {
        val request = OneTimeWorkRequestBuilder<OcrModelsWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_MINUTES, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
    }

    private const val RETRY_MINUTES = 15L
}

/** The OCR models' download in the main process, as SoundModelsWorker's. */
class OcrModelsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when (val end = OcrModels.download(OcrModels.folder(applicationContext.filesDir), OcrModels.release)) {
        Download.Done -> Result.success()
        is Download.Interrupted -> Result.retry()
        is Download.Failed -> Result.failure().also { Log.w(LOG_TAG, "OCR models: ${end.reason}") }
    }
}
