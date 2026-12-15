package app.lyrify.ui

import android.content.ComponentName
import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.library.SongRef
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.settings.ThemeChoice
import coil3.annotation.ExperimentalCoilApi
import coil3.EventListener
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.compose.AsyncImagePainter
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import coil3.imageLoader
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The real player and full lyrics, and the Now bar's swipe that opens the player, as the area council on 4.4 (u2) asked of
 * their smoothness: what each draws on Android 11, what waits for the disk, what a first frame holds, and which gestures
 * open it. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class PlayerViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val songs = listOf(TITLE, NEXT).map { SongRef("/storage/emulated/0/Music/Made up/$it") }

    @Test
    @Config(sdk = [30])
    fun onAndroid11ThePlayersAndFullLyricsBackdropsAreASoftGradientNeverTheSmallCoverBlownUp() {
        // Android 11 has no blur (Modifier.blur does nothing below 12): the 192 px cover would show sharp, 1.5 times the width.
        assertEquals(listOf(0, 0), backdropsAsked())
    }

    @Test
    fun fromAndroid12TheBackdropsAreTheCoverBlurred() {
        assertEquals(listOf(1, 1), backdropsAsked())
    }

    @Test
    @OptIn(ExperimentalCoilApi::class)
    fun aSongWhoseSmallCoverIsInMemoryShowsInTheBackdropAtOnceAndOneThatIsNotFadesIn() {
        // Read ahead before a skip (PW3): the next song's small cover is in memory, so no frame shows the song before it.
        val ahead = backdropCoverKey(SongArt(songs[1].path))
        compose.activity.imageLoader.memoryCache!!.set(ahead, MemoryCache.Value(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImage()))
        var path by mutableStateOf(songs[0].path)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell {
                // Each song's cover a colour of its own.
                CompositionLocalProvider(LocalInspectionMode provides true, LocalAsyncImagePreviewHandler provides AsyncImagePreviewHandler { _, request -> AsyncImagePainter.State.Loading(ColorPainter(if ((request.data as SongArt).path == songs[1].path) Color.Blue else Color.Red)) }) {
                    Backdrop(path, null)
                }
            }
        }
        fun glow(): Int = compose.onRoot().captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 2, it.height / 20) }
        // The first frame whose glow is not [from]'s, frame by frame: when the change starts depends on the main looper.
        fun firstChange(from: Int): Int {
            var frames = 0
            var now = from
            while (now == from && frames++ < 30) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.mainClock.advanceTimeByFrame()
                now = glow()
            }
            return now
        }
        try {
            compose.mainClock.advanceTimeBy(1_000)
            path = songs[1].path
            val snapped = firstChange(glow())
            compose.mainClock.advanceTimeBy(1_000)
            assertEquals("no frame half way from the song before", glow(), snapped)
            path = songs[0].path
            val fading = firstChange(glow())
            compose.mainClock.advanceTimeBy(1_000)
            assertNotEquals("a cover not in memory fades in", glow(), fading)
        } finally {
            compose.activity.imageLoader.memoryCache!!.remove(ahead)
        }
    }

    @Test
    fun theShellReadsTheNextSongsCoversIntoMemoryAheadOfASkipWithNeitherThePlayerNorTheNowBarDrawn() {
        load()
        val before = compose.activity.imageLoader
        val loader = pixelCovers()
        SingletonImageLoader.setUnsafe(loader)
        // The shell asks the session's controller: here the service binds to nothing (ReorderHandleTest).
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        try {
            compose.setContent { Shell { rememberOwnNow() } }
            compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); loader.memoryCache!![backdropCoverKey(SongArt(songs[0].path))] != null }
            compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); loader.memoryCache!![backdropCoverKey(SongArt(songs[1].path))] != null }
        } finally {
            SingletonImageLoader.setUnsafe(before)
        }
    }

    @Test
    fun theNowBarAloneReadsOnlyItsOwnSmallCoverNeverThePlayersOne() {
        // The shell reads the player's cover ahead (PW3): one read in the Now bar too was the same cover read twice.
        val before = compose.activity.imageLoader
        val started = ConcurrentHashMap.newKeySet<ImageRequest>()
        val ended = ConcurrentHashMap.newKeySet<ImageRequest>()
        val loader = pixelCovers(object : EventListener() {
            override fun onStart(request: ImageRequest) { started += request }
            override fun onSuccess(request: ImageRequest, result: SuccessResult) { ended += request }
            override fun onError(request: ImageRequest, result: ErrorResult) { ended += request }
            override fun onCancel(request: ImageRequest) { ended += request }
        })
        SingletonImageLoader.setUnsafe(loader)
        val art = SongArt(songs[0].path)
        try {
            compose.setContent { Shell { NowBar(NowBarShows.Own(OwnNow("Paper Lantern", "Kit Calloway", art, playing = true)), LedgerState(), other = null, onOpen = {}, onPlayPause = {}) } }
            compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); loader.memoryCache!![barCoverKey(art)] != null }
            compose.waitForIdle()
            // Every read the bar started has ended, so a read of the player's cover would be in memory by now.
            compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); ended.containsAll(started) }
            assertEquals(setOf(barCoverKey(art)), loader.memoryCache!!.keys.filter { it.key == coverKey(art) }.toSet())
        } finally {
            SingletonImageLoader.setUnsafe(before)
        }
    }

    @Test
    fun onTheDarkThemeAPressOnAFilledButtonOrAPlayCircleWashesItInItsOwnInkNotThePagesWhichIsItsFill() {
        load()
        val connection = PlayerGraph.connection(compose.activity)
        val ui = connection.ui.value!!
        var chrome: ChromeColors? = null
        compose.setContent {
            Shell {
                LyrifyTheme(DisplaySettings(ThemeChoice.DARK)) {
                    chrome = LocalChromeColors.current
                    Column {
                        LyrifyButton("Made-up action", onClick = {})
                        MainRow(ui, Settings(), connection)
                        NowBar(NowBarShows.Own(OwnNow("Paper Lantern", "Kit Calloway", null, playing = true)), LedgerState(), other = null, onOpen = {}, onPlayPause = {})
                        LyrifyChip(selected = false, onClick = {}, role = Role.Button) { Text("Made-up chip") }
                    }
                }
            }
        }
        // The page's ink is the dark theme's light fill itself: a press in it showed nothing.
        assertTrue(contrast(DarkColors.onBackground, chrome!!.action) < 1.1f)
        val inset = with(compose.density) { 6.dp.roundToPx() }
        fun fill(node: SemanticsNodeInteraction): Color = node.captureToImage().asAndroidBitmap().let { Color(it.getPixel(inset, it.height / 2)) }
        fun toInk(color: Color, ink: Color): Float = abs(color.red - ink.red) + abs(color.green - ink.green) + abs(color.blue - ink.blue)
        val faint = mutableListOf<String>()
        // A chip has no ink of its own: its press is in the page's.
        for ((control, ink) in listOf(
            compose.onNodeWithText("Made-up action") to chrome!!.onAction,
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.player_play)) to chrome!!.onAction,
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.nowbar_pause)) to chrome!!.onAction,
            compose.onNodeWithText("Made-up chip") to DarkColors.onBackground,
        )) {
            val rest = fill(control)
            // The play circles make their press feedback at the first touch, drawn here from the second: two presses each.
            var pressed = rest
            repeat(2) {
                control.performTouchInput { down(center) }
                compose.mainClock.advanceTimeBy(500)
                pressed = fill(control)
                control.performTouchInput { cancel() }
                compose.mainClock.advanceTimeBy(1_000)
            }
            if (toInk(pressed, ink) > toInk(rest, ink) - 0.1f) faint += "${control.fetchSemanticsNode().config.run { getOrNull(SemanticsProperties.ContentDescription) ?: getOrNull(SemanticsProperties.Text) }}: $rest pressed is $pressed"
        }
        assertEquals(emptyList<String>(), faint)
    }

    @Test
    fun theFirstFrameOfAnOpenIsThePlayerItselfNeverAnEmptyPageWhileTheSettingsAreRead() {
        // The council (u2, P3-6): the settings were read again as it opened, so its first frame was a blank page and the
        // whole player was composed in the second frame of the card growing out of the Now bar.
        load()
        compose.mainClock.autoAdvance = false
        compose.setContent { Shell { PlayerView(Settings()) } }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.player_play)).assertExists()
        compose.onNodeWithText(TITLE).assertExists()
    }

    @Test
    fun aTapOnTheCoverTurnsItAtOnceWhileTheSettingsAreStillBeingWritten() {
        // The council (u2, P2-2): the side was read back from the settings, so the turn waited for the disk, and a busy one
        // (a library read, a backup) held the tap back. Here the settings' file is held by another write the whole time.
        load()
        val store = Lyrify.settings(compose.activity)
        compose.setContent {
            Shell {
                val settings = remember { store.settings }.collectAsState(null).value
                if (settings != null) PlayerView(settings)
            }
        }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.player_play)).assertExists()
        val holding = CountDownLatch(1)
        val held = CountDownLatch(1)
        val writer = thread { runBlocking { store.update { holding.countDown(); held.await(); it } } }
        assertTrue(holding.await(10, TimeUnit.SECONDS))
        try {
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.player_cover, TITLE)).performClick()
            compose.mainClock.advanceTimeBy(FLIP_SETTLED_MS)
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.player_show_cover, TITLE)).assertExists()
        } finally {
            held.countDown()
            writer.join()
            // Back to the cover for the tests after this one, off the main thread: the flip's own write, queued before this
            // one, runs its change on the main thread (DataStore runs a change in its caller's context).
            val reset = thread { runBlocking { store.update { it.copy(playerUi = it.playerUi.copy(showLyrics = false)) } } }
            compose.waitUntil(10_000) { !reset.isAlive }
        }
    }

    @Test
    fun anOlderTurnsWriteComingBackNeverTurnsTheCoverBackWhileANewerOneIsStillBeingWritten() {
        // The lane's review (Grok, u2fix): turned to the lyrics and back while the settings were busy, the first write
        // coming back turned the player to the lyrics again. Round 2 (Grok): driven by the settings' own file, as the
        // player reads it; the shell's settings only give its first side.
        load()
        val store = Lyrify.settings(compose.activity)
        compose.setContent { Shell { PlayerView(Settings()) } }
        val first = CountDownLatch(1)
        val firstHeld = CountDownLatch(1)
        val writer = thread { runBlocking { store.update { first.countDown(); firstHeld.await(); it } } }
        assertTrue(first.await(10, TimeUnit.SECONDS))
        val cover = compose.activity.getString(R.string.player_cover, TITLE)
        val lyrics = compose.activity.getString(R.string.player_show_cover, TITLE)
        // Another writer between the two turns' writes: the settings rest on the first turn's side until it lets go.
        val second = CountDownLatch(1)
        val secondHeld = CountDownLatch(1)
        var between: Job? = null
        try {
            compose.onNodeWithContentDescription(cover).performClick()
            compose.mainClock.advanceTimeBy(FLIP_SETTLED_MS)
            compose.waitForIdle()
            between = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.UNDISPATCHED) { store.update { second.countDown(); secondHeld.await(); it } }
            compose.onNodeWithContentDescription(lyrics).performClick()
            compose.mainClock.advanceTimeBy(FLIP_SETTLED_MS)
            compose.waitForIdle()
            firstHeld.countDown()
            // The first turn's write (made on the main thread) is in the file once the writer after it runs.
            compose.waitUntil(10_000) { second.count == 0L }
            assertTrue(runBlocking { store.settings.first() }.playerUi.showLyrics)
            compose.mainClock.advanceTimeBy(FLIP_SETTLED_MS)
            compose.waitForIdle()
            compose.onNodeWithContentDescription(cover).assertExists()
        } finally {
            firstHeld.countDown()
            secondHeld.countDown()
            writer.join()
            // Waited for with the main thread free: a turn's write queued before it runs its change there.
            compose.waitUntil(10_000) { between?.isCompleted != false }
            val reset = thread { runBlocking { store.update { it.copy(playerUi = it.playerUi.copy(showLyrics = false)) } } }
            compose.waitUntil(10_000) { !reset.isAlive }
        }
    }

    @Test
    fun theQueuesFirstFrameMovesItsPanelAloneAndItsSongsComeInTheFrameAfter() {
        // The council (u2, P3-5): the frame the queue started to rise in also built its whole sheet (its list, its rows),
        // so the panel's first move came late.
        load()
        compose.setContent { Shell { PlayerView(Settings()) } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val title = compose.activity.getString(R.string.queue_title)
        val panel = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title))
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.player_queue)).performClick()
        var frames = 0
        while (panel.isNotDisplayedYet() && frames++ < 10) compose.mainClock.advanceTimeByFrame()
        panel.assertExists()
        compose.onNodeWithText(title).assertDoesNotExist()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(title).assertExists()
    }

    @Test
    fun aQuickFlickUpOnTheNowBarOpensThePlayerAsALongSwipeDoesAndASlowShortOneDoesNot() {
        // The council (u2, P3-8): only a swipe past 36 dp opened it, on the lift; a quick short flick did nothing.
        var opened = 0
        compose.setContent {
            Shell {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    NowBar(NowBarShows.Own(OwnNow("Paper Lantern", "Kit Calloway", null, playing = true)), LedgerState(), other = null, onOpen = { opened++ }, onPlayPause = null)
                }
            }
        }
        val bar = compose.onNodeWithContentDescription(compose.activity.getString(R.string.nowbar_open_player, "Paper Lantern"), substring = true)
        fun swipe(dp: Int, ms: Long) {
            bar.performTouchInput { swipeUp(centerY, centerY - dp.dp.toPx(), durationMillis = ms) }
            compose.waitForIdle()
        }
        swipe(32, 400)
        assertEquals("slow and short", 0, opened)
        swipe(32, 25)
        assertEquals("a quick flick", 1, opened)
        swipe(60, 400)
        assertEquals("slow and long", 2, opened)
        // The lane's review (Grok, u2fix): a quick swipe sideways that drifts up is not a flick up.
        bar.performTouchInput { swipe(center, center + Offset(200.dp.toPx(), -30.dp.toPx()), durationMillis = 30) }
        compose.waitForIdle()
        assertEquals("quick, sideways", 2, opened)
        // Council u2, round 2 (Grok): the touch slop counts, so a slow drag opens at 36 dp, not at about 44.
        swipe(40, 400)
        assertEquals("slow, just past the distance", 3, opened)
    }

    @Test
    fun inARightToLeftLayoutTheProgressFillAndKnobGrowTogetherAndATapAtAQuarterSeeksToAQuarter() {
        // Council u2, round 2 (P2-1): with a right-to-left language set on the phone the layout mirrors, and the fill grew
        // from the left while the knob came in from the right.
        load()
        val ui = PlayerGraph.connection(compose.activity).ui.value!!.copy(positionMs = 30_000, durationMs = 100_000)
        var sought = -1L
        var highlight = Color.Unspecified
        compose.setContent {
            Shell {
                highlight = LocalBrandColors.current.highlight
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(Modifier.fillMaxWidth().testTag(BAR)) { ProgressBar(ui, onTop = true, onSeek = { sought = it }) }
                }
            }
        }
        val bar = compose.onNodeWithTag(BAR)
        val shot = bar.captureToImage().asAndroidBitmap()
        val middle = with(compose.density) { (TOUCH / 2).roundToPx() }
        val lit = (0 until shot.width).filter { x -> Color(shot.getPixel(x, middle)).let { abs(it.red - highlight.red) + abs(it.green - highlight.green) + abs(it.blue - highlight.blue) < 0.05f } }
        assertTrue("lit from ${lit.minOrNull()} to ${lit.maxOrNull()} of ${shot.width}", lit.isNotEmpty() && lit.max() < shot.width / 2)
        bar.performTouchInput { click(Offset(width * 0.25f, middle.toFloat())) }
        compose.waitForIdle()
        assertEquals(25_000.0, sought.toDouble(), 100.0)
    }

    @Test
    fun inARightToLeftLayoutThePlayButtonsKeepTheirOrderWithPreviousOnTheLeft() {
        // Council u2, round 3: media controls stay left to right in every language, as the progress bar above them does
        // (Material's rule for playback), but the row mirrored, so Previous and the jump back sat on the right.
        load()
        val connection = PlayerGraph.connection(compose.activity)
        val ui = connection.ui.value!!
        val settings = Settings()
        compose.setContent {
            Shell { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { MainRow(ui, settings, connection) } }
        }
        val resources = compose.activity.resources
        val back = settings.playback.skipBackSeconds
        val forward = settings.playback.skipForwardSeconds
        val order = listOf(
            resources.getQuantityString(R.plurals.player_back_seconds, back, back),
            compose.activity.getString(R.string.player_previous),
            compose.activity.getString(R.string.player_play),
            compose.activity.getString(R.string.player_next),
            resources.getQuantityString(R.plurals.player_forward_seconds, forward, forward),
        )
        val xs = order.map { compose.onNodeWithContentDescription(it).fetchSemanticsNode().boundsInRoot.center.x }
        assertEquals(order.toString(), xs.sorted(), xs)
    }

    @Test
    fun whileItPlaysTheProgressKnobGlidesBetweenTheHalfSecondsAndPausedItStaysStill() {
        // Council u2, round 2 (P3-1): the fill and the knob moved on a half-second clock, a jump of several dp each time
        // on a short clip. Here a 2 s clip, 100 ms on: a twentieth of the bar, short of the half-second tick.
        load()
        val clip = PlayerGraph.connection(compose.activity).ui.value!!.copy(positionMs = 0, at = SystemClock.elapsedRealtime(), durationMs = 2_000, playing = true)
        var ui by mutableStateOf(clip)
        var highlight = Color.Unspecified
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell {
                highlight = LocalBrandColors.current.highlight
                Column(Modifier.fillMaxWidth().testTag(BAR)) { ProgressBar(ui, onTop = true, onSeek = {}) }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        // Where the bar's highlight ends, in px: the knob's right edge.
        fun knob(): Int {
            val shot = compose.onNodeWithTag(BAR).captureToImage().asAndroidBitmap()
            val middle = with(compose.density) { (TOUCH / 2).roundToPx() }
            return (0 until shot.width).last { x -> Color(shot.getPixel(x, middle)).let { abs(it.red - highlight.red) + abs(it.green - highlight.green) + abs(it.blue - highlight.blue) < 0.05f } }
        }
        fun later() {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            repeat(6) { compose.mainClock.advanceTimeByFrame() }
        }
        val first = knob()
        later()
        val moved = knob()
        assertTrue("from $first to $moved", moved - first > 20)
        ui = ui.copy(playing = false, positionMs = ui.positionAt(SystemClock.elapsedRealtime()), at = SystemClock.elapsedRealtime())
        compose.mainClock.advanceTimeByFrame()
        val paused = knob()
        later()
        assertEquals(paused, knob())
        // Not only still: the clock waits for no frame, so nothing is drawn again for it (round 2 review, Grok).
        val recomposers = Recomposer.runningRecomposers.value
        assertTrue("$recomposers", recomposers.isNotEmpty() && recomposers.none { it.hasPendingWork })
    }

    @Test
    fun underAnotherViewThePlayingBarStepsTwiceASecondInsteadOfDrawingEveryFrame() {
        // Council u2, round 2 (Grok): under Full lyrics or the equalizer the player's bar is not seen, yet it drew on every
        // frame. It still moves on, so a back swipe's peek shows the player where the song is.
        load()
        val clip = PlayerGraph.connection(compose.activity).ui.value!!.copy(positionMs = 0, at = SystemClock.elapsedRealtime(), durationMs = 2_000, playing = true)
        var highlight = Color.Unspecified
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell {
                highlight = LocalBrandColors.current.highlight
                Column(Modifier.fillMaxWidth().testTag(BAR)) { ProgressBar(clip, onTop = false, onSeek = {}) }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        fun knob(): Int {
            val shot = compose.onNodeWithTag(BAR).captureToImage().asAndroidBitmap()
            val middle = with(compose.density) { (TOUCH / 2).roundToPx() }
            return (0 until shot.width).last { x -> Color(shot.getPixel(x, middle)).let { abs(it.red - highlight.red) + abs(it.green - highlight.green) + abs(it.blue - highlight.blue) < 0.05f } }
        }
        fun later(ms: Long) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            compose.mainClock.advanceTimeBy(ms)
            compose.mainClock.advanceTimeByFrame()
        }
        val first = knob()
        later(100)
        assertEquals(first, knob())
        later(500)
        assertTrue("from $first to ${knob()}", knob() - first > 100)
    }

    @Test
    fun aPlayingBarStillLetsTheScreenSettleForTests() {
        // Council u2, round 2 (Grok): its every-frame clock never let a Compose or Espresso test go idle while a song played.
        load()
        val clip = PlayerGraph.connection(compose.activity).ui.value!!.copy(positionMs = 0, at = SystemClock.elapsedRealtime(), durationMs = 200_000, playing = true)
        compose.setContent { Shell { ProgressBar(clip, onTop = true, onSeek = {}) } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.player_position)).assertExists()
    }

    @Test
    fun aPlayingSongMovesItsBarAboutAPixelAtATimeNotOnEveryFrame() {
        // Council u2, round 3 (P2): the glide ticked on every frame (60 to 120 a second), though on a 3:20 song the
        // knob moves a pixel about every 200 ms. Every tick is a state written and a bar drawn again.
        load()
        val song = PlayerGraph.connection(compose.activity).ui.value!!.copy(positionMs = 0, at = SystemClock.elapsedRealtime(), durationMs = 200_000, playing = true)
        var highlight = Color.Unspecified
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Shell {
                highlight = LocalBrandColors.current.highlight
                Column(Modifier.fillMaxWidth().testTag(BAR)) { ProgressBar(song, onTop = true, onSeek = {}) }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        // Where the bar's highlight ends, in px: the knob's right edge.
        fun knob(): Int {
            val shot = compose.onNodeWithTag(BAR).captureToImage().asAndroidBitmap()
            val middle = with(compose.density) { (TOUCH / 2).roundToPx() }
            return (0 until shot.width).last { x -> Color(shot.getPixel(x, middle)).let { abs(it.red - highlight.red) + abs(it.green - highlight.green) + abs(it.blue - highlight.blue) < 0.05f } }
        }
        val first = knob()
        var ticks = 0
        val watching = Snapshot.registerApplyObserver { changed, _ -> if (changed.isNotEmpty()) ticks++ }
        // A second of frames at 60 Hz.
        try {
            repeat(60) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                compose.mainClock.advanceTimeByFrame()
            }
        } finally {
            watching.dispose()
        }
        assertTrue("$ticks ticks in a second", ticks in 3..8)
        // And each tick moves the knob on about a pixel (the lane's review, Grok): the ticks are the bar's.
        assertTrue("from $first to ${knob()} for $ticks ticks", knob() - first in ticks - 1..ticks + 1)
    }

    @Test
    fun theHalfSecondClocksStopWakingTheAppOnceItIsStoppedAndGoOnWhenItComesBack() {
        // Council u2, round 3 (P3-2): the 250 ms and 500 ms clocks waited on `delay`, which the frame clock's pause when
        // the app stops does not reach, so with the screen off and a song playing they still woke the app 2 to 4 times a
        // second.
        var clock: State<Long>? = null
        compose.mainClock.autoAdvance = false
        compose.setContent { clock = rememberClockState(true) }
        compose.mainClock.advanceTimeByFrame()
        fun later(ms: Long) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            compose.mainClock.advanceTimeBy(ms)
            compose.mainClock.advanceTimeByFrame()
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        later(300)
        val stopped = clock!!.value
        later(1_000)
        assertEquals(stopped, clock!!.value)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        later(300)
        // Not only the catch-up as it starts: it ticks again after that (the lane's review, Grok).
        val resumed = clock!!.value
        later(600)
        assertTrue("${clock!!.value - resumed} ms on", clock!!.value > resumed)
    }

    @Test
    fun aSwipeOnTheNowBarStillOpensThePlayerWhenTheShellRecomposesUnderTheFinger() {
        // Council u2, round 2 (Grok): each recomposition of the shell hands the bar a new onOpen, which restarted the
        // gesture, so a swipe made while a friend started playing (or anything else changed) did nothing.
        var opened: Int? = null
        var shell by mutableIntStateOf(0)
        compose.setContent {
            Shell {
                val generation = shell
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    NowBar(NowBarShows.Own(OwnNow("Paper Lantern", "Kit Calloway", null, playing = true)), LedgerState(), other = null, onOpen = { opened = generation }, onPlayPause = null)
                }
            }
        }
        val bar = compose.onNodeWithContentDescription(compose.activity.getString(R.string.nowbar_open_player, "Paper Lantern"), substring = true)
        bar.performTouchInput {
            down(center)
            moveBy(Offset(0f, -20.dp.toPx()))
        }
        shell = 1
        compose.waitForIdle()
        bar.performTouchInput {
            moveBy(Offset(0f, -40.dp.toPx()))
            up()
        }
        compose.waitForIdle()
        assertEquals(1, opened)
    }

    @Test
    fun afterATurnsWriteRacesAnotherWriterThePlayerStillFollowsTheSettings() {
        // Council u2, round 2 (P3-4): another writer's side landing after a turn's write left that turn's side asked for,
        // and the player no longer followed the settings until the next tap or open.
        load()
        val store = Lyrify.settings(compose.activity)
        compose.setContent { Shell { PlayerView(Settings()) } }
        val cover = compose.activity.getString(R.string.player_cover, TITLE)
        val lyrics = compose.activity.getString(R.string.player_show_cover, TITLE)
        val holding = CountDownLatch(1)
        val held = CountDownLatch(1)
        val writer = thread { runBlocking { store.update { holding.countDown(); held.await(); it } } }
        assertTrue(holding.await(10, TimeUnit.SECONDS))
        fun side(lyricsOn: Boolean) = thread { runBlocking { store.update { it.copy(playerUi = it.playerUi.copy(showLyrics = lyricsOn)) } } }
        try {
            compose.onNodeWithContentDescription(cover).performClick()
            compose.mainClock.advanceTimeBy(FLIP_SETTLED_MS)
            // Another writer, queued after the turn's write: the cover.
            val other = side(false)
            held.countDown()
            writer.join()
            compose.waitUntil(10_000) { !other.isAlive }
            compose.mainClock.advanceTimeBy(FLIP_SETTLED_MS)
            compose.onNodeWithContentDescription(cover).assertExists()
            // And a later change still turns it.
            val later = side(true)
            compose.waitUntil(10_000) { !later.isAlive }
            compose.mainClock.advanceTimeBy(FLIP_SETTLED_MS)
            compose.onNodeWithContentDescription(lyrics).assertExists()
        } finally {
            held.countDown()
            val reset = side(false)
            compose.waitUntil(10_000) { !reset.isAlive }
        }
    }

    @Test
    fun thePlayerOpenedOverAFieldWithTheKeyboardUpLetsTheFieldGoSoTheKeyboardGoesDown() {
        // The council (u2): a Camp's join (or a tap that plays and opens) while Search's field held the keyboard left the
        // keyboard over the player's controls and its queue's handle.
        load()
        var open by mutableStateOf(false)
        compose.setContent {
            Shell {
                Box(Modifier.fillMaxSize()) {
                    var words by remember { mutableStateOf("") }
                    BasicTextField(words, { words = it }, Modifier.testTag(FIELD))
                    if (open) PlayerView(Settings())
                }
            }
        }
        compose.onNodeWithTag(FIELD).performClick().assertIsFocused()
        open = true
        compose.waitForIdle()
        compose.onNodeWithTag(FIELD).assertIsNotFocused()
    }

    private fun SemanticsNodeInteraction.isNotDisplayedYet() = runCatching { assertExists() }.isFailure

    /**
     * How many covers the player's backdrop, then full lyrics' (with [songs] playing from the first), ask Coil for under
     * the backdrop's own key ([backdropCoverKey]).
     */
    @OptIn(ExperimentalCoilApi::class)
    private fun backdropsAsked(): List<Int> {
        load()
        val asked = mutableListOf<ImageRequest>()
        var lyrics by mutableStateOf(false)
        compose.setContent {
            Shell {
                CompositionLocalProvider(LocalInspectionMode provides true, LocalAsyncImagePreviewHandler provides AsyncImagePreviewHandler { _, request -> asked += request; AsyncImagePainter.State.Empty }) {
                    if (lyrics) FullLyricsView() else Backdrop(songs[0].path, null)
                }
            }
        }
        fun count(): Int {
            compose.waitForIdle()
            return asked.filter { request -> songs.any { MemoryCache.Key(request.memoryCacheKey.orEmpty(), request.memoryCacheKeyExtras) == backdropCoverKey(SongArt(it.path)) } }.distinctBy { it.data }.size.also { asked.clear() }
        }
        val player = count()
        lyrics = true
        return listOf(player, count())
    }

    /** The app's image loader, but each cover read hands a pixel (these songs have no file), which goes into memory as a cover would. */
    private fun pixelCovers(listener: EventListener = EventListener.NONE): ImageLoader = songImageLoader(compose.activity).newBuilder().components {
        add(SongArtKeyer())
        add(object : Fetcher.Factory<SongArt> {
            override fun create(data: SongArt, options: Options, imageLoader: ImageLoader): Fetcher = object : Fetcher {
                override suspend fun fetch(): FetchResult = ImageFetchResult(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImage(), isSampled = false, dataSource = DataSource.DISK)
            }
        })
    }.eventListener(listener).build()

    /** [songs] in the player, from the first: the queues are read off the main thread, and handed back through the main looper. */
    private fun load() {
        val core = PlayerGraph.core(compose.activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        compose.runOnUiThread { core.change { QueueBook().play(songs, 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book } }
        assertTrue(PlayerGraph.connection(compose.activity).ui.value != null)
    }

    @Composable
    private fun Shell(content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides remember { ToastState() }) {
            LyrifyTheme(content = content)
        }
    }

    private companion object {
        const val TITLE = "Amber Lantern.mp3"
        const val NEXT = "Birch Harbour.mp3"
        const val FIELD = "field"
        const val BAR = "bar"
        // The turn ([Motion.FLIP_MS]) and a frame or two after it.
        const val FLIP_SETTLED_MS = 1_000L
    }
}
