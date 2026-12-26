package app.lyrify.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.NoSongFiles
import app.lyrify.huddle.Received
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A LyrifySheet on the iPhone: it opens with its handle; a button or a swipe down puts it away (u-plan.md, U1e). A friend's postcard (U2c). */
@OptIn(ExperimentalTestApi::class)
class ComponentsIosTest {
    // A postcard asks the settings whether a song waits for Wi-Fi.
    private val own = OwnSettings()

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() = own.close()

    @Test
    fun `a sheet opens and closes`() = runComposeUiTest {
        var open by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme {
                    if (open) {
                        LyrifySheet(onDismiss = { open = false }) {
                            LyrifyButton("Close", { open = false })
                        }
                    }
                }
            }
        }
        onNodeWithTag(SHEET_HANDLE_TAG).assertExists()
        onNodeWithText("Close").performClick()
        waitForIdle()
        onNodeWithTag(SHEET_HANDLE_TAG).assertDoesNotExist()
    }

    @Test
    fun `a swipe down puts the sheet away through its own dismissal`() = runComposeUiTest {
        var open by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme {
                    if (open) LyrifySheet(onDismiss = { open = false }) { BasicText("Notes") }
                }
            }
        }
        onNodeWithTag(SHEET_HANDLE_TAG).performTouchInput { swipeDown(startY = centerY, endY = centerY + 2_000f) }
        waitForIdle()
        assertFalse(open)
        onNodeWithTag(SHEET_HANDLE_TAG).assertDoesNotExist()
    }

    // In dp. Past 56 dp Material closes at any speed over 0, a rounding remainder too: only the flicks, 60 and 47 less the
    // slop (10 on an iPhone), need a true one.
    private val pulls = listOf(
        Triple("190 dp at 500 a second, short of half its height", List(24) { 8 }, true),
        Triple("a quick flick of 60 dp", List(6) { 10 }, true),
        Triple("a flick that starts gently", GENTLE_FLICK, true),
        Triple("a slow pull of 50 dp", List(50) { 1 }, false),
        Triple("160 dp down, flicked up at the end", List(20) { 8 } + List(4) { -12 }, false),
        // The iPhone's tracker gives a small move back a speed of 0.
        Triple("160 dp down, 10 dp up at the end", List(20) { 8 } + List(5) { -2 }, false),
    )

    // In dp, each still for 100 ms before the lift.
    private val rests = listOf(
        Triple("190 dp", List(24) { 8 }, true),
        Triple("80 dp, over 56 past the slop", List(10) { 8 }, true),
        Triple("50 dp", List(10) { 5 }, false),
        Triple("160 dp down, a tremble of 1 dp up", List(20) { 8 } + -1, true),
        Triple("160 dp down, 3 dp up", List(20) { 8 } + List(3) { -1 }, false),
    )

    /** A sheet pulled by its [grip] and [held] closes at those of [pulls] that should close it, and at no other. */
    private fun ComposeUiTest.closesByThePulls(grip: () -> SemanticsNodeInteraction, pulls: List<Triple<String, List<Int>, Boolean>> = this@ComponentsIosTest.pulls, held: () -> Unit = {}, from: TouchInjectionScope.() -> Offset) {
        var open by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme {
                    if (open) LyrifySheet(onDismiss = { open = false }) { BasicText("Notes", Modifier.height(400.dp)) }
                }
            }
        }
        val closed = pulls.associate { (pull, moves) ->
            open = true
            waitForIdle()
            pullBy(grip(), from, moves.map { it * density.density }, held = held)
            pull to !open
        }
        assertEquals(pulls.associate { (pull, _, closes) -> pull to closes }, closed)
    }

    @Test
    fun `a sheet still asked for takes one dismissal and comes back and stays while it works`() = runComposeUiTest {
        var away = 0
        var busy by mutableStateOf(false)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme { LyrifySheet(onDismiss = { away++ }, dismissible = !busy) { BasicText("Notes") } }
            }
        }
        fun top() = onNodeWithText("Notes").getUnclippedBoundsInRoot().top
        fun work(on: Boolean) {
            busy = on
            // While nothing moves, the clock alone doesn't tell the sheet.
            waitForIdle()
            mainClock.advanceTimeBy(100)
        }
        waitForIdle()
        mainClock.autoAdvance = false
        onNodeWithTag(SHEET_HANDLE_TAG).performTouchInput { swipeDown(startY = centerY, endY = centerY + 2_000f) }
        mainClock.advanceTimeBy(500)
        onNodeWithText("Notes").assertIsNotDisplayed()
        // Material's scrim still takes the tap.
        onNodeWithContentDescription("Close sheet").performClick()
        mainClock.advanceTimeBy(200)
        assertEquals(1, away)
        mainClock.advanceTimeBy(2_000)
        onNodeWithText("Notes").assertIsDisplayed()

        work(true)
        onNodeWithText("Notes").performTouchInput { swipeDown(startY = centerY, endY = centerY + 2_000f) }
        // Short of the second after which one that left would be back.
        mainClock.advanceTimeBy(750)
        onNodeWithText("Notes").assertIsDisplayed()
        assertEquals(1, away)

        // Work that begins as it slides away.
        work(false)
        val rest = top()
        onNodeWithContentDescription("Close sheet").performClick()
        var frames = 0
        while (top() <= rest && frames++ < 10) mainClock.advanceTimeByFrame()
        // Just off its place and in sight: still moving, so its next frame tells the sheet.
        assertTrue(top() > rest)
        onNodeWithText("Notes").assertIsDisplayed()
        busy = true
        mainClock.advanceTimeBy(500)
        onNodeWithText("Notes").assertIsNotDisplayed()
        mainClock.advanceTimeBy(2_000)
        onNodeWithText("Notes").assertIsDisplayed()
        assertEquals(1, away)
        work(false)
        onNodeWithContentDescription("Close sheet").performClick()
        mainClock.advanceTimeBy(500)
        onNodeWithText("Notes").assertIsNotDisplayed()
        assertEquals(2, away)
        mainClock.autoAdvance = true
    }

    @Test
    fun `a tap before a sheet has been in sight answers nothing and it still comes up`() = runComposeUiTest {
        var away = 0
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme { LyrifySheet(onDismiss = { away++ }) { BasicText("Notes") } }
            }
        }
        // A click takes a frame itself, and could end on a card in sight.
        untilInSight {
            assertEquals(0, away)
            onNodeWithContentDescription("Close sheet").performSemanticsAction(SemanticsActions.OnClick)
        }
        mainClock.advanceTimeBy(700)
        assertEquals(0, away)
        onNodeWithText("Notes").assertIsDisplayed()
    }

    @Test
    fun `a sheet pulled by its content goes by the finger's way and speed as on Android`() = runComposeUiTest {
        closesByThePulls({ onNodeWithText("Notes") }) { topCenter + Offset(0f, 20.dp.toPx()) }
    }

    @Test
    fun `a sheet pulled by its handle goes by them too`() = runComposeUiTest {
        closesByThePulls({ onNodeWithTag(SHEET_HANDLE_TAG) }) { center }
    }

    @Test
    fun `a sheet pulled beside its handle goes by them too`() = runComposeUiTest {
        closesByThePulls({ onNodeWithTag(SHEET_HANDLE_TAG) }) { center - Offset(100.dp.toPx(), 0f) }
    }

    @Test
    fun `a sheet pulled by its content and held still goes by its 56 dp and the finger's last way`() = runComposeUiTest {
        closesByThePulls({ onNodeWithText("Notes") }, rests, { mainClock.advanceTimeBy(100) }) { topCenter + Offset(0f, 20.dp.toPx()) }
    }

    @Test
    fun `a sheet pulled by its handle and held still goes by them too`() = runComposeUiTest {
        closesByThePulls({ onNodeWithTag(SHEET_HANDLE_TAG) }, rests, { mainClock.advanceTimeBy(100) }) { center }
    }

    @Test
    fun `a sheet scrolled down closes by its footer pulled and held still`() = runComposeUiTest {
        var away = 0
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme {
                    LyrifySheet(onDismiss = { away++ }, scroll = rememberScrollState(200), footer = { BasicText("Done", Modifier.height(48.dp)) }) { BasicText("Notes", Modifier.height(2_000.dp)) }
                }
            }
        }
        waitForIdle()
        pullBy(onNodeWithText("Done"), { center }, List(20) { 8 * density.density }) { mainClock.advanceTimeBy(100) }
        assertEquals(1, away)
    }

    /** A sheet scrolled by [scrolled] px, pulled 160 dp by its [grip], closes if the finger goes up less than 2 dp as it lifts, in however many moves. */
    private fun closesByALiftThatGoesUpLessThan2Dp(scrolled: Int, grip: ComposeUiTest.() -> SemanticsNodeInteraction, from: TouchInjectionScope.() -> Offset = { center }) = runComposeUiTest {
        var open by mutableStateOf(0)
        val toasts = ToastState()
        setContent {
            CompositionLocalProvider(LocalToasts provides toasts) {
                LyrifyTheme {
                    if (open > 0) {
                        LyrifySheet(onDismiss = { open = 0 }, scroll = rememberScrollState(scrolled), footer = { BasicText("Done", Modifier.height(48.dp)) }) { BasicText("Notes", Modifier.height(2_000.dp)) }
                    }
                }
            }
            LaunchedEffect(open) { if (open > 0) toasts.show("Kept") }
        }
        val lifts = listOf(0L, 100L).flatMap { still -> listOf(0.5f, 1f, 1.9f).flatMap { up -> listOf(1, 2, 5).map { Triple(still, up, it) } } } + Triple(100L, 2.1f, 5) + Triple(100L, 6f, 3)
        val closed = lifts.mapIndexed { n, (still, up, moves) ->
            open = n + 1
            waitUntil("the message shows", 10_000) { onAllNodes(hasText("Kept")).fetchSemanticsNodes().isNotEmpty() }
            pullBy(grip(), from, List(20) { 8 * density.density }, back = List(moves) { -up * density.density / moves }) { mainClock.advanceTimeBy(still) }
            lifts[n] to (open == 0)
        }
        assertEquals(lifts.map { it to (it.second < 2f) }, closed)
    }

    @Test
    fun `a lift that goes up less than 2 dp closes a sheet by its content`() = closesByALiftThatGoesUpLessThan2Dp(0, { onNodeWithText("Notes") }) { topCenter + Offset(0f, 20.dp.toPx()) }

    @Test
    fun `a lift that goes up less than 2 dp closes a sheet by its handle`() = closesByALiftThatGoesUpLessThan2Dp(0, { onNodeWithTag(SHEET_HANDLE_TAG) })

    @Test
    fun `a lift that goes up less than 2 dp closes a sheet by its footer`() = closesByALiftThatGoesUpLessThan2Dp(200, { onNodeWithText("Done") })

    @Test
    fun `a lift that goes up less than 2 dp closes a sheet by a message`() = closesByALiftThatGoesUpLessThan2Dp(200, { onNodeWithText("Kept") })

    @Test
    fun `a sheet scrolled down closes by a message that leaves under the finger`() = runComposeUiTest {
        var away = 0
        val toasts = ToastState()
        setContent {
            CompositionLocalProvider(LocalToasts provides toasts) {
                LyrifyTheme { LyrifySheet(onDismiss = { away++ }, scroll = rememberScrollState(200)) { BasicText("Notes", Modifier.height(2_000.dp)) } }
            }
            LaunchedEffect(Unit) { toasts.show("Kept") }
        }
        waitUntil("the message shows", 10_000) { onAllNodes(hasText("Kept")).fetchSemanticsNodes().isNotEmpty() }
        val at = onNodeWithText("Kept").fetchSemanticsNode().boundsInRoot.center
        pullBy(onNodeWithContentDescription("Close sheet"), { at }, List(20) { 8 * density.density }) {
            mainClock.advanceTimeBy(3_300)
            waitForIdle()
            mainClock.advanceTimeBy(200)
            onNodeWithText("Kept").assertDoesNotExist()
            assertEquals(0, away, "before the lift")
        }
        assertEquals(1, away)
    }

    @Test
    fun `a sheet at work pulled by its strip follows the finger and goes back up unanswered`() = runComposeUiTest {
        var away = 0
        var busy by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme { LyrifySheet(onDismiss = { away++ }, dismissible = !busy) { BasicText("Notes", Modifier.height(400.dp)) } }
            }
        }
        waitForIdle()
        val notes = onNodeWithText("Notes")
        fun top() = notes.getUnclippedBoundsInRoot().top
        val rest = top()
        // At work it has no handle to find: the strip's middle is 13 dp over the content.
        val strip: TouchInjectionScope.() -> Offset = { topCenter - Offset(0f, 13.dp.toPx()) }
        val closing = pulls.filter { (_, _, closes) -> closes }
        for (still in listOf(0L, 100L)) {
            val seen = closing.associate { (pull, moves) ->
                var held = rest
                pullBy(notes, strip, moves.map { it * density.density }) {
                    held = top()
                    mainClock.advanceTimeBy(still)
                }
                pull to listOf(held - rest > 20.dp, top() - rest < 1.dp, away == 0)
            }
            assertEquals(closing.associate { (pull) -> pull to listOf(true, true, true) }, seen, "still for $still ms: followed the finger, back up, unanswered")
        }

        fun pullAsTheWorkEnds(moves: List<Int>) {
            busy = true
            waitForIdle()
            mainClock.advanceTimeBy(100)
            pullBy(notes, strip, moves.map { it * density.density }) {
                busy = false
                waitForIdle()
                mainClock.advanceTimeBy(100)
            }
        }
        // The work ends under a finger that moved up and holds still: the sheet goes back up. Without the move up that pull puts it away.
        val pull = closing.first().second
        pullAsTheWorkEnds(pull + List(5) { -2 })
        assertEquals(true to 0, (top() - rest < 1.dp) to away)
        pullAsTheWorkEnds(pull)
        assertEquals(1, away)
    }

    @Test
    fun `a friend's postcard draws on the iPhone in the colour Android gives them`() = runComposeUiTest {
        // A friend's colour is from their id's hash, the JVM's on both phones: "out-f1"'s is below zero.
        assertEquals(FriendColors[5], friendColor("f1"))
        assertEquals(FriendColors[4], friendColor("out-f1"))
        val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
        val graph = object : UiGraph by IosUiGraph {
            override val songFiles = NoSongFiles
        }
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                LyrifyTheme { KeptPostcard(Received("m1", "f1", 5, Card(CardKind.SONG, listOf(lantern))), "Wren", friendColor("f1"), matcher = null, tilt = 0f, onOpen = {}, onPlay = {}) }
            }
        }
        onNodeWithText("From Wren").assertExists()
        onNodeWithText("NEW").assertExists()
    }
}

