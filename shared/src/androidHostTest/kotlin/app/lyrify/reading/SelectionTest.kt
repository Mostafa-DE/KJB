package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Test

/** 4.4's selection on a PDF page: boxes per visual run, handles at the runs' outer edges, the text in logical order. */
class SelectionTest {
    @Test
    fun `an RTL line's selection is one box with the start handle on its right edge and the end handle on its left`() {
        val line = line("واحد", "اثنان", "ثلاثة", rtl = true)
        val page = page(0, line)
        val range = PageWords(0, 0, 0, 1)
        val (one, two) = line.words
        assertEquals(listOf(TextBox(two.box.left, one.box.top, one.box.right, one.box.bottom)), selectionBoxes(page, range))
        val (start, end) = handlesOf(mapOf(0 to page), range)
        assertEquals(one.box.right, start!!.x)
        assertEquals(two.box.left, end!!.x)
        assertEquals("واحد اثنان", selectedText(mapOf(0 to page), range))
    }

    @Test
    fun `mixed lines put each handle on the outer edge of the run, in an LTR and an RTL line`() {
        val hello = line("Hello", "مرحبا")
        val handles = handlesOf(mapOf(0 to page(0, hello)), PageWords(0, 0, 0, 1))
        assertEquals(hello.words[0].box.left to hello.words[1].box.right, handles.first!!.x to handles.second!!.x)

        val marhaba = line("مرحبا", "Hello")
        val theirs = handlesOf(mapOf(0 to page(0, marhaba)), PageWords(0, 0, 0, 1))
        assertEquals(marhaba.words[0].box.left to marhaba.words[1].box.right, theirs.first!!.x to theirs.second!!.x)

        val rtl = line("مرحبا", "Hello", rtl = true)
        val right = handlesOf(mapOf(0 to page(0, rtl)), PageWords(0, 0, 0, 1))
        assertEquals(rtl.words[0].box.right to rtl.words[1].box.left, right.first!!.x to right.second!!.x)
        assertEquals("مرحبا Hello", selectedText(mapOf(0 to page(0, rtl)), PageWords(0, 0, 0, 1)))
    }

    @Test
    fun `a selection that splits a mixed line paints two boxes and copies in logical order`() {
        val line = line("one", "اثنان", "ثلاثة", "four")
        val page = page(0, line)
        val range = PageWords(0, 0, 0, 1)
        val (one, two) = line.words
        assertEquals(listOf(one.box, two.box), selectionBoxes(page, range))
        val (start, end) = handlesOf(mapOf(0 to page), range)
        assertEquals(one.box.left, start!!.x)
        assertEquals(two.box.right, end!!.x)
        assertEquals("one اثنان", selectedText(mapOf(0 to page), range))
    }

    @Test
    fun `a selection across two pages paints on each and its handles sit on their own pages`() {
        val first = line("a", "b", "c")
        val second = line("d", "e", top = 0.2f)
        val next = line("f", "g", "h")
        val pages = mapOf(0 to page(0, first, second), 1 to page(1, next))
        // Dragged from g back up to d.
        val range = PageWords.between(1 to 1, 0 to 3)
        assertEquals(PageWords(0, 3, 1, 1), range)
        assertEquals(listOf(TextBox(second.words[0].box.left, 0.2f, second.words[1].box.right, 0.23f)), selectionBoxes(pages.getValue(0), range))
        assertEquals(listOf(TextBox(next.words[0].box.left, next.box.top, next.words[1].box.right, next.box.bottom)), selectionBoxes(pages.getValue(1), range))
        val (start, end) = handlesOf(pages, range)
        assertEquals(Handle(0, second.words[0].box.left, 0.2f, 0.23f), start)
        assertEquals(Handle(1, next.words[1].box.right, next.box.top, next.box.bottom), end)
        assertEquals("d e f g", selectedText(pages, range))
        assertEquals(null to null, handlesOf(mapOf(0 to page(0, first)), PageWords(2, 0, 2, 1)))
    }

    @Test
    fun `a long press finds the word in its own column and the nearest word beside a gap`() {
        val left = line("left", "column", left = 0.05f)
        val right = line("right", "column", left = 0.55f)
        val page = page(0, left, right)
        assertEquals(2, wordAt(page, right.words[0].box.left + 0.01f, right.box.top + 0.01f))
        assertEquals(1, wordAt(page, left.words[1].box.right + 0.004f, 0.5f))
        assertEquals(null, wordAt(page(0), 0.5f, 0.5f))
    }

    @Test
    fun `a quote keeps the words as shown, marks and punctuation, with 32 chars either side`() {
        val line = line("قَالَ:", "إِنَّ", "الْعِلْمَ", "نُورٌ.", rtl = true)
        val before = line("The", "first", "line", "of", "the", "page", "says", "this", "much.")
        val pages = mapOf(0 to page(0, before, line))
        val quote = textQuote(pages, PageWords(0, 10, 0, 11))
        assertEquals("إِنَّ الْعِلْمَ", quote.exact)
        assertEquals("line of the page says this much. قَالَ:".takeLast(32), quote.prefix)
        assertEquals("نُورٌ.", quote.suffix)
        assertEquals(quote, TextQuote.of(quote.toJson()))
        assertEquals(PageWords(0, 10, 0, 11), PageWords.of(PageWords(0, 10, 0, 11).toJson()))
    }
}

/**
 * A line of [texts] in logical order at [top], each word with its UAX #9 level, laid out in visual order from [left], 0.1
 * of the page wide with 0.02 between.
 */
internal fun line(vararg texts: String, rtl: Boolean = false, top: Float = 0.1f, left: Float = 0.05f): TextLine {
    val levels = bidiLevels(texts.map(::bidiClass), rtl)
    val boxes = arrayOfNulls<TextBox>(texts.size)
    visualOrder(levels).forEachIndexed { slot, i -> boxes[i] = TextBox(left + slot * 0.12f, top, left + slot * 0.12f + 0.1f, top + 0.03f) }
    return TextLine(if (rtl) TextDir.RTL else TextDir.LTR, TextBox(left, top, left + texts.size * 0.12f - 0.02f, top + 0.03f), texts.indices.map { Word(texts[it], boxes[it]!!, levels[it]) })
}

internal fun page(n: Int, vararg lines: TextLine): PageText = PageText(n, 600f, 800f, 0, PageSource.TEXT, "text:test:f1", lines = lines.toList())
