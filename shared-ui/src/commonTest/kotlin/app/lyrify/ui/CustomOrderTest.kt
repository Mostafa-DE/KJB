package app.lyrify.ui

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How a list scrolls under a song held near its edge, on every platform; :app's ReorderHandleTest drags the lists themselves. */
class CustomOrderTest {
    @Test
    fun nearAnEdgeAHeldRowScrollsTheListThatWayFasterTheDeeperAndNotAtAllElsewhere() {
        // A list from 0 to 1000 px, its edges 100 px deep, at most 20 px this frame; rows 100 px tall.
        assertEquals(0f, edgeScroll(400f, 500f, 0f, 1000f, 100f, 20f))
        assertEquals(0f, edgeScroll(100f, 200f, 0f, 1000f, 100f, 20f))
        // Halfway from the edge's inner border to where the finger can take the row (its middle at the list's edge), an
        // eighth of the most (the depth cubed); there, the most.
        assertEquals(-2.5f, edgeScroll(25f, 125f, 0f, 1000f, 100f, 20f))
        assertEquals(-20f, edgeScroll(-50f, 50f, 0f, 1000f, 100f, 20f))
        assertEquals(2.5f, edgeScroll(875f, 975f, 0f, 1000f, 100f, 20f))
        assertEquals(20f, edgeScroll(950f, 1050f, 0f, 1000f, 100f, 20f))
    }

    @Test
    fun atTheEdgesInnerBorderTheListScrollsSlowlyAndDeepInItFastEnoughToCross500RowsInAFewSeconds() {
        // At 1 px a dp: the list's room from 0 to 1000, a 60 dp queue row held [depth] of the way from the edge's inner
        // border to where the finger can take it (its middle at the room's end).
        val edge = SCROLL_EDGE.value
        val most = SCROLL_FASTEST.value
        fun down(depth: Float) = (1000f - edge + depth * (edge + 30f)).let { bottom -> edgeScroll(bottom - 60f, bottom, 0f, 1000f, edge, most) }
        fun up(depth: Float) = (edge - depth * (edge + 30f)).let { top -> edgeScroll(top, top + 60f, 0f, 1000f, edge, most) }

        assertEquals(0f, down(0f))
        assertEquals(0f, up(0f))
        // A quarter of the way in: under two 60 dp queue rows a second.
        assertTrue(down(0.25f) > 0f && down(0.25f) < 120f, "${down(0.25f)}")
        listOf(0.25f, 0.5f, 0.75f, 1f).zipWithNext().forEach { (a, b) -> assertTrue(down(a) < down(b), "$a $b") }
        assertEquals(-down(0.5f), up(0.5f))
        // Capped past the edge, at a speed that crosses 500 queue rows in under 7 seconds.
        assertEquals(down(1f), down(3f))
        assertEquals(-down(1f), up(3f))
        assertTrue(500 * 60f / down(1f) < 7f, "${down(1f)}")
    }

    @Test
    fun aShortRoomHasAPlaceWhereAHeldRowScrollsNothing() {
        // The Queue sheet on a phone on its side: a 60 px row midway in 145 px is in neither edge, whichever way it went.
        fun at(top: Float, room: Float = 145f) = edgeScroll(top, top + 60f, 0f, room, 64f, 5000f)
        assertEquals(0f, at(42.5f))
        assertTrue(at(30f) < 0f, "${at(30f)}")
        assertTrue(at(55f) > 0f, "${at(55f)}")
        // With room for more, an edge is a third of it at most: 240 px keeps 80 between them, however deep they are.
        fun wide(top: Float) = edgeScroll(top, top + 60f, 0f, 240f, 200f, 5000f)
        assertEquals(0f, wide(81f))
        assertEquals(0f, wide(99f))
        assertTrue(wide(79f) < 0f, "${wide(79f)}")
        assertTrue(wide(101f) > 0f, "${wide(101f)}")
        // The most is still where the finger's travel ends; a room shorter than the row has no edges to speak of.
        assertEquals(-5000f, at(-30f))
        assertEquals(5000f, at(115f))
        assertEquals(0f, at(0f, room = 60f))
    }