/**
 * A flick's moves in dp, 47 in all: over 40 ms short of the touch slop, over 100 till the lift and quick at the end. It
 * guards against a speed lost at the slop (two of Compose's drag settings off), not against a finger misread inside what
 * follows it: there its moves before the slop read enough.
 */
internal val GENTLE_FLICK = listOf(1, 1, 2, 3, 4, 6, 8, 10, 12)

/** Does [act] at every frame until a rising sheet's card, whose top edge is 9 dp over its handle, is on the screen. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.untilInSight(act: () -> Unit) {
    var times = 0
    while (times < 60 && onNodeWithTag(SHEET_HANDLE_TAG).getUnclippedBoundsInRoot().top - 9.dp >= onNodeWithContentDescription("Close sheet").getUnclippedBoundsInRoot().bottom) {
        act()
        mainClock.advanceTimeByFrame()
        times++
    }
    assertTrue(times in 1..59, "$times times before it was in sight")
}

/**
 * A finger down on [node] at [from], moved [way] by each of [moves] in px, a frame of 16 ms each, and lifted. What it drags
 * is laid out after each move, as on a phone: moves sent in one go all meet it where it was at first. [held] runs before
 * the lift and the moves [back] just before that.
 */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.pullBy(node: SemanticsNodeInteraction, from: TouchInjectionScope.() -> Offset, moves: List<Float>, way: Offset = Offset(0f, 1f), back: List<Float> = emptyList(), held: () -> Unit = {}) {
    mainClock.autoAdvance = false
    try {
        node.performTouchInput { down(from()) }
        fun move(by: Float) {
            node.performTouchInput { moveBy(way * by) }
            waitForIdle()
        }
        moves.forEach(::move)
        held()
        back.forEach(::move)
        // Not in the finally: with the sheet already gone it would throw over what failed first.
        node.performTouchInput { up() }
    } finally {
        mainClock.autoAdvance = true
    }
    waitForIdle()
}

