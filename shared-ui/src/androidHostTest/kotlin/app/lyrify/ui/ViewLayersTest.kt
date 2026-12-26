package app.lyrify.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.lyrify.settings.DockTab
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The shell's layers, put together as the phones' shells do but with plain colours for content and no app behind them: a
 * back swipe from a page to the player it was opened from, asked by where each is drawn, frame by frame. Every colour is
 * its own: the player red with an orange cover and a white mark on it, the pages blue, each a blue of its own, the library
 * black, the bar green. The clock and the main thread's queue are the test's own and
 * go 16 ms on with each frame; [look] draws the window as it stands then.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewLayersTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val nav = Navigator(NavState.start(DockTab.LIBRARY))

    private val swipe = BackSwipe()
    private var dockTaps = 0
    private var rowTaps = 0
    private var playerTaps = 0

    @Composable
    private fun Shell() {
        val state = nav.state
        val barTop = remember { Kept(Float.NaN) }
        val pages = remember { SeekableTransitionState(pageLayerOf(state)) }
        val slot = bottomSlot(false, state.chrome, false, fullScreen = state.views.isNotEmpty())
        val barOnScreen = slot == BottomSlot.BAR_AND_DOCK
        val still = rememberChromeStill(slot != BottomSlot.NONE, state.views, barOnScreen, false)
        PagesBack(nav, pages, swipe, false)
        SharedTransitionLayout(Modifier.fillMaxSize().background(Color.Black)) {
            val overViews = swipe.taking is BackTaking.Pages
            Box(Modifier.fillMaxSize().zIndex(if (overViews) 2f else 0f).backPeek(swipe) { overViews }.inertUnless { swipe.pagesTakeTouches(nav.state) }) {
                PageLayers(pages, swipe, rtl = false, reduced = false) { shown ->
                    when (shown.stack.lastOrNull()) {
                        null -> Box(Modifier.fillMaxSize().background(if (shown.tab == DockTab.LIBRARY) Color.Black else Color(0, 0, 80)))
                        is Page.Album -> Box(Modifier.fillMaxSize().background(Color(0, 0, 160)))
                        is Page.ForYou -> Box(Modifier.fillMaxSize().background(Color(0, 0, 205)))
                        // Its Back and a row, by [BACK] and [ROW].
                        else -> Box(Modifier.fillMaxSize().background(Color.Blue)) {
                            Box(Modifier.fillMaxWidth().height(100.dp).clickable { nav.back() })
                            Box(Modifier.padding(top = 300.dp).fillMaxWidth().height(100.dp).clickable { rowTaps++ })
                        }
                    }
                }
                BottomChrome(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    barTop = barTop,
                    slot = slot,
                    still = still,
                    previewed = overViews,
                    hidden = false,
                    selection = null,
                    bar = {
                        // Its two ends of the player's transform are NowBar's: empty stand-ins of the bar's and the cover's size.
                        Box(Modifier.fillMaxWidth().height(64.dp).background(Color.Green)) {
                            Box(Modifier.matchParentSize().then(containerBounds(LocalContainer.current)))
                            Box(Modifier.padding(12.dp).size(40.dp).background(Color(255, 128, 0))) { Box(Modifier.matchParentSize().then(containerCover(LocalContainer.current))) }
                        }
                    },
                    dock = { Box(Modifier.fillMaxWidth().height(56.dp).background(Color(0, 90, 0)).clickable { dockTaps++ }) },
                )
            }
            if (overViews) Box(Modifier.fillMaxSize().zIndex(1.5f).drawBehind { drawRect(Color.Black, alpha = backPeek(swipe.progress, swipe.fromLeft, size.width).dim) })
            ViewsBack(nav, swipe, false)
            ViewLayers(state.views, (swipe.taking as? BackTaking.Pages)?.views.orEmpty(), barOnScreen, swipe, false, barTop) {
                Box(Modifier.fillMaxSize().background(Color.Red).clickable { playerTaps++ }) {
                    Box(Modifier.padding(40.dp).size(320.dp).then(containerCover(LocalContainer.current)).background(Color(255, 128, 0)))
                    Box(Modifier.padding(80.dp).size(100.dp).background(Color.White))
                }
            }
        }
    }

    /**
     * What one frame shows: where the [player], the covers and the [bar] with its dock are drawn (left, top, right,
     * bottom), how much of the [page], of its bar ([onBar]) and of the [mark] on the player's cover is seen, 0 to 255.
     */
    private data class Look(val player: List<Int>?, val covers: List<Int>?, val bar: List<Int>?, val page: Int, val onBar: Int, val mark: Int)

    /** Asked of the window itself: a test's own pictures wait for idle first. */
    private fun look(): Look {
        val window = compose.activity.window.decorView
        val picture = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        window.draw(Canvas(picture))
        val pixels = IntArray(picture.width * picture.height).also { picture.getPixels(it, 0, picture.width, 0, 0, picture.width, picture.height) }
        fun where(drawn: (Int, Int, Int) -> Boolean): List<Int>? {
            val found = pixels.indices.filter { drawn(AndroidColor.red(pixels[it]), AndroidColor.green(pixels[it]), AndroidColor.blue(pixels[it])) }
            if (found.isEmpty()) return null
            return listOf(found.minOf { it % picture.width }, found.first() / picture.width, found.maxOf { it % picture.width } + 1, found.last() / picture.width + 1)
        }
        return Look(
            player = where { r, g, _ -> r > 24 && g * 4 < r },
            covers = where { r, g, b -> r > 24 && b * 4 < r && g * 10 in r * 4..r * 6 },
            bar = where { r, g, _ -> g > 60 && r * 3 < g },
            page = AndroidColor.blue(picture.getPixel(206, 600)),
            onBar = AndroidColor.green(picture.getPixel(206, 795)),
            mark = AndroidColor.blue(picture.getPixel(130, 130)).coerceAtMost(AndroidColor.red(picture.getPixel(130, 130))),
        )
    }

    /** [move], then what is drawn once all rests. */
    private fun rested(move: () -> Unit): Look {
        compose.mainClock.autoAdvance = true
        compose.runOnUiThread(move)
        compose.waitForIdle()
        return look()
    }

    /** [move], then what each of the next [count] frames draws, never waiting for idle. */
    private fun moving(count: Int = 60, move: () -> Unit): List<Look> {
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread(move)
        return List(count) {
            compose.mainClock.advanceTimeByFrame()
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            look()
        }
    }

    private fun tap(y: Float) {
        val now = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { compose.activity.window.decorView.dispatchTouchEvent(MotionEvent.obtain(now, now, it, 206f, y, 0)) }
    }

    private fun halfABackSwipe() {
        val back = compose.activity.onBackPressedDispatcher
        back.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
        back.dispatchOnBackProgressed(BackEventCompat(200f, 400f, 0.5f, BackEventCompat.EDGE_LEFT))
    }

    private fun giveUp() = compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled()

    private fun letGo() = compose.activity.onBackPressedDispatcher.onBackPressed()

    /** The library with its bar and dock. */
    private fun show(): Look {
        compose.setContent { LyrifyTheme { CompositionLocalProvider(LocalToasts provides remember { ToastState() }) { Shell() } } }
        return rested {}
    }

    /** The artist page, opened from the player: what is drawn once it rests. */
    private fun pageFromThePlayer(): Look {
        show()
        rested { nav.show(FullScreen.Player) }
        return rested { nav.open(Page.Artist("Wren")) }
    }

    /**
     * A half swipe begun while the artist page, opened from the player that lies there now, still comes in holds it as one
     * from rest does: the page finishes coming in under the finger, and the player, on its way back, stays under it.
     */
    private fun assertHeldWholeWhileItComesIn() {
        val page = rested { nav.open(Page.Artist("Wren")) }
        val held = moving { halfABackSwipe() }.last()
        assertEquals("from rest the page is whole", 255, held.page)
        rested { giveUp() }
        rested { letGo() }
        // The shell has not heard of the page yet: the swipe is the player's, which closes, so nothing is held.
        moving(1) { nav.open(Page.Artist("Wren")) }
        assertEquals("begun 1 frame after it was opened", page, moving { halfABackSwipe() }.last())
        assertEquals("nothing is held", null, swipe.taking)
        // Before it is drawn at all, on its way, then whole with the player still leaving.
        listOf(2, 5, 12, 20).forEach { frames ->
            rested { giveUp() }
            rested { letGo() }
            moving(frames) { nav.open(Page.Artist("Wren")) }
            val swiped = moving { halfABackSwipe() }
            assertEquals("begun $frames frames after it was opened", held, swiped.last())
            assertEquals("begun $frames frames after it was opened, once whole it and its bar lie over the player", setOf(255 to 255), swiped.dropWhile { it.page < 255 }.map { it.page to it.onBar }.toSet())
            assertEquals("begun $frames frames after it was opened, once whole it hides the player's cover", setOf(held.covers), swiped.filter { it.page == 255 }.map { it.covers }.toSet())
        }
    }

    /** The player on its way into the bar: [frames] from the first that draws it anywhere but over the whole screen. */
    private fun close(frames: List<Look>): List<Look> {
        val moves = frames.dropWhile { it.player == WHOLE }
        // Then at rest: the page let go of first makes one start later than another.
        return moves.take(moves.indexOfLast { it != moves.last() } + 1)
    }

    /** The page fades off the player evenly and its bar with it: the player is never cut or covered, nor what lies on its cover hidden. */
    private fun assertFadesOffThePlayer(frames: List<Look>) {
        frames.forEachIndexed { at, it ->
            assertEquals("frame $at, the player: $it", WHOLE, it.player)
            assertNear("frame $at, what the page lets through of the mark on the cover: $it", 255 - it.page, it.mark)
            assertNear("frame $at, the page's bar goes with it: $it", it.page, it.onBar)
        }
        frames.zipWithNext().forEachIndexed { at, (one, next) -> assertTrue("frame ${at + 1}, the page goes from ${one.page} to ${next.page}", one.page - next.page in 0..STEP) }
    }

    private fun assertNear(said: String, expected: Int, actual: Int) = assertTrue("$said, wanted about $expected", actual in expected - NEAR..expected + NEAR)

    /** How the player closes into the bar over the library by one plain Back, before any page was opened. */
    private fun plainClose(): List<Look> {
        rested { nav.show(FullScreen.Player) }
        return close(moving { letGo() }).also { assertTrue("it moves", it.size > 5) }
    }

    @Test
    fun aBackSwipeHeldOverThePlayerRests() {
        pageFromThePlayer()
        val held = moving { halfABackSwipe() }.last()
        assertEquals("the player lies under the page", WHOLE, held.player)
        assertEquals("the page is whole", 255, held.page)
        compose.mainClock.autoAdvance = true
        assertTrue("held, it comes to rest", runCatching { compose.waitForIdle() }.isSuccess)
        assertEquals("nothing moves under a still finger", held, look())
    }

    @Test
    fun aSwipeBegunWhileThePageComesInHoldsItWhole() {
        show()
        rested { nav.show(FullScreen.Player) }
        assertHeldWholeWhileItComesIn()
    }

    @Test
    fun aSwipeBegunWhileThePageComesInOverAnotherHoldsItWhole() {
        show()
        rested { nav.open(Page.Album("Tide")) }
        rested { nav.show(FullScreen.Player) }
        assertHeldWholeWhileItComesIn()
    }

    @Test
    fun aSwipeBegunWhileTheLastOneStillEndsHoldsWhatOneFromRestDoes() {
        pageFromThePlayer()
        val page = moving { halfABackSwipe() }.last()
        rested { giveUp() }
        rested { nav.open(Page.Album("Tide")) }
        moving(count = 5) { letGo() }
        assertTrue("the album still goes", swipe.taking is BackTaking.Page)
        assertEquals("the page under it, over the player", page, moving { halfABackSwipe() }.last())
        rested { letGo() }
        val player = moving { halfABackSwipe() }.last()
        rested { giveUp() }
        rested { nav.open(Page.Artist("Wren")) }
        moving(count = 5) { letGo() }
        assertTrue("the page still fades", swipe.taking is BackTaking.Pages)
        assertEquals("the player under it", player, moving { halfABackSwipe() }.last())
    }

    @Test
    fun letGoThePageFadesOffThePlayer() {
        pageFromThePlayer()
        moving { halfABackSwipe() }
        val gone = moving { letGo() }
        assertEquals(listOf(FullScreen.Player), nav.state.views)
        assertEquals("under it is the tab's root", emptyList<Page>(), nav.state.pages)
        assertEquals("the page is gone", 0, gone.last().page)
        assertFadesOffThePlayer(gone.take(gone.indexOfFirst { it.page == 0 } + 1))
        assertEquals("then only the player is drawn", setOf(WHOLE), gone.map { it.player }.toSet())
        assertEquals("the swipe is over", null, swipe.taking)
    }

    @Test
    fun whatIsOpenedMeanwhileThePageTheAppIsOnIsDrawnOnceTheSwipeIsOver() {
        val page = pageFromThePlayer()
        val onIt = listOf(Page.Artist("Wren"))
        // By a second finger on the held page's dock or one of its rows, or by a notification.
        val moves = listOf<Pair<String, () -> Unit>>("a tab" to { nav.select(DockTab.PLAYLISTS) }, "an album" to { nav.open(Page.Album("Tide")) }, "a notification's page" to { nav.open(Page.ForYou) })
        moves.forEachIndexed { at, (what, open) ->
            moving { halfABackSwipe() }
            moving(5, open)
            assertEquals("$what opened, let go: Back goes from it to the page", page, rested { letGo() })
            assertEquals("$what opened, let go", onIt to emptyList<FullScreen>(), nav.state.pages to nav.state.views)
            rested { tap(ROW) }
            assertEquals("$what opened, let go: the page takes taps", at + 1, rowTaps)
            val asked = rested(open)
            rested { letGo() }
            moving { halfABackSwipe() }
            moving(5, open)
            assertEquals("$what opened, given up", asked, rested { giveUp() })
            assertEquals("$what closed again", page, rested { letGo() })
        }
        moving(5) { letGo() }
        val fades = moving { nav.open(Page.Album("Tide")) }
        assertFadesOffThePlayer(fades.take(fades.indexOfFirst { it.page == 0 } + 1))
        // Then the player closes into the bar: with its cover below where a page's colour is read, the page is seen there.
        val uncovered = fades.drop(fades.indexOfFirst { it.page == 0 }).filter { it.covers.orEmpty().getOrElse(1) { 0 } > 620 }
        assertEquals("an album opened as the page fades is there whole at once", setOf(160), uncovered.map { it.page }.toSet())
        assertEquals("an album opened as the page fades", listOf(Page.Album("Tide")) to emptyList<FullScreen>(), nav.state.pages to nav.state.views)
        rested { letGo() }
        assertEquals("the page opened from the player again", page, rested { nav.open(Page.Artist("Wren")) })
        moving(5) { letGo() }
        assertEquals("the page opened again as it fades", page, rested { nav.open(Page.Artist("Wren")) })
        assertEquals("the page opened again as it fades", onIt, nav.state.pages)
    }

    @Test
    fun letGoWhileThePlayerIsStillOnItsWayBackItNeverGoesDownAgain() {
        pageFromThePlayer()
        rested { letGo() }
        moving(5) { nav.open(Page.Artist("Wren")) }
        val back = moving { letGo() }
        assertEquals("the player alone", 0 to WHOLE, back.last().let { it.page to it.player })
        assertEquals("the swipe is over", null, swipe.taking)
        val seen = back.dropWhile { it.player == null }
        assertTrue("the player is seen before the page is half gone: ${seen.first()}", seen.first().onBar > 128)
        val tops = seen.map { it.player?.get(1) }
        assertEquals("frames without the player once it was seen, of $tops", 0, tops.count { it == null })
        assertTrue("it is seen on its way: $tops", tops.first() != 0)
        assertTrue("the player's top only rises: $tops", tops.filterNotNull().zipWithNext().all { (one, next) -> next <= one })
    }

    @Test
    fun givenUpThePageIsBackAndNothingMovesAfter() {
        val page = pageFromThePlayer()
        moving { halfABackSwipe() }
        val back = moving { giveUp() }
        assertEquals("the page and its bar are whole all the way", setOf(255 to 255), back.map { it.page to it.onBar }.toSet())
        assertEquals("once it is back, only it is drawn", setOf(page), back.dropWhile { it != page }.toSet())
        assertEquals(emptyList<FullScreen>(), nav.state.views)
    }

    @Test
    fun givenUpOverAViewThatRoseTheBarNeverRisesAgain() {
        show()
        rested { nav.show(FullScreen.CampRecap("wren")) }
        rested { nav.open(Page.CampRecaps) }
        moving { halfABackSwipe() }
        assertEquals("the page and its bar are whole all the way", setOf(255 to 255), moving { giveUp() }.map { it.page to it.onBar }.toSet())
    }

    @Test
    fun aSecondSwipeBeforeThePageIsBackShowsThePlayerUnderItAgain() {
        val page = pageFromThePlayer()
        val held = moving { halfABackSwipe() }.last()
        moving(count = 3) { giveUp() }
        assertTrue("the page is still on its way", swipe.taking is BackTaking.Pages)
        assertEquals("held again", held, moving { halfABackSwipe() }.last())
        assertEquals("once it is back, only it is drawn", setOf(page), moving { giveUp() }.dropWhile { it != page }.toSet())
    }

    @Test
    fun givenUpWhileThePlayerStillLeavesThePageIsBackAndNothingMovesAfter() {
        val page = pageFromThePlayer()
        rested { nav.back() }
        moving(count = 5) { nav.open(Page.Artist("Wren")) }
        moving(count = 10) { halfABackSwipe() }
        assertEquals("once it is back, only it is drawn", setOf(page), moving { giveUp() }.dropWhile { it != page }.toSet())
    }

    @Test
    fun twoQuickBacksThePageFadesThenThePlayerClosesAsByOne() {
        val library = show()
        val plain = plainClose()
        rested { nav.show(FullScreen.Player) }
        rested { nav.open(Page.Artist("Wren")) }
        moving(count = 7) { letGo() }
        val both = moving { letGo() }
        assertFadesOffThePlayer(both.take(both.indexOfFirst { it.page == 0 } + 1))
        assertEquals("the player's way into the bar", plain, close(both))
        assertEquals("the library is left", library, both.last())
        assertEquals("the swipe is over", null, swipe.taking)
    }

    @Test
    fun closedBeforeThePageHasFadedThePlayerClosesAsByOneBack() {
        show()
        val plain = plainClose()
        rested { nav.show(FullScreen.Player) }
        rested { nav.open(Page.Artist("Wren")) }
        moving(count = 3) { letGo() }
        val both = moving { nav.close(FullScreen.Player) }
        assertFadesOffThePlayer(both.take(both.indexOfFirst { it.page == 0 } + 1))
        assertEquals("the player's way into the bar", plain, close(both))
    }

    @Test
    fun aBackThenAQuickSwipeThePlayerIsNeverCoveredAndOpensAgain() {
        val library = show()
        val player = rested { nav.show(FullScreen.Player) }
        rested { nav.open(Page.Artist("Wren")) }
        moving(count = 7) { letGo() }
        val first = moving(count = 3) { halfABackSwipe() }
        val both = first + moving { letGo() }
        assertFadesOffThePlayer(both.take(both.indexOfFirst { it.page == 0 } + 1))
        assertEquals("the library is left", library, both.last())
        assertEquals("the swipe is over", null, swipe.taking)
        assertEquals("opened again", player, rested { nav.show(FullScreen.Player) })
    }

    @Test
    fun afterASwipeThePlayerStillClosesIntoTheBar() {
        show()
        val plain = plainClose()
        rested { nav.show(FullScreen.Player) }
        rested { nav.open(Page.Artist("Wren")) }
        moving { halfABackSwipe() }
        moving { giveUp() }
        moving { halfABackSwipe() }
        moving { letGo() }
        assertEquals("the player's way into the bar", plain, close(moving { letGo() }))
    }

    @Test
    fun aPageLetGoOfTakesNoTapNorDoesThePlayerThroughIt() {
        pageFromThePlayer()
        moving(count = 3) { tap(ROW) }
        moving(count = 3) { tap(DOCK) }
        assertEquals("at rest its row and its dock do", listOf(1, 1, 0), listOf(rowTaps, dockTaps, playerTaps))
        moving(count = 3) { letGo() }
        moving(count = 2) { tap(ROW) }
        moving(count = 2) { tap(DOCK) }
        moving(count = 2) { tap(BACK) }
        assertEquals("on its way out nothing does", listOf(1, 1, 0), listOf(rowTaps, dockTaps, playerTaps))
        assertEquals("its Back closes no player", listOf(FullScreen.Player), nav.state.views)
        moving(count = 1) { nav.close(FullScreen.Player) }
        moving(count = 2) { tap(ROW) }
        assertTrue("it still fades", swipe.taking is BackTaking.Pages)
        assertEquals("nor with the player closed under it", 1, rowTaps)
    }

    private companion object {
        val WHOLE = listOf(0, 0, 412, 915)

        // Down the middle of the window: a page's Back and its row, the dock.
        const val BACK = 50f
        const val ROW = 350f
        const val DOCK = 875f

        // How far a drawn colour may lie from the one meant: the dim over the player and the rounding of two layers.
        const val NEAR = 12

        // The most a page may fade in one frame, of 255: a cut or a skipped fade is far more.
        const val STEP = 40
    }
}