    @Test
    fun theEdgeScrollRampsUpOverHalfASecondFromWhenItStarts() {
        val ms = 1_000_000L
        // The row deep in the edge, its most 20 px this frame: none at first, half at 250 ms, all from 500 ms on.
        fun speed(after: Long) = edgeScroll(950f, 1050f, 0f, 1000f, 100f, 20f * edgeRamp(after * ms))
        assertEquals(0f, speed(0))
        assertEquals(10f, speed(250))
        assertEquals(20f, speed(500))
        assertEquals(20f, speed(2_000))
        assertEquals(500 * ms, SCROLL_RAMP_NS)
    }

    @Test
    fun theEdgesAreThoseOfTheRoomTheBarsLeaveTheListItsPaddingNotCountedTwice() {
        // A 1000 px list under a 100 px top bar and over 200 px of Now bar and dock: Compose starts the rows' offsets
        // after the top padding (the viewport starts 100 px before them), so the room shown runs from 0 to 700.
        val info = layout(before = 100, after = 200)
        fun step(offset: Int) = edgeStep(info, row(offset), 0f, edge = 50f, most = 10f)

        assertEquals(0f, step(300))
        // The row's middle at the top bar's foot, and at the Now bar's top (a pixel inside): the most; halfway there, an
        // eighth of it.
        assertEquals(-10f, step(-29))
        assertEquals(-1.25f, step(11))
        assertEquals(1.25f, step(629))
        assertEquals(10f, step(669))
    }

    @Test
    fun underButtonsPinnedOverTheRowsTheTopEdgeStartsAtTheirFoot() {
        // A queue page's Resume and Play from start stay pinned over its songs, here their first 150 px.
        val info = layout(rows = listOf(row(0, key = "buttons", size = 150)))
        fun step(offset: Int) = edgeStep(info, row(offset), 0f, edge = 50f, most = 10f, pinned = "buttons")

        assertEquals(0f, step(250))
        assertEquals(-1.25f, step(161))
        assertEquals(-10f, step(120))
        assertEquals(-10f, step(100))
        assertEquals(10f, step(970))
    }

    @Test
    fun aFrameThatComesLateScrollsNoFurtherThanHalfTheRoom() {
        // The row at the foot of a room from 1 to 999: what 0.4 s at full speed would scroll takes its place out of the list.
        assertEquals(499f, edgeStep(layout(), row(970), 0f, edge = 50f, most = 2_000f))
        assertEquals(-499f, edgeStep(layout(), row(-30), 0f, edge = 50f, most = 2_000f))
    }

    @Test
    fun aHeldRowReachesTheEdgeScrollsMostExactlyWhereTheFingersTravelEnds() {
        // The room from 0 to 1000: a 60 px row held at 300, and one with 20 px of it over the list's top.
        for (offset in listOf(300, -20)) {
            val info = layout(rows = listOf(row(offset)))
            val room = info.travel("row")!!
            fun step(by: Float) = edgeStep(info, row(offset), by, edge = 50f, most = 10f)

            assertEquals(-10f, step(room.start))
            assertEquals(10f, step(room.endInclusive))
            assertTrue(step(room.start + 5f) > -10f, "${step(room.start + 5f)}")
            assertTrue(step(room.endInclusive - 5f) < 10f, "${step(room.endInclusive - 5f)}")
        }
    }

    @Test
    fun aRowLiftedInASheetsEndPaddingStaysUnderTheFingerAndGoesNoFurtherOut() {
        // A sheet keeps 100 px free at its end for a message: its rows show there too, whole at 930, half gone at 980.
        assertEquals(-959f..0f, layout(after = 100, rows = listOf(row(930))).travel("row"))
        assertEquals(-1009f..-11f, layout(after = 100, rows = listOf(row(980))).travel("row"))
        // Lifted over the padding, it goes as far as the padding.
        assertEquals(-329f..569f, layout(after = 100, rows = listOf(row(300))).travel("row"))
    }

