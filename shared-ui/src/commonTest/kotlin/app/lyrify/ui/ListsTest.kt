package app.lyrify.ui

import app.lyrify.player.QueueTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The list header's fit and the Queues row's count, the parts of the lists that run on the iPhone (u-plan.md U2d0, moved from LibraryListsTest and QueueScreensTest). */
class ListsTest {
    @Test
    fun theListHeaderDropsTheChipsWordThenShufflesThenPlaysThenTheChipBeforeAnythingOverlaps() {
        val shuffle = PartWidth(label = 100, icon = 48)
        val play = PartWidth(label = 90, icon = 48)
        val chip = PartWidth(label = 120, icon = 56)
        fun fit(width: Int, sort: PartWidth? = chip) = headerFit(width, fixed = 100, shuffle, play, sort)

        assertEquals(HeaderFit(true, true, ChipFit.LABEL), fit(410))
        assertEquals(HeaderFit(true, true, ChipFit.ICON), fit(346))
        assertEquals(HeaderFit(false, true, ChipFit.ICON), fit(294))
        assertEquals(HeaderFit(false, false, ChipFit.ICON), fit(252))
        assertEquals(HeaderFit(false, false, ChipFit.NONE), fit(251))
        // Narrower than even that: the fewest parts, never a chip over Play.
        assertEquals(HeaderFit(false, false, ChipFit.NONE), fit(100))
        // No chip: Shuffle, then Play.
        assertEquals(HeaderFit(true, true, ChipFit.NONE), fit(290, sort = null))
        assertEquals(HeaderFit(false, true, ChipFit.NONE), fit(238, sort = null))
        assertEquals(HeaderFit(false, false, ChipFit.NONE), fit(237, sort = null))
    }

    @Test
    fun `the Queues row counts every queue and says nothing when there are none`() {
        assertNull(queuesCount(emptyList()))
        val playing = QueueTarget("q1", "Album · Harbour Glass · 21:30", 12, playing = true)
        val recent = QueueTarget("q2", "Songs · 20:05", 300, playing = false)
        assertEquals(1, queuesCount(listOf(playing)))
        assertEquals(2, queuesCount(listOf(playing, recent)))
    }
}