/** A test on the smallest iPhone's screen, 375 by 667 dp, its text [fontScale] as large: a song's sheet has more than fits it. */
@OptIn(ExperimentalTestApi::class)
internal fun onASmallPhone(fontScale: Float = 1f, test: suspend ComposeUiTest.() -> Unit) = runSkikoComposeUiTest(Size(750f, 1334f), Density(2f, fontScale)) { test() }

/** What scrolls in a song's sheet and in the player's menu, and in it the head with the song's [title] and a tile. */
internal val sheetContent = hasScrollAction() and hasAnyDescendant(hasText("Add to…"))
internal fun sheetHead(title: String) = hasText(title) and hasAnyAncestor(sheetContent)
internal val sheetTile = hasText("Add to…") and hasAnyAncestor(sheetContent)

/** A finger's drag down by [px] from the middle of [from], in 500 ms, still for [rest] ms before the lift. */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.dragDown(from: SemanticsMatcher, px: Float, rest: Long = 0) = pullBy(onNode(from), { center }, List(31) { px / 31 }) { mainClock.advanceTimeBy(rest) }

/** The open sheet closes by a drag down over [part] of the screen, begun at [from], the finger still for [rest] ms before the lift. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.closesByADrag(from: SemanticsMatcher, part: Float = 0.5f, rest: Long = 0) {
    val scrim = hasContentDescription("Close sheet")
    dragDown(from, onNode(scrim).fetchSemanticsNode().boundsInRoot.height * part, rest)
    waitUntil("the sheet stays", 10_000) { onAllNodes(scrim).fetchSemanticsNodes().isEmpty() }
}

/** The open sheet, scrolled to its end, scrolls back by a drag down over a third of that, and stays where it is. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.scrollsBeforeItCloses() {
    fun at() = onNode(sheetContent).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
    fun top() = onNodeWithTag(SHEET_HANDLE_TAG).getUnclippedBoundsInRoot().top
    val end = at().maxValue()
    assertTrue(end > 120, "only $end px to scroll")
    onNode(sheetContent).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, end) }
    waitForIdle()
    assertEquals(end, at().value(), 1f, "at its end")
    val before = top()
    dragDown(sheetContent, end / 3)
    assertTrue(at().value() < end - 20, "it did not scroll: ${at().value()} of $end")
    onNodeWithContentDescription("Close sheet").assertExists()
    assertEquals(before, top())
}
