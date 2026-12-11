package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Test

/** 4.5's search over the PDF's page text, folded both sides (3.2), each hit as its words. */
class SearchFoldTest {
    private val arabic = page(
        0,
        line("في", "الإسلام", "اليوم", rtl = true),
        line("إِسْلَامٌ", "and", "Café", "society.", top = 0.2f),
    )

    @Test
    fun `a bare word finds the hamza and the vocalized forms`() {
        assertEquals(listOf(SearchHit(0, 1, 1), SearchHit(0, 3, 3)), searched(listOf(arabic), "اسلام"))
        assertEquals(listOf(SearchHit(0, 1, 1), SearchHit(0, 3, 3)), searched(listOf(arabic), "إسلام"))
    }

    @Test
    fun `accents, case and punctuation fold away and a phrase runs across words and lines`() {
        assertEquals(listOf(SearchHit(0, 5, 6)), searched(listOf(arabic), "cafe SOCIETY"))
        assertEquals(listOf(SearchHit(0, 2, 3)), searched(listOf(arabic), "اليوم اسلام"))
    }

    @Test
    fun `hits come in page order and a query that folds to nothing finds nothing`() {
        val later = page(4, line("Kit", "reads", "Islam", "and", "Café"))
        assertEquals(listOf(SearchHit(0, 5, 5), SearchHit(4, 4, 4)), searched(listOf(later, arabic), "café"))
        assertEquals(emptyList<SearchHit>(), searched(listOf(arabic), "  "))
        assertEquals(emptyList<SearchHit>(), searched(listOf(arabic), "!?"))
        assertEquals(emptyList<SearchHit>(), searched(listOf(arabic), "zebra"))
    }
}
