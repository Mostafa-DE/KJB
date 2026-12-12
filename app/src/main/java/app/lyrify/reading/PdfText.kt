package app.lyrify.reading

import com.tom_roush.fontbox.cmap.CMap
import com.tom_roush.fontbox.cmap.CMapParser
import com.tom_roush.fontbox.ttf.OpenTypeFont
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDCIDFontType2
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDSimpleFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.util.Vector
import kotlinx.serialization.Serializable
import java.io.IOException
import java.io.InputStream
import java.io.StringWriter
import java.text.Normalizer
import java.util.TreeMap
import java.util.TreeSet
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 5.2 and 5.3: a PDF page's text through PdfBox-Android, read in the `:reading` process only. PdfBox gives each glyph's
 * text and place (TextPosition's direction-adjusted values: the unrotated CropBox, y down, so lines run along x); KJB's
 * rules make the lines, columns and words (r1 5.3, 6.4), the logical order (2.3's levels) and the boxes, as shares of
 * the page shown through its /Rotate. The rules are the S2a bake-off's (s2a-progress.log).
 */
internal object PdfText {
    /** 3.2's layer name: kind, extractor and fold version. */
    const val LAYER: String = "text:pdfbox-2.0.27.0:f1"

    /** r295 2d: a page that takes longer is read as unreadable, and KJB's OCR reads it (S3). */
    const val PAGE_NANOS: Long = 10_000_000_000L

    /** The largest PDF read, and the most Open with KJB copies of one. */
    const val MAX_BYTES: Long = 300L * 1024 * 1024

    /**
     * Set when PdfBox overflowed the stack in `:reading`: a class whose initializer overflowed stays broken for the life of
     * the process, so the service ends it after the book (S2a item i).
     */
    @Volatile var overflowed = false

    private const val MAX_PAGES = 3_000
    private const val MAX_CONTENTS = 2_000
    private const val CONTENTS_DEPTH = 6
    private const val CONTENTS_TITLE_CHARS = 200

    /**
     * Page [index] (from 0): 5.3's source and, when the file's text is used, its lines. [layerOk] is the book's layer
     * check (on its first three scan pages, [scanText]), asked only for a scan page with no [override].
     */
    fun read(document: PDDocument, index: Int, layerOk: () -> Boolean, override: Override = Override.NONE): PageText {
        val page = document.getPage(index)
        val crop = page.cropBox
        val rotation = (page.rotation % 360 + 360) % 360
        val sideways = rotation % 180 != 0
        val walk = walk(document, index)
        val source = walk?.let { source(it.kind, it.kind == Kind.SCAN && override == Override.NONE && layerOk(), override) } ?: PageSource.OCR
        val lines = if (walk == null || source == PageSource.OCR) emptyList() else lines(walk.glyphs).map { line ->
            val boxes = line.words.map { shown(it.box, crop.width, crop.height, rotation) }
            TextLine(
                if (line.rtl) TextDir.RTL else TextDir.LTR,
                TextBox(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom }),
                line.words.zip(bidiLevels(line.words.map { bidiClass(it.text) }, line.rtl).asList()).zip(boxes) { (word, level), box -> Word(word.text, box, level) },
            )
        }
        return PageText(index, if (sideways) crop.height else crop.width, if (sideways) crop.width else crop.height, rotation, source, LAYER, lines = lines)
    }

    /** Page [index]'s text as the file has it when it is a scan with a layer (5.3), for [layerOk]; else null. */
    fun scanText(document: PDDocument, index: Int): String? = walk(document, index)?.takeIf { it.kind == Kind.SCAN }?.glyphs?.joinToString("") { it.text }

    /**
     * The file's outline, 4.3's Contents: its entries depth first, each with the page it opens, at most [MAX_CONTENTS] of
     * them and [CONTENTS_DEPTH] deep; empty with none. A looping outline ends at [MAX_CONTENTS] items seen.
     */
    fun contents(document: PDDocument): List<Contents> {
        val entries = ArrayList<Contents>()
        var seen = 0
        fun walk(node: PDOutlineNode, depth: Int) {
            for (item in node.children()) {
                if (++seen > MAX_CONTENTS) return
                val page = item.findDestinationPage(document)?.let { document.pages.indexOf(it) } ?: -1
                val title = item.title?.trim().orEmpty()
                if (page >= 0 && title.isNotEmpty()) entries += Contents(title.take(CONTENTS_TITLE_CHARS), page, depth)
                if (depth + 1 < CONTENTS_DEPTH) walk(item, depth + 1)
            }
        }
        try {
            document.documentCatalog.documentOutline?.let { walk(it, 0) }
        } catch (_: Exception) {
            // What was read before a broken entry stays.
        } catch (_: StackOverflowError) {
            overflowed = true
        }
        return entries
    }

    private class Walk(val glyphs: List<Glyph>, val kind: Kind)

    /**
     * PdfBox's walk over one page and its kind; null when it takes over [PAGE_NANOS] or PdfBox fails on the page, its
     * page object too, so [scanText] on a bad page never fails the page that asked.
     */
    private fun walk(document: PDDocument, index: Int): Walk? {
        val (crop, glyphs) = try {
            document.getPage(index).cropBox to Glyphs(System.nanoTime() + PAGE_NANOS).apply {
                startPage = index + 1
                endPage = index + 1
                writeText(document, StringWriter())
            }
        } catch (_: Exception) {
            return null
        } catch (_: LinkageError) {
            return null
        } catch (_: StackOverflowError) {
            overflowed = true
            return null
        }
        val biggest = glyphs.images.maxByOrNull { area(it.box, crop.lowerLeftX, crop.lowerLeftY, crop.upperRightX, crop.upperRightY) }
        val cover = biggest?.let { area(it.box, crop.lowerLeftX, crop.lowerLeftY, crop.upperRightX, crop.upperRightY) / (crop.width * crop.height) } ?: 0f
        val ink = glyphs.paths.sumOf { area(it, crop.lowerLeftX, crop.lowerLeftY, crop.upperRightX, crop.upperRightY).toDouble() }.toFloat() / (crop.width * crop.height)
        return Walk(glyphs.glyphs, kind(glyphs.glyphs, cover, biggest?.after ?: 0, ink))
    }

    /**
     * r295 2d's locks and caps for the file at [input], [size] bytes: an empty user password opens; any other password,
     * DRM (a security handler PdfBox does not have, such as EBX_HANDLER or LCP), over 300 MB or 3,000 pages refuse; a
     * file PdfBox fails on in any other way is unreadable.
     */
    fun open(input: InputStream, size: Long): PDDocument {
        if (size > MAX_BYTES) throw Refused(Refusal.TOO_BIG)
        val document = try {
            PDDocument.load(input, "", MemoryUsageSetting.setupTempFileOnly())
        } catch (_: InvalidPasswordException) {
            throw Refused(Refusal.LOCKED)
        } catch (e: IOException) {
            throw Refused(if (e.message.orEmpty().startsWith("No security handler")) Refusal.DRM else Refusal.UNREADABLE)
        } catch (_: RuntimeException) {
            throw Refused(Refusal.UNREADABLE)
        } catch (_: LinkageError) {
            // Release keeps no Bouncy Castle rules, so a certificate-locked file can reach a class R8 removed.
            throw Refused(Refusal.UNREADABLE)
        } catch (_: StackOverflowError) {
            // Deep object nesting (S2a item b).
            overflowed = true
            throw Refused(Refusal.UNREADABLE)
        }
        if (document.numberOfPages > MAX_PAGES) {
            document.close()
            throw Refused(Refusal.TOO_BIG)
        }
        return document
    }

    /** Why a book was not read: r295 2d's refusals, or [RETRY] when its text or a reply could not be sent on, for later. */
    enum class Refusal { LOCKED, DRM, TOO_BIG, UNREADABLE, RETRY }

    class Refused(val reason: Refusal) : Exception(reason.name)

    /** "Use KJB's reading of the scans" ([SCANS]) or "Use the file's text" ([FILE]) on the book page (5.3). */
    enum class Override { NONE, SCANS, FILE }

    /** 5.3's four kinds of page. */
    private enum class Kind { TEXT, PICTURE, SCAN, GARBLED }

    /**
     * 5.3: a scan with a layer when one image covers at least 80% of the page and its text is invisible or drawn before
     * it ([under]: how many glyphs came before that image); garbled when private-use or U+FFFD letters pass 5%; a picture
     * page under 50 glyphs with an image over most of it, or with no glyphs and painted paths over a tenth of it ([ink]:
     * text set as outlines, the lead's ruling on P3-15); else a text page. Only glyphs that are not blank count (S2a item
     * g): a scan whose layer is only spaces is a picture, read by OCR.
     */
    private fun kind(glyphs: List<Glyph>, cover: Float, under: Int, ink: Float): Kind {
        val shown = glyphs.withIndex().filter { it.value.text.isNotBlank() }
        return when {
            cover >= 0.8f && shown.isNotEmpty() && shown.all { (i, g) -> g.invisible || i < under } -> Kind.SCAN
            unreadable(glyphs.joinToString("") { it.text }) > 0.05f -> Kind.GARBLED
            shown.size < 50 && cover > 0.5f || shown.isEmpty() && ink >= 0.1f -> Kind.PICTURE
            else -> Kind.TEXT
        }
    }

    private fun source(kind: Kind, layerOk: Boolean, override: Override): PageSource = when (kind) {
        Kind.TEXT -> PageSource.TEXT
        Kind.PICTURE, Kind.GARBLED -> PageSource.OCR
        Kind.SCAN -> when (override) {
            Override.SCANS -> PageSource.OCR
            Override.FILE -> PageSource.SCAN_LAYER
            Override.NONE -> if (layerOk) PageSource.SCAN_LAYER else PageSource.OCR
        }
    }

    /**
     * 5.3's layer check on the book's first three scan pages' text, as the file has it: private-use or U+FFFD at most 1%
     * of letters, presentation forms left after the fold at most 5% (P3-4). A script under a fifth of the letters never
     * fails it (P3-3): S3 compares only the main scripts, with its OCR agreement half (CER 15%, no reversed line).
     */
    fun layerOk(pages: List<String>): Boolean = pages.take(3).map(::folded).all { text ->
        val letters = text.codePoints().toArray().filter(::isLetter)
        letters.isEmpty() || (unreadable(text) <= 0.01f && letters.count { it in 0xFB50..0xFDFF || it in 0xFE70..0xFEFF } <= letters.size * 0.05f)
    }

    /** One glyph in the unrotated CropBox, y down: its text, left edge, baseline, advance, its font and the font's ascent and descent. */
    private class Glyph(val text: String, val x: Float, val y: Float, val width: Float, val ascent: Float, val descent: Float, val size: Float, val invisible: Boolean, val font: COSDictionary)

    /** A word in logical order and its box in the unrotated CropBox, y down. */
    private class Placed(val text: String, val box: TextBox)

    private class Line(val rtl: Boolean, val words: List<Placed>)

    /**
     * 6.4's order: lines by baseline, split at column gutters; a line across a gutter ends the block above; columns right
     * to left on an RTL page (at least half its strong letters Arabic or Hebrew), lines top to bottom in each. A line's
     * direction is its page's unless it holds no strong letter of it. A scan's invisible layer is read when nothing shows.
     */
    private fun lines(all: List<Glyph>): List<Line> {
        val glyphs = all.filterNot { it.invisible }.ifEmpty { all }
        val rtl = strong(glyphs).let { (r, l) -> r > 0 && r >= l }
        val rows = rows(glyphs)
        val gutters = gutters(rows)
        val ordered = mutableListOf<List<Glyph>>()
        val block = mutableListOf<Pair<Int, List<Glyph>>>()
        fun flush() {
            block.groupBy({ it.first }, { it.second }).toSortedMap(if (rtl) reverseOrder() else naturalOrder()).values.forEach { ordered += it }
            block.clear()
        }
        for (row in rows) {
            if (gutters.isEmpty() || row.any { g -> gutters.any { it.first < g.x + g.width / 2 && g.x + g.width / 2 < it.second } }) {
                flush()
                ordered += row
                continue
            }
            for (column in 0..gutters.size) {
                val low = if (column > 0) gutters[column - 1].second else Float.NEGATIVE_INFINITY
                val high = if (column < gutters.size) gutters[column].first else Float.POSITIVE_INFINITY
                row.filter { it.x + it.width / 2 in low..high }.takeIf { it.isNotEmpty() }?.let { block += column to it }
            }
        }
        flush()
        // A row of only spaces has no words, and no line.
        val logical = ordered.map { row ->
            val (r, l) = strong(row)
            val lineRtl = if ((if (rtl) r else l) > 0 || r + l == 0) rtl else !rtl
            lineRtl to words(row, lineRtl)
        }.filter { (_, words) -> words.isNotEmpty() }
        // XeTeX and Skia map a mirrored bracket glyph by its shape, LibreOffice by its character (S2a r2), the same in all
        // of a font's lines: its right-to-left brackets are mirrored when more lines nest only mirrored than only as drawn.
        val votes = HashMap<COSDictionary, Int>()
        for ((_, words) in logical) {
            words.flatten().filter { (_, level) -> level % 2 == 1 }.groupBy({ it.first.font }, { it.first.text.filter { c -> c in BRACKETS } }).forEach { (font, texts) ->
                val brackets = texts.joinToString("")
                if (nests(brackets) != nests(mirrored(brackets))) votes[font] = (votes[font] ?: 0) + if (nests(brackets)) -1 else 1
            }
        }
        return logical.map { (lineRtl, words) ->
            Line(
                lineRtl,
                words.map { word ->
                    Placed(
                        word.joinToString("") { (piece, level) -> if (level % 2 == 1 && (votes[piece.font] ?: 0) > 0) mirrored(piece.text) else piece.text },
                        TextBox(word.minOf { it.first.left }, word.minOf { it.first.top }, word.maxOf { it.first.right }, word.maxOf { it.first.bottom }),
                    )
                },
            )
        }
    }

    /** Whether [brackets], characters of [BRACKETS], open and close in matching pairs. */
    private fun nests(brackets: String): Boolean {
        val open = ArrayDeque<Char>()
        for (c in brackets) {
            val i = BRACKETS.indexOf(c)
            if (i % 2 == 0) open.addLast(c) else if (open.removeLastOrNull() != BRACKETS[i - 1]) return false
        }
        return open.isEmpty()
    }

    /** [text] with each bracket turned to its pair. */
    private fun mirrored(text: String): String = text.map { c -> BRACKETS.indexOf(c).let { if (it < 0) c else BRACKETS[it xor 1] } }.joinToString("")

    /** Glyphs grouped by baseline (within half a size), each row sorted by x. */
    private fun rows(glyphs: List<Glyph>): List<List<Glyph>> {
        val rows = mutableListOf<MutableList<Glyph>>()
        var baseline = 0f
        var size = 0f
        for (g in glyphs.sortedWith(compareBy({ it.y }, { it.x }))) {
            if (rows.isNotEmpty() && abs(g.y - baseline) <= 0.5f * max(g.size, size)) {
                rows.last() += g
            } else {
                rows += mutableListOf(g)
                baseline = g.y
                size = g.size
            }
        }
        return rows.map { row -> row.sortedBy { it.x } }
    }

    /**
     * T4's gutters: runs of x at least one body size wide that at most a tenth of the rows touch, with three or more rows
     * holding text on both sides over at least 60% of the text's height.
     */
    private fun gutters(rows: List<List<Glyph>>): List<Pair<Float, Float>> {
        if (rows.size < 3) return emptyList()
        val size = rows.map { it.first().size }.sorted()[rows.size / 2]
        val from = rows.minOf { row -> row.minOf { it.x } }.toInt()
        val cover = IntArray(rows.maxOf { row -> row.maxOf { it.x + it.width } }.toInt() - from + 2)
        rows.forEach { row ->
            row.filterNot { it.text.isBlank() }.flatMap { (it.x.toInt() - from)..(it.x + it.width).toInt() - from }.toSet().forEach { cover[it]++ }
        }
        val top = rows.first().first().y
        val bottom = rows.last().first().y
        val out = mutableListOf<Pair<Float, Float>>()
        var b = 0
        while (b < cover.size) {
            if (cover[b] > rows.size / 10) {
                b++
                continue
            }
            var c = b
            while (c < cover.size && cover[c] <= rows.size / 10) c++
            val low = (from + b).toFloat()
            val high = (from + c).toFloat()
            val split = rows.filter { row -> row.any { it.x + it.width <= low + 1 } && row.any { it.x >= high - 1 } }
            if (high - low >= size && b > 0 && c < cover.size && split.size >= 3 && split.last().first().y - split.first().first().y >= 0.6f * (bottom - top)) {
                out += low to high
            }
            b = c
        }
        return out
    }

    /**
     * One row's glyphs, sorted by x, as words in logical order: presentation forms become letters (NFKC, as
     * PDFTextStripper's own normalizeWord), a mark joins the base under its centre, words part at space glyphs and gaps
     * over 0.2 of the size (T2), and the visual run is put back in logical order by its levels: each word's pieces with
     * their levels.
     */
    private fun words(row: List<Glyph>, rtl: Boolean): List<List<Pair<Piece, Int>>> {
        val (marks, bases) = row.partition { isMark(it.text) }
        val units = bases.map { g ->
            Piece(folded(g.text), g.x, g.x + g.width, g.y - g.ascent, g.y + g.descent, g.size, g.font)
        }
        for (mark in marks) {
            val centre = mark.x + mark.width / 2
            units.minByOrNull { if (centre in it.left..it.right) 0f else min(abs(centre - it.left), abs(centre - it.right)) }?.let { it.text += mark.text }
        }
        val visual = mutableListOf<Piece?>()
        units.forEachIndexed { i, unit ->
            val before = units.getOrNull(i - 1)
            if (before != null && !unit.space && !before.space && unit.left - before.right > 0.2f * max(unit.size, before.size)) visual += null
            visual += unit.takeUnless { it.space }
        }
        val levels = bidiLevels(visual.map { it?.let { unit -> bidiClass(unit.text) } ?: BidiClass.WS }, rtl)
        val words = mutableListOf<MutableList<Pair<Piece, Int>>>(mutableListOf())
        visualOrder(levels).forEach { i -> visual[i]?.let { words.last() += it to levels[i] } ?: words.add(mutableListOf()) }
        return words.filter { it.isNotEmpty() }
    }

    private class Piece(var text: String, val left: Float, val right: Float, val top: Float, val bottom: Float, val size: Float, val font: COSDictionary) {
        val space: Boolean get() = text.isBlank()
    }

    /** A box in the unrotated CropBox ([w] by [h], y down), cut to it, as shares of the page shown turned clockwise by [rotation]. */
    private fun shown(whole: TextBox, w: Float, h: Float, rotation: Int): TextBox {
        val box = TextBox(whole.left.coerceIn(0f, w), whole.top.coerceIn(0f, h), whole.right.coerceIn(0f, w), whole.bottom.coerceIn(0f, h))
        return when (rotation) {
            90 -> TextBox((h - box.bottom) / h, box.left / w, (h - box.top) / h, box.right / w)
            180 -> TextBox((w - box.right) / w, (h - box.bottom) / h, (w - box.left) / w, (h - box.top) / h)
            270 -> TextBox(box.top / h, (w - box.right) / w, box.bottom / h, (w - box.left) / w)
            else -> TextBox(box.left / w, box.top / h, box.right / w, box.bottom / h)
        }
    }

    /** Private-use (the supplementary planes' too) and U+FFFD letters over all letters (5.3), by code point. */
    private fun unreadable(text: String): Float {
        val letters = text.codePoints().toArray().filter(::isLetter)
        return if (letters.isEmpty()) 0f else letters.count { it in 0xE000..0xF8FF || it >= 0xF0000 || it == 0xFFFD }.toFloat() / letters.size
    }

    private fun isLetter(cp: Int): Boolean = classOf(cp) == CharClass.LETTER || cp in 0xE000..0xF8FF || cp >= 0xF0000 || cp == 0xFFFD

    private fun isMark(text: String): Boolean = text.isNotEmpty() && text.all { classOf(it.code) == CharClass.MARK }

    /** [text] with its presentation forms folded to letters (NFKC, as PDFTextStripper's own normalizeWord). */
    fun folded(text: String): String = text.map { c ->
        if (c.code in 0xFB00..0xFDFF || c.code in 0xFE70..0xFEFF) Normalizer.normalize(c.toString(), Normalizer.Form.NFKC).trim().ifEmpty { c.toString() } else c.toString()
    }.joinToString("")

    /** Right-to-left and left-to-right strong letters. */
    private fun strong(glyphs: List<Glyph>): Pair<Int, Int> {
        val classes = glyphs.flatMap { g -> g.text.map { bidiClass(it.toString()) } }
        return classes.count { it == BidiClass.R || it == BidiClass.AL } to classes.count { it == BidiClass.L }
    }

    private fun area(r: FloatArray, x0: Float, y0: Float, x1: Float, y1: Float): Float = max(0f, min(r[2], x1) - max(r[0], x0)) * max(0f, min(r[3], y1) - max(r[1], y0))

    /** Bracket pairs, the opening one first. */
    private const val BRACKETS = "()[]{}<>«»"

    private class TooSlow : RuntimeException()

    /** An image drawn on the page: its bounds in user space, and how many glyphs came before it. */
    private class Image(val box: FloatArray, val after: Int)

    /**
     * PdfBox's walk over one page, kept before its own sorting, merging and word breaks: each glyph inside the CropBox,
     * and each image's bounds. A glyph with no Unicode is U+FFFD (the lead's ruling, S2a r2), except a composite font's
     * blank TrueType glyph with an advance, a space, and where a simple font's ToUnicode map has no entry for it: a space
     * by the font's encoding stays a space, and a glyph with no advance is dropped (LibreOffice puts such a mark's text on
     * its base glyph, where PdfBox would fall back to the font's encoding). C0 controls are dropped.
     */
    private class Glyphs(private val deadline: Long) : PDFTextStripper() {
        val glyphs = mutableListOf<Glyph>()
        val images = mutableListOf<Image>()

        /** Each painted path's bounds in user space, and those of the path being built. */
        val paths = mutableListOf<FloatArray>()
        private var path: FloatArray? = null
        private val maps = HashMap<COSDictionary, CMap?>()

        /** PDFTextStripper's duplicate-overlap suppression, which this class's processTextPosition replaces: x and y by text. */
        private val taken = HashMap<String, TreeMap<Float, TreeSet<Float>>>()

        /** PdfBox drops a composite font's glyph that has no Unicode; it is passed on here with none, as PdfBox places it. */
        override fun showGlyph(textRenderingMatrix: Matrix, font: PDFont, code: Int, unicode: String?, displacement: Vector) {
            if (font is PDSimpleFont || font.toUnicode(code) != null) return super.showGlyph(textRenderingMatrix, font, code, unicode, displacement)
            val text = graphicsState.textState
            val crop = currentPage.cropBox
            // Producers leave the space out of ToUnicode here too; its glyph draws nothing (c4919988 for simple fonts).
            val cid = (font as? PDType0Font)?.descendantFont as? PDCIDFontType2
            // A damaged glyf throws here: the glyph is read as no text, not the page (S2a item h).
            val blank = displacement.x > 0 && cid != null && cid.isEmbedded && runCatching {
                cid.trueTypeFont.let { it !is OpenTypeFont || !it.isPostScript } && cid.trueTypeFont.glyph.getGlyph(cid.codeToGID(code))?.numberOfContours?.toInt() == 0
            }.getOrDefault(false)
            val next = Matrix.getTranslateInstance(displacement.x * text.fontSize * text.horizontalScaling / 100f, displacement.y * text.fontSize)
                .multiply(textMatrix).multiply(graphicsState.currentTransformationMatrix)
            processTextPosition(
                TextPosition(
                    currentPage.rotation, crop.width, crop.height,
                    Matrix.concatenate(Matrix.getTranslateInstance(-crop.lowerLeftX, -crop.lowerLeftY), textRenderingMatrix),
                    next.translateX - crop.lowerLeftX, next.translateY - crop.lowerLeftY, 0f, next.translateX - textRenderingMatrix.translateX, 0f,
                    if (blank) " " else null, intArrayOf(code), font, text.fontSize, 0,
                ),
            )
        }

        override fun processTextPosition(text: TextPosition) {
            if (System.nanoTime() > deadline) throw TooSlow()
            val font = text.font
            val size = text.yScale
            val map = (font.cosObject.getDictionaryObject(COSName.TO_UNICODE) as? COSStream)?.let { stream ->
                maps.getOrPut(font.cosObject) {
                    try {
                        stream.createInputStream().use { CMapParser().parse(it) }.takeIf { it.hasUnicodeMappings() }
                    } catch (_: IOException) {
                        null
                    }
                }
            }
            val chars = when {
                text.unicode == null -> "\uFFFD"
                font is PDSimpleFont && map != null && text.characterCodes.all { map.toUnicode(it) == null } -> when {
                    // Producers often leave the space out of ToUnicode; the font's encoding still names it.
                    text.unicode.isBlank() -> " "
                    text.widthDirAdj > 0.1f * size -> "\uFFFD"
                    else -> return
                }
                else -> text.unicode.filter { it.code >= 0x20 }.ifEmpty { return }
            }
            val descriptor = font.fontDescriptor
            val ascent = size * (descriptor?.ascent?.takeIf { it > 0 }?.div(1000f) ?: 0.8f)
            val descent = size * (descriptor?.descent?.takeIf { it < 0 }?.let { -it / 1000f } ?: 0.2f)
            val crop = currentPage.cropBox
            val sideways = text.dir == 90f || text.dir == 270f
            if (text.xDirAdj + text.widthDirAdj / 2 !in 0f..(if (sideways) crop.height else crop.width) ||
                text.yDirAdj + (descent - ascent) / 2 !in 0f..(if (sideways) crop.width else crop.height)
            ) {
                return
            }
            // PdfBox's tolerance, a third of the advance, at least a tenth of the size: marks and narrow joined letters have next to none.
            val tolerance = max(text.width / chars.length / 3, 0.1f * size)
            val seen = taken.getOrPut(chars) { TreeMap() }
            if (seen.subMap(text.x - tolerance, text.x + tolerance).values.any { !it.subSet(text.y - tolerance, text.y + tolerance).isEmpty() }) return
            seen.getOrPut(text.x) { TreeSet() } += text.y
            val mode = graphicsState.textState.renderingMode
            glyphs += Glyph(chars, text.xDirAdj, text.yDirAdj, text.widthDirAdj, ascent, descent, size, !mode.isFill && !mode.isStroke, font.cosObject)
        }

        override fun processOperator(operator: Operator, operands: List<COSBase>) {
            if (System.nanoTime() > deadline) throw TooSlow()
            val name = operands.firstOrNull() as? COSName
            // By its dictionary, as PdfBox's own DrawObject does: loading a JPEG 2000 image with no /ColorSpace decodes it.
            if (operator.name == "Do" && name != null && resources?.isImageXObject(name) == true) {
                val m = graphicsState.currentTransformationMatrix
                val xs = floatArrayOf(m.translateX, m.translateX + m.scaleX, m.translateX + m.shearX, m.translateX + m.scaleX + m.shearX)
                val ys = floatArrayOf(m.translateY, m.translateY + m.shearY, m.translateY + m.scaleY, m.translateY + m.shearY + m.scaleY)
                images += Image(floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max()), glyphs.size)
            }
            when (operator.name) {
                "m", "l", "c", "v", "y", "re" -> {
                    val n = operands.map { (it as? COSNumber)?.floatValue() ?: 0f }
                    val points = if (operator.name == "re" && n.size == 4) listOf(n[0], n[1], n[0] + n[2], n[1], n[0], n[1] + n[3], n[0] + n[2], n[1] + n[3]) else n
                    val m = graphicsState.currentTransformationMatrix
                    for (i in 0 until points.size - 1 step 2) {
                        val x = m.scaleX * points[i] + m.shearX * points[i + 1] + m.translateX
                        val y = m.shearY * points[i] + m.scaleY * points[i + 1] + m.translateY
                        path = path?.let { floatArrayOf(min(it[0], x), min(it[1], y), max(it[2], x), max(it[3], y)) } ?: floatArrayOf(x, y, x, y)
                    }
                }
                "f", "F", "f*", "B", "B*", "b", "b*", "S", "s" -> {
                    path?.let { paths += it }
                    path = null
                }
                "n" -> path = null
            }
            super.processOperator(operator, operands)
        }
    }
}

/** An outline entry (4.3's Contents): its [title], the [page] it opens (from 0) and how deep it sits. */
@Serializable
internal data class Contents(val title: String, val page: Int, val depth: Int)
