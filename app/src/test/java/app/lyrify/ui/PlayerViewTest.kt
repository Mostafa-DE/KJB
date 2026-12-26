package app.lyrify.ui

import android.app.Application
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.huddle.Friend
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleState
import app.lyrify.library.Deleted
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.Bookmark
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SourceKind
import app.lyrify.player.Transport
import app.lyrify.player.abPart
import app.lyrify.player.playerUi
import app.lyrify.settings.DockTab
import app.lyrify.settings.PlayerUiSettings
import app.lyrify.settings.Settings
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.compose.AsyncImagePainter
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import java.time.Duration
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowKeyguardManager
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import app.lyrify.settings.SettingsStore
import app.lyrify.tags.CoverVersions
import app.lyrify.stats.InteractionsPort
import coil3.request.ImageResult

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
    fun onAndroid11ThePlayersFullLyricsAndLockScreensBackdropsAreNeverTheSmallCoverBlownUp() {
        // Android 11 has no blur (Modifier.blur does nothing below 12): the 192 px cover would show sharp, 1.5 times the width.
        assertEquals(listOf(0, 0, 0), backdropsAsked())
    }

    @Test
    @Config(sdk = [31, 32, 35])
    fun fromAndroid12TheBackdropsAreTheCoverBlurred() {
        assertEquals(listOf(1, 1, 1), backdropsAsked())
    }

    @Test
    @Config(sdk = [30])
    fun onAndroid11TheLockScreensLyricsOpenWithTheirSongAndCloseAsTheScreenTurnsOff() {
        val app = compose.activity.application
        grantAsAtInstall(app)
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), null)
        load()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        val lock = Robolectric.buildActivity(LockLyricsActivity::class.java)
        assertNull("KJB closed as they opened", runCatching { lock.setup() }.exceptionOrNull())
        lockScreensSongShows()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(lock.get().isFinishing)
        lock.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [30, 32, 33, 34, 36])
    fun theLockScreensLyricsStayWhileThePhoneIsLockedAndCloseOnceItIsUnlocked() {
        val app = compose.activity.application
        grantAsAtInstall(app)
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), null)
        load()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        val lock = Robolectric.buildActivity(LockLyricsActivity::class.java).setup()
        assertFalse("closed as it opened over the locked phone", lock.get().isFinishing)
        lockScreensSongShows()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("closed while the phone is locked", lock.get().isFinishing)
        // Below Android 13 a receiver that isn't exported asks the lock screen for a permission of KJB's; from 13 on its
        // flag counts, which Robolectric ignores.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val exported = shadowOf(app).registeredReceivers.filter { it.intentFilter.hasAction(Intent.ACTION_USER_PRESENT) }.map { it.flags and Context.RECEIVER_EXPORTED != 0 }
            assertEquals("not exported: from Android 13 on the lock screen's word is kept from the page", listOf(true), exported)
        }
        lockScreenSaysUnlocked()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the lock screen said that the phone is unlocked, and the page is still there", lock.get().isFinishing)
        lock.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [30, 32, 34, 36], shadows = [UnlockedOnceAsked::class])
    fun theLockScreensLyricsCloseWhenThePhoneIsUnlockedWhileTheyOpen() {
        val app = compose.activity.application
        grantAsAtInstall(app)
        load()
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        shadowOf(keyguard).setKeyguardLocked(true)
        val lock = Robolectric.buildActivity(LockLyricsActivity::class.java).create()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("the phone was never unlocked", keyguard.isKeyguardLocked)
        assertTrue("still there though the phone was unlocked as it opened", lock.get().isFinishing)
        lock.destroy()
        assertFalse("closed, and its receiver is still registered", shadowOf(app).registeredReceivers.any { it.intentFilter.hasAction(Intent.ACTION_USER_PRESENT) })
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
            compose.onNodeWithContentDescription(sharedWords("player_cover", TITLE)).performClick()
            compose.mainClock.advanceTimeBy(FLIP_SETTLED_MS)
            compose.onNodeWithContentDescription(sharedWords("player_show_cover", TITLE)).assertExists()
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
        val cover = sharedWords("player_cover", TITLE)
        val lyrics = sharedWords("player_show_cover", TITLE)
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
    fun forTalkBackThePlayerIsAPaneNamedPlayer() {
        load()
        compose.setContent { Shell { PlayerView(Settings()) } }
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Player")).assertExists()
        compose.onNodeWithText(TITLE).assertExists()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.player_play)).assertExists()
    }

    @Test
    fun aSongWhoseSmallCoverIsInMemoryTakesTheGlowOverAtOnceAndAnotherFadesIn() {
        // The council on U3c: the snap was read in the source only. The covers are this test's own, one colour each.
        val (amber, birch, cedar) = listOf("Amber", "Birch", "Cedar").map { "/storage/emulated/0/Music/Glow/$it.mp3" }
        val covers = compose.activity.imageLoader.memoryCache!!
        for ((path, colour) in listOf(amber to Color.Red, birch to Color.Blue)) {
            covers[backdropCoverKey(SongArt(path))] = MemoryCache.Value(Bitmap.createBitmap(BACKDROP_PX, BACKDROP_PX, Bitmap.Config.ARGB_8888).apply { eraseColor(colour.toArgb()) }.asImage())
        }
        var path by mutableStateOf(amber)
        compose.mainClock.autoAdvance = false
        compose.setContent { Shell { Box(Modifier.size(320.dp).testTag(BAR)) { Backdrop(path, null) } } }
        fun glow(ms: Long): Color {
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(ms)
            return compose.onNodeWithTag(BAR).captureToImage().asAndroidBitmap().let { Color(it.getPixel(it.width / 2, it.height / 4)) }
        }
        val first = glow(1_000)
        assertTrue("$first", first.red > first.blue + 0.2f)
        path = birch
        val snapped = glow(THREE_FRAMES_MS)
        val settled = glow(1_000)
        assertTrue("$settled", settled.blue > settled.red + 0.2f)
        assertEquals(settled, snapped)
        path = cedar
        assertNotEquals(glow(THREE_FRAMES_MS), glow(1_000))
    }

    @Test
    fun aSwipeToTheSongBeforeBringsItsCoverInForTheFirst3SecondsOfAPlayingSongAndNeverAfter() {
        // The council on U3c: both places CoverFace works out where the song is now, as the drag starts and as it ends.
        load()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        val first = PlayerGraph.connection(compose.activity).ui.value!!
        fun playedFor(ms: Long) = first.copy(queue = first.queue.copy(index = 1), item = first.queue.items[1], playing = true, positionMs = 0, at = SystemClock.elapsedRealtime() - ms, durationMs = 200_000)
        var ui by mutableStateOf(playedFor(2_000))
        var previouses = 0
        val drawn = mutableListOf<Any>()
        compose.setContent {
            Shell {
                CompositionLocalProvider(LocalInspectionMode provides true, LocalAsyncImagePreviewHandler provides AsyncImagePreviewHandler { _, request -> drawn += request.data; AsyncImagePainter.State.Empty }) {
                    Box(Modifier.size(200.dp)) { CoverFace(ui, side = 200.dp, area = 312.dp, enabled = true, onFlip = {}, onNext = {}, onPrevious = { previouses++ }) }
                }
            }
        }
        val cover = compose.onNodeWithContentDescription(sharedWords("player_cover", NEXT))
        // Drags the cover to the right: whether the song before showed beside it, and how far aside the cover rests once let go.
        fun swipe(): Pair<Boolean, Float> {
            compose.waitForIdle()
            drawn.clear()
            cover.performTouchInput {
                down(Offset(width * 0.1f, centerY))
                repeat(10) { moveBy(Offset(width * 0.08f, 0f)) }
            }
            compose.waitForIdle()
            val beside = SongArt(songs[0].path) in drawn
            cover.performTouchInput { up() }
            compose.waitForIdle()
            return beside to cover.fetchSemanticsNode().positionInRoot.x
        }
        val (beside, aside) = swipe()
        assertTrue("2 s in, the song before is not beside it", beside)
        assertTrue("2 s in, the cover rests at $aside", aside > 200 * compose.density.density)
        // The player keeps its song here, so the cover comes back, and the same swipe comes later in the song.
        compose.mainClock.advanceTimeBy(3_000)
        ui = playedFor(4_000)
        val (besideLater, asideLater) = swipe()
        assertFalse("4 s in, the song before is beside it", besideLater)
        assertEquals("4 s in", 0f, asideLater, 1f)
        assertEquals(2, previouses)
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
        compose.onNodeWithContentDescription(sharedWords("player_queue")).performClick()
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
                    NowBar(NowBarShows.Own(OwnNow("Paper Lantern", "Kit Calloway", null, playing = true)), LedgerState(), other = null, onOpen = { opened++ }, onPlayPause = null, tour = Modifier)
                }
            }
        }
        val bar = compose.onNodeWithContentDescription(sharedWords("nowbar_open_player", "Paper Lantern"), substring = true)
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
        // Council U0, round 1: sideways is either way, and a short flick about 30 degrees off straight up is still one.
        bar.performTouchInput { swipe(center, center + Offset(-200.dp.toPx(), -30.dp.toPx()), durationMillis = 30) }
        compose.waitForIdle()
        assertEquals("quick, sideways to the left", 3, opened)
        bar.performTouchInput { swipe(center, center + Offset(17.dp.toPx(), -30.dp.toPx()), durationMillis = 25) }
        compose.waitForIdle()
        assertEquals("a quick flick, off to one side", 4, opened)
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

    /** The bar of another app's song, [track], as its session says ([other]); gives how much of its ring is drawn. */
    private fun ringOf(track: () -> OtherNow, other: () -> OtherPlayback?): () -> Float {
        var highlight = Color.Unspecified
        compose.setContent {
            Shell {
                highlight = LocalBrandColors.current.highlight
                NowBar(NowBarShows.Companion(track(), playing = other()?.playing ?: true), LedgerState(), other(), onOpen = {}, onPlayPause = null, tour = Modifier)
            }
        }
        return {
            // Asserted first: for a bar it does not find, captureToImage says only IllegalArgumentException.
            val shot = compose.onNodeWithContentDescription(track().title, substring = true).assertExists().captureToImage().asAndroidBitmap()
            // The middle of the ring's 2.5 dp stroke, clockwise from the top: 48 dp wide, 8 dp in.
            (0 until 100).count { n ->
                val angle = 2 * PI * (n + 0.5) / 100
                val x = (32 + 22.75 * sin(angle)) * compose.density.density
                val y = shot.height / 2 - 22.75 * cos(angle) * compose.density.density
                Color(shot.getPixel(x.toInt(), y.toInt())).let { abs(it.red - highlight.red) + abs(it.green - highlight.green) + abs(it.blue - highlight.blue) < 0.05f }
            } / 100f
        }
    }

    @Test
    fun theRingOfAnotherAppsSongStopsWakingTheAppOnceItIsStoppedAndGoesOnWhenItComesBack() {
        // U3b-4: its clock was a plain `delay`, which went on twice a second in the background.
        val ticks = CopyOnWriteArrayList<State<*>>()
        val writes = Snapshot.registerGlobalWriteObserver { if (it is State<*> && it.value is Long) ticks += it }
        fun later(ms: Long) {
            // Now, not by Compose's own message on the main thread, which can come after these frames.
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            compose.mainClock.advanceTimeBy(ms)
            compose.mainClock.advanceTimeByFrame()
        }
        try {
            compose.mainClock.autoAdvance = false
            val start = SystemClock.elapsedRealtime()
            var other by mutableStateOf<OtherPlayback?>(OtherPlayback(playing = true, positionMs = 0, reportedAt = start, speed = 1f, durationMs = 20_000))
            val share = ringOf({ OtherNow("Harbour Glass", cover = null, paths = emptyList(), app = "Example Player", packageName = null) }) { other }
            later(600)
            ticks.clear()
            later(1_200)
            assertEquals("the clocks that tick while the app is started: the ring's alone", 1, ticks.distinct().size)
            val ring = ticks.first()
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            later(600)
            ticks.clear()
            later(8_000)
            assertFalse("the ring's clock ticks while the app is stopped", ring in ticks)
            val back = SystemClock.elapsedRealtime()
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            later(600)
            assertTrue("the ring is at the time KJB came back", ring.value as Long >= back)
            assertEquals((SystemClock.elapsedRealtime() - start) / 20_000f, share(), RING_OFF)
            ticks.clear()
            later(1_200)
            assertTrue("and goes on", ring in ticks)
            // The session said nothing yet: no ring to draw, so nothing to wake for.
            other = null
            later(600)
            ticks.clear()
            later(1_200)
            assertFalse("the ring's clock ticks with no ring", ring in ticks)
            assertEquals(0f, share(), 0f)
        } finally {
            writes.dispose()
        }
    }

    @Test
    fun theRingOfAnotherAppsSongGoesAtItsSpeedStandsStillAsItPausesAndStartsOverWithTheNextSong() {
        fun later(ms: Long) {
            // Now, not by Compose's own message on the main thread, which can come after these frames.
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            compose.mainClock.advanceTimeBy(ms)
            compose.mainClock.advanceTimeByFrame()
        }
        compose.mainClock.autoAdvance = false
        val start = SystemClock.elapsedRealtime()
        var track by mutableStateOf(OtherNow("Harbour Glass", cover = null, paths = emptyList(), app = "Example Player", packageName = null))
        var other by mutableStateOf(OtherPlayback(playing = true, positionMs = 4_000, reportedAt = start, speed = 1.5f, durationMs = 40_000))
        val share = ringOf({ track }) { other }
        later(100)
        assertEquals(0.1f, share(), RING_OFF)
        later(12_000)
        val gone = SystemClock.elapsedRealtime() - start
        assertEquals("at speed 1.5", (4_000 + gone * 1.5f) / 40_000, share(), RING_OFF)
        other = other.copy(playing = false, positionMs = 20_000, reportedAt = SystemClock.elapsedRealtime())
        later(600)
        assertEquals("paused half way", 0.5f, share(), RING_OFF)
        later(8_000)
        assertEquals("still there", 0.5f, share(), RING_OFF)
        val next = SystemClock.elapsedRealtime()
        track = track.copy(title = "Paper Lantern")
        other = OtherPlayback(playing = true, positionMs = 0, reportedAt = next, speed = 1f, durationMs = 20_000)
        later(100)
        assertEquals("the next song from its start", 0f, share(), RING_OFF)
        later(5_000)
        assertEquals((SystemClock.elapsedRealtime() - next) / 20_000f, share(), RING_OFF)
    }

    @Test
    fun theWallClockAboveTheNowBarStopsWakingTheAppOnceItIsStoppedAndIsRightAsItComesBack() {
        // U3b-5: a plain `delay` too, every 30 s in the background with no Camp at all (council on U3b-4).
        val ticks = CopyOnWriteArrayList<State<*>>()
        val writes = Snapshot.registerGlobalWriteObserver { if (it is State<*> && (it.value as? Long ?: 0) > WALL_CLOCK_MS) ticks += it }
        fun later(ms: Long) {
            // The wall clock is the computer's own: without a real moment a tick would write the same time, which is no write.
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            compose.mainClock.advanceTimeBy(ms)
            compose.mainClock.advanceTimeByFrame()
        }
        try {
            compose.mainClock.autoAdvance = false
            compose.setContent { Shell { CampBars() } }
            later(100)
            ticks.clear()
            repeat(2) { later(Huddle.FAST_MS) }
            val clocks = ticks.distinct()
            assertTrue("it ticks while the app is started", clocks.isNotEmpty())
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            later(100)
            ticks.clear()
            repeat(3) { later(Huddle.FAST_MS) }
            assertEquals("ticks while the app is stopped", 0, ticks.size)
            val back = System.currentTimeMillis()
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            // In its first frame, the screen's dispatcher having its turn: no "5 minutes ago" from before it stopped.
            compose.mainClock.advanceTimeByFrame()
            assertTrue("it is read again as KJB comes back", clocks.all { it.value as Long >= back })
            ticks.clear()
            repeat(2) { later(Huddle.FAST_MS) }
            assertTrue("and goes on", ticks.isNotEmpty())
        } finally {
            writes.dispose()
        }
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
                    NowBar(NowBarShows.Own(OwnNow("Paper Lantern", "Kit Calloway", null, playing = true)), LedgerState(), other = null, onOpen = { opened = generation }, onPlayPause = null, tour = Modifier)
                }
            }
        }
        val bar = compose.onNodeWithContentDescription(sharedWords("nowbar_open_player", "Paper Lantern"), substring = true)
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
        val cover = sharedWords("player_cover", TITLE)
        val lyrics = sharedWords("player_show_cover", TITLE)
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

    @Test(timeout = TIMEOUT_MS)
    fun aFeatureAPlatformLeavesOutHasNoRowInThePlayersMenuAndNoCampfire() {
        // The iPhone's slots behind these rows draw nothing or are errors, and a Camp could not start there (h-4p).
        var all by mutableStateOf(true)
        val friend = Friend("f-wren", "Wren", "out-w", "in-w", "A".repeat(43) + "=", "A".repeat(43) + "=", "join-w", addedAt = 1)
        val huddle = HuddleFiles.of(compose.activity)
        runBlocking { huddle.change { HuddleState(name = "Kit", friends = listOf(friend)) } }
        try {
            over({ app ->
                object : UiGraph by app {
                    override val features get() = if (all) app.features else app.features.copy(tones = false, trash = false, camp = false, sendSongs = false, songSheets = false, suggestions = false, equalizer = false, outputPicker = false)
                }
            }) { PlayerView(Settings()) }
            fun shown(name: String) = compose.onAllNodes(hasText(sharedWords(name)) or hasContentDescription(sharedWords(name))).fetchSemanticsNodes().isNotEmpty()
            val rows = listOf("player_menu_add_to", "huddle_send", "suggest_more_like", "suggest_keep_mood", "player_menu_play_on", "player_menu_equalizer", "player_menu_tone", "cut_row", "player_menu_info", "lib_move_to_trash")
            val everywhere = listOf("share", "player_menu_speed", "player_menu_ab", "player_menu_bookmark")
            compose.waitUntil(10_000) { shown("camp_start") }
            compose.onNodeWithContentDescription(sharedWords("player_more")).performClick()
            compose.waitForIdle()
            assertEquals(rows, rows.filter(::shown))
            all = false
            compose.waitForIdle()
            assertEquals(emptyList<String>(), (rows + "camp_start").filter(::shown))
            assertEquals(everywhere, everywhere.filter(::shown))
        } finally {
            runBlocking { huddle.change { HuddleState() } }
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun noFeatureAloneGivesThePlayersMenuARowThatOpensNothing() {
        var tools by mutableStateOf(true)
        var sheets by mutableStateOf(true)
        val shared = mutableListOf<List<String>>()
        over({ app ->
            object : UiGraph by app {
                override val songTools get() = app.songTools.takeIf { tools }
                override val features get() = app.features.copy(songSheets = sheets)
                override val shareSheet = object : ShareSheet {
                    override fun shareText(text: String): Boolean = error("a song's file is no text")

                    override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String): Shared = Shared.Opened.also { shared += songs.map(title) }
                }

                @Composable
                override fun rememberLyricsShare(path: String, entry: LedgerEntry?): LyricsShare = LyricsShare.SYNCED
            }
        }) { PlayerView(Settings()) }
        compose.onNodeWithContentDescription(sharedWords("player_more")).performClick()
        fun words(vararg names: String) = names.map { sharedWords(it) }.toSet()
        val theirs = words("player_menu_tone", "cut_row", "lib_move_to_trash")
        val inSheets = words("player_menu_add_to", "huddle_send", "player_menu_info")
        val always = words(
            "share", "player_menu_artist", "suggest_more_like", "suggest_keep_mood", "player_menu_speed", "sleep_title", "player_menu_ab", "player_menu_bookmark",
            "player_menu_play_on", "player_menu_equalizer",
        ) + "Kit Calloway"
        // Everything there is to tap on the menu, by its first words; the player is still behind it.
        val onMenu = hasClickAction() and hasAnyAncestor(hasScrollAction() and hasAnyDescendant(hasText(sharedWords("player_menu_playback"))))
        fun shown(): List<String?> {
            compose.waitForIdle()
            return compose.onAllNodes(onMenu).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text }.sortedBy { it.orEmpty() }
        }
        assertEquals((theirs + inSheets + always).sorted(), shown())
        tools = false
        assertEquals("without the app's own tools", (inSheets + always).sorted(), shown())
        tools = true
        sheets = false
        assertEquals("without the song sheets", always.sorted(), shown())
        // Share lyrics is a song sheet too: Share has only the song to share, so it asks nothing.
        compose.onNode(onMenu and hasText(sharedWords("share"))).performClick()
        compose.waitUntil("the song is shared at once", 5_000) { shared.isNotEmpty() }
        assertEquals(listOf(listOf("Amber Lantern")), shared)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theMenuStaysTheSongsItWasOpenedOnWhenTheNextBeginsUnderIt() {
        // Its last row deletes the song, on a phone without a trash for good.
        val birch = song("Music/Made up/Birch Harbour.mp3", title = "Birch Harbour")
        val both = Library.of(listOf(lantern, birch), Settings())
        fun plays(at: Int) = playerUi(QueueBook().play(listOf(lantern.ref, birch.ref), at, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book, Repeat.OFF, place = null, Transport(), both, now = 0)
        var forGood by mutableStateOf(false)
        var lyrics by mutableStateOf(false)
        val done = mutableListOf<String>()
        over({ app ->
            object : UiGraph by app {
                override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(both))
                override val deleteSongs: (suspend (List<Song>) -> Deleted?)? get() = if (!forGood) null else { songs -> Deleted(songs.map { it.ref }, left = 0).also { done += "delete ${songs.map { it.title }}" } }
                override val songTools = object : SongTools by app.songTools!! {
                    @Composable
                    override fun rememberMoveToTrash(): (List<Song>?, () -> Unit) -> Unit = { songs, _ -> if (!forGood) done += "trash ${songs?.map { it.title }}" }
                }
                override val shareSheet = object : ShareSheet {
                    override fun shareText(text: String): Boolean = error("a song's file is no text")

                    override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String): Shared = Shared.Opened.also { done += "share ${songs.map(title)}" }
                }

                @Composable
                override fun rememberLyricsShare(path: String, entry: LedgerEntry?): LyricsShare? = LyricsShare.SYNCED.takeIf { lyrics && path == lantern.path }

                override suspend fun shareLyrics(song: Song, title: String, entry: LedgerEntry?, file: Boolean): Shared = Shared.Opened.also { done += "lyrics of ${song.title}" }
            }
        }) { PlayerView(Settings()) }
        fun openedThenNext() {
            loaded.value = plays(0)
            compose.waitForIdle()
            compose.onNodeWithContentDescription(sharedWords("player_more")).performClick()
            compose.waitForIdle()
            loaded.value = plays(1)
            compose.waitForIdle()
        }
        // The player behind them shows the next song by now, so the only one of this name is the menu's head, then the sheet's.
        for (row in listOf("player_menu_add_to", "huddle_send", "player_menu_info")) {
            openedThenNext()
            compose.onNodeWithText("Amber Lantern").assertExists()
            compose.onNodeWithText(sharedWords(row)).performScrollTo().performClick()
            compose.waitUntil("$row is the menu's song's", 10_000) {
                compose.onAllNodesWithText(sharedWords("player_menu_go_to")).fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithText("Amber Lantern", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
            compose.waitForIdle()
        }
        // The trash first: it says nothing here, and a delete's message lies over the menu's end, where these rows are.
        for (words in listOf(listOf("lib_move_to_trash", sharedPlural("dupes_trash_title", 1, "1"), "dupes_trash_confirm"), listOf("lib_song_delete", "Delete “Amber Lantern”?", "lib_song_delete"))) {
            openedThenNext()
            compose.onNodeWithText(sharedWords(words[0])).performScrollTo().performClick()
            compose.waitForIdle()
            val asked = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).fetchSemanticsNodes().map { it.config[SemanticsProperties.PaneTitle] }
            assertTrue("${words[1]} is asked, not $asked", words[1] in asked)
            compose.onNodeWithText(sharedWords(words[2])).performClick()
            compose.waitForIdle()
            forGood = true
        }
        openedThenNext()
        compose.onNodeWithText(sharedWords("share")).performScrollTo().performClick()
        compose.waitUntil("the song is shared", 5_000) { done.size == 3 }
        // The next song has no lyrics to share.
        lyrics = true
        openedThenNext()
        compose.onNodeWithText(sharedWords("share")).performScrollTo().performClick()
        // By what a screen reader says: the player behind has a "Lyrics" of its own.
        compose.onNodeWithContentDescription(sharedWords("share_lyrics")).performClick()
        val asText = "As text, The words, without times"
        try {
            compose.waitUntil("Share lyrics is open", 5_000) { compose.onAllNodesWithContentDescription(asText).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: ComposeTimeoutException) {
            val shown = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.ContentDescription) ?: it.config.getOrNull(SemanticsProperties.Text) }
            throw AssertionError("no Share lyrics, but $shown", e)
        }
        compose.onNodeWithContentDescription(asText).performClick()
        compose.waitUntil("its lyrics are shared", 5_000) { done.size == 4 }
        assertEquals(listOf("trash [Amber Lantern]", "delete [Amber Lantern]", "share [Amber Lantern]", "lyrics of Amber Lantern"), done)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theMenusRowsAboutASpotOrTheMoodWaitForTheirSongAndItsBookmarksAreItsOwn() {
        val birch = song("Music/Made up/Birch Harbour.mp3", title = "Birch Harbour")
        val both = Library.of(listOf(lantern, birch), Settings())
        fun queued(at: Int) = QueueBook().play(listOf(lantern.ref, birch.ref), at, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        fun plays(book: QueueBook) = checkNotNull(playerUi(book, Repeat.OFF, place = null, Transport(), both, now = 0))
        val marked = PlayerExtras(
            object : SongStateStorage {
                override suspend fun load() = SongState(bookmarks = mapOf(lantern.path to listOf(Bookmark(1, 61_000, "Bridge")), birch.path to listOf(Bookmark(2, 5_000, "Coda"))), nextBookmarkId = 3)

                override suspend fun save(state: SongState) = true
            },
            CoroutineScope(Dispatchers.Unconfined),
        )
        val asked = mutableListOf<String>()
        over({ app ->
            object : UiGraph by app {
                override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(both))
                override val extras = marked
                override val player = object : PlayerUiPort by app.player {
                    override fun keepMood(on: Boolean) = true.also { asked += "mood $on" }

                    override fun jumpTo(song: SongRef, positionMs: Long) {
                        asked += "${song.path} at $positionMs"
                    }
                }
            }
        }) { PlayerView(Settings()) }
        compose.waitUntil("the bookmarks are read", 5_000) { marked.ready.value }
        fun opened() {
            loaded.value = plays(queued(0))
            compose.waitForIdle()
            compose.onNodeWithContentDescription(sharedWords("player_more")).performClick()
            compose.waitForIdle()
        }
        fun node(row: String) = compose.onNodeWithText(sharedWords(row)).fetchSemanticsNode().config
        fun came() = Triple(marked.state.value.part?.path, marked.state.value.bookmarksOf(lantern.path).size to marked.state.value.bookmarksOf(birch.path).size, asked.toList())
        val rows = mapOf(
            "player_menu_ab" to Triple(lantern.path, 1 to 1, emptyList()),
            "player_menu_bookmark" to Triple(lantern.path, 2 to 1, emptyList()),
            "suggest_keep_mood" to Triple(lantern.path, 2 to 1, listOf("mood true")),
        )
        fun dimmed() = rows.keys.filter { SemanticsProperties.Disabled in node(it) }
        val nothing = Triple(null, 1 to 1, emptyList<String>())
        // The same song from another queue is another play of it.
        val again = queued(0).play(listOf(lantern.ref), 0, QueueSource(SourceKind.PICKED, "picked", ""), now = 2).book
        assertNotEquals(plays(queued(0)).item.uid, plays(again).item.uid)
        // The next one begins, and the tap comes before the rows are drawn again.
        for (next in listOf(queued(1), again)) {
            for (row in rows.keys) {
                opened()
                val tap = checkNotNull(node(row)[SemanticsActions.OnClick].action)
                compose.runOnUiThread {
                    loaded.value = plays(next)
                    tap()
                }
                compose.waitForIdle()
            }
            assertEquals("taps as ${plays(next).item} begins", nothing, came())
        }
        opened()
        loaded.value = plays(queued(1))
        compose.waitForIdle()
        assertEquals("with the next song playing", rows.keys.toList(), dimmed())
        for (row in rows.keys) {
            compose.onNodeWithText(sharedWords(row)).performScrollTo().performTouchInput { click() }
            compose.waitForIdle()
            assertEquals("$row with the next song playing", nothing, came())
        }
        loaded.value = plays(again)
        compose.waitForIdle()
        assertEquals("with its song playing from another queue", rows.keys.toList(), dimmed())
        // The next song's part and mood give the menu's rows no words.
        marked.change { it.copy(part = abPart(birch.path, 0, 60_000)) }
        loaded.value = plays(queued(1).moodOn())
        compose.waitForIdle()
        val onMenu = hasClickAction() and hasAnyAncestor(hasScrollAction() and hasAnyDescendant(hasText(sharedWords("player_menu_playback"))))
        val said = listOf("player_menu_ab", "part_stop", "suggest_keep_mood", "suggest_keep_mood_stop").filter { compose.onAllNodes(onMenu and hasText(sharedWords(it))).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("player_menu_ab", "suggest_keep_mood"), said)
        marked.change { it.copy(part = null) }
        // Its own song plays again under the same menu.
        loaded.value = plays(queued(0))
        compose.waitForIdle()
        assertEquals("with its song playing again", emptyList<String>(), dimmed())
        for ((row, due) in rows) {
            compose.onNodeWithText(sharedWords(row)).performScrollTo().performClick()
            compose.waitForIdle()
            assertEquals("$row with its song playing", due, came())
            opened()
        }
        loaded.value = plays(queued(1))
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("bookmarks_title")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Coda").assertDoesNotExist()
        compose.onNodeWithText("Bridge").performClick()
        compose.waitForIdle()
        assertEquals(listOf("mood true", "${lantern.path} at 61000"), asked)
    }

    @Test(timeout = TIMEOUT_MS)
    fun playOnIsTheSystemsOwnButtonWhereOnlyThatOpensThePickerAndKjbsOwnTileElsewhere() {
        // The iPhone's picker opens from Apple's button alone.
        val button: @Composable (Modifier, Color) -> Unit = { modifier, tile -> Box(modifier.background(tile).semantics { contentDescription = "AirPlay" }) }
        var own by mutableStateOf(true)
        var asked = 0
        over({ app ->
            object : UiGraph by app {
                override val outputButton get() = button.takeIf { own }

                override fun playOn(): Boolean = true.also { asked++ }
            }
        }) { PlayerView(Settings()) }
        compose.onNodeWithContentDescription(sharedWords("player_more")).performClick()
        compose.waitForIdle()
        // One thing to TalkBack and VoiceOver, the system's button, which is as large as the tile it stands for.
        val airPlay = compose.onNodeWithContentDescription("AirPlay").performScrollTo()
        val whole = airPlay.getBoundsInRoot()
        val drawn = airPlay.captureToImage().toPixelMap()
        compose.onNodeWithText(sharedWords("player_menu_play_on")).assertDoesNotExist()
        // A tap on it is the system's alone: KJB asks for no picker of its own.
        airPlay.performClick()
        compose.waitForIdle()
        assertEquals(0, asked)
        own = false
        compose.waitForIdle()
        airPlay.assertDoesNotExist()
        val tile = compose.onNodeWithText(sharedWords("player_menu_play_on"))
        assertEquals(whole, tile.getBoundsInRoot())
        // KJB's icon and words in KJB's tile on both; but for the curve of the corners, which a clip and a shape draw a hair apart.
        val plain = tile.captureToImage().toPixelMap()
        assertEquals(plain.width to plain.height, drawn.width to drawn.height)
        val corner = with(compose.density) { 14.dp.roundToPx() }
        fun edge(at: Int, size: Int) = at < corner || at >= size - corner
        val apart = (0 until plain.height).sumOf { y -> (0 until plain.width).count { x -> !(edge(x, plain.width) && edge(y, plain.height)) && plain[x, y] != drawn[x, y] } }
        assertEquals("pixels drawn otherwise", 0, apart)
        assertEquals("the round corner", plain[0, 0], drawn[0, 0])
        compose.onNodeWithText(sharedWords("player_menu_play_on")).performClick()
        compose.waitForIdle()
        assertEquals(1, asked)
    }

    @Test(timeout = TIMEOUT_MS)
    fun turningToTheLyricsAndTheirFullScreenAreNotedThroughTheGraphAndTurningBackIsNot() {
        val noted = mutableListOf<String>()
        over({ app ->
            object : UiGraph by app {
                override val interactions = object : InteractionsPort by app.interactions {
                    override fun lyrics(path: String) {
                        noted += path
                    }
                }
            }
        }) { PlayerView(Settings()) }
        compose.onNodeWithContentDescription(sharedWords("player_cover", lantern.title!!)).performClick()
        compose.waitForIdle()
        assertEquals(listOf(lantern.path), noted)
        compose.onNodeWithText(sharedWords("player_full_screen")).performClick()
        compose.waitForIdle()
        assertEquals(listOf(lantern.path, lantern.path), noted)
        compose.onNodeWithContentDescription(sharedWords("player_show_cover", lantern.title!!)).performClick()
        compose.waitForIdle()
        assertEquals(2, noted.size)
    }

    @Test(timeout = TIMEOUT_MS)
    fun thePlayersShareOffersTheLyricsTheGraphsSlotReadForItsSong() {
        // Its words are the ledger's alone, no file beside it.
        val ledger = LedgerState(entries = mapOf(lantern.path to LedgerEntry(lantern.path, "Amber Lantern", durationMs = 200_000, status = LyricsStatus.PLAIN_ONLY, lrclibId = 7, updatedAt = 1)))
        var asked: String? = null
        over({ app ->
            object : UiGraph by app {
                @Composable
                override fun rememberLyricsShare(path: String, entry: LedgerEntry?): LyricsShare? = lyricsShare(lrc = null, entry).also { asked = path }

                override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(lantern), Settings())))
            }
        }) { CompositionLocalProvider(LocalLedger provides rememberUpdatedState(ledger)) { PlayerView(Settings()) } }
        assertEquals(lantern.path, asked)
        compose.onNodeWithContentDescription(sharedWords("player_more")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("share")).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(sharedWords("share_lyrics")).performClick()
        // The song sheets' own, for plain lyrics: as text, no file.
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("As text, The words, without times").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Lyrics file, The synced .lrc, as it is").assertDoesNotExist()
    }

    @OptIn(DelicateCoilApi::class)
    @Test(timeout = TIMEOUT_MS)
    fun theShellsPlayerAsksForAutoplaysMessageOnlyWhereSuggestionsAreAndReadsTheCoversAhead() {
        var on by mutableStateOf(false)
        var told = 0
        val read = CopyOnWriteArrayList<ImageRequest>()
        val loader = compose.activity.imageLoader
        // A cover changed in Covers & tags, of a song no other test plays: the versions stay with the process.
        val cedar = song("Music/Made up/Cedar Bell.mp3")
        CoverVersions.bump(listOf(cedar.path))
        loaded.value = playing(next = cedar)
        SingletonImageLoader.setUnsafe(object : ImageLoader by loader {
            override suspend fun execute(request: ImageRequest): ImageResult = ErrorResult(null, request, IllegalStateException("no covers here")).also { read += request }
        })
        try {
            over({ app ->
                object : UiGraph by app {
                    override val features get() = app.features.copy(suggestions = on)

                    @Composable
                    override fun AutoplayMessage(ui: PlayerUi?) {
                        SideEffect { if (ui?.item?.song?.path == lantern.path) told++ }
                    }
                }
            }) { rememberOwnNow() }
            assertEquals(0, told)
            // Each cover at the player's size, the bar's and the glow's, the song's own first.
            assertEquals(coversAhead(loaded.value!!, mapOf(cedar.path to CoverVersions.of(cedar.path))).flatMap { art -> List(3) { art } }, read.map { it.data })
            on = true
            compose.waitForIdle()
            assertTrue("not asked with suggestions on", told > 0)
        } finally {
            SingletonImageLoader.setUnsafe(loader)
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun theFirstQueuePushedToRecentIsSaidAndKeptAsSaid() {
        val pushed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val says = mutableListOf<String>()
        over({ it }, toRecent = pushed) {
            rememberOwnNow()
            KeepSaid(says)
        }
        compose.runOnIdle { pushed.tryEmit(Unit) }
        compose.waitUntil(10_000) { says.isNotEmpty() }
        assertEquals(listOf(sharedWords("player_recent_hint")), says)
        assertTrue(kept.value.playerUi.recentQueueHintShown)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theFlipHintClosedWhileItsWordsAreReadIsSaidAtTheNextOpeningAndOnlyOnce() = saidAtTheNextOpening("player_flip_hint", { it.flipHintShown }) { PlayerView(Settings()) }

    @Test(timeout = TIMEOUT_MS)
    fun theFlipHintIsNeitherSaidNorKeptOnceTheCoverIsTurnedWhileItsWordsAreRead() {
        kept.value = Settings()
        val says = mutableListOf<String>()
        var readHereToo = false
        val read = holdWords("player_flip_hint")
        try {
            over({ it }) {
                PlayerView(Settings())
                KeepSaid(says)
                // Asked for after the player has, so the player goes on with them first.
                if (kept.collectAsState().value.playerUi.showLyrics) {
                    LaunchedEffect(Unit) {
                        getString(sharedResources<StringResource>("getAllStringResources").getValue("player_flip_hint"))
                        readHereToo = true
                    }
                }
            }
            compose.onNodeWithContentDescription(sharedWords("player_cover", lantern.title!!)).performClick()
            compose.waitForIdle()
            assertTrue(kept.value.playerUi.showLyrics)
        } finally {
            read.complete(Unit)
        }
        compose.waitUntil(10_000) { compose.onRoot().fetchSemanticsNode(); readHereToo }
        compose.waitForIdle()
        assertEquals(emptyList<String>() to false, says to kept.value.playerUi.flipHintShown)
    }

    @Test(timeout = TIMEOUT_MS)
    fun recentsHintClosedWhileItsWordsAreReadIsSaidAtTheNextPushAndOnlyOnce() = saidAtTheNextOpening("player_recent_hint", { it.recentQueueHintShown }) { rememberOwnNow() }

    @Test(timeout = TIMEOUT_MS)
    fun thePlayersMenuHasNoKeepThisMoodOnTheLiveCampsQueueOnly() {
        // A Camp's queue once another Camp is live, or none, is a queue like any other, as Queues.moodOn has it.
        loaded.value = playing(QueueSource(SourceKind.CAMP, "camp-1", "Kit's Camp"))
        over({ it }) { PlayerView(Settings()) }
        compose.onNodeWithContentDescription(sharedWords("player_more")).performClick()
        for (live in listOf(null, "camp-1", "camp-2")) {
            liveCamp.value = live
            compose.waitForIdle()
            compose.onNode(hasText(sharedWords("suggest_more_like"))).assertExists()
            assertEquals("$live", live != "camp-1", compose.onAllNodes(hasText(sharedWords("suggest_keep_mood"))).fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aPickedQueueIsNamedByItsSizeOverThePlayer() {
        loaded.value = playing(QueueSource(SourceKind.PICKED, "picked", "3 songs"))
        over({ it }) { PlayerView(Settings()) }
        compose.onNodeWithText(sharedWords("player_from", sharedWords("lib_source_picked", sharedPlural("lib_songs", 2, "2")))).assertExists()
    }

    private val lantern = song("Music/Made up/Amber Lantern.mp3", title = "Amber Lantern", artist = "Kit Calloway")

    /** What [over]'s player plays, and its settings. */
    private val loaded = MutableStateFlow(playing())
    private val liveCamp = MutableStateFlow<String?>(null)
    private val kept = MutableStateFlow(Settings(playerUi = PlayerUiSettings(flipHintShown = true)))

    private fun playing(source: QueueSource = QueueSource(SourceKind.SONGS, "songs", ""), next: Song = song("Music/Made up/Birch Harbour.mp3")): PlayerUi? =
        playerUi(QueueBook().play(listOf(lantern.ref, next.ref), 0, source, now = 1).book, Repeat.OFF, place = null, Transport(), Library.of(listOf(lantern, next), Settings()), now = 0)

    /** [content] over Android's graph as [change] gives it, with a player of its own playing [lantern] and settings of its own. */
    private fun over(change: (UiGraph) -> UiGraph, toRecent: SharedFlow<Unit> = MutableSharedFlow(), content: @Composable () -> Unit) {
        compose.setContent {
            Shell {
                val app = LocalUiGraph.current
                val graph = remember(app) {
                    change(
                        object : UiGraph by app {
                            override val settings = object : SettingsStore {
                                override val settings = kept

                                override suspend fun update(change: (Settings) -> Settings): Boolean {
                                    kept.update(change)
                                    return true
                                }
                            }
                            override val player = object : PlayerUiPort by app.player {
                                override val ui = loaded
                                override val liveCamp = this@PlayerViewTest.liveCamp
                                override val toRecent = toRecent

                                override fun attach() = Unit

                                override fun detach() = Unit

                                override suspend fun awaitNothingLoaded() = awaitCancellation()
                            }
                        },
                    )
                }
                CompositionLocalProvider(LocalUiGraph provides graph, content = content)
            }
        }
        compose.waitForIdle()
    }

    /** [screen], closed while the words of its hint are still read, has neither said it nor kept it as said; opened again it does both, once. */
    private fun saidAtTheNextOpening(hint: String, said: (PlayerUiSettings) -> Boolean, screen: @Composable () -> Unit) {
        kept.value = Settings()
        val words = sharedWords(hint)
        val pushed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val says = mutableListOf<String>()
        var open by mutableStateOf(false)
        val read = holdWords(hint)
        fun opened() {
            open = true
            compose.waitForIdle()
            compose.runOnIdle { pushed.tryEmit(Unit) }
            compose.waitForIdle()
        }
        fun closed() {
            open = false
            compose.waitForIdle()
        }
        try {
            over({ it }, toRecent = pushed) {
                if (open) screen()
                KeepSaid(says)
            }
            opened()
            closed()
            assertEquals("said and kept while its words were read", emptyList<String>() to false, says to said(kept.value.playerUi))
        } finally {
            read.complete(Unit)
        }
        val saying = measureTime {
            opened()
            compose.waitUntil(10_000) { compose.onRoot().fetchSemanticsNode(); says.isNotEmpty() }
        }
        assertTrue(said(kept.value.playerUi))
        closed()
        // As long again as saying it took: said a second time, it would be there by then.
        val end = TimeSource.Monotonic.markNow() + saying
        opened()
        compose.waitUntil(30_000) { compose.onRoot().fetchSemanticsNode(); end.hasPassedNow() }
        assertEquals(listOf(words), says)
    }

    /** Every toast's words into [says]. */
    @Composable
    private fun KeepSaid(says: MutableList<String>) {
        val toasts = LocalToasts.current
        LaunchedEffect(toasts) { snapshotFlow { toasts.current?.toast?.text }.collect { if (it != null) says += it } }
    }

    private fun SemanticsNodeInteraction.isNotDisplayedYet() = runCatching { assertExists() }.isFailure

    /**
     * How many covers the player's backdrop, then full lyrics', then the lock screen's (with [songs] playing from the first), ask Coil for under
     * the backdrop's own key ([backdropCoverKey]).
     */
    @OptIn(ExperimentalCoilApi::class)
    private fun backdropsAsked(): List<Int> {
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        load()
        val asked = mutableListOf<ImageRequest>()
        var at by mutableStateOf("player")
        compose.setContent {
            Shell {
                CompositionLocalProvider(LocalInspectionMode provides true, LocalAsyncImagePreviewHandler provides AsyncImagePreviewHandler { _, request -> asked += request; AsyncImagePainter.State.Empty }) {
                    when (at) {
                        "player" -> Backdrop(songs[0].path, null)
                        "lyrics" -> FullLyricsView()
                        else -> LockLyricsScreen(LedgerState(), onClose = {})
                    }
                }
            }
        }
        fun count(): Int {
            compose.waitForIdle()
            return asked.filter { request -> songs.any { MemoryCache.Key(request.memoryCacheKey.orEmpty(), request.memoryCacheKeyExtras) == backdropCoverKey(SongArt(it.path)) } }.distinctBy { it.data }.size.also { asked.clear() }
        }
        return listOf("player", "lyrics", "lock").map { screen ->
            at = screen
            if (screen == "lock") lockScreensSongShows()
            count()
        }
    }

    /** The lock screen's page draws its song once it has the player's state, a little after it opens. */
    private fun lockScreensSongShows() {
        compose.waitUntil("the lock screen's song", 10_000) { compose.onAllNodesWithText(TITLE).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(TITLE).assertIsDisplayed()
    }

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
        val toasts = remember { ToastState() }
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides toasts, LocalUiGraph provides rememberAndroidUiGraph(toasts)) {
            LyrifyTheme(content = content)
        }
    }

    private companion object {
        const val TITLE = "Amber Lantern.mp3"
        const val NEXT = "Birch Harbour.mp3"
        const val FIELD = "field"
        const val BAR = "bar"
        /** Each test on [over] ends within this or fails, never holding the build. */
        const val TIMEOUT_MS = 60_000L
        const val THREE_FRAMES_MS = 48L
        // The turn ([Motion.FLIP_MS]) and a frame or two after it.
        const val FLIP_SETTLED_MS = 1_000L
        // Past any clock that counts from the phone's start: a time above it is the wall clock's.
        const val WALL_CLOCK_MS = 1_000_000_000_000L
        // A ring's share as drawn: its rounded ends, and up to half a second behind.
        const val RING_OFF = 0.045f
    }
}

/** Android's lock screen says that the phone is unlocked: SystemUI, an app of its own. */
private fun lockScreenSaysUnlocked() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val systemUi = "com.android.systemui"
    shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = systemUi; applicationInfo = ApplicationInfo().apply { packageName = systemUi } })
    app.createPackageContext(systemUi, 0).sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
}

/** A phone unlocked right after it was asked and said that it is locked: Android's word of it reaches only who listens by then. */
@Implements(KeyguardManager::class)
class UnlockedOnceAsked : ShadowKeyguardManager() {
    @Implementation
    public override fun isKeyguardLocked(): Boolean = super.isKeyguardLocked().also { locked ->
        if (locked) {
            setKeyguardLocked(false)
            lockScreenSaysUnlocked()
        }
    }
}