    @Test
    fun aHeldRowsFingerTakesItNoFurtherThanItsRoomAndCountsHowFarItHasGoneBackTowardEachEdge() {
        val finger = FingerTravel()
        finger.lift(-100f..200f)
        // Down 150 px, then 80 of which the room has 50, then 10 the row cannot go.
        assertEquals(150f, finger.follow(150f))
        assertEquals(50f, finger.follow(80f))
        assertEquals(0f, finger.follow(10f))
        assertEquals(240f, finger.down)
        assertEquals(0f, finger.up)
        // Back up: the row stays at its room's end till the finger is back there; the finger's way up counts all of it.
        assertEquals(0f, finger.follow(-30f))
        assertEquals(-20f, finger.follow(-30f))
        assertEquals(60f, finger.up)
        assertEquals(240f, finger.down)

        // Lifted with its middle over the room's top (most of it hidden), the row comes into the room as the finger moves.
        finger.lift(10f..300f)
        assertEquals(10f, finger.follow(-5f))
        assertEquals(0f, finger.follow(-5f))
        assertEquals(10f, finger.up)

        // Lifted again, nothing counts yet; with no room known the row goes with the finger.
        finger.lift(null)
        assertEquals(0f, finger.up)
        assertEquals(0f, finger.down)
        assertEquals(-500f, finger.follow(-500f))
        assertEquals(500f, finger.up)
        assertEquals(0f, finger.down)
    }

    @Test
    fun aRowLiftedWithAPageAtItsTopGetsUpToWhereItsButtonsWillBePinned() {
        // The buttons 126 px down the page, under its head, 68 px tall: pinned, their foot is at 68.
        val info = layout(rows = listOf(row(126, key = "buttons", size = 68), row(194)))
        assertEquals(69f - 224f..999f - 224f, info.travel("row", pinned = "buttons"))
    }

    @Test
    fun aHeldRowPassesEachRowByThatRowsHeightAndTakesItsPlaceWithinHalfARowOfIt() {
        // The rows a held 60 px row passes: two as tall, a suggestion with its reason, a short one.
        val heights = listOf(60f, 60f, 74f, 40f)
        fun step(index: Int, offset: Float, row: Float = 60f) = reorderStep(index, 5, offset, row) { heights[it] }
        assertEquals(2 to 44f, step(2, 44f))
        assertEquals(3 to -29f, step(2, 45f))
        // Back again only once as near the place it left: never to and fro where it stands.
        assertEquals(3 to -44f, step(3, -44f))
        assertEquals(2 to 29f, step(3, -45f))
        // Past them all, what is left is what the rows' own heights leave.
        assertEquals(4 to 6f, step(0, 60f + 60f + 74f + 40f + 6f))
        assertEquals(0 to -6f, step(4, -(60f + 60f + 74f + 40f + 6f)))
        // A row shorter than the held one: past half of it, and there it stays.
        assertEquals(3 to 20f, step(3, 20f, row = 90f))
        assertEquals(4 to -19f, step(3, 21f, row = 90f))
        assertEquals(4 to -19f, step(4, -19f, row = 90f))
    }

    @Test
    fun aHeldRowPassesACardWithTheRowAfterItAndStaysOnItsSideWhileTheCardsHeightIsNotKnown() {
        // An 80 px card between places 2 and 3 (Autoplay's), the rows 100 px: 180 px a place there.
        fun step(index: Int, offset: Float, card: Float?) = reorderStep(index, 5, offset, 100f) { if (it == 2) card?.plus(100f) else 100f }
        assertEquals(2 to 130f, step(2, 130f, 80f))
        assertEquals(3 to -49f, step(2, 131f, 80f))
        assertEquals(4 to -20f, step(2, 260f, 80f))
        assertEquals(3 to -130f, step(3, -130f, 80f))
        assertEquals(2 to 49f, step(3, -131f, 80f))
        assertEquals(1 to 40f, step(2, -60f, 80f))
        assertEquals(2 to 300f, step(2, 300f, null))
        assertEquals(3 to -300f, step(3, -300f, null))
    }

    /** A 1000 px list's layout as Compose gives it, with [before] and [after] px of padding. */
    private fun layout(before: Int = 0, after: Int = 0, rows: List<LazyListItemInfo> = emptyList()): LazyListLayoutInfo = object : LazyListLayoutInfo {
        override val visibleItemsInfo: List<LazyListItemInfo> = rows
        override val viewportStartOffset: Int = -before
        override val viewportEndOffset: Int = 1000 - before
        override val totalItemsCount: Int = 10
        override val beforeContentPadding: Int = before
        override val afterContentPadding: Int = after
    }

    /** A row [size] px tall, the held one's 60, at [offset] in its list's layout. */
    private fun row(offset: Int, key: Any = "row", size: Int = 60): LazyListItemInfo = object : LazyListItemInfo {
        override val index: Int = 3
        override val key: Any = key
        override val offset: Int = offset
        override val size: Int = size
    }
}
